package app.pristinepage.core.image

import app.pristinepage.core.recipe.AppearanceRecipe

/** Expands RGB channel separation around a weighted gray without estimating the paper or adding finishing. */
object ColorBoost {
    // The packed working array and the copy owned by the result are both live during construction.
    @JvmStatic fun workspaceBytes(width: Int, height: Int): Long = 6L * AppearanceBuffers.pixels(width, height)

    @JvmStatic fun apply(input: RgbImage, recipe: AppearanceRecipe.ColorBoostV1, protection: ProtectionMask? = null, checkpoint: () -> Unit = {}): RgbImage {
        AppearanceBuffers.preflight(input, protection)
        checkpoint()
        if (recipe.strength == 0.0) return AppearanceBuffers.retain(input, checkpoint)

        val pixels = ByteArray((workspaceBytes(input.width, input.height) / 2).toInt())
        var offset = 0
        for (y in 0 until input.height) {
            checkpoint()
            for (x in 0 until input.width) {
                val red = input.getUnsigned(x, y, 0)
                val green = input.getUnsigned(x, y, 1)
                val blue = input.getUnsigned(x, y, 2)
                val weight = protection?.sample(x, y) ?: 0f
                // These weights sum to 128, so an exactly neutral RGB pixel stays byte-exact.
                val gray = (38 * red + 75 * green + 15 * blue) / 128
                pixels[offset++] = channel(red, gray, recipe.strength, weight)
                pixels[offset++] = channel(green, gray, recipe.strength, weight)
                pixels[offset++] = channel(blue, gray, recipe.strength, weight)
            }
        }
        checkpoint()
        return AppearanceBuffers.output(input, pixels, checkpoint)
    }

    private fun channel(value: Int, gray: Int, strength: Double, protection: Float): Byte {
        val candidate = (maxOf(0, 3 * value - gray) / 2).coerceAtMost(255)
        return StageBlend.channel(value, candidate.toDouble(), strength, protection).toByte()
    }
}
