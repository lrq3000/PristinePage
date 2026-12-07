package app.pristinepage.data.repository

import app.pristinepage.core.ocr.OcrError
import app.pristinepage.core.pipeline.Recipe

/**
 * Versioned, orientation-only proof. Only an output quarter turn is evidence that the user changed the page
 * orientation. Crop, perspective, curve, appearance, denoise and binary edits are not orientation proof, so they must
 * not release the review stop. The version prefix makes a future format change fail closed instead of comparing
 * incompatible values as if they were equal.
 */
internal const val ORIENTATION_SIGNATURE_VERSION = "v2"

internal fun orientationSignature(recipe: Recipe): String =
    "$ORIENTATION_SIGNATURE_VERSION:turns=${Math.floorMod(recipe.geometry.outputQuarterTurns, 4)}"

/**
 * Decide whether an accepted recipe contains an orientation proof that may release a durable review marker.
 *
 * The exact recipe hash is compared first. If the recipe bytes are unchanged, no edit happened and the marker stays,
 * even when a data-class or signature-format change would make two `toString`-style values differ. For a changed recipe,
 * only a versioned signature with a different output turn is a proof. A legacy or unknown signature always fails closed,
 * because its turns cannot be compared safely.
 */
internal fun orientationProofClears(
    storedRecipeSha256: String,
    storedSignature: String,
    recipe: Recipe,
    recipeSha256: String,
): Boolean {
    if (storedRecipeSha256 == recipeSha256) return false
    if (!storedSignature.startsWith("$ORIENTATION_SIGNATURE_VERSION:")) return false
    return storedSignature != orientationSignature(recipe)
}

/**
 * Pre-v10 databases already contain canceled `ORIENTATION_UNRESOLVED` jobs without a page marker. Treat such a job as
 * a review stop unless the current recipe has a different output turn from the recipe that produced the cancellation.
 * A missing or undecodable old recipe is conservative: the page still needs review.
 */
internal fun canceledOrientationRequiresReview(
    jobState: String,
    jobErrorCode: String?,
    oldRecipe: Recipe?,
    savedRecipe: Recipe,
): Boolean {
    if (jobState != "CANCELED" || jobErrorCode != OcrError.ORIENTATION_UNRESOLVED.name) return false
    if (oldRecipe == null) return true
    return orientationSignature(oldRecipe) == orientationSignature(savedRecipe)
}
