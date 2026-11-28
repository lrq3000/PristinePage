package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import app.pristinepage.core.io.transferExactBytes
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.library.AndroidLibraryWritableFolder.Access.PERSISTED
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/** Only an already borrowed Default Room graph can attest the current saved projection before an unperformed cutover. */
internal class DefaultEmptyMoveSource(private val app: Context, private val database: PristineDatabase, private val originals: File) {
    suspend fun prepare(stage: Path, target: RoomLibraryExportInput.Companion.RootGeneration, requireCurrent: () -> Unit): RoomLibraryExportInput =
        RoomLibraryExportInput.prepare(app, RoomLibrarySavedCatalog(database).capture(), originals, stage.toFile(), requireCurrent, target)

    suspend fun verify(stage: File, checkpoint: () -> Unit) {
        val snapshot = RoomLibrarySavedCatalog(database).capture()
        RoomLibraryCatalogReader(app, MAX_PORTABLE_BYTES).verifyStagedProjection(stage, snapshot, checkpoint)
        val source = SourceFiles(originals)
        var remaining = AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES
        for (blob in snapshot.originals) {
            checkpoint()
            if (blob.byteCount !in 1..remaining) throw IOException("The Default Move original verification limit was reached")
            remaining -= blob.byteCount
            val file = source.finalFile(blob.sourceBlobId).toPath()
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw IOException("The Default Move original is unavailable")
            Files.newInputStream(file, READ, NOFOLLOW_LINKS).use {
                transferExactBytes(it, null, blob.byteCount, blob.byteSha256, checkpoint)
            }
        }
    }

    fun requireRootIs(expected: Path) {
        val actual = originals.absoluteFile.toPath()
        if (actual != expected || !Files.notExists(actual, NOFOLLOW_LINKS) && actual.toRealPath() != expected) {
            throw IOException("The borrowed Default Move root changed")
        }
    }
}

