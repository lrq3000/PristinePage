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
