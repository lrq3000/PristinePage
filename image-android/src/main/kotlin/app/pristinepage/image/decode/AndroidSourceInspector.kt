package app.pristinepage.image.decode

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.files.InspectedSourceForIngest
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceCaptureDate
import app.pristinepage.data.model.SourceInspection
import app.pristinepage.data.repository.CommittedSource
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The whole result owns its image AND its tracked decode reservation. The image is borrowed within this scope: consumers must not retain a separate RgbImage lease past close without arranging shared-budget ownership transfer. */
class DecodedSource internal constructor(
    val inspection: SourceInspection, val image: RgbImage, private val permit: DecodePermit, val sourceByteHash: String,
    internal val captureDate: SourceCaptureDate? = null,
) : AutoCloseable {
    init { requireSha256(sourceByteHash) }
    private val closed = AtomicBoolean(false)
    internal fun chargedOn(budget: ImageAllocationBudget): Long = permit.chargedOn(budget)
    internal fun reaccount(retainedBytes: Long) = permit.reaccount(retainedBytes)
    override fun close() { if (closed.compareAndSet(false, true)) { try { image.close() } finally { permit.close() } } }
}

/** Closed private bytes only; no URI/provider/database access, original mutation or source downsampling. API 28+ uses the strict partial-image policy; API 26/27 use a bounded BitmapFactory decode of unprofiled SDR JPEG/PNG/WebP with the same orientation/alpha/identity normalization. */
class AndroidSourceInspector @JvmOverloads constructor(private val budget: ImageAllocationBudget, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) : SourceInspector, SourceFileDecoder {
    override suspend fun inspect(file: File, expectedByteSha256: String): SourceInspection = decodeFile(file, expectedByteSha256).use { it.inspection }

    override suspend fun inspectForIngest(file: File, expectedByteSha256: String): InspectedSourceForIngest =
        decodeFile(file, expectedByteSha256, captureDate = true).use { InspectedSourceForIngest(it.inspection, checkNotNull(it.captureDate)) }

    override suspend fun decodeFile(file: File, expectedByteSha256: String): DecodedSource = decodeFile(file, expectedByteSha256, captureDate = false)

    /** Re-decode one admitted original under its stable source owner. The adapter must obtain this tuple from the same verified catalog admission; the caller cannot supply a separate digest or history. */
    internal suspend fun provePortableBinding(original: CommittedSource): Boolean =
        withContext(dispatcher) {
            val active = currentCoroutineContext()
            fun verifyExtent() {
                if (!original.file.isFile) refuse(OperationErrorCode.SOURCE_UNAVAILABLE, "source_file_unavailable")
                if (original.file.length() != original.byteCount) refuse(OperationErrorCode.INTEGRITY_FAILED, "source_byte_identity_mismatch")
            }
            active.ensureActive()
            verifyExtent()
            val equal = decodeFile(original.file, original.sourceByteHash).use { current ->
                current.sourceByteHash == original.sourceByteHash &&
                    PortableSourcePixels.proves(original.inspection, current.inspection, current.image) { active.ensureActive() }
            }
            active.ensureActive()
            verifyExtent()
            equal
        }

