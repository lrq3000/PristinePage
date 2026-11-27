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
        requireCurrent: () -> Unit, openSource: (ObjectId) -> InputStream,
    ) {
        requireSha256(sourceRootKey)
        if (originals.size > 4096) throw IOException("Too many private original locators")
        val ordered = originals.toSortedMap()
        val byObject = ordered.entries.groupBy({ it.value }, { it.key })
        val admitted = LibraryBackupRead.admitOriginals(byObject.keys, AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES, requireCurrent)
        for (blob in ordered.keys) {
            requireOpaqueId(blob)
            requireCurrent()
            files.requireAbsentPrivateOriginal(blob)
        }
        val reservedBytes = 2 * binding.candidate.byteCount + 16L * 1024 * (ordered.size + 8L)
        if (files.rootPath.toFile().usableSpace < admitted.sumOf { it.byteCount } + reservedBytes) {
            throw IOException("Not enough private space for the library import")
        }
        val intent = buildString {
            append("pristinepage-default-import-intent-v1\n")
            append(sourceRootKey).append('\n')
            append(ordered.size).append('\n')
            for ((blob, id) in ordered) append(blob).append('\n').append(id.byteCount).append('\n').append(id.sha256).append('\n')
        }.toByteArray(Charsets.US_ASCII) + binding.receipt()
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
}
