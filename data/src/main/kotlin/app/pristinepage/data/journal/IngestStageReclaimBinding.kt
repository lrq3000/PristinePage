package app.pristinepage.data.journal

import app.pristinepage.data.model.requireOpaqueId
import java.util.Collections

internal const val RECLAIM_FORMAT = 1L
internal const val RECLAIM_ROLE = "COMMITTED_INGEST_ORIGINAL_PART"
internal const val RECLAIM_MAX_BINDING_BYTES = 16 * 1024
internal const val RECLAIM_MAX_MOVE_BYTES = 1024

private const val MAX_ORIGINAL = 100L * 1024 * 1024
private const val MAX_INGEST_RECORD = 512L * 1024
private const val MAX_OUTER_SEAL = 1024L * 1024
private val lowerHexSha256 = Regex("[0-9a-f]{64}")

internal fun requireReclaimSha256(value: String) = require(lowerHexSha256.matches(value))

internal data class EvidenceDigest(val bytes: Long, val sha256: String) {
    init {
        require(bytes > 0)
        requireReclaimSha256(sha256)
    }
}

/** Mount is part of the descriptor observation. The same device/inode at a different mount is not fresh ownership. */
internal data class ReclaimNode(val device: Long, val inode: Long, val mount: Long) {
    init { require(device >= 0 && inode > 0 && mount > 0) }
    fun aliases(other: ReclaimNode): Boolean = device == other.device && inode == other.inode
    fun sameMount(other: ReclaimNode): Boolean = device == other.device && mount == other.mount
}

/** Fixed Default roles: trusted files anchor, own database parent and pristinepage.db, and filesDir/store. No serialized pathname. */
internal data class ReclaimNamespacePair(
    val libraryId: String,
    val generation: Long,
    val filesAnchor: ReclaimNode,
    val databaseParent: ReclaimNode,
    val database: ReclaimNode,
    val store: ReclaimNode,
) {
    init {
        requireOpaqueId(libraryId)
        require(generation > 0)
        val nodes = listOf(filesAnchor, databaseParent, database, store)
        require(nodes.distinctBy { it.device to it.inode }.size == nodes.size)
        require(database.sameMount(databaseParent) && store.sameMount(filesAnchor))
    }
}

/** Input to a future pre-open admission. Required must come from an independent creation-time record, never an observed open or migration. */
internal sealed interface ReclaimPairState {
    data object Legacy : ReclaimPairState
    data object Unavailable : ReclaimPairState
    data class Required(val evidence: ReclaimNamespacePair) : ReclaimPairState

    fun proves(observed: ReclaimNamespacePair?): Boolean = this is Required && evidence == observed
}

internal data class ReclaimIssuer(
    val pair: ReclaimNamespacePair,
    val activation: Long,
    val storeRootKey: String,
    val sourceMarker: ReclaimNode,
) {
    init {
        require(activation > 0)
        requireReclaimSha256(storeRootKey)
        require(sourceMarker.sameMount(pair.filesAnchor))
        require(listOf(pair.filesAnchor, pair.databaseParent, pair.database, pair.store).none(sourceMarker::aliases))
    }
}

internal data class ReclaimBatchItem(val itemId: String, val pageId: String) {
    init { requireOpaqueId(itemId); requireOpaqueId(pageId) }
}

/** List order binds the exact contiguous zero-based reservation ordinals. All entries denote settled ordinary ITEMs. */
internal class ReclaimBatch(val id: String, items: List<ReclaimBatchItem>) {
    val items: List<ReclaimBatchItem>

    init {
        requireOpaqueId(id)
        require(items.size in 1..100)
        val snapshot = items.toList()
        require(snapshot.size in 1..100 && snapshot.none { it.itemId == id })
        require(snapshot.distinctBy { it.itemId }.size == snapshot.size && snapshot.distinctBy { it.pageId }.size == snapshot.size)
        this.items = Collections.unmodifiableList(snapshot)
    }

    override fun equals(other: Any?) = other is ReclaimBatch && id == other.id && items == other.items
    override fun hashCode() = 31 * id.hashCode() + items.hashCode()
}

/** The tuple denotes INGEST/COMMITTED with no error, current ITEM and settled root BATCH, all in this document. */
internal data class ReclaimIngest(
    val transactionId: String,
    val attempt: Long,
    val itemId: String,
    val documentId: String,
    val updatedAt: Long,
    val receiptRevision: Long,
    val batch: ReclaimBatch,
) {
    init {
        listOf(transactionId, itemId, documentId).forEach(::requireOpaqueId)
        require(attempt in 1..Int.MAX_VALUE.toLong() && receiptRevision > 0)
        require(batch.items.any { it.itemId == itemId })
    }
}

/** RECONCILE/SUCCEEDED, no active lease, snapshot or page ordinal; the key is derived from ITEM and attempt. */
internal data class ReclaimProducer(
    val jobId: String,
    val input: EvidenceDigest,
    val jobAttempt: Long,
    val leaseGeneration: Long,
) {
    init {
        requireOpaqueId(jobId)
        require(input.bytes <= MAX_INGEST_RECORD && jobAttempt in 1..Int.MAX_VALUE.toLong() && leaseGeneration > 0)
    }
}

internal sealed interface CaptureDayEvidence {
    data object Legacy : CaptureDayEvidence
    data class Checked(val epochDay: Long?) : CaptureDayEvidence {
        init { require(epochDay == null || epochDay in -719162L..2932896L) }
    }
}

