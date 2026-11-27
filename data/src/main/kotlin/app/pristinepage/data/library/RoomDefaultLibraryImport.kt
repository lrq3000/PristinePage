package app.pristinepage.data.library

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.data.db.FileTransactionRow
import app.pristinepage.data.db.OcrPageWorkRow
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import app.pristinepage.data.model.requireOpaqueId
import app.pristinepage.data.repository.RoomMetadataAccess
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Private receipt identity; neither a receipt nor a missing receipt grants authority to start copying. */
internal data class DefaultLibraryImportBinding(
    val operationId: String, val issuedAt: LibraryActivation, val source: LibraryGeneration, val candidate: LibraryObjectTransfer.ObjectId,
) {
    init {
        requireOpaqueId(operationId)
        require(candidate.byteCount in 512..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES && candidate.byteCount % 512 == 0L)
        require(source.catalog.byteCount in 512..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES && source.catalog.byteCount % 512 == 0L)
    }

    fun receipt(): ByteArray =
        "$RECEIPT_TAG\n$operationId\n${issuedAt.libraryId}\n${issuedAt.number}\n${candidate.byteCount}\n${candidate.sha256}\n"
            .toByteArray(Charsets.US_ASCII) + source.encode()

    companion object {
        internal const val RECEIPT_TAG = "pristinepage-default-import-complete-v1"
    }
}

/** Apply an append-only delta to the existing Room database. The caller owns the activation fence, closed candidate and original-byte proof. There are no provider calls or private file writes in this transaction. */
internal class RoomDefaultLibraryImport(context: Context, private val database: PristineDatabase) {
    private val metadata = RoomMetadataAccess(database)
    private val catalog = RoomLibrarySavedCatalog(database)
    private val ocrOwners = RoomDefaultImportOcrOwners(database)
    private val savedOcr = RoomLibrarySavedOcr(database)
    private val reader = RoomLibraryCatalogReader(context.applicationContext, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)

    suspend fun prepareOcr(baseline: Snapshot, candidate: LibraryCatalogMerge.Candidate): DefaultImportOcrReview =
        withContext(Dispatchers.IO) {
            val checkpoint = { coroutineContext.ensureActive() }
            metadata.transaction {
                val sql = database.openHelper.readableDatabase
                DefaultImportOcrReview.prepare(baseline, candidate, checkpoint, isJobOccupied = { id ->
                    sql.query("SELECT 1 FROM Job WHERE jobId=?", arrayOf(id)).use { it.moveToFirst() }
                }) { page -> ocrOwners.observe(page)?.pointer }
            }
        }

    /** Checks live metadata before the caller may begin a new private file intent. No mutation is admitted on an existing receipt. */
    suspend fun requireFreshFileAdmission(binding: DefaultLibraryImportBinding, baseline: Snapshot,
        candidate: LibraryCatalogMerge.Candidate, stage: File, requireCurrent: () -> Unit,
    ) = requireFreshFileAdmission(binding, baseline, candidate, stage, null, requireCurrent)

