package app.pristinepage.data.db

import android.database.Cursor
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.core.library.LibraryScanName
import app.pristinepage.data.files.InventoryNamespace
import app.pristinepage.data.model.IngestJournalCommit

/** Project only addressed locators and bounded metadata. No URI, OCR text, recipe, execution or Undo payload is selected. */
internal class DefaultInventoryQueries(private val db: SupportSQLiteDatabase) {
    enum class Catalog(val namespace: InventoryNamespace, val projection: String, val pk: String) {
        SOURCE(InventoryNamespace.SOURCES, SOURCE_PROJECTION, "sourceBlobId"),
        RENDER(InventoryNamespace.RENDERS, RENDER_PROJECTION, "renderId"),
        EXPORT(InventoryNamespace.EXPORTS, EXPORT_PROJECTION, "artifactId"),
        MASK(InventoryNamespace.MASKS, MASK_PROJECTION, "maskId"),
    }

    data class Member(
        val key: Long, val id: String?, val parent: String?, val state: String?, val path: String?,
        val hash: String?, val count: Long?,
    )

    data class Journal(
        val key: Long, val id: String?, val kind: String?, val owner: String?, val state: String?,
        val stage: String?, val target: String?, val seal: String?, val hash: String?, val count: Long?,
        val payload: ByteArray?, val attempt: Long?, val role: String?, val validNullableFields: Boolean,
    )

    data class Producer(
        val id: String?, val kind: String?, val state: String?, val snapshot: String?,
        val digest: String?, val input: ByteArray?, val executionAttempt: Long?, val unleased: Boolean, val detached: Boolean,
        val leaseGeneration: Long?,
    )

    data class CurrentIngestOwner(val batchId: String?, val itemKey: Long, val batchKey: Long)
    data class CommittedIngestSource(val blobKey: Long, val sourceKey: Long, val pageKey: Long, val sourceCount: Long?)

    fun memberAfter(kind: Catalog, after: Long?): Member? = next(kind.projection, after, ::member)

    fun member(kind: Catalog, id: String): Member? =
        one("${kind.projection} WHERE ${kind.pk} = ?", arrayOf(id), ::member)

    fun journalAfter(after: Long?): Journal? = next(JOURNAL_PROJECTION, after, ::journal)

    fun journal(id: String): Journal? =
        one("$JOURNAL_PROJECTION WHERE transactionId = ?", arrayOf(id), ::journal)

    fun journalByKey(key: Long): Journal? =
        one("$JOURNAL_PROJECTION WHERE rowid = ?", arrayOf(key), ::journal)

    fun ocrJournal(artifact: String): Journal? =
        one("$JOURNAL_PROJECTION WHERE kind = 'OCR_TEXT' AND ownerId = ? AND attempt = 1", arrayOf(artifact), ::journal)

    /** Seek one row at a time even for malformed keys or a missing index on finalPath. No OFFSET, unbounded sort, or hidden scan through a filtered prefix. */
    fun journalTargetAfter(after: Long?, target: String): Pair<Long, Boolean>? =
        next(JOURNAL_TARGET_PROJECTION, after, { it.getLong(0) to (it.getLong(1) == 1L) }, arrayOf(target))

    fun producerById(id: String): Producer? = producer("jobId", id)

    fun ingestProducer(owner: String, attempt: Long): Producer? =
        producer("idempotenceKey", "ingest-v1:$owner:$attempt")

