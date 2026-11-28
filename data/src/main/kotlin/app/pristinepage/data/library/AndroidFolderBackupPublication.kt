package app.pristinepage.data.library

import app.pristinepage.data.library.AndroidLibraryWritableFolder.WritableTree
import app.pristinepage.data.library.LibraryObjectTransfer.Requirement
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import java.io.IOException
import java.nio.file.Path

/** Publish one closed private catalog and its admitted original inventory without lending a destination descriptor. */
internal class AndroidFolderBackupPublication(
    private val attempt: Path, private val input: RoomLibraryExportInput, private val required: Long,
    private val privateIdentities: Set<Pair<Long, Long>>, private val recordIntent: (Pair<Long, Long>) -> Unit,
    private val beforeMarker: ((LibraryGeneration) -> Unit)? = null,
    private val initializeEmptyRoot: Boolean = false,
    private val retainBeforeFirstCreate: () -> Unit = {},
    private val requireAttempt: () -> Unit = {},
    private val verifyFirstCreate: () -> Unit = {},
) {
    fun write(provider: WritableTree, requirements: List<Requirement>, checkpoint: () -> Unit, requireOwner: () -> Unit,
        expectedParent: AndroidLibraryDescriptorAncestry.Observation? = null, verifySource: () -> Unit = requireOwner,
    ) {
        if (expectedParent != null) {
            input.requireOriginalInventory(requirements)
            if (requirements.any { it.openIncoming == null }) throw IOException("The selected backup original has no active read loan")
        }
        val generation = input.generation
        val folder = if (initializeEmptyRoot) null else "PristinePage-backup-${generation.id}"
        if (initializeEmptyRoot && expectedParent == null) throw IOException("Move requires the confirmed empty root")
        val spend = LocalLibraryMoveAuthorization(attempt.toFile())
        fun check() {
            requireOwner()
            requireAttempt()
        }
        AndroidNewLibraryBackup.create(provider, folder, required, privateIdentities, spend, recordIntent = recordIntent,
             requireOwner = ::check, expectedParent = expectedParent,
             beforeFirstMutation = if (expectedParent != null) verifySource else ({}),
             verifyFirstCreate = verifyFirstCreate,
             retainBeforeFirstCreate = retainBeforeFirstCreate,
        ) { target, capacity ->
            val transfer = LibraryObjectTransfer(target, checkpoint)
            transfer.prepare(requirements, input.metadataBytes(scratchCopies = 1), capacity).copyAndVerify()
            LibraryCatalogPublication(target, attempt, checkpoint).publish(
                generation, MAX_PORTABLE_BYTES, input::openCatalog, requiresObjects = requirements.isNotEmpty(), createOnly = true,
                beforeNewMarker = {
                    beforeMarker?.invoke(it)
                    verifySource()
                },
            ) { candidate ->
                input.verifyCatalog(candidate)
                transfer.prepare(requirements.map { Requirement(it.id, null) }, 0L, 0L)
                check()
            }
            target.requireCompleteLayout()
            verifySource()
        }
    }
}
