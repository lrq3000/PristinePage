package app.pristinepage

import android.os.Bundle
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.model.*
import app.pristinepage.editor.EditorViewModel
import app.pristinepage.library.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real MainActivity and Default graph. The debug provider supplies only a synthetic input, with no external picker or share. */
@RunWith(AndroidJUnit4::class)
class AlbumDeletionJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun cancelConflictAndReviewedApplyKeepRetainedBytesAndCloseTheAlbum() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nonce = UUID.randomUUID().toString()
        val title = "Synthetic deletion $nonce"
        val dir = File(context.cacheDir, "editor-journey-fixtures")
        check(dir.isDirectory || dir.mkdirs())
        val input = File(dir, "$nonce.png")
        check(input.createNewFile())
        try {
            val png = OriginalPreviewIntegrationTest.asymmetricPng()
            input.writeBytes(png)
            val services = (context.applicationContext as PristinePageApplication).services
            val graph = services.imports()
            val repo = graph.store.documents
            val album = repo.createDocument(title)
            val other = repo.createDocument("Unrelated $nonce")
            val batch = graph.store.imports.beginImport(album, 1, null)
            val imported = graph.photoImports.importProviderReferences(
                listOf("content://${context.packageName}.editor-fixtures/$nonce"), batch.parentId,
            ).single() as IngestResult.Committed
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(10_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(album)) }
            compose.waitUntil(10_000) { library.state.value.document?.document?.documentId == album && !library.state.value.loading }

            fun openConfirmation() {
                compose.onNodeWithTag("album-delete-review").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("album-delete-confirm").fetchSemanticsNodes().isNotEmpty() }
            }
            openConfirmation()
            compose.onNodeWithText("Delete “$title”?").assertExists()
            compose.onNodeWithText("Delete album permanently").assertExists()
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(imported.documentRevision, graph.store.catalog.load(album).document.documentRevision)

            openConfirmation()
            assertTrue(repo.renameDocument(album, imported.documentRevision, "Changed $title") is DocumentMutationResult.Applied)
            compose.onNodeWithTag("album-delete-confirm").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("album-delete-error").fetchSemanticsNodes().isNotEmpty() && !library.state.value.loading }
            assertEquals(album, graph.store.catalog.load(album).document.documentId)

            openConfirmation()
            compose.onNodeWithText("Delete “Changed $title”?").assertExists()
            val savedSelection = compose.runOnUiThread {
                Bundle().also { MainActivity.saveLibraryIdentity(it, library.identity(), allowPendingResult = false) }
            }
            compose.onNodeWithTag("album-delete-confirm").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("album-delete-retained").fetchSemanticsNodes().isNotEmpty() }
            assertNull(library.state.value.selectedId)
            assertFalse(library.state.value.documents.any { it.documentId == album })
            compose.onNodeWithText("Album removed from My scans").assert(SemanticsMatcher.expectValue(
                SemanticsProperties.LiveRegion, LiveRegionMode.Polite,
            ))
            // A new session, with the pre-delete Bundle rather than the live Activity's post-delete selection.
            val restoreScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            try {
                val restored = MainActivity.restoreLibraryIdentity(savedSelection)
                assertEquals(album, restored.selected)
                val cold = compose.runOnUiThread {
                    ImportLibrarySession(ApplicationLibraryActions(context, null, services), restored, restoreScope)
                }
                compose.waitUntil(10_000) {
                    cold.state.value.let { !it.loading && !it.restoringSelection && it.deletedAlbum != null }
                }
                assertNull(cold.state.value.selectedId)
                assertFalse(cold.state.value.documents.any { it.documentId == album })
                assertNull(cold.state.value.deletionReview)
            } finally { restoreScope.cancel() }
            assertTrue(runCatching { graph.store.catalog.load(album) }.exceptionOrNull() is RepositoryFailure)
            assertEquals(other, graph.store.catalog.load(other).document.documentId)
            assertArrayEquals(png, graph.store.committedSources.load(imported.sourceId).file.readBytes())
            assertArrayEquals(png, input.readBytes())
        } finally {
            check(input.delete() && !input.exists())
        }
    }

    @Test fun anAlreadyOpenEditorCannotReadOrSaveAgainAfterTheAlbumIsRemoved() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nonce = UUID.randomUUID().toString()
        val dir = File(context.cacheDir, "editor-journey-fixtures")
        check(dir.isDirectory || dir.mkdirs())
        val input = File(dir, "$nonce.png")
        check(input.createNewFile())
        try {
            input.writeBytes(OriginalPreviewIntegrationTest.asymmetricPng())
            val services = (context.applicationContext as PristinePageApplication).services
            val graph = services.imports()
            val album = graph.store.documents.createDocument("Synthetic open editor $nonce")
            val batch = graph.store.imports.beginImport(album, 1, null)
            val scan = graph.photoImports.importProviderReferences(
                listOf("content://${context.packageName}.editor-fixtures/$nonce"), batch.parentId,
            ).single() as IngestResult.Committed
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(10_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(album)) }
            compose.waitUntil(10_000) { library.state.value.document?.pages?.singleOrNull()?.pageId == scan.pageId }
            compose.onNodeWithTag("original-page-${scan.pageId.value}").performClick()
            val editor = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
            compose.waitUntil(10_000) { editor.session.value?.preview?.value?.display != null }
            val identity = app.pristinepage.editor.EditorIdentity(album, scan.pageId, graph.activation)
            val page = services.loadDefaultEditorPage(identity)
            val review = graph.store.documents.prepareDocumentDeletion(album, scan.documentRevision)
            assertTrue(graph.store.documents.deleteDocument(album, review.documentRevision, review.confirmationId) is DocumentMutationResult.Applied)
            assertTrue(runCatching { services.originalDefaultEditor(identity, page.sourceId.value).close() }.exceptionOrNull() is RepositoryFailure)
            assertTrue(runCatching { services.saveDefaultEditorPage(identity, page.recipeRevision, page.recipe) }.exceptionOrNull() is RepositoryFailure)
        } finally {
            check(input.delete() && !input.exists())
        }
    }
}
