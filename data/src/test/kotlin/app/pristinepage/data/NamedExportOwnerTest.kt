package app.pristinepage.data

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.FileOperationOwners
import app.pristinepage.data.repository.LeaseOwnerState
import app.pristinepage.data.repository.NamedAlbumExports
import app.pristinepage.data.repository.NamedExportDisposition
import app.pristinepage.data.repository.NamedExportTicket
import app.pristinepage.data.repository.shouldOfferNamedWake
import java.nio.channels.FileChannel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NamedExportOwnerTest {
    @get:Rule val scratch = TemporaryFolder.builder().assureDeletion().build()

    @Test fun anUnpublishedAttemptCannotCreateAnotherOwnerRecord() = runBlocking {
        val root = scratch.newFolder()
        val owners = FileOperationOwners(root)
        val job = JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000033")
        try {
            assertFalse(owners.namedAttemptOccupied(job, 1))
            val first = reserveThenFailLease(owners, job)
            assertTrue(FileOperationOwners(root).namedAttemptOccupied(job, 1))
            assertFalse(owners.namedAttemptOccupied(job, 2))
            val records = root.resolve("ownership/operations")
            val firstMarker = records.resolve("$first.owner")
            val firstBytes = firstMarker.readBytes()
            var duplicateInvocations = 0
            repeat(4) {
                val refusal = runCatching { owners.runNamedAttempt(job, 1) { duplicateInvocations++ } }
                    .exceptionOrNull() as RepositoryFailure
                assertEquals("named_export_owner_slot_spent", refusal.error.safeMessageKey)
                assertEquals(OperationErrorCode.REVISION_CONFLICT, refusal.error.code)
                assertFalse(refusal.error.retryable)
            }
            assertEquals(0, duplicateInvocations)
            assertEquals(LeaseOwnerState.ENDED, owners.state(first))
            assertEquals(listOf(firstMarker.name), checkNotNull(records.list()).toList())
            assertArrayEquals(firstBytes, firstMarker.readBytes())
            val second = owners.runNamedAttempt(job, 2) { it }
            assertNotEquals(first, second)
            assertEquals(setOf(firstMarker.name, "$second.owner"), checkNotNull(records.list()).toSet())
        } finally {
            // This pool belongs only to the unique test root. Release its process-lifetime lock before deleting the fixture tree.
            val pool = owners.javaClass.getDeclaredField("pool").apply { isAccessible = true }.get(owners)
            val lifetime = pool.javaClass.getDeclaredField("lifetime").apply { isAccessible = true }.get(pool)
            if (lifetime != null) {
                val channel = lifetime.javaClass.getDeclaredField("channel").apply { isAccessible = true }.get(lifetime) as FileChannel
                channel.close()
            }
        }
    }

    private suspend fun reserveThenFailLease(owners: FileOperationOwners, job: JobId): String {
        var recorded = ""
        val failure = IllegalStateException("Synthetic failure before the Room lease commit")
        val result = runCatching {
            owners.runNamedAttempt(job, 1) {
                assertEquals(LeaseOwnerState.ALIVE, owners.state(it))
                recorded = it
                throw failure
            }
        }
        val observed = checkNotNull(result.exceptionOrNull())
        assertEquals(failure.javaClass, observed.javaClass)
        assertEquals(failure.message, observed.message)
        // Coroutine stack-trace recovery may return a copy whose cause is the original exception.
        assertSame(failure, if (observed === failure) observed else observed.cause)
        return recorded
    }

    @Test fun diskAdmissionMustCoverScratchAndThePrivateArtifactTogether() {
        val bothCaps = 512L * 1024 * 1024
        assertFalse(NamedAlbumExports.jpegDiskAdmitted(bothCaps, bothCaps))
        assertFalse(NamedAlbumExports.jpegDiskAdmitted(Long.MAX_VALUE, 0))
        assertTrue(NamedAlbumExports.jpegDiskAdmitted(bothCaps + 1024 * 1024, bothCaps + 1024 * 1024))
    }

    @Test fun recurringWakeWindowsSuppressOnlyPositivelyBlockedOwners() = runBlocking {
        val activation = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000001", 1)
        val blocked = NamedExportTicket(activation, JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000011"))
        val pending = NamedExportTicket(activation, JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000022"))
        val busy = NamedExportTicket(activation, JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000033"))
        val window = listOf(blocked, pending, busy)
        repeat(2) {
            val wakeable = window.filter { candidate ->
                candidate.shouldOfferNamedWake { ticket ->
                    when (ticket) {
                        blocked -> NamedExportDisposition.OWNER_SLOT_BLOCKED
                        pending -> NamedExportDisposition.PENDING
                        else -> throw RepositoryFailure(OperationError(
                            OperationErrorCode.REVISION_CONFLICT, true, "ordinary_derived_store_busy", ticket.jobId.value,
                        ))
                    }
                }
            }
            assertEquals(listOf(pending, busy), wakeable)
        }
    }
}
