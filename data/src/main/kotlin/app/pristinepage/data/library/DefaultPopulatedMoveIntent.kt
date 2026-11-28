package app.pristinepage.data.library

import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import java.io.IOException
import java.io.InputStream

/** Private Move binding. The incoming generation describes a closed Default projection, not a Files folder or a writable source. */
internal data class DefaultPopulatedMoveIntent(
    val issuer: Selected.Default,
    val destinationGrant: LibraryFolderGrantRecord,
    val merge: LibraryMergeIntent,
    val boot: Int,
) {
    init {
        val source = merge.incoming
        val target = merge.destination
        require(issuer.selection.location == Location.Default && issuer.selection.identity.activation in 1 until Long.MAX_VALUE)
        require(destinationGrant.returnedModes == 3 && boot > 0)
        require(merge.issuingImport == null && source.libraryId == issuer.selection.identity.libraryId && source.predecessorId == null)
        require(source.id !in setOfNotNull(target.id, target.predecessorId, merge.candidate.id))
        require(merge.candidate.id != target.id)
    }

    val adopted: Selected.Folder
        get() {
            val child = merge.candidate
            val next = Selection(Location.Folder(destinationGrant.grantId, child.id),
                Identity(child.libraryId, issuer.selection.identity.activation + 1))
            return Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(next, destinationGrant, child), destinationGrant, child)
        }

    /** Binding eligibility only; adoption still requires an exact private completion and current source and destination proof. */
    fun canAdoptFrom(current: Selected, observedBoot: Int?): Boolean = current == issuer && observedBoot == boot

    fun encode(): ByteArray {
        val identity = issuer.selection.identity
        val body = "$INTENT\n${identity.libraryId}\n${identity.activation}\n$boot\n".toByteArray(Charsets.US_ASCII) +
            destinationGrant.encode() + merge.encode()
        return body + "${backupSha256(body)}\n".toByteArray(Charsets.US_ASCII)
    }

    fun completion(): ByteArray =
        "$COMPLETE\n${merge.candidate.id}\n${backupSha256(encode())}\n".toByteArray(Charsets.US_ASCII)

    fun requireCompletion(input: InputStream) = requireExact(input, completion())

    fun acknowledgment(): ByteArray =
        "$ACKNOWLEDGED\n${backupSha256(completion())}\n${adopted.selection.identity.activation}\n"
            .toByteArray(Charsets.US_ASCII)

    fun requireAcknowledgment(input: InputStream) = requireExact(input, acknowledgment())

    fun keepDefault(): ByteArray = "$KEPT_DEFAULT\n${backupSha256(completion())}\n".toByteArray(Charsets.US_ASCII)

    fun requireKeepDefault(input: InputStream) = requireExact(input, keepDefault())

    private fun requireExact(input: InputStream, expected: ByteArray) {
        for (byte in expected) if (input.read() != (byte.toInt() and 255)) invalid()
        if (input.read() != -1) invalid()
    }

    companion object {
        private const val INTENT = "pristinepage-default-populated-move-intent-v1"
        private const val COMPLETE = "pristinepage-default-populated-move-complete-v1"
        private const val ACKNOWLEDGED = "pristinepage-default-populated-move-adopted-v1"
        private const val KEPT_DEFAULT = "pristinepage-default-populated-move-kept-default-v1"
        private const val MAX_BYTES = 8 * 1024

        fun read(input: InputStream): DefaultPopulatedMoveIntent {
            val bytes = ByteArray(MAX_BYTES)
            var size = 0
            while (true) {
                val byte = input.read()
                if (byte == -1) break
                if (size == bytes.size || (byte != 10 && byte !in 32..126)) invalid()
                bytes[size++] = byte.toByte()
            }
            val raw = String(bytes, 0, size, Charsets.US_ASCII)
            if (!raw.endsWith('\n')) invalid()
            val fields = raw.dropLast(1).split('\n', limit = 35)
            if (fields.size != 34 || fields[0] != INTENT) invalid()
            fun section(start: Int, end: Int) = fields.subList(start, end).joinToString("\n", postfix = "\n")
                .toByteArray(Charsets.US_ASCII)
            val intent = try {
                val identity = Identity(fields[1], fields[2].toLongOrNull() ?: invalid())
                DefaultPopulatedMoveIntent(Selected.Default(Selection(Location.Default, identity)),
                    LibraryFolderGrantRecord.decode(section(4, 9), fields[5]),
                    section(9, 33).inputStream().use(LibraryMergeIntent::read), fields[3].toIntOrNull() ?: invalid())
            } catch (_: IllegalArgumentException) { invalid() }
            if (intent.encode().toString(Charsets.US_ASCII) != raw) invalid()
            return intent
        }

        private fun invalid(): Nothing = throw IOException("Unrecognized or incomplete Default Move to a populated folder")
    }
}
