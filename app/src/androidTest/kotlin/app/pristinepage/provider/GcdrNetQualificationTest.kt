package app.pristinepage.provider

import android.Manifest
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.image.provider.GcdrNetQualificationCpu
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Private CPU-only qualification of the two Sdcb GCDRNet graphs.
 *
 * This witness is not a provider, an editor action or a UI promise. It imports
 * the exact pinned graphs from a host-pushed private staging path through the
 * production ModelAssetStore, runs the publisher's composed pipeline on five
 * deterministic synthetic shadow/illumination pages, checks finite ranges,
 * repeatability and the merged manifest/runtime boundary, and writes raw outputs
 * for the host-side cross-runtime comparison. Model bytes never enter either APK.
 */
@RunWith(AndroidJUnit4::class)
class GcdrNetQualificationTest {
    private data class Fixture(val kind: String, val width: Int, val height: Int, val sha256: String)

    @Test
    fun composeFiveSyntheticShadowPagesOnCpu() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Requires the private host-staged graphs on a claimed guest", arguments.containsKey("gcdrnetFixture"))
        val id = arguments.getString("gcdrnetFixture")
        check(id != null && id.matches(Regex("[0-9a-f]{32}"))) { "Fixture token is not 32 lowercase hex characters" }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val fixtures = "/data/local/tmp/gcdrnet-$id"
        val storeRoot = app.noBackupFilesDir.toPath().resolve("gcdrnet-qualification-$id")
        // Synthetic outputs go to app-specific external storage so the host can
        // pull them without run-as; the graph bytes themselves stay in the private
        // no-backup ModelAssetStore above.
        val outputRoot = File(checkNotNull(app.getExternalFilesDir(null)), "gcdrnet-$id").apply {
            check(isDirectory || mkdirs())
        }
        verifyBoundary(app)

