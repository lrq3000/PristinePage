package app.pristinepage.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.core.library.LibraryScanName
import app.pristinepage.data.journal.*
import app.pristinepage.data.model.*
import java.util.concurrent.Callable

private const val KEY_LOOKUP = """
    ingestTransactionId = :transaction OR (itemId = :item AND ingestAttempt = :attempt) OR reclaimId = :id
"""

private const val HEX_DIGIT = "[0-9a-f]"
private const val UUID_GROUP = "$HEX_DIGIT$HEX_DIGIT$HEX_DIGIT$HEX_DIGIT"
private const val UUID_GLOB = "$UUID_GROUP$UUID_GROUP-$UUID_GROUP-$UUID_GROUP-$UUID_GROUP-$UUID_GROUP$UUID_GROUP$UUID_GROUP"

private const val RECLAIM_KEY_LIMIT = 1024

// An invalid key might alias any requested slot. Return -1 for malformed keys, or the row count capped at one overflow witness.
private const val KEY_COVERAGE = """
    SELECT CASE WHEN coalesce(max(badKey), 0) != 0 THEN -1 ELSE count(*) END FROM (
        SELECT CASE WHEN
            (typeof(reclaimId) = 'text' AND length(CAST(reclaimId AS BLOB)) = 36 AND reclaimId GLOB '$UUID_GLOB')
            AND (typeof(ingestTransactionId) = 'text' AND length(CAST(ingestTransactionId AS BLOB)) = 36 AND ingestTransactionId GLOB '$UUID_GLOB')
            AND (typeof(itemId) = 'text' AND length(CAST(itemId AS BLOB)) = 36 AND itemId GLOB '$UUID_GLOB')
            AND (typeof(ingestAttempt) = 'integer' AND ingestAttempt BETWEEN 1 AND 2147483647)
            THEN 0 ELSE 1 END AS badKey FROM IngestStageReclaim LIMIT $RECLAIM_KEY_LIMIT + 1
    )
"""

// Keep malformed and unknown rows observable. Do not fetch a variable-sized column or use a generated type conversion until the scalar guard succeeds.
private const val ROW_SHAPE = """
    ((typeof(formatVersion) = 'integer' AND formatVersion = 1)
    AND (typeof(reclaimId) = 'text' AND length(CAST(reclaimId AS BLOB)) = 36)
    AND (typeof(libraryId) = 'text' AND length(CAST(libraryId AS BLOB)) = 36)
    AND (typeof(activation) = 'integer' AND activation > 0)
    AND (typeof(storeRootKey) = 'text' AND length(CAST(storeRootKey AS BLOB)) = 64)
    AND (typeof(ingestTransactionId) = 'text' AND length(CAST(ingestTransactionId AS BLOB)) = 36)
    AND (typeof(ingestAttempt) = 'integer' AND ingestAttempt BETWEEN 1 AND 2147483647)
    AND (typeof(itemId) = 'text' AND length(CAST(itemId AS BLOB)) = 36)
    AND (typeof(documentId) = 'text' AND length(CAST(documentId AS BLOB)) = 36)
    AND (typeof(stageRole) = 'text' AND stageRole = 'COMMITTED_INGEST_ORIGINAL_PART')
    AND (typeof(binding) = 'blob' AND length(binding) BETWEEN 1 AND 16384)
    AND (typeof(bindingSha256) = 'text' AND length(CAST(bindingSha256 AS BLOB)) = 64)
    AND (typeof(reservedAt) = 'integer')
    AND (typeof(state) = 'text' AND typeof(generation) = 'integer')
    AND ((state = 'INTENT' AND generation = 1 AND movedAt IS NULL AND movedWitness IS NULL AND committedAt IS NULL)
      OR ((typeof(movedAt) = 'integer' AND typeof(movedWitness) = 'blob' AND length(movedWitness) BETWEEN 1 AND 1024)
        AND ((state = 'MOVED' AND generation = 2 AND committedAt IS NULL)
          OR (state = 'COMMITTED' AND generation = 3 AND typeof(committedAt) = 'integer')))))
"""

@Dao
internal interface IngestStageReclaimDao {
    @Query(KEY_COVERAGE)
    fun keyCoverage(): Int

    // The ITEM prefix also exposes an unsupported role at the same ITEM attempt. LIMIT 2 is sufficient to detect conflicting rows.
    @Query("""SELECT CASE WHEN (typeof(formatVersion) = 'integer' AND formatVersion > 1) THEN 2
        WHEN $ROW_SHAPE THEN 1 ELSE 0 END FROM IngestStageReclaim WHERE ($KEY_LOOKUP) LIMIT 2""")
    fun candidateShapes(transaction: String, item: String, attempt: Long, id: String?): List<Int>

