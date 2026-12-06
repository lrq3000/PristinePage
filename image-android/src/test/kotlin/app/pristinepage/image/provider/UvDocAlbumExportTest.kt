package app.pristinepage.image.provider

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.*
import app.pristinepage.core.recipe.*
import app.pristinepage.data.db.ExportPageRow
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.*
import app.pristinepage.image.decode.*
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.image.export.AlbumJpegCodec
import app.pristinepage.image.export.AlbumJpegQuality
import app.pristinepage.image.render.*
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Host-only JPEG codec and graph boundary. Exercise the album producer, original decode, UVDoc stage, final artifact write and independent JPEG decode. */
class UvDocAlbumExportTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()

    @Test fun namedAdmissionUsesTheExportExtentAndLargestConcurrentPhase() = runTest {
        suspend fun checkPeak(size: PixelSize, encoded: Long, look: AppearanceRecipe, peak: Long, output: PixelSize = size) {
            val binding = SourceBinding("a".repeat(64), size, "srgb-v1")
            val recipe = Recipe(geometry = PaddleUvDoc.fullPage(binding), appearance = look)
            val info = SourceInspection("image/png", size, size, 1, null, "srgb-v1", binding.sourcePixelHash)
            val stored = CommittedSource(SourceId(uuid()), SourceBlobId(uuid()), "b".repeat(64), encoded, info, File(temp.root, "unopened"))
            val originals = ScopedCommittedOriginals { _, _, read -> read(stored.binding(), stored.file) }
            val renderer = object : RenderCoordinator {
                override suspend fun render(request: RenderRequest): RenderResult = error("Admission must not render or substitute pixels")
            }
            val budget = ImageAllocationBudget(peak)
            val encoder = AlbumArtifactEncoder(temp.root, originals, renderer, budget, null, HostCodec()) { true }
            val snapshot = jpegSnapshot(stored, recipe, output)
            budget.reserve(1).use {
                assertEquals(OperationErrorCode.RESOURCE_LIMIT, encoder.check(snapshot)?.code)
            }
            assertNull("Sequential phases must fit at the exact peak", encoder.check(snapshot))
            assertEquals(0L, budget.usedBytes)
            assertTrue(temp.root.listFiles()!!.isEmpty())
            for (heapClass in listOf(192, 384)) {
                val ledger = ImageAllocationBudget.forMemoryClass(heapClass)
                val result = AlbumArtifactEncoder(temp.root, originals, renderer, ledger, null, HostCodec()) { true }.check(snapshot)
                if (peak <= ledger.capacityBytes) assertNull(result)
                else assertEquals(OperationErrorCode.RESOURCE_LIMIT, result?.code)
            }
        }
        // Full export destination, not the 1024 x 728 preview. Peak here is model + graph workspace + retained destination.
        checkPeak(PixelSize(1800, 1280), 325177, AppearanceRecipe.NoneV1,
            (88L shl 20) + 96L * 712 * 506 + 65536 + 6L * 1800 * 1280)
        checkPeak(PixelSize(240, 171), 42589, AppearanceRecipe.NoneV1, 96_526_304L)
        // Readback dominates on this odd-width full-size page. Its last partial MCU column is still encoded.
        checkPeak(PixelSize(2881, 2000), 4, AppearanceRecipe.NoneV1, 175_514_212L)
        val large = PixelSize(4000, 3000)
        // A smaller export still needs the full source until the bounded graph input has been sampled.
        checkPeak(large, 4_000_000, AppearanceRecipe.NoneV1, 182_411_200L, PixelSize(1024, 768))
        // At full size the Natural L appearance reservation survives into JPEG encoding. Neither inference nor decode overlaps the codec.
        val appearance = 65536L + app.pristinepage.core.image.NaturalLightness.workspaceBytes(large.width, large.height)
        checkPeak(large, 4000000, AppearanceRecipe.NaturalLV1(),
            appearance + 8L * large.pixelCount + 4L * large.width + (101L shl 20))
    }

    @Test fun savedCorrectionSurvivesAlbumJpegAndMissingOrWrongProviderNeverPublishesOriginalPixels() = runTest {
        val size = PixelSize(240, 171)
        val codec = HostCodec()
        val source = temp.newFile("original.png")
        val red = 0xff2010
        val blue = 0x1020ff
        val originalPixels = IntArray(size.pixelCount.toInt()) { if (it % size.width < 120) red else blue }
        source.outputStream().use { codec.encode(originalPixels, size, "png", it) }
        val originalBytes = source.readBytes()
        val hash = sha256(originalBytes)
        val binding = SourceBinding(sha256(rgb8(originalPixels)), size, "host-srgb-v1")
        val sourceId = SourceId(uuid())
        val info = SourceInspection("image/png", size, size, 1, null, binding.orientationColorConversionVersion, binding.sourcePixelHash)
        val stored = CommittedSource(sourceId, SourceBlobId(uuid()), hash, source.length(), info, source)
        val originals = ScopedCommittedOriginals { id, _, read ->
            assertEquals(sourceId, id)
            read(stored.binding(), source)
        }
        val budget = ImageAllocationBudget.forMemoryClass(192)
        val decoder = SourceDecoder(originals, SourceFileDecoder { file, expected ->
            assertEquals(expected, sha256(file.readBytes()))
            val bytes = rgb8(codec.decode(file, size))
            assertEquals(binding.sourcePixelHash, sha256(bytes))
            val permit = DecodeAdmission(budget).admit(file.length(), size.width.toLong(), size.height.toLong(), 1)
            DecodedSource(info, RgbImage(size.width, size.height, size.width * 3, bytes), permit, expected)
        })
        val spec = ProviderRegistry.uvDoc.asset.copy(peakInferenceBytes = UvDocRenderer.NATIVE_BYTES)
        var available = true
        val learned = UvDocRenderer({ requested, _ ->
            if (!available) uvDocFailure(OperationErrorCode.PROVIDER_UNAVAILABLE, "uvdoc_model_unavailable")
            ModelAssetStore.Lease(temp.root.toPath(), requested) {}
        }, spec) { _, planes, extent, _ ->
            assertEquals(size, extent)
            // Reflect the colored landmarks. An identity/classical replay yields the opposite halves.
            FloatArray(planes.size) { i -> planes[i - i % size.width + size.width - 1 - i % size.width] }
        }
        val renderer = DefaultRenderCoordinator(decoder, GeometryEngine(budget, learned), AppearanceEngine(budget), Dispatchers.Unconfined)
        val scratch = temp.newFolder("parts")
        fun encoder(engine: RenderCoordinator) = AlbumArtifactEncoder(scratch, originals, engine, budget, null, codec) { available }
        val frozen = jpegSnapshot(stored, Recipe(geometry = PaddleUvDoc.fullPage(binding)), size)
        val jpeg = temp.newFile("export.jpg")
        assertNull(encoder(renderer).check(frozen))
        encoder(renderer).prepare(frozen).use { artifact ->
            jpeg.outputStream().use { artifact.write(it) {} }
            artifact.verify(jpeg) {}
        }
        val decoded = codec.decode(jpeg, size)
        assertEquals(0xff, jpeg.inputStream().use { it.read() })
        // Include the lossy chroma boundary; independent per-half means catch a substituted or unswapped region.
        val error = LongArray(2)
        for (i in decoded.indices) {
            val half = (i % size.width) / 120
            val target = if (half == 0) blue else red
            for (shift in 0..16 step 8) error[half] += abs(((decoded[i] shr shift) and 255) - ((target shr shift) and 255)).toLong()
        }
        for (delta in error) assertTrue("Unexpected half-page JPEG error: $delta", delta < 2 * 3 * size.pixelCount / 2)
        suspend fun refused(engine: RenderCoordinator, code: OperationErrorCode) {
            try { encoder(engine).prepare(frozen).use { fail("Unexpected JPEG") } }
            catch (failure: RepositoryFailure) { assertEquals(code, failure.error.code) }
            assertTrue(scratch.listFiles()!!.isEmpty())
        }
        available = false
        assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, encoder(renderer).check(frozen)?.code)
        refused(renderer, OperationErrorCode.PROVIDER_UNAVAILABLE)
        refused(object : RenderCoordinator {
            override suspend fun render(request: RenderRequest) = RenderResult(request, RenderStatus.OK,
                RgbImage(size.width, size.height, size.width * 3, rgb8(originalPixels)), emptyList(), emptyList())
        }, OperationErrorCode.INTEGRITY_FAILED)
        assertArrayEquals(originalBytes, source.readBytes())
        assertEquals(0L, budget.usedBytes)
    }
}

