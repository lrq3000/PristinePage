package app.pristinepage.data.library

import app.pristinepage.data.db.JobRow
import app.pristinepage.data.db.OcrPageWorkRow
import app.pristinepage.data.db.PageRow
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.PageId
import app.pristinepage.data.repository.OcrJobInput
import app.pristinepage.data.repository.RoomOcrAttempts
import app.pristinepage.data.repository.RoomOcrCurrentWork
import app.pristinepage.data.repository.RoomOcrJobReader
import app.pristinepage.data.repository.RoomOcrResults
import java.io.IOException

/** Read and preserve the live jobs bound to an OCR replacement. All reads use the caller's existing transaction. */
internal class RoomDefaultImportOcrOwners(private val database: PristineDatabase) {
    data class Owner(val job: JobRow, val intent: OcrJobInput, val pinned: Boolean)
    data class Observed(val pointer: OcrPageWorkRow, val owners: List<Owner>)

    private val work = database.ocrPageWork()
    private val jobs = RoomOcrJobReader(database)
    private val current = RoomOcrCurrentWork(database)

    fun eligibleInFlight(page: PageRow): Boolean {
        val seen = current.readStoredInTransaction(PageId(page.pageId)) ?: return false
        return seen.job.state in IN_FLIGHT && current.isSavedInputInTransaction(seen.intent)
    }

    fun observe(page: PageRow): Observed? {
        val id = PageId(page.pageId)
        val seen = current.readStoredInTransaction(id) ?: return null
        val owner = bindOwner(page, seen.job, seen.intent)
        val previousResult = seen.resultJobId
        val producer = if (previousResult == null || previousResult.value == seen.job.jobId) null else {
            val (intent, job) = jobs.readProducerInTransaction(previousResult, id) ?: unverified()
            if (intent.generation >= seen.intent.generation) unverified()
            bindOwner(page, job, intent)
        }
        if (previousResult != null && (seen.projectionVersion != RoomOcrResults.PROJECTION_VERSION ||
                producer == null && seen.job.state != "SUCCEEDED")
        ) unverified()
        val pointer = OcrPageWorkRow(page.pageId, seen.job.jobId, seen.intent.generation, seen.intent.digest,
            seen.job.input.size, previousResult?.value, seen.projectionVersion)
        return Observed(pointer, listOfNotNull(owner, producer))
    }

    private fun bindOwner(page: PageRow, job: JobRow, intent: OcrJobInput): Owner {
        val catalog = database.catalog()
        val revision = intent.input.recipeRevision
        if (intent.documentId.value != page.documentId || intent.sourceId.value != page.sourceId ||
            !RoomOcrAttempts.hasConsistentStoredState(job)
        ) unverified()
        if (catalog.sourceReadIsBounded(page.sourceId) != true || catalog.recipeReadIsBounded(page.pageId, revision) != true ||
            catalog.source(page.sourceId)?.pixelSha256 != intent.input.sourcePixelSha256 ||
            catalog.recipe(page.pageId, revision)?.takeIf { it.sourceId == page.sourceId }?.recipeSha256 != intent.recipeSha256
        ) throw IOException("The retained OCR source or recipe changed")
        val pinned = work.hasAnyJobPin(job.jobId)
        if (pinned && !work.hasExactJobPin(job.jobId, page.sourceId) || !pinned && job.state in IN_FLIGHT) unverified()
        return Owner(job, intent, pinned)
    }

    fun requireRetained(owner: Owner) {
        val old = owner.job
        val reopened = jobs.readInTransaction(JobId(old.jobId), owner.intent)
        if (reopened == null || !old.input.contentEquals(reopened.input) || old != reopened.copy(input = old.input) ||
            owner.pinned != work.hasAnyJobPin(old.jobId) ||
            owner.pinned && !work.hasExactJobPin(old.jobId, owner.intent.sourceId.value)
        ) throw IOException("A retained OCR job or pin changed during import")
    }

    private fun unverified(): Nothing = throw IOException("The current private OCR work could not be verified")

    private companion object {
        val IN_FLIGHT = setOf("PENDING", "ADMITTED", "RUNNING")
    }
}
