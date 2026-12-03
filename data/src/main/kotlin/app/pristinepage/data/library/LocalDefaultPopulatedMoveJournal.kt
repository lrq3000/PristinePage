package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.LocalLibraryDirectory.DefaultPopulatedMoveLeaf
import app.pristinepage.data.library.LocalLibraryDirectory.DefaultPopulatedMoveLeaf.*
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.model.requireOpaqueId
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean

/** Two private closed catalogs bind the Default source and merged destination independently. Only the issuing writer can record completion. */
internal class LocalDefaultPopulatedMoveJournal(
    private val files: Path, private val sync: DirectorySync = PlatformDirectorySync, private val identity: (Path) -> Any,
) {
    private val namespace = files.resolve("library-default-populated-move-v1")

    data class Node(val identity: Any, val extent: Long)
    data class Receipt(val intent: DefaultPopulatedMoveIntent, val completed: Boolean, val acknowledged: Boolean,
        val keptDefault: Boolean, internal val evidence: Map<String, Node>,
    ) {
        fun requirePendingReconnect(current: Selected): DefaultPopulatedMoveIntent? {
            if (acknowledged || keptDefault) return null
            if (!completed || current != intent.adopted) throw IOException("The pending Move does not match this Reconnect")
            return intent
        }
    }

    sealed interface LiveWriter {
        val intent: DefaultPopulatedMoveIntent
        fun claimPublication()
        fun requireWriter()
        fun requireFirstMutation()
        /** Invoke only after the exact live publisher and all its provider scopes have closed. A recovered receipt offers no such token. */
        fun complete(published: LibraryMergePublication.ClosedDefaultPublication, requireCurrent: () -> Unit): Receipt
    }

    fun allocate(operation: String, requireCurrent: () -> Unit): FreshStage {
        val path = attempt(operation)
        requireCurrent()
        if (inventory().size >= MAX_ATTEMPTS) unavailable()
        if (node(namespace, directory = true) == null) {
            Files.createDirectory(namespace)
            force(files)
        }
        requireCurrent()
        try { Files.createDirectory(path) } catch (_: FileAlreadyExistsException) { unavailable() }
        val owner = baseEvidence(path)
        force(namespace)
        requireCurrent()
        if (evidence(path) != owner || owner.keys != PARENTS) unavailable()
        return FreshStage(path, owner, requireCurrent)
    }

    /** Expected feasibility refusals must not take up one of the retained operation slots. */
    suspend fun allocateAfterPreflight(operation: String, requireCurrent: () -> Unit, preflight: suspend () -> Unit): FreshStage {
        requireOpaqueId(operation)
        requireCurrent()
        preflight()
        return allocate(operation, requireCurrent)
    }

    inner class FreshStage internal constructor(private val path: Path, private val owner: Map<String, Node>,
        private val requireCurrent: () -> Unit,
    ) {
        val source: Path = path.resolve(SOURCE.nameOnDisk)
        val catalog: Path = path.resolve(CANDIDATE.nameOnDisk)
        private val started = AtomicBoolean()

        fun start(intent: DefaultPopulatedMoveIntent): LiveWriter {
            if (path != attempt(intent.merge.candidate.id) || !started.compareAndSet(false, true)) unavailable()
            return recordIntent(path, owner, intent, requireCurrent)
        }
    }

    private fun recordIntent(path: Path, owner: Map<String, Node>, intent: DefaultPopulatedMoveIntent,
        requireCurrent: () -> Unit,
    ): LiveWriter {
        val store = directory(path)
        requireCurrent()
        val staged = evidence(path)
        if (staged.keys != PARENTS + STAGES || staged.filterKeys { it in PARENTS } != owner) unavailable()
        fun requireStages(expected: Map<String, Node>, ownPart: Path? = null) {
            requireCurrent()
            if (evidence(path, ownPart) != expected) unavailable()
        }
        store.requireAndForceDefaultMoveSource(intent.merge.incoming) { requireStages(staged) }
        store.requireAndForceClosedCatalog(intent.merge.candidate) { requireStages(staged) }
        store.anchorDefaultMoveCatalogs()
        val anchored = evidence(path)
        if (anchored.keys != PARENTS + STAGES + OWNERS || anchored.filterKeys { it !in OWNERS } != staged) unavailable()
        force(namespace)
        force(files)
        val linked = store.createDefaultPopulatedMoveRecord(INTENT, intent.encode(), identity) { part ->
            verifyCatalogs(store, intent) { requireStages(anchored, part) }
            requireStages(anchored, part)
        }
        val issued = read(path, requireCurrent) ?: unavailable()
        if (issued.intent != intent || issued.completed || issued.evidence[INTENT.nameOnDisk]?.identity != linked ||
            issued.evidence - INTENT.nameOnDisk != anchored
        ) unavailable()
        return Started(path, issued, requireCurrent)
    }

    /** Closed staging without any record means no writer was admitted; any unexplained partial or contradictory record refuses. */
    fun inspect(operation: String, requireCurrent: () -> Unit): Receipt? {
        requireCurrent()
        val path = attempt(operation)
        if (node(files, directory = true) == null) unavailable()
        if (node(namespace, directory = true) == null || node(path, directory = true) == null) return null
        return read(path, requireCurrent)
    }

    /** Receipt discovery cannot recover a provider scope or reconsider an operation bound to any other selection. */
    fun pending(current: Selected, requireCurrent: () -> Unit): Receipt? = pending(current, requireCurrent, observeOnly = false)

    fun observePending(current: Selected): Receipt? = pending(current, {}, observeOnly = true)

    fun requireInventoryClear(current: Selected, requireCurrent: () -> Unit) {
        if (pending(current, requireCurrent, observeOnly = true) != null) unavailable()
    }

    private fun pending(current: Selected, requireCurrent: () -> Unit, observeOnly: Boolean): Receipt? {
        requireCurrent()
        val before = inventory()
        var pending: Receipt? = null
        for (operation in before.keys) {
            val entry = read(attempt(operation), requireCurrent, observeOnly = observeOnly) ?: continue
            if (entry.acknowledged) {
                if (current == entry.intent.issuer) unavailable()
                continue
            }
            if (entry.keptDefault) {
                if (current == entry.intent.adopted) unavailable()
                continue
            }
            if (pending != null || current != entry.intent.issuer && (current != entry.intent.adopted || !entry.completed)) unavailable()
            pending = entry
        }
        requireCurrent()
        if (inventory() != before) unavailable()
        return pending
    }

    fun acknowledge(receipt: Receipt, current: Selected, requireCurrent: () -> Unit, requirePublishedChild: () -> Unit) {
        if (current != receipt.intent.adopted) unavailable()
        finish(receipt, ACKNOWLEDGED, receipt.intent.acknowledgment(), requireCurrent, requirePublishedChild)
    }

    /** Only the exact completed issuing attempt may receive an explicit non-destructive disposition. */
    fun keepDefault(receipt: Receipt, current: Selected, requireCurrent: () -> Unit) {
        if (current != receipt.intent.issuer) unavailable()
        finish(receipt, KEPT_DEFAULT, receipt.intent.keepDefault(), requireCurrent) {}
    }

    fun requireExact(receipt: Receipt, requireCurrent: () -> Unit) {
        if (inspect(receipt.intent.merge.candidate.id, requireCurrent) != receipt) unavailable()
    }

    fun withSource(receipt: Receipt, requireCurrent: () -> Unit, readProjection: (java.io.File) -> Unit) {
        requireExact(receipt, requireCurrent)
        readProjection(attempt(receipt.intent.merge.candidate.id).resolve(SOURCE.nameOnDisk).toFile())
        requireExact(receipt, requireCurrent)
    }

    private fun finish(receipt: Receipt, leaf: DefaultPopulatedMoveLeaf, bytes: ByteArray, requireCurrent: () -> Unit,
        requireLive: () -> Unit,
    ) {
        val path = attempt(receipt.intent.merge.candidate.id)
        if (!receipt.completed || receipt.acknowledged || receipt.keptDefault || read(path, requireCurrent) != receipt) unavailable()
        val linked = directory(path).createDefaultPopulatedMoveRecord(leaf, bytes, identity) { part ->
            if (read(path, requireCurrent, part) != receipt) unavailable()
            requireLive()
            requireCurrent()
        }
        val after = read(path, requireCurrent) ?: unavailable()
        if (after != receipt.copy(acknowledged = leaf == ACKNOWLEDGED, keptDefault = leaf == KEPT_DEFAULT,
                evidence = after.evidence) || after.evidence[leaf.nameOnDisk]?.identity != linked ||
            after.evidence - leaf.nameOnDisk != receipt.evidence
        ) unavailable()
        requireLive()
        requireCurrent()
    }

    private inner class Started(private val path: Path, private val issued: Receipt, private val requireCurrent: () -> Unit) : LiveWriter {
        private val spent = AtomicBoolean()
        private val publicationClaimed = AtomicBoolean()
        override val intent: DefaultPopulatedMoveIntent get() = issued.intent

        override fun claimPublication() {
            requireWriter()
            if (!publicationClaimed.compareAndSet(false, true)) unavailable()
        }

        override fun requireWriter() {
            if (spent.get()) unavailable()
            requireCurrent()
            val current = baseEvidence(path)
            if (current != issued.evidence ||
                readIntent(path) != issued.intent || TERMINALS.any { node(path.resolve(it)) != null }
            ) unavailable()
        }

        override fun requireFirstMutation() {
            requireWriter()
            if (evidence(path) != issued.evidence) unavailable()
            verifyCatalogs(directory(path), issued.intent, ::requireWriter)
            requireWriter()
            if (evidence(path) != issued.evidence) unavailable()
        }

        override fun complete(published: LibraryMergePublication.ClosedDefaultPublication, requireCurrent: () -> Unit): Receipt {
            if (!spent.compareAndSet(false, true) || !publicationClaimed.get() ||
                published.generationFor(this) != issued.intent.merge.candidate
            ) unavailable()
            fun requireOwner() {
                this.requireCurrent()
                requireCurrent()
            }
            val pending = read(path, ::requireOwner) ?: unavailable()
            if (pending.copy(evidence = pending.evidence.filterKeys { !isSpend(it) }) != issued) unavailable()
            val linked = directory(path).createDefaultPopulatedMoveRecord(COMPLETION, issued.intent.completion(), identity) { part ->
                if (read(path, ::requireOwner, part) != pending) unavailable()
            }
            val completed = read(path, ::requireOwner) ?: unavailable()
            if (!completed.completed || completed.intent != issued.intent ||
                completed.evidence[COMPLETION.nameOnDisk]?.identity != linked ||
                completed.evidence - COMPLETION.nameOnDisk != pending.evidence
            ) unavailable()
            return completed
        }
    }

    private fun read(path: Path, requireCurrent: () -> Unit, part: Path? = null, observeOnly: Boolean = false): Receipt? {
        requireCurrent()
        val before = evidence(path, part)
        if (INTENT.nameOnDisk !in before) {
            if (before.keys.any { it !in PARENTS && it !in STAGES && it !in OWNERS }) unavailable()
            return null
        }
        if (!before.keys.containsAll(STAGES + OWNERS)) unavailable()
        val completed = COMPLETION.nameOnDisk in before
        val acknowledged = ACKNOWLEDGED.nameOnDisk in before
        val keptDefault = KEPT_DEFAULT.nameOnDisk in before
        if ((acknowledged || keptDefault) && !completed || acknowledged && keptDefault) unavailable()
        val intent = readIntent(path)
        val store = directory(path)
        fun verify() {
            if (!observeOnly) verifyCatalogs(store, intent, requireCurrent)
            if (readIntent(path) != intent) unavailable()
            if (completed) {
                (store.openDefaultPopulatedMoveLeaf(COMPLETION) ?: unavailable()).use(intent::requireCompletion)
            }
            if (acknowledged) (store.openDefaultPopulatedMoveLeaf(ACKNOWLEDGED) ?: unavailable()).use(intent::requireAcknowledgment)
            if (keptDefault) (store.openDefaultPopulatedMoveLeaf(KEPT_DEFAULT) ?: unavailable()).use(intent::requireKeepDefault)
            requireCurrent()
            if (evidence(path, part) != before) unavailable()
        }
        verify()
        if (!observeOnly) {
            force(path)
            force(namespace)
            force(files)
        }
        verify()
        return Receipt(intent, completed, acknowledged, keptDefault, before)
    }

    private fun readIntent(path: Path): DefaultPopulatedMoveIntent =
        (directory(path).openDefaultPopulatedMoveLeaf(INTENT) ?: unavailable()).use(DefaultPopulatedMoveIntent::read).also {
            if (it.merge.candidate.id != path.fileName.toString()) unavailable()
        }

    private fun verifyCatalogs(store: LocalLibraryDirectory, intent: DefaultPopulatedMoveIntent, checkpoint: () -> Unit) {
        (store.openDefaultPopulatedMoveLeaf(SOURCE) ?: unavailable()).use { intent.merge.incoming.verifyCatalog(it, checkpoint) }
        (store.openDefaultPopulatedMoveLeaf(CANDIDATE) ?: unavailable()).use { intent.merge.candidate.verifyCatalog(it, checkpoint) }
    }

    private fun baseEvidence(path: Path): Map<String, Node> = buildMap {
        put(".", node(files, directory = true) ?: unavailable())
        put("..", node(namespace, directory = true) ?: unavailable())
        put("/", node(path, directory = true) ?: unavailable())
        for (leaf in listOf(SOURCE, CANDIDATE, INTENT)) node(path.resolve(leaf.nameOnDisk))?.let { put(leaf.nameOnDisk, it) }
        for ((stage, owner) in OWNERS_BY_STAGE) {
            val anchor = node(path.resolve(owner)) ?: continue
            if (get(stage) != anchor || !Files.isSameFile(path.resolve(stage), path.resolve(owner))) unavailable()
            put(owner, anchor)
        }
        for (leaf in STAGES) for (suffix in SIDECARS) {
            if (node(path.resolve(leaf + suffix)) != null) unavailable()
        }
    }

    private fun evidence(path: Path, part: Path? = null): Map<String, Node> = try {
        val base = baseEvidence(path)
        Files.newDirectoryStream(path).use { entries ->
            val names = entries.asSequence().take(MAX_LEAVES + 1).toList()
            if (names.size > MAX_LEAVES || part != null && part !in names) unavailable()
            buildMap {
                putAll(base)
                for (entry in names) {
                    if (entry == part) continue
                    val leaf = entry.fileName.toString()
                    val observed = node(entry) ?: unavailable()
                    when {
                        leaf in STAGES || leaf in OWNERS || leaf == INTENT.nameOnDisk -> if (base[leaf] != observed) unavailable()
                        leaf in TERMINALS -> put(leaf, observed)
                        isSpend(leaf) -> {
                            if (observed.extent !in 1..512 ||
                                !LocalLibraryMoveAuthorization.isCanonicalAndroidRecord(entry, leaf.removeSuffix(".spent")) ||
                                node(entry) != observed
                            ) unavailable()
                            put(leaf, observed)
                        }
                        // An unexplained partial remains unresolved; only this invocation may exclude its exact staging path.
                        else -> unavailable()
                    }
                }
                if (baseEvidence(path) != base) unavailable()
            }
        }
    } catch (_: DirectoryIteratorException) { unavailable() }

    private fun attempt(operation: String): Path {
        requireOpaqueId(operation)
        return namespace.resolve(operation)
    }

    private fun inventory(): Map<String, Node> {
        if (node(files, directory = true) == null) unavailable()
        if (node(namespace, directory = true) == null) return emptyMap()
        try {
            return Files.newDirectoryStream(namespace).use { entries ->
                val paths = entries.asSequence().take(MAX_ATTEMPTS + 1).toList()
                if (paths.size > MAX_ATTEMPTS) unavailable()
                paths.associate { path ->
                    val operation = path.fileName.toString()
                    try { requireOpaqueId(operation) } catch (_: IllegalArgumentException) { unavailable() }
                    operation to (node(path, directory = true) ?: unavailable())
                }
            }
        } catch (_: DirectoryIteratorException) { unavailable() }
    }

    private fun node(path: Path, directory: Boolean = false): Node? {
        val attrs = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (_: NoSuchFileException) { return null }
        if (!(if (directory) attrs.isDirectory else attrs.isRegularFile) || path.toRealPath() != path) unavailable()
        return Node(identity(path), if (directory) 0 else attrs.size())
    }

    private fun directory(path: Path) = LocalLibraryDirectory(path.toFile(), sync)

    private fun force(path: Path) {
        if (!sync.sync(path.toFile())) unavailable()
    }

    private fun unavailable(): Nothing = throw IOException("The private Default Move to a populated folder needs attention")

    private fun isSpend(name: String) = name.length == 70 && name.endsWith(".spent") &&
        name.take(64).all { it in '0'..'9' || it in 'a'..'f' }

    private companion object {
        val PARENTS = setOf(".", "..", "/")
        val STAGES = setOf(DefaultPopulatedMoveLeaf.SOURCE.nameOnDisk, DefaultPopulatedMoveLeaf.CANDIDATE.nameOnDisk)
        val OWNERS_BY_STAGE = mapOf(SOURCE.nameOnDisk to SOURCE_OWNER.nameOnDisk, CANDIDATE.nameOnDisk to CANDIDATE_OWNER.nameOnDisk)
        val OWNERS = OWNERS_BY_STAGE.values.toSet()
        val TERMINALS = setOf(COMPLETION.nameOnDisk, ACKNOWLEDGED.nameOnDisk, KEPT_DEFAULT.nameOnDisk)
        val SIDECARS = listOf("-wal", "-shm", "-journal")
        const val MAX_ATTEMPTS = 4
        const val MAX_LEAVES = 4_098 + 9
    }
}
