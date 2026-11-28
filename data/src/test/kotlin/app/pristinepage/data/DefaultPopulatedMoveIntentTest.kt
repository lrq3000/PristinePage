package app.pristinepage.data

import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.DefaultPopulatedMoveIntent
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMergeIntent
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class DefaultPopulatedMoveIntentTest {
    private val issuer = Selected.Default(Selection(Location.Default, Identity(id(1), 3)))
    private val extent = ObjectId("a".repeat(64), 512)
    private val source = LibraryGeneration(id(1), id(2), null, 8, extent)
    private val prior = LibraryGeneration(id(3), id(4), null, 8, extent)
    private val child = prior.copy(id = id(5), predecessorId = prior.id)
    private val target = LibraryFolderGrantRecord(id(6), "content://com.android.externalstorage.documents/tree/home%3ADestination", 3)
    private val merge = LibraryMergeIntent("b".repeat(64), "c".repeat(64), prior, source, child)

    @Test fun expectedChildBelongsToTheDestinationLibraryAndRequiresTheExactIssuingActivation() {
        val intent = DefaultPopulatedMoveIntent(issuer, target, merge, 19)
        assertEquals(prior.libraryId, intent.adopted.selection.identity.libraryId)
        assertEquals(4L, intent.adopted.selection.identity.activation)
        assertEquals(target, intent.adopted.grant)
        assertEquals(child, intent.adopted.expectedGeneration)
        assertTrue(intent.canAdoptFrom(issuer, 19))
        assertFalse(intent.canAdoptFrom(issuer.copy(selection = issuer.selection.copy(identity = Identity(id(1), 2))), 19))
        assertFalse(intent.canAdoptFrom(issuer, null))
        assertFalse(intent.canAdoptFrom(issuer, 20))
        assertFalse(intent.canAdoptFrom(intent.adopted, 19))
    }

    @Test fun exactCompletionBindsPrivateProjectionDestinationPredecessorAndBoot() {
        val intent = DefaultPopulatedMoveIntent(issuer, target, merge, 19)
        assertEquals(intent, DefaultPopulatedMoveIntent.read(intent.encode().inputStream()))
        intent.requireCompletion(intent.completion().inputStream())
        val changed = listOf(
            intent.copy(merge = merge.copy(incoming = source.copy(catalog = extent.copy(sha256 = "d".repeat(64))))),
            intent.copy(merge = merge.copy(destination = prior.copy(catalog = extent.copy(sha256 = "d".repeat(64))))),
            intent.copy(merge = merge.copy(destinationRootKey = "d".repeat(64))),
            intent.copy(boot = 20),
        )
        changed.forEach { assertThrows(IOException::class.java) { it.requireCompletion(intent.completion().inputStream()) } }
        assertThrows(IOException::class.java) { DefaultPopulatedMoveIntent.read(intent.completion().inputStream()) }
        assertThrows(IOException::class.java) { DefaultPopulatedMoveIntent.read(merge.encode().inputStream()) }
        assertThrows(IOException::class.java) { DefaultPopulatedMoveIntent.read((intent.encode() + 10.toByte()).inputStream()) }
    }

    @Test fun neverTreatsAPortableSourceOrReadOnlyTargetAsAnIssuingDefault() {
        assertThrows(IllegalArgumentException::class.java) {
            DefaultPopulatedMoveIntent(issuer, target.copy(returnedModes = 1), merge, 19)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DefaultPopulatedMoveIntent(issuer, target, merge.copy(incoming = source.copy(libraryId = prior.libraryId)), 19)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DefaultPopulatedMoveIntent(issuer, target, merge.copy(incoming = source.copy(predecessorId = id(7))), 19)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DefaultPopulatedMoveIntent(issuer, target, merge.copy(issuingImport = LibraryMergeIntent.SelectedImport(3, "a".repeat(64))), 19)
        }
    }

    private fun id(n: Int) = "12300000-0000-4000-8000-${n.toString().padStart(12, '0')}"
}
