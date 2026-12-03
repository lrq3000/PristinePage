package app.pristinepage.data

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.JobId
import app.pristinepage.data.repository.NamedExportDisposition
import app.pristinepage.data.repository.NamedExportRequest
import app.pristinepage.data.repository.NamedExportTicket
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NamedExportRequestTest {
    private val ticket = NamedExportTicket(LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000011", 1),
        JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000022"))

    @Test fun writeFailureAfterCancelSettlesTheCommittedTicketOnce() = runBlocking {
        val request = NamedExportRequest()
        val seen = mutableListOf<NamedExportTicket>()
        val original = IOException("synthetic encoder write failure")
        val failure = runCatching {
            request.deliver(cancel = { seen += it; NamedExportDisposition.CANCELED }) {
                request.committed(ticket)
                request.requestCancel()
                throw original
            }
        }.exceptionOrNull()
        assertSame(original, failure)
        assertEquals(ticket, request.ticket)
        assertEquals(NamedExportDisposition.CANCELED, request.cancellation)
        assertEquals(listOf(ticket), seen)
    }

    @Test fun readyCommitAndUnsettledCancelAreDifferentOutcomes() = runBlocking {
        val ready = NamedExportRequest()
        val unsettled = NamedExportRequest()
        for (request in listOf(ready, unsettled)) {
            request.committed(ticket)
            request.requestCancel()
        }
        ready.settle { NamedExportDisposition.READY }
        unsettled.settle { throw IOException("synthetic cancellation write failure") }
        assertEquals(NamedExportDisposition.READY, ready.cancellation)
        assertEquals(NamedExportDisposition.UNSETTLED, unsettled.cancellation)
        assertEquals(ticket, unsettled.ticket)
    }

    @Test fun failedForegroundDeliveryKeepsTheOriginalRequestAvailableForReentry() = runBlocking {
        val request = NamedExportRequest()
        val failure = runCatching {
            request.deliver(cancel = { error("No user cancellation was requested") }) {
                request.committed(ticket)
                throw IOException("synthetic delivery failure")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(ticket, request.ticket)
        assertNull(request.cancellation)
    }
}
