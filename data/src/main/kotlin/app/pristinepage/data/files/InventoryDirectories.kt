package app.pristinepage.data.files

import app.pristinepage.data.model.requireOpaqueId
import java.io.DataInputStream
import java.io.IOException
import java.nio.channels.Channels
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.BasicFileAttributeView
import java.security.MessageDigest

internal enum class InventoryNamespace(val directory: String) {
    STAGING("staging"), SOURCES("sources"), RENDERS("renders"), EXPORTS("exports"),
    OCR_TEXT("ocr-text-exports"), MASKS("masks"), QUARANTINE("quarantine");
}

internal enum class InventoryLeaf(val nameOnDisk: String) {
    ORIGINAL("original.bin"), ORIGINAL_PART("original.part"), SOURCE_SEAL("seal.json"),
    DERIVED_PART("derived.part"), DERIVED_SEAL("derived-seal.json"), RENDER("page.bin"),
    ARTIFACT(""), OCR_TEXT("text.bin"), MASK("mask.bin");
}

internal data class InventoryObject(
    val namespace: InventoryNamespace, val parent: String, val leaf: InventoryLeaf, val id: String = parent,
) {
    init {
        require(inventoryId(parent) != null && inventoryId(id) != null)
        val valid = when (namespace) {
            InventoryNamespace.STAGING -> leaf in STAGING_LEAVES
            InventoryNamespace.SOURCES -> leaf == InventoryLeaf.ORIGINAL
            InventoryNamespace.RENDERS -> leaf == InventoryLeaf.RENDER
            InventoryNamespace.EXPORTS -> leaf == InventoryLeaf.ARTIFACT
            InventoryNamespace.OCR_TEXT -> leaf == InventoryLeaf.OCR_TEXT
            InventoryNamespace.MASKS -> leaf == InventoryLeaf.MASK
            InventoryNamespace.QUARANTINE -> false
        }
        require(valid && (namespace == InventoryNamespace.EXPORTS || id == parent))
    }

    val file: String get() = if (leaf == InventoryLeaf.ARTIFACT) "$id.bin" else leaf.nameOnDisk
    val relative: String get() = "${namespace.directory}/$parent/$file"
}

private val STAGING_LEAVES = listOf(InventoryLeaf.ORIGINAL_PART, InventoryLeaf.SOURCE_SEAL,
    InventoryLeaf.DERIVED_PART, InventoryLeaf.DERIVED_SEAL)

internal fun inventoryId(value: String?): String? =
    value?.takeIf { it.length == 36 && runCatching { requireOpaqueId(it) }.isSuccess }

internal sealed interface InventoryDirectoryEntry {
    data class Member(val objectPath: InventoryObject) : InventoryDirectoryEntry
    data object Container : InventoryDirectoryEntry
    data object Protected : InventoryDirectoryEntry
    data object Excluded : InventoryDirectoryEntry
    data object Unexpected : InventoryDirectoryEntry
    data object Blocked : InventoryDirectoryEntry
    data object End : InventoryDirectoryEntry
}

