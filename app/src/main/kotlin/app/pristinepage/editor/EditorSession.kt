package app.pristinepage.editor

import app.pristinepage.batch.ShapeMethod

import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.core.geometry.AtelierCurveProposal
import app.pristinepage.core.geometry.AtelierEdgeDetector
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.geometry.QuadValidation
import app.pristinepage.core.pipeline.*
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.model.*
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.preview.RenderedPreviewBitmaps
import app.pristinepage.ocr.sendCommittedOcrHint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Main-confined retained editor state. Only immutable recipes enter history; every image request starts from the same retained source via the Application renderer. UI recreation may retain this session, but close is terminal and fences privately finishing IO. */
class EditorSession @JvmOverloads constructor(documentId: String, pageId: String, private val actions: EditorActions, renderer: RenderCoordinator,
    private val scope: CoroutineScope, converter: RenderedPreviewBitmaps? = null, private val imageBudget: ImageAllocationBudget? = null,
    private val onPagesSaved: (DocumentId, List<PageId>) -> Unit = { _, _ -> },
    private val correctionPreferences: AutomaticRecipePreferences? = null,
) : AutoCloseable {
    private val document = DocumentId(documentId)
    private val selected = PageId(pageId)
    private val usesSelectedFolder = (actions as? SelectedEditorActions)?.usesSelectedFolder == true
    private val guidedEditor = actions as? GuidedEditorActions
    private val guidedActions = guidedEditor?.takeIf { it.retainGuidedCorrection }
    private val current = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = current.asStateFlow()
    private val scheduler = PreviewScheduler(renderer, scope, converter)
    val preview: StateFlow<PreviewState> = scheduler.state
    private var history: RecipeHistory? = null
    private var loading: Job? = null
    private var saving: Job? = null
    private var shapeDrag: ShapeDrag? = null
    private var frameDrag: FrameDrag? = null
    private var bezierDrag: BezierDrag? = null
    private var curveAnalysis: CurveAnalysis? = null
    private var rememberedCurveRequest: RenderRequest? = null
    private var automaticFrame: GeometryRecipe.Perspective? = null
    private var frameAnalysis: FrameAnalysis? = null
    private var analysisTransition = false
    private var generation = 0L
    private var active = true
    private var closed = false
    private var resultBeforeComparison: RenderRequest? = null
    private var pendingCorrection: PendingCorrection? = null

    private class PendingCorrection(val accepted: EditablePage, val remember: () -> Unit, val leave: Boolean) {
        var exitDeadline: Job? = null
    }

    init { retryLoad() }

    fun retryLoad() {
        if (closed || current.value.page != null || loading?.isActive == true) return
        current.value = current.value.copy(loading = true, error = null)
        loading = scope.launch {
            try {
                val page = actions.load(document, selected)
                currentCoroutineContext().ensureActive()
                if (closed) return@launch
                if (page.documentId != document || page.pageId != selected || RecipeCodec.hash(page.recipe) != page.recipeHash) {
                    rejectLoad(OperationError(OperationErrorCode.INTEGRITY_FAILED, false, "editor_page_identity_mismatch", selected.value)); return@launch
                }
                history = RecipeHistory(page.recipe).also { edits ->
                    val correction = guidedActions?.initialGuidedCorrection
                    val shape = guidedEditor?.takeIf { it.retainGuidedShape }?.initialGuidedShape
                    edits.restoreGuidedChoices(correction?.lookFor(page), shape?.methodFor(page), correction?.order, shape?.order)
                }
                current.value = EditorState(page = page, draft = page.recipe, loading = false)
                renderDraft()
            } catch (canceled: CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) { rejectLoad(failure.error) }
            catch (_: Exception) { rejectLoad(OperationError(OperationErrorCode.STORAGE_FAILED, true, "editor_load_failed", selected.value)) }
        }
    }

    private fun rejectLoad(error: OperationError) { if (!closed) current.value = current.value.copy(loading = false, error = error) }
    private fun editable(): RecipeHistory? =
        if (closed || current.value.loading || current.value.saving || current.value.exitReady || pendingCorrection?.leave == true) null else history

    /** True while the accepted page is waiting only for its Apply-and-leave proof or deadline. */
    internal val pendingExit: Boolean get() = pendingCorrection?.leave == true

    fun edit(recipe: Recipe) {
        val edits = editable() ?: return
        endGestures()
        replaceDraft(edits, recipe)
    }

    private fun endGestures() {
        endShapeDrag()
        endFrameDrag()
        endBezierDrag()
    }

    private fun replaceDraft(
        edits: RecipeHistory, recipe: Recipe, correction: EditorLookCard? = edits.correction, shape: ShapeMethod? = edits.shape,
        correctionOrder: Long? = edits.correctionOrder, shapeOrder: Long? = edits.shapeOrder,
    ) {
        cancelGeometryAnalysis()
        if (!edits.replace(recipe, correction, shape, correctionOrder, shapeOrder)) {
            // Choosing an already-selected recipe while looking at a reference still returns to its Result, without inventing another history entry or a dirty draft.
            if (current.value.view != EditorView.RESULT) { current.value = current.value.copy(view = EditorView.RESULT); renderDraft() }
            return
        }
        updateDraft(); renderDraft()
    }

    fun showView(id: String) {
        if (editable() == null) return
        val view = EditorViews.parse(id)
        if (current.value.view == view) return
        endShapeDrag()
        endFrameDrag()
        endBezierDrag()
        clearPendingCorrection()
        if (current.value.view == EditorView.RESULT) resultBeforeComparison = currentResultProof()
        current.value = current.value.copy(view = view)
        renderDraft()
    }

    fun rotateClockwise() = rotate(1)
    fun rotateCounterclockwise() = rotate(-1)
    private fun rotate(quarters: Int) {
        val draft = editable()?.current ?: return
        if (draft.geometry is GeometryRecipe.RoughCropDewarp) return
        edit(draft.copy(geometry = draft.geometry.withOutputQuarterTurns(Math.floorMod(draft.geometry.outputQuarterTurns + quarters, 4))))
    }
    fun chooseLook(id: String) {
        val edits = editable() ?: return
        val before = edits.current
        val next = EditorLooks.select(before, id)
        val look = EditorLookCard.entries.first { it.id == id }
        endGestures()
        val changedMethod = !EditorLooks.isMethod(before, look)
        val correction = if (changedMethod) look else edits.correction
        val order = if (changedMethod) guidedActions?.guidedMethodPreferences?.beginCorrectionConfirmation() else edits.correctionOrder
        replaceDraft(edits, next, correction, correctionOrder = order)
    }
    internal fun resetShape() = editShape(EditorShapes::reset)
    internal fun selectPerspective() {
        val edits = editable() ?: return
        val before = edits.current
        val deliberate = guidedEditor?.retainGuidedShape == true && ShapeMethod.CLASSICAL_CURVE.matches(before.geometry)
        val method = if (deliberate) ShapeMethod.PERSPECTIVE else edits.shape
        val order = if (deliberate) guidedEditor?.guidedMethodPreferences?.beginShapeConfirmation() else edits.shapeOrder
        endGestures()
        replaceDraft(edits, before.copy(geometry = EditorShapes.perspective(before.geometry)), shape = method, shapeOrder = order)
    }
    internal fun selectManualCurve() = editShape(EditorShapes::manualCurve)
    internal fun selectBezier() = editShape(EditorShapes::bezier)
    internal fun selectNeuralCurve() = editShape {
        if (it.outputQuarterTurns == 0 && it.source.sourceSize.width >= 2 && it.source.sourceSize.height >= 2)
            app.pristinepage.core.recipe.PaddleUvDoc.fullPage(it.source) else it
    }
    internal class BezierDrag(val control: BezierControl)
    internal fun beginBezierDrag(control: BezierControl): BezierDrag? {
        val edits = editable() ?: return null
        val contour = (edits.current.geometry as? GeometryRecipe.Bezier)?.contour ?: return null
        if (!active || current.value.confirmExit || control.read(contour) == null) return null
        cancelGeometryAnalysis()
        endShapeDrag()
        endFrameDrag()
        endBezierDrag()
        edits.beginGesture()
        return BezierDrag(control).also { bezierDrag = it }
    }

    internal fun endBezierDrag(drag: BezierDrag? = bezierDrag, cancel: Boolean = false) {
        if (drag == null || drag !== bezierDrag) return
        bezierDrag = null
        val edits = checkNotNull(history)
        if (!cancel) edits.endGesture()
        else if (edits.cancelGesture()) { updateDraft(); renderDraft() }
    }

    internal fun moveBezier(control: BezierControl, point: PointPx, drag: BezierDrag? = null) {
        if (drag != null && (drag !== bezierDrag || control != drag.control)) return
        if (drag == null) endBezierDrag()
        changeBezier { if (control.read(it) != null) control.move(it, point) else it }
    }

    internal fun insertBezier(side: app.pristinepage.core.recipe.ContourSide, segment: Int, t: Double = .5) {
        endBezierDrag()
        changeBezier { it.insert(side, segment, t) }
    }

    internal fun removeBezier(side: app.pristinepage.core.recipe.ContourSide, index: Int) {
        endBezierDrag()
        changeBezier { it.removeNode(side, index) }
    }

    private fun changeBezier(change: (app.pristinepage.core.recipe.BezierContour) -> app.pristinepage.core.recipe.BezierContour) {
        val edits = editable() ?: return
        if (!active || current.value.confirmExit) return
        val draft = edits.current
        val geometry = draft.geometry as? GeometryRecipe.Bezier ?: return
        val next = try { change(geometry.contour) } catch (_: IllegalArgumentException) { return }
        catch (_: IndexOutOfBoundsException) { return }
        if (next.quad != geometry.contour.quad && !validFrame(EditorShapes.perspective(geometry.copy(contour = next)) as GeometryRecipe.Perspective)) return
        replaceDraft(edits, draft.copy(geometry = geometry.copy(contour = next)))
    }
    internal class ShapeDrag(val label: ShapePoint, val horizontal: Boolean, val start: GeometryRecipe)

    internal class FrameDrag(val point: ShapePoint, val start: GeometryRecipe, val startPoint: PointPx)

    internal fun moveFrameDrag(drag: FrameDrag, position: PointPx) {
        if (drag !== frameDrag || !active || current.value.confirmExit || position.x !in 0.0..1.0 || position.y !in 0.0..1.0) return
        val edits = editable() ?: return
        val draft = edits.current
        // Derive each pointer sample from the captured shape; returning to the starting point restores its exact recipe variant.
        val candidate = if (position == drag.startPoint) drag.start else EditorShapes.setPoint(drag.start, drag.point, position)
        val frame = EditorShapes.perspective(candidate) as? GeometryRecipe.Perspective ?: return
        if (!validFrame(frame)) return
        replaceDraft(edits, draft.copy(geometry = candidate))
    }

    internal fun beginFrameDrag(point: ShapePoint): FrameDrag? {
        val edits = editable() ?: return null
        if (!active || current.value.confirmExit) return null
        endShapeDrag()
        endFrameDrag()
        endBezierDrag()
        val geometry = edits.current.geometry
        val start = EditorShapes.points(geometry)[point] ?: return null
        cancelGeometryAnalysis()
        edits.beginGesture()
        return FrameDrag(point, geometry, start).also { frameDrag = it }
    }

    internal fun endFrameDrag(drag: FrameDrag? = frameDrag, cancel: Boolean = false) {
        if (drag == null || drag !== frameDrag) return
        frameDrag = null
        val edits = checkNotNull(history)
        if (!cancel) edits.endGesture()
        else if (edits.cancelGesture()) { updateDraft(); renderDraft() }
    }

    internal class FrameAnalysis(val geometry: GeometryRecipe, internal val job: Job?)

    internal fun maySeedGuidedFrame(page: EditablePage, frame: GeometryRecipe, correctionSeedRevision: Long?): Boolean =
        frame is GeometryRecipe.None && (page.recipeRevision == 1L || page.recipeRevision == correctionSeedRevision) &&
            (actions as? GuidedEditorActions)?.allowAutomaticFrame?.invoke(page) != false

    private fun mayUseFrame(expected: GeometryRecipe): Boolean =
        (expected is GeometryRecipe.None || expected is GeometryRecipe.Perspective) && editable()?.current?.geometry == expected &&
            active && !analysisTransition && !current.value.confirmExit && frameDrag == null && shapeDrag == null && bezierDrag == null

    internal fun beginFrameAnalysis(expected: GeometryRecipe, job: Job? = null): FrameAnalysis? {
        if (!mayUseFrame(expected) || frameAnalysis != null || curveAnalysis != null) return null
        return FrameAnalysis(expected, job).also { frameAnalysis = it }
    }

    internal fun endFrameAnalysis(analysis: FrameAnalysis) {
        if (frameAnalysis === analysis) frameAnalysis = null
    }

    internal fun useDetectedFrame(analysis: FrameAnalysis, quad: QuadPx, automatic: Boolean = false): Boolean {
        if (frameAnalysis !== analysis || !mayUseFrame(analysis.geometry)) return false
        val edits = editable() ?: return false
        val geometry = EditorShapes.perspective(analysis.geometry) as? GeometryRecipe.Perspective ?: return false
        val candidate = geometry.copy(quad = quad)
        if (!validFrame(candidate)) return false
        endFrameAnalysis(analysis)
        edit(edits.current.copy(geometry = candidate))
        automaticFrame = candidate.takeIf { automatic }
        return true
    }

    internal fun reserveFrameAnalysis(bitmapBytes: Int): AutoCloseable =
        reserveGeometryAnalysis(AtelierEdgeDetector.workspaceBytes(), bitmapBytes)

    internal class CurveAnalysis(val request: RenderRequest, internal val job: Job?, internal val remembered: Boolean, internal val shapeOrder: Long?)

    internal fun beginCurveAnalysis(expected: RenderRequest, job: Job? = null, remembered: Boolean = false): CurveAnalysis? {
        if (!mayUseCurveRequest(expected) || curveAnalysis != null || frameAnalysis != null) return null
        if (remembered && !claimRememberedCurve(expected)) return null
        val order = if (!remembered) guidedEditor?.guidedMethodPreferences?.beginShapeConfirmation() else null
        return CurveAnalysis(expected, job, remembered, order).also { curveAnalysis = it }
    }

    private fun claimRememberedCurve(expected: RenderRequest): Boolean {
        val claim = guidedEditor?.claimGuidedCurveSeed ?: return false
        val page = current.value.page ?: return false
        val edits = editable() ?: return false
        if (edits.canRedo) return false
        val permitted = automaticFrame?.let { page.recipe.copy(geometry = it) } ?: page.recipe
        return expected.recipe == permitted && claim(page)
    }

    internal fun endCurveAnalysis(analysis: CurveAnalysis) {
        if (curveAnalysis === analysis) curveAnalysis = null
    }

    internal fun cancelGeometryAnalysis() {
        val curve = curveAnalysis
        val frame = frameAnalysis
        curveAnalysis = null
        frameAnalysis = null
        rememberedCurveRequest = null
        curve?.job?.cancel()
        frame?.job?.cancel()
    }

    internal fun setAnalysisTransition(active: Boolean) {
        analysisTransition = active
        if (active) cancelGeometryAnalysis()
    }

    internal val supportsCurveAnalysis: Boolean get() = imageBudget != null
    internal val hasRememberedCurveSeed: Boolean get() = guidedEditor?.claimGuidedCurveSeed != null

    internal fun reserveCurveAnalysis(bitmapBytes: Int): AutoCloseable =
        reserveGeometryAnalysis(AtelierCurveProposal.workspaceBytes(), bitmapBytes)

    private fun reserveGeometryAnalysis(scratchBytes: Long, bitmapBytes: Int): AutoCloseable {
        require(bitmapBytes > 0)
        // The borrowing job can briefly outlive disposal of the display owner. Charge its bitmap retain until that job unwinds.
        return checkNotNull(imageBudget).reserve(scratchBytes + bitmapBytes.toLong())
    }

    private fun mayUseCurveRequest(expected: RenderRequest): Boolean {
        val draft = editable()?.current ?: return false
        val request = preview.value
        return active && !analysisTransition && !current.value.confirmExit && request.view == EditorView.RESULT && request.request == expected &&
            !request.processing && !request.previous && request.failure == null && request.preview?.request == expected &&
            draft.geometry is GeometryRecipe.Perspective && expected.recipe == draft && frameDrag == null && shapeDrag == null && bezierDrag == null
    }

    internal fun useDetectedCurve(analysis: CurveAnalysis, candidate: GeometryRecipe.ManualCurveFourSides): Boolean {
        if (curveAnalysis !== analysis || !mayUseCurveRequest(analysis.request)) return false
        val edits = editable() ?: return false
        val frame = edits.current.geometry as? GeometryRecipe.Perspective ?: return false
        if (candidate.straight || candidate.source != frame.source || candidate.quad != frame.quad ||
            candidate.targetRule != frame.targetRule || candidate.outputQuarterTurns != frame.outputQuarterTurns) return false
        endCurveAnalysis(analysis)
        val recipe = edits.current.copy(geometry = candidate)
        if (analysis.remembered) {
            // An unsolicited proposal may not replace an already usable draft unless its exact Result succeeds.
            renderDraft(rememberedCurve = recipe)
        } else {
            val method = ShapeMethod.CLASSICAL_CURVE.takeIf { guidedEditor?.retainGuidedShape == true }
            replaceDraft(edits, recipe, shape = method, shapeOrder = analysis.shapeOrder)
        }
        return true
    }

    private fun validFrame(geometry: GeometryRecipe.Perspective): Boolean {
        val size = geometry.source.sourceSize
        fun expand(p: PointPx) = PointPx(p.x * (size.width - 1), p.y * (size.height - 1))
        val q = geometry.quad
        return try {
            QuadValidation.validate(QuadPx(expand(q.tl), expand(q.tr), expand(q.br), expand(q.bl)), size)
            true
        } catch (_: IllegalArgumentException) { false }
    }

    internal fun beginShapeDrag(label: ShapePoint, horizontal: Boolean): ShapeDrag? {
        val edits = editable() ?: return null
        if (!active || current.value.confirmExit || label !in EditorShapes.points(edits.current.geometry)) return null
        cancelGeometryAnalysis()
        endShapeDrag()
        endFrameDrag()
        edits.beginGesture()
        return ShapeDrag(label, horizontal, edits.current.geometry).also { shapeDrag = it }
    }

    internal fun endShapeDrag(drag: ShapeDrag? = shapeDrag) {
        if (drag == null || drag !== shapeDrag) return
        shapeDrag = null
        val edits = checkNotNull(history)
        edits.endGesture()
    }

    internal fun setShapeCoordinate(label: ShapePoint, horizontal: Boolean, value: Double, drag: ShapeDrag? = null) {
        val edits = editable() ?: return
        if (!active || current.value.confirmExit) return
        if (drag == null) endShapeDrag()
        else if (drag !== shapeDrag || drag.label != label || drag.horizontal != horizontal) return
        // Read the other axis from the current draft rather than a potentially not-yet-recomposed slider lambda.
        val draft = edits.current
        val geometry = drag?.start ?: draft.geometry
        val point = EditorShapes.points(geometry)[label] ?: return
        val moved = if (horizontal) point.copy(x = value) else point.copy(y = value)
        replaceDraft(edits, draft.copy(geometry = EditorShapes.setPoint(geometry, label, moved)))
    }

    private fun editShape(change: (GeometryRecipe) -> GeometryRecipe) {
        val draft = editable()?.current ?: return
        edit(draft.copy(geometry = change(draft.geometry)))
    }

    fun undo() { val edits = editable() ?: return; endGestures(); if (!edits.canUndo) return; edits.undo(); updateDraft(); renderDraft() }
    fun redo() { val edits = editable() ?: return; endGestures(); if (!edits.canRedo) return; edits.redo(); updateDraft(); renderDraft() }
    fun discard() { val edits = editable() ?: return; endGestures(); edits.discard(); updateDraft(); renderDraft() }

    private fun updateDraft() {
        val edits = checkNotNull(history)
        val previous = current.value
        clearPendingCorrection()
        resultBeforeComparison = null
        current.value = previous.copy(draft = edits.current, dirty = edits.dirty, canUndo = edits.canUndo, canRedo = edits.canRedo,
            pendingGuidedShapeChange = edits.pendingGuidedShapeChange,
            pendingGuidedCorrectionChange = edits.pendingGuidedCorrectionChange,
            error = previous.error.takeIf { previous.saveNeedsReopen }, confirmExit = false, view = EditorView.RESULT)
    }

    private fun renderDraft(rememberedCurve: Recipe? = null) {
        cancelGeometryAnalysis()
        if (closed || !active || previewBindingSuspended(current.value)) return
        val page = current.value.page ?: return
        val draft = current.value.draft ?: return
        val view = current.value.view
        if (view == EditorView.RESULT) resultBeforeComparison = null
        val recipe = EditorViews.recipe(rememberedCurve ?: draft, view)
        val correction = pendingCorrection?.takeIf { view == EditorView.RESULT && page == it.accepted && draft == it.accepted.recipe }
        val settleCorrection: ((RenderRequest) -> Unit)? = correction?.let { pending ->
            { request ->
                if (!closed && active && current.value.page == pending.accepted && current.value.draft == pending.accepted.recipe &&
                    request.matches(pending.accepted, pending.accepted.recipe)) {
                    finishPendingCorrection(pending, verified = scope.isActive && currentResultProof() == request)
                }
            }
        }
        try {
            generation = Math.addExact(generation, 1)
            val output = GeometrySizing.output(recipe.geometry, RenderPurpose.PREVIEW, 1024)
            val request = RenderRequest(page.sourceId.value, recipe.geometry.source.sourcePixelHash, page.pageId.value,
                page.recipeRevision, recipe, output, generation, null, FallbackPolicy.FAIL)
            if (rememberedCurve != null) {
                val priorProof = currentResultProof()?.takeIf { it.matches(page, draft) }
                rememberedCurveRequest = request
                scheduler.schedule(request, view, interactive = false) { settleRememberedCurve(it, page, draft, priorProof) }
            } else {
                scheduler.schedule(request, view, interactive = frameDrag != null || bezierDrag != null || shapeDrag != null,
                    onSettled = settleCorrection)
            }
        } catch (_: IllegalArgumentException) {
            if (rememberedCurve != null) {
                reportRememberedCurveRefusal(RenderStatus.INVALID_INPUT)
                return
            }
            scheduler.rejectSizing(page.pageId.value, page.sourceId.value, recipe.geometry.source, RenderStatus.INVALID_INPUT)
            correction?.let { finishPendingCorrection(it, verified = false) }
        } catch (_: ArithmeticException) {
            if (rememberedCurve != null) {
                reportRememberedCurveRefusal(RenderStatus.RESOURCE_LIMIT)
                return
            }
            scheduler.rejectSizing(page.pageId.value, page.sourceId.value, recipe.geometry.source, RenderStatus.RESOURCE_LIMIT)
            correction?.let { finishPendingCorrection(it, verified = false) }
        }
    }

    private fun settleRememberedCurve(request: RenderRequest, page: EditablePage, prior: Recipe, priorProof: RenderRequest?) {
        val owned = rememberedCurveRequest === request
        rememberedCurveRequest = null
        val state = current.value
        if (closed || !active || !scope.isActive || state.page != page || state.draft != prior || state.view != EditorView.RESULT) return
        val edits = editable()
        val stillWanted = owned && !analysisTransition && !state.confirmExit
        if (stillWanted && edits != null && currentResultProof() == request) {
            edits.replace(request.recipe, edits.correction, deliberateShape = null)
            updateDraft()
            return
        }
        val refusal = preview.value.failure
        // The rejected proposal never changed the draft. Reuse its exact prior Result instead of requiring a new render under the same pressure.
        val restored = stillWanted && edits != null && priorProof != null && scheduler.restoreResultAfterRefusal(request, priorProof)
        if (!restored) renderDraft()
        if (stillWanted && edits != null && refusal != null) reportRememberedCurveRefusal(refusal)
    }

    private fun reportRememberedCurveRefusal(status: RenderStatus) {
        rememberedCurveRequest = null
        val code = when (status) {
            RenderStatus.INVALID_MAP -> OperationErrorCode.INVALID_MAP
            RenderStatus.INVALID_INPUT -> OperationErrorCode.INVALID_INPUT
            RenderStatus.RESOURCE_LIMIT -> OperationErrorCode.RESOURCE_LIMIT
            RenderStatus.STORAGE_FAILED -> OperationErrorCode.STORAGE_FAILED
            RenderStatus.UNAVAILABLE -> OperationErrorCode.PROVIDER_UNAVAILABLE
            RenderStatus.CANCELED -> return
            else -> OperationErrorCode.PROCESSING_FAILED
        }
        showNavigationRefusal(OperationError(code, status == RenderStatus.RESOURCE_LIMIT || status == RenderStatus.STORAGE_FAILED,
            "editor_remembered_curve_refused", selected.value))
    }

    private fun currentResultProof(): RenderRequest? {
        val state = preview.value
        val result = state.preview ?: return null
        return state.request?.takeIf {
            state.view == EditorView.RESULT && !state.processing && !state.previous &&
                state.failure == null && result.status == RenderStatus.OK && result.request == it
        }
    }

    private fun hasResultProof(page: EditablePage, recipe: Recipe): Boolean {
        val proof = currentResultProof() ?: resultBeforeComparison ?: return false
        return proof.matches(page, recipe)
    }

    private fun RenderRequest.matches(page: EditablePage, draft: Recipe): Boolean =
        pageId == page.pageId.value && sourceId == page.sourceId.value &&
            sourcePixelHash == draft.geometry.source.sourcePixelHash && recipeRevision == page.recipeRevision && recipe == draft

    private fun clearPendingCorrection() {
        val pending = pendingCorrection
        pendingCorrection = null
        pending?.exitDeadline?.cancel()
    }

    private fun finishPendingCorrection(pending: PendingCorrection, verified: Boolean) {
        if (pendingCorrection !== pending) return
        clearPendingCorrection()
        if (verified) pending.remember()
        if (pending.leave) exit()
    }

    fun retryPreview() {
        if (editable() == null) return
        clearPendingCorrection()
        renderDraft()
    }
    internal fun previewBindingSuspended(state: EditorState): Boolean = state.saveNeedsReopen || usesSelectedFolder && state.saving
    fun setActive(value: Boolean) {
        if (closed || active == value) return
        active = value
        resultBeforeComparison = null
        if (active) {
            renderDraft()
        } else {
            cancelGeometryAnalysis()
            endShapeDrag()
            endFrameDrag(cancel = true)
            endBezierDrag(cancel = true)
            scheduler.clear()
            // A Selected activation rekey can immediately reattach this same editor. No request from the detached screen can still prove the save.
            if (!usesSelectedFolder) pendingCorrection?.let { finishPendingCorrection(it, verified = false) }
        }
    }

    fun apply() = save(andBack = false)
    fun applyAndBack() = save(andBack = true)

    internal fun deliberateCorrectionForPublication(): EditorLookCard? = editable()?.correctionForPublication()

    internal fun deliberateShapeForPublication(): ShapeMethod? = editable()?.shape

    internal fun checkpointedGuidedShape(): GuidedShapeCheckpoint? {
        if (guidedEditor?.retainGuidedShape != true || current.value.saveNeedsReopen) return null
        val page = current.value.page ?: return null
        val edits = editable()?.takeUnless { it.dirty } ?: return null
        val method = edits.shape ?: return null
        return GuidedShapeCheckpoint(page, method, edits.shapeOrder)
    }

    internal fun checkpointedGuidedCorrection(): GuidedCorrectionCheckpoint? {
        if (guidedActions == null || current.value.saveNeedsReopen) return null
        val page = current.value.page ?: return null
        val look = deliberateCorrectionForPublication()?.takeIf { EditorLooks.isMethod(page.recipe, it) } ?: return null
        return GuidedCorrectionCheckpoint(page, look, editable()?.correctionOrder)
    }

    /** A wizard move can consume only the exact draft accepted by the ordinary save path, never a pending or failed write. */
    internal suspend fun checkpointForNavigation(): Boolean {
        cancelGeometryAnalysis()
        if (current.value.saveNeedsReopen) return false
        val edits = editable() ?: return false
        if (!edits.dirty) return true
        val expected = edits.current
        if (current.value.shapeBlocksApply(preview.value)) return false
        save(andBack = false)
        saving?.join()
        val state = current.value
        return !closed && !state.saving && !state.dirty && state.error == null && state.page?.recipe == expected
    }

    private fun save(andBack: Boolean) {
        cancelGeometryAnalysis()
        // A lost receipt is not a conflict or retryable refusal. Editing and Discard do not grant a second write from this page snapshot.
        if (current.value.saveNeedsReopen) return
        val edits = editable() ?: return
        if (!edits.dirty) { if (andBack) exit(); return }
        // Both Apply paths pass this guard before enqueueing the repository CAS, not just when the buttons recompose.
        if (current.value.shapeBlocksApply(preview.value)) return
        endGestures()
        val page = checkNotNull(current.value.page)
        val draft = edits.current
        val correction = edits.correction?.takeUnless { EditorLooks.isMethod(edits.accepted, it) }
        val preferences = correctionPreferences
        val learnCorrection: (() -> Unit)? = if (correction != null && preferences != null) {
            preferences.beginCorrectionConfirmation().let { confirmation ->
                { preferences.rememberCorrection(confirmation, correction) }
            }
        } else null
        val renderedAtApply = learnCorrection != null && hasResultProof(page, draft)
        current.value = current.value.copy(saving = true, error = null, confirmExit = false)
        if (usesSelectedFolder) invalidatePreviewBinding()
        saving = scope.launch {
            var pending: EditorSaveCandidate? = null
            try {
                val candidate = ((actions as? SelectedEditorActions)?.prepareSave(page.pageId, page.recipeRevision, draft)
                    ?: EditorSaveCandidate(actions.save(page.pageId, page.recipeRevision, draft))).also { pending = it }
                currentCoroutineContext().ensureActive()
                if (closed) return@launch
                when (val result = candidate.result) {
                    is SaveRecipeResult.Saved -> {
                        if (result.pageId != page.pageId || result.recipeRevision <= page.recipeRevision || result.documentRevision <= page.documentRevision || result.recipeHash != RecipeCodec.hash(draft)) {
                            candidate.close()
                            saveFailed(OperationError(OperationErrorCode.INTEGRITY_FAILED, false, "editor_save_identity_mismatch", selected.value)); return@launch
                        }
                        // Default can finish its draft Result during the save; Selected must detach the old activation first.
                        val rendered = renderedAtApply || (learnCorrection != null && hasResultProof(page, draft))
                        val accepted = page.copy(documentRevision = result.documentRevision, recipeRevision = result.recipeRevision,
                            recipeHash = result.recipeHash, recipe = draft)
                        candidate.accept {
                            edits.accept(retainGuidedCorrection = guidedActions != null, retainGuidedShape = guidedEditor?.retainGuidedShape == true)
                            current.value = current.value.copy(page = accepted, saving = false)
                            updateDraft()
                        }
                        if (!closed && rendered && currentCoroutineContext().isActive) learnCorrection?.invoke()
                        sendCommittedOcrHint(document, listOf(result.pageId), onPagesSaved)
                        if (closed || !currentCoroutineContext().isActive) return@launch
                        if (!rendered && learnCorrection != null && (active || usesSelectedFolder)) {
                            val proof = PendingCorrection(accepted, learnCorrection, andBack)
                            pendingCorrection = proof
                            // The page is already accepted. Only the foreground exit, not the save, can wait for this proof.
                            if (andBack) proof.exitDeadline = scope.launch {
                                delay(CORRECTION_EXIT_TIMEOUT_MS)
                                finishPendingCorrection(proof, verified = false)
                            }
                            renderDraft()
                        } else if (andBack) {
                            exit()
                        } else {
                            renderDraft()
                        }
                    }
                    is SaveRecipeResult.Conflict -> saveFailed(OperationError(OperationErrorCode.REVISION_CONFLICT, false, "editor_revision_conflict", selected.value))
                    is SaveRecipeResult.Rejected -> saveFailed(result.error)
                }
            } catch (canceled: CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) { pending?.close(); saveFailed(failure.error) }
            catch (_: Exception) { pending?.close(); saveFailed(OperationError(OperationErrorCode.STORAGE_FAILED, true, "editor_save_failed", selected.value)) }
            finally { pending?.close() }
        }
    }

    private fun saveFailed(error: OperationError) {
        if (closed) return
        if (current.value.saveNeedsReopen) return
        current.value = current.value.copy(saving = false, error = error)
        if (current.value.saveNeedsReopen) invalidatePreviewBinding()
        else if (usesSelectedFolder) renderDraft()
    }

    internal fun invalidatePreviewBinding() {
        cancelGeometryAnalysis()
        clearPendingCorrection()
        scheduler.clear()
    }

    internal fun reportUnconfirmedSave() = saveFailed(SelectedEditorSaveDelivery.Unconfirmed(selected).error)
    internal fun showNavigationRefusal(error: OperationError) {
        if (!closed && !current.value.saving && !current.value.saveNeedsReopen) current.value = current.value.copy(error = error)
    }
    fun requestBack() {
        if (closed || current.value.saving || pendingExit) return
        cancelGeometryAnalysis()
        endShapeDrag()
        endFrameDrag(cancel = true)
        endBezierDrag(cancel = true)
        if (current.value.dirty) current.value = current.value.copy(confirmExit = true) else exit()
    }
    fun keepEditing() { if (!closed) current.value = current.value.copy(confirmExit = false) }
    fun discardAndBack() { val edits = editable() ?: return; edits.discard(); updateDraft(); exit() }
    private fun exit() {
        clearPendingCorrection()
        endShapeDrag()
        endFrameDrag(cancel = true)
        endBezierDrag(cancel = true)
        current.value = current.value.copy(exitReady = true, confirmExit = false)
        close()
    }

    override fun close() {
        if (closed) return
        closed = true
        clearPendingCorrection()
        cancelGeometryAnalysis()
        endShapeDrag()
        endFrameDrag(cancel = true)
        endBezierDrag(cancel = true)
        loading?.cancel(); saving?.cancel()
        scheduler.close()
    }

    private companion object {
        const val CORRECTION_EXIT_TIMEOUT_MS = 4_000L
    }
}
