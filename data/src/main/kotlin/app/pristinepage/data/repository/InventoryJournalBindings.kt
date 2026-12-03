package app.pristinepage.data.repository

import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.db.DefaultInventoryQueries
import app.pristinepage.data.db.DefaultInventoryQueries.Journal
import app.pristinepage.data.files.InventoryLeaf
import app.pristinepage.data.files.InventoryDirectories
import app.pristinepage.data.files.InventoryNamespace
import app.pristinepage.data.files.InventoryObject
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.files.inventoryId
import app.pristinepage.data.journal.IngestJournalCodec
import app.pristinepage.data.model.FileTransactionState
import app.pristinepage.data.model.PngExportItemIntent
import app.pristinepage.data.model.RenderFileIntent
import java.io.IOException
import java.nio.ByteBuffer

internal data class InventoryJournalBinding(
    val state: FileTransactionState,
    val target: InventoryObject,
    val stage: InventoryObject,
    val seal: InventoryObject,
    val sealHash: String?,
    val extent: Long?,
    val sha256: String?,
    val protected: Boolean,
    val committedIngest: Boolean = false,
    /** SHA-256 of the canonical ingest receipt seal metadata; null when no committed ingest receipt is being bound. */
    val canonicalSealSha256: String? = null,
    val currentIngest: CurrentCommittedIngestBinding? = null,
) {
    /** A committed receipt must authenticate both the outer file envelope and its exact canonical inner seal. */
    fun authenticatesCommittedSeal(files: InventoryDirectories, checkpoint: () -> Unit): Boolean {
        val expected = canonicalSealSha256 ?: return false
        val outerHash = sealHash ?: return false
        val bytes = files.readSeal(seal, outerHash, checkpoint) ?: return false
        return try {
            val verified = SourceFiles.verifySealBytes(bytes, stage.parent, outerHash)
            verified.sourceBlobId == target.parent && verified.byteSha256 == sha256 && verified.byteCount == extent &&
                SourceFiles.sealMetadataHash(verified.metadata) == expected
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: IOException) {
            false
        }
    }
}

/** Journal attempt is in the journal and canonical intent; these are the separate current producer execution counters. */
internal data class CurrentCommittedIngestBinding(
    val owner: DefaultInventoryQueries.CurrentIngestOwner,
    val producerId: String,
    val producerInputSha256: String,
    val executionAttempt: Long,
    val leaseGeneration: Long,
    val source: DefaultInventoryQueries.CommittedIngestSource,
)

