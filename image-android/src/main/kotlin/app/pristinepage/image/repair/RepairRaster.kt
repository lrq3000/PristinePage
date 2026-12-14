package app.pristinepage.image.repair

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RectPx
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest

sealed interface RepairScope {
    data object Whole : RepairScope
    data class Area(val rect: RectPx) : RepairScope
}

data class RepairSeal(
    val size: PixelSize,
    val packedBytes: Long,
    val pixelSha256: String,
    val fileBytes: Long,
    val fileSha256: String,
)

object RepairRaster {
    private val tag = "pristinepage-repair-rgb8-v1\u0000".toByteArray(Charsets.US_ASCII)

    /**
     * Authenticate the complete canonical encoded-sRGB RGB8 stream before lending any part of it.
     * The caller owns the stream. In v1 both digests cover identical bytes, but both seals must agree.
     */
    fun verify(input: InputStream, expected: RepairSeal): Boolean {
        val packed: Long
        val extent: Long
        try {
            packed = packedExtent(expected.size)
            extent = Math.addExact(packed, tag.size.toLong() + 16)
        } catch (_: ArithmeticException) {
            return false
        }
        if (expected.packedBytes != packed || expected.fileBytes != extent) return false

        val digest = MessageDigest.getInstance("SHA-256")
        val stream = DataInputStream(DigestInputStream(input, digest))
        try {
            for (byte in tag) {
                if (stream.readByte() != byte) return false
            }
            if (stream.readInt() != expected.size.width || stream.readInt() != expected.size.height ||
                stream.readLong() != packed
            ) return false
            transferRepairBytes(stream, null, packed, ByteArray(REPAIR_CHUNK_BYTES))
            if (stream.read() != -1) return false
        } catch (_: EOFException) {
            return false
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual == expected.pixelSha256 && actual == expected.fileSha256
    }

    internal fun packedExtent(size: PixelSize): Long = Math.multiplyExact(size.pixelCount, 3L)
}

internal const val REPAIR_CHUNK_BYTES = 16 * 1024

/** Transfer one bounded segment; null output consumes source bytes without retaining them. */
internal fun transferRepairBytes(input: InputStream, output: OutputStream?, count: Long, buffer: ByteArray) {
    var remaining = count
    while (remaining > 0) {
        val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
        if (read <= 0) throw EOFException("Incomplete Repair RGB8 segment")
        output?.write(buffer, 0, read)
        remaining -= read.toLong()
    }
}
