package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.FileOperationOwners
import app.pristinepage.data.repository.NamedAlbumExports
import app.pristinepage.data.repository.NamedExportDisposition
import app.pristinepage.data.repository.NamedExportRequest
import app.pristinepage.data.repository.PrivateImportStore
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomNamedExportSettlementTest {
    @Test fun leaseWriteFailureLeavesOneBlockedSlotThatCanBeCanceledWithoutAnAttempt() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().context
        val fixture = Files.createTempDirectory(base.cacheDir.toPath(), "named-export-lease-fail-")
        val files = Files.createDirectory(fixture.resolve("files")).toFile()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getDatabasePath(name: String): File = fixture.resolve(name).toFile()
        }
        val owners = FileOperationOwners(File(files, "store"))
        try {
            val inspector = SourceInspector { _, _ ->
                SourceInspection("image/png", PixelSize(3, 2), PixelSize(3, 2), 1, null, "synthetic-v1", "a".repeat(64))
            }
            PrivateImportStore.open(context, { byteArrayOf(1, 2, 3, 4).inputStream() }, inspector).use { store ->
                val title = "Synthetic lease fault"
                val document = store.documents.createDocument(title)
                val import = store.imports.beginImport(document, 1, null).parentId
                val reference = "content://fixture.documents/synthetic-source"
                val child = store.selections.prepareSelection(import, listOf(reference)).childIds.single()
                val page = (store.sources.ingestBoundProvider(reference, child) as IngestResult.Committed).pageId
                val revision = store.catalog.load(document).document.documentRevision
                val settings = ExportSettings(ExportFormat.JPEG,
                    listOf(PageOutputSettings(page, OutputSpec(PixelSize(3, 2), RenderPurpose.EXPORT))), null,
                    JpegSettings(92, "synthetic", 1, JpegChromaPolicy.PLATFORM_VERIFIED, JpegSampling.YUV420),
                    emptyList(), AlbumExportScope(title, listOf(1)))
                val exports = store.albumExports
                val activation = AndroidLibraryStartup(context).requireDefaultActivation()
                val profile = OrdinaryExportProfile("synthetic-v1", "synthetic-v1", "synthetic", "binary64")
                val encoder = object : NamedAlbumExports.Encoder {
                    override suspend fun check(snapshot: ExportSnapshot): OperationError? = null
                    override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact =
                        throw AssertionError("The rejected lease must not reach the encoder")
                }
                // Deliberately pass an expired loan: freeze must refuse before committing a ticket or offering a wake.
                val expiredLoan = store.withDefaultSourceRead { it }
                val expiredRequest = NamedExportRequest()
                val expiredFailure = runCatching {
                    exports.exportDurably(activation, document, revision, settings, profile, encoder, expiredLoan, expiredRequest) {
                        throw AssertionError("An expired source loan must not offer a wake")
                    }
                }.exceptionOrNull() as RepositoryFailure
                assertEquals(OperationErrorCode.STORAGE_FAILED, expiredFailure.error.code)
                assertNull(expiredRequest.ticket)
                assertTrue(exports.pending(activation, null, null, 32).tickets.isEmpty())
                SQLiteDatabase.openDatabase(context.getDatabasePath("pristinepage.db").path, null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
                    .use { db ->
                        db.execSQL("""CREATE TRIGGER reject_named_lease BEFORE UPDATE OF leaseGeneration ON Job
                            WHEN OLD.kind='ALBUM_ARTIFACT' AND NEW.leaseGeneration > OLD.leaseGeneration
                            BEGIN SELECT RAISE(ABORT,'synthetic lease write failure'); END""")
                        val request = NamedExportRequest()
                        val failure = runCatching {
                            store.withDefaultSourceRead { loan ->
                                exports.exportDurably(activation, document, revision, settings, profile, encoder, loan, request) { }
                            }
                        }.exceptionOrNull() as RepositoryFailure
                        assertEquals(OperationErrorCode.STORAGE_FAILED, failure.error.code)
                        val ticket = checkNotNull(request.ticket)
                        val markerOwner = UUID.nameUUIDFromBytes("named-export-owner-v1/${ticket.jobId.value}/1".encodeToByteArray())
                        val marker = File(files, "store/ownership/operations/$markerOwner.owner")
                        val proof = marker.readBytes()
                        assertTrue(proof.isNotEmpty())
                        fun assertLeaseAbsent(state: String) {
                            db.rawQuery("""SELECT j.state, j.attempt, j.leaseGeneration, j.leaseOwner, s.state
                                FROM Job j JOIN ExportSnapshot s ON s.snapshotId=j.snapshotId WHERE j.jobId=?""",
                                arrayOf(ticket.jobId.value)).use { row ->
                                assertTrue(row.moveToFirst())
                                assertEquals(state, row.getString(0))
                                assertEquals(0L, row.getLong(1))
                                assertEquals(0L, row.getLong(2))
                                assertTrue(row.isNull(3))
                                assertEquals(if (state == "CANCELED") "CANCELED" else "FROZEN", row.getString(4))
                            }
                            db.rawQuery("SELECT COUNT(*) FROM FileTransaction WHERE ownerId=?",
                                arrayOf("named-album-v1:${ticket.jobId.value}")).use { row ->
                                assertTrue(row.moveToFirst())
                                assertEquals(0L, row.getLong(0))
                            }
                        }
                        assertLeaseAbsent("ADMITTED")
                        db.execSQL("DROP TRIGGER reject_named_lease")
                        val another = NamedExportRequest()
                        val delivery = runCatching {
                            store.withDefaultSourceRead { loan ->
                                exports.exportDurably(activation, document, revision, settings, profile, encoder, loan, another) {
                                    throw IOException("Synthetic interruption before admission")
                                }
                            }
                        }.exceptionOrNull() as RepositoryFailure
                        assertEquals(OperationErrorCode.STORAGE_FAILED, delivery.error.code)
                        val pending = checkNotNull(another.ticket)
                        repeat(2) {
                            // Scan from the beginning of a fresh round, as a later foreground signal will.
                            val candidates = exports.pending(activation, null, null, 32).tickets
                            assertEquals(listOf(ticket, pending), candidates)
                            assertEquals(listOf(pending), candidates.filter { exports.shouldOfferWake(it) })
                        }
                        assertEquals(NamedExportDisposition.OWNER_SLOT_BLOCKED, exports.status(ticket))
                        val retry = runCatching {
                            store.withDefaultSourceRead { loan -> exports.execute(ticket, encoder, loan) }
                        }.exceptionOrNull() as RepositoryFailure
                        assertEquals("named_export_owner_slot_spent", retry.error.safeMessageKey)
                        assertFalse(retry.error.retryable)
                        assertLeaseAbsent("ADMITTED")
                        assertFalse(owners.namedAttemptOccupied(ticket.jobId, 2))
                        assertEquals(NamedExportDisposition.CANCELED, exports.settleCancellation(ticket))
                        assertEquals(NamedExportDisposition.CANCELED, exports.status(ticket))
                        assertLeaseAbsent("CANCELED")
                        assertArrayEquals(proof, marker.readBytes())
                    }
            }
        } finally {
            // Only the isolated fixture owns this process lock. Close it before removing its synthetic tree.
            val pool = owners.javaClass.getDeclaredField("pool").apply { isAccessible = true }.get(owners)
            val lifetime = pool.javaClass.getDeclaredField("lifetime").apply { isAccessible = true }.get(pool)
            if (lifetime != null) {
                (lifetime.javaClass.getDeclaredField("channel").apply { isAccessible = true }.get(lifetime) as FileChannel).close()
            }
            Files.walk(fixture).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
            assertFalse(Files.exists(fixture))
        }
    }
}
