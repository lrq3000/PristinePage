package app.pristinepage.batch

import android.content.Context
import androidx.core.content.edit
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.AutomaticRecipeCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-owned memory of the last confirmed automatic stage choices.
 *
 * It stores no photo, title, source binding, page point or picker reference. A malformed or future stored value falls
 * back to the documented defaults; it is not silently repaired or overwritten until the next real choice.
 */
class AutomaticRecipePreferences(context: Context, name: String = "pristinepage.automatic.v1") {
    private val storage = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val current = MutableStateFlow(read(storage.getString(KEY, null)))
    val recipe = current.asStateFlow()

    fun load(): AutomaticRecipe = current.value

    fun rememberAppearance(saved: Recipe) = update { it.rememberAppearance(saved) }

    fun rememberGeometry(choice: AutomaticGeometryChoice) = update { it.withGeometry(choice) }

    fun rememberOrientation(choice: AutomaticOrientationChoice) = update { it.withOrientation(choice) }

    @Synchronized private fun update(transform: (AutomaticRecipe) -> AutomaticRecipe) {
        val next = transform(current.value)
        if (next == current.value) return
        val encoded = AutomaticRecipeCodec.encode(next).toString(Charsets.UTF_8)
        storage.edit { putString(KEY, encoded) }
        current.value = next
    }

    private fun read(raw: String?): AutomaticRecipe {
        if (raw == null) return AutomaticRecipe.DEFAULT
        return try {
            AutomaticRecipeCodec.decode(raw.toByteArray(Charsets.UTF_8))
        } catch (_: IllegalArgumentException) {
            AutomaticRecipe.DEFAULT
        }
    }

    private companion object {
        const val KEY = "automatic-recipe-v1"
    }
}
