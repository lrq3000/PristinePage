package app.pristinepage.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SimpleSQLiteQuery

internal data class AlbumDeletionFact(val kind: String, val id: String, val binding: String)
internal data class AlbumDeletionRecord(val id: String, val revision: Long, val pageCount: Int, val title: String, val intent: ByteArray)

/** Uses the same writable Room connection as the command. No paths, provider URIs, job inputs, recipe bytes or OCR text enter this projection. */
internal class AlbumDeletionQueries(private val db: SupportSQLiteDatabase) {
    fun isShared(album: String): Boolean = flag(SHARED_ALBUM_SOURCE, album)
    fun hasUncoveredOwner(album: String): Boolean = flag(UNCOVERED_OWNER, album)

    fun facts(album: String): List<AlbumDeletionFact> = db.query(ALBUM_FACTS, arrayOf<Any>(album)).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                require(size < 2048 && !rows.isNull(0) && !rows.isNull(1) && !rows.isNull(2))
                add(AlbumDeletionFact(rows.getString(0), rows.getString(1), rows.getString(2)))
            }
        }.sortedWith(compareBy(AlbumDeletionFact::kind, AlbumDeletionFact::id, AlbumDeletionFact::binding))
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

    fun retireUnownedPage(album: String, page: String, source: String, revisions: List<Long>) {
        // The preflight proved exact local ownership. Remove polymorphic references before their owners; descending revision order handles RESTRICT parents.
        for (revision in revisions) {
            check(update("DELETE FROM SourceReference WHERE ownerType='RECIPE_HISTORY' AND ownerId=? AND sourceId=?",
                "recipe-v1/$page/$revision", source) == 1)
            check(update(RETIRE_RECIPE, page, source, revision) == 1)
        }
        check(update("DELETE FROM SourceReference WHERE ownerType='PAGE' AND ownerId=? AND sourceId=?", page, source) == 1)
        check(update(RETIRE_PAGE, album, page, source) == 1)
        check(update("""UPDATE Source SET refCount=(SELECT COUNT(*) FROM SourceReference WHERE sourceId=?)
            WHERE sourceId=? AND state='READY'""", source, source) == 1)
    }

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

private const val RETIRE_RECIPE = """
    DELETE FROM RecipeRevision WHERE pageId=? AND sourceId=? AND recipeRevision=?
"""

private const val RETIRE_PAGE = """
    DELETE FROM Page WHERE documentId=? AND pageId=? AND sourceId=?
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
                (j.kind='PAGE_OCR' AND EXISTS(SELECT 1 FROM OcrPageWork w JOIN pages p ON p.pageId=w.pageId
                    WHERE p.sourceId=x.sourceId AND (w.jobId=j.jobId OR w.resultJobId=j.jobId)))
                OR (j.kind='PAGE_RENDER' AND typeof(j.input)='blob' AND length(j.input) BETWEEN 1 AND 524288
                    AND substr(j.input,1,33)=CAST('pristinepage-render-input-v1' || char(0,0,0,0,36) AS BLOB)
                    AND EXISTS(SELECT 1 FROM ExportPage ep JOIN ExportSnapshot e ON e.snapshotId=ep.snapshotId, album a
                    WHERE e.documentId=a.id AND ep.sourceId=x.sourceId
                      AND CAST(ep.originalPageId AS BLOB)=substr(j.input,34,36)
                      AND (j.snapshotId=e.snapshotId OR j.snapshotId IS NULL)))))
            ELSE 0 END
    )
"""

