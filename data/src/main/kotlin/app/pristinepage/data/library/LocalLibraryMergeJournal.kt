package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.LocalLibraryDirectory.MergeNode
import app.pristinepage.data.library.LocalLibraryDirectory.SelectedMergeEvidence
import app.pristinepage.data.library.LocalLibraryDirectory.SelectedMoveRecord
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean

/** Binds an app-owned closed stage under private scratch. Callers must retain exclusive ownership and know the ancestor's own directory entry is durable. */
internal class LocalLibraryMergeJournal(
    root: File, private val durableAncestor: Path, directorySync: DirectorySync = PlatformDirectorySync,
    private val nodeIdentity: (Path, BasicFileAttributes) -> Any = { _, attrs ->
        attrs.fileKey() ?: throw IOException("The private merge node cannot be identified")
    },
) {
    private val scratch = LocalLibraryDirectory(root, directorySync)
    val rootPath: Path get() = scratch.rootPath

    data class SelectedState(val intent: LibraryMergeIntent, val completed: Boolean, val move: SelectedLibraryMoveIntent? = null,
        val acknowledged: Boolean = false)

    sealed interface SelectedCompletion {
        /** Only the issuing live writer may call this, after exact destination readback and provider scope closure. */
        fun recordCompletion(published: LibraryGeneration, checkpoint: () -> Unit = {}, requireOwner: () -> Unit = {})
    }

    /** Unlike the replayable local journal, this can only start in a freshly allocated selected attempt. */
    fun startSelected(intent: LibraryMergeIntent, checkpoint: () -> Unit = {}, requireOwner: () -> Unit = {},
        move: SelectedLibraryMoveIntent? = null,
    ): SelectedCompletion {
        val id = intent.candidate.id
        requireOwner()
        move?.requireExactMerge(intent)
        scratch.requireFreshSelectedMergeStage(id)
        val initial = if (move == null) null else scratch.selectedMergeEvidence(id, nodeIdentity) ?: conflict()
        verifyStage(intent, checkpoint)
        scratch.forceMergeStage(id, durableAncestor, intent.candidate.catalog.byteCount)
        checkpoint()
        fun requirePendingStage() {
            verifyStage(intent, checkpoint)
            requireOwner()
            checkpoint()
        }
        // A Move is not allowed to start its generic merge, let alone write to a provider, without its durable side record.
        val exact = if (move != null && initial != null) {
            val moveNode = scratch.createBoundMoveRecord(id, SelectedMoveRecord.MOVE_INTENT, move.encode(), nodeIdentity, ::requirePendingStage)
            val afterMove = initial.copy(move = moveNode)
            fun requireMoveStage() {
                requirePendingStage()
                if (scratch.selectedMergeEvidence(id, nodeIdentity) != afterMove) conflict()
            }
            val mergeNode = scratch.createBoundMoveRecord(id, SelectedMoveRecord.MERGE_INTENT, intent.encode(), nodeIdentity, ::requireMoveStage)
            afterMove.copy(intent = mergeNode)
        } else {
            scratch.createMergeIntent(id, intent.encode(), ::requirePendingStage)
            null
        }
        val pending = SelectedState(intent, false, move)
        if (inspectSelected(id, checkpoint, exact) != pending) conflict()
        requireOwner()
        return LiveSelectedCompletion(pending, exact)
    }

    /** Revalidate known private records without authorizing provider access, delivery, or another write. */
    fun inspectSelected(generation: String, checkpoint: () -> Unit = {}): SelectedState? =
        inspectSelected(generation, checkpoint, null, null)

    /** Admit only a complete Move and only while the caller verifies its bounded retained inventory. */
    fun inspectCompletedMove(generation: String, checkpoint: () -> Unit,
        observeInventory: (SelectedState, (Path, BasicFileAttributes) -> Any) -> Map<String, MergeNode>,
    ): SelectedState? =
        inspectSelected(generation, checkpoint, null) { state ->
            if (state.completed && state.move != null) observeInventory(state, nodeIdentity) else null
        }?.takeIf { it.completed && it.move != null }

    /** Discovery cannot skip an unexplained attempt merely because it is not the matching completed Move. */
    fun inspectForMoveDiscovery(generation: String, checkpoint: () -> Unit,
        observeInventory: (SelectedState, (Path, BasicFileAttributes) -> Any) -> Map<String, MergeNode>,
    ): SelectedState? = inspectSelected(generation, checkpoint, null) { observeInventory(it, nodeIdentity) }

    /** The caller independently verified both roots and the adopted pointer. Acknowledgment records no provider or cleanup authority. */
    fun acknowledgeMove(expected: SelectedState, adopted: LocalSelectedLibraryAuthority.Selected.Folder,
        checkpoint: () -> Unit, requireCurrent: () -> Unit,
        inventory: (SelectedState, (Path, BasicFileAttributes) -> Any, Path?) -> Map<String, MergeNode>,
    ) {
        val move = expected.move ?: conflict()
        val candidate = expected.intent.candidate
        move.requireExactMerge(expected.intent)
        if (!expected.completed || move.adoptedSelection(candidate) != adopted) conflict()
        requireCurrent()
        val exact = scratch.selectedMergeEvidence(candidate.id, nodeIdentity) ?: conflict()
        var retained = emptyMap<String, MergeNode>()
        val before = inspectSelected(candidate.id, checkpoint, exact) { inventory(it, nodeIdentity, null).also { nodes -> retained = nodes } }
            ?: conflict()
        if (before.copy(acknowledged = false) != expected.copy(acknowledged = false)) conflict()
        requireCurrent()
        if (before.acknowledged) return

        val published = scratch.createBoundMoveAcknowledgment(candidate.id, acknowledgmentBytes(expected.intent, move), nodeIdentity) { ownedStage ->
            val observed = inspectSelected(candidate.id, checkpoint, exact) { state ->
                inventory(state, nodeIdentity, ownedStage).also { if (it != retained) conflict() }
            }
            if (observed != before) conflict()
            requireCurrent()
        }
        val after = inspectSelected(candidate.id, checkpoint, exact.copy(acknowledgment = published)) { state ->
            inventory(state, nodeIdentity, null).also { nodes ->
                val ack = SelectedMoveRecord.ADOPTED.leaf
                if (nodes[ack] != published || nodes - ack != retained) conflict()
            }
        }
        if (after != before.copy(acknowledged = true)) conflict()
        requireCurrent()
    }

    private fun inspectSelected(generation: String, checkpoint: () -> Unit, expected: SelectedMergeEvidence?,
        observeInventory: ((SelectedState) -> Map<String, MergeNode>?)? = null,
    ): SelectedState? {
        checkpoint()
        val evidence = scratch.selectedMergeEvidence(generation, nodeIdentity) ?: return null
        if (expected != null && evidence != expected) conflict()
        val state = readSelected(generation) ?: throw IOException("The selected merge retains evidence without a durable intent")
        val exactBytes = state.intent.candidate.catalog.byteCount
        if (evidence.intent == null || (evidence.completion != null) != state.completed ||
            (evidence.move != null) != (state.move != null) || (evidence.acknowledgment != null) != state.acknowledged ||
            evidence.catalog?.byteCount != exactBytes
        ) conflict()
        fun requireEvidence() {
            if (scratch.selectedMergeEvidence(generation, nodeIdentity) != evidence) conflict()
        }
        val retained = observeInventory?.invoke(state)
        requireEvidence()
        scratch.forceMergeStage(generation, durableAncestor, exactBytes)
        verifyStage(state.intent, checkpoint)
        if (readSelected(generation) != state) conflict()
        if (observeInventory?.invoke(state) != retained) conflict()
        requireEvidence()
        checkpoint()
        return state
    }

    private inner class LiveSelectedCompletion(private val pending: SelectedState, private val exact: SelectedMergeEvidence?) : SelectedCompletion {
        private val spent = AtomicBoolean()

        override fun recordCompletion(published: LibraryGeneration, checkpoint: () -> Unit, requireOwner: () -> Unit) {
            if (!spent.compareAndSet(false, true) || published != pending.intent.candidate) {
                throw IOException("The selected merge completion is spent or does not match the candidate")
            }
            val id = published.id
            fun requirePending() {
                requireOwner()
                if (inspectSelected(id, checkpoint, exact) != pending) conflict()
                requireOwner()
            }
            requirePending()
            val bytes = completionBytes(pending.intent, pending.move)
            val completedEvidence = if (exact == null) {
                scratch.createSelectedMergeCompletion(id, bytes, ::requirePending)
                null
            } else {
                val completion = scratch.createBoundMoveRecord(id, SelectedMoveRecord.COMPLETION, bytes, nodeIdentity, ::requirePending)
                exact.copy(completion = completion)
            }
            if (inspectSelected(id, checkpoint, completedEvidence) != pending.copy(completed = true)) conflict()
            requireOwner()
        }
    }

    private fun readSelected(generation: String): SelectedState? {
        val intent = scratch.openMergeIntent(generation)?.use(LibraryMergeIntent::read)
        if (intent != null && intent.candidate.id != generation) conflict()
        val move = scratch.openSelectedMoveIntent(generation)?.use(SelectedLibraryMoveIntent::read)
        move?.requireExactMerge(intent ?: conflict())
        val completed = scratch.openSelectedMergeCompletion(generation)
            ?.use { requireExactRecord(it, completionBytes(intent ?: conflict(), move)) } ?: false
        val acknowledged = scratch.openSelectedMoveAcknowledgment(generation)?.use {
            if (!completed || intent == null || move == null) conflict()
            requireExactRecord(it, acknowledgmentBytes(intent, move))
        } ?: false
        return intent?.let { SelectedState(it, completed, move, acknowledged) }
    }

    private fun requireExactRecord(input: java.io.InputStream, expected: ByteArray): Boolean {
        for (byte in expected) if (input.read() != (byte.toInt() and 255)) conflict()
        if (input.read() != -1) conflict()
        return true
    }

    private fun acknowledgmentBytes(intent: LibraryMergeIntent, move: SelectedLibraryMoveIntent): ByteArray {
        val adopted = move.adoptedSelection(intent.candidate).selection
        val proof = (adopted.location as ActiveLibraryFence.Location.Folder).verificationSha256
        val completion = backupSha256(completionBytes(intent, move))
        return "pristinepage-selected-move-adopted-v1\n$completion\n${adopted.identity.activation}\n$proof\n"
            .toByteArray(Charsets.US_ASCII)
    }

    private fun completionBytes(intent: LibraryMergeIntent, move: SelectedLibraryMoveIntent?): ByteArray =
        if (move == null) "pristinepage-selected-merge-complete-v1\n".toByteArray(Charsets.US_ASCII) + intent.encode()
        else "pristinepage-selected-move-complete-v1\n".toByteArray(Charsets.US_ASCII) + intent.encode() + move.encode()

    /** Only for the admitted journal consumer: verify the returned stream against the persisted exact candidate on each use. */
    fun openStage(generation: String) = scratch.openMergeStage(generation) ?: throw IOException("Private merge stage disappeared")

    fun publish(intent: LibraryMergeIntent, checkpoint: () -> Unit = {}): LibraryMergeIntent {
        val generation = intent.candidate.id
        val existing = reopen(generation, checkpoint)
        if (existing != null) {
            if (existing != intent) conflict()
            return existing
        }
        verifyStage(intent, checkpoint)
        scratch.forceMergeStage(generation, durableAncestor)
        checkpoint()
        try {
            scratch.createMergeIntent(generation, intent.encode())
        } catch (_: FileAlreadyExistsException) {
            // Do not overwrite. A known race can only settle on the exact same closed and durable intent.
        }
        val persisted = reopen(generation, checkpoint)
        if (persisted != intent) conflict()
        return persisted
    }

    fun reopen(generation: String, checkpoint: () -> Unit = {}): LibraryMergeIntent? {
        val intent = scratch.openMergeIntent(generation)?.use(LibraryMergeIntent::read) ?: return null
        if (intent.candidate.id != generation) conflict()
        verifyStage(intent, checkpoint)
        scratch.forceMergeStage(generation, durableAncestor)
        if (scratch.openMergeIntent(generation)?.use(LibraryMergeIntent::read) != intent) conflict()
        checkpoint()
        return intent
    }

    private fun verifyStage(intent: LibraryMergeIntent, checkpoint: () -> Unit) =
        openStage(intent.candidate.id).use { intent.candidate.verifyCatalog(it, checkpoint) }

    private fun conflict(): Nothing = throw IOException("Private merge intent conflicts with its stage")
}
