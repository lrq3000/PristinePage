package app.pristinepage.data

import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.data.model.AlbumExportNames
import app.pristinepage.data.model.AlbumExportScope
import app.pristinepage.data.model.ExportFormat
import app.pristinepage.data.model.ExportSettings
import app.pristinepage.data.model.JpegChromaPolicy
import app.pristinepage.data.model.JpegSampling
import app.pristinepage.data.model.JpegSettings
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.PageOutputSettings
import app.pristinepage.data.model.PdfMarginRule
import app.pristinepage.data.model.PdfPageRule
import app.pristinepage.data.model.PdfSettings
import app.pristinepage.data.repository.NamedAlbumExports
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Reviewed names and container MIME for the PNG image-set format. */
class AlbumExportNamesTest {
    private fun page(id: String) = PageOutputSettings(
        PageId(id), OutputSpec(PixelSize(3, 2), RenderPurpose.EXPORT),
    )

    private fun settings(pages: List<PageOutputSettings>, format: ExportFormat = ExportFormat.PNG,
        jpeg: JpegSettings? = null) = ExportSettings(
        format, pages, null, jpeg, emptyList(),
        AlbumExportScope("Report", pages.indices.map { it + 1 }),
    )

    @Test fun singlePngIsADirectImageAndMultiPagePngIsAnOrderedArchive() {
        val single = AlbumExportNames(AlbumExportScope("Report", listOf(2)))
        assertEquals("Report_2.png", single.file(ExportFormat.PNG))
        assertEquals(listOf("Report_2.png"), single.pngs)

        val multi = AlbumExportNames(AlbumExportScope("Report", listOf(1, 3)))
        assertEquals(listOf("Report_1.png", "Report_3.png"), multi.pngs)
        // The container is a ZIP for an ordered multi-page image set; each
        // member keeps the reviewed album position and PNG extension.
        assertEquals("Report.zip", multi.file(ExportFormat.PNG))
        assertEquals("Report_1.jpg", multi.jpegs.first())
        assertEquals("Report_3.jpg", multi.jpegs.last())
    }

    @Test fun pngSettingsAcceptAReviewedAlbumScopeAndRejectJpegOptions() {
        val pages = listOf(page("aaaaaaaa-aaaa-4aaa-8aaa-000000000001"),
            page("aaaaaaaa-aaaa-4aaa-8aaa-000000000002"))
        settings(pages)
        assertThrows(IllegalArgumentException::class.java) {
            settings(pages, jpeg = JpegSettings(92, "android_bitmap", 1,
                JpegChromaPolicy.PLATFORM_VERIFIED, JpegSampling.YUV420))
        }
    }

    @Test fun pngMimeStatesTheActualSingleImageOrArchiveContainer() {
        val one = settings(listOf(page("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")))
        assertEquals("image/png", NamedAlbumExports.mime(one))
        val two = settings(listOf(page("aaaaaaaa-aaaa-4aaa-8aaa-000000000001"),
            page("aaaaaaaa-aaaa-4aaa-8aaa-000000000002")))
        assertEquals("application/zip", NamedAlbumExports.mime(two))
        assertEquals("image/jpeg", NamedAlbumExports.mime(settings(two.pages.take(1), ExportFormat.JPEG,
            JpegSettings(92, "android_bitmap", 1, JpegChromaPolicy.PLATFORM_VERIFIED, JpegSampling.YUV420))))
        val pdf = PdfSettings(PdfPageRule.IMAGE_ASPECT, 144.0, PdfMarginRule.NONE, 0.0,
            "android_pdfdocument", 1, 1)
        assertEquals("application/pdf", NamedAlbumExports.mime(ExportSettings(
            ExportFormat.PDF, two.pages, pdf, null, emptyList(),
            AlbumExportScope("Report", listOf(1, 2)),
        )))
    }
}
