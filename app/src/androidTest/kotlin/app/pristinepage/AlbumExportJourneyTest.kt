package app.pristinepage

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.NamedAlbumExports
import app.pristinepage.data.repository.NamedExportDisposition
import app.pristinepage.data.repository.NamedExportRequest
import app.pristinepage.data.repository.NamedExportTicket
import app.pristinepage.data.repository.PrivateImportStore
import app.pristinepage.export.AlbumExportState
import app.pristinepage.export.AlbumExportViewModel
import app.pristinepage.export.ExportNotice
import app.pristinepage.export.ExportPagePlan
import app.pristinepage.export.ExportSize
import app.pristinepage.export.exportOutputs
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.image.export.AlbumJpegQuality
import app.pristinepage.library.ImportLibraryViewModel
import app.pristinepage.library.LibraryEvent
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic originals only. Product paths use a test-only local document provider and a test-only local ACTION_SEND recipient; no real external app, network or data is involved. */
@RunWith(AndroidJUnit4::class)
class AlbumExportJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun longPressExportsOnlyOneOfThreePagesAndOffersTheSinglePageFormats() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "Invoices ${UUID.randomUUID()}"
        val services = (context.applicationContext as PristinePageApplication).services
        val graph = services.imports()
        val root = File(context.cacheDir, "editor-journey-fixtures")
        check(root.isDirectory || root.mkdirs())
        val ids = List(3) { UUID.randomUUID().toString() }
        val files = ids.map { File(root, "$it.png") }
        val scratch = File(context.cacheDir.canonicalFile, "album-export-test-${UUID.randomUUID()}")
        val dimensions = listOf(1280 to 800, 90 to 70, 720 to 1280)
        try {
            for ((index, file) in files.withIndex()) {
                val (width, height) = dimensions[index]
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(listOf(Color.RED, Color.BLUE, Color.GREEN)[index])
                    // Off-center complementary marks distinguish orientation, wrong pages and invalid uniform readback.
                    val canvas = android.graphics.Canvas(bitmap)
                    val paint = android.graphics.Paint().apply { color = Color.WHITE }
                    canvas.drawRect(width * .1f, height * .1f, width * .25f, height * .24f, paint)
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            }
            val document = graph.store.documents.createDocument(title)
            val batch = graph.store.imports.beginImport(document, 1, null)
            val input = graph.photoImports.importProviderReferences(
                ids.map { "content://${context.packageName}.editor-fixtures/$it" }, batch.parentId,
            ).map { it as IngestResult.Committed }
            val overview = graph.store.catalog.load(document)
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(120_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(document)) }
            compose.waitUntil(120_000) {
                val state = library.state.value
                state.activation == graph.activation && state.document == overview && !state.loading && state.request == null
            }
            compose.onNodeWithTag("original-page-${input[1].pageId.value}").performTouchInput { longClick() }
            // The button is composed before the retained batch draft has loaded its saved recipes and initial selection.
            awaitEnabled("album-export-selected")
            compose.onNodeWithText(context.getString(R.string.atelier_batch_selected, 1)).assertIsDisplayed()
            compose.onNodeWithTag("album-export-selected").assertIsEnabled().performClick()
            compose.onNodeWithText("${title}_2.jpg").assertExists()
            compose.onNodeWithTag("album-export-format-jpeg").assertExists()
            compose.onNodeWithTag("album-export-format-png").assertExists()
            compose.onNodeWithTag("album-export-format-pdf").assertExists()
            compose.onNodeWithTag("album-export-format-image_zip").assertDoesNotExist()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-quality-balanced").assertIsSelected()
            compose.onNodeWithTag("album-export-quality-maximum").performClick().assertIsSelected()
            compose.onNodeWithTag("album-export-format-pdf").performClick()
            compose.onNodeWithTag("album-export-quality-maximum").assertDoesNotExist()
            compose.onNodeWithTag("album-export-format-jpeg").performClick()
            compose.onNodeWithTag("album-export-quality-maximum").assertIsSelected()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)
            val jpeg = uiAlbumArtifact(context, document, "image/jpeg", 100, listOf(2))
            val decodedJpeg = checkNotNull(BitmapFactory.decodeFile(jpeg.path))
            try {
                assertEquals(90 to 70, decodedJpeg.width to decodedJpeg.height)
                val pixel = decodedJpeg.getPixel(45, 35)
                assertTrue(Color.blue(pixel) > 240 && Color.red(pixel) < 15 && Color.green(pixel) < 15)
            } finally { decodedJpeg.recycle() }
            compose.onNodeWithTag("album-export-close").performClick()

            compose.onNodeWithText(context.getString(R.string.atelier_batch_cancel)).performClick()
            awaitEnabled("album-export-all")
            compose.onNodeWithTag("album-export-all").assertIsEnabled().performClick()
            compose.onNodeWithTag("album-export-format-image_zip").assertIsSelected()
            awaitEnabled("album-export-quality-smaller_file")
            compose.onNodeWithTag("album-export-quality-smaller_file").performClick().assertIsSelected()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)
            val fromUi = uiAlbumZipQuantizers(context, document, title)
            compose.onNodeWithTag("album-export-close").performClick()

            val selected = listOf(overview.pages[0], overview.pages[2])
            val plans = selected.map { ExportPagePlan(graph.store.editablePages.load(document, it.pageId), it.ordinal + 1) }
            val store = graph.store.albumExports
            // Repeat the same small JPEG with synthetic free-space readings; do not fill the guest disk.
            val small = listOf(ExportPagePlan(graph.store.editablePages.load(document, overview.pages[1].pageId), 2))
            val smallSettings = ExportSettings(ExportFormat.JPEG, exportOutputs(small, ExportSize.SMALL), null,
                AlbumJpegQuality.BALANCED.settings, emptyList(), AlbumExportScope(title, listOf(2)))
            val floor = 513L * 1024 * 1024
            val memory = ImageAllocationBudget(32L * 1024 * 1024)
            suspend fun exportSmall(scratchBytes: Long, artifactBytes: Long, request: NamedExportRequest,
                onTicket: suspend (NamedExportTicket) -> Unit): NamedAlbumExports.Ready =
                graph.store.withDefaultSourceRead { loan ->
                    val scratchParent = object : File(checkNotNull(scratch.parentFile).path) {
                        override fun getUsableSpace() = scratchBytes
                    }
                    val measuredScratch = object : File(scratch.path) {
                        override fun getParentFile() = scratchParent
                    }
                    val measuredArtifactVolume = object : File(context.filesDir.path) {
                        override fun getUsableSpace() = artifactBytes
                    }
                    val encoder = AlbumArtifactEncoder(measuredScratch, loan, graph.sourceRenderer.usingDefaultSource(loan),
                        memory, artifactVolume = measuredArtifactVolume)
                    store.exportDurably(graph.activation, document, overview.document.documentRevision, smallSettings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, request, onTicket)
                }
            suspend fun refuseSmall(scratchBytes: Long, artifactBytes: Long, reason: String, message: String) {
                val request = NamedExportRequest()
                val refusal = runCatching { exportSmall(scratchBytes, artifactBytes, request) { error("Refusal offered a ticket") } }
                assertNull(refusal.getOrNull())
                val failure = refusal.exceptionOrNull() as RepositoryFailure
                assertEquals(OperationErrorCode.RESOURCE_LIMIT, failure.error.code)
                assertEquals(reason, failure.error.safeMessageKey)
                assertNull(request.ticket)
                val dialog = AlbumExportState(visible = true).withFailure(failure)
                assertEquals(message, context.resources.getResourceEntryName(checkNotNull(dialog.errorMessageResource)))
                assertNull(dialog.filename)
                assertNull(dialog.disposition)
                assertNull(dialog.launch)
                assertNull(dialog.notice)
            }
            refuseSmall(floor - 1, floor, "named_export_disk_capacity", "album_export_disk_capacity")
            refuseSmall(floor, floor - 1, "named_export_disk_capacity", "album_export_disk_capacity")
            memory.reserve(memory.capacityBytes).use {
                refuseSmall(floor, floor, "export_jpeg_budget", "error_resource_limit")
            }
            val admitted = exportSmall(floor, floor, NamedExportRequest()) { }
            assertEquals("${title}_2.jpg", admitted.filename)
            assertEquals(admitted.artifactId, store.reopen(checkNotNull(admitted.ticket)).artifactId)

            val zipDimensions = listOf(listOf(1280 to 800, 720 to 1280), listOf(1024 to 640, 576 to 1024), listOf(640 to 400, 360 to 640))
            suspend fun <T> withEncoder(use: suspend (AlbumArtifactEncoder, PrivateImportStore.DefaultSourceRead) -> T): T =
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder(scratch, loan, graph.sourceRenderer.usingDefaultSource(loan),
                        graph.budget, artifactVolume = context.filesDir)
                    use(encoder, loan)
                }
            suspend fun exportZip(size: ExportSize, quality: AlbumJpegQuality): Pair<NamedAlbumExports.Ready, List<Int>> {
                val settings = ExportSettings(ExportFormat.IMAGE_ZIP, exportOutputs(plans, size), null,
                    quality.settings, emptyList(), AlbumExportScope(title, listOf(1, 3)))
                val produced = withEncoder { encoder, loan ->
                    // Model an absent scheduler; foreground completion still owns the same Room job.
                    store.exportDurably(graph.activation, document, overview.document.documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan) { }
                }
                val ticket = checkNotNull(produced.ticket)
                val artifact = services.reopenDefaultNamedExport(ticket)
                assertEquals(ticket, artifact.ticket)
                assertEquals(produced.artifactId, artifact.artifactId)
                assertEquals(produced.sha256, artifact.sha256)
                assertEquals(produced.byteCount, artifact.byteCount)
                assertFalse(store.cancel(ticket))
                assertFalse(store.retireUnstarted(ticket))
                assertEquals("$title.zip", artifact.filename)
                assertEquals("application/zip", artifact.mime)
                val quantizers = mutableListOf<Int>()
                store.copy(artifact) { verified, _ ->
                    val zip = ZipInputStream(verified)
                    for ((member, position) in listOf(1, 3).withIndex()) {
                        assertEquals("${title}_$position.jpg", zip.nextEntry.name)
                        val bytes = zip.readBytes()
                        quantizers += jpegQuantizerSum(bytes)
                        val decoded = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                        try {
                            assertEquals(zipDimensions[size.ordinal][member], decoded.width to decoded.height)
                            val pixel = decoded.getPixel(decoded.width / 2, decoded.height / 2)
                            assertTrue(if (position == 1) Color.red(pixel) > 240 && Color.green(pixel) < 15
                                else Color.green(pixel) > 240 && Color.red(pixel) < 15)
                            val mark = decoded.getPixel(decoded.width / 6, decoded.height / 6)
                            assertTrue(listOf(Color.red(mark), Color.green(mark), Color.blue(mark)).all { it > 235 })
                        } finally { decoded.recycle() }
                        zip.closeEntry()
                    }
                    assertNull(zip.nextEntry)
                }
                return artifact to quantizers
            }
            val balanced = ExportSize.entries.map { exportZip(it, AlbumJpegQuality.BALANCED).second }
            assertTrue("Changing pixel dimensions must not change the requested quantization", balanced.all { it == balanced.first() })
            val (result, smaller) = exportZip(ExportSize.COMPACT, AlbumJpegQuality.SMALLER_FILE)
            val (_, maximum) = exportZip(ExportSize.COMPACT, AlbumJpegQuality.MAXIMUM)
            assertEquals(smaller, listOf(fromUi.first(), fromUi.last()))
            for (member in smaller.indices) {
                assertTrue(maximum[member] < balanced[ExportSize.COMPACT.ordinal][member])
                assertTrue(balanced[ExportSize.COMPACT.ordinal][member] < smaller[member])
            }
            assertEquals(overview.pages, graph.store.catalog.load(document).pages)

            // Exercise the real provider against the same verified sparse archive without dispatching an external app.
            val shareId = UUID.randomUUID().toString()
            val folder = File(context.filesDir, "shared-exports/$shareId")
            check(folder.mkdirs())
            val share = File(folder, result.filename)
            try {
                check(share.createNewFile())
                store.copy(result) { source, _ -> share.outputStream().use { source.copyTo(it) } }
                val authority = "${context.packageName}.finished-exports"
                val uri = FileProvider.getUriForFile(context, authority, share)
                assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(uri, "r")?.close() }
                val metadata = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)
                checkNotNull(context.contentResolver.query(uri, metadata, null, null, null)).use { assertEquals(0, it.count) }
                store.recordShare(result, shareId, result.filename)
                context.contentResolver.query(uri, metadata, null, null, null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(result.filename, it.getString(0))
                    assertEquals(share.length(), it.getLong(1))
                }
                context.contentResolver.openInputStream(uri)!!.use { inputStream ->
                    ZipInputStream(inputStream).use { zip ->
                        assertEquals("${title}_1.jpg", zip.nextEntry.name)
                        zip.closeEntry()
                        assertEquals("${title}_3.jpg", zip.nextEntry.name)
                        zip.closeEntry()
                        assertNull(zip.nextEntry)
                    }
                }
                assertFalse(store.retireUnstarted(checkNotNull(result.ticket)))
                assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }
                val foreign = Uri.withAppendedPath(checkNotNull(uri.buildUpon().path("/finished_exports/$shareId").build()), "Unrelated.zip")
                assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(foreign, "r")?.close() }
                checkNotNull(context.contentResolver.query(foreign, metadata, null, null, null)).use { assertEquals(0, it.count) }
                store.revokeShare(result, shareId)
                assertTrue(share.exists()) // Metadata revocation blocks new opens independently of unlink.
                assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(uri, "r")?.close() }
                checkNotNull(context.contentResolver.query(uri, metadata, null, null, null)).use { assertEquals(0, it.count) }
            } finally {
                share.delete()
                folder.delete()
            }

            val settings = ExportSettings(ExportFormat.IMAGE_ZIP, exportOutputs(plans, ExportSize.SMALL), null,
                AlbumJpegQuality.BALANCED.settings, emptyList(), AlbumExportScope(title, listOf(1, 3)))
            val canceledRequest = NamedExportRequest()
            val canceledDelivery = runCatching {
                withEncoder { encoder, loan ->
                    store.exportDurably(graph.activation, document, overview.document.documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, canceledRequest) {
                        canceledRequest.requestCancel()
                        throw CancellationException("Synthetic user cancellation after freeze")
                    }
                }
            }.exceptionOrNull()
            assertTrue(canceledDelivery is CancellationException)
            val canceled = checkNotNull(canceledRequest.ticket)
            assertEquals(NamedExportDisposition.CANCELED, canceledRequest.cancellation)
            assertTrue(store.retireUnstarted(canceled))
            assertFalse(store.retireUnstarted(canceled))
            assertEquals(OperationErrorCode.SESSION_EXPIRED,
                (runCatching { store.reopen(canceled) }.exceptionOrNull() as RepositoryFailure).error.code)

            val cancelDuringWrite = NamedExportRequest()
            val failedWrite = runCatching {
                withEncoder { encoder, loan ->
                    val writeFailure = object : NamedAlbumExports.Encoder {
                        override suspend fun check(snapshot: ExportSnapshot): OperationError? = encoder.check(snapshot)
                        override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact =
                            object : NamedAlbumExports.PreparedArtifact {
                                override fun write(sink: java.io.OutputStream, checkpoint: () -> Unit) {
                                    cancelDuringWrite.requestCancel()
                                    throw IOException("Synthetic staged write failure after user Cancel")
                                }
                                override fun verify(closed: File, checkpoint: () -> Unit) = error("Failed staging cannot verify")
                                override fun close() = Unit
                            }
                    }
                    store.exportDurably(graph.activation, document, overview.document.documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, writeFailure, loan, cancelDuringWrite) { }
                }
            }.exceptionOrNull()
            assertEquals(OperationErrorCode.STORAGE_FAILED, (failedWrite as RepositoryFailure).error.code)
            val canceledWrite = checkNotNull(cancelDuringWrite.ticket)
            assertEquals(NamedExportDisposition.CANCELED, cancelDuringWrite.cancellation)
            assertEquals(NamedExportDisposition.CANCELED, store.status(canceledWrite))
            withEncoder { encoder, loan -> store.execute(canceledWrite, encoder, loan) }
            assertEquals(OperationErrorCode.CANCELED,
                (runCatching { store.reopen(canceledWrite) }.exceptionOrNull() as RepositoryFailure).error.code)

            // Stop the foreground adapter after Room returns the committed intent, before an enqueue or encoder entry.
            var missed: NamedExportTicket? = null
            val refusedDelivery = runCatching {
                withEncoder { encoder, loan ->
                    store.exportDurably(graph.activation, document, overview.document.documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan) { ticket ->
                        missed = ticket
                        throw IOException("Synthetic lost enqueue")
                    }
                }
            }.exceptionOrNull() as RepositoryFailure
            assertEquals(OperationErrorCode.STORAGE_FAILED, refusedDelivery.error.code)
            val ticket = checkNotNull(missed)
            var cursor: Long? = null
            var through: Long? = null
            var rediscovered = false
            do {
                val batch = store.pending(graph.activation, cursor, through, 32)
                rediscovered = ticket in batch.tickets
                cursor = batch.continuation
                through = batch.through
            } while (!rediscovered && cursor != null)
            assertTrue(rediscovered)
            assertEquals(OperationErrorCode.REVISION_CONFLICT,
                (runCatching { store.reopen(ticket) }.exceptionOrNull() as RepositoryFailure).error.code)

            val foreignActivation = graph.activation.copy(number = graph.activation.number + 1)
            assertEquals(OperationErrorCode.SOURCE_UNAVAILABLE,
                (runCatching {
                    withEncoder { encoder, loan -> store.execute(ticket.copy(activation = foreignActivation), encoder, loan) }
                }.exceptionOrNull() as RepositoryFailure).error.code)
            assertTrue(graph.store.documents.renameDocument(document, overview.document.documentRevision, "$title renamed")
                is DocumentMutationResult.Applied)
            val firstOwner = UUID.nameUUIDFromBytes("named-export-owner-v1/${ticket.jobId.value}/1".encodeToByteArray())
            val marker = File(context.filesDir, "store/ownership/operations/$firstOwner.owner")
            val lowStorage = object : NamedAlbumExports.Encoder {
                override suspend fun check(snapshot: ExportSnapshot) =
                    OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "synthetic_low_storage", ticket.jobId.value)
                override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact =
                    error("Resource refusal cannot prepare an encoder")
            }
            repeat(3) {
                val refusal = runCatching {
                    graph.store.withDefaultSourceRead { loan -> store.execute(ticket, lowStorage, loan) }
                }.exceptionOrNull() as RepositoryFailure
                assertEquals(OperationErrorCode.RESOURCE_LIMIT, refusal.error.code)
                assertFalse(refusal.error.retryable)
                assertFalse(marker.exists())
            }
            withEncoder { encoder, loan -> store.execute(ticket, encoder, loan) }
            assertTrue(marker.isFile)
            val resumed = store.reopen(ticket)
            withEncoder { encoder, loan -> store.execute(ticket, encoder, loan) }
            assertEquals(resumed.artifactId, store.reopen(ticket).artifactId)
            assertEquals("$title.zip", resumed.filename)
            store.copy(resumed) { source, _ ->
                ZipInputStream(source).use { zip ->
                    assertEquals("${title}_1.jpg", zip.nextEntry.name)
                    zip.closeEntry()
                    assertEquals("${title}_3.jpg", zip.nextEntry.name)
                    zip.closeEntry()
                    assertNull(zip.nextEntry)
                }
            }
        } finally {
            files.forEach { it.delete() }
            Files.deleteIfExists(scratch.toPath())
        }
    }

    @Test fun pngSingleAndMultiPageExportsKeepPngMembersAndOpaqueColor(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "Png ${UUID.randomUUID()}"
        val services = (context.applicationContext as PristinePageApplication).services
        val graph = services.imports()
        val root = File(context.cacheDir, "editor-journey-fixtures")
        check(root.isDirectory || root.mkdirs())
        val ids = List(2) { UUID.randomUUID().toString() }
        val dimensions = listOf(1280 to 800, 720 to 1280)
        val colors = listOf(Color.RED, Color.GREEN)
        try {
            for (index in ids.indices) {
                val (width, height) = dimensions[index]
                val file = File(root, "${ids[index]}.png")
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(colors[index])
                    val canvas = android.graphics.Canvas(bitmap)
                    val paint = android.graphics.Paint().apply { color = Color.WHITE }
                    canvas.drawRect(width * .1f, height * .1f, width * .25f, height * .24f, paint)
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            }
            val document = graph.store.documents.createDocument(title)
            val batch = graph.store.imports.beginImport(document, 1, null)
            val input = graph.photoImports.importProviderReferences(
                ids.map { "content://${context.packageName}.editor-fixtures/$it" }, batch.parentId,
            ).map { it as IngestResult.Committed }
            val overview = graph.store.catalog.load(document)
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(120_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(document)) }
            compose.waitUntil(120_000) {
                val state = library.state.value
                state.activation == graph.activation && state.document == overview && !state.loading && state.request == null
            }

            // Multi-page PNG is an ordered image set in a ZIP, never a JPEG re-encode.
            awaitEnabled("album-export-all")
            compose.onNodeWithTag("album-export-all").performClick()
            compose.onNodeWithText("$title.zip").assertExists()
            compose.onNodeWithTag("album-export-format-image_zip").assertIsSelected()
            awaitEnabled("album-export-format-png")
            compose.onNodeWithTag("album-export-format-png").performClick()
            compose.onNodeWithTag("album-export-quality-maximum").assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.album_export_png_zip_note)).assertExists()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)
            val archive = uiAlbumPngArtifact(context, document, "application/zip", listOf(1, 2))
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                for (position in 1..2) {
                    assertEquals("${title}_$position.png", zip.nextEntry.name)
                    val bytes = zip.readBytes()
                    zip.closeEntry()
                    val decoded = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    try {
                        val expected = dimensions[position - 1]
                        val scale = minOf(1.0, 1024.0 / maxOf(expected.first, expected.second))
                        assertEquals(maxOf(1, kotlin.math.floor(expected.first * scale).toInt()) to
                            maxOf(1, kotlin.math.floor(expected.second * scale).toInt()),
                            decoded.width to decoded.height)
                        val pixel = decoded.getPixel(decoded.width / 2, decoded.height / 2)
                        assertEquals(255, Color.alpha(pixel))
                        if (position == 1) {
                            assertTrue(Color.red(pixel) > 240 && Color.green(pixel) < 15 && Color.blue(pixel) < 15)
                        } else {
                            assertTrue(Color.green(pixel) > 240 && Color.red(pixel) < 15 && Color.blue(pixel) < 15)
                        }
                    } finally { decoded.recycle() }
                }
                assertNull(zip.nextEntry)
            }
            compose.onNodeWithTag("album-export-close").performClick()
            awaitEnabled("album-export-all")

            // A one-page PNG review stays a direct .png image.
            compose.onNodeWithTag("original-page-${input[1].pageId.value}").performTouchInput { longClick() }
            awaitEnabled("album-export-selected")
            compose.onNodeWithTag("album-export-selected").performClick()
            compose.onNodeWithText("${title}_2.jpg").assertExists()
            compose.onNodeWithTag("album-export-format-jpeg").assertIsSelected()
            awaitEnabled("album-export-format-png")
            compose.onNodeWithTag("album-export-format-png").performClick()
            compose.onNodeWithText("${title}_2.png").assertExists()
            compose.onNodeWithTag("album-export-quality-maximum").assertDoesNotExist()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)
            val png = uiAlbumPngArtifact(context, document, "image/png", listOf(2))
            val decoded = checkNotNull(BitmapFactory.decodeFile(png.path))
            try {
                assertEquals(576 to 1024, decoded.width to decoded.height)
                val pixel = decoded.getPixel(288, 512)
                assertEquals(255, Color.alpha(pixel))
                assertTrue(Color.green(pixel) > 240 && Color.red(pixel) < 15 && Color.blue(pixel) < 15)
            } finally { decoded.recycle() }
            compose.onNodeWithTag("album-export-close").performClick()
        } finally {
            ids.forEach { File(root, "$it.png").delete() }
        }
    }

    @Test fun ordinaryAlbumPdfIsVerifiedAndSharedThroughTheFileProvider(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "Album PDF ${UUID.randomUUID()}"
        val services = (context.applicationContext as PristinePageApplication).services
        val graph = services.imports()
        val root = File(context.cacheDir, "editor-journey-fixtures")
        check(root.isDirectory || root.mkdirs())
        val ids = List(2) { UUID.randomUUID().toString() }
        val files = ids.map { File(root, "$it.png") }
        val dimensions = listOf(1280 to 800, 720 to 1280)
        val colors = listOf(Color.RED, Color.GREEN)
        val shareRoot = File(context.filesDir, "shared-exports")
        val shareBefore = shareRoot.listFiles()?.map { it.name }?.toSet() ?: emptySet()
        val witness = File(context.cacheDir, "t11-pdf-share-witness").apply { deleteRecursively(); check(mkdirs()) }
        var createdShare: File? = null
        try {
            for ((index, file) in files.withIndex()) {
                val (width, height) = dimensions[index]
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(colors[index])
                    val canvas = android.graphics.Canvas(bitmap)
                    val paint = android.graphics.Paint().apply { color = Color.WHITE }
                    canvas.drawRect(width * .1f, height * .1f, width * .25f, height * .24f, paint)
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            }
            val document = graph.store.documents.createDocument(title)
            val batch = graph.store.imports.beginImport(document, 1, null)
            graph.photoImports.importProviderReferences(
                ids.map { "content://${context.packageName}.editor-fixtures/$it" }, batch.parentId,
            )
            val overview = graph.store.catalog.load(document)
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(120_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(document)) }
            compose.waitUntil(120_000) {
                val state = library.state.value
                state.activation == graph.activation && state.document == overview && !state.loading && state.request == null
            }
            awaitEnabled("album-export-all")
            compose.onNodeWithTag("album-export-all").assertIsEnabled().performClick()
            // The dialog composes before its page list and busy state settle; a
            // disabled chip would ignore the click and leave the default format.
            // The unaccelerated API 26/27 guests need a wider review-load budget.
            awaitEnabled("album-export-format-pdf", 300_000)
            compose.onNodeWithTag("album-export-format-pdf").performClick().assertIsSelected()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)

            // This is the exact PDF the ordinary UI path journaled and verified.
            val pdf = uiAlbumArtifact(context, document, "application/pdf", null, listOf(1, 2), 32L * 1024 * 1024)
            val sizes = listOf(1024 to 640, 576 to 1024)
            PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { reader ->
                assertEquals(2, reader.pageCount)
                for (index in sizes.indices) reader.openPage(index).use { page ->
                    assertEquals(sizes[index].first / 2, page.width)
                    assertEquals(sizes[index].second / 2, page.height)
                    val bitmap = Bitmap.createBitmap(sizes[index].first, sizes[index].second, Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap, null, android.graphics.Matrix().apply { setScale(2f, 2f) },
                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                        if (index == 0) assertTrue(Color.red(center) > 240 && Color.green(center) < 15)
                        else assertTrue(Color.green(center) > 240 && Color.red(center) < 15)
                        val mark = bitmap.getPixel(bitmap.width / 6, bitmap.height / 6)
                        assertTrue(listOf(Color.red(mark), Color.green(mark), Color.blue(mark)).all { it > 235 })
                    } finally { bitmap.recycle() }
                }
            }

            // Save as writes the exact private PDF through the platform document contract to a local provider.
            compose.onNodeWithTag("album-export-save-as").assertIsEnabled()
            val exportCopy = File(witness, "export.pdf")
            pdf.copyTo(exportCopy, overwrite = true)
            val exportSha = sha256(exportCopy)
            val export = ViewModelProvider(compose.activity)[AlbumExportViewModel::class.java]
            clearDestinations()
            val destinationUri = seedDestination("$title.pdf", null)
            assertDocumentDestination(context, destinationUri)
            val saveAs = saveAsPicker(context, export, "application/pdf")
            assertEquals("$title.pdf", saveAs.title)
            completeSaveAs(context, export, saveAs, destinationUri)
            assertEquals("notice=${export.state.value.notice} error=${export.state.value.error?.code} " +
                "busy=${export.state.value.busy} waiting=${export.state.value.waitingForTarget} " +
                "filename=${export.state.value.filename} library=${library.state.value.activation} " +
                "expected=${graph.activation}",
                ExportNotice.SAVED, export.state.value.notice)
            assertEquals("$title.pdf", export.state.value.filename)
            val destinationBytes = readDestination(context, destinationUri)
            assertEquals(exportSha, sha256(destinationBytes))
            File(witness, "ordinary-destination.pdf").writeBytes(destinationBytes)
            context.contentResolver.query(destinationUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE),
                null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("$title.pdf", cursor.getString(0))
                assertEquals(destinationBytes.size.toLong(), cursor.getLong(1))
            }
            PdfRenderer(checkNotNull(context.contentResolver.openFileDescriptor(destinationUri, "r"))).use { reader ->
                assertEquals(2, reader.pageCount)
                assertEquals(512, reader.openPage(0).use { it.width })
                assertEquals(320, reader.openPage(0).use { it.height })
                assertEquals(288, reader.openPage(1).use { it.width })
                assertEquals(512, reader.openPage(1).use { it.height })
            }

            val cancelSeed = destinationNames()
            val cancel = saveAsPicker(context, export, "application/pdf")
            completeSaveAs(context, export, cancel, null)
            assertNull(export.state.value.notice)
            assertEquals(cancelSeed, destinationNames())
            assertEquals("$title.pdf", export.state.value.filename)

            val existing = "existing destination bytes".toByteArray()
            val conflictUri = seedDestination("conflict.pdf", existing)
            assertDocumentDestination(context, conflictUri)
            val conflict = saveAsPicker(context, export, "application/pdf")
            completeSaveAs(context, export, conflict, conflictUri)
            assertEquals(ExportNotice.PARTIAL_OUTPUT, export.state.value.notice)
            assertArrayEquals(existing, readDestination(context, conflictUri))
            assertEquals("$title.pdf", export.state.value.filename)

            val failureUri = seedDestination("failure.pdf", null)
            assertDocumentDestination(context, failureUri)
            failNextDestinationWrite()
            val failure = saveAsPicker(context, export, "application/pdf")
            completeSaveAs(context, export, failure, failureUri)
            assertEquals(ExportNotice.PARTIAL_OUTPUT, export.state.value.notice)
            assertEquals(0, readDestination(context, failureUri).size)
            assertEquals("$title.pdf", export.state.value.filename)

            // A test-only local ACTION_SEND recipient is selected through the real system chooser.
            val recipient = shareToRecipient(export, exportSha, File(witness, "ordinary-received.pdf")) {
                compose.onNodeWithTag("album-export-share").assertIsEnabled().performClick()
            }
            compose.onNodeWithTag("album-export-close").assertExists()

            val shareDir = checkNotNull(shareRoot.listFiles()?.singleOrNull { it.isDirectory && it.name !in shareBefore })
            createdShare = shareDir
            val shared = checkNotNull(shareDir.listFiles()?.singleOrNull())
            assertTrue("Shared output is not a PDF: ${shared.name}", shared.name.endsWith(".pdf"))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.finished-exports", shared)
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME,
                android.provider.OpenableColumns.SIZE), null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(shared.name, cursor.getString(0))
                assertEquals(shared.length(), cursor.getLong(1))
            }
            PdfRenderer(checkNotNull(context.contentResolver.openFileDescriptor(uri, "r"))).use { reader ->
                assertEquals(2, reader.pageCount)
            }
            val sharedCopy = File(witness, "shared.pdf")
            context.contentResolver.openInputStream(uri)!!.use { input -> sharedCopy.outputStream().use { input.copyTo(it) } }
            val sharedSha = sha256(sharedCopy)
            assertEquals(exportSha, sharedSha)
            assertEquals(exportCopy.length(), sharedCopy.length())
            assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }

            compose.onNodeWithText(context.getString(R.string.album_export_stop_sharing)).performClick()
            compose.waitUntil(120_000) { !export.state.value.shared }
            assertFalse(shared.exists())
            assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(uri, "r")?.close() }
            File(witness, "receipt.json").writeText(JSONObject().apply {
                put("title", title)
                put("pdfSha256", exportSha)
                put("pdfBytes", exportCopy.length())
                put("pages", 2)
                put("pageSizes", JSONArray(listOf(JSONArray(listOf(512, 320)), JSONArray(listOf(288, 512)))))
                put("shareSha256", sharedSha)
                put("shareBytes", sharedCopy.length())
                put("destination", JSONObject().apply {
                    put("uri", destinationUri.toString())
                    put("sha256", exportSha)
                    put("bytes", destinationBytes.size)
                })
                put("saveAsAction", saveAs.action)
                put("saveAsType", saveAs.type)
                put("saveAsTitle", saveAs.title)
                put("saveAsPicker", saveAs.pickerLine)
                put("cancelNoDestination", true)
                put("conflictExistingUnchanged", true)
                put("failureRefused", true)
                put("recipient", recipient)
                put("providerReadback", true)
                put("shareRevoked", true)
            }.toString(2))
            compose.onNodeWithTag("album-export-close").performClick()
        } finally {
            files.forEach { it.delete() }
            createdShare?.let { directory ->
                directory.listFiles()?.forEach { it.delete() }
                directory.delete()
            }
        }
        Unit
    }

    @Test fun selectedPagesExportWithFrozenOrderRecipesAndSharedBytes(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "Selected export ${UUID.randomUUID()}"
        val services = (context.applicationContext as PristinePageApplication).services
        val graph = services.imports()
        val root = File(context.cacheDir, "editor-journey-fixtures")
        check(root.isDirectory || root.mkdirs())
        val ids = List(4) { UUID.randomUUID().toString() }
        val files = ids.map { File(root, "$it.png") }
        val dimensions = listOf(1280 to 800, 900 to 600, 720 to 1280, 640 to 480)
        val colors = listOf(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW)
        val shareRoot = File(context.filesDir, "shared-exports")
        val shareBefore = shareRoot.listFiles()?.map { it.name }?.toSet() ?: emptySet()
        val witness = File(context.cacheDir, "t11-selected-witness").apply { deleteRecursively(); check(mkdirs()) }
        var createdShare: File? = null
        try {
            for ((index, file) in files.withIndex()) {
                val (width, height) = dimensions[index]
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(colors[index])
                    val canvas = android.graphics.Canvas(bitmap)
                    val paint = android.graphics.Paint().apply { color = Color.WHITE }
                    canvas.drawRect(width * .1f, height * .1f, width * .25f, height * .24f, paint)
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            }
            val document = graph.store.documents.createDocument(title)
            val batch = graph.store.imports.beginImport(document, 1, null)
            val imported = graph.photoImports.importProviderReferences(
                ids.map { "content://${context.packageName}.editor-fixtures/$it" }, batch.parentId,
            ).map { it as IngestResult.Committed }
            val overview = graph.store.catalog.load(document)
            val library = compose.runOnUiThread { ViewModelProvider(compose.activity)[ImportLibraryViewModel::class.java].session }
            compose.waitUntil(120_000) { !library.state.value.loading }
            compose.runOnUiThread { library.accept(LibraryEvent.Open(document)) }
            compose.waitUntil(120_000) {
                val state = library.state.value
                state.activation == graph.activation && state.document == overview && !state.loading && state.request == null
            }
            val first = imported[0].pageId
            val third = imported[2].pageId
            val revision = overview.document.documentRevision

            // Explicit UI selection of pages 1 and 3, then a saved recipe change.
            compose.onNodeWithTag("document-overview").performScrollToNode(hasTestTag("original-page-${first.value}"))
            compose.onNodeWithTag("original-page-${first.value}").performTouchInput { longClick() }
            awaitEnabled("album-export-selected")
            compose.onNodeWithText(context.getString(R.string.atelier_batch_selected, 1)).assertIsDisplayed()
            batchPage(third).performClick()
            batchHeader()
            compose.onNodeWithText(context.getString(R.string.atelier_batch_selected, 2)).assertIsDisplayed()
            batchControl("rotate").performClick()
            batchControl("done").performClick()
            compose.waitUntil(120_000) { library.state.value.document?.document?.documentRevision == revision + 1 }
            val saved = graph.store.catalog.load(document)
            assertEquals(revision + 1, saved.document.documentRevision)
            assertEquals(listOf(1, 0, 1, 0), imported.map { graph.store.editablePages.load(document, it.pageId).recipe.geometry.outputQuarterTurns })

            // Reopen the clean selection. The saved recipes, not the pre-batch overview, must freeze.
            compose.onNodeWithTag("document-overview").performScrollToNode(hasTestTag("original-page-${first.value}"))
            compose.onNodeWithTag("original-page-${first.value}").performTouchInput { longClick() }
            awaitEnabled("album-export-selected")
            batchPage(third).performClick()
            batchHeader()
            compose.onNodeWithText(context.getString(R.string.atelier_batch_selected, 2)).assertIsDisplayed()

            // Selected PDF: two pages in album order, with the saved quarter turns.
            batchHeader()
            compose.onNodeWithTag("album-export-selected").assertIsEnabled().performClick()
            compose.onNodeWithText(context.getString(R.string.album_export_count, 2)).assertExists()
            awaitEnabled("album-export-format-pdf")
            compose.onNodeWithTag("album-export-format-pdf").performClick().assertIsSelected()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)
            val export = ViewModelProvider(compose.activity)[AlbumExportViewModel::class.java]
            assertEquals("$title.pdf", export.state.value.filename)
            val pdf = uiAlbumArtifact(context, document, "application/pdf", null, listOf(1, 3), 32L * 1024 * 1024)
            val pdfSha = sha256(pdf)
            pdf.copyTo(File(witness, "selected.pdf"), overwrite = true)
            PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { reader ->
                assertEquals(2, reader.pageCount)
                val pages = listOf(320 to 512, 512 to 288)
                for (index in pages.indices) reader.openPage(index).use { page ->
                    assertEquals(pages[index].first, page.width)
                    assertEquals(pages[index].second, page.height)
                    val bitmap = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap, null, android.graphics.Matrix().apply { setScale(2f, 2f) },
                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                        if (index == 0) assertTrue(Color.red(center) > 240 && Color.green(center) < 15)
                        else assertTrue(Color.green(center) > 240 && Color.red(center) < 15)
                    } finally { bitmap.recycle() }
                }
            }
            val pdfIdentity = selectedSnapshot(context, document, "application/pdf", listOf(1, 3), listOf(first, third),
                listOf(640 to 1024, 1024 to 576))

            // Save as writes the exact selected PDF through the platform document contract to a local provider.
            clearDestinations()
            val destinationUri = seedDestination("$title.pdf", null)
            assertDocumentDestination(context, destinationUri)
            val saveAs = saveAsPicker(context, export, "application/pdf")
            assertEquals("$title.pdf", saveAs.title)
            completeSaveAs(context, export, saveAs, destinationUri)
            assertEquals("notice=${export.state.value.notice} error=${export.state.value.error?.code} " +
                "busy=${export.state.value.busy} waiting=${export.state.value.waitingForTarget} " +
                "filename=${export.state.value.filename} library=${library.state.value.activation} " +
                "expected=${graph.activation}",
                ExportNotice.SAVED, export.state.value.notice)
            val destinationBytes = readDestination(context, destinationUri)
            assertEquals(pdfSha, sha256(destinationBytes))
            File(witness, "selected-destination.pdf").writeBytes(destinationBytes)
            PdfRenderer(checkNotNull(context.contentResolver.openFileDescriptor(destinationUri, "r"))).use { reader ->
                assertEquals(2, reader.pageCount)
                assertEquals(320, reader.openPage(0).use { it.width })
                assertEquals(512, reader.openPage(0).use { it.height })
                assertEquals(512, reader.openPage(1).use { it.width })
                assertEquals(288, reader.openPage(1).use { it.height })
            }
            context.contentResolver.query(destinationUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE),
                null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("$title.pdf", cursor.getString(0))
                assertEquals(destinationBytes.size.toLong(), cursor.getLong(1))
            }

            // Share exactly the selected PDF through the durable provider lease to a local chooser recipient.
            var providerReadback = false
            var shareRevoked = false
            val recipient = shareToRecipient(export, pdfSha, File(witness, "selected-received.pdf")) {
                compose.onNodeWithTag("album-export-share").assertIsEnabled().performClick()
            }
            val shareDir = checkNotNull(shareRoot.listFiles()?.singleOrNull { it.isDirectory && it.name !in shareBefore })
            createdShare = shareDir
            val shared = checkNotNull(shareDir.listFiles()?.singleOrNull())
            assertEquals("$title.pdf", shared.name)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.finished-exports", shared)
            val metadata = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)
            context.contentResolver.query(uri, metadata, null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(shared.name, cursor.getString(0))
                assertEquals(shared.length(), cursor.getLong(1))
            }
            val sharedCopy = File(witness, "shared.pdf")
            context.contentResolver.openInputStream(uri)!!.use { input -> sharedCopy.outputStream().use { input.copyTo(it) } }
            assertEquals(pdfSha, sha256(sharedCopy))
            providerReadback = true
            PdfRenderer(checkNotNull(context.contentResolver.openFileDescriptor(uri, "r"))).use { reader ->
                assertEquals(2, reader.pageCount)
            }
            assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }
            compose.onNodeWithText(context.getString(R.string.album_export_stop_sharing)).performClick()
            compose.waitUntil(120_000) { !export.state.value.shared }
            assertFalse(shared.exists())
            assertThrows(FileNotFoundException::class.java) { context.contentResolver.openFileDescriptor(uri, "r")?.close() }
            context.contentResolver.query(uri, metadata, null, null, null)!!.use { assertEquals(0, it.count) }
            shareRevoked = true
            compose.onNodeWithTag("album-export-close").performClick()

            // Selected ZIP: the same two pages and saved recipes under their album-position names.
            batchHeader()
            awaitEnabled("album-export-selected")
            compose.onNodeWithTag("album-export-selected").assertIsEnabled().performClick()
            compose.onNodeWithText(context.getString(R.string.album_export_count, 2)).assertExists()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)
            assertEquals("$title.zip", export.state.value.filename)
            val zip = uiAlbumArtifact(context, document, "application/zip", 92, listOf(1, 3), 32L * 1024 * 1024)
            zip.copyTo(File(witness, "selected.zip"), overwrite = true)
            val entries = ZipInputStream(zip.inputStream()).use { archive ->
                val result = mutableListOf<Pair<String, ByteArray>>()
                while (true) {
                    val entry = archive.nextEntry ?: break
                    result += entry.name to archive.readBytes()
                    archive.closeEntry()
                }
                result
            }
            assertEquals(listOf("${title}_1.jpg", "${title}_3.jpg"), entries.map { it.first })
            entries.forEachIndexed { index, (_, bytes) ->
                val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try {
                    assertEquals(if (index == 0) 640 else 1024, bitmap.width)
                    assertEquals(if (index == 0) 1024 else 576, bitmap.height)
                    val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                    if (index == 0) assertTrue(Color.red(center) > 240 && Color.green(center) < 15)
                    else assertTrue(Color.green(center) > 240 && Color.red(center) < 15)
                } finally { bitmap.recycle() }
            }
            val zipIdentity = selectedSnapshot(context, document, "application/zip", listOf(1, 3), listOf(first, third),
                listOf(640 to 1024, 1024 to 576))
            compose.onNodeWithTag("album-export-close").performClick()

            // Selected single-page JPEG: only page 3, with its saved turn and position name.
            batchHeader()
            awaitEnabled("album-export-selected")
            batchPage(first).performClick()
            batchHeader()
            compose.onNodeWithText(context.getString(R.string.atelier_batch_selected, 1)).assertIsDisplayed()
            compose.onNodeWithTag("album-export-selected").assertIsEnabled().performClick()
            compose.onNodeWithText(context.getString(R.string.album_export_count, 1)).assertExists()
            awaitEnabled("album-export-generate")
            compose.onNodeWithTag("album-export-generate").performClick()
            awaitReady(context)
            assertEquals("${title}_3.jpg", export.state.value.filename)
            val jpeg = uiAlbumArtifact(context, document, "image/jpeg", 92, listOf(3), 16L * 1024 * 1024)
            jpeg.copyTo(File(witness, "selected.jpg"), overwrite = true)
            val decoded = checkNotNull(BitmapFactory.decodeFile(jpeg.path))
            try {
                assertEquals(1024, decoded.width)
                assertEquals(576, decoded.height)
                val center = decoded.getPixel(decoded.width / 2, decoded.height / 2)
                assertTrue(Color.green(center) > 240 && Color.red(center) < 15)
            } finally { decoded.recycle() }
            val jpegIdentity = selectedSnapshot(context, document, "image/jpeg", listOf(3), listOf(third), listOf(1024 to 576))
            compose.onNodeWithTag("album-export-close").performClick()

            // A dirty draft cannot export; discard the unsaved rotation without touching the saved artifacts.
            batchHeader()
            batchControl("rotate").performClick()
            compose.onNodeWithTag("album-export-selected").assertIsNotEnabled()
            batchControl("cancel").performClick()
            compose.onNodeWithTag("atelier-batch-discard").assertIsDisplayed().performClick()
            compose.waitUntil(120_000) { compose.onAllNodesWithTag("atelier-batch-pages").fetchSemanticsNodes().isEmpty() }

            File(witness, "receipt.json").writeText(JSONObject().apply {
                put("title", title)
                put("selectedPositions", JSONArray(listOf(1, 3)))
                put("selectedPageIds", JSONArray(listOf(first.value, third.value)))
                put("batchSavedRevision", revision + 1)
                put("pdfSnapshotId", pdfIdentity.snapshotId)
                put("pdfIdentity", identityJson(pdfIdentity))
                put("pdfSha256", pdfSha)
                put("pdfBytes", pdf.length())
                put("pdfPages", 2)
                put("pdfPageSizes", JSONArray(listOf(JSONArray(listOf(320, 512)), JSONArray(listOf(512, 288)))))
                put("zipSnapshotId", zipIdentity.snapshotId)
                put("zipIdentity", identityJson(zipIdentity))
                put("zipSha256", sha256(zip))
                put("zipBytes", zip.length())
                put("zipEntries", JSONArray(entries.map { it.first }))
                put("jpegSnapshotId", jpegIdentity.snapshotId)
                put("jpegIdentity", identityJson(jpegIdentity))
                put("jpegSha256", sha256(jpeg))
                put("jpegBytes", jpeg.length())
                put("jpegName", "${title}_3.jpg")
                put("jpegSize", JSONArray(listOf(1024, 576)))
                put("selectedDestination", JSONObject().apply {
                    put("uri", destinationUri.toString())
                    put("sha256", pdfSha)
                    put("bytes", destinationBytes.size)
                })
                put("selectedSaveAsAction", saveAs.action)
                put("selectedSaveAsType", saveAs.type)
                put("selectedSaveAsTitle", saveAs.title)
                put("selectedSaveAsPicker", saveAs.pickerLine)
                put("selectedRecipient", recipient)
                put("sharedPdfSha256", sha256(sharedCopy))
                put("providerReadback", providerReadback)
                put("shareRevoked", shareRevoked)
                put("dirtyDraftExportDisabled", true)
            }.toString(2))
        } finally {
            files.forEach { it.delete() }
            createdShare?.let { directory ->
                directory.listFiles()?.forEach { it.delete() }
                directory.delete()
            }
        }
        Unit
    }

    private data class SelectedRecord(val ordinal: Int, val pageId: String, val recipeRevision: Long,
        val recipeSha256: String, val outputWidth: Int, val outputHeight: Int)

    private data class SelectedIdentity(val snapshotId: String, val positions: List<Int>, val records: List<SelectedRecord>)

    private fun selectedSnapshot(context: Context, document: DocumentId, mime: String, positions: List<Int>,
        pageIds: List<PageId>, outputs: List<Pair<Int, Int>>): SelectedIdentity {
        SQLiteDatabase.openDatabase(context.getDatabasePath("pristinepage.db").path, null,
            SQLiteDatabase.OPEN_READONLY).use { db ->
            val snapshotId = db.rawQuery(
                """SELECT s.snapshotId, s.settings, a.pageCount FROM ExportSnapshot s JOIN ExportArtifact a
                    ON a.snapshotId = s.snapshotId WHERE s.documentId = ? AND s.state = 'PRIVATE_READY'
                    AND a.state = 'READY' AND a.mime = ? LIMIT 2""",
                arrayOf(document.value, mime),
            ).use { rows ->
                assertTrue(rows.moveToFirst())
                val settings = ExportSettingsCodec.decode(rows.getBlob(1))
                assertEquals(positions, settings.albumScope?.positions)
                assertEquals(pageIds.size, rows.getInt(2))
                val id = rows.getString(0)
                assertFalse(rows.moveToNext())
                id
            }
            val records = db.rawQuery(
                "SELECT ordinal, originalPageId, recipeRevision, recipeSha256, outputWidth, outputHeight " +
                    "FROM ExportPage WHERE snapshotId = ? ORDER BY ordinal",
                arrayOf(snapshotId),
            ).use { rows ->
                val result = mutableListOf<SelectedRecord>()
                while (rows.moveToNext()) result += SelectedRecord(rows.getInt(0), rows.getString(1), rows.getLong(2),
                    rows.getString(3), rows.getInt(4), rows.getInt(5))
                result
            }
            assertEquals(pageIds.indices.toList(), records.map { it.ordinal })
            assertEquals(pageIds.map { it.value }, records.map { it.pageId })
            for (index in pageIds.indices) {
                val current = db.rawQuery(
                    """SELECT p.currentRecipeRevision, r.recipeSha256 FROM Page p JOIN RecipeRevision r
                        ON r.pageId = p.pageId AND r.recipeRevision = p.currentRecipeRevision WHERE p.pageId = ?""",
                    arrayOf(pageIds[index].value),
                ).use { rows ->
                    assertTrue(rows.moveToFirst())
                    rows.getLong(0) to rows.getString(1)
                }
                assertEquals(current.first, records[index].recipeRevision)
                assertEquals(current.second, records[index].recipeSha256)
                assertEquals(outputs[index].first, records[index].outputWidth)
                assertEquals(outputs[index].second, records[index].outputHeight)
            }
            return SelectedIdentity(snapshotId, positions, records)
        }
    }

    private fun identityJson(identity: SelectedIdentity) = JSONArray(identity.records.mapIndexed { index, record ->
        JSONObject().apply {
            put("position", identity.positions[index])
            put("pageId", record.pageId)
            put("recipeRevision", record.recipeRevision)
            put("recipeSha256", record.recipeSha256)
            put("outputWidth", record.outputWidth)
            put("outputHeight", record.outputHeight)
        }
    })

    private data class SaveAsLaunch(val publicationId: String, val action: String, val type: String,
        val title: String, val pickerLine: String)

    private fun controlCall(action: String, extras: Bundle = Bundle()): Bundle {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testPackage = InstrumentationRegistry.getInstrumentation().context.packageName
        val requestId = UUID.randomUUID().toString()
        val replies = LinkedBlockingQueue<Bundle>()
        val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
            message.data?.let { replies.put(it) }
            true
        })
        val connected = CountDownLatch(1)
        var remote: Messenger? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                remote = Messenger(binder)
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                connected.countDown()
            }
        }
        check(context.bindService(Intent().setClassName(testPackage, CONTROL_SERVICE), connection,
            Context.BIND_AUTO_CREATE)) { "The synthetic export control service is unavailable" }
        try {
            check(connected.await(20, TimeUnit.SECONDS)) { "The synthetic export control service did not connect" }
            val message = Message.obtain(null, CONTROL_MESSAGE).apply {
                data = Bundle().apply {
                    putString("action", action)
                    putString("requestId", requestId)
                    putString("appPackage", context.packageName)
                    putAll(extras)
                }
                replyTo = reply
            }
            checkNotNull(remote).send(message)
            return checkNotNull(replies.poll(20, TimeUnit.SECONDS)) {
                "The synthetic export control service did not respond"
            }
        } finally {
            context.unbindService(connection)
        }
    }

    private fun seedDestination(name: String, bytes: ByteArray?): Uri {
        val extras = Bundle().apply {
            putString("name", name)
            if (bytes != null) putString("text", String(bytes, Charsets.UTF_8)) else putBoolean("empty", true)
        }
        val result = controlCall("seed", extras)
        assertTrue(result.getString("error"), result.getBoolean("ok"))
        val uri = Uri.parse(checkNotNull(result.getString("uri")))
        assertTrue("Unexpected destination URI: $uri", uri.toString().startsWith("content://$DESTINATION_AUTHORITY/document/"))
        return uri
    }

    private fun failNextDestinationWrite() {
        val result = controlCall("failNextWrite")
        assertTrue(result.getString("error"), result.getBoolean("ok"))
    }

    private fun destinationNames(): List<String> =
        controlCall("list").getStringArrayList("names").orEmpty()

    private fun clearDestinations() {
        val result = controlCall("clear")
        assertTrue(result.getString("error"), result.getBoolean("ok"))
    }

    private fun readDestination(context: Context, uri: Uri): ByteArray =
        context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    private fun assertDocumentDestination(context: Context, uri: Uri) {
        assertTrue("The synthetic destination is not a document URI: $uri",
            DocumentsContract.isDocumentUri(context, uri))
        assertEquals("The synthetic destination lacks a write grant: $uri", PackageManager.PERMISSION_GRANTED,
            context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
    }

    private fun saveAsPicker(context: Context, export: AlbumExportViewModel, type: String): SaveAsLaunch {
        compose.onNodeWithTag("album-export-save-as").assertIsEnabled().performClick()
        val targetDeadline = SystemClock.uptimeMillis() + 120_000
        while (SystemClock.uptimeMillis() < targetDeadline && !export.state.value.waitingForTarget) {
            SystemClock.sleep(50)
        }
        assertTrue("Save-as did not wait for a target", export.state.value.waitingForTarget)
        val publicationId = checkNotNull(export.state.value.publicationId)
        val expectedTitle = checkNotNull(export.state.value.filename)
        awaitFocus(context, external = true)
        // The dialog consumes the in-memory launch in the same frame, so witness the actual
        // system CREATE_DOCUMENT activity and its visible filename instead.
        val pickerLine = awaitSystemCreateDocument(type)
        val visibleTitle = awaitPickerTitle(expectedTitle)
        checkNotNull(visibleTitle) { "The system picker did not show the expected filename $expectedTitle" }
        return SaveAsLaunch(publicationId, Intent.ACTION_CREATE_DOCUMENT, type, visibleTitle, pickerLine)
    }

    private fun awaitSystemCreateDocument(type: String): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < deadline) {
            val descriptor = automation.executeShellCommand("logcat -d -s ActivityManager")
            val dump = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
            val line = dump.lineSequence().lastOrNull {
                it.contains("START u0") && it.contains("act=android.intent.action.CREATE_DOCUMENT") &&
                    it.contains("typ=$type") && it.contains("cmp=com.android.documentsui/.picker.PickActivity")
            }
            if (line != null) return line
            Thread.sleep(1000)
        }
        error("The system CREATE_DOCUMENT picker was not observed for $type")
    }

    private fun awaitPickerTitle(filename: String): String? {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            val nodes = root?.findAccessibilityNodeInfosByText(filename)?.filter { it.isVisibleToUser }.orEmpty()
            for (node in nodes) {
                val text = node.text?.toString()
                if (text == filename || text?.contains(filename) == true) return text
            }
            Thread.sleep(500)
        }
        return null
    }

    private fun completeSaveAs(context: Context, export: AlbumExportViewModel, launch: SaveAsLaunch, uri: Uri?) {
        assertEquals(launch.publicationId, export.state.value.publicationId)
        assertTrue("The save-as picker is no longer waiting", export.state.value.waitingForTarget)
        assertNull("The launch intent is still unconsumed", export.state.value.launch)
        val data = uri?.let {
            Intent().setData(it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        compose.runOnUiThread {
            export.result(launch.publicationId, if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, data)
        }
        // The picker phase ends before the destination write and readback; wait for the whole publication.
        compose.waitUntil(180_000) { !export.state.value.waitingForTarget && !export.state.value.busy }
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input keyevent KEYCODE_BACK").close()
        awaitFocus(context, external = false)
    }

    private fun shareToRecipient(export: AlbumExportViewModel, expectedSha: String, destination: File,
        onShare: () -> Unit): JSONObject {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val received = AtomicReference<Intent?>()
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                received.set(intent)
                latch.countDown()
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(RECIPIENT_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        try {
            onShare()
            compose.waitUntil(120_000) { export.state.value.shared }
            awaitFocus(context, external = true)
            Thread.sleep(1_000)
            var acknowledged = false
            for (attempt in 0 until 4) {
                if (tapLabel(RECIPIENT_LABEL) && latch.await(5, TimeUnit.SECONDS)) {
                    acknowledged = true
                    break
                }
                // A direct-share placeholder may carry the label before its row is selectable.
                if (!awaitChooser(context, 1_500)) break
                Thread.sleep(500)
            }
            check(acknowledged) { "The synthetic share recipient did not acknowledge the share" }
            val intent = checkNotNull(received.get())
            assertNull(intent.getStringExtra("error"))
            val bytes = checkNotNull(intent.getByteArrayExtra("bytes")) { "The recipient did not return the shared bytes" }
            assertEquals(expectedSha, sha256(bytes))
            destination.writeBytes(bytes)
            awaitFocus(context, external = false)
            return JSONObject().apply {
                put("sha256", sha256(bytes))
                put("bytes", bytes.size)
                put("name", intent.getStringExtra("name"))
                put("uri", intent.getStringExtra("uri"))
            }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private fun tapLabel(label: String): Boolean {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            val nodes = root?.findAccessibilityNodeInfosByText(label)?.filter { it.isVisibleToUser }.orEmpty()
            for (node in nodes) {
                // A chooser row is handled by its ListView, not by a clickable text node. Tap the
                // nearest row-sized ancestor so the touch lands on the recipient, not the list.
                var target: AccessibilityNodeInfo? = node
                var row: AccessibilityNodeInfo? = null
                while (target != null) {
                    val bounds = Rect().also(target::getBoundsInScreen)
                    if (!bounds.isEmpty && bounds.height() in 1..320) {
                        row = target
                        break
                    }
                    target = target.parent
                }
                val bounds = Rect().also((row ?: node)::getBoundsInScreen)
                if (!bounds.isEmpty) {
                    tapBounds(automation, bounds)
                    return true
                }
            }
            Thread.sleep(100)
        }
        return false
    }

    private fun tapBounds(automation: android.app.UiAutomation, bounds: Rect) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun batchHeader() {
        compose.onNodeWithTag("atelier-batch-pages").performScrollToNode(hasTestTag("album-export-selected"))
    }

    private fun batchPage(pageId: PageId): SemanticsNodeInteraction {
        val tag = "atelier-batch-page-${pageId.value}"
        compose.onNodeWithTag("atelier-batch-pages").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun batchControl(name: String): SemanticsNodeInteraction {
        val tag = "atelier-batch-$name"
        if (name in setOf("all", "clear", "rotate", "correction", "check-album")) {
            compose.onNodeWithTag("atelier-batch-pages").performScrollToNode(hasTestTag(tag))
        }
        return compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun awaitFocus(context: Context, external: Boolean, timeoutMillis: Long = 60_000) {
        // The system picker owns the focused window. Pumping the paused
        // activity's Compose clock here can force a layout during the system
        // layout pass, so wait on the real uptime clock instead.
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            val focused = focusedPackage()
            if (focused != null && (focused != context.packageName) == external) return
            SystemClock.sleep(1000)
        }
        fail("Timed out waiting for ${if (external) "an external" else "the app"} window")
    }

    private fun focusedPackage(): String? {
        // The accessibility root is the active window's own package and avoids
        // the heavy `dumpsys window windows` shell round-trip that starves
        // systemui on an unaccelerated ARM guest.
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return null
        return try { root.packageName?.toString() } finally { root.recycle() }
    }

    private fun awaitChooser(context: Context, timeoutMillis: Long = 60_000): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            val focused = focusedPackage()
            if (focused == "android" || focused?.startsWith("com.android.internal.app") == true) return true
            if (focused == null || focused == context.packageName) {
                Thread.sleep(500)
                continue
            }
            return false
        }
        return false
    }

    private fun awaitEnabled(tag: String, timeoutMillis: Long = 120_000) {
        compose.waitUntil(timeoutMillis) {
            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().size == 1
        }
    }

    private fun awaitReady(context: Context) {
        awaitEnabled("album-export-save-as", 180_000)
        compose.onNodeWithTag("album-export-share").assertIsEnabled()
        compose.onNodeWithText(context.getString(R.string.album_export_verified)).assertExists()
    }

    /** Read only the one just-created private UI artifact of this synthetic album; no provider or share target is involved. */
    private fun uiAlbumArtifact(context: Context, document: DocumentId, mime: String, quality: Int?, positions: List<Int>,
        maxBytes: Long = 1_048_576): File {
        val (snapshotId, artifactId) = SQLiteDatabase.openDatabase(
            context.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READONLY,
        ).use { db ->
            db.rawQuery(
                """SELECT s.snapshotId, a.artifactId, s.settings FROM ExportSnapshot s JOIN ExportArtifact a ON a.snapshotId = s.snapshotId
                    WHERE s.documentId = ? AND s.state = 'PRIVATE_READY' AND a.state = 'READY' AND a.mime = ? LIMIT 2""",
                arrayOf(document.value, mime),
            ).use { rows ->
                assertTrue(rows.moveToFirst())
                val ids = rows.getString(0) to rows.getString(1)
                val frozen = ExportSettingsCodec.decode(rows.getBlob(2))
                assertEquals(quality, frozen.jpeg?.quality)
                assertEquals(positions, frozen.albumScope?.positions)
                assertFalse(rows.moveToNext())
                ids
            }
        }
        check(UUID.fromString(snapshotId).toString() == snapshotId && UUID.fromString(artifactId).toString() == artifactId)
        val file = File(context.filesDir, "store/exports/$snapshotId/$artifactId.bin")
        check(file.length() in 1..maxBytes)
        return file
    }

    /**
     * Select the exact PNG artifact among the same-document rows. A JPEG image
     * ZIP and a PNG image ZIP legitimately share application/zip, so the MIME
     * alone cannot identify the container; the frozen settings must match.
     */
    private fun uiAlbumPngArtifact(context: Context, document: DocumentId, mime: String, positions: List<Int>): File {
        val ids = SQLiteDatabase.openDatabase(
            context.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READONLY,
        ).use { db ->
            db.rawQuery(
                """SELECT s.snapshotId, a.artifactId, s.settings FROM ExportSnapshot s JOIN ExportArtifact a ON a.snapshotId = s.snapshotId
                    WHERE s.documentId = ? AND s.state = 'PRIVATE_READY' AND a.state = 'READY' AND a.mime = ? LIMIT 8""",
                arrayOf(document.value, mime),
            ).use { rows ->
                var found: Pair<String, String>? = null
                while (rows.moveToNext()) {
                    val frozen = ExportSettingsCodec.decode(rows.getBlob(2))
                    if (frozen.format == ExportFormat.PNG && frozen.albumScope?.positions == positions) {
                        assertNull("More than one matching PNG artifact", found)
                        found = rows.getString(0) to rows.getString(1)
                    }
                }
                checkNotNull(found) { "No PNG artifact for $positions with $mime" }
            }
        }
        val (snapshotId, artifactId) = ids
        check(UUID.fromString(snapshotId).toString() == snapshotId && UUID.fromString(artifactId).toString() == artifactId)
        val file = File(context.filesDir, "store/exports/$snapshotId/$artifactId.bin")
        check(file.length() in 1..1_048_576)
        return file
    }

    private fun uiAlbumZipQuantizers(context: Context, document: DocumentId, title: String): List<Int> {
        val file = uiAlbumArtifact(context, document, "application/zip", 80, listOf(1, 2, 3))
        return ZipInputStream(file.inputStream().buffered()).use { zip ->
            (1..3).map { position ->
                assertEquals("${title}_$position.jpg", zip.nextEntry.name)
                jpegQuantizerSum(zip.readBytes()).also { zip.closeEntry() }
            }.also { assertNull(zip.nextEntry) }
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").run {
        file.inputStream().use { input ->
            val buffer = ByteArray(65_536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                update(buffer, 0, count)
            }
        }
        digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Inspect actual 8-bit baseline DQT payload bytes independently of the production decoder and settings model. */
    private fun jpegQuantizerSum(bytes: ByteArray): Int = DataInputStream(ByteArrayInputStream(bytes)).use { jpeg ->
        assertEquals(0xffd8, jpeg.readUnsignedShort())
        var total = 0
        var tables = 0
        while (true) {
            assertEquals(0xff, jpeg.readUnsignedByte())
            var marker = jpeg.readUnsignedByte()
            while (marker == 0xff) marker = jpeg.readUnsignedByte()
            if (marker == 0xda) break
            val count = jpeg.readUnsignedShort() - 2
            check(count >= 0)
            val payload = ByteArray(count).also(jpeg::readFully)
            if (marker != 0xdb) continue
            check(count > 0 && count % 65 == 0)
            for (offset in payload.indices step 65) {
                check(payload[offset].toInt() in 0..3)
                for (i in offset + 1..offset + 64) total += payload[i].toInt() and 255
                tables++
            }
        }
        assertEquals(2, tables)
        total
    }

    private companion object {
        const val DESTINATION_AUTHORITY = "com.pristinepage.export.fixture.documents"
        const val CONTROL_MESSAGE = 1
        const val CONTROL_SERVICE = "app.pristinepage.testing.ExportDestinationControlService"
        const val RECIPIENT_ACTION = "app.pristinepage.debug.SHARE_RECEIVED"
        const val RECIPIENT_LABEL = "PristinePage QA receiver"
    }
}
