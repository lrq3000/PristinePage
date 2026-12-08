package app.pristinepage.editor

import app.pristinepage.image.provider.NeuralPageDetection.Availability
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The standard build must never turn a missing model, a damaged model, a device
 * refusal and a runtime failure into the same hidden state. This is the single
 * mapping used by all three neural entries.
 */
class NeuralUiActionTest {
    @Test
    fun aMissingOrDamagedModelAlwaysOffersProvisioning() {
        assertEquals(NeuralUiAction.IMPORT, neuralUiAction(Availability.NEEDS_MODEL))
        assertEquals(NeuralUiAction.REPAIR, neuralUiAction(Availability.INVALID_MODEL))
    }

    @Test
    fun readyAndRefusedStatesRemainDistinct() {
        assertEquals(NeuralUiAction.READY, neuralUiAction(Availability.READY))
        assertEquals(NeuralUiAction.MEMORY, neuralUiAction(Availability.INSUFFICIENT_MEMORY))
        assertEquals(NeuralUiAction.UNSUPPORTED, neuralUiAction(Availability.UNSUPPORTED))
        assertEquals(NeuralUiAction.UNAVAILABLE, neuralUiAction(Availability.UNAVAILABLE))
    }

    @Test
    fun loadingIsNotMistakenForARefusal() {
        assertEquals(NeuralUiAction.LOADING, neuralUiAction(null))
    }
}
