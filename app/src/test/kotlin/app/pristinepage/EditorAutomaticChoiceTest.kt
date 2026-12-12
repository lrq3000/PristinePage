package app.pristinepage

import android.content.SharedPreferences
import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.capture.GuidedCorrectionDefaults
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.AutomaticRecipeCodec
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.editor.EditorActions
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorSession
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private class PreferenceFile(val values: MutableMap<String, String> = mutableMapOf()) {
        var refuseWrites = false

        fun reopen(): AutomaticRecipePreferences {
            val storage = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
                arrayOf(SharedPreferences::class.java)) { _, method, args ->
                when (method.name) {
                    "getString" -> values[args[0]] ?: args[1]
                    "edit" -> {
                        check(!refuseWrites)
                        val staged = mutableMapOf<String, String>()
                        Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                            arrayOf(SharedPreferences.Editor::class.java)) { editor, call, fields ->
                            when (call.name) {
                                "putString" -> editor.also { staged[fields[0] as String] = fields[1] as String }
                                "apply" -> values.putAll(staged)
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

    private fun session(scope: kotlinx.coroutines.CoroutineScope, preferences: AutomaticRecipePreferences,
        actions: Actions = Actions(page), renderer: RenderCoordinator = Renderer(),
        geometry: (AutomaticGeometryChoice) -> Unit = {},
    ) =
        EditorSession(document.value, pageId.value, actions, renderer, scope,
            onAutomaticGeometryChoice = geometry, correctionPreferences = preferences)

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

    @Test fun wholeImageRetainsItsExistingGeometryCallback() = runTest {
        val choices = mutableListOf<AutomaticGeometryChoice>()
        val session = session(this, PreferenceFile().reopen(), geometry = { choices += it })
        advanceUntilIdle()
        session.resetShape()
        advanceUntilIdle()
        assertEquals(listOf(AutomaticGeometryChoice.WHOLE_IMAGE), choices)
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
}
