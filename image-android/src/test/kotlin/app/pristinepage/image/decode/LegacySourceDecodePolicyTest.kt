package app.pristinepage.image.decode

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceInspection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Host policy controls for the API 26/27 BitmapFactory identity; no Android codec is used here. */
class LegacySourceDecodePolicyTest {
    private val build = "pristinepage-jvm-test-build"

    private fun inspection(
        fingerprint: String,
        mime: String = "image/jpeg",
        profileSha256: String? = null,
        orientation: Int = 1,
    ): SourceInspection {
        val encoded = if (orientation in 5..8) PixelSize(2, 3) else PixelSize(3, 2)
        val normalized = if (orientation in 5..8) PixelSize(3, 2) else PixelSize(3, 2)
        return SourceInspection(mime, encoded, normalized, orientation, profileSha256, fingerprint, "a".repeat(64))
    }

    private fun refusal(inspection: SourceInspection, sdk: Int): RepositoryFailure =
        assertThrows(RepositoryFailure::class.java) {
            SourceDecodePolicy.requireReproducible(inspection, sdk, build)
        }

    @Test fun legacyIdentityIsAcceptedForEveryUnprofiledSdrMimeAtItsOwnApi() {
        for (sdk in 26..27) {
            val legacy = SourceDecodePolicy.legacyFingerprint(sdk, build)
            for (mime in listOf("image/jpeg", "image/png", "image/webp")) {
                SourceDecodePolicy.requireReproducible(inspection(legacy, mime = mime), sdk, build)
            }
        }
    }

    @Test fun legacyIdentityIsNotReusedOnTheStrictCodecOrAcrossApis() {
        val legacy26 = SourceDecodePolicy.legacyFingerprint(26, build)
        assertEquals(OperationErrorCode.UNSUPPORTED_VERSION,
            refusal(inspection(legacy26), 28).error.code)
        assertEquals("source_conversion_unavailable", refusal(inspection(legacy26), 28).error.safeMessageKey)
        // A record from API 26 must be re-decoded, not accepted, on API 27.
        assertEquals(OperationErrorCode.UNSUPPORTED_VERSION, refusal(inspection(legacy26), 27).error.code)
        // The legacy path never admits a recorded profile.
        assertEquals(OperationErrorCode.UNSUPPORTED_VERSION,
            refusal(inspection(legacy26, profileSha256 = "b".repeat(64)), 26).error.code)
    }

    @Test fun forgedImageDecoderIdentityAtTheLegacyApiIsRefused() {
        val forged = SourceDecodePolicy.fingerprint(26, build)
        val failure = refusal(inspection(forged), 26)
        assertEquals(OperationErrorCode.UNSUPPORTED_VERSION, failure.error.code)
        assertEquals("source_conversion_unavailable", failure.error.safeMessageKey)
    }

    @Test fun portablePixelsRejectACrossCodecIdentityEvenWhenPixelsMatch() {
        val pixels = ByteArray(3 * 2 * 3) { ((it * 5) and 255).toByte() }
        RgbImage(3, 2, 9, pixels).use { image ->
            val legacy = SourceDecodePolicy.legacyFingerprint(26, build)
            val strict = SourceDecodePolicy.fingerprint(28, build)
            val hash = CanonicalSourcePixels.hash(image, legacy) {}
            val recorded = inspection(legacy, mime = "image/png").copy(sourcePixelHash = hash)
            val observed = inspection(strict, mime = "image/png")
            assertFalse(PortableSourcePixels.proves(recorded, observed, image))
            // Same-codec build movement remains pixel-verified, not rejected by build identity alone.
            val strictHash = CanonicalSourcePixels.hash(image, strict) {}
            val strictRecorded = inspection(strict, mime = "image/png").copy(sourcePixelHash = strictHash)
            assertTrue(PortableSourcePixels.proves(strictRecorded, observed, image))
        }
    }

    @Test fun portablePixelsAcceptTheLegacyIdentityButRejectAProjectionSuffixOrWrongRaster() {
        val pixels = ByteArray(3 * 2 * 3) { ((it * 7) and 255).toByte() }
        RgbImage(3, 2, 9, pixels).use { image ->
            for (sdk in 26..27) {
                val legacy = SourceDecodePolicy.legacyFingerprint(sdk, build)
                val hash = CanonicalSourcePixels.hash(image, legacy) {}
                val recorded = inspection(legacy, mime = "image/png").copy(sourcePixelHash = hash)
                assertTrue(PortableSourcePixels.proves(recorded, recorded, image))
            }
            val legacy26 = SourceDecodePolicy.legacyFingerprint(26, build)
            val hash26 = CanonicalSourcePixels.hash(image, legacy26) {}
            val recorded = inspection(legacy26, mime = "image/png").copy(sourcePixelHash = hash26)
            // The legacy producer never emits a projected-JPEG suffix.
            val unresolved = "$legacy26/jpeg-camera-view-v1"
            assertFalse(PortableSourcePixels.proves(recorded.copy(conversionFingerprint = unresolved), recorded, image))
            val wrong = pixels.copyOf().apply { this[0] = (this[0].toInt() + 1).toByte() }
            RgbImage(3, 2, 9, wrong).use { changed ->
                assertFalse(PortableSourcePixels.proves(recorded, recorded, changed))
            }
        }
    }
}
