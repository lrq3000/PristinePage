package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.pristinepage.data.db.PristineDatabase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.coroutines.ensureActive

/** A verified newly written backup, not permission to select or retire either library. */
data class LibraryFolderExportReceipt internal constructor(
    val operationId: String, val folderName: String, val libraryId: String, val generationId: String,
)

/** Export the default library only. Writes into a fresh child and never adopts or automatically retries an existing backup. */
internal class RoomLibraryFolderExport(
    context: Context, private val database: PristineDatabase, private val originalRoot: File,
) {
    private val app = context.applicationContext
    private val history = AndroidLibraryBackupHistory(app)

    suspend fun write(request: LibraryFolderExportRequest, beforeMarker: ((LibraryGeneration) -> Nothing)? = null): LibraryFolderExportReceipt = history.withLane { files ->
        val tree = Uri.parse(request.selected.exactUri)
        val checkpoint = { coroutineContext.ensureActive() }
        fun checkSelection() {
            checkpoint()
            history.requireSelection(files, request.issuedAt)
        }
        val attempt = RoomLibraryFolderBackupAttempt(files, request, checkpoint, ::checkSelection)
        val destination = AndroidLibraryWritableFolder(app)
        val observed = destination.availableBytes(tree, request.access)
        // The portable catalog cannot carry the private orientation stop; refuse rather than restore a marked page.
        val snapshot = RoomLibrarySavedCatalog(database).capture(requireNoOrientationReview = true)
        // A never-used Default library has no original store. Reserve its existing private parent as the separation anchor.
        val expectedRoot = files.resolve("store")
        val source = if (snapshot.originals.isEmpty() && originalRoot.toPath() == expectedRoot &&
            Files.notExists(expectedRoot, NOFOLLOW_LINKS)
        ) files else canonicalLibraryDirectory(originalRoot, files)
        attempt.write(observed, privateSource = source, beforeMarker = beforeMarker, prepare = { closed ->
            RoomLibraryExportInput.prepare(app, snapshot, originalRoot, closed, checkpoint)
        }) { publication, input ->
            destination.useTree(tree, request.access) { provider ->
                publication.write(provider, input.requirements, checkpoint, ::checkSelection)
            }
        }
    }
}

/** One new private attempt under the backup lane, with completion strictly after the caller's publication scopes close. */
internal class RoomLibraryFolderBackupAttempt(
    private val files: Path, private val request: LibraryFolderExportRequest, private val checkpoint: () -> Unit,
    private val checkSelection: () -> Unit,
) {
    private val attempts = LocalLibraryBackupAttempts(files, checkpoint = checkpoint)
    private val attempt: Path

    init {
        checkSelection()
        attempt = attempts.requireNew(request.operationId)
    }

    suspend fun write(observed: Long, privateSource: Path? = null, selectedSource: LibraryFolderExportRecords.SelectedSource? = null,
        beforeMarker: ((LibraryGeneration) -> Unit)? = null, prepare: suspend (File) -> RoomLibraryExportInput,
        publish: suspend (AndroidFolderBackupPublication, RoomLibraryExportInput) -> Unit,
    ): LibraryFolderExportReceipt {
        require((privateSource != null) != (selectedSource != null))
        if (files.toFile().usableSpace < 3 * RoomLibraryCatalogReader.MAX_PORTABLE_BYTES) throw LibraryBackupCapacityRefused()
        checkSelection()
        if (attempts.requireNew(request.operationId) != attempt) throw IOException("The private backup attempt changed")
        Files.createDirectory(attempt)
        val closed = attempt.resolve("catalog.sqlite")
        return pinnedPrivatePath(attempt, directory = true) { requireAttempt ->
            val input = prepare(closed.toFile())
            pinnedPrivatePath(closed, directory = false) { requireCatalog ->
                val generation = input.generation
                val required = input.requiredSpace(scratchCopies = 1, maximumOriginalBytes = AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES)
                val journal = LocalLibraryFolderExportJournal(attempt.toFile(), checkpoint = checkpoint)
                val stage = journal.anchorClosedStage(request.operationId, generation, requireAttempt, requireCatalog)
                if (observed < required || files.toFile().usableSpace < input.metadataBytes(scratchCopies = 1)) {
                    stage.discardCapacityRefusal()
                    throw LibraryBackupCapacityRefused()
                }
                val privateIdentities = listOfNotNull(files, privateSource, attempt).mapTo(HashSet()) { directoryIdentity(it) }
                lateinit var intent: LibraryFolderExportRecords.Intent
                lateinit var live: LocalLibraryFolderExportJournal.LiveCompletion
                val publication = AndroidFolderBackupPublication(attempt, input, required, privateIdentities, recordIntent = { parent ->
                    checkSelection()
                    intent = LibraryFolderExportRecords.Intent(
                        request.operationId, request.issuedAt, request.selected, parent.first, parent.second, generation, selectedSource,
                    )
                    live = stage.start(intent)
                    checkSelection()
                }, beforeMarker = beforeMarker)
                try {
                    publish(publication, input)
                } catch (_: BackupCapacityBeforePublication) {
                    stage.discardCapacityRefusal()
                    throw LibraryBackupCapacityRefused()
                }
                // No provider handles may survive publication. A late refusal never reissues a spend or repeats a write.
                checkSelection()
                live.recordCompletion()
                checkSelection()
                intent.backupReceipt()
            }
        }
    }

    /** Keep the original inodes live so later equal bytes and regenerated names cannot borrow deletion authority. */
    private suspend fun <T> pinnedPrivatePath(path: Path, directory: Boolean, block: suspend (() -> Unit) -> T): T =
        ParcelFileDescriptor.open(path.toFile(), ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val exact = try { Os.fstat(descriptor.fileDescriptor) }
            catch (_: ErrnoException) { throw IOException("The private backup stage identity is unavailable") }
            val isExpectedType = if (directory) OsConstants.S_ISDIR(exact.st_mode) else OsConstants.S_ISREG(exact.st_mode)
            if (!isExpectedType || exact.st_ino <= 0) throw IOException("The private backup stage has an unexpected type")
            fun requireExact() {
                val current = try { Os.lstat(path.toString()) }
                catch (_: ErrnoException) { throw IOException("The private backup stage changed") }
                if (current.st_dev != exact.st_dev || current.st_ino != exact.st_ino || path.toRealPath() != path) {
                    throw IOException("The private backup stage changed")
                }
            }
            requireExact()
            block(::requireExact)
        }

    private fun directoryIdentity(path: Path): Pair<Long, Long> = try {
        Os.stat(path.toString()).let { it.st_dev to it.st_ino }
    } catch (_: ErrnoException) { throw IOException("The private library directory could not be identified") }

}
