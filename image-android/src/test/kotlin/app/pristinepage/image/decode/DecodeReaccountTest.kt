package app.pristinepage.image.decode

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.model.RepositoryFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The conservative full-source permit must be replaceable by the actually retained raster before a long downstream stage. */
class DecodeReaccountTest {
    @Test
    fun reaccountReplacesTheConservativePermitWithTheRetainedRaster() {
        val budget = ImageAllocationBudget(2_000_000)
        val permit = DecodeAdmission(budget).admit(10, 4, 4, 1)
        val full = budget.usedBytes
        assertEquals(DecodeAdmission.estimate(10, 4, 4, 1).bytes, full)
        permit.reaccount(48)
        assertEquals(48L, budget.usedBytes)
        permit.close()
        assertEquals(0L, budget.usedBytes)
    }

    @Test
    fun failedReaccountReleasesTheDecodePermitWithoutLeakingOrEscapingUncharged() {
        // Deterministically occupy the freed bytes between the close and the
        // replacement reserve. The permit closes its old token, a competing
        // consumer takes all but 30 bytes, and the replacement then fails.
        val budget = ImageAllocationBudget(1000)
        val old = budget.reserve(900)
        lateinit var competing: AutoCloseable
        val permit = DecodePermit(PixelSize(4, 4), 900, AutoCloseable {
            old.close()
            competing = budget.reserve(970)
        }, budget)
        assertEquals(900L, budget.usedBytes)
        assertThrows(RepositoryFailure::class.java) { permit.reaccount(48) }
        assertEquals(970L, budget.usedBytes)
        permit.close()
        assertEquals(970L, budget.usedBytes)
        competing.close()
        assertEquals(0L, budget.usedBytes)
    }
}
