package app.pristinepage.image.decode

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import java.io.File
import java.nio.ByteBuffer

/**
 * API 28+ source decode isolated behind its own class. `AndroidSourceInspector`
 * is instantiated during application startup on API 26/27, so the
 * `ImageDecoder` types and lambda must not appear in that class: otherwise the
 * legacy verifier resolves a missing platform class before the fallback runs.
 */
@TargetApi(28)
internal object SourceStrictDecoder {
    fun decode(
        file: File,
        projected: ByteArray?,
        header: EncodedSourceHeader,
        permit: DecodePermit,
        checkpoint: () -> Unit,
    ): Bitmap {
        val codecSource = if (projected != null) ImageDecoder.createSource(ByteBuffer.wrap(projected))
        else ImageDecoder.createSource(file)
        val bitmap = try {
            ImageDecoder.decodeBitmap(codecSource) { decoder, info, _ ->
                checkpoint()
                if (info.isAnimated || info.mimeType != header.mime) refuse(OperationErrorCode.UNSUPPORTED_FORMAT, "source_codec_format_unsupported")
                if (info.size.width != permit.size.width || info.size.height != permit.size.height) refuse(OperationErrorCode.INVALID_INPUT, "source_decode_dimension_mismatch")
                if (info.colorSpace != null && !checkNotNull(info.colorSpace).isSrgb) refuse(OperationErrorCode.UNSUPPORTED_FORMAT, "source_profile_unsupported")
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isUnpremultipliedRequired = true
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setOnPartialImageListener { false }
            }
        } catch (_: ImageDecoder.DecodeException) { refuse(OperationErrorCode.INVALID_INPUT, "incomplete_source_decode") }
        try {
            checkpoint()
            if (bitmap.width != permit.size.width || bitmap.height != permit.size.height) refuse(OperationErrorCode.INVALID_INPUT, "source_decode_dimension_mismatch")
            if (bitmap.config != Bitmap.Config.ARGB_8888 || bitmap.colorSpace?.isSrgb != true ||
                (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap())) {
                refuse(OperationErrorCode.UNSUPPORTED_FORMAT, "source_codec_color_unsupported")
            }
            return bitmap
        } catch (failure: Throwable) { bitmap.recycle(); throw failure }
    }

    private fun refuse(code: OperationErrorCode, key: String): Nothing =
        throw RepositoryFailure(OperationError(code, false, key, null))
}