    @Query("""SELECT * FROM IngestStageReclaim WHERE ($KEY_LOOKUP) LIMIT 2""")
    fun candidates(transaction: String, item: String, attempt: Long, id: String?): List<IngestStageReclaimRow>

    @Query("""SELECT j.payload
        FROM FileTransaction AS j JOIN ImportSession AS i ON i.sessionId = j.ownerId
        JOIN ImportSession AS b ON b.sessionId = i.parentSessionId
        WHERE (j.transactionId = :transaction AND j.ownerId = :item AND j.kind = 'INGEST' AND j.state = 'COMMITTED')
        AND (typeof(j.attempt) = 'integer' AND j.attempt = :attempt AND typeof(j.updatedAt) = 'integer' AND j.updatedAt = :updatedAt)
        AND (j.errorCode IS NULL AND j.stagingPath = :stage AND j.finalPath = :final)
        AND (j.sealSha256 = :seal AND j.expectedByteSha256 = :sha AND typeof(j.expectedByteCount) = 'integer' AND j.expectedByteCount = :bytes)
        AND (i.kind = 'ITEM' AND i.state = 'COMMITTED' AND i.errorCode IS NULL AND i.transactionId = :transaction)
        AND (i.documentId = :document AND i.plannedPageId = :page AND i.selectionOrdinal = :ordinal AND typeof(i.selectionOrdinal) = 'integer')
        AND (b.sessionId = :batch AND b.kind = 'BATCH' AND b.state = 'COMMITTED' AND b.documentId = :document AND b.parentSessionId IS NULL)
        AND (typeof(j.payload) = 'blob' AND length(j.payload) = :receiptBytes AND length(j.payload) BETWEEN 1 AND 524288)""")
    fun attributedReceipt(
        transaction: String, item: String, attempt: Long, updatedAt: Long, stage: String, final: String,
        seal: String, sha: String, bytes: Long, document: String, page: String, ordinal: Int, batch: String, receiptBytes: Long,
    ): ByteArray?
}

private const val INSERT_INTENT = """
    INSERT INTO IngestStageReclaim (reclaimId, formatVersion, libraryId, activation, storeRootKey, ingestTransactionId,
        ingestAttempt, itemId, documentId, stageRole, binding, bindingSha256, reservedAt, state, generation)
    SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'INTENT', 1
    WHERE NOT EXISTS (SELECT 1 FROM IngestStageReclaim WHERE ingestTransactionId = ?)
      AND NOT EXISTS (SELECT 1 FROM IngestStageReclaim WHERE itemId = ? AND ingestAttempt = ?)
      AND ($KEY_COVERAGE) BETWEEN 0 AND $RECLAIM_KEY_LIMIT - 1
"""

private const val IMMUTABLE_MATCH = """
    reclaimId = ? AND formatVersion = ? AND libraryId = ? AND activation = ? AND storeRootKey = ?
    AND ingestTransactionId = ? AND ingestAttempt = ? AND itemId = ? AND documentId = ? AND stageRole = ?
    AND binding = ? AND bindingSha256 = ? AND reservedAt = ?
"""

private const val AUTHORIZE_MOVE = """
    UPDATE IngestStageReclaim SET movedAt = ?, movedWitness = ?, state = 'MOVED', generation = 2
    WHERE ($IMMUTABLE_MATCH)
      AND state = 'INTENT' AND generation = 1 AND movedAt IS NULL AND movedWitness IS NULL AND committedAt IS NULL
"""

private const val ACKNOWLEDGE = """
    UPDATE IngestStageReclaim SET committedAt = ?, state = 'COMMITTED', generation = 3
    WHERE ($IMMUTABLE_MATCH)
      AND state = 'MOVED' AND generation = 2 AND movedAt = ? AND movedWitness = ? AND committedAt IS NULL
"""

/** Unwired metadata primitives. An observed row or an affected-row count provides no live ownership or durable commit attestation. */
internal class RoomIngestStageReclaim(private val database: PristineDatabase) {
    private val dao = database.ingestStageReclaims()

    data class Keys(val transaction: String, val item: String, val attempt: Long) {
        init {
            requireOpaqueId(transaction); requireOpaqueId(item)
            require(attempt in 1..Int.MAX_VALUE.toLong())
        }
    }