    private fun producer(key: String, value: String): Producer? =
        one("$PRODUCER_PROJECTION WHERE $key = ?", arrayOf(value)) {
            Producer(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4),
                it.getBlob(5), it.nullableLong(6), it.getLong(7) == 1L, it.getLong(8) == 1L, it.nullableLong(9))
        }

    /** One point join for the addressed ITEM and its current parent BATCH; v8 does not record its historical parent. */
    fun ingestOwner(session: String, document: String, page: String, transaction: String, state: String): CurrentIngestOwner? =
        one(INGEST_OWNER_PROJECTION, arrayOf(session, document, page, transaction, state)) {
            CurrentIngestOwner(it.getString(0), it.getLong(1), it.getLong(2))
        }

    fun committedIngest(receipt: IngestJournalCommit, path: String): CommittedIngestSource? {
        val seal = receipt.seal
        val intent = seal.intent
        val inspection = seal.inspection
        return one(COMMITTED_INGEST_PROJECTION, arrayOf<Any?>(
            intent.sourceBlobId.value, intent.transactionId.value, seal.sourceByteHash, seal.byteCount,
            intent.sourceId.value, intent.pageId.value, intent.documentId.value, inspection.mime,
            inspection.encodedSize.width, inspection.encodedSize.height, inspection.normalizedSize.width,
            inspection.normalizedSize.height, inspection.exifOrientation, inspection.conversionFingerprint,
            inspection.profileSha256, inspection.sourcePixelHash, path, seal.captureDate?.epochDay,
            receipt.libraryFilename, receipt.libraryFilename?.let(LibraryScanName::comparisonKey),
            if (seal.captureDate != null) 1 else 0,
        )) { CommittedIngestSource(it.getLong(0), it.getLong(1), it.getLong(2), it.nullableLong(3)) }
    }

    fun namedSnapshot(id: String, hash: String): Boolean =
        one("SELECT 1 FROM ExportSnapshot WHERE snapshotId = ? AND snapshotSha256 = ?", arrayOf(id, hash)) { true } ?: false

    private fun member(c: Cursor) =
        Member(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
            c.getString(5), c.nullableLong(6))

    private fun journal(c: Cursor) =
        Journal(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
            c.getString(6), c.getString(7), c.getString(8), c.nullableLong(9), c.getBlob(10), c.nullableLong(11),
            c.getString(12), c.getLong(13) == 1L)

    private fun Cursor.nullableLong(index: Int): Long? = if (isNull(index)) null else getLong(index)

    private fun <T> next(projection: String, after: Long?, decode: (Cursor) -> T, args: Array<out Any> = emptyArray()): T? =
        if (after == null) one("$projection ORDER BY rowid LIMIT 1", args, decode)
        else one("$projection WHERE rowid > ? ORDER BY rowid LIMIT 1", arrayOf(*args, after), decode)

    private fun <T> one(sql: String, args: Array<out Any?>, decode: (Cursor) -> T): T? =
        db.query(SimpleSQLiteQuery(sql, args)).use { if (it.moveToFirst()) decode(it) else null }
}

// CAST AS BLOB measures the full stored byte extent, including any suffix following NUL. CASE prevents oversized/wrong-type values from reaching CursorWindow at all.
private const val SOURCE_PROJECTION = """
    SELECT rowid AS key,
           CASE WHEN typeof(sourceBlobId) = 'text' AND length(CAST(sourceBlobId AS BLOB)) = 36 THEN sourceBlobId END AS id,
           CASE WHEN typeof(ingestTransactionId) = 'text' AND length(CAST(ingestTransactionId AS BLOB)) = 36 THEN ingestTransactionId END,
           CASE WHEN state IN ('READY', 'QUARANTINED', 'DELETING') THEN state END,
           CASE WHEN typeof(relativePath) = 'text' AND length(CAST(relativePath AS BLOB)) <= 100 THEN relativePath END,
           CASE WHEN typeof(byteSha256) = 'text' AND length(CAST(byteSha256 AS BLOB)) = 64 THEN byteSha256 END,
           CASE WHEN typeof(byteCount) = 'integer' THEN byteCount END AS byteCount
      FROM SourceBlob
"""

private const val RENDER_PROJECTION = """
    SELECT rowid, CASE WHEN typeof(renderId) = 'text' AND length(CAST(renderId AS BLOB)) = 36 THEN renderId END,
           CASE WHEN typeof(jobId) = 'text' AND length(CAST(jobId AS BLOB)) = 36 THEN jobId END,
           CASE WHEN state IN ('READY', 'QUARANTINED', 'DELETING') THEN state END,
           CASE WHEN typeof(relativePath) = 'text' AND length(CAST(relativePath AS BLOB)) <= 100 THEN relativePath END,
           CASE WHEN typeof(byteSha256) = 'text' AND length(CAST(byteSha256 AS BLOB)) = 64 THEN byteSha256 END,
           CASE WHEN typeof(byteCount) = 'integer' THEN byteCount END
      FROM RenderedPage
"""

