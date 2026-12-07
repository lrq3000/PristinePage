package app.pristinepage.image.export

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.BezierContour
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.image.decode.DecodeAdmission
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.image.render.GeometryEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Admission regression for the protected GC-only named JPEG path. */
class AlbumArtifactEncoderAdmissionTest {
    private val source = SourceBinding("a".repeat(64), PixelSize(4000, 3000), "srgb-v1")
    private val full = QuadPx(PointPx(0.0, 0.0), PointPx(1.0, 0.0), PointPx(1.0, 1.0), PointPx(0.0, 1.0))
    private val appearance = AppearanceRecipe.ProviderAppearanceV1(
        GcdrNetGc.PROVIDER_ID, GcdrNetGc.CONTRACT_VERSION, GcdrNetGc.ASSET_SHA256,
        GcdrNetGc.VARIANT_ID, GcdrNetGc.PROFILE_SHA256, GcdrNetGc.MEDIUM,
    )

    private fun recipe(geometry: GeometryRecipe): Recipe = Recipe(geometry = geometry, appearance = appearance)
    private fun appearanceCharge(): Long =
        maxOf(GcdrNetGc.streamedWorkspaceBytes(4000, 3000), 9L * 12_000_000) + 65_536L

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
        val peak = AlbumArtifactEncoder.providerJpegPeakBytes(
            size, 4_000_000L, size, 1, appearanceCharge(), size,
        )
        assertTrue("The settled full-resolution export must fit the ordinary 192 MiB ledger: $peak", peak <= 192L * 1024 * 1024)
        assertTrue("The appearance peak must include the retained raster: $peak", peak >= retained + appearanceCharge())
    }

    @Test
    fun onlyExactNoneZeroTurnFullFrameUsesTheSettledAdmission() {
        val exact = recipe(GeometryRecipe.None(source))
        assertTrue(AlbumArtifactEncoder.providerFullFrame(exact, PixelSize(4000, 3000), PixelSize(4000, 3000)))
        assertTrue(AlbumArtifactEncoder.providerJpegPeakBytes(
            PixelSize(4000, 3000), 1_000_000L, PixelSize(4000, 3000), 1,
            appearanceCharge(), PixelSize(4000, 3000), fullFrame = true,
        ) <= 192L * 1024 * 1024)

        // A 180-degree None, Perspective, Manual and Bezier page at the same
        // source size must not use the settled branch: the coordinator runs the
        // generic decode-plus-geometry path for each.
        val turned = recipe(GeometryRecipe.None(source, outputQuarterTurns = 2))
        val perspective = recipe(GeometryRecipe.Perspective(source, full))
        val manual = recipe(GeometryRecipe.ManualCurve(source, full))
        val bezier = recipe(GeometryRecipe.Bezier(source, BezierContour.straight(full)))
        for ((name, request) in listOf(
            "180-degree None" to turned,
            "Perspective" to perspective,
            "Manual" to manual,
            "Bezier" to bezier,
        )) {
            assertFalse("$name must not use the exact full-frame branch",
                AlbumArtifactEncoder.providerFullFrame(request, PixelSize(4000, 3000), PixelSize(4000, 3000)))
            val geometryCharge = GeometryEngine.ordinaryCharge(request.geometry, PixelSize(4000, 3000))
            val peak = AlbumArtifactEncoder.providerJpegPeakBytes(
                PixelSize(4000, 3000), 1_000_000L, PixelSize(4000, 3000), 1,
                appearanceCharge(), PixelSize(4000, 3000), fullFrame = false, genericGeometryCharge = geometryCharge,
            )
            assertTrue("$name must refuse at the ordinary ledger: $peak", peak > 192L * 1024 * 1024)
        }
    }

    @Test
    fun cameraSourceAtFourThousandTargetRefusesBeforeFreeze() {
        val camera = SourceBinding("c".repeat(64), PixelSize(4032, 3024), "srgb-v1")
        val request = recipe(GeometryRecipe.None(camera))
        val output = PixelSize(4000, 3000)
        assertFalse("A 4032x3024 source at 4000x3000 is not the exact full-frame branch",
            AlbumArtifactEncoder.providerFullFrame(request, output, PixelSize(4032, 3024)))
        val geometryCharge = GeometryEngine.ordinaryCharge(request.geometry, output)
        val peak = AlbumArtifactEncoder.providerJpegPeakBytes(
            output, 1_000_000L, PixelSize(4032, 3024), 1,
            appearanceCharge(), PixelSize(4032, 3024), fullFrame = false, genericGeometryCharge = geometryCharge,
        )
        assertTrue("The camera-source boundary must refuse before freeze: $peak", peak > 192L * 1024 * 1024)
    }

    @Test fun genericGeometryChargeIsIncludedAndIsolated() {
        val output = PixelSize(1024, 768)
        val source = PixelSize(4000, 3000)
        val geometry = GeometryRecipe.None(SourceBinding("d".repeat(64), source, "srgb-v1"))
        val classical = Recipe(geometry = geometry)
        val geometryCharge = GeometryEngine.ordinaryCharge(geometry, output)
        val appearanceCharge = AppearanceEngine.ordinaryCharge(classical, output, null)
        val classicalWithout = AlbumArtifactEncoder.classicalJpegPeakBytes(output, 1_000_000L, source, 1, 0L, appearanceCharge)
        val classicalWith = AlbumArtifactEncoder.classicalJpegPeakBytes(output, 1_000_000L, source, 1, geometryCharge, appearanceCharge)
        assertEquals("Classical admission must include exactly the geometry charge", geometryCharge, classicalWith - classicalWithout)
        val fullOutput = PixelSize(4000, 3000)
        val fullGeometry = GeometryEngine.ordinaryCharge(geometry, fullOutput)
        val fullAppearance = AppearanceEngine.ordinaryCharge(classical, fullOutput, null)
        val fullPeak = AlbumArtifactEncoder.classicalJpegPeakBytes(
            fullOutput, 1_000_000L, source, 1, fullGeometry, fullAppearance,
        )
        val expectedFullPeak = DecodeAdmission.estimate(1_000_000L, fullOutput.width.toLong(), fullOutput.height.toLong(), 1).bytes +
            fullGeometry + fullAppearance
        assertEquals("The 12 MP production peak must include the exact decode, geometry and appearance charges",
            expectedFullPeak, fullPeak)
        assertTrue("The 12 MP classical generic path must refuse the ordinary ledger", fullPeak > 192L * 1024 * 1024)

        val providerWithout = AlbumArtifactEncoder.providerJpegPeakBytes(
            output, 1_000_000L, source, 1, appearanceCharge, source, fullFrame = false, genericGeometryCharge = 0L,
        )
        val providerWith = AlbumArtifactEncoder.providerJpegPeakBytes(
            output, 1_000_000L, source, 1, appearanceCharge, source, fullFrame = false, genericGeometryCharge = geometryCharge,
        )
        assertEquals("Provider generic admission must include exactly the geometry charge", geometryCharge, providerWith - providerWithout)
    }

    /**
     * The pathological compressed-JPEG cap is a strict-reader/disk bound, not a
     * RAM reservation. A 3072x2304 NORMAL classical page must be admitted from
     * its decode, geometry and appearance peaks, with the actual closed file
     * length charged later by the verifier. The geometry term must still be
     * exactly present in the production admission helper.
     */
    @Test fun sevenMegapixelClassicalAdmissionFitsAndIncludesGeometryExactly() {
        val size = PixelSize(3072, 2304)
        val geometry = GeometryRecipe.None(SourceBinding("e".repeat(64), size, "srgb-v1"))
        val recipe = Recipe(geometry = geometry)
        val geometryCharge = GeometryEngine.ordinaryCharge(geometry, size)
        val appearanceCharge = AppearanceEngine.ordinaryCharge(recipe, size, null)
        val without = AlbumArtifactEncoder.classicalJpegPeakBytes(size, 4_000_000L, size, 1, 0L, appearanceCharge)
        val with = AlbumArtifactEncoder.classicalJpegPeakBytes(size, 4_000_000L, size, 1, geometryCharge, appearanceCharge)
        assertEquals("The isolated geometry term must be exact", geometryCharge, with - without)
        assertTrue("7.08 MP NORMAL classical admission must fit the 192 MiB ledger: $with", with <= 192L * 1024 * 1024)
    }

    /** Full-frame settlement is legal only when execution and admission share one accounting ledger. */
    @Test fun fullFrameAdmissionRequiresTheCoordinatorLedger() {
        val size = PixelSize(4000, 3000)
        val exact = recipe(GeometryRecipe.None(source))
        val budget = ImageAllocationBudget(192L * 1024 * 1024)
        val unrelated = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult = error("not used")
        }
        assertFalse("A non-coordinator renderer cannot authorize the settled formula",
            AlbumArtifactEncoder.fullFrameAdmission(exact, size, size, unrelated, budget))
        assertFalse("A different ledger cannot authorize the settled formula",
            AlbumArtifactEncoder.fullFrameAdmission(exact, size, size, null, budget))
    }
}
