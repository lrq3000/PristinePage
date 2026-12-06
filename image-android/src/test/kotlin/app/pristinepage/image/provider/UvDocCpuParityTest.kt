package app.pristinepage.image.provider

import app.pristinepage.core.pipeline.*
import app.pristinepage.image.decode.ImageAllocationBudget
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.RandomAccessFile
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
        val working = PixelSize(712, 534)
        fun plane(name: String): FloatArray {
            val bytes = File(fixture, name).readBytes()
            assertEquals(working.pixelCount * 12, bytes.size.toLong())
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(buffer.remaining()).also { buffer.get(it) }
        }
        val budget = ImageAllocationBudget(192L * 1024 * 1024)
        var runs = 0
        var acquisitions = 0
        val renderer = UvDocRenderer({ requested, check -> acquisitions++; store.acquire(requested, check) }, spec) { _, input, extent, _ ->
            runs++
            assertEquals(working, extent)
            assertEquals(133_558_784L, budget.usedBytes)
            assertArrayEquals(plane("input.f32le"), input, 0f)
            plane("output.f32le")
        }
        val rgb = File(fixture, "oriented.rgb8")
        val phone = UvDocPhonePage(budget, renderer, rgb, beforeDecode = {
            assertEquals(ModelAssetFailure.IN_USE, assertThrows(ModelAssetException::class.java) { store.remove(spec) }.reason)
        }, pixels = rgb::readBytes)
        val coordinator = phone.coordinator
        val request = phone.request()
        val expected = File(fixture, "rectified.rgb8").readBytes()
        verifyReferenceJpeg(temp.newFolder("export"), phone, expected)
        coordinator.render(request).use {
            assertEquals(RenderStatus.OK, it.status)
            assertArrayEquals(expected, it.image!!.toPackedByteArray())
            val stage = it.stages.single { s -> s.provider != null }
            assertEquals(phone.size, stage.inputSize)
            assertEquals(spec.sha256, stage.provider!!.assetSha256)
            assertTrue("MODEL_INPUT_712x534" in stage.warningCodes)
            assertEquals(2, acquisitions)
            val installed = store.acquire(spec).use { lease -> lease.path.toFile() }
            RandomAccessFile(installed, "rw").use { file -> val first = file.read(); file.seek(0); file.write(first xor 255) }
            budget.reserve(budget.capacityBytes - budget.usedBytes).use {
                suspend fun unavailable() {
                    assertFalse(registry.states().single().selectable)
                    coordinator.render(request).use { replay ->
                        assertEquals(RenderStatus.UNAVAILABLE, replay.status)
                        assertEquals(listOf("uvdoc_model_unavailable"), replay.warnings)
                        assertNull(replay.image)
                    }
                }
                unavailable()
                store.remove(spec)
                unavailable()
            }
            assertArrayEquals(expected, it.image!!.toPackedByteArray())
        }
        assertEquals(2, phone.sourceLoads)
        assertEquals(2, phone.decodes)
        assertEquals(2, runs)
        assertEquals(0L, budget.usedBytes)
    }
}
