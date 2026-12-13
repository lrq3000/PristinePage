package app.pristinepage.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pristinepage.ApplicationServices
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import android.graphics.Bitmap
import app.pristinepage.image.preview.RenderedPreviewBitmap
import app.pristinepage.image.render.ClassicalRecipeAdmission
import app.pristinepage.ocr.sendCommittedOcrHint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class BatchHost(
    val album: DocumentOverview? = null,
    val pages: List<EditablePage> = emptyList(),
    val draft: BatchEditSession? = null,
    val refresh: Int = 0,
    val saving: Boolean = false,
    val error: OperationErrorCode? = null,
    val rejection: BatchEditRejection? = null,
    val saveBlock: BatchSaveBlock? = null,
    val readback: BatchReadback? = null,
    val undoUnconfirmed: Boolean = false,
    val undo: UndoId? = null,
    val savedDocument: DocumentId? = null,
    val savedRevision: Long? = null,
    val issuingActivation: LibraryActivation? = null,
) {
    fun undoFor(activation: LibraryActivation?, document: DocumentSummary?): UndoId? =
        undo?.takeIf {
            document != null && issuingActivation == activation && savedDocument == document.documentId &&
                savedRevision == document.documentRevision
        }
}

internal class BatchPreviewDelivery(val preview: RenderedPreviewBitmap, val proof: BatchCorrectionProof) : AutoCloseable {
    /** Source-compatible preview views: the Android bitmap is the real one owned by [preview], not a second container. */
    val request: RenderRequest get() = preview.request
    val bitmap: Bitmap get() = preview.bitmap
    override fun close() = preview.close()
}

