package app.pristinepage.data.files

import app.pristinepage.data.model.requireOpaqueId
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
        a != b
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
        return node?.invoke(path) ?: attrs.fileKey()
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
                else -> hash(path, before, hash, checkpoint)
            }
            val after = attributes(path)
            if (after == null || !after.isRegularFile || fingerprint(before) != fingerprint(after) ||
                directory(parentPath, base.volume) != parent || directory(namespace, base.volume) != scope ||
                currentRoot() != base
            ) Probe.BLOCKED else result
        }

    private fun hash(path: Path, before: BasicFileAttributes, expected: String, checkpoint: () -> Unit): Probe {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var remaining = before.size()
        checkpoint()
        val exact = openParent(path.parent).use { directory ->
            if (directory == null) return@use Files.newInputStream(path, READ, NOFOLLOW_LINKS)
            val leaf = path.fileName
            val pinned = directory.getFileAttributeView(leaf, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
            if (!pinned.isRegularFile || fingerprint(pinned) != fingerprint(before)) throw IOException()
            Channels.newInputStream(directory.newByteChannel(leaf, setOf<OpenOption>(READ, NOFOLLOW_LINKS)))
        }
        exact.use { stream ->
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
    private data class Stamp(val key: Any?, val created: Any, val volume: Any)

    /**
     * On Android descend from the admitted app-files anchor through directory descriptors, with NOFOLLOW on every child open. The plain NIO fallback is for stable host fixtures only.
     * The relative walk below has exactly the store, namespace and UUID depths, never an externally supplied or recursively discovered path.
     */
    private fun openParent(directory: Path): SecureDirectoryStream<Path>? {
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
            return current
        } catch (failure: Throwable) {
            current.close()
            throw failure
        }
    }

    private fun fingerprint(attrs: BasicFileAttributes) =
        Fingerprint(attrs.fileKey(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.size())

    private fun directory(path: Path, expectedVolume: Any?): Stamp? {
        val attrs = attributes(path) ?: return null
        if (!attrs.isDirectory || attrs.isSymbolicLink || attrs.isOther || path.toRealPath(NOFOLLOW_LINKS) != path) throw IOException()
        val observedVolume = volume(path)
        if (expectedVolume != null && observedVolume != expectedVolume) throw IOException()
        return Stamp(node?.invoke(path) ?: attrs.fileKey(), attrs.creationTime(), observedVolume)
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
        private val stream: DirectoryStream<Path> = openParent(path.parent).use { parent ->
            parent?.newDirectoryStream(path.fileName, NOFOLLOW_LINKS) ?: Files.newDirectoryStream(path)
        }
        private val iterator = stream.iterator()

        fun next(): Path? {
            requireUnchanged()
            val entry = if (iterator.hasNext()) iterator.next() else null
            requireUnchanged()
            return entry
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
