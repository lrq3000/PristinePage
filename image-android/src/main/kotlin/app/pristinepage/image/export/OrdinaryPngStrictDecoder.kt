package app.pristinepage.image.export

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import app.pristinepage.core.image.RgbImage
import app.pristinepage.data.model.OperationErrorCode
import java.io.File
import java.io.IOException

/**
 * API 28+ PNG readback isolated behind its own class. `OrdinaryPngVerifier`
 * itself is loaded on API 26/27, so every `ImageDecoder` type and lambda lives
 * here and is resolved only when the verifier's API 28 branch executes.
 */
@TargetApi(28)
internal object OrdinaryPngStrictDecoder {
    fun decode(file: File, expected: RgbImage, checkpoint: () -> Unit): Bitmap {
        var strictHeaderApplied = false
        try {
            // Same strict platform codec as import, but its container/normalization/identity policy does not prove this export.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                checkpoint()
                if (info.isAnimated || info.mimeType != "image/png") pngRefuse(OperationErrorCode.UNSUPPORTED_FORMAT, "export_png_format")
                if (info.size.width != expected.width || info.size.height != expected.height) {
                    pngRefuse(OperationErrorCode.INTEGRITY_FAILED, "export_png_dimensions")
                }
                // File source, no target size or sample size; verify dimensions again on the resulting bitmap. Header color is not encoded metadata.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isUnpremultipliedRequired = true
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setOnPartialImageListener { false }
                strictHeaderApplied = true
            }
        } catch (failure: ImageDecoder.DecodeException) {
            when (failure.error) {
                ImageDecoder.DecodeException.SOURCE_EXCEPTION ->
                    pngRefuse(OperationErrorCode.STORAGE_FAILED, "export_png_read_failed", retryable = true)
                ImageDecoder.DecodeException.SOURCE_INCOMPLETE, ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA ->
                    pngRefuse(OperationErrorCode.INTEGRITY_FAILED, if (strictHeaderApplied) "export_png_decode_data" else "export_png_decode_header_data")
                else -> pngRefuse(OperationErrorCode.PROCESSING_FAILED, "export_png_decode_failed")
            }
        } catch (_: IOException) {
            pngRefuse(OperationErrorCode.STORAGE_FAILED, "export_png_read_failed", retryable = true)
        } catch (_: IllegalArgumentException) {
            pngRefuse(OperationErrorCode.PROCESSING_FAILED, "export_png_decode_failed")
        }
    }
}
