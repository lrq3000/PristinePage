package app.pristinepage.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.ApplicationImports
import app.pristinepage.MainActivity
import app.pristinepage.PristinePageApplication
import app.pristinepage.data.model.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the visible per-page overflow: duplicate, adjacent move, remove with confirmation and Undo.
 * The seed is four synthetic pages; the repository is the same one the editor and batch use.
 */
@RunWith(AndroidJUnit4::class)
class PageCommandsJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val grid get() = compose.onNodeWithTag("document-overview")

    @Test fun duplicateMoveRemoveAndUndoReachTheDurableAlbum() = runBlocking {
        val fixture = seedAlbum()
        val (graph, document) = fixture
        val baseline = graph.store.catalog.load(document)
        val ids = baseline.pages.map { it.pageId }
        val library = openOverview(fixture)
        var revision = baseline.document.documentRevision

        // Duplicate inserts the copy immediately after its source and shares the immutable source.
        actions(ids[1])
        compose.onNodeWithTag("page-action-duplicate-${ids[1].value}").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-command-undo").fetchSemanticsNodes().isNotEmpty() }
        val duplicated = awaitRevision(graph, document, revision)
        revision = duplicated.document.documentRevision
        assertEquals(5, duplicated.pages.size)
        assertEquals(ids[1], duplicated.pages[1].pageId)
        assertEquals(duplicated.pages[1].sourceId, duplicated.pages[2].sourceId)
        assertNotEquals(ids[1], duplicated.pages[2].pageId)
        noticeUndo()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-command-undo").fetchSemanticsNodes().isEmpty() }
        val duplicateUndone = awaitRevision(graph, document, revision)
        revision = duplicateUndone.document.documentRevision
        assertEquals(ids, duplicateUndone.pages.map { it.pageId })

        // Adjacent move keeps stable IDs and reverses exactly.
        actions(ids[2])
        compose.onNodeWithTag("page-action-earlier-${ids[2].value}").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-command-undo").fetchSemanticsNodes().isNotEmpty() }
        val moved = awaitRevision(graph, document, revision)
        revision = moved.document.documentRevision
        assertEquals(listOf(ids[0], ids[2], ids[1], ids[3]), moved.pages.map { it.pageId })
        dismissNotice()
        actions(ids[2])
        compose.onNodeWithTag("page-action-later-${ids[2].value}").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-command-undo").fetchSemanticsNodes().isNotEmpty() }
        val restored = awaitRevision(graph, document, revision)
        revision = restored.document.documentRevision
        assertEquals(ids, restored.pages.map { it.pageId })
        dismissNotice()

        // Removal is confirmed; Cancel is a real no-write exit.
        actions(ids[1])
        compose.onNodeWithTag("page-action-remove-${ids[1].value}").performClick()
        compose.onNodeWithTag("page-remove-keep").assertIsDisplayed().performClick()
        assertEquals(ids, graph.store.catalog.load(document).pages.map { it.pageId })
        actions(ids[1])
        compose.onNodeWithTag("page-action-remove-${ids[1].value}").performClick()
        compose.onNodeWithTag("page-remove-confirm").assertIsDisplayed().performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-command-undo").fetchSemanticsNodes().isNotEmpty() }
        val removed = awaitRevision(graph, document, revision)
        revision = removed.document.documentRevision
        assertEquals(listOf(ids[0], ids[2], ids[3]), removed.pages.map { it.pageId })
        noticeUndo()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-command-undo").fetchSemanticsNodes().isEmpty() }
        val removeUndone = awaitRevision(graph, document, revision)
        assertEquals(ids, removeUndone.pages.map { it.pageId })
        assertEquals(4, removeUndone.pages.size)
        assertEquals(4, library.state.value.document?.pages?.size)
        fixture.assertSourcesUnchanged()
    }

    @Test fun aStaleCommandAsksForRefreshInsteadOfOverwritingNewerWork() = runBlocking {
        val fixture = seedAlbum()
        val (graph, document) = fixture
        val baseline = graph.store.catalog.load(document)
        val ids = baseline.pages.map { it.pageId }
        val library = openOverview(fixture)
        val revision = baseline.document.documentRevision
        // Another writer changes the album after the grid captured its overview.
        assertTrue(graph.store.documents.renameDocument(document, revision, "Synthetic renamed ${UUID.randomUUID()}") is DocumentMutationResult.Applied)
        actions(ids[1])
        compose.onNodeWithTag("page-action-duplicate-${ids[1].value}").performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("page-command-refresh").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(revision + 1, graph.store.catalog.load(document).document.documentRevision)
        refreshNotice()
        compose.waitUntil(20_000) { library.state.value.document?.document?.documentRevision == revision + 1 }
        actions(ids[1])
        compose.onNodeWithTag("page-action-duplicate-${ids[1].value}").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-command-undo").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(ids[1], graph.store.catalog.load(document).pages[1].pageId)
        fixture.assertSourcesUnchanged()
    }

    private suspend fun seedAlbum(): Fixture {
        val graph = (context.applicationContext as PristinePageApplication).services.imports()
        val document = graph.store.documents.createDocument("Synthetic page commands ${UUID.randomUUID()}")
        val batch = graph.store.imports.beginImport(document, 1, null)
        val root = File(context.cacheDir, "editor-journey-fixtures")
        check(root.isDirectory || root.mkdirs())
        val ids = List(4) { UUID.randomUUID().toString() }
        val owned = mutableListOf<File>()
        try {
            for ((index, id) in ids.withIndex()) {
                val file = File(root, "$id.png")
                check(file.createNewFile())
                owned.add(file)
                val bitmap = Bitmap.createBitmap(112, 80 + index * 8, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.rgb(220 - index * 10, 222 - index * 10, 226 - index * 10))
                    Canvas(bitmap).drawRect(8f, 9f, 34f, 27f, Paint().apply { color = Color.BLUE })
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            }
            val pngs = owned.map(File::readBytes)
            val imports = graph.photoImports.importProviderReferences(
                ids.map { "content://${context.packageName}.editor-fixtures/$it" }, batch.parentId,
            ).map { it as IngestResult.Committed }
            return Fixture(graph, document, imports, pngs)
        } finally {
            owned.forEach { check(it.delete() && !it.exists()) }
        }
    }

    private fun openOverview(fixture: Fixture): LibrarySession {
        val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
        compose.waitUntil(20_000) { !library.state.value.loading && library.state.value.activation == fixture.graph.activation }
        if (library.state.value.selectedId != fixture.document) {
            compose.runOnUiThread { library.accept(LibraryEvent.Open(fixture.document)) }
        }
        compose.waitUntil(20_000) { library.state.value.document?.document?.documentId == fixture.document }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-actions-${fixture.inputs.first().pageId.value}").fetchSemanticsNodes().isNotEmpty() }
        return library
    }

    private suspend fun awaitRevision(graph: ApplicationImports, document: DocumentId, previous: Long): DocumentOverview {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            val current = graph.store.catalog.load(document)
            if (current.document.documentRevision > previous) return current
            kotlinx.coroutines.delay(50)
        }
        throw AssertionError("The album did not reach a revision newer than $previous")
    }

    private fun noticeUndo() {
        grid.performScrollToNode(hasTestTag("page-command-undo"))
        compose.onNodeWithTag("page-command-undo").assertIsDisplayed().performClick()
    }

    private fun dismissNotice() {
        grid.performScrollToNode(hasTestTag("page-command-dismiss"))
        compose.onNodeWithTag("page-command-dismiss").assertIsDisplayed().performClick()
    }

    private fun refreshNotice() {
        grid.performScrollToNode(hasTestTag("page-command-refresh"))
        compose.onNodeWithTag("page-command-refresh").assertIsDisplayed().performClick()
    }

    private fun actions(pageId: PageId) {
        val tag = "page-actions-${pageId.value}"
        grid.performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    private data class Fixture(
        val graph: ApplicationImports,
        val document: DocumentId,
        val inputs: List<IngestResult.Committed>,
        val originals: List<ByteArray>,
    ) {
        suspend fun assertSourcesUnchanged() {
            for ((index, input) in inputs.withIndex()) {
                val page = graph.store.catalog.load(document).pages.first { it.pageId == input.pageId }
                val bytes = graph.store.committedSources.load(page.sourceId).file.readBytes()
                assertArrayEquals("source ${index + 1} bytes changed", originals[index], bytes)
            }
        }
    }
}


