package app.pristinepage.data.library

import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import java.io.IOException
import java.io.InputStream

/** Read evidence for one exact merge plan, not authority to write or a replacement for the caller's live graph and source guards. */
internal class DefaultImportMatchProof private constructor(private val verified: LibraryCatalogMerge.Candidate) {
    fun requireExact(candidate: LibraryCatalogMerge.Candidate) {
        if (verified !== candidate) throw IOException("The matched library import plan changed")
    }

    companion object {
        /** Charge bytes per pair, even when two local locators refer to the same portable object. Open no streams until all pairs fit. */
        fun verify(candidate: LibraryCatalogMerge.Candidate, local: List<SourceBlobRow>, received: List<SourceBlobRow>,
            compareBytes: Long, checkpoint: () -> Unit, openDefault: (String) -> InputStream, openIncoming: (ObjectId) -> InputStream,
        ): DefaultImportMatchProof {
            require(compareBytes >= 0)
            if (candidate.requiredMatches.isEmpty()) {
                checkpoint()
                return DefaultImportMatchProof(candidate)
            }
            val localRows = local.associateBy(SourceBlobRow::sourceBlobId)
            val incomingRows = received.associateBy(SourceBlobRow::sourceBlobId)
            if (localRows.size != local.size || incomingRows.size != received.size) mismatch()
            var remaining = compareBytes
            val admitted = candidate.requiredMatches.map { (localBlob, sourceBlob) ->
                checkpoint()
                val target = localRows[localBlob] ?: mismatch()
                val source = incomingRows[sourceBlob] ?: mismatch()
                if (source.byteSha256 != target.byteSha256 || source.byteCount != target.byteCount ||
                    target.byteCount !in 1..DefaultLibraryImportIntent.MAX_ORIGINAL_BYTES
                ) mismatch()
                if (target.byteCount > remaining) throw IOException("The matched library originals exceed the comparison budget")
                remaining -= target.byteCount
                localBlob to ObjectId(target.byteSha256, target.byteCount)
            }
            for ((locator, objectId) in admitted) {
                checkpoint()
                openDefault(locator).use { localFile ->
                    openIncoming(objectId).use { incomingFile ->
                        compareExactLibraryObjects(incomingFile, localFile, objectId, checkpoint)
                    }
                }
            }
            checkpoint()
            return DefaultImportMatchProof(candidate)
        }

        private fun mismatch(): Nothing = throw IOException("Matched original locators disagree with the admitted library catalogs")
    }
}
