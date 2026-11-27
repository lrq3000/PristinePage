package app.pristinepage.data.library

import app.pristinepage.data.db.OcrPageWorkRow
import app.pristinepage.data.db.PageRow
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Album
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Page
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import app.pristinepage.data.model.JobId
import java.io.IOException
import java.util.UUID

/** Bind imported OCR to the exact live predecessor before the candidate catalog is closed. */
internal class DefaultImportOcrReview private constructor(
    val candidate: LibraryCatalogMerge.Candidate, private val observed: Map<String, OcrPageWorkRow?>,
) {
    fun expectedCurrent(plan: LibraryCatalogMerge.Candidate, page: String): OcrPageWorkRow? {
        if (candidate !== plan || page !in observed) throw IOException("The verified library OCR review changed")
        return observed[page]
    }

    companion object {
        fun prepare(baseline: Snapshot, plan: LibraryCatalogMerge.Candidate, checkpoint: () -> Unit,
            isJobOccupied: (String) -> Boolean = { false },
            readCurrent: (PageRow) -> OcrPageWorkRow?,
        ): DefaultImportOcrReview {
            val delta = DefaultImportDelta.derive(baseline, plan, checkpoint)
            val expected = HashMap<String, OcrPageWorkRow?>()
            val rebound = HashMap<String, LibrarySavedOcr>()
            val reserved = plan.catalog.albums.asSequence().flatMap { it.pages }.mapNotNullTo(HashSet()) { it.savedOcr?.producerId?.value }
            fun availableProducer(result: LibrarySavedOcr, generation: Long): JobId {
                val existing = result.producerId
                if (!isJobOccupied(existing.value)) return existing
                for (probe in 0 until 16) {
                    checkpoint()
                    val name = "pristinepage-import-ocr-v1/${existing.value}/${result.intent.digest}/$generation/$probe"
                    val id = UUID.nameUUIDFromBytes(name.encodeToByteArray()).toString()
                    if (id !in reserved && !isJobOccupied(id)) {
                        reserved.add(id)
                        return JobId(id)
                    }
                }
                throw IOException("No distinct private OCR producer is available")
            }
            // New pages have no live OCR predecessor, but a producer absent from the saved projection can still occupy a live Job ID.
            for (page in delta.insertedPages()) {
                checkpoint()
                val result = page.savedOcr ?: continue
                val id = availableProducer(result, result.intent.generation)
                if (id != result.producerId) {
                    rebound[page.row.pageId] = LibrarySavedOcr(id, result.intent, result.text, result.attempt, result.createdAt, result.updatedAt)
                }
            }
            for (patch in delta.patches) for (edit in patch.edits) {
                checkpoint()
                val result = edit.importedOcr ?: continue
                val page = edit.original.pageId
                val prior = readCurrent(edit.original)
                if (page in expected || prior != null && (prior.pageId != page || prior.generation <= 0)) {
                    throw IOException("The current private OCR identity could not be verified")
                }
                expected[page] = prior
                // The current rerun may be newer than the job which produced the saved result.
                if (prior?.generation == Long.MAX_VALUE) throw IOException("The private OCR generation cannot advance")
                val generation = prior?.generation?.plus(1) ?: result.intent.generation
                rebound[page] = LibrarySavedOcr(availableProducer(result, generation), result.intent.copy(generation = generation), result.text,
                    result.attempt, result.createdAt, result.updatedAt)
            }
            if (rebound.isEmpty()) return DefaultImportOcrReview(plan, emptyMap())
            val snapshot = plan.catalog
            val albums = snapshot.albums.map { album ->
                checkpoint()
                Album(album.row, album.pages.map { page ->
                    rebound[page.row.pageId]?.let { Page(page.row, page.filename, page.revisions, it) } ?: page
                }, album.undo)
            }
            val rebased = LibraryCatalogMerge.Candidate(Snapshot(albums, snapshot.sources, snapshot.originals, snapshot.days),
                plan.requiredMatches, plan.incomingBlobByCandidate)
            return DefaultImportOcrReview(rebased, expected)
        }
    }
}
