package app.pristinepage.data.library

import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrText
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SourceId

/** Detached Selected OCR results. They convey no work or export authority. */
object SelectedLibraryOcr {
    data class Hit(val document: DocumentId, val page: PageId, val source: SourceId, val recipeRevision: Long, val producingJob: JobId)
    class Match internal constructor(val hit: Hit, val albumTitle: String, val pageNumber: Int)
    class Page internal constructor(val matches: List<Match>, val nextAfter: PageId?)
    class Text internal constructor(val text: OcrText, val configuration: OcrConfiguration, val previousGeneration: Boolean)

    /** The working Room port stays inside data; only the individual verified read results cross modules. */
    internal interface Catalog {
        suspend fun find(query: String, after: PageId?, limit: Int): Page
        suspend fun open(hit: Hit): DocumentOverview?
        suspend fun readText(document: DocumentId, page: PageId, expectedRevision: Long): Text?
    }
}
