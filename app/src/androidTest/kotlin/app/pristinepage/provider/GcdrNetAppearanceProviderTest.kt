package app.pristinepage.provider

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.PristinePageApplication
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Actual debug-app provider composition on a private synthetic page set.
 *
 * The host runner stages the eight authored PNGs and the exact GC graph in
 * /data/local/tmp. This test installs the graph through the real app-owned
 * appearance runtime, runs Light and Medium, checks determinism and captures
 * per-run wall time and process memory. It does not exercise the picker UI,
 * recipe save or export; those are separate boundaries.
 */
@RunWith(AndroidJUnit4::class)
class GcdrNetAppearanceProviderTest {
    @Test fun protectedGcRunsTheEightAuthoredPagesAtLightAndMedium() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val id = arguments.getString("gcdrnetFixture")
        assertNotNull("Missing gcdrnetFixture argument", id)
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val runtime = app.services.providerAppearanceRuntime()
        assertNotNull("Appearance runtime is unavailable", runtime)
        val active = checkNotNull(runtime)
        val modelPath = "/data/local/tmp/gcdrnet-$id/gcdrnet_gcnet_sim.onnx"
        active.importModel({}) { shellStream(instrumentation, modelPath) }
        assertEquals(ProviderAppearanceRuntime.Availability.READY, active.availability())