/** Re-derive locators independently of the journal strings. These are positive catalog bindings, without an execution/reader/lease audit. */
internal class InventoryJournalBindings(
    private val rows: DefaultInventoryQueries,
    /** Called only after the named bounded owner query actually returned; a malformed payload never records an owner check. */
    private val checked: (InventoryOwnerFamily) -> Unit = {},
) {
    fun bind(row: Journal): InventoryJournalBinding {
        require(row.validNullableFields)
        val tx = requireNotNull(inventoryId(row.id))
        val payload = requireNotNull(row.payload)
        val attempt = requireNotNull(row.attempt)
        val state = FileTransactionState.valueOf(requireNotNull(row.state))
        val committed = state == FileTransactionState.COMMITTED
        val owner = requireNotNull(row.owner)
        val ingest = row.kind == "INGEST"
        val stage = InventoryObject(InventoryNamespace.STAGING, tx,
            if (ingest) InventoryLeaf.ORIGINAL_PART else InventoryLeaf.DERIVED_PART)
        val seal = stage.copy(leaf = if (ingest) InventoryLeaf.SOURCE_SEAL else InventoryLeaf.DERIVED_SEAL)
        require(row.stage == stage.relative)
        row.hash?.let(::requireSha256)
        row.seal?.let(::requireSha256)
        val sealed = state in setOf(FileTransactionState.SEALED, FileTransactionState.MOVED, FileTransactionState.COMMITTED)
        if (sealed) require(row.count != null && row.hash != null && row.seal != null)
        row.count?.let { require(it > 0 || (it == 0L && row.kind == "OCR_TEXT")) }

        var target: InventoryObject
        var ingestBinding: IngestBinding? = null
        when (row.kind) {
            "INGEST" -> ingest(row, tx, owner, attempt, payload, committed).let {
                target = it.target
                ingestBinding = it
            }
            "RENDER" -> target = render(tx, owner, attempt, payload)
            "EXPORT" -> target = export(row, tx, owner, attempt, payload)
            "OCR_TEXT" -> target = ocr(row, tx, owner, attempt, payload)
            else -> throw IllegalArgumentException()
        }
        require(row.target == target.relative)
        return InventoryJournalBinding(state, target, stage, seal, row.seal, row.count, row.hash,
            protected = row.role != null || state == FileTransactionState.QUARANTINED, committedIngest = committed && ingest,
            canonicalSealSha256 = ingestBinding?.canonicalSealSha256, currentIngest = ingestBinding?.current)
    }

    private data class IngestBinding(
        val target: InventoryObject,
        val canonicalSealSha256: String?,
        val current: CurrentCommittedIngestBinding?,
    )

    private fun ingest(row: Journal, tx: String, owner: String, attempt: Long, payload: ByteArray, committed: Boolean): IngestBinding {
        require(inventoryId(owner) != null)
        val job = rows.ingestProducer(owner, attempt)
        checked(InventoryOwnerFamily.INGEST_PRODUCER)
        val producer = requireNotNull(job)
        val input = requireNotNull(producer.input)
        val intent = IngestJournalCodec.decodeIntent(input)
        require(producer.id == intent.jobId.value && producer.kind == "RECONCILE" && producer.detached &&
            producer.digest == IngestJobIdentity.hash(input))
        require(intent.transactionId.value == tx && intent.sessionId.value == owner && intent.attempt == attempt)
        val itemBatch = rows.ingestOwner(owner, intent.documentId.value, intent.pageId.value, tx, row.state!!)
        checked(InventoryOwnerFamily.INGEST_ITEM_BATCH)
        val currentOwner = requireNotNull(itemBatch)
        val target = InventoryObject(InventoryNamespace.SOURCES, intent.sourceBlobId.value, InventoryLeaf.ORIGINAL)
        require(row.count == null || row.count <= 100L * 1024 * 1024)
        return if (committed) {
            val receipt = IngestJournalCodec.decodeCommit(payload, intent)
            require(producer.state == "SUCCEEDED" && producer.unleased && receipt.seal.sourceByteHash == row.hash &&
                receipt.seal.byteCount == row.count)
            val committedBinding = rows.committedIngest(receipt, target.relative)
            checked(InventoryOwnerFamily.COMMITTED_SOURCE_BINDINGS)
            val current = CurrentCommittedIngestBinding(currentOwner, intent.jobId.value, checkNotNull(producer.digest),
                requireNotNull(producer.executionAttempt), requireNotNull(producer.leaseGeneration), requireNotNull(committedBinding))
            // The stored journal seal is the SourceFiles outer seal digest. Binding its inner canonical metadata to this
            // receipt is a separate file read performed by the inventory before it trusts the seal.
            IngestBinding(target, SourceFiles.sealMetadataHash(IngestJournalCodec.encodeSeal(receipt.seal)), current)
        } else {
            require(payload.contentEquals(input))
            IngestBinding(target, null, null)
        }
    }

    private fun render(tx: String, owner: String, attempt: Long, payload: ByteArray): InventoryObject {
        val input = fixed(payload, RenderFileIntent.payloadBytes, "pristinepage-ordinary-render-intent-v1")
        require(input.id() == tx)
        val render = input.id()
        require(input.id() == owner)
        input.id() // Historical lease owner: its presence does not assert liveness.
        val generation = input.long
        val recordedAttempt = input.long
        require(generation > 0 && recordedAttempt == attempt)
        val digest = input.hash()
        repeat(4) { input.id() } // Page, source, blob, canonical job pin source.
        repeat(2) { input.hash() }
        require(input.long > 0)
        input.hash()
        require(input.int > 0 && input.int > 0 && !input.hasRemaining())
        val job = rows.producerById(owner)
        checked(InventoryOwnerFamily.RENDER_PRODUCERS)
        val producer = requireNotNull(job)
        require(producer.kind == "PAGE_RENDER" && producer.digest == digest && (producer.executionAttempt ?: 0L) >= attempt)
        return InventoryObject(InventoryNamespace.RENDERS, render, InventoryLeaf.RENDER)
    }

    private fun export(row: Journal, tx: String, owner: String, attempt: Long, payload: ByteArray): InventoryObject {
        if (owner.startsWith("named-album-v1:")) {
            val jobId = requireNotNull(inventoryId(owner.removePrefix("named-album-v1:")))
            val fields = payload.decodeToString().split('\u0000', limit = 5)
            require(fields.size == 4 && fields[0] == "pristinepage-named-album-v1")
            val hash = fields[1].also(::requireSha256)
            val snapshot = requireNotNull(inventoryId(fields[2]))
            val artifact = requireNotNull(inventoryId(fields[3]))
            val job = rows.producerById(jobId)
            checked(InventoryOwnerFamily.EXPORT_PRODUCERS)
            val producer = requireNotNull(job)
            val expected = "pristinepage-named-album-out-v1\u0000$snapshot\u0000$hash".encodeToByteArray()
            require(producer.kind == NamedAlbumJobInput.KIND && producer.snapshot == snapshot &&
                producer.input?.contentEquals(expected) == true && producer.digest == ExportAssemblyInput.digest(expected) &&
                (producer.executionAttempt ?: 0L) >= attempt)
            val snapshotBound = rows.namedSnapshot(snapshot, hash)
            checked(InventoryOwnerFamily.EXPORT_SNAPSHOTS)
            require(snapshotBound)
            return InventoryObject(InventoryNamespace.EXPORTS, snapshot, InventoryLeaf.ARTIFACT, artifact)
        }
        val input = fixed(payload, PngExportItemIntent.payloadBytes, "pristinepage-ordinary-png-export-item-v1")
        val snapshot = input.id()
        val snapshotHash = input.hash()
        val job = input.id()
        val digest = input.hash()
        input.id()
        val generation = input.long
        val recordedAttempt = input.long
        require(generation > 0 && recordedAttempt == attempt)
        val ordinal = input.int
        require(ordinal in 0 until PngExportItemIntent.MAX_ITEMS && input.int > 0 && input.int > 0)
        repeat(3) { input.id() }
        input.hash()
        val byteHash = input.hash()
        val byteCount = input.long
        require(byteCount > 0 && (row.hash == null || row.hash == byteHash) && (row.count == null || row.count == byteCount))
        input.hash()
        val artifact = input.id()
        require(input.id() == tx && !input.hasRemaining() && owner == "export-item-v1:$job:$ordinal")
        val producerRow = rows.producerById(job)
        checked(InventoryOwnerFamily.EXPORT_PRODUCERS)
        val producer = requireNotNull(producerRow)
        require(producer.kind == "EXPORT_ASSEMBLY" && producer.snapshot == snapshot && producer.digest == digest &&
            (producer.executionAttempt ?: 0L) >= attempt)
        val snapshotBound = rows.namedSnapshot(snapshot, snapshotHash)
        checked(InventoryOwnerFamily.EXPORT_SNAPSHOTS)
        require(snapshotBound)
        return InventoryObject(InventoryNamespace.EXPORTS, snapshot, InventoryLeaf.ARTIFACT, artifact)
    }

    private fun ocr(row: Journal, tx: String, owner: String, attempt: Long, payload: ByteArray): InventoryObject {
        val intent = OcrTextExportIntent.decode(payload)
        require(intent.transaction.value == tx && (intent.artifact.value == owner || intent.journalOwner == owner) && attempt == 1L &&
            intent.byteCount == row.count && intent.textSha256 == row.hash)
        val producerRow = rows.producerById(intent.producer.value)
        checked(InventoryOwnerFamily.OCR_PRODUCERS)
        val producer = requireNotNull(producerRow)
        require(producer.kind == OcrJobInput.KIND && producer.state == "SUCCEEDED" && producer.detached &&
            producer.digest == intent.producerInputSha256 &&
            producer.input?.let(ExportAssemblyInput::digest) == intent.producerInputSha256)
        return InventoryObject(InventoryNamespace.OCR_TEXT, intent.artifact.value, InventoryLeaf.OCR_TEXT)
    }

    private fun fixed(bytes: ByteArray, size: Int, tag: String): ByteBuffer {
        require(bytes.size == size)
        val buffer = ByteBuffer.wrap(bytes)
        require("$tag\u0000".encodeToByteArray().all { buffer.get() == it })
        return buffer
    }

    private fun ByteBuffer.id(): String = requireNotNull(inventoryId(text(36)))
    private fun ByteBuffer.hash(): String = text(64).also(::requireSha256)
    private fun ByteBuffer.text(size: Int): String = ByteArray(size).also { get(it) }.decodeToString()
}
