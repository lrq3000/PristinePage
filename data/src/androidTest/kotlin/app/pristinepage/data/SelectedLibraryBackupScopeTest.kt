package app.pristinepage.data

import android.content.Context
import android.content.ContextWrapper
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryTreeRead
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryFolderExportRequest
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryObjectTransfer.Requirement
import app.pristinepage.data.library.LibraryProviderMutationWitness
import app.pristinepage.data.library.RoomLibraryExportInput
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.RepositoryFailure
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedLibraryBackupScopeTest {
    @Test fun aSelectedBackupWithoutAnExactRecordedFolderNeverEntersTheWriter() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.toPath(), "selected-backup-authority-").toFile().canonicalFile
        try {
            val isolated = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = root
            }
            val startup = AndroidLibraryStartup(isolated)
            val scratch = File(root, "scratch").also { check(it.mkdir()) }
            val target = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "home:PristinePage-synthetic-target")
            val operation = "10000000-0000-4000-8000-000000000033"
            val invented = LibraryActivation("10000000-0000-4000-8000-000000000031", 2)
            LibraryProviderMutationWitness.start().use { witness ->
                suspend fun refused(activation: LibraryActivation) {
                    val privateLeaves = checkNotNull(root.list()).toSet()
                    val failure = runCatching {
                        startup.exportSelectedBackup(scratch, LibraryFolderExportRequest.bindLiveFilesResult(operation, activation, target, 3))
                    }.exceptionOrNull()
                    assertTrue(failure is RepositoryFailure && failure.error.safeMessageKey == "library_folder_not_selected")
                    assertEquals(privateLeaves, checkNotNull(root.list()).toSet())
                }
                refused(invented)
                refused(startup.requireDefaultActivation())
                assertEquals(0, witness.readAttemptCount())
                assertEquals(listOf(0, 0, 0), witness.counts())
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Selected backup authority scratch was not retired" }
        }
    }

    @Test fun theSelectedBackupStagesSavedRowsAndRefusesAnUnrelatedOriginalInventory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(context.filesDir.toPath(), "selected-backup-stage-").toFile()
        try {
            RoomSourceIngestIntegrationTest.Fixture(ownedRoot = File(root, "source").also { check(it.mkdir()) }).use { fixture ->
                fixture.store.ingest(fixture.reference, fixture.reserve().single()) as IngestResult.Committed
                val snapshot = RoomLibrarySavedCatalog(fixture.database).capture()
                val blob = snapshot.originals.single()
                val id = ObjectId(blob.byteSha256, blob.byteCount)
                val original = fixture.files.finalFile(blob.sourceBlobId)
                val before = original.readBytes()
                val closed = File(root, "catalog.sqlite")
                val input = RoomLibraryExportInput.prepareSelected(context, snapshot, closed, checkpoint = {})
                input.verifyCatalog(closed)
                assertTrue(input.requirements.all { it.openIncoming == null })
                fun unopened(id: ObjectId) = Requirement(id) { error("Inventory admission must not open an original") }
                input.requireOriginalInventory(listOf(unopened(id)))
                for (wrong in listOf(emptyList(), listOf(unopened(id.copy(byteCount = id.byteCount + 1))))) {
                    assertTrue(runCatching { input.requireOriginalInventory(wrong) }.exceptionOrNull() is IOException)
                }
                assertTrue(before.contentEquals(original.readBytes()))
            }
        } finally {
            check(root.deleteRecursively() && !root.exists()) { "Selected staged backup scratch was not retired" }
        }
    }

    @Test fun aSelectedBackupRejectsCanonicalAliasesAndNestedDestinationsBeforeEnteringTheProvider() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val reader = AndroidLibraryTreeRead(context, context.filesDir)
        fun tree(id: String) = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
        val generation = LibraryGeneration("10000000-0000-4000-8000-000000000011", "10000000-0000-4000-8000-000000000012",
            null, 8, ObjectId("a".repeat(64), 512))
        val source = tree("home:PristinePage-synthetic-source")
        var entered = false
        LibraryProviderMutationWitness.start().use { witness ->
            for (destination in listOf("primary:Documents/PristinePage-synthetic-source", "home:PristinePage-synthetic-source/child")) {
                val failure = runCatching {
                    reader.useSelectedBackupSource(source, generation, tree(destination), requireAuthority = {}) { _, _, _ ->
                        entered = true
                        error("An overlapping destination cannot supply a publication")
                    }
                }.exceptionOrNull()
                assertTrue(failure is IOException && failure.message.orEmpty().contains("common-ancestry hint"))
            }
            assertFalse(entered)
            assertEquals(0, witness.readAttemptCount())
            assertEquals(listOf(0, 0, 0), witness.counts())
        }
    }
}
