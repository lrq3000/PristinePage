package app.pristinepage.data.repository

import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.db.DefaultInventoryQueries
import app.pristinepage.data.db.DefaultInventoryQueries.Catalog
import app.pristinepage.data.files.InventoryDirectories
import app.pristinepage.data.files.InventoryDirectories.Probe
import app.pristinepage.data.files.InventoryDirectoryEntry
import app.pristinepage.data.files.InventoryLeaf
import app.pristinepage.data.files.InventoryNamespace
import app.pristinepage.data.files.InventoryObject
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.files.inventoryId
import app.pristinepage.data.model.FileTransactionState
import java.util.Collections
import kotlinx.coroutines.CancellationException

internal enum class InventoryClassification { RETAINED, INTERRUPTED, MISSING_OR_MISMATCH, KNOWN_RESIDUE, UNEXPLAINED, BLOCKED }
internal enum class InventoryReason {
    CATALOG_BYTES, DIRECTORY_BINDING, JOURNAL_BINDING, PROTECTED, COMMITTED_DUPLICATE,
    MISSING, BYTE_MISMATCH, CONFLICTING_METADATA, NO_EXACT_BINDING, UNEXPECTED_ENTRY,
    ENTRY_UNAVAILABLE, CATALOG_UNAVAILABLE, BYTE_BUDGET,
}

internal enum class InventoryLeafRole { PAYLOAD, SEAL }

internal data class InventoryObservation(
    val namespace: InventoryNamespace, val classification: InventoryClassification, val reason: InventoryReason, val id: String? = null,
    val leafRole: InventoryLeafRole? = null,
)

internal enum class InventoryOwnerFamily {
    INGEST_PRODUCER, INGEST_ITEM_BATCH, COMMITTED_SOURCE_BINDINGS, DRAFT_ASSOCIATION,
    PAGE_AND_RECIPE_HISTORY_PINS, SOURCE_PINS,
    RENDER_PRODUCERS, RENDER_REFERENCES, ACCEPTED_RENDERS, EXPORT_PRODUCERS, EXPORT_SNAPSHOTS,
    PUBLICATIONS, SHARE_LEASES, MASK_REFERENCES, OCR_PRODUCERS, OCR_OBSERVATION, OCR_CONSENT, ACTIVE_BORROWERS,
}

internal enum class InventoryOwnerCoverage { PARTIAL, UNEXAMINED }

internal enum class InventoryDirection { EXPECTED_CATALOG, EXPECTED_JOURNALS, DIRECTORY }
internal data class InventoryCoverage(
    val direction: InventoryDirection, val namespace: InventoryNamespace, val exhausted: Boolean, val obstructed: Boolean,
    val entries: Long, val excludedEntries: Long,
)

/** Identity-only ticket, valid once and only within its issuing retained scan. Carries neither a cursor nor a store capability. */
internal class InventoryContinuation internal constructor()

internal class DefaultInventorySession(
    val start: InventoryContinuation,
    /** Consumption is synchronous under a fresh activation and Move fence. Retained values are historical observations. */
    val read: suspend (InventoryContinuation, Int, (InventoryDiagnostic) -> Unit) -> Unit,
)

internal data class InventoryDiagnostic(
    val observations: List<InventoryObservation>, val coverage: List<InventoryCoverage>, val workUnits: Int,
    val continuation: InventoryContinuation?,
    /** Per-family observation status. No family is reported fully checked; absent work is UNEXAMINED, not absent ownership. */
    val ownerCoverage: Map<InventoryOwnerFamily, InventoryOwnerCoverage>,
) {
    /** Scan traversal completeness only. This is never a global ownership or cleanup-eligibility result; see [ownerCoverage]. */
    val complete: Boolean get() = continuation == null && coverage.all { it.exhausted && !it.obstructed }
    val requiresNewPass: Boolean get() = continuation == null && !complete
}

