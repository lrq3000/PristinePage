package app.pristinepage.batch

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SourceId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchPreviewAnalyzerTest {
    private val source = SourceId("00000000-0000-4000-8000-000000000010")
    private val pageId = PageId("00000000-0000-4000-8000-000000000011")

    private fun upright(): RgbImage {
        val width = 240
        val height = 320
        val pixels = ByteArray(width * height * 3) { 0xFF.toByte() }
        for (y in 40 until 300) {
            val line = (y - 40) / 28
            if ((y - 40) % 28 >= 12) continue
            val end = width - 30 - (line % 3) * 20
            for (x in 60 until end) {
                val index = (y * width + x) * 3
                pixels[index] = 0
                pixels[index + 1] = 0
                pixels[index + 2] = 0
            }
        }
        return RgbImage(width, height, width * 3, pixels)
    }

    private fun clockwise(image: RgbImage): RgbImage {
        val width = image.height
        val height = image.width
        val pixels = ByteArray(width * height * 3)
        for (y in 0 until height) for (x in 0 until width) {
            val sourceX = y
            val sourceY = image.height - 1 - x
            val index = (y * width + x) * 3
            pixels[index] = image.getUnsigned(sourceX, sourceY, 0).toByte()
            pixels[index + 1] = image.getUnsigned(sourceX, sourceY, 1).toByte()
            pixels[index + 2] = image.getUnsigned(sourceX, sourceY, 2).toByte()
        }
        return RgbImage(width, height, width * 3, pixels)
    }

    @Test fun syntheticClockwiseRotatedPageIsDetectedBeforeGeometryAndRecipeWork() = runTest {
        val rotated = upright().use { clockwise(it) }
        val binding = SourceBinding("a".repeat(64), PixelSize(rotated.width, rotated.height), "fixture-srgb-v1")
        val recipe = Recipe(geometry = GeometryRecipe.None(binding))
        val page = EditablePage(DocumentId("00000000-0000-4000-8000-000000000012"), 5, pageId, source,
            7, RecipeCodec.hash(recipe), recipe)
        val analyzer = BatchPreviewAnalyzer(render = { _, request ->
            RenderResult(request, RenderStatus.OK, rotated, emptyList(), emptyList())
        })
        val analysis = analyzer.analyze(page, AutomaticRecipe.DEFAULT)
        assertTrue(analysis != null)
        assertEquals(3, analysis!!.turns)
        assertTrue(analysis.orientationConfident)
        assertEquals(null, analysis.orientationNote)
    }
}
