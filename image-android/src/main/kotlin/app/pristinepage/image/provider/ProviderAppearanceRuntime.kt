package app.pristinepage.image.provider

import app.pristinepage.core.image.ProtectionMask
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.ProviderReference
import java.io.InputStream

/**
 * Debug-appearance boundary. The runtime owns only the private GC asset and its
 * ORT session; all candidate clipping, protection and the single blend remain in
 * [app.pristinepage.core.image.GcdrNetGcField]. Release builds have no
 * implementation and therefore no selectable provider.
 */
interface ProviderAppearanceRuntime {
    enum class Availability { UNSUPPORTED, NEEDS_MODEL, INVALID_MODEL, INSUFFICIENT_MEMORY, READY, UNAVAILABLE }

    val reference: ProviderReference
    val runtime: String
    val precision: String
    val assetBytes: Long

    /** True only when render() returns a new packed image owned by the caller, not a retained/borrowed input. */
    val returnsDetachedImage: Boolean get() = false

    /**
     * Release optional native session/workspace memory without uninstalling the
     * model or changing availability. The next render may reopen lazily.
     */
    fun releaseMemory() {}

    fun availability(checkpoint: () -> Unit = {}): Availability

    fun importModel(checkpoint: () -> Unit = {}, source: () -> InputStream)

    fun workspaceBytes(width: Int, height: Int): Long

    fun render(
        input: RgbImage,
        recipe: AppearanceRecipe.ProviderAppearanceV1,
        protection: ProtectionMask?,
        checkpoint: () -> Unit,
    ): RgbImage
}