/** Round-robin across fixed lanes. Reports describe live observations, which can overlap and may change between units. No report determines all owners, readiness, or removal eligibility. */
internal class DefaultStoreInventory(
    private val rows: DefaultInventoryQueries,
    private val files: InventoryDirectories,
) : AutoCloseable {
    private val observedOwners = mutableSetOf<InventoryOwnerFamily>()
    private val bindings = InventoryJournalBindings(rows) { observedOwners += it }
    private val lanes = buildList {
        Catalog.entries.forEach { add(CatalogLane(it)) }
        add(JournalLane())
        InventoryNamespace.entries.forEach { add(DirectoryLane(it)) }
    }
    private var nextLane = 0
    val start = InventoryContinuation()
    private var expected: InventoryContinuation? = start

    @Synchronized
    fun read(continuation: InventoryContinuation, budget: Int, checkpoint: () -> Unit): InventoryDiagnostic {
        require(budget in 1..16) { "Invalid inventory budget" }
        check(expected === continuation) { "Inventory continuation unavailable" }
        val observations = mutableListOf<InventoryObservation>()
        var units = 0
        try {
            while (units < budget && lanes.any { !it.exhausted }) {
                checkpoint()
                val lane = lanes[nextLane]
                nextLane = (nextLane + 1) % lanes.size
                if (lane.exhausted) continue
                units++
                val result = try {
                    lane.step(checkpoint)
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: android.database.SQLException) {
                    lane.exhausted = true
                    listOf(observation(lane.namespace, InventoryClassification.BLOCKED, InventoryReason.CATALOG_UNAVAILABLE))
                }
                lane.obstructed = lane.obstructed || result.any { it.classification == InventoryClassification.BLOCKED }
                observations += result
            }
            checkpoint()
            expected = if (lanes.any { !it.exhausted }) InventoryContinuation() else null
            return InventoryDiagnostic(Collections.unmodifiableList(observations),
                Collections.unmodifiableList(lanes.map { it.coverage() }), units, expected,
                Collections.unmodifiableMap(InventoryOwnerFamily.entries.associateWith {
                    if (it in observedOwners) InventoryOwnerCoverage.PARTIAL else InventoryOwnerCoverage.UNEXAMINED
                }))
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    @Synchronized
    override fun close() {
        expected = null
        files.close()
    }

    private abstract class Lane(val namespace: InventoryNamespace, val direction: InventoryDirection) {
        var exhausted = false
        var obstructed = false
        var entries = 0L
        var excluded = 0L
        fun end(): List<InventoryObservation> { exhausted = true; return emptyList() }
        fun coverage() = InventoryCoverage(direction, namespace, exhausted, obstructed, entries, excluded)
        abstract fun step(checkpoint: () -> Unit): List<InventoryObservation>
    }

    private inner class CatalogLane(private val kind: Catalog) : Lane(kind.namespace, InventoryDirection.EXPECTED_CATALOG) {
        private var after: Long? = null

        override fun step(checkpoint: () -> Unit): List<InventoryObservation> {
            val row = rows.memberAfter(kind, after) ?: return end()
            entries++
            after = row.key
            val target = target(kind, row)
                ?: return listOf(badMetadata(namespace, inventoryId(row.id)))
            if (kind == Catalog.MASK) return listOf(probe(target, null, null, InventoryReason.PROTECTED, checkpoint))
            if (row.state != "READY") {
                return listOf(probe(target, null, null, InventoryReason.PROTECTED, checkpoint))
            }
            val count = row.count?.takeIf { it > 0 && (kind != Catalog.SOURCE || it <= 100L * 1024 * 1024) }
                ?: return listOf(badMetadata(namespace, target.id))
            val hash = admittedHash(row.hash) ?: return listOf(badMetadata(namespace, target.id))
            return listOf(probe(target, count, hash, InventoryReason.CATALOG_BYTES, checkpoint))
        }
    }

    private inner class JournalLane : Lane(InventoryNamespace.STAGING, InventoryDirection.EXPECTED_JOURNALS) {
        private var after: Long? = null

        override fun step(checkpoint: () -> Unit): List<InventoryObservation> {
            val row = noteJournal(rows.journalAfter(after) ?: return end())
            entries++
            after = row.key
            if (row.kind in EXCLUDED_JOURNALS || row.kind == "DELETE_DOCUMENT" && row.role == "METADATA_ONLY") {
                excluded++
                return emptyList()
            }
            val bound = bind(row) ?: return listOf(badMetadata(namespace, inventoryId(row.id)))
            return inspectJournal(bound, checkpoint)
        }
    }

    private inner class DirectoryLane(namespace: InventoryNamespace) : Lane(namespace, InventoryDirection.DIRECTORY) {
        private var pending: InventoryObject? = null
        private var journalAfter: Long? = null

        override fun step(checkpoint: () -> Unit): List<InventoryObservation> {
            pending?.let { return advanceUnbound(it) }
            val next = files.next(namespace)
            if (next == InventoryDirectoryEntry.End) return end()
            entries++
            return when (next) {
                InventoryDirectoryEntry.Container -> emptyList()
                InventoryDirectoryEntry.End -> error("The lane already ended")
                InventoryDirectoryEntry.Excluded -> { excluded++; emptyList() }
                InventoryDirectoryEntry.Protected ->
                    listOf(observation(namespace, InventoryClassification.RETAINED, InventoryReason.PROTECTED))
                InventoryDirectoryEntry.Unexpected ->
                    listOf(observation(namespace, InventoryClassification.UNEXPLAINED, InventoryReason.UNEXPECTED_ENTRY))
                InventoryDirectoryEntry.Blocked ->
                    listOf(observation(namespace, InventoryClassification.BLOCKED, InventoryReason.ENTRY_UNAVAILABLE))
                is InventoryDirectoryEntry.Member -> inspectMember(next.objectPath)
            }
        }

        private fun inspectMember(file: InventoryObject): List<InventoryObservation> {
            when (namespace) {
                InventoryNamespace.STAGING -> {
                    val journal = rows.journal(file.parent)?.let(::noteJournal) ?: return listOf(unexplained(file))
                    val bound = bind(journal) ?: return listOf(badMetadata(namespace, file.id, leafRole(file)))
                    if (file != bound.stage && file != bound.seal) return listOf(unexplained(file))
                    // Catalog direction supplies the byte observation for this exact journal member.
                    return emptyList()
                }
                InventoryNamespace.OCR_TEXT -> {
                    val journal = rows.ocrJournal(file.id)
                    if (journal != null) {
                        val bound = bind(journal) ?: return listOf(badMetadata(namespace, file.id))
                        return if (file == bound.target) emptyList() else listOf(badMetadata(namespace, file.id))
                    }
                }
                InventoryNamespace.MASKS -> {
                    val mask = rows.member(Catalog.MASK, file.id)
                    return listOf(if (mask == null || target(Catalog.MASK, mask) == file) {
                        observation(namespace, InventoryClassification.RETAINED, InventoryReason.PROTECTED, file.id)
                    } else badMetadata(namespace, file.id))
                }
                else -> Unit
            }
            if (namespace != InventoryNamespace.OCR_TEXT) {
                val kind = Catalog.entries.single { it.namespace == namespace }
                val catalog = rows.member(kind, file.id)
                if (catalog != null) {
                    return listOf(if (target(kind, catalog) == file) {
                        observation(namespace, InventoryClassification.RETAINED, InventoryReason.DIRECTORY_BINDING, file.id)
                    } else badMetadata(namespace, file.id))
                }
            }
            // In v8 finalPath has no index. Do not query for its first match in an arbitrarily large table. Seek one physical row per future turn, including misses, leaving every other lane runnable.
            pending = file
            journalAfter = null
            return emptyList()
        }

        private fun advanceUnbound(file: InventoryObject): List<InventoryObservation> {
            val item = rows.journalTargetAfter(journalAfter, file.relative)
            if (item == null) {
                pending = null
                return listOf(unexplained(file))
            }
            journalAfter = item.first
            if (!item.second) return emptyList()
            val row = rows.journalByKey(item.first)?.let(::noteJournal)
            val bound = row?.let(::bind)
            if (bound?.target != file) {
                // A contradictory locator does not authorize opening the payload or hiding later candidates.
                return listOf(badMetadata(namespace, file.id))
            }
            pending = null
            return emptyList()
        }
    }

    private fun inspectJournal(bound: InventoryJournalBinding, checkpoint: () -> Unit): List<InventoryObservation> = buildList {
        val settled = bound.state == FileTransactionState.COMMITTED
        val requiresSeal = bound.state in SEALED_STATES
        val retained = settled || bound.state in RETAINED_STATES
        val seal = files.probe(bound.seal, null, bound.sealHash, checkpoint)
        val sealTrusted = seal == Probe.MATCH && bound.sealHash != null && sealMatchesReceipt(bound, checkpoint)
        if (seal != Probe.MISSING || requiresSeal) {
            add(result(bound.seal, seal, if (retained) InventoryClassification.RETAINED else InventoryClassification.INTERRUPTED,
                if (retained) InventoryReason.PROTECTED else InventoryReason.JOURNAL_BINDING))
        }

        val byteHash = bound.sha256.takeIf {
            sealTrusted || (requiresSeal && bound.target.namespace == InventoryNamespace.OCR_TEXT)
        }
        val byteCount = bound.extent.takeIf { byteHash != null }
        val stage = files.probe(bound.stage, byteCount, byteHash, checkpoint)
        val target = if (requiresSeal || !settled) files.probe(bound.target, byteCount, byteHash, checkpoint) else Probe.MISSING
        if (stage != Probe.MISSING) {
            val duplicate = bound.committedIngest && !bound.protected && sealTrusted && stage == Probe.MATCH &&
                target == Probe.MATCH && files.distinct(bound.stage, bound.target)
            add(result(bound.stage, stage, when {
                duplicate -> InventoryClassification.KNOWN_RESIDUE
                retained -> InventoryClassification.RETAINED
                else -> InventoryClassification.INTERRUPTED
            }, when {
                duplicate -> InventoryReason.COMMITTED_DUPLICATE
                retained || bound.protected -> InventoryReason.PROTECTED
                else -> InventoryReason.JOURNAL_BINDING
            }))
        }
        if (target != Probe.MISSING || settled || bound.state == FileTransactionState.MOVED) {
            if (target == Probe.MATCH && requiresSeal && !sealTrusted) {
                add(badMetadata(bound.target.namespace, bound.target.id))
            } else {
                add(result(bound.target, target, if (retained) InventoryClassification.RETAINED else InventoryClassification.INTERRUPTED,
                    if (bound.protected) InventoryReason.PROTECTED else InventoryReason.JOURNAL_BINDING))
            }
        }
        if (stage == Probe.MISSING && target == Probe.MISSING && bound.state == FileTransactionState.SEALED) {
            add(result(bound.stage, Probe.MISSING, InventoryClassification.INTERRUPTED, InventoryReason.JOURNAL_BINDING))
        }
        if (isEmpty()) {
            add(observation(bound.stage.namespace, if (retained) InventoryClassification.RETAINED else InventoryClassification.INTERRUPTED,
                InventoryReason.JOURNAL_BINDING, bound.stage.id, leafRole(bound.stage)))
        }
    }

    private fun target(kind: Catalog, row: DefaultInventoryQueries.Member): InventoryObject? {
        val id = inventoryId(row.id) ?: return null
        if (row.state == null || (kind != Catalog.MASK && inventoryId(row.parent) == null)) return null
        val target = when (kind) {
            Catalog.SOURCE -> InventoryObject(kind.namespace, id, InventoryLeaf.ORIGINAL)
            Catalog.RENDER -> InventoryObject(kind.namespace, id, InventoryLeaf.RENDER)
            Catalog.EXPORT -> InventoryObject(kind.namespace, checkNotNull(row.parent), InventoryLeaf.ARTIFACT, id)
            Catalog.MASK -> InventoryObject(kind.namespace, id, InventoryLeaf.MASK)
        }
        return target.takeIf { it.relative == row.path }
    }

    private fun bind(row: DefaultInventoryQueries.Journal): InventoryJournalBinding? = try {
        bindings.bind(row)
    } catch (_: IllegalArgumentException) {
        null
    }

    /** The projection evaluates the draft association for every INGEST row; record that bounded query where it runs. */
    private fun noteJournal(row: DefaultInventoryQueries.Journal): DefaultInventoryQueries.Journal {
        if (row.kind == "INGEST") observedOwners += InventoryOwnerFamily.DRAFT_ASSOCIATION
        return row
    }

    /** For a committed ingest, the seal file's inner canonical metadata must hash to the receipt seal captured during binding. */
    private fun sealMatchesReceipt(bound: InventoryJournalBinding, checkpoint: () -> Unit): Boolean {
        val expected = bound.canonicalSealSha256 ?: return true
        val sealHash = bound.sealHash ?: return false
        val bytes = files.readSeal(bound.seal, sealHash, checkpoint) ?: return false
        return try {
            val verified = SourceFiles.verifySealBytes(bytes, bound.stage.parent, sealHash)
            // The outer envelope is part of the writer's claim: a valid-looking seal around the right receipt must not
            // name a different Blob, digest or extent than the intent and journal row.
            verified.sourceBlobId == bound.target.parent &&
                verified.byteSha256 == bound.sha256 &&
                verified.byteCount == bound.extent &&
                SourceFiles.sealMetadataHash(verified.metadata) == expected
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: java.io.IOException) {
            false
        }
    }

    private fun admittedHash(value: String?): String? = value?.takeIf { runCatching { requireSha256(it) }.isSuccess }

    private fun probe(file: InventoryObject, count: Long?, hash: String?, reason: InventoryReason, checkpoint: () -> Unit) =
        result(file, files.probe(file, count, hash, checkpoint), InventoryClassification.RETAINED, reason)

    private fun result(file: InventoryObject, probe: Probe, classification: InventoryClassification, reason: InventoryReason) =
        when (probe) {
            Probe.MATCH -> observation(file.namespace, classification, reason, file.id, leafRole(file))
            Probe.MISSING -> observation(file.namespace, InventoryClassification.MISSING_OR_MISMATCH, InventoryReason.MISSING, file.id, leafRole(file))
            Probe.MISMATCH -> observation(file.namespace, InventoryClassification.MISSING_OR_MISMATCH, InventoryReason.BYTE_MISMATCH, file.id, leafRole(file))
            Probe.BLOCKED -> observation(file.namespace, InventoryClassification.BLOCKED, InventoryReason.ENTRY_UNAVAILABLE, file.id, leafRole(file))
            Probe.OVER_BUDGET -> observation(file.namespace, InventoryClassification.BLOCKED, InventoryReason.BYTE_BUDGET, file.id, leafRole(file))
        }

    private fun leafRole(file: InventoryObject): InventoryLeafRole? = when (file.leaf) {
        InventoryLeaf.ORIGINAL_PART, InventoryLeaf.DERIVED_PART -> InventoryLeafRole.PAYLOAD
        InventoryLeaf.SOURCE_SEAL, InventoryLeaf.DERIVED_SEAL -> InventoryLeafRole.SEAL
        else -> null
    }

    private fun unexplained(file: InventoryObject) =
        observation(file.namespace, InventoryClassification.UNEXPLAINED, InventoryReason.NO_EXACT_BINDING, file.id, leafRole(file))

    private fun badMetadata(namespace: InventoryNamespace, id: String?, role: InventoryLeafRole? = null) =
        observation(namespace, InventoryClassification.BLOCKED, InventoryReason.CONFLICTING_METADATA, id, role)

    private fun observation(namespace: InventoryNamespace, classification: InventoryClassification, reason: InventoryReason,
        id: String? = null, role: InventoryLeafRole? = null,
    ) = InventoryObservation(namespace, classification, reason, id, role)

    private companion object {
        val EXCLUDED_JOURNALS = setOf("SHARE_COPY")
        val SEALED_STATES = setOf(FileTransactionState.SEALED, FileTransactionState.MOVED, FileTransactionState.COMMITTED)
        val RETAINED_STATES = setOf(FileTransactionState.QUARANTINED, FileTransactionState.CANCELED, FileTransactionState.FAILED)
    }
}
