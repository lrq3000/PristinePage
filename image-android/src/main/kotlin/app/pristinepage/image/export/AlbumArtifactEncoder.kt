package app.pristinepage.image.export

import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.data.model.*
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import app.pristinepage.data.repository.NamedAlbumExports
import app.pristinepage.data.repository.ScopedCommittedOriginals
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.decode.DecodeAdmission
import app.pristinepage.image.decode.SourceContainer
import app.pristinepage.image.decode.sourceParserBytes
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.image.render.GeometryEngine
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Consume only the already frozen pages through the shared renderer. The data owner journals and publishes the complete artifact. */
class AlbumArtifactEncoder internal constructor(
    private val scratch: File, sources: ScopedCommittedOriginals, private val renderer: RenderCoordinator, private val budget: ImageAllocationBudget,
    private val artifactVolume: File?, private val jpeg: AlbumJpegCodec,
    private val appearance: ProviderAppearanceRuntime? = null, private val uvDocAvailable: (() -> Unit) -> Boolean,
) : NamedAlbumExports.Encoder {
    constructor(scratch: File, sources: ScopedCommittedOriginals, renderer: RenderCoordinator, budget: ImageAllocationBudget,
        artifactVolume: File? = null, uvDocAvailable: (() -> Unit) -> Boolean = { false }) :
        this(scratch, sources, renderer, budget, artifactVolume, AlbumJpeg(budget), null, uvDocAvailable)

    private val render = FrozenPageRenderer(sources, renderer, PROFILE.rendererVersion, PROFILE.encodingVersion, PROFILE.backend, PROFILE.precision,
        appearance = appearance)
    private val requests = OrdinaryFrozenPageRequest(PROFILE, appearance)
    private val pdf = AlbumPdf(budget)

    override suspend fun check(snapshot: ExportSnapshot): OperationError? = check(snapshot, verifyAsset = true)

    private suspend fun check(snapshot: ExportSnapshot, verifyAsset: Boolean): OperationError? = try {
        val context = currentCoroutineContext()
        context.ensureActive()
        require(snapshot.settings.albumScope != null)
        when (snapshot.settings.format) {
            ExportFormat.JPEG, ExportFormat.IMAGE_ZIP -> {
                require(AlbumJpegQuality.supports(snapshot.settings.jpeg))
                if (!jpeg.readbackSupported) refuse(OperationErrorCode.UNSUPPORTED_VERSION, "export_jpeg_readback_api")
                if (artifactVolume != null && !NamedAlbumExports.jpegDiskAdmitted(
                        checkNotNull(scratch.parentFile).usableSpace, artifactVolume.usableSpace,
                    )
                ) refuse(OperationErrorCode.RESOURCE_LIMIT, "named_export_disk_capacity")
                snapshot.pages.forEach { page ->
                    val request = requests.build(page, allowUvDoc = true)
                    if (verifyAsset && request.recipe.geometry is GeometryRecipe.RoughCropDewarp && !uvDocAvailable { context.ensureActive() }) {
                        throw RepositoryFailure(OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "uvdoc_geometry_unavailable", page.pageId.value))
                    }
                    val appearanceRecipe = request.recipe.appearance as? AppearanceRecipe.ProviderAppearanceV1
                    if (appearanceRecipe != null && verifyAsset &&
                        (appearance == null || appearance.availability { context.ensureActive() } != ProviderAppearanceRuntime.Availability.READY)
                    ) {
                        throw RepositoryFailure(OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "gcdr_model_unavailable", page.pageId.value))
                    }
                    if (jpegPeakBytes(page, request.recipe) > budget.availableBytes.value) {
                        refuse(OperationErrorCode.RESOURCE_LIMIT, "export_jpeg_budget")
                    }
                }
            }
            ExportFormat.PDF -> {
                if (!pdf.readbackSupported) refuse(OperationErrorCode.UNSUPPORTED_VERSION, "export_pdf_readback_api")
                pdf.check(snapshot.pages.map { it.output.size }, checkNotNull(snapshot.settings.pdf))
            }
            ExportFormat.PNG -> refuse(OperationErrorCode.UNSUPPORTED_FORMAT, "named_png_unsupported")
        }
        null
    } catch (failure: RepositoryFailure) { failure.error }
    catch (failure: IllegalArgumentException) { OperationError(OperationErrorCode.INVALID_INPUT, false, "named_export_encoder_mismatch", snapshot.documentId.value) }

    private suspend fun jpegPeakBytes(page: ExportPageSnapshot, recipe: Recipe): Long {
        val size = page.output.size
        val codec = pngNativeBytes(size.width, size.height)
        val appearanceCharge = AppearanceEngine.ordinaryCharge(recipe, size, appearance)
        val learned = recipe.geometry as? GeometryRecipe.RoughCropDewarp
        if (learned == null) {
            if (recipe.appearance !is AppearanceRecipe.ProviderAppearanceV1) {
                val source = render.checkedOriginal(page)
                val encoded = source.inspection.encodedSize
                val geometryCharge = GeometryEngine.ordinaryCharge(recipe.geometry, size)
                return classicalJpegPeakBytes(size, source.byteCount, encoded, source.inspection.exifOrientation,
                    geometryCharge, appearanceCharge)
            }
            // A provider appearance is composed after the full source decode. The
            // output-sized charge alone can admit a COMPACT export that then fails
            // after freeze, so include the same source/decode owners as the learned
            // geometry path.
            val source = render.checkedOriginal(page)
            val encoded = source.inspection.encodedSize
            val normalized = source.inspection.normalizedSize
            // Only the exact None/no-turn/source-sized page takes the
            // coordinator's reaccounted full-frame branch. Every other provider
            // export still pays the full decode, generic geometry and appearance
            // reservations, so its admission must include the geometry charge.
            val fullFrame = fullFrameAdmission(recipe, size, normalized, renderer, budget)
            val geometryCharge = if (fullFrame) 0L else GeometryEngine.ordinaryCharge(recipe.geometry, size)
            return providerJpegPeakBytes(size, source.byteCount, encoded, source.inspection.exifOrientation,
                appearanceCharge, normalized, fullFrame, geometryCharge)
        }
        val source = render.checkedOriginal(page)
        val encoded = source.inspection.encodedSize
        val decode = DecodeAdmission.estimate(source.byteCount, encoded.width.toLong(), encoded.height.toLong(), source.inspection.exifOrientation)
        // The appearance permit survives verification, where the closed file length is charged in addition to the codec workspace.
        return maxOf(sourceParserBytes(source.byteCount), GeometryEngine.uvDocRenderPeak(learned, size, decode.bytes, appearanceCharge),
            appearanceCharge + codec + compressedJpegLimit(size))
    }

    private fun compressedJpegLimit(size: PixelSize): Long = compressedJpegLimitBytes(size)

    override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact {
        // Freeze/admission checks hash the installed asset. Execution acquires its own verified lease before decode.
        check(snapshot, verifyAsset = false)?.let { throw RepositoryFailure(it) }
        val context = currentCoroutineContext()
        val checkpoint = { context.ensureActive() }
        Files.createDirectories(scratch.toPath())
        require(scratch.canonicalFile == scratch.absoluteFile && !Files.isSymbolicLink(scratch.toPath()))
        if (snapshot.settings.format == ExportFormat.PDF) {
            return pdf.prepare(snapshot.pages.map { it.output.size }, checkNotNull(snapshot.settings.pdf), checkpoint) { index ->
                // A frozen PDF page must be allowed to consume its verified
                // provider/UV assets. AlbumPdf.check already validated the exact
                // measured settings, readback platform and aggregate envelope.
                render.render(snapshot.pages[index], allowUvDoc = true).use { albumBitmap(checkNotNull(it.image), checkpoint) }
            }
        }
        val jpegSettings = checkNotNull(snapshot.settings.jpeg)
        // Keep verified JPEGs on private scratch storage, not simultaneously in RAM. These random files are not share targets.
        val temporary = ArrayList<Part>(snapshot.pages.size)
        var remaining = NamedAlbumExports.MAX_ARTIFACT_BYTES
        val scratchFiles = ArrayList<File>()
        try {
            for (page in snapshot.pages) {
                checkpoint()
                val file = File.createTempFile("album-jpeg-", ".part", scratch).also(scratchFiles::add)
                render.render(page, allowUvDoc = true).use { result ->
                    val image = checkNotNull(result.image)
                    // The provider session is no longer needed while the JPEG
                    // codec allocates its bitmap/readback buffers. Release the
                    // optional native session here; a later render reopens it.
                    appearance?.releaseMemory()
                    // The render's step workspace is gone. Keep only the retained
                    // packed raster charged while the JPEG codec allocates its own
                    // bitmap/readback buffers; otherwise a 12 MP export would
                    // double-count an already-released appearance peak.
                    result.settleForEncoding(3L * image.width * image.height)
                    // A standalone learned JPEG has exactly one part. Enforce the identical compressed envelope on the stream before readback.
                    if (result.request.recipe.geometry is GeometryRecipe.RoughCropDewarp) {
                        remaining = minOf(remaining, compressedJpegLimit(page.output.size))
                    }
                    file.outputStream().use { raw ->
                        val sink = object : OutputStream() {
                            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                            override fun write(bytes: ByteArray, off: Int, len: Int) {
                                checkpoint()
                                if (len > remaining) refuse(OperationErrorCode.RESOURCE_LIMIT, "export_jpeg_byte_limit")
                                raw.write(bytes, off, len); remaining -= len
                            }
                        }
                        jpeg.write(image, sink, jpegSettings, checkpoint)
                    }
                    jpeg.verify(file, image, jpegSettings, checkpoint)
                }
                val length = file.length()
                temporary += Part(file, length, file.inputStream().use { it.hashExactly(length, checkpoint) })
            }
            return JpegParts(temporary, AlbumExportNames(checkNotNull(snapshot.settings.albumScope)).jpegs, snapshot.settings.format)
        } catch (failure: Throwable) {
            scratchFiles.forEach { runCatching { it.delete() } }
            throw failure
        }
    }

    private data class Part(val file: File, val size: Long, val sha256: String)
    private class JpegParts(private val parts: List<Part>, private val names: List<String>, private val format: ExportFormat) :
        NamedAlbumExports.PreparedArtifact {
        private val proof = parts.mapIndexed { index, part -> AlbumArchive.Entry(names[index], part.size, part.sha256) }

        override fun write(sink: OutputStream, checkpoint: () -> Unit) {
            val buffer = ByteArray(65_536)
            fun writePart(index: Int, output: OutputStream) {
                val part = parts[index]
                part.file.inputStream().use { input ->
                    var left = part.size
                    while (left > 0) {
                        checkpoint()
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        require(n > 0)
                        output.write(buffer, 0, n)
                        left -= n
                    }
                    require(input.read() == -1)
                }
            }
            if (format == ExportFormat.JPEG) writePart(0, sink)
            else require(AlbumArchive.write(sink, names, checkpoint, ::writePart) == proof)
        }

        override fun verify(closed: File, checkpoint: () -> Unit) {
            if (format == ExportFormat.JPEG) {
                val part = parts.single()
                require(closed.length() == part.size && closed.inputStream().use { it.hashExactly(part.size, checkpoint) } == part.sha256)
            } else AlbumArchive.verify(closed, proof, checkpoint)
        }

        override fun close() { parts.forEach { runCatching { it.file.delete() } } }
    }

    companion object {
        val PROFILE = OrdinaryExportProfile("classical-v1", "rgb8-v1", "android-cpu", "binary64")
        val PDF = AlbumPdf.DEFAULT

        /** Classical JPEG/ZIP peak: the generic coordinator holds the full decode, geometry and appearance charges together. */
        internal fun classicalJpegPeakBytes(size: PixelSize, sourceBytes: Long, encoded: PixelSize,
            exifOrientation: Int, geometryCharge: Long, appearanceCharge: Long): Long {
            val codec = pngNativeBytes(size.width, size.height)
            val decode = DecodeAdmission.estimate(sourceBytes, encoded.width.toLong(), encoded.height.toLong(), exifOrientation)
            return maxOf(sourceParserBytes(sourceBytes), decode.bytes + geometryCharge + appearanceCharge,
                appearanceCharge + codec + compressedJpegRamBytes(size))
        }

        /** The coordinator's exact full-frame provider branch: None, no turn, output equal to the normalized source. */
        internal fun providerFullFrame(recipe: Recipe, output: PixelSize, normalized: PixelSize): Boolean =
            recipe.appearance is AppearanceRecipe.ProviderAppearanceV1 &&
                recipe.geometry is GeometryRecipe.None &&
                recipe.geometry.outputQuarterTurns == 0 &&
                output == normalized

        /**
         * Admission may use the settled full-frame formula only when execution
         * will take the same branch. That requires the exact coordinator and the
         * same [ImageAllocationBudget] that the coordinator uses for decode and
         * geometry; otherwise the generic decode-plus-geometry path runs and its
         * higher charge is the only valid bound.
         */
        internal fun fullFrameAdmission(
            recipe: Recipe, output: PixelSize, normalized: PixelSize,
            renderer: RenderCoordinator?, budget: ImageAllocationBudget,
        ): Boolean =
            providerFullFrame(recipe, output, normalized) &&
                renderer is app.pristinepage.image.render.DefaultRenderCoordinator &&
                renderer.sharesLedger(budget)

        /**
         * A normal JPEG quality setting is far below this conservative RAM
         * planning bound; the strict-reader bound above remains a disk/file cap.
         * The verifier reserves the actual closed file length when it exists, so
         * a pre-freeze estimate must not reject an ordinary page on a pathological
         * worst-case file size that never materializes.
         */
        private fun compressedJpegRamBytes(size: PixelSize): Long =
            minOf(compressedJpegLimitBytes(size), Math.addExact(1_048_576L, Math.multiplyExact(3L, size.pixelCount)))

        /** Stage-wise admission for a provider appearance on non-UVDoc geometry. */
        internal fun providerJpegPeakBytes(size: PixelSize, sourceBytes: Long, encoded: PixelSize,
            exifOrientation: Int, appearanceCharge: Long, normalized: PixelSize = encoded,
            fullFrame: Boolean = size == normalized, genericGeometryCharge: Long = 0L): Long {
            val codec = pngNativeBytes(size.width, size.height)
            val decode = DecodeAdmission.estimate(sourceBytes, encoded.width.toLong(), encoded.height.toLong(), exifOrientation)
            if (fullFrame) {
                // Full-frame provider export: the coordinator replaces the
                // conservative decode permit with the retained 3N raster and
                // skips the identity geometry copy; the encoder settles the
                // appearance peak to that same 3N before the codec. The verify
                // stage additionally reserves the actual file length at runtime;
                // a pathological JPEG is refused there rather than admitted by
                // the worst-case compressed byte limit, which is disk, not RAM.
                val retained = 3L * size.pixelCount
                return maxOf(sourceParserBytes(sourceBytes), decode.bytes,
                    retained + appearanceCharge, retained + codec)
            }
            return maxOf(sourceParserBytes(sourceBytes),
                decode.bytes + genericGeometryCharge + appearanceCharge,
                appearanceCharge + codec + compressedJpegRamBytes(size))
        }

        fun withAppearance(
            scratch: File, sources: ScopedCommittedOriginals, renderer: RenderCoordinator, budget: ImageAllocationBudget,
            artifactVolume: File?, appearance: ProviderAppearanceRuntime?, uvDocAvailable: (() -> Unit) -> Boolean,
        ) = AlbumArtifactEncoder(scratch, sources, renderer, budget, artifactVolume, AlbumJpeg(budget), appearance, uvDocAvailable)
    }
}

private fun compressedJpegLimitBytes(size: PixelSize): Long {
    // Pixels-only 8-bit 4:2:0 JPEG: six 8x8 blocks per 16x16 MCU. Even 64 codes of 16+11 bits per block, doubled for byte stuffing, fit in 4 KiB per MCU including padding/restart. Allow another MiB for headers; never plan past the strict reader's limit.
    val columns = (size.width + 15L) / 16
    val rows = (size.height + 15L) / 16
    return minOf(SourceContainer.MAX_EXPORT_JPEG_BYTES, 1048576L + 4096L * columns * rows)
}
