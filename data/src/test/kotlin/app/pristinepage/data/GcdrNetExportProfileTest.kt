package app.pristinepage.data

import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.data.model.OrdinaryExportProfile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Frozen descriptor and asset-set identities for the protected GC appearance candidate. */
class GcdrNetExportProfileTest {
    private val profile = OrdinaryExportProfile("classical-v1", "rgb8-v1", "android-cpu", "binary64")
    private val gc = AppearanceRecipe.ProviderAppearanceV1(
        GcdrNetGc.PROVIDER_ID, GcdrNetGc.CONTRACT_VERSION, GcdrNetGc.ASSET_SHA256,
        GcdrNetGc.VARIANT_ID, GcdrNetGc.PROFILE_SHA256, GcdrNetGc.MEDIUM,
    )

    @Test
    fun emptyAndUvDocAssetSetsRetainTheirExistingDomain() {
        assertEquals("a12c03626312b7d59e4d6f9ebf02fceb17576fe482a5f5cd4d43a21500464b1f", OrdinaryExportProfile.emptyAssetSetHash)
        assertEquals("692faca4e114c6f259e74276cd18725a7b9057fc0f60cce5a0401bf3b41b8a3c", OrdinaryExportProfile.uvDocAssetSetHash)
        assertEquals(OrdinaryExportProfile.uvDocAssetSetHash, profile.assetSetHash(PaddleUvDoc.reference, null))
        assertEquals(OrdinaryExportProfile.emptyAssetSetHash, profile.assetSetHash(null, null))
    }

    @Test
    fun gcAssetSetAndCombinedSetAreDistinctFromTheUvDocSet() {
        assertEquals("45231b548c250e64083db0f9128326f1d7debf7471a54064fdad7b50ea2d78be", OrdinaryExportProfile.gcAssetSetHash)
        assertEquals("251a817bdd529a23ae0264efd0a596dd3ffc3fbdceaa044bf46195deb20f99e4", OrdinaryExportProfile.uvDocGcAssetSetHash)
        assertEquals(OrdinaryExportProfile.gcAssetSetHash, profile.assetSetHash(null, gc))
        assertEquals(OrdinaryExportProfile.uvDocGcAssetSetHash, profile.assetSetHash(PaddleUvDoc.reference, gc))
        assertNotEquals(OrdinaryExportProfile.uvDocAssetSetHash, OrdinaryExportProfile.gcAssetSetHash)
    }

    @Test
    fun gcDescriptorIncludesStrengthAndTheExactProfileAndAsset() {
        val expected = ("{\"backend\":\"android-cpu\",\"encodingVersion\":\"rgb8-v1\",\"precision\":\"binary64\",\"providers\":[{" +
            "\"assetSha256\":\"${GcdrNetGc.ASSET_SHA256}\",\"contractVersion\":1,\"precision\":\"${GcdrNetGc.PRECISION}\"," +
            "\"profileSha256\":\"${GcdrNetGc.PROFILE_SHA256}\",\"providerId\":\"${GcdrNetGc.PROVIDER_ID}\"," +
            "\"runtime\":\"${GcdrNetGc.RUNTIME}\",\"strength\":0.5,\"variantId\":\"${GcdrNetGc.VARIANT_ID}\"}],\"version\":1}")
            .toByteArray()
        assertArrayEquals(expected, profile.providerDescriptor(null, gc))
        assertArrayEquals(profile.providerDescriptor(), profile.providerDescriptor(null, null))
    }

    @Test
    fun combinedDescriptorCarriesBothProvidersAndRejectsAnUnsupportedAppearanceIdentity() {
        val bytes = profile.providerDescriptor(PaddleUvDoc.reference, gc).decodeToString()
        assertEquals(true, bytes.contains(PaddleUvDoc.ID))
        assertEquals(true, bytes.contains(GcdrNetGc.PROVIDER_ID))
        val unsupported = gc.copy(profileSha256 = "b".repeat(64))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { profile.providerDescriptor(null, unsupported) }
    }
}
