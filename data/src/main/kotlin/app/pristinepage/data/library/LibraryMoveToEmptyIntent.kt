package app.pristinepage.data.library

import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import java.io.IOException
import java.io.InputStream

/** One private move to a positively empty tree; unlike an export, its typed completion can nominate an exact cutover. */
@ConsistentCopyVisibility
internal data class LibraryMoveToEmptyIntent private constructor(
    val issuer: Selected,
    val sourceRootKey: String,
    val destination: LibraryFolderGrantRecord,
    val destinationRootKey: String,
    val generation: LibraryGeneration,
    val bootCount: Int,
) {
    init {
        val issued = issuer.selection.identity
        require(issued.activation in 1 until Long.MAX_VALUE && bootCount > 0)
        requireSha256(sourceRootKey)
        requireSha256(destinationRootKey)
        require(sourceRootKey != destinationRootKey && destination.returnedModes == 3)
        require(generation.libraryId == issued.libraryId && generation.predecessorId == null && portableExtent(generation))
        when (issuer) {
            is Selected.Default -> require(issuer.selection.location == Location.Default)
            is Selected.Folder -> {
                val source = issuer.expectedGeneration
                require(issuer == folder(issued, issuer.grant, source))
                require(issuer.grant.returnedModes == 3 && issuer.grant.grantId != destination.grantId &&
                    issuer.grant.exactUri != destination.exactUri)
                require(source.libraryId == issued.libraryId && source.catalogSchema == generation.catalogSchema && portableExtent(source))
                require(generation.id != source.id && generation.id != source.predecessorId)
            }
            is Selected.Reconnect -> throw IllegalArgumentException("Move requires a verified source")
        }
    }

    enum class Recovery { Adopt, VerifyAdopted }

    val adopted: Selected.Folder
        get() = folder(issuer.selection.identity.let { it.copy(activation = it.activation + 1) }, destination, generation)

    /** A binding match alone does not nominate recovery; the private observer also requires typed completion. */
    fun match(current: Selected?, observedBoot: Int?): Recovery? {
        if (observedBoot != bootCount) return null
        return when (current) {
            issuer -> Recovery.Adopt
            adopted -> Recovery.VerifyAdopted
            else -> null
        }
    }

    fun encode(): ByteArray {
        val issued = issuer.selection.identity
        val source = issuer as? Selected.Folder
        val kind = if (source == null) "DEFAULT" else "FOLDER"
        val body = "$INTENT\n$kind\n${issued.libraryId}\n${issued.activation}\n$bootCount\n$sourceRootKey\n$destinationRootKey\n"
            .toByteArray(Charsets.US_ASCII) + destination.encode() + generation.encode() +
            (source?.let { it.grant.encode() + it.expectedGeneration.encode() } ?: byteArrayOf())
        return body + "${backupSha256(body)}\n".toByteArray(Charsets.US_ASCII)
    }

    fun completion(): ByteArray =
        "$COMPLETE\n${generation.id}\n${backupSha256(encode())}\n".toByteArray(Charsets.US_ASCII)

    fun requireCompletion(input: InputStream) {
        requireExact(input, completion())
    }

    fun acknowledgment(): ByteArray =
        "$ACKNOWLEDGED\n${generation.id}\n${backupSha256(completion())}\n${adopted.selection.identity.activation}\n".toByteArray(Charsets.US_ASCII)

    fun requireAcknowledgment(input: InputStream) = requireExact(input, acknowledgment())

    fun keepDefault(): ByteArray {
        if (issuer !is Selected.Default) invalid()
        return "$KEPT_DEFAULT\n${generation.id}\n${backupSha256(completion())}\n".toByteArray(Charsets.US_ASCII)
    }

    fun requireKeepDefault(input: InputStream) = requireExact(input, keepDefault())

    private fun requireExact(input: InputStream, expected: ByteArray) {
        for (byte in expected) if (input.read() != (byte.toInt() and 255)) invalid()
        if (input.read() != -1) invalid()
    }

    companion object {
        private const val INTENT = "pristinepage-empty-destination-move-intent-v1"
        private const val COMPLETE = "pristinepage-empty-destination-move-complete-v1"
        private const val ACKNOWLEDGED = "pristinepage-empty-destination-move-adopted-v1"
        private const val KEPT_DEFAULT = "pristinepage-empty-destination-move-kept-default-v1"
        private const val MAX_BYTES = 10 * 1024

        fun capture(issuer: Selected, sourceRootKey: String, destination: LibraryFolderGrantRecord, destinationRootKey: String,
            generation: LibraryGeneration, bootCount: Int,
        ) = LibraryMoveToEmptyIntent(issuer, sourceRootKey, destination, destinationRootKey, generation, bootCount)

        fun read(input: InputStream): LibraryMoveToEmptyIntent {
            val buffer = ByteArray(MAX_BYTES)
            var size = 0
            while (true) {
                val next = input.read()
                if (next == -1) break
                if (size == buffer.size || next != 10 && next !in 32..126) invalid()
                buffer[size++] = next.toByte()
            }
            val bytes = buffer.copyOf(size)
            val raw = bytes.toString(Charsets.US_ASCII)
            if (!raw.endsWith('\n')) invalid()
            val fields = raw.dropLast(1).split('\n', limit = 33)
            if (fields.firstOrNull() != INTENT) invalid()
            val selected = when (fields.getOrNull(1)) {
                "DEFAULT" -> false
                "FOLDER" -> true
                else -> invalid()
            }
            if (fields.size != (if (selected) 32 else 20)) invalid()
            fun section(start: Int, size: Int): ByteArray =
                fields.subList(start, start + size).joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII)
            fun grant(start: Int) = LibraryFolderGrantRecord.decode(section(start, 5), fields[start + 1])
            fun marker(start: Int) = section(start, 7).inputStream().use(LibraryGeneration::read)
            val intent = try {
                val issued = Identity(fields[2], fields[3].toLongOrNull() ?: invalid())
                val issuer = if (selected) folder(issued, grant(19), marker(24)) else Selected.Default(Selection(Location.Default, issued))
                capture(issuer, fields[5], grant(7), fields[6], marker(12), fields[4].toIntOrNull() ?: invalid())
            } catch (_: IllegalArgumentException) { invalid() }
            if (!intent.encode().contentEquals(bytes)) invalid()
            return intent
        }

        private fun folder(issued: Identity, grant: LibraryFolderGrantRecord, generation: LibraryGeneration): Selected.Folder {
            val selection = Selection(Location.Folder(grant.grantId, generation.id), issued)
            return Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(selection, grant, generation), grant, generation)
        }

        private fun portableExtent(generation: LibraryGeneration): Boolean =
            generation.catalog.byteCount in 512..MAX_PORTABLE_BYTES && generation.catalog.byteCount % 512L == 0L

        private fun invalid(): Nothing = throw IOException("Invalid private empty-destination Move evidence")
    }
}
