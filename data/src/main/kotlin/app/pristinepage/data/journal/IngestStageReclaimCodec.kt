package app.pristinepage.data.journal

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Ordered and domain-tagged. Strings have a big-endian byte extent, numbers are signed big-endian Longs, and nullable projections have explicit tags. */
internal object IngestStageReclaimCodec {
    private const val BINDING_TAG = "ingest-stage-reclaim-v1"
    private const val MOVE_TAG = "ingest-stage-reclaim-moved-v1"
    private const val PAIR_TAG = "ingest-stage-reclaim-default-pair-v1"
    private const val QUARANTINE_ROLE = "COMMITTED_ORIGINAL_PART_QUARANTINE"

    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun encode(binding: IngestStageReclaimBinding): ByteArray = encode(BINDING_TAG, RECLAIM_MAX_BINDING_BYTES) {
        text(binding.id)
        text("DEFAULT")
        val issuer = binding.issuer
        pair(issuer.pair)
        writeLong(issuer.activation)
        text(issuer.storeRootKey)
        node(issuer.sourceMarker)

        val ingest = binding.ingest
        text(ingest.transactionId)
        writeLong(ingest.attempt)
        text(ingest.itemId)
        text(ingest.documentId)
        writeLong(ingest.updatedAt)
        writeLong(ingest.receiptRevision)
        text(ingest.batch.id)
        writeLong(ingest.batch.items.size.toLong())
        ingest.batch.items.forEach { child ->
            text(child.itemId)
            text(child.pageId)
        }

        val producer = binding.producer
        text(producer.jobId)
        evidence(producer.input)
        writeLong(producer.jobAttempt)
        writeLong(producer.leaseGeneration)

        val receipt = binding.receipt
        writeLong(receipt.version)
        evidence(receipt.commit)
        evidence(receipt.outerSeal)
        evidence(receipt.innerSeal)
        when (val day = receipt.captureDay) {
            CaptureDayEvidence.Legacy -> writeByte(0)
            is CaptureDayEvidence.Checked -> {
                writeByte(if (day.epochDay == null) 1 else 2)
                day.epochDay?.let(::writeLong)
            }
        }
        val name = receipt.name
        writeByte(if (name == null) 0 else 1)
        if (name != null) {
            evidence(name.filename)
            evidence(name.comparisonKey)
        }

        val catalog = binding.catalog
        text(catalog.sourceId)
        text(catalog.blobId)
        writeLong(catalog.storedRefs)
        writeLong(catalog.actualRefs)
        writeLong(catalog.storedSources)
        writeLong(catalog.actualSources)

        // The IDs and fixed roles determine the names; no freeform locator can enter this record.
        text(RECLAIM_ROLE)
        val files = binding.files
        node(files.staging)
        node(files.stageParent)
        node(files.sources)
        node(files.finalParent)
        file(files.stage)
        file(files.final)
        file(files.seal)
        text(QUARANTINE_ROLE)
        writeLong(binding.reservedAt)
    }

    fun decode(bytes: ByteArray): IngestStageReclaimBinding = decode(
        BINDING_TAG, RECLAIM_MAX_BINDING_BYTES, bytes, ::encode,
    ) {
        val id = text()
        require(text() == "DEFAULT")
        val issuer = ReclaimIssuer(pair(), readLong(), text(), node())
        val transaction = text()
        val attempt = readLong()
        val item = text()
        val document = text()
        val updatedAt = readLong()
        val revision = readLong()
        val batchId = text()
        val batchSize = readLong()
        require(batchSize in 1..100)
        val batch = ReclaimBatch(batchId, List(batchSize.toInt()) { ReclaimBatchItem(text(), text()) })
        val ingest = ReclaimIngest(transaction, attempt, item, document, updatedAt, revision, batch)
        val producer = ReclaimProducer(text(), evidence(), readLong(), readLong())
        val version = readLong()
        val commit = evidence()
        val outerSeal = evidence()
        val innerSeal = evidence()
        val day = when (readUnsignedByte()) {
            0 -> CaptureDayEvidence.Legacy
            1 -> CaptureDayEvidence.Checked(null)
            2 -> CaptureDayEvidence.Checked(readLong())
            else -> throw IllegalArgumentException("Invalid reclaim capture-day tag")
        }
        val name = when (readUnsignedByte()) {
            0 -> null
            1 -> ReclaimName(evidence(), evidence())
            else -> throw IllegalArgumentException("Invalid reclaim name tag")
        }
        val receipt = ReclaimReceipt(version, commit, outerSeal, innerSeal, day, name)
        val catalog = ReclaimCatalog(text(), text(), readLong(), readLong(), readLong(), readLong())
        require(text() == RECLAIM_ROLE)
        val files = ReclaimFiles(node(), node(), node(), node(), file(), file(), file())
        require(text() == QUARANTINE_ROLE)
        IngestStageReclaimBinding(id, issuer, ingest, producer, receipt, catalog, files, readLong())
    }

