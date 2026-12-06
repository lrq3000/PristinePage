package app.pristinepage.data

import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.RoomEditablePages
import app.pristinepage.image.render.ClassicalRecipeAdmission
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** Real save admission, repository, canonical bytes and reopen; the DB port and the installed-capability observation are the only substitutes. */
class UvDocPersistenceTest {
    @Test fun availableModelSavesAndItsRemovalRefusesTheNextRevisionWithoutChangingHistory() = runTest {
        var available = false
        val gate = ClassicalRecipeAdmission { available }
        val fixture = RepositoryFixture(admission = gate::check)
        val page = fixture.pageIds.first()
        val reader = RoomEditablePages(fixture.metadata, fixture.metadata)
        val bounded = fixture.initial.copy(geometry = PaddleUvDoc.fullPage(fixture.binding))
        fun refused(result: SaveRecipeResult) {
            val error = (result as SaveRecipeResult.Rejected).error
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, error.code)
            assertEquals("uvdoc_geometry_unavailable", error.safeMessageKey)
        }
        refused(fixture.repository.saveRecipe(page, 1, bounded))
        assertEquals(1L, reader.load(fixture.document, page).recipeRevision)
        available = true
        assertTrue(fixture.repository.saveRecipe(page, 1, bounded) is SaveRecipeResult.Saved)
        available = false
        refused(fixture.repository.saveRecipe(page, 2, bounded.copy(binary = BinaryRecipe.GrayscaleV1)))
        val reopened = reader.load(fixture.document, page)
        assertEquals(2L, reopened.recipeRevision)
        assertEquals(bounded, reopened.recipe)
        assertEquals("bgr_chw_crop_fit712_rgb8_output_v2", PaddleUvDoc.reference.variantId)
        assertNotEquals(PaddleUvDoc.nativeReference.profileSha256, PaddleUvDoc.reference.profileSha256)
    }
}
