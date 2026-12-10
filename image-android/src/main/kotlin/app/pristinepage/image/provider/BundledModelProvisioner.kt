package app.pristinepage.image.provider

import android.content.res.AssetManager
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Exact model bytes provisioned only by the publication build.
 *
 * The default and debug variants contain no `assets/models/` entries; the publication
 * Gradle path verifies each source file by byte count and SHA-256 and copies it into
 * the release assets. This object is the runtime half of the same closed contract:
 * an absent bundled asset is a no-op, while an asset that is present must match the
 * pinned specification exactly before it can be installed into the private store.
 */
internal object BundledModelProvisioner {
    data class Entry(val assetName: String, val spec: ModelAssetSpec)

    /** DocQuad detection and Paddle UVDoc curved correction live in the geometry store. */
    val geometry = listOf(
        Entry("docquadnet256_trained_opset17.ort", ProviderRegistry.docQuad.asset),
        Entry("uvdoc-inference.onnx", ProviderRegistry.uvDoc.asset),
    )

    /** GC-Net and DR-Net are both shipped; the standard product runtime selects only the protected GC field. */
    val appearance = listOf(
        Entry("gcdrnet_gcnet_sim.onnx", GcdrNetModels.GC),
        Entry("gcdrnet_drnet_sim.onnx", GcdrNetModels.DR),
    )

    /**
     * Installs each entry that is absent or damaged when the build actually bundled it.
     * A null stream means this is not a model-inclusive build for that entry, so the
     * caller's ordinary NEEDS_MODEL state remains truthful. A present byte source that
     * fails the pinned length or digest throws; it is never accepted as a provider.
     */
    fun provision(
        store: ModelAssetStore,
        entries: List<Entry>,
        open: (String) -> InputStream?,
        checkpoint: () -> Unit = {},
    ) {
        for (entry in entries) {
            checkpoint()
            if (store.status(entry.spec, checkpoint) == ModelAssetStatus.VERIFIED) continue
            val stream = open(entry.assetName) ?: continue
            checkpoint()
            store.install(entry.spec, checkpoint, repairInvalid = true) { stream }
        }
    }
}

/** Android asset adapter used by the two private stores. */
internal class BundledModelAssets(private val assets: AssetManager) {
    fun provisionGeometry(store: ModelAssetStore) =
        BundledModelProvisioner.provision(store, BundledModelProvisioner.geometry, ::open)

    fun provisionAppearance(store: ModelAssetStore) =
        BundledModelProvisioner.provision(store, BundledModelProvisioner.appearance, ::open)

    private fun open(name: String): InputStream? = try {
        assets.open("models/$name")
    } catch (_: FileNotFoundException) {
        null
    }
}
