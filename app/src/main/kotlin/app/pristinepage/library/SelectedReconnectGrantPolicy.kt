package app.pristinepage.library

import app.pristinepage.data.library.AndroidLibraryStartup.SelectedMoveStatus
import kotlinx.coroutines.CancellationException

internal data class SelectedReconnectGrantPolicy(val retainedOnly: Boolean, val allowSuccessor: Boolean)

/** Unknown private evidence must not renew grants or authorize adopting a different tip, but the remembered binding can still be read. */
internal suspend fun selectedReconnectGrantPolicy(readStatus: suspend () -> SelectedMoveStatus): SelectedReconnectGrantPolicy {
    val status = try { readStatus() }
    catch (canceled: CancellationException) { throw canceled }
    catch (_: Exception) { SelectedMoveStatus.Unavailable }
    return when (status) {
        SelectedMoveStatus.Unavailable -> SelectedReconnectGrantPolicy(retainedOnly = true, allowSuccessor = false)
        SelectedMoveStatus.ImportInterrupted -> SelectedReconnectGrantPolicy(retainedOnly = true, allowSuccessor = true)
        else -> SelectedReconnectGrantPolicy(retainedOnly = false, allowSuccessor = true)
    }
}
