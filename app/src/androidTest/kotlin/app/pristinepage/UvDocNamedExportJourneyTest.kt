package app.pristinepage

import android.content.Context
import android.app.ActivityManager
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.*
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.*
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.image.export.AlbumJpegQuality
import app.pristinepage.image.provider.NeuralPageDetection
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Run on a qualified debug guest after verified model import. Only the model and process ledger are borrowed; the catalog, originals and JPEG artifacts are test-owned. */
@RunWith(AndroidJUnit4::class)
class UvDocNamedExportJourneyTest {
    @Test fun oneReadyAndOneCanceledJpegReleaseOnlyTheCanceledOwnersPins() = runBlocking {
        assumeTrue("Requires the installed private UVDoc qualification model", InstrumentationRegistry.getArguments().getString("uvdocFixture") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PristinePageApplication
        val budget = app.services.budget
        val memory = checkNotNull(app.getSystemService(ActivityManager::class.java))
        assertEquals(ApplicationImageBudget.create(memory.largeMemoryClass).capacityBytes, budget.capacityBytes)
        val runtime = app.services.providerAppearanceRuntime()
        val neural = if (runtime != null) NeuralPageDetection.open(app, budget, runtime)
            else NeuralPageDetection.openWithoutAppearance(app, budget)
        assertEquals(NeuralPageDetection.Availability.READY, neural.curvedAvailability())
        val root = Files.createTempDirectory(app.cacheDir.canonicalFile.toPath(), "uvdoc-export-").toFile()
        val files = File(root, "files")
        try {
            check(files.mkdir())
            val databases = File(root, "databases").apply { check(mkdir()) }
            val context = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir() = files
                override fun getDatabasePath(name: String) = File(databases, name)
            }
            val size = PixelSize(240, 171)
            val bitmap = Bitmap.createBitmap(IntArray(size.pixelCount.toInt()) { i ->
                if (i % size.width < 100 + i / size.width / 4) 0xffc86050.toInt() else 0xff4080a0.toInt()
            }, size.width, size.height, Bitmap.Config.ARGB_8888)
            val original = try {
                ByteArrayOutputStream().use { out -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)); out.toByteArray() }
            } finally { bitmap.recycle() }
            val graph = ApplicationServices(context, budget, { original.inputStream() }) { _, _, _ -> neural }.imports()
            graph.store.use { store ->
                val title = "Synthetic curve"
                val document = store.documents.createDocument(title)
                val batch = store.imports.beginImport(document, 1, null)
                val imported = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/curve"), batch.parentId).single() as IngestResult.Committed
                val page = store.editablePages.load(document, imported.pageId)
                val learned = page.recipe.copy(geometry = PaddleUvDoc.fullPage(page.recipe.geometry.source))
                val recipeHash = RecipeCodec.hash(learned)
                val saved = store.documents.saveRecipe(imported.pageId, page.recipeRevision, learned) as SaveRecipeResult.Saved
                val settings = ExportSettings(ExportFormat.JPEG, listOf(PageOutputSettings(imported.pageId, OutputSpec(size, RenderPurpose.EXPORT))),
                    null, AlbumJpegQuality.BALANCED.settings, emptyList(), AlbumExportScope(title, listOf(1)))
                val exports = store.albumExports
                suspend fun export(request: NamedExportRequest, offer: suspend (NamedExportTicket) -> Unit) =
                    store.withDefaultSourceRead { loan ->
                        val encoder = AlbumArtifactEncoder(File(root, "parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                            budget, uvDocAvailable = { check -> neural.curvedAvailability(check) == NeuralPageDetection.Availability.READY })
                        exports.exportDurably(graph.activation, document, saved.documentRevision, settings, AlbumArtifactEncoder.PROFILE, encoder, loan, request, offer)
                    }
                SQLiteDatabase.openDatabase(context.getDatabasePath("pristinepage.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    fun count(table: String, where: String = "1", vararg args: String) =
                        db.rawQuery("SELECT COUNT(*) FROM $table WHERE $where", args).use { check(it.moveToFirst()); it.getInt(0) }
                    fun snapshot(ticket: NamedExportTicket) = db.rawQuery("SELECT snapshotId FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                        check(it.moveToFirst()); it.getString(0)
                    }
                    fun pins(snapshotId: String, expected: Int) {
                        val owner = "export-page-v1/$snapshotId/0"
                        assertEquals(expected, count("AssetPin", "ownerType='EXPORT_PAGE' AND ownerId=?", owner))
                        assertEquals(expected, count("AssetPin", "ownerType='EXPORT_PAGE' AND ownerId=? AND assetSha256=? AND providerId=? AND manifest=(SELECT providers FROM ExportPage WHERE snapshotId=? AND ordinal=0)",
                            owner, PaddleUvDoc.SHA256, PaddleUvDoc.ID, snapshotId))
                        assertEquals(expected, count("SourceReference", "ownerType='EXPORT_PAGE' AND ownerId=?", owner))
                        assertEquals(expected, count("SourceReference", "ownerType='EXPORT_PAGE' AND ownerId=? AND sourceId=?", owner, imported.sourceId.value))
                        assertEquals(expected, count("ExportPage", "snapshotId=? AND originalPageId=? AND recipeSha256=? AND recipeRevision=2", snapshotId, imported.pageId.value, recipeHash))
                    }
                    // JPEG alone fits; graph replay does not. No ticket, source/asset pin, artifact or substitute bytes may survive.
                    val refused = NamedExportRequest()
                    budget.reserve(budget.availableBytes.value - (16L shl 20)).use {
                        val failure = runCatching { export(refused) { fail("Unexpected ticket") } }.exceptionOrNull() as RepositoryFailure
                        assertEquals(OperationErrorCode.RESOURCE_LIMIT, failure.error.code)
                    }
                    assertNull(refused.ticket)
                    for (table in listOf("ExportSnapshot", "ExportPage", "ExportArtifact")) assertEquals(0, count(table))
                    assertEquals(0, count("AssetPin", "ownerType='EXPORT_PAGE'"))
                    assertEquals(0, count("SourceReference", "ownerType='EXPORT_PAGE'"))
                    assertEquals(0, count("Job", "kind='ALBUM_ARTIFACT'"))
                    val ready = export(NamedExportRequest()) {}
                    val readyTicket = checkNotNull(ready.ticket)
                    val keep = snapshot(readyTicket)
                    pins(keep, 1)
                    val canceled = NamedExportRequest()
                    val aborted = runCatching {
                        export(canceled) { ticket ->
                            pins(snapshot(ticket), 1)
                            canceled.requestCancel()
                            throw CancellationException("Synthetic cancel after freeze")
                        }
                    }.exceptionOrNull()
                    assertTrue(aborted is CancellationException)
                    val ticket = checkNotNull(canceled.ticket)
                    val retire = snapshot(ticket)
                    assertNotEquals(keep, retire)
                    assertEquals(NamedExportDisposition.CANCELED, exports.status(ticket))
                    pins(retire, 1)
                    assertTrue(exports.retireUnstarted(ticket))
                    assertFalse(exports.retireUnstarted(ticket))
                    pins(retire, 0)
                    pins(keep, 1)
                    assertEquals(1, count("ExportSnapshot", "snapshotId=? AND state='EXPIRED'", retire))
                    assertEquals(1, count("ExportSnapshot", "snapshotId=? AND state='PRIVATE_READY'", keep))
                    assertFalse(exports.retireUnstarted(readyTicket))
                    assertEquals(1, count("ExportArtifact"))
                    exports.copy(exports.reopen(readyTicket)) { input, _ ->
                        val jpeg = checkNotNull(BitmapFactory.decodeStream(input))
                        try { assertEquals(size, PixelSize(jpeg.width, jpeg.height)) } finally { jpeg.recycle() }
                    }
                    store.withDefaultSourceRead { loan ->
                        loan.withOriginal(imported.sourceId, null) { _, file -> assertArrayEquals(original, file.readBytes()) }
                    }
                }
            }
        } finally {
            // The production owner marker deliberately lives until process exit. This unique fixture has no more consumers once its store closes.
            val storeRoot = File(files, "store")
            if (storeRoot.isDirectory) {
                val owners = FileOperationOwners(storeRoot)
                val pool = owners.javaClass.getDeclaredField("pool").apply { isAccessible = true }.get(owners)
                val lifetime = pool.javaClass.getDeclaredField("lifetime").apply { isAccessible = true }.get(pool)
                if (lifetime != null) (lifetime.javaClass.getDeclaredField("channel").apply { isAccessible = true }.get(lifetime) as FileChannel).close()
            }
            Files.walk(root.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
}
