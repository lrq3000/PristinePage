package app.pristinepage.batch

import app.pristinepage.core.geometry.AtelierEdgeDetector
import app.pristinepage.core.geometry.GeometrySizing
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

/**
 * One detached analysis from the ordinary preview renderer.
 *
 * The preview is geometry-none and photometric-none, so the analyzer sees the EXIF-normalized source aspect without
 * applying any page recipe twice. The result's pixels are closed before returning; only normalized corners and scalar
 * evidence escape.
 */
internal class BatchPreviewAnalyzer(
    private val render: suspend (EditablePage, RenderRequest) -> RenderResult,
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
        catch (_: Exception) { return null }
        if (result.status != RenderStatus.OK || result.image == null) {
            result.close()
            return null
        }
        return result.use { rendered ->
            val image = rendered.image ?: return@use null
            val grid = SampleGrid.fromRgb(image, SAMPLE_EDGE) ?: return@use null
            val orientation = when (choices.orientation) {
                AutomaticOrientationChoice.EXIF_ONLY -> OrientationStep(0, true, null)
                AutomaticOrientationChoice.EXIF_THEN_TEXT_LINES,
                AutomaticOrientationChoice.OSD_IF_AVAILABLE -> {
                    val evidence = TextLineOrientation.detect(grid)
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
            val quad = detectQuad(grid)
            SourceAnalysis(
                turns = orientation.turns,
                orientationConfident = orientation.confident,
                orientationNote = orientation.note,
                classicalQuad = quad,
                neuralQuad = null,
                neuralUnavailable = choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD,
            )
        }
    }

    private data class OrientationStep(val turns: Int, val confident: Boolean, val note: BatchPageNote?)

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
