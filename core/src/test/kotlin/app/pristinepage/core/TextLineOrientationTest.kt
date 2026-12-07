package app.pristinepage.core

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.image.SampleGrid
import app.pristinepage.core.orientation.OrientationReason
import app.pristinepage.core.orientation.TextLineOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextLineOrientationTest {
    private val width = 240
    private val height = 320

    private fun grid(width: Int, height: Int, dark: (Int, Int) -> Boolean): SampleGrid {
        val packed = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            if (dark(x, y)) 0x000000 else 0xFFFFFF
        }
        return SampleGrid(width, height, packed)
    }

    private fun upright(leftMargin: Int = 60, rightMargin: Int = 30): SampleGrid = grid(width, height) { x, y ->
        val line = (y - 40) / 28
        val inLine = y in 40 until 300 && (y - 40) % 28 < 12
        val start = leftMargin
        val end = width - rightMargin - (line % 3) * 20
        inLine && x in start until end
    }

    /** Right-aligned lines: the right edge is the aligned line start; the left edge is the ragged end. */
    private fun rightAligned(leftMargin: Int = 60, rightMargin: Int = 30): SampleGrid = grid(width, height) { x, y ->
        val line = (y - 40) / 28
        val inLine = y in 40 until 300 && (y - 40) % 28 < 12
        val start = leftMargin + (line % 3) * 20
        val end = width - rightMargin
        inLine && x in start until end
    }

    private fun rotateClockwise(source: SampleGrid): SampleGrid = grid(source.height, source.width) { x, y ->
        val value = source.packedRgb(y, source.height - 1 - x)
        value == 0
    }

    private fun rotateCounterclockwise(source: SampleGrid): SampleGrid = grid(source.height, source.width) { x, y ->
        val value = source.packedRgb(source.width - 1 - y, x)
        value == 0
    }

    private fun rotateHalf(source: SampleGrid): SampleGrid = grid(source.width, source.height) { x, y ->
        val value = source.packedRgb(source.width - 1 - x, source.height - 1 - y)
        value == 0
    }

    @Test fun uprightTextLinesAreConfidentAndNeedNoTurn() {
        val evidence = TextLineOrientation.detect(upright())
        assertEquals(0, evidence.turns)
        assertTrue(evidence.confident)
        assertEquals(OrientationReason.TEXT_LINES, evidence.reason)
        assertTrue(evidence.score > 0)
    }

    @Test fun clockwiseRotatedPortraitPageNeedsCounterclockwiseTurn() {
        val evidence = TextLineOrientation.detect(rotateClockwise(upright()))
        assertEquals(3, evidence.turns)
        assertTrue(evidence.confident)
        assertEquals(OrientationReason.SIDEWAYS_MARGIN, evidence.reason)
        assertTrue(evidence.marginRatio >= 1.35)
    }

    @Test fun counterclockwiseRotatedPortraitPageNeedsClockwiseTurn() {
        val evidence = TextLineOrientation.detect(rotateCounterclockwise(upright()))
        assertEquals(1, evidence.turns)
        assertTrue(evidence.confident)
        assertEquals(OrientationReason.SIDEWAYS_MARGIN, evidence.reason)
    }

    @Test fun upsideDownPageIsNeverFlippedByAGuess() {
        val evidence = TextLineOrientation.detect(rotateHalf(upright()))
        assertEquals(0, evidence.turns)
        assertTrue(evidence.confident)
        assertEquals(OrientationReason.TEXT_LINES, evidence.reason)
    }

    @Test fun upsideDownPageWithAsymmetricVerticalMarginsIsStillNeverFlipped() {
        // The top and bottom page margins are deliberately different; row projection alone still cannot prove
        // uprightness, so the conservative detector must not guess 180 degrees.
        val asymmetric = grid(width, height) { x, y ->
            val line = (y - 20) / 28
            val inLine = y in 20 until 260 && (y - 20) % 28 < 12
            val end = width - 30 - (line % 3) * 20
            inLine && x in 60 until end
        }
        val evidence = TextLineOrientation.detect(rotateHalf(asymmetric))
        assertEquals(0, evidence.turns)
        assertTrue(evidence.confident)
        assertEquals(OrientationReason.TEXT_LINES, evidence.reason)
    }

    @Test fun largerTrailingMarginOnAClockwisePageStaysUnrotated() {
        // Left-aligned LTR text with a larger right (trailing) margin. The line starts are on the left, so the
        // larger blank is not the leading margin; a quarter-turn would be a 180-degree-wrong guess.
        val evidence = TextLineOrientation.detect(rotateClockwise(upright(leftMargin = 30, rightMargin = 60)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.AMBIGUOUS, evidence.reason)
    }

    @Test fun rightAlignedTextWithALargerTrailingMarginStaysUnrotated() {
        // Right-aligned/RTL-style lines with a larger left (trailing) margin. The aligned line starts are on the
        // right, opposite the larger blank, so the direction is ambiguous without script evidence.
        val evidence = TextLineOrientation.detect(rotateClockwise(rightAligned(leftMargin = 60, rightMargin = 30)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.AMBIGUOUS, evidence.reason)
    }

    @Test fun landscapeVerticalColumnsAreRejected() {
        val columns = grid(320, 240) { x, y ->
            // Near-full-height columns distinguish vertical script from ordinary sideways text lines, which span
            // only the text width. The landscape gate requires 95% coverage.
            y in 5 until 235 && listOf(30, 80, 130, 180, 230).any { start -> x in start until start + 8 }
        }
        val evidence = TextLineOrientation.detect(columns)
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.VERTICAL_TEXT, evidence.reason)
    }

    @Test fun symmetricSidewaysMarginsRemainUnrotated() {
        val evidence = TextLineOrientation.detect(rotateClockwise(upright(leftMargin = 30, rightMargin = 30)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.AMBIGUOUS, evidence.reason)
    }

    @Test fun marginsJustAboveTheOldRatioStayUnrotated() {
        val evidence = TextLineOrientation.detect(rotateClockwise(upright(leftMargin = 30, rightMargin = 26)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.AMBIGUOUS, evidence.reason)
    }

    @Test fun blankPageAndVerticalColumnsAreNotRotated() {
        val blank = grid(width, height) { _, _ -> false }
        assertEquals(OrientationReason.NO_TEXT, TextLineOrientation.detect(blank).reason)
        assertEquals(0, TextLineOrientation.detect(blank).turns)

        val columns = grid(width, height) { x, y ->
            y in 30 until 290 && listOf(30, 70, 110, 150, 190).any { start -> x in start until start + 8 }
        }
        val evidence = TextLineOrientation.detect(columns)
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.VERTICAL_TEXT, evidence.reason)
    }

    @Test fun samplerBoundsUpscalingAndRejectsTinySources() {
        val pixels = ByteArray(100 * 80 * 3) { 0x80.toByte() }
        RgbImage(100, 80, 300, pixels).use { image ->
            val sampled = SampleGrid.fromRgb(image, 48)!!
            assertEquals(48, sampled.width)
            assertEquals(38, sampled.height)
            assertTrue(sampled.luma(0, 0) in 127..129)
            val native = SampleGrid.fromRgb(image, 512)!!
            assertEquals(100, native.width)
            assertEquals(80, native.height)
        }
        RgbImage(10, 10, 30, ByteArray(300)).use { small -> assertNull(SampleGrid.fromRgb(small, 48)) }
    }
}
