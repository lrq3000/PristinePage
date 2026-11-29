package app.pristinepage.data.library

import android.net.Uri
/** No recording, registration, or writable switches are packaged in the release variant. */
@Suppress("NOTHING_TO_INLINE")
internal object LibraryProviderMutationObservation {
    fun available(tree: Uri, measured: Long): Long = measured
    inline fun create() = Unit
    inline fun move() = Unit
    inline fun writeOpen() = Unit
    inline fun query() = Unit
    inline fun readOpen() = Unit
    inline fun assetOpen() = Unit
}
