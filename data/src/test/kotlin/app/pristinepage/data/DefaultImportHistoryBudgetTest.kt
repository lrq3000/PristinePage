package app.pristinepage.data

import app.pristinepage.data.library.DefaultImportHistoryBudget
import java.io.IOException
import org.junit.Assert.assertThrows
import org.junit.Test

class DefaultImportHistoryBudgetTest {
    @Test fun theLastReceivableAttemptFitsAndDoesNotOverrunHistory() {
        val almostFull = DefaultImportHistoryBudget(retainedAttempts = 127)
        almostFull.chargeRetainedEvidence(133_689_344)
        almostFull.requireNextSlot()
        almostFull.requireCandidate(4096)
        assertThrows(IOException::class.java) { almostFull.requireCandidate(4608) }
    }

    @Test fun readableFullHistoryDoesNotAdmitANewAttempt() {
        val full = DefaultImportHistoryBudget(retainedAttempts = 128)
        full.chargeRetainedEvidence(134_217_728)
        assertThrows(IOException::class.java) { full.chargeRetainedEvidence(1) }
        assertThrows(IOException::class.java) { full.requireNextSlot() }
    }

    @Test fun aFailedChargeDoesNotConsumeRemainingReadBudget() {
        val budget = DefaultImportHistoryBudget(retainedAttempts = 2)
        budget.chargeRetainedEvidence(134_217_727)
        assertThrows(IOException::class.java) { budget.chargeRetainedEvidence(2) }
        budget.chargeRetainedEvidence(1)
        assertThrows(IOException::class.java) { budget.chargeRetainedEvidence(1) }
    }
}
