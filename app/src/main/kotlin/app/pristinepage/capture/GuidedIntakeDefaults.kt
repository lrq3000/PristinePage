package app.pristinepage.capture

import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.batch.OrientationMethod
import app.pristinepage.batch.OutlineMethod
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.batch.ShapeMethod
import app.pristinepage.batch.SourceAnalysisFailure
import app.pristinepage.batch.SourceAnalyzer
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class GuidedOutlineHint { NO_EDGES, UNAVAILABLE, NEURAL_REVIEW, UNKNOWN }

/** Keeps live defaults and verified recovered frame ownership within one acquisition. */
internal class GuidedIntakeOwner(private val preferences: AutomaticRecipePreferences?) {
    var defaults: GuidedIntakeDefaults? = null
        private set
    private var retainedFrames: RetainedFrames? = null
    private var resumedCorrection: GuidedCorrectionDefaults? = null
    private var keptFrames: RetainedFrames? = null
    private var orientationReview: GuidedOrientationReview? = null

    private data class RetainedFrames(
        val activation: LibraryActivation, val draftId: String, val generation: Long, val sources: Map<PageId, SourceId>,
        val legacyPages: Map<PageId, DocumentPage> = emptyMap(),
    ) {
        fun matches(activation: LibraryActivation, draft: AtelierDraftView): Boolean =
            this.activation == activation && draftId == draft.id && draft.editing && draft.generation >= generation

        fun legacyPage(page: EditablePage): DocumentPage? = legacyPages[page.pageId]?.takeIf {
            sources[page.pageId] == page.sourceId && it.sourceId == page.sourceId && it.recipeRevision == page.recipeRevision
        }
    }

    fun startFresh() {
        clear()
        defaults = GuidedIntakeDefaults(preferences)
    }

    fun clear() {
        resetActive()
        keptFrames = null
        orientationReview = null
    }

    fun resetActive() {
        defaults = null
        retainedFrames = null
        resumedCorrection = null
    }

    fun keep(activation: LibraryActivation, draft: AtelierDraftView?) {
        orientationReview = draft?.let { orientationFor(activation, it) }
        keptFrames = draft?.takeIf { it.editing }?.let { view ->
            val legacyPages = defaults?.finishedLegacyPages(view)
            if (legacyPages != null) {
                val sources = view.pages.associate { it.pageId to it.sourceId }
                RetainedFrames(activation, view.id, view.generation, sources, legacyPages)
            } else {
                // Repeated Keep can retain the original permission, but never enroll newer pages in it.
                val known = retainedFrames ?: keptFrames?.takeIf { it.generation == view.generation }
                known?.takeIf { it.legacyPages.isNotEmpty() && it.matches(activation, view) }?.copy(generation = view.generation)
            }
        }
        resetActive()
    }

    suspend fun resume(activation: LibraryActivation, refresh: suspend (LibraryActivation) -> AtelierDraftView): AtelierDraftView {
        val resumed = refresh(activation)
        currentCoroutineContext().ensureActive()
        orientationReview = orientationFor(activation, resumed)
        val legacyPages = keptFrames?.takeIf { it.matches(activation, resumed) && it.generation == resumed.generation }
            ?.legacyPages.orEmpty()
        keptFrames = null
        // Only a verified editing snapshot proves which staged pages already passed Finish. Keep that membership if
        // the user adds more pages in this owner; an acquiring snapshot cannot distinguish old pages from additions.
        if (defaults == null && resumed.editing && retainedFrames == null) {
            retainedFrames = RetainedFrames(activation, resumed.id, resumed.generation,
                resumed.pages.associate { it.pageId to it.sourceId }, legacyPages)
        }
        val known = retainedFrames?.takeIf { it.matches(activation, resumed) }
        if (defaults == null && known != null && resumedCorrection == null) {
            // A resumed snapshot has no live method ownership, but its remembered Correction may seed only the
            // newly delivered suffix: pre-mark every page already present so only fresh page ids are candidates.
            resumedCorrection = GuidedCorrectionDefaults { preferences?.correction() }
                .also { it.retain(known.sources.keys) }
        }
        return resumed
    }

    suspend fun finish(
        activation: LibraryActivation, draft: AtelierDraftView, load: suspend (PageId) -> EditablePage,
        checkpoint: RecipeCheckpoint, refresh: suspend () -> AtelierDraftView, analyzer: SourceAnalyzer,
    ): AtelierDraftView {
        if (!draft.editing) return draft
        if (defaults != null && orientationReview == null) {
            orientationReview = GuidedOrientationReview(activation, draft,
                preferences?.orientationSetting?.value == OrientationMethod.TEXT_LINES.id)
        }
        val active = defaults
        val known = retainedFrames?.takeIf { it.matches(activation, draft) }
        val resumed = resumedCorrection?.takeIf { known != null }
        val curveCandidate = active?.beginCurveSeed(draft)
        orientationFor(activation, draft)?.check(draft, load, analyzer)
        val prepared = when {
            active != null -> active.finish(draft, load, checkpoint, refresh, analyzer)
            resumed != null -> if (resumed.seed(draft, load, checkpoint)) refresh() else draft
            else -> draft
        }
        if (curveCandidate != null) active.bindCurveSeed(activation, prepared, curveCandidate)
        return prepared
    }

