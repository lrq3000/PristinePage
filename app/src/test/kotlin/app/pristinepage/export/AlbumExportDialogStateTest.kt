package app.pristinepage.export

import app.pristinepage.R
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.DocumentSummary
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.NamedExportDisposition
import app.pristinepage.data.repository.NamedExportTicket
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.library.AlbumExportReview
import org.junit.Assert.*
import org.junit.Test

class AlbumExportDialogStateTest {
    private val ticket = NamedExportTicket(LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000001", 1),
        JobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000011"))

    @Test fun readyButUnreopenableCanCloseWithoutLosingItsTicketOrOfferingGenerate() {
        assertCloseAndReturn(NamedExportDisposition.READY, OperationErrorCode.INTEGRITY_FAILED, canCancel = false)
    }

    @Test fun persistentUnsettledCancelCanCloseWithoutLosingItsTicketOrOfferingGenerate() {
        assertCloseAndReturn(NamedExportDisposition.UNSETTLED, OperationErrorCode.STORAGE_FAILED, canCancel = true)
    }

    @Test fun terminalRetainedTicketOffersCheckButNotADeadCancelAction() {
        assertCloseAndReturn(NamedExportDisposition.CANCELED, OperationErrorCode.CANCELED, canCancel = false)
        assertCloseAndReturn(NamedExportDisposition.FAILED, OperationErrorCode.PROCESSING_FAILED, canCancel = false)
    }

    @Test fun diskCapacityRefusalRoutesToFreeDeviceStorageWithoutReadyOrDelivery() {
        val disk = RepositoryFailure(OperationError(OperationErrorCode.RESOURCE_LIMIT,
            false, "named_export_disk_capacity", null))
        assertRefusalMessage(disk, "album_export_disk_capacity")
    }

    @Test fun allocationRefusalStillRoutesToThePageAndMemoryRemedy() {
        val failure = assertThrows(RepositoryFailure::class.java) {
            ImageAllocationBudget(1).reserve(2).close()
        }
        assertEquals("image_allocation_limit", failure.error.safeMessageKey)
        assertRefusalMessage(failure, "error_resource_limit")
    }

    @Test fun onlyTheExactDiskReasonOnAResourceRefusalSelectsTheDiskRemedy() {
        val unknown = RepositoryFailure(OperationError(OperationErrorCode.RESOURCE_LIMIT,
            false, "named_export_disk_capacity_extra", null))
        assertRefusalMessage(unknown, "error_resource_limit")
        val wrongCode = AlbumExportState().withFailure(RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED,
            false, "named_export_disk_capacity", null)))
        assertNull(wrongCode.errorMessageResource)
    }

    private fun assertRefusalMessage(failure: RepositoryFailure, expectedKey: String) {
        val refused = AlbumExportState(visible = true).withFailure(failure)
        val resource = checkNotNull(refused.errorMessageResource)
        val actualKey = R.string::class.java.fields.single { it.type == Int::class.javaPrimitiveType && it.getInt(null) == resource }.name
        assertEquals(expectedKey, actualKey)
        assertNull(refused.filename)
        assertNull(refused.disposition)
        assertNull(refused.retainedTicket)
        assertNull(refused.launch)
        assertNull(refused.notice)
    }

    private fun assertCloseAndReturn(disposition: NamedExportDisposition, error: OperationErrorCode, canCancel: Boolean) {
        val album = DocumentSummary(DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000022"), "Synthetic", 1, 1, false)
        val page = DocumentPage(PageId("aaaaaaaa-aaaa-4aaa-8aaa-000000000033"),
            SourceId("aaaaaaaa-aaaa-4aaa-8aaa-000000000044"), 1, 0)
        val review = checkNotNull(AlbumExportReview.prepare(DocumentOverview(album, listOf(page)), null))
        val fresh = AlbumExportState(review = review, visible = true)
        assertTrue(fresh.canEdit)
        val blocked = fresh.copy(retainedTicket = ticket, disposition = disposition, error = AlbumExportFailure(error))
        val closed = blocked.dismiss()
        assertFalse(closed.visible)
        assertEquals(ticket, closed.retainedTicket)
        assertFalse(closed.canEdit)

        val returned = closed.resumeRetained(review.documentId)
        assertTrue(returned.visible)
        assertEquals(ticket, returned.retainedTicket)
        assertEquals(disposition, returned.disposition)
        assertEquals(error, returned.error?.code)
        assertSame(review, returned.review)
        assertFalse(returned.canEdit)
        assertEquals(canCancel, returned.canCancel)
        assertEquals(review.albumTitle, returned.earlierAlbumTitle)
        assertFalse(returned.reenteredFromAnotherAlbum)

        val differentAlbum = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000055")
        val redirected = closed.resumeRetained(differentAlbum)
        assertTrue(redirected.reenteredFromAnotherAlbum)
        assertEquals("Synthetic", redirected.earlierAlbumTitle)
        assertEquals(ticket, redirected.retainedTicket)
        assertFalse(redirected.canEdit)
        val settled = redirected.copy(retainedTicket = null, disposition = NamedExportDisposition.CANCELED)
        assertEquals("Synthetic", settled.earlierAlbumTitle)
        assertFalse(settled.canEdit)
    }
}
