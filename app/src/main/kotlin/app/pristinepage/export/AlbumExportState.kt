package app.pristinepage.export

import android.content.Intent
import app.pristinepage.R
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.ExportFormat
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.NamedExportDisposition
import app.pristinepage.data.repository.NamedExportTicket
import app.pristinepage.image.export.AlbumJpegQuality
import app.pristinepage.library.AlbumExportReview

internal enum class ExportSize(val edge: Int?) { NORMAL(null), COMPACT(1024), SMALL(640) }
internal enum class ExportNotice { SAVED, SENT_WITHOUT_READBACK, NEEDS_VERIFICATION, PARTIAL_OUTPUT, CHOOSER_OPEN_FAILED, STOPPED_SHARING, RETIREMENT_PENDING }
internal data class ExportPagePlan(val page: EditablePage, val position: Int)
internal data class AlbumExportFailure(val code: OperationErrorCode, val diskCapacity: Boolean = false)

internal data class AlbumExportState(
    val review: AlbumExportReview? = null,
    val visible: Boolean = false,
    val pages: List<ExportPagePlan> = emptyList(),
    val format: ExportFormat? = null,
    val size: ExportSize = ExportSize.COMPACT,
    val quality: AlbumJpegQuality = AlbumJpegQuality.BALANCED,
    val filename: String? = null,
    val busy: Boolean = false,
    val waitingForTarget: Boolean = false,
    val publicationId: String? = null,
    val error: AlbumExportFailure? = null,
    val notice: ExportNotice? = null,
    val disposition: NamedExportDisposition? = null,
    val retainedTicket: NamedExportTicket? = null,
    val reenteredFromAnotherAlbum: Boolean = false,
    val shared: Boolean = false,
    val launch: Intent? = null,
) {
    val canEdit: Boolean get() = visible && review != null && !busy && !waitingForTarget &&
        filename == null && retainedTicket == null && !reenteredFromAnotherAlbum

    val canCancel: Boolean get() = visible && !waitingForTarget && filename == null &&
        (busy || retainedTicket != null) && disposition !in setOf(
            NamedExportDisposition.READY, NamedExportDisposition.CANCELED, NamedExportDisposition.FAILED,
        )

    val earlierAlbumTitle: String? get() = review?.albumTitle.takeIf { retainedTicket != null || reenteredFromAnotherAlbum }

    val errorMessageResource: Int? get() = error?.let { failure ->
        when (failure.code) {
            OperationErrorCode.RESOURCE_LIMIT ->
                if (failure.diskCapacity) R.string.album_export_disk_capacity else R.string.error_resource_limit
            OperationErrorCode.INTEGRITY_FAILED -> R.string.album_export_verify_failed.takeIf { filename == null }
            else -> null
        }
    }

    fun withFailure(failure: Exception): AlbumExportState = copy(error = when (failure) {
        // Only this exact resource-limit reason changes the guidance. The dialog never receives an error key or exception message.
        is RepositoryFailure -> AlbumExportFailure(failure.error.code,
            diskCapacity = failure.error.code == OperationErrorCode.RESOURCE_LIMIT &&
                failure.error.safeMessageKey == "named_export_disk_capacity")
        is SecurityException -> AlbumExportFailure(OperationErrorCode.PERMISSION_LOST)
        is IllegalArgumentException -> AlbumExportFailure(OperationErrorCode.INVALID_INPUT)
        else -> AlbumExportFailure(OperationErrorCode.STORAGE_FAILED)
    })

    fun dismiss(): AlbumExportState = when {
        busy || waitingForTarget -> this
        retainedTicket != null -> copy(visible = false)
        else -> AlbumExportState()
    }

    fun resumeRetained(fromAlbum: DocumentId): AlbumExportState = if (retainedTicket == null) this else copy(
        visible = true, reenteredFromAnotherAlbum = review?.documentId != fromAlbum,
    )
}
