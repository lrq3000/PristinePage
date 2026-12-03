package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import android.provider.Settings
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.requireOpaqueId
import app.pristinepage.data.repository.DocumentCatalog
import app.pristinepage.data.repository.EditablePages
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.ScopedCommittedOriginals
import app.pristinepage.data.repository.SearchableAlbumCatalog
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Opaque issuing identity for one graph lifetime. It does not contain a path, grant, or storage capability. */
data class LibraryActivation(val libraryId: String, val number: Long) {
    init {
        requireOpaqueId(libraryId)
        require(number > 0)
    }
}

/** Reopen one durable selection without treating a known folder, or a malformed pointer, as default storage. */
class AndroidLibraryStartup(context: Context) {
    private val app = context.applicationContext
    private data class LoadedSelection(val authority: LocalSelectedLibraryAuthority, val selected: LocalSelectedLibraryAuthority.Selected)

    suspend fun requireDefaultActivation(): LibraryActivation {
        val selected = checkNotNull(readSelection(allowBootstrap = true)).selected
        if (selected !is LocalSelectedLibraryAuthority.Selected.Default) reconnect()
        return selected.activation()
    }

    /** Work delivered after its activation ended must not bootstrap a default library or open Room. */
    suspend fun recordedDefaultActivation(): LibraryActivation? =
        (readSelection(allowBootstrap = false)?.selected as? LocalSelectedLibraryAuthority.Selected.Default)?.activation()

