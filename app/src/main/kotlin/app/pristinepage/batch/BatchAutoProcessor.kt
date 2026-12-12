package app.pristinepage.batch

import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticAppearance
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
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorLooks
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One page-level stage. OCR is queued after the single publish, not run inside this processor. */
internal enum class BatchStage { ORIENTATION, GEOMETRY, ILLUMINATION, OCR }

internal enum class BatchStageStatus { PENDING, RUNNING, DONE, DEGRADED, UNRESOLVED, REFUSED, FAILED, SKIPPED, QUEUED }

/** Stable, app-owned note keys. They contain no source path, title or recognized text. */
internal enum class BatchPageNote {
    ORIENTATION_AMBIGUOUS,
    ORIENTATION_UPSIDE_DOWN,
    NEURAL_UNAVAILABLE,
    NEURAL_NO_PROPOSAL,
    OUTLINE_CLASSICAL_FALLBACK,
    OUTLINE_WHOLE_IMAGE_FALLBACK,
    NO_PAGE_BOUNDARY,
    GEOMETRY_FALLBACK,
    APPEARANCE_FALLBACK,
    NO_ENHANCEMENT_FALLBACK,
    SOURCE_UNAVAILABLE,
    CONFLICT,
    PROCESSING_FAILED,
    RESOURCE_LIMIT,
    STORAGE_FAILED,
    OCR_QUEUED,
    OCR_UNAVAILABLE,
    OCR_NEEDS_REVIEW,
    OSD_UNAVAILABLE,
}

internal data class BatchPageProgress(
    val pageId: PageId,
    val ordinal: Int,
    val stages: Map<BatchStage, BatchStageStatus> = BatchStage.entries.associateWith { BatchStageStatus.PENDING },
    val note: BatchPageNote? = null,
    val fallbackNotes: Set<BatchPageNote> = emptySet(),
) {
    fun with(stage: BatchStage, status: BatchStageStatus, note: BatchPageNote? = this.note): BatchPageProgress =
        copy(stages = stages + (stage to status), note = note)

    /** OCR enrollment must not erase the reason an earlier stage degraded. */
    fun withOcr(status: BatchStageStatus, note: BatchPageNote): BatchPageProgress =
        copy(stages = stages + (BatchStage.OCR to status), note = this.note ?: note)
}

internal enum class BatchPageOutcome { SAVED, DEGRADED, NEEDS_REVIEW, FAILED }

internal data class BatchPageResult(
    val pageId: PageId,
    val ordinal: Int,
    val outcome: BatchPageOutcome,
    val recipeRevision: Long? = null,
    val note: BatchPageNote? = null,
    /** The page was saved, but its orientation is not proven and it must not be enrolled for text recognition. */
    val orientationNeedsReview: Boolean = false,
)

/** Main-confined presentation snapshot. It owns no raster, page recipe or source reference. */
internal data class BatchRunState(val pages: List<BatchPageProgress>, val saving: Boolean = false) {
    fun update(progress: BatchPageProgress): BatchRunState =
        copy(pages = pages.map { if (it.pageId == progress.pageId) progress else it })
}

internal data class BatchRunResult(val pages: List<BatchPageResult>) {
    val savedPageIds: List<PageId> = pages.filter { it.outcome != BatchPageOutcome.FAILED }.map { it.pageId }
    val failedPageIds: List<PageId> = pages.filter { it.outcome == BatchPageOutcome.FAILED }.map { it.pageId }
    /** Saved pages whose orientation is unresolved. They must not be enrolled for recognition as if the result were trusted. */
    val ocrRefusedPageIds: List<PageId> = pages
        .filter { it.outcome != BatchPageOutcome.FAILED && it.orientationNeedsReview }
        .map { it.pageId }
    val ocrEligiblePageIds: List<PageId> = pages
        .filter { it.outcome != BatchPageOutcome.FAILED && !it.orientationNeedsReview }
        .map { it.pageId }
}

