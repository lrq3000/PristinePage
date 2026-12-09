package app.pristinepage.library

import android.os.Process
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.MainActivity
import app.pristinepage.PristinePageApplication
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.data.model.DocumentId
import app.pristinepage.editor.BatchEditViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Second phase of the batch cold readback. It must run in a new OS process after the phase-one Done; the host
 * kills the app between the two instrumentation invocations and passes the document and the dead PID.
 */
@RunWith(AndroidJUnit4::class)
class BatchColdReadbackTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun savedBatchDoneIsDurableAndVisibleAfterRelaunch() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val document = DocumentId(requireNotNull(arguments.getString("batchColdDocument")))
        val previousPid = requireNotNull(arguments.getString("batchColdPreviousPid")?.toIntOrNull())
        assertTrue("The readback must run in a new process", previousPid > 0 && Process.myPid() != previousPid)
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val graph = app.services.imports()
        val pages = graph.store.catalog.load(document).pages
        assertEquals(4, pages.size)
        val recipes = pages.map { graph.store.editablePages.load(document, it.pageId).recipe }
        assertEquals(listOf(1, 2, 2, 0), recipes.map { it.geometry.outputQuarterTurns })
        val shadow = recipes[1].appearance as AppearanceRecipe.PaperShadowV1
        assertEquals(0.6, shadow.strength, 1e-9)
        assertEquals(AppearanceRecipe.ColorBoostV1(), recipes[2].appearance)

        val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
        compose.waitUntil(20_000) { !library.state.value.loading && library.state.value.activation == graph.activation }
        compose.runOnUiThread { library.accept(LibraryEvent.Open(document)) }
        compose.waitUntil(20_000) { library.state.value.document?.document?.documentId == document }
        compose.onNodeWithTag("atelier-batch-select").assertIsDisplayed().performClick()
        val batch = compose.runOnUiThread { ViewModelProvider(compose.activity)[BatchEditViewModel::class.java] }
        compose.waitUntil(20_000) { batch.state.value.pages.size == 4 }
        compose.onNodeWithTag("atelier-batch-all").performClick()
        val grid = compose.onNodeWithTag("atelier-batch-pages")
        val turns = listOf(1, 2, 2, 0)
        for ((index, page) in pages.withIndex()) {
            val tag = "atelier-batch-page-${page.pageId.value}"
            grid.performScrollToNode(hasTestTag(tag))
            // The batch tile renders the composed quarter-turns as degrees.
            compose.onNodeWithTag(tag).assertIsOn().assertTextContains("${turns[index] * 90}° clockwise")
        }
        val shadowPage = "atelier-batch-page-${pages[1].pageId.value}"
        grid.performScrollToNode(hasTestTag(shadowPage))
        compose.onNodeWithTag(shadowPage).assertTextContains("Paper shadow").assertTextContains("Strength: 60%")
        val colorPage = "atelier-batch-page-${pages[2].pageId.value}"
        grid.performScrollToNode(hasTestTag(colorPage))
        compose.onNodeWithTag(colorPage).assertTextContains("Color Boost")
        Unit
    }
}


