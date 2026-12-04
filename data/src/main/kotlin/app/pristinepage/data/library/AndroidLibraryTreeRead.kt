package app.pristinepage.data.library

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.pristinepage.core.io.transferExactBytes
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceBlobId
import app.pristinepage.data.model.SourceInspection
import app.pristinepage.data.model.TransactionId
import app.pristinepage.data.model.requireOpaqueId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.CommittedSourceBinding
import app.pristinepage.data.repository.DocumentCatalog
import app.pristinepage.data.repository.EditablePages
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.ScopedCommittedOriginals
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Detached verification of one persisted local Android tree. No path conversion, provider writes, activation or grant acquisition. */
class AndroidLibraryTreeRead(context: Context, private val scratchDirectory: File) {
    private val app = context.applicationContext
    private val reader = RoomLibraryCatalogReader(app, MAX_PORTABLE_BYTES)

    sealed interface Verified {
        val albums: Int
        val scans: Int
        val libraryId: String
        val generationId: String
    }

    private class VerifiedTree(
        val tree: String, val generation: LibraryGeneration, override val albums: Int, override val scans: Int,
        private val originals: Map<String, ObjectId>, val editRoot: AndroidLibraryDescriptorAncestry.Observation?,
    ) : Verified {
        override val libraryId: String get() = generation.libraryId
        override val generationId: String get() = generation.id

        fun original(blob: SourceBlobId): ObjectId =
            originals[blob.value] ?: throw IOException("Original is not in the verified library view")
    }

    suspend fun verify(tree: Uri, expected: Verified? = null): Verified {
        val previous = expected?.let(::requireVerifiedTree)
        if (previous != null && previous.tree != tree.toString()) throw IOException("The verified library belongs to a different selected folder")
        return verifyExact(tree, previous?.generation)
    }

    /** The confirmation path captures physical identity while verifying this exact generation, not on a later edit retry. */
    internal suspend fun verifyRecipeEditTarget(tree: Uri, expected: LibraryGeneration? = null, requireOwner: () -> Unit = {}): Verified =
        verifyExact(tree, expected = expected, bindEditRoot = true, requireOwner = requireOwner)

    internal fun confirmedRecipePredecessor(verified: Verified): LibraryGeneration {
        val selection = requireVerifiedTree(verified)
        if (selection.editRoot == null) throw IOException("Expected a writable recipe edit confirmation")
        return selection.generation
    }

    internal fun requireConfirmedRoot(verified: Verified, expected: AndroidLibraryDescriptorAncestry.Observation) {
        if (requireVerifiedTree(verified).editRoot != expected) throw LibraryTreeUnavailable("The published library folder changed")
    }

    internal suspend fun <T : Any> openConfirmedFolder(
        verified: Verified, requireCurrent: () -> Unit, retainedPredecessor: LibraryGeneration? = null,
        choose: (LibraryGeneration, () -> Unit) -> T,
    ): T {
        val candidate = requireVerifiedTree(verified)
        val rootIdentity = candidate.editRoot ?: throw IOException("Folder confirmation requires a writable, verified tree")
        val tree = Uri.parse(candidate.tree)
        return withReadBackend(tree, scratchDirectory, requireCurrent) { backend, read, checkpoint ->
            backend.requireWritableAccess()
            backend.openRootDirectory().use { held ->
                if (AndroidLibraryDescriptorAncestry.observe(held) != rootIdentity) {
                    throw LibraryTreeUnavailable("The confirmed library folder changed")
                }
                readCatalog(read, candidate.generation, checkpoint) { _, _ -> Unit }
                fun requireDestination() {
                    checkpoint()
                    requireCurrent()
                    backend.requireWritableAccess()
                    backend.rebindRoot(rootIdentity)
                    read.requireCurrent(candidate.generation, retainedPredecessor, verifyRetainedCatalog = retainedPredecessor != null)
                    backend.rebindRoot(rootIdentity)
                    backend.requireWritableAccess()
                }
                requireDestination()
                choose(candidate.generation, ::requireDestination)
            }.also {
                backend.requireWritableAccess()
                checkpoint()
            }
        }
    }

    /** A durable private selection supplies the full expected marker; reject a different tip before projecting rows or opening originals. */
    private suspend fun verifyExact(tree: Uri, expected: LibraryGeneration?, scratch: File = scratchDirectory,
        bindEditRoot: Boolean = false, requireOwner: () -> Unit = {},
    ): Verified = withReadBackend(tree, scratch, requireOwner) { backend, read, checkpoint ->
        fun verify(root: AndroidLibraryDescriptorAncestry.Observation?) =
            readCatalog(read, expected, checkpoint) { generation, catalog ->
                val originals = catalog.originals.associate { it.sourceBlobId to ObjectId(it.byteSha256, it.byteCount) }
                VerifiedTree(tree.toString(), generation, catalog.albums.size, catalog.albums.sumOf { it.pages.size }, originals, root)
            }.value
        if (bindEditRoot) {
            backend.requireWritableAccess()
            backend.openRootDirectory().use { held ->
                val root = AndroidLibraryDescriptorAncestry.observe(held)
                verify(root).also { backend.rebindRoot(root) }
            }.also {
                requireOwner()
                backend.requireWritableAccess()
            }
        } else {
            backend.requireRoot()
            verify(null).also { backend.requireRoot() }
        }
    }

    internal data class PairInput(val tree: Uri, val expected: LibraryGeneration? = null,
        val root: AndroidLibraryDescriptorAncestry.Observation? = null)
    internal data class PairMember(val tree: Uri, val generation: LibraryGeneration, val snapshot: RoomLibrarySavedCatalog.Snapshot)
    internal data class MergePlan(val destination: PairInput, val incoming: PairInput, val candidate: LibraryCatalogMerge.Candidate)

    internal fun hasPortableSourceReadAccess(tree: Uri): Boolean =
        hasTrustedLocalProvider(app) && hasExactReadGrant(app, tree)

    /** The verified snapshot and expected root may outlive the read-only borrow; streams and their opener may not. */
    internal suspend fun <T : Any> usePortableSource(input: PairInput, requireAuthority: () -> Unit,
        consume: (PairInput, RoomLibrarySavedCatalog.Snapshot, (ObjectId) -> InputStream) -> T,
    ): T = withReadBackend(input.tree, scratchDirectory, requireOwner = requireAuthority, bindAcrossChecks = true) { backend, read, checkpoint ->
        backend.openRootDirectory().use { held ->
            val root = AndroidLibraryDescriptorAncestry.observe(held)
            if (input.root != null && input.root != root) throw LibraryTreeUnavailable("The confirmed library folder changed")
            fun rebind() {
                requireAuthority()
                checkpoint()
                backend.rebindRoot(root)
            }
            rebind()
            val verified = readCatalog(read, input.expected, checkpoint) { _, catalog -> catalog }
            val inventory = verified.value.originals.mapTo(HashSet()) { ObjectId(it.byteSha256, it.byteCount) }
            var allowedBytes = MAX_TREE_ORIGINAL_BYTES
            var live = true
            try {
                consume(PairInput(input.tree, verified.generation, root), verified.value) { id ->
                    if (!live || id !in inventory || id.byteCount > allowedBytes) throw IOException("The import original is outside its read loan")
                    allowedBytes -= id.byteCount
                    checkpoint()
                    read.openAdmittedOriginal(id)
                }.also {
                    rebind()
                    read.requireCurrent(verified.generation)
                    rebind()
                }
            } finally {
                live = false
            }
        }
    }

    /** Retain a read-only physical anchor through staging; the one-shot publication closes it before private completion. */
    internal suspend fun <T> useSelectedBackupSource(
        tree: Uri, generation: LibraryGeneration, destination: Uri, requireAuthority: () -> Unit,
        emptyDestination: AndroidLibraryDescriptorAncestry.Observation? = null,
        block: suspend (RoomLibrarySavedCatalog.Snapshot, AndroidLibraryDescriptorAncestry.Observation,
            suspend (AndroidFolderBackupPublication) -> Unit) -> T,
    ): T = BackupSourceAnchor().use { anchor ->
        val hints = selectedBackupSeparationHint(tree, destination)
        val (root, snapshot) = withReadBackend(tree, scratchDirectory, requireOwner = requireAuthority,
            bindAcrossChecks = true) { backend, read, checkpoint ->
            backend.openRootDirectory().use { held ->
                // The provider's PFD closes inside its attempt. The local dup only pins the original inode across private staging.
                anchor.retain(ParcelFileDescriptor.dup(held.fileDescriptor))
                val root = AndroidLibraryDescriptorAncestry.observe(held)
                val rows = readCatalog(read, generation, checkpoint) { _, catalog -> catalog }.value
                read.requireCurrent(generation)
                backend.rebindRoot(root)
                requireAuthority()
                root to rows
            }
        }
        requireAuthority()
        val originals = SelectedBackupOriginals.admit(snapshot.originals.map { ObjectId(it.byteSha256, it.byteCount) },
            MAX_TREE_ORIGINAL_BYTES, requireAuthority)
        block(snapshot, root) { publication ->
            // This owner is consumed before the outer writer records completion, including when descriptor close fails.
            anchor.consume().use { held ->
                publishSelectedBackupDestination(tree, generation, root, held, originals,
                    destination, hints, emptyDestination, requireAuthority, publication)
            }
        }
    }

    private class BackupSourceAnchor : AutoCloseable {
        private var held: ParcelFileDescriptor? = null
        fun retain(descriptor: ParcelFileDescriptor) { held = descriptor }
        @Synchronized private fun take(): ParcelFileDescriptor? = held.also { held = null }
        fun consume(): ParcelFileDescriptor = take() ?: throw IOException("The selected backup source loan ended")
        override fun close() { take()?.close() }
    }

    /** Borrow both exact provider ports together; the original source descriptor remains held until both scopes return. */
    private suspend fun publishSelectedBackupDestination(
        source: Uri, generation: LibraryGeneration, sourceRoot: AndroidLibraryDescriptorAncestry.Observation,
        heldSource: ParcelFileDescriptor, originals: SelectedBackupOriginals, destination: Uri, hints: Pair<Int, Int>,
        emptyDestination: AndroidLibraryDescriptorAncestry.Observation?,
        requireAuthority: () -> Unit, publication: AndroidFolderBackupPublication,
    ) {
        val to = localTreeDocumentId(destination) ?: throw IOException("The backup destination is unavailable")
        withReadBackend(source, scratchDirectory, requireOwner = requireAuthority, bindAcrossChecks = true) { backend, read, checkpoint ->
            val thread = Thread.currentThread()
            var live = true
            fun requireScope() {
                if (!live || Thread.currentThread() !== thread) throw IOException("The selected backup folder loan ended")
                checkpoint()
                requireAuthority()
                checkpoint()
            }
            val access = if (emptyDestination == null) AndroidLibraryWritableFolder.Access.LIVE_FILES_RESULT
                else AndroidLibraryWritableFolder.Access.PERSISTED
            val writable = backend.backupDestination(destination, to, access, ::requireScope)
            try {
                writable.guarded { provider ->
                    provider.openDirectory(provider.root).use { heldTarget ->
                        val targetRoot = AndroidLibraryDescriptorAncestry.observe(heldTarget)
                        if (emptyDestination != null && emptyDestination != targetRoot) {
                            throw LibraryTreeUnavailable("The confirmed empty Move destination changed")
                        }
                        AndroidLibraryDescriptorAncestry.withDerivedAnchor(heldSource, heldTarget, hints, ::requireScope) { requireAncestry ->
                            fun requireRoots() {
                                requireScope()
                                backend.rebindRoot(sourceRoot)
                                provider.openDirectory(provider.root).use {
                                    if (AndroidLibraryDescriptorAncestry.observe(it) != targetRoot) {
                                        throw IOException("The backup destination directory changed")
                                    }
                                }
                                requireAncestry()
                            }
                            fun requireSource() {
                                requireRoots()
                                read.requireCurrent(generation)
                                requireRoots()
                            }
                            requireSource()
                            originals.withReadLoan(::requireRoots, read::openAdmittedOriginal) { requirements ->
                                publication.write(provider, requirements, checkpoint, ::requireRoots, targetRoot, ::requireSource)
                            }.also { requireSource() }
                        }
                    }
                    requireScope()
                    backend.requireReadAccess()
                    provider.requireExactAccess()
                }
            } finally { live = false }
        }
    }

