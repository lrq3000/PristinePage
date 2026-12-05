package app.pristinepage

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.library.AndroidLibraryStartup
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Releases the real persisted grant for an admitted synthetic selection; the host checks cold UI and Files Reconnect. */
@RunWith(AndroidJUnit4::class)
class SelectedLibraryGrantLossTest {
    @Test fun releasesOnlyTheExactActiveSyntheticLibraryGrant() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val fixture = checkNotNull(args.getString("libraryFixtureFolder"))
        check(fixture.matches(Regex("PristinePage-tree-[0-9a-f]{12}")))
        val expected = checkNotNull(args.getString("librarySelectedPointerSha256"))
        check(expected.matches(Regex("[0-9a-f]{64}")))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        check(pointer.isFile && pointer.length() in 1..320)
        val original = pointer.readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        assertEquals(expected, digest)
        val startup = AndroidLibraryStartup(app)
        val before = startup.location(allowBootstrap = false)
        assertFalse(before.needsReconnect)
        assertTrue(before.selectedRecipeWritable)
        val allowed = LibraryIndependentRootGrants.spellings(fixture)
        val initial = LibraryIndependentRootGrants.inventory(app)
        // A writable active binding plus exactly one persisted grant proves which admitted tree backs it.
        val tree = allowed.single { initial[it.toString()] == (true to true) }
        assertEquals(mapOf(tree.toString() to (true to true)), initial)

        val modes = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        assertEquals(PackageManager.PERMISSION_GRANTED, app.checkUriPermission(document, Process.myPid(), Process.myUid(), modes))
        app.contentResolver.releasePersistableUriPermission(tree, modes)

        assertEquals(initial - tree.toString(), LibraryIndependentRootGrants.inventory(app))
        for (mode in listOf(Intent.FLAG_GRANT_READ_URI_PERMISSION, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) {
            assertEquals(PackageManager.PERMISSION_DENIED, app.checkUriPermission(document, Process.myPid(), Process.myUid(), mode))
        }
        val unavailable = startup.location(allowBootstrap = false)
        assertEquals(before.activation, unavailable.activation)
        assertEquals(before.folderLabel, unavailable.folderLabel)
        assertTrue(unavailable.needsReconnect)
        assertArrayEquals(original, pointer.readBytes())
    }
}