    /** Used by Default Import under the already-held selected-write lease. */
    internal fun requireNoDefaultMoveOnIo(files: Path, activation: LibraryActivation, checkpoint: () -> Unit) {
        val selected = readSelectionOnIo(allowBootstrap = false)?.selected as? LocalSelectedLibraryAuthority.Selected.Default
            ?: activationChanged()
        if (selected.activation() != activation) activationChanged()
        LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode).requireClear(selected, checkpoint)
        requireNoUnsettledDefaultPopulatedMove(files, selected, checkpoint)
    }

    /** The recorded activation is a presentation fence, not a statement of present provider access. */
    suspend fun recordedActivation(): LibraryActivation? = readSelection(allowBootstrap = false)?.selected?.activation()

    /** For a synchronous byte handoff already running on IO. Never bootstrap or open Room. */
    fun recordedDefaultActivationOnIo(): LibraryActivation? =
        (readSelectionOnIo(allowBootstrap = false)?.selected as? LocalSelectedLibraryAuthority.Selected.Default)?.activation()

    /** Caller holds the native source loan. Observe the journals without using or reacquiring Selected or changing receipts. */
    internal fun requireDefaultSourceIssuer(files: Path, issuedAt: LibraryActivation, checkMove: Boolean = true) {
        val settings = LocalLibrarySettingsBootstrap(files.toFile())
        val identity = ActiveLibraryFence.Identity(issuedAt.libraryId, issuedAt.number)
        if (settings.observeExistingDefault() != identity) activationChanged()
        requireDefaultNotRetired(files)
        if (!checkMove) return
        val selected = LocalSelectedLibraryAuthority.Selected.Default(
            ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Default, identity))
        val empty = LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode).observePending(selected)
        val populated = LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode).observePending(selected)
        if (empty?.completed == true || populated?.completed == true || (empty != null && populated != null)) {
            throw IOException("An earlier Default Move must be settled")
        }
    }

    internal fun observeDefaultImportOrigin(files: Path, issuedAt: LibraryActivation): LibraryActivation? =
        LocalLibrarySettingsBootstrap(files.toFile()).observeDefaultOrigin(ActiveLibraryFence.Identity(issuedAt.libraryId, issuedAt.number))
            ?.let { LibraryActivation(it.libraryId, it.activation) }

    enum class DefaultCopyStatus { Retained, Reviewable, Unconfirmed, Removed }

    data class Location(val activation: LibraryActivation, val folderLabel: String?, val needsReconnect: Boolean,
        val selectedRecipeWritable: Boolean = false, val defaultCopy: DefaultCopyStatus = DefaultCopyStatus.Retained,
        private val selectedTreeUri: String? = null,
    ) {
        fun requireDistinctImportSource(source: String) {
            selectedTreeUri?.let { requireDistinctLibraryImportSource(it, source) }
        }
    }

    class DefaultRetirementReview internal constructor(
        val issuedAt: LibraryActivation,
        internal val proof: AndroidDefaultOriginalRetirement.Proof,
    ) {
        private val unused = AtomicBoolean(true)
        internal fun claim() = unused.compareAndSet(true, false)
    }

    sealed interface SelectedMoveStatus {
        data object Clear : SelectedMoveStatus
        data object Incomplete : SelectedMoveStatus
        data object Unavailable : SelectedMoveStatus
        data object ImportInterrupted : SelectedMoveStatus
        data class Recoverable(val operation: String, val canKeepDefault: Boolean = false) : SelectedMoveStatus
        data class DefaultRetained(val operation: String) : SelectedMoveStatus
    }

    /** Private evidence for the presentation that requested the read. No provider or Room catalog is opened. */
    suspend fun selectedMoveStatus(issuedAt: LibraryActivation): SelectedMoveStatus = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        try {
            observeSelectedMoveStatus(files, issuedAt)
        } catch (_: SelectedLibraryWriteLaneBusy) {
            throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "library_busy", null))
        }
    }

    private suspend fun observeSelectedMoveStatus(files: Path, issuedAt: LibraryActivation): SelectedMoveStatus {
        val job = kotlinx.coroutines.currentCoroutineContext()
        return withSelectedLibraryWriteLane(files) { lease ->
            fun checkpoint() {
                job.ensureActive()
                lease.requireCurrent(files)
            }
            checkpoint()
            val (authority, observed) = readSelectionOnIo(allowBootstrap = false) ?: activationChanged()
            if (observed.activation() != issuedAt) activationChanged()
            val status = try {
                val empty = LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode).pending(observed, ::checkpoint)
                val populated = LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode).pending(observed, ::checkpoint)
                if (empty != null && populated != null) throw IOException("More than one Move needs attention")
                when {
                    empty != null -> {
                        val operation = empty.intent.generation.id
                        val canKeepDefault = empty.canKeepDefault(observed)
                        when {
                            empty.recovery(observed, selectedMoveBootCount()) != null -> SelectedMoveStatus.Recoverable(operation, canKeepDefault)
                            canKeepDefault -> SelectedMoveStatus.DefaultRetained(operation)
                            else -> SelectedMoveStatus.Incomplete
                        }
                    }
                    populated != null -> {
                        val operation = populated.intent.merge.candidate.id
                        val canKeepDefault = populated.completed && observed == populated.intent.issuer
                        when {
                            populated.completed && populated.intent.boot == selectedMoveBootCount() ->
                                SelectedMoveStatus.Recoverable(operation, canKeepDefault)
                            canKeepDefault -> SelectedMoveStatus.DefaultRetained(operation)
                            else -> SelectedMoveStatus.Incomplete
                        }
                    }
                    observed is LocalSelectedLibraryAuthority.Selected.Folder ->
                        selectedMoveStatusFor(RoomSelectedLibraryMerge.discoverMove(files, observed, ::checkpoint), ::selectedMoveBootCount)
                    observed is LocalSelectedLibraryAuthority.Selected.Default -> SelectedMoveStatus.Clear
                    else -> SelectedMoveStatus.Unavailable
                }
            } catch (_: SelectedImportNeedsAttention) { SelectedMoveStatus.ImportInterrupted }
            checkpoint()
            if (authority.read() != observed) activationChanged()
            checkpoint()
            status
        }
    }

    /** A deliberate choice not to adopt a completed copy. No folder, grant, Default graph, or pointer is touched. */
    suspend fun keepDefaultAfterMove(issuedAt: LibraryActivation, operation: String) = withContext(Dispatchers.IO) {
        requireOpaqueId(operation)
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lease ->
            val (authority, current) = readSelectionOnIo(allowBootstrap = false) ?: activationChanged()
            if (current !is LocalSelectedLibraryAuthority.Selected.Default || current.activation() != issuedAt) activationChanged()
            fun requireCurrent() {
                coroutineContext.ensureActive()
                lease.requireCurrent(files)
                if (authority.read() != current) activationChanged()
            }
            val attempts = LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode)
            val empty = attempts.pending(current, ::requireCurrent)
            val populatedJournal = LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode)
            val populated = populatedJournal.pending(current, ::requireCurrent)
            when {
                empty != null && populated == null && empty.intent.generation.id == operation ->
                    attempts.keepDefault(empty, current, ::requireCurrent)
                populated != null && empty == null && populated.intent.merge.candidate.id == operation ->
                    populatedJournal.keepDefault(populated, current, ::requireCurrent)
                else -> throw IOException("The exact completed Default Move is unavailable")
            }
            requireCurrent()
        }
    }

    /** Read the remembered location without opening Room, acquiring a grant, or assuming that a known folder is currently usable. */
    suspend fun location(allowBootstrap: Boolean = true): Location {
        val state = readSelection(allowBootstrap)?.selected ?: selectionUnavailable()
        return when (state) {
            is LocalSelectedLibraryAuthority.Selected.Default -> Location(state.activation(), null, false)
            is LocalSelectedLibraryAuthority.Selected.Reconnect -> Location(state.activation(), "", true,
                defaultCopy = withContext(Dispatchers.IO) { observedDefaultCopy(null) })
            is LocalSelectedLibraryAuthority.Selected.Folder -> {
                val tree = Uri.parse(state.grant.exactUri)
                val leaf = AndroidLibraryTreeRead.localTreeDocumentId(tree)?.substringAfter(':') ?: ""
                withContext(Dispatchers.IO) {
                    val granted = canUseRecordedGrant(state.grant)
                    val writable = granted && state.grant.returnedModes == 3
                    Location(state.activation(), leaf, !granted, selectedRecipeWritable = writable,
                        defaultCopy = observedDefaultCopy(state.takeIf { writable }), selectedTreeUri = state.grant.exactUri)
                }
            }
        }
    }

    private fun observedDefaultCopy(selected: LocalSelectedLibraryAuthority.Selected.Folder?): DefaultCopyStatus {
        val files = app.filesDir.canonicalFile.toPath()
        if (!Files.notExists(files.resolve(DEFAULT_LIBRARY_RETIREMENT), NOFOLLOW_LINKS)) {
            val removed = try { LocalDefaultOriginalRetirement.recordedRemoved(files) }
            catch (_: IOException) { false }
            catch (_: IllegalArgumentException) { false }
            return if (removed) DefaultCopyStatus.Removed else DefaultCopyStatus.Unconfirmed
        }
        val eligible = selected != null && try {
            LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode)
                .acknowledgedDefaultMove(selected, verifyCatalog = false) {} != null
        } catch (_: IOException) { false }
        catch (_: DirectoryIteratorException) { false }
        return if (eligible) DefaultCopyStatus.Reviewable else DefaultCopyStatus.Retained
    }

    /** The application holds the closed-Default admission gate throughout review and the separate affirmative action. */
    suspend fun prepareDefaultRetirement(scratch: File, issuedAt: LibraryActivation): DefaultRetirementReview =
        DefaultRetirementReview(issuedAt, verifyDefaultRetirement(scratch, issuedAt, null))

    suspend fun retireDefaultOriginal(scratch: File, review: DefaultRetirementReview) {
        verifyDefaultRetirement(scratch, review.issuedAt, review)
    }

    private suspend fun verifyDefaultRetirement(
        scratch: File, issuedAt: LibraryActivation, review: DefaultRetirementReview?,
    ): AndroidDefaultOriginalRetirement.Proof = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lease ->
            val (authority, before) = readSelectionOnIo(allowBootstrap = false) ?: activationChanged()
            val selected = before as? LocalSelectedLibraryAuthority.Selected.Folder ?: folderNotSelected()
            if (selected.activation() != issuedAt || selected.grant.returnedModes != 3) activationChanged()
            val source = AndroidDefaultSourceScope(files).scope
            suspend fun verify(sourceLoan: DefaultSourceScope.Lease): AndroidDefaultOriginalRetirement.Proof {
                fun requireCurrent() {
                    coroutineContext.ensureActive()
                    lease.requireCurrent(files)
                    sourceLoan.requireCurrent()
                    if (authority.read() != selected) activationChanged()
                    if (!canUseRecordedGrant(selected.grant)) reconnect()
                }
                requireCurrent()
                RoomSelectedLibraryMerge.requireNoUnsettledMove(files, selected, ::requireCurrent)
                requireCurrent()
                if (review != null && !review.claim()) throw IOException("This retirement confirmation was already used")
                return AndroidDefaultOriginalRetirement(app, files, scratch)
                    .verify(selected, lease, sourceLoan, ::requireCurrent, review?.proof)
            }
            if (review == null) source.read { verify(it) } else source.exclusive { verify(it) }
        }
    }

    /** Write a fresh backup of the exact selected generation; never advance the source pointer or retain the destination grant. */
    suspend fun exportSelectedBackup(scratchDirectory: File, request: LibraryFolderExportRequest): LibraryFolderExportReceipt =
        withContext(Dispatchers.IO) {
            if (request.access != AndroidLibraryWritableFolder.Access.LIVE_FILES_RESULT) {
                throw IOException("Selected backup requires the live Files result")
            }
            val (authority, observed) = readSelectionOnIo(allowBootstrap = false) ?: folderNotSelected()
            val selected = when (observed) {
                is LocalSelectedLibraryAuthority.Selected.Folder -> observed
                is LocalSelectedLibraryAuthority.Selected.Reconnect -> reconnect()
                is LocalSelectedLibraryAuthority.Selected.Default -> folderNotSelected()
            }
            if (selected.activation() != request.issuedAt) activationChanged()
            val from = Uri.parse(selected.grant.exactUri)
            val destination = Uri.parse(request.selected.exactUri)
            AndroidLibraryTreeRead.selectedBackupSeparationHint(from, destination)
            val files = app.filesDir.toPath().toRealPath()
            val location = selected.selection.location as? ActiveLibraryFence.Location.Folder ?: reconnect()
            val verification = location.verificationSha256 ?: reconnect()
            val reader = AndroidLibraryTreeRead(app, scratchDirectory)
            withSelectedLibraryWriteLane(files) { lease ->
                AndroidLibraryBackupHistory(app).withLane { backupFiles ->
                    if (backupFiles != files) throw IOException("The private backup owner changed")
                    val checkpoint = { coroutineContext.ensureActive(); lease.requireCurrent(files) }
                    fun requireCurrent() {
                        checkpoint()
                        if (authority.read() != selected) activationChanged()
                        if (!canUseRecordedGrant(selected.grant)) reconnect()
                    }
                    requireCurrent()
                    RoomSelectedLibraryMerge.requireNoUnsettledMove(files, selected, ::requireCurrent)
                    val attempt = RoomLibraryFolderBackupAttempt(files, request, checkpoint, ::requireCurrent)
                    val available = AndroidLibraryWritableFolder(app).availableFromFilesResult(destination)
                    reader.useSelectedBackupSource(from, selected.expectedGeneration, destination, ::requireCurrent) { snapshot, root, publish ->
                        val source = LibraryFolderExportRecords.SelectedSource(selected.grant.grantId, selected.expectedGeneration.id,
                            verification, selectedMergeRootKey(from, root))
                        attempt.write(available, selectedSource = source, prepare = { closed ->
                            RoomLibraryExportInput.prepareSelected(app, snapshot, closed, checkpoint)
                        }) { publication, _ -> publish(publication) }
                    }
                }
            }
        }

    /** An opaque preview is tied to the issuing activation and a physical, fully verified writable Files tree. */
    class ExistingFolderPreview internal constructor(
        internal val issuing: LibraryActivation, internal val tree: Uri, internal val verified: AndroidLibraryTreeRead.Verified,
    ) {
        val albums: Int get() = verified.albums
        val scans: Int get() = verified.scans
    }

    sealed interface FolderPreview {
        class Existing internal constructor(val token: ExistingFolderPreview) : FolderPreview
        class Empty internal constructor(
            internal val issuing: LibraryActivation, internal val tree: Uri, internal val root: AndroidLibraryDescriptorAncestry.Observation,
        ) : FolderPreview {
            private val available = java.util.concurrent.atomic.AtomicBoolean(true)
            internal fun claim(): Boolean = available.compareAndSet(true, false)
        }
    }

    suspend fun prepareFolder(scratchDirectory: File, issuedAt: LibraryActivation, tree: Uri): FolderPreview {
        val (_, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (before.activation() != issuedAt) activationChanged()
        val root = AndroidEmptyLibraryFolder(app, scratchDirectory).observeEmpty(tree)
        return if (root == null) FolderPreview.Existing(prepareOpenExistingFolder(scratchDirectory, issuedAt, tree))
        else FolderPreview.Empty(issuedAt, tree, root)
    }

    suspend fun prepareOpenExistingFolder(scratchDirectory: File, issuedAt: LibraryActivation, tree: Uri): ExistingFolderPreview {
        val (authority, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (before.activation() != issuedAt) activationChanged()
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        return ExistingFolderPreview(issuedAt, tree, reader.verifyRecipeEditTarget(tree) { if (authority.read() != before) activationChanged() })
    }

    /** Reconnect only the exact tree, at the recorded generation or its verified interrupted publication. */
    suspend fun reconnectSelectedFolder(
        scratchDirectory: File, issuedAt: LibraryActivation, tree: Uri, allowImportRecovery: Boolean = false,
        allowSuccessor: Boolean = true, beforePointerReplace: () -> Unit = {},
    ): LibraryActivation {
        val (authority, current) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (current.activation() != issuedAt) activationChanged()
        val selected = current as? LocalSelectedLibraryAuthority.Selected.Folder ?: reconnect()
        if (selected.grant.exactUri != tree.toString()) reconnect()
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        val samePopulatedBinding = withContext(Dispatchers.IO) {
            val files = app.filesDir.toPath().toRealPath()
            withSelectedLibraryWriteLane(files) { lease ->
                fun requireCurrent() {
                    coroutineContext.ensureActive()
                    lease.requireCurrent(files)
                    if (authority.read() != selected) activationChanged()
                    if (!canUseRecordedGrant(selected.grant)) reconnect()
                }
                val journal = LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode)
                val move = journal.inspect(selected.expectedGeneration.id, ::requireCurrent)?.requirePendingReconnect(selected)
                    ?: return@withSelectedLibraryWriteLane null
                // Same-binding Reconnect has no completion, acknowledgment, grant or pointer-write authority.
                reader.requireCurrentWritableTip(tree, selected.expectedGeneration, move.merge.destinationRootKey,
                    ::requireCurrent, move.merge.destination)
                requireCurrent()
                selected.activation()
            }
        }
        if (samePopulatedBinding != null) return samePopulatedBinding
        return reconnectRecordedRecipe(issuedAt, verifyRemembered = {
            reader.verifyRememberedRevision(selected, authority)
        }, recoverVerified = {
            if (!allowSuccessor) throw LibraryTreeUnavailable("The remembered library selection cannot be advanced")
            reader.recoverInterruptedImport(selected, authority, beforePointerReplace, allowImportRecovery)
                ?: reader.recoverInterruptedRecipeSuccessor(issuedAt, selected, beforePointerReplace)
        })
    }

    /** An explicit action, never a recovery fallback for interrupted selected-folder work. */
    suspend fun returnToDefault(issuedAt: LibraryActivation, scratchDirectory: File = File(app.filesDir, "library-working-scratch")): LibraryActivation = withContext(Dispatchers.IO) {
        val (authority, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (before.activation() != issuedAt || before is LocalSelectedLibraryAuthority.Selected.Default) activationChanged()
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lease ->
            fun requireCurrent() {
                coroutineContext.ensureActive()
                lease.requireCurrent(files)
                if (authority.read() != before) activationChanged()
            }
            requireCurrent()
            val source = before as? LocalSelectedLibraryAuthority.Selected.Folder ?: reconnect()
            RoomSelectedLibraryMerge.requireNoUnsettledMove(files, source, ::requireCurrent)
            AndroidLibraryTreeRead(app, scratchDirectory).settleAcquisitionBeforeDeparture(source, authority, lease, ::requireCurrent)
            val database = app.getDatabasePath("pristinepage.db")
            if (!java.nio.file.Files.isRegularFile(database.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("The original default database is unavailable")
            }
            authority.returnToDefault(before.selection, ::requireCurrent).activation()
        }
    }

    class SelectedImportPreview internal constructor(
        internal val operation: String, internal val issuedAt: LibraryActivation,
        internal val issuing: LocalSelectedLibraryAuthority.Selected.Folder,
        internal val destination: AndroidLibraryTreeRead.PairInput, internal val source: AndroidLibraryTreeRead.PairInput,
        val hasAlbums: Boolean,
    )

    /** No destination changes. The closed dry run authenticates both read-only inventories and the deduplicated transfer budget. */
    suspend fun prepareSelectedImport(scratchDirectory: File, issuedAt: LibraryActivation, source: Uri): SelectedImportPreview {
        val (authority, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (before.activation() != issuedAt) activationChanged()
        val selected = before as? LocalSelectedLibraryAuthority.Selected.Folder ?: folderNotSelected()
        requireDistinctLibraryImportSource(selected.grant.exactUri, source.toString())
        if (selected.grant.returnedModes != 3) reconnect()
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        val tree = Uri.parse(selected.grant.exactUri)
        fun requireActive() { if (authority.read() != selected) activationChanged() }
        val target = reader.verifyRecipeEditTarget(tree, selected.expectedGeneration, ::requireActive)
        val operation = UUID.randomUUID().toString()
        val preview = RoomLibraryTreeMergePreflight(app, scratchDirectory).verify(operation,
            reader.confirmedWritableInput(target), AndroidLibraryTreeRead.PairInput(source), forImport = true, requireAuthority = ::requireActive)
        reader.requireConfirmedRoot(target, checkNotNull(preview.plan.destination.root))
        return SelectedImportPreview(operation, issuedAt, selected, preview.plan.destination, preview.plan.incoming, target.albums > 0)
    }

    /** The accepted merge advances a generation in the same root; the incoming Files tree is never writable here. */
    suspend fun importIntoSelected(scratchDirectory: File, preview: SelectedImportPreview,
        beforeProviderMutation: () -> Unit = {},
    ): LibraryActivation = importIntoSelectedBound(scratchDirectory, preview, beforeProviderMutation)

    internal suspend fun importIntoSelectedBound(scratchDirectory: File, preview: SelectedImportPreview,
        beforeProviderMutation: () -> Unit = {}, beforePointerReplace: () -> Unit = {},
    ): LibraryActivation = withContext(Dispatchers.IO) {
        val (authority, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        val selected = preview.issuing
        if (before != selected || selected.activation() != preview.issuedAt) activationChanged()
        selected.requireExact(preview.destination.tree.toString(), checkNotNull(preview.destination.expected))
        fun requireActive() {
            coroutineContext.ensureActive()
            if (authority.read() != selected) activationChanged()
            if (!canUseRecordedGrant(selected.grant)) reconnect()
        }
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        RoomSelectedLibraryMerge(app, scratchDirectory).appendAndAdopt(preview.operation, preview.destination, preview.source, ::requireActive,
            prepare = { lease -> reader.requireCurrentRecipeSettlement(selected, authority, lease, ::requireActive) },
            importIssuer = selected, beforeFirstMutation = beforeProviderMutation) { published, requireLane, receipt ->
            receipt.requireCurrent()
            val verified = reader.verifyRecipeEditTarget(preview.destination.tree, published, ::requireActive)
            reader.requireConfirmedRoot(verified, checkNotNull(preview.destination.root))
            val next = reader.openConfirmedFolder(verified, { requireLane(); requireActive() }, selected.expectedGeneration) { generation, checkDestination ->
                authority.advanceOrReadVerifiedFolderGeneration(selected, generation, beforePointerReplace) {
                    checkDestination()
                    receipt.requireCurrent()
                }
            }
            requireLane()
            if (authority.read() != next || !canUseRecordedGrant(next.grant)) reconnect()
            next.activation()
        }
    }

    /** Settings calls this after dispatch but before releasing its transition lock and publishing success. */
    suspend fun confirmWritableFolderLocation(expected: LibraryActivation, verifyEmptyMoveIn: File? = null): Location =
        confirmWritableFolderLocation(expected, verifyEmptyMoveIn) { files, selected, requireCurrent ->
            LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode).acknowledgedDestinationRoot(selected, requireCurrent) to null
        }

    suspend fun confirmReconnectedFolderLocation(expected: LibraryActivation, scratch: File): Location =
        confirmWritableFolderLocation(expected, scratch) { files, selected, requireCurrent ->
            LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode)
                .inspect(selected.expectedGeneration.id, requireCurrent)?.requirePendingReconnect(selected)?.merge?.let {
                    it.destinationRootKey to it.destination
                }
        }

    suspend fun confirmPopulatedMoveLocation(expected: LibraryActivation, scratch: File): Location =
        confirmWritableFolderLocation(expected, scratch) { files, selected, requireCurrent ->
            val journal = LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode)
            val receipt = journal.inspect(selected.expectedGeneration.id, requireCurrent)
            if (receipt?.acknowledged != true || receipt.intent.adopted != selected) throw IOException("No exact populated Move acknowledgment")
            if (defaultMoveSourceRootKey(app, files) != receipt.intent.merge.incomingRootKey) throw IOException("The Default Move source changed")
            receipt.intent.merge.destinationRootKey to receipt.intent.merge.destination
        }

    private suspend fun confirmWritableFolderLocation(expected: LibraryActivation, verifyMoveIn: File?,
        requireMoveRoot: (Path, LocalSelectedLibraryAuthority.Selected.Folder, () -> Unit) -> Pair<String, LibraryGeneration?>?,
    ): Location = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lease ->
            val (authority, selected) = readSelectionOnIo(allowBootstrap = false) ?: activationChanged()
            if (selected !is LocalSelectedLibraryAuthority.Selected.Folder || selected.activation() != expected) activationChanged()
            val job = coroutineContext
            fun requireCurrent() {
                job.ensureActive()
                lease.requireCurrent(files)
                if (authority.read() != selected) activationChanged()
                if (selected.grant.returnedModes != 3 || !canUseRecordedGrant(selected.grant)) reconnect()
            }
            if (verifyMoveIn != null) {
                requireCurrent()
                requireMoveRoot(files, selected, ::requireCurrent)?.let { (key, prior) ->
                    AndroidLibraryTreeRead(app, verifyMoveIn).requireCurrentWritableTip(Uri.parse(selected.grant.exactUri),
                        selected.expectedGeneration, key, ::requireCurrent, prior)
                }
            }
            confirmSelectedImportPresentation(read = {
                job.ensureActive()
                lease.requireCurrent(files)
                authority.read()
            }, expected = selected) {
                requireCurrent()
                val leaf = AndroidLibraryTreeRead.localTreeDocumentId(Uri.parse(selected.grant.exactUri))?.substringAfter(':') ?: reconnect()
                Location(expected, leaf, needsReconnect = false, selectedRecipeWritable = true, defaultCopy = observedDefaultCopy(selected))
            }
        }
    }

    class SelectedMovePreview internal constructor(
        internal val operation: String, internal val issuing: LocalSelectedLibraryAuthority.Selected.Folder,
        internal val destination: AndroidLibraryTreeRead.PairInput, internal val source: AndroidLibraryTreeRead.PairInput,
    ) {
        private val available = AtomicBoolean(true)
        internal fun claim(): Boolean = available.compareAndSet(true, false)
    }

    class DefaultPopulatedMovePreview internal constructor(
        val issuedAt: LibraryActivation, internal val operation: String,
        internal val issuing: LocalSelectedLibraryAuthority.Selected.Default, internal val destination: AndroidLibraryTreeRead.PairInput,
    ) {
        private val available = AtomicBoolean(true)
        internal fun claim(): Boolean = available.compareAndSet(true, false)
    }

    /** This review carries an exact Files predecessor and physical root but has no writer or Default graph authority. */
    suspend fun prepareDefaultPopulatedMove(target: ExistingFolderPreview): DefaultPopulatedMovePreview {
        if (selectedMoveStatus(target.issuing) != SelectedMoveStatus.Clear) throw IOException("An earlier Move needs attention")
        val source = readSelection(allowBootstrap = false)?.selected as? LocalSelectedLibraryAuthority.Selected.Default ?: activationChanged()
        if (source.activation() != target.issuing || target.issuing.number == Long.MAX_VALUE) activationChanged()
        val destination = AndroidLibraryTreeRead(app, app.filesDir).confirmedWritableInput(target.verified)
        return DefaultPopulatedMovePreview(target.issuing, UUID.randomUUID().toString(), source, destination)
    }

    /** A distinct confirmation over two verified roots. Preparing it writes neither folder. */
    suspend fun prepareSelectedMove(scratchDirectory: File, target: ExistingFolderPreview): SelectedMovePreview {
        if (selectedMoveStatus(target.issuing) != SelectedMoveStatus.Clear) {
            throw IOException("An earlier Move needs attention before starting another")
        }
        val (authority, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (before.activation() != target.issuing) activationChanged()
        val source = before as? LocalSelectedLibraryAuthority.Selected.Folder ?: folderNotSelected()
        if (source.grant.returnedModes != 3 || !canUseRecordedGrant(source.grant)) reconnect()
        if (source.activation().number == Long.MAX_VALUE || source.grant.exactUri == target.tree.toString()) {
            throw IOException("The confirmed folders cannot be used for Move")
        }
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        val operation = UUID.randomUUID().toString()
        val preview = RoomLibraryTreeMergePreflight(app, scratchDirectory).verify(operation, reader.confirmedWritableInput(target.verified),
            AndroidLibraryTreeRead.PairInput(Uri.parse(source.grant.exactUri), source.expectedGeneration)) {
            if (authority.read() != source) activationChanged()
        }
        return SelectedMovePreview(operation, source, preview.plan.destination, preview.plan.incoming)
    }

    suspend fun confirmSelectedMove(scratchDirectory: File, preview: SelectedMovePreview,
        retainDestination: () -> Unit,
    ): LibraryActivation = moveToSelectedFolder(scratchDirectory, preview, retainDestination, acknowledge = true)

    /** The isolated death witness can interrupt the exact swap without minting an acknowledgment or retrying. */
    internal suspend fun moveToSelectedFolder(
        scratchDirectory: File, preview: SelectedMovePreview, beforeProviderMutation: () -> Unit = {},
        acknowledge: Boolean = false, onPointerVerified: (LibraryActivation) -> Unit = {}, beforePointerReplace: () -> Unit = {},
    ): LibraryActivation = withContext(Dispatchers.IO) {
        val (authority, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (before != preview.issuing) activationChanged()
        val source = preview.issuing
        val generation = checkNotNull(preview.destination.expected)
        source.requireExact(preview.source.tree.toString(), checkNotNull(preview.source.expected))
        val sourceRoot = preview.source.root
        val destinationRoot = preview.destination.root
        if (source.grant.returnedModes != 3 || source.grant.exactUri == preview.destination.tree.toString() ||
            sourceRoot == null || destinationRoot == null || source.activation().number == Long.MAX_VALUE
        ) throw IOException("Move requires an exact, distinct source and destination")
        val destinationGrant = LibraryFolderGrantRecord(UUID.randomUUID().toString(), preview.destination.tree.toString(), 3)
        val move = SelectedLibraryMoveIntent(preview.operation, source.activation().number, selectedMergeRootKey(preview.source.tree, sourceRoot),
            selectedMergeRootKey(preview.destination.tree, destinationRoot), source.grant, destinationGrant, source.expectedGeneration, generation,
            bootCount = selectedMoveBootCount() ?: throw IOException("Cannot observe the current Android boot"))
        fun requireSelection(expected: LocalSelectedLibraryAuthority.Selected.Folder) {
            coroutineContext.ensureActive()
            if (authority.read() != expected) activationChanged()
            // The merge calls this again under its lease immediately before private attempt allocation.
            if (!canUseRecordedGrant(source.grant) || !canUseRecordedGrant(destinationGrant)) reconnect()
        }
        val requireSource = { requireSelection(source) }
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        val files = app.filesDir.toPath().toRealPath()
        RoomSelectedLibraryMerge(app, scratchDirectory).appendAndAdopt(preview.operation, preview.destination, preview.source, requireSource,
            prepare = { lease ->
                if (!preview.claim()) throw IOException("The Move confirmation was already used")
                reader.requireCurrentRecipeSettlement(source, authority, lease, requireSource)
            }, move = move, beforeFirstMutation = beforeProviderMutation) { published, requireLane, _ ->
            if (published.id != preview.operation || published.libraryId != generation.libraryId || published.predecessorId != generation.id ||
                published.catalogSchema != generation.catalogSchema
            ) {
                throw IOException("The Move publication did not extend the confirmed destination")
            }
            var adopted: LocalSelectedLibraryAuthority.Selected.Folder? = null
            val requireCutover = { requireLane(); requireSelection(adopted ?: source) }
            val next = reader.reopenSelectedMove(preview.destination.copy(expected = published), preview.source, move, requireCutover) { verified, checkRoots ->
                authority.switchVerifiedFolder(source, destinationGrant, verified, ::androidPrivateLibraryNode, beforePointerReplace, checkRoots)
                    .also { adopted = it }
            }
            // A late write-grant refusal withholds delivery; it must not restore the old pointer or replay the merge.
            onPointerVerified(next.activation())
            requireCutover()
            if (acknowledge) {
                val receipt = RoomSelectedLibraryMerge.inspectCompletedMove(files, move.operation, requireLane)
                    ?.takeIf { it.move == move && it.intent.candidate == published }
                    ?: throw IOException("The exact completed Move is unavailable")
                reader.withSelectedMoveAcknowledgmentRoots(move, requireCutover) { checkPhysicalRoots ->
                    RoomSelectedLibraryMerge.acknowledgeMove(files, receipt, next, requireLane) {
                        requireSelectedMoveAcknowledgment(move.bootCount, ::selectedMoveBootCount, requireCutover, checkPhysicalRoots)
                    }
                }
            }
            requireCutover()
            next.activation()
        }
    }

    /** An explicit Settings recovery consumes only the exact retained receipt, not a new Files selection. */
    suspend fun recoverSelectedMove(scratchDirectory: File, issuedAt: LibraryActivation, operation: String): LibraryActivation? =
        recoverDefaultPopulatedMove(scratchDirectory, issuedAt, operation, null)?.also {
            confirmPopulatedMoveLocation(it, scratchDirectory)
        } ?: recoverEmptyMove(scratchDirectory, issuedAt, operation, null)?.also {
            confirmWritableFolderLocation(it, verifyEmptyMoveIn = scratchDirectory)
        }
            ?: recoverSelectedMoveBound(scratchDirectory, operation, issuedAt)

    internal suspend fun recoverSelectedMove(scratchDirectory: File, operation: String): LibraryActivation? =
        recoverSelectedMoveBound(scratchDirectory, operation, null)

    private suspend fun recoverSelectedMoveBound(scratchDirectory: File, operation: String,
        issuedAt: LibraryActivation?,
    ): LibraryActivation? = withContext(Dispatchers.IO) {
        requireOpaqueId(operation)
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lease ->
            fun requireLease() {
                coroutineContext.ensureActive()
                lease.requireCurrent(files)
            }
            requireLease()
            val (authority, selection) = readSelectionOnIo(allowBootstrap = false) ?: return@withSelectedLibraryWriteLane null
            val current = selection as? LocalSelectedLibraryAuthority.Selected.Folder ?: return@withSelectedLibraryWriteLane null
            if (issuedAt != null && issuedAt != current.activation()) activationChanged()
            val receipt = (if (issuedAt == null) RoomSelectedLibraryMerge.inspectCompletedMove(files, operation, ::requireLease)
                else RoomSelectedLibraryMerge.discoverMove(files, current, ::requireLease)?.takeIf {
                    it.completed && it.intent.candidate.id == operation
                }) ?: return@withSelectedLibraryWriteLane null
            val move = checkNotNull(receipt.move)
            val boot = selectedMoveBootCount()
            val recovery = move.recovery(receipt, current, boot) ?: return@withSelectedLibraryWriteLane null
            var expected = current
            fun requireSelection() {
                requireLease()
                if (authority.read() != expected) activationChanged()
                if (!canUseRecordedGrant(move.sourceGrant) || !canUseRecordedGrant(move.destinationGrant)) reconnect()
            }
            fun requireEvidence() {
                requireSelection()
                if (selectedMoveBootCount() != boot || RoomSelectedLibraryMerge.inspectCompletedMove(files, operation, ::requireLease) != receipt) {
                    throw IOException("The completed Move evidence changed")
                }
                requireSelection()
            }
            requireSelection()
            val reader = AndroidLibraryTreeRead(app, scratchDirectory)
            val destination = AndroidLibraryTreeRead.PairInput(Uri.parse(move.destinationGrant.exactUri), recovery.child)
            val source = AndroidLibraryTreeRead.PairInput(Uri.parse(move.sourceGrant.exactUri), move.source)
            val adopted = reader.reopenSelectedMove(destination, source, move, ::requireSelection) { child, checkRoots ->
                when (recovery) {
                    is SelectedLibraryMoveIntent.Recovery.AdoptVerifiedChild ->
                        authority.switchVerifiedFolder(expected, move.destinationGrant, child, ::androidPrivateLibraryNode) {
                            requireEvidence()
                            checkRoots()
                        }.also { expected = it }
                    is SelectedLibraryMoveIntent.Recovery.VerifyAdoptedChild -> {
                        requireEvidence()
                        checkRoots()
                        expected
                    }
                }
            }
            requireEvidence()
            if (issuedAt != null) {
                reader.withSelectedMoveAcknowledgmentRoots(move, ::requireSelection) { checkPhysicalRoots ->
                    RoomSelectedLibraryMerge.acknowledgeMove(files, receipt, adopted, ::requireLease) {
                        requireSelectedMoveAcknowledgment(boot, ::selectedMoveBootCount, ::requireSelection, checkPhysicalRoots)
                    }
                }
            }
            requireSelection()
            adopted.activation()
        }
    }

    private fun selectedMoveBootCount(): Int? = try {
        Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0).takeIf { it > 0 }
    } catch (_: SecurityException) { null }

    suspend fun confirmEmptySelectedMove(scratch: File, preview: FolderPreview.Empty, retainDestination: () -> Unit,
        beforePointerReplace: () -> Unit = {},
    ): LibraryActivation = confirmEmptyMove(scratch, preview, retainDestination, beforePointerReplace, null)

    internal suspend fun confirmEmptyMove(scratch: File, preview: FolderPreview.Empty, retainDestination: () -> Unit,
        beforePointerReplace: () -> Unit, defaultSource: DefaultEmptyMoveSource?,
    ): LibraryActivation = withContext(Dispatchers.IO) {
        val (authority, before) = readSelectionOnIo(allowBootstrap = false) ?: activationChanged()
        if (before.activation() != preview.issuing || preview.issuing.number == Long.MAX_VALUE ||
            (before is LocalSelectedLibraryAuthority.Selected.Default) != (defaultSource != null)
        ) activationChanged()
        if (before is LocalSelectedLibraryAuthority.Selected.Reconnect) reconnect()
        val boot = selectedMoveBootCount() ?: throw IOException("Cannot observe the current Android boot")
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lane ->
            withDefaultMoveScope(defaultSource?.sourceScope) { requireSource ->
                fun requireIssuer() {
                    coroutineContext.ensureActive()
                    lane.requireCurrent(files)
                    requireSource()
                    if (authority.read() != before || selectedMoveBootCount() != boot) activationChanged()
                    if (before is LocalSelectedLibraryAuthority.Selected.Folder && !canUseRecordedGrant(before.grant)) reconnect()
                }
                requireIssuer()
                defaultSource?.requireUnfinishedWorkClear?.invoke()
                requireNoUnsettledDefaultPopulatedMove(files, before, ::requireIssuer)
                val mover = AndroidEmptyLibraryMove(app, scratch, files)
                if (mover.attempts.pending(before, ::requireIssuer) != null) throw IOException("An earlier Move needs attention")
                if (before is LocalSelectedLibraryAuthority.Selected.Folder) {
                    RoomSelectedLibraryMerge.requireNoUnsettledMove(files, before, ::requireIssuer)
                    val prior = Uri.parse(before.grant.exactUri)
                    AndroidLibraryTreeRead.selectedBackupSeparationHint(prior, preview.tree)
                    AndroidLibraryTreeRead(app, scratch).requireCurrentRecipeSettlement(before, authority, lane, ::requireIssuer)
                }
                if (AndroidEmptyLibraryFolder(app, scratch).observeEmpty(preview.tree) != preview.root) {
                    throw IOException("The confirmed empty folder changed")
                }
                if (!preview.claim()) throw IOException("The Move confirmation was already used")
                val receipt = mover.publish(before, preview, UUID.randomUUID().toString(), boot, defaultSource, ::requireIssuer, retainDestination)
                finishEmptyMove(mover, authority, before, receipt, lane, defaultSource, requireSource, beforePointerReplace)
            }
        }
    }

    internal suspend fun confirmDefaultPopulatedMove(scratch: File, preview: DefaultPopulatedMovePreview, source: DefaultPopulatedMoveSource,
        retainDestination: () -> Unit, beforePointerReplace: () -> Unit,
    ): LibraryActivation = withContext(Dispatchers.IO) {
        val (authority, current) = readSelectionOnIo(allowBootstrap = false) ?: activationChanged()
        val issuing = preview.issuing
        if (current != issuing || issuing.activation() != preview.issuedAt) activationChanged()
        val files = app.filesDir.toPath().toRealPath()
        val boot = selectedMoveBootCount() ?: throw IOException("Cannot observe the current Android boot")
        withSelectedLibraryWriteLane(files) { lane ->
            source.sourceScope.exclusive { sourceLoan ->
                fun requireIssuing() {
                    coroutineContext.ensureActive()
                    lane.requireCurrent(files)
                    sourceLoan.requireCurrent()
                    if (authority.read() != issuing || selectedMoveBootCount() != boot) activationChanged()
                }
                requireIssuing()
                source.requireUnfinishedWorkClear()
                LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode).requireClear(issuing, ::requireIssuing)
                val mover = AndroidDefaultPopulatedMove(app, scratch, files)
                if (mover.journal.pending(issuing, ::requireIssuing) != null || !preview.claim()) throw IOException("The Move cannot start")
                val receipt = mover.publish(issuing, preview.destination, preview.operation, boot, source, ::requireIssuing, retainDestination)
                finishDefaultPopulatedMove(mover, files, lane, authority, issuing, receipt, source, sourceLoan::requireCurrent, beforePointerReplace)
            }
        }
    }

    internal suspend fun recoverDefaultPopulatedMove(scratch: File, issuedAt: LibraryActivation, operation: String,
        source: DefaultPopulatedMoveSource?,
    ): LibraryActivation? = withContext(Dispatchers.IO) {
        requireOpaqueId(operation)
        val (authority, current) = readSelectionOnIo(allowBootstrap = false) ?: return@withContext null
        if (current.activation() != issuedAt) activationChanged()
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lane ->
            val mover = AndroidDefaultPopulatedMove(app, scratch, files)
            fun requireCurrent() {
                coroutineContext.ensureActive()
                lane.requireCurrent(files)
                if (authority.read() != current) activationChanged()
            }
            val receipt = mover.journal.pending(current, ::requireCurrent) ?: return@withSelectedLibraryWriteLane null
            if (receipt.intent.merge.candidate.id != operation) throw IOException("A different Move needs attention")
            LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode).requireClear(current, ::requireCurrent)
            withDefaultMoveScope(source?.sourceScope) { requireSource ->
                finishDefaultPopulatedMove(mover, files, lane, authority, current, receipt, source, requireSource) {}
            }
        }
    }

    private suspend fun finishDefaultPopulatedMove(mover: AndroidDefaultPopulatedMove, files: Path, lane: SelectedLibraryWriteLease,
        authority: LocalSelectedLibraryAuthority, current: LocalSelectedLibraryAuthority.Selected, receipt: LocalDefaultPopulatedMoveJournal.Receipt,
        source: DefaultPopulatedMoveSource?, requireSource: () -> Unit, beforePointerReplace: () -> Unit,
    ): LibraryActivation {
        val intent = receipt.intent
        val stillIssuing = intent.canAdoptFrom(current, selectedMoveBootCount())
        if (!receipt.completed || receipt.acknowledged || receipt.keptDefault ||
            (stillIssuing && source == null) || (!stillIssuing && current != intent.adopted)
        ) throw IOException("The retained Move cannot be completed on this boot")
        val job = kotlinx.coroutines.currentCoroutineContext()
        var expected = current
        fun requireCurrent() {
            job.ensureActive()
            lane.requireCurrent(files)
            requireSource()
            if (authority.read() != expected || selectedMoveBootCount() != intent.boot) activationChanged()
            if (!canUseRecordedGrant(intent.destinationGrant)) reconnect()
        }
        requireCurrent()
        if (stillIssuing) source?.requireUnfinishedWorkClear?.invoke()
        mover.reopen(receipt, if (stillIssuing) source else null, ::requireCurrent) { child, requireLive ->
            fun requireCutover() {
                requireSource()
                mover.journal.requireExact(receipt, ::requireCurrent)
                requireLive()
            }
            requireCutover()
            if (stillIssuing) {
                try {
                    authority.chooseFolder(current.selection, intent.adopted.selection, intent.destinationGrant, child, {
                        beforePointerReplace()
                        requireCutover()
                    },
                        ::androidPrivateLibraryNode, ::requireCutover)
                } catch (failure: IOException) {
                    if (authority.read() != intent.adopted) throw failure
                }
                expected = intent.adopted
            }
            requireCurrent()
            intent.adopted
        }
        requireSource()
        mover.acknowledge(receipt, intent.adopted, ::requireCurrent)
        requireCurrent()
        return intent.adopted.activation()
    }

    internal suspend fun recoverEmptyMove(scratch: File, issuedAt: LibraryActivation, operation: String, defaultSource: DefaultEmptyMoveSource?):
        LibraryActivation? = withContext(Dispatchers.IO) {
        requireOpaqueId(operation)
        val (authority, current) = readSelectionOnIo(allowBootstrap = false) ?: return@withContext null
        if (current.activation() != issuedAt) activationChanged()
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lane ->
            requireNoUnsettledDefaultPopulatedMove(files, current) { coroutineContext.ensureActive(); lane.requireCurrent(files) }
            val mover = AndroidEmptyLibraryMove(app, scratch, files)
            val receipt = mover.attempts.pending(current) { coroutineContext.ensureActive(); lane.requireCurrent(files) }
                ?: return@withSelectedLibraryWriteLane null
            if (receipt.intent.generation.id != operation) throw IOException("A different Move needs attention")
            withDefaultMoveScope(defaultSource?.sourceScope) { requireSource ->
                finishEmptyMove(mover, authority, current, receipt, lane, defaultSource, requireSource) {}
            }
        }
    }

    private suspend fun finishEmptyMove(mover: AndroidEmptyLibraryMove, authority: LocalSelectedLibraryAuthority,
        current: LocalSelectedLibraryAuthority.Selected, receipt: LocalMoveToEmptyAttempts.Receipt,
        lane: SelectedLibraryWriteLease, defaultSource: DefaultEmptyMoveSource?, requireSource: () -> Unit, beforePointerReplace: () -> Unit,
    ): LibraryActivation {
        val intent = receipt.intent
        val boot = selectedMoveBootCount()
        val recovery = receipt.recovery(current, boot) ?: throw IOException("The retained Move cannot be completed on this boot")
        val files = app.filesDir.toPath().toRealPath()
        var expected = current
        val job = kotlinx.coroutines.currentCoroutineContext()
        fun requireCurrent() {
            job.ensureActive()
            lane.requireCurrent(files)
            requireSource()
            if (authority.read() != expected || selectedMoveBootCount() != boot) activationChanged()
            if (!canUseRecordedGrant(intent.destination) ||
                (intent.issuer as? LocalSelectedLibraryAuthority.Selected.Folder)?.let { !canUseRecordedGrant(it.grant) } == true) reconnect()
        }
        val stillIssuing = recovery == LibraryMoveToEmptyIntent.Recovery.Adopt
        if (stillIssuing && intent.issuer is LocalSelectedLibraryAuthority.Selected.Default && defaultSource == null) {
            throw IOException("The issuing Default graph is not held")
        }
        if (stillIssuing) defaultSource?.requireUnfinishedWorkClear?.invoke()
        val adopted = mover.independentlyReopen(receipt, stillIssuing, defaultSource, ::requireCurrent) { generation, requireLive ->
            fun requireCutover() {
                requireSource()
                mover.attempts.requireExact(receipt, ::requireCurrent)
                requireLive()
            }
            requireCutover()
            if (stillIssuing) {
                try {
                    authority.chooseFolder(current.selection, intent.adopted.selection, intent.destination, generation, {
                        beforePointerReplace()
                        requireCutover()
                    },
                        ::androidPrivateLibraryNode, ::requireCutover)
                } catch (failure: IOException) {
                    if (authority.read() != intent.adopted) throw failure
                }
                expected = intent.adopted
            }
            requireCurrent()
            intent.adopted
        }
        // Rebind the physical roots and verify the exact child again under a fresh read-only scope.
        requireSource()
        mover.acknowledge(receipt, adopted, ::requireCurrent)
        requireCurrent()
        return adopted.activation()
    }

    /** Selected-only recovery has no Default original stream. Acquire only after the Selected lane, before the retained source can be read. */
    private suspend fun <T> withDefaultMoveScope(scope: DefaultSourceScope?, operation: suspend (() -> Unit) -> T): T =
        if (scope == null) operation {} else scope.exclusive { loan -> operation(loan::requireCurrent) }

    /** Select the existing root without moving, copying or altering it. The foreground caller must drain the previous graph. */
    suspend fun openVerifiedExistingFolder(scratchDirectory: File, preview: ExistingFolderPreview,
        beforePointerReplace: () -> Unit = {},
    ): LibraryActivation = openVerifiedExistingFolder(scratchDirectory, preview, null, beforePointerReplace)

    suspend fun openVerifiedExistingFolder(scratchDirectory: File, preview: ExistingFolderPreview,
        beforeDefaultDeparture: (suspend () -> Unit)?, beforePointerReplace: () -> Unit,
    ): LibraryActivation =
        selectVerifiedFolder(scratchDirectory, preview.issuing, preview.tree, beforeDefaultDeparture, beforePointerReplace) { _, _ -> preview.verified }

    suspend fun startVerifiedEmptyFolder(scratchDirectory: File, preview: FolderPreview.Empty,
        beforePointerReplace: () -> Unit = {},
    ): LibraryActivation = startVerifiedEmptyFolder(scratchDirectory, preview, null, beforePointerReplace)

    suspend fun startVerifiedEmptyFolder(scratchDirectory: File, preview: FolderPreview.Empty,
        beforeDefaultDeparture: (suspend () -> Unit)?, beforePointerReplace: () -> Unit,
    ): LibraryActivation =
        selectVerifiedFolder(scratchDirectory, preview.issuing, preview.tree, beforeDefaultDeparture, beforePointerReplace) { before, requireCurrent ->
            val previous = when (before) {
                is LocalSelectedLibraryAuthority.Selected.Default -> null
                is LocalSelectedLibraryAuthority.Selected.Folder -> Uri.parse(before.grant.exactUri)
                is LocalSelectedLibraryAuthority.Selected.Reconnect -> reconnect()
            }
            if (!preview.claim()) throw IOException("The empty-folder confirmation was already used")
            val reader = AndroidLibraryTreeRead(app, scratchDirectory)
            AndroidEmptyLibraryFolder(app, scratchDirectory).start(preview.tree, preview.root, previous, requireCurrent) { generation ->
                reader.verifyRecipeEditTarget(preview.tree, generation, requireCurrent).also { reader.requireConfirmedRoot(it, preview.root) }
            }
        }

    /** Observe or settle private setup evidence without opening, writing or selecting any library folder. */
    suspend fun checkEarlierSetupAttempts(scratchDirectory: File, issuedAt: LibraryActivation): EmptyLibraryAttemptCheck =
        withContext(Dispatchers.IO) {
            val files = app.filesDir.toPath().toRealPath()
            val (authority, before) = readSelectionOnIo(allowBootstrap = false) ?: activationChanged()
            if (before.activation() != issuedAt) activationChanged()
            checkEarlierEmptyLibraryAttempts(files, scratchDirectory.toPath(), PlatformDirectorySync, ::androidEmptyLibraryAttemptNode) {
                coroutineContext.ensureActive()
                if (authority.read() != before) activationChanged()
            }
        }

    private suspend fun selectVerifiedFolder(scratchDirectory: File, issuing: LibraryActivation, tree: Uri,
        beforeDefaultDeparture: (suspend () -> Unit)?, beforePointerReplace: () -> Unit,
        admit: suspend (LocalSelectedLibraryAuthority.Selected, () -> Unit) -> AndroidLibraryTreeRead.Verified,
    ): LibraryActivation = withContext(Dispatchers.IO) {
        val (authority, before) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (before.activation() != issuing) activationChanged()
        if (before is LocalSelectedLibraryAuthority.Selected.Folder && before.grant.exactUri == tree.toString()) {
            throw IOException("The selected library is already active")
        }
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lease ->
          val source = if (before is LocalSelectedLibraryAuthority.Selected.Default) AndroidDefaultSourceScope.forDeparture(files) else null
          withDefaultMoveScope(source) { requireSource ->
            fun requireCurrent() {
                coroutineContext.ensureActive()
                lease.requireCurrent(files)
                requireSource()
                if (authority.read() != before) activationChanged()
            }
            requireCurrent()
            when (before) {
                is LocalSelectedLibraryAuthority.Selected.Folder -> {
                    RoomSelectedLibraryMerge.requireNoUnsettledMove(files, before, ::requireCurrent)
                    AndroidLibraryTreeRead(app, scratchDirectory).settleAcquisitionBeforeDeparture(before, authority, lease, ::requireCurrent)
                }
                is LocalSelectedLibraryAuthority.Selected.Reconnect -> reconnect()
                is LocalSelectedLibraryAuthority.Selected.Default -> {
                    beforeDefaultDeparture?.invoke()
                    LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode).requireClear(before, ::requireCurrent)
                    requireNoUnsettledDefaultPopulatedMove(files, before, ::requireCurrent)
                }
            }
            val verified = admit(before, ::requireCurrent)
            val next = AndroidLibraryTreeRead(app, scratchDirectory).openConfirmedFolder(verified, ::requireCurrent) { generation, checkDestination ->
                val grant = LibraryFolderGrantRecord(UUID.randomUUID().toString(), tree.toString(), 3)
                val identity = ActiveLibraryFence.Identity(generation.libraryId, Math.addExact(issuing.number, 1))
                val offered = ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Folder(grant.grantId, generation.id), identity)
                val exact = LocalSelectedLibraryAuthority.boundSelection(offered, grant, generation)
                try {
                     authority.chooseFolder(before.selection, exact, grant, generation, {
                         beforePointerReplace()
                         requireCurrent()
                     }, checkpoint = {
                         requireCurrent()
                         checkDestination()
                     })
                } catch (failure: IOException) {
                    if (authority.read()?.selection != exact) throw failure
                }
                val retained = authority.read() as? LocalSelectedLibraryAuthority.Selected.Folder ?: reconnect()
                if (retained.selection != exact || retained.grant != grant || retained.expectedGeneration != generation) reconnect()
                retained
            }
            coroutineContext.ensureActive()
            next.activation()
          }
        }
    }

    /** Scoped metadata startup for a selected folder. No grant, selection change, provider write or original copy is made. */
    suspend fun <T : Any> useSelectedCatalog(
        scratchDirectory: File, block: suspend CoroutineScope.(LibraryActivation, DocumentCatalog) -> T,
    ): T = useRecordedWorkingLibrary(scratchDirectory) { activation, catalog, _, _ -> block(activation, catalog) }

    suspend fun <T : Any> useIssuedSelectedCatalog(
        scratchDirectory: File, issuedAt: LibraryActivation,
        block: suspend CoroutineScope.(DocumentCatalog, SearchableAlbumCatalog) -> T,
    ): T = useRecordedWorkingLibrary(scratchDirectory, issuedAt) { _, catalog, _, _ ->
        block(catalog, catalog as SearchableAlbumCatalog)
    }

    /** Only detached values leave the working catalog, after Room closes and the Selected activation and tip are rechecked. */
    suspend fun findSelectedOcr(
        scratchDirectory: File, issuedAt: LibraryActivation, query: String, after: PageId?, limit: Int,
    ): SelectedLibraryOcr.Page = withSelectedOcr(scratchDirectory, issuedAt) { it.find(query, after, limit) }

    suspend fun openSelectedOcrHit(
        scratchDirectory: File, issuedAt: LibraryActivation, hit: SelectedLibraryOcr.Hit,
    ): DocumentOverview? = withSelectedOcr(scratchDirectory, issuedAt) { OcrRead(it.open(hit)) }.value

    suspend fun readSelectedOcrText(
        scratchDirectory: File, issuedAt: LibraryActivation, document: DocumentId, page: PageId, expectedRevision: Long,
    ): SelectedLibraryOcr.Text? = withSelectedOcr(scratchDirectory, issuedAt) {
        OcrRead(it.readText(document, page, expectedRevision))
    }.value

    private class OcrRead<T>(val value: T?)

    private suspend fun <T : Any> withSelectedOcr(
        scratchDirectory: File, issuedAt: LibraryActivation, read: suspend (SelectedLibraryOcr.Catalog) -> T,
    ): T = useRecordedWorkingLibrary(scratchDirectory, issuedAt) { _, catalog, _, _ -> read(catalog as SelectedLibraryOcr.Catalog) }

    /** Original loans and accepted editor metadata are scoped to the same activation. */
    suspend fun <T : Any> useIssuedSelectedPageSources(
        scratchDirectory: File, issuedAt: LibraryActivation,
        block: suspend CoroutineScope.(DocumentCatalog, EditablePages, ScopedCommittedOriginals) -> T,
    ): T = useRecordedWorkingLibrary(scratchDirectory, issuedAt) { _, catalog, originals, editable -> block(catalog, editable, originals) }

    /** Admit the catalog and original loans under the same activation; finish using and close any owned results before returning. */
    suspend fun useSelectedLibrary(
        scratchDirectory: File, block: suspend CoroutineScope.(LibraryActivation, DocumentCatalog, ScopedCommittedOriginals) -> Unit,
    ) = useRecordedWorkingLibrary(scratchDirectory) { activation, catalog, originals, _ ->
        block(activation, catalog, originals)
    }

    /** Read a saved recipe and its source binding under the exact selected activation, without lending or materializing an original. */
    suspend fun loadSelectedEditablePage(
        scratchDirectory: File, issuedAt: LibraryActivation, documentId: DocumentId, pageId: PageId,
    ): EditablePage = useRecordedWorkingLibrary(scratchDirectory, issuedAt) { _, _, _, editable ->
        editable.load(documentId, pageId)
    }

    /** Durable provider publication only. The caller must still advance the exact current private binding before delivering a Save. */
    internal suspend fun publishSelectedRecipeEdit(
        scratchDirectory: File, issuedAt: LibraryActivation, operation: String, document: DocumentId, page: PageId,
        expectedRevision: Long, admission: RecipeAdmission, edit: (Recipe) -> Recipe,
    ): AndroidLibraryTreeRead.SelectedCatalogEdit<SaveRecipeResult.Saved, SaveRecipeResult> =
        withSelectedCatalogPublication(scratchDirectory, issuedAt, operation, {}, stage = { baseline, file ->
            stageRecipeChange(baseline, file, document, page, expectedRevision, admission, edit)
        }) { _, _, result, _, _ -> result }

    sealed interface SelectedRecipeSave {
        data class Activated(val activation: LibraryActivation, val saved: SaveRecipeResult.Saved, val cleanupPending: Boolean) : SelectedRecipeSave
        data class Refused(val result: SaveRecipeResult) : SelectedRecipeSave
    }

    /** A verified persistence result, not user-visible delivery. The foreground must accept it under its adopted activation after dispatch. */
    suspend fun advanceSelectedRecipeEdit(
        scratchDirectory: File, issuedAt: LibraryActivation, operation: String, document: DocumentId, page: PageId,
        expectedRevision: Long, admission: RecipeAdmission, onPublicationStarted: () -> Unit = {},
        onPointerVerified: (LibraryActivation) -> Unit = {}, edit: (Recipe) -> Recipe,
    ): SelectedRecipeSave = withSelectedCatalogPublication(scratchDirectory, issuedAt, operation, onPublicationStarted, stage = { baseline, file ->
        stageRecipeChange(baseline, file, document, page, expectedRevision, admission, edit)
    }) { reader, authority, result, lease, requirePredecessor ->
        when (result) {
            is AndroidLibraryTreeRead.SelectedCatalogEdit.Refused -> SelectedRecipeSave.Refused(result.result)
            is AndroidLibraryTreeRead.SelectedCatalogEdit.Published -> throw IOException("The active edit has no live receipt")
            is AndroidLibraryTreeRead.SelectedCatalogEdit.Completed -> {
                val (activation, cleanupPending) = adoptSelectedCatalogEdit(reader, authority, result, lease, requirePredecessor, onPointerVerified)
                SelectedRecipeSave.Activated(activation, result.projection, cleanupPending)
            }
        }
    }

    sealed interface SelectedAlbumRename {
        data class Activated(val activation: LibraryActivation, val result: DocumentMutationResult.Applied, val cleanupPending: Boolean) : SelectedAlbumRename
        data class Refused(val result: DocumentMutationResult) : SelectedAlbumRename
    }

    /** The ordinary Room rename is delivered only after its catalog-only successor has been verified and adopted. */
    suspend fun advanceSelectedAlbumRename(
        scratchDirectory: File, issuedAt: LibraryActivation, operation: String, document: DocumentId,
        expectedRevision: Long, title: String, onPublicationStarted: () -> Unit = {},
        onPointerVerified: (LibraryActivation) -> Unit = {},
    ): SelectedAlbumRename = withSelectedCatalogPublication(scratchDirectory, issuedAt, operation, onPublicationStarted, stage = { baseline, file ->
        stageRename(baseline, file, document, expectedRevision, title)
    }) { reader, authority, result, lease, requirePredecessor ->
        when (result) {
            is AndroidLibraryTreeRead.SelectedCatalogEdit.Refused -> SelectedAlbumRename.Refused(result.result)
            is AndroidLibraryTreeRead.SelectedCatalogEdit.Published -> throw IOException("The active edit has no live receipt")
            is AndroidLibraryTreeRead.SelectedCatalogEdit.Completed -> {
                val (activation, cleanupPending) = adoptSelectedCatalogEdit(reader, authority, result, lease, requirePredecessor, onPointerVerified)
                SelectedAlbumRename.Activated(activation, result.projection, cleanupPending)
            }
        }
    }

    private suspend fun adoptSelectedCatalogEdit(
        reader: AndroidLibraryTreeRead, authority: LocalSelectedLibraryAuthority, result: AndroidLibraryTreeRead.SelectedCatalogEdit.Completed<*>,
        lease: SelectedLibraryWriteLease, requirePredecessor: () -> Unit, onPointerVerified: (LibraryActivation) -> Unit,
    ): Pair<LibraryActivation, Boolean> {
        val (binding, _, successor) = result.receipt.intent
        val next = reader.withBoundRecipeAdoption(result, lease, requirePredecessor,
            advance = { beforeSwap -> authority.advanceOrReadVerifiedFolderGeneration(binding, successor, requireCurrent = beforeSwap) },
            requireAdvanced = {
                if (authority.read() != it) reconnect()
                // Notify the caller while the exact pointer proof is still held, before later provider checks or dispatcher delivery.
                onPointerVerified(it.activation())
            })
        val settled = reader.settleLiveRecipeAdoption(result, lease, next, authority)
        return next.activation() to !settled
    }

    class SelectedAtelierSave internal constructor(
        val activation: LibraryActivation, val saved: SelectedAtelierPublishedPages, val cleanupPending: Boolean,
    )

    /** The app owns the frozen review; this boundary closes both provider and private-draft scopes before exposing a successor. */
    suspend fun advanceSelectedAtelierSave(
        scratchDirectory: File, issuedAt: LibraryActivation, drafts: SelectedAtelierDraftStore,
        view: app.pristinepage.data.repository.AtelierDraftView, reviewed: List<EditablePage>,
        renderer: (ScopedCommittedOriginals) -> RenderCoordinator, onPublicationStarted: () -> Unit,
        onPointerVerified: (LibraryActivation) -> Unit,
    ): SelectedAtelierSave = withSelectedCatalogAuthority(scratchDirectory, issuedAt) { reader, authority, selected, requireSelected ->
        reader.appendBoundAcquisition(selected, authority, requireSelected, { onPublicationStarted() },
            drafts, view, reviewed, renderer) { result, lease ->
            when (result) {
                is AndroidLibraryTreeRead.SelectedCatalogEdit.Completed -> {
                    val (activation, cleanupPending) = adoptSelectedCatalogEdit(reader, authority, result, lease, requireSelected, onPointerVerified)
                    SelectedAtelierSave(activation, result.projection, cleanupPending)
                }
                else -> throw IOException("The Selected acquisition has no live completion")
            }
        }
    }

    private suspend fun <S : Any, R : Any, T : Any> withSelectedCatalogPublication(
        scratchDirectory: File, issuedAt: LibraryActivation, operation: String, onPublicationStarted: () -> Unit,
        stage: suspend RoomLibraryCatalogStage.(RoomLibrarySavedCatalog.Snapshot, File) -> RoomLibraryCatalogStage.CatalogEdit<S, R>,
        consume: suspend (AndroidLibraryTreeRead, LocalSelectedLibraryAuthority, AndroidLibraryTreeRead.SelectedCatalogEdit<S, R>,
            SelectedLibraryWriteLease, () -> Unit) -> T,
    ): T = withSelectedCatalogAuthority(scratchDirectory, issuedAt) { reader, authority, selected, requireSelected ->
        reader.appendBoundCatalogEdit(selected, authority, operation, requireSelected, { onPublicationStarted() }, stage) { result, lease ->
            consume(reader, authority, result, lease, requireSelected)
        }
    }

    private suspend fun <T : Any> withSelectedCatalogAuthority(
        scratchDirectory: File, issuedAt: LibraryActivation,
        use: suspend (AndroidLibraryTreeRead, LocalSelectedLibraryAuthority, LocalSelectedLibraryAuthority.Selected.Folder, () -> Unit) -> T,
    ): T {
        val (authority, loaded) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (loaded.activation() != issuedAt) {
            throw RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", null))
        }
        val selected = when (loaded) {
            is LocalSelectedLibraryAuthority.Selected.Folder -> loaded
            is LocalSelectedLibraryAuthority.Selected.Default -> folderNotSelected()
            is LocalSelectedLibraryAuthority.Selected.Reconnect -> reconnect()
        }
        if (selected.grant.returnedModes != 3) reconnect()
        fun requireSelected() {
            if (authority.read() != selected) reconnect()
        }
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        return try {
            use(reader, authority, selected, ::requireSelected)
        } catch (_: LibraryTreeUnavailable) { reconnect() }
        catch (_: UnexpectedLibraryTip) { reconnect() }
        catch (_: ExactLibraryWriteAccessUnavailable) { reconnect() }
    }

    private suspend fun <T : Any> useRecordedWorkingLibrary(
        scratchDirectory: File, issuedAt: LibraryActivation? = null,
        block: suspend CoroutineScope.(LibraryActivation, DocumentCatalog, ScopedCommittedOriginals, EditablePages) -> T,
    ): T {
        val (authority, loaded) = readSelection(allowBootstrap = false) ?: folderNotSelected()
        if (issuedAt != null && loaded.activation() != issuedAt) {
            throw RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", null))
        }
        val selected = when (val recorded = loaded) {
            is LocalSelectedLibraryAuthority.Selected.Folder -> recorded
            is LocalSelectedLibraryAuthority.Selected.Reconnect -> reconnect()
            is LocalSelectedLibraryAuthority.Selected.Default -> folderNotSelected()
        }
        val reader = AndroidLibraryTreeRead(app, scratchDirectory)
        suspend fun confirmSelection() = withContext(Dispatchers.IO) {
            val current = try { authority.read() }
            catch (_: IOException) { reconnect() }
            catch (_: DirectoryIteratorException) { reconnect() }
            if (issuedAt != null && current != null && current.activation() != issuedAt) activationChanged()
            if (current != selected || !canUseRecordedGrant(selected.grant)) reconnect()
        }
        return try {
            reader.useSelectedWorkingLibrary(Uri.parse(selected.grant.exactUri), selected.expectedGeneration, ::confirmSelection) { catalog, originals, editable ->
                block(selected.activation(), catalog, originals, editable)
            }
        } catch (_: LibraryTreeUnavailable) { reconnect() }
    }

    private fun canUseRecordedGrant(grant: LibraryFolderGrantRecord): Boolean =
        AndroidLibraryTreeRead.hasTrustedLocalProvider(app) && app.contentResolver.persistedUriPermissions.any {
            it.uri.toString() == grant.exactUri && it.isReadPermission && (grant.returnedModes != 3 || it.isWritePermission)
        }

    private suspend fun readSelection(allowBootstrap: Boolean): LoadedSelection? = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        readSelectionOnIo(allowBootstrap).also { coroutineContext.ensureActive() }
    }

    private fun readSelectionOnIo(allowBootstrap: Boolean): LoadedSelection? = try {
        val bootstrap = LocalLibrarySettingsBootstrap(app.filesDir.canonicalFile)
        val authority = if (allowBootstrap) bootstrap.open() else bootstrap.openExisting()
        authority?.let { LoadedSelection(it, it.read() ?: throw IOException("The initial library selection disappeared")) }
    } catch (_: IOException) { selectionUnavailable() }
    catch (_: DirectoryIteratorException) { selectionUnavailable() }

    private fun LocalSelectedLibraryAuthority.Selected.activation() =
        selection.identity.let { LibraryActivation(it.libraryId, it.activation) }

    private fun selectionUnavailable(): Nothing = fail(OperationErrorCode.STORAGE_FAILED, "library_selection_unavailable")
    private fun activationChanged(): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", null))
    private fun folderNotSelected(): Nothing = fail(OperationErrorCode.SOURCE_UNAVAILABLE, "library_folder_not_selected")
    private fun reconnect(): Nothing = fail(OperationErrorCode.PERMISSION_LOST, "library_reconnect_required")
    private fun fail(code: OperationErrorCode, key: String): Nothing = throw RepositoryFailure(OperationError(code, true, key, null))
}

/** A blocked Move must stay visible, but a reboot cannot offer an action that requires the original boot. */
internal fun requireSelectedMoveAcknowledgment(expectedBoot: Int?, readBoot: () -> Int?, requireSelection: () -> Unit,
    requirePhysicalRoots: () -> Unit,
) {
    fun requireBoot() {
        if (expectedBoot == null || readBoot() != expectedBoot) throw IOException("The Move acknowledgment no longer belongs to this boot")
    }
    requireSelection()
    requireBoot()
    requirePhysicalRoots()
    requireBoot()
    requireSelection()
}

internal fun selectedMoveStatusFor(retained: LocalLibraryMergeJournal.SelectedState?, observedBoot: () -> Int?):
    AndroidLibraryStartup.SelectedMoveStatus {
    if (retained == null) return AndroidLibraryStartup.SelectedMoveStatus.Clear
    val writtenBoot = retained.move?.bootCount
    if (!retained.completed || writtenBoot == null || observedBoot() != writtenBoot) {
        return AndroidLibraryStartup.SelectedMoveStatus.Incomplete
    }
    // The action independently rechecks the boot, both grants and both physical roots.
    return AndroidLibraryStartup.SelectedMoveStatus.Recoverable(retained.intent.candidate.id)
}
