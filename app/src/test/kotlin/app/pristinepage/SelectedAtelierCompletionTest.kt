package app.pristinepage

import app.pristinepage.batch.BatchAutoProcessor
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.batch.SourceAnalysis
import app.pristinepage.batch.SourceAnalyzer
import app.pristinepage.capture.AtelierCaptureState
import app.pristinepage.capture.SelectedAtelierCompletion
import app.pristinepage.capture.afterAcknowledgingSave
import app.pristinepage.capture.forActivation
import app.pristinepage.capture.selectedNoticeFor
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.editor.EditorLookCard
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SelectedAtelierCompletionTest {
    private fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"
    private val issuing = LibraryActivation(id(1), 1)
    private val reopened = issuing.copy(number = 2)
    private val adopted = issuing.copy(number = 3)
    private val recipe = Recipe(geometry = GeometryRecipe.None(SourceBinding("a".repeat(64), PixelSize(100, 100), "fixture")))
    private val page = EditablePage(DocumentId(id(4)), 5, PageId(id(5)), SourceId(id(6)), 1, RecipeCodec.hash(recipe), recipe)
    private val target = DocumentId(id(7))
    private val destination = PageId(id(8))

    private fun input(activation: LibraryActivation = issuing, reviewed: EditablePage = page) = ApplicationServices.AtelierSave(
        activation,
        AtelierDraftView(id(2), 3, target, true, 2, reviewed.pageId, null,
            listOf(DocumentPage(reviewed.pageId, reviewed.sourceId, reviewed.recipeRevision, 0))),
        listOf(reviewed),
    )

    private suspend fun batchNotes(): Set<BatchPageNote> = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
        SourceAnalyzer { _, _ -> SourceAnalysis(0, true) }, RecipeCheckpoint { _, _ ->
            SaveRecipeResult.Rejected(OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "draft_render_failed", null))
        }, correctionMethod = EditorLookCard.NEURAL_MEDIUM).process().completionNotes

    @Test fun exactFrozenReviewAfterPrewriteRefusalKeepsTheActualNotesAcrossReactivation() = runTest {
        val completion = SelectedAtelierCompletion()
        val refused = runCatching {
            completion.publish(input(), batchNotes()) { throw IOException("Pre-write capacity refusal") }
        }
        assertTrue(refused.exceptionOrNull() is IOException)
        assertNull(AtelierCaptureState(open = true, activation = issuing, selectedFolder = true, frozenReview = true).selectedNoticeFor(issuing))
        val delivered = completion.publish(input(reopened, page.copy(documentRevision = 6)), recovered = true) {
            SelectedAtelierCompletion.Receipt(adopted, target, listOf(destination))
        }
        val notice = delivered.state.selectedNoticeFor(reopened)
        assertEquals(adopted, notice?.activation)
        assertEquals(setOf(BatchPageNote.RESOURCE_LIMIT), notice?.fallbacks)
        assertFalse(checkNotNull(notice).reviewRecoveredPages)
        assertEquals(notice, delivered.state.selectedNoticeFor(adopted))
        assertNull(delivered.state.selectedNoticeFor(issuing))
        assertNull(delivered.state.selectedNoticeFor(LibraryActivation(id(9), 3)))
        val acknowledged = delivered.state.afterAcknowledgingSave(reopened)
        assertNull(acknowledged.saved)
        assertEquals(notice, acknowledged.recoveredSelectedNotice.forActivation(adopted))
        assertNull(acknowledged.recoveredSelectedNotice.forActivation(reopened))
    }

    @Test fun recoveryWithoutTheExactBatchReviewUsesNeutralGuidance() = runTest {
        val completion = SelectedAtelierCompletion()
        runCatching { completion.publish(input(), batchNotes()) { throw IOException("Pre-write capacity refusal") } }
        val changed = input(reopened, page.copy(recipeRevision = 2))
        val mismatch = completion.publish(changed, recovered = true) {
            SelectedAtelierCompletion.Receipt(adopted, target, listOf(destination))
        }.state.selectedNoticeFor(adopted)
        assertNotNull(mismatch)
        assertTrue(checkNotNull(mismatch).reviewRecoveredPages)
        assertTrue(mismatch.fallbacks.isEmpty())
        val cold = SelectedAtelierCompletion().publish(input(reopened), recovered = true) {
            SelectedAtelierCompletion.Receipt(adopted, target, listOf(destination))
        }.state.selectedNoticeFor(adopted)
        assertEquals(mismatch, cold)
    }

    @Test fun directBatchUsesItsNotesAndDirectGuidedSuccessHasNoNotice() = runTest {
        val completion = SelectedAtelierCompletion()
        val direct = completion.publish(input(), batchNotes()) {
            SelectedAtelierCompletion.Receipt(adopted, target, listOf(destination))
        }.state
        val directBatch = direct.selectedNoticeFor(issuing)
        assertEquals(setOf(BatchPageNote.RESOURCE_LIMIT), directBatch?.fallbacks)
        assertFalse(checkNotNull(directBatch).reviewRecoveredPages)
        assertEquals(AtelierCaptureState(), direct.afterAcknowledgingSave(issuing))
        val guided = completion.publish(input()) {
            SelectedAtelierCompletion.Receipt(adopted, target, listOf(destination))
        }.state
        assertEquals(target, guided.saved)
        assertNull(guided.selectedNoticeFor(adopted))
    }

    @Test fun deliveredCleanBatchRecoveryRemainsQuiet() = runTest {
        val completion = SelectedAtelierCompletion()
        val refusal = runCatching { completion.publish(input(), emptySet()) { throw IOException("Pre-write capacity refusal") } }
        assertTrue(refusal.exceptionOrNull() is IOException)
        val receipt = SelectedAtelierCompletion.Receipt(adopted, target, listOf(destination))
        val clean = completion.publish(input(reopened), recovered = true) { receipt }.state
        assertEquals(target, clean.saved)
        assertNull(clean.selectedNoticeFor(adopted))
    }
}
