package app.pristinepage.capture

import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorLooks

/** Once per live acquisition or verified resumed Add-pages pass, keep the same confirmed Correction for every fresh page. */
internal class GuidedCorrectionDefaults(readCorrection: () -> EditorLookCard?) {
    // Both stored neural Look IDs identify one method. A fresh page uses its established Medium strength.
    private val preferred by lazy { readCorrection()?.let { if (it.neural) EditorLookCard.NEURAL_MEDIUM else it } }
    private val attempted = mutableSetOf<PageId>()
    private val seededRevisions = mutableMapOf<PageId, Long>()
    private val unavailable = mutableSetOf<PageId>()

    fun seededRevision(page: PageId?): Long? = page?.let(seededRevisions::get)
    fun unavailableLook(page: PageId?): EditorLookCard? = if (page != null && page in unavailable) preferred else null

    /** Keeps pages that predate a resumed Add-pages pass out of the fresh-page seed. */
    fun retain(pages: Collection<PageId>) {
        attempted.addAll(pages)
    }

    /** The ordinary private checkpoint proves the method against the page before changing its recipe. */
    suspend fun seed(
        draft: AtelierDraftView,
        load: suspend (PageId) -> EditablePage,
        checkpoint: RecipeCheckpoint,
    ): Boolean {
        if (!draft.editing) return false
        val look = preferred ?: return false
        var changed = false
        for (item in draft.pages) {
            if (item.recipeRevision != 1L || !attempted.add(item.pageId)) continue
            val page = load(item.pageId)
            if (page.pageId != item.pageId || page.sourceId != item.sourceId || page.recipeRevision != item.recipeRevision) {
                refuse(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", item.pageId)
            }
            val recipe = EditorLooks.select(page.recipe, look.id)
            if (recipe == page.recipe) continue
            when (val result = checkpoint.checkpoint(page, recipe)) {
                is SaveRecipeResult.Saved -> {
                    if (result.pageId != item.pageId || result.recipeRevision <= page.recipeRevision ||
                        result.documentRevision <= page.documentRevision || result.recipeHash != RecipeCodec.hash(recipe)) {
                        refuse(OperationErrorCode.INTEGRITY_FAILED, "draft_preview_changed", item.pageId)
                    }
                    seededRevisions[item.pageId] = result.recipeRevision
                    changed = true
                }
                is SaveRecipeResult.Conflict ->
                    refuse(OperationErrorCode.REVISION_CONFLICT, "draft_preview_changed", item.pageId)
                is SaveRecipeResult.Rejected -> {
                    val error = result.error
                    // Both refusals precede the recipe write. Preserve unrelated admission, retry and storage failures for the normal recovery path.
                    val missingModel = look.neural && error.code == OperationErrorCode.PROVIDER_UNAVAILABLE &&
                        error.safeMessageKey == "gcdr_model_unavailable"
                    val renderRefused = error.safeMessageKey == "draft_render_failed" && error.code in renderRefusal
                    if (error.retryable || !(missingModel || renderRefused)) throw RepositoryFailure(error)
                    unavailable += item.pageId
                }
            }
        }
        return changed
    }

    private fun refuse(code: OperationErrorCode, reason: String, page: PageId): Nothing =
        throw RepositoryFailure(OperationError(code, false, reason, page.value))

    private companion object {
        val renderRefusal = setOf(
            OperationErrorCode.PROVIDER_UNAVAILABLE, OperationErrorCode.INVALID_INPUT, OperationErrorCode.INVALID_MAP,
            OperationErrorCode.RESOURCE_LIMIT, OperationErrorCode.PROCESSING_FAILED,
        )
    }
}
