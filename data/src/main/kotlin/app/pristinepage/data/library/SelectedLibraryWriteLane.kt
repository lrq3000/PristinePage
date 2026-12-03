package app.pristinepage.data.library

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.sync.Mutex

private const val SELECTED_LIBRARY_WRITE_LOCK = "library-selected-merge-v1.lock"
private val selectedLibraryProcessLane = Mutex()

internal class SelectedLibraryWriteLaneBusy(message: String) : IOException(message)

internal class SelectedLibraryWriteLease(private val owner: Path, private val check: () -> Unit) {
    fun requireCurrent(files: Path) {
        if (files != owner) throw IOException("The selected library write lease belongs to another private owner")
        check()
    }
}

/** Selected publication and settings-pointer mutations share the exact canonical app-files owner. Refuse same-process contention before opening another lock descriptor. */
internal inline fun <T> withSelectedLibraryWriteLane(files: Path, block: (SelectedLibraryWriteLease) -> T): T {
    if (!selectedLibraryProcessLane.tryLock()) throw SelectedLibraryWriteLaneBusy("Another selected library publication owns the write lane")
    try {
        requireSelectedPrivateWriteRoot(files)
        FileChannel.open(files.resolve(SELECTED_LIBRARY_WRITE_LOCK), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                ?: throw SelectedLibraryWriteLaneBusy("Another process owns the selected library write lane")
            return lock.use {
                block(SelectedLibraryWriteLease(files) {
                    requireSelectedPrivateWriteRoot(files)
                    if (!lock.isValid) throw IOException("The selected library lost its write lane")
                })
            }
        }
    } finally {
        selectedLibraryProcessLane.unlock()
    }
}

/** Inventory may borrow the already-established interlock; it must never bootstrap it or bypass a writer. */
internal fun <T> withExistingSelectedLibraryReadLane(files: Path, block: (SelectedLibraryWriteLease) -> T): T {
    if (!selectedLibraryProcessLane.tryLock()) throw SelectedLibraryWriteLaneBusy("Another selected library publication owns the write lane")
    try {
        requireSelectedPrivateWriteRoot(files)
        val path = files.resolve(SELECTED_LIBRARY_WRITE_LOCK)
        fun lockIdentity(): BasicFileAttributes =
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
                if (!it.isRegularFile || it.isSymbolicLink) throw IOException("The private selected library lock is unavailable")
            }
        val before = lockIdentity()
        FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            val lock = try { channel.tryLock(0, Long.MAX_VALUE, true) } catch (_: OverlappingFileLockException) { null }
                ?: throw SelectedLibraryWriteLaneBusy("Another process owns the selected library write lane")
            return lock.use {
                val lease = SelectedLibraryWriteLease(files) {
                    requireSelectedPrivateWriteRoot(files)
                    val current = lockIdentity()
                    if (!lock.isValid || current.fileKey() != before.fileKey() || current.creationTime() != before.creationTime()) {
                        throw IOException("The selected library lost its read lane")
                    }
                }
                lease.requireCurrent(files)
                block(lease).also { lease.requireCurrent(files) }
            }
        }
    } finally {
        selectedLibraryProcessLane.unlock()
    }
}

private fun requireSelectedPrivateWriteRoot(files: Path) {
    if (!files.isAbsolute || !Files.isDirectory(files, NOFOLLOW_LINKS) || files.toRealPath() != files) {
        throw IOException("The private selected library write lane is unavailable")
    }
}
