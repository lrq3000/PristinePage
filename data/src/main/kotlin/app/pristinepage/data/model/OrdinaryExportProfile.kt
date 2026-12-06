package app.pristinepage.data.model

import app.pristinepage.core.pipeline.requireWellFormedUnicode
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.ProviderReference
import java.security.MessageDigest
import kotlinx.serialization.json.*

/** Freeze and replay must agree on every byte, including for previously frozen empty-provider descriptors. This describes the requested execution, not proof that the graph ran. */
class OrdinaryExportProfile(val rendererVersion: String, val encodingVersion: String, val backend: String, val precision: String) {
    init {
        for (value in listOf(rendererVersion,encodingVersion,backend,precision)) { require(value.isNotBlank() && value.length <= 128); requireWellFormedUnicode(value) }
    }
    fun providerDescriptor(): ByteArray = providerDescriptor(null)

    fun providerDescriptor(uvDoc: ProviderReference?): ByteArray = buildJsonObject {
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
        }
        put("version", 1)
    }.toString().encodeToByteArray()
    companion object {
        val emptyAssetSetHash: String = MessageDigest.getInstance("SHA-256").digest("pristinepage-export-assets-v1\u0000".toByteArray() + byteArrayOf(0,0,0,0)).joinToString("") { "%02x".format(it.toInt() and 255) }
        // Same domain and big-endian cardinality as the empty set, followed by the singleton's raw 32-byte digest.
        val uvDocAssetSetHash: String = MessageDigest.getInstance("SHA-256").digest(
            "pristinepage-export-assets-v1\u0000".encodeToByteArray() + byteArrayOf(0, 0, 0, 1) + PaddleUvDoc.SHA256.hexToByteArray()
        ).toHexString()
    }
}
