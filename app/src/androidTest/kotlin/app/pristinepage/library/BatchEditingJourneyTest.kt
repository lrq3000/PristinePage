package app.pristinepage.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.ApplicationImports
import app.pristinepage.MainActivity
import app.pristinepage.PristinePageApplication
import app.pristinepage.R
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.NamedAlbumExports
import app.pristinepage.data.repository.NamedExportRequest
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
        val library = openOverview(fixture)
        val overview = checkNotNull(library.state.value.document)
        val review = checkNotNull(AlbumExportReview.prepare(overview, selection = null))
        val services = (context.applicationContext as PristinePageApplication).services
        val plans = services.loadDefaultAlbumExport(graph.activation, review)
        val settings = ExportSettings(
            ExportFormat.IMAGE_ZIP, exportOutputs(plans, ExportSize.COMPACT), null,
            AlbumJpegQuality.BALANCED.settings, emptyList(),
            AlbumExportScope(review.albumTitle, plans.map { it.position }),
        )
        // Freeze the baseline through the same activation-bound Generate operation as the album UI.
        val artifact = services.generateDefaultAlbumExport(graph.activation, review, settings, NamedExportRequest())
        val ticket = checkNotNull(artifact.ticket)
        open(fixture)
        val requiredFont = InstrumentationRegistry.getArguments().getString("batchFontScale")?.toFloat()
        if (requiredFont != null) {
            assertTrue(compose.activity.resources.configuration.fontScale >= requiredFont)
        }
        control("all").performClick()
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
        compose.waitUntil(15_000) { library.state.value.document?.document?.documentRevision == revision + 1 }
        compose.onNodeWithTag("document-overview").performScrollToNode(hasTestTag("atelier-batch-undo-saved"))
        compose.onNodeWithTag("atelier-batch-undo-saved").assertIsDisplayed().assertIsEnabled()
        witness("saved")
        val persisted = fixture.pages()
        assertEquals(listOf(1, 2, 2, 0), persisted.map { it.recipe.geometry.outputQuarterTurns })
        assertEquals(listOf(revision + 1), persisted.map { it.documentRevision }.distinct())
        assertEquals(listOf(1L, 1L, 1L, 0L), persisted.zip(baseline) { saved, before -> saved.recipeRevision - before.recipeRevision })
        assertEquals(baseline[3].copy(documentRevision = revision + 1), persisted[3])
        assertEquals(AppearanceRecipe.PaperShadowV1(.6), persisted[1].recipe.appearance)
        assertEquals(AppearanceRecipe.ColorBoostV1(), persisted[2].recipe.appearance)
        persisted.zip(baseline).forEachIndexed { index, (saved, before) ->
            assertEquals(before.sourceId, saved.sourceId)
            assertEquals(before.recipe.geometry.withOutputQuarterTurns(listOf(1, 2, 2, 0)[index]), saved.recipe.geometry)
            assertEquals(before.recipe.detail, saved.recipe.detail)
            assertEquals(before.recipe.denoise, saved.recipe.denoise)
            assertArrayEquals(originals[index], store.committedSources.load(saved.sourceId).file.readBytes())
        }
        val reopenedArtifact = services.reopenDefaultNamedExport(ticket)
        assertEquals(artifact.artifactId, reopenedArtifact.artifactId)
        store.albumExports.copy(reopenedArtifact) { input, _ ->
            assertArrayEquals(artifact.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                MessageDigest.getInstance("SHA-256").digest(input.readBytes()))
        }
        // An external witness can stop here and verify this exact saved album in a new OS process.
        if (InstrumentationRegistry.getArguments().getString("batchLeaveSaved") == "true") {
            val id = checkNotNull(InstrumentationRegistry.getArguments().getString("batchEvidence"))
            Log.i("PristineBatchWitness", "$id cold-checkpoint ${doc.value} ${android.os.Process.myPid()}")
            return@runBlocking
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

    @OptIn(ExperimentalTestApi::class)
    @Test fun keyboardTabMovesFromSelectAllToClearSelection() = runBlocking {
        val fixture = seedAlbum()
        open(fixture)
        val requiredFont = InstrumentationRegistry.getArguments().getString("batchFontScale")?.toFloat()
        if (requiredFont != null) {
            assertTrue(compose.activity.resources.configuration.fontScale >= requiredFont)
        }
        control("all").performClick()
        page(fixture.inputs.first().pageId)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn()
        control("done").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        // A fresh Android window starts in touch mode; explicitly enter keyboard mode before requesting non-touch focus.
        val startedInTouchMode = compose.runOnUiThread { compose.activity.window.decorView.isInTouchMode }
        try {
            if (startedInTouchMode) instrumentation.setInTouchMode(false)
            compose.waitUntil(5_000) {
                !compose.runOnUiThread { compose.activity.window.decorView.isInTouchMode }
            }
            val all = control("all")
            all.performSemanticsAction(SemanticsActions.RequestFocus) {
                assertTrue("Select all must accept focus in keyboard mode", it())
            }
            all.assertIsFocused().performKeyInput {
                keyDown(Key.Tab)
                keyUp(Key.Tab)
            }
            control("clear").assertIsFocused()
            witness("keyboard-focus")
        } finally {
            if (startedInTouchMode) instrumentation.setInTouchMode(true)
        }
    }

    @Test fun removedEditedPageRequiresCheckAlbumAndRetainsTheDraft() = runBlocking {
        val fixture = seedAlbum()
        val (graph, doc, inputs) = fixture
        val baseline = fixture.pages()
        val revision = baseline.first().documentRevision
        val (first, removed) = inputs
        open(fixture)
        page(first.pageId).performClick()
        page(removed.pageId).performClick()
        control("rotate").performClick()
        assertTrue(graph.store.documents.removePage(removed.pageId, revision) is DocumentMutationResult.Applied)

        compose.onNodeWithTag("atelier-batch-done").performClick()
        compose.waitUntil(10_000) { batch().state.value.saveBlock != null && !batch().state.value.saving }
        control("check-album").performClick()
        val changed = context.getString(R.string.atelier_batch_changed)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(changed).fetchSemanticsNodes().isNotEmpty() }
        grid.performScrollToNode(hasText(changed))
        compose.onNodeWithText(changed).assertIsDisplayed()
        witness("removed-check-album")
        for (pageId in listOf(first.pageId, removed.pageId)) {
            page(pageId).assertIsOn().assertTextContains("90° clockwise")
        }
        compose.onNodeWithTag("atelier-batch-done").assertIsNotEnabled()
        val saved = graph.store.catalog.load(doc)
        val survivors = baseline.filterNot { it.pageId == removed.pageId }
        assertEquals(revision + 1, saved.document.documentRevision)
        assertEquals(survivors.map { it.pageId }, saved.pages.map { it.pageId })
        assertEquals(survivors.map { it.copy(documentRevision = revision + 1) },
            survivors.map { graph.store.editablePages.load(doc, it.pageId) })
    }

    @Test fun savedUndoSurvivesCancelInTheNextBatch() = savedUndoAfterNoWrite(cancel = true)

    @Test fun savedUndoSurvivesNetNoOpDoneInTheNextBatch() = savedUndoAfterNoWrite(cancel = false)

    private fun savedUndoAfterNoWrite(cancel: Boolean) = runBlocking {
        val fixture = seedAlbum()
        val before = fixture.pages()
        val revision = before.first().documentRevision
        val library = library()
        val savedUndo = hasTestTag("atelier-batch-undo-saved")
        val overview = compose.onNodeWithTag("document-overview")
        open(fixture)
        control("all").performClick()
        control("rotate").performClick()
        control("done").performClick()
        compose.waitUntil(15_000) { library.state.value.document?.document?.documentRevision == revision + 1 }
        overview.performScrollToNode(savedUndo)
        compose.onNode(savedUndo).assertIsEnabled()
        val saved = fixture.pages()
        assertEquals(before.map { it.recipe.geometry.withOutputQuarterTurns(1) }, saved.map { it.recipe.geometry })
        // Select pages is in the pinned album footer, outside the overview grid.
        open(fixture)
        control("all").performClick()
        repeat(if (cancel) 1 else 4) { control("rotate").performClick() }
        control(if (cancel) "cancel" else "done").performClick()
        if (cancel) compose.onNodeWithTag("atelier-batch-discard").performClick()
        compose.waitUntil(10_000) { batch().state.value.album == null }
        assertEquals(saved, fixture.pages())

        overview.performScrollToNode(savedUndo)
        witness("retained-saved-undo")
        compose.onNode(savedUndo).assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(15_000) { library.state.value.document?.document?.documentRevision == revision + 2 }
        compose.onNode(savedUndo).assertDoesNotExist()
        val undone = fixture.pages()
        assertEquals(before.map { it.recipe }, undone.map { it.recipe })
        assertEquals(before.map { it.sourceId }, undone.map { it.sourceId })
        assertEquals(before.map { it.recipeRevision + 2 }, undone.map { it.recipeRevision })
        witness("after-saved-undo")
    }

    @Test fun diagnoseRawExportScratchOnAliasedAndroidCache() = runBlocking {
        val fixture = seedAlbum()
        val (graph, doc) = fixture
        val pages = fixture.pages()
        val settings = ExportSettings(
            ExportFormat.IMAGE_ZIP,
            exportOutputs(pages.mapIndexed { index, page -> ExportPagePlan(page, index + 1) }, ExportSize.COMPACT),
            null, AlbumJpegQuality.BALANCED.settings, emptyList(),
            AlbumExportScope(graph.store.catalog.load(doc).document.title, listOf(1, 2, 3, 4)),
        )
        val scratch = File(context.cacheDir, "batch-export-probe-${UUID.randomUUID()}")
        org.junit.Assume.assumeTrue("This diagnostic requires the raw Android cache path to be aliased.",
            scratch.absoluteFile != scratch.canonicalFile)
        check(scratch.mkdir())
        var encoderFailure: IllegalArgumentException? = null
        try {
            val failure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder(scratch, loan, graph.sourceRenderer.usingDefaultSource(loan), graph.budget)
                    val recording = object : NamedAlbumExports.Encoder by encoder {
                        override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact =
                            try { encoder.prepare(snapshot) }
                            catch (error: IllegalArgumentException) {
                                encoderFailure = error
                                throw error
                            }
                    }
                    graph.store.albumExports.export(doc, pages.first().documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, recording, loan)
                }
            }.exceptionOrNull() as RepositoryFailure
            assertEquals("named_export_verification_failed", failure.error.safeMessageKey)
            val cause = checkNotNull(encoderFailure)
            Log.i("PristineBatchWitness", "Raw scratch ${scratch.absoluteFile} resolves to ${scratch.canonicalFile}", cause)
            assertTrue(cause.stackTrace.first().let {
                it.className == AlbumArtifactEncoder::class.java.name && it.methodName == "prepare"
            })
        } finally {
            check(scratch.delete() && !scratch.exists())
        }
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

    private fun openOverview(fixture: Fixture): LibrarySession {
        val library = library()
        compose.waitUntil(15_000) { !library.state.value.loading && library.state.value.activation == fixture.graph.activation }
        if (library.state.value.selectedId != fixture.document) {
            compose.runOnUiThread { library.accept(LibraryEvent.Open(fixture.document)) }
        }
        compose.waitUntil(10_000) { library.state.value.document?.document?.documentId == fixture.document }
        return library
    }

    private fun open(fixture: Fixture) {
        openOverview(fixture)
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
