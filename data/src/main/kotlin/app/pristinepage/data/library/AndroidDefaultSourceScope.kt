package app.pristinepage.data.library

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.pristinepage.data.files.openAndroidNoFollow
import java.io.IOException
import java.nio.file.Path

/** Storage-only interlock. All participants must retain this marker; it is never a reclaim candidate. */
internal class AndroidDefaultSourceScope(private val privateFiles: Path) {
    private val anchor = open(privateFiles.toString(), directoryFlags).use(AndroidLibraryDescriptorAncestry::observePrivate)
    private val storeObservation = Any()
    private var knownStore: AndroidLibraryDescriptorAncestry.Observation? = null

    // filesDir is stable even when the ordinary writer has never created store/. The lock namespace must not change the durable Move source key.
    val scope = DefaultSourceScope(anchor.identity, {
        withAnchor { requireStore(it) }
        anchor.identity
    }, ::openMarker)

    private fun openMarker(shared: Boolean): DefaultSourceScope.Marker = withAnchor { directory ->
        val name = "${descriptorPath(directory)}/$MARKER"
        val before = markerIdentity(name, allowAbsent = true)
        val marker = open(name, OsConstants.O_RDWR or OsConstants.O_NONBLOCK or OsConstants.O_CREAT, 384) // 0600
        try {
            val identity = markerIdentity(name) ?: unavailable()
            if (before != null && identity != before) unavailable()
            fun requireCurrent() {
                withAnchor { current ->
                    if (markerIdentity("${descriptorPath(current)}/$MARKER") != identity) unavailable()
                    AndroidLibraryDescriptorAncestry.requireRegularFileInPrivateDirectory(marker, anchor, identity, extent = 0, singleLink = true)
                }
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

    private fun <T> withAnchor(block: (ParcelFileDescriptor) -> T): T =
        open(privateFiles.toString(), directoryFlags).use { parent ->
            if (AndroidLibraryDescriptorAncestry.observePrivate(parent) != anchor) unavailable()
            block(parent)
        }

    private fun requireStore(parent: ParcelFileDescriptor) = synchronized(storeObservation) {
        val name = "${descriptorPath(parent)}/store"
        val stat = try {
            Os.lstat(name)
        } catch (failure: ErrnoException) {
            if (failure.errno == OsConstants.ENOENT && knownStore == null) return@synchronized
            throw IOException("The Default store directory is unavailable", failure)
        }
        if (!OsConstants.S_ISDIR(stat.st_mode)) unavailable()
        open(name, directoryFlags).use { store ->
            AndroidLibraryDescriptorAncestry.requireDirectChildPrivate(store, parent)
            AndroidLibraryDescriptorAncestry.requireNamedDirectoryPrivate(parent, "store", store)
            val current = AndroidLibraryDescriptorAncestry.observePrivate(store)
            if (current.identity.device != stat.st_dev || current.identity.inode != stat.st_ino ||
                knownStore?.let { it != current } == true) unavailable()
            // The first normal writer may create the directory; once witnessed, disappearance or substitution is a refusal for this scope.
            knownStore = current
        }
    }

    private fun markerIdentity(path: String, allowAbsent: Boolean = false): Pair<Long, Long>? = try {
        val stat = Os.lstat(path)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L || stat.st_ino <= 0 ||
            stat.st_dev != anchor.identity.device || stat.st_size != 0L) unavailable()
        stat.st_dev to stat.st_ino
    } catch (failure: ErrnoException) {
        if (allowAbsent && failure.errno == OsConstants.ENOENT) null else throw IOException("The Default source marker is unavailable", failure)
    }

    companion object {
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