/** Shared publisher and pointer-only observer for a confirmed, positively empty destination. */
internal class AndroidEmptyLibraryMove(private val app: Context, scratch: File, private val files: Path) {
    private val reader = AndroidLibraryTreeRead(app, scratch)
    private val writable = AndroidLibraryWritableFolder(app)
    val attempts = LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode)

    suspend fun publish(
        issuer: Selected, preview: AndroidLibraryStartup.FolderPreview.Empty, operation: String, boot: Int,
        defaultSource: DefaultEmptyMoveSource?, requireCurrent: () -> Unit, retainDestination: () -> Unit,
    ): LocalMoveToEmptyAttempts.Receipt {
        if (files.toFile().usableSpace < 3 * MAX_PORTABLE_BYTES) throw IOException("Not enough space for the Move catalog")
        val tree = preview.tree
        val destination = LibraryFolderGrantRecord(operation, tree.toString(), 3)
        val targetKey = selectedMergeRootKey(tree, preview.root)
        val generation = RoomLibraryExportInput.Companion.RootGeneration(issuer.selection.identity.libraryId, operation)
        val stage = attempts.allocate(operation)
        var token: LocalMoveToEmptyAttempts.LiveCompletion? = null
        fun publication(input: RoomLibraryExportInput, sourceKey: String, privateIdentities: Set<Pair<Long, Long>>): AndroidFolderBackupPublication {
            val intent = LibraryMoveToEmptyIntent.capture(issuer, sourceKey, destination, targetKey, input.generation, boot)
            val required = input.requiredSpace(1, AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES)
            if (files.toFile().usableSpace < input.metadataBytes(1)) throw IOException("Not enough space to verify the Move catalog")
            return AndroidFolderBackupPublication(checkNotNull(stage.catalog.parent), input, required, privateIdentities,
                recordIntent = { actual ->
                    requireCurrent()
                    if (actual.first != preview.root.identity.device || actual.second != preview.root.identity.inode) {
                        throw LibraryTreeUnavailable("The confirmed empty Move folder changed")
                    }
                    token = stage.recordIntent(intent, requireCurrent)
                }, initializeEmptyRoot = true, retainBeforeFirstCreate = retainDestination, requireAttempt = { token?.requireWriter() },
                verifyFirstCreate = { checkNotNull(token).requireFirstCreate() })
        }
        when (issuer) {
            is Selected.Default -> {
                val source = checkNotNull(defaultSource)
                val root = defaultRoot()
                source.requireRootIs(root)
                val rootKey = defaultKey(root)
                fun check() {
                    requireCurrent()
                    source.requireRootIs(root)
                    if (defaultKey(root) != rootKey) throw IOException("The Default Move source changed")
                }
                val input = source.prepare(stage.catalog, generation, ::check)
                source.verify(stage.catalog.toFile(), ::check)
                val privateKeys = setOfNotNull(androidPrivateLibraryNode(files),
                    root.takeUnless { Files.notExists(it, NOFOLLOW_LINKS) }?.let(::androidPrivateLibraryNode))
                val publisher = publication(input, rootKey, privateKeys)
                writable.useTree(tree, PERSISTED) { provider ->
                    publisher.write(provider, input.requirements, provider.checkpoint, ::check, preview.root)
                }
            }
            is Selected.Folder -> reader.useSelectedBackupSource(Uri.parse(issuer.grant.exactUri), issuer.expectedGeneration, tree,
                requireCurrent, emptyDestination = preview.root) { snapshot, source, publish ->
                val input = RoomLibraryExportInput.prepareSelected(app, snapshot, stage.catalog.toFile(), requireCurrent, generation)
                publish(publication(input, selectedMergeRootKey(Uri.parse(issuer.grant.exactUri), source), setOf(androidPrivateLibraryNode(files))))
            }
            else -> throw IOException("The Move source is unavailable")
        }
        // If any writer descriptor failed to close, there is no completion. No observer can recreate it.
        return checkNotNull(token).complete(requireCurrent)
    }

    suspend fun <T : Any> independentlyReopen(receipt: LocalMoveToEmptyAttempts.Receipt, stillIssuing: Boolean,
        defaultSource: DefaultEmptyMoveSource?, requireCurrent: () -> Unit,
        choose: (LibraryGeneration, () -> Unit) -> T,
    ): T {
        val intent = receipt.intent
        return when (intent.issuer) {
            is Selected.Folder -> reader.reopenEmptySelectedMove(intent, requireCurrent, choose)
            is Selected.Default -> {
                val root = defaultRoot()
                fun requireSource() {
                    requireCurrent()
                    if (defaultKey(root) != intent.sourceRootKey) throw IOException("The Default Move source changed")
                }
                requireSource()
                if (stillIssuing) {
                    val source = defaultSource ?: throw IOException("The issuing Default graph is not held")
                    source.requireRootIs(root)
                    attempts.withCatalog(receipt, ::requireSource) { file -> source.verify(file, ::requireSource) }
                }
                val tree = Uri.parse(intent.destination.exactUri)
                val live = reader.verifyRecipeEditTarget(tree, intent.generation, ::requireSource)
                val input = reader.confirmedWritableInput(live)
                if (selectedMergeRootKey(tree, checkNotNull(input.root)) != intent.destinationRootKey) {
                    throw LibraryTreeUnavailable("The confirmed Move folder changed")
                }
                reader.openConfirmedFolder(live, ::requireSource, choose = choose)
            }
            else -> throw IOException("The Move source is unavailable")
        }
    }

    private fun defaultRoot() = files.resolve("store")

    suspend fun acknowledge(receipt: LocalMoveToEmptyAttempts.Receipt, adopted: Selected.Folder, requireCurrent: () -> Unit) {
        fun requireSource() {
            requireCurrent()
            if (receipt.intent.issuer is Selected.Default && defaultKey(defaultRoot()) != receipt.intent.sourceRootKey) {
                throw IOException("The Default Move source changed")
            }
        }
        reader.withEmptyMoveAcknowledgmentRoots(receipt.intent, ::requireSource) { destination, requireLive ->
            attempts.acknowledge(receipt, adopted, ::requireSource, requireLive, destination)
        }
        requireSource()
    }

    private fun defaultKey(root: Path): String {
        check(root == defaultRoot())
        return defaultMoveSourceRootKey(app, files)
    }
}

internal fun defaultMoveSourceRootKey(app: Context, files: Path): String {
    val db = app.getDatabasePath("pristinepage.db").absoluteFile.toPath()
    if (!Files.isRegularFile(db, NOFOLLOW_LINKS) || db.toRealPath() != db) {
        throw IOException("The Default Move database is unavailable")
    }
    val root = files.resolve("store")
    val (device, inode) = androidPrivateLibraryNode(db)
    val source = if (Files.notExists(root, NOFOLLOW_LINKS)) "absent:${localLibraryRootKey(files)}" else localLibraryRootKey(root)
    return backupSha256("pristinepage-default-move-source-v1\n$source\n$device\n$inode\n".toByteArray(Charsets.US_ASCII))
}
