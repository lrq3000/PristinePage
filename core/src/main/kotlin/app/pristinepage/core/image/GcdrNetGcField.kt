package app.pristinepage.core.image

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.recipe.GcdrNetGc
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure source-resolution composition for the bounded protected GC-only field.
 *
 * The ORT adapter supplies a finite three-channel RGB field in working-raster
 * coordinates. This object lifts the field with the shared half-pixel rule,
 * applies the frozen per-pixel protection profile, computes the clipped candidate
 * and performs exactly one binary64 strength/protection blend. It never
 * interpolates gains, never blends twice and never substitutes a classical result.
 */
object GcdrNetGcField {
    /**
     * @param field RGB (not BGR) values in [0,1] at [fieldWidth] x [fieldHeight].
     * @param autoProtect the product profile; fixture tests may disable it to
     *        isolate the GC-03 gain/blend arithmetic.
     */
    fun compose(
        input: RgbImage,
        field: FloatArray,
        fieldWidth: Int,
        fieldHeight: Int,
        strength: Double,
        protection: ProtectionMask? = null,
        autoProtect: Boolean = true,
        checkpoint: () -> Unit = {},
    ): RgbImage {
        AppearanceBuffers.preflight(input, protection)
        require(fieldWidth > 0 && fieldHeight > 0) { "GC field dimensions must be positive" }
        require(field.size.toLong() == 3L * fieldWidth * fieldHeight) { "GC field extent does not match its dimensions" }
        require(strength.isFinite() && strength in 0.0..1.0) { "GC strength must be finite in 0..1" }
        for (value in field) require(value.isFinite() && value in 0f..1f) { "GC field must be finite in 0..1" }
        checkpoint()
        if (strength == 0.0) return AppearanceBuffers.retain(input, checkpoint)
        val guard = if (autoProtect) autoProtection(input, protection, checkpoint) else userProtection(input, protection)
        val width = input.width
        val height = input.height
        val output = ByteArray(3 * width * height)
        for (y in 0 until height) {
            checkpoint()
            for (x in 0 until width) {
                val index = y * width + x
                val p = guard[index]
                for (channel in 0..2) {
                    val original = input.getUnsigned(x, y, channel)
                    if (p == 1f) {
                        output[index * 3 + channel] = original.toByte()
                        continue
                    }
                    val divisor = sampleField(field, fieldWidth, fieldHeight, width, height, x, y, channel)
                    val gain = (1.0 / maxOf(divisor.toDouble(), GcdrNetGc.MIN_DIVISOR)).coerceIn(1.0, GcdrNetGc.MAX_GAIN)
                    val candidate = Numeric.roundByte(original.toDouble() * gain)
                    output[index * 3 + channel] = StageBlend.channel(original, candidate.toDouble(), strength, p).toByte()
                }
            }
        }
        checkpoint()
        return RgbImage(width, height, width * 3, output)
    }

    /** Shared half-pixel RGB8 resize and roundByte for the working-raster input. */
    fun resizeRgb8(input: ByteArray, width: Int, height: Int, outWidth: Int, outHeight: Int): ByteArray {
        require(width > 0 && height > 0 && outWidth > 0 && outHeight > 0)
        require(input.size >= width * height * 3) { "RGB input is shorter than its extents" }
        if (width == outWidth && height == outHeight) return input.copyOf(width * height * 3)
        val output = ByteArray(outWidth * outHeight * 3)
        for (y in 0 until outHeight) for (x in 0 until outWidth) {
            val u = ((x + 0.5) * width / outWidth - 0.5).coerceIn(0.0, (width - 1).toDouble())
            val v = ((y + 0.5) * height / outHeight - 0.5).coerceIn(0.0, (height - 1).toDouble())
            val x0 = floor(u).toInt()
            val y0 = floor(v).toInt()
            val x1 = min(x0 + 1, width - 1)
            val y1 = min(y0 + 1, height - 1)
            val tx = u - x0
            val ty = v - y0
            for (channel in 0..2) {
                fun at(px: Int, py: Int) = input[(py * width + px) * 3 + channel].toInt() and 255
                val top = at(x0, y0) * (1.0 - tx) + at(x1, y0) * tx
                val bottom = at(x0, y1) * (1.0 - tx) + at(x1, y1) * tx
                output[(y * outWidth + x) * 3 + channel] = Numeric.roundByte(top * (1.0 - ty) + bottom * ty).toByte()
            }
        }
        return output
    }

