package app.pristinepage.data.library

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import app.pristinepage.data.files.openAndroidNoFollow
import app.pristinepage.data.library.LocalDefaultOriginalRetirement.HeldOriginal
import app.pristinepage.data.library.LocalDefaultOriginalRetirement.Node
import java.io.IOException
import java.nio.file.Path

/** No-follow identity and link count are one observation, compared to a descriptor retained through both unlinks. */
internal object AndroidRetirementOriginal {
    fun describe(path: Path): Node = filesystemRead { describe(Os.lstat(path.toString())) }

    fun open(path: Path): HeldOriginal = filesystemRead {
        val fd = openAndroidNoFollow(path.toString(), OsConstants.O_RDONLY or OsConstants.O_NONBLOCK)
        object : HeldOriginal {
            override fun describe(): Node = filesystemRead { describe(Os.fstat(fd)) }

            override fun openFromStart() = filesystemRead {
                Os.lseek(fd, 0, OsConstants.SEEK_SET)
                ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd))
            }

            override fun close() = filesystemRead { Os.close(fd) }
        }
    }

    private fun describe(stat: StructStat): Node {
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino <= 0L) throw IOException("The old Default original is not a regular file")
        return Node(stat.st_dev to stat.st_ino, stat.st_size, stat.st_nlink)
    }

    private inline fun <T> filesystemRead(operation: () -> T): T = try {
        operation()
    } catch (failure: ErrnoException) {
        throw IOException("The old Default original could not be verified", failure)
    }
}
