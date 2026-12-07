package app.pristinepage.image.export

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.recipe.GcdrNetGc
import org.junit.Assert.assertTrue
import org.junit.Test

/** Admission regression for the protected GC-only named JPEG path. */
class AlbumArtifactEncoderAdmissionTest {
    @Test
    fun compactOutputStillChargesTheFullSourceDecode() {
        val output = PixelSize(1024, 768)
        val appearance = GcdrNetGc.workspaceBytes(output.width, output.height)
        val peak = AlbumArtifactEncoder.providerJpegPeakBytes(
            output, 4_000_000L, PixelSize(4000, 3000), 1, appearance,
        )
        assertTrue("A 12 MP source at COMPACT must exceed the idle 192 MiB ledger", peak > 192L * 1024 * 1024)
        assertTrue("The full-source decode must dominate the output-only charge", peak >= appearance + 3L * output.pixelCount)
    }

    @Test
    fun fullResolutionProviderExportFitsTheOrdinaryLedgerAfterStageSettlement() {
        val size = PixelSize(4000, 3000)
        val retained = 3L * size.pixelCount
        val appearanceCharge = maxOf(
            GcdrNetGc.streamedWorkspaceBytes(size.width, size.height),
            9L * size.pixelCount,
        ) + 65_536L
        val peak = AlbumArtifactEncoder.providerJpegPeakBytes(
            size, 4_000_000L, size, 1, appearanceCharge, size,
        )
        assertTrue("The settled full-resolution export must fit the ordinary 192 MiB ledger: $peak", peak <= 192L * 1024 * 1024)
        assertTrue("The appearance peak must include the retained raster: $peak", peak >= retained + appearanceCharge)
    }
}
