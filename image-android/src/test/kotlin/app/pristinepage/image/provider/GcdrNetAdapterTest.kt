package app.pristinepage.image.provider

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Publisher-contract fixtures for the private Sdcb GCDRNet qualification path.
 *
 * These tests cover only the host adapter arithmetic: BGR channel order, top/left
 * replicate padding to a multiple of 32, the 1e-6 divisor floor, the six-channel
 * DR concatenation, crop restoration and the publisher's round-to-nearest byte
 * conversion. No ONNX Runtime object, asset or Android device is involved.
 */
class GcdrNetAdapterTest {
    @Test
    fun paddingRoundsUpToTheNextMultipleOf32() {
        val padding = GcdrNetAdapter.padding(97, 131)
        assertEquals(31, padding.left)
        assertEquals(29, padding.top)
        assertEquals(128, padding.paddedWidth)
        assertEquals(160, padding.paddedHeight)
        assertEquals(GcdrNetAdapter.padding(128, 128), GcdrNetAdapter.padding(128, 128))
        assertEquals(0, GcdrNetAdapter.padding(128, 128).left)
        assertEquals(0, GcdrNetAdapter.padding(128, 128).top)
    }

    @Test
    fun bgrNchwUsesPublisherChannelOrderAndTopLeftReplication() {
        // 2x2 RGB page: red-ish, green-ish, blue-ish, grey.
        val rgb = byteArrayOf(
            10, 20, 30, 40, 50, 60,
            70, 80, 90, 100, 110, 120,
        )
        val tensor = GcdrNetAdapter.toBgrNchw(rgb, 2, 2)
        val padding = GcdrNetAdapter.padding(2, 2)
        assertEquals(32, padding.paddedWidth)
        assertEquals(32, padding.paddedHeight)
        fun planeAt(channel: Int, x: Int, y: Int): Float =
            tensor[channel * padding.paddedWidth * padding.paddedHeight + y * padding.paddedWidth + x]

        assertEquals(30f / 255f, planeAt(0, 0, 0), 1e-7f) // B from RGB(10,20,30)
        assertEquals(20f / 255f, planeAt(1, 0, 0), 1e-7f) // G
        assertEquals(10f / 255f, planeAt(2, 0, 0), 1e-7f) // R
        assertEquals(30f / 255f, planeAt(0, 30, 30), 1e-7f) // source (0,0)
        assertEquals(30f / 255f, planeAt(0, 0, 0), 1e-7f) // top-left replicate
        assertEquals(60f / 255f, planeAt(0, 31, 30), 1e-7f) // source (1,0)
        assertEquals(90f / 255f, planeAt(0, 30, 31), 1e-7f) // source (0,1)
        assertEquals(120f / 255f, planeAt(0, 31, 31), 1e-7f) // source (1,1)
    }

    @Test
    fun correctionUsesPublisherEpsilonAndClampsToUnitRange() {
        val input = floatArrayOf(0.5f, 0.2f, 0.0f, 0.5f, 0.5f)
        val shadow = floatArrayOf(0.25f, 1.0f, 0.0f, 0.0f, -1.0f)
        val corrected = GcdrNetAdapter.corrected(input, shadow)
        assertArrayEquals(floatArrayOf(1.0f, 0.2f, 0.0f, 1.0f, 1.0f), corrected, 1e-7f)
        assertThrows(IllegalArgumentException::class.java) {
            GcdrNetAdapter.corrected(floatArrayOf(Float.NaN), floatArrayOf(1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GcdrNetAdapter.corrected(floatArrayOf(1f), floatArrayOf(Float.POSITIVE_INFINITY))
        }
    }

    @Test
    fun sixChannelInputIsOriginalThenCorrected() {
        val original = floatArrayOf(0.1f, 0.2f, 0.3f)
        val corrected = floatArrayOf(0.4f, 0.5f, 0.6f)
        assertArrayEquals(
            floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f),
            GcdrNetAdapter.drInput(original, corrected),
            1e-7f,
        )
    }

    @Test
    fun cropRestoresRgbOrderAndPublisherRounding() {
        val padding = GcdrNetAdapter.padding(2, 2)
        val planes = FloatArray(3 * padding.paddedWidth * padding.paddedHeight)
        // One destination pixel at padded (30,30). DR planes are B,G,R.
        val index = 30 * padding.paddedWidth + 30
        planes[index] = 0.5f
        planes[padding.paddedWidth * padding.paddedHeight + index] = 0.25f
        planes[2 * padding.paddedWidth * padding.paddedHeight + index] = 1.0f
        val rgb = GcdrNetAdapter.cropToRgb(planes, 2, 2, padding)
        assertEquals(2 * 2 * 3, rgb.size)
        assertEquals(255, rgb[0].toInt() and 0xFF) // R from BGR plane 2
        assertEquals(64, rgb[1].toInt() and 0xFF) // G from 0.25
        assertEquals(128, rgb[2].toInt() and 0xFF) // B from 0.5, publisher +0.5 rounding
    }
}
