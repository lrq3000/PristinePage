package app.pristinepage.batch

import app.pristinepage.EditorAutomaticChoiceTest.PreferenceFile
import app.pristinepage.core.geometry.AtelierCurveProposal
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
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
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.design.BatchMethodDefaultSettings
import app.pristinepage.design.CorrectionDefaultSettings
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.image.render.GeometryEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class BatchShapeTest {
    private val size = PixelSize(176, 144)
    private fun point(x: Int, y: Int) = PointPx(x.toDouble() / (size.width - 1), y.toDouble() / (size.height - 1))
    private val quad = QuadPx(point(20, 22), point(154, 22), point(154, 118), point(20, 118))
    private val choices = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.NEURAL_DOC_QUAD)
        .withOrientation(AutomaticOrientationChoice.EXIF_ONLY)
    private val rasterBytes = size.pixelCount * 3L

    private fun page(number: Int): EditablePage {
        val binding = SourceBinding(number.toString().repeat(64), size, "curve-test")
        val recipe = Recipe(geometry = GeometryRecipe.None(binding))
        return EditablePage(DocumentId("00000000-0000-4000-8000-000000000001"), 5,
            PageId("00000000-0000-4000-8000-00000000000$number"), SourceId("00000000-0000-4000-8000-10000000000$number"),
            1, RecipeCodec.hash(recipe), recipe)
    }

    // Independent fixture: x is unchanged; the paper and printed lines are vertically translated at each column.
    private fun image(sag: Double, clipped: Boolean = false): RgbImage {
        val pixels = ByteArray(rasterBytes.toInt())
        val lines = listOf(36, 48, 60, 72, 84, 96, 108)
        for (x in 0 until size.width) {
            val t = (x - 20.0) / 134
            val displacement = sag * 4 * t * (1 - t)
            for (y in 0 until size.height) {
                val value = when {
                    clipped && x < 31 && y < 44 -> 50
                    t !in 0.0..1.0 || y < 22 + displacement || y > 118 + displacement -> 50
                    x in 29..144 && x % 14 < 11 && lines.any { abs(it + displacement - y) <= .9 } -> 45
                    else -> 222
                }
                val i = (y * size.width + x) * 3
                pixels[i] = value.toByte()
                pixels[i + 1] = value.toByte()
                pixels[i + 2] = value.toByte()
            }
        }
        return RgbImage(size.width, size.height, size.width * 3, pixels)
    }

    private fun saved(page: EditablePage, recipe: Recipe) =
        SaveRecipeResult.Saved(page.pageId, page.recipeRevision + 1, page.documentRevision + 1, RecipeCodec.hash(recipe))

    private fun refused(code: OperationErrorCode) =
        SaveRecipeResult.Rejected(OperationError(code, false, "draft_render_failed", null))

    @Test fun freshBowCheckpointsARealCurveWhileFlatClippedAndEditedPagesStaySafe() = runTest {
        val file = PreferenceFile()
        val settings = BatchMethodDefaultSettings(file.reopen())
        assertTrue(settings.selectShape(ShapeMethod.CLASSICAL_CURVE))
        assertTrue(settings.selectOutline(OutlineMethod.DOC_QUAD, neuralReady = true))
        assertTrue(settings.selectOrientation(OrientationMethod.PHOTO_ONLY))
        assertTrue(CorrectionDefaultSettings(file.reopen()).select(EditorLookCard.GRAY, neuralReady = false))
        val snapshot = file.reopen().batchDefaults()
        val preferencesBeforeProcessing = file.values.toMap()
        val pages = (1..4).map(::page)
        val editedRecipe = Recipe(geometry = GeometryRecipe.Perspective(pages[3].recipe.geometry.source, quad, outputQuarterTurns = 2))
        val edited = pages[3].copy(recipeRevision = 2, recipe = editedRecipe, recipeHash = RecipeCodec.hash(editedRecipe))
        val budget = ImageAllocationBudget(64L * 1024 * 1024)
        val snapshots = mutableListOf<RgbImage>()
        val analyzer = BatchPreviewAnalyzer(render = { page, request ->
            assertEquals(page.sourceId.value, request.sourceId)
            assertEquals(GeometryRecipe.None(page.recipe.geometry.source), request.recipe.geometry)
            assertEquals(page.recipeRevision, request.recipeRevision)
            val raster = image(if (page == pages[1]) 0.0 else 7.0, clipped = page == pages[2])
            snapshots += raster
            RenderResult(request, RenderStatus.OK, raster, emptyList(), emptyList(), budget.reserve(rasterBytes))
        }, neural = NeuralQuadProbe { NeuralProbe(true, quad) }, curveBudget = budget)
        val accepted = mutableMapOf<PageId, Recipe>()
        val result = BatchAutoProcessor(pages.take(3) + edited, snapshot.recipe, analyzer, RecipeCheckpoint { page, recipe ->
            if (page == pages[2] && recipe.binary != null) return@RecipeCheckpoint refused(OperationErrorCode.PROCESSING_FAILED)
            assertEquals(null, accepted.put(page.pageId, recipe))
            if (page == pages[0] && recipe.geometry is GeometryRecipe.ManualCurveFourSides) {
                val output = GeometrySizing.output(recipe.geometry, RenderPurpose.PREVIEW, 1024)
                image(7.0).use { pixels ->
                    GeometryEngine(budget).render(pixels, page.recipe.geometry.source, recipe.geometry, output, null, null) {}.use { geometry ->
                        AppearanceEngine(budget).render(geometry.image, recipe, geometry.protection) {}.use { rendered ->
                            assertEquals(output.size.width, rendered.image.width)
                            assertEquals(rendered.image.getUnsigned(20, 20, 0), rendered.image.getUnsigned(20, 20, 1))
                        }
                    }
                }
            }
            saved(page, recipe)
        }, correctionMethod = snapshot.correction, shapeMethod = snapshot.shape).process()

        assertEquals(pages.take(3).map { it.pageId }, accepted.keys.toList())
        val bowed = accepted.getValue(pages[0].pageId).geometry as? GeometryRecipe.ManualCurveFourSides
        assertNotNull(bowed)
        assertFalse(bowed!!.straight)
        assertEquals(quad, bowed.quad)
        assertEquals(pages[0].recipe.geometry.source, bowed.source)
        for (page in pages.subList(1, 3)) {
            assertEquals(GeometryRecipe.Perspective(page.recipe.geometry.source, quad), accepted.getValue(page.pageId).geometry)
        }
        assertTrue(pages.take(2).all { accepted.getValue(it.pageId).binary == BinaryRecipe.GrayscaleV1 })
        assertNull(accepted.getValue(pages[2].pageId).binary)
        assertEquals(setOf(BatchPageNote.SHAPE_NO_PROPOSAL, BatchPageNote.NO_ENHANCEMENT_FALLBACK), result.pages[2].completionNotes)
        assertEquals(setOf(BatchPageNote.SHAPE_NO_PROPOSAL, BatchPageNote.NO_ENHANCEMENT_FALLBACK,
            BatchPageNote.SHAPE_EDITED_PAGE_RETAINED), result.completionNotes)
        assertEquals(pages.take(3).map { it.pageId }, result.ocrEligiblePageIds)
        assertEquals(3, snapshots.size)
        snapshots.forEach { raster -> assertThrows(IllegalStateException::class.java) { raster.getUnsigned(0, 0, 0) } }
        assertEquals(0L, budget.usedBytes)
        assertEquals(preferencesBeforeProcessing, file.values)
    }

    @Test fun turnedCurveRefusalRetriesTheExactBaseWithGrayAndNeverWholeImage() = runTest {
        val page = page(1)
        val frame = GeometryRecipe.Perspective(page.recipe.geometry.source, quad, outputQuarterTurns = 1)
        val budget = ImageAllocationBudget(64L * 1024 * 1024)
        val curve = image(7.0).use { analyzeBatchCurve(frame, it, budget) {} }
        val proposed = curve.proposal ?: throw AssertionError("Bowed raster must produce a curve with the supplied turn")
        assertEquals(frame.outputQuarterTurns, proposed.outputQuarterTurns)
        assertEquals(frame.source, proposed.source)
        assertEquals(frame.targetRule, proposed.targetRule)
        val attempts = mutableListOf<Recipe>()
        val result = BatchAutoProcessor(listOf(page), choices, SourceAnalyzer { _, _ ->
            SourceAnalysis(1, true, neuralQuad = quad, curve = curve)
        }, RecipeCheckpoint { current, candidate ->
            attempts += candidate
            if (candidate.geometry is GeometryRecipe.ManualCurveFourSides) refused(OperationErrorCode.INVALID_MAP)
            else saved(current, candidate)
        }, correctionMethod = EditorLookCard.GRAY, shapeMethod = ShapeMethod.CLASSICAL_CURVE).process()
        assertEquals(listOf(proposed, frame), attempts.map { it.geometry })
        assertTrue(attempts.all { it.binary == BinaryRecipe.GrayscaleV1 })
        assertEquals(setOf(BatchPageNote.SHAPE_RENDER_REFUSED), result.completionNotes)
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun analysisBudgetRefusalKeepsTheUsableFrameWhileTheBorrowedRasterCloses() = runTest {
        val page = page(1)
        val budget = ImageAllocationBudget(rasterBytes + AtelierCurveProposal.workspaceBytes() - 1)
        val analyzer = BatchPreviewAnalyzer(render = { _, request ->
            RenderResult(request, RenderStatus.OK, image(7.0), emptyList(), emptyList(), budget.reserve(rasterBytes))
        }, neural = NeuralQuadProbe { NeuralProbe(true, quad) }, curveBudget = budget)
        val attempts = mutableListOf<Recipe>()
        val result = BatchAutoProcessor(listOf(page), choices, analyzer, RecipeCheckpoint { current, recipe ->
            attempts += recipe
            saved(current, recipe)
        }, correctionMethod = EditorLookCard.GRAY, shapeMethod = ShapeMethod.CLASSICAL_CURVE).process()
        assertEquals(GeometryRecipe.Perspective(page.recipe.geometry.source, quad), attempts.single().geometry)
        assertEquals(BinaryRecipe.GrayscaleV1, attempts.single().binary)
        assertEquals(setOf(BatchPageNote.SHAPE_RESOURCE_LIMIT), result.completionNotes)
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun wholeImageLeavesNoOutlineOrCurveAndDoesNotSpendCurveWorkspace() = runTest {
        val page = page(1)
        val budget = ImageAllocationBudget(rasterBytes)
        val analyzer = BatchPreviewAnalyzer(render = { _, request ->
            RenderResult(request, RenderStatus.OK, image(7.0), emptyList(), emptyList(), budget.reserve(rasterBytes))
        }, neural = NeuralQuadProbe { throw AssertionError("Whole image must not ask for a neural frame") }, curveBudget = budget)
        val attempts = mutableListOf<Recipe>()
        val wholeImage = choices.withGeometry(AutomaticGeometryChoice.WHOLE_IMAGE)
        val result = BatchAutoProcessor(listOf(page), wholeImage, analyzer, RecipeCheckpoint { current, recipe ->
            attempts += recipe
            saved(current, recipe)
        }, correctionMethod = EditorLookCard.GRAY, shapeMethod = ShapeMethod.CLASSICAL_CURVE).process()

        assertEquals(page.recipe.geometry, attempts.single().geometry)
        assertEquals(BinaryRecipe.GrayscaleV1, attempts.single().binary)
        assertEquals(setOf(BatchPageNote.SHAPE_NO_FRAME), result.completionNotes)
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun canceledCurveAnalysisReturnsWorkspaceAndNeverCheckpointsThePage() = runTest {
        val page = page(1)
        val frame = GeometryRecipe.Perspective(page.recipe.geometry.source, quad)
        val budget = ImageAllocationBudget(64L * 1024 * 1024)
        var checkpointed = false
        var checks = 0
        val failure = runCatching {
            BatchAutoProcessor(listOf(page), choices, SourceAnalyzer { _, _ ->
                val curve = image(7.0).use { pixels ->
                    analyzeBatchCurve(frame, pixels, budget) {
                        if (++checks > 1) {
                            assertEquals(AtelierCurveProposal.workspaceBytes(), budget.usedBytes)
                            throw CancellationException("curve canceled")
                        }
                    }
                }
                SourceAnalysis(0, true, neuralQuad = quad, curve = curve)
            }, RecipeCheckpoint { current, recipe ->
                checkpointed = true
                saved(current, recipe)
            }, shapeMethod = ShapeMethod.CLASSICAL_CURVE).process()
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertFalse(checkpointed)
        assertEquals(0L, budget.usedBytes)
    }
}
