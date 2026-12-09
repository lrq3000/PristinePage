package app.pristinepage.image.export

import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import android.os.Build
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
                checkImagePages(snapshot, verifyAsset, ::jpegPeakBytes, "export_jpeg_budget")
            }
            ExportFormat.PNG -> {
                // The ordinary PNG codec uses the strict ImageDecoder readback
                // introduced in API 28 to prove exact opaque-sRGB pixels. The
                // dialog hides PNG earlier; this guard keeps a direct caller or a
                // restored request from claiming an unverified format.
                if (Build.VERSION.SDK_INT < 28) refuse(OperationErrorCode.UNSUPPORTED_VERSION, "export_png_readback_api")
                if (artifactVolume != null && !NamedAlbumExports.jpegDiskAdmitted(
                        checkNotNull(scratch.parentFile).usableSpace, artifactVolume.usableSpace,
                    )
                ) refuse(OperationErrorCode.RESOURCE_LIMIT, "named_export_disk_capacity")
                checkImagePages(snapshot, verifyAsset, ::pngPeakBytes, "export_png_budget")
                if (pngArchiveByteCap(snapshot.pages) > NamedAlbumExports.MAX_ARTIFACT_BYTES) {
                    refuse(OperationErrorCode.RESOURCE_LIMIT, "export_png_byte_limit")
                }
            }
            ExportFormat.PDF -> {
                if (!pdf.readbackSupported) refuse(OperationErrorCode.UNSUPPORTED_VERSION, "export_pdf_readback_api")
                pdf.check(snapshot.pages.map { it.output.size }, checkNotNull(snapshot.settings.pdf))
            }
        }
        null
    } catch (failure: RepositoryFailure) { failure.error }
    catch (failure: IllegalArgumentException) { OperationError(OperationErrorCode.INVALID_INPUT, false, "named_export_encoder_mismatch", snapshot.documentId.value) }

    /**
     * Shared provider-asset and ledger admission for the two raster formats.
     * JPEG adds its compressed-stream planning charge to [jpegPeakBytes]; PNG
     * charges the strict writer plus readback transient in [pngPeakBytes]. The
     * actual format writer still performs the final byte/pixel verification.
     */
    private suspend fun checkImagePages(
        snapshot: ExportSnapshot, verifyAsset: Boolean,
        peakBytes: suspend (ExportPageSnapshot, Recipe) -> Long, budgetKey: String,
    ) {
        val context = currentCoroutineContext()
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
            if (peakBytes(page, request.recipe) > budget.availableBytes.value) {
                refuse(OperationErrorCode.RESOURCE_LIMIT, budgetKey)
            }
        }
    }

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

    /**
     * PNG admission mirrors the raster pipeline but charges the strict writer's
     * bitmap and the closed-file verifier's encoded readback instead of a JPEG
     * stream. [stagedByteCap] is the pre-write ceiling for the private part; the
     * verifier uses the actual closed length, so a normal compressed PNG may
     * pass a request that a worst-case cap would reject only at write time.
     */
    private suspend fun pngPeakBytes(page: ExportPageSnapshot, recipe: Recipe): Long {
        val size = page.output.size
        val codec = pngCodecBytes(size)
        val appearanceCharge = AppearanceEngine.ordinaryCharge(recipe, size, appearance)
        val learned = recipe.geometry as? GeometryRecipe.RoughCropDewarp
        if (learned == null) {
            if (recipe.appearance !is AppearanceRecipe.ProviderAppearanceV1) {
                val source = render.checkedOriginal(page)
                val encoded = source.inspection.encodedSize
                val geometryCharge = GeometryEngine.ordinaryCharge(recipe.geometry, size)
                return classicalPngPeakBytes(size, source.byteCount, encoded, source.inspection.exifOrientation,
                    geometryCharge, appearanceCharge, codec)
            }
            val source = render.checkedOriginal(page)
            val encoded = source.inspection.encodedSize
            val normalized = source.inspection.normalizedSize
            val fullFrame = fullFrameAdmission(recipe, size, normalized, renderer, budget)
            val geometryCharge = if (fullFrame) 0L else GeometryEngine.ordinaryCharge(recipe.geometry, size)
            return providerPngPeakBytes(size, source.byteCount, encoded, source.inspection.exifOrientation,
                appearanceCharge, fullFrame, geometryCharge, codec)
        }
        val source = render.checkedOriginal(page)
        val encoded = source.inspection.encodedSize
        val decode = DecodeAdmission.estimate(source.byteCount, encoded.width.toLong(), encoded.height.toLong(), source.inspection.exifOrientation)
        return maxOf(sourceParserBytes(source.byteCount), GeometryEngine.uvDocRenderPeak(learned, size, decode.bytes, appearanceCharge),
            appearanceCharge + codec)
    }

    private fun pngCodecBytes(size: PixelSize): Long = maxOf(
        pngNativeBytes(size.width, size.height),
        OrdinaryPngContainer.scanBytes,
        pngNativeBytes(size.width, size.height, stagedByteCap(size.width, size.height)),
    )

    private fun pngArchiveByteCap(pages: List<ExportPageSnapshot>): Long {
        var total = 1_048_576L // ZIP headers, central directory and checksum slack
        for (page in pages) {
            total = Math.addExact(total, stagedByteCap(page.output.size.width, page.output.size.height))
        }
        return total
    }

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
        if (snapshot.settings.format == ExportFormat.PNG) return preparePng(snapshot, checkpoint)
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
            return ImageParts(temporary, AlbumExportNames(checkNotNull(snapshot.settings.albumScope)).jpegs)
        } catch (failure: Throwable) {
            scratchFiles.forEach { runCatching { it.delete() } }
            throw failure
        }
    }

    /**
     * PNG uses the already-tested ordinary codec pair. Each frozen page is
     * rendered once, encoded into an opaque-sRGB PNG on private scratch, then
     * closed-file verified against the exact retained RGB raster. A multi-page
     * set is assembled in reviewed order into the established ZIP container;
     * the members stay PNG and are never handed to the JPEG encoder.
     */
    private suspend fun preparePng(snapshot: ExportSnapshot, checkpoint: () -> Unit): NamedAlbumExports.PreparedArtifact {
        val names = AlbumExportNames(checkNotNull(snapshot.settings.albumScope)).pngs
        require(names.size == snapshot.pages.size)
        val writer = OrdinaryPngWriter(budget)
        val verifier = OrdinaryPngVerifier(budget)
        val temporary = ArrayList<Part>(snapshot.pages.size)
        var remaining = NamedAlbumExports.MAX_ARTIFACT_BYTES
        val scratchFiles = ArrayList<File>()
        try {
            for (page in snapshot.pages) {
                checkpoint()
                val cap = stagedByteCap(page.output.size.width, page.output.size.height)
                val file = File.createTempFile("album-png-", ".part", scratch).also(scratchFiles::add)
                render.render(page, allowUvDoc = true).use { result ->
                    val image = checkNotNull(result.image)
                    // Release the optional provider session before the PNG writer
                    // allocates its opaque bitmap, as the JPEG path does.
                    appearance?.releaseMemory()
                    result.settleForEncoding(3L * image.width * image.height)
                    var pageBytes = 0L
                    file.outputStream().use { raw ->
                        val sink = object : OutputStream() {
                            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                            override fun write(bytes: ByteArray, off: Int, len: Int) {
                                checkpoint()
                                if (len > cap - pageBytes) refuse(OperationErrorCode.RESOURCE_LIMIT, "export_png_byte_limit")
                                if (len > remaining) refuse(OperationErrorCode.RESOURCE_LIMIT, "named_export_byte_limit")
                                raw.write(bytes, off, len)
                                pageBytes += len
                                remaining -= len
                            }
                        }
                        writer.write(image, sink, checkpoint)
                    }
                    // The verifier proves dimensions, opaque sRGB and exact RGB
                    // before the part can enter the archive or a single-page
                    // artifact. It also reopens the closed bytes for identity.
                    verifier.verifyClosed(file, image, cap, checkpoint)
                }
                val length = file.length()
                temporary += Part(file, length, file.inputStream().use { it.hashExactly(length, checkpoint) })
            }
            return ImageParts(temporary, names)
        } catch (failure: Throwable) {
            scratchFiles.forEach { runCatching { it.delete() } }
            throw failure
        }
    }

    private data class Part(val file: File, val size: Long, val sha256: String)

    /**
     * One verified image part (JPEG single page) or an ordered archive of
     * verified parts (JPEG ZIP, multi-page PNG). The container choice follows
     * the reviewed member count rather than a lossy re-encode.
     */
    private class ImageParts(private val parts: List<Part>, private val names: List<String>) :
        NamedAlbumExports.PreparedArtifact {
        private val archive = names.size > 1
        private val proof = parts.mapIndexed { index, part -> AlbumArchive.Entry(names[index], part.size, part.sha256) }

        init { require(parts.isNotEmpty() && parts.size == names.size) }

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
            if (archive) require(AlbumArchive.write(sink, names, checkpoint, ::writePart) == proof)
            else writePart(0, sink)
        }

        override fun verify(closed: File, checkpoint: () -> Unit) {
            if (archive) {
                AlbumArchive.verify(closed, proof, checkpoint)
            } else {
                val part = parts.single()
                require(closed.length() == part.size && closed.inputStream().use { it.hashExactly(part.size, checkpoint) } == part.sha256)
            }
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

        /**
         * Classical PNG peak: the same render stages, but the codec term already
         * includes the strict closed-file readback bound. No lossy-stream RAM
         * allowance is added because the writer emits the PNG directly.
         */
        internal fun classicalPngPeakBytes(size: PixelSize, sourceBytes: Long, encoded: PixelSize,
            exifOrientation: Int, geometryCharge: Long, appearanceCharge: Long, codec: Long): Long {
            val decode = DecodeAdmission.estimate(sourceBytes, encoded.width.toLong(), encoded.height.toLong(), exifOrientation)
            return maxOf(sourceParserBytes(sourceBytes), decode.bytes + geometryCharge + appearanceCharge,
                appearanceCharge + codec)
        }

        /** Provider PNG peak for a non-UVDoc geometry. Mirrors the JPEG stage ownership, without compression RAM. */
        internal fun providerPngPeakBytes(size: PixelSize, sourceBytes: Long, encoded: PixelSize,
            exifOrientation: Int, appearanceCharge: Long, fullFrame: Boolean = false,
            genericGeometryCharge: Long = 0L, codec: Long): Long {
            val decode = DecodeAdmission.estimate(sourceBytes, encoded.width.toLong(), encoded.height.toLong(), exifOrientation)
            if (fullFrame) {
                val retained = 3L * size.pixelCount
                return maxOf(sourceParserBytes(sourceBytes), decode.bytes, retained + appearanceCharge, retained + codec)
            }
            return maxOf(sourceParserBytes(sourceBytes),
                decode.bytes + genericGeometryCharge + appearanceCharge,
                appearanceCharge + codec)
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
