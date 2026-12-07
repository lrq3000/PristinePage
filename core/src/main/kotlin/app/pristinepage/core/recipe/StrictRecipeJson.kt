package app.pristinepage.core.recipe

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Shared strict JSON boundary for the canonical recipe document and the small last-used automatic record.
 *
 * The backend is configured with explicit defaults and discriminator names. Callers own schema validation; this object
 * only guarantees canonical key order, strict UTF-8, bounded size, no duplicate object fields and bounded nesting.
 */
internal object StrictRecipeJson {
    val json = Json { encodeDefaults = true; ignoreUnknownKeys = false; classDiscriminator = "kind" }

    fun encode(element: JsonElement, maxBytes: Int): ByteArray {
        val text = canonical(element).toString()
        require(text.length <= maxBytes) { "JSON document exceeds bounded metadata size" }
        val result = try {
            val encoded = Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(text))
            ByteArray(encoded.remaining()).also { encoded.get(it) }
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("JSON document contains ill-formed Unicode", error)
        }
        require(result.size <= maxBytes) { "JSON document exceeds bounded metadata size" }
        return result
    }

    fun decodeText(bytes: ByteArray, maxBytes: Int): String {
        require(bytes.isNotEmpty() && bytes.size <= maxBytes) { "Invalid JSON byte count" }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("JSON document contains ill-formed Unicode", error)
        }
    }

    fun canonical(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.entries.sortedBy { it.key }.associate { it.key to canonical(it.value) })
        is JsonArray -> JsonArray(element.map(::canonical))
        else -> element
    }

    /**
     * The JSON backend accepts duplicate object keys with last-value-wins semantics. Inspect structure before typed
     * decoding, including escaped-equivalent keys, with a bounded nesting depth. Syntax remains the backend's job.
     */
    fun rejectAmbiguousStructure(text: String) {
        val stack = ArrayDeque<MutableSet<String>?>()
        var position = 0
        while (position < text.length) {
            when (text[position]) {
                '{', '[' -> {
                    stack.addLast(if (text[position] == '{') mutableSetOf() else null)
                    require(stack.size <= 64) { "JSON nesting exceeds limit" }
                    position++
                }
                '}', ']' -> {
                    require(stack.isNotEmpty())
                    require((text[position] == '}') == (stack.last() != null))
                    stack.removeLast()
                    position++
                }
                '"' -> {
                    val start = position++
                    while (position < text.length && text[position] != '"') {
                        if (text[position] == '\\') position++
                        position++
                    }
                    require(position < text.length) { "Unterminated JSON string" }
                    position++
                    var next = position
                    while (next < text.length && text[next].isWhitespace()) next++
                    if (next < text.length && text[next] == ':') {
                        val keys = checkNotNull(stack.lastOrNull()) { "Object key outside an object" }
                        val key = json.decodeFromString<String>(text.substring(start, position))
                        require(keys.add(key)) { "Duplicate JSON field" }
                    }
                }
                else -> position++
            }
        }
        require(stack.isEmpty()) { "Unclosed JSON structure" }
    }
}
