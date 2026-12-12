package app.pristinepage.capture

import app.pristinepage.ApplicationServices
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.GuidedCorrectionCheckpoint
import app.pristinepage.editor.GuidedEditorActions
import app.pristinepage.editor.GuidedShapeCheckpoint

/** Bridges the live Default wizard's private editor checkpoints and final album publication. */
internal class GuidedMethodHandoff(
    private val preferences: AutomaticRecipePreferences?,
    private val live: () -> Boolean,
) {
    private data class Binding(val activation: LibraryActivation, val draft: AtelierDraftView) {
        fun matches(issuedAt: LibraryActivation, view: AtelierDraftView): Boolean =
            activation == issuedAt && draft.id == view.id && draft.target == view.target &&
                draft.generation == view.generation && draft.editing == view.editing
    }

    private data class Choices(val page: EditablePage, val correction: GuidedCorrectionCheckpoint?, val shape: GuidedShapeCheckpoint?)
    private var binding: Binding? = null
    private val byPage = mutableMapOf<PageId, Choices>()

    fun reset() {
        binding = null
        byPage.clear()
    }

    private fun owns(activation: LibraryActivation, draft: AtelierDraftView): Boolean =
        live() && binding?.matches(activation, draft) == true

    fun bindEditor(activation: LibraryActivation, draft: AtelierDraftView, page: EditablePage, actions: GuidedEditorActions): GuidedEditorActions {
        val retain = draft.editing && owns(activation, draft)
        val choices = if (retain) byPage[page.pageId] else null
        return object : GuidedEditorActions by actions {
            override val retainGuidedCorrection = retain
            override val retainGuidedShape = retain
            override val guidedMethodPreferences = preferences.takeIf { retain }
            override val initialGuidedCorrection = actions.initialGuidedCorrection ?: choices?.correction
                ?.forDefaultPage(page)
            override val initialGuidedShape = choices?.shape?.forDefaultPage(page)
        }
    }

    fun perspectiveSkip(activation: LibraryActivation, draft: AtelierDraftView, editor: EditorSession?, defaultLibrary: Boolean): GuidedPerspectiveSkip {
        val owner = binding
        if (!defaultLibrary || !draft.editing || draft.step != 0 || !owns(activation, draft)) {
            return GuidedPerspectiveSkip(editor?.checkpointedGuidedCorrection())
        }

        val issuedPage = editor?.state?.value?.page
        val displayed = editor?.let { capture(draft, it) }
        val updates = mutableMapOf<PageId, Choices?>()
        var resetOfIssuedPage: Choices? = null
        if (displayed != null) updates[displayed.page.pageId] = displayed
        return GuidedPerspectiveSkip(null, onCheckpoint = { item, before, recipe, receipt ->
            val prior = if (displayed?.page?.pageId == item.pageId) displayed else byPage[item.pageId]
            // Load is fresh: a preceding reset may have advanced the document revision without changing this page.
            val correction = prior?.correction?.forDefaultPage(before)
            val moved = if (item.pageId == before.pageId && item.sourceId == before.sourceId &&
                receipt.recipeRevision == before.recipeRevision + 1
            ) correction?.afterGeometryCheckpoint(before, recipe, receipt) else null
            val reset = moved?.let {
                Choices(before.copy(documentRevision = receipt.documentRevision, recipeRevision = receipt.recipeRevision,
                    recipeHash = receipt.recipeHash, recipe = recipe), it, shape = null)
            }
            updates[item.pageId] = reset
            // A dirty frame is discarded by Skip; only the earlier accepted checkpoint can prove its reset.
            if (before == issuedPage) resetOfIssuedPage = reset
        }, onFinished = { next ->
            // Only a completed move installs the batch of updated page choices.
            if (binding === owner && owns(activation, next) && next.step == 1 && next.selected == draft.selected && next.pending == null) {
                for ((pageId, choices) in updates) {
                    if (choices == null) byPage.remove(pageId) else store(choices, next)
                }
            }
        }, onNavigationFailure = recover@{ latest ->
            val reset = resetOfIssuedPage ?: return@recover null
            val original = draft.pages.singleOrNull() ?: return@recover null
            if (binding !== owner || !owns(activation, latest) || draft.pending != null || latest.pending != null ||
                latest.step != draft.step || latest.selected != reset.page.pageId ||
                latest.pages.singleOrNull() != original.copy(recipeRevision = reset.page.recipeRevision)) return@recover null
            // The replacement editor must still load the exact receipt-bound recipe before it can restore this ticket.
            reset.correction
        })
    }

    suspend fun navigate(activation: LibraryActivation, draft: AtelierDraftView, editor: EditorSession,
        transition: suspend () -> AtelierDraftView,
    ): AtelierDraftView {
        val choices = capture(draft, editor)
        val next = transition()
        if (owns(activation, draft) && owns(activation, next)) store(choices, next)
        else reset()
        return next
    }

    suspend fun addMore(activation: LibraryActivation, draft: AtelierDraftView, editor: EditorSession,
        transition: suspend () -> AtelierDraftView,
    ): AtelierDraftView {
        val choices = capture(draft, editor)
        val next = transition()
        if (owns(activation, draft) && draft.editing && !next.editing && draft.nextGenerationIs(next)) {
            store(choices, next)
            binding = Binding(activation, next)
        } else reset()
        return next
    }

    fun finished(activation: LibraryActivation, before: AtelierDraftView, after: AtelierDraftView) {
        if (!live() || before.editing || !after.editing || !before.nextGenerationIs(after)) {
            reset()
            return
        }
        val retained = binding?.draft?.pages
        if (!owns(activation, before) || retained == null || !keepsRetainedPrefix(retained, before.pages, after.pages)) reset()
        binding = Binding(activation, after)
    }

    private fun keepsRetainedPrefix(
        retained: List<DocumentPage>, acquiring: List<DocumentPage>, prepared: List<DocumentPage>,
    ): Boolean {
        // Add pages preserves the prefix; Finish can only seed recipes on the newly delivered suffix.
        if (acquiring.take(retained.size) != retained || prepared.take(retained.size) != retained ||
            acquiring.size != prepared.size || acquiring.map { it.pageId }.toSet().size != acquiring.size) return false
        return acquiring.indices.all { index ->
            val before = acquiring[index]
            val after = prepared[index]
            before.ordinal == index && (index < retained.size ||
                (before.recipeRevision == 1L && after.recipeRevision >= before.recipeRevision &&
                    after.copy(recipeRevision = before.recipeRevision) == before))
        }
    }

    private fun AtelierDraftView.nextGenerationIs(next: AtelierDraftView): Boolean =
        id == next.id && target == next.target && generation < Long.MAX_VALUE && next.generation == generation + 1 &&
            pending == null && next.pending == null

    private fun capture(draft: AtelierDraftView, editor: EditorSession): Choices? {
        val state = editor.state.value
        val page = state.page ?: return null
        if (state.dirty || page.pageId != draft.selected || draft.pages.none { it.pageId == page.pageId && it.sourceId == page.sourceId })
            return null
        return Choices(page, editor.checkpointedGuidedCorrection(), editor.checkpointedGuidedShape())
    }

    private fun store(choices: Choices?, next: AtelierDraftView) {
        if (choices == null) return
        val page = choices.page
        if (next.pages.any { it.matches(page) } && (choices.correction != null || choices.shape != null)) {
            byPage[page.pageId] = choices
        } else byPage.remove(page.pageId)
    }

    private fun DocumentPage.matches(page: EditablePage): Boolean =
        pageId == page.pageId && sourceId == page.sourceId && recipeRevision == page.recipeRevision

    fun beginSave(activation: LibraryActivation, draft: AtelierDraftView, editor: EditorSession): (ApplicationServices.AtelierSave) -> GuidedDefaultMethodPublication? {
        val options = preferences?.takeIf { draft.editing && owns(activation, draft) } ?: return { null }
        val owner = binding
        return freeze@{ input ->
            if (binding !== owner || !owns(activation, draft) || input.issuedAt != activation || input.draft != draft) return@freeze null
            val active = capture(draft, editor) ?: return@freeze null
            if (input.reviewed.any { it.documentId != active.page.documentId }) return@freeze null
            val methods = input.reviewed.mapNotNull { page ->
                val choices = (if (page.pageId == active.page.pageId) active else byPage[page.pageId]) ?: return@mapNotNull null
                val correction = choices.correction?.forDefaultPage(page)
                val shape = choices.shape?.forDefaultPage(page)
                val eligible = buildList {
                    if (correction?.order != null) {
                        correction.lookFor(page)?.let { add(guidedCorrectionPublicationMethod(options, it, correction.order)) }
                    }
                    if (shape?.order != null) {
                        shape.methodFor(page)?.let { add(guidedShapePublicationMethod(options, it, shape.order)) }
                    }
                }
                (page.pageId to eligible).takeIf { eligible.isNotEmpty() }
            }.toMap()
            GuidedDefaultMethodPublication(input, methods).takeIf { methods.isNotEmpty() }
        }
    }

    fun acknowledge(publication: GuidedDefaultMethodPublication?, document: DocumentId, pageIds: List<PageId>, savedIdFor: (PageId) -> PageId?) {
        publication?.acceptDefault(document, pageIds, savedIdFor)
    }
}

