package app.pristinepage.core.orientation

import app.pristinepage.core.image.SampleGrid
import kotlin.math.max
import kotlin.math.sqrt

enum class OrientationReason { TEXT_LINES, NO_TEXT, AMBIGUOUS, VERTICAL_TEXT, SIDEWAYS_UNPROVEN, UPSIDE_DOWN }

/** Best-effort evidence, not a calibrated orientation probability. A non-confident result always leaves the page at zero turns. */
data class OrientationEvidence(
    val turns: Int,
    val confident: Boolean,
    val reason: OrientationReason,
    val score: Double,
    val marginRatio: Double,
) {
    init { require(turns in 0..3) }
}

/**
 * Compact text-line evidence for pages whose EXIF orientation has already been applied by the decoder.
 *
 * The detector only asks whether the dominant repeated dark bands look like horizontal text lines. It never guesses
 * 180 degrees: a wrong 180-degree rotation is worse than leaving the page for the user. A horizontal page can still be
 * checked for which line edge is aligned: a right-aligned page may be an upside-down left-aligned page, but it may also
 * be ordinary right-to-left or right-aligned text. That evidence is therefore used only to ask for review, never to
 * flip the page.
 *
 * A quarter-turn is never applied. Text-line geometry cannot prove whether the aligned line-start edge is the left
 * leading edge of left-to-right text or the right leading edge of right-to-left text. The same evidence therefore fits
 * both a correct 90-degree correction and its 180-degree-wrong opposite. Refusing the turn and asking for review is the
 * only truthful outcome without a script/OSD model or an explicit language hint. Landscape vertical columns are
 * rejected before any sideways proposal is considered.
 */
object TextLineOrientation {
    @JvmStatic @JvmOverloads fun detect(grid: SampleGrid, checkpoint: () -> Unit = {}): OrientationEvidence {
        val ink = inkMask(grid, checkpoint) ?: return OrientationEvidence(0, false, OrientationReason.NO_TEXT, 0.0, 1.0)
        val upright = candidate(grid, ink, sideways = false, checkpoint)
        // A page that is still portrait after the candidate rotation is far more likely to be upright vertical text
        // than a sideways-scanned page. Only a landscape sample is eligible for a quarter-turn.
        val sidewaysAllowed = grid.width >= grid.height * 1.05
        // Vertical script on a landscape page is a column layout, not a sideways horizontal page. Reject it before
        // the sideways candidate can turn the columns into regular bands. The coverage threshold is intentionally
        // below a full-bleed layout so ordinary page margins still count as a column layout.
        if (sidewaysAllowed && sidewaysColumnLike(grid, ink, checkpoint, requiredCoverage = 0.60)) {
            return OrientationEvidence(0, false, OrientationReason.VERTICAL_TEXT, 0.0, 1.0)
        }
        val sideways = if (sidewaysAllowed) candidate(grid, ink, sideways = true, checkpoint) else null
        // A plausible sideways candidate is never turned. Comparing its score with the upright candidate would only
        // hide the uncertainty behind a ratio; any of these pages needs script evidence before a quarter-turn.
        if (sideways != null) {
            return OrientationEvidence(0, false, OrientationReason.SIDEWAYS_UNPROVEN, sideways.score, 0.0)
        }
        if (upright == null) {
            val reason = if (sidewaysColumnLike(grid, ink, checkpoint)) OrientationReason.VERTICAL_TEXT else OrientationReason.NO_TEXT
            return OrientationEvidence(0, false, reason, 0.0, 1.0)
        }
        // A 180-degree turn preserves horizontal text lines but swaps the line-start edge from left to right. That is
        // usable evidence for the common left-aligned page: a right-aligned horizontal page may be an upside-down
        // left-aligned page, or a right-aligned/RTL page. It is not proof, so a right-aligned page is unresolved and
        // never flipped. Justified/centered pages have no aligned side and are unresolved as well.
        val alignment = alignmentSide(grid, ink, upright, checkpoint)
        if (alignment == AlignmentSide.RIGHT) {
            return OrientationEvidence(0, false, OrientationReason.UPSIDE_DOWN, upright.score, 1.0)
        }
        if (alignment == AlignmentSide.UNKNOWN) {
            return OrientationEvidence(0, false, OrientationReason.AMBIGUOUS, upright.score, 1.0)
        }
        // A left-aligned page is necessary but not sufficient: a right-aligned/RTL page rotated 180 also presents a
        // stable left edge. The vertical baseline is the independent veto. The resolved result needs both the left
        // alignment and bottom-heavy evidence; a top-heavy page is the mirror 180 case and stays unresolved. Weak
        // vertical evidence is also unresolved rather than a confident upright claim.
        return when (verticalBaselineSide(grid, ink, upright, checkpoint)) {
            BaselineSide.BOTTOM -> OrientationEvidence(0, true, OrientationReason.TEXT_LINES, upright.score, 1.0)
            BaselineSide.TOP -> OrientationEvidence(0, false, OrientationReason.UPSIDE_DOWN, upright.score, 1.0)
            BaselineSide.UNKNOWN -> OrientationEvidence(0, false, OrientationReason.AMBIGUOUS, upright.score, 1.0)
        }
    }

