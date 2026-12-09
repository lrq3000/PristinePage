package app.pristinepage.export

import app.pristinepage.data.model.ExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The visible format chips and the review gate must agree on what this API can verify. */
class ExportFormatChoicesTest {
    @Test fun singlePageOffersJpegThenPngThenPdf() {
        assertEquals(listOf(ExportFormat.JPEG, ExportFormat.PNG, ExportFormat.PDF),
            availableExportFormats(pageCount = 1, sdk = 28))
    }

    @Test fun multiPageOffersTheImageSetThenPngThenPdf() {
        assertEquals(listOf(ExportFormat.IMAGE_ZIP, ExportFormat.PNG, ExportFormat.PDF),
            availableExportFormats(pageCount = 2, sdk = 28))
    }

    @Test fun api26And27KeepTheCurrentEvidenceGateClosed() {
        for (sdk in listOf(26, 27)) {
            assertEquals(listOf(ExportFormat.JPEG), availableExportFormats(pageCount = 1, sdk = sdk))
            assertEquals(listOf(ExportFormat.IMAGE_ZIP), availableExportFormats(pageCount = 2, sdk = sdk))
            assertFalse(exportFormatAllowed(ExportFormat.PNG, pageCount = 1, sdk = sdk))
            assertFalse(exportFormatAllowed(ExportFormat.PDF, pageCount = 1, sdk = sdk))
        }
    }

    @Test fun pngRequiresTheApi28Readback() {
        assertFalse(exportFormatAllowed(ExportFormat.PNG, pageCount = 2, sdk = 27))
        assertTrue(exportFormatAllowed(ExportFormat.PNG, pageCount = 2, sdk = 28))
        assertFalse(exportFormatAllowed(ExportFormat.PDF, pageCount = 2, sdk = 25))
    }
}
