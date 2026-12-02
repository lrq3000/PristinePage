package app.pristinepage.ocr

import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.FutureTask
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalOcrNativeDiagnosticsTest {
    @Test fun missingPackPathsStayOutOfBothNativeSinks(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = "ocr-fixture-${UUID.randomUUID()}"
        val root = Files.createDirectory(context.cacheDir.toPath().resolve(token))
        try {
            val data = Files.createDirectory(root.resolve("tessdata"))
            assertTrue(data.toFile().list()?.isEmpty() == true)
            assertTrue(!root.resolve("absent").toFile().exists() && data.toFile().isDirectory)
            captureOcrSinks(setOf(token), "pre-jni") {
                val engine = TessBaseAPI()
                try {
                    // This directory fails Java's preflight; do not mistake it for the native error below.
                    val rejected = runCatching { engine.init(root.resolve("absent").toString(), "eng", TessBaseAPI.OEM_LSTM_ONLY) }
                    assertTrue("Expected a Java-side directory refusal", rejected.exceptionOrNull() is IllegalArgumentException)
                } finally {
                    engine.recycle()
                }
            }
            captureOcrSinks(setOf(token), "missing-pack", requirePackOpenCode = true) {
                val engine = TessBaseAPI()
                try {
                    assertEquals("5.5.1", engine.version)
                    assertFalse("Expected real native initialization to refuse", engine.init(root.toString(), "eng", TessBaseAPI.OEM_LSTM_ONLY))
                } finally {
                    engine.recycle()
                }
            }
            assertTrue(data.toFile().list()?.isEmpty() == true)
        } finally {
            Files.deleteIfExists(root.resolve("tessdata"))
            Files.delete(root)
        }
    }

    @Test fun normalEnglishRecognitionStaysOutOfNativeSinks(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "ocr-recognition-")
        val directory = root.resolve("tessdata")
        val pack = directory.resolve("eng.traineddata")
        val page = root.resolve("page.png")
        val marker = "ALBATROSS"
        val reference = "489613"
        try {
            Files.createDirectory(directory)
            val data = context.assets.open("ocr-local/tessdata/eng.traineddata").use { it.readBytes() }
            assertEquals(4_113_088, data.size)
            val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            assertEquals("7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2", digest)
            Files.write(pack, data)
            makePage(page.toFile(), marker, reference)
            val bitmap = checkNotNull(BitmapFactory.decodeFile(page.toString()))
            try {
                captureOcrSinks(setOf(root.fileName.toString(), marker, reference), "native-recognition") {
                    val engine = TessBaseAPI()
                    try {
                        assertEquals("5.5.1", engine.version)
                        assertTrue("Pinned English pack did not initialize", engine.init(root.toString(), "eng", TessBaseAPI.OEM_LSTM_ONLY))
                        assertTrue(engine.setVariable("user_defined_dpi", "300"))
                        engine.setImage(bitmap)
                        val output = checkNotNull(engine.getUTF8Text())
                        assertTrue("English recognition missed the fixture anchors", output.contains(marker) && output.contains(reference))
                    } finally {
                        engine.recycle()
                    }
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            Files.deleteIfExists(page)
            Files.deleteIfExists(pack)
            Files.deleteIfExists(directory)
            Files.delete(root)
        }
    }
}

/** Test-only fd capture: the app's production logging and descriptors are untouched. */
internal suspend fun <T> captureOcrJourneySinks(markers: Set<String>, action: suspend () -> T): T =
    captureOcrSinks(markers, "saved-recognition", action = action)

private val privateLocator = Regex(
    """(?:\.traineddata\b|/(?:data/(?:user(?:_de)?|data)|storage|sdcard)/|(?:file|content):/|[A-Z]:[\\/])""",
    RegexOption.IGNORE_CASE,
)

private suspend fun <T> captureOcrSinks(
    markers: Set<String>,
    phase: String,
    requirePackOpenCode: Boolean = false,
    action: suspend () -> T,
): T {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val token = UUID.randomUUID().toString()
    val start = "$token/begin"
    val end = "$token/end"
    val tag = "PristineOcrSinks"
    val original = ParcelFileDescriptor.fromFd(2)
    val (pipeReader, pipeWriter) = ParcelFileDescriptor.createPipe()
    val read = FutureTask {
        ParcelFileDescriptor.AutoCloseInputStream(pipeReader).use { stream ->
            val output = ByteArrayOutputStream()
            val bytes = ByteArray(1024)
            var overflow = false
            while (true) {
                val count = stream.read(bytes)
                if (count < 0) break
                if (count > 32_768 - output.size()) overflow = true
                if (!overflow) output.write(bytes, 0, count)
            }
            assertFalse("Stderr capture overflow in $phase", overflow)
            output.toString(Charsets.UTF_8.name())
        }
    }
    val reader = Thread(read, "ocr-stderr-capture").apply { isDaemon = true; start() }
    fun writeCanary(fd: FileDescriptor, body: String) {
        val bytes = "\n$body\n".encodeToByteArray()
        assertEquals(bytes.size, Os.write(fd, bytes, 0, bytes.size))
    }
    val result = try {
        val writer = pipeWriter.fileDescriptor
        val target = Os.fstat(Os.dup2(writer, 2))
        val expected = Os.fstat(writer)
        assertTrue("Stderr was not attached to its test pipe", target.st_dev == expected.st_dev && target.st_ino == expected.st_ino)
        writeCanary(writer, start)
        Log.i(tag, start)
        action().also {
            Log.i(tag, end)
            writeCanary(writer, end)
        }
    } finally {
        try {
            Os.dup2(original.fileDescriptor, 2)
        } finally {
            try { original.close() } finally { pipeWriter.close() }
        }
        reader.join(10_000)
        assertFalse("Stderr reader did not exit", reader.isAlive)
    }
    fun window(lines: List<String>, begin: (String) -> Boolean, finish: (String) -> Boolean): List<String> {
        val first = lines.indexOfFirst(begin)
        val last = lines.indexOfFirst(finish)
        assertTrue("Incomplete $phase marker window",
            first >= 0 && last > first && first == lines.indexOfLast(begin) && last == lines.indexOfLast(finish))
        return lines.subList(first + 1, last).filter(String::isNotBlank)
    }
    val stderr = window(read.get().lines(), { it == start }, { it == end })
    val logs = instrumentation.uiAutomation.executeShellCommand(
        "logcat -d -t 800 -v brief --pid=${Process.myPid()} -b main -b system -b crash",
    )
    val android = ParcelFileDescriptor.AutoCloseInputStream(logs).bufferedReader().useLines {
        window(it.toList(), { line -> line.startsWith("I/$tag") && line.endsWith(start) },
            { line -> line.startsWith("I/$tag") && line.endsWith(end) })
    }
    fun hits(lines: List<String>) = lines.count { line ->
        privateLocator.containsMatchIn(line) || markers.any { line.contains(it, ignoreCase = true) }
    }
    val stderrHits = hits(stderr)
    val androidHits = hits(android)
    assertEquals("Stderr disclosure in $phase", 0, stderrHits)
    assertEquals("Android log disclosure in $phase", 0, androidHits)
    if (requirePackOpenCode) assertTrue("The native failure diagnostic was not observed", stderr.contains("OCR_PACK_OPEN_FAILED"))
    instrumentation.sendStatus(65, Bundle().apply {
        putString("ocrDiagnosticPhase", phase)
        putString("ocrDiagnosticCounts", "${stderr.size}:$stderrHits:${android.size}:$androidHits")
    })
    return result
}