        val runtime = GcdrNetQualificationCpu(storeRoot)
        try {
            runtime.installGc { shellStream(instrumentation, "$fixtures/gcdrnet_gcnet_sim.onnx") }
            runtime.installDr { shellStream(instrumentation, "$fixtures/gcdrnet_drnet_sim.onnx") }
            assertTrue("The two exact graphs are not verified in private storage", runtime.installed())

            val pages = listOf(
                Fixture("soft-vertical", 97, 131, "0da51a9d9b5b5277341c5d454e11e4baef76bcdbcdfccd5eb7a29a083a9ee905"),
                Fixture("hard-edge", 160, 96, "e6118020c00c3088915b1948cb0db5513d1ea2f7e5396059c02af216061e7131"),
                Fixture("diagonal", 129, 97, "95d9a8b389f2b91e77d0f45a7b0f02b66faeda7e57d60b0ba4f7bbe9778ec687"),
                Fixture("spot", 111, 151, "6fb8386133e53e42fd00d524fd026aadbd37d1265ecf4cb1ca7c2540c51e5295"),
                Fixture("control", 128, 128, "73ee9be5f7e6d86dcdcf197873d4e5cdd04068e638c10c19405db20daf53d732"),
            )
            val memoryBefore = memory()
            for (page in pages) {
                val rgb = GcdrNetSyntheticPage.rgb(page.width, page.height, page.kind)
                assertEquals("Host/Android synthetic fixture differs for ${page.kind}", page.sha256, sha256(rgb))
                val first = runtime.compose(rgb, page.width, page.height)
                val warm = runtime.compose(rgb, page.width, page.height)
                assertTrue("${page.kind}: output extent", first.output.size == page.width * page.height * 3)
                assertTrue("${page.kind}: nonfinite shadow", first.shadow.all { it.isFinite() })
                assertTrue("${page.kind}: nonfinite restored", first.restored.all { it.isFinite() })
                assertTrue("${page.kind}: shadow outside [0,1]", first.shadow.min() >= 0f && first.shadow.max() <= 1f)
                assertTrue("${page.kind}: restored outside [0,1]", first.restored.min() >= 0f && first.restored.max() <= 1f)
                assertTrue("${page.kind}: repeat is not byte-identical", first.output.contentEquals(warm.output))
                val changed = first.output.indices.count { first.output[it] != rgb[it] }
                assertTrue("${page.kind}: model did not change the page", changed > rgb.size / 20)
                val record = JSONObject()
                    .put("fixture", page.kind)
                    .put("width", page.width)
                    .put("height", page.height)
                    .put("padTop", first.padTop)
                    .put("padLeft", first.padLeft)
                    .put("paddedWidth", first.paddedWidth)
                    .put("paddedHeight", first.paddedHeight)
                    .put("inputSha256", page.sha256)
                    .put("outputSha256", sha256(first.output))
                    .put("gcMillis", first.gcMillis)
                    .put("drMillis", first.drMillis)
                    .put("totalMillis", first.totalMillis)
                    .put("warmTotalMillis", warm.totalMillis)
                    .put("coldLoadMillis", runtime.coldLoadMillis)
                    .put("shadowMin", first.shadow.min())
                    .put("shadowMax", first.shadow.max())
                    .put("restoredMin", first.restored.min())
                    .put("restoredMax", first.restored.max())
                    .put("changedBytes", changed)
                    .put("memoryBefore", memoryBefore)
                    .put("memoryAfter", memory())
                write(outputRoot, page.kind, first)
                File(outputRoot, "${page.kind}.json").writeText(record.toString())
                Log.i("GcdrNetWitness", record.toString())
            }
        } finally {
            runtime.close()
        }
    }

    private fun verifyBoundary(app: android.content.Context) {
        val packageInfo = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS,
        )
        val forbidden = setOf(Manifest.permission.INTERNET, Manifest.permission.ACCESS_NETWORK_STATE)
        assertTrue(
            "A network permission reached the merged app manifest",
            packageInfo.requestedPermissions.orEmpty().none { it in forbidden },
        )
        assertTrue(
            "The ORT telemetry initializer reached the merged app manifest",
            packageInfo.providers.orEmpty().none { it.name == "ai.onnxruntime.TelemetryInitializer" },
        )
        for (apk in listOf(app.applicationInfo.sourceDir, InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir)) {
            ZipFile(apk).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toList()
                assertFalse("A model or graph was bundled in $apk", names.any { it.endsWith(".onnx", true) || it.contains("gcdrnet", true) })
            }
        }
        val runtime = app.packageManager.getPackageInfo(app.packageName, 0)
        val application = checkNotNull(runtime.applicationInfo) { "Merged package has no application info" }
        assertTrue(
            "The merged app is not debuggable",
            (application.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        )
    }

    private fun shellStream(instrumentation: android.app.Instrumentation, path: String): InputStream {
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cat $path")
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
    }

    private fun write(root: File, kind: String, result: GcdrNetQualificationCpu.PageResult) {
        File(root, "$kind.rgb").writeBytes(GcdrNetSyntheticPage.rgb(result.paddedWidth - result.padLeft, result.paddedHeight - result.padTop, kind))
        File(root, "$kind.output.rgb").writeBytes(result.output)
        writeFloats(File(root, "$kind.gc-input.f32le"), result.gcInput)
        writeFloats(File(root, "$kind.shadow.f32le"), result.shadow)
        writeFloats(File(root, "$kind.corrected.f32le"), result.corrected)
        writeFloats(File(root, "$kind.dr-input.f32le"), result.drInput)
        writeFloats(File(root, "$kind.restored.f32le"), result.restored)
    }

    private fun writeFloats(file: File, values: FloatArray) {
        val buffer = java.nio.ByteBuffer.allocate(values.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buffer.asFloatBuffer().put(values)
        file.writeBytes(buffer.array())
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun memory(): String =
        File("/proc/self/status").useLines { lines ->
            lines.filter { it.startsWith("VmHWM:") || it.startsWith("VmRSS:") }.joinToString(";")
        }
}
