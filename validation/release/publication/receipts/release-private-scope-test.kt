package app.pristinepage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Release-process counterpart of `data/src/androidTest/.../PrivateSourceScopeTest.kt`.
 * The data module's instrumentation APK targets its own debuggable test application, so
 * its scope test cannot observe the non-debuggable release process. This copy is compiled
 * only for the `-PpristinepageReleaseProof=true` androidTest build and runs inside the
 * installed `app.pristinepage` release process. Opening the private library constructs
 * `AndroidDefaultSourceScope(filesDir)` and performs the private marker check; a failure
 * is the same `private_store_open_failed` path that blocked the release journey.
 */
@RunWith(AndroidJUnit4::class)
class PrivateSourceScopeTest {
    @Test
    fun appPrivateFilesDirectoryOpensInTheReleaseProcess() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PristinePageApplication
        val imports = app.services.imports()
        try {
            check(imports.activation.number > 0)
            check(imports.activation.libraryId.isNotEmpty())
        } finally {
            imports.close()
        }
    }
}
