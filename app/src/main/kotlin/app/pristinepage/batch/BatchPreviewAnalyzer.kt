package app.pristinepage.batch

import app.pristinepage.core.geometry.AtelierEdgeDetector
import app.pristinepage.core.geometry.AtelierCurveProposal
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.image.SampleGrid
import app.pristinepage.core.orientation.OrientationReason
import app.pristinepage.core.orientation.TextLineOrientation
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.editor.analyzeAtelierPreviewLuma
import app.pristinepage.image.decode.ImageAllocationBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * One detached analysis from the ordinary preview renderer.
 *
 * The preview is geometry-none and photometric-none, so the analyzer sees the EXIF-normalized source aspect without
 * applying any page recipe twice. The result's pixels are closed before returning; only normalized corners and scalar
 * evidence escape.
 */
internal data class NeuralProbe(val available: Boolean, val quad: QuadPx?)

/**
 * A provider-neutral proposal port. Corners are normalized source centers, not preview pixels; the production adapter
 * performs that conversion once. A future model can implement the same port without changing the processor.
 */
internal fun interface NeuralQuadProbe {
    suspend fun detect(image: RgbImage): NeuralProbe
}

internal data class BatchCurveAnalysis(
    val proposal: GeometryRecipe.ManualCurveFourSides? = null,
    val resourceLimited: Boolean = false,
)

internal fun analyzeBatchCurve(
    frame: GeometryRecipe.Perspective, image: RgbImage, budget: ImageAllocationBudget, checkpoint: () -> Unit,
): BatchCurveAnalysis {
    checkpoint()
    // The preview result already owns its RGB charge on this budget; this permit covers only the additional curve workspace.
    val permit = try { budget.reserve(AtelierCurveProposal.workspaceBytes()) }
    catch (failure: RepositoryFailure) {
        if (failure.error.code != OperationErrorCode.RESOURCE_LIMIT) throw failure
        return BatchCurveAnalysis(resourceLimited = true)
    }
    return permit.use {
        fun luma(x: Int, y: Int): Int =
            (77 * image.getUnsigned(x, y, 0) + 150 * image.getUnsigned(x, y, 1) + 29 * image.getUnsigned(x, y, 2) + 128) shr 8
        val proposal = try {
            analyzeAtelierPreviewLuma(PixelSize(image.width, image.height), frame.source.sourceSize, checkpoint, ::luma) { w, h, check, sample ->
                AtelierCurveProposal.detect(frame, w, h, check, sample)
            }
        } catch (_: IllegalArgumentException) {
            null
        }
        checkpoint()
        BatchCurveAnalysis(proposal)
    }
}

