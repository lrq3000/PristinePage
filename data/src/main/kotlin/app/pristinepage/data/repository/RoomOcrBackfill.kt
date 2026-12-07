package app.pristinepage.data.repository

import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import java.util.Collections
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Discover durable work independently of save callbacks. The same database guards discovery, enqueue, and the ID-only hints; none of these grants an attempt. */
internal class RoomOcrBackfill(
    database: PristineDatabase,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val metadata = RoomMetadataAccess(database)
    private val editable = RoomEditablePages(metadata, database.catalog(), dispatcher)
    private val work = database.ocrPageWork()
    private val current = RoomOcrCurrentWork(database)
    private val queue = RoomOcrQueue(database, dispatcher)
    private val reviews = database.pageOrientationReviews()

    data class Target(val page: PageId, val job: JobId)
    /** nextAfter is an internal scan position, not a result; it may name a locator rejected after decoding its visibility receipt. Do not display or navigate to it. */
    data class Batch(val targets: List<Target>, val nextAfter: PageId?)

    /** A null configuration suppresses new writes, not discovery of still-current jobs. Non-null settings must come from the caller's verified local runtime/pack registry. */
    suspend fun reconcile(configuration: OcrConfiguration?, after: PageId?, limit: Int): Batch = withContext(dispatcher) {
        require(limit in 1..50 && (configuration == null || configuration.languagePacks != null))
        val candidates = work.scanSavedPages(after?.value, limit)
        val targets = candidates.mapNotNull { row ->
            coroutineContext.ensureActive()
            targetFor(DocumentId(row.documentId), PageId(row.pageId), configuration)
        }
        coroutineContext.ensureActive()
        // Carry the scan position even if this batch found only terminal or rejected pages.
        Batch(Collections.unmodifiableList(targets), if (candidates.size == limit) PageId(candidates.last().pageId) else null)
    }

    /** Targeted save notification: no library scan or attempt admission. Startup still scans for missed saves. */
    suspend fun reconcilePage(document: DocumentId, page: PageId, configuration: OcrConfiguration?): Target? = withContext(dispatcher) {
        require(configuration == null || configuration.languagePacks != null)
        coroutineContext.ensureActive()
        val target = targetFor(document, page, configuration)
        coroutineContext.ensureActive()
        target
    }

    private suspend fun targetFor(document: DocumentId, page: PageId, configuration: OcrConfiguration?): Target? = try {
        // The page-level marker is authoritative over any job state. A color/light edit leaves the orientation
        // signature unchanged and stays blocked; a rotation/crop/other geometry proof clears it and allows a new
        // generation. This check is inside the discovery path, so a later startup scan cannot bypass it.
        val marker = reviews.read(page.value)
        if (marker != null) {
            val saved = editable.load(document, page)
            if (orientationSignature(saved.recipe) == marker.orientationSignature) return null
            reviews.clear(page.value)
        }
        val existing = liveWork(document, page)
        when {
            existing != null -> existing.target()
            configuration == null -> null
            else -> {
                val saved = editable.load(document, page)
                queue.enqueue(saved, configuration, rerun = false)
                liveWork(document, page)?.target()
            }
        }
    } catch (failure: RepositoryFailure) {
        // A missing, invalid or unsupported page is not a target. Storage failures remain distinguishable from a successful no-op.
        if (failure.error.code !in SKIP_PAGE) throw failure
        null
    }

    private fun liveWork(document: DocumentId, page: PageId): RoomOcrCurrentWork.Current? = metadata.transaction {
        val saved = current.readStoredInTransaction(page) ?: return@transaction null
        if (saved.intent.documentId != document || !current.isSavedInputInTransaction(saved.intent)) return@transaction null
        if (saved.job.state in DISCOVERABLE &&
            (!RoomOcrAttempts.hasConsistentStoredState(saved.job) || !work.hasExactJobPin(saved.job.jobId, saved.intent.sourceId.value))
        ) {
            throw RepositoryFailure(OperationError(OperationErrorCode.INTEGRITY_FAILED, false, "ocr_backfill_job_invalid", page.value))
        }
        saved
    }

    private fun RoomOcrCurrentWork.Current.target(): Target? =
        if (job.state in DISCOVERABLE) Target(PageId(intent.input.pageId), JobId(job.jobId)) else null

    private companion object {
        val DISCOVERABLE = setOf("PENDING", "ADMITTED", "RUNNING")
        val SKIP_PAGE = setOf(OperationErrorCode.SOURCE_UNAVAILABLE, OperationErrorCode.REVISION_CONFLICT,
            OperationErrorCode.UNSUPPORTED_VERSION, OperationErrorCode.PROVIDER_UNAVAILABLE, OperationErrorCode.INTEGRITY_FAILED)
    }
}
