package app.pristinepage.data.library

import android.database.sqlite.SQLiteDatabase
import app.pristinepage.core.io.transferExactBytes
import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.requireOpaqueId
import app.pristinepage.data.repository.AtelierPageWitness
import app.pristinepage.data.repository.AtelierPublicationReceipt
import app.pristinepage.data.repository.RoomAtelierDrafts
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** The selected writer projects this from its authenticated terminal AcquisitionProof. Its receipt must still be rechecked at settlement. */
internal data class SelectedAtelierDraftTerminalProof(val draftId: String, val draftGeneration: Long, val reviewSha256: String) {
    init {
        requireOpaqueId(draftId)
        require(draftGeneration in 1 until Long.MAX_VALUE)
        requireSha256(reviewSha256)
    }
}

/** Charge every attempt unless independent, exact archive evidence proves which copies belong to the published draft. */
internal const val SELECTED_ATELIER_CHARGED_COPIES_SQL =
    "SELECT count(*) FROM (SELECT 1 FROM FileTransaction LIMIT ${MAX_SELECTED_ATELIER_COPIES + 1})"

private const val PAGE_LOOKAHEAD = RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT + 1

/** One terminal import per committed draft page, across every retained draft still in this activation slot. */
private const val TERMINAL_IMPORT_LOOKAHEAD =
    SelectedAtelierDraftBindings.MAX_DRAFTS * RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT + 1

/**
 * A discarded draft stays terminal only while no writer, publication or append intent remains.
 * The abandon path deliberately retains every imported original and seal for later recovery, so
 * settlement accounts for those exact committed imports instead of rejecting the whole slot.
 */
private const val ADMITTED_ABANDONED_DRAFT =
    """d.state='ABANDONED' AND d.activeBatchId IS NULL AND d.committedDocumentId IS NULL AND d.receiptPageIds IS NULL AND d.targetDocumentId IS NULL AND d.targetRevision IS NULL"""

private const val OPERATION_OWNERS = "store/ownership/operations/"
private const val PROCESS_LOCKS = "store/ownership/processes/"

internal data class SelectedAtelierArchiveNode(
    val identity: Any?, val directory: Boolean, val size: Long?, val modified: FileTime?,
)

/** File contents are independently admitted before movement. Compare all relative names and node identities across the atomic move. */
internal fun selectedAtelierArchiveNodes(root: Path, identity: (Path) -> Any?): Map<String, SelectedAtelierArchiveNode> =
    Files.walk(root, 5).use { walk ->
        val nodes = walk.limit(129).toArray().map { it as Path }
        if (nodes.size > 128) settlementUnavailable()
        nodes.associate { path ->
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if ((!attributes.isDirectory && !attributes.isRegularFile) || path.toRealPath() != path ||
                attributes.isDirectory && path != root && root.relativize(path).nameCount >= 5
            ) settlementUnavailable()
            val relative = if (path == root) "" else root.relativize(path).joinToString("/")
            relative to SelectedAtelierArchiveNode(identity(path), attributes.isDirectory,
                attributes.size().takeIf { attributes.isRegularFile }, attributes.lastModifiedTime().takeIf { attributes.isRegularFile })
        }
    }

/** A marker or process-lock leaf must be a distinct file within this slot, even if several markers name one lock. */
internal fun requireDistinctSelectedAtelierOwnershipNodes(nodes: Map<String, SelectedAtelierArchiveNode>) {
    val files = nodes.filterValues { !it.directory }
    val ownershipFiles = files.filterKeys { it.startsWith(OPERATION_OWNERS) || it.startsWith(PROCESS_LOCKS) }
    if (ownershipFiles.isEmpty()) return
    // Unknown file identity cannot exclude aliases. Count all names, but enforce uniqueness only for ownership leaves; Room's catalog has a deliberate hard-link owner.
    if (files.values.any { it.identity == null }) settlementUnavailable()
    val namesPerIdentity = files.values.groupingBy { it.identity }.eachCount()
    if (ownershipFiles.values.any { namesPerIdentity[it.identity] != 1 }) settlementUnavailable()
}

/** Inspect the closed local Room metadata and all accounted file names. Extra/uncertain material remains in the active slot. */
internal fun verifySelectedAtelierTerminalSlot(
    slot: SelectedAtelierDraftNamespace.Slot, reader: RoomLibraryCatalogReader,
    proof: SelectedAtelierDraftTerminalProof, checkpoint: () -> Unit,
) = try {
    slot.requireCurrent()
    val (_, imports) = reader.read(slot.database.toFile()) { database -> readTerminalSlot(database, slot, proof) }
    requireExactSelectedAtelierSlotFiles(slot, imports, checkpoint = checkpoint)
    slot.requireCurrent()
} catch (_: IllegalArgumentException) { settlementUnavailable() }

