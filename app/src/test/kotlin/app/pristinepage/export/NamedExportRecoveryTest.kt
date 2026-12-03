package app.pristinepage.export

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.JobId
import app.pristinepage.data.repository.NamedExportTicket
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class NamedExportRecoveryTest {
    private val activation = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000001", 1)
    private val first = NamedExportTicket(activation, JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000011"))
    private val second = NamedExportTicket(activation, JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000012"))

    @Test fun coalescesStartupAndContinuesOnlyAfterTheNextPassIsAdmitted() = runBlocking {
        val read = mutableListOf<Long?>()
        val offered = mutableListOf<NamedExportTicket>()
        val passed = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val delivered = CompletableDeferred<Unit>()
        val scannedTail = CompletableDeferred<Unit>()
        val walk = NamedExportRecovery(this, { activation }, { _, cursor, limit ->
            assertEquals(32, limit)
            read += cursor
            when (cursor) {
                null -> NamedExportRecovery.Window(listOf(first), 32)
                32L -> NamedExportRecovery.Window(listOf(second), null, 33)
                else -> {
                    scannedTail.complete(Unit)
                    NamedExportRecovery.Window(emptyList(), null)
                }
            }
        }, { ticket ->
            offered += ticket
            if (ticket == second) delivered.complete(Unit)
        }, pause = { passed.complete(Unit); resume.await() })
        try {
            walk.request(activation)
            withTimeout(1_000) { passed.await() }
            repeat(5) { walk.request(activation) }
            assertEquals(listOf<Long?>(null), read)
            assertEquals(listOf(first), offered)
            resume.complete(Unit)
            withTimeout(1_000) { delivered.await() }
            withTimeout(1_000) { scannedTail.await() }
            assertEquals(listOf(null, 32L, 33L), read)
            assertEquals(listOf(first, second), offered)
        } finally { walk.worker.cancelAndJoin() }
    }

    @Test fun failureRetainsProgressWithinTheCurrentWindow() = runBlocking {
        val read = mutableListOf<Long?>()
        val offered = mutableListOf<NamedExportTicket>()
        val failed = CompletableDeferred<Unit>()
        val delivered = CompletableDeferred<Unit>()
        var failOnce = true
        val walk = NamedExportRecovery(this, { activation }, { _, cursor, _ ->
            read += cursor
            NamedExportRecovery.Window(listOf(first, second), null)
        }, { ticket ->
            offered += ticket
            if (ticket == second && failOnce) {
                failOnce = false
                failed.complete(Unit)
                throw IOException("synthetic scheduler refusal")
            }
            if (ticket == second) delivered.complete(Unit)
        })
        try {
            walk.request(activation)
            withTimeout(1_000) { failed.await() }
            walk.request(activation)
            withTimeout(1_000) { delivered.await() }
            assertEquals(listOf<Long?>(null), read)
            assertEquals(listOf(first, second, second), offered)
        } finally { walk.worker.cancelAndJoin() }
    }

    @Test fun aSingleSignalStopsBeforeDrainingTheBacklogAndTheNextSignalResumes() = runBlocking {
        val reads = mutableListOf<Long?>()
        val walk = NamedExportRecovery(this, { activation }, { _, cursor, _ ->
            reads += cursor
            if (cursor == 128L) NamedExportRecovery.Window(listOf(second), null, 129)
            else NamedExportRecovery.Window(emptyList(), (cursor ?: 0) + 32)
        }, { }, pause = {})
        try {
            walk.request(activation)
            yield()
            assertEquals(listOf(null, 32L, 64L, 96L), reads)
            walk.request(activation)
            yield()
            assertEquals(listOf(null, 32L, 64L, 96L, 128L), reads)
        } finally { walk.worker.cancelAndJoin() }
    }
}
