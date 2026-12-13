package app.pristinepage.capture

import app.pristinepage.batch.BatchPageNote
import app.pristinepage.batch.SourceAnalysisFailure
import app.pristinepage.batch.SourceAnalyzer
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read-only evidence for the fresh, EXIF-normalized pages of one live guided acquisition. */
internal class GuidedOrientationReview(
    private val activation: LibraryActivation, draft: AtelierDraftView, private val enabled: Boolean,
) {
    private val draftId = draft.id
    private val firstGeneration = draft.generation

    private enum class Status { UNCHECKED, VERIFIED_UPRIGHT, NEEDS_REVIEW }
    private data class Check(val source: SourceId, val status: Status)

    private val checks = mutableMapOf<PageId, Check>()

    fun matches(issuedAt: LibraryActivation, draft: AtelierDraftView): Boolean =
        activation == issuedAt && draftId == draft.id && draft.generation >= firstGeneration

    suspend fun check(draft: AtelierDraftView, load: suspend (PageId) -> EditablePage, analyzer: SourceAnalyzer) {
        if (!enabled) return
        // Every Finish can add new sources. Record the full set before the first load can fail, so Resume cannot
        // expose an unchecked source as eligible for OCR. Keep the assessment for an already-known page/source pair.
        val candidates = draft.pages.filter { it.recipeRevision == 1L }
        for (item in candidates) {
            if (checks[item.pageId]?.source != item.sourceId) {
                checks[item.pageId] = Check(item.sourceId, Status.UNCHECKED)
            }
        }
        for (item in candidates) {
            val prior = checks[item.pageId]?.takeIf { it.source == item.sourceId }
            if (prior?.status != Status.UNCHECKED) continue
            val page = load(item.pageId)
            if (page.pageId != item.pageId || page.sourceId != item.sourceId || page.recipeRevision != item.recipeRevision) {
                throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT, false, "draft_preview_changed", item.pageId.value))
            }
            if (page.recipe != Recipe(geometry = GeometryRecipe.None(page.recipe.geometry.source))) {
                checks.remove(page.pageId)
                continue
            }
            // A failed check is not positive orientation evidence. A valid user turn can still settle the review.
            checks[page.pageId] = Check(page.sourceId, Status.NEEDS_REVIEW)
            val evidence = try { analyzer.analyze(page, methods) }
            catch (failure: SourceAnalysisFailure) {
                if (failure.note == BatchPageNote.STORAGE_FAILED || failure.note == BatchPageNote.SOURCE_UNAVAILABLE) {
                    (failure.cause as? RepositoryFailure)?.let { throw it }
                }
                null
            }
            currentCoroutineContext().ensureActive()
            // Text-line evidence proves upright or asks for review; the internal paper cue never alters the recipe.
            if (evidence?.orientationResolved == true && evidence.turns == 0) {
                checks[page.pageId] = Check(page.sourceId, Status.VERIFIED_UPRIGHT)
            }
        }
    }

    fun unverified(page: EditablePage): Boolean = checks[page.pageId]?.let {
        it.source == page.sourceId && it.status != Status.VERIFIED_UPRIGHT
    } == true

    private companion object {
        val methods = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.WHOLE_IMAGE)
            .withOrientation(AutomaticOrientationChoice.EXIF_THEN_TEXT_LINES)
    }
}
