package app.pristinepage.image.provider

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.*
import app.pristinepage.core.recipe.GeometryRecipe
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
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Reuse the production coordinator, source identity checks and full-size decode reservation in both always-on and private graph witnesses. */
internal class UvDocPhonePage(val budget: ImageAllocationBudget, renderer: UvDocRenderer, file: File,
    beforeDecode: () -> Unit = {}, pixels: () -> ByteArray) {
    val size = PixelSize(4000, 3000)
    val binding = SourceBinding("a".repeat(64), size, "synthetic-rgb")
    val full = PaddleUvDoc.fullPage(binding)
    var sourceLoads = 0
        private set
    var decodes = 0
        private set
    private val source = SourceId(UUID.randomUUID().toString())
    private val page = PageId(UUID.randomUUID().toString())
    private val info = SourceInspection("image/jpeg", size, size, 1, null, binding.orientationColorConversionVersion, binding.sourcePixelHash)
    val committed = CommittedSource(source, SourceBlobId(UUID.randomUUID().toString()), "b".repeat(64), 4_000_000L, info, file)
    private val decoder = SourceDecoder(CommittedSources { sourceLoads++; committed }, SourceFileDecoder { _, hash ->
        decodes++
        beforeDecode()
        val permit = DecodeAdmission(budget).admit(committed.byteCount, 4000, 3000, 1)
        try { DecodedSource(info, RgbImage(4000, 3000, 12000, pixels()), permit, hash) }
        catch (failure: Throwable) { permit.close(); throw failure }
    })
    val coordinator = DefaultRenderCoordinator(decoder, GeometryEngine(budget, renderer), AppearanceEngine(budget), Dispatchers.Unconfined)
    fun request(shape: GeometryRecipe.RoughCropDewarp = full, output: PixelSize = PixelSize(1024, 768)) =
        RenderRequest(source.value, binding.sourcePixelHash, page.value, 1, Recipe(geometry = shape),
            OutputSpec(output, RenderPurpose.PREVIEW), 1, null, FallbackPolicy.KEEP_STAGE_INPUT)
}

class UvDocCoordinatorTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()

    @Test fun missingOrCorruptAssetRefusesBeforeEvenOpeningTheSourceDespiteDecodePressure() = runTest {
        val budget = ImageAllocationBudget(128L shl 20)
        val spec = ProviderRegistry.uvDoc.asset.copy(peakInferenceBytes = UvDocRenderer.NATIVE_BYTES)
        val root = temp.newFolder("models")
        val store = ModelAssetStore(root.toPath())
        val renderer = UvDocRenderer(store::acquire, spec) { _, _, _, _ -> error("Unavailable model reached inference") }
        val page = UvDocPhonePage(budget, renderer, File(root, "unopened")) { error("Unavailable model reached decode") }
        suspend fun refused() {
            page.coordinator.render(page.request()).use {
                assertEquals(RenderStatus.UNAVAILABLE, it.status)
                assertEquals(listOf("uvdoc_model_unavailable"), it.warnings)
                assertNull(it.image)
            }
            assertEquals(0, page.sourceLoads)
            assertEquals(0, page.decodes)
            assertEquals(0L, budget.usedBytes)
        }
        refused()
        File(root, "${spec.id}-v${spec.version}-${spec.sha256}.asset").writeBytes(byteArrayOf(1))
        refused()
        store.remove(spec)
    }

    /** No private file, environment variable or JNI. The lease and graph output are stand-ins, not evidence of installed model integrity. */
    @Test fun boundedPhonePreviewAndOffsetCropRenderWhileNativeReplayKeepsItsResourceLimit() = runTest {
        val spec = ProviderRegistry.uvDoc.asset.copy(peakInferenceBytes = UvDocRenderer.NATIVE_BYTES)
        val sentinel = File("not-an-onnx-file")
        var leases = 0
        var expectingAppearance = false
        var appearances = 0
        val budget = ImageAllocationBudget(192L shl 20) {
            if (expectingAppearance) {
                assertEquals("Appearance must not hold the completed geometry model", 0, leases)
                appearances++
                expectingAppearance = false
            }
        }
        var acquisitions = 0
        var runs = 0
        val renderer = UvDocRenderer({ requested, _ ->
            assertEquals(spec, requested)
            acquisitions++
            leases++
            ModelAssetStore.Lease(sentinel.toPath(), requested) { leases-- }
        }, spec) { _, input, extent, _ ->
            assertEquals(1, leases)
            runs++
            when (extent) {
                PixelSize(712, 534) -> assertEquals(133_558_784L, budget.usedBytes)
                PixelSize(712, 400) -> {
                    val bytes = ByteBuffer.allocate(input.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                    bytes.asFloatBuffer().put(input)
                    assertEquals("b55c82a5e32e26c000abbe19e1c65ac67c4d8bc10d012bfb7776fcdbe907bbd4", sha256(bytes.array()))
                }
                else -> error("Unexpected graph input: $extent")
            }
            expectingAppearance = true
            input
        }
        val fixture = UvDocPhonePage(budget, renderer, sentinel, beforeDecode = { assertEquals(1, leases) }) {
            val rgb = ByteArray(36_000_000)
            for (y in 0 until 3000) for (x in 0 until 4000) {
                val i = (y * 4000 + x) * 3
                rgb[i] = (x + 3 * y).toByte()
                rgb[i + 1] = (2 * x + y).toByte()
                rgb[i + 2] = (127 + x - y).toByte()
            }
            rgb
        }
        fixture.coordinator.render(fixture.request()).use {
            assertEquals(RenderStatus.OK, it.status)
            assertEquals(1024, it.image!!.width)
            assertEquals(768, it.image!!.height)
            assertEquals("d707a0e018a7cb83e7333963f58c0f31ec43072a7c9ab439f9faf744153526b6", sha256(it.image!!.toPackedByteArray()))
        }
        val offset = fixture.full.copy(crop = RectPx(19, 31, 3204, 1800))
        fixture.coordinator.render(fixture.request(offset, PixelSize(1024, 575))).use {
            assertEquals(RenderStatus.OK, it.status)
            assertEquals("58c681fd2096228f01283a3443183c994aa592fa14cd315e164a0674c0c119ff", sha256(it.image!!.toPackedByteArray()))
        }
        val native = fixture.full.copy(provider = PaddleUvDoc.nativeReference)
        fixture.coordinator.render(fixture.request(native)).use {
            assertEquals(RenderStatus.RESOURCE_LIMIT, it.status)
            assertEquals(native, it.request.recipe.geometry)
            assertEquals(listOf("image_allocation_limit"), it.warnings)
            assertNull(it.image)
        }
        assertEquals(3, fixture.decodes)
        assertEquals(3, acquisitions)
        assertEquals(2, runs)
        assertEquals(2, appearances)
        assertEquals(0, leases)
        assertEquals(0L, budget.usedBytes)
    }

    @Test fun editorEstimatesDecodeOverlapAndRechecksAvailableHeadroom() {
        fun service(budget: ImageAllocationBudget) = NeuralPageDetection({ error("Size check must not open storage") }, budget, { true }, { true })
        val binding = SourceBinding("a".repeat(64), PixelSize(4000, 3000), "test")
        val phone = Recipe(geometry = PaddleUvDoc.fullPage(binding))
        fun fits(service: NeuralPageDetection, encodedBytes: Long, page: Recipe = phone) =
            checkNotNull(service.curvedPreviewRequirement(page, encodedBytes)) <= service.availableBytes.value
        assertFalse(fits(service(ImageAllocationBudget(128L shl 20)), 4_000_000))
        val budget = ImageAllocationBudget(192L shl 20)
        val neural = service(budget)
        val guest = service(ImageAllocationBudget.forMemoryClass(192))
        val normal = Recipe(geometry = PaddleUvDoc.fullPage(binding.copy(sourceSize = PixelSize(1800, 1280))))
        assertEquals(96L shl 20, guest.capacityBytes)
        assertEquals(131_399_168L, guest.curvedPreviewRequirement(normal, 325_177))
        assertTrue(131_399_168L > guest.capacityBytes)
        // A saved v2 crop retains its own tensor and destination; the same original still needs a full decode.
        val selected = (normal.geometry as GeometryRecipe.RoughCropDewarp).copy(crop = RectPx(30, 50, 240, 171))
        assertEquals(96_526_304L, guest.curvedPreviewRequirement(normal.copy(geometry = selected), 325_177))
        val small = Recipe(geometry = PaddleUvDoc.fullPage(binding.copy(sourceSize = PixelSize(240, 171))))
        assertEquals(96_526_304L, guest.curvedPreviewRequirement(small, 42_589))
        assertTrue(96_526_304L < guest.capacityBytes)
        // The estimate and the actual remaining ledger are compared in bytes, before UI rounding.
        for ((page, encoded, peak) in listOf(Triple(normal, 325_177L, 131_399_168L), Triple(small, 42_589L, 96_526_304L))) {
            for (heapClass in listOf(192, 384)) {
                val ledger = ImageAllocationBudget.forMemoryClass(heapClass)
                val preview = service(ledger)
                assertEquals(peak <= ledger.capacityBytes, fits(preview, encoded, page))
                if (peak <= ledger.capacityBytes) ledger.reserve(ledger.capacityBytes - peak).use {
                    assertTrue(fits(preview, encoded, page))
                    ledger.reserve(1).use { assertFalse(fits(preview, encoded, page)) }
                }
            }
        }
        assertTrue(fits(neural, 4_000_000))
        assertFalse(fits(neural, 40_000_000))
        budget.reserve(20L shl 20).use { assertFalse(fits(neural, 4_000_000)) }
        assertTrue(fits(neural, 4_000_000))
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
}