    /** Half-pixel field lift used by the product composition and the GC-05 fixture. */
    fun liftField(field: FloatArray, fieldWidth: Int, fieldHeight: Int, width: Int, height: Int): FloatArray {
        require(fieldWidth > 0 && fieldHeight > 0 && width > 0 && height > 0)
        require(field.size.toLong() == 3L * fieldWidth * fieldHeight)
        val output = FloatArray(3 * width * height)
        for (y in 0 until height) for (x in 0 until width) {
            val index = (y * width + x) * 3
            for (channel in 0..2) output[index + channel] =
                sampleField(field, fieldWidth, fieldHeight, width, height, x, y, channel)
        }
        return output
    }

    /**
     * Frozen per-pixel profile. Max-filter, high, ink, black and chroma terms are
     * combined by maximum; there is no blur. The edge gradient uses the same
     * one-sided page-edge convention as the authored study; the 15x15 max filter
     * uses replicated edges.
     */
    fun autoProtection(input: RgbImage, user: ProtectionMask? = null, checkpoint: () -> Unit = {}): FloatArray {
        AppearanceBuffers.preflight(input, user)
        val width = input.width
        val height = input.height
        val count = width * height
        val luma = IntArray(count)
        val maxValue = IntArray(count)
        val minValue = IntArray(count)
        for (y in 0 until height) {
            checkpoint()
            for (x in 0 until width) {
                val index = y * width + x
                val red = input.getUnsigned(x, y, 0)
                val green = input.getUnsigned(x, y, 1)
                val blue = input.getUnsigned(x, y, 2)
                luma[index] = Numeric.luma(red, green, blue)
                maxValue[index] = maxOf(red, green, blue)
                minValue[index] = minOf(red, green, blue)
            }
        }
        val paper = verticalMax(luma, width, height, 7, checkpoint)
        val guard = FloatArray(count)
        for (y in 0 until height) {
            checkpoint()
            val y0 = if (y == 0) 0 else (y - 1).coerceAtLeast(0)
            val y1 = if (y == height - 1) height - 1 else y + 1
            val gy = if (y == 0) (luma[y1 * width] - luma[y * width]).toDouble()
                else if (y == height - 1) (luma[y * width] - luma[y0 * width]).toDouble()
                else (luma[y1 * width] - luma[y0 * width]) / 2.0
            for (x in 0 until width) {
                val index = y * width + x
                val x0 = if (x == 0) 0 else x - 1
                val x1 = if (x == width - 1) width - 1 else x + 1
                val gx = if (x == 0) (luma[y * width + x1] - luma[index]).toDouble()
                    else if (x == width - 1) (luma[index] - luma[y * width + x0]).toDouble()
                    else (luma[y * width + x1] - luma[y * width + x0]) / 2.0
                val edge = sqrt(gx * gx + gy * gy)
                val high = ((luma[index] - 195.0) / 45.0).coerceIn(0.0, 1.0)
                val edgeProtection = ((edge - 4.0) / 20.0).coerceIn(0.0, 1.0)
                val ink = ((paper[index] - luma[index] - 35.0) / 25.0).coerceIn(0.0, 1.0)
                val black = ((20.0 - luma[index]) / 20.0).coerceIn(0.0, 1.0)
                val chroma = ((maxValue[index] - minValue[index] - 8.0) / 8.0).coerceIn(0.0, 1.0)
                val automatic = maxOf(high, edgeProtection, maxOf(ink, black), chroma)
                val requested = user?.sample(x, y)?.toDouble() ?: 0.0
                guard[index] = maxOf(automatic, requested).toFloat()
            }
        }
        checkpoint()
        return guard
    }

