package app.pristinepage.image.export

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.model.OperationErrorCode
import java.io.File

/**
 * API 28+ JPEG readback isolated behind its own class. `AlbumJpeg` is loaded on
 * every supported platform, so keeping the `ImageDecoder` lambda and types out
 * of that class prevents API 26/27 verification from resolving a codec that
 * does not exist there. The object is only touched inside the API 28 branch.
 */
@TargetApi(28)
internal object AlbumJpegStrictDecoder {
    fun decode(file: File, size: PixelSize, checkpoint: () -> Unit): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { reader, info, _ ->
            checkpoint()
            if (info.isAnimated || info.mimeType != "image/jpeg" || info.size.width != size.width || info.size.height != size.height) {
                refuse(OperationErrorCode.INTEGRITY_FAILED, "export_jpeg_readback_mismatch")
            }
            reader.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            reader.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            reader.setOnPartialImageListener { false }
        }
}
