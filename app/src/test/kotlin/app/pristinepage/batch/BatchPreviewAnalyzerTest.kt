package app.pristinepage.batch

import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticGeometryChoice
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
            val row = (y - 40) % 28
            if (row >= 14) continue
            val end = width - 30 - (line % 3) * 20
            for (x in 60 until end) {
                // Flat cap edge and a two-pixel descender variation, matching the device fixture's stronger bottom
                // spread. A 180 rotation reverses which side is flat.
                if (row >= 12 + (x / 3) % 3) continue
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

    private fun half(image: RgbImage): RgbImage {
        val width = image.width
        val height = image.height
        val pixels = ByteArray(width * height * 3)
        for (y in 0 until height) for (x in 0 until width) {
            val sourceX = image.width - 1 - x
            val sourceY = image.height - 1 - y
            val index = (y * width + x) * 3
            pixels[index] = image.getUnsigned(sourceX, sourceY, 0).toByte()
            pixels[index + 1] = image.getUnsigned(sourceX, sourceY, 1).toByte()
            pixels[index + 2] = image.getUnsigned(sourceX, sourceY, 2).toByte()
        }
        return RgbImage(width, height, width * 3, pixels)
    }

    @Test fun syntheticClockwiseRotatedPageIsAnalyzedButNotTurnedWithoutScriptEvidence() = runTest {
        val rotated = upright().use { clockwise(it) }
        val binding = SourceBinding("a".repeat(64), PixelSize(rotated.width, rotated.height), "fixture-srgb-v1")
        val recipe = Recipe(geometry = GeometryRecipe.None(binding))
        val page = EditablePage(DocumentId("00000000-0000-4000-8000-000000000012"), 5, pageId, source,
            7, RecipeCodec.hash(recipe), recipe)
        val analyzer = BatchPreviewAnalyzer(render = { _, request ->
            assertEquals(RenderPurpose.PREVIEW, request.output.purpose)
            assertEquals(AppearanceRecipe.NoneV1, request.recipe.appearance)
            assertEquals(GeometryRecipe.None(binding), request.recipe.geometry)
            RenderResult(request, RenderStatus.OK, rotated, emptyList(), emptyList())
        })
        val analysis = analyzer.analyze(page, AutomaticRecipe.DEFAULT)
        assertTrue(analysis != null)
        assertEquals(0, analysis!!.turns)
        assertFalse(analysis.orientationResolved)
        assertEquals(BatchPageNote.ORIENTATION_AMBIGUOUS, analysis.orientationNote)
        assertThrows(IllegalStateException::class.java) { rotated.getUnsigned(0, 0, 0) }
    }

    @Test fun darkTableSurroundIsCroppedBeforeUnresolvedOrientation() = runTest {
        val table = pageOnTable()
        val rotated = table.use { clockwise(it) }
        val binding = SourceBinding("b".repeat(64), PixelSize(rotated.width, rotated.height), "fixture-srgb-v1")
        val recipe = Recipe(geometry = GeometryRecipe.None(binding))
        val page = EditablePage(DocumentId("00000000-0000-4000-8000-000000000013"), 5, pageId, source,
            7, RecipeCodec.hash(recipe), recipe)
        val analyzer = BatchPreviewAnalyzer(render = { _, request ->
            RenderResult(request, RenderStatus.OK, rotated, emptyList(), emptyList())
        })
        val analysis = analyzer.analyze(page, AutomaticRecipe.DEFAULT)
        assertTrue(analysis != null)
        assertEquals(0, analysis!!.turns)
        assertFalse(analysis.orientationResolved)
        assertEquals(BatchPageNote.ORIENTATION_AMBIGUOUS, analysis.orientationNote)
    }

    @Test fun uprightSyntheticPageResolvesWithoutATurn() = runTest {
        val image = upright()
        val binding = SourceBinding("c".repeat(64), PixelSize(image.width, image.height), "fixture-srgb-v1")
        val recipe = Recipe(geometry = GeometryRecipe.None(binding))
        val page = EditablePage(DocumentId("00000000-0000-4000-8000-000000000014"), 5, pageId, source,
            7, RecipeCodec.hash(recipe), recipe)
        val analyzer = BatchPreviewAnalyzer(render = { _, request ->
            RenderResult(request, RenderStatus.OK, image, emptyList(), emptyList())
        })
        val analysis = analyzer.analyze(page, AutomaticRecipe.DEFAULT)
        assertTrue(analysis != null)
        assertEquals(0, analysis!!.turns)
        assertTrue(analysis.orientationResolved)
        assertNull(analysis.orientationNote)
    }

    @Test fun upsideDownSyntheticPageIsUnresolvedWithoutATurn() = runTest {
        val image = upright().use { half(it) }
        val binding = SourceBinding("d".repeat(64), PixelSize(image.width, image.height), "fixture-srgb-v1")
        val recipe = Recipe(geometry = GeometryRecipe.None(binding))
        val page = EditablePage(DocumentId("00000000-0000-4000-8000-000000000015"), 5, pageId, source,
            7, RecipeCodec.hash(recipe), recipe)
        val analyzer = BatchPreviewAnalyzer(render = { _, request ->
            RenderResult(request, RenderStatus.OK, image, emptyList(), emptyList())
        })
        val analysis = analyzer.analyze(page, AutomaticRecipe.DEFAULT)
        assertTrue(analysis != null)
        assertEquals(0, analysis!!.turns)
        assertFalse(analysis.orientationResolved)
        assertEquals(BatchPageNote.ORIENTATION_UPSIDE_DOWN, analysis.orientationNote)
    }

    private fun pageOnTable(): RgbImage {
        val width = 320
        val height = 416
        val pixels = ByteArray(width * height * 3) { 0x28.toByte() }
        for (y in 40 until 376) for (x in 30 until 290) {
            val index = (y * width + x) * 3
            pixels[index] = 0xFF.toByte(); pixels[index + 1] = 0xFF.toByte(); pixels[index + 2] = 0xFF.toByte()
        }
        for (y in 80 until 360) {
            val line = (y - 80) / 20
            if ((y - 80) % 20 >= 10) continue
            // Ragged right edges let the detector identify the left-hand line start; a fully justified block
            // would be ambiguous under the conservative direction gate.
            val end = 270 - (line % 3) * 12
            for (x in 70 until end) {
                val index = (y * width + x) * 3
                pixels[index] = 0; pixels[index + 1] = 0; pixels[index + 2] = 0
            }
        }
        return RgbImage(width, height, width * 3, pixels)
    }

    @Test fun neuralProposalIsCarriedDetachedAndUnavailableIsNotPretended() = runTest {
        val rotated = upright().use { clockwise(it) }
        val binding = SourceBinding("a".repeat(64), PixelSize(rotated.width, rotated.height), "fixture-srgb-v1")
        val recipe = Recipe(geometry = GeometryRecipe.None(binding))
        val page = EditablePage(DocumentId("00000000-0000-4000-8000-000000000012"), 5, pageId, source,
            7, RecipeCodec.hash(recipe), recipe)
        val quad = QuadPx(PointPx(.1, .1), PointPx(.9, .1), PointPx(.9, .9), PointPx(.1, .9))
        val analyzer = BatchPreviewAnalyzer(
            render = { _, request -> RenderResult(request, RenderStatus.OK, rotated, emptyList(), emptyList()) },
            neural = NeuralQuadProbe { NeuralProbe(available = true, quad = quad) },
        )
        val analysis = analyzer.analyze(page, AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.NEURAL_DOC_QUAD))
        assertEquals(quad, analysis!!.neuralQuad)
        assertEquals(false, analysis.neuralUnavailable)
    }
}
