package app.pristinepage.provider

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.PristinePageApplication
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import java.io.File
import java.io.FileInputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runtime capability gate for the three active publication models on a debug package.
 * DR-Net is bundled and inventoried but is not selected by the standard GC-only runtime.
 *
 * The release package now opens its private library on the tested API 28 guest and has
 * its own release-targeted PrivateSourceScopeTest. This focused test remains the
 * debug-package capability witness for the same production import/availability paths.
 * The model directory is a test argument; no model bytes are in Git or in the
 * default/debug APK.
 */
@RunWith(AndroidJUnit4::class)
class PublicationModelRuntimeTest {
    @Test
    fun importedModelsBecomeReadyForDetectionCurveAndAppearance() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val directory = File(InstrumentationRegistry.getArguments().getString("modelDir") ?: "/data/local/tmp/pp-models")
        val services = app.services
        val appearance = checkNotNull(services.providerAppearanceRuntime()) { "appearance runtime missing" }
        val neural = NeuralPageDetection.open(app, services.budget, appearance)

        neural.importModel(checkpoint = {}, source = { FileInputStream(File(directory, "docquadnet256_trained_opset17.ort")) })
        neural.importCurvedModel(checkpoint = {}, source = { FileInputStream(File(directory, "uvdoc-inference.onnx")) })
        appearance.importModel(checkpoint = {}, source = { FileInputStream(File(directory, "gcdrnet_gcnet_sim.onnx")) })

        assertEquals(NeuralPageDetection.Availability.READY, neural.availability())
        assertEquals(NeuralPageDetection.Availability.READY, neural.curvedAvailability())
        assertEquals(NeuralPageDetection.Availability.READY, neural.appearanceAvailability())
        assertEquals(ProviderAppearanceRuntime.Availability.READY, appearance.availability())
    }
}
