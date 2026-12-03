package app.pristinepage.data.db

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.OcrTextExportIntent

internal data class AlbumDeletionFact(val kind: String, val id: String, val binding: String, val journalState: String?)
internal data class AlbumDeletionRecord(val id: String, val revision: Long, val pageCount: Int, val title: String, val intent: ByteArray)

/** Uses the same writable Room connection as the command. No paths, provider URIs, job inputs, recipe bytes or OCR text enter this projection. */
internal class AlbumDeletionQueries(private val db: SupportSQLiteDatabase) {
    fun isShared(album: String): Boolean = flag(SHARED_ALBUM_SOURCE, album)
    fun hasRetainedAppend(album: String): Boolean = flag(SHARED_ATELIER_APPEND, album)
    fun hasUncoveredOwner(album: String): Boolean = flag(UNCOVERED_OWNER, album)
    fun hasOcrInput(album: String, page: String, source: String, revision: Long, recipe: String, pixels: String): Boolean =
        db.query(SimpleSQLiteQuery("""SELECT EXISTS(SELECT 1 FROM Page p JOIN RecipeRevision r ON r.pageId=p.pageId
            JOIN Source s ON s.sourceId=p.sourceId WHERE p.documentId=? AND p.pageId=? AND p.sourceId=?
            AND r.sourceId=p.sourceId AND r.recipeRevision=? AND r.recipeSha256=? AND s.pixelSha256=?)""",
            arrayOf<Any>(album, page, source, revision, recipe, pixels))).use { it.moveToFirst() && it.getInt(0) == 1 }

