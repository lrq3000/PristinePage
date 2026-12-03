package app.pristinepage.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.ApplicationImports
import app.pristinepage.MainActivity
import app.pristinepage.PristinePageApplication
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.data.model.*
import app.pristinepage.editor.BatchEditViewModel
import app.pristinepage.editor.EditorViewModel
import app.pristinepage.export.ExportPagePlan
import app.pristinepage.export.ExportSize
import app.pristinepage.export.exportOutputs
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.image.export.AlbumJpegQuality
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drive the real overview and batch controls; only the four synthetic input files are seeded. */
@RunWith(AndroidJUnit4::class)
class BatchEditingJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val grid get() = compose.onNodeWithTag("atelier-batch-pages")

    @OptIn(ExperimentalTestApi::class)
    @Test fun changingSelectionSavesAndReopensTheExactPagesWithOneUndo() = runBlocking {
        val fixture = seedAlbum()
        val (graph, doc, inputs, originals) = fixture
        val store = graph.store
        val baseline = fixture.pages()
        val revision = baseline.first().documentRevision
        val settings = ExportSettings(
            ExportFormat.IMAGE_ZIP,
            exportOutputs(baseline.mapIndexed { index, page -> ExportPagePlan(page, index + 1) }, ExportSize.COMPACT),
            null, AlbumJpegQuality.BALANCED.settings, emptyList(),
            AlbumExportScope(store.catalog.load(doc).document.title, listOf(1, 2, 3, 4)),
        )
        val scratch = File(context.cacheDir, "batch-encoder-${UUID.randomUUID()}")
        check(scratch.mkdir())
        val artifact = try {
            store.withDefaultSourceRead { loan ->
                val encoder = AlbumArtifactEncoder(scratch, loan, graph.sourceRenderer.usingDefaultSource(loan), graph.budget)
                store.albumExports.export(doc, revision, settings, AlbumArtifactEncoder.PROFILE, encoder, loan)
            }
        } finally {
            check(scratch.deleteRecursively() && !scratch.exists())
        }
        open(fixture)
        val requiredFont = InstrumentationRegistry.getArguments().getString("batchFontScale")?.toFloat()
        if (requiredFont != null) {
            assertTrue(compose.activity.resources.configuration.fontScale >= requiredFont)
        }
        control("all").performClick()
        val all = control("all")
        val clear = control("clear")
        all.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
        all.assertIsFocused().performKeyInput {
            keyDown(Key.Tab)
            keyUp(Key.Tab)
        }
        clear.assertIsFocused()
        page(inputs[3].pageId).assertIsOn().performClick().assertIsOff()
        control("rotate").performClick()
        page(inputs[0].pageId).assertIsOn().assertTextContains("90° clockwise").performClick()
        control("rotate").performClick()
        control("undo").performClick()
        page(inputs[1].pageId).assertIsOn().assertTextContains("90° clockwise")
        control("redo").performClick()
        page(inputs[1].pageId).assertTextContains("180° clockwise")
        control("correction").performClick()
        compose.onNodeWithTag("atelier-batch-look-color-boost").performScrollTo().performClick()
        compose.onNodeWithTag("atelier-batch-apply-look").performClick()
        page(inputs[1].pageId).assertTextContains("Color Boost")
        page(inputs[2].pageId).performClick().assertIsOff()
        control("correction").performClick()
        compose.onNodeWithTag("atelier-batch-look-paper-shadow").performScrollTo().performClick()
        compose.onNodeWithTag("atelier-batch-apply-look").performClick()
        page(inputs[1].pageId).assertTextContains("Paper shadow")
        page(inputs[2].pageId).performClick().assertIsOn()
        control("correction").performClick()
        compose.onNodeWithTag("atelier-batch-strength").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Select pages with the same correction that supports strength.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("atelier-batch-close-correction").performClick()
        page(inputs[2].pageId).performClick().assertIsOff()
        control("correction").performClick()
        compose.onNodeWithTag("atelier-batch-strength").performScrollTo().performClick()
        compose.onNodeWithTag("atelier-batch-strength-input").performTextReplacement("60")
        compose.onNodeWithTag("atelier-batch-apply-strength").performClick()
        page(inputs[1].pageId).assertTextContains("Strength: 60%")
        control("clear").performClick()
        control("rotate").assertIsNotEnabled()

        compose.activityRule.scenario.recreate()
        page(inputs[1].pageId).assertIsOff().assertTextContains("180° clockwise").assertTextContains("Strength: 60%")
        val preview = "atelier-batch-preview-ready-${inputs[1].pageId.value}"
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(preview, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        witness("draft")
        assertEquals(baseline, fixture.pages())

        val done = compose.onNodeWithTag("atelier-batch-done").assertIsDisplayed().assertIsEnabled()
        val doneBounds = done.getUnclippedBoundsInRoot()
        assertTrue((doneBounds.bottom - doneBounds.top).value >= 48)
        done.performClick()
        val library = library()
        compose.waitUntil(15_000) { library.state.value.document?.document?.documentRevision == revision + 1 }
        compose.onNodeWithTag("document-overview").performScrollToNode(hasTestTag("atelier-batch-undo-saved"))
        compose.onNodeWithTag("atelier-batch-undo-saved").assertIsDisplayed().assertIsEnabled()
        witness("saved")
        val persisted = fixture.pages()
        assertEquals(listOf(1, 2, 2, 0), persisted.map { it.recipe.geometry.outputQuarterTurns })
        assertEquals(listOf(revision + 1), persisted.map { it.documentRevision }.distinct())
        assertEquals(listOf(1L, 1L, 1L, 0L), persisted.zip(baseline) { saved, before -> saved.recipeRevision - before.recipeRevision })
        assertEquals(AppearanceRecipe.PaperShadowV1(.6), persisted[1].recipe.appearance)
        assertEquals(AppearanceRecipe.ColorBoostV1(), persisted[2].recipe.appearance)
        persisted.zip(baseline).forEachIndexed { index, (saved, before) ->
            assertEquals(before.sourceId, saved.sourceId)
            assertEquals(before.recipe.geometry.withOutputQuarterTurns(listOf(1, 2, 2, 0)[index]), saved.recipe.geometry)
            assertEquals(before.recipe.detail, saved.recipe.detail)
            assertEquals(before.recipe.denoise, saved.recipe.denoise)
            assertArrayEquals(originals[index], store.committedSources.load(saved.sourceId).file.readBytes())
        }
        store.albumExports.copy(artifact) { input, _ ->
            assertArrayEquals(artifact.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                MessageDigest.getInstance("SHA-256").digest(input.readBytes()))
        }

        val tile = "original-page-${inputs[1].pageId.value}"
        compose.onNodeWithTag("document-overview").performScrollToNode(hasTestTag(tile))
        compose.onNodeWithTag(tile).performClick()
        val editor = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
        compose.waitUntil(15_000) { editor.session.value?.state?.value?.page == persisted[1] }
        compose.onNodeWithTag("editor-back").performClick()
        compose.onNodeWithTag("document-overview").performScrollToNode(hasTestTag("atelier-batch-undo-saved"))
        compose.onNodeWithTag("atelier-batch-undo-saved").performClick()
        compose.waitUntil(15_000) { library.state.value.document?.document?.documentRevision == revision + 2 }
        compose.onNodeWithTag("atelier-batch-undo-saved").assertDoesNotExist()
        val undone = fixture.pages()
        assertEquals(baseline.map { it.recipe }, undone.map { it.recipe })
        assertEquals(listOf(2L, 2L, 2L, 0L), undone.zip(baseline) { saved, before -> saved.recipeRevision - before.recipeRevision })
        compose.activityRule.scenario.recreate()
        open(fixture)
        for (input in inputs) page(input.pageId).assertIsOff().assertTextContains("0° clockwise")
        witness("reopened")
    }

    @Test fun conflictKeepsDraftAndReadbackAllowsExplicitRetryAfterOnlyTheTitleChanged() = runBlocking {
        val fixture = seedAlbum()
        val (graph, doc, inputs) = fixture
        val accepted = fixture.pages()
        val revision = accepted.first().documentRevision
        open(fixture)
        page(inputs[0].pageId).performClick()
        control("rotate").performClick()
        val renamed = graph.store.documents.renameDocument(doc, revision, "FR-17 renamed ${UUID.randomUUID()}")
        assertTrue(renamed is DocumentMutationResult.Applied)
        compose.onNodeWithTag("atelier-batch-done").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("atelier-batch-check-album").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("atelier-batch-done").assertIsNotEnabled()
        page(inputs[0].pageId).assertIsOn().assertTextContains("90° clockwise")
        assertEquals(accepted.map { it.recipe }, fixture.pages().map { it.recipe })
        witness("conflict")
        control("check-album").performClick()
        compose.waitUntil(10_000) { batch().state.value.album?.document?.documentRevision == revision + 1 }
        assertEquals(accepted.map { it.recipe }, fixture.pages().map { it.recipe })
        compose.onNodeWithTag("atelier-batch-done").assertIsEnabled().performClick()
        val library = library()
        compose.waitUntil(15_000) { library.state.value.document?.document?.documentRevision == revision + 2 }
        assertEquals(listOf(1, 0, 0, 0), fixture.pages().map { it.recipe.geometry.outputQuarterTurns })

        open(fixture)
        control("all").performClick()
        control("rotate").performClick()
        control("cancel").performClick()
        compose.onNodeWithTag("atelier-batch-keep").assertIsEnabled().performClick()
        page(inputs[0].pageId).assertIsOn().assertTextContains("180° clockwise")
        control("cancel").performClick()
        compose.onNodeWithTag("atelier-batch-discard").performClick()
        compose.waitUntil(10_000) { batch().state.value.album == null }
        assertEquals(listOf(1, 0, 0, 0), fixture.pages().map { it.recipe.geometry.outputQuarterTurns })
        assertEquals(revision + 2, fixture.pages().first().documentRevision)
    }

    private fun library() = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
    private fun batch() = compose.runOnUiThread { ViewModelProvider(compose.activity)[BatchEditViewModel::class.java] }

    private fun open(fixture: Fixture) {
        val library = library()
        compose.waitUntil(15_000) { !library.state.value.loading && library.state.value.activation == fixture.graph.activation }
        if (library.state.value.selectedId != fixture.document) {
            compose.runOnUiThread { library.accept(LibraryEvent.Open(fixture.document)) }
            compose.waitUntil(10_000) { library.state.value.document?.document?.documentId == fixture.document }
        }
        compose.onNodeWithTag("atelier-batch-select").assertIsDisplayed().performClick()
        val host = batch()
        compose.waitUntil(15_000) { host.state.value.pages.size == 4 }
    }

    private fun page(id: PageId): SemanticsNodeInteraction {
        val tag = "atelier-batch-page-${id.value}"
        grid.performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).assertIsDisplayed().assertIsToggleable()
    }

    private fun control(name: String): SemanticsNodeInteraction {
        val tag = "atelier-batch-$name"
        if (name in setOf("all", "clear", "rotate", "correction", "check-album")) grid.performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    private suspend fun seedAlbum(): Fixture {
        val graph = (context.applicationContext as PristinePageApplication).services.imports()
        val title = "Synthetic batch ${UUID.randomUUID()}"
        val document = graph.store.documents.createDocument(title)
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
            val imports = graph.photoImports.importProviderReferences(ids.map { "content://${context.packageName}.editor-fixtures/$it" },
                batch.parentId).map { it as IngestResult.Committed }
            return Fixture(graph, document, imports, pngs)
        } finally {
            owned.forEach { check(it.delete() && !it.exists()) }
        }
    }

    private fun witness(phase: String) {
        val id = InstrumentationRegistry.getArguments().getString("batchEvidence") ?: return
        require(id.matches(Regex("[a-f0-9]{12}")))
        val root = File(context.cacheDir, "batch-edit-evidence/$id")
        check(root.isDirectory || root.mkdirs())
        val path = File(root, "$phase.png")
        check(path.createNewFile())
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            path.outputStream().use { check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { screenshot.recycle() }
        Log.i("PristineBatchWitness", "$id $phase")
    }

    private data class Fixture(
        val graph: ApplicationImports,
        val document: DocumentId,
        val inputs: List<IngestResult.Committed>,
        val originals: List<ByteArray>,
    ) {
        suspend fun pages(): List<EditablePage> = inputs.map { graph.store.editablePages.load(document, it.pageId) }
    }
}
