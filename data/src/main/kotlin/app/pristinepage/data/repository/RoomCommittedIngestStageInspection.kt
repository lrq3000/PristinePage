package app.pristinepage.data.repository

import app.pristinepage.data.db.DefaultInventoryQueries
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.files.InventoryDirectories
import app.pristinepage.data.files.androidSingleLinkIdentity
import app.pristinepage.data.files.inventoryId
import app.pristinepage.data.model.TransactionId

internal enum class CommittedIngestStageInspection { UNPROVEN, DUPLICATE_REQUIRES_RECLAIM_AUTHORITY }

/** Rebind one known transaction to the current ITEM/BATCH, producer and READY source. The detached result cannot establish historical parentage, reserve a reclaim or authorize a write. */
internal class RoomCommittedIngestStageInspection(
    database: PristineDatabase, private val files: InventoryDirectories,
) {
    private val metadata = RoomMetadataAccess(database)
    private val queries = DefaultInventoryQueries(database.openHelper.readableDatabase)
    private val bindings = InventoryJournalBindings(queries)

    fun inspect(transaction: TransactionId, checkpoint: () -> Unit): CommittedIngestStageInspection {
        checkpoint()
        val before = bind(transaction) ?: return CommittedIngestStageInspection.UNPROVEN
        val binding = before.binding
        if (!binding.authenticatesCommittedSeal(files, checkpoint)) return CommittedIngestStageInspection.UNPROVEN
        val duplicate = files.proveIngestDuplicate(
            transaction.value, binding.target.parent, checkNotNull(binding.extent), checkNotNull(binding.sha256),
            ::androidSingleLinkIdentity, checkpoint,
        ) {
            if (!binding.authenticatesCommittedSeal(files, checkpoint)) return@proveIngestDuplicate false
            checkpoint()
            val current = bind(transaction) ?: return@proveIngestDuplicate false
            current.binding == binding &&
                current.journal.copy(payload = before.journal.payload) == before.journal &&
                checkNotNull(current.journal.payload).contentEquals(checkNotNull(before.journal.payload))
        }
        return if (duplicate) CommittedIngestStageInspection.DUPLICATE_REQUIRES_RECLAIM_AUTHORITY
        else CommittedIngestStageInspection.UNPROVEN
    }

    private data class Bound(val journal: DefaultInventoryQueries.Journal, val binding: InventoryJournalBinding)

    private fun bind(transaction: TransactionId): Bound? = metadata.transaction {
        val row = queries.journal(transaction.value) ?: return@transaction null
        if (row.id != transaction.value || row.kind != "INGEST" || row.state != "COMMITTED" || row.role != null) {
            return@transaction null
        }
        try {
            val binding = bindings.bind(row)
            val current = binding.currentIngest ?: return@transaction null
            if (inventoryId(current.owner.batchId) == null || current.executionAttempt <= 0 ||
                current.leaseGeneration <= 0 || current.source.sourceCount == null) return@transaction null
            Bound(row, binding)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
