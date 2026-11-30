package app.pristinepage.data.library

import android.content.Context
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceBlobId
import app.pristinepage.data.model.TransactionId
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Build and independently reopen an acquisition candidate in caller-owned private scratch. */
internal class RoomSelectedAtelierAcquisitionStage(context: Context) {
    private val app = context.applicationContext

    class Verified internal constructor(
        val snapshot: Snapshot, val document: DocumentId, val addedPages: List<PageId>,
        val missingOriginals: Map<ObjectId, SourceBlobId>, val schema: Int, val catalog: ObjectId,
    )

    /**
     * The caller supplies detached, admitted inputs and holds the isolated draft, exact Selected predecessor, and a disjoint exclusive private stage throughout. Each opener borrows that same read scope and returns null only for positively absent data. The caller owns the resulting stage file even after refusal and must reestablish authority before using it.
     */
    suspend fun stage(
        operation: TransactionId, selected: Snapshot, draft: Snapshot, target: SelectedAtelierAcquisitionPlan.Target?,
        file: File, requireCurrent: () -> Unit, openSelectedOriginal: (ObjectId) -> InputStream?,
        openDraftOriginal: (SourceBlobId) -> InputStream?,
    ): Verified = stage(operation, selected, draft, target, file, requireCurrent) { plan, checkpoint ->
        plan.verifyOriginals(
            { id -> requireCurrent(); openSelectedOriginal(id) },
            { id -> requireCurrent(); openDraftOriginal(id) },
            checkpoint,
        )
    }

    internal suspend fun stage(
        operation: TransactionId, selected: Snapshot, draft: Snapshot, target: SelectedAtelierAcquisitionPlan.Target?,
        file: File, requireCurrent: () -> Unit,
        verifyOriginals: suspend (SelectedAtelierAcquisitionPlan, () -> Unit) -> Map<ObjectId, SourceBlobId>,
    ): Verified = withContext(Dispatchers.IO) {
        val active = coroutineContext
        val checkpoint = { active.ensureActive() }
        try {
            checkpoint()
            requireCurrent()
            val plan = SelectedAtelierAcquisitionPlan.plan(operation, selected, draft, target, checkpoint)
            val privateRoot = app.filesDir.toPath().toRealPath()
            val parent = file.absoluteFile.parentFile
                ?: refuse(OperationErrorCode.INVALID_INPUT, "selected_acquisition_stage_not_isolated")
            val root = canonicalLibraryDirectory(parent, privateRoot)
            if (root == privateRoot || file.absoluteFile.toPath() != root.resolve(file.name)) {
                refuse(OperationErrorCode.INVALID_INPUT, "selected_acquisition_stage_not_isolated")
            }
            val identity = localLibraryRootKey(root)
            fun requireStageDirectory() {
                if (localLibraryRootKey(root) != identity) throw IOException("Acquisition stage directory changed")
            }
            fun requireStageOwner() {
                checkpoint()
                requireCurrent()
                requireStageDirectory()
            }
            val candidate = root.resolve(file.name).toFile()
            val maximum = RoomLibraryCatalogReader.MAX_PORTABLE_BYTES
            if (root.toFile().usableSpace < maximum) refuse(OperationErrorCode.RESOURCE_LIMIT, "selected_acquisition_stage_capacity")
            requireStageOwner()
            requireVacant(candidate)
            val missing = verifyOriginals(plan, ::requireStageOwner)
            requireStageOwner()
            requireVacant(candidate)
            val schema = RoomLibraryCatalogStage(app).write(plan.snapshot, candidate)
            requireStageOwner()
            val proof = fingerprintClosedLibraryCatalog(candidate, checkpoint)
            val reader = RoomLibraryCatalogReader(app, maximum)
            if (schema != reader.schemaVersion) refuse(OperationErrorCode.INTEGRITY_FAILED, "selected_acquisition_stage_schema_changed")
            try {
                reader.verifyStagedProjection(candidate, plan.snapshot, checkpoint)
            } catch (_: IOException) {
                refuse(OperationErrorCode.INTEGRITY_FAILED, "selected_acquisition_stage_unverified")
            }
            requireStageOwner()
            if (fingerprintClosedLibraryCatalog(candidate, checkpoint) != proof) {
                refuse(OperationErrorCode.INTEGRITY_FAILED, "selected_acquisition_stage_changed")
            }
            requireStageDirectory()
            checkpoint()
            Verified(plan.snapshot, plan.document, plan.addedPages, missing, schema, proof)
        } catch (_: SQLiteFullException) {
            refuse(OperationErrorCode.RESOURCE_LIMIT, "selected_acquisition_stage_capacity")
        } catch (_: SQLiteException) {
            refuse(OperationErrorCode.STORAGE_FAILED, "selected_acquisition_stage_failed")
        } catch (changed: UnexpectedLibraryTip) {
            throw changed
        } catch (lost: LibraryTreeUnavailable) {
            throw lost
        } catch (lost: ExactLibraryWriteAccessUnavailable) {
            throw lost
        } catch (_: IOException) {
            refuse(OperationErrorCode.STORAGE_FAILED, "selected_acquisition_stage_failed")
        } catch (_: SecurityException) {
            refuse(OperationErrorCode.PERMISSION_LOST, "selected_acquisition_stage_unavailable")
        }
    }

    private fun requireVacant(file: File) {
        val path = file.toPath()
        if (!Files.notExists(path, NOFOLLOW_LINKS) || listOf("-journal", "-wal", "-shm").any {
                !Files.notExists(path.resolveSibling(file.name + it), NOFOLLOW_LINKS)
            }) refuse(OperationErrorCode.REVISION_CONFLICT, "selected_acquisition_stage_occupied")
    }

    private fun refuse(code: OperationErrorCode, key: String): Nothing =
        throw RepositoryFailure(OperationError(code, false, key, null))
}