/** A lookup key only. It must still match the acknowledged external publication and the closed private archive. */
internal fun readSelectedAtelierCommittedDraftId(database: SQLiteDatabase): String =
    database.rawQuery("""SELECT CASE WHEN typeof(draftId)='text' AND length(CAST(draftId AS BLOB))=36
        THEN draftId END FROM AtelierDraft WHERE state='COMMITTED' LIMIT 2""", null).use { rows ->
        if (!rows.moveToFirst() || rows.isNull(0)) settlementUnavailable()
        val id = rows.getString(0).also(::requireOpaqueId)
        if (rows.moveToNext()) settlementUnavailable()
        id
    }

internal fun countSelectedAtelierTerminalCharges(
    database: SQLiteDatabase, slot: SelectedAtelierDraftNamespace.Slot, proof: SelectedAtelierDraftTerminalProof, total: Int,
    requireOwner: () -> Unit, checkpoint: () -> Unit,
): Int {
    val (receipt, imports) = readTerminalSlot(database, slot, proof)
    if (imports.size != total) settlementUnavailable()
    requireExactSelectedAtelierSlotFiles(slot, imports, requireOwner = {
        requireOwner()
        slot.requireCurrent()
    }, checkpoint = checkpoint)
    slot.requireCurrent()
    // Abandoned siblings may also have committed ingest rows, but their pages were never published.
    return imports.count { it.documentId != receipt.document.value }
}

private fun readTerminalSlot(
    database: SQLiteDatabase, slot: SelectedAtelierDraftNamespace.Slot, proof: SelectedAtelierDraftTerminalProof,
): Pair<AtelierPublicationReceipt, List<SelectedAtelierTerminalImport>> {
    val receipt = readDraftReceipt(database, proof)
    val drafts = readTerminalDraftIds(database, proof.draftId)
    val target = slot.bindings.verifiedFor(drafts.mapTo(HashSet()) { it.draftId }).getValue(proof.draftId)
    if (FrozenSelectedAtelierDraft.reviewSha256(target, receipt) != proof.reviewSha256) settlementUnavailable()
    return receipt to readTerminalImports(database, receipt, drafts.filter { it.draftId != proof.draftId })
}

private fun readDraftReceipt(database: SQLiteDatabase, proof: SelectedAtelierDraftTerminalProof): AtelierPublicationReceipt {
    val (album, raw) = database.rawQuery("""SELECT CASE WHEN draftId IS ? AND state='COMMITTED' AND
        typeof(generation)='integer' AND generation IS CAST(? AS INTEGER) AND step=2 AND activeBatchId IS NULL
        AND targetDocumentId IS NULL AND targetRevision IS NULL AND committedDocumentId IS stagingDocumentId
        AND typeof(receiptPageIds)='text' AND length(CAST(receiptPageIds AS BLOB)) BETWEEN 1 AND ${AtelierPublicationReceipt.MAX_ENCODED_BYTES}
        THEN receiptPageIds END, CASE WHEN typeof(stagingDocumentId)='text' AND length(CAST(stagingDocumentId AS BLOB))=36
        THEN stagingDocumentId END FROM AtelierDraft WHERE draftId=? LIMIT 2""",
        arrayOf(proof.draftId, (proof.draftGeneration + 1).toString(), proof.draftId)).use { rows ->
        if (!rows.moveToFirst() || rows.isNull(0) || rows.isNull(1)) settlementUnavailable()
        val value = rows.getString(0)
        val document = rows.getString(1)
        if (rows.moveToNext()) settlementUnavailable()
        document to value
    }
    val receipt = AtelierPublicationReceipt.decode(raw)
    if (receipt.document.value != album || receipt.generation != proof.draftGeneration ||
        receipt.saved != receipt.witnessed.map { it.page }
    ) settlementUnavailable()
    val pages = database.rawQuery("""SELECT p.pageId,p.currentRecipeRevision,r.recipeSha256,p.ordinal
        FROM Page p LEFT JOIN RecipeRevision r ON p.pageId=r.pageId AND p.currentRecipeRevision=r.recipeRevision AND p.sourceId=r.sourceId
        WHERE p.documentId=? AND p.state='ACTIVE' ORDER BY p.ordinal LIMIT $PAGE_LOOKAHEAD""", arrayOf(album)).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                if (rows.isNull(2) || rows.isNull(3) || rows.getLong(3) != size.toLong()) settlementUnavailable()
                add(AtelierPageWitness(PageId(rows.getString(0)), rows.getLong(1), rows.getString(2)))
            }
        }
    }
    if (pages != receipt.witnessed) settlementUnavailable()
    return receipt
}