/** Performs the existing ordered geometry checkpoints before the wizard can move to Rotation. */
internal class GuidedPerspectiveSkip(
    correction: GuidedCorrectionCheckpoint?,
    private val onCheckpoint: (DocumentPage, EditablePage, Recipe, SaveRecipeResult.Saved) -> Unit = { _, _, _, _ -> },
    private val onFinished: (AtelierDraftView) -> Unit = {},
    private val onNavigationFailure: (AtelierDraftView) -> GuidedCorrectionCheckpoint? = { null },
) {
    var displayedCorrection = correction
        private set
    private var navigationStorageFailed = false

    suspend fun restoreAfterFailure(
        draft: AtelierDraftView, latest: AtelierDraftView, editorPage: EditablePage?,
        reopen: suspend (AtelierDraftView, () -> GuidedCorrectionCheckpoint?) -> Unit,
        keepEditor: (AtelierDraftView) -> Unit,
    ) {
        val livePage = latest.pages.singleOrNull { it.pageId == latest.selected }
        if (latest.generation != draft.generation || latest.step != draft.step ||
            livePage == null || editorPage?.pageId != livePage.pageId || editorPage.recipeRevision != livePage.recipeRevision) {
            reopen(latest) { displayedCorrection ?: if (navigationStorageFailed) onNavigationFailure(latest) else null }
        } else keepEditor(latest)
    }

    suspend fun run(
        draft: AtelierDraftView, load: suspend (PageId) -> EditablePage, checkpoint: RecipeCheckpoint,
        finish: suspend () -> AtelierDraftView,
    ): AtelierDraftView {
        for (item in draft.pages) {
            val page = load(item.pageId)
            val shape = page.recipe.geometry
            val whole = GeometryRecipe.None(shape.source, outputQuarterTurns = shape.outputQuarterTurns)
            if (whole == shape) continue
            val recipe = page.recipe.copy(geometry = whole)
            when (val result = checkpoint.checkpoint(page, recipe)) {
                is SaveRecipeResult.Saved -> {
                    displayedCorrection = displayedCorrection?.afterGeometryCheckpoint(page, recipe, result)
                    onCheckpoint(item, page, recipe, result)
                }
                is SaveRecipeResult.Conflict -> throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT,
                    false, "draft_checkpoint_conflict", page.pageId.value))
                is SaveRecipeResult.Rejected -> throw RepositoryFailure(result.error)
            }
        }
        // A failure in a geometry checkpoint must never reach this recovery path.
        val next = try { finish() }
        catch (failure: RepositoryFailure) {
            navigationStorageFailed = failure.error.code == OperationErrorCode.STORAGE_FAILED && failure.error.retryable
            throw failure
        }
        return next.also(onFinished)
    }
}
