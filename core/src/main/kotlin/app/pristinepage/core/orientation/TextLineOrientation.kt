package app.pristinepage.core.orientation

import app.pristinepage.core.image.SampleGrid
import kotlin.math.max

enum class OrientationReason { TEXT_LINES, SIDEWAYS_MARGIN, NO_TEXT, AMBIGUOUS, VERTICAL_TEXT }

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
 * 180 degrees: row projection is symmetric under that flip, and a wrong 180-degree rotation is worse than leaving the
 * page for the user. A sideways result additionally requires a clearly larger leading blank margin, which is the
 * line-start margin in the corrected frame. Without that evidence the page stays unrotated.
 */
object TextLineOrientation {
    @JvmStatic @JvmOverloads fun detect(grid: SampleGrid, checkpoint: () -> Unit = {}): OrientationEvidence {
        val ink = inkMask(grid, checkpoint) ?: return OrientationEvidence(0, false, OrientationReason.NO_TEXT, 0.0, 1.0)
        val upright = candidate(grid, ink, sideways = false, checkpoint)
        // A page that is still portrait after the candidate rotation is far more likely to be upright vertical text
        // than a sideways-scanned page. Only a landscape sample is eligible for a quarter-turn.
        val sidewaysAllowed = grid.width >= grid.height * 1.05
        val sideways = if (sidewaysAllowed) candidate(grid, ink, sideways = true, checkpoint) else null
        val chosen = when {
            upright == null && sideways == null -> {
                val reason = if (sidewaysColumnLike(grid, ink, checkpoint)) OrientationReason.VERTICAL_TEXT else OrientationReason.NO_TEXT
                return OrientationEvidence(0, false, reason, 0.0, 1.0)
            }
            upright != null && sideways == null -> upright
            upright == null && sideways != null -> sideways
            upright != null && sideways != null -> when {
                upright.score >= sideways.score * 1.10 -> upright
                sideways.score >= upright.score * 1.10 -> sideways
                else -> return OrientationEvidence(0, false, OrientationReason.AMBIGUOUS, max(upright.score, sideways.score), 1.0)
            }
            else -> return OrientationEvidence(0, false, OrientationReason.AMBIGUOUS, 0.0, 1.0)
        }
        if (!chosen.sideways) return OrientationEvidence(0, true, OrientationReason.TEXT_LINES, chosen.score, 1.0)
        val direction = sidewaysDirection(grid, ink, checkpoint)
            ?: return OrientationEvidence(0, false, OrientationReason.AMBIGUOUS, chosen.score, 1.0)
        return OrientationEvidence(direction.first, true, OrientationReason.SIDEWAYS_MARGIN, chosen.score, direction.second)
    }

    private data class Candidate(val sideways: Boolean, val score: Double)

    /**
     * The corrected column order is the source row order (one turn uses it directly, the other reverses it). The
     * larger leading blank row is treated as the line-start margin; without a clear difference no turn is applied.
     */
    private fun sidewaysDirection(grid: SampleGrid, ink: BooleanArray, checkpoint: () -> Unit): Pair<Int, Double>? {
        val counts = IntArray(grid.height)
        for (y in 0 until grid.height) {
            checkpoint()
            for (x in 0 until grid.width) if (ink[y * grid.width + x]) counts[y]++
        }
        val maximum = counts.maxOrNull() ?: return null
        if (maximum < 2) return null
        val threshold = max(1, maximum / 4)
        val first = counts.indexOfFirst { it >= threshold }
        val last = counts.indexOfLast { it >= threshold }
        if (first < 0 || last < first) return null
        val topBlank = first
        val bottomBlank = counts.size - 1 - last
        val larger = max(topBlank, bottomBlank).toDouble()
        val smaller = minOf(topBlank, bottomBlank).toDouble()
        val ratio = if (smaller <= 0.0) larger.coerceAtLeast(1.0) else larger / smaller
        // Require a materially larger margin, not a few noisy rows: a wrong quarter-turn is worse than none.
        if (larger < 4.0 || ratio < 1.35) return null
        // A larger top blank becomes the left margin after a counterclockwise turn; otherwise the clockwise turn is
        // the only candidate that keeps the line-start margin on the left.
        return (if (topBlank > bottomBlank) 3 else 1) to ratio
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
            if (low == Int.MAX_VALUE || high < low) null else (high - low + 1).toDouble() / (to - from + 1)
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
        val spacingCv = kotlin.math.sqrt(gaps.sumOf { (it - meanGap) * (it - meanGap) } / gaps.size) / meanGap
        if (spacingCv > 0.20) return null
        val lineLike = medianAspect >= 1.8
        if (!lineLike) return null
        val first = bands.first()[0]
        val end = bands.last()[1]
        // A broad ink block can satisfy the aspect ratio without repeated lines. Requiring more than one band, or one
        // band that spans less than the full candidate height, keeps single photographs from becoming "sideways text".
        if (bands.size == 1 && (end - first + 1) >= rows * 9 / 10) return null
        return Candidate(sideways, medianAspect)
    }

    /** Sideways columns that are tall and narrow are vertical script or a column layout, not a page to rotate. */
    private fun sidewaysColumnLike(grid: SampleGrid, ink: BooleanArray, checkpoint: () -> Unit): Boolean {
        val rows = grid.width
        val counts = IntArray(rows)
        var low = 0
        var high = 0
        for (y in 0 until grid.height) {
            checkpoint()
            for (x in 0 until grid.width) if (ink[y * grid.width + x]) {
                counts[x]++
                if (counts[x] == 1) low++
                high = max(high, counts[x])
            }
        }
        return low >= 2 && high >= grid.height * 3 / 4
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