    private fun userProtection(input: RgbImage, user: ProtectionMask?): FloatArray {
        val width = input.width
        val height = input.height
        return FloatArray(width * height) { index -> user?.sample(index % width, index / width) ?: 0f }
    }

    private fun sampleField(field: FloatArray, fieldWidth: Int, fieldHeight: Int, width: Int, height: Int, x: Int, y: Int, channel: Int): Float {
        val u = ((x + 0.5) * fieldWidth / width - 0.5).coerceIn(0.0, (fieldWidth - 1).toDouble())
        val v = ((y + 0.5) * fieldHeight / height - 0.5).coerceIn(0.0, (fieldHeight - 1).toDouble())
        val x0 = floor(u).toInt()
        val y0 = floor(v).toInt()
        val x1 = min(x0 + 1, fieldWidth - 1)
        val y1 = min(y0 + 1, fieldHeight - 1)
        val tx = u - x0
        val ty = v - y0
        fun at(px: Int, py: Int) = field[(py * fieldWidth + px) * 3 + channel].toDouble()
        val top = at(x0, y0) * (1.0 - tx) + at(x1, y0) * tx
        val bottom = at(x0, y1) * (1.0 - tx) + at(x1, y1) * tx
        return (top * (1.0 - ty) + bottom * ty).toFloat()
    }

    private fun verticalMax(values: IntArray, width: Int, height: Int, radius: Int, checkpoint: () -> Unit): IntArray {
        val horizontal = horizontalMax(values, width, height, radius, checkpoint)
        val out = IntArray(values.size)
        val positions = ArrayDeque<Int>()
        val valuesInWindow = ArrayDeque<Int>()
        for (x in 0 until width) {
            checkpoint()
            positions.clear(); valuesInWindow.clear()
            for (y in -radius..radius) {
                val value = horizontal[y.coerceIn(0, height - 1) * width + x]
                while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) { valuesInWindow.removeLast(); positions.removeLast() }
                valuesInWindow.addLast(value); positions.addLast(y)
            }
            for (y in 0 until height) {
                if (y > 0) {
                    val value = horizontal[(y + radius).coerceAtMost(height - 1) * width + x]
                    while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) { valuesInWindow.removeLast(); positions.removeLast() }
                    valuesInWindow.addLast(value); positions.addLast(y + radius)
                    while (positions.first() < y - radius) { positions.removeFirst(); valuesInWindow.removeFirst() }
                }
                out[y * width + x] = valuesInWindow.first()
            }
        }
        return out
    }

    private fun horizontalMax(values: IntArray, width: Int, height: Int, radius: Int, checkpoint: () -> Unit): IntArray {
        val out = IntArray(values.size)
        val positions = ArrayDeque<Int>()
        val valuesInWindow = ArrayDeque<Int>()
        for (y in 0 until height) {
            checkpoint()
            positions.clear(); valuesInWindow.clear()
            for (x in -radius..radius) {
                val value = values[y * width + x.coerceIn(0, width - 1)]
                while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) { valuesInWindow.removeLast(); positions.removeLast() }
                valuesInWindow.addLast(value); positions.addLast(x)
            }
            for (x in 0 until width) {
                if (x > 0) {
                    val value = values[y * width + (x + radius).coerceAtMost(width - 1)]
                    while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) { valuesInWindow.removeLast(); positions.removeLast() }
                    valuesInWindow.addLast(value); positions.addLast(x + radius)
                    while (positions.first() < x - radius) { positions.removeFirst(); valuesInWindow.removeFirst() }
                }
                out[y * width + x] = valuesInWindow.first()
            }
        }
        return out
    }
}
