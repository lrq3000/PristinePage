package app.pristinepage

import android.content.SharedPreferences
import app.pristinepage.ApplicationServices
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.BatchAutoProcessor
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.batch.BatchPageProgress
import app.pristinepage.batch.BatchPreviewAnalyzer
import app.pristinepage.batch.BatchRunResult
import app.pristinepage.batch.NeuralProbe
import app.pristinepage.batch.NeuralQuadProbe
import app.pristinepage.batch.OrientationMethod
import app.pristinepage.batch.OutlineMethod
import app.pristinepage.batch.ShapeMethod
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.capture.GuidedCorrectionDefaults
import app.pristinepage.capture.GuidedCorrectionPublication
import app.pristinepage.capture.GuidedAlbumPublication
import app.pristinepage.capture.GuidedIntakeOwner
import app.pristinepage.capture.GuidedMethodHandoff
import app.pristinepage.capture.SelectedAtelierCompletion
import app.pristinepage.capture.SelectedGuidedMethods
import app.pristinepage.capture.SelectedGuidedPublication
import app.pristinepage.capture.guidedShapePublicationMethod
import app.pristinepage.capture.withSkipRecovery
import app.pristinepage.core.image.ProtectionMask
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import kotlin.test.assertFailsWith
import java.io.InputStream
import app.pristinepage.core.recipe.ProviderReference
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.pipeline.StageRecord
import app.pristinepage.core.pipeline.ProviderIdentity
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticAppearance
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.AutomaticRecipeCodec
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.BatchRecipeChange
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.DocumentSummary
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.model.UndoId
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.design.CorrectionDefaultSettings
import app.pristinepage.design.BatchMethodDefaultSettings
import app.pristinepage.editor.BatchCorrectionProof
import app.pristinepage.editor.BatchEditViewModel
import app.pristinepage.editor.BatchEditOutcome
import app.pristinepage.editor.BatchEditSession
import app.pristinepage.editor.BatchHost
import app.pristinepage.editor.BatchLook
import app.pristinepage.editor.batchPreviewRequest
import app.pristinepage.editor.EditorActions
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorLooks
import app.pristinepage.editor.EditorSaveCandidate
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.GuidedCorrectionCheckpoint
import app.pristinepage.editor.GuidedEditorActions
import app.pristinepage.editor.GuidedShapeCheckpoint
import app.pristinepage.editor.SelectedEditorActions
import app.pristinepage.editor.ShapePoint
import app.pristinepage.editor.canDiscardDraft
import app.pristinepage.editor.shapeBlocksApply
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.image.render.ClassicalRecipeAdmission
import app.pristinepage.image.render.GeometryEngine
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorAutomaticChoiceTest {
    private val document = DocumentId("00000000-0000-0000-0000-000000000001")
    private val pageId = PageId("00000000-0000-0000-0000-000000000002")
    private val sourceId = SourceId("00000000-0000-0000-0000-000000000003")
    private val binding = SourceBinding("a".repeat(64), PixelSize(3, 2), "fixture-srgb-v1")
    private val recipe = Recipe(geometry = GeometryRecipe.None(binding))
    private val page = EditablePage(document, 5, pageId, sourceId, 7, RecipeCodec.hash(recipe), recipe)

    internal class PreferenceFile(val values: MutableMap<String, String> = mutableMapOf()) {
        var refuseWrites = false
        val correctionWrites = mutableListOf<String>()
        val shapeWrites = mutableListOf<String>()

        fun reopen(): AutomaticRecipePreferences {
            val storage = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
                arrayOf(SharedPreferences::class.java)) { _, method, args ->
                when (method.name) {
                    "getString" -> values[args[0]] ?: args[1]
                    "edit" -> {
                        check(!refuseWrites)
                        val staged = mutableMapOf<String, String>()
                        val removed = mutableSetOf<String>()
                        Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                            arrayOf(SharedPreferences.Editor::class.java)) { editor, call, fields ->
                            when (call.name) {
                                "putString" -> editor.also { staged[fields[0] as String] = fields[1] as String }
                                "remove" -> editor.also { removed += fields[0] as String }
                                "apply" -> {
                                    removed.forEach(values::remove)
                                    values.putAll(staged)
                                    staged["confirmed-correction-v1"]?.let(correctionWrites::add)
                                    staged["confirmed-shape-v1"]?.let(shapeWrites::add)
                                }
                                else -> error("Unexpected preference write: ${call.name}")
                            }
                        }
                    }
                    else -> error("Unexpected preference call: ${method.name}")
                }
            } as SharedPreferences
            return AutomaticRecipePreferences(storage)
        }
    }

    private val legacyBatch = AutomaticRecipe(
        geometry = AutomaticGeometryChoice.NEURAL_DOC_QUAD,
        appearance = AutomaticAppearance(selected = AppearanceRecipe.PaperGainV1(target = 251, strength = .23)),
    )
    private val legacyBatchBytes get() = AutomaticRecipeCodec.encode(legacyBatch).decodeToString()
    private val detected = QuadPx(PointPx(.1, .2), PointPx(.8, .1), PointPx(.9, .8), PointPx(.2, .9))

    private suspend fun processNextBatch(
        file: PreferenceFile,
        probe: NeuralProbe = NeuralProbe(true, detected),
        reject: (Recipe) -> Boolean = { false },
        progress: (BatchPageProgress) -> Unit = {},
    ): Pair<BatchRunResult, List<Recipe>> {
        val source = binding.copy(sourceSize = PixelSize(160, 160))
        val incoming = Recipe(geometry = GeometryRecipe.None(source, outputQuarterTurns = 2))
        val fresh = page.copy(recipe = incoming, recipeHash = RecipeCodec.hash(incoming))
        val defaults = file.reopen().batchDefaults()
        val attempts = mutableListOf<Recipe>()
        val analyzer = BatchPreviewAnalyzer(
            render = { _, request ->
                val size = request.output.size
                val raster = RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3) { -1 })
                RenderResult(request, RenderStatus.OK, raster, emptyList(), emptyList())
            },
            neural = NeuralQuadProbe { probe },
        )
        val checkpoint = RecipeCheckpoint { current, candidate ->
            assertEquals(source, candidate.geometry.source)
            attempts += candidate
            if (reject(candidate)) SaveRecipeResult.Rejected(
                OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "gcdr_model_unavailable", current.pageId.value),
            ) else SaveRecipeResult.Saved(current.pageId, current.recipeRevision + 1, 6, RecipeCodec.hash(candidate))
        }
        val result = BatchAutoProcessor(listOf(fresh), defaults.recipe, analyzer, checkpoint,
            correctionMethod = defaults.correction, report = progress).process()
        return result to attempts
    }

    @Test fun shapeChoiceReopensIndependentlyAndOnlyStoresAMethodId() {
        val initial = mapOf("automatic-recipe-v1" to legacyBatchBytes, "confirmed-orientation-v1" to "photo-only",
            "confirmed-outline-v1" to "doc-quad", "confirmed-correction-v1" to "gray")
        val file = PreferenceFile(initial.toMutableMap())
        val before = file.reopen().batchDefaults()
        assertEquals(ShapeMethod.PERSPECTIVE, before.shape)
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectShape(ShapeMethod.CLASSICAL_CURVE))
        assertEquals(initial + ("confirmed-shape-v1" to "classical-curve"), file.values)
        assertEquals(before.copy(shape = ShapeMethod.CLASSICAL_CURVE), file.reopen().batchDefaults())
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectShape(ShapeMethod.PERSPECTIVE))
        assertEquals(before, file.reopen().batchDefaults())
        assertEquals(initial + ("confirmed-shape-v1" to "perspective"), file.values)
        file.values["confirmed-shape-v1"] = "future-shape"
        assertEquals(before, file.reopen().batchDefaults())
        assertEquals("future-shape", file.values["confirmed-shape-v1"])
    }

    @Test fun changingOnlyOrientationKeepsTheLegacyOutlineAndTunedCorrection() = runTest {
        val file = PreferenceFile(mutableMapOf("automatic-recipe-v1" to legacyBatchBytes))
        val (before, beforeRecipes) = processNextBatch(file)
        assertEquals(listOf(pageId), before.ocrRefusedPageIds)
        assertEquals(AutomaticRecipe.DEFAULT, PreferenceFile().reopen().batchDefaults().recipe)

        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectOrientation(OrientationMethod.PHOTO_ONLY))
        val (after, afterRecipes) = processNextBatch(file)
        assertEquals(listOf(pageId), after.ocrEligiblePageIds)
        assertEquals(beforeRecipes, afterRecipes)
        val framed = afterRecipes.single().geometry as GeometryRecipe.Perspective
        assertEquals(detected, framed.quad)
        assertEquals(0, framed.outputQuarterTurns)
        assertEquals(AppearanceRecipe.PaperGainV1(target = 251, strength = .23), afterRecipes.single().appearance)
        assertEquals(legacyBatchBytes, file.values["automatic-recipe-v1"])
        assertEquals("photo-only", file.values["confirmed-orientation-v1"])
        assertNull(file.reopen().correction())
    }

    @Test fun explicitWholeImageAndNoEnhancementOverrideOnlyTheirFields() = runTest {
        val file = PreferenceFile(mutableMapOf("automatic-recipe-v1" to legacyBatchBytes))
        val preferences = file.reopen()
        val settings = BatchMethodDefaultSettings(preferences)
        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        assertTrue(CorrectionDefaultSettings(preferences).select(EditorLookCard.NONE, neuralReady = false))
        val (result, attempts) = processNextBatch(file)
        assertEquals(listOf(pageId), result.ocrRefusedPageIds)
        assertTrue(attempts.single().geometry is GeometryRecipe.None)
        assertEquals(AppearanceRecipe.NoneV1, attempts.single().appearance)
        assertNull(attempts.single().binary)
        assertEquals("whole-image", file.values["confirmed-outline-v1"])
        assertEquals("none", file.values["confirmed-correction-v1"])
        assertEquals(legacyBatchBytes, file.values["automatic-recipe-v1"])

        assertTrue(settings.selectOutline(null, neuralReady = false))
        assertTrue(processNextBatch(file).second.single().geometry is GeometryRecipe.Perspective)
        assertEquals(AppearanceRecipe.NoneV1, processNextBatch(file).second.single().appearance)
    }

    @Test fun savedDocQuadSurvivesItsFallbackAndRecoversOnTheNextBatch() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val settings = BatchMethodDefaultSettings(preferences)
        assertTrue(settings.selectOrientation(OrientationMethod.PHOTO_ONLY))
        assertFalse(settings.selectOutline(OutlineMethod.DOC_QUAD, neuralReady = false))
        assertTrue(settings.selectOutline(OutlineMethod.DOC_QUAD, neuralReady = true))
        val notes = mutableListOf<BatchPageProgress>()
        val (missing, missingRecipes) = processNextBatch(file, NeuralProbe(false, null), progress = { notes += it })
        assertEquals(BatchPageNote.NEURAL_UNAVAILABLE, missing.pages.single().note)
        assertEquals(setOf(BatchPageNote.OUTLINE_WHOLE_IMAGE_FALLBACK), notes.last().fallbackNotes)
        assertTrue(missingRecipes.single().geometry is GeometryRecipe.None)
        assertEquals(listOf(pageId), missing.ocrEligiblePageIds)
        val (recovered, recoveredRecipes) = processNextBatch(file)
        assertNull(recovered.pages.single().note)
        assertEquals(detected, (recoveredRecipes.single().geometry as GeometryRecipe.Perspective).quad)
        assertEquals("doc-quad", file.values["confirmed-outline-v1"])
    }

    @Test fun confirmedNeuralCorrectionStartsAtCanonicalStrengthAndDoesNotLearnFromFallback() = runTest {
        val file = PreferenceFile(mutableMapOf(
            "automatic-recipe-v1" to legacyBatchBytes,
            "confirmed-correction-v1" to "neural-light",
        ))
        val notes = mutableListOf<BatchPageProgress>()
        val (missing, attempts) = processNextBatch(file,
            reject = { it.appearance is AppearanceRecipe.ProviderAppearanceV1 }, progress = { notes += it })
        assertEquals(.5, (attempts.first().appearance as? AppearanceRecipe.ProviderAppearanceV1)?.strength)
        assertEquals(AppearanceRecipe.NoneV1, attempts.last().appearance)
        assertEquals(attempts.first().geometry, attempts.last().geometry)
        assertEquals(listOf(pageId), missing.ocrRefusedPageIds)
        assertTrue(BatchPageNote.NO_ENHANCEMENT_FALLBACK in notes.last().fallbackNotes)
        assertEquals(.5, (processNextBatch(file).second.single().appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)
        assertEquals("neural-light", file.values["confirmed-correction-v1"])
        assertEquals(legacyBatchBytes, file.values["automatic-recipe-v1"])
    }

    private class Actions(private val page: EditablePage) : EditorActions {
        var result: suspend (PageId, Long, Recipe) -> SaveRecipeResult = { id, revision, recipe ->
            SaveRecipeResult.Saved(id, revision + 1, 6, RecipeCodec.hash(recipe))
        }
        override suspend fun load(documentId: DocumentId, pageId: PageId): EditablePage = page
        override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult =
            result(pageId, expectedRevision, recipe)
    }

    private class Renderer : RenderCoordinator {
        override suspend fun render(request: RenderRequest): RenderResult {
            val size = request.output.size
            return RenderResult(request, RenderStatus.OK,
                RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3) { 40 }),
                emptyList(), emptyList())
        }
    }

    private class HeldGrayRenderer(private val holdNonCooperative: Boolean = false) : RenderCoordinator {
        class Attempt(val request: RenderRequest) {
            val completion = CompletableDeferred<RenderStatus>()
            var canceled = false
            var released = false
        }

        private val ordinary = Renderer()
        val attempts = mutableListOf<Attempt>()

        override suspend fun render(request: RenderRequest): RenderResult {
            if (request.recipe.binary != BinaryRecipe.GrayscaleV1) return ordinary.render(request)
            val attempt = Attempt(request).also(attempts::add)
            val status = try {
                if (holdNonCooperative && request.recipeRevision > 7L) withContext(NonCancellable) {
                    attempt.completion.await()
                } else attempt.completion.await()
            } catch (canceled: CancellationException) {
                attempt.canceled = true
                throw canceled
            }
            if (status != RenderStatus.OK) return RenderResult(request, status, null, emptyList(), emptyList())
            val size = request.output.size
            return RenderResult(request, status,
                RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3)),
                emptyList(), emptyList(), AutoCloseable { attempt.released = true })
        }
    }

    private fun selectedActions(onAccepted: () -> Unit = {}): EditorActions = object : SelectedEditorActions {
        override val usesSelectedFolder = true
        override suspend fun load(documentId: DocumentId, pageId: PageId) = page
        override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult =
            error("Selected must use the exact save candidate")

        override suspend fun prepareSave(pageId: PageId, expectedRevision: Long, recipe: Recipe): EditorSaveCandidate {
            assertEquals(this@EditorAutomaticChoiceTest.pageId, pageId)
            assertEquals(page.recipeRevision, expectedRevision)
            return EditorSaveCandidate(SaveRecipeResult.Saved(pageId, 8, 6, RecipeCodec.hash(recipe)),
                onAccepted = onAccepted)
        }
    }

    private fun session(scope: kotlinx.coroutines.CoroutineScope, preferences: AutomaticRecipePreferences,
        actions: EditorActions = Actions(page), renderer: RenderCoordinator = Renderer(),
    ) =
        EditorSession(document.value, pageId.value, actions, renderer, scope,
            correctionPreferences = preferences)

    private val publicationGeneration = 3L
    private val reviewedGray = EditorLooks.select(recipe, "gray").let { page.copy(recipe = it, recipeHash = RecipeCodec.hash(it)) }

    private fun grayPublication(preferences: AutomaticRecipePreferences) =
        GuidedCorrectionPublication(preferences, EditorLookCard.GRAY, reviewedGray, publicationGeneration,
            preferences.beginCorrectionConfirmation())

    private fun publicationRequest(reviewed: EditablePage = reviewedGray): RenderRequest = RenderRequest(
        reviewed.sourceId.value, reviewed.recipe.geometry.source.sourcePixelHash, reviewed.pageId.value, reviewed.recipeRevision,
        reviewed.recipe, GeometrySizing.output(reviewed.recipe.geometry, RenderPurpose.PREVIEW, 1024),
        publicationGeneration, null, FallbackPolicy.FAIL,
    )

    private fun realCorrectionRenderer(): RenderCoordinator = object : RenderCoordinator {
        override suspend fun render(request: RenderRequest): RenderResult {
            val size = request.output.size
            val raster = RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3) { it.toByte() })
                .use { AppearanceEngine(ImageAllocationBudget(64L * 1024 * 1024)).render(it, request.recipe, null) {} }
            return RenderResult(request, RenderStatus.OK, raster.image, raster.stages, emptyList(), raster)
        }
    }

    private class GuidedPage(var page: EditablePage) {
        var refuse = false

        fun actions(carried: GuidedCorrectionCheckpoint? = null, retainShape: Boolean = false,
            carriedShape: GuidedShapeCheckpoint? = null, seed: ((EditablePage) -> Boolean)? = null,
        ) = object : GuidedEditorActions {
            override val retainGuidedCorrection = true
            override val initialGuidedCorrection = carried
            override val retainGuidedShape = retainShape
            override val initialGuidedShape = carriedShape
            override val claimGuidedCurveSeed = seed

            override suspend fun load(documentId: DocumentId, pageId: PageId) = page
            override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult {
                assertEquals(page.pageId, pageId)
                assertEquals(page.recipeRevision, expectedRevision)
                if (refuse) return SaveRecipeResult.Rejected(OperationError(OperationErrorCode.PROCESSING_FAILED, false, "draft_render_failed", pageId.value))
                return checkpoint(recipe)
            }
        }

        fun checkpoint(recipe: Recipe): SaveRecipeResult.Saved {
            page = page.copy(documentRevision = page.documentRevision + 1, recipeRevision = page.recipeRevision + 1,
                recipe = recipe, recipeHash = RecipeCodec.hash(recipe))
            return SaveRecipeResult.Saved(page.pageId, page.recipeRevision, page.documentRevision, page.recipeHash)
        }
    }

    private val shapeSource = SourceBinding("b".repeat(64), PixelSize(96, 96), "fixture-srgb-v1")
    private val frame = GeometryRecipe.Perspective(shapeSource,
        QuadPx(PointPx(.15, .15), PointPx(.85, .15), PointPx(.85, .85), PointPx(.15, .85)))
    private val suggestedCurve = GeometryRecipe.ManualCurveFourSides(shapeSource, frame.quad,
        topMidpoint = PointPx(.5, .18), bottomMidpoint = PointPx(.5, .88))
    private val framedPage get() = Recipe(geometry = frame).let { page.copy(recipeRevision = 1, recipe = it, recipeHash = RecipeCodec.hash(it)) }

    private class ShapeRenderer(
        private val beforeRender: suspend (RenderRequest) -> RenderStatus? = { null },
    ) : RenderCoordinator {
        private val budget = ImageAllocationBudget(16L * 1024 * 1024)
        val usedBytes get() = budget.usedBytes
        override suspend fun render(request: RenderRequest): RenderResult {
            beforeRender(request)?.let { return RenderResult(request, it, null, emptyList(), emptyList()) }
            val size = request.recipe.geometry.source.sourceSize
            val raster = RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3) { it.toByte() })
            val geometry = raster.use {
                GeometryEngine(budget).render(it, request.recipe.geometry.source, request.recipe.geometry, request.output, null, null) {}
            }
            return RenderResult(request, RenderStatus.OK, geometry.image, listOf(geometry.stage), emptyList(), geometry)
        }
    }

    private fun EditorSession.suggest(remembered: Boolean = false) {
        val request = checkNotNull(preview.value.request)
        val analysis = checkNotNull(beginCurveAnalysis(request, remembered = remembered))
        assertTrue(useDetectedCurve(analysis, suggestedCurve))
    }

    private val shapeActivation = LibraryActivation("00000000-0000-4000-8000-000000000008", 1)

    @Test fun defaultSkipKeepsEarlierGrayWhileItResetsEveryFramedPage() = runTest {
        LiveCorrectionJourney(this).use { journey ->
            journey.chooseForSkip(includeDisplayedChoice = true)
            journey.skip()
            assertTrue(journey.load(journey.a).recipe.geometry is GeometryRecipe.None)
            assertTrue(journey.load(journey.b).recipe.geometry is GeometryRecipe.None)
            assertEquals(BinaryRecipe.GrayscaleV1, journey.load(journey.b).recipe.binary)
            journey.move(journey.a, 2)
            journey.publish()
            assertEquals("Skip perspective must keep the last deliberate Correction from the other page",
                listOf("gray"), journey.file.correctionWrites)
            assertTrue(journey.file.shapeWrites.isEmpty())
        }
    }

    @Test fun defaultSkipKeepsDisplayedCorrectionAfterTheSiblingCheckpointAdvancesTheDocument() = runTest {
        LiveCorrectionJourney(this).use { journey ->
            journey.chooseForSkip(includeDisplayedChoice = true)
            journey.skip()
            assertEquals("The displayed page must keep its exact Correction after a sibling advances the document",
                EditorLookCard.NATURAL, journey.editor.deliberateCorrectionForPublication())
            assertNull(journey.editor.deliberateShapeForPublication())
        }
    }

    @Test fun explicitSwitchBackToOriginalCorrectionWinsWithoutAnotherRecipeRevision() = runTest {
        for (laterSettings in listOf(false, true)) {
            LiveCorrectionJourney(this).use { journey ->
                journey.chooseGrayThenMoveToB()
                val before = journey.load(journey.b)
                journey.switchBackToNone()
                assertEquals(before.recipe, journey.editor.state.value.draft)
                assertFalse(journey.editor.state.value.dirty)
                if (laterSettings) assertTrue(CorrectionDefaultSettings(journey.preferences).select(EditorLookCard.NATURAL, neuralReady = false))
                journey.publish()
                assertEquals("Explicit No enhancement must beat the older Gray even when it equals the accepted recipe; a later setting still wins",
                    listOf(if (laterSettings) "natural" else "none"), journey.file.correctionWrites)
                assertEquals(before, journey.load(journey.b))
            }
        }
    }

    @Test fun sameRecipeCorrectionIntentEnablesDiscardWithoutMakingApplyDirty() = runTest {
        LiveCorrectionJourney(this).use { journey ->
            journey.chooseGrayThenMoveToB()
            val before = journey.load(journey.b)
            journey.switchBackToNone()
            assertFalse(journey.editor.state.value.dirty)
            assertTrue("An unconfirmed same-recipe Correction must enable Discard", journey.editor.state.value.canDiscardDraft)
            journey.editor.discard()
            assertFalse(journey.editor.state.value.canDiscardDraft)
            journey.publish()
            assertEquals(listOf("gray"), journey.file.correctionWrites)
            assertEquals(before, journey.load(journey.b))
        }
    }

    @Test fun undoSameCardTapAndManualTuningDoNotConfirmTheInheritedCorrection() = runTest {
        for (change in listOf<(EditorSession) -> Unit>(
            { editor -> editor.chooseLook("paper"); editor.undo() },
            { editor -> editor.chooseLook("none") },
            { editor -> editor.edit(checkNotNull(editor.state.value.draft).copy(
                appearance = AppearanceRecipe.PaperGainV1(target = 241, strength = .4))) },
        )) {
            LiveCorrectionJourney(this).use { journey ->
                journey.chooseGrayThenMoveToB()
                change(journey.editor)
                journey.publish()
                assertEquals(listOf("gray"), journey.file.correctionWrites)
            }
        }
    }

    @Test fun failedOrReplayedSaveDoesNotConfirmTheExplicitSwitchBack() = runTest {
        LiveCorrectionJourney(this).use { journey ->
            journey.chooseGrayThenMoveToB()
            journey.switchBackToNone()
            journey.publish(commitHere = false, refusedPage = journey.b)
            journey.publish(commitHere = false)
            assertTrue(journey.file.correctionWrites.isEmpty())
        }
    }

    @Test fun addingARealFreshPageKeepsEarlierGrayWithoutLearningTheNewPagesPaperSeed() = runTest {
        for (laterSettings in listOf(false, true)) {
            LiveCorrectionJourney(this, singlePage = true).use { journey ->
                journey.addFreshPageAfterGray()
                if (laterSettings)
                    assertTrue(CorrectionDefaultSettings(journey.preferences).select(EditorLookCard.NATURAL, neuralReady = false))
                val beforeSave = if (laterSettings) listOf("paper", "natural") else listOf("paper")
                assertEquals(beforeSave, journey.file.correctionWrites)
                journey.publish(commitHere = false)
                assertEquals(beforeSave, journey.file.correctionWrites)
                journey.publish { page, result ->
                    val stage = if (page.pageId == journey.a) "grayscale_v1" else "paper_gain_v1"
                    assertTrue("$stage must execute on the frozen page", result.stages.any { it.stageId == stage })
                }
                assertEquals("Fresh Save on untouched B must remember A's deliberate Gray after a real addition",
                    if (laterSettings) beforeSave else listOf("paper", "gray"), journey.file.correctionWrites)
                assertTrue(journey.file.shapeWrites.isEmpty())
            }
        }
    }

    @Test fun reorderedPriorPageCannotTeachAfterAnAdditionEvenWhenBothFinishSnapshotsAgree() = runTest {
        LiveCorrectionJourney(this, singlePage = true).use { journey ->
            journey.addFreshPageAfterGray(reorder = true)
            journey.publish()
            assertEquals(listOf("paper"), journey.file.correctionWrites)
        }
    }

    @Test fun partialSkipOrForgedCheckpointReceiptDoesNotCarryTheChangedPagesChoice() = runTest {
        for (partial in listOf(true, false)) {
            LiveCorrectionJourney(this).use { journey ->
                journey.chooseForSkip(includeDisplayedChoice = false)
                if (partial) {
                    val failure = runCatching { journey.skip(conflictOnDisplayed = true) }.exceptionOrNull() as RepositoryFailure
                    assertEquals(OperationErrorCode.REVISION_CONFLICT, failure.error.code)
                    journey.move(journey.a, 1)
                } else journey.skip(wrongSiblingHash = true)
                assertTrue(journey.load(journey.b).recipe.geometry is GeometryRecipe.None)
                assertEquals(BinaryRecipe.GrayscaleV1, journey.load(journey.b).recipe.binary)
                journey.move(journey.a, 2)
                journey.publish()
                assertTrue(journey.file.correctionWrites.isEmpty())
                assertTrue(journey.file.shapeWrites.isEmpty())
            }
        }
    }

    @Test fun failedMoveToRotationKeepsGrayAfterExactLiveSkipRecovery() = runTest {
        for (laterSettings in listOf(false, true)) {
            LiveCorrectionJourney(this, singlePage = true).use { journey ->
                journey.prepareSinglePageSkip()
                val before = journey.load(journey.a)
                val failure = journey.failMoveAfterSkip(laterSettings = laterSettings)
                assertEquals(1, journey.recoveryRefreshes)
                assertEquals(1, journey.moveAttemptsDuringSkip)
                assertEquals(0, journey.step)
                assertSame(failure, journey.failureFromSkip)
                val reset = journey.load(journey.a)
                assertEquals(before.recipe.copy(geometry = GeometryRecipe.None(before.recipe.geometry.source)), reset.recipe)
                assertEquals(before.recipeRevision + 1, reset.recipeRevision)
                assertEquals(reset, journey.editor.state.value.page)
                assertNull(journey.editor.deliberateShapeForPublication())
                val beforeSave = if (laterSettings) listOf("natural") else emptyList()
                assertEquals(beforeSave, journey.file.correctionWrites)
                journey.move(journey.a, 1)
                journey.move(journey.a, 2)
                journey.publish(commitHere = false)
                assertEquals(beforeSave, journey.file.correctionWrites)
                journey.publish()
                assertEquals("Fresh Save must remember Gray after exact live Skip recovery",
                    listOf(if (laterSettings) "natural" else "gray"), journey.file.correctionWrites)
                assertTrue(journey.file.shapeWrites.isEmpty())
            }
        }
    }

    @Test fun dirtyFrameDiscardedBySkipKeepsOnlyThePriorCheckpointedCorrection() = runTest {
        LiveCorrectionJourney(this, singlePage = true).use { journey ->
            journey.prepareSinglePageSkip()
            val before = journey.load(journey.a)
            val drag = checkNotNull(journey.editor.beginFrameDrag(ShapePoint.TOP_LEFT))
            journey.editor.moveFrameDrag(drag, PointPx(.21, .19))
            journey.editor.endFrameDrag(drag)
            assertTrue(journey.editor.state.value.dirty)
            val abandoned = checkNotNull(journey.editor.state.value.draft)
            assertTrue(abandoned.geometry != before.recipe.geometry)
            assertEquals(before.recipe, abandoned.copy(geometry = before.recipe.geometry))
            assertEquals(before, journey.load(journey.a))
            val failure = journey.failMoveAfterSkip()
            assertSame(failure, journey.failureFromSkip)
            assertEquals(1, journey.moveAttemptsDuringSkip)
            assertEquals(1, journey.recoveryRefreshes)
            assertEquals(0, journey.step)
            val reset = journey.load(journey.a)
            assertEquals(before.recipeRevision + 1, reset.recipeRevision)
            assertEquals(before.documentRevision + 1, reset.documentRevision)
            assertEquals(before.recipe.copy(geometry = GeometryRecipe.None(before.recipe.geometry.source)), reset.recipe)
            assertEquals(reset, journey.editor.state.value.page)
            assertFalse(journey.editor.state.value.dirty)
            assertNull(journey.editor.deliberateShapeForPublication())
            assertTrue(journey.file.correctionWrites.isEmpty())
            journey.move(journey.a, 1)
            journey.move(journey.a, 2)
            journey.publish(commitHere = false)
            assertTrue(journey.file.correctionWrites.isEmpty())
            journey.publish()
            assertEquals("Fresh Save must remember Gray after Skip discards an uncommitted frame drag",
                listOf("gray"), journey.file.correctionWrites)
            assertTrue(journey.file.shapeWrites.isEmpty())
            assertEquals(reset, journey.load(journey.a))
        }
    }

    @Test fun failedMoveToRotationCannotCarryGrayAcrossAnUnverifiedResetOrLostOwner() = runTest {
        for (invalidRecovery in listOf("receipt", "recipe", "source", "revision", "owner", "conflict")) {
            LiveCorrectionJourney(this, singlePage = true).use { journey ->
                journey.prepareSinglePageSkip()
                journey.failMoveAfterSkip(invalidRecovery = invalidRecovery)
                assertEquals(1, journey.recoveryRefreshes)
                assertTrue(journey.load(journey.a).recipe.geometry is GeometryRecipe.None)
                assertTrue(journey.file.correctionWrites.isEmpty())
                assertNull(journey.editor.deliberateCorrectionForPublication())
                journey.move(journey.a, 1)
                journey.move(journey.a, 2)
                journey.publish()
                assertTrue("Unverified $invalidRecovery must not teach Gray", journey.file.correctionWrites.isEmpty())
                assertTrue(journey.file.shapeWrites.isEmpty())
            }
        }
    }

    @Test fun canceledMoveToRotationDoesNotOfferSkipRecovery() = runTest {
        LiveCorrectionJourney(this, singlePage = true).use { journey ->
            journey.prepareSinglePageSkip()
            val canceled = CancellationException("test cancellation")
            assertSame(canceled, runCatching { journey.skip(navigateFailure = canceled) }.exceptionOrNull())
            assertEquals(1, journey.moveAttemptsDuringSkip)
            assertEquals(0, journey.recoveryRefreshes)
            assertTrue(journey.load(journey.a).recipe.geometry is GeometryRecipe.None)
            assertTrue(journey.file.correctionWrites.isEmpty())
        }
    }

    private inner class LiveCorrectionJourney(private val scope: TestScope, singlePage: Boolean = false) : AutoCloseable {
        val file = PreferenceFile()
        val preferences = file.reopen()
        private val handoff = GuidedMethodHandoff(preferences) { true }
        private val first = framedPage
        private val second = framedPage.copy(pageId = PageId("00000000-0000-4000-8000-000000000022"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000023"))
        val a = first.pageId
        val b = second.pageId
        // The repository resets in membership order. B's successful reset precedes the displayed A.
        private val pages = if (singlePage) linkedMapOf(a to GuidedPage(first))
            else linkedMapOf(b to GuidedPage(second), a to GuidedPage(first))
        private var documentRevision = first.documentRevision
        private val budget = ImageAllocationBudget(32L * 1024 * 1024)
        private val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult {
                val size = request.recipe.geometry.source.sourceSize
                val raster = RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3) { it.toByte() })
                val geometry = raster.use {
                    GeometryEngine(budget).render(it, request.recipe.geometry.source, request.recipe.geometry, request.output, null, null) {}
                }
                val stage = geometry.stage
                val appearance = geometry.use { AppearanceEngine(budget).render(it.image, request.recipe, null) {} }
                return RenderResult(request, RenderStatus.OK, appearance.image, listOf(stage) + appearance.stages, emptyList(), appearance)
            }
        }
        private var view = refresh(AtelierDraftView(document.value, 3, null, false, 0, a, null, emptyList()))
        var editor: EditorSession
            private set
        val step get() = view.step
        var recoveryRefreshes = 0
            private set
        var moveAttemptsDuringSkip = 0
            private set
        var failureFromSkip: Throwable? = null
            private set

        init {
            val finished = view.copy(generation = 4, editing = true)
            handoff.finished(shapeActivation, view, finished)
            view = finished
            editor = open()
        }

        fun load(page: PageId): EditablePage = pages.getValue(page).page.copy(documentRevision = documentRevision)

        private fun refresh(view: AtelierDraftView): AtelierDraftView = view.copy(pages = pages.keys.mapIndexed { index, id ->
            val page = load(id)
            DocumentPage(id, page.sourceId, page.recipeRevision, index)
        })

        private fun checkpoint(page: PageId, expected: Long, recipe: Recipe): SaveRecipeResult.Saved {
            val owner = pages.getValue(page)
            assertEquals(expected, owner.page.recipeRevision)
            owner.page = load(page)
            return owner.checkpoint(recipe).also { documentRevision = it.documentRevision }
        }

        private fun open(carried: GuidedCorrectionCheckpoint? = null): EditorSession {
            val selected = checkNotNull(view.selected)
            val actions = object : GuidedEditorActions {
                override val retainGuidedCorrection = false
                override val initialGuidedCorrection = carried
                override suspend fun load(documentId: DocumentId, pageId: PageId) = load(pageId)
                override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult =
                    checkpoint(pageId, expectedRevision, recipe)
            }
            return EditorSession(document.value, selected.value,
                handoff.bindEditor(shapeActivation, view, load(selected), actions), renderer, scope).also { scope.advanceUntilIdle() }
        }

        suspend fun move(page: PageId, step: Int) {
            scope.advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            view = handoff.navigate(shapeActivation, view, editor) { refresh(view.copy(selected = page, step = step)) }
            editor.close()
            editor = open()
        }

        suspend fun chooseGrayThenMoveToB() {
            move(a, 1)
            move(a, 2)
            editor.chooseLook("gray")
            move(b, 2)
        }

        suspend fun addFreshPageAfterGray(reorder: Boolean = false) {
            assertTrue(CorrectionDefaultSettings(preferences).select(EditorLookCard.PAPER, neuralReady = false))
            val intake = GuidedIntakeOwner(preferences).also { it.startFresh() }
            val analyzer = BatchPreviewAnalyzer(render = { _, request -> renderer.render(request) }, guidedFrameBudget = budget)
            suspend fun prepare(finished: AtelierDraftView) = intake.finish(shapeActivation, finished, ::load,
                RecipeCheckpoint { old, recipe -> checkpoint(old.pageId, old.recipeRevision, recipe) },
                refresh = { refresh(finished) }, analyzer = analyzer)
            view = prepare(view)
            editor.close()
            editor = open()
            move(a, 1)
            move(a, 2)
            editor.chooseLook("gray")
            scope.advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            val accepted = load(a)
            assertEquals(BinaryRecipe.GrayscaleV1, accepted.recipe.binary)
            view = handoff.addMore(shapeActivation, view, editor) {
                refresh(view.copy(generation = view.generation + 1, editing = false, step = 0))
            }
            editor.close()
            assertEquals(listOf(a), view.pages.map { it.pageId })

            val fresh = Recipe(geometry = GeometryRecipe.None(binding))
            documentRevision++
            pages[b] = GuidedPage(second.copy(recipe = fresh, recipeRevision = 1, recipeHash = RecipeCodec.hash(fresh)))
            if (reorder) pages[a] = checkNotNull(pages.remove(a))
            val acquiring = refresh(view)
            val expectedOrder = if (reorder) listOf(b, a) else listOf(a, b)
            assertEquals(expectedOrder, acquiring.pages.map { it.pageId })
            assertEquals(1L, load(b).recipeRevision)
            val prepared = prepare(acquiring.copy(generation = acquiring.generation + 1, editing = true))
            assertEquals(expectedOrder, prepared.pages.map { it.pageId })
            assertEquals(2L, load(b).recipeRevision)
            assertTrue(load(b).recipe.appearance is AppearanceRecipe.PaperGainV1)
            assertEquals(accepted.copy(documentRevision = documentRevision), load(a))
            handoff.finished(shapeActivation, acquiring, prepared)
            view = prepared
            editor = open()
            move(b, 1)
            move(b, 2)
            assertNull(editor.deliberateCorrectionForPublication())
            assertFalse(editor.state.value.dirty)
        }

        fun switchBackToNone() {
            editor.chooseLook("paper")
            scope.advanceUntilIdle()
            editor.chooseLook("none")
            scope.advanceUntilIdle()
            assertEquals(RenderStatus.OK, editor.preview.value.preview?.status)
        }

        suspend fun chooseForSkip(includeDisplayedChoice: Boolean) {
            if (includeDisplayedChoice) editor.suggest()
            move(a, 1)
            move(a, 2)
            if (includeDisplayedChoice) editor.chooseLook("natural")
            move(b, 2)
            editor.chooseLook("gray")
            move(a, 2)
            move(a, 1)
            move(a, 0)
        }

        suspend fun prepareSinglePageSkip() {
            editor.suggest()
            move(a, 1)
            move(a, 2)
            editor.chooseLook("gray")
            move(a, 1)
            move(a, 0)
            assertEquals(BinaryRecipe.GrayscaleV1, load(a).recipe.binary)
            assertTrue(load(a).recipe.geometry is GeometryRecipe.ManualCurveFourSides)
        }

        suspend fun failMoveAfterSkip(laterSettings: Boolean = false, invalidRecovery: String? = null): RepositoryFailure {
            val code = if (invalidRecovery == "conflict") OperationErrorCode.REVISION_CONFLICT else OperationErrorCode.STORAGE_FAILED
            val failure = RepositoryFailure(OperationError(code, code == OperationErrorCode.STORAGE_FAILED, "test_skip_navigation", a.value))
            failureFromSkip = runCatching {
                skip(navigateFailure = failure, invalidRecovery = invalidRecovery, laterSettings = laterSettings)
            }.exceptionOrNull()
            return failure
        }

        suspend fun skip(conflictOnDisplayed: Boolean = false, wrongSiblingHash: Boolean = false,
            navigateFailure: Exception? = null, invalidRecovery: String? = null, laterSettings: Boolean = false,
        ) {
            val beforeSkip = view
            val command = handoff.perspectiveSkip(shapeActivation, view, editor, defaultLibrary = true)
            val reopen: suspend (AtelierDraftView, GuidedCorrectionCheckpoint?) -> Unit = { latest, carried ->
                view = latest
                editor.close()
                editor = open(carried)
            }
            withSkipRecovery(recover = {
                recoveryRefreshes++
                if (invalidRecovery == "owner") handoff.reset()
                val stored = pages.getValue(a)
                val accepted = stored.page
                stored.page = when (invalidRecovery) {
                    "recipe" -> {
                        val recipe = accepted.recipe.copy(geometry = accepted.recipe.geometry.withOutputQuarterTurns(1))
                        accepted.copy(recipe = recipe, recipeHash = RecipeCodec.hash(recipe))
                    }
                    "source" -> accepted.copy(sourceId = second.sourceId)
                    "revision" -> accepted.copy(recipeRevision = accepted.recipeRevision + 1)
                    else -> accepted
                }
                command.restoreAfterFailure(beforeSkip, refresh(beforeSkip), editor.state.value.page,
                    reopen = { latest, carried -> reopen(latest, carried()) }) { view = it }
            }) {
                val next = command.run(view, ::load, RecipeCheckpoint { before, recipe ->
                    if (before.pageId == a && conflictOnDisplayed) SaveRecipeResult.Conflict(before.recipeRevision)
                    else checkpoint(before.pageId, before.recipeRevision, recipe).let { saved ->
                        if ((before.pageId == b && wrongSiblingHash) || invalidRecovery == "receipt")
                            saved.copy(recipeHash = "9".repeat(64)) else saved
                    }
                }) {
                    moveAttemptsDuringSkip++
                    if (laterSettings)
                        assertTrue(CorrectionDefaultSettings(preferences).select(EditorLookCard.NATURAL, neuralReady = false))
                    navigateFailure?.let { throw it }
                    refresh(view.copy(step = 1))
                }
                reopen(next, command.displayedCorrection)
            }
        }

        suspend fun publish(commitHere: Boolean = true, refusedPage: PageId? = null,
            inspect: (EditablePage, RenderResult) -> Unit = { _, _ -> },
        ) {
            val pending = handoff.beginSave(shapeActivation, view, editor)
            scope.advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            val input = freezeGuidedAtelierReview(shapeActivation, view, load(checkNotNull(view.selected)), load = ::load)
            val proof = pending(input)
            val deliveryRenderer = object : RenderCoordinator {
                override suspend fun render(request: RenderRequest): RenderResult =
                    if (request.pageId == refusedPage?.value)
                        RenderResult(request, RenderStatus.INVALID_MAP, null, emptyList(), emptyList())
                    else renderer.render(request)
            }
            val observing = proof?.observe(deliveryRenderer) ?: deliveryRenderer
            for (page in input.reviewed) {
                observing.render(publicationRequest(page).copy(generation = view.generation)).use {
                    assertEquals(if (page.pageId == refusedPage) RenderStatus.INVALID_MAP else RenderStatus.OK, it.status)
                    inspect(page, it)
                }
            }
            if (commitHere) proof?.recordFreshDefaultPublication()
            handoff.acknowledge(proof, document, input.reviewed.map { it.pageId }) { it }
        }

        override fun close() {
            editor.close()
            assertEquals(0L, budget.usedBytes)
        }
    }

    @Test fun liveGuidedAppendRemembersEarlierShapeAndTheLastDeliberateCorrectionAfterFreshSave() = runTest {
        verifyEarlierGuidedChoices(append = true)
    }

    @Test fun aLaterCorrectionSettingWinsIndependentlyInTheLiveDefaultWizard() = runTest {
        verifyEarlierGuidedChoices(append = false, changeCorrectionSetting = true)
    }

    @Test fun aShapeSettingMadeWhileSuggestionRunsWinsOverItsLaterDelivery() = runTest {
        verifyEarlierGuidedChoices(append = true, changeShapeSettingDuringSuggestion = true)
    }

    @Test fun anUnownedEarlierRevisionCannotTeachEvenWhenItsRecipeStillLooksIdentical() = runTest {
        verifyEarlierGuidedChoices(append = true, replaceEarlierRevision = true)
    }

    private suspend fun TestScope.verifyEarlierGuidedChoices(
        append: Boolean,
        changeCorrectionSetting: Boolean = false,
        changeShapeSettingDuringSuggestion: Boolean = false,
        replaceEarlierRevision: Boolean = false,
    ) {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val handoff = GuidedMethodHandoff(preferences) { true }
        fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"
        val oldAlbum = DocumentId(id(20))
        val oldPage = PageId(id(21))
        val a = framedPage
        val b = a.copy(pageId = PageId(id(22)), sourceId = SourceId(id(23)))
        val c = a.copy(pageId = PageId(id(24)), sourceId = SourceId(id(25)))
        val staged = listOf(b, a, c) // Freeze and render B before A even though the user chooses the Looks in A→B order.
        val pages = staged.associate { it.pageId to GuidedPage(it) }
        val checkpoints = mutableListOf<PageId>()
        fun loaded(id: PageId): EditablePage = pages.getValue(id).page
        fun refresh(view: AtelierDraftView): AtelierDraftView {
            val revision = pages.values.maxOf { it.page.documentRevision }
            pages.values.forEach { it.page = it.page.copy(documentRevision = revision) }
            return view.copy(pages = staged.mapIndexed { index, original ->
                val page = loaded(original.pageId)
                DocumentPage(page.pageId, page.sourceId, page.recipeRevision, index)
            })
        }
        val target = oldAlbum.takeIf { append }
        val budget = ImageAllocationBudget(32L * 1024 * 1024)
        val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult {
                val size = request.recipe.geometry.source.sourceSize
                val source = RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3) { it.toByte() })
                val geometry = source.use {
                    GeometryEngine(budget).render(it, request.recipe.geometry.source, request.recipe.geometry, request.output, null, null) {}
                }
                val stage = geometry.stage
                val appearance = geometry.use { AppearanceEngine(budget).render(it.image, request.recipe, null) {} }
                return RenderResult(request, RenderStatus.OK, appearance.image, listOf(stage) + appearance.stages, emptyList(), appearance)
            }
        }
        var view = refresh(AtelierDraftView(document.value, 3, target, false, 0, a.pageId, null, emptyList()))
        fun finish() {
            val before = view
            view = refresh(view.copy(generation = view.generation + 1, editing = true, step = 0))
            handoff.finished(shapeActivation, before, view)
        }
        fun open(): EditorSession {
            val selected = checkNotNull(view.selected)
            val record = pages.getValue(selected)
            val storage = object : GuidedEditorActions {
                override val retainGuidedCorrection = false
                override val initialGuidedCorrection = null
                override suspend fun load(documentId: DocumentId, pageId: PageId) = loaded(pageId)
                override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult {
                    assertEquals(selected, pageId)
                    assertEquals(record.page.recipeRevision, expectedRevision)
                    checkpoints += pageId
                    return record.checkpoint(recipe)
                }
            }
            return EditorSession(document.value, selected.value,
                handoff.bindEditor(shapeActivation, view, record.page, storage), renderer, this).also { advanceUntilIdle() }
        }
        finish()
        var editor = open()
        suspend fun move(page: PageId, step: Int) {
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            view = handoff.navigate(shapeActivation, view, editor) { refresh(view.copy(selected = page, step = step)) }
            editor.close()
            editor = open()
        }
        try {
            val analysis = checkNotNull(editor.beginCurveAnalysis(checkNotNull(editor.preview.value.request)))
            if (changeShapeSettingDuringSuggestion) assertTrue(BatchMethodDefaultSettings(preferences).selectShape(ShapeMethod.PERSPECTIVE))
            assertTrue(editor.useDetectedCurve(analysis, suggestedCurve))
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            view = handoff.addMore(shapeActivation, view, editor) {
                refresh(view.copy(editing = false, generation = view.generation + 1, step = 0))
            }
            editor.close()
            assertEquals(suggestedCurve, loaded(a.pageId).recipe.geometry)
            finish()
            editor = open()
            val curveSurvivedReopen = editor.deliberateShapeForPublication()
            move(a.pageId, 1)
            move(a.pageId, 2)
            editor.chooseLook("natural")
            move(b.pageId, 2)
            editor.chooseLook("gray")
            move(a.pageId, 2)
            if (changeCorrectionSetting) assertTrue(CorrectionDefaultSettings(preferences).select(EditorLookCard.PAPER, neuralReady = false))
            move(a.pageId, 1)
            editor.rotateClockwise()
            move(a.pageId, 2)
            move(c.pageId, 2)
            assertEquals(listOf(a.pageId, a.pageId, b.pageId, a.pageId), checkpoints)
            assertEquals(1, loaded(a.pageId).recipe.geometry.outputQuarterTurns)
            assertEquals(c.recipeHash, loaded(c.pageId).recipeHash)
            if (replaceEarlierRevision) {
                val aRecord = pages.getValue(a.pageId)
                aRecord.page = aRecord.page.copy(recipeRevision = aRecord.page.recipeRevision + 1)
                view = refresh(view)
            }
            val pending = handoff.beginSave(shapeActivation, view, editor)
            assertTrue(editor.checkpointForNavigation())
            val input = freezeGuidedAtelierReview(shapeActivation, view, loaded(c.pageId), load = ::loaded)
            assertEquals(staged.map { it.pageId }, input.reviewed.map { it.pageId })
            assertNull(handoff.beginSave(shapeActivation.copy(number = shapeActivation.number + 1), view, editor)(input))
            val publication = pending(input)
            val recording = publication?.observe(renderer) ?: renderer
            for (reviewed in input.reviewed) {
                recording.render(publicationRequest(reviewed).copy(generation = view.generation)).use {
                    assertEquals(RenderStatus.OK, it.status)
                    if (reviewed.pageId == a.pageId) assertTrue(it.stages.any { stage -> stage.stageId == "manual_four_sides_v1" && stage.outcome == "OK" })
                    if (reviewed.pageId == b.pageId) assertTrue(it.stages.any { stage -> stage.stageId == "grayscale_v1" && stage.outcome == "OK" })
                }
            }
            val destinationIds = if (append) (31..33).map { PageId(id(it)) } else staged.map { it.pageId }
            val mapping = staged.map { it.pageId }.zip(destinationIds).toMap()
            val destination = target ?: document
            val destinationPages = if (append) listOf(oldPage) + destinationIds else destinationIds
            val existingBefore = if (append) mapOf(oldPage to "retained original recipe") else emptyMap()
            assertEquals(destinationIds, input.publishedGuidedOcrPages(destinationPages, mapping::get))
            val settingsWrites = if (changeCorrectionSetting) listOf("paper") else emptyList()
            val priorShapeWrites = if (changeShapeSettingDuringSuggestion) listOf("perspective") else emptyList()
            handoff.acknowledge(publication, destination, destinationIds, mapping::get)
            assertEquals(settingsWrites, file.correctionWrites)
            assertEquals(priorShapeWrites, file.shapeWrites)
            publication?.recordFreshDefaultPublication()
            handoff.acknowledge(publication, destination, destinationIds) { stagedId ->
                if (stagedId == a.pageId) mapping[b.pageId] else mapping[stagedId]
            }
            assertEquals(settingsWrites, file.correctionWrites)
            assertEquals(priorShapeWrites, file.shapeWrites)
            handoff.acknowledge(publication, destination, destinationIds, mapping::get)
            val expectedShape = if (changeShapeSettingDuringSuggestion || replaceEarlierRevision) priorShapeWrites else listOf("classical-curve")
            val expectedCorrection = if (changeCorrectionSetting) settingsWrites else listOf("gray")
            assertEquals("Fresh Save on untouched C must remember the exact earlier Shape and winning Correction",
                listOf(expectedShape, expectedCorrection), listOf(file.shapeWrites, file.correctionWrites))
            assertEquals(ShapeMethod.CLASSICAL_CURVE, curveSurvivedReopen)
            handoff.acknowledge(publication, destination, destinationIds, mapping::get)
            assertEquals(expectedShape, file.shapeWrites)
            assertEquals(expectedCorrection, file.correctionWrites)
            assertEquals(existingBefore.keys, (destinationPages - mapping.values.toSet()).toSet())
            assertFalse(oldPage in checkpoints)
        } finally { editor.close() }
        assertEquals(0L, budget.usedBytes)
    }

    private fun rememberedCurveGate(preferences: AutomaticRecipePreferences, fresh: EditablePage): (EditablePage) -> Boolean {
        val intake = GuidedIntakeOwner(preferences).also { it.startFresh() }
        val view = AtelierDraftView(document.value, 3, null, true, 0, fresh.pageId, null,
            listOf(DocumentPage(fresh.pageId, fresh.sourceId, fresh.recipeRevision, 0)))
        val defaults = checkNotNull(intake.defaults)
        defaults.bindCurveSeed(shapeActivation, view, checkNotNull(defaults.beginCurveSeed(view)))
        return checkNotNull(defaults.curveSeedGate(shapeActivation, view))
    }

    @Test fun rememberedCurveRefusalKeepsPerspectiveAvailableForNext() = runTest {
        for (refusal in listOf(RenderStatus.RESOURCE_LIMIT, RenderStatus.INVALID_MAP)) {
            val fresh = framedPage
            val guided = GuidedPage(fresh)
            val file = PreferenceFile(mutableMapOf("confirmed-shape-v1" to ShapeMethod.CLASSICAL_CURVE.id))
            val rejected = mutableListOf<RenderRequest>()
            val renderer = ShapeRenderer { request ->
                refusal.takeIf { request.recipe.geometry == suggestedCurve }?.also { rejected += request }
            }
            EditorSession(document.value, pageId.value,
                guided.actions(retainShape = true, seed = rememberedCurveGate(file.reopen(), fresh)), renderer, this).use { editor ->
                advanceUntilIdle()
                assertEquals(RenderStatus.OK, editor.preview.value.preview?.status)
                editor.suggest(remembered = true)
                advanceUntilIdle()
                assertEquals(suggestedCurve, rejected.single().recipe.geometry)
                assertFalse("Next must stay available after a remembered curve render refusal: $refusal",
                    editor.state.value.shapeBlocksApply(editor.preview.value))
                assertEquals(fresh.recipe, editor.state.value.draft)
                assertEquals(fresh.recipe, editor.preview.value.preview?.request?.recipe)
                assertEquals(refusal, when (editor.state.value.error?.code) {
                    OperationErrorCode.RESOURCE_LIMIT -> RenderStatus.RESOURCE_LIMIT
                    OperationErrorCode.INVALID_MAP -> RenderStatus.INVALID_MAP
                    else -> null
                })
                assertFalse(editor.state.value.canUndo)
                assertTrue(editor.checkpointForNavigation())
                assertEquals(fresh, guided.page)
                assertNull(editor.deliberateShapeForPublication())
                assertTrue(file.shapeWrites.isEmpty())
            }
        }
    }

    @Test fun rememberedCurveSucceedsAsAnUndoableDraftWithoutTeaching() = runTest {
        val fresh = framedPage
        val guided = GuidedPage(fresh)
        val file = PreferenceFile(mutableMapOf("confirmed-shape-v1" to ShapeMethod.CLASSICAL_CURVE.id))
        EditorSession(document.value, pageId.value, guided.actions(retainShape = true, seed = rememberedCurveGate(file.reopen(), fresh)),
            ShapeRenderer(), this).use { editor ->
            advanceUntilIdle()
            editor.suggest(remembered = true)
            advanceUntilIdle()
            assertEquals(suggestedCurve, editor.state.value.draft?.geometry)
            assertEquals(editor.state.value.draft, editor.preview.value.preview?.request?.recipe)
            assertFalse(editor.state.value.shapeBlocksApply(editor.preview.value))
            assertNull(editor.deliberateShapeForPublication())
            assertEquals(fresh, guided.page)
            editor.undo()
            advanceUntilIdle()
            assertEquals(fresh.recipe, editor.state.value.draft)
            assertTrue(file.shapeWrites.isEmpty())
        }
    }

    @Test fun refusedRememberedCurveKeepsTheUncheckpointedFrameUsableUnderContinuingPressure() = runTest {
        val whole = Recipe(geometry = GeometryRecipe.None(shapeSource))
        val fresh = framedPage.copy(recipe = whole, recipeHash = RecipeCodec.hash(whole))
        val guided = GuidedPage(fresh)
        val file = PreferenceFile(mutableMapOf("confirmed-shape-v1" to ShapeMethod.CLASSICAL_CURVE.id))
        val requests = mutableListOf<RenderRequest>()
        var underPressure = false
        val renderer = ShapeRenderer { request ->
            requests += request
            if (request.recipe.geometry == suggestedCurve) underPressure = true
            RenderStatus.RESOURCE_LIMIT.takeIf { underPressure }
        }
        EditorSession(document.value, pageId.value, guided.actions(retainShape = true, seed = rememberedCurveGate(file.reopen(), fresh)),
            renderer, this).use { editor ->
            advanceUntilIdle()
            val analysis = checkNotNull(editor.beginFrameAnalysis(whole.geometry))
            assertTrue(editor.useDetectedFrame(analysis, frame.quad, automatic = true))
            advanceUntilIdle()
            assertEquals(frame, editor.state.value.draft?.geometry)
            val exactFrame = checkNotNull(editor.preview.value.preview)
            assertEquals(RenderStatus.OK, exactFrame.status)
            val retainedBytes = renderer.usedBytes
            editor.suggest(remembered = true)
            advanceUntilIdle()
            assertEquals(fresh, guided.page)
            assertEquals(frame, editor.state.value.draft?.geometry)
            assertFalse("Next must remain admitted with the already verified Perspective under continuing pressure",
                editor.state.value.shapeBlocksApply(editor.preview.value))
            org.junit.Assert.assertSame(exactFrame, editor.preview.value.preview)
            assertEquals(retainedBytes, renderer.usedBytes)
            assertEquals(listOf(whole.geometry, frame, suggestedCurve), requests.map { it.recipe.geometry })
            assertEquals(OperationErrorCode.RESOURCE_LIMIT, editor.state.value.error?.code)
            assertTrue(editor.checkpointForNavigation())
            assertEquals(frame, guided.page.recipe.geometry)
            assertEquals(2L, guided.page.recipeRevision)
            assertNull(editor.checkpointedGuidedShape())
            assertTrue(file.shapeWrites.isEmpty())
        }
        assertEquals(0L, renderer.usedBytes)
    }

    @Test fun anExplicitCurveRefusalCannotUseThePriorPerspectiveToAdmitNext() = runTest {
        val fresh = framedPage
        val guided = GuidedPage(fresh)
        val renderer = ShapeRenderer { request -> RenderStatus.RESOURCE_LIMIT.takeIf { request.recipe.geometry == suggestedCurve } }
        EditorSession(document.value, pageId.value, guided.actions(retainShape = true), renderer, this).use { editor ->
            advanceUntilIdle()
            editor.suggest()
            advanceUntilIdle()
            assertEquals(suggestedCurve, editor.state.value.draft?.geometry)
            assertEquals(frame, editor.preview.value.preview?.request?.recipe?.geometry)
            assertEquals(RenderStatus.RESOURCE_LIMIT, editor.preview.value.failure)
            assertTrue(editor.state.value.shapeBlocksApply(editor.preview.value))
            assertFalse(editor.checkpointForNavigation())
            assertEquals(fresh, guided.page)
        }
    }

    @Test fun aSameRecipeDeliberateSuggestionCanBeDiscardedWithoutARecipeWrite() = runTest {
        val guided = GuidedPage(framedPage)
        val file = PreferenceFile()
        val renderer = ShapeRenderer()
        EditorSession(document.value, pageId.value, guided.actions(retainShape = true), renderer, this).use { editor ->
            advanceUntilIdle()
            editor.edit(framedPage.recipe.copy(geometry = suggestedCurve))
            advanceUntilIdle()
            editor.apply()
            advanceUntilIdle()
            val accepted = guided.page
            assertNull(editor.deliberateShapeForPublication())
            editor.selectPerspective()
            advanceUntilIdle()
            editor.suggest()
            advanceUntilIdle()
            assertEquals(accepted.recipe, editor.state.value.draft)
            assertEquals(ShapeMethod.CLASSICAL_CURVE, editor.deliberateShapeForPublication())
            assertTrue("An unconfirmed same-recipe Shape choice must enable Discard", editor.state.value.canDiscardDraft)
            assertFalse(editor.state.value.dirty)
            editor.discard()
            advanceUntilIdle()
            assertNull(editor.deliberateShapeForPublication())
            assertNull(editor.checkpointedGuidedShape())
            assertFalse(editor.state.value.dirty)
            assertFalse(editor.state.value.canDiscardDraft)
            assertFalse(editor.state.value.canUndo)
            assertFalse(editor.state.value.canRedo)
            assertEquals(accepted, guided.page)
            assertTrue(file.shapeWrites.isEmpty())
        }
    }

    @Test fun lateRememberedRefusalCannotUndoNewerShapeOrTeachAMethod() = runTest {
        val fresh = framedPage
        val guided = GuidedPage(fresh)
        val file = PreferenceFile(mutableMapOf("confirmed-shape-v1" to ShapeMethod.CLASSICAL_CURVE.id))
        val refusal = CompletableDeferred<RenderStatus>()
        var started = false
        var returned = false
        val renderer = ShapeRenderer { request ->
            if (request.recipe.geometry != suggestedCurve || started) null else {
                started = true
                // Simulate an adapter that returns its obsolete result even after cancellation.
                suspendCoroutine { continuation ->
                    refusal.invokeOnCompletion { continuation.resume(RenderStatus.INVALID_MAP) }
                }.also { returned = true }
            }
        }
        EditorSession(document.value, pageId.value,
            guided.actions(retainShape = true, seed = rememberedCurveGate(file.reopen(), fresh)), renderer, this).use { editor ->
            advanceUntilIdle()
            editor.suggest(remembered = true)
            runCurrent()
            assertTrue(started)
            val manual = fresh.recipe.copy(geometry = suggestedCurve.copy(topMidpoint = PointPx(.5, .2)))
            editor.edit(manual)
            advanceUntilIdle()
            refusal.complete(RenderStatus.INVALID_MAP)
            advanceUntilIdle()
            assertTrue(returned)
            assertEquals(manual, editor.state.value.draft)
            assertEquals(manual, editor.preview.value.preview?.request?.recipe)
            assertNull(editor.state.value.error)
            assertFalse(editor.state.value.exitReady)
            assertEquals(fresh, guided.page)
            assertNull(editor.deliberateShapeForPublication())
            assertTrue(file.shapeWrites.isEmpty())
        }
    }

    @Test fun undoOfAnAppliedPerspectiveRestoresDeliberateCurveForSaveAlbum() = runTest {
        val guided = GuidedPage(framedPage)
        val renderer = ShapeRenderer()
        val file = PreferenceFile()
        EditorSession(document.value, pageId.value, guided.actions(retainShape = true), renderer, this).use { editor ->
            advanceUntilIdle()
            editor.suggest()
            advanceUntilIdle()
            editor.apply()
            advanceUntilIdle()
            assertEquals(suggestedCurve, guided.page.recipe.geometry)
            editor.selectPerspective()
            advanceUntilIdle()
            editor.apply()
            advanceUntilIdle()
            assertEquals(frame, guided.page.recipe.geometry)
            editor.undo()
            advanceUntilIdle()
            assertNull(editor.checkpointedGuidedShape())
            assertTrue(editor.checkpointForNavigation())
            assertEquals(suggestedCurve, guided.page.recipe.geometry)
            val shape = editor.checkpointedGuidedShape()
            assertEquals("Undo must restore the accepted curve's deliberate method through Next",
                ShapeMethod.CLASSICAL_CURVE, shape?.methodFor(guided.page))
            assertNull(shape?.methodFor(guided.page.copy(recipeRevision = 99)))
            assertNull(shape?.methodFor(guided.page.copy(sourceId = SourceId("00000000-0000-4000-8000-000000000004"))))
            EditorSession(document.value, pageId.value, guided.actions(retainShape = true, carriedShape = shape),
                renderer, this).use { next ->
                advanceUntilIdle()
                publishShape(file, guided.page, next.deliberateShapeForPublication(), renderer)
                assertEquals(listOf(ShapeMethod.CLASSICAL_CURVE.id), file.shapeWrites)
            }
        }
    }

    @Test fun explicitSuggestionMatchingAnAppliedManualRecipeCanTeachWithoutAnotherCheckpoint() = runTest {
        val guided = GuidedPage(framedPage)
        val renderer = ShapeRenderer()
        val file = PreferenceFile()
        EditorSession(document.value, pageId.value, guided.actions(retainShape = true), renderer, this).use { editor ->
            advanceUntilIdle()
            editor.edit(framedPage.recipe.copy(geometry = suggestedCurve))
            advanceUntilIdle()
            editor.apply()
            advanceUntilIdle()
            val manual = guided.page
            assertNull(editor.deliberateShapeForPublication())
            assertTrue(file.shapeWrites.isEmpty())
            editor.selectPerspective()
            advanceUntilIdle()
            editor.suggest()
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            assertEquals(manual, guided.page)
            val intent = editor.deliberateShapeForPublication()
            assertEquals("Explicit Suggest must own the method even when its recipe equals the accepted manual bend",
                ShapeMethod.CLASSICAL_CURVE, intent)
            publishShape(file, manual, intent, renderer, changeSettings = true)
            assertEquals(listOf(ShapeMethod.PERSPECTIVE.id), file.shapeWrites)
            publishShape(file, manual, intent, renderer)
            assertEquals(listOf(ShapeMethod.PERSPECTIVE.id, ShapeMethod.CLASSICAL_CURVE.id), file.shapeWrites)
        }
    }

    private suspend fun publishShape(file: PreferenceFile, accepted: EditablePage, method: ShapeMethod?, renderer: RenderCoordinator,
        changeSettings: Boolean = false,
    ) {
        val preferences = file.reopen()
        val publication = GuidedAlbumPublication(accepted, publicationGeneration, listOf(
            guidedShapePublicationMethod(preferences, checkNotNull(method), preferences.beginShapeConfirmation())))
        val request = publicationRequest(accepted)
        publication.observe(renderer).render(request).use {
            assertEquals(RenderStatus.OK, it.status)
            assertEquals("manual_four_sides_v1", it.stages.single().stageId)
        }
        if (changeSettings) assertTrue(BatchMethodDefaultSettings(preferences).selectShape(ShapeMethod.PERSPECTIVE))
        publication.recordFreshDefaultPublication()
        publication.acceptDefault(accepted.documentId, listOf(accepted.pageId))
    }

    @Test fun explicitGuidedApplyKeepsDeliberateIntentUntilFinalPublication() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val guided = GuidedPage(page)
        val editor = EditorSession(document.value, pageId.value, guided.actions(), Renderer(), this)
        advanceUntilIdle()
        editor.chooseLook("gray")
        editor.apply()
        advanceUntilIdle()
        assertEquals(BinaryRecipe.GrayscaleV1, guided.page.recipe.binary)
        assertNull(preferences.correction())
        val look = editor.deliberateCorrectionForPublication()
        assertEquals(EditorLookCard.GRAY, look)

        val publication = GuidedCorrectionPublication(preferences, checkNotNull(look), guided.page, publicationGeneration,
            preferences.beginCorrectionConfirmation())
        publication.observe(realCorrectionRenderer()).render(publicationRequest(guided.page)).close()
        assertNull(preferences.correction())
        publication.acceptDefault(document, listOf(pageId))
        assertNull(preferences.correction())
        publication.recordFreshDefaultPublication()
        publication.acceptDefault(document, listOf(pageId))
        assertEquals(listOf("gray"), file.correctionWrites)
        editor.close()
    }

    @Test fun selectedNewAlbumRemembersEarlierGrayAfterExactDeliveryFromTheNextPage() = runTest {
        verifySelectedNewAlbumDelivery(twoPages = true)
    }

    @Test fun singlePageSelectedNewAlbumRemembersGrayOnlyAfterExactDelivery() = runTest {
        verifySelectedNewAlbumDelivery(twoPages = false)
    }

    private suspend fun TestScope.verifySelectedNewAlbumDelivery(twoPages: Boolean) {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val a = GuidedPage(page)
        val b = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000022"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000023")))
        val staged = if (twoPages) listOf(a, b) else listOf(a)
        val expectedOrder = staged.map { it.page.pageId }
        val renderer = realCorrectionRenderer()
        val methods = SelectedGuidedMethods(preferences) { true }
        fun reviewOn(record: GuidedPage) = AtelierDraftView(
            document.value, publicationGeneration, null, true, 2, record.page.pageId, null,
            staged.mapIndexed { ordinal, item ->
                DocumentPage(item.page.pageId, item.page.sourceId, item.page.recipeRevision, ordinal)
            },
        )
        fun open(record: GuidedPage, draft: AtelierDraftView): EditorSession {
            val actions = methods.bindEditor(shapeActivation, draft, record.page, record.actions())
            return EditorSession(document.value, record.page.pageId.value, actions, renderer, this).also { advanceUntilIdle() }
        }

        var draft = reviewOn(a)
        var editor = open(a, draft)
        try {
            editor.chooseLook("gray")
            advanceUntilIdle()
            assertEquals(EditorLookCard.GRAY, editor.deliberateCorrectionForPublication())
            if (twoPages) {
                assertTrue(editor.checkpointForNavigation())
                b.page = b.page.copy(documentRevision = a.page.documentRevision)
                draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(b) }
                editor.close()
                editor = open(b, draft)
                assertEquals(page.recipeHash, b.page.recipeHash)
                assertNull(editor.deliberateCorrectionForPublication())
            }
            val pending = methods.beginSave(shapeActivation, draft, editor, preferences)
            assertTrue(editor.checkpointForNavigation())
            val selected = checkNotNull(editor.state.value.page)
            val input = freezeGuidedAtelierReview(shapeActivation, draft, selected) { id ->
                staged.single { it.page.pageId == id }.page
            }
            val publication = pending(input)
            assertEquals(expectedOrder, input.reviewed.map { it.pageId })
            assertEquals(BinaryRecipe.GrayscaleV1, input.reviewed.first().recipe.binary)
            assertEquals(emptyList<String>(), file.correctionWrites)

            val finalRenderer = publication?.observe(renderer) ?: renderer
            val renderedGray = mutableListOf<PageId>()
            for (reviewed in input.reviewed) {
                finalRenderer.render(publicationRequest(reviewed)).use { result ->
                    assertEquals(RenderStatus.OK, result.status)
                    if (result.stages.any { it.stageId == "grayscale_v1" && it.outcome == "OK" }) {
                        renderedGray += reviewed.pageId
                    }
                }
            }
            assertEquals(listOf(a.page.pageId), renderedGray)
            assertEquals("Final renders alone cannot write the default", emptyList<String>(), file.correctionWrites)
            // A new album keeps the exact frozen page identities and order at the platform delivery boundary.
            val album = input.reviewed.first().documentId
            assertEquals(document, album)
            assertTrue(input.reviewed.all { it.documentId == album })
            val delivery = SelectedAtelierCompletion().publish(input) {
                SelectedAtelierCompletion.Receipt(input.issuedAt.copy(number = input.issuedAt.number + 1),
                    album, input.reviewed.map { it.pageId })
            }
            assertEquals(album, delivery.state.saved)
            publication?.accept(delivery.receipt.document, delivery.receipt.pages)
            assertEquals("Exact Selected delivery must remember A's Grayscale once",
                listOf("gray"), file.correctionWrites)
        } finally {
            editor.close()
        }
    }

    @Test fun selectedRestoredPageMustNotPromoteOlderCorrectionOverNewerSibling() = runTest {
        // A is the older deliberate Gray, B is the newer deliberate Natural; C is untouched.
        // C leaves no correction checkpoint. The defect is exposed when beginSave re-captures A
        // and allocates a newer order than B's. This fixture does not model the leaving-page carry,
        // so C is a realistic extra page, not a strict necessity for the failure.
        val file = PreferenceFile()
        val preferences = file.reopen()
        val a = GuidedPage(page)
        val b = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000022"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000023")))
        val c = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000024"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000025")))
        val staged = listOf(a, b, c)
        val renderer = realCorrectionRenderer()
        val methods = SelectedGuidedMethods(preferences) { true }
        fun reviewOn(record: GuidedPage) = AtelierDraftView(
            document.value, publicationGeneration, null, true, 2, record.page.pageId, null,
            staged.mapIndexed { ordinal, item ->
                DocumentPage(item.page.pageId, item.page.sourceId, item.page.recipeRevision, ordinal)
            },
        )
        fun open(record: GuidedPage, draft: AtelierDraftView): EditorSession {
            val actions = methods.bindEditor(shapeActivation, draft, record.page, record.actions())
            return EditorSession(document.value, record.page.pageId.value, actions, renderer, this).also { advanceUntilIdle() }
        }

        var draft = reviewOn(a)
        var editor = open(a, draft)
        try {
            editor.chooseLook("gray")
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            b.page = b.page.copy(documentRevision = a.page.documentRevision)
            c.page = c.page.copy(documentRevision = a.page.documentRevision)
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(b) }
            editor.close()
            editor = open(b, draft)

            editor.chooseLook("natural")
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            c.page = c.page.copy(documentRevision = b.page.documentRevision)
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(c) }
            editor.close()
            editor = open(c, draft)

            // C is untouched, so it leaves no correction checkpoint.
            assertTrue(editor.checkpointForNavigation())
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(a) }
            editor.close()
            editor = open(a, draft)
            assertEquals(EditorLookCard.GRAY, editor.deliberateCorrectionForPublication())

            val pending = methods.beginSave(shapeActivation, draft, editor, preferences)
            assertTrue(editor.checkpointForNavigation())
            val selected = checkNotNull(editor.state.value.page)
            val input = freezeGuidedAtelierReview(shapeActivation, draft, selected) { id ->
                staged.single { it.page.pageId == id }.page
            }
            val publication = pending(input)
            val finalRenderer = publication?.observe(renderer) ?: renderer
            for (reviewed in input.reviewed) {
                finalRenderer.render(publicationRequest(reviewed)).use {
                    assertEquals(RenderStatus.OK, it.status)
                }
            }
            val delivery = SelectedAtelierCompletion().publish(input) {
                SelectedAtelierCompletion.Receipt(input.issuedAt.copy(number = input.issuedAt.number + 1),
                    input.reviewed.first().documentId, input.reviewed.map { it.pageId })
            }
            publication?.accept(delivery.receipt.document, delivery.receipt.pages)
            assertEquals("The newer B Natural must win over the older restored A Gray",
                listOf("natural"), file.correctionWrites)
            assertEquals(EditorLookCard.NATURAL, preferences.correction())
            assertEquals(BinaryRecipe.GrayscaleV1, a.page.recipe.binary)
            assertEquals(AppearanceRecipe.NaturalLV1::class, b.page.recipe.appearance::class)
        } finally {
            editor.close()
        }
    }

    @Test fun selectedCrossPageShadowMustNotDropNewerNaturalBeforeSave() = runTest {
        // B's own Natural must survive A's different-page carry. Every leaving checkpoint is
        // passed through the real initialGuidedCorrection seam, including null, and every saved
        // page syncs the document revision on the other staged pages.
        val file = PreferenceFile()
        val preferences = file.reopen()
        val a = GuidedPage(page)
        val b = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000022"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000023")))
        val c = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000024"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000025")))
        val staged = listOf(a, b, c)
        val renderer = realCorrectionRenderer()
        val methods = SelectedGuidedMethods(preferences) { true }
        fun reviewOn(record: GuidedPage) = AtelierDraftView(
            document.value, publicationGeneration, null, true, 2, record.page.pageId, null,
            staged.mapIndexed { ordinal, item ->
                DocumentPage(item.page.pageId, item.page.sourceId, item.page.recipeRevision, ordinal)
            },
        )
        fun open(record: GuidedPage, draft: AtelierDraftView, carried: GuidedCorrectionCheckpoint? = null): EditorSession {
            val actions = methods.bindEditor(shapeActivation, draft, record.page, record.actions(carried))
            return EditorSession(document.value, record.page.pageId.value, actions, renderer, this).also { advanceUntilIdle() }
        }

        var draft = reviewOn(a)
        var editor = open(a, draft)
        try {
            editor.chooseLook("gray")
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            val aGray = checkNotNull(editor.checkpointedGuidedCorrection())
            b.page = b.page.copy(documentRevision = a.page.documentRevision)
            c.page = c.page.copy(documentRevision = a.page.documentRevision)
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(b) }
            editor.close()
            editor = open(b, draft, carried = aGray)

            editor.chooseLook("natural")
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            val bNatural = checkNotNull(editor.checkpointedGuidedCorrection())
            a.page = a.page.copy(documentRevision = b.page.documentRevision)
            c.page = c.page.copy(documentRevision = b.page.documentRevision)
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(c) }
            editor.close()
            editor = open(c, draft, carried = bNatural)

            assertTrue(editor.checkpointForNavigation())
            val cNone = editor.checkpointedGuidedCorrection()
            assertNull(cNone)
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(a) }
            editor.close()
            editor = open(a, draft, carried = cNone)
            assertEquals(EditorLookCard.GRAY, editor.deliberateCorrectionForPublication())
            assertTrue(editor.checkpointForNavigation())
            val aAgain = checkNotNull(editor.checkpointedGuidedCorrection())

            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(b) }
            editor.close()
            editor = open(b, draft, carried = aAgain)
            assertEquals("A's different checkpoint must not erase B's restored Natural",
                EditorLookCard.NATURAL, editor.deliberateCorrectionForPublication())
            assertTrue(editor.checkpointForNavigation())
            val bAgain = checkNotNull(editor.checkpointedGuidedCorrection())
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(c) }
            editor.close()
            editor = open(c, draft, carried = bAgain)

            val pending = methods.beginSave(shapeActivation, draft, editor, preferences)
            assertTrue(editor.checkpointForNavigation())
            val selected = checkNotNull(editor.state.value.page)
            val input = freezeGuidedAtelierReview(shapeActivation, draft, selected) { id ->
                staged.single { it.page.pageId == id }.page
            }
            val publication = pending(input)
            val finalRenderer = publication?.observe(renderer) ?: renderer
            for (reviewed in input.reviewed) {
                finalRenderer.render(publicationRequest(reviewed)).use {
                    assertEquals(RenderStatus.OK, it.status)
                }
            }
            val delivery = SelectedAtelierCompletion().publish(input) {
                SelectedAtelierCompletion.Receipt(input.issuedAt.copy(number = input.issuedAt.number + 1),
                    input.reviewed.first().documentId, input.reviewed.map { it.pageId })
            }
            publication?.accept(delivery.receipt.document, delivery.receipt.pages)
            assertEquals("B Natural must still be the latest surviving method after the A carry",
                listOf("natural"), file.correctionWrites)
            assertEquals(EditorLookCard.NATURAL, preferences.correction())
            assertEquals(BinaryRecipe.GrayscaleV1, a.page.recipe.binary)
            assertEquals(AppearanceRecipe.NaturalLV1::class, b.page.recipe.appearance::class)
        } finally {
            editor.close()
        }
    }

    /** Capability-faithful provider stub for admission/proof structure. It never renders pixels and is not a neural execution witness. */
    private class SupportedNeuralRuntime(providerReference: ProviderReference) : ProviderAppearanceRuntime {
        override val reference = providerReference
        override val runtime = "fixture"
        override val precision = "fp32"
        override val assetBytes = 1L
        override val returnsDetachedImage = true
        override fun availability(checkpoint: () -> Unit) = ProviderAppearanceRuntime.Availability.READY
        override fun importModel(checkpoint: () -> Unit, source: () -> InputStream) = error("fixture provider imports no model")
        override fun workspaceBytes(width: Int, height: Int) = 0L
        override fun render(input: RgbImage, recipe: app.pristinepage.core.recipe.AppearanceRecipe.ProviderAppearanceV1,
            protection: ProtectionMask?, checkpoint: () -> Unit): RgbImage = error("fixture provider renders no pixels")
    }

    private inner class BatchLearningFixture(
        private val admission: ClassicalRecipeAdmission = ClassicalRecipeAdmission(),
    ) : AutoCloseable {
        val file = PreferenceFile()
        val activation = LibraryActivation("00000000-0000-4000-8000-000000000008", 1)
        val document = DocumentId("00000000-0000-0000-0000-000000000001")
        val source = SourceId("00000000-0000-0000-0000-000000000003")
        val original = Recipe(geometry = GeometryRecipe.None(binding))
        var pages = listOf(
            EditablePage(document, 1, PageId("00000000-0000-0000-0000-000000000010"), source, 1,
                RecipeCodec.hash(original), original),
            EditablePage(document, 1, PageId("00000000-0000-0000-0000-000000000011"), source, 1,
                RecipeCodec.hash(original), original),
        )
        private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        var proof: BatchCorrectionProof? = null
        val owner = BatchEditViewModel(
            loadAlbum = { _, _ -> album() },
            loadPages = { _, _ -> pages },
            applyBatch = { _, id, revision, changes ->
                assertEquals(document, id)
                if (revision != pages.first().documentRevision) {
                    DocumentMutationResult.Conflict(pages.first().documentRevision)
                } else {
                    val byId = changes.associateBy { it.pageId }
                    // A document batch advances the album revision once even when only a later
                    // page changed; otherwise a one-page edit of page two looks unconfirmed.
                    val nextDocumentRevision = revision + 1
                    pages = pages.map { page ->
                        val change = byId[page.pageId]
                        if (change == null) page.copy(documentRevision = nextDocumentRevision)
                        else page.copy(documentRevision = nextDocumentRevision,
                            recipeRevision = page.recipeRevision + 1, recipe = change.recipe,
                            recipeHash = RecipeCodec.hash(change.recipe))
                    }
                    DocumentMutationResult.Applied(nextDocumentRevision,
                        changes.map { it.pageId }, UndoId("00000000-0000-4000-8000-000000000012"))
                }
            },
            undoBatch = { _, _, _ ->
                DocumentMutationResult.Applied(pages.first().documentRevision, pages.map { it.pageId }, null)
            },
            onPagesSaved = { _, _, _ -> },
            onUnconfirmedMutation = {},
            scope = scope,
            draftAdmission = { admission },
            batchPreferences = file.reopen(),
        )

        fun album() = DocumentOverview(
            DocumentSummary(document, "Synthetic album", pages.first().documentRevision, pages.size, false),
            pages.mapIndexed { ordinal, page -> DocumentPage(page.pageId, page.sourceId, page.recipeRevision, ordinal) },
        )

        fun start() {
            owner.open(activation, album())
        }

        fun grayOnFirst() {
            owner.edit { toggle(pages.first().pageId); null }
            owner.edit { chooseLook(BatchLook.GRAY) }
            owner.edit { clearSelection(); null }
        }

        fun doneAndAssertSaved() {
            owner.done()
            val saved = owner.state.value
            assertEquals(BatchHost(undo = UndoId("00000000-0000-4000-8000-000000000012"), savedDocument = document,
                savedRevision = 2L, issuingActivation = activation), saved)
            assertEquals(UndoId("00000000-0000-4000-8000-000000000012"), saved.undoFor(activation, album().document))
        }

        suspend fun makeProof(index: Int = 0): BatchCorrectionProof {
            val session = checkNotNull(owner.draft)
            val page = pages[index]
            val request = batchPreviewRequest(page, session.recipes.getValue(page.pageId),
                session.previewGeneration(page.pageId))
            val rendered = realCorrectionRenderer().render(request).use {
                BatchCorrectionProof(request, it.stages.toList())
            }
            proof = rendered
            return rendered
        }

        fun accept(proof: BatchCorrectionProof, index: Int = 0): Boolean {
            val session = checkNotNull(owner.draft)
            return owner.acceptPreview(activation, session, pages[index], proof.request, proof)
        }

        fun selectAndLook(index: Int, look: BatchLook) {
            owner.edit { toggle(pages[index].pageId); null }
            owner.edit { chooseLook(look) }
            owner.edit { clearSelection(); null }
        }

        override fun close() {
            scope.cancel()
        }
    }

    @Test fun albumDeliberateGrayIsRememberedOnceAfterConfirmedDone() = runTest {
        val fixture = BatchLearningFixture()
        try {
            fixture.start()
            fixture.grayOnFirst()
            fixture.makeProof()
            val proof = checkNotNull(fixture.proof)
            val session = checkNotNull(fixture.owner.draft)
            val page = fixture.pages.first()
            assertEquals("The positive preview must match the exact pending page request",
                batchPreviewRequest(page, session.recipes.getValue(page.pageId), session.previewGeneration(page.pageId)),
                proof.request)
            assertTrue("The positive preview must prove the deliberate Gray", proof.proves(BatchLook.GRAY))
            assertTrue("The real accepted preview must reach the live session", fixture.accept(proof))
            fixture.doneAndAssertSaved()
            assertEquals("A confirmed album Done must save the exact deliberate Gray",
                fixture.original.copy(binary = BinaryRecipe.GrayscaleV1), fixture.pages.first().recipe)
            assertEquals("A confirmed album Done must remember the exact deliberate Gray once",
                listOf("gray"), fixture.file.correctionWrites)
        } finally { fixture.close() }
    }

    @Test fun albumTwoEligiblePagesLearnFromTheOneAcceptedPreview() = runTest {
        // Regression witness for BatchEditSession.latestCorrection taking the first changed member
        // of a multi-page Look and returning null because that particular page was never rendered.
        // The command's other changed page has an exact accepted preview and must be the remembered one.
        val fixture = BatchLearningFixture()
        try {
            fixture.start()
            fixture.owner.edit { selectAll(); chooseLook(BatchLook.GRAY); clearSelection(); null }
            val proof = fixture.makeProof(1)
            assertTrue("Only the second page's preview was accepted", fixture.accept(proof, 1))
            fixture.doneAndAssertSaved()
            val gray = fixture.original.copy(binary = BinaryRecipe.GrayscaleV1)
            assertEquals("Both changed pages must save the deliberate Gray", listOf(gray, gray),
                fixture.pages.map { it.recipe })
            assertEquals("The accepted second page must teach Gray exactly once even though the first was not rendered",
                listOf("gray"), fixture.file.correctionWrites)
        } finally { fixture.close() }
    }

    @Test fun albumMixedLookDoesNotLearnFromAStrengthOnlyPage() = runTest {
        // Control that constrains the latestCorrection fix: the first page really changes method
        // and has no accepted preview, while the second page already used Natural and only its
        // strength is reset. A repair that merely skips unproven members must not learn the
        // tuning-only page: method change, saved membership and exact delivery must coincide.
        val tuned = EditorLooks.select(recipe, "natural").let {
            it.copy(appearance = (it.appearance as AppearanceRecipe.NaturalLV1).copy(strength = .5))
        }
        val fixture = BatchLearningFixture()
        try {
            fixture.pages = listOf(fixture.pages[0], fixture.pages[1].copy(recipe = tuned, recipeHash = RecipeCodec.hash(tuned)))
            fixture.start()
            fixture.owner.edit { selectAll(); chooseLook(BatchLook.NATURAL); clearSelection(); null }
            val proof = fixture.makeProof(1)
            assertTrue(fixture.accept(proof, 1))
            fixture.doneAndAssertSaved()
            assertTrue("A strength-only page must never inherit another page's deliberate method change",
                fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun albumRestoredSiblingDoesNotHideEarlierAcceptedGray() = runTest {
        // A is the only saved method change. B starts Gray, deliberately goes to Natural, then
        // deliberately returns to the exact original Gray. B is net unchanged and cannot be the
        // learned page; A's older confirmation must still survive B's newer transient choices.
        val fixture = BatchLearningFixture()
        try {
            val gray = EditorLooks.select(fixture.original, "gray")
            fixture.pages = listOf(fixture.pages[0],
                fixture.pages[1].copy(recipe = gray, recipeHash = RecipeCodec.hash(gray)))
            fixture.start()
            fixture.selectAndLook(0, BatchLook.GRAY)
            assertTrue(fixture.accept(fixture.makeProof(0)))
            fixture.selectAndLook(1, BatchLook.NATURAL)
            fixture.selectAndLook(1, BatchLook.GRAY)
            fixture.doneAndAssertSaved()
            assertEquals("The only saved page must keep the deliberate Gray", gray, fixture.pages[0].recipe)
            assertEquals("The restored sibling must not be saved again", 1L, fixture.pages[1].recipeRevision)
            assertEquals("The restored sibling must be byte-identical to its original Gray", gray, fixture.pages[1].recipe)
            assertEquals("Only A's exact accepted Gray may be remembered", listOf("gray"), fixture.file.correctionWrites)
            assertEquals("Settings must retain the earlier A confirmation", "gray", fixture.file.values["confirmed-correction-v1"])
        } finally { fixture.close() }
    }

    @Test fun albumNewerSavedMethodWithoutProofDoesNotReviveEarlierGray() = runTest {
        // Counter-control: B really changes method and remains in the saved set, but lacks a
        // matching preview. The newest surviving action is B, so A's earlier Gray must not be
        // revived by a repair that merely continues past a command with no eligible member.
        val fixture = BatchLearningFixture()
        try {
            fixture.start()
            fixture.selectAndLook(0, BatchLook.GRAY)
            assertTrue(fixture.accept(fixture.makeProof(0)))
            fixture.selectAndLook(1, BatchLook.NATURAL)
            fixture.doneAndAssertSaved()
            assertEquals(fixture.original.copy(binary = BinaryRecipe.GrayscaleV1), fixture.pages[0].recipe)
            assertEquals(EditorLooks.select(fixture.original, "natural"), fixture.pages[1].recipe)
            assertEquals("B must really be saved", 2L, fixture.pages[1].recipeRevision)
            assertTrue("A must not be revived past B's newer unproven saved method",
                fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun albumDoneWithoutExactExecutionProofWritesNothing() = runTest {
        for (mismatch in listOf(false, true)) {
            val fixture = BatchLearningFixture()
            try {
                fixture.start()
                fixture.grayOnFirst()
                if (mismatch) {
                    val proof = fixture.makeProof()
                    assertFalse("A mismatched request must not be accepted",
                        fixture.accept(proof.copy(request = proof.request.copy(
                            recipeRevision = proof.request.recipeRevision + 99))))
                }
                fixture.doneAndAssertSaved()
                assertTrue("Missing or mismatched execution must not teach", fixture.file.correctionWrites.isEmpty())
            } finally { fixture.close() }
        }
    }

    @Test fun albumDiscardedSessionProofCannotTeachTheNextSession() = runTest {
        val fixture = BatchLearningFixture()
        try {
            fixture.start()
            fixture.selectAndLook(0, BatchLook.GRAY)
            val proof = fixture.makeProof()
            assertTrue(fixture.accept(proof))
            val oldSession = checkNotNull(fixture.owner.draft)
            fixture.owner.cancel()
            fixture.start()
            assertFalse("A discarded session's preview must not be accepted by its successor",
                fixture.owner.acceptPreview(fixture.activation, oldSession, fixture.pages.first(), proof.request, proof))
            fixture.owner.done()
            assertTrue(fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun albumRotationAfterAcceptedPreviewDoesNotTeach() = runTest {
        val fixture = BatchLearningFixture()
        try {
            fixture.start()
            fixture.selectAndLook(0, BatchLook.GRAY)
            assertTrue(fixture.accept(fixture.makeProof()))
            fixture.owner.edit { toggle(fixture.pages.first().pageId); rotateClockwise(); clearSelection(); null }
            fixture.doneAndAssertSaved()
            assertTrue("A rotation after the accepted preview invalidates the proof", fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun albumRotateThenGrayThenUndoDoesNotTeachNone() = runTest {
        val fixture = BatchLearningFixture()
        try {
            fixture.start()
            fixture.owner.edit { toggle(fixture.pages.first().pageId); rotateClockwise(); null }
            fixture.owner.edit { chooseLook(BatchLook.GRAY) }
            fixture.owner.edit { clearSelection(); null }
            fixture.owner.edit { undo(); null }
            fixture.doneAndAssertSaved()
            assertTrue("Undo must not turn a rotated unreviewed page into a learned None", fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun albumUndoOfANewerNaturalKeepsTheEarlierGray() = runTest {
        val fixture = BatchLearningFixture()
        try {
            fixture.start()
            fixture.selectAndLook(0, BatchLook.GRAY)
            assertTrue(fixture.accept(fixture.makeProof(0)))
            fixture.selectAndLook(1, BatchLook.NATURAL)
            assertTrue(fixture.accept(fixture.makeProof(1), 1))
            fixture.owner.edit { undo(); null }
            fixture.doneAndAssertSaved()
            assertEquals("Undo of B must not erase A's surviving Gray",
                listOf("gray"), fixture.file.correctionWrites)
        } finally { fixture.close() }
    }

    @Test fun albumAlreadyGrayProofCannotTeachAnUnrenderedChangedPage() = runTest {
        val gray = EditorLooks.select(recipe, "gray")
        val fixture = BatchLearningFixture()
        try {
            fixture.pages = listOf(
                fixture.pages[0].copy(recipe = gray, recipeHash = RecipeCodec.hash(gray)),
                fixture.pages[1],
            )
            fixture.start()
            fixture.owner.edit { toggle(fixture.pages[0].pageId); toggle(fixture.pages[1].pageId); null }
            fixture.owner.edit { chooseLook(BatchLook.GRAY) }
            fixture.owner.edit { clearSelection(); null }
            assertTrue(fixture.accept(fixture.makeProof(0)))
            fixture.doneAndAssertSaved()
            assertTrue("An already-Gray page's proof must not teach an unrendered changed page",
                fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun albumNeuralStrengthOnlyDoesNotTeach() = runTest {
        // A real Light to Medium tuning on a supported provider seam: admission sees READY with the
        // exact reference, the request carries an exact gcdr_gc proof, and the saved recipe is Medium.
        // Only the method choice is absent, so Done must save Medium without teaching a method.
        val light = EditorLooks.select(recipe, "neural-light")
        val method = light.appearance as AppearanceRecipe.ProviderAppearanceV1
        val runtime = SupportedNeuralRuntime(ProviderReference(method.providerId, method.contractVersion,
            method.assetSha256, method.variantId, method.profileSha256))
        val fixture = BatchLearningFixture(ClassicalRecipeAdmission(runtime))
        try {
            fixture.pages = fixture.pages.map { it.copy(recipe = light, recipeHash = RecipeCodec.hash(light)) }
            fixture.start()
            fixture.owner.edit { toggle(fixture.pages.first().pageId); chooseLook(BatchLook.NEURAL_MEDIUM); clearSelection(); null }
            val session = checkNotNull(fixture.owner.draft)
            val page = fixture.pages.first()
            val request = batchPreviewRequest(page, session.recipes.getValue(page.pageId), session.previewGeneration(page.pageId))
            val tuned = request.recipe.appearance as AppearanceRecipe.ProviderAppearanceV1
            val proof = BatchCorrectionProof(request, listOf(StageRecord("gcdr_gc", 1,
                ProviderIdentity(tuned.providerId, tuned.contractVersion, tuned.assetSha256, runtime.runtime, runtime.precision),
                "OK", request.output.size, request.output.size, emptyList())))
            assertTrue("The supported Light to Medium request must be accepted", fixture.accept(proof, 0))
            fixture.doneAndAssertSaved()
            val saved = fixture.pages.first().recipe.appearance as AppearanceRecipe.ProviderAppearanceV1
            assertEquals("The current build must actually save the Medium tuning", GcdrNetGc.MEDIUM, saved.strength, 0.0)
            assertEquals(method.providerId, saved.providerId)
            assertTrue("A strength-only change must not teach a method", fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    @Test fun albumNarrowPerspectiveSaveDoesNotReconstructPreview() = runTest {
        // PointPx controls are source-center fractions. A 1000x10 source with a full quad and one
        // clockwise output turn targets 10x1000; the 192 preview limit floors that to 1x192, which
        // GeometrySizing rejects for geometric output. The rejection must happen at the preview
        // boundary, not be replaced by a Done-time reconstruction or an unrelated constructor error.
        val source = SourceBinding("c".repeat(64), PixelSize(1000, 10), "fixture-srgb-v1")
        val quad = QuadPx(PointPx(0.0, 0.0), PointPx(1.0, 0.0), PointPx(1.0, 1.0), PointPx(0.0, 1.0))
        val narrow = Recipe(geometry = GeometryRecipe.Perspective(source, quad))
        val fixture = BatchLearningFixture()
        try {
            fixture.pages = listOf(EditablePage(fixture.document, 1,
                PageId("00000000-0000-0000-0000-000000000020"), fixture.source, 1,
                RecipeCodec.hash(narrow), narrow))
            fixture.start()
            fixture.owner.edit { selectAll(); rotateClockwise() }
            val session = checkNotNull(fixture.owner.draft)
            val page = fixture.pages.first()
            val failure = assertFailsWith<IllegalArgumentException>("Thin geometric preview must fail at its own sizing boundary") {
                batchPreviewRequest(page, session.recipes.getValue(page.pageId), session.previewGeneration(page.pageId))
            }
            assertTrue("The failure must be the geometric singleton-axis guard, not an unrelated error",
                failure.message.orEmpty().contains("singleton axis"))
            fixture.doneAndAssertSaved()
            val saved = fixture.pages.first().recipe
            assertEquals(1, saved.geometry.outputQuarterTurns)
            assertEquals(narrow.appearance, saved.appearance)
            assertEquals(narrow.binary, saved.binary)
            assertTrue("Done must not reconstruct or learn from the rejected narrow preview",
                fixture.file.correctionWrites.isEmpty())
        } finally { fixture.close() }
    }

    private inner class SelectedReady(
        val file: PreferenceFile, val methods: SelectedGuidedMethods, val publication: SelectedGuidedPublication,
        val input: ApplicationServices.AtelierSave, val editor: EditorSession, val draft: AtelierDraftView,
        val page: GuidedPage, val renderer: RenderCoordinator, val preferences: AutomaticRecipePreferences,
    ) : AutoCloseable {
        override fun close() = editor.close()

        suspend fun render() {
            publication.observe(renderer).render(publicationRequest(page.page)).use {
                assertEquals(RenderStatus.OK, it.status)
            }
        }

        suspend fun accept(pages: List<PageId> = input.reviewed.map { it.pageId }) {
            val delivery = SelectedAtelierCompletion().publish(input) {
                SelectedAtelierCompletion.Receipt(input.issuedAt.copy(number = input.issuedAt.number + 1),
                    input.reviewed.first().documentId, pages)
            }
            publication.accept(delivery.receipt.document, delivery.receipt.pages)
        }
    }

    private suspend fun TestScope.readySelected(): SelectedReady {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val a = GuidedPage(page)
        val renderer = realCorrectionRenderer()
        val methods = SelectedGuidedMethods(preferences) { true }
        fun review() = AtelierDraftView(document.value, publicationGeneration, null, true, 2, a.page.pageId, null,
            listOf(DocumentPage(a.page.pageId, a.page.sourceId, a.page.recipeRevision, 0)))
        val draft = review()
        val editor = EditorSession(document.value, a.page.pageId.value,
            methods.bindEditor(shapeActivation, draft, a.page, a.actions()), renderer, this)
        editor.also { advanceUntilIdle() }
        editor.chooseLook("gray")
        advanceUntilIdle()
        val pending = methods.beginSave(shapeActivation, draft, editor, preferences)
        assertTrue(editor.checkpointForNavigation())
        val selected = checkNotNull(editor.state.value.page)
        val input = freezeGuidedAtelierReview(shapeActivation, draft, selected) { a.page }
        val publication = checkNotNull(pending(input))
        return SelectedReady(file, methods, publication, input, editor, draft, a, renderer, preferences)
    }

    @Test fun selectedStaleActivationCannotProduceAPublication() = runTest {
        val ready = readySelected()
        try {
            assertNull(ready.methods.beginSave(shapeActivation.copy(number = shapeActivation.number + 1),
                ready.draft, ready.editor, ready.preferences)(ready.input))
        } finally { ready.close() }
    }

    @Test fun selectedDeliveredPageCountMismatchCannotTeach() = runTest {
        val ready = readySelected()
        try {
            ready.render()
            ready.accept(listOf(ready.page.page.pageId, ready.page.page.pageId))
            assertTrue(ready.file.correctionWrites.isEmpty())
        } finally { ready.close() }
    }

    @Test fun selectedRetainedGraySurvivesAnUncapturableDisplayedPage() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val a = GuidedPage(page)
        val b = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000022"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000023")))
        val staged = listOf(a, b)
        val renderer = realCorrectionRenderer()
        val methods = SelectedGuidedMethods(preferences) { true }
        fun reviewOn(record: GuidedPage) = AtelierDraftView(document.value, publicationGeneration, null, true, 2,
            record.page.pageId, null, staged.mapIndexed { ordinal, item ->
                DocumentPage(item.page.pageId, item.page.sourceId, item.page.recipeRevision, ordinal)
            })
        var draft = reviewOn(a)
        var editor = EditorSession(document.value, a.page.pageId.value,
            methods.bindEditor(shapeActivation, draft, a.page, a.actions()), renderer, this).also { advanceUntilIdle() }
        try {
            editor.chooseLook("gray")
            advanceUntilIdle()
            assertTrue(editor.checkpointForNavigation())
            b.page = b.page.copy(documentRevision = a.page.documentRevision)
            draft = methods.navigate(shapeActivation, draft, editor) { reviewOn(b) }
            editor.close()
            editor = EditorSession(document.value, b.page.pageId.value,
                methods.bindEditor(shapeActivation, draft, b.page, b.actions()), renderer, this).also { advanceUntilIdle() }
            editor.chooseLook("natural")
            advanceUntilIdle()
            assertTrue(editor.state.value.dirty)
            val pending = methods.beginSave(shapeActivation, draft, editor, preferences)
            val selected = checkNotNull(editor.state.value.page)
            val input = freezeGuidedAtelierReview(shapeActivation, draft, selected) { id ->
                staged.single { it.page.pageId == id }.page
            }
            val publication = checkNotNull(pending(input))
            publication.observe(renderer).render(publicationRequest(a.page)).use {
                assertEquals(RenderStatus.OK, it.status)
            }
            assertEquals("Renders alone cannot write the default", emptyList<String>(), file.correctionWrites)
            val delivery = SelectedAtelierCompletion().publish(input) {
                SelectedAtelierCompletion.Receipt(input.issuedAt.copy(number = input.issuedAt.number + 1),
                    input.reviewed.first().documentId, input.reviewed.map { it.pageId })
            }
            publication.accept(delivery.receipt.document, delivery.receipt.pages)
            assertEquals(listOf("gray"), file.correctionWrites)
        } finally { editor.close() }
    }

    @Test fun selectedCanceledFinalRenderCannotTeach() = runTest {
        val ready = readySelected()
        try {
            ready.publication.observe(object : RenderCoordinator {
                override suspend fun render(request: RenderRequest) =
                    RenderResult(request, RenderStatus.CANCELED, null, emptyList(), emptyList())
            }).render(publicationRequest(ready.page.page)).close()
            ready.accept()
            assertTrue(ready.file.correctionWrites.isEmpty())
        } finally { ready.close() }
    }

    @Test fun selectedReplayWithoutObservedRenderCannotTeach() = runTest {
        val ready = readySelected()
        try {
            ready.accept()
            assertTrue(ready.file.correctionWrites.isEmpty())
        } finally { ready.close() }
    }

    @Test fun selectedAppendDraftCannotLearn() = runTest {
        val ready = readySelected()
        try {
            assertNull(ready.methods.beginSave(shapeActivation, ready.draft.copy(target = document),
                ready.editor, ready.preferences)(ready.input))
        } finally { ready.close() }
    }

    @Test fun selectedAppendDeliberateGrayReachesPendingEligibilityWithoutPreferenceWrite() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val a = GuidedPage(page)
        val appendTarget = DocumentId("00000000-0000-4000-8000-000000000099")
        val methods = SelectedGuidedMethods(preferences) { true }
        // The private draft/staging document and the Selected destination are distinct identities; the page stays bound to the draft.
        // The switched-target refusal remains selectedAppendDraftCannotLearn; this fixture binds a distinct append target from the start.
        fun review() = AtelierDraftView(document.value, publicationGeneration, appendTarget, true, 2,
            a.page.pageId, null, listOf(DocumentPage(a.page.pageId, a.page.sourceId, a.page.recipeRevision, 0)))
        val draft = review()
        val renderer = realCorrectionRenderer()
        val editor = EditorSession(document.value, a.page.pageId.value,
            methods.bindEditor(shapeActivation, draft, a.page, a.actions()), renderer, this)
        editor.also { advanceUntilIdle() }
        try {
            editor.chooseLook("gray")
            advanceUntilIdle()
            val pending = methods.beginSave(shapeActivation, draft, editor, preferences)
            assertTrue(editor.checkpointForNavigation())
            val selected = checkNotNull(editor.state.value.page)
            val input = freezeGuidedAtelierReview(shapeActivation, draft, selected) { a.page }
            assertEquals("The reviewed new page must retain the deliberate Gray checkpoint",
                BinaryRecipe.GrayscaleV1, input.reviewed.single().recipe.binary)
            val publication = pending(input)
            assertTrue("No preference write may occur through the pending source",
                file.correctionWrites.isEmpty())
            assertNotNull("A bound Selected append with a deliberate Gray checkpoint must reach pending final-render eligibility",
                publication)
        } finally {
            editor.close()
        }
    }

    private fun appendDraft(target: DocumentId, guided: GuidedPage): AtelierDraftView =
        AtelierDraftView(document.value, publicationGeneration, target, true, 2,
            guided.page.pageId, null, listOf(DocumentPage(guided.page.pageId, guided.page.sourceId, guided.page.recipeRevision, 0)))

    private fun TestScope.appendEditor(
        draft: AtelierDraftView,
        guided: GuidedPage,
        methods: SelectedGuidedMethods,
        renderer: RenderCoordinator,
    ): EditorSession = EditorSession(document.value, guided.page.pageId.value,
        methods.bindEditor(shapeActivation, draft, guided.page, guided.actions()), renderer, this)
        .also { advanceUntilIdle() }

    @Test fun selectedAppendTargetSwitchCannotReuseBoundAppendEligibility() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val methods = SelectedGuidedMethods(preferences) { true }
        val a = GuidedPage(page)
        val b = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000022"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000023")))
        val renderer = realCorrectionRenderer()
        val aDraft = appendDraft(DocumentId("00000000-0000-4000-8000-000000000099"), a)
        val bDraft = appendDraft(DocumentId("00000000-0000-4000-8000-000000000098"), b)
        val aEditor = appendEditor(aDraft, a, methods, renderer)
        val bEditor = appendEditor(bDraft, b, methods, renderer)
        try {
            aEditor.chooseLook("gray")
            advanceUntilIdle()
            val aPending = methods.beginSave(shapeActivation, aDraft, aEditor, preferences)
            assertTrue(aEditor.checkpointForNavigation())
            val aInput = freezeGuidedAtelierReview(shapeActivation, aDraft, checkNotNull(aEditor.state.value.page)) { a.page }
            assertNotNull("The bound append setup must reach pending eligibility", aPending(aInput))

            bEditor.chooseLook("gray")
            advanceUntilIdle()
            val bPending = methods.beginSave(shapeActivation, bDraft, bEditor, preferences)
            assertTrue(bEditor.checkpointForNavigation())
            val bInput = freezeGuidedAtelierReview(shapeActivation, bDraft, checkNotNull(bEditor.state.value.page)) { b.page }
            assertNull("A different append target must not inherit the bound A eligibility", bPending(bInput))
            assertTrue("The switched-target control must not write preferences", file.correctionWrites.isEmpty())
        } finally {
            aEditor.close()
            bEditor.close()
        }
    }

    @Test fun selectedAppendAcceptWritesOnlyForExactPositionalDestinations() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val a = GuidedPage(page)
        val b = GuidedPage(page.copy(pageId = PageId("00000000-0000-4000-8000-000000000032"),
            sourceId = SourceId("00000000-0000-4000-8000-000000000033")))
        val staged = listOf(a, b)
        val appendTarget = DocumentId("00000000-0000-4000-8000-000000000099")
        val otherDocument = DocumentId("00000000-0000-4000-8000-000000000097")
        // The planner returns destination ids in reviewed order; they are deliberately disjoint from the staged ids.
        val destination = listOf(PageId("00000000-0000-4000-8000-000000000041"),
            PageId("00000000-0000-4000-8000-000000000042"))
        val methods = SelectedGuidedMethods(preferences) { true }
        val draft = AtelierDraftView(document.value, publicationGeneration, appendTarget, true, 2,
            a.page.pageId, null, staged.mapIndexed { ordinal, item ->
                DocumentPage(item.page.pageId, item.page.sourceId, item.page.recipeRevision, ordinal)
            })
        val renderer = realCorrectionRenderer()
        val editor = EditorSession(document.value, a.page.pageId.value,
            methods.bindEditor(shapeActivation, draft, a.page, a.actions()), renderer, this)
            .also { advanceUntilIdle() }
        try {
            editor.chooseLook("gray")
            advanceUntilIdle()
            val pending = methods.beginSave(shapeActivation, draft, editor, preferences)
            assertTrue(editor.checkpointForNavigation())
            val input = freezeGuidedAtelierReview(shapeActivation, draft, checkNotNull(editor.state.value.page)) { id ->
                staged.single { it.page.pageId == id }.page
            }
            val publication = checkNotNull(pending(input))
            publication.observe(renderer).render(publicationRequest(a.page)).use {
                assertEquals(RenderStatus.OK, it.status)
            }
            assertTrue("A render proof alone must not write", file.correctionWrites.isEmpty())
            publication.accept(otherDocument, destination)
            assertTrue("A destination outside the frozen append target must not write", file.correctionWrites.isEmpty())
            publication.accept(appendTarget, destination.take(1))
            assertTrue("A wrong-length destination list must not write", file.correctionWrites.isEmpty())
            publication.accept(appendTarget, listOf(a.page.pageId, destination[1]))
            assertTrue("A destination repeating a staged id must not write", file.correctionWrites.isEmpty())
            publication.accept(appendTarget, listOf(destination[0], destination[0]))
            assertTrue("A destination list with a duplicate must not write", file.correctionWrites.isEmpty())
            publication.accept(appendTarget, destination)
            assertEquals("The positional append destination must confirm the reviewed Gray exactly once",
                listOf("gray"), file.correctionWrites)
            publication.accept(appendTarget, destination)
            assertEquals("A second accept of the same returned list must not write again",
                listOf("gray"), file.correctionWrites)
            assertTrue("This conversion publishes no Shape", file.shapeWrites.isEmpty())
        } finally {
            editor.close()
        }
    }

    @Test fun guidedDiscardRestoresTheAppliedGrayChoiceUntilExactFinalDelivery() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val guided = GuidedPage(page)
        val editor = EditorSession(document.value, pageId.value, guided.actions(), Renderer(), this)
        advanceUntilIdle()
        editor.chooseLook("gray")
        editor.apply()
        advanceUntilIdle()
        val applied = guided.page
        assertEquals(BinaryRecipe.GrayscaleV1, applied.recipe.binary)
        assertEquals(EditorLookCard.GRAY, editor.deliberateCorrectionForPublication())
        assertTrue(file.correctionWrites.isEmpty())

        editor.chooseLook("natural")
        assertTrue(editor.state.value.dirty)
        assertEquals(EditorLookCard.NATURAL, editor.deliberateCorrectionForPublication())
        editor.discard()
        assertEquals(applied.recipe, editor.state.value.draft)
        assertEquals("Discard must restore the accepted Gray evidence, not the discarded Natural choice",
            EditorLookCard.GRAY, editor.deliberateCorrectionForPublication())
        editor.rotateClockwise()
        assertTrue(editor.state.value.dirty)
        editor.discard()
        assertFalse(editor.state.value.dirty)
        assertFalse(editor.state.value.canUndo)
        assertFalse(editor.state.value.canRedo)
        assertEquals(applied.recipe, editor.state.value.draft)
        assertTrue(file.correctionWrites.isEmpty())

        // Save album reads the live choice before checkpointing, then binds it to the accepted page.
        val look = editor.deliberateCorrectionForPublication()
        val confirmation = preferences.beginCorrectionConfirmation()
        assertEquals(EditorLookCard.GRAY, look)
        assertTrue(editor.checkpointForNavigation())
        assertEquals(applied, guided.page)
        val canceled = GuidedCorrectionPublication(preferences, checkNotNull(look), applied, publicationGeneration, confirmation)
        val request = publicationRequest(applied)
        canceled.observe(object : RenderCoordinator {
            override suspend fun render(request: RenderRequest) =
                RenderResult(request, RenderStatus.CANCELED, null, emptyList(), emptyList())
        }).render(request).close()
        canceled.recordFreshDefaultPublication()
        canceled.acceptDefault(document, listOf(pageId))
        assertTrue(file.correctionWrites.isEmpty())

        val publication = GuidedCorrectionPublication(preferences, look, applied, publicationGeneration, confirmation)
        publication.observe(realCorrectionRenderer()).render(request).use {
            assertTrue(it.stages.any { stage -> stage.stageId == "grayscale_v1" && stage.outcome == "OK" })
        }
        assertTrue(file.correctionWrites.isEmpty())
        publication.recordFreshDefaultPublication()
        publication.acceptDefault(document, emptyList())
        assertTrue(file.correctionWrites.isEmpty())
        publication.acceptDefault(document, listOf(pageId))
        assertEquals(listOf("gray"), file.correctionWrites)
        assertEquals(EditorLookCard.GRAY, file.reopen().correction())
        editor.close()
    }

    @Test fun guidedDiscardWithoutADeliberateCheckpointDoesNotTeachAnInheritedOrDiscardedLook() = runTest {
        val guided = GuidedPage(reviewedGray)
        val editor = EditorSession(document.value, pageId.value, guided.actions(), Renderer(), this)
        advanceUntilIdle()
        assertNull(editor.deliberateCorrectionForPublication())
        editor.chooseLook("natural")
        assertTrue(editor.state.value.dirty)
        assertEquals(EditorLookCard.NATURAL, editor.deliberateCorrectionForPublication())
        editor.discard()
        assertEquals(reviewedGray.recipe, editor.state.value.draft)
        assertFalse(editor.state.value.dirty)
        assertNull(editor.deliberateCorrectionForPublication())
        assertTrue(editor.checkpointForNavigation())
        assertEquals(reviewedGray, guided.page)
        assertNull(editor.checkpointedGuidedCorrection())
        editor.close()
    }

    @Test fun ordinaryDiscardRestoresTheAppliedRecipeWithoutRestoringGuidedIntent() = runTest {
        val file = PreferenceFile()
        val editor = session(this, file.reopen())
        advanceUntilIdle()
        editor.chooseLook("gray")
        advanceUntilIdle()
        editor.apply()
        advanceUntilIdle()
        assertEquals(listOf("gray"), file.correctionWrites)
        val applied = checkNotNull(editor.state.value.page)
        editor.chooseLook("natural")
        assertTrue(editor.state.value.dirty)
        editor.discard()
        assertEquals(applied.recipe, editor.state.value.draft)
        assertEquals(applied, editor.state.value.page)
        assertNull(editor.deliberateCorrectionForPublication())
        assertNull(editor.checkpointedGuidedCorrection())
        assertEquals(listOf("gray"), file.correctionWrites)
        editor.close()
    }

    @Test fun verifiedSkipGeometryCheckpointCarriesOnlyTheExactGuidedChoice() = runTest {
        val full = QuadPx(PointPx(0.0, 0.0), PointPx(1.0, 0.0), PointPx(1.0, 1.0), PointPx(0.0, 1.0))
        val framed = recipe.copy(geometry = GeometryRecipe.Perspective(binding, full))
        val guided = GuidedPage(page.copy(recipe = framed, recipeHash = RecipeCodec.hash(framed)))
        val editor = EditorSession(document.value, pageId.value, guided.actions(), Renderer(), this)
        advanceUntilIdle()
        editor.chooseLook("gray")
        assertTrue(editor.checkpointForNavigation())
        val carried = checkNotNull(editor.checkpointedGuidedCorrection())
        editor.close()

        val prior = guided.page
        val whole = prior.recipe.copy(geometry = GeometryRecipe.None(binding))
        val saved = guided.checkpoint(whole)
        assertNull(carried.afterGeometryCheckpoint(prior.copy(sourceId = SourceId("00000000-0000-0000-0000-000000000022")), whole, saved))
        assertNull(carried.afterGeometryCheckpoint(prior, whole, saved.copy(recipeHash = "c".repeat(64))))
        val exact = checkNotNull(carried.afterGeometryCheckpoint(prior, whole, saved))
        val replaced = GuidedPage(guided.page.copy(recipeRevision = saved.recipeRevision + 1))
        val wrongEditor = EditorSession(document.value, pageId.value, replaced.actions(exact), Renderer(), this)
        advanceUntilIdle()
        assertNull(wrongEditor.deliberateCorrectionForPublication())
        wrongEditor.chooseLook("natural")
        assertTrue(wrongEditor.state.value.dirty)
        wrongEditor.discard()
        assertEquals(replaced.page.recipe, wrongEditor.state.value.draft)
        assertNull(wrongEditor.deliberateCorrectionForPublication())
        assertNull(wrongEditor.checkpointedGuidedCorrection())
        wrongEditor.close()

        val next = EditorSession(document.value, pageId.value, guided.actions(exact), Renderer(), this)
        advanceUntilIdle()
        assertFalse(next.state.value.dirty)
        assertEquals(EditorLookCard.GRAY, next.deliberateCorrectionForPublication())
        next.rotateClockwise()
        assertTrue(next.state.value.dirty)
        next.discard()
        assertEquals(guided.page.recipe, next.state.value.draft)
        assertEquals(EditorLookCard.GRAY, next.deliberateCorrectionForPublication())
        next.close()
    }

    @Test fun failedApplyAndUndoCannotSupplyGuidedCheckpointIntent() = runTest {
        val guided = GuidedPage(page)
        val editor = EditorSession(document.value, pageId.value, guided.actions(), Renderer(), this)
        advanceUntilIdle()
        guided.refuse = true
        editor.chooseLook("gray")
        editor.apply()
        advanceUntilIdle()
        assertNull(editor.checkpointedGuidedCorrection())
        assertEquals(page, guided.page)
        guided.refuse = false
        editor.apply()
        advanceUntilIdle()
        assertEquals(EditorLookCard.GRAY, editor.deliberateCorrectionForPublication())
        editor.undo()
        assertNull(editor.deliberateCorrectionForPublication())
        assertNull(editor.checkpointedGuidedCorrection())
        editor.close()
    }

    @Test fun guidedCorrectionTeachesOnlyAfterTheFrozenRenderAndExactFinalReceipt() = runTest {
        val legacy = AutomaticRecipeCodec.encode(AutomaticRecipe.DEFAULT).toString(Charsets.UTF_8)
        val file = PreferenceFile(mutableMapOf("automatic-recipe-v1" to legacy))
        val preferences = file.reopen()
        val editor = EditorSession(document.value, pageId.value, Actions(page), realCorrectionRenderer(), this)
        advanceUntilIdle()
        editor.chooseLook("gray")
        val look = checkNotNull(editor.deliberateCorrectionForPublication())
        val confirmation = preferences.beginCorrectionConfirmation()
        assertTrue(editor.checkpointForNavigation())
        val reviewed = checkNotNull(editor.state.value.page)
        editor.close()
        assertEquals(reviewedGray.recipe, reviewed.recipe)
        val publication = GuidedCorrectionPublication(preferences, look, reviewed, publicationGeneration, confirmation)
        publication.observe(realCorrectionRenderer()).render(publicationRequest(reviewed)).use {
            assertTrue(it.stages.any { stage -> stage.stageId == "grayscale_v1" && stage.outcome == "OK" })
        }
        assertNull(preferences.correction())
        publication.accept(document, emptyList())
        assertNull(preferences.correction())
        publication.accept(document, listOf(pageId))
        publication.accept(document, listOf(pageId))
        assertEquals(listOf("gray"), file.correctionWrites)
        val reopened = file.reopen()
        assertEquals(EditorLookCard.GRAY, reopened.correction())
        val nextId = PageId("00000000-0000-0000-0000-000000000021")
        val nextSource = SourceId("00000000-0000-0000-0000-000000000022")
        val nextRecipe = recipe.copy(geometry = GeometryRecipe.None(binding.copy(sourcePixelHash = "b".repeat(64))))
        val nextPage = page.copy(pageId = nextId, sourceId = nextSource, recipeRevision = 1, recipe = nextRecipe,
            recipeHash = RecipeCodec.hash(nextRecipe))
        val nextDraft = AtelierDraftView("new-draft", 2L, null, true, 0, nextId, null, listOf(DocumentPage(nextId, nextSource, 1, 0)))
        assertTrue(GuidedCorrectionDefaults(reopened::correction).seed(nextDraft, { nextPage }, RecipeCheckpoint { fresh, seeded ->
            assertEquals(nextPage, fresh)
            assertEquals(nextRecipe.copy(binary = BinaryRecipe.GrayscaleV1), seeded)
            SaveRecipeResult.Saved(fresh.pageId, 2, 6, RecipeCodec.hash(seeded))
        }))
        assertEquals(legacy, file.values["automatic-recipe-v1"])
    }

    @Test fun guidedCorrectionRejectsWrongGenerationFallbackAndMissingMethodExecution() = runTest {
        val request = publicationRequest()
        val preview = request.copy(generation = publicationGeneration - 1)
        for ((issued, status, stages) in listOf(
            Triple(preview, RenderStatus.OK, listOf(StageRecord("grayscale_v1", 1, null, "OK", preview.output.size, preview.output.size, emptyList()))),
            Triple(request, RenderStatus.DEGRADED, emptyList()),
            Triple(request, RenderStatus.OK, emptyList()),
        )) {
            val file = PreferenceFile()
            val preferences = file.reopen()
            val publication = grayPublication(preferences)
            val size = issued.output.size
            val renderer = object : RenderCoordinator {
                override suspend fun render(request: RenderRequest) = RenderResult(issued, status,
                    RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3)), stages, emptyList())
            }
            publication.observe(renderer).render(issued).close()
            publication.accept(document, listOf(pageId))
            assertNull(preferences.correction())
            assertTrue(file.correctionWrites.isEmpty())
        }
    }

    @Test fun laterConfirmationWinsOverAnOlderGuidedPublication() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val publication = grayPublication(preferences)
        publication.observe(realCorrectionRenderer()).render(publicationRequest()).close()
        preferences.rememberCorrection(preferences.beginCorrectionConfirmation(), EditorLookCard.NATURAL)
        publication.accept(document, listOf(pageId))
        assertEquals(EditorLookCard.NATURAL, preferences.correction())
        assertEquals(listOf("natural"), file.correctionWrites)
    }

    @Test fun guidedPreferenceFailureDoesNotInvalidateAnExactFinalReceipt() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val publication = grayPublication(preferences)
        publication.observe(realCorrectionRenderer()).render(publicationRequest()).close()
        file.refuseWrites = true
        publication.accept(document, listOf(pageId))
        assertNull(preferences.correction())
    }

    @Test fun aLookTeachesOnlyAfterMatchingApply() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val session = session(this, preferences)
        advanceUntilIdle()
        session.chooseLook("document-color")
        advanceUntilIdle()
        assertNull(preferences.correction())
        session.apply()
        advanceUntilIdle()
        assertEquals(EditorLookCard.DOCUMENT_COLOR, file.reopen().correction())
        assertEquals(mapOf("confirmed-correction-v1" to "document-color"), file.values)
        session.close()
    }

    @Test fun aDraftFrameResetKeepsItsOwnSourceWithoutTeachingTheOutlineDefault() = runTest {
        val file = PreferenceFile(mutableMapOf("automatic-recipe-v1" to legacyBatchBytes))
        val preferences = file.reopen()
        assertTrue(BatchMethodDefaultSettings(preferences).selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        val framed = recipe.copy(geometry = GeometryRecipe.Perspective(binding, detected))
        val session = session(this, preferences, Actions(page.copy(recipe = framed, recipeHash = RecipeCodec.hash(framed))))
        advanceUntilIdle()
        session.resetShape()
        advanceUntilIdle()
        assertEquals(GeometryRecipe.None(binding), session.state.value.draft?.geometry)
        assertEquals(AutomaticGeometryChoice.CLASSICAL_EDGES, file.reopen().batchDefaults().recipe.geometry)
        assertEquals(legacyBatchBytes, file.values["automatic-recipe-v1"])
        session.close()
    }

    @Test fun aPlainDraftEditDoesNotPretendToBeAConfirmedChoice() = runTest {
        val preferences = PreferenceFile().reopen()
        val session = session(this, preferences)
        advanceUntilIdle()
        session.edit(recipe.copy(appearance = AppearanceRecipe.PaperShadowV1()))
        session.apply()
        advanceUntilIdle()
        assertNull(preferences.correction())
        session.close()
    }

    @Test fun discardingALookDoesNotTeach() = runTest {
        val preferences = PreferenceFile().reopen()
        val session = session(this, preferences)
        advanceUntilIdle()
        session.chooseLook("gray")
        session.discardAndBack()
        advanceUntilIdle()
        assertNull(preferences.correction())
    }

    @Test fun failedOrMismatchedSaveDoesNotTeach() = runTest {
        val preferences = PreferenceFile().reopen()
        val actions = Actions(page).apply {
            result = { _, _, _ -> SaveRecipeResult.Rejected(OperationError(OperationErrorCode.STORAGE_FAILED, true, "fixture", null)) }
        }
        val session = session(this, preferences, actions)
        advanceUntilIdle()
        session.chooseLook("gray")
        advanceUntilIdle()
        session.apply()
        advanceUntilIdle()
        assertTrue(session.state.value.dirty)
        assertNull(preferences.correction())
        actions.result = { id, revision, _ -> SaveRecipeResult.Saved(id, revision + 1, 6, RecipeCodec.hash(recipe)) }
        session.apply()
        advanceUntilIdle()
        assertTrue(session.state.value.dirty)
        assertNull(preferences.correction())
        session.close()
    }

    @Test fun aLateSaveAfterClosingTheEditorDoesNotTeach() = runTest {
        val preferences = PreferenceFile().reopen()
        val finish = CompletableDeferred<Unit>()
        val actions = Actions(page).apply {
            result = { id, revision, candidate ->
                withContext(NonCancellable) {
                    finish.await()
                    SaveRecipeResult.Saved(id, revision + 1, 6, RecipeCodec.hash(candidate))
                }
            }
        }
        val session = session(this, preferences, actions)
        advanceUntilIdle()
        session.chooseLook("gray")
        advanceUntilIdle()
        session.apply()
        runCurrent()
        assertTrue(session.state.value.saving)
        session.close()
        finish.complete(Unit)
        advanceUntilIdle()
        assertNull(preferences.correction())
    }

    @Test fun failedCurrentPreviewDoesNotTeachOrBlockAnOtherwiseAcceptedLookSave() = runTest {
        val preferences = PreferenceFile().reopen()
        val fallback = Renderer()
        val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult =
                if (request.recipe.binary != null) RenderResult(request, RenderStatus.UNAVAILABLE, null, emptyList(), emptyList())
                else fallback.render(request)
        }
        val session = session(this, preferences, renderer = renderer)
        advanceUntilIdle()
        session.chooseLook("gray")
        advanceUntilIdle()
        session.apply()
        advanceUntilIdle()
        assertEquals(8L, session.state.value.page?.recipeRevision)
        assertNull(preferences.correction())
        session.close()
    }

    @Test fun earlyDefaultApplyCanLearnFromTheExactDraftResultDeliveredWhileSaveIsPending() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val draftRender = CompletableDeferred<Unit>()
        val savedRender = CompletableDeferred<Unit>()
        val save = CompletableDeferred<Unit>()
        val actions = Actions(page).apply {
            result = { id, revision, candidate ->
                save.await()
                SaveRecipeResult.Saved(id, revision + 1, 6, RecipeCodec.hash(candidate))
            }
        }
        val ordinary = Renderer()
        val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult {
                if (request.recipe.binary != null) {
                    if (request.recipeRevision == page.recipeRevision) draftRender.await() else savedRender.await()
                }
                return ordinary.render(request)
            }
        }
        val editor = session(this, preferences, actions, renderer)
        try {
            advanceUntilIdle()
            editor.chooseLook("gray")
            runCurrent()
            assertTrue(editor.preview.value.processing)
            editor.apply()
            runCurrent()
            assertTrue(editor.state.value.saving)
            draftRender.complete(Unit)
            runCurrent()
            assertEquals(RenderStatus.OK, editor.preview.value.preview?.status)
            assertNull(preferences.correction())

            save.complete(Unit)
            runCurrent()
            assertEquals(8L, editor.state.value.page?.recipeRevision)
            assertEquals(EditorLookCard.GRAY, preferences.correction())
            savedRender.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("gray"), file.correctionWrites)
        } finally { editor.close() }
    }

    @Test fun earlySelectedApplyWaitsForTheNewlyAcceptedRevisionToRenderThenLearnsOnce() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val save = CompletableDeferred<Unit>()
        val obsoleteRender = CompletableDeferred<Unit>()
        val acceptedRender = CompletableDeferred<Unit>()
        val renders = mutableListOf<RenderRequest>()
        var oldRenderCanceled = false
        var acceptedReceipts = 0
        val actions = object : SelectedEditorActions {
            override val usesSelectedFolder = true
            override suspend fun load(documentId: DocumentId, pageId: PageId) = page
            override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult =
                error("Selected must use the exact save candidate")

            override suspend fun prepareSave(pageId: PageId, expectedRevision: Long, recipe: Recipe): EditorSaveCandidate {
                save.await()
                return EditorSaveCandidate(SaveRecipeResult.Saved(pageId, 8, 6, RecipeCodec.hash(recipe)),
                    onAccepted = { acceptedReceipts++ })
            }
        }
        val ordinary = Renderer()
        val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult {
                renders += request
                if (request.recipe.binary != null) {
                    if (request.recipeRevision == 7L) {
                        try { obsoleteRender.await() } finally { oldRenderCanceled = !obsoleteRender.isCompleted }
                    } else acceptedRender.await()
                }
                return ordinary.render(request)
            }
        }
        val editor = session(this, preferences, actions, renderer)
        try {
            advanceUntilIdle()
            editor.chooseLook("gray")
            runCurrent()
            assertEquals(7L, renders.last().recipeRevision)
            editor.apply()
            runCurrent()
            assertTrue(oldRenderCanceled)
            assertTrue(editor.state.value.saving)
            assertNull(preferences.correction())

            save.complete(Unit)
            runCurrent()
            assertEquals(1, acceptedReceipts)
            assertFalse(editor.state.value.saving)
            assertEquals(8L, editor.state.value.page?.recipeRevision)
            assertEquals(8L, renders.last().recipeRevision)
            assertNull(preferences.correction())
            acceptedRender.complete(Unit)
            advanceUntilIdle()
            assertEquals(EditorLookCard.GRAY, preferences.correction())
            editor.retryPreview()
            advanceUntilIdle()
            assertEquals(listOf("gray"), file.correctionWrites)
        } finally { editor.close() }
    }

    @Test fun selectedApplyLearnsFromTheReplacementResultAfterTheSameOwnerReattaches() = runTest {
        val file = PreferenceFile()
        val renderer = HeldGrayRenderer()
        var acceptedReceipts = 0
        val editor = session(this, file.reopen(), selectedActions { acceptedReceipts++ }, renderer)
        try {
            advanceUntilIdle()
            editor.chooseLook("gray")
            runCurrent()
            assertEquals(7L, renderer.attempts.single().request.recipeRevision)
            editor.apply()
            runCurrent()
            val first = renderer.attempts.last()
            assertEquals(1, acceptedReceipts)
            assertEquals(8L, editor.state.value.page?.recipeRevision)
            assertEquals(8L, first.request.recipeRevision)
            assertTrue(editor.preview.value.processing)
            assertTrue(file.correctionWrites.isEmpty())

            // Adopting the Selected activation disposes and reenters the screen with this same retained session.
            editor.setActive(false)
            runCurrent()
            assertTrue(first.canceled)
            assertNull(editor.preview.value.request)
            first.completion.complete(RenderStatus.OK)
            editor.setActive(true)
            runCurrent()
            val next = renderer.attempts.last()
            assertTrue(next.request.generation > first.request.generation)
            assertEquals(first.request, next.request.copy(generation = first.request.generation))
            assertTrue(file.correctionWrites.isEmpty())

            next.completion.complete(RenderStatus.OK)
            advanceUntilIdle()
            assertEquals(RenderStatus.OK, editor.preview.value.preview?.status)
            assertEquals(next.request, editor.preview.value.preview?.request)
            assertEquals(listOf("gray"), file.correctionWrites)
        } finally { editor.close() }
    }

    @Test fun closingTheSelectedOwnerCannotTransferLearningToAReopenedPage() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val renderer = HeldGrayRenderer()
        val editor = session(this, preferences, selectedActions(), renderer)
        try {
            advanceUntilIdle()
            editor.chooseLook("gray")
            runCurrent()
            editor.apply()
            runCurrent()
            val saved = checkNotNull(editor.state.value.page)
            val canceled = renderer.attempts.last()
            assertEquals(8L, saved.recipeRevision)
            assertEquals(saved.recipeRevision, canceled.request.recipeRevision)
            assertTrue(editor.preview.value.processing)
            editor.close()
            runCurrent()
            assertTrue(canceled.canceled)
            canceled.completion.complete(RenderStatus.OK)

            val reopened = session(this, preferences, Actions(saved))
            try {
                advanceUntilIdle()
                assertEquals(saved.recipe, reopened.preview.value.preview?.request?.recipe)
                assertEquals(RenderStatus.OK, reopened.preview.value.preview?.status)
                assertTrue(file.correctionWrites.isEmpty())
            } finally { reopened.close() }
        } finally { editor.close() }
    }

    @Test fun defaultApplyAndLeaveLearnsOnlyAfterTheSavedResultCompletes() = runTest {
        verifyApplyAndLeave(Actions(page), RenderStatus.OK)
    }

    @Test fun selectedApplyAndLeaveLearnsOnlyAfterTheSavedResultCompletes() = runTest {
        verifyApplyAndLeave(selectedActions(), RenderStatus.OK)
    }

    @Test fun applyAndLeaveExitsWithoutLearningWhenTheSavedResultFails() = runTest {
        verifyApplyAndLeave(selectedActions(), RenderStatus.UNAVAILABLE)
    }

    private fun TestScope.startApplyAndLeave(editor: EditorSession, renderer: HeldGrayRenderer): HeldGrayRenderer.Attempt {
        editor.chooseLook("gray")
        runCurrent()
        assertEquals(7L, renderer.attempts.single().request.recipeRevision)
        assertTrue(editor.preview.value.processing)
        editor.requestBack()
        assertTrue(editor.state.value.confirmExit)
        editor.applyAndBack()
        runCurrent()
        val accepted = checkNotNull(editor.state.value.page)
        assertEquals(8L, accepted.recipeRevision)
        assertEquals(BinaryRecipe.GrayscaleV1, accepted.recipe.binary)
        val result = renderer.attempts.last()
        assertEquals("The saved revision must get an opportunity to render before exit", accepted.recipeRevision, result.request.recipeRevision)
        assertEquals(accepted.pageId.value, result.request.pageId)
        assertEquals(accepted.sourceId.value, result.request.sourceId)
        assertEquals(accepted.recipe, result.request.recipe)
        assertFalse(editor.state.value.exitReady)
        return result
    }

    private fun TestScope.verifyApplyAndLeave(actions: EditorActions, outcome: RenderStatus) {
        val file = PreferenceFile()
        val renderer = HeldGrayRenderer()
        val editor = session(this, file.reopen(), actions, renderer)
        try {
            advanceUntilIdle()
            val result = startApplyAndLeave(editor, renderer)
            assertTrue(file.correctionWrites.isEmpty())
            result.completion.complete(outcome)
            runCurrent()
            assertTrue(editor.state.value.exitReady)
            assertEquals(8L, editor.state.value.page?.recipeRevision)
            assertNull(editor.state.value.error)
            assertEquals(if (outcome == RenderStatus.OK) listOf("gray") else emptyList<String>(), file.correctionWrites)
        } finally { editor.close() }
    }

    @Test fun applyAndLeaveTimesOutAndCannotLearnFromAnExactResultReturningAfterExit() = runTest {
        val file = PreferenceFile()
        val renderer = HeldGrayRenderer(holdNonCooperative = true)
        val editor = session(this, file.reopen(), renderer = renderer)
        try {
            advanceUntilIdle()
            val result = startApplyAndLeave(editor, renderer)
            assertTrue(file.correctionWrites.isEmpty())
            advanceTimeBy(10_000)
            runCurrent()
            assertTrue("An unresponsive renderer must not strand Apply and leave", editor.state.value.exitReady)
            assertEquals(8L, editor.state.value.page?.recipeRevision)

            result.completion.complete(RenderStatus.OK)
            advanceUntilIdle()
            assertTrue(result.released)
            assertTrue(file.correctionWrites.isEmpty())
        } finally {
            editor.close()
            renderer.attempts.forEach { it.completion.complete(RenderStatus.OK) }
        }
    }

    @Test fun delayedMismatchedResultCannotTeachAnAlreadySavedLook() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val ordinary = Renderer()
        val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult = when {
                request.recipe.binary == null -> ordinary.render(request)
                request.recipeRevision == 7L -> awaitCancellation()
                else -> ordinary.render(request.copy(generation = request.generation - 1))
            }
        }
        val editor = session(this, preferences, renderer = renderer)
        try {
            advanceUntilIdle()
            editor.chooseLook("gray")
            runCurrent()
            editor.apply()
            advanceUntilIdle()
            assertEquals(8L, editor.state.value.page?.recipeRevision)
            assertEquals(RenderStatus.PROCESSING_FAILED, editor.preview.value.failure)
            assertTrue(file.correctionWrites.isEmpty())
        } finally { editor.close() }
    }

    @Test fun aSupersededPostSaveResultCannotTeachEvenIfItsRendererReturnsOk() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val delayed = CompletableDeferred<Continuation<Unit>>()
        val ordinary = Renderer()
        var latePixelsReleased = false
        var lateRenderResumed = false
        val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult = when {
                request.recipe.binary == null -> ordinary.render(request)
                request.recipeRevision == 7L -> awaitCancellation()
                else -> {
                    suspendCoroutine<Unit> { delayed.complete(it) }
                    val size = request.output.size
                    RenderResult(request, RenderStatus.OK,
                        RgbImage(size.width, size.height, size.width * 3, ByteArray(size.width * size.height * 3)),
                        emptyList(), emptyList(), AutoCloseable { latePixelsReleased = true })
                }
            }
        }
        val editor = session(this, preferences, renderer = renderer)
        try {
            advanceUntilIdle()
            editor.chooseLook("gray")
            runCurrent()
            editor.apply()
            runCurrent()
            assertEquals(8L, editor.state.value.page?.recipeRevision)
            assertTrue(delayed.isCompleted)
            editor.chooseLook("paper")
            runCurrent()
            lateRenderResumed = true
            delayed.await().resume(Unit)
            advanceUntilIdle()
            assertTrue(latePixelsReleased)
            assertEquals(AppearanceRecipe.PaperGainV1(), editor.preview.value.preview?.request?.recipe?.appearance)
            assertTrue(file.correctionWrites.isEmpty())
        } finally {
            editor.close()
            if (delayed.isCompleted && !lateRenderResumed) delayed.await().resume(Unit)
        }
    }

    @Test fun switchingNeuralStrengthOnAnAlreadyNeuralPageDoesNotTeachADifferentMethod() = runTest {
        val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to "gray"))
        val light = EditorLooks.select(recipe, "neural-light")
        val medium = EditorLooks.select(recipe, "neural-medium")
        val editor = session(this, file.reopen(), Actions(page.copy(recipe = light, recipeHash = RecipeCodec.hash(light))))
        try {
            advanceUntilIdle()
            editor.chooseLook("neural-medium")
            advanceUntilIdle()
            editor.apply()
            advanceUntilIdle()
            assertEquals(medium, editor.state.value.page?.recipe)
            assertEquals(8L, editor.state.value.page?.recipeRevision)
            assertEquals(EditorLookCard.GRAY, file.reopen().correction())
            assertTrue(file.correctionWrites.isEmpty())
        } finally { editor.close() }
    }

    @Test fun tuningAfterADeliberateNeuralChoiceKeepsTheOriginalNamedPresetForFuturePages() = runTest {
        val file = PreferenceFile()
        val editor = session(this, file.reopen())
        try {
            advanceUntilIdle()
            editor.chooseLook("neural-light")
            val draft = checkNotNull(editor.state.value.draft)
            val appearance = draft.appearance as AppearanceRecipe.ProviderAppearanceV1
            assertEquals(.25, appearance.strength, 0.0)
            editor.edit(draft.copy(appearance = appearance.copy(strength = .5)))
            advanceUntilIdle()
            editor.apply()
            advanceUntilIdle()
            assertEquals(.5, (editor.state.value.page?.recipe?.appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)
            assertEquals(listOf("neural-light"), file.correctionWrites)
        } finally { editor.close() }
    }

    @Test fun eitherRememberedNeuralPresetSeedsTheSameFreshMethodStrength() = runTest {
        val nextId = PageId("00000000-0000-0000-0000-000000000011")
        val nextSource = SourceId("00000000-0000-0000-0000-000000000012")
        val nextRecipe = Recipe(geometry = GeometryRecipe.None(binding.copy(sourcePixelHash = "b".repeat(64))))
        val next = page.copy(pageId = nextId, sourceId = nextSource, recipeRevision = 1, recipe = nextRecipe,
            recipeHash = RecipeCodec.hash(nextRecipe))
        val draft = AtelierDraftView("draft", 2L, null, true, 0, nextId, null, listOf(DocumentPage(nextId, nextSource, 1, 0)))

        val strengths = listOf("neural-light" to .25, "neural-medium" to .50).map { (id, editorStrength) ->
            val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to id))
            val selected = EditorLooks.select(recipe, id).appearance as AppearanceRecipe.ProviderAppearanceV1
            assertEquals(editorStrength, selected.strength, 0.0)
            val wizard = GuidedCorrectionDefaults(file.reopen()::correction)
            var seeded: AppearanceRecipe.ProviderAppearanceV1? = null
            assertTrue(wizard.seed(draft, { requested -> assertEquals(nextId, requested); next }, RecipeCheckpoint { current, candidate ->
                assertEquals(next, current)
                assertEquals(nextRecipe.geometry, candidate.geometry)
                val appearance = candidate.appearance as AppearanceRecipe.ProviderAppearanceV1
                assertEquals(selected.copy(strength = appearance.strength), appearance)
                seeded = appearance
                SaveRecipeResult.Saved(nextId, 2, 6, RecipeCodec.hash(candidate))
            }))
            assertEquals(2L, wizard.seededRevision(nextId))
            assertEquals(id, file.values["confirmed-correction-v1"])
            assertTrue(file.correctionWrites.isEmpty())
            checkNotNull(seeded).strength
        }
        assertEquals(listOf(.50, .50), strengths)
    }

    @Test fun redoRestoresTheDeliberateLook() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val editor = session(this, preferences)
        try {
            advanceUntilIdle()
            editor.edit(recipe.copy(appearance = AppearanceRecipe.NaturalLV1(strength = .37)))
            editor.chooseLook("gray")
            editor.undo()
            assertNull(preferences.correction())
            editor.redo()
            assertNull(preferences.correction())
            advanceUntilIdle()
            editor.apply()
            advanceUntilIdle()
            assertEquals(EditorLookCard.GRAY, preferences.correction())
            assertEquals(listOf("gray"), file.correctionWrites)
        } finally { editor.close() }
    }

    @Test fun undoAcrossAChoiceDoesNotTeachTheRestoredPlainParameterEdit() = runTest {
        val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to "gray"))
        val preferences = file.reopen()
        val undoAcrossChoice = session(this, preferences)
        try {
            advanceUntilIdle()
            val plainEdit = recipe.copy(appearance = AppearanceRecipe.NaturalLV1(strength = .37))
            undoAcrossChoice.edit(plainEdit)
            undoAcrossChoice.chooseLook("paper")
            undoAcrossChoice.undo()
            advanceUntilIdle()
            undoAcrossChoice.apply()
            advanceUntilIdle()
            assertEquals(plainEdit, undoAcrossChoice.state.value.page?.recipe)
            assertEquals(EditorLookCard.GRAY, preferences.correction())
            assertTrue(file.correctionWrites.isEmpty())
        } finally { undoAcrossChoice.close() }
    }

    @Test fun confirmedCorrectionSeedsDifferentGuidedPagesWithFreshControlsAndDoesNotPromoteLegacy() = runTest {
        val legacy = AutomaticRecipe.DEFAULT.rememberAppearance(recipe.copy(appearance = AppearanceRecipe.PaperGainV1(strength = .37)))
        val legacyBytes = AutomaticRecipeCodec.encode(legacy).decodeToString()
        val file = PreferenceFile(mutableMapOf("automatic-recipe-v1" to legacyBytes))
        val preferences = file.reopen()
        assertEquals(legacy, preferences.load())

        val nextId = PageId("00000000-0000-0000-0000-000000000011")
        val nextSource = SourceId("00000000-0000-0000-0000-000000000012")
        val nextRecipe = Recipe(geometry = GeometryRecipe.None(binding.copy(sourcePixelHash = "b".repeat(64))))
        val nextPage = page.copy(pageId = nextId, sourceId = nextSource, recipeRevision = 1, recipe = nextRecipe,
            recipeHash = RecipeCodec.hash(nextRecipe))
        val view = AtelierDraftView("draft", 2L, null, true, 0, nextId, null, listOf(DocumentPage(nextId, nextSource, 1, 0)))
        val firstUse = GuidedCorrectionDefaults(preferences::correction)
        assertFalse(firstUse.seed(view, { error("Unset must not load a guided page") }, RecipeCheckpoint { _, _ -> error("Unset must not write") }))

        val session = session(this, preferences)
        advanceUntilIdle()
        session.chooseLook("document-color")
        val edited = session.state.value.draft!!.copy(appearance = AppearanceRecipe.DocumentColorV1(.42),
            geometry = recipe.geometry.withOutputQuarterTurns(1))
        session.edit(edited)
        advanceUntilIdle()
        session.showView("original")
        advanceUntilIdle()
        session.apply()
        advanceUntilIdle()
        assertEquals(edited, session.state.value.page!!.recipe)
        session.close()

        val confirmed = file.reopen()
        val wizard = GuidedCorrectionDefaults(confirmed::correction)
        val checkpoints = mutableListOf<Recipe>()
        val checkpoint = RecipeCheckpoint { current, candidate ->
            assertEquals(nextPage, current)
            checkpoints += candidate
            SaveRecipeResult.Saved(current.pageId, 2, 6, RecipeCodec.hash(candidate))
        }
        assertTrue(wizard.seed(view, { nextPage }, checkpoint))
        assertFalse(wizard.seed(view, { error("Back or Add more must not reseed a processed page") }, checkpoint))
        assertEquals(listOf(nextRecipe.copy(appearance = AppearanceRecipe.DocumentColorV1(1.0))), checkpoints)
        assertEquals(2L, wizard.seededRevision(nextId))
        assertEquals(legacyBytes, file.values["automatic-recipe-v1"])
        assertEquals(legacy, confirmed.load())
    }

    @Test fun newerAcceptedCorrectionFencesAnOlderLateSave() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val finishOlder = CompletableDeferred<Unit>()
        val older = session(this, preferences, Actions(page).apply {
            result = { id, revision, candidate ->
                finishOlder.await()
                SaveRecipeResult.Saved(id, revision + 1, 6, RecipeCodec.hash(candidate))
            }
        })
        val newer = session(this, preferences)
        advanceUntilIdle()
        older.chooseLook("gray")
        newer.chooseLook("natural")
        advanceUntilIdle()
        older.apply()
        runCurrent()
        newer.apply()
        runCurrent()
        finishOlder.complete(Unit)
        advanceUntilIdle()
        assertEquals(EditorLookCard.NATURAL, file.reopen().correction())
        older.close()
        newer.close()
    }

    @Test fun explicitSettingsMethodSurvivesReopeningAndSeedsOnlyTheFreshMethod() = runTest {
        val legacy = AutomaticRecipe.DEFAULT.rememberAppearance(recipe.copy(appearance = AppearanceRecipe.PaperGainV1(strength = .37)))
        val legacyBytes = AutomaticRecipeCodec.encode(legacy).decodeToString()
        val file = PreferenceFile(mutableMapOf("automatic-recipe-v1" to legacyBytes))
        val settings = CorrectionDefaultSettings(file.reopen())
        assertNull(settings.saved.value)
        assertTrue(settings.select(EditorLookCard.NEURAL_MEDIUM, neuralReady = true))
        assertEquals(EditorLookCard.NEURAL_MEDIUM, settings.saved.value)
        assertEquals(mapOf("automatic-recipe-v1" to legacyBytes, "confirmed-correction-v1" to "neural-medium"), file.values)

        val freshGeometry = GeometryRecipe.None(binding.copy(sourcePixelHash = "b".repeat(64)), outputQuarterTurns = 1)
        val freshRecipe = recipe.copy(geometry = freshGeometry)
        val fresh = page.copy(recipeRevision = 1, recipe = freshRecipe, recipeHash = RecipeCodec.hash(freshRecipe))
        val draft = AtelierDraftView("new-draft", 2L, null, true, 0, pageId, null, listOf(DocumentPage(pageId, sourceId, 1, 0)))
        val reopened = file.reopen()
        assertEquals(legacy, reopened.load())
        assertEquals(EditorLookCard.NEURAL_MEDIUM, CorrectionDefaultSettings(reopened).saved.value)
        val wizard = GuidedCorrectionDefaults(reopened::correction)
        assertTrue(wizard.seed(draft, { fresh }, RecipeCheckpoint { current, seeded ->
            assertEquals(fresh, current)
            assertEquals(fresh.recipe.geometry, seeded.geometry)
            assertNull(seeded.binary)
            assertNull(seeded.detail)
            assertNull(seeded.denoise)
            val appearance = seeded.appearance as AppearanceRecipe.ProviderAppearanceV1
            assertTrue(GcdrNetGc.supports(appearance))
            assertEquals(.50, appearance.strength, 0.0)
            SaveRecipeResult.Saved(pageId, 2, 6, RecipeCodec.hash(seeded))
        }))
    }

    @Test fun settingsDecisionFencesAnInFlightResultAndAllowsLaterConfirmedUse() = runTest {
        val file = PreferenceFile()
        val preferences = file.reopen()
        val settings = CorrectionDefaultSettings(preferences)
        val renderer = HeldGrayRenderer()
        val older = session(this, preferences, renderer = renderer)
        advanceUntilIdle()
        older.chooseLook("gray")
        runCurrent()
        older.apply()
        runCurrent()
        assertEquals(8L, older.state.value.page?.recipeRevision)
        val pending = renderer.attempts.last()
        assertEquals(8L, pending.request.recipeRevision)

        assertTrue(settings.select(EditorLookCard.NONE, neuralReady = false))
        pending.completion.complete(RenderStatus.OK)
        advanceUntilIdle()
        assertEquals(listOf("none"), file.correctionWrites)
        assertEquals(EditorLookCard.NONE, file.reopen().correction())
        older.close()

        val later = session(this, preferences)
        advanceUntilIdle()
        later.chooseLook("natural")
        advanceUntilIdle()
        later.apply()
        advanceUntilIdle()
        assertEquals(listOf("none", "natural"), file.correctionWrites)
        assertEquals(EditorLookCard.NATURAL, settings.saved.value)
        later.close()
    }

    @Test fun settingsKeepAnUnavailableSavedChoiceAndRefuseUnsupportedOrFailedWrites() {
        val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to "neural-light"))
        val settings = CorrectionDefaultSettings(file.reopen())
        assertTrue(EditorLookCard.NONE in settings.choices(neuralReady = false))
        assertFalse(settings.choices(neuralReady = false).any { it.neural })
        assertEquals(listOf(EditorLookCard.NEURAL_MEDIUM), settings.choices(neuralReady = true).filter { it.neural })
        assertEquals(EditorLookCard.NEURAL_LIGHT, settings.saved.value)
        assertFalse(settings.select(EditorLookCard.NEURAL_MEDIUM, neuralReady = false))
        file.refuseWrites = true
        assertFalse(settings.select(EditorLookCard.PAPER, neuralReady = false))
        assertEquals(EditorLookCard.NEURAL_LIGHT, settings.saved.value)
        assertEquals("neural-light", file.values["confirmed-correction-v1"])
        assertTrue(file.correctionWrites.isEmpty())
    }

    @Test fun refusingThePreferenceWriteDoesNotFailPageApply() = runTest {
        val file = PreferenceFile()
        val session = session(this, file.reopen())
        advanceUntilIdle()
        session.chooseLook("gray")
        advanceUntilIdle()
        file.refuseWrites = true
        session.apply()
        advanceUntilIdle()
        assertEquals(8L, session.state.value.page!!.recipeRevision)
        assertNull(session.state.value.error)
        assertNull(file.reopen().correction())
        session.close()
    }

    @Test fun refusedRememberedProviderIsNamedAndRemainsEligibleForLaterScans() = runTest {
        val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to "neural-medium"))
        val fresh = page.copy(recipeRevision = 1)
        val view = AtelierDraftView("draft", 2, null, true, 0, pageId, null, listOf(DocumentPage(pageId, sourceId, 1, 0)))
        val wizard = GuidedCorrectionDefaults(file.reopen()::correction)
        val result = wizard.seed(view, { fresh }, RecipeCheckpoint { _, candidate ->
            assertEquals(.5, (candidate.appearance as AppearanceRecipe.ProviderAppearanceV1).strength, 0.0)
            SaveRecipeResult.Rejected(OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "draft_render_failed", pageId.value))
        })
        assertFalse(result)
        assertEquals(EditorLookCard.NEURAL_MEDIUM, wizard.unavailableLook(pageId))
        assertNull(wizard.seededRevision(pageId))
        assertEquals(EditorLookCard.NEURAL_MEDIUM, file.reopen().correction())
    }

    @Test fun missingProviderAtRecipeAdmissionKeepsTheOriginalAndNamesTheRememberedLook() = runTest {
        val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to "neural-medium"))
        val fresh = page.copy(recipeRevision = 1)
        val view = AtelierDraftView("draft", 2, null, true, 0, pageId, null, listOf(DocumentPage(pageId, sourceId, 1, 0)))
        val wizard = GuidedCorrectionDefaults(file.reopen()::correction)
        val runtime = object : ProviderAppearanceRuntime {
            override val reference = GcdrNetGc.reference
            override val runtime = GcdrNetGc.RUNTIME
            override val precision = GcdrNetGc.PRECISION
            override val assetBytes = GcdrNetGc.ASSET_BYTES
            override fun availability(checkpoint: () -> Unit) = ProviderAppearanceRuntime.Availability.NEEDS_MODEL
            override fun importModel(checkpoint: () -> Unit, source: () -> java.io.InputStream): Nothing =
                error("Admission must not import a missing model")
            override fun workspaceBytes(width: Int, height: Int): Long = error("Admission must not allocate render workspace")
            override fun render(input: RgbImage, recipe: AppearanceRecipe.ProviderAppearanceV1, protection: ProtectionMask?,
                checkpoint: () -> Unit): RgbImage = error("Admission must not render")
        }
        val admission = ClassicalRecipeAdmission(runtime)
        val changed = wizard.seed(view, { fresh }, RecipeCheckpoint { current, candidate ->
            assertEquals(fresh, current)
            val error = checkNotNull(admission.check(candidate, hasProtection = false))
            assertEquals(OperationErrorCode.PROVIDER_UNAVAILABLE, error.code)
            assertEquals("gcdr_model_unavailable", error.safeMessageKey)
            SaveRecipeResult.Rejected(error)
        })
        assertFalse(changed)
        assertEquals(EditorLookCard.NEURAL_MEDIUM, wizard.unavailableLook(pageId))
        assertNull(wizard.seededRevision(pageId))
        assertEquals(EditorLookCard.NEURAL_MEDIUM, file.reopen().correction())
        assertTrue(file.correctionWrites.isEmpty())
    }

    @Test fun unrelatedCheckpointRefusalStillSurfacesTheExactFailure() = runTest {
        val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to "neural-medium"))
        val fresh = page.copy(recipeRevision = 1)
        val view = AtelierDraftView("draft", 2, null, true, 0, pageId, null, listOf(DocumentPage(pageId, sourceId, 1, 0)))
        for (error in listOf(
            OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "editable_masks_unavailable", pageId.value),
            OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, true, "gcdr_model_unavailable", pageId.value),
            OperationError(OperationErrorCode.STORAGE_FAILED, true, "metadata_write_failed", null),
            OperationError(OperationErrorCode.INTEGRITY_FAILED, false, "draft_render_identity_changed", pageId.value),
            OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", pageId.value),
        )) {
            val wizard = GuidedCorrectionDefaults(file.reopen()::correction)
            val rejected = try {
                wizard.seed(view, { fresh }, RecipeCheckpoint { _, _ -> SaveRecipeResult.Rejected(error) })
                null
            } catch (failure: RepositoryFailure) { failure.error }
            assertEquals(error, rejected)
            assertNull(wizard.seededRevision(pageId))
            assertNull(wizard.unavailableLook(pageId))
        }
    }

    @Test fun addMoreInTheSameGuidedSessionKeepsTheSnapshotAndDoesNotReseedEarlierPages() = runTest {
        val file = PreferenceFile(mutableMapOf("confirmed-correction-v1" to "gray"))
        val first = page.copy(recipeRevision = 1)
        val nextId = PageId("00000000-0000-0000-0000-000000000011")
        val nextSource = SourceId("00000000-0000-0000-0000-000000000012")
        val nextRecipe = Recipe(geometry = GeometryRecipe.None(binding.copy(sourcePixelHash = "b".repeat(64))))
        val next = first.copy(pageId = nextId, sourceId = nextSource, recipe = nextRecipe, recipeHash = RecipeCodec.hash(nextRecipe))
        val firstItem = DocumentPage(pageId, sourceId, 1, 0)
        val nextItem = DocumentPage(nextId, nextSource, 1, 1)
        val initial = AtelierDraftView("draft", 2, null, true, 0, pageId, null, listOf(firstItem))
        val appended = initial.copy(generation = 4, pages = listOf(firstItem, nextItem))
        val wizard = GuidedCorrectionDefaults(file.reopen()::correction)
        val checkpoints = mutableListOf<Pair<PageId, Recipe>>()
        val checkpoint = RecipeCheckpoint { current, candidate ->
            checkpoints += current.pageId to candidate
            SaveRecipeResult.Saved(current.pageId, 2, 6, RecipeCodec.hash(candidate))
        }
        assertTrue(wizard.seed(initial, { first }, checkpoint))
        file.values["confirmed-correction-v1"] = "paper"
        assertTrue(wizard.seed(appended, { id -> assertEquals(nextId, id); next }, checkpoint))
        assertFalse(wizard.seed(appended, { error("Repeated Finish must not reseed either page") }, checkpoint))
        assertEquals(listOf(pageId, nextId), checkpoints.map { it.first })
        assertEquals(listOf(binding, nextRecipe.geometry.source), checkpoints.map { it.second.geometry.source })
        assertEquals(listOf(BinaryRecipe.GrayscaleV1, BinaryRecipe.GrayscaleV1), checkpoints.map { it.second.binary })
    }
}
