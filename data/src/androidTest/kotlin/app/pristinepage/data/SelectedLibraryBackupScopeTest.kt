package app.pristinepage.data

import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.library.AndroidLibraryDescriptorAncestry
import app.pristinepage.data.library.AndroidLibraryTreeRead
import app.pristinepage.data.library.AndroidLibraryWritableFolder
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryProviderMutationWitness
import app.pristinepage.data.library.LibraryRootSeparation
import app.pristinepage.data.library.SelectedBackupOriginals
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedLibraryBackupScopeTest {
    @Test fun aSelectedBackupRejectsCanonicalAliasesAndNestedDestinationsBeforeEnteringTheProvider() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().context
        val reader = AndroidLibraryTreeRead(context, context.filesDir)
        fun tree(id: String) = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
        val generation = LibraryGeneration("10000000-0000-4000-8000-000000000011", "10000000-0000-4000-8000-000000000012",
            null, 8, ObjectId("a".repeat(64), 512))
        val source = AndroidLibraryTreeRead.PairInput(tree("home:PristinePage-synthetic-source"), generation,
            AndroidLibraryDescriptorAncestry.Observation(1, LibraryRootSeparation.Identity(1, 1)))
        val originals = SelectedBackupOriginals.admit(emptyList(), 0) {}
        var entered = false
        LibraryProviderMutationWitness.start().use { witness ->
            for (destination in listOf("primary:Documents/PristinePage-synthetic-source", "home:PristinePage-synthetic-source/child")) {
                val failure = runCatching {
                    reader.publishSelectedBackupDestination(source, originals, tree(destination),
                        AndroidLibraryWritableFolder.Access.LIVE_FILES_RESULT, requireAuthority = {}) {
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
