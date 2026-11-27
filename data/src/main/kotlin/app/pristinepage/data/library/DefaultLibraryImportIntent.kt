package app.pristinepage.data.library

import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.model.requireOpaqueId
import java.io.IOException
import java.util.Collections

/** The exact durable private copy intent, independent of a Files grant or permission to resume. */
internal class DefaultLibraryImportIntent(
    val binding: DefaultLibraryImportBinding,
    val sourceRootKey: String,
    originals: Map<String, ObjectId>,
) {
    val originals: Map<String, ObjectId> = Collections.unmodifiableMap(originals.toSortedMap())

    init {
        requireSha256(sourceRootKey)
        require(originals.size <= MAX_ORIGINALS)
        originals.keys.forEach(::requireOpaqueId)
        require(originals.values.all { it.byteCount in 1..MAX_ORIGINAL_BYTES })
        LibraryBackupRead.admitOriginals(originals.values, AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES)
    }

    fun encode(): ByteArray = buildString {
        append(TAG).append('\n')
        append(sourceRootKey).append('\n')
        append(originals.size).append('\n')
        for ((blob, id) in originals) append(blob).append('\n').append(id.byteCount).append('\n').append(id.sha256).append('\n')
    }.toByteArray(Charsets.US_ASCII) + binding.receipt()

    companion object {
        private const val TAG = "pristinepage-default-import-intent-v1"
        internal const val MAX_BYTES = 512 * 1024
        internal const val MAX_ORIGINALS = 4096
        internal const val MAX_ORIGINAL_BYTES = 100L * 1024 * 1024

        fun read(bytes: ByteArray): DefaultLibraryImportIntent {
            if (bytes.size !in 1..MAX_BYTES || bytes.last() != 10.toByte() || bytes.any { it != 10.toByte() && it.toInt() !in 32..126 }) invalid()
            val fields = bytes.toString(Charsets.US_ASCII).dropLast(1).split('\n')
            if (fields.size < 16 || fields[0] != TAG) invalid()
            val count = fields[2].toIntOrNull()?.takeIf { it in 0..MAX_ORIGINALS } ?: invalid()
            val receipt = 3 + count * 3
            if (fields.size != receipt + 13 || fields[receipt] != DefaultLibraryImportBinding.RECEIPT_TAG) invalid()
            try {
                val originals = LinkedHashMap<String, ObjectId>()
                for (offset in 3 until receipt step 3) {
                    val id = ObjectId(fields[offset + 2], fields[offset + 1].toLongOrNull() ?: invalid())
                    if (originals.putIfAbsent(fields[offset], id) != null) invalid()
                }
                val marker = fields.subList(receipt + 6, fields.size).joinToString("\n", postfix = "\n")
                    .toByteArray(Charsets.US_ASCII).inputStream().use { LibraryGeneration.read(it) }
                val binding = DefaultLibraryImportBinding(fields[receipt + 1],
                    LibraryActivation(fields[receipt + 2], fields[receipt + 3].toLongOrNull() ?: invalid()), marker,
                    ObjectId(fields[receipt + 5], fields[receipt + 4].toLongOrNull() ?: invalid()))
                val parsed = DefaultLibraryImportIntent(binding, fields[1], originals)
                if (!parsed.encode().contentEquals(bytes)) invalid()
                return parsed
            } catch (_: IllegalArgumentException) {
                invalid()
            }
        }

        private fun invalid(): Nothing = throw IOException("The retained Default import intent is incomplete or unrecognized")
    }
}
