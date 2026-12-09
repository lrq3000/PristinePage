package app.pristinepage.image.export

import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.image.decode.ImageAllocationBudget
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumPdfExportTest {
    @Test fun recordMemoryThroughRepeatedMixedAspectCandidateWritesAndReadback() = runBlocking {
        // Nearly the provisional aggregate ceiling; mixed aspect and distinct,
        // incompressible page samples defeat trivial deduplication.
        profile(listOf(PixelSize(1024, 1024), PixelSize(768, 1360)), cycles = 3, capacityBytes = 64L * 1024 * 1024)
    }

    @Test fun recordSixCompactMixedAspectPages() = runBlocking {
        // The ordinary-album boundary: six 4:3/3:4 COMPACT pages, 4,718,592 px.
        profile(List(3) { listOf(PixelSize(1024, 768), PixelSize(768, 1024)) }.flatten(),
            cycles = 2, capacityBytes = 192L * 1024 * 1024)
    }

    private suspend fun profile(sizes: List<PixelSize>, cycles: Int, capacityBytes: Long) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("album-profile-", ".pdf", instrumentation.targetContext.cacheDir)
        val budget = ImageAllocationBudget(capacityBytes)
        val pixels = sizes.sumOf { it.width.toLong() * it.height }
        val memoryClass = instrumentation.targetContext.getSystemService(android.app.ActivityManager::class.java).memoryClass
        val notes = StringBuilder("sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.first()} memoryClass=$memoryClass " +
            "capacity=$capacityBytes charge=${AlbumPdf.charge(sizes)} pages=$sizes pixels=$pixels\n")
        val started = SystemClock.elapsedRealtime()
        fun sample(phase: String) {
            val (peak, current) = File("/proc/self/status").useLines { lines ->
                val rss = lines.filter { it.startsWith("VmHWM:") || it.startsWith("VmRSS:") }.associateBy { it.substringBefore(':') }
                rss.getValue("VmHWM").substringAfter(':').trim() to rss.getValue("VmRSS").substringAfter(':').trim()
            }
            notes.append("$phase t=${SystemClock.elapsedRealtime() - started}ms peakRSS=$peak RSS=$current PSS=${Debug.getPss()}kB nativeHeap=${Debug.getNativeHeapAllocatedSize()}B tracked=${budget.usedBytes}B file=${file.length()}B\n")
        }
        try {
            sample("baseline")
            repeat(cycles) { cycle ->
                AlbumPdf(budget).buildCandidate(sizes, {}) { index ->
                    val size = sizes[index]
                    Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888, false).apply {
                        try {
                            val random = java.util.Random(211L + index + cycle * 17L)
                            val row = IntArray(size.width)
                            for (y in 0 until size.height) {
                                for (x in row.indices) row[x] = random.nextInt(0x1000000) or 0xff000000.toInt()
                                setPixels(row, 0, row.size, 0, y, row.size, 1)
                            }
                        } catch (failure: Throwable) { recycle(); throw failure }
                    }
                }.use { prepared ->
                    sample("$cycle prepared")
                    val beforeWrite = budget.usedBytes
                    file.outputStream().use { prepared.write(it) {} }
                    assertTrue(file.length() in 1..(32L * 1024 * 1024))
                    assertTrue("Only readback evidence remains reserved after the native writer closes", budget.usedBytes in 1 until beforeWrite)
                    sample("$cycle written")
                    prepared.verify(file) {}
                    sample("$cycle verified")
                }
                assertEquals(0L, budget.usedBytes)
                sample("$cycle closed")
            }
        } finally {
            // Keep telemetry out of JUnit's per-test completion status stream.
            try {
                instrumentation.addResults(Bundle().apply { putString("pristinepage_pdf_profile", notes.toString()) })
            } finally { file.delete() }
        }
    }

    @Test fun diagnoseCompactReadbackFilter() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("album-filter-", ".pdf", instrumentation.targetContext.cacheDir)
        val budget = ImageAllocationBudget(192L * 1024 * 1024)
        val sizes = listOf(PixelSize(1024, 1024), PixelSize(768, 1360))
        val notes = StringBuilder("filter sdk=${Build.VERSION.SDK_INT}\n")
        fun raster(index: Int): Bitmap = Bitmap.createBitmap(sizes[index].width, sizes[index].height,
            Bitmap.Config.ARGB_8888, false).apply {
            val random = java.util.Random(211L + index)
            val row = IntArray(width)
            for (y in 0 until height) {
                for (x in row.indices) row[x] = random.nextInt(0x1000000) or 0xff000000.toInt()
                setPixels(row, 0, row.size, 0, y, row.size, 1)
            }
        }
        try {
            AlbumPdf(budget).buildCandidate(sizes, {}) { raster(it) }.use { prepared ->
                file.outputStream().use { prepared.write(it) {} }
            }
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { reader ->
                val expected = sizes.mapIndexed { index, _ -> raster(index) }
                try {
                    for (scale in listOf(2.0, 1.0, 0.5, 0.25)) {
                        for (index in sizes.indices) {
                            val actual = renderScale(reader, index, scale)
                            val page = reader.openPage(index).use { it.width to it.height }
                            val w = Math.round(page.first * scale).toInt().coerceAtLeast(1)
                            val h = Math.round(page.second * scale).toInt().coerceAtLeast(1)
                            notes.append("scale=$scale page=$index ${stat(box(expected[index], w, h), actual)}\n")
                            notes.append("scale=$scale source=${sizes[index]} sample=${w}x$h file=${file.length()}B\n")
                        }
                    }
                } finally { expected.forEach(Bitmap::recycle) }
            }
        } finally {
            try {
                instrumentation.addResults(Bundle().apply { putString("pristinepage_pdf_profile", notes.toString()) })
            } finally { file.delete() }
        }
    }

    private fun renderScale(reader: PdfRenderer, index: Int, scale: Double): IntArray =
        reader.openPage(index).use { page ->
            val w = Math.round(page.width * scale).toInt().coerceAtLeast(1)
            val h = Math.round(page.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                page.render(bitmap, null, android.graphics.Matrix().apply {
                    setScale(w.toFloat() / page.width, h.toFloat() / page.height)
                }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
            } finally { bitmap.recycle() }
        }

    private fun box(raster: Bitmap, width: Int, height: Int): IntArray {
        val sw = raster.width
        val sh = raster.height
        val pixels = IntArray(sw * sh)
        raster.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val y0 = y * sh / height
            val y1 = ((y + 1) * sh / height).coerceAtLeast(y0 + 1)
            for (x in 0 until width) {
                val x0 = x * sw / width
                val x1 = ((x + 1) * sw / width).coerceAtLeast(x0 + 1)
                var r = 0L
                var g = 0L
                var b = 0L
                var count = 0
                for (yy in y0 until y1) for (xx in x0 until x1) {
                    val pixel = pixels[yy * sw + xx]
                    r += pixel shr 16 and 255
                    g += pixel shr 8 and 255
                    b += pixel and 255
                    count++
                }
                out[y * width + x] = (0xff shl 24) or ((r / count).toInt() shl 16) or
                    ((g / count).toInt() shl 8) or (b / count).toInt()
            }
        }
        return out
    }

    private fun stat(expected: IntArray, actual: IntArray): String {
        require(expected.size == actual.size) { "sample sizes differ" }
        var sum = 0L
        var max = 0
        var severe = 0
        for (i in expected.indices) {
            val a = expected[i]
            val b = actual[i]
            val dr = kotlin.math.abs((a shr 16 and 255) - (b shr 16 and 255))
            val dg = kotlin.math.abs((a shr 8 and 255) - (b shr 8 and 255))
            val db = kotlin.math.abs((a and 255) - (b and 255))
            sum += dr + dg + db
            max = maxOf(max, dr, dg, db)
            if (maxOf(dr, dg, db) > 64) severe++
        }
        val n = expected.size.coerceAtLeast(1)
        return "mean=${"%.2f".format(sum.toDouble() / (3 * n))} max=$max severe=${"%.2f".format(100.0 * severe / n)}%"
    }

    @Test fun independentlyReadableSameSizePagesAreRejectedWhenReordered() = runBlocking {
        val scratch = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val budget = ImageAllocationBudget(64L * 1024 * 1024)
        val size = PixelSize(120, 80)
        val writer = AlbumPdf(budget)
        val file = File.createTempFile("album-swapped-", ".pdf", scratch)
        try {
            suspend fun book(colors: List<Int>) = writer.buildCandidate(listOf(size, size), {}) { i ->
                Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply { eraseColor(colors[i]) }
            }
            book(listOf(Color.BLUE, Color.RED)).use { changed ->
                file.outputStream().use { changed.write(it) {} }
                changed.verify(file) {}
            }
            book(listOf(Color.RED, Color.BLUE)).use { expected ->
                val control = File.createTempFile("album-original-order-", ".pdf", scratch)
                try {
                    control.outputStream().use { expected.write(it) {} }
                    expected.verify(control) {}
                } finally { control.delete() }
                // With a valid write and closed writer already proven, only the supplied file differs.
                val failure = assertThrows(RepositoryFailure::class.java) { expected.verify(file) {} }
                assertEquals(OperationErrorCode.INTEGRITY_FAILED, failure.error.code)
                assertEquals("export_pdf_page_pixels", failure.error.safeMessageKey)
            }
            assertEquals(0L, budget.usedBytes)
        } finally { file.delete() }
    }

    @Test fun candidatePlatformDocumentIsReadableInTheRequestedMixedAspectOrder() = runBlocking {
        val scratch = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val result = File.createTempFile("album-test-", ".pdf", scratch)
        val budget = ImageAllocationBudget(64L * 1024 * 1024)
        val pages = listOf(PixelSize(120, 80), PixelSize(60, 100))
        val writer = AlbumPdf(budget)
        try {
            writer.buildCandidate(pages, {}) { index ->
                val size = pages[index]
                Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if (index == 0) Color.RED else Color.BLUE)
                }
            }.use { prepared ->
                result.outputStream().use { prepared.write(it) {} }
                prepared.verify(result) {}
            }
            PdfRenderer(ParcelFileDescriptor.open(result, ParcelFileDescriptor.MODE_READ_ONLY)).use { reader ->
                assertEquals(2, reader.pageCount)
                for (index in pages.indices) reader.openPage(index).use { page ->
                    assertEquals(if (index == 0) 60 else 30, page.width)
                    assertEquals(if (index == 0) 40 else 50, page.height)
                    val pixel = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                    try {
                        page.render(pixel, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val rgb = pixel.getPixel(4, 4)
                        assertTrue(if (index == 0) Color.red(rgb) > Color.blue(rgb) else Color.blue(rgb) > Color.red(rgb))
                    } finally { pixel.recycle() }
                }
            }
            assertEquals(0L, budget.usedBytes)
        } finally { result.delete() }
    }
}
