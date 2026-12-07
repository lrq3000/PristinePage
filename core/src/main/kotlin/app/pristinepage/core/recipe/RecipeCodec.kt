package app.pristinepage.core.recipe

import app.pristinepage.core.pipeline.Recipe
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.serialization.decodeFromString

/** recipe-json-v1: strict typed UTF-8 JSON, lexicographically sorted object keys, explicit effective defaults/nulls, stable discriminators. Arrays preserve semantic order. */
object RecipeCodec {
    private const val MAX_BYTES = 524288

    fun encode(recipe: Recipe): ByteArray =
        StrictRecipeJson.encode(StrictRecipeJson.json.encodeToJsonElement(Recipe.serializer(), recipe), MAX_BYTES)

    fun decode(bytes: ByteArray): Recipe {
        try {
            val text = StrictRecipeJson.decodeText(bytes, MAX_BYTES)
            StrictRecipeJson.rejectAmbiguousStructure(text)
            return StrictRecipeJson.json.decodeFromString(Recipe.serializer(), text)
        } catch (error: Exception) {
            throw IllegalArgumentException("Unsupported or invalid recipe", error)
        }
    }

    /** Tagged, length-delimited bytes distinguish this hash from source-pixel/file hashes; no timestamp/runtime timing enters recipe identity. */
    fun hash(recipe: Recipe): String {
        val bytes = encode(recipe)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("pristinepage-recipe-json-v1\u0000".toByteArray(Charsets.UTF_8))
        digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        return digest.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
