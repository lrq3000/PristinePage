package app.pristinepage.core.recipe

import app.pristinepage.core.pipeline.RectPx
import java.security.MessageDigest

/** This identity is stored in the canonical recipe, including when the optional model is no longer installed. */
object PaddleUvDoc {
    const val ID = "paddle_uvdoc_image_source_v1"
    const val SHA256 = "54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6"
    private const val PROFILE = "UVDoc:v1:BGR01:NCHW:crop-native:internal-linear-align-corners-712x488:CHW-BGR255-truncate-RGB8:half-pixel-clamp:CPU-FP32"
    val reference = ProviderReference(ID, 1, SHA256, "bgr_chw_crop_native_rgb8_output_v1",
        MessageDigest.getInstance("SHA-256").digest(PROFILE.encodeToByteArray()).toHexString())

    fun supports(recipe: GeometryRecipe.RoughCropDewarp) =
        recipe.provider == reference && recipe.outputQuarterTurns == 0 && recipe.targetRule == TargetRule.CropAspect

    fun fullPage(source: SourceBinding) = GeometryRecipe.RoughCropDewarp(source,
        RectPx(0, 0, source.sourceSize.width, source.sourceSize.height), reference)
}
