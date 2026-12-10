package app.pristinepage.image.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.image.RgbImage
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Focused API 26/27 controls for the BitmapFactory readback branch. The
 * API 28+ ImageDecoder oracle remains in OrdinaryPngExportTest.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26, maxSdkVersion = 27)
class LegacyPngReadbackTest {
    private val directory by lazy {
        Files.createTempDirectory(
            InstrumentationRegistry.getInstrumentation().targetContext.filesDir.toPath(),
            "legacy-png-readback-",
        ).toFile()
    }

    @Test fun writerVerifierRoundTripsExactOpaqueSrgbThroughBitmapFactory() {
        val width = 80
        val height = 60
        val bytes = ByteArray(width * height * 3)
        for (y in 0 until height) for (x in 0 until width) {
            val at = (y * width + x) * 3
            bytes[at] = (x * 3).toByte()
            bytes[at + 1] = (y * 4).toByte()
            bytes[at + 2] = ((x + y) * 2).toByte()
        }
        val budget = ImageAllocationBudget(32L * 1024 * 1024)
        val file = File(directory, "page-${System.nanoTime()}.png")
        RgbImage(width, height, width * 3, bytes).use { rendered ->
            file.outputStream().use { OrdinaryPngWriter(budget).write(rendered, it, {}) }
            val decoded = decodeOpaque(file, width, height)
            try {
                assertEquals(255, Color.alpha(decoded.getPixel(width / 2, height / 2)))
                assertEquals(Color.rgb(rendered.getUnsigned(width / 2, height / 2, 0),
                    rendered.getUnsigned(width / 2, height / 2, 1),
                    rendered.getUnsigned(width / 2, height / 2, 2)), decoded.getPixel(width / 2, height / 2))
            } finally { decoded.recycle() }
            OrdinaryPngVerifier(budget).verifyClosed(file, rendered, 1_048_576, {})
            assertEquals(0L, budget.usedBytes)
        }
        file.delete()
    }

    @Test fun rgbaPngWithRealTransparencyIsRefused() {
        val file = File(directory, "alpha-${System.nanoTime()}.png")
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.argb(128, 10, 20, 30))
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        val expected = RgbImage(8, 8, 8 * 3, ByteArray(8 * 8 * 3) { 0x55 }).also { rendered ->
            val failure = assertThrows(RepositoryFailure::class.java) {
                OrdinaryPngVerifier(ImageAllocationBudget(8L * 1024 * 1024))
                    .verifyClosed(file, rendered, 1_048_576, {})
            }
            assertEquals(OperationErrorCode.UNSUPPORTED_FORMAT, failure.error.code)
            assertEquals("export_png_alpha", failure.error.safeMessageKey)
        }
        expected.close()
        file.delete()
    }

    private fun decodeOpaque(file: File, width: Int, height: Int): Bitmap {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inPremultiplied = false
        }
        val bitmap = checkNotNull(BitmapFactory.decodeFile(file.path, options))
        assertEquals(width, bitmap.width)
        assertEquals(height, bitmap.height)
        return bitmap
    }
}
