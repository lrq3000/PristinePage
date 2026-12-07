package app.pristinepage.core.recipe

import app.pristinepage.core.pipeline.Recipe
import kotlinx.serialization.Serializable

/** Which evidence the batch orientation stage may use. EXIF has already been applied by the decoder at this point. */
@Serializable enum class AutomaticOrientationChoice { EXIF_THEN_TEXT_LINES, EXIF_ONLY, OSD_IF_AVAILABLE }

/** Stage-level geometry intent. It never contains page corners, curve handles or a source binding. */
@Serializable enum class AutomaticGeometryChoice { CLASSICAL_EDGES, NEURAL_DOC_QUAD, WHOLE_IMAGE }

/**
 * Page-independent photometric stages remembered from the last confirmed manual choice.
 *
 * A provider-backed selection keeps one previous classical appearance as its fallback. That is the single seam the
 * separately developed neural appearance branch needs: it stores a normal ProviderAppearanceV1 through the existing
 * recipe contract, while this record already knows how to keep and use a classical fallback when the model is absent.
 */
@Serializable data class AutomaticAppearance(
    val selected: AppearanceRecipe = AppearanceRecipe.PaperGainV1(),
    val fallback: AppearanceRecipe? = null,
    val denoise: DenoiseRecipe? = null,
    val detail: DetailRecipe? = null,
    val binary: BinaryRecipe? = null,
) {
    init { require(!(detail != null && binary is BinaryRecipe.SauvolaV1)) { "Detail and Sauvola cannot be combined" } }
}

/**
 * The complete last-used automatic stage record. It stores methods and page-independent photometric parameters only;
 * page-specific points remain in each page's own recipe.
 */
@Serializable data class AutomaticRecipe(
    val schemaVersion: Int = 1,
    val orientation: AutomaticOrientationChoice = AutomaticOrientationChoice.EXIF_THEN_TEXT_LINES,
    val geometry: AutomaticGeometryChoice = AutomaticGeometryChoice.CLASSICAL_EDGES,
    val appearance: AutomaticAppearance = AutomaticAppearance(),
) {
    init { require(schemaVersion == 1) }

    fun withGeometry(choice: AutomaticGeometryChoice): AutomaticRecipe = copy(geometry = choice)

    fun withOrientation(choice: AutomaticOrientationChoice): AutomaticRecipe = copy(orientation = choice)

    /**
     * Remember the photometric stages of a confirmed manual recipe. A provider-backed or gated appearance keeps the
     * previous classical appearance as fallback; a classical choice clears the now-unneeded fallback.
     */
    fun rememberAppearance(saved: Recipe): AutomaticRecipe {
        val next = saved.appearance
        val fallback = when {
            next.needsFallback() -> appearance.selected.takeIf { !it.needsFallback() } ?: appearance.fallback
            else -> null
        }
        return copy(appearance = AutomaticAppearance(
            selected = next,
            fallback = fallback,
            denoise = saved.denoise,
            detail = saved.detail,
            binary = saved.binary,
        ))
    }

    companion object {
        val DEFAULT = AutomaticRecipe()

        /**
         * Any appearance family outside the always-available classical set needs a fallback. The else branch is the
         * forward-compatible seam: a later provider-backed family is treated as gated without changing this record or
         * the batch processor.
         */
        private fun AppearanceRecipe.needsFallback(): Boolean = when (this) {
            AppearanceRecipe.NoneV1,
            is AppearanceRecipe.PaperGainV1,
            is AppearanceRecipe.NaturalLV1,
            is AppearanceRecipe.DocumentColorV1,
            is AppearanceRecipe.PaperShadowV1,
            is AppearanceRecipe.ColorBoostV1 -> false
            else -> true
        }
    }
}
