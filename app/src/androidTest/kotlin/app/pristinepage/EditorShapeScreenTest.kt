package app.pristinepage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.ContourSide
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.IngestResult
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.EditorViewModel
import app.pristinepage.library.ImportLibraryViewModel
import app.pristinepage.library.LibraryEvent
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Default Activity, actual Room/source decoder/renderer/bitmap path; private synthetic fixture, not real-picker acceptance. */
@RunWith(AndroidJUnit4::class)
class EditorShapeScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun visibleManualSideBowRendersSavesReopensAndExports() = visibleBowJourney(manual = true)

    @Test fun visibleBezierTangentBowRendersSavesReopensAndExports() = visibleBowJourney(manual = false)

    private fun visibleBowJourney(manual: Boolean) = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val nonce = UUID.randomUUID().toString()
        val graph = (context.applicationContext as PristinePageApplication).services.imports()
        val document = graph.store.documents.createDocument("Synthetic curve $nonce")
        val batch = graph.store.imports.beginImport(document, 1, null)
        val fixtureParent = File(context.cacheDir, "editor-journey-fixtures")
        check(fixtureParent.isDirectory || fixtureParent.mkdirs())
        val fixture = File(fixtureParent, "$nonce.png")
        check(fixture.createNewFile())
        val input = try {
            val pixels = IntArray(101 * 81) { i -> 0xff000000.toInt() or ((i % 101 + i / 101) * 0x010101) }
            val bitmap = Bitmap.createBitmap(pixels, 101, 81, Bitmap.Config.ARGB_8888)
            try {
                fixture.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            val png = fixture.readBytes()
            val page = graph.photoImports.importProviderReferences(
                listOf("content://${context.packageName}.editor-fixtures/$nonce"), batch.parentId,
            ).single() as IngestResult.Committed
            page to png
        } finally {
            check(fixture.delete() && !fixture.exists())
        }
        val (page, original) = input
        val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
        val host = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
        compose.waitUntil(10_000) { !library.state.value.loading }
        compose.runOnUiThread { library.accept(LibraryEvent.Open(document)) }
        compose.waitUntil(10_000) { !library.state.value.loading && library.state.value.document?.pages?.singleOrNull()?.pageId == page.pageId }
        val tile = "original-page-${page.pageId.value}"
        compose.onNodeWithTag(tile).performClick()
        compose.waitUntil(10_000) { host.session.value?.preview?.value?.display != null }
        val session = checkNotNull(host.session.value)
        val mode = if (manual) "manual" else "bezier"
        val stage = if (manual) "manual_four_sides_v1" else "atelier_bezier_v1"
        val (sampleX, sampleY) = if (manual) 0 to 40 else 50 to 0
        val straightPixel = displayedSample(session, sampleX, sampleY)
        compose.onNodeWithTag("editor-tool-shape").performClick()
        click(if (manual) "editor-shape-curve" else "editor-shape-bezier")
        waitForResult(session, if (manual) "manual_ruled_v1" else stage)
        val sourceInCanvas = hasContentDescription(context.getString(R.string.editor_original_description)) and
            hasAnyAncestor(hasTestTag("atelier-frame-canvas"))
        compose.waitUntil(10_000) { compose.onAllNodes(sourceInCanvas, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("atelier-frame-canvas").performScrollTo().performTouchInput {
            val scale = minOf(width / 101f, height / 81f)
            val imageWidth = 101f * scale
            val imageHeight = 81f * scale
            // Start slightly inside the fitted bounds. The real canvas retains the anchor's offset from the touch.
            val start = if (manual) Offset(center.x - imageWidth / 2 + 2f, center.y)
                else Offset(center.x - imageWidth / 6, center.y - imageHeight / 2 + 2f)
            val delta = if (manual) Offset(.4f * imageWidth, 0f) else Offset(0f, .9f * imageHeight)
            down(start)
            for (step in 1..8) moveTo(start + delta * (step / 8f), delayMillis = 16)
            up()
        }
        waitForResult(session, stage)
        val edited = checkNotNull(session.state.value.draft)
        if (manual) assertTrue((edited.geometry as GeometryRecipe.ManualCurveFourSides).leftMidpoint.x in 0.39..0.41)
        else assertTrue((edited.geometry as GeometryRecipe.Bezier).contour.top.segments.single().outgoing.y in 0.89..0.91)
        val bowedPixel = displayedSample(session, sampleX, sampleY)
        assertEquals(if (manual) 40.0 else 27.0, (bowedPixel - straightPixel).toDouble(), 1.0)
        curveEvidence("$mode-preview")
        compose.onNodeWithTag("editor-apply").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { session.state.value.page?.recipeRevision == 2L && !session.state.value.dirty }
        assertEquals(edited, graph.store.editablePages.load(document, page.pageId).recipe)
        compose.onNodeWithTag("editor-back").performClick()
        compose.waitUntil(10_000) { host.session.value == null && !library.state.value.loading }
        compose.onNodeWithTag(tile).performClick()
        compose.waitUntil(10_000) { host.session.value?.state?.value?.page?.recipeRevision == 2L }
        val reopened = checkNotNull(host.session.value)
        waitForResult(reopened, stage)
        assertEquals(edited, reopened.state.value.draft)
        assertEquals(bowedPixel, displayedSample(reopened, sampleX, sampleY))
        assertArrayEquals(original, graph.store.committedSources.load(page.sourceId).file.readBytes())
        curveEvidence("$mode-reopened")

        compose.onNodeWithTag("editor-back").performClick()
        compose.waitUntil(10_000) { host.session.value == null && !library.state.value.loading }
        awaitEnabled("album-export-all")
        compose.onNodeWithTag("album-export-all").performClick()
        awaitEnabled("album-export-format-jpeg")
        compose.onNodeWithTag("album-export-format-jpeg").performClick()
        compose.onNodeWithTag("album-export-quality-maximum").performClick().assertIsSelected()
        awaitEnabled("album-export-generate")
        compose.onNodeWithTag("album-export-generate").performClick()
        awaitEnabled("album-export-save-as", 30_000)
        compose.onNodeWithText(context.getString(R.string.album_export_verified)).assertExists()
        val artifact = privateCurveExport(context, document)
        val jpeg = checkNotNull(BitmapFactory.decodeFile(artifact.path))
        try {
            assertEquals(101, jpeg.width)
            assertEquals(81, jpeg.height)
            assertEquals(bowedPixel.toDouble(), (jpeg.getPixel(sampleX, sampleY) and 255).toDouble(), 4.0)
        } finally { jpeg.recycle() }
        curveEvidence("$mode-export")
        compose.onNodeWithTag("album-export-close").performClick()
    }

    private fun awaitEnabled(tag: String, timeoutMillis: Long = 10_000) {
        compose.waitUntil(timeoutMillis) {
            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().size == 1
        }
    }

    private fun privateCurveExport(context: Context, document: DocumentId): File {
        val (snapshot, artifact) = SQLiteDatabase.openDatabase(
            context.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READONLY,
        ).use { db ->
            db.rawQuery(
                """SELECT s.snapshotId, a.artifactId FROM ExportSnapshot s JOIN ExportArtifact a ON a.snapshotId = s.snapshotId
                    WHERE s.documentId = ? AND s.state = 'PRIVATE_READY' AND a.state = 'READY' AND a.mime = 'image/jpeg' LIMIT 2""",
                arrayOf(document.value),
            ).use { rows ->
                check(rows.moveToFirst())
                val ids = UUID.fromString(rows.getString(0)) to UUID.fromString(rows.getString(1))
                check(!rows.moveToNext())
                ids
            }
        }
        return File(context.filesDir, "store/exports/$snapshot/$artifact.bin").also { check(it.length() in 1..1_048_576) }
    }

    private fun curveEvidence(phase: String) {
        val nonce = InstrumentationRegistry.getArguments().getString("curveEvidence") ?: return
        require(nonce.matches(Regex("[a-f0-9]{12}")))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val root = File(instrumentation.targetContext.cacheDir, "curve-evidence/$nonce")
        check(root.isDirectory || root.mkdirs())
        val path = File(root, "$phase.png")
        check(path.createNewFile())
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            path.outputStream().use { check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { screenshot.recycle() }
        Log.i("PristineCurveWitness", "$nonce $phase")
    }

    @Test fun secondPageRejectsCrossedCornersAndFoldedCurveThenSavesAndReopensTheRenderedShape() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val authority = "${context.packageName}.editor-fixtures"
        val nonce = UUID.randomUUID().toString()
        val root = File(context.cacheDir, "editor-journey-fixtures")
        check(root.isDirectory || root.mkdirs())
        val file = File(root, "$nonce.png")
        check(file.createNewFile())
        val ramp = IntArray(101 * 81) { i -> 0xff000000.toInt() or ((i % 101 + i / 101) * 0x010101) }
        val bitmap = Bitmap.createBitmap(ramp, 101, 81, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        val png = file.readBytes()
        val graph = (context.applicationContext as PristinePageApplication).services.imports()
        val doc = graph.store.documents.createDocument("Manual shape $nonce")
        val batch = graph.store.imports.beginImport(doc, 1, null)
        val pages = graph.photoImports.importProviderReferences(
            List(2) { "content://$authority/$nonce" }, batch.parentId,
        ).map { it as IngestResult.Committed }
        val second = pages[1]
        val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
        compose.waitUntil(10_000) { !library.state.value.loading }
        compose.runOnUiThread { library.accept(LibraryEvent.Open(doc)) }
        compose.waitUntil(10_000) { library.state.value.document?.pages?.size == 2 && !library.state.value.loading }
        compose.onNodeWithTag("original-page-${second.pageId.value}").performClick()
        val host = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
        compose.waitUntil(10_000) { host.session.value?.preview?.value?.display != null }
        compose.onNodeWithTag("editor-viewport").performScrollTo().performTouchInput { swipeRight() }
        compose.waitUntil(10_000) { host.session.value?.state?.value?.page?.pageId == pages[0].pageId }
        compose.onNodeWithTag("carnet-next-page").performScrollTo().performClick()
        compose.waitUntil(10_000) { host.session.value?.state?.value?.page?.pageId == second.pageId &&
            host.session.value?.preview?.value?.display != null }
        val session = checkNotNull(host.session.value)
        val original = checkNotNull(session.state.value.draft)
        assertEquals(second.pageId, session.state.value.page!!.pageId)
        compose.onNodeWithTag("editor-tool-looks").performClick()
        click("editor-look-gray")
        compose.onNodeWithTag("editor-tool-rotate").performClick()
        click("editor-rotate")
        compose.onNodeWithTag("editor-tool-shape").performClick()
        click("editor-shape-perspective")
        coordinate("x", .2f)
        coordinate("y", .1f)
        waitForResult(session, "perspective_v1")
        assertEquals(PointPx(.2, .1), (session.state.value.draft!!.geometry as GeometryRecipe.Perspective).quad.tl)
        assertEquals(28, displayedSample(session, 80, 0))

        val stable = session.state.value.draft
        val canvas = compose.onNodeWithTag("atelier-frame-canvas").performScrollTo()
        val history = compose.onNodeWithTag("editor-history")
        history.assertIsDisplayed()
        compose.onNodeWithTag("editor-undo").assertContentDescriptionEquals("Undo draft change")
        compose.onNodeWithTag("editor-redo").assertContentDescriptionEquals("Redo draft change")
        compose.onNodeWithTag("editor-discard").assertContentDescriptionEquals("Discard draft")
        assertTrue(history.getUnclippedBoundsInRoot().bottom <= canvas.getUnclippedBoundsInRoot().top)
        val historyBounds = history.getUnclippedBoundsInRoot()
        val bounds = canvas.getUnclippedBoundsInRoot()
        try {
            canvas.performTouchInput {
                val scale = minOf(width / 101f, height / 81f)
                val corner = Offset(center.x - 101f * scale * .3f, center.y - 81f * scale * .4f)
                down(corner)
                moveTo(corner + Offset(101f * scale * .12f, 0f), delayMillis = 25)
            }
            compose.onNodeWithTag("carnet-crop-magnifier").assertIsDisplayed()
            assertEquals(bounds, canvas.getUnclippedBoundsInRoot())
        } finally {
            canvas.performTouchInput { if (currentPosition() != null) up() }
        }
        compose.onNodeWithTag("carnet-crop-magnifier").assertDoesNotExist()
        waitForResult(session, "perspective_v1")
        assertNotEquals(stable, session.state.value.draft)
        click("editor-undo")
        waitForResult(session, "perspective_v1")
        assertEquals(stable, session.state.value.draft)

        val beforeDrag = session.state.value.draft
        compose.onNodeWithTag("editor-shape-x").performScrollTo()
        history.assertIsDisplayed()
        assertEquals(historyBounds, history.getUnclippedBoundsInRoot())
        compose.onNodeWithTag("editor-shape-x").performScrollTo().performTouchInput {
            fun point(fraction: Float) = Offset(width * fraction, center.y)
            down(point(.2f))
            for (step in 1..40) moveTo(point(.2f + step * .01f), delayMillis = 16)
            up()
        }
        waitForResult(session, "perspective_v1")
        val afterDrag = session.state.value.draft
        assertNotEquals(beforeDrag, afterDrag)
        click("editor-undo")
        waitForResult(session, "perspective_v1")
        assertEquals(beforeDrag, session.state.value.draft)
        click("editor-redo")
        waitForResult(session, "perspective_v1")
        assertEquals(afterDrag, session.state.value.draft)
        click("editor-undo")
        waitForResult(session, "perspective_v1")
        assertEquals(beforeDrag, session.state.value.draft)

        // Moving TL onto TR collapses the top edge. The visible bitmap must still be the earlier result.
        coordinate("y", 0f)
        waitForResult(session, "perspective_v1")
        val previous = displayedSample(session, 80, 0)
        coordinate("x", 1f)
        assertRefused(session, RenderStatus.INVALID_INPUT)
        assertEquals(previous, displayedSample(session, 80, 0))
        assertEquals(original, graph.store.editablePages.load(doc, second.pageId).recipe)

        click("editor-shape-reset")
        waitForResult(session, "geometry_none_v1")
        click("editor-shape-curve")
        heldMidpointDragCannotEditReplacementCorner(session)
        click("editor-shape-curve")
        selectPoint("TOP_MIDPOINT")
        coordinate("y", .1f)
        selectPoint("BOTTOM_MIDPOINT")
        coordinate("y", .9f)
        waitForResult(session, "manual_ruled_v1")
        val valid = checkNotNull(session.state.value.draft)
        assertEquals(58, displayedSample(session, 80, 50))
        assertEquals(122, displayedSample(session, 0, 50))
        assertEquals(1, valid.geometry.outputQuarterTurns)
        assertEquals(BinaryRecipe.GrayscaleV1, valid.binary)
        selectPoint("TOP_MIDPOINT")
        coordinate("y", .95f)
        assertRefused(session, RenderStatus.INVALID_MAP)
        assertEquals(58, displayedSample(session, 80, 50))
        assertEquals(1L, graph.store.editablePages.load(doc, second.pageId).recipeRevision)

        click("editor-undo")
        waitForResult(session, "manual_ruled_v1")
        compose.onNodeWithTag("editor-back").performClick()
        compose.onNodeWithTag("editor-apply-exit").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { host.session.value == null && !library.state.value.loading }
        compose.onNodeWithTag("original-page-${second.pageId.value}").performClick()
        compose.waitUntil(10_000) { host.session.value?.state?.value?.page?.recipeRevision == 2L }
        val reopened = checkNotNull(host.session.value)
        waitForResult(reopened, "manual_ruled_v1")
        assertEquals(second.pageId, reopened.state.value.page!!.pageId)
        assertEquals(valid, reopened.state.value.draft)
        assertEquals(original.geometry.source, reopened.state.value.draft!!.geometry.source)
        assertEquals(1L, graph.store.editablePages.load(doc, pages[0].pageId).recipeRevision)
        assertArrayEquals(png, graph.store.committedSources.load(second.sourceId).file.readBytes())

        compose.onNodeWithTag("editor-tool-shape").performClick()
        click("editor-shape-reset")
        waitForResult(reopened, "geometry_none_v1")
        val flat = displayedSample(reopened, 80, 50)
        click("editor-shape-bezier")
        waitForResult(reopened, "atelier_bezier_v1")
        // Use the actual fitted source viewport, not the rotated output extent. The first tangent sits at one third of the straight edge.
        compose.onNodeWithTag("atelier-frame-canvas").performScrollTo().performTouchInput {
            val scale = minOf(width / 101f, height / 81f)
            doubleClick(Offset(center.x - 101f * scale / 6f, center.y - 81f * scale / 2f + 2f))
        }
        compose.waitUntil(10_000) {
            (reopened.state.value.draft?.geometry as? GeometryRecipe.Bezier)?.contour?.top?.segments?.size == 2
        }
        waitForResult(reopened, "atelier_bezier_v1")
        click("editor-undo")
        waitForResult(reopened, "atelier_bezier_v1")
        click("carnet-bezier-place")
        compose.onNodeWithTag("carnet-bezier-place").assertIsSelected()
        compose.onNodeWithTag("atelier-frame-canvas").performScrollTo().performTouchInput {
            val scale = minOf(width / 101f, height / 81f)
            click(Offset(center.x + 101f * scale / 6f, center.y - 81f * scale / 2f + 2f))
        }
        compose.waitUntil(10_000) {
            (reopened.state.value.draft?.geometry as? GeometryRecipe.Bezier)?.contour?.top?.segments?.size == 2
        }
        compose.onNodeWithTag("carnet-bezier-place").assertIsNotSelected()
        click("editor-undo")
        waitForResult(reopened, "atelier_bezier_v1")
        click("atelier-bezier-insert")
        click("atelier-bezier-remove")
        waitForResult(reopened, "atelier_bezier_v1")
        repeat(4) { click("atelier-bezier-down") }
        waitForResult(reopened, "atelier_bezier_v1")
        val curvedValue = displayedSample(reopened, 80, 50)
        assertTrue(curvedValue > flat)
        val cubic = checkNotNull(reopened.state.value.draft)
        assertEquals(.05, (cubic.geometry as GeometryRecipe.Bezier).contour.edge(ContourSide.TOP).segments.first().outgoing.y, 1e-12)
        compose.onNodeWithTag("editor-apply").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { reopened.state.value.page?.recipeRevision == 3L && !reopened.state.value.dirty }
        assertSame(reopened, host.session.value)
        compose.onNodeWithTag("atelier-frame-canvas").assertDoesNotExist()
        compose.onNodeWithTag("editor-back").performClick()
        compose.waitUntil(10_000) { host.session.value == null && !library.state.value.loading }
        compose.onNodeWithTag("original-page-${second.pageId.value}").performClick()
        compose.waitUntil(10_000) { host.session.value?.state?.value?.page?.recipeRevision == 3L }
        val afterReopen = checkNotNull(host.session.value)
        waitForResult(afterReopen, "atelier_bezier_v1")
        assertEquals(cubic, afterReopen.state.value.draft)
        assertEquals(curvedValue, displayedSample(afterReopen, 80, 50))
        assertArrayEquals(png, graph.store.committedSources.load(second.sourceId).file.readBytes())
        compose.onNodeWithTag("editor-tool-shape").performClick()
        click("editor-shape-curve")
        compose.onNodeWithText(context.getString(R.string.atelier_bezier_replace_confirm)).performClick()
        waitForResult(afterReopen, "manual_ruled_v1")
        val beforeSide = displayedSample(afterReopen, 40, 0)
        selectPoint("LEFT_MIDPOINT")
        coordinate("x", .08f)
        selectPoint("RIGHT_MIDPOINT")
        coordinate("x", .9f)
        waitForResult(afterReopen, "manual_four_sides_v1")
        assertEquals(beforeSide + 8, displayedSample(afterReopen, 40, 0))
        val fourSides = checkNotNull(afterReopen.state.value.draft)
        compose.onNodeWithTag("editor-apply").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { afterReopen.state.value.page?.recipeRevision == 4L && !afterReopen.state.value.dirty }
        compose.onNodeWithTag("editor-back").performClick()
        compose.waitUntil(10_000) { host.session.value == null && !library.state.value.loading }
        compose.onNodeWithTag("original-page-${second.pageId.value}").performClick()
        compose.waitUntil(10_000) { host.session.value?.state?.value?.page?.recipeRevision == 4L }
        val reopenedSides = checkNotNull(host.session.value)
        waitForResult(reopenedSides, "manual_four_sides_v1")
        assertEquals(fourSides, reopenedSides.state.value.draft)
        assertEquals(beforeSide + 8, displayedSample(reopenedSides, 40, 0))
        assertArrayEquals(png, graph.store.committedSources.load(second.sourceId).file.readBytes())
    }

    private fun click(tag: String) {
        val node = compose.onNodeWithTag(tag)
        if (tag !in setOf("editor-undo", "editor-redo", "editor-discard", "editor-back")) node.performScrollTo()
        node.performClick()
    }

    private fun selectPoint(label: String) {
        click("editor-shape-point")
        compose.onNodeWithTag("editor-shape-point-$label").performClick()
    }

    private fun coordinate(axis: String, value: Float) {
        compose.onNodeWithTag("editor-shape-$axis").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(value))
        }
    }

    private fun heldMidpointDragCannotEditReplacementCorner(session: EditorSession) {
        selectPoint("TOP_MIDPOINT")
        val slider = compose.onNodeWithTag("editor-shape-x").performScrollTo()
        val before = (session.state.value.draft!!.geometry as GeometryRecipe.ManualCurve).topMidpoint
        try {
            slider.performTouchInput {
                down(center)
                moveTo(Offset(width * .65f, center.y))
                moveTo(Offset(width * .72f, center.y))
            }
            compose.runOnIdle {
                val during = session.state.value.draft!!.geometry as GeometryRecipe.ManualCurve
                assertNotEquals("The held gesture must actually move the midpoint before rebinding", before, during.topMidpoint)
            }
            // Invoke the real button action without a new touch or scroll that could cancel pointer zero.
            compose.onNodeWithTag("editor-shape-perspective").performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            slider.assertContentDescriptionEquals("Top left corner, horizontal position")
            val replacement = compose.runOnIdle { session.state.value.draft!! }
            val quad = (replacement.geometry as GeometryRecipe.Perspective).quad
            assertEquals(PointPx(0.0, 0.0), quad.tl)
            compose.onRoot().performTouchInput {
                assertNotNull("The original pointer must still be down after rebinding", currentPosition())
                moveBy(Offset(width * .1f, 0f))
            }
            compose.runOnIdle {
                assertEquals("A held midpoint drag must not edit the replacement corner", replacement, session.state.value.draft)
            }
        } finally {
            compose.onRoot().performTouchInput { if (currentPosition() != null) up() }
        }
    }

    private fun waitForResult(session: EditorSession, stage: String) {
        compose.waitUntil(10_000) {
            val p = session.preview.value
            val display = p.display
            display != null && !p.processing && !p.previous && display.request == p.request &&
                p.request?.recipe == session.state.value.draft && p.preview?.stages?.any { it.stageId == stage } == true
        }
    }

    private fun assertRefused(session: EditorSession, failure: RenderStatus) {
        compose.waitUntil(10_000) { session.preview.value.failure == failure && session.preview.value.previous }
        compose.onNodeWithTag("editor-previous").assertIsDisplayed()
        compose.onNodeWithTag("editor-apply").assertIsNotEnabled()
        click("editor-back")
        compose.onNodeWithTag("editor-apply-exit").assertIsNotEnabled()
        compose.onNodeWithTag("editor-keep-editing").performClick()
    }

    private fun displayedSample(session: EditorSession, x: Int, y: Int): Int = compose.runOnUiThread {
        checkNotNull(session.preview.value.display).bitmap.getPixel(x, y) and 0xff
    }
}
