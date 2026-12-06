package app.pristinepage.data

import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.ProviderReference
import app.pristinepage.core.pipeline.RectPx
import app.pristinepage.data.model.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RecipeRevisionTest {
    @Test fun exactUvdocReferenceSurvivesSavingAndDifferentIdentitiesCannotReplaceIt() = runTest {
        val f = RepositoryFixture()
        val page = f.pageIds.first()
        val size = f.binding.sourceSize
        val reference = ProviderReference("paddle_uvdoc_image_source_v1", 1,
            "54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6", "bgr_chw_crop_native_rgb8_output_v1",
            java.security.MessageDigest.getInstance("SHA-256").digest(
                "UVDoc:v1:BGR01:NCHW:crop-native:internal-linear-align-corners-712x488:CHW-BGR255-truncate-RGB8:half-pixel-clamp:CPU-FP32".encodeToByteArray()
            ).toHexString())
        val geometry = GeometryRecipe.RoughCropDewarp(f.binding, RectPx(0, 0, size.width, size.height), reference)
        val recipe = f.initial.copy(geometry = geometry)
        assertTrue(f.repository.saveRecipe(page, 1, recipe) is SaveRecipeResult.Saved)
        assertEquals(recipe, f.current(page))
        val reopened = app.pristinepage.data.repository.RoomEditablePages(f.metadata, f.metadata).load(f.document, page)
        assertEquals(recipe, reopened.recipe)
        assertEquals(2L, reopened.recipeRevision)
        for (different in listOf(reference.copy(assetSha256 = "0".repeat(64)), reference.copy(profileSha256 = "0".repeat(64)),
                reference.copy(contractVersion = 2), reference.copy(variantId = "other"), reference.copy(providerId = "other"))) {
            assertTrue(f.repository.saveRecipe(page, 2, recipe.copy(geometry = geometry.copy(provider = different))) is SaveRecipeResult.Rejected)
            assertEquals(recipe, f.current(page))
        }
    }

    @Test fun createDocumentKeepsNormalizedTitlePrivateAndRejectsInvalidMetadata() = runTest {
        val f = RepositoryFixture()
        val id = f.repository.createDocument("  Receipt / draft  ")
        val row = f.metadata.documents[id.value]!!
        assertEquals("Receipt / draft", row.title); assertEquals(1L, row.documentRevision)
        assertEquals("ACTIVE", row.lifecycle); assertFalse(id.value.contains("Receipt"))
        for (bad in listOf("  ", "x".repeat(161), "\uD800")) {
            try { f.repository.createDocument(bad); fail("Invalid title committed") }
            catch (failure: RepositoryFailure) { assertEquals(OperationErrorCode.INVALID_INPUT, failure.error.code) }
        }
        assertEquals(2, f.metadata.documents.size)
    }

    @Test fun saveRecipeCompareAndSwapRejectsStaleRevision() = runTest {
        val f = RepositoryFixture(); val page = f.pageIds[0]
        val saved = f.repository.saveRecipe(page, 1, f.turned(1)) as SaveRecipeResult.Saved
        assertEquals(2L, saved.recipeRevision); assertEquals(2L, saved.documentRevision)
        val conflict = f.repository.saveRecipe(page, 1, f.turned(2)) as SaveRecipeResult.Conflict
        assertEquals(2L, conflict.actualRevision)
        assertEquals(1, f.current(page).geometry.outputQuarterTurns)
        assertEquals(3, f.metadata.recipes.size)
    }

    @Test fun sourceBindingMismatchCannotReplaceAcceptedHistory() = runTest {
        val f = RepositoryFixture(); val page = f.pageIds[0]
        val wrong = f.initial.copy(geometry = GeometryRecipe.None(f.binding.copy(sourcePixelHash = "b".repeat(64))))
        assertTrue(f.repository.saveRecipe(page, 1, wrong) is SaveRecipeResult.Rejected)
        assertEquals(1L, f.metadata.documents[f.document.value]!!.documentRevision)
        assertEquals(2, f.metadata.recipes.size); assertEquals(0, f.current(page).geometry.outputQuarterTurns)
    }

    @Test fun duplicateSharesSourceButEditsIndependentHistory() = runTest {
        val f = RepositoryFixture(); val original = f.pageIds[0]
        val duplicated = f.repository.duplicatePage(original, 1) as DocumentMutationResult.Applied
        val added = duplicated.affectedPageIds.single()
        assertNotEquals(original, added)
        assertEquals(f.source.value, f.metadata.pages[added.value]!!.sourceId)
        assertEquals(listOf(0, 1, 2), f.metadata.activePages(f.document.value).map { it.ordinal })
        val saved = f.repository.saveRecipe(added, 1, f.turned(3)) as SaveRecipeResult.Saved
        assertEquals(2L, saved.recipeRevision); assertEquals(0, f.current(original).geometry.outputQuarterTurns)
        assertEquals(3, f.current(added).geometry.outputQuarterTurns)
        assertEquals(f.metadata.countSourceReferences(f.source.value), f.metadata.sources[f.source.value]!!.refCount)
    }

    @Test fun futureStoredRecipeRemainsReadOnlyAndBytePreserved() = runTest {
        val f = RepositoryFixture(); val page = f.pageIds[0]
        val future = "opaque future recipe bytes".toByteArray()
        f.metadata.recipes[page.value to 1L] = f.metadata.recipes[page.value to 1L]!!.copy(recipeSchemaVersion = 99, canonicalRecipe = future)
        val result = f.repository.saveRecipe(page, 1, f.turned(1)) as SaveRecipeResult.Rejected
        assertEquals(OperationErrorCode.UNSUPPORTED_VERSION, result.error.code)
        assertArrayEquals(future, f.metadata.recipes[page.value to 1L]!!.canonicalRecipe)
        assertEquals(1L, f.metadata.pages[page.value]!!.currentRecipeRevision)
        assertEquals(1L, f.metadata.documents[f.document.value]!!.documentRevision)
    }

    @Test fun documentChangesDuringAdmissionAreRecheckedWithoutLostRename() = runTest {
        lateinit var f: RepositoryFixture
        f = RepositoryFixture(admission = { _, _ ->
            val doc = f.metadata.documents[f.document.value]!!
            f.metadata.documents[f.document.value] = doc.copy(title = "Changed separately", documentRevision = 2)
            null
        })
        val result = f.repository.saveRecipe(f.pageIds[0], 1, f.turned(1)) as SaveRecipeResult.Saved
        assertEquals(3L, result.documentRevision)
        assertEquals("Changed separately", f.metadata.documents[f.document.value]!!.title)
    }
}
