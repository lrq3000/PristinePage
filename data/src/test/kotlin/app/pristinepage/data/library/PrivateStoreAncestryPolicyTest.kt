package app.pristinepage.data.library

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Default source scope is rooted at the OS-owned app-private files directory.
 * Unlike a user-selected provider tree, an app cannot bind-mount or replace an
 * ancestor there, so this scope must not require `/proc/self/fdinfo` mount IDs.
 * Those IDs remain mandatory for every caller that walks a user/provider tree.
 *
 * This is a static policy check because the failing device path is the real
 * Android release process; the companion instrumentation test opens the private
 * scope on the target package.
 */
class PrivateStoreAncestryPolicyTest {
    private val sourceRoot = generateSequence(Path.of(System.getProperty("user.dir"))) { it.parent }
        .first { Files.isDirectory(it.resolve("src/main/kotlin/app/pristinepage/data/library")) }
        .resolve("src/main/kotlin/app/pristinepage/data/library")

    @Test
    fun defaultPrivateScopeDoesNotDependOnProcFdInfoMountIds() {
        val source = Files.readString(sourceRoot.resolve("AndroidDefaultSourceScope.kt"))
        assertTrue("The private Default anchor must use the mount-id-free observation", source.contains("observePrivate("))
        assertFalse("The private Default scope must not call the strict mount-id observation",
            source.contains("AndroidLibraryDescriptorAncestry.observe("))
        assertFalse("The private Default scope must not call the strict direct-child helper",
            source.contains("requireDirectChild("))
        assertFalse("The private Default scope must not call the strict named-directory helper",
            source.contains("requireNamedDirectory("))
        assertFalse("The private Default marker must not call the strict mount-aware file helper",
            source.contains("requireRegularFileOnMount("))
    }

    @Test
    fun externalAndSelectedAncestryStillRequiresMountIds() {
        val source = Files.readString(sourceRoot.resolve("AndroidLibraryDescriptorAncestry.kt"))
        assertTrue("The strict observation must still read the kernel mount ID", source.contains("mountId(descriptor)"))
        assertTrue("The strict file helper must remain", source.contains("fun requireRegularFileOnMount("))
        assertTrue("The strict direct-child helper must remain", source.contains("fun requireDirectChild("))
        assertTrue("The strict named-directory helper must remain", source.contains("fun requireNamedDirectory("))
    }
}
