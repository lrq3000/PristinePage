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
    private val identity: (Path) -> String,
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
        if (!Files.notExists(pendingSettlement, NOFOLLOW_LINKS)) reconcileSettlement()
        if (full(active, 4)) throw IOException("Retained empty library attempts need verification")
        if (full(history, 128)) throw IOException("The retained empty library history needs attention")
        return Attempt(Files.createTempDirectory(active, "empty-"), identity(active), identity(history))
    }

    internal inner class Attempt(val directory: Path, private val activeNode: String, private val historyNode: String) {
        private val node = identity(directory)
        private val stage = directory.resolve(CATALOG)
        private var catalog: Pair<String, LibraryObjectTransfer.ObjectId>? = null
        private var intent: ByteArray? = null
        private var intentNode: String? = null
        private val observedSpends = mutableMapOf<String, Pair<String, String>>()
        private var settled = false

        fun requireCurrent() {
            if (settled || identity(active) != activeNode || identity(history) != historyNode ||
                !isExactDirectory(directory, node)
            ) throw IOException("The empty library's private attempt changed")
        }

        fun pinCatalog(generation: LibraryGeneration, createdNode: String) {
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
            settle(archive = false) {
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
            settle(archive = true) {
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

        private fun settle(archive: Boolean, action: () -> Unit) {
            // Pin the unresolved status before any operation can remove an active name. A failed rename, unlink, or barrier keeps this fence.
            val name = directory.fileName.toString()
            val proof = settlementRecord(name, if (archive) directory else null)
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
            finishSettlement(name, archive, fence, proof)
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

        private fun publicationInventory(root: Path): Map<String, Pair<String, String>> {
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

    /** Cold settlement observes completed work or leaves its exact unfinished attempt charged. It never moves or removes an attempt. */
    private fun reconcileSettlement() {
        val fence = identity(pendingSettlement)
        val proof = readBounded(pendingSettlement, 257)
        val fields = proof.toString(Charsets.US_ASCII).split('\n')
        if (fields.size != 5 || fields[0] != SETTLEMENT || fields[1] !in setOf(ARCHIVE, DISCARD) ||
            !ATTEMPT.matches(fields[2]) || !DIGEST.matches(fields[3]) || fields[4].isNotEmpty()
        ) throw IOException("An empty library settlement needs verification")
        val name = fields[2]
        val archive = fields[1] == ARCHIVE
        val original = active.resolve(name)
        if (Files.notExists(original, NOFOLLOW_LINKS)) {
            finishSettlement(name, archive, fence, proof)
            return
        }

        requireDirectory(original)
        val node = identity(original)
        val retained = history.resolve(name)
        fun requireUnfinishedAttempt() {
            if (!isExactDirectory(original, node) || !Files.notExists(retained, NOFOLLOW_LINKS) ||
                !settlementRecord(name, original.takeIf { archive }).contentEquals(proof)
            ) throw IOException("The unfinished empty library settlement changed")
            if (!archive && leaves(original, 2).any { it.fileName.toString() != CATALOG || !Files.isRegularFile(it, NOFOLLOW_LINKS) }) {
                throw IOException("The unfinished empty library attempt contains unexplained files")
            }
        }
        requireUnfinishedAttempt()
        force(active, history, scratch)
        requireUnfinishedAttempt()
        clearSettlement(fence, proof)
    }

    private fun finishSettlement(name: String, archive: Boolean, fence: String, proof: ByteArray) {
        force(active, history, scratch)
        val retained = history.resolve(name)
        if (!Files.notExists(active.resolve(name), NOFOLLOW_LINKS) ||
            (!archive && !Files.notExists(retained, NOFOLLOW_LINKS)) ||
            !settlementRecord(name, retained.takeIf { archive }).contentEquals(proof)
        ) throw IOException("The empty library settlement fence changed")
        clearSettlement(fence, proof)
    }

    private fun clearSettlement(fence: String, proof: ByteArray) {
        if (!readBounded(pendingSettlement, proof.size + 1).contentEquals(proof) || identity(pendingSettlement) != fence) {
            throw IOException("The empty library settlement fence changed")
        }
        Files.delete(pendingSettlement)
        force(active)
    }

    private fun settlementRecord(name: String, archived: Path?): ByteArray {
        if (!ATTEMPT.matches(name)) throw IOException("Invalid empty library attempt name")
        val mode = if (archived != null) ARCHIVE else DISCARD
        val parents = listOf(scratch, active, history)
        val roots = parents.map {
            requireDirectory(it)
            identity(it)
        }
        val seal = buildList {
            add(SETTLEMENT)
            add(mode)
            add(name)
            addAll(roots)
            if (archived != null) {
                val node = identity(archived)
                requireDirectory(archived)
                add(node)
                val inventory = leaves(archived, 5).sortedBy { it.fileName }
                val names = inventory.map { it.fileName.toString() }
                if (names.size != 4 || CATALOG !in names || INTENT !in names || names.count(SPEND::matches) != 2) {
                    throw IOException("The private empty library archive is incomplete")
                }
                for ((path, leaf) in inventory.zip(names)) {
                    val fileNode = identity(path)
                    val digest = when (leaf) {
                        CATALOG -> fingerprintClosedLibraryCatalog(path.toFile()) {}.sha256
                        INTENT -> recordDigest(path, 8192)
                        else -> recordDigest(path, 512)
                    }
                    if (identity(path) != fileNode) throw IOException("An empty library archive record changed")
                    add(leaf)
                    add(fileNode)
                    add(digest)
                }
                if (!isExactDirectory(archived, node) || leaves(archived, 5).sortedBy { it.fileName } != inventory) {
                    throw IOException("The private empty library archive changed")
                }
            }
        }
        if (parents.map(identity) != roots) throw IOException("The empty library settlement roots changed")
        val digest = backupSha256(seal.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        return "$SETTLEMENT\n$mode\n$name\n$digest\n".toByteArray(Charsets.US_ASCII)
    }

    private fun recordDigest(path: Path, cap: Int): String {
        val bytes = readBounded(path, cap + 1)
        if (bytes.size !in 1..cap) throw IOException("Invalid extent of an empty library archive record")
        return backupSha256(bytes)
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

    private fun isExactDirectory(path: Path, node: String) =
        Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path && identity(path) == node

    private fun requireDirectory(path: Path) {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || path.toRealPath() != path) throw IOException("Invalid private empty library root")
    }

    private companion object {
        const val CATALOG = "catalog.sqlite"
        const val INTENT = "new-library.intent"
        const val SETTLEMENT = "pristinepage-empty-settlement-v1"
        const val ARCHIVE = "archive"
        const val DISCARD = "discard"
        val ATTEMPT = Regex("empty-[0-9]{1,20}")
        val DIGEST = Regex("[a-f0-9]{64}")
        val SPEND = Regex("[a-f0-9]{64}\\.spent")
    }
}