/** The published draft and every discarded sibling still retained in this activation slot. */
private data class SelectedAtelierTerminalDraft(val draftId: String, val stagingDocumentId: String)

/** A discarded draft keeps a retained binding and catalog row; its committed imports stay exact file evidence. */
private fun readTerminalDraftIds(database: SQLiteDatabase, committedId: String): List<SelectedAtelierTerminalDraft> {
    val maxDrafts = SelectedAtelierDraftBindings.MAX_DRAFTS
    val drafts = database.rawQuery("""SELECT CASE WHEN typeof(d.draftId)='text' AND length(CAST(d.draftId AS BLOB))=36 AND
        (d.draftId IS ? OR (${ADMITTED_ABANDONED_DRAFT}))
        THEN d.draftId END,
        CASE WHEN typeof(d.stagingDocumentId)='text' AND length(CAST(d.stagingDocumentId AS BLOB))=36
        THEN d.stagingDocumentId END
        FROM AtelierDraft d LIMIT ${maxDrafts + 1}""", arrayOf(committedId)).use { rows ->
        buildList<SelectedAtelierTerminalDraft> {
            while (rows.moveToNext()) {
                if (size == maxDrafts || rows.isNull(0) || rows.isNull(1)) settlementUnavailable()
                val draft = SelectedAtelierTerminalDraft(
                    rows.getString(0).also(::requireOpaqueId),
                    rows.getString(1).also(::requireOpaqueId),
                )
                // A staging document belongs to one draft; a repeated or shared owner is not terminal evidence.
                if (any { it.draftId == draft.draftId || it.stagingDocumentId == draft.stagingDocumentId }) settlementUnavailable()
                add(draft)
            }
        }
    }
    if (drafts.none { it.draftId == committedId }) settlementUnavailable()
    return drafts
}

internal data class SelectedAtelierTerminalImport(
    val documentId: String, val pageId: String,
    val transactionId: String, val blobId: String, val sealHash: String, val length: Long, val hash: String,
)

