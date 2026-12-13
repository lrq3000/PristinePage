package app.pristinepage

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.capture.AtelierCaptureState
import app.pristinepage.capture.AtelierCaptureViewModel
import app.pristinepage.capture.PhotoImportController
import app.pristinepage.capture.PhotoImportKind
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrLanguagePack
import app.pristinepage.core.ocr.OcrLanguagePacks
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.ocr.OcrText
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.*
import app.pristinepage.editor.BatchEditViewModel
import app.pristinepage.editor.BatchReadback
import app.pristinepage.editor.BatchSaveBlock
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.image.decode.AndroidSourceInspector
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.decode.SourceDecoder
import app.pristinepage.library.ApplicationLibraryActions
import app.pristinepage.library.LibraryPhotoResult
import app.pristinepage.ocr.SavedOcrAppSignals
import app.pristinepage.ocr.SavedOcrScheduling
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.security.MessageDigest
import java.util.UUID
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real production composition, Room/private files/owners/codec/controller. Only external provider delivery and an explicit storage-failure boundary are injected. Unique private roots and all originals/journals are retained; no grants, picker UI, OS death or physical-memory claim. */
@RunWith(AndroidJUnit4::class)
class ApplicationCompositionTest {
    private val output = OutputSpec(PixelSize(2, 2), RenderPurpose.PREVIEW)

