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
}
