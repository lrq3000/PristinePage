package app.pristinepage.data.library

import app.pristinepage.data.db.DocumentRow
import app.pristinepage.data.db.PageRow
import app.pristinepage.data.db.RecipeRevisionRow
import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.db.SourceCaptureDayRow
import app.pristinepage.data.db.SourceRow
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Album
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Page
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import java.io.IOException

/** Append-only changes in the live saved projection. A valid closed portable catalog alone need not preserve the existing store. */
internal class DefaultImportDelta private constructor(
    val newRows: Snapshot, val patches: List<AlbumPatch>, val retainedDays: List<SourceCaptureDayRow>,
) {
    data class AlbumPatch(val original: DocumentRow, val target: DocumentRow, val appended: List<Page>,
        val edits: List<PagePatch>, val undo: List<PortableUndoEntry>,
    )
    data class PagePatch(val original: PageRow, val row: PageRow, val revisions: List<RecipeRevisionRow>, val importedOcr: LibrarySavedOcr?)

    fun insertedPages(): Sequence<Page> =
        newRows.albums.asSequence().flatMap { it.pages } + patches.asSequence().flatMap { it.appended }

    fun insertedOcr(): Sequence<LibrarySavedOcr> =
        insertedPages().mapNotNull { it.savedOcr } + patches.asSequence().flatMap { it.edits }.mapNotNull { it.importedOcr }

    /** Without a separately verified replacement, a queued job must keep its exact accepted revision even when the new recipe bytes agree. */
    fun requireQuiescentOcr(isEligibleInFlight: (PageRow) -> Boolean) {
        for (patch in patches) for (edit in patch.edits) {
            if (edit.importedOcr == null && edit.row.currentRecipeRevision != edit.original.currentRecipeRevision && isEligibleInFlight(edit.original)) {
                throw IOException("A matched scan still has pending text recognition")
            }
        }
    }

    companion object {
        fun derive(before: Snapshot, plan: LibraryCatalogMerge.Candidate, checkpoint: () -> Unit): DefaultImportDelta {
            val candidate = plan.catalog
            val priorAlbums = indexed(before.albums) { it.row.documentId }
            val proposed = indexed(candidate.albums) { it.row.documentId }
            if (!proposed.keys.containsAll(priorAlbums.keys)) changed()
            val priorSources = indexed(before.sources, SourceRow::sourceId)
            val priorBlobs = indexed(before.originals, SourceBlobRow::sourceBlobId)
            val priorDays = indexed(before.days, SourceCaptureDayRow::sourceBlobId)
            val sources = indexed(candidate.sources, SourceRow::sourceId)
            val blobs = indexed(candidate.originals, SourceBlobRow::sourceBlobId)
            val days = indexed(candidate.days, SourceCaptureDayRow::sourceBlobId)
            if (priorSources.any { (id, row) -> sources[id] != row } || priorBlobs.any { (id, row) -> blobs[id] != row } ||
                priorDays.any { (id, row) -> days[id] != row } || !blobs.keys.containsAll(days.keys)
            ) changed()

            val matched = plan.requiredMatches.mapTo(HashSet()) { it.destinationBlobId }
            if (!priorBlobs.keys.containsAll(matched)) changed()
            val patches = priorAlbums.mapNotNull { (id, album) ->
                patch(album, proposed.getValue(id), priorSources, matched, checkpoint)
            }
            val newAlbums = candidate.albums.filter { it.row.documentId !in priorAlbums }
            val newSources = candidate.sources.filter { it.sourceId !in priorSources }
            val newBlobs = candidate.originals.filter { it.sourceBlobId !in priorBlobs }
            val newBlobIds = newBlobs.mapTo(HashSet(), SourceBlobRow::sourceBlobId)
            val inserted = newAlbums.flatMap(Album::pages) + patches.flatMap(AlbumPatch::appended)
            if (inserted.mapTo(HashSet()) { it.row.sourceId } != newSources.mapTo(HashSet(), SourceRow::sourceId) ||
                newSources.mapTo(HashSet(), SourceRow::sourceBlobId) != newBlobIds || newBlobIds != plan.incomingBlobByCandidate.keys
            ) changed()
            val retainedDays = candidate.days.filter { it.sourceBlobId in priorBlobs && it.sourceBlobId !in priorDays }
            if (retainedDays.any { it.sourceBlobId !in matched }) changed()
            return DefaultImportDelta(Snapshot(newAlbums, newSources, newBlobs, candidate.days.filter { it.sourceBlobId in newBlobIds }),
                patches, retainedDays)
        }

        private fun patch(before: Album, after: Album, sources: Map<String, SourceRow>, matched: Set<String>,
            checkpoint: () -> Unit,
        ): AlbumPatch? {
            checkpoint()
            val old = before.row
            val next = after.row
            if (next.copy(documentRevision = old.documentRevision, updatedAt = old.updatedAt) != old ||
                next.documentRevision < old.documentRevision || next.updatedAt < old.updatedAt
            ) changed()
            val previous = indexed(before.pages) { it.row.pageId }
            val pages = indexed(after.pages) { it.row.pageId }
            if (!pages.keys.containsAll(previous.keys)) changed()
            var ordinal = before.pages.count { it.row.ordinal != null }
            val appended = after.pages.filter { it.row.pageId !in previous }
            for (page in appended) {
                checkpoint()
                if (page.row.documentId != old.documentId || page.row.ordinal?.let { it != ordinal++ } == true) changed()
            }

            val edits = ArrayList<PagePatch>()
            for ((id, prior) in previous) {
                checkpoint()
                val page = pages.getValue(id)
                if (page.filename != prior.filename || page.row.copy(currentRecipeRevision = prior.row.currentRecipeRevision) != prior.row) changed()
                val history = prior.revisions
                val proposed = page.revisions
                if (proposed.size < history.size || history.zip(proposed).any { (earlier, current) ->
                        checkpoint()
                        !sameLibraryRecipe(earlier, current)
                    }) changed()
                val extra = proposed.drop(history.size)
                val imported = if (sameLibraryOcr(prior.savedOcr, page.savedOcr)) null else page.savedOcr ?: changed()
                if (extra.isEmpty() && imported == null && prior.row == page.row) continue
                val source = sources[prior.row.sourceId] ?: changed()
                val previousMax = history.lastOrNull()?.recipeRevision ?: changed()
                if (source.sourceBlobId !in matched || extra.any {
                        it.pageId != id || it.sourceId != prior.row.sourceId || it.recipeRevision <= previousMax
                    } || (prior.row != page.row && extra.none { it.recipeRevision == page.row.currentRecipeRevision })
                ) changed()
                edits += PagePatch(prior.row, page.row, extra, imported)
            }

            val undo = if (before.undo.isEmpty()) after.undo else {
                if (before.undo.size != after.undo.size || before.undo.zip(after.undo).any { (old, new) ->
                        checkpoint()
                        !old.sameRecord(new)
                    }) changed()
                emptyList()
            }
            if (old == next && appended.isEmpty() && edits.isEmpty() && undo.isEmpty()) return null
            if (next.documentRevision <= old.documentRevision) changed()
            return AlbumPatch(old, next, appended, edits, undo)
        }

        private fun <T> indexed(rows: List<T>, key: (T) -> String): Map<String, T> =
            rows.associateBy(key).also { if (it.size != rows.size) changed() }

        private fun changed(): Nothing = throw IOException("The library import would replace retained private rows")
    }
}
