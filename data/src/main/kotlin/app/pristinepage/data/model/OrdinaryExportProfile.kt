package app.pristinepage.data.model

import app.pristinepage.core.pipeline.requireWellFormedUnicode
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.ProviderReference
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import kotlinx.serialization.json.*

/** Freeze and replay must agree on every byte, including for previously frozen empty-provider descriptors. This describes the requested execution, not proof that the graph ran. */
class OrdinaryExportProfile(val rendererVersion: String, val encodingVersion: String, val backend: String, val precision: String) {
    init {
        for (value in listOf(rendererVersion,encodingVersion,backend,precision)) { require(value.isNotBlank() && value.length <= 128); requireWellFormedUnicode(value) }
    }
    fun providerDescriptor(): ByteArray = providerDescriptor(null, null)

    fun providerDescriptor(uvDoc: ProviderReference?): ByteArray = providerDescriptor(uvDoc, null)

    fun providerDescriptor(uvDoc: ProviderReference?, appearance: AppearanceRecipe.ProviderAppearanceV1?): ByteArray = buildJsonObject {
        put("backend", backend)
        put("encodingVersion", encodingVersion)
        put("precision", precision)
        putJsonArray("providers") {
            if (uvDoc != null) {
                require(uvDoc == PaddleUvDoc.reference || uvDoc == PaddleUvDoc.nativeReference)
                addJsonObject {
                    put("assetSha256", uvDoc.assetSha256)
                    put("contractVersion", uvDoc.contractVersion)
                    put("precision", PaddleUvDoc.PRECISION)
                    put("profileSha256", uvDoc.profileSha256)
                    put("providerId", uvDoc.providerId)
                    put("runtime", PaddleUvDoc.RUNTIME)
                    put("variantId", uvDoc.variantId)
                }
            }
            if (appearance != null) {
                require(GcdrNetGc.supports(appearance)) { "Unsupported appearance provider identity" }
                addJsonObject {
                    put("assetSha256", appearance.assetSha256)
                    put("contractVersion", appearance.contractVersion)
                    put("precision", GcdrNetGc.PRECISION)
                    put("profileSha256", appearance.profileSha256)
                    put("providerId", appearance.providerId)
                    put("runtime", GcdrNetGc.RUNTIME)
                    put("strength", appearance.strength)
                    put("variantId", appearance.variantId)
                }
            }
        }
        put("version", 1)
    }.toString().encodeToByteArray()

    fun assetSetHash(uvDoc: ProviderReference?, appearance: AppearanceRecipe.ProviderAppearanceV1?): String {
        if (uvDoc != null) require(uvDoc == PaddleUvDoc.reference || uvDoc == PaddleUvDoc.nativeReference)
        if (appearance != null) require(GcdrNetGc.supports(appearance)) { "Unsupported appearance provider identity" }
        val hashes = ArrayList<String>(2)
        if (uvDoc != null) hashes += uvDoc.assetSha256
        if (appearance != null) hashes += appearance.assetSha256
        return assetSetHash(hashes)
    }

    companion object {
        val emptyAssetSetHash: String = assetSetHash(emptyList())
        // Same domain and big-endian cardinality as the empty set, followed by the singleton's raw 32-byte digest.
        val uvDocAssetSetHash: String = assetSetHash(listOf(PaddleUvDoc.SHA256))
        val gcAssetSetHash: String = assetSetHash(listOf(GcdrNetGc.ASSET_SHA256))
        val uvDocGcAssetSetHash: String = assetSetHash(listOf(PaddleUvDoc.SHA256, GcdrNetGc.ASSET_SHA256))

        private fun assetSetHash(hashes: List<String>): String {
            val unique = hashes.toSortedSet()
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.write("pristinepage-export-assets-v1\u0000".encodeToByteArray())
                output.writeInt(unique.size)
                for (hash in unique) output.write(hash.hexToByteArray())
            }
            return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).toHexString()
        }
    }
}
