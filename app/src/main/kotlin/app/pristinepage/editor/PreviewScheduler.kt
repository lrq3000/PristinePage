package app.pristinepage.editor

import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.preview.RenderedPreviewBitmap
import app.pristinepage.image.preview.RenderedPreviewBitmaps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The preview is borrowed from the scheduler, not another owner. A view must copy/convert it within the owning lifecycle; neither the result nor its pixels belong in saved state. Previous explicitly distinguishes an older completed same-page image from the requested selection. */
data class PreviewState(val request: RenderRequest? = null, val preview: RenderResult? = null, val processing: Boolean = false, val failure: RenderStatus? = null, val previous: Boolean = false, val display: RenderedPreviewBitmap? = null, val view: EditorView = EditorView.RESULT, val storedConversionUnavailable: Boolean = false)

/** Main-confined selected-only interactive work, never WorkManager or a second render queue. The Application renderer still serializes/admit processes. The session calls close before its scope ends; native work that ignores cancellation may finish privately but cannot publish or escape ownership. Neighbor/card prioritization, debounce, bitmap lifetime and durable source pins are separate consumers. */
class PreviewScheduler @JvmOverloads constructor(private val renderer: RenderCoordinator, private val scope: CoroutineScope, private val converter: RenderedPreviewBitmaps? = null) : AutoCloseable {
    private val current = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = current.asStateFlow()
    private var work: Job? = null
    private var generation = 0L
    private var closed = false
    private var unsupportedSource: Pair<String, SourceBinding>? = null

    @JvmOverloads fun schedule(request: RenderRequest, view: EditorView = EditorView.RESULT) =
        schedule(request, view, interactive = false)

    internal fun schedule(request: RenderRequest, view: EditorView, interactive: Boolean,
        onSettled: ((RenderRequest) -> Unit)? = null,
    ) {
        check(!closed) { "Preview session is closed" }
        // Never reuse a generation after Undo, retry or a page switch. Pixel identity alone does not distinguish an obsolete in-flight request from a newly selected identical recipe (ABA).
        require(request.generation > generation && request.recipeRevision > 0) { "A preview request needs a newer positive generation and retained revision" }
        generation = request.generation
        // A different recipe or comparison view cannot repair the stored conversion for this exact source.
        if (unsupportedSource == (request.sourceId to request.recipe.geometry.source)) {
            replace(PreviewState(request, failure = RenderStatus.UNAVAILABLE, view = view, storedConversionUnavailable = true),
                request.pageId, request.sourceId, request.recipe.geometry.source)
            if (isCurrent(request)) onSettled?.invoke(request)
            return
        }
        replace(PreviewState(request, processing = true, view = view), request.pageId, request.sourceId, request.recipe.geometry.source)
        work = scope.launch {
            var candidate: RenderResult? = null
            var display: RenderedPreviewBitmap? = null
            try {
                if (interactive) delay(80)
                candidate = renderer.render(request)
                currentCoroutineContext().ensureActive()
                if (!isCurrent(request)) return@launch
                val image = candidate.image
                when {
                    candidate.request != request -> fail(request, RenderStatus.PROCESSING_FAILED)
                    candidate.status != RenderStatus.OK -> fail(request, candidate.status,
                        candidate.status == RenderStatus.UNAVAILABLE && STORED_CONVERSION_UNAVAILABLE in candidate.warnings)
                    image == null || image.width != request.output.size.width || image.height != request.output.size.height -> fail(request, RenderStatus.PROCESSING_FAILED)
                    else -> {
                        // Keep the complete RGB/accounting owner private and alive through native conversion. Publishing first and converting the borrowed image asynchronously would race replacement/close.
                        display = converter?.convert(candidate)
                        currentCoroutineContext().ensureActive()
                        if (!isCurrent(request)) return@launch
                        if (display != null && display.request != request) { fail(request, RenderStatus.PROCESSING_FAILED); return@launch }
                        val replaced = current.value
                        current.value = PreviewState(request, candidate, display = display, view = view)
                        candidate = null // Transfer the WHOLE result, including accounting, only after publication succeeded.
                        display = null
                        release(replaced)
                    }
                }
            } catch (canceled: CancellationException) {
                fail(request, RenderStatus.CANCELED)
                throw canceled
            } catch (_: OutOfMemoryError) {
                // Conversion runs after the renderer's resource boundary. A replacement adapter can also exhaust memory; retain only the already completed previous pair and let finally release the private candidate.
                fail(request, RenderStatus.RESOURCE_LIMIT)
            } catch (failure: RepositoryFailure) {
                fail(request, when (failure.error.code) {
                    OperationErrorCode.RESOURCE_LIMIT -> RenderStatus.RESOURCE_LIMIT
                    OperationErrorCode.STORAGE_FAILED -> RenderStatus.STORAGE_FAILED
                    OperationErrorCode.INVALID_INPUT, OperationErrorCode.INTEGRITY_FAILED -> RenderStatus.INVALID_INPUT
                    OperationErrorCode.CANCELED -> RenderStatus.CANCELED
                    OperationErrorCode.PROVIDER_UNAVAILABLE, OperationErrorCode.UNSUPPORTED_VERSION -> RenderStatus.UNAVAILABLE
                    else -> RenderStatus.PROCESSING_FAILED
                }, failure.error.code == OperationErrorCode.UNSUPPORTED_VERSION &&
                    failure.error.safeMessageKey == STORED_CONVERSION_UNAVAILABLE)
            } catch (_: Exception) {
                // A broken adapter is not a user-visible exception message/path and must not erase a completed previous preview.
                fail(request, RenderStatus.PROCESSING_FAILED)
            } finally {
                try { display?.close() } finally { candidate?.close() }
                if (isCurrent(request) && !current.value.processing) onSettled?.invoke(request)
            }
        }
    }

