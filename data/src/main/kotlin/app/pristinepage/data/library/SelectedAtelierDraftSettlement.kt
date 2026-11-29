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

/** All private ingest attempts remain charged, even after a locally published album moves into acknowledgment history. */
internal const val SELECTED_ATELIER_CHARGED_COPIES_SQL =
    "SELECT count(*) FROM (SELECT 1 FROM FileTransaction LIMIT ${MAX_SELECTED_ATELIER_COPIES + 1})"

private const val PAGE_LOOKAHEAD = RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT + 1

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

/** Inspect the closed local Room metadata and all accounted file names. Extra/uncertain material remains in the active slot. */
internal fun verifySelectedAtelierTerminalSlot(
    slot: SelectedAtelierDraftNamespace.Slot, reader: RoomLibraryCatalogReader,
    proof: SelectedAtelierDraftTerminalProof, checkpoint: () -> Unit,
) = try {
    slot.requireCurrent()
    val imports = reader.read(slot.database.toFile()) { database ->
        val receipt = readDraftReceipt(database, proof)
        val ids = readTerminalDraftIds(database, proof.draftId)
        val target = slot.bindings.verifiedFor(ids).getValue(proof.draftId)
        if (FrozenSelectedAtelierDraft.reviewSha256(target, receipt) != proof.reviewSha256) settlementUnavailable()
        readTerminalImports(database, receipt)
    }
    requireExactSelectedAtelierSlotFiles(slot, imports, checkpoint)
    slot.requireCurrent()
} catch (_: IllegalArgumentException) { settlementUnavailable() }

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

/** A discarded empty draft has a retained binding and catalog row but no copy-owner evidence to move separately. */
private fun readTerminalDraftIds(database: SQLiteDatabase, committedId: String): Set<String> {
    val maxDrafts = SelectedAtelierDraftBindings.MAX_DRAFTS
    return database.rawQuery("""SELECT CASE WHEN typeof(draftId)='text' AND length(CAST(draftId AS BLOB))=36 AND
        (draftId IS ? OR (state='ABANDONED' AND activeBatchId IS NULL AND committedDocumentId IS NULL AND receiptPageIds IS NULL
            AND targetDocumentId IS NULL AND targetRevision IS NULL
            AND NOT EXISTS (SELECT 1 FROM Page WHERE documentId IS d.stagingDocumentId)
            AND NOT EXISTS (SELECT 1 FROM ImportSession WHERE documentId IS d.stagingDocumentId)))
        THEN draftId END FROM AtelierDraft d LIMIT ${maxDrafts + 1}""", arrayOf(committedId)).use { rows ->
        buildSet {
            while (rows.moveToNext()) {
                if (size == maxDrafts || rows.isNull(0)) settlementUnavailable()
                if (!add(rows.getString(0).also(::requireOpaqueId))) settlementUnavailable()
            }
            if (committedId !in this) settlementUnavailable()
        }
    }
}

internal data class SelectedAtelierTerminalImport(
    val transactionId: String, val blobId: String, val sealHash: String, val length: Long, val hash: String,
)