    sealed interface Status {
        data object Clear : Status
        data object Unavailable : Status
        data object Conflict : Status
        data object Unsupported : Status
        data class Observed(val id: String, val phase: ReclaimPhase) : Status {
            val durableAcknowledgmentUnconfirmed: Boolean get() = phase == ReclaimPhase.COMMITTED
        }
    }

    sealed interface Lookup {
        data object Clear : Lookup
        data object Unavailable : Lookup
        data object Conflict : Lookup
        data object Unsupported : Lookup
        data class Found(val record: ReclaimRecord) : Lookup
    }

    /** A future caller must first satisfy existing-only graph and marker admission. Clear covers only the queried keys, not inverse ownership of the namespace. */
    fun status(keys: Keys): Status =
        when (val result = read(keys)) {
            Lookup.Clear -> Status.Clear
            Lookup.Unavailable -> Status.Unavailable
            Lookup.Conflict -> Status.Conflict
            Lookup.Unsupported -> Status.Unsupported
            is Lookup.Found -> Status.Observed(result.record.binding.id, result.record.phase)
        }

    /** Exact typed lookup for stale-proof checks and separate readback. Only status may cross the diagnostics boundary. */
    fun read(keys: Keys, recordId: String? = null): Lookup {
        recordId?.let(::requireOpaqueId)
        if (!database.isOpen) return Lookup.Unavailable
        return transaction { lookup(keys, recordId) }
    }

    /** A construction caller must look up both spent keys before allocating a new record ID. The write repeats the lookups in its transaction. */
    fun reserve(binding: IngestStageReclaimBinding): Boolean = transaction {
        val keys = binding.keys()
        if (lookup(keys, binding.id) != Lookup.Clear || !receiptMatches(binding)) return@transaction false
        sql.statement(INSERT_INTENT, binding.sqlValues() + listOf(keys.transaction, keys.item, keys.attempt)) {
            executeInsert() != -1L
        }
    }

    fun markMoved(expected: ReclaimRecord.Intent, movedAt: Long, witness: ReclaimMoveWitness): Boolean = transaction {
        val binding = expected.binding
        witness.requireFor(binding)
        if (lookup(binding.keys(), binding.id) != Lookup.Found(expected)) return@transaction false
        val values = listOf(movedAt, IngestStageReclaimCodec.encodeMove(witness)) + binding.sqlValues()
        sql.statement(AUTHORIZE_MOVE, values) { checkedChange(executeUpdateDelete()) }
    }

    fun acknowledge(expected: ReclaimRecord.Moved, committedAt: Long): Boolean = transaction {
        val binding = expected.binding
        if (lookup(binding.keys(), binding.id) != Lookup.Found(expected)) return@transaction false
        val values = listOf(committedAt) + binding.sqlValues() + listOf(expected.movedAt, IngestStageReclaimCodec.encodeMove(expected.witness))
        sql.statement(ACKNOWLEDGE, values) { checkedChange(executeUpdateDelete()) }
    }

    private fun lookup(keys: Keys, id: String? = null): Lookup {
        // Existing records at capacity must remain readable and able to advance. Only admission of a new row needs a free slot.
        if (dao.keyCoverage() !in 0..RECLAIM_KEY_LIMIT) return Lookup.Conflict
        val shapes = dao.candidateShapes(keys.transaction, keys.item, keys.attempt, id)
        if (shapes.isEmpty()) return Lookup.Clear
        when (shapes.singleOrNull()) {
            1 -> Unit
            2 -> return Lookup.Unsupported
            else -> return Lookup.Conflict
        }
        val row = dao.candidates(keys.transaction, keys.item, keys.attempt, id).singleOrNull() ?: return Lookup.Conflict
        val record = try {
            row.typed()
        } catch (_: IllegalArgumentException) {
            return Lookup.Conflict
        }
        val binding = record.binding
        if (binding.keys() != keys || (id != null && id != binding.id) || !receiptMatches(binding)) return Lookup.Conflict
        return Lookup.Found(record)
    }

