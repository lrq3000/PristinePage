package app.pristinepage.data.library

import app.pristinepage.data.repository.RoomAtelierDrafts
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.sync.Mutex

/** One private database per activation number, never a lookup by title, URI, or latest visible generation. The independent lock also covers all live Room and byte borrows. */
internal class SelectedAtelierDraftNamespace(
    private val files: Path,
    private val key: (Path) -> Any? = { Files.readAttributes(it, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey() },
    private val archiveByteLimit: Long = MAX_SELECTED_ATELIER_ARCHIVE_BYTES,
    private val syncDirectory: (Path) -> Boolean,
) {
    private val owner = files.resolve("library-selected-atelier-v1")
    private val history = files.resolve("library-selected-atelier-acknowledged-v1")

    class Full : IOException("Selected Atelier private slot retention is full")
    class Busy : IOException("The Selected Atelier private draft is already in use")

    class Slot internal constructor(
        val database: Path, val bindings: SelectedAtelierDraftBindings, private val check: () -> Unit,
        private val countOtherAttempts: ((Path, ArchivedSlot?) -> Int) -> Int,
        private val checkArchiveSpace: (Long?) -> Unit,
    ) {
        val originals: Path = database.parent.resolve("store")
        fun requireCurrent() = check()
        fun otherRetainedAttempts(readClosed: (Path, ArchivedSlot?) -> Int): Int = countOtherAttempts(readClosed)
        fun requireArchiveSpace(maximumCatalogBytes: Long? = null) = checkArchiveSpace(maximumCatalogBytes)
    }

    /** A closed archive can be matched against independently read terminal publication evidence. */
    class ArchivedSlot internal constructor(
        val activation: Long,
        val hasCheckpoint: Boolean,
        val match: (issuingSeal: ByteArray, legacySeal: ByteArray?, terminal: ByteArray) -> Slot?,
    )

    suspend fun <T> use(
        activation: Long, seal: ByteArray, create: Boolean, initializeClosed: (Path) -> Unit,
        legacySeal: ByteArray? = null, block: suspend (Slot) -> T,
    ): T? {
        require(activation > 0 && seal.size in 1..MAX_SEAL_BYTES)
        require(legacySeal == null || legacySeal.size in 1..MAX_SEAL_BYTES && !legacySeal.contentEquals(seal))
        val expected = seal.copyOf()
        val legacy = legacySeal?.copyOf()
        requireDirectory(files)
        if (!create && Files.notExists(owner, NOFOLLOW_LINKS)) return null
        return locked { requireLease ->
            if (Files.notExists(owner, NOFOLLOW_LINKS)) {
                if (!create) return@locked null
                Files.createDirectory(owner)
            }
            requireDirectory(owner)
            val path = owner.resolve(slotName(activation))
            if (Files.notExists(path, NOFOLLOW_LINKS)) {
                if (!create) return@locked null
                val inventory = inventory()
                // Only history can make an active slot appear vacant after an unacknowledged rename.
                if (!Files.notExists(history, NOFOLLOW_LINKS)) forceParents()
                if (inventory() != inventory) unavailable()
                if (inventory.any { it.fileName == path.fileName }) unavailable()
                if (inventory.count { it.parent == owner } >= MAX_UNSETTLED_SLOTS) throw Full()
                Files.createDirectory(path)
                val database = path.resolve(DATABASE)
                initializeClosed(database)
                requireDatabase(database)
                FileChannel.open(database, WRITE, NOFOLLOW_LINKS).use { it.force(true) }
                // This second private name retains the same mutable SQLite file, without copying or relying on a persisted inode number.
                Files.createLink(path.resolve(DATABASE_OWNER), database)
                writeExclusive(path.resolve(OWNER_SEAL), expected)
            }
            if (!Files.notExists(path.resolve(SETTLEMENT), NOFOLLOW_LINKS)) unavailable()
            val slot = admit(path, expected, legacy, requireLease)
            FileChannel.open(path.resolve(OWNER_SEAL), WRITE, NOFOLLOW_LINKS).use { it.force(true) }
            force(path)
            forceParents()
            slot.bindings.acknowledge()
            block(slot).also { slot.bindings.requireComplete() }
        }
    }

    /** Finish only a verified private archive. A sealed slot can move from its original name only with positive proof that the exact move has not happened. */
    suspend fun archive(
        activation: Long, seal: ByteArray, terminal: ByteArray, requireAdopted: () -> Unit,
        legacySeal: ByteArray? = null, archivedOnly: Boolean = false, verifyTerminalSlot: (Slot) -> Unit,
    ): Path {
        require(activation > 0 && seal.size in 1..MAX_SEAL_BYTES && terminal.size in 1..MAX_TERMINAL_BYTES)
        val expectedSeal = seal.copyOf()
        val expectedLegacy = legacySeal?.copyOf()
        val terminalDigest = backupSha256(terminal)
        return locked { requireLease ->
            fun requireCurrent() { requireLease(); requireAdopted(); requireLease() }
            requireCurrent()
            requireDirectory(owner)
            val source = owner.resolve(slotName(activation))
            val destination = history.resolve(source.fileName)
            val hasSource = !Files.notExists(source, NOFOLLOW_LINKS)
            val hasDestination = !Files.notExists(destination, NOFOLLOW_LINKS)
            if (hasSource == hasDestination || archivedOnly && hasSource) unavailable()
            val from = if (hasSource) source else destination
            requireDirectory(from)
            // Prove ownership leaves are distinct before opening any slot file, including an archive seal or catalog that could alias a process lock.
            val before = selectedAtelierArchiveNodes(from, key)
            requireDistinctSelectedAtelierOwnershipNodes(before)
            val entries = inventory()
            if ((source in entries) != hasSource || (destination in entries) != hasDestination) unavailable()
            val slot = admit(from, expectedSeal, expectedLegacy, ::requireCurrent)
            val leaf = from.resolve(SETTLEMENT)
            val hasSeal = !Files.notExists(leaf, NOFOLLOW_LINKS)
            if (hasDestination && !hasSeal) unavailable()
            slot.bindings.acknowledge()
            verifyTerminalSlot(slot)
            if (selectedAtelierArchiveNodes(from, key) != before) unavailable()
            if (hasSource) {
                requireArchiveSpace(entries, before)
                // Close and force the whole retained directory chain before that chain can leave the active namespace.
                FileChannel.open(slot.database, WRITE, NOFOLLOW_LINKS).use { it.force(true) }
                before.entries.filter { it.value.directory }.map { from.resolve(it.key) }
                    .sortedByDescending { it.nameCount }.forEach(::force)
                requireCurrent()
                if (Files.notExists(history, NOFOLLOW_LINKS)) Files.createDirectory(history)
            }
            val archiveParents = listOf(files, owner, history)
            archiveParents.forEach(::requireDirectory)
            val parents = archiveParents.map(key)
            fun requireSameParents() {
                archiveParents.forEach(::requireDirectory)
                if (archiveParents.map(key) != parents) unavailable()
            }
            val legacy = terminalRecord(from, terminalDigest)
            val checkpoint = archiveCheckpoint(before - SETTLEMENT, parents)
            val exact = checkpoint?.let { terminalRecord(from, terminalDigest, it) }
            val record = when {
                !hasSeal -> exact ?: legacy
                exact != null && sameSeal(leaf, exact) -> exact
                hasDestination && sameSeal(leaf, legacy) -> legacy
                else -> unavailable()
            }
            forceParents()
            requireCurrent()
            requireSameParents()
            if (inventory() != entries || selectedAtelierArchiveNodes(from, key) != before) unavailable()
            val archivedNodes = if (hasSource) {
                if (hasSeal) FileChannel.open(leaf, WRITE, NOFOLLOW_LINKS).use { it.force(true) }
                else writeExclusive(leaf, record)
                force(from)
                if (!sameSeal(leaf, record)) unavailable()
                val spent = selectedAtelierArchiveNodes(from, key)
                if (spent - SETTLEMENT != before - SETTLEMENT || hasSeal && spent != before) unavailable()
                slot.requireCurrent()
                requireSameParents()
                if (!Files.notExists(destination, NOFOLLOW_LINKS)) unavailable()
                Files.move(source, destination, ATOMIC_MOVE)
                forceParents()
                spent
            } else before
            requireCurrent()
            requireSameParents()
            if (!Files.notExists(source, NOFOLLOW_LINKS) || selectedAtelierArchiveNodes(destination, key) != archivedNodes ||
                !sameSeal(destination.resolve(SETTLEMENT), record)
            ) unavailable()
            destination
        }
    }

    private suspend fun <T> locked(block: suspend (() -> Unit) -> T): T {
        requireDirectory(files)
        // Never open a second descriptor for the same advisory lock inside this process.
        if (!processLane.tryLock()) throw Busy()
        try {
            FileChannel.open(files.resolve("library-selected-atelier-v1.lock"), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                val lease = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null } ?: throw Busy()
                return lease.use {
                    block { if (!lease.isValid) unavailable() }
                }
            }
        } finally {
            processLane.unlock()
        }
    }

    private fun admit(path: Path, expected: ByteArray, legacy: ByteArray?, requireLease: () -> Unit): Slot {
        requireDirectory(path)
        val database = requireCatalogOwner(path)
        val identity = path.resolve(OWNER_SEAL)
        val admittedSeal = when {
            sameSeal(identity, expected) -> expected
            legacy != null && sameSeal(identity, legacy) -> legacy
            else -> unavailable()
        }
        val directoryKey = key(path)
        val databaseKey = key(database)
        val sealKey = key(identity)
        fun requireOwnedSlot() {
            requireLease()
            requireDirectory(path)
            requireCatalogOwner(path)
            if (key(path) != directoryKey || key(database) != databaseKey ||
                key(identity) != sealKey || !sameSeal(identity, admittedSeal)
            ) unavailable()
        }
        requireOwnedSlot()
        val bindings = SelectedAtelierDraftBindings(path, admittedSeal, admittedSeal === legacy, key, syncDirectory, ::requireOwnedSlot)
        return Slot(database, bindings, ::requireOwnedSlot,
            { readClosed -> countOtherAttempts(path, ::requireOwnedSlot, readClosed) },
            { maximumCatalogBytes ->
                requireOwnedSlot()
                requireArchiveSpace(inventory(), selectedAtelierArchiveNodes(path, key), maximumCatalogBytes)
                requireOwnedSlot()
            })
    }

    private fun countOtherAttempts(current: Path, requireCurrent: () -> Unit, readClosed: (Path, ArchivedSlot?) -> Int): Int {
        requireCurrent()
        val before = inventory()
        forceParents()
        var count = 0
        for (path in before) {
            if (path == current) continue
            requireCurrent()
            val database = requireCatalogOwner(path)
            val seal = readSeal(path.resolve(OWNER_SEAL), MAX_SEAL_BYTES)
            val directoryKey = key(path)
            val databaseKey = key(database)
            val archived = if (path.parent == history) readArchive(path) else null
            val parents = archived?.let { listOf(files, owner, history).map(key) }
            val proof = archived?.let { evidence ->
                val checkpoint = evidence.checkpoint
                // A legacy seal has no checkpoint. A changed identity-bound archive is not a trusted source for even its raw charge.
                if (checkpoint != null && archiveCheckpoint(evidence.nodes - SETTLEMENT, checkNotNull(parents)) != checkpoint) unavailable()
                val activation = path.fileName.toString().removePrefix("activation-").toLong()
                ArchivedSlot(activation, checkpoint != null) { issuingSeal, legacySeal, terminal ->
                    if (backupSha256(terminal) != evidence.terminalDigest) null
                    else admit(path, issuingSeal, legacySeal, requireCurrent)
                }
            }
            val charged = readClosed(database, proof)
            if (charged !in 0..MAX_SELECTED_ATELIER_COPIES + 1 ||
                key(path) != directoryKey || key(database) != databaseKey || requireCatalogOwner(path) != database ||
                !sameSeal(path.resolve(OWNER_SEAL), seal) ||
                (proof != null && (readArchive(path) != archived || listOf(files, owner, history).map(key) != parents))
            ) unavailable()
            count += charged
        }
        if (inventory() != before) unavailable()
        requireCurrent()
        return count
    }

    private fun requireArchiveSpace(
        entries: List<Path>, incoming: Map<String, SelectedAtelierArchiveNode>, maximumCatalogBytes: Long? = null,
    ) {
        val archives = entries.filter { it.parent == history }
        if (archives.size >= MAX_ARCHIVED_SLOTS) throw Full()
        // Account for retained bytes independently of the staging-attempt quota. Counting both catalog names is conservative.
        var remaining = archiveByteLimit - if (SETTLEMENT in incoming) 0 else MAX_TERMINAL_BYTES
        fun charge(nodes: Map<String, SelectedAtelierArchiveNode>, catalogLimit: Long? = null) {
            for ((name, node) in nodes) {
                val size = node.size ?: continue
                val reserved = if (catalogLimit != null && (name == DATABASE || name == DATABASE_OWNER)) {
                    maxOf(size, catalogLimit)
                } else size
                if (reserved > remaining) throw Full()
                remaining -= reserved
            }
        }
        charge(incoming, maximumCatalogBytes)
        archives.forEach { charge(readArchive(it).nodes) }
    }

    private fun inventory(): List<Path> {
        fun list(directory: Path, limit: Int): List<Path> {
            if (Files.notExists(directory, NOFOLLOW_LINKS)) return emptyList()
            requireDirectory(directory)
            val entries = Files.newDirectoryStream(directory).use { it.asSequence().take(limit + 1).sorted().toList() }
            if (entries.size > limit) unavailable()
            for (path in entries) {
                val name = path.fileName.toString()
                val activation = name.removePrefix("activation-").toLongOrNull()?.takeIf { it > 0 } ?: unavailable()
                if (name != slotName(activation)) unavailable()
                requireDirectory(path)
                if (directory == history) readArchive(path)
            }
            return entries
        }
        val entries = list(owner, MAX_UNSETTLED_SLOTS) + list(history, MAX_ARCHIVED_SLOTS)
        if (entries.map { it.fileName }.toSet().size != entries.size) unavailable()
        return entries
    }

    private data class ArchiveEvidence(
        val terminalDigest: String, val checkpoint: String?, val nodes: Map<String, SelectedAtelierArchiveNode>,
    )

    private fun readArchive(path: Path): ArchiveEvidence {
        // The seal itself can be an alias, so inspect this slot's ownership nodes before opening it.
        val nodes = selectedAtelierArchiveNodes(path, key)
        requireDistinctSelectedAtelierOwnershipNodes(nodes)
        val record = readSeal(path.resolve(SETTLEMENT), MAX_TERMINAL_BYTES)
        val fields = record.toString(Charsets.US_ASCII).split('\n', limit = 7)
        val digest = fields.getOrNull(3)
        val checkpoint = fields.getOrNull(4)?.takeIf { it.isNotEmpty() }
        if (digest == null || !SHA256.matches(digest) || checkpoint != null && !SHA256.matches(checkpoint) ||
            !record.contentEquals(terminalRecord(path, digest, checkpoint))
        ) unavailable()
        return ArchiveEvidence(digest, checkpoint, nodes)
    }

    private fun requireCatalogOwner(path: Path): Path {
        val database = path.resolve(DATABASE)
        val anchor = path.resolve(DATABASE_OWNER)
        requireDatabase(database)
        if (!Files.isRegularFile(anchor, NOFOLLOW_LINKS) || !Files.isSameFile(anchor, database)) unavailable()
        return database
    }

    private fun terminalRecord(path: Path, receiptDigest: String, checkpoint: String? = null): ByteArray {
        val sealDigest = backupSha256(readSeal(path.resolve(OWNER_SEAL), MAX_SEAL_BYTES))
        val version = if (checkpoint == null) 1 else 2
        val header = "pristinepage-selected-atelier-archived-v$version\n${path.fileName}\n$sealDigest\n$receiptDigest\n"
        return (header + (checkpoint?.let { "$it\n" } ?: "")).toByteArray(Charsets.US_ASCII)
    }

    private fun archiveCheckpoint(nodes: Map<String, SelectedAtelierArchiveNode>, parents: List<Any?>): String? {
        if (parents.any { it == null } || nodes.values.any { it.identity == null }) return null
        // Directory times change when the seal is created or the slot is moved. Bind their identities and all retained file metadata instead.
        val fields = parents.map { it.toString() } + nodes.toSortedMap().flatMap { (name, node) ->
            listOf(name, node.identity.toString(), node.directory.toString(), node.size.toString(), node.modified.toString())
        }
        return backupSha256(fields.joinToString("\u0000").toByteArray(Charsets.UTF_8))
    }

    private fun forceParents() {
        val parents = listOf(files, owner, history).filterNot { Files.notExists(it, NOFOLLOW_LINKS) }
        parents.forEach(::requireDirectory)
        val keys = parents.map(key)
        for (parent in parents.asReversed()) {
            force(parent)
            if (parents.map(key) != keys) unavailable()
        }
    }

    private fun force(path: Path) {
        requireDirectory(path)
        if (!syncDirectory(path)) unavailable()
    }

    private fun requireDatabase(database: Path) {
        if (!Files.isRegularFile(database, NOFOLLOW_LINKS) || Files.size(database) <= 0) {
            throw IOException("The Selected Atelier private database is missing")
        }
        for (suffix in listOf("-journal", "-wal", "-shm")) {
            val sidecar = database.resolveSibling(database.fileName.toString() + suffix)
            if (!Files.notExists(sidecar, NOFOLLOW_LINKS) && !Files.isRegularFile(sidecar, NOFOLLOW_LINKS)) {
                throw IOException("The Selected Atelier database has an unrecognized sidecar")
            }
        }
    }

    private fun requireDirectory(path: Path) {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || path.toRealPath() != path) {
            throw IOException("The Selected Atelier private directory is unavailable")
        }
    }

    private fun sameSeal(path: Path, expected: ByteArray): Boolean {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) != expected.size.toLong()) return false
        return Files.newInputStream(path, READ, NOFOLLOW_LINKS).buffered().use { input ->
            expected.all { input.read() == (it.toInt() and 255) } && input.read() == -1
        }
    }

    private fun readSeal(path: Path, limit: Int): ByteArray {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) unavailable()
        val size = Files.size(path)
        if (size !in 1..limit.toLong()) unavailable()
        return Files.newInputStream(path, READ, NOFOLLOW_LINKS).buffered().use { input ->
            val bytes = ByteArray(size.toInt())
            for (index in bytes.indices) {
                val byte = input.read()
                if (byte != 10 && byte !in 32..126) unavailable()
                bytes[index] = byte.toByte()
            }
            if (input.read() != -1) unavailable()
            bytes
        }
    }

    private companion object {
        val processLane = Mutex()
        val SHA256 = Regex("[0-9a-f]{64}")
        const val MAX_SEAL_BYTES = 512
        const val MAX_TERMINAL_BYTES = 1024
        const val MAX_UNSETTLED_SLOTS = 4
        // Match the existing Selected edit journal's committed history count; neither bound evicts evidence.
        const val MAX_ARCHIVED_SLOTS = 128
        const val DATABASE = "atelier.sqlite"
        const val DATABASE_OWNER = "atelier.sqlite.owner"
        const val OWNER_SEAL = "owner.seal"
        const val SETTLEMENT = "draft-settlement.seal"

        fun slotName(activation: Long) = "activation-$activation"
        fun unavailable(): Nothing = throw IOException("The exact Selected Atelier slot or retention inventory is unavailable")

        fun writeExclusive(path: Path, bytes: ByteArray) = FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { record ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) record.write(buffer)
            record.force(true)
        }
    }
}

internal const val MAX_SELECTED_ATELIER_COPIES = RoomAtelierDrafts.MAX_RETAINED_STAGING_COPY_ATTEMPTS
internal const val MAX_SELECTED_ATELIER_ARCHIVE_BYTES = 8L * 1024 * 1024 * 1024

internal class SelectedAtelierCopyCapacity : IOException("Selected Atelier retained copy allowance exhausted")

internal fun checkSelectedAtelierCopies(retained: Int, requested: Int) {
    require(retained >= 0 && requested >= 0)
    if (retained > MAX_SELECTED_ATELIER_COPIES - requested) throw SelectedAtelierCopyCapacity()
}