    @Test fun anObsoleteAlbumReviewCannotLoadSameIdsFromTheDefaultStore() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            services.imports().useStore { graph ->
                val album = graph.store.documents.createDocument("Synthetic album export")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val scan = graph.photoImports.importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
                val review = checkNotNull(app.pristinepage.library.AlbumExportReview.prepare(graph.store.catalog.load(album), null))
                val exact = services.loadDefaultAlbumExport(graph.activation, review).single()
                assertEquals(scan.pageId, exact.page.pageId)
                assertEquals(scan.sourceId, exact.page.sourceId)
                assertEquals(1, exact.position)

                val obsolete = graph.activation.copy(number = graph.activation.number + 1)
                val failure = runCatching { services.loadDefaultAlbumExport(obsolete, review) }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_activation_changed", failure.error.safeMessageKey)
                withContext(Dispatchers.IO) {
                    services.requireDefaultAlbumWriteOnIo(graph.activation)
                    val refusal = runCatching { services.requireDefaultAlbumWriteOnIo(obsolete) }.exceptionOrNull() as RepositoryFailure
                    assertEquals("library_activation_changed", refusal.error.safeMessageKey)
                }
                assertEquals(listOf(f.good), f.opened)
            }
        }
    }

    @Test fun aTextSaveResultFromAnObsoleteActivationNeverReachesItsTransfer() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            services.imports().useStore { graph ->
                val album = graph.store.documents.createDocument("Synthetic text save")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val scan = graph.photoImports.importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
                val work = graph.store.savedOcr
                val config = OcrConfiguration("tesseract", 1, OcrLayout.AUTOMATIC,
                    OcrLanguagePacks(listOf(OcrLanguagePack("eng", "1".repeat(64)))))
                val target = checkNotNull(work.reconcilePage(album, scan.pageId, config))
                val text = "  Receipt\r\nÉcole "
                assertEquals(SavedOcrWork.Outcome.PUBLISHED, work.execute(target) { _, _, handoff ->
                    handoff.retain(object : SavedOcrWork.Prepared {
                        override suspend fun recognize() = OcrText(text)
                        override fun close() = Unit
                    })
                })
                val observed = checkNotNull(work.readText(album, scan.pageId)).exportObservation
                val prepared = checkNotNull(services.prepareDefaultTextExport(graph.activation, observed))
                val marker = File(f.context.filesDir, "library-settings/active-library")
                val before = marker.readBytes()
                val body = "pristinepage-active-library-v1\n${graph.activation.libraryId}\n${graph.activation.number + 1}\n-\n-\n"
                val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.US_ASCII))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                try {
                    val refused = runCatching { services.publishDefaultTextExport(graph.activation, prepared, choose = {
                        marker.writeText("$body$digest\n", Charsets.US_ASCII)
                        "content://synthetic.example/document/old-consent"
                    }) { _, _, _ -> throw AssertionError("The obsolete chooser wrote through its activation fence") } }
                    assertEquals("library_activation_changed", (refused.exceptionOrNull() as RepositoryFailure).error.safeMessageKey)
                } finally {
                    marker.writeBytes(before)
                }
                assertFalse(services.recoverDefaultTextPublications(graph.activation).needsVerification)
                val next = "content://synthetic.example/document/refused-before-open"
                try {
                    val refused = runCatching { services.publishDefaultTextExport(graph.activation, prepared, choose = { next }) { _, bytes, admit ->
                        assertArrayEquals(text.encodeToByteArray(), bytes)
                        marker.writeText("$body$digest\n", Charsets.US_ASCII)
                        app.pristinepage.ocr.writeOcrTextDocument(bytes, prepared.byteSha256,
                            open = { throw AssertionError("A known-obsolete descriptor was opened") }, reopen = null, admit = admit)
                    } }
                    assertEquals("library_activation_changed", (refused.exceptionOrNull() as RepositoryFailure).error.safeMessageKey)
                } finally {
                    marker.writeBytes(before)
                }
                assertFalse(services.recoverDefaultTextPublications(graph.activation).needsVerification)
                val unconfirmed = "content://synthetic.example/document/closed-before-delivery"
                try {
                    val refused = runCatching {
                        services.publishDefaultTextExport(graph.activation, prepared, choose = { unconfirmed }) { exact, bytes, admit ->
                            assertEquals(unconfirmed, exact)
                            assertTrue(admit())
                            assertArrayEquals(text.encodeToByteArray(), bytes)
                            marker.writeText("$body$digest\n", Charsets.US_ASCII)
                            SavedOcrWork.TextSaveOutcome.READBACK_VERIFIED
                        }
                    }
                    assertEquals("library_text_output_delivery_unconfirmed",
                        (refused.exceptionOrNull() as RepositoryFailure).error.safeMessageKey)
                } finally { marker.writeBytes(before) }
                assertTrue(runCatching { services.publishDefaultTextExport(graph.activation, prepared, choose = {
                    throw AssertionError("An already verified result allowed another chooser")
                }) { _, _, _ -> throw AssertionError("An already verified result allowed a replay") } }.exceptionOrNull() is RepositoryFailure)
                SQLiteDatabase.openDatabase(f.context.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READONLY).use { sql ->
                    sql.rawQuery("SELECT state, targetUri FROM OcrTextPublication ORDER BY state", null).use { rows ->
                        val outcomes = buildList {
                            while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1))
                        }
                        assertEquals(listOf("CANCELED" to null, "DESTINATION_REFUSED" to next, "READBACK_VERIFIED" to unconfirmed), outcomes)
                    }
                }

                val another = checkNotNull(services.prepareDefaultTextExport(graph.activation, observed))
                val interrupted = "content://synthetic.example/document/interrupted"
                assertEquals(SavedOcrWork.TextSaveOutcome.NEEDS_VERIFICATION,
                    services.publishDefaultTextExport(graph.activation, another, choose = { interrupted }) { _, _, _ ->
                        SavedOcrWork.TextSaveOutcome.NEEDS_VERIFICATION
                    })
                val reopenedFacade = ApplicationServices(f.context, f.budget, f.provider)
                reopenedFacade.imports().useStore {
                    assertEquals(interrupted, reopenedFacade.recoverDefaultTextPublications(graph.activation).priorDestination)
                }
                try {
                    marker.writeText("$body$digest\n", Charsets.US_ASCII)
                    val freshFacade = ApplicationServices(f.context, f.budget, f.provider)
                    val recovery = runCatching { freshFacade.recoverDefaultTextPublications(graph.activation.copy(number = graph.activation.number + 1)) }
                    assertEquals("library_text_recovery_activation_unqualified",
                        (recovery.exceptionOrNull() as RepositoryFailure).error.safeMessageKey)
                } finally { marker.writeBytes(before) }
                assertEquals(listOf(f.good), f.opened)
            }
        }
    }

    @Test fun aColdBackupReceiptLookupNeverOpensRoomOrTheProvider() = runBlocking {
        Fixture().use { f ->
            val activation = ApplicationServices(f.context, f.budget, f.provider).imports().useStore { it.activation }
            val ticket = app.pristinepage.library.LibraryBackupConfirmation.Ticket("aaaaaaaa-aaaa-4aaa-8aaa-000000000031", activation)
            f.beforeDatabasePath = { error("A receipt read opened writable Room") }
            f.beforeResolver = { error("A receipt read opened the provider resolver") }
            f.forbid = true
            val cold = ApplicationServices(f.context, f.budget, f.provider)
            assertEquals(app.pristinepage.data.library.LibraryFolderExportState.NotStarted, cold.inspectConfirmedDefaultBackup(ticket))
            assertTrue(f.opened.isEmpty())
        }
    }

    @Test fun aThumbnailCannotDeliverPixelsAfterItsLibraryActivationChanges() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            val cold = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000041", 1)
            val summary = DocumentSummary(DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000042"), "Thumbnail", 1, 1, false)
            val page = DocumentPage(PageId("aaaaaaaa-aaaa-4aaa-8aaa-000000000043"),
                SourceId("aaaaaaaa-aaaa-4aaa-8aaa-000000000044"), 1, 0)
            val absent = runCatching { services.renderDefaultLibraryThumbnail(cold, summary, page).close() }.exceptionOrNull() as RepositoryFailure
            assertEquals("library_activation_changed", absent.error.safeMessageKey)
            assertFalse(File(f.context.filesDir, "library-settings").exists())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())

            services.imports().useStore { graph ->
                val album = graph.store.documents.createDocument("Synthetic thumbnail")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val scan = graph.photoImports.importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
                val saved = graph.store.catalog.load(album)
                val tile = saved.pages.single()
                services.renderDefaultLibraryThumbnail(graph.activation, saved.document, tile).use {
                    assertEquals(scan.pageId.value, it.request.pageId)
                    assertEquals(scan.sourceId.value, it.request.sourceId)
                    assertEquals(tile.recipeRevision, it.request.recipeRevision)
                    assertTrue(f.budget.usedBytes > 0)
                }
                assertEquals(0L, f.budget.usedBytes)
                val marker = File(f.context.filesDir, "library-settings/active-library")
                val before = marker.readBytes()
                val body = "pristinepage-active-library-v1\n${graph.activation.libraryId}\n${graph.activation.number + 1}\n-\n-\n"
                val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.US_ASCII))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                var checks = 0
                f.afterRoomOpen = {
                    if (++checks == 2) {
                        assertTrue("The provisional display must still own its image permit", f.budget.usedBytes > 0)
                        marker.writeText("$body$digest\n", Charsets.US_ASCII)
                    }
                }
                try {
                    val refused = runCatching {
                        services.renderDefaultLibraryThumbnail(graph.activation, saved.document, tile).close()
                    }.exceptionOrNull() as RepositoryFailure
                    assertEquals("library_activation_changed", refused.error.safeMessageKey)
                    assertEquals(2, checks)
                    assertEquals(0L, f.budget.usedBytes)
                } finally {
                    f.afterRoomOpen = {}
                    marker.writeBytes(before)
                }
                assertEquals(saved, graph.store.catalog.load(album))
                assertEquals(listOf(f.good), f.opened)
            }
        }
    }

    @Test fun batchDonePreviewAndUndoCannotDeliverAfterTheirIssuingActivationChanges() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            val cold = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000021", 1)
            val coldAlbum = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000022")
            val coldFailure = runCatching { services.loadDefaultAlbum(cold, coldAlbum) }.exceptionOrNull() as RepositoryFailure
            assertEquals("library_activation_changed", coldFailure.error.safeMessageKey)
            assertFalse(File(f.context.filesDir, "library-settings").exists())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())
            services.imports().useStore { graph ->
                val document = graph.store.documents.createDocument("Scoped batch")
                val batch = graph.store.imports.beginImport(document, 1, null)
                val scan = graph.photoImports.importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
                val activation = graph.activation
                val obsolete = activation.copy(number = activation.number + 1)
                val album = graph.store.catalog.load(document)
                val original = graph.store.editablePages.load(document, scan.pageId)
                val rotated = original.recipe.copy(geometry = original.recipe.geometry.withOutputQuarterTurns(1))
                val change = BatchRecipeChange(scan.pageId, original.recipeRevision, rotated)
                val originalRequest = RenderRequest(scan.sourceId.value, scan.sourcePixelHash, scan.pageId.value, original.recipeRevision,
                    rotated, output, 1, null, FallbackPolicy.FAIL)
                val loadError = runCatching { services.loadDefaultBatchPages(obsolete, album) }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_activation_changed", loadError.error.safeMessageKey)
                val staleDone = services.applyDefaultBatch(obsolete, document, original.documentRevision, listOf(change)) as DocumentMutationResult.Rejected
                assertEquals("library_activation_changed", staleDone.error.safeMessageKey)
                assertEquals(listOf(original), services.loadDefaultBatchPages(activation, album))
                services.renderDefaultBatchPreview(activation, original, originalRequest).use {
                    assertEquals(originalRequest, it.request)
                    assertEquals(2, it.bitmap.height)
                }
                val marker = File(f.context.filesDir, "library-settings/active-library")
                val baseline = marker.readBytes()
                val body = "pristinepage-active-library-v1\n${activation.libraryId}\n${obsolete.number}\n-\n-\n"
                val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.US_ASCII))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                suspend fun duringDelivery(perturb: () -> Unit, action: suspend () -> Unit) {
                    var checks = 0
                    f.afterRoomOpen = {
                        if (++checks == 2) perturb()
                    }
                    try { action(); assertTrue(checks >= 2) }
                    finally {
                        f.afterRoomOpen = {}
                        marker.writeBytes(baseline)
                    }
                    assertEquals(0L, f.budget.usedBytes)
                }
                suspend fun drift(key: String, checkPixels: Boolean = false, action: suspend () -> Any) {
                    duringDelivery({
                        if (checkPixels) assertTrue(f.budget.usedBytes > 0)
                        marker.writeText("$body$digest\n", Charsets.US_ASCII)
                    }) {
                        val error = runCatching { action() }.exceptionOrNull() as RepositoryFailure
                        assertEquals(key, error.error.safeMessageKey)
                    }
                }
                drift("library_activation_changed", checkPixels = true) { services.renderDefaultBatchPreview(activation, original, originalRequest).also { it.close() } }
                duringDelivery({ marker.writeText("$body$digest\n", Charsets.US_ASCII) }) {
                    val noWrite = services.applyDefaultBatch(activation, document, original.documentRevision + 1, listOf(change)) as DocumentMutationResult.Rejected
                    assertEquals("library_activation_changed", noWrite.error.safeMessageKey)
                }
                assertEquals(original, graph.store.editablePages.load(document, scan.pageId))
                drift("batch_mutation_delivery_unconfirmed") {
                    services.applyDefaultBatch(activation, document, original.documentRevision, listOf(change))
                }
                val oldStore = graph.store.editablePages.load(document, scan.pageId)
                assertEquals(original.recipeRevision + 1, oldStore.recipeRevision)
                assertEquals(rotated, oldStore.recipe)
                val restored = oldStore.recipe.copy(geometry = oldStore.recipe.geometry.withOutputQuarterTurns(0))
                val exact = services.applyDefaultBatch(activation, document, oldStore.documentRevision,
                    listOf(BatchRecipeChange(scan.pageId, oldStore.recipeRevision, restored))) as DocumentMutationResult.Applied
                val token = checkNotNull(exact.undoId)
                assertTrue(services.undoDefaultBatch(obsolete, token, exact.documentRevision) is DocumentMutationResult.Rejected)
                drift("batch_mutation_delivery_unconfirmed") { services.undoDefaultBatch(activation, token, exact.documentRevision) }
                val undone = graph.store.editablePages.load(document, scan.pageId)
                assertEquals(exact.documentRevision + 1, undone.documentRevision)
                assertEquals(rotated, undone.recipe)
                val removedPreview = originalRequest.copy(recipeRevision = undone.recipeRevision)
                duringDelivery({
                    assertTrue(f.budget.usedBytes > 0)
                    assertTrue(runBlocking { graph.store.documents.removePage(undone.pageId, undone.documentRevision) } is DocumentMutationResult.Applied)
                }) {
                    val refused = runCatching { services.renderDefaultBatchPreview(activation, undone, removedPreview).close() }.exceptionOrNull() as RepositoryFailure
                    assertEquals(OperationErrorCode.REVISION_CONFLICT, refused.error.code)
                }
                assertEquals(emptyList<DocumentPage>(), services.loadDefaultAlbum(activation, document).pages)
                assertEquals(listOf(f.good), f.opened)
            }
        }
    }

    @Test fun canceledBatchDeliveryReconcilesCommittedDoneAndUndoInTheSameProcess() = runBlocking {
        Fixture(disposable = true).use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            services.imports().useStore { graph ->
                val document = graph.store.documents.createDocument("Synthetic canceled batch delivery")
                val batch = graph.store.imports.beginImport(document, 1, null)
                val scans = graph.photoImports.importProviderReferences(listOf(f.good, f.good), batch.parentId)
                    .map { it as IngestResult.Committed }
                assertEquals(2, scans.size)
                val activation = graph.activation
                val album = graph.store.catalog.load(document)
                val original = album.document.documentRevision
                val commands = SupervisorJob()
                val scope = CoroutineScope(commands + Dispatchers.Main.immediate)
                try {
                    withContext(Dispatchers.Main) {
                        var cancelDone = true
                        var doneCalls = 0
                        var undoCalls = 0
                        val hints = mutableListOf<List<PageId>>()
                        val scanned = mutableListOf<Long>()
                        val signals = SavedOcrAppSignals(scope, SavedOcrScheduling({
                            object : SavedOcrScheduling.QualifiedSession {
                                override val activation = graph.activation
                                override val canCreateJobs = true
                                override fun pendingPages() = flow<SavedOcrWork.Target> {
                                    scanned.add(graph.store.catalog.load(document).document.documentRevision)
                                }
                                override suspend fun reconcilePage(document: DocumentId, page: PageId): SavedOcrWork.Target? =
                                    error("Expected only startup discovery")
                            }
                        }) { error("Expected no OCR wake") })
                        val owner = BatchEditViewModel(services::loadDefaultAlbum, services::loadDefaultBatchPages,
                            { issued, id, revision, changes ->
                                doneCalls++
                                val result = services.applyDefaultBatch(issued, id, revision, changes)
                                assertTrue(result is DocumentMutationResult.Applied)
                                if (cancelDone) throw CancellationException("Synthetic interruption after Done commit")
                                result
                            },
                            { issued, token, revision ->
                                undoCalls++
                                assertTrue(services.undoDefaultBatch(issued, token, revision) is DocumentMutationResult.Applied)
                                throw CancellationException("Synthetic interruption after Undo commit")
                            },
                            { _, _, pages -> hints += pages }, signals::requireStartupReconciliation, scope)

                        suspend fun assertStartupRead(revision: Long) {
                            assertFalse(signals.isStartupComplete(activation))
                            signals.onStartup(activation)
                            withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() }
                            assertTrue(signals.isStartupComplete(activation))
                            assertEquals(revision, scanned.last())
                        }

                        suspend fun openAndRotate() {
                            owner.open(activation, graph.store.catalog.load(document))
                            withTimeout(5_000) { owner.state.first { it.draft != null } }
                            owner.edit { selectAll(); rotateClockwise() }
                        }

                        suspend fun assertAccepted(revision: Long, recipeRevision: Long, turns: Int) {
                            val live = graph.store.catalog.load(document)
                            assertEquals(revision, live.document.documentRevision)
                            val pages = services.loadDefaultBatchPages(activation, live)
                            assertEquals(listOf(recipeRevision, recipeRevision), pages.map { it.recipeRevision })
                            assertEquals(listOf(turns, turns), pages.map { it.recipe.geometry.outputQuarterTurns })
                        }

                        assertStartupRead(original)
                        openAndRotate()
                        owner.done()
                        withTimeout(5_000) { owner.state.first { !it.saving } }
                        assertAccepted(original + 1, 2, 1)
                        assertEquals(BatchSaveBlock.UNCONFIRMED, owner.state.value.saveBlock)
                        assertNull(owner.state.value.undo)
                        owner.done()
                        owner.checkAlbum()
                        assertEquals(BatchReadback.MATCHES_DRAFT, withTimeout(5_000) { owner.state.first { !it.saving } }.readback)
                        assertEquals(1, doneCalls)
                        assertTrue(hints.isEmpty())
                        assertStartupRead(original + 1)
                        owner.closeUnconfirmed()

                        cancelDone = false
                        openAndRotate()
                        owner.done()
                        withTimeout(5_000) { owner.state.first { !it.saving } }
                        val undo = checkNotNull(owner.state.value.undo)
                        assertAccepted(original + 2, 3, 2)
                        owner.undoSaved(undo)
                        withTimeout(5_000) { owner.state.first { !it.saving } }
                        assertAccepted(original + 3, 4, 1)
                        assertTrue(owner.state.value.undoUnconfirmed)
                        assertNull(owner.state.value.undo)
                        owner.undoSaved(undo)
                        assertEquals(1, undoCalls)
                        assertEquals(listOf(scans.map { it.pageId }), hints)
                        assertStartupRead(original + 3)
                        assertEquals(listOf(original, original + 1, original + 3), scanned)
                    }
                } finally {
                    commands.cancelAndJoin()
                }
            }
        }
    }

    @Test fun anAtelierChooserBelongsToTheDraftAndItsIssuingActivation() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            val stale = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000011", 1)
            val refused = runCatching { services.openDefaultAtelier(stale, "Cold draft", null) }.exceptionOrNull() as RepositoryFailure
            assertEquals("library_activation_changed", refused.error.safeMessageKey)
            assertFalse(File(f.context.filesDir, "library-settings").exists())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())
            services.imports().useStore { graph ->
                val draft = services.openDefaultAtelier(graph.activation, "Exact draft", null).draft
                val request = services.reserveDefaultAtelier(graph.activation, draft, app.pristinepage.capture.PhotoImportKind.FILES)
                assertEquals(graph.activation, request.issuedAt)
                assertEquals(app.pristinepage.capture.PhotoImportKind.FILES, request.kind)
                assertEquals(request.batchId, graph.store.atelier.refresh(draft).pending?.value)
                val route = app.pristinepage.library.ApplicationLibraryActions(f.context, null, services)
                val selection = app.pristinepage.library.LibraryPhotoResult.Selected(listOf(f.good), 0)
                val staleCancel = runCatching { route.cancelAtelier(graph.activation.copy(number = 2), draft, request) }
                    .exceptionOrNull() as RepositoryFailure
                assertEquals("library_activation_changed", staleCancel.error.safeMessageKey)
                val wrongDraft = draft.copy(id = "aaaaaaaa-aaaa-4aaa-8aaa-000000000013")
                assertTrue(runCatching { route.deliverAtelier(graph.activation, wrongDraft, request, selection) }.isFailure)
                assertTrue(f.opened.isEmpty())
                assertEquals(request.batchId, graph.store.atelier.refresh(draft).pending?.value)
                val marker = File(f.context.filesDir, "library-settings/active-library")
                val baseline = marker.readBytes()
                val body = "pristinepage-active-library-v1\n${graph.activation.libraryId}\n${graph.activation.number + 1}\n-\n-\n"
                val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.US_ASCII))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                var checks = 0
                f.afterRoomOpen = { if (++checks == 2) marker.writeText("$body$digest\n", Charsets.US_ASCII) }
                try {
                    val late = runCatching { route.deliverAtelier(graph.activation, draft, request, selection) }.exceptionOrNull() as RepositoryFailure
                    assertEquals("library_activation_changed", late.error.safeMessageKey)
                } finally {
                    f.afterRoomOpen = {}
                    marker.writeBytes(baseline)
                }
                assertEquals(listOf(f.good), f.opened)
                val settled = route.cancelAtelier(graph.activation, draft, request)
                assertNull(settled.pending)
                assertEquals(1, settled.pages.size)
                assertEquals(listOf(f.good), f.opened)
            }
        }
    }

    @Test fun onlyTheIssuedCameraRequestCanDiscardItsHandoff() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            val route = app.pristinepage.library.ApplicationLibraryActions(f.context, null, services)
            services.imports().useStore { graph ->
                val activation = graph.activation
                val draft = services.openDefaultAtelier(activation, "Capture ownership", null).draft
                val files = services.reserveDefaultAtelier(activation, draft, app.pristinepage.capture.PhotoImportKind.FILES)
                val handoff = app.pristinepage.capture.CaptureStage(f.context, files.batchId).create()
                handoff.writeText("Independent bytes")
                val forged = files.routedAs(app.pristinepage.capture.PhotoImportKind.CAMERA)
                assertTrue(runCatching { route.cancelAtelier(activation, draft, forged) }.exceptionOrNull() is RepositoryFailure)
                assertEquals(files.session, graph.store.atelier.refresh(draft).pending)
                route.cancelAtelier(activation, draft, files)
                assertEquals("Independent bytes", handoff.readText())
                val camera = services.reserveDefaultAtelier(activation, draft, app.pristinepage.capture.PhotoImportKind.CAMERA)
                val owned = app.pristinepage.capture.CaptureStage(f.context, camera.batchId).create()
                route.cancelAtelier(activation, draft, camera)
                assertFalse(owned.exists())
                val rediscovered = services.reserveDefaultAtelier(activation, draft, app.pristinepage.capture.PhotoImportKind.CAMERA)
                val unknown = app.pristinepage.capture.CaptureStage(f.context, rediscovered.batchId).create()
                route.cancelAtelier(activation, draft, app.pristinepage.capture.PhotoImportRequest.abandonmentOnly(rediscovered.session, activation))
                assertTrue(unknown.isFile)
                assertNull(graph.store.atelier.refresh(draft).pending)
                assertTrue(f.opened.isEmpty())
            }
        }
    }

    @Test fun resumedAtelierSeedsOnlyTheNewlyDeliveredPageWhenFinishingAgain() = runBlocking {
        Fixture(disposable = true).use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            services.imports().useStore { graph ->
                val activation = graph.activation
                val route = ApplicationLibraryActions(f.context, null, services)
                val selection = LibraryPhotoResult.Selected(listOf(f.good), 0)
                val initial = services.openDefaultAtelier(activation, "Synthetic resumed scan", null).draft
                val first = services.reserveDefaultAtelier(activation, initial, PhotoImportKind.FILES)
                val acquired = route.deliverAtelier(activation, initial, first, selection).draft
                val oldRequest = services.reserveDefaultAtelier(activation, acquired, PhotoImportKind.FILES)
                val recovered = route.deliverAtelier(activation, acquired, oldRequest, selection).draft
                val editing = services.finishDefaultAtelier(activation, recovered)
                assertEquals(2, editing.pages.size)
                val (untouchedId, editedId) = editing.pages.map(DocumentPage::pageId)
                val untouched = services.loadDefaultAtelierPage(activation, editing, untouchedId)
                assertEquals(1L, untouched.recipeRevision)
                val beforeEdit = services.loadDefaultAtelierPage(activation, editing, editedId)
                val editedRecipe = beforeEdit.recipe.copy(
                    geometry = beforeEdit.recipe.geometry.withOutputQuarterTurns(1),
                    appearance = AppearanceRecipe.NaturalLV1(strength = .37),
                )
                assertTrue(services.checkpointDefaultAtelier(activation, editing, editedId, beforeEdit.recipeRevision, editedRecipe) is SaveRecipeResult.Saved)
                val edited = services.loadDefaultAtelierPage(activation, editing, editedId)
                assertEquals(editedRecipe, edited.recipe)

                val preferenceName = "t09-resume-${UUID.randomUUID()}"
                val models = ViewModelStore()
                try {
                    val storage = f.context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
                    assertTrue(storage.edit().putString("confirmed-correction-v1", "gray").commit())
                    val preferences = AutomaticRecipePreferences(storage)
                    assertEquals(EditorLookCard.GRAY, preferences.correction())
                    val owner = withContext(Dispatchers.Main) {
                        val factory = object : ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                                AtelierCaptureViewModel(f.context, services, onPagesSaved = { _, _, _ ->
                                    error("This test never publishes the private draft")
                                }, automaticRecipes = preferences) as T
                        }
                        ViewModelProvider(models, factory)[AtelierCaptureViewModel::class.java]
                    }
                    suspend fun drive(action: () -> Unit): AtelierCaptureState {
                        withContext(Dispatchers.Main) { action() }
                        return withTimeout(15_000) { owner.state.first { !it.busy } }.also {
                            assertNull(it.error?.safeMessageKey, it.error)
                        }
                    }
                    suspend fun waitForEditor() {
                        val editor = checkNotNull(owner.state.value.editor)
                        val state = withTimeout(15_000) { editor.state.first { !it.loading } }
                        assertNotNull(state.page)
                    }

                    val opened = drive { owner.open(activation, "Resume this exact draft", null) }
                    assertTrue(opened.resumeChoice)
                    assertEquals(editing.id, opened.draft?.id)
                    assertFalse(drive(owner::resumeChoice).resumeChoice)
                    waitForEditor()
                    assertFalse(checkNotNull(drive(owner::addMore).draft).editing)
                    val request = checkNotNull(drive { owner.reserve(PhotoImportKind.FILES) }.request)
                    val appended = checkNotNull(drive {
                        assertTrue(owner.claim(request))
                        assertFalse(owner.delivered(oldRequest, selection))
                        assertTrue(owner.delivered(request, selection))
                        assertFalse(owner.delivered(request, selection))
                    }.draft)
                    val newPage = appended.pages.last()
                    assertEquals(listOf(untouchedId, editedId, newPage.pageId), appended.pages.map(DocumentPage::pageId))
                    assertEquals(3, appended.pages.map(DocumentPage::pageId).distinct().size)
                    assertEquals(1L, newPage.recipeRevision)

                    val finished = checkNotNull(drive(owner::finish).draft)
                    waitForEditor()
                    assertFalse(checkNotNull(drive(owner::addMore).draft).editing)
                    val repeated = checkNotNull(drive(owner::finish).draft)
                    assertEquals(finished.pages, repeated.pages)
                    for (older in listOf(untouched, edited)) {
                        val page = services.loadDefaultAtelierPage(activation, repeated, older.pageId)
                        assertEquals(older.sourceId, page.sourceId)
                        assertEquals(older.recipeRevision, page.recipeRevision)
                        assertEquals(older.recipeHash, page.recipeHash)
                        assertEquals(older.recipe, page.recipe)
                    }
                    val seeded = services.loadDefaultAtelierPage(activation, repeated, newPage.pageId)
                    assertEquals(newPage.sourceId, seeded.sourceId)
                    assertEquals(BinaryRecipe.GrayscaleV1, seeded.recipe.binary)
                    assertEquals(newPage.recipeRevision + 1, seeded.recipeRevision)
                } finally {
                    try { withContext(Dispatchers.Main) { models.clear() } }
                    finally { check(f.context.deleteSharedPreferences(preferenceName)) }
                }
            }
        }
    }

    @Test fun atelierSaveRefusesAReplacementRevisionAndCanReadBackOnlyTheExactReceipt() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            val route = app.pristinepage.library.ApplicationLibraryActions(f.context, null, services)
            services.imports().useStore { graph ->
                val activation = graph.activation
                val draft = services.openDefaultAtelier(activation, "Reviewed revision", null).draft
                val files = services.reserveDefaultAtelier(activation, draft, app.pristinepage.capture.PhotoImportKind.FILES)
                route.deliverAtelier(activation, draft, files, app.pristinepage.library.LibraryPhotoResult.Selected(listOf(f.good), 0))
                val editing = services.finishDefaultAtelier(activation, draft)
                val page = checkNotNull(editing.selected)
                val stepOne = services.navigateDefaultAtelier(activation, editing, page, 1)
                val reviewed = services.navigateDefaultAtelier(activation, stepOne, page, 2)
                val original = services.loadDefaultAtelierPage(activation, reviewed, page)
                val originalInput = services.freezeDefaultAtelierSave(activation, reviewed, original)
                val rotated = original.recipe.copy(geometry = original.recipe.geometry.withOutputQuarterTurns(1))
                assertTrue(services.checkpointDefaultAtelier(activation, reviewed, page, original.recipeRevision, rotated) is SaveRecipeResult.Saved)
                val conflict = runCatching { services.saveDefaultAtelier(originalInput) }.exceptionOrNull() as RepositoryFailure
                assertEquals(OperationErrorCode.REVISION_CONFLICT, conflict.error.code)
                assertNull(services.recoverDefaultAtelierSave(originalInput))
                val edited = services.loadDefaultAtelierPage(activation, reviewed, page)
                assertEquals(original.recipeRevision + 1, edited.recipeRevision)
                val exact = services.freezeDefaultAtelierSave(activation, reviewed, edited)
                val marker = File(f.context.filesDir, "library-settings/active-library")
                val baseline = marker.readBytes()
                val body = "pristinepage-active-library-v1\n${activation.libraryId}\n${activation.number + 1}\n-\n-\n"
                val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.US_ASCII))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                var checks = 0
                f.afterRoomOpen = { if (++checks == 2) marker.writeText("$body$digest\n", Charsets.US_ASCII) }
                try {
                    val failure = runCatching { services.saveDefaultAtelier(exact) }.exceptionOrNull() as RepositoryFailure
                    assertEquals("atelier_save_delivery_unconfirmed", failure.error.safeMessageKey)
                } finally {
                    f.afterRoomOpen = {}
                    marker.writeBytes(baseline)
                }
                val receipt = checkNotNull(services.recoverDefaultAtelierSave(exact))
                assertEquals(listOf(page), receipt.pageIds)
                assertEquals(edited.recipeRevision, graph.store.editablePages.load(receipt.document, page).recipeRevision)
                assertEquals(OperationErrorCode.REVISION_CONFLICT,
                    (runCatching { services.recoverDefaultAtelierSave(originalInput) }.exceptionOrNull() as RepositoryFailure).error.code)
                assertEquals(0L, f.budget.usedBytes)
            }
        }
    }

    @Test fun anEditorContinuationCannotReadSaveOrRenderUnderAnotherActivation() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            val cold = app.pristinepage.editor.EditorIdentity(DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000011"),
                PageId("aaaaaaaa-aaaa-4aaa-8aaa-000000000012"), LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000010", 1))
            suspend fun refused(key: String = "library_activation_changed", action: suspend () -> Any) {
                val error = runCatching { action() }.exceptionOrNull() as RepositoryFailure
                assertEquals(key, error.error.safeMessageKey)
            }
            refused { services.loadDefaultEditorPage(cold) }
            assertFalse(File(f.context.filesDir, "library-settings").exists())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())
            services.imports().useStore { graph ->
                val album = graph.store.documents.createDocument("Current editor")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val scan = graph.photoImports.importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
                val exact = app.pristinepage.editor.EditorIdentity(album, scan.pageId, graph.activation)
                val stale = exact.copy(issuedAt = graph.activation.copy(number = graph.activation.number + 1))
                val original = services.loadDefaultEditorPage(exact)
                val rotated = original.recipe.copy(geometry = original.recipe.geometry.withOutputQuarterTurns(1))
                val request = RenderRequest(scan.sourceId.value, scan.sourcePixelHash, scan.pageId.value, original.recipeRevision,
                    original.recipe, output, 1, null, FallbackPolicy.FAIL)
                refused { services.loadDefaultEditorPage(stale) }
                refused { services.saveDefaultEditorPage(stale, original.recipeRevision, rotated) }
                refused { services.renderDefaultEditor(stale, request).also { it.close() } }
                assertEquals(0L, f.budget.usedBytes)
                assertEquals(original, services.loadDefaultEditorPage(exact))
                assertEquals(listOf(f.good), f.opened)
                services.renderDefaultEditor(exact, request).use { assertEquals(RenderStatus.OK, it.status) }
                val marker = File(f.context.filesDir, "library-settings/active-library")
                val baseline = marker.readBytes()
                val body = "pristinepage-active-library-v1\n${graph.activation.libraryId}\n${graph.activation.number + 1}\n-\n-\n"
                val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.US_ASCII))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                suspend fun drift(pixels: Boolean = false, key: String = "library_activation_changed", action: suspend () -> Any) {
                    var checks = 0
                    f.afterRoomOpen = {
                        if (++checks == 2) {
                            if (pixels) assertTrue("The complete pixel owner exists before the late refusal", f.budget.usedBytes > 0)
                            marker.writeText("$body$digest\n", Charsets.US_ASCII)
                        }
                    }
                    try {
                        refused(key, action)
                        assertTrue(checks >= 2)
                        assertEquals(0L, f.budget.usedBytes)
                    } finally {
                        f.afterRoomOpen = {}
                        marker.writeBytes(baseline)
                    }
                }
                drift { services.loadDefaultEditorPage(exact) }
                drift { services.readDefaultEditorOcrStatus(exact, original.recipeRevision); Unit }
                drift { services.readDefaultEditorOcrText(exact, original.recipeRevision); Unit }
                drift(pixels = true) { services.renderDefaultEditor(exact, request).also { it.close() } }
                drift(pixels = true) { services.originalDefaultEditor(exact, scan.sourceId.value).also { it.close() } }
                drift(key = "editor_save_delivery_unconfirmed") { services.saveDefaultEditorPage(exact, original.recipeRevision, rotated) }
                val committed = services.loadDefaultEditorPage(exact)
                assertEquals("Refusing a late receipt does not roll back the old store", original.recipeRevision + 1, committed.recipeRevision)
                assertEquals(1, committed.recipe.geometry.outputQuarterTurns)
            }
        }
    }

    @Test fun aStalePhotoResultCannotBootstrapOrAccessTheDefaultGraph() = runBlocking {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            val actions = app.pristinepage.library.ApplicationLibraryActions(f.context, null, services)
            val stale = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000010", 1)
            val cold = app.pristinepage.capture.PhotoImportRequest("aaaaaaaa-aaaa-4aaa-8aaa-000000000011",
                app.pristinepage.capture.PhotoImportKind.FILES, stale)
            val result = app.pristinepage.library.LibraryPhotoResult.Selected(listOf(f.good), 0)
            val refused = runCatching { actions.deliver(cold, result) }.exceptionOrNull() as RepositoryFailure
            assertEquals("library_activation_changed", refused.error.safeMessageKey)
            assertFalse(File(f.context.filesDir, "library-settings").exists())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())
            services.imports().useStore { graph ->
                val id = graph.store.documents.createDocument("Current album")
                val request = actions.begin(graph.store.catalog.load(id).document)
                assertEquals(graph.activation, request.issuedAt)
                val rediscovered = checkNotNull(actions.activeImportRequest(id))
                val notIssued = runCatching { actions.deliver(rediscovered, result) }.exceptionOrNull() as RepositoryFailure
                assertEquals("photo_result_not_issued", notIssued.error.safeMessageKey)
                assertTrue("Room discovery must not open the provider", f.opened.isEmpty())
                val mismatched = app.pristinepage.capture.PhotoImportRequest(request.batchId, request.kind, graph.activation.copy(number = 2))
                val declined = runCatching { actions.cancel(mismatched) }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_activation_changed", declined.error.safeMessageKey)
                assertNotNull(graph.store.catalog.activeImport(id))
                assertTrue(actions.deliver(request, result).single() is IngestResult.Committed)
            }
        }
    }

    @Test fun editorAndThumbnailLoansWithholdPixelsWhenDeletionWinsBeforeTheMembershipRecheck() = runBlocking {
        assertLateDeletionWithholdsPixels(thumbnail = false)
        assertLateDeletionWithholdsPixels(thumbnail = true)
    }

    private suspend fun assertLateDeletionWithholdsPixels(thumbnail: Boolean) = coroutineScope {
        Fixture().use { f ->
            val services = ApplicationServices(f.context, f.budget, f.provider)
            services.imports().useStore { graph ->
                val album = graph.store.documents.createDocument("Synthetic editor deletion")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val scan = graph.photoImports.importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
                val identity = app.pristinepage.editor.EditorIdentity(album, scan.pageId, graph.activation)
                val page = services.loadDefaultEditorPage(identity)
                val overview = graph.store.catalog.load(album)
                val request = RenderRequest(scan.sourceId.value, scan.sourcePixelHash, scan.pageId.value, page.recipeRevision,
                    page.recipe, output, 1, null, FallbackPolicy.FAIL)
                val review = graph.store.documents.prepareDocumentDeletion(album, scan.documentRevision)
                val paused = CountDownLatch(1)
                val release = CountDownLatch(1)
                var checks = 0
                f.afterRoomOpen = {
                    if (++checks == 2) {
                        assertTrue(f.budget.usedBytes > 0)
                        paused.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                    }
                }
                val delivery = async(Dispatchers.IO) {
                    runCatching {
                        if (thumbnail) services.renderDefaultLibraryThumbnail(graph.activation, overview.document, overview.pages.single()).close()
                        else services.renderDefaultEditor(identity, request).close()
                    }
                }
                try {
                    assertTrue(withContext(Dispatchers.IO) { paused.await(10, TimeUnit.SECONDS) })
                    assertTrue(graph.store.documents.deleteDocument(album, review.documentRevision, review.confirmationId) is DocumentMutationResult.Applied)
                } finally {
                    release.countDown()
                    f.afterRoomOpen = {}
                }
                val failure = delivery.await().exceptionOrNull() as RepositoryFailure
                assertEquals(OperationErrorCode.SOURCE_UNAVAILABLE, failure.error.code)
                assertEquals(0L, f.budget.usedBytes)
            }
        }
    }

    @Test fun aColdWorkerCannotCreateOrBorrowADefaultLibraryUntilTheExactActivationExists() = runBlocking {
        Fixture().use { f ->
            val service = ApplicationServices(f.context, f.budget, f.provider)
            val stale = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000010", 1)
            assertNull(service.reconcileDefaultOcrBatch(stale, null, null, 2))
            assertFalse(File(f.context.filesDir, "library-settings").exists())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())
            val recorded = service.imports().useStore { it.activation }
            val reopened = ApplicationServices(f.context, f.budget, f.provider)
            try {
                assertNotNull(reopened.reconcileDefaultOcrBatch(recorded, null, null, 2))
                assertNull(reopened.reconcileDefaultOcrBatch(recorded.copy(number = 2), null, null, 2))
                val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000011")
                val page = PageId("aaaaaaaa-aaaa-4aaa-8aaa-000000000012")
                assertNull(reopened.reconcileDefaultOcrPage(recorded, album, page, null))
                val skipped = runCatching {
                    reopened.reconcileDefaultOcrPage(recorded.copy(number = 2), album, page, null)
                }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_activation_changed", skipped.error.safeMessageKey)
            } finally {
                reopened.imports().close()
            }
        }
    }

    @Test fun firstActivationPreservesAPopulatedStoreOpenedByThePreviousComposition() = runBlocking {
        Fixture().use { f ->
            val before = PrivateImportStore.open(f.context, f.provider, AndroidSourceInspector(f.budget)).use { legacy ->
                val album = legacy.documents.createDocument("Retained album")
                val batch = legacy.imports.beginImport(album, 1, null)
                val scan = PhotoImportController(legacy.selections, legacy.sources)
                    .importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
                legacy.catalog.load(album) to scan
            }
            assertFalse(File(f.context.filesDir, "library-settings").exists())
            f.forbid = true
            val original = File(f.context.filesDir, "store/sources").walkTopDown().single { it.name == "original.bin" }
            assertArrayEquals(f.png, original.readBytes())
            val first = ApplicationServices(f.context, f.budget, f.provider).imports().useStore { graph ->
                assertEquals(before.first, graph.store.catalog.load(before.second.documentId))
                assertArrayEquals(f.png, graph.store.committedSources.load(before.second.sourceId).file.readBytes())
                graph.activation
            }
            ApplicationServices(f.context, f.budget, f.provider).imports().useStore { graph ->
                assertEquals(first, graph.activation)
                assertEquals(before.first, graph.store.catalog.load(before.second.documentId))
            }
            assertEquals(listOf(f.good), f.opened)
        }
    }

    @Test fun corruptSelectionRefusesBeforeCreatingTheDefaultStore() = runBlocking {
        Fixture().use { f ->
            val settings = File(f.context.filesDir, "library-settings").apply { check(mkdir()) }
            val marker = File(settings, "active-library").apply { writeText("damaged selection") }
            val failure = try {
                ApplicationServices(f.context, f.budget, f.provider).imports().also { it.store.close() }
                throw AssertionError("Corrupt selection unexpectedly opened the default graph")
            } catch (failure: RepositoryFailure) { failure }
            assertEquals("library_selection_unavailable", failure.error.safeMessageKey)
            assertEquals("damaged selection", marker.readText())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())
            assertFalse(File(f.context.filesDir, "store").exists())
        }
    }

    @Test fun aFolderSelectionWithLostSupportNeverOpensTheDefaultStore() = runBlocking {
        Fixture().use { f ->
            val settings = File(f.context.filesDir, "library-settings").apply { check(mkdir()) }
            val body = "pristinepage-active-library-v2\n" +
                "aaaaaaaa-aaaa-4aaa-8aaa-000000000001\n2\n" +
                "aaaaaaaa-aaaa-4aaa-8aaa-000000000002\naaaaaaaa-aaaa-4aaa-8aaa-000000000003\n${"0".repeat(64)}\n"
            val checksum = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.US_ASCII))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val contents = "$body$checksum\n"
            val marker = File(settings, "active-library").apply { writeText(contents) }
            val failure = try {
                ApplicationServices(f.context, f.budget, f.provider).imports().also { it.store.close() }
                throw AssertionError("Unavailable selected folder unexpectedly opened the default graph")
            } catch (failure: RepositoryFailure) { failure }
            assertEquals(OperationErrorCode.PERMISSION_LOST, failure.error.code)
            assertEquals("library_reconnect_required", failure.error.safeMessageKey)
            assertEquals(contents, marker.readText())
            assertFalse(f.context.getDatabasePath("pristinepage.db").exists())
            assertFalse(File(f.context.filesDir, "store").exists())
        }
    }

    private inline fun <T> ApplicationImports.useStore(block: (ApplicationImports) -> T): T = store.use { block(this) }

    @Test fun orderedMixedResultsSurviveReopenWithoutReopeningAProvider() = runBlocking {
        Fixture().use { f ->
            f.open()
            val document = f.documents.createDocument("Composition mixed results")
            val batch = f.sessions.beginImport(document, 1, null)
            val refs = listOf(f.good, f.bad, f.good)
            val results = f.controller.importProviderReferences(refs, batch.parentId)
            val first = results[0] as IngestResult.Committed
            assertTrue(results[1] is IngestResult.Rejected); assertTrue(results[2] is IngestResult.Committed)
            assertNotEquals(first.pageId, (results[2] as IngestResult.Committed).pageId)
            assertEquals(listOf(f.good, f.bad, f.good), f.opened)
            val selected = f.selections.prepareSelection(batch.parentId, refs)
            assertEquals(selected.childIds, results.map { when (it) { is IngestResult.Committed -> it.sessionId; is IngestResult.Rejected -> it.sessionId; is IngestResult.Pending -> it.sessionId } })
            val original = f.committed.load(first.sourceId)
            assertArrayEquals(f.png, original.file.readBytes())
            val inventory = f.inventory()
            f.reopen(); f.forbid = true
            assertEquals(results, f.controller.importProviderReferences(refs, batch.parentId))
            f.decoder.decode(first.sourceId.value, output).use { assertArrayEquals(f.rgb, it.image.toPackedByteArray()) }
            assertEquals(inventory, f.inventory()); assertEquals(3, f.opened.size); assertEquals(0L, f.budget.usedBytes)
        }
    }

    @Test fun canceledRemainderKeepsCommittedReceiptThroughTheRealControllerAndReopen() = runBlocking {
        Fixture().use { f ->
            f.open(); val doc = f.documents.createDocument("Composition cancellation")
            val batch = f.sessions.beginImport(doc, 1, null)
            f.beforeOpen = { if (f.opened.size == 2) runBlocking { f.lifecycle.cancelBatch(batch.parentId) } }
            val refs = listOf(f.good, f.good, f.good)
            val results = f.controller.importProviderReferences(refs, batch.parentId)
            assertTrue(results[0] is IngestResult.Committed)
            for (result in results.drop(1)) assertEquals(OperationErrorCode.CANCELED, (result as IngestResult.Rejected).error.code)
            val first = results[0] as IngestResult.Committed
            val inventory = f.inventory(); f.reopen(); f.forbid = true
            assertEquals(results, f.controller.importProviderReferences(refs, batch.parentId))
            assertArrayEquals(f.png, f.committed.load(first.sourceId).file.readBytes())
            assertEquals(inventory, f.inventory()); assertEquals(2, f.opened.size)
        }
    }

    @Test fun retainedDecodedPixelsConsumeTheSameAllowanceAsSubsequentIngressAndDecode() = runBlocking {
        Fixture().use { f ->
            f.open(); val doc = f.documents.createDocument("Composition budget")
            val batch = f.sessions.beginImport(doc, 1, null)
            val first = f.controller.importProviderReferences(listOf(f.good), batch.parentId).single() as IngestResult.Committed
            f.decoder.decode(first.sourceId.value, output).use { retained ->
                assertTrue(f.budget.usedBytes > 0); val owned = f.budget.usedBytes
                f.budget.reserve(f.budget.capacityBytes - owned).use {
                    val second = f.sessions.beginImport(doc, first.documentRevision, null)
                    val rejected = f.controller.importProviderReferences(listOf(f.good), second.parentId).single() as IngestResult.Rejected
                    assertEquals(OperationErrorCode.RESOURCE_LIMIT, rejected.error.code)
                    try { f.decoder.decode(first.sourceId.value, output).close(); fail("Decode escaped shared admission") }
                    catch (failure: RepositoryFailure) { assertEquals(OperationErrorCode.RESOURCE_LIMIT, failure.error.code) }
                    assertEquals(f.budget.capacityBytes, f.budget.usedBytes); assertArrayEquals(f.rgb, retained.image.toPackedByteArray())
                }
                assertEquals(owned, f.budget.usedBytes)
            }
            assertEquals(0L, f.budget.usedBytes)
            f.decoder.decode(first.sourceId.value, output).use { assertArrayEquals(f.rgb, it.image.toPackedByteArray()) }
        }
    }

    @Test fun recoveryReportsUnsealedWorkWithoutCallingItsTemporaryProviderAgain() = runBlocking {
        Fixture().use { f ->
            val normalizer = AndroidSourceInspector(f.budget)
            var rejectInspection = true
            val inspector = SourceInspector { file, hash ->
                if (rejectInspection) throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "synthetic_inspection_io", null))
                normalizer.inspect(file, hash)
            }
            var store = privateStore(f.context, f.provider, inspector)
            try {
                val documents = property<DocumentRepository>(store, "Documents")
                val sessions = property<ImportSessionCommands>(store, "Imports")
                val selections = property<ImportSelections>(store, "Selections")
                val controller = PhotoImportController(selections, property(store, "Sources"))
                val doc = documents.createDocument("Composition unsealed recovery")
                val batch = sessions.beginImport(doc, 1, null)
                assertTrue(controller.importProviderReferences(listOf(f.good), batch.parentId).single() is IngestResult.Pending)
                (store as AutoCloseable).close(); f.forbid = true; rejectInspection = false
                store = privateStore(f.context, f.provider, inspector)
                val repository = property<DocumentRepository>(store, "Documents")
                val inventory = f.inventory()
                repeat(2) {
                    val report = repository.reconcile()
                    assertTrue(report.blocked >= 1); assertEquals(0L, report.completed); assertEquals(0L, report.resumed)
                    assertTrue(report.safeIssues.any { it.action == RecoveryAction.RESELECT })
                }
                assertEquals(1, f.opened.size); assertEquals(inventory, f.inventory())
            } finally { (store as AutoCloseable).close() }
        }
    }

    @Test fun concurrentConsumersReceiveOneInitializedStoreAndBudget() = runBlocking {
        Fixture().use { f ->
            val services = services(f.context, f.budget, f.provider)
            val runtimes = coroutineScope { List(12) { async { runtime(services) } }.map { it.await() } }
            try {
                assertTrue(runtimes.all { it === runtimes[0] })
                assertSame(f.budget, property<ImageAllocationBudget>(runtimes[0], "Budget"))
                val documents = property<DocumentRepository>(property<Any>(runtimes[0], "Store"), "Documents")
                documents.createDocument("Shared initialized store")
                assertEquals(0L, documents.reconcile().blocked)
            } finally { (property<Any>(runtimes[0], "Store") as AutoCloseable).close() }
        }
    }

    @Test fun installedApplicationOwnsTheServicesRatherThanEachActivity() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("Application-scoped composition is absent", "app.pristinepage.PristinePageApplication", app.javaClass.name)
        val method = app.javaClass.getMethod("getServices")
        assertSame(method.invoke(app), method.invoke(app))
    }

    @Test fun applicationRendererRetainsTheSharedAllowanceAndReadsOnlyCommittedSources() = runBlocking {
        Fixture().use { f ->
            f.open(); val doc = f.documents.createDocument("Application renderer source")
            val batch = f.sessions.beginImport(doc,1,null)
            val imported = f.controller.importProviderReferences(listOf(f.good),batch.parentId).single() as IngestResult.Committed
            val source = f.committed.load(imported.sourceId); val info = source.inspection
            val binding = SourceBinding(info.sourcePixelHash,info.normalizedSize,info.conversionFingerprint)
            val request = RenderRequest(imported.sourceId.value,binding.sourcePixelHash,imported.pageId.value,1,Recipe(geometry = GeometryRecipe.None(binding,outputQuarterTurns = 1)),output,1,null,FallbackPolicy.FAIL)
            val renderer = f.renderer; f.forbid = true
            assertSame(renderer,f.renderer)
            renderer.render(request).use {
                assertEquals(RenderStatus.OK,it.status); val image = checkNotNull(it.image)
                val rotated = byteArrayOf(0,0,-1,-1,0,0,-1,-1,-1,0,-1,0)
                assertArrayEquals(rotated,image.toPackedByteArray()); val owned = f.budget.usedBytes; assertTrue(owned > 0)
                f.budget.reserve(f.budget.capacityBytes-owned).use {
                    f.renderer.render(request.copy(generation = 2)).use { assertEquals(RenderStatus.RESOURCE_LIMIT,it.status); assertNull(it.image) }
                    assertArrayEquals(rotated,image.toPackedByteArray())
                }
                assertEquals(owned,f.budget.usedBytes)
            }
            assertEquals(0L,f.budget.usedBytes); assertArrayEquals(f.png,source.file.readBytes()); assertEquals(1,f.opened.size)
        }
    }

    @Test fun concurrentApplicationConsumersShareOneRendererNotIndependentProcessingQueues() = runBlocking {
        Fixture().use { f ->
            val services = services(f.context,f.budget,f.provider)
            val graphs = coroutineScope { List(12) { async { runtime(services) } }.map { it.await() } }
            try {
                val renderers = graphs.map { renderer(it) }
                assertTrue(renderers.all { it === renderers[0] }); assertTrue(f.opened.isEmpty()); assertEquals(0L,f.budget.usedBytes)
            } finally { (property<Any>(graphs[0],"Store") as AutoCloseable).close() }
        }
    }

    @Test fun failedRecoveryDoesNotCacheReadinessAndTheSameRootCanRetry() = runBlocking {
        Fixture().use { f ->
            val owner = services(f.context, f.budget, f.provider)
            f.afterRoomOpen = {
                // Factory has opened the actual schema, but no graph is published. Corrupt only this fixture's otherwise unreferenced row so canonical startup listing must refuse, not report a clean pass.
                f.afterRoomOpen = {}
                SQLiteDatabase.openDatabase(f.context.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.execSQL("INSERT INTO Document(documentId,title,documentRevision,lifecycle,createdAt,updatedAt,deletedAt) VALUES ('','Synthetic recovery fault',1,'ACTIVE',1,1,NULL)")
                }
            }
            try { withContext(Dispatchers.Main) { runtime(owner) }; fail("Failed initialization was reported ready") }
            catch (failure: RepositoryFailure) { assertEquals(OperationErrorCode.INTEGRITY_FAILED, failure.error.code) }
            f.afterRoomOpen = {}
            SQLiteDatabase.openDatabase(f.context.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("UPDATE Document SET documentId=? WHERE documentId=''", arrayOf(UUID.randomUUID().toString()))
            }
            val graph = withContext(Dispatchers.Main) { runtime(owner) }
            try {
                val documents = property<DocumentRepository>(property<Any>(graph, "Store"), "Documents")
                documents.createDocument("Initialization retry")
                assertEquals(0L, documents.reconcile().blocked); assertTrue(f.opened.isEmpty())
            } finally { (property<Any>(graph, "Store") as AutoCloseable).close() }
        }
    }

    @Test fun cancellationDuringIoDeliveryLeavesNoCachedCanceledGraphAndAllowsRetry() = runBlocking {
        Fixture().use { f ->
            val owner = services(f.context, f.budget, f.provider)
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            f.afterRoomOpen = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
            val request = launch(Dispatchers.Main) { runtime(owner) }
            try {
                assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
                request.cancel()
            } finally { release.countDown() }
            request.join(); assertTrue(request.isCancelled)
            f.afterRoomOpen = {}
            val graph = withContext(Dispatchers.Main) { runtime(owner) }
            try {
                val documents = property<DocumentRepository>(property<Any>(graph, "Store"), "Documents")
                documents.createDocument("Canceled initialization retry")
                assertEquals(0L, documents.reconcile().blocked); assertTrue(f.opened.isEmpty())
            } finally { (property<Any>(graph, "Store") as AutoCloseable).close() }
        }
    }

    private class Fixture(private val disposable: Boolean = false) : AutoCloseable {
        private val base = InstrumentationRegistry.getInstrumentation().targetContext
        private val root = File(base.filesDir, "t04-composition-${UUID.randomUUID()}")
        private val files = File(root, "files").apply { check(mkdirs()) }
        private val cache = File(root, "cache").apply { check(mkdirs()) }
        var afterRoomOpen: () -> Unit = {}
        var beforeDatabasePath: () -> Unit = {}
        var beforeResolver: () -> Unit = {}
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = cache
            override fun getContentResolver(): android.content.ContentResolver {
                beforeResolver()
                return super.getContentResolver()
            }
            override fun getFilesDir(): File {
                if (File(root, "databases/pristinepage.db").isFile) afterRoomOpen()
                return files
            }
            override fun getDatabasePath(name: String): File {
                beforeDatabasePath()
                return File(root, "databases/$name").also { it.parentFile!!.mkdirs() }
            }
        }
        val good = "content://fixture.documents/good"; val bad = "content://fixture.documents/corrupt"
        val rgb = byteArrayOf(-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, -1)
        val png = Bitmap.createBitmap(intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(), 0xff0000ff.toInt(), 0xffffffff.toInt()), 2, 2, Bitmap.Config.ARGB_8888).let { bitmap ->
            try { ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray() } finally { bitmap.recycle() }
        }
        val budget = ApplicationImageBudget.create(64)
        val opened = mutableListOf<String>()
        var forbid = false; var beforeOpen: () -> Unit = {}
        val provider = SourceInput { reference ->
            check(!forbid) { "Replay reopened a temporary provider" }; check(reference == good || reference == bad)
            opened += reference; beforeOpen()
            ByteArrayInputStream(if (reference == good) png else byteArrayOf(1, 2, 3, 4))
        }
        private var current: Any? = null
        private val graph get() = checkNotNull(current)
        val documents get() = property<DocumentRepository>(property<Any>(graph, "Store"), "Documents")
        val sessions get() = property<ImportSessionCommands>(property<Any>(graph, "Store"), "Imports")
        val selections get() = property<ImportSelections>(property<Any>(graph, "Store"), "Selections")
        val lifecycle get() = property<ImportSessionLifecycle>(property<Any>(graph, "Store"), "Lifecycle")
        val committed get() = property<CommittedSources>(property<Any>(graph, "Store"), "CommittedSources")
        val controller get() = property<PhotoImportController>(graph, "PhotoImports")
        val decoder get() = property<SourceDecoder>(graph, "Decoder")
        val renderer get() = renderer(graph)
        suspend fun open() { current = runtime(services(context, budget, provider)) }
        suspend fun reopen() { close(); current = null; open() }
        fun inventory(): Map<String, String> = File(root, "files/store").walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b.toInt() and 255) } }
        override fun close() {
            current?.let { (property<Any>(it, "Store") as AutoCloseable).close() }
            if (disposable) check(root.deleteRecursively() && !root.exists())
        }
    }

    private companion object {
        fun renderer(graph: Any): RenderCoordinator = try { property(graph,"Renderer") } catch (_: NoSuchMethodException) { throw AssertionError("Application-scoped render coordinator is absent") }
        @Suppress("UNCHECKED_CAST") fun <T> property(receiver: Any, name: String): T = receiver.javaClass.getMethod("get$name").invoke(receiver) as T
        fun type(name: String): Class<*> = try { Class.forName(name) } catch (_: ClassNotFoundException) { throw AssertionError("Application-scoped composition is absent: $name") }
        fun services(context: Context, budget: ImageAllocationBudget, provider: SourceInput): Any = type("app.pristinepage.ApplicationServices").getConstructor(Context::class.java, ImageAllocationBudget::class.java, SourceInput::class.java).newInstance(context, budget, provider)
        suspend fun runtime(services: Any): Any = invoke(services.javaClass.getMethod("imports", kotlin.coroutines.Continuation::class.java), services)
        suspend fun privateStore(context: Context, provider: SourceInput, inspector: SourceInspector): Any {
            val method = type("app.pristinepage.data.repository.PrivateImportStore").getMethod("open", Context::class.java, SourceInput::class.java, SourceInspector::class.java, kotlin.coroutines.Continuation::class.java)
            return invoke(method, null, context, provider, inspector)
        }
        suspend fun invoke(method: java.lang.reflect.Method, receiver: Any?, vararg args: Any?): Any = suspendCoroutineUninterceptedOrReturn { continuation ->
            try { method.invoke(receiver, *args, continuation) } catch (failure: InvocationTargetException) { throw failure.targetException }
        }
    }
}
