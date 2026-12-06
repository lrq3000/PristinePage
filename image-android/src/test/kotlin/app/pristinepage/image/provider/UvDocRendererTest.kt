package app.pristinepage.image.provider

import app.pristinepage.core.image.ProtectionMask
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RectPx
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.render.GeometryEngine
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UvDocRendererTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()
    private val store by lazy { ModelAssetStore(temp.root.toPath().resolve("models")) }
    private val spec = ModelAssetSpec("fixture", 1, 5, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", 256L)
    private val budget = ImageAllocationBudget(200_000)
    private val binding = SourceBinding("a".repeat(64), PixelSize(6, 4), "test")
    private val recipe = PaddleUvDoc.fullPage(binding).copy(crop = RectPx(1, 0, 4, 4))
    private val output = OutputSpec(PixelSize(2, 2), RenderPurpose.PREVIEW)
    private fun source() = RgbImage(6, 4, 18, ByteArray(72) { it.toByte() })
    private fun install() = store.install(spec) { "hello".byteInputStream() }
    private fun engine(inference: UvDocInference) = GeometryEngine(budget, UvDocRenderer({ store }, spec, inference))

    @Test fun nativeCropInputAndDecodedImageUseDifferentAxisAndChannelConventionsExactlyOnce() {
        install()
        val engine = engine { _, input, size, _ ->
            assertEquals(PixelSize(4, 4), size)
            assertEquals(48, input.size)
            assertEquals(5f / 255, input[0], 0f)
            assertEquals(4f / 255, input[16], 0f)
            assertEquals(3f / 255, input[32], 0f)
            assertEquals(23f / 255, input[4], 0f)
            FloatArray(48) { i -> when (i / 16) {
                0 -> 1f
                1 -> .5f // Source uint8 cast truncates to 127.
                else -> (i % 16) * 2f / 255
            } }
        }
        source().use { source ->
            engine.render(source, binding, recipe, output, null, null) {}.use {
                assertEquals(2, it.image.width); assertEquals(2, it.image.height)
                assertEquals(5, it.image.getUnsigned(0, 0, 0))
                assertEquals(25, it.image.getUnsigned(1, 1, 0))
                assertEquals(127, it.image.getUnsigned(1, 1, 1)); assertEquals(255, it.image.getUnsigned(1, 1, 2))
                assertEquals(PaddleUvDoc.reference.assetSha256, it.stage.provider!!.assetSha256)
                assertNull(it.protection); assertNull(it.coverage); assertTrue(budget.usedBytes > 0)
            }
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun missingOrRemovedAssetTurnsMasksAndWrongProfileNeverProduceReplacementPixels() {
        val engine = engine { _, _, _, _ -> error("unsupported input reached inference") }
        source().use { source ->
            fun refused(r: app.pristinepage.core.recipe.GeometryRecipe = recipe, mask: ProtectionMask? = null) =
                assertThrows(RepositoryFailure::class.java) { engine.render(source, binding, r, output, mask, null) {} }
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, refused().error.code)
            install()
            refused(recipe.copy(outputQuarterTurns = 2))
            assertEquals(OperationErrorCode.INVALID_INPUT, assertThrows(RepositoryFailure::class.java) {
                engine.render(source, binding, recipe, output.copy(size = PixelSize(2, 4)), null, null) {}
            }.error.code)
            refused(recipe.copy(provider = recipe.provider.copy(profileSha256 = "b".repeat(64))))
            ProtectionMask(6, 4, FloatArray(24)).use { refused(mask = it) }
            store.remove(spec)
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, refused().error.code)
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun runtimeFailureOrBudgetRefusalLeavesNoPartialImageAndAllowsAnotherLease() {
        install()
        source().use { source ->
            val failing = engine { _, _, _, _ -> uvDocFailure(OperationErrorCode.PROCESSING_FAILED, "uvdoc_inference_failed") }
            assertEquals("uvdoc_inference_failed", assertThrows(RepositoryFailure::class.java) {
                failing.render(source, binding, recipe, output, null, null) {}
            }.error.safeMessageKey)
            budget.reserve(budget.capacityBytes - UvDocRenderer.retainedBytes(output.size)).use {
                assertEquals(OperationErrorCode.RESOURCE_LIMIT, assertThrows(RepositoryFailure::class.java) {
                    failing.render(source, binding, recipe, output, null, null) {}
                }.error.code)
            }
        }
        assertEquals(0L, budget.usedBytes)
        store.remove(spec)
    }

    @Test fun invalidHeadOrCancellationAfterNativeWorkReleasesBothAssetAndBudget() {
        install()
        source().use { source ->
            for (bad in listOf(floatArrayOf(1f), FloatArray(48) { if (it == 2) Float.NaN else 1f })) {
                val engine = engine { _, _, _, _ -> bad }
                assertEquals(OperationErrorCode.PROCESSING_FAILED, assertThrows(RepositoryFailure::class.java) {
                    engine.render(source, binding, recipe, output, null, null) {}
                }.error.code)
                assertEquals(0L, budget.usedBytes)
            }
            var canceled = false
            val engine = engine { _, _, _, _ -> canceled = true; FloatArray(48) }
            assertThrows(CancellationException::class.java) {
                engine.render(source, binding, recipe, output, null, null) { if (canceled) throw CancellationException() }
            }
        }
        assertEquals(0L, budget.usedBytes)
        store.remove(spec)
    }
}
