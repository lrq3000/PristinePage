package app.pristinepage.data

import app.pristinepage.data.library.requireDefaultMoveDatabasePath
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DefaultMoveDatabasePathTest {
    @get:Rule val temp: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
    private val root get() = temp.root.toPath().toRealPath()

    @Test fun frameworkUserDirectoryAliasResolvesToTheExactOwnedDatabase() {
        val app = Files.createDirectories(root.resolve("data/app"))
        val files = Files.createDirectory(app.resolve("files"))
        val db = Files.createFile(Files.createDirectory(app.resolve("databases")).resolve("pristinepage.db"))
        val users = Files.createDirectory(root.resolve("user"))
        withLink(users.resolve("0"), app.parent) { userZero ->
            val reported = userZero.resolve("app/databases/pristinepage.db")
            assertEquals(db, requireDefaultMoveDatabasePath(reported, files))
            assertEquals(db, requireDefaultMoveDatabasePath(db, files))
        }
    }

    @Test fun matchingDatabaseNameInAnotherPrivateRootDoesNotQualify() {
        val files = Files.createDirectories(root.resolve("app/files"))
        val foreign = Files.createFile(Files.createDirectories(root.resolve("other/databases")).resolve("pristinepage.db"))
        assertThrows(IOException::class.java) { requireDefaultMoveDatabasePath(foreign, files) }
    }

    @Test fun aLinkAtTheAppDirectoryItselfDoesNotQualifyEvenIfItResolvesToTheSameRoot() {
        val files = Files.createDirectories(root.resolve("data/app/files"))
        Files.createFile(Files.createDirectory(files.parent.resolve("databases")).resolve("pristinepage.db"))
        val impersonatingParent = Files.createDirectory(root.resolve("other"))
        withLink(impersonatingParent.resolve("app"), files.parent) { linkedApp ->
            val db = linkedApp.resolve("databases/pristinepage.db")
            assertThrows(IOException::class.java) { requireDefaultMoveDatabasePath(db, files) }
        }
    }

    @Test fun linksAtTheDatabaseDirectoryAndLeafDoNotQualifyEvenInsideTheApp() {
        val app = Files.createDirectory(root.resolve("app"))
        val files = Files.createDirectory(app.resolve("files"))
        val other = Files.createDirectory(app.resolve("other"))
        val substitute = Files.createFile(other.resolve("pristinepage.db"))
        val directory = app.resolve("databases")
        withLink(directory, other) {
            assertThrows(IOException::class.java) { requireDefaultMoveDatabasePath(directory.resolve("pristinepage.db"), files) }
        }
        Files.createDirectory(directory)
        withLink(directory.resolve("pristinepage.db"), substitute) { database ->
            assertThrows(IOException::class.java) { requireDefaultMoveDatabasePath(database, files) }
        }
    }

    @Test fun missingOrNonregularDatabaseIsNotAdmitted() {
        val files = Files.createDirectories(root.resolve("app/files"))
        val db = Files.createDirectories(root.resolve("app/databases")).resolve("pristinepage.db")
        assertThrows(IOException::class.java) { requireDefaultMoveDatabasePath(db, files) }
        Files.createDirectory(db)
        assertThrows(IOException::class.java) { requireDefaultMoveDatabasePath(db, files) }
    }

    private fun withLink(link: Path, target: Path, check: (Path) -> Unit) {
        try {
            Files.createSymbolicLink(link, target)
        } catch (unsupported: UnsupportedOperationException) {
            assumeNoException(unsupported)
        } catch (unprivileged: IOException) {
            assumeNoException(unprivileged)
        }
        try { check(link) }
        finally { Files.delete(link) }
    }
}
