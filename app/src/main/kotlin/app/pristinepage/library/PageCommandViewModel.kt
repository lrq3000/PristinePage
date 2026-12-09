package app.pristinepage.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pristinepage.ApplicationServices
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The three membership commands the album grid exposes. Each one is a repository command with its own durable Undo entry. */
internal enum class PageCommandKind { DUPLICATE, MOVE, REMOVE }

/** A confirmed page command still reversible at exactly this document revision. */
internal data class PageCommandNotice(
    val kind: PageCommandKind,
    val activation: LibraryActivation,
    val document: DocumentId,
    val revision: Long,
    val undoId: UndoId?,
)

internal data class PageCommandHost(
    val busy: Boolean = false,
    val pendingRemove: PageId? = null,
    val notice: PageCommandNotice? = null,
    val error: OperationErrorCode? = null,
    val unconfirmed: Boolean = false,
) {
    /** The notice is presented only by the activation, album and revision that produced it. */
    fun noticeFor(activation: LibraryActivation?, document: DocumentId?, revision: Long?): PageCommandNotice? =
        notice?.takeIf {
            activation != null && document != null && revision != null && it.activation == activation &&
                it.document == document && it.revision == revision
        }
}

/**
 * Foreground owner of the visible page commands. It never computes durable state itself: duplicate, order and
 * removal are repository transactions that return their own document revision and Undo token. This owner only
 * dispatches the exact page/revision the user saw, serializes commands, and distinguishes "no write" from
 * "write not acknowledged" so the grid never presents an uncertain commit as canceled.
 */
