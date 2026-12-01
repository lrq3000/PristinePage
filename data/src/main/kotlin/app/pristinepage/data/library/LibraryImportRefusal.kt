package app.pristinepage.data.library

import java.io.IOException

/** A verified reason why an Import review was not created. */
class LibraryImportRefusal internal constructor(val reason: Reason) : IOException(reason.name) {
    enum class Reason { ACTIVE_FOLDER, IDENTICAL_BACKUP }
}

internal fun <T : Any> requireDistinctLibraryImportSource(active: T, incoming: T, verifyAlias: () -> Unit = {}) {
    if (active == incoming) {
        verifyAlias()
        throw LibraryImportRefusal(LibraryImportRefusal.Reason.ACTIVE_FOLDER)
    }
}