        val sourceNames = listOf(
            "white-faint-pencil", "cream-dark-ink", "colored-content", "shadowed-color",
            "shadow-gradient", "low-contrast-text", "large-soft-shadow", "large-page-shadow",
        )
        assertEquals(8, sourceNames.size)
        val output = File(checkNotNull(app.getExternalFilesDir(null)), "gcdrnet-appearance-$id").apply { check(isDirectory || mkdirs()) }
        val record = StringBuilder()
        val memoryRecord = StringBuilder()
        val baseline = memorySample()
        var worstRss = 0L
        var worstCharge = 0L
        var worstPssDelta = 0L
        var worstNativeDelta = 0L
        for (name in sourceNames) {
            val sourcePath = "/data/local/tmp/gcdrnet-$id/pages/$name-source.png"
            val bitmap = shellStream(instrumentation, sourcePath).use { BitmapFactory.decodeStream(it) }
                ?: error("Cannot decode $name")
            val image = bitmap.toRgb()
            bitmap.recycle()
            try {
                for (strength in listOf(GcdrNetGc.LIGHT, GcdrNetGc.MEDIUM)) {
                    val recipe = AppearanceRecipe.ProviderAppearanceV1(
                        GcdrNetGc.PROVIDER_ID, GcdrNetGc.CONTRACT_VERSION, GcdrNetGc.ASSET_SHA256,
                        GcdrNetGc.VARIANT_ID, GcdrNetGc.PROFILE_SHA256, strength,
                    )
                    val started = System.nanoTime()
                    val first = active.render(image, recipe, null) {}
                    val millis = (System.nanoTime() - started) / 1_000_000
                    val firstBytes = first.toPackedByteArray()
                    first.close()
                    val second = active.render(image, recipe, null) {}
                    val secondBytes = second.toPackedByteArray()
                    second.close()
                    assertEquals("Provider output is not deterministic for $name at $strength",
                        digest(firstBytes), digest(secondBytes))
                    assertEquals(image.width * image.height * 3, firstBytes.size)
                    assertTrue("Provider output contains no variance", firstBytes.any { it != firstBytes[0] })
                    val result = File(output, "$name-s$strength.png")
                    val resultBitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
                    try {
                        val pixels = IntArray(image.width * image.height)
                        for (y in 0 until image.height) for (x in 0 until image.width) {
                            val i = (y * image.width + x) * 3
                            pixels[y * image.width + x] = (0xff shl 24) or
                                ((firstBytes[i].toInt() and 255) shl 16) or
                                ((firstBytes[i + 1].toInt() and 255) shl 8) or
                                (firstBytes[i + 2].toInt() and 255)
                        }
                        resultBitmap.setPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                        result.outputStream().use { resultBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    } finally {
                        resultBitmap.recycle()
                    }
                    val memory = Debug.MemoryInfo()
                    Debug.getMemoryInfo(memory)
                    val rss = memory.totalPss * 1024L
                    val sample = memorySample()
                    val charge = GcdrNetGc.workspaceBytes(image.width, image.height)
                    val reserve = charge - GcdrNetGc.BYTES_PER_PIXEL * image.width.toLong() * image.height
                    val pssDelta = maxOf(0L, sample.pssBytes - baseline.pssBytes)
                    val nativeDelta = sample.nativeHeapBytes - baseline.nativeHeapBytes
                    val javaDelta = sample.javaHeapBytes - baseline.javaHeapBytes
                    worstRss = maxOf(worstRss, rss)
                    worstCharge = maxOf(worstCharge, charge)
                    worstPssDelta = maxOf(worstPssDelta, pssDelta)
                    worstNativeDelta = maxOf(worstNativeDelta, nativeDelta)
                    record.appendLine("$name\t$strength\t${image.width}x${image.height}\t$millis\t${digest(firstBytes)}\t$rss")
                    memoryRecord.appendLine("$name\t$strength\t${image.width}x${image.height}\t$charge\t$reserve\t${sample.pssBytes}\t$pssDelta\t${sample.nativeHeapBytes}\t$nativeDelta\t${sample.javaHeapBytes}\t$javaDelta")
                    Log.i("GcdrNetAppearanceWitness", "page=$name strength=$strength millis=$millis width=${image.width} height=${image.height} sha256=${digest(firstBytes)} pss=$rss charge=$charge reserve=$reserve pssDelta=$pssDelta nativeDelta=$nativeDelta")
                }
                assertThrows(RepositoryFailure::class.java) {
                    active.render(image, AppearanceRecipe.ProviderAppearanceV1(
                        GcdrNetGc.PROVIDER_ID, GcdrNetGc.CONTRACT_VERSION, GcdrNetGc.ASSET_SHA256,
                        GcdrNetGc.VARIANT_ID, GcdrNetGc.PROFILE_SHA256, 0.75,
                    ), null) {}
                }
            } finally {
                image.close()
            }
        }
        File(output, "result.tsv").writeText(record.toString())
        File(output, "memory.tsv").writeText(memoryRecord.toString())
        assertEquals(GcdrNetGc.RESERVE_BYTES, GcdrNetGc.workspaceBytes(1000, 500) - GcdrNetGc.BYTES_PER_PIXEL * 1000 * 500)
        File(output, "summary.txt").writeText(
            "pages=${sourceNames.size} strengths=2 worstPssBytes=$worstRss worstChargeBytes=$worstCharge " +
                "reserveBytes=${GcdrNetGc.RESERVE_BYTES} worstPssDeltaBytes=$worstPssDelta worstNativeHeapDeltaBytes=$worstNativeDelta\n",
        )
    }

    private data class MemorySample(val pssBytes: Long, val nativeHeapBytes: Long, val javaHeapBytes: Long)

    private fun memorySample(): MemorySample {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        val runtime = Runtime.getRuntime()
        return MemorySample(
            pssBytes = info.totalPss * 1024L,
            nativeHeapBytes = Debug.getNativeHeapAllocatedSize(),
            javaHeapBytes = runtime.totalMemory() - runtime.freeMemory(),
        )
    }

    private fun shellStream(instrumentation: android.app.Instrumentation, path: String): ParcelFileDescriptor.AutoCloseInputStream {
        val descriptor = instrumentation.uiAutomation.executeShellCommand("cat $path")
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
    }

    private fun Bitmap.toRgb(): RgbImage {
        val width = width
        val height = height
        val bytes = ByteArray(width * height * 3)
        val row = IntArray(width)
        var destination = 0
        for (y in 0 until height) {
            getPixels(row, 0, width, 0, y, width, 1)
            for (color in row) {
                bytes[destination++] = (color ushr 16).toByte()
                bytes[destination++] = (color ushr 8).toByte()
                bytes[destination++] = color.toByte()
            }
        }
        return RgbImage(width, height, width * 3, bytes)
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
