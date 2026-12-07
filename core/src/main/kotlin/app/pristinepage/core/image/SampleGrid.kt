package app.pristinepage.core.image

/**
 * A bounded, page-independent RGB sample used by last-used automatic analysis.
 *
 * Averaging disjoint source cells avoids aliasing a single Bayer-like phase when a large preview is reduced. The grid
 * is immutable and carries no source path, page identity or lifetime; callers may retain it after closing the source.
 */
class SampleGrid internal constructor(val width: Int, val height: Int, private val pixels: IntArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "Invalid sample grid extent" }
    }

    fun packedRgb(x: Int, y: Int): Int = pixels[y * width + x]

    fun luma(x: Int, y: Int): Int {
        val value = packedRgb(x, y)
        val r = (value ushr 16) and 255
        val g = (value ushr 8) and 255
        val b = value and 255
        return (77 * r + 150 * g + 29 * b + 128) ushr 8
    }

    /**
     * Copy the axis-aligned interior of a normalized page quad. Orientation must see the paper, not a large dark
     * table surround whose projection can dominate a whole-frame analysis. A tiny or invalid crop is refused; the
     * caller can fall back to this full grid.
     */
    fun cropped(page: app.pristinepage.core.pipeline.QuadPx, inset: Double = .08): SampleGrid? {
        require(inset.isFinite() && inset in 0.0..0.40)
        val points = page.points()
        val xs = points.map { it.x * (width - 1) }
        val ys = points.map { it.y * (height - 1) }
        val minX = xs.minOrNull() ?: return null
        val maxX = xs.maxOrNull() ?: return null
        val minY = ys.minOrNull() ?: return null
        val maxY = ys.maxOrNull() ?: return null
        val dx = (maxX - minX) * inset
        val dy = (maxY - minY) * inset
        val x0 = kotlin.math.floor(minX + dx).toInt().coerceIn(0, width - 1)
        val x1 = kotlin.math.ceil(maxX - dx).toInt().coerceIn(x0, width - 1)
        val y0 = kotlin.math.floor(minY + dy).toInt().coerceIn(0, height - 1)
        val y1 = kotlin.math.ceil(maxY - dy).toInt().coerceIn(y0, height - 1)
        val cropWidth = x1 - x0 + 1
        val cropHeight = y1 - y0 + 1
        if (cropWidth < 24 || cropHeight < 24) return null
        val crop = IntArray(cropWidth * cropHeight)
        for (y in 0 until cropHeight) {
            pixels.copyInto(crop, y * cropWidth, (y0 + y) * width + x0, (y0 + y) * width + x1 + 1)
        }
        return SampleGrid(cropWidth, cropHeight, crop)
    }

    companion object {
        private const val MIN_AXIS = 24

        @JvmStatic @JvmOverloads fun fromRgb(image: RgbImage, maxEdge: Int, checkpoint: () -> Unit = {}): SampleGrid? {
            require(maxEdge >= MIN_AXIS) { "Sample long edge is too small" }
            if (image.width < MIN_AXIS || image.height < MIN_AXIS) return null
            val longEdge = maxOf(image.width, image.height)
            val scale = minOf(1.0, maxEdge.toDouble() / longEdge)
            val width = maxOf(MIN_AXIS, (image.width * scale).toInt())
            val height = maxOf(MIN_AXIS, (image.height * scale).toInt())
            // The scale is fixed by the long edge; clamping a short axis must not change the other axis beyond the
            // source extent. A tiny grid is a refused input, not an invitation to invent samples.
            if (width > image.width || height > image.height || width < MIN_AXIS || height < MIN_AXIS) return null
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                checkpoint()
                val sourceY0 = y * image.height / height
                val sourceY1 = maxOf(sourceY0 + 1, (y + 1) * image.height / height)
                for (x in 0 until width) {
                    val sourceX0 = x * image.width / width
                    val sourceX1 = maxOf(sourceX0 + 1, (x + 1) * image.width / width)
                    var r = 0L
                    var g = 0L
                    var b = 0L
                    var count = 0
                    for (sourceY in sourceY0 until sourceY1) for (sourceX in sourceX0 until sourceX1) {
                        r += image.getUnsigned(sourceX, sourceY, 0)
                        g += image.getUnsigned(sourceX, sourceY, 1)
                        b += image.getUnsigned(sourceX, sourceY, 2)
                        count++
                    }
                    fun average(sum: Long) = ((sum + count / 2) / count).toInt()
                    pixels[y * width + x] = (average(r) shl 16) or (average(g) shl 8) or average(b)
                }
            }
            return SampleGrid(width, height, pixels)
        }
    }
}
