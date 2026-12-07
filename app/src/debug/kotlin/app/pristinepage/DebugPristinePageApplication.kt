package app.pristinepage

import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.provider.GcdrNetAppearanceCpu
import app.pristinepage.image.provider.ProviderAppearanceRuntime

/**
 * Debug-only composition for the private GC appearance candidate. The release
 * Application keeps the null factory, so no runtime, model card or provider
 * becomes selectable in the release APK.
 */
class DebugPristinePageApplication : PristinePageApplication() {
    override fun appearanceFactory(): (android.content.Context, ImageAllocationBudget) -> ProviderAppearanceRuntime? =
        { context, _ ->
            GcdrNetAppearanceCpu(context.noBackupFilesDir.toPath().resolve("appearance-models"))
        }
}
