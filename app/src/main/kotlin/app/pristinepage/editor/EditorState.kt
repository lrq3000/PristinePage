package app.pristinepage.editor

import app.pristinepage.batch.ShapeMethod
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.model.*

interface EditorActions {
    suspend fun load(documentId: DocumentId, pageId: PageId): EditablePage
    suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult
}

internal interface GuidedEditorActions : EditorActions {
    val retainGuidedCorrection: Boolean
    val initialGuidedCorrection: GuidedCorrectionCheckpoint?
    val allowAutomaticFrame: ((EditablePage) -> Boolean)? get() = null
    val retainGuidedShape: Boolean get() = false
    val initialGuidedShape: GuidedShapeCheckpoint? get() = null
    val claimGuidedCurveSeed: ((EditablePage) -> Boolean)? get() = null
    val guidedMethodPreferences: AutomaticRecipePreferences? get() = null
}

internal class GuidedShapeCheckpoint(private val page: EditablePage, private val method: ShapeMethod, val order: Long? = null) {
    fun methodFor(loaded: EditablePage): ShapeMethod? = method.takeIf { page == loaded }
    fun forDefaultPage(loaded: EditablePage): GuidedShapeCheckpoint? =
        if (page.samePrivateRecipeAs(loaded)) GuidedShapeCheckpoint(loaded, method, order) else null
}

/** A live wizard may hand this to its replacement editor only for the exact privately accepted page. */
internal class GuidedCorrectionCheckpoint(private val page: EditablePage, private val look: EditorLookCard, val order: Long? = null) {
    fun lookFor(loaded: EditablePage): EditorLookCard? = look.takeIf { page == loaded }
    fun forDefaultPage(loaded: EditablePage): GuidedCorrectionCheckpoint? =
        if (page.samePrivateRecipeAs(loaded)) GuidedCorrectionCheckpoint(loaded, look, order) else null

    fun afterGeometryCheckpoint(before: EditablePage, recipe: Recipe, result: SaveRecipeResult.Saved): GuidedCorrectionCheckpoint? {
        if (before != page || recipe.geometry.source != page.recipe.geometry.source ||
            recipe.copy(geometry = page.recipe.geometry) != page.recipe ||
            result.pageId != page.pageId || result.recipeRevision <= page.recipeRevision ||
            result.documentRevision <= page.documentRevision || result.recipeHash != RecipeCodec.hash(recipe)) return null
        val accepted = page.copy(documentRevision = result.documentRevision, recipeRevision = result.recipeRevision,
            recipe = recipe, recipeHash = result.recipeHash)
        return GuidedCorrectionCheckpoint(accepted, look, order)
    }
}

// Other pages in the same live draft can checkpoint without changing this page's accepted recipe or source.
private fun EditablePage.samePrivateRecipeAs(loaded: EditablePage): Boolean =
    loaded.documentRevision >= documentRevision && copy(documentRevision = loaded.documentRevision) == loaded

/** Foreground editor for a folder whose private activation changes when a new accepted generation is saved. */
internal interface SelectedEditorActions : EditorActions {
    val usesSelectedFolder: Boolean
    suspend fun prepareSave(pageId: PageId, expectedRevision: Long, recipe: Recipe): EditorSaveCandidate =
        EditorSaveCandidate(save(pageId, expectedRevision, recipe))
}

/** Main-confined obligation for a result that may have persisted. Closing an unaccepted candidate reports lost delivery once. */
internal class EditorSaveCandidate(
    val result: SaveRecipeResult,
    private val requireOwner: () -> Unit = {},
    private val onAccepted: () -> Unit = {},
    private val onAbandoned: () -> Unit = {},
) : AutoCloseable {
    private var settled = false

    fun accept(updateDraft: () -> Unit) {
        check(!settled)
        requireOwner()
        updateDraft()
        onAccepted()
        settled = true
    }

    override fun close() {
        if (settled) return
        settled = true
        onAbandoned()
    }
}

/** Only supported immutable metadata belongs here. Image owners remain in the selected-preview scheduler; saved state may carry opaque IDs, never these pixels, provider references or private paths. */
data class EditorState(val page: EditablePage? = null, val draft: Recipe? = null, val loading: Boolean = true, val saving: Boolean = false, val dirty: Boolean = false, val canUndo: Boolean = false, val canRedo: Boolean = false, val confirmExit: Boolean = false, val exitReady: Boolean = false, val error: OperationError? = null, val view: EditorView = EditorView.RESULT, internal val pendingGuidedShapeChange: Boolean = false, internal val pendingGuidedCorrectionChange: Boolean = false)

internal val EditorState.canDiscardDraft: Boolean get() = dirty || pendingGuidedShapeChange || pendingGuidedCorrectionChange

internal val EditorState.saveNeedsReopen: Boolean get() = when (error?.safeMessageKey) {
    "editor_save_attempt_unconfirmed", "editor_save_delivery_unconfirmed" -> true
    else -> false
}

internal fun EditorState.shapeBlocksApply(preview: PreviewState): Boolean {
    if (preview.storedConversionUnavailable) return true
    val page = page ?: return false
    val draft = draft ?: return false
    val accepted = page.recipe.geometry
    // Keep the existing save behavior for Looks and quarter turns on an already saved shape. A different shape requires proof of the entire draft, including its new turns and Look.
    if (draft.geometry.withOutputQuarterTurns(accepted.outputQuarterTurns) == accepted) return false
    val request = preview.request ?: return true
    // An Input request can equal the draft when finishing is off. Its separately tracked view is not Result proof even in that case.
    val result = preview.preview ?: return true
    return view != EditorView.RESULT || preview.view != EditorView.RESULT || preview.processing || preview.previous || preview.failure != null ||
        result.status != RenderStatus.OK || result.request != request ||
        request.pageId != page.pageId.value || request.sourceId != page.sourceId.value ||
        request.sourcePixelHash != draft.geometry.source.sourcePixelHash ||
        request.recipeRevision != page.recipeRevision || request.recipe != draft
}
