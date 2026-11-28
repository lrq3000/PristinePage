package app.pristinepage.data.library

import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.model.requireOpaqueId
import java.io.IOException
import java.io.InputStream

/** A private confirmation binding, not a grant, publication receipt, or authority to switch or retire either folder. */
internal data class SelectedLibraryMoveIntent(
    val operation: String,
    val issuingActivation: Long,
    val sourceRootKey: String,
    val destinationRootKey: String,
    val sourceGrant: LibraryFolderGrantRecord,
    val destinationGrant: LibraryFolderGrantRecord,
    val source: LibraryGeneration,
    val destination: LibraryGeneration,
    val bootCount: Int? = null,
) {
    init {
        requireOpaqueId(operation)
        require(issuingActivation in 1 until Long.MAX_VALUE)
        require(bootCount == null || bootCount > 0)
        requireSha256(sourceRootKey)
        requireSha256(destinationRootKey)
        require(sourceRootKey != destinationRootKey)
        require(sourceGrant.returnedModes == 3 && destinationGrant.returnedModes == 3 &&
            sourceGrant.grantId != destinationGrant.grantId && sourceGrant.exactUri != destinationGrant.exactUri)
        require(operation !in listOf(source.id, source.predecessorId, destination.id, destination.predecessorId))
        require(source.catalogSchema == destination.catalogSchema && listOf(source, destination).all {
            it.catalog.byteCount in 512..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES && it.catalog.byteCount % 512 == 0L
        })
    }

    sealed interface Recovery {
        val child: LibraryGeneration
        data class AdoptVerifiedChild(override val child: LibraryGeneration) : Recovery
        data class VerifyAdoptedChild(override val child: LibraryGeneration) : Recovery
    }

    /** Nominate only a readback of one completed child; no observation from this classifier can renew a grant or retry a writer. */
    fun recovery(merge: LocalLibraryMergeJournal.SelectedState?, current: Selected?, observedBoot: Int? = null): Recovery? {
        if (merge == null || !merge.completed) return null
        if (merge.move == null) return null
        if (merge.move != this) throw IOException("The completed merge has a different Move intent")
        if (bootCount == null || bootCount != observedBoot) throw IOException("Cannot prove the Move belongs to the current Android boot")
        requireExactMerge(merge.intent)
        val child = merge.intent.candidate
        return when (current) {
            folder(issuingActivation, sourceGrant, source) -> {
                if (merge.acknowledged) throw IOException("An acknowledged Move cannot return to its issuing selection")
                Recovery.AdoptVerifiedChild(child)
            }
            adoptedSelection(child) -> Recovery.VerifyAdoptedChild(child)
            else -> throw IOException("The active selection does not match this Move intent")
        }
    }

    /** Discovery matches the exact private binding, not boot eligibility or permission to adopt. */
    fun belongsTo(merge: LocalLibraryMergeJournal.SelectedState, current: Selected.Folder): Boolean {
        requireExactMerge(merge.intent)
        if (current == folder(issuingActivation, sourceGrant, source)) {
            if (merge.acknowledged) throw IOException("An acknowledged Move cannot return to its issuing selection")
            return true
        }
        if (current != adoptedSelection(merge.intent.candidate)) return false
        if (!merge.completed) throw IOException("The selected Move child has no retained completion")
        return true
    }

    fun adoptedSelection(child: LibraryGeneration): Selected.Folder =
        folder(issuingActivation + 1, destinationGrant, child)

    fun requireExactMerge(intent: LibraryMergeIntent) {
        if (intent.issuingImport != null || intent.candidate.id != operation || intent.destinationRootKey != destinationRootKey ||
            intent.incomingRootKey != sourceRootKey || intent.destination != destination || intent.incoming != source
        ) throw IOException("The selected merge does not match this Move intent")
    }

    private fun folder(activation: Long, grant: LibraryFolderGrantRecord, generation: LibraryGeneration): Selected.Folder {
        val selection = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, activation))
        return Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(selection, grant, generation), grant, generation)
    }

    fun encode(): ByteArray {
        val header = if (bootCount == null) "$TAG\n" else "$BOOT_BOUND_TAG\n$bootCount\n"
        val body = (header + "$operation\n$issuingActivation\n$sourceRootKey\n$destinationRootKey\n").toByteArray(Charsets.US_ASCII) +
            sourceGrant.encode() + destinationGrant.encode() + source.encode() + destination.encode()
        return body + "${backupSha256(body)}\n".toByteArray(Charsets.US_ASCII)
    }

    companion object {
        private const val TAG = "pristinepage-selected-move-intent-v1"
        private const val BOOT_BOUND_TAG = "pristinepage-selected-move-intent-v2"
        private const val MAX_BYTES = 10 * 1024

        fun read(input: InputStream): SelectedLibraryMoveIntent {
            val bytes = ByteArray(MAX_BYTES)
            var extent = 0
            while (true) {
                val value = input.read()
                if (value == -1) break
                if (extent == bytes.size || (value != 10 && value !in 32..126)) invalid()
                bytes[extent++] = value.toByte()
            }
            val raw = String(bytes, 0, extent, Charsets.US_ASCII)
            if (!raw.endsWith('\n')) invalid()
            val fields = raw.dropLast(1).split('\n', limit = 32)
            val boot = when {
                fields.size == 30 && fields[0] == TAG -> null
                fields.size == 31 && fields[0] == BOOT_BOUND_TAG -> fields[1].toIntOrNull() ?: invalid()
                else -> invalid()
            }
            val offset = if (boot == null) 0 else 1
            fun slice(at: Int, count: Int) = fields.subList(at, at + count).joinToString("\n", postfix = "\n")
                .toByteArray(Charsets.US_ASCII)
            fun grant(at: Int) = LibraryFolderGrantRecord.decode(slice(at, 5), fields[at + 1])
            fun generation(at: Int) = slice(at, 7).inputStream().use(LibraryGeneration::read)
            val intent = try {
                SelectedLibraryMoveIntent(fields[1 + offset], fields[2 + offset].toLongOrNull() ?: invalid(),
                    fields[3 + offset], fields[4 + offset], grant(5 + offset), grant(10 + offset),
                    generation(15 + offset), generation(22 + offset), boot)
            } catch (_: IllegalArgumentException) { invalid() }
            if (intent.encode().toString(Charsets.US_ASCII) != raw) invalid()
            return intent
        }

        private fun invalid(): Nothing = throw IOException("Unrecognized or incomplete selected library Move intent")
    }
}
