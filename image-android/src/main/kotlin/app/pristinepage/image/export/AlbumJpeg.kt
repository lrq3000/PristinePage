package app.pristinepage.image.export

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.model.*
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.decode.SourceContainer
import java.io.File
import java.io.OutputStream
import kotlin.math.abs

/** No source metadata enters the pixels-only writer. Verify encoded sampling, complete decode and bounded lossy fidelity separately. */
internal interface AlbumJpegCodec {
    val readbackSupported: Boolean
    fun write(image: RgbImage, output: OutputStream, settings: JpegSettings, checkpoint: () -> Unit)
    fun verify(file: File, image: RgbImage, settings: JpegSettings, checkpoint: () -> Unit)
}

internal class AlbumJpeg(
    private val budget: ImageAllocationBudget,
    private val sdkLevel: () -> Int = { Build.VERSION.SDK_INT },
) : AlbumJpegCodec {
    // API 26/27 have the same platform JPEG writer but no ImageDecoder. The
    // legacy readback uses BitmapFactory with a full-file decode and the same
    // bounded lossy-fidelity comparison; API 28+ keeps the strict decoder.
    override val readbackSupported: Boolean get() = sdkLevel() >= 26

    override fun write(image: RgbImage, output: OutputStream, settings: JpegSettings, checkpoint: () -> Unit) {
        require(AlbumJpegQuality.supports(settings))
        budget.reserve(pngNativeBytes(image)).use {
            val bitmap = albumBitmap(image, checkpoint)
            try {
                val normalized = PlatformJpegStream(output)
                var failure: Exception? = null
                val sink = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        failure?.let { throw it }
                        try { checkpoint(); normalized.write(b, off, len) }
                        catch (error: Exception) { failure = error; throw error }
                    }
                }
                val encoded = try { bitmap.compress(Bitmap.CompressFormat.JPEG, settings.quality, sink) }
                    finally { failure?.let { throw it } }
                checkpoint()
                if (!encoded) refuse(OperationErrorCode.PROCESSING_FAILED, "export_jpeg_encode")
                normalized.finish()
            } finally { bitmap.recycle() }
        }
    }

    override fun verify(file: File, image: RgbImage, settings: JpegSettings, checkpoint: () -> Unit) {
        require(AlbumJpegQuality.supports(settings))
        if (!readbackSupported) refuse(OperationErrorCode.UNSUPPORTED_VERSION, "export_jpeg_readback_api")
        budget.reserve(pngNativeBytes(image, file.length())).use {
            val size = PixelSize(image.width, image.height)
            try { SourceContainer.verifyExportJpeg(file, size, settings.expectedSampling, checkpoint) }
            catch (failure: RepositoryFailure) {
                if (failure.error.code == OperationErrorCode.UNSUPPORTED_FORMAT || failure.error.code == OperationErrorCode.INVALID_INPUT) {
                    refuse(OperationErrorCode.INTEGRITY_FAILED, "export_jpeg_encoder_output")
                }
                throw failure
            }
            val decoded = decode(file, size, checkpoint)
            try {
                require(decoded.width == size.width && decoded.height == size.height)
                require(if (sdkLevel() >= 28) decoded.colorSpace?.isSrgb == true else decoded.colorSpace?.isSrgb != false)
                val row = IntArray(size.width)
                var delta = 0L
                for (y in 0 until size.height) {
                    checkpoint()
                    decoded.getPixels(row, 0, size.width, 0, y, size.width, 1)
                    for (x in row.indices) {
                        require(row[x] ushr 24 == 255)
                        for (channel in 0..2) {
                            delta += abs(((row[x] shr (16 - 8 * channel)) and 255) - image.getUnsigned(x, y, channel))
                        }
                    }
                }
                // Gross loss/substitution guard, not release-level edge/fidelity acceptance for lossy output.
                if (delta > 20L * 3 * size.width * size.height) refuse(OperationErrorCode.INTEGRITY_FAILED, "export_jpeg_pixel_mismatch")
            } finally { decoded.recycle() }
        }
    }

    private fun decode(file: File, size: PixelSize, checkpoint: () -> Unit): Bitmap =
        if (sdkLevel() >= 28) AlbumJpegStrictDecoder.decode(file, size, checkpoint) else decodeLegacy(file, size, checkpoint)

    @TargetApi(26)
    private fun decodeLegacy(file: File, size: PixelSize, checkpoint: () -> Unit): Bitmap {
        checkpoint()
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inPremultiplied = false
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val bitmap = try { BitmapFactory.decodeFile(file.path, options) }
        catch (_: IllegalArgumentException) { refuse(OperationErrorCode.INTEGRITY_FAILED, "export_jpeg_readback_mismatch") }
            ?: refuse(OperationErrorCode.INTEGRITY_FAILED, "export_jpeg_readback_mismatch")
        try {
            checkpoint()
            if (bitmap.width != size.width || bitmap.height != size.height ||
                bitmap.config != Bitmap.Config.ARGB_8888) {
                refuse(OperationErrorCode.INTEGRITY_FAILED, "export_jpeg_readback_mismatch")
            }
            bitmap.density = Bitmap.DENSITY_NONE
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

}

internal fun albumBitmap(image: RgbImage, checkpoint: () -> Unit): Bitmap {
    val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
    try {
        val row = IntArray(image.width)
        bitmap.density = Bitmap.DENSITY_NONE
        for (y in 0 until image.height) {
            checkpoint()
            for (x in row.indices) row[x] = opaqueArgb(image, x, y)
            bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        return bitmap
    } catch (failure: Throwable) {
        bitmap.recycle()
        throw failure
    }
}

internal fun refuse(code: OperationErrorCode, key: String): Nothing =
    throw RepositoryFailure(OperationError(code, false, key, null))
