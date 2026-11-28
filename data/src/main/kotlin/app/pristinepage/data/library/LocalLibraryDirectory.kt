package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.files.PrivateStorePaths
import app.pristinepage.data.model.requireOpaqueId
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

private const val CATALOG_REVISION_SPEND_HEADER = "pristinepage-catalog-revision-spent-v1\n"
private const val DEFAULT_IMPORT_INTENTS = "library-default-import-intents"
private const val DEFAULT_IMPORT_STAGES = "library-default-import-stages"

/** Local filesystem only. The caller owns a stable, exclusively controlled app-managed directory; provider URIs cannot be translated into this capability. */
internal class LocalLibraryDirectory(root: File, private val directorySync: DirectorySync = PlatformDirectorySync) :
    LibraryObjectTransfer.Store, LibraryMergePublication.Destination {
    private val paths = PrivateStorePaths(root)

    init {
        require(root.absoluteFile == paths.root && Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
    }

    val rootPath: Path get() = paths.root.toPath()

    override fun requireIndependentScratch(scratch: Path) {
        val root = rootPath
        if (scratch.startsWith(root) || root.startsWith(scratch) || Files.isSameFile(root, scratch)) {
            throw IOException("Backup and private verification directory overlap or are aliased")
        }
    }

    override fun requireIndependentRevisionJournal(path: Path) = requireIndependentScratch(path)

    override fun open(id: LibraryObjectTransfer.ObjectId) = open(objectPath(id))
    override fun create(id: LibraryObjectTransfer.ObjectId, write: (OutputStream) -> Unit) = create(objectPath(id), write = write)
    override fun create(id: LibraryObjectTransfer.ObjectId, requireCurrent: () -> Unit, write: (OutputStream) -> Unit) =
        create(objectPath(id), beforeStage = requireCurrent, beforeLink = requireCurrent, write = write)
    override fun openCatalog(generation: LibraryGeneration) = open(generation.catalogPath)
    override fun createCatalog(generation: LibraryGeneration, write: (OutputStream) -> Unit) = create(generation.catalogPath, write = write)
    override fun createGuardedCatalog(generation: LibraryGeneration, requireCurrent: () -> Unit, write: (OutputStream) -> Unit) =
        create(generation.catalogPath, beforeStage = requireCurrent, beforeLink = requireCurrent, write = write)
    override fun openMarker(generation: LibraryGeneration) = open(markerPath(generation))

    fun requireUnspentCatalogRevision(operation: String) {
        open(catalogRevisionSpend(operation))?.use { throw IOException("The catalog revision attempt is already spent") }
    }

    /** A one-use admission record, not completion. It must be durable before any writable destination stage is opened. */
    fun spendCatalogRevision(predecessor: LibraryGeneration, successor: LibraryGeneration, requireOwner: () -> Unit) {
        var linkAttempted = false
        try {
            create(catalogRevisionSpend(successor.id), privateSupport = true, beforeStage = requireOwner, beforeLink = {
                requireOwner()
                linkAttempted = true
            }) { it.write(catalogRevisionSpendBytes(predecessor, successor)) }
        } catch (failure: IOException) {
            if (linkAttempted) throw CatalogRevisionSpendUnconfirmed()
            throw failure
        }
    }

    fun catalogRevisionSpendByteCount(predecessor: LibraryGeneration, successor: LibraryGeneration): Int =
        catalogRevisionSpendBytes(predecessor, successor).size

    /** Observe a private spend under the caller's exclusive lane and held nodes; no provider, pointer, or write authority follows. */
    fun requireRecordedCatalogRevision(predecessor: LibraryGeneration, successor: LibraryGeneration,
        checkpoint: () -> Unit = {}, hold: (Path, (requireNodes: () -> Unit, syncParents: () -> Unit, openHeld: () -> InputStream) -> Unit) -> Unit,
    ) {
        val expected = catalogRevisionSpendBytes(predecessor, successor)
        val leaf = readPath(catalogRevisionSpend(successor.id))
        fun refused(): Nothing = throw IOException("The catalog revision spend does not match its durable record")
        fun requireBytes(openHeld: () -> InputStream) {
            // Both reads consume only a bounded canonical record plus an EOF probe from the admitted node.
            openHeld().buffered(expected.size + 1).use {
                for (byte in expected) {
                    checkpoint()
                    if (it.read() != byte.toInt().and(255)) refused()
                }
                if (it.read() != -1) refused()
            }
        }
        hold(leaf) { requireNodes, syncParents, openHeld ->
            checkpoint()
            requireNodes()
            requireBytes(openHeld)
            requireNodes()
            syncParents()
            requireNodes()
            requireBytes(openHeld)
            requireNodes()
            checkpoint()
        }
    }

    private fun catalogRevisionSpendBytes(predecessor: LibraryGeneration, successor: LibraryGeneration): ByteArray =
        CATALOG_REVISION_SPEND_HEADER.toByteArray(Charsets.US_ASCII) + predecessor.encode() + successor.encode()

    private fun catalogRevisionSpend(operation: String): String {
        requireOpaqueId(operation)
        return "catalog-revision-spends/$operation.spent"
    }

    /** Private merge-journal use only. An operation ID is never supplied by SQLite rows or a display label. */
    fun openMergeIntent(generation: String) = open(mergeStagePath(generation) + "/merge.intent")

    fun createMergeIntent(generation: String, bytes: ByteArray, beforeLink: () -> Unit = {}) =
        create(mergeStagePath(generation) + "/merge.intent", beforeLink = beforeLink) { it.write(bytes) }

    fun openMergeStage(generation: String) = open(mergeStagePath(generation) + "/catalog.sqlite")

    fun requireFreshSelectedMergeStage(generation: String) {
        Files.newDirectoryStream(readPath(mergeStagePath(generation))).use { entries ->
            val names = entries.iterator()
            if (!names.hasNext() || names.next().fileName.toString() != "catalog.sqlite" || names.hasNext()) {
                throw IOException("The private selected merge stage is not fresh")
            }
        }
    }

    fun openSelectedMergeCompletion(generation: String) = open(mergeStagePath(generation) + "/selected-merge.complete")

    fun createSelectedMergeCompletion(generation: String, bytes: ByteArray, beforeLink: () -> Unit) =
        create(mergeStagePath(generation) + "/selected-merge.complete", beforeLink = beforeLink) { it.write(bytes) }

    fun openSelectedMoveIntent(generation: String) = open(mergeStagePath(generation) + "/move.intent")

    enum class SelectedMergeRecord(val leaf: String) {
        MOVE_INTENT("move.intent"), MERGE_INTENT("merge.intent"), COMPLETION("selected-merge.complete"), ADOPTED("move.ack"),
    }

    fun openSelectedMoveAcknowledgment(generation: String) = open(mergeStagePath(generation) + "/" + SelectedMergeRecord.ADOPTED.leaf)

    fun createBoundMoveAcknowledgment(generation: String, bytes: ByteArray, identity: (Path, BasicFileAttributes) -> Any,
        requireOwner: (Path?) -> Unit,
    ): MergeNode {
        fun node(path: Path): MergeNode {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attrs.isDirectory && (!attrs.isRegularFile || attrs.size() != bytes.size.toLong())) {
                throw IOException("The selected Move acknowledgment node changed")
            }
            return MergeNode(identity(path, attrs), if (attrs.isDirectory) 0 else attrs.size())
        }
        var published: MergeNode? = null
        create(mergeStagePath(generation) + "/" + SelectedMergeRecord.ADOPTED.leaf, beforeStage = { requireOwner(null) },
            recordIdentity = ::node, verifyRecordLink = { stage ->
                val expected = node(stage)
                requireOwner(stage)
                // A same-inode, same-size write does not change the stage identity. Authenticate all forced bytes after the owner barriers.
                Files.newInputStream(stage, READ, NOFOLLOW_LINKS).buffered(bytes.size + 1).use { input ->
                    for (byte in bytes) {
                        if (input.read() != (byte.toInt() and 255)) throw IOException("The forced Move acknowledgment bytes changed")
                    }
                    if (input.read() != -1 || node(stage) != expected) throw IOException("The forced Move acknowledgment bytes changed")
                }
            }, discardDefiniteRefusal = true,
            onVerifiedLink = { published = it as MergeNode }) { it.write(bytes) }
        return published ?: throw IOException("The selected Move acknowledgment was not published")
    }

    fun createBoundMergeRecord(generation: String, record: SelectedMergeRecord, bytes: ByteArray,
        identity: (Path, BasicFileAttributes) -> Any, beforeLink: () -> Unit,
    ): MergeNode {
        var published: MergeNode? = null
        create(mergeStagePath(generation) + "/" + record.leaf, beforeLink = beforeLink,
            // A same-inode, same-extent change during the owner check must not gain a final name.
            verifyRecordLink = { requireExactStageBytes(it, bytes, "The forced selected merge record bytes changed") },
            recordIdentity = { path ->
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attrs.isRegularFile || attrs.size() != bytes.size.toLong()) throw IOException("The selected merge record extent changed")
                MergeNode(identity(path, attrs), attrs.size())
            }, onVerifiedLink = { published = it as MergeNode }) { it.write(bytes) }
        return published ?: throw IOException("The closed merge record did not publish its exact forced file")
    }

    data class MergeNode(val identity: Any, val byteCount: Long)
    data class SelectedMergeEvidence(val attempt: Any, val catalog: MergeNode?, val intent: MergeNode?, val completion: MergeNode?,
        val move: MergeNode?, val acknowledgment: MergeNode?)

    /** Pin the exact observed nodes across the directory barrier; an unexplained SQLite sidecar invalidates the closed-stage proof. */
    fun selectedMergeEvidence(generation: String, identity: (Path, BasicFileAttributes) -> Any): SelectedMergeEvidence? {
        val relative = mergeStagePath(generation)
        fun attributes(path: Path): BasicFileAttributes? = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) { null }
        val attempt = readPath(relative)
        val parent = attributes(attempt) ?: return null
        if (!parent.isDirectory) throw IOException("The private selected merge attempt is not a directory")
        fun file(name: String): MergeNode? {
            val path = readPath("$relative/$name")
            val attrs = attributes(path) ?: return null
            if (!attrs.isRegularFile) throw IOException("The private selected merge evidence is not a regular file")
            return MergeNode(identity(path, attrs), attrs.size())
        }
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            if (attributes(readPath("$relative/catalog.sqlite$suffix")) != null) throw IOException("The selected merge catalog is not closed")
        }
        return SelectedMergeEvidence(identity(attempt, parent), file("catalog.sqlite"), file("merge.intent"), file("selected-merge.complete"),
            file("move.intent"), file(SelectedMergeRecord.ADOPTED.leaf))
    }

    enum class ExportRecord(val nameOnDisk: String) {
        INTENT("export.intent"), COMPLETE("export.complete"), ACKNOWLEDGED("export.ack"),
    }

    fun openExportRecord(record: ExportRecord) = open(record.nameOnDisk)

    fun createExportRecord(record: ExportRecord, bytes: ByteArray, beforeLink: () -> Unit) =
        create(record.nameOnDisk, beforeLink = beforeLink) { it.write(bytes) }

    enum class EmptyMoveRecord(val leaf: String) {
        INTENT("move-empty.intent"), COMPLETE("move-empty.complete"), ACKNOWLEDGED("move-empty.ack"),
        KEPT_DEFAULT("move-empty.keep-default"),
    }

    fun openEmptyMoveRecord(record: EmptyMoveRecord) = open(record.leaf)

    fun createEmptyMoveRecord(record: EmptyMoveRecord, bytes: ByteArray, identity: (Path) -> Any,
        onLinked: (Any) -> Unit = {}, beforeLink: (Path) -> Unit,
    ) {
        val discardRefusal = record == EmptyMoveRecord.ACKNOWLEDGED || record == EmptyMoveRecord.KEPT_DEFAULT
        fun verify(stage: Path) = requireExactStageBytes(stage, bytes, "The forced Move record changed")
        create(record.leaf, recordIdentity = identity, verifyRecordLink = { staged ->
            beforeLink(staged)
            verify(staged)
        }, onVerifiedLink = onLinked, discardDefiniteRefusal = discardRefusal,
            stagePrefix = if (record == EmptyMoveRecord.KEPT_DEFAULT) ".pristinepage-keep-default-" else ".pristinepage-",
            verifyRefusedStage = if (discardRefusal) ::verify else null) { it.write(bytes) }
    }

    enum class DefaultPopulatedMoveLeaf(val nameOnDisk: String) {
        SOURCE("source.sqlite"), CANDIDATE("catalog.sqlite"),
        SOURCE_OWNER("move-default-populated.source-owner"), CANDIDATE_OWNER("move-default-populated.candidate-owner"),
        INTENT("move-default-populated.intent"), COMPLETION("move-default-populated.complete"),
        ACKNOWLEDGED("move-default-populated.ack"), KEPT_DEFAULT("move-default-populated.keep-default"),
    }

    fun openDefaultPopulatedMoveLeaf(leaf: DefaultPopulatedMoveLeaf) = open(leaf.nameOnDisk)

    fun createDefaultPopulatedMoveRecord(leaf: DefaultPopulatedMoveLeaf, bytes: ByteArray, identity: (Path) -> Any,
        beforeLink: (Path) -> Unit,
    ): Any {
        val terminal = leaf == DefaultPopulatedMoveLeaf.ACKNOWLEDGED || leaf == DefaultPopulatedMoveLeaf.KEPT_DEFAULT
        require(terminal || leaf == DefaultPopulatedMoveLeaf.INTENT || leaf == DefaultPopulatedMoveLeaf.COMPLETION)
        var linked: Any? = null
        fun verify(stage: Path) = requireExactStageBytes(stage, bytes, "The forced Default Move record changed")
        create(leaf.nameOnDisk, recordIdentity = identity, verifyRecordLink = { staged ->
            beforeLink(staged)
            verify(staged)
        }, onVerifiedLink = { linked = it }, discardDefiniteRefusal = terminal,
            verifyRefusedStage = if (terminal) ::verify else null) { it.write(bytes) }
        return linked ?: throw IOException("The Default Move record was not linked")
    }

    /** A positively refused ACK has not linked. Retire only its exact forced scratch in the same attempt. */
    fun createGuardedExportAcknowledgment(bytes: ByteArray, identity: (Path, BasicFileAttributes) -> Any, beforeLink: () -> Unit) {
        fun node(path: Path): MergeNode {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attrs.isDirectory) return MergeNode(identity(path, attrs), 0)
            if (!attrs.isRegularFile || attrs.size() != bytes.size.toLong()) {
                throw IOException("The private backup acknowledgment changed")
            }
            return MergeNode(identity(path, attrs), attrs.size())
        }
        create(ExportRecord.ACKNOWLEDGED.nameOnDisk, recordIdentity = ::node, verifyRecordLink = { stage ->
            val expected = node(stage)
            beforeLink()
            requireExactStageBytes(stage, bytes)
            if (node(stage) != expected) throw IOException("The forced backup acknowledgment node changed")
        }, discardDefiniteRefusal = true, verifyRefusedStage = { requireExactStageBytes(it, bytes) }) { it.write(bytes) }
    }

    fun requireAndForceExportStage(generation: LibraryGeneration, checkpoint: () -> Unit) =
        requireAndForceClosedCatalog(generation, checkpoint)

    fun requireAndForceClosedCatalog(generation: LibraryGeneration, checkpoint: () -> Unit) =
        requireAndForceCatalog("catalog.sqlite", generation, checkpoint)

    fun requireAndForceDefaultMoveSource(generation: LibraryGeneration, checkpoint: () -> Unit) =
        requireAndForceCatalog(DefaultPopulatedMoveLeaf.SOURCE.nameOnDisk, generation, checkpoint)

    private fun requireAndForceCatalog(leaf: String, generation: LibraryGeneration, checkpoint: () -> Unit) {
        val stage = readPath(leaf)
        if (!presentRegularFile(stage)) throw IOException("Private closed catalog is missing")
        FileChannel.open(stage, READ, WRITE, NOFOLLOW_LINKS).use {
            generation.verifyCatalog(Channels.newInputStream(it), checkpoint)
            it.force(true)
        }
        forceExportJournal()
        verifyClosedCatalog(leaf, generation, checkpoint)
    }

    fun verifyExportStage(generation: LibraryGeneration, checkpoint: () -> Unit) =
        verifyClosedCatalog("catalog.sqlite", generation, checkpoint)

    private fun verifyClosedCatalog(leaf: String, generation: LibraryGeneration, checkpoint: () -> Unit) =
        (open(leaf) ?: throw IOException("Private backup catalog is missing"))
            .use { generation.verifyCatalog(it, checkpoint) }

    /** The private owner name starts as an exclusive hard link to the actual staged inode, not a second catalog copy. */
    fun anchorExportStage() = anchorClosedCatalog("export.catalog.owner")

    fun anchorClosedCatalog(ownerLeaf: String) = anchorCatalog("catalog.sqlite", ownerLeaf)

    fun anchorDefaultMoveCatalogs() {
        anchorCatalog(DefaultPopulatedMoveLeaf.SOURCE.nameOnDisk, DefaultPopulatedMoveLeaf.SOURCE_OWNER.nameOnDisk)
        anchorCatalog(DefaultPopulatedMoveLeaf.CANDIDATE.nameOnDisk, DefaultPopulatedMoveLeaf.CANDIDATE_OWNER.nameOnDisk)
    }

    private fun anchorCatalog(stageLeaf: String, ownerLeaf: String) {
        val stage = readPath(stageLeaf)
        val owner = readPath(ownerLeaf)
        if (!presentRegularFile(stage)) throw IOException("Private closed catalog is missing")
        Files.createLink(owner, stage)
        forceExportJournal()
        requireCatalogOwner(stageLeaf, ownerLeaf)
    }

    fun requireExportStageOwner() = requireClosedCatalogOwner("export.catalog.owner")

    fun requireClosedCatalogOwner(ownerLeaf: String) = requireCatalogOwner("catalog.sqlite", ownerLeaf)

    private fun requireCatalogOwner(stageLeaf: String, ownerLeaf: String) {
        val stage = readPath(stageLeaf)
        val owner = readPath(ownerLeaf)
        if (!presentRegularFile(stage) || !presentRegularFile(owner) || !Files.isSameFile(stage, owner)) {
            throw IOException("The closed catalog has no exact attempt owner")
        }
    }

    fun requireOnlyAnchoredExportStage() {
        requireExportStageOwner()
        try {
            Files.newDirectoryStream(rootPath).use { entries ->
                val names = entries.asSequence().take(3).map { it.fileName.toString() }.toSet()
                if (names != setOf("catalog.sqlite", "export.catalog.owner")) throw IOException("The backup stage retains other evidence")
            }
        } catch (_: DirectoryIteratorException) { throw IOException("The retained backup stage could not be read") }
    }

    /** No recovery caller may unlink an unstarted-looking attempt after process death. A live prepublication refusal is required. */
    fun discardUnpublishedExportStage(generation: LibraryGeneration, checkpoint: () -> Unit,
        requireOriginalAttempt: () -> Unit, requireOriginalStage: () -> Unit,
    ) {
        requireOriginalAttempt()
        requireOriginalStage()
        requireOnlyAnchoredExportStage()
        reclaimExportStage(generation, checkpoint) {
            requireOriginalAttempt()
            requireOriginalStage()
        }
        // Nonrecursive; a new or unexplained entry makes removal fail. Never delete a pathname reported by SQLite or by Files.
        requireOriginalAttempt()
        if (rootPath.toRealPath() != rootPath) throw IOException("The private backup stage changed")
        Files.delete(rootPath)
        forceDirectory(checkNotNull(paths.root.parentFile))
    }

    /** The caller has verified the acknowledgment and holds the private writer lane. Remove only the original closed stage. */
    fun reclaimExportStage(generation: LibraryGeneration, checkpoint: () -> Unit, beforeUnlink: () -> Unit = {}) {
        val stage = readPath("catalog.sqlite")
        val owner = readPath("export.catalog.owner")
        if (presentRegularFile(stage) || presentRegularFile(owner)) {
            requireExportStageOwner()
            verifyExportStage(generation, checkpoint)
            checkpoint()
            beforeUnlink()
            requireExportStageOwner()
            // If interruption leaves just one name, do not infer its identity from its bytes alone on the next attempt.
            Files.delete(owner)
            Files.delete(stage)
        }
        // An absent name can be a prior delivered unlink whose directory barrier failed.
        forceExportJournal()
        if (presentRegularFile(stage) || presentRegularFile(owner)) throw IOException("The acknowledged backup stage is still present")
    }

    /** A prior closed stage is explained only by an independently verified final record still linked to the same file. */
    fun requireResolvedExportStages(records: Set<ExportRecord>) {
        try {
            var count = 0
            Files.newDirectoryStream(rootPath, ".pristinepage-*.part").use { entries ->
                for (entry in entries) {
                    if (++count > ExportRecord.entries.size || !presentRegularFile(entry) ||
                        records.none { Files.isSameFile(entry, readPath(it.nameOnDisk)) }) {
                        throw IOException("The private backup retains an unacknowledged journal stage")
                    }
                }
            }
        } catch (_: DirectoryIteratorException) { throw IOException("The private backup stages could not be read") }
    }

    /** A journal may be positively absent in a fresh attempt; prior staged leaves or other evidence are not absence. */
    fun requireUnstartedExport() {
        try {
            Files.newDirectoryStream(rootPath).use { entries ->
                for (entry in entries) {
                    if (entry.fileName.toString() != "catalog.sqlite" || !presentRegularFile(readPath("catalog.sqlite"))) {
                        throw IOException("The private backup attempt retains unacknowledged evidence")
                    }
                }
            }
        } catch (_: DirectoryIteratorException) { throw IOException("The private backup attempt could not be read") }
    }

    fun forceExportJournal() {
        forceDirectory(paths.root)
        forceDirectory(checkNotNull(paths.root.parentFile))
    }

    enum class RecipeEditRecord(val leaf: String) {
        INTENT("recipe-edit.intent"), COMPLETED("recipe-edit.complete"), ADOPTED("recipe-edit.adopted"),
    }

    fun openRecipeEditRecord(record: RecipeEditRecord) = open(record.leaf)

    fun createRecipeEditRecord(record: RecipeEditRecord, bytes: ByteArray,
        recordIdentity: (Path) -> Any, requireOwner: (Path?) -> Unit,
    ): Any {
        var published: Any? = null
        create(record.leaf, privateSupport = true, beforeStage = { requireOwner(null) },
            recordIdentity = recordIdentity, verifyRecordLink = requireOwner, onVerifiedLink = { published = it },
            discardDefiniteRefusal = record == RecipeEditRecord.ADOPTED) { it.write(bytes) }
        return checkNotNull(published)
    }

    /** Private grant records never cross a library export or accept a destination path from a provider. */
    fun createDefaultOrigin(bytes: ByteArray) =
        create("default-origin", privateSupport = true) { it.write(bytes) }

    fun createFolderGrant(record: LibraryFolderGrantRecord) =
        create(folderGrantPath(record.grantId), privateSupport = true) { it.write(record.encode()) }

    fun readFolderGrant(grantId: String): LibraryFolderGrantRecord? =
        open(folderGrantPath(grantId))?.use { input ->
            val bytes = ByteArray(LibraryFolderGrantRecord.MAX_BYTES)
            var count = 0
            while (count < bytes.size) {
                val read = input.read(bytes, count, bytes.size - count)
                if (read < 0) break
                if (read == 0) throw IOException("The private folder binding could not be read")
                count += read
            }
            if (input.read() != -1) throw IOException("The private folder binding is oversized")
            LibraryFolderGrantRecord.decode(bytes.copyOf(count), grantId)
        }

    fun forceFolderGrants(grantId: String) {
        forceParentOf(folderGrantPath(grantId))
        forceDirectory(paths.root)
    }

    fun createFolderVerification(grantId: String, generation: LibraryGeneration) =
        create(folderVerificationPath(grantId, generation.id), privateSupport = true) { it.write(generation.encode()) }

    fun readFolderVerification(grantId: String, generationId: String): LibraryGeneration? =
        open(folderVerificationPath(grantId, generationId))?.use(LibraryGeneration::read)

    fun forceFolderVerification(grantId: String, generationId: String) {
        forceParentOf(folderVerificationPath(grantId, generationId))
        forceDirectory(paths.root)
    }

    fun forceMergeStage(generation: String, durableAncestor: Path, exactCatalogBytes: Long? = null) {
        val directory = mergeStagePath(generation)
        val stage = readPath("$directory/catalog.sqlite")
        if (!rootPath.startsWith(durableAncestor) || !Files.isDirectory(durableAncestor, NOFOLLOW_LINKS) ||
            durableAncestor.toRealPath() != durableAncestor
        ) throw IOException("Private merge stage has no admitted durable ancestor")
        if (!presentRegularFile(stage)) throw IOException("Private merge stage is missing")
        FileChannel.open(stage, WRITE, NOFOLLOW_LINKS).use {
            if (exactCatalogBytes != null && it.size() != exactCatalogBytes) throw IOException("The private merge stage extent changed")
            it.force(true)
        }
        var containing = checkNotNull(stage.parent)
        while (true) {
            forceDirectory(containing.toFile())
            if (containing == durableAncestor) break
            containing = checkNotNull(containing.parent)
        }
    }

    /** Opaque app-private blob IDs, never source-row paths or logical filenames. */
    fun openPrivateOriginal(blob: String): InputStream? = open(privateOriginalPath(blob))

    fun createPrivateOriginal(blob: String, write: (OutputStream) -> Unit) = create(privateOriginalPath(blob), write = write)

    fun createImportedPrivateOriginal(blob: String, requireCurrent: () -> Unit, write: (OutputStream) -> Unit) {
        claimAbsentPrivateOriginalDirectory(blob, requireCurrent)
        create(privateOriginalPath(blob), beforeStage = requireCurrent, beforeLink = requireCurrent, write = write)
    }

    fun requireAbsentPrivateOriginal(blob: String) {
        if (!Files.notExists(readPath(privateOriginalPath(blob)).parent, NOFOLLOW_LINKS)) {
            throw IOException("The private import original locator is not absent")
        }
    }

    private fun claimAbsentPrivateOriginalDirectory(blob: String, requireCurrent: () -> Unit) {
        val node = readPath(privateOriginalPath(blob)).parent
        requireCurrent()
        paths.createDirectories(node.parent.toFile(), ::forceDirectory)
        requireCurrent()
        // A failed copy can leave a stage without a final original. An existing blob directory is never this import's namespace.
        Files.createDirectory(node)
        forceDirectory(node.parent.toFile())
        requireCurrent()
    }

    fun requireSamePrivateOriginal(primary: String, alias: String) {
        val before = readPath(privateOriginalPath(primary))
        val after = readPath(privateOriginalPath(alias))
        if (!presentRegularFile(before) || !presentRegularFile(after) || !Files.isSameFile(before, after)) {
            throw IOException("The linked private import original changed")
        }
    }

    /** Neither intent nor stage may already belong to this ID. Called under the same writer lane, before the first anchor side effect. */
    fun requireUnusedDefaultImport(operation: String) {
        requireOpaqueId(operation)
        if (!Files.notExists(readPath("$DEFAULT_IMPORT_INTENTS/$operation"), NOFOLLOW_LINKS) ||
            !Files.notExists(readPath("$DEFAULT_IMPORT_STAGES/$operation"), NOFOLLOW_LINKS)) {
            throw IOException("The private library import operation is already retained")
        }
    }

    /** A bounded union for later exact inspection. One-sided entries stay visible and an unknown entry is not treated as absence. */
    fun retainedDefaultImportIds(limit: Int, requireCurrent: () -> Unit,
        nodeIdentity: (Path, BasicFileAttributes) -> Any,
    ): Set<String> = withRetainedDefaultImportIds(limit, requireCurrent, nodeIdentity) { it }

    fun <T> withRetainedDefaultImportIds(limit: Int, requireCurrent: () -> Unit,
        nodeIdentity: (Path, BasicFileAttributes) -> Any, inspect: (Set<String>) -> T,
    ): T {
        require(limit in 1..128)
        data class Inventory(val root: MergeNode, val namespaces: List<MergeNode?>, val attempts: List<Map<String, MergeNode>>)
        fun read(): Inventory {
            val root = defaultImportNode(rootPath, true, nodeIdentity) ?: unverifiableDefaultImport()
            val namespaces = ArrayList<MergeNode?>(2)
            val attempts = ArrayList<Map<String, MergeNode>>(2)
            val union = HashSet<String>()
            for (namespace in listOf(DEFAULT_IMPORT_INTENTS, DEFAULT_IMPORT_STAGES)) {
                val directory = rootPath.resolve(namespace)
                val parent = defaultImportNode(directory, true, nodeIdentity)
                namespaces += parent
                val observed = LinkedHashMap<String, MergeNode>()
                if (parent != null) try {
                    Files.newDirectoryStream(directory).use { entries ->
                        for (entry in entries) {
                            requireCurrent()
                            val id = entry.fileName.toString()
                            try { requireOpaqueId(id) } catch (_: IllegalArgumentException) { unverifiableDefaultImport() }
                            if (union.add(id) && union.size > limit) throw IOException("Retained library imports need attention")
                            val node = defaultImportNode(entry, true, nodeIdentity) ?: unverifiableDefaultImport()
                            if (observed.putIfAbsent(id, node) != null) unverifiableDefaultImport()
                        }
                    }
                } catch (_: DirectoryIteratorException) { unverifiableDefaultImport() }
                attempts += observed
            }
            return Inventory(root, namespaces, attempts)
        }
        requireCurrent()
        val observed = read()
        val ids = buildSet { observed.attempts.forEach { addAll(it.keys) } }
        requireCurrent()
        val result = inspect(ids)
        requireCurrent()
        if (read() != observed) unverifiableDefaultImport()
        requireCurrent()
        return result
    }

    /** Authenticate one retained copy attempt, not its Room outcome. Missing, malformed or changed evidence authorizes neither replay nor removal. */
    fun observeDefaultImport(operation: String, requireCurrent: () -> Unit = {},
        nodeIdentity: (Path, BasicFileAttributes) -> Any = { _, attrs ->
            attrs.fileKey() ?: throw IOException("The private import file cannot be identified")
        },
    ): DefaultLibraryImportIntent? = withObservedDefaultImport(operation, requireCurrent, nodeIdentity) { it }

    /** Keep a read-only metadata lookup inside the file identity proof without hashing the catalog again. */
    fun <T> withObservedDefaultImport(operation: String, requireCurrent: () -> Unit,
        nodeIdentity: (Path, BasicFileAttributes) -> Any, admitBytes: (Long) -> Unit = {},
        hashCheckpoint: () -> Unit = requireCurrent,
        read: (DefaultLibraryImportIntent?) -> T,
    ): T {
        requireOpaqueId(operation)
        fun unresolved(): Nothing = unverifiableDefaultImport()
        val intentParent = rootPath.resolve(DEFAULT_IMPORT_INTENTS)
        val stageParent = rootPath.resolve(DEFAULT_IMPORT_STAGES)
        val intentAttempt = intentParent.resolve(operation)
        val stageAttempt = stageParent.resolve(operation)
        val intent = intentAttempt.resolve("intent")
        val catalog = stageAttempt.resolve("candidate.sqlite")
        fun node(path: Path, directory: Boolean): MergeNode? = defaultImportNode(path, directory, nodeIdentity)
        fun leaf(attempt: Path, expected: Path): MergeNode {
            try {
                Files.newDirectoryStream(attempt).use {
                    if (it.asSequence().take(2).toList() != listOf(expected)) unresolved()
                }
            } catch (_: DirectoryIteratorException) { unresolved() }
            return node(expected, directory = false) ?: unresolved()
        }
        data class Evidence(val directories: List<MergeNode?>, val intent: MergeNode?, val catalog: MergeNode?)
        fun evidence(): Evidence {
            // Probe the canonical root first, then descend only through a confirmed directory. A redirected ancestor is not absence.
            val root = node(rootPath, true) ?: unresolved()
            val intentNamespace = node(intentParent, true)
            val stageNamespace = node(stageParent, true)
            val intentDirectory = intentNamespace?.let { node(intentAttempt, true) }
            val stageDirectory = stageNamespace?.let { node(stageAttempt, true) }
            return Evidence(listOf(root, intentNamespace, stageNamespace, intentDirectory, stageDirectory),
                intentDirectory?.let { leaf(intentAttempt, intent) }, stageDirectory?.let { leaf(stageAttempt, catalog) })
        }
        requireCurrent()
        val before = evidence()
        val intentNode = before.intent
        val catalogNode = before.catalog
        val observed = if (intentNode == null && catalogNode == null) null else {
            if (intentNode == null || catalogNode == null || intentNode.byteCount !in 1..DefaultLibraryImportIntent.MAX_BYTES.toLong() ||
                catalogNode.byteCount !in 1..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES) unresolved()
            admitBytes(intentNode.byteCount + catalogNode.byteCount)
            val bytes = ByteArray(intentNode.byteCount.toInt())
            DataInputStream(Files.newInputStream(intent, READ, NOFOLLOW_LINKS)).use {
                it.readFully(bytes)
                if (it.read() != -1) unresolved()
            }
            val parsed = DefaultLibraryImportIntent.read(bytes)
            if (parsed.binding.operationId != operation || parsed.binding.candidate.byteCount != catalogNode.byteCount ||
                fingerprintClosedLibraryCatalog(catalog.toFile(), catalogNode.byteCount, hashCheckpoint) != parsed.binding.candidate) unresolved()
            parsed
        }
        requireCurrent()
        if (evidence() != before) unresolved()
        val result = read(observed)
        // An authority callback may observe a changed owner after the first readback. Do not deliver its old file proof.
        requireCurrent()
        if (evidence() != before) unresolved()
        requireCurrent()
        return result
    }

    private fun defaultImportNode(path: Path, directory: Boolean,
        identity: (Path, BasicFileAttributes) -> Any,
    ): MergeNode? {
        val attrs = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (_: NoSuchFileException) { return null }
        if ((if (directory) !attrs.isDirectory else !attrs.isRegularFile) || path.toRealPath() != path) unverifiableDefaultImport()
        return MergeNode(identity(path, attrs) to attrs.lastModifiedTime().takeUnless { directory }, if (directory) 0L else attrs.size())
    }

    private fun unverifiableDefaultImport(): Nothing = throw IOException("The retained Default import attempt could not be verified")

    /** An attempt directory is permanently spent on creation, even if its intent did not become positively durable. */
    fun beginDefaultImportIntent(operation: String, bytes: ByteArray, requireCurrent: () -> Unit) {
        requireOpaqueId(operation)
        require(bytes.size in 1..DefaultLibraryImportIntent.MAX_BYTES)
        val journal = paths.beneath(DEFAULT_IMPORT_INTENTS)
        val attempt = readPath("$DEFAULT_IMPORT_INTENTS/$operation")
        requireCurrent()
        paths.createDirectories(journal, ::forceDirectory)
        admitPrivateSupportStage(journal.toPath())
        requireCurrent()
        Files.createDirectory(attempt)
        forceDirectory(journal)
        val record = "$DEFAULT_IMPORT_INTENTS/$operation/intent"
        create(record, beforeStage = requireCurrent, beforeLink = requireCurrent) { it.write(bytes) }
        requireCurrent()
        val retained = open(record) ?: throw IOException("The private import intent is missing")
        retained.buffered().use {
            for (byte in bytes) if (it.read() != byte.toInt().and(255)) throw IOException("The private import intent changed")
            if (it.read() != -1) throw IOException("The private import intent changed")
        }
        requireCurrent()
    }

    /** Keep a same-inode catalog anchor before publishing an intent naming its bytes. A partial attempt is retained, never replaced. */
    fun retainDefaultImportCatalog(operation: String, stage: Path, requireCurrent: () -> Unit) {
        requireOpaqueId(operation)
        val directory = paths.beneath(DEFAULT_IMPORT_STAGES)
        val exactAttempt = readPath("$DEFAULT_IMPORT_STAGES/$operation")
        val catalog = exactAttempt.resolve("candidate.sqlite")
        requireCurrent()
        paths.createDirectories(directory, ::forceDirectory)
        admitPrivateSupportStage(directory.toPath())
        requireCurrent()
        Files.createDirectory(exactAttempt)
        forceDirectory(directory)
        FileChannel.open(stage, WRITE, NOFOLLOW_LINKS).use { it.force(true) }
        requireCurrent()
        Files.createLink(catalog, stage)
        forceDirectory(exactAttempt.toFile())
        if (!presentRegularFile(catalog) || !Files.isSameFile(catalog, stage)) throw IOException("The retained import catalog changed")
        requireCurrent()
    }

    fun publishRestoreReceipt(expected: ByteArray) {
        val path = "catalog.ready"
        create(path) { it.write(expected) }
        val observed = open(path) ?: throw IOException("Restore completion receipt is missing")
        observed.use { input ->
            for (byte in expected) if (input.read() != byte.toInt().and(255)) throw IOException("Restore completion receipt changed")
            if (input.read() != -1) throw IOException("Restore completion receipt has trailing data")
        }
    }

    /** Duplicate destination locators can share their already verified immutable inode; never link back to the backup. */
    fun linkPrivateOriginal(existing: String, duplicate: String) = linkPrivateOriginal(existing, duplicate, claimNew = false) {}

    fun linkImportedPrivateOriginal(existing: String, duplicate: String, requireCurrent: () -> Unit) =
        linkPrivateOriginal(existing, duplicate, claimNew = true, requireCurrent)

    private fun linkPrivateOriginal(existing: String, duplicate: String, claimNew: Boolean, requireCurrent: () -> Unit) {
        requireCurrent()
        val source = readPath(privateOriginalPath(existing))
        if (!presentRegularFile(source)) throw IOException("Primary restored original is missing")
        val target = paths.beneath(privateOriginalPath(duplicate))
        val parent = checkNotNull(target.parentFile)
        if (claimNew) claimAbsentPrivateOriginalDirectory(duplicate, requireCurrent) else paths.createDirectories(parent, ::forceDirectory)
        requireCurrent()
        Files.createLink(target.toPath(), source)
        forceDirectory(parent)
    }

    override fun createMarker(generation: LibraryGeneration, bytes: ByteArray) {
        require(bytes.contentEquals(generation.encode()))
        create(markerPath(generation)) { it.write(bytes) }
    }

    override fun createMergeMarker(generation: LibraryGeneration, bytes: ByteArray, requireStage: () -> Unit, requireCurrent: () -> Unit) {
        require(bytes.contentEquals(generation.encode()))
        create(markerPath(generation), beforeLink = requireCurrent, beforeStage = requireStage) { it.write(bytes) }
    }

    /** Iterates a bounded inventory and refuses uncertainty rather than silently opening an older generation. Does not publish, remove or repair anything. */
    fun readTip(checkpoint: () -> Unit = {}): LibraryGeneration = generationInventory(checkpoint).tip

    override fun generationInventory(checkpoint: () -> Unit): LibraryGenerationInventory {
        val root = readPath("generations")
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw IOException("Library generation folder is unavailable")
        val markers = ArrayList<LibraryGeneration>()
        var entries = 0
        try {
            Files.newDirectoryStream(root).use {
                for (entry in it) {
                    checkpoint()
                    if (++entries > 2 * LibraryGenerationChain.MAX_MARKERS) throw IOException("Library generation inventory exceeds the limit")
                    val leaf = entry.fileName.toString()
                    if (!leaf.endsWith(".complete")) continue
                    if (markers.size == LibraryGenerationChain.MAX_MARKERS) throw IOException("Library generation inventory exceeds the limit")
                    val marker = open("generations/$leaf")?.use(LibraryGeneration::read)
                        ?: throw IOException("Library marker disappeared")
                    if (leaf != "${marker.id}.complete") throw IOException("Library marker name does not match the generation")
                    markers += marker
                }
            }
        } catch (_: DirectoryIteratorException) {
            throw IOException("Library generation inventory could not be read")
        }
        checkpoint()
        return LibraryGenerationInventory(markers, entries)
    }

    override fun confirmPayloadDurability(generation: LibraryGeneration, requiresObjects: Boolean) {
        forceParentOf(generation.catalogPath)
        val objects = readPath("objects")
        val attributes = try { Files.readAttributes(objects, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (missing: NoSuchFileException) {
            if (requiresObjects) throw missing
            null
        }
        if (attributes != null) {
            if (!attributes.isDirectory) throw IOException("Library objects namespace is not a directory")
            forceDirectory(objects.toFile())
        }
        // The root may have acquired the catalogs/objects directory links since the last acknowledged generation.
        forceDirectory(paths.root)
        forceDirectory(checkNotNull(paths.root.parentFile))
    }

    override fun confirmMarkerDurability(generation: LibraryGeneration) {
        forceParentOf(markerPath(generation))
        forceDirectory(paths.root)
        forceDirectory(checkNotNull(paths.root.parentFile))
    }

    private fun forceParentOf(relativePath: String) =
        forceDirectory(checkNotNull(paths.beneath(relativePath).parentFile))

    private fun open(relativePath: String): InputStream? {
        val path = readPath(relativePath)
        if (!presentRegularFile(path)) return null
        // An open failure after positive observation is uncertain, not evidence that a new object can be created here.
        return Files.newInputStream(path, READ, NOFOLLOW_LINKS)
    }

    private fun readPath(relativePath: String): Path = try {
        paths.beneath(relativePath).toPath()
    } catch (_: IllegalArgumentException) {
        throw IOException("Library path redirects outside its owned location")
    }

    private fun create(relativePath: String, privateSupport: Boolean = false, beforeLink: () -> Unit = {},
        beforeStage: () -> Unit = {}, recordIdentity: ((Path) -> Any)? = null,
        verifyRecordLink: ((Path) -> Unit)? = null, onVerifiedLink: (Any) -> Unit = {},
        discardDefiniteRefusal: Boolean = false, verifyRefusedStage: ((Path) -> Unit)? = null, stagePrefix: String = ".pristinepage-",
        write: (OutputStream) -> Unit,
    ) {
        val file = paths.beneath(relativePath)
        val destination = file.toPath()
        if (presentRegularFile(destination)) throw FileAlreadyExistsException(file.name)
        val parent = checkNotNull(file.parentFile)
        paths.createDirectories(parent, ::forceDirectory)
        if (privateSupport) admitPrivateSupportStage(parent.toPath())
        forceDirectory(parent)
        val parentPath = parent.toPath()
        val prelinkOwner = if (discardDefiniteRefusal) recordIdentity?.invoke(parentPath) else null
        beforeStage()
        val stage = Files.createTempFile(parent.toPath(), stagePrefix, ".part")
        FileChannel.open(stage, WRITE, NOFOLLOW_LINKS).use { channel ->
            write(Channels.newOutputStream(channel))
            channel.force(true)
        }
        // The exclusive link makes the closed stage visible without replacing any existing leaf. A backend without this primitive refuses rather than copying into the final name.
        val forced = recordIdentity?.invoke(stage)
        try {
            beforeLink()
            verifyRecordLink?.invoke(stage)
            if (verifyRefusedStage != null && recordIdentity?.invoke(parentPath) != prelinkOwner) {
                throw IOException("The private publication directory changed before linking")
            }
        } catch (refused: Exception) {
            if (prelinkOwner != null && forced != null) {
                try {
                    // The publisher has not called createLink. Only discard the exact temporary record inside its original private directory.
                    if (recordIdentity(parentPath) == prelinkOwner && Files.notExists(destination, NOFOLLOW_LINKS) &&
                        recordIdentity(stage) == forced) {
                        verifyRefusedStage?.invoke(stage)
                        if (verifyRefusedStage == null || (recordIdentity(parentPath) == prelinkOwner &&
                                recordIdentity(stage) == forced && Files.notExists(destination, NOFOLLOW_LINKS))) {
                            Files.delete(stage)
                            forceDirectory(parent)
                            if (!Files.notExists(stage, NOFOLLOW_LINKS)) throw IOException("The refused private stage remains")
                        }
                    }
                } catch (cleanup: Exception) { if (cleanup !== refused) refused.addSuppressed(cleanup) }
            }
            throw refused
        }
        if (recordIdentity != null && recordIdentity(stage) != forced) {
            throw IOException("The closed private record changed before publication")
        }
        Files.createLink(destination, stage)
        forceDirectory(parent)
        if (recordIdentity != null &&
            (verifyRefusedStage != null && recordIdentity(parentPath) != prelinkOwner ||
                recordIdentity(stage) != forced || recordIdentity(destination) != forced || !Files.isSameFile(stage, destination))
        ) throw IOException("The durable private record no longer names its forced inode")
        forced?.let(onVerifiedLink)
        // A failed write, close or sync keeps its exact stage as recovery evidence. Once durable, unlink only this attempt's temporary name; never remove the final name.
        try { Files.deleteIfExists(stage) } catch (_: IOException) { /* The verified object remains usable. */ }
    }

    private fun requireExactStageBytes(stage: Path, bytes: ByteArray, message: String = "The forced private acknowledgment bytes changed") {
        Files.newInputStream(stage, READ, NOFOLLOW_LINKS).buffered(bytes.size + 1).use { input ->
            for (byte in bytes) {
                if (input.read() != (byte.toInt() and 255)) throw IOException(message)
            }
            if (input.read() != -1) throw IOException(message)
        }
    }

    private fun admitPrivateSupportStage(directory: Path) {
        // The settings lane serializes these writes. Refusal does not prune a locator or prevent reopening an exact existing record.
        try {
            Files.newDirectoryStream(directory).use { entries ->
                var retained = 0
                var stages = 0
                for (entry in entries) {
                    val name = entry.fileName.toString()
                    if (name.startsWith(".pristinepage-") && name.endsWith(".part") && ++stages >= 4) {
                        throw IOException("Retained library folder stages need attention")
                    }
                    // The closed stage and its exclusive publication link can add two directory entries.
                    if (++retained > 4_094) throw IOException("Retained library folder records need attention")
                }
            }
        } catch (_: DirectoryIteratorException) {
            throw IOException("Private library folder records could not be read")
        }
    }

    private fun presentRegularFile(path: Path): Boolean {
        val attributes = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (_: NoSuchFileException) { return false }
        if (!attributes.isRegularFile) throw IOException("Library leaf is not a regular file")
        return true
    }

    private fun forceDirectory(directory: File) {
        if (!directorySync.sync(directory)) throw IOException("Library directory durability is unavailable")
    }

    private fun objectPath(id: LibraryObjectTransfer.ObjectId) = "objects/${id.sha256}"
    private fun markerPath(generation: LibraryGeneration) = "generations/${generation.id}.complete"
    private fun folderGrantPath(grantId: String): String {
        requireOpaqueId(grantId)
        return "folder-grants/$grantId"
    }

    private fun folderVerificationPath(grantId: String, generationId: String): String {
        requireOpaqueId(grantId)
        requireOpaqueId(generationId)
        return "folder-verifications/$grantId-$generationId"
    }
    private fun mergeStagePath(generation: String): String {
        requireOpaqueId(generation)
        return "merge-stages/$generation"
    }

    private fun privateOriginalPath(blob: String): String {
        requireOpaqueId(blob)
        return "sources/$blob/original.bin"
    }
}
