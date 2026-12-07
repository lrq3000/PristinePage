package app.pristinepage.batch

import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.TargetRule
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One page-level stage. OCR is queued after the single publish, not run inside this processor. */
internal enum class BatchStage { ORIENTATION, GEOMETRY, ILLUMINATION, OCR }

internal enum class BatchStageStatus { PENDING, RUNNING, DONE, DEGRADED, FAILED, SKIPPED, QUEUED }

/** Stable, app-owned note keys. They contain no source path, title or recognized text. */
internal enum class BatchPageNote {
    ORIENTATION_AMBIGUOUS,
    NEURAL_UNAVAILABLE,
    NEURAL_NO_PROPOSAL,
    NO_PAGE_BOUNDARY,
    GEOMETRY_FALLBACK,
    APPEARANCE_FALLBACK,
    SOURCE_UNAVAILABLE,
    CONFLICT,
    PROCESSING_FAILED,
    RESOURCE_LIMIT,
    STORAGE_FAILED,
    OCR_QUEUED,
    OCR_UNAVAILABLE,
    OSD_UNAVAILABLE,
}

internal data class BatchPageProgress(
    val pageId: PageId,
    val ordinal: Int,
    val stages: Map<BatchStage, BatchStageStatus> = BatchStage.entries.associateWith { BatchStageStatus.PENDING },
    val note: BatchPageNote? = null,
) {
    fun with(stage: BatchStage, status: BatchStageStatus, note: BatchPageNote? = this.note): BatchPageProgress =
        copy(stages = stages + (stage to status), note = note)

    /** OCR enrollment must not erase the reason an earlier stage degraded. */
    fun withOcr(status: BatchStageStatus, note: BatchPageNote): BatchPageProgress =
        copy(stages = stages + (BatchStage.OCR to status), note = this.note ?: note)
}

internal enum class BatchPageOutcome { SAVED, DEGRADED, FAILED }

internal data class BatchPageResult(
    val pageId: PageId,
    val ordinal: Int,
    val outcome: BatchPageOutcome,
    val recipeRevision: Long? = null,
    val note: BatchPageNote? = null,
)

/** Main-confined presentation snapshot. It owns no raster, page recipe or source reference. */
internal data class BatchRunState(val pages: List<BatchPageProgress>, val saving: Boolean = false) {
    fun update(progress: BatchPageProgress): BatchRunState =
        copy(pages = pages.map { if (it.pageId == progress.pageId) progress else it })
}

internal data class BatchRunResult(val pages: List<BatchPageResult>) {
    val savedPageIds: List<PageId> = pages.filter { it.outcome != BatchPageOutcome.FAILED }.map { it.pageId }
    val failedPageIds: List<PageId> = pages.filter { it.outcome == BatchPageOutcome.FAILED }.map { it.pageId }
}

/** Detached evidence from the preview raster. The analyzer owns and closes the source pixels before returning. */
internal data class SourceAnalysis(
    val turns: Int,
    val orientationConfident: Boolean,
    val orientationNote: BatchPageNote? = null,
    val classicalQuad: QuadPx? = null,
    val neuralQuad: QuadPx? = null,
    val neuralUnavailable: Boolean = false,
) {
    init { require(turns in 0..3) }
}

internal class SourceAnalysisFailure(val note: BatchPageNote, cause: Throwable? = null) : Exception(cause)

internal fun interface SourceAnalyzer {
    suspend fun analyze(page: EditablePage, choices: AutomaticRecipe): SourceAnalysis?
}

internal fun interface RecipeCheckpoint {
    suspend fun checkpoint(page: EditablePage, recipe: Recipe): SaveRecipeResult
}

/**
 * Best-effort per-page orchestration over the existing draft checkpoint.
 *
 * A page failure is a value, not an exception. Cancellation and process interruption still propagate. The fallback
 * ladder deliberately keeps the original and any earlier accepted page recipe intact; it only chooses a safer recipe
 * for the page currently being processed.
 */