internal class BatchEditViewModel(
    private val loadAlbum: suspend (LibraryActivation, DocumentId) -> DocumentOverview,
    private val loadPages: suspend (LibraryActivation, DocumentOverview) -> List<EditablePage>,
    private val applyBatch: suspend (LibraryActivation, DocumentId, Long, List<BatchRecipeChange>) -> DocumentMutationResult,
    private val undoBatch: suspend (LibraryActivation, UndoId, Long) -> DocumentMutationResult,
    private val onPagesSaved: (LibraryActivation, DocumentId, List<PageId>) -> Unit,
    private val onUnconfirmedMutation: (LibraryActivation) -> Unit,
    private val scope: CoroutineScope? = null,
    private val draftAdmission: suspend (List<EditablePage>) -> ClassicalRecipeAdmission = { ClassicalRecipeAdmission() },
    private val batchPreferences: AutomaticRecipePreferences? = null,
) : ViewModel() {
    constructor(
        services: ApplicationServices,
        onPagesSaved: (LibraryActivation, DocumentId, List<PageId>) -> Unit,
        onUnconfirmedMutation: (LibraryActivation) -> Unit,
        batchPreferences: AutomaticRecipePreferences? = null,
    ) : this(services::loadDefaultAlbum, services::loadDefaultBatchPages, services::applyDefaultBatch,
        services::undoDefaultBatch, onPagesSaved, onUnconfirmedMutation, draftAdmission = services::batchRecipeAdmission,
        batchPreferences = batchPreferences)

    private val commands get() = scope ?: viewModelScope
    private val mutable = MutableStateFlow(BatchHost())
    val state = mutable.asStateFlow()
    val draft get() = mutable.value.draft
    private var opening: Job? = null

    fun open(issuedAt: LibraryActivation, album: DocumentOverview, firstSelected: PageId? = null) {
        val previous = mutable.value
        if (previous.album != null || previous.saving) return
        if (firstSelected != null && album.pages.none { it.pageId == firstSelected }) return
        // The album can still be presenting an older overview while the confirmed save's refresh is pending.
        val priorUndo = previous.undo?.takeIf {
            previous.issuingActivation == issuedAt && previous.savedDocument == album.document.documentId
        }
        mutable.value = BatchHost(album = album, issuingActivation = issuedAt, undo = priorUndo,
            savedDocument = previous.savedDocument.takeIf { priorUndo != null },
            savedRevision = previous.savedRevision.takeIf { priorUndo != null })
        opening = commands.launch {
            try {
                val pages = loadPages(issuedAt, album)
                currentCoroutineContext().ensureActive()
                mutable.value = mutable.value.copy(pages = pages, draft = startDraft(issuedAt, pages, setOfNotNull(firstSelected)))
            } catch (canceled: CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) { showFailure(failure.error) }
            catch (_: Exception) { mutable.value = mutable.value.copy(error = OperationErrorCode.STORAGE_FAILED) }
        }
    }

    fun edit(action: BatchEditSession.() -> BatchEditRejection?) {
        val value = mutable.value
        val session = draft ?: return
        if (value.saving || value.saveBlock == BatchSaveBlock.UNCONFIRMED) return
        val rejection = session.action()
        val look = session.takeLastLookChange()
        if (look != null) {
            val confirmation = batchPreferences?.beginCorrectionConfirmation()
            if (confirmation != null) session.attachConfirmation(confirmation)
        }
        mutable.value = value.copy(error = null, rejection = rejection, refresh = value.refresh + 1)
    }

    fun acceptPreview(issuedAt: LibraryActivation, session: BatchEditSession, page: EditablePage,
        request: RenderRequest, proof: BatchCorrectionProof,
    ): Boolean {
        val value = mutable.value
        if (value.issuingActivation != issuedAt || value.draft !== session) return false
        return session.acceptPreview(page, request, proof)
    }

    fun done() {
        val session = draft ?: return
        if (mutable.value.saving || !session.canDone) return
        val activation = checkNotNull(mutable.value.issuingActivation)
        mutable.value = mutable.value.copy(saving = true, error = null, rejection = null, readback = null)
        commands.launch {
            try {
                when (val result = session.done()) {
                    is BatchEditOutcome.Saved -> {
                        val latest = session.latestCorrection(result.pageIds.toSet())
                        if (latest != null) batchPreferences?.rememberCorrection(latest.confirmation, latest.look.card)
                        val document = checkNotNull(mutable.value.album).document
                        mutable.value = BatchHost(undo = result.undo, savedDocument = document.documentId, savedRevision = document.documentRevision + 1,
                            issuingActivation = activation)
                        sendCommittedOcrHint(document.documentId, result.pageIds) { album, pages -> onPagesSaved(activation, album, pages) }
                    }
                    BatchEditOutcome.Unchanged -> dismiss()
                    is BatchEditOutcome.Conflict -> Unit // The session has already fenced further Done calls.
                    is BatchEditOutcome.Refused -> mutable.value = mutable.value.copy(rejection = result.rejection)
                    is BatchEditOutcome.Failed -> showFailure(result.error)
                    BatchEditOutcome.NeedsRefresh -> doneUnconfirmed(activation)
                    BatchEditOutcome.Busy -> Unit
                }
            } catch (canceled: CancellationException) {
                if (session.saveBlock == BatchSaveBlock.UNCONFIRMED) doneUnconfirmed(activation)
                throw canceled
            } finally { mutable.value = mutable.value.copy(saving = false, saveBlock = draft?.saveBlock) }
        }
    }

    private fun doneUnconfirmed(activation: LibraryActivation) {
        mutable.value = mutable.value.copy(undo = null, savedDocument = null, savedRevision = null)
        onUnconfirmedMutation(activation)
    }

    fun checkAlbum() {
        val value = mutable.value
        val activation = value.issuingActivation ?: return
        val album = value.album?.document?.documentId ?: return
        if (value.saving || (value.saveBlock == null && (draft != null || value.error == null && value.rejection == null))) return
        mutable.value = value.copy(saving = true, error = null, rejection = null, readback = null)
        commands.launch {
            try {
                val latest = loadAlbum(activation, album)
                if (value.draft != null && latest.pages.map { it.pageId } != value.pages.map { it.pageId }) {
                    mutable.value = mutable.value.copy(readback = BatchReadback.ALBUM_CHANGED)
                    return@launch
                }
                val pages = loadPages(activation, latest)
                val session = draft
                if (session == null && pages.isNotEmpty()) {
                    mutable.value = mutable.value.copy(album = latest, pages = pages, draft = startDraft(activation, pages))
                } else {
                    val readback = session?.reconcile(pages) ?: BatchReadback.ALBUM_CHANGED
                    mutable.value = if (readback == BatchReadback.CAN_RETRY) {
                        mutable.value.copy(album = latest, pages = pages, readback = readback)
                    } else mutable.value.copy(readback = readback)
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) { showFailure(failure.error) }
            catch (_: Exception) { mutable.value = mutable.value.copy(error = OperationErrorCode.STORAGE_FAILED) }
            finally { mutable.value = mutable.value.copy(saving = false, saveBlock = draft?.saveBlock) }
        }
    }

    private suspend fun startDraft(activation: LibraryActivation, pages: List<EditablePage>, selection: Set<PageId> = emptySet()): BatchEditSession {
        val admission = draftAdmission(pages)
        return BatchEditSession(pages, { _, recipe -> admission.check(recipe, false) },
            { document, revision, changes -> applyBatch(activation, document, revision, changes) }, selection)
    }

    private fun showFailure(error: OperationError) {
        val value = mutable.value
        val page = value.album?.pages?.firstOrNull { it.pageId.value == error.affectedId }?.pageId
        mutable.value = if (page == null) value.copy(error = error.code)
            else value.copy(rejection = BatchEditRejection(mapOf(page to error)))
    }

    fun cancel() {
        if (mutable.value.saving) return
        if (draft?.cancel() != false) dismiss()
    }

    fun closeUnconfirmed() {
        if (!mutable.value.saving && mutable.value.saveBlock == BatchSaveBlock.UNCONFIRMED) dismiss()
    }

    fun undoSaved(expectedUndo: UndoId) {
        val value = mutable.value
        if (value.album != null || value.saving || value.undo != expectedUndo) return
        val revision = value.savedRevision ?: return
        val document = value.savedDocument ?: return
        val issuing = value.issuingActivation ?: return
        mutable.value = value.copy(saving = true)
        commands.launch {
            try {
                val outcome = try {
                    undoBatch(issuing, expectedUndo, revision).also { currentCoroutineContext().ensureActive() }
                } catch (canceled: CancellationException) {
                    undoUnconfirmed(issuing, document)
                    throw canceled
                } catch (_: Exception) {
                    undoUnconfirmed(issuing, document)
                    return@launch
                }
                val error = when (outcome) {
                    is DocumentMutationResult.Applied -> null
                    is DocumentMutationResult.Conflict -> OperationErrorCode.REVISION_CONFLICT
                    is DocumentMutationResult.Rejected -> outcome.error.code
                }
                mutable.value = BatchHost(error = error, savedDocument = document, issuingActivation = issuing,
                    savedRevision = (outcome as? DocumentMutationResult.Applied)?.documentRevision)
                if (outcome is DocumentMutationResult.Applied) sendCommittedOcrHint(document, outcome.affectedPageIds) { album, pages ->
                    onPagesSaved(issuing, album, pages)
                }
            } finally { mutable.value = mutable.value.copy(saving = false) }
        }
    }

    private fun undoUnconfirmed(issuing: LibraryActivation, document: DocumentId) {
        mutable.value = BatchHost(saving = true, undoUnconfirmed = true, savedDocument = document, issuingActivation = issuing)
        onUnconfirmedMutation(issuing)
    }

    fun clearNotice() {
        if (!mutable.value.saving && mutable.value.album == null) mutable.value = BatchHost()
    }

    private fun dismiss() {
        opening?.cancel(); opening = null
        val value = mutable.value
        // A no-write exit discards the draft, leaving only the previously confirmed receipt.
        mutable.value = if (value.undo == null) BatchHost() else BatchHost(
            undo = value.undo, savedDocument = value.savedDocument, savedRevision = value.savedRevision,
            issuingActivation = value.issuingActivation)
    }
}