    private fun receiptMatches(binding: IngestStageReclaimBinding): Boolean {
        val ingest = binding.ingest
        val ordinal = ingest.batch.items.indexOfFirst { it.itemId == ingest.itemId }
        val payload = binding.files.stage.content
        val actual = dao.attributedReceipt(
            ingest.transactionId, ingest.itemId, ingest.attempt, ingest.updatedAt, binding.stageLocator, binding.finalLocator,
            binding.receipt.outerSeal.sha256, payload.sha256, payload.bytes, ingest.documentId,
            ingest.batch.items[ordinal].pageId, ordinal, ingest.batch.id, binding.receipt.commit.bytes,
        ) ?: return false
        val receipt = binding.receipt
        if (!receipt.commit.matches(actual)) return false
        val expected = IngestJournalIntent(
            TransactionId(ingest.transactionId), ImportSessionId(ingest.itemId), DocumentId(ingest.documentId),
            PageId(ingest.batch.items[ordinal].pageId), SourceBlobId(binding.catalog.blobId), SourceId(binding.catalog.sourceId),
            JobId(binding.producer.jobId), ingest.attempt,
        )
        return try {
            val commit = IngestJournalCodec.decodeCommit(actual, expected)
            val day = commit.seal.captureDate?.let { CaptureDayEvidence.Checked(it.epochDay) } ?: CaptureDayEvidence.Legacy
            val filename = commit.libraryFilename
            val name = receipt.name
            val namesMatch = if (filename != null && name != null) {
                name.filename.matches(filename.toByteArray(Charsets.UTF_8)) &&
                    name.comparisonKey.matches(LibraryScanName.comparisonKey(filename).toByteArray(Charsets.UTF_8))
            } else filename == null && name == null
            commit.schemaVersion.toLong() == receipt.version && commit.documentRevision == ingest.receiptRevision &&
                commit.seal.byteCount == payload.bytes && commit.seal.sourceByteHash == payload.sha256 &&
                day == receipt.captureDay && namesMatch &&
                receipt.innerSeal.matches(IngestJournalCodec.encodeSeal(commit.seal)) &&
                binding.producer.input.matches(IngestJournalCodec.encodeIntent(expected))
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun EvidenceDigest.matches(value: ByteArray): Boolean =
        value.size.toLong() == bytes && IngestStageReclaimCodec.digest(value) == sha256

    private val sql get() = database.openHelper.writableDatabase
    private fun <T> transaction(action: () -> T): T = database.runInTransaction(Callable(action))

    private fun checkedChange(rows: Int): Boolean {
        check(rows in 0..1)
        return rows == 1
    }

    private fun IngestStageReclaimBinding.keys() = Keys(ingest.transactionId, ingest.itemId, ingest.attempt)

    private fun IngestStageReclaimBinding.sqlValues(): List<Any> {
        val bytes = IngestStageReclaimCodec.encode(this)
        return listOf(id, RECLAIM_FORMAT, issuer.pair.libraryId, issuer.activation, issuer.storeRootKey, ingest.transactionId,
            ingest.attempt, ingest.itemId, ingest.documentId, RECLAIM_ROLE, bytes, IngestStageReclaimCodec.digest(bytes), reservedAt)
    }

    private fun IngestStageReclaimRow.typed(): ReclaimRecord {
        require(formatVersion == RECLAIM_FORMAT && stageRole == RECLAIM_ROLE)
        require(IngestStageReclaimCodec.digest(binding) == bindingSha256)
        val decoded = IngestStageReclaimCodec.decode(binding)
        require(decoded.id == reclaimId && decoded.issuer.pair.libraryId == libraryId && decoded.issuer.activation == activation &&
            decoded.issuer.storeRootKey == storeRootKey && decoded.ingest.transactionId == ingestTransactionId &&
            decoded.ingest.attempt == ingestAttempt && decoded.ingest.itemId == itemId && decoded.ingest.documentId == documentId &&
            decoded.reservedAt == reservedAt)
        val phase = ReclaimPhase.valueOf(state)
        require(phase.generation == generation)
        return when (phase) {
            ReclaimPhase.INTENT -> {
                require(movedAt == null && movedWitness == null && committedAt == null)
                ReclaimRecord.Intent(decoded)
            }
            ReclaimPhase.MOVED -> {
                require(committedAt == null)
                ReclaimRecord.Moved(decoded, requireNotNull(movedAt), IngestStageReclaimCodec.decodeMove(requireNotNull(movedWitness)))
            }
            ReclaimPhase.COMMITTED -> ReclaimRecord.Committed(decoded, requireNotNull(movedAt),
                IngestStageReclaimCodec.decodeMove(requireNotNull(movedWitness)), requireNotNull(committedAt))
        }
    }
}

private inline fun <T> SupportSQLiteDatabase.statement(
    sql: String, values: List<Any>, block: androidx.sqlite.db.SupportSQLiteStatement.() -> T,
): T = compileStatement(sql).use { prepared ->
    values.forEachIndexed { index, value ->
        when (value) {
            is String -> prepared.bindString(index + 1, value)
            is Long -> prepared.bindLong(index + 1, value)
            is ByteArray -> prepared.bindBlob(index + 1, value)
            else -> error("Invalid reclaim SQL argument")
        }
    }
    prepared.block()
}