internal class BatchPreviewAnalyzer(
    private val render: suspend (EditablePage, RenderRequest) -> RenderResult,
    private val neural: NeuralQuadProbe? = null,
    private val osdAvailable: Boolean = false,
    private val curveBudget: ImageAllocationBudget? = null,
    private val guidedFrameBudget: ImageAllocationBudget? = null,
) : SourceAnalyzer {
    override suspend fun analyze(page: EditablePage, choices: AutomaticRecipe): SourceAnalysis? = analyze(page, choices, 0)

    override suspend fun analyzeRetainedOrientation(page: EditablePage, choices: AutomaticRecipe): SourceAnalysis? =
        analyze(page, choices.withGeometry(AutomaticGeometryChoice.WHOLE_IMAGE), page.recipe.geometry.outputQuarterTurns)

    private suspend fun analyze(page: EditablePage, choices: AutomaticRecipe, sampleTurns: Int): SourceAnalysis? {
        val source = page.recipe.geometry.source
        val base = Recipe(geometry = GeometryRecipe.None(source, outputQuarterTurns = sampleTurns))
        val output = try { GeometrySizing.output(base.geometry, RenderPurpose.PREVIEW, 1024) }
        catch (_: IllegalArgumentException) { return null }
        val request = RenderRequest(
            sourceId = page.sourceId.value,
            sourcePixelHash = source.sourcePixelHash,
            pageId = page.pageId.value,
            recipeRevision = page.recipeRevision,
            recipe = base,
            output = output,
            generation = 0,
            protectionMaskId = null,
            fallback = FallbackPolicy.FAIL,
        )
        val result = try { render(page, request) }
        catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) {
            if (failure.error.code == OperationErrorCode.CANCELED) {
                throw CancellationException("batch analysis canceled")
            }
            throw SourceAnalysisFailure(noteFor(failure.error.code), failure)
        }
        catch (failure: Exception) {
            throw SourceAnalysisFailure(BatchPageNote.PROCESSING_FAILED, failure)
        }
        if (result.status == RenderStatus.CANCELED) {
            result.close()
            throw CancellationException("batch analysis canceled")
        }
        if (result.status != RenderStatus.OK || result.image == null) {
            result.close()
            throw SourceAnalysisFailure(noteFor(result.status))
        }
        return result.use { rendered ->
            val image = rendered.image ?: return@use null
            if ((curveBudget != null || guidedFrameBudget != null) && (rendered.request != request ||
                    image.width != output.size.width || image.height != output.size.height)) {
                throw SourceAnalysisFailure(BatchPageNote.PROCESSING_FAILED)
            }
            // The result owns RGB. Text-line analysis may also hold a full grid, its paper crop, and the ink mask.
            val orientationWorkspace = if (choices.orientation == AutomaticOrientationChoice.EXIF_ONLY) 0L
                else ORIENTATION_SAMPLE_EDGE * ORIENTATION_SAMPLE_EDGE * 9L + 128 * 1024L
            val permit = try {
                guidedFrameBudget?.reserve(AtelierEdgeDetector.workspaceBytes() + GEOMETRY_SAMPLE_EDGE * GEOMETRY_SAMPLE_EDGE * 4L +
                    orientationWorkspace)
            } catch (failure: RepositoryFailure) {
                throw SourceAnalysisFailure(noteFor(failure.error.code), failure)
            }
            permit.use { withContext(Dispatchers.Default) { analyzePreview(page, choices, image) } }
        }
    }

    private suspend fun analyzePreview(page: EditablePage, choices: AutomaticRecipe, image: RgbImage): SourceAnalysis? {
        val context = currentCoroutineContext()
        val checkpoint = { context.ensureActive() }
        val wantsOutline = choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE
        val usesTextLines = choices.orientation != AutomaticOrientationChoice.EXIF_ONLY
        // The bounded paper cue is also useful for text-line analysis. Whole image never exposes it as output geometry.
        val paperCue = if (wantsOutline || usesTextLines) {
            val geometryGrid = SampleGrid.fromRgb(image, GEOMETRY_SAMPLE_EDGE, checkpoint) ?: return null
            detectQuad(geometryGrid, checkpoint)
        } else null
        val orientation = when (choices.orientation) {
            AutomaticOrientationChoice.EXIF_ONLY -> OrientationStep(0, true, null)
            AutomaticOrientationChoice.EXIF_THEN_TEXT_LINES,
            AutomaticOrientationChoice.OSD_IF_AVAILABLE -> {
                // Orientation needs the finer scale to distinguish individual line ends.
                val orientationGrid = SampleGrid.fromRgb(image, ORIENTATION_SAMPLE_EDGE, checkpoint) ?: return null
                val orientationView = paperCue?.let { orientationGrid.cropped(it) } ?: orientationGrid
                val evidence = TextLineOrientation.detect(orientationView, checkpoint)
                val resolved = evidence.confident && evidence.reason == OrientationReason.TEXT_LINES
                val note = when {
                    evidence.reason == OrientationReason.UPSIDE_DOWN -> BatchPageNote.ORIENTATION_UPSIDE_DOWN
                    !resolved -> BatchPageNote.ORIENTATION_AMBIGUOUS
                    choices.orientation == AutomaticOrientationChoice.OSD_IF_AVAILABLE && !osdAvailable -> BatchPageNote.OSD_UNAVAILABLE
                    else -> null
                }
                OrientationStep(evidence.turns, resolved, note)
            }
        }
        val probe = if (choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD) {
            try { neural?.detect(image) }
            catch (canceled: CancellationException) { throw canceled }
            catch (failure: Exception) { throw SourceAnalysisFailure(BatchPageNote.PROCESSING_FAILED, failure) }
        } else null
        val analysis = SourceAnalysis(
            turns = orientation.turns,
            orientationResolved = orientation.resolved,
            orientationNote = orientation.note,
            classicalQuad = paperCue.takeIf { wantsOutline },
            neuralQuad = probe?.quad,
            neuralUnavailable = choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD && probe?.available != true,
        )
        val budget = curveBudget ?: return analysis
        val frame = analysis.perspective(page.recipe.geometry.source, choices.geometry) ?: return analysis
        return analysis.copy(curve = analyzeBatchCurve(frame, image, budget, checkpoint))
    }

    private data class OrientationStep(val turns: Int, val resolved: Boolean, val note: BatchPageNote?)

    private fun noteFor(code: OperationErrorCode): BatchPageNote = when (code) {
        OperationErrorCode.RESOURCE_LIMIT -> BatchPageNote.RESOURCE_LIMIT
        OperationErrorCode.STORAGE_FAILED, OperationErrorCode.INTEGRITY_FAILED,
        OperationErrorCode.PERMISSION_LOST -> BatchPageNote.STORAGE_FAILED
        OperationErrorCode.SOURCE_UNAVAILABLE, OperationErrorCode.SESSION_EXPIRED -> BatchPageNote.SOURCE_UNAVAILABLE
        else -> BatchPageNote.PROCESSING_FAILED
    }

    private fun noteFor(status: RenderStatus): BatchPageNote = when (status) {
        RenderStatus.RESOURCE_LIMIT -> BatchPageNote.RESOURCE_LIMIT
        RenderStatus.STORAGE_FAILED -> BatchPageNote.STORAGE_FAILED
        else -> BatchPageNote.PROCESSING_FAILED
    }

    private fun detectQuad(grid: SampleGrid, checkpoint: () -> Unit): QuadPx? = try {
        AtelierEdgeDetector.detectRgb(grid.width, grid.height, checkpoint) { x, y -> grid.packedRgb(x, y) }
    } catch (canceled: CancellationException) {
        throw canceled
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private companion object {
        // The classical detector is bounded to 384; a larger sample would be silently refused by its own contract.
        const val GEOMETRY_SAMPLE_EDGE = 384
        // Enough rows per text line to compare the left and right line-end spreads without a full-resolution decode.
        const val ORIENTATION_SAMPLE_EDGE = 768
    }
}
