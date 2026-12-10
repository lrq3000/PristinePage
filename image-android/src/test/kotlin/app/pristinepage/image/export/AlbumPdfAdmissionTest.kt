package app.pristinepage.image.export

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PdfMarginRule
import app.pristinepage.data.model.PdfPageRule
import app.pristinepage.data.model.PdfSettings
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumPdfAdmissionTest {
    @Test fun aSmallMixedAspectRequestIsAdmittedWithinTheMeasuredEnvelope() {
        val ledger = ImageAllocationBudget(64L * 1024 * 1024)
        val writer = AlbumPdf(ledger)
        // Admission is pure; it does not reserve until prepare builds the writer.
        writer.check(listOf(PixelSize(120, 80), PixelSize(60, 100)), AlbumPdf.DEFAULT)
        assertEquals(0L, ledger.usedBytes)
    }

    @Test fun sixCompactPagesExceedTheMeasuredAggregateEnvelope() {
        val ledger = ImageAllocationBudget(192L * 1024 * 1024)
        val writer = AlbumPdf(ledger)
        // Six 4:3/3:4 COMPACT pages total 4,718,592 px, above the measured
        // 2,097,152 px boundary. The cap is explicit, not an allocation surprise.
        val sizes = List(3) { listOf(PixelSize(1024, 768), PixelSize(768, 1024)) }.flatten()
        val failure = assertThrows(RepositoryFailure::class.java) { writer.check(sizes, AlbumPdf.DEFAULT) }
        assertEquals(OperationErrorCode.RESOURCE_LIMIT, failure.error.code)
        assertEquals("export_pdf_envelope", failure.error.safeMessageKey)
        assertEquals(0L, ledger.usedBytes)
    }

    @Test fun aPageAboveTheMeasuredEdgeIsRefusedBeforeAllocation() {
        val ledger = ImageAllocationBudget(192L * 1024 * 1024)
        val writer = AlbumPdf(ledger)
        val failure = assertThrows(RepositoryFailure::class.java) { writer.check(listOf(PixelSize(1441, 1)), AlbumPdf.DEFAULT) }
        assertEquals(OperationErrorCode.RESOURCE_LIMIT, failure.error.code)
        assertEquals("export_pdf_envelope", failure.error.safeMessageKey)
        assertEquals(0L, ledger.usedBytes)
    }

    @Test fun aRequestThatDoesNotFitTheCurrentLedgerIsRefused() {
        val ledger = ImageAllocationBudget(1)
        val writer = AlbumPdf(ledger)
        val failure = assertThrows(RepositoryFailure::class.java) { writer.check(listOf(PixelSize(120, 80)), AlbumPdf.DEFAULT) }
        assertEquals(OperationErrorCode.RESOURCE_LIMIT, failure.error.code)
        assertEquals("export_pdf_budget", failure.error.safeMessageKey)
        assertEquals(0L, ledger.usedBytes)
    }

    @Test fun aDifferentPdfProfileIsRefused() {
        val ledger = ImageAllocationBudget(64L * 1024 * 1024)
        val writer = AlbumPdf(ledger)
        val other = PdfSettings(PdfPageRule.A4_PORTRAIT, 144.0, PdfMarginRule.NONE, 0.0, "android_pdfdocument", 1, 1)
        val failure = assertThrows(RepositoryFailure::class.java) { writer.check(listOf(PixelSize(120, 80)), other) }
        assertEquals(OperationErrorCode.UNSUPPORTED_FORMAT, failure.error.code)
        assertEquals("export_pdf_profile_invalid", failure.error.safeMessageKey)
        assertEquals(0L, ledger.usedBytes)
    }

    @Test fun pdfReadbackEvidenceGateIsExplicitAndIndependentlyTestable() {
        val ledger = ImageAllocationBudget(64L * 1024 * 1024)
        // PdfRenderer exists from API 21; the supported minimum is API 26 and
        // the host-testable gate also rejects an older level.
        assertFalse(AlbumPdf(ledger, { 25 }).readbackSupported)
        assertTrue(AlbumPdf(ledger, { 26 }).readbackSupported)
        assertTrue(AlbumPdf(ledger, { 27 }).readbackSupported)
        assertTrue(AlbumPdf(ledger, { 28 }).readbackSupported)
        assertEquals(0L, ledger.usedBytes)
    }
}