    private data class Candidate(
        val sideways: Boolean,
        val score: Double,
        val bands: List<IntArray>,
    )

    private enum class AlignmentSide { LEFT, RIGHT, UNKNOWN }

    private enum class BaselineSide { BOTTOM, TOP, UNKNOWN }

    /**
     * Compare the vertical spread of the first and last ink row inside each band. On the synthetic and device pages,
     * the baseline/descender side has the larger spread; the cap/x-height side is flatter. A 180 rotation moves that
     * evidence to the opposite side. This is a veto, not an uprightness proof: a page with no descenders or weak
     * evidence returns UNKNOWN and is left unresolved.
     */
    private fun verticalBaselineSide(
        grid: SampleGrid,
        ink: BooleanArray,
        candidate: Candidate,
        checkpoint: () -> Unit,
    ): BaselineSide {
        val spreads = candidate.bands.mapNotNull { band -> bandSpread(grid, ink, band, checkpoint) }
        if (spreads.size < 3) return BaselineSide.UNKNOWN
        val top = spreads.map { it.first }.sorted()[spreads.size / 2]
        val bottom = spreads.map { it.second }.sorted()[spreads.size / 2]
        val larger = maxOf(top, bottom)
        val smaller = minOf(top, bottom)
        // A perfectly flat side is strong evidence, so zero is allowed; a weak larger spread or a small absolute
        // difference is not. The ratio is only meaningful when the smaller spread is positive.
        if (larger < 0.5 || larger - smaller < 0.35) return BaselineSide.UNKNOWN
        if (smaller > 0.0 && larger < smaller * 1.15) return BaselineSide.UNKNOWN
        return if (bottom > top) BaselineSide.BOTTOM else BaselineSide.TOP
    }

    /** Population standard deviations of the first and last ink row in every occupied column of one band. */
    private fun bandSpread(
        grid: SampleGrid,
        ink: BooleanArray,
        band: IntArray,
        checkpoint: () -> Unit,
    ): Pair<Double, Double>? {
        val top = band[0]
        val bottom = band[1]
        if (bottom - top + 1 < 2) return null
        var count = 0
        var topSum = 0.0
        var topSquares = 0.0
        var bottomSum = 0.0
        var bottomSquares = 0.0
        for (x in 0 until grid.width) {
            if (x % 32 == 0) checkpoint()
            var first = -1
            var last = -1
            for (y in top..bottom) {
                if (ink[y * grid.width + x]) {
                    if (first < 0) first = y
                    last = y
                }
            }
            if (first < 0) continue
            val firstOffset = (first - top).toDouble()
            val lastOffset = (last - top).toDouble()
            count++
            topSum += firstOffset
            topSquares += firstOffset * firstOffset
            bottomSum += lastOffset
            bottomSquares += lastOffset * lastOffset
        }
        if (count < max(20, grid.width / 5)) return null
        checkpoint()
        fun deviation(sum: Double, squares: Double): Double {
            val mean = sum / count
            return sqrt((squares / count) - mean * mean).coerceAtLeast(0.0)
        }
        return deviation(topSum, topSquares) to deviation(bottomSum, bottomSquares)
    }