private const val EXPORT_PROJECTION = """
    SELECT rowid, CASE WHEN typeof(artifactId) = 'text' AND length(CAST(artifactId AS BLOB)) = 36 THEN artifactId END,
           CASE WHEN typeof(snapshotId) = 'text' AND length(CAST(snapshotId AS BLOB)) = 36 THEN snapshotId END,
           CASE WHEN state IN ('READY', 'QUARANTINED', 'DELETING') THEN state END,
           CASE WHEN typeof(relativePath) = 'text' AND length(CAST(relativePath AS BLOB)) <= 100 THEN relativePath END,
           CASE WHEN typeof(byteSha256) = 'text' AND length(CAST(byteSha256 AS BLOB)) = 64 THEN byteSha256 END,
           CASE WHEN typeof(byteCount) = 'integer' THEN byteCount END
      FROM ExportArtifact
"""

private const val MASK_PROJECTION = """
    SELECT rowid, CASE WHEN typeof(maskId) = 'text' AND length(CAST(maskId AS BLOB)) = 36 THEN maskId END,
           NULL, CASE WHEN state IN ('READY', 'QUARANTINED', 'DELETING') THEN state END,
           CASE WHEN typeof(relativePath) = 'text' AND length(CAST(relativePath AS BLOB)) <= 100 THEN relativePath END,
           NULL, NULL
      FROM Mask
"""

private const val JOURNAL_PROJECTION = """
    SELECT rowid, CASE WHEN typeof(transactionId) = 'text' AND length(CAST(transactionId AS BLOB)) = 36 THEN transactionId END,
           CASE WHEN typeof(kind) = 'text' AND length(CAST(kind AS BLOB)) <= 32 THEN kind END,
           CASE WHEN typeof(ownerId) = 'text' AND length(CAST(ownerId AS BLOB)) <= 80 THEN ownerId END AS owner,
           CASE WHEN typeof(state) = 'text' AND length(CAST(state AS BLOB)) <= 32 THEN state END,
           CASE WHEN typeof(stagingPath) = 'text' AND length(CAST(stagingPath AS BLOB)) <= 100 THEN stagingPath END,
           CASE WHEN typeof(finalPath) = 'text' AND length(CAST(finalPath AS BLOB)) <= 100 THEN finalPath END AS target,
           CASE WHEN typeof(sealSha256) = 'text' AND length(CAST(sealSha256 AS BLOB)) = 64 THEN sealSha256 END,
           CASE WHEN typeof(expectedByteSha256) = 'text' AND length(CAST(expectedByteSha256 AS BLOB)) = 64 THEN expectedByteSha256 END,
           CASE WHEN typeof(expectedByteCount) = 'integer' THEN expectedByteCount END,
           CASE WHEN kind IN ('INGEST', 'RENDER', 'EXPORT', 'OCR_TEXT') AND
                     typeof(payload) = 'blob' AND length(payload) BETWEEN 1 AND 524288 THEN payload END AS payload,
           CASE WHEN typeof(attempt) = 'integer' AND attempt > 0 THEN attempt END,
           CASE WHEN kind = 'INGEST' AND EXISTS(SELECT 1 FROM ImportSession i JOIN AtelierDraft d ON d.stagingDocumentId = i.documentId WHERE i.sessionId = FileTransaction.ownerId)
                THEN 'DRAFT'
                WHEN kind='DELETE_DOCUMENT' AND state='COMMITTED' AND attempt=1 AND stagingPath IS NULL AND finalPath IS NULL
                    AND sealSha256 IS NULL AND expectedByteCount IS NULL AND expectedByteSha256 IS NULL AND errorCode IS NULL
                    AND typeof(payload)='blob' AND length(payload) BETWEEN 33 AND 524288
                    AND EXISTS(SELECT 1 FROM Confirmation c JOIN Document d ON d.documentId=c.documentId
                        WHERE c.confirmationId=FileTransaction.transactionId AND c.documentId=FileTransaction.ownerId
                          AND c.action='DELETE_DOCUMENT' AND c.consumedAt=FileTransaction.updatedAt
                          AND d.lifecycle='TOMBSTONED' AND d.deletedAt=c.consumedAt AND d.documentRevision=c.documentRevision+1)
                THEN 'METADATA_ONLY' END,
           (sealSha256 IS NULL OR (typeof(sealSha256) = 'text' AND length(CAST(sealSha256 AS BLOB)) = 64)) AND
           (expectedByteSha256 IS NULL OR (typeof(expectedByteSha256) = 'text' AND length(CAST(expectedByteSha256 AS BLOB)) = 64)) AND
           (expectedByteCount IS NULL OR typeof(expectedByteCount) = 'integer') AS validNullableFields
      FROM FileTransaction
"""

