package app.pristinepage.data.repository

import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.pipeline.*
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.db.*
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.LibraryUndoCodec.MembershipPointer
import app.pristinepage.data.repository.LibraryUndoCodec.MembershipState
import app.pristinepage.data.repository.LibraryUndoCodec.RecipePointer as UndoPointer
import app.pristinepage.data.repository.LibraryUndoCodec.RecipeState
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

/** File/decode/render work is deliberately absent. Canonical/capability preflight finishes before a short metadata transaction, which rechecks every mutable pointer and publishes all revisions together. RoomMetadataAccess supplies actual Android rollback; host tests exercise this same business code through its database port. */
/** Orientation-relevant state of the reviewed recipe, paired with the page identity before publication remapping. */
data class OrientationReviewRecord(
    val pageId: PageId,
    val recipeRevision: Long,
    val recipeSha256: String,
    val orientationSignature: String,
)

/** Writes the durable page-level orientation stop inside the caller's publication transaction and returns the inserted count. */
fun interface OrientationReviewWriter {
    fun mark(records: List<OrientationReviewRecord>, createdAt: Long): Int
}

class RoomDocumentRepository @JvmOverloads constructor(private val metadata: MetadataAccess, private val admission: RecipeAdmission, private val clock: () -> Long = System::currentTimeMillis, private val dispatcher: CoroutineDispatcher = Dispatchers.IO, private val recovery: RecoveryCoordinator? = null, private val snapshots: ExportSnapshots? = null, private val orientationReview: OrientationReviewWriter? = null) : DocumentRepository {
    private val q: CatalogQueries get() = metadata.queries
    private val scanNames get() = (metadata as? RoomMetadataAccess)?.libraryScanNames
    private class Conflict(val actual: Long) : RuntimeException()
    private data class MaskState(val pageId: String, val revision: Long, val links: List<RecipeMaskRow>, val identities: List<MaskRow>)
    private data class Prepared(val page: PageRow, val current: RecipeRevisionRow, val recipe: Recipe, val bytes: ByteArray, val hash: String, val masks: MaskState, val restored: RecipeRevisionRow?, val sourceBlob: String)
    private data class PreparationSnapshot(val page: PageRow, val current: RecipeRevisionRow, val source: SourceRow, val masks: MaskState, val restored: RecipeRevisionRow?)
    private data class DraftEdit(val id: String, val generation: Long)
    private data class BatchRevision(val document: DocumentId, val expected: Long)
    private data class DraftPublication(val row: AtelierDraftRow, val staged: DocumentRow, val target: DocumentRow?, val pages: List<PageRow>, val targetPageCount: Int)
    private data class PublicationProof(val prepared: Prepared, val original: SourceBlobRow)
    // Missing raw-query support is unavailable, never permission to fall back to unsafe generated SELECT-star projections. Keep existing constructors/bridges; real Room exposes both ports through the same DAO.
    private val bounds: EditablePageQueries get() = q as? EditablePageQueries ?: reject(OperationErrorCode.PROVIDER_UNAVAILABLE, "metadata_guards_unavailable")
    private fun albumDeletion() = (metadata as? RoomMetadataAccess)?.albumDeletion
        ?: reject(OperationErrorCode.PROVIDER_UNAVAILABLE, "album_delete_default_only")

