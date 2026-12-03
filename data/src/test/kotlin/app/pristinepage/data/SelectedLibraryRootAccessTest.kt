package app.pristinepage.data

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryTreeProviderRows
import app.pristinepage.data.library.LibraryTreeUnavailable
import app.pristinepage.data.library.reconnectRecordedRecipe
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SelectedLibraryRootAccessTest {
    @Test fun noProviderCursorForTheRememberedTreeRequiresReconnectWithoutNominatingRecovery() {
        val activation = LibraryActivation("a31e9cb6-a174-4eca-93f1-d16052180fd3", 9)

        assertThrows(LibraryTreeUnavailable::class.java) {
            runBlocking {
                reconnectRecordedRecipe(activation, verifyRemembered = {
                    LibraryTreeProviderRows.read(null, maximum = 1) {}
                }, recoverVerified = { error("Unavailable root attempted to adopt a successor") })
            }
        }
    }

    @Test fun exactRememberedTipKeepsTheLibraryAndActivation() = runBlocking {
        val activation = LibraryActivation("a31e9cb6-a174-4eca-93f1-d16052180fd3", 9)
        assertEquals(activation, reconnectRecordedRecipe(activation, verifyRemembered = {}, recoverVerified = {
            error("The exact remembered tip attempted to adopt a successor")
        }))
    }

    @Test fun unrelatedIoFailureStillPropagatesWithoutNominatingRecovery() {
        val activation = LibraryActivation("a31e9cb6-a174-4eca-93f1-d16052180fd3", 9)
        val failed = IOException("The private working catalog could not be opened")
        val actual = assertThrows(IOException::class.java) {
            runBlocking {
                reconnectRecordedRecipe(activation, verifyRemembered = { throw failed },
                    recoverVerified = { error("An ordinary read failure attempted to adopt a successor") })
            }
        }
        assertSame(failed, actual)
    }

    @Test fun cancellationStillWinsWhenTheProviderReturnsNoCursor() {
        val canceled = CancellationException()
        assertSame(canceled, assertThrows(CancellationException::class.java) {
            LibraryTreeProviderRows.read(null, maximum = 1) { throw canceled }
        })
    }
}