// Select only identity and lifecycle scalars. The blob slices are the fixed position of the OCR producer UUID and the OCR input's tagged album UUID, not OCR text or destination data.
private const val ALBUM_FACTS = """
    WITH album(id) AS (VALUES (?)),
         pages AS (SELECT p.pageId,p.sourceId,p.currentRecipeRevision,p.state FROM Page p, album a WHERE p.documentId=a.id),
         sources AS (SELECT DISTINCT s.sourceId,s.sourceBlobId FROM Source s JOIN pages p ON p.sourceId=s.sourceId),
         snapshots AS (SELECT e.snapshotId,e.state FROM ExportSnapshot e, album a WHERE e.documentId=a.id),
         artifacts AS (SELECT x.artifactId,x.state FROM ExportArtifact x JOIN snapshots e ON e.snapshotId=x.snapshotId),
         imports AS (SELECT i.sessionId,i.state FROM ImportSession i, album a WHERE i.documentId=a.id),
         textExports AS (SELECT t.transactionId,t.state FROM FileTransaction t
             JOIN Job j ON CAST(j.jobId AS BLOB)=substr(t.payload,107,36)
             CROSS JOIN album a
             WHERE t.kind='OCR_TEXT' AND j.kind='PAGE_OCR'
                 AND typeof(t.payload)='blob' AND length(t.payload) BETWEEN 274 AND 279
                 AND substr(t.payload,1,32)=CAST('pristinepage-ocr-text-export-v1' || char(0) AS BLOB)
                 AND (substr(j.input,1,62)=CAST('pristinepage-ocr-page-v1' || char(0) || a.id || char(0) AS BLOB)
                   OR substr(j.input,1,62)=CAST('pristinepage-ocr-page-v2' || char(0) || a.id || char(0) AS BLOB))),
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
           UNION ALL SELECT 'TEXT_EXPORT',t.transactionId,t.state FROM textExports t
           UNION ALL SELECT 'PUBLICATION',v.consentId,v.state FROM OcrTextPublication v JOIN textExports t ON t.transactionId=v.transactionId
           UNION ALL SELECT 'EXPORT_JOB',j.jobId,j.kind || '/' || j.state FROM Job j JOIN snapshots e ON e.snapshotId=j.snapshotId
           UNION ALL SELECT 'IMPORT',i.sessionId,i.state FROM imports i
           UNION ALL SELECT 'INGEST',t.transactionId,t.state FROM imports i JOIN FileTransaction t ON t.kind='INGEST' AND t.ownerId=i.sessionId
           UNION ALL SELECT 'DRAFT',d.draftId,d.state FROM AtelierDraft d, album a
               WHERE d.stagingDocumentId=a.id OR d.targetDocumentId=a.id OR d.committedDocumentId=a.id
           UNION ALL SELECT 'OCR',p.pageId,COALESCE(j.jobId,'') || '/' || COALESCE(j.state,'') || '/' || w.generation
               FROM OcrPageWork w JOIN pages p ON p.pageId=w.pageId LEFT JOIN Job j ON j.jobId=w.jobId AND j.kind='PAGE_OCR'
           UNION ALL SELECT 'OCR_RESULT',p.pageId, r.recipeRevision || '/' || r.sourcePixelSha256
               FROM OcrResult r JOIN pages p ON p.pageId=r.pageId
           UNION ALL SELECT 'RENDER',r.renderId,r.state FROM RenderedPage r JOIN sources s ON s.sourceId=r.sourceId
           UNION ALL SELECT 'JOB_PIN',x.ownerId,x.sourceId || '/' || COALESCE(j.state,'')
               FROM SourceReference x JOIN sources s ON s.sourceId=x.sourceId LEFT JOIN Job j ON j.jobId=x.ownerId WHERE x.ownerType='JOB'
           UNION ALL SELECT 'PIN',s.sourceId,x.ownerType || '/' || x.ownerId
               FROM SourceReference x JOIN sources s ON s.sourceId=x.sourceId
         )
    SELECT kind, CASE WHEN (typeof(id)='text' AND length(CAST(id AS BLOB))=36) THEN id END,
        CASE WHEN (typeof(binding)='text' AND length(CAST(binding AS BLOB)) BETWEEN 1 AND 160) THEN binding END
      FROM facts LIMIT 2049
"""
