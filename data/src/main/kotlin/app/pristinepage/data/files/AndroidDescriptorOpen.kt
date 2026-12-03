package app.pristinepage.data.files

import android.os.Build
import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor

// Android's Linux UAPI (asm-generic/fcntl.h) already defined O_CLOEXEC as octal 02000000 on API 26; the public Java field appeared in API 27.
private const val API_26_O_CLOEXEC = 0x80000

/** Do not follow the final path component. Set close-on-exec at open time on every supported API. */
internal fun openAndroidNoFollow(path: String, flags: Int, mode: Int = 0): FileDescriptor {
    val closeOnExec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        OsConstants.O_CLOEXEC
    } else {
        API_26_O_CLOEXEC
    }
    return Os.open(path, flags or OsConstants.O_NOFOLLOW or closeOnExec, mode)
}
