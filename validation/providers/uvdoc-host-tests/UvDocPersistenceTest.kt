package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import app.pristinepage.ApplicationServices
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.pipeline.*
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.*
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.image.export.AlbumJpegQuality
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Android context, CPU discovery and the DB adapter are substituted. The store, both policy entry points and repository commands are production code. */
class UvDocPersistenceTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()

    @Test fun overBudgetNamedJpegCannotFreezeOrPublishAnUncorrectedOriginal() = runTest {
        val f = RepositoryFixture(1, size = PixelSize(2881, 2000))
        val page = f.pageIds.single()
        val recipe = f.initial.copy(geometry = PaddleUvDoc.fullPage(f.binding))
        assertTrue(f.repository.saveRecipe(page, 1, recipe) is SaveRecipeResult.Saved)
        val before = f.metadata.references.toMap()
        val document = f.metadata.documents.values.single()
        val settings = ExportSettings(ExportFormat.JPEG, listOf(PageOutputSettings(page, OutputSpec(f.binding.sourceSize, RenderPurpose.EXPORT))),
            null, AlbumJpegQuality.BALANCED.settings, emptyList(), AlbumExportScope(document.title, listOf(1)))
        val file = temp.newFile("original").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHexString()
        val blob = f.metadata.blobs.values.single().copy(byteSha256 = hash)
        f.metadata.blobs[blob.sourceBlobId] = blob
        val info = SourceInspection("image/png", f.binding.sourceSize, f.binding.sourceSize, 1, null, "srgb-v1", f.binding.sourcePixelHash)
        val original = CommittedSource(f.source, SourceBlobId(blob.sourceBlobId), hash, file.length(), info, file)
        val originals = ScopedCommittedOriginals { id, _, read -> assertEquals(f.source, id); read(original.binding(), file) }
        val scratch = temp.newFolder("jpeg")
        // All render and write phases fit; the retained appearance plus worst-case JPEG readback misses by one byte.
        val encoder = UvDocHostPlatform.admissionEncoder(scratch, originals, ImageAllocationBudget(175_514_212L - 1))
        val profile = AlbumArtifactEncoder.PROFILE
        // Even a rolled-back insert is too late. Reject the first attempted publication on this otherwise empty metadata port.
        val writes = mutableListOf<String>()
        val queries = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExportSnapshotQueries::class.java)) { _, method, _ ->
            writes += method.name
            throw AssertionError("Over-budget named JPEG reached ${method.name}")
        } as ExportSnapshotQueries
        val freeze = RoomExportSnapshots(f.metadata, queries, ExportSourceProof {
            assertEquals(hash, it.blob.byteSha256)
            assertEquals(it.blob.byteCount, file.length())
        }, ExportAdmission(encoder::check), profile.rendererVersion, profile.encodingVersion, profile.backend, profile.precision)
        val activation = LibraryActivation(java.util.UUID.randomUUID().toString(), 1)
        // The app host suite bridges data and image. Use the same internal entry as exportDurably without publishing it as an app API.
        @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
        val failure = runCatching {
            freeze.freezeNamed(f.document, document.documentRevision, settings, activation) { fail("Unexpected committed ticket") }
        }.exceptionOrNull()
        assertTrue("Unexpected export writes $writes; failure: $failure", failure is RepositoryFailure)
        assertEquals(OperationErrorCode.RESOURCE_LIMIT, (failure as RepositoryFailure).error.code)
        assertEquals("export_jpeg_budget", failure.error.safeMessageKey)
        assertTrue(writes.isEmpty())
        assertEquals(before, f.metadata.references)
        assertTrue(scratch.listFiles()!!.isEmpty())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), file.readBytes())
        assertEquals(recipe, f.current(page))
    }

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
