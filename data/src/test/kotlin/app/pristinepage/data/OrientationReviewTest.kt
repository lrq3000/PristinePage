package app.pristinepage.data

import app.pristinepage.core.ocr.OcrError
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.repository.canceledOrientationRequiresReview
import app.pristinepage.data.repository.orientationProofClears
import app.pristinepage.data.repository.orientationSignature
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure proof rules for the durable orientation stop; no database or device state is involved. */
class OrientationReviewTest {
    private val binding = SourceBinding("a".repeat(64), PixelSize(3, 2), "srgb-v1")
    private val base = Recipe(geometry = GeometryRecipe.None(binding))
    private val appearance = base.copy(appearance = AppearanceRecipe.PaperGainV1())

    @Test fun signatureContainsOnlyTheNormalizedOutputTurn() {
        assertTrue(orientationSignature(base).endsWith(":turns=0"))
        assertTrue(orientationSignature(appearance).endsWith(":turns=0"))
        assertTrue(orientationSignature(base.copy(geometry = base.geometry.withOutputQuarterTurns(3))).endsWith(":turns=3"))
    }

    @Test fun unchangedRecipeHashNeverReleasesEvenWhenTheSignatureFormatChanged() {
        val hash = RecipeCodec.hash(base)
        assertFalse(orientationProofClears(hash, "legacy-geometry-toString", base, hash))
        assertFalse(orientationProofClears(hash, orientationSignature(base), base, hash))
    }

    @Test fun colorAndCropChangesDoNotReleaseTheStop() {
        val hash = RecipeCodec.hash(base)
        val appearanceHash = RecipeCodec.hash(appearance)
        assertFalse(orientationProofClears(hash, orientationSignature(base), appearance, appearanceHash))

        val quad = QuadPx(PointPx(0.0, 0.0), PointPx(1.0, 0.0), PointPx(1.0, 1.0), PointPx(0.0, 1.0))
        val cropped = Recipe(geometry = GeometryRecipe.Perspective(binding, quad))
        val narrower = Recipe(geometry = GeometryRecipe.Perspective(
            binding, QuadPx(PointPx(0.0, 0.0), PointPx(0.9, 0.0), PointPx(0.9, 1.0), PointPx(0.0, 1.0)),
        ))
        assertFalse(orientationProofClears(RecipeCodec.hash(cropped), orientationSignature(cropped), narrower,
            RecipeCodec.hash(narrower)))
    }

    @Test fun anOutputTurnChangeIsTheOnlyRecipeProof() {
        val hash = RecipeCodec.hash(base)
        val turned = base.copy(geometry = base.geometry.withOutputQuarterTurns(1))
        assertTrue(orientationProofClears(hash, orientationSignature(base), turned, RecipeCodec.hash(turned)))
        val legacy = base.copy(geometry = base.geometry.withOutputQuarterTurns(2))
        assertFalse(orientationProofClears(hash, "legacy", legacy, RecipeCodec.hash(legacy)))
    }

    @Test fun legacyCanceledOrientationNeedsReviewUntilTheTurnChangesOrHistoryIsMissing() {
        val turned = base.copy(geometry = base.geometry.withOutputQuarterTurns(1))
        assertTrue(canceledOrientationRequiresReview("CANCELED", OcrError.ORIENTATION_UNRESOLVED.name, base, base))
        assertFalse(canceledOrientationRequiresReview("CANCELED", OcrError.ORIENTATION_UNRESOLVED.name, base, turned))
        assertTrue(canceledOrientationRequiresReview("CANCELED", OcrError.ORIENTATION_UNRESOLVED.name, null, base))
        assertFalse(canceledOrientationRequiresReview("FAILED", OcrError.ORIENTATION_UNRESOLVED.name, base, base))
        assertFalse(canceledOrientationRequiresReview("CANCELED", OcrError.INTERRUPTED.name, base, base))
        assertFalse(canceledOrientationRequiresReview("CANCELED", null, base, base))
    }
}