    private suspend fun decodeFile(file: File, expectedByteSha256: String, captureDate: Boolean): DecodedSource {
        var completed: DecodedSource? = null
        try {
            return withContext(dispatcher) {
                val context = currentCoroutineContext()
                context.ensureActive()
                requireSha256(expectedByteSha256)
                if (!file.isFile) refuse(OperationErrorCode.SOURCE_UNAVAILABLE, "source_file_unavailable")
                // Bound and account the parser workspace BEFORE inspecting metadata. This reservation ends once only scalar header values remain; the larger decode permit then accounts all live raster buffers/workspace.
                val parserBytes = sourceParserBytes(file.length())
                val header = budget.reserve(parserBytes).use {
                    val checkpoint = { context.ensureActive() }
                    val parsed = if (captureDate) SourceContainer.readWithCaptureDate(file, checkpoint) else SourceContainer.read(file, checkpoint)
                    if (parsed.jpegProjection == null && parsed.projectedBytes == null && parsed.sdrPrimary == null) {
                        verifyBytes(file, expectedByteSha256) { context.ensureActive() }
                    }
                    parsed
                }
                val orientation = header.exifOrientation
                context.ensureActive()
                val permit = DecodeAdmission(budget).admit(file.length(), header.size.width.toLong(), header.size.height.toLong(), orientation)
                var transferred = false
                try {
                    val checkpoint = { context.ensureActive() }
                    // ImageDecoder arrived in API 28. API 26/27 use BitmapFactory,
                    // which ignores EXIF; the stored orientation is therefore
                    // applied exactly once by CanonicalSourcePixels below.
                    val bitmap: Bitmap
                    val normalizeOrientation: Int
                    val fingerprint: String
                    if (Build.VERSION.SDK_INT < 28) {
                        // The strict path converts a reviewed embedded sRGB profile
                        // to working sRGB through ImageDecoder. That legacy codec
                        // conversion has not been measured, so profiled and HDR
                        // input is refused instead of being relabelled as
                        // ordinary sRGB. Unprofiled SDR JPEG/PNG/WebP uses the
                        // platform's assumed sRGB interpretation.
                        if (header.profileSha256 != null || header.projectedBytes != null || header.sdrPrimary != null) {
                            refuse(OperationErrorCode.UNSUPPORTED_FORMAT, "source_conversion_unavailable")
                        }
                        val view = header.jpegProjection?.read(file, expectedByteSha256, checkpoint)
                        if (view == null) verifyBytes(file, expectedByteSha256, checkpoint)
                        bitmap = decodeLegacy(view, file, header, checkpoint)
                        normalizeOrientation = orientation
                        fingerprint = SourceDecodePolicy.legacyFingerprint(Build.VERSION.SDK_INT, Build.FINGERPRINT)
                    } else {
                        val projected = (header.sdrPrimary ?: header.projectedBytes)?.read(file, expectedByteSha256, checkpoint)
                            ?: header.jpegProjection?.read(file, expectedByteSha256, checkpoint)
                        bitmap = SourceStrictDecoder.decode(file, projected, header, permit, checkpoint)
                        // ImageDecoder applies EXIF itself; native asymmetric1..8 fixtures must verify this. Do NOT pass the stored EXIF to CanonicalSourcePixels a second time.
                        normalizeOrientation = 1
                        fingerprint = SourceDecodePolicy.fingerprint(Build.VERSION.SDK_INT, Build.FINGERPRINT) + when {
                            header.sdrPrimary != null -> SourceDecodePolicy.HDR_SDR_PRIMARY
                            header.projectedBytes != null -> SourceDecodePolicy.PROFILED_SRGB
                            header.jpegProjection != null -> SourceDecodePolicy.CAMERA_JPEG
                            else -> ""
                        }
                    }
                    try {
                        context.ensureActive()
                        val image = CanonicalSourcePixels.normalize(bitmap.width, bitmap.height, normalizeOrientation, { y, row -> bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1) }) { context.ensureActive() }
                        try {
                            val hash = CanonicalSourcePixels.hash(image, fingerprint) { context.ensureActive() }
                            val inspection = SourceInspection(header.mime, header.size, permit.size, orientation, header.profileSha256, fingerprint, hash)
                            context.ensureActive()
                            val projectedDate = if (captureDate) SourceCaptureDate(header.capturedOn?.toEpochDay()) else null
                            DecodedSource(inspection, image, permit, expectedByteSha256, projectedDate).also { completed = it; transferred = true }
                        } finally { if (!transferred) image.close() }
                    } finally { bitmap.recycle() }
                } finally { if (!transferred) permit.close() }
            }
        } catch (canceled: CancellationException) {
            // withContext can cancel on delivery after a completed native decode. Close the undelivered owned result as well as all in-block failure paths.
            completed?.close(); throw canceled
        } catch (failure: RepositoryFailure) { completed?.close(); throw failure }
        catch (_: FileNotFoundException) { completed?.close(); refuse(OperationErrorCode.SOURCE_UNAVAILABLE, "source_file_unavailable") }
        catch (_: IllegalArgumentException) { completed?.close(); refuse(OperationErrorCode.INVALID_INPUT, "invalid_source_decode") }
        catch (_: IOException) { completed?.close(); refuse(OperationErrorCode.STORAGE_FAILED, "source_decode_read_failed", true) }
    }

    /**
     * API 26/27 BitmapFactory fallback for unprofiled SDR input. The container
     * parser already fixed the encoded extent, and the decode permit already
     * holds the post-orientation extent. BitmapFactory does not rotate, so its
     * dimensions must still equal the encoded header here; EXIF is applied once
     * later by CanonicalSourcePixels. An absent color space is the documented
     * legacy platform interpretation of unprofiled input and is accepted only
     * after the caller has rejected every recorded profile.
     */
    @TargetApi(26)
    private fun decodeLegacy(view: ByteArray?, file: File, header: EncodedSourceHeader, checkpoint: () -> Unit): Bitmap {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inPremultiplied = false
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val bitmap = try {
            if (view != null) BitmapFactory.decodeByteArray(view, 0, view.size, options)
            else BitmapFactory.decodeFile(file.path, options)
        } catch (_: IllegalArgumentException) {
            refuse(OperationErrorCode.INVALID_INPUT, "invalid_source_decode")
        } ?: refuse(OperationErrorCode.INVALID_INPUT, "incomplete_source_decode")
        try {
            checkpoint()
            if (bitmap.width != header.size.width || bitmap.height != header.size.height) refuse(OperationErrorCode.INVALID_INPUT, "source_decode_dimension_mismatch")
            if (bitmap.config != Bitmap.Config.ARGB_8888 || bitmap.colorSpace?.isSrgb == false) refuse(OperationErrorCode.UNSUPPORTED_FORMAT, "source_codec_color_unsupported")
            bitmap.density = Bitmap.DENSITY_NONE
            return bitmap
        } catch (failure: Throwable) { bitmap.recycle(); throw failure }
    }

    private fun verifyBytes(file: File, expected: String, checkpoint: () -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                checkpoint()
                val n = input.read(buffer); if (n < 0) break
                count += n
                if (count > 104857600) refuse(OperationErrorCode.RESOURCE_LIMIT, "encoded_source_limit")
                digest.update(buffer, 0, n)
            }
        }
        if (count != file.length() || hex(digest.digest()) != expected) refuse(OperationErrorCode.INTEGRITY_FAILED, "source_byte_identity_mismatch")
        checkpoint()
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun refuse(code: OperationErrorCode, key: String, retryable: Boolean = false): Nothing = throw RepositoryFailure(OperationError(code, retryable, key, null))
}