    /**
     * Compare the spread of the left and right band ends. The common left-aligned page has a stable left edge and a
     * ragged right edge; a 180-degree rotation swaps those. A right-aligned page is deliberately unresolved because it
     * could also be ordinary RTL or an LTR page aligned on the right. Justified and centered pages have no decisive
     * side. The interquartile range resists one indented paragraph or one short line.
     *
     * The bands have already passed the line-like and spacing checks. This is evidence, not an orientation proof.
     */
    private fun alignmentSide(
        grid: SampleGrid,
        ink: BooleanArray,
        candidate: Candidate,
        checkpoint: () -> Unit,
    ): AlignmentSide {
        val starts = ArrayList<Int>(candidate.bands.size)
        val ends = ArrayList<Int>(candidate.bands.size)
        for (band in candidate.bands) {
            var low = Int.MAX_VALUE
            var high = -1
            for (y in band[0]..band[1]) {
                for (x in 0 until grid.width) {
                    if (ink[y * grid.width + x]) {
                        if (x < low) low = x
                        if (x > high) high = x
                    }
                }
                checkpoint()
            }
            if (low != Int.MAX_VALUE && high >= low) {
                starts += low
                ends += high
            }
        }
        if (starts.size < 3) return AlignmentSide.UNKNOWN
        val startSpread = interquartileRange(starts)
        val endSpread = interquartileRange(ends)
        return when {
            startSpread + 2 <= endSpread * 0.75 -> AlignmentSide.LEFT
            endSpread + 2 <= startSpread * 0.75 -> AlignmentSide.RIGHT
            else -> AlignmentSide.UNKNOWN
        }
    }

    private fun interquartileRange(values: List<Int>): Int {
        val sorted = values.sorted()
        val low = sorted[(sorted.size - 1) / 4]
        val high = sorted[(sorted.size - 1) * 3 / 4]
        return high - low
    }

    private fun candidate(grid: SampleGrid, ink: BooleanArray, sideways: Boolean, checkpoint: () -> Unit): Candidate? {
        val rows = if (sideways) grid.width else grid.height
        val counts = IntArray(rows)
        val minX = IntArray(rows) { Int.MAX_VALUE }
        val maxX = IntArray(rows) { -1 }
        for (y in 0 until grid.height) {
            checkpoint()
            for (x in 0 until grid.width) {
                if (!ink[y * grid.width + x]) continue
                val row = if (sideways) x else y
                val column = if (sideways) grid.height - 1 - y else x
                counts[row]++
                if (column < minX[row]) minX[row] = column
                if (column > maxX[row]) maxX[row] = column
            }
        }
        val maximum = counts.maxOrNull() ?: return null
        if (maximum < 2) return null
        val threshold = max(1, maximum / 4)
        val bands = ArrayList<IntArray>()
        var start = -1
        var last = -1
        for (row in 0 until rows) {
            if (counts[row] >= threshold) {
                if (start < 0) start = row
                last = row
            } else if (start >= 0) {
                bands += intArrayOf(start, last)
                start = -1
            }
        }
        if (start >= 0) bands += intArrayOf(start, last)
        if (bands.isEmpty()) return null
        val aspects = bands.mapNotNull { band ->
            val from = band[0]
            val to = band[1]
            var low = Int.MAX_VALUE
            var high = -1
            for (row in from..to) {
                if (minX[row] < low) low = minX[row]
                if (maxX[row] > high) high = maxX[row]
            }
            if (low == Int.MAX_VALUE || high < low) null else {
                (high - low + 1).toDouble() / (to - from + 1)
            }
        }.sorted()
        if (aspects.isEmpty()) return null
        val medianAspect = aspects[aspects.size / 2]
        // Real text lines repeat at a consistent spacing. A sideways page can also produce many thin row bands
        // through tall vertical glyphs, but their spacing is irregular; rejecting that case prevents a false upright
        // result without relying on a model or OCR.
        if (bands.size < 3) return null
        val centers = bands.map { (it[0] + it[1]) / 2.0 }
        val gaps = centers.zipWithNext { a, b -> b - a }
        val meanGap = gaps.average()
        if (!meanGap.isFinite() || meanGap <= 0.0) return null
        val spacingCv = sqrt(gaps.sumOf { (it - meanGap) * (it - meanGap) } / gaps.size) / meanGap
        if (spacingCv > 0.20) return null
        val lineLike = medianAspect >= 1.8
        if (!lineLike) return null
        val first = bands.first()[0]
        val end = bands.last()[1]
        // A broad ink block can satisfy the aspect ratio without repeated lines. Requiring more than one band, or one
        // band that spans less than the full candidate height, keeps single photographs from becoming "sideways text".
        if (bands.size == 1 && (end - first + 1) >= rows * 9 / 10) return null
        return Candidate(sideways, medianAspect, bands)
    }

