package app.pristinepage

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.PageId
import app.pristinepage.data.repository.SourceInput
import app.pristinepage.editor.ApplicationEditorActions
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.PageEditorScreen
import app.pristinepage.image.preview.RenderedPreviewBitmapLoader
import app.pristinepage.testing.LibraryInterruptionPickerActivity
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class EditorExitNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<LibraryInterruptionPickerActivity>()

    @Test fun applyAndLeaveCannotBePreemptedByNextPageWhileResultIsPending() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(target.filesDir.canonicalFile.toPath(), "t09-exit-navigation-").toFile()
        val preferenceName = root.name
        try {
            val files = File(root, "files").apply { check(mkdir()) }
            val databases = File(root, "databases").apply { check(mkdir()) }
            val cache = File(root, "cache").apply { check(mkdir()) }
            val noBackup = File(root, "no-backup").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(target) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
                override fun getDatabasePath(name: String): File = File(databases, name)
                override fun getCacheDir(): File = cache
                override fun getNoBackupFilesDir(): File = noBackup
            }
            val png = OriginalPreviewIntegrationTest.asymmetricPng()
            val reference = "content://fixture.documents/exit-navigation"
            val services = ApplicationServices(isolated, ApplicationImageBudget.create(64), SourceInput {
                check(it == reference)
                png.inputStream()
            })
            val storage = isolated.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
            val preferences = AutomaticRecipePreferences(storage)
            try {
                services.imports().use { graph ->
                    val location = services.storageLocation()
                    assertEquals(graph.activation, location.activation)
                    assertNull(location.folderLabel)
                    val album = graph.store.documents.createDocument("Synthetic editor exit")
                    val batch = graph.store.imports.beginImport(album, 1, null)
                    val imported = graph.photoImports.importProviderReferences(listOf(reference, reference), batch.parentId)
                        .map { (it as IngestResult.Committed).pageId }
                    val pages = graph.store.catalog.load(album).pages
                    assertEquals(2, pages.size)
                    assertEquals(imported, pages.map { it.pageId })
                    val first = graph.store.editablePages.load(album, pages[0].pageId)
                    val second = graph.store.editablePages.load(album, pages[1].pageId)
                    val expected = Recipe(geometry = first.recipe.geometry, binary = BinaryRecipe.GrayscaleV1)
                    val savedRevision = first.recipeRevision + 1
                    val draftStarted = CompletableDeferred<RenderRequest>()
                    val savedStarted = CompletableDeferred<RenderRequest>()
                    val releaseSavedResult = CompletableDeferred<Unit>()
                    val renderer = object : RenderCoordinator {
                        override suspend fun render(request: RenderRequest): RenderResult {
                            if (request.pageId == first.pageId.value && request.sourceId == first.sourceId.value &&
                                request.sourcePixelHash == expected.geometry.source.sourcePixelHash &&
                                request.recipe == expected && request.output.purpose == RenderPurpose.PREVIEW) {
                                when (request.recipeRevision) {
                                    first.recipeRevision -> {
                                        draftStarted.complete(request)
                                        awaitCancellation()
                                    }
                                    savedRevision -> {
                                        savedStarted.complete(request)
                                        releaseSavedResult.await()
                                    }
                                }
                            }
                            return graph.renderer.render(request)
                        }
                    }

                    // Only session delays use this clock. Pump ready work on Android Main without advancing the exit deadline or Compose time.
                    val clock = TestCoroutineScheduler()
                    val job = SupervisorJob()
                    val scope = CoroutineScope(job + StandardTestDispatcher(clock))
                    val nextPages = mutableListOf<PageId>()
                    var exits = 0
                    var ownedSession: EditorSession? = null
                    try {
                        val editor = compose.runOnUiThread {
                            EditorSession(album.value, first.pageId.value, ApplicationEditorActions { graph }, renderer, scope,
                                RenderedPreviewBitmapLoader(graph.budget), graph.budget,
                                correctionPreferences = preferences).also { ownedSession = it }
                        }
                        compose.runOnUiThread {
                            val screenContext = object : ContextWrapper(compose.activity) {
                                override fun getApplicationContext(): Context = isolated
                            }
                            compose.activity.setContent {
                                // Keep the Activity's view tree and lifecycle; do not resolve app-global model services.
                                CompositionLocalProvider(LocalContext provides screenContext) {
                                    MaterialTheme {
                                        PageEditorScreen(pageNumber = 1, albumPageCount = pages.size,
                                            nextPage = { nextPages += second.pageId }).Content(editor) { exits++ }
                                    }
                                }
                            }
                        }
                        awaitSession(clock) { editor.preview.value.display != null }
                        val next = compose.onNodeWithTag("carnet-next-page")
                        next.performScrollTo().assertIsEnabled().performTouchInput { click() }
                        compose.runOnIdle {
                            assertEquals(listOf(second.pageId), nextPages)
                            nextPages.clear()
                        }

                        val correction = compose.onNodeWithTag("editor-tool-looks")
                        correction.performScrollTo().performClick()
                        compose.onNodeWithTag("editor-look-gray").performScrollTo().performClick()
                        correction.performScrollTo().performClick()
                        awaitSession(clock) { draftStarted.isCompleted }
                        assertEquals(draftStarted.await(), editor.preview.value.request)
                        compose.onNodeWithTag("editor-back").performClick()
                        compose.onNodeWithTag("editor-apply-exit").performClick()
                        awaitSession(clock) { savedStarted.isCompleted }
                        val saved = graph.store.editablePages.load(album, first.pageId)
                        assertEquals(savedRevision, saved.recipeRevision)
                        assertEquals(first.documentRevision + 1, saved.documentRevision)
                        assertEquals(first.sourceId, saved.sourceId)
                        assertEquals(expected, saved.recipe)
                        assertEquals(savedStarted.await(), editor.preview.value.request)
                        assertTrue(editor.preview.value.processing)
                        assertFalse(editor.state.value.saving)
                        assertFalse(editor.state.value.exitReady)
                        assertNull(preferences.correction())

                        // Touch the actual control as in the clean positive control. The callback only records what the screen dispatches.
                        if (compose.onAllNodesWithTag("carnet-next-page").fetchSemanticsNodes().isNotEmpty()) {
                            next.performScrollTo().assertIsDisplayed().performTouchInput { click() }
                        }
                        compose.runOnIdle {
                            assertEquals("Next dispatched a neighbor while Apply and leave was pending", emptyList<PageId>(), nextPages)
                            assertEquals(0, exits)
                        }

                        releaseSavedResult.complete(Unit)
                        awaitSession(clock) { exits == 1 }
                        compose.runOnIdle { assertEquals(1, exits) }
                        assertEquals(EditorLookCard.GRAY, preferences.correction())
                        assertEquals(saved, graph.store.editablePages.load(album, first.pageId))
                        val untouched = graph.store.editablePages.load(album, second.pageId)
                        assertEquals(second.recipeRevision, untouched.recipeRevision)
                        assertEquals(second.recipeHash, untouched.recipeHash)
                    } finally {
                        withContext(NonCancellable) {
                            compose.runOnUiThread {
                                try { compose.activity.setContent {} }
                                finally {
                                    try { ownedSession?.close() }
                                    finally { job.cancel() }
                                }
                            }
                            awaitSession(clock) { job.isCompleted }
                            check(graph.budget.usedBytes == 0L)
                        }
                    }
                }
            } finally {
                // A synchronous commit drains any earlier asynchronous save to this one private preference file.
                check(storage.edit().clear().commit())
                check(isolated.deleteSharedPreferences(preferenceName))
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "The isolated editor exit fixture was not removed" }
        }
    }

    private fun awaitSession(clock: TestCoroutineScheduler, condition: () -> Boolean) {
        compose.waitUntil(10_000) {
            compose.runOnUiThread {
                clock.runCurrent()
                condition()
            }
        }
    }
}