    fun unverifiedOrientation(activation: LibraryActivation, draft: AtelierDraftView, page: EditablePage): Boolean =
        draft.editing && orientationFor(activation, draft)?.unverified(page) == true

    fun needsOrientationReview(activation: LibraryActivation, draft: AtelierDraftView, page: EditablePage): Boolean =
        page.recipe.geometry.outputQuarterTurns == 0 && unverifiedOrientation(activation, draft, page)

    private fun orientationFor(activation: LibraryActivation, draft: AtelierDraftView): GuidedOrientationReview? =
        orientationReview?.takeIf { it.matches(activation, draft) }

    fun frameGate(activation: LibraryActivation, draft: AtelierDraftView): ((EditablePage) -> Boolean)? {
        defaults?.let { return it::allowsAutomaticFrame }
        val known = retainedFrames?.takeIf { it.matches(activation, draft) } ?: return null
        return { page -> known.sources[page.pageId] != page.sourceId || known.legacyPage(page) != null }
    }

    fun correctionSeedRevision(activation: LibraryActivation, draft: AtelierDraftView, page: EditablePage?): Long? {
        if (page == null) return null
        defaults?.let { return it.correction.seededRevision(page.pageId) }
        val known = retainedFrames?.takeIf { it.matches(activation, draft) } ?: return null
        return resumedCorrection?.seededRevision(page.pageId)
            ?: known.legacyPage(page)?.recipeRevision?.takeUnless { it == 1L }
    }
}

/** Settings for one live acquisition, separate from a recovered private draft. */
internal class GuidedIntakeDefaults(preferences: AutomaticRecipePreferences?) {
    val correction = GuidedCorrectionDefaults { preferences?.correction() }
    // Read the explicit ID at Finish, including unknown IDs. An old batch recipe does not select a guided method.
    private val outlineId by lazy { preferences?.outlineSetting?.value }
    private val shapeId by lazy { preferences?.shapeSetting?.value }
    private var firstShapeFinish = true
    private var curveSeed: CurveSeed? = null
    private var legacyFinish: LegacyFinish? = null
    private val attempted = mutableSetOf<PageId>()
    private val hints = mutableMapOf<PageId, OutlineHint>()

    private data class LegacyFinish(val draftId: String, val generation: Long, val pages: Map<PageId, DocumentPage>)
    private data class OutlineHint(val source: SourceId, val revision: Long, val hint: GuidedOutlineHint)
    private data class CurveSeed(val activation: LibraryActivation, val draftId: String, val generation: Long, val page: DocumentPage)

    fun beginCurveSeed(draft: AtelierDraftView): DocumentPage? {
        if (!firstShapeFinish) return null
        firstShapeFinish = false
        if (draft.target != null || shapeId != ShapeMethod.CLASSICAL_CURVE.id ||
            (outlineId != null && outlineId != OutlineMethod.CLASSICAL_EDGES.id)) return null
        return draft.pages.singleOrNull()?.takeIf { it.recipeRevision == 1L }
    }

    fun bindCurveSeed(activation: LibraryActivation, draft: AtelierDraftView, original: DocumentPage) {
        val page = draft.pages.singleOrNull()?.takeIf { it.pageId == original.pageId && it.sourceId == original.sourceId } ?: return
        curveSeed = CurveSeed(activation, draft.id, draft.generation, page)
    }

    fun curveSeedGate(activation: LibraryActivation, draft: AtelierDraftView): ((EditablePage) -> Boolean)? {
        val seed = curveSeed?.takeIf {
            draft.step == 0 && draft.editing && draft.target == null && draft.pages.singleOrNull() == it.page &&
                draft.id == it.draftId && draft.generation == it.generation && activation == it.activation
        } ?: return null
        return { page ->
            val matches = curveSeed === seed && page.pageId == seed.page.pageId && page.sourceId == seed.page.sourceId &&
                page.recipeRevision == seed.page.recipeRevision
            if (matches) curveSeed = null
            matches
        }
    }