private fun readTerminalImports(database: SQLiteDatabase, receipt: AtelierPublicationReceipt): List<SelectedAtelierTerminalImport> {
    if (database.rawQuery("""SELECT 1 FROM ImportSession WHERE documentId IS NOT ? OR state NOT IN ('COMMITTED','CANCELED')
        UNION ALL SELECT 1 FROM Job WHERE kind!='RECONCILE' OR state!='SUCCEEDED' OR leaseOwner IS NOT NULL OR leaseUntil IS NOT NULL LIMIT 1""",
        arrayOf(receipt.document.value)).use { it.moveToFirst() }) settlementUnavailable()
    val imports = database.rawQuery("""SELECT t.transactionId,b.sourceBlobId,t.sealSha256,b.byteCount,b.byteSha256,
        CASE WHEN t.kind='INGEST' AND t.state='COMMITTED' AND b.state='READY' AND i.documentId IS ?
             AND i.state='COMMITTED' AND i.kind='ITEM' AND i.transactionId IS t.transactionId
             AND p.documentId IS i.documentId AND p.state='ACTIVE' AND s.state='READY' AND s.sourceBlobId IS b.sourceBlobId
             AND t.expectedByteCount IS b.byteCount AND t.expectedByteSha256 IS b.byteSha256
             AND b.relativePath IS ('sources/'||b.sourceBlobId||'/original.bin')
             AND t.finalPath IS b.relativePath AND t.stagingPath IS ('staging/'||t.transactionId||'/original.part')
             THEN 1 ELSE 0 END
        FROM FileTransaction t LEFT JOIN SourceBlob b ON b.ingestTransactionId=t.transactionId
        LEFT JOIN ImportSession i ON i.sessionId=t.ownerId
        LEFT JOIN Page p ON p.pageId=i.plannedPageId
        LEFT JOIN Source s ON s.sourceId=p.sourceId LIMIT $PAGE_LOOKAHEAD""", arrayOf(receipt.document.value)).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                if (rows.getInt(5) != 1) settlementUnavailable()
                val transaction = rows.getString(0).also(::requireOpaqueId)
                val blob = rows.getString(1).also(::requireOpaqueId)
                val seal = rows.getString(2)?.also(::requireSha256) ?: settlementUnavailable()
                val length = rows.getLong(3)
                if (length !in 1..104_857_600L) settlementUnavailable()
                add(SelectedAtelierTerminalImport(transaction, blob, seal, length, rows.getString(4).also(::requireSha256)))
            }
        }
    }
    if (imports.size != receipt.saved.size ||
        imports.map { it.transactionId }.toSet().size != imports.size ||
        imports.map { it.blobId }.toSet().size != imports.size
    ) settlementUnavailable()
    return imports
}

internal fun requireExactSelectedAtelierSlotFiles(
    slot: SelectedAtelierDraftNamespace.Slot, imports: List<SelectedAtelierTerminalImport>, checkpoint: () -> Unit,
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
    val ownersPrefix = "store/ownership/operations/"
    val processPrefix = "store/ownership/processes/"
    val owners = observed.keys.filter { it.startsWith(ownersPrefix) }
    if (owners.size != imports.size) settlementUnavailable()
    for (owner in owners) {
        checkpoint()
        val name = owner.removePrefix(ownersPrefix)
        val id = name.removeSuffix(".owner").also(::requireOpaqueId)
        if (name != "$id.owner") settlementUnavailable()
        val marker = readSmallSlotLeaf(root.resolve(owner))
        val lines = marker.toString(Charsets.US_ASCII).split('\n', limit = 5)
        if (lines.size != 4 || lines[0] != "pristinepage-operation-owner-v1" || lines[1] != id || lines[3] != "") settlementUnavailable()
        val process = lines[2].also(::requireOpaqueId)
        leaves += owner
        val lock = "$processPrefix$process.lock"
        // Never open a second descriptor on the process-lifetime lock; retain the exact node in the moved tree.
        if (observed[lock]?.size != "pristinepage-process-owner-v1\n$process\n".length.toLong()) settlementUnavailable()
        leaves += lock
    }
    val expected = leaves + leaves.flatMap { leaf ->
        generateSequence(leaf.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }.toList()
    } + ""
    if (observed.keys != expected || observed.any { (relative, node) -> node.directory == (relative in leaves) }) settlementUnavailable()
    for (file in imports) {
        checkpoint()
        val original = slot.originals.resolve("sources/${file.blobId}/original.bin")
        val seal = slot.originals.resolve("staging/${file.transactionId}/seal.json")
        val sealLength = Files.size(seal)
        if (sealLength !in 1..1_048_576L || Files.size(original) != file.length) settlementUnavailable()
        Files.newInputStream(seal, READ, NOFOLLOW_LINKS).use { transferExactBytes(it, null, sealLength, file.sealHash, checkpoint) }
        Files.newInputStream(original, READ, NOFOLLOW_LINKS).use { transferExactBytes(it, null, file.length, file.hash, checkpoint) }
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
