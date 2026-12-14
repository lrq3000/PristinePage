package app.pristinepage.image.repair

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RectPx
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RepairRasterTest {
    @Test
    fun regionAtBottomRightDoesNotWriteHalo() {
        val source = ByteArray(60) { it.toByte() }
        val patch = ByteArray(12) { (100 + it).toByte() }
        val expected = source.copyOf()
        // For this 5-pixel-wide fixture the two selected row spans start at bytes 39 and 54.
        patch.copyInto(expected, destinationOffset = 39, endIndex = 6)
        patch.copyInto(expected, destinationOffset = 54, startIndex = 6)
        val output = ByteArrayOutputStream()

        RepairComposite.write(PixelSize(5, 4), RectPx(3, 2, 2, 2), source.inputStream(), patch.inputStream(), output)

        assertArrayEquals(expected, output.toByteArray())
    }

    @Test
    fun interiorSelectionPreservesBothExteriorSpans() {
        val source = ByteArray(60) { it.toByte() }
        val patch = ByteArray(12) { (100 + it).toByte() }
        val expected = byteArrayOf(
            0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14,
            15, 16, 17, 100, 101, 102, 103, 104, 105, 24, 25, 26, 27, 28, 29,
            30, 31, 32, 106, 107, 108, 109, 110, 111, 39, 40, 41, 42, 43, 44,
            45, 46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59,
        )
        val output = ByteArrayOutputStream()

        RepairComposite.write(PixelSize(5, 4), RectPx(1, 1, 2, 2), source.inputStream(), patch.inputStream(), output)

        val actual = output.toByteArray()
        assertArrayEquals("Interior repair must retain both exterior spans", expected, actual)
        // Known answer: SHA-256 of the literal byte sequence above, computed independently with Python hashlib.
        org.junit.Assert.assertEquals("092f480379fc6a8fbd513b49e3ab50a0b4875948ece5eac8644c66f1f18e31f5", sha256(actual))
    }

    @Test
    fun verifiesExactCanonicalRgb8AndBothDigests() {
        val bytes = canonicalRaster()
        val digest = sha256(bytes)
        val seal = RepairSeal(PixelSize(2, 1), 6, digest, bytes.size.toLong(), digest)

        assertTrue("The exact closed canonical raster is admitted", RepairRaster.verify(bytes.inputStream(), seal))
        assertFalse(RepairRaster.verify(bytes.inputStream(), seal.copy(pixelSha256 = "0".repeat(64))))
        assertFalse(RepairRaster.verify(bytes.inputStream(), seal.copy(fileSha256 = "0".repeat(64))))
        assertFalse(RepairRaster.verify(bytes.inputStream(), seal.copy(fileBytes = bytes.size.toLong() + 1)))
        assertFalse(RepairRaster.verify(bytes.inputStream(), seal.copy(size = PixelSize(1, 2))))
    }

    @Test
    fun truncatedFullBaseAndOverflowAreRefused() {
        val bytes = canonicalRaster()
        val digest = sha256(bytes)
        val seal = RepairSeal(PixelSize(2, 1), 6, digest, bytes.size.toLong(), digest)

        assertFalse(RepairRaster.verify(bytes.copyOf(bytes.size - 1).inputStream(), seal))
        assertFalse(RepairRaster.verify((bytes + 0.toByte()).inputStream(), seal))
        val mutated = bytes.copyOf().apply { this[lastIndex] = 9 }
        assertFalse(RepairRaster.verify(mutated.inputStream(), seal))

        val noRead = object : InputStream() {
            override fun read(): Int = error("An overflowing extent must be rejected before reading")
        }
        assertFalse(RepairRaster.verify(noRead, seal.copy(size = PixelSize(Int.MAX_VALUE, Int.MAX_VALUE))))
    }

    @Test
    fun invalidSelectionIsRefusedBeforeWriting() {
        val output = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            RepairComposite.write(PixelSize(5, 4), RectPx(4, 3, 2, 1), ByteArray(60).inputStream(), ByteArray(6).inputStream(), output)
        }
        assertArrayEquals(byteArrayOf(), output.toByteArray())
    }

    @Test
    fun rejectsPatchWithWrongByteExtent() {
        val size = PixelSize(2, 1)
        val region = RectPx(1, 0, 1, 1)
        assertThrows(EOFException::class.java) {
            RepairComposite.write(size, region, ByteArray(6).inputStream(), ByteArray(2).inputStream(), ByteArrayOutputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            RepairComposite.write(size, region, ByteArray(6).inputStream(), ByteArray(4).inputStream(), ByteArrayOutputStream())
        }
    }

    private fun canonicalRaster(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.write("pristinepage-repair-rgb8-v1".toByteArray(Charsets.US_ASCII))
            out.writeByte(0)
            out.writeInt(2)
            out.writeInt(1)
            out.writeLong(6)
            out.write(byteArrayOf(3, 2, 1, 8, 7, 6))
        }
        return bytes.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