internal class PageCommandViewModel(
    private val duplicatePage: suspend (LibraryActivation, PageId, Long) -> DocumentMutationResult,
    private val reorderPages: suspend (LibraryActivation, DocumentId, Long, List<PageId>) -> DocumentMutationResult,
    private val removePage: suspend (LibraryActivation, PageId, Long) -> DocumentMutationResult,
    private val undoEdit: suspend (LibraryActivation, UndoId, Long) -> DocumentMutationResult,
    private val onChanged: (LibraryActivation, DocumentId) -> Unit,
    private val onUnconfirmed: (LibraryActivation) -> Unit = {},
    private val scope: CoroutineScope? = null,
) : ViewModel() {
    constructor(
        services: ApplicationServices,
        onChanged: (LibraryActivation, DocumentId) -> Unit,
        onUnconfirmed: (LibraryActivation) -> Unit = {},
    ) : this(services::duplicateDefaultPage, services::reorderDefaultPages, services::removeDefaultPage,
        services::undoDefaultPageCommand, onChanged, onUnconfirmed)

    private val commands get() = scope ?: viewModelScope
    private val mutable = MutableStateFlow(PageCommandHost())
    val state = mutable.asStateFlow()

    fun duplicate(activation: LibraryActivation, overview: DocumentOverview, pageId: PageId) {
        if (overview.pages.none { it.pageId == pageId }) return
        dispatch(activation, overview, PageCommandKind.DUPLICATE) { revision ->
            duplicatePage(activation, pageId, revision)
        }
    }

    /**
     * Adjacent swap only, expressed as the complete ordered membership because that is the repository
     * contract. An edge command is a no-op, not an invalid reorder request.
     */
    fun move(activation: LibraryActivation, overview: DocumentOverview, pageId: PageId, earlier: Boolean) {
        val order = overview.pages.map { it.pageId }
        val index = order.indexOf(pageId)
        if (index < 0) return
        val target = if (earlier) index - 1 else index + 1
        if (target !in order.indices) return
        val reordered = order.toMutableList().apply {
            this[index] = order[target]
            this[target] = order[index]
        }
        dispatch(activation, overview, PageCommandKind.MOVE) { revision ->
            reorderPages(activation, overview.document.documentId, revision, reordered)
        }
    }

    /** Removal is the only command that asks first; the confirmation is a separate, explicit action. */
    fun requestRemove(pageId: PageId) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(pendingRemove = pageId, error = null)
    }

    fun cancelRemove() {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(pendingRemove = null)
    }

    fun confirmRemove(activation: LibraryActivation, overview: DocumentOverview) {
        val pageId = mutable.value.pendingRemove ?: return
        if (overview.pages.none { it.pageId == pageId }) {
            mutable.value = mutable.value.copy(pendingRemove = null, error = OperationErrorCode.REVISION_CONFLICT)
            return
        }
        dispatch(activation, overview, PageCommandKind.REMOVE) { revision ->
            removePage(activation, pageId, revision)
        }
    }

    /**
     * Undo is accepted only at the exact revision the command produced; any later album change makes the
     * token stale and the grid asks for a refresh instead of overwriting newer history.
     */
    fun undo(activation: LibraryActivation, document: DocumentId, currentRevision: Long) {
        val notice = mutable.value.notice ?: return
        if (mutable.value.busy) return
        if (notice.activation != activation || notice.document != document || notice.revision != currentRevision || notice.undoId == null) {
            mutable.value = mutable.value.copy(error = OperationErrorCode.REVISION_CONFLICT)
            return
        }
        mutable.value = mutable.value.copy(busy = true, error = null, unconfirmed = false)
        commands.launch {
            try {
                when (val result = undoEdit(activation, notice.undoId, currentRevision)) {
                    is DocumentMutationResult.Applied -> {
                        mutable.value = mutable.value.copy(notice = null, pendingRemove = null)
                        onChanged(activation, document)
                    }
                    is DocumentMutationResult.Conflict -> mutable.value = mutable.value.copy(
                        notice = null, error = OperationErrorCode.REVISION_CONFLICT)
                    is DocumentMutationResult.Rejected -> mutable.value = mutable.value.copy(error = result.error.code)
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) { showFailure(activation, failure.error) }
            catch (_: Exception) { showFailure(activation, OperationError(OperationErrorCode.STORAGE_FAILED, true, "page_command_unexpected_failure", null)) }
            finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }

    fun dismissNotice() {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(notice = null, error = null, unconfirmed = false)
    }

    /** The notice is presented only by the album and revision that produced it. */
    fun noticeFor(activation: LibraryActivation?, document: DocumentId?, revision: Long?): PageCommandNotice? =
        mutable.value.noticeFor(activation, document, revision)

    private fun dispatch(
        activation: LibraryActivation,
        overview: DocumentOverview,
        kind: PageCommandKind,
        operation: suspend (Long) -> DocumentMutationResult,
    ) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, pendingRemove = null, error = null, unconfirmed = false, notice = null)
        commands.launch {
            try {
                currentCoroutineContext().ensureActive()
                when (val result = operation(overview.document.documentRevision)) {
                    is DocumentMutationResult.Applied -> {
                        mutable.value = mutable.value.copy(
                            notice = PageCommandNotice(kind, activation, overview.document.documentId, result.documentRevision, result.undoId),
                        )
                        onChanged(activation, overview.document.documentId)
                    }
                    is DocumentMutationResult.Conflict -> mutable.value = mutable.value.copy(
                        error = OperationErrorCode.REVISION_CONFLICT)
                    is DocumentMutationResult.Rejected -> mutable.value = mutable.value.copy(error = result.error.code)
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) { showFailure(activation, failure.error) }
            catch (_: Exception) { showFailure(activation, OperationError(OperationErrorCode.STORAGE_FAILED, true, "page_command_unexpected_failure", null)) }
            finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }

    /**
     * A repository failure after dispatch is not proof of no write. Only a storage-boundary failure can mean the
     * transaction may have committed; it is surfaced as unconfirmed and never given an Undo token.
     */
    private fun showFailure(activation: LibraryActivation, error: OperationError) {
        if (error.code == OperationErrorCode.STORAGE_FAILED) {
            mutable.value = mutable.value.copy(unconfirmed = true, notice = null)
            onUnconfirmed(activation)
        } else mutable.value = mutable.value.copy(error = error.code)
    }
}





