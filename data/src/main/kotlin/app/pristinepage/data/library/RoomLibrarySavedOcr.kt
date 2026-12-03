package app.pristinepage.data.library

import app.pristinepage.core.ocr.OcrText
import app.pristinepage.data.db.JobRow
import app.pristinepage.data.db.OcrPageWorkRow
import app.pristinepage.data.db.OcrResultRow
import app.pristinepage.data.db.CatalogRoomDatabase
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.OcrJobInput
import app.pristinepage.data.repository.RoomOcrResults
import app.pristinepage.data.repository.RoomOcrSearch

/** Only terminal producing provenance and exact text travel. This type intentionally has no generated text-bearing toString. */
internal class LibrarySavedOcr(
    val producerId: JobId, val intent: OcrJobInput, val text: OcrText,
    val attempt: Long, val createdAt: Long, val updatedAt: Long,
)

/** Restore one saved result. Page/revision/source and the current-store generation remap must already be applied by the enclosing writer. */
internal class RoomLibrarySavedOcr(private val database: CatalogRoomDatabase) {
    fun restoreInTransaction(saved: LibrarySavedOcr) = replaceInTransaction(saved, expected = null)

    /** The expected live pointer was authenticated before writing the new page revision. Preserve both prior jobs and their pins. */
    fun replaceInTransaction(saved: LibrarySavedOcr, expected: OcrPageWorkRow?) {
        check(database.inTransaction())
        val work = database.ocrPageWork()
        val results = database.ocrResults()
        val intent = saved.intent
        val id = PageId(intent.input.pageId)
        val search = RoomOcrSearch(database)
        if (saved.attempt !in 1L..3L || intent.configuration.languagePacks == null || !search.libraryInputMatches(intent)) invalid(id)
        val bounded = work.pointerIsBounded(id.value)
        val savedRevision = results.libraryResultRevision(id.value)
        if (expected == null) {
            if (bounded != null || savedRevision != null) invalid(id)
        } else if (bounded != true || work.pointer(id.value) != expected || intent.generation <= expected.generation ||
            (savedRevision == null) != (expected.resultJobId == null) || (savedRevision != null && savedRevision < 1L)
        ) invalid(id)
        val input = intent.encode()
        val job = saved.producerId.value
        work.insertJob(JobRow(job, OcrJobInput.KIND, intent.key, intent.digest, null, null, input, "SUCCEEDED",
            saved.attempt, null, null, saved.attempt, null, null, saved.createdAt, saved.updatedAt))
        if (expected == null) {
            work.insertPointer(OcrPageWorkRow(id.value, job, intent.generation, intent.digest, input.size, job, RoomOcrResults.PROJECTION_VERSION))
        } else if (work.replaceCurrent(id.value, expected.jobId, expected.generation, expected.inputSha256, expected.inputBytes,
                job, intent.generation, intent.digest, input.size) != 1
        ) invalid(id)
        val result = OcrResultRow.fromRecognition(intent.input, intent.configuration, saved.text)
        if (!results.writeResult(result)) invalid(id)
        if (expected != null && work.publishResult(id.value, job, intent.generation, intent.digest, input.size,
                expected.resultJobId, expected.projectionVersion, RoomOcrResults.PROJECTION_VERSION) != 1
        ) invalid(id)
        verifyInTransaction(saved)
    }

    /** A final receipt readback also needs the admitted FTS input, not just separately preserved verbatim text. */
    fun verifyInTransaction(saved: LibrarySavedOcr) {
        check(database.inTransaction())
        val work = database.ocrPageWork()
        val intent = saved.intent
        val id = PageId(intent.input.pageId)
        val job = saved.producerId.value
        if (work.pointerIsBounded(id.value) != true || work.pointer(id.value) !=
            OcrPageWorkRow(id.value, job, intent.generation, intent.digest, intent.encode().size, job, RoomOcrResults.PROJECTION_VERSION) ||
            !database.ocrResults().matchesResult(OcrResultRow.fromRecognition(intent.input, intent.configuration, saved.text))
        ) invalid(id)
        val reopened = RoomOcrSearch(database).captureForLibraryInTransaction(intent.documentId, id, intent.input.recipeRevision)
            ?: invalid(id)
        if (reopened.producerId != saved.producerId || reopened.intent != intent || reopened.text.value != saved.text.value ||
            reopened.attempt != saved.attempt || reopened.createdAt != saved.createdAt || reopened.updatedAt != saved.updatedAt
        ) invalid(id)
    }

    private fun invalid(page: PageId): Nothing = throw RepositoryFailure(
        OperationError(OperationErrorCode.INTEGRITY_FAILED, false, "library_saved_ocr_invalid", page.value),
    )
}
