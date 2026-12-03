package app.pristinepage.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Storage carrier only. Read it through the bounded, typed ledger, never as file or custody authority. */
@Entity(
    tableName = "IngestStageReclaim",
    foreignKeys = [ForeignKey(
        entity = FileTransactionRow::class,
        parentColumns = ["transactionId"],
        childColumns = ["ingestTransactionId"],
        onDelete = ForeignKey.RESTRICT,
        onUpdate = ForeignKey.RESTRICT,
    )],
    indices = [
        Index(value = ["ingestTransactionId"], unique = true),
        Index(value = ["itemId", "ingestAttempt", "stageRole"], unique = true),
        Index(value = ["documentId", "state"]),
        Index(value = ["state", "reclaimId"]),
    ],
)
internal data class IngestStageReclaimRow(
    @PrimaryKey val reclaimId: String,
    val formatVersion: Long,
    val libraryId: String,
    val activation: Long,
    val storeRootKey: String,
    val ingestTransactionId: String,
    val ingestAttempt: Long,
    val itemId: String,
    val documentId: String,
    val stageRole: String,
    val binding: ByteArray,
    val bindingSha256: String,
    val state: String,
    val generation: Long,
    val reservedAt: Long,
    val movedAt: Long?,
    val movedWitness: ByteArray?,
    val committedAt: Long?,
)
