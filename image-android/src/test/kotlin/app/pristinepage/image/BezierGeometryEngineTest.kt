package app.pristinepage.image

import app.pristinepage.core.image.*
import app.pristinepage.core.pipeline.*
import app.pristinepage.core.recipe.*
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.render.GeometryEngine
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class BezierGeometryEngineTest {
    private val size = PixelSize(121, 91)
    private val source = SourceBinding("a".repeat(64), size, "literal-srgb-v1")
    private val frame = QuadPx(PointPx(0.0, 0.0), PointPx(1.0, 0.0), PointPx(1.0, 1.0), PointPx(0.0, 1.0))
    private val straight = BezierContour.straight(frame)
    private fun pixels() = RgbImage(121, 91, 363, ByteArray(121 * 91 * 3) { when (it % 3) {
        0 -> (it / 3 % 121).toByte()
        1 -> (it / 3 / 121).toByte()
        else -> 37
    } })

    @Test fun cubicHandleWarpsRgbAndBothMasksAfterClockwiseTurn() {
        val budget = ImageAllocationBudget(4_000_000)
        val recipe = GeometryRecipe.Bezier(source, straight.moveHandle(ContourSide.TOP, 0, true, PointPx(1.0 / 3, .1)),
            outputQuarterTurns = 1)
        val output = OutputSpec(PixelSize(91, 121), RenderPurpose.EXPORT)
        pixels().use { rgb ->
            ProtectionMask(121, 91, FloatArray(121 * 91) { (it % 121) / 120f }).use { protection ->
                CoverageMask(121, 91, FloatArray(121 * 91) { (it / 121) / 90f }).use { coverage ->
                    GeometryEngine(budget).render(rgb, source, recipe, output, protection, coverage) {}.use { raster ->
                        // Final (90,60)→base(.5,0). For a +9 px outgoing handle, the Bernstein weight is 3/8.
                        assertEquals(60, raster.image.getUnsigned(90, 60, 0))
                        assertEquals(3, raster.image.getUnsigned(90, 60, 1))
                        assertEquals(.5f, checkNotNull(raster.protection).sample(90, 60), 1e-7f)
                        assertEquals(.0375f, checkNotNull(raster.coverage).sample(90, 60), 1e-7f)
                        assertEquals("atelier_bezier_v1", raster.stage.stageId)
                    }
                }
            }
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun aStrongCubicBowRendersActualPixelsAndLeavesTheInputsAndBudgetIntact() {
        val budget = ImageAllocationBudget(4_000_000)
        val recipe = GeometryRecipe.Bezier(source, straight.moveHandle(ContourSide.TOP, 0, true, PointPx(1.0 / 3, .98)))
        pixels().use { input ->
            GeometryEngine(budget).render(input, source, recipe, OutputSpec(size, RenderPurpose.PREVIEW), null, null) {}.use {
                // This vertical-only deformation retains at least 50.8 px of source thickness. The top midpoint samples y=90*.98*3/8.
                assertEquals(33, it.image.getUnsigned(60, 0, 1))
                assertEquals("atelier_bezier_v1", it.stage.stageId)
            }
            assertEquals(0, input.getUnsigned(60, 0, 1))
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun aStrongManualSideBowRendersInBothPreviewAndExport() {
        val budget = ImageAllocationBudget(4_000_000)
        val recipe = GeometryRecipe.ManualCurveFourSides(source, frame, leftMidpoint = PointPx(.4, .5))
        pixels().use { input ->
            for (purpose in listOf(RenderPurpose.PREVIEW, RenderPurpose.EXPORT)) {
                GeometryEngine(budget).render(input, source, recipe, OutputSpec(size, purpose), null, null) {}.use {
                    // This horizontal-only deformation leaves each row at least 72 px wide and samples the actual midpoint.
                    assertEquals(48, it.image.getUnsigned(0, 45, 0))
                    assertEquals(84, it.image.getUnsigned(60, 45, 0))
                    assertEquals("manual_four_sides_v1", it.stage.stageId)
                }
            }
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun opposingManualSideBowsThatCrossCannotPublishPixels() {
        val budget = ImageAllocationBudget(4_000_000)
        val folded = GeometryRecipe.ManualCurveFourSides(source, frame,
            leftMidpoint = PointPx(.7, .5), rightMidpoint = PointPx(.3, .5))
        pixels().use { input ->
            val failure = assertThrows(RepositoryFailure::class.java) {
                GeometryEngine(budget).render(input, source, folded,
                    OutputSpec(size, RenderPurpose.PREVIEW), null, null) {}.close()
            }
            assertEquals(OperationErrorCode.INVALID_MAP, failure.error.code)
            assertEquals(0, input.getUnsigned(0, 45, 0))
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun cancelingSubdivisionReleasesTheRendererReservation() {
        val budget = ImageAllocationBudget(4_000_000)
        val recipe = GeometryRecipe.Bezier(source, straight.moveHandle(ContourSide.TOP, 0, true, PointPx(1.0 / 3, .999)))
        val marker = CancellationException("Synthetic subdivision cancellation")
        var checkpoints = 0
        pixels().use { input ->
            val failure = assertThrows(CancellationException::class.java) {
                GeometryEngine(budget).render(input, source, recipe, OutputSpec(size, RenderPurpose.PREVIEW), null, null) {
                    // Enter the renderer and contour, process the first proof box, then cancel at its first child.
                    if (++checkpoints == 4) throw marker
                }.close()
            }
            assertSame(marker, failure)
            assertEquals(0, input.getUnsigned(60, 0, 1))
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun aModerateInwardKnotAtTheMiddleChangesRealPreviewPixels() {
        val budget = ImageAllocationBudget(4_000_000)
        val contour = straight.insert(ContourSide.TOP, 0, .5).moveNode(ContourSide.TOP, 1, PointPx(.5, .08))
        val recipe = GeometryRecipe.Bezier(source, contour)
        pixels().use { input ->
            GeometryEngine(budget).render(input, source, recipe, OutputSpec(size, RenderPurpose.PREVIEW), null, null) {}.use {
                // The exact moved knot is at x=60, y=7.2 in oriented-source centers.
                assertEquals(7, it.image.getUnsigned(60, 0, 1))
                assertEquals(0, it.image.getUnsigned(0, 0, 1))
            }
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun opposingInwardKnotsThatReverseOrientationCannotPublishPixels() {
        val budget = ImageAllocationBudget(4_000_000)
        val folded = straight.insert(ContourSide.TOP, 0, .5).moveNode(ContourSide.TOP, 1, PointPx(.5, .75))
            .insert(ContourSide.BOTTOM, 0, .5).moveNode(ContourSide.BOTTOM, 1, PointPx(.5, .25))
        pixels().use { input ->
            val failure = assertThrows(RepositoryFailure::class.java) {
                GeometryEngine(budget).render(input, source, GeometryRecipe.Bezier(source, folded),
                    OutputSpec(size, RenderPurpose.PREVIEW), null, null) {}.close()
            }
            assertEquals(OperationErrorCode.INVALID_MAP, failure.error.code)
        }
        assertEquals(0L, budget.usedBytes)
    }
}
