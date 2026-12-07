package app.pristinepage.core.image

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Literal arithmetic and protection fixtures for the protected GC-only candidate. */
class GcdrNetGcFieldTest {
    private fun page(width: Int, height: Int, value: Int): RgbImage {
        val pixels = ByteArray(width * height * 3)
        for (i in pixels.indices) pixels[i] = value.toByte()
        return RgbImage(width, height, width * 3, pixels)
    }

    private fun rgb(red: Int, green: Int, blue: Int): ByteArray = byteArrayOf(red.toByte(), green.toByte(), blue.toByte())

    @Test
    fun gc03ProductGainIsClippedBeforeTheSingleBlend() {
        RgbImage(1, 1, 3, rgb(100, 100, 100)).use { input ->
            GcdrNetGcField.compose(input, floatArrayOf(.5f, .5f, .5f), 1, 1, 1.0, autoProtect = false).use { output ->
                assertEquals(200, output.getUnsigned(0, 0, 0))
            }
            GcdrNetGcField.compose(input, floatArrayOf(0f, 0f, 0f), 1, 1, 1.0, autoProtect = false).use { output ->
                assertEquals(255, output.getUnsigned(0, 0, 0))
            }
            GcdrNetGcField.compose(input, floatArrayOf(.5f, .5f, .5f), 1, 1, 0.5, autoProtect = false).use { output ->
                assertEquals(150, output.getUnsigned(0, 0, 0))
            }
        }
        RgbImage(1, 1, 3, rgb(200, 200, 200)).use { input ->
            GcdrNetGcField.compose(input, floatArrayOf(.5f, .5f, .5f), 1, 1, 0.5, autoProtect = false).use { output ->
                assertEquals(228, output.getUnsigned(0, 0, 0))
            }
        }
        RgbImage(1, 1, 3, rgb(0, 0, 0)).use { input ->
            GcdrNetGcField.compose(input, floatArrayOf(.5f, .5f, .5f), 1, 1, 1.0, autoProtect = false).use { output ->
                assertEquals(0, output.getUnsigned(0, 0, 0))
            }
        }
    }

