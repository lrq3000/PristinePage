package app.pristinepage.image.provider

import kotlin.math.max
import kotlin.math.min

/**
 * Pure host adapter arithmetic for the privately acquired Sdcb GCDRNet graphs.
 *
 * The publisher's exact source contract is: interleaved BGR24 (RGB input is
 * swapped here), top/left replicate padding to the next multiple of 32, float
 * normalization by 255, GC shading, corrected = clamp(input / max(shadow, 1e-6),
 * 0, 1), DR input [original, corrected] in six channels, absolute DR output,
 * crop back to the requested dimensions and round with `(int)(v * 255 + 0.5)`.
 *
 * This object is shared by the standard GC-only runtime and the debug
 * qualification harness. `corrected` and `drInput` are the source-reference
 * arithmetic; the product GC-only path composes the field through
 * `GcdrNetGcField`.
 */
internal object GcdrNetAdapter {
    const val DIVISOR_FLOOR = 1e-6f

    data class Padding(val left: Int, val top: Int, val paddedWidth: Int, val paddedHeight: Int)

    fun padding(width: Int, height: Int): Padding {
        require(width >= 1 && height >= 1) { "GCDRNet needs positive dimensions" }
        val left = (-width) and 31
        val top = (-height) and 31
        return Padding(left, top, width + left, height + top)
    }

    /** Returns planar NCHW B,G,R float32 with top/left replication, exactly as the publisher wrapper builds it. */
    fun toBgrNchw(rgb: ByteArray, width: Int, height: Int): FloatArray {
        require(rgb.size >= width * height * 3) { "RGB input is shorter than its extents" }
        val padding = padding(width, height)
        val plane = padding.paddedWidth * padding.paddedHeight
        val tensor = FloatArray(3 * plane)
        for (y in 0 until padding.paddedHeight) {
            val sourceY = max(0, y - padding.top)
            for (x in 0 until padding.paddedWidth) {
                val sourceX = min(max(0, x - padding.left), width - 1)
                val source = (sourceY * width + sourceX) * 3
                val destination = y * padding.paddedWidth + x
                tensor[destination] = (rgb[source + 2].toInt() and 0xFF) / 255f
                tensor[plane + destination] = (rgb[source + 1].toInt() and 0xFF) / 255f
                tensor[2 * plane + destination] = (rgb[source].toInt() and 0xFF) / 255f
            }
        }
        return tensor
    }

    /** Publisher stage 2: corrected = clamp(input / max(shadow, 1e-6), 0, 1). */
    fun corrected(input: FloatArray, shadow: FloatArray): FloatArray {
        require(input.size == shadow.size) { "GC input and shading extents differ" }
        return FloatArray(input.size) { index ->
            val value = input[index]
            val divisor = shadow[index]
            require(value.isFinite() && divisor.isFinite()) { "Non-finite GCDRNet tensor value" }
            min(max(value / max(divisor, DIVISOR_FLOOR), 0f), 1f)
        }
    }

    /** DR input is the original three channels followed by the three corrected channels. */
    fun drInput(original: FloatArray, corrected: FloatArray): FloatArray {
        require(original.size == corrected.size) { "DR source and corrected extents differ" }
        return original + corrected
    }

    /** Crops top/left padding, restores RGB order from B,G,R planes and applies publisher rounding. */
    fun cropToRgb(restored: FloatArray, width: Int, height: Int, padding: Padding): ByteArray {
        require(padding.paddedWidth == width + padding.left && padding.paddedHeight == height + padding.top)
        val plane = padding.paddedWidth * padding.paddedHeight
        require(restored.size == 3 * plane) { "DR output does not cover the padded extent" }
        val rgb = ByteArray(width * height * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val source = (y + padding.top) * padding.paddedWidth + (x + padding.left)
                val destination = (y * width + x) * 3
                rgb[destination] = toByte(restored[2 * plane + source])
                rgb[destination + 1] = toByte(restored[plane + source])
                rgb[destination + 2] = toByte(restored[source])
            }
        }
        return rgb
    }

    fun toByte(value: Float): Byte {
        require(value.isFinite()) { "Non-finite GCDRNet output value" }
        return (value * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
    }
}
