package app.pristinepage

import app.pristinepage.EditorAutomaticChoiceTest.PreferenceFile
import app.pristinepage.batch.BatchPreviewAnalyzer
import app.pristinepage.batch.OutlineMethod
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.capture.GuidedIntakeDefaults
import app.pristinepage.capture.GuidedOutlineHint
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.design.BatchMethodDefaultSettings
import app.pristinepage.design.CorrectionDefaultSettings
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.GuidedEditorActions
import app.pristinepage.image.decode.ImageAllocationBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuidedIntakeOutlineTest {
    private val size = PixelSize(320, 400)
    private fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"
    private fun page(number: Int, turns: Int = 0): EditablePage {
        val source = SourceBinding(number.toString().repeat(64), size, "guided-outline-fixture")
        val recipe = Recipe(geometry = GeometryRecipe.None(source, outputQuarterTurns = turns))
        return EditablePage(DocumentId(id(50)), 10, PageId(id(number)), SourceId(id(number + 20)), 1, RecipeCodec.hash(recipe), recipe)
    }

    private val edgesOnly = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.CLASSICAL_EDGES)
        .withOrientation(AutomaticOrientationChoice.EXIF_ONLY)

    private fun paperRaster(left: Int?): RgbImage {
        val pixels = ByteArray(size.width * size.height * 3) { 40 }
        if (left != null) {
            for (y in 42 until 352) for (x in left until left + 225) {
                val index = (y * size.width + x) * 3
                repeat(3) { pixels[index + it] = 230.toByte() }
            }
        }
        return RgbImage(size.width, size.height, size.width * 3, pixels)
    }

    private inner class Intake(file: PreferenceFile, val target: DocumentId? = null, budgetBytes: Long = 32L * 1024 * 1024) {
        val preferences = file.reopen()
        val wizard = GuidedIntakeDefaults(preferences)
        val pages = linkedMapOf<PageId, EditablePage>()
        val sampled = mutableListOf<SourceId>()
        val checkpointed = mutableListOf<Pair<PageId, Recipe>>()
        val budget = ImageAllocationBudget(budgetBytes)
        var stalePreview = false
        var renderStatus = RenderStatus.OK
        var generation = 2L
        val analyzer = BatchPreviewAnalyzer(render = { current, request ->
            assertEquals(current.sourceId.value, request.sourceId)
            assertEquals(current.pageId.value, request.pageId)
            assertEquals(current.recipe.geometry.source.sourcePixelHash, request.sourcePixelHash)
            sampled += current.sourceId
            val left = when (current.sourceId) { SourceId(id(21)) -> 28; SourceId(id(22)) -> 68; else -> null }
            RenderResult(if (stalePreview) request.copy(generation = request.generation + 1) else request,
                renderStatus, paperRaster(left).takeIf { renderStatus == RenderStatus.OK }, emptyList(), emptyList())
        }, guidedFrameBudget = budget)

        fun add(page: EditablePage) { pages[page.pageId] = page }

        fun view(): AtelierDraftView = AtelierDraftView(id(51), generation, target, true, 0, pages.keys.first(), null,
            pages.values.mapIndexed { index, page -> DocumentPage(page.pageId, page.sourceId, page.recipeRevision, index) })

        suspend fun finish(): AtelierDraftView =
            wizard.finish(view(), pages::getValue, RecipeCheckpoint { old, recipe ->
                assertEquals(pages.getValue(old.pageId), old)
                checkpointed += old.pageId to recipe
                val next = old.copy(recipe = recipe, recipeHash = RecipeCodec.hash(recipe),
                    recipeRevision = old.recipeRevision + 1, documentRevision = old.documentRevision + 1)
                add(next)
                SaveRecipeResult.Saved(next.pageId, next.recipeRevision, next.documentRevision, next.recipeHash)
            }, refresh = ::view, analyzer = analyzer)

        fun TestScope.editor(id: PageId): EditorSession {
            val page = pages.getValue(id)
            return EditorSession(page.documentId.value, id.value, object : GuidedEditorActions {
                override val retainGuidedCorrection = target == null && pages.size == 1
                override val initialGuidedCorrection = null
                override val allowAutomaticFrame = wizard::allowsAutomaticFrame
                override suspend fun load(documentId: DocumentId, pageId: PageId) = pages.getValue(pageId)
                override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult =
                    error("Opening the editor must not publish")
            }, object : RenderCoordinator {
                override suspend fun render(request: app.pristinepage.core.pipeline.RenderRequest): RenderResult {
                    val size = request.output.size
                    return RenderResult(request, RenderStatus.OK, RgbImage(size.width, size.height, size.width * 3,
                        ByteArray(size.width * size.height * 3)), emptyList(), emptyList())
                }
            }, this).also { runCurrent() }
        }

        suspend fun seedAsEditor(session: EditorSession): GeometryRecipe {
            val state = session.state.value
            val page = checkNotNull(state.page)
            val frame = checkNotNull(state.draft).geometry
            if (session.maySeedGuidedFrame(page, frame, wizard.correction.seededRevision(page.pageId))) {
                val ticket = checkNotNull(session.beginFrameAnalysis(frame))
                val quad = checkNotNull(analyzer.analyze(page, edgesOnly)?.classicalQuad)
                assertTrue(session.useDetectedFrame(ticket, quad))
            }
            return checkNotNull(session.state.value.draft).geometry
        }
    }

    @Test fun explicitWholeImageSuppressesTheDetectableRevisionOneSeedWhileUnsetKeepsIt() = runTest {
        val fresh = page(1)
        for (explicit in listOf(false, true)) {
            val file = PreferenceFile()
            val settingsOwner = file.reopen()
            settingsOwner.rememberGeometry(AutomaticGeometryChoice.WHOLE_IMAGE)
            if (explicit) assertTrue(BatchMethodDefaultSettings(settingsOwner).selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
            val before = file.values.toMap()
            val intake = Intake(file)
            intake.add(fresh)
            assertEquals(1L, intake.finish().pages.single().recipeRevision)
            with(intake) { editor(fresh.pageId) }.use { session ->
                val shape = intake.seedAsEditor(session)
                if (explicit) {
                    assertEquals(fresh.recipe.geometry, shape)
                    assertFalse(session.state.value.dirty)
                } else assertTrue(shape is GeometryRecipe.Perspective)
            }
            assertEquals(if (explicit) emptyList() else listOf(fresh.sourceId), intake.sampled)
            assertTrue(intake.checkpointed.isEmpty())
            assertEquals(before, file.values)
        }
    }

    @Test fun classicalFinishPlacesEachFreshAppendPageAndPreservesCorrectionAndAcceptedEdits() = runTest {
        val file = PreferenceFile()
        val intake = Intake(file, target = DocumentId(id(91)))
        val settings = BatchMethodDefaultSettings(intake.preferences)
        assertTrue(settings.selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        assertTrue(CorrectionDefaultSettings(intake.preferences).select(EditorLookCard.GRAY, neuralReady = false))
        val first = page(1, turns = 1)
        val second = page(2)
        val untouched = page(4).copy(recipeRevision = 3)
        intake.add(first)
        intake.add(second)
        intake.add(untouched)
        intake.finish()
        val a = intake.pages.getValue(first.pageId).recipe
        val b = intake.pages.getValue(second.pageId).recipe
        assertTrue("Finish must place the first page before the editor", a.geometry is GeometryRecipe.Perspective)
        assertTrue("An unvisited page must use its own source", b.geometry is GeometryRecipe.Perspective)
        assertNotEquals((a.geometry as GeometryRecipe.Perspective).quad, (b.geometry as GeometryRecipe.Perspective).quad)
        assertEquals(1, a.geometry.outputQuarterTurns)
        assertEquals(first.recipe.geometry.source, a.geometry.source)
        assertEquals(second.recipe.geometry.source, b.geometry.source)
        assertEquals(BinaryRecipe.GrayscaleV1, a.binary)
        assertEquals(BinaryRecipe.GrayscaleV1, b.binary)
        assertEquals(untouched, intake.pages.getValue(untouched.pageId))
        assertEquals(listOf(first.sourceId, second.sourceId), intake.sampled)

        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val blank = page(3)
        intake.add(blank)
        intake.generation += 2
        intake.finish()
        assertEquals(listOf(first.sourceId, second.sourceId, blank.sourceId), intake.sampled)
        assertEquals(GuidedOutlineHint.NO_EDGES, intake.wizard.outlineHint(intake.pages.getValue(blank.pageId)))
        with(intake) { editor(blank.pageId) }.use { session ->
            assertEquals(blank.recipe.geometry, intake.seedAsEditor(session))
        }
        intake.finish()
        assertEquals(listOf(first.sourceId, second.sourceId, blank.sourceId), intake.sampled)

        val nextDraft = Intake(file)
        nextDraft.add(first)
        nextDraft.finish()
        with(nextDraft) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, nextDraft.seedAsEditor(session))
        }
        assertTrue(nextDraft.sampled.isEmpty())
    }

    @Test fun staleOrOverBudgetClassicalPreviewKeepsWholeImageWithoutARetry() = runTest {
        val first = page(1)
        val file = PreferenceFile()
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        for (stale in listOf(false, true)) {
            val intake = Intake(file, budgetBytes = if (stale) 32L * 1024 * 1024 else 1)
            intake.stalePreview = stale
            intake.add(first)
            intake.finish()
            assertEquals(GuidedOutlineHint.UNAVAILABLE, intake.wizard.outlineHint(first))
            with(intake) { editor(first.pageId) }.use { session ->
                assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
            }
            intake.finish()
            assertEquals(first, intake.pages[first.pageId])
            assertEquals(listOf(first.sourceId), intake.sampled)
            assertTrue(intake.checkpointed.isEmpty())
            assertEquals(0L, intake.budget.usedBytes)
        }
    }

    @Test fun canceledPreviewCannotCheckpointOrTriggerLegacyDetectionWhenRevisited() = runTest {
        val first = page(1, turns = 2)
        val file = PreferenceFile()
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        val intake = Intake(file)
        intake.add(first)
        intake.renderStatus = RenderStatus.CANCELED
        assertTrue(runCatching { intake.finish() }.exceptionOrNull() is CancellationException)
        intake.renderStatus = RenderStatus.OK
        intake.finish()
        with(intake) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
        }
        assertEquals(listOf(first.sourceId), intake.sampled)
        assertTrue(intake.checkpointed.isEmpty())
    }

    @Test fun neuralChoiceKeepsTheOriginalUntilAnExactCurrentProposalIsAccepted() = runTest {
        val first = page(1)
        val file = PreferenceFile()
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectOutline(OutlineMethod.DOC_QUAD, neuralReady = true))
        val intake = Intake(file)
        intake.add(first)
        intake.finish()
        assertEquals(GuidedOutlineHint.NEURAL_REVIEW, intake.wizard.outlineHint(first))
        assertNull(intake.wizard.outlineHint(first.copy(recipeRevision = 2)))
        assertNull(intake.wizard.outlineHint(first.copy(sourceId = page(2).sourceId)))
        with(intake) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
            val quad = QuadPx(PointPx(.1, .1), PointPx(.9, .1), PointPx(.9, .9), PointPx(.1, .9))
            val staleReview = checkNotNull(session.beginFrameAnalysis(first.recipe.geometry))
            session.rotateClockwise()
            assertFalse(session.useDetectedFrame(staleReview, quad))
            assertTrue(session.state.value.draft?.geometry is GeometryRecipe.None)
            val freshReview = checkNotNull(session.beginFrameAnalysis(checkNotNull(session.state.value.draft).geometry))
            assertTrue(session.useDetectedFrame(freshReview, quad))
            val accepted = session.state.value.draft?.geometry as GeometryRecipe.Perspective
            assertEquals(quad, accepted.quad)
            assertEquals(1, accepted.outputQuarterTurns)
        }
        assertEquals("doc-quad", intake.preferences.outlineSetting.value)
        assertTrue(intake.sampled.isEmpty())
        assertTrue(intake.checkpointed.isEmpty())
    }

    @Test fun unrecognizedExplicitOutlineKeepsWholeImageAndLeavesTheSettingIntact() = runTest {
        val first = page(1)
        val file = PreferenceFile(mutableMapOf("confirmed-outline-v1" to "future-outline"))
        val intake = Intake(file)
        intake.add(first)
        intake.finish()
        assertEquals(GuidedOutlineHint.UNKNOWN, intake.wizard.outlineHint(first))
        with(intake) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
        }
        assertEquals("future-outline", intake.preferences.outlineSetting.value)
        assertTrue(intake.sampled.isEmpty())
        assertTrue(intake.checkpointed.isEmpty())
    }
}