    @Test
    fun gc05LiftsTheFieldBeforeTakingItsReciprocal() {
        val lifted = GcdrNetGcField.liftField(floatArrayOf(1f, 1f, 1f, .5f, .5f, .5f), 2, 1, 3, 1)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, .75f, .75f, .75f, .5f, .5f, .5f), lifted, 1e-7f)
        val gain = 1.0 / maxOf(lifted[3].toDouble(), GcdrNetGc.MIN_DIVISOR)
        assertEquals(4.0 / 3.0, gain, 1e-12)
    }

    @Test
    fun nonFiniteOrOutOfRangeFieldIsRejected() {
        RgbImage(1, 1, 3, rgb(100, 100, 100)).use { input ->
            assertThrows(IllegalArgumentException::class.java) {
                GcdrNetGcField.compose(input, floatArrayOf(Float.NaN, 0f, 0f), 1, 1, 0.5, autoProtect = false)
            }
            assertThrows(IllegalArgumentException::class.java) {
                GcdrNetGcField.compose(input, floatArrayOf(1.1f, 0f, 0f), 1, 1, 0.5, autoProtect = false)
            }
            assertThrows(IllegalArgumentException::class.java) {
                GcdrNetGcField.compose(input, floatArrayOf(.5f, .5f), 1, 1, 0.5, autoProtect = false)
            }
        }
    }

    @Test
    fun protectionUsesTheVerticalGradientAtEachColumnNotOnlyColumnZero() {
        // Only the bottom-centre pixel is dark. At the centre, the central
        // vertical difference is 50 luma levels, so the edge term must protect
        // it; column zero has no vertical difference and must not be reused.
        val pixels = ByteArray(3 * 3 * 3) { 100.toByte() }
        for (channel in 0..2) pixels[(2 * 3 + 1) * 3 + channel] = 0
        RgbImage(3, 3, 9, pixels).use { image ->
            val guard = GcdrNetGcField.autoProtection(image)
            assertEquals(1f, guard[1 * 3 + 1])
        }
    }

    @Test
    fun halfPixelResizeMatchesLiteralThreeToTwoBytes() {
        val input = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80, 90)
        assertArrayEquals(byteArrayOf(18, 28, 38, 63, 73, 83), GcdrNetGcField.resizeRgb8(input, 3, 1, 2, 1))
    }

    @Test
    fun workingRasterMatchesGc01AndNeverUpscales() {
        assertEquals(PixelSize(512, 256), GcdrNetGc.workingSize(1000, 500))
        assertEquals(PixelSize(300, 220), GcdrNetGc.workingSize(300, 220))
        assertEquals(PixelSize(512, 384), GcdrNetGc.workingSize(960, 720))
        val pixels = ByteArray(16 * 8 * 3) { (it % 251).toByte() }
        val resized = GcdrNetGcField.resizeRgb8(pixels, 16, 8, 8, 4)
        assertEquals(8 * 4 * 3, resized.size)
        val same = GcdrNetGcField.resizeRgb8(pixels, 16, 8, 16, 8)
        assertArrayEquals(pixels, same)
    }

    @Test
    fun admissionBoundIsTheAcceptedTwentyFiveBytesPerPixelPlusThePlanningReserve() {
        assertEquals(79_608_864L, GcdrNetGc.workspaceBytes(1000, 500))
        assertEquals(64L * 1024 * 1024 + 25L, GcdrNetGc.workspaceBytes(1, 1))
        assertThrows(IllegalArgumentException::class.java) { GcdrNetGc.workspaceBytes(0, 1) }
    }

    @Test
    fun profileIdentityRejectsASilentVariantOrAssetSwap() {
        val reference = AppearanceRecipe.ProviderAppearanceV1(
            GcdrNetGc.PROVIDER_ID, GcdrNetGc.CONTRACT_VERSION, GcdrNetGc.ASSET_SHA256,
            GcdrNetGc.VARIANT_ID, GcdrNetGc.PROFILE_SHA256, GcdrNetGc.MEDIUM,
        )
        assertTrue(GcdrNetGc.supports(reference))
        assertFalse(GcdrNetGc.supports(reference.copy(variantId = "other")))
        assertFalse(GcdrNetGc.supports(reference.copy(assetSha256 = "a".repeat(64))))
        assertFalse(GcdrNetGc.supports(reference.copy(strength = GcdrNetGc.LIGHT).copy(profileSha256 = "b".repeat(64))))
    }

    @Test
    fun protectionProtectsHighBlackAndChromaButLeavesMidGrayLiftable() {
        page(20, 20, 245).use { image -> assertTrue(GcdrNetGcField.autoProtection(image).all { it == 1f }) }
        page(20, 20, 0).use { image -> assertTrue(GcdrNetGcField.autoProtection(image).all { it == 1f }) }
        RgbImage(20, 20, 60, ByteArray(20 * 20 * 3) { index -> when (index % 3) { 0 -> 200.toByte(); 1 -> 100.toByte(); else -> 100.toByte() } }).use { image ->
            assertTrue(GcdrNetGcField.autoProtection(image).all { it == 1f })
        }
        page(20, 20, 150).use { image -> assertTrue(GcdrNetGcField.autoProtection(image).all { it == 0f }) }
    }

    @Test
    fun userProtectionComposesByMaximumAndProtectsTheInkLine() {
        val pixels = ByteArray(20 * 20 * 3) { 150.toByte() }
        for (y in 8..11) for (x in 0 until 20) for (c in 0..2) pixels[(y * 20 + x) * 3 + c] = 30.toByte()
        RgbImage(20, 20, 60, pixels).use { image ->
            ProtectionMask(20, 20, FloatArray(400) { if (it == 0) 1f else 0f }).use { mask ->
                val guard = GcdrNetGcField.autoProtection(image, mask)
                assertEquals(1f, guard[0])
                assertEquals(1f, guard[8 * 20 + 5])
                assertEquals(0f, guard[4 * 20 + 5])
            }
        }
    }

    @Test
    fun stripedCompositionIsByteExactAtEveryStripBoundary() {
        // A 37x23 page exercises top, middle and bottom strips plus the 15x15
        // replicated-edge max filter. The varied pattern includes paper, a dark
        // block, a bright edge and chroma so automatic protection is non-trivial.
        val width = 37
        val height = 23
        val pixels = ByteArray(width * height * 3) { index ->
            val pixel = index / 3
            val x = pixel % width
            val y = pixel / width
            val channel = index % 3
            when {
                x in 10..20 && y in 5..9 -> 30
                x == 36 -> 245
                (x + y) % 7 == 0 -> 200 + channel * 15
                else -> (40 + (x * 7 + y * 11 + channel * 13) % 200)
            }.toByte()
        }
        val field = FloatArray(3 * 5 * 4) { index ->
            val pixel = index / 3
            val x = pixel % 5
            val y = pixel / 5
            val channel = index % 3
            (0.08 + 0.9 * ((x * 3 + y * 5 + channel * 7) % 11) / 10.0).toFloat()
        }
        RgbImage(width, height, width * 3, pixels).use { input ->
            GcdrNetGcField.compose(input, field, 5, 4, 0.5, autoProtect = true).use { full ->
                val expected = full.toPackedByteArray()
                for (rows in listOf(1, 7, 8, 22, 23, 64)) {
                    GcdrNetGcField.composeStriped(
                        input, field, 5, 4, 0.5, autoProtect = true, rowsPerStrip = rows,
                    ).use { striped ->
                        assertArrayEquals("strip rows=$rows", expected, striped.toPackedByteArray())
                    }
                }
            }
            ProtectionMask(width, height, FloatArray(width * height) { index -> if (index % 9 == 0) 1f else 0f }).use { mask ->
                GcdrNetGcField.compose(input, field, 5, 4, 0.5, mask, autoProtect = false).use { full ->
                    val expected = full.toPackedByteArray()
                    for (rows in listOf(2, 9, 64)) {
                        GcdrNetGcField.composeStriped(
                            input, field, 5, 4, 0.5, mask, autoProtect = false, rowsPerStrip = rows,
                        ).use { striped -> assertArrayEquals("masked strip rows=$rows", expected, striped.toPackedByteArray()) }
                    }
                }
            }
        }
    }

    @Test
    fun imageResizeMatchesThePackedByteArrayResizeExactly() {
        val width = 19
        val height = 13
        val pixels = ByteArray(width * height * 3) { (it * 37 + 11).toByte() }
        RgbImage(width, height, width * 3, pixels).use { input ->
            for ((outWidth, outHeight) in listOf(8 to 5, 19 to 13, 5 to 11)) {
                assertArrayEquals(
                    GcdrNetGcField.resizeRgb8(pixels, width, height, outWidth, outHeight),
                    GcdrNetGcField.resizeRgb8(input, outWidth, outHeight),
                )
            }
        }
    }

    @Test
    fun streamedAdmissionIsBelowTheNonStreamingFullRasterCharge() {
        val width = 4000
        val height = 3000
        val streamed = GcdrNetGc.streamedWorkspaceBytes(width, height)
        assertEquals(8L * width * height + 48L * 1024 * 1024, streamed)
        assertTrue(streamed < GcdrNetGc.workspaceBytes(width, height))
        assertThrows(IllegalArgumentException::class.java) { GcdrNetGc.streamedWorkspaceBytes(0, 1) }
    }

    @Test
    fun strengthZeroIsAnExactByteCopy() {
        val pixels = ByteArray(9) { (it * 17).toByte() }
        RgbImage(3, 1, 9, pixels).use { input ->
            GcdrNetGcField.compose(input, floatArrayOf(.5f, .5f, .5f), 1, 1, 0.0).use { output ->
                assertArrayEquals(pixels, output.toPackedByteArray())
            }
        }
    }
}
