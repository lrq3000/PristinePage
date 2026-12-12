package app.pristinepage.capture

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pristinepage.ApplicationServices
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.BatchMethodSnapshot
import app.pristinepage.batch.BatchAutoProcessor
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.batch.BatchPageProgress
import app.pristinepage.batch.BatchPreviewAnalyzer
import app.pristinepage.batch.BatchRunResult
import app.pristinepage.batch.BatchRunState
import app.pristinepage.batch.BatchStageStatus
import app.pristinepage.batch.NeuralProbe
import app.pristinepage.batch.ShapeMethod
import app.pristinepage.batch.NeuralQuadProbe
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.AtelierSavedPages
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.GuidedCorrectionCheckpoint
import app.pristinepage.editor.GuidedEditorActions
import app.pristinepage.editor.GuidedShapeCheckpoint
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.image.preview.RenderedPreviewBitmapLoader
import app.pristinepage.library.ApplicationLibraryActions
import app.pristinepage.library.LibraryPhotoResult
import app.pristinepage.ocr.sendCommittedOcrHint
import app.pristinepage.ocr.sendCommittedOcrHintWithRefusals
import app.pristinepage.data.library.LibraryActivation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A null position is a picker/camera handoff failure; a null error is an unfinished child copy. */
internal data class AtelierImportIssue(val position: Int?, val error: OperationError?)

internal data class AtelierCaptureState(
    val open: Boolean = false,
    val activation: LibraryActivation? = null,
    val draft: AtelierDraftView? = null,
    val busy: Boolean = false,
    val request: PhotoImportRequest? = null,
    val error: OperationError? = null,
    val saved: DocumentId? = null,
    val editor: EditorSession? = null,
    val resumeChoice: Boolean = false,
    val photoNeedsRefresh: Boolean = false,
    val saveNeedsCheck: Boolean = false,
    val importIssues: List<AtelierImportIssue> = emptyList(),
    val selectedFolder: Boolean = false,
    val publishedFrom: LibraryActivation? = null,
    val frozenReview: Boolean = false,
    val batchMode: Boolean = false,
    val batch: BatchRunState? = null,
    val batchCanceled: Boolean = false,
    val completedBatchFallbacks: Set<BatchPageNote> = emptySet(),
    val recoveredSelectedNotice: SelectedAtelierNotice? = null,
    val unavailableCorrection: EditorLookCard? = null,
    val correctionSeedRevision: Long? = null,
    val outlineHint: GuidedOutlineHint? = null,
    val unverifiedOrientation: Boolean = false,
) {
    fun withImportResults(batch: ImportSessionId, results: List<IngestResult>): AtelierCaptureState =
        copy(importIssues = results.mapIndexedNotNull { index, result ->
            when (result) {
                is IngestResult.Committed -> null // Only the refreshed durable queue supplies accepted pages.
                is IngestResult.Pending -> AtelierImportIssue(index + 1, null)
                is IngestResult.Rejected -> if (result.sessionId == batch && result.error.code == OperationErrorCode.CANCELED) null
                    else AtelierImportIssue((index + 1).takeIf { result.sessionId != batch }, result.error.copy(affectedId = null))
            }
        })
}

