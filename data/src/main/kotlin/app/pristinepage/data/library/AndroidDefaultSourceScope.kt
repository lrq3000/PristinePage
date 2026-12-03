package app.pristinepage.data.library

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.pristinepage.data.files.openAndroidNoFollow
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path

/** Storage-only interlock. All participants must retain this marker; it is never a reclaim candidate. */
internal class AndroidDefaultSourceScope(private val privateFiles: Path) {
    private val anchor = open(privateFiles.toString(), directoryFlags).use(AndroidLibraryDescriptorAncestry::observe)
    private val root = observeStore()

    // The local native lock registry keys by physical inode even if two app contexts reach it through different mounts.
    // Each adapter still verifies its own exact rooted mount every time it participates.
    val scope = DefaultSourceScope(root.identity, {
        val current = observeStore()
        if (current != root) unavailable()
        current.identity
    }, ::openMarker)

    private fun observeStore(): AndroidLibraryDescriptorAncestry.Observation =
        withStore { AndroidLibraryDescriptorAncestry.observe(it) }

    private fun openMarker(shared: Boolean): DefaultSourceScope.Marker = withStore { directory ->
        if (AndroidLibraryDescriptorAncestry.observe(directory) != root) unavailable()
        val name = "${descriptorPath(directory)}/$MARKER"
        val before = markerIdentity(name, allowAbsent = true)
        val marker = open(name, OsConstants.O_RDWR or OsConstants.O_NONBLOCK or OsConstants.O_CREAT, 384) // 0600
        try {
            val identity = markerIdentity(name) ?: unavailable()
            if (before != null && identity != before) unavailable()
            fun requireCurrent() {
                if (observeStore() != root || markerIdentity(privateFiles.resolve("store").resolve(MARKER).toString()) != identity) unavailable()
                AndroidLibraryDescriptorAncestry.requireRegularFileOnMount(marker, root, identity, extent = 0, singleLink = true)
            }
            requireCurrent()
            val channel = if (shared) ParcelFileDescriptor.AutoCloseInputStream(marker).channel
            else ParcelFileDescriptor.AutoCloseOutputStream(marker).channel
            DefaultSourceScope.Marker(channel, identity, ::requireCurrent)
        } catch (failure: Throwable) {
            try { marker.close() } catch (closeFailure: IOException) { failure.addSuppressed(closeFailure) }
            throw failure
        }
    }

    private fun <T> withStore(block: (ParcelFileDescriptor) -> T): T =
        open(privateFiles.toString(), directoryFlags).use { parent ->
            if (AndroidLibraryDescriptorAncestry.observe(parent) != anchor) unavailable()
            open("${descriptorPath(parent)}/store", directoryFlags).use { store ->
                AndroidLibraryDescriptorAncestry.requireDirectChild(store, parent)
                AndroidLibraryDescriptorAncestry.requireNamedDirectory(parent, "store", store)
                block(store)
            }
        }

    private fun markerIdentity(path: String, allowAbsent: Boolean = false): Pair<Long, Long>? = try {
        val stat = Os.lstat(path)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L || stat.st_ino <= 0 ||
            stat.st_dev != root.identity.device || stat.st_size != 0L) unavailable()
        stat.st_dev to stat.st_ino
    } catch (failure: ErrnoException) {
        if (allowAbsent && failure.errno == OsConstants.ENOENT) null else throw IOException("The Default source marker is unavailable", failure)
    }

    companion object {
        /** A first Open/Start-empty may precede any Default graph; give it the same real root before pointer authority is consumed. */
        fun forDeparture(privateFiles: Path): DefaultSourceScope {
            try { Files.createDirectory(privateFiles.resolve("store")) }
            catch (_: FileAlreadyExistsException) { /* The descriptor checks distinguish a directory from a replacement. */ }
            return AndroidDefaultSourceScope(privateFiles).scope
        }

        const val MARKER = ".default-source-v1.lock"
        val directoryFlags get() = OsConstants.O_RDONLY or OsConstants.O_NONBLOCK
        fun descriptorPath(held: ParcelFileDescriptor) = "/proc/self/fd/${held.fd}"
        fun unavailable(): Nothing = throw IOException("The Default source marker or its physical root changed")

        fun open(path: String, flags: Int, mode: Int = 0): ParcelFileDescriptor = try {
            val fd = openAndroidNoFollow(path, flags, mode)
            try { ParcelFileDescriptor.dup(fd) } finally { Os.close(fd) }
        } catch (failure: ErrnoException) {
            throw IOException("The Default source lock descriptor is unavailable", failure)
        }
    }
}