    suspend fun requireFreshFileAdmission(binding: DefaultLibraryImportBinding, baseline: Snapshot,
        candidate: LibraryCatalogMerge.Candidate, stage: File, review: DefaultImportOcrReview?, requireCurrent: () -> Unit,
    ) = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        verifyStage(binding, candidate.catalog, stage, requireCurrent, checkpoint)
        metadata.transaction {
            val sql = database.openHelper.readableDatabase
            if (hasReceipt(sql, binding, binding.receipt())) throw IOException("The private library import is already complete")
            admittedDelta(sql, baseline, candidate, review, checkpoint)
            Unit
        }
        requireCurrent()
        checkpoint()
    }

    /** The caller must retain its exact Default graph/operation lease from preflight through completion. A late refusal can withhold delivery, never roll back a completed transaction. */
    suspend fun commit(binding: DefaultLibraryImportBinding, baseline: Snapshot, candidate: LibraryCatalogMerge.Candidate, stage: File,
        requireCurrent: () -> Unit,
    ): Boolean = commit(binding, baseline, candidate, stage, null, requireCurrent)

    suspend fun commit(binding: DefaultLibraryImportBinding, baseline: Snapshot, candidate: LibraryCatalogMerge.Candidate, stage: File,
        matchProof: DefaultImportMatchProof?, requireCurrent: () -> Unit,
    ): Boolean = commit(binding, baseline, candidate, stage, matchProof, null, requireCurrent)

    suspend fun commit(binding: DefaultLibraryImportBinding, baseline: Snapshot, candidate: LibraryCatalogMerge.Candidate, stage: File,
        matchProof: DefaultImportMatchProof?, review: DefaultImportOcrReview?, requireCurrent: () -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        requireCurrent()
        val receipt = binding.receipt()
        // A terminal retry recognizes only the receipt. It does not reopen the stage, source folder, or file writer.
        if (hasReceipt(database.openHelper.readableDatabase, binding, receipt)) {
            checkpoint()
            requireCurrent()
            return@withContext false
        }
        if (candidate.requiredMatches.isNotEmpty() && matchProof == null) throw IOException("The matched library originals were not compared")
        matchProof?.requireExact(candidate)
        verifyStage(binding, candidate.catalog, stage, requireCurrent, checkpoint)
        metadata.transaction {
            val sql = database.openHelper.writableDatabase
            if (hasReceipt(sql, binding, receipt)) return@transaction false
            val admitted = admittedDelta(sql, baseline, candidate, review, checkpoint)
            val delta = admitted.delta
            checkpoint()
            val writtenCounts = catalog.applyDefaultImportInTransaction(delta, admitted.expectedOcr, checkpoint)
            database.ingestPreparation().insertFileTransaction(FileTransactionRow(binding.operationId, KIND,
                binding.operationId, "COMMITTED", null, null, null, null, null, receipt, 1, null, System.currentTimeMillis()))
            // The receipt may have its own effects. Prove the complete final state inside the same rollback boundary.
            catalog.verifyWrittenIntegrityInTransaction(checkpoint)
            for (result in delta.insertedOcr()) {
                checkpoint()
                savedOcr.verifyInTransaction(result)
            }
            for (owner in admitted.retainedOcr) {
                checkpoint()
                ocrOwners.requireRetained(owner)
            }
            val after = catalog.captureInTransaction(checkpoint)
            requireExactLibraryAlbums(after.albums, candidate.catalog.albums, checkpoint)
            requireSameOriginals(after, candidate.catalog, keepCounts = false)
            val priorRefs = baseline.sources.associate { it.sourceId to it.refCount }
            val priorCounts = baseline.originals.associate { it.sourceBlobId to it.sourceCount }
            val newCounts = delta.newRows.sources.groupingBy { it.sourceBlobId }.eachCount()
            if (after.sources.any { it.refCount != (writtenCounts[it.sourceId] ?: priorRefs[it.sourceId]) } ||
                after.originals.any { it.sourceCount != (priorCounts[it.sourceBlobId] ?: newCounts[it.sourceBlobId]?.toLong()) }
            ) throw IOException("The live library original ownership changed")
            for ((source, count) in writtenCounts) {
                checkpoint()
                if (database.catalog().countSourceReferences(source) != count) throw IOException("The live library source pins changed")
            }
            if (!hasReceipt(sql, binding, receipt)) throw IOException("The library import receipt could not be verified")
            checkpoint()
            true
        }.also {
            checkpoint()
            requireCurrent()
        }
    }

    private fun verifyStage(binding: DefaultLibraryImportBinding, candidate: Snapshot, stage: File,
        requireCurrent: () -> Unit, checkpoint: () -> Unit,
    ) {
        // The caller pins this closed, private stage. Verify actual bytes and rows outside the live database writer.
        requireCurrent()
        if (fingerprintClosedLibraryCatalog(stage, checkpoint) != binding.candidate) throw IOException("The verified library import stage changed")
        reader.verifyStagedProjection(stage, candidate, checkpoint)
        if (fingerprintClosedLibraryCatalog(stage, checkpoint) != binding.candidate) throw IOException("The verified library import stage changed")
        requireCurrent()
        checkpoint()
    }

    private data class Admission(val delta: DefaultImportDelta, val expectedOcr: Map<String, OcrPageWorkRow?>,
        val retainedOcr: List<RoomDefaultImportOcrOwners.Owner>,
    )

    private fun admittedDelta(sql: SupportSQLiteDatabase, baseline: Snapshot, candidate: LibraryCatalogMerge.Candidate, review: DefaultImportOcrReview?,
        checkpoint: () -> Unit,
    ): Admission {
        val before = catalog.captureInTransaction(checkpoint)
        requireExactLibraryAlbums(before.albums, baseline.albums, checkpoint)
        requireSameOriginals(before, baseline, keepCounts = true)
        val delta = DefaultImportDelta.derive(before, candidate, checkpoint)
        val expectedOcr = HashMap<String, OcrPageWorkRow?>()
        val retainedOcr = ArrayList<RoomDefaultImportOcrOwners.Owner>()
        var evidenceBytes = 0L
        for (patch in delta.patches) for (edit in patch.edits) {
            checkpoint()
            val incoming = edit.importedOcr ?: continue
            val page = edit.original.pageId
            val admitted = review ?: throw IOException("The matched library OCR replacement was not reviewed")
            val expected = admitted.expectedCurrent(candidate, page)
            val observed = ocrOwners.observe(edit.original)
            if (observed?.pointer != expected || expected != null && incoming.intent.generation <= expected.generation) {
                throw IOException("The current private OCR work changed")
            }
            expectedOcr[page] = expected
            for (owner in observed?.owners.orEmpty()) {
                // Charge both the recovered canonical envelope and the detached Room row retained through rollback.
                evidenceBytes += 2L * owner.job.input.size + 512
                if (evidenceBytes > 16L * 1024 * 1024) throw IOException("The retained OCR work exceeds the import verification budget")
                retainedOcr += owner
            }
        }
        delta.requireQuiescentOcr { original ->
            checkpoint()
            ocrOwners.eligibleInFlight(original)
        }
        requireVacancy(sql, delta, checkpoint)
        return Admission(delta, expectedOcr, retainedOcr)
    }

    private fun requireVacancy(sql: SupportSQLiteDatabase, delta: DefaultImportDelta, checkpoint: () -> Unit) {
        fun absent(table: String, key: String, ids: List<String>) {
            for (chunk in ids.chunked(96)) {
                checkpoint()
                val parameters = List(chunk.size) { "?" }.joinToString(",")
                val query = PRIVATE_ID_OCCUPANCY.replace("\$table", table).replace("\$key", key).replace("\$parameters", parameters)
                sql.query(query, chunk.toTypedArray()).use {
                    if (it.moveToFirst()) throw IOException("A private library import identity is already occupied")
                }
            }
        }
        val pages = delta.insertedPages().toList()
        val ocr = delta.insertedOcr().toList()
        absent("Document", "documentId", delta.newRows.albums.map { it.row.documentId })
        absent("Page", "pageId", pages.map { it.row.pageId })
        absent("Source", "sourceId", delta.newRows.sources.map { it.sourceId })
        absent("SourceBlob", "sourceBlobId", delta.newRows.originals.map { it.sourceBlobId })
        absent("SourceBlob", "relativePath", delta.newRows.originals.map { it.relativePath })
        absent("UndoEntry", "undoId", (delta.newRows.albums.flatMap { it.undo } + delta.patches.flatMap { it.undo }).map { it.id })
        absent("Job", "jobId", ocr.map { it.producerId.value })
        absent("Job", "idempotenceKey", ocr.map { it.intent.key })
    }

    private fun requireSameOriginals(actual: Snapshot, expected: Snapshot, keepCounts: Boolean) {
        val sources = { snapshot: Snapshot -> snapshot.sources.map { if (keepCounts) it else it.copy(refCount = 0) }.toSet() }
        val originals = { snapshot: Snapshot -> snapshot.originals.map { if (keepCounts) it else it.copy(sourceCount = 0) }.toSet() }
        if (sources(actual) != sources(expected) || originals(actual) != originals(expected) || actual.days.toSet() != expected.days.toSet()) {
            throw IOException("The live library source bindings changed")
        }
    }

    private companion object {
        private const val PRIVATE_ID_OCCUPANCY = "SELECT 1 FROM \$table WHERE \$key IN (\$parameters) LIMIT 1"
    }
}

