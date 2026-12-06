package app.pristinepage.image.provider

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.*
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.CommittedSource
import app.pristinepage.data.repository.CommittedSources
import app.pristinepage.image.decode.*
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.image.render.DefaultRenderCoordinator
import app.pristinepage.image.render.GeometryEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Optional real CPU graph parity. probe_uvdoc_cpu.py generates synthetic tensor witnesses; neither weights nor outputs are packaged by this test. */
class UvDocCpuParityTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()

    @Test fun wrapperMatchesDesktopGraphInputAndCorrectedPixelsAndRemovalRefusesReplay() = runTest {
        val folder = System.getenv("PRISTINEPAGE_UVDOC_WRAPPER_FIXTURE")
        val weight = System.getenv("PRISTINEPAGE_UVDOC_ASSET")
        assumeNotNull(folder, weight)
        val fixture = File(checkNotNull(folder))
        val spec = ProviderRegistry.uvDoc.asset.copy(peakInferenceBytes = UvDocRenderer.NATIVE_BYTES)
        val store = ModelAssetStore(temp.root.toPath().resolve("models"))
        store.install(spec) { File(checkNotNull(weight)).inputStream() }
        val registry = ProviderRegistry(store, listOf(ProviderRegistry.uvDoc.copy(asset = spec))) { true }
        assertTrue(registry.states().single().selectable)
        val sourceSize = PixelSize(4000, 3000)
        val working = PixelSize(712, 534)
        val binding = SourceBinding("a".repeat(64), sourceSize, "synthetic-rgb")
        fun plane(name: String): FloatArray {
            val bytes = File(fixture, name).readBytes()
            assertEquals(working.pixelCount * 12, bytes.size.toLong())
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(buffer.remaining()).also { buffer.get(it) }
        }
        val budget = ImageAllocationBudget(192L * 1024 * 1024)
        var decodes = 0
        var runs = 0
        val engine = GeometryEngine(budget, UvDocRenderer({ store }, spec) { _, input, extent, _ ->
            runs++
            assertEquals(working, extent)
            assertEquals(GeometryEngine.ordinaryCharge(PaddleUvDoc.fullPage(binding), PixelSize(1024, 768)), budget.usedBytes)
            assertArrayEquals(plane("input.f32le"), input, 0f)
            plane("output.f32le")
        })
        val id = SourceId(UUID.randomUUID().toString())
        val info = SourceInspection("image/jpeg", sourceSize, sourceSize, 1, null, binding.orientationColorConversionVersion, binding.sourcePixelHash)
        val rgb = File(fixture, "oriented.rgb8")
        val committed = CommittedSource(id, SourceBlobId(UUID.randomUUID().toString()), "b".repeat(64), 4_000_000L, info, rgb)
        // Android file decoding is substituted. Its real full-resolution admission remains held through authenticated source consumption.
        val decoder = SourceDecoder(CommittedSources { committed }, SourceFileDecoder { file, expectedHash ->
            decodes++
            val permit = DecodeAdmission(budget).admit(committed.byteCount, 4000, 3000, 1)
            try { DecodedSource(info, RgbImage(4000, 3000, 12000, file.readBytes()), permit, expectedHash) }
            catch (failure: Throwable) { permit.close(); throw failure }
        })
        val coordinator = DefaultRenderCoordinator(decoder, engine, AppearanceEngine(budget), Dispatchers.Unconfined)
        val request = RenderRequest(id.value, binding.sourcePixelHash, UUID.randomUUID().toString(), 1,
            Recipe(geometry = PaddleUvDoc.fullPage(binding)), OutputSpec(PixelSize(1024, 768), RenderPurpose.PREVIEW), 1, null, FallbackPolicy.KEEP_STAGE_INPUT)
        val expected = File(fixture, "rectified.rgb8").readBytes()
        coordinator.render(request).use {
            assertEquals(RenderStatus.OK, it.status)
            assertArrayEquals(expected, it.image!!.toPackedByteArray())
            val stage = it.stages.single { s -> s.provider != null }
            assertEquals(sourceSize, stage.inputSize)
            assertEquals(spec.sha256, stage.provider!!.assetSha256)
            assertTrue("MODEL_INPUT_712x534" in stage.warningCodes)
            store.remove(spec)
            assertFalse(registry.states().single().selectable)
            assertArrayEquals(expected, it.image!!.toPackedByteArray())
            coordinator.render(request).use { replay ->
                assertEquals(RenderStatus.UNAVAILABLE, replay.status)
                assertNull(replay.image)
            }
        }
        assertEquals(2, decodes)
        assertEquals(1, runs)
        assertEquals(0L, budget.usedBytes)
    }
}
