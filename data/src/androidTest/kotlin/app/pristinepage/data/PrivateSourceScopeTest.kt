package app.pristinepage.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.data.library.AndroidDefaultSourceScope
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The release package is not debuggable. On the tested API 28 image its process
 * cannot read `/proc/self/fdinfo`; the app-private Default scope must still open
 * using device/inode identity, no-follow opens and direct-child checks, while
 * user/provider scope ancestry keeps the strict mount-ID requirement.
 */
@RunWith(AndroidJUnit4::class)
class PrivateSourceScopeTest {
    @Test
    fun appPrivateFilesDirectoryOpensAndPassesItsMarkerCheck() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val files = context.filesDir.canonicalFile.toPath()
        val physical = AndroidDefaultSourceScope(files)
        runBlocking {
            physical.scope.read { lease -> lease.requireCurrent() }
        }
    }
}
