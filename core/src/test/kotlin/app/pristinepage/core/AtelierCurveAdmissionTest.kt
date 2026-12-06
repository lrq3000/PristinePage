package app.pristinepage.core

import app.pristinepage.core.geometry.AtelierContour
import app.pristinepage.core.geometry.AtelierCubic
import app.pristinepage.core.geometry.AtelierProjectiveContour
import app.pristinepage.core.geometry.ContourEdge
import app.pristinepage.core.geometry.ContourSegment
import app.pristinepage.core.geometry.CubicSamplingAxes
import app.pristinepage.core.geometry.InvalidInverseMapException
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.recipe.ContourSide
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.SourceBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AtelierCurveAdmissionTest {
    @Test fun fourStrongInwardBowsOnTheFullFrameRetainAllFourMidpoints() {
        val size = PixelSize(101, 101)
        val frame = QuadPx(PointPx(0.0, 0.0), PointPx(1.0, 0.0), PointPx(1.0, 1.0), PointPx(0.0, 1.0))
        val recipe = GeometryRecipe.ManualCurveFourSides(
            SourceBinding("a".repeat(64), size, "synthetic"), frame,
            topMidpoint = PointPx(.5, .24), rightMidpoint = PointPx(.76, .5),
            bottomMidpoint = PointPx(.5, .76), leftMidpoint = PointPx(.24, .5),
        )
        // With A=(1−2u)² and B=(1−2v)², the normalized determinant is .2704+.2496(A+B)−.6912AB; its four extrema bound it below by .0784.
        val axes = CubicSamplingAxes.prepare(recipe, size) {}
        assertPoint(50.0, 24.0, axes.map(50, 0))
        assertPoint(76.0, 50.0, axes.map(100, 50))
        assertPoint(50.0, 76.0, axes.map(50, 100))
        assertPoint(24.0, 50.0, axes.map(0, 50))
        assertPoint(50.0, 50.0, axes.map(50, 50))
    }

    @Test fun projectivelySkewedBowSurvivesInsertionAtMultipleKnots() {
        val size = PixelSize(101, 151)
        // The trapezoid has z=1+v/4 and unequal weights on its curved left edge: t=1.25v/z. Y is unchanged; X_u≥64−30.
        val frame = QuadPx(PointPx(10.0, 15.0), PointPx(90.0, 15.0), PointPx(82.0, 135.0), PointPx(18.0, 135.0))
        val edge = AtelierContour.straight(frame)
            .moveHandle(ContourSide.LEFT, 0, true, PointPx(50 + 8.0 / 3, 55.0))
            .moveHandle(ContourSide.LEFT, 0, false, PointPx(58 - 8.0 / 3, 95.0))
        val split = edge.insert(ContourSide.LEFT, 0, .25).insert(ContourSide.LEFT, 1, 2.0 / 3)
        val map = AtelierProjectiveContour.prepare(split, size, PixelSize(81, 121))
        assertPoint(51.49862258953168, 33.18181818181818, map.map(.4, .125))
        assertPoint(60.666666666666664, 81.66666666666667, map.map(.4, .5))
        assertPoint(50.06311637080868, 122.6923076923077, map.map(.4, .875))
    }

    @Test fun oneSidedTangentsAtAGenuineKnotEachCertifyWithoutAFictitiousMixedTangent() {
        val frame = QuadPx(PointPx(5.0, 45.0), PointPx(45.0, 45.0), PointPx(70.0, 85.0), PointPx(30.0, 85.0))
        val knot = PointPx(10.0, 25.0)
        val left = AtelierCubic(frame.tl, PointPx(20.0 / 3, 115.0 / 3), PointPx(25.0 / 3, 95.0 / 3), knot)
        val right = AtelierCubic(knot, PointPx(65.0 / 3, 95.0 / 3), PointPx(100.0 / 3, 115.0 / 3), frame.tr)
        val top = ContourEdge.authored(listOf(ContourSegment(0.0, .5, left), ContourSegment(.5, 1.0, right)), false)
        // The two normalized one-sided determinants at the knot are .22 and .26; their component hull invents a determinant of −.10.
        val contour = AtelierContour.straight(frame).copy(top = top)
        val map = AtelierProjectiveContour.prepare(contour, PixelSize(101, 101), PixelSize(41, 49))
        assertPoint(7.5, 35.0, map.map(.25, 0.0))
        assertPoint(10.0, 25.0, map.map(.5, 0.0))
        assertPoint(27.5, 35.0, map.map(.75, 0.0))
        assertPoint(30.0, 55.0, map.map(.5, .5))
    }

    @Test fun fullyVisibleManualBowMayHaveOffImageCubicControls() {
        val size = PixelSize(101, 101)
        val frame = QuadPx(PointPx(.1, .2), PointPx(.9, .2), PointPx(.9, .9), PointPx(.1, .9))
        val recipe = GeometryRecipe.ManualCurveFourSides(
            SourceBinding("a".repeat(64), size, "synthetic"), frame, topMidpoint = PointPx(.5, .02),
        )
        // Degree elevation places both control ordinates at −4 px, but the actual edge y=20−72u(1−u) has minimum y=2 px.
        val axes = CubicSamplingAxes.prepare(recipe, PixelSize(81, 71)) {}
        assertPoint(50.0, 2.0, axes.map(40, 0))
        assertPoint(50.0, 46.0, axes.map(40, 35))
        assertPoint(50.0, 90.0, axes.map(40, 70))
    }

    @Test fun foldedSubsegmentAtANarrowKnotCannotHideBetweenSupportSamples() {
        val size = PixelSize(101, 101)
        val frame = QuadPx(PointPx(0.0, 0.0), PointPx(100.0, 0.0), PointPx(100.0, 100.0), PointPx(0.0, 100.0))
        // The short segment starts at x=50 and its outgoing control sends it backwards along the top edge.
        val fold = AtelierContour.straight(frame).insert(ContourSide.TOP, 0, .5)
            .insert(ContourSide.TOP, 1, .0002)
            .moveHandle(ContourSide.TOP, 1, true, PointPx(49.99, 0.0))
        assertThrows(InvalidInverseMapException::class.java) {
            AtelierProjectiveContour.prepare(fold, size, size)
        }
    }

    private fun assertPoint(x: Double, y: Double, actual: PointPx) {
        assertEquals(x, actual.x, 1e-9)
        assertEquals(y, actual.y, 1e-9)
    }
}
