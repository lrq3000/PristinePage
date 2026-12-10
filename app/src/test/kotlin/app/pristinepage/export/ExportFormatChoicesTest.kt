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

    @Test fun api26And27OfferAllThreeReadbackFormats() {
        for (sdk in listOf(26, 27)) {
            assertEquals(listOf(ExportFormat.JPEG, ExportFormat.PNG, ExportFormat.PDF),
                availableExportFormats(pageCount = 1, sdk = sdk))
            assertEquals(listOf(ExportFormat.IMAGE_ZIP, ExportFormat.PNG, ExportFormat.PDF),
                availableExportFormats(pageCount = 2, sdk = sdk))
            assertTrue(exportFormatAllowed(ExportFormat.PNG, pageCount = 1, sdk = sdk))
            assertTrue(exportFormatAllowed(ExportFormat.PDF, pageCount = 1, sdk = sdk))
        }
    }

    @Test fun allReadbackFormatsRequireTheMinimumApi() {
        assertFalse(exportFormatAllowed(ExportFormat.PNG, pageCount = 2, sdk = 25))
        assertFalse(exportFormatAllowed(ExportFormat.PDF, pageCount = 2, sdk = 25))
        assertTrue(exportFormatAllowed(ExportFormat.PNG, pageCount = 2, sdk = 26))
        assertTrue(exportFormatAllowed(ExportFormat.PDF, pageCount = 2, sdk = 26))
    }
}
