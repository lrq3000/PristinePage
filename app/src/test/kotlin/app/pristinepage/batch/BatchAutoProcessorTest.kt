package app.pristinepage.batch

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticAppearance
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.editor.EditorLookCard
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchAutoProcessorTest {
    private val binding = SourceBinding("a".repeat(64), PixelSize(100, 100), "fixture-srgb-v1")
    private val base = Recipe(geometry = GeometryRecipe.None(binding))
    private val quad = QuadPx(PointPx(.1, .1), PointPx(.9, .1), PointPx(.9, .9), PointPx(.1, .9))

    private fun page(number: Int): EditablePage {
        val id = PageId("00000000-0000-4000-8000-${number.toString().padStart(12, '0')}")
        return EditablePage(DocumentId("00000000-0000-4000-8000-000000000001"), 5, id,
            SourceId("00000000-0000-4000-8000-10000000000${number % 10}"), 7, RecipeCodec.hash(base), base)
    }

    private fun saved(page: EditablePage) = SaveRecipeResult.Saved(page.pageId, 2, 6, "b".repeat(64))

    private class Checkpoint(private val page: EditablePage) : RecipeCheckpoint {
        val recipes = mutableListOf<Recipe>()
        var reply: (Int) -> SaveRecipeResult = { SaveRecipeResult.Saved(page.pageId, 2, 6, "b".repeat(64)) }
        override suspend fun checkpoint(page: EditablePage, recipe: Recipe): SaveRecipeResult {
            recipes += recipe
            return reply(recipes.size - 1)
        }
    }

    private fun analyzer(analysis: SourceAnalysis?) = SourceAnalyzer { _, _ -> analysis }

    private fun refused(code: OperationErrorCode, key: String = "draft_render_failed") =
        SaveRecipeResult.Rejected(OperationError(code, false, key, null))

    @Test fun correctionRefusedOnEitherGeometryKeepsTheInheritedOutlineAndTurns() = runTest {
        val page = page(1)
        var applied = base
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(1, true, classicalQuad = quad)), RecipeCheckpoint { _, recipe ->
                if (recipe.binary != null) refused(OperationErrorCode.PROCESSING_FAILED)
                else {
                    applied = recipe
                    saved(page)
                }
            }, correctionMethod = EditorLookCard.GRAY).process()

        assertEquals(GeometryRecipe.Perspective(binding, quad, outputQuarterTurns = 1), applied.geometry)
        assertEquals(null, applied.binary)
        assertEquals(setOf(BatchPageNote.NO_ENHANCEMENT_FALLBACK), result.completionNotes)
    }

    @Test fun geometryRefusedWithEitherCorrectionKeepsGrayAndDisclosesInheritedOutlineFallback() = runTest {
        val page = page(1)
        var applied = base
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(1, true, classicalQuad = quad)), RecipeCheckpoint { _, recipe ->
                if (recipe.geometry is GeometryRecipe.Perspective) refused(OperationErrorCode.PROCESSING_FAILED)
                else {
                    applied = recipe
                    saved(page)
                }
            }, correctionMethod = EditorLookCard.GRAY).process()

        assertEquals(GeometryRecipe.None(binding, outputQuarterTurns = 1), applied.geometry)
        assertEquals(BinaryRecipe.GrayscaleV1, applied.binary)
        assertEquals(setOf(BatchPageNote.GEOMETRY_FALLBACK), result.completionNotes)
    }

    @Test fun aCheckpointExceptionWithUnknownCommitStatusNeverTriggersAnotherWrite() = runTest {
        val page = page(1)
        var calls = 0
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad)), RecipeCheckpoint { _, _ ->
                if (++calls == 1) error("Checkpoint delivery failed")
                saved(page)
            }, correctionMethod = EditorLookCard.GRAY).process()

        assertEquals(listOf(page.pageId), result.failedPageIds)
        assertEquals(1, calls)
    }

    @Test fun legacyProviderAndItsClassicalFallbackCanStillSaveWithoutEnhancement() = runTest {
        val page = page(1)
        val provider = AppearanceRecipe.ProviderAppearanceV1("fixture", 1, "c".repeat(64), "v1", "d".repeat(64))
        val classical = AppearanceRecipe.PaperShadowV1(.6)
        val choices = AutomaticRecipe.DEFAULT.copy(appearance = AutomaticAppearance(provider, classical))
        var accepted = base
        val result = BatchAutoProcessor(listOf(page), choices,
            analyzer(SourceAnalysis(1, true, classicalQuad = quad)), RecipeCheckpoint { current, candidate ->
                when (candidate.appearance) {
                    provider -> refused(OperationErrorCode.PROVIDER_UNAVAILABLE, "gcdr_model_unavailable")
                    classical -> refused(OperationErrorCode.PROCESSING_FAILED)
                    AppearanceRecipe.NoneV1 -> {
                        accepted = candidate
                        SaveRecipeResult.Saved(current.pageId, current.recipeRevision + 1,
                            current.documentRevision + 1, RecipeCodec.hash(candidate))
                    }
                    else -> error("Unexpected automatic correction")
                }
            }).process()

        assertEquals(BatchPageOutcome.DEGRADED, result.pages.single().outcome)
        assertEquals(GeometryRecipe.Perspective(binding, quad, outputQuarterTurns = 1), accepted.geometry)
        assertEquals(AppearanceRecipe.NoneV1, accepted.appearance)
        assertEquals(setOf(BatchPageNote.NO_ENHANCEMENT_FALLBACK), result.completionNotes)
    }

    private suspend fun resourceRefusedBatch(): BatchRunResult {
        val pages = (1..5).map(::page)
        val retained = pages.associate { it.pageId to it.recipe }.toMutableMap()
        val attempts = mutableListOf<PageId>()
        val progress = mutableMapOf<PageId, BatchPageProgress>()
        val result = BatchAutoProcessor(pages, AutomaticRecipe.DEFAULT, SourceAnalyzer { current, _ ->
            when (current.pageId) {
                pages[0].pageId, pages[3].pageId ->
                    SourceAnalysis(0, false, BatchPageNote.ORIENTATION_UPSIDE_DOWN, classicalQuad = quad)
                pages[1].pageId, pages[4].pageId -> SourceAnalysis(0, true, classicalQuad = quad)
                else -> null
            }
        }, RecipeCheckpoint { current, recipe ->
            attempts += current.pageId
            assertTrue(recipe.appearance is AppearanceRecipe.ProviderAppearanceV1)
            if (current in pages.take(2)) refused(OperationErrorCode.RESOURCE_LIMIT)
            else {
                retained[current.pageId] = recipe
                saved(current)
            }
        }, { progress[it.pageId] = it }, correctionMethod = EditorLookCard.NEURAL_MEDIUM).process()

        assertEquals(listOf(pages[0], pages[1], pages[3], pages[4]).map { it.pageId }, attempts)
        for (page in pages.take(3)) {
            assertEquals(base, retained[page.pageId])
            assertEquals(BatchStageStatus.SKIPPED, progress.getValue(page.pageId).stages[BatchStage.OCR])
        }
        assertTrue(retained.getValue(pages[4].pageId).appearance is AppearanceRecipe.ProviderAppearanceV1)
        return result
    }

    @Test fun completionNamesTheResourceRefusalAndOtherUnappliedProcessing() = runTest {
        val result = resourceRefusedBatch()
        assertEquals(setOf(BatchPageNote.RESOURCE_LIMIT, BatchPageNote.SOURCE_UNAVAILABLE,
            BatchPageNote.ORIENTATION_UPSIDE_DOWN), result.completionNotes)
    }

    @Test fun defaultBatchOcrOnlyHintsProvenMappedPagesAndRetainsRealOrientationRefusals() = runTest {
        val result = resourceRefusedBatch()
        val published = (11..15).map { page(it).pageId }
        val mapping = (1..5).map { page(it).pageId }.zip(published).toMap()
        val (eligible, refused) = result.publishedOcrPages(published + page(16).pageId, mapping::get)
        assertEquals(listOf(published[4]), eligible)
        assertEquals(listOf(published[0], published[3]), refused)
    }

    @Test fun happyPathAppliesOrientationGeometryAndFullAppearance() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        val choices = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.CLASSICAL_EDGES)
            .let { it.rememberAppearance(base.copy(appearance = AppearanceRecipe.DocumentColorV1(.4))) }
        val progress = mutableListOf<BatchPageProgress>()
        val result = BatchAutoProcessor(listOf(page), choices,
            analyzer(SourceAnalysis(1, true, classicalQuad = quad)), checkpoint, progress::add).process()
        val saved = result.pages.single()
        assertEquals(BatchPageOutcome.SAVED, saved.outcome)
        assertEquals(listOf(page.pageId), result.savedPageIds)
        assertEquals(1, checkpoint.recipes.size)
        val applied = checkpoint.recipes.single()
        assertEquals(1, applied.geometry.outputQuarterTurns)
        assertTrue(applied.geometry is GeometryRecipe.Perspective)
        assertEquals(AppearanceRecipe.DocumentColorV1(.4), applied.appearance)
        assertEquals(BatchStageStatus.DONE, progress.last { it.pageId == page.pageId }.stages[BatchStage.ILLUMINATION])
    }

    @Test fun geometricFailureFallsBackToWholeImageAndStillSaves() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        checkpoint.reply = { index -> if (index == 0) refused(OperationErrorCode.INVALID_MAP) else saved(page) }
        val progress = mutableListOf<BatchPageProgress>()
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(1, true, classicalQuad = quad)), checkpoint, progress::add).process()
        assertEquals(BatchPageOutcome.DEGRADED, result.pages.single().outcome)
        assertEquals(2, checkpoint.recipes.size)
        assertTrue(checkpoint.recipes[1].geometry is GeometryRecipe.None)
        assertEquals(1, checkpoint.recipes[1].geometry.outputQuarterTurns)
        assertEquals(BatchPageNote.GEOMETRY_FALLBACK, result.pages.single().note)
        val finalPage = progress.last { it.stages[BatchStage.ILLUMINATION] != BatchStageStatus.RUNNING }
        assertEquals(BatchStageStatus.DEGRADED, finalPage.stages[BatchStage.GEOMETRY])
        assertEquals(BatchStageStatus.DONE, finalPage.stages[BatchStage.ILLUMINATION])
    }

    @Test fun missingProviderAppearanceUsesTheRememberedClassicalFallback() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        checkpoint.reply = { index -> if (index == 0) refused(OperationErrorCode.PROVIDER_UNAVAILABLE) else saved(page) }
        val provider = AppearanceRecipe.ProviderAppearanceV1("fixture", 1, "c".repeat(64), "v1", "d".repeat(64))
        val choices = AutomaticRecipe.DEFAULT.copy(appearance = AutomaticAppearance(provider, AppearanceRecipe.PaperShadowV1(.6)))
        val result = BatchAutoProcessor(listOf(page), choices,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad)), checkpoint).process()
        assertEquals(BatchPageOutcome.DEGRADED, result.pages.single().outcome)
        assertEquals(2, checkpoint.recipes.size)
        assertEquals(AppearanceRecipe.PaperShadowV1(.6), checkpoint.recipes[1].appearance)
        assertTrue(checkpoint.recipes[1].geometry is GeometryRecipe.Perspective)
        assertEquals(BatchPageNote.APPEARANCE_FALLBACK, result.pages.single().note)
    }

    @Test fun aSourceFailureOnOnePageDoesNotStopTheNextPage() = runTest {
        val first = page(1)
        val second = page(2)
        val checkpoint = Checkpoint(second)
        var calls = 0
        val analyzer = SourceAnalyzer { page, _ -> calls++; if (page.pageId == first.pageId) null else SourceAnalysis(0, true, classicalQuad = quad) }
        val result = BatchAutoProcessor(listOf(first, second), AutomaticRecipe.DEFAULT, analyzer, checkpoint).process()
        assertEquals(listOf(BatchPageOutcome.FAILED, BatchPageOutcome.SAVED), result.pages.map { it.outcome })
        assertEquals(BatchPageNote.SOURCE_UNAVAILABLE, result.pages[0].note)
        assertEquals(1, checkpoint.recipes.size)
        assertEquals(2, calls)
    }

    @Test fun aThrownPageCheckpointFailureDoesNotStopLaterPages() = runTest {
        val first = page(1)
        val second = page(2)
        var calls = 0
        val checkpoint = RecipeCheckpoint { page, _ ->
            calls++
            if (page.pageId == first.pageId) throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "fixture", null))
            SaveRecipeResult.Saved(page.pageId, 2, 6, "b".repeat(64))
        }
        val result = BatchAutoProcessor(listOf(first, second), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad)), checkpoint).process()
        assertEquals(listOf(BatchPageOutcome.FAILED, BatchPageOutcome.SAVED), result.pages.map { it.outcome })
        assertEquals(BatchPageNote.STORAGE_FAILED, result.pages[0].note)
        assertEquals(2, calls)
    }

    @Test fun aRevisionConflictIsNeverRetriedWithAGuessedRevision() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        checkpoint.reply = { SaveRecipeResult.Conflict(9) }
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad)), checkpoint).process()
        assertEquals(BatchPageOutcome.FAILED, result.pages.single().outcome)
        assertEquals(BatchPageNote.CONFLICT, result.pages.single().note)
        assertEquals(1, checkpoint.recipes.size)
    }

    @Test fun resourceLimitIsReportedWithoutASilentRetry() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        checkpoint.reply = { SaveRecipeResult.Rejected(OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "fixture", null)) }
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad)), checkpoint).process()
        assertEquals(BatchPageOutcome.FAILED, result.pages.single().outcome)
        assertEquals(BatchPageNote.RESOURCE_LIMIT, result.pages.single().note)
        assertEquals(1, checkpoint.recipes.size)
    }

    @Test fun unavailableNeuralGeometryUsesClassicalEvidenceAndSaysSo() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        val choices = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.NEURAL_DOC_QUAD)
        val result = BatchAutoProcessor(listOf(page), choices,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad, neuralUnavailable = true)), checkpoint).process()
        assertEquals(BatchPageOutcome.DEGRADED, result.pages.single().outcome)
        assertEquals(BatchPageNote.NEURAL_UNAVAILABLE, result.pages.single().note)
        assertTrue(checkpoint.recipes.single().geometry is GeometryRecipe.Perspective)
    }

    @Test fun runStateUpdatesOnlyTheTargetPageAndKeepsTheDisplayedOrder() {
        val first = page(1)
        val second = page(2)
        val initial = BatchRunState(listOf(BatchPageProgress(first.pageId, 1), BatchPageProgress(second.pageId, 2)))
        val updated = initial.update(initial.pages[1].with(BatchStage.OCR, BatchStageStatus.QUEUED, BatchPageNote.OCR_QUEUED))
        assertEquals(listOf(first.pageId, second.pageId), updated.pages.map { it.pageId })
        assertEquals(BatchStageStatus.PENDING, updated.pages[0].stages[BatchStage.OCR])
        assertEquals(BatchStageStatus.QUEUED, updated.pages[1].stages[BatchStage.OCR])
    }

    @Test fun anAvailableNeuralDetectorWithoutAProposalStillSaysItSubstituted() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        val choices = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.NEURAL_DOC_QUAD)
        val result = BatchAutoProcessor(listOf(page), choices,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad, neuralUnavailable = false)), checkpoint).process()
        assertEquals(BatchPageOutcome.DEGRADED, result.pages.single().outcome)
        assertEquals(BatchPageNote.NEURAL_NO_PROPOSAL, result.pages.single().note)
        assertTrue(checkpoint.recipes.single().geometry is GeometryRecipe.Perspective)
    }

    @Test fun orientationOnlyChoiceSkipsTextEvidenceWithoutTurningThePage() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT.withOrientation(AutomaticOrientationChoice.EXIF_ONLY),
            analyzer(SourceAnalysis(0, true, classicalQuad = null)), checkpoint).process()
        assertFalse(result.pages.single().outcome == BatchPageOutcome.FAILED)
        assertEquals(0, checkpoint.recipes.single().geometry.outputQuarterTurns)
        assertEquals(BatchPageNote.NO_PAGE_BOUNDARY, result.pages.single().note)
    }

    @Test fun unresolvedOrientationIsNeedsReviewAndRefusesOcr() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        val progress = mutableListOf<BatchPageProgress>()
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(0, false, orientationNote = BatchPageNote.ORIENTATION_UPSIDE_DOWN,
                classicalQuad = quad)), checkpoint, progress::add).process()
        val saved = result.pages.single()
        assertEquals(BatchPageOutcome.NEEDS_REVIEW, saved.outcome)
        assertTrue(saved.orientationNeedsReview)
        assertEquals(BatchPageNote.ORIENTATION_UPSIDE_DOWN, saved.note)
        assertEquals(listOf(page.pageId), result.ocrRefusedPageIds)
        assertTrue(result.ocrEligiblePageIds.isEmpty())
        val finalPage = progress.last { it.stages[BatchStage.ILLUMINATION] != BatchStageStatus.RUNNING }
        assertEquals(BatchStageStatus.UNRESOLVED, finalPage.stages[BatchStage.ORIENTATION])
        // Before publish the durable marker does not exist yet, so the OCR row says Waiting; the ViewModel marks
        // Refused only after the atomic save returns.
        assertEquals(BatchStageStatus.PENDING, finalPage.stages[BatchStage.OCR])
        assertEquals(BatchPageNote.ORIENTATION_UPSIDE_DOWN, finalPage.note)
    }

    @Test fun unresolvedOrientationNoteSurvivesAGeometryFallback() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        checkpoint.reply = { index ->
            if (index == 0) refused(OperationErrorCode.INVALID_MAP)
            else saved(page)
        }
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(0, false, orientationNote = BatchPageNote.ORIENTATION_UPSIDE_DOWN,
                classicalQuad = quad)), checkpoint).process()
        assertEquals(BatchPageOutcome.NEEDS_REVIEW, result.pages.single().outcome)
        assertEquals(BatchPageNote.ORIENTATION_UPSIDE_DOWN, result.pages.single().note)
    }

    @Test fun resolvedOrientationKeepsDoneAndEnrollsOcr() = runTest {
        val page = page(1)
        val checkpoint = Checkpoint(page)
        val progress = mutableListOf<BatchPageProgress>()
        val result = BatchAutoProcessor(listOf(page), AutomaticRecipe.DEFAULT,
            analyzer(SourceAnalysis(0, true, classicalQuad = quad)), checkpoint, progress::add).process()
        assertEquals(BatchPageOutcome.SAVED, result.pages.single().outcome)
        assertFalse(result.pages.single().orientationNeedsReview)
        assertEquals(listOf(page.pageId), result.ocrEligiblePageIds)
        assertTrue(result.ocrRefusedPageIds.isEmpty())
        val finalPage = progress.last { it.stages[BatchStage.ILLUMINATION] != BatchStageStatus.RUNNING }
        assertEquals(BatchStageStatus.DONE, finalPage.stages[BatchStage.ORIENTATION])
        assertEquals(BatchStageStatus.PENDING, finalPage.stages[BatchStage.OCR])
    }
}
