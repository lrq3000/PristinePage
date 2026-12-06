package app.pristinepage.core.recipe

import app.pristinepage.core.pipeline.RectPx
import app.pristinepage.core.pipeline.PixelSize
import java.security.MessageDigest

/** This identity is stored in the canonical recipe, including when the optional model is no longer installed. */
object PaddleUvDoc {
    const val ID = "paddle_uvdoc_image_source_v1"
    const val SHA256 = "54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6"
    const val RUNTIME = "onnxruntime-android-1.32.0-cpu"
    const val PRECISION = "fp32"
    private const val WORKING_EDGE = 712
    private const val NATIVE_PROFILE = "UVDoc:v1:BGR01:NCHW:crop-native:internal-linear-align-corners-712x488:CHW-BGR255-truncate-RGB8:half-pixel-clamp:CPU-FP32"
    private const val PROFILE = "UVDoc:v2:BGR01:NCHW:crop-fit-long-edge-$WORKING_EDGE-floor-min2-no-upscale:half-pixel-clamp-RGB8-round:internal-linear-align-corners-712x488:CHW-BGR255-truncate-RGB8:half-pixel-clamp:CPU-FP32"
    private fun identity(variant: String, profile: String) = ProviderReference(ID, 1, SHA256, variant,
        MessageDigest.getInstance("SHA-256").digest(profile.encodeToByteArray()).toHexString())
    val reference = identity("bgr_chw_crop_fit712_rgb8_output_v2", PROFILE)
    val nativeReference = identity("bgr_chw_crop_native_rgb8_output_v1", NATIVE_PROFILE)

    fun supports(recipe: GeometryRecipe.RoughCropDewarp) =
        (recipe.provider == reference || recipe.provider == nativeReference) && recipe.outputQuarterTurns == 0 && recipe.targetRule == TargetRule.CropAspect

    fun workingSize(recipe: GeometryRecipe.RoughCropDewarp): PixelSize {
        val crop = recipe.crop
        val edge = maxOf(crop.width, crop.height)
        if (recipe.provider.variantId == nativeReference.variantId || edge <= WORKING_EDGE) return PixelSize(crop.width, crop.height)
        fun axis(value: Int) = maxOf(2L, value.toLong() * WORKING_EDGE / edge).toInt()
        return PixelSize(axis(crop.width), axis(crop.height))
    }

    fun fullPage(source: SourceBinding) = GeometryRecipe.RoughCropDewarp(source,
        RectPx(0, 0, source.sourceSize.width, source.sourceSize.height), reference)
}
