package app.pristinepage.data.library

import app.pristinepage.data.library.LocalLibraryDirectory.MergeNode
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.model.requireOpaqueId
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

internal class SelectedImportNeedsAttention : IOException("An earlier Import needs attention before changing the library")

/** Requires the selected writer lane and a stable, app-private parent. It never reopens a provider or removes evidence. */
internal class LocalSelectedMergeAttempts(private val root: Path, private val openJournal: (Path) -> LocalLibraryMergeJournal) {
    data class Fresh(val journal: LocalLibraryMergeJournal, val stage: Path)

    /** Find the single attempt for this private selection. The caller owns the lane; no provider is opened. */
    fun discoverMove(current: LocalSelectedLibraryAuthority.Selected.Folder,
        recovering: CompletedImport? = null, checkpoint: () -> Unit = {},
    ): LocalLibraryMergeJournal.SelectedState? {
        if (!directoryPresent(root)) return null
        requireKnownNamespace()
        val stages = root.resolve("merge-stages")
        if (!directoryPresent(stages)) return null
        val journal = openJournal(root)
        if (journal.rootPath != root) throw IOException("The selected Move journal does not match the attempt root")
        var matching: LocalLibraryMergeJournal.SelectedState? = null
        try {
            Files.newDirectoryStream(stages).use { entries ->
                var count = 0
                var incomplete = false
                for (path in entries) {
                    checkpoint()
                    if (++count > MAX_RETAINED || !directoryPresent(path)) throw unknownEvidence()
                    val id = path.fileName.toString()
                    try { requireOpaqueId(id) } catch (_: IllegalArgumentException) { throw unknownEvidence() }
                    // A stage allocated before its canonical intent might already be uncertain; do not rediscover it as a new confirmation.
                    val retained = journal.inspectForMoveDiscovery(id, checkpoint) { phase, identity ->
                        requireKnownNamespace()
                        if (!directoryPresent(stages) || !directoryPresent(path)) throw unknownEvidence()
                        if (!phase.completed && phase.move == null && phase.intent.issuingImport == null) throw unknownEvidence()
                        readAttemptInventory(path, phase, checkpoint, identity)
                    } ?: throw unknownEvidence()
                    // The allocator cannot create another stage while an earlier attempt is incomplete.
                    if (!retained.completed) {
                        if (incomplete) throw unknownEvidence()
                        incomplete = true
                    }
                    if (retained.intent.issuingImport != null) {
                        if (retained.intent == recovering?.intent && retained.completed) {
                            retained.intent.requireSelectedImportIssuer(current)
                        } else requireImportAlreadyAdopted(retained, current)
                        continue
                    }
                    val move = retained.move ?: continue // Only a completed, bounded detached receipt reaches this branch.
                    if (!move.belongsTo(retained, current)) {
                        // An unrelated binding excludes recovery, not the unresolved operation itself.
                        if (!retained.acknowledged) throw unknownEvidence()
                        continue
                    }
                    if (retained.acknowledged) continue // Exact adopted receipt, not the next Move's issuing evidence.
                    if (matching != null) throw IOException("Multiple retained Moves match the current selection")
                    matching = retained
                }
            }
        } catch (_: DirectoryIteratorException) { throw unknownEvidence() }
        checkpoint()
        return matching
    }

    private fun requireImportAlreadyAdopted(state: LocalLibraryMergeJournal.SelectedState, current: LocalSelectedLibraryAuthority.Selected.Folder) {
        val intent = state.intent
        val issuing = checkNotNull(intent.issuingImport)
        val activation = current.selection.identity.activation
        if (activation == issuing.activation) {
            intent.requireSelectedImportIssuer(current)
            throw SelectedImportNeedsAttention()
        }
        if (!state.completed || activation <= issuing.activation) throw unknownEvidence()
        // All competing live cutovers are fenced at the issuing activation. A verified later private pointer is not permission to replay.
        if (activation > issuing.activation + 1) return
        if (current.expectedGeneration != intent.candidate) throw unknownEvidence()
        val grant = current.grant
        val exactChild = current.selection.copy(location = Location.Folder(grant.grantId, intent.candidate.id),
            identity = current.selection.identity.copy(libraryId = intent.candidate.libraryId))
        if (LocalSelectedLibraryAuthority.boundSelection(exactChild, grant, intent.candidate) != current.selection) throw unknownEvidence()
        val previous = current.selection.copy(location = Location.Folder(grant.grantId, intent.destination.id),
            identity = current.selection.identity.copy(activation = issuing.activation))
        val predecessor = LocalSelectedLibraryAuthority.boundSelection(previous, grant, intent.destination)
        intent.requireSelectedImportIssuer(LocalSelectedLibraryAuthority.Selected.Folder(predecessor, grant, intent.destination))
    }

