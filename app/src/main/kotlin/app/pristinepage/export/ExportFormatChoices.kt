package app.pristinepage.export

import app.pristinepage.data.model.ExportFormat

/**
 * The formats this build can actually encode and verify on [sdk]. The first
 * entry is the reviewed default. PNG uses a direct `.png` for one page and an
 * ordered ZIP of `.png` members for multiple pages; the dialog label and the
 * artifact MIME state that container rather than presenting it as JPEG.
 *
 * PDF pixel readback uses the platform PdfRenderer path on API 26+, and PNG
 * uses the strict writer with ImageDecoder on API 28+ or BitmapFactory on API
 * 26/27. Keeping this list pure makes the visible gate and the encoder gate
 * independently testable.
 */
internal fun availableExportFormats(pageCount: Int, sdk: Int): List<ExportFormat> = buildList {
    add(if (pageCount == 1) ExportFormat.JPEG else ExportFormat.IMAGE_ZIP)
    if (sdk >= 26) add(ExportFormat.PNG)
    if (sdk >= 26) add(ExportFormat.PDF)
}

/** Whether the current review may switch to [format] without bypassing the visible gate. */
internal fun exportFormatAllowed(format: ExportFormat, pageCount: Int, sdk: Int): Boolean =
    format in availableExportFormats(pageCount, sdk)