    internal fun confirmedWritableInput(verified: Verified): PairInput {
        val candidate = requireVerifiedTree(verified)
        val root = candidate.editRoot ?: throw IOException("Expected a confirmed writable folder")
        return PairInput(Uri.parse(candidate.tree), candidate.generation, root)
    }

    private class PairedOriginals(val destination: LibraryTreeReadSource, val incoming: LibraryTreeReadSource,
        val requireCurrent: () -> Unit, val checkpoint: () -> Unit, val availableDestinationBytes: () -> Long,
        val destinationIdentity: AndroidLibraryDescriptorAncestry.Observation,
        val incomingIdentity: AndroidLibraryDescriptorAncestry.Observation,
        val requireBothTips: () -> Unit,
        val writableDestination: () -> AndroidLibraryWritableFolder.WritableTree,
    )

    /** Produce only a detached plan. Check byte equivalence and missing objects in the final admitted pair after private staging. */
    internal suspend fun planMerge(operationId: String, destination: PairInput, incoming: PairInput,
        forImport: Boolean = false,
        requireAuthority: () -> Unit,
    ): MergePlan {
        val plan = withVerifiedPairOriginals(destination, incoming, requireAuthority, forImport = forImport) { left, right, originals ->
            if (forImport && matchesVerifiedPortableBackup(left.snapshot, right.snapshot, MAX_TREE_ORIGINAL_BYTES,
                    originals.destination::open, originals.incoming::open, originals.checkpoint)
            ) return@withVerifiedPairOriginals null
            val candidate = LibraryCatalogMerge.plan(operationId, left.snapshot, right.snapshot, originals.checkpoint)
            LibraryBackupRead.admitOriginals(candidate.catalog.originals.map { ObjectId(it.byteSha256, it.byteCount) },
                MAX_TREE_ORIGINAL_BYTES, originals.checkpoint)
            MergePlan(PairInput(left.tree, left.generation, originals.destinationIdentity),
                PairInput(right.tree, right.generation, originals.incomingIdentity), candidate)
        }
        // Keep the equality result provisional through the final tip, root, descriptor close and issuing activation checks.
        return plan ?: throw LibraryImportRefusal(LibraryImportRefusal.Reason.IDENTICAL_BACKUP)
    }

    /** Compare both current inventories and measure capacity on the held destination. This neither reserves space nor grants a write. */
    internal suspend fun estimateMerge(plan: MergePlan, metadataBytes: Long, requireAuthority: () -> Unit): LibraryMergePayloads.Estimate =
        withVerifiedPairOriginals(plan.destination, plan.incoming, requireAuthority) { left, right, originals ->
            // Each input already used its own ordinary verification budget. Charge comparison reopens separately.
            var remaining = 2 * MAX_TREE_ORIGINAL_BYTES
            fun open(source: LibraryTreeReadSource, id: ObjectId): InputStream? {
                if (id.byteCount > remaining) throw IOException("The library merge exceeds the original comparison budget")
                remaining -= id.byteCount
                return source.open(id)
            }
            val estimate = LibraryMergePayloads.estimate(plan.candidate, left.snapshot.originals, right.snapshot.originals,
                { open(originals.destination, it) }, { open(originals.incoming, it) },
                originals.requireCurrent, metadataBytes, originals.availableDestinationBytes(), originals.checkpoint)
            if (originals.availableDestinationBytes() < estimate.requiredBytes) {
                throw IOException("Not enough space for the library transfer")
            }
            estimate
        }

    /** Prepare a detached, resource-free result without delivering it or causing visible side effects from the projection. Not publication or activation authority. */
    internal suspend fun <T : Any> withVerifiedPair(left: PairInput, right: PairInput, requireAuthority: () -> Unit,
        project: (PairMember, PairMember) -> T,
    ): T = withVerifiedPairOriginals(left, right, requireAuthority) { a, b, _ -> project(a, b) }

    /** Independently reopen both verified catalogs and their originals after the merge writer closes. Keep both roots bound through cutover. */
    internal suspend fun <T : Any> reopenSelectedMove(
        destination: PairInput, source: PairInput, move: SelectedLibraryMoveIntent, requireAuthority: () -> Unit,
        choose: (LibraryGeneration, () -> Unit) -> T,
    ): T {
        val child = destination.expected
        if (child == null || child.id != move.operation || child.predecessorId != move.destination.id ||
            child.libraryId != move.destination.libraryId || child.catalogSchema != move.destination.catalogSchema ||
            source.expected != move.source
        ) {
            throw IOException("Move requires two exact folder bindings")
        }
        return reopenMovePair(destination, source, move.destinationRootKey, move.sourceRootKey, move.destination, requireAuthority, choose)
    }

    /** Verify both closed catalogs and every managed original again, but never enter the provider writer. */
    internal suspend fun <T : Any> reopenEmptySelectedMove(
        move: LibraryMoveToEmptyIntent, requireAuthority: () -> Unit, choose: (LibraryGeneration, () -> Unit) -> T,
    ): T {
        val source = move.issuer as? LocalSelectedLibraryAuthority.Selected.Folder
            ?: throw IOException("The Move source is not a Selected folder")
        val destination = PairInput(Uri.parse(move.destination.exactUri), move.generation)
        return reopenMovePair(destination, PairInput(Uri.parse(source.grant.exactUri), source.expectedGeneration),
            move.destinationRootKey, move.sourceRootKey, null, requireAuthority, choose)
    }

    private data class ReopenMoveRoots(val destination: String, val source: String, val retained: LibraryGeneration?)

    private suspend fun <T : Any> reopenMovePair(destination: PairInput, source: PairInput, targetKey: String, sourceKey: String,
        retained: LibraryGeneration?, requireAuthority: () -> Unit, choose: (LibraryGeneration, () -> Unit) -> T,
    ): T = withVerifiedPairOriginals(destination, source, requireAuthority,
        confirmedMove = ReopenMoveRoots(targetKey, sourceKey, retained)) { reopened, _, pair ->
        val target = pair.writableDestination()
        fun requireMoveRoots() {
            target.requireExactAccess()
            pair.requireBothTips()
            target.requireExactAccess()
        }
        requireMoveRoots()
        choose(reopened.generation, ::requireMoveRoots).also { target.requireExactAccess() }
    }

    /** The catalog verifier has closed. Hold freshly rebound, read-only physical descriptors through the private acknowledgment link. */
    internal suspend fun <T> withSelectedMoveAcknowledgmentRoots(move: SelectedLibraryMoveIntent, requireAuthority: () -> Unit,
        acknowledge: (() -> Unit) -> T,
    ): T = withMoveAcknowledgmentRoots(Uri.parse(move.sourceGrant.exactUri), Uri.parse(move.destinationGrant.exactUri),
        move.sourceRootKey, move.destinationRootKey, requireAuthority) { _, requireRoots -> acknowledge(requireRoots) }

    internal suspend fun requireCurrentWritableTip(
        tree: Uri, generation: LibraryGeneration, expectedRootKey: String, requireAuthority: () -> Unit,
        retainedPredecessor: LibraryGeneration? = null,
    ) =
        withReadBackend(tree, scratchDirectory, requireOwner = requireAuthority, bindAcrossChecks = true) { backend, read, _ ->
            backend.requireWritableAccess()
            backend.openRootDirectory().use { held ->
                val root = AndroidLibraryDescriptorAncestry.observe(held)
                if (selectedMergeRootKey(tree, root) != expectedRootKey) {
                    throw LibraryTreeUnavailable("The confirmed Move destination changed before delivery")
                }
                val requireRoot = {
                    backend.requireWritableAccess()
                    backend.rebindRoot(root)
                    requireAuthority()
                }
                if (retainedPredecessor == null) read.requireCurrentAfterRebind(generation, requireRoot)
                else read.requireCurrentAfterRebind(generation, retainedPredecessor, requireRoot)
                requireAuthority()
            }
            requireAuthority()
        }

    internal suspend fun <T : Any> withEmptyMoveAcknowledgmentRoots(move: LibraryMoveToEmptyIntent, requireAuthority: () -> Unit,
        acknowledge: (LibraryBackupRead, () -> Unit) -> T,
    ): T {
        val target = Uri.parse(move.destination.exactUri)
        val source = move.issuer as? LocalSelectedLibraryAuthority.Selected.Folder
        if (source != null) return withMoveAcknowledgmentRoots(Uri.parse(source.grant.exactUri), target,
            move.sourceRootKey, move.destinationRootKey, requireAuthority, finalRootCheck = false, acknowledge = acknowledge)
        return withWritableMoveAcknowledgmentRoot(target, move.destinationRootKey, requireAuthority, acknowledge)
    }

    internal suspend fun <T : Any> withWritableMoveAcknowledgmentRoot(target: Uri, expectedRoot: String, requireAuthority: () -> Unit,
        acknowledge: (LibraryBackupRead, () -> Unit) -> T,
    ): T = withBoundWritableMoveRoot(target, expectedRoot, requireAuthority) { _, read, _, rebind, _ ->
        acknowledge(read, rebind)
    }

    /** Borrow read-only descriptors under the same provider attempt; never enter the provider writer from retirement. */
    internal suspend fun <T : Any> withDefaultRetirementRoot(
        target: Uri, expectedRoot: String, generation: LibraryGeneration, payload: ObjectId, requireAuthority: () -> Unit,
        verify: (LibraryBackupRead, () -> Unit, (Pair<Long, Long>) -> Unit) -> T,
    ): T = withBoundWritableMoveRoot(target, expectedRoot, requireAuthority) { backend, read, held, rebind, checkpoint ->
        val rootId = checkNotNull(localTreeDocumentId(target))
        val provider = backend.backupDestination(target, rootId, AndroidLibraryWritableFolder.Access.PERSISTED, checkpoint)
        fun forceCopy(originalIdentity: Pair<Long, Long>) = provider.guarded {
            rebind()
            val root = AndroidLibraryDescriptorAncestry.observe(held)
            val marker = generation.encode()
            fun forceLeaf(namespace: String, name: String, objectId: ObjectId, expected: Pair<Long, Long>? = null) {
                val directoryId = "$rootId/$namespace"
                provider.openDirectory(directoryId).use { directory ->
                    val parent = AndroidLibraryDescriptorAncestry.observe(directory)
                    if (parent.mount != root.mount || parent.identity.device != root.identity.device) {
                        throw IOException("The selected retirement copy changed storage")
                    }
                    AndroidLibraryDescriptorAncestry.requireNamedDirectory(held, namespace, directory)
                    ParcelFileDescriptor.AutoCloseInputStream(provider.open("$directoryId/$name", "r")).use { input ->
                        val identity = AndroidLibraryLeafWriter.fileIdentity(input.fd, root.identity.device, checkpoint = checkpoint)
                        if (expected != null && identity != expected) throw IOException("The selected retirement original changed")
                        transferExactBytes(input, null, objectId.byteCount, objectId.sha256, checkpoint)
                        requireAuthority()
                        Os.fsync(input.fd)
                        Os.fsync(directory.fileDescriptor)
                        AndroidLibraryDescriptorAncestry.requireNamedDirectory(held, namespace, directory)
                        // The synced inode must still be named by this exact parent, not an unlinked descriptor or an alias.
                        val named = Os.lstat("/proc/self/fd/${directory.fd}/$name")
                        if (!OsConstants.S_ISREG(named.st_mode) || named.st_nlink != 1L ||
                            (named.st_dev to named.st_ino) != identity || named.st_size != objectId.byteCount
                        ) throw IOException("The selected retirement copy changed during sync")
                    }
                }
            }
            forceLeaf("objects", payload.sha256, payload, originalIdentity)
            forceLeaf("catalogs", "${generation.id}.sqlite", generation.catalog)
            forceLeaf("generations", "${generation.id}.complete", ObjectId(backupSha256(marker), marker.size.toLong()))
            Os.fsync(held.fileDescriptor)
            requireAuthority()
        }
        verify(read, rebind, ::forceCopy)
    }

