package app.pristinepage.data.library

import app.pristinepage.core.io.transferExactBytes
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected.Folder
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.AtelierPageWitness
import app.pristinepage.data.repository.AtelierPublicationReceipt
import app.pristinepage.data.repository.AtelierSavedPages
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** An admitted single album plus read-only access to its exact private original locators. Holding this value outside its callback preserves only metadata, never access to bytes. */
internal class FrozenSelectedAtelierDraft private constructor(
    val issuing: Folder,
    val draftId: String,
    val appendTarget: SelectedAtelierAppendTarget?,
    val receipt: AtelierPublicationReceipt,
    val snapshot: RoomLibrarySavedCatalog.Snapshot,
    private val files: SourceFiles,
    private val requireOwner: () -> Unit,
) : Closeable {
    val reviewSha256: String = reviewSha256(appendTarget, receipt)
    private val blobs = snapshot.originals.associateBy { it.sourceBlobId }
    private val streams = LinkedHashSet<InputStream>()
    private var closed = false

    suspend fun verifyOriginals() {
        val context = currentCoroutineContext()
        for (blob in blobs.values) {
            context.ensureActive()
            openOriginal(blob.sourceBlobId).use {
                transferExactBytes(it, null, blob.byteCount, blob.byteSha256, checkpoint = { context.ensureActive() })
            }
        }
        requireOwner()
    }

    /** The publisher must still verify bytes across its own transfer and close each stream before acknowledging or adopting a generation. */
    @Synchronized fun openOriginal(blobId: String): InputStream {
        if (closed || blobId !in blobs) throw IOException("The exact Selected Atelier original is not admitted")
        requireOwner()
        val blob = blobs.getValue(blobId)
        val path = files.finalFile(blobId).toPath()
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) != blob.byteCount) {
            throw IOException("The Selected Atelier private original changed")
        }
        return object : FilterInputStream(Files.newInputStream(path, READ, NOFOLLOW_LINKS)) {
            override fun close() {
                synchronized(this@FrozenSelectedAtelierDraft) {
                    if (this !in streams) return
                    super.close()
                    streams.remove(this)
                }
            }
        }.also { streams.add(it) }
    }

    @Synchronized fun requireClosedStreams() {
        if (streams.isNotEmpty()) throw IOException("A Selected Atelier original stream is still borrowed")
        requireOwner()
    }

    @Synchronized override fun close() {
        closed = true
        var primary: IOException? = null
        for (stream in streams.toList()) {
            try { stream.close() } catch (failure: IOException) {
                val earlier = primary
                if (earlier == null) primary = failure else if (earlier !== failure) earlier.addSuppressed(failure)
            }
        }
        primary?.let { throw it }
    }

    companion object {
        internal fun reviewSha256(appendTarget: SelectedAtelierAppendTarget?, receipt: AtelierPublicationReceipt): String {
            val target = appendTarget?.documentId?.value ?: "-"
            val revision = appendTarget?.expectedRevision?.toString() ?: "-"
            val canonical = "pristinepage-selected-atelier-review-v1\n$target\n$revision\n${receipt.encode()}"
            return backupSha256(canonical.toByteArray(Charsets.US_ASCII))
        }

        fun admit(
            issuing: Folder, view: AtelierDraftView, reviewed: List<EditablePage>, saved: AtelierSavedPages,
            snapshot: RoomLibrarySavedCatalog.Snapshot, files: SourceFiles, appendTarget: SelectedAtelierAppendTarget? = null,
            requireOwner: () -> Unit,
        ): FrozenSelectedAtelierDraft {
            val album = snapshot.albums.singleOrNull() ?: mismatch()
            if (view.target != appendTarget?.documentId || appendTarget?.documentId == saved.document) mismatch()
            if (reviewed.map { it.pageId } != saved.pageIds || saved.document.value != album.row.documentId ||
                saved.pageIds.map { it.value } != album.pages.map { it.row.pageId } || album.undo.isNotEmpty()
            ) mismatch()
            for ((page, witness) in album.pages.zip(reviewed)) {
                val row = page.row
                val accepted = page.revisions.singleOrNull { it.recipeRevision == row.currentRecipeRevision } ?: mismatch()
                if (row.state != "ACTIVE" || witness.documentId != saved.document || row.sourceId != witness.sourceId.value ||
                    row.currentRecipeRevision != witness.recipeRevision || accepted.recipeSha256 != witness.recipeHash ||
                    witness.documentRevision != album.row.documentRevision || page.savedOcr != null ||
                    !accepted.canonicalRecipe.contentEquals(RecipeCodec.encode(witness.recipe))
                ) mismatch()
            }
            // The existing capture already admitted recipes/source rows. Recheck exactly which inputs this particular publication may open.
            val sourceIds = album.pages.mapTo(HashSet()) { it.row.sourceId }
            val blobIds = snapshot.sources.mapTo(HashSet()) { it.sourceBlobId }
            if (sourceIds.size != snapshot.sources.size || snapshot.sources.mapTo(HashSet()) { it.sourceId } != sourceIds ||
                blobIds.size != snapshot.originals.size || snapshot.originals.mapTo(HashSet()) { it.sourceBlobId } != blobIds ||
                snapshot.originals.any {
                    it.relativePath != "sources/${it.sourceBlobId}/original.bin" ||
                        it.byteCount !in 1..104_857_600L || it.state != "READY"
                }
            ) mismatch()
            val receipt = AtelierPublicationReceipt(view.generation, saved.document,
                reviewed.map { AtelierPageWitness(it.pageId, it.recipeRevision, it.recipeHash) }, saved.pageIds)
            return FrozenSelectedAtelierDraft(issuing, view.id, appendTarget, receipt, snapshot, files, requireOwner)
        }

        private fun mismatch(): Nothing = throw IOException("The Selected Atelier projection differs from its exact private publication receipt")
    }
}