private const val JOURNAL_TARGET_PROJECTION = """
    SELECT rowid, CASE WHEN kind IN ('INGEST', 'RENDER', 'EXPORT', 'OCR_TEXT') AND finalPath = ? THEN 1 ELSE 0 END
      FROM FileTransaction
"""

private const val PRODUCER_PROJECTION = """
    SELECT CASE WHEN typeof(jobId) = 'text' AND length(CAST(jobId AS BLOB)) = 36 THEN jobId END,
           CASE WHEN typeof(kind) = 'text' AND length(CAST(kind AS BLOB)) <= 32 THEN kind END,
           CASE WHEN typeof(state) = 'text' AND length(CAST(state AS BLOB)) <= 32 THEN state END,
           CASE WHEN typeof(snapshotId) = 'text' AND length(CAST(snapshotId AS BLOB)) = 36 THEN snapshotId END,
           CASE WHEN typeof(canonicalInputSha256) = 'text' AND length(CAST(canonicalInputSha256 AS BLOB)) = 64 THEN canonicalInputSha256 END,
           CASE WHEN typeof(input) = 'blob' AND length(input) BETWEEN 1 AND 524288 THEN input END,
           CASE WHEN typeof(attempt) = 'integer' THEN attempt END AS executionAttempt,
           leaseOwner IS NULL AND leaseUntil IS NULL, snapshotId IS NULL AND pageOrdinal IS NULL,
           CASE WHEN typeof(leaseGeneration) = 'integer' THEN leaseGeneration END AS leaseGeneration
      FROM Job
"""

private const val INGEST_OWNER_PROJECTION = """
    SELECT CASE WHEN typeof(b.sessionId) = 'text' AND length(CAST(b.sessionId AS BLOB)) = 36 THEN b.sessionId END,
           i.rowid, b.rowid
      FROM ImportSession i
     JOIN ImportSession b ON b.sessionId = i.parentSessionId
     JOIN Document d ON d.documentId = i.documentId
     WHERE i.sessionId = ? AND i.documentId = ? AND i.plannedPageId = ? AND i.kind = 'ITEM'
       AND b.kind = 'BATCH' AND b.parentSessionId IS NULL AND b.documentId = i.documentId
       AND CASE ?5
           WHEN 'COMMITTED' THEN i.transactionId = ?4 AND i.state = 'COMMITTED'
           WHEN 'QUARANTINED' THEN 1
           ELSE i.transactionId = ?4 AND i.state <> 'COMMITTED'
       END
"""

private const val COMMITTED_INGEST_PROJECTION = """
    SELECT b.rowid, s.rowid, p.rowid, CASE WHEN typeof(b.sourceCount) = 'integer' THEN b.sourceCount END
      FROM SourceBlob b
     JOIN Source s ON s.sourceBlobId = b.sourceBlobId
     JOIN Page p ON p.sourceId = s.sourceId
     WHERE b.sourceBlobId = ? AND b.ingestTransactionId = ? AND b.byteSha256 = ? AND b.byteCount = ?
        AND b.state = 'READY' AND typeof(b.sourceCount) = 'integer' AND b.sourceCount > 0
        AND s.sourceId = ? AND p.pageId = ? AND p.documentId = ?
       AND b.mime = ? AND b.encodedWidth = ? AND b.encodedHeight = ?
       AND s.width = ? AND s.height = ? AND s.exifOrientation = ? AND s.conversionFingerprint = ?
       AND s.profileSha256 IS ? AND s.pixelSha256 = ? AND s.state = 'READY' AND b.relativePath = ?
       AND (?21 = 0 OR EXISTS(SELECT 1 FROM SourceCaptureDay day
           WHERE day.sourceBlobId = b.sourceBlobId AND typeof(day.byteSha256) = 'text' AND day.byteSha256 = b.byteSha256
             AND day.epochDay IS ?18 AND (day.epochDay IS NULL OR typeof(day.epochDay) = 'integer')))
       AND (?19 IS NULL OR EXISTS(SELECT 1 FROM LibraryScanName n
           WHERE n.pageId = p.pageId AND n.documentId = p.documentId
             AND typeof(n.filename) = 'text' AND typeof(n.comparisonKey) = 'text'
             AND n.filename = ?19 AND n.comparisonKey = ?20))
"""
