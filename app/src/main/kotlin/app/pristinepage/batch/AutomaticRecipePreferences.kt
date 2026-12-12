package app.pristinepage.batch

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.AutomaticRecipeCodec
import app.pristinepage.editor.EditorLookCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-owned memory of automatic scan choices. The historical batch recipe is separate from confirmed defaults.
 *
 * It stores no photo, title, source binding, page point or picker reference. A malformed or future stored value falls
 * back to the documented defaults; it is not silently repaired or overwritten until the next real choice.
 */
class AutomaticRecipePreferences internal constructor(private val storage: SharedPreferences) {
    constructor(context: Context, name: String = "pristinepage.automatic.v1") :
        this(context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE))

    private val current = MutableStateFlow(read(try { storage.getString(KEY, null) } catch (_: RuntimeException) { null }))
    val recipe = current.asStateFlow()
    private val currentCorrection = MutableStateFlow(correction())
    internal val correctionSetting = currentCorrection.asStateFlow()
    private var nextCorrectionConfirmation = 0L
    private var lastAcceptedCorrectionConfirmation = 0L

    fun load(): AutomaticRecipe = current.value

    internal fun correction(): EditorLookCard? {
        val id = try { storage.getString(CORRECTION_KEY, null) } catch (_: RuntimeException) { null }
        return EditorLookCard.entries.firstOrNull { it.id == id }
    }

    @Synchronized internal fun beginCorrectionConfirmation(): Long = ++nextCorrectionConfirmation

    @Synchronized internal fun setCorrectionFromSettings(look: EditorLookCard): Boolean =
        recordCorrection(++nextCorrectionConfirmation, look)

    @Synchronized internal fun rememberCorrection(confirmation: Long, look: EditorLookCard) {
        recordCorrection(confirmation, look)
    }

    private fun recordCorrection(confirmation: Long, look: EditorLookCard): Boolean {
        // A later explicit choice or verified save fences older saves, even if the preference write is refused.
        if (confirmation <= lastAcceptedCorrectionConfirmation || confirmation > nextCorrectionConfirmation) return false
        lastAcceptedCorrectionConfirmation = confirmation
        try { storage.edit { putString(CORRECTION_KEY, look.id) } }
        catch (_: RuntimeException) { return false }
        currentCorrection.value = look
        return true
    }

    fun rememberGeometry(choice: AutomaticGeometryChoice) = update { it.withGeometry(choice) }

    fun rememberOrientation(choice: AutomaticOrientationChoice) = update { it.withOrientation(choice) }

    @Synchronized private fun update(transform: (AutomaticRecipe) -> AutomaticRecipe) {
        val next = transform(current.value)
        if (next == current.value) return
        // This is a convenience memory, never a reason to fail a save or a Compose click. A bounded-record refusal
        // leaves the previous value in place.
        val encoded = try { AutomaticRecipeCodec.encode(next).toString(Charsets.UTF_8) }
        catch (_: IllegalArgumentException) { return }
        try { storage.edit { putString(KEY, encoded) } }
        catch (_: RuntimeException) { return }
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
        const val CORRECTION_KEY = "confirmed-correction-v1"
    }
}