    fun encodeMove(witness: ReclaimMoveWitness): ByteArray = encode(MOVE_TAG, RECLAIM_MAX_MOVE_BYTES) {
        text(witness.id)
        text(witness.bindingSha256)
        node(witness.stageParent)
        node(witness.quarantineParent)
        file(witness.quarantined)
    }

    fun decodeMove(bytes: ByteArray): ReclaimMoveWitness = decode(
        MOVE_TAG, RECLAIM_MAX_MOVE_BYTES, bytes, ::encodeMove,
    ) { ReclaimMoveWitness(text(), text(), node(), node(), file()) }

    fun encodePair(evidence: ReclaimNamespacePair): ByteArray = encode(PAIR_TAG, RECLAIM_MAX_MOVE_BYTES) { pair(evidence) }

    fun decodePair(bytes: ByteArray): ReclaimNamespacePair = decode(
        PAIR_TAG, RECLAIM_MAX_MOVE_BYTES, bytes, ::encodePair,
    ) { pair() }

    private fun encode(tag: String, max: Int, fields: DataOutputStream.() -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use {
            it.text(tag)
            it.writeLong(RECLAIM_FORMAT)
            it.fields()
        }
        return output.toByteArray().also { require(it.size in 1..max) }
    }

    private fun <T> decode(
        tag: String, max: Int, bytes: ByteArray, canonical: (T) -> ByteArray, fields: DataInputStream.() -> T,
    ): T {
        require(bytes.size in 1..max)
        val input = bytes.copyOf()
        return try {
            DataInputStream(ByteArrayInputStream(input)).use {
                require(it.text() == tag && it.readLong() == RECLAIM_FORMAT)
                val value = it.fields()
                require(it.read() == -1 && canonical(value).contentEquals(input))
                value
            }
        } catch (_: IOException) {
            throw IllegalArgumentException("Invalid reclaim record encoding")
        }
    }

    private fun DataOutputStream.text(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..64)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.text(): String {
        val length = readInt()
        require(length in 1..64)
        val bytes = ByteArray(length)
        readFully(bytes)
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun DataOutputStream.node(node: ReclaimNode) {
        writeLong(node.device)
        writeLong(node.inode)
        writeLong(node.mount)
    }

    private fun DataInputStream.node() = ReclaimNode(readLong(), readLong(), readLong())

    private fun DataOutputStream.evidence(digest: EvidenceDigest) {
        writeLong(digest.bytes)
        text(digest.sha256)
    }

    private fun DataInputStream.evidence() = EvidenceDigest(readLong(), text())

    private fun DataOutputStream.file(file: ReclaimFile) {
        node(file.node)
        evidence(file.content)
        writeLong(file.links)
    }

    private fun DataInputStream.file() = ReclaimFile(node(), evidence(), readLong())

    private fun DataOutputStream.pair(pair: ReclaimNamespacePair) {
        text(pair.libraryId)
        writeLong(pair.generation)
        node(pair.filesAnchor)
        node(pair.databaseParent)
        node(pair.database)
        node(pair.store)
    }

    private fun DataInputStream.pair() = ReclaimNamespacePair(text(), readLong(), node(), node(), node(), node())
}