    private suspend fun <T : Any> withBoundWritableMoveRoot(target: Uri, expectedRoot: String, requireAuthority: () -> Unit,
        acknowledge: (Backend, LibraryBackupRead, ParcelFileDescriptor, () -> Unit, () -> Unit) -> T,
    ): T = withReadBackend(target, scratchDirectory, requireOwner = requireAuthority, bindAcrossChecks = true) { backend, read, checkpoint ->
        backend.requireWritableAccess()
        backend.openRootDirectory().use { held ->
            val root = AndroidLibraryDescriptorAncestry.observe(held)
            if (selectedMergeRootKey(target, root) != expectedRoot) {
                throw LibraryTreeUnavailable("The confirmed Move destination changed before acknowledgment")
            }
            fun requireRoots() {
                checkpoint()
                requireAuthority()
                backend.requireWritableAccess()
                backend.rebindRoot(root)
                requireAuthority()
            }
            requireRoots()
            // The last catalog check already rebinds these roots. Do not run a later provider query without catalog proof.
            acknowledge(backend, read, held, ::requireRoots, checkpoint).also { requireAuthority() }
        }
    }

    private suspend fun <T> withMoveAcknowledgmentRoots(source: Uri, target: Uri, sourceKey: String, targetKey: String,
        requireAuthority: () -> Unit, finalRootCheck: Boolean = true, acknowledge: (LibraryBackupRead, () -> Unit) -> T,
    ): T = withContext(Dispatchers.IO) {
        LibraryProviderAttempt.runOwned { owner ->
            val checkpoint = owner::requireCurrent
            requireAuthority()
            val left = localTreeDocumentId(source) ?: throw LibraryTreeUnavailable("The Move source is unavailable")
            val right = localTreeDocumentId(target) ?: throw LibraryTreeUnavailable("The Move destination is unavailable")
            val hints = LibraryTreeAncestryHint.parentHops(left, right)
            val scratch = canonicalLibraryDirectory(scratchDirectory, app.filesDir.toPath().toRealPath())
            val outcome = withLibraryProviderSignal { signal ->
                val first = Backend(app, source, left, scratch, signal, checkpoint)
                val second = Backend(app, target, right, scratch, signal, checkpoint)
                first.openRootDirectory().use { heldSource ->
                    second.openRootDirectory().use { heldTarget ->
                        val sourceRoot = AndroidLibraryDescriptorAncestry.observe(heldSource)
                        val targetRoot = AndroidLibraryDescriptorAncestry.observe(heldTarget)
                        if (selectedMergeRootKey(source, sourceRoot) != sourceKey ||
                            selectedMergeRootKey(target, targetRoot) != targetKey
                        ) throw LibraryTreeUnavailable("The confirmed Move roots changed before acknowledgment")
                        AndroidLibraryDescriptorAncestry.withDerivedAnchor(heldSource, heldTarget, hints, checkpoint) { requireAncestry ->
                            fun requireRoots() {
                                checkpoint()
                                first.requireWritableAccess()
                                second.requireWritableAccess()
                                first.rebindRoot(sourceRoot)
                                second.rebindRoot(targetRoot)
                                requireAncestry()
                                requireAuthority()
                                checkpoint()
                            }
                            requireRoots()
                            val read = backupRead(LibraryTreeReadSource(right, second, bindAcrossChecks = true), scratch, checkpoint)
                            acknowledge(read, ::requireRoots).also { if (finalRootCheck) requireRoots() }
                        }
                    }
                }
            }
            checkpoint()
            requireAuthority()
            outcome
        }
    }

    internal data class SelectedAppend(val generation: LibraryGeneration, val completion: LocalLibraryMergeJournal.SelectedCompletion)

    internal sealed interface SelectedCatalogEdit<out S : Any, out R : Any> {
        data class Refused<R : Any>(val result: R) : SelectedCatalogEdit<Nothing, R>
        /** The detached successor is verified. There is no active-pointer change or user-visible save receipt. */
        data class Published(val generation: LibraryGeneration) : SelectedCatalogEdit<Nothing, Nothing>
        /** Private proof and projection only. Do not deliver the ordinary Room save before activation. */
        class Completed<S : Any>(
            val receipt: LocalLibraryRecipeEditJournal.Receipt, val projection: S,
            private val issuer: SelectedLibraryWriteLease,
        ) : SelectedCatalogEdit<S, Nothing> {
            fun requireIssuingLease(lease: SelectedLibraryWriteLease, files: Path) {
                if (lease !== issuer) throw IOException("The live edit receipt belongs to a different writer")
                issuer.requireCurrent(files)
            }
        }
    }

    private data class PendingCatalogCompletion<S : Any>(
        val journal: LocalLibraryRecipeEditJournal, val intent: LocalLibraryRecipeEditJournal.Intent,
        val live: LocalLibraryRecipeEditJournal.LiveCompletion, val projection: S,
    )

    private class HeldRevisionRoot(
        val read: LibraryBackupRead,
        val requireCurrent: () -> Unit,
        val checkpoint: () -> Unit,
        val writable: AndroidLibraryWritableFolder.WritableTree,
    )

    private fun interface AcquisitionOriginalProbe {
        suspend fun verify(plan: SelectedAtelierAcquisitionPlan, draft: FrozenSelectedAtelierDraft):
            Map<ObjectId, SourceBlobId>
    }

