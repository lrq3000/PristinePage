package app.pristinepage.data.library

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.data.db.RetainingRoomOpenHelper
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.db.PortableV8Database
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected.Folder
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.ImportBatch
import app.pristinepage.data.model.ImportSessionId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.requireOpaqueId
import app.pristinepage.data.model.requireStoredAlbumTitle
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.AtelierPublicationReceipt
import app.pristinepage.data.repository.AtelierSavedPages
import app.pristinepage.data.repository.BoundSourceIngest
import app.pristinepage.data.repository.FileOperationOwners
import app.pristinepage.data.repository.ImportSelections
import app.pristinepage.data.repository.ImportSessionLifecycle
import app.pristinepage.data.repository.PrivateImportStore
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.RoomAtelierDrafts
import app.pristinepage.data.repository.ScopedCommittedOriginals
import app.pristinepage.data.repository.SourceInput
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** App-private staging for one recorded writable Selected binding. The caller still owns the foreground activation and any external grant, writer journal, pointer adoption and Save delivery. */
class SelectedAtelierDraftStore internal constructor(
    context: Context, private val provider: SourceInput, private val inspector: SourceInspector, private val admission: RecipeAdmission,
    private val archiveByteLimit: Long,
) {
    constructor(context: Context, provider: SourceInput, inspector: SourceInspector, admission: RecipeAdmission) :
        this(context, provider, inspector, admission, MAX_SELECTED_ATELIER_ARCHIVE_BYTES)

    private val app = context.applicationContext
    private val closedCatalogs = RoomLibraryCatalogReader(app, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
    class FrozenReview internal constructor(val draft: AtelierDraftView, reviewed: List<EditablePage>,
        val appendTarget: SelectedAtelierAppendTarget?, val canOfferSave: Boolean,
    ) {
        val reviewed: List<EditablePage> = java.util.Collections.unmodifiableList(reviewed.toList())
    }

    /** Resolve only private pointer evidence; this does not open the selected tree or create a draft. */
    suspend fun selectedGenerationId(issuedAt: LibraryActivation): String = withContext(Dispatchers.IO) {
        ensureActive()
        currentFolder(app.filesDir.canonicalFile, issuedAt).expectedGeneration.id
    }

    /** Request creation only for an explicit new draft. Ports and any source file loans must stay inside the structured action. */
    suspend fun <T> use(
        issuedAt: LibraryActivation, generationId: String, createIfMissing: Boolean = false,
        action: suspend CoroutineScope.(Scope) -> T,
    ): T? {
        var undelivered: AutoCloseable? = null
        try {
            return withContext(Dispatchers.IO) {
                val files = app.filesDir.canonicalFile
                val binding = currentFolder(files, issuedAt)
                if (binding.expectedGeneration.id != generationId) changed()
                withSlot(files, binding, createIfMissing) { slot, requireOwned ->
                    useRoom(binding, slot, requireOwned) { scope ->
                        action(scope).also { undelivered = it as? AutoCloseable }
                    }
                }
            }
        } catch (failure: Throwable) {
            try { undelivered?.close() } catch (close: Exception) { if (close !== failure) failure.addSuppressed(close) }
            when (failure) {
                is SelectedAtelierDraftNamespace.Full ->
                    refuse(OperationErrorCode.RESOURCE_LIMIT, false, "selected_atelier_retention_limit")
                is SelectedAtelierCopyCapacity ->
                    refuse(OperationErrorCode.RESOURCE_LIMIT, false, "draft_staging_full")
                is SelectedAtelierDraftNamespace.Busy ->
                    refuse(OperationErrorCode.STORAGE_FAILED, true, "selected_atelier_busy")
                is IOException, is DirectoryIteratorException, is SQLiteException ->
                    refuse(OperationErrorCode.STORAGE_FAILED, true, "selected_atelier_storage_unavailable")
                else -> throw failure
            }
        }
    }

    /** Local publication and projection precede external writing. A null renderer inspects the exact local receipt without publishing. Return only a detached outcome and close the loan before pointer adoption. */
    internal suspend fun <T : Any> withFrozenDraft(
        issuing: Folder, view: AtelierDraftView, reviewed: List<EditablePage>,
        renderer: ((ScopedCommittedOriginals) -> RenderCoordinator)?,
        consume: suspend (FrozenSelectedAtelierDraft) -> T,
    ): T? {
        if (reviewed.size !in 1..RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT || !view.editing) reviewChanged()
        val exact = reviewed.toList()
        return withContext(Dispatchers.IO) {
            if (exact.any { RecipeCodec.hash(it.recipe) != it.recipeHash }) reviewChanged()
            withSlot(app.filesDir.canonicalFile, issuing, createIfMissing = false) { slot, requireOwned ->
                if (renderer != null) {
                    // The freeze can grow the bounded Room database. Reserve both catalog names at the ceiling plus the future seal before committing.
                    requirePublicationArchiveSpace(slot, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
                }
                val frozen = useRoom(issuing, slot, requireOwned) { scope ->
                    scope.freeze(view, exact, renderer, requireOwned)
                } ?: return@withSlot null
                // Room is closed; only the exact metadata and a read-only original loan cross into the writer.
                frozen.use {
                    if (renderer != null) requirePublicationArchiveSpace(slot)
                    it.verifyOriginals()
                    coroutineScope { consume(it) }.also { frozen.requireClosedStreams() }
                }
            }
        }
    }

    private fun requirePublicationArchiveSpace(slot: SelectedAtelierDraftNamespace.Slot, maximumCatalogBytes: Long? = null) {
        try { slot.requireArchiveSpace(maximumCatalogBytes) }
        catch (_: SelectedAtelierDraftNamespace.Full) {
            refuse(OperationErrorCode.RESOURCE_LIMIT, false, "selected_atelier_retention_limit")
        }
    }

    private suspend fun <T> withSlot(
        files: File, binding: Folder, createIfMissing: Boolean,
        action: suspend (SelectedAtelierDraftNamespace.Slot, () -> Unit) -> T,
    ): T? = coroutineScope {
        val activation = binding.activation()
        val noLongerCurrent = AtomicBoolean(false)
        fun requireBinding() {
            ensureActive()
            if (noLongerCurrent.get()) changed()
            val observed = try {
                currentFolder(files, activation)
            } catch (failure: RepositoryFailure) {
                if (failure.error.code == OperationErrorCode.SOURCE_UNAVAILABLE) noLongerCurrent.set(true)
                throw failure
            }
            if (observed != binding) {
                noLongerCurrent.set(true)
                changed()
            }
        }
        requireBinding()
        namespace(files, archiveByteLimit).use(activation.number, binding.seal(2), createIfMissing, initializeClosed = { path ->
            requireBinding()
            useOpenRoom(path, create = true) { }
        }, legacySeal = binding.seal(1)) { slot ->
            fun requireOwned() {
                requireBinding()
                slot.requireCurrent()
                if (!Files.notExists(slot.originals, NOFOLLOW_LINKS) &&
                    (!Files.isDirectory(slot.originals, NOFOLLOW_LINKS) || slot.originals.toRealPath() != slot.originals)
                ) throw IOException("The Selected Atelier private originals root is unavailable")
            }
            requireOwned()
            action(slot, ::requireOwned).also { requireOwned() }
        } ?: run { requireBinding(); null }
    }

    private suspend fun <T> useRoom(
        binding: Folder, slot: SelectedAtelierDraftNamespace.Slot, requireOwned: () -> Unit,
        action: suspend CoroutineScope.(Scope) -> T,
    ): T = useOpenRoom(slot.database, create = false) { room ->
        val root = slot.originals.toFile()
        val sourceFiles = SourceFiles(root)
        val guardedProvider = object : SourceInput {
            override fun open(boundReference: String): InputStream {
                requireOwned()
                val input = provider.open(boundReference)
                try {
                    requireOwned()
                    return input
                } catch (failure: Throwable) {
                    try { input.close() } catch (close: Exception) { if (close !== failure) failure.addSuppressed(close) }
                    throw failure
                }
            }

            override suspend fun suggestedDisplayName(boundReference: String): String? {
                requireOwned()
                return provider.suggestedDisplayName(boundReference)
            }
        }
        val ports = PrivateImportStore.bindAtelier(room, sourceFiles, FileOperationOwners(root),
            guardedProvider, inspector, admission, recoverDefault = false)
        val files = app.filesDir.canonicalFile
        val attemptCountLane = Mutex()
        var retainedAttempts: Int? = null
        suspend fun otherAttempts(): Int {
            val active = currentCoroutineContext()
            return attemptCountLane.withLock {
                retainedAttempts ?: slot.otherRetainedAttempts { catalog, archive ->
                    active.ensureActive()
                    if (catalog in unacknowledgedRoomClosures) throw IOException("A Selected Atelier database close is still unconfirmed")
                    closedCatalogs.read(catalog.toFile()) { database ->
                        val total = database.rawQuery(SELECTED_ATELIER_CHARGED_COPIES_SQL, null).use {
                            if (!it.moveToFirst() || it.isNull(0)) throw IOException("The Selected Atelier copy count is unavailable")
                            it.getInt(0)
                        }
                        if (archive == null) total else archivedCharges(files, database, archive, total, requireOwned, active::ensureActive)
                    }
                }.also { retainedAttempts = it }
            }
        }
        val scope = Scope(files.toPath(), binding, room, sourceFiles, ports, slot.bindings, ::otherAttempts, requireOwned)
        try {
            requireOwned()
            scope.verifyBindings()
            coroutineScope { action(scope) }.also { scope.verifyBindings() }
        } finally {
            scope.retire()
        }
    }.also { requireOwned() }

    private fun archivedCharges(
        files: File, database: SQLiteDatabase, archive: SelectedAtelierDraftNamespace.ArchivedSlot,
        total: Int, requireOwned: () -> Unit, checkpoint: () -> Unit,
    ): Int = try {
        requireOwned()
        val authority = LocalLibrarySettingsBootstrap(files).openExisting() ?: throw IOException("Missing Selected authority")
        val id = readSelectedAtelierCommittedDraftId(database)
        // Keep ownership at the terminal proof boundaries; record I/O only checks cancellation.
        val attempts = androidRecipeAttempts(files.toPath(), checkpoint)
        val operation = attempts.find(id) ?: throw IOException("Missing Selected acquisition receipt")
        val intent = androidRecipeEditJournal(operation.toFile(), checkpoint).readArchivedIntent(authority::readArchivedRecipePredecessor)
        if (intent.binding.activation().number != archive.activation || intent.acquisition?.draftId != id) {
            throw IOException("The Selected acquisition receipt belongs to a different draft")
        }
        // The archived acknowledgment already binds the independently reopened publication. Accounting does not need the old grant to be readable today.
        val adopted = intent.adoptedSelection()
        val proof = attempts.requireTerminalAcquisition(intent, adopted, requireOwned)
        val slot = archive.match(intent.binding.seal(2), intent.binding.seal(1), settlementBytes(proof, adopted))
            ?: throw IOException("The Selected acquisition receipt does not match the archive")
        val unpublished = countSelectedAtelierTerminalCharges(database, slot, proof, total, requireOwned, checkpoint)
        // A legacy record can corroborate its full charge but cannot release it without the identity checkpoint.
        if (archive.hasCheckpoint) unpublished else total
    } catch (_: IllegalArgumentException) {
        throw IOException("The Selected acquisition archive is inconsistent")
    }

    /** Only a live reservation is a delivery capability. Reopening an existing draft reveals its pending batch for explicit abandonment, not a token to ingest its old URI. */
    class IssuedAcquisition internal constructor(
        internal val binding: Folder, internal val draftId: String, internal val draftGeneration: Long,
        val batch: ImportSessionId,
    ) {
        private val unused = AtomicBoolean(true)
        internal fun claim() = unused.compareAndSet(true, false)
    }

    class Scope internal constructor(
        private val files: Path, private val binding: Folder, private val room: PortableV8Database, private val sourceFiles: SourceFiles,
        private val ports: PrivateImportStore.AtelierPorts, private val bindings: SelectedAtelierDraftBindings,
        private val otherAttempts: suspend () -> Int, private val requireOwner: () -> Unit,
    ) {
        private val active = AtomicBoolean(true)
        private val ingress = Mutex()
        private val atelier get() = ports.acquisition

        suspend fun pending(): AtelierDraftView? = command { atelier.pending()?.let(::present) }

        /** Locally frozen is not externally saved. Rebuild the exact reviewed request without another local publication. */
        suspend fun frozenReview(): FrozenReview? = command {
            val found = room.openHelper.readableDatabase.query("""SELECT CASE WHEN typeof(draftId)='text' AND length(CAST(draftId AS BLOB))=36
                AND typeof(receiptPageIds)='text' AND length(CAST(receiptPageIds AS BLOB)) BETWEEN 1 AND ${AtelierPublicationReceipt.MAX_ENCODED_BYTES}
                THEN draftId END, CASE WHEN length(CAST(receiptPageIds AS BLOB)) BETWEEN 1 AND ${AtelierPublicationReceipt.MAX_ENCODED_BYTES}
                THEN receiptPageIds END
                FROM AtelierDraft WHERE state='COMMITTED' LIMIT 2""").use { rows ->
                if (!rows.moveToFirst()) return@command null
                if (rows.isNull(0) || rows.isNull(1)) reviewChanged()
                val pair = rows.getString(0) to rows.getString(1)
                if (rows.moveToNext()) reviewChanged()
                pair
            }
            val (id, encoded) = found
            val receipt = try { AtelierPublicationReceipt.decode(encoded) } catch (_: IllegalArgumentException) { reviewChanged() }
            try { requireOpaqueId(id) } catch (_: IllegalArgumentException) { reviewChanged() }
            val dao = room.atelierDrafts()
            if (dao.publicationReceiptIsBounded(id, AtelierPublicationReceipt.MAX_ENCODED_BYTES) != true) reviewChanged()
            val row = dao.draft(id) ?: reviewChanged()
            if (row.draftId != id || row.state != "COMMITTED" || row.step != 2 || row.activeBatchId != null ||
                row.generation <= 1 || row.generation - 1 != receipt.generation || row.targetDocumentId != null ||
                row.targetRevision != null || receipt.document.value != row.stagingDocumentId ||
                row.committedDocumentId != row.stagingDocumentId || receipt.saved != receipt.witnessed.map { it.page }
            ) reviewChanged()
            val bindings = currentBindings()
            if (id !in bindings) reviewChanged()
            val ordered = receipt.witnessed.map { witness ->
                ports.editable.load(receipt.document, witness.page).also {
                    if (it.recipeRevision != witness.revision || it.recipeHash != witness.recipeHash) reviewChanged()
                }
            }
            val selected = row.selectedPageId?.let(::PageId)?.takeIf { it in receipt.saved } ?: reviewChanged()
            val review = AtelierDraftView(id, receipt.generation, bindings[id]?.documentId, true, 2, selected, null,
                ordered.mapIndexed { index, page -> DocumentPage(page.pageId, page.sourceId, page.recipeRevision, index) })
            if (atelier.inspectSaved(review.copy(target = null), ordered)?.pageIds != receipt.saved) reviewChanged()
            // An existing or uncertain attempt is never an offer to run the provider writer again.
            val available = try {
                LocalLibraryDirectory(files.toFile()).requireUnspentCatalogRevision(id)
                androidRecipeAttempts(files) {}.find(id) == null
            } catch (_: IOException) { false }
            catch (_: DirectoryIteratorException) { false }
            FrozenReview(review, ordered, bindings[id], available)
        }

        /** The external target is an immutable binding supplied by the caller's Selected review, never a staging Room document. */
        suspend fun create(title: String, appendTarget: SelectedAtelierAppendTarget? = null): AtelierDraftView = command {
            val name = title.trim()
            try { requireStoredAlbumTitle(name) } catch (_: IllegalArgumentException) {
                refuse(OperationErrorCode.INVALID_INPUT, false, "invalid_document_title")
            }
            if (atelier.pending() != null) {
                refuse(OperationErrorCode.REVISION_CONFLICT, false, "unfinished_draft_exists")
            }
            // This private catalog keeps one successfully frozen draft. Limit abandoned metadata as well as retained copied bytes.
            room.openHelper.readableDatabase.query("SELECT count(*), coalesce(sum(state='COMMITTED'), 0) FROM AtelierDraft").use {
                check(it.moveToFirst())
                if (it.getLong(1) != 0L) reviewChanged()
                if (it.getLong(0) >= SelectedAtelierDraftBindings.MAX_DRAFTS) {
                    refuse(OperationErrorCode.RESOURCE_LIMIT, false, "selected_atelier_retention_limit")
                }
            }
            verifyBindings()
            val id = bindings.create(appendTarget) {
                requireCurrent()
                atelier.create(name, target = null, revision = null).id
            }
            val created = atelier.pending()?.takeIf { it.id == id } ?: reviewChanged()
            present(created)
        }

        /** Recover the revision together with the target ID in pending/refresh, without looking up either by title. */
        suspend fun appendTarget(view: AtelierDraftView): SelectedAtelierAppendTarget? = command {
            val live = atelier.refresh(view)
            if (live.generation != view.generation) reviewChanged()
            verifiedTarget(view, currentBindings())
        }

        /** The exact same append binding is needed both before a live freeze and to reopen a locally committed review. */
        suspend fun publicationTarget(view: AtelierDraftView): SelectedAtelierAppendTarget? =
            command { verifiedTarget(view, currentBindings()) }

        suspend fun reserve(view: AtelierDraftView, camera: Boolean = false): IssuedAcquisition = command {
            if (camera) requireCopyCapacity(1)
            IssuedAcquisition(binding, view.id, view.generation, atelier.begin(view, camera))
        }

        suspend fun refresh(view: AtelierDraftView): AtelierDraftView = command { present(atelier.refresh(view)) }
        suspend fun finish(view: AtelierDraftView): AtelierDraftView = command { present(atelier.finish(view)) }
        suspend fun navigate(view: AtelierDraftView, page: PageId, step: Int): AtelierDraftView =
            command { present(atelier.navigate(view, page, step)) }

        suspend fun addMore(view: AtelierDraftView): AtelierDraftView = command { present(atelier.addMore(view)) }
        suspend fun abandon(view: AtelierDraftView) = command { atelier.abandon(view) }
        suspend fun load(view: AtelierDraftView, page: PageId): EditablePage = command { atelier.load(view, page) }

        suspend fun checkpoint(
            view: AtelierDraftView, page: PageId, expectedRevision: Long, recipe: Recipe, renderer: RenderCoordinator,
        ) = command { atelier.checkpoint(view, page, expectedRevision, recipe, renderer) }

        suspend fun abandonBatch(view: AtelierDraftView, batch: ImportSessionId): AtelierDraftView = command {
            val current = requirePending(view.id, view.generation, batch)
            ports.sessions.cancelBatch(batch)
            present(atelier.refresh(current))
        }

        /** Use one already issued camera or picker delivery. The caller must also authenticate the exact app route/registration. */
        suspend fun deliver(
            issued: IssuedAcquisition,
            route: suspend CoroutineScope.(ImportSelections, BoundSourceIngest, ImportSessionLifecycle) -> Unit,
        ): AtelierDraftView = command {
            if (issued.binding != binding) expired()
            val current = requirePending(issued.draftId, issued.draftGeneration, issued.batch)
            if (!issued.claim()) expired()
            val available = AtomicBoolean(true)
            val prepared = AtomicReference<ImportBatch?>()
            fun requireDelivery(session: ImportSessionId) {
                requireCurrent()
                if (!available.get() || session != issued.batch) expired()
            }
            val selections = ImportSelections { session, references ->
                requireDelivery(session)
                if (references.isNotEmpty()) requireCopyCapacity(references.size)
                ports.sessions.prepareSelection(session, references).also { prepared.set(it) }
            }
            val sources = object : BoundSourceIngest {
                override suspend fun ingestBoundProvider(boundReference: String, session: ImportSessionId) =
                    command {
                        ingress.withLock {
                            requireDelivery(issued.batch)
                            if (session !in (prepared.get()?.childIds ?: emptyList())) expired()
                            requireCopyCapacity(1)
                            ports.sources.ingestBoundProvider(boundReference, session)
                        }
                    }
            }
            val lifecycle = object : ImportSessionLifecycle {
                override suspend fun cancelBatch(sessionId: ImportSessionId): ImportBatch {
                    requireDelivery(sessionId)
                    return ports.sessions.cancelBatch(sessionId)
                }
                override suspend fun cancelUnboundBatch(sessionId: ImportSessionId): Boolean {
                    requireDelivery(sessionId)
                    return ports.sessions.cancelUnboundBatch(sessionId)
                }
            }
            try { coroutineScope { route(selections, sources, lifecycle) } }
            finally { available.set(false) }
            val refreshed = atelier.refresh(current)
            if (refreshed.generation != issued.draftGeneration) expired()
            present(refreshed)
        }

        /** The image layer borrows a verified file only for a source still in this exact draft, and owns any provisional pixels separately. */
        fun originals(view: AtelierDraftView): ScopedCommittedOriginals = ScopedCommittedOriginals { id, expected, read ->
            command {
                suspend fun requireSource() {
                    val current = atelier.refresh(view)
                    if (current.generation != view.generation || current.pages.none { it.sourceId == id }) expired()
                }
                requireSource()
                val original = if (expected == null) ports.originals.load(id) else ports.originals.loadForProducer(id, expected)
                requireCurrent()
                requireSource()
                read(original.binding(), original.file)
                requireSource()
            }
        }

        internal suspend fun freeze(
            view: AtelierDraftView, reviewed: List<EditablePage>,
            renderer: ((ScopedCommittedOriginals) -> RenderCoordinator)?, requireOwned: () -> Unit,
        ): FrozenSelectedAtelierDraft? = command {
            val observed = currentBindings()
            val target = verifiedTarget(view, observed)
            val local = view.copy(target = null)
            val saved: AtelierSavedPages = if (renderer == null) {
                atelier.inspectSaved(local, reviewed) ?: return@command null
            } else atelier.save(local, reviewed, renderer(originals(local)))
            val snapshot = RoomLibrarySavedCatalog(room).capture()
            fun requireExactBinding() {
                requireOwned()
                if (bindings.verifiedFor(observed.keys) != observed) reviewChanged()
            }
            requireExactBinding()
            FrozenSelectedAtelierDraft.admit(binding, view, reviewed, saved, snapshot, sourceFiles, target, ::requireExactBinding)
        }

        private fun present(local: AtelierDraftView): AtelierDraftView {
            val observed = currentBindings()
            if (local.id !in observed) reviewChanged()
            return local.copy(target = observed[local.id]?.documentId)
        }

        private fun verifiedTarget(view: AtelierDraftView, observed: Map<String, SelectedAtelierAppendTarget?>): SelectedAtelierAppendTarget? {
            if (view.id !in observed) reviewChanged()
            val target = observed[view.id]
            if (view.target != target?.documentId) reviewChanged()
            return target
        }

        internal fun verifyBindings() { currentBindings() }

        private fun currentBindings(): Map<String, SelectedAtelierAppendTarget?> {
            val ids = LinkedHashSet<String>()
            val limit = SelectedAtelierDraftBindings.MAX_DRAFTS
            room.openHelper.readableDatabase.query("""SELECT CASE WHEN typeof(draftId)='text' AND
                length(CAST(draftId AS BLOB))=36 AND targetDocumentId IS NULL AND targetRevision IS NULL
                THEN draftId END FROM AtelierDraft LIMIT ${limit + 1}""").use { cursor ->
                while (cursor.moveToNext()) {
                    if (ids.size == limit || cursor.isNull(0)) throw IOException("The private Atelier draft inventory is unavailable")
                    val id = try { DocumentId(cursor.getString(0)).value }
                    catch (_: IllegalArgumentException) { throw IOException("The private Atelier draft inventory is unavailable") }
                    if (!ids.add(id)) throw IOException("Duplicate private Atelier draft owner")
                }
            }
            return bindings.verifiedFor(ids)
        }

        private suspend fun requirePending(id: String, generation: Long, batch: ImportSessionId): AtelierDraftView {
            val current = atelier.pending() ?: expired()
            if (current.id != id || current.generation != generation || current.pending != batch || current.editing) expired()
            return current
        }

        private suspend fun requireCopyCapacity(requested: Int) {
            val here = room.openHelper.readableDatabase.query(SELECTED_ATELIER_CHARGED_COPIES_SQL).use {
                if (!it.moveToFirst() || it.isNull(0)) throw IOException("The Selected Atelier copy count is unavailable")
                it.getInt(0)
            }
            checkSelectedAtelierCopies(otherAttempts() + here, requested)
        }

        private suspend fun <T> command(block: suspend () -> T): T = withContext(Dispatchers.IO) {
            ensureActive()
            requireCurrent()
            block().also {
                ensureActive()
                requireCurrent()
            }
        }

        private fun requireCurrent() {
            if (!active.get()) expired()
            requireOwner()
        }

        internal fun retire() { active.set(false) }
    }

    private inline fun <T> useOpenRoom(path: Path, create: Boolean, block: (PortableV8Database) -> T): T {
        if (path in unacknowledgedRoomClosures) throw IOException("A Selected Atelier database close is still unconfirmed")
        val room = openRoom(path, create)
        val close = AutoCloseable {
            try { room.close() } catch (failure: Throwable) {
                unacknowledgedRoomClosures.add(path)
                throw failure
            }
        }
        return close.use {
            requireDatabase(room, path)
            block(room)
        }
    }

    /** Internal catalog smoke seam; the public draft operation still owns slot admission, bindings and writer fencing. */
    internal fun openRoom(path: Path, create: Boolean): PortableV8Database {
        val file = path.toFile()
        if (!create && Files.size(path) !in 1..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES) {
            throw IOException("The Selected Atelier catalog exceeds its capacity")
        }
        val isolated = object : ContextWrapper(app) {
            override fun getDatabasePath(name: String): File {
                check(name == file.name)
                return file
            }
        }
        return Room.databaseBuilder(isolated, PortableV8Database::class.java, file.name)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .openHelperFactory(RetainingRoomOpenHelper(create)).build()
    }

    private fun requireDatabase(room: PortableV8Database, path: Path) {
        val sql = room.openHelper.writableDatabase
        if (sql.path != path.toString()) throw IOException("The Selected Atelier database escaped its private slot")
        closedCatalogs.requireV8Structure(sql)
        sql.query("PRAGMA journal_mode=DELETE").use {
            if (!it.moveToFirst() || it.getString(0) != "delete") throw IOException("The Selected Atelier database cannot close without a journal")
        }
        val pageSize = sql.pageSize
        if (pageSize !in 512..65_536 || java.lang.Long.bitCount(pageSize) != 1) throw IOException("Invalid private database page size")
        val cap = RoomLibraryCatalogReader.MAX_PORTABLE_BYTES / pageSize
        sql.query("PRAGMA max_page_count=$cap").use {
            if (!it.moveToFirst() || it.getLong(0) !in 1..cap) throw IOException("The Selected Atelier catalog exceeds its capacity")
        }
    }

    companion object {
        private val unacknowledgedRoomClosures: MutableSet<Path> = ConcurrentHashMap.newKeySet()

        private fun namespace(files: File, archiveByteLimit: Long = MAX_SELECTED_ATELIER_ARCHIVE_BYTES) =
            SelectedAtelierDraftNamespace(files.toPath(), key = ::androidPrivateLibraryNode, archiveByteLimit = archiveByteLimit) {
            PlatformDirectorySync.sync(it.toFile())
        }

        /** The exact closed terminal draft is archived under the same lease on both live adoption and Reconnect. */
        internal suspend fun settleAdopted(
            context: Context, issuing: Folder, adopted: Folder, proof: SelectedAtelierDraftTerminalProof, lease: SelectedLibraryWriteLease,
            readTerminalProof: () -> SelectedAtelierDraftTerminalProof, archivedOnly: Boolean,
        ): Unit = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val files = app.filesDir.canonicalFile
            val predecessor = issuing.expectedGeneration
            val successor = adopted.expectedGeneration
            val location = issuing.selection.location as? ActiveLibraryFence.Location.Folder ?: changed()
            if (issuing.activation().number != adopted.activation().number - 1 ||
                issuing.activation().libraryId != predecessor.libraryId || predecessor.libraryId != successor.libraryId ||
                successor.predecessorId != predecessor.id || successor.id == predecessor.id ||
                successor.id == predecessor.predecessorId || successor.catalogSchema != predecessor.catalogSchema ||
                issuing.grant != adopted.grant || location.grantId != issuing.grant.grantId ||
                location.admittedGenerationId != predecessor.id ||
                issuing.selection != LocalSelectedLibraryAuthority.boundSelection(issuing.selection, issuing.grant, predecessor)
            ) changed()
            fun requireAdoption() {
                ensureActive()
                lease.requireCurrent(files.toPath())
                if (currentFolder(files, adopted.activation()) != adopted) changed()
                if (readTerminalProof() != proof) throw IOException("The exact adopted acquisition receipt is unavailable")
                lease.requireCurrent(files.toPath())
                if (currentFolder(files, adopted.activation()) != adopted) changed()
            }
            requireAdoption()
            val terminal = settlementBytes(proof, adopted)
            val catalog = RoomLibraryCatalogReader(app, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            namespace(files).archive(issuing.activation().number, issuing.seal(2), terminal, ::requireAdoption, issuing.seal(1),
                archivedOnly = archivedOnly) { slot ->
                if (slot.database in unacknowledgedRoomClosures) throw IOException("A Selected Atelier database close is still unconfirmed")
                verifySelectedAtelierTerminalSlot(slot, catalog, proof) { ensureActive() }
            }
        }

        private fun settlementBytes(proof: SelectedAtelierDraftTerminalProof, adopted: Folder): ByteArray =
            "pristinepage-selected-atelier-settlement-v1\n${proof.draftId}\n${proof.draftGeneration}\n${proof.reviewSha256}\n"
                .toByteArray(Charsets.US_ASCII) + adopted.seal(2)

        private fun currentFolder(files: File, activation: LibraryActivation): Folder {
            val selected = try { LocalLibrarySettingsBootstrap(files).openExisting()?.read() }
            catch (_: IOException) { refuse(OperationErrorCode.STORAGE_FAILED, true, "library_selection_unavailable") }
            catch (_: DirectoryIteratorException) { refuse(OperationErrorCode.STORAGE_FAILED, true, "library_selection_unavailable") }
            val folder = selected as? Folder ?: changed()
            if (folder.activation() != activation) changed()
            if (folder.grant.returnedModes != 3) refuse(OperationErrorCode.PERMISSION_LOST, false, "library_reconnect_required")
            return folder
        }

        private fun Folder.activation() = selection.identity.let { LibraryActivation(it.libraryId, it.activation) }
        private fun Folder.seal(version: Int): ByteArray {
            val location = selection.location as ActiveLibraryFence.Location.Folder
            val digest = checkNotNull(location.verificationSha256)
            return "pristinepage-selected-atelier-private-v$version\n${selection.identity.activation}\n$digest\n"
                .toByteArray(Charsets.US_ASCII) + expectedGeneration.encode()
        }

        fun changed(): Nothing = refuse(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed")
        fun expired(): Nothing = refuse(OperationErrorCode.SESSION_EXPIRED, false, "photo_request_expired")
        fun reviewChanged(): Nothing = refuse(OperationErrorCode.REVISION_CONFLICT, false, "draft_preview_changed")
        fun refuse(code: OperationErrorCode, retryable: Boolean, key: String): Nothing =
            throw RepositoryFailure(OperationError(code, retryable, key, null))
    }
}
