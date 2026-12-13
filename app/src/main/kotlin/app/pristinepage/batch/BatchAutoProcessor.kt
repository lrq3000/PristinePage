package app.pristinepage.batch

import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticAppearance
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.SourceBinding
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
    SHAPE_NO_FRAME,
    SHAPE_NO_PROPOSAL,
    SHAPE_RESOURCE_LIMIT,
    SHAPE_RENDER_REFUSED,
    SHAPE_EDITED_PAGE_RETAINED,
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

internal enum class BatchPageOutcome { SAVED, DEGRADED, NEEDS_REVIEW, RETAINED, FAILED }

internal data class BatchPageResult(
    val pageId: PageId,
    val ordinal: Int,
    val outcome: BatchPageOutcome,
    val recipeRevision: Long? = null,
    val note: BatchPageNote? = null,
    /** The orientation check explicitly left this page unresolved, even if a later stage could not checkpoint. */
    val orientationNeedsReview: Boolean = false,
    val completionNotes: Set<BatchPageNote> = emptySet(),
)

/** Main-confined presentation snapshot. It owns no raster, page recipe or source reference. */
internal data class BatchRunState(val pages: List<BatchPageProgress>, val saving: Boolean = false) {
    fun update(progress: BatchPageProgress): BatchRunState =
        copy(pages = pages.map { if (it.pageId == progress.pageId) progress else it })
}

internal data class BatchRunResult(val pages: List<BatchPageResult>) {
    val savedPageIds: List<PageId> = pages.filter { it.recipeRevision != null }.map { it.pageId }
    val failedPageIds: List<PageId> = pages.filter { it.outcome == BatchPageOutcome.FAILED }.map { it.pageId }
    /** Publish the review stop with the retained recipe when a later failure left the page unedited. */
    val ocrRefusedPageIds: List<PageId> = pages.filter { it.orientationNeedsReview }.map { it.pageId }
    val ocrEligiblePageIds: List<PageId> = pages
        .filter { it.recipeRevision != null && !it.orientationNeedsReview }
        .map { it.pageId }
    val completionNotes: Set<BatchPageNote> = pages.flatMap { it.completionNotes }.toSet()

    fun publishedOcrPages(savedPages: List<PageId>, savedIdFor: (PageId) -> PageId?): Pair<List<PageId>, List<PageId>> {
        val published = savedPages.toSet()
        val refused = ocrRefusedPageIds.mapNotNull(savedIdFor).filter { it in published }.toSet()
        val eligible = ocrEligiblePageIds.mapNotNull(savedIdFor).filter { it in published && it !in refused }
        return eligible to refused.toList()
    }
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
    val curve: BatchCurveAnalysis? = null,
) {
    init { require(turns in 0..3) }

    fun perspective(source: SourceBinding, method: AutomaticGeometryChoice): GeometryRecipe.Perspective? {
        val quad = when (method) {
            AutomaticGeometryChoice.WHOLE_IMAGE -> null
            AutomaticGeometryChoice.NEURAL_DOC_QUAD -> neuralQuad ?: classicalQuad
            AutomaticGeometryChoice.CLASSICAL_EDGES -> classicalQuad
        } ?: return null
        return try { GeometryRecipe.Perspective(source, quad, targetRule = TargetRule.EdgeExtents, outputQuarterTurns = turns) }
        catch (_: IllegalArgumentException) { null }
    }
}

internal class SourceAnalysisFailure(val note: BatchPageNote, cause: Throwable? = null) : Exception(cause)

