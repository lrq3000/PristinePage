package app.pristinepage.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.withNewEmptyLibraryCatalog
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomEmptyLibraryStageTest {
    @Test fun aValidCatalogAlreadyPresentCannotBecomeTheEmptyWriterStage() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scratch = Files.createTempDirectory(context.filesDir.canonicalFile.toPath(), "empty-library-catalog-").toFile()
        try {
            val occupied = scratch.toPath().resolve("catalog.sqlite")
            val writer = RoomLibraryCatalogStage(context)
            val empty = RoomLibrarySavedCatalog.Snapshot(emptyList(), emptyList(), emptyList(), emptyList())
            writer.write(empty, occupied.toFile())
            val before = Files.readAllBytes(occupied)
            var admitted = false
            try {
                withNewEmptyLibraryCatalog(occupied) { _, requireOwned ->
                    admitted = true
                    writer.writeOwned(empty, occupied.toFile(), requireOwned)
                }
                fail("A pre-existing catalog was admitted to the empty-library writer")
            } catch (_: IOException) { /* The exclusive creation boundary refused the occupied leaf. */ }
            assertFalse(admitted)
            assertArrayEquals(before, Files.readAllBytes(occupied))
        } finally { check(scratch.deleteRecursively() && !scratch.exists()) }
    }
}
