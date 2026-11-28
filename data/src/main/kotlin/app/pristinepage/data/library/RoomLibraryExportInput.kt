package app.pristinepage.data.library

import android.content.Context
import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryObjectTransfer.Requirement
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.util.UUID

/** One closed, projection-checked catalog and exact lazy original locators shared by both folder export adapters. */
internal class RoomLibraryExportInput private constructor(
    val generation: LibraryGeneration, private val closed: File, private val snapshot: RoomLibrarySavedCatalog.Snapshot,
    val requirements: List<Requirement>, private val reader: RoomLibraryCatalogReader,
    private val checkpoint: () -> Unit,
) {
    fun openCatalog() = readRegular(closed)

    fun verifyCatalog(file: File) = reader.verifyStagedProjection(file, snapshot, checkpoint)

    /** Compare closed-projection membership before the destination can create a directory or spend its intent. */
    fun requireOriginalInventory(opened: List<Requirement>) {
        fun inventory(items: List<Requirement>) =
            LibraryBackupRead.admitOriginals(items.map { it.id }, AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES, checkpoint).toSet()
        if (inventory(opened) != inventory(requirements)) throw IOException("The backup original inventory differs from the staged catalog")
    }

    fun requiredSpace(scratchCopies: Int, maximumOriginalBytes: Long = Long.MAX_VALUE): Long {
        val unique = HashMap<String, Long>()
        for ((id, _) in requirements) {
            checkpoint()
            val previous = unique.putIfAbsent(id.sha256, id.byteCount)
            if (previous != null && previous != id.byteCount) throw IOException("Conflicting original lengths")
        }
        val originals = unique.values.sum()
        if (originals > maximumOriginalBytes) throw IOException("The library backup would exceed the folder reader's verification limit")
        return metadataBytes(scratchCopies) + originals
    }

    fun metadataBytes(scratchCopies: Int): Long =
        (1L + scratchCopies) * generation.catalog.byteCount + 16L * 1024 * (requirements.size + 8L)

    companion object {
        data class RootGeneration(val libraryId: String, val generationId: String)

        suspend fun prepare(
            application: Context, snapshot: RoomLibrarySavedCatalog.Snapshot, originals: File,
            closed: File, checkpoint: () -> Unit, rootGeneration: RootGeneration? = null,
        ): RoomLibraryExportInput {
            val source = SourceFiles(originals)
            return prepare(application, snapshot, closed, checkpoint, rootGeneration) { blob, id ->
                Requirement(id) { readRegular(source.finalFile(blob.sourceBlobId)) }
            }
        }

        /** Stage only detached rows. The exact provider's synchronous loan is admitted separately at publication. */
        suspend fun prepareSelected(
            application: Context, snapshot: RoomLibrarySavedCatalog.Snapshot, closed: File, checkpoint: () -> Unit,
            rootGeneration: RootGeneration? = null,
        ): RoomLibraryExportInput = prepare(application, snapshot, closed, checkpoint, rootGeneration) { _, id -> Requirement(id, null) }

        private suspend fun prepare(
            application: Context, snapshot: RoomLibrarySavedCatalog.Snapshot, closed: File, checkpoint: () -> Unit,
            rootGeneration: RootGeneration? = null,
            bindOriginal: (SourceBlobRow, ObjectId) -> Requirement,
        ): RoomLibraryExportInput {
            val reader = RoomLibraryCatalogReader(application, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            val version = RoomLibraryCatalogStage(application).write(snapshot, closed)
            reader.verifyStagedProjection(closed, snapshot, checkpoint)
            val generation = LibraryGeneration(rootGeneration?.libraryId ?: UUID.randomUUID().toString(),
                rootGeneration?.generationId ?: UUID.randomUUID().toString(), null, version,
                fingerprintClosedLibraryCatalog(closed, checkpoint))
            val requirements = snapshot.originals.map { blob ->
                checkpoint()
                bindOriginal(blob, ObjectId(blob.byteSha256, blob.byteCount))
            }
            return RoomLibraryExportInput(generation, closed, snapshot, requirements, reader, checkpoint)
        }

        private fun readRegular(file: File): java.io.InputStream {
            if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) throw IOException("Library input is not a regular file")
            return Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS)
        }
    }
}
