package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.data.library.DefaultLibraryImportBinding
import app.pristinepage.data.library.DefaultLibraryImportIntent
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryTreeRead
import app.pristinepage.data.library.DefaultFolderImportPreview
import app.pristinepage.data.library.DefaultImportObservation
import app.pristinepage.data.library.DefaultImportReceiptRead
import app.pristinepage.data.library.DefaultImportStatus
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryCatalogMerge
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.RoomDefaultImportHistory
import app.pristinepage.data.library.RoomDefaultFolderImport
import app.pristinepage.data.library.RoomDefaultLibraryImport
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.ExportFormat
import app.pristinepage.data.model.ExportSnapshotId
import app.pristinepage.data.model.ExportSettings
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.PageOutputSettings
import app.pristinepage.data.repository.ExportAdmission
import app.pristinepage.data.repository.FileExportSourceProof
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.RoomDocumentRepository
import app.pristinepage.data.repository.RoomExportSnapshots
import app.pristinepage.data.repository.RoomMetadataAccess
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
        exercise: suspend (LibraryCatalogMerge.Candidate, DefaultLibraryImportBinding, File) -> T,
    ): T {
        val received = RoomLibrarySavedCatalog(incoming.database).capture()
        val operation = UUID.randomUUID().toString()
        val plan = LibraryCatalogMerge.plan(operation, RoomLibrarySavedCatalog(local.database).capture(), received)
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
