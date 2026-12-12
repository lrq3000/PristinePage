package app.pristinepage.capture

import app.pristinepage.ApplicationServices
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SourceId

internal data class SelectedAtelierNotice(
    val activation: LibraryActivation,
    val fallbacks: Set<BatchPageNote>,
    val reviewRecoveredPages: Boolean,
)

internal fun AtelierCaptureState.selectedNoticeFor(current: LibraryActivation?): SelectedAtelierNotice? {
    val adopted = activation ?: return null
    if (!selectedFolder || saved == null || current == null || (current != adopted && current != publishedFrom)) return null
    return recoveredSelectedNotice ?: completedBatchFallbacks.takeIf { it.isNotEmpty() }?.let {
        SelectedAtelierNotice(adopted, it, reviewRecoveredPages = false)
    }
}

/** Outcomes are process-local. A frozen review carries the recipes and their order, but has no record of attempted batch stages. */
internal class SelectedAtelierCompletion {
    data class Receipt(val activation: LibraryActivation, val document: DocumentId, val pages: List<PageId>)
    data class Delivery(val receipt: Receipt, val state: AtelierCaptureState)

    private data class ReviewedPage(val page: PageId, val source: SourceId, val revision: Long, val hash: String)
    private data class ReviewKey(
        val libraryId: String, val draftId: String, val generation: Long, val target: DocumentId?, val pages: List<ReviewedPage>,
    )
    private data class BatchReview(val key: ReviewKey, val notes: Set<BatchPageNote>)
    private var pendingBatch: BatchReview? = null

    // The logical library and exact ordered review survive reactivation; the activation number and catalog revision do not.
    private fun key(input: ApplicationServices.AtelierSave): ReviewKey =
        ReviewKey(input.issuedAt.libraryId, input.draft.id, input.draft.generation, input.draft.target,
            input.reviewed.map { ReviewedPage(it.pageId, it.sourceId, it.recipeRevision, it.recipeHash) })

    fun forget(input: ApplicationServices.AtelierSave) {
        if (pendingBatch?.key == key(input)) pendingBatch = null
    }

    suspend fun publish(
        input: ApplicationServices.AtelierSave,
        batchNotes: Set<BatchPageNote>? = null,
        recovered: Boolean = false,
        write: suspend () -> Receipt,
    ): Delivery {
        val reviewKey = key(input)
        if (batchNotes != null) pendingBatch = BatchReview(reviewKey, batchNotes.toSet())
        val matchingBatch = pendingBatch?.takeIf { it.key == reviewKey }
        val saved = write()
        if (pendingBatch === matchingBatch) pendingBatch = null
        val recoveryNotice = if (recovered && (matchingBatch == null || matchingBatch.notes.isNotEmpty())) {
            SelectedAtelierNotice(saved.activation, matchingBatch?.notes.orEmpty(), reviewRecoveredPages = matchingBatch == null)
        } else null
        return Delivery(saved, AtelierCaptureState(activation = saved.activation, saved = saved.document,
            selectedFolder = true, publishedFrom = input.issuedAt, completedBatchFallbacks = batchNotes.orEmpty(),
            recoveredSelectedNotice = recoveryNotice))
    }
}