    /** Prepare and publish a detached catalog edit under one exact Files grant. Never transfer an original or set the active selection. */
    internal suspend fun appendSelectedRecipeEdit(
        verified: Verified, operation: String, document: DocumentId, page: PageId, expectedRevision: Long,
        admission: RecipeAdmission, requireAuthority: () -> Unit, edit: (Recipe) -> Recipe,
    ): SelectedCatalogEdit<SaveRecipeResult.Saved, SaveRecipeResult> = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        val checkpoint = { coroutineContext.ensureActive() }
        withSelectedLibraryWriteLane(files) { lease ->
            appendCatalogEditUnderLease(files, lease, verified, operation, requireAuthority, checkpoint, null) { baseline, file, _ ->
                stageRecipeChange(baseline, file, document, page, expectedRevision, admission, edit)
            }
        }
    }

    internal suspend fun <S : Any, R : Any, T : Any> appendBoundCatalogEdit(
        binding: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        operation: String, requireAuthority: () -> Unit, onPublicationStarted: (LibraryGeneration) -> Unit,
        stage: suspend RoomLibraryCatalogStage.(RoomLibrarySavedCatalog.Snapshot, File) -> RoomLibraryCatalogStage.CatalogEdit<S, R>,
        consume: suspend (SelectedCatalogEdit<S, R>, SelectedLibraryWriteLease) -> T,
    ): T = withAdmittedCatalogEdit(binding, authority, operation, requireAuthority) { files, lease, verified, requireSelection, checkpoint ->
        val result = appendCatalogEditUnderLease(files, lease, verified, operation, requireSelection, checkpoint, binding,
            onPublicationStarted) { baseline, file, _ -> stage(baseline, file) }
        consume(result, lease)
    }

    internal suspend fun <T : Any> appendBoundAcquisition(
        binding: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        requireAuthority: () -> Unit, onPublicationStarted: (LibraryGeneration) -> Unit,
        drafts: SelectedAtelierDraftStore, view: AtelierDraftView, reviewed: List<EditablePage>,
        renderer: (ScopedCommittedOriginals) -> RenderCoordinator,
        consume: suspend (SelectedCatalogEdit<SelectedAtelierPublishedPages, Nothing>, SelectedLibraryWriteLease) -> T,
    ): T = withAdmittedCatalogEdit(binding, authority, view.id, requireAuthority) { files, lease, verified, requireSelection, checkpoint ->
        // The durable draft ID is the one provider operation ID. Restart does not mint a new writer for a spent draft.
        val operation = view.id
        val result = drafts.withFrozenDraft(binding, view, reviewed, renderer) { draft ->
            appendCatalogEditUnderLease<SelectedAtelierPublishedPages, Nothing>(files, lease, verified, operation,
                requireSelection, checkpoint, binding, onPublicationStarted) { baseline, file, probe ->
                val target = draft.appendTarget?.let { SelectedAtelierAcquisitionPlan.Target(it.documentId, it.expectedRevision) }
                val candidate = RoomSelectedAtelierAcquisitionStage(app).stage(TransactionId(operation), baseline, draft.snapshot, target,
                    file, requireSelection) { plan, requireStage ->
                    requireStage()
                    probe.verify(plan, draft).also { requireStage() }
                }
                val evidence = LocalLibraryRecipeEditJournal.AcquisitionProof(draft.draftId, draft.receipt.generation,
                    draft.reviewSha256, candidate.missingOriginals.keys)
                val copy = SelectedAcquisitionCopy(evidence, candidate.missingOriginals.mapValues { (_, blob) -> { draft.openOriginal(blob.value) } })
                RoomLibraryCatalogStage.CatalogEdit.Ready(SelectedAtelierPublishedPages(candidate.document, candidate.addedPages),
                    candidate.schema, candidate.snapshot, candidate.catalog, copy)
            }
        } ?: throw IOException("The exact private draft is unavailable")
        // Close the local draft and all original loans before advancing the issuing activation.
        consume(result, lease)
    }

    private suspend fun <T> withAdmittedCatalogEdit(
        binding: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        operation: String, requireAuthority: () -> Unit,
        use: suspend (Path, SelectedLibraryWriteLease, Verified, () -> Unit, () -> Unit) -> T,
    ): T = withContext(Dispatchers.IO) {
        requireOpaqueId(operation)
        requireAuthority()
        val files = app.filesDir.toPath().toRealPath()
        val checkpoint = { coroutineContext.ensureActive() }
        withSelectedLibraryWriteLane(files) { lease ->
            fun requireSelection() {
                lease.requireCurrent(files)
                requireAuthority()
                checkpoint()
            }
            requireSelection()
            val verified = confirmRecipeBeforePublication(files, binding, authority, lease, checkpoint, ::requireSelection, operation)
                ?: verifyRecipeEditTarget(Uri.parse(binding.grant.exactUri), binding.expectedGeneration, ::requireSelection)
            use(files, lease, verified, ::requireSelection, checkpoint)
        }
    }

    /** An active Import holds the same lane as the recipe writer. It must not advance past unresolved recipe cleanup. */
    internal suspend fun requireCurrentRecipeSettlement(
        binding: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        lease: SelectedLibraryWriteLease, requireActive: () -> Unit,
    ) {
        val context = currentCoroutineContext()
        val files = app.filesDir.toPath().toRealPath()
        confirmRecipeBeforePublication(files, binding, authority, lease, context::ensureActive, requireSelection = {
            context.ensureActive()
            lease.requireCurrent(files)
            requireActive()
        })
    }

    /** Reconnect at the same tip may settle a private draft that the already-acknowledged catalog no longer owns directly. */
    internal suspend fun verifyRememberedRevision(
        binding: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
    ) = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        val checkpoint = { coroutineContext.ensureActive() }
        withSelectedLibraryWriteLane(files) { lease ->
            fun requireSelection() {
                checkpoint()
                lease.requireCurrent(files)
                if (authority.read() != binding) throw UnsettledSelectedRecipeEdit()
            }
            val tree = Uri.parse(binding.grant.exactUri)
            val verified = requireVerifiedTree(verifyRecipeEditTarget(tree, binding.expectedGeneration, ::requireSelection))
            val originalRoot = checkNotNull(verified.editRoot)
            val attempts = androidRecipeAttempts(files, checkpoint)
            requireSelection()
            attempts.requireRecordedAcquisitionRoot(binding, recipeRootKey(verified.tree, originalRoot), authority::readArchivedRecipePredecessor)
            requireSelection()
            try {
                confirmRecipeBeforePublication(files, binding, authority, lease, checkpoint, ::requireSelection, rememberedTip = verified)
            } catch (_: IOException) {
                // An unresolved private stage must not prevent reopening a positively verified same tip. Writes still require settlement.
                requireSelection()
            } catch (_: DirectoryIteratorException) {
                requireSelection()
            }
            withReadBackend(tree, scratchDirectory, requireOwner = ::requireSelection, bindAcrossChecks = true) { backend, read, _ ->
                val rebind = {
                    requireSelection()
                    backend.requireWritableAccess()
                    backend.rebindRoot(originalRoot)
                    backend.requireWritableAccess()
                }
                read.requireCurrentAfterRebind(binding.expectedGeneration, rebind)
            }
            requireSelection()
        }
    }

    /** Departure must not lose the exact adopted activation while its acquisition slot still needs private settlement. */
    internal suspend fun settleAcquisitionBeforeDeparture(
        binding: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        lease: SelectedLibraryWriteLease, requireSelection: () -> Unit,
    ) {
        val context = currentCoroutineContext()
        val files = app.filesDir.toPath().toRealPath()
        val checkpoint = context::ensureActive
        requireSelection()
        // The issuing draft is at the previous activation. Ordinary returns with no pending draft do not require Files access.
        val attempts = androidRecipeAttempts(files, checkpoint)
        if (!attempts.hasPreviousActiveDraft(binding)) return
        val generation = binding.expectedGeneration.id
        val path = attempts.find(generation)
        if (path == null) {
            // A predicted draft slot plus an already-spent current generation is not proof that departure is safe.
            LocalLibraryDirectory(files.toFile()).requireUnspentCatalogRevision(generation)
            requireSelection()
            return
        }
        val intent = androidRecipeEditJournal(path.toFile(), checkpoint).readArchivedIntent(authority::readArchivedRecipePredecessor)
        if (intent.acquisition == null || intent.adoptedSelection() != binding) return
        val verified = verifyRecipeEditTarget(Uri.parse(binding.grant.exactUri), binding.expectedGeneration, requireSelection)
        confirmRecipeBeforePublication(files, binding, authority, lease, checkpoint, requireSelection, rememberedTip = verified)
        requireSelection()
    }

    private suspend fun confirmRecipeBeforePublication(
        files: Path, binding: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        lease: SelectedLibraryWriteLease, checkpoint: () -> Unit, requireSelection: () -> Unit,
        recipeOperation: String? = null, rememberedTip: Verified? = null,
    ): Verified? {
        // Apply, Import and Move all hold the writer lane here. None may take an unresolved Move off its recoverable selection.
        requireSelection()
        if (rememberedTip == null) RoomSelectedLibraryMerge.requireNoUnsettledMove(files, binding, checkpoint)
        requireSelection()
        val attempts = androidRecipeAttempts(files, checkpoint)
        val readPredecessor = { authority.readVerifiedRecipePredecessor(binding) }
        val verifySpend: (LocalLibraryRecipeEditJournal.Intent) -> Unit = { intent ->
            LocalLibraryDirectory(files.toFile()).requireAndroidRevisionSpend(
                intent.binding.expectedGeneration, intent.successor, requireSelection, checkpoint)
        }
        var verifiedChild: Verified? = null
        val verifyChild: suspend (LocalLibraryRecipeEditJournal.Intent) -> Unit = { intent ->
            val verified = requireVerifiedTree(rememberedTip
                ?: verifyRecipeEditTarget(Uri.parse(binding.grant.exactUri), binding.expectedGeneration, requireSelection))
            val root = verified.editRoot ?: throw UnsettledSelectedRecipeEdit()
            if (recipeRootKey(verified.tree, root) != intent.rootSha256) throw UnsettledSelectedRecipeEdit()
            verifiedChild = verified
        }
        val settleDraft: suspend (LocalLibraryRecipeEditJournal.Intent, Boolean) -> Unit = { intent, archivedOnly ->
            if (!settleAcquisitionDraft(attempts, intent, binding, authority, lease, requireSelection, archivedOnly)) {
                throw UnsettledSelectedRecipeEdit()
            }
        }
        if (recipeOperation == null) {
            attempts.settleCurrentForPublication(binding, readPredecessor, verifySpend, authority::read, verifyChild,
                authority::readArchivedRecipePredecessor, settleDraft, acquisitionOnly = rememberedTip != null, requireOwner = requireSelection)
        } else {
            attempts.prepareFollowingEdit(binding, recipeOperation, readPredecessor, verifySpend, authority::read, verifyChild,
                authority::readArchivedRecipePredecessor, settleDraft, requireSelection)
        }
        return verifiedChild
    }

    /** Reopen the completed Import's exact destination. The incoming grant and the provider writer are never needed again. */
    internal suspend fun recoverInterruptedImport(
        issuing: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        beforePointerReplace: () -> Unit, allowRecovery: Boolean,
    ): LibraryActivation? = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lane ->
            var expected = issuing
            fun requireSelection() {
                coroutineContext.ensureActive()
                lane.requireCurrent(files)
                if (authority.read() != expected) throw LibraryTreeUnavailable("The interrupted Import selection changed")
            }
            requireSelection()
            try {
                RoomSelectedLibraryMerge.discoverMove(files, issuing, ::requireSelection)
                return@withSelectedLibraryWriteLane null
            } catch (_: SelectedImportNeedsAttention) { /* Only typed unresolved evidence can enter the Import reader. */ }
            if (!allowRecovery) throw SelectedImportNeedsAttention()

            val tree = Uri.parse(issuing.grant.exactUri)
            val predecessor = issuing.expectedGeneration
            val adopted = withReadBackend(tree, scratchDirectory, ::requireSelection, bindAcrossChecks = true) { backend, read, checkpoint ->
                backend.requireWritableAccess()
                backend.openRootDirectory().use { held ->
                    val root = AndroidLibraryDescriptorAncestry.observe(held)
                    fun requireRoot() {
                        requireSelection()
                        backend.requireWritableAccess()
                        backend.rebindRoot(root)
                        backend.requireWritableAccess()
                    }
                    val observed = read.observeTip(predecessor)
                    if (observed.libraryId != predecessor.libraryId || observed.predecessorId != predecessor.id ||
                        observed.catalogSchema != predecessor.catalogSchema
                    ) throw SelectedImportNeedsAttention()
                    val receipt = RoomSelectedLibraryMerge.inspectCompletedImport(files, observed.id, issuing, ::requireSelection)
                        ?: throw SelectedImportNeedsAttention()
                    if (receipt.intent.candidate != observed || receipt.intent.destinationRootKey != selectedMergeRootKey(tree, root)) {
                        throw SelectedImportNeedsAttention()
                    }
                    fun requireEvidence() {
                        // No recipe attempt (including a spent ID) may be settled through the Import route.
                        LocalLibraryDirectory(files.toFile()).requireUnspentCatalogRevision(observed.id)
                        if (androidRecipeAttempts(files, checkpoint).find(observed.id) != null) throw SelectedImportNeedsAttention()
                        RoomSelectedLibraryMerge.requireImportRecoveryScope(files, issuing, receipt, ::requireSelection)
                    }
                    requireEvidence()
                    requireRoot()
                    readCatalog(read, observed, checkpoint) { _, _ -> Unit }
                    val next = authority.advanceOrReadVerifiedFolderGeneration(issuing, observed, beforePointerReplace) {
                        requireImportCutoverEvidence(requirePrivate = ::requireEvidence, requireProvider = {
                            requireRoot()
                            read.requireCurrent(observed, predecessor, verifyRetainedCatalog = true)
                            requireRoot()
                        })
                    }
                    expected = next
                    requireRoot()
                    read.requireCurrent(observed, predecessor)
                    requireRoot()
                    next
                }.also {
                    requireSelection()
                    backend.requireWritableAccess()
                }
            }
            requireSelection()
            adopted.selection.identity.let { LibraryActivation(it.libraryId, it.activation) }
        }
    }

    /** Scope a cold read to the exact selected folder and one completed direct successor. */
    internal suspend fun observeInterruptedRecipeSuccessor(issuedAt: LibraryActivation): LibraryGeneration? =
        reconcileInterruptedRecipe(issuedAt, advancePointer = false)?.generation

    /** Recover only the private pointer under the current Files grant. Never reissue the write or deliver an editor Save result. */
    internal suspend fun recoverInterruptedRecipeSuccessor(
        issuedAt: LibraryActivation, expectedBinding: LocalSelectedLibraryAuthority.Selected.Folder? = null,
        beforePointerReplace: () -> Unit = {},
    ): LibraryActivation? = reconcileInterruptedRecipe(issuedAt, advancePointer = true, expectedBinding, beforePointerReplace)?.activation

    private data class RecipeReconciliation(
        val generation: LibraryGeneration, val activation: LibraryActivation?, val intent: LocalLibraryRecipeEditJournal.Intent,
    )

    private suspend fun reconcileInterruptedRecipe(
        issuedAt: LibraryActivation, advancePointer: Boolean,
        expectedBinding: LocalSelectedLibraryAuthority.Selected.Folder? = null, beforePointerReplace: () -> Unit = {},
    ): RecipeReconciliation? = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        withSelectedLibraryWriteLane(files) { lane ->
            val authority = LocalLibrarySettingsBootstrap(files.toFile()).openExisting() ?: throw UnsettledSelectedRecipeEdit()
            val binding = authority.read() as? LocalSelectedLibraryAuthority.Selected.Folder ?: throw UnsettledSelectedRecipeEdit()
            val issuing = binding.selection.identity
            if (LibraryActivation(issuing.libraryId, issuing.activation) != issuedAt || binding.grant.returnedModes != 3 ||
                (expectedBinding != null && binding != expectedBinding)
            ) {
                throw UnsettledSelectedRecipeEdit()
            }
            if (advancePointer) RoomSelectedLibraryMerge.requireNoUnsettledMove(files, binding) {
                coroutineContext.ensureActive()
                lane.requireCurrent(files)
                if (authority.read() != binding) throw UnsettledSelectedRecipeEdit()
            }
            var expected = binding
            val tree = Uri.parse(binding.grant.exactUri)
            val predecessor = binding.expectedGeneration
            fun requireSelection() {
                coroutineContext.ensureActive()
                lane.requireCurrent(files)
                if (authority.read() != expected) throw UnsettledSelectedRecipeEdit()
            }
            val reconciliation = withReadBackend(tree, scratchDirectory, ::requireSelection, bindAcrossChecks = true) { backend, read, checkpoint ->
                backend.requireWritableAccess()
                backend.openRootDirectory().use { held ->
                    val root = AndroidLibraryDescriptorAncestry.observe(held)
                    fun requireRoot() {
                        requireSelection()
                        backend.requireWritableAccess()
                        backend.rebindRoot(root)
                        // Rebinding uses read access and can outlast loss of the write mode. Recheck both modes after it.
                        backend.requireWritableAccess()
                    }
                    val observed = read.observeTip(predecessor)
                    if (observed == predecessor) {
                        read.requireCurrent(predecessor)
                        requireRoot()
                        return@use null
                    }
                    if (observed.libraryId != predecessor.libraryId || observed.predecessorId != predecessor.id ||
                        observed.catalogSchema != predecessor.catalogSchema
                    ) throw UnsettledSelectedRecipeEdit()
                    val attempt = files.resolve("catalog-recipe-attempts-v1").resolve(observed.id)
                    val private = LocalLibraryDirectory(files.toFile())
                    fun requireRecordedEdit(): LocalLibraryRecipeEditJournal.Intent {
                        requireRoot()
                        try {
                            val ownedAttempt = canonicalLibraryDirectory(attempt.toFile(), files)
                            val proof = androidRecipeEditJournal(ownedAttempt.toFile(), checkpoint).observeForRecovery(binding)
                            if (proof.phase != LocalLibraryRecipeEditJournal.Phase.COMPLETED || proof.intent.successor != observed ||
                                proof.intent.rootSha256 != recipeRootKey(tree.toString(), root)
                            ) throw IOException("The interrupted edit has no exact private completion")
                            private.requireAndroidRevisionSpend(predecessor, observed, ::requireSelection, checkpoint)
                            return proof.intent
                        } catch (failure: IOException) { throw UnsettledSelectedRecipeEdit(failure) }
                    }
                    val intent = requireRecordedEdit()
                    readCatalog(read, observed, checkpoint) { _, _ -> Unit }
                    fun requireDestination(checkRetainedCatalog: Boolean) {
                        requireRecordedEdit()
                        read.requireCurrent(observed, predecessor, verifyRetainedCatalog = checkRetainedCatalog)
                        requireRoot()
                    }
                    requireDestination(checkRetainedCatalog = true)
                    val activation = if (!advancePointer) null else {
                        expected = authority.advanceOrReadVerifiedFolderGeneration(binding, observed, beforePointerReplace) {
                            // Do not carry a detached observation across the pointer swap. Rebind the current grant, tip and private evidence.
                            requireDestination(checkRetainedCatalog = true)
                        }
                        requireDestination(checkRetainedCatalog = false)
                        expected.selection.identity.let { LibraryActivation(it.libraryId, it.activation) }
                    }
                    RecipeReconciliation(observed, activation, intent)
                }.also {
                    requireSelection()
                    backend.requireWritableAccess()
                }
            }
            if (expectedBinding != null && reconciliation?.activation != null) {
                // Real Reconnect consumes only the child this attempt already adopted and closed. Debug pointer-only witnesses remain unchanged.
                val checkpoint = { coroutineContext.ensureActive() }
                settleAdoptedRevision(files, reconciliation.intent, expected, authority, lane, checkpoint) {
                    checkpoint()
                    lane.requireCurrent(files)
                }
            }
            reconciliation
        }
    }

    /** Only the still-owned writer may offer its live receipt. Reopen the full successor, then keep the exact grant, stage and tip checked at the private pointer swap. */
    internal suspend fun <T : Any> withBoundRecipeAdoption(
        edit: SelectedCatalogEdit.Completed<*>, lease: SelectedLibraryWriteLease, requirePredecessor: () -> Unit,
        advance: (() -> Unit) -> T, requireAdvanced: (T) -> Unit,
    ): T = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        val receipt = edit.receipt
        val intent = receipt.intent
        val tree = Uri.parse(intent.binding.grant.exactUri)
        fun requireWriter() {
            coroutineContext.ensureActive()
            edit.requireIssuingLease(lease, files)
            requirePredecessor()
        }
        requireWriter()
        receipt.requireCurrent()
        withReadBackend(tree, scratchDirectory, ::requireWriter) { backend, read, checkpoint ->
            backend.requireWritableAccess()
            val activated = backend.openRootDirectory().use { held ->
                val root = AndroidLibraryDescriptorAncestry.observe(held)
                if (recipeRootKey(tree.toString(), root) != intent.rootSha256) {
                    throw LibraryTreeUnavailable("The edited folder no longer matches the live receipt")
                }
                readCatalog(read, intent.successor, checkpoint) { _, _ -> Unit }
                fun requireDestination() {
                    checkpoint()
                    edit.requireIssuingLease(lease, files)
                    receipt.requireCurrent()
                    backend.requireWritableAccess()
                    backend.rebindRoot(root)
                    read.requireCurrent(intent.successor, intent.binding.expectedGeneration)
                    backend.rebindRoot(root)
                    backend.requireWritableAccess()
                    checkpoint()
                }
                fun beforeAdvance() {
                    requireWriter()
                    requireDestination()
                }
                beforeAdvance()
                val result = advance(::beforeAdvance)
                // The predecessor is no longer active. Never rerun the provider write to confirm delivery.
                requireAdvanced(result)
                requireDestination()
                result
            }
            backend.requireWritableAccess()
            checkpoint()
            activated
        }
    }

    internal suspend fun settleLiveRecipeAdoption(
        edit: SelectedCatalogEdit.Completed<*>, lease: SelectedLibraryWriteLease,
        adopted: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
    ): Boolean = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        val checkpoint = { coroutineContext.ensureActive() }
        settleAdoptedRevision(files, edit.receipt.intent, adopted, authority, lease, checkpoint) {
            checkpoint()
            edit.requireIssuingLease(lease, files)
        }
    }

    private suspend fun settleAdoptedRevision(files: Path, intent: LocalLibraryRecipeEditJournal.Intent,
        adopted: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        lease: SelectedLibraryWriteLease, checkpoint: () -> Unit, requireOwner: () -> Unit,
    ): Boolean {
        val attempts = androidRecipeAttempts(files, checkpoint)
        if (!attempts.settleRecordedAdoption(intent, adopted, authority::read, requireOwner)) return false
        if (intent.acquisition == null) return true
        return settleAcquisitionDraft(attempts, intent, adopted, authority, lease, requireOwner)
    }

    private suspend fun settleAcquisitionDraft(attempts: LocalSelectedRecipeAttempts, intent: LocalLibraryRecipeEditJournal.Intent,
        adopted: LocalSelectedLibraryAuthority.Selected.Folder, authority: LocalSelectedLibraryAuthority,
        lease: SelectedLibraryWriteLease, requireOwner: () -> Unit, archivedOnly: Boolean = false,
    ): Boolean {
        fun requireSelected() {
            requireOwner()
            if (authority.read() != adopted) throw UnsettledSelectedRecipeEdit()
        }
        fun terminal() = attempts.requireTerminalAcquisition(intent, adopted, ::requireSelected)
        val settled = try {
            SelectedAtelierDraftStore.settleAdopted(app, intent.binding, adopted, terminal(), lease, ::terminal, archivedOnly)
            true
        } catch (_: IOException) { false }
        catch (_: DirectoryIteratorException) { false }
        requireSelected()
        return settled
    }

    private fun recipeRootKey(tree: String, root: AndroidLibraryDescriptorAncestry.Observation) =
        backupSha256("pristinepage-selected-root-v1\n$tree\n$root".toByteArray(Charsets.UTF_8))

    private suspend fun <S : Any, R : Any> appendCatalogEditUnderLease(
        files: Path, lease: SelectedLibraryWriteLease, verified: Verified, operation: String, requireAuthority: () -> Unit,
        checkpoint: () -> Unit, binding: LocalSelectedLibraryAuthority.Selected.Folder?,
        onPublicationStarted: (LibraryGeneration) -> Unit = {},
        stage: suspend RoomLibraryCatalogStage.(RoomLibrarySavedCatalog.Snapshot, File, AcquisitionOriginalProbe) -> RoomLibraryCatalogStage.CatalogEdit<S, R>,
    ): SelectedCatalogEdit<S, R> {
        requireOpaqueId(operation)
        val selection = requireVerifiedTree(verified)
        val identity = selection.editRoot ?: throw IOException("The selected catalog edit requires the confirmed physical root")
        if (binding != null) {
            binding.requireExact(selection.tree, selection.generation)
            if (binding.grant.returnedModes != 3) throw IOException("The active library binding is read-only")
        }
        val privateOwner = localLibraryRootKey(files)
        val journal = LocalLibraryDirectory(files.toFile())
        fun requirePrivateOwner() {
            checkpoint()
            lease.requireCurrent(files)
            requireAuthority()
            if (localLibraryRootKey(files) != privateOwner) {
                throw IOException("The selected catalog edit lost its private owner")
            }
            checkpoint()
        }
        requirePrivateOwner()
        val attempts = androidRecipeAttempts(files, checkpoint)
        val attempt = attempts.requireNew(operation)
        val namespace = checkNotNull(attempt.parent)
        var pending: PendingCatalogCompletion<S>? = null
        val published: SelectedCatalogEdit<S, R> = LibraryProviderAttempt.runOwned { owner ->
            val providerCheckpoint = owner::requireCurrent
            val result = withRevisionAnchor(selection, files, providerCheckpoint, ::requirePrivateOwner) { anchor ->
                if (AndroidLibraryDescriptorAncestry.observe(anchor) != identity) {
                    throw LibraryTreeUnavailable("The selected edit folder no longer matches its confirmed physical root")
                }
                if (files.toFile().usableSpace < 3 * MAX_PORTABLE_BYTES) throw IOException("Not enough private space for the selected page edit")
                createRevisionAttempt(files, namespace, attempt, ::requirePrivateOwner)
                val attemptOwner = localLibraryRootKey(attempt)
                fun requireAttempt() {
                    requirePrivateOwner()
                    if (localLibraryRootKey(attempt) != attemptOwner) throw IOException("The private recipe edit stage changed")
                }
                val baseline = withRevisionIo(selection, attempt, anchor, providerCheckpoint, ::requireAttempt) { root ->
                    readCatalog(root.read, selection.generation, root.checkpoint) { _, snapshot -> snapshot }.value
                }
                val file = attempt.resolve("catalog.sqlite")
                val catalog = RoomLibraryCatalogStage(app, requireRefusalCurrent = {
                    withRevisionIo(selection, attempt, anchor, providerCheckpoint, ::requireAttempt) { root ->
                        root.read.requireCurrent(selection.generation)
                    }
                }, measureRenameCapacity = {
                    withRevisionIo(selection, attempt, anchor, providerCheckpoint, ::requireAttempt) { root ->
                        root.read.requireCurrent(selection.generation)
                        root.writable.guarded { root.writable.capacity(root.writable.root, anchor) }
                    }
                })
                val probe = AcquisitionOriginalProbe { plan, draft ->
                    withRevisionIo(selection, attempt, anchor, providerCheckpoint, ::requireAttempt) { root ->
                        root.read.requireCurrent(selection.generation)
                        plan.verifyOriginals(root.read::openAcquisitionOriginal, { draft.openOriginal(it.value) }, root.checkpoint)
                            .also { root.requireCurrent(); root.read.requireCurrent(selection.generation) }
                    }
                }
                val candidate = when (val prepared = catalog.stage(baseline, file.toFile(), probe)) {
                    is RoomLibraryCatalogStage.CatalogEdit.Ready -> prepared
                    is RoomLibraryCatalogStage.CatalogEdit.Refused -> {
                        if (prepared.retireEmptyAttempt) retireEmptyCatalogAttempt(attempt, namespace, ::requireAttempt)
                        return@withRevisionAnchor SelectedCatalogEdit.Refused(prepared.result)
                    }
                }
                candidate.rename.use { rename ->
                    requireAttempt()
                    val successor = LibraryGeneration(selection.generation.libraryId, operation, selection.generation.id, candidate.schema, candidate.catalog)
                    fun recordIntent() {
                        if (binding == null) return
                        val rootKey = recipeRootKey(selection.tree, identity)
                        val intent = LocalLibraryRecipeEditJournal.Intent(binding, rootKey, successor, candidate.acquisition?.proof)
                        val receiptJournal = androidRecipeEditJournal(attempt.toFile(), checkpoint)
                        val live = receiptJournal.start(intent) {
                            requireAttempt()
                            revisionWriter(selection, CancellationSignal(), checkpoint).requireExactAccess()
                        }
                        pending = PendingCatalogCompletion(receiptJournal, intent, live, candidate.result)
                    }
                    // Missing-original authorization is tied to its live intent. A rename needs no provider authority until the revision spend.
                    if (candidate.acquisition != null) recordIntent()
                    val authorization = if (candidate.acquisition != null) checkNotNull(pending).live.acquisitionMoveAuthorization()
                        else LocalLibraryMoveAuthorization(attempt.toFile())
                    val publish = try {
                        publishSelectedCatalogCandidate(selection, identity, anchor, attempt, file, successor, baseline, candidate,
                            lease, journal, authorization, providerCheckpoint, ::requireAttempt, onPublicationStarted,
                            beforeRevisionSpend = { if (candidate.acquisition == null) recordIntent() })
                    } catch (failure: CatalogRevisionCapacityRefused) {
                        if (rename == null || pending != null || failure.suppressed.isNotEmpty()) throw failure
                        rename.discardBeforeIntent()
                        retireEmptyCatalogAttempt(attempt, namespace, ::requireAttempt)
                        throw RepositoryFailure(OperationError(OperationErrorCode.RESOURCE_LIMIT, true, "selected_rename_no_space", rename.document.value))
                    }
                    SelectedCatalogEdit.Published(publish)
                }
            }
            requirePrivateOwner()
            // Check write access again after the last descriptor closes; a completed detached marker is not grant renewal.
            withLibraryProviderSignal { signal -> revisionWriter(selection, signal, providerCheckpoint).requireExactAccess() }
            requirePrivateOwner()
            result
        }
        val completion = pending
        return if (completion == null) published else {
            val detached = published as? SelectedCatalogEdit.Published ?: throw IOException("The catalog edit did not publish its exact successor")
            val receipt = completion.live.recordAfterProviderClosure(detached.generation)
            if (completion.journal.inspect(completion.intent) != LocalLibraryRecipeEditJournal.Phase.COMPLETED) {
                throw IOException("The private recipe edit receipt could not be reopened")
            }
            requirePrivateOwner()
            revisionWriter(selection, CancellationSignal(), checkpoint).requireExactAccess()
            SelectedCatalogEdit.Completed(receipt, completion.projection, lease)
        }
    }

    /** A definite refusal may retire its owned empty directory; a remaining entry is not cleanup authority. */
    private fun retireEmptyCatalogAttempt(attempt: Path, parent: Path, requireAttempt: () -> Unit) {
        requireAttempt()
        val parentOwner = localLibraryRootKey(parent)
        requireAttempt()
        Files.delete(attempt)
        if (localLibraryRootKey(parent) != parentOwner || !PlatformDirectorySync.sync(parent.toFile()) ||
            localLibraryRootKey(parent) != parentOwner
        ) throw IOException("The refused catalog removal is unconfirmed")
    }

    private fun createRevisionAttempt(files: Path, namespace: Path, attempt: Path, requireAuthority: () -> Unit) {
        requireAuthority()
        if (Files.notExists(namespace, NOFOLLOW_LINKS)) {
            Files.createDirectory(namespace)
            if (!PlatformDirectorySync.sync(files.toFile())) throw IOException("The catalog edit namespace is not durable")
        }
        if (canonicalLibraryDirectory(namespace.toFile(), files) != namespace) throw IOException("Invalid catalog edit namespace")
        Files.newDirectoryStream(namespace).use { entries ->
            var retained = 0
            for (entry in entries) {
                requireAuthority()
                if (++retained >= 4 || !Files.isDirectory(entry, NOFOLLOW_LINKS)) throw IOException("Retained catalog edit attempts need attention")
                try { requireOpaqueId(entry.fileName.toString()) } catch (_: IllegalArgumentException) {
                    throw IOException("Unrecognized private catalog edit evidence")
                }
            }
        }
        requireAuthority()
        Files.createDirectory(attempt)
        if (!PlatformDirectorySync.sync(namespace.toFile())) throw IOException("The private recipe edit attempt is not durable")
    }

    private suspend fun publishSelectedCatalogCandidate(
        selection: VerifiedTree, identity: AndroidLibraryDescriptorAncestry.Observation, anchor: ParcelFileDescriptor,
        attempt: Path, file: Path, successor: LibraryGeneration, baseline: RoomLibrarySavedCatalog.Snapshot,
        candidate: RoomLibraryCatalogStage.CatalogEdit.Ready<*>, lease: SelectedLibraryWriteLease, journal: LocalLibraryDirectory,
        authorization: LocalLibraryMoveAuthorization,
        checkpoint: () -> Unit, requireAuthority: () -> Unit, onPublicationStarted: (LibraryGeneration) -> Unit,
        beforeRevisionSpend: () -> Unit,
    ): LibraryGeneration = withRevisionIo(selection, attempt, anchor, checkpoint, requireAuthority) { root ->
        val predecessor = selection.generation
        root.read.requireCurrent(predecessor)
        val objects = baseline.originals.map { ObjectId(it.byteSha256, it.byteCount) }
        val editedObjects = candidate.snapshot.originals.map { ObjectId(it.byteSha256, it.byteCount) }
        val published = root.writable.guarded {
            AndroidSelectedLibraryDestination.use(root.writable, identity, attempt, authorization,
                successor, root.requireCurrent) { target ->
                target.requireReady(editedObjects.mapTo(HashSet(), ObjectId::sha256))
                val catalogBudget = catalogRevisionJournalBudget(candidate.catalog.byteCount)
                val publication = LibraryCatalogRevisionPublication(target, attempt, journal, root.requireCurrent, root.checkpoint,
                    onPublicationStarted, beforeRevisionSpend)
                val openStage = { Files.newInputStream(file, READ, NOFOLLOW_LINKS) }
                val verifyReopened: (File) -> Unit = { reopened ->
                    reader.verifyStagedProjection(reopened, candidate.snapshot, root.checkpoint)
                }
                val acquisition = candidate.acquisition
                if (acquisition == null) publication.publishCatalogOnlyUnderLease(lease, predecessor, successor, objects, editedObjects,
                    { root.writable.capacity(root.writable.root, anchor) },
                    catalogBudget, openStage, verifyReopened)
                else publication.publishAcquisitionUnderLease(lease, predecessor, successor, objects, editedObjects,
                    acquisition.originals, { root.writable.capacity(root.writable.root, anchor) }, catalogBudget, openStage, verifyReopened)
            }
        }
        // Independently reopen using the anchored read adapter after closing every destination writer descriptor.
        root.read.read(candidate.schema, published, published, MAX_TREE_ORIGINAL_BYTES) { _, reopened ->
            reader.verifyStagedProjection(reopened, candidate.snapshot, root.checkpoint)
            LibraryBackupRead.Projection(Unit, editedObjects)
        }
        root.requireCurrent()
        published
    }

    private fun revisionWriter(selection: VerifiedTree, signal: CancellationSignal, checkpoint: () -> Unit): AndroidLibraryWritableFolder.WritableTree {
        val tree = Uri.parse(selection.tree)
        val root = localTreeDocumentId(tree) ?: throw LibraryTreeUnavailable("This folder provider is not supported")
        return AndroidLibraryWritableFolder.WritableTree(app, tree, root, signal, checkpoint, AndroidLibraryWritableFolder.Access.PERSISTED)
    }

    private suspend fun <T> withRevisionAnchor(selection: VerifiedTree, scratch: Path, checkpoint: () -> Unit,
        requireAuthority: () -> Unit, use: suspend (ParcelFileDescriptor) -> T,
    ): T {
        var owned: ParcelFileDescriptor? = null
        var primary: Throwable? = null
        try {
            withLibraryProviderSignal { signal ->
                requireAuthority()
                val writable = revisionWriter(selection, signal, checkpoint)
                writable.requireExactAccess()
                owned = Backend(app, writable.tree, writable.root, scratch, signal, checkpoint).openRootDirectory()
                writable.requireExactAccess()
            }
            return use(checkNotNull(owned))
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try { owned?.close() } catch (failure: Exception) {
                if (primary == null) throw failure
                if (primary !== failure) primary.addSuppressed(failure)
            }
        }
    }

    private suspend fun <T> withRevisionIo(selection: VerifiedTree, scratch: Path, anchor: ParcelFileDescriptor,
        checkpoint: () -> Unit, requireAuthority: () -> Unit, use: (HeldRevisionRoot) -> T,
    ): T = withLibraryProviderSignal { signal ->
        val writable = revisionWriter(selection, signal, checkpoint)
        val backend = Backend(app, writable.tree, writable.root, scratch, signal, checkpoint)
        val identity = AndroidLibraryDescriptorAncestry.observe(anchor)
        fun requireCurrent() {
            checkpoint()
            requireAuthority()
            writable.requireExactAccess()
            backend.rebindRoot(identity)
            checkpoint()
        }
        requireCurrent()
        val result = use(HeldRevisionRoot(backupRead(LibraryTreeReadSource(writable.root, backend), scratch, checkpoint),
            ::requireCurrent, checkpoint, writable))
        requireCurrent()
        result
    }

    /** Runs the commit under the admitted roots and provider owner. The private completion token stays provisional until all provider scopes close. */
    internal suspend fun appendMerge(plan: MergePlan, generation: LibraryGeneration, scratch: Path,
        journal: LocalLibraryMergeJournal, spend: LocalLibraryMoveAuthorization, requireAuthority: () -> Unit,
        move: SelectedLibraryMoveIntent?, importIssuer: LocalSelectedLibraryAuthority.Selected.Folder?, beforeFirstMutation: () -> Unit,
        verifyReopened: (File) -> Unit,
    ): SelectedAppend = withVerifiedPairOriginals(plan.destination, plan.incoming, requireAuthority, appended = generation) { left, right, pair ->
        val writable = pair.writableDestination()
        fun requireRoots() {
            pair.requireCurrent()
            writable.requireExactAccess()
        }
        val intent = LibraryMergeIntent(selectedMergeRootKey(left.tree, pair.destinationIdentity), selectedMergeRootKey(right.tree, pair.incomingIdentity),
            left.generation, right.generation, generation,
            issuingImport = importIssuer?.let { LibraryMergeIntent.SelectedImport.capture(it) })
        val maximum = RoomLibraryCatalogReader.MAX_PORTABLE_BYTES
        val metadata = generation.catalog.byteCount + 16L * 1024 * (plan.candidate.catalog.originals.size + 8L)
        if (scratch.toFile().usableSpace < maximum) throw IOException("Not enough private space to reopen the merged library")
        writable.guarded {
            AndroidSelectedLibraryDestination.use(writable, pair.destinationIdentity, scratch, spend, generation, ::requireRoots, beforeFirstMutation) { target ->
                val originalNames = plan.candidate.catalog.originals.mapTo(HashSet()) { it.byteSha256 }
                target.requireReady(originalNames)
                val available = pair.availableDestinationBytes()
                val estimated = LibraryMergePayloads.estimate(plan.candidate, left.snapshot.originals, right.snapshot.originals,
                    target::open, pair.incoming::open, ::requireRoots, metadata, available, pair.checkpoint)
                if (pair.availableDestinationBytes() < estimated.requiredBytes) throw IOException("Not enough space for the library transfer")
                requireRoots()
                if (target.generationInventory(pair.checkpoint).tip != intent.destination) throw IOException("The destination generation changed")
                if (pair.incoming.generationInventory(pair.checkpoint).tip != intent.incoming) throw IOException("The incoming generation changed")
                val completion = journal.startSelected(intent, pair.checkpoint, ::requireRoots, move, importIssuer,
                    requireImportOwner = if (importIssuer == null) null else requireAuthority)
                target.requireReady(originalNames)
                val published = LibraryMergePublication(target, pair.incoming, scratch, ::requireRoots, pair.checkpoint)
                    .publish(intent, LibraryMergeIntent.Resume.WRITE_MISSING, plan.candidate, left.snapshot.originals, right.snapshot.originals,
                        pair.availableDestinationBytes(), metadata, { journal.openStage(generation.id) }, verifyReopened)
                SelectedAppend(published, completion)
            }
        }
    }

    private suspend fun <T> withVerifiedPairOriginals(left: PairInput, right: PairInput, requireAuthority: () -> Unit,
        appended: LibraryGeneration? = null, confirmedMove: ReopenMoveRoots? = null, forImport: Boolean = false,
        project: (PairMember, PairMember, PairedOriginals) -> T,
    ): T = withContext(Dispatchers.IO) {
        LibraryProviderAttempt.runOwned { owner ->
            val checkpoint = owner::requireCurrent
            fun requireIssuingAuthority() {
                checkpoint()
                requireAuthority()
                checkpoint()
            }
            requireIssuingAuthority()
            val a = localTreeDocumentId(left.tree) ?: throw LibraryTreeUnavailable("This folder provider is not supported")
            val b = localTreeDocumentId(right.tree) ?: throw LibraryTreeUnavailable("This folder provider is not supported")
            // Documents and primary may spell the same location differently. Import needs a physical verdict before asking for a separation hint.
            val hints = if (forImport) null else LibraryTreeAncestryHint.parentHops(a, b)
            val scratchRoot = canonicalLibraryDirectory(scratchDirectory, app.filesDir.toPath().toRealPath())
            val detached = withLibraryProviderSignal { signal ->
                LibraryPairScratch.use(scratchRoot, bind = ::bindScratch) { scratch ->
                    val first = Backend(app, left.tree, a, scratch, signal, checkpoint)
                    val second = Backend(app, right.tree, b, scratch, signal, checkpoint)
                    first.openRootDirectory().use { heldLeft ->
                        second.openRootDirectory().use { heldRight ->
                            val leftIdentity = AndroidLibraryDescriptorAncestry.observe(heldLeft)
                            val rightIdentity = AndroidLibraryDescriptorAncestry.observe(heldRight)
                            if (left.root?.let { it != leftIdentity } == true || right.root?.let { it != rightIdentity } == true) {
                                throw LibraryTreeUnavailable("A confirmed library folder changed")
                            }
                            if (forImport) requireDistinctLibraryImportSource(leftIdentity.identity, rightIdentity.identity) {
                                first.rebindRoot(leftIdentity)
                                second.rebindRoot(rightIdentity)
                                requireIssuingAuthority()
                            }
                             if (confirmedMove != null && (selectedMergeRootKey(left.tree, leftIdentity) != confirmedMove.destination ||
                                 selectedMergeRootKey(right.tree, rightIdentity) != confirmedMove.source)
                            ) throw LibraryTreeUnavailable("The confirmed Move roots changed")
                            val separationHint = hints ?: LibraryTreeAncestryHint.parentHops(a, b)
                            AndroidLibraryDescriptorAncestry.withDerivedAnchor(heldLeft, heldRight, separationHint, checkpoint) { requireAncestry ->
                                fun requireCurrent() {
                                    requireIssuingAuthority()
                                    first.rebindRoot(leftIdentity)
                                    second.rebindRoot(rightIdentity)
                                    requireAncestry()
                                    requireIssuingAuthority()
                                }
                                val leftObjects = LibraryTreeReadSource(a, first)
                                val rightObjects = LibraryTreeReadSource(b, second)
                                val leftRead = backupRead(leftObjects, scratch, checkpoint)
                                val rightRead = backupRead(rightObjects, scratch, checkpoint)
                                requireCurrent()
                                val verifiedLeft = readCatalog(leftRead, left.expected, checkpoint, first::member).value
                                requireCurrent()
                                 val verifiedRight = readCatalog(rightRead, right.expected, checkpoint, second::member).value
                                 fun requireBothTips() {
                                     requireCurrent()
                                      leftRead.requireCurrent(verifiedLeft.generation, confirmedMove?.retained, verifyRetainedCatalog = confirmedMove?.retained != null)
                                    rightRead.requireCurrent(verifiedRight.generation)
                                    requireCurrent()
                                 }
                                 requireBothTips()
                                  val projected = project(verifiedLeft, verifiedRight, PairedOriginals(leftObjects, rightObjects, ::requireCurrent,
                                      checkpoint, { availableBytes(heldLeft) }, leftIdentity, rightIdentity, ::requireBothTips, {
                                         AndroidLibraryWritableFolder.WritableTree(app, left.tree, a, signal, checkpoint,
                                             AndroidLibraryWritableFolder.Access.PERSISTED)
                                     }))
                                 if (appended == null) requireBothTips() else {
                                     requireCurrent()
                                     val replacement = backupRead(LibraryTreeReadSource(a, first), scratch, checkpoint)
                                     replacement.requireCurrent(appended)
                                     rightRead.requireCurrent(verifiedRight.generation)
                                     requireCurrent()
                                 }
                                projected
                            }
                        }
                    }
                }
            }
            requireIssuingAuthority()
            detached
        }
    }

    private fun bindScratch(path: Path): () -> Unit {
        val key = localLibraryRootKey(path)
        return { if (localLibraryRootKey(path) != key) throw IOException("The library verification attempt changed") }
    }

    private fun availableBytes(directory: ParcelFileDescriptor): Long = try {
        val volume = Os.fstatvfs(directory.fileDescriptor)
        if (volume.f_frsize <= 0L || volume.f_bavail < 0L) throw ArithmeticException()
        Math.multiplyExact(volume.f_frsize, volume.f_bavail)
    } catch (_: ErrnoException) {
        throw IOException("The selected library capacity is unavailable")
    } catch (_: ArithmeticException) {
        throw IOException("The selected library capacity is unavailable")
    }

    private fun <T : Any> readCatalog(read: LibraryBackupRead, expected: LibraryGeneration?, checkpoint: () -> Unit,
        project: (LibraryGeneration, RoomLibrarySavedCatalog.Snapshot) -> T,
    ): LibraryBackupRead.Verified<T> =
        try { read.read(reader.schemaVersion, expected, expected, MAX_TREE_ORIGINAL_BYTES) { generation, file ->
            reader.read(file) { sql ->
                val catalog = LibraryPortableCatalogProjection(sql, checkpoint = checkpoint).snapshot()
                LibraryBackupRead.Projection(project(generation, catalog), catalog.originals.map { ObjectId(it.byteSha256, it.byteCount) })
            }
        } } catch (_: UnexpectedLibraryTip) {
            throw SelectedLibraryTipChanged()
        }

    /** Stream one original into caller-owned disposable output. The caller must discard that output on any failure and verify closure before using it. */
    suspend fun copyOriginal(verified: Verified, blob: SourceBlobId, output: OutputStream) {
        val selected = requireVerifiedTree(verified)
        val id = selected.original(blob)
        readTree(Uri.parse(selected.tree)) { read, _ -> read.copyExactOriginal(selected.generation, id, output) }
    }

    /** Borrow the closed file read-only; the caller must finish all file-backed and native work and close every borrowed handle before the callback exits. Discard provisional decoder output on any failed revalidation, cleanup or canceled result delivery. */
    suspend fun withVerifiedOriginal(
        verified: Verified, blob: SourceBlobId, block: suspend CoroutineScope.(File) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        val selected = requireVerifiedTree(verified)
        val objectId = selected.original(blob)
        if (!ORIGINAL.tryLock()) throw IOException("A library original is already being read")
        try {
            val checkpoint = { coroutineContext.ensureActive() }
            val scratch = canonicalLibraryDirectory(scratchDirectory, app.filesDir.toPath().toRealPath())
            if (scratch.toFile().usableSpace < objectId.byteCount + 16L * 1024) {
                throw IOException("Not enough private space to read the selected original")
            }
            LibraryOriginalScratch(scratch).use(checkpoint, { copyOriginal(selected, blob, it) }) { file ->
                Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS).use {
                    transferExactBytes(it, null, objectId.byteCount, objectId.sha256, checkpoint)
                }
                checkpoint()
                coroutineScope { block(file) }
                checkpoint()
                readTree(Uri.parse(selected.tree)) { read, _ -> read.requireCurrent(selected.generation) }
            }
        } finally { ORIGINAL.unlock() }
    }

    private fun requireVerifiedTree(verified: Verified): VerifiedTree =
        verified as? VerifiedTree ?: throw IOException("The library tree was not verified by this reader")

    /** Rebuild a private Room catalog without importing original bytes. This detached read cannot activate a library or commit an edit. */
    suspend fun <T : Any> openWorkingCatalog(
        verified: Verified, block: suspend CoroutineScope.(DocumentCatalog) -> T,
    ): T = useWorkingCatalog({ verified }, {}) { catalog, _, _ -> block(catalog) }

    /** A detached read-only original port under the same verified catalog lifetime; it cannot change the selected library. */
    suspend fun openWorkingOriginals(
        verified: Verified, block: suspend CoroutineScope.(ScopedCommittedOriginals) -> Unit,
    ) = useWorkingCatalog({ verified }, {}) { _, originals, _ -> block(originals) }

    internal suspend fun <T : Any> useSelectedWorkingLibrary(
        tree: Uri, generation: LibraryGeneration, confirmSelection: suspend () -> Unit,
        block: suspend CoroutineScope.(DocumentCatalog, ScopedCommittedOriginals, EditablePages) -> T,
    ): T = useWorkingCatalog({ attempt -> verifyExact(tree, generation, attempt) }, confirmSelection, block)

    private suspend fun <T : Any> useWorkingCatalog(
        verify: suspend (File) -> Verified, confirmSelection: suspend () -> Unit,
        block: suspend CoroutineScope.(DocumentCatalog, ScopedCommittedOriginals, EditablePages) -> T,
    ): T = withContext(Dispatchers.IO) {
        if (!WORKING.tryLock()) throw IOException("A library working catalog is already open")
        try {
            val checkpoint = { coroutineContext.ensureActive() }
            val scratch = canonicalLibraryDirectory(scratchDirectory, app.filesDir.toPath().toRealPath())
            if (scratch.toFile().usableSpace < 3 * MAX_PORTABLE_BYTES) throw IOException("Not enough private space for a library working catalog")
            // The WORKING lock excludes any live operation, so every existing library-working-* directory is
            // abandoned scratch from an earlier failed open. Retire it instead of blocking the library forever.
            Files.newDirectoryStream(scratch, "library-working-*").use { leftovers ->
                for (leftover in leftovers) {
                    runCatching { leftover.toFile().deleteRecursively() }
                }
            }
            checkpoint()
            val attempt = Files.createTempDirectory(scratch, "library-working-")
            val file = attempt.resolve("working.sqlite").toFile()
            val stage = RoomLibraryCatalogStage(app)
            var mayRetire = true
            try {
                confirmSelection()
                val selected = requireVerifiedTree(verify(attempt.toFile()))
                val tree = Uri.parse(selected.tree)
                confirmSelection()
                val snapshot = readTree(tree, attempt.toFile()) { read, _ ->
                    try { read.read(reader.schemaVersion, selected.generation, selected.generation) { _, catalog ->
                        reader.read(catalog) { sql ->
                            // The exact proof already admitted membership. This graph owns no payload; each original read authenticates bytes anew.
                            LibraryBackupRead.Projection(LibraryPortableCatalogProjection(sql, checkpoint = checkpoint).snapshot(), emptyList())
                        }
                    }.value } catch (_: UnexpectedLibraryTip) {
                        throw LibraryTreeUnavailable("The selected library generation changed")
                    }
                }
                mayRetire = false
                stage.write(snapshot, file, acknowledgeClose = { mayRetire = true })
                reader.verifyStagedProjection(file, snapshot, checkpoint)
                val access = LibraryWorkingCatalogAccess {
                    confirmSelection()
                    readTree(tree, attempt.toFile()) { read, _ ->
                        try { read.requireCurrent(selected.generation) }
                        catch (_: IOException) { throw LibraryTreeUnavailable("The selected library catalog changed or is unavailable") }
                    }
                    confirmSelection()
                }
                val originals = workingOriginals(selected, snapshot, access, checkpoint)
                mayRetire = false
                val result = stage.useCatalog(file, access, acknowledgeClose = { mayRetire = true }) { catalog, editable ->
                    block(catalog, originals, editable)
                }
                access.requireCurrent()
                result
            } finally {
                // Only close-acknowledged, attempt-owned working files are retired; uncertain attempts consume the bounded private budget.
                if (mayRetire) try {
                    for (name in listOf("working.sqlite", "working.sqlite-journal", "working.sqlite-wal", "working.sqlite-shm")) {
                        Files.deleteIfExists(attempt.resolve(name))
                    }
                    Files.delete(attempt)
                } catch (_: IOException) { /* Retain the attempt on uncertain cleanup; no other directory is a target. */ }
            }
        } finally {
            WORKING.unlock()
        }
    }

    private fun workingOriginals(
        selected: VerifiedTree, snapshot: RoomLibrarySavedCatalog.Snapshot, access: LibraryWorkingCatalogAccess, checkpoint: () -> Unit,
    ): ScopedCommittedOriginals {
        val sources = snapshot.sources.associateBy { checkpoint(); it.sourceId }
        val blobs = snapshot.originals.associateBy { checkpoint(); it.sourceBlobId }
        return ScopedCommittedOriginals { id, expected, read ->
            access.read {
                val source = sources[id.value] ?: throw RepositoryFailure(OperationError(
                    OperationErrorCode.SOURCE_UNAVAILABLE, false, "source_not_found", id.value,
                ))
                val blob = blobs.getValue(source.sourceBlobId)
                if (expected != null && (source != expected.source.copy(refCount = source.refCount) ||
                        blob != expected.blob.copy(sourceCount = blob.sourceCount))) {
                    throw RepositoryFailure(OperationError(OperationErrorCode.INTEGRITY_FAILED, false, "committed_source_binding_mismatch", id.value))
                }
                val inspection = SourceInspection(blob.mime, PixelSize(blob.encodedWidth, blob.encodedHeight),
                    PixelSize(source.width, source.height), source.exifOrientation, source.profileSha256,
                    source.conversionFingerprint, source.pixelSha256)
                val binding = CommittedSourceBinding(id, SourceBlobId(blob.sourceBlobId), blob.byteSha256, blob.byteCount, inspection)
                try {
                    withVerifiedOriginal(selected, binding.sourceBlobId) { file ->
                        access.requireLoanDelivery()
                        read(binding, file)
                    }
                } catch (_: UnexpectedLibraryTip) {
                    throw LibraryTreeUnavailable("The selected library generation changed during decode")
                }
            }
        }
    }

    private suspend fun <T> readTree(
        tree: Uri, scratchLocation: File = scratchDirectory, block: (LibraryBackupRead, () -> Unit) -> T,
    ): T = withReadBackend(tree, scratchLocation) { backend, read, checkpoint ->
        backend.requireRoot()
        val result = block(read, checkpoint)
        backend.requireRoot()
        result
    }

    private suspend fun <T> withReadBackend(
        tree: Uri, scratchLocation: File, requireOwner: () -> Unit = {}, bindAcrossChecks: Boolean = false,
        block: (Backend, LibraryBackupRead, () -> Unit) -> T,
    ): T = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        LibraryProviderAttempt.run {
            withLibraryProviderSignal { signal ->
                val root = localTreeDocumentId(tree) ?: throw LibraryTreeUnavailable("This folder provider is not supported")
                requireOwner()
                val scratch = canonicalLibraryDirectory(scratchLocation, app.filesDir.toPath().toRealPath())
                val backend = Backend(app, tree, root, scratch, signal, checkpoint)
                block(backend, backupRead(LibraryTreeReadSource(root, backend, bindAcrossChecks), scratch, checkpoint), checkpoint)
            }
        }
    }

    private fun backupRead(source: LibraryTreeReadSource, scratch: Path, checkpoint: () -> Unit) =
        LibraryBackupRead(source, scratch, MAX_PORTABLE_BYTES, checkpoint)

    private class Backend(
        private val app: Context, private val tree: Uri, private val rootId: String,
        private val privateScratch: Path, private val signal: CancellationSignal, private val checkpoint: () -> Unit,
    ) : LibraryTreeReadSource.Backend {
        private val resolver = app.contentResolver
        private val admitted = HashMap<String, Binding>()
        private data class Binding(val parent: String, val entry: LibraryTreeReadSource.Entry)

        fun member(generation: LibraryGeneration, catalog: RoomLibrarySavedCatalog.Snapshot) = PairMember(tree, generation, catalog)

        fun requireWritableAccess() {
            AndroidLibraryWritableFolder.WritableTree(app, tree, rootId, signal, checkpoint,
                AndroidLibraryWritableFolder.Access.PERSISTED).requireExactAccess()
        }

        fun backupDestination(tree: Uri, root: String, access: AndroidLibraryWritableFolder.Access, requireScope: () -> Unit) =
            AndroidLibraryWritableFolder.WritableTree(app, tree, root, signal, requireScope, access)

        fun requireReadAccess() = checkAccess()

        fun requireRoot() {
            checkAccess()
            val rows = query(document(rootId), 1, checkpoint)
            if (rows.singleOrNull()?.let { it.id == rootId && it.directory } != true) {
                throw LibraryTreeUnavailable("The selected library root could not be verified")
            }
        }

        fun openRootDirectory(): ParcelFileDescriptor {
            requireRoot()
            val descriptor = try {
                LibraryProviderMutationObservation.readOpen()
                resolver.openFileDescriptor(document(rootId), "r", signal)
            } catch (_: SecurityException) {
                throw LibraryTreeUnavailable("The selected library directory is unavailable")
            } catch (_: OperationCanceledException) {
                checkpoint()
                throw LibraryTreeUnavailable("The selected library directory open was canceled")
            } ?: throw LibraryTreeUnavailable("The selected library directory is unavailable")
            try {
                checkAccess()
                return descriptor
            } catch (failure: Throwable) {
                try { descriptor.close() } catch (closeFailure: Exception) { failure.addSuppressed(closeFailure) }
                throw failure
            }
        }

        fun rebindRoot(held: AndroidLibraryDescriptorAncestry.Observation) {
            openRootDirectory().use {
                if (AndroidLibraryDescriptorAncestry.observe(it) != held) throw LibraryTreeUnavailable("The selected library directory changed")
            }
        }

        override fun requireIndependentScratch(scratch: Path) {
            // The admitted AOSP provider's primary tree addresses shared storage only. Scratch is a verified app-private files directory.
            if (scratch != privateScratch) throw IOException("The library verifier needs private scratch storage")
        }

        override fun list(parentId: String, maximum: Int, checkpoint: () -> Unit): List<LibraryTreeReadSource.Entry> {
            checkAccess()
            if (parentId != rootId && admitted[parentId]?.entry?.directory != true) {
                throw IOException("The library directory was not enumerated in the selected tree")
            }
            val before = admitted.filterValues { it.parent == parentId }
            val items = query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId), maximum, checkpoint)
            for (entry in items) {
                if (entry.id == rootId || entry.id == parentId) throw IOException("The selected library contains a directory alias")
                val old = admitted[entry.id]
                if (old != null && old != Binding(parentId, entry)) throw IOException("A document identity changed in the selected tree")
            }
            before.keys.forEach(admitted::remove)
            items.forEach { admitted[it.id] = Binding(parentId, it) }
            return items
        }

        override fun open(id: String): InputStream {
            checkAccess()
            val item = admitted[id] ?: throw IOException("The library file was not enumerated in the selected tree")
            if (item.entry.directory) throw IOException("The enumerated library entry is not a file")
            val descriptor = try {
                LibraryProviderMutationObservation.assetOpen()
                resolver.openAssetFileDescriptor(document(id), "r", signal)
            } catch (_: SecurityException) {
                throw LibraryTreeUnavailable("The selected library file is unavailable")
            } catch (_: OperationCanceledException) {
                checkpoint()
                throw IOException("The selected library file was canceled")
            } ?: throw LibraryTreeUnavailable("The selected library file is unavailable")
            try {
                checkAccess()
                return descriptor.createInputStream()
            } catch (failure: Throwable) {
                try { descriptor.close() } catch (closeFailure: Exception) { failure.addSuppressed(closeFailure) }
                throw failure
            }
        }

        private fun document(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

        private fun query(uri: Uri, maximum: Int, checkpoint: () -> Unit): List<LibraryTreeReadSource.Entry> {
            checkpoint()
            val entries = try {
                LibraryProviderMutationObservation.query()
                resolver.query(uri, LibraryTreeProviderRows.projection, null, null, null, signal).use {
                    LibraryTreeProviderRows.read(it, maximum, checkpoint)
                }
            } catch (_: SecurityException) {
                throw LibraryTreeUnavailable("The selected library directory is unavailable")
            } catch (_: IllegalArgumentException) {
                throw LibraryTreeUnavailable("The selected library directory is unavailable")
            } catch (_: OperationCanceledException) {
                checkpoint()
                throw IOException("The selected library directory query was canceled")
            }
            checkAccess()
            return entries
        }

        private fun checkAccess() {
            checkpoint()
            if (!hasTrustedLocalProvider(app) || !hasExactReadGrant(app, tree)) {
                throw LibraryTreeUnavailable("Reconnect the selected library folder")
            }
        }
    }

    companion object {
        private const val AUTHORITY = "com.android.externalstorage.documents"
        private const val PACKAGE = "com.android.externalstorage"
        // This caps one detached admission's cumulative provider I/O, not storage capacity or single-scan size.
        internal const val MAX_TREE_ORIGINAL_BYTES = 8L * 1024 * 1024 * 1024
        private val WORKING = Mutex()
        private val ORIGINAL = Mutex()

        internal fun selectedBackupSeparationHint(source: Uri, destination: Uri): Pair<Int, Int> {
            val from = localTreeDocumentId(source) ?: throw LibraryTreeUnavailable("The selected backup source is unavailable")
            val to = localTreeDocumentId(destination) ?: throw IOException("The backup destination is unavailable")
            return LibraryTreeAncestryHint.parentHops(from, to)
        }

        private fun hasExactReadGrant(app: Context, tree: Uri): Boolean =
            app.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == tree.toString() }

        /** Exact primary shared-storage or AOSP Documents-subtree grant. Never a volume root, single document URI, or translated filesystem path. */
        fun localTreeDocumentId(uri: Uri): String? {
            if (uri.scheme != "content" || uri.encodedAuthority != AUTHORITY || uri.encodedQuery != null || uri.encodedFragment != null ||
                uri.toString().length > 4096 || !DocumentsContract.isTreeUri(uri)
            ) return null
            val id = DocumentsContract.getTreeDocumentId(uri)
            // AOSP may identify the same Documents child by its more specific home root. Keep that identifier verbatim for grants and provider calls.
            if (id.length > 2048 || (!id.startsWith("primary:") && !id.startsWith("home:")) ||
                id.substringAfter(':').split('/').any { it.isBlank() || it == "." || it == ".." || it.any(Char::isISOControl) } ||
                DocumentsContract.buildTreeDocumentUri(AUTHORITY, id).toString() != uri.toString()
            ) return null
            return id
        }

        fun hasTrustedLocalProvider(context: Context): Boolean {
            val resolved = context.packageManager.resolveContentProvider(AUTHORITY, 0) ?: return false
            return resolved.enabled && resolved.packageName == PACKAGE && resolved.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
        }
    }
}