/** This reader cannot obtain a new connection. Its owner holds the exact open Default graph across the call. */
internal class DefaultImportReceiptRead(private val sql: SupportSQLiteDatabase) {
    fun completed(binding: DefaultLibraryImportBinding): Boolean = query { hasReceipt(sql, binding, binding.receipt()) }

    /** A key collision is retained evidence even if it is not an import receipt. */
    fun hasRetainedAttempt(operation: String): Boolean = query {
        requireOpaqueId(operation)
        sql.query("SELECT 1 FROM FileTransaction WHERE transactionId=?", arrayOf<Any>(operation)).use { it.moveToFirst() }
    }

    /** Only an indexed ID list, with malformed rows distinguishable from absence. */
    fun retainedReceiptIds(limit: Int, checkpoint: () -> Unit): List<String> {
        require(limit in 1..129)
        return query {
            sql.query(RETAINED_RECEIPT_IDS, arrayOf<Any>(KIND, limit)).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        checkpoint()
                        add(cursor.getString(0))
                    }
                }
            }
        }
    }

    private fun <T> query(read: () -> T): T {
        fun closed() = IOException("The exact Default library is not open")
        if (!sql.isOpen) throw closed()
        return try { read() }
        catch (_: SQLiteException) { throw IOException("The private library import receipt could not be verified") }
        catch (canceled: CancellationException) { throw canceled }
        catch (failure: IllegalStateException) {
            if (!sql.isOpen) throw closed()
            throw failure
        }
    }
}

