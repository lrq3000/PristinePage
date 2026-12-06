package app.pristinepage.editor

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.SavedOcrWork
import app.pristinepage.ocr.SavedOcrAppSignals
import app.pristinepage.ocr.SavedOcrScheduling
import app.pristinepage.image.render.ClassicalRecipeAdmission
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test

class BatchEditViewModelTest {
    @Test fun installedCurvedPagesAcceptBatchLookButRotationCannotChangeAnySelectedPage() = Fixture(uvDocAvailable = true).use { f ->
        f.pages = f.pages.map { page ->
            val learned = page.recipe.copy(geometry = PaddleUvDoc.fullPage(page.recipe.geometry.source))
            page.copy(recipe = learned, recipeHash = RecipeCodec.hash(learned))
        }
        val shapes = f.pages.map { it.recipe.geometry }
        f.owner.open(f.activation, f.album())
        f.owner.edit { selectAll(); rotateClockwise() }
        assertEquals(2, f.owner.state.value.rejection!!.issues.size)
        assertFalse(f.owner.draft!!.dirty)
        f.owner.edit { chooseLook(BatchLook.GRAY) }
        assertNull(f.owner.state.value.rejection)
        f.owner.done()
        assertEquals(shapes, f.pages.map { it.recipe.geometry })
        assertEquals(1, f.doneCalls)
    }

    @Test fun cancelingASecondBatchPreservesTheConfirmedUndo() = Fixture().use { f ->
        f.saveFirstBatch()
        f.owner.open(f.activation, f.album())
        f.owner.cancel()
        f.assertOnlyOriginalUndoRestoresEveryPage()
    }

    @Test fun netNoOpDoneInASecondBatchPreservesTheConfirmedUndo() = Fixture().use { f ->
        f.saveFirstBatch()
        f.openAndRotateOnce()
        repeat(3) { f.owner.edit { rotateClockwise() } }
        assertFalse(checkNotNull(f.owner.draft).dirty)
        f.owner.done()
        f.assertOnlyOriginalUndoRestoresEveryPage()
    }

    @Test fun rejectingAnOlderOverviewOnEntryDoesNotDiscardTheConfirmedUndo() = Fixture().use { f ->
        val beforeFirstSave = f.album()
        f.saveFirstBatch()
        f.owner.open(f.activation, beforeFirstSave)
        assertNull(f.owner.draft)
        assertEquals(OperationErrorCode.REVISION_CONFLICT, f.owner.state.value.error)
        f.owner.cancel()
        f.assertOnlyOriginalUndoRestoresEveryPage()
    }

    @Test fun removedPageRetainsBothDraftsAndRequiresExplicitAlbumReadback() = Fixture().use { f ->
        f.openAndRotateOnce()
        val drafts = checkNotNull(f.owner.draft).recipes
        f.pages = f.pages.take(1).map { it.copy(documentRevision = 2L) }

        f.owner.done()
        assertEquals(BatchSaveBlock.CONFLICT, f.owner.state.value.saveBlock)
        assertEquals(drafts, checkNotNull(f.owner.draft).recipes)
        assertFalse(checkNotNull(f.owner.draft).canDone)
        f.owner.done()
        f.owner.checkAlbum()
        assertEquals(BatchReadback.ALBUM_CHANGED, f.owner.state.value.readback)
        assertEquals(drafts, checkNotNull(f.owner.draft).recipes)
        assertEquals(1, f.doneCalls)
        assertNull(f.owner.state.value.undo)
        assertTrue(f.hints.isEmpty())
    }

    @Test fun canceledDoneWithCommittedPagesRequiresReadbackAndReopensStartupPass() = Fixture().use { f ->
        f.openAndRotateOnce()
        f.cancelDoneAfterWrite = true
        f.owner.done()
        assertEquals(2L, f.album().document.documentRevision)
        assertEquals(BatchSaveBlock.UNCONFIRMED, f.owner.state.value.saveBlock)
        assertNull(f.owner.state.value.undo)
        assertTrue(f.hints.isEmpty())
        f.owner.done()
        f.owner.checkAlbum()
        assertEquals(BatchReadback.MATCHES_DRAFT, f.owner.state.value.readback)
        assertEquals(1, f.doneCalls)
        f.assertNextStartupReadsTheAlbum()
    }

    @Test fun canceledDoneBeforeWriteAllowsOnlyAnExplicitNewDoneAfterReadback() = Fixture().use { f ->
        f.openAndRotateOnce()
        f.cancelDoneBeforeWrite = true
        f.owner.done()
        assertEquals(1L, f.album().document.documentRevision)
        assertTrue(f.hints.isEmpty())
        f.owner.done()
        f.owner.checkAlbum()
        assertEquals(BatchReadback.CAN_RETRY, f.owner.state.value.readback)
        assertEquals(1, f.doneCalls)
        f.assertNextStartupReadsTheAlbum()
    }

    @Test fun canceledSavedUndoWithdrawsTheTokenAndReopensStartupPass() = Fixture().use { f ->
        f.saveFirstBatch()
        f.cancelUndoAfterWrite = true
        f.owner.undoSaved(f.token)
        assertEquals(3L, f.album().document.documentRevision)
        assertTrue(f.owner.state.value.undoUnconfirmed)
        assertFalse(f.owner.state.value.saving)
        assertNull(f.owner.state.value.undo)
        f.owner.undoSaved(f.token)
        assertEquals(1, f.undoCalls)
        assertEquals(listOf(0, 0), f.pages.map { it.recipe.geometry.outputQuarterTurns })
        assertEquals(1, f.hints.size)
        f.assertNextStartupReadsTheAlbum()
    }

