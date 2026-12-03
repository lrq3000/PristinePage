package app.pristinepage.data

import android.database.Cursor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrLanguagePack
import app.pristinepage.core.ocr.OcrLanguagePacks
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.ocr.OcrText
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.data.db.ALBUM_FACTS
import app.pristinepage.data.db.OcrResultRow
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.files.DerivedFiles
import app.pristinepage.data.files.DerivedFileTarget
import app.pristinepage.data.files.DerivedKind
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
            val database = f.database
            val queue = RoomOcrQueue(database)
            val configuration = OcrConfiguration("fixture-ocr", 1, OcrLayout.AUTOMATIC,
                OcrLanguagePacks(listOf(OcrLanguagePack("eng", "d".repeat(64)))))
            val owners = LeaseOwnerLiveness { LeaseOwnerState.ALIVE }
            val attempts = RoomOcrAttempts(database, owners, leaseClock = { 0L })
            val publisher = RoomOcrResults(database, owners, leaseClock = { 0L })
            val owner = UUID.randomUUID().toString()
            suspend fun start(rerun: Boolean): Pair<RoomOcrAttempts.Request, JobLease> {
                val job = queue.enqueue(editable, configuration, rerun)
                val intent = metadata.transaction { checkNotNull(RoomOcrCurrentWork(database).readInTransaction(editable.pageId)).intent }
                val request = RoomOcrAttempts.Request(job, intent)
                assertTrue(attempts.admit(request))
                return request to (attempts.start(request, owner, 500) as AcquireLeaseResult.Granted).lease
            }
            val text = OcrText("PristineSynthetic")
            val (initial, initialLease) = start(rerun = false)
            publisher.publish(initial, initialLease, text)
            val savedResult = OcrResultRow.fromRecognition(initial.binding.input, configuration, text)
            val results = database.ocrResults()
            val terms = checkNotNull(OcrSearchTerms.create("PristineSynthetic"))
            assertEquals(listOf(editable.pageId.value), results.matchPages(terms, null, 2).map { it.pageId })

            val (late, lateLease) = start(rerun = true)
            val running = repo.prepareDocumentDeletion(f.document, 1)
            assertTrue(running.footprint.blocked)
            assertTrue(repo.deleteDocument(f.document, 1, running.confirmationId) is DocumentMutationResult.Rejected)
            assertNull(repo.readDocumentDeletion(f.document, running.confirmationId))
            // Replace the current pointer while the admitted predecessor still owns its lease.
            val current = queue.enqueue(editable, configuration, rerun = true)
            val before = checkNotNull(database.jobLeases().job(late.jobId.value))
            assertEquals("RUNNING", before.state)
            assertEquals(owner, before.leaseOwner)
            val review = repo.prepareDocumentDeletion(f.document, 1)
            assertEquals(2, review.footprint.unresolvedWork)
            assertFalse(review.footprint.blocked)
            assertTrue(repo.deleteDocument(f.document, 1, review.confirmationId) is DocumentMutationResult.Applied)
            val failure = runCatching { publisher.publish(late, lateLease, OcrText("Late recognition")) }.exceptionOrNull() as RepositoryFailure
            assertEquals("ocr_job_no_longer_current", failure.error.safeMessageKey)
            val retained = checkNotNull(database.jobLeases().job(late.jobId.value))
            assertArrayEquals(before.input, retained.input)
            assertEquals(before, retained.copy(input = before.input))
            for (job in listOf(initial.jobId, late.jobId, current)) {
                assertTrue(database.ocrPageWork().hasExactJobPin(job.value, editable.sourceId.value))
            }
            assertTrue(results.matchesResult(savedResult))
            assertTrue(results.matchPages(terms, null, 2).isEmpty())
            f.assertForeignKeys()
        }
    }

    @Test fun theRealPublisherRefusesAnOtherwiseAdmittedLeaseOnceItsAlbumIsInactive() = runBlocking {
        fixture { f ->
            val database = f.database
            val metadata = RoomMetadataAccess(database)
            val page = RoomEditablePages(metadata, database.catalog()).load(f.document, f.pages.first())
            val configuration = OcrConfiguration("fixture-ocr", 1, OcrLayout.AUTOMATIC,
                OcrLanguagePacks(listOf(OcrLanguagePack("eng", "d".repeat(64)))))
            val owners = LeaseOwnerLiveness { LeaseOwnerState.ALIVE }
            val attempts = RoomOcrAttempts(database, owners, leaseClock = { 0L })
            val publisher = RoomOcrResults(database, owners, leaseClock = { 0L })
            val job = RoomOcrQueue(database).enqueue(page, configuration, rerun = false)
            val intent = metadata.transaction { checkNotNull(RoomOcrCurrentWork(database).readInTransaction(page.pageId)).intent }
            val request = RoomOcrAttempts.Request(job, intent)
            assertTrue(attempts.admit(request))
            val lease = (attempts.start(request, UUID.randomUUID().toString(), 500) as AcquireLeaseResult.Granted).lease
            // Deletion itself refuses a running claim. Set just the lifecycle in this isolated fixture to exercise the publisher's independent last check.
            database.openHelper.writableDatabase.execSQL("UPDATE Document SET lifecycle='TOMBSTONED',deletedAt=1 WHERE documentId=?",
                arrayOf<Any>(f.document.value))
            val failure = runCatching { publisher.publish(request, lease, OcrText("Late recognition")) }.exceptionOrNull() as RepositoryFailure
            assertEquals("ocr_job_no_longer_current", failure.error.safeMessageKey)
            assertNull(database.ocrResults().libraryResultRevision(page.pageId.value))
            assertEquals("RUNNING", database.jobLeases().job(job.value)?.state)
            assertTrue(database.ocrPageWork().hasExactJobPin(job.value, page.sourceId.value))
        }
    }

    @Test fun populatedNativeTextExportJoinSeeksNewOwnersAndStillFindsLegacyOwners() = runBlocking {
        fixture { f ->
            val sql = f.database.openHelper.writableDatabase
            RoomMetadataAccess(f.database).transaction {
                val job = UUID.randomUUID().toString()
                val key = "ocr-page-v2/${f.pages.first().value}/1"
                val input = "pristinepage-ocr-page-v2\u0000${f.document.value}\u0000".toByteArray()
                sql.execSQL("""INSERT INTO Job VALUES (?, 'PAGE_OCR', ?, ?, NULL, NULL, ?, 'SUCCEEDED',
                    1,NULL,NULL,1,NULL,NULL,0,0)""", arrayOf<Any>(job, key, "d".repeat(64), input))
                repeat(192) { n ->
                    val transaction = UUID.randomUUID().toString()
                    val artifact = UUID.randomUUID().toString()
                    val owner = if (n == 0) artifact else "ocr:$job/$artifact"
                    val payload = listOf("pristinepage-ocr-text-export-v1", transaction, artifact, job,
                        "d".repeat(64), "e".repeat(64), "21").joinToString("\u0000").toByteArray()
                    sql.execSQL("""INSERT INTO FileTransaction VALUES (?, 'OCR_TEXT', ?, 'COMMITTED',
                        NULL,NULL,NULL,NULL,NULL,?,1,NULL,0)""", arrayOf<Any>(transaction, owner, payload))
                }
            }
            sql.query(ALBUM_FACTS, arrayOf<Any>(f.document.value)).use { rows ->
                var exports = 0
                while (rows.moveToNext()) if (rows.getString(0) == "TEXT_EXPORT") {
                    assertEquals("COMMITTED", rows.getString(2))
                    exports++
                }
                assertEquals(192, exports)
            }
            sql.query("EXPLAIN QUERY PLAN $ALBUM_FACTS", arrayOf<Any>(f.document.value)).use { rows ->
                val plan = buildList { while (rows.moveToNext()) add(rows.getString(3)) }
                assertTrue(plan.joinToString("\n"), plan.any { it.contains("SEARCH") && it.contains("modern") &&
                    it.contains("kind=? AND ownerId>? AND ownerId<?") })
            }
        }
    }

    @Test fun unrelatedJournalsAndAssetPinsCannotExhaustTheDiscardReview() = runBlocking {
        fixture { f ->
            val repo = repository(f)
            val other = repo.createDocument("Unrelated catalog history")
            val sql = f.database.openHelper.writableDatabase
            RoomMetadataAccess(f.database).transaction {
                repeat(2049) { n ->
                    sql.execSQL("""INSERT INTO FileTransaction VALUES (?, 'FUTURE_OPERATION', ?, 'INTENT',
                        NULL,NULL,NULL,NULL,NULL,x'01',?,NULL,0)""", arrayOf<Any>(UUID.randomUUID().toString(), other.value, n + 1))
                    sql.execSQL("INSERT INTO AssetPin VALUES ('DOCUMENT', ?, ?, 'fixture', x'01')",
                        arrayOf<Any>(other.value, n.toString(16).padStart(64, '0')))
                }
            }
            val review = repo.prepareDocumentDeletion(f.document, 1)
            assertTrue(repo.deleteDocument(f.document, 1, review.confirmationId) is DocumentMutationResult.Applied)
            val failure = runCatching { repo.prepareDocumentDeletion(other, 1) }.exceptionOrNull() as RepositoryFailure
            assertEquals(OperationErrorCode.RESOURCE_LIMIT, failure.error.code)
            f.assertForeignKeys()
        }
    }

    @Test fun committedLegacyTextExportIsRetainedWithoutBlockingAlbumDeletion() = runBlocking {
        checkCommittedTextExportDeletion(modern = false)
    }

    @Test fun committedModernTextExportIsRetainedWithoutBlockingAlbumDeletion() = runBlocking {
        checkCommittedTextExportDeletion(modern = true)
    }

    @Test fun modernTextExportWithAnUndecodableCountCannotSpendAnIntactReview() = runBlocking {
        checkCommittedTextExportDeletion(modern = true, damagedCount = "2x")
    }

    @Test fun modernTextExportWithAContradictoryCountCannotSpendAnIntactReview() = runBlocking {
        checkCommittedTextExportDeletion(modern = true, damagedCount = "20")
    }

    @Test fun legacyTextExportWithAnUndecodableCountCannotSpendAnIntactReview() = runBlocking {
        checkCommittedTextExportDeletion(modern = false, damagedCount = "2x")
    }

    @Test fun legacyTextExportWithAContradictoryCountCannotSpendAnIntactReview() = runBlocking {
        checkCommittedTextExportDeletion(modern = false, damagedCount = "20")
    }

    @Test fun modernTextExportWithAContradictoryOwnerBlocksOldAndFreshDeletionReviews() = runBlocking {
        checkCommittedTextExportDeletion(modern = true, wrongProducer = true)
    }

    private suspend fun checkCommittedTextExportDeletion(modern: Boolean, damagedCount: String? = null, wrongProducer: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().context
        val owned = Files.createTempDirectory(context.cacheDir.toPath(), "room-delete-text-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = owned).use { f ->
                val child = f.reserve().single()
                val committed = f.store.ingest(f.reference, child) as IngestResult.Committed
                val revision = committed.documentRevision
                val db = f.database
                val sql = db.openHelper.writableDatabase
                val metadata = RoomMetadataAccess(db, activation)
                val repo = RoomDocumentRepository(metadata, RecipeAdmission { _, _ -> null })
                val page = RoomEditablePages(metadata, db.catalog()).load(f.document, committed.pageId)
                val configuration = OcrConfiguration("fixture-ocr", 1, OcrLayout.AUTOMATIC,
                    OcrLanguagePacks(listOf(OcrLanguagePack("eng", "d".repeat(64)))))
                val job = RoomOcrQueue(db).enqueue(page, configuration, rerun = false)
                val binding = metadata.transaction { checkNotNull(RoomOcrCurrentWork(db).readInTransaction(page.pageId)).intent }
                val text = "Synthetic text export"
                publishText(db, job, binding, text)
                assertEquals("SUCCEEDED", db.jobLeases().job(job.value)?.state)

                val bytes = text.encodeToByteArray()
                val transaction = TransactionId(UUID.randomUUID().toString())
                val artifact = ArtifactId(UUID.randomUUID().toString())
                val intent = OcrTextExportIntent(transaction, artifact, job, binding.digest, ExportAssemblyInput.digest(bytes), bytes.size.toLong())
                val payload = intent.encode()
                val owner = if (modern) intent.journalOwner else artifact.value
                val files = DerivedFiles(f.root)
                val staged = files.stage(transaction.value, DerivedFileTarget(DerivedKind.OCR_TEXT, artifact.value),
                    intent.byteCount, { it.write(bytes) })
                val sealed = files.seal(staged, payload)
                val final = files.move(sealed)
                sql.execSQL("""INSERT INTO FileTransaction VALUES (?, 'OCR_TEXT', ?, 'COMMITTED', ?, ?, ?, ?, ?, ?, 1, NULL, 7)""",
                    arrayOf<Any>(transaction.value, owner, "staging/${transaction.value}/derived.part",
                        "ocr-text-exports/${artifact.value}/text.bin", sealed.sealSha256, intent.textSha256, intent.byteCount, payload))
                val original = f.files.finalFile(checkNotNull(db.catalog().source(committed.sourceId.value)).sourceBlobId)
                fun rows(query: String): List<List<Any?>> = sql.query(query).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add((0 until cursor.columnCount).map { column ->
                            if (cursor.getType(column) == Cursor.FIELD_TYPE_BLOB) cursor.getBlob(column).toList()
                            else cursor.getString(column)
                        })
                    }
                }
                val retainedQueries = listOf("SELECT * FROM Page", "SELECT * FROM Source", "SELECT * FROM SourceBlob",
                    "SELECT * FROM RecipeRevision", "SELECT * FROM SourceReference ORDER BY ownerType, ownerId",
                    "SELECT * FROM FileTransaction WHERE kind='OCR_TEXT'")
                val before = retainedQueries.map(::rows)
                assertArrayEquals(f.bytes, original.readBytes())
                assertArrayEquals(bytes, final.readBytes())

                val review = repo.prepareDocumentDeletion(f.document, revision)
                assertEquals(1, review.footprint.privateExports)
                assertEquals(0, review.footprint.unresolvedWork)
                assertFalse(review.footprint.blocked)
                if (damagedCount != null || wrongProducer) {
                    if (wrongProducer) {
                        val missing = UUID.randomUUID().toString()
                        assertNull(db.jobLeases().job(missing))
                        val receiptFields = "SELECT payload, expectedByteSha256, expectedByteCount, updatedAt FROM FileTransaction WHERE kind='OCR_TEXT'"
                        val intact = rows(receiptFields)
                        sql.execSQL("UPDATE FileTransaction SET ownerId=? WHERE transactionId=?",
                            arrayOf<Any>("ocr:$missing/${artifact.value}", transaction.value))
                        assertEquals(intact, rows(receiptFields))
                    } else {
                        assertEquals(21L, intent.byteCount)
                        val damaged = payload.copyOfRange(0, payload.size - 2) + checkNotNull(damagedCount).encodeToByteArray()
                        sql.execSQL("UPDATE FileTransaction SET payload=? WHERE transactionId=?", arrayOf<Any>(damaged, transaction.value))
                    }
                    val afterDamage = retainedQueries.map(::rows)
                    assertEquals(before.dropLast(1), afterDamage.dropLast(1))
                    assertEquals(listOf(listOf("21", "7")), rows(
                        "SELECT expectedByteCount, updatedAt FROM FileTransaction WHERE kind='OCR_TEXT'"))

                    assertEquals(DocumentMutationResult.Conflict(revision), repo.deleteDocument(f.document, revision, review.confirmationId))
                    val blocked = repo.prepareDocumentDeletion(f.document, revision)
                    assertEquals(0, blocked.footprint.privateExports)
                    assertTrue(blocked.footprint.unresolvedWork > 0)
                    assertTrue(blocked.footprint.blocked)
                    val refused = repo.deleteDocument(f.document, revision, blocked.confirmationId) as DocumentMutationResult.Rejected
                    assertEquals("album_delete_work_unresolved", refused.error.safeMessageKey)
                    assertEquals(listOf(listOf("ACTIVE", revision.toString(), null)),
                        rows("SELECT lifecycle, documentRevision, deletedAt FROM Document"))
                    assertEquals(listOf(listOf("0")), rows("SELECT COUNT(*) FROM Confirmation WHERE action='DELETE_DOCUMENT'"))
                    assertEquals(listOf(listOf("0")), rows("SELECT COUNT(*) FROM FileTransaction WHERE kind='DELETE_DOCUMENT'"))
                    assertEquals(afterDamage, retainedQueries.map(::rows))
                    assertArrayEquals(f.bytes, original.readBytes())
                    assertArrayEquals(bytes, final.readBytes())
                    f.assertForeignKeys()
                    return@use
                }
                // A journal update without a document revision change still invalidates the displayed review.
                sql.execSQL("UPDATE FileTransaction SET updatedAt=8 WHERE transactionId=?", arrayOf<Any>(transaction.value))
                assertEquals(DocumentMutationResult.Conflict(revision), repo.deleteDocument(f.document, revision, review.confirmationId))
                sql.execSQL("UPDATE FileTransaction SET updatedAt=7 WHERE transactionId=?", arrayOf<Any>(transaction.value))
                val fresh = repo.prepareDocumentDeletion(f.document, revision)
                val applied = repo.deleteDocument(f.document, revision, fresh.confirmationId) as DocumentMutationResult.Applied
                assertEquals(revision + 1, applied.documentRevision)
                assertEquals(listOf(committed.pageId), applied.affectedPageIds)
                assertEquals(fresh.footprint, repo.readDocumentDeletion(f.document, fresh.confirmationId)?.footprint)
                assertTrue(repo.deleteDocument(f.document, revision, fresh.confirmationId) is DocumentMutationResult.Rejected)
                assertEquals(listOf(listOf("TOMBSTONED")), rows("SELECT lifecycle FROM Document"))
                assertEquals(listOf(listOf("1")), rows("SELECT COUNT(*) FROM Confirmation WHERE action='DELETE_DOCUMENT'"))
                assertEquals(before, retainedQueries.map(::rows))
                assertArrayEquals(f.bytes, original.readBytes())
                assertArrayEquals(bytes, final.readBytes())
                f.assertForeignKeys()
            }
        } finally {
            check(owned.deleteRecursively() && !owned.exists())
        }
    }

    @Test fun pendingProducerCannotAuthorizeACommittedTextExportAtDeletionReview() = runBlocking {
        assertContradictoryTextExportBlocksDeletion(modern = true)
    }

    @Test fun anAlbumOwnedLegacyTextExportWithADamagedTagBlocksDeletion() = runBlocking {
        assertContradictoryTextExportBlocksDeletion(modern = false)
    }

    private suspend fun assertContradictoryTextExportBlocksDeletion(modern: Boolean) = fixture { f ->
        val database = f.database
        val metadata = RoomMetadataAccess(database)
        val page = RoomEditablePages(metadata, database.catalog()).load(f.document, f.pages.first())
        val configuration = OcrConfiguration("fixture-ocr", 1, OcrLayout.AUTOMATIC,
            OcrLanguagePacks(listOf(OcrLanguagePack("eng", "d".repeat(64)))))
        val job = RoomOcrQueue(database).enqueue(page, configuration, rerun = false)
        val binding = metadata.transaction { checkNotNull(RoomOcrCurrentWork(database).readInTransaction(page.pageId)).intent }
        val bytes = "Synthetic text export".encodeToByteArray()
        if (!modern) publishText(database, job, binding, bytes.decodeToString())
        val transaction = TransactionId(UUID.randomUUID().toString())
        val artifact = ArtifactId(UUID.randomUUID().toString())
        val intent = OcrTextExportIntent(transaction, artifact, job, binding.digest, ExportAssemblyInput.digest(bytes), bytes.size.toLong())
        val payload = intent.encode()
        if (!modern) payload[0] = 'x'.code.toByte()
        val sql = database.openHelper.writableDatabase
        sql.execSQL("""INSERT INTO FileTransaction VALUES (?, 'OCR_TEXT', ?, 'COMMITTED', ?, ?, ?, ?, ?, ?, 1, NULL, 0)""",
            arrayOf<Any>(transaction.value, if (modern) intent.journalOwner else artifact.value,
                "staging/${transaction.value}/derived.part", "ocr-text-exports/${artifact.value}/text.bin",
                "e".repeat(64), intent.textSha256, intent.byteCount, payload))
        val repo = repository(f)
        val before = f.metadataState()
        val review = repo.prepareDocumentDeletion(f.document, 1)
        assertEquals(0, review.footprint.privateExports)
        assertTrue(review.footprint.blocked)
        val rejected = repo.deleteDocument(f.document, 1, review.confirmationId) as DocumentMutationResult.Rejected
        assertEquals("album_delete_work_unresolved", rejected.error.safeMessageKey)
        assertEquals(before, f.metadataState())
        assertNull(repo.readDocumentDeletion(f.document, review.confirmationId))
        sql.query("SELECT payload FROM FileTransaction WHERE transactionId=?", arrayOf<Any>(transaction.value)).use {
            assertTrue(it.moveToFirst())
            assertArrayEquals(payload, it.getBlob(0))
        }
        f.assertForeignKeys()
    }

    private suspend fun publishText(database: PristineDatabase, job: JobId, binding: OcrJobInput, text: String) {
        val owners = LeaseOwnerLiveness { LeaseOwnerState.ALIVE }
        val attempts = RoomOcrAttempts(database, owners, leaseClock = { 0L })
        val request = RoomOcrAttempts.Request(job, binding)
        assertTrue(attempts.admit(request))
        val lease = (attempts.start(request, UUID.randomUUID().toString(), 500) as AcquireLeaseResult.Granted).lease
        RoomOcrResults(database, owners, leaseClock = { 0L }).publish(request, lease, OcrText(text))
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

    @Test fun lateUndoClosureFailureRollsBackTombstoneConsumptionAndMetadata() = runBlocking {
        fixture { f ->
            val repo = repository(f)
            val revision = (repo.duplicatePage(f.pages.first(), 1) as DocumentMutationResult.Applied).documentRevision
            val review = repo.prepareDocumentDeletion(f.document, revision)
            val sql = f.database.openHelper.writableDatabase
            sql.execSQL("""CREATE TRIGGER refuse_undo_closure AFTER UPDATE ON UndoEntry
                WHEN NEW.state='EXPIRED' BEGIN SELECT RAISE(ABORT, 'fixture'); END""")
            val before = f.metadataState()
            assertTrue(repo.deleteDocument(f.document, revision, review.confirmationId) is DocumentMutationResult.Rejected)
            assertEquals(before, f.metadataState())
            assertNull(repo.readDocumentDeletion(f.document, review.confirmationId))
            sql.execSQL("DROP TRIGGER refuse_undo_closure")
            assertTrue(repo.deleteDocument(f.document, revision, review.confirmationId) is DocumentMutationResult.Applied)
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
