package app.pristinepage.data.library

import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes

/** Reject trailing/truncated pages and any catalog that needs a journal to interpret its committed state. SQLite performs the separate structural checks. */
internal object StandaloneCatalogHeader {
    const val SIZE = 100
    private val signature = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun requirePortable(path: Path, maximumBytes: Long) = requireClosed(path, maximumBytes, allowWalHeader = false)

    // A fully checkpointed, cleanly closed private database can retain WAL read/write format bytes in its main file.
    fun requirePrivateClone(path: Path, maximumBytes: Long) = requireClosed(path, maximumBytes, allowWalHeader = true)

    fun verify(header: ByteArray, actualBytes: Long) = verify(header, actualBytes, allowWalHeader = false)

    private fun requireClosed(path: Path, maximumBytes: Long, allowWalHeader: Boolean) {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attributes.isRegularFile || attributes.size() !in 512..maximumBytes) throw IOException("Invalid library catalog extent")
        for (suffix in listOf("-journal", "-wal", "-shm")) {
            if (!Files.notExists(path.resolveSibling(path.fileName.toString() + suffix), NOFOLLOW_LINKS)) {
                throw IOException("Library catalog sidecar is present or unavailable")
            }
        }
        val header = ByteArray(SIZE)
        DataInputStream(Files.newInputStream(path, READ, NOFOLLOW_LINKS)).use { it.readFully(header) }
        verify(header, attributes.size(), allowWalHeader)
    }

    private fun verify(header: ByteArray, actualBytes: Long, allowWalHeader: Boolean) {
        if (header.size != SIZE || !header.copyOfRange(0, signature.size).contentEquals(signature)) {
            throw IOException("Library catalog is not a standalone SQLite file")
        }
        val mode = header[18].toInt()
        if (mode != header[19].toInt() || (mode != 1 && !(allowWalHeader && mode == 2))) {
            throw IOException("Library catalog is not a standalone SQLite file")
        }
        val fields = ByteBuffer.wrap(header)
        // SQLite uses unsigned big-endian page sizes/counts, with a short value of 1 representing 64 KiB.
        val encodedPageSize = fields.getShort(16).toInt() and 0xffff
        val pageBytes = if (encodedPageSize == 1) 65536 else encodedPageSize
        val pages = fields.getInt(28).toLong() and 0xffffffffL
        if (pageBytes !in 512..65536 || Integer.bitCount(pageBytes) != 1 || pages !in 1..0xfffffffeL ||
            fields.getInt(24) != fields.getInt(92) || pageBytes.toLong() * pages != actualBytes) {
            throw IOException("Library catalog extent does not match the committed SQLite header")
        }
    }
}
