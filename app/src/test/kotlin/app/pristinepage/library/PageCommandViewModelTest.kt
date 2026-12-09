package app.pristinepage.library

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

/**
 * Owner-level controls for the visible page commands. The repository transaction is already covered by
 * RoomDocumentRepository tests; these cases pin the command's exact page, revision, order and delivery fence.
 */
class PageCommandViewModelTest {
    @Test fun duplicateSendsTheExactPageAndRevisionAndOffersUndo() = Fixture().use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        assertEquals(listOf(Triple(f.activation, f.pages[1].pageId, 7L)), f.duplicateCalls)
        assertEquals(listOf(f.activation to f.document), f.changes)
        val notice = checkNotNull(f.owner.noticeFor(f.activation, f.document, 8L))
        assertEquals(PageCommandKind.DUPLICATE, notice.kind)
        assertEquals(f.undoId, notice.undoId)
        assertFalse(f.owner.state.value.busy)
    }

    @Test fun moveEarlierSwapsThePageWithItsPredecessorInTheFullOrder() = Fixture().use { f ->
        f.owner.move(f.activation, f.overview(), f.pages[2].pageId, earlier = true)
        val expected = listOf(0, 2, 1, 3).map { f.pages[it].pageId }
        assertEquals(listOf(f.activation to (f.document to expected)), f.reorderCalls.map { it.first to (it.second to it.third) })
        assertEquals(listOf(7L), f.reorderRevisions)
        assertEquals(PageCommandKind.MOVE, f.owner.noticeFor(f.activation, f.document, 8L)?.kind)
    }

    @Test fun moveLaterAtTheLastPageAndEarlierAtTheFirstPageDoNotWrite() = Fixture().use { f ->
        f.owner.move(f.activation, f.overview(), f.pages[0].pageId, earlier = true)
        f.owner.move(f.activation, f.overview(), f.pages[3].pageId, earlier = false)
        assertTrue(f.reorderCalls.isEmpty())
        assertNull(f.owner.state.value.notice)
    }

    @Test fun removingAPageRequiresTheExactConfirmationBeforeAnyWrite() = Fixture().use { f ->
        f.owner.requestRemove(f.pages[2].pageId)
        assertEquals(f.pages[2].pageId, f.owner.state.value.pendingRemove)
        assertTrue(f.removeCalls.isEmpty())
        f.owner.confirmRemove(f.activation, f.overview())
        assertEquals(listOf(Triple(f.activation, f.pages[2].pageId, 7L)), f.removeCalls)
        assertNull(f.owner.state.value.pendingRemove)
        assertEquals(PageCommandKind.REMOVE, f.owner.noticeFor(f.activation, f.document, 8L)?.kind)
    }

    @Test fun cancellingTheRemoveConfirmationWritesNothing() = Fixture().use { f ->
        f.owner.requestRemove(f.pages[2].pageId)
        f.owner.cancelRemove()
        assertNull(f.owner.state.value.pendingRemove)
        assertTrue(f.removeCalls.isEmpty())
        assertNull(f.owner.state.value.notice)
    }

    @Test fun aConflictAsksForRefreshAndOffersNoUndo() = Fixture(conflict = true).use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        assertEquals(OperationErrorCode.REVISION_CONFLICT, f.owner.state.value.error)
        assertNull(f.owner.state.value.notice)
        assertTrue(f.changes.isEmpty())
    }

    @Test fun aRejectedCommandShowsItsCodeAndKeepsTheAlbumUsable() = Fixture(rejected = true).use { f ->
        f.owner.move(f.activation, f.overview(), f.pages[1].pageId, earlier = false)
        assertEquals(OperationErrorCode.RESOURCE_LIMIT, f.owner.state.value.error)
        assertNull(f.owner.state.value.notice)
        assertFalse(f.owner.state.value.busy)
    }

    @Test fun undoUsesTheConfirmedRevisionAndClearsTheNotice() = Fixture().use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        f.owner.undo(f.activation, f.document, 8L)
        assertEquals(listOf(Triple(f.activation, f.undoId, 8L)), f.undoCalls)
        assertNull(f.owner.state.value.notice)
        assertEquals(2, f.changes.size)
    }

    @Test fun undoAfterAnotherChangeIsRefusedWithoutAWrite() = Fixture().use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        f.owner.undo(f.activation, f.document, 9L)
        assertTrue(f.undoCalls.isEmpty())
        assertEquals(OperationErrorCode.REVISION_CONFLICT, f.owner.state.value.error)
    }

    @Test fun aSecondCommandWhileTheFirstIsPendingDoesNotReachTheRepository() = Fixture().use { f ->
        val gate = CompletableDeferred<Unit>()
        f.duplicateGate = gate
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        assertTrue(f.owner.state.value.busy)
        f.owner.duplicate(f.activation, f.overview(), f.pages[2].pageId)
        assertEquals(1, f.duplicateCalls.size)
        gate.complete(Unit)
        assertFalse(f.owner.state.value.busy)
    }

    @Test fun anUndeliveredCommitMarksTheAlbumUnconfirmedAndOffersNoUndo() = Fixture(unconfirmed = true).use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        assertTrue(f.owner.state.value.unconfirmed)
        assertNull(f.owner.state.value.notice)
        assertEquals(listOf(f.activation), f.unconfirmedMutations)
        assertTrue(f.changes.isEmpty())
    }

    @Test fun theNoticeBelongsToTheIssuingAlbumAndRevisionOnly() = Fixture().use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        val other = LibraryActivation(f.activation.libraryId, f.activation.number + 1)
        val otherDocument = DocumentId(UUID.randomUUID().toString())
        assertNotNull(f.owner.noticeFor(f.activation, f.document, 8L))
        assertNull(f.owner.noticeFor(other, f.document, 8L))
        assertNull(f.owner.noticeFor(f.activation, otherDocument, 8L))
        assertNull(f.owner.noticeFor(f.activation, f.document, 9L))
    }

    @Test fun dismissClearsTheNoticeWithoutAWrite() = Fixture().use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        f.owner.dismissNotice()
        assertNull(f.owner.state.value.notice)
        assertEquals(1, f.duplicateCalls.size)
    }

    @Test fun aConfirmedCommandClearsAPreviousUnconfirmedState() = Fixture().use { f ->
        f.failNextStorage = true
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        assertTrue(f.owner.state.value.unconfirmed)
        f.owner.duplicate(f.activation, f.overview(), f.pages[2].pageId)
        assertFalse(f.owner.state.value.unconfirmed)
        assertNull(f.owner.state.value.error)
        assertEquals(PageCommandKind.DUPLICATE, f.owner.noticeFor(f.activation, f.document, 8L)?.kind)
    }

    @Test fun undoFromAnotherActivationIsRefusedWithoutAWrite() = Fixture().use { f ->
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        val other = LibraryActivation(f.activation.libraryId, f.activation.number + 1)
        f.owner.undo(other, f.document, 8L)
        assertTrue(f.undoCalls.isEmpty())
        assertEquals(OperationErrorCode.REVISION_CONFLICT, f.owner.state.value.error)
    }

    @Test fun anUnexpectedFailureIsReportedAsUnconfirmed() = Fixture().use { f ->
        f.failNextUnexpected = true
        f.owner.duplicate(f.activation, f.overview(), f.pages[1].pageId)
        assertTrue(f.owner.state.value.unconfirmed)
        assertNull(f.owner.state.value.notice)
        assertEquals(listOf(f.activation), f.unconfirmedMutations)
    }

    private class Fixture(
        conflict: Boolean = false,
        rejected: Boolean = false,
        unconfirmed: Boolean = false,
    ) : AutoCloseable {
        private val job = Job()
        private val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val activation = LibraryActivation(UUID.randomUUID().toString(), 3)
        val document = DocumentId(UUID.randomUUID().toString())
        val undoId = UndoId(UUID.randomUUID().toString())
        val pages = List(4) { index -> DocumentPage(PageId(UUID.randomUUID().toString()), SourceId(UUID.randomUUID().toString()),
            recipeRevision = 2, ordinal = index) }
        private val conflict = conflict
        private val rejected = rejected
        private val undelivered = unconfirmed
        val duplicateCalls = mutableListOf<Triple<LibraryActivation, PageId, Long>>()
        val reorderCalls = mutableListOf<Triple<LibraryActivation, DocumentId, List<PageId>>>()
        val reorderRevisions = mutableListOf<Long>()
        val removeCalls = mutableListOf<Triple<LibraryActivation, PageId, Long>>()
        val undoCalls = mutableListOf<Triple<LibraryActivation, UndoId, Long>>()
        val changes = mutableListOf<Pair<LibraryActivation, DocumentId>>()
        val unconfirmedMutations = mutableListOf<LibraryActivation>()
        var duplicateGate: CompletableDeferred<Unit>? = null
        var failNextStorage = false
        var failNextUnexpected = false

        val owner = PageCommandViewModel(
            duplicatePage = { activation, page, revision ->
                duplicateCalls += Triple(activation, page, revision)
                duplicateGate?.await()
                result(revision)
            },
            reorderPages = { activation, document, revision, order ->
                reorderCalls += Triple(activation, document, order)
                reorderRevisions += revision
                result(revision)
            },
            removePage = { activation, page, revision ->
                removeCalls += Triple(activation, page, revision)
                result(revision)
            },
            undoEdit = { activation, undo, revision ->
                undoCalls += Triple(activation, undo, revision)
                DocumentMutationResult.Applied(revision + 1, emptyList(), null)
            },
            onChanged = { activation, document -> changes += activation to document },
            onUnconfirmed = { unconfirmedMutations += it },
            scope = scope,
        )

        private fun result(revision: Long): DocumentMutationResult = when {
            failNextStorage -> { failNextStorage = false; throw RepositoryFailure(
                OperationError(OperationErrorCode.STORAGE_FAILED, false, "page_mutation_delivery_unconfirmed", null)) }
            failNextUnexpected -> { failNextUnexpected = false; throw IllegalStateException("synthetic") }
            conflict -> DocumentMutationResult.Conflict(revision + 1)
            rejected -> DocumentMutationResult.Rejected(OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "document_page_limit", null))
            undelivered -> throw RepositoryFailure(
                OperationError(OperationErrorCode.STORAGE_FAILED, false, "page_mutation_delivery_unconfirmed", null))
            else -> DocumentMutationResult.Applied(revision + 1, emptyList(), undoId)
        }

        fun overview() = DocumentOverview(
            DocumentSummary(document, "Synthetic album", 7, pages.size, hasPendingImport = false),
            pages,
        )

        override fun close() { job.cancel() }
    }
}







