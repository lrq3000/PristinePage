package app.pristinepage.capture

import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.batch.OutlineMethod
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.batch.SourceAnalysisFailure
import app.pristinepage.batch.SourceAnalyzer
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class GuidedOutlineHint { NO_EDGES, UNAVAILABLE, NEURAL_REVIEW, UNKNOWN }

/** Settings for one live acquisition, separate from a recovered private draft. */
internal class GuidedIntakeDefaults(preferences: AutomaticRecipePreferences?) {
    val correction = GuidedCorrectionDefaults { preferences?.correction() }
    // Read the explicit ID at Finish, including unknown IDs. An old batch recipe does not select a guided method.
    private val outlineId by lazy { preferences?.outlineSetting?.value }
    private val attempted = mutableSetOf<PageId>()
    private val hints = mutableMapOf<PageId, OutlineHint>()

    private data class OutlineHint(val source: SourceId, val revision: Long, val hint: GuidedOutlineHint)

    suspend fun finish(
        draft: AtelierDraftView,
        load: suspend (PageId) -> EditablePage,
        checkpoint: RecipeCheckpoint,
        refresh: suspend () -> AtelierDraftView,
        analyzer: SourceAnalyzer,
    ): AtelierDraftView {
        if (!draft.editing) return draft
        val savedId = outlineId
        val prepared = if (correction.seed(draft, load, checkpoint)) refresh() else draft
        if (savedId == null || savedId == OutlineMethod.WHOLE_IMAGE.id) return prepared
        val method = OutlineMethod.entries.firstOrNull { it.id == savedId }
        var changed = false
        for (item in prepared.pages) {
            if (item.recipeRevision != 1L && item.recipeRevision != correction.seededRevision(item.pageId)) continue
            if (!attempted.add(item.pageId)) continue
            val page = load(item.pageId)
            if (page.pageId != item.pageId || page.sourceId != item.sourceId || page.recipeRevision != item.recipeRevision) {
                refuse(OperationErrorCode.REVISION_CONFLICT, item.pageId)
            }
            if (page.recipe.geometry !is GeometryRecipe.None) continue
            val hint = when (method) {
                OutlineMethod.CLASSICAL_EDGES -> placeClassical(page, analyzer, checkpoint).also { if (it == null) changed = true }
                OutlineMethod.DOC_QUAD -> GuidedOutlineHint.NEURAL_REVIEW
                null -> GuidedOutlineHint.UNKNOWN
                OutlineMethod.WHOLE_IMAGE -> continue
            }
            if (hint != null) hints[item.pageId] = OutlineHint(page.sourceId, page.recipeRevision, hint)
        }
        return if (changed) refresh() else prepared
    }

    private suspend fun placeClassical(
        page: EditablePage, analyzer: SourceAnalyzer, checkpoint: RecipeCheckpoint,
    ): GuidedOutlineHint? {
        val evidence = try { analyzer.analyze(page, classicalOutline) }
        catch (failure: SourceAnalysisFailure) {
            if (failure.note == BatchPageNote.STORAGE_FAILED || failure.note == BatchPageNote.SOURCE_UNAVAILABLE) {
                (failure.cause as? RepositoryFailure)?.let { throw it }
            }
            return GuidedOutlineHint.UNAVAILABLE
        }
        val incoming = page.recipe.geometry
        val frame = evidence?.perspective(incoming.source, AutomaticGeometryChoice.CLASSICAL_EDGES)
            ?: return GuidedOutlineHint.NO_EDGES
        val recipe = page.recipe.copy(geometry = frame.copy(outputQuarterTurns = incoming.outputQuarterTurns))
        currentCoroutineContext().ensureActive()
        return when (val result = checkpoint.checkpoint(page, recipe)) {
            is SaveRecipeResult.Saved -> {
                if (result.pageId != page.pageId || result.recipeRevision <= page.recipeRevision ||
                    result.documentRevision <= page.documentRevision || result.recipeHash != RecipeCodec.hash(recipe)) {
                    refuse(OperationErrorCode.INTEGRITY_FAILED, page.pageId)
                }
                null
            }
            is SaveRecipeResult.Conflict -> refuse(OperationErrorCode.REVISION_CONFLICT, page.pageId)
            is SaveRecipeResult.Rejected -> {
                val error = result.error
                if (error.code == OperationErrorCode.CANCELED) throw CancellationException("guided outline canceled")
                if (!error.retryable && (error.safeMessageKey == "draft_render_size_invalid" && error.code == OperationErrorCode.INVALID_MAP ||
                        error.safeMessageKey == "draft_render_failed" && error.code in placementRefusals)) {
                    GuidedOutlineHint.UNAVAILABLE
                } else throw RepositoryFailure(error)
            }
        }
    }

    fun allowsAutomaticFrame(page: EditablePage): Boolean =
        outlineId == null && (page.recipeRevision == 1L || page.recipeRevision == correction.seededRevision(page.pageId))

    fun outlineHint(page: EditablePage?): GuidedOutlineHint? =
        page?.let { hints[it.pageId]?.takeIf { hint -> hint.source == it.sourceId && hint.revision == it.recipeRevision }?.hint }

    private fun refuse(code: OperationErrorCode, page: PageId): Nothing =
        throw RepositoryFailure(OperationError(code, false, "draft_preview_changed", page.value))

    private companion object {
        val classicalOutline = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.CLASSICAL_EDGES)
            .withOrientation(AutomaticOrientationChoice.EXIF_ONLY)
        val placementRefusals = setOf(OperationErrorCode.INVALID_MAP, OperationErrorCode.INVALID_INPUT,
            OperationErrorCode.RESOURCE_LIMIT, OperationErrorCode.PROCESSING_FAILED)
    }
}
