package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import app.pristinepage.ApplicationServices
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.data.model.BatchRecipeChange
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.RoomEditablePages
import app.pristinepage.image.decode.ImageAllocationBudget
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Android context, CPU discovery and the DB adapter are substituted. The store, both policy entry points and repository commands are production code. */
class UvDocPersistenceTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()
    @Test fun availableModelSavesAndItsRemovalRefusesTheNextRevisionWithoutChangingHistory() = runTest {
        val weight = System.getenv("PRISTINEPAGE_UVDOC_ASSET")
        assumeNotNull(weight)
        val budget = ImageAllocationBudget(192L shl 20)
        val models = temp.root.toPath().resolve("models")
        val neural = UvDocHostPlatform.service(models, budget)
        val context = object : ContextWrapper(null) { override fun getApplicationContext(): Context = this }
        val services = ApplicationServices(context, budget, { error("No source import expected") }) { _, _ -> neural }
        val gate = neural.recipeAdmission()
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
        val original = reader.load(fixture.document, page)
        assertEquals(1L, original.recipeRevision)
        assertEquals(4L, original.encodedBytes)
        val learnedPage = original.copy(recipe = bounded, recipeHash = app.pristinepage.core.recipe.RecipeCodec.hash(bounded))
        suspend fun batch() = services.batchRecipeAdmission(listOf(learnedPage)).check(bounded, false)
        assertEquals("uvdoc_geometry_unavailable", batch()?.safeMessageKey)
        neural.importCurvedModel({}) { File(checkNotNull(weight)).inputStream() }
        assertNull(batch())
        assertTrue(fixture.repository.saveRecipe(page, 1, bounded) is SaveRecipeResult.Saved)
        val saved = reader.load(fixture.document, page)
        assertEquals(2L, saved.recipeRevision)
        assertEquals(bounded, saved.recipe)
        val gray = bounded.copy(binary = BinaryRecipe.GrayscaleV1)
        val snapshot = services.batchRecipeAdmission(listOf(saved))
        assertNull(snapshot.check(gray, false))
        val changes = listOf(BatchRecipeChange(page, saved.recipeRevision, gray))
        assertTrue(fixture.repository.applyBatchRecipes(fixture.document, saved.documentRevision, changes) is DocumentMutationResult.Applied)
        val afterBatch = reader.load(fixture.document, page)
        assertEquals(3L, afterBatch.recipeRevision)
        assertEquals(gray, afterBatch.recipe)
        // The open draft has a snapshot, but neither a fresh draft nor an actual write can reuse it after removal.
        val target = models.resolve("paddle-uvdoc-v1-${PaddleUvDoc.SHA256}.asset")
        assertEquals(listOf(target.toFile()), models.toFile().listFiles()!!.toList())
        java.nio.file.Files.delete(target)
        assertTrue(models.toFile().listFiles()!!.isEmpty())
        assertNull(snapshot.check(bounded, false))
        assertEquals("uvdoc_geometry_unavailable", batch()?.safeMessageKey)
        refused(fixture.repository.saveRecipe(page, 3, bounded))
        val retry = fixture.repository.applyBatchRecipes(fixture.document, afterBatch.documentRevision, listOf(BatchRecipeChange(page, 3, bounded)))
        assertEquals("uvdoc_geometry_unavailable", (retry as DocumentMutationResult.Rejected).error.safeMessageKey)
        val reopened = reader.load(fixture.document, page)
        assertEquals(afterBatch, reopened)
        assertEquals("bgr_chw_crop_fit712_rgb8_output_v2", PaddleUvDoc.reference.variantId)
        assertNotEquals(PaddleUvDoc.nativeReference.profileSha256, PaddleUvDoc.reference.profileSha256)
    }
}
