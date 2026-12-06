package app.pristinepage.image.provider

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.render.GeometryEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Optional real CPU graph parity. probe_uvdoc_cpu.py generates synthetic tensor witnesses; neither weights nor outputs are packaged by this test. */
class UvDocCpuParityTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()

    @Test fun wrapperMatchesDesktopGraphInputAndCorrectedPixelsAndRemovalRefusesReplay() {
        val folder = System.getenv("PRISTINEPAGE_UVDOC_WRAPPER_FIXTURE")
        val weight = System.getenv("PRISTINEPAGE_UVDOC_ASSET")
        assumeNotNull(folder, weight)
        val fixture = File(checkNotNull(folder))
        val spec = ProviderRegistry.uvDoc.asset.copy(peakInferenceBytes = UvDocRenderer.NATIVE_BYTES)
        val store = ModelAssetStore(temp.root.toPath().resolve("models"))
        store.install(spec) { File(checkNotNull(weight)).inputStream() }
        val registry = ProviderRegistry(store, listOf(ProviderRegistry.uvDoc.copy(asset = spec))) { true }
        assertTrue(registry.states().single().selectable)
        val size = PixelSize(131, 97)
        val binding = SourceBinding("a".repeat(64), size, "synthetic-rgb")
        fun plane(name: String): FloatArray {
            val bytes = File(fixture, name).readBytes()
            assertEquals(size.pixelCount * 12, bytes.size.toLong())
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(buffer.remaining()).also { buffer.get(it) }
        }
        val budget = ImageAllocationBudget(100L * 1024 * 1024)
        val engine = GeometryEngine(budget, UvDocRenderer({ store }, spec) { _, input, extent, _ ->
            assertEquals(size, extent)
            assertArrayEquals(plane("input.f32le"), input, 0f)
            plane("output.f32le")
        })
        val recipe = PaddleUvDoc.fullPage(binding)
        val output = OutputSpec(size, RenderPurpose.PREVIEW)
        RgbImage(size.width, size.height, size.width * 3, File(fixture, "oriented.rgb8").readBytes()).use { source ->
            engine.render(source, binding, recipe, output, null, null) {}.use {
                assertArrayEquals(File(fixture, "rectified.rgb8").readBytes(), it.image.toPackedByteArray())
                // Removing model bytes cannot change an already verified, independently owned rendition.
                store.remove(spec)
                assertFalse(registry.states().single().selectable)
                assertArrayEquals(File(fixture, "rectified.rgb8").readBytes(), it.image.toPackedByteArray())
                val failure = assertThrows(app.pristinepage.data.model.RepositoryFailure::class.java) {
                    engine.render(source, binding, recipe, output, null, null) {}
                }
                assertEquals(app.pristinepage.data.model.OperationErrorCode.PROVIDER_UNAVAILABLE, failure.error.code)
            }
        }
        assertEquals(0L, budget.usedBytes)
    }
}
