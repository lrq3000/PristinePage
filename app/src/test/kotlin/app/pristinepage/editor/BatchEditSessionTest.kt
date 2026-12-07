package app.pristinepage.editor

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.DenoiseRecipe
import app.pristinepage.core.recipe.DetailRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.*
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BatchEditSessionTest {
    @Test fun initialLongPressedPageIsTheOnlyPageChangedByTheFirstCommand() = runTest {
        val f = Fixture()
        val session = f.session(initialSelection = setOf(f.ids[1]))
        session.rotateClockwise()
        assertTrue(session.done() is BatchEditOutcome.Saved)
        assertEquals(listOf(f.ids[1]), f.saved.map { it.pageId })
    }

    @Test fun selectionDoesNotRestartPreviewsButUndoGetsAFreshEditedPageGeneration() = runTest {
        val f = Fixture()
        val session = f.session()
        val first = f.ids.first()
        val second = f.ids[1]
        val initial = session.previewGeneration(first)
        session.toggle(first)
        assertEquals(initial, session.previewGeneration(first))
        session.rotateClockwise()
        val rotated = session.previewGeneration(first)
        assertTrue(rotated > initial)
        session.toggle(second)
        assertEquals(rotated, session.previewGeneration(first))
        session.undo()
        assertEquals(f.original, session.recipes.getValue(first))
        assertTrue(session.previewGeneration(first) > rotated)
        assertEquals(initial, session.previewGeneration(second))
    }

    @Test fun aStrengthChangeRequiresOneCommonMethodAndPreservesEachPagesOtherFields() = runTest {
        val f = Fixture()
        val session = f.session()
        val first = f.ids.first()
        val second = f.ids[1]
        session.toggle(first)
        session.chooseLook(BatchLook.PAPER)
        session.rotateClockwise()
        session.setAppearanceStrength(25)
        session.toggle(second)
        val before = session.recipes
        assertEquals(BatchValue.Mixed, session.appearanceStrength())
        assertEquals(setOf(first, second), session.setAppearanceStrength(50)?.issues?.keys)
        assertEquals(before, session.recipes)

        session.toggle(first)
        session.chooseLook(BatchLook.PAPER)
        session.toggle(first)
        assertTrue(session.canSetAppearanceStrength)
        assertEquals(BatchValue.Mixed, session.appearanceStrength())
        assertEquals(BatchValue.Mixed, session.rotation())
        assertNull(session.setAppearanceStrength(50))
        assertEquals(BatchValue.Shared(.5), session.appearanceStrength())
        assertEquals(
            before.getValue(first).copy(appearance = AppearanceRecipe.PaperGainV1(strength = .5)),
            session.recipes.getValue(first),
        )
        assertEquals(f.original, session.recipes.getValue(f.ids.last()))
        session.clearSelection()
        assertTrue(session.done() is BatchEditOutcome.Saved)
        assertEquals(listOf(first, second), f.saved.map { it.pageId })
    }

    @Test fun doneIncludesDeselectedPagesAndUsesIndependentAccumulatedTurns() = runTest {
        val f = Fixture()
        val session = f.session()
        f.ids.take(3).forEach(session::toggle)
        session.rotateClockwise()
        session.toggle(f.ids[0])
        session.rotateClockwise()
        session.clearSelection()
        assertEquals(listOf(1, 2, 2, 0), f.ids.map { session.recipes.getValue(it).geometry.outputQuarterTurns })
        val result = session.done() as BatchEditOutcome.Saved
        assertEquals(f.ids.take(3), result.pageIds)
        assertEquals(f.ids.take(3), f.saved.map { it.pageId })
        assertEquals(listOf(1, 2, 2), f.saved.map { it.recipe.geometry.outputQuarterTurns })
    }

    @Test fun aMismatchedBatchReceiptDoesNotProduceACommittedPageHint() = runTest {
        val f = Fixture()
        val session = f.session(initialSelection = setOf(f.ids.first())) { _, _, _ ->
            DocumentMutationResult.Applied(8, listOf(f.ids.last()), UndoId(UUID.randomUUID().toString()))
        }
        session.rotateClockwise()
        assertEquals(BatchEditOutcome.NeedsRefresh, session.done())
    }

    @Test fun documentColorAndStrengthSaveOnlyTheEditedPageWithItsIndependentGeometry() = runTest {
        val f = Fixture()
        val session = f.session()
        val page = f.ids[1]
        session.toggle(page)
        session.rotateClockwise()
        val geometry = session.recipes.getValue(page).geometry
        assertNull(session.chooseLook(BatchLook.DOCUMENT_COLOR))
        assertNull(session.setAppearanceStrength(65))
        session.clearSelection()
        assertTrue(session.done() is BatchEditOutcome.Saved)
        val saved = f.saved.single()
        assertEquals(page, saved.pageId)
        assertEquals(geometry, saved.recipe.geometry)
        assertEquals(AppearanceRecipe.DocumentColorV1(.65), saved.recipe.appearance)
        assertEquals(f.original, session.recipes.getValue(f.ids.first()))
    }

    @Test fun documentColorPresetClearsConversionWithoutCopyingOtherPagesFinishingSettings() {
        val f = Fixture()
        val first = f.original.copy(appearance = AppearanceRecipe.DocumentColorV1(.65), denoise = DenoiseRecipe.BilateralLumaV1(strength = .3))
        val second = f.original.copy(detail = DetailRecipe.LumaDetail7V1(), binary = BinaryRecipe.GrayscaleV1)
        val session = f.session(initialRecipes = listOf(first, second))
        f.ids.take(2).forEach(session::toggle)
        assertNull(session.chooseLook(BatchLook.DOCUMENT_COLOR))
        assertEquals(first, session.recipes.getValue(f.ids[0]))
        assertEquals(second.copy(appearance = AppearanceRecipe.DocumentColorV1(), binary = null), session.recipes.getValue(f.ids[1]))
    }

    @Test fun shadowLookAndStrengthSaveOnlyTheEditedPageEvenAfterItIsDeselected() = runTest {
        val f = Fixture()
        val session = f.session()
        val page = f.ids[1]
        session.toggle(page)
        session.rotateClockwise()
        val geometry = session.recipes.getValue(page).geometry
        assertNull(session.chooseLook(BatchLook.entries.single { it.recipeId == "paper-shadow" }))
        assertNull(session.setAppearanceStrength(60))
        session.clearSelection()
        assertTrue(session.done() is BatchEditOutcome.Saved)
        val saved = f.saved.single()
        assertEquals(page, saved.pageId)
        assertEquals(geometry, saved.recipe.geometry)
        assertEquals(AppearanceRecipe.PaperShadowV1(.6), saved.recipe.appearance)
        assertEquals(f.original, session.recipes.getValue(f.ids.first()))
    }

    @Test fun undoRedoTargetsTheOriginalSelectionAndFourTurnsAreNoOp() = runTest {
        val f = Fixture()
        val session = f.session()
        session.selectAll()
        session.rotateClockwise()
        session.clearSelection()
        session.undo()
        assertTrue(session.recipes.values.all { it == f.original })
        session.redo()
        assertTrue(session.recipes.values.all { it.geometry.outputQuarterTurns == 1 })
        assertTrue(session.selection.isEmpty())
        session.selectAll()
        repeat(3) { session.rotateClockwise() }
        assertEquals(BatchEditOutcome.Unchanged, session.done())
        assertEquals(0, f.saves)
    }

    @Test fun pendingDoneLocksEditsAndConflictKeepsDrafts() = runTest {
        val f = Fixture()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<DocumentMutationResult>()
        val session = f.session { _, _, _ -> entered.complete(Unit); release.await() }
        session.toggle(f.ids[0])
        session.rotateClockwise()
        val saved = async { session.done() }
        entered.await()
        val before = session.recipes
        session.rotateClockwise()
        session.undo()
        session.clearSelection()
        assertFalse(session.cancel())
        assertEquals(BatchEditOutcome.Busy, session.done())
        release.complete(DocumentMutationResult.Conflict(20))
        assertEquals(BatchEditOutcome.Conflict(20), saved.await())
        assertEquals(before, session.recipes)
        assertEquals(setOf(f.ids[0]), session.selection)
    }

    @Test fun selectingAnExistingLookKeepsDifferentTurnsAndAnIncompatiblePageVetoesAll() = runTest {
        val f = Fixture()
        val session = f.session(admit = { page, recipe ->
            if (page == f.ids.last() && recipe.appearance != f.original.appearance)
                OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "test_veto", page.value) else null
        })
        session.toggle(f.ids.first())
        session.rotateClockwise()
        session.selectAll()
        val before = session.recipes
        assertEquals(setOf(f.ids.last()), session.chooseLook(BatchLook.PAPER)?.issues?.keys)
        assertEquals(before, session.recipes)
        session.toggle(f.ids.last())
        assertNull(session.chooseLook(BatchLook.PAPER))
        assertEquals(1, session.recipes.getValue(f.ids.first()).geometry.outputQuarterTurns)
        assertEquals(0, session.recipes.getValue(f.ids[1]).geometry.outputQuarterTurns)
        assertEquals(f.original, session.recipes.getValue(f.ids.last()))
    }

    @Test fun colorBoostAndStrengthPreserveTheSelectedPagesGeometryAndFinishing() = runTest {
        val f = Fixture()
        val first = f.original.copy(
            geometry = f.original.geometry.withOutputQuarterTurns(3),
            detail = DetailRecipe.LumaDetail7V1(),
            binary = BinaryRecipe.GrayscaleV1,
        )
        val session = f.session(initialRecipes = listOf(first), initialSelection = setOf(f.ids[0]))
        val boost = BatchLook.entries.find { it.recipeId == "color-boost" }
        assertNotNull("Color Boost must be available as a batch Look", boost)
        assertNull(session.chooseLook(checkNotNull(boost)))
        assertNull(session.setAppearanceStrength(40))
        assertEquals(first.copy(appearance = AppearanceRecipe.ColorBoostV1(.4), binary = null), session.recipes[f.ids[0]])
        assertEquals(f.original, session.recipes[f.ids[1]])
    }

    @Test fun conflictRequiresAReadbackBeforeAnotherDone() = runTest {
        val f = Fixture()
        var calls = 0
        val session = f.session(initialSelection = setOf(f.ids[0])) { _, _, _ ->
            calls++
            DocumentMutationResult.Conflict(8)
        }
        session.rotateClockwise()
        assertEquals(BatchEditOutcome.Conflict(8), session.done())
        assertEquals(BatchEditOutcome.NeedsRefresh, session.done())
        assertEquals(1, calls)
        assertEquals(1, session.recipes.getValue(f.ids[0]).geometry.outputQuarterTurns)
    }

    @Test fun anUnconfirmedSaveProtectsItsExactDraftFromFurtherCommands() = runTest {
        val f = Fixture()
        val session = f.session(initialSelection = setOf(f.ids[0])) { _, _, _ ->
            throw IllegalStateException("Commit delivery interrupted")
        }
        session.rotateClockwise()
        assertEquals(BatchEditOutcome.NeedsRefresh, session.done())
        val before = session.recipes
        session.undo()
        session.clearSelection()
        session.rotateClockwise()
        assertEquals(before, session.recipes)
        assertEquals(setOf(f.ids[0]), session.selection)
        assertFalse(session.cancel())
        assertEquals(BatchEditOutcome.NeedsRefresh, session.done())
    }

    @Test fun readbackOfUnchangedPagesPreservesTheDraftAndRequiresAnExplicitDoneAtTheNewRevision() = runTest {
        val f = Fixture()
        val revisions = mutableListOf<Long>()
        val session = f.session(initialSelection = setOf(f.ids[0])) { _, revision, changes ->
            revisions += revision
            if (revision == 7L) DocumentMutationResult.Conflict(8)
            else DocumentMutationResult.Applied(9, changes.map { it.pageId }, UndoId(UUID.randomUUID().toString()))
        }
        session.rotateClockwise()
        session.clearSelection()
        assertEquals(BatchEditOutcome.Conflict(8), session.done())
        val latest = f.pages().map { it.copy(documentRevision = 8) }
        assertEquals(BatchReadback.ALBUM_CHANGED, session.reconcile(latest.reversed()))
        assertEquals(BatchReadback.CAN_RETRY, session.reconcile(latest))
        assertEquals(listOf(7L), revisions)
        assertEquals(1, session.recipes.getValue(f.ids[0]).geometry.outputQuarterTurns)
        assertTrue(session.canUndo)
        assertTrue(session.selection.isEmpty())
        assertEquals(f.ids.take(1), (session.done() as BatchEditOutcome.Saved).pageIds)
        assertEquals(BatchEditOutcome.Busy, session.done())
        assertEquals(listOf(7L, 8L), revisions)
    }

    @Test fun readbackAfterUncertainCommitRecognizesTheDraftWithoutReplayingIt() = runTest {
        val f = Fixture()
        val session = f.session(initialSelection = setOf(f.ids[0])) { _, _, _ ->
            throw IllegalStateException("Commit delivery interrupted")
        }
        session.rotateClockwise()
        assertEquals(BatchEditOutcome.NeedsRefresh, session.done())
        val latest = f.pages().map { page ->
            if (page.pageId == f.ids.first()) {
                val rotated = page.recipe.copy(geometry = page.recipe.geometry.withOutputQuarterTurns(1))
                page.copy(documentRevision = 8, recipeRevision = 2, recipe = rotated, recipeHash = RecipeCodec.hash(rotated))
            } else page.copy(documentRevision = 8)
        }
        assertEquals(BatchReadback.ALBUM_CHANGED, session.reconcile(latest.dropLast(1)))
        assertEquals(BatchReadback.MATCHES_DRAFT, session.reconcile(latest))
        assertEquals(BatchEditOutcome.NeedsRefresh, session.done())
    }

    @Test fun latePreviewCannotPublishEvenWhenUndoReturnsToItsRecipe() {
        val f = Fixture()
        val page = f.pages().first()
        val session = f.session(initialSelection = setOf(page.pageId))
        val first = batchPreviewRequest(page, page.recipe, 1)
        assertTrue(session.acceptsPreview(page, first))
        session.rotateClockwise()
        session.undo()
        assertEquals(page.recipe, session.recipes.getValue(page.pageId))
        assertFalse(session.acceptsPreview(page, first))
        val current = batchPreviewRequest(page, page.recipe, session.previewGeneration(page.pageId))
        assertFalse(session.acceptsPreview(page, current.copy(recipeRevision = 2)))
        assertTrue(session.acceptsPreview(page, current))
        session.cancel()
        assertFalse(session.acceptsPreview(page, current))
    }

    @Test fun lookConfirmationReportsOnlyChangedStagesOnTheirOwnPages() {
        val f = Fixture()
        val first = f.original.copy(appearance = AppearanceRecipe.PaperGainV1(), detail = DetailRecipe.LumaDetail7V1())
        val second = f.original.copy(binary = BinaryRecipe.GrayscaleV1)
        val session = f.session(initialRecipes = listOf(first, second), initialSelection = f.ids.toSet())
        assertEquals(BatchValue.Mixed, session.correction())
        assertEquals(mapOf(
            f.ids[0] to listOf(BatchLookField.APPEARANCE, BatchLookField.DETAIL),
            f.ids[1] to listOf(BatchLookField.CONVERSION),
        ), session.lookChanges(BatchLook.NONE))
        assertEquals(first, session.recipes.getValue(f.ids[0]))
        assertEquals(second, session.recipes.getValue(f.ids[1]))
    }

    @Test fun newEditAfterUndoDropsRedoAndCancelDiscardsDeselectedDrafts() {
        val f = Fixture()
        val session = f.session()
        session.toggle(f.ids[0])
        session.rotateClockwise()
        session.toggle(f.ids[1])
        session.rotateClockwise()
        session.undo()
        session.toggle(f.ids[0])
        session.chooseLook(BatchLook.GRAY)
        assertFalse(session.canRedo)
        session.clearSelection()
        assertEquals(2, session.editedCount)
        assertTrue(session.cancel())
        assertTrue(session.recipes.values.all { it == f.original })
        assertEquals(0, f.saves)
    }

    @Test fun neuralPresetsShowTheirCorrectionButRefuseAnArbitraryBatchStrength() = runTest {
        val f = Fixture()
        val light = f.original.copy(appearance = neural(GcdrNetGc.LIGHT))
        val session = f.session(initialSelection = setOf(f.ids[0]), initialRecipes = listOf(light))
        assertEquals(BatchValue.Shared(BatchCorrection(BatchLook.NEURAL_LIGHT)), session.correction())
        assertEquals(BatchValue.Shared(GcdrNetGc.LIGHT), session.appearanceStrength())
        assertFalse(session.canSetAppearanceStrength)
        assertNotNull(session.setAppearanceStrength(50))
        assertEquals(light, session.recipes.getValue(f.ids[0]))
        assertNull(session.chooseLook(BatchLook.NEURAL_MEDIUM))
        assertEquals(neural(GcdrNetGc.MEDIUM), session.recipes.getValue(f.ids[0]).appearance)
        assertEquals(BatchValue.Shared(BatchCorrection(BatchLook.NEURAL_MEDIUM)), session.correction())
    }

    private fun neural(strength: Double) = AppearanceRecipe.ProviderAppearanceV1(
        GcdrNetGc.PROVIDER_ID, GcdrNetGc.CONTRACT_VERSION, GcdrNetGc.ASSET_SHA256,
        GcdrNetGc.VARIANT_ID, GcdrNetGc.PROFILE_SHA256, strength,
    )

    private class Fixture {
        private val document = DocumentId(UUID.randomUUID().toString())
        val ids = List(4) { PageId(UUID.randomUUID().toString()) }
        private val sources = List(ids.size) { SourceId(UUID.randomUUID().toString()) }
        val original = Recipe(geometry = GeometryRecipe.None(SourceBinding("a".repeat(64), PixelSize(3, 2), "synthetic-v1")))
        var saves = 0
        var saved = emptyList<BatchRecipeChange>()

        fun session(admit: (PageId, Recipe) -> OperationError? = { _, _ -> null }, initialSelection: Set<PageId> = emptySet(),
            initialRecipes: List<Recipe> = emptyList(),
            save: suspend (DocumentId, Long, List<BatchRecipeChange>) -> DocumentMutationResult = { target, revision, changes ->
                assertEquals(document, target)
                assertEquals(7, revision)
                saves++
                saved = changes
                DocumentMutationResult.Applied(8, changes.map { it.pageId }, UndoId(UUID.randomUUID().toString()))
            }): BatchEditSession = BatchEditSession(pages(initialRecipes), admit, save, initialSelection)

        fun pages(initialRecipes: List<Recipe> = emptyList()): List<EditablePage> = ids.mapIndexed { index, id ->
            val recipe = initialRecipes.getOrElse(index) { original }
            EditablePage(document, 7, id, sources[index], 1, RecipeCodec.hash(recipe), recipe)
        }
    }
}
