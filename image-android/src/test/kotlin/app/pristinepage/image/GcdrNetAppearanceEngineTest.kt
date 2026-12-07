package app.pristinepage.image

import app.pristinepage.core.image.GcdrNetGcField
import app.pristinepage.core.image.ProtectionMask
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.ProviderReference
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import app.pristinepage.image.render.AppearanceEngine
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GcdrNetAppearanceEngineTest {
    private val source = SourceBinding("a".repeat(64), PixelSize(4, 4), "srgb-v1")
    private val reference: ProviderReference = GcdrNetGc.reference

    private fun recipe(strength: Double = GcdrNetGc.MEDIUM, appearance: AppearanceRecipe = provider(strength)): Recipe =
        Recipe(geometry = GeometryRecipe.None(source), appearance = appearance)

    private fun provider(strength: Double = GcdrNetGc.MEDIUM, profile: String = reference.profileSha256): AppearanceRecipe.ProviderAppearanceV1 =
        AppearanceRecipe.ProviderAppearanceV1(
            reference.providerId, reference.contractVersion, reference.assetSha256, reference.variantId, profile, strength,
        )

    private fun image(): RgbImage = RgbImage(4, 4, 12, ByteArray(48) { index -> when {
        index < 3 -> 100.toByte()
        else -> 150.toByte()
    } })

    private class FakeRuntime(
        var available: ProviderAppearanceRuntime.Availability = ProviderAppearanceRuntime.Availability.READY,
        var fail: Boolean = false,
        var error: Exception? = null,
    ) : ProviderAppearanceRuntime {
        override val reference: ProviderReference = GcdrNetGc.reference
        override val runtime: String = GcdrNetGc.RUNTIME
        override val precision: String = GcdrNetGc.PRECISION
        override val assetBytes: Long = GcdrNetGc.ASSET_BYTES
        var rendered = 0
        override fun availability(checkpoint: () -> Unit): ProviderAppearanceRuntime.Availability = available
        override fun importModel(checkpoint: () -> Unit, source: () -> InputStream) = Unit
        override fun workspaceBytes(width: Int, height: Int): Long = GcdrNetGc.workspaceBytes(width, height)
        override fun render(input: RgbImage, recipe: AppearanceRecipe.ProviderAppearanceV1, protection: ProtectionMask?, checkpoint: () -> Unit): RgbImage {
            rendered++
            error?.let { throw it }
            if (fail) throw CancellationException("stop")
            return GcdrNetGcField.compose(input, floatArrayOf(.5f, .5f, .5f), 1, 1, recipe.strength, protection, autoProtect = false)
        }
    }

    @Test
    fun providerStepUsesTheFrozenStageAndReturnsOneComposition() {
        val runtime = FakeRuntime()
        val engine = AppearanceEngine(ImageAllocationBudget(128L * 1024 * 1024), runtime)
        image().use { input ->
            engine.render(input, recipe(), null) { }.use { result ->
                assertEquals("OK", result.stages.single().outcome)
                assertEquals("gcdr_gc", result.stages.single().stageId)
                assertEquals("gcdr_gc", result.stages.single().provider?.id)
                assertEquals(1, runtime.rendered)
                assertEquals(150, result.image!!.getUnsigned(0, 0, 0))
            }
        }
    }

    @Test
    fun missingOrUnsupportedProviderIsRefusedWithoutClassicalSubstitution() {
        image().use { input ->
            val missing = AppearanceEngine(ImageAllocationBudget(128L * 1024 * 1024), null)
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, assertThrows(RepositoryFailure::class.java) {
                missing.render(input, recipe(), null) {} }.error.code)
            val unavailable = AppearanceEngine(ImageAllocationBudget(128L * 1024 * 1024), FakeRuntime(ProviderAppearanceRuntime.Availability.NEEDS_MODEL))
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, assertThrows(RepositoryFailure::class.java) {
                unavailable.render(input, recipe(), null) {} }.error.code)
            val wrong = AppearanceEngine(ImageAllocationBudget(128L * 1024 * 1024), FakeRuntime())
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, assertThrows(RepositoryFailure::class.java) {
                wrong.render(input, recipe(appearance = provider(profile = "b".repeat(64))), null) {} }.error.code)
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, assertThrows(RepositoryFailure::class.java) {
                wrong.render(input, recipe(strength = 0.75), null) {} }.error.code)
            assertEquals(0, (wrong.provider as FakeRuntime).rendered)
        }
    }

    @Test
    fun providerCannotBeStackedWithExternalFinishing() {
        image().use { input ->
            val engine = AppearanceEngine(ImageAllocationBudget(128L * 1024 * 1024), FakeRuntime())
            val stacked = recipe().copy(detail = app.pristinepage.core.recipe.DetailRecipe.LumaDetail7V1())
            assertEquals(OperationErrorCode.INVALID_INPUT, assertThrows(RepositoryFailure::class.java) {
                engine.render(input, stacked, null) {} }.error.code)
        }
    }

    @Test
    fun providerStorageFailureIsReportedAsUnavailableAndKeepRetainsTheStageInput() {
        val inputBytes = ByteArray(48) { index -> when {
            index < 3 -> 100.toByte()
            else -> 150.toByte()
        } }
        val storage = RepositoryFailure(app.pristinepage.data.model.OperationError(
            OperationErrorCode.STORAGE_FAILED, true, "model_store_failed", null,
        ))
        RgbImage(4, 4, 12, inputBytes).use { input ->
            val engine = AppearanceEngine(ImageAllocationBudget(128L * 1024 * 1024), FakeRuntime(error = storage))
            engine.render(input, recipe(), null, app.pristinepage.core.pipeline.FallbackPolicy.KEEP_STAGE_INPUT) { }.use { result ->
                assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, result.failure?.code)
                assertEquals("FAILED_PROVIDER_UNAVAILABLE", result.stages.single().outcome)
                org.junit.Assert.assertArrayEquals(inputBytes, result.image!!.toPackedByteArray())
            }
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, assertThrows(RepositoryFailure::class.java) {
                engine.render(input, recipe(), null) {}
            }.error.code)
        }
    }

    @Test
    fun providerWorkspaceIsChargedAndCancellationPropagates() {
        val budget = ImageAllocationBudget(128L * 1024 * 1024)
        val engine = AppearanceEngine(budget, FakeRuntime())
        assertTrue(AppearanceEngine.ordinaryCharge(recipe(), PixelSize(4, 4), engine.provider) > 64L * 1024 * 1024)
        image().use { input ->
            assertThrows(CancellationException::class.java) {
                AppearanceEngine(ImageAllocationBudget(128L * 1024 * 1024), FakeRuntime(fail = true)).render(input, recipe(), null) {}
            }
        }
    }
}
