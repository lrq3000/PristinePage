package app.pristinepage.image.export

import app.pristinepage.image.decode.ImageAllocationBudget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** API 26/27 use the BitmapFactory fallback; API 28+ keeps ImageDecoder. */
class JpegReadbackGateTest {
    @Test fun jpegReadbackAdmitsTheMinimumApiButRejectsAnOlderLevel() {
        val budget = ImageAllocationBudget(64L * 1024 * 1024)
        assertFalse(AlbumJpeg(budget, { 25 }).readbackSupported)
        assertTrue(AlbumJpeg(budget, { 26 }).readbackSupported)
        assertTrue(AlbumJpeg(budget, { 27 }).readbackSupported)
        assertTrue(AlbumJpeg(budget, { 28 }).readbackSupported)
        org.junit.Assert.assertEquals(0L, budget.usedBytes)
    }
}
