package app.pristinepage.data.library

import app.pristinepage.core.io.transferExactBytes
import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.model.requireOpaqueId
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Publish only new private originals before the existing Room store can reference them. The caller retains the exact graph, operation, staged catalog and source proof throughout. This component never retires or resumes an attempt. */
internal class LocalDefaultImportPayloads(root: File, sync: DirectorySync = PlatformDirectorySync) {
    private val files = LocalLibraryDirectory(root, sync)

    fun copy(binding: DefaultLibraryImportBinding, sourceRootKey: String, originals: Map<String, ObjectId>,
        requireCurrent: () -> Unit, openSource: (ObjectId) -> InputStream, beforeIntent: () -> Unit = {},
    ) {
        requireSha256(sourceRootKey)
        val ordered = originals.toSortedMap()
        checkCapacityAndVacancy(ordered, binding.candidate.byteCount, requireCurrent)
        val byObject = ordered.entries.groupBy({ it.value }, { it.key })
        val intent = buildString {
            append("pristinepage-default-import-intent-v1\n")
            append(sourceRootKey).append('\n')
            append(ordered.size).append('\n')
            for ((blob, id) in ordered) append(blob).append('\n').append(id.byteCount).append('\n').append(id.sha256).append('\n')
        }.toByteArray(Charsets.US_ASCII) + binding.receipt()
        requireCurrent()
        beforeIntent()
        files.beginDefaultImportIntent(binding.operationId, intent, requireCurrent)
        for ((objectId, blobs) in byObject) {
            val primary = blobs.first()
            files.createImportedPrivateOriginal(primary, requireCurrent) { output ->
                openSource(objectId).use { transferExactBytes(it, output, objectId.byteCount, objectId.sha256, requireCurrent) }
            }
            val copied = files.openPrivateOriginal(primary) ?: throw IOException("The imported original is missing")
            copied.use { transferExactBytes(it, null, objectId.byteCount, objectId.sha256, requireCurrent) }
            for (alias in blobs.drop(1)) {
                files.linkImportedPrivateOriginal(primary, alias, requireCurrent)
                files.requireSamePrivateOriginal(primary, alias)
            }
        }
        requireCurrent()
    }

    fun checkCapacityAndVacancy(originals: Map<String, ObjectId>, candidateBytes: Long, requireCurrent: () -> Unit) {
        val required = requiredSpace(originals, candidateBytes, requireCurrent)
        for (blob in originals.keys) {
            requireCurrent()
            files.requireAbsentPrivateOriginal(blob)
        }
        if (files.rootPath.toFile().usableSpace < required) throw IOException("Not enough private space for the library import")
    }

    companion object {
        fun requiredSpace(originals: Map<String, ObjectId>, candidateBytes: Long, checkpoint: () -> Unit): Long {
            if (originals.size > 4096) throw IOException("Too many private original locators")
            require(candidateBytes in 512..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            originals.keys.forEach(::requireOpaqueId)
            val admitted = LibraryBackupRead.admitOriginals(originals.values, AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES, checkpoint)
            return admitted.sumOf { it.byteCount } + 2 * candidateBytes + 16L * 1024 * (originals.size + 8L)
        }
    }
}
