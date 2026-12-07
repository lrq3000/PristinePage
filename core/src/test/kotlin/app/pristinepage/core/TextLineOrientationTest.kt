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

    /**
     * Synthetic glyph rows with a flat baseline and a less uniform top edge. The asymmetry is what the conservative
     * 180-degree check reads; solid rectangles have identical top and bottom spreads and are deliberately ambiguous.
     */
    private fun upright(leftMargin: Int = 60, rightMargin: Int = 30): SampleGrid = grid(width, height) { x, y ->
        val line = (y - 40) / 28
        val lineTop = 40 + line * 28
        // Flat cap edge and a slightly varying baseline/descender edge, matching the device fixture's stronger
        // bottom spread. A 180 rotation reverses which side is flat.
        val baseline = lineTop + 12 + when ((x / 3) % 3) { 0 -> 0; 1 -> 1; else -> 2 }
        val start = leftMargin
        val end = width - rightMargin - (line % 3) * 20
        y in lineTop until baseline && x in start until end
    }

    /** Right-aligned lines: the right edge is the aligned line start; the left edge is the ragged end. */
    private fun rightAligned(leftMargin: Int = 60, rightMargin: Int = 30): SampleGrid = grid(width, height) { x, y ->
        val line = (y - 40) / 28
        val lineTop = 40 + line * 28
        val baseline = lineTop + 12 + when ((x / 3) % 3) { 0 -> 0; 1 -> 1; else -> 2 }
        val start = leftMargin + (line % 3) * 20
        val end = width - rightMargin
        y in lineTop until baseline && x in start until end
    }

    /** Fully justified text: both line ends are aligned, so a quarter-turn direction has no leading-side evidence. */
    private fun justified(): SampleGrid = grid(width, height) { x, y ->
        val line = (y - 40) / 28
        val lineTop = 40 + line * 28
        val baseline = lineTop + 12 + when ((x / 3) % 3) { 0 -> 0; 1 -> 1; else -> 2 }
        y in lineTop until baseline && x in 60 until width - 30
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

    @Test fun clockwiseRotatedPortraitPageIsNotTurnedWithoutScriptEvidence() {
        val evidence = TextLineOrientation.detect(rotateClockwise(upright()))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.SIDEWAYS_UNPROVEN, evidence.reason)
    }

    @Test fun counterclockwiseRotatedPortraitPageIsNotTurnedWithoutScriptEvidence() {
        val evidence = TextLineOrientation.detect(rotateCounterclockwise(upright()))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.SIDEWAYS_UNPROVEN, evidence.reason)
    }

    @Test fun upsideDownPageIsMarkedUnresolvedAndNeverFlippedByAGuess() {
        val evidence = TextLineOrientation.detect(rotateHalf(upright()))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.UPSIDE_DOWN, evidence.reason)
    }

    @Test fun upsideDownPageWithAsymmetricVerticalMarginsIsStillMarkedUnresolved() {
        // The top and bottom page margins are deliberately different; row projection alone still cannot prove
        // uprightness, so the conservative detector must not guess 180 degrees and must ask for review.
        val asymmetric = grid(width, height) { x, y ->
            val line = (y - 20) / 28
            val lineTop = 20 + line * 28
            val baseline = lineTop + 12
            val glyphTop = lineTop + when ((x / 3) % 3) { 0 -> 0; 1 -> 1; else -> 2 }
            val end = width - 30 - (line % 3) * 20
            y in glyphTop until baseline && x in 60 until end
        }
        val evidence = TextLineOrientation.detect(rotateHalf(asymmetric))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.UPSIDE_DOWN, evidence.reason)
    }

    @Test fun largerTrailingMarginOnAClockwisePageStaysUnrotated() {
        // Left-aligned LTR text with a larger right (trailing) margin. The line starts are on the left, so the
        // larger blank is not the leading margin; a quarter-turn would be a 180-degree-wrong guess.
        val evidence = TextLineOrientation.detect(rotateClockwise(upright(leftMargin = 30, rightMargin = 60)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertTrue(evidence.reason in setOf(OrientationReason.SIDEWAYS_UNPROVEN, OrientationReason.AMBIGUOUS))
    }

    @Test fun rightAlignedTextWithALargerTrailingMarginStaysUnrotated() {
        // Right-aligned/RTL-style lines with a larger left (trailing) margin. The aligned line starts are on the
        // right, opposite the larger blank, so the direction is ambiguous without script evidence.
        val evidence = TextLineOrientation.detect(rotateClockwise(rightAligned(leftMargin = 60, rightMargin = 30)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertTrue(evidence.reason in setOf(OrientationReason.SIDEWAYS_UNPROVEN, OrientationReason.AMBIGUOUS))
    }

    @Test fun horizontalRightAlignedPageIsMarkedUnresolved() {
        // A horizontal page whose lines align on the right could be ordinary right-aligned/RTL text or a 180-degree
        // rotation of a left-aligned page. Leave it unrotated and ask for review.
        val evidence = TextLineOrientation.detect(rightAligned(leftMargin = 60, rightMargin = 30))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.UPSIDE_DOWN, evidence.reason)
    }

    @Test fun upsideDownRightAlignedPageIsNotAcceptedAsUpright() {
        // A right-aligned/RTL original rotated 180 presents a stable left edge after the flip, so line-start
        // alignment alone would resolve it as upright. The vertical baseline veto must keep it unresolved.
        val evidence = TextLineOrientation.detect(rotateHalf(rightAligned(leftMargin = 60, rightMargin = 30)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.UPSIDE_DOWN, evidence.reason)
    }

    @Test fun normalRightLeadingRtlGeometryIsNeverTurned() {
        // RTL text with the larger blank on the right leading side. This is the mirror of the LTR case the old
        // direction rule accepted; line geometry alone cannot tell which script produced it.
        val evidence = TextLineOrientation.detect(rotateClockwise(rightAligned(leftMargin = 30, rightMargin = 60)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertTrue(evidence.reason in setOf(OrientationReason.SIDEWAYS_UNPROVEN, OrientationReason.AMBIGUOUS))
    }

    @Test fun fullyJustifiedSidewaysTextIsRefused() {
        val evidence = TextLineOrientation.detect(rotateClockwise(justified()))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertTrue(evidence.reason in setOf(OrientationReason.SIDEWAYS_UNPROVEN, OrientationReason.AMBIGUOUS))
    }

    @Test fun fullyJustifiedHorizontalPageIsUnresolved() {
        val evidence = TextLineOrientation.detect(justified())
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.AMBIGUOUS, evidence.reason)
    }

    @Test fun landscapeVerticalColumnsAreRejected() {
        val columns = grid(320, 240) { x, y ->
            // Near-full-height columns distinguish vertical script from ordinary sideways text lines.
            y in 5 until 235 && listOf(30, 80, 130, 180, 230).any { start -> x in start until start + 8 }
        }
        val evidence = TextLineOrientation.detect(columns)
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertEquals(OrientationReason.VERTICAL_TEXT, evidence.reason)
    }

    @Test fun normalMarginLandscapeVerticalColumnsAreRejected() {
        // Ordinary top and bottom margins leave 75% of the sample height covered by the columns. The gate must not
        // require full-bleed columns to recognize a vertical layout.
        val columns = grid(320, 240) { x, y ->
            y in 30 until 210 && listOf(40, 90, 140, 190, 240).any { start -> x in start until start + 8 }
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
        assertTrue(evidence.reason in setOf(OrientationReason.SIDEWAYS_UNPROVEN, OrientationReason.AMBIGUOUS))
    }

    @Test fun marginsJustAboveTheOldRatioStayUnrotated() {
        val evidence = TextLineOrientation.detect(rotateClockwise(upright(leftMargin = 30, rightMargin = 26)))
        assertEquals(0, evidence.turns)
        assertFalse(evidence.confident)
        assertTrue(evidence.reason in setOf(OrientationReason.SIDEWAYS_UNPROVEN, OrientationReason.AMBIGUOUS))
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