    /** Competing operations cannot leave an unresolved Move or active Import behind at its issuing selection. */
    fun requireNoUnsettledMove(current: LocalSelectedLibraryAuthority.Selected.Folder, checkpoint: () -> Unit = {}) {
        if (discoverMove(current, checkpoint = checkpoint) != null) throw IOException("An earlier Move needs attention before changing the library")
        checkpoint()
    }

    data class CompletedImport(val intent: LibraryMergeIntent, internal val privateNodes: Map<String, MergeNode>)

    /** The observed child nominates a private operation. This observes only the exact typed receipt and closed retained files, not the provider. */
    fun inspectCompletedImport(operation: String, issuer: LocalSelectedLibraryAuthority.Selected.Folder,
        checkpoint: () -> Unit = {},
    ): CompletedImport? {
        requireOpaqueId(operation)
        checkpoint()
        if (!directoryPresent(root)) return null
        requireKnownNamespace()
        val stages = root.resolve("merge-stages")
        val attempt = stages.resolve(operation)
        if (!directoryPresent(stages) || !directoryPresent(attempt)) return null
        val journal = openJournal(root)
        if (journal.rootPath != root) throw unknownEvidence()
        var nodes: Map<String, MergeNode>? = null
        val observed = try {
            journal.inspectForMoveDiscovery(operation, checkpoint) { phase, identity ->
                requireKnownNamespace()
                if (!directoryPresent(stages) || !directoryPresent(attempt)) throw unknownEvidence()
                val named = readAttemptInventory(attempt, phase, checkpoint, identity)
                // Pin the directory as well as its files; retaining the same hard links does not preserve the attempt owner.
                val attrs = Files.readAttributes(attempt, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attrs.isDirectory) throw unknownEvidence()
                (named + ("" to MergeNode(identity(attempt, attrs), 0))).also { nodes = it }
            }
        } catch (_: DirectoryIteratorException) { throw unknownEvidence() } ?: throw unknownEvidence()
        if (observed.intent.issuingImport == null) return null
        if (!observed.completed || observed.move != null || observed.acknowledged) throw SelectedImportNeedsAttention()
        observed.intent.requireSelectedImportIssuer(issuer)
        checkpoint()
        return CompletedImport(observed.intent, checkNotNull(nodes))
    }

    fun requireImportRecoveryScope(issuer: LocalSelectedLibraryAuthority.Selected.Folder, receipt: CompletedImport, checkpoint: () -> Unit) {
        if (discoverMove(issuer, receipt, checkpoint) != null ||
            inspectCompletedImport(receipt.intent.candidate.id, issuer, checkpoint) != receipt
        ) throw unknownEvidence()
    }

    /** This read-only admission does not allocate an attempt, consume a grant, or nominate a new writer. */
    fun inspectCompletedMove(operation: String, checkpoint: () -> Unit = {}): LocalLibraryMergeJournal.SelectedState? {
        requireOpaqueId(operation)
        if (!directoryPresent(root)) return null
        requireKnownNamespace()
        val stages = root.resolve("merge-stages")
        val attempt = stages.resolve(operation)
        if (!directoryPresent(stages) || !directoryPresent(attempt)) return null
        val journal = openJournal(root)
        if (journal.rootPath != root) throw IOException("The selected Move journal does not match the attempt root")
        return journal.inspectCompletedMove(operation, checkpoint) { state, identity ->
            requireKnownNamespace()
            if (!directoryPresent(stages) || !directoryPresent(attempt)) throw unknownEvidence()
            try { readAttemptInventory(attempt, state, checkpoint, identity) }
            catch (_: DirectoryIteratorException) { throw unknownEvidence() }
        }
    }

    fun acknowledgeMove(expected: LocalLibraryMergeJournal.SelectedState, adopted: LocalSelectedLibraryAuthority.Selected.Folder,
        checkpoint: () -> Unit = {}, requireCurrent: () -> Unit,
    ) {
        val operation = expected.intent.candidate.id
        val stages = root.resolve("merge-stages")
        val attempt = stages.resolve(operation)
        if (!directoryPresent(root) || !directoryPresent(stages) || !directoryPresent(attempt)) throw unknownEvidence()
        requireKnownNamespace()
        val journal = openJournal(root)
        if (journal.rootPath != root) throw unknownEvidence()
        try {
            journal.acknowledgeMove(expected, adopted, checkpoint, requireCurrent) { state, identity, ownedStage ->
                requireKnownNamespace()
                if (!directoryPresent(stages) || !directoryPresent(attempt)) throw unknownEvidence()
                readAttemptInventory(attempt, state, checkpoint, identity, ownedStage)
            }
        } catch (_: DirectoryIteratorException) { throw unknownEvidence() }
    }