/** One retained owner of platform callbacks and the durable draft. A reopened batch is never treated as a fresh picker launch or a retained permission. */
internal class AtelierCaptureViewModel(
    context: Context,
    private val services: ApplicationServices,
    private val onPagesSaved: (LibraryActivation, DocumentId, List<PageId>) -> Unit,
    private val automaticRecipes: AutomaticRecipePreferences? = null,
    /** Carries both the pages eligible for recognition and the pages deliberately refused for orientation review. */
    private val onPagesSavedWithRefusals: ((LibraryActivation, DocumentId, List<PageId>, List<PageId>) -> Unit)? = null,
) : ViewModel() {
    private val appContext = context.applicationContext
    private val imports = ApplicationLibraryActions(appContext, null, services)
    private val current = MutableStateFlow(AtelierCaptureState())
    val state = current.asStateFlow()
    private var dispatched: PhotoImportRequest? = null
    private var unconfirmedSave: PendingDefaultSave? = null
    private var frozenSelectedSave: ApplicationServices.AtelierSave? = null
    private val selectedCompletion = SelectedAtelierCompletion()
    private var batchJob: Job? = null
    private val guidedIntake = GuidedIntakeOwner(automaticRecipes)
    private val guidedDefaults get() = guidedIntake.defaults
    private val guidedMethods = GuidedMethodHandoff(automaticRecipes) { guidedDefaults != null }
    private data class PendingDefaultSave(val input: ApplicationServices.AtelierSave, val batch: BatchRunResult? = null)
    private data class CheckpointedCorrection(val draftId: String, val generation: Long, val intent: GuidedCorrectionCheckpoint)
    private data class CheckpointedShape(val draftId: String, val generation: Long, val intent: GuidedShapeCheckpoint)
    fun acknowledgeSave(routedFrom: LibraryActivation?) {
        current.value = current.value.afterAcknowledgingSave(routedFrom)
    }

    fun dismissRecoveredSave(notice: SelectedAtelierNotice) {
        current.value = current.value.afterDismissingRecoveredSave(notice)
    }

    fun open(issuedAt: LibraryActivation, title: String, target: DocumentSummary?, selectedFolder: Boolean = false) {
        if (current.value.open) return
        guidedIntake.resetActive()
        guidedMethods.reset()
        current.value = AtelierCaptureState(open = true, activation = issuedAt, selectedFolder = selectedFolder)
        run {
            val opened = if (selectedFolder) services.openSelectedAtelier(issuedAt, title, target)
                else services.openDefaultAtelier(issuedAt, title, target)
            // Without the issuing in-process acquisition, a retained draft does not prove which choices were automatic.
            if (!opened.needsResume) guidedIntake.startFresh()
            val frozen = opened.frozen
            if (frozen != null) {
                frozenSelectedSave = if (frozen.canOfferSave) ApplicationServices.AtelierSave(issuedAt, frozen.draft, frozen.reviewed) else null
                current.value = current.value.copy(draft = opened.draft, frozenReview = true, saveNeedsCheck = !frozen.canOfferSave)
            } else if (opened.needsResume) current.value = current.value.copy(draft = opened.draft, resumeChoice = true)
            else show(issuedAt, opened.draft)
        }
    }

    fun resumeChoice() {
        val existing = current.value.draft ?: return
        run { issuedAt ->
            guidedMethods.reset()
            show(issuedAt, guidedIntake.resume(issuedAt) { refreshDraft(it, existing) })
            current.value = current.value.copy(resumeChoice = false)
        }
    }

    fun reserve(kind: PhotoImportKind) {
        val draft = current.value.draft ?: return
        if (current.value.request != null || draft.pending != null || draft.editing || current.value.photoNeedsRefresh) return
        run { issuedAt ->
            current.value = current.value.copy(importIssues = emptyList())
            withSkipRecovery(recover = { reconcilePhoto(issuedAt, draft) }) {
                val request = useDraft({ reserve(issuedAt, draft, kind) }) { services.reserveDefaultAtelier(issuedAt, draft, kind) }
                val observed = refreshDraft(issuedAt, draft)
                if (observed.generation != draft.generation || observed.pending != request.session) photoChanged()
                dispatched = null
                current.value = current.value.copy(draft = observed, request = request)
            }
        }
    }

    fun claim(request: PhotoImportRequest): Boolean {
        if (current.value.request != request || dispatched == request) return false
        dispatched = request
        return true
    }

    fun delivered(request: PhotoImportRequest, result: LibraryPhotoResult): Boolean {
        val state = current.value
        val draft = state.draft ?: return false
        if (state.request != request || dispatched != request || state.busy) return false
        current.value = state.copy(request = null)
        run { issuedAt ->
            withSkipRecovery(recover = { reconcilePhoto(issuedAt, draft) }) {
                val (observed, results) = useDraft({ deliver(issuedAt, draft, request, result).let { it.draft to it.results } }) {
                    imports.deliverAtelier(issuedAt, draft, request, result).let { it.draft to it.results }
                }
                current.value = current.value.withImportResults(request.session, results).copy(draft = observed)
            }
        }
        return true
    }

    fun cancelPending() {
        val draft = current.value.draft ?: return
        if (current.value.request != null || current.value.photoNeedsRefresh) return
        val batch = draft.pending ?: return
        run { issuedAt ->
            val request = dispatched?.takeIf { it.issuedAt == issuedAt && it.session == batch }
                ?: PhotoImportRequest.abandonmentOnly(batch, issuedAt)
            withSkipRecovery(recover = { reconcilePhoto(issuedAt, draft) }) {
                current.value = current.value.copy(draft = useDraft({ cancel(issuedAt, draft, request) }) {
                    imports.cancelAtelier(issuedAt, draft, request)
                })
                dispatched = null
            }
        }
    }

    fun refreshPhoto() {
        val draft = current.value.draft ?: return
        if (current.value.photoNeedsRefresh) run { issuedAt -> reconcilePhoto(issuedAt, draft) }
    }

    fun setBatchMode(enabled: Boolean) {
        val value = current.value
        if (value.busy || value.batch != null) return
        current.value = value.copy(batchMode = enabled, batchCanceled = false)
    }

    /**
     * Process every accepted draft page before one publish. A page failure is reported and does not prevent the rest;
     * a cancel or final-save failure leaves the private draft and every original recoverable.
     */
    fun startBatch() {
        val value = current.value
        val draft = value.draft ?: return
        val issuedAt = value.activation ?: return
        if (!value.batchMode || value.busy || value.request != null || value.photoNeedsRefresh || value.saveNeedsCheck ||
            draft.pending != null || draft.pages.isEmpty() || value.editor != null || draft.editing) return
        val defaults = automaticRecipes?.batchDefaults() ?: BatchMethodSnapshot(AutomaticRecipe.DEFAULT)
        val initial = draft.pages.mapIndexed { index, page -> BatchPageProgress(page.pageId, index + 1) }
        current.value = value.copy(busy = true, error = null, batchCanceled = false, batch = BatchRunState(initial))
        batchJob = viewModelScope.launch {
            try {
                runBatch(issuedAt, draft, defaults)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: RepositoryFailure) {
                failBatch(issuedAt, failure.error.copy(affectedId = null))
            } catch (_: Exception) {
                failBatch(issuedAt, OperationError(OperationErrorCode.STORAGE_FAILED, true, "batch_processing_failed", null))
            }
        }
    }

    fun cancelBatch() {
        val value = current.value
        if (!value.busy || value.batch == null || value.batch.saving) return
        val issuedAt = value.activation ?: return
        val draft = value.draft ?: return
        batchJob?.cancel()
        batchJob = null
        current.value = value.copy(busy = true, batch = null, batchCanceled = true)
        viewModelScope.launch {
            try {
                if (!draft.editing) {
                    current.value = current.value.copy(busy = false)
                    return@launch
                }
                // Return to acquisition instead of leaving an EDITING draft whose camera/picker controls are inert.
                if (reopenAcquisition(issuedAt, draft)) {
                    current.value = current.value.copy(busy = false)
                } else {
                    // If the acquisition transition cannot be verified, the regular wizard is still a usable recovery.
                    try {
                        show(issuedAt, refreshDraft(issuedAt, draft))
                        current.value = current.value.copy(busy = false)
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        current.value = current.value.copy(busy = false, resumeChoice = true,
                            error = OperationError(OperationErrorCode.STORAGE_FAILED, true, "batch_cancel_recovery_failed", null))
                    }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                current.value = current.value.copy(busy = false, resumeChoice = true,
                    error = OperationError(OperationErrorCode.STORAGE_FAILED, true, "batch_cancel_recovery_failed", null))
            }
        }
    }

    /** A failure after `finish` must not leave a step-2 editing draft with no editor and no way back to acquisition. */
    private fun failBatch(issuedAt: LibraryActivation, error: OperationError) {
        val value = current.value
        if (!value.busy) return
        val editingDraft = value.draft?.takeIf { it.editing }
        current.value = value.copy(busy = false, batch = null, error = error)
        if (editingDraft != null) {
            viewModelScope.launch {
                if (!reopenAcquisition(issuedAt, editingDraft)) {
                    current.value = current.value.copy(resumeChoice = true)
                }
            }
        }
    }

    private suspend fun runBatch(issuedAt: LibraryActivation, draft: AtelierDraftView, defaults: BatchMethodSnapshot) {
        val finished = useDraft({ finish(issuedAt, draft) }) { services.finishDefaultAtelier(issuedAt, draft) }
        if (!finished.editing) throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT, false, "draft_preview_changed", null))
        current.value = current.value.copy(draft = finished)
        val choices = defaults.recipe
        val pages = finished.pages.map { loadDraftPage(issuedAt, finished, it.pageId) }
        val neuralProbe = if (choices.geometry == app.pristinepage.core.recipe.AutomaticGeometryChoice.NEURAL_DOC_QUAD) {
            val runtime = (appContext.applicationContext as? app.pristinepage.PristinePageApplication)?.services?.providerAppearanceRuntime()
            val detector = if (runtime != null) NeuralPageDetection.open(appContext, services.budget, runtime)
                else NeuralPageDetection.openWithoutAppearance(appContext, services.budget)
            NeuralQuadProbe { image ->
                withContext(Dispatchers.Default) {
                    val job = currentCoroutineContext()
                    val proposal = detector.detect(image) { job.ensureActive() }
                    NeuralProbe(
                        // A missing runtime, resource refusal, failed session or I/O error means the chosen method did
                        // not run. Only a completed inference, including low confidence or invalid geometry, is available.
                        available = proposal.detected || proposal.reason in setOf(null, "LOW_CONFIDENCE", "INVALID_GEOMETRY"),
                        quad = proposal.quad?.takeIf { proposal.detected }?.let { normalize(it, image.width, image.height) },
                    )
                }
            }
        } else null
        val analyzer = BatchPreviewAnalyzer(
            render = { _, request -> renderBatchPreview(issuedAt, finished, request) },
            neural = neuralProbe,
            curveBudget = services.budget.takeIf { defaults.shape == ShapeMethod.CLASSICAL_CURVE },
        )
        val checkpoint = RecipeCheckpoint { page, recipe ->
            checkpointDraft(issuedAt, finished, page.pageId, page.recipeRevision, recipe)
        }
        val result = BatchAutoProcessor(pages, choices, analyzer, checkpoint, report = { progress ->
            if (current.value.busy) current.value = current.value.copy(batch = current.value.batch?.update(progress))
        }, correctionMethod = defaults.correction, shapeMethod = defaults.shape,
            reviewRetainedOrientation = !current.value.selectedFolder).process()
        if (!current.value.busy) return
        // The publication contract requires the wizard's final review step. Batch mode still edits every page's own
        // recipe, but it must advance the draft through steps 1 and 2 before the single guarded publish.
        val lastPage = finished.pages.last().pageId
        val reviewDraft = try {
            val stepOne = navigateDraft(issuedAt, finished, lastPage, 1)
            navigateDraft(issuedAt, stepOne, lastPage, 2)
        } catch (failure: Exception) {
            reopenAcquisition(issuedAt, finished)
            throw failure
        }
        current.value = current.value.copy(draft = reviewDraft)
        val input = if (current.value.selectedFolder) services.freezeSelectedAtelierBatchSave(issuedAt, reviewDraft)
            else services.freezeDefaultAtelierBatchSave(issuedAt, reviewDraft, result.ocrRefusedPageIds.toSet())
        current.value = current.value.copy(batch = current.value.batch?.copy(saving = true))
        if (current.value.selectedFolder) {
            markOcr(result.pages.map { it.pageId }, BatchStageStatus.SKIPPED, BatchPageNote.OCR_UNAVAILABLE)
            try {
                publishBatchSelected(input, result.completionNotes)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: Exception) {
                val code = (failure as? RepositoryFailure)?.error?.code
                val uncertain = code != null && code in setOf(OperationErrorCode.STORAGE_FAILED,
                    OperationErrorCode.INTEGRITY_FAILED, OperationErrorCode.PROCESSING_FAILED)
                if (!uncertain && !reopenAcquisition(issuedAt, reviewDraft)) {
                    current.value = current.value.copy(resumeChoice = true)
                }
                throw failure
            }
        } else {
            unconfirmedSave = PendingDefaultSave(input, result)
            try {
                val saved = services.saveDefaultAtelier(input)
                // A saved page whose orientation is unresolved is not an OCR input. Say refused for that page and
                // never send it through the ordinary committed-page hint as if its orientation were trusted.
                markOcr(result.ocrEligiblePageIds, BatchStageStatus.QUEUED, BatchPageNote.OCR_QUEUED)
                markOcr(result.ocrRefusedPageIds, BatchStageStatus.REFUSED, BatchPageNote.OCR_NEEDS_REVIEW)
                acceptSave(input, saved, result)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: Exception) {
                val error = (failure as? RepositoryFailure)?.error?.copy(affectedId = null)
                    ?: OperationError(OperationErrorCode.STORAGE_FAILED, true, "batch_save_failed", null)
                // Only a storage/integrity/processing refusal can hide a committed receipt. A definite revision, input or
                // render conflict is shown directly and does not invite a pointless save-status check.
                val uncertain = error.code in setOf(OperationErrorCode.STORAGE_FAILED, OperationErrorCode.INTEGRITY_FAILED,
                    OperationErrorCode.PROCESSING_FAILED)
                if (!uncertain) {
                    unconfirmedSave = null
                    // A definite refusal cannot have published. Put the draft back where its controls work instead of
                    // leaving a step-2 EDITING draft with no editor and an enabled batch action that must fail.
                    if (!reopenAcquisition(issuedAt, reviewDraft)) {
                        current.value = current.value.copy(resumeChoice = true)
                    }
                }
                current.value = current.value.copy(busy = false, batch = null, saveNeedsCheck = uncertain, error = error)
                throw failure
            }
        }
    }

    private suspend fun reopenAcquisition(issuedAt: LibraryActivation, draft: AtelierDraftView): Boolean = try {
        val live = refreshDraft(issuedAt, draft)
        val reopened = useDraft({ addMore(issuedAt, live) }) { services.addToDefaultAtelier(issuedAt, live) }
        current.value = current.value.copy(draft = reopened)
        true
    } catch (canceled: CancellationException) {
        throw canceled
    } catch (_: Exception) {
        false
    }

    private suspend fun renderBatchPreview(issuedAt: LibraryActivation, draft: AtelierDraftView, request: RenderRequest): RenderResult =
        useDraft({ render(issuedAt, draft, request) }) { services.renderDefaultAtelier(issuedAt, draft, request) }

    private fun normalize(quad: QuadPx, width: Int, height: Int): QuadPx {
        if (width < 2 || height < 2) return quad
        fun point(value: PointPx) = PointPx(value.x / (width - 1), value.y / (height - 1))
        return QuadPx(point(quad.tl), point(quad.tr), point(quad.br), point(quad.bl))
    }

    private fun markOcr(pageIds: List<PageId>, status: BatchStageStatus, note: BatchPageNote) {
        val batch = current.value.batch ?: return
        var next = batch
        for (pageId in pageIds) {
            val page = next.pages.firstOrNull { it.pageId == pageId } ?: continue
            next = next.update(page.withOcr(status, note))
        }
        current.value = current.value.copy(batch = next)
    }

    private suspend fun reconcilePhoto(issuedAt: LibraryActivation, draft: AtelierDraftView) {
        current.value = current.value.copy(photoNeedsRefresh = true)
        val latest = refreshDraft(issuedAt, draft)
        if (latest.generation != draft.generation) photoChanged()
        if (latest.pending != dispatched?.session) dispatched = null
        current.value = current.value.copy(draft = latest, photoNeedsRefresh = false)
    }

    private fun photoChanged(): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.SESSION_EXPIRED, false, "photo_request_expired", null))

    fun finish() {
        val draft = current.value.draft ?: return
        if (current.value.photoNeedsRefresh) return
        run { issuedAt ->
            val finished = useDraft({ finish(issuedAt, draft) }) { services.finishDefaultAtelier(issuedAt, draft) }
            current.value = current.value.copy(draft = finished)
            withSkipRecovery(recover = {
                current.value = current.value.copy(resumeChoice = true)
            }) {
                val prepared = guidedIntake.finish(issuedAt, finished, load = { loadDraftPage(issuedAt, finished, it) },
                    checkpoint = RecipeCheckpoint { page, recipe ->
                        checkpointDraft(issuedAt, finished, page.pageId, page.recipeRevision, recipe)
                    }, refresh = { refreshDraft(issuedAt, finished) },
                    analyzer = BatchPreviewAnalyzer(
                        render = { _, request -> renderBatchPreview(issuedAt, finished, request) },
                        guidedFrameBudget = services.budget,
                    ))
                if (!current.value.selectedFolder) guidedMethods.finished(issuedAt, draft, prepared)
                show(issuedAt, prepared)
            }
        }
    }

    fun skipPerspective() {
        val draft = current.value.draft ?: return
        val selected = draft.selected ?: return
        if (!draft.editing || draft.step != 0 || current.value.editor?.state?.value?.saving == true) return
        run { issuedAt ->
            var correction = current.value.editor?.checkpointedGuidedCorrection()
            withSkipRecovery(recover = {
                var restored = false
                try {
                    val latest = refreshDraft(issuedAt, draft)
                    val editorPage = current.value.editor?.state?.value?.page
                    val livePage = latest.pages.singleOrNull { it.pageId == latest.selected }
                    if (latest.generation != draft.generation || latest.step != draft.step ||
                        livePage == null || editorPage?.pageId != livePage.pageId || editorPage.recipeRevision != livePage.recipeRevision) {
                        show(issuedAt, latest, draft.bindCorrection(correction))
                    } else current.value = current.value.copy(draft = latest)
                    restored = true
                } finally {
                    // An unverifiable revision is not an editable snapshot. Resume refreshes the same opaque draft before enabling controls again.
                    if (!restored) {
                        current.value.editor?.close()
                        current.value = current.value.copy(editor = null, resumeChoice = true)
                    }
                }
            }) {
                for (item in draft.pages) {
                    val page = loadDraftPage(issuedAt, draft, item.pageId)
                    val shape = page.recipe.geometry
                    val whole = GeometryRecipe.None(shape.source, outputQuarterTurns = shape.outputQuarterTurns)
                    if (whole == shape) continue
                    val recipe = page.recipe.copy(geometry = whole)
                    when (val result = checkpointDraft(issuedAt, draft, page.pageId, page.recipeRevision, recipe)) {
                        is SaveRecipeResult.Saved -> correction = correction?.afterGeometryCheckpoint(page, recipe, result)
                        is SaveRecipeResult.Conflict -> throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT,
                            false, "draft_checkpoint_conflict", page.pageId.value))
                        is SaveRecipeResult.Rejected -> throw RepositoryFailure(result.error)
                    }
                }
                show(issuedAt, navigateDraft(issuedAt, draft, selected, 1), draft.bindCorrection(correction))
            }
        }
    }

    fun navigate(page: PageId, step: Int) {
        val draft = current.value.draft ?: return
        if (!draft.editing || page == draft.selected && step == draft.step) return
        val editor = current.value.editor ?: return
        afterCheckpoint { issuedAt ->
            if (current.value.selectedFolder) {
                val correction = draft.bindCorrection(editor.checkpointedGuidedCorrection())
                val shape = editor.checkpointedGuidedShape()?.let { CheckpointedShape(draft.id, draft.generation, it) }
                show(issuedAt, navigateDraft(issuedAt, draft, page, step), correction, shape)
            } else {
                val next = guidedMethods.navigate(issuedAt, draft, editor) { navigateDraft(issuedAt, draft, page, step) }
                show(issuedAt, next)
            }
        }
    }

    fun addMore() {
        val draft = current.value.draft ?: return
        val editor = current.value.editor ?: return
        afterCheckpoint { issuedAt ->
            val next = if (current.value.selectedFolder) {
                useDraft({ addMore(issuedAt, draft) }) { services.addToDefaultAtelier(issuedAt, draft) }
            } else guidedMethods.addMore(issuedAt, draft, editor) { services.addToDefaultAtelier(issuedAt, draft) }
            show(issuedAt, next)
        }
    }

    fun save() {
        if (current.value.busy || current.value.saveNeedsCheck) return
        val draft = current.value.draft ?: return
        val editor = current.value.editor ?: return
        val activation = current.value.activation ?: return
        val selected = current.value.selectedFolder
        val defaultPublication = if (selected) null else guidedMethods.beginSave(activation, draft, editor)
        val canLearn = selected && canLearnGuidedMethods(draft)
        val look = if (canLearn) editor.deliberateCorrectionForPublication() else null
        val confirmation = look?.let { automaticRecipes?.beginCorrectionConfirmation() }
        val shape = if (canLearn) editor.deliberateShapeForPublication() else null
        val shapeConfirmation = shape?.let { automaticRecipes?.beginShapeConfirmation() }
        afterCheckpoint { issuedAt ->
            val page = checkNotNull(editor.state.value.page)
            val correction = if (look != null && confirmation != null && automaticRecipes != null) {
                GuidedCorrectionPublication(automaticRecipes, look, page, draft.generation, confirmation)
            } else null
            val shapeMethod = if (shape != null && shapeConfirmation != null && automaticRecipes != null) {
                guidedShapePublicationMethod(automaticRecipes, shape, shapeConfirmation)
            } else null
            val selectedPublication = if (shapeMethod == null) correction else
                correction?.with(shapeMethod) ?: GuidedAlbumPublication(page, draft.generation, listOf(shapeMethod))
            if (current.value.selectedFolder) {
                val input = services.freezeSelectedAtelierSave(issuedAt, draft, page)
                publishSelected(input, selectedPublication, editor)
                return@afterCheckpoint
            }
            val input = services.freezeDefaultAtelierSave(issuedAt, draft, page) {
                guidedIntake.needsOrientationReview(issuedAt, draft, it)
            }
            val publication = defaultPublication?.invoke(input)
            unconfirmedSave = PendingDefaultSave(input)
            current.value = current.value.copy(saveNeedsCheck = true)
            val saved = try { services.saveDefaultAtelier(input, publication) }
            catch (failure: RepositoryFailure) {
                // The repository CAS returns these errors before publication. Other failures need receipt inspection before retrying.
                if (failure.error.code == OperationErrorCode.REVISION_CONFLICT) clearSaveCheck()
                throw failure
            }
            if (publication != null && isCurrentGuidedPublication(input, editor)) {
                guidedMethods.acknowledge(publication, saved.document, saved.pageIds, saved::savedIdFor)
            }
            acceptSave(input, saved)
        }
    }

    // One new page gives a single unambiguous method. A recovered draft does not carry in-process choice ownership.
    private fun canLearnGuidedMethods(draft: AtelierDraftView): Boolean =
        guidedDefaults != null && draft.target == null && draft.pages.size == 1

    private fun AtelierDraftView.bindCorrection(intent: GuidedCorrectionCheckpoint?): CheckpointedCorrection? =
        intent?.let { CheckpointedCorrection(id, generation, it) }

    private suspend fun isCurrentGuidedPublication(input: ApplicationServices.AtelierSave, editor: EditorSession): Boolean {
        val state = current.value
        val draft = state.draft ?: return false
        return currentCoroutineContext().isActive && state.open && state.editor === editor &&
            state.activation == input.issuedAt && draft.id == input.draft.id && draft.generation == input.draft.generation
    }

    fun checkSave() {
        val (input, batch) = unconfirmedSave ?: return
        run {
            val saved = services.recoverDefaultAtelierSave(input)
            if (saved != null) acceptSave(input, saved, batch)
            else {
                clearSaveCheck()
                current.value = current.value.copy(error = OperationError(OperationErrorCode.STORAGE_FAILED, false, "atelier_save_not_found", null))
                val draft = current.value.draft
                val activation = current.value.activation
                if (draft != null && activation != null && draft.editing) {
                    viewModelScope.launch {
                        if (!reopenAcquisition(activation, draft)) {
                            current.value = current.value.copy(resumeChoice = true)
                        }
                    }
                }
            }
        }
    }

    private fun clearSaveCheck() {
        unconfirmedSave = null
        current.value = current.value.copy(saveNeedsCheck = false)
    }

    fun saveFrozenSelected() {
        val review = frozenSelectedSave ?: return
        if (current.value.saveNeedsCheck || !current.value.frozenReview) return
        run { if (it == review.issuedAt) publishSelected(review, recovered = true) }
    }

    /** Batch publish has no editor. A spent-but-undelivered save keeps the exact frozen review instead of guessing. */
    private suspend fun publishBatchSelected(input: ApplicationServices.AtelierSave, fallbacks: Set<BatchPageNote>) {
        val spent = java.util.concurrent.atomic.AtomicBoolean(false)
        fun fence() {
            selectedCompletion.forget(input)
            frozenSelectedSave = input
            current.value = current.value.copy(editor = null, busy = false, batch = null, frozenReview = true, saveNeedsCheck = true)
        }
        val saved = try {
            selectedCompletion.publish(input, batchNotes = fallbacks) {
                writeSelected(input, null) { spent.set(true) }
            }
        } catch (canceled: CancellationException) {
            if (spent.get()) fence()
            throw canceled
        } catch (failure: Exception) {
            if (spent.get()) {
                fence()
                throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "selected_atelier_save_unconfirmed", null))
            }
            throw failure
        }
        frozenSelectedSave = null
        current.value = saved.state
    }

    private suspend fun publishSelected(
        input: ApplicationServices.AtelierSave, publication: GuidedAlbumPublication? = null, editor: EditorSession? = null,
        recovered: Boolean = false,
    ) {
        val spent = java.util.concurrent.atomic.AtomicBoolean(false)
        fun fence() {
            selectedCompletion.forget(input)
            frozenSelectedSave = null
            current.value.editor?.close()
            current.value = current.value.copy(editor = null, frozenReview = true, saveNeedsCheck = true)
        }
        val saved = try {
            selectedCompletion.publish(input, recovered = recovered) {
                writeSelected(input, publication) { spent.set(true) }
            }
        } catch (canceled: CancellationException) {
            if (spent.get()) fence()
            throw canceled
        } catch (failure: Exception) {
            if (spent.get()) {
                fence()
                throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "selected_atelier_save_unconfirmed", null))
            }
            throw failure
        }
        if (publication != null && editor != null && isCurrentGuidedPublication(input, editor)) {
            publication.accept(saved.receipt.document, saved.receipt.pages)
        }
        frozenSelectedSave = null
        current.value.editor?.close()
        current.value = saved.state
    }

    private suspend fun writeSelected(
        input: ApplicationServices.AtelierSave, publication: GuidedAlbumPublication?, onSpent: () -> Unit,
    ): SelectedAtelierCompletion.Receipt {
        val saved = services.saveSelectedAtelier(input, publication, onSpent)
        return SelectedAtelierCompletion.Receipt(saved.activation, saved.saved.document, saved.saved.pages)
    }

    private fun acceptSave(input: ApplicationServices.AtelierSave, saved: AtelierSavedPages, batch: BatchRunResult? = null) {
        val issuedAt = input.issuedAt
        unconfirmedSave = null
        current.value.editor?.close()
        current.value = AtelierCaptureState(activation = issuedAt, saved = saved.document,
            completedBatchFallbacks = batch?.completionNotes.orEmpty())
        if (batch == null) {
            // Guided publication commits the exact review marker with the page. A late ID-only refusal could reload an
            // already-rotated revision and cancel that corrected input. Direct Save and Check save only hint eligible IDs.
            val eligible = input.publishedGuidedOcrPages(saved.pageIds, saved::savedIdFor)
            sendCommittedOcrHint(saved.document, eligible) { album, pages -> onPagesSaved(issuedAt, album, pages) }
            return
        }
        // Append publication creates new durable page IDs. The refusal set and the eligible set must both use those
        // destination IDs; the draft IDs are valid only for the batch progress rows still shown to the user.
        val (eligible, refusedSaved) = batch.publishedOcrPages(saved.pageIds, saved::savedIdFor)
        val withRefusals = onPagesSavedWithRefusals
        if (withRefusals != null) {
            sendCommittedOcrHintWithRefusals(saved.document, eligible, refusedSaved) { album, pages, refusedPages ->
                withRefusals(issuedAt, album, pages, refusedPages)
            }
        } else {
            // A caller without the refusal channel still must not enroll the unresolved pages as trusted inputs.
            sendCommittedOcrHint(saved.document, eligible) { album, pages -> onPagesSaved(issuedAt, album, pages) }
        }
    }

    private fun afterCheckpoint(action: suspend (LibraryActivation) -> Unit) {
        if (current.value.saveNeedsCheck) return
        val editor = current.value.editor ?: return
        run { issuedAt -> if (editor.checkpointForNavigation()) action(issuedAt) }
    }

    fun leave(abandon: Boolean) {
        if (current.value.busy || current.value.request != null || current.value.editor?.state?.value?.saving == true) return
        if (abandon && (current.value.saveNeedsCheck || current.value.photoNeedsRefresh)) return
        run { issuedAt ->
            val draft = current.value.draft
            if (abandon && draft != null) useDraft({ abandon(issuedAt, draft) }) { services.abandonDefaultAtelier(issuedAt, draft) }
            current.value.editor?.close()
            unconfirmedSave = null
            frozenSelectedSave = null
            dispatched = null
            if (abandon) guidedIntake.clear() else guidedIntake.keep(issuedAt, draft)
            guidedMethods.reset()
            current.value = AtelierCaptureState()
        }
    }

    private suspend fun show(
        issuedAt: LibraryActivation, view: AtelierDraftView, correction: CheckpointedCorrection? = null, shape: CheckpointedShape? = null,
    ) {
        val selected = view.selected
        val page = if (view.editing && selected != null) loadDraftPage(issuedAt, view, selected) else null
        val editor = if (page != null) {
            val selectedFolder = current.value.selectedFolder
            val renderer = object : RenderCoordinator {
                override suspend fun render(request: RenderRequest) = if (selectedFolder) {
                    services.useSelectedAtelier { render(issuedAt, view, request) }
                } else services.renderDefaultAtelier(issuedAt, view, request)
            }
            val draftActions = object : GuidedEditorActions {
                override val retainGuidedCorrection = canLearnGuidedMethods(view)
                override val initialGuidedCorrection = correction?.takeIf {
                    current.value.activation == issuedAt && it.draftId == view.id && it.generation == view.generation
                }?.intent
                override val allowAutomaticFrame = guidedIntake.frameGate(issuedAt, view)
                override val retainGuidedShape = canLearnGuidedMethods(view)
                override val initialGuidedShape = shape?.takeIf {
                    current.value.activation == issuedAt && it.draftId == view.id && it.generation == view.generation
                }?.intent
                override val claimGuidedCurveSeed = guidedDefaults?.curveSeedGate(issuedAt, view)

                override suspend fun load(documentId: DocumentId, pageId: PageId) =
                    loadDraftPage(issuedAt, view, pageId, selectedFolder)
                override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe) =
                    checkpointDraft(issuedAt, view, pageId, expectedRevision, recipe, selectedFolder)
            }
            val editorActions = if (selectedFolder) draftActions else guidedMethods.bindEditor(issuedAt, view, page, draftActions)
            EditorSession(page.documentId.value, page.pageId.value, editorActions, renderer, viewModelScope,
                RenderedPreviewBitmapLoader(services.budget), services.budget).also { it.setActive(false) }
        } else null
        val old = current.value.editor
        current.value = current.value.copy(draft = view, editor = editor,
            unavailableCorrection = guidedDefaults?.correction?.unavailableLook(selected),
            correctionSeedRevision = guidedIntake.correctionSeedRevision(issuedAt, view, page),
            outlineHint = guidedDefaults?.outlineHint(page),
            unverifiedOrientation = page?.let { guidedIntake.unverifiedOrientation(issuedAt, view, it) } == true)
        old?.close()
    }

    private fun run(action: suspend (LibraryActivation) -> Unit) {
        if (current.value.busy) return
        val issuedAt = current.value.activation ?: return
        val departing = current.value.editor
        departing?.setAnalysisTransition(true)
        current.value = current.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try { action(issuedAt) }
            catch (canceled: CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) {
                // The reason is a stable identifier (no user content); it makes a refused save diagnosable from logcat.
                android.util.Log.w("PristinePage", "atelier-save ${failure.error.code} ${failure.error.safeMessageKey}")
                current.value = current.value.copy(error = failure.error.copy(affectedId = null))
            }
            catch (failure: Exception) {
                // Only the class name is logged; it identifies the failing boundary without exposing content.
                android.util.Log.w("PristinePage", "atelier-save draft_storage_failed ${failure.javaClass.simpleName}")
                current.value = current.value.copy(error = OperationError(OperationErrorCode.STORAGE_FAILED, true, "draft_storage_failed", null))
            }
            finally {
                departing?.setAnalysisTransition(false)
                current.value = current.value.copy(busy = false)
            }
        }
    }

    private suspend fun <T> useDraft(selected: suspend SelectedAtelierDraftActions.() -> T,
        inSelectedFolder: Boolean = current.value.selectedFolder, default: suspend () -> T,
    ): T = if (inSelectedFolder) services.useSelectedAtelier(selected) else default()

    private suspend fun refreshDraft(issuedAt: LibraryActivation, draft: AtelierDraftView): AtelierDraftView =
        useDraft({ refresh(issuedAt, draft) }) { services.refreshDefaultAtelier(issuedAt, draft) }

    private suspend fun navigateDraft(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId, step: Int): AtelierDraftView =
        useDraft({ navigate(issuedAt, draft, page, step) }) { services.navigateDefaultAtelier(issuedAt, draft, page, step) }

    private suspend fun loadDraftPage(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId,
        selectedFolder: Boolean = current.value.selectedFolder,
    ): EditablePage = useDraft({ load(issuedAt, draft, page) }, selectedFolder) { services.loadDefaultAtelierPage(issuedAt, draft, page) }

    private suspend fun checkpointDraft(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId, revision: Long, recipe: Recipe,
        selectedFolder: Boolean = current.value.selectedFolder,
    ): SaveRecipeResult = useDraft({ checkpoint(issuedAt, draft, page, revision, recipe) }, selectedFolder) {
        services.checkpointDefaultAtelier(issuedAt, draft, page, revision, recipe)
    }

    override fun onCleared() { batchJob?.cancel(); current.value.editor?.close() }
}

/** A later page can fail after an earlier private reset has committed. Reload before returning the original failure. */
internal suspend fun withSkipRecovery(recover: suspend () -> Unit, reset: suspend () -> Unit) {
    try { reset() }
    catch (canceled: CancellationException) { throw canceled }
    catch (failure: Exception) {
        try { recover() }
        catch (canceled: CancellationException) { throw canceled }
        catch (recovery: Exception) { if (recovery !== failure) failure.addSuppressed(recovery) }
        throw failure
    }
}
