package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.LocalLibraryDirectory.EmptyMoveRecord
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.model.requireOpaqueId
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.channels.FileChannel
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded private operation evidence. Its observer has no reference to a provider or publisher. All callers hold the selected-write lane. */
internal class LocalMoveToEmptyAttempts(
    private val files: Path, private val sync: DirectorySync = PlatformDirectorySync, private val identity: (Path) -> Any,
) {
    internal data class Node(val identity: Any, val extent: Long)
    internal data class Receipt(val intent: LibraryMoveToEmptyIntent, val completed: Boolean, val acknowledged: Boolean,
        val keptDefault: Boolean, internal val evidence: Map<String, Node>,
    ) {
        fun recovery(current: Selected, observedBoot: Int?): LibraryMoveToEmptyIntent.Recovery? =
            if (completed && !acknowledged && !keptDefault) intent.match(current, observedBoot) else null

        fun canKeepDefault(current: Selected): Boolean =
            completed && !acknowledged && !keptDefault && current is Selected.Default && intent.issuer == current
    }

    private val root = files.resolve("library-empty-move-v1")

    fun allocate(operation: String): Stage {
        requireOpaqueId(operation)
        if (inventory().size >= MAX_ATTEMPTS) unavailable()
        if (node(root, directory = true) == null) {
            Files.createDirectory(root)
            force(files)
        }
        val path = root.resolve(operation)
        Files.createDirectory(path)
        force(root)
        return Stage(path, parents(path))
    }

    inner class Stage internal constructor(private val path: Path, private val owner: List<Node>) {
        val catalog: Path = path.resolve("catalog.sqlite")
        private val spent = AtomicBoolean()

        fun recordIntent(intent: LibraryMoveToEmptyIntent, requireCurrent: () -> Unit): LiveCompletion {
            if (path.fileName.toString() != intent.generation.id || !spent.compareAndSet(false, true)) unavailable()
            val journal = directory(path)
            requireCurrent()
            val original = node(catalog) ?: unavailable()
            fun check(staged: Path? = null) {
                requireCurrent()
                if (parents(path) != owner || node(catalog) != original ||
                    names(path).toSet() != setOfNotNull("catalog.sqlite", staged?.fileName?.toString())) unavailable()
            }
            check()
            journal.requireAndForceClosedCatalog(intent.generation, ::check)
            val linked = link(journal, EmptyMoveRecord.INTENT, intent.encode()) { staged ->
                journal.verifyExportStage(intent.generation) { check(staged) }
                check(staged)
            }
            val receipt = inspect(path, requireCurrent)
            if (receipt.intent != intent || receipt.completed || parents(path) != owner || node(catalog) != original ||
                receipt.evidence[EmptyMoveRecord.INTENT.leaf]?.identity != linked) unavailable()
            return Started(receipt)
        }
    }

    sealed interface LiveCompletion {
        fun requireWriter()
        fun requireFirstCreate()
        fun complete(requireCurrent: () -> Unit): Receipt
    }

    private inner class Started(private val initial: Receipt) : LiveCompletion {
        private val spent = AtomicBoolean()

        override fun requireWriter() {
            if (spent.get()) unavailable()
            val path = root.resolve(initial.intent.generation.id)
            if (parents(path) != listOf(initial.evidence["."], initial.evidence[".."], initial.evidence["/"]) ||
                node(path.resolve("catalog.sqlite")) != initial.evidence["catalog.sqlite"] ||
                node(path.resolve(EmptyMoveRecord.INTENT.leaf)) != initial.evidence[EmptyMoveRecord.INTENT.leaf] ||
                readIntent(path) != initial.intent
            ) unavailable()
        }

        override fun requireFirstCreate() {
            // The stage can change in place without changing its identity or extent. Authenticate its bytes before external creation; later spends keep using the cheap owner guard.
            requireWriter()
            directory(root.resolve(initial.intent.generation.id)).verifyExportStage(initial.intent.generation, ::requireWriter)
            requireWriter()
        }

        override fun complete(requireCurrent: () -> Unit): Receipt {
            if (!spent.compareAndSet(false, true)) unavailable()
            val path = root.resolve(initial.intent.generation.id)
            val finished = inspect(path, requireCurrent)
            if (finished.copy(evidence = finished.evidence.filterKeys { !isSpend(it) }) != initial) unavailable()
            val journal = directory(path)
            val linked = link(journal, EmptyMoveRecord.COMPLETE, initial.intent.completion()) { staged ->
                requireExact(finished, requireCurrent, staged)
            }
            return inspect(path, requireCurrent).also { completed ->
                if (!completed.completed || completed.acknowledged || completed.intent != initial.intent ||
                    completed.evidence[EmptyMoveRecord.COMPLETE.leaf]?.identity != linked ||
                    existingEvidence(completed, EmptyMoveRecord.COMPLETE, linked) != finished.evidence) unavailable()
            }
        }
    }

    fun pending(current: Selected, requireCurrent: () -> Unit): Receipt? = pending(current, requireCurrent, observeOnly = false)

    fun observePending(current: Selected): Receipt? = pending(current, {}, observeOnly = true)

    fun requireInventoryClear(current: Selected, requireCurrent: () -> Unit) {
        if (pending(current, requireCurrent, observeOnly = true) != null) unavailable()
    }

    private fun pending(current: Selected, requireCurrent: () -> Unit, observeOnly: Boolean): Receipt? {
        val before = inventory()
        var pending: Receipt? = null
        for ((operation, _) in before) {
            requireCurrent()
            val path = root.resolve(operation)
            // No code reaches a provider create before the final intent is linked and forced. A plain abandoned private projection is not an unresolved provider write.
            val leaves = names(path, MAX_SPENDS + 8)
            if (leaves.isEmpty() || leaves == listOf("catalog.sqlite") && node(path.resolve("catalog.sqlite")) != null) continue
            val receipt = inspect(path, requireCurrent, verifyCatalog = false, acknowledge = !observeOnly)
            val intent = receipt.intent
            if (receipt.acknowledged) {
                if (current == intent.issuer) unavailable()
                continue
            }
            if (receipt.keptDefault) {
                if (current == intent.adopted) unavailable()
                continue
            }
            if ((current != intent.issuer && current != intent.adopted) ||
                (current == intent.adopted && !receipt.completed) || pending != null) unavailable()
            pending = if (observeOnly) receipt else inspect(path, requireCurrent).also { if (it != receipt) unavailable() }
        }
        requireCurrent()
        if (inventory() != before) unavailable()
        return pending
    }

    fun requireExact(receipt: Receipt, requireCurrent: () -> Unit) = requireExact(receipt, requireCurrent, null)

    fun requireClear(current: Selected, requireCurrent: () -> Unit) {
        if (pending(current, requireCurrent) != null) unavailable()
    }

    fun acknowledgedDestinationRoot(at: Selected.Folder, requireCurrent: () -> Unit): String {
        val generation = at.expectedGeneration.id
        requireCurrent()
        val candidates = inventory()
        if (!candidates.containsKey(generation)) unavailable()
        val receipt = inspect(root.resolve(generation), requireCurrent, verifyCatalog = false)
        if (!receipt.acknowledged || receipt.intent.adopted != at) unavailable()
        requireCurrent()
        if (inventory() != candidates) unavailable()
        return receipt.intent.destinationRootKey
    }

    fun acknowledgedDefaultMove(at: Selected.Folder, verifyCatalog: Boolean = true, requireCurrent: () -> Unit): Receipt? {
        requireCurrent()
        val generation = at.expectedGeneration.id
        val candidates = inventory()
        if (generation !in candidates) return null
        val receipt = inspect(root.resolve(generation), requireCurrent, verifyCatalog = verifyCatalog)
        requireCurrent()
        if (inventory() != candidates) unavailable()
        return receipt.takeIf { it.completed && it.acknowledged && it.intent.issuer is Selected.Default && it.intent.adopted == at }
    }

    suspend fun withCatalog(receipt: Receipt, requireCurrent: () -> Unit, read: suspend (java.io.File) -> Unit) {
        requireExact(receipt, requireCurrent)
        read(root.resolve(receipt.intent.generation.id).resolve("catalog.sqlite").toFile())
        requireExact(receipt, requireCurrent)
    }

    private fun requireExact(receipt: Receipt, requireCurrent: () -> Unit, staged: Path?) {
        if (inspect(root.resolve(receipt.intent.generation.id), requireCurrent, staged) != receipt) unavailable()
    }

    fun acknowledge(receipt: Receipt, at: Selected, requireCurrent: () -> Unit, requireLive: () -> Unit, destination: LibraryBackupRead) {
        if (!receipt.completed || receipt.acknowledged || receipt.keptDefault || at != receipt.intent.adopted) unavailable()
        fun requirePublishedChild() {
            requireLive()
            destination.requireCurrentAfterRebind(receipt.intent.generation, requireLive)
            requireCurrent()
        }
        val path = root.resolve(receipt.intent.generation.id)
        requireExact(receipt, requireCurrent)
        val linked = link(directory(path), EmptyMoveRecord.ACKNOWLEDGED, receipt.intent.acknowledgment()) { staged ->
            requireExact(receipt, requireCurrent, staged)
            requirePublishedChild()
        }
        val terminal = inspect(path, requireCurrent)
        if (!terminal.acknowledged || terminal.intent != receipt.intent ||
            terminal.evidence[EmptyMoveRecord.ACKNOWLEDGED.leaf]?.identity != linked ||
            existingEvidence(terminal, EmptyMoveRecord.ACKNOWLEDGED, linked) != receipt.evidence) unavailable()
        // The installed pointer is not a proof that the destination remained readable during acknowledgment.
        requirePublishedChild()
    }

    /** Resolve an exact completed but not adopted Default Move without discarding the spend or changing either library. */
    fun keepDefault(receipt: Receipt, at: Selected, requireCurrent: () -> Unit) {
        if (!receipt.canKeepDefault(at)) unavailable()
        val path = root.resolve(receipt.intent.generation.id)
        val record = EmptyMoveRecord.KEPT_DEFAULT
        requireExact(receipt, requireCurrent)
        val unfinished = receipt.evidence.keys.singleOrNull(::isKeepStage)?.let(path::resolve)
        val linked = if (unfinished == null) {
            link(directory(path), record, receipt.intent.keepDefault()) { staged ->
                requireExact(receipt, requireCurrent, staged)
            }
        } else {
            // Fresh consent may link the exact preserved closed stage; recognition alone never publishes it.
            val owner = node(unfinished) ?: unavailable()
            FileChannel.open(unfinished, WRITE, NOFOLLOW_LINKS).use { it.force(true) }
            requireExact(receipt, requireCurrent)
            val final = path.resolve(record.leaf)
            Files.createLink(final, unfinished)
            force(path)
            if (node(unfinished) != owner || node(final) != owner || !Files.isSameFile(final, unfinished)) unavailable()
            owner.identity
        }
        val terminal = inspect(path, requireCurrent)
        if (!terminal.keptDefault || terminal.intent != receipt.intent || terminal.evidence[record.leaf]?.identity != linked ||
            existingEvidence(terminal, record, linked) != receipt.evidence - listOfNotNull(unfinished?.fileName?.toString())) unavailable()
    }

    private fun link(journal: LocalLibraryDirectory, record: EmptyMoveRecord, bytes: ByteArray, check: (Path) -> Unit): Any {
        var linked: Any? = null
        journal.createEmptyMoveRecord(record, bytes, identity, onLinked = { linked = it }, beforeLink = check)
        return linked ?: unavailable()
    }

    private fun existingEvidence(receipt: Receipt, record: EmptyMoveRecord, linked: Any): Map<String, Node> =
        receipt.evidence.filterNot { (name, node) -> name == record.leaf || isPart(name) && node.identity == linked }

    private fun inspect(path: Path, requireCurrent: () -> Unit, staged: Path? = null, verifyCatalog: Boolean = true, acknowledge: Boolean = true): Receipt {
        requireCurrent()
        parents(path)
        val journal = directory(path)
        val intent = readIntent(path)
        val before = evidence(path, staged, intent)
        if (verifyCatalog) journal.verifyExportStage(intent.generation, requireCurrent)
        val completed = journal.openEmptyMoveRecord(EmptyMoveRecord.COMPLETE)?.use(intent::requireCompletion) != null
        val acknowledged = journal.openEmptyMoveRecord(EmptyMoveRecord.ACKNOWLEDGED)?.use(intent::requireAcknowledgment) != null
        val keptDefault = journal.openEmptyMoveRecord(EmptyMoveRecord.KEPT_DEFAULT)?.use(intent::requireKeepDefault) != null
        if ((acknowledged || keptDefault) && !completed || acknowledged && keptDefault) unavailable()
        if (acknowledge) {
            journal.forceExportJournal()
            force(files)
        }
        requireCurrent()
        if (evidence(path, staged, intent) != before || readIntent(path) != intent) unavailable()
        if (verifyCatalog) journal.verifyExportStage(intent.generation, requireCurrent)
        if (readIntent(path) != intent || evidence(path, staged, intent) != before) unavailable()
        if (completed) (journal.openEmptyMoveRecord(EmptyMoveRecord.COMPLETE) ?: unavailable()).use(intent::requireCompletion)
        if (acknowledged) (journal.openEmptyMoveRecord(EmptyMoveRecord.ACKNOWLEDGED) ?: unavailable()).use(intent::requireAcknowledgment)
        if (keptDefault) (journal.openEmptyMoveRecord(EmptyMoveRecord.KEPT_DEFAULT) ?: unavailable()).use(intent::requireKeepDefault)
        if (evidence(path, staged, intent) != before) unavailable()
        return Receipt(intent, completed, acknowledged, keptDefault, before)
    }

    private fun directory(path: Path) = LocalLibraryDirectory(path.toFile(), sync)

    private fun readIntent(path: Path): LibraryMoveToEmptyIntent =
        (directory(path).openEmptyMoveRecord(EmptyMoveRecord.INTENT) ?: unavailable()).use(LibraryMoveToEmptyIntent::read).also {
            if (it.generation.id != path.fileName.toString()) unavailable()
        }

    private fun evidence(path: Path, staged: Path?, intent: LibraryMoveToEmptyIntent): Map<String, Node> {
        val (parent, namespace, attempt) = parents(path)
        val permitted = EmptyMoveRecord.entries.mapTo(hashSetOf("catalog.sqlite")) { it.leaf }
        val aliases = HashSet<EmptyMoveRecord>()
        return buildMap {
            put(".", parent)
            put("..", namespace)
            put("/", attempt)
            for (leaf in names(path, MAX_SPENDS + 8)) {
                if (leaf == staged?.fileName?.toString()) continue
                val entry = path.resolve(leaf)
                val observed = node(entry) ?: unavailable()
                when {
                    leaf in permitted -> Unit
                    isSpend(leaf) -> if (observed.extent !in 1..512 ||
                        !LocalLibraryMoveAuthorization.isCanonicalAndroidRecord(entry, leaf.removeSuffix(".spent"))) unavailable()
                    isKeepStage(leaf) -> {
                        val final = path.resolve(EmptyMoveRecord.KEPT_DEFAULT.leaf)
                        if (node(path.resolve(EmptyMoveRecord.COMPLETE.leaf)) == null ||
                            observed.extent != intent.keepDefault().size.toLong() ||
                            node(final)?.let { !Files.isSameFile(entry, final) } == true) unavailable()
                        Files.newInputStream(entry, READ, NOFOLLOW_LINKS).use(intent::requireKeepDefault)
                        if (node(entry) != observed || !aliases.add(EmptyMoveRecord.KEPT_DEFAULT)) unavailable()
                    }
                    isPart(leaf) -> {
                        val record = EmptyMoveRecord.entries.filterNot { it == EmptyMoveRecord.KEPT_DEFAULT }.singleOrNull {
                            val final = path.resolve(it.leaf)
                            node(final) != null && Files.isSameFile(entry, final)
                        } ?: unavailable()
                        if (!aliases.add(record)) unavailable()
                    }
                    else -> unavailable()
                }
                put(leaf, observed)
            }
            if (!containsKey("catalog.sqlite") || !containsKey(EmptyMoveRecord.INTENT.leaf)) unavailable()
        }
    }

    private fun parents(path: Path): List<Node> =
        listOf(files, root, path).map { node(it, directory = true) ?: unavailable() }

    private fun inventory(): Map<String, Node> {
        if (node(files, directory = true) == null) unavailable()
        if (node(root, directory = true) == null) return emptyMap()
        return names(root, MAX_ATTEMPTS).associateWith {
            try { requireOpaqueId(it) } catch (_: IllegalArgumentException) { unavailable() }
            node(root.resolve(it), directory = true) ?: unavailable()
        }
    }

    private fun names(path: Path, max: Int = 6): List<String> = try {
        Files.newDirectoryStream(path).use { entries ->
            entries.asSequence().take(max + 1).map { it.fileName.toString() }.toList().also { if (it.size > max) unavailable() }
        }
    } catch (_: DirectoryIteratorException) { unavailable() }

    private fun node(path: Path, directory: Boolean = false): Node? {
        val attrs = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (_: NoSuchFileException) { return null }
        if (!(if (directory) attrs.isDirectory else attrs.isRegularFile) || path.toRealPath() != path) unavailable()
        return Node(identity(path), if (directory) 0 else attrs.size())
    }

    private fun force(path: Path) {
        if (!sync.sync(path.toFile())) unavailable()
    }

    private fun unavailable(): Nothing = throw IOException("The private Move to an empty folder needs attention")

    private fun isSpend(name: String): Boolean = name.endsWith(".spent") && name.length == 70 &&
        name.take(64).all { it in '0'..'9' || it in 'a'..'f' }

    private fun isPart(name: String) = name.startsWith(".pristinepage-") && name.endsWith(".part")
    private fun isKeepStage(name: String) = name.startsWith(".pristinepage-keep-default-") && isPart(name)

    private companion object {
        const val MAX_ATTEMPTS = 32
        const val MAX_SPENDS = 4_098
    }
}
