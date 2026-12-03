package app.pristinepage.export

import androidx.work.Data
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.JobId
import app.pristinepage.data.repository.NamedExportTicket
import org.junit.Assert.*
import org.junit.Test

class NamedExportWakeTest {
    private val library = "aaaaaaaa-aaaa-4aaa-8aaa-000000000011"
    private val job = "aaaaaaaa-aaaa-4aaa-8aaa-000000000022"
    private val ticket = NamedExportTicket(LibraryActivation(library, 1), JobId(job))

    @Test fun deliveryCarriesOnlyOpaqueIdentities() {
        val data = NamedExportWake.encode(ticket)
        assertEquals(mapOf("library" to library, "activation" to 1L, "job" to job), data.keyValueMap)
        assertEquals(ticket, NamedExportWake.decode(data))
    }

    @Test fun duplicateWakesShareAKeyOnlyForTheExactLibraryActivationAndJob() {
        val decoded = checkNotNull(NamedExportWake.decode(NamedExportWake.encode(ticket)))
        assertEquals(NamedExportWake.name(ticket), NamedExportWake.name(decoded))
        for (different in listOf(
            ticket.copy(activation = LibraryActivation(library, 2)),
            ticket.copy(activation = LibraryActivation(job, 1)),
            ticket.copy(jobId = JobId(library)),
        )) assertNotEquals(NamedExportWake.name(ticket), NamedExportWake.name(different))
    }

    @Test fun malformedDeliveryCannotResolveAJob() {
        val data = NamedExportWake.encode(ticket)
        for (malformed in listOf(
            Data.Builder().putString("job", job).build(),
            Data.Builder().putAll(data).putInt("activation", 1).build(),
            Data.Builder().putAll(data).putLong("activation", 0).build(),
            Data.Builder().putAll(data).putString("library", library.uppercase()).build(),
            Data.Builder().putAll(data).putString("job", "$job.bin").build(),
            Data.Builder().putAll(data).putString("title", "Synthetic title").build(),
        )) assertNull(NamedExportWake.decode(malformed))
    }
}
