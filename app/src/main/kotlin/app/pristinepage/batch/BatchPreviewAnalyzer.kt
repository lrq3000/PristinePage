package app.pristinepage.batch

import app.pristinepage.core.geometry.AtelierEdgeDetector
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.image.SampleGrid
import app.pristinepage.core.orientation.OrientationReason
import app.pristinepage.core.orientation.TextLineOrientation
import app.pristinepage.core.pipeline.FallbackPolicy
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

internal class BatchPreviewAnalyzer(
    private val render: suspend (EditablePage, RenderRequest) -> RenderResult,
    private val neural: NeuralQuadProbe? = null,
    private val osdAvailable: Boolean = false,
) : SourceAnalyzer {
    override suspend fun analyze(page: EditablePage, choices: AutomaticRecipe): SourceAnalysis? {
        val source = page.recipe.geometry.source
        val base = Recipe(geometry = GeometryRecipe.None(source))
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
        catch (canceled: kotlinx.coroutines.CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) {
            if (failure.error.code == OperationErrorCode.CANCELED) {
                throw kotlinx.coroutines.CancellationException("batch analysis canceled")
            }
            throw SourceAnalysisFailure(noteFor(failure.error.code), failure)
        }
        catch (failure: Exception) {
            throw SourceAnalysisFailure(BatchPageNote.PROCESSING_FAILED, failure)
        }
        if (result.status == RenderStatus.CANCELED) {
            result.close()
            throw kotlinx.coroutines.CancellationException("batch analysis canceled")
        }
        if (result.status != RenderStatus.OK || result.image == null) {
            result.close()
            throw SourceAnalysisFailure(noteFor(result.status))
        }
        return result.use { rendered ->
            val image = rendered.image ?: return@use null
            val grid = SampleGrid.fromRgb(image, SAMPLE_EDGE) ?: return@use null
            // Detect the page first so orientation sees the paper interior, not a large dark table surround.
            val detectedQuad = detectQuad(grid)
            val orientationGrid = detectedQuad?.let { grid.cropped(it) } ?: grid
            val orientation = when (choices.orientation) {
                AutomaticOrientationChoice.EXIF_ONLY -> OrientationStep(0, true, null)
                AutomaticOrientationChoice.EXIF_THEN_TEXT_LINES,
                AutomaticOrientationChoice.OSD_IF_AVAILABLE -> {
                    val evidence = TextLineOrientation.detect(orientationGrid)
                    val note = when {
                        choices.orientation == AutomaticOrientationChoice.OSD_IF_AVAILABLE && !osdAvailable -> BatchPageNote.OSD_UNAVAILABLE
                        evidence.reason == OrientationReason.AMBIGUOUS ||
                            evidence.reason == OrientationReason.NO_TEXT ||
                            evidence.reason == OrientationReason.VERTICAL_TEXT -> BatchPageNote.ORIENTATION_AMBIGUOUS
                        else -> null
                    }
                    OrientationStep(evidence.turns, evidence.confident, note)
                }
            }
            val quad = if (choices.geometry == AutomaticGeometryChoice.WHOLE_IMAGE) null else detectedQuad
            val probe = if (choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD) {
                try { neural?.detect(image) }
                catch (canceled: kotlinx.coroutines.CancellationException) { throw canceled }
                catch (failure: Exception) { throw SourceAnalysisFailure(BatchPageNote.PROCESSING_FAILED, failure) }
            } else null
            SourceAnalysis(
                turns = orientation.turns,
                orientationConfident = orientation.confident,
                orientationNote = orientation.note,
                classicalQuad = quad,
                neuralQuad = probe?.quad,
                neuralUnavailable = choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD && probe?.available != true,
            )
        }
    }

    private data class OrientationStep(val turns: Int, val confident: Boolean, val note: BatchPageNote?)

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

    private fun detectQuad(grid: SampleGrid): QuadPx? = try {
        AtelierEdgeDetector.detectRgb(grid.width, grid.height) { x, y -> grid.packedRgb(x, y) }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private companion object {
        // The classical detector is bounded to 384; a larger sample would be silently refused by its own contract.
        const val SAMPLE_EDGE = 384
    }
}
