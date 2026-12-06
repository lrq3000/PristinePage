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
    private val binding = SourceBinding("a".repeat(64), PixelSize(6, 6), "test")
    private val recipe = PaddleUvDoc.fullPage(binding).copy(crop = RectPx(1, 2, 4, 4))
    private val output = OutputSpec(PixelSize(3, 3), RenderPurpose.PREVIEW)
    private fun source() = RgbImage(6, 6, 18, ByteArray(108) { it.toByte() })
    private fun install() = store.install(spec) { "hello".byteInputStream() }
    private fun engine(inference: UvDocInference) = GeometryEngine(budget, UvDocRenderer(store::acquire, spec, inference))
    // The portable renderer boundary consumes a real tiny store asset with its own matching hash. Only the pinned integration fixture goes through successful application identity admission.
    private fun renderFixture(source: RgbImage, inference: UvDocInference, checkpoint: () -> Unit = {}): app.pristinepage.image.render.GeometryRaster {
        val renderer = UvDocRenderer(store::acquire, spec, inference)
        val fixture = recipe.copy(provider = recipe.provider.copy(assetSha256 = spec.sha256))
        return renderer.acquireFor(fixture, checkpoint).use { renderer.render(it, source, fixture, output.size, budget, {}, checkpoint) }
    }

    @Test fun fullPhonePageUsesBoundedModelWorkspaceForPreview() {
        val full = PaddleUvDoc.fullPage(binding.copy(sourceSize = PixelSize(4000, 3000)))
        assertEquals(PixelSize(712, 534), PaddleUvDoc.workingSize(full))
        assertEquals(PixelSize(4000, 3000), PaddleUvDoc.workingSize(full.copy(provider = PaddleUvDoc.nativeReference)))
        val portrait = PaddleUvDoc.fullPage(binding.copy(sourceSize = PixelSize(1025, 2048)))
        assertEquals(PixelSize(356, 712), PaddleUvDoc.workingSize(portrait))
        assertTrue("12MP preview must fit the shared ledger after releasing the authenticated source",
            GeometryEngine.ordinaryCharge(full, PixelSize(1024, 768)) < 192L * 1024 * 1024)
    }

    @Test fun differentLeasedAssetCannotBeReportedAsThePinnedModel() {
        install()
        val engine = engine { _, input, _, _ -> input }
        source().use { source ->
            val failure = assertThrows(RepositoryFailure::class.java) {
                engine.render(source, binding, recipe, output, null, null) {}.close()
            }
            assertEquals("uvdoc_asset_identity_mismatch", failure.error.safeMessageKey)
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun directRendererRejectsMismatchedLeaseWithTypedUnavailable() {
        val renderer = UvDocRenderer(store::acquire, spec) { _, _, _, _ -> error("wrong lease reached inference") }
        source().use { source ->
            ModelAssetStore.Lease(temp.root.toPath(), spec.copy(version = 2)) {}.use { lease ->
                val failure = assertThrows(RepositoryFailure::class.java) {
                    renderer.render(lease, source, recipe, output.size, budget, {}, {}).close()
                }
                assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, failure.error.code)
                assertEquals("uvdoc_asset_identity_mismatch", failure.error.safeMessageKey)
            }
        }
    }

    @Test fun nativeCropInputAndDecodedImageUseDifferentAxisAndChannelConventionsExactlyOnce() {
        install()
        val inference = UvDocInference { _, input, size, _ ->
            assertEquals(PixelSize(4, 4), size)
            assertEquals(48, input.size)
            assertEquals(41f / 255, input[0], 0f)
            assertEquals(40f / 255, input[16], 0f)
            assertEquals(39f / 255, input[32], 0f)
            assertEquals(59f / 255, input[4], 0f)
            FloatArray(48) { i -> when (i / 16) {
                0 -> 1f
                1 -> .5f // Source uint8 cast truncates to 127.
                else -> (i % 16) * 2f / 255
            } }
        }
        source().use { source ->
            renderFixture(source, inference).use {
                assertEquals(3, it.image.width); assertEquals(3, it.image.height)
                assertEquals(2, it.image.getUnsigned(0, 0, 0))
                assertEquals(15, it.image.getUnsigned(1, 1, 0))
                assertEquals(28, it.image.getUnsigned(2, 2, 0))
                assertEquals(127, it.image.getUnsigned(1, 1, 1)); assertEquals(255, it.image.getUnsigned(1, 1, 2))
                assertEquals(spec.sha256, it.stage.provider!!.assetSha256)
                assertEquals(PixelSize(4, 4), it.stage.inputSize)
                assertTrue("VARIANT_${recipe.provider.variantId}" in it.stage.warningCodes)
                assertTrue("PROFILE_SHA256_${recipe.provider.profileSha256}" in it.stage.warningCodes)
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
            val never = UvDocInference { _, _, _, _ -> error("Absent/corrupt bytes reached inference") }
            fun unavailable() = assertEquals("uvdoc_model_unavailable", assertThrows(RepositoryFailure::class.java) {
                renderFixture(source, never)
            }.error.safeMessageKey)
            unavailable()
            install()
            refused(recipe.copy(outputQuarterTurns = 2))
            assertEquals(OperationErrorCode.INVALID_INPUT, assertThrows(RepositoryFailure::class.java) {
                engine.render(source, binding, recipe, output.copy(size = PixelSize(2, 4)), null, null) {}
            }.error.code)
            refused(recipe.copy(provider = recipe.provider.copy(profileSha256 = "b".repeat(64))))
            ProtectionMask(6, 6, FloatArray(36)).use { refused(mask = it) }
            store.acquire(spec).use { java.nio.file.Files.write(it.path, "HELLO".encodeToByteArray()) }
            unavailable()
            store.remove(spec)
            unavailable()
        }
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun runtimeFailureOrBudgetRefusalLeavesNoPartialImageAndAllowsAnotherLease() {
        install()
        source().use { source ->
            val failing = UvDocInference { _, _, _, _ -> uvDocFailure(OperationErrorCode.PROCESSING_FAILED, "uvdoc_inference_failed") }
            assertEquals("uvdoc_inference_failed", assertThrows(RepositoryFailure::class.java) {
                renderFixture(source, failing)
            }.error.safeMessageKey)
            budget.reserve(budget.capacityBytes - UvDocRenderer.retainedBytes(output.size)).use {
                assertEquals(OperationErrorCode.RESOURCE_LIMIT, assertThrows(RepositoryFailure::class.java) {
                    renderFixture(source, failing)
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
                val inference = UvDocInference { _, _, _, _ -> bad }
                assertEquals(OperationErrorCode.PROCESSING_FAILED, assertThrows(RepositoryFailure::class.java) {
                    renderFixture(source, inference)
                }.error.code)
                assertEquals(0L, budget.usedBytes)
            }
            var returned = false
            var postRunCheckpoints = 0
            val inference = UvDocInference { _, _, _, _ -> returned = true; FloatArray(48) }
            assertThrows(CancellationException::class.java) {
                renderFixture(source, inference) {
                    if (returned && ++postRunCheckpoints == 3) throw CancellationException("second decoded row")
                }
            }
            assertEquals(3, postRunCheckpoints)
        }
        assertEquals(0L, budget.usedBytes)
        store.remove(spec)
    }
}
