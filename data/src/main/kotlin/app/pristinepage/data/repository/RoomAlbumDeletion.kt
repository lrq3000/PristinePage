package app.pristinepage.data.repository

import app.pristinepage.core.ocr.OcrError
import app.pristinepage.data.db.AlbumDeletionFact
import app.pristinepage.data.db.AlbumDeletionQueries
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** Each instance is private to one Default store graph. An unspent review never survives graph recreation. A spent review is reconstructed only from its committed Room receipt. */
internal class RoomAlbumDeletion(
    private val metadata: RoomMetadataAccess,
    private val sql: AlbumDeletionQueries,
    private val ocrJobs: RoomOcrJobReader,
    private val activation: LibraryActivation,
    private val elapsed: () -> Long,
) {
    private data class Inventory(
        val revision: Long, val title: String, val pageCount: Int, val footprint: DocumentDeletionFootprint,
        val facts: List<AlbumDeletionFact>,
    )
    private data class Offer(val album: DocumentId, val issued: Long, val inventory: Inventory, val intent: ByteArray)
    private data class OcrOwner(val page: String, val state: String, val generation: Long, val digest: String, val extent: Int,
        val refused: Boolean = false)

    // All accesses are serialized by the Room writer transaction; the insert-only Confirmation PK is the durable one-time spend.
    private val offers = LinkedHashMap<ConfirmationId, Offer>()

    fun prepare(album: DocumentId, expected: Long, now: Long, checkpoint: () -> Unit): DocumentDeletionReview {
        val reviewed = metadata.transaction {
            checkpoint()
            val live = inspect(album, now)
            if (live.revision != expected) fail(OperationErrorCode.REVISION_CONFLICT, "album_delete_changed", album)
            live
        }
        val issued = elapsed()
        val id = ConfirmationId(UUID.randomUUID().toString())
        val intent = encode(album, id, reviewed)
        metadata.transaction {
            val registered = elapsed()
            if (registered - issued !in 0 until REVIEW_MILLIS) fail(OperationErrorCode.SESSION_EXPIRED, "album_delete_review_invalid", album)
            offers.entries.removeAll { !valid(it.value, registered) || sql.wasIssued(it.key.value) }
            if (offers.size >= 8) fail(OperationErrorCode.RESOURCE_LIMIT, "album_delete_reviews_full", album)
            check(!sql.wasIssued(id.value))
            checkpoint()
            offers[id] = Offer(album, issued, reviewed, intent)
        }
        return DocumentDeletionReview(id, album, reviewed.revision, reviewed.title, reviewed.pageCount, reviewed.footprint)
    }

    fun cancel(id: ConfirmationId) {
        metadata.transaction { offers.remove(id) }
    }

    fun delete(album: DocumentId, expected: Long, id: ConfirmationId, clock: () -> Long, checkpoint: () -> Unit): DocumentMutationResult =
        metadata.transaction {
            checkpoint()
            val offer = offers[id]
            if (offer == null || offer.album != album || offer.inventory.revision != expected ||
                !valid(offer, elapsed()) || sql.wasIssued(id.value)) {
                fail(OperationErrorCode.SESSION_EXPIRED, "album_delete_review_invalid", album)
            }
            val now = clock()
            val live = inspect(album, now)
            if (live != offer.inventory) return@transaction DocumentMutationResult.Conflict(live.revision)
            if (live.footprint.blocked) fail(OperationErrorCode.REVISION_CONFLICT, "album_delete_work_unresolved", album)
            val next = Math.addExact(expected, 1)
            val age = elapsed() - offer.issued
            if (age !in 0 until REVIEW_MILLIS) fail(OperationErrorCode.SESSION_EXPIRED, "album_delete_review_invalid", album)
            checkpoint()
            sql.recordConsumed(id.value, album.value, expected, live.pageCount, Math.addExact(now, REVIEW_MILLIS - age), now, offer.intent)
            check(sql.tombstone(album.value, expected, next, now))
            for (undo in live.facts.filter { it.kind == "UNDO" && it.binding == "AVAILABLE" }) {
                check(sql.closeUndo(album.value, undo.id))
            }
            val stored = checkNotNull(sql.receipt(album.value, id.value))
            check(stored.revision == expected && stored.pageCount == live.pageCount && stored.title == live.title && stored.intent.contentEquals(offer.intent))
            checkpoint()
            DocumentMutationResult.Applied(next, live.facts.filter { it.kind == "PAGE" && it.binding.endsWith("/ACTIVE") }.map { PageId(it.id) }, null)
        }

    fun read(album: DocumentId, id: ConfirmationId?): DocumentDeletionReceipt? {
        val record = metadata.transaction { sql.receipt(album.value, id?.value) } ?: return null
        val body = record.intent.copyOfRange(32, record.intent.size)
        require(MessageDigest.isEqual(record.intent.copyOf(32), digest(body)))
        return DataInputStream(ByteArrayInputStream(body)).use { input ->
            require(input.readUTF() == RECEIPT_TAG && input.readUTF() == album.value && input.readUTF() == record.id)
            requireOpaqueId(record.id)
            val receiptActivation = LibraryActivation(input.readUTF(), input.readLong())
            if (receiptActivation != activation) return null
            val priorRevision = input.readLong()
            val footprint = DocumentDeletionFootprint(input.readInt(), input.readInt(), input.readInt(), input.readInt(),
                input.readBoolean(), input.readBoolean(), false)
            require(priorRevision == record.revision && priorRevision in 1 until Long.MAX_VALUE)
            require(listOf(footprint.privateExports, footprint.frozenExports, footprint.activeShares, footprint.unresolvedWork).all { it in 0..2048 })
            require(input.readUTF() == record.title && input.readInt() == record.pageCount)
            val factCount = input.readInt()
            require(factCount in 0..2048)
            repeat(factCount) {
                require(input.readUTF().length in 1..16)
                requireOpaqueId(input.readUTF())
                require(input.readUTF().length in 1..192)
            }
            val retirementCount = input.readInt()
            require(retirementCount in 0..factCount)
            repeat(retirementCount) { requireOpaqueId(input.readUTF()) }
            require(input.read() == -1)
            DocumentDeletionReceipt(priorRevision + 1, footprint)
        }
    }

    private fun inspect(album: DocumentId, now: Long): Inventory {
        require(now >= 0)
        val q = metadata.queries
        val bounds = q as DocumentReadQueries
        if (metadata.isHiddenAtelierDraft(album.value) || bounds.documentReadIsBounded(album.value) != true) {
            fail(OperationErrorCode.SOURCE_UNAVAILABLE, "document_unavailable", album)
        }
        val doc = requireNotNull(q.document(album.value))
        if (doc.lifecycle != "ACTIVE" || doc.deletedAt != null) fail(OperationErrorCode.SOURCE_UNAVAILABLE, "document_unavailable", album)
        require(doc.documentRevision in 1 until Long.MAX_VALUE)
        requireStoredAlbumTitle(doc.title)
        require(bounds.activePageCount(album.value) in 0L..100L && bounds.activePagesReadIsBounded(album.value))
        val pages = q.activePages(album.value)
        require(pages.size <= 100 && pages.map { it.ordinal } == pages.indices.toList())
        val facts = sql.facts(album.value)
        facts.forEach { requireOpaqueId(it.id) }
        val groups = facts.groupBy { it.kind }
        val pageFacts = groups["PAGE"].orEmpty()
        require(pageFacts.filter { it.binding.endsWith("/ACTIVE") }.map { it.id }.toSet() == pages.map { it.pageId }.toSet())
        require(pageFacts.all {
            val fields = it.binding.split('/')
            fields.size == 3 && SourceId(fields[0]).value == fields[0] &&
                (fields[1].toLongOrNull() ?: 0) > 0 && fields[2] in setOf("ACTIVE", "REMOVED")
        })
        if (sql.hasRetainedAppend(album.value)) fail(OperationErrorCode.REVISION_CONFLICT, "album_delete_retained_append", album)
        if (sql.isShared(album.value)) fail(OperationErrorCode.REVISION_CONFLICT, "album_delete_shared_source", album)
        if (sql.hasUncoveredOwner(album.value)) fail(OperationErrorCode.INTEGRITY_FAILED, "album_delete_uncovered_owner", album)

        fun count(kind: String, matches: (String) -> Boolean) = groups[kind].orEmpty().count { matches(it.binding) }
        val historicalOcr = groups["OCR_JOB"].orEmpty().associate { it.id to authenticateOcrJob(album, it) }
        val currentOcr = groups["OCR"].orEmpty().mapNotNull { fact ->
            val id = fact.binding.substringBefore('/')
            val job = historicalOcr[id]
            if (job != null && job.page == fact.id && fact.binding == "$id/${job.generation}/${job.digest}/${job.extent}") {
                fact.id to job
            } else null
        }.toMap()
        val exports = count("ARTIFACT") { it == "READY" } + count("TEXT_EXPORT") { it == "COMMITTED" }
        val frozen = count("SNAPSHOT") { it in FROZEN }
        val shares = count("SHARE") { it.substringBefore('/') == "ACTIVE" && (it.substringAfter('/').toLongOrNull() ?: 0) > now }
        val unsettled = count("IMPORT") { it !in SETTLED } + count("INGEST") { it !in SETTLED } +
            count("DRAFT") { it !in setOf("COMMITTED", "ABANDONED") }
        val unknown = groups["OCR"].orEmpty().size - currentOcr.size +
            count("OCR_PRODUCER") {
                // An explicit orientation refusal is terminal work by design, not an unknown producer that must block
                // album deletion until it somehow succeeds.
                val owner = historicalOcr[it.substringBefore('/')]
                owner == null || (owner.state != "SUCCEEDED" && !owner.refused) || it.substringAfter('/') != "1"
            } +
            count("EXPORT_JOB") { it.substringBefore('/') !in EXPORT_JOBS || it.substringAfter('/') !in JOB_STATES } +
            count("JOB_PIN") { it.substringAfter('/') !in JOB_STATES } + count("SNAPSHOT") { it !in SNAPSHOT_STATES } +
            count("UNDO") { it !in setOf("AVAILABLE", "APPLIED", "EXPIRED") } +
            count("SHARE") { it.substringBefore('/') !in setOf("ACTIVE", "REVOKED", "EXPIRED") || (it.substringAfter('/').toLongOrNull() ?: -1) < 0 } +
            count("PUBLICATION") { it !in UNRESOLVED_PUBLICATION && it !in TERMINAL_PUBLICATION } +
            count("TEXT_EXPORT") { it !in JOURNAL_STATES } +
            // The full receipt binding is retained for comparison; an OCR journal owner can itself contain a slash.
            groups["JOURNAL"].orEmpty().count { it.journalState !in JOURNAL_STATES } +
            groups["UNKNOWN_JOURNAL"].orEmpty().size + groups["ASSET_PIN"].orEmpty().size
        val runningOcr = historicalOcr.values.count { it.state == "RUNNING" }
        // A newer authenticated pointer on the same page excludes the old job from the guarded publisher, even while its recorded lease survives.
        val blockingOcr = historicalOcr.values.count {
            it.state == "RUNNING" && (currentOcr[it.page]?.generation ?: 0) <= it.generation
        }
        val queuedOcr = historicalOcr.values.count { it.state == "PENDING" || it.state == "ADMITTED" }
        val outgoing = count("PUBLICATION") { it in UNRESOLVED_PUBLICATION } + count("TEXT_EXPORT") { it !in SETTLED }
        // A tombstone removes admission only. Keep even apparently unowned page records: polymorphic and serialized foreign owners do not have a complete inverse index.
        val footprint = DocumentDeletionFootprint(exports, frozen, shares, unsettled + unknown + runningOcr + queuedOcr + outgoing,
            groups["BLOB"].orEmpty().isNotEmpty(), pageFacts.isNotEmpty(), unsettled + unknown + blockingOcr > 0)
        return Inventory(doc.documentRevision, doc.title, pages.size, footprint, facts)
    }

    private fun authenticateOcrJob(album: DocumentId, fact: AlbumDeletionFact): OcrOwner {
        val parts = fact.binding.split('/')
        require(parts.size == 6)
        val (page, source, state, digest) = parts
        val generation = parts[4].toLong()
        val extent = parts[5].toInt()
        require(generation > 0 && generation.toString() == parts[4] && extent in 1..3532)
        val (intent, job) = ocrJobs.recoverInTransaction(JobId(fact.id), PageId(page), generation, digest, extent)
        require(intent.documentId == album && intent.sourceId.value == source &&
            job.state == state && job.canonicalInputSha256 == digest && RoomOcrAttempts.hasConsistentStoredState(job) &&
            sql.hasOcrInput(album.value, page, source, intent.input.recipeRevision, intent.recipeSha256, intent.input.sourcePixelSha256))
        return OcrOwner(page, state, generation, digest, extent,
            refused = job.state == "CANCELED" && job.errorCode == OcrError.ORIENTATION_UNRESOLVED.name)
    }

    private fun encode(album: DocumentId, id: ConfirmationId, inventory: Inventory): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { output ->
            output.writeUTF(RECEIPT_TAG)
            output.writeUTF(album.value)
            output.writeUTF(id.value)
            output.writeUTF(activation.libraryId)
            output.writeLong(activation.number)
            output.writeLong(inventory.revision)
            val footprint = inventory.footprint
            output.writeInt(footprint.privateExports)
            output.writeInt(footprint.frozenExports)
            output.writeInt(footprint.activeShares)
            output.writeInt(footprint.unresolvedWork)
            output.writeBoolean(footprint.originalsRetained)
            output.writeBoolean(footprint.replayMetadataRetained)
            output.writeUTF(inventory.title)
            output.writeInt(inventory.pageCount)
            output.writeInt(inventory.facts.size)
            for (fact in inventory.facts) {
                output.writeUTF(fact.kind)
                output.writeUTF(fact.id)
                output.writeUTF(fact.binding)
            }
            // Preserve the v1 receipt field for reading older records. This command never retires pages.
            output.writeInt(0)
        }
        require(bytes.size() <= 524288 - 32)
    }.toByteArray().let { digest(it) + it }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun valid(offer: Offer, now: Long) = now - offer.issued in 0 until REVIEW_MILLIS

    private fun fail(code: OperationErrorCode, reason: String, album: DocumentId): Nothing =
        throw RepositoryFailure(OperationError(code, false, reason, album.value))

    private companion object {
        const val RECEIPT_TAG = "pristinepage-delete-album-v1"
        const val REVIEW_MILLIS = 120_000L
        val SETTLED = setOf("COMMITTED", "CANCELED", "FAILED", "QUARANTINED")
        val JOURNAL_STATES = SETTLED + setOf("INTENT", "COPYING", "SEALED", "MOVED", "RETRYABLE")
        val FROZEN = setOf("FROZEN", "RENDERING", "ASSEMBLING")
        val SNAPSHOT_STATES = FROZEN + setOf("PRIVATE_READY", "FAILED", "CANCELED", "EXPIRED")
        val LIVE_JOBS = setOf("PENDING", "ADMITTED", "RUNNING", "CHECKPOINTED", "RETRYABLE", "WAITING_RESOURCE", "INTERRUPTED")
        val JOB_STATES = LIVE_JOBS + setOf("SUCCEEDED", "FAILED", "CANCELED")
        val EXPORT_JOBS = setOf("PAGE_RENDER", "EXPORT_ASSEMBLY", "ALBUM_ARTIFACT")
        val UNRESOLVED_PUBLICATION = setOf("WAITING_DESTINATION", "WRITING", "COPYING", "PARTIAL_EXTERNAL", "NEEDS_VERIFICATION")
        val TERMINAL_PUBLICATION = setOf("OUTPUT_COMPLETED", "READBACK_VERIFIED", "CANCELED", "PERMISSION_LOST", "DESTINATION_REFUSED", "FAILED")
    }
}