    /** Exact-ID refusal only. Absence neither admits a new write nor clears the rest of the namespace. */
    fun requireUnused(operation: String) {
        requireOpaqueId(operation)
        if (!directoryPresent(root)) return
        requireKnownNamespace()
        val stages = root.resolve("merge-stages")
        if (directoryPresent(stages) && directoryPresent(stages.resolve(operation))) {
            throw IOException("The selected merge operation cannot be repeated")
        }
    }

    fun allocate(operation: String, checkpoint: () -> Unit = {}, requireAuthority: () -> Unit = {}): Fresh {
        requireUnused(operation)
        val parent = checkNotNull(root.parent)
        if (!directoryPresent(parent)) throw IOException("Private library files are unavailable")
        fun createFresh(path: Path): Path {
            requireAuthority()
            checkpoint()
            return Files.createDirectory(path)
        }
        if (!directoryPresent(root)) createFresh(root)
        val stages = root.resolve("merge-stages")
        requireKnownNamespace()
        if (!directoryPresent(stages)) createFresh(stages)
        val journal = openJournal(root)
        if (journal.rootPath != root) throw IOException("The selected merge journal does not match the attempt root")
        val stage = stages.resolve(operation)
        if (directoryPresent(stage)) throw IOException("The selected merge operation cannot be repeated")
        try {
            Files.newDirectoryStream(stages).use { entries ->
                var retained = 0
                for (entry in entries) {
                    checkpoint()
                    if (++retained >= MAX_RETAINED) throw IOException("Retained selected merge attempts need attention")
                    val id = entry.fileName.toString()
                    try { requireOpaqueId(id) } catch (_: IllegalArgumentException) { throw unknownEvidence() }
                    val state = if (id != operation && directoryPresent(entry)) journal.inspectSelected(id, checkpoint) else null
                    if (state?.completed != true) {
                        throw IOException("An earlier selected merge is unresolved")
                    }
                    readAttemptInventory(entry, state, checkpoint)
                }
            }
        } catch (_: DirectoryIteratorException) { throw unknownEvidence() }
        return Fresh(journal, createFresh(stage))
    }

    private fun readAttemptInventory(attempt: Path, state: LocalLibraryMergeJournal.SelectedState, checkpoint: () -> Unit,
        identity: ((Path, BasicFileAttributes) -> Any)? = null,
        ownedStage: Path? = null,
    ): Map<String, MergeNode> {
        val journalRecords = buildSet {
            add("merge.intent")
            if (state.move != null) add("move.intent")
            if (state.completed) add("selected-merge.complete")
            if (state.acknowledged) add("move.ack")
        }
        val records = journalRecords + "catalog.sqlite"
        val knownRecords = HashSet<String>()
        val linkedRecords = HashSet<String>()
        val inventory = HashMap<String, MergeNode>()
        var spends = 0
        Files.newDirectoryStream(attempt).use { entries ->
            for (entry in entries) {
                checkpoint()
                val attrs = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attrs.isRegularFile) throw unknownEvidence()
                // Only the exclusive publisher can supply an exact staged acknowledgment before its final link.
                if (entry == ownedStage) continue
                val name = entry.fileName.toString()
                when {
                    name in records -> if (!knownRecords.add(name)) throw unknownEvidence()
                    SPEND.matches(name) -> if (++spends > RoomLibrarySavedCatalog.MAX_PAGES + 2 || attrs.size() !in 1..512) {
                        throw unknownEvidence()
                    }
                    name.startsWith(".pristinepage-") && name.endsWith(".part") -> {
                        // A previous force may have reached the final hard link without removing its own temporary name.
                        val matched = journalRecords.singleOrNull { leaf ->
                            val final = attempt.resolve(leaf)
                            Files.isRegularFile(final, NOFOLLOW_LINKS) && Files.isSameFile(entry, final)
                        }
                        if (matched == null || !linkedRecords.add(matched)) throw unknownEvidence()
                    }
                    else -> throw unknownEvidence()
                }
                if (identity != null && inventory.put(name, MergeNode(identity(entry, attrs), attrs.size())) != null) throw unknownEvidence()
            }
        }
        if (knownRecords != records) throw unknownEvidence()
        return inventory
    }

    private fun requireKnownNamespace() {
        try {
            Files.newDirectoryStream(root).use { entries ->
                val remaining = entries.iterator()
                if (remaining.hasNext() && (remaining.next().fileName.toString() != "merge-stages" || remaining.hasNext())) {
                    throw unknownEvidence()
                }
            }
        } catch (_: DirectoryIteratorException) { throw unknownEvidence() }
    }

    private fun directoryPresent(path: Path): Boolean {
        val attributes = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (_: NoSuchFileException) { return false }
        if (!attributes.isDirectory || path.toRealPath() != path) throw unknownEvidence()
        return true
    }

    private fun unknownEvidence() = IOException("Private selected merge storage retains unexplained evidence")

    private companion object {
        const val MAX_RETAINED = 4
        val SPEND = Regex("[a-f0-9]{64}\\.spent")
    }
}
