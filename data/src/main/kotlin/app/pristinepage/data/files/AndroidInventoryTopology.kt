package app.pristinepage.data.files

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.pristinepage.data.library.AndroidLibraryDescriptorAncestry
import java.io.IOException
import java.io.InputStream
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream

/** Opaque held-directory identity. The mount token is compared as a whole; device/inode alone cannot reject a same-device bind mount. */
internal data class InventoryTopologyToken(val key: Any, val mount: Any)

/** Test seam for the admitted-root topology. Production supplies [AndroidInventoryTopology]; no caller may infer authority from a token. */
internal interface InventoryTopology {
    fun observe(path: Path): InventoryTopologyToken
    fun openListing(path: Path, token: InventoryTopologyToken): DirectoryStream<Path>
    fun openFile(path: Path, token: InventoryTopologyToken, key: Any?, extent: Long): InputStream
    fun openSingleLinkFile(path: Path, token: InventoryTopologyToken, key: Any, extent: Long): InventoryPayload =
        throw IOException("The inventory topology cannot authenticate a single-link descriptor")
}

internal class InventoryPayload(val input: InputStream, private val revalidate: () -> Unit) : AutoCloseable {
    fun requireCurrent() = revalidate()
    override fun close() = input.close()
}

/** A distinct pathname is insufficient: an additional hard link to either payload keeps this observation unproven. */
internal fun androidSingleLinkIdentity(path: Path): Pair<Long, Long>? = try {
    val stat = Os.lstat(path.toString())
    if (OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L && stat.st_ino > 0L) stat.st_dev to stat.st_ino else null
} catch (failure: ErrnoException) {
    throw IOException("The inventory file identity is unavailable", failure)
}

/** Reopen only the fixed app-private chain, proving kernel mount and direct parent at every hop. Never enumerate through a pathname that was merely checked earlier. */
internal class AndroidInventoryTopology(private val anchor: Path) : InventoryTopology {
    private data class Directory(val observation: AndroidLibraryDescriptorAncestry.Observation) {
        val key get() = observation.identity.device to observation.identity.inode
    }

    private var anchorStamp: Directory? = null

    override fun observe(path: Path): InventoryTopologyToken = withDirectory(path) { _, observed ->
        InventoryTopologyToken(observed.key, observed.observation)
    }

    override fun openListing(path: Path, token: InventoryTopologyToken): DirectoryStream<Path> =
        withDirectory(path) { held, observed ->
            if (expected(token) != observed) unavailable()
            val stream = Files.newDirectoryStream(descriptorPath(held))
            if (stream is SecureDirectoryStream<Path>) stream else {
                stream.close()
                unavailable()
            }
        }

    override fun openFile(path: Path, token: InventoryTopologyToken, key: Any?, extent: Long): InputStream =
        openPayload(path, token, key, extent, singleLink = false).input

    override fun openSingleLinkFile(path: Path, token: InventoryTopologyToken, key: Any, extent: Long): InventoryPayload =
        openPayload(path, token, key, extent, singleLink = true)

    private fun openPayload(path: Path, token: InventoryTopologyToken, key: Any?, extent: Long, singleLink: Boolean): InventoryPayload =
        withDirectory(path.parent) { parent, observed ->
            if (expected(token) != observed) unavailable()
            val leaf = open(descriptorPath(parent).resolve(path.fileName))
            try {
                fun requireCurrent() =
                    AndroidLibraryDescriptorAncestry.requireRegularFileOnMount(leaf, observed.observation, key, extent, singleLink)
                requireCurrent()
                InventoryPayload(ParcelFileDescriptor.AutoCloseInputStream(leaf), ::requireCurrent)
            } catch (failure: Throwable) {
                leaf.close()
                throw failure
            }
        }

    private fun expected(token: InventoryTopologyToken): Directory {
        val observation = token.mount as? AndroidLibraryDescriptorAncestry.Observation ?: unavailable()
        return Directory(observation).also { if (it.key != token.key) unavailable() }
    }

    private fun <T> withDirectory(path: Path, block: (ParcelFileDescriptor, Directory) -> T): T {
        if (path != anchor && (!path.startsWith(anchor) || path.nameCount - anchor.nameCount !in 1..3)) unavailable()
        val relative = if (path == anchor) emptyList() else anchor.relativize(path).toList()
        fun walk(held: ParcelFileDescriptor, step: Int): T {
            if (step == relative.size) return block(held, Directory(AndroidLibraryDescriptorAncestry.observe(held)))
            val next = relative[step]
            open(descriptorPath(held).resolve(next)).use { child ->
                AndroidLibraryDescriptorAncestry.requireDirectChild(child, held)
                AndroidLibraryDescriptorAncestry.requireNamedDirectory(held, next.toString(), child)
                return walk(child, step + 1)
            }
        }
        return open(anchor).use { held ->
            val observed = Directory(AndroidLibraryDescriptorAncestry.observe(held))
            if (anchorStamp != null && anchorStamp != observed) unavailable()
            anchorStamp = observed
            walk(held, 0)
        }
    }

    private fun open(path: Path): ParcelFileDescriptor = try {
        val held = openAndroidNoFollow(path.toString(), OsConstants.O_RDONLY or OsConstants.O_NONBLOCK)
        try { ParcelFileDescriptor.dup(held) } finally { Os.close(held) }
    } catch (failure: ErrnoException) {
        throw IOException("The inventory descriptor is unavailable", failure)
    }

    private fun descriptorPath(held: ParcelFileDescriptor) = Paths.get("/proc/self/fd/${held.fd}")
    private fun unavailable(): Nothing = throw IOException("The inventory directory ancestry is unavailable")
}
