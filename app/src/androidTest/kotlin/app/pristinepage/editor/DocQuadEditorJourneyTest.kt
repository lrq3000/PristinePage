package app.pristinepage.editor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.MainActivity
import app.pristinepage.PristinePageApplication
import app.pristinepage.R
import app.pristinepage.capture.AtelierCaptureViewModel
import app.pristinepage.capture.PhotoImportKind
import app.pristinepage.capture.PhotoPickerContract
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import app.pristinepage.data.model.IngestResult
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.library.ImportLibraryViewModel
import app.pristinepage.library.LibraryEvent
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocQuadEditorJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun compareHeadsReviewAdjustSaveReopenAndExport(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Requires the private qualification inputs on a claimed guest", args.containsKey("neuralFixture"))
        val id = UUID.fromString(args.getString("neuralFixture")).toString()
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PristinePageApplication
        val fixtures = File(app.cacheDir, "docquad-$id")
        val model = File(fixtures, "detector.ort")
        val bytes = model.readBytes()
        assertEquals(13_404_960, bytes.size)
        assertEquals("f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a", MessageDigest.getInstance("SHA-256").digest(bytes).toHexString())
        val detector = NeuralPageDetection.open(app, app.services.budget,
            checkNotNull(app.services.providerAppearanceRuntime()))
        assertEquals("First-install witness requires an absent model", NeuralPageDetection.Availability.NEEDS_MODEL, detector.availability())
        fun memory() = File("/proc/self/status").useLines { lines -> lines.filter { it.startsWith("VmHWM:") || it.startsWith("VmRSS:") }.joinToString() }

        val graph = app.services.imports()
        val doc = graph.store.documents.createDocument("Neural page $id")
        val batch = graph.store.imports.beginImport(doc, 1, null)
        val providerRoot = File(app.cacheDir, "editor-journey-fixtures")
        check(providerRoot.isDirectory || providerRoot.mkdirs())
        val png = File(fixtures, "flat.png").readBytes()
        val copy = File(providerRoot, "$id.png")
        check(copy.createNewFile())
        try {
            copy.writeBytes(png)
            val page = graph.photoImports.importProviderReferences(listOf("content://${app.packageName}.editor-fixtures/$id"), batch.parentId).single() as IngestResult.Committed
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(20_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(doc)) }
            val pageTag = "original-page-${page.pageId.value}"
            click(pageTag, scroll = false)
            val host = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
            compose.waitUntil(20_000) { host.session.value?.preview?.value?.display != null }
            val session = checkNotNull(host.session.value)
            click("editor-tool-shape", false)
            click("editor-shape-perspective")
            compose.onNodeWithTag("atelier-detect-frame").assertExists()
            compose.onNodeWithTag("atelier-detect-curve").assertExists()
            val before = session.state.value.draft
            compose.waitUntil(20_000) { compose.onAllNodesWithText(app.getString(R.string.neural_import_model)).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(app.getString(R.string.neural_import_model)).performScrollTo().performClick()
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            val picker = checkNotNull(intent.resolveActivity(app.packageManager)).packageName
            chooseFixture(picker, "DocQuad qualification.ort")
            waitFor("editor-detect-neural")
            assertEquals(before, session.state.value.draft)
            Log.i("DocQuadWitness", "first install returned from system Files")
            assertEquals(NeuralPageDetection.Availability.READY, detector.availability())
            Log.i("DocQuadWitness", "before first editor inference: ${memory()}")
            fun review() {
                click("editor-detect-neural")
                waitFor("neural-corner-proposal")
                assertEquals(before, session.state.value.draft)
            }
            review()
            compose.onNodeWithText(app.getString(R.string.neural_discard)).performClick()
            assertEquals(before, session.state.value.draft)
            review()
            compose.onNodeWithText(app.getString(R.string.neural_accept)).performClick()
            compose.waitUntil(10_000) { session.state.value.draft != before }
            val accepted = (session.state.value.draft!!.geometry as GeometryRecipe.Perspective).quad
            assertEquals(71.0 / 255, accepted.tl.x, .025)
            assertEquals(32.0 / 255, accepted.tl.y, .025)
            assertEquals(192.0 / 255, accepted.br.x, .025)
            assertEquals(228.0 / 255, accepted.br.y, .025)
            compose.onNodeWithTag("editor-shape-x").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.30f)) }
            val adjusted = session.state.value.draft!!
            assertNotEquals(accepted, (adjusted.geometry as GeometryRecipe.Perspective).quad)
            compose.waitUntil(20_000) { session.preview.value.display?.request?.recipe == adjusted && !session.preview.value.processing }
            click("editor-apply", false)
            compose.waitUntil(20_000) { session.state.value.page?.recipeRevision == 2L && !session.state.value.dirty }
            click("editor-back", false)
            compose.waitUntil(10_000) { host.session.value == null }
            click(pageTag, false)
            compose.waitUntil(15_000) { host.session.value?.preview?.value?.display != null }
            assertEquals(adjusted, host.session.value!!.state.value.draft)
            assertArrayEquals(png, graph.store.committedSources.load(page.sourceId).file.readBytes())
            click("editor-back", false)
            click("album-export-all", false)
            click("album-export-format-jpeg", false)
            click("album-export-generate", false)
            compose.waitUntil(45_000) { compose.onAllNodesWithText(app.getString(R.string.album_export_verified)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("album-export-save-as").assertIsEnabled()
            val artifact = SQLiteDatabase.openDatabase(app.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("""SELECT s.snapshotId,a.artifactId FROM ExportSnapshot s JOIN ExportArtifact a ON a.snapshotId=s.snapshotId
                    WHERE s.documentId=? AND s.state='PRIVATE_READY' AND a.state='READY' AND a.mime='image/jpeg'""", arrayOf(doc.value)).use { rows ->
                    check(rows.moveToFirst())
                    val file = File(app.filesDir, "store/exports/${UUID.fromString(rows.getString(0))}/${UUID.fromString(rows.getString(1))}.bin")
                    check(!rows.moveToNext())
                    file
                }
            }
            val output = checkNotNull(BitmapFactory.decodeFile(artifact.path))
            try {
                val expected = GeometrySizing.output(adjusted.geometry, RenderPurpose.EXPORT, 1024).size
                assertEquals(expected.width, output.width)
                assertEquals(expected.height, output.height)
                assertTrue(output.height > output.width)
                // In the flat control the rectified left margin is unprinted white paper and a center scanline crosses the dark text rows. An unwarped full-frame resize leaves this margin gray.
                val samples = output.height / 4 until 3 * output.height / 4
                val margin = samples.map { output.getPixel(output.width / 16, it) and 255 }
                val center = samples.map { output.getPixel(output.width / 2, it) and 255 }
                assertTrue("Expected cropped paper along the inside margin", margin.average() > 190)
                assertTrue("Expected dark ink and light paper through the center", center.min() < 130 && center.max() > 190)
                Log.i("DocQuadWitness", "verified private JPEG ${output.width}x${output.height}, ${artifact.length()} bytes; ${memory()}")
            } finally { output.recycle() }
            val blank = checkNotNull(BitmapFactory.decodeFile(File(fixtures, "blank.png").path))
            try {
                val refused = detector.detect(blank) {}
                assertFalse(refused.detected)
                assertNull(refused.quad)
                assertTrue(refused.reason in setOf("LOW_CONFIDENCE", "INVALID_GEOMETRY"))
            } finally { blank.recycle() }
            for (name in listOf("blank", "flat", "bowed")) DocQuadParity.compare(fixtures, model, name)
            Log.i("DocQuadWitness", "after raw CPU: ${memory()}")
        } finally { check(copy.delete()) }
    }

    @Test fun guidedCaptureShowsBlankRefusalWithoutReplacingTheFrame(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Requires the installed qualification model and synthetic input", InstrumentationRegistry.getArguments().containsKey("neuralFixture"))
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        assertEquals("Use Files only; do not activate a guest camera", PackageManager.PERMISSION_DENIED, app.checkSelfPermission(Manifest.permission.CAMERA))
        assertEquals(NeuralPageDetection.Availability.READY, NeuralPageDetection.open(app, app.services.budget,
            checkNotNull(app.services.providerAppearanceRuntime())).availability())
        val graph = app.services.imports()
        assertNull("Do not touch an existing capture draft", graph.store.atelier.pending())
        val owner = compose.runOnUiThread { ViewModelProvider(compose.activity)[AtelierCaptureViewModel::class.java] }
        click("atelier-new", false)
        click("atelier-camera-import", false)
        click("atelier-import-files", false)
        val picker = checkNotNull(PhotoPickerContract(PhotoImportKind.FILES).createIntent(app, Unit).resolveActivity(app.packageManager))
        chooseFixture(picker.packageName, "DocQuad blank control.png")
        click("atelier-review-import", false)
        click("atelier-finish-import", false)
        compose.waitUntil(20_000) { owner.state.value.editor?.state?.value?.draft != null }
        val editor = checkNotNull(owner.state.value.editor)
        val page = checkNotNull(owner.state.value.draft).pages.single()
        val source = graph.store.committedSources.load(page.sourceId).file.readBytes()
        assertEquals("a3684197d1fba631f63afa791d1505e6e412fc1c505d3136bf264b8a25fe7118", MessageDigest.getInstance("SHA-256").digest(source).toHexString())
        click("editor-shape-perspective")
        val before = checkNotNull(editor.state.value.draft)
        click("editor-detect-neural")
        compose.waitUntil(20_000) { compose.onAllNodesWithText(app.getString(R.string.neural_no_page)).fetchSemanticsNodes().size == 1 }
        assertEquals(before, editor.state.value.draft)
        compose.onNodeWithTag("neural-corner-proposal").assertDoesNotExist()
        compose.onNodeWithTag("atelier-detect-frame").assertIsEnabled()
        // Finish only this test's newly created, single-page draft through the ordinary wizard.
        for (next in 1..2) {
            click("atelier-wizard-next", false)
            compose.waitUntil(20_000) { owner.state.value.draft?.step == next }
        }
        click("atelier-wizard-next", false)
        compose.waitUntil(25_000) { !owner.state.value.open }
        assertArrayEquals(source, graph.store.committedSources.load(page.sourceId).file.readBytes())
        Log.i("DocQuadWitness", "guided capture refused the blank page; original preserved")
    }

    @Test fun docQuadFrameWithNeuralMediumSavesReopensAndExports(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Requires the DocQuad and appearance qualification inputs", args.containsKey("neuralFixture"))
        val id = UUID.fromString(args.getString("neuralFixture")).toString()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val runtime = checkNotNull(app.services.providerAppearanceRuntime())
        val detector = NeuralPageDetection.open(app, app.services.budget, runtime)
        if (detector.availability() != NeuralPageDetection.Availability.READY) {
            val staged = File(app.cacheDir, "docquad-$id/detector.ort")
            check(staged.isFile) { "The staged DocQuad detection fixture is absent" }
            detector.importModel({}) { staged.inputStream() }
        }
        assertEquals(NeuralPageDetection.Availability.READY, detector.availability())
        runtime.importModel({}) {
            ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/gcdrnet-$id/gcdrnet_gcnet_sim.onnx"),
            )
        }
        assertEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())

        val graph = app.services.imports()
        val nonce = UUID.randomUUID().toString()
        val doc = graph.store.documents.createDocument("DocQuad appearance $nonce")
        val batch = graph.store.imports.beginImport(doc, 1, null)
        val source = File(app.cacheDir, "docquad-$id/flat.png").readBytes()
        val root = File(app.cacheDir, "editor-journey-fixtures")
        check(root.isDirectory || root.mkdirs())
        val copy = File(root, "$nonce.png")
        check(copy.createNewFile())
        try {
            copy.writeBytes(source)
            val page = graph.photoImports.importProviderReferences(
                listOf("content://${app.packageName}.editor-fixtures/$nonce"), batch.parentId,
            ).single() as IngestResult.Committed
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(20_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(doc)) }
            val pageTag = "original-page-${page.pageId.value}"
            click(pageTag, scroll = false)
            val host = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
            compose.waitUntil(20_000) { host.session.value?.preview?.value?.display != null }
            val session = checkNotNull(host.session.value)
            click("editor-tool-shape", false)
            click("editor-shape-perspective")
            waitFor("editor-detect-neural")
            click("editor-detect-neural")
            waitFor("neural-corner-proposal")
            compose.onNodeWithText(app.getString(R.string.neural_accept)).performClick()
            compose.waitUntil(20_000) { session.state.value.draft?.geometry is GeometryRecipe.Perspective }
            compose.waitUntil(20_000) {
                val preview = session.preview.value
                !preview.processing && preview.failure == null && preview.display?.request?.recipe == session.state.value.draft
            }
            val docQuadRecipe = checkNotNull(session.state.value.draft)
            val docQuadDigest = digest(checkNotNull(session.preview.value.display).bitmap)

            click("editor-tool-looks", false)
            click("editor-look-neural-medium", true)
            try {
                compose.waitUntil(45_000) {
                    val preview = session.preview.value
                    val appearance = preview.request?.recipe?.appearance as? AppearanceRecipe.ProviderAppearanceV1
                    val ready = !preview.processing && preview.failure == null &&
                        appearance?.strength == GcdrNetGc.MEDIUM &&
                        preview.display?.request == preview.request &&
                        preview.preview?.stages?.any { it.stageId == "gcdr_gc" && it.outcome == "OK" } == true
                    ready
                }
            } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
                val preview = session.preview.value
                Log.e("DocQuadAppearanceWitness", "preview timeout processing=${preview.processing} failure=${preview.failure} " +
                    "appearance=${preview.request?.recipe?.appearance} status=${preview.preview?.status} " +
                    "stages=${preview.preview?.stages?.map { it.stageId + ":" + it.outcome }} display=${preview.display != null}")
                throw timeout
            }
            val rendered = session.preview.value
            val applied = checkNotNull(rendered.request).recipe
            assertEquals(GcdrNetGc.MEDIUM,
                (applied.appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)
            assertEquals(docQuadRecipe.geometry, applied.geometry)
            val appearanceDigest = digest(checkNotNull(rendered.display).bitmap)
            assertNotEquals("Neural appearance must change the DocQuad-derived preview", docQuadDigest, appearanceDigest)
            click("editor-tool-shape", false)
            compose.onNodeWithTag("atelier-detect-frame").assertExists()
            compose.onNodeWithTag("atelier-detect-curve").assertExists()
            Log.i("DocQuadAppearanceWitness", "docquad+gc preview changed: ${docQuadDigest.take(16)} -> ${appearanceDigest.take(16)}")

            click("editor-apply", false)
            compose.waitUntil(20_000) { session.state.value.page?.recipeRevision == 2L && !session.state.value.dirty }
            click("editor-back", false)
            compose.waitUntil(10_000) { host.session.value == null }
            click(pageTag, false)
            compose.waitUntil(15_000) { host.session.value?.preview?.value?.display != null }
            assertEquals(applied, host.session.value!!.state.value.draft)
            assertArrayEquals(source, graph.store.committedSources.load(page.sourceId).file.readBytes())
            Log.i("DocQuadAppearanceWitness", "docquad+gc save/reopen exact recipe")

            click("editor-back", false)
            click("album-export-all", false)
            click("album-export-format-jpeg", false)
            click("album-export-generate", false)
            compose.waitUntil(45_000) {
                compose.onAllNodesWithText(app.getString(R.string.album_export_verified)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("album-export-save-as").assertIsEnabled()
            val artifact = SQLiteDatabase.openDatabase(app.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("""SELECT s.snapshotId,a.artifactId FROM ExportSnapshot s JOIN ExportArtifact a ON a.snapshotId=s.snapshotId
                    WHERE s.documentId=? AND s.state='PRIVATE_READY' AND a.state='READY' AND a.mime='image/jpeg'""", arrayOf(doc.value)).use { rows ->
                    check(rows.moveToFirst())
                    val file = File(app.filesDir, "store/exports/${UUID.fromString(rows.getString(0))}/${UUID.fromString(rows.getString(1))}.bin")
                    check(!rows.moveToNext())
                    file
                }
            }
            val output = checkNotNull(BitmapFactory.decodeFile(artifact.path))
            try {
                val expected = GeometrySizing.output(applied.geometry, RenderPurpose.EXPORT, 1024).size
                assertEquals(expected.width, output.width)
                assertEquals(expected.height, output.height)
                Log.i("DocQuadAppearanceWitness", "decoded docquad+gc export ${output.width}x${output.height}, ${artifact.length()} bytes")
            } finally { output.recycle() }
        } finally {
            check(copy.delete())
        }
    }

    private fun digest(bitmap: android.graphics.Bitmap): String {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val buffer = java.nio.ByteBuffer.allocate(pixels.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (pixel in pixels) buffer.putInt(pixel)
        return MessageDigest.getInstance("SHA-256").digest(buffer.array()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun chooseFixture(pickerPackage: String, filename: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            val root = automation.rootInActiveWindow ?: return null
            if (root.packageName?.toString() != pickerPackage) return null
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && predicate(node)) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }
            return null
        }
        fun named(name: String) = find { it.text?.toString() == name }
        fun clickNode(node: AccessibilityNodeInfo) {
            val target = generateSequence(node) { it.parent }.first { it.isClickable }
            check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        compose.waitUntil(20_000) { automation.rootInActiveWindow?.packageName?.toString() == pickerPackage }
        fun qaRoot() = find { node ->
            node.text?.toString() == "PristinePage QA" && generateSequence(node) { it.parent }.any {
                it.viewIdResourceName?.substringAfterLast('/') in setOf("roots_list", "roots_drawer", "roots_toolbar")
                        || it.className?.toString() == "android.widget.ListView"
            }
        }
        if (qaRoot() == null) {
            val navigation = { find { it.className == "android.widget.ImageButton" && it.isClickable &&
                (it.contentDescription?.toString() in setOf("Show roots", "Afficher les répertoires racines", "Open navigation drawer", "Show navigation drawer") ||
                    it.parent?.viewIdResourceName?.endsWith(":id/toolbar") == true) } }
            compose.waitUntil(10_000) { navigation() != null || qaRoot() != null }
            if (qaRoot() == null) clickNode(checkNotNull(navigation()))
        }
        compose.waitUntil(10_000) { qaRoot() != null }
        clickNode(checkNotNull(qaRoot()))
        compose.waitUntil(15_000) { named(filename) != null }
        // API 28 DocumentsUI can put INPUT handling on the file list instead of the visible row. Target only the verified synthetic row in the resolved picker.
        fun tapRow() {
            val name = checkNotNull(named(filename))
            val row = generateSequence(name) { it.parent }.firstOrNull { it.parent?.viewIdResourceName?.endsWith("/dir_list") == true } ?: name
            check(row.refresh() && row.isVisibleToUser && row.isEnabled && row.packageName?.toString() == pickerPackage)
            val bounds = Rect().also(row::getBoundsInScreen)
            check(!bounds.isEmpty)
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")).use {
                check(it.readBytes().isEmpty())
            }
        }
        fun confirm() = find { it.isEnabled && it.text?.toString() in setOf("Open", "Select", "Ouvrir", "Sélectionner") &&
            it.className == "android.widget.Button" }
        fun selectedOrConfirmationReady() = compose.waitUntil(10_000) {
            automation.rootInActiveWindow?.packageName?.toString()?.let { it != pickerPackage || confirm() != null } == true
        }
        tapRow()
        try {
            selectedOrConfirmationReady()
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            // A tap can land while the API 28 file list is still settling. Retry only the verified row once.
            if (automation.rootInActiveWindow?.packageName?.toString() != pickerPackage) throw timeout
            tapRow()
            selectedOrConfirmationReady()
        }
        if (automation.rootInActiveWindow?.packageName?.toString() == pickerPackage) {
            val selected = generateSequence(checkNotNull(named(filename))) { it.parent }.any { it.isChecked || it.isSelected }
            check(selected || named("1 selected") != null || named("1 sélectionné") != null)
            clickNode(checkNotNull(confirm()))
        }
    }

    private fun waitFor(tag: String) = compose.waitUntil(30_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    private fun click(tag: String, scroll: Boolean = true) {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.let { SemanticsProperties.Disabled !in it.config } == true
        }
        val node = compose.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        node.assertIsEnabled().performClick()
    }
}
