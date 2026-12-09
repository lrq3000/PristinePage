package app.pristinepage

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.capture.AtelierCaptureViewModel
import app.pristinepage.capture.AtelierCaptureScreen
import app.pristinepage.capture.PhotoImportKind
import app.pristinepage.capture.PhotoPickerContract
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.library.ImportLibraryViewModel
import app.pristinepage.editor.EditorViewModel
import app.pristinepage.testing.SyntheticDocumentsProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run only on a dedicated synthetic-camera guest. These journeys never resume or discard an existing draft. */
@RunWith(AndroidJUnit4::class)
class CaptureEntryJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as PristinePageApplication

    @Test fun galleryAndFilesBothOpenFromAnEmptyScan() = runBlocking<Unit> {
        val acquisition = openNewScan()
        for ((kind, tag) in listOf(PhotoImportKind.GALLERY to "atelier-import-gallery", PhotoImportKind.FILES to "atelier-import-files")) {
            val intent = PhotoPickerContract(kind).createIntent(context, Unit)
            @Suppress("DEPRECATION")
            val expected = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            assertNotNull("No handler for $kind", expected)
            tap("atelier-camera-import")
            tap(tag)
            val automation = instrumentation.uiAutomation
            compose.waitUntil(15_000) { automation.rootInActiveWindow?.packageName?.toString() == expected }
            assertEquals(kind, acquisition.state.value.request?.kind)
            assertEquals(expected, automation.rootInActiveWindow?.packageName?.toString())
            assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            compose.waitUntil(15_000) { acquisition.state.value.let { !it.busy && it.request == null && it.draft?.pending == null } }
            assertEquals(0, acquisition.state.value.draft?.pages?.size)
            compose.onNodeWithTag("atelier-camera-import").assertIsEnabled()
        }
        compose.runOnUiThread { acquisition.leave(true) }
        compose.waitUntil(10_000) { !acquisition.state.value.open }
    }

    @Test fun cameraFreeGalleryAndFilesShowTheDisclosureAndReturnToTheOwnedDraft() = runBlocking<Unit> {
        withCameraFreeDraft(realProvider = false) { _, fixture, owner ->
            for ((kind, tag) in listOf(PhotoImportKind.GALLERY to "atelier-import-gallery", PhotoImportKind.FILES to "atelier-import-files")) {
                val picker = openPicker(kind, tag, owner)
                if (kind == PhotoImportKind.GALLERY) {
                    val navigation = setOf("Photos", "Albums", "Browse", "On this device", "Collections")
                    instrumentation.addResults(Bundle().apply {
                        putString("galleryHandler", picker)
                        putString("galleryNavigation", pickerNodes(picker).mapNotNull { node ->
                            node.text?.toString()?.takeIf { node.isVisibleToUser && it in navigation }
                        }.distinct().joinToString(","))
                    })
                }
                assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                compose.waitUntil(15_000) { owner.state.value.let { !it.busy && it.request == null && it.draft?.pending == null } }
                assertEquals(0, checkNotNull(owner.state.value.draft).pages.size)
                assertEquals(0, fixture.providerOpens)
            }
            compose.runOnUiThread { owner.leave(true) } // Only this invocation's isolated empty draft.
            compose.waitUntil(10_000) { !owner.state.value.open }
        }
    }

    @Test fun actualFilesSelectionCommitsAndReopensTheCompleteSyntheticHdrSource() = runBlocking<Unit> {
        withCameraFreeDraft(realProvider = true) { graph, _, owner ->
            val picker = openPicker(PhotoImportKind.FILES, "atelier-import-files", owner)
            val name = SyntheticDocumentsProvider.HDR_NAME
            if (findPickerControl(picker, setOf(name)) == null) {
                activatePickerControl(picker, setOf("Show roots", "Afficher les répertoires racines"))
                activatePickerControl(picker, setOf("PristinePage QA"))
            }
            val switchToList = pickerNodes(picker).singleOrNull {
                it.isEnabled && it.isVisibleToUser && it.isClickable && it.viewIdResourceName?.endsWith("/option_menu_list") == true
            }
            if (switchToList != null) check(switchToList.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            activatePickerControl(picker, setOf(name))
            val confirm = setOf("Open", "Select", "Ouvrir", "Sélectionner")
            try {
                compose.waitUntil(7_000) {
                    val active = instrumentation.uiAutomation.rootInActiveWindow
                    active?.packageName?.toString()?.let { it != picker || findPickerControl(picker, confirm) != null } == true
                }
            } catch (miss: ComposeTimeoutException) {
                val safeFixtureNames = setOf(name, "PristinePage QA", "Original A.png", "Original B.png", "Corrupt image.png")
                val active = pickerNodes(picker).filter { it.isVisibleToUser }.map { node ->
                    val id = node.viewIdResourceName?.substringAfterLast('/')
                    val label = node.text?.toString()?.takeIf { it in safeFixtureNames }
                    "$id:$label:${node.className}:${node.isSelected}:${node.isClickable}"
                }.distinct()
                throw AssertionError("Picker remained open after fixture tap: $active", miss)
            }
            if (instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == picker) {
                val picked = findPickerControl(picker, setOf(name))
                check(picked != null) { "The synthetic row is no longer visible; do not confirm a selection" }
                val selected = generateSequence(picked) { it.parent }.any { it.isSelected || it.isChecked }
                    || pickerNodes(picker).any { it.text?.toString() in setOf("1 selected", "1 sélectionné") }
                check(selected) { "No evidence of the synthetic selection; do not confirm" }
                activatePickerControl(picker, confirm)
            }
            try {
                compose.waitUntil(15_000) {
                    owner.state.value.let { !it.busy && it.request == null &&
                        (!it.draft?.pages.isNullOrEmpty() || it.importIssues.isNotEmpty() || it.error != null) }
                }
            } catch (miss: ComposeTimeoutException) {
                val state = owner.state.value
                val active = instrumentation.uiAutomation.rootInActiveWindow
                throw AssertionError("No HDR result: pickerVisible=${active?.packageName == picker}, request=${state.request?.kind}, " +
                    "busy=${state.busy}, pending=${state.draft?.pending != null}, pages=${state.draft?.pages?.size}", miss)
            }
            assertTrue("HDR import issues: ${owner.state.value.importIssues.map { it.error?.safeMessageKey }}, " +
                "owner error: ${owner.state.value.error?.safeMessageKey}", owner.state.value.importIssues.isEmpty() && owner.state.value.error == null)
            val page = checkNotNull(owner.state.value.draft).pages.single()
            tap("atelier-review-import")
            tap("atelier-finish-import")
            awaitWizard(owner, 0)
            tap("atelier-wizard-skip-frame")
            tap("atelier-wizard-confirm-skip")
            awaitWizard(owner, 1)
            tap("atelier-wizard-next")
            awaitWizard(owner, 2)
            tap("atelier-wizard-next")
            compose.waitUntil(20_000) { owner.state.value.saved != null }
            val album = checkNotNull(owner.state.value.saved)
            assertEquals(page.sourceId, graph.store.editablePages.load(album, page.pageId).sourceId)
            val saved = graph.store.committedSources.load(page.sourceId)
            assertArrayEquals(SyntheticDocumentsProvider.generateHdrJpeg(), saved.file.readBytes())
            graph.decoder.decode(page.sourceId.value, OutputSpec(PixelSize(48, 32), RenderPurpose.PREVIEW)).use { decoded ->
                assertEquals(PixelSize(48, 32), decoded.inspection.normalizedSize)
                assertTrue(decoded.inspection.conversionFingerprint.endsWith("/jpeg-ultrahdr-sdr-v1"))
            }
        }
    }

    private suspend fun withCameraFreeDraft(realProvider: Boolean, checkDraft: suspend
        (ApplicationImports, DocumentCatalogIntegrationTest.Fixture, AtelierCaptureViewModel) -> Unit) {
        assertEquals("Do not activate an unverified camera on the retained guest", PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(Manifest.permission.CAMERA))
        DocumentCatalogIntegrationTest.Fixture(realProvider = realProvider).use { fixture ->
            val services = fixture.services()
            val graph = fixture.open(services)
            val models = ViewModelStore()
            val owner = compose.runOnUiThread {
                val factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                          AtelierCaptureViewModel(context, services,
                              onPagesSaved = { _, _, _ -> check(realProvider) { "Cancel must not save pages" } }) as T
                }
                ViewModelProvider(models, factory)[AtelierCaptureViewModel::class.java].also { acquisition ->
                    val activity = compose.activity
                    activity.setContent {
                        MaterialTheme {
                            val state by acquisition.state.collectAsState()
                             AtelierCaptureScreen(state, acquisition, activity.activityResultRegistry, false, activity.window,
                                 { services.originalDefaultAtelier(graph.activation, checkNotNull(state.draft), it, 1024) },
                                 { services.originalDefaultAtelier(graph.activation, checkNotNull(state.draft), it, 224) })
                        }
                    }
                     acquisition.open(graph.activation, "Synthetic picker entry", null)
                }
            }
            try {
                compose.waitUntil(15_000) { owner.state.value.let { it.open && !it.busy && it.draft != null } }
                checkDraft(graph, fixture, owner)
            } finally {
                compose.runOnUiThread { compose.activity.setContent {}; models.clear() }
            }
        }
    }

    private fun openPicker(kind: PhotoImportKind, tag: String, owner: AtelierCaptureViewModel): String {
        val handler = checkNotNull(PhotoPickerContract(kind).createIntent(context, Unit).resolveActivity(context.packageManager)).packageName
        tap("atelier-camera-import")
        compose.onNodeWithText(context.getString(R.string.atelier_import_sdr_note)).assertIsDisplayed()
        tap(tag)
        compose.waitUntil(15_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == handler }
        assertEquals(kind, owner.state.value.request?.kind)
        return handler
    }

    private fun pickerNodes(picker: String): List<AccessibilityNodeInfo> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
        check(root.packageName?.toString() == picker) { "Unexpected picker window" }
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        return buildList {
            while (queue.isNotEmpty()) {
                check(size < 1_000)
                val node = queue.removeFirst()
                repeat(node.childCount) { node.getChild(it)?.let(queue::addLast) }
                add(node)
            }
        }
    }

    private fun findPickerControl(picker: String, labels: Set<String>): AccessibilityNodeInfo? {
        val matches = pickerNodes(picker).filter { node ->
            node.packageName?.toString() == picker && node.isVisibleToUser && node.isEnabled &&
                (node.text?.toString() in labels || node.contentDescription?.toString() in labels)
        }.distinct()
        check(matches.size <= 1) { "Ambiguous requested picker control" }
        return matches.singleOrNull()
    }

    private fun activatePickerControl(picker: String, labels: Set<String>) {
        try {
            compose.waitUntil(15_000) { findPickerControl(picker, labels) != null }
        } catch (miss: ComposeTimeoutException) {
            val safeLabels = labels + setOf("PristinePage QA", "Generated fixtures", "Original A.png", "Original B.png", "Corrupt image.png", "No items", "No files", "Open")
            val observed = pickerNodes(picker).mapNotNull { it.text?.toString()?.takeIf(safeLabels::contains) }.distinct()
            throw AssertionError("Missing fixture picker control $labels; matching visible fixture labels: $observed", miss)
        }
        val node = checkNotNull(findPickerControl(picker, labels))
        val document = SyntheticDocumentsProvider.HDR_NAME in labels
        if (!document) {
            val actionNode = generateSequence(node) { it.parent }.firstOrNull { it.isClickable && it.packageName?.toString() == picker }
            check(checkNotNull(actionNode).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            return
        }
        // Older DocumentsUI puts click handling on the list. The child's visible title proves which row to touch.
        val row = generateSequence(node) { it.parent }.firstOrNull { it.parent?.viewIdResourceName?.endsWith("/dir_list") == true } ?: node
        check(row.refresh() && row.isVisibleToUser && row.isEnabled)
        val bounds = Rect().also(row::getBoundsInScreen)
        check(!bounds.isEmpty)
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "input tap ${bounds.centerX()} ${bounds.centerY()}"
        )).use { check(it.readBytes().isEmpty()) }
    }

    @Test fun livePreviewCapturesAndSavesOnePage() = runBlocking<Unit> {
        assertEquals("Use only a guest with approved synthetic camera access", PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.CAMERA))
        val acquisition = openNewScan()
        val evidence = File(context.cacheDir, "t05-capture-witness")
        check(evidence.isDirectory || evidence.mkdirs())
        compose.onNodeWithTag("camera-preview").assertExists()
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasTestTag("camera-shutter") and hasClickAction() and isEnabled()).fetchSemanticsNodes().size == 1
        }
        val observedStage = File(evidence, "stage-observed.jpg")
        val observedSize = java.util.concurrent.atomic.AtomicInteger(-1)
        val watcher = Thread {
            // The camera can append a vendor trailer after the JPEG EOI, so keep the last stable full file.
            val deadline = System.currentTimeMillis() + 30_000
            var lastSize = -1
            while (System.currentTimeMillis() < deadline && !Thread.currentThread().isInterrupted) {
                val files = File(context.cacheDir, "capture-staging").listFiles()
                    ?.filter { it.isFile && it.extension == "jpg" }.orEmpty()
                for (file in files) {
                    val candidate = runCatching { file.readBytes() }.getOrNull() ?: continue
                    if (candidate.size != lastSize && candidate.size > 2) {
                        observedStage.writeBytes(candidate)
                        observedSize.set(candidate.size)
                        lastSize = candidate.size
                    }
                }
                try { Thread.sleep(5) } catch (_: InterruptedException) { return@Thread }
            }
        }.apply { start() }
        val viewfinder = instrumentation.uiAutomation.takeScreenshot()
        File(evidence, "viewfinder.png").outputStream().use { check(viewfinder.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        viewfinder.recycle()
        tap("camera-shutter")
        try {
            compose.waitUntil(25_000) { acquisition.state.value.let { it.draft?.pages?.size == 1 && !it.busy } }
        } catch (miss: ComposeTimeoutException) {
            watcher.interrupt()
            watcher.join(1_000)
            val state = acquisition.state.value
            // Keep the exact failed camera handoff and the safe error categories; never a raw exception message.
            File(context.cacheDir, "capture-staging").listFiles()?.filter { it.isFile && it.extension == "jpg" }?.forEach { stage ->
                runCatching { File(evidence, "failed-${stage.name}").writeBytes(stage.readBytes()) }
            }
            throw AssertionError("Camera still did not commit: request=${state.request?.kind} busy=${state.busy} " +
                "pending=${state.draft?.pending != null} pages=${state.draft?.pages?.size} " +
                "issues=${state.importIssues.map { "${it.error?.code}:${it.error?.safeMessageKey}" }} " +
                "error=${state.error?.code}:${state.error?.safeMessageKey}", miss)
        }
        watcher.interrupt()
        watcher.join(1_000)
        // If the handoff still exists, its current full bytes win over the last sample.
        File(context.cacheDir, "capture-staging").listFiles()
            ?.firstOrNull { it.isFile && it.extension == "jpg" }?.let { stage ->
                runCatching {
                    val final = stage.readBytes()
                    if (final.size > 2) { observedStage.writeBytes(final); observedSize.set(final.size) }
                }
            }
        val page = checkNotNull(acquisition.state.value.draft).pages.single()
        val graph = app.services.imports()
        val original = graph.store.committedSources.load(page.sourceId)
        assertTrue(original.byteCount > 0)
        val bytes = original.file.readBytes()
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), bytes.copyOf(2))
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val width = checkNotNull(bitmap).width
        val height = bitmap.height
        bitmap.recycle()
        assertTrue(width > 0 && height > 0)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(original.sourceByteHash, digest)
        File(evidence, "original.jpg").writeBytes(bytes)
        val observedDigest = if (observedSize.get() > 0) {
            val observed = observedStage.readBytes()
            java.security.MessageDigest.getInstance("SHA-256").digest(observed).joinToString("") { "%02x".format(it) }
        } else null
        // The camera may finalize EXIF after ImageCapture reports the file; the committed source hash is the authority.
        val stageFiles = File(context.cacheDir, "capture-staging").listFiles()
            ?.filter { it.isFile && it.extension == "jpg" }.orEmpty()
        val stageDigests = stageFiles.map { stage ->
            val stageBytes = stage.readBytes()
            val stageDigest = java.security.MessageDigest.getInstance("SHA-256").digest(stageBytes).joinToString("") { "%02x".format(it) }
            File(evidence, "stage-${stage.name}").writeBytes(stageBytes)
            // The live handoff can be an earlier camera write; record it without overriding the committed identity.
            stageDigest
        }
        File(evidence, "receipt.json").writeText(
            """{"pageId":"${page.pageId.value}","sourceId":"${page.sourceId.value}","sha256":"$digest",""" +
                """"byteCount":${bytes.size},"width":$width,"height":$height,"stageDigests":${stageDigests.size},"observedStage":${observedSize.get()},"observedDigest":"${observedDigest ?: ""}"}""",
            Charsets.UTF_8,
        )
        instrumentation.addResults(Bundle().apply {
            putString("capturePageId", page.pageId.value)
            putString("captureSourceId", page.sourceId.value)
            putString("captureSha256", digest)
            putInt("captureWidth", width)
            putInt("captureHeight", height)
        })

        tap("atelier-review-import")
        tap("atelier-finish-import")
        awaitWizard(acquisition, 0)
        // The editor preview node exists only when a rendered preview bitmap is displayed.
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-preview").fetchSemanticsNodes().isNotEmpty() }
        instrumentation.addResults(Bundle().apply { putString("captureFirstPreview", "rendered") })
        tap("atelier-wizard-skip-frame")
        tap("atelier-wizard-confirm-skip")
        awaitWizard(acquisition, 1)
        tap("atelier-wizard-next")
        awaitWizard(acquisition, 2)
        tap("atelier-wizard-next")
        val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
        compose.waitUntil(25_000) { !acquisition.state.value.open && library.state.value.document?.pages?.singleOrNull()?.pageId == page.pageId }
        val album = checkNotNull(library.state.value.document).document.documentId
        assertEquals(page.sourceId, graph.store.editablePages.load(album, page.pageId).sourceId)

        // Reopen the committed page through the ordinary album grid and prove its first preview loads.
        val tile = "original-page-${page.pageId.value}"
        compose.onNodeWithTag("document-overview").performScrollToNode(hasTestTag(tile))
        compose.onNodeWithTag(tile).performClick()
        val editor = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
        compose.waitUntil(25_000) { editor.session.value?.state?.value?.let { !it.loading && it.page?.pageId == page.pageId } == true }
        val reopened = editor.session.value?.state?.value?.page
        assertEquals(page.sourceId, reopened?.sourceId)
        instrumentation.addResults(Bundle().apply {
            putString("captureReopenSource", reopened?.sourceId?.value)
            putString("captureReopenPage", reopened?.pageId?.value)
        })
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-preview").fetchSemanticsNodes().isNotEmpty() }
        instrumentation.addResults(Bundle().apply { putString("captureReopen", "page ${page.pageId.value}") })
        compose.onNodeWithTag("editor-back").performClick()
    }

    private suspend fun openNewScan(): AtelierCaptureViewModel {
        check(app.services.imports().store.atelier.pending() == null) { "Preserve the existing draft; it does not belong to this test" }
        val owner = compose.runOnUiThread { ViewModelProvider(compose.activity)[AtelierCaptureViewModel::class.java] }
        tap("atelier-new")
        compose.waitUntil(15_000) { owner.state.value.let { it.open && !it.busy } }
        val state = owner.state.value
        assertNull(state.error)
        assertFalse(state.resumeChoice)
        assertTrue(checkNotNull(state.draft).pages.isEmpty())
        return owner
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).assertIsEnabled().performClick()

    private fun awaitWizard(owner: AtelierCaptureViewModel, step: Int) = compose.waitUntil(20_000) {
        owner.state.value.let { it.draft?.step == step && it.editor?.state?.value?.loading == false }
    }
}














