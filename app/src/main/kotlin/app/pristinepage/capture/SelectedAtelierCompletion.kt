package app.pristinepage.capture

import app.pristinepage.ApplicationServices
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SourceId
import app.pristinepage.library.ImportLibrarySession
import app.pristinepage.library.LibraryEvent
import app.pristinepage.library.LibraryIdentity
import app.pristinepage.library.LibraryState

internal data class SelectedAtelierNotice(
    val activation: LibraryActivation,
    val fallbacks: Set<BatchPageNote>,
    val reviewRecoveredPages: Boolean,
)

internal fun SelectedAtelierNotice?.forActivation(current: LibraryActivation?): SelectedAtelierNotice? =
    this?.takeIf { it.activation == current }

internal fun AtelierCaptureState.routeSavedAlbum(library: ImportLibrarySession, visible: LibraryState): Boolean {
    val album = saved ?: return false
    val issuing = publishedFrom
    val adopted = activation
    return when {
        issuing != null && adopted != null && visible.activation == issuing -> {
            library.reloadAfterLibraryChange(issuing, LibraryIdentity(album, selectedAt = adopted))
            true
        }
        visible.activation == adopted -> {
            library.accept(if (visible.selectedId == album) LibraryEvent.RefreshAlbum else LibraryEvent.Open(album))
            true
        }
        else -> false
    }
}

internal fun AtelierCaptureState.afterAcknowledgingSave(routedFrom: LibraryActivation?): AtelierCaptureState {
    if (open || saved == null) return this
    // A replacement observer can arrive while a library reload has no activation. Keep the pending handoff until
    // it can be routed or rejected against a real activation.
    if (routedFrom == null && recoveredSelectedNotice != null) return this
    // The album route has been consumed. Keep only the presentation, bound to the exact adopted activation.
    return AtelierCaptureState(recoveredSelectedNotice = recoveredSelectedNotice?.let { selectedNoticeFor(routedFrom) })
}

internal fun AtelierCaptureState.afterDismissingRecoveredSave(notice: SelectedAtelierNotice): AtelierCaptureState =
    if (recoveredSelectedNotice === notice) copy(recoveredSelectedNotice = null) else this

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
