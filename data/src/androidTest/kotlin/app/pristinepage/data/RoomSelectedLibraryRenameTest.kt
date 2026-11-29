package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrInput
import app.pristinepage.core.ocr.OcrLanguagePack
import app.pristinepage.core.ocr.OcrLanguagePacks
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.ocr.OcrText
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryPortableCatalogProjection
import app.pristinepage.data.library.LibraryProviderMutationWitness
import app.pristinepage.data.library.LibrarySavedOcr
import app.pristinepage.data.library.LocalLibrarySettingsBootstrap
import app.pristinepage.data.library.RoomLibraryCatalogReader
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.RoomLibrarySavedOcr
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceCaptureDate
import app.pristinepage.data.repository.OcrJobInput
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.RoomDocumentRepository
import app.pristinepage.data.repository.RoomEditablePages
import app.pristinepage.data.repository.RoomMetadataAccess
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomSelectedLibraryRenameTest {
    @Test fun closedRenameChangesOnlyTheTargetTitleRevisionAndTimestamp() = runBlocking<Unit> {
        withScratch { context, root ->
            val sourceRoot = File(root, "source").also { check(it.mkdir()) }
            RoomSourceIngestIntegrationTest.Fixture(captureDate = SourceCaptureDate(20000L), ownedRoot = sourceRoot).use { source ->
                source.sourceDisplayName = "Cover.png"
                val page = source.store.ingest(source.reference, source.reserve().single()) as IngestResult.Committed
                val metadata = RoomMetadataAccess(source.database)
                val commands = RoomDocumentRepository(metadata, RecipeAdmission { _, _ -> null })
                val other = commands.createDocument("An unrelated album")
                assertTrue(commands.rotatePage(page.pageId, 1, 1) is DocumentMutationResult.Applied)
                val accepted = RoomEditablePages(metadata, source.database.catalog()).load(source.document, page.pageId)
                val producer = JobId(id())
                val configuration = OcrConfiguration("fixture-ocr", 1, OcrLayout.SPARSE_TEXT,
                    OcrLanguagePacks(listOf(OcrLanguagePack("eng", "e".repeat(64)))))
                val input = OcrJobInput(source.document, OcrInput(page.pageId.value, 2, page.sourcePixelHash),
                    page.sourceId, accepted.recipeHash, 1, configuration)
                val text = "  Synthetic cafe\u0301\r\n"
                metadata.transaction {
                    RoomLibrarySavedOcr(source.database).restoreInTransaction(LibrarySavedOcr(producer, input, OcrText(text), 1, 11, 12))
                }
                val baseline = RoomLibrarySavedCatalog(source.database).capture()
                val before = baseline.albums.single { it.row.documentId == source.document.value }
                val original = source.files.finalFile(baseline.originals.single().sourceBlobId)
                val payload = original.readBytes()
                val file = File(root, "renamed.sqlite")
                val rename = RoomLibraryCatalogStage(context).stageRename(baseline, file, source.document, before.row.documentRevision,
                    "\u2003\ufeffCafe\u0301  archive\u2003", clock = { 1700000000123L })
                val applied = (rename as RoomLibraryCatalogStage.CatalogEdit.Ready<DocumentMutationResult.Applied>).result
                assertEquals(DocumentMutationResult.Applied(before.row.documentRevision + 1, emptyList(), null), applied)
                val closed = RoomLibraryCatalogReader(context, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
                    .read(file) { LibraryPortableCatalogProjection(it, verifyDerivedOcr = true) {}.snapshot() }
                val renamed = closed.albums.single { it.row.documentId == source.document.value }
                assertEquals(before.row.copy(title = "\ufeffCafe\u0301  archive", documentRevision = before.row.documentRevision + 1,
                    updatedAt = 1700000000123L), renamed.row)
                assertEquals(baseline.albums.single { it.row.documentId == other.value }.row,
                    closed.albums.single { it.row.documentId == other.value }.row)
                assertEquals("Cover.png", renamed.pages.single().filename)
                assertEquals(before.pages.single().row, renamed.pages.single().row)
                assertEquals(listOf(1L, 2L), renamed.pages.single().revisions.map { it.recipeRevision })
                for ((prior, actual) in before.pages.single().revisions.zip(renamed.pages.single().revisions)) {
                    assertArrayEquals(prior.canonicalRecipe, actual.canonicalRecipe)
                    assertEquals(prior, actual.copy(canonicalRecipe = prior.canonicalRecipe))
                }
                assertTrue(renamed.undo.single().sameRecord(before.undo.single()))
                val saved = checkNotNull(renamed.pages.single().savedOcr)
                assertEquals(producer, saved.producerId)
                assertEquals(input, saved.intent)
                assertEquals(text, saved.text.value)
                assertEquals(baseline.days, closed.days)
                assertEquals(baseline.sources.single().copy(refCount = 0), closed.sources.single())
                assertEquals(baseline.originals.single().copy(sourceCount = 0), closed.originals.single())
                assertEquals(before.row, source.database.catalog().document(source.document.value))
                assertArrayEquals(payload, original.readBytes())
                assertFalse(File(root, "renamed.sqlite-wal").exists())
            }
        }
    }

    @Test fun candidateRefusesStaleRevisionBeforeNoOpAndPreservesOrdinaryInvalidAndMissingResults() = runBlocking<Unit> {
        withScratch { context, root ->
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = File(root, "source").also { check(it.mkdir()) }).use { source ->
                val baseline = RoomLibrarySavedCatalog(source.database).capture()
                val before = baseline.albums.single().row
                val stage = RoomLibraryCatalogStage(context)
                suspend fun refuse(name: String, document: DocumentId, revision: Long, title: String): DocumentMutationResult {
                    val file = File(root, "$name.sqlite")
                    val result = stage.stageRename(baseline, file, document, revision, title,
                        clock = { error("A refused rename must not take a modification timestamp") })
                    assertTrue(Files.notExists(file.toPath()))
                    return (result as RoomLibraryCatalogStage.CatalogEdit.Refused<DocumentMutationResult>).result
                }
                assertEquals(DocumentMutationResult.Conflict(before.documentRevision),
                    refuse("stale", source.document, before.documentRevision + 1, " ${before.title} "))
                assertEquals(DocumentMutationResult.Applied(before.documentRevision, emptyList(), null),
                    refuse("same", source.document, before.documentRevision, " ${before.title} "))
                val invalid = refuse("blank", source.document, before.documentRevision, "\u2003") as DocumentMutationResult.Rejected
                assertEquals("invalid_document_title", invalid.error.safeMessageKey)
                val missing = refuse("missing", DocumentId(id()), before.documentRevision, "New title") as DocumentMutationResult.Rejected
                assertEquals("document_unavailable", missing.error.safeMessageKey)
                assertEquals(before, source.database.catalog().document(source.document.value))
            }
        }
    }

    @Test fun refusedRenameRetainsByteIdenticalReplacementAndInPlaceMutation() = runBlocking<Unit> {
        withScratch { context, root ->
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = File(root, "source").also { check(it.mkdir()) }).use { source ->
                val baseline = RoomLibrarySavedCatalog(source.database).capture()
                val before = baseline.albums.single().row
                for (replaceInode in listOf(true, false)) {
                    val catalog = File(root, "refused-$replaceInode.sqlite")
                    lateinit var retained: ByteArray
                    val stage = RoomLibraryCatalogStage(context, requireRefusalCurrent = {
                        retained = catalog.readBytes()
                        if (replaceInode) {
                            val substitute = File(root, "replacement.sqlite").apply { writeBytes(retained) }
                            Files.move(substitute.toPath(), catalog.toPath(), REPLACE_EXISTING)
                        } else {
                            // Write different bytes of the same extent without replacing the reserved inode.
                            retained[100] = (retained[100].toInt() xor 1).toByte()
                            catalog.writeBytes(retained)
                        }
                    })
                    val failure = runCatching {
                        stage.stageRename(baseline, catalog, source.document, before.documentRevision, "\u2003")
                    }.exceptionOrNull()
                    assertTrue(failure is IOException)
                    assertArrayEquals(retained, catalog.readBytes())
                }
            }
        }
    }

    @Test fun definiteCapacityRefusalDiscardsOnlyTheClosedUnpublishedRenameCatalog() = runBlocking<Unit> {
        withScratch { context, root ->
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = File(root, "source").also { check(it.mkdir()) }).use { source ->
                val baseline = RoomLibrarySavedCatalog(source.database).capture()
                val before = baseline.albums.single().row
                val file = File(root, "capacity.sqlite")
                var measurements = 0
                val stage = RoomLibraryCatalogStage(context, measureRenameCapacity = {
                    assertTrue(file.isFile)
                    assertFalse(File(root, "capacity.sqlite-wal").exists())
                    measurements++
                    0
                })
                val refused = stage.stageRename(baseline, file, source.document, before.documentRevision, "Different title")
                    as RoomLibraryCatalogStage.CatalogEdit.Refused<DocumentMutationResult>
                assertEquals("selected_rename_no_space", (refused.result as DocumentMutationResult.Rejected).error.safeMessageKey)
                assertTrue(refused.retireEmptyAttempt)
                assertFalse(file.exists())
                assertEquals(1, measurements)
                assertEquals(before, source.database.catalog().document(source.document.value))
            }
        }
    }

    @Test fun staleActivationAndRecordedReadOnlySelectionRefuseBeforeProviderOrPublication() = runBlocking<Unit> {
        withScratch { context, root ->
            val startup = AndroidLibraryStartup(context)
            val initial = startup.requireDefaultActivation()
            val authority = checkNotNull(LocalLibrarySettingsBootstrap(root).openExisting())
            val default = checkNotNull(authority.read()).selection
            val grant = LibraryFolderGrantRecord(id(), "content://com.android.externalstorage.documents/tree/home%3ASyntheticRename", 1)
            val generation = LibraryGeneration(id(), id(), null, 8, ObjectId("a".repeat(64), 512))
            val current = LibraryActivation(generation.libraryId, initial.number + 1)
            authority.chooseFolder(default, Selection(Location.Folder(grant.grantId, generation.id),
                Identity(current.libraryId, current.number)), grant, generation) {}
            val before = authority.read()
            val scratch = File(root, "scratch").also { check(it.mkdir()) }
            val privateLeaves = checkNotNull(root.list()).toSet()
            LibraryProviderMutationWitness.start().use { witness ->
                suspend fun refused(activation: LibraryActivation, key: String) {
                    val failure = runCatching {
                        startup.advanceSelectedAlbumRename(scratch, activation, id(), DocumentId(id()), 1, "Renamed",
                            onPublicationStarted = { error("Refusal entered publication") },
                            onPointerVerified = { error("Refusal advanced the activation") })
                    }.exceptionOrNull() as RepositoryFailure
                    assertEquals(key, failure.error.safeMessageKey)
                }
                refused(initial, "library_activation_changed")
                refused(current, "library_reconnect_required")
                assertEquals(0, witness.readAttemptCount())
                assertEquals(listOf(0, 0, 0), witness.counts())
            }
            assertEquals(before, authority.read())
            assertEquals(privateLeaves, checkNotNull(root.list()).toSet())
        }
    }

    private suspend fun withScratch(block: suspend (Context, File) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(app.filesDir.toPath(), "selected-rename-").toFile().canonicalFile
        val isolated = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        try {
            block(isolated, root)
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Selected rename scratch was not retired" }
        }
    }

    private fun id(): String = UUID.randomUUID().toString()
}
