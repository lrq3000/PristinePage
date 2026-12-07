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
    /** Radius of the accepted 15x15 automatic-protection maximum filter. */
    private const val PROTECTION_RADIUS = 7

    /**
     * @param field RGB (not BGR) values in [0,1] at [fieldWidth] x [fieldHeight].
     * @param autoProtect the product profile; fixture tests may disable it to
     *        isolate the GC-03 gain/blend arithmetic.
     */
    /**
     * Full-frame composition. Small rasters and host fixtures keep the accepted
     * path; the implementation is the same strip loop with one full-height strip,
     * so both entry points remain byte-identical.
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
    ): RgbImage = composeStriped(
        input, field, fieldWidth, fieldHeight, strength, protection, autoProtect, input.height, checkpoint,
    )

    /**
     * Strip composition for a full-resolution source. Automatic protection is a
     * 15x15 maximum filter, so each strip carries a seven-row halo on both sides;
     * the packed output, its constructor copy and the field are still full-size,
     * while luma/chroma/guard scratch is bounded by the strip height. Rows and
     * edge conditions use absolute image coordinates, so the result is byte-exact
     * against [compose] for every strip height.
     */
    fun composeStriped(
        input: RgbImage,
        field: FloatArray,
        fieldWidth: Int,
        fieldHeight: Int,
        strength: Double,
        protection: ProtectionMask? = null,
        autoProtect: Boolean = true,
        rowsPerStrip: Int = GcdrNetGc.STREAM_STRIP_ROWS,
        checkpoint: () -> Unit = {},
    ): RgbImage {
        AppearanceBuffers.preflight(input, protection)
        require(fieldWidth > 0 && fieldHeight > 0) { "GC field dimensions must be positive" }
        require(field.size.toLong() == 3L * fieldWidth * fieldHeight) { "GC field extent does not match its dimensions" }
        require(strength.isFinite() && strength in 0.0..1.0) { "GC strength must be finite in 0..1" }
        require(rowsPerStrip > 0) { "GC strip height must be positive" }
        for (value in field) require(value.isFinite() && value in 0f..1f) { "GC field must be finite in 0..1" }
        checkpoint()
        if (strength == 0.0) return AppearanceBuffers.retain(input, checkpoint)
        val width = input.width
        val height = input.height
        val output = ByteArray(3 * width * height)
        if (autoProtect) {
            val stripLimit = minOf(height, rowsPerStrip)
            // The extracted block adds the 7-row halo on both sides. Clamp once at
            // the image boundaries; all indexing below remains in absolute rows.
            val extractRows = minOf(height, stripLimit + 2 * PROTECTION_RADIUS)
            val luma = IntArray(width * extractRows)
            val maxValue = IntArray(width * extractRows)
            val minValue = IntArray(width * extractRows)
            val horizontal = IntArray(width * extractRows)
            val paper = IntArray(width * stripLimit)
            val guard = FloatArray(width * stripLimit)
            var r0 = 0
            while (r0 < height) {
                val r1 = minOf(height, r0 + rowsPerStrip)
                val extractStart = maxOf(0, r0 - PROTECTION_RADIUS)
                val extractEnd = minOf(height, r1 + PROTECTION_RADIUS)
                checkpoint()
                for (y in extractStart until extractEnd) {
                    checkpoint()
                    val scratchRow = (y - extractStart) * width
                    for (x in 0 until width) {
                        val red = input.getUnsigned(x, y, 0)
                        val green = input.getUnsigned(x, y, 1)
                        val blue = input.getUnsigned(x, y, 2)
                        luma[scratchRow + x] = Numeric.luma(red, green, blue)
                        maxValue[scratchRow + x] = maxOf(red, green, blue)
                        minValue[scratchRow + x] = minOf(red, green, blue)
                    }
                }
                // Horizontal 15-wide maximum for every extracted row. This is the
                // same replicated-edge deque as the accepted full-frame helper.
                for (y in extractStart until extractEnd) {
                    val positions = ArrayDeque<Int>()
                    val valuesInWindow = ArrayDeque<Int>()
                    val row = (y - extractStart) * width
                    for (x in -PROTECTION_RADIUS..PROTECTION_RADIUS) {
                        val value = luma[row + x.coerceIn(0, width - 1)]
                        while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) {
                            valuesInWindow.removeLast(); positions.removeLast()
                        }
                        valuesInWindow.addLast(value); positions.addLast(x)
                    }
                    for (x in 0 until width) {
                        if (x > 0) {
                            val value = luma[row + (x + PROTECTION_RADIUS).coerceAtMost(width - 1)]
                            while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) {
                                valuesInWindow.removeLast(); positions.removeLast()
                            }
                            valuesInWindow.addLast(value); positions.addLast(x + PROTECTION_RADIUS)
                            while (positions.first() < x - PROTECTION_RADIUS) {
                                positions.removeFirst(); valuesInWindow.removeFirst()
                            }
                        }
                        horizontal[row + x] = valuesInWindow.first()
                    }
                }
                // Vertical 15-wide maximum for the strip rows, with a sliding
                // window over the horizontal maxima and clamped image edges.
                for (x in 0 until width) {
                    val positions = ArrayDeque<Int>()
                    val valuesInWindow = ArrayDeque<Int>()
                    for (y in r0 - PROTECTION_RADIUS..r0 + PROTECTION_RADIUS) {
                        val abs = y.coerceIn(0, height - 1)
                        val value = horizontal[(abs - extractStart) * width + x]
                        while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) {
                            valuesInWindow.removeLast(); positions.removeLast()
                        }
                        valuesInWindow.addLast(value); positions.addLast(y)
                    }
                    for (y in r0 until r1) {
                        if (y > r0) {
                            val add = y + PROTECTION_RADIUS
                            val abs = add.coerceAtMost(height - 1)
                            val value = horizontal[(abs - extractStart) * width + x]
                            while (valuesInWindow.isNotEmpty() && valuesInWindow.last() <= value) {
                                valuesInWindow.removeLast(); positions.removeLast()
                            }
                            valuesInWindow.addLast(value); positions.addLast(add)
                            while (positions.first() < y - PROTECTION_RADIUS) {
                                positions.removeFirst(); valuesInWindow.removeFirst()
                            }
                        }
                        paper[(y - r0) * width + x] = valuesInWindow.first()
                    }
                }
                for (y in r0 until r1) {
                    val scratchRow = (y - extractStart) * width
                    val stripRow = (y - r0) * width
                    for (x in 0 until width) {
                        val index = scratchRow + x
                        val x0 = if (x == 0) 0 else x - 1
                        val x1 = if (x == width - 1) width - 1 else x + 1
                        val gx = if (x == 0) (luma[scratchRow + x1] - luma[index]).toDouble()
                            else if (x == width - 1) (luma[index] - luma[scratchRow + x0]).toDouble()
                            else (luma[scratchRow + x1] - luma[scratchRow + x0]) / 2.0
                        val above = if (y == 0) luma[index] else luma[index - width]
                        val below = if (y == height - 1) luma[index] else luma[index + width]
                        val gy = if (y == 0) (below - luma[index]).toDouble()
                            else if (y == height - 1) (luma[index] - above).toDouble()
                            else (below - above) / 2.0
                        val edge = sqrt(gx * gx + gy * gy)
                        val high = ((luma[index] - 195.0) / 45.0).coerceIn(0.0, 1.0)
                        val edgeProtection = ((edge - 4.0) / 20.0).coerceIn(0.0, 1.0)
                        val ink = ((paper[stripRow + x] - luma[index] - 35.0) / 25.0).coerceIn(0.0, 1.0)
                        val black = ((20.0 - luma[index]) / 20.0).coerceIn(0.0, 1.0)
                        val chroma = ((maxValue[index] - minValue[index] - 8.0) / 8.0).coerceIn(0.0, 1.0)
                        val automatic = maxOf(high, edgeProtection, maxOf(ink, black), chroma)
                        val requested = protection?.sample(x, y)?.toDouble() ?: 0.0
                        guard[stripRow + x] = maxOf(automatic, requested).toFloat()
                    }
                }
                composeStrip(input, field, fieldWidth, fieldHeight, strength, guard, width, r0, r1, output, checkpoint)
                r0 = r1
            }
        } else {
            var r0 = 0
            while (r0 < height) {
                val r1 = minOf(height, r0 + rowsPerStrip)
                composeStrip(input, field, fieldWidth, fieldHeight, strength, null, width, r0, r1, output, checkpoint) { x, y ->
                    protection?.sample(x, y) ?: 0f
                }
                r0 = r1
            }
        }
        checkpoint()
        return RgbImage.owned(width, height, width * 3, output)
    }

    /** One strip of the frozen gain/blend arithmetic. [userAt] is null only when the caller already built the per-strip guard. */
    private fun composeStrip(
        input: RgbImage,
        field: FloatArray,
        fieldWidth: Int,
        fieldHeight: Int,
        strength: Double,
        guard: FloatArray?,
        width: Int,
        r0: Int,
        r1: Int,
        output: ByteArray,
        checkpoint: () -> Unit,
        userAt: (Int, Int) -> Float = { _, _ -> 0f },
    ) {
        for (y in r0 until r1) {
            checkpoint()
            val stripIndex = (y - r0) * width
            for (x in 0 until width) {
                val p = guard?.get(stripIndex + x) ?: userAt(x, y)
                if (p == 1f) {
                    for (channel in 0..2) output[(y * width + x) * 3 + channel] = input.getUnsigned(x, y, channel).toByte()
                    continue
                }
                for (channel in 0..2) {
                    val original = input.getUnsigned(x, y, channel)
                    val divisor = sampleField(field, fieldWidth, fieldHeight, width, input.height, x, y, channel)
                    val gain = (1.0 / maxOf(divisor.toDouble(), GcdrNetGc.MIN_DIVISOR)).coerceIn(1.0, GcdrNetGc.MAX_GAIN)
                    val candidate = Numeric.roundByte(original.toDouble() * gain)
                    output[(y * width + x) * 3 + channel] = StageBlend.channel(original, candidate.toDouble(), strength, p).toByte()
                }
            }
        }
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

    /**
     * Same half-pixel resize without first copying the full source raster. The
     * export path uses this overload so a 12 MP source does not gain a third
     * three-channel copy before the 512 working raster is built.
     */
    fun resizeRgb8(input: RgbImage, outWidth: Int, outHeight: Int): ByteArray {
        require(outWidth > 0 && outHeight > 0)
        if (input.width == outWidth && input.height == outHeight) return input.toPackedByteArray()
        val output = ByteArray(outWidth * outHeight * 3)
        for (y in 0 until outHeight) for (x in 0 until outWidth) {
            val u = ((x + 0.5) * input.width / outWidth - 0.5).coerceIn(0.0, (input.width - 1).toDouble())
            val v = ((y + 0.5) * input.height / outHeight - 0.5).coerceIn(0.0, (input.height - 1).toDouble())
            val x0 = floor(u).toInt()
            val y0 = floor(v).toInt()
            val x1 = min(x0 + 1, input.width - 1)
            val y1 = min(y0 + 1, input.height - 1)
            val tx = u - x0
            val ty = v - y0
            for (channel in 0..2) {
                fun at(px: Int, py: Int) = input.getUnsigned(px, py, channel)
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
            for (x in 0 until width) {
                val index = y * width + x
                val x0 = if (x == 0) 0 else x - 1
                val x1 = if (x == width - 1) width - 1 else x + 1
                val gx = if (x == 0) (luma[y * width + x1] - luma[index]).toDouble()
                    else if (x == width - 1) (luma[index] - luma[y * width + x0]).toDouble()
                    else (luma[y * width + x1] - luma[y * width + x0]) / 2.0
                val above = if (y == 0) luma[index] else luma[index - width]
                val below = if (y == height - 1) luma[index] else luma[index + width]
                val gy = if (y == 0) (below - luma[index]).toDouble()
                    else if (y == height - 1) (luma[index] - above).toDouble()
                    else (below - above) / 2.0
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