/** Reuse the independent desktop graph's golden RGB8 raster; a JPEG of the uncorrected fixture has a mean channel error near 40, versus about 3 for this codec. */
internal suspend fun verifyReferenceJpeg(root: File, phone: UvDocPhonePage, corrected: ByteArray) {
    val size = phone.request().output.size
    val stored = phone.committed
    val originals = ScopedCommittedOriginals { id, _, read ->
        assertEquals(stored.sourceId, id)
        read(stored.binding(), stored.file)
    }
    val codec = HostCodec()
    val encoder = AlbumArtifactEncoder(File(root, "parts"), originals, phone.coordinator, phone.budget, null, codec) { true }
    val jpeg = File(root, "corrected.jpg")
    encoder.prepare(jpegSnapshot(stored, Recipe(geometry = phone.full), size)).use { artifact ->
        jpeg.outputStream().use { artifact.write(it) {} }
        artifact.verify(jpeg) {}
    }
    val actual = rgb8(codec.decode(jpeg, size))
    assertEquals(corrected.size, actual.size)
    val delta = actual.indices.sumOf { abs((actual[it].toInt() and 255) - (corrected[it].toInt() and 255)).toLong() }
    assertTrue("Decoded JPEG differs from corrected RGB8: $delta / ${actual.size}", delta < 4L * actual.size)
}