/** Digest and UTF-8 byte extent only: neither the allocated label nor its comparison key is copied into the ledger. */
internal data class ReclaimName(val filename: EvidenceDigest, val comparisonKey: EvidenceDigest) {
    init { require(filename.bytes <= 1024 && comparisonKey.bytes <= 1024) }
}

internal data class ReclaimReceipt(
    val version: Long,
    val commit: EvidenceDigest,
    val outerSeal: EvidenceDigest,
    val innerSeal: EvidenceDigest,
    val captureDay: CaptureDayEvidence,
    val name: ReclaimName?,
) {
    init {
        require(version in 1..3)
        require(commit.bytes <= MAX_INGEST_RECORD && innerSeal.bytes <= MAX_INGEST_RECORD && outerSeal.bytes <= MAX_OUTER_SEAL)
        require(version != 1L || captureDay == CaptureDayEvidence.Legacy)
        require(version != 2L || captureDay is CaptureDayEvidence.Checked)
        require((version == 3L) == (name != null))
    }
}

/** READY Source and SourceBlob. Remaining typed byte/pixel/MIME/dimension/profile fields are bound by the exact commit receipt digest. */
internal data class ReclaimCatalog(
    val sourceId: String,
    val blobId: String,
    val storedRefs: Long,
    val actualRefs: Long,
    val storedSources: Long,
    val actualSources: Long,
) {
    init {
        requireOpaqueId(sourceId); requireOpaqueId(blobId)
        require(storedRefs > 0 && storedRefs == actualRefs)
        require(storedSources > 0 && storedSources == actualSources)
    }
}

internal data class ReclaimFile(val node: ReclaimNode, val content: EvidenceDigest, val links: Long) {
    init { require(links == 1L) }
}

internal data class ReclaimFiles(
    val staging: ReclaimNode,
    val stageParent: ReclaimNode,
    val sources: ReclaimNode,
    val finalParent: ReclaimNode,
    val stage: ReclaimFile,
    val final: ReclaimFile,
    val seal: ReclaimFile,
) {
    init {
        require(stage.content == final.content && stage.content.bytes <= MAX_ORIGINAL)
        require(seal.content.bytes <= MAX_OUTER_SEAL)
        val nodes = listOf(staging, stageParent, sources, finalParent, stage.node, final.node, seal.node)
        require(nodes.distinctBy { it.device to it.inode }.size == nodes.size && nodes.all(staging::sameMount))
    }
}

internal data class IngestStageReclaimBinding(
    val id: String,
    val issuer: ReclaimIssuer,
    val ingest: ReclaimIngest,
    val producer: ReclaimProducer,
    val receipt: ReclaimReceipt,
    val catalog: ReclaimCatalog,
    val files: ReclaimFiles,
    val reservedAt: Long,
) {
    init {
        requireOpaqueId(id)
        require(files.staging.sameMount(issuer.pair.store) && files.seal.content == receipt.outerSeal)
        val nodes = listOf(files.staging, files.stageParent, files.sources, files.finalParent, files.stage.node, files.final.node, files.seal.node)
        require(listOf(issuer.pair.filesAnchor, issuer.pair.databaseParent, issuer.pair.database, issuer.pair.store,
            issuer.sourceMarker).none { owner -> nodes.any(owner::aliases) })
    }

    val stageLocator: String get() = "staging/${ingest.transactionId}/original.part"
    val finalLocator: String get() = "sources/${catalog.blobId}/original.bin"
}

internal data class ReclaimMoveWitness(
    val id: String,
    val bindingSha256: String,
    val stageParent: ReclaimNode,
    val quarantineParent: ReclaimNode,
    val quarantined: ReclaimFile,
) {
    init {
        requireOpaqueId(id)
        requireReclaimSha256(bindingSha256)
        require(stageParent.sameMount(quarantineParent) && !stageParent.aliases(quarantineParent))
        require(quarantined.node.sameMount(quarantineParent) && !quarantined.node.aliases(quarantineParent))
    }

    fun requireFor(binding: IngestStageReclaimBinding) {
        require(id == binding.id && bindingSha256 == IngestStageReclaimCodec.digest(IngestStageReclaimCodec.encode(binding)))
        require(stageParent == binding.files.stageParent && quarantined == binding.files.stage)
        require(listOf(binding.files.staging, binding.files.sources, binding.files.finalParent, binding.files.final.node,
            binding.files.seal.node, binding.issuer.pair.filesAnchor, binding.issuer.pair.databaseParent,
            binding.issuer.pair.database, binding.issuer.pair.store, binding.issuer.sourceMarker).none(quarantineParent::aliases))
    }
}

internal enum class ReclaimPhase(val generation: Long) { INTENT(1), MOVED(2), COMMITTED(3) }

/** Observed state is metadata only. In particular COMMITTED does not carry the original writer's commit-return witness. */
internal sealed class ReclaimRecord(val phase: ReclaimPhase) {
    abstract val binding: IngestStageReclaimBinding
    val generation: Long get() = phase.generation

    data class Intent(override val binding: IngestStageReclaimBinding) : ReclaimRecord(ReclaimPhase.INTENT)

    data class Moved(
        override val binding: IngestStageReclaimBinding, val movedAt: Long, val witness: ReclaimMoveWitness,
    ) : ReclaimRecord(ReclaimPhase.MOVED) {
        init { witness.requireFor(binding) }
    }

    data class Committed(
        override val binding: IngestStageReclaimBinding, val movedAt: Long, val witness: ReclaimMoveWitness, val committedAt: Long,
    ) : ReclaimRecord(ReclaimPhase.COMMITTED) {
        init { witness.requireFor(binding) }
    }
}
