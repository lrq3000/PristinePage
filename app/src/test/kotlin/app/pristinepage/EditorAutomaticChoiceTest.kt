package app.pristinepage

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.editor.EditorActions
import app.pristinepage.editor.EditorAutomaticChoice
import app.pristinepage.editor.EditorSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorAutomaticChoiceTest {
    private val document = DocumentId("00000000-0000-0000-0000-000000000001")
    private val pageId = PageId("00000000-0000-0000-0000-000000000002")
    private val sourceId = SourceId("00000000-0000-0000-0000-000000000003")
    private val binding = SourceBinding("a".repeat(64), PixelSize(3, 2), "fixture-srgb-v1")
    private val recipe = Recipe(geometry = GeometryRecipe.None(binding))
    private val page = EditablePage(document, 5, pageId, sourceId, 7, RecipeCodec.hash(recipe), recipe)

    private class Actions(private val page: EditablePage) : EditorActions {
        override suspend fun load(documentId: DocumentId, pageId: PageId): EditablePage = page
        override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult =
            SaveRecipeResult.Saved(pageId, expectedRevision + 1, 6, RecipeCodec.hash(recipe))
    }

    private class Renderer : RenderCoordinator {
        override suspend fun render(request: RenderRequest): RenderResult {
            val size = request.output.size
            return RenderResult(request, RenderStatus.OK,
                RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3) { 40 }),
                emptyList(), emptyList())
        }
    }

    private fun session(scope: kotlinx.coroutines.CoroutineScope, choices: MutableList<EditorAutomaticChoice>) =
        EditorSession(document.value, pageId.value, Actions(page), Renderer(), scope,
            onAutomaticChoice = { choices += it })

    @Test fun aConfirmedLookChoiceEmitsOnlyPhotometricStagesAndWholeImageEmitsTheGeometryMethod() = runTest {
        val choices = mutableListOf<EditorAutomaticChoice>()
        val session = session(this, choices)
        advanceUntilIdle()
        session.chooseLook("document-color")
        advanceUntilIdle()
        val appearance = choices.last() as EditorAutomaticChoice.Appearance
        assertEquals(AppearanceRecipe.DocumentColorV1(), appearance.recipe.appearance)
        assertEquals(recipe.geometry, appearance.recipe.geometry)

        session.resetShape()
        advanceUntilIdle()
        val geometry = choices.last() as EditorAutomaticChoice.Geometry
        assertEquals(AutomaticGeometryChoice.WHOLE_IMAGE, geometry.choice)
        session.close()
    }

    @Test fun aPlainDraftEditDoesNotPretendToBeAConfirmedChoice() = runTest {
        val choices = mutableListOf<EditorAutomaticChoice>()
        val session = session(this, choices)
        advanceUntilIdle()
        session.edit(recipe.copy(appearance = AppearanceRecipe.PaperShadowV1()))
        advanceUntilIdle()
        assertTrue(choices.isEmpty())
        session.close()
    }
}
