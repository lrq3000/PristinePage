package app.pristinepage.core.recipe

import kotlinx.serialization.decodeFromString

/** Strict bounded JSON for the small last-used automatic stage record, separate from page recipe identity and history. */
object AutomaticRecipeCodec {
    private const val MAX_BYTES = 16384

    fun encode(recipe: AutomaticRecipe): ByteArray =
        StrictRecipeJson.encode(StrictRecipeJson.json.encodeToJsonElement(AutomaticRecipe.serializer(), recipe), MAX_BYTES)

    fun decode(bytes: ByteArray): AutomaticRecipe {
        try {
            val text = StrictRecipeJson.decodeText(bytes, MAX_BYTES)
            StrictRecipeJson.rejectAmbiguousStructure(text)
            return StrictRecipeJson.json.decodeFromString(AutomaticRecipe.serializer(), text)
        } catch (error: Exception) {
            throw IllegalArgumentException("Unsupported or invalid automatic recipe", error)
        }
    }
}
