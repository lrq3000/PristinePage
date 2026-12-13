package app.pristinepage.editor

import app.pristinepage.batch.ShapeMethod
import app.pristinepage.core.pipeline.Recipe

/** Main-confined immutable draft snapshots. Undo/Redo never processes pixels or writes revisions; accept is called ONLY after the matching repository CAS is confirmed saved. The accepted baseline survives draft eviction so Discard always restores the last confirmed recipe. */
class RecipeHistory(initial: Recipe, private val limit: Int = 20) {
    private data class Draft(
        val recipe: Recipe, val correction: EditorLookCard? = null, val shape: ShapeMethod? = null,
        val correctionOrder: Long? = null, val shapeOrder: Long? = null,
    )

    init { require(limit in 1..100) { "Draft history must be bounded" } }
    private var acceptedDraft = Draft(initial)
    val accepted get() = acceptedDraft.recipe
    private var draft = acceptedDraft
    val current get() = draft.recipe
    internal val correction get() = draft.correction
    internal val shape get() = draft.shape
    internal val correctionOrder get() = draft.correctionOrder
    internal val shapeOrder get() = draft.shapeOrder
    internal fun correctionForPublication(): EditorLookCard? =
        correction?.takeIf { correctionOrder != null || it == acceptedDraft.correction || !EditorLooks.isMethod(accepted, it) }
    private val undo = ArrayDeque<Draft>()
    private val redo = ArrayDeque<Draft>()
    private var gestureStart: Draft? = null
    private val gestureChanged get() = gestureStart?.let { it != draft } == true
    val canUndo get() = gestureChanged || undo.isNotEmpty()
    val canRedo get() = !gestureChanged && redo.isNotEmpty()
    val dirty get() = current != accepted
    internal val pendingGuidedShapeChange get() = shape != acceptedDraft.shape || shapeOrder != acceptedDraft.shapeOrder
    internal val pendingGuidedCorrectionChange get() = correctionOrder != null && correctionOrder != acceptedDraft.correctionOrder

    internal fun beginGesture() { check(gestureStart == null); gestureStart = draft }

    /** Live replacements are visible immediately; only the net change consumes one bounded history slot. */
    internal fun endGesture() {
        val start = gestureStart ?: return
        gestureStart = null
        if (draft != start) recordUndo(start)
    }

    internal fun cancelGesture(): Boolean {
        val start = gestureStart ?: return false
        gestureStart = null
        val moved = draft != start
        draft = start
        return moved
    }

    fun replace(recipe: Recipe): Boolean = replace(recipe, correction)

    internal fun replace(
        recipe: Recipe, deliberateCorrection: EditorLookCard?, deliberateShape: ShapeMethod? = shape,
        newCorrectionOrder: Long? = correctionOrder, newShapeOrder: Long? = shapeOrder,
    ): Boolean {
        require(recipe.geometry.source == accepted.geometry.source) { "A page draft cannot rebind its source" }
        if (recipe == current) return false
        if (gestureStart == null) recordUndo(draft)
        draft = choices(recipe, deliberateCorrection, deliberateShape, newCorrectionOrder, newShapeOrder)
        return true
    }

    fun undo(): Recipe {
        endGesture()
        if (canUndo) { remember(redo, draft); draft = undo.removeLast() }
        return current
    }

    fun redo(): Recipe {
        endGesture()
        if (canRedo) { remember(undo, draft); draft = redo.removeLast() }
        return current
    }

    /** Keep history after Apply: Undo may create a new unsaved draft of an earlier recipe, never decrement the persisted revision. */
    fun accept() = accept(retainGuidedCorrection = false)

    internal fun accept(retainGuidedCorrection: Boolean, retainGuidedShape: Boolean = false) {
        endGesture()
        val pending = if (retainGuidedCorrection) correctionForPublication() else null
        val pendingShape = shape.takeIf { retainGuidedShape }
        // A private checkpoint has not published Shape. Undo may restore both an earlier recipe and its deliberate choice.
        acceptedDraft = choices(current, pending, pendingShape, correctionOrder, shapeOrder)
        draft = acceptedDraft
        clearChoices(undo, retainGuidedCorrection, retainGuidedShape)
        clearChoices(redo, retainGuidedCorrection, retainGuidedShape)
    }

    internal fun restoreGuidedChoices(look: EditorLookCard?, shape: ShapeMethod?, correctionOrder: Long? = null, shapeOrder: Long? = null) {
        acceptedDraft = choices(accepted, look, shape, correctionOrder, shapeOrder)
        draft = acceptedDraft
    }

    private fun choices(recipe: Recipe, look: EditorLookCard?, shape: ShapeMethod?, lookOrder: Long?, shapeOrder: Long?): Draft {
        val matchingLook = look?.takeIf { EditorLooks.isMethod(recipe, it) }
        val matchingShape = shape?.takeIf { it.matches(recipe.geometry) }
        return Draft(recipe, matchingLook, matchingShape, lookOrder.takeIf { matchingLook != null }, shapeOrder.takeIf { matchingShape != null })
    }

    fun discard() {
        gestureStart = null
        // Discard the working choice together with its recipe; an accepted guided checkpoint is still pending publication.
        draft = acceptedDraft
        undo.clear()
        redo.clear()
    }

    private fun clearChoices(history: ArrayDeque<Draft>, retainGuidedCorrection: Boolean, retainGuidedShape: Boolean) {
        for (index in history.indices) {
            val entry = history[index]
            val retainCorrection = retainGuidedCorrection && entry.correctionOrder != null
            history[index] = entry.copy(
                correction = entry.correction.takeIf { retainCorrection }, correctionOrder = entry.correctionOrder.takeIf { retainCorrection },
                shape = entry.shape.takeIf { retainGuidedShape }, shapeOrder = entry.shapeOrder.takeIf { retainGuidedShape },
            )
        }
    }

    private fun recordUndo(entry: Draft) {
        remember(undo, entry)
        redo.clear()
    }

    private fun remember(history: ArrayDeque<Draft>, entry: Draft) {
        if (history.size == limit) history.removeFirst()
        history.addLast(entry)
    }
}
