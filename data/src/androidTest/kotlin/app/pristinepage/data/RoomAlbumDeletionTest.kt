package app.pristinepage.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.data.db.OcrResultRow
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.*
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomAlbumDeletionTest {
    private val activation = LibraryActivation(UUID.randomUUID().toString(), 1)

    @Test fun exactConfirmationTombstonesOnceAndCannotReopenAfterRoomRecreation() = runBlocking {
        fixture { f ->
            val repo = repository(f)
            val other = repo.createDocument("Unrelated album")
            val duplicate = repo.duplicatePage(f.pages.first(), 1) as DocumentMutationResult.Applied
            val review = repo.prepareDocumentDeletion(f.document, duplicate.documentRevision)
            assertEquals("Synthetic Room fixture", review.title)
            assertEquals(3, review.pageCount)
            assertTrue(review.footprint.originalsRetained)
            assertTrue(repo.deleteDocument(other, 1, review.confirmationId) is DocumentMutationResult.Rejected)
            assertTrue(repository(f, activation.copy(number = 2)).deleteDocument(f.document, 2, review.confirmationId) is DocumentMutationResult.Rejected)
            val deleted = repo.deleteDocument(f.document, 2, review.confirmationId) as DocumentMutationResult.Applied
            assertEquals(3L, deleted.documentRevision)
            assertNull(deleted.undoId)
            assertTrue(repo.undoDocumentEdit(checkNotNull(duplicate.undoId), 3) is DocumentMutationResult.Rejected)
            f.reopen()
            val reopened = repository(f)
            assertEquals(3L, reopened.readDocumentDeletion(f.document, review.confirmationId)?.documentRevision)
            assertEquals(3L, reopened.readDocumentDeletion(f.document)?.documentRevision)
            assertTrue(reopened.deleteDocument(f.document, 2, review.confirmationId) is DocumentMutationResult.Rejected)
            val catalog = RoomDocumentCatalog(RoomMetadataAccess(f.database), f.database.catalog())
            assertEquals(listOf(other), catalog.list(null, 50).map { it.documentId })
            assertTrue(runCatching { catalog.load(f.document) }.exceptionOrNull() is RepositoryFailure)
            f.assertForeignKeys()
        }
    }

    @Test fun staleExpiredAndWrongActionNeverConsumeTheTokenOrHideTheAlbum() = runBlocking {
        fixture { f ->
            var elapsed = 0L
            val repo = repository(f, elapsed = { elapsed })
            val review = repo.prepareDocumentDeletion(f.document, 1)
            val wrongAction = ConfirmationId(UUID.randomUUID().toString())
            f.database.openHelper.writableDatabase.execSQL("INSERT INTO Confirmation VALUES (?, ?, 1, 'EXPORT', 2, 999999, NULL)",
                arrayOf<Any>(wrongAction.value, f.document.value))
            assertTrue(repo.deleteDocument(f.document, 1, wrongAction) is DocumentMutationResult.Rejected)
            assertTrue(repo.renameDocument(f.document, 1, "Changed album") is DocumentMutationResult.Applied)
            assertEquals(DocumentMutationResult.Conflict(2), repo.deleteDocument(f.document, 1, review.confirmationId))
            val next = repo.prepareDocumentDeletion(f.document, 2)
            elapsed = 600_000L
            assertTrue(repo.deleteDocument(f.document, 2, next.confirmationId) is DocumentMutationResult.Rejected)
            assertNull(repo.readDocumentDeletion(f.document, next.confirmationId))
        }
    }

    @Test fun cancelBeforeWriteLeavesAlbumAndCancellationAfterCommitCanReadTheReceipt() = runBlocking {
        fixture { f ->
            lateinit var owner: Job
            var cancelAtAdmission = false
            val repo = repository(f, elapsed = { if (cancelAtAdmission) owner.cancel(); 0L })
            val review = repo.prepareDocumentDeletion(f.document, 1)
            owner = launch(start = CoroutineStart.LAZY) { repo.deleteDocument(f.document, 1, review.confirmationId) }
            cancelAtAdmission = true
            owner.join()
            assertTrue(owner.isCancelled)
            assertNull(repo.readDocumentDeletion(f.document, review.confirmationId))
            assertEquals(1L, f.database.catalog().document(f.document.value)?.documentRevision)

            val resume = LinkedBlockingQueue<Runnable>()
            val gate = Any()
            var released = false
            val caller = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (synchronized(gate) { if (released) true else { check(resume.offer(block)); false } }) block.run()
                }
            }
            cancelAtAdmission = false
            // Hold the return to the caller, while the actual transaction runs and releases the Room writer.
            owner = launch(caller, start = CoroutineStart.UNDISPATCHED) {
                repo.deleteDocument(f.document, 1, review.confirmationId)
                error("Canceled caller received an Applied result")
            }
            var delivery: Runnable? = null
            try {
                delivery = checkNotNull(resume.poll(10, TimeUnit.SECONDS))
                assertEquals(2L, repo.readDocumentDeletion(f.document, review.confirmationId)?.documentRevision)
            } finally {
                owner.cancel()
                synchronized(gate) { released = true }
                (delivery ?: resume.poll())?.run()
            }
            owner.join()
            f.reopen()
            assertEquals(2L, repository(f).readDocumentDeletion(f.document)?.documentRevision)
        }
    }

    @Test fun uncoveredPinAndUnsettledImportRefuseWhileChangedShareNeedsFreshReview() = runBlocking {
        fixture { f ->
            val repo = repository(f)
            val sql = f.database.openHelper.writableDatabase
            val unknown = UUID.randomUUID().toString()
            sql.execSQL("INSERT INTO SourceReference VALUES ('UNKNOWN', ?, ?, 0)", arrayOf<Any>(unknown, f.source))
            sql.execSQL("UPDATE Source SET refCount=refCount+1 WHERE sourceId=?", arrayOf<Any>(f.source))
            assertEquals(OperationErrorCode.INTEGRITY_FAILED,
                (runCatching { repo.prepareDocumentDeletion(f.document, 1) }.exceptionOrNull() as RepositoryFailure).error.code)
            sql.execSQL("DELETE FROM SourceReference WHERE ownerType='UNKNOWN' AND ownerId=?", arrayOf<Any>(unknown))
            sql.execSQL("UPDATE Source SET refCount=refCount-1 WHERE sourceId=?", arrayOf<Any>(f.source))
            val sessions = RoomImportSessions(f.database)
            val batch = sessions.beginImport(f.document, 1, null)
            val pending = repo.prepareDocumentDeletion(f.document, 1)
            assertTrue(pending.footprint.blocked)
            assertTrue(repo.deleteDocument(f.document, 1, pending.confirmationId) is DocumentMutationResult.Rejected)
            sessions.cancelBatch(batch.parentId)

            val beforeShare = repo.prepareDocumentDeletion(f.document, 1)
            val snapshot = UUID.randomUUID().toString()
            val artifact = UUID.randomUUID().toString()
            val share = UUID.randomUUID().toString()
            sql.execSQL("INSERT INTO ExportSnapshot VALUES (?, ?, 1, ?, x'01', 'PRIVATE_READY', 0, ?)",
                arrayOf<Any>(snapshot, f.document.value, "e".repeat(64), Long.MAX_VALUE))
            sql.execSQL("INSERT INTO ExportArtifact VALUES (?, ?, 0, 'image/jpeg', ?, ?, 5, 1, 'VERIFIED', 'READY', 0)",
                arrayOf<Any>(artifact, snapshot, "exports/$snapshot/$artifact.bin", "f".repeat(64)))
            sql.execSQL("INSERT INTO ShareLease VALUES (?, ?, ?, 'ACTIVE', 0, ?, NULL)",
                arrayOf<Any>(share, artifact, "shared-exports/$share/scan.jpg", Long.MAX_VALUE))
            assertEquals(DocumentMutationResult.Conflict(1), repo.deleteDocument(f.document, 1, beforeShare.confirmationId))
            val fresh = repo.prepareDocumentDeletion(f.document, 1)
            assertEquals(1, fresh.footprint.activeShares)
            assertEquals(1, fresh.footprint.privateExports)
            assertTrue(repo.deleteDocument(f.document, 1, fresh.confirmationId) is DocumentMutationResult.Applied)
            sql.query("SELECT state FROM ShareLease WHERE shareId=?", arrayOf<Any>(share)).use {
                assertTrue(it.moveToFirst())
                assertEquals("ACTIVE", it.getString(0))
            }
        }
    }

    @Test fun currentOcrWorkCannotPublishAndRetainedFtsTextNoLongerMatches() = runBlocking {
        fixture { f ->
            val repo = repository(f)
            val metadata = RoomMetadataAccess(f.database)
            val editable = RoomEditablePages(metadata, f.database.catalog()).load(f.document, f.pages.first())
            val source = f.database.catalog().source(f.source)!!
            val database = f.database
            val pending = RoomOcrQueue(database).enqueue(editable, OcrConfiguration("fixture-ocr", 1, OcrLayout.AUTOMATIC), rerun = false)
            assertNotNull(pending)
            val results = database.ocrResults()
            val text = "PristineSynthetic"
            assertTrue(results.writeResult(OcrResultRow(0, editable.pageId.value, editable.recipeRevision, source.pixelSha256,
                "fixture-ocr", 1, "AUTOMATIC", text, null)))
            val terms = checkNotNull(OcrSearchTerms.create(text))
            assertEquals(listOf(editable.pageId.value), results.matchPages(terms, null, 2).map { it.pageId })
            fun admitsLiveWrite() = database.ocrPageWork().liveInputMatches(editable.pageId.value, f.document.value,
                source.sourceId, editable.recipeRevision, editable.recipeHash, source.pixelSha256)
            assertTrue(admitsLiveWrite())
            val review = repo.prepareDocumentDeletion(f.document, 1)
            assertEquals(1, review.footprint.unresolvedWork)
            assertFalse(review.footprint.blocked)
            assertTrue(repo.deleteDocument(f.document, 1, review.confirmationId) is DocumentMutationResult.Applied)
            assertFalse(admitsLiveWrite())
            assertTrue(results.hasResult(editable.pageId.value))
            assertTrue(results.matchPages(terms, null, 2).isEmpty())
            f.assertForeignKeys()
        }
    }

    @Test fun frozenExportAndCommittedIngestReplaySurviveWithoutAdmittingANewFreeze() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val owned = Files.createTempDirectory(context.cacheDir.toPath(), "room-delete-frozen-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = owned).use { f ->
                val child = f.reserve().single()
                val committed = f.store.ingest(f.reference, child) as IngestResult.Committed
                val revision = committed.documentRevision
                fun snapshots() = RoomExportSnapshots(f.database, FileExportSourceProof(f.files), ExportAdmission { null },
                    "fixture-renderer-v1", "rgb8-v1", "fixture-reference", "binary64")
                val repo = RoomDocumentRepository(RoomMetadataAccess(f.database, activation), RecipeAdmission { _, _ -> null },
                    snapshots = snapshots())
                val settings = ExportSettings(ExportFormat.PNG, listOf(PageOutputSettings(committed.pageId,
                    OutputSpec(PixelSize(3, 2), RenderPurpose.EXPORT))), null, null, emptyList())
                val beforeFreeze = repo.prepareDocumentDeletion(f.document, revision)
                val frozen = repo.freezeExport(f.document, revision, settings)
                assertEquals(DocumentMutationResult.Conflict(revision), repo.deleteDocument(f.document, revision, beforeFreeze.confirmationId))
                val approved = repo.prepareDocumentDeletion(f.document, revision)
                assertEquals(1, approved.footprint.frozenExports)
                assertTrue(repo.deleteDocument(f.document, revision, approved.confirmationId) is DocumentMutationResult.Applied)
                assertTrue(runCatching { repo.freezeExport(f.document, revision + 1, settings) }.exceptionOrNull() is RepositoryFailure)

                f.reopen()
                val loaded = snapshots().load(frozen.snapshotId)
                assertEquals(frozen.snapshotHash, loaded.snapshotHash)
                assertArrayEquals(f.bytes, f.files.finalFile(loaded.pages.single().sourceBlobId.value).readBytes())
                val providerOpens = f.opened
                assertEquals(committed, f.store.ingest(f.reference, child))
                assertEquals(providerOpens, f.opened)
                f.assertForeignKeys()
            }
        } finally {
            check(owned.deleteRecursively() && !owned.exists())
        }
    }

    @Test fun latePageRetirementFailureRollsBackTombstoneConsumptionAndMetadata() = runBlocking {
        fixture { f ->
            val repo = repository(f)
            val review = repo.prepareDocumentDeletion(f.document, 1)
            val sql = f.database.openHelper.writableDatabase
            sql.execSQL("""CREATE TRIGGER refuse_page_retirement AFTER DELETE ON Page
                BEGIN SELECT RAISE(ABORT, 'fixture'); END""")
            val before = f.metadataState()
            assertTrue(repo.deleteDocument(f.document, 1, review.confirmationId) is DocumentMutationResult.Rejected)
            assertEquals(before, f.metadataState())
            assertNull(repo.readDocumentDeletion(f.document, review.confirmationId))
            sql.execSQL("DROP TRIGGER refuse_page_retirement")
            assertTrue(repo.deleteDocument(f.document, 1, review.confirmationId) is DocumentMutationResult.Applied)
        }
    }

    private fun repository(f: RoomRepositoryIntegrationTest.Fixture, issuedAt: LibraryActivation = activation,
        elapsed: () -> Long = { 0L }) =
        RoomDocumentRepository(RoomMetadataAccess(f.database, issuedAt, elapsed), RecipeAdmission { _, _ -> null })

    private suspend fun fixture(test: suspend (RoomRepositoryIntegrationTest.Fixture) -> Unit) {
        val fixture = RoomRepositoryIntegrationTest.Fixture()
        try {
            fixture.use { test(it) }
        } finally {
            check(fixture.context.deleteDatabase(fixture.name))
            check(!fixture.context.getDatabasePath(fixture.name).exists())
        }
    }
}