/** Known loss of provider identity or access; private scratch and callback exceptions are not this state. */
internal open class LibraryTreeUnavailable(message: String) : IOException(message)

internal fun selectedMergeRootKey(tree: Uri, observation: AndroidLibraryDescriptorAncestry.Observation): String =
    backupSha256("pristinepage-selected-root-v1\n$tree\n$observation".toByteArray(Charsets.UTF_8))

/** An unverified interruption is not proof of lost platform access or permission to replay. */
internal class UnsettledSelectedRecipeEdit(cause: Throwable? = null) : IOException("The selected edit could not be settled", cause)

internal fun androidRecipeEditJournal(attempt: File, checkpoint: () -> Unit = {}): LocalLibraryRecipeEditJournal =
    LocalLibraryRecipeEditJournal(attempt, checkpoint = checkpoint, nodeIdentity = { path, _ -> androidPrivateLibraryNode(path) })

internal fun androidRecipeAttempts(files: Path, checkpoint: () -> Unit) =
    LocalSelectedRecipeAttempts(files, checkpoint = checkpoint, nodeIdentity = { path, _ -> androidPrivateLibraryNode(path) })

internal fun androidPrivateLibraryNode(path: Path): Pair<Long, Long> =
    try { Os.lstat(path.toString()).let { it.st_dev to it.st_ino } }
    catch (failure: ErrnoException) { throw IOException("The private library file cannot be identified", failure) }

/** Register before calling the synchronous resolver. The caller owns any returned descriptor while checking cancellation. */
internal suspend fun <T> withLibraryProviderSignal(block: (CancellationSignal) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        if (continuation.isActive) continuation.resumeWith(runCatching { block(signal) })
    }
