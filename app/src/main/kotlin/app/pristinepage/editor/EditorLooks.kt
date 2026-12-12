package app.pristinepage.editor

import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.GcdrNetGc

/** These are documented complete presets, not labels for one hidden filter. The geometry/source binding is preserved; UI must disclose finishing changes and never substitute a recipe for an unknown/gated method. */
object EditorLooks {
    /** Compare the chosen method without treating ordinary strength/finishing edits as method choices. */
    internal fun isMethod(recipe: Recipe, look: EditorLookCard): Boolean {
        // Light and Medium are strength presets for the same provider and profile.
        if (look.neural) return (recipe.appearance as? AppearanceRecipe.ProviderAppearanceV1)?.let(GcdrNetGc::supports) == true
        val preset = select(recipe, look.id)
        if (look == EditorLookCard.NONE) return recipe == preset
        return recipe.appearance::class == preset.appearance::class && recipe.binary?.let { it::class } == preset.binary?.let { it::class }
    }

    @JvmStatic fun select(recipe: Recipe, id: String): Recipe = when (id) {
        "none" -> recipe.copy(appearance = AppearanceRecipe.NoneV1, denoise = null, detail = null, binary = null)
        "paper" -> recipe.copy(appearance = AppearanceRecipe.PaperGainV1(), binary = null)
        "natural" -> recipe.copy(appearance = AppearanceRecipe.NaturalLV1(), binary = null)
        "document-color" -> recipe.copy(appearance = recipe.appearance as? AppearanceRecipe.DocumentColorV1 ?: AppearanceRecipe.DocumentColorV1(), binary = null)
        "paper-shadow" -> recipe.copy(appearance = recipe.appearance as? AppearanceRecipe.PaperShadowV1 ?: AppearanceRecipe.PaperShadowV1(), binary = null)
        "color-boost" -> recipe.copy(appearance = recipe.appearance as? AppearanceRecipe.ColorBoostV1 ?: AppearanceRecipe.ColorBoostV1(), binary = null)
        "gray" -> recipe.copy(appearance = AppearanceRecipe.NoneV1, binary = BinaryRecipe.GrayscaleV1)
        "binary" -> recipe.copy(appearance = AppearanceRecipe.NoneV1, detail = null, binary = BinaryRecipe.SauvolaV1())
        "neural-light" -> neural(recipe, GcdrNetGc.LIGHT)
        "neural-medium" -> neural(recipe, GcdrNetGc.MEDIUM)
        else -> throw IllegalArgumentException("Unknown editor Look")
    }

    private fun neural(recipe: Recipe, strength: Double): Recipe {
        val reference = GcdrNetGc.reference
        return recipe.copy(
            appearance = AppearanceRecipe.ProviderAppearanceV1(
                reference.providerId, reference.contractVersion, reference.assetSha256, reference.variantId, reference.profileSha256, strength,
            ),
            denoise = null,
            detail = null,
            binary = null,
        )
    }
}
