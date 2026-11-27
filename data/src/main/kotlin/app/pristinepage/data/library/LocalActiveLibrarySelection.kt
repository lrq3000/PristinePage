package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** One private pointer in an already durable settings directory. The caller serializes access across cooperating processes and verifies the selected storage and generation independently of this record. */
internal class LocalActiveLibrarySelection(root: File, private val directorySync: DirectorySync = PlatformDirectorySync) {
    private val directory = root.absoluteFile
    private val parent = directory.toPath()
    private val pointer = parent.resolve("active-library")
    private val defaultOrigin = parent.resolve("default-origin")

    /** Null is positive absence, not permission to create a default after an earlier selection may have been lost. */
    fun readVerified(): Selection? {
        val first = readExact()
        forceDirectory()
        if (readExact() != first) throw IOException("Active library selection changed during verification")
        return first
    }

    /** Advisory read in a graph that already passed startup. It cannot acknowledge pointer durability. */
    fun observe(): Selection? = observeRecord(pointer)

    fun observeDefaultOrigin(): Selection? = observeRecord(defaultOrigin)?.also {
        if (it.location != Location.Default || it.identity.activation != 1L) invalid()
    }

    private fun observeRecord(path: Path): Selection? {
        val first = readExact(path)
        if (readExact(path) != first) throw IOException("Private library evidence changed during observation")
        return first
    }

    fun readDefaultOrigin(): Selection? {
        val first = readExact(defaultOrigin)
        forceDirectory()
        if (first != readExact(defaultOrigin) || first != null && (first.location != Location.Default || first.identity.activation != 1L)) invalid()
        return first
    }

    fun encodeDefaultOrigin(origin: Selection): ByteArray {
        if (origin.location != Location.Default || origin.identity.activation != 1L) invalid()
        return encode(origin)
    }

    /** False does not change an authoritative expected selection. A missing or different non-null predecessor must be reconciled, not treated as a refused switch. */
    fun replace(expected: Selection?, next: Selection, stageIdentity: ((Path) -> Any)? = null,
        beforeMove: () -> Unit = {}, checkpoint: () -> Unit = {},
    ): Boolean {
        val previous = readVerified()
        if (previous != expected) {
            if (expected == null) return false
            throw IOException("The expected active library selection is no longer authoritative")
        }
        if ((expected == null && next.location != Location.Default) ||
            next.identity.activation != (expected?.identity?.activation ?: 0L) + 1
        ) return false

        // Keep uncertain prepublication stages bounded; no stale stage is selection authority or implicitly deleted.
        Files.newDirectoryStream(parent, ".active-library-*.pending").use {
            if (it.asSequence().take(4).count() == 4) throw IOException("Retained active library stages need attention")
        }
        val parentIdentity = stageIdentity?.invoke(parent)
        val stage = Files.createTempFile(parent, ".active-library-", ".pending")
        val owned = stageIdentity?.invoke(stage)
        FileChannel.open(stage, WRITE, NOFOLLOW_LINKS).use { channel ->
            val bytes = ByteBuffer.wrap(encode(next))
            while (bytes.hasRemaining()) {
                if (channel.write(bytes) <= 0) throw IOException("Could not write the active library selection")
            }
            channel.force(true)
        }
        // No in-place rewrite and no copy/delete fallback. The old pointer remains until the atomic replacement.
        fun requireOwnedStage() {
            val identify = stageIdentity ?: return
            if (identify(parent) != parentIdentity || identify(stage) != owned || readExact(stage) != next ||
                identify(parent) != parentIdentity || identify(stage) != owned
            ) throw IOException("The exact unpublished Move pointer stage changed")
        }
        try {
            checkpoint()
            requireOwnedStage()
            beforeMove()
        } catch (failure: Exception) {
            if (stageIdentity != null) try {
                // The atomic move has not been invoked. Reclaim only this attempt's positively identified closed stage.
                requireOwnedStage()
                Files.delete(stage)
                forceDirectory()
                if (!Files.notExists(stage, NOFOLLOW_LINKS)) throw IOException("The refused Move pointer stage remains")
            } catch (cleanup: Exception) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            throw failure
        }
        Files.move(stage, pointer, ATOMIC_MOVE, REPLACE_EXISTING)
        if (readVerified() != next) throw IOException("Published active library selection changed")
        return true
    }

    private fun readExact(path: java.nio.file.Path = pointer): Selection? {
        if (parent.toRealPath() != parent || !Files.isDirectory(parent, NOFOLLOW_LINKS)) {
            throw IOException("Active library settings directory is unavailable")
        }
        val attributes = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (_: NoSuchFileException) { return null }
        if (!attributes.isRegularFile || attributes.size() !in 1..MAX_BYTES.toLong()) invalid()
        val data = ByteBuffer.allocate(MAX_BYTES + 1)
        FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            while (data.hasRemaining()) {
                when (channel.read(data)) {
                    -1 -> break
                    0 -> invalid()
                }
            }
        }
        val extent = data.position()
        if (extent.toLong() != attributes.size()) invalid()
        val bytes = data.array().copyOf(extent)
        val fields = bytes.toString(Charsets.US_ASCII).split('\n')
        val v2 = fields.firstOrNull() == BOUND_HEADER
        if ((v2 && fields.size != 8) || (!v2 && (fields.size != 7 || fields[0] != HEADER)) || fields.last().isNotEmpty()) invalid()
        val selection = try {
            val location = if (!v2 && fields[3] == "-" && fields[4] == "-") Location.Default
                else Location.Folder(fields[3], fields[4], if (v2) fields[5] else null)
            Selection(location, Identity(fields[1], fields[2].toLongOrNull() ?: invalid()))
        } catch (_: IllegalArgumentException) { invalid() }
        if (!bytes.contentEquals(encode(selection))) invalid()
        return selection
    }

    private fun forceDirectory() {
        if (!directorySync.sync(directory)) throw IOException("Active library selection durability is unavailable")
    }

    private fun encode(selection: Selection): ByteArray {
        val location = selection.location as? Location.Folder
        val verification = location?.verificationSha256
        val version = if (verification == null) HEADER else BOUND_HEADER
        val body = ("$version\n${selection.identity.libraryId}\n${selection.identity.activation}\n${location?.grantId ?: "-"}\n${location?.admittedGenerationId ?: "-"}\n" +
            (verification?.let { "$it\n" } ?: ""))
            .toByteArray(Charsets.US_ASCII)
        // Detect accidental corruption of valid-looking fields; this cannot establish authenticity or rule out replay of an entire prior record.
        val checksum = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it.toInt() and 255) }
        return body + "$checksum\n".toByteArray(Charsets.US_ASCII)
    }

    private fun invalid(): Nothing = throw IOException("Invalid active library selection")

    private companion object {
        const val HEADER = "pristinepage-active-library-v1"
        const val BOUND_HEADER = "pristinepage-active-library-v2"
        const val MAX_BYTES = 320 // v2 adds a 64-character digest of the exact grant and generation.
    }
}
