package app.pristinepage.batch

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.AutomaticRecipeCodec
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.editor.EditorLookCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class OrientationMethod(val id: String, val choice: AutomaticOrientationChoice) {
    TEXT_LINES("text-lines", AutomaticOrientationChoice.EXIF_THEN_TEXT_LINES),
    PHOTO_ONLY("photo-only", AutomaticOrientationChoice.EXIF_ONLY),
}

internal enum class OutlineMethod(val id: String, val choice: AutomaticGeometryChoice) {
    CLASSICAL_EDGES("classical-edges", AutomaticGeometryChoice.CLASSICAL_EDGES),
    DOC_QUAD("doc-quad", AutomaticGeometryChoice.NEURAL_DOC_QUAD),
    WHOLE_IMAGE("whole-image", AutomaticGeometryChoice.WHOLE_IMAGE),
}

internal enum class ShapeMethod(val id: String) {
    PERSPECTIVE("perspective"),
    CLASSICAL_CURVE("classical-curve");

    fun matches(geometry: GeometryRecipe): Boolean = when (this) {
        PERSPECTIVE -> geometry is GeometryRecipe.Perspective
        CLASSICAL_CURVE -> geometry is GeometryRecipe.ManualCurveFourSides && !geometry.straight
    }
}

internal data class BatchMethodSnapshot(
    val recipe: AutomaticRecipe,
    val correction: EditorLookCard? = null,
    val outline: OutlineMethod? = null,
    val shape: ShapeMethod = ShapeMethod.PERSPECTIVE,
)

/**
 * Process-owned memory of automatic scan choices. The historical batch recipe is separate from confirmed defaults.
 *
 * It stores no photo, title, source binding, page point or picker reference. A malformed or future stored value falls
 * back to the documented defaults; it is not silently repaired or overwritten until the next real choice.
 */
class AutomaticRecipePreferences internal constructor(private val storage: SharedPreferences) {
    constructor(context: Context, name: String = "pristinepage.automatic.v1") :
        this(context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE))

    private val current = MutableStateFlow(read(readId(KEY)))
    val recipe = current.asStateFlow()
    private val currentCorrection = MutableStateFlow(correction())
    internal val correctionSetting = currentCorrection.asStateFlow()
    private val currentOrientation = MutableStateFlow(readId(ORIENTATION_KEY))
    private val currentOutline = MutableStateFlow(readId(OUTLINE_KEY))
    private val currentShape = MutableStateFlow(readId(SHAPE_KEY))
    internal val orientationSetting = currentOrientation.asStateFlow()
    internal val outlineSetting = currentOutline.asStateFlow()
    internal val shapeSetting = currentShape.asStateFlow()
    private var nextCorrectionConfirmation = 0L
    private var lastAcceptedCorrectionConfirmation = 0L
    private var nextShapeConfirmation = 0L
    private var lastAcceptedShapeConfirmation = 0L

    fun load(): AutomaticRecipe = current.value

    /** Freeze independent method selections once per batch. Missing fields inherit the historical record without rewriting it. */
    @Synchronized internal fun batchDefaults(): BatchMethodSnapshot {
        val legacy = load()
        val orientation = OrientationMethod.entries.firstOrNull { it.id == currentOrientation.value }
        val outline = OutlineMethod.entries.firstOrNull { it.id == currentOutline.value }
        val shape = ShapeMethod.entries.firstOrNull { it.id == currentShape.value } ?: ShapeMethod.PERSPECTIVE
        return BatchMethodSnapshot(
            legacy.copy(orientation = orientation?.choice ?: legacy.orientation, geometry = outline?.choice ?: legacy.geometry),
            currentCorrection.value, outline, shape,
        )
    }

    internal fun setOrientationFromSettings(method: OrientationMethod?): Boolean =
        writeMethod(ORIENTATION_KEY, method?.id, currentOrientation)

    internal fun setOutlineFromSettings(method: OutlineMethod?): Boolean =
        writeMethod(OUTLINE_KEY, method?.id, currentOutline)

    @Synchronized internal fun setShapeFromSettings(method: ShapeMethod): Boolean =
        recordShape(++nextShapeConfirmation, method)

    @Synchronized internal fun beginShapeConfirmation(): Long = ++nextShapeConfirmation

    @Synchronized internal fun rememberShape(confirmation: Long, method: ShapeMethod) {
        recordShape(confirmation, method)
    }

    private fun recordShape(confirmation: Long, method: ShapeMethod): Boolean {
        if (confirmation <= lastAcceptedShapeConfirmation || confirmation > nextShapeConfirmation) return false
        lastAcceptedShapeConfirmation = confirmation
        return writeMethod(SHAPE_KEY, method.id, currentShape)
    }

    @Synchronized private fun writeMethod(key: String, id: String?, state: MutableStateFlow<String?>): Boolean {
        try { storage.edit { if (id == null) remove(key) else putString(key, id) } }
        catch (_: RuntimeException) { return false }
        state.value = id
        return true
    }

    private fun readId(key: String): String? =
        try { storage.getString(key, null) } catch (_: RuntimeException) { null }

    internal fun correction(): EditorLookCard? {
        val id = readId(CORRECTION_KEY)
        return EditorLookCard.entries.firstOrNull { it.id == id }
    }

    internal fun hasUnknownCorrection(): Boolean = readId(CORRECTION_KEY)?.let { id ->
        EditorLookCard.entries.none { it.id == id }
    } == true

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
        const val ORIENTATION_KEY = "confirmed-orientation-v1"
        const val OUTLINE_KEY = "confirmed-outline-v1"
        const val SHAPE_KEY = "confirmed-shape-v1"
    }
}
