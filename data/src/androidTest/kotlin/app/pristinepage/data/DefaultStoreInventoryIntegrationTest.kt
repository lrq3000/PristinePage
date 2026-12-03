package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.files.AndroidInventoryTopology
import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.InventoryDirectories
import app.pristinepage.data.files.InventoryNamespace
import app.pristinepage.data.files.InventoryPayload
import app.pristinepage.data.files.InventoryTopology
import app.pristinepage.data.files.InventoryTopologyToken
import app.pristinepage.data.files.InspectedSourceForIngest
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.journal.IngestJournalCodec
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.ActiveLibraryFence
import app.pristinepage.data.library.AndroidDefaultSourceScope
import app.pristinepage.data.library.DefaultEmptyMoveSource
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMoveToEmptyIntent
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalActiveLibrarySelection
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.LocalLibrarySettingsBootstrap
import app.pristinepage.data.library.LocalMoveToEmptyAttempts
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.SelectedAtelierDraftStore
import app.pristinepage.data.library.androidPrivateLibraryNode
import app.pristinepage.data.library.defaultMoveSourceRootKey
import app.pristinepage.data.library.withSelectedLibraryWriteLane
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.CommittedIngestStageInspection
import app.pristinepage.data.repository.IngestJobIdentity
import app.pristinepage.data.repository.LocalOperationOwners
import app.pristinepage.data.repository.RoomCommittedIngestStageInspection
import app.pristinepage.data.repository.RoomIngestCompletion
import app.pristinepage.data.repository.RoomIngestLookup
import app.pristinepage.data.repository.RoomIngestPhases
import app.pristinepage.data.repository.RoomIngestPreparation
import app.pristinepage.data.repository.RoomJobLeases
import app.pristinepage.data.repository.RoomSourceStore
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.SourceInput
import app.pristinepage.data.repository.InventoryClassification
import app.pristinepage.data.repository.InventoryOwnerCoverage
import app.pristinepage.data.repository.InventoryOwnerFamily
import app.pristinepage.data.repository.InventoryReason
import app.pristinepage.data.repository.OcrTextExportIntent
import app.pristinepage.data.repository.PrivateImportStore
import app.pristinepage.data.repository.InventoryContinuation
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DefaultStoreInventoryIntegrationTest {
    @Test fun reopeningDefaultKeepsTheAbsentSourceOfARetainedCompletedEmptyMove() = runBlocking(Dispatchers.IO) {
        withIsolatedFixture(moveDatabasePath = true) { _, isolated, privateFiles, activation ->
            val databasePath = isolated.getDatabasePath("pristinepage.db").toPath()
            val storePath = privateFiles.resolve("store")
            // Seed Room and the v1 journal the way the pre-fence writer could, without creating an originals directory.
            RoomLibraryCatalogStage(isolated).write(
                RoomLibrarySavedCatalog.Snapshot(emptyList(), emptyList(), emptyList(), emptyList()), databasePath.toFile())
            assertTrue(Files.notExists(storePath, NOFOLLOW_LINKS))
            val beforeKey = defaultMoveSourceRootKey(isolated, privateFiles)
            val issuer = Selected.Default(ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Default,
                ActiveLibraryFence.Identity(activation.libraryId, activation.number)))
            val operation = id(193)
            val journal = LocalMoveToEmptyAttempts(privateFiles, identity = ::androidPrivateLibraryNode)
            val boot = 17
            withSelectedLibraryWriteLane(privateFiles) { lane ->
                val stage = journal.allocate(operation)
                Files.copy(databasePath, stage.catalog)
                val generation = LibraryGeneration(activation.libraryId, operation, null, 8,
                    ObjectId(digest(Files.readAllBytes(stage.catalog)), Files.size(stage.catalog)))
                val intent = LibraryMoveToEmptyIntent.capture(issuer, beforeKey,
                    LibraryFolderGrantRecord(operation, "content://com.android.externalstorage.documents/tree/primary%3AMove", 3),
                    "b".repeat(64), generation, boot)
                val checkLane = { lane.requireCurrent(privateFiles) }
                stage.recordIntent(intent, checkLane).complete(checkLane)
            }
            val retained = fileFacts(privateFiles.resolve("library-empty-move-v1"))

            openWithoutProvider(isolated).use { upgraded ->
                withSelectedLibraryWriteLane(privateFiles) { lane ->
                    val scope = AndroidDefaultSourceScope(privateFiles).scope
                    scope.exclusive { lease ->
                        fun checkpoint() {
                            lane.requireCurrent(privateFiles)
                            lease.requireExclusive()
                            assertEquals(beforeKey, defaultMoveSourceRootKey(isolated, privateFiles))
                        }
                        checkpoint()
                        val receipt = checkNotNull(journal.pending(issuer, ::checkpoint))
                        assertEquals(LibraryMoveToEmptyIntent.Recovery.Adopt, receipt.recovery(issuer, boot))
                        val source = DefaultEmptyMoveSource(isolated, PrivateImportStore.OcrComposition.from(upgraded).database,
                            storePath.toFile(), scope, upgraded::requireNoUnfinishedLibraryWork)
                        source.requireRootIs(storePath)
                        journal.withCatalog(receipt, ::checkpoint) { source.verify(it, ::checkpoint) }
                        assertEquals(retained, fileFacts(privateFiles.resolve("library-empty-move-v1")))
                        assertTrue(Files.notExists(storePath, NOFOLLOW_LINKS))
                    }
                }
            }
        }
    }

    @Test fun defaultPhotoSelectionAndDeferredRecoveryRefuseExclusiveAndStaleActivation() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, store, sql, activation ->
            val files = fixture.resolve("files").toRealPath()
            val document = store.documents.createDocument("Synthetic admission race")
            val batch = store.imports.beginImport(document, 1, null)
            val snapshot = rows(sql)
            val physical = AndroidDefaultSourceScope(files).scope
            coroutineScope {
                val held = CompletableDeferred<Unit>()
                val advance = CompletableDeferred<Unit>()
                val move = launch {
                    physical.exclusive {
                        held.complete(Unit)
                        advance.await()
                        // Drive a real durable selection change without a provider or a production Move writer.
                        val pointer = LocalActiveLibrarySelection(files.resolve("library-settings").toFile())
                        val before = checkNotNull(pointer.observe())
                        assertEquals(activation.number, before.identity.activation)
                        assertTrue(pointer.replace(before, before.copy(identity = before.identity.copy(activation = activation.number + 1))))
                    }
                }
                held.await()
                try {
                    expect<RepositoryFailure> {
                        store.withDefaultPhotoImport { selections, _ -> selections.prepareSelection(batch.parentId, listOf("fixture:busy")) }
                    }
                    expect<RepositoryFailure> { store.withDefaultRecovery { fail("Recovery entered while Move held exclusive") } }
                    assertEquals(snapshot, rows(sql))
                } finally {
                    advance.complete(Unit)
                }
                move.join()
                expect<RepositoryFailure> {
                    store.withDefaultPhotoImport { selections, _ -> selections.prepareSelection(batch.parentId, listOf("fixture:stale")) }
                }
                expect<RepositoryFailure> { store.withDefaultRecovery { fail("Recovery entered on an obsolete activation") } }
                assertEquals(snapshot, rows(sql))
            }
        }
    }

    @Test fun defaultNativeSourceMarkerCoalescesAndRefusesAnAliasedOrReplacedMarker() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, _, _, _ ->
            val privateFiles = fixture.resolve("files").toRealPath()
            val first = AndroidDefaultSourceScope(privateFiles).scope
            val second = AndroidDefaultSourceScope(privateFiles).scope
            val marker = privateFiles.resolve(AndroidDefaultSourceScope.MARKER)
            first.read { lease ->
                expect<IOException> { second.read(lease) { fail("A different scope accepted the token") } }
                val extra = Files.createLink(marker.resolveSibling("extra-marker-link"), marker)
                try { expect<IOException> { lease.requireCurrent() } } finally { Files.delete(extra) }
                lease.requireCurrent()
                val parked = Files.move(marker, marker.resolveSibling("parked-marker"))
                try {
                    Files.createFile(marker)
                    expect<IOException> { lease.requireCurrent() }
                } finally {
                    Files.deleteIfExists(marker)
                    Files.move(parked, marker)
                }
                lease.requireCurrent()
            }
            second.exclusive { lease -> lease.requireCurrent() }
        }
    }

    @Test fun committedIngestDuplicateIsProvedButRetainedAcrossReopenRecoveryAndReplay() = runBlocking(Dispatchers.IO) {
        withIsolatedFixture { _, isolated, privateFiles, activation ->
            val root = privateFiles.resolve("store")
            val (commit, filesBefore, rowsBefore) = openWithoutProvider(isolated).use { store ->
                val (receipt, intent) = commitOrdinaryIngest(store, root)
                val transaction = intent.transactionId
                val stage = root.resolve("staging/${transaction.value}/original.part")
                val final = root.resolve("sources/${intent.sourceBlobId.value}/original.bin")
                assertArrayEquals(Files.readAllBytes(final), Files.readAllBytes(stage))
                assertFalse(Files.isSameFile(stage, final))
                write(root.resolve("staging/${transaction.value}/capture.part"), byteArrayOf(7))
                write(root.resolve("quarantine/${id(27)}/original.part"), Files.readAllBytes(final))
                val beforeFiles = fileFacts(root)
                val sql = PrivateImportStore.OcrComposition.from(store).database.openHelper.readableDatabase
                val beforeRows = rows(sql)
                assertEquals(CommittedIngestStageInspection.DUPLICATE_REQUIRES_RECLAIM_AUTHORITY,
                    store.inspectCommittedIngestStage(activation, transaction))
                assertEquals(beforeFiles, fileFacts(root))
                assertEquals(beforeRows, rows(sql))
                Triple(receipt to transaction, beforeFiles, beforeRows)
            }
            val (committed, transaction) = commit
            openWithoutProvider(isolated).use { reopened ->
                repeat(2) { pass ->
                    if (pass == 0) reopened.documents.reconcile()
                    else reopened.withDefaultRecovery { reconcile -> reconcile() }
                    assertEquals(CommittedIngestStageInspection.DUPLICATE_REQUIRES_RECLAIM_AUTHORITY,
                        reopened.inspectCommittedIngestStage(activation, transaction))
                }
                assertEquals(committed, reopened.sources.ingestBoundProvider("provider-is-unavailable", committed.sessionId))
                val sql = PrivateImportStore.OcrComposition.from(reopened).database.openHelper.readableDatabase
                assertEquals(rowsBefore, rows(sql))
                assertEquals(filesBefore, fileFacts(root))
                sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            }
        }
    }

    @Test fun stageProofRefusesAnAliasedStageAndAnAtelierOwnedCommit() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, store, sql, activation ->
            val root = fixture.resolve("files/store")
            val (_, intent) = commitOrdinaryIngest(store, root)
            val stage = root.resolve("staging/${intent.transactionId.value}/original.part")
            val otherOwner = Files.createLink(root.resolve("staging/${intent.transactionId.value}/capture.part"), stage)
            val aliased = fileFacts(root)
            assertEquals(CommittedIngestStageInspection.UNPROVEN, store.inspectCommittedIngestStage(activation, intent.transactionId))
            assertEquals(aliased, fileFacts(root))
            Files.delete(otherOwner)
            sql.execSQL("INSERT INTO AtelierDraft(draftId, stagingDocumentId, state, generation, step, createdAt) VALUES(?, ?, 'ACQUIRING', 1, 0, 1)",
                arrayOf(id(99), intent.documentId.value))
            val protected = rows(sql)
            val separated = fileFacts(root)
            assertEquals(CommittedIngestStageInspection.UNPROVEN, store.inspectCommittedIngestStage(activation, intent.transactionId))
            assertEquals(protected, rows(sql))
            assertEquals(separated, fileFacts(root))
        }
    }

    @Test fun stageProofRebindsTheCurrentBatchAndTerminalProducer() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, store, sql, activation ->
            val root = fixture.resolve("files/store")
            val (_, intent) = commitOrdinaryIngest(store, root)
            val sibling = id(95)
            sql.execSQL("""INSERT INTO ImportSession VALUES(?, NULL, 'BATCH', ?, NULL, NULL, NULL, NULL,
                'COMMITTED', ?, NULL, 1, 2, NULL)""", arrayOf(sibling, intent.documentId.value, "0".repeat(64)))
            assertPreservedAfterLateChange(store, sql, root, intent) {
                sql.execSQL("UPDATE ImportSession SET parentSessionId = ? WHERE sessionId = ?", arrayOf(sibling, intent.sessionId.value))
            }
            // Version 8 does not record the historical parent. A new observation can authenticate only this current binding.
            assertEquals(CommittedIngestStageInspection.DUPLICATE_REQUIRES_RECLAIM_AUTHORITY,
                store.inspectCommittedIngestStage(activation, intent.transactionId))
            assertPreservedAfterLateChange(store, sql, root, intent) {
                sql.execSQL("UPDATE Job SET attempt = attempt + 2, leaseGeneration = leaseGeneration + 6 WHERE jobId = ?", arrayOf(intent.jobId.value))
            }
            assertEquals(CommittedIngestStageInspection.DUPLICATE_REQUIRES_RECLAIM_AUTHORITY,
                store.inspectCommittedIngestStage(activation, intent.transactionId))
            assertPreservedAfterLateChange(store, sql, root, intent) {
                sql.execSQL("UPDATE ImportSession SET transactionId = ? WHERE sessionId = ?", arrayOf(id(96), intent.sessionId.value))
            }
            assertEquals(CommittedIngestStageInspection.UNPROVEN, store.inspectCommittedIngestStage(activation, TransactionId(id(96))))
        }
    }

    @Test fun stageProofRefusesChangedReceiptSealAndReadyProjections() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, store, sql, _ ->
            val root = fixture.resolve("files/store")
            val (_, intent) = commitOrdinaryIngest(store, root)
            val tx = intent.transactionId.value
            val payload = sql.query("SELECT payload FROM FileTransaction WHERE transactionId = ?", arrayOf(tx)).use {
                assertTrue(it.moveToFirst())
                it.getBlob(0)
            }
            val commit = IngestJournalCodec.decodeCommit(payload, intent)
            val changed = IngestJournalCodec.encodeCommit(commit.copy(documentRevision = commit.documentRevision + 1))
            assertPreservedAfterLateChange(store, sql, root, intent) {
                sql.execSQL("UPDATE FileTransaction SET payload = ? WHERE transactionId = ?", arrayOf<Any>(changed, tx))
            }
            sql.execSQL("UPDATE FileTransaction SET payload = ? WHERE transactionId = ?", arrayOf<Any>(payload, tx))
            for ((change, restore) in listOf(
                "UPDATE SourceBlob SET sourceCount = 2" to "UPDATE SourceBlob SET sourceCount = 1",
                "UPDATE SourceBlob SET state = 'DELETING'" to "UPDATE SourceBlob SET state = 'READY'",
                "UPDATE SourceCaptureDay SET epochDay = 222" to "UPDATE SourceCaptureDay SET epochDay = 123",
                "UPDATE LibraryScanName SET filename = 'Other.png'" to "UPDATE LibraryScanName SET filename = '${checkNotNull(commit.libraryFilename)}'",
                "UPDATE Job SET state = 'RUNNING'" to "UPDATE Job SET state = 'SUCCEEDED'",
            )) {
                assertPreservedAfterLateChange(store, sql, root, intent) { sql.execSQL(change) }
                sql.execSQL(restore)
            }
            assertPreservedAfterLateChange(store, sql, root, intent) {
                Files.write(root.resolve("staging/$tx/seal.json"), byteArrayOf(21))
            }
        }
    }

    @Test fun payloadDescriptorsRequireOneLinkAtOpenAndReadbackAndRefuseReplacementAtEitherName() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, store, sql, _ ->
            val root = fixture.resolve("files/store")
            val (_, intent) = commitOrdinaryIngest(store, root)
            val payloads = listOf(root.resolve("staging/${intent.transactionId.value}/original.part"),
                root.resolve("sources/${intent.sourceBlobId.value}/original.bin"))
            for (file in payloads) {
                val topology = AndroidInventoryTopology(root.parent)
                val parent = topology.observe(file.parent)
                val key = androidPrivateLibraryNode(file)
                val alias = file.resolveSibling("extra-link")
                val extent = Files.size(file)
                Files.createLink(alias, file)
                expect<IOException> { topology.openSingleLinkFile(file, parent, key, extent).close() }
                Files.delete(alias)
                topology.openSingleLinkFile(file, parent, key, extent).use { held ->
                    Files.createLink(alias, file)
                    expect<IOException> { held.requireCurrent() }
                    Files.delete(alias)
                }
                val parked = file.resolveSibling("parked")
                val before = fileFacts(root).getValue(root.relativize(file).toString())
                assertPreservedAfterLateChange(store, sql, root, intent) {
                    Files.move(file, parked)
                    Files.copy(parked, file)
                }
                val after = fileFacts(root).getValue(root.relativize(file).toString())
                assertEquals(before.digest, after.digest)
                assertEquals(before.extent, after.extent)
                assertEquals(before.links, after.links)
                assertNotEquals(before.inode, after.inode)
                Files.delete(file)
                Files.move(parked, file)
            }
        }
    }

    private fun assertPreservedAfterLateChange(
        store: PrivateImportStore, sql: SupportSQLiteDatabase, root: Path, intent: IngestJournalIntent, change: () -> Unit,
    ) {
        var afterChange: Pair<Map<String, List<List<Any?>>>, Map<String, FileFacts>>? = null
        val topology = AndroidInventoryTopology(root.parent)
        val observed = object : InventoryTopology by topology {
            override fun openSingleLinkFile(path: Path, token: InventoryTopologyToken, key: Any, extent: Long): InventoryPayload {
                val payload = topology.openSingleLinkFile(path, token, key, extent)
                if (path.fileName.toString() != "original.bin") return payload
                val stream = object : FilterInputStream(payload.input) {
                    override fun read(): Int {
                        val read = super.read()
                        if (read == -1) {
                            check(afterChange == null)
                            change()
                            afterChange = rows(sql) to fileFacts(root)
                        }
                        return read
                    }
                }
                return InventoryPayload(stream, payload::requireCurrent)
            }
        }
        val database = PrivateImportStore.OcrComposition.from(store).database
        InventoryDirectories(root, { androidPrivateLibraryNode(it).first }, ::androidPrivateLibraryNode,
            requireSecureStreams = true, androidTopology = observed).use { files ->
            assertEquals(CommittedIngestStageInspection.UNPROVEN, RoomCommittedIngestStageInspection(database, files).inspect(intent.transactionId) {})
        }
        val (expectedRows, expectedFiles) = checkNotNull(afterChange) { "The fixture must reach the post-comparison boundary" }
        assertEquals(expectedRows, rows(sql))
        assertEquals(expectedFiles, fileFacts(root))
    }

    private data class FileFacts(val digest: String, val device: Long, val inode: Long, val extent: Long, val links: Long)

    private fun fileFacts(root: Path): Map<String, FileFacts> = files(root).mapValues { (relative, value) ->
        val stat = Os.lstat(root.resolve(relative).toString())
        FileFacts(value, stat.st_dev, stat.st_ino, stat.st_size, stat.st_nlink)
    }

    private suspend fun openWithoutProvider(context: Context) =
        PrivateImportStore.open(context, { error("No provider reads") }, { _, _ -> error("No inspection") })

    private suspend fun commitOrdinaryIngest(store: PrivateImportStore, root: Path): Pair<IngestResult.Committed, IngestJournalIntent> {
        val database = PrivateImportStore.OcrComposition.from(store).database
        val files = SourceFiles(root.toFile())
        val owners = LocalOperationOwners()
        val completion = RoomIngestCompletion(database, files)
        val lookup = RoomIngestLookup(database)
        val preparation = RoomIngestPreparation(database)
        val document = store.documents.createDocument("Synthetic ordinary album")
        val batch = store.imports.beginImport(document, 1, null)
        val reference = "content://fixture.documents/synthetic-source"
        val item = store.selections.prepareSelection(batch.parentId, listOf(reference)).childIds.single()
        val prepared = preparation.prepare(item, reference)
        val final = files.finalFile(prepared.sourceBlobId.value).toPath()
        // Model the supported already-present final path. The real move retains the real staged inode on this path.
        val inspector = object : SourceInspector {
            override suspend fun inspect(file: File, expectedByteSha256: String): SourceInspection {
                Files.createDirectories(final.parent)
                Files.copy(file.toPath(), final)
                return SourceInspection("image/png", PixelSize(2, 2), PixelSize(2, 2), 1, null, "fixture", "7".repeat(64))
            }

            override suspend fun inspectForIngest(file: File, expectedByteSha256: String) =
                InspectedSourceForIngest(inspect(file, expectedByteSha256), SourceCaptureDate(123))
        }
        val ingress = RoomSourceStore(files, { byteArrayOf(12, 34, 56).inputStream() }, inspector, preparation, lookup,
            completion, completion, RoomIngestPhases(database), RoomJobLeases(database, owners), owners)
        val committed = store.withDefaultSourceRead { ingress.ingestBoundProvider(reference, item) } as IngestResult.Committed
        return committed to checkNotNull(lookup.find(item))
    }

    @Test fun populatedV8InventoryIsBoundedAndLeavesEveryRowAndByteUnchanged() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, store, sql, activation ->
            val root = Files.createDirectories(fixture.resolve("files/store"))
            assertEquals(9, sql.version)
            populate(sql, root)
            val excluded = listOf("files/shared-exports/share", "cache/capture-staging/capture",
                "cache/preview/preview", "cache/album-export-scratch/export", "files/store/ownership/lock",
                "files/store/model-packs/model", "files/library-working-scratch/catalog", "files/backups/backup")
            for (name in excluded) write(fixture.resolve(name), byteArrayOf(91, 87))
            val link = root.resolve("sources/${id(45)}/original.bin")
            Files.createDirectories(link.parent)
            Files.createSymbolicLink(link, fixture.resolve(excluded.first()))
            write(root.resolve("sources/private-name/never-inspected"), byteArrayOf(17))

            val beforeRows = rows(sql)
            val beforeFiles = files(fixture)
            val seen = mutableSetOf<Triple<InventoryNamespace, InventoryClassification, String?>>()
            val reasons = mutableSetOf<InventoryReason>()
            store.withDefaultInventory(activation) { inventory ->
                var continuation: InventoryContinuation? = inventory.start
                var turns = 0
                while (turns++ < 250 && continuation != null) {
                    inventory.read(checkNotNull(continuation), 1) { page ->
                        assertEquals(1, page.workUnits)
                        for (observation in page.observations) {
                            seen += Triple(observation.namespace, observation.classification, observation.id)
                            reasons += observation.reason
                            assertFalse(observation.toString().contains("private-name"))
                        }
                        assertFalse(page.complete)
                        continuation = page.continuation
                        if (continuation == null) {
                            assertEquals(InventoryOwnerCoverage.PARTIAL, page.ownerCoverage[InventoryOwnerFamily.OCR_PRODUCERS])
                            assertEquals(InventoryOwnerCoverage.UNEXAMINED, page.ownerCoverage[InventoryOwnerFamily.OCR_CONSENT])
                            assertEquals(InventoryOwnerCoverage.UNEXAMINED, page.ownerCoverage[InventoryOwnerFamily.MASK_REFERENCES])
                        }
                    }
                }
                assertTrue("A one-unit token must reach every fixed-depth lane", turns < 250)
            }
            fun observed(namespace: InventoryNamespace, classification: InventoryClassification, id: Int? = null) =
                assertTrue("$namespace $classification $id absent from $seen", Triple(namespace, classification, id?.let(::id)) in seen)
            observed(InventoryNamespace.SOURCES, InventoryClassification.RETAINED, 1)
            observed(InventoryNamespace.SOURCES, InventoryClassification.MISSING_OR_MISMATCH, 2)
            observed(InventoryNamespace.SOURCES, InventoryClassification.INTERRUPTED, 3)
            observed(InventoryNamespace.SOURCES, InventoryClassification.UNEXPLAINED, 4)
            observed(InventoryNamespace.SOURCES, InventoryClassification.BLOCKED)
            observed(InventoryNamespace.STAGING, InventoryClassification.KNOWN_RESIDUE, 11)
            observed(InventoryNamespace.STAGING, InventoryClassification.RETAINED, 11)
            observed(InventoryNamespace.RENDERS, InventoryClassification.RETAINED, 21)
            observed(InventoryNamespace.EXPORTS, InventoryClassification.RETAINED, 22)
            observed(InventoryNamespace.OCR_TEXT, InventoryClassification.RETAINED, 23)
            observed(InventoryNamespace.MASKS, InventoryClassification.RETAINED, 24)
            observed(InventoryNamespace.QUARANTINE, InventoryClassification.RETAINED)
            assertTrue(InventoryReason.ENTRY_UNAVAILABLE in reasons)
            assertEquals(beforeRows, rows(sql))
            assertEquals(beforeFiles, files(fixture))
            sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        }
    }

    @Test fun facadeRejectsForeignAndReusedTicketsAndCancellationDoesNotLeaveTheMoveLaneHeld() = runBlocking {
        withFixture { fixture, store, _, activation ->
            store.withDefaultInventory(activation) { first ->
                store.withDefaultInventory(activation) { second ->
                    expect<IllegalStateException> { second.read(first.start, 1) { fail("Foreign ticket was delivered") } }
                }
                first.read(first.start, 1) {}
                expect<IllegalStateException> { first.read(first.start, 1) { fail("A reused ticket was delivered") } }
            }
            coroutineScope {
                val canceled = async {
                    store.withDefaultInventory(activation) { inventory ->
                        coroutineContext.cancel()
                        inventory.read(inventory.start, 1) { fail("The canceled caller received a diagnostic") }
                    }
                }
                expect<CancellationException> { canceled.await() }
            }
            val files = fixture.resolve("files").toRealPath()
            withSelectedLibraryWriteLane(files) { it.requireCurrent(files) }
        }
    }

    @Test fun persistedMoveEvidenceWithholdsTheFacadeResultWithoutChangingTheEvidence() = runBlocking {
        withFixture { fixture, store, _, activation ->
            val move = fixture.resolve("files/library-default-populated-move-v1/${id(94)}")
            write(move.resolve(LocalLibraryDirectory.DefaultPopulatedMoveLeaf.INTENT.nameOnDisk), byteArrayOf(91, 87))
            val before = files(fixture)
            store.withDefaultInventory(activation) { inventory ->
                expect<RepositoryFailure> { inventory.read(inventory.start, 1) { fail("An unresolved Move allowed delivery") } }
            }
            assertEquals(before, files(fixture))
        }
    }

    @Test fun activationChangesBetweenScanAndRecipientResumption() = runBlocking {
        withFixture { fixture, store, _, activation ->
            val files = fixture.resolve("files").toRealPath()
            val pointer = LocalActiveLibrarySelection(files.resolve("library-settings").toFile())
            var dispatches = 0
            val recipient = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    Dispatchers.IO.dispatch(context) {
                        if (++dispatches == 2) {
                            withSelectedLibraryWriteLane(files) {
                                val previous = checkNotNull(pointer.observe())
                                assertTrue(pointer.replace(previous, ActiveLibraryFence.Selection(
                                    ActiveLibraryFence.Location.Default, previous.identity.copy(activation = activation.number + 1))))
                            }
                        }
                        block.run()
                    }
                }
            }
            store.withDefaultInventory(activation) { inventory ->
                withContext(recipient) {
                    expect<RepositoryFailure> { inventory.read(inventory.start, 1) { fail("Obsolete activation was delivered") } }
                }
            }
            assertEquals(2, dispatches)
        }
    }

    @Test fun anUnreadableOwnedMemberIsBlockedThroughTheFacade() = runBlocking {
        withFixture { fixture, store, sql, activation ->
            val root = Files.createDirectories(fixture.resolve("files/store"))
            populate(sql, root)
            val source = root.resolve("sources/${id(1)}/original.bin")
            Os.chmod(source.toString(), 0)
            try {
                assertFalse(Files.isReadable(source))
                store.withDefaultInventory(activation) { inventory ->
                    inventory.read(inventory.start, 1) { result ->
                        assertTrue(result.observations.any {
                            it.id == id(1) && it.reason == InventoryReason.ENTRY_UNAVAILABLE
                        })
                    }
                }
            } finally {
                Os.chmod(source.toString(), 0x180)
            }
        }
    }

    private suspend inline fun <reified T : Throwable> expect(crossinline call: suspend () -> Unit) {
        try {
            call()
        } catch (failure: Throwable) {
            if (failure is T) return
            throw failure
        }
        fail("Expected ${T::class.java.simpleName}")
    }

    @Test fun aCorruptCatalogPageCannotDeleteTheSyntheticOpenDefaultDatabase() = runBlocking(Dispatchers.IO) {
        withFixture { fixture, store, sql, activation ->
            val root = Files.createDirectories(fixture.resolve("files/store"))
            populate(sql, root)
            val database = fixture.resolve("pristinepage.db")
            val page = sql.query("SELECT rootpage FROM sqlite_master WHERE name='Mask'").use {
                assertTrue(it.moveToFirst())
                it.getLong(0)
            }
            assertTrue(page > 1)
            val offset = (page - 1) * sql.pageSize
            sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            sql.query("PRAGMA shrink_memory").use { it.moveToFirst() }
            SQLiteDatabase.releaseMemory()
            RandomAccessFile(database.toFile(), "rw").use { file ->
                assertTrue(offset < file.length())
                file.seek(offset)
                file.write(0) // Invalid SQLite b-tree page type; leave header, schema and other tables intact.
                file.fd.sync()
            }
            val corrupt = Files.readAllBytes(database)
            store.withDefaultInventory(activation) { inventory ->
                inventory.read(inventory.start, 4) { pageResult ->
                    assertTrue(pageResult.observations.any {
                        it.namespace == InventoryNamespace.MASKS && it.reason == InventoryReason.CATALOG_UNAVAILABLE
                    })
                }
            }
            assertTrue("SQLite corruption must not unlink the retained catalog", Files.exists(database, NOFOLLOW_LINKS))
            assertArrayEquals(corrupt, Files.readAllBytes(database))
        }
    }

    @Test fun coldCorruptOpenPreservesTheCatalog() = runBlocking(Dispatchers.IO) {
        withIsolatedFixture { fixture, isolated, _, _ ->
            val database = fixture.resolve("pristinepage.db")
            PrivateImportStore.open(isolated, { error("No provider reads") }, { _, _ -> error("No inspection") }).use { store ->
                assertEquals(9, PrivateImportStore.OcrComposition.from(store).database.openHelper.writableDatabase.version)
            }
            assertTrue(Files.exists(database, NOFOLLOW_LINKS))
            RandomAccessFile(database.toFile(), "rw").use { file ->
                file.seek(0)
                file.write(0) // Destroy the SQLite header so the next open sees a corrupt catalog.
                file.fd.sync()
            }
            val corrupt = Files.readAllBytes(database)
            expect<RepositoryFailure> {
                PrivateImportStore.open(isolated, { error("No provider reads") }, { _, _ -> error("No inspection") })
            }
            assertTrue("A cold corrupt open must retain the catalog", Files.exists(database, NOFOLLOW_LINKS))
            assertArrayEquals(corrupt, Files.readAllBytes(database))
        }
    }

    @Test fun defaultPopulatedV8StoreReopensWithInventory() = runBlocking(Dispatchers.IO) {
        withIsolatedFixture { fixture, isolated, _, activation ->
            val root = Files.createDirectories(fixture.resolve("files/store"))
            var blobs = 0L
            PrivateImportStore.open(isolated, { error("No provider reads") }, { _, _ -> error("No inspection") }).use { store ->
                val sql = PrivateImportStore.OcrComposition.from(store).database.openHelper.writableDatabase
                assertEquals(9, sql.version)
                populate(sql, root)
                blobs = sql.query("SELECT count(*) FROM SourceBlob").use { it.moveToFirst(); it.getLong(0) }
                assertTrue(blobs > 0)
                store.withDefaultInventory(activation) { inventory ->
                    inventory.read(inventory.start, 4) { page -> assertTrue(page.observations.isNotEmpty()) }
                }
            }
            PrivateImportStore.open(isolated, { error("No provider reads") }, { _, _ -> error("No inspection") }).use { store ->
                val sql = PrivateImportStore.OcrComposition.from(store).database.openHelper.writableDatabase
                assertEquals(9, sql.version)
                assertEquals(blobs, sql.query("SELECT count(*) FROM SourceBlob").use { it.moveToFirst(); it.getLong(0) })
                store.withDefaultInventory(activation) { inventory ->
                    inventory.read(inventory.start, 4) { page -> assertTrue(page.observations.isNotEmpty()) }
                }
            }
        }
    }

    @Test fun selectedAtelierCatalogCreatesReopensAndRefusesMissing() = runBlocking(Dispatchers.IO) {
        withIsolatedFixture { fixture, _, _, _ ->
            val selected = Files.createDirectories(fixture.resolve("selected"))
            val selectedContext = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = selected.toFile()
                override fun getDatabasePath(name: String): File = selected.resolve(name).toFile()
            }
            val store = SelectedAtelierDraftStore(selectedContext, SourceInput { error("No provider reads") },
                SourceInspector { _, _ -> error("No inspection") }, RecipeAdmission { _, _ -> null })
            val path = selected.resolve("draft.db")
            val created = store.openRoom(path, create = true)
            try {
                assertEquals(8, created.openHelper.writableDatabase.version)
            } finally {
                created.close()
            }
            val reopened = store.openRoom(path, create = false)
            try {
                assertEquals(8, reopened.openHelper.writableDatabase.version)
            } finally {
                reopened.close()
            }
            Files.delete(path)
            assertThrows(java.io.IOException::class.java) { store.openRoom(path, create = false) }
            assertFalse("A missing existing catalog must not be replaced", Files.exists(path))
        }
    }

    @Test fun fixtureDatabaseAllowsParentAliasButRefusesDifferentCatalogOrLocation() = runBlocking {
        withIsolatedFixture(moveDatabasePath = true) { fixture, isolated, _, _ ->
            val catalog = isolated.getDatabasePath("pristinepage.db").toPath()
            Files.write(catalog, byteArrayOf(21))
            val alias = Files.createSymbolicLink(fixture.resolve("database-parent-alias"), catalog.parent)
            assertFixtureDatabase(catalog, alias.resolve(catalog.fileName))

            val otherDirectory = Files.createDirectory(fixture.resolve("outside-databases"))
            val otherCatalog = Files.copy(catalog, otherDirectory.resolve(catalog.fileName))
            expect<AssertionError> { assertFixtureDatabase(catalog, otherCatalog) }
            Files.delete(otherCatalog)
            Files.createLink(otherCatalog, catalog)
            expect<AssertionError> { assertFixtureDatabase(catalog, otherCatalog) }
        }
    }

    private fun assertFixtureDatabase(expected: Path, opened: Path) {
        // SQLite reports the spelling it was opened with. The app-private directory can have a platform alias on Android.
        assertTrue("Room must report an absolute database path", opened.isAbsolute)
        assertEquals(expected.fileName, opened.fileName)
        assertTrue("Room must open a regular fixture catalog", Files.isRegularFile(opened, NOFOLLOW_LINKS))
        assertTrue("The intended fixture catalog must be a regular file", Files.isRegularFile(expected, NOFOLLOW_LINKS))
        assertTrue("Room must open the catalog inside the fixture database directory", Files.isSameFile(expected.parent, opened.parent))
        assertTrue("Room must open the exact fixture catalog", Files.isSameFile(expected, opened))
    }

    private suspend fun withFixture(block: suspend (Path, PrivateImportStore, SupportSQLiteDatabase, LibraryActivation) -> Unit) {
        withIsolatedFixture { fixture, isolated, _, activation ->
            val fixtureRoot = fixture.toRealPath()
            PrivateImportStore.open(isolated, { error("No provider reads") }, { _, _ -> error("No inspection") }).use { store ->
                val sql = PrivateImportStore.OcrComposition.from(store).database.openHelper.writableDatabase
                assertFixtureDatabase(fixtureRoot.resolve("pristinepage.db"), File(checkNotNull(sql.path)).toPath())
                block(fixtureRoot, store, sql, activation)
            }
        }
    }

    private suspend fun withIsolatedFixture(
        moveDatabasePath: Boolean = false,
        block: suspend (Path, Context, Path, LibraryActivation) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = Files.createTempDirectory(context.cacheDir.toPath(), "default-inventory-")
        try {
            val privateFiles = Files.createDirectory(fixture.resolve("files")).toRealPath()
            val databases = if (moveDatabasePath) Files.createDirectory(fixture.resolve("databases")) else fixture
            val isolated = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = privateFiles.toFile()
                override fun getDatabasePath(name: String): File {
                    check(name == "pristinepage.db")
                    return databases.resolve(name).toFile()
                }
            }
            val settings = LocalLibrarySettingsBootstrap(isolated.filesDir)
            settings.open()
            val identity = checkNotNull(settings.observeExistingDefault())
            withSelectedLibraryWriteLane(privateFiles) { it.requireCurrent(privateFiles) }
            block(fixture, isolated, privateFiles, LibraryActivation(identity.libraryId, identity.activation))
        } finally {
            Files.walk(fixture).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
            }
            assertFalse(Files.exists(fixture, NOFOLLOW_LINKS))
        }
    }

    private fun populate(sql: SupportSQLiteDatabase, root: Path) {
        val source = byteArrayOf(12, 34, 56)
        val originalHash = digest(source)
        val writer = SourceFiles(root.toFile(), DirectorySync { true })
        val committed = intent(1, 11, 51, 61, 71, 81, 89)
        val pending = intent(3, 13, 53, 63, 73, 83, 90)
        val seal = IngestJournalSeal(committed, SourceInspection(
            "image/png", PixelSize(1, 1), PixelSize(1, 1), 1, null, "fixture", "7".repeat(64),
        ), originalHash, 3)
        val staged = writer.stage(id(11), id(1), source.inputStream(), 3)
        val sealed = writer.seal(staged, IngestJournalCodec.encodeSeal(seal))
        write(root.resolve("sources/${id(1)}/original.bin"), source)
        write(root.resolve("sources/${id(3)}/original.bin"), source)
        write(root.resolve("sources/${id(4)}/original.bin"), byteArrayOf(66))
        val pendingStage = writer.stage(id(13), id(3), source.inputStream(), 3)
        val pendingSeal = writer.seal(pendingStage, IngestJournalCodec.encodeSeal(seal.copy(intent = pending)))
        write(root.resolve("staging/${id(13)}/capture.part"), byteArrayOf(9))
        write(root.resolve("renders/${id(21)}/page.bin"), source)
        write(root.resolve("exports/${id(25)}/${id(22)}.bin"), source)
        write(root.resolve("masks/${id(24)}/mask.bin"), source)
        write(root.resolve("quarantine/${id(27)}/unrecognized"), source)
        val ocrInput = "synthetic producer input".encodeToByteArray()
        val ocr = OcrTextExportIntent(TransactionId(id(33)), ArtifactId(id(23)), JobId(id(86)),
            digest(ocrInput), digest(byteArrayOf()), 0)
        val derived = app.pristinepage.data.files.DerivedFiles(root.toFile(), DirectorySync { true })
        val ocrTarget = app.pristinepage.data.files.DerivedFileTarget(app.pristinepage.data.files.DerivedKind.OCR_TEXT, id(23))
        val ocrSeal = derived.seal(derived.stage(id(33), ocrTarget, 0, {}), ocr.encode())
        derived.move(ocrSeal)

        fun exec(statement: String, vararg args: Any) = sql.execSQL(statement, arrayOf(*args))
        fun producer(record: IngestJournalIntent, state: String) {
            val bytes = IngestJournalCodec.encodeIntent(record)
            exec("INSERT INTO Job VALUES(?, 'RECONCILE', ?, ?, NULL, NULL, ?, ?, 1, NULL, NULL, 1, NULL, NULL, 1, 1)",
                record.jobId.value, IngestJobIdentity.key(record), IngestJobIdentity.hash(bytes), bytes, state)
        }
        fun journal(record: IngestJournalIntent, state: String, sealHash: String, payload: ByteArray) {
            exec("INSERT INTO FileTransaction VALUES(?, 'INGEST', ?, ?, ?, ?, ?, ?, 3, ?, 1, NULL, 1)",
                record.transactionId.value, record.sessionId.value, state, "staging/${record.transactionId.value}/original.part",
                "sources/${record.sourceBlobId.value}/original.bin", sealHash, originalHash, payload)
        }
        sql.beginTransaction()
        try {
            exec("INSERT INTO Document VALUES(?, 'synthetic retained album', 2, 'ACTIVE', 1, 1, NULL)", id(89))
            exec("INSERT INTO Document VALUES(?, 'synthetic hidden draft', 2, 'ACTIVE', 1, 1, NULL)", id(90))
            exec("""INSERT INTO AtelierDraft(draftId, stagingDocumentId, state, generation, step, createdAt)
                VALUES(?, ?, 'ACQUIRING', 1, 0, 1)""", id(91), id(90))
            for ((record, state, parent) in listOf(Triple(committed, "COMMITTED", id(84)), Triple(pending, "INGESTING", id(85)))) {
                exec("INSERT INTO ImportSession VALUES(?, NULL, 'BATCH', ?, NULL, NULL, NULL, NULL, 'RESERVED', ?, NULL, 1, 2, NULL)",
                    parent, record.documentId.value, "0".repeat(64))
                exec("INSERT INTO ImportSession VALUES(?, ?, 'ITEM', ?, NULL, 0, ?, NULL, ?, ?, ?, 1, 2, NULL)",
                    record.sessionId.value, parent, record.documentId.value, record.pageId.value, state, "0".repeat(64), record.transactionId.value)
            }
            producer(committed, "SUCCEEDED")
            producer(pending, "RUNNING")
            exec("INSERT INTO Job VALUES(?, 'PAGE_OCR', 'ocr-fixture', ?, NULL, NULL, ?, 'SUCCEEDED', 1, NULL, NULL, 1, NULL, NULL, 1, 1)",
                id(86), ocr.producerInputSha256, ocrInput)
            journal(committed, "COMMITTED", sealed.sealSha256, IngestJournalCodec.encodeCommit(IngestJournalCommit(seal, 2)))
            journal(pending, "MOVED", pendingSeal.sealSha256, IngestJournalCodec.encodeIntent(pending))
            for (blob in listOf(1, 2, 45)) exec("INSERT INTO SourceBlob VALUES(?, ?, 3, 'image/png', 1, 1, ?, 'READY', ?, ?, 1)",
                id(blob), originalHash, "sources/${id(blob)}/original.bin", if (blob == 1) 1 else 0, id(10 + blob))
            exec("INSERT INTO Source VALUES(?, ?, ?, 1, 1, 1, 'fixture', NULL, 1, 'READY', 1)", id(61), id(1), "7".repeat(64))
            exec("INSERT INTO Page VALUES(?, ?, ?, 1, 'REMOVED', NULL, 1, 1)", id(71), id(89), id(61))
            exec("INSERT INTO RecipeRevision VALUES(?, 1, ?, 1, X'01', ?, NULL, 1)", id(71), id(61), "4".repeat(64))
            exec("INSERT INTO UndoEntry VALUES(?, ?, X'01', X'02', 'PAGE_REMOVE', 2, 1, 'EXPIRED')", id(93), id(89))
            exec("INSERT INTO SourceReference VALUES('UNDO', ?, ?, 1)", id(93), id(61))
            exec("INSERT INTO Mask VALUES(?, ?, 'PROTECTION', ?, 1, 1, ?, 1, 1, 'READY')",
                id(24), id(61), originalHash, "masks/${id(24)}/mask.bin")
            exec("INSERT INTO MaskReference VALUES('UNDO', ?, ?, 1)", id(93), id(24))
            exec("INSERT INTO RenderedPage VALUES(?, ?, ?, ?, 1, 'cache-key', X'01', ?, ?, ?, ?, 3, 1, 1, 'OK', 'READY')",
                id(21), id(81), id(61), id(71), originalHash, "renders/${id(21)}/page.bin", originalHash, originalHash)
            exec("INSERT INTO RenderReference VALUES('REVIEW', ?, ?, 1, 1)", id(95), id(21))
            exec("INSERT INTO ExportSnapshot VALUES(?, ?, 1, ?, X'01', 'PRIVATE_READY', 1, 1)", id(25), id(89), originalHash)
            exec("INSERT INTO ExportArtifact VALUES(?, ?, 0, 'image/png', ?, ?, 3, 1, 'VERIFIED', 'READY', 1)",
                id(22), id(25), "exports/${id(25)}/${id(22)}.bin", originalHash)
            exec("INSERT INTO FileTransaction VALUES(?, 'OCR_TEXT', ?, 'COMMITTED', ?, ?, ?, ?, 0, ?, 1, NULL, 1)",
                id(33), id(23), "staging/${id(33)}/derived.part", "ocr-text-exports/${id(23)}/text.bin",
                ocrSeal.sealSha256, ocr.textSha256, ocr.encode())
            exec("INSERT INTO OcrTextPublication VALUES(?, ?, ?, ?, 0, 'EXPIRED', NULL, 1)",
                id(87), id(33), id(23), ocr.textSha256)
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
        }
    }

    private fun intent(blob: Int, transaction: Int, session: Int, source: Int, page: Int, job: Int, document: Int) =
        IngestJournalIntent(TransactionId(id(transaction)), ImportSessionId(id(session)), DocumentId(id(document)),
            PageId(id(page)), SourceBlobId(id(blob)), SourceId(id(source)), JobId(id(job)), 1)

    private fun rows(sql: SupportSQLiteDatabase): Map<String, List<List<Any?>>> {
        val tables = sql.query("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return tables.associateWith { table ->
            check(table.all { it.isLetterOrDigit() || it == '_' })
            sql.query("SELECT * FROM \"$table\" ORDER BY rowid").use { c ->
                buildList {
                    while (c.moveToNext()) add(List(c.columnCount) {
                        when (c.getType(it)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(it)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(it)
                            Cursor.FIELD_TYPE_STRING -> c.getString(it)
                            else -> c.getBlob(it).toList()
                        }
                    })
                }
            }
        }
    }

    private fun files(root: Path): Map<String, String> = Files.walk(root).use { paths ->
        paths.iterator().asSequence().associate { path ->
            root.relativize(path).toString() to when {
                Files.isSymbolicLink(path) -> "link:" + Files.readSymbolicLink(path)
                Files.isDirectory(path, NOFOLLOW_LINKS) -> "directory"
                else -> digest(Files.readAllBytes(path))
            }
        }
    }

    private fun write(path: Path, bytes: ByteArray) {
        Files.createDirectories(path.parent)
        Files.write(path, bytes)
    }

    private fun id(number: Int) = "00000000-0000-0000-0000-${number.toString().padStart(12, '0')}"

    private fun digest(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
