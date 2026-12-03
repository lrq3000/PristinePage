package app.pristinepage.data.repository

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class NamedExportDisposition { PENDING, READY, FAILED, CANCELED, UNSETTLED, OWNER_SLOT_BLOCKED }

/** Live handoff of the exact committed ticket, even when the foreground coroutine cannot deliver a result. */
class NamedExportRequest {
    @Volatile var ticket: NamedExportTicket? = null
        private set
    @Volatile var cancelRequested: Boolean = false
        private set
    @Volatile var cancellation: NamedExportDisposition? = null
        private set
    private val settlement = Mutex()

    fun requestCancel() { cancelRequested = true }

    internal fun committed(value: NamedExportTicket) {
        check(ticket == null)
        ticket = value
    }

    internal suspend fun <T> deliver(cancel: suspend (NamedExportTicket) -> NamedExportDisposition, produce: suspend () -> T): T =
        try { produce() } finally { settle(cancel = cancel) }

    suspend fun settle(
        retryUnsettled: Boolean = false, cancel: suspend (NamedExportTicket) -> NamedExportDisposition,
    ): NamedExportDisposition? {
        val committed = ticket ?: return null
        if (!cancelRequested) return null
        return withContext(NonCancellable) {
            settlement.withLock {
                val previous = cancellation
                if (previous != null && !(previous == NamedExportDisposition.UNSETTLED && retryUnsettled)) return@withLock previous
                val outcome = try { cancel(committed) } catch (_: Exception) { NamedExportDisposition.UNSETTLED }
                cancellation = outcome
                outcome
            }
        }
    }
}
