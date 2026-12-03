package app.pristinepage.data

import android.content.ContextWrapper
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.db.PortableV8Database
import app.pristinepage.data.db.RoomIngestStageReclaim
import app.pristinepage.data.db.RoomIngestStageReclaim.Status
import app.pristinepage.data.journal.*
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.RoomDefaultRetirementCatalog
import app.pristinepage.data.library.RoomLibraryCatalogReader
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.SelectedAtelierDraftNamespace
import app.pristinepage.data.library.SelectedAtelierDraftStore
import app.pristinepage.data.library.SELECTED_ATELIER_CHARGED_COPIES_SQL
import app.pristinepage.data.library.androidPrivateLibraryNode
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.FileOperationOwners
import app.pristinepage.data.repository.PrivateImportStore
import app.pristinepage.data.repository.RecipeAdmission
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
            privateRoom(v9).useRoom { db ->
                val sql = db.openHelper.writableDatabase
                assertEquals(9, sql.version)
                sql.execSQL("INSERT INTO Document VALUES (?, 'Synthetic album', 1, 'ACTIVE', 0, 0, NULL)", arrayOf(id(3)))
                assertEquals(8, RoomLibraryCatalogStage(app).write(RoomLibrarySavedCatalog(db).capture(), portable))
                seedIngest(sql, binding, receipt)
                assertTrue(RoomIngestStageReclaim(db).reserve(binding))
                requireClosedJournal(sql)
            }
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
                    val observed = RoomIngestStageReclaim(db).status(keys) as Status.Observed
                    assertEquals(ReclaimPhase.COMMITTED, observed.phase)
                    assertTrue(observed.durableAcknowledgmentUnconfirmed)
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
            val namespace = SelectedAtelierDraftNamespace(root.toPath(), ::androidPrivateLibraryNode) { PlatformDirectorySync.sync(it.toFile()) }
            val (binding, receipt) = binding()
            val owner = byteArrayOf(1, 2, 3)
            val sibling = byteArrayOf(4, 5, 6)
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
                    val charges = slot.otherRetainedAttempts { path ->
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

    private fun privateRoom(file: File): PristineDatabase {
        return Room.databaseBuilder(isolated(file), PristineDatabase::class.java, file.name)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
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
