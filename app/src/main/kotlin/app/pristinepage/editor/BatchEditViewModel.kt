package app.pristinepage.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pristinepage.ApplicationServices
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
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
)

internal class BatchEditViewModel(
    private val services: ApplicationServices,
    private val onPagesSaved: (LibraryActivation, DocumentId, List<PageId>) -> Unit,
    private val onUnconfirmedMutation: (LibraryActivation) -> Unit,
) : ViewModel() {
    private val mutable = MutableStateFlow(BatchHost())
    val state = mutable.asStateFlow()
    val draft get() = mutable.value.draft
    private var opening: Job? = null

    fun open(issuedAt: LibraryActivation, album: DocumentOverview, firstSelected: PageId? = null) {
        if (mutable.value.album != null || mutable.value.saving) return
        if (firstSelected != null && album.pages.none { it.pageId == firstSelected }) return
        mutable.value = BatchHost(album = album, issuingActivation = issuedAt)
        opening = viewModelScope.launch {
            try {
                val pages = services.loadDefaultBatchPages(issuedAt, album)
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
        mutable.value = value.copy(error = null, rejection = rejection, refresh = value.refresh + 1)
    }

    fun done() {
        val session = draft ?: return
        if (mutable.value.saving || !session.canDone) return
        mutable.value = mutable.value.copy(saving = true, error = null, rejection = null, readback = null)
        viewModelScope.launch {
            try {
                when (val result = session.done()) {
                    is BatchEditOutcome.Saved -> {
                        val document = checkNotNull(mutable.value.album).document
                        val activation = checkNotNull(mutable.value.issuingActivation)
                        mutable.value = BatchHost(undo = result.undo, savedDocument = document.documentId, savedRevision = document.documentRevision + 1,
                            issuingActivation = activation)
                        sendCommittedOcrHint(document.documentId, result.pageIds) { album, pages -> onPagesSaved(activation, album, pages) }
                    }
                    BatchEditOutcome.Unchanged -> dismiss()
                    is BatchEditOutcome.Conflict -> Unit // The session has already fenced further Done calls.
                    is BatchEditOutcome.Refused -> mutable.value = mutable.value.copy(rejection = result.rejection)
                    is BatchEditOutcome.Failed -> showFailure(result.error)
                    BatchEditOutcome.NeedsRefresh -> onUnconfirmedMutation(checkNotNull(mutable.value.issuingActivation))
                    BatchEditOutcome.Busy -> Unit
                }
            } finally { mutable.value = mutable.value.copy(saving = false, saveBlock = draft?.saveBlock) }
        }
    }

    fun checkAlbum() {
        val value = mutable.value
        val activation = value.issuingActivation ?: return
        val album = value.album?.document?.documentId ?: return
        if (value.saving || (value.saveBlock == null && (draft != null || value.error == null && value.rejection == null))) return
        mutable.value = value.copy(saving = true, error = null, rejection = null, readback = null)
        viewModelScope.launch {
            try {
                val latest = services.loadDefaultAlbum(activation, album)
                val pages = services.loadDefaultBatchPages(activation, latest)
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

    private fun startDraft(activation: LibraryActivation, pages: List<EditablePage>, selection: Set<PageId> = emptySet()): BatchEditSession {
        val admission = ClassicalRecipeAdmission()
        return BatchEditSession(pages, { _, recipe -> admission.check(recipe, false) },
            { document, revision, changes -> services.applyDefaultBatch(activation, document, revision, changes) }, selection)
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

    fun undoSaved() {
        val value = mutable.value
        val token = value.undo ?: return
        val revision = value.savedRevision ?: return
        val document = value.savedDocument ?: return
        val issuing = value.issuingActivation ?: return
        if (value.saving) return
        mutable.value = value.copy(saving = true)
        viewModelScope.launch {
            try {
                val outcome = services.undoDefaultBatch(issuing, token, revision)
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
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                mutable.value = BatchHost(undoUnconfirmed = true, savedDocument = document, issuingActivation = issuing)
                onUnconfirmedMutation(issuing)
            }
            finally { mutable.value = mutable.value.copy(saving = false) }
        }
    }

    fun clearNotice() {
        if (!mutable.value.saving && mutable.value.album == null) mutable.value = BatchHost()
    }

    private fun dismiss() {
        opening?.cancel(); opening = null
        mutable.value = BatchHost()
    }
}