/** Different byte-view policies remain distinct from the old unprofiled and camera JPEG fingerprints. */
internal object SourceDecodePolicy {
    const val HDR_SDR_PRIMARY = "/jpeg-ultrahdr-sdr-v1"
    const val PROFILED_SRGB = "/matrix-srgb-profile-v1"
    const val CAMERA_JPEG = "/jpeg-camera-view-v1"
    const val LEGACY_BITMAPFACTORY = "android-bitmapfactory-v1"

    fun fingerprint(sdk: Int, build: String, projectedJpeg: Boolean = false): String {
        val base = "android-imagedecoder-v2/api$sdk/${buildPrefix(build)}/srgb-straight-white-exif-v1"
        return if (projectedJpeg) "$base$CAMERA_JPEG" else base
    }

    /**
     * API 26/27 identity for the BitmapFactory fallback. It is deliberately a
     * distinct policy prefix: pixels produced by the legacy codec must never be
     * mistaken for ImageDecoder output. On API 28+ the legacy identity is
     * intentionally refused with `source_conversion_unavailable`; a source
     * imported on API 26/27 requires an explicit re-import or re-decode
     * migration before it can be used on a newer platform. No automatic
     * identity rewrite exists.
     */
    fun legacyFingerprint(sdk: Int, build: String): String =
        "$LEGACY_BITMAPFACTORY/api$sdk/${buildPrefix(build)}/srgb-straight-white-exif-v1"

    private fun buildPrefix(build: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(build.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun requireReproducible(inspection: SourceInspection, sdk: Int, build: String) {
        val base = fingerprint(sdk, build)
        val legacy = legacyFingerprint(sdk, build)
        val jpeg = inspection.mime == "image/jpeg"
        val profiled = inspection.profileSha256 != null
        if (profiled && (inspection.conversionFingerprint == base ||
                (jpeg && inspection.conversionFingerprint == "$base$CAMERA_JPEG"))) {
            throw RepositoryFailure(OperationError(OperationErrorCode.UNSUPPORTED_FORMAT, false, "source_profile_unsupported", null))
        }
        val supported = when (inspection.conversionFingerprint) {
            // ImageDecoder output can only exist on API 28+; refusing a forged
            // or migrated `api26` ImageDecoder identity keeps the two codec
            // policies from being confused when a database moves between
            // devices.
            base -> sdk >= 28 && !profiled
            "$base$CAMERA_JPEG" -> sdk >= 28 && jpeg && !profiled
            "$base$HDR_SDR_PRIMARY" -> sdk >= 28 && jpeg
            "$base$PROFILED_SRGB" -> sdk >= 28 && profiled && (jpeg || inspection.mime == "image/png")
            // The legacy import path admits only unprofiled SDR JPEG/PNG/WebP.
            legacy -> sdk in 26..27 && !profiled &&
                (jpeg || inspection.mime == "image/png" || inspection.mime == "image/webp")
            else -> false
        }
        if (!supported) {
            throw RepositoryFailure(OperationError(OperationErrorCode.UNSUPPORTED_VERSION, false, "source_conversion_unavailable", null))
        }
    }
}

internal fun sourceParserBytes(encodedBytes: Long): Long = 262144L + 3 * encodedBytes.coerceIn(0L, 1048576L)