    private class Fixture(uvDocAvailable: Boolean = false) : AutoCloseable {
        private val job = Job()
        private val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val activation = LibraryActivation(UUID.randomUUID().toString(), 1)
        private val document = DocumentId(UUID.randomUUID().toString())
        private val source = SourceId(UUID.randomUUID().toString())
        private val original = Recipe(geometry = GeometryRecipe.None(SourceBinding("a".repeat(64), PixelSize(3, 2), "srgb-v1")))
        val token = UndoId(UUID.randomUUID().toString())
        var pages = List(2) { EditablePage(document, 1, PageId(UUID.randomUUID().toString()), source, 1, RecipeCodec.hash(original), original) }
        val hints = mutableListOf<List<PageId>>()
        var doneCalls = 0
        var undoCalls = 0
        var cancelDoneAfterWrite = false
        var cancelDoneBeforeWrite = false
        var cancelUndoAfterWrite = false
        private val scanned = mutableListOf<Long>()
        private val signals = SavedOcrAppSignals(scope, SavedOcrScheduling({
            object : SavedOcrScheduling.QualifiedSession {
                override val activation = this@Fixture.activation
                override val canCreateJobs = true
                override fun pendingPages() = flow<SavedOcrWork.Target> { scanned.add(album().document.documentRevision) }
                override suspend fun reconcilePage(document: DocumentId, page: PageId): SavedOcrWork.Target? = error("Unexpected scheduling call")
            }
        }) { error("Unexpected OCR wake") })
        val owner = BatchEditViewModel(
            loadAlbum = { _, _ -> album() },
            loadPages = { _, presented ->
                if (presented != album()) throw RepositoryFailure(
                    OperationError(OperationErrorCode.REVISION_CONFLICT, false, "batch_snapshot_changed", null))
                pages
            },
            applyBatch = { _, id, revision, changes ->
                assertEquals(document, id)
                doneCalls++
                if (cancelDoneBeforeWrite) cancelDelivery()
                if (revision != album().document.documentRevision) DocumentMutationResult.Conflict(album().document.documentRevision)
                else {
                    assertEquals(pages.map { it.pageId }, changes.map { it.pageId })
                    assertEquals(pages.map { it.recipeRevision }, changes.map { it.expectedRecipeRevision })
                    advance { page -> changes.single { it.pageId == page.pageId }.recipe }
                    if (cancelDoneAfterWrite) cancelDelivery()
                    DocumentMutationResult.Applied(album().document.documentRevision, pages.map { it.pageId }, token)
                }
            },
            undoBatch = { issued, undo, revision ->
                assertEquals(activation, issued)
                assertEquals(token, undo)
                assertEquals(2L, revision)
                undoCalls++
                advance { original }
                if (cancelUndoAfterWrite) cancelDelivery()
                DocumentMutationResult.Applied(album().document.documentRevision, pages.map { it.pageId }, null)
            },
            onPagesSaved = { _, _, ids -> hints += ids },
            onUnconfirmedMutation = signals::requireStartupReconciliation,
            scope = scope,
            draftAdmission = { ClassicalRecipeAdmission { uvDocAvailable } },
        )

        init {
            signals.onStartup(activation)
            assertTrue(signals.isStartupComplete(activation))
        }

        fun album() = DocumentOverview(DocumentSummary(document, "Synthetic album", pages.first().documentRevision, pages.size, false),
            pages.mapIndexed { ordinal, page -> DocumentPage(page.pageId, source, page.recipeRevision, ordinal) })

        fun openAndRotateOnce() {
            owner.open(activation, album())
            owner.edit { selectAll(); rotateClockwise() }
        }

        fun saveFirstBatch() {
            openAndRotateOnce()
            owner.done()
            assertEquals(token, owner.state.value.undo)
        }

        fun assertOnlyOriginalUndoRestoresEveryPage() {
            assertNull(owner.state.value.draft)
            val saved = owner.state.value
            val current = album().document
            assertEquals(token, saved.undoFor(activation, current))
            assertNull(saved.undoFor(activation.copy(number = 2), current))
            assertNull(saved.undoFor(activation, current.copy(documentId = DocumentId(UUID.randomUUID().toString()))))
            assertNull(saved.undoFor(activation, current.copy(documentRevision = 3)))
            assertEquals(1, doneCalls)
            assertEquals(2L, album().document.documentRevision)
            owner.undoSaved(token)
            assertNull(owner.state.value.undo)
            owner.undoSaved(token)
            assertEquals(1, undoCalls)
            assertEquals(3L, album().document.documentRevision)
            assertEquals(listOf(3L, 3L), pages.map { it.recipeRevision })
            assertEquals(listOf(0, 0), pages.map { it.recipe.geometry.outputQuarterTurns })
        }

        fun assertNextStartupReadsTheAlbum() {
            assertFalse(signals.isStartupComplete(activation))
            signals.onStartup(activation)
            assertTrue(signals.isStartupComplete(activation))
            assertEquals(listOf(1L, album().document.documentRevision), scanned)
        }

        private fun advance(recipeFor: (EditablePage) -> Recipe) {
            pages = pages.map { page ->
                val recipe = recipeFor(page)
                page.copy(documentRevision = page.documentRevision + 1, recipeRevision = page.recipeRevision + 1,
                    recipe = recipe, recipeHash = RecipeCodec.hash(recipe))
            }
        }

        private suspend fun cancelDelivery(): Nothing {
            val canceled = CancellationException("Synthetic lost delivery")
            currentCoroutineContext()[Job]!!.cancel(canceled)
            throw canceled
        }

        override fun close() { job.cancel() }
    }
}