internal class BatchAutoProcessor(
    private val pages: List<EditablePage>,
    private val choices: AutomaticRecipe,
    private val analyzer: SourceAnalyzer,
    private val checkpoint: RecipeCheckpoint,
    private val report: (BatchPageProgress) -> Unit = {},
) {
    suspend fun process(): BatchRunResult {
        val results = ArrayList<BatchPageResult>(pages.size)
        pages.forEachIndexed { index, page ->
            currentCoroutineContext().ensureActive()
            results += processPage(page, index + 1)
        }
        return BatchRunResult(results)
    }

    private suspend fun processPage(page: EditablePage, ordinal: Int): BatchPageResult {
        var progress = BatchPageProgress(page.pageId, ordinal)
        fun update(stage: BatchStage, status: BatchStageStatus, note: BatchPageNote? = progress.note) {
            progress = progress.with(stage, status, note)
            report(progress)
        }
        report(progress)

        update(BatchStage.ORIENTATION, BatchStageStatus.RUNNING)
        var analysisFailureNote = BatchPageNote.SOURCE_UNAVAILABLE
        val analysis = try {
            analyzer.analyze(page, choices)
        } catch (canceled: kotlinx.coroutines.CancellationException) {
            throw canceled
        } catch (failure: SourceAnalysisFailure) {
            analysisFailureNote = failure.note
            null
        } catch (_: Exception) {
            null
        }
        if (analysis == null) {
            update(BatchStage.ORIENTATION, BatchStageStatus.FAILED, analysisFailureNote)
            update(BatchStage.GEOMETRY, BatchStageStatus.SKIPPED, analysisFailureNote)
            update(BatchStage.ILLUMINATION, BatchStageStatus.SKIPPED, analysisFailureNote)
            update(BatchStage.OCR, BatchStageStatus.SKIPPED, analysisFailureNote)
            return BatchPageResult(page.pageId, ordinal, BatchPageOutcome.FAILED, note = analysisFailureNote)
        }
        var note = analysis.orientationNote
        val orientationDone = analysis.orientationConfident && analysis.orientationNote == null
        update(BatchStage.ORIENTATION,
            if (orientationDone) BatchStageStatus.DONE else BatchStageStatus.DEGRADED,
            note ?: if (!analysis.orientationConfident) BatchPageNote.ORIENTATION_AMBIGUOUS else null)
        if (!analysis.orientationConfident) {
            note = BatchPageNote.ORIENTATION_AMBIGUOUS
            update(BatchStage.ORIENTATION, BatchStageStatus.DEGRADED, note)
        }

        update(BatchStage.GEOMETRY, BatchStageStatus.RUNNING)
        val source = page.recipe.geometry.source
        val quad = if (choices.geometry == AutomaticGeometryChoice.WHOLE_IMAGE) null else when {
            choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD -> analysis.neuralQuad ?: analysis.classicalQuad
            else -> analysis.classicalQuad
        }
        if (choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD && analysis.neuralQuad == null) {
            note = if (analysis.neuralUnavailable) BatchPageNote.NEURAL_UNAVAILABLE
                else BatchPageNote.NEURAL_NO_PROPOSAL
        }
        val geometry = when {
            quad == null -> GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)
            else -> try {
                GeometryRecipe.Perspective(source, quad, targetRule = TargetRule.EdgeExtents, outputQuarterTurns = analysis.turns)
            } catch (_: IllegalArgumentException) {
                GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)
            }
        }
        if (geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE && note != BatchPageNote.NEURAL_UNAVAILABLE) {
            note = BatchPageNote.NO_PAGE_BOUNDARY
        }
        val neuralSubstitution = note == BatchPageNote.NEURAL_UNAVAILABLE || note == BatchPageNote.NEURAL_NO_PROPOSAL
        val geometryStatus = if (neuralSubstitution ||
            geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE)
            BatchStageStatus.DEGRADED else BatchStageStatus.DONE
        update(BatchStage.GEOMETRY, geometryStatus, note)
        if (geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE) {
            note = note ?: BatchPageNote.NO_PAGE_BOUNDARY
        }

        update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, note)
        val appearance = choices.appearance
        val full = Recipe(geometry = geometry, appearance = appearance.selected, denoise = appearance.denoise,
            detail = appearance.detail, binary = appearance.binary)
        var saved = attemptCheckpoint(page, full)
        var usedFallback = false
        var appearanceFallback = false
        var appearanceFallbackTried = false
        // A missing provider is not evidence that the detected frame is wrong. Keep the geometry when the first
        // failure is specifically a provider/version refusal and a classical appearance fallback is available.
        if (saved is SaveRecipeResult.Rejected && appearance.selected.needsFallback() && providerFailure(saved.error.code)) {
            val classical = appearance.fallback ?: AppearanceRecipe.NoneV1
            appearanceFallbackTried = true
            appearanceFallback = true
            usedFallback = true
            note = BatchPageNote.APPEARANCE_FALLBACK
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, note)
            saved = attemptCheckpoint(page, full.copy(appearance = classical))
        }
        if (saved is SaveRecipeResult.Rejected && geometry is GeometryRecipe.Perspective && fallbackEligible(saved.error.code)) {
            usedFallback = true
            // This attempt keeps the selected appearance; only a later appearance fallback should degrade that stage.
            appearanceFallback = false
            note = BatchPageNote.GEOMETRY_FALLBACK
            update(BatchStage.GEOMETRY, BatchStageStatus.DEGRADED, note)
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, note)
            saved = attemptCheckpoint(page, full.copy(geometry = GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)))
        }
        if (saved is SaveRecipeResult.Rejected && appearance.selected.needsFallback() && !appearanceFallbackTried && fallbackEligible(saved.error.code)) {
            val classical = appearance.fallback ?: AppearanceRecipe.NoneV1
            appearanceFallbackTried = true
            appearanceFallback = true
            usedFallback = true
            note = BatchPageNote.APPEARANCE_FALLBACK
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, note)
            saved = attemptCheckpoint(page, Recipe(
                geometry = GeometryRecipe.None(source, outputQuarterTurns = analysis.turns),
                appearance = classical,
                denoise = appearance.denoise,
                detail = appearance.detail,
                binary = appearance.binary,
            ))
        }
        if (saved is SaveRecipeResult.Rejected && fallbackEligible(saved.error.code)) {
            usedFallback = true
            appearanceFallback = true
            note = BatchPageNote.APPEARANCE_FALLBACK
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, note)
            saved = attemptCheckpoint(page, Recipe(geometry = GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)))
        }
        when (saved) {
            is SaveRecipeResult.Saved -> {
                val degraded = usedFallback || analysis.orientationNote != null || analysis.neuralUnavailable ||
                    note == BatchPageNote.NEURAL_UNAVAILABLE || note == BatchPageNote.NEURAL_NO_PROPOSAL ||
                    !analysis.orientationConfident ||
                    geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE
                // Orientation or geometry degradation does not mean the selected color/light method failed.
                update(BatchStage.ILLUMINATION, if (appearanceFallback) BatchStageStatus.DEGRADED else BatchStageStatus.DONE, note)
                update(BatchStage.OCR, BatchStageStatus.PENDING, note)
                return BatchPageResult(page.pageId, ordinal,
                    if (degraded) BatchPageOutcome.DEGRADED else BatchPageOutcome.SAVED, saved.recipeRevision, note)
            }
            is SaveRecipeResult.Conflict -> {
                update(BatchStage.ILLUMINATION, BatchStageStatus.FAILED, BatchPageNote.CONFLICT)
                update(BatchStage.OCR, BatchStageStatus.SKIPPED, BatchPageNote.CONFLICT)
                return BatchPageResult(page.pageId, ordinal, BatchPageOutcome.FAILED, note = BatchPageNote.CONFLICT)
            }
            is SaveRecipeResult.Rejected -> {
                val failure = when (saved.error.code) {
                    OperationErrorCode.RESOURCE_LIMIT -> BatchPageNote.RESOURCE_LIMIT
                    OperationErrorCode.STORAGE_FAILED, OperationErrorCode.INTEGRITY_FAILED,
                    OperationErrorCode.PERMISSION_LOST, OperationErrorCode.SOURCE_UNAVAILABLE,
                    OperationErrorCode.SESSION_EXPIRED -> BatchPageNote.STORAGE_FAILED
                    else -> BatchPageNote.PROCESSING_FAILED
                }
                update(BatchStage.ILLUMINATION, BatchStageStatus.FAILED, failure)
                update(BatchStage.OCR, BatchStageStatus.SKIPPED, failure)
                return BatchPageResult(page.pageId, ordinal, BatchPageOutcome.FAILED, note = failure)
            }
        }
        error("Unreachable save result")
    }

    /**
     * A per-page repository exception is converted into that page's refusal so later pages still get their chance.
     * Cancellation is not a page failure and must remain cancellation.
     */
    private suspend fun attemptCheckpoint(page: EditablePage, recipe: Recipe): SaveRecipeResult {
        val result = try {
            checkpoint.checkpoint(page, recipe)
        } catch (canceled: kotlinx.coroutines.CancellationException) {
            throw canceled
        } catch (failure: RepositoryFailure) {
            SaveRecipeResult.Rejected(failure.error)
        } catch (_: Exception) {
            SaveRecipeResult.Rejected(OperationError(OperationErrorCode.PROCESSING_FAILED, false, "batch_checkpoint_failed", page.pageId.value))
        }
        if (result is SaveRecipeResult.Rejected && result.error.code == OperationErrorCode.CANCELED) {
            throw kotlinx.coroutines.CancellationException("batch page canceled")
        }
        return result
    }

    private fun providerFailure(code: OperationErrorCode): Boolean =
        code == OperationErrorCode.PROVIDER_UNAVAILABLE || code == OperationErrorCode.UNSUPPORTED_VERSION

    /** Only an attempted method or map failure may degrade to a safer recipe. Resource/storage/cancel are not retried. */
    private fun fallbackEligible(code: OperationErrorCode): Boolean = code in setOf(
        OperationErrorCode.INVALID_MAP,
        OperationErrorCode.PROCESSING_FAILED,
        OperationErrorCode.PROVIDER_UNAVAILABLE,
        OperationErrorCode.UNSUPPORTED_VERSION,
    )

    private fun AppearanceRecipe.needsFallback(): Boolean = when (this) {
        AppearanceRecipe.NoneV1,
        is AppearanceRecipe.PaperGainV1,
        is AppearanceRecipe.NaturalLV1,
        is AppearanceRecipe.DocumentColorV1,
        is AppearanceRecipe.PaperShadowV1,
        is AppearanceRecipe.ColorBoostV1 -> false
        // Any future provider-backed or gated family is treated as fallback-eligible without naming that provider here.
        else -> true
    }
}
