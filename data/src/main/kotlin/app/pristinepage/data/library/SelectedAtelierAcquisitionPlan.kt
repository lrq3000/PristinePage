package app.pristinepage.data.library

import app.pristinepage.core.library.LibraryScanName
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.db.SourceRow
import app.pristinepage.data.library.AndroidLibraryTreeRead.Companion.MAX_TREE_ORIGINAL_BYTES
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryObjectTransfer.Requirement
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Album
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Page
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceBlobId
import app.pristinepage.data.model.SourceInspection
import app.pristinepage.data.model.TransactionId
import app.pristinepage.data.model.requireOpaqueId
import app.pristinepage.data.model.requireStoredAlbumTitle
import app.pristinepage.data.repository.RoomAtelierDrafts
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.UUID

/** Compose one saved Atelier acquisition with an independently admitted Selected predecessor. Album titles are display data. */
internal class SelectedAtelierAcquisitionPlan private constructor(
    val snapshot: Snapshot, val document: DocumentId, pages: List<PageId>,
    private val retainedObjects: Set<ObjectId>, private val draftObjects: Map<SourceBlobId, ObjectId>,
) {
    data class Target(val document: DocumentId, val expectedRevision: Long)

    val addedPages: List<PageId> = Collections.unmodifiableList(pages.toList())

    /** A null Selected stream must mean proven absence. Unrelated Selected objects were already authenticated by the predecessor owner. */
    fun verifyOriginals(
        openSelectedOriginal: (ObjectId) -> InputStream?,
        openDraftOriginal: (SourceBlobId) -> InputStream?,
        checkpoint: () -> Unit,
    ): Map<ObjectId, SourceBlobId> = try {
        val candidates = LinkedHashMap<ObjectId, SourceBlobId>()
        val requirements = draftObjects.map { (blob, id) ->
            candidates.putIfAbsent(id, blob)
            Requirement(id) { openDraftOriginal(blob) ?: throw IOException("Missing private acquisition original") }
        }
        val missing = LinkedHashMap<ObjectId, SourceBlobId>()
        val readOnly = object : LibraryObjectTransfer.Store {
            override fun open(id: ObjectId): InputStream? = openSelectedOriginal(id).also { input ->
                if (input == null) missing[id] = candidates.getValue(id)
            }

            override fun create(id: ObjectId, write: (OutputStream) -> Unit): Nothing =
                error("Acquisition planning has no object writer")
        }
        // The shared transfer preflight compares existing bytes and authenticates each private locator, including distinct locators with equal digests.
        LibraryObjectTransfer(readOnly, checkpoint).prepare(requirements, catalogAndJournalBytes = 0, availableBytes = Long.MAX_VALUE,
            requiredExisting = retainedObjects.intersect(candidates.keys))
        Collections.unmodifiableMap(missing)
    } catch (_: IOException) {
        refuse(OperationErrorCode.INTEGRITY_FAILED, "selected_acquisition_original_unverified")
    } catch (_: SecurityException) {
        refuse(OperationErrorCode.PERMISSION_LOST, "selected_acquisition_original_unavailable")
    }

    companion object {
        private const val MAX_ORIGINAL_BYTES = 100L * 1024 * 1024

        fun plan(operation: TransactionId, selected: Snapshot, draft: Snapshot, target: Target?,
            checkpoint: () -> Unit = {},
        ): SelectedAtelierAcquisitionPlan = try {
            checkpoint()
            val incoming = draft.albums.singleOrNull() ?: invalid()
            if (incoming.pages.isEmpty()) invalid()
            if (incoming.pages.size > RoomAtelierDrafts.MAX_ITEMS_PER_DRAFT) limit()
            val prior = target?.let { request ->
                if (request.expectedRevision <= 0) refuse(OperationErrorCode.INVALID_INPUT, "selected_acquisition_target_revision_invalid")
                val album = selected.albums.singleOrNull { it.row.documentId == request.document.value }
                    ?.takeIf { it.row.lifecycle == "ACTIVE" && it.row.deletedAt == null }
                    ?: refuse(OperationErrorCode.SOURCE_UNAVAILABLE, "selected_acquisition_target_unavailable")
                if (album.row.documentRevision != request.expectedRevision) {
                    refuse(OperationErrorCode.REVISION_CONFLICT, "selected_acquisition_target_changed")
                }
                album
            }
            val selectedPages = selected.albums.flatMap { it.pages }
            val active = prior?.pages?.takeWhile { it.row.state == "ACTIVE" }.orEmpty()
            if (active.size + incoming.pages.size > 100 || prior?.row?.documentRevision == Long.MAX_VALUE ||
                selectedPages.size + incoming.pages.size > RoomLibrarySavedCatalog.MAX_PAGES ||
                selected.albums.size + (if (prior == null) 1 else 0) > 2_000
            ) limit()

            val blobs = verifyDraft(draft, incoming, checkpoint)
            if (selected.albums.any { it.row.documentId == incoming.row.documentId }) collision()
            reserve(selected.sources.map(SourceRow::sourceId), draft.sources.map(SourceRow::sourceId))
            reserve(selected.originals.map(SourceBlobRow::sourceBlobId), draft.originals.map(SourceBlobRow::sourceBlobId))
            reserve(producers(selectedPages), producers(incoming.pages))
            if (prior == null) reserve(selected.albums.flatMap { album -> album.undo.map { it.id } }, incoming.undo.map { it.id })

            val document = DocumentId(prior?.row?.documentId ?: incoming.row.documentId)
            val pageIds = incoming.pages.map { page ->
                PageId(if (prior == null) page.row.pageId else UUID.nameUUIDFromBytes(
                    "pristinepage-selected-atelier-page-v1/${operation.value}/${document.value}/${page.row.pageId}".encodeToByteArray(),
                ).toString())
            }
            reserve(selectedPages.map { it.row.pageId }, pageIds.map { it.value })
            if (prior != null) reserve(incoming.pages.map { it.row.pageId }, pageIds.map { it.value })

            val retainedObjects = selected.originals.mapTo(LinkedHashSet()) { ObjectId(it.byteSha256, it.byteCount) }
            val draftObjects = blobs.values.sortedBy { it.sourceBlobId }
                .associate { SourceBlobId(it.sourceBlobId) to ObjectId(it.byteSha256, it.byteCount) }
            val candidateObjects = retainedObjects + draftObjects.values
            val lengths = HashMap<String, Long>()
            for (id in candidateObjects) {
                val priorLength = lengths.putIfAbsent(id.sha256, id.byteCount)
                if (priorLength != null && priorLength != id.byteCount) invalid()
            }
            // Conflicting lengths are already classified as integrity failures. The Selected reader's remaining admission check is the distinct-byte budget.
            try {
                LibraryBackupRead.admitOriginals(candidateObjects, MAX_TREE_ORIGINAL_BYTES, checkpoint)
            } catch (_: IOException) {
                refuse(OperationErrorCode.RESOURCE_LIMIT, "selected_acquisition_original_budget_exceeded")
            }

            val albums = if (prior == null) selected.albums + incoming else {
                val mime = draft.sources.associate { source -> source.sourceId to blobs.getValue(source.sourceBlobId).mime }
                val occupied = prior.pages.mapTo(HashSet()) { LibraryScanName.comparisonKey(it.filename) }
                val appended = incoming.pages.mapIndexed { index, page ->
                    checkpoint()
                    val row = page.row.copy(pageId = pageIds[index].value, documentId = document.value, ordinal = active.size + index)
                    val name = LibraryScanName.forIngest(page.filename, row.pageId, mime.getValue(row.sourceId), occupied::contains)
                    check(occupied.add(LibraryScanName.comparisonKey(name)))
                    val ocr = page.savedOcr?.let {
                        val input = it.intent.copy(documentId = document, input = it.intent.input.copy(pageId = row.pageId))
                        LibrarySavedOcr(it.producerId, input, it.text, it.attempt, it.createdAt, it.updatedAt)
                    }
                    Page(row, name, page.revisions.map { it.copy(pageId = row.pageId) }, ocr)
                }
                // Preserve the existing Undo rows and their rank. A membership Undo still has its ordinary live membership check; draft Undo belongs to the draft album.
                val combined = Album(prior.row.copy(documentRevision = prior.row.documentRevision + 1,
                    updatedAt = maxOf(prior.row.updatedAt, incoming.row.updatedAt)),
                    active + appended + prior.pages.drop(active.size), prior.undo)
                selected.albums.map { if (it === prior) combined else it }
            }
            checkpoint()
            SelectedAtelierAcquisitionPlan(Snapshot(albums.sortedBy { it.row.documentId }, selected.sources + draft.sources,
                selected.originals + draft.originals, selected.days + draft.days), document, pageIds, retainedObjects, draftObjects)
        } catch (_: IllegalArgumentException) {
            invalid()
        }

        /** Check the original owner before changing page/document IDs. A rebound record must never make an invalid input valid. */
        private fun verifyDraft(draft: Snapshot, album: Album, checkpoint: () -> Unit): Map<String, SourceBlobRow> {
            requireOpaqueId(album.row.documentId)
            requireStoredAlbumTitle(album.row.title)
            if (album.row.lifecycle != "ACTIVE" || album.row.deletedAt != null || album.row.documentRevision <= 0 ||
                draft.sources.size > album.pages.size || draft.originals.size > draft.sources.size || draft.days.size > draft.originals.size
            ) invalid()
            val sources = draft.sources.associateBy(SourceRow::sourceId)
            val blobs = draft.originals.associateBy(SourceBlobRow::sourceBlobId)
            if (sources.size != draft.sources.size || blobs.size != draft.originals.size ||
                sources.values.mapTo(HashSet()) { it.sourceBlobId } != blobs.keys ||
                album.pages.mapTo(HashSet()) { it.row.sourceId } != sources.keys ||
                sources.values.mapTo(HashSet()) { it.sourceBlobId to it.conversionFingerprint }.size != sources.size
            ) invalid()
            for ((id, blob) in blobs) {
                requireOpaqueId(id)
                requireOpaqueId(blob.ingestTransactionId)
                if (blob.relativePath != "sources/$id/original.bin" || blob.state != "READY" || blob.byteCount !in 1..MAX_ORIGINAL_BYTES) invalid()
            }
            if (draft.days.map { it.sourceBlobId }.toSet().size != draft.days.size || draft.days.any {
                    blobs[it.sourceBlobId]?.byteSha256 != it.byteSha256 || (it.epochDay?.let { day -> day !in -719_162L..2_932_896L } == true)
                }) invalid()

            val pageIds = HashSet<String>()
            val names = HashSet<String>()
            for ((ordinal, page) in album.pages.withIndex()) {
                checkpoint()
                val row = page.row
                requireOpaqueId(row.pageId)
                requireOpaqueId(row.sourceId)
                if (!pageIds.add(row.pageId) || !names.add(LibraryScanName.comparisonKey(page.filename)) ||
                    row.documentId != album.row.documentId || row.ordinal != ordinal || row.state != "ACTIVE" || row.removedAt != null
                ) invalid()
                val source = sources.getValue(row.sourceId)
                val blob = blobs.getValue(source.sourceBlobId)
                if (source.state != "READY") invalid()
                val inspected = SourceInspection(blob.mime, PixelSize(blob.encodedWidth, blob.encodedHeight), PixelSize(source.width, source.height),
                    source.exifOrientation, source.profileSha256, source.conversionFingerprint, source.pixelSha256)
                val binding = SourceBinding(inspected.sourcePixelHash, inspected.normalizedSize, inspected.conversionFingerprint)
                verifyHistory(page, binding, checkpoint)
            }
            if (album.undo.isNotEmpty()) {
                val owners = PortableUndoEntry.Owners(album)
                if (album.undo.map { it.id }.toSet().size != album.undo.size) invalid()
                for (entry in album.undo) {
                    checkpoint()
                    if (!owners.admit(entry.row).sameRecord(entry)) invalid()
                }
            }
            return blobs
        }

        private fun verifyHistory(page: Page, binding: SourceBinding, checkpoint: () -> Unit) {
            val row = page.row
            if (page.revisionCount !in 1..1_024) invalid()
            val seen = HashSet<Long>()
            var previous = 0L
            var currentHash: String? = null
            for (revision in page.revisions) {
                checkpoint()
                if (revision.pageId != row.pageId || revision.sourceId != row.sourceId || revision.recipeRevision <= previous ||
                    (revision.parentRevision != null && revision.parentRevision !in seen)
                ) invalid()
                if (revision.recipeSchemaVersion != 1) {
                    refuse(OperationErrorCode.UNSUPPORTED_VERSION, "selected_acquisition_recipe_unsupported")
                }
                val recipe = RecipeCodec.decode(revision.canonicalRecipe)
                if (recipe.geometry.source != binding || RecipeCodec.hash(recipe) != revision.recipeSha256 ||
                    !RecipeCodec.encode(recipe).contentEquals(revision.canonicalRecipe)
                ) invalid()
                seen += revision.recipeRevision
                previous = revision.recipeRevision
                if (revision.recipeRevision == row.currentRecipeRevision) currentHash = revision.recipeSha256
            }
            if (currentHash == null) invalid()
            page.savedOcr?.let { saved ->
                val intent = saved.intent
                if (intent.documentId.value != row.documentId || intent.input.pageId != row.pageId || intent.sourceId.value != row.sourceId ||
                    intent.input.recipeRevision != row.currentRecipeRevision || intent.recipeSha256 != currentHash ||
                    intent.input.sourcePixelSha256 != binding.sourcePixelHash || intent.configuration.languagePacks == null || saved.attempt !in 1L..3L
                ) invalid()
            }
        }

        private fun producers(pages: List<Page>) = pages.mapNotNull { it.savedOcr?.producerId?.value }

        private fun reserve(retained: List<String>, additions: List<String>) {
            val occupied = retained.toHashSet()
            if (additions.any { !occupied.add(it) }) collision()
        }

        private fun collision(): Nothing = refuse(OperationErrorCode.REVISION_CONFLICT, "selected_acquisition_identity_collision")
        private fun limit(): Nothing = refuse(OperationErrorCode.RESOURCE_LIMIT, "selected_acquisition_catalog_limit")
        private fun invalid(): Nothing = refuse(OperationErrorCode.INTEGRITY_FAILED, "selected_acquisition_catalog_invalid")
        private fun refuse(code: OperationErrorCode, key: String): Nothing = throw RepositoryFailure(OperationError(code, false, key, null))
    }
}
