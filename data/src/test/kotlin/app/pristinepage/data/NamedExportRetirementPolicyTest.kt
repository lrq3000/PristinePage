package app.pristinepage.data

import app.pristinepage.data.repository.LeaseOwnerState
import app.pristinepage.data.repository.cancellationLeaseStillCurrent
import app.pristinepage.data.repository.cancellationMayClearLease
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure policy witnesses for the cancellation/retirement owner race; the atomic SQL gate remains the authority. */
class NamedExportRetirementPolicyTest {
    @Test fun onlyAnAbsentOrPositivelyEndedOwnerCanBeCleared() {
        assertTrue(cancellationMayClearLease(null, null))
        assertTrue(cancellationMayClearLease("owner", LeaseOwnerState.ENDED))
        assertFalse(cancellationMayClearLease("owner", LeaseOwnerState.ALIVE))
        assertFalse(cancellationMayClearLease("owner", LeaseOwnerState.UNKNOWN))
    }

    @Test fun aChangedLeaseRowInvalidatesTheEndedObservation() {
        assertTrue(cancellationLeaseStillCurrent("owner", 10L, 2L, "owner", 10L, 2L))
        assertFalse("A retry that reclaimed the slot must not be cleared", cancellationLeaseStillCurrent("owner", 10L, 2L, "new-owner", 20L, 3L))
        assertFalse("A renewed deadline alone must invalidate the observation", cancellationLeaseStillCurrent("owner", 10L, 2L, "owner", 11L, 2L))
        assertFalse("A new attempt alone must invalidate the observation", cancellationLeaseStillCurrent("owner", 10L, 2L, "owner", 10L, 3L))
    }
}