/** One retained iterator at each allowed depth per namespace. A step takes at most one directory entry, even for empty, malformed or excluded containers. */
internal class InventoryDirectories(
    private val root: Path,
    private val volume: (Path) -> Any = { Files.getFileStore(it) },
    private val node: ((Path) -> Any)? = null,
    private val requireSecureStreams: Boolean = false,
    private val androidTopology: InventoryTopology? = null,
) : AutoCloseable {
    private val lanes = InventoryNamespace.entries.associateWith(::Lane)
    private var rootStamp: Stamp? = null
    private var rootSeen = false
    private var closed = false

    fun next(namespace: InventoryNamespace): InventoryDirectoryEntry {
        check(!closed)
        val lane = lanes.getValue(namespace)
        return checked(orElse = {
            checked(orElse = {}) { lane.stop() }
            InventoryDirectoryEntry.Blocked
        }) { lane.next() }
    }

    enum class Probe { MATCH, MISSING, MISMATCH, BLOCKED, OVER_BUDGET }

    fun distinct(first: InventoryObject, second: InventoryObject): Boolean = checked(orElse = { false }) {
        val a = memberKey(first) ?: return@checked false
        val b = memberKey(second) ?: return@checked false
        if (a == b) return@checked false
        // The default host provider may not expose a file key. Confirm identity with isSameFile so a hard link is not
        // reported as a distinct duplicate; Android always supplies the app-private device/inode key.
        if (a is Path || b is Path) {
            val firstPath = memberPath(first) ?: return@checked false
            val secondPath = memberPath(second) ?: return@checked false
            !Files.isSameFile(firstPath, secondPath)
        } else true
    }

    /** Observe only the two canonical ingest names. Both descriptors stay open through exact comparison and the caller's final metadata check. This read does not exclude other users of either file. */
    fun proveIngestDuplicate(
        transaction: String, blob: String, length: Long, hash: String, singleLinkIdentity: (Path) -> Any?,
        checkpoint: () -> Unit, rebind: () -> Boolean,
    ): Boolean = checked(orElse = { false }) {
        if (length !in 1..MAX_HASH_BYTES) return@checked false
        checkpoint()
        val base = currentRoot() ?: return@checked false
        val stage = InventoryObject(InventoryNamespace.STAGING, transaction, InventoryLeaf.ORIGINAL_PART)
        val final = InventoryObject(InventoryNamespace.SOURCES, blob, InventoryLeaf.ORIGINAL)
        val staged = singleLinkMember(base, stage, length, singleLinkIdentity) ?: return@checked false
        val original = singleLinkMember(base, final, length, singleLinkIdentity) ?: return@checked false
        if (staged.identity == original.identity || (androidTopology == null && Files.isSameFile(staged.path, original.path))) {
            return@checked false
        }
        openSingleLink(staged, checkpoint).use { left ->
            openSingleLink(original, checkpoint).use { right ->
                if (!sameBytes(DataInputStream(left.input), DataInputStream(right.input), length, hash, checkpoint) || !rebind()) {
                    return@checked false
                }
                checkpoint()
                left.requireCurrent()
                right.requireCurrent()
                currentRoot() == base &&
                    singleLinkMember(base, stage, length, singleLinkIdentity)?.stamp == staged.stamp &&
                    singleLinkMember(base, final, length, singleLinkIdentity)?.stamp == original.stamp
            }
        }
    }

    private fun openSingleLink(member: SingleLinkMember, checkpoint: () -> Unit): InventoryPayload {
        checkpoint()
        return androidTopology?.openSingleLinkFile(member.path, member.parent.mount ?: throw IOException(), member.identity,
            member.attributes.size()) ?: InventoryPayload(openExact(member.path, member.parent, member.attributes, checkpoint)) {}
    }

    private data class SingleLinkStamp(val namespace: Stamp, val parent: Stamp, val fingerprint: Fingerprint, val identity: Any)
    private class SingleLinkMember(val path: Path, val attributes: BasicFileAttributes, val stamp: SingleLinkStamp) {
        val identity get() = stamp.identity
        val parent get() = stamp.parent
    }

    private fun singleLinkMember(base: Stamp, member: InventoryObject, length: Long, identity: (Path) -> Any?): SingleLinkMember? {
        val namespacePath = root.resolve(member.namespace.directory)
        val namespace = directory(namespacePath, base.volume) ?: return null
        val parentPath = namespacePath.resolve(member.parent)
        val parent = directory(parentPath, base.volume) ?: return null
        val path = parentPath.resolve(member.file)
        val attrs = attributes(path) ?: return null
        if (!attrs.isRegularFile || attrs.size() != length || volume(path) != base.volume) return null
        val key = identity(path) ?: return null
        return SingleLinkMember(path, attrs, SingleLinkStamp(namespace, parent, fingerprint(attrs), key))
    }

    private fun sameBytes(left: DataInputStream, right: DataInputStream, count: Long, hash: String, checkpoint: () -> Unit): Boolean {
        val a = ByteArray(64 * 1024)
        val b = ByteArray(a.size)
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = count
        while (remaining > 0) {
            checkpoint()
            val size = minOf(remaining, a.size.toLong()).toInt()
            left.readFully(a, 0, size)
            right.readFully(b, 0, size)
            if (!a.contentEquals(b)) return false
            // Equal prior chunks leave equal trailing buffer bytes on a short final chunk.
            digest.update(a, 0, size)
            remaining -= size
        }
        return left.read() == -1 && right.read() == -1 && digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == hash
    }

    private fun memberKey(member: InventoryObject): Any? {
        val anchor = currentRoot() ?: return null
        val namespace = root.resolve(member.namespace.directory)
        directory(namespace, anchor.volume) ?: return null
        val parent = namespace.resolve(member.parent)
        directory(parent, anchor.volume) ?: return null
        val path = parent.resolve(member.file)
        val attrs = attributes(path) ?: return null
        if (!attrs.isRegularFile || volume(path) != anchor.volume) return null
        return node?.invoke(path) ?: attrs.fileKey() ?: path.toRealPath()
    }

    private fun memberPath(member: InventoryObject): Path? {
        val anchor = currentRoot() ?: return null
        val namespace = root.resolve(member.namespace.directory)
        directory(namespace, anchor.volume) ?: return null
        val parent = namespace.resolve(member.parent)
        directory(parent, anchor.volume) ?: return null
        val path = parent.resolve(member.file)
        val attrs = attributes(path) ?: return null
        if (!attrs.isRegularFile || volume(path) != anchor.volume) return null
        return path
    }

    /** Hash only an admitted, exact member; this does not authenticate formats, decode source pixels, or lend a read handle. */
    fun probe(objectPath: InventoryObject, count: Long?, hash: String?, checkpoint: () -> Unit): Probe =
        checked(orElse = { Probe.BLOCKED }) {
            val base = currentRoot() ?: return@checked Probe.MISSING
            val namespace = root.resolve(objectPath.namespace.directory)
            val scope = directory(namespace, base.volume) ?: return@checked Probe.MISSING
            val parentPath = namespace.resolve(objectPath.parent)
            val parent = directory(parentPath, base.volume) ?: return@checked Probe.MISSING
            val path = parentPath.resolve(objectPath.file)
            val before = attributes(path) ?: return@checked Probe.MISSING
            if (!before.isRegularFile || volume(path) != base.volume) return@checked Probe.BLOCKED
            val result = when {
                count != null && before.size() != count -> Probe.MISMATCH
                hash == null -> Probe.MATCH
                before.size() > hashLimit(objectPath.leaf) -> Probe.OVER_BUDGET
                else -> hash(path, parent, before, hash, checkpoint)
            }
            val after = attributes(path)
            if (after == null || !after.isRegularFile || fingerprint(before) != fingerprint(after) ||
                directory(parentPath, base.volume) != parent || directory(namespace, base.volume) != scope ||
                currentRoot() != base
            ) Probe.BLOCKED else result
        }

    /** Read one admitted seal through the same no-follow path used for hashing. The outer seal digest and the bounded extent are verified here; callers interpret the returned canonical bytes. */
    fun readSeal(objectPath: InventoryObject, expectedHash: String, checkpoint: () -> Unit): ByteArray? =
        checked(orElse = { null }) {
            if (objectPath.leaf != InventoryLeaf.SOURCE_SEAL && objectPath.leaf != InventoryLeaf.DERIVED_SEAL) return@checked null
            val base = currentRoot() ?: return@checked null
            val namespace = root.resolve(objectPath.namespace.directory)
            val scope = directory(namespace, base.volume) ?: return@checked null
            val parentPath = namespace.resolve(objectPath.parent)
            val parent = directory(parentPath, base.volume) ?: return@checked null
            val path = parentPath.resolve(objectPath.file)
            val before = attributes(path) ?: return@checked null
            if (!before.isRegularFile || before.size() < 1 || before.size() > hashLimit(objectPath.leaf) ||
                volume(path) != base.volume
            ) return@checked null
            val bytes = openExact(path, parent, before, checkpoint).use { input ->
                val result = ByteArray(before.size().toInt())
                var offset = 0
                while (offset < result.size) {
                    checkpoint()
                    val read = input.read(result, offset, result.size - offset)
                    if (read <= 0) throw IOException()
                    offset += read
                }
                if (input.read() != -1) throw IOException()
                result
            }
            if (actualHash(bytes) != expectedHash) return@checked null
            val after = attributes(path)
            if (after == null || !after.isRegularFile || fingerprint(before) != fingerprint(after) ||
                directory(parentPath, base.volume) != parent || directory(namespace, base.volume) != scope ||
                currentRoot() != base
            ) return@checked null
            bytes
        }

    private fun hash(path: Path, parent: Stamp, before: BasicFileAttributes, expected: String, checkpoint: () -> Unit): Probe {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var remaining = before.size()
        openExact(path, parent, before, checkpoint).use { stream ->
            while (remaining > 0) {
                checkpoint()
                val read = stream.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (read <= 0) return Probe.MISMATCH
                digest.update(buffer, 0, read)
                remaining -= read
            }
            if (stream.read() != -1) return Probe.MISMATCH
        }
        checkpoint()
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        return if (actual == expected) Probe.MATCH else Probe.MISMATCH
    }

    private data class Fingerprint(val key: Any?, val created: Any, val modified: Any, val bytes: Long)
    private data class Stamp(val key: Any?, val streamKey: Any?, val created: Any, val volume: Any,
        val mount: InventoryTopologyToken?,
    )

    private fun openExact(
        path: Path, parent: Stamp, before: BasicFileAttributes, checkpoint: () -> Unit,
        fileKey: Any? = node?.invoke(path),
    ): java.io.InputStream {
        checkpoint()
        return if (androidTopology != null) {
            androidTopology.openFile(path, parent.mount ?: throw IOException(), fileKey, before.size())
        } else openParent(path.parent, parent).use { directory ->
            if (directory == null) {
                if (directory(path.parent, parent.volume) != parent) throw IOException()
                return@use Files.newInputStream(path, READ, NOFOLLOW_LINKS)
            }
            val leaf = path.fileName
            val pinned = directory.getFileAttributeView(leaf, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
            if (!pinned.isRegularFile || fingerprint(pinned) != fingerprint(before)) throw IOException()
            Channels.newInputStream(directory.newByteChannel(leaf, setOf<OpenOption>(READ, NOFOLLOW_LINKS)))
        }
    }

    private fun actualHash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    /**
     * On Android descend from the admitted app-files anchor through directory descriptors, with NOFOLLOW on every child open. The plain NIO fallback is for stable host fixtures only.
     * The relative walk below has exactly the store, namespace and UUID depths, never an externally supplied or recursively discovered path.
     */
    private fun openParent(directory: Path, expected: Stamp? = null): SecureDirectoryStream<Path>? {
        val anchor = checkNotNull(root.parent)
        val relative = anchor.relativize(directory)
        check(relative.nameCount in 1..3 && relative.getName(0) == root.fileName)
        val opened = Files.newDirectoryStream(anchor)
        if (opened !is SecureDirectoryStream<Path>) {
            opened.close()
            if (requireSecureStreams) throw IOException()
            return null
        }
        var current: SecureDirectoryStream<Path> = opened
        try {
            for (name in relative) {
                val next = current.newDirectoryStream(name, NOFOLLOW_LINKS)
                try { current.close() } catch (failure: IOException) { next.close(); throw failure }
                current = next
            }
            if (expected != null) requireStreamStamp(current, expected)
            return current
        } catch (failure: Throwable) {
            current.close()
            throw failure
        }
    }

    private fun requireStreamStamp(stream: SecureDirectoryStream<Path>, expected: Stamp) {
        val pinned = stream.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
        if (!pinned.isDirectory || pinned.creationTime() != expected.created ||
            expected.streamKey == null || pinned.fileKey() != expected.streamKey
        ) throw IOException()
    }

    private fun fingerprint(attrs: BasicFileAttributes) =
        Fingerprint(attrs.fileKey(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.size())

    private fun directory(path: Path, expectedVolume: Any?): Stamp? {
        val attrs = attributes(path) ?: return null
        if (!attrs.isDirectory || attrs.isSymbolicLink || attrs.isOther || path.toRealPath(NOFOLLOW_LINKS) != path) throw IOException()
        val observedVolume = volume(path)
        if (expectedVolume != null && observedVolume != expectedVolume) throw IOException()
        val mount = androidTopology?.observe(path)
        val key = node?.invoke(path) ?: attrs.fileKey() ?: path.toRealPath()
        if (mount != null && mount.key != key) throw IOException()
        return Stamp(key, attrs.fileKey(), attrs.creationTime(), observedVolume, mount)
    }

    private fun currentRoot(): Stamp? {
        // The issuing store provides a canonical app-files parent and the literal child "store"; never canonicalize an observed child into a different root.
        val anchor = directory(checkNotNull(root.parent), null) ?: throw IOException()
        val observed = directory(root, anchor.volume)
        if (rootSeen && observed != rootStamp) throw IOException()
        rootSeen = true
        rootStamp = observed
        return observed
    }

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }

    private inline fun <T> checked(orElse: () -> T, block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        orElse()
    } catch (_: java.nio.file.DirectoryIteratorException) {
        orElse()
    } catch (_: SecurityException) {
        orElse()
    } catch (_: UnsupportedOperationException) {
        orElse()
    }

    private inner class Listing(val path: Path, val stamp: Stamp) : AutoCloseable {
        private val before = fingerprint(attributes(path) ?: throw IOException())
        private val stream: DirectoryStream<Path> = if (androidTopology != null) {
            androidTopology.openListing(path, stamp.mount ?: throw IOException())
        } else {
            openParent(path, stamp) ?: Files.newDirectoryStream(path).also {
                if (directory(path, stamp.volume) != stamp) {
                    it.close()
                    throw IOException()
                }
            }
        }
        private val iterator = stream.iterator()

        fun next(): Path? {
            requireUnchanged()
            val entry = if (iterator.hasNext()) iterator.next() else null
            requireUnchanged()
            return entry?.let { path.resolve(it.fileName) }
        }

        private fun requireUnchanged() {
            if (directory(path, stamp.volume) != stamp || fingerprint(attributes(path) ?: throw IOException()) != before) {
                throw IOException()
            }
        }

        override fun close() = stream.close()
    }

    private inner class Lane(private val namespace: InventoryNamespace) {
        private var outer: Listing? = null
        private var inner: Listing? = null
        private var done = false

        fun next(): InventoryDirectoryEntry {
            if (done) return InventoryDirectoryEntry.End
            val anchor = currentRoot() ?: return end()
            if (outer == null) {
                val path = root.resolve(namespace.directory)
                outer = Listing(path, directory(path, anchor.volume) ?: return end())
            }
            val containers = checkNotNull(outer)
            inner?.let { members ->
                // Recheck the outer directory before touching an iterator for one of its children.
                if (directory(containers.path, anchor.volume) != containers.stamp) throw IOException()
                val entry = members.next()
                if (entry != null) return member(entry, members)
                members.close()
                inner = null
            }
            val entry = containers.next() ?: return end()
            val parent = inventoryId(entry.fileName.toString())
            val attrs = attributes(entry) ?: throw IOException()
            if (attrs.isSymbolicLink || attrs.isOther) return InventoryDirectoryEntry.Blocked
            if (parent == null || !attrs.isDirectory) return InventoryDirectoryEntry.Unexpected
            val stamp = directory(entry, anchor.volume) ?: throw IOException()
            // No current general quarantine writer binds any child leaf. Record the protected directory without lending access to its contents.
            if (namespace == InventoryNamespace.QUARANTINE) return InventoryDirectoryEntry.Protected
            inner = Listing(entry, stamp)
            return InventoryDirectoryEntry.Container
        }

        private fun member(entry: Path, listing: Listing): InventoryDirectoryEntry {
            val name = entry.fileName.toString()
            if (namespace == InventoryNamespace.STAGING && name == "capture.part") return InventoryDirectoryEntry.Excluded
            val parent = checkNotNull(inventoryId(listing.path.fileName.toString()))
            val member = when (namespace) {
                InventoryNamespace.STAGING -> STAGING_LEAVES.firstOrNull { it.nameOnDisk == name }
                InventoryNamespace.SOURCES -> InventoryLeaf.ORIGINAL.takeIf { it.nameOnDisk == name }
                InventoryNamespace.RENDERS -> InventoryLeaf.RENDER.takeIf { it.nameOnDisk == name }
                InventoryNamespace.EXPORTS -> InventoryLeaf.ARTIFACT.takeIf { name.endsWith(".bin") }
                InventoryNamespace.OCR_TEXT -> InventoryLeaf.OCR_TEXT.takeIf { it.nameOnDisk == name }
                InventoryNamespace.MASKS -> InventoryLeaf.MASK.takeIf { it.nameOnDisk == name }
                InventoryNamespace.QUARANTINE -> null
            }
            val attrs = attributes(entry) ?: throw IOException()
            if (attrs.isSymbolicLink || attrs.isOther) return InventoryDirectoryEntry.Blocked
            if (member == null) return InventoryDirectoryEntry.Unexpected
            if (!attrs.isRegularFile || volume(entry) != listing.stamp.volume) return InventoryDirectoryEntry.Blocked
            val id = if (member == InventoryLeaf.ARTIFACT) {
                inventoryId(name.removeSuffix(".bin")) ?: return InventoryDirectoryEntry.Unexpected
            } else parent
            return InventoryDirectoryEntry.Member(InventoryObject(namespace, parent, member, id))
        }

        private fun end(): InventoryDirectoryEntry {
            stop()
            return InventoryDirectoryEntry.End
        }

        fun stop() {
            done = true
            try { inner?.close() } finally { outer?.close(); inner = null; outer = null }
        }
    }

    override fun close() {
        closed = true
        for (lane in lanes.values) checked(orElse = {}) { lane.stop() }
    }

    private companion object {
        const val MAX_HASH_BYTES = 100L * 1024 * 1024
        fun hashLimit(leaf: InventoryLeaf): Long = when (leaf) {
            InventoryLeaf.SOURCE_SEAL, InventoryLeaf.DERIVED_SEAL -> 1024L * 1024
            else -> MAX_HASH_BYTES
        }
    }
}
