package app.pristinepage.data.library

import app.pristinepage.data.model.DocumentId
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Exact Selected album/revision observed at append confirmation. The writer must recheck them against the live destination. */
data class SelectedAtelierAppendTarget(val documentId: DocumentId, val expectedRevision: Long) {
    init { require(expectedRevision > 0) }
}

/** One small sealed intent per draft, kept outside Room so a Selected append still publishes locally as a detached new album. */
internal class SelectedAtelierDraftBindings(
    private val directory: Path, ownerSeal: ByteArray, private val legacy: Boolean,
    private val key: (Path) -> Any?, private val syncDirectory: (Path) -> Boolean, private val requireSlot: () -> Unit,
) {
    private val ownerDigest = sha256("${directory.fileName}\n".toByteArray(Charsets.US_ASCII) + ownerSeal)

    fun acknowledge() {
        val observed = records()
        if (observed.isEmpty()) return
        val keys = observed.indices.map { key(leaf(it + 1)) }
        observed.indices.forEach { i -> FileChannel.open(leaf(i + 1), WRITE, NOFOLLOW_LINKS).use { it.force(true) } }
        forceDirectory()
        if (records() != observed || observed.indices.map { key(leaf(it + 1)) } != keys) unavailable()
    }

    /** Only old owners are positively known to predate append. A current Room row without its explicit binding is uncertain. */
    fun verifiedFor(draftIds: Set<String>): Map<String, SelectedAtelierAppendTarget?> {
        val observed = records().associate { it.draftId to it.target }
        if (legacy) return draftIds.associateWith { null }
        if (observed.keys != draftIds) unavailable()
        return observed
    }

    suspend fun create(target: SelectedAtelierAppendTarget?, createDraft: suspend () -> String): String {
        val prior = records()
        if (legacy) {
            if (target != null) unavailable()
            return createDraft()
        }
        if (prior.size >= MAX_DRAFTS) throw SelectedAtelierDraftNamespace.Full()
        val path = leaf(prior.size + 1)
        val prefix = prefix(target)
        val pending = prefix.toByteArray(Charsets.US_ASCII)
        val context = currentCoroutineContext()
        context.ensureActive()
        val (completed, identity) = FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { record ->
            val opened = key(path)
            write(record, pending)
            record.force(true)
            // Persist the named intent before Room can create a row. A prefix alone is never a new-album binding.
            forceDirectory()
            verifyFile(path, opened, pending)
            context.ensureActive()
            val draftId = createDraft()
            DocumentId(draftId)
            if (prior.any { it.draftId == draftId }) unavailable()
            context.ensureActive()
            requireSlot()
            verifyFile(path, opened, pending)
            val body = "$prefix$draftId\n".toByteArray(Charsets.US_ASCII)
            write(record, "$draftId\n${sha256(body)}\n".toByteArray(Charsets.US_ASCII))
            record.force(true)
            Record(draftId, target) to opened
        }
        forceDirectory()
        if (key(path) != identity || records() != prior + completed) unavailable()
        return completed.draftId
    }

    fun requireComplete() { records() }

    private fun records(): List<Record> {
        requireSlot()
        val names = Files.newDirectoryStream(directory, "draft-binding-*").use {
            it.asSequence().take(MAX_DRAFTS + 1).map { path -> path.fileName.toString() }.sorted().toList()
        }
        if (names.size > MAX_DRAFTS || legacy && names.isNotEmpty()) unavailable()
        if (names != (1..names.size).map { leaf(it).fileName.toString() }) unavailable()
        val observed = names.map { decode(read(directory.resolve(it))) }
        if (observed.map { it.draftId }.toSet().size != observed.size) unavailable()
        requireSlot()
        return observed
    }

    private fun verifyFile(path: Path, identity: Any?, bytes: ByteArray) {
        requireSlot()
        if (key(path) != identity || !read(path).contentEquals(bytes)) unavailable()
    }

    private fun read(path: Path): ByteArray {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) unavailable()
        val length = Files.size(path)
        if (length !in 1..MAX_RECORD_BYTES.toLong()) unavailable()
        val bytes = ByteArray(length.toInt())
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).buffered().use { input ->
            for (i in bytes.indices) {
                val byte = input.read()
                if (byte != 10 && byte !in 32..126) unavailable()
                bytes[i] = byte.toByte()
            }
            if (input.read() != -1) unavailable()
        }
        return bytes
    }

    private fun decode(bytes: ByteArray): Record {
        val fields = bytes.toString(Charsets.US_ASCII).split('\n', limit = 8)
        if (fields.size != 7 || fields[0] != TAG || fields[1] != ownerDigest || fields[6].isNotEmpty()) unavailable()
        val target = try {
            if (fields[2] == "-" && fields[3] == "-") null
            else SelectedAtelierAppendTarget(DocumentId(fields[2]), fields[3].toLongOrNull() ?: unavailable())
        } catch (_: IllegalArgumentException) { unavailable() }
        val draftId = try { DocumentId(fields[4]).value } catch (_: IllegalArgumentException) { unavailable() }
        val body = "${prefix(target)}$draftId\n".toByteArray(Charsets.US_ASCII)
        if (!(body + "${sha256(body)}\n".toByteArray(Charsets.US_ASCII)).contentEquals(bytes)) unavailable()
        return Record(draftId, target)
    }

    private fun prefix(target: SelectedAtelierAppendTarget?) =
        "$TAG\n$ownerDigest\n${target?.documentId?.value ?: "-"}\n${target?.expectedRevision ?: "-"}\n"

    private fun forceDirectory() {
        requireSlot()
        if (!syncDirectory(directory)) unavailable()
        requireSlot()
    }

    private fun leaf(number: Int) = directory.resolve("draft-binding-$number.seal")

    private data class Record(val draftId: String, val target: SelectedAtelierAppendTarget?)

    companion object {
        const val MAX_DRAFTS = 8
        private const val TAG = "pristinepage-selected-atelier-draft-v1"
        private const val MAX_RECORD_BYTES = 384

        private fun write(channel: FileChannel, bytes: ByteArray) {
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
        }

        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }

        private fun unavailable(): Nothing = throw IOException("The Selected Atelier draft binding is incomplete or changed")
    }
}
