package app.pristinepage.capture

import android.content.Context
import android.net.Uri
import app.pristinepage.PristinePageApplication
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.SelectedAtelierAppendTarget
import app.pristinepage.data.library.SelectedAtelierDraftStore
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.ImportSessionId
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.ScopedCommittedOriginals
import app.pristinepage.image.decode.AndroidSourceInspector
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.decode.SourceDecoder
import app.pristinepage.image.preview.OriginalPreviewBitmap
import app.pristinepage.image.preview.OriginalPreviewBitmapLoader
import app.pristinepage.image.preview.OriginalPreviewLoader
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.image.render.DefaultRenderCoordinator
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.library.LibraryPhotoResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keep one application-owned adapter. The caller holds the Selected transition lane through every call, including both verification callbacks. */
internal class SelectedAtelierDraftActions(
    context: Context,
    private val store: SelectedAtelierDraftStore,
    private val budget: ImageAllocationBudget,
    private val decodeQueue: Mutex,
    private val requireSelected: suspend (LibraryActivation) -> Unit,
    private val requireAppendTarget: suspend (LibraryActivation, SelectedAtelierAppendTarget) -> Unit,
) {
    private val app = context.applicationContext
    private val inspector = AndroidSourceInspector(budget)

    data class Opening(
        val draft: AtelierDraftView,
        val needsResume: Boolean,
        val appendTarget: SelectedAtelierAppendTarget?,
        val frozen: SelectedAtelierDraftStore.FrozenReview? = null,
    )

    data class PhotoDelivery(val draft: AtelierDraftView, val results: List<IngestResult>)

    private class PhotoReservation(
        val draftId: String,
        val generation: Long,
        val request: PhotoImportRequest,
        var unused: SelectedAtelierDraftStore.IssuedAcquisition?,
    ) {
        fun belongsTo(issuedAt: LibraryActivation, draft: AtelierDraftView, batch: ImportSessionId): Boolean =
            request.issuedAt == issuedAt && draftId == draft.id && generation == draft.generation && request.session == batch
    }

    private var photo: PhotoReservation? = null

    suspend fun open(
        issuedAt: LibraryActivation,
        title: String,
        appendTarget: SelectedAtelierAppendTarget?,
    ): Opening = withSelection(issuedAt) { generation ->
        suspend fun pending(scope: SelectedAtelierDraftStore.Scope): Opening? {
            val editing = scope.pending()
            if (editing != null) return Opening(editing, true, scope.appendTarget(editing))
            val frozen = scope.frozenReview() ?: return null
            return Opening(frozen.draft, true, frozen.appendTarget, frozen)
        }

        store.use(issuedAt, generation) { pending(it) }?.let { return@withSelection it }
        // The external album is checked in its own catalog scope, before entering the private draft creation scope.
        if (appendTarget != null) requireAppendTarget(issuedAt, appendTarget)
        store.use(issuedAt, generation, createIfMissing = true) { scope ->
            pending(scope) ?: Opening(scope.create(title, appendTarget), false, appendTarget)
        } ?: draftUnavailable()
    }

    suspend fun refresh(issuedAt: LibraryActivation, draft: AtelierDraftView): AtelierDraftView =
        useDraft(issuedAt) { it.refresh(draft) }

    suspend fun publicationTarget(issuedAt: LibraryActivation, draft: AtelierDraftView): SelectedAtelierAppendTarget? =
        withSelection(issuedAt) { generation ->
            store.use(issuedAt, generation) { scope -> Opening(draft, false, scope.publicationTarget(draft)) }
                ?: draftUnavailable()
        }.appendTarget

    suspend fun finish(issuedAt: LibraryActivation, draft: AtelierDraftView): AtelierDraftView =
        useDraft(issuedAt) { it.finish(draft) }

    suspend fun navigate(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId, step: Int): AtelierDraftView =
        useDraft(issuedAt) { it.navigate(draft, page, step) }

    suspend fun addMore(issuedAt: LibraryActivation, draft: AtelierDraftView): AtelierDraftView =
        useDraft(issuedAt) { it.addMore(draft) }

    suspend fun abandon(issuedAt: LibraryActivation, draft: AtelierDraftView) {
        useDraft(issuedAt) { it.abandon(draft) }
        if (photo?.let { it.draftId == draft.id && it.request.issuedAt == issuedAt } == true) photo = null
    }

    suspend fun load(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId): EditablePage =
        useDraft(issuedAt) { it.load(draft, page) }

    suspend fun checkpoint(
        issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId, expectedRevision: Long, recipe: Recipe,
    ): SaveRecipeResult = useDraft(issuedAt) { scope ->
        scope.checkpoint(draft, page, expectedRevision, recipe, renderer(scope.originals(draft)))
    }

    suspend fun render(issuedAt: LibraryActivation, draft: AtelierDraftView, request: RenderRequest): RenderResult =
        useDraft(issuedAt) { scope ->
            val page = scope.load(draft, PageId(request.pageId))
            if (request.sourceId != page.sourceId.value || request.recipeRevision != page.recipeRevision ||
                request.sourcePixelHash != page.recipe.geometry.source.sourcePixelHash ||
                request.recipe.geometry.source != page.recipe.geometry.source ||
                request.output.purpose != RenderPurpose.PREVIEW || request.fallback != FallbackPolicy.FAIL
            ) refuse(OperationErrorCode.SOURCE_UNAVAILABLE, "draft_source_unavailable")
            renderer(scope.originals(draft)).render(request)
        }

    suspend fun original(
        issuedAt: LibraryActivation, draft: AtelierDraftView, sourceId: String, longEdge: Int,
    ): OriginalPreviewBitmap = useDraft(issuedAt) { scope ->
        val decoder = SourceDecoder(scope.originals(draft), inspector, budget)
        decodeQueue.withLock { OriginalPreviewBitmapLoader(OriginalPreviewLoader(decoder, budget), budget).load(sourceId, longEdge) }
    }

    suspend fun reserve(issuedAt: LibraryActivation, draft: AtelierDraftView, kind: PhotoImportKind): PhotoImportRequest {
        val issued = useDraft(issuedAt) { scope -> scope.reserve(draft, camera = kind == PhotoImportKind.CAMERA) }
        val request = PhotoImportRequest(issued.batch.value, kind, issuedAt)
        photo = PhotoReservation(draft.id, draft.generation, request, issued)
        return request
    }

    suspend fun deliver(
        issuedAt: LibraryActivation, draft: AtelierDraftView, request: PhotoImportRequest, selection: LibraryPhotoResult,
    ): PhotoDelivery {
        val live = reservation(issuedAt, draft, request) ?: photoExpired()
        val issued = live.unused ?: photoExpired()
        // The first exact callback spends delivery even if ingest or acknowledgment fails. The batch may still be abandoned.
        currentCoroutineContext().ensureActive()
        live.unused = null
        return useDraft(issuedAt) { scope ->
            val capture = cameraStage(request)
            var results = emptyList<IngestResult>()
            val observed = scope.deliver(issued) { selections, sources, lifecycle ->
                val router = PhotoImportResultRouter(PhotoImportController(selections, sources), lifecycle)
                results = router.deliver(request, nativeSelection(selection, capture))
            }
            if (capture != null && observed.pending == null && results.none { it is IngestResult.Pending }) capture.discard()
            PhotoDelivery(observed, results)
        }
    }

    suspend fun cancel(issuedAt: LibraryActivation, draft: AtelierDraftView, request: PhotoImportRequest): AtelierDraftView {
        val live = reservation(issuedAt, draft, request)
        if (request.canDeliver && live == null) photoExpired()
        return useDraft(issuedAt) { scope ->
            val current = scope.refresh(draft)
            if (current.generation != draft.generation || current.editing) photoExpired()
            if (current.pending == null) return@useDraft current
            if (current.pending != request.session) photoExpired()
            photo?.takeIf { it.belongsTo(issuedAt, current, request.session) }?.unused = null
            scope.abandonBatch(current, request.session).also {
                // Rediscovery supplies exact metadata for cancellation without proving ownership of a camera handoff.
                if (live != null) cameraStage(request)?.discard()
            }
        }
    }

    private fun reservation(
        issuedAt: LibraryActivation, draft: AtelierDraftView, request: PhotoImportRequest,
    ): PhotoReservation? {
        if (request.issuedAt != issuedAt) activationChanged()
        return photo?.takeIf { it.request === request && it.belongsTo(issuedAt, draft, request.session) }
    }

    private fun cameraStage(request: PhotoImportRequest): CaptureStage? =
        if (request.kind == PhotoImportKind.CAMERA) CaptureStage(app, request.batchId) else null

    private fun nativeSelection(selection: LibraryPhotoResult, capture: CaptureStage?): PhotoSelection = when (selection) {
        LibraryPhotoResult.Canceled -> PhotoSelection.Canceled
        is LibraryPhotoResult.Rejected -> PhotoSelection.Rejected(selection.error)
        is LibraryPhotoResult.Selected -> {
            val references = selection.references
            if (references.size > 100) {
                PhotoSelection.Rejected(OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "document_page_limit", null))
            } else if (references.isEmpty() || references.any { it.length > 8192 }) {
                invalidSelection()
            } else {
                val uris = references.map(Uri::parse)
                val captureAuthority = CaptureStage.authority(app)
                val admitted = if (capture != null) uris == listOf(capture.uri)
                    else uris.all { it.scheme == "content" && !it.authority.isNullOrBlank() && it.authority != captureAuthority }
                if (admitted) PhotoSelection.Selected(uris, selection.offeredReadFlags) else invalidSelection()
            }
        }
    }

    private fun invalidSelection() =
        PhotoSelection.Rejected(OperationError(OperationErrorCode.INVALID_INPUT, false, "invalid_photo_selection", null))

    private fun renderer(originals: ScopedCommittedOriginals): DefaultRenderCoordinator {
        val runtime = (app as? PristinePageApplication)?.services?.providerAppearanceRuntime()
        val neural = if (runtime != null) NeuralPageDetection.open(app, budget, runtime)
            else NeuralPageDetection.openWithoutAppearance(app, budget)
        return DefaultRenderCoordinator(SourceDecoder(originals, inspector, budget), neural.geometryEngine(),
            AppearanceEngine(budget, neural.appearanceRuntime()), queue = decodeQueue)
    }

    private suspend fun <T : Any> useDraft(
        issuedAt: LibraryActivation, operation: suspend (SelectedAtelierDraftStore.Scope) -> T,
    ): T = withSelection(issuedAt) { generation ->
        store.use(issuedAt, generation) { operation(it) } ?: draftUnavailable()
    }

    private suspend fun <T : Any> withSelection(issuedAt: LibraryActivation, operation: suspend (String) -> T): T {
        val generation = store.selectedGenerationId(issuedAt)
        requireSelected(issuedAt)
        val result = operation(generation)
        try {
            requireSelected(issuedAt)
            if (store.selectedGenerationId(issuedAt) != generation) activationChanged()
            currentCoroutineContext().ensureActive()
            return result
        } catch (failure: Throwable) {
            // Store owns provisional pixels until private Room closes. We own them through the final caller verification.
            try { (result as? AutoCloseable)?.close() } catch (close: Exception) { if (close !== failure) failure.addSuppressed(close) }
            throw failure
        }
    }

    private fun activationChanged(): Nothing = refuse(OperationErrorCode.SOURCE_UNAVAILABLE, "library_activation_changed")
    private fun draftUnavailable(): Nothing = refuse(OperationErrorCode.SESSION_EXPIRED, "draft_unavailable")
    private fun photoExpired(): Nothing = refuse(OperationErrorCode.SESSION_EXPIRED, "photo_request_expired")
    private fun refuse(code: OperationErrorCode, key: String): Nothing =
        throw RepositoryFailure(OperationError(code, false, key, null))
}
