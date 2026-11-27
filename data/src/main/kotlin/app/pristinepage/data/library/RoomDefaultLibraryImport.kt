package app.pristinepage.data.library

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.data.db.FileTransactionRow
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

/** First live-store commit boundary: add independent albums to the existing Room database. The caller owns the activation fence, closed candidate proof, and verified missing-original publication. There are no provider calls or private file writes in this transaction. */
internal class RoomDefaultLibraryImport(context: Context, private val database: PristineDatabase) {
    private val metadata = RoomMetadataAccess(database)
    private val catalog = RoomLibrarySavedCatalog(database)
    private val reader = RoomLibraryCatalogReader(context.applicationContext, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)

    /** Checks live metadata before the caller may begin a new private file intent. No mutation is admitted on an existing receipt. */
    suspend fun requireFreshFileAdmission(binding: DefaultLibraryImportBinding, baseline: Snapshot,
        candidate: LibraryCatalogMerge.Candidate, stage: File, requireCurrent: () -> Unit,
    ) = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        verifyStage(binding, candidate.catalog, stage, requireCurrent, checkpoint)
        metadata.transaction {
            val sql = database.openHelper.readableDatabase
            if (hasReceipt(sql, binding, binding.receipt())) throw IOException("The private library import is already complete")
            admittedDelta(sql, baseline, candidate, checkpoint)
            Unit
        }
        requireCurrent()
        checkpoint()
    }

    /** The caller must retain its exact Default graph/operation lease from preflight through completion. A late refusal can withhold delivery, never roll back a completed transaction. */
    suspend fun commit(binding: DefaultLibraryImportBinding, baseline: Snapshot, candidate: LibraryCatalogMerge.Candidate, stage: File,
        requireCurrent: () -> Unit,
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
        verifyStage(binding, candidate.catalog, stage, requireCurrent, checkpoint)
        metadata.transaction {
            val sql = database.openHelper.writableDatabase
            if (hasReceipt(sql, binding, receipt)) return@transaction false
            val delta = admittedDelta(sql, baseline, candidate, checkpoint)
            checkpoint()
            catalog.insertNewAlbumsInTransaction(delta, checkpoint)
            val after = catalog.captureInTransaction(checkpoint)
            requireExactLibraryAlbums(after.albums, candidate.catalog.albums, checkpoint)
            requireSameOriginals(after, candidate.catalog, keepCounts = false)
            requireRetainedOriginals(after, baseline)
            checkpoint()
            database.ingestPreparation().insertFileTransaction(FileTransactionRow(binding.operationId, KIND,
                binding.operationId, "COMMITTED", null, null, null, null, null, receipt, 1, null, System.currentTimeMillis()))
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

    private fun admittedDelta(sql: SupportSQLiteDatabase, baseline: Snapshot, candidate: LibraryCatalogMerge.Candidate,
        checkpoint: () -> Unit,
    ): Snapshot {
        val before = catalog.captureInTransaction(checkpoint)
        requireExactLibraryAlbums(before.albums, baseline.albums, checkpoint)
        requireSameOriginals(before, baseline, keepCounts = true)
        val delta = additionalAlbums(before, candidate, checkpoint)
        requireVacancy(sql, delta, checkpoint)
        return delta
    }

    private fun requireVacancy(sql: SupportSQLiteDatabase, delta: Snapshot, checkpoint: () -> Unit) {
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
        val pages = delta.albums.flatMap { it.pages }
        val ocr = pages.mapNotNull { it.savedOcr }
        absent("Document", "documentId", delta.albums.map { it.row.documentId })
        absent("Page", "pageId", pages.map { it.row.pageId })
        absent("Source", "sourceId", delta.sources.map { it.sourceId })
        absent("SourceBlob", "sourceBlobId", delta.originals.map { it.sourceBlobId })
        absent("SourceBlob", "relativePath", delta.originals.map { it.relativePath })
        absent("UndoEntry", "undoId", delta.albums.flatMap { a -> a.undo.map { it.id } })
        absent("Job", "jobId", ocr.map { it.producerId.value })
        absent("Job", "idempotenceKey", ocr.map { it.intent.key })
    }

    private fun additionalAlbums(before: Snapshot, merged: LibraryCatalogMerge.Candidate, checkpoint: () -> Unit): Snapshot {
        val result = merged.catalog
        if (merged.requiredMatches.isNotEmpty()) throw IOException("This library import needs a matched-album transaction")
        val existingAlbums = before.albums.mapTo(HashSet()) { it.row.documentId }
        requireExactLibraryAlbums(result.albums.filter { it.row.documentId in existingAlbums }, before.albums, checkpoint)
        requireRetainedOriginals(result, before)
        val existingSources = before.sources.mapTo(HashSet()) { it.sourceId }
        val existingBlobs = before.originals.mapTo(HashSet()) { it.sourceBlobId }
        val albums = result.albums.filterNot { it.row.documentId in existingAlbums }
        val sources = result.sources.filterNot { it.sourceId in existingSources }
        val originals = result.originals.filterNot { it.sourceBlobId in existingBlobs }
        val sourceIds = sources.mapTo(HashSet()) { it.sourceId }
        val blobIds = originals.mapTo(HashSet()) { it.sourceBlobId }
        if (albums.flatMap { it.pages }.mapTo(HashSet()) { it.row.sourceId } != sourceIds ||
            sources.mapTo(HashSet()) { it.sourceBlobId } != blobIds || blobIds != merged.incomingBlobByCandidate.keys
        ) throw IOException("The new library albums do not own their exact original and source rows")
        return Snapshot(albums, sources, originals, result.days.filter { it.sourceBlobId in blobIds })
    }

    private fun requireRetainedOriginals(actual: Snapshot, expected: Snapshot) {
        val sourceIds = expected.sources.mapTo(HashSet()) { it.sourceId }
        val blobIds = expected.originals.mapTo(HashSet()) { it.sourceBlobId }
        val retained = Snapshot(emptyList(), actual.sources.filter { it.sourceId in sourceIds },
            actual.originals.filter { it.sourceBlobId in blobIds }, actual.days.filter { it.sourceBlobId in blobIds })
        requireSameOriginals(retained, expected, keepCounts = true)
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