private const val KIND = "LIBRARY_IMPORT"
private const val RETAINED_RECEIPT_IDS = """SELECT CASE WHEN
    typeof(transactionId)='text' AND length(CAST(transactionId AS BLOB))=36
    AND length(transactionId)=36 AND transactionId GLOB '????????-????-????-????-????????????'
    AND length(replace(transactionId,'-',''))=32 AND transactionId NOT GLOB '*[^0-9a-f-]*'
    AND ownerId IS transactionId AND attempt=1 AND state='COMMITTED'
    THEN transactionId ELSE '' END AS transactionId
    FROM FileTransaction WHERE kind=? ORDER BY ownerId,attempt LIMIT ?"""

private fun hasReceipt(sql: SupportSQLiteDatabase, binding: DefaultLibraryImportBinding, receipt: ByteArray): Boolean =
    sql.query("""SELECT kind=? AND ownerId=? AND state='COMMITTED' AND attempt=1
            AND stagingPath IS NULL AND finalPath IS NULL AND sealSha256 IS NULL
            AND expectedByteSha256 IS NULL AND expectedByteCount IS NULL AND errorCode IS NULL
            AND typeof(payload)='blob' AND payload=?
            FROM FileTransaction WHERE transactionId=?""",
        arrayOf<Any>(KIND, binding.operationId, receipt, binding.operationId)).use {
        if (!it.moveToFirst()) false
        else if (it.getInt(0) == 1) true
        else throw IOException("The library import operation was already used for another exact binding")
    }