    suspend fun finish(
        draft: AtelierDraftView,
        load: suspend (PageId) -> EditablePage,
        checkpoint: RecipeCheckpoint,
        refresh: suspend () -> AtelierDraftView,
        analyzer: SourceAnalyzer,
    ): AtelierDraftView {
        if (!draft.editing) return draft
        val savedId = outlineId
        val prepared = if (correction.seed(draft, load, checkpoint)) refresh() else draft
        if (savedId == null) {
            // Freeze only the page identities eligible for framing, including an exact accepted Correction-only checkpoint.
            val originalSources = draft.pages.associate { it.pageId to it.sourceId }
            val pages = prepared.pages.filter { page ->
                originalSources[page.pageId] == page.sourceId &&
                    (page.recipeRevision == 1L || page.recipeRevision == correction.seededRevision(page.pageId))
            }
            legacyFinish = LegacyFinish(draft.id, draft.generation, pages.associateBy { it.pageId })
            return prepared
        }
        if (savedId == OutlineMethod.WHOLE_IMAGE.id) return prepared
        val method = OutlineMethod.entries.firstOrNull { it.id == savedId }
        var changed = false
        for (item in prepared.pages) {
            if (item.recipeRevision != 1L && item.recipeRevision != correction.seededRevision(item.pageId)) continue
            if (!attempted.add(item.pageId)) continue
            val page = load(item.pageId)
            if (page.pageId != item.pageId || page.sourceId != item.sourceId || page.recipeRevision != item.recipeRevision) {
                refuse(OperationErrorCode.REVISION_CONFLICT, item.pageId)
            }
            if (page.recipe.geometry !is GeometryRecipe.None) continue
            val hint = when (method) {
                OutlineMethod.CLASSICAL_EDGES -> placeClassical(page, analyzer, checkpoint).also { if (it == null) changed = true }
                OutlineMethod.DOC_QUAD -> GuidedOutlineHint.NEURAL_REVIEW
                null -> GuidedOutlineHint.UNKNOWN
                OutlineMethod.WHOLE_IMAGE -> continue
            }
            if (hint != null) hints[item.pageId] = OutlineHint(page.sourceId, page.recipeRevision, hint)
        }
        return if (changed) refresh() else prepared
    }

    private suspend fun placeClassical(
        page: EditablePage, analyzer: SourceAnalyzer, checkpoint: RecipeCheckpoint,
    ): GuidedOutlineHint? {
        val evidence = try { analyzer.analyze(page, classicalOutline) }
        catch (failure: SourceAnalysisFailure) {
            if (failure.note == BatchPageNote.STORAGE_FAILED || failure.note == BatchPageNote.SOURCE_UNAVAILABLE) {
                (failure.cause as? RepositoryFailure)?.let { throw it }
            }
            return GuidedOutlineHint.UNAVAILABLE
        }
        val incoming = page.recipe.geometry
        val frame = evidence?.perspective(incoming.source, AutomaticGeometryChoice.CLASSICAL_EDGES)
            ?: return GuidedOutlineHint.NO_EDGES
        val recipe = page.recipe.copy(geometry = frame.copy(outputQuarterTurns = incoming.outputQuarterTurns))
        currentCoroutineContext().ensureActive()
        return when (val result = checkpoint.checkpoint(page, recipe)) {
            is SaveRecipeResult.Saved -> {
                if (result.pageId != page.pageId || result.recipeRevision <= page.recipeRevision ||
                    result.documentRevision <= page.documentRevision || result.recipeHash != RecipeCodec.hash(recipe)) {
                    refuse(OperationErrorCode.INTEGRITY_FAILED, page.pageId)
                }
                null
            }
            is SaveRecipeResult.Conflict -> refuse(OperationErrorCode.REVISION_CONFLICT, page.pageId)
            is SaveRecipeResult.Rejected -> {
                val error = result.error
                if (error.code == OperationErrorCode.CANCELED) throw CancellationException("guided outline canceled")
                val exactPage = error.affectedId == page.pageId.value
                // A provider can accept Correction on the whole image and then refuse the cropped render before the write.
                val providerRefusal = error.code == OperationErrorCode.PROVIDER_UNAVAILABLE && exactPage
                val renderRefusal = error.safeMessageKey == "draft_render_failed" &&
                    (error.code in placementRefusals || providerRefusal)
                val sizeRefusal = error.safeMessageKey == "draft_render_size_invalid" && error.code == OperationErrorCode.INVALID_MAP
                if (!error.retryable && (error.affectedId == null || exactPage) && (renderRefusal || sizeRefusal)) {
                    GuidedOutlineHint.UNAVAILABLE
                } else throw RepositoryFailure(error)
            }
        }
    }

    fun allowsAutomaticFrame(page: EditablePage): Boolean =
        outlineId == null && (page.recipeRevision == 1L || page.recipeRevision == correction.seededRevision(page.pageId))

    fun finishedLegacyPages(draft: AtelierDraftView): Map<PageId, DocumentPage>? =
        legacyFinish?.takeIf { it.draftId == draft.id && it.generation == draft.generation }?.pages

    fun outlineHint(page: EditablePage?): GuidedOutlineHint? =
        page?.let { hints[it.pageId]?.takeIf { hint -> hint.source == it.sourceId && hint.revision == it.recipeRevision }?.hint }

    private fun refuse(code: OperationErrorCode, page: PageId): Nothing =
        throw RepositoryFailure(OperationError(code, false, "draft_preview_changed", page.value))

    private companion object {
        val classicalOutline = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.CLASSICAL_EDGES)
            .withOrientation(AutomaticOrientationChoice.EXIF_ONLY)
        val placementRefusals = setOf(OperationErrorCode.INVALID_MAP, OperationErrorCode.INVALID_INPUT,
            OperationErrorCode.RESOURCE_LIMIT, OperationErrorCode.PROCESSING_FAILED)
    }
}