internal fun interface SourceAnalyzer {
    suspend fun analyze(page: EditablePage, choices: AutomaticRecipe): SourceAnalysis?

    suspend fun analyzeRetainedOrientation(page: EditablePage, choices: AutomaticRecipe): SourceAnalysis? =
        analyze(page, choices.withGeometry(AutomaticGeometryChoice.WHOLE_IMAGE))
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
    private val shapeMethod: ShapeMethod = ShapeMethod.PERSPECTIVE,
    private val reviewRetainedOrientation: Boolean = true,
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

        val source = page.recipe.geometry.source
        val tryCurve = shapeMethod == ShapeMethod.CLASSICAL_CURVE
        // Only the ingest baseline is fresh. On Default, repeat the read-only text check before publishing a retained recipe: its checkpoint did not persist the previous OCR refusal.
        val retained = tryCurve && (page.recipeRevision != 1L || page.recipe != Recipe(geometry = GeometryRecipe.None(source)))
        val retainedNote = BatchPageNote.SHAPE_EDITED_PAGE_RETAINED
        if (retained && (!reviewRetainedOrientation || choices.orientation == AutomaticOrientationChoice.EXIF_ONLY)) {
            for (stage in BatchStage.entries) update(stage, BatchStageStatus.SKIPPED, retainedNote)
            return BatchPageResult(page.pageId, ordinal, BatchPageOutcome.RETAINED, note = retainedNote, completionNotes = setOf(retainedNote))
        }

        update(BatchStage.ORIENTATION, BatchStageStatus.RUNNING)
        var analysisFailureNote = BatchPageNote.SOURCE_UNAVAILABLE
        val analysis = try {
            if (retained) analyzer.analyzeRetainedOrientation(page, choices) else analyzer.analyze(page, choices)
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
            if (retained) {
                // A failed check is not an orientation result. Keep the draft private rather than let backfill bypass a possible review stop.
                val code = when (analysisFailureNote) {
                    BatchPageNote.RESOURCE_LIMIT -> OperationErrorCode.RESOURCE_LIMIT
                    BatchPageNote.STORAGE_FAILED -> OperationErrorCode.STORAGE_FAILED
                    BatchPageNote.SOURCE_UNAVAILABLE -> OperationErrorCode.SOURCE_UNAVAILABLE
                    else -> OperationErrorCode.PROCESSING_FAILED
                }
                throw RepositoryFailure(OperationError(code, true, "batch_processing_failed", page.pageId.value))
            }
            return BatchPageResult(page.pageId, ordinal, BatchPageOutcome.FAILED, note = analysisFailureNote,
                completionNotes = setOf(analysisFailureNote))
        }
        if (retained) {
            // Evidence was sampled with the retained turn already applied. A suggestion to turn further is not confirmation.
            val needsReview = !analysis.orientationResolved || analysis.turns != 0
            val note = if (needsReview) BatchPageNote.OCR_NEEDS_REVIEW else analysis.orientationNote ?: retainedNote
            update(BatchStage.ORIENTATION, when {
                needsReview -> BatchStageStatus.UNRESOLVED
                analysis.orientationNote != null -> BatchStageStatus.DEGRADED
                else -> BatchStageStatus.DONE
            }, note)
            update(BatchStage.GEOMETRY, BatchStageStatus.SKIPPED)
            update(BatchStage.ILLUMINATION, BatchStageStatus.SKIPPED)
            update(BatchStage.OCR, if (needsReview) BatchStageStatus.PENDING else BatchStageStatus.SKIPPED)
            return BatchPageResult(page.pageId, ordinal, BatchPageOutcome.RETAINED, note = note,
                orientationNeedsReview = needsReview,
                completionNotes = setOfNotNull(retainedNote, BatchPageNote.OCR_NEEDS_REVIEW.takeIf { needsReview }))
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
        val geometry = analysis.perspective(source, choices.geometry)
            ?: GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)
        val curve = if (tryCurve && geometry is GeometryRecipe.Perspective) analysis.curve?.proposal?.takeIf {
            !it.straight && it.source == geometry.source && it.quad == geometry.quad &&
                it.targetRule == geometry.targetRule && it.outputQuarterTurns == geometry.outputQuarterTurns
        } else null
        var shapeNote = when {
            !tryCurve || curve != null -> null
            geometry is GeometryRecipe.None -> BatchPageNote.SHAPE_NO_FRAME
            analysis.curve?.resourceLimited == true -> BatchPageNote.SHAPE_RESOURCE_LIMIT
            else -> BatchPageNote.SHAPE_NO_PROPOSAL
        }
        var geometryNote: BatchPageNote? = null
        if (choices.geometry == AutomaticGeometryChoice.NEURAL_DOC_QUAD && analysis.neuralQuad == null) {
            geometryNote = if (analysis.neuralUnavailable) BatchPageNote.NEURAL_UNAVAILABLE
                else BatchPageNote.NEURAL_NO_PROPOSAL
        }
        if (geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE &&
            geometryNote != BatchPageNote.NEURAL_UNAVAILABLE) {
            geometryNote = BatchPageNote.NO_PAGE_BOUNDARY
        }
        val neuralSubstitution = geometryNote == BatchPageNote.NEURAL_UNAVAILABLE ||
            geometryNote == BatchPageNote.NEURAL_NO_PROPOSAL
        val geometryStatus = if (shapeNote != null || neuralSubstitution ||
            geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE)
            BatchStageStatus.DEGRADED else BatchStageStatus.DONE
        update(BatchStage.GEOMETRY, geometryStatus, pageNote ?: geometryNote ?: shapeNote)
        if (geometry is GeometryRecipe.None && choices.geometry != AutomaticGeometryChoice.WHOLE_IMAGE) {
            geometryNote = geometryNote ?: BatchPageNote.NO_PAGE_BOUNDARY
        }

        var appearanceNote: BatchPageNote? = null
        fun displayNote(): BatchPageNote? = pageNote ?: geometryNote ?: shapeNote ?: appearanceNote
        update(BatchStage.ILLUMINATION, BatchStageStatus.RUNNING, displayNote())
        val appearance = correctionMethod?.let { method ->
            // Start on this page with no finishing controls. The two editor strengths name one remembered method.
            val canonical = if (method.neural) EditorLookCard.NEURAL_MEDIUM else method
            val preset = EditorLooks.select(Recipe(geometry = geometry), canonical.id)
            AutomaticAppearance(preset.appearance, denoise = preset.denoise, detail = preset.detail, binary = preset.binary)
        } ?: choices.appearance
        val full = Recipe(geometry = geometry, appearance = appearance.selected, denoise = appearance.denoise,
            detail = appearance.detail, binary = appearance.binary)
        val first = if (curve != null) full.copy(geometry = curve) else full
        var attempted = first
        currentCoroutineContext().ensureActive()
        var saved = attemptCheckpoint(page, attempted)
        val curveRejection = (saved as? SaveRecipeResult.Rejected)?.error?.takeIf { curve != null }
        // The admitted curve/perspective are classical. A provider refusal during the checked render can also come from Correction after preflight succeeded.
        val tryCorrectionOnCurve = curveRejection?.isAppearancePreflightRefusal() == true ||
            (curveRejection?.code == OperationErrorCode.PROVIDER_UNAVAILABLE &&
                curveRejection.safeMessageKey == "draft_render_failed" && full.appearance is AppearanceRecipe.ProviderAppearanceV1)
        if (curveRejection != null && !tryCorrectionOnCurve &&
            (curveRejection.canTryBatchFallback() || curveRejection.isGeometryPreflightRefusal())) {
            // Before the ordinary outline/Correction alternatives, try the exact pre-Shape frame with unchanged Correction.
            currentCoroutineContext().ensureActive()
            attempted = full
            saved = attemptCheckpoint(page, attempted)
        }
        if (saved is SaveRecipeResult.Rejected && saved.error.canTryBatchFallback()) {
            val wholeImage = GeometryRecipe.None(source, outputQuarterTurns = analysis.turns)
            val withoutFrame = full.copy(geometry = wholeImage)
            val noEnhancement = Recipe(geometry = geometry)
            val otherCorrection = if (correctionMethod == null && appearance.selected.needsFallback()) {
                val classical = appearance.fallback?.takeUnless { it.needsFallback() } ?: AppearanceRecipe.NoneV1
                full.copy(appearance = classical)
            } else noEnhancement
            // Try independent substitutions before dropping both. A coarse processing refusal does not establish
            // which stage failed. Prefer the detected frame in that case, and report only what actually checkpoints.
            val singleChanges = if (saved.error.code == OperationErrorCode.INVALID_MAP) {
                listOf(withoutFrame, otherCorrection)
            } else listOf(otherCorrection, withoutFrame)
            // Legacy preferences may supply a second correction. If it also refuses, still give the framed
            // No enhancement recipe a chance before removing the outline.
            val curvedCorrection = if (tryCorrectionOnCurve && curve != null) {
                listOf(otherCorrection.copy(geometry = curve), noEnhancement.copy(geometry = curve))
            } else emptyList()
            val alternatives = (curvedCorrection + singleChanges + noEnhancement +
                listOf(otherCorrection.copy(geometry = wholeImage), noEnhancement.copy(geometry = wholeImage))).distinct()
            var refusedGeometry: GeometryRecipe? = null
            var refusedAppearance: AppearanceRecipe? = null
            for (candidate in alternatives) {
                val refusal = (saved as? SaveRecipeResult.Rejected)?.error ?: break
                val curvedAdmissionRefusal = attempted.geometry == curve && refusal.isGeometryPreflightRefusal()
                if (!refusal.canTryBatchFallback() && !curvedAdmissionRefusal) break
                // These specific preflight refusals are independent of the other half of the recipe.
                if (refusal.safeMessageKey == "draft_render_size_invalid" || curvedAdmissionRefusal) refusedGeometry = attempted.geometry
                if (refusal.isAppearancePreflightRefusal()) refusedAppearance = attempted.appearance
                if (candidate == full || candidate == first || candidate.geometry == refusedGeometry ||
                    candidate.appearance == refusedAppearance) continue
                currentCoroutineContext().ensureActive()
                attempted = candidate
                saved = attemptCheckpoint(page, candidate)
            }
        }
        when (saved) {
            is SaveRecipeResult.Saved -> {
                if (curve != null && attempted.geometry != curve) shapeNote = BatchPageNote.SHAPE_RENDER_REFUSED
                if (attempted.geometry != geometry && attempted.geometry != curve) {
                    geometryNote = BatchPageNote.GEOMETRY_FALLBACK
                }
                if (geometryNote == BatchPageNote.GEOMETRY_FALLBACK || shapeNote != null) {
                    update(BatchStage.GEOMETRY, BatchStageStatus.DEGRADED, displayNote())
                }
                if (attempted != full.copy(geometry = attempted.geometry)) {
                    appearanceNote = if (attempted == Recipe(geometry = attempted.geometry)) {
                        BatchPageNote.NO_ENHANCEMENT_FALLBACK
                    } else BatchPageNote.APPEARANCE_FALLBACK
                }
                val degraded = orientationNote != null || geometryNote != null || shapeNote != null || appearanceNote != null
                val outcome = when {
                    !orientationResolved -> BatchPageOutcome.NEEDS_REVIEW
                    degraded -> BatchPageOutcome.DEGRADED
                    else -> BatchPageOutcome.SAVED
                }
                val outlineFallback = when (geometryNote) {
                    BatchPageNote.NEURAL_UNAVAILABLE, BatchPageNote.NEURAL_NO_PROPOSAL ->
                        if (attempted.geometry !is GeometryRecipe.None) BatchPageNote.OUTLINE_CLASSICAL_FALLBACK
                        else BatchPageNote.OUTLINE_WHOLE_IMAGE_FALLBACK
                    BatchPageNote.NO_PAGE_BOUNDARY, BatchPageNote.GEOMETRY_FALLBACK -> geometryNote
                    else -> null
                }
                progress = progress.copy(fallbackNotes = setOfNotNull(outlineFallback, shapeNote, appearanceNote))
                // Orientation or geometry degradation does not mean the selected color/light method failed.
                update(BatchStage.ILLUMINATION, if (appearanceNote != null) BatchStageStatus.DEGRADED else BatchStageStatus.DONE, displayNote())
                // Pre-publish, no OCR decision is durable yet. A resolved page is waiting for its post-publish
                // enrollment; an unresolved page is waiting for the atomic review marker plus the publish. The
                // ViewModel marks Refused only after saveDefaultAtelier returned the durable marker.
                update(BatchStage.OCR, BatchStageStatus.PENDING, displayNote())
                return BatchPageResult(page.pageId, ordinal, outcome, saved.recipeRevision, displayNote(),
                    orientationNeedsReview = !orientationResolved, completionNotes = progress.fallbackNotes)
            }
            else -> Unit
        }
        val failure = when ((saved as? SaveRecipeResult.Rejected)?.error?.code) {
            null, OperationErrorCode.REVISION_CONFLICT -> BatchPageNote.CONFLICT
            OperationErrorCode.RESOURCE_LIMIT -> BatchPageNote.RESOURCE_LIMIT
            OperationErrorCode.STORAGE_FAILED, OperationErrorCode.INTEGRITY_FAILED,
            OperationErrorCode.PERMISSION_LOST, OperationErrorCode.SOURCE_UNAVAILABLE,
            OperationErrorCode.SESSION_EXPIRED -> BatchPageNote.STORAGE_FAILED
            else -> BatchPageNote.PROCESSING_FAILED
        }
        update(BatchStage.ILLUMINATION, BatchStageStatus.FAILED, failure)
        update(BatchStage.OCR, BatchStageStatus.SKIPPED, failure)
        return BatchPageResult(page.pageId, ordinal, BatchPageOutcome.FAILED, note = failure,
            orientationNeedsReview = !orientationResolved,
            completionNotes = setOfNotNull(failure, shapeNote, orientationNote.takeUnless { orientationResolved }))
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
            // A thrown scope/delivery failure is not the checkpoint's returned pre-commit refusal.
            SaveRecipeResult.Rejected(failure.error.copy(safeMessageKey = "batch_checkpoint_failed"))
        } catch (_: Exception) {
            SaveRecipeResult.Rejected(OperationError(OperationErrorCode.PROCESSING_FAILED, false, "batch_checkpoint_failed", page.pageId.value))
        }
        if (result is SaveRecipeResult.Rejected && result.error.code == OperationErrorCode.CANCELED) {
            throw kotlinx.coroutines.CancellationException("batch page canceled")
        }
        return result
    }

    /** These checkpoint rejections are issued before the recipe-write transaction in both libraries. */
    private fun OperationError.canTryBatchFallback(): Boolean = when (safeMessageKey) {
        "draft_render_failed" -> code == OperationErrorCode.INVALID_MAP ||
            code == OperationErrorCode.PROCESSING_FAILED || code == OperationErrorCode.PROVIDER_UNAVAILABLE
        "draft_render_size_invalid" -> code == OperationErrorCode.INVALID_MAP
        else -> isAppearancePreflightRefusal()
    }

    private fun OperationError.isAppearancePreflightRefusal(): Boolean =
        code == OperationErrorCode.PROVIDER_UNAVAILABLE && safeMessageKey in setOf(
            "gcdr_model_unavailable", "gcdr_profile_unsupported", "appearance_method_not_implemented",
        )

    private fun OperationError.isGeometryPreflightRefusal(): Boolean =
        code == OperationErrorCode.INVALID_INPUT && safeMessageKey == "invalid_recipe_geometry"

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
