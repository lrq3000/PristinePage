package app.pristinepage.data.library

import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import java.io.IOException

/** Grant observation can suspend a provider or IPC caller; a verified old binding cannot acknowledge a newer presentation. */
internal fun <T> confirmSelectedImportPresentation(read: () -> Selected?, expected: Selected.Folder, observe: () -> T): T {
    fun requireExact() {
        if (read() != expected) throw IOException("The verified Import selection is no longer current")
    }
    requireExact()
    val result = observe()
    requireExact()
    return result
}

/** The private check can force directories; do not carry an earlier grant/root observation through that wait into a swap. */
internal fun requireImportCutoverEvidence(requirePrivate: () -> Unit, requireProvider: () -> Unit) {
    requirePrivate()
    requireProvider()
}
