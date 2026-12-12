package app.pristinepage.capture

import app.pristinepage.ApplicationServices
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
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
        // Only a zero-add round trip preserves earlier decisions; an unverified acquisition transition cannot carry them.
        if (!owns(activation, before) || binding?.draft?.pages != before.pages || before.pages != after.pages) reset()
        if (live() && !before.editing && after.editing && before.nextGenerationIs(after)) binding = Binding(activation, after)
        else reset()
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
