package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE

/** The selected write lane owns both namespaces. Earlier, unclassified attempts have no settlement authority. */
internal class LocalEmptyLibraryAttempts(
    private val scratch: Path,
    private val sync: DirectorySync,
    private val identity: (Path) -> Any,
) {
    private val active = scratch.resolve("files-empty-attempts-v2")
    private val history = scratch.resolve("files-empty-history-v2")
    private val pendingSettlement = active.resolve("settlement-unconfirmed")

    fun allocate(): Attempt {
        requireDirectory(scratch)
        for (root in listOf(active, history)) {
            if (Files.notExists(root, NOFOLLOW_LINKS)) Files.createDirectory(root)
            requireDirectory(root)
        }
        force(active, history, scratch)
        if (!Files.notExists(pendingSettlement, NOFOLLOW_LINKS)) throw IOException("An empty library settlement needs verification")
        if (full(active, 4)) throw IOException("Retained empty library attempts need verification")
        if (full(history, 128)) throw IOException("The retained empty library history needs attention")
        return Attempt(Files.createTempDirectory(active, "empty-"), identity(active), identity(history))
    }

    internal inner class Attempt(val directory: Path, private val activeNode: Any, private val historyNode: Any) {
        private val node = identity(directory)
        private val stage = directory.resolve(CATALOG)
        private var catalog: Pair<Any, LibraryObjectTransfer.ObjectId>? = null
        private var intent: ByteArray? = null
        private var intentNode: Any? = null
        private val observedSpends = mutableMapOf<String, Pair<Any, String>>()
        private var settled = false

        fun requireCurrent() {
            if (settled || identity(active) != activeNode || identity(history) != historyNode ||
                !isExactDirectory(directory, node)
            ) throw IOException("The empty library's private attempt changed")
        }

        fun pinCatalog(generation: LibraryGeneration, createdNode: Any) {
            requireCurrent()
            check(catalog == null)
            catalog = createdNode to generation.catalog
            requireCatalog(stage)
        }

        fun requirePinnedCatalog() {
            requireCurrent()
            requireCatalog(stage)
        }

        fun recordIntent(bytes: ByteArray) {
            requireCurrent()
            if (intent != null || bytes.size !in 1..8192) throw IOException("Invalid empty library intent")
            requireOnlyCatalog()
            FileChannel.open(stage, WRITE, NOFOLLOW_LINKS).use { it.force(true) }
            requireCurrent()
            requireOnlyCatalog()
            // A failed link, write or barrier does not return this live attempt to the disposable state.
            intent = bytes.copyOf()
            FileChannel.open(directory.resolve(INTENT), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                val data = ByteBuffer.wrap(checkNotNull(intent))
                while (data.hasRemaining()) if (channel.write(data) <= 0) throw IOException("Cannot write the empty-library intent")
                channel.force(true)
            }
            intentNode = identity(directory.resolve(INTENT))
            force(directory, active, scratch)
            requireCurrent()
            requireIntent(directory)
        }

        fun noteSpend(leaf: String, bytes: ByteArray) {
            requireCurrent()
            val filename = "$leaf.spent"
            val path = directory.resolve(filename)
            if (intentNode == null || !SPEND.matches(filename) || observedSpends.size >= 2 || filename in observedSpends ||
                !readBounded(path, bytes.size + 1).contentEquals(bytes)
            ) throw IOException("The empty library publication spend changed")
            observedSpends[filename] = identity(path) to backupSha256(bytes)
        }

        /** Called only after a definite space refusal, before intent or any possible provider mutation. */
        fun discardBeforeIntent() {
            requireCurrent()
            if (intent != null) throw IOException("The empty library may have started publication")
            requireOnlyCatalog()
            settle {
                requireOnlyCatalog()
                Files.delete(stage)
                Files.delete(directory)
                force(active, scratch)
            }
        }

        /** Called only after the exclusive publisher verified durability and closed every provider descriptor. */
        fun archivePublished(): Path {
            requireCurrent()
            val target = history.resolve(directory.fileName)
            val proof = publicationInventory(directory)
            force(directory, active, history, scratch)
            requireCurrent()
            if (!Files.notExists(target, NOFOLLOW_LINKS) || full(history, 128) || publicationInventory(directory) != proof) {
                throw IOException("The empty library attempt changed before archival")
            }
            settle {
                if (!Files.notExists(target, NOFOLLOW_LINKS) || publicationInventory(directory) != proof) {
                    throw IOException("The empty library attempt changed during archival")
                }
                Files.move(directory, target, ATOMIC_MOVE)
                force(active, history)
                if (!Files.notExists(directory, NOFOLLOW_LINKS) || !isExactDirectory(target, node) || publicationInventory(target) != proof) {
                    throw IOException("The empty library history could not be verified")
                }
            }
            return target
        }

        private fun settle(action: () -> Unit) {
            // Pin the unresolved status before any operation can remove an active name. A failed rename, unlink, or barrier keeps this fence.
            val proof = directory.fileName.toString().toByteArray(Charsets.US_ASCII)
            FileChannel.open(pendingSettlement, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                val bytes = ByteBuffer.wrap(proof)
                while (bytes.hasRemaining()) if (channel.write(bytes) <= 0) throw IOException("The empty library settlement could not be recorded")
                channel.force(true)
            }
            val fence = identity(pendingSettlement)
            force(active, scratch)
            requireCurrent()
            settled = true
            action()
            if (identity(active) != activeNode || identity(history) != historyNode || identity(pendingSettlement) != fence ||
                !readBounded(pendingSettlement, proof.size + 1).contentEquals(proof)
            ) throw IOException("The empty library settlement fence changed")
            Files.delete(pendingSettlement)
            force(active)
        }

        private fun requireOnlyCatalog() {
            if (leaves(directory, 2).map { it.fileName.toString() } != listOf(CATALOG)) {
                throw IOException("The empty library's private attempt contains unexplained files")
            }
            requireCatalog(stage)
        }

        private fun requireCatalog(path: Path) {
            val (expectedNode, expectedBytes) = checkNotNull(catalog)
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || identity(path) != expectedNode ||
                fingerprintClosedLibraryCatalog(path.toFile(), expectedBytes.byteCount) {} != expectedBytes ||
                identity(path) != expectedNode
            ) throw IOException("The empty library's closed catalog changed")
        }

        private fun requireIntent(root: Path) {
            val expected = checkNotNull(intent)
            val path = root.resolve(INTENT)
            val actual = readBounded(path, expected.size + 1)
            if (identity(path) != intentNode || !actual.contentEquals(expected)) throw IOException("The empty library intent changed")
        }

        private fun publicationInventory(root: Path): Map<String, Pair<Any, String>> {
            requireCatalog(root.resolve(CATALOG))
            requireIntent(root)
            val records = leaves(root, 5).filter { it.fileName.toString() !in setOf(CATALOG, INTENT) }
            // An empty root has exactly two published leaves: the catalog and its generation marker.
            if (records.size != 2) throw IOException("The empty library has incomplete publication evidence")
            val actual = records.associate { record ->
                val leaf = record.fileName.toString()
                if (!SPEND.matches(leaf) || !Files.isRegularFile(record, NOFOLLOW_LINKS) ||
                    !LocalLibraryMoveAuthorization.isCanonicalAndroidRecord(record, leaf.removeSuffix(".spent"))
                ) throw IOException("The empty library has unrecognized publication evidence")
                leaf to (identity(record) to backupSha256(readBounded(record, 513)))
            }
            if (actual != observedSpends) throw IOException("The empty library's exact publication spends changed")
            return actual
        }
    }

    private fun force(vararg directories: Path) {
        if (directories.any { !sync.sync(it.toFile()) }) throw IOException("The empty library private history is not durable")
    }

    private fun leaves(root: Path, bound: Int) = Files.newDirectoryStream(root).use { it.asSequence().take(bound).toList() }

    private fun full(root: Path, limit: Int) = leaves(root, limit).size == limit

    private fun readBounded(path: Path, limit: Int): ByteArray {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("An empty library record is not a regular file")
        val buffer = ByteBuffer.allocate(limit)
        FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            while (buffer.hasRemaining()) {
                val count = channel.read(buffer)
                if (count < 0) break
                if (count == 0) throw IOException("Could not read an empty library record")
            }
        }
        return buffer.array().copyOf(buffer.position())
    }

    private fun isExactDirectory(path: Path, node: Any) =
        Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path && identity(path) == node

    private fun requireDirectory(path: Path) {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || path.toRealPath() != path) throw IOException("Invalid private empty library root")
    }

    private companion object {
        const val CATALOG = "catalog.sqlite"
        const val INTENT = "new-library.intent"
        val SPEND = Regex("[a-f0-9]{64}\\.spent")
    }
}