private fun readTerminalImports(
    database: SQLiteDatabase, receipt: AtelierPublicationReceipt, abandoned: List<SelectedAtelierTerminalDraft>,
): List<SelectedAtelierTerminalImport> {
    // Validate the historical reservation independently of final page order; only the forward import proof uses the active pages.
    if (database.rawQuery("""SELECT 1 FROM ImportSession i WHERE i.state NOT IN ('COMMITTED','CANCELED')
         OR (i.documentId IS NOT ? AND NOT EXISTS (SELECT 1 FROM AtelierDraft d WHERE ${ADMITTED_ABANDONED_DRAFT}
             AND d.stagingDocumentId IS i.documentId))
         OR (CASE i.kind
             WHEN 'BATCH' THEN i.parentSessionId IS NULL AND i.selectionOrdinal IS NULL
                 AND i.plannedPageId IS NULL AND i.transactionId IS NULL
                 AND (i.uriText IS NULL OR (typeof(i.uriText)='text'
                     AND length(CAST(i.uriText AS BLOB))=83 AND length(i.uriText)=83
                     AND substr(i.uriText,1,19)='photo-selection-v1:'
                     AND substr(i.uriText,20) NOT GLOB '*[^0-9a-f]*'))
                 AND (i.state='CANCELED' OR EXISTS (
                     SELECT 1 FROM ImportSession child WHERE child.parentSessionId=i.sessionId
                     AND child.kind='ITEM' AND child.documentId IS i.documentId AND child.state='COMMITTED'))
             WHEN 'ITEM' THEN i.uriText IS NULL AND typeof(i.plannedPageId)='text'
                 AND length(CAST(i.plannedPageId AS BLOB))=36
                 AND i.plannedPageId GLOB '????????-????-????-????-????????????'
                 AND length(replace(i.plannedPageId,'-',''))=32 AND i.plannedPageId NOT GLOB '*[^0-9a-f-]*'
                 AND typeof(i.selectionOrdinal)='integer'
                 AND i.selectionOrdinal>=0 AND i.selectionOrdinal<${RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT}
                 AND EXISTS (SELECT 1 FROM ImportSession parent WHERE parent.sessionId=i.parentSessionId
                     AND parent.kind='BATCH' AND parent.state IN ('COMMITTED','CANCELED')
                     AND parent.documentId IS i.documentId AND parent.anchorPageId IS i.anchorPageId)
                 AND (i.selectionOrdinal=0 OR EXISTS (SELECT 1 FROM ImportSession previous
                     WHERE previous.parentSessionId=i.parentSessionId AND previous.selectionOrdinal=i.selectionOrdinal-1))
                 AND (CASE i.state
                     WHEN 'COMMITTED' THEN EXISTS (SELECT 1 FROM FileTransaction owned
                         WHERE owned.transactionId=i.transactionId AND owned.ownerId=i.sessionId
                         AND owned.kind='INGEST' AND owned.state='COMMITTED')
                     WHEN 'CANCELED' THEN i.transactionId IS NULL
                         AND NOT EXISTS (SELECT 1 FROM Page retained WHERE retained.pageId=i.plannedPageId)
                     END)
             END) IS NOT 1
         UNION ALL SELECT 1 FROM Job WHERE kind!='RECONCILE' OR state!='SUCCEEDED' OR leaseOwner IS NOT NULL OR leaseUntil IS NOT NULL LIMIT 1""",
        arrayOf(receipt.document.value)).use { it.moveToFirst() }) settlementUnavailable()
    val imports = database.rawQuery("""SELECT i.documentId,p.pageId,t.transactionId,b.sourceBlobId,t.sealSha256,b.byteCount,b.byteSha256,
         CASE WHEN t.kind='INGEST' AND t.state='COMMITTED' AND t.attempt IS 1 AND b.state='READY'
             AND (i.documentId IS ? OR EXISTS (SELECT 1 FROM AtelierDraft d WHERE ${ADMITTED_ABANDONED_DRAFT}
                 AND d.stagingDocumentId IS i.documentId))
              AND i.state='COMMITTED' AND i.kind='ITEM' AND i.transactionId IS t.transactionId
              AND p.documentId IS i.documentId AND p.state='ACTIVE' AND s.state='READY' AND s.sourceBlobId IS b.sourceBlobId
              AND typeof(t.expectedByteCount)='integer' AND typeof(b.byteCount)='integer'
              AND t.expectedByteCount IS b.byteCount AND t.expectedByteSha256 IS b.byteSha256
             AND b.relativePath IS ('sources/'||b.sourceBlobId||'/original.bin')
             AND t.finalPath IS b.relativePath AND t.stagingPath IS ('staging/'||t.transactionId||'/original.part')
             THEN 1 ELSE 0 END
        FROM FileTransaction t LEFT JOIN SourceBlob b ON b.ingestTransactionId=t.transactionId
        LEFT JOIN ImportSession i ON i.sessionId=t.ownerId
        LEFT JOIN Page p ON p.pageId=i.plannedPageId
        LEFT JOIN Source s ON s.sourceId=p.sourceId LIMIT $TERMINAL_IMPORT_LOOKAHEAD""", arrayOf(receipt.document.value)).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                if (rows.getInt(7) != 1) settlementUnavailable()
                val document = rows.getString(0).also(::requireOpaqueId)
                val page = rows.getString(1).also(::requireOpaqueId)
                val transaction = rows.getString(2).also(::requireOpaqueId)
                val blob = rows.getString(3).also(::requireOpaqueId)
                val seal = rows.getString(4)?.also(::requireSha256) ?: settlementUnavailable()
                val length = rows.getLong(5)
                if (length !in 1..104_857_600L) settlementUnavailable()
                add(SelectedAtelierTerminalImport(document, page, transaction, blob, seal, length,
                    rows.getString(6).also(::requireSha256)))
            }
        }
    }
    if (imports.size == TERMINAL_IMPORT_LOOKAHEAD ||
        imports.map { it.transactionId }.toSet().size != imports.size ||
        imports.map { it.blobId }.toSet().size != imports.size
    ) settlementUnavailable()
    val published = imports.filter { it.documentId == receipt.document.value }
    if (published.size != receipt.saved.size ||
        published.mapTo(HashSet()) { it.pageId } != receipt.witnessed.mapTo(HashSet()) { it.page.value }
    ) settlementUnavailable()
    val byDocument = imports.groupBy { it.documentId }
    for (draft in abandoned) {
        val retained = byDocument[draft.stagingDocumentId].orEmpty()
        // A retained page without one committed import, or an extra committed import, is not terminal evidence.
        if (retained.size != readAbandonedPageCount(database, draft.stagingDocumentId) ||
            retained.mapTo(HashSet()) { it.pageId }.size != retained.size
        ) settlementUnavailable()
    }
    if (byDocument.keys.any { document -> document != receipt.document.value && abandoned.none { it.stagingDocumentId == document } }) {
        settlementUnavailable()
    }
    return imports
}