    override suspend fun prepareDocumentDeletion(documentId: DocumentId, expectedDocumentRevision: Long): DocumentDeletionReview =
        withContext(dispatcher) {
            try {
                albumDeletion().prepare(documentId, expectedDocumentRevision, clock()) { coroutineContext.ensureActive() }
            } catch (canceled: CancellationException) { throw canceled }
            catch (refused: RepositoryFailure) { throw refused }
            catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "album_delete_metadata_invalid", documentId.value) }
            catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "album_delete_review_failed", documentId.value, true) }
        }

    override suspend fun cancelDocumentDeletion(confirmationId: ConfirmationId): Unit = withContext(dispatcher) {
        try {
            albumDeletion().cancel(confirmationId)
        } catch (canceled: CancellationException) { throw canceled }
        catch (refused: RepositoryFailure) { throw refused }
        catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "album_delete_review_cancel_failed", null, true) }
    }

    override suspend fun deleteDocument(documentId: DocumentId, expectedDocumentRevision: Long, confirmationId: ConfirmationId): DocumentMutationResult =
        withContext(dispatcher) {
            documentCommand {
                albumDeletion().delete(documentId, expectedDocumentRevision, confirmationId, clock) { coroutineContext.ensureActive() }
            }
        }

    override suspend fun readDocumentDeletion(documentId: DocumentId, confirmationId: ConfirmationId?): DocumentDeletionReceipt? =
        withContext(dispatcher) {
            try {
                coroutineContext.ensureActive()
                albumDeletion().read(documentId, confirmationId)
            } catch (canceled: CancellationException) { throw canceled }
            catch (refused: RepositoryFailure) { throw refused }
            catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "album_delete_receipt_invalid", documentId.value) }
            catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "album_delete_status_unavailable", documentId.value, true) }
        }

    override suspend fun createDocument(title: String): DocumentId = withContext(dispatcher) {
        try {
            val normalized = title.trim()
            if (normalized.isEmpty() || normalized.length > 160) reject(OperationErrorCode.INVALID_INPUT, "invalid_document_title")
            try { requireWellFormedUnicode(normalized) } catch (_: IllegalArgumentException) { reject(OperationErrorCode.INVALID_INPUT, "invalid_document_title") }
            val id = DocumentId(uuid()); val now = clock()
            metadata.transaction { coroutineContext.ensureActive(); q.insertDocument(DocumentRow(id.value, normalized, 1, "ACTIVE", now, now, null)) }
            id
        } catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) { throw failure }
        catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "metadata_write_failed", retryable = true) }
    }

    /** Application wiring supplies one scoped coordinator. Missing wiring must not masquerade as a clean recovery; the coordinator documents which domains it actually implements. */
    override suspend fun reconcile(): RecoveryReport = withContext(dispatcher) {
        try {
            coroutineContext.ensureActive()
            val coordinator = recovery ?: reject(OperationErrorCode.PROVIDER_UNAVAILABLE, "recovery_unavailable")
            coordinator.reconcile()
        } catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) { throw failure }
        catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "store_recovery_failed", retryable = true) }
    }

    override suspend fun freezeExport(documentId: DocumentId, expectedDocumentRevision: Long, settings: ExportSettings): ExportSnapshot = withContext(dispatcher) {
        try {
            coroutineContext.ensureActive()
            val coordinator = snapshots ?: reject(OperationErrorCode.PROVIDER_UNAVAILABLE, "export_freeze_unavailable")
            coordinator.freezeExport(documentId, expectedDocumentRevision, settings)
        } catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) { throw failure }
        catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "export_freeze_failed", retryable = true) }
    }

    override suspend fun saveRecipe(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult = withContext(dispatcher) {
        command<SaveRecipeResult>({ SaveRecipeResult.Conflict(it) }, { SaveRecipeResult.Rejected(it) }) {
            if (expectedRevision < 1) reject(OperationErrorCode.INVALID_INPUT, "invalid_recipe_revision", pageId.value)
            val prepared = prepare(pageId.value, recipe)
            metadata.transaction {
                val doc = activeDocument(prepared.page.documentId)
                val page = verifyLive(prepared, expectedRevision) { it.currentRecipeRevision }
                val now = clock(); val nextDoc = next(doc.documentRevision)
                coroutineContext.ensureActive()
                val after = append(page, prepared.bytes, prepared.hash, prepared.masks.links, now)
                addUndo(doc.documentId, "RECIPE_EDIT", listOf(pointer(page)), listOf(pointer(after)), prepared.masks.links, nextDoc, now)
                advanceRecipeDocument(doc, nextDoc, now)
                SaveRecipeResult.Saved(pageId, after.currentRecipeRevision, nextDoc, prepared.hash)
            }
        }
    }

    /** This internal path calls the trusted renderer itself; a hash, cached preview or success asserted by the UI is not render evidence. */
    internal suspend fun checkpointDraftRecipe(draftId: String, generation: Long, pageId: PageId, expectedRevision: Long,
        recipe: Recipe, renderer: RenderCoordinator): SaveRecipeResult = withContext(dispatcher) {
        command<SaveRecipeResult>({ SaveRecipeResult.Conflict(it) }, { SaveRecipeResult.Rejected(it) }) {
            try { requireOpaqueId(draftId); require(generation > 0 && expectedRevision > 0) }
            catch (_: IllegalArgumentException) { reject(OperationErrorCode.INVALID_INPUT, "invalid_draft_checkpoint", pageId.value) }
            val draft = DraftEdit(draftId, generation)
            val prepared = prepare(pageId.value, recipe, draft = draft)
            if (prepared.current.recipeRevision != expectedRevision) throw Conflict(prepared.current.recipeRevision)
            val output = try { GeometrySizing.output(recipe.geometry, RenderPurpose.PREVIEW, 1024) }
            catch (_: IllegalArgumentException) { reject(OperationErrorCode.INVALID_MAP, "draft_render_size_invalid", pageId.value) }
            val request = RenderRequest(prepared.page.sourceId, recipe.geometry.source.sourcePixelHash, pageId.value,
                expectedRevision, recipe, output, generation, null, FallbackPolicy.FAIL)
            verifyCheckpointRender(renderer, request)
            metadata.transaction {
                val doc = activeDocument(prepared.page.documentId, draft)
                val page = verifyLive(prepared, expectedRevision, rejectMasks = true) { it.currentRecipeRevision }
                coroutineContext.ensureActive()
                if (prepared.current.canonicalRecipe.contentEquals(prepared.bytes)) {
                    return@transaction SaveRecipeResult.Saved(pageId, page.currentRecipeRevision, doc.documentRevision, prepared.hash)
                }
                val now = clock()
                val nextDoc = next(doc.documentRevision)
                val after = append(page, prepared.bytes, prepared.hash, emptyList(), now)
                updateDocument(doc.copy(documentRevision = nextDoc, updatedAt = now))
                // If cancellation is already visible here, the pointer, history and pins must roll back together.
                coroutineContext.ensureActive()
                SaveRecipeResult.Saved(pageId, after.currentRecipeRevision, nextDoc, prepared.hash)
            }
        }
    }

    private suspend fun verifyCheckpointRender(renderer: RenderCoordinator, request: RenderRequest) {
        try {
            renderer.render(request).use { result ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (result.request != request) reject(OperationErrorCode.INTEGRITY_FAILED, "draft_render_identity_changed", request.pageId)
                if (result.status != RenderStatus.OK) {
                    val code = when (result.status) {
                        RenderStatus.INVALID_MAP -> OperationErrorCode.INVALID_MAP
                        RenderStatus.INVALID_INPUT -> OperationErrorCode.INVALID_INPUT
                        RenderStatus.UNAVAILABLE -> OperationErrorCode.PROVIDER_UNAVAILABLE
                        RenderStatus.RESOURCE_LIMIT -> OperationErrorCode.RESOURCE_LIMIT
                        RenderStatus.CANCELED -> OperationErrorCode.CANCELED
                        RenderStatus.STORAGE_FAILED -> OperationErrorCode.STORAGE_FAILED
                        else -> OperationErrorCode.PROCESSING_FAILED
                    }
                    reject(code, "draft_render_failed", request.pageId)
                }
                val size = request.output.size
                val image = result.image ?: reject(OperationErrorCode.INTEGRITY_FAILED, "draft_render_missing_pixels", request.pageId)
                if (image.width != size.width || image.height != size.height) reject(OperationErrorCode.INTEGRITY_FAILED, "draft_render_size_invalid", request.pageId)
                try { image.getUnsigned(0, 0, 0) } catch (_: IllegalStateException) {
                    reject(OperationErrorCode.INTEGRITY_FAILED, "draft_render_not_live", request.pageId)
                }
            }
        } catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) { throw failure }
        catch (_: OutOfMemoryError) { reject(OperationErrorCode.RESOURCE_LIMIT, "draft_render_allocation_failed", request.pageId) }
        catch (_: Exception) { reject(OperationErrorCode.PROCESSING_FAILED, "draft_render_failed", request.pageId) }
    }

    internal suspend fun publishAtelierDraft(drafts: AtelierDraftDao, draftId: String, generation: Long,
        witnessed: List<AtelierPageWitness>, renderer: RenderCoordinator,
        orientationReviews: List<OrientationReviewRecord> = emptyList()): AtelierPublicationReceipt =
        publishAtelierDraftAttempt(drafts, draftId, generation, witnessed, renderer, orientationReviews).receipt

    /** Caller-local outcome of this transaction; the durable receipt remains identical for a replay. */
    internal class AtelierPublicationAttempt(val receipt: AtelierPublicationReceipt, val committedHere: Boolean)

    /** Re-prove every requested page before publishing; never use a completed recipe hash alone as proof of available, current pixels. */
    internal suspend fun publishAtelierDraftAttempt(drafts: AtelierDraftDao, draftId: String, generation: Long,
        witnessed: List<AtelierPageWitness>, renderer: RenderCoordinator,
        orientationReviews: List<OrientationReviewRecord>): AtelierPublicationAttempt = withContext(dispatcher) {
        try {
            requireAtelierPublicationRequest(drafts, draftId, generation, witnessed)
            val inputs = witnessed.toList()
            val scope = DraftEdit(draftId, generation)
            val initial = metadata.transaction {
                val row = publicationRow(drafts, draftId)
                replayPublication(row, generation, inputs)?.let { return@transaction it }
                publicationSnapshot(row, scope, inputs)
            }
            if (initial is AtelierPublicationReceipt) return@withContext AtelierPublicationAttempt(initial, committedHere = false)
            val snapshot = initial as DraftPublication
            val editable = RoomEditablePages(metadata, bounds, dispatcher)
            val prepared = try {
                inputs.map { witness ->
                    val page = editable.loadForDraft(draftId, generation, witness.page)
                    val item = prepare(witness.page.value, page.recipe, draft = scope)
                    if (page.recipeRevision != witness.revision || item.current.recipeRevision != witness.revision ||
                        item.hash != witness.recipeHash || item.current.recipeSha256 != witness.recipeHash) {
                        reject(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", witness.page.value)
                    }
                    val original = metadata.transaction { publicationOriginal(drafts, item, scope, witness.revision) }
                    val output = try { GeometrySizing.output(item.recipe.geometry, RenderPurpose.PREVIEW, 1024) }
                    catch (_: IllegalArgumentException) { reject(OperationErrorCode.INVALID_MAP, "draft_render_size_invalid", witness.page.value) }
                    verifyCheckpointRender(renderer, RenderRequest(item.page.sourceId, item.recipe.geometry.source.sourcePixelHash,
                        witness.page.value, witness.revision, item.recipe, output, generation, null, FallbackPolicy.FAIL))
                    PublicationProof(item, original)
                }
            } catch (failure: RepositoryFailure) {
                // A concurrent identical save can close the editing scope between two reads. A committed exact receipt, not a missing draft, determines that outcome.
                if (failure.error.code in setOf(OperationErrorCode.SOURCE_UNAVAILABLE, OperationErrorCode.REVISION_CONFLICT)) {
                    coroutineContext.ensureActive()
                    metadata.transaction { replayPublication(publicationRow(drafts, draftId), generation, inputs) }
                        ?.let { return@withContext AtelierPublicationAttempt(it, committedHere = false) }
                }
                throw failure
            }
            metadata.transaction {
                coroutineContext.ensureActive()
                val row = publicationRow(drafts, draftId)
                replayPublication(row, generation, inputs)?.let { return@transaction AtelierPublicationAttempt(it, committedHere = false) }
                val live = publicationSnapshot(row, scope, inputs)
                if (live != snapshot) reject(OperationErrorCode.REVISION_CONFLICT, "draft_changed", draftId)
                val pages = prepared.mapIndexed { index, proof ->
                    val original = publicationOriginal(drafts, proof.prepared, scope, inputs[index].revision)
                    if (original != proof.original) {
                        reject(OperationErrorCode.INTEGRITY_FAILED, "draft_source_changed", inputs[index].page.value)
                    }
                    live.pages[index]
                }
                val now = clock()
                val document = DocumentId(live.target?.documentId ?: live.staged.documentId)
                val copiedNames = mutableListOf<Pair<PageId, String>>()
                val saved = if (live.target == null) {
                    updateDocument(live.staged.copy(createdAt = now, updatedAt = now))
                    pages.map { PageId(it.pageId) }
                } else {
                    // Do not rebind IDs authenticated by the staging ingest journal. Create independent page and recipe owners in the target.
                    val appended = prepared.mapIndexed { index, proof ->
                        coroutineContext.ensureActive()
                        val id = PageId(uuid())
                        val source = pages[index].sourceId
                        q.insertPage(PageRow(id.value, document.value, source, 1, "ACTIVE", live.targetPageCount + index, null, now))
                        scanNames?.copyName(pages[index].pageId, live.staged.documentId, id.value, document.value, proof.original.mime)
                            ?.let { copiedNames += id to it }
                        q.insertRecipe(RecipeRevisionRow(id.value, 1, source, 1, proof.prepared.bytes.copyOf(), proof.prepared.hash, null, now))
                        pinSource("PAGE", id.value, source, now)
                        pinSource("RECIPE_HISTORY", recipeOwner(id.value, 1), source, now)
                        id
                    }
                    updateDocument(live.target.copy(documentRevision = next(live.target.documentRevision), updatedAt = now))
                    appended
                }
                if (orientationReviews.isNotEmpty()) {
                    // The review record is keyed by the draft page, but an append creates new page IDs. Remap by the
                    // witnessed ordinal and use the actual saved revision/hash, so the marker follows the page and
                    // cannot be bypassed by a later append or OCR generation. An unknown, duplicated or unwritten
                    // request rolls the whole publication back rather than letting the UI claim a refusal that the
                    // durable state does not contain.
                    val remapped = orientationReviews.map { record ->
                        val index = inputs.indexOfFirst { it.page == record.pageId }
                        if (index < 0) reject(OperationErrorCode.INVALID_INPUT, "draft_orientation_review_unknown", record.pageId.value)
                        record.copy(
                            pageId = saved[index],
                            recipeRevision = if (live.target == null) inputs[index].revision else 1L,
                            recipeSha256 = prepared[index].prepared.hash,
                        )
                    }
                    if (remapped.map { it.pageId }.toSet().size != remapped.size) {
                        reject(OperationErrorCode.INVALID_INPUT, "draft_orientation_review_duplicate", draftId)
                    }
                    val writer = orientationReview
                        ?: reject(OperationErrorCode.PROVIDER_UNAVAILABLE, "draft_orientation_review_unavailable", draftId)
                    if (writer.mark(remapped, now) != remapped.size) {
                        reject(OperationErrorCode.STORAGE_FAILED, "draft_orientation_review_write_failed", draftId)
                    }
                }
                val receipt = AtelierPublicationReceipt(generation, document, inputs, saved)
                if (drafts.update(row.copy(state = "COMMITTED", generation = next(generation),
                        committedDocumentId = document.value, receiptPageIds = receipt.encode())) != 1) {
                    reject(OperationErrorCode.STORAGE_FAILED, "draft_receipt_write_failed", draftId)
                }
                for ((pageId, filename) in copiedNames) verifyCopiedScanName(pageId, document.value, filename)
                coroutineContext.ensureActive()
                AtelierPublicationAttempt(receipt, committedHere = true)
            }
        } catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) { throw failure }
        catch (_: Conflict) { reject(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", draftId) }
        catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "draft_publication_invalid", draftId) }
        catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "draft_publication_failed", draftId) }
    }

    /** Resolve an uncertain delivery without rendering or attempting another publication. */
    internal suspend fun inspectAtelierPublication(drafts: AtelierDraftDao, draftId: String, generation: Long,
        witnessed: List<AtelierPageWitness>): AtelierPublicationReceipt? = withContext(dispatcher) {
        try {
            requireAtelierPublicationRequest(drafts, draftId, generation, witnessed)
            val inputs = witnessed.toList()
            metadata.transaction {
                coroutineContext.ensureActive()
                replayPublication(publicationRow(drafts, draftId), generation, inputs)
            }
        } catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) { throw failure }
        catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "draft_publication_invalid", draftId) }
        catch (_: Exception) { reject(OperationErrorCode.STORAGE_FAILED, "draft_publication_failed", draftId) }
    }

    private fun requireAtelierPublicationRequest(drafts: AtelierDraftDao, draftId: String, generation: Long, witnessed: List<AtelierPageWitness>) {
        requireOpaqueId(draftId)
        if (!metadata.ownsAtelierPublication(drafts)) reject(OperationErrorCode.INVALID_INPUT, "draft_transaction_owner_mismatch", draftId)
        if (generation < 1 || witnessed.size !in 1..RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT) reject(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", draftId)
    }

    private fun publicationOriginal(drafts: AtelierDraftDao, prepared: Prepared, scope: DraftEdit, revision: Long): SourceBlobRow {
        activeDocument(prepared.page.documentId, scope)
        val page = verifyLive(prepared, revision, rejectMasks = true) { it.currentRecipeRevision }
        val source = boundedSource(page.sourceId)
        if (source.sourceBlobId != prepared.sourceBlob ||
            !drafts.publicationHasPins(page.sourceId, page.pageId, recipeOwner(page.pageId, page.currentRecipeRevision))) {
            reject(OperationErrorCode.INTEGRITY_FAILED, "draft_source_changed", page.pageId)
        }
        // The joined scalar source guard has already bounded this blob row. Mutable reference counts do not identify original bytes.
        val blob = q.sourceBlob(source.sourceBlobId) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "draft_source_changed", page.pageId)
        requireSha256(blob.byteSha256)
        TransactionId(blob.ingestTransactionId)
        return blob.copy(sourceCount = 0)
    }

    private fun publicationRow(drafts: AtelierDraftDao, id: String): AtelierDraftRow {
        when (drafts.publicationReceiptIsBounded(id, AtelierPublicationReceipt.MAX_ENCODED_BYTES)) {
            null -> reject(OperationErrorCode.SESSION_EXPIRED, "draft_unavailable", id)
            false -> reject(OperationErrorCode.INTEGRITY_FAILED, "draft_receipt_invalid", id)
            true -> Unit
        }
        return drafts.draft(id) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "draft_unavailable", id)
    }

    private fun replayPublication(row: AtelierDraftRow, generation: Long, inputs: List<AtelierPageWitness>): AtelierPublicationReceipt? {
        if (row.state != "COMMITTED") return null
        val receipt = AtelierPublicationReceipt.decode(requireNotNull(row.receiptPageIds))
        val destination = DocumentId(row.targetDocumentId ?: row.stagingDocumentId)
        require(row.committedDocumentId == destination.value && row.generation == next(receipt.generation))
        require(if (row.targetDocumentId == null) receipt.witnessed.map { it.page } == receipt.saved
            else receipt.witnessed.none { it.page in receipt.saved })
        if (receipt.replay(destination, generation, inputs) == null) reject(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", row.draftId)
        return receipt
    }

    private fun publicationSnapshot(row: AtelierDraftRow, draft: DraftEdit, inputs: List<AtelierPageWitness>): DraftPublication {
        if (row.step != 2 || row.draftId != draft.id || row.state != "EDITING" || row.generation != draft.generation ||
            row.activeBatchId != null || row.committedDocumentId != null || row.receiptPageIds != null) {
            reject(OperationErrorCode.REVISION_CONFLICT, "draft_review_incomplete", row.draftId)
        }
        val staged = activeDocument(row.stagingDocumentId, draft)
        if (q.hasPendingImport(staged.documentId)) reject(OperationErrorCode.REVISION_CONFLICT, "finish_import_before_editing", row.draftId)
        val count = bounds.activePageCount(staged.documentId)
        if (count != inputs.size.toLong() || !bounds.activePagesReadIsBounded(staged.documentId)) {
            reject(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", row.draftId)
        }
        val pages = q.activePages(staged.documentId)
        if (pages.map { it.pageId to it.currentRecipeRevision } != inputs.map { it.page.value to it.revision }) {
            reject(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", row.draftId)
        }
        val target = row.targetDocumentId?.let {
            activeDocument(DocumentId(it).value).also { saved ->
                if (saved.deletedAt != null) reject(OperationErrorCode.SOURCE_UNAVAILABLE, "document_unavailable", saved.documentId)
            }
        }
        if (target?.documentRevision != row.targetRevision ||
            (target != null && q.hasPendingImport(target.documentId))) {
            reject(OperationErrorCode.REVISION_CONFLICT, "draft_target_changed", row.draftId)
        }
        val targetCount = if (target == null) 0 else {
            if (!bounds.activePagesReadIsBounded(target.documentId)) reject(OperationErrorCode.INTEGRITY_FAILED, "invalid_page_order", target.documentId)
            val savedCount = bounds.activePageCount(target.documentId)
            if (savedCount !in 0L..(100L - count)) reject(OperationErrorCode.RESOURCE_LIMIT, "document_page_limit", target.documentId)
            savedCount.toInt()
        }
        return DraftPublication(row, staged, target, pages, targetCount)
    }

    override suspend fun renameDocument(documentId: DocumentId, expectedDocumentRevision: Long, title: String): DocumentMutationResult = withContext(dispatcher) {
        documentCommand {
            val normalized = title.trim()
            if (expectedDocumentRevision < 1 || normalized.isEmpty() || normalized.length > 160) reject(OperationErrorCode.INVALID_INPUT, "invalid_document_title", documentId.value)
            try { requireWellFormedUnicode(normalized) } catch (_: IllegalArgumentException) { reject(OperationErrorCode.INVALID_INPUT, "invalid_document_title", documentId.value) }
            metadata.transaction {
                val doc = activeDocument(documentId.value)
                if (doc.documentRevision != expectedDocumentRevision) throw Conflict(doc.documentRevision)
                if (doc.title == normalized) reject(OperationErrorCode.INVALID_INPUT, "document_title_unchanged", documentId.value)
                val revision = next(doc.documentRevision); val now = clock()
                coroutineContext.ensureActive()
                if (q.renameDocumentTitle(doc.documentId, doc.documentRevision, normalized, revision, now) != 1) {
                    reject(OperationErrorCode.INTEGRITY_FAILED, "document_unavailable", doc.documentId)
                }
                DocumentMutationResult.Applied(revision, emptyList(), null)
            }
        }
    }

    override suspend fun rotatePage(pageId: PageId, expectedRecipeRevision: Long, clockwiseQuarterTurns: Int): DocumentMutationResult = withContext(dispatcher) {
        documentCommand {
            val turns = Math.floorMod(clockwiseQuarterTurns.toLong(), 4L).toInt()
            if (expectedRecipeRevision < 1 || turns == 0) reject(OperationErrorCode.INVALID_INPUT, "invalid_rotation_command", pageId.value)
            val page = q.page(pageId.value) ?: reject(OperationErrorCode.SOURCE_UNAVAILABLE, "page_unavailable", pageId.value)
            val recipe = supportedRecipe(page)
            val prepared = prepare(pageId.value, recipe.copy(geometry = recipe.geometry.withOutputQuarterTurns((recipe.geometry.outputQuarterTurns + turns) % 4)))
            metadata.transaction {
                val doc = activeDocument(page.documentId)
                val live = verifyLive(prepared, expectedRecipeRevision) { it.currentRecipeRevision }
                val now = clock(); val revision = next(doc.documentRevision)
                // Synchronous capability admission can outlive cancellation. Refuse a known-canceled command before its first write; cancellation racing an already committed transaction still needs state reconciliation.
                coroutineContext.ensureActive()
                val after = append(live, prepared.bytes, prepared.hash, prepared.masks.links, now)
                val undo = addUndo(doc.documentId, "RECIPE_EDIT", listOf(pointer(live)), listOf(pointer(after)), prepared.masks.links, revision, now)
                updateDocument(doc.copy(documentRevision = revision, updatedAt = now))
                DocumentMutationResult.Applied(revision, listOf(pageId), undo)
            }
        }
    }

    override suspend fun reorderPages(documentId: DocumentId, expectedDocumentRevision: Long, pageIds: List<PageId>): DocumentMutationResult = withContext(dispatcher) {
        documentCommand {
            val requested = pageIds.map { it.value }
            if (expectedDocumentRevision < 1 || requested.isEmpty() || requested.size > 100 || requested.toSet().size != requested.size) reject(OperationErrorCode.INVALID_INPUT, "invalid_page_order", documentId.value)
            metadata.transaction {
                val doc = activeDocument(documentId.value)
                if (doc.documentRevision != expectedDocumentRevision) throw Conflict(doc.documentRevision)
                val pages = membershipPages(doc.documentId)
                if (requested.toSet() != pages.map { it.pageId }.toSet() || requested == pages.map { it.pageId }) reject(OperationErrorCode.INVALID_INPUT, "invalid_page_order", doc.documentId)
                val byId = pages.associateBy { it.pageId }
                val reordered = requested.mapIndexed { ordinal, id -> checkNotNull(byId[id]).copy(ordinal = ordinal) }
                val now = clock(); val revision = next(doc.documentRevision)
                coroutineContext.ensureActive()
                writeMembership(pages, reordered)
                val undo = addMembershipUndo(doc.documentId, "PAGE_REORDER", pages, reordered, revision, now)
                updateDocument(doc.copy(documentRevision = revision, updatedAt = now))
                DocumentMutationResult.Applied(revision, requested.map(::PageId), undo)
            }
        }
    }

    override suspend fun removePage(pageId: PageId, expectedDocumentRevision: Long): DocumentMutationResult = withContext(dispatcher) {
        documentCommand {
            if (expectedDocumentRevision < 1) reject(OperationErrorCode.INVALID_INPUT, "invalid_document_revision", pageId.value)
            metadata.transaction {
                val page = q.page(pageId.value) ?: reject(OperationErrorCode.SOURCE_UNAVAILABLE, "page_unavailable", pageId.value)
                val doc = activeDocument(page.documentId)
                if (doc.documentRevision != expectedDocumentRevision) throw Conflict(doc.documentRevision)
                val pages = membershipPages(doc.documentId)
                if (page.state != "ACTIVE" || pages.none { it.pageId == page.pageId }) reject(OperationErrorCode.INVALID_INPUT, "page_not_active", pageId.value)
                val now = clock(); val revision = next(doc.documentRevision); val ordinal = checkNotNull(page.ordinal)
                val removed = pages.map { current ->
                    if (current.pageId == page.pageId) current.copy(state = "REMOVED", ordinal = null, removedAt = now)
                    else current.copy(ordinal = checkNotNull(current.ordinal).let { if (it > ordinal) it - 1 else it })
                }
                coroutineContext.ensureActive()
                writeMembership(pages, removed)
                val undo = addMembershipUndo(doc.documentId, "PAGE_REMOVE", pages, removed, revision, now)
                updateDocument(doc.copy(documentRevision = revision, updatedAt = now))
                DocumentMutationResult.Applied(revision, listOf(pageId), undo)
            }
        }
    }

    override suspend fun applyBatchRecipes(documentId: DocumentId, expectedDocumentRevision: Long, changes: List<BatchRecipeChange>): DocumentMutationResult = withContext(dispatcher) {
        documentCommand {
            if (expectedDocumentRevision < 1 || changes.isEmpty() || changes.size > 100 || changes.map { it.pageId }.toSet().size != changes.size || changes.any { it.expectedRecipeRevision < 1 }) reject(OperationErrorCode.INVALID_INPUT, "invalid_recipe_batch", documentId.value)
            val baseline = BatchRevision(documentId, expectedDocumentRevision)
            val prepared = changes.map { change -> prepare(change.pageId.value, change.recipe, batch = baseline) }
            metadata.transaction {
                val doc = requireBatchRevision(baseline)
                // Validate every page before the first write. No loop of separately committed saveRecipe calls can satisfy this aggregate command.
                val live = prepared.mapIndexed { index, item -> verifyLive(item, changes[index].expectedRecipeRevision) { doc.documentRevision } }
                val changed = prepared.indices.filter { !prepared[it].bytes.contentEquals(prepared[it].current.canonicalRecipe) }
                if (changed.isEmpty()) reject(OperationErrorCode.INVALID_INPUT, "recipe_batch_has_no_changes", documentId.value)
                val now = clock(); val nextDoc = next(doc.documentRevision)
                val before = changed.map { pointer(live[it]) }
                coroutineContext.ensureActive()
                val after = changed.map { index -> val item = prepared[index]; pointer(append(live[index], item.bytes, item.hash, item.masks.links, now)) }
                val undo = addUndo(doc.documentId, "BATCH_RECIPE_EDIT", before, after, changed.flatMap { prepared[it].masks.links }, nextDoc, now)
                advanceRecipeDocument(doc, nextDoc, now)
                DocumentMutationResult.Applied(nextDoc, after.map { PageId(it.pageId) }, undo)
            }
        }
    }

    override suspend fun duplicatePage(pageId: PageId, expectedDocumentRevision: Long): DocumentMutationResult = withContext(dispatcher) {
        documentCommand {
            val original = q.page(pageId.value) ?: reject(OperationErrorCode.SOURCE_UNAVAILABLE, "page_unavailable", pageId.value)
            val stored = supportedRecipe(original)
            val prepared = prepare(pageId.value, stored)
            metadata.transaction {
                val doc = activeDocument(original.documentId)
                if (doc.documentRevision != expectedDocumentRevision) throw Conflict(doc.documentRevision)
                val source = verifyLive(prepared, original.currentRecipeRevision) { doc.documentRevision }
                val pages = membershipPages(doc.documentId)
                if (pages.size >= 100) reject(OperationErrorCode.RESOURCE_LIMIT, "document_page_limit", doc.documentId)
                // The reversal validates every captured member, not only the new copy. Refuse an already unavailable survivor chain before publishing an Undo that cannot execute; no file IO belongs under this lock.
                for (sourceId in pages.map { it.sourceId }.distinct()) requireReadySourceChain(sourceId)
                val index = pages.indexOfFirst { it.pageId == pageId.value }
                if (index < 0) reject(OperationErrorCode.SOURCE_UNAVAILABLE, "page_unavailable", pageId.value)
                val now = clock(); val id = PageId(uuid()); val nextDoc = next(doc.documentRevision)
                // Real SQLite uniqueness is checked at each UPDATE, not just at transaction end. Move all existing rows to a disjoint range before assigning final contiguous ordinals.
                coroutineContext.ensureActive()
                for (page in pages) updatePage(page.copy(ordinal = checkNotNull(page.ordinal) + pages.size + 1))
                val added = PageRow(id.value, doc.documentId, source.sourceId, 1, "ACTIVE", index + 1, null, now)
                q.insertPage(added)
                val filename = scanNames?.let {
                    val binding = boundedSource(added.sourceId)
                    val blob = q.sourceBlob(binding.sourceBlobId) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "source_unavailable", added.pageId)
                    it.copyName(original.pageId, doc.documentId, added.pageId, doc.documentId, blob.mime)
                }
                q.insertRecipe(RecipeRevisionRow(id.value, 1, source.sourceId, 1, prepared.bytes.copyOf(), prepared.hash, null, now))
                for ((position, page) in pages.withIndex()) updatePage(page.copy(ordinal = if (position <= index) position else position + 1))
                pinSource("PAGE", id.value, source.sourceId, now)
                pinSource("RECIPE_HISTORY", recipeOwner(id.value, 1), source.sourceId, now)
                copyMasks(prepared.masks.links, id.value, 1)
                val finalOrder = (pages.take(index + 1) + added + pages.drop(index + 1)).mapIndexed { ordinal, page -> page.copy(ordinal = ordinal) }
                val undo = addMembershipUndo(doc.documentId, "PAGE_DUPLICATE", pages, finalOrder, nextDoc, now)
                updateDocument(doc.copy(documentRevision = nextDoc, updatedAt = now))
                if (filename != null) verifyCopiedScanName(id, doc.documentId, filename)
                coroutineContext.ensureActive()
                DocumentMutationResult.Applied(nextDoc, listOf(id), undo)
            }
        }
    }

    override suspend fun undoDocumentEdit(undoId: UndoId, expectedDocumentRevision: Long): DocumentMutationResult = withContext(dispatcher) {
        documentCommand {
            val entry = q.undo(undoId.value) ?: reject(OperationErrorCode.INVALID_INPUT, "undo_unavailable", undoId.value)
            if (entry.action in setOf("PAGE_REORDER", "PAGE_REMOVE", "PAGE_DUPLICATE")) return@documentCommand undoMembership(entry, expectedDocumentRevision, coroutineContext)
            if (entry.action !in setOf("RECIPE_EDIT", "BATCH_RECIPE_EDIT") || entry.state != "AVAILABLE" || entry.expiresAt <= clock()) reject(OperationErrorCode.INVALID_INPUT, "undo_unavailable", undoId.value)
            val before = decodeUndo(entry.beforeState); val after = decodeUndo(entry.afterState)
            if (before.pages.map { it.pageId } != after.pages.map { it.pageId }) reject(OperationErrorCode.INTEGRITY_FAILED, "invalid_undo_metadata", undoId.value)
            val targets = before.pages.map { old ->
                val current = q.page(old.pageId) ?: reject(OperationErrorCode.SOURCE_UNAVAILABLE, "page_unavailable", old.pageId)
                val row = q.recipe(old.pageId, old.recipeRevision) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_history_missing", old.pageId)
                val recipe = decodeRecipe(row)
                val prepared = prepare(old.pageId, recipe, old.recipeRevision)
                if (old.sourceId != current.sourceId || row.sourceId != old.sourceId) reject(OperationErrorCode.INTEGRITY_FAILED, "undo_source_mismatch", old.pageId)
                prepared
            }
            metadata.transaction {
                val doc = activeDocument(entry.documentId)
                if (doc.documentRevision != expectedDocumentRevision) throw Conflict(doc.documentRevision)
                val liveEntry = q.undo(undoId.value) ?: reject(OperationErrorCode.INVALID_INPUT, "undo_unavailable", undoId.value)
                if (liveEntry.state != "AVAILABLE" || !liveEntry.beforeState.contentEquals(entry.beforeState) || !liveEntry.afterState.contentEquals(entry.afterState) || liveEntry.expiresAt <= clock()) throw Conflict(doc.documentRevision)
                // Legacy AVAILABLE flags may predate startup expiry. Fence the same recorded-edit window in the actual Undo transaction; repeated logical after-states must not revive an evicted token.
                if (!q.undoIsWithinWindow(doc.documentId, liveEntry.undoId)) reject(OperationErrorCode.INVALID_INPUT, "undo_unavailable", undoId.value)
                val live = targets.mapIndexed { index, target ->
                    val page = verifyLive(target, target.page.currentRecipeRevision) { doc.documentRevision }
                    // Undo creates history, so a prior Undo may have restored this logical after-state at a newer physical revision. Fence the prepared live pointer, then compare complete effective content rather than requiring the old revision number.
                    if (!matchesAfterState(page, after.pages[index])) throw Conflict(doc.documentRevision)
                    if (page.documentId != doc.documentId || page.sourceId != after.pages[index].sourceId) reject(OperationErrorCode.INTEGRITY_FAILED, "undo_source_mismatch", page.pageId)
                    page
                }
                val now = clock(); val nextDoc = next(doc.documentRevision)
                coroutineContext.ensureActive()
                for (index in targets.indices) { val target = targets[index]; append(live[index], target.bytes, target.hash, target.masks.links, now) }
                if (q.updateUndo(liveEntry.copy(state = "APPLIED")) != 1) reject(OperationErrorCode.INTEGRITY_FAILED, "undo_unavailable", undoId.value)
                advanceRecipeDocument(doc, nextDoc, now)
                DocumentMutationResult.Applied(nextDoc, live.map { PageId(it.pageId) }, null)
            }
        }
    }

    private fun verifyCopiedScanName(id: PageId, document: String, filename: String) {
        if (scanNames?.matches(id.value, document, filename) != true) {
            reject(OperationErrorCode.INTEGRITY_FAILED, "copied_scan_name_mismatch", id.value)
        }
    }

    /** All callers hold the same Room transaction. Unresolved insertion reservations cannot be silently relocated by membership commands or their Undo. */
    private fun membershipPages(documentId: String): List<PageRow> {
        if (q.hasPendingImport(documentId)) reject(OperationErrorCode.REVISION_CONFLICT, "finish_import_before_membership_edit", documentId, true)
        val pages = q.activePages(documentId)
        if (pages.size > 100 || pages.map { it.ordinal } != pages.indices.toList() || pages.any { it.documentId != documentId || it.state != "ACTIVE" || it.removedAt != null }) reject(OperationErrorCode.INTEGRITY_FAILED, "invalid_page_order", documentId)
        return pages
    }

    private fun writeMembership(current: List<PageRow>, target: List<PageRow>) {
        // Current active ordinals are0..99. This disjoint temporary range avoids per-statement UNIQUE conflicts on real SQLite, including reverse orders and removal Undo into a previously occupied slot.
        for ((ordinal, page) in current.filter { it.state == "ACTIVE" }.withIndex()) updatePage(page.copy(ordinal = 100 + ordinal))
        for (page in target) updatePage(page)
    }

    private fun addMembershipUndo(documentId: String, action: String, before: List<PageRow>, after: List<PageRow>, revision: Long, now: Long): UndoId {
        val id = UndoId(uuid()); val expires = try { Math.addExact(now, 86_400_000L) } catch (_: ArithmeticException) { reject(OperationErrorCode.RESOURCE_LIMIT, "retention_clock_overflow") }
        q.insertUndo(UndoEntryRow(id.value, documentId, encodeMembership(documentId, before.map(::membershipPointer)), encodeMembership(documentId, after.map(::membershipPointer)), action, revision, expires, "AVAILABLE"))
        for (source in before.map { it.sourceId }.distinct()) pinSource("UNDO", id.value, source, now)
        // Page/history ownership is retained for removed pages. Its existing RecipeMask links keep masks pinned; no file, reference or history is purged by this reversible command.
        RoomUndoRetention.expireWithinTransaction(q, documentId, now)
        return id
    }

    private fun undoMembership(entry: UndoEntryRow, expectedDocumentRevision: Long, ownerContext: CoroutineContext): DocumentMutationResult {
        if (expectedDocumentRevision < 1 || entry.state != "AVAILABLE" || entry.expiresAt <= clock()) reject(OperationErrorCode.INVALID_INPUT, "undo_unavailable", entry.undoId)
        val before = decodeMembership(entry.beforeState); val after = decodeMembership(entry.afterState)
        val duplicate = try { LibraryUndoCodec.validateMembershipEdit(entry.action, entry.documentId, before, after) }
        catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "invalid_undo_metadata", entry.undoId) }
        return metadata.transaction {
            val doc = activeDocument(entry.documentId)
            if (doc.documentRevision != expectedDocumentRevision) throw Conflict(doc.documentRevision)
            val active = membershipPages(doc.documentId)
            val liveEntry = q.undo(entry.undoId) ?: reject(OperationErrorCode.INVALID_INPUT, "undo_unavailable", entry.undoId)
            if (liveEntry.state != "AVAILABLE" || liveEntry.action != entry.action || liveEntry.documentId != entry.documentId || liveEntry.expiresAt != entry.expiresAt || liveEntry.expiresAt <= clock() || !liveEntry.beforeState.contentEquals(entry.beforeState) || !liveEntry.afterState.contentEquals(entry.afterState)) throw Conflict(doc.documentRevision)
            if (!q.undoIsWithinWindow(doc.documentId, liveEntry.undoId)) reject(OperationErrorCode.INVALID_INPUT, "undo_unavailable", entry.undoId)
            if (active.map { it.pageId }.toSet() != after.pages.filter { it.state == "ACTIVE" }.map { it.pageId }.toSet()) throw Conflict(doc.documentRevision)
            val live = after.pages.map { expected ->
                val page = q.page(expected.pageId) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "page_unavailable", expected.pageId)
                if (page.documentId != doc.documentId || membershipPointer(page) != expected) throw Conflict(doc.documentRevision)
                // Retained page/history pins prohibit ordinary reclamation, but corruption/recovery may have quarantined a source. Undo must not make that affected page active merely because its old order still matches.
                requireReadySourceChain(page.sourceId)
                page
            }
            val byId = live.associateBy { it.pageId }
            // Restore only membership. Current recipe pointers may legitimately be newer than the edit's snapshot and must never be rolled back by a page move/remove Undo.
            val revision = next(doc.documentRevision); val now = clock()
            val restored = before.pages.map { prior -> checkNotNull(byId[prior.pageId]).copy(state = prior.state, ordinal = prior.ordinal, removedAt = prior.removedAt) } +
                (duplicate?.let { listOf(checkNotNull(byId[it.pageId]).copy(state = "REMOVED", ordinal = null, removedAt = now)) } ?: emptyList())
            // Undoing insertion retains the copy's immutable history/masks/source pins as a tombstone; absence from the old active set is never permission to delete it.
            ownerContext.ensureActive()
            writeMembership(live, restored)
            if (q.updateUndo(liveEntry.copy(state = "APPLIED")) != 1) reject(OperationErrorCode.INTEGRITY_FAILED, "undo_unavailable", entry.undoId)
            updateDocument(doc.copy(documentRevision = revision, updatedAt = now))
            DocumentMutationResult.Applied(revision, restored.sortedBy { it.ordinal }.map { PageId(it.pageId) }, null)
        }
    }

    private fun membershipPointer(page: PageRow) = MembershipPointer(page.pageId, page.sourceId, page.state, page.ordinal, page.removedAt)
    private fun encodeMembership(document: String, pages: List<MembershipPointer>): ByteArray = LibraryUndoCodec.encodeMembership(document, pages)

    private fun decodeMembership(bytes: ByteArray): MembershipState = try { LibraryUndoCodec.decodeMembership(bytes) }
    catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "invalid_undo_metadata") }

    private fun prepare(
        pageId: String,
        recipe: Recipe,
        restoreRevision: Long? = null,
        draft: DraftEdit? = null,
        batch: BatchRevision? = null,
    ): Prepared {
        // Raw scalar checks and their typed reads share a short snapshot. The recipe BLOB is bounded BEFORE Room's getBlob/getLong.toInt and detached before codec/capability work outside the lock.
        val snapshot = metadata.transaction {
            // Read the album revision in the same snapshot as page membership, including between per-page preflights.
            if (batch != null) requireBatchRevision(batch)
            val page = boundedPage(pageId)
            if (batch != null && page.documentId != batch.document.value) reject(OperationErrorCode.INVALID_INPUT, "foreign_batch_page", pageId)
            if (page.state != "ACTIVE") reject(OperationErrorCode.INVALID_INPUT, "page_not_active", pageId)
            if (batch == null) activeDocument(page.documentId, draft)
            val source = boundedSource(page.sourceId)
            val current = boundedRecipe(page, page.currentRecipeRevision)
            val restored = restoreRevision?.let { boundedRecipe(page, it) }
            val maskRevision = restoreRevision ?: page.currentRecipeRevision
            val masks = if (draft == null) checkedMasks(page.sourceId, pageId, maskRevision) else unmaskedDraft(pageId, maskRevision)
            PreparationSnapshot(page, current, source, masks, restored)
        }
        val page = snapshot.page; val current = snapshot.current
        checkBinding(page, snapshot.source, decodeRecipe(current), OperationErrorCode.INTEGRITY_FAILED)
        checkBinding(page, snapshot.source, recipe)
        // A historical target is a complete recipe-and-mask state. Admit that state from the outset; current masks must never be substituted and swapped back after capability checking.
        val restored = snapshot.restored?.also { row ->
            checkBinding(page, snapshot.source, decodeRecipe(row), OperationErrorCode.INTEGRITY_FAILED)
            if (!row.canonicalRecipe.contentEquals(RecipeCodec.encode(recipe))) reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_history_changed", pageId)
        }
        val masks = snapshot.masks
        val learned = recipe.geometry as? GeometryRecipe.RoughCropDewarp
        // Provider appearance is admitted by the injected RecipeAdmission, which
        // checks the exact installed profile and asset. The immutable recipe's
        // ProviderReference is the persisted asset/profile pin; no live runtime is
        // consulted by the metadata writer.
        if (learned != null && (!app.pristinepage.core.recipe.PaddleUvDoc.supports(learned) || masks.links.isNotEmpty())) {
            reject(OperationErrorCode.PROVIDER_UNAVAILABLE, "provider_asset_pinning_not_ready", pageId)
        }
        admission.check(recipe, masks.links.any { it.role == "PROTECTION" })?.let { throw RepositoryFailure(it) }
        return Prepared(page, current, recipe, RecipeCodec.encode(recipe), RecipeCodec.hash(recipe), masks, restored, snapshot.source.sourceBlobId)
    }

    private fun verifyLive(prepared: Prepared, expectedRevision: Long, rejectMasks: Boolean = false, conflictRevision: (PageRow) -> Long): PageRow {
        val page = boundedPage(prepared.page.pageId)
        if (page.currentRecipeRevision != expectedRevision) throw Conflict(conflictRevision(page))
        if (page.state != "ACTIVE" || page.documentId != prepared.page.documentId || page.sourceId != prepared.page.sourceId) reject(OperationErrorCode.INVALID_INPUT, "page_membership_changed", page.pageId)
        checkBinding(page, boundedSource(page.sourceId), prepared.recipe)
        val current = boundedRecipe(page, page.currentRecipeRevision)
        // Preparation authenticated the canonical current binding. Exact immutable-row equality now authenticates those same bytes without decoding/hashing under the writer lock; source refcounts may legitimately change.
        if (!sameRevision(current, prepared.current)) reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_history_changed", page.pageId)
        prepared.restored?.let { expected ->
            val restored = boundedRecipe(page, expected.recipeRevision)
            if (!sameRevision(restored, expected)) reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_history_changed", page.pageId)
        }
        // Reference counts may legitimately change between admission and commit; immutable mask identity and its association may not. Revalidate the entire captured metadata set before any command writes, without opening mask files under Room's writer lock.
        val masks = if (rejectMasks) unmaskedDraft(prepared.masks.pageId, prepared.masks.revision)
            else checkedMasks(page.sourceId, prepared.masks.pageId, prepared.masks.revision)
        if (masks != prepared.masks) reject(OperationErrorCode.INTEGRITY_FAILED, "mask_history_changed", page.pageId)
        return page
    }

    private fun unmaskedDraft(pageId: String, revision: Long): MaskState {
        // The draft renderer has no durable mask input. Check scalar existence before loading any typed mask row.
        if (bounds.recipeHasMasks(pageId, revision)) reject(OperationErrorCode.PROVIDER_UNAVAILABLE, "editable_masks_unavailable", pageId)
        return MaskState(pageId, revision, emptyList(), emptyList())
    }

    private fun append(page: PageRow, bytes: ByteArray, hash: String, masks: List<RecipeMaskRow>, now: Long): PageRow {
        val revision = next(q.maxRecipeRevision(page.pageId))
        q.insertRecipe(RecipeRevisionRow(page.pageId, revision, page.sourceId, 1, bytes.copyOf(), hash, page.currentRecipeRevision, now))
        val updated = page.copy(currentRecipeRevision = revision)
        updatePage(updated)
        pinSource("RECIPE_HISTORY", recipeOwner(page.pageId, revision), page.sourceId, now)
        copyMasks(masks, page.pageId, revision)
        return updated
    }

    private fun matchesAfterState(page: PageRow, expected: UndoPointer): Boolean {
        if (page.sourceId != expected.sourceId) return false
        val current = q.recipe(page.pageId, page.currentRecipeRevision) ?: return false
        val after = q.recipe(expected.pageId, expected.recipeRevision) ?: return false
        if (current.sourceId != after.sourceId || current.recipeSchemaVersion != after.recipeSchemaVersion || current.recipeSha256 != after.recipeSha256 || !current.canonicalRecipe.contentEquals(after.canonicalRecipe)) return false
        fun maskIdentity(revision: Long) = checkedMasks(page.sourceId, page.pageId, revision).links.map { it.maskId to it.role }.toSet()
        return maskIdentity(page.currentRecipeRevision) == maskIdentity(expected.recipeRevision)
    }

    private fun addUndo(documentId: String, action: String, before: List<UndoPointer>, after: List<UndoPointer>, masks: List<RecipeMaskRow>, revision: Long, now: Long): UndoId {
        val id = UndoId(uuid())
        val expires = try { Math.addExact(now, 86_400_000L) } catch (_: ArithmeticException) { reject(OperationErrorCode.RESOURCE_LIMIT, "retention_clock_overflow") }
        q.insertUndo(UndoEntryRow(id.value, documentId, encodeUndo(before), encodeUndo(after), action, revision, expires, "AVAILABLE"))
        for (source in before.map { it.sourceId }.distinct()) pinSource("UNDO", id.value, source, now)
        for (maskId in masks.map { it.maskId }.distinct()) {
            q.insertMaskReference(MaskReferenceRow("UNDO", id.value, maskId, now))
            if (q.setMaskRefCount(maskId, q.countMaskReferences(maskId)) != 1) reject(OperationErrorCode.INTEGRITY_FAILED, "mask_unavailable", maskId)
        }
        RoomUndoRetention.expireWithinTransaction(q, documentId, now)
        return id
    }

    private fun requireReadySourceChain(sourceId: String) {
        val source = q.source(sourceId)
        if (source?.state != "READY" || q.sourceBlob(source.sourceBlobId)?.state != "READY") reject(OperationErrorCode.INTEGRITY_FAILED, "source_not_ready", sourceId)
    }

    private fun pinSource(type: String, owner: String, sourceId: String, now: Long) {
        val source = q.source(sourceId) ?: reject(OperationErrorCode.SOURCE_UNAVAILABLE, "source_unavailable", sourceId)
        if (source.state != "READY") reject(OperationErrorCode.INTEGRITY_FAILED, "source_not_ready", sourceId)
        q.insertReference(SourceReferenceRow(type, owner, sourceId, now))
        if (q.setSourceRefCount(sourceId, q.countSourceReferences(sourceId)) != 1) reject(OperationErrorCode.INTEGRITY_FAILED, "source_unavailable", sourceId)
    }

    private fun copyMasks(masks: List<RecipeMaskRow>, pageId: String, revision: Long) {
        for (mask in masks) {
            q.insertRecipeMask(mask.copy(pageId = pageId, recipeRevision = revision))
            if (q.setMaskRefCount(mask.maskId, q.countMaskReferences(mask.maskId)) != 1) reject(OperationErrorCode.INTEGRITY_FAILED, "mask_unavailable", mask.maskId)
        }
    }

    private fun checkedMasks(sourceId: String, pageId: String, revision: Long): MaskState {
        val masks = q.recipeMasks(pageId, revision).sortedBy { it.maskId }
        val source = q.source(sourceId) ?: reject(OperationErrorCode.SOURCE_UNAVAILABLE, "source_unavailable", sourceId)
        val identities = masks.map { link ->
            val mask = q.mask(link.maskId) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "mask_unavailable", link.maskId)
            if (mask.sourceId != sourceId || mask.state != "READY" || mask.width != source.width || mask.height != source.height || mask.kind != link.role || mask.kind !in setOf("PROTECTION", "PAGE_COVERAGE")) reject(OperationErrorCode.INTEGRITY_FAILED, "mask_binding_mismatch", link.maskId)
            mask.copy(refCount = 0)
        }
        return MaskState(pageId, revision, masks, identities)
    }

    private fun checkBinding(page: PageRow, source: SourceRow, recipe: Recipe, mismatch: OperationErrorCode = OperationErrorCode.INVALID_INPUT) {
        if (source.state != "READY") reject(OperationErrorCode.INTEGRITY_FAILED, "source_not_ready", page.sourceId)
        val binding = recipe.geometry.source
        if (source.sourceId != page.sourceId || binding.sourcePixelHash != source.pixelSha256 || binding.sourceSize.width != source.width || binding.sourceSize.height != source.height || binding.orientationColorConversionVersion != source.conversionFingerprint) reject(mismatch, "recipe_source_mismatch", page.pageId)
    }

    private fun boundedPage(id: String): PageRow {
        when (bounds.pageReadIsBounded(id)) {
            null -> reject(OperationErrorCode.SOURCE_UNAVAILABLE, "page_unavailable", id)
            false -> reject(OperationErrorCode.INTEGRITY_FAILED, "page_metadata_invalid", id)
            true -> Unit
        }
        val page = q.page(id) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "page_metadata_invalid", id)
        try { require(page.pageId == id); PageId(page.pageId); DocumentId(page.documentId); SourceId(page.sourceId) }
        catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "page_metadata_invalid", id) }
        return page
    }

    private fun boundedSource(id: String): SourceRow {
        if (bounds.sourceReadIsBounded(id) != true) reject(OperationErrorCode.INTEGRITY_FAILED, "source_metadata_invalid", id)
        return q.source(id)?.takeIf { it.sourceId == id && it.state == "READY" } ?: reject(OperationErrorCode.INTEGRITY_FAILED, "source_metadata_invalid", id)
    }

    private fun boundedRecipe(page: PageRow, revision: Long): RecipeRevisionRow {
        if (bounds.recipeReadIsBounded(page.pageId, revision) != true) reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_metadata_invalid", page.pageId)
        val row = q.recipe(page.pageId, revision) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_history_missing", page.pageId)
        if (row.pageId != page.pageId || row.recipeRevision != revision || row.sourceId != page.sourceId) reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_source_mismatch", page.pageId)
        return row.copy(canonicalRecipe = row.canonicalRecipe.copyOf())
    }

    private fun sameRevision(a: RecipeRevisionRow, b: RecipeRevisionRow) = a.pageId == b.pageId && a.recipeRevision == b.recipeRevision && a.sourceId == b.sourceId && a.recipeSchemaVersion == b.recipeSchemaVersion && a.recipeSha256 == b.recipeSha256 && a.parentRevision == b.parentRevision && a.createdAt == b.createdAt && a.canonicalRecipe.contentEquals(b.canonicalRecipe)

    private fun supportedRecipe(page: PageRow): Recipe = decodeRecipe(q.recipe(page.pageId, page.currentRecipeRevision) ?: reject(OperationErrorCode.INTEGRITY_FAILED, "recipe_history_missing", page.pageId))
    private fun decodeRecipe(row: RecipeRevisionRow): Recipe {
        if (row.recipeSchemaVersion != 1) reject(OperationErrorCode.UNSUPPORTED_VERSION, "stored_recipe_unsupported", row.pageId)
        val recipe = try { RecipeCodec.decode(row.canonicalRecipe) } catch (_: IllegalArgumentException) { reject(OperationErrorCode.UNSUPPORTED_VERSION, "stored_recipe_unreadable", row.pageId) }
        if (!RecipeCodec.encode(recipe).contentEquals(row.canonicalRecipe) || RecipeCodec.hash(recipe) != row.recipeSha256) reject(OperationErrorCode.INTEGRITY_FAILED, "stored_recipe_integrity_failed", row.pageId)
        return recipe
    }

    private fun activeDocument(id: String, draft: DraftEdit? = null): DocumentRow {
        if (draft == null) {
            if (metadata.isHiddenAtelierDraft(id)) reject(OperationErrorCode.SOURCE_UNAVAILABLE, "document_unavailable", id)
        } else if (metadata.atelierEditingDocument(draft.id, draft.generation) != id) {
            reject(OperationErrorCode.REVISION_CONFLICT, "draft_changed", draft.id)
        }
        when (bounds.documentReadIsBounded(id)) {
            null -> reject(OperationErrorCode.SOURCE_UNAVAILABLE, "document_unavailable", id)
            false -> reject(OperationErrorCode.INTEGRITY_FAILED, "document_metadata_invalid", id)
            true -> Unit
        }
        val document = q.document(id) ?: reject(OperationErrorCode.SOURCE_UNAVAILABLE, "document_unavailable", id)
        if (document.documentId != id) reject(OperationErrorCode.INTEGRITY_FAILED, "document_metadata_invalid", id)
        if (document.lifecycle != "ACTIVE" || document.documentRevision < 1) reject(OperationErrorCode.SOURCE_UNAVAILABLE, "document_not_active", id)
        return document
    }
    private fun requireBatchRevision(baseline: BatchRevision): DocumentRow {
        val document = activeDocument(baseline.document.value)
        if (document.documentRevision != baseline.expected) throw Conflict(document.documentRevision)
        return document
    }

    private fun advanceRecipeDocument(document: DocumentRow, revision: Long, now: Long) {
        // A recipe change has no title operand. Android's UTF-16 TEXT binder can consume a legitimate leading U+FEFF.
        if (q.advanceDocumentRevision(document.documentId, document.documentRevision, revision, now) != 1) {
            reject(OperationErrorCode.INTEGRITY_FAILED, "document_unavailable", document.documentId)
        }
    }

    private fun updatePage(row: PageRow) { if (q.updatePage(row) != 1) reject(OperationErrorCode.INTEGRITY_FAILED, "page_unavailable", row.pageId) }
    private fun updateDocument(row: DocumentRow) { if (q.updateDocument(row) != 1) reject(OperationErrorCode.INTEGRITY_FAILED, "document_unavailable", row.documentId) }
    private fun pointer(page: PageRow) = UndoPointer(page.pageId, page.sourceId, page.currentRecipeRevision)
    private fun recipeOwner(page: String, revision: Long): String = "recipe-v1/$page/$revision"
    private fun encodeUndo(pages: List<UndoPointer>): ByteArray = LibraryUndoCodec.encodeRecipe(pages)
    private fun decodeUndo(bytes: ByteArray): RecipeState = try { LibraryUndoCodec.decodeRecipe(bytes) }
    catch (_: IllegalArgumentException) { reject(OperationErrorCode.INTEGRITY_FAILED, "invalid_undo_metadata") }
    private fun next(value: Long): Long {
        if (value < 1) reject(OperationErrorCode.INTEGRITY_FAILED, "invalid_stored_revision")
        return try { Math.addExact(value, 1L) } catch (_: ArithmeticException) { reject(OperationErrorCode.RESOURCE_LIMIT, "revision_limit") }
    }
    private fun uuid(): String = UUID.randomUUID().toString()
    private fun reject(code: OperationErrorCode, key: String, id: String? = null, retryable: Boolean = false): Nothing = throw RepositoryFailure(OperationError(code, retryable, key, id))
    private inline fun <T> command(conflict: (Long) -> T, rejected: (OperationError) -> T, block: () -> T): T = try { block() }
    catch (canceled: CancellationException) { throw canceled }
    catch (conflictResult: Conflict) { conflict(conflictResult.actual) }
    catch (failure: RepositoryFailure) { rejected(failure.error) }
    catch (_: Exception) { rejected(OperationError(OperationErrorCode.STORAGE_FAILED, true, "metadata_write_failed", null)) }
    private fun documentCommand(block: () -> DocumentMutationResult): DocumentMutationResult = command({ DocumentMutationResult.Conflict(it) }, { DocumentMutationResult.Rejected(it) }, block)
}
