package app.pristinepage.export

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.repository.NamedExportTicket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One conflated startup signal and one retained cursor for the active library. Each signal gets a bounded scan. */
internal class NamedExportRecovery(
    scope: CoroutineScope,
    private val currentActivation: suspend () -> LibraryActivation?,
    private val read: suspend (LibraryActivation, Long?, Long?, Int) -> Window?,
    private val offer: suspend (NamedExportTicket) -> Unit,
    private val pause: suspend () -> Unit = { delay(1_000) },
) {
    data class Window(val tickets: List<NamedExportTicket>, val next: Long?, val through: Long?)

    private val requests = Channel<LibraryActivation>(Channel.CONFLATED)
    private var activation: LibraryActivation? = null
    private var cursor: Long? = null
    private var through: Long? = null
    private var window: Window? = null
    private var offered = 0

    val worker = scope.launch {
        for (requested in requests) {
            try { resume(requested) }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { /* A later signal resumes at the same unacknowledged offer or cursor. */ }
        }
    }

    fun request(issuedAt: LibraryActivation) { requests.trySend(issuedAt) }

    private suspend fun resume(issuedAt: LibraryActivation) {
        repeat(WINDOWS_PER_SIGNAL) { index ->
            if (index > 0) pause()
            val more = withTimeoutOrNull(PASS_MILLIS) {
                if (currentActivation() != issuedAt) return@withTimeoutOrNull false
                if (activation != issuedAt) {
                    activation = issuedAt
                    cursor = null
                    through = null
                    window = null
                    offered = 0
                }
                advance(issuedAt)
            }
            if (more != true) return
        }
    }

    private suspend fun advance(issuedAt: LibraryActivation): Boolean {
        val page = window ?: read(issuedAt, cursor, through, ROWS_PER_PASS)?.also { window = it } ?: return false
        check(page.tickets.size <= ROWS_PER_PASS)
        while (offered < page.tickets.size) {
            if (currentActivation() != issuedAt) return false
            offer(page.tickets[offered])
            offered++
        }
        // A round has a fixed tail even as jobs are added. Its end yields; the next signal revisits from the start.
        cursor = page.next
        through = page.through.takeUnless { cursor == null }
        window = null
        offered = 0
        return page.next != null
    }

    private companion object {
        const val WINDOWS_PER_SIGNAL = 4
        const val ROWS_PER_PASS = 32
        const val PASS_MILLIS = 2_000L
    }
}
