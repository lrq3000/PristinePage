package app.pristinepage.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryPortableCatalogProjection
import app.pristinepage.data.library.RoomLibraryCatalogReader
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.RoomSelectedAtelierAcquisitionStage
import app.pristinepage.data.library.SelectedAtelierAcquisitionPlan.Target
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceBlobId
import app.pristinepage.data.model.TransactionId
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomSelectedAtelierAcquisitionStageTest {
    @Test fun independentlyReopensTheClosedAppendWithoutWritingEitherInput() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.canonicalFile.toPath(), "selected-atelier-stage-").toFile()
        try {
            val selected = seed(root, "selected", byteArrayOf(1, 2, 3), "Cover.png")
            val draft = seed(root, "draft", byteArrayOf(4, 5, 6), "cover.png")
            val reader = RoomLibraryCatalogReader(context, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
            fun read(file: File) = reader.read(file) { LibraryPortableCatalogProjection(it, verifyDerivedOcr = true) {}.snapshot() }
            val predecessor = read(selected.catalog)
            val isolatedDraft = read(draft.catalog)
            val earlierCatalogs = listOf(selected.catalog, draft.catalog).map { fingerprintClosedLibraryCatalog(it) {} }
            val originalBytes = listOf(selected.original.readBytes().toList(), draft.original.readBytes().toList())
            val files = File(root, "candidate").also { check(it.mkdir()) }
            val target = Target(selected.document, predecessor.albums.single().row.documentRevision)
            val stage = RoomSelectedAtelierAcquisitionStage(context)
            val operation = TransactionId(UUID.randomUUID().toString())
            val file = File(files, "catalog.sqlite")
            val proof = stage.stage(operation, predecessor, isolatedDraft, target, file, requireCurrent = {},
                openSelectedOriginal = { id -> if (id == selected.objectId) selected.original.inputStream() else null },
                openDraftOriginal = { id -> if (id == draft.blobId) draft.original.inputStream() else null },
            )
            assertEquals(listOf("catalog.sqlite"), files.list()?.toList())
            assertEquals(fingerprintClosedLibraryCatalog(file) {}, proof.catalog)
            assertEquals(reader.schemaVersion, proof.schema)
            assertEquals(mapOf(draft.objectId to draft.blobId), proof.missingOriginals)
            val actual = read(file)
            val album = actual.albums.single()
            assertEquals(selected.document.value, album.row.documentId)
            assertEquals(predecessor.albums.single().row.title, album.row.title)
            assertEquals(target.expectedRevision + 1, album.row.documentRevision)
            assertEquals(listOf("Cover.png", "cover (2).png"), album.pages.map { it.filename })
            assertEquals(predecessor.albums.single().pages.single().row, album.pages.first().row)
            assertEquals(proof.addedPages.single().value, album.pages.last().row.pageId)
            assertEquals(isolatedDraft.albums.single().pages.single().row.sourceId, album.pages.last().row.sourceId)
            assertEquals(listOf(selected.objectId, draft.objectId).toSet(),
                actual.originals.map { ObjectId(it.byteSha256, it.byteCount) }.toSet())
            assertEquals(earlierCatalogs, listOf(selected.catalog, draft.catalog).map { fingerprintClosedLibraryCatalog(it) {} })
            assertEquals(originalBytes, listOf(selected.original.readBytes().toList(), draft.original.readBytes().toList()))

            val refusedFile = File(files, "stale.sqlite")
            val failure = runCatching {
                stage.stage(operation, predecessor, isolatedDraft, target.copy(expectedRevision = target.expectedRevision + 1),
                    refusedFile, requireCurrent = {}, openSelectedOriginal = { error("stale request reached byte verification") },
                    openDraftOriginal = { error("stale request reached byte verification") })
            }.exceptionOrNull()
            assertEquals(OperationErrorCode.REVISION_CONFLICT, (failure as RepositoryFailure).error.code)
            assertFalse(refusedFile.exists())

            val late = File(files, "late.sqlite")
            var closedChecks = 0
            val revoked = runCatching {
                stage.stage(operation, predecessor, isolatedDraft, target, late, requireCurrent = {
                    if (late.isFile && ++closedChecks == 2) {
                        throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT, false, "fixture_expired", null))
                    }
                }, openSelectedOriginal = { null }, openDraftOriginal = { draft.original.inputStream() })
            }.exceptionOrNull()
            assertEquals("fixture_expired", (revoked as RepositoryFailure).error.safeMessageKey)
            assertEquals(2, read(late).albums.single().pages.size)
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Selected Atelier stage fixture scratch was not retired" }
        }
    }

    private data class ClosedInput(
        val document: DocumentId, val catalog: File, val original: File, val blobId: SourceBlobId, val objectId: ObjectId,
    )

    private suspend fun seed(root: File, directory: String, bytes: ByteArray, filename: String): ClosedInput {
        val context = InstrumentationRegistry.getInstrumentation().context
        val owned = File(root, directory).also { check(it.mkdir()) }
        return RoomSourceIngestIntegrationTest.Fixture(bytes = bytes, ownedRoot = owned).use { fixture ->
            fixture.sourceDisplayName = filename
            assertTrue(fixture.store.ingest(fixture.reference, fixture.reserve().single()) is IngestResult.Committed)
            val snapshot = RoomLibrarySavedCatalog(fixture.database).capture()
            val blob = snapshot.originals.single()
            val catalog = File(owned, "closed.sqlite")
            RoomLibraryCatalogStage(context).write(snapshot, catalog)
            ClosedInput(fixture.document, catalog, fixture.files.finalFile(blob.sourceBlobId),
                SourceBlobId(blob.sourceBlobId), ObjectId(blob.byteSha256, blob.byteCount))
        }
    }
}
