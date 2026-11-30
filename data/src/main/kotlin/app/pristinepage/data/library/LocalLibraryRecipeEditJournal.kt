package app.pristinepage.data.library

import app.pristinepage.core.pipeline.requireSha256
import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryDirectory.RecipeEditRecord
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import app.pristinepage.data.model.requireOpaqueId
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/** Private proof for one active selected edit. The live caller owns the canonical attempt and independently closes all provider scopes before completing. */
internal class LocalLibraryRecipeEditJournal(
    attempt: File, private val sync: DirectorySync = PlatformDirectorySync, private val checkpoint: () -> Unit = {},
    private val nodeIdentity: (Path, BasicFileAttributes) -> Any,
) {
    private val directory = LocalLibraryDirectory(attempt, sync)
    private val root = directory.rootPath

    /** The caller authenticates its exact local draft and reviewed request, and supplies only positively absent destination originals. */
    class AcquisitionProof(
        val draftId: String, val draftGeneration: Long, val reviewSha256: String, missingOriginals: Collection<ObjectId>,
    ) {
        val missingOriginals: List<ObjectId>

        init {
            requireOpaqueId(draftId)
            require(draftGeneration > 0)
            requireSha256(reviewSha256)
            require(missingOriginals.size <= MAX_ACQUISITION_ORIGINALS)
            val ordered = missingOriginals.sortedBy(ObjectId::sha256)
            require(ordered.all { it.byteCount <= MAX_ACQUISITION_ORIGINAL_BYTES } &&
                ordered.zipWithNext().none { (previous, next) -> previous.sha256 == next.sha256 })
            this.missingOriginals = Collections.unmodifiableList(ordered)
        }

        override fun equals(other: Any?): Boolean = other is AcquisitionProof && draftId == other.draftId &&
            draftGeneration == other.draftGeneration && reviewSha256 == other.reviewSha256 && missingOriginals == other.missingOriginals

        override fun hashCode(): Int = listOf(draftId, draftGeneration, reviewSha256, missingOriginals).hashCode()
    }

    data class Intent(
        val binding: LocalSelectedLibraryAuthority.Selected.Folder, val rootSha256: String, val successor: LibraryGeneration,
        val acquisition: AcquisitionProof? = null,
    ) {
        private val predecessor get() = binding.expectedGeneration
        init {
            requireSha256(rootSha256)
            val selection = binding.selection
            val location = requireNotNull(selection.location as? Location.Folder)
            require(binding.grant.returnedModes == 3 && location.grantId == binding.grant.grantId &&
                location.admittedGenerationId == predecessor.id && selection.identity.libraryId == predecessor.libraryId &&
                selection.identity.activation < Long.MAX_VALUE)
            require(selection == LocalSelectedLibraryAuthority.boundSelection(selection, binding.grant, predecessor))
            require(successor.libraryId == predecessor.libraryId && successor.predecessorId == predecessor.id &&
                successor.id != predecessor.predecessorId && successor.catalogSchema == predecessor.catalogSchema)
            require(listOf(predecessor, successor).all { it.catalog.byteCount in 512..MAX_PORTABLE_BYTES && it.catalog.byteCount % 512L == 0L })
        }

        fun encode(): ByteArray {
            val location = binding.selection.location as Location.Folder
            val tag = if (acquisition == null) RECIPE_INTENT else ACQUISITION_INTENT
            val header = "$tag\n${binding.selection.identity.activation}\n${location.grantId}\n${location.verificationSha256}\n$rootSha256\n"
            val common = header.toByteArray(Charsets.US_ASCII) + predecessor.encode() + successor.encode()
            val proof = acquisition ?: return common
            val extra = buildString {
                append(proof.draftId).append('\n').append(proof.draftGeneration).append('\n')
                append(proof.reviewSha256).append('\n').append(proof.missingOriginals.size).append('\n')
                for (original in proof.missingOriginals) append(original.sha256).append(' ').append(original.byteCount).append('\n')
            }
            return common + extra.toByteArray(Charsets.US_ASCII)
        }

        fun completion(acquisitionSpendsSha256: String? = null): ByteArray {
            val intentSha256 = backupSha256(encode())
            if (acquisition == null) {
                require(acquisitionSpendsSha256 == null)
                return "pristinepage-recipe-edit-complete-v1\n$intentSha256\n".toByteArray(Charsets.US_ASCII)
            }
            requireSha256(requireNotNull(acquisitionSpendsSha256))
            return "pristinepage-acquisition-edit-complete-v1\n$intentSha256\n$acquisitionSpendsSha256\n".toByteArray(Charsets.US_ASCII)
        }

        fun adoptedSelection(): LocalSelectedLibraryAuthority.Selected.Folder {
            val identity = binding.selection.identity.copy(activation = binding.selection.identity.activation + 1)
            val unbound = ActiveLibraryFence.Selection(Location.Folder(binding.grant.grantId, successor.id), identity)
            return LocalSelectedLibraryAuthority.Selected.Folder(
                LocalSelectedLibraryAuthority.boundSelection(unbound, binding.grant, successor), binding.grant, successor)
        }

        fun acknowledgment(acquisitionSpendsSha256: String? = null): ByteArray {
            val adopted = adoptedSelection().selection
            val proof = (adopted.location as Location.Folder).verificationSha256
            val tag = if (acquisition == null) "pristinepage-recipe-edit-adopted-v1" else "pristinepage-acquisition-edit-adopted-v1"
            return "$tag\n${backupSha256(completion(acquisitionSpendsSha256))}\n${adopted.identity.activation}\n$proof\n"
                .toByteArray(Charsets.US_ASCII)
        }
    }

    enum class Phase { INTENT_ONLY, COMPLETED, ACKNOWLEDGED }

    sealed interface Receipt {
        val intent: Intent
        fun requireCurrent()
    }

    private inner class Completed(override val intent: Intent, private val proof: Evidence) : Receipt {
        override fun requireCurrent() {
            if (inspectOwned(intent, null) != proof) invalid()
        }
    }

    sealed interface LiveCompletion {
        /** Acquisition provider publication must consume these exact spends through this still-owned writer. */
        fun acquisitionMoveAuthorization(): LocalLibraryMoveAuthorization
        fun recordAfterProviderClosure(published: LibraryGeneration): Receipt
    }

    fun start(intent: Intent, requireOwner: () -> Unit): LiveCompletion {
        requireAttempt(intent)
        requireOwner()
        Files.newDirectoryStream(root).use { entries ->
            if (entries.asSequence().take(2).map { it.fileName.toString() }.toList() != listOf("catalog.sqlite")) {
                throw IOException("The recipe edit attempt is not fresh")
            }
        }
        directory.requireAndForceClosedCatalog(intent.successor, checkpoint)
        requireSidecarsAbsent()
        requireOwner()
        directory.anchorClosedCatalog(CATALOG_OWNER)
        fun requirePrepared(ownedStage: Path?) {
            requireStage(intent)
            evidence(Phase.INTENT_ONLY, includeIntent = false, ownedStage, CATALOG_LINKS)
            requireOwner()
        }
        directory.createRecipeEditRecord(RecipeEditRecord.INTENT, intent.encode(), ::identity, ::requirePrepared)
        val initial = inspectOwned(intent, null)?.takeIf { it.phase == Phase.INTENT_ONLY } ?: invalid()
        requireOwner()
        return Live(intent, initial, requireOwner)
    }

    /** A known exact attempt may be inspected without creating a receipt, touching the provider, or reviving its writer. */
    fun inspect(intent: Intent): Phase? = inspectOwned(intent, null)?.phase

    /** Private terminal evidence only. The caller holds the selected-write lane and reopens the exact adopted binding. */
    fun acknowledgeAdopted(intent: Intent, adopted: LocalSelectedLibraryAuthority.Selected.Folder, requireCurrent: () -> Unit) {
        if (adopted != intent.adoptedSelection()) invalid()
        requireCurrent()
        val before = inspectOwned(intent, null) ?: invalid()
        requireCurrent()
        if (before.phase == Phase.ACKNOWLEDGED) return
        if (before.phase != Phase.COMPLETED) invalid()
        val acknowledgment = intent.acknowledgment(acquisitionSpendDigest(intent, before.acquisitionSpends))
        val published = directory.createRecipeEditRecord(RecipeEditRecord.ADOPTED, acknowledgment, ::identity) { ownedStage ->
            if (inspectOwned(intent, ownedStage) != before) invalid()
            requireCurrent()
        }
        val after = inspectOwned(intent, null)?.takeIf { it.phase == Phase.ACKNOWLEDGED } ?: invalid()
        if (after.nodes[RecipeEditRecord.ADOPTED.leaf] != published ||
            after.copy(phase = before.phase, nodes = after.nodes - RecipeEditRecord.ADOPTED.leaf) != before) invalid()
        requireCurrent()
    }

    /** Reclaim only the two private names of the exact adopted catalog. Neither a permission loss nor partial deletion can renew authority. */
    fun reclaimAdoptedCatalog(intent: Intent, adopted: LocalSelectedLibraryAuthority.Selected.Folder, requireCurrent: () -> Unit) {
        if (adopted != intent.adoptedSelection()) invalid()
        requireCurrent()
        val before = inspectOwned(intent, null)?.takeIf { it.phase == Phase.ACKNOWLEDGED } ?: invalid()
        val retained = before.nodes - CATALOG_LINKS
        fun requireExactState(links: Set<String>) {
            requireCurrent()
            requireAttempt(intent)
            requireSidecarsAbsent()
            directory.verifyExportStage(intent.successor, checkpoint)
            if (catalogLinks() != links || readEvidence(intent, null, links) !=
                before.copy(nodes = retained + before.nodes.filterKeys { it in links })) invalid()
        }
        if (CATALOG in before.nodes) {
            requireExactState(CATALOG_LINKS)
            directory.requireClosedCatalogOwner(CATALOG_OWNER)
            requireCurrent()
            Files.delete(root.resolve(CATALOG_OWNER))
            // Only this uninterrupted invocation knows the surviving catalog still names the inode admitted as a pair.
            requireExactState(setOf(CATALOG))
            requireCurrent()
            Files.delete(root.resolve(CATALOG))
        }
        if (inspectOwned(intent, null) != before.copy(nodes = retained) || catalogLinks().isNotEmpty()) invalid()
        requireCurrent()
    }

    /** Proof for the bounded archive; a lingering stage, even a linked record spill, stays in the live inventory. */
    fun reclaimedEvidence(intent: Intent): Map<String, Pair<Any, List<Byte>>> {
        val before = inspectOwned(intent, null)?.takeIf { it.phase == Phase.ACKNOWLEDGED && CATALOG !in it.nodes } ?: invalid()
        val leaves = before.nodes.keys - "."
        fun requireInventory() {
            val actual = Files.newDirectoryStream(root).use { stream ->
                stream.asSequence().take(leaves.size + 1).map { it.fileName.toString() }.toSet()
            }
            if (actual != leaves || before.nodes.any { (name, key) -> identity(root.resolve(name).normalize()) != key }) invalid()
        }
        fun snapshot(): Map<String, Pair<Any, List<Byte>>> {
            requireInventory()
            return before.nodes.mapValues { (name, key) ->
                if (name == ".") key to emptyList() else {
                    val path = root.resolve(name)
                    val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                        val maximum = if (intent.acquisition == null) MAX_RECIPE_INTENT_BYTES else MAX_ACQUISITION_INTENT_BYTES
                        val buffer = ByteArray(maximum + 1)
                        var count = 0
                        while (count < buffer.size) {
                            checkpoint()
                            val n = input.read(buffer, count, buffer.size - count)
                            if (n < 0) break
                            if (n == 0) invalid()
                            count += n
                        }
                        if (count !in 1..maximum) invalid()
                        buffer.copyOf(count).toList()
                    }
                    key to bytes
                }
            }.also { requireInventory() }
        }
        val proof = snapshot()
        if (inspectOwned(intent, null) != before || snapshot() != proof) invalid()
        return proof
    }

    /** Reconstruct a private observation for the exact issuing selection. This does not return a live receipt or prove current provider bytes. */
    fun observeForRecovery(binding: LocalSelectedLibraryAuthority.Selected.Folder): Observation {
        requireAttemptDirectory()
        val intent = directory.openRecipeEditRecord(RecipeEditRecord.INTENT)?.use { readIntent(it) { _, _, _ -> binding } } ?: invalid()
        return Observation(intent, inspect(intent) ?: invalid())
    }

    /** The locator resolves historical evidence for readback only; this does not create an issuing writer. */
    fun readArchivedIntent(
        resolve: (Long, String, LibraryGeneration) -> LocalSelectedLibraryAuthority.Selected.Folder?,
    ): Intent {
        requireAttemptDirectory()
        return directory.openRecipeEditRecord(RecipeEditRecord.INTENT)?.use { readIntent(it, resolve) } ?: invalid()
    }

    data class Observation(val intent: Intent, val phase: Phase)

    private data class Evidence(
        val phase: Phase, val nodes: Map<String, Any>,
        val acquisitionSpends: Map<String, String> = emptyMap(), val revisionSpend: Any? = null,
    )

    private fun inspectOwned(intent: Intent, ownedStage: Path?): Evidence? {
        requireAttempt(intent)
        val links = catalogLinks()
        val exact = readEvidence(intent, ownedStage, links) ?: return null
        fun requireCatalogState() {
            if (links != catalogLinks()) invalid()
            if (links == CATALOG_LINKS) requireStage(intent)
            else if (exact.phase == Phase.ACKNOWLEDGED && links.isEmpty()) requireSidecarsAbsent()
            else invalid()
        }
        requireCatalogState()
        directory.forceExportJournal()
        requireCatalogState()
        if (readEvidence(intent, ownedStage, links) != exact) invalid()
        return exact
    }

    private fun readEvidence(intent: Intent, ownedStage: Path?, catalogLinks: Set<String>): Evidence? {
        val expected = providerSpendRequirements(intent)
        val spends = if (intent.acquisition == null) emptyMap() else readAcquisitionSpends(expected)
        val phase = readPhase(intent, spends) ?: return null
        val revision = if (phase == Phase.INTENT_ONLY) null else acquisitionRevisionSpend(intent)
        val evidence = evidence(phase, includeIntent = true, ownedStage, catalogLinks, expected.keys, intent.acquisition != null)
        if (intent.acquisition != null && evidence.nodes.keys.filter { it.endsWith(".spent") }.toSet() != spends.keys) invalid()
        return evidence.copy(acquisitionSpends = spends, revisionSpend = revision)
    }

    private inner class Live(private val intent: Intent, private val initial: Evidence, private val requireOwner: () -> Unit) : LiveCompletion {
        private val used = AtomicBoolean()
        private val confirmedSpends = LinkedHashMap<String, String>()
        private val expected = if (intent.acquisition == null) null else providerSpendRequirements(intent)
        private val moves = expected?.let { leaves ->
            LocalLibraryMoveAuthorization(root.toFile(), sync, beforeConsume = { leaf, proof ->
                if (used.get() || leaves[leaf] != ObjectId(proof.digest, proof.byteCount)) invalid()
                requireOwner()
            }, onSpent = { leaf, record ->
                if (used.get() || confirmedSpends.putIfAbsent("$leaf.spent", backupSha256(record)) != null) invalid()
            })
        }

        override fun acquisitionMoveAuthorization(): LocalLibraryMoveAuthorization {
            if (used.get()) invalid()
            requireOwner()
            return moves ?: invalid()
        }

        override fun recordAfterProviderClosure(published: LibraryGeneration): Receipt {
            if (!used.compareAndSet(false, true) || published != intent.successor) invalid()
            val pending = inspectOwned(intent, null)?.takeIf { it.phase == Phase.INTENT_ONLY } ?: invalid()
            if (pending.nodes.filterKeys { !it.endsWith(".spent") } != initial.nodes) invalid()
            val spendsDigest = acquisitionSpendDigest(intent, pending.acquisitionSpends)
            if (spendsDigest != null && pending.acquisitionSpends != confirmedSpends) invalid()
            val revision = acquisitionRevisionSpend(intent)
            fun requirePending(ownedStage: Path?) {
                if (inspectOwned(intent, ownedStage) != pending || acquisitionRevisionSpend(intent) != revision) invalid()
                requireOwner()
            }
            requirePending(null)
            val publishedRecord = directory.createRecipeEditRecord(
                RecipeEditRecord.COMPLETED, intent.completion(spendsDigest), ::identity, ::requirePending)
            val complete = inspectOwned(intent, null)?.takeIf { it.phase == Phase.COMPLETED } ?: invalid()
            if (complete.nodes - RecipeEditRecord.COMPLETED.leaf != pending.nodes) invalid()
            if (intent.acquisition != null && (complete.nodes[RecipeEditRecord.COMPLETED.leaf] != publishedRecord ||
                    complete.acquisitionSpends != pending.acquisitionSpends || complete.revisionSpend != revision)) invalid()
            requireOwner()
            return Completed(intent, complete)
        }
    }

    /** Never adopt an unlinked spill. The exclusive file writer supplies only its own pending inode before link. */
    private fun evidence(phase: Phase, includeIntent: Boolean, ownedStage: Path?, catalogLinks: Set<String>,
        allowedSpendKeys: Set<String> = emptySet(), acquisition: Boolean = false,
    ): Evidence {
        val records = buildList {
            if (includeIntent) add(RecipeEditRecord.INTENT.leaf)
            if (phase != Phase.INTENT_ONLY) add(RecipeEditRecord.COMPLETED.leaf)
            if (phase == Phase.ACKNOWLEDGED) add(RecipeEditRecord.ADOPTED.leaf)
        }
        val known = (catalogLinks + records).toMutableSet()
        val allowedSpends = allowedSpendKeys.mapTo(HashSet()) { "$it.spent" }
        // Ten acquisition moves at most, plus the same anchored catalog and bounded private records/spills.
        val maxEntries = if (acquisition) 8 + allowedSpends.size else 12
        var count = 0
        Files.newDirectoryStream(root).use { stream ->
            for (entry in stream) {
                checkpoint()
                if (++count > maxEntries || !Files.isRegularFile(entry, NOFOLLOW_LINKS)) invalid()
                val name = entry.fileName.toString()
                if (name in known) continue
                if (name in allowedSpends) {
                    known.add(name)
                    continue
                }
                if (name.startsWith(".pristinepage-") && name.endsWith(".part") &&
                    (entry == ownedStage || records.any { Files.isSameFile(entry, root.resolve(it)) })) continue
                invalid()
            }
        }
        return Evidence(phase, known.associateWith { identity(root.resolve(it)) } + ("." to identity(root)))
    }

    private fun providerSpendRequirements(intent: Intent): Map<String, ObjectId> {
        fun leafKey(relative: String) = backupSha256(relative.toByteArray(Charsets.US_ASCII))
        val generation = intent.successor
        val marker = generation.encode()
        return buildMap {
            put(leafKey(generation.catalogPath), generation.catalog)
            put(leafKey("generations/${generation.id}.complete"), ObjectId(backupSha256(marker), marker.size.toLong()))
            for (original in intent.acquisition?.missingOriginals.orEmpty()) put(leafKey("objects/${original.sha256}"), original)
        }
    }

    private fun readAcquisitionSpends(expected: Map<String, ObjectId>): Map<String, String> = buildMap {
        for ((key, objectId) in expected) {
            checkpoint()
            val name = "$key.spent"
            val path = root.resolve(name)
            if (Files.notExists(path, NOFOLLOW_LINKS)) continue
            val before = identity(path)
            val spend = LocalLibraryMoveAuthorization.readAndroidRecord(path, key) ?: invalid()
            if (spend.digest != objectId.sha256 || spend.byteCount != objectId.byteCount || identity(path) != before) invalid()
            put(name, spend.recordSha256)
        }
    }

    private fun acquisitionSpendDigest(intent: Intent, spends: Map<String, String>): String? {
        val proof = intent.acquisition ?: return null
        if (spends.size != proof.missingOriginals.size + 2) invalid()
        val encoded = buildString {
            append("pristinepage-acquisition-edit-spends-v1\n")
            for ((name, sha256) in spends.toSortedMap()) append(name).append(' ').append(sha256).append('\n')
        }
        return backupSha256(encoded.toByteArray(Charsets.US_ASCII))
    }

    /** Acquisition also needs the exact shared revision spend, including on the private archive path. */
    private fun acquisitionRevisionSpend(intent: Intent): Any? {
        if (intent.acquisition == null) return null
        val namespace = root.parent
        if (namespace.fileName.toString() !in setOf("catalog-recipe-attempts-v1", "catalog-recipe-acknowledged-v1")) invalid()
        val files = namespace.parent
        val store = LocalLibraryDirectory(files.toFile(), sync)
        var observed: Any? = null
        store.requireRecordedCatalogRevision(intent.binding.expectedGeneration, intent.successor, checkpoint) { leaf, check ->
            val parent = leaf.parent
            fun nodes() = listOf(node(files, directory = true), node(parent, directory = true), node(leaf, directory = false))
            val before = nodes()
            check(
                { if (nodes() != before) invalid() },
                { if (!sync.sync(parent.toFile()) || !sync.sync(files.toFile())) invalid() },
                { Files.newInputStream(leaf, NOFOLLOW_LINKS) },
            )
            observed = before
        }
        return observed ?: invalid()
    }

    private fun catalogLinks() = CATALOG_LINKS.filterNot { Files.notExists(root.resolve(it), NOFOLLOW_LINKS) }.toSet()

    private fun identity(path: Path): Any = node(path, directory = path == root)

    private fun node(path: Path, directory: Boolean): Any {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (if (directory) !attrs.isDirectory else !attrs.isRegularFile) invalid()
        return nodeIdentity(path, attrs)
    }

    private fun readPhase(intent: Intent, spends: Map<String, String>): Phase? {
        val known = directory.openRecipeEditRecord(RecipeEditRecord.INTENT)?.use { requireExact(it, intent.encode()) }
        val complete = directory.openRecipeEditRecord(RecipeEditRecord.COMPLETED)?.use {
            requireExact(it, intent.completion(acquisitionSpendDigest(intent, spends)))
        }
        val adopted = directory.openRecipeEditRecord(RecipeEditRecord.ADOPTED)?.use {
            if (known == null || complete == null) invalid()
            requireExact(it, intent.acknowledgment(acquisitionSpendDigest(intent, spends)))
        }
        if (known == null) {
            Files.newDirectoryStream(root).use {
                if (complete != null || it.asSequence().take(2).any { node -> node.fileName.toString() != "catalog.sqlite" }) invalid()
            }
            return null
        }
        return when {
            adopted != null -> Phase.ACKNOWLEDGED
            complete != null -> Phase.COMPLETED
            else -> Phase.INTENT_ONLY
        }
    }

    private fun requireStage(intent: Intent) {
        requireAttempt(intent)
        requireSidecarsAbsent()
        directory.requireClosedCatalogOwner(CATALOG_OWNER)
        directory.verifyExportStage(intent.successor, checkpoint)
        directory.requireClosedCatalogOwner(CATALOG_OWNER)
        requireSidecarsAbsent()
    }

    private fun requireAttempt(intent: Intent) {
        requireAttemptDirectory()
        if (root.fileName.toString() != intent.successor.id) invalid()
    }

    private fun requireAttemptDirectory() {
        checkpoint()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || root.toRealPath() != root) invalid()
    }

    private fun readIntent(input: InputStream,
        resolve: (Long, String, LibraryGeneration) -> LocalSelectedLibraryAuthority.Selected.Folder?,
    ): Intent {
        val bytes = ByteArray(MAX_ACQUISITION_INTENT_BYTES)
        var count = 0
        while (true) {
            checkpoint()
            val byte = input.read()
            if (byte == -1) break
            if (count == bytes.size || (byte != 10 && byte !in 32..126)) invalid()
            bytes[count++] = byte.toByte()
        }
        val raw = String(bytes, 0, count, Charsets.US_ASCII)
        if (!raw.endsWith('\n')) invalid()
        val fields = raw.dropLast(1).split('\n', limit = ACQUISITION_FIXED_FIELDS + MAX_ACQUISITION_ORIGINALS + 1)
        val acquisition = when (fields[0]) {
            RECIPE_INTENT -> {
                if (count > MAX_RECIPE_INTENT_BYTES || fields.size != RECIPE_FIELDS) invalid()
                null
            }
            ACQUISITION_INTENT -> readAcquisition(fields)
            else -> invalid()
        }
        // The embedded predecessor is a locator only. The exact issuing binding comes from the caller's durable evidence.
        val activation = fields[1].toLongOrNull()?.takeIf { it > 0 } ?: invalid()
        try { requireOpaqueId(fields[2]) } catch (_: IllegalArgumentException) { invalid() }
        val predecessor = fields.subList(5, 12).joinToString("\n", postfix = "\n")
            .byteInputStream(Charsets.US_ASCII).use(LibraryGeneration::read)
        val successor = fields.subList(12, RECIPE_FIELDS).joinToString("\n", postfix = "\n")
            .byteInputStream(Charsets.US_ASCII).use(LibraryGeneration::read)
        val binding = resolve(activation, fields[2], predecessor) ?: invalid()
        val intent = try { Intent(binding, fields[4], successor, acquisition) }
        catch (_: IllegalArgumentException) { invalid() }
        if (intent.encode().toString(Charsets.US_ASCII) != raw) invalid()
        return intent
    }

    private fun readAcquisition(fields: List<String>): AcquisitionProof {
        if (fields.size !in ACQUISITION_FIXED_FIELDS..(ACQUISITION_FIXED_FIELDS + MAX_ACQUISITION_ORIGINALS)) invalid()
        val count = fields[22].toIntOrNull()
        if (count != fields.size - ACQUISITION_FIXED_FIELDS) invalid()
        try {
            val originals = fields.drop(ACQUISITION_FIXED_FIELDS).map { line ->
                val item = line.split(' ', limit = 2)
                if (item.size != 2) invalid()
                ObjectId(item[0], item[1].toLongOrNull() ?: invalid())
            }
            return AcquisitionProof(fields[19], fields[20].toLongOrNull() ?: invalid(), fields[21], originals)
        } catch (_: IllegalArgumentException) {
            invalid()
        }
    }

    private fun requireSidecarsAbsent() {
        if (listOf("-wal", "-shm", "-journal").any { !Files.notExists(root.resolve("catalog.sqlite$it"), NOFOLLOW_LINKS) }) invalid()
    }

    private fun requireExact(input: InputStream, expected: ByteArray) {
        for (byte in expected) {
            checkpoint()
            if (input.read() != (byte.toInt() and 255)) invalid()
        }
        if (input.read() != -1) invalid()
    }

    private fun invalid(): Nothing = throw IOException("The selected recipe edit evidence is not exact")

    private companion object {
        const val CATALOG = "catalog.sqlite"
        const val CATALOG_OWNER = "recipe-edit.catalog-owner"
        val CATALOG_LINKS = setOf(CATALOG, CATALOG_OWNER)
        const val RECIPE_INTENT = "pristinepage-recipe-edit-intent-v1"
        const val ACQUISITION_INTENT = "pristinepage-acquisition-edit-intent-v1"
        const val RECIPE_FIELDS = 19
        const val ACQUISITION_FIXED_FIELDS = RECIPE_FIELDS + 4
        const val MAX_RECIPE_INTENT_BYTES = 1024
        const val MAX_ACQUISITION_INTENT_BYTES = 2048
        const val MAX_ACQUISITION_ORIGINALS = 8
        const val MAX_ACQUISITION_ORIGINAL_BYTES = 100L * 1024 * 1024
    }
}
