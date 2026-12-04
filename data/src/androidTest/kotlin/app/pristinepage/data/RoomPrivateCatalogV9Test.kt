package app.pristinepage.data

import android.content.ContextWrapper
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.db.PortableV8Database
import app.pristinepage.data.db.RoomIngestStageReclaim
import app.pristinepage.data.db.RoomIngestStageReclaim.Status
import app.pristinepage.data.journal.*
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.ActiveLibraryFence
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibrarySettingsBootstrap
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected.Folder
import app.pristinepage.data.library.RoomDefaultRetirementCatalog
import app.pristinepage.data.library.RoomLibraryCatalogReader
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.RoomSelectedAtelierAcquisitionStage
import app.pristinepage.data.library.LibraryPortableCatalogProjection
import app.pristinepage.data.library.SelectedAtelierDraftNamespace
import app.pristinepage.data.library.SelectedAtelierDraftStore
import app.pristinepage.data.library.SELECTED_ATELIER_CHARGED_COPIES_SQL
import app.pristinepage.data.library.androidPrivateLibraryNode
import app.pristinepage.data.library.backupSha256
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
import app.pristinepage.data.library.requireClearDefaultRetirementLedger
import app.pristinepage.data.library.verifyStagedProjection
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.FileOperationOwners
import app.pristinepage.data.repository.PrivateImportStore
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.SourceInput
import app.pristinepage.data.files.SourceInspector
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomPrivateCatalogV9Test {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun versionMatchedDefaultClonesAndFrozenPortableCatalogsUseDifferentOpeners() = runBlocking(Dispatchers.IO) {
        withScratch { root ->
            val portable = File(root, "portable.db")
            val v8 = File(root, "default-v8.db")
            val v9 = File(root, "default.db")
            val (binding, receipt) = binding()
            privateRoom(v9, RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                assertEquals(9, sql.version)
                sql.execSQL("INSERT INTO Document VALUES (?, 'Synthetic album', 1, 'ACTIVE', 0, 0, NULL)", arrayOf(id(3)))
                assertEquals(8, RoomLibraryCatalogStage(app).write(RoomLibrarySavedCatalog(db).capture(), portable))
                seedIngest(sql, binding, receipt)
                assertTrue(RoomIngestStageReclaim(db).reserve(binding))
            }
            assertArrayEquals(byteArrayOf(2, 2), v9.readBytes().copyOfRange(18, 20))
            assertEquals(setOf(portable.name, v9.name), checkNotNull(root.list()).toSet())
            portable.copyTo(v8)
            val retained = Room.databaseBuilder(isolated(v8), PortableV8Database::class.java, v8.name)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
            try {
                val sql = retained.openHelper.writableDatabase
                seedIngest(sql, binding, receipt)
                requireClosedJournal(sql)
            } finally { retained.close() }
            val reader = RoomLibraryCatalogReader(app, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            reader.read(portable) { sql ->
                assertEquals(8, sql.version)
                sql.rawQuery("SELECT name FROM sqlite_master WHERE name='IngestStageReclaim'", null).use {
                    assertFalse(it.moveToFirst())
                }
            }
            val authoritativeBytes = v9.readBytes()
            assertThrows(IOException::class.java) { reader.read(v9) { fail("A private database reached a portable reader") } }
            val opener = RoomDefaultRetirementCatalog(app)
            for ((file, version) in listOf(v8 to 8, v9 to 9)) {
                val clone = file.copyTo(File(root, "clone-$version.db"))
                opener.useClone(clone) { catalog ->
                    val sql = catalog.openHelper.writableDatabase
                    assertEquals(version, sql.version)
                    assertEquals("Synthetic album", sql.scalar("SELECT title FROM Document"))
                    assertEquals("1", sql.scalar("SELECT count(*) FROM FileTransaction"))
                }
            }
            assertArrayEquals(authoritativeBytes, v9.readBytes())
            val forged = v9.copyTo(File(root, "forged.db"))
            privateRoom(forged).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                sql.execSQL("DROP INDEX index_IngestStageReclaim_documentId_state")
                sql.execSQL("CREATE INDEX index_IngestStageReclaim_documentId_state ON IngestStageReclaim(documentId,state) WHERE generation > 0")
                requireClosedJournal(sql)
            }
            val caught = runCatching { opener.useClone(forged) { fail("Forged schema reached the clone consumer") } }.exceptionOrNull()
            assertTrue(caught is IOException)
            val sidecar = v9.copyTo(File(root, "dirty.db"))
            File(root, "dirty.db-wal").writeText("unadmitted sidecar")
            assertTrue(runCatching { opener.useClone(sidecar) { fail("A sidecar reached the clone consumer") } }.exceptionOrNull() is IOException)
            for (replace in listOf(false, true)) {
                val badTrigger = v9.copyTo(File(root, "missing-trigger-$replace.db"))
                privateRoom(badTrigger, RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).useRoom { db ->
                    val sql = db.openHelper.writableDatabase
                    val last = sql.scalar("SELECT name FROM sqlite_master WHERE type='trigger' ORDER BY name DESC LIMIT 1")
                    sql.execSQL("DROP TRIGGER `$last`")
                    if (replace) sql.execSQL("CREATE TRIGGER `$last` AFTER INSERT ON OcrResult BEGIN SELECT 1; END")
                }
                assertArrayEquals(byteArrayOf(2, 2), badTrigger.readBytes().copyOfRange(18, 20))
                assertTrue(runCatching { opener.useClone(badTrigger) { fail("Incorrect FTS triggers reached the consumer") } }
                    .exceptionOrNull() is IOException)
                assertTrue(listOf("-wal", "-shm", "-journal").none { File(root, badTrigger.name + it).exists() })
            }
            val tooMany = v9.copyTo(File(root, "overfilled-schema.db"))
            privateRoom(tooMany).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                repeat(32) { sql.execSQL("CREATE TRIGGER `extra_$it` AFTER INSERT ON Document BEGIN SELECT 1; END") }
                requireClosedJournal(sql)
            }
            val overflow = runCatching { opener.useClone(tooMany) { fail("Overflowing schema reached the consumer") } }.exceptionOrNull()
            assertEquals("Invalid library catalog schema entry", overflow?.message)
        }
    }

    @Test fun lookupAndReserveRefuseACompetingBlobItemKeyBeforeAnyInsert() = runBlocking(Dispatchers.IO) {
        withScratch { root ->
            privateRoom(File(root, "blob-key.db")).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                val (binding, receipt) = binding()
                val ingest = binding.ingest
                sql.execSQL("INSERT INTO Document VALUES (?, 'Synthetic album', 1, 'ACTIVE', 0, 0, NULL)", arrayOf(ingest.documentId))
                seedIngest(sql, binding, receipt)
                val otherTransaction = id(21)
                sql.execSQL("""INSERT INTO FileTransaction(transactionId, kind, ownerId, state, payload, attempt, updatedAt)
                    VALUES (?, 'INGEST', ?, 'COMMITTED', X'', 1, 0)""", arrayOf(otherTransaction, id(22)))
                sql.execSQL("""INSERT INTO IngestStageReclaim(reclaimId,formatVersion,libraryId,activation,storeRootKey,ingestTransactionId,
                    ingestAttempt,itemId,documentId,stageRole,binding,bindingSha256,state,generation,reservedAt)
                    VALUES(?,1,?,1,?,?,1,CAST(? AS BLOB),?,'COMMITTED_INGEST_ORIGINAL_PART',X'00',?,'INTENT',1,0)""",
                    arrayOf(id(23), binding.issuer.pair.libraryId, binding.issuer.storeRootKey, otherTransaction, ingest.itemId,
                        ingest.documentId, "f".repeat(64)))
                val ledger = RoomIngestStageReclaim(db)
                val keys = RoomIngestStageReclaim.Keys(ingest.transactionId, ingest.itemId, ingest.attempt)
                assertEquals(Status.Conflict, ledger.status(keys))
                assertFalse(ledger.reserve(binding))
                assertEquals("1", sql.scalar("SELECT COUNT(*) FROM IngestStageReclaim"))
            }
        }
    }

    @Test fun theLastReservationCanBeReadAndAdvanceAtLedgerCapacity() = runBlocking(Dispatchers.IO) {
        withScratch { root ->
            privateRoom(File(root, "full-ledger.db")).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                val (binding, receipt) = binding()
                val ingest = binding.ingest
                sql.execSQL("INSERT INTO Document VALUES (?, 'Synthetic album', 1, 'ACTIVE', 0, 0, NULL)", arrayOf(ingest.documentId))
                seedIngest(sql, binding, receipt)
                fun seedSpentSlot(number: Int) {
                    val transaction = id(2000 + number)
                    val item = id(4000 + number)
                    sql.execSQL("""INSERT INTO FileTransaction(transactionId,kind,ownerId,state,payload,attempt,updatedAt)
                        VALUES (?,'INGEST',?,'COMMITTED',X'',1,0)""", arrayOf(transaction, item))
                    sql.execSQL("""INSERT INTO IngestStageReclaim(reclaimId,formatVersion,libraryId,activation,storeRootKey,ingestTransactionId,
                        ingestAttempt,itemId,documentId,stageRole,binding,bindingSha256,state,generation,reservedAt)
                        VALUES (?,1,?,1,?,?,1,?,?,'COMMITTED_INGEST_ORIGINAL_PART',X'00',?,'INTENT',1,0)""",
                        arrayOf(id(number + 100), binding.issuer.pair.libraryId, binding.issuer.storeRootKey, transaction, item,
                            ingest.documentId, "f".repeat(64)))
                }
                // Fill the ledger with disjoint canonical keys. The candidate itself has an authenticated ingest receipt.
                db.runInTransaction { repeat(1024, ::seedSpentSlot) }
                val ledger = RoomIngestStageReclaim(db)
                val keys = RoomIngestStageReclaim.Keys(ingest.transactionId, ingest.itemId, ingest.attempt)
                assertEquals(Status.Clear, ledger.status(keys))
                assertFalse(ledger.reserve(binding))
                assertEquals("1024", sql.scalar("SELECT count(*) FROM IngestStageReclaim"))

                sql.execSQL("DELETE FROM IngestStageReclaim WHERE reclaimId=?", arrayOf(id(1123)))
                assertEquals("1023", sql.scalar("SELECT count(*) FROM IngestStageReclaim"))
                assertTrue(ledger.reserve(binding))
                assertEquals("1024", sql.scalar("SELECT count(*) FROM IngestStageReclaim"))
                val intent = ReclaimRecord.Intent(binding)
                assertEquals(RoomIngestStageReclaim.Lookup.Found(intent), ledger.read(keys, binding.id))
                val witness = ReclaimMoveWitness(binding.id, IngestStageReclaimCodec.digest(IngestStageReclaimCodec.encode(binding)),
                    binding.files.stageParent, node(14), binding.files.stage)
                assertTrue(ledger.markMoved(intent, 22, witness))
                val moved = ReclaimRecord.Moved(binding, 22, witness)
                assertEquals(RoomIngestStageReclaim.Lookup.Found(moved), ledger.read(keys, binding.id))
                assertTrue(ledger.acknowledge(moved, 23))
                assertEquals(Status.Observed(binding.id, ReclaimPhase.COMMITTED), ledger.status(keys))

                // An over-limit catalog can only be manufactured by bypassing reserve in the fixture.
                seedSpentSlot(1024)
                assertEquals("1025", sql.scalar("SELECT count(*) FROM IngestStageReclaim"))
                assertEquals(Status.Conflict, ledger.status(keys))
                assertFalse(ledger.reserve(binding))
                assertEquals("1025", sql.scalar("SELECT count(*) FROM IngestStageReclaim"))
            }
        }
    }

    @Test fun retirementLedgerRefusesAllOccupiedPhasesOfTheClosedPrivateCatalog() = runBlocking(Dispatchers.IO) {
        withScratch { root ->
            val (binding, receipt) = binding()
            val portable = File(root, "match.db")
            val private = File(root, "source.db")
            privateRoom(private).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                sql.execSQL("INSERT INTO Document VALUES (?, 'Synthetic album', 1, 'ACTIVE', 0, 0, NULL)", arrayOf(id(3)))
                RoomLibraryCatalogStage(app).write(RoomLibrarySavedCatalog(db).capture(), portable)
                seedIngest(sql, binding, receipt)
                requireClosedJournal(sql)
            }
            val reader = RoomLibraryCatalogReader(app, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            val opener = RoomDefaultRetirementCatalog(app)
            val before = portable.readBytes()
            suspend fun verify(label: String): Int {
                val clone = private.copyTo(File(root, "verify-$label.db"))
                return opener.useClone(clone) { reopened ->
                    val sql = reopened.openHelper.readableDatabase
                    requireClearDefaultRetirementLedger(sql)
                    reader.verifyStagedProjection(portable, RoomLibrarySavedCatalog(reopened).capture()) {}
                    sql.version
                }
            }
            assertEquals(9, verify("empty"))
            val witness = ReclaimMoveWitness(binding.id, IngestStageReclaimCodec.digest(IngestStageReclaimCodec.encode(binding)),
                binding.files.stageParent, node(14), binding.files.stage)
            val updates: List<(PristineDatabase) -> Unit> = listOf(
                { db -> assertTrue(RoomIngestStageReclaim(db).reserve(binding)) },
                { db -> assertTrue(RoomIngestStageReclaim(db).markMoved(ReclaimRecord.Intent(binding), 1, witness)) },
                { db -> assertTrue(RoomIngestStageReclaim(db).acknowledge(ReclaimRecord.Moved(binding, 1, witness), 2)) },
                { db -> db.openHelper.writableDatabase.execSQL("UPDATE IngestStageReclaim SET documentId=CAST(documentId AS BLOB)") },
            )
            for ((index, update) in updates.withIndex()) {
                privateRoom(private).useRoom { db ->
                    db.openHelper.writableDatabase
                    update(db)
                    requireClosedJournal(db.openHelper.writableDatabase)
                }
                val retained = private.readBytes()
                val refusal = runCatching { verify("blocked-$index") }.exceptionOrNull()
                assertEquals("The old Default catalog contains unresolved ingest stage reclaim evidence", refusal?.message)
                assertArrayEquals(retained, private.readBytes())
            }
            assertArrayEquals(before, portable.readBytes())
        }
    }

    @Test fun retainedV8DraftWithAnOriginalCanPublishAClosedV8CatalogAfterReopen() = runBlocking(Dispatchers.IO) {
        withScratch { root ->
            val files = root.canonicalFile
            val context = object : ContextWrapper(app) {
                override fun getApplicationContext() = this
                override fun getFilesDir() = files
            }
            val namespace = SelectedAtelierDraftNamespace(files.toPath(), ::androidPrivateLibraryNode) { PlatformDirectorySync.sync(it.toFile()) }
            val reader = RoomLibraryCatalogReader(context, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            val predecessor = File(files, "predecessor.sqlite")
            val empty = RoomLibrarySavedCatalog.Snapshot(emptyList(), emptyList(), emptyList(), emptyList())
            assertEquals(8, RoomLibraryCatalogStage(context).write(empty, predecessor))
            val generation = LibraryGeneration(id(31), id(32), null, 8, fingerprintClosedLibraryCatalog(predecessor) {})
            val grant = LibraryFolderGrantRecord(id(33), "content://com.android.externalstorage.documents/tree/primary%3ARetained", 3)
            val authority = LocalLibrarySettingsBootstrap(files).open()
            val old = checkNotNull(authority.read()).selection
            val next = ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Folder(grant.grantId, generation.id),
                ActiveLibraryFence.Identity(generation.libraryId, old.identity.activation + 1))
            val selected = authority.chooseFolder(old, next, grant, generation)
            val issuing = authority.read() as Folder
            val activation = LibraryActivation(selected.identity.libraryId, selected.identity.activation)
            val digest = checkNotNull((selected.location as ActiveLibraryFence.Location.Folder).verificationSha256)
            val owner = "pristinepage-selected-atelier-private-v1\n${activation.number}\n$digest\n".toByteArray(Charsets.US_ASCII) +
                generation.encode()
            val original = byteArrayOf(40, 41, 42)
            val admission = RecipeAdmission { _, _ -> null }
            val provider = SourceInput { original.inputStream() }
            val inspector = SourceInspector { _, _ ->
                SourceInspection("image/png", PixelSize(2, 2), PixelSize(2, 2), 1, null, "fixture", "c".repeat(64))
            }
            val drafts = SelectedAtelierDraftStore(context, { error("Reopen must not use a provider") },
                { _, _ -> error("Reopen must not inspect an original") }, admission)
            fun v8Room(path: java.nio.file.Path) =
                Room.databaseBuilder(isolated(path.toFile()), PortableV8Database::class.java, path.fileName.toString())
                    .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
            val initial = checkNotNull(namespace.use(activation.number, owner, true, { path ->
                val db = v8Room(path)
                try { requireClosedJournal(db.openHelper.writableDatabase) } finally { db.close() }
            }) { slot ->
                val v8 = v8Room(slot.database)
                try {
                    val sql = v8.openHelper.writableDatabase
                    assertEquals(8, sql.version)
                    requireClosedJournal(sql)
                    val files = SourceFiles(slot.originals.toFile())
                    val ports = PrivateImportStore.bindAtelier(v8, files, FileOperationOwners(slot.originals.toFile()),
                        provider, inspector, admission, recoverDefault = false)
                    // This v1 owner predates per-draft binding files. Seed its new-album draft directly in the retained v8 database.
                    val draft = ports.acquisition.create("Retained Selected", null, null)
                    val parent = ports.acquisition.begin(draft)
                    val reference = "content://synthetic/retained"
                    val item = ports.sessions.prepareSelection(parent, listOf(reference)).childIds.single()
                    assertTrue(ports.boundIngress.ingestBoundProvider(reference, item) is IngestResult.Committed)
                    ports.acquisition.finish(ports.acquisition.refresh(draft)).also {
                        Files.newDirectoryStream(slot.database.parent, "draft-binding-*").use { bindings ->
                            assertFalse(bindings.iterator().hasNext())
                        }
                    }
                } finally { v8.close() }
            })
            assertTrue(initial.editing)
            val (review, page) = checkNotNull(drafts.use(activation, generation.id) { scope ->
                val resumed = checkNotNull(scope.pending())
                assertEquals(initial, resumed)
                assertEquals("The reopened editing draft starts at step 0", 0, resumed.step)
                val pageId = resumed.pages.single().pageId
                val stepOne = scope.navigate(resumed, pageId, 1)
                assertEquals("The reopened draft must advance through step 1", 1, stepOne.step)
                val reviewed = scope.navigate(stepOne, pageId, 2)
                assertEquals("Publication needs the completed review step", 2, reviewed.step)
                assertTrue(reviewed.editing)
                assertNull(reviewed.pending)
                assertEquals(pageId, reviewed.selected)
                reviewed to scope.load(reviewed, pageId)
            })
            val renderer = object : RenderCoordinator {
                override suspend fun render(request: RenderRequest): RenderResult {
                    val (width, height) = request.output.size
                    return RenderResult(request, RenderStatus.OK, RgbImage(width, height, width * 3, ByteArray(width * height * 3)),
                        emptyList(), emptyList())
                }
            }
            val publicationDirectory = Files.createDirectory(files.toPath().resolve("acquisition-stage"))
            val published = publicationDirectory.resolve("published.sqlite").toFile()
            val staged = checkNotNull(drafts.withFrozenDraft(issuing, review, listOf(page), { renderer }) { frozen ->
                val blob = frozen.snapshot.originals.single()
                frozen.openOriginal(blob.sourceBlobId).use { assertArrayEquals(original, it.readBytes()) }
                val stage = RoomSelectedAtelierAcquisitionStage(context)
                val operation = TransactionId(id(34))
                val forbidden = File(files, published.name)
                val refusal = runCatching {
                    stage.stage(operation, empty, frozen.snapshot, null, forbidden, {},
                        openSelectedOriginal = { error("Root refusal must precede original access") },
                        openDraftOriginal = { error("Root refusal must precede original access") })
                }.exceptionOrNull() as? RepositoryFailure
                assertEquals("selected_acquisition_stage_not_isolated", refusal?.error?.safeMessageKey)
                assertFalse(forbidden.exists())
                val expectedOriginal = ObjectId(backupSha256(original), original.size.toLong())
                stage.stage(operation, empty, frozen.snapshot, null, published, {},
                    openSelectedOriginal = { id ->
                        assertEquals(expectedOriginal, id)
                        null // The empty predecessor has no copy of this original.
                    },
                    openDraftOriginal = { frozen.openOriginal(it.value) }).also {
                    assertEquals(mapOf(expectedOriginal to SourceBlobId(blob.sourceBlobId)), it.missingOriginals)
                }
            })
            assertEquals(8, staged.schema)
            assertEquals(staged.catalog, fingerprintClosedLibraryCatalog(published) {})
            assertEquals(generation.catalog, fingerprintClosedLibraryCatalog(predecessor) {})
            reader.read(published) { sql ->
                val result = LibraryPortableCatalogProjection(sql) {}.snapshot()
                assertEquals(page.pageId.value, result.albums.single().pages.single().row.pageId)
                assertEquals(page.sourceId.value, result.sources.single().sourceId)
                assertEquals(original.size.toLong(), result.originals.single().byteCount)
                assertEquals(backupSha256(original), result.originals.single().byteSha256)
            }
        }
    }

    @Test fun exactSpentKeysSurviveAllPhasesAndAnUnknownRowIsNeverAbsent() = runBlocking(Dispatchers.IO) {
        withScratch { root ->
            val path = File(root, "ledger.db")
            val (binding, payload) = binding()
            val keys = RoomIngestStageReclaim.Keys(binding.ingest.transactionId, binding.ingest.itemId, binding.ingest.attempt)
            val witness = ReclaimMoveWitness(binding.id, IngestStageReclaimCodec.digest(IngestStageReclaimCodec.encode(binding)),
                binding.files.stageParent, node(14), binding.files.stage)
            privateRoom(path).useRoom { db ->
                val ledger = RoomIngestStageReclaim(db)
                assertEquals(Status.Unavailable, ledger.status(keys))
                assertFalse(path.exists())
                val sql = db.openHelper.writableDatabase
                sql.execSQL("INSERT INTO Document VALUES (?, 'Synthetic album', 1, 'ACTIVE', 0, 0, NULL)", arrayOf(binding.ingest.documentId))
                seedIngest(sql, binding, payload)
                assertEquals(Status.Clear, ledger.status(keys))
                assertTrue(ledger.reserve(binding))
                assertFalse(ledger.reserve(binding.copy(id = id(11))))
                val intent = ReclaimRecord.Intent(binding)
                val moved = ReclaimRecord.Moved(binding, 22, witness)
                assertEquals(RoomIngestStageReclaim.Lookup.Found(intent), ledger.read(keys, binding.id))
                assertFalse(ledger.acknowledge(moved, 23))
                assertTrue(ledger.markMoved(intent, 22, witness))
                assertEquals(RoomIngestStageReclaim.Lookup.Found(moved), ledger.read(keys, binding.id))
                assertFalse(ledger.markMoved(intent, 22, witness))
                assertFalse(ledger.acknowledge(moved.copy(movedAt = 20), 23))
                assertTrue(ledger.acknowledge(moved, 21))
            }
            repeat(2) {
                privateRoom(path).useRoom { db ->
                    val ledger = RoomIngestStageReclaim(db)
                    assertEquals(Status.Unavailable, ledger.status(keys))
                    assertEquals(9, db.openHelper.readableDatabase.version)
                    val observed = ledger.status(keys)
                    assertEquals(Status.Observed(binding.id, ReclaimPhase.COMMITTED), observed)
                    assertTrue((observed as Status.Observed).durableAcknowledgmentUnconfirmed)
                }
            }
            privateRoom(path).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                val ledger = RoomIngestStageReclaim(db)
                sql.execSQL("UPDATE IngestStageReclaim SET formatVersion = 2")
                assertEquals(Status.Unsupported, ledger.status(keys))
                assertFalse(ledger.reserve(binding))
                sql.execSQL("UPDATE IngestStageReclaim SET formatVersion = 1, binding=zeroblob(length(binding))")
                assertEquals(Status.Conflict, ledger.status(keys))
                assertFalse(ledger.reserve(binding))
            }
        }
    }

    @Test fun retainedV8DraftReopensThroughAtelierPortsAndCountsItsClosedSibling() = runBlocking(Dispatchers.IO) {
        withScratch { root ->
            val files = root.canonicalFile
            val namespace = SelectedAtelierDraftNamespace(files.toPath(), ::androidPrivateLibraryNode) { PlatformDirectorySync.sync(it.toFile()) }
            val (binding, receipt) = binding()
            val owner = "owner-1\n".toByteArray(Charsets.US_ASCII)
            val sibling = "sibling-2\n".toByteArray(Charsets.US_ASCII)
            // Confirm the retained catalogs were built by the exact v8 Room definition before opening the current draft ports.
            fun initialize(path: java.nio.file.Path, draft: Boolean) {
                val file = path.toFile()
                val room = Room.databaseBuilder(isolated(file), PortableV8Database::class.java, file.name)
                    .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
                try {
                    val sql = room.openHelper.writableDatabase
                    assertEquals(8, sql.version)
                    requireClosedJournal(sql)
                    sql.execSQL("INSERT INTO Document VALUES (?, 'Retained draft', 1, 'ACTIVE', 0, 0, NULL)", arrayOf(id(3)))
                    if (draft) sql.execSQL("""INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt)
                        VALUES (?,?,'EDITING',6,1,1)""", arrayOf(id(11), id(3)))
                    else seedIngest(sql, binding, receipt)
                } finally { room.close() }
            }
            namespace.use(1, owner, true, { initialize(it, true) }) { }
            namespace.use(2, sibling, true, { initialize(it, false) }) { }

            val drafts = SelectedAtelierDraftStore(app, { error("Reopen must not use a provider") },
                { _, _ -> error("Reopen must not inspect an original") }, RecipeAdmission { _, _ -> null })
            val reader = RoomLibraryCatalogReader(app, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            repeat(2) {
                val generation = namespace.use(1, owner, false, { error("Reopen must not recreate its slot") }) { slot ->
                    val bytes = slot.database.toFile().readBytes()
                    val room = drafts.openRoom(slot.database, create = false)
                    val activeGeneration = try {
                        val sql = room.openHelper.writableDatabase
                        reader.requireV8Structure(sql)
                        requireClosedJournal(sql)
                        val files = SourceFiles(slot.originals.toFile())
                        val ports = PrivateImportStore.bindAtelier(room, files, FileOperationOwners(slot.originals.toFile()),
                            { error("No provider") }, { _, _ -> error("No inspector") }, RecipeAdmission { _, _ -> null }, recoverDefault = false)
                        checkNotNull(ports.drafts.resume()).generation.also {
                            assertEquals("EDITING", sql.scalar("SELECT state FROM AtelierDraft"))
                        }
                    } finally { room.close() }
                    assertArrayEquals(bytes, slot.database.toFile().readBytes())
                    val charges = slot.otherRetainedAttempts { path, archive ->
                        assertNull(archive)
                        reader.read(path.toFile()) { sql ->
                            sql.rawQuery(SELECTED_ATELIER_CHARGED_COPIES_SQL, null).use { assertTrue(it.moveToFirst()); it.getInt(0) }
                        }
                    }
                    assertEquals(1, charges)
                    activeGeneration
                }
                assertEquals(6L, generation)
            }
        }
    }

    @Test fun fullSelectedArchiveRefusesSaveBeforeLocalCommitOrProviderEntry() = SelectedAtelierCopyAdmissionTest.inFixture {
        save(listOf(1))
        val (draft, reviewed) = review(listOf(2))
        val saved = evidence()
        val limit = history.walkTopDown().filter(File::isFile).sumOf(File::length)
        val limited = SelectedAtelierDraftStore(context, provider, inspector, admission, limit)

        val refusal = runCatching {
            limited.withFrozenDraft(selected, draft, reviewed, { renderer }) {
                error("A full archive must refuse before provider publication")
            }
        }.exceptionOrNull()
        assertEquals("selected_atelier_retention_limit", (refusal as? RepositoryFailure)?.error?.safeMessageKey)
        assertEquals(saved, evidence())
        withDrafts { scope ->
            val reopened = checkNotNull(scope.pending())
            assertEquals(draft, reopened)
            assertTrue(reopened.editing)
            assertNull(scope.frozenReview())
            scope.abandon(reopened)
            assertNull(scope.pending())
        }
    }

    private fun seedIngest(sql: SupportSQLiteDatabase, binding: IngestStageReclaimBinding, payload: ByteArray) {
        val ingest = binding.ingest
        val row = ingest.batch.items.single()
        val original = binding.files.stage.content
        sql.execSQL("""INSERT INTO FileTransaction(transactionId,kind,ownerId,state,stagingPath,finalPath,sealSha256,
            expectedByteSha256,expectedByteCount,payload,attempt,updatedAt) VALUES (?,'INGEST',?,'COMMITTED',?,?,?,?,?,?,?,?)""",
            arrayOf(ingest.transactionId, ingest.itemId, binding.stageLocator, binding.finalLocator, binding.receipt.outerSeal.sha256,
                original.sha256, original.bytes, payload, ingest.attempt, ingest.updatedAt))
        sql.execSQL("""INSERT INTO ImportSession(sessionId,kind,documentId,state,expectedMembershipToken,createdAt,expiresAt)
            VALUES (?,'BATCH',?,'COMMITTED','fixture',0,1)""", arrayOf(ingest.batch.id, ingest.documentId))
        sql.execSQL("""INSERT INTO ImportSession(sessionId,parentSessionId,kind,documentId,selectionOrdinal,plannedPageId,state,
            expectedMembershipToken,transactionId,createdAt,expiresAt) VALUES (?,?,'ITEM',?,0,?,'COMMITTED','fixture',?,0,1)""",
            arrayOf(row.itemId, ingest.batch.id, ingest.documentId, row.pageId, ingest.transactionId))
    }

    private fun binding(): Pair<IngestStageReclaimBinding, ByteArray> {
        val file = EvidenceDigest(8, "b".repeat(64))
        val intent = IngestJournalIntent(TransactionId(id(4)), ImportSessionId(id(5)), DocumentId(id(3)), PageId(id(7)),
            SourceBlobId(id(10)), SourceId(id(9)), JobId(id(8)), 1)
        val inspection = SourceInspection("image/png", PixelSize(2, 2), PixelSize(2, 2), 1, null, "fixture", "c".repeat(64))
        val seal = IngestJournalSeal(intent, inspection, file.sha256, file.bytes, 2, SourceCaptureDate(null))
        val payload = IngestJournalCodec.encodeCommit(IngestJournalCommit(seal, 1))
        fun evidence(value: ByteArray) = EvidenceDigest(value.size.toLong(), IngestStageReclaimCodec.digest(value))
        val receipt = evidence(payload)
        val inner = evidence(IngestJournalCodec.encodeSeal(seal))
        val producer = evidence(IngestJournalCodec.encodeIntent(intent))
        return IngestStageReclaimBinding(
            id(1), ReclaimIssuer(ReclaimNamespacePair(id(2), 1, node(1), node(2), node(3), node(4)), 5, "a".repeat(64), node(5)),
            ReclaimIngest(id(4), 1, id(5), id(3), 2, 1, ReclaimBatch(id(6), listOf(ReclaimBatchItem(id(5), id(7))))),
            ReclaimProducer(id(8), producer, 1, 1), ReclaimReceipt(2, receipt, receipt, inner, CaptureDayEvidence.Checked(null), null),
            ReclaimCatalog(id(9), id(10), 1, 1, 1, 1), ReclaimFiles(node(6), node(7), node(8), node(9),
                ReclaimFile(node(10), file, 1), ReclaimFile(node(11), file, 1), ReclaimFile(node(12), receipt, 1)), 40,
        ) to payload
    }

    private fun privateRoom(file: File, mode: RoomDatabase.JournalMode = RoomDatabase.JournalMode.TRUNCATE): PristineDatabase {
        return Room.databaseBuilder(isolated(file), PristineDatabase::class.java, file.name)
            .setJournalMode(mode).build()
    }

    private fun isolated(file: File) = object : ContextWrapper(app) {
        override fun getDatabasePath(name: String): File {
            check(name == file.name)
            return file
        }
    }

    private fun requireClosedJournal(sql: SupportSQLiteDatabase) = assertEquals("delete", sql.scalar("PRAGMA journal_mode=DELETE"))

    private fun SupportSQLiteDatabase.scalar(query: String): String =
        query(query).use { assertTrue(it.moveToFirst()); it.getString(0) }

    private inline fun <T> PristineDatabase.useRoom(block: (PristineDatabase) -> T): T =
        AutoCloseable { close() }.use { block(this) }

    private inline fun withScratch(block: (File) -> Unit) {
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "private-v9-").toFile()
        try { block(root) } finally { assertTrue(root.deleteRecursively()); assertFalse(root.exists()) }
    }

    private fun id(number: Int) = "aaaaaaaa-aaaa-4aaa-8aaa-${number.toString().padStart(12, '0')}"
    private fun node(inode: Long) = ReclaimNode(1, inode, 1)
}