    private fun isCurrent(request: RenderRequest) = !closed && request.generation == generation && current.value.request == request

    /** Restore only the exact Result that was current before a refused optional preview. Its owners never left this scheduler. */
    internal fun restoreResultAfterRefusal(refused: RenderRequest, retained: RenderRequest): Boolean {
        val snapshot = current.value
        val result = snapshot.preview ?: return false
        if (!isCurrent(refused) || snapshot.processing || snapshot.failure == null || snapshot.storedConversionUnavailable ||
            snapshot.view != EditorView.RESULT || !snapshot.previous || result.status != RenderStatus.OK || result.request != retained ||
            retained.generation >= refused.generation || retained.pageId != refused.pageId || retained.sourceId != refused.sourceId ||
            retained.recipeRevision != refused.recipeRevision || retained.recipe.geometry.source != refused.recipe.geometry.source) return false
        // Keep the generation high-water mark: restoring the proven request does not reauthorize any older job.
        current.value = PreviewState(retained, result, display = snapshot.display)
        return true
    }

    private fun fail(request: RenderRequest, status: RenderStatus, storedConversionUnavailable: Boolean = false) {
        if (!isCurrent(request)) return
        if (storedConversionUnavailable) unsupportedSource = request.sourceId to request.recipe.geometry.source
        current.value = current.value.copy(processing = false, failure = status,
            previous = current.value.preview != null, storedConversionUnavailable = storedConversionUnavailable)
    }

    /** Sizing can reject a quad before there is an OutputSpec. Cancel the obsolete job and keep only a previous image from this source; no request can prove readiness here. */
    internal fun rejectSizing(pageId: String, sourceId: String, source: SourceBinding, status: RenderStatus) {
        val unavailable = unsupportedSource == (sourceId to source)
        replace(PreviewState(failure = if (unavailable) RenderStatus.UNAVAILABLE else status, storedConversionUnavailable = unavailable),
            pageId, sourceId, source)
    }

    private fun replace(next: PreviewState, pageId: String, sourceId: String, source: SourceBinding) {
        val old = current.value
        val previous = old.preview?.takeIf {
            it.request.pageId == pageId && it.request.sourceId == sourceId &&
                it.request.sourcePixelHash == source.sourcePixelHash && it.request.recipe.geometry.source == source
        }
        // Invalidate publication before cancellation, including Main.immediate cancellation handlers.
        current.value = next.copy(preview = previous, previous = previous != null, display = old.display.takeIf { previous != null })
        work?.cancel()
        if (old.preview !== previous) release(old)
    }

    /** Detach draw state before releasing both owners. Pause is reversible but never resets generation, so late work cannot exploit request reuse after resume. */
    fun clear() {
        val previous = current.value
        val previousWork = work
        work = null
        current.value = PreviewState()
        previousWork?.cancel()
        release(previous)
    }

    private fun release(state: PreviewState) { try { state.display?.close() } finally { state.preview?.close() } }

    override fun close() {
        if (closed) return
        closed = true
        clear()
    }

    private companion object {
        const val STORED_CONVERSION_UNAVAILABLE = "source_conversion_unavailable"
    }
}
