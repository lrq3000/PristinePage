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
import app.pristinepage.data.model.ExportSnapshot
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OrdinaryExportProfile
import app.pristinepage.data.model.PageOutputSettings
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.NamedAlbumExports
import app.pristinepage.data.repository.NamedExportDisposition
import app.pristinepage.data.repository.NamedExportRequest
import app.pristinepage.data.repository.SourceInput
import app.pristinepage.editor.EditorLooks
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.image.export.AlbumJpegQuality
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Device-bound provider recipe save/reopen and named-JPEG provenance through the
 * real isolated Room/Application graph.
 *
 * The host runner stages the exact GC graph and the fixture argument. Both tests
 * use operation-private synthetic originals; no picker, media store, grant, UI or
 * source deletion is involved.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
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

    @Test fun twelveMegapixelOrdinaryJourneyAndBatch() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        val output = File(checkNotNull(app.getExternalFilesDir(null)), "gcdrnet-12mp-$id").apply { check(isDirectory || mkdirs()) }
        Fixture(app.services.budget, runtime, 4000, 3000).use { fixture ->
            File(output, "source.png").writeBytes(fixture.png)
            val imported = fixture.ingest()
            var graph = checkNotNull(fixture.graph)
            var page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            assertEquals(PixelSize(4000, 3000), page.recipe.geometry.source.sourceSize)
            assertEquals(PixelSize(512, 384), GcdrNetGc.workingSize(4000, 3000))

            val light = EditorLooks.select(page.recipe, "neural-light")
            val lightSave = graph.store.documents.saveRecipe(imported.pageId, page.recipeRevision, light)
            assertTrue("12 MP Light save was refused: $lightSave", lightSave is SaveRecipeResult.Saved)
            fixture.reopen()
            graph = checkNotNull(fixture.graph)
            page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            assertEquals(light, page.recipe)
            // Warm the provider's native session before resetting the process
            // high-water. A real app has already rendered a preview before a
            // 12 MP export; without this, the session's one-time native
            // allocation is incorrectly attributed to the measured preview.
            val warm = RenderRequest(page.sourceId.value, page.recipe.geometry.source.sourcePixelHash,
                page.pageId.value, page.recipeRevision, light,
                OutputSpec(PixelSize(64, 48), RenderPurpose.PREVIEW), 1, null, FallbackPolicy.FAIL)
            graph.renderer.render(warm).use { assertEquals(RenderStatus.OK, it.status) }
            assertTrue("VmHWM reset before the light preview failed", resetVmHwm() > 0)
            val lightBaseline = memory()
            val lightPreview = preview(graph, page, "light", output, lightBaseline)
            assertEquals(RenderStatus.OK, lightPreview.status)
            assertEquals("gcdr_gc", lightPreview.stageId)
            assertEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())

            val medium = EditorLooks.select(page.recipe, "neural-medium")
            val mediumSave = graph.store.documents.saveRecipe(imported.pageId, page.recipeRevision, medium)
            assertTrue("12 MP Medium save was refused: $mediumSave", mediumSave is SaveRecipeResult.Saved)
            val mediumRevision = (mediumSave as SaveRecipeResult.Saved).recipeRevision
            val documentRevision = mediumSave.documentRevision
            fixture.reopen()
            graph = checkNotNull(fixture.graph)
            page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            assertEquals(medium, page.recipe)
            val mediumBaseline = memory()
            val mediumPreview = preview(graph, page, "medium", output, mediumBaseline)
            assertEquals(RenderStatus.OK, mediumPreview.status)
            assertTrue("12 MP source decode path did not produce a preview", mediumPreview.byteCount > 0)
            assertEquals(1, mediumPreview.stages.count { it == "gcdr_gc" })

            val settings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(imported.pageId, OutputSpec(PixelSize(4000, 3000), RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)),
            )
            val exports = graph.store.albumExports
            // Attribute the kernel high-water to this export, not to the earlier
            // 12 MP source/preview work in the same instrumentation process.
            assertTrue("VmHWM reset before the export failed", resetVmHwm() > 0)
            val exportBaseline = memory()
            val exportSampler = MemorySampler(fixture.budget).also { it.start() }
            val exportStarted = System.nanoTime()
            val exportOutcome = runCatching {
                try {
                    val ticket = graph.store.withDefaultSourceRead { loan ->
                        val encoder = AlbumArtifactEncoder.withAppearance(
                            File(fixture.root, "12mp-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                            fixture.budget, null, runtime, { false },
                        )
                        val request = NamedExportRequest()
                        exports.exportDurably(graph.activation, imported.documentId, documentRevision, settings,
                            AlbumArtifactEncoder.PROFILE, encoder, loan, request) {}
                        checkNotNull(request.ticket)
                    }
                    val prepareMillis = (System.nanoTime() - exportStarted) / 1_000_000
                    // Stop exactly after the complete export returns; the
                    // readback/decode below is test-owned and must not enter the
                    // measured application peak.
                    val sampledExportPeak = exportSampler.stop()
                    // Read once more after the sampler has joined so a spike in
                    // the final 20 ms cannot be hidden between samples.
                    val exportPeak = sampledExportPeak.copy(vmHwm = maxOf(sampledExportPeak.vmHwm, vmHwm()))
                    val ready = exports.reopen(ticket)
                    val readbackStarted = System.nanoTime()
                    exports.copy(ready) { input, _ ->
                        val jpeg = checkNotNull(BitmapFactory.decodeStream(input))
                        try { assertEquals(PixelSize(4000, 3000), PixelSize(jpeg.width, jpeg.height)) } finally { jpeg.recycle() }
                    }
                    val readbackMillis = (System.nanoTime() - readbackStarted) / 1_000_000
                    val snapshot = SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
                        db.rawQuery("SELECT snapshotId FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                            check(it.moveToFirst()); it.getString(0)
                        }
                    }
                    SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
                        val owner = "export-page-v1/$snapshot/0"
                        val pins = db.rawQuery("SELECT COUNT(*) FROM AssetPin WHERE ownerType='EXPORT_PAGE' AND ownerId=? AND assetSha256=? AND providerId=?",
                            arrayOf(owner, GcdrNetGc.ASSET_SHA256, GcdrNetGc.PROVIDER_ID)).use { check(it.moveToFirst()); it.getInt(0) }
                        assertEquals(1, pins)
                        val revision = db.rawQuery("SELECT recipeRevision FROM ExportPage WHERE snapshotId=? AND originalPageId=?",
                            arrayOf(snapshot, imported.pageId.value)).use { check(it.moveToFirst()); it.getInt(0) }
                        assertEquals(mediumRevision.toInt(), revision)
                    }
                    ExportRun(ready.byteCount, prepareMillis, readbackMillis, exportPeak.pss, exportPeak.vmHwm,
                        (exportPeak.pss - exportBaseline.pss).coerceAtLeast(0),
                        (exportPeak.vmHwm - exportBaseline.vmHwm).coerceAtLeast(0), exportPeak.budgetPeak)
                } finally {
                    exportSampler.stop()
                }
            }
            val exportFailure = exportOutcome.exceptionOrNull()
            assertTrue("12 MP full-resolution export failed: $exportFailure", exportFailure == null)
            val export = exportOutcome.getOrThrow()
            val appLedger = 192L * 1024 * 1024
            val processEnvelope = 384L * 1024 * 1024
            assertSame("The measurement must sample the application's production ledger", app.services.budget, fixture.budget)
            assertEquals("The production ledger capacity changed", appLedger, fixture.budget.capacityBytes)
            assertEquals("The export must release every ledger reservation", 0L, fixture.budget.usedBytes)
            assertTrue("The ledger high-water must be positive and at least the retained raster: ${export.budgetPeak}",
                export.budgetPeak >= 3L * 4000 * 3000)
            for ((name, run) in listOf("light" to lightPreview, "medium" to mediumPreview)) {
                assertTrue("$name app-only PSS delta exceeds the 192 MiB ledger: ${run.pssDelta}", run.pssDelta <= appLedger)
                assertTrue("$name process PSS exceeds the 384 MiB class: ${run.pss}", run.pss <= processEnvelope)
                assertTrue("$name process VmHWM exceeds the 384 MiB class: ${run.vmHwm}", run.vmHwm <= processEnvelope)
            }
            assertTrue("Export app-only PSS delta exceeds the 192 MiB ledger: ${export.pssDelta}", export.pssDelta <= appLedger)
            assertTrue("Export production ledger peak exceeds the 192 MiB ledger: ${export.budgetPeak}", export.budgetPeak <= appLedger)
            assertTrue("Export process PSS exceeds the 384 MiB class: ${export.pss}", export.pss <= processEnvelope)
            assertTrue("Export process VmHWM exceeds the 384 MiB class: ${export.vmHwm}", export.vmHwm <= processEnvelope)
            File(output, "journey.tsv").writeText(
                "page=4000x3000\tworking=512x384\tsource=full-resolution\n" +
                    "lightMillis=${lightPreview.millis}\tlightPss=${lightPreview.pss}\tlightVmHwm=${lightPreview.vmHwm}\t" +
                    "lightPssDelta=${lightPreview.pssDelta}\tlightVmHwmDelta=${lightPreview.vmHwmDelta}\t" +
                    "lightBaselinePss=${lightBaseline.pss}\tlightBaselineVmHwm=${lightBaseline.vmHwm}\n" +
                    "mediumMillis=${mediumPreview.millis}\tmediumPss=${mediumPreview.pss}\tmediumVmHwm=${mediumPreview.vmHwm}\t" +
                    "mediumPssDelta=${mediumPreview.pssDelta}\tmediumVmHwmDelta=${mediumPreview.vmHwmDelta}\t" +
                    "mediumBaselinePss=${mediumBaseline.pss}\tmediumBaselineVmHwm=${mediumBaseline.vmHwm}\n" +
                    "budget=${fixture.budget.capacityBytes}\tcharge=${GcdrNetGc.workspaceBytes(1024, 768)}\n" +
                    "export=ok\texportBytes=${export.bytes}\texportPrepareMillis=${export.prepareMillis}\t" +
                    "exportReadbackMillis=${export.readbackMillis}\texportPss=${export.pss}\texportVmHwm=${export.vmHwm}\t" +
                    "exportPssDelta=${export.pssDelta}\texportVmHwmDelta=${export.vmHwmDelta}\t" +
                    "exportBudgetPeak=${export.budgetPeak}\t" +
                    "exportBaselinePss=${exportBaseline.pss}\texportBaselineVmHwm=${exportBaseline.vmHwm}\n",
            )

            val duplicate = graph.store.documents.duplicatePage(imported.pageId, page.documentRevision)
            assertTrue("12 MP duplicate was refused: $duplicate", duplicate is DocumentMutationResult.Applied)
            val duplicateId = (duplicate as DocumentMutationResult.Applied).affectedPageIds.single()
            val pages = listOf(graph.store.editablePages.load(imported.documentId, imported.pageId),
                graph.store.editablePages.load(imported.documentId, duplicateId))
            val beforeBatch = pages.map { it.recipe }
            val changes = pages.mapIndexed { index, item ->
                BatchRecipeChange(item.pageId, item.recipeRevision,
                    EditorLooks.select(item.recipe, if (index == 0) "neural-light" else "neural-medium"))
            }
            val batch = graph.store.documents.applyBatchRecipes(imported.documentId, pages.first().documentRevision, changes)
            assertTrue("12 MP batch was refused: $batch", batch is DocumentMutationResult.Applied)
            val appliedBatch = batch as DocumentMutationResult.Applied
            val undoId = checkNotNull(appliedBatch.undoId)
            val undone = graph.store.documents.undoDocumentEdit(undoId, appliedBatch.documentRevision)
            assertTrue("12 MP batch Undo was refused: $undone", undone is DocumentMutationResult.Applied)
            val afterUndo = listOf(imported.pageId, duplicateId).map { graph.store.editablePages.load(imported.documentId, it) }
            assertEquals(beforeBatch, afterUndo.map { it.recipe })
            val reapplyChanges = afterUndo.mapIndexed { index, item ->
                BatchRecipeChange(item.pageId, item.recipeRevision, changes[index].recipe)
            }
            val reapplied = graph.store.documents.applyBatchRecipes(
                imported.documentId, afterUndo.first().documentRevision, reapplyChanges,
            )
            assertTrue("12 MP batch reapply was refused: $reapplied", reapplied is DocumentMutationResult.Applied)
            val finalBatch = reapplied as DocumentMutationResult.Applied
            val updated = listOf(imported.pageId, duplicateId).map { graph.store.editablePages.load(imported.documentId, it) }
            assertEquals(GcdrNetGc.LIGHT, (updated[0].recipe.appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)
            assertEquals(GcdrNetGc.MEDIUM, (updated[1].recipe.appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)

            val safePage = graph.store.editablePages.load(imported.documentId, imported.pageId)
            val safeRecipe = safePage.recipe
            val cancelSettings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(imported.pageId, OutputSpec(PixelSize(4000, 3000), RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)),
            )
            val cancelRequest = NamedExportRequest()
            val canceled = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "12mp-cancel-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.documentId, finalBatch.documentRevision, cancelSettings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, cancelRequest) { ticket ->
                        assertEquals(1, pinCount(fixture, ticket))
                        cancelRequest.requestCancel()
                        throw CancellationException("cancel 12 MP after freeze")
                    }
                }
            }.exceptionOrNull()
            assertTrue("12 MP export cancellation was not observed: $canceled", canceled is CancellationException)
            val cancelTicket = checkNotNull(cancelRequest.ticket)
            assertEquals(NamedExportDisposition.CANCELED, exports.status(cancelTicket))
            assertTrue(exports.retireUnstarted(cancelTicket))
            assertEquals(0, pinCount(fixture, cancelTicket))
            assertEquals(safeRecipe, graph.store.editablePages.load(imported.documentId, imported.pageId).recipe)

            val model = File(app.noBackupFilesDir, "appearance-models").walkTopDown()
                .singleOrNull { it.isFile && it.name.startsWith("gcdrnet-gcnet-v1-") }
                ?: error("GC model file is absent")
            (runtime as AutoCloseable).close()
            assertTrue(model.delete())
            assertEquals(ProviderAppearanceRuntime.Availability.NEEDS_MODEL, runtime.availability())
            val unavailableRequest = RenderRequest(
                safePage.sourceId.value, safeRecipe.geometry.source.sourcePixelHash, safePage.pageId.value,
                safePage.recipeRevision, safeRecipe, OutputSpec(PixelSize(1024, 768), RenderPurpose.PREVIEW),
                1, null, FallbackPolicy.FAIL,
            )
            graph.renderer.render(unavailableRequest).use { unavailable ->
                assertEquals(RenderStatus.UNAVAILABLE, unavailable.status)
                assertNull(unavailable.image)
                assertTrue("12 MP missing model did not produce the clean provider refusal: ${unavailable.warnings}",
                    unavailable.warnings.contains("gcdr_model_unavailable"))
            }
            runtime.importModel({}) { shellStream(instrumentation, "/data/local/tmp/gcdrnet-$id/gcdrnet_gcnet_sim.onnx") }
            assertEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())
            graph.renderer.render(unavailableRequest).use { restored ->
                assertEquals(RenderStatus.OK, restored.status)
                assertTrue(restored.image != null)
            }
            evidence("12mp-ordinary-ok")
            evidence("12mp-batch-ok")
            evidence("12mp-safe-failure-ok")
        }
    }

    @Test fun cameraSourceAtFourThousandTargetRefusesBeforeFreeze() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        val output = File(checkNotNull(app.getExternalFilesDir(null)), "gcdrnet-camera-$id").apply { check(isDirectory || mkdirs()) }
        Fixture(app.services.budget, runtime, 4032, 3024).use { fixture ->
            File(output, "source.png").writeBytes(fixture.png)
            val imported = fixture.ingest()
            val graph = checkNotNull(fixture.graph)
            val page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            val recipe = Recipe(geometry = GeometryRecipe.None(page.recipe.geometry.source), appearance = mediumAppearance())
            val saved = graph.store.documents.saveRecipe(imported.pageId, page.recipeRevision, recipe)
            assertTrue("Camera recipe save was refused: $saved", saved is SaveRecipeResult.Saved)
            val documentRevision = (saved as SaveRecipeResult.Saved).documentRevision
            val settings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(imported.pageId, OutputSpec(PixelSize(4000, 3000), RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)),
            )
            val exports = graph.store.albumExports
            val request = NamedExportRequest()
            val failure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "camera-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.documentId, documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, request) {}
                }
            }.exceptionOrNull()
            assertTrue("Camera source boundary failed unusually: $failure", failure is RepositoryFailure)
            assertEquals(OperationErrorCode.RESOURCE_LIMIT, (failure as RepositoryFailure).error.code)
            assertEquals("export_jpeg_budget", failure.error.safeMessageKey)
            assertEquals(recipe, graph.store.editablePages.load(imported.documentId, imported.pageId).recipe)
            File(output, "camera.tsv").writeText(
                "source=4032x3024\ttarget=4000x3000\tresult=refused:${failure.error.safeMessageKey}\t" +
                    "budget=${fixture.budget.capacityBytes}\n",
            )
            evidence("camera-source-boundary-ok")
        }
    }

    @Test fun twelveMegapixelZipAndClassicalBoundary() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        val output = File(checkNotNull(app.getExternalFilesDir(null)), "gcdrnet-12mp-zip-$id").apply { check(isDirectory || mkdirs()) }
        Fixture(app.services.budget, runtime, 4000, 3000).use { fixture ->
            File(output, "source.png").writeBytes(fixture.png)
            val imported = fixture.ingestMany(2)
            val graph = checkNotNull(fixture.graph)
            val pages = imported.map { graph.store.editablePages.load(it.documentId, it.pageId) }
            val changes = pages.map { BatchRecipeChange(it.pageId, it.recipeRevision, Recipe(
                geometry = GeometryRecipe.None(it.recipe.geometry.source), appearance = mediumAppearance(),
            )) }
            val batch = graph.store.documents.applyBatchRecipes(pages.first().documentId, pages.first().documentRevision, changes)
            assertTrue("12 MP ZIP batch was refused: $batch", batch is DocumentMutationResult.Applied)
            val documentRevision = (batch as DocumentMutationResult.Applied).documentRevision
            val settings = ExportSettings(
                ExportFormat.IMAGE_ZIP,
                pages.map { PageOutputSettings(it.pageId, OutputSpec(PixelSize(4000, 3000), RenderPurpose.EXPORT)) },
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1, 2)),
            )
            val exports = graph.store.albumExports
            val ticket = graph.store.withDefaultSourceRead { loan ->
                val encoder = AlbumArtifactEncoder.withAppearance(
                    File(fixture.root, "12mp-zip-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                    fixture.budget, null, runtime, { false },
                )
                val request = NamedExportRequest()
                exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, settings,
                    AlbumArtifactEncoder.PROFILE, encoder, loan, request) {}
                checkNotNull(request.ticket)
            }
            val ready = exports.reopen(ticket)
            var entries = 0
            var zipBytes = 0L
            exports.copy(ready) { input, _ ->
                java.util.zip.ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val bytes = zip.readBytes()
                        entries++
                        zipBytes += bytes.size.toLong()
                        val jpeg = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                        try { assertEquals(PixelSize(4000, 3000), PixelSize(jpeg.width, jpeg.height)) } finally { jpeg.recycle() }
                    }
                }
            }
            assertEquals("The 12 MP ZIP must contain two JPEG members", 2, entries)

            val current = graph.store.editablePages.load(imported.first().documentId, imported.first().pageId)
            val classical = Recipe(geometry = GeometryRecipe.None(current.recipe.geometry.source), appearance = AppearanceRecipe.NoneV1)
            val saved = graph.store.documents.saveRecipe(current.pageId, current.recipeRevision, classical)
            assertTrue("12 MP classical recipe save was refused: $saved", saved is SaveRecipeResult.Saved)
            val classicalRevision = (saved as SaveRecipeResult.Saved).documentRevision
            val classicalSettings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(current.pageId, OutputSpec(PixelSize(4000, 3000), RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)),
            )
            val classicalFailure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "12mp-classical-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.first().documentId, classicalRevision, classicalSettings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, NamedExportRequest()) {}
                }
            }.exceptionOrNull()
            assertTrue("12 MP classical export failed unusually: $classicalFailure", classicalFailure is RepositoryFailure)
            assertEquals(OperationErrorCode.RESOURCE_LIMIT, (classicalFailure as RepositoryFailure).error.code)
            assertEquals("export_jpeg_budget", classicalFailure.error.safeMessageKey)
            assertEquals(classical, graph.store.editablePages.load(imported.first().documentId, imported.first().pageId).recipe)
            File(output, "zip-classical.tsv").writeText(
                "zipEntries=$entries\tzipBytes=$zipBytes\tclassical=refused:export_jpeg_budget\n",
            )
            evidence("12mp-zip-ok")
            evidence("12mp-classical-refusal-ok")
        }

        // A 3072x2304 ordinary classical page must pass the production caller,
        // not only the isolated admission helper. This is the 7.08 MP case that
        // the strict-reader compressed limit used to refuse falsely.
        Fixture(app.services.budget, runtime, 3072, 2304).use { seven ->
            val imported = seven.ingest()
            val graph = checkNotNull(seven.graph)
            val page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            val settings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(imported.pageId, OutputSpec(PixelSize(3072, 2304), RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)),
            )
            val exports = graph.store.albumExports
            val request = NamedExportRequest()
            val ticket = graph.store.withDefaultSourceRead { loan ->
                val encoder = AlbumArtifactEncoder.withAppearance(
                    File(seven.root, "7mp-classical-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                    seven.budget, null, runtime, { false },
                )
                exports.exportDurably(graph.activation, imported.documentId, page.documentRevision, settings,
                    AlbumArtifactEncoder.PROFILE, encoder, loan, request) {}
                checkNotNull(request.ticket)
            }
            val ready = exports.reopen(ticket)
            exports.copy(ready) { input, _ ->
                val jpeg = checkNotNull(BitmapFactory.decodeStream(input))
                try { assertEquals(PixelSize(3072, 2304), PixelSize(jpeg.width, jpeg.height)) } finally { jpeg.recycle() }
            }
            evidence("7mp-classical-ok")
        }
    }

    @Test fun providerZipExportsAndPdfUsesTheGlobalProfileGate() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        Fixture(app.services.budget, runtime).use { fixture ->
            val imported = fixture.ingestMany(3)
            val graph = checkNotNull(fixture.graph)
            val pages = imported.map { graph.store.editablePages.load(it.documentId, it.pageId) }
            val zipPages = pages.take(2)
            val changes = zipPages.map { BatchRecipeChange(it.pageId, it.recipeRevision, Recipe(
                geometry = GeometryRecipe.None(it.recipe.geometry.source), appearance = mediumAppearance(),
            )) }
            val batch = graph.store.documents.applyBatchRecipes(pages.first().documentId, pages.first().documentRevision, changes)
            assertTrue("ZIP/PDF batch was refused: $batch", batch is DocumentMutationResult.Applied)
            val documentRevision = (batch as DocumentMutationResult.Applied).documentRevision
            val zipOutputs = zipPages.map { PageOutputSettings(it.pageId, OutputSpec(PixelSize(64, 48), RenderPurpose.EXPORT)) }
            val zipScope = AlbumExportScope("GCDRNet appearance persistence", listOf(1, 2))
            val exports = graph.store.albumExports

            val zipSettings = ExportSettings(ExportFormat.IMAGE_ZIP, zipOutputs, null,
                AlbumJpegQuality.BALANCED.settings, emptyList(), zipScope)
            val zipTicket = graph.store.withDefaultSourceRead { loan ->
                val encoder = AlbumArtifactEncoder.withAppearance(
                    File(fixture.root, "zip-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                    fixture.budget, null, runtime, { false },
                )
                val request = NamedExportRequest()
                exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, zipSettings,
                    AlbumArtifactEncoder.PROFILE, encoder, loan, request) {}
                checkNotNull(request.ticket)
            }
            val ready = exports.reopen(zipTicket)
            exports.copy(ready) { input, _ ->
                val entries = ArrayList<Pair<String, ByteArray>>()
                java.util.zip.ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entries += entry.name to zip.readBytes()
                    }
                }
                assertEquals(2, entries.size)
                for ((name, bytes) in entries) {
                    val jpeg = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    try { assertEquals(PixelSize(64, 48), PixelSize(jpeg.width, jpeg.height)) } finally { jpeg.recycle() }
                    assertTrue("ZIP entry is not a JPEG member: $name", name.endsWith(".jpg"))
                }
            }

            // A provider PDF is still refused by the data-layer provider freeze,
            // not by the PDF prepare lambda. The latter now allows the exact
            // verified assets for a future admitted PDF profile.
            val neuralPdf = ExportSettings(ExportFormat.PDF,
                listOf(PageOutputSettings(zipPages.first().pageId, OutputSpec(PixelSize(64, 48), RenderPurpose.EXPORT))),
                AlbumArtifactEncoder.PDF, null, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)))
            val neuralPdfFailure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "neural-pdf-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, neuralPdf,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, NamedExportRequest()) {}
                }
            }.exceptionOrNull()
            assertTrue("Neural PDF failed unusually: $neuralPdfFailure", neuralPdfFailure is RepositoryFailure)
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, (neuralPdfFailure as RepositoryFailure).error.code)
            assertEquals("export_provider_freeze_unavailable", neuralPdfFailure.error.safeMessageKey)

            // A classical PDF reaches the global measured-profile refusal.
            val classicalPage = pages[2]
            val classicalPdf = ExportSettings(ExportFormat.PDF,
                listOf(PageOutputSettings(classicalPage.pageId, OutputSpec(PixelSize(64, 48), RenderPurpose.EXPORT))),
                AlbumArtifactEncoder.PDF, null, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(3)))
            val classicalPdfFailure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "classical-pdf-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, classicalPdf,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, NamedExportRequest()) {}
                }
            }.exceptionOrNull()
            assertTrue("Classical PDF failed unusually: $classicalPdfFailure", classicalPdfFailure is RepositoryFailure)
            assertEquals(OperationErrorCode.RESOURCE_LIMIT, (classicalPdfFailure as RepositoryFailure).error.code)
            assertEquals("export_pdf_profile_unavailable", classicalPdfFailure.error.safeMessageKey)
            assertEquals(mediumAppearance(),
                graph.store.editablePages.load(imported.first().documentId, imported.first().pageId).recipe.appearance)
            evidence("zip-pdf-boundary-ok")
        }
    }

    @Test fun providerZipPostFreezeFailureRetiresPins() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        Fixture(app.services.budget, runtime).use { fixture ->
            val imported = fixture.ingestMany(2)
            val graph = checkNotNull(fixture.graph)
            val pages = imported.map { graph.store.editablePages.load(it.documentId, it.pageId) }
            val changes = pages.map { BatchRecipeChange(it.pageId, it.recipeRevision, Recipe(
                geometry = GeometryRecipe.None(it.recipe.geometry.source), appearance = mediumAppearance(),
            )) }
            val batch = graph.store.documents.applyBatchRecipes(pages.first().documentId, pages.first().documentRevision, changes)
            assertTrue("Post-freeze batch was refused: $batch", batch is DocumentMutationResult.Applied)
            val documentRevision = (batch as DocumentMutationResult.Applied).documentRevision
            val settings = ExportSettings(
                ExportFormat.IMAGE_ZIP,
                pages.map { PageOutputSettings(it.pageId, OutputSpec(PixelSize(64, 48), RenderPurpose.EXPORT)) },
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1, 2)),
            )
            val exports = graph.store.albumExports
            val model = File(app.noBackupFilesDir, "appearance-models").walkTopDown()
                .singleOrNull { it.isFile && it.name.startsWith("gcdrnet-gcnet-v1-") }
                ?: error("GC model file is absent")

            // A: admission-stage failure (the original witness).
            val request = NamedExportRequest()
            val failure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val real = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "post-freeze"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    val encoder = FailAfterFreezeEncoder(real) {
                        (runtime as AutoCloseable).close()
                        assertTrue("GC model could not be removed after freeze", model.delete())
                    }
                    exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, request) {}
                }
            }.exceptionOrNull()
            assertTrue("Post-freeze provider ZIP failed unusually: $failure", failure is RepositoryFailure)
            val ticket = checkNotNull(request.ticket)
            assertEquals(NamedExportDisposition.FAILED, exports.status(ticket))
            assertEquals("FAILED", jobState(fixture, ticket))
            assertEquals(2, pinCount(fixture, ticket))
            assertEquals(2, sourcePinCount(fixture, ticket))
            assertTrue("Terminal retirement was refused", exports.retireTerminal(ticket))
            assertEquals(0, pinCount(fixture, ticket))
            assertEquals(0, sourcePinCount(fixture, ticket))
            assertEquals("EXPIRED", snapshotState(fixture, ticket))
            assertEquals("FAILED", jobState(fixture, ticket))
            assertEquals(changes[0].recipe, graph.store.editablePages.load(imported.first().documentId, imported.first().pageId).recipe)
            runtime.importModel({}) { shellStream(instrumentation, "/data/local/tmp/gcdrnet-$id/gcdrnet_gcnet_sim.onnx") }
            assertEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())

            // B: failure after assembly.acquire, with a real attempt and lease.
            val source = pages.first().sourceId.value
            val baseSourceRefs = sourceReferenceCount(fixture, source)
            val afterRequest = NamedExportRequest()
            val afterFailure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val real = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "after-acquire"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, FailAfterAcquireEncoder(real), loan, afterRequest) {}
                }
            }.exceptionOrNull()
            assertTrue("After-acquire provider ZIP failed unusually: $afterFailure", afterFailure is RepositoryFailure)
            val afterTicket = checkNotNull(afterRequest.ticket)
            val afterLease = jobAttemptAndLease(fixture, afterTicket)
            assertTrue("After-acquire failure must retain a started attempt: $afterLease", afterLease.first >= 1)
            assertNull("After-acquire FAILED job must release its lease owner: $afterLease", afterLease.second)
            assertNull("After-acquire FAILED job must release its lease deadline: $afterLease", afterLease.third)
            assertEquals(NamedExportDisposition.FAILED, exports.status(afterTicket))
            assertEquals("FAILED", jobState(fixture, afterTicket))
            assertEquals(2, pinCount(fixture, afterTicket))
            assertEquals(2, sourcePinCount(fixture, afterTicket))
            assertEquals(baseSourceRefs + 1, sourceReferenceCount(fixture, source))
            assertTrue("After-acquire terminal retirement was refused", exports.retireTerminal(afterTicket))
            assertEquals(0, pinCount(fixture, afterTicket))
            assertEquals(0, sourcePinCount(fixture, afterTicket))
            assertEquals(0, exportPageCount(fixture, afterTicket))
            assertEquals(baseSourceRefs, sourceReferenceCount(fixture, source))
            assertEquals(baseSourceRefs, sourceRowRefCount(fixture, source))
            assertEquals("EXPIRED", snapshotState(fixture, afterTicket))
            assertEquals("FAILED", jobState(fixture, afterTicket))
            assertEquals("FAILED", journalState(fixture, afterTicket))
            assertFalse("Second terminal retirement must be refused", exports.retireTerminal(afterTicket))

            // C: cancel after the staged write has started, then terminal retire.
            val cancelBaseRefs = sourceReferenceCount(fixture, source)
            val cancelRequest = NamedExportRequest()
            val cancelFailure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val real = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "staged-cancel"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, CancelDuringWriteEncoder(real, cancelRequest), loan, cancelRequest) {}
                }
            }.exceptionOrNull()
            assertTrue("Staged-write cancel did not surface cancellation: $cancelFailure", cancelFailure is CancellationException)
            val cancelTicket = checkNotNull(cancelRequest.ticket)
            val cancelLease = jobAttemptAndLease(fixture, cancelTicket)
            assertTrue("Staged-write cancel must retain a started attempt: $cancelLease", cancelLease.first >= 1)
            assertNull("CANCELED job must release its lease owner: $cancelLease", cancelLease.second)
            assertNull("CANCELED job must release its lease deadline: $cancelLease", cancelLease.third)
            assertEquals(NamedExportDisposition.CANCELED, exports.status(cancelTicket))
            assertEquals("CANCELED", jobState(fixture, cancelTicket))
            assertEquals(2, pinCount(fixture, cancelTicket))
            assertEquals(2, sourcePinCount(fixture, cancelTicket))
            assertEquals(cancelBaseRefs + 1, sourceReferenceCount(fixture, source))
            assertTrue("Staged-write terminal retirement was refused", exports.retireTerminal(cancelTicket))
            assertEquals(0, pinCount(fixture, cancelTicket))
            assertEquals(0, sourcePinCount(fixture, cancelTicket))
            assertEquals(0, exportPageCount(fixture, cancelTicket))
            assertEquals(cancelBaseRefs, sourceReferenceCount(fixture, source))
            assertEquals(cancelBaseRefs, sourceRowRefCount(fixture, source))
            assertEquals("EXPIRED", snapshotState(fixture, cancelTicket))
            assertEquals("CANCELED", jobState(fixture, cancelTicket))
            assertEquals("CANCELED", journalState(fixture, cancelTicket))
            assertFalse("Second staged-cancel retirement must be refused", exports.retireTerminal(cancelTicket))

            // D: durable discovery replaces an in-memory ticket lost at process death.
            val orphanRequest = NamedExportRequest()
            val orphanFailure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val real = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "orphan"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, FailAfterAcquireEncoder(real), loan, orphanRequest) {}
                }
            }.exceptionOrNull()
            assertTrue("Orphan discovery failure was not typed: $orphanFailure", orphanFailure is RepositoryFailure)
            assertTrue("Durable orphan sweep did not retire the terminal job", exports.retireTerminalOrphans(graph.activation) >= 1)
            assertEquals(0, pinCount(fixture, checkNotNull(orphanRequest.ticket)))
            assertEquals("EXPIRED", snapshotState(fixture, checkNotNull(orphanRequest.ticket)))
            assertEquals(0, exports.retireTerminalOrphans(graph.activation))

            // E: a retryable failure keeps its attempt/lease and a RETRYABLE
            // journal. A later cancellation must close that journal and make the
            // started terminal job retirable.
            val retryRequest = NamedExportRequest()
            val retryBaseRefs = sourceReferenceCount(fixture, source)
            val retryFailure = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val real = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "retryable"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.first().documentId, documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, RetryableAfterAcquireEncoder(real), loan, retryRequest) {}
                }
            }.exceptionOrNull()
            assertTrue("Retryable failure was not typed: $retryFailure", retryFailure is RepositoryFailure)
            val retryTicket = checkNotNull(retryRequest.ticket)
            assertEquals("RETRYABLE", jobState(fixture, retryTicket))
            val retryLease = jobAttemptAndLease(fixture, retryTicket)
            assertTrue("Retryable failure must retain a started attempt: $retryLease", retryLease.first >= 1)
            assertTrue("Retryable failure must retain its owner proof: $retryLease", retryLease.second != null)
            assertEquals("RETRYABLE", journalState(fixture, retryTicket))
            assertEquals(NamedExportDisposition.CANCELED, exports.settleCancellation(retryTicket))
            assertEquals("CANCELED", jobState(fixture, retryTicket))
            val retryCanceledLease = jobAttemptAndLease(fixture, retryTicket)
            assertNull("Cancellation must clear the retryable lease owner: $retryCanceledLease", retryCanceledLease.second)
            assertNull("Cancellation must clear the retryable lease deadline: $retryCanceledLease", retryCanceledLease.third)
            assertEquals("CANCELED", journalState(fixture, retryTicket))
            assertEquals(retryBaseRefs + 1, sourceReferenceCount(fixture, source))
            assertTrue("Retryable-cancel terminal retirement was refused", exports.retireTerminal(retryTicket))
            assertEquals(0, pinCount(fixture, retryTicket))
            assertEquals(0, sourcePinCount(fixture, retryTicket))
            assertEquals(0, exportPageCount(fixture, retryTicket))
            assertEquals(retryBaseRefs, sourceReferenceCount(fixture, source))
            assertEquals(retryBaseRefs, sourceRowRefCount(fixture, source))
            assertEquals("EXPIRED", snapshotState(fixture, retryTicket))
            assertEquals("CANCELED", jobState(fixture, retryTicket))
            assertFalse("Second retryable-cancel retirement must be refused", exports.retireTerminal(retryTicket))

            runtime.importModel({}) { shellStream(instrumentation, "/data/local/tmp/gcdrnet-$id/gcdrnet_gcnet_sim.onnx") }
            assertEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())
            evidence("zip-post-freeze-retire-ok")
            evidence("zip-after-acquire-retire-ok")
            evidence("zip-staged-cancel-retire-ok")
            evidence("zip-orphan-sweep-ok")
            evidence("zip-retryable-cancel-retire-ok")
        }
    }

    @Test fun ordinarySafeFailureMatrix() = runBlocking {
        val app = application()
        val runtime = runtime(app)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString("gcdrnetFixture"))
        Fixture(app.services.budget, runtime).use { fixture ->
            val imported = fixture.ingest()
            val graph = checkNotNull(fixture.graph)
            val page = graph.store.editablePages.load(imported.documentId, imported.pageId)
            val recipe = Recipe(geometry = GeometryRecipe.None(page.recipe.geometry.source), appearance = mediumAppearance())
            val saved = graph.store.documents.saveRecipe(imported.pageId, page.recipeRevision, recipe)
            assertTrue("Safe-failure recipe save was refused: $saved", saved is SaveRecipeResult.Saved)
            val savedRevision = (saved as SaveRecipeResult.Saved).recipeRevision
            val documentRevision = saved.documentRevision

            val settings = ExportSettings(
                ExportFormat.JPEG,
                listOf(PageOutputSettings(imported.pageId, OutputSpec(PixelSize(64, 48), RenderPurpose.EXPORT))),
                null, AlbumJpegQuality.BALANCED.settings, emptyList(),
                AlbumExportScope("GCDRNet appearance persistence", listOf(1)),
            )
            val exports = graph.store.albumExports
            val canceled = NamedExportRequest()
            val aborted = runCatching {
                graph.store.withDefaultSourceRead { loan ->
                    val encoder = AlbumArtifactEncoder.withAppearance(
                        File(fixture.root, "cancel-parts"), loan, graph.sourceRenderer.usingDefaultSource(loan),
                        fixture.budget, null, runtime, { false },
                    )
                    exports.exportDurably(graph.activation, imported.documentId, documentRevision, settings,
                        AlbumArtifactEncoder.PROFILE, encoder, loan, canceled) { ticket ->
                        assertEquals(1, pinCount(fixture, ticket))
                        canceled.requestCancel()
                        throw CancellationException("cancel after freeze")
                    }
                }
            }.exceptionOrNull()
            assertTrue("Export cancellation was not observed: $aborted", aborted is CancellationException)
            val ticket = checkNotNull(canceled.ticket)
            assertEquals(NamedExportDisposition.CANCELED, exports.status(ticket))
            assertTrue(exports.retireUnstarted(ticket))
            assertEquals(0, pinCount(fixture, ticket))
            assertTrue("Page was lost after canceled export", graph.store.editablePages.load(imported.documentId, imported.pageId).recipe == recipe)

            val two = fixture.ingestMany(2)
            val pages = two.map { graph.store.editablePages.load(it.documentId, it.pageId) }
            val before = pages.map { it.recipe }
            val changes = pages.map { BatchRecipeChange(it.pageId, it.recipeRevision, Recipe(
                geometry = GeometryRecipe.None(it.recipe.geometry.source), appearance = mediumAppearance(),
            )) }
            val stale = graph.store.documents.applyBatchRecipes(pages.first().documentId, pages.first().documentRevision + 1, changes)
            assertTrue("Stale batch was not refused: $stale", stale !is DocumentMutationResult.Applied)
            assertEquals(before, two.map { graph.store.editablePages.load(it.documentId, it.pageId).recipe })
            val applied = graph.store.documents.applyBatchRecipes(pages.first().documentId, pages.first().documentRevision, changes)
            assertTrue("Batch apply was refused: $applied", applied is DocumentMutationResult.Applied)
            val appliedResult = applied as DocumentMutationResult.Applied
            val undoId = checkNotNull(appliedResult.undoId)
            val undone = graph.store.documents.undoDocumentEdit(undoId, appliedResult.documentRevision)
            assertTrue("Batch Undo was refused: $undone", undone is DocumentMutationResult.Applied)
            assertEquals(before, two.map { graph.store.editablePages.load(it.documentId, it.pageId).recipe })

            val model = File(app.noBackupFilesDir, "appearance-models").walkTopDown()
                .singleOrNull { it.isFile && it.name.startsWith("gcdrnet-gcnet-v1-") }
                ?: error("GC model file is absent")
            (runtime as AutoCloseable).close()
            assertTrue(model.delete())
            assertEquals(ProviderAppearanceRuntime.Availability.NEEDS_MODEL, runtime.availability())
            graph.renderer.render(previewRequest(graph, imported, recipe)).use { unavailable ->
                assertEquals(RenderStatus.UNAVAILABLE, unavailable.status)
                assertNull(unavailable.image)
                assertTrue("Missing model did not produce the clean provider refusal: ${unavailable.warnings}",
                    unavailable.warnings.contains("gcdr_model_unavailable"))
            }
            fixture.reopen()
            val reopened = checkNotNull(fixture.graph).store.editablePages.load(imported.documentId, imported.pageId)
            assertEquals(recipe, reopened.recipe)
            assertTrue(runCatching {
                runtime.importModel({}) { ByteArrayInputStream(ByteArray(64)) }
            }.isFailure)
            assertNotEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())
            runtime.importModel({}) { shellStream(instrumentation, "/data/local/tmp/gcdrnet-$id/gcdrnet_gcnet_sim.onnx") }
            assertEquals(ProviderAppearanceRuntime.Availability.READY, runtime.availability())
            checkNotNull(fixture.graph).renderer.render(previewRequest(checkNotNull(fixture.graph), imported, recipe)).use {
                assertEquals(RenderStatus.OK, it.status)
            }
            evidence("safe-failure-ok")
        }
    }

    private class FailAfterAcquireEncoder(
        private val delegate: NamedAlbumExports.Encoder,
    ) : NamedAlbumExports.Encoder {
        override suspend fun check(snapshot: ExportSnapshot): OperationError? = delegate.check(snapshot)
        override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact =
            throw RepositoryFailure(OperationError(OperationErrorCode.PROCESSING_FAILED, true,
                "synthetic_after_acquire", snapshot.documentId.value))
    }

    private class RetryableAfterAcquireEncoder(
        private val delegate: NamedAlbumExports.Encoder,
    ) : NamedAlbumExports.Encoder {
        override suspend fun check(snapshot: ExportSnapshot): OperationError? = delegate.check(snapshot)
        override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact =
            throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true,
                "synthetic_retryable_after_acquire", snapshot.documentId.value))
    }

    /** Cancel only after the data owner has acquired the named lease and staged bytes. */
    private class CancelDuringWriteEncoder(
        private val delegate: NamedAlbumExports.Encoder,
        private val request: NamedExportRequest,
    ) : NamedAlbumExports.Encoder {
        override suspend fun check(snapshot: ExportSnapshot): OperationError? = delegate.check(snapshot)
        override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact {
            val prepared = delegate.prepare(snapshot)
            return object : NamedAlbumExports.PreparedArtifact {
                override fun write(sink: java.io.OutputStream, checkpoint: () -> Unit) {
                    sink.write(byteArrayOf(1, 2, 3, 4))
                    sink.flush()
                    request.requestCancel()
                    throw CancellationException("cancel during staged write")
                }
                override fun verify(closed: File, checkpoint: () -> Unit) = prepared.verify(closed, checkpoint)
                override fun close() = prepared.close()
            }
        }
    }

    private class FailAfterFreezeEncoder(
        private val delegate: NamedAlbumExports.Encoder,
        private val fail: () -> Unit,
    ) : NamedAlbumExports.Encoder {
        private var fired = false
        override suspend fun check(snapshot: ExportSnapshot): OperationError? {
            val result = delegate.check(snapshot)
            if (result == null && !fired) { fired = true; fail() }
            return result
        }
        override suspend fun prepare(snapshot: ExportSnapshot): NamedAlbumExports.PreparedArtifact =
            delegate.prepare(snapshot)
    }

    private data class PreviewRun(
        val byteCount: Int,
        val millis: Long,
        val pss: Long,
        val vmHwm: Long,
        val pssDelta: Long,
        val vmHwmDelta: Long,
        val status: RenderStatus,
        val stageId: String?,
        val stages: List<String>,
    )

    private data class ExportRun(
        val bytes: Long,
        val prepareMillis: Long,
        val readbackMillis: Long,
        val pss: Long,
        val vmHwm: Long,
        val pssDelta: Long,
        val vmHwmDelta: Long,
        val budgetPeak: Long,
    )

    /** Whole-process snapshot. Deltas from an idle app baseline isolate the render from test-only buffers. */
    private data class Memory(val pss: Long, val vmHwm: Long, val budgetPeak: Long = 0)

    private fun memory(): Memory {
        val info = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(info)
        return Memory(info.totalPss * 1024L, vmHwm())
    }

    /**
     * Sample the whole process during the export so the peak is captured before
     * render/encoder ownership is released. The production ledger high-water is
     * sampled separately from the process PSS so an app-only pass cannot be
     * inferred from the kernel/process measurement alone.
     */
    private inner class MemorySampler(
        private val budget: ImageAllocationBudget,
        private val intervalMillis: Long = 20,
    ) {
        private val running = AtomicBoolean(true)
        private val peakPss = AtomicLong(0)
        private val peakVmHwm = AtomicLong(0)
        private val peakBudget = AtomicLong(0)
        private val samples = AtomicLong(0)
        private val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        private val thread = Thread {
            try {
                while (running.get()) {
                    val sample = memory()
                    if (sample.pss > peakPss.get()) peakPss.set(sample.pss)
                    if (sample.vmHwm > peakVmHwm.get()) peakVmHwm.set(sample.vmHwm)
                    val used = budget.usedBytes
                    if (used > peakBudget.get()) peakBudget.set(used)
                    samples.incrementAndGet()
                    try { Thread.sleep(intervalMillis) } catch (_: InterruptedException) { break }
                }
            } catch (failure: Throwable) {
                this.failure.set(failure)
            }
        }
        fun start() { thread.isDaemon = true; thread.start() }
        fun stop(): Memory {
            running.set(false)
            thread.interrupt()
            thread.join(1000)
            failure.get()?.let { throw AssertionError("Memory sampler failed", it) }
            check(samples.get() > 0) { "Memory sampler took no sample" }
            check(!thread.isAlive) { "Memory sampler did not stop" }
            return Memory(peakPss.get(), peakVmHwm.get(), peakBudget.get())
        }
    }

    private fun previewRequest(graph: ApplicationImports, imported: IngestResult.Committed, recipe: Recipe): RenderRequest =
        RenderRequest(imported.sourceId.value, recipe.geometry.source.sourcePixelHash, imported.pageId.value, 1,
            recipe, OutputSpec(PixelSize(64, 48), RenderPurpose.PREVIEW), 1, null, FallbackPolicy.FAIL)

    private suspend fun preview(graph: ApplicationImports, page: app.pristinepage.data.model.EditablePage,
        name: String, output: File, baseline: Memory): PreviewRun {
        val request = RenderRequest(page.sourceId.value, page.recipe.geometry.source.sourcePixelHash, page.pageId.value,
            page.recipeRevision, page.recipe, OutputSpec(PixelSize(1024, 768), RenderPurpose.PREVIEW), 1, null, FallbackPolicy.FAIL)
        val started = System.nanoTime()
        return graph.renderer.render(request).use { result ->
            val image = result.image
            if (image == null) {
                val detail = "preview $name failed status=${result.status} budget=${graph.budget.capacityBytes} " +
                    "stages=${result.stages.map { "${it.stageId}:${it.outcome}" }}"
                File(output, "$name-failure.txt").writeText(detail + "\n")
                error(detail)
            }
            val millis = (System.nanoTime() - started) / 1_000_000
            // Measure the app's complete render result before copying it into a
            // test-owned array or converting it to a PNG. The fixture bitmap was
            // recycled before this baseline; quality buffers do not exist yet.
            val peak = memory()
            val bytes = image.toPackedByteArray()
            File(output, "$name.png").writeBytes(png(bytes, 1024, 768))
            PreviewRun(bytes.size, millis, peak.pss, peak.vmHwm,
                (peak.pss - baseline.pss).coerceAtLeast(0), (peak.vmHwm - baseline.vmHwm).coerceAtLeast(0),
                result.status, result.stages.singleOrNull { it.stageId == "gcdr_gc" }?.stageId,
                result.stages.map { it.stageId })
        }
    }

    private fun png(rgb: ByteArray, width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(width * height)
            for (i in pixels.indices) {
                val o = i * 3
                pixels[i] = (0xff shl 24) or ((rgb[o].toInt() and 255) shl 16) or
                    ((rgb[o + 1].toInt() and 255) shl 8) or (rgb[o + 2].toInt() and 255)
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            return ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun vmHwm(): Long = File("/proc/self/status").useLines { lines ->
        lines.firstOrNull { it.startsWith("VmHWM:") }?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.times(1024) ?: 0L
    }

    /** Reset the kernel's peak-RSS high-water so a prior large test does not inflate this test's process check. */
    private fun resetVmHwm(): Long {
        val before = vmHwm()
        val written = runCatching { File("/proc/self/clear_refs").writeText("5\n") }
        assertTrue("clear_refs failed: $written", written.isSuccess)
        val after = vmHwm()
        assertTrue("VmHWM did not reset: before=$before after=$after", after in 1..before)
        return after
    }

    private fun pinCount(fixture: Fixture, ticket: app.pristinepage.data.repository.NamedExportTicket): Int =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val snapshot = db.rawQuery("SELECT snapshotId FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                check(it.moveToFirst()); it.getString(0)
            }
            db.rawQuery("SELECT COUNT(*) FROM AssetPin WHERE ownerType='EXPORT_PAGE' AND ownerId LIKE ?",
                arrayOf("export-page-v1/$snapshot/%")).use { check(it.moveToFirst()); it.getInt(0) }
        }

    private fun jobAttemptAndLease(fixture: Fixture,
        ticket: app.pristinepage.data.repository.NamedExportTicket): Triple<Long, String?, Long?> =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT attempt,leaseOwner,leaseUntil FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                check(it.moveToFirst())
                Triple(it.getLong(0), if (it.isNull(1)) null else it.getString(1), if (it.isNull(2)) null else it.getLong(2))
            }
        }

    private fun exportPageCount(fixture: Fixture,
        ticket: app.pristinepage.data.repository.NamedExportTicket): Int =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM ExportPage WHERE snapshotId=(SELECT snapshotId FROM Job WHERE jobId=?)",
                arrayOf(ticket.jobId.value)).use { check(it.moveToFirst()); it.getInt(0) }
        }

    private fun sourceReferenceCount(fixture: Fixture, sourceId: String): Int =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM SourceReference WHERE sourceId=?", arrayOf(sourceId)).use {
                check(it.moveToFirst()); it.getInt(0)
            }
        }

    private fun sourceRowRefCount(fixture: Fixture, sourceId: String): Int =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT refCount FROM Source WHERE sourceId=?", arrayOf(sourceId)).use {
                check(it.moveToFirst()); it.getInt(0)
            }
        }

    private fun journalState(fixture: Fixture,
        ticket: app.pristinepage.data.repository.NamedExportTicket): String? =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT state FROM FileTransaction WHERE kind='EXPORT' AND ownerId=?",
                arrayOf("named-album-v1:${ticket.jobId.value}")).use {
                if (!it.moveToFirst()) null else it.getString(0)
            }
        }

    private fun sourcePinCount(fixture: Fixture, ticket: app.pristinepage.data.repository.NamedExportTicket): Int =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val snapshot = db.rawQuery("SELECT snapshotId FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                check(it.moveToFirst()); it.getString(0)
            }
            db.rawQuery("SELECT COUNT(*) FROM SourceReference WHERE ownerType='EXPORT_PAGE' AND ownerId LIKE ?",
                arrayOf("export-page-v1/$snapshot/%")).use { check(it.moveToFirst()); it.getInt(0) }
        }

    private fun snapshotState(fixture: Fixture, ticket: app.pristinepage.data.repository.NamedExportTicket): String =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val snapshot = db.rawQuery("SELECT snapshotId FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                check(it.moveToFirst()); it.getString(0)
            }
            db.rawQuery("SELECT state FROM ExportSnapshot WHERE snapshotId=?", arrayOf(snapshot)).use {
                check(it.moveToFirst()); it.getString(0)
            }
        }

    private fun jobState(fixture: Fixture, ticket: app.pristinepage.data.repository.NamedExportTicket): String =
        SQLiteDatabase.openDatabase(fixture.databasePath(), null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT state FROM Job WHERE jobId=?", arrayOf(ticket.jobId.value)).use {
                check(it.moveToFirst()); it.getString(0)
            }
        }

    private fun fixturePng(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(width)
            for (y in 0 until height) {
                val fy = y.toDouble() / height
                for (x in 0 until width) {
                    val fx = x.toDouble() / width
                    var r = 235; var g = 235; var b = 235
                    if (fx > 0.75) { val f = 1.0 - 0.35 * (fx - 0.75) / 0.25; r = (r * f).toInt(); g = (g * f).toInt(); b = (b * f).toInt() }
                    if (fx in 0.25..0.35 && fy in 0.15..0.25) { r = 190; g = 190; b = 190 }
                    if (fx in 0.25..0.35 && fy in 0.35..0.45) { r = 40; g = 40; b = 40 }
                    if (fx in 0.55..0.65 && fy in 0.15..0.25) { r = 200; g = 80; b = 80 }
                    row[x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                }
                bitmap.setPixels(row, 0, width, 0, y, width, 1)
            }
            return ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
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
        val png: ByteArray = if (width == 4000 && height == 3000) ordinary12MpPng(width, height) else Bitmap.createBitmap(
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


private fun ordinary12MpPng(width: Int, height: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val row = IntArray(width)
        for (y in 0 until height) {
            val fy = y.toDouble() / height
            for (x in 0 until width) {
                val fx = x.toDouble() / width
                var r = 235; var g = 235; var b = 235
                if (fx > 0.75) {
                    val f = 1.0 - 0.35 * (fx - 0.75) / 0.25
                    r = (r * f).toInt(); g = (g * f).toInt(); b = (b * f).toInt()
                }
                if (fx in 0.25..0.35 && fy in 0.15..0.25) { r = 190; g = 190; b = 190 }
                if (fx in 0.25..0.35 && fy in 0.35..0.45) { r = 40; g = 40; b = 40 }
                if (fx in 0.55..0.65 && fy in 0.15..0.25) { r = 200; g = 80; b = 80 }
                row[x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        return ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
    } finally { bitmap.recycle() }
}