    /**
     * Columns that are tall and narrow are vertical script or a column layout, not a page to rotate. The landscape
     * early check uses a normal page margin, not only a full-bleed column, so a page with ordinary top and bottom
     * margins is still rejected. The edge strips are ignored so the page border cannot masquerade as two columns.
     */
    private fun sidewaysColumnLike(
        grid: SampleGrid,
        ink: BooleanArray,
        checkpoint: () -> Unit,
        requiredCoverage: Double = 0.60,
    ): Boolean {
        val left = grid.width / 20
        val right = grid.width - 1 - grid.width / 20
        if (right <= left) return false
        val counts = IntArray(right - left + 1)
        var low = 0
        var high = 0
        for (y in 0 until grid.height) {
            checkpoint()
            for (x in 0 until grid.width) if (ink[y * grid.width + x]) {
                if (x < left || x > right) continue
                val index = x - left
                counts[index]++
                if (counts[index] == 1) low++
                high = max(high, counts[index])
            }
        }
        // At least three separated columns keep a single dark rule from becoming "vertical text"; the upper bound
        // rejects a solid dark rectangle whose every interior column is occupied.
        return low >= 3 && low <= (right - left + 1) * 2 / 5 && high >= grid.height * requiredCoverage
    }

    private fun inkMask(grid: SampleGrid, checkpoint: () -> Unit): BooleanArray? {
        val histogram = IntArray(256)
        for (y in 0 until grid.height) {
            checkpoint()
            for (x in 0 until grid.width) histogram[grid.luma(x, y)]++
        }
        val total = grid.width.toLong() * grid.height
        val threshold = otsu(histogram, total) ?: return null
        var dark = 0L
        for (value in 0..threshold) dark += histogram[value]
        val inkIsDark = dark <= total - dark
        if (minOf(dark, total - dark) < 32) return null
        if (minOf(dark, total - dark) > total * 45 / 100) return null
        val ink = BooleanArray(grid.width * grid.height)
        for (y in 0 until grid.height) {
            checkpoint()
            for (x in 0 until grid.width) {
                val value = grid.luma(x, y)
                ink[y * grid.width + x] = if (inkIsDark) value <= threshold else value > threshold
            }
        }
        return ink
    }

    private fun otsu(histogram: IntArray, total: Long): Int? {
        var sum = 0.0
        for (value in histogram.indices) sum += value.toDouble() * histogram[value]
        var backgroundWeight = 0.0
        var backgroundSum = 0.0
        var best = -1.0
        var threshold = -1
        for (value in histogram.indices) {
            backgroundWeight += histogram[value]
            if (backgroundWeight == 0.0) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0.0) break
            backgroundSum += value.toDouble() * histogram[value]
            val backgroundMean = backgroundSum / backgroundWeight
            val foregroundMean = (sum - backgroundSum) / foregroundWeight
            val between = backgroundWeight * foregroundWeight * (backgroundMean - foregroundMean) * (backgroundMean - foregroundMean)
            if (between > best) {
                best = between
                threshold = value
            }
        }
        return threshold.takeIf { it in 0..254 }
    }
}
