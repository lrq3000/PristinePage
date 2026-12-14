package app.pristinepage.image.repair

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RectPx
import java.io.InputStream
import java.io.OutputStream

object RepairComposite {
    /**
     * Compose headerless RGB8 streams already admitted by the caller. The selection is half-open.
     * The destination is staging only: an exception can leave partial bytes, never an accepted raster.
     */
    fun write(size: PixelSize, selection: RectPx, input: InputStream, patch: InputStream, output: OutputStream) {
        val right = selection.x.toLong() + selection.width
        val bottom = selection.y.toLong() + selection.height
        require(right <= size.width && bottom <= size.height) { "Repair selection is outside the raster" }
        RepairRaster.packedExtent(size) // Reject an unrepresentable full extent before obtaining scratch.
        val rowBytes = size.width.toLong() * 3
        val prefix = selection.x.toLong() * 3
        val replacement = selection.width.toLong() * 3
        val suffix = rowBytes - prefix - replacement
        val buffer = ByteArray(REPAIR_CHUNK_BYTES)

        for (row in 0 until size.height) {
            if (row < selection.y || row >= bottom) {
                transferRepairBytes(input, output, rowBytes, buffer)
            } else {
                transferRepairBytes(input, output, prefix, buffer)
                transferRepairBytes(input, null, replacement, buffer)
                transferRepairBytes(patch, output, replacement, buffer)
                transferRepairBytes(input, output, suffix, buffer)
            }
        }
        require(input.read() == -1 && patch.read() == -1) { "Unexpected bytes past Repair extent" }
    }
}
