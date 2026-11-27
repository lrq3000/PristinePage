package app.pristinepage.library

import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryStartup.SelectedMoveStatus
import app.pristinepage.data.library.LibraryActivation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryStorageRoutingTest {
    private val active = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000001", 2)

    @Test fun anExactRootOrTipRefusalRequiresReconnectEvenIfTheRecordedModesAreStillRetained() {
        val location = AndroidLibraryStartup.Location(active, "Synthetic folder", false)
        assertTrue(location.requiresLibraryReconnect(active))
        assertFalse(location.requiresLibraryReconnect(active.copy(number = 1)))
        assertFalse(location.requiresLibraryReconnect(null))
    }

    @Test fun missingRecordedAccessStillRequiresReconnectAndDoesNotApplyToDefault() {
        val folder = AndroidLibraryStartup.Location(active, "Synthetic folder", true)
        assertTrue(folder.requiresLibraryReconnect(null))
        assertFalse(AndroidLibraryStartup.Location(active, null, false).requiresLibraryReconnect(active))
    }

    @Test fun aLateSettingsReadCannotReplaceTheLocationOfANewerCutover() = runTest {
        val original = AndroidLibraryStartup.Location(active, null, false)
        val successor = AndroidLibraryStartup.Location(active.copy(number = 3), "Synthetic folder", false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = original))
        val held = CompletableDeferred<AndroidLibraryStartup.Location>()
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) { refreshStorageLocation(state) { held.await() } }
        state.value = state.value.copy(location = successor)
        held.complete(original)
        refresh.join()
        assertEquals(successor, state.value.location)
    }

    @Test fun aLateMoveStatusCannotSupplyRecoveryForAnotherActivation() = runTest {
        val old = AndroidLibraryStartup.Location(active, "First location", false)
        val next = AndroidLibraryStartup.Location(active.copy(number = 3), "Second location", false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = old))
        val held = CompletableDeferred<SelectedMoveStatus>()
        val operation = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) {
            refreshStorageLocation(state, readMove = { issued ->
                assertEquals(old.activation, issued)
                held.await()
            }) { old }
        }
        state.value = state.value.copy(location = next, moveStatus = SelectedMoveStatus.Clear)
        held.complete(SelectedMoveStatus.Recoverable(operation))
        refresh.join()
        assertEquals(next, state.value.location)
        assertEquals(SelectedMoveStatus.Clear, state.value.moveStatus)
    }

    @Test fun failedMoveStatusReadNeverReusesAnEarlierClearResult() = runTest {
        val old = AndroidLibraryStartup.Location(active, "Selected location", false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = old, moveStatus = SelectedMoveStatus.Clear))
        refreshStorageLocation(state, readMove = { throw java.io.IOException("Private Move status could not be established") }) { old }
        assertEquals(SelectedMoveStatus.Unavailable, state.value.moveStatus)
        assertEquals(old, state.value.location)
    }

    @Test fun defaultLocationDoesNotInspectSelectedMoveEvidence() = runTest {
        val state = MutableStateFlow(LibraryStorageViewModel.State())
        val location = AndroidLibraryStartup.Location(active, null, false)
        var reads = 0
        refreshStorageLocation(state, readMove = {
            reads++
            SelectedMoveStatus.Clear
        }) { location }
        assertEquals(location, state.value.location)
        assertEquals(0, reads)
        assertEquals(SelectedMoveStatus.Unavailable, state.value.moveStatus)
    }
}
