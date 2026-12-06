package app.pristinepage.image.provider

import java.io.IOException
import app.pristinepage.core.recipe.PaddleUvDoc

internal enum class ProviderRole { DETECTION, GEOMETRY_IMAGE }

internal enum class ProviderModelFormat { ORT, ONNX }

internal enum class ProviderExecutionBlock { ANDROID_RUNTIME_UNQUALIFIED }

/** Pinned candidate metadata, not the release allowlist or permission to open a runtime session. */
internal data class ProviderManifest(
    val profileId: String,
    val role: ProviderRole,
    val format: ProviderModelFormat,
    val asset: ModelAssetSpec,
) {
    // No paired transform is exposed by either candidate. The DocQuad mask is a detection head, not protection.
    val supportsPairedProtection: Boolean get() = false
}

/** A null integrity status means storage could not be inspected; it is not evidence of an absent file. */
internal data class ProviderCandidateState(
    val manifest: ProviderManifest,
    val assetStatus: ModelAssetStatus?,
    val selectable: Boolean,
) {
    val executionBlock: ProviderExecutionBlock? get() = if (selectable) null else ProviderExecutionBlock.ANDROID_RUNTIME_UNQUALIFIED
}

/** Local-only, read-only enumeration. Call off the UI thread: the store hashes the actual installed bytes. */
internal class ProviderRegistry(
    private val store: ModelAssetStore,
    manifests: List<ProviderManifest> = candidates,
    private val cpuAvailable: () -> Boolean = { false },
) {
    private val entries = manifests.toList()

    fun states(checkpoint: () -> Unit = {}): List<ProviderCandidateState> = entries.map { manifest ->
        val integrity = try {
            store.status(manifest.asset, checkpoint)
        } catch (_: IOException) {
            null
        }
        val supported = when (manifest.profileId) {
            docQuad.profileId -> manifest.role == ProviderRole.DETECTION && manifest.format == ProviderModelFormat.ORT
            PaddleUvDoc.ID -> manifest.role == ProviderRole.GEOMETRY_IMAGE && manifest.format == ProviderModelFormat.ONNX &&
                manifest.asset.copy(peakInferenceBytes = null) == uvDoc.asset
            else -> false
        }
        val selectable = integrity == ModelAssetStatus.VERIFIED && supported && manifest.asset.peakInferenceBytes != null && cpuAvailable()
        ProviderCandidateState(manifest, integrity, selectable)
    }

    companion object {
        val docQuad = ProviderManifest(
            "docquad_heatmap_minimal_v1", ProviderRole.DETECTION, ProviderModelFormat.ORT,
            ModelAssetSpec(
                "docquad", 1, 13_404_960L,
                "f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a", peakInferenceBytes = null,
            ),
        )
        val uvDoc = ProviderManifest(
            PaddleUvDoc.ID, ProviderRole.GEOMETRY_IMAGE, ProviderModelFormat.ONNX,
            ModelAssetSpec("paddle-uvdoc", 1, 31_684_150L, PaddleUvDoc.SHA256, peakInferenceBytes = null),
        )
        private val candidates = listOf(docQuad, uvDoc)
    }
}