/** A discarded draft's retained pages must be one exact active sequence; their committed imports are joined separately. */
private fun readAbandonedPageCount(database: SQLiteDatabase, documentId: String): Int =
    database.rawQuery("""SELECT p.state,p.ordinal,p.removedAt FROM Page p WHERE p.documentId=? ORDER BY p.ordinal LIMIT $PAGE_LOOKAHEAD""",
        arrayOf(documentId)).use { rows ->
        var count = 0
        while (rows.moveToNext()) {
            if (count == RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT || rows.getString(0) != "ACTIVE" ||
                rows.isNull(1) || rows.getLong(1) != count.toLong() || !rows.isNull(2)
            ) settlementUnavailable()
            count++
        }
        count
    }

internal fun requireExactSelectedAtelierSlotFiles(
    slot: SelectedAtelierDraftNamespace.Slot, imports: List<SelectedAtelierTerminalImport>,
    requireOwner: () -> Unit = slot::requireCurrent, checkpoint: () -> Unit,
) {
    val root = slot.database.parent
    val observed = selectedAtelierArchiveNodes(root) { null }
    val leaves = linkedSetOf("atelier.sqlite", "atelier.sqlite.owner", "owner.seal")
    val bindingLeaves = (1..SelectedAtelierDraftBindings.MAX_DRAFTS).map { "draft-binding-$it.seal" }
    for (optional in bindingLeaves + "draft-settlement.seal") {
        if (optional in observed) leaves += optional
    }
    for (file in imports) {
        leaves += "store/sources/${file.blobId}/original.bin"
        leaves += "store/staging/${file.transactionId}/seal.json"
    }
    val owners = observed.keys.filter { it.startsWith(OPERATION_OWNERS) }
    if (owners.size != imports.size) settlementUnavailable()
    for (owner in owners) {
        checkpoint()
        val name = owner.removePrefix(OPERATION_OWNERS)
        val id = name.removeSuffix(".owner").also(::requireOpaqueId)
        if (name != "$id.owner") settlementUnavailable()
        val marker = readSmallSlotLeaf(root.resolve(owner))
        val lines = marker.toString(Charsets.US_ASCII).split('\n', limit = 5)
        if (lines.size != 4 || lines[0] != "pristinepage-operation-owner-v1" || lines[1] != id || lines[3] != "") settlementUnavailable()
        val process = lines[2].also(::requireOpaqueId)
        leaves += owner
        val lock = "$PROCESS_LOCKS$process.lock"
        // Never open a second descriptor on the process-lifetime lock; retain the exact node in the moved tree.
        if (observed[lock]?.size != "pristinepage-process-owner-v1\n$process\n".length.toLong()) settlementUnavailable()
        leaves += lock
    }
    val expected = leaves + leaves.flatMap { leaf ->
        generateSequence(leaf.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }.toList()
    } + ""
    if (observed.keys != expected || observed.any { (relative, node) -> node.directory == (relative in leaves) }) settlementUnavailable()
    fun verifyFile(path: Path, length: Long, hash: String) {
        requireOwner()
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { transferExactBytes(it, null, length, hash, checkpoint) }
        requireOwner()
    }
    for (file in imports) {
        checkpoint()
        val original = slot.originals.resolve("sources/${file.blobId}/original.bin")
        val seal = slot.originals.resolve("staging/${file.transactionId}/seal.json")
        val sealLength = Files.size(seal)
        if (sealLength !in 1..1_048_576L || Files.size(original) != file.length) settlementUnavailable()
        verifyFile(seal, sealLength, file.sealHash)
        verifyFile(original, file.length, file.hash)
    }
}

private fun readSmallSlotLeaf(path: Path): ByteArray {
    val size = Files.size(path)
    if (size !in 1..160L) settlementUnavailable()
    return Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { stream ->
        val bytes = ByteArray(size.toInt())
        for (index in bytes.indices) {
            val byte = stream.read()
            if (byte != 10 && byte !in 32..126) settlementUnavailable()
            bytes[index] = byte.toByte()
        }
        if (stream.read() != -1) settlementUnavailable()
        bytes
    }
}

private fun settlementUnavailable(): Nothing = throw IOException("The Selected Atelier slot is not an exact, closed terminal draft")
