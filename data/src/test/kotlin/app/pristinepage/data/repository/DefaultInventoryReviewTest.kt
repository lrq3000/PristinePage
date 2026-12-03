package app.pristinepage.data.repository

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.data.db.DefaultInventoryQueries
import app.pristinepage.data.db.DefaultInventoryQueries.Journal
import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.InventoryDirectories
import app.pristinepage.data.files.InventoryNamespace
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.journal.IngestJournalCodec
import app.pristinepage.data.model.*
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DefaultInventoryReviewTest {
    @get:Rule val scratch: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

    @Test fun `ordinary writer vectors bind generation and attempt independently`() {
        val render = RenderFileIntent(TransactionId(id(1)), RenderId(id(2)), JobId(id(3)), id(4), 7, 2, hash,
            PageId(id(5)), SourceId(id(6)), SourceBlobId(id(7)), SourceId(id(6)), hash, hash, 3, hash,
            OutputSpec(PixelSize(11, 13), RenderPurpose.EXPORT))
        val renderRows = queries { sql ->
            check(sql.producerRead())
            producer(id(3), "PAGE_RENDER", null, hash, null)
        }
        fun renderRow(intent: RenderFileIntent) =
            row(1, "RENDER", id(3), "COPYING", intent.finalPath, intent.journalPayload(), attempt = 2)
        assertEquals(render.finalPath, InventoryJournalBindings(renderRows).bind(renderRow(render)).target.relative)
        assertThrows(IllegalArgumentException::class.java) {
            InventoryJournalBindings(renderRows).bind(renderRow(render.copy(generation = 2, attempt = 7)))
        }

        val snapshot = ExportSnapshotId(id(8))
        val job = JobId(id(9))
        val assembly = PngExportItemIntent.Assembly(snapshot, hash, job, hash, id(10), 9, 3, 5)
        val item = PngExportItemIntent.Item(4, PixelSize(11, 13), render.jobId, render.renderId, render.transactionId,
            hash, hash, 17, hash, ArtifactId(id(11)), TransactionId(id(12)))
        val exportRows = queries { sql ->
            if (sql.producerRead()) producer(job.value, "EXPORT_ASSEMBLY", snapshot.value, hash, null)
            else { check("FROM ExportSnapshot" in sql); listOf(1L) }
        }
        fun exportRow(header: PngExportItemIntent.Assembly): Journal {
            val intent = PngExportItemIntent(header, item)
            return row(12, "EXPORT", PngExportItemIntent.ownerKey(job, 4), "COPYING", intent.finalPath,
                intent.journalPayload(), hash = hash, count = 17, attempt = 3)
        }
        assertEquals(PngExportItemIntent(assembly, item).finalPath,
            InventoryJournalBindings(exportRows).bind(exportRow(assembly)).target.relative)
        assertThrows(IllegalArgumentException::class.java) {
            InventoryJournalBindings(exportRows).bind(exportRow(assembly.copy(generation = 3, attempt = 9)))
        }
    }

    @Test fun `known residue requires the canonical receipt seal, not merely a matching outer digest`() {
        val intent = IngestJournalIntent(TransactionId(id(1)), ImportSessionId(id(2)), DocumentId(id(3)), PageId(id(4)),
            SourceBlobId(id(5)), SourceId(id(6)), JobId(id(7)), 1)
        val source = byteArrayOf(42)
        val sourceHash = digest(source)
        val seal = IngestJournalSeal(intent, SourceInspection("image/png", PixelSize(1, 1), PixelSize(1, 1),
            1, null, "fixture", hash), sourceHash, 1)
        val target = "sources/${id(5)}/original.bin"
        val input = IngestJournalCodec.encodeIntent(intent)

        fun evidence(name: String, metadata: ByteArray, outerBlobId: Int = 5): List<InventoryObservation> {
            // The production sealSha256 column is the digest of the SourceFiles outer seal record, whose metadata is
            // the canonical IngestJournalCodec seal. A raw in-memory digest is not a faithful writer vector.
            val root = scratch.root.toPath().resolve(name).resolve("store")
            val writer = SourceFiles(root.toFile(), DirectorySync { true })
            val staged = writer.stage(id(1), id(outerBlobId), source.inputStream(), source.size.toLong())
            val sealed = writer.seal(staged, metadata)
            val transaction = row(1, "INGEST", id(2), "COMMITTED", target,
                IngestJournalCodec.encodeCommit(IngestJournalCommit(seal, 2)), sealed.sealSha256, sourceHash, 1)
                .copy(stage = "staging/${id(1)}/original.part")
            write(root.resolve(target), source)
            val rows = queries { sql ->
                when {
                    sql.journalRead() -> transaction.fields()
                    sql.producerRead() -> producer(id(7), "RECONCILE", null, IngestJobIdentity.hash(input), input, 1)
                    "JOIN ImportSession b" in sql -> listOf(id(10), 11L, 12L) // Batch ID, ITEM rowid, BATCH rowid.
                    "JOIN Source s" in sql -> listOf(13L, 14L, 15L, 1L) // Blob, Source and Page rowids, then READY Blob sourceCount.
                    else -> null
                }
            }
            return scan(rows, root)
        }

        val canonical = evidence("canonical", IngestJournalCodec.encodeSeal(seal))
        assertTrue(canonical.toString(),
            canonical.any { it.id == id(1) && it.classification == InventoryClassification.KNOWN_RESIDUE })

        val unrelated = evidence("unrelated",
            IngestJournalCodec.encodeSeal(seal.copy(intent = intent.copy(jobId = JobId(id(8))))))
        assertFalse(unrelated.any { it.classification == InventoryClassification.KNOWN_RESIDUE })
        assertTrue(unrelated.any { it.id == id(1) && it.classification == InventoryClassification.RETAINED })
        assertTrue(unrelated.any { it.id == id(5) && it.classification == InventoryClassification.BLOCKED })

        // Inverse contradiction: the outer envelope is valid and the inner metadata is the correct receipt, but the
        // outer Blob ID names a different valid Blob. The scanner must bind the outer fields, not discard them.
        val inverse = evidence("inverse", IngestJournalCodec.encodeSeal(seal), outerBlobId = 9)
        assertFalse(inverse.toString(), inverse.any { it.classification == InventoryClassification.KNOWN_RESIDUE })
        assertTrue(inverse.any { it.id == id(1) && it.classification == InventoryClassification.RETAINED })
        assertTrue(inverse.any { it.id == id(5) && it.classification == InventoryClassification.BLOCKED })
    }

    @Test fun `a malformed render payload does not mark producer coverage`() {
        val transaction = row(1, "RENDER", id(3), "COPYING", "renders/${id(2)}/page.bin", byteArrayOf(1))
        val result = diagnostic(queries { sql -> if (sql.journalRead()) transaction.fields() else null })
        assertEquals(InventoryOwnerCoverage.UNEXAMINED, result.ownerCoverage[InventoryOwnerFamily.RENDER_PRODUCERS])
        assertEquals(InventoryOwnerCoverage.UNEXAMINED, result.ownerCoverage[InventoryOwnerFamily.DRAFT_ASSOCIATION])
    }

    @Test fun `producer coverage is recorded after the job lookup runs`() {
        val intent = RenderFileIntent(TransactionId(id(1)), RenderId(id(2)), JobId(id(3)), id(4), 7, 2, hash,
            PageId(id(5)), SourceId(id(6)), SourceBlobId(id(7)), SourceId(id(6)), hash, hash, 3, hash,
            OutputSpec(PixelSize(11, 13), RenderPurpose.EXPORT))
        val transaction = row(1, "RENDER", id(3), "COPYING", intent.finalPath, intent.journalPayload(), attempt = 2)
        val result = diagnostic(queries { sql ->
            when {
                sql.journalRead() -> transaction.fields()
                sql.producerRead() -> producer(id(3), "PAGE_RENDER", null, hash, null)
                else -> null
            }
        })
        assertEquals(InventoryOwnerCoverage.PARTIAL, result.ownerCoverage[InventoryOwnerFamily.RENDER_PRODUCERS])
        assertEquals(InventoryOwnerCoverage.UNEXAMINED, result.ownerCoverage[InventoryOwnerFamily.DRAFT_ASSOCIATION])
    }

    @Test fun `draft association coverage is recorded for an ingest projection`() {
        val transaction = row(1, "INGEST", id(2), "COPYING", "sources/${id(5)}/original.bin", byteArrayOf(1))
            .copy(stage = "staging/${id(1)}/original.part")
        val result = diagnostic(queries { sql -> if (sql.journalRead()) transaction.fields() else null })
        assertEquals(InventoryOwnerCoverage.PARTIAL, result.ownerCoverage[InventoryOwnerFamily.DRAFT_ASSOCIATION])
        assertEquals(InventoryOwnerCoverage.PARTIAL, result.ownerCoverage[InventoryOwnerFamily.INGEST_PRODUCER])
    }

    @Test fun `a short OCR copy is interrupted before verification requires complete bytes`() {
        val input = byteArrayOf(11)
        val text = "complete".encodeToByteArray()
        val intent = OcrTextExportIntent(TransactionId(id(1)), ArtifactId(id(2)), JobId(id(3)),
            digest(input), digest(text), text.size.toLong())
        val transaction = row(1, "OCR_TEXT", id(2), "COPYING", "ocr-text-exports/${id(2)}/text.bin",
            intent.encode(), hash = intent.textSha256, count = intent.byteCount)
        write(scratch.root.toPath().resolve("store").resolve(checkNotNull(transaction.stage)), text.copyOf(2))
        val evidence = scan(queries { sql ->
            when {
                sql.journalRead() -> transaction.fields()
                sql.producerRead() -> producer(id(3), "PAGE_OCR", null, digest(input), input, 1)
                else -> null
            }
        })
        assertTrue(evidence.any { it.id == id(1) && it.classification == InventoryClassification.INTERRUPTED })
        assertFalse(evidence.any { it.reason == InventoryReason.BYTE_MISMATCH })
    }

    @Test fun `missing staging payload and seal have distinct opaque roles`() {
        val intent = RenderFileIntent(TransactionId(id(1)), RenderId(id(2)), JobId(id(3)), id(4), 7, 2, hash,
            PageId(id(5)), SourceId(id(6)), SourceBlobId(id(7)), SourceId(id(6)), hash, hash, 3, hash,
            OutputSpec(PixelSize(11, 13), RenderPurpose.EXPORT))
        val transaction = row(1, "RENDER", id(3), "SEALED", intent.finalPath, intent.journalPayload(),
            hash, hash, 1, 2)
        val evidence = scan(queries { sql ->
            when {
                sql.journalRead() -> transaction.fields()
                sql.producerRead() -> producer(id(3), "PAGE_RENDER", null, hash, null)
                else -> null
            }
        })
        val missing = evidence.filter { it.namespace == InventoryNamespace.STAGING && it.reason == InventoryReason.MISSING }
        val role = InventoryObservation::class.java.methods.singleOrNull { it.name == "getLeafRole" }
        assertNotNull("Staging diagnostics must expose a safe leaf role", role)
        assertEquals(setOf("PAYLOAD", "SEAL"), missing.map { role!!.invoke(it)?.toString() }.toSet())
    }

    @Test fun `exhausted enumeration does not claim unexamined ownership`() {
        DefaultStoreInventory(queries { null }, InventoryDirectories(scratch.root.toPath().resolve("store"))).use { scan ->
            val result = scan.read(scan.start, 16) {}
            assertTrue(result.complete)
            val getter = InventoryDiagnostic::class.java.methods.singleOrNull { it.name == "getOwnerCoverage" }
            assertNotNull("Enumeration must not stand in for family-specific owner coverage", getter)
            val coverage = checkNotNull(getter!!.invoke(result)).toString()
            for (family in listOf("SOURCE_PINS", "ACCEPTED_RENDERS", "PUBLICATIONS", "SHARE_LEASES",
                "MASK_REFERENCES", "OCR_OBSERVATION", "OCR_CONSENT")) {
                assertTrue("$family absent: $coverage", "$family=UNEXAMINED" in coverage)
            }
        }
    }

    private fun scan(rows: DefaultInventoryQueries,
        root: Path = scratch.root.toPath().resolve("store"),
    ): List<InventoryObservation> = diagnostic(rows, root).observations

    private fun diagnostic(rows: DefaultInventoryQueries,
        root: Path = scratch.root.toPath().resolve("store"),
    ): InventoryDiagnostic = DefaultStoreInventory(rows, InventoryDirectories(root)).use { scan ->
        val observations = mutableListOf<InventoryObservation>()
        var ticket: InventoryContinuation? = scan.start
        var last: InventoryDiagnostic? = null
        repeat(60) {
            val next = ticket ?: return@use checkNotNull(last).copy(observations = observations)
            val page = scan.read(next, 1) {}
            observations += page.observations
            last = page
            ticket = page.continuation
        }
        error("One-unit scan did not terminate")
    }

    private fun row(tx: Int, kind: String, owner: String, state: String, target: String, payload: ByteArray,
        seal: String? = null, hash: String? = null, count: Long? = null, attempt: Long = 1,
    ) = Journal(1, id(tx), kind, owner, state, "staging/${id(tx)}/derived.part", target, seal, hash, count,
        payload, attempt, null, true)

    private fun Journal.fields(): List<Any?> =
        listOf(key, id, kind, owner, state, stage, target, seal, hash, count, payload, attempt, role, 1L)

    private fun String.journalRead() = "AS validNullableFields" in this && "rowid >" !in this
    private fun String.producerRead() = lineSequence().any { it.trim() == "FROM Job" }

    private fun producer(id: String, kind: String, snapshot: String?, digest: String, input: ByteArray?, attempt: Long = 3) =
        // Producer execution attempt and lease generation occupy separate columns, even when equal in the fixture.
        listOf(id, kind, "SUCCEEDED", snapshot, digest, input, attempt, 1L, if (snapshot == null) 1L else 0L, attempt)

    private fun queries(record: (String) -> List<Any?>?): DefaultInventoryQueries {
        val db = proxy<SupportSQLiteDatabase> { name, args ->
            check(name == "query")
            val fields = record((args.single() as SupportSQLiteQuery).sql)
            proxy<Cursor> { method, cursorArgs ->
                when (method) {
                    "moveToFirst" -> fields != null
                    "close" -> null
                    "isNull" -> checkNotNull(fields)[cursorArgs.single() as Int] == null
                    "getLong" -> checkNotNull(fields)[cursorArgs.single() as Int] as Long
                    "getString", "getBlob" -> checkNotNull(fields)[cursorArgs.single() as Int]
                    else -> error(method)
                }
            }
        }
        return DefaultInventoryQueries(db)
    }

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any>) -> Any?): T = T::class.java.cast(
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        },
    )!!

    private fun write(path: java.nio.file.Path, bytes: ByteArray) {
        Files.createDirectories(path.parent)
        Files.write(path, bytes)
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun id(number: Int) = "00000000-0000-0000-0000-${number.toString().padStart(12, '0')}"
    private val hash = "7".repeat(64)
}