private fun jpegSnapshot(stored: CommittedSource, recipe: Recipe, output: PixelSize): ExportSnapshot {
    val pageId = PageId(uuid())
    val snapshot = uuid()
    val size = stored.inspection.normalizedSize
    val profile = AlbumArtifactEncoder.PROFILE
    val row = ExportPageRow(snapshot, 0, pageId.value, stored.sourceId.value, stored.sourceBlobId.value, stored.sourceByteHash,
        stored.inspection.sourcePixelHash, size.width, size.height, stored.inspection.conversionFingerprint, 2, 1,
        RecipeCodec.encode(recipe), RecipeCodec.hash(recipe), "[]".encodeToByteArray(), profile.providerDescriptor(PaddleUvDoc.reference),
        OrdinaryExportProfile.uvDocAssetSetHash, profile.rendererVersion, output.width, output.height, output.width, output.height, "FAIL", null, null)
    // Data-owned immutable constructors are not public Kotlin APIs. The separate repository test exercises the actual freeze and pin transaction.
    val page = ExportPageSnapshot::class.java.getConstructor(ExportPageRow::class.java).newInstance(row)
    val settings = ExportSettings(ExportFormat.JPEG, listOf(PageOutputSettings(pageId, page.output)), null,
        AlbumJpegQuality.BALANCED.settings, emptyList(), AlbumExportScope("Scan", listOf(1)))
    val ctor = ExportSnapshot::class.java.declaredConstructors.single { it.parameterCount == 7 }.apply { isAccessible = true }
    return ctor.newInstance(snapshot, uuid(), 2L, "0".repeat(64), settings, listOf(page), 1L) as ExportSnapshot
}

private fun rgb8(pixels: IntArray) = ByteArray(3 * pixels.size) { (pixels[it / 3] shr (16 - 8 * (it % 3))).toByte() }
private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
private fun uuid() = UUID.randomUUID().toString()

/** Android's test compile classpath omits java.desktop. Reflect only the host's standard image codec, as in EditorLookCarouselTest. */
private class HostCodec : AlbumJpegCodec {
    private val io = Class.forName("javax.imageio.ImageIO")
    private val imageType = Class.forName("java.awt.image.BufferedImage")
    private val int = Int::class.javaPrimitiveType
    private val region = arrayOf(int, int, int, int, IntArray::class.java, int, int)
    override val readbackSupported = true

    fun encode(pixels: IntArray, size: PixelSize, format: String, sink: OutputStream) {
        val image = imageType.getConstructor(int, int, int).newInstance(size.width, size.height, imageType.getField("TYPE_INT_RGB").getInt(null))
        imageType.getMethod("setRGB", *region).invoke(image, 0, 0, size.width, size.height, pixels, 0, size.width)
        check(io.getMethod("write", Class.forName("java.awt.image.RenderedImage"), String::class.java, OutputStream::class.java)
            .invoke(null, image, format, sink) == true)
    }

    fun decode(file: File, size: PixelSize): IntArray {
        val image = checkNotNull(io.getMethod("read", File::class.java).invoke(null, file))
        assertEquals(size.width, imageType.getMethod("getWidth").invoke(image))
        assertEquals(size.height, imageType.getMethod("getHeight").invoke(image))
        return imageType.getMethod("getRGB", *region).invoke(image, 0, 0, size.width, size.height, null, 0, size.width) as IntArray
    }

    override fun write(image: RgbImage, output: OutputStream, settings: JpegSettings, checkpoint: () -> Unit) {
        val size = PixelSize(image.width, image.height)
        val pixels = IntArray(size.pixelCount.toInt()) { i ->
            val x = i % size.width
            val y = i / size.width
            (image.getUnsigned(x, y, 0) shl 16) or (image.getUnsigned(x, y, 1) shl 8) or image.getUnsigned(x, y, 2)
        }
        encode(pixels, size, "jpeg", output)
    }

    override fun verify(file: File, image: RgbImage, settings: JpegSettings, checkpoint: () -> Unit) {
        decode(file, PixelSize(image.width, image.height))
    }
}
