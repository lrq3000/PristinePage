package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import java.io.IOException
import java.nio.file.Path
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DefaultCutoverCheckpointTest {
    @get:Rule val scratch = TemporaryFolder.builder().assureDeletion().build()

    @Test fun finalRefusalBeforeOrdinaryPointerReplacementKeepsTheGrantProvisional() = refusesBeforeHandoff(null)

    @Test fun finalRefusalBeforeMovePointerReplacementKeepsTheGrantProvisional() = refusesBeforeHandoff { it.toRealPath() }

    private fun refusesBeforeHandoff(stageIdentity: ((Path) -> Any)?) {
        fun id(value: Long) = UUID(0, value).toString()
        val root = scratch.newFolder().canonicalFile
        val authority = LocalSelectedLibraryAuthority(root, DirectorySync { true })
        val initial = Selection(Location.Default, Identity(id(1), 1))
        val grant = LibraryFolderGrantRecord(id(2), "content://com.android.externalstorage.documents/tree/primary%3AMove", 3)
        val generation = LibraryGeneration(id(1), id(3), null, 8, ObjectId("a".repeat(64), 512))
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(id(1), 2))
        assertTrue(authority.initializeDefault(initial))
        val originalPointer = root.resolve("active-library").readBytes()
        val refusal = IOException("The final cutover checkpoint refused")
        var handoffs = 0
        val thrown = assertThrows(IOException::class.java) {
            authority.chooseFolder(initial, next, grant, generation, beforePointerReplace = { handoffs++ }, stageIdentity = stageIdentity) {
                if (root.list().orEmpty().any { it.startsWith(".active-library-") && it.endsWith(".pending") }) throw refusal
            }
        }
        assertSame(refusal, thrown)
        assertEquals(0, handoffs)
        assertArrayEquals(originalPointer, root.resolve("active-library").readBytes())
        assertEquals(initial, authority.read()?.selection)
    }
}
