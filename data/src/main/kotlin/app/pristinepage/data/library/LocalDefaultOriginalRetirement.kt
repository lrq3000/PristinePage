package app.pristinepage.data.library

import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.model.requireOpaqueId
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE

/** Consumes live, separately confirmed authority for one exact Default original. A reopened record is evidence only and cannot mint a writer. */
internal class LocalDefaultOriginalRetirement(
    private val files: Path,
    private val sync: DirectorySync,
    private val identity: (Path) -> Any,
    private val describeOriginal: (Path) -> Node,
    private val openOriginal: (Path) -> HeldOriginal,
) {
    data class Node(val identity: Any, val bytes: Long, val links: Long)

    interface HeldOriginal : Closeable {
        fun describe(): Node
        fun openFromStart(): InputStream
    }

    data class Binding(
        val operation: String, val moveAcknowledgmentSha256: String, val adoptedVerificationSha256: String,
        val blob: String, val payload: LibraryObjectTransfer.ObjectId,
    ) {
        init {
            requireOpaqueId(operation)
            requireSha256(moveAcknowledgmentSha256)
            requireSha256(adoptedVerificationSha256)
            requireOpaqueId(blob)
            require(payload.byteCount in 1..104_857_600)
        }

        fun intent(): ByteArray =
            "pristinepage-default-retirement-intent-v1\n$operation\n$moveAcknowledgmentSha256\n$adoptedVerificationSha256\n$blob\n${payload.byteCount}\n${payload.sha256}\n"
                .toByteArray(Charsets.US_ASCII)

        fun completion(): ByteArray =
            "pristinepage-default-retirement-complete-v1\n${backupSha256(intent())}\n".toByteArray(Charsets.US_ASCII)
    }

    /**
     * The caller has closed the issuing graph and proved that its exact source holds no independent pins. It keeps the active Selected pointer and the independently reopened, physically separate destination under live checks and returns read-only destination streams. Private namespace writers must honor the lease through both unlinks.
     */
    fun reclaim(binding: Binding, lease: SelectedLibraryWriteLease, requireCurrent: () -> Unit,
        requireDestination: () -> Unit = {}, openDestination: () -> InputStream,
    ) {
        lease.requireCurrent(files)
        requireDefaultNotRetired(files)
        val store = files.resolve("store")
        val original = SourceFiles(store.toFile()).finalFile(binding.blob).toPath()
        val parents = listOf(files, store, store.resolve("sources"), original.parent)
        val parentKeys = parents.map(::directoryIdentity)
        openOriginal(original).use { held ->
            reclaimHeld(binding, held, original, lease, requireCurrent, requireDestination, openDestination) {
                if (parents.map(::directoryIdentity) != parentKeys) unavailable()
            }
        }
    }

    private fun reclaimHeld(
        binding: Binding, held: HeldOriginal, original: Path, lease: SelectedLibraryWriteLease,
        requireCurrent: () -> Unit, requireDestination: () -> Unit, openDestination: () -> InputStream, requireParents: () -> Unit,
    ) {
        val retirement = files.resolve(DEFAULT_LIBRARY_RETIREMENT)
        val custody = retirement.resolve("original.owner")
        val intent = retirement.resolve("retirement.intent")
        val completion = retirement.resolve("retirement.complete")
        val source = held.describe()
        val intentBytes = binding.intent()

        fun checkpoint() {
            lease.requireCurrent(files)
            requireCurrent()
        }
        fun requireOriginal(path: Path, links: Long) {
            requireParents()
            val expected = source.copy(links = links)
            if (path.toRealPath() != path || describeOriginal(path) != expected || held.describe() != expected) unavailable()
        }
        fun compare() {
            checkpoint()
            held.openFromStart().use { privateBytes ->
                openDestination().use { copiedBytes ->
                    compareExactLibraryObjects(privateBytes, copiedBytes, binding.payload) { lease.requireCurrent(files) }
                }
            }
            checkpoint()
            // The checkpoint can call the provider. The object itself must still be bound after those calls.
            requireDestination()
        }

        if (source.bytes != binding.payload.byteCount) unavailable()
        requireOriginal(original, 1)
        compare()
        requireOriginal(original, 1)

        // Force the private fence before any original name can disappear. A failed barrier retains the fence and all surviving bytes.
        requireDefaultNotRetired(files)
        Files.createDirectory(retirement)
        val retirementKey = directoryIdentity(retirement)
        val intentKey = writeRecord(intent, intentBytes)
        force(retirement)
        force(files)
        fun requireRetirement() {
            requireParents()
            if (directoryIdentity(retirement) != retirementKey) unavailable()
            requireRecord(intent, intentBytes, intentKey)
        }
        fun requireUnfinished() {
            requireRetirement()
            if (!Files.notExists(completion, NOFOLLOW_LINKS)) unavailable()
        }
        fun requireUnlinked() {
            if (!Files.notExists(original, NOFOLLOW_LINKS) || !Files.notExists(custody, NOFOLLOW_LINKS) ||
                held.describe() != source.copy(links = 0)
            ) unavailable()
        }
        requireUnfinished()
        requireOriginal(original, 1)
        Files.createLink(custody, original)
        force(retirement)

        compare()
        requireUnfinished()
        requireOriginal(original, 2)
        requireOriginal(custody, 2)
        if (!Files.isSameFile(original, custody)) unavailable()
        Files.delete(original)
        force(original.parent)
        if (!Files.notExists(original, NOFOLLOW_LINKS)) unavailable()

        // Only the live owner may unlink the sole custody name. On interruption, leave a surviving custody link for readback.
        compare()
        requireUnfinished()
        if (!Files.notExists(original, NOFOLLOW_LINKS)) unavailable()
        requireOriginal(custody, 1)
        Files.delete(custody)
        force(retirement)
        requireUnfinished()
        requireUnlinked()
        val completeBytes = binding.completion()
        val completeKey = writeRecord(completion, completeBytes)
        force(retirement)
        checkpoint()
        requireRetirement()
        requireRecord(completion, completeBytes, completeKey)
        requireUnlinked()
    }

    private fun writeRecord(path: Path, bytes: ByteArray): Any {
        val key = FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { file ->
            val key = regularIdentity(path)
            val record = ByteBuffer.wrap(bytes)
            while (record.hasRemaining()) if (file.write(record) <= 0) unavailable()
            file.force(true)
            key
        }
        requireRecord(path, bytes, key)
        return key
    }

    private fun requireRecord(path: Path, bytes: ByteArray, expected: Any) {
        if (regularIdentity(path) != expected) unavailable()
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use {
            for (byte in bytes) if (it.read() != (byte.toInt() and 255)) unavailable()
            if (it.read() != -1) unavailable()
        }
        if (regularIdentity(path) != expected) unavailable()
    }

    private fun directoryIdentity(path: Path): Any {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || path.toRealPath() != path) unavailable()
        return identity(path)
    }

    private fun regularIdentity(path: Path): Any {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || path.toRealPath() != path) unavailable()
        return identity(path)
    }

    private fun force(path: Path) {
        if (!sync.sync(path.toFile())) throw IOException("The old Default library could not be durably retired")
    }

    private fun unavailable(): Nothing = throw IOException("The old Default original could not be verified for retirement")

    companion object {
        /** A terminal record still needs positive absence of both names; cold readback never unlinks or renews consent. */
        fun recordedRemoved(files: Path, sync: DirectorySync = PlatformDirectorySync): Boolean {
            val retirement = files.resolve(DEFAULT_LIBRARY_RETIREMENT)
            if (!Files.isDirectory(retirement, NOFOLLOW_LINKS) || retirement.toRealPath() != retirement) return false
            val intent = readRecord(retirement.resolve("retirement.intent"), 384)
            val lines = intent.toString(Charsets.US_ASCII).split('\n')
            if (lines.size != 8) return false
            val binding = Binding(lines[1], lines[2], lines[3], lines[4],
                LibraryObjectTransfer.ObjectId(lines[6], lines[5].toLongOrNull() ?: return false))
            val complete = retirement.resolve("retirement.complete")
            val expectedCompletion = binding.completion()
            if (!intent.contentEquals(binding.intent()) || !readRecord(complete, 128).contentEquals(expectedCompletion)) return false
            val store = files.resolve("store")
            val originals = store.resolve("sources").resolve(binding.blob)
            if (!Files.isDirectory(originals, NOFOLLOW_LINKS) || originals.toRealPath() != originals) return false
            val original = SourceFiles(store.toFile()).finalFile(binding.blob).toPath()
            val custody = retirement.resolve("original.owner")
            if (!Files.notExists(original, NOFOLLOW_LINKS) || !Files.notExists(custody, NOFOLLOW_LINKS)) return false
            val intentPath = retirement.resolve("retirement.intent")
            if (!forceRecordedBytes(intentPath, intent) || !forceRecordedBytes(complete, expectedCompletion) ||
                !sync.sync(originals.toFile()) || !sync.sync(retirement.toFile()) || !sync.sync(files.toFile())
            ) return false
            return retirement.toRealPath() == retirement && originals.toRealPath() == originals &&
                readRecord(retirement.resolve("retirement.intent"), 384).contentEquals(intent) &&
                readRecord(complete, 128).contentEquals(expectedCompletion) &&
                Files.notExists(original, NOFOLLOW_LINKS) && Files.notExists(custody, NOFOLLOW_LINKS)
        }

        private fun forceRecordedBytes(path: Path, expected: ByteArray): Boolean {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || path.toRealPath() != path) return false
            return FileChannel.open(path, READ, WRITE, NOFOLLOW_LINKS).use { file ->
                if (file.size() != expected.size.toLong()) return@use false
                val bytes = ByteBuffer.allocate(expected.size)
                while (bytes.hasRemaining()) if (file.read(bytes) <= 0) return@use false
                if (!bytes.array().contentEquals(expected)) return@use false
                file.force(true)
                file.size() == expected.size.toLong()
            }
        }

        private fun readRecord(path: Path, maximum: Int): ByteArray {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || path.toRealPath() != path) throw IOException("Retirement evidence is unavailable")
            val size = Files.size(path)
            if (size !in 1L..maximum.toLong()) throw IOException("Invalid retirement evidence extent")
            val bytes = ByteArray(size.toInt())
            DataInputStream(Files.newInputStream(path, READ, NOFOLLOW_LINKS)).use {
                it.readFully(bytes)
                if (it.read() != -1) throw IOException("Retirement evidence extent changed")
            }
            return bytes
        }
    }
}
