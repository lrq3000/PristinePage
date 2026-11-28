package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrInput
import app.pristinepage.core.ocr.OcrLanguagePack
import app.pristinepage.core.ocr.OcrLanguagePacks
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.ocr.OcrText
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.data.library.DefaultLibraryImportBinding
import app.pristinepage.data.library.DefaultLibraryImportIntent
import app.pristinepage.data.library.DefaultImportMatchProof
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryTreeRead
import app.pristinepage.data.library.DefaultFolderImportPreview
import app.pristinepage.data.library.DefaultImportObservation
import app.pristinepage.data.library.DefaultImportOcrReview
import app.pristinepage.data.library.DefaultImportReceiptRead
import app.pristinepage.data.library.DefaultImportStatus
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryCatalogMerge
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer
import app.pristinepage.data.library.LibrarySavedOcr
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.RoomDefaultImportHistory
import app.pristinepage.data.library.RoomDefaultFolderImport
import app.pristinepage.data.library.RoomDefaultLibraryImport
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.RoomLibrarySavedOcr
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.ExportFormat
import app.pristinepage.data.model.ExportSnapshotId
import app.pristinepage.data.model.ExportSettings
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.PageOutputSettings
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.ExportAdmission
import app.pristinepage.data.repository.FileExportSourceProof
import app.pristinepage.data.repository.OcrJobInput
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.RoomDocumentRepository
import app.pristinepage.data.repository.RoomEditablePages
import app.pristinepage.data.repository.RoomExportSnapshots
import app.pristinepage.data.repository.RoomMetadataAccess
import app.pristinepage.data.repository.RoomOcrCurrentWork
import app.pristinepage.data.repository.RoomOcrQueue
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomDefaultLibraryImportTest {
    @Test fun anEarlierDefaultCopyNeedsAnExactRoomCommitAndItsRetainedFilePair() = runBlocking {
        withPreparedImport { local, baseline, plan, binding, imported, staged ->
            val context = InstrumentationRegistry.getInstrumentation().context
            val root = local.root.canonicalFile
            val journal = LocalLibraryDirectory(root)
            val incoming = plan.catalog.originals.filter { it.sourceBlobId in plan.incomingBlobByCandidate }
                .associate { it.sourceBlobId to LibraryObjectTransfer.ObjectId(it.byteSha256, it.byteCount) }
            val intent = DefaultLibraryImportIntent(binding, "b".repeat(64), incoming)
            val database = local.database
            val sql = database.openHelper.readableDatabase
            val exact = Os.stat(sql.path).let { it.st_dev to it.st_ino }
            val guard = { check(Os.stat(sql.path).let { it.st_dev to it.st_ino } == exact) }
            val history = RoomDefaultImportHistory(sql, context.filesDir.canonicalFile.toPath(), root)
            fun assertEvidenceRetained() {
                assertArrayEquals(intent.encode(), File(root, "library-default-import-intents/${binding.operationId}/intent").readBytes())
                assertTrue(Files.isSameFile(staged.toPath(),
                    File(root, "library-default-import-stages/${binding.operationId}/candidate.sqlite").toPath()))
            }
            assertEquals(DefaultImportObservation.NotObserved, history.observe(binding.operationId, binding.issuedAt, guard))
            assertEquals(DefaultImportStatus.Clear, history.discover(binding.issuedAt, guard))
            journal.retainDefaultImportCatalog(binding.operationId, staged.toPath(), guard)
            assertEquals(DefaultImportObservation.NeedsVerification, history.observe(binding.operationId, binding.issuedAt, guard))
            assertEquals(DefaultImportStatus.Retained(0, 1), history.discover(binding.issuedAt, guard))
            journal.beginDefaultImportIntent(binding.operationId, intent.encode(), guard)
            assertEquals(DefaultImportObservation.NeedsVerification, history.observe(binding.operationId, binding.issuedAt, guard))
            assertEvidenceRetained()
            assertNull(database.catalog().page(imported.pageId.value))
            val writer = RoomDefaultLibraryImport(context, database)
            assertTrue(writer.commit(binding, baseline, plan, staged, guard))
            assertEquals(listOf(binding.operationId), DefaultImportReceiptRead(sql).retainedReceiptIds(2, guard))
            assertEquals(DefaultImportObservation.Completed, history.observe(binding.operationId, binding.issuedAt, guard))
            assertEquals(DefaultImportStatus.Retained(1, 0), history.discover(binding.issuedAt, guard))
            assertEquals(DefaultImportStatus.Retained(1, 0, binding.operationId), history.discover(binding.issuedAt, guard, binding.operationId))
            assertEquals(DefaultImportStatus.Retained(1, 0), history.discover(binding.issuedAt, guard, UUID.randomUUID().toString()))
            assertTrue(runCatching {
                history.requireNewAttemptOnIo(binding.issuedAt, binding.operationId, null, guard, guard)
            }.exceptionOrNull() is IOException)
            val next = history.requireNewAttemptOnIo(binding.issuedAt, UUID.randomUUID().toString(), null, guard, guard)
            next.requireCandidate(binding.candidate.byteCount)
            val returned = binding.issuedAt.copy(number = binding.issuedAt.number + 2)
            assertEquals(DefaultImportStatus.Retained(0, 1), history.discover(returned, guard, binding.operationId))
            assertEquals(DefaultImportStatus.Retained(1, 0), history.discover(returned, guard, binding.operationId, verifiedOrigin = binding.issuedAt))
            assertEquals(DefaultImportObservation.NeedsVerification,
                history.observe(binding.operationId, binding.issuedAt.copy(number = binding.issuedAt.number + 1), guard))
            assertEvidenceRetained()
            assertEquals(1L, receiptCount(sql, binding.operationId))
            assertEquals(2, RoomLibrarySavedCatalog(database).capture().albums.size)
            assertEquals(exact, Os.stat(sql.path).let { it.st_dev to it.st_ino })
            local.assertForeignKeys()
        }
    }

    @Test fun aRoomReceiptWithoutItsFilePairIsUnresolvedNotAbsent() = runBlocking {
        withPreparedImport { local, baseline, plan, binding, imported, staged ->
            val context = InstrumentationRegistry.getInstrumentation().context
            val sql = local.database.openHelper.readableDatabase
            val guard = { check(sql.isOpen) }
            val writer = RoomDefaultLibraryImport(context, local.database)
            assertTrue(writer.commit(binding, baseline, plan, staged, guard))
            val history = RoomDefaultImportHistory(sql, context.filesDir.canonicalFile.toPath(), local.root.canonicalFile)
            assertEquals(DefaultImportObservation.NeedsVerification, history.observe(binding.operationId, binding.issuedAt, guard))
            assertEquals(DefaultImportStatus.Retained(0, 1), history.discover(binding.issuedAt, guard))
            assertFalse(File(local.root, "library-default-import-intents").exists())
            assertFalse(File(local.root, "library-default-import-stages").exists())
            assertEquals(1L, receiptCount(sql, binding.operationId))
            assertTrue(local.database.catalog().page(imported.pageId.value) != null)
        }
    }

    @Test fun aClosedReceiptHandleIsNeverReopenedByDefaultImportObservation() = runBlocking {
        withPreparedImport { local, _, _, binding, _, _ ->
            val database = local.database
            val handle = database.openHelper.readableDatabase
            val privateFiles = InstrumentationRegistry.getInstrumentation().context.filesDir.canonicalFile.toPath()
            val history = RoomDefaultImportHistory(handle, privateFiles, local.root.canonicalFile)
            database.close()
            assertFalse(handle.isOpen)
            assertEquals(DefaultImportObservation.NeedsVerification, history.observe(binding.operationId, binding.issuedAt) {})
            assertFalse(database.isOpen)
        }
    }

    @Test fun aFailedReceiptQueryIsUnresolvedNotClean() = runBlocking {
        withPreparedImport { local, _, _, binding, _, _ ->
            val handle = local.database.openHelper.writableDatabase
            val privateFiles = InstrumentationRegistry.getInstrumentation().context.filesDir.canonicalFile.toPath()
            val history = RoomDefaultImportHistory(handle, privateFiles, local.root.canonicalFile)
            handle.execSQL("ALTER TABLE FileTransaction RENAME TO TestHiddenFileTransaction")
            try {
                assertEquals(DefaultImportObservation.NeedsVerification, history.observe(binding.operationId, binding.issuedAt) {})
                assertTrue(handle.isOpen)
            } finally {
                handle.execSQL("ALTER TABLE TestHiddenFileTransaction RENAME TO FileTransaction")
            }
        }
    }

    @Test fun aRetainedEarlierCopyRefusesAnAlreadyPreparedDifferentConfirmationBeforeItsStage() = runBlocking {
        withPreparedImport(copyPayload = false) { local, baseline, candidate, prior, _, staged ->
            val files = checkNotNull(local.root.parentFile).canonicalFile
            val test = InstrumentationRegistry.getInstrumentation().context
            val sandbox = object : ContextWrapper(test) {
                override fun getFilesDir() = files
                override fun getApplicationContext(): Context = this
            }
            val active = AndroidLibraryStartup(sandbox).requireDefaultActivation()
            val sql = local.database.openHelper.readableDatabase
            val history = RoomDefaultImportHistory(sql, files.toPath(), local.root)
            val scratch = File(files, "unused-stage-root")
            val input = AndroidLibraryTreeRead.PairInput(local.reference, expected = prior.source)
            fun review() = DefaultFolderImportPreview(active, true, UUID.randomUUID().toString(), input, baseline, candidate)
            val writer = RoomDefaultFolderImport(sandbox, local.database, local.root, scratch, history = history)
            val laterReview = review()
            val journal = LocalLibraryDirectory(local.root)
            var callbacks = 0
            val clean = runCatching { writer.confirm(review()) { callbacks++ } }.exceptionOrNull()
            assertTrue(clean is IOException)
            assertEquals("Library location is not a canonical app-private directory", clean?.message)
            // This evidence appears after the second review. Neither a missing intent nor a missing Room receipt makes it absent.
            journal.retainDefaultImportCatalog(prior.operationId, staged.toPath()) {}
            val blocked = runCatching { writer.confirm(laterReview) { callbacks++ } }.exceptionOrNull()
            assertTrue(blocked is IOException)
            assertEquals("An earlier library import needs verification", blocked?.message)
            assertEquals(0, callbacks)
            assertFalse(scratch.exists())
            assertEquals(0L, receiptCount(sql, laterReview.operation))
            assertTrue(Files.isSameFile(staged.toPath(),
                File(local.root, "library-default-import-stages/${prior.operationId}/candidate.sqlite").toPath()))
        }
    }

    @Test fun importsIntoTheSameRoomStoreAndRecognizesItsReceiptWithoutRepeatingTheDelta() = runBlocking {
        withPreparedImport { local, baseline, candidate, binding, imported, staged ->
            val database = local.database
            val sql = database.openHelper.readableDatabase
            val node = Os.stat(sql.path).let { it.st_dev to it.st_ino }
            val localAlbum = baseline.albums.single()
            val localPage = localAlbum.pages.single()
            val localPins = database.catalog().countSourceReferences(localPage.row.sourceId)
            val ownersBefore = ownerKeys(sql, localPage.row.sourceId)
            assertTrue(ownersBefore.any { it.first == "EXPORT_PAGE" })
            assertTrue(ownersBefore.any { it.first == "JOB" })
            val snapshotId = ExportSnapshotId(frozenId(sql))
            val existingExport = exportSnapshots(local).load(snapshotId)
            val existingUndo = localAlbum.undo.single()
            val writer = RoomDefaultLibraryImport(InstrumentationRegistry.getInstrumentation().context, database)
            val receipts = DefaultImportReceiptRead(sql)

            val requireCurrent = { check(Os.stat(sql.path).let { it.st_dev to it.st_ino } == node) }
            assertFalse(receipts.completed(binding))
            assertTrue(writer.commit(binding, baseline, candidate, staged, requireCurrent))
            assertTrue(receipts.completed(binding))
            assertFalse(writer.commit(binding, baseline, candidate, File(staged.parentFile, "not-retained.sqlite"), requireCurrent))
            val foreign = runCatching { receipts.completed(binding.copy(issuedAt = binding.issuedAt.copy(number = 2))) }.exceptionOrNull()
            assertTrue(foreign is IOException && foreign.message.orEmpty().contains("another exact binding"))

            val catalog = database.catalog()
            assertEquals(node, Os.stat(sql.path).let { it.st_dev to it.st_ino })
            assertEquals(localAlbum.row, catalog.document(local.document.value))
            assertEquals(localPage.row, catalog.page(localPage.row.pageId))
            assertEquals(localPins, catalog.countSourceReferences(localPage.row.sourceId))
            assertEquals(ownersBefore, ownerKeys(sql, localPage.row.sourceId))
            val exportAfter = exportSnapshots(local).load(snapshotId)
            assertEquals(existingExport.snapshotHash, exportAfter.snapshotHash)
            assertEquals(existingExport.pages.map { it.pageId to it.recipeRevision }, exportAfter.pages.map { it.pageId to it.recipeRevision })
            val after = RoomLibrarySavedCatalog(database).capture()
            assertEquals(2, after.albums.size)
            assertTrue(after.albums.single { it.row.documentId == local.document.value }.undo.single().sameRecord(existingUndo))
            assertEquals(listOf(imported.pageId.value), catalog.activePages(imported.documentId.value).map { it.pageId })
            val importedSource = catalog.source(imported.sourceId.value) ?: error("The new source was not written")
            assertEquals(listOf("PAGE" to imported.pageId.value, "RECIPE_HISTORY" to "recipe-v1/${imported.pageId.value}/1"),
                ownerKeys(sql, imported.sourceId.value))
            assertEquals(2L, importedSource.refCount)
            assertEquals(1L, catalog.sourceBlob(importedSource.sourceBlobId)?.sourceCount)
            assertEquals(1L, receiptCount(sql, binding.operationId))
            // A second confirmed import under the same activation must not collide with the first receipt's index.
            val second = RoomSourceIngestIntegrationTest.Fixture(bytes = byteArrayOf(11, 12), ownedRoot = staged.parentFile!!.childDirectory("second"))
            val secondBinding = second.use { fixture ->
                val next = fixture.store.ingest(fixture.reference, fixture.reserve().single()) as IngestResult.Committed
                val repository = RoomDocumentRepository(RoomMetadataAccess(fixture.database), RecipeAdmission { _, _ -> null })
                assertTrue(repository.renameDocument(fixture.document, next.documentRevision, "Second synthetic import") is DocumentMutationResult.Applied)
                assertTrue(repository.rotatePage(next.pageId, 1, 1) is DocumentMutationResult.Applied)
                withPreparedStage(local, fixture, binding.issuedAt, staged.parentFile!!.childDirectory("second-stage")) { candidate2, binding2, stage2 ->
                    assertTrue(writer.commit(binding2, after, candidate2, stage2, requireCurrent))
                    assertEquals(1L, receiptCount(sql, binding2.operationId))
                    val entries = ownerKeys(sql, next.sourceId.value)
                    assertEquals(listOf("PAGE", "RECIPE_HISTORY", "RECIPE_HISTORY", "UNDO"), entries.map { it.first })
                    assertEquals(4L, catalog.source(next.sourceId.value)?.refCount)
                    binding2
                }
            }
            local.assertForeignKeys()
            local.reopen()
            val reopened = local.database.openHelper.readableDatabase
            assertEquals(node, Os.stat(reopened.path).let { it.st_dev to it.st_ino })
            val reader = DefaultImportReceiptRead(reopened)
            for (receipt in listOf(binding, secondBinding)) assertTrue(reader.completed(receipt))
            assertEquals(existingExport.snapshotHash, exportSnapshots(local).load(snapshotId).snapshotHash)
        }
    }

    @Test fun losingTheRoomReceiptRollsBackNewCatalogRowsAndLeavesOwnedPayloadIntact() = runBlocking {
        withPreparedImport { local, baseline, candidate, binding, imported, staged ->
            val sql = local.database.openHelper.writableDatabase
            sql.execSQL("""CREATE TRIGGER alter_test_import_receipt AFTER INSERT ON FileTransaction
                WHEN NEW.transactionId='${binding.operationId}' BEGIN UPDATE FileTransaction SET payload=X'00' WHERE transactionId=NEW.transactionId; END""")
            val failure = runCatching { RoomDefaultLibraryImport(InstrumentationRegistry.getInstrumentation().context, local.database)
                .commit(binding, baseline, candidate, staged, requireCurrent = { check(sql.isOpen) }) }.exceptionOrNull()
            assertTrue(failure is IOException && failure.message.orEmpty().contains("another exact binding"))
            val newBlob = candidate.catalog.originals.single { it.sourceBlobId in candidate.incomingBlobByCandidate }
            assertNull(local.database.catalog().document(imported.documentId.value))
            assertNull(local.database.catalog().page(imported.pageId.value))
            assertNull(local.database.catalog().sourceBlob(newBlob.sourceBlobId))
            assertEquals(0L, receiptCount(sql, binding.operationId))
            assertArrayEquals(byteArrayOf(8, 9, 10), local.files.finalFile(newBlob.sourceBlobId).readBytes())
            assertEquals(1, local.database.exportSnapshots().exportPages(frozenId(sql)).size)
            local.assertForeignKeys()
        }
    }

    @Test fun aRefusedResultAfterTheRoomCommitReopensAsCompletedWithoutRepeatingTheDelta() = runBlocking {
        withPreparedImport { local, baseline, candidate, binding, imported, staged ->
            val context = InstrumentationRegistry.getInstrumentation().context
            val root = local.root.canonicalFile
            val database = local.database
            val sql = database.openHelper.readableDatabase
            val dbNode = Os.stat(sql.path).let { it.st_dev to it.st_ino }
            val requireStore = { check(Os.stat(sql.path).let { it.st_dev to it.st_ino } == dbNode) }
            val (blobId, _) = candidate.incomingBlobByCandidate.entries.single()
            val blob = candidate.catalog.originals.single { it.sourceBlobId == blobId }
            val intent = DefaultLibraryImportIntent(binding, "c".repeat(64),
                mapOf(blobId to LibraryObjectTransfer.ObjectId(blob.byteSha256, blob.byteCount)))
            val journal = LocalLibraryDirectory(root)
            journal.retainDefaultImportCatalog(binding.operationId, staged.toPath(), requireStore)
            journal.beginDefaultImportIntent(binding.operationId, intent.encode(), requireStore)
            val frozen = exportSnapshots(local).load(ExportSnapshotId(frozenId(sql)))
            val receipts = DefaultImportReceiptRead(sql)
            assertFalse(receipts.completed(binding))
            val interrupted = IOException("Synthetic refusal after the committed receipt, before return to the importer")
            val failure = runCatching {
                RoomDefaultLibraryImport(context, database).commit(binding, baseline, candidate, staged) {
                    requireStore()
                    // Refuse only when the owning connection can see the exact receipt outside the writer transaction.
                    if (receipts.completed(binding)) {
                        assertFalse(sql.inTransaction())
                        throw interrupted
                    }
                }
            }.exceptionOrNull()
            assertSame(interrupted, failure)

            local.reopen()
            val reopened = local.database.openHelper.readableDatabase
            val requireReopened = { check(Os.stat(reopened.path).let { it.st_dev to it.st_ino } == dbNode) }
            val history = RoomDefaultImportHistory(reopened, context.filesDir.canonicalFile.toPath(), root)
            assertEquals(DefaultImportStatus.Retained(1, 0, binding.operationId),
                history.discover(binding.issuedAt, requireReopened, binding.operationId))
            assertFalse(RoomDefaultLibraryImport(context, local.database).commit(binding, baseline, candidate,
                File(staged.parentFile, "not-an-input.sqlite"), requireReopened))
            assertEquals(1L, receiptCount(reopened, binding.operationId))
            assertEquals(2, RoomLibrarySavedCatalog(local.database).capture().albums.size)
            assertEquals(imported.pageId.value, local.database.catalog().activePages(imported.documentId.value).single().pageId)
            assertEquals(2, ownerKeys(reopened, imported.sourceId.value).size)
            assertArrayEquals(byteArrayOf(8, 9, 10), local.files.finalFile(blobId).readBytes())
            assertEquals(frozen.snapshotHash, exportSnapshots(local).load(frozen.snapshotId).snapshotHash)
            assertArrayEquals(intent.encode(), File(root, "library-default-import-intents/${binding.operationId}/intent").readBytes())
            assertTrue(Files.isSameFile(staged.toPath(), File(root, "library-default-import-stages/${binding.operationId}/candidate.sqlite").toPath()))
            local.assertForeignKeys()
        }
    }

    @Test fun aReceiptSideEffectCannotChangeTheFinalVerifiedRoomProjection() = runBlocking {
        withPreparedImport { local, baseline, candidate, binding, imported, staged ->
            val sql = local.database.openHelper.writableDatabase
            val old = baseline.albums.single().row
            sql.execSQL("""CREATE TRIGGER alter_test_import_projection AFTER INSERT ON FileTransaction
                WHEN NEW.transactionId='${binding.operationId}' BEGIN
                UPDATE Document SET updatedAt=updatedAt+1 WHERE documentId='${old.documentId}'; END""")
            val failure = runCatching { RoomDefaultLibraryImport(InstrumentationRegistry.getInstrumentation().context, local.database)
                .commit(binding, baseline, candidate, staged, requireCurrent = { check(sql.isOpen) }) }.exceptionOrNull()
            assertTrue(failure is IOException && failure.message.orEmpty().contains("metadata changed"))
            assertEquals(old, local.database.catalog().document(old.documentId))
            assertNull(local.database.catalog().page(imported.pageId.value))
            assertEquals(0L, receiptCount(sql, binding.operationId))
            val newBlob = candidate.incomingBlobByCandidate.keys.single()
            assertArrayEquals(byteArrayOf(8, 9, 10), local.files.finalFile(newBlob).readBytes())
        }
    }

    @Test fun aMismatchedClosedStageCannotCommitAnOtherwiseAdmittedDelta() = runBlocking {
        withPreparedImport { local, baseline, candidate, binding, imported, staged ->
            val different = binding.copy(candidate = binding.candidate.copy(sha256 = "a".repeat(64)))
            val writer = RoomDefaultLibraryImport(InstrumentationRegistry.getInstrumentation().context, local.database)
            val refused = runCatching { writer.commit(different, baseline, candidate, staged,
                requireCurrent = { check(local.database.isOpen) }) }.exceptionOrNull()
            assertTrue(refused is IOException && refused.message.orEmpty().contains("stage changed"))
            assertNull(local.database.catalog().page(imported.pageId.value))
            assertEquals(0L, receiptCount(local.database.openHelper.readableDatabase, binding.operationId))
        }
    }

    @Test fun aTombstonedAlbumIdBlocksAdmissionBeforeAnyNewFileCanBeCopied() = runBlocking {
        withPreparedImport(copyPayload = false) { local, baseline, candidate, binding, imported, staged ->
            val sql = local.database.openHelper.writableDatabase
            val id = imported.documentId.value
            // This private tombstone is deliberately outside the portable active-album projection.
            sql.execSQL("INSERT INTO Document(documentId,title,documentRevision,lifecycle,createdAt,updatedAt,deletedAt) VALUES(?, 'Retired synthetic album',1,'DELETED',1,2,2)",
                arrayOf(id))
            val writer = RoomDefaultLibraryImport(InstrumentationRegistry.getInstrumentation().context, local.database)
            val refused = runCatching { writer.requireFreshFileAdmission(binding, baseline, candidate, staged) { check(sql.isOpen) } }.exceptionOrNull()
            assertTrue(refused is IOException && refused.message.orEmpty().contains("occupied"))
            assertNull(local.database.catalog().page(imported.pageId.value))
            assertEquals(0L, receiptCount(sql, binding.operationId))
            assertFalse(local.files.finalFile(candidate.incomingBlobByCandidate.keys.single()).exists())
            assertFalse(DefaultImportReceiptRead(sql).completed(binding))
        }
    }

    @Test fun aMatchedImportAddsHistoryWithoutReplacingTheLiveScanOrFrozenPage() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.canonicalFile.toPath(), "default-library-match-test-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("local")).use { local ->
                RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("incoming")).use { incoming ->
                    local.sourceDisplayName = "Verified original.png"
                    incoming.sourceDisplayName = "Verified original.png"
                    val retained = local.store.ingest(local.reference, local.reserve().single()) as IngestResult.Committed
                    val received = incoming.store.ingest(incoming.reference, incoming.reserve().single()) as IngestResult.Committed
                    val oldStore = RoomLibrarySavedCatalog(local.database)
                    val snapshots = exportSnapshots(local)
                    val oldRepo = RoomDocumentRepository(RoomMetadataAccess(local.database), RecipeAdmission { _, _ -> null }, snapshots = snapshots)
                    val receivedRepo = RoomDocumentRepository(RoomMetadataAccess(incoming.database), RecipeAdmission { _, _ -> null })
                    val frozen = oldRepo.freezeExport(local.document, retained.documentRevision, ExportSettings(ExportFormat.PNG,
                        listOf(PageOutputSettings(retained.pageId, OutputSpec(PixelSize(3, 2), RenderPurpose.EXPORT))), null, null, emptyList()))
                    assertTrue(receivedRepo.rotatePage(received.pageId, 1, 1) is DocumentMutationResult.Applied)
                    val before = oldStore.capture()
                    val oldAlbum = before.albums.single()
                    val oldPage = oldAlbum.pages.single()
                    val oldBlob = before.originals.single()
                    val activeStore = local.database.openHelper.readableDatabase
                    val owners = ownerKeys(activeStore, oldPage.row.sourceId).toSet()
                    val liveOriginal = local.files.finalFile(oldBlob.sourceBlobId)
                    val originalNode = Os.stat(liveOriginal.path).let { it.st_dev to it.st_ino }
                    val activation = LibraryActivation(UUID.randomUUID().toString(), 1)
                    withPreparedStage(local, incoming, activation, root, copyPayload = false) { plan, binding, stage ->
                        assertEquals(1, plan.requiredMatches.size)
                        assertTrue(plan.incomingBlobByCandidate.isEmpty())
                        val writer = RoomDefaultLibraryImport(context, local.database)
                        val guard = { check(activeStore.isOpen) }
                        writer.requireFreshFileAdmission(binding, before, plan, stage, guard)
                        assertTrue(runCatching { writer.commit(binding, before, plan, stage, guard) }.exceptionOrNull() is IOException)
                        val receipts = DefaultImportReceiptRead(activeStore)
                        assertFalse(receipts.completed(binding))
                        assertEquals(1L, local.database.catalog().page(retained.pageId.value)?.currentRecipeRevision)
                        val from = RoomLibrarySavedCatalog(incoming.database).capture().originals
                        val compared = DefaultImportMatchProof.verify(plan, before.originals, from, 4, guard,
                            openDefault = { local.files.finalFile(it).inputStream() },
                            openIncoming = { exact -> incoming.files.finalFile(from.single { it.byteSha256 == exact.sha256 }.sourceBlobId).inputStream() })
                        assertTrue(writer.commit(binding, before, plan, stage, compared, guard))
                        assertTrue(receipts.completed(binding))
                    }
                    val after = oldStore.capture()
                    val album = after.albums.single()
                    val page = album.pages.single()
                    assertEquals(oldAlbum.row.documentId, album.row.documentId)
                    assertEquals(oldPage.row.pageId, page.row.pageId)
                    assertEquals(oldPage.row.sourceId, page.row.sourceId)
                    assertEquals(3L, page.row.currentRecipeRevision)
                    assertEquals(listOf(1L to null, 2L to null, 3L to 2L), page.revisions.map { it.recipeRevision to it.parentRevision })
                    assertArrayEquals(oldPage.revisions.single().canonicalRecipe, page.revisions.first().canonicalRecipe)
                    assertEquals("Verified original.png", page.filename)
                    assertEquals(1, album.undo.size)
                    assertEquals(originalNode, Os.stat(liveOriginal.path).let { it.st_dev to it.st_ino })
                    assertArrayEquals(local.bytes, liveOriginal.readBytes())
                    val updatedOwners = ownerKeys(activeStore, oldPage.row.sourceId).toSet()
                    assertTrue(updatedOwners.containsAll(owners))
                    assertEquals(setOf("RECIPE_HISTORY", "UNDO"), (updatedOwners - owners).map { it.first }.toSet())
                    assertEquals(3, (updatedOwners - owners).size)
                    assertEquals(updatedOwners.size.toLong(), after.sources.single().refCount)
                    assertEquals(frozen.snapshotHash, snapshots.load(frozen.snapshotId).snapshotHash)
                    assertEquals(1L, snapshots.load(frozen.snapshotId).pages.single().recipeRevision)
                    local.assertForeignKeys()
                }
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Owned matched Default Import test scratch was not retired" }
        }
    }

    @Test fun aNewConfirmationForTheSameBackupMatchesTheExistingScanWithoutCopyingAnotherOriginal() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.canonicalFile.toPath(), "default-library-repeat-test-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("local")).use { local ->
                RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("incoming")).use { incoming ->
                    local.sourceDisplayName = "Cover.png"
                    incoming.sourceDisplayName = "cover.png"
                    val live = local.store.ingest(local.reference, local.reserve().single()) as IngestResult.Committed
                    val from = incoming.store.ingest(incoming.reference, incoming.reserve().single()) as IngestResult.Committed
                    val source = RoomLibrarySavedCatalog(incoming.database).capture()
                    val sourceOriginal = incoming.files.finalFile(source.originals.single().sourceBlobId)
                    val sourceBytes = sourceOriginal.readBytes()
                    val select = LibraryActivation(UUID.randomUUID().toString(), 1)
                    val stageWriter = RoomLibraryCatalogStage(context)
                    val sourceStage = File(root, "backup.sqlite")
                    val schema = stageWriter.write(source, sourceStage)
                    val marker = LibraryGeneration(UUID.randomUUID().toString(), UUID.randomUUID().toString(), null, schema,
                        fingerprintClosedLibraryCatalog(sourceStage) {})
                    val liveCatalog = RoomLibrarySavedCatalog(local.database)
                    val sql = local.database.openHelper.readableDatabase
                    val writer = RoomDefaultLibraryImport(context, local.database)
                    val initial = liveCatalog.capture()
                    val originalId = initial.originals.single().sourceBlobId
                    val original = local.files.finalFile(originalId)
                    val originalNode = Os.stat(original.path).let { it.st_dev to it.st_ino }
                    val guard = { check(sql.isOpen) }
                    val operations = List(2) { UUID.randomUUID().toString() }
                    for ((index, operation) in operations.withIndex()) {
                        val before = liveCatalog.capture()
                        val candidate = LibraryCatalogMerge.plan(operation, before, source)
                        assertTrue(candidate.incomingBlobByCandidate.isEmpty())
                        assertEquals(1, candidate.requiredMatches.size)
                        val stage = File(root, "candidate-$index.sqlite")
                        stageWriter.write(candidate.catalog, stage)
                        val binding = DefaultLibraryImportBinding(operation, select, marker, fingerprintClosedLibraryCatalog(stage, guard))
                        val proof = DefaultImportMatchProof.verify(candidate, before.originals, source.originals, 4, guard,
                            openDefault = { local.files.finalFile(it).inputStream() },
                            openIncoming = { id ->
                                assertEquals(LibraryObjectTransfer.ObjectId(source.originals.single().byteSha256, sourceBytes.size.toLong()), id)
                                sourceOriginal.inputStream()
                            })
                        writer.requireFreshFileAdmission(binding, before, candidate, stage, guard)
                        assertTrue(writer.commit(binding, before, candidate, stage, proof, guard))
                        assertEquals(1L, receiptCount(sql, operation))
                        val after = liveCatalog.capture()
                        val page = after.albums.single().pages.single()
                        val revision = index + 2L
                        assertEquals(live.documentId.value, after.albums.single().row.documentId)
                        assertEquals(live.pageId.value, page.row.pageId)
                        assertEquals(live.sourceId.value, page.row.sourceId)
                        assertEquals("Cover.png", page.filename)
                        assertEquals(revision, page.row.currentRecipeRevision)
                        assertEquals((1L..revision).toList(), page.revisions.map { it.recipeRevision })
                        assertEquals(originalId, after.originals.single().sourceBlobId)
                        assertEquals(originalNode, Os.stat(original.path).let { it.st_dev to it.st_ino })
                        assertArrayEquals(sourceBytes, original.readBytes())
                    }
                    assertEquals(operations.toSet(), DefaultImportReceiptRead(sql).retainedReceiptIds(3, guard).toSet())
                    assertEquals(from.pageId.value, RoomLibrarySavedCatalog(incoming.database).capture().albums.single().pages.single().row.pageId)
                    assertEquals(marker.catalog, fingerprintClosedLibraryCatalog(sourceStage, guard))
                    assertArrayEquals(sourceBytes, sourceOriginal.readBytes())
                    local.assertForeignKeys()
                }
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Owned repeat-import scratch was not retired" }
        }
    }

    @Test fun anIdenticalMatchedRecipeKeepsPendingOcrEligibleByRefusingBeforeFileAdmission() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.canonicalFile.toPath(), "default-library-ocr-hold-test-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("local")).use { local ->
                RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("incoming")).use { incoming ->
                    local.sourceDisplayName = "Cover.png"
                    incoming.sourceDisplayName = "cover.png"
                    val saved = local.store.ingest(local.reference, local.reserve().single()) as IngestResult.Committed
                    check(incoming.store.ingest(incoming.reference, incoming.reserve().single()) is IngestResult.Committed)
                    val commands = RoomMetadataAccess(local.database)
                    val page = RoomEditablePages(commands, local.database.catalog()).load(local.document, saved.pageId)
                    val config = OcrConfiguration("fixture-ocr", 1, OcrLayout.SPARSE_TEXT,
                        OcrLanguagePacks(listOf(OcrLanguagePack("eng", "e".repeat(64)))))
                    val queued = RoomOcrQueue(local.database).enqueue(page, config, rerun = false)
                    val work = RoomOcrCurrentWork(local.database)
                    val pending = commands.transaction { checkNotNull(work.readInTransaction(saved.pageId)) }
                    val baseline = RoomLibrarySavedCatalog(local.database).capture()
                    val sql = local.database.openHelper.readableDatabase
                    val owners = ownerKeys(sql, page.sourceId.value)
                    assertTrue(("JOB" to queued.value) in owners)
                    withPreparedStage(local, incoming, LibraryActivation(UUID.randomUUID().toString(), 1), root, copyPayload = false) { plan, binding, stage ->
                        assertEquals(1, plan.requiredMatches.size)
                        val writer = RoomDefaultLibraryImport(context, local.database)
                        val refused = runCatching { writer.requireFreshFileAdmission(binding, baseline, plan, stage) { check(sql.isOpen) } }.exceptionOrNull()
                        assertTrue(refused is IOException && refused.message.orEmpty().contains("pending text recognition"))
                        assertEquals(0L, receiptCount(sql, binding.operationId))
                        assertFalse(File(local.root, "library-default-import-intents").exists())
                        assertFalse(File(local.root, "library-default-import-stages").exists())
                    }
                    val after = commands.transaction { checkNotNull(work.readInTransaction(saved.pageId)) }
                    assertEquals(queued.value, after.job.jobId)
                    assertEquals("PENDING", after.job.state)
                    assertEquals(pending.intent, after.intent)
                    assertEquals(owners, ownerKeys(sql, page.sourceId.value))
                }
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Owned pending OCR test scratch was not retired" }
        }
    }

    @Test fun aMatchedIncomingOcrResultSurpassesTheLiveRerunAndPreservesItsJobAndPin() = runBlocking {
        exerciseMatchedOcr()
    }

    @Test fun aReceiptCannotReplaceTheVerifiedIndexTextWhileKeepingTheVerbatimResult() = runBlocking {
        exerciseMatchedOcr("UPDATE OcrResult SET indexedText='unrelated' WHERE pageId=?")
    }

    @Test fun aReceiptCannotReassignAnEarlierOcrJobPinWithoutChangingItsCount() = runBlocking {
        exerciseMatchedOcr("UPDATE SourceReference SET ownerId='10000000-0000-4000-8000-000000000088' WHERE ownerType='JOB' AND ownerId=?")
    }

    @Test fun aReceiptCannotChangeTheAuthenticatedOcrPointerExtent() = runBlocking {
        exerciseMatchedOcr("UPDATE OcrPageWork SET inputBytes=inputBytes+1 WHERE pageId=?")
    }

    @Test fun aSelfConsistentOcrPredecessorMustStillNameTheActualRetainedSourceBinding() = runBlocking {
        exerciseMatchedOcr(wrongPredecessor = true)
    }

    @Test fun aPreparedOcrReplacementRefusesAnExactPointerChangeAtBothWriterBoundaries() = runBlocking {
        exerciseMatchedOcr(pointerDrift = true)
    }

    private suspend fun exerciseMatchedOcr(receiptChange: String? = null, wrongPredecessor: Boolean = false,
        pointerDrift: Boolean = false,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.canonicalFile.toPath(), "default-library-ocr-update-test-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("local")).use { local ->
                RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("incoming")).use { incoming ->
                    local.sourceDisplayName = "Cover.png"
                    incoming.sourceDisplayName = "cover.png"
                    val retained = local.store.ingest(local.reference, local.reserve().single()) as IngestResult.Committed
                    val received = incoming.store.ingest(incoming.reference, incoming.reserve().single()) as IngestResult.Committed
                    val localAccess = RoomMetadataAccess(local.database)
                    val incomingAccess = RoomMetadataAccess(incoming.database)
                    val incomingRepo = RoomDocumentRepository(incomingAccess, RecipeAdmission { _, _ -> null })
                    assertTrue(incomingRepo.rotatePage(received.pageId, 1, 1) is DocumentMutationResult.Applied)
                    val current = RoomEditablePages(localAccess, local.database.catalog()).load(local.document, retained.pageId)
                    val next = RoomEditablePages(incomingAccess, incoming.database.catalog()).load(incoming.document, received.pageId)
                    val config = OcrConfiguration("fixture-ocr", 1, OcrLayout.SPARSE_TEXT,
                        OcrLanguagePacks(listOf(OcrLanguagePack("eng", "e".repeat(64)))))
                    val resultText = "  incoming cafe\u0301\r\n"
                    val localProducer = JobId(UUID.randomUUID().toString())
                    val incomingProducer = JobId(UUID.randomUUID().toString())
                    val localIntent = OcrJobInput(local.document, OcrInput(retained.pageId.value, 1, retained.sourcePixelHash),
                        retained.sourceId, current.recipeHash, 11, config)
                    val incomingIntent = OcrJobInput(incoming.document, OcrInput(received.pageId.value, 2, received.sourcePixelHash),
                        received.sourceId, next.recipeHash, 1, config)
                    localAccess.transaction {
                        RoomLibrarySavedOcr(local.database).restoreInTransaction(LibrarySavedOcr(localProducer, localIntent, OcrText("old token"), 1, 11, 12))
                    }
                    incomingAccess.transaction {
                        RoomLibrarySavedOcr(incoming.database).restoreInTransaction(LibrarySavedOcr(incomingProducer, incomingIntent, OcrText(resultText), 1, 13, 14))
                    }
                    val pending = RoomOcrQueue(local.database).enqueue(current, config, rerun = true)
                    val live = RoomOcrCurrentWork(local.database)
                    val oldWork = localAccess.transaction { checkNotNull(live.readInTransaction(retained.pageId)) }
                    assertEquals(12L, oldWork.intent.generation)
                    assertEquals(pending.value, oldWork.job.jobId)
                    assertEquals(localProducer, oldWork.resultJobId)
                    val sql = local.database.openHelper.readableDatabase
                    fun swapCurrent(expected: RoomOcrCurrentWork.Current, next: RoomOcrCurrentWork.Current) {
                        assertEquals(1, local.database.ocrPageWork().replaceCurrent(retained.pageId.value,
                            expected.job.jobId, expected.intent.generation, expected.intent.digest, expected.job.input.size,
                            next.job.jobId, next.intent.generation, next.intent.digest, next.job.input.size))
                    }
                    val later = if (pointerDrift) {
                        // Seed both legitimate pending rows and pins before taking the baseline; the actual stimulus changes only the pointer.
                        val queued = RoomOcrQueue(local.database).enqueue(current, config, rerun = true)
                        localAccess.transaction {
                            val nextWork = checkNotNull(live.readInTransaction(retained.pageId))
                            assertEquals(queued.value, nextWork.job.jobId)
                            assertEquals(13L, nextWork.intent.generation)
                            assertEquals(localProducer, nextWork.resultJobId)
                            swapCurrent(nextWork, oldWork)
                            nextWork
                        }
                    } else null
                    val oldOwners = ownerKeys(sql, retained.sourceId.value)
                    val baseline = RoomLibrarySavedCatalog(local.database).capture()
                    val source = RoomLibrarySavedCatalog(incoming.database).capture()
                    val writer = RoomDefaultLibraryImport(context, local.database)
                    if (wrongPredecessor) {
                        val input = oldWork.intent.input
                        val other = "a".repeat(64).takeUnless { it == input.sourcePixelSha256 } ?: "b".repeat(64)
                        val forged = oldWork.intent.copy(input = input.copy(sourcePixelSha256 = other))
                        localAccess.transaction {
                            sql.execSQL("UPDATE Job SET input=?, canonicalInputSha256=?, idempotenceKey=? WHERE jobId=?",
                                arrayOf<Any>(forged.encode(), forged.digest, forged.key, pending.value))
                            sql.execSQL("UPDATE OcrPageWork SET inputSha256=?, inputBytes=? WHERE pageId=?",
                                arrayOf<Any>(forged.digest, forged.encode().size, retained.pageId.value))
                            assertEquals(forged, live.readStoredInTransaction(retained.pageId)?.intent)
                        }
                        val plan = LibraryCatalogMerge.plan(UUID.randomUUID().toString(), baseline, source)
                        val failure = runCatching { writer.prepareOcr(baseline, plan) }.exceptionOrNull()
                        assertTrue(failure is IOException && failure.message.orEmpty().contains("retained OCR source or recipe"))
                        assertFalse(File(root, "candidate.sqlite").exists())
                        return
                    }
                    val activation = LibraryActivation(UUID.randomUUID().toString(), 1)
                    lateinit var review: DefaultImportOcrReview
                    withPreparedStage(local, incoming, activation, root, copyPayload = false, prepare = { plan ->
                        writer.prepareOcr(baseline, plan).also { review = it }.candidate
                    }) { candidate, binding, stage ->
                        val intended = checkNotNull(candidate.catalog.albums.single().pages.single().savedOcr)
                        assertEquals(13L, intended.intent.generation)
                        assertEquals(3L, intended.intent.input.recipeRevision)
                        val guard = { check(sql.isOpen) }
                        val exact = DefaultImportMatchProof.verify(candidate, baseline.originals, source.originals, 4, guard,
                            openDefault = { local.files.finalFile(it).inputStream() },
                            openIncoming = { incoming.files.finalFile(source.originals.single().sourceBlobId).inputStream() })
                        writer.requireFreshFileAdmission(binding, baseline, candidate, stage, review, guard)
                        if (later != null) {
                            localAccess.transaction { swapCurrent(oldWork, later) }
                            val drifted = RoomLibrarySavedCatalog(local.database).capture()
                            assertEquals(baseline.sources, drifted.sources)
                            assertEquals(baseline.originals, drifted.originals)
                            assertEquals(oldOwners, ownerKeys(sql, retained.sourceId.value))
                            suspend fun requireRefusal(block: suspend () -> Unit) {
                                val failure = runCatching { block() }.exceptionOrNull()
                                assertTrue(failure is IOException && failure.message == "The current private OCR work changed")
                            }
                            requireRefusal { writer.requireFreshFileAdmission(binding, baseline, candidate, stage, review, guard) }
                            requireRefusal { writer.commit(binding, baseline, candidate, stage, exact, review, guard) }
                            assertEquals(0L, receiptCount(sql, binding.operationId))
                            assertNull(local.database.jobLeases().job(intended.producerId.value))
                            val unchanged = localAccess.transaction { checkNotNull(live.readInTransaction(retained.pageId)) }
                            assertEquals(later.job.jobId, unchanged.job.jobId)
                            assertEquals(later.intent, unchanged.intent)
                            assertEquals(localProducer, unchanged.resultJobId)
                            return@withPreparedStage
                        }
                        if (receiptChange != null) {
                            val changesPin = receiptChange.startsWith("UPDATE SourceReference")
                            val id = if (changesPin) pending.value else retained.pageId.value
                            val update = receiptChange.replace("?", "'$id'")
                            sql.execSQL("""CREATE TRIGGER alter_test_matched_ocr AFTER INSERT ON FileTransaction
                                WHEN NEW.transactionId='${binding.operationId}' BEGIN $update; END""")
                            val failure = runCatching { writer.commit(binding, baseline, candidate, stage, exact, review, guard) }
                                .exceptionOrNull()
                            if (changesPin) assertTrue(failure is IOException && failure.message.orEmpty().contains("retained OCR job or pin"))
                            else assertTrue(failure is RepositoryFailure && failure.error.safeMessageKey == "library_saved_ocr_invalid")
                            assertEquals(0L, receiptCount(sql, binding.operationId))
                            val unchanged = localAccess.transaction { checkNotNull(live.readInTransaction(retained.pageId)) }
                            assertEquals(oldWork.intent, unchanged.intent)
                            assertEquals(oldWork.resultJobId, unchanged.resultJobId)
                            return@withPreparedStage
                        }
                        assertTrue(writer.commit(binding, baseline, candidate, stage, exact, review, guard))
                        val after = localAccess.transaction { checkNotNull(live.readInTransaction(retained.pageId)) }
                        assertEquals(intended.intent, after.intent)
                        assertEquals(intended.producerId, after.resultJobId)
                        assertEquals(intended.producerId.value, after.job.jobId)
                        assertTrue(DefaultImportReceiptRead(sql).completed(binding))
                    }
                    val captured = checkNotNull(RoomLibrarySavedCatalog(local.database).capture().albums.single().pages.single().savedOcr)
                    val committed = receiptChange == null && !pointerDrift
                    assertEquals(if (committed) resultText else "old token", captured.text.value)
                    val old = checkNotNull(local.database.jobLeases().job(pending.value))
                    assertArrayEquals(oldWork.job.input, old.input)
                    assertEquals(oldWork.job, old.copy(input = oldWork.job.input))
                    assertTrue(ownerKeys(sql, retained.sourceId.value).containsAll(oldOwners))
                    assertTrue(local.database.jobLeases().job(localProducer.value) != null)
                    fun hits(token: String) = sql.query("SELECT count(*) FROM OcrResultFts WHERE OcrResultFts MATCH ?", arrayOf(token)).use {
                        check(it.moveToFirst())
                        it.getInt(0)
                    }
                    assertEquals(if (committed) 1 else 0, hits("incoming"))
                    assertEquals(if (committed) 0 else 1, hits("old"))
                    local.assertForeignKeys()
                }
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Owned matched Default OCR test scratch was not retired" }
        }
    }

    private suspend fun withPreparedImport(
        copyPayload: Boolean = true,
        exercise: suspend (RoomSourceIngestIntegrationTest.Fixture, RoomLibrarySavedCatalog.Snapshot,
            LibraryCatalogMerge.Candidate, DefaultLibraryImportBinding, IngestResult.Committed, File) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.canonicalFile.toPath(), "default-library-import-test-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = root.childDirectory("local")).use { local ->
                RoomSourceIngestIntegrationTest.Fixture(bytes = byteArrayOf(8, 9, 10), ownedRoot = root.childDirectory("incoming")).use { incoming ->
                    assertTrue(File(checkNotNull(local.database.openHelper.readableDatabase.path)).canonicalFile.toPath().startsWith(root.toPath()))
                    assertTrue(File(checkNotNull(incoming.database.openHelper.readableDatabase.path)).canonicalFile.toPath().startsWith(root.toPath()))
                    val saved = local.store.ingest(local.reference, local.reserve().single()) as IngestResult.Committed
                    val new = incoming.store.ingest(incoming.reference, incoming.reserve().single()) as IngestResult.Committed
                    val localRepo = RoomDocumentRepository(RoomMetadataAccess(local.database), RecipeAdmission { _, _ -> null }, snapshots = exportSnapshots(local))
                    val incomingRepo = RoomDocumentRepository(RoomMetadataAccess(incoming.database), RecipeAdmission { _, _ -> null })
                    assertTrue(localRepo.rotatePage(saved.pageId, 1, 1) is DocumentMutationResult.Applied)
                    assertTrue(incomingRepo.renameDocument(incoming.document, new.documentRevision, "Imported synthetic album") is DocumentMutationResult.Applied)
                    val baseline = RoomLibrarySavedCatalog(local.database).capture()
                    localRepo.freezeExport(local.document, baseline.albums.single().row.documentRevision, ExportSettings(ExportFormat.PNG,
                        listOf(PageOutputSettings(saved.pageId, OutputSpec(PixelSize(2, 3), RenderPurpose.EXPORT))), null, null, emptyList()))
                    withPreparedStage(local, incoming, LibraryActivation(UUID.randomUUID().toString(), 1), root, copyPayload) { plan, binding, candidate ->
                        exercise(local, RoomLibrarySavedCatalog(local.database).capture(), plan, binding, new, candidate)
                    }
                }
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Owned Default Import test scratch was not retired" }
        }
    }

    private suspend fun <T> withPreparedStage(local: RoomSourceIngestIntegrationTest.Fixture, incoming: RoomSourceIngestIntegrationTest.Fixture,
        activation: LibraryActivation, stageRoot: File, copyPayload: Boolean = true,
        prepare: suspend (LibraryCatalogMerge.Candidate) -> LibraryCatalogMerge.Candidate = { it },
        exercise: suspend (LibraryCatalogMerge.Candidate, DefaultLibraryImportBinding, File) -> T,
    ): T {
        val received = RoomLibrarySavedCatalog(incoming.database).capture()
        val operation = UUID.randomUUID().toString()
        val plan = prepare(LibraryCatalogMerge.plan(operation, RoomLibrarySavedCatalog(local.database).capture(), received))
        val stage = RoomLibraryCatalogStage(InstrumentationRegistry.getInstrumentation().context)
        val sourceCatalog = File(stageRoot, "incoming.sqlite")
        val schema = stage.write(received, sourceCatalog)
        val generation = LibraryGeneration(UUID.randomUUID().toString(), UUID.randomUUID().toString(), null, schema,
            fingerprintClosedLibraryCatalog(sourceCatalog) {})
        val candidateCatalog = File(stageRoot, "candidate.sqlite")
        stage.write(plan.catalog, candidateCatalog)
        val binding = DefaultLibraryImportBinding(operation, activation, generation, fingerprintClosedLibraryCatalog(candidateCatalog) {})
        if (copyPayload) {
            val (target, input) = plan.incomingBlobByCandidate.entries.single()
            // Supply the exclusive pre-copied payload, not an open provider stream or a path from the imported catalog.
            val targetFile = local.files.finalFile(target)
            assertTrue(targetFile.parentFile!!.mkdir())
            Files.copy(incoming.files.finalFile(input).toPath(), targetFile.toPath())
        }
        return exercise(plan, binding, candidateCatalog)
    }

    private fun File.childDirectory(name: String): File = File(this, name).apply { check(mkdir()) }

    private fun exportSnapshots(fixture: RoomSourceIngestIntegrationTest.Fixture) =
        RoomExportSnapshots(fixture.database, FileExportSourceProof(fixture.files), ExportAdmission { null },
            "fixture-renderer-v1", "rgb8-v1", "fixture-reference", "binary64")

    private fun ownerKeys(sql: androidx.sqlite.db.SupportSQLiteDatabase, sourceId: String): List<Pair<String, String>> =
        sql.query("SELECT ownerType,ownerId FROM SourceReference WHERE sourceId=? ORDER BY ownerType,ownerId", arrayOf(sourceId))
            .use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1)) } }

    private fun frozenId(sql: androidx.sqlite.db.SupportSQLiteDatabase): String =
        sql.query("SELECT snapshotId FROM ExportSnapshot").use {
            check(it.moveToFirst())
            it.getString(0).also { _ -> check(!it.moveToNext()) }
        }

    private fun receiptCount(sql: androidx.sqlite.db.SupportSQLiteDatabase, operationId: String): Long =
        sql.query("SELECT count(*) FROM FileTransaction WHERE transactionId=?", arrayOf(operationId)).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
}
