package app.pristinepage.provider

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.ApplicationImports
import app.pristinepage.ApplicationServices
import app.pristinepage.PristinePageApplication
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.model.AlbumExportScope
import app.pristinepage.data.model.BatchRecipeChange
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.ExportFormat
import app.pristinepage.data.model.ExportSettings
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.OrdinaryExportProfile
import app.pristinepage.data.model.PageOutputSettings
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.NamedExportRequest
import app.pristinepage.data.repository.SourceInput
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.image.export.AlbumJpegQuality
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-bound provider recipe save/reopen and named-JPEG provenance through the
 * real isolated Room/Application graph.
 *
 * The host runner stages the exact GC graph and the fixture argument. Both tests
 * use operation-private synthetic originals; no picker, media store, grant, UI or
 * source deletion is involved.
 */
@RunWith(AndroidJUnit4::class)
class GcdrNetAppearancePersistenceTest {
    @Test fun providerRecipeSavesReopensAndRendersThroughTheApplication() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        Fixture(app.services.budget, runtime).use { fixture ->
            val imported = fixture.ingest()
            val graph = checkNotNull(fixture.graph)
            val page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            val recipe = Recipe(
                geometry = GeometryRecipe.None(page.recipe.geometry.source),
                appearance = mediumAppearance(),
            )
            val saved = graph.store.documents.saveRecipe(imported.pageId, page.recipeRevision, recipe)
            assertTrue("Provider recipe save was refused: $saved", saved is SaveRecipeResult.Saved)
            val savedRevision = (saved as SaveRecipeResult.Saved).recipeRevision

            fixture.reopen()
            val reopened = checkNotNull(fixture.graph)
            val loaded = reopened.store.editablePages.load(imported.documentId, imported.pageId)
            assertEquals(savedRevision, loaded.recipeRevision)
            assertEquals(recipe, loaded.recipe)
            assertEquals(RecipeCodec.hash(recipe), loaded.recipeHash)

            val request = RenderRequest(
                loaded.sourceId.value, recipe.geometry.source.sourcePixelHash, loaded.pageId.value,
                loaded.recipeRevision, loaded.recipe,
                OutputSpec(PixelSize(loaded.recipe.geometry.source.sourceSize.width, loaded.recipe.geometry.source.sourceSize.height), RenderPurpose.PREVIEW),
                1, null, FallbackPolicy.FAIL,
            )
            reopened.renderer.render(request).use { result ->
                assertEquals(RenderStatus.OK, result.status)
                val stage = checkNotNull(result.stages.singleOrNull { it.stageId == "gcdr_gc" })
                assertEquals("OK", stage.outcome)
                assertEquals(GcdrNetGc.PROVIDER_ID, stage.provider?.id)
                assertTrue(checkNotNull(result.image).toPackedByteArray().any { it.toInt() != 0 })
            }
            assertEquals(1, fixture.providerReads)
            evidence("save-reopen-render OK")
        }
    }

    @Test fun providerRecipeExportsOneNamedJpegAndPinsItsExactGcAsset() = runBlocking {        val app = application()
        val runtime = runtime(app)
        Fixture(app.services.budget, runtime).use { fixture ->
            val imported = fixture.ingest()
            val graph = checkNotNull(fixture.graph)
            val page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            val recipe = Recipe(
                geometry = GeometryRecipe.None(page.recipe.geometry.source),
                appearance = mediumAppearance(),
            )
            val saved = graph.store.documents.saveRecipe(imported.pageId, page.recipeRevision, recipe)
            assertTrue("Provider recipe save was refused: $saved", saved is SaveRecipeResult.Saved)
            val savedRevision = (saved as SaveRecipeResult.Saved).recipeRevision
            val documentRevision = saved.documentRevision
            val size = GeometrySizing.target(recipe.geometry)
            val title = "GCDRNet appearance persistence"
            val settings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(imported.pageId, OutputSpec(size, RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope(title, listOf(1)),
            )
            val exports = graph.store.albumExports
            val ticket = graph.store.withDefaultSourceRead { loan ->
                val encoder = AlbumArtifactEncoder.withAppearance(
                    File(fixture.root, "parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                    fixture.budget, null, runtime,
                    { check -> runtime.availability(check) == ProviderAppearanceRuntime.Availability.READY },
                )
                val request = NamedExportRequest()
                exports.exportDurably(graph.activation, imported.documentId, documentRevision, settings,
                    AlbumArtifactEncoder.PROFILE, encoder, loan, request) {}
                checkNotNull(request.ticket)
            }
            val snapshot = SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT snapshotId FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                    check(it.moveToFirst()); it.getString(0)
                }
            }
            SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
                fun count(table: String, where: String, vararg args: String) =
                    db.rawQuery("SELECT COUNT(*) FROM $table WHERE $where", args).use { check(it.moveToFirst()); it.getInt(0) }
                val owner = "export-page-v1/$snapshot/0"
                assertEquals(1, count("AssetPin", "ownerType='EXPORT_PAGE' AND ownerId=? AND assetSha256=? AND providerId=?",
                    owner, GcdrNetGc.ASSET_SHA256, GcdrNetGc.PROVIDER_ID))
                assertEquals(1, count("SourceReference", "ownerType='EXPORT_PAGE' AND ownerId=?", owner))
                assertEquals(1, count("ExportPage", "snapshotId=? AND originalPageId=? AND recipeRevision=2",
                    snapshot, imported.pageId.value))
            }
            exports.reopen(ticket).let { ready ->
                exports.copy(ready) { input, _ ->
                    val jpeg = checkNotNull(BitmapFactory.decodeStream(input))
                    try { assertEquals(size, PixelSize(jpeg.width, jpeg.height)) } finally { jpeg.recycle() }
                }
            }
            assertEquals(1, fixture.providerReads)
            evidence("named-jpeg-pin OK")
        }
    }

    @Test fun combinedUvAndGcRecipeSavesRendersAndExportsBothPins() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        val neural = NeuralPageDetection.open(app, app.services.budget, runtime)
        neural.importCurvedModel({}) { shellStream(instrumentation, "/data/local/tmp/gcdrnet-$id/inference.onnx") }
        assertEquals(NeuralPageDetection.Availability.READY, neural.curvedAvailability())
        Fixture(app.services.budget, runtime, 240, 171).use { fixture ->
            val imported = fixture.ingest()
            val graph = checkNotNull(fixture.graph)
            val page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            val recipe = Recipe(
                geometry = PaddleUvDoc.fullPage(page.recipe.geometry.source),
                appearance = mediumAppearance(),
            )
            val saved = graph.store.documents.saveRecipe(imported.pageId, page.recipeRevision, recipe)
            assertTrue("Combined recipe save was refused: $saved", saved is SaveRecipeResult.Saved)
            val savedDocumentRevision = (saved as SaveRecipeResult.Saved).documentRevision
            val size = GeometrySizing.target(recipe.geometry)
            val request = RenderRequest(
                imported.sourceId.value, recipe.geometry.source.sourcePixelHash, imported.pageId.value,
                saved.recipeRevision, recipe, OutputSpec(size, RenderPurpose.PREVIEW), 1, null, FallbackPolicy.FAIL,
            )
            graph.renderer.render(request).use { result ->
                assertEquals(RenderStatus.OK, result.status)
                assertTrue(result.stages.any { it.provider?.id == PaddleUvDoc.ID })
                assertTrue(result.stages.any { it.provider?.id == GcdrNetGc.PROVIDER_ID })
            }
            val settings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(imported.pageId, OutputSpec(size, RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)),
            )
            val exports = graph.store.albumExports
            val ticket = graph.store.withDefaultSourceRead { loan ->
                val encoder = AlbumArtifactEncoder.withAppearance(
                    File(fixture.root, "combined-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                    fixture.budget, null, runtime,
                    { check -> neural.curvedAvailability(check) == NeuralPageDetection.Availability.READY },
                )
                val named = NamedExportRequest()
                exports.exportDurably(graph.activation, imported.documentId, savedDocumentRevision, settings,
                    AlbumArtifactEncoder.PROFILE, encoder, loan, named) {}
                checkNotNull(named.ticket)
            }
            val snapshot = SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT snapshotId FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                    check(it.moveToFirst()); it.getString(0)
                }
            }
            SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
                fun value(sql: String, vararg args: String): String? =
                    db.rawQuery(sql, args).use { cursor -> if (!cursor.moveToFirst()) null else cursor.getString(0) }
                fun count(where: String, vararg args: String) =
                    db.rawQuery("SELECT COUNT(*) FROM AssetPin WHERE $where", args).use { check(it.moveToFirst()); it.getInt(0) }
                val owner = "export-page-v1/$snapshot/0"
                assertEquals(OrdinaryExportProfile.uvDocGcAssetSetHash, value(
                    "SELECT assetSetSha256 FROM ExportPage WHERE snapshotId=? AND originalPageId=?",
                    snapshot, imported.pageId.value,
                ))
                assertEquals(2, count("ownerType='EXPORT_PAGE' AND ownerId=?", owner))
                assertEquals(1, count("ownerType='EXPORT_PAGE' AND ownerId=? AND assetSha256=? AND providerId=?",
                    owner, PaddleUvDoc.SHA256, PaddleUvDoc.ID))
                assertEquals(1, count("ownerType='EXPORT_PAGE' AND ownerId=? AND assetSha256=? AND providerId=?",
                    owner, GcdrNetGc.ASSET_SHA256, GcdrNetGc.PROVIDER_ID))
                assertEquals(1, value("SELECT COUNT(*) FROM SourceReference WHERE ownerType='EXPORT_PAGE' AND ownerId=?", owner)!!.toInt())
                val providers = db.rawQuery("SELECT providers FROM ExportPage WHERE snapshotId=? AND originalPageId=?",
                    arrayOf(snapshot, imported.pageId.value)).use { cursor ->
                    check(cursor.moveToFirst()); cursor.getBlob(0).decodeToString()
                }
                assertTrue(providers.contains(PaddleUvDoc.ID))
                assertTrue(providers.contains(GcdrNetGc.PROVIDER_ID))
            }
            exports.reopen(ticket).let { ready ->
                exports.copy(ready) { input, _ ->
                    val jpeg = checkNotNull(BitmapFactory.decodeStream(input))
                    try { assertEquals(size, PixelSize(jpeg.width, jpeg.height)) } finally { jpeg.recycle() }
                }
            }
            evidence("combined-uv-gc-export OK")
        }
    }

    @Test fun providerBatchAppliesToTwoPages() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        Fixture(app.services.budget, runtime).use { fixture ->
            val imported = fixture.ingestMany(2)
            val graph = checkNotNull(fixture.graph)
            val pages = imported.map { graph.store.editablePages.load(it.documentId, it.pageId) }
            val changes = pages.mapIndexed { index, page ->
                BatchRecipeChange(page.pageId, page.recipeRevision, Recipe(
                    geometry = GeometryRecipe.None(page.recipe.geometry.source),
                    appearance = if (index == 0) lightAppearance() else mediumAppearance(),
                ))
            }
            val result = graph.store.documents.applyBatchRecipes(
                imported.first().documentId, pages.first().documentRevision, changes,
            )
            assertTrue("Provider batch was refused: $result", result is DocumentMutationResult.Applied)
            val updated = imported.map { graph.store.editablePages.load(it.documentId, it.pageId) }
            assertEquals(GcdrNetGc.LIGHT, (updated[0].recipe.appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)
            assertEquals(GcdrNetGc.MEDIUM, (updated[1].recipe.appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)
            evidence("batch-provider-ok")
        }
    }

    private fun application(): PristinePageApplication =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PristinePageApplication

    private fun runtime(app: PristinePageApplication): ProviderAppearanceRuntime {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        val runtime = checkNotNull(app.services.providerAppearanceRuntime())
        runtime.importModel({}) { shellStream(instrumentation, "/data/local/tmp/gcdrnet-$id/gcdrnet_gcnet_sim.onnx") }
        assertEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())
        return runtime
    }

    private fun mediumAppearance() = AppearanceRecipe.ProviderAppearanceV1(
        GcdrNetGc.PROVIDER_ID, GcdrNetGc.CONTRACT_VERSION, GcdrNetGc.ASSET_SHA256,
        GcdrNetGc.VARIANT_ID, GcdrNetGc.PROFILE_SHA256, GcdrNetGc.MEDIUM,
    )

    private fun lightAppearance() = mediumAppearance().copy(strength = GcdrNetGc.LIGHT)

    private fun evidence(line: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        val app = instrumentation.targetContext.applicationContext
        val file = File(checkNotNull(app.getExternalFilesDir(null)), "gcdrnet-persistence-$id.txt")
        file.appendText("$line\n")
    }

    private fun shellStream(instrumentation: android.app.Instrumentation, path: String) =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $path"))

    private class Fixture(
        val budget: ImageAllocationBudget,
        private val runtime: ProviderAppearanceRuntime,
        private val width: Int = 64,
        private val height: Int = 48,
    ) : AutoCloseable {
        private val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.nio.file.Files.createTempDirectory(
            base.filesDir.canonicalFile.toPath(), "gcdrnet-appearance-persistence-",
        ).toFile()
        private val files = File(root, "files").apply { check(mkdirs()) }
        private val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getDatabasePath(name: String): File = File(root, "databases/$name").also { it.parentFile!!.mkdirs() }
        }
        val png: ByteArray = Bitmap.createBitmap(
            IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                val base = 40 + x * 2 + y
                (0xff shl 24) or (base.coerceAtMost(220) shl 16) or
                    ((210 - y).coerceAtLeast(20) shl 8) or ((90 + x).coerceAtMost(240))
            }, width, height, Bitmap.Config.ARGB_8888,
        ).let { bitmap ->
            try { ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray() }
            finally { bitmap.recycle() }
        }
        var providerReads = 0
            private set
        private val provider = SourceInput { providerReads++; ByteArrayInputStream(png) }
        var graph: ApplicationImports? = null
            private set
        suspend fun ingest(): IngestResult.Committed = ingestMany(1).single()
        suspend fun ingestMany(count: Int): List<IngestResult.Committed> {
            val opened = graph ?: ApplicationServices(context, budget, provider) { _, _ -> runtime }.imports().also { graph = it }
            val document = opened.store.documents.createDocument("GCDRNet appearance persistence")
            val batch = opened.store.imports.beginImport(document, 1, null)
            return opened.photoImports.importProviderReferences(
                List(count) { "content://fixture.documents/gcdrnet-persistence/$it" }, batch.parentId,
            ).map { it as IngestResult.Committed }
        }
        suspend fun reopen() {
            close()
            graph = ApplicationServices(context, budget, provider) { _, _ -> runtime }.imports()
        }
        fun databasePath(): String = context.getDatabasePath("pristinepage.db").path
        override fun close() { graph?.store?.close(); graph = null }
    }
}
