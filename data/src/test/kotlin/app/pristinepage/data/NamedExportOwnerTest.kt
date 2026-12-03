package app.pristinepage.data

import app.pristinepage.data.model.JobId
import app.pristinepage.data.repository.FileOperationOwners
import app.pristinepage.data.repository.LeaseOwnerState
import app.pristinepage.data.repository.NamedAlbumExports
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
            val first = owners.runNamedAttempt(job, 1) { owner ->
                assertEquals(LeaseOwnerState.ALIVE, owners.state(owner))
                owner
            }
            repeat(4) {
                assertTrue(runCatching {
                    owners.runNamedAttempt(job, 1) { error("A spent slot must not run again") }
                }.isFailure)
            }
            assertEquals(LeaseOwnerState.ENDED, owners.state(first))
            val records = root.resolve("ownership/operations")
            assertEquals(listOf("$first.owner"), checkNotNull(records.list()).toList())
            val second = owners.runNamedAttempt(job, 2) { it }
            assertNotEquals(first, second)
            assertEquals(2, checkNotNull(records.list()).size)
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

    @Test fun diskAdmissionMustCoverScratchAndThePrivateArtifactTogether() {
        val bothCaps = 512L * 1024 * 1024
        assertFalse(NamedAlbumExports.jpegDiskAdmitted(bothCaps, bothCaps))
        assertFalse(NamedAlbumExports.jpegDiskAdmitted(Long.MAX_VALUE, 0))
        assertTrue(NamedAlbumExports.jpegDiskAdmitted(bothCaps + 1024 * 1024, bothCaps + 1024 * 1024))
    }
}
