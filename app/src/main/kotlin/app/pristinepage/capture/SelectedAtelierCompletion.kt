package app.pristinepage.capture

import app.pristinepage.ApplicationServices
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SourceId
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.GuidedCorrectionCheckpoint
import app.pristinepage.editor.GuidedEditorActions
import app.pristinepage.editor.GuidedShapeCheckpoint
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

// One new page gives a single unambiguous method. A recovered draft does not carry in-process choice ownership.
internal fun canLearnSelectedGuidedMethods(draft: AtelierDraftView, live: Boolean): Boolean =
    live && draft.target == null && draft.pages.size == 1

/**
 * Process-local deliberate Correction (and single-page Shape) ownership for the live Selected wizard.
 *
 * A choice is captured only from the displayed page after its exact checkpoint and only while the same
 * in-process new-album or bound-append draft owns the wizard. An untouched automatic seed carries no deliberate choice, so
 * it can never be captured or taught. The retained choices become methods on one publication whose observer
 * proves each frozen page's actual final render; the normal Selected return then acknowledges that exact
 * ordered projection once, at the same point the single-page path already learned.
 */
internal class SelectedGuidedMethods(
    private val preferences: AutomaticRecipePreferences?,
    private val live: () -> Boolean,
) {
    private data class Binding(val activation: LibraryActivation, val draft: AtelierDraftView) {
        fun matches(activation: LibraryActivation, view: AtelierDraftView): Boolean =
            this.activation == activation && draft.id == view.id && draft.target == view.target &&
                draft.generation == view.generation && draft.editing == view.editing

        fun sameOwner(activation: LibraryActivation, view: AtelierDraftView): Boolean =
            this.activation == activation && draft.id == view.id && draft.target == view.target
    }

    private data class Choices(
        val page: EditablePage,
        val correction: GuidedCorrectionCheckpoint?,
        val shape: GuidedShapeCheckpoint?,
        val correctionOrder: Long?,
        val shapeOrder: Long?,
    )

    private var binding: Binding? = null
    private val byPage = LinkedHashMap<PageId, Choices>()

    fun reset() {
        binding = null
        byPage.clear()
    }

    private fun owns(activation: LibraryActivation, draft: AtelierDraftView): Boolean =
        live() && binding?.matches(activation, draft) == true

    /**
     * Wraps the ordinary editor actions for this live draft. Retaining Correction across page navigation is
     * safe because only a deliberate checkpoint is ever captured; the accepted automatic seed of an untouched
     * page has no deliberate choice. Shape keeps the legacy single-page gate and is not widened here.
     */
    fun bindEditor(
        activation: LibraryActivation, draft: AtelierDraftView, page: EditablePage, actions: GuidedEditorActions,
    ): GuidedEditorActions {
        val previous = binding
        // A new-album draft keeps the legacy replacement rule; a bound append may replace its binding only within the
        // same exact activation, draft and destination, so a switched target can never inherit append eligibility.
        val mayReplace = draft.target == null || previous == null || previous.sameOwner(activation, draft)
        if (live() && draft.editing && draft.pages.isNotEmpty() && mayReplace && !owns(activation, draft)) {
            // A new editing generation of the same wizard (for example after Add pages) starts a clean pass;
            // unverified older page choices are never carried across it, and an untouched seed is still not a choice.
            binding = Binding(activation, draft)
            byPage.clear()
        }
        val retain = owns(activation, draft)
        val choices = if (retain) byPage[page.pageId] else null
        return object : GuidedEditorActions by actions {
            override val retainGuidedCorrection = retain
            override val retainGuidedShape = canLearnSelectedGuidedMethods(draft, live())
            override val guidedMethodPreferences = preferences.takeIf { retain }
            override val initialGuidedCorrection = actions.initialGuidedCorrection
                ?.takeIf { it.lookFor(page) != null }
                ?: choices?.correction?.forDefaultPage(page)
        }
    }

    /** Capture the leaving page's exact checkpoint after its save and before the replacement editor opens. */
    suspend fun navigate(
        activation: LibraryActivation, draft: AtelierDraftView, editor: EditorSession,
        transition: suspend () -> AtelierDraftView,
    ): AtelierDraftView {
        val choices = capture(draft, editor)
        val next = transition()
        if (owns(activation, draft) && owns(activation, next)) store(choices, next) else reset()
        return next
    }

    /**
     * Bind the one publication this save may deliver. The freeze lambda runs only after the ordinary save
     * checkpoint, so every retained choice is matched to the exact frozen review and rendered page. A new-album
     * Selected save keeps staging page identity, so the normal return can acknowledge the ordered projection
     * through [SelectedGuidedPublication]; a bound append draft reaches the same pending eligibility and is
     * delivered from the receipt's ordered destination tail, which is accepted only as the frozen target's
     * complete, distinct, entirely new tail.
     */
    fun beginSave(
        activation: LibraryActivation, draft: AtelierDraftView, editor: EditorSession, preferences: AutomaticRecipePreferences?,
    ): (ApplicationServices.AtelierSave) -> SelectedGuidedPublication? {
        val options = preferences?.takeIf { draft.editing && owns(activation, draft) }
            ?: return { null }
        val owner = binding
        return freeze@{ input ->
            if (binding !== owner || !owns(activation, draft) || input.issuedAt != activation || input.draft != draft) {
                return@freeze null
            }
            // A dirty or mismatched displayed page cannot erase the other pages' retained choices; the
            // active page is authoritative only when it can still be captured and validated.
            val active = capture(draft, editor)
            if (active != null && input.reviewed.any { it.documentId != active.page.documentId }) return@freeze null
            val methods = input.reviewed.mapNotNull { page ->
                val candidates = buildList {
                    if (active != null && page.pageId == active.page.pageId) add(active)
                    byPage[page.pageId]?.let { add(it) }
                }.distinct()
                var correction: GuidedAlbumPublication.Method? = null
                var shape: GuidedAlbumPublication.Method? = null
                for (choices in candidates) {
                    if (correction == null) {
                        // Publish only the order carried by the actual deliberate choice. A missing order
                        // identifies no confirmed method action and must not be manufactured here.
                        choices.correctionOrder?.let { order ->
                            choices.correction?.forDefaultPage(page)?.lookFor(page)?.let { look ->
                                correction = guidedCorrectionPublicationMethod(options, look, order)
                            }
                        }
                    }
                    if (shape == null) {
                        choices.shapeOrder?.let { order ->
                            choices.shape?.forDefaultPage(page)?.methodFor(page)?.let { method ->
                                shape = guidedShapePublicationMethod(options, method, order)
                            }
                        }
                    }
                    if (correction != null && shape != null) break
                }
                page.pageId to listOfNotNull(correction, shape)
            }.filter { it.second.isNotEmpty() }.toMap()
            methods.takeIf { it.isNotEmpty() }?.let {
                SelectedGuidedPublication(GuidedDefaultMethodPublication(input, it))
            }
        }
    }

    private fun capture(draft: AtelierDraftView, editor: EditorSession): Choices? {
        val state = editor.state.value
        val page = state.page ?: return null
        if (state.dirty || page.pageId != draft.selected ||
            draft.pages.none { it.pageId == page.pageId && it.sourceId == page.sourceId }) return null
        val correction = editor.checkpointedGuidedCorrection()
        val shape = editor.checkpointedGuidedShape()
        // Carry the order allocated by the actual editor choice. Capture and save are not choice events.
        return Choices(page, correction, shape, correction?.order, shape?.order)
    }

    private fun store(choices: Choices?, next: AtelierDraftView) {
        if (choices == null) return
        val page = choices.page
        if ((choices.correction != null || choices.shape != null) && next.pages.any {
                it.pageId == page.pageId && it.sourceId == page.sourceId && it.recipeRevision == page.recipeRevision
            }) byPage[page.pageId] = choices
        else byPage.remove(page.pageId)
    }
}

/**
 * Consumes this save's exact normal Selected return as its fresh delivery. A new album keeps the staging page
 * identity and order, so the frozen review maps to the delivered pages without another ID formula; a bound
 * append has no such map, so it delivers the receipt's ordered destination tail. A replay that never renders
 * through the observed writer proves nothing and therefore writes no preference.
 */
internal class SelectedGuidedPublication(private val methods: GuidedDefaultMethodPublication) : SelectedAlbumPublicationObserver {
    override fun observe(renderer: RenderCoordinator): RenderCoordinator = methods.observe(renderer)

    fun accept(document: DocumentId, pageIds: List<PageId>) {
        methods.recordFreshDefaultPublication()
        // The Selected append receipt carries only the planner's ordered destination tail, not a stage-to-destination map.
        methods.acceptDefault(document, pageIds, savedIdFor = { it }, orderedAppendDestinations = true)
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
