package app.pristinepage.data.library

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.db.DocumentRow
import app.pristinepage.data.db.PageRow
import app.pristinepage.data.db.RecipeRevisionRow
import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.db.SourceRow
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.AtelierPageWitness
import app.pristinepage.data.repository.AtelierPublicationReceipt
import app.pristinepage.data.repository.AtelierSavedPages
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FrozenSelectedAtelierDraftTest {
    @Test fun reviewDigestBindsTheExactAsciiReceiptAndAppendTarget() {
        val page = PageId(id(2))
        val receipt = AtelierPublicationReceipt(2, DocumentId(id(1)), listOf(AtelierPageWitness(page, 1, "a".repeat(64))), listOf(page))
        val target = SelectedAtelierAppendTarget(DocumentId(id(10)), 21)
        assertEquals("f73cdee15f4a84beec6c2a994d0757652158b4e3e1e6cc1a3b9a78c8629ea8a5",
            FrozenSelectedAtelierDraft.reviewSha256(null, receipt))
        assertEquals("53cc6f5fc216cc141efee294da86e5a44333895aee75a6d2746c29bcfdb9a2df",
            FrozenSelectedAtelierDraft.reviewSha256(target, receipt))
    }

    @Test fun reviewedRecipeBytesMustMatchThePublishedRecipeEvenWithAnExactSuppliedHash() = fixture {
        val differentRecipe = Recipe(geometry = GeometryRecipe.None(geometry.source, outputQuarterTurns = 1))
        expectIo { admit(page.copy(recipe = differentRecipe)).close() }
    }

    @Test fun admittedOriginalIsBorrowedOnlyForTheClosedSnapshotCallback() = fixture {
        val frozen = admit()
        val leaked = frozen.openOriginal(blob.sourceBlobId)
        try {
            assertEquals(listOf(page.pageId), frozen.receipt.saved)
            expectIo { frozen.openOriginal(id(9)) }
            expectIo { frozen.requireClosedStreams() }
        } finally {
            frozen.close()
        }
        expectIo { leaked.read() }
        expectIo { frozen.openOriginal(blob.sourceBlobId) }
    }

    @Test fun sameLengthPrivateByteDriftWithholdsTheSnapshot() = fixture {
        admit().use { frozen ->
            frozen.verifyOriginals()
            Files.write(path, "SCAN".toByteArray())
            expectIo { frozen.verifyOriginals() }
            assertArrayEquals("SCAN".toByteArray(), Files.readAllBytes(path))
        }
    }

    @Test fun appendTargetAndPrivateAlbumAreSeparateReceiptValues() = fixture {
        val target = SelectedAtelierAppendTarget(DocumentId(id(10)), 21)
        admit(appendTarget = target).use { frozen ->
            assertEquals(target, frozen.appendTarget)
            assertEquals(page.documentId, frozen.receipt.document)
            assertEquals(page.documentId.value, frozen.snapshot.albums.single().row.documentId)
        }
        expectIo { admit(appendTarget = target, displayedTarget = null).close() }
    }

    private class Fixture(root: Path) {
        val files = SourceFiles(root.toFile())
        val geometry = GeometryRecipe.None(SourceBinding("b".repeat(64), PixelSize(2, 2), "fixture-conversion"))
        private val recipe = Recipe(geometry = geometry)
        val page = EditablePage(DocumentId(id(1)), 4, PageId(id(2)), SourceId(id(3)), 1, RecipeCodec.hash(recipe), recipe)
        val blob = SourceBlobRow(id(4), "59ad1b2fc74287ded1bba7af67765d23ad4a49f1ae51902cc2ed3f8ebee96cfa", 4,
            "image/png", 2, 2, "sources/${id(4)}/original.bin", "READY", 1, id(5), 1)
        val path: Path = files.finalFile(blob.sourceBlobId).toPath()
        private val snapshot = RoomLibrarySavedCatalog.Snapshot(listOf(RoomLibrarySavedCatalog.Album(
            DocumentRow(page.documentId.value, "Reviewed draft", 4, "ACTIVE", 1, 1, null),
            listOf(RoomLibrarySavedCatalog.Page(PageRow(page.pageId.value, page.documentId.value, page.sourceId.value,
                1, "ACTIVE", 0, null, 1), "Scan.png",
                listOf(RecipeRevisionRow(page.pageId.value, 1, page.sourceId.value, 1, RecipeCodec.encode(recipe), page.recipeHash, null, 1)),
                savedOcr = null)),
        )), listOf(SourceRow(page.sourceId.value, blob.sourceBlobId, "b".repeat(64), 2, 2, 1, "fixture-conversion",
            null, 2, "READY", 1)), listOf(blob), emptyList())
        private val generation = LibraryGeneration(id(6), id(7), null, 8, LibraryObjectTransfer.ObjectId("c".repeat(64), 4096))
        private val grant = LibraryFolderGrantRecord(id(8), "content://com.android.externalstorage.documents/tree/primary%3AFixture", 3)
        private val issuing = LocalSelectedLibraryAuthority.Selected.Folder(
            ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Folder(grant.grantId, generation.id, "d".repeat(64)),
                ActiveLibraryFence.Identity(generation.libraryId, 2)), grant, generation)

        init {
            Files.createDirectories(path.parent)
            Files.write(path, "scan".toByteArray())
        }

        fun admit(
            reviewed: EditablePage = page, appendTarget: SelectedAtelierAppendTarget? = null,
            displayedTarget: DocumentId? = appendTarget?.documentId,
        ): FrozenSelectedAtelierDraft = FrozenSelectedAtelierDraft.admit(
            issuing, AtelierDraftView(id(9), 2, displayedTarget, true, 2, page.pageId, null, emptyList()),
            listOf(reviewed), AtelierSavedPages(page.documentId, listOf(page.pageId)), snapshot, files, appendTarget,
        ) {}
    }

    private fun fixture(action: suspend Fixture.() -> Unit) {
        val root = Files.createTempDirectory("selected-atelier-frozen-test-").toRealPath()
        try {
            runBlocking { Fixture(root).action() }
        } finally {
            check(root.toFile().deleteRecursively() && Files.notExists(root))
        }
    }

    private suspend fun expectIo(action: suspend () -> Unit) {
        try {
            action()
            error("Expected exact draft admission to refuse")
        } catch (_: IOException) { /* The caller owns the retained fixture. */ }
    }

    private companion object {
        fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"
    }
}