    fun facts(album: String): List<AlbumDeletionFact> = db.query(ALBUM_FACTS, arrayOf<Any>(album)).use { rows ->
        val unverifiedTextExports = HashSet<String>()
        buildList {
            while (rows.moveToNext()) {
                if (size == 2048) {
                    throw RepositoryFailure(OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "album_delete_review_limit", album))
                }
                require(!rows.isNull(1) && !rows.isNull(2))
                val journalState = if (rows.isNull(3)) null else rows.getString(3)
                val fact = AlbumDeletionFact(rows.getString(0), rows.getString(1), rows.getString(2), journalState)
                if (fact.kind == "TEXT_EXPORT" && (fact.binding == "UNVERIFIED" || !hasVerifiedOcrTextReceipt(rows, fact.id))) {
                    unverifiedTextExports.add(fact.id)
                    add(fact.copy(binding = "UNVERIFIED"))
                } else {
                    add(fact)
                }
            }
        }.map { fact ->
            if (fact.kind == "JOURNAL" && fact.id in unverifiedTextExports) fact.copy(kind = "UNKNOWN_JOURNAL") else fact
        }.sortedWith(compareBy(AlbumDeletionFact::kind, AlbumDeletionFact::id, AlbumDeletionFact::binding))
    }

    private fun hasVerifiedOcrTextReceipt(rows: Cursor, transactionId: String): Boolean {
        if ((4..8).any(rows::isNull)) return false
        return try {
            OcrTextExportIntent.decode(rows.getBlob(4)).matchesJournal(
                transactionId, rows.getString(5), rows.getLong(6), rows.getString(7), rows.getLong(8),
            )
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun wasIssued(id: String): Boolean = flag(
        "SELECT EXISTS(SELECT 1 FROM Confirmation WHERE confirmationId=? UNION ALL SELECT 1 FROM FileTransaction WHERE transactionId=?)",
        id, id,
    )

    fun recordConsumed(id: String, album: String, revision: Long, pages: Int, expiresAt: Long, now: Long, intent: ByteArray) {
        db.execSQL("""INSERT INTO Confirmation(confirmationId, documentId, documentRevision, action, pageCount, expiresAt, consumedAt)
            VALUES (?, ?, ?, 'DELETE_DOCUMENT', ?, ?, ?)""", arrayOf<Any>(id, album, revision, pages, expiresAt, now))
        // This is a private metadata journal receipt, not a file transaction eligible for moving or unlinking.
        db.execSQL("""INSERT INTO FileTransaction(transactionId, kind, ownerId, state, payload, attempt, updatedAt)
            VALUES (?, 'DELETE_DOCUMENT', ?, 'COMMITTED', ?, 1, ?)""", arrayOf<Any>(id, album, intent, now))
    }

    fun tombstone(album: String, expected: Long, revision: Long, now: Long): Boolean =
        update(TOMBSTONE_ALBUM, revision, now, now, album, expected) == 1

    fun closeUndo(album: String, id: String): Boolean =
        update("UPDATE UndoEntry SET state='EXPIRED' WHERE documentId=? AND undoId=? AND state='AVAILABLE'", album, id) == 1

    fun receipt(album: String, id: String?): AlbumDeletionRecord? = db.query(SimpleSQLiteQuery(
        """SELECT CASE WHEN
            c.action='DELETE_DOCUMENT' AND c.consumedAt IS NOT NULL AND c.documentRevision BETWEEN 1 AND 9223372036854775806
            AND typeof(c.confirmationId)='text' AND length(CAST(c.confirmationId AS BLOB))=36
            AND typeof(c.documentRevision)='integer' AND typeof(c.pageCount)='integer' AND c.pageCount BETWEEN 0 AND 100
            AND typeof(d.title)='text' AND length(CAST(d.title AS BLOB)) BETWEEN 1 AND 640
            AND d.documentRevision=c.documentRevision+1 AND d.lifecycle='TOMBSTONED' AND d.deletedAt=c.consumedAt
            AND f.kind='DELETE_DOCUMENT' AND f.state='COMMITTED' AND f.ownerId=c.documentId
            AND f.attempt=1 AND f.updatedAt=c.consumedAt AND f.stagingPath IS NULL AND f.finalPath IS NULL
            AND f.sealSha256 IS NULL AND f.expectedByteSha256 IS NULL AND f.expectedByteCount IS NULL AND f.errorCode IS NULL
            AND typeof(f.payload)='blob' AND length(f.payload) BETWEEN 33 AND 524288 THEN f.payload END,
            CASE WHEN length(CAST(c.confirmationId AS BLOB))=36 THEN c.confirmationId END, c.documentRevision, c.pageCount,
            CASE WHEN length(CAST(d.title AS BLOB)) BETWEEN 1 AND 640 THEN d.title END
            FROM Confirmation c JOIN Document d ON d.documentId=c.documentId
            LEFT JOIN FileTransaction f ON f.transactionId=c.confirmationId
            WHERE c.documentId=? AND c.action='DELETE_DOCUMENT' AND (? IS NULL OR c.confirmationId=?)
            LIMIT 2""", arrayOf(album, id, id),
    )).use { cursor ->
        if (!cursor.moveToFirst()) null else {
            require(!cursor.isNull(0))
            AlbumDeletionRecord(cursor.getString(1), cursor.getLong(2), cursor.getInt(3), cursor.getString(4), cursor.getBlob(0)).also {
                require(!cursor.moveToNext())
            }
        }
    }

    private fun flag(sql: String, vararg args: String): Boolean =
        db.query(SimpleSQLiteQuery(sql, args)).use { check(it.moveToFirst()); it.getInt(0) != 0 }

    private fun update(sql: String, vararg args: Any): Int = db.compileStatement(sql).use { stmt ->
        for ((index, arg) in args.withIndex()) when (arg) {
            is String -> stmt.bindString(index + 1, arg)
            is Long -> stmt.bindLong(index + 1, arg)
            else -> error("Unsupported deletion statement binding")
        }
        stmt.executeUpdateDelete()
    }
}

private const val TOMBSTONE_ALBUM = """
    UPDATE Document SET lifecycle='TOMBSTONED', documentRevision=?, updatedAt=?, deletedAt=?
    WHERE documentId=? AND documentRevision=? AND lifecycle='ACTIVE' AND deletedAt IS NULL
"""

private const val SHARED_ATELIER_APPEND = """
    SELECT EXISTS(SELECT 1 FROM AtelierDraft d
        JOIN Page staged ON staged.documentId=d.stagingDocumentId
        JOIN Page saved ON saved.documentId=d.committedDocumentId AND saved.sourceId=staged.sourceId
        WHERE d.committedDocumentId=? AND d.state='COMMITTED' AND d.stagingDocumentId<>d.committedDocumentId)
"""

private const val SHARED_ALBUM_SOURCE = """
    WITH album(id) AS (VALUES (?)),
         owned(sourceId) AS (SELECT p.sourceId FROM Page p, album a WHERE p.documentId=a.id
             UNION SELECT r.sourceId FROM RecipeRevision r JOIN Page p ON p.pageId=r.pageId, album a WHERE p.documentId=a.id),
         blobs(id) AS (SELECT DISTINCT s.sourceBlobId FROM owned o JOIN Source s ON s.sourceId=o.sourceId)
    SELECT EXISTS(
        SELECT 1 FROM blobs b JOIN Source s ON s.sourceBlobId=b.id
            WHERE NOT EXISTS(SELECT 1 FROM owned o WHERE o.sourceId=s.sourceId)
        UNION ALL
        SELECT 1 FROM owned o JOIN Page p ON p.sourceId=o.sourceId, album a WHERE p.documentId<>a.id
        UNION ALL
        SELECT 1 FROM owned o JOIN RecipeRevision r ON r.sourceId=o.sourceId JOIN Page p ON p.pageId=r.pageId, album a WHERE p.documentId<>a.id
        UNION ALL
        SELECT 1 FROM owned o JOIN SourceReference x ON x.sourceId=o.sourceId AND x.ownerType='UNDO'
            JOIN UndoEntry u ON u.undoId=x.ownerId, album a WHERE u.documentId<>a.id
        UNION ALL
        SELECT 1 FROM owned o JOIN Mask m ON m.sourceId=o.sourceId
            JOIN RecipeMask rm ON rm.maskId=m.maskId JOIN Page p ON p.pageId=rm.pageId, album a WHERE p.documentId<>a.id
        UNION ALL
        SELECT 1 FROM owned o JOIN Mask m ON m.sourceId=o.sourceId
            JOIN MaskReference mr ON mr.maskId=m.maskId AND mr.ownerType='UNDO'
            JOIN UndoEntry u ON u.undoId=mr.ownerId, album a WHERE u.documentId<>a.id
        UNION ALL
        SELECT 1 FROM blobs b JOIN ExportPage ep ON ep.sourceBlobId=b.id
            JOIN ExportSnapshot e ON e.snapshotId=ep.snapshotId, album a WHERE e.documentId<>a.id
    )
"""

private const val UNCOVERED_OWNER = """
    WITH album(id) AS (VALUES (?)),
         pages AS (SELECT p.pageId,p.sourceId FROM Page p, album a WHERE p.documentId=a.id),
         owned AS (SELECT DISTINCT sourceId FROM pages)
    SELECT EXISTS(
        SELECT 1 FROM pages p LEFT JOIN Source s ON s.sourceId=p.sourceId
            LEFT JOIN SourceBlob b ON b.sourceBlobId=s.sourceBlobId
        WHERE (s.state IS NOT 'READY' OR b.state IS NOT 'READY')
            OR (typeof(s.refCount)<>'integer' OR s.refCount<>(SELECT COUNT(*) FROM SourceReference x WHERE x.sourceId=s.sourceId))
            OR (typeof(b.sourceCount)<>'integer' OR b.sourceCount<>(SELECT COUNT(*) FROM Source v WHERE v.sourceBlobId=b.sourceBlobId))
            OR NOT EXISTS(SELECT 1 FROM SourceReference x WHERE x.sourceId=p.sourceId AND x.ownerType='PAGE' AND x.ownerId=p.pageId)
        UNION ALL
        SELECT 1 FROM pages p JOIN RecipeRevision r ON r.pageId=p.pageId
        WHERE r.sourceId<>p.sourceId OR NOT EXISTS(SELECT 1 FROM SourceReference x
            WHERE x.sourceId=r.sourceId AND x.ownerType='RECIPE_HISTORY'
              AND x.ownerId='recipe-v1/' || r.pageId || '/' || r.recipeRevision)
        UNION ALL
        SELECT 1 FROM pages p JOIN RecipeMask rm ON rm.pageId=p.pageId JOIN Mask m ON m.maskId=rm.maskId
             WHERE m.sourceId<>p.sourceId
        UNION ALL
        SELECT 1 FROM owned o JOIN Mask m ON m.sourceId=o.sourceId
            WHERE NOT EXISTS(SELECT 1 FROM SourceReference x WHERE x.sourceId=m.sourceId AND x.ownerType='MASK' AND x.ownerId=m.maskId)
        UNION ALL
        SELECT 1 FROM pages p JOIN Source s ON s.sourceId=p.sourceId JOIN SourceBlob b ON b.sourceBlobId=s.sourceBlobId
            JOIN FileTransaction t ON t.transactionId=b.ingestTransactionId, album a
            WHERE t.kind<>'INGEST' OR NOT EXISTS(SELECT 1 FROM ImportSession i
                WHERE i.sessionId=t.ownerId AND i.documentId=a.id AND i.transactionId=t.transactionId
                    AND i.kind='ITEM' AND i.plannedPageId IN (SELECT pageId FROM pages))
        UNION ALL
        SELECT 1 FROM ExportPage ep JOIN ExportSnapshot e ON e.snapshotId=ep.snapshotId, album a
            WHERE e.documentId=a.id AND NOT EXISTS(SELECT 1 FROM Source s JOIN SourceReference x ON x.sourceId=s.sourceId
                WHERE s.sourceId=ep.sourceId AND s.sourceBlobId=ep.sourceBlobId AND x.ownerType='EXPORT_PAGE'
                    AND x.ownerId='export-page-v1/' || ep.snapshotId || '/' || ep.ordinal)
        UNION ALL
        SELECT 1 FROM owned o JOIN SourceReference x ON x.sourceId=o.sourceId
        WHERE NOT CASE x.ownerType
            WHEN 'PAGE' THEN EXISTS(SELECT 1 FROM pages p WHERE p.pageId=x.ownerId AND p.sourceId=x.sourceId)
            WHEN 'RECIPE_HISTORY' THEN EXISTS(SELECT 1 FROM pages p JOIN RecipeRevision r ON r.pageId=p.pageId
                WHERE r.sourceId=x.sourceId AND x.ownerId='recipe-v1/' || r.pageId || '/' || r.recipeRevision)
            WHEN 'UNDO' THEN EXISTS(SELECT 1 FROM UndoEntry u, album a WHERE u.undoId=x.ownerId AND u.documentId=a.id)
            WHEN 'MASK' THEN EXISTS(SELECT 1 FROM Mask m WHERE m.maskId=x.ownerId AND m.sourceId=x.sourceId)
            WHEN 'EXPORT_PAGE' THEN EXISTS(SELECT 1 FROM ExportPage ep JOIN ExportSnapshot e ON e.snapshotId=ep.snapshotId, album a
                WHERE ep.sourceId=x.sourceId AND e.documentId=a.id AND x.ownerId='export-page-v1/' || ep.snapshotId || '/' || ep.ordinal)
            WHEN 'JOB' THEN EXISTS(SELECT 1 FROM Job j WHERE j.jobId=x.ownerId AND (
                 (j.kind='PAGE_OCR' AND EXISTS(SELECT 1 FROM pages p WHERE p.sourceId=x.sourceId
                     AND substr(j.idempotenceKey,1,49)='ocr-page-v2/' || p.pageId || '/'))
                OR (j.kind='PAGE_RENDER' AND typeof(j.input)='blob' AND length(j.input) BETWEEN 1 AND 524288
                    AND substr(j.input,1,33)=CAST('pristinepage-render-input-v1' || char(0,0,0,0,36) AS BLOB)
                    AND EXISTS(SELECT 1 FROM ExportPage ep JOIN ExportSnapshot e ON e.snapshotId=ep.snapshotId, album a
                    WHERE e.documentId=a.id AND ep.sourceId=x.sourceId
                      AND CAST(ep.originalPageId AS BLOB)=substr(j.input,34,36)
                      AND (j.snapshotId=e.snapshotId OR j.snapshotId IS NULL)))))
            ELSE 0 END
    )
"""

// The fixed-offset slices attribute OCR journals to this album. Only candidate receipts are materialized, with bounded proof fields for the canonical decoder.
internal const val ALBUM_FACTS = """
    WITH album(id) AS (VALUES (?)),
         pages AS (SELECT p.pageId,p.sourceId,p.currentRecipeRevision,p.state FROM Page p, album a WHERE p.documentId=a.id),
         sources AS (SELECT DISTINCT s.sourceId,s.sourceBlobId FROM Source s JOIN pages p ON p.sourceId=s.sourceId),
         snapshots AS (SELECT e.snapshotId,e.state FROM ExportSnapshot e, album a WHERE e.documentId=a.id),
         artifacts AS (SELECT x.artifactId,x.state FROM ExportArtifact x JOIN snapshots e ON e.snapshotId=x.snapshotId),
         imports AS (SELECT i.sessionId,i.state FROM ImportSession i, album a WHERE i.documentId=a.id),
         drafts AS (SELECT d.draftId,d.state FROM AtelierDraft d, album a
             WHERE d.stagingDocumentId=a.id OR d.targetDocumentId=a.id OR d.committedDocumentId=a.id),
         renders AS (SELECT r.renderId,r.jobId,r.state FROM RenderedPage r JOIN sources s ON s.sourceId=r.sourceId),
         ocrJobs AS (SELECT j.jobId,j.state,j.canonicalInputSha256,p.sourceId,p.pageId,
             substr(j.idempotenceKey,50) AS generation,length(j.input) AS extent FROM pages p JOIN Job j
             ON j.idempotenceKey>=('ocr-page-v2/' || p.pageId || '/') AND j.idempotenceKey<('ocr-page-v2/' || p.pageId || '/:')),
         jobIds(id) AS (SELECT j.jobId FROM Job j JOIN snapshots e ON e.snapshotId=j.snapshotId
             UNION SELECT jobId FROM renders UNION SELECT jobId FROM ocrJobs
             UNION SELECT x.ownerId FROM SourceReference x JOIN sources s ON s.sourceId=x.sourceId WHERE x.ownerType='JOB'),
         owners(id) AS (SELECT id FROM album UNION SELECT pageId FROM pages UNION SELECT sourceId FROM sources
             UNION SELECT sourceBlobId FROM sources UNION SELECT sessionId FROM imports UNION SELECT draftId FROM drafts
             UNION SELECT undoId FROM UndoEntry u, album a WHERE u.documentId=a.id
             UNION SELECT maskId FROM Mask m JOIN sources s ON s.sourceId=m.sourceId
             UNION SELECT snapshotId FROM snapshots UNION SELECT artifactId FROM artifacts UNION SELECT renderId FROM renders
             UNION SELECT id FROM jobIds UNION SELECT 'named-album-v1:' || id FROM jobIds),
         assetOwners(ownerId,locator) AS (SELECT id,id FROM owners WHERE length(id)=36
             UNION SELECT 'recipe-v1/' || r.pageId || '/' || r.recipeRevision,r.pageId FROM RecipeRevision r JOIN pages p ON p.pageId=r.pageId
             UNION SELECT 'export-page-v1/' || e.snapshotId || '/' || e.ordinal,e.snapshotId FROM ExportPage e JOIN snapshots s ON s.snapshotId=e.snapshotId),
          modernTextExportBindings(transactionId,state,producerId,receiptIdentityMatches) AS (
              SELECT modern.transactionId,modern.state,producer.jobId,
                     COALESCE(typeof(modern.payload)='blob' AND length(modern.payload) BETWEEN ${OcrTextExportIntent.MIN_BYTES} AND ${OcrTextExportIntent.MAX_BYTES}
                    AND substr(modern.payload,1,32)=CAST('pristinepage-ocr-text-export-v1' || char(0) AS BLOB)
                    AND substr(modern.payload,33,36)=CAST(modern.transactionId AS BLOB)
                    AND modern.ownerId='ocr:' || producer.jobId || '/' || CAST(substr(modern.payload,70,36) AS TEXT)
                    AND substr(modern.payload,107,36)=CAST(producer.jobId AS BLOB)
                    AND substr(modern.payload,144,64)=CAST(producer.canonicalInputSha256 AS BLOB),0)
                FROM ocrJobs producer CROSS JOIN FileTransaction modern
                WHERE modern.kind='OCR_TEXT' AND modern.ownerId>=('ocr:' || producer.jobId || '/')
                    AND modern.ownerId<('ocr:' || producer.jobId || '0')),
          textExportBindings(transactionId,state,producerId,receiptIdentityMatches) AS (
              SELECT transactionId,state,producerId,receiptIdentityMatches FROM modernTextExportBindings
              UNION ALL
              -- The receipt's producer also attributes a contradictory owner. Only a matching legacy owner can qualify through this branch.
              SELECT retained.transactionId,retained.state,textProducer.jobId,
                     COALESCE(retained.ownerId>='0' AND retained.ownerId<'g'
                     AND typeof(retained.payload)='blob'
                     AND length(retained.payload) BETWEEN ${OcrTextExportIntent.MIN_BYTES} AND ${OcrTextExportIntent.MAX_BYTES}
                     AND substr(retained.payload,1,32)=CAST('pristinepage-ocr-text-export-v1' || char(0) AS BLOB)
                     AND substr(retained.payload,33,36)=CAST(retained.transactionId AS BLOB)
                     AND substr(retained.payload,70,36)=CAST(retained.ownerId AS BLOB)
                     AND substr(retained.payload,144,64)=CAST(textProducer.canonicalInputSha256 AS BLOB),0)
                FROM FileTransaction retained
                JOIN Job textProducer ON textProducer.jobId=CAST(substr(retained.payload,107,36) AS TEXT)
               CROSS JOIN album a
               WHERE retained.kind='OCR_TEXT'
                    AND retained.transactionId NOT IN (SELECT transactionId FROM modernTextExportBindings)
                    AND (substr(textProducer.input,1,62)=CAST('pristinepage-ocr-page-v1' || char(0) || a.id || char(0) AS BLOB)
                     OR substr(textProducer.input,1,62)=CAST('pristinepage-ocr-page-v2' || char(0) || a.id || char(0) AS BLOB))),
         textExports AS (
             SELECT binding.transactionId,binding.state,
                     CASE WHEN binding.receiptIdentityMatches=1 AND EXISTS(SELECT 1 FROM Job
                         WHERE jobId=binding.producerId AND $OCR_SUCCESSFUL_PRODUCER) THEN 1 ELSE 0 END AS candidate
               FROM textExportBindings binding),
         facts(kind,id,binding) AS (
            SELECT 'PAGE',p.pageId,p.sourceId || '/' || p.currentRecipeRevision || '/' || p.state FROM pages p
           UNION ALL SELECT 'BLOB',s.sourceBlobId,s.sourceId FROM sources s
           UNION ALL SELECT 'RECIPE',r.pageId,r.recipeRevision || '/' || COALESCE(r.parentRevision,0) FROM RecipeRevision r JOIN pages p ON p.pageId=r.pageId
           UNION ALL SELECT 'UNDO',u.undoId,u.state FROM UndoEntry u, album a WHERE u.documentId=a.id
           UNION ALL SELECT 'MASK',m.maskId,m.sourceId FROM Mask m JOIN sources s ON s.sourceId=m.sourceId
           UNION ALL SELECT 'SNAPSHOT',e.snapshotId,e.state FROM snapshots e
           UNION ALL SELECT 'ARTIFACT',x.artifactId,x.state FROM artifacts x
           UNION ALL SELECT 'SHARE',l.shareId,l.state || '/' || l.expiresAt FROM ShareLease l JOIN artifacts x ON x.artifactId=l.artifactId
           UNION ALL SELECT 'PUBLICATION',v.publicationId,v.state FROM Publication v JOIN artifacts x ON x.artifactId=v.artifactId
             UNION ALL SELECT 'TEXT_EXPORT',t.transactionId,CASE WHEN t.candidate=1 THEN t.state ELSE 'UNVERIFIED' END FROM textExports t
           UNION ALL SELECT 'PUBLICATION',v.consentId,v.state FROM OcrTextPublication v JOIN textExports t ON t.transactionId=v.transactionId
           UNION ALL SELECT 'EXPORT_JOB',j.jobId,j.kind || '/' || j.state FROM Job j JOIN snapshots e ON e.snapshotId=j.snapshotId
           UNION ALL SELECT 'IMPORT',i.sessionId,i.state FROM imports i
           UNION ALL SELECT 'INGEST',t.transactionId,t.state FROM imports i JOIN FileTransaction t ON t.kind='INGEST' AND t.ownerId=i.sessionId
            UNION ALL SELECT 'DRAFT',d.draftId,d.state FROM drafts d
            UNION ALL SELECT 'OCR_JOB',j.jobId,j.pageId || '/' || j.sourceId || '/' || j.state || '/' ||
                j.canonicalInputSha256 || '/' || j.generation || '/' || j.extent FROM ocrJobs j
             UNION ALL SELECT 'OCR',p.pageId,w.jobId || '/' || w.generation || '/' || w.inputSha256 || '/' || w.inputBytes
                 FROM OcrPageWork w JOIN pages p ON p.pageId=w.pageId
            UNION ALL SELECT 'OCR_PRODUCER',p.pageId,w.resultJobId || '/' || COALESCE(w.projectionVersion,0)
                FROM OcrPageWork w JOIN pages p ON p.pageId=w.pageId WHERE w.resultJobId IS NOT NULL
            UNION ALL SELECT 'OCR_RESULT',p.pageId, r.recipeRevision || '/' || r.sourcePixelSha256
                FROM OcrResult r JOIN pages p ON p.pageId=r.pageId
            UNION ALL SELECT 'RENDER',r.renderId,r.state FROM renders r
             UNION ALL SELECT 'ASSET_PIN',o.locator,p.ownerType || '/' || p.assetSha256
                 FROM AssetPin p JOIN assetOwners o ON o.ownerId=p.ownerId
            UNION ALL SELECT 'JOB_PIN',x.ownerId,x.sourceId || '/' || COALESCE(j.state,'')
                FROM SourceReference x JOIN sources s ON s.sourceId=x.sourceId LEFT JOIN Job j ON j.jobId=x.ownerId WHERE x.ownerType='JOB'
            UNION ALL SELECT 'PIN',s.sourceId,x.ownerType || '/' || x.ownerId
                FROM SourceReference x JOIN sources s ON s.sourceId=x.sourceId
          ),
          factsWithJournalState(kind,id,binding,journalState) AS (
             SELECT kind,id,binding,NULL FROM facts
             UNION ALL SELECT CASE
                WHEN (t.kind='INGEST' AND t.ownerId IN (SELECT sessionId FROM imports))
                  OR (t.kind='RENDER' AND EXISTS(SELECT 1 FROM Job j
                    WHERE j.jobId=t.ownerId AND j.kind='PAGE_RENDER' AND j.jobId IN (SELECT id FROM jobIds)))
                  OR (t.kind='EXPORT' AND EXISTS(SELECT 1 FROM Job j WHERE j.jobId=substr(t.ownerId,16)
                    AND t.ownerId='named-album-v1:' || j.jobId AND j.kind='ALBUM_ARTIFACT' AND j.jobId IN (SELECT id FROM jobIds)))
                    OR t.transactionId IN (SELECT transactionId FROM textExports WHERE candidate=1)
                THEN 'JOURNAL' ELSE 'UNKNOWN_JOURNAL' END,
                 t.transactionId,t.ownerId || '/' || t.kind || '/' || t.state || '/' || t.attempt || '/' || t.updatedAt,
                 CASE WHEN typeof(t.state)='text' THEN t.state END
                  FROM FileTransaction t
                  WHERE t.ownerId IN (SELECT id FROM owners) OR t.transactionId IN (SELECT transactionId FROM textExports)
          )
     SELECT f.kind, CASE WHEN (typeof(f.id)='text' AND length(CAST(f.id AS BLOB))=36) THEN f.id END,
          CASE WHEN (typeof(f.binding)='text' AND length(CAST(f.binding AS BLOB)) BETWEEN 1 AND 192)
               THEN f.binding END,
          CASE WHEN length(CAST(f.journalState AS BLOB)) BETWEEN 1 AND 192 THEN f.journalState END,
          CASE WHEN typeof(receipt.payload)='blob'
                    AND length(receipt.payload) BETWEEN ${OcrTextExportIntent.MIN_BYTES} AND ${OcrTextExportIntent.MAX_BYTES}
               THEN receipt.payload END,
          CASE WHEN typeof(receipt.ownerId)='text' AND length(CAST(receipt.ownerId AS BLOB)) IN (36,77)
               THEN receipt.ownerId END,
          CASE WHEN typeof(receipt.attempt)='integer' THEN receipt.attempt END,
          CASE WHEN typeof(receipt.expectedByteSha256)='text' AND length(CAST(receipt.expectedByteSha256 AS BLOB))=64
               THEN receipt.expectedByteSha256 END,
          CASE WHEN typeof(receipt.expectedByteCount)='integer' THEN receipt.expectedByteCount END
       FROM factsWithJournalState f LEFT JOIN FileTransaction receipt
         ON f.kind='TEXT_EXPORT' AND f.binding<>'UNVERIFIED' AND receipt.kind='OCR_TEXT' AND receipt.transactionId=f.id
      LIMIT 2049
"""
