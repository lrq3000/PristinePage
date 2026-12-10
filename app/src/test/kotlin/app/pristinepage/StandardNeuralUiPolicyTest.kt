package app.pristinepage

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the standard-build composition that the debug source set previously
 * hid. These are source-set and build-file policy checks, complementary to the
 * merged-manifest test and the actual release assembly; they do not execute a
 * model or claim provider quality.
 */
class StandardNeuralUiPolicyTest {
    private val root = Path.of(System.getProperty("pristinepage.policyResourceDir")).resolve("../../../../..").normalize()

    @Test
    fun theApprovedRuntimeAndProviderBridgesArePartOfTheStandardSourceSet() {
        val build = text("image-android/build.gradle.kts")
        assertTrue("The T-08 runtime must be a standard dependency", build.contains("implementation(\"com.microsoft.onnxruntime:onnxruntime-android:1.32.0\")"))
        assertFalse("The standard runtime must not be debug-only", build.contains("debugImplementation(\"com.microsoft.onnxruntime"))
        for (file in listOf("DocQuadCpuRuntime.kt", "GcdrNetAdapter.kt", "GcdrNetAppearanceCpu.kt")) {
            assertTrue("$file must be in the main source set", Files.isRegularFile(root.resolve("image-android/src/main/kotlin/app/pristinepage/image/provider/$file")))
            assertFalse("$file must not remain a debug copy", Files.exists(root.resolve("image-android/src/debug/kotlin/app/pristinepage/image/provider/$file")))
        }
        assertFalse("A release stub must not replace the real bridge",
            Files.exists(root.resolve("image-android/src/release/kotlin/app/pristinepage/image/provider/DocQuadCpuRuntime.kt")))
    }

    @Test
    fun theStandardApplicationSuppliesTheIlluminationRuntime() {
        val application = text("app/src/main/kotlin/app/pristinepage/PristinePageApplication.kt")
        assertTrue(
            "The standard Application must supply the real illumination runtime, including publication seeding",
            application.contains("GcdrNetAppearanceCpu.withBundledModels(") || application.contains("GcdrNetAppearanceCpu("),
        )
        assertFalse("The provider runtime must not be supplied by a debug-only Application", Files.exists(root.resolve("app/src/debug/kotlin/app/pristinepage/DebugPristinePageApplication.kt")))
    }

    @Test
    fun userFacingStandardCodeHasNoBuildTypeSwitch() {
        for (directory in listOf("app/src/main", "image-android/src/main")) {
            Files.walk(root.resolve(directory)).use { paths ->
                paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }.forEach { file ->
                    val source = Files.readString(file)
                    assertFalse("Build-type UI/provider switch in $file", source.contains("BuildConfig.DEBUG"))
                }
            }
        }
    }

    @Test
    fun qualificationOnlyHarnessesStayOutOfTheStandardSourceSet() {
        val debugOnly = listOf(
            "image-android/src/debug/kotlin/app/pristinepage/image/provider/GcdrNetQualificationCpu.kt",
            "app/src/debug/kotlin/app/pristinepage/testing/PrivateEditorFixtureProvider.kt",
            "app/src/debug/kotlin/app/pristinepage/testing/LibraryInterruptionPickerActivity.kt",
        )
        for (file in debugOnly) {
            assertTrue("$file must remain an explicit debug harness", Files.isRegularFile(root.resolve(file)))
            val mainPath = file.replace("/debug/", "/main/")
            assertFalse("$file must not be promoted to the standard source set", Files.exists(root.resolve(mainPath)))
        }
    }

    private fun text(relative: String): String = Files.readString(root.resolve(relative))
}
