package app.pristinepage.data.repository

import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.data.db.AtelierDraftDao
import app.pristinepage.data.model.*
import java.util.Collections

data class AtelierDraftView(
    val id: String,
    val generation: Long,
    val target: DocumentId?,
    val editing: Boolean,
    val step: Int,
    val selected: PageId?,
    val pending: ImportSessionId?,
    val pages: List<DocumentPage>,
)

/** A post-commit hint, not a live membership or recipe lease. Append returns destination IDs, not staging IDs. */
class AtelierSavedPages internal constructor(
    val document: DocumentId,
    pageIds: List<PageId>,
    savedByDraft: Map<PageId, PageId> = emptyMap(),
) {
    val pageIds: List<PageId> = Collections.unmodifiableList(pageIds.toList())
    private val savedByDraft: Map<PageId, PageId> = Collections.unmodifiableMap(savedByDraft.toMap())

    /**
     * Resolve the durable page created for a reviewed draft page. A fresh publication keeps the same IDs, while an
     * append creates new IDs; callers must use this mapping for OCR hints instead of assuming identity.
     */
    fun savedIdFor(draft: PageId): PageId? = savedByDraft[draft]
}

/** A draft-scoped port: the application receives opaque identities, never Room, private filenames or a way around the source renderer. */
class AtelierAcquisition internal constructor(
    private val draft: RoomAtelierDrafts,
    private val rows: AtelierDraftDao,
    private val pages: RoomEditablePages,
    private val documents: RoomDocumentRepository,
) {
    suspend fun pending(): AtelierDraftView? = draft.view()
    suspend fun create(title: String, target: DocumentId?, revision: Long?): AtelierDraftView {
        val created = draft.create(title, target, revision)
        return draft.view(created.draftId) ?: missing()
    }
    suspend fun begin(view: AtelierDraftView, camera: Boolean = false): ImportSessionId = draft.reserve(view.id, view.generation, camera)
    suspend fun refresh(view: AtelierDraftView): AtelierDraftView = draft.view(view.id) ?: missing()
    suspend fun finish(view: AtelierDraftView): AtelierDraftView {
        draft.finish(view.id, view.generation)
        return refresh(view)
    }
    suspend fun navigate(view: AtelierDraftView, page: PageId, step: Int): AtelierDraftView {
        draft.checkpoint(view.id, view.generation, page, step)
        return refresh(view)
    }
    suspend fun addMore(view: AtelierDraftView): AtelierDraftView {
        draft.reopenAcquisition(view.id, view.generation)
        return refresh(view)
    }
    suspend fun abandon(view: AtelierDraftView) { draft.abandon(view.id, view.generation) }
    suspend fun load(view: AtelierDraftView, page: PageId): EditablePage = pages.loadForDraft(view.id, view.generation, page)
    suspend fun checkpoint(view: AtelierDraftView, page: PageId, expectedRevision: Long, recipe: Recipe, renderer: RenderCoordinator): SaveRecipeResult =
        documents.checkpointDraftRecipe(view.id, view.generation, page, expectedRevision, recipe, renderer)
    suspend fun save(view: AtelierDraftView, reviewed: List<EditablePage>, renderer: RenderCoordinator,
        ocrReviewPageIds: Set<PageId> = emptySet()): AtelierSavedPages =
        publish(view, reviewed, renderer, ocrReviewPageIds).receipt.savedPages()

    private suspend fun publish(view: AtelierDraftView, reviewed: List<EditablePage>, renderer: RenderCoordinator,
        ocrReviewPageIds: Set<PageId>): RoomDocumentRepository.AtelierPublicationAttempt {
        val reviews = reviewed.filter { it.pageId in ocrReviewPageIds }.map {
            OrientationReviewRecord(it.pageId, it.recipeRevision, it.recipeHash, orientationSignature(it.recipe))
        }
        return documents.publishAtelierDraftAttempt(rows, view.id, view.generation, witnesses(reviewed), renderer, reviews)
    }

    /** The Default wizard can distinguish its own commit without changing any saved-page acknowledgement. */
    suspend fun saveNotifyingFreshPublication(
        view: AtelierDraftView, reviewed: List<EditablePage>, renderer: RenderCoordinator, ocrReviewPageIds: Set<PageId>,
        onFreshPublication: () -> Unit,
    ): AtelierSavedPages {
        val attempt = publish(view, reviewed, renderer, ocrReviewPageIds)
        val saved = attempt.receipt.savedPages()
        if (attempt.committedHere) onFreshPublication()
        return saved
    }

    suspend fun inspectSaved(view: AtelierDraftView, reviewed: List<EditablePage>): AtelierSavedPages? =
        documents.inspectAtelierPublication(rows, view.id, view.generation, witnesses(reviewed))?.savedPages()

    /** Pair every witnessed draft page with the durable destination page created by publication or append. */
    private fun AtelierPublicationReceipt.savedPages(): AtelierSavedPages =
        AtelierSavedPages(document, saved, witnessed.map { it.page }.zip(saved).toMap())

    private fun witnesses(reviewed: List<EditablePage>) =
        reviewed.map { AtelierPageWitness(it.pageId, it.recipeRevision, it.recipeHash) }

    private fun missing(): Nothing = throw RepositoryFailure(OperationError(OperationErrorCode.SESSION_EXPIRED, false, "draft_unavailable", null))
}