/** Detached evidence from the preview raster. The analyzer owns and closes the source pixels before returning. */
internal data class SourceAnalysis(
    val turns: Int,
    /** True only when the orientation stage has evidence strong enough to avoid a review flag. */
    val orientationResolved: Boolean,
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
    private val correctionMethod: EditorLookCard? = null,
    private val outlineMethod: OutlineMethod? = null,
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
        val orientationResolved = analysis.orientationResolved
        val orientationNote = analysis.orientationNote
            ?: if (!orientationResolved) BatchPageNote.ORIENTATION_AMBIGUOUS else null
        // The orientation note is the primary page note. Geometry and appearance notes must not hide a page that still
        // needs its orientation reviewed; those stages show their own status independently.
        val pageNote = orientationNote
        update(BatchStage.ORIENTATION,
            when {
                !orientationResolved -> BatchStageStatus.UNRESOLVED
                orientationNote != null -> BatchStageStatus.DEGRADED
                else -> BatchStageStatus.DONE
            }, orientationNote)

        update(BatchStage.GEOMETRY, BatchStageStatus.RUNNING, pageNote)
        val source = page.recipe.geometry.source
        val quad = if (choices.geometry == AutomaticGeometryChoice.WHOLE_IMAGE) null else when {
            choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD -> analysis.neuralQuad ?: analysis.classicalQuad
            else -> analysis.classicalQuad
        }
        var geometryNote: BatchPageNote? = null
        if (choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD && analysis.neuralQuad == null) {
            geometryNote = if (analysis.neuralUnavailable) BatchPageNote.NEURAL_UNAVAILABLE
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
        if (geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE &&
            geometryNote != BatchPageNote.NEURAL_UNAVAILABLE) {
            geometryNote = BatchPageNote.NO_PAGE_BOUNDARY
        }
        val neuralSubstitution = geometryNote == BatchPageNote.NEURAL_UNAVAILABLE ||
            geometryNote == BatchPageNote.NEURAL_NO_PROPOSAL
        val geometryStatus = if (neuralSubstitution ||
            geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE)
            BatchStageStatus.DEGRADED else BatchStageStatus.DONE
        update(BatchStage.GEOMETRY, geometryStatus, pageNote ?: geometryNote)
        if (geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE) {
            geometryNote = geometryNote ?: BatchPageNote.NO_PAGE_BOUNDARY
        }

        var appearanceNote: BatchPageNote? = null
        fun displayNote(): BatchPageNote? = pageNote ?: geometryNote ?: appearanceNote
        update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, displayNote())
        val appearance = correctionMethod?.let { method ->
            // Start on this page with no finishing controls. The two editor strengths name one remembered method.
            val canonical = if (method.neural) EditorLookCard.NEURAL_MEDIUM else method
            val preset = EditorLooks.select(Recipe(geometry = geometry), canonical.id)
            AutomaticAppearance(preset.appearance, denoise = preset.denoise, detail = preset.detail, binary = preset.binary)
        } ?: choices.appearance
        val enhancementFallback = if (correctionMethod == null) BatchPageNote.APPEARANCE_FALLBACK
            else BatchPageNote.NO_ENHANCEMENT_FALLBACK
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
            appearanceNote = enhancementFallback
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, displayNote())
            saved = attemptCheckpoint(page, full.copy(appearance = classical))
        }
        if (saved is SaveRecipeResult.Rejected && geometry is GeometryRecipe.Perspective && fallbackEligible(saved.error.code)) {
            usedFallback = true
            // This attempt keeps the selected appearance; only a later appearance fallback should degrade that stage.
            appearanceFallback = false
            geometryNote = BatchPageNote.GEOMETRY_FALLBACK
            update(BatchStage.GEOMETRY, BatchStageStatus.DEGRADED, pageNote ?: geometryNote)
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, displayNote())
            saved = attemptCheckpoint(page, full.copy(geometry = GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)))
        }
        if (saved is SaveRecipeResult.Rejected && appearance.selected.needsFallback() && !appearanceFallbackTried && fallbackEligible(saved.error.code)) {
            val classical = appearance.fallback ?: AppearanceRecipe.NoneV1
            appearanceFallbackTried = true
            appearanceFallback = true
            usedFallback = true
            appearanceNote = enhancementFallback
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, displayNote())
            saved = attemptCheckpoint(page, Recipe(
                geometry = GeometryRecipe.None(source, outputQuarterTurns = analysis.turns),
                appearance = classical,
                denoise = appearance.denoise,
                detail = appearance.detail,
                binary = appearance.binary,
            ))
        }
        if (saved is SaveRecipeResult.Rejected && correctionMethod != EditorLookCard.NONE && fallbackEligible(saved.error.code)) {
            usedFallback = true
            appearanceFallback = true
            appearanceNote = enhancementFallback
            update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, displayNote())
            saved = attemptCheckpoint(page, Recipe(geometry = GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)))
        }
        when (saved) {
            is SaveRecipeResult.Saved -> {
                val degraded = usedFallback || orientationNote != null || analysis.neuralUnavailable ||
                    geometryNote == BatchPageNote.NEURAL_UNAVAILABLE || geometryNote == BatchPageNote.NEURAL_NO_PROPOSAL ||
                    geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE
                val outcome = when {
                    !orientationResolved -> BatchPageOutcome.NEEDS_REVIEW
                    degraded -> BatchPageOutcome.DEGRADED
                    else -> BatchPageOutcome.SAVED
                }
                val outlineFallback = if (outlineMethod == null || geometryNote == null) null else when (geometryNote) {
                    BatchPageNote.NEURAL_UNAVAILABLE, BatchPageNote.NEURAL_NO_PROPOSAL ->
                        if (geometry is GeometryRecipe.Perspective) BatchPageNote.OUTLINE_CLASSICAL_FALLBACK
                        else BatchPageNote.OUTLINE_WHOLE_IMAGE_FALLBACK
                    BatchPageNote.NO_PAGE_BOUNDARY, BatchPageNote.GEOMETRY_FALLBACK -> geometryNote
                    else -> null
                }
                progress = progress.copy(fallbackNotes = setOfNotNull(outlineFallback,
                    appearanceNote.takeIf { appearanceFallback && it == BatchPageNote.NO_ENHANCEMENT_FALLBACK }))
                // Orientation or geometry degradation does not mean the selected color/light method failed.
                update(BatchStage.ILLUMINATION, if (appearanceFallback) BatchStageStatus.DEGRADED else BatchStageStatus.DONE, displayNote())
                // Pre-publish, no OCR decision is durable yet. A resolved page is waiting for its post-publish
                // enrollment; an unresolved page is waiting for the atomic review marker plus the publish. The
                // ViewModel marks Refused only after saveDefaultAtelier returned the durable marker.
                update(BatchStage.OCR, BatchStageStatus.PENDING, displayNote())
                return BatchPageResult(page.pageId, ordinal, outcome, saved.recipeRevision, displayNote(),
                    orientationNeedsReview = !orientationResolved)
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
