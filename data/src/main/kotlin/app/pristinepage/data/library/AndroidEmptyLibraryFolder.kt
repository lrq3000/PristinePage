package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.library.AndroidLibraryDescriptorAncestry.Observation
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Creates the first marker in a confirmed empty Files tree, using the same leaf writer and catalog publication as export. */
internal class AndroidEmptyLibraryFolder(context: Context, private val scratchDirectory: File) {
    private val app = context.applicationContext
    private val folder = AndroidLibraryWritableFolder(app)

    suspend fun observeEmpty(tree: Uri): Observation? = folder.useTree(tree, AndroidLibraryWritableFolder.Access.PERSISTED) { provider ->
        provider.openDirectory(provider.root).use { root ->
            if (provider.children(provider.root, 2_048).isNotEmpty()) return@use null
            AndroidLibraryDescriptorAncestry.requirePhysicallyEmpty(root)
            provider.requireDirectory(provider.root, root)
            AndroidLibraryDescriptorAncestry.observe(root)
        }
    }

    suspend fun <T : Any> start(tree: Uri, expectedRoot: Observation, previous: Uri?, requireCurrent: () -> Unit,
        verifyPublished: suspend (LibraryGeneration) -> T,
    ): T = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive(); requireCurrent() }
        // Reject known nested/identical locators before consuming private staging space. A positive hint must still be proven with real descriptors.
        if (previous != null) LibraryTreeAncestryHint.parentHops(
            checkNotNull(AndroidLibraryTreeRead.localTreeDocumentId(previous)), checkNotNull(AndroidLibraryTreeRead.localTreeDocumentId(tree)),
        )
        val files = app.filesDir.toPath().toRealPath()
        val scratch = canonicalLibraryDirectory(scratchDirectory, files)
        if (scratch.toFile().usableSpace < 3 * MAX_PORTABLE_BYTES) throw IOException("Not enough space for a closed empty library")
        checkpoint()
        val attempt = LocalEmptyLibraryAttempts(scratch, PlatformDirectorySync, ::androidPrivateLibraryNode).allocate()
        var heldCatalog: ParcelFileDescriptor? = null
        try {
            publishEmpty(tree, expectedRoot, previous, scratch, attempt, checkpoint, pinCatalog = { file ->
                check(heldCatalog == null)
                val owner = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                heldCatalog = owner
                val node = Os.fstat(owner.fileDescriptor)
                if (!OsConstants.S_ISREG(node.st_mode) || node.st_ino <= 0 || node.st_nlink != 1L) {
                    throw IOException("The new empty library catalog is not an exclusively owned file")
                }
                node.st_dev to node.st_ino
            }, verifyPublished)
        } finally { heldCatalog?.close() }
    }

    private suspend fun <T : Any> publishEmpty(tree: Uri, expectedRoot: Observation, previous: Uri?, scratch: java.nio.file.Path,
        attempt: LocalEmptyLibraryAttempts.Attempt, checkpoint: () -> Unit, pinCatalog: (File) -> Pair<Long, Long>,
        verifyPublished: suspend (LibraryGeneration) -> T,
    ): T {
        val stage = attempt.directory
        val catalog = stage.resolve("catalog.sqlite")
        val empty = RoomLibrarySavedCatalog.Snapshot(emptyList(), emptyList(), emptyList(), emptyList())
        val reader = RoomLibraryCatalogReader(app, MAX_PORTABLE_BYTES)
        var original: Pair<Long, Long>? = null
        val schema = RoomLibraryCatalogStage(app).writeOwned(empty, catalog.toFile()) {
            original = pinCatalog(catalog.toFile())
        }
        reader.verifyStagedProjection(catalog.toFile(), empty, checkpoint)
        val generation = LibraryGeneration(UUID.randomUUID().toString(), UUID.randomUUID().toString(), null, schema,
            fingerprintClosedLibraryCatalog(catalog.toFile(), checkpoint))
        attempt.pinCatalog(generation, checkNotNull(original))
        val required = 2 * generation.catalog.byteCount + 64 * 1024
        if (scratch.toFile().usableSpace < required) {
            attempt.discardBeforeIntent()
            throw IOException("Not enough space to verify the empty library")
        }
        val spend = LocalLibraryMoveAuthorization(stage.toFile(), onSpent = attempt::noteSpend)
        fun requireStage() {
            checkpoint()
            attempt.requireCurrent()
        }
        try {
            folder.useTree(tree, AndroidLibraryWritableFolder.Access.PERSISTED) { provider ->
                fun publish(checkSeparation: () -> Unit) {
                    fun requirePublication() {
                        requireStage()
                        checkSeparation()
                    }
                    AndroidNewLibraryBackup.create(provider, null, required, emptySet(), spend, recordIntent = {
                        requirePublication()
                        val header = ("pristinepage-new-files-library-v1\n$tree\n$expectedRoot\n").toByteArray(Charsets.UTF_8)
                        attempt.recordIntent(header + generation.encode())
                    }, requireEmptyRoot = {
                        requirePublication()
                        requireRoot(it.descriptor, expectedRoot)
                    }, requireOwner = ::requirePublication, expectedParent = expectedRoot,
                        verifyFirstCreate = attempt::requirePinnedCatalog) { target, _ ->
                        LibraryCatalogPublication(target, stage, ::requirePublication).publish(generation, MAX_PORTABLE_BYTES,
                            { Files.newInputStream(catalog, READ, NOFOLLOW_LINKS) }, createOnly = true) { candidate ->
                            reader.verifyStagedProjection(candidate, empty, ::requirePublication)
                        }
                        target.requireCompleteLayout()
                    }
                }
                if (previous == null) publish {}
                else provider.openDirectory(provider.root).use { held ->
                    requireStage()
                    requireRoot(held, expectedRoot)
                    provider.withSeparatePreviousRoot(previous, held, ::publish)
                }
            }
        } catch (refused: BackupCapacityBeforePublication) {
            attempt.discardBeforeIntent()
            throw refused
        }
        checkpoint()
        val verified = verifyPublished(generation)
        checkpoint()
        attempt.archivePublished()
        return verified
    }

    private fun requireRoot(root: ParcelFileDescriptor, expected: Observation) {
        if (AndroidLibraryDescriptorAncestry.observe(root) != expected) throw IOException("The confirmed empty folder changed")
    }
}
