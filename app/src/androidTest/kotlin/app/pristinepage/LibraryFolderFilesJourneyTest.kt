package app.pristinepage

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.pipeline.OutputSpec
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrLanguagePack
import app.pristinepage.core.ocr.OcrLanguagePacks
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.ocr.OcrText
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.library.AndroidLibraryTreeRead
import app.pristinepage.data.library.LibraryDescriptorAncestryWitness
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryWritableFolder
import app.pristinepage.data.library.DefaultImportStatus
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryProviderMutationWitness
import app.pristinepage.data.library.LibraryImportRefusal
import app.pristinepage.data.repository.SourceInput
import app.pristinepage.data.library.LibraryBackupCapacityWitness
import app.pristinepage.library.ImportLibraryViewModel
import app.pristinepage.data.library.LibraryFolderExportState
import app.pristinepage.data.model.AlbumExportScope
import app.pristinepage.data.model.AlbumOrder
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.ExportFormat
import app.pristinepage.data.model.ExportSettings
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.PageOutputSettings
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.NamedExportRequest
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceBlobId
import app.pristinepage.data.repository.ScopedCommittedOriginals
import app.pristinepage.data.repository.SavedOcrWork
import app.pristinepage.editor.EditorIdentity
import app.pristinepage.editor.EditorViewModel
import app.pristinepage.editor.EditorView
import app.pristinepage.editor.PageEditorScreen
import app.pristinepage.library.LibraryStorageViewModel
import app.pristinepage.design.AtelierPreferences
import app.pristinepage.image.decode.AndroidSourceInspector
import app.pristinepage.image.decode.SourceDecoder
import app.pristinepage.image.decode.SourceFileDecoder
import app.pristinepage.image.export.AlbumJpegQuality
import app.pristinepage.library.AlbumExportReview
import app.pristinepage.library.LibraryBackupConfirmation
import app.pristinepage.library.LibraryBackupPickerHost
import app.pristinepage.library.LibraryBackupSession
import app.pristinepage.library.LibraryBackupViewModel
import app.pristinepage.library.LibraryStorageSettings
import app.pristinepage.library.LibraryStoragePicker
import app.pristinepage.library.LibraryFolderGrantHandoff
import app.pristinepage.library.LibraryFolderPickerContract
import app.pristinepage.library.ApplicationLibraryActions
import app.pristinepage.library.AtelierLibraryScreen
import app.pristinepage.library.ImportLibrarySession
import app.pristinepage.library.LibraryIdentity
import app.pristinepage.testing.LibraryInterruptionPickerActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

private class ColdRecoveryPickerMonitor : Instrumentation.ActivityMonitor() {
    val requests = AtomicInteger()

    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        if (intent.action != Intent.ACTION_OPEN_DOCUMENT_TREE) return null
        requests.incrementAndGet()
        return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
    }
}

/** System Files, the exact Android grant and an isolated synthetic library. The opt-in write probe touches only its newly created child. */
@RunWith(AndroidJUnit4::class)
class LibraryFolderFilesJourneyTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val interruptionCompose = createAndroidComposeRule<LibraryInterruptionPickerActivity>()
    private val ownedMain = AndroidComposeTestRule(RunnerOwnedLibraryActivity(MainActivity::class.java)) { it.activity }
    private val ownedPicker = AndroidComposeTestRule(RunnerOwnedLibraryActivity(LibraryInterruptionPickerActivity::class.java)) { it.activity }
    private val retainedPicker = AndroidComposeTestRule(
        RunnerOwnedLibraryActivity(LibraryInterruptionPickerActivity::class.java, finishWithInstrumentation = true),
    ) { it.activity }
    private val retainedMain = AndroidComposeTestRule(
        RunnerOwnedLibraryActivity(MainActivity::class.java, finishWithInstrumentation = true),
    ) { it.activity }
    private fun matchedDeliveryPriorCount() = when (InstrumentationRegistry.getArguments().getString("libraryExpectedPriorImportCount")) {
        null -> 2
        "3" -> 3
        "4" -> 4
        else -> error("Unknown retained Import baseline")
    }
    private fun runnerOwnsMoveActivity() = InstrumentationRegistry.getArguments().getString("runnerOwnsMoveActivity") == "1"
    private val pickerDeathControl = "endsProcessAfterRealFilesCancellationWithoutAWrite"
    private val isolatedImportRecovery = "reconnectAdoptsACompletedSelectedImportWithoutReplayingTheWriter"
    private val coldImportWriter = "withholdsSelectedImportBeforePointerReplacement"
    private val coldImportRecovery = "coldProcessReconnectsTheCompletedSelectedImport"
    private val coldDefaultMoveWriter = "endsProcessBeforeAdoptingTheCompletedEmptyDefaultMove"
    private val coldDefaultMoveRecovery = "coldProcessReadsTheCompletedEmptyDefaultMove"
    private val coldPopulatedDefaultMoveWriter = "endsProcessBeforeAdoptingTheCompletedPopulatedDefaultMove"
    private val coldPopulatedDefaultMoveRecovery = "coldProcessReadsTheCompletedPopulatedDefaultMove"
    private val defaultReadback = "settingsShowsTheRetainedDefaultImportWithoutReplayingIt"
    private val withholdDefaultDelivery = "cancelsMatchedDefaultImportCallerAfterItsExactCommit"
    private val undeliveredDefaultReadback = "settingsFindsTheUndeliveredMatchedDefaultImport"
    private val selectedBackupAcknowledgment = "settingsAcknowledgesTheRetainedSelectedBackupWithoutProviderAccess"
    private val coldSelectedReads = setOf("coldProcessAdoptsTheCompletedMoveWithoutRepublishing",
        "coldProcessReconnectsTheCompletedRecipeWithoutRepublishing")
    private val coldLibraryMutations = TestRule { next, description ->
        if (description.methodName !in coldSelectedReads + setOf("coldSettingsRecoversTheExactCompletedMoveWithoutWriting",
                defaultReadback, undeliveredDefaultReadback, selectedBackupAcknowledgment)) next else
            object : Statement() {
                override fun evaluate() {
                    LibraryProviderMutationWitness.start().use { witness ->
                        next.evaluate()
                        assertEquals("Recovery must make no provider mutation calls",
                            listOf(0, 0, 0), witness.counts())
                        if (description.methodName in setOf(defaultReadback, undeliveredDefaultReadback, selectedBackupAcknowledgment)) {
                            assertEquals(0, witness.readAttemptCount())
                        }
                        if (description.methodName in coldSelectedReads) {
                            assertTrue("Cold recovery must actually read the selected folder", witness.readAttemptCount() > 0)
                        }
                    }
                }
            }
    }
    private val noColdRecoveryPicker = TestRule { next, description ->
        if (description.methodName !in coldSelectedReads + setOf("coldSettingsRecoversTheExactCompletedBackupWithoutWriting",
                "coldSettingsRecoversTheExactCompletedMoveWithoutWriting", defaultReadback, undeliveredDefaultReadback,
                selectedBackupAcknowledgment, coldPopulatedDefaultMoveRecovery)) next else
            object : Statement() {
                override fun evaluate() {
                    val instrumentation = InstrumentationRegistry.getInstrumentation()
                    // IntentFilter.match also accepts an actionless Intent. Match the action explicitly so the guard cannot intercept MainActivity's own launch.
                    val monitor = ColdRecoveryPickerMonitor()
                    instrumentation.addMonitor(monitor)
                    try {
                        next.evaluate()
                        assertEquals("Cold recovery tried to open a folder chooser", 0, monitor.requests.get())
                    } finally {
                        instrumentation.removeMonitor(monitor)
                    }
                }
            }
    }
    private val chooseHost = TestRule { next, description ->
        if (description.methodName in setOf("retainedDefaultSettingsCancelsFilesWithoutStartingAMove",
                "settingsMovesTheRetainedSyntheticDefaultIntoANewFilesLibrary",
                "settingsReturnsToTheRetainedDefaultAfterPopulatedMove", "settingsMovesTheReturnedDefaultIntoAnEmptyFilesFolder",
                "settingsReturnsToTheRetainedDefaultAfterEmptyMove", "settingsConfirmsTheSameMatchedDefaultBackupTwice",
                "settingsExportsTheFreshMatchedDefaultBaseline",
                withholdDefaultDelivery, undeliveredDefaultReadback)) {
            return@TestRule retainedMain.apply(next, description)
        }
        if (description.methodName in setOf("returnsTwoIndependentFilesResultsWithoutOpeningTheLibrary", coldImportWriter, coldDefaultMoveWriter,
                 coldPopulatedDefaultMoveWriter,
                 "settingsRestoresTheExactExportIntoAFreshDefaultLibrary",
                 "settingsRefusesCapacityAfterStagingWithoutLeavingABackupAttempt",
                 "settingsStartsAnEmptyLibraryAndRetainsThePreviousCopy",
                "endsProcessAfterSelectedRecipeCompletionBeforeAdoption", "endsProcessAfterSelectedMoveCompletionBeforePointerReplacement",
                "confirmedRetirementReclaimsOnlyTheDefaultOriginalAfterAnAcknowledgedMove",
                "retirementRefusesAnOldOriginalStillPinnedByItsFrozenExport",
                "interruptedRetirementKeepsTheExactPrivateCustodyCopy")) {
            return@TestRule retainedPicker.apply(next, description)
        }
        if (description.methodName in setOf("runnerOwnedFilesCancelsWithoutSelection", pickerDeathControl, isolatedImportRecovery)) {
            return@TestRule if (runnerOwnsMoveActivity()) ownedPicker.apply(next, description) else object : Statement() {
                override fun evaluate() = org.junit.Assume.assumeTrue("Requires the exact runner-owned Files qualification", false)
            }
        }
        if (runnerOwnsMoveActivity()) when (description.methodName) {
            "endsProcessWithAnUnacknowledgedSettingsMove" -> return@TestRule ownedPicker.apply(next, description)
            "coldSettingsRecoversTheExactCompletedMoveWithoutWriting" -> return@TestRule ownedMain.apply(next, description)
        }
        if (description.methodName in setOf("coldProcessReconnectsTheCompletedRecipeWithoutRepublishing",
                "coldProcessAdoptsTheCompletedMoveWithoutRepublishing", "endsInstrumentedProcessWithoutOpeningTheLibrary",
                "coldPickerGuardBlocksOnlyTheExactFilesAction", coldImportRecovery, coldDefaultMoveRecovery,
                coldPopulatedDefaultMoveRecovery, selectedBackupAcknowledgment)) return@TestRule next
        val rule = if (description.methodName in setOf("endsProcessAfterPayloadBeforeTheCompletionMarker", "persistsIndependentFilesRootsAndAnchor",
                 "separatesIndependentlySelectedRootsWithoutAParentGrant", "selectedFilesMergeAppendsOnlyTheMissingOriginalAndKeepsItsPredecessor",
                 "selectedFilesMergeCanAppendTwiceWithoutReusingAnOlderStage", "endsProcessAfterSelectedAppendCompletionBeforeDelivery",
                  "oneFilesSelectionPublishesOnlyAClosedEditedCatalog", "selectedRecipeReceiptBindsTheExactIssuingActivation",
                     "endsProcessWithAnUnacknowledgedSettingsMove",
                     "competingSelectedApplyCannotStrandAnInterruptedMove",
                     "moveDoesNotAcknowledgeAfterLosingTheDestinationWriteGrant",
                   "selectedRecipeAdvancesOnlyTheVerifiedDirectSuccessor", "selectedRecipeSettlesTwoEditsWithoutRetainingCatalogStages",
                    "selectedRecipeDoesNotReclaimOrWriteAgainAfterLosingWriteAuthority",
                    "opensSelectedAlbumGridAndVerifiedOriginalWhileBrowsing",
                    "moveToEmptySelectedFolderRecoversWithoutPublishingAgain",
                    "defaultMoveToAnEmptyFilesFolderReopensTheSavedScanAndPreservesTheDefaultCopy",
                    "defaultMoveToPopulatedFilesFolderRecoversWithoutReplayingTheWriter",
                    "defaultEditAfterInterruptedMoveCanKeepBothCopiesWithoutReplayingTheWriter",
                  "startEmptyRefusesANestedStageOfTheCurrentFilesLibrary", "unconfirmedDefaultGraphCloseFencesBothSuccessorAndReturn",
                 "selectedEditorDisplaysActualOriginalAndFrameWithoutWrite"))
            interruptionCompose else compose
        val finishOwnedHost = description.methodName in setOf("checksTheBackupDeathPickerRouteWithoutSelection",
            "coldSettingsRecoversTheExactCompletedMoveWithoutWriting")
        if (!finishOwnedHost) return@TestRule rule.apply(next, description)
        rule.apply(object : Statement() {
            override fun evaluate() {
                try {
                    next.evaluate()
                } finally {
                    finishColdWitnessActivity(rule.activityRule.scenario)
                }
            }
        }, description)
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(coldLibraryMutations).around(noColdRecoveryPicker).around(chooseHost)

    private fun finishColdWitnessActivity(scenario: androidx.test.core.app.ActivityScenario<out Activity>) {
        if (scenario.state == Lifecycle.State.DESTROYED) return
        // ActivityScenario.close() on a live host starts AndroidX Test's EmptyActivity in the other package.
        // Finish only the exact Activity owned by this witness. Let the rule unregister its observer after DESTROYED.
        scenario.onActivity { it.finish() }
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (scenario.state != Lifecycle.State.DESTROYED && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(25)
        assertEquals(Lifecycle.State.DESTROYED, scenario.state)
    }

    @Test fun actualFilesGrantReopensAfterActivityRecreationAndRevocationFailsClosed() = verifyJourney()

    @Test fun coldSettingsRecoversTheExactCompletedBackupWithoutWriting() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val arguments = InstrumentationRegistry.getArguments()
        val folder = arguments.getString("settingsCompletedFolder")
            ?.takeIf { it.matches(Regex("PristinePage-backup-[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) }
            ?: error("The existing completed backup was not admitted")
        val parent = arguments.getString("settingsCompletedParent")
            ?.takeIf { it.matches(Regex("PristinePage-tree-[a-f0-9]{12}")) } ?: error("No exact synthetic backup parent")
        val operation = arguments.getString("settingsCompletedOperation")
            ?.takeIf { it.matches(Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) } ?: error("No prelaunch backup operation")
        val backup = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryBackupViewModel::class.java].session }
        val witness = File(app.filesDir.canonicalFile, "library-settings-native-witness")
        check(witness.length() in 1..1024)
        val published = witness.readLines().also { check(it.size == 15) }
        fun assertNoBackupGrant() {
            assertTrue(app.contentResolver.persistedUriPermissions.isEmpty())
            // Test both admitted Android spellings of this physical Documents child.
            for (id in listOf("primary:Documents/$parent", "home:$parent")) {
                val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
                assertEquals(PackageManager.PERMISSION_DENIED,
                    app.checkUriPermission(tree, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            }
        }
        assertNoBackupGrant()
        val activation = checkNotNull(runBlocking { app.services.recordedDefaultActivation() })

        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        compose.onNodeWithTag("settings-screen-library_storage").assertIsDisplayed()
        compose.waitUntil(12_000) { backup.state.value.let { it.canReview && it.history?.receipts?.size == 1 } }
        val state = backup.state.value
        val history = checkNotNull(state.history)
        assertEquals(0, history.unresolvedCount)
        val previous = (history.receipts.single() as LibraryFolderExportState.Completed).receipt
        assertEquals(folder, previous.folderName)
        assertEquals(operation, previous.operationId)
        assertEquals(listOf(previous.libraryId, previous.generationId, folder), published.subList(6, 9))
        assertEquals(activation, state.issuedAt)
        assertEquals(previous, (runBlocking {
            app.services.inspectConfirmedDefaultBackup(LibraryBackupConfirmation.Ticket(previous.operationId, activation))
        } as LibraryFolderExportState.Completed).receipt)
        assertEquals(null, state.completed)
        assertEquals(null, state.picker)
        assertTrue(state.canReview)
        compose.onNodeWithText(app.getString(R.string.library_backup_record, folder)).performScrollTo().assertIsDisplayed()
        assertEquals(app.packageName, instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString())
        assertNoBackupGrant()
    }

    @Test fun settingsOpensAndCancelsFilesWithoutStartingABackup() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val folder = settingsFixtureFolder()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val graph = runBlocking { app.services.imports() }
        val album = runBlocking { graph.store.catalog.list(null, 2) }.single()
        assertEquals("Synthetic Settings backup", album.title)
        val page = runBlocking { graph.store.catalog.load(album.documentId).pages.single() }
        compose.waitUntil(20_000) {
            runBlocking { graph.store.savedOcr.readStatus(album.documentId, page.pageId, 2)?.phase } == SavedOcrWork.PagePhase.READY
        }
        val backup = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryBackupViewModel::class.java].session }
        val grants = app.contentResolver.persistedUriPermissions.map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }.toSet()
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val originalPointer = pointer.readBytes()
        fun attempts() = checkNotNull(app.filesDir.canonicalFile.list()).filter { it.startsWith("library-out-") }.toSet()
        val before = attempts()
        assertTrue("The retained synthetic guest must have no earlier backup attempt", before.isEmpty())
        val ocrBefore = settingsFixtureOcr(app, page.pageId.value)
        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("library-backup-export") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("library-backup-export").performClick()
        val picker = checkNotNull(LibraryFolderPickerContract(writable = true).createIntent(app, Unit).component).packageName
        compose.onNodeWithTag("library-backup-choose-folder").performClick()
        val automation = instrumentation.uiAutomation
        fun foreground() = automation.rootInActiveWindow?.packageName?.toString()
        try {
            compose.waitUntil(12_000) { foreground() == picker || backup.state.value.notice != null }
            check(foreground() == picker)
        } catch (failure: Exception) {
            val state = backup.state.value
            val request = state.picker?.let { if (it.authorization.awaitsLaunch(it.ticket)) "awaiting-launch" else "claimed" }
            val sameActivation = runBlocking { app.services.recordedDefaultActivation() } == graph.activation
            throw IllegalStateException("Settings picker not foreground; foreground=${foreground()}; " +
                "reviewing=${state.reviewing}; request=$request; notice=${state.notice}; sameActivation=$sameActivation", failure)
        }
        assertEquals(picker, foreground())
        selectSettingsDestination(instrumentation, picker, folder, selectFolder = false)
        cancelExactFiles(instrumentation, picker, app.packageName)
        compose.waitUntil(10_000) {
            foreground() == app.packageName && backup.state.value.let { it.picker == null && it.canReview }
        }
        assertEquals(before, attempts())
        assertEquals(grants, app.contentResolver.persistedUriPermissions.map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }.toSet())
        assertArrayEquals(originalPointer, pointer.readBytes())
        assertEquals(ocrBefore, settingsFixtureOcr(app, page.pageId.value))
    }

    @Test fun mainSettingsOpensAnExistingLibraryAndReturnsToTheUnchangedDefault() = mainSettingsJourney(applyEdit = false)

    @Test fun mainSettingsRenamesTheWritableSelectedAlbumWithoutWritingItsOriginal() =
        mainSettingsJourney(applyEdit = false, renameAlbum = true)

    @Test fun mainSettingsAppliesOneSelectedEditAndReopensTheSamePage() = mainSettingsJourney(applyEdit = true)

    @Test fun mainSettingsAppliesAndSettlesASelectedEditWithoutTestEnablement() =
        mainSettingsJourney(applyEdit = true, ordinaryApply = true)

    @Test fun settingsCopiesAndMergesAReadOnlyFilesLibrary() {
        val args = InstrumentationRegistry.getArguments()
        val parent = settingsFixtureFolder()
        val (target, source) = LibraryIndependentRootGrants.paths(parent)
        val protectedFolder = checkNotNull(args.getString("librarySettingsPriorFolder"))
        check(protectedFolder != parent && protectedFolder.matches(Regex("PristinePage-tree-[0-9a-f]{12}")))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val witness = LibraryIndependentRootGrants
        val baseline = witness.inventory(app)
        val protected = baseline.keys.map(Uri::parse).single { it in witness.spellings(protectedFolder) }
        assertEquals(mapOf(protected.toString() to (true to true)), baseline)
        witness.refuseEffectiveWrite(app, witness.spellings(target) + witness.spellings(source))
        witness.refuseParentAccess(app, parent)
        val initial = runBlocking { app.services.imports() }.activation
        assertEquals(12L, initial.number)
        val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
        val owner = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        val manifest = File(app.filesDir.canonicalFile, "library-settings/active-library")
        fun enabled(tag: String) = compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().size == 1
        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        selectHintedSettingsFiles(instrumentation, app, owner, initial, target, select = true)
        compose.waitUntil(20_000) { owner.state.value.review != null }
        assertEquals(initial, runBlocking { app.services.storageLocation() }.activation)
        compose.onNodeWithTag("library-storage-open").performClick()
        compose.waitUntil(20_000) { owner.state.value.location?.activation?.number == 13L && enabled("library-storage-import") }
        val selected = checkNotNull(owner.state.value.location).activation
        val targetGrant = (witness.inventory(app).keys - baseline.keys).single()
        assertTrue(Uri.parse(targetGrant) in witness.spellings(target))
        val withTarget = baseline + (targetGrant to (true to true))
        assertEquals(withTarget, witness.inventory(app))
        val beforeCopy = manifest.readBytes()
        try {
            selectHintedSettingsFiles(instrumentation, app, owner, selected, source, select = true, action = LibraryStorageViewModel.Action.IMPORT)
            compose.waitUntil(30_000) { owner.state.value.review != null || owner.state.value.error }
            val review = checkNotNull(owner.state.value.review)
            val prepared = review.prepared as LibraryStorageViewModel.Prepared.ImportFolder
            assertTrue(prepared.preview.hasAlbums)
            assertEquals(selected, review.issuing)
            assertArrayEquals(beforeCopy, manifest.readBytes())
            Files.write(File(app.filesDir.canonicalFile, "library-settings-import-issuer-$parent").toPath(), beforeCopy, CREATE_NEW)
            val readGrant = (witness.inventory(app).keys - withTarget.keys).single()
            assertTrue(Uri.parse(readGrant) in witness.spellings(source))
            assertEquals(withTarget + (readGrant to (true to false)), witness.inventory(app))
            // API 28 DocumentsUI may offer transient write even for a read-only request. Require persisted read only and independently compare every source byte.
            compose.onNodeWithText(app.getString(R.string.library_copy_confirm, checkNotNull(review.active), review.picked)).assertIsDisplayed()
            compose.onNodeWithTag("library-storage-open").assertTextEquals(app.getString(R.string.library_copy_and_merge)).performClick()
            compose.waitUntil(50_000) { !owner.state.value.busy && (owner.state.value.location?.activation?.number == 14L || owner.state.value.error) }
            assertFalse(owner.state.value.error)
            val adopted = checkNotNull(owner.state.value.location).activation
            assertEquals(selected.copy(number = 14), adopted)
            assertEquals(withTarget, witness.inventory(app))
            Files.write(File(app.filesDir.canonicalFile, "library-settings-import-pointer-$parent").toPath(), manifest.readBytes(), CREATE_NEW)
            val pages = runBlocking { app.services.loadLibraryAlbum(adopted, album).pages }
            assertEquals(listOf(0, 1), pages.map { it.ordinal })
            for (page in pages) {
                val opened = runBlocking { app.services.loadLibraryEditorPage(EditorIdentity(album, page.pageId, adopted)) }
                assertEquals(2L, opened.recipeRevision)
                assertEquals(1, opened.recipe.geometry.outputQuarterTurns)
            }
            compose.waitUntil(15_000) { enabled("library-storage-use-default") }
            compose.onNodeWithTag("library-storage-use-default").performScrollTo().performClick()
            compose.onNode(hasTestTag("library-storage-use-default").not() and hasText(app.getString(R.string.library_use_default)) and hasClickAction())
                .performClick()
            compose.waitUntil(20_000) { owner.state.value.location?.activation == initial.copy(number = 15) && !owner.state.value.busy }
            assertTrue(runBlocking { app.services.imports().store.catalog.list(null, 2) }.isEmpty())
        } finally {
            app.contentResolver.releasePersistableUriPermission(Uri.parse(targetGrant),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        assertEquals(baseline, witness.inventory(app))
        witness.refuseParentAccess(app, parent)
    }

    @Test fun settingsRestoresTheExactExportIntoAFreshDefaultLibrary() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val folder = settingsFixtureFolder()
        val exportNode = requireNotNull(InstrumentationRegistry.getArguments().getString("libraryFixtureDirectoryNode"))
        require(exportNode.matches(Regex("[0-9]+:[1-9][0-9]*")))
        val marker = File(app.filesDir.canonicalFile, "library-fresh-roundtrip-$folder")
        check(marker.mkdir()) { "Refusing to replay the Settings round trip" }
        val sourceContext = isolatedDefaultMoveContext(app, File(marker, "source"), create = true)
        val targetContext = isolatedDefaultMoveContext(app, File(marker, "target"), create = true)
        val image = LibraryDefaultFolderExportProbe.originalPng()
        val source = ApplicationServices(sourceContext, ApplicationImageBudget.create(64), SourceInput { image.inputStream() })
        // Neither the restore nor its cold reopen may invoke acquisition or recognition.
        val noIngest = SourceInput { error("Restore must use the saved backup, not ingest inputs") }
        val text = "Synthetic archive cafe\u0301"
        val config = OcrConfiguration("fixture-ocr", 1, OcrLayout.SPARSE_TEXT,
            OcrLanguagePacks(listOf(OcrLanguagePack("eng", "b".repeat(64)))))
        val grants = LibraryIndependentRootGrants.inventory(app)
        val sourcePointer = File(sourceContext.filesDir, "library-settings/active-library")
        val targetPointer = File(targetContext.filesDir, "library-settings/active-library")
        val retainedLocation = runBlocking { AndroidLibraryStartup(app).location(allowBootstrap = false).activation }
        val retainedDatabase = app.getDatabasePath("pristinepage.db")
        val sourceDatabase = sourceContext.getDatabasePath("pristinepage.db")
        val targetDatabase = targetContext.getDatabasePath("pristinepage.db")
        fun node(file: File) = Os.stat(file.path).let { it.st_dev to it.st_ino }
        val retainedNode = retainedDatabase.takeIf(File::isFile)?.let(::node)
        val graph = runBlocking { source.imports() }
        val targetActivation = runBlocking {
            ApplicationServices(targetContext, ApplicationImageBudget.create(64), noIngest).imports().use { fresh ->
                assertTrue(fresh.store.catalog.list(null, 1).isEmpty())
                fresh.activation
            }
        }
        val targetNode = node(targetDatabase)
        assertEquals(3, setOf(retainedLocation.libraryId, graph.activation.libraryId, targetActivation.libraryId).size)
        assertTrue(node(sourceDatabase) != targetNode && node(sourceDatabase) != retainedNode && targetNode != retainedNode)
        assertTrue(runBlocking { graph.store.catalog.list(null, 1).isEmpty() })
        val (album, duplicate, reorder) = try { runBlocking {
            val document = graph.store.documents.createDocument("Portable two-page album")
            val batch = graph.store.imports.beginImport(document, 1, null)
            val saved = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/portable-original.png"),
                batch.parentId).single() as IngestResult.Committed
            val overview = graph.store.catalog.load(document)
            val copied = graph.store.documents.duplicatePage(saved.pageId, overview.document.documentRevision) as DocumentMutationResult.Applied
            val newPage = copied.affectedPageIds.single()
            val old = graph.store.editablePages.load(document, saved.pageId)
            val rotated = old.recipe.copy(geometry = (old.recipe.geometry as GeometryRecipe.None).copy(outputQuarterTurns = 1))
            assertTrue(graph.store.documents.saveRecipe(saved.pageId, 1, rotated) is SaveRecipeResult.Saved)
            val edit = graph.store.catalog.load(document)
            val reordered = graph.store.documents.reorderPages(document, edit.document.documentRevision, listOf(newPage, saved.pageId))
                as DocumentMutationResult.Applied
            val job = checkNotNull(graph.store.savedOcr.reconcilePage(document, saved.pageId, config))
            assertEquals(SavedOcrWork.Outcome.PUBLISHED, graph.store.savedOcr.execute(job) { _, _, owner ->
                owner.retain(object : SavedOcrWork.Prepared {
                    override suspend fun recognize() = OcrText(text)
                    override fun close() = Unit
                })
            })
            val appendix = graph.store.documents.createDocument("Portable appendix")
            val more = graph.store.imports.beginImport(appendix, 1, null)
            assertTrue(graph.photoImports.importProviderReferences(listOf("content://fixture.documents/portable-appendix.png"),
                more.parentId).single() is IngestResult.Committed)
            Triple(graph.store.catalog.load(document), newPage, reordered)
        } } catch (failure: Throwable) {
            graph.close()
            throw failure
        }
        val page = album.pages.last()
        assertEquals(listOf(0, 1), album.pages.map { it.ordinal })
        assertEquals(duplicate, album.pages.first().pageId)
        assertTrue(album.pages.all { it.sourceId == page.sourceId })
        val sourceJob = readMatchedLiveProducer(sourceContext.getDatabasePath("pristinepage.db"),
            album.document.documentId, page.pageId, page.sourceId.value, 2).first
        val startPointer = sourcePointer.readBytes()
        val result = try {
            withIsolatedStorageSettings(sourceContext, source, graph.activation) { _, backup ->
                val returned = AtomicReference<Uri>()
                retainedPicker.runOnUiThread {
                    check(retainedPicker.activity.admitTreeResult == null)
                    retainedPicker.activity.admitTreeResult = { data ->
                        val picked = LibraryFolderPickerContract(writable = true).parseResult(Activity.RESULT_OK, data)
                        picked is LibraryFolderPickerContract.Picked && picked.uri in LibraryIndependentRootGrants.spellings(folder) &&
                            runCatching { exactEmptyExportParent(app, picked.uri, exportNode) }.getOrDefault(false) &&
                            returned.compareAndSet(null, picked.uri)
                    }
                }
                try {
                    retainedPicker.onNodeWithTag("library-backup-export").assertIsEnabled().performClick()
                    selectHintedSettingsBackupDestination(instrumentation, app, backup, graph.activation, folder, retainedPicker)
                    retainedPicker.waitUntil(60_000) {
                        !backup.state.value.busy && (backup.state.value.completed != null || backup.state.value.notice != null ||
                            backup.state.value.picker == null && returned.get() == null)
                    }
                    checkNotNull(returned.get()) { "Files did not return the exact admitted empty export parent" }
                    checkNotNull(backup.state.value.completed) { "The source Settings export was not acknowledged" }
                } finally { retainedPicker.runOnUiThread { retainedPicker.activity.admitTreeResult = null } }
            }.also {
                assertArrayEquals(startPointer, sourcePointer.readBytes())
                assertEquals(album, runBlocking { graph.store.catalog.load(album.document.documentId) })
                assertArrayEquals(image, runBlocking { graph.store.committedSources.load(page.sourceId).file.readBytes() })
            }
        } finally { graph.close() }
        val target = ApplicationServices(targetContext, ApplicationImageBudget.create(64), noIngest)
        val beforeImport = runBlocking { target.imports() }
        val targetBefore = targetPointer.readBytes()
        val root = "$folder/${result.folderName}"
        try {
            assertEquals(targetActivation, beforeImport.activation)
            assertTrue(runBlocking { beforeImport.store.catalog.list(null, 1) }.isEmpty())
            LibraryProviderMutationWitness.start().use { provider ->
                withIsolatedStorageSettings(targetContext, target, beforeImport.activation) { settings, _ ->
                    selectHintedSettingsFiles(instrumentation, app, settings, beforeImport.activation, root, select = true,
                        action = LibraryStorageViewModel.Action.IMPORT, ui = retainedPicker,
                        expectedChildren = setOf("catalogs", "generations", "objects", "staging"))
                    retainedPicker.waitUntil(30_000) { settings.state.value.review != null || settings.state.value.error }
                    val review = checkNotNull(settings.state.value.review)
                    assertFalse((review.prepared as LibraryStorageViewModel.Prepared.DefaultImportFolder).preview.hasAlbums)
                    val grant = (LibraryIndependentRootGrants.inventory(app).keys - grants.keys).single()
                    assertTrue(Uri.parse(grant) in LibraryIndependentRootGrants.spellings(root))
                    assertEquals(grants + (grant to (true to false)), LibraryIndependentRootGrants.inventory(app))
                     val publication = reconnectPublication(app.contentResolver, Uri.parse(grant), result.generationId,
                         original = sha256(image) to image.size.toLong())
                    Files.write(File(marker, "backup-before.txt").toPath(), publication.joinToString("\n", postfix = "\n") {
                        (device, inode, digest) -> "$device:$inode:$digest"
                    }.toByteArray(Charsets.US_ASCII), CREATE_NEW)
                    retainedPicker.onNodeWithTag("library-storage-open").assertTextEquals(app.getString(R.string.library_copy)).performClick()
                    retainedPicker.waitUntil(50_000) {
                        !settings.state.value.busy && (settings.state.value.error || settings.state.value.defaultImportUnconfirmed ||
                            runBlocking { beforeImport.store.catalog.list(null, 2) }.isNotEmpty())
                    }
                    assertFalse(settings.state.value.error || settings.state.value.defaultImportUnconfirmed)
                }
                assertEquals(listOf(0, 0, 0), provider.counts())
            }
        } finally { beforeImport.close() }
        assertArrayEquals(targetBefore, targetPointer.readBytes())
        assertEquals(targetNode, node(targetDatabase))
        if (retainedNode != null) assertEquals(retainedNode, node(retainedDatabase))
        assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
        val cold = ApplicationServices(targetContext, ApplicationImageBudget.create(64), noIngest)
        runBlocking {
            cold.imports().use { restored ->
                assertEquals(targetNode, node(targetDatabase))
                val document = album.document.documentId
                val reopened = restored.store.catalog.load(document)
                assertEquals(album.document.title, reopened.document.title)
                assertEquals(album.pages.map { it.pageId }, reopened.pages.map { it.pageId })
                assertEquals(listOf(0, 1), reopened.pages.map { it.ordinal })
                assertTrue(reopened.pages.all { it.sourceId == page.sourceId })
                val titles = restored.store.catalog.list(null, 3).map { it.title }.toSet()
                assertEquals(setOf("Portable two-page album", "Portable appendix"), titles)
                val accepted = restored.store.editablePages.load(document, page.pageId)
                assertEquals(2L, accepted.recipeRevision)
                assertEquals(1, accepted.recipe.geometry.outputQuarterTurns)
                assertArrayEquals(image, restored.store.committedSources.load(accepted.sourceId).file.readBytes())
                val found = restored.store.savedOcr.find("archive", null, 2).hits.single()
                assertEquals(page.pageId, found.page)
                assertTrue(restored.store.savedOcr.canOpen(found))
                val recognized = checkNotNull(restored.store.savedOcr.readText(document, page.pageId, 2))
                assertEquals(text, recognized.text.value)
                assertEquals(config, recognized.configuration)
                assertEquals(sourceJob, readMatchedLiveProducer(targetContext.getDatabasePath("pristinepage.db"),
                    document, page.pageId, page.sourceId.value, 2).first)
                assertTrue(restored.store.documents.undoDocumentEdit(checkNotNull(reorder.undoId), reopened.document.documentRevision)
                    is DocumentMutationResult.Applied)
                assertEquals(listOf(page.pageId, duplicate), restored.store.catalog.load(document).pages.map { it.pageId })
            }
        }
        Files.write(File(marker, "restored.txt").toPath(), listOf(result.operationId, result.folderName, result.generationId,
            album.document.documentId.value, page.pageId.value, duplicate.value, page.sourceId.value, sourceJob, sha256(image))
            .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII), CREATE_NEW)
    }

    private fun exactEmptyExportParent(app: Context, tree: Uri, expectedNode: String): Boolean {
        val parent = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return openImportProofDescriptor(app, tree, "").use { held ->
            if (importDescriptorDirectory(held).substringAfter(':') != expectedNode) return false
            val empty = app.contentResolver.query(parent, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { !it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                    !it.extras.containsKey(DocumentsContract.EXTRA_ERROR) && !it.moveToFirst() } == true
            empty && importProofRoot(app, tree).substringAfter(':') == expectedNode
        }
    }

    private fun <T> withIsolatedStorageSettings(context: Context, services: ApplicationServices, activation: LibraryActivation,
        exercise: (LibraryStorageViewModel, LibraryBackupSession) -> T,
    ): T {
        val store = ViewModelStore()
        val (settings, backup) = retainedPicker.runOnUiThread {
            val factory = object : ViewModelProvider.Factory {
                override fun <Model : androidx.lifecycle.ViewModel> create(modelClass: Class<Model>): Model =
                    checkNotNull(modelClass.cast(if (modelClass == LibraryStorageViewModel::class.java)
                        LibraryStorageViewModel(context, services) {} else LibraryBackupViewModel(services)))
            }
            val models = ViewModelProvider(store, factory)
            val settings = models[LibraryStorageViewModel::class.java]
            val backup = models[LibraryBackupViewModel::class.java].session
            val registry = retainedPicker.activity.activityResultRegistry
            retainedPicker.activity.setContent {
                MaterialTheme {
                    LibraryStoragePicker(settings, registry, true)
                    LibraryBackupPickerHost(backup, registry, true)
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        LibraryStorageSettings(settings, backup, activation)
                    }
                }
            }
            backup.show(activation)
            settings to backup
        }
        try {
            retainedPicker.waitUntil(25_000) {
                settings.state.value.moveStatus == AndroidLibraryStartup.SelectedMoveStatus.Clear && backup.state.value.canReview
            }
            return exercise(settings, backup)
        } finally { retainedPicker.runOnUiThread { store.clear() } }
    }

    @Test fun settingsRefusesCapacityAfterStagingWithoutLeavingABackupAttempt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val folder = settingsFixtureFolder()
        val root = File(app.filesDir.canonicalFile, "library-capacity-settings-$folder")
        val storageContext = isolatedDefaultMoveContext(app, root, create = true)
        val storage = ApplicationServices(storageContext, ApplicationImageBudget.create(64), SourceInput {
            error("The capacity refusal may not borrow an acquisition source")
        })
        val graph = runBlocking { storage.imports() }
        try {
            val settings = File(storageContext.filesDir, "library-settings/active-library")
            val priorPointer = settings.readBytes()
            val priorGrants = LibraryIndependentRootGrants.inventory(app)
            val actualTrees = LibraryIndependentRootGrants.spellings(folder).map(Uri::toString).toSet()
            val stageExisted = AtomicBoolean()
            withIsolatedStorageSettings(storageContext, storage, graph.activation) { _, backup ->
                LibraryProviderMutationWitness.start().use { writes ->
                    LibraryBackupCapacityWitness.refuseSecondMeasurement(actualTrees) {
                        val stage = checkNotNull(storageContext.filesDir.listFiles()).single { it.name.startsWith("library-out-") }
                        stageExisted.set(File(stage, "catalog.sqlite").isFile && !File(stage, "export.intent").exists())
                    }.use { limit ->
                        retainedPicker.onNodeWithTag("library-backup-export").assertIsEnabled().performClick()
                        selectHintedSettingsBackupDestination(instrumentation, app, backup, graph.activation, folder, retainedPicker)
                        retainedPicker.waitUntil(45_000) { !backup.state.value.busy && backup.state.value.notice != null }
                        assertEquals(LibraryBackupSession.Notice.CAPACITY, backup.state.value.notice)
                        assertEquals(2, limit.measurements())
                    }
                    assertEquals(listOf(0, 0, 0), writes.counts())
                }
                assertTrue(stageExisted.get())
                retainedPicker.onNodeWithText(app.getString(R.string.library_backup_no_space)).assertIsDisplayed()
                retainedPicker.onNodeWithTag("library-backup-export").assertIsEnabled()
                assertEquals(0, checkNotNull(backup.state.value.history).unresolvedCount)
                assertTrue(checkNotNull(storageContext.filesDir.list()).none { it.startsWith("library-out-") })
            }
            assertArrayEquals(priorPointer, settings.readBytes())
            assertEquals(priorGrants, LibraryIndependentRootGrants.inventory(app))
        } finally { graph.close() }
    }

    @Test fun settingsStartsAnEmptyLibraryAndRetainsThePreviousCopy() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val folder = settingsFixtureFolder()
        val storageContext = isolatedDefaultMoveContext(app, File(app.filesDir.canonicalFile, "library-start-empty-settings-$folder"), create = true)
        val image = LibraryDefaultFolderExportProbe.originalPng()
        val storage = ApplicationServices(storageContext, ApplicationImageBudget.create(64), SourceInput { image.inputStream() })
        val (issuing, original) = runBlocking {
            val graph = storage.imports()
            val album = graph.store.documents.createDocument("Earlier private library")
            val batch = graph.store.imports.beginImport(album, 1, null)
            val saved = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/earlier-private"), batch.parentId)
                .single() as IngestResult.Committed
            graph.activation to graph.store.committedSources.load(saved.sourceId).file
        }
        val startingGrants = LibraryIndependentRootGrants.inventory(app)
        val pointer = File(storageContext.filesDir, "library-settings/active-library")
        val priorPointer = pointer.readBytes()
        val next = withIsolatedStorageSettings(storageContext, storage, issuing) { settings, _ ->
            selectHintedSettingsFiles(instrumentation, app, settings, issuing, folder, select = true, ui = retainedPicker, emptyFolder = true)
            retainedPicker.waitUntil(30_000) { !settings.state.value.busy && (settings.state.value.review != null || settings.state.value.error) }
            val review = checkNotNull(settings.state.value.review)
            assertTrue((review.prepared as LibraryStorageViewModel.Prepared.ChangeFolder).preview is AndroidLibraryStartup.FolderPreview.Empty)
            assertArrayEquals(priorPointer, pointer.readBytes())
            retainedPicker.onNodeWithTag("library-storage-open").assertTextEquals(app.getString(R.string.library_empty_start)).performClick()
            retainedPicker.waitUntil(45_000) { !settings.state.value.busy && (settings.state.value.change != null || settings.state.value.error) }
            assertFalse(settings.state.value.error)
            checkNotNull(settings.state.value.change?.current)
        }
        assertEquals(issuing.number + 1, next.number)
        assertTrue(issuing.libraryId != next.libraryId)
        assertArrayEquals(image, original.readBytes())
        val scratch = File(storageContext.filesDir, "library-working-scratch")
        assertTrue(checkNotNull(File(scratch, "files-empty-attempts-v2").list()).isEmpty())
        val records = checkNotNull(File(scratch, "files-empty-history-v2").listFiles()).single()
        assertEquals(2, checkNotNull(records.list()).count { it.endsWith(".spent") })
        assertNotNull(File(records, "new-library.intent").takeIf(File::isFile))
        val kept = (LibraryIndependentRootGrants.inventory(app).keys - startingGrants.keys).single()
        assertTrue(Uri.parse(kept) in LibraryIndependentRootGrants.spellings(folder))
        assertEquals(startingGrants + (kept to (true to true)), LibraryIndependentRootGrants.inventory(app))
        val cold = ApplicationServices(storageContext, ApplicationImageBudget.create(64), SourceInput { error("This is a read-only reopen") })
        val presentation = runBlocking { cold.openLibraryPresentation() }
        assertTrue(presentation.selectedFolder && !presentation.reconnect)
        assertEquals(next, presentation.activation)
        runBlocking {
            val current = cold.readLibraryHomeAlbums(next, null, AlbumOrder.MODIFIED, java.util.Locale.ROOT, null, 2)
            assertTrue(current.albums.isEmpty())
        }
    }

    @Test fun settingsCopiesIntoTheExistingDefaultRoomStoreWithoutSwitchingOrWritingTheSource() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val folder = settingsFixtureFolder()
        val arguments = InstrumentationRegistry.getArguments()
        val incomingDigest = requireNotNull(arguments.getString("libraryFixtureOriginal")).also { require(it.matches(Regex("[0-9a-f]{64}"))) }
        val incomingExtent = requireNotNull(arguments.getString("libraryFixtureOriginalBytes")?.toLongOrNull()).also { require(it > 0) }
        val witness = LibraryIndependentRootGrants
        val (source, _) = witness.paths(folder)
        val grants = witness.inventory(app)
        witness.refuseEffectiveWrite(app, witness.spellings(source))
        witness.refuseParentAccess(app, folder)
        val graph = runBlocking { app.services.imports() }
        val issued = graph.activation
        when (arguments.getString("libraryDefaultImportFreshSeed")) {
            null -> Unit
            "1" -> seedDefaultImportFixture(app, graph)
            else -> error("Unknown Default Import fixture")
        }
        val local = runBlocking { graph.store.catalog.list(null, 2) }.single()
        assertEquals("Synthetic Settings backup", local.title)
        val beforeAlbum = runBlocking { graph.store.catalog.load(local.documentId) }
        val localPage = beforeAlbum.pages.single()
        val localRecipe = runBlocking { graph.store.editablePages.load(local.documentId, localPage.pageId) }
        val localRecipeBytes = RecipeCodec.encode(localRecipe.recipe)
        val existingSource = runBlocking { graph.store.committedSources.load(localPage.sourceId) }
        val originalBytes = existingSource.file.readBytes()
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val pointerBytes = pointer.readBytes()
        val database = app.getDatabasePath("pristinepage.db")
        fun identity(file: File) = Os.stat(file.path).let { it.st_dev to it.st_ino }
        val pointerIdentity = identity(pointer)
        val databaseIdentity = identity(database)
        val owner = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        val incoming = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")

        LibraryProviderMutationWitness.start().use { mutations ->
            compose.onNodeWithTag("atelier-settings").performClick()
            compose.onNodeWithTag("settings-open-library_storage").performClick()
            selectHintedSettingsFiles(instrumentation, app, owner, issued, source, select = true, action = LibraryStorageViewModel.Action.IMPORT)
            compose.waitUntil(30_000) { owner.state.value.review != null || owner.state.value.error }
            val review = checkNotNull(owner.state.value.review)
            assertTrue(review.prepared is LibraryStorageViewModel.Prepared.DefaultImportFolder)
            assertEquals(issued, review.issuing)
            assertEquals(null, review.active)
            val readGrant = (witness.inventory(app).keys - grants.keys).single()
            assertTrue(Uri.parse(readGrant) in witness.spellings(source))
            assertEquals(grants + (readGrant to (true to false)), witness.inventory(app))
            assertEquals(listOf(local.documentId), runBlocking { graph.store.catalog.list(null, 2).map { it.documentId } })
            assertArrayEquals(pointerBytes, pointer.readBytes())
            compose.onNodeWithText(app.getString(R.string.library_copy_confirm, app.getString(R.string.library_default_location), review.picked))
                .assertIsDisplayed()
            compose.onNodeWithTag("library-storage-open").assertTextEquals(app.getString(R.string.library_copy_and_merge)).performClick()
            compose.waitUntil(50_000) { owner.state.value.let { state ->
                !state.busy && (state.error || state.defaultImportUnconfirmed ||
                    runBlocking { graph.store.catalog.list(null, 3).any { it.documentId == incoming } })
            } }
            assertFalse("The ordinary success witness cannot count an unconfirmed delivery", owner.state.value.defaultImportUnconfirmed)
            assertFalse("The ordinary success witness must not show a storage refusal", owner.state.value.error)
            assertEquals(issued, runBlocking { app.services.storageLocation() }.activation)
            assertEquals(null, runBlocking { app.services.storageLocation() }.folderLabel)
            assertEquals(pointerIdentity, identity(pointer))
            assertEquals(databaseIdentity, identity(database))
            assertArrayEquals(pointerBytes, pointer.readBytes())
            assertArrayEquals(originalBytes, existingSource.file.readBytes())
            assertEquals(setOf(local.documentId, incoming), runBlocking { graph.store.catalog.list(null, 3).map { it.documentId }.toSet() })
            assertEquals(beforeAlbum, runBlocking { graph.store.catalog.load(local.documentId) })
            val reopenedRecipe = runBlocking { graph.store.editablePages.load(local.documentId, localPage.pageId) }
            assertEquals(localRecipe.recipeRevision, reopenedRecipe.recipeRevision)
            assertEquals(localRecipe.sourceId, reopenedRecipe.sourceId)
            assertArrayEquals(localRecipeBytes, RecipeCodec.encode(reopenedRecipe.recipe))
            val retainedSource = runBlocking { graph.store.committedSources.load(reopenedRecipe.sourceId) }
            assertEquals(existingSource.inspection, retainedSource.inspection)
            assertEquals(existingSource.sourceByteHash, retainedSource.sourceByteHash)
            assertArrayEquals(originalBytes, retainedSource.file.readBytes())
            val imported = runBlocking { graph.store.catalog.load(incoming) }.pages.single()
            assertEquals(0, imported.ordinal)
            assertEquals(2L, imported.recipeRevision)
            assertEquals(1, runBlocking { graph.store.editablePages.load(incoming, imported.pageId) }.recipe.geometry.outputQuarterTurns)
            val copied = runBlocking { graph.store.committedSources.load(imported.sourceId) }
            assertEquals(incomingDigest, copied.sourceByteHash)
            assertEquals(incomingExtent, copied.file.length())
            assertEquals(incomingDigest, sha256(copied.file.readBytes()))
            assertEquals(grants, witness.inventory(app))
            assertEquals(listOf(0, 0, 0), mutations.counts())
        }
    }

    /** Read the exact previous Default import via the ordinary Settings page without launching another picker or writer. */
    @Test fun settingsShowsTheRetainedDefaultImportWithoutReplayingIt() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext.applicationContext as PristinePageApplication
        val args = InstrumentationRegistry.getArguments()
        val operation = requireNotNull(args.getString("libraryRetainedDefaultOperation"))
        assertEquals(operation, UUID.fromString(operation).toString())
        val expectedIntent = requireNotNull(args.getString("libraryRetainedDefaultIntent"))
        val expectedCatalog = requireNotNull(args.getString("libraryRetainedDefaultCatalog"))
        val originalDigest = requireNotNull(args.getString("libraryRetainedDefaultOriginal"))
        val originalBytes = requireNotNull(args.getString("libraryRetainedDefaultOriginalBytes")?.toLongOrNull())
        val graph = runBlocking { app.services.imports() }
        assertEquals(1L, graph.activation.number)
        // The real Settings journey has a normal graph. Separately, an uninitialized composition must not touch its app files or provider just to check status.
        val lockedContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = error("Import status cannot initialize an unopened graph")
        }
        val unopened = ApplicationServices(lockedContext, graph.budget, object : SourceInput {
            override fun open(boundReference: String) = error("Import status cannot open an original")
        })
        assertEquals(DefaultImportStatus.Unavailable, runBlocking { unopened.defaultImportStatus(graph.activation, operation) })
        val files = app.filesDir.canonicalFile
        val intent = File(files, "store/library-default-import-intents/$operation/intent")
        val candidate = File(files, "store/library-default-import-stages/$operation/candidate.sqlite")
        val pointer = File(files, "library-settings/active-library")
        val db = app.getDatabasePath("pristinepage.db")
        fun identity(file: File) = Os.stat(file.path).let { it.st_dev to it.st_ino }
        val pointerBefore = pointer.readBytes()
        val identities = listOf(intent, candidate, pointer, db).map(::identity)
        fun requireEvidence() {
            assertEquals(expectedIntent, sha256(intent.readBytes()))
            assertEquals(expectedCatalog, sha256(candidate.readBytes()))
            assertEquals(identities, listOf(intent, candidate, pointer, db).map(::identity))
            assertArrayEquals(pointerBefore, pointer.readBytes())
        }
        requireEvidence()
        val grants = LibraryIndependentRootGrants.inventory(app)
        val imported = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
        val before = runBlocking { graph.store.catalog.load(imported) }
        assertEquals(2L, before.pages.single().recipeRevision)
        val sourceId = before.pages.single().sourceId
        val original = runBlocking { graph.store.committedSources.load(sourceId) }
        val originalNode = identity(original.file)
        fun requireOriginal() {
            val retained = runBlocking { graph.store.committedSources.load(sourceId) }
            assertEquals(original.file, retained.file)
            assertEquals(originalNode, identity(retained.file))
            assertEquals(originalDigest, retained.sourceByteHash)
            assertEquals(originalBytes, retained.file.length())
            assertEquals(originalDigest, sha256(retained.file.readBytes()))
        }
        requireOriginal()
        val owner = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        compose.waitUntil(40_000) { owner.state.value.defaultImportStatus == DefaultImportStatus.Retained(1, 0) }
        compose.onNodeWithTag("library-storage-import-completed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("library-storage-import").assertIsEnabled()
        assertEquals(graph.activation, owner.state.value.location?.activation)
        assertEquals(null, owner.state.value.picker)
        assertEquals(null, owner.state.value.review)
        assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
        assertEquals(before, runBlocking { graph.store.catalog.load(imported) })
        requireOriginal()
        requireEvidence()
    }

    /** Only a new, independently admitted emulator may seed an ordinary editable Default album for this witness. */
    private fun seedDefaultImportFixture(app: PristinePageApplication, graph: ApplicationImports) {
        assertEquals(1L, graph.activation.number)
        assertTrue(LibraryIndependentRootGrants.inventory(app).isEmpty())
        assertTrue(runBlocking { graph.store.catalog.list(null, 1) }.isEmpty())
        val files = app.filesDir.canonicalFile
        val spent = File(files, "library-default-import-native-seed-spent")
        val cacheRoot = File(app.cacheDir.canonicalFile, "editor-journey-fixtures")
        check(cacheRoot.isDirectory || cacheRoot.mkdir())
        check(cacheRoot.canonicalFile == cacheRoot && cacheRoot.isDirectory)
        val png = LibraryDefaultFolderExportProbe.originalPng()
        val fixture = File(cacheRoot, "${UUID.randomUUID()}.png")
        check(spent.createNewFile()) { "This exact Default test seed is already spent" }
        check(fixture.createNewFile())
        val original = Os.stat(fixture.path).let { it.st_dev to it.st_ino }
        try {
            fixture.writeBytes(png)
            runBlocking {
                val album = graph.store.documents.createDocument("Synthetic Settings backup")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val uri = "content://${app.packageName}.editor-fixtures/${fixture.nameWithoutExtension}"
                val saved = graph.photoImports.importProviderReferences(listOf(uri), batch.parentId).single() as IngestResult.Committed
                val decoded = graph.store.committedSources.load(saved.sourceId)
                assertArrayEquals(png, decoded.file.readBytes())
                val current = graph.store.editablePages.load(album, saved.pageId)
                val turn = current.recipe.copy(geometry = (current.recipe.geometry as GeometryRecipe.None).copy(outputQuarterTurns = 1))
                val edited = graph.store.documents.saveRecipe(saved.pageId, 1, turn) as SaveRecipeResult.Saved
                assertEquals(2L, edited.recipeRevision)
            }
        } finally {
            // Scope teardown to the claimed cache inode; preserve every other fixture and the committed original.
            check(Os.stat(fixture.path).let { it.st_dev to it.st_ino } == original && fixture.delete() && !fixture.exists())
        }
    }

    @Test fun settingsMoveMergesOnlyAfterExplicitReviewAndPreservesTheOldTree() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val folder = settingsFixtureFolder()
        val (source, destination) = LibraryIndependentRootGrants.paths(folder)
        val grants = LibraryIndependentRootGrants
        val baseline = grants.inventory(app)
        grants.refuseEffectiveWrite(app, grants.spellings(source) + grants.spellings(destination))
        grants.refuseParentAccess(app, folder)
        val original = runBlocking { app.services.storageLocation() }
        check(original.folderLabel == null && !original.needsReconnect)
        val owner = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val attempts = File(app.filesDir.canonicalFile, "library-selected-merge-v1/merge-stages")
        val previousAttempts = attempts.list()?.toSet().orEmpty()
        val spent = File(app.filesDir.canonicalFile, "library-settings-move-witness-$folder")
        check(!spent.exists())

        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        selectHintedSettingsFiles(instrumentation, app, owner, original.activation, source, select = true)
        // Files return precedes the asynchronous grant check and verification of the closed source catalog.
        compose.waitUntil(25_000) { owner.state.value.let { !it.busy && (it.review != null || it.error) } }
        assertFalse("Settings refused the selected source before review", owner.state.value.error)
        compose.onNodeWithTag("library-storage-open").assertIsDisplayed().performClick()
        compose.waitUntil(25_000) {
            owner.state.value.let { it.location?.activation?.number == original.activation.number + 1 && !it.busy &&
                it.moveStatus == AndroidLibraryStartup.SelectedMoveStatus.Clear }
        }
        val issuing = checkNotNull(owner.state.value.location).activation
        val before = pointer.readBytes()
        val sourceGrant = (grants.inventory(app).keys - baseline.keys).single()
        assertTrue(Uri.parse(sourceGrant) in grants.spellings(source))
        assertEquals(baseline + (sourceGrant to (true to true)), grants.inventory(app))

        selectHintedSettingsFiles(instrumentation, app, owner, issuing, destination, select = true)
        compose.waitUntil(25_000) { owner.state.value.let { !it.busy && (it.review != null || it.error) } }
        assertFalse("Settings refused the selected destination before review", owner.state.value.error)
        val destinationGrant = (grants.inventory(app).keys - baseline.keys - sourceGrant).single()
        assertTrue(Uri.parse(destinationGrant) in grants.spellings(destination))
        val review = checkNotNull(owner.state.value.review)
        val staleOpen = checkNotNull(compose.onNodeWithTag("library-storage-open").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.onNodeWithTag("library-storage-move-review").assertIsEnabled().performClick()
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag("library-storage-move-confirm") and isEnabled()).fetchSemanticsNodes().size == 1 }
        val moveReview = checkNotNull(owner.state.value.review)
        compose.runOnUiThread { staleOpen() }
        assertTrue("A previous Open callback must not consume the Move review", owner.state.value.review === moveReview)
        compose.onNodeWithText("Move and merge the library in ${checkNotNull(review.active)} into ${review.picked}? PristinePage will keep the source folder and its files.").assertIsDisplayed()
        assertArrayEquals(before, pointer.readBytes())
        assertEquals(previousAttempts, attempts.list()?.toSet().orEmpty())
        assertEquals(issuing, runBlocking { app.services.storageLocation().activation })

        Files.write(spent.toPath(), before, CREATE_NEW)
        compose.onNodeWithTag("library-storage-move-confirm").performClick()
        compose.waitUntil(60_000) {
            owner.state.value.let { !it.busy && (it.error || it.location?.activation?.number == issuing.number + 1) }
        }
        assertFalse(owner.state.value.error)
        val adopted = checkNotNull(owner.state.value.location).activation
        assertEquals(issuing.number + 1, adopted.number)
        assertTrue(issuing.libraryId != adopted.libraryId)
        val operation = (attempts.list()?.toSet().orEmpty() - previousAttempts).single()
        val committed = File(attempts, operation)
        assertTrue(File(committed, "move.intent").isFile)
        assertTrue(File(committed, "selected-merge.complete").isFile)
        assertTrue(File(committed, "move.ack").isFile)
        assertEquals(3, checkNotNull(committed.list()).count { it.matches(Regex("[a-f0-9]{64}\\.spent")) })
        val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
        assertEquals(listOf(0, 1), runBlocking { app.services.loadLibraryAlbum(adopted, album) }.pages.map { it.ordinal })
        assertEquals(baseline + (sourceGrant to (true to true)) + (destinationGrant to (true to true)), grants.inventory(app))
        grants.refuseParentAccess(app, folder)
        // Independent host readback still has to verify the untouched source, exact closed child, both grants and spends.
    }

    @Test fun settingsMovesTheSyntheticDefaultIntoAPopulatedFilesLibrary() = ordinaryDefaultPopulatedMove(false)

    @Test fun settingsMovesTheRetainedSyntheticDefaultIntoANewFilesLibrary() = ordinaryDefaultPopulatedMove(true)

    @Test fun retainedDefaultSettingsCancelsFilesWithoutStartingAMove() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        check(InstrumentationRegistry.getArguments().getString("libraryDefaultPopulatedMoveFixture") == null)
        val folder = settingsFixtureFolder()
        val (destination, _) = LibraryIndependentRootGrants.paths(folder)
        val location = runBlocking { app.services.storageLocation() }
        check(location.folderLabel == null && !location.needsReconnect && location.activation.number == 1L)
        val inventory = LibraryIndependentRootGrants.inventory(app)
        check(inventory.isEmpty())
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val before = pointer.readBytes()
        val storage = retainedMain.runOnUiThread { ViewModelProvider(retainedMain.activity)[LibraryStorageViewModel::class.java] }
        LibraryProviderMutationWitness.start().use { mutation ->
            retainedMain.onNodeWithTag("atelier-settings").performClick()
            retainedMain.onNodeWithTag("settings-open-library_storage").performClick()
            selectHintedSettingsFiles(instrumentation, app, storage, location.activation, destination, select = false, ui = retainedMain)
            retainedMain.waitUntil(10_000) { storage.state.value.let { it.picker == null && !it.busy } }
            val outcome = storage.state.value
            assertFalse(outcome.error)
            assertEquals(null, outcome.review)
            assertEquals(null, outcome.change)
            assertEquals(inventory, LibraryIndependentRootGrants.inventory(app))
            assertArrayEquals(before, pointer.readBytes())
            assertEquals(listOf(0, 0, 0), mutation.counts())
        }
    }

    private fun ordinaryDefaultPopulatedMove(retained: Boolean) {
        val ui = if (retained) retainedMain else compose
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("libraryDefaultPopulatedMoveFixture") == if (retained) "retained-synthetic" else "fresh-synthetic")
        val predecessor = UUID.fromString(requireNotNull(args.getString("libraryDestinationPredecessor"))).toString()
        val folder = settingsFixtureFolder()
        val files = app.filesDir.canonicalFile
        val settings = File(files, "library-settings")
        val pointer = File(settings, "active-library")
        val oldWitness = if (retained) {
            val prior = requireNotNull(args.getString("libraryPriorMoveFixture"))
            check(prior.matches(Regex("PristinePage-tree-[a-f0-9]{12}")) && !prior.equals(folder, ignoreCase = true))
            File(files, "library-default-populated-move-witness-$prior").also {
                check(it.isFile && it.canonicalFile == it && it.length() in 1L..320L)
                check(File(files, "library-default-import-native-seed-spent").isFile)
                check(listOf("library-empty-move-v1", "library-default-populated-move-v1").all { name ->
                    Files.notExists(File(files, name).toPath(), NOFOLLOW_LINKS)
                })
                // Before the first cutover, the initial Default pointer is the only selection record.
                check(Files.isDirectory(settings.toPath(), NOFOLLOW_LINKS))
                check(Files.newDirectoryStream(settings.toPath()).use { entries ->
                    entries.asSequence().take(2).map { entry -> entry.fileName.toString() }.toList()
                } == listOf("active-library"))
                assertArrayEquals(it.readBytes(), pointer.readBytes())
            }
        } else null
        val (destination, _) = LibraryIndependentRootGrants.paths(folder)
        val witness = LibraryIndependentRootGrants
        val grants = witness.inventory(app)
        check(grants.isEmpty())
        witness.refuseEffectiveWrite(app, witness.spellings(destination))
        witness.refuseParentAccess(app, folder)
        val graph = runBlocking { app.services.imports() }
        val issuing = graph.activation
        check(issuing.number == 1L)
        if (!retained) {
            check(runBlocking { graph.store.catalog.list(null, 2).isEmpty() })
            seedDefaultImportFixture(app, graph)
        }
        val local = runBlocking { graph.store.catalog.list(null, 2).single() }
        val page = runBlocking { graph.store.catalog.load(local.documentId).pages.single() }
        val original = runBlocking { graph.store.committedSources.load(page.sourceId).file }
        check(local.title == "Synthetic Settings backup" && !local.hasPendingImport && page.recipeRevision == 2L)
        val accepted = runBlocking { graph.store.editablePages.load(local.documentId, page.pageId) }
        check((accepted.recipe.geometry as? GeometryRecipe.None)?.outputQuarterTurns == 1)
        check(original.isFile && original.length() == 81L)
        val originalBytes = original.readBytes()
        val originalHash = sha256(originalBytes)
        assertArrayEquals(LibraryDefaultFolderExportProbe.originalPng(), originalBytes)
        val priorPointer = pointer.readBytes()
        oldWitness?.let { assertArrayEquals(it.readBytes(), priorPointer) }
        val spent = File(files, "library-default-populated-move-witness-$folder")
        check(!spent.exists())
        val owner = ui.runOnUiThread { ViewModelProvider(ui.activity)[LibraryStorageViewModel::class.java] }
        LibraryProviderMutationWitness.start().use { mutation ->
            ui.onNodeWithTag("atelier-settings").performClick()
            ui.onNodeWithTag("settings-open-library_storage").performClick()
            selectHintedSettingsFiles(instrumentation, app, owner, issuing, destination, select = true, ui = ui)
            ui.waitUntil(30_000) { owner.state.value.let { !it.busy && (it.review != null || it.error) } }
            val grant = (witness.inventory(app).keys - grants.keys).single()
            val tree = Uri.parse(grant)
            assertTrue(tree in witness.spellings(destination))
            val parent = reconnectPublication(app.contentResolver, tree, predecessor)
            ui.onNodeWithTag("library-storage-move-review").assertIsEnabled().performClick()
            ui.waitUntil(30_000) {
                owner.state.value.let { !it.busy && (it.review?.prepared is LibraryStorageViewModel.Prepared.DefaultMoveToPopulated || it.error) }
            }
            val confirmation = checkNotNull(owner.state.value.review)
            assertTrue(confirmation.prepared is LibraryStorageViewModel.Prepared.DefaultMoveToPopulated)
            ui.onNodeWithText(app.getString(R.string.library_move_from_default_confirm,
                app.getString(R.string.library_default_location), confirmation.picked)).assertIsDisplayed()
            assertEquals(listOf(0, 0, 0), mutation.counts())
            assertArrayEquals(priorPointer, pointer.readBytes())
            Files.write(spent.toPath(), priorPointer, CREATE_NEW)
            ui.onNodeWithTag("library-storage-move-confirm").performClick()
            ui.waitUntil(65_000) {
                owner.state.value.let { !it.busy && (it.error || it.location?.activation?.number == issuing.number + 1) }
            }
            assertFalse(owner.state.value.error)
            val adopted = checkNotNull(owner.state.value.location).activation
            assertEquals(issuing.number + 1, adopted.number)
            assertTrue(adopted.libraryId != issuing.libraryId)
            assertTrue(runCatching { runBlocking { app.services.loadLibraryAlbum(issuing, local.documentId) } }.isFailure)
            assertEquals(page.pageId, runBlocking { app.services.loadLibraryAlbum(adopted, local.documentId).pages.single().pageId })
            assertEquals(parent, reconnectPublication(app.contentResolver, tree, predecessor))
            assertEquals(originalHash, sha256(original.readBytes()))
            assertEquals(grants + (grant to (true to true)), witness.inventory(app))
            assertTrue(mutation.counts().all { it > 0 })
        }
    }

    @Test fun settingsReturnsToTheRetainedDefaultAfterPopulatedMove() {
        val expected = retainedMoveActivation("libraryExpectedDefaultId", 3)
        val selected = retainedMoveActivation("libraryExpectedSelectedId", 2)
        check(selected.libraryId != expected.libraryId)
        returnToRetainedDefault(selected, expected, priorGrants = 1)
    }

    @Test fun settingsReturnsToTheRetainedDefaultAfterEmptyMove() {
        val expected = retainedMoveActivation("libraryExpectedDefaultId", 5)
        returnToRetainedDefault(expected.copy(number = 4), expected, priorGrants = 2)
    }

    private fun returnToRetainedDefault(selected: LibraryActivation, expected: LibraryActivation, priorGrants: Int) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PristinePageApplication
        val prior = runBlocking { app.services.storageLocation() }
        assertEquals(selected, prior.activation)
        assertTrue(prior.folderLabel != null && !prior.needsReconnect)
        val grants = LibraryIndependentRootGrants.inventory(app)
        assertEquals(List(priorGrants) { true to true }, grants.values.toList())
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val before = pointer.readBytes()
        val ui = retainedMain
        val owner = ui.runOnUiThread { ViewModelProvider(ui.activity)[LibraryStorageViewModel::class.java] }
        LibraryProviderMutationWitness.start().use { changes ->
            ui.onNodeWithTag("atelier-settings").performClick()
            ui.onNodeWithTag("settings-open-library_storage").performClick()
            ui.waitUntil(20_000) { ui.onAllNodes(hasTestTag("library-storage-use-default") and isEnabled()).fetchSemanticsNodes().size == 1 }
            ui.onNodeWithTag("library-storage-use-default").performScrollTo().performClick()
            assertTrue(owner.state.value.returnReview)
            assertArrayEquals(before, pointer.readBytes())
            assertEquals(selected, owner.state.value.location?.activation)
            assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
            ui.onNode(hasTestTag("library-storage-use-default").not() and hasText(app.getString(R.string.library_use_default)) and hasClickAction())
                .performClick()
            ui.waitUntil(20_000) { owner.state.value.let { !it.busy && (it.error || it.location?.activation == expected) } }
            assertFalse(owner.state.value.error)
            assertEquals(null, owner.state.value.location?.folderLabel)
            requireReturnedDefaultFixture(app, expected)
            assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
            assertEquals(listOf(0, 0, 0), changes.counts())
        }
    }

    @Test fun settingsExportsTheFreshMatchedDefaultBaseline() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val folder = settingsFixtureFolder()
        check(InstrumentationRegistry.getArguments().getString("libraryFreshMatchedDefault") == "1")
        val graph = runBlocking { app.services.imports() }
        seedDefaultImportFixture(app, graph)
        val activation = graph.activation
        val (document, page, original) = requireReturnedDefaultFixture(app, activation)
        val appFiles = app.filesDir.canonicalFile
        val settings = File(appFiles, "library-settings")
        val pointer = File(settings, "active-library")
        val before = pointer.readBytes()
        assertEquals(listOf("active-library"), settings.list()?.toList())
        assertEquals(DefaultImportStatus.Clear, runBlocking { app.services.defaultImportStatus(activation, null) })
        val ui = retainedMain
        app.savedOcrSignals.requireStartupReconciliation(activation)
        app.savedOcrSignals.onStartup(activation)
        ui.waitUntil(45_000) {
            app.savedOcrSignals.isStartupComplete(activation) &&
                runBlocking { graph.store.savedOcr.readStatus(document, page, 2) }?.phase in
                    setOf(SavedOcrWork.PagePhase.READY, SavedOcrWork.PagePhase.FAILED, SavedOcrWork.PagePhase.CANCELED)
        }
        val backup = ui.runOnUiThread { ViewModelProvider(ui.activity)[LibraryBackupViewModel::class.java].session }
        check(runBlocking { app.services.discoverDefaultBackups(activation) }.let { it.receipts.isEmpty() && it.unresolvedCount == 0 })
        ui.onNodeWithTag("atelier-settings").performClick()
        ui.onNodeWithTag("settings-open-library_storage").performClick()
        ui.waitUntil(20_000) {
            backup.state.value.issuedAt == activation &&
                ui.onAllNodes(hasTestTag("library-backup-export") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        ui.onNodeWithTag("library-backup-export").performScrollTo().performClick()
        selectHintedSettingsBackupDestination(instrumentation, app, backup, activation, folder, ui)
        ui.waitUntil(40_000) { ui.onAllNodes(hasTestTag("library-backup-completed")).fetchSemanticsNodes().size == 1 }
        val history = runBlocking { app.services.discoverDefaultBackups(activation) }
        assertEquals(0, history.unresolvedCount)
        val receipt = (history.receipts.single() as LibraryFolderExportState.Completed).receipt
        val source = runBlocking { graph.store.editablePages.load(document, page) }.sourceId
        assertArrayEquals(before, pointer.readBytes())
        assertEquals(emptyMap<String, Pair<Boolean, Boolean>>(), LibraryIndependentRootGrants.inventory(app))
        assertArrayEquals(LibraryDefaultFolderExportProbe.originalPng(), original.readBytes())
        Files.write(File(appFiles, "library-fresh-matched-baseline-$folder").toPath(),
            listOf("fresh-matched-default-v1", activation.libraryId, document.value, page.value, source.value,
                receipt.libraryId, receipt.generationId, receipt.folderName)
                .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII), CREATE_NEW)
    }

    private fun matchedDefaultActivation() = retainedMoveActivation("libraryExpectedDefaultId",
        when (InstrumentationRegistry.getArguments().getString("libraryFreshMatchedDefault")) {
            null -> 5L
            "1" -> 1L
            else -> error("Unknown matched Default baseline")
        })

    @Test fun settingsConfirmsTheSameMatchedDefaultBackupTwice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val expected = matchedDefaultActivation()
        val (document, page, original) = requireReturnedDefaultFixture(app, expected)
        val folder = settingsFixtureFolder()
        val witness = LibraryIndependentRootGrants
        val (source, _) = witness.paths(folder)
        val grants = witness.inventory(app)
        assertEquals(if (expected.number == 1L) emptyList() else List(2) { true to true }, grants.values.toList())
        witness.refuseEffectiveWrite(app, witness.spellings(source))
        witness.refuseParentAccess(app, folder)
        val graph = runBlocking { app.services.imports() }
        assertEquals(DefaultImportStatus.Clear, runBlocking { app.services.defaultImportStatus(expected, null) })
        val ui = retainedMain
        // Let the existing local OCR startup pass finish before taking the first review. Otherwise it can legitimately invalidate the reviewed baseline.
        ui.waitUntil(45_000) { app.savedOcrSignals.isStartupComplete(expected) }
        ui.waitUntil(45_000) {
            runBlocking { graph.store.savedOcr.readStatus(document, page, 2) }?.phase !in
                setOf(SavedOcrWork.PagePhase.QUEUED, SavedOcrWork.PagePhase.RUNNING)
        }
        val album = runBlocking { graph.store.catalog.load(document) }
        val first = runBlocking { graph.store.editablePages.load(document, page) }
        val canonical = RecipeCodec.encode(first.recipe)
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val database = app.getDatabasePath("pristinepage.db")
        val before = pointer.readBytes()
        fun nodes() = listOf(pointer, database, original).map { file -> Os.stat(file.path).let { it.st_dev to it.st_ino } }
        val physical = nodes()
        val ready = runBlocking {
            val review = checkNotNull(AlbumExportReview.prepare(album, null))
            // The saturated 3×2 fixture aliases under JPEG 4:2:0. The admitted one-pixel derivative still freezes the same exact saved recipe/source.
            app.services.generateDefaultAlbumExport(expected, review, ExportSettings(ExportFormat.JPEG,
                listOf(PageOutputSettings(page, OutputSpec(PixelSize(1, 1), RenderPurpose.EXPORT))), null,
                AlbumJpegQuality.BALANCED.settings, emptyList(), AlbumExportScope(album.document.title, listOf(1))), NamedExportRequest())
        }
        fun privateProof() = observeMatchedRoom(database) { db ->
            val frozen = db.rawQuery("""
                SELECT s.snapshotId,s.snapshotSha256,p.recipeRevision,p.originalPageId,p.sourceId,a.byteSha256,
                       p.recipeSha256,hex(p.recipe),hex(s.settings),p.sourceBlobId,p.byteSha256,p.pixelSha256
                FROM ExportArtifact a JOIN ExportSnapshot s ON a.snapshotId=s.snapshotId JOIN ExportPage p ON p.snapshotId=s.snapshotId
                WHERE a.artifactId=? LIMIT 2
            """.trimIndent(), arrayOf(ready.artifactId)).use { cursor ->
                check(cursor.moveToFirst())
                List(cursor.columnCount, cursor::getString).also { check(!cursor.moveToNext()) }
            }
            val pins = db.rawQuery("SELECT ownerType,ownerId FROM SourceReference WHERE sourceId=? LIMIT 40", arrayOf(first.sourceId.value)).use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) }
            }
            frozen to pins
        }
        val (frozen, initialPins) = privateProof()
        assertEquals(listOf("2", page.value, first.sourceId.value, ready.sha256), frozen.subList(2, 6))
        assertTrue(("EXPORT_PAGE" to "export-page-v1/${frozen[0]}/0") in initialPins)
        val owner = ui.runOnUiThread { ViewModelProvider(ui.activity)[LibraryStorageViewModel::class.java] }
        val confirmed = linkedSetOf<String>()
        val producers = linkedMapOf<String, Pair<String, String>>()
        LibraryProviderMutationWitness.start().use { mutations ->
            ui.onNodeWithTag("atelier-settings").performClick()
            ui.onNodeWithTag("settings-open-library_storage").performClick()
            repeat(2) { confirmation ->
                selectHintedSettingsFiles(instrumentation, app, owner, expected, source, select = true,
                    action = LibraryStorageViewModel.Action.IMPORT, ui = ui)
                ui.waitUntil(30_000) { owner.state.value.let { !it.busy && (it.error || it.review != null) } }
                val review = checkNotNull(owner.state.value.review)
                val preview = (review.prepared as LibraryStorageViewModel.Prepared.DefaultImportFolder).preview
                assertEquals(expected, preview.issuedAt)
                assertTrue(confirmed.add(preview.operationId))
                val readGrant = (witness.inventory(app).keys - grants.keys).single()
                assertTrue(Uri.parse(readGrant) in witness.spellings(source))
                assertEquals(grants + (readGrant to (true to false)), witness.inventory(app))
                val revisionBefore = 2L + 2L * confirmation
                assertEquals(revisionBefore, runBlocking { graph.store.editablePages.load(document, page) }.recipeRevision)
                assertArrayEquals(before, pointer.readBytes())
                ui.onNodeWithText(app.getString(R.string.library_copy_confirm, app.getString(R.string.library_default_location), review.picked))
                    .assertIsDisplayed()
                val revisionAfter = revisionBefore + 2
                val unconfirmed = AtomicReference<LibraryStorageViewModel.PendingDefaultImport>()
                // An idle Settings refresh can acknowledge the commit and erase pending state; observe it synchronously before the click.
                val observer = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                    owner.state.collect { state -> state.pendingDefaultImport?.let { unconfirmed.compareAndSet(null, it) } }
                }
                try {
                    ui.onNodeWithTag("library-storage-open").assertTextEquals(app.getString(R.string.library_copy_and_merge)).performClick()
                    ui.waitUntil(50_000) { owner.state.value.let { state ->
                        !state.busy && (state.error || unconfirmed.get() != null ||
                            runBlocking { graph.store.editablePages.load(document, page).recipeRevision } == revisionAfter)
                    } }
                    assertEquals("Settings recovered an unconfirmed delivery instead of delivering the ordinary confirmation", null, unconfirmed.get())
                } finally {
                    runBlocking { observer.cancelAndJoin() }
                }
                assertFalse(owner.state.value.error)
                assertFalse(owner.state.value.defaultImportUnconfirmed)
                val after = runBlocking { graph.store.editablePages.load(document, page) }
                assertEquals(revisionAfter, after.recipeRevision)
                assertEquals(first.sourceId, after.sourceId)
                assertArrayEquals(canonical, RecipeCodec.encode(after.recipe))
                assertEquals(listOf(document), runBlocking { graph.store.catalog.list(null, 2).map { it.documentId } })
                assertEquals(page, runBlocking { graph.store.catalog.load(document).pages.single().pageId })
                val text = runBlocking { graph.store.savedOcr.readText(document, page, revisionAfter) }
                assertEquals("Synthetic archive cafe\u0301", checkNotNull(text).text.value)
                assertEquals("fixture-ocr", text.configuration.engineId)
                assertEquals(page, runBlocking { graph.store.savedOcr.find("archive", null, 2).hits.single().page })
                val (producer, binding) = readMatchedLiveProducer(database, document, page, first.sourceId.value, revisionAfter)
                assertEquals(null, producers.put(producer, binding))
                observeMatchedRoom(database) { db ->
                    producers.forEach { (id, exact) ->
                        db.rawQuery("SELECT idempotenceKey,canonicalInputSha256 FROM Job WHERE jobId=? AND state='SUCCEEDED'", arrayOf(id)).use {
                            check(it.moveToFirst())
                            assertEquals(exact, it.getString(0) to it.getString(1))
                        }
                    }
                }
                assertEquals(DefaultImportStatus.Retained(confirmation + 1, 0, preview.operationId),
                    runBlocking { app.services.defaultImportStatus(expected, preview.operationId) })
                val (stillFrozen, pins) = privateProof()
                assertEquals(frozen, stillFrozen)
                assertTrue(pins.containsAll(initialPins))
                assertEquals(grants, witness.inventory(app))
                assertEquals(physical, nodes())
                assertArrayEquals(before, pointer.readBytes())
                assertArrayEquals(LibraryDefaultFolderExportProbe.originalPng(), original.readBytes())
                assertEquals(listOf(0, 0, 0), mutations.counts())
            }
        }
        val proof = File(app.filesDir.canonicalFile, "library-matched-import-witness-$folder")
        Files.write(proof.toPath(), listOf("matched-default-import-v1", document.value, page.value, first.sourceId.value,
            frozen[0], frozen[1], *confirmed.toTypedArray(), *producers.keys.toTypedArray()).joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII), CREATE_NEW)
    }

    private fun <T> observeMatchedRoom(database: File, observe: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS) {
            // Readback must not invoke Android's default destructive corruption handler.
        }.use(observe)

    private fun readMatchedLiveProducer(database: File, document: DocumentId, page: PageId, source: String, revision: Long):
        Pair<String, Pair<String, String>> = observeMatchedRoom(database) { db ->
            db.rawQuery("""
                SELECT j.jobId,j.idempotenceKey,j.canonicalInputSha256,w.inputSha256,w.generation,r.indexedText,r.verbatimText
                FROM Page p JOIN Source s USING(sourceId) JOIN OcrResult r USING(pageId) JOIN OcrPageWork w USING(pageId)
                JOIN Job j ON j.jobId=w.resultJobId AND w.jobId=j.jobId AND j.state='SUCCEEDED'
                WHERE p.documentId=? AND p.pageId=? AND p.sourceId=? AND p.currentRecipeRevision=?
                AND r.recipeRevision=p.currentRecipeRevision AND r.sourcePixelSha256=s.pixelSha256
                AND r.engineId='fixture-ocr' AND r.engineVersion=1 AND r.layout='SPARSE_TEXT'
            """.trimIndent(), arrayOf(document.value, page.value, source, revision.toString())).use {
                check(it.moveToFirst())
                val producer = it.getString(0)
                check(UUID.fromString(producer).toString() == producer)
                val key = it.getString(1)
                val digest = it.getString(2)
                assertEquals(it.getString(3), digest)
                assertEquals("ocr-page-v2/${page.value}/${it.getLong(4)}", key)
                assertEquals("Synthetic archive café", it.getString(5))
                assertEquals("Synthetic archive cafe\u0301", it.getString(6))
                assertFalse(it.moveToNext())
                producer to (key to digest)
            }
        }

    @Test fun cancelsMatchedDefaultImportCallerAfterItsExactCommit() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val activation = matchedDefaultActivation()
        val folder = settingsFixtureFolder()
        val witness = LibraryIndependentRootGrants
        val (source, _) = witness.paths(folder)
        val before = witness.inventory(app)
        val priorCount = matchedDeliveryPriorCount()
        val ui = retainedMain
        val owner = ui.runOnUiThread { ViewModelProvider(ui.activity)[LibraryStorageViewModel::class.java] }
        val database = app.getDatabasePath("pristinepage.db")
        val suffix = when (priorCount) {
            2 -> ""
            3 -> "-successor"
            4 -> "-fifth"
            else -> error("Unsupported Import delivery proof")
        }
        val proof = File(app.filesDir.canonicalFile, "library-matched-import-delivery-$folder$suffix")
        assertFalse(proof.exists())
        LibraryProviderMutationWitness.start().use { provider ->
            openSettledDefaultStorageSettings(activation)
            ui.waitUntil(30_000) { owner.state.value.defaultImportStatus == DefaultImportStatus.Retained(priorCount, 0) }
            assertEquals(activation, owner.state.value.location?.activation)
            selectHintedSettingsFiles(instrumentation, app, owner, activation, source, select = true,
                action = LibraryStorageViewModel.Action.IMPORT, ui = ui)
            ui.waitUntil(30_000) { owner.state.value.let { !it.busy && (it.error || it.review != null) } }
            val review = checkNotNull(owner.state.value.review)
            val preview = (review.prepared as LibraryStorageViewModel.Prepared.DefaultImportFolder).preview
            val operation = preview.operationId
            check(preview.issuedAt == activation && UUID.fromString(operation).toString() == operation)
            val grant = (witness.inventory(app).keys - before.keys).single()
            assertTrue(Uri.parse(grant) in witness.spellings(source))
            assertEquals(before + (grant to (true to false)), witness.inventory(app))
            val armed = AtomicBoolean()
            val withheld = AtomicBoolean()
            val observationFailure = AtomicReference<Throwable>()
            val postCommit = CancellationException("Test withheld the caller continuation after observing the committed Import")
            fun committedInRoom() = observeMatchedRoom(database) { db ->
                db.rawQuery("""
                    SELECT 1 FROM FileTransaction WHERE transactionId=? AND ownerId=transactionId
                    AND kind='LIBRARY_IMPORT' AND state='COMMITTED' AND attempt=1 AND typeof(payload)='blob'
                """.trimIndent(), arrayOf(operation)).use { it.moveToFirst() }
            }
            assertFalse(committedInRoom())
            val delivery = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    Dispatchers.Default.dispatch(context) {
                        try {
                            if (armed.get() && !withheld.get() && committedInRoom() && withheld.compareAndSet(false, true)) {
                                checkNotNull(context[Job]).cancel(postCommit)
                            }
                        } catch (failure: Exception) {
                            observationFailure.compareAndSet(null, failure)
                            checkNotNull(context[Job]).cancel()
                        } finally {
                            block.run()
                        }
                    }
                }
            }
            // Spend the real prepared application operation once; do not press the Settings confirmation again or inject into production.
            runBlocking {
                val result = async(delivery, start = CoroutineStart.UNDISPATCHED) {
                    app.services.importIntoDefaultFolder(preview) { check(armed.compareAndSet(false, true)) }
                    error("The canceled caller received an Import success")
                }
                try { result.await(); error("The Import delivery was not canceled") }
                catch (canceled: CancellationException) {
                    observationFailure.get()?.let { throw AssertionError("Could not observe the exact Room commit", it) }
                    assertTrue(withheld.get())
                    assertTrue(canceled === postCommit || canceled.cause === postCommit)
                }
            }
            assertEquals(DefaultImportStatus.Retained(priorCount + 1, 0, operation),
                runBlocking { app.services.defaultImportStatus(activation, operation) })
            ui.runOnUiThread { owner.cancelReview(review) }
            ui.waitUntil(10_000) { witness.inventory(app) == before }
            assertEquals(listOf(0, 0, 0), provider.counts())
            Files.write(proof.toPath(), "$operation\n".toByteArray(Charsets.US_ASCII), CREATE_NEW)
        }
    }

    @Test fun settingsFindsTheUndeliveredMatchedDefaultImport() {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PristinePageApplication
        val activation = matchedDefaultActivation()
        val operation = checkNotNull(args.getString("libraryExpectedImportOperation"))
        val expectedProducer = checkNotNull(args.getString("libraryExpectedImportProducer"))
        val document = DocumentId(checkNotNull(args.getString("libraryExpectedImportDocument")))
        val page = PageId(checkNotNull(args.getString("libraryExpectedImportPage")))
        val source = checkNotNull(args.getString("libraryExpectedImportSource"))
        val count = when (args.getString("libraryExpectedCompletedImportCount")) {
            null, "3" -> 3
            "4" -> 4
            "5" -> 5
            else -> error("Unknown retained readback extent")
        }
        val revision = 2L + count * 2L
        check(UUID.fromString(operation).toString() == operation)
        val ui = retainedMain
        val owner = ui.runOnUiThread { ViewModelProvider(ui.activity)[LibraryStorageViewModel::class.java] }
        openSettledDefaultStorageSettings(activation)
        ui.waitUntil(30_000) { owner.state.value.defaultImportStatus == DefaultImportStatus.Retained(count, 0) }
        ui.onNodeWithTag("library-storage-import-completed").performScrollTo().assertIsDisplayed()
        assertEquals(activation, owner.state.value.location?.activation)
        assertEquals(DefaultImportStatus.Retained(count, 0, operation),
            runBlocking { app.services.defaultImportStatus(activation, operation) })
        assertEquals(null, owner.state.value.picker)
        assertEquals(null, owner.state.value.review)
        val editable = runBlocking { app.services.loadLibraryEditorPage(EditorIdentity(document, page, activation)) }
        assertEquals(revision, editable.recipeRevision)
        assertEquals(source, editable.sourceId.value)
        assertEquals(expectedProducer, readMatchedLiveProducer(app.getDatabasePath("pristinepage.db"), document, page, source, revision).first)
    }

    private fun openSettledDefaultStorageSettings(activation: LibraryActivation) {
        val ui = retainedMain
        val home = ui.runOnUiThread { ViewModelProvider(ui.activity)[ImportLibraryViewModel::class.java].session }
        ui.waitUntil(30_000) { home.state.value.let { it.activation == activation && it.recovery != null && !it.loading && it.selectedId == null } }
        // Exercise the displayed Settings actions without depending on a coordinate tap reaching a newly resumed task after Files.
        ui.onNodeWithTag("atelier-settings").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        ui.onNodeWithTag("settings-screen-root").assertIsDisplayed()
        ui.onNodeWithTag("settings-open-library_storage").performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        ui.onNodeWithTag("settings-screen-library_storage").assertIsDisplayed()
    }

    @Test fun coldPickerGuardBlocksOnlyTheExactFilesAction() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val guard = ColdRecoveryPickerMonitor()
        assertEquals(null, guard.onStartActivity(Intent(app, MainActivity::class.java)))
        assertEquals(null, guard.onStartActivity(Intent(Intent.ACTION_OPEN_DOCUMENT)))
        assertEquals(0, guard.requests.get())
        assertEquals(Activity.RESULT_CANCELED, guard.onStartActivity(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))?.resultCode)
        assertEquals(1, guard.requests.get())
    }

    @Test fun settingsMovesTheReturnedDefaultIntoAnEmptyFilesFolder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val issuing = retainedMoveActivation("libraryExpectedDefaultId", 3)
        val (album, page, original) = requireReturnedDefaultFixture(app, issuing)
        val folder = settingsFixtureFolder()
        val witness = LibraryIndependentRootGrants
        val (destination, _) = witness.paths(folder)
        val grants = witness.inventory(app)
        assertEquals(listOf(true to true), grants.values.toList())
        witness.refuseEffectiveWrite(app, witness.spellings(destination))
        witness.refuseParentAccess(app, folder)
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val before = pointer.readBytes()
        val ui = retainedMain
        val owner = ui.runOnUiThread { ViewModelProvider(ui.activity)[LibraryStorageViewModel::class.java] }
        LibraryProviderMutationWitness.start().use { changes ->
            ui.onNodeWithTag("atelier-settings").performClick()
            ui.onNodeWithTag("settings-open-library_storage").performClick()
            selectHintedSettingsFiles(instrumentation, app, owner, issuing, destination, select = true, ui = ui, emptyFolder = true)
            ui.waitUntil(30_000) { owner.state.value.let { !it.busy && (it.review != null || it.error) } }
            val review = checkNotNull(owner.state.value.review)
            assertTrue((review.prepared as LibraryStorageViewModel.Prepared.ChangeFolder).preview is AndroidLibraryStartup.FolderPreview.Empty)
            ui.onNodeWithTag("library-storage-move-review").assertIsEnabled().performClick()
            val confirmation = checkNotNull(owner.state.value.review)
            assertTrue(confirmation.prepared is LibraryStorageViewModel.Prepared.MoveToEmpty)
            ui.onNodeWithText(app.getString(R.string.library_move_to_empty_confirm,
                app.getString(R.string.library_default_location), confirmation.picked)).assertIsDisplayed()
            assertEquals(listOf(0, 0, 0), changes.counts())
            assertArrayEquals(before, pointer.readBytes())
            val grant = (witness.inventory(app).keys - grants.keys).single()
            val tree = Uri.parse(grant)
            assertTrue(tree in witness.spellings(destination))
            val root = importProofRoot(app, tree)
            Files.write(File(app.filesDir.canonicalFile, "library-default-empty-move-settings-witness-$folder").toPath(), before, CREATE_NEW)
            val descriptorEvidence = File(app.filesDir.canonicalFile, "library-default-empty-move-descriptor-$folder")
            Files.write(descriptorEvidence.toPath(), "empty-move-descriptor-v1\n$tree\n$root\n".toByteArray(Charsets.US_ASCII), CREATE_NEW)
            ui.onNodeWithTag("library-storage-move-confirm").assertTextEquals(app.getString(R.string.library_move)).performClick()
            val adopted = issuing.copy(number = issuing.number + 1)
            ui.waitUntil(65_000) { owner.state.value.let { !it.busy && (it.error || it.location?.activation == adopted) } }
            assertFalse(owner.state.value.error)
            assertEquals(adopted, owner.state.value.location?.activation)
            assertTrue(owner.state.value.location?.folderLabel != null)
            val opened = runBlocking { app.services.loadLibraryEditorPage(EditorIdentity(album, page, adopted)) }
            assertEquals(2L, opened.recipeRevision)
            assertEquals(1, opened.recipe.geometry.outputQuarterTurns)
            assertArrayEquals(LibraryDefaultFolderExportProbe.originalPng(), original.readBytes())
            assertEquals(root, importProofRoot(app, tree))
            assertEquals(grants + (grant to (true to true)), witness.inventory(app))
            assertTrue(changes.counts().all { it > 0 })
        }
    }

    private fun retainedMoveActivation(argument: String, number: Long): LibraryActivation {
        val id = checkNotNull(InstrumentationRegistry.getArguments().getString(argument))
        check(UUID.fromString(id).toString() == id)
        return LibraryActivation(id, number)
    }

    private fun requireReturnedDefaultFixture(app: PristinePageApplication, expected: LibraryActivation): Triple<DocumentId, PageId, File> = runBlocking {
        val graph = app.services.imports()
        assertEquals(expected, graph.activation)
        val album = graph.store.catalog.list(null, 2).single()
        check(album.title == "Synthetic Settings backup" && !album.hasPendingImport)
        val page = graph.store.catalog.load(album.documentId).pages.single()
        val recipe = graph.store.editablePages.load(album.documentId, page.pageId)
        assertEquals(2L, recipe.recipeRevision)
        assertEquals(1, recipe.recipe.geometry.outputQuarterTurns)
        val original = graph.store.committedSources.load(page.sourceId).file
        assertArrayEquals(LibraryDefaultFolderExportProbe.originalPng(), original.readBytes())
        Triple(album.documentId, page.pageId, original)
    }

    @Test fun mainSettingsReconnectsAnInterruptedEditWithoutRepublishingIt() =
        mainSettingsJourney(applyEdit = false, reconnectEdit = true)

    @Test fun mainSettingsCancelsTheExactHintedFilesLocationWithoutChangingTheLibrary() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val folder = settingsFixtureFolder()
        val location = runBlocking { app.services.storageLocation() }
        check(location.folderLabel == null && !location.needsReconnect)
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val before = pointer.readBytes()
        val grants = LibraryIndependentRootGrants.inventory(app)
        val storage = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        selectHintedSettingsFiles(instrumentation, app, storage, location.activation, folder, select = false)
        compose.waitUntil(10_000) { storage.state.value.let { it.picker == null && !it.busy } }
        val outcome = storage.state.value
        assertFalse(outcome.error)
        assertEquals(null, outcome.review)
        assertEquals(null, outcome.change)
        assertEquals(location.activation, runBlocking { app.services.storageLocation() }.activation)
        assertArrayEquals(before, pointer.readBytes())
        assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
    }

    @Test fun settingsRejectsExactAndPhysicallyAliasedImportSourcesBeforeReviewOrWriter() {
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("libraryImportSelfFixture") == "true") { "Requires an admitted synthetic Documents fixture" }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val folder = settingsFixtureFolder()
        val initial = runBlocking { app.services.storageLocation() }
        check(initial.folderLabel == null && !initial.needsReconnect)
        val originalGrants = LibraryIndependentRootGrants.inventory(app)
        val spellings = LibraryIndependentRootGrants.spellings(folder)
        check(originalGrants.keys.none { Uri.parse(it) in spellings })
        val storage = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        selectHintedSettingsFiles(instrumentation, app, storage, initial.activation, folder, select = true)
        compose.waitUntil(20_000) { storage.state.value.review != null }
        compose.onNodeWithTag("library-storage-open").performClick()
        compose.waitUntil(20_000) {
            storage.state.value.let { it.location?.activation?.number == initial.activation.number + 1 && !it.busy }
        }
        val issued = checkNotNull(storage.state.value.location).activation
        val retained = LibraryIndependentRootGrants.inventory(app)
        val selected = Uri.parse((retained.keys - originalGrants.keys).single())
        check(selected in spellings)
        val alias = spellings.single { it != selected }
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val before = pointer.readBytes()
        val notice = LibraryStorageViewModel.ImportNotice.Refused(LibraryImportRefusal.Reason.ACTIVE_FOLDER)
        val message = app.getString(R.string.library_import_active_folder)
        for (tree in listOf(selected, alias)) {
            val sawAliasReadGrant = AtomicBoolean()
            LibraryProviderMutationWitness.start {
                if (LibraryIndependentRootGrants.inventory(app)[alias.toString()] == (true to false)) sawAliasReadGrant.set(true)
            }.use { provider ->
                selectHintedSettingsFiles(instrumentation, app, storage, issued, folder, select = true,
                    action = LibraryStorageViewModel.Action.IMPORT, initialDocumentId = DocumentsContract.getTreeDocumentId(tree))
                compose.waitUntil(10_000) {
                    storage.state.value.let { !it.busy && it.picker == null && (it.importNotice != null || it.review != null || it.error) }
                }
                assertEquals(notice, storage.state.value.importNotice)
                assertNull(storage.state.value.review)
                assertNull(storage.state.value.change)
                compose.onNodeWithText(app.getString(R.string.library_copy_and_merge)).assertDoesNotExist()
                val rendered = compose.onNodeWithText(message).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
                assertEquals(LiveRegionMode.Polite, rendered.config[SemanticsProperties.LiveRegion])
                assertEquals(listOf(0, 0, 0), provider.counts())
                // This distinguishes Files returning the alternate grant from Files silently canonicalizing it to the active URI.
                assertEquals(tree == alias, sawAliasReadGrant.get())
                assertArrayEquals(before, pointer.readBytes())
                assertEquals(retained, LibraryIndependentRootGrants.inventory(app))
            }
        }
    }

    private fun selectHintedSettingsFiles(instrumentation: Instrumentation, app: Context, storage: LibraryStorageViewModel,
        activation: LibraryActivation, folder: String, select: Boolean,
        action: LibraryStorageViewModel.Action = LibraryStorageViewModel.Action.CHANGE,
        ui: AndroidComposeTestRule<*, out ComponentActivity> = compose,
        emptyFolder: Boolean = false,
        expectedChildren: Set<String> = if (emptyFolder) emptySet() else setOf("catalogs", "generations", "objects"),
        initialDocumentId: String = "primary:Documents/$folder",
    ) {
        val expected = LibraryFolderPickerContract(writable = action != LibraryStorageViewModel.Action.IMPORT).createIntent(app, Unit)
        val component = checkNotNull(expected.component)
        val initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", initialDocumentId)
        val hinted = AtomicBoolean()
        val unexpected = AtomicReference<String>()
        // Only the outgoing launch is hinted. Returning null lets the real Files activity and real cancellation run normally.
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT_TREE) return null
                if (intent.component != component || intent.flags != expected.flags ||
                    !intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false) || intent.data != null ||
                    intent.hasExtra(DocumentsContract.EXTRA_INITIAL_URI)) {
                    unexpected.compareAndSet(null, "The outgoing Settings intent did not match the app's writable Files contract")
                } else if (!hinted.compareAndSet(false, true)) {
                    unexpected.compareAndSet(null, "The Settings request launched Files more than once")
                } else {
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                }
                return null
            }
        }
        val button = if (action == LibraryStorageViewModel.Action.IMPORT) "library-storage-import" else "library-storage-folder"
        ui.waitUntil(10_000) { ui.onAllNodes(hasTestTag(button) and isEnabled()).fetchSemanticsNodes().size == 1 }
        instrumentation.addMonitor(monitor)
        try {
            ui.onNodeWithTag(button).performScrollTo().performClick()
            // Drive Compose recomposition through the Settings launch effect before waiting on the separate Files UI.
            try {
                ui.waitUntil(12_000) {
                    unexpected.get() != null || storage.state.value.error ||
                        instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == component.packageName
                }
            } catch (failure: ComposeTimeoutException) {
                throw AssertionError("The Settings chooser did not foreground; hinted=${hinted.get()}, pending=${storage.state.value.picker != null}", failure)
            }
            check(unexpected.get() == null) { checkNotNull(unexpected.get()) }
            assertTrue("The real Settings launch did not receive the test hint", hinted.get())
            assertFalse("Settings rejected the chooser launch", storage.state.value.error)
            fun requirePendingAction() {
                val pending = checkNotNull(storage.state.value.picker) { "Settings settled before the real Files action" }
                assertEquals(action, pending.action)
                assertEquals(activation, pending.ticket.issuedAt)
            }
            if (select) requirePendingAction()
            selectSettingsDestination(instrumentation, component.packageName, folder.substringAfterLast('/'), selectFolder = select,
                navigateFromRoot = false, expectedChildren = expectedChildren,
                allowExactWindowTitle = true)
            if (!select) {
                requirePendingAction()
                assertTrue("The Files chooser did not receive Back", cancelExactFiles(instrumentation, component.packageName, app.packageName) > 0)
            }
            check(unexpected.get() == null) { checkNotNull(unexpected.get()) }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun reconnectPublication(resolver: ContentResolver, tree: Uri, operation: String,
        original: Pair<String, Long>? = null,
    ): List<Triple<Long, Long, String>> {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val leaves = buildList {
            add("generations/$operation.complete" to 256L)
            add("catalogs/$operation.sqlite" to 2L * 1024 * 1024)
            if (original != null) add("objects/${original.first}" to original.second)
        }
        return leaves.map { (leaf, cap) ->
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "$root/$leaf")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(checkNotNull(resolver.openFileDescriptor(uri, "r"))).use { input ->
                val node = Os.fstat(input.fd)
                check(node.st_size in 1..cap)
                val bytes = ByteArray(node.st_size.toInt())
                val reader = java.io.DataInputStream(input)
                reader.readFully(bytes)
                check(reader.read() == -1)
                Triple(node.st_dev, node.st_ino, sha256(bytes))
            }
        }
    }

    private fun mainSettingsJourney(applyEdit: Boolean, reconnectEdit: Boolean = false, ordinaryApply: Boolean = false,
        renameAlbum: Boolean = false,
    ) {
        val args = InstrumentationRegistry.getArguments()
        check(!(applyEdit && reconnectEdit) && (!ordinaryApply || applyEdit) && (!renameAlbum || !applyEdit && !reconnectEdit))
        val mode = when {
            renameAlbum -> "rename"
            ordinaryApply -> "ordinary-apply"
            reconnectEdit -> "reconnect-edit"
            applyEdit -> "apply"
            else -> "fresh"
        }
        check(args.getString("librarySettingsOpenFixture") == mode) {
            "This journey requires an independently admitted synthetic app graph"
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val folder = settingsFixtureFolder()
        val graph = runBlocking { app.services.imports() }
        val initial = graph.activation
        assertEquals(if (ordinaryApply) 9L else if (reconnectEdit) 6L else if (applyEdit) 3L else 1L, initial.number)
        assertTrue(runBlocking { graph.store.catalog.list(null, 2) }.isEmpty())
        val witness = LibraryIndependentRootGrants
        val before = witness.inventory(app)
        if (applyEdit || reconnectEdit) {
            val priorFolder = args.getString("librarySettingsPriorFolder")
                ?.takeIf { it != folder && it.matches(Regex("PristinePage-tree-[0-9a-f]{12}")) }
                ?: error("No distinct retained Files grant baseline")
            val retainedFolders = setOf(priorFolder) + args.getString("librarySettingsSecondPriorFolder").let {
                if (it == null) emptySet() else {
                    check(reconnectEdit && it != folder && it != priorFolder && it.matches(Regex("PristinePage-tree-[0-9a-f]{12}")))
                    setOf(it)
                }
            }
            assertEquals(retainedFolders.size, before.size)
            for (retainedFolder in retainedFolders) {
                val previous = before.keys.map(Uri::parse).single { it in witness.spellings(retainedFolder) }
                assertEquals(true to true, before.getValue(previous.toString()))
            }
        } else assertTrue(before.isEmpty())
        val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
        val editor = compose.runOnUiThread { ViewModelProvider(compose.activity)[EditorViewModel::class.java] }
        val picker = checkNotNull(LibraryFolderPickerContract(writable = true).createIntent(app, Unit).component).packageName
        val folderButton = "library-storage-folder"
        fun openStorage() {
            compose.onNodeWithTag("atelier-settings").performClick()
            compose.onNodeWithTag("settings-open-library_storage").performClick()
        }
        fun enabled(tag: String) = compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().size == 1
        openStorage()
        val storage = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        val restoreHidden = args.getString("librarySettingsRestoreHidden") == "true"
        val hint = args.getString("librarySettingsExactHint") == "true"
        check(!restoreHidden || applyEdit)
        check(!reconnectEdit || hint)
        if (hint) {
            check((applyEdit || reconnectEdit || renameAlbum) && !restoreHidden && Build.VERSION.SDK_INT == 28)
            selectHintedSettingsFiles(instrumentation, app, storage, initial, folder, select = true)
        } else {
            compose.waitUntil(10_000) { enabled(folderButton) }
            compose.onNodeWithTag(folderButton).performScrollTo().performClick()
            compose.waitUntil(12_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == picker }
            selectSettingsDestination(instrumentation, picker, folder, touchNavigation = true, restorePreviouslyHidden = restoreHidden)
        }
        compose.waitUntil(20_000) { storage.state.value.review != null }
        val review = checkNotNull(storage.state.value.review)
        check(review.picked == folder || review.picked == "Documents/$folder")
        assertEquals(initial, runBlocking { app.services.storageLocation().activation })
        compose.onNodeWithText(app.getString(R.string.library_open_folder_confirm,
            app.getString(R.string.library_default_location), review.picked)).assertIsDisplayed()
        compose.onNodeWithTag("library-storage-open").performClick()
        compose.waitUntil(20_000) {
            val location = storage.state.value.location
            location?.activation?.libraryId == "9e940d7b-76c7-45ea-b5e4-0ad86f26ea13" &&
                location.activation.number > initial.number && !storage.state.value.busy
        }
        var selected = checkNotNull(storage.state.value.location).activation
        assertEquals(initial.number + 1, selected.number)
        val retained = witness.inventory(app)
        val exact = Uri.parse((retained.keys - before.keys).single())
        assertTrue(exact in witness.spellings(folder))
        assertEquals(before + (exact.toString() to (true to true)), retained)
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-back").performClick()
        val albumTag = "atelier-album-${album.value}"
        compose.waitUntil(20_000) { enabled(albumTag) }
        if (reconnectEdit) {
            val operation = requireNotNull(args.getString("librarySelectedAppendOperation"))
            check(UUID.fromString(operation).toString() == operation)
            val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
            val issuingPointer = pointer.readBytes()
            val issuingPage = runBlocking { app.services.loadLibraryAlbum(selected, album).pages.single().pageId }
            // Set up one completed but unadopted edit. From here on only the real Home/Settings and picker may recover it.
            val scratch = File(app.filesDir.canonicalFile, "recipe-reconnect-witness-$operation").apply { check(mkdir()) }
            val receipt = runBlocking {
                try {
                    LibraryDescriptorAncestryWitness.publishBoundRecipeEdit(app, scratch, selected, operation, album, issuingPage, 2, 2)
                } finally {
                    // Nonrecursive: never sweep unexpected evidence left by a failed scratch operation.
                    Files.delete(scratch.toPath())
                    check(!scratch.exists())
                }
            }
            assertEquals(operation, receipt.generationId)
            assertEquals(3L, receipt.revision)
            assertArrayEquals(issuingPointer, pointer.readBytes())
            val published = reconnectPublication(app.contentResolver, exact, operation)
            compose.onNodeWithTag(albumTag).performClick()
            compose.waitUntil(20_000) { enabled("library-reconnect") }
            assertArrayEquals(issuingPointer, pointer.readBytes())
            compose.onNodeWithTag("library-reconnect").performClick()
            selectHintedSettingsFiles(instrumentation, app, storage, selected, folder, select = true,
                action = LibraryStorageViewModel.Action.RECONNECT)
            val expected = selected.copy(number = selected.number + 1)
            compose.waitUntil(20_000) { storage.state.value.let { it.location?.activation == expected && !it.busy } }
            assertFalse(storage.state.value.error)
            assertEquals(expected, runBlocking { app.services.storageLocation() }.activation)
            assertEquals(retained, witness.inventory(app))
            assertEquals(published, reconnectPublication(app.contentResolver, exact, operation))
            Files.write(File(app.filesDir.canonicalFile, "library-settings-apply-pointer-$folder").toPath(),
                pointer.readBytes(), CREATE_NEW)
            selected = expected
            compose.onNodeWithTag("settings-back").performClick()
            compose.onNodeWithTag("settings-back").performClick()
            compose.waitUntil(20_000) { enabled(albumTag) }
        }
        compose.onNodeWithTag(albumTag).performClick()
        if (renameAlbum) selected = renameSelectedAlbumWithUnchangedOriginal(app, exact, selected, album)
        val page = runBlocking { app.services.loadLibraryAlbum(selected, album).pages.single() }
        val pageTag = "original-page-${page.pageId.value}"
        compose.waitUntil(20_000) { enabled(pageTag) }
        fun openPage() {
            compose.onNodeWithTag(pageTag).performClick()
            compose.waitUntil(20_000) { editor.session.value?.preview?.value?.display != null }
            assertEquals(EditorIdentity(album, page.pageId, selected), editor.state.value.identity)
        }
        fun checkOriginal() {
            compose.onNodeWithTag("editor-tool-original").performClick()
            compose.waitUntil(20_000) {
                editor.session.value?.preview?.value?.let { it.view == EditorView.ORIGINAL && !it.previous && it.display != null } == true
            }
            compose.runOnUiThread {
                val original = checkNotNull(editor.session.value?.preview?.value?.display).bitmap
                assertEquals(0xff637b89.toInt(), original.getPixel(2, 1))
            }
        }
        openPage()
        if (reconnectEdit) {
            val pageState = checkNotNull(editor.session.value?.state?.value?.page)
            assertEquals(3L, pageState.recipeRevision)
            assertEquals(2, pageState.recipe.geometry.outputQuarterTurns)
            val result = checkNotNull(editor.session.value?.preview?.value)
            assertEquals(EditorView.RESULT, result.view)
            assertFalse(result.previous)
            val rendered = checkNotNull(result.display)
            assertEquals(3L, rendered.request.recipeRevision)
            assertEquals(pageState.recipe, rendered.request.recipe)
        }
        checkOriginal()
        if (reconnectEdit) {
            compose.onNodeWithTag("editor-tool-rotate").performClick()
            compose.onNodeWithTag("editor-rotate").performScrollTo().performClick()
            assertTrue(checkNotNull(editor.session.value).state.value.dirty)
            compose.onNodeWithTag("editor-apply").assertIsEnabled()
        }
        if (applyEdit) {
            compose.onNodeWithTag("editor-tool-shape").performClick()
            compose.onNodeWithTag("editor-shape-perspective").performScrollTo().performClick()
            val frame = hasAnyAncestor(hasTestTag("atelier-frame-canvas")) and
                hasContentDescription(app.getString(R.string.editor_original_description))
            compose.waitUntil(20_000) { compose.onAllNodes(frame, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            compose.onNode(frame, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("editor-back").performClick()
            compose.onNodeWithTag("editor-discard-exit").performClick()
            compose.waitUntil(15_000) { editor.session.value == null && enabled(pageTag) }
            openPage()
            val live = checkNotNull(editor.session.value)
            assertEquals(2L, live.state.value.page?.recipeRevision)
            compose.onNodeWithTag("editor-tool-rotate").performClick()
            compose.onNodeWithTag("editor-rotate").performScrollTo().performClick()
            compose.onNodeWithTag("editor-apply").assertIsEnabled().performClick() // One save; uncertain delivery does not authorize a second tap.
            compose.waitUntil(45_000) { !live.state.value.saving }
            val accepted = live.state.value
            assertEquals(null, accepted.error)
            assertFalse(accepted.dirty)
            assertEquals(3L, accepted.page?.recipeRevision)
            assertEquals(2, accepted.page?.recipe?.geometry?.outputQuarterTurns)
            selected = selected.copy(number = selected.number + 1)
            assertEquals(EditorIdentity(album, page.pageId, selected), editor.state.value.identity)
            assertEquals(selected, runBlocking { app.services.storageLocation().activation })
            val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
            check(pointer.length() in 1..320)
            val record = File(app.filesDir.canonicalFile, "library-settings-apply-pointer-$folder")
            Files.write(record.toPath(), pointer.readBytes(), CREATE_NEW)
            if (ordinaryApply) {
                val operation = pointer.readLines()[4].also { check(UUID.fromString(it).toString() == it) }
                assertFalse(File(app.filesDir, "catalog-recipe-attempts-v1/$operation").exists())
                assertTrue(File(app.filesDir, "catalog-recipe-acknowledged-v1/$operation/recipe-edit.adopted").isFile)
            }
            compose.onNodeWithTag("editor-back").performClick()
            compose.waitUntil(15_000) { editor.session.value == null && enabled(pageTag) }
            openPage()
            val reopened = checkNotNull(editor.session.value?.state?.value?.page)
            assertEquals(accepted.page, reopened)
            val result = checkNotNull(editor.session.value?.preview?.value)
            assertEquals(EditorView.RESULT, result.view)
            assertFalse(result.previous)
            val rendered = checkNotNull(result.display)
            assertEquals(3L, rendered.request.recipeRevision)
            assertEquals(reopened.recipe, rendered.request.recipe)
            compose.runOnUiThread { assertEquals(0xff637b89.toInt(), rendered.bitmap.getPixel(0, 0)) }
            checkOriginal()
        }
        compose.onNodeWithTag("editor-back").performClick()
        if (reconnectEdit) compose.onNodeWithTag("editor-discard-exit").performClick()
        compose.waitUntil(15_000) { editor.state.value.identity == null && enabled(pageTag) }
        assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        compose.waitUntil(15_000) { enabled("atelier-settings") }
        openStorage()
        compose.waitUntil(15_000) { enabled("library-storage-use-default") }
        compose.onNodeWithTag("library-storage-use-default").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.library_open_folder_confirm, review.picked,
            app.getString(R.string.library_default_location))).assertIsDisplayed()
        compose.onNode(hasTestTag("library-storage-use-default").not() and
            hasText(app.getString(R.string.library_use_default)) and hasClickAction()).performClick()
        compose.waitUntil(20_000) {
            val location = storage.state.value.location
            location?.folderLabel == null && location?.activation?.libraryId == initial.libraryId &&
                location.activation.number == selected.number + 1 && !storage.state.value.busy
        }
        val returned = checkNotNull(storage.state.value.location).activation
        val backup = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryBackupViewModel::class.java].session }
        compose.waitUntil(20_000) {
            backup.state.value.issuedAt == returned && enabled("library-backup-export")
        }
        val reopened = runBlocking { app.services.imports() }
        assertTrue(runBlocking { reopened.store.catalog.list(null, 2) }.isEmpty())
        assertEquals(retained, witness.inventory(app))
        app.contentResolver.releasePersistableUriPermission(exact,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(before, witness.inventory(app))
    }

    private fun renameSelectedAlbumWithUnchangedOriginal(app: PristinePageApplication, tree: Uri,
        issuing: LibraryActivation, album: DocumentId,
    ): LibraryActivation {
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val beforePointer = pointer.readBytes()
        val predecessor = String(beforePointer, Charsets.US_ASCII).lines()[4]
        val root = DocumentsContract.getTreeDocumentId(tree)
        fun names(directory: String): List<String> {
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "$root/$directory")
            return checkNotNull(app.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null)).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }.sorted() }
        }
        val originalName = names("objects").single()
        check(originalName.matches(Regex("[a-f0-9]{64}")))
        val originalUri = DocumentsContract.buildDocumentUriUsingTree(tree, "$root/objects/$originalName")
        val extent = checkNotNull(app.contentResolver.openFileDescriptor(originalUri, "r")).use { Os.fstat(it.fileDescriptor).st_size }
        val original = originalName to extent
        val originalPublication = reconnectPublication(app.contentResolver, tree, predecessor, original)
        assertEquals(originalName, originalPublication.last().third)
        val before = runBlocking { app.services.loadLibraryAlbum(issuing, album) }
        val saveTitle = "atelier-save-title"
        compose.onNodeWithTag("atelier-rename").assertIsEnabled().performClick()
        compose.onNodeWithTag(saveTitle).performClick()
        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag(saveTitle)).fetchSemanticsNodes().isEmpty() }
        assertArrayEquals(beforePointer, pointer.readBytes())
        assertEquals(listOf("$predecessor.complete"), names("generations"))

        val title = "Selected album renamed in Files"
        compose.onNodeWithTag("atelier-rename").performClick()
        compose.onNodeWithTag("atelier-title-field").performTextReplacement(title)
        val attempts = File(app.filesDir, "catalog-recipe-attempts-v1")
        val previousAttempts = attempts.list()?.toSet().orEmpty()
        for (measurement in listOf(1, 3, 1, 3)) {
            LibraryBackupCapacityWitness.refuseMeasurement(tree, measurement).use { capacity ->
                LibraryProviderMutationWitness.start().use { provider ->
                    compose.onNodeWithTag(saveTitle).assertIsEnabled().performClick()
                    compose.waitUntil(30_000) { capacity.measurements() == measurement &&
                        compose.onAllNodes(hasText(app.getString(R.string.atelier_rename_no_space))).fetchSemanticsNodes().size == 1 }
                    assertEquals(listOf(0, 0, 0), provider.counts())
                }
            }
            assertArrayEquals(beforePointer, pointer.readBytes())
            assertEquals(previousAttempts, attempts.list()?.toSet().orEmpty())
            assertEquals(listOf("$predecessor.complete"), names("generations"))
        }
        compose.onNodeWithTag(saveTitle).performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("atelier-album-title") and hasText(title), useUnmergedTree = true)
            .fetchSemanticsNodes().size == 1 }
        val next = issuing.copy(number = issuing.number + 1)
        assertEquals(next, runBlocking { app.services.storageLocation() }.activation)
        val after = runBlocking { app.services.loadLibraryAlbum(next, album) }
        assertEquals(before.pages, after.pages)
        assertEquals(before.document.createdAt, after.document.createdAt)
        assertEquals(before.document.documentRevision + 1, after.document.documentRevision)
        assertEquals(title, after.document.title)
        val operation = pointer.readLines()[4]
        check(UUID.fromString(operation).toString() == operation && operation != predecessor)
        assertEquals(listOf("$predecessor.complete", "$operation.complete").sorted(), names("generations"))
        assertEquals(listOf("$predecessor.sqlite", "$operation.sqlite").sorted(), names("catalogs"))
        assertEquals(listOf(originalName), names("objects"))
        assertEquals(originalPublication, reconnectPublication(app.contentResolver, tree, predecessor, original))
        assertEquals(originalPublication.last(), reconnectPublication(app.contentResolver, tree, operation, original).last())
        assertTrue(File(app.filesDir, "catalog-recipe-acknowledged-v1/$operation/recipe-edit.adopted").isFile)
        return next
    }

    private fun cancelExactFiles(instrumentation: Instrumentation, picker: String, appPackage: String,
        wait: (Long, () -> Boolean) -> Unit = { timeout, condition -> compose.waitUntil(timeout, condition) },
    ): Int {
        val automation = instrumentation.uiAutomation
        fun foreground() = automation.rootInActiveWindow?.packageName?.toString()
        var backSteps = 0
        while (foreground() == picker) {
            check(++backSteps <= 5) { "The Files cancellation did not leave its bounded directory route" }
            val root = checkNotNull(automation.rootInActiveWindow)
            check(root.packageName?.toString() == picker)
            val labels = buildList { root.collectLabels(this) }
            assertTrue("The exact Files window did not accept Back", automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            wait(3_000) {
                val active = automation.rootInActiveWindow
                active != null && (active.packageName?.toString() == appPackage ||
                    (active.packageName?.toString() == picker && buildList { active.collectLabels(this) } != labels))
            }
        }
        assertEquals(appPackage, foreground())
        return backSteps
    }

    private fun settingsFixtureFolder(): String =
        InstrumentationRegistry.getArguments().getString("libraryFixtureFolder")
            ?.takeIf { it.matches(Regex("PristinePage-tree-[0-9a-f]{12}")) }
            ?: error("No exact synthetic folder was staged")

    @Test fun settingsExportsTheSelectedLibraryWithoutChangingItsSourceOrGrants() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val destination = settingsFixtureFolder()
        val source = InstrumentationRegistry.getArguments().getString("librarySelectedBackupSourceFolder")
            ?.takeIf { it != destination && it.matches(Regex("PristinePage-tree-[0-9a-f]{12}")) }
            ?: error("No separate synthetic source was admitted")
        val grants = LibraryIndependentRootGrants
        val baseline = grants.inventory(app)
        assertTrue("The isolated first-use witness must have no retained grants", baseline.isEmpty())
        grants.refuseEffectiveWrite(app, grants.spellings(source) + grants.spellings(destination))
        check((grants.spellings(source) + grants.spellings(destination)).none { it.toString() in baseline })
        val files = app.filesDir.canonicalFile
        val spent = File(files, "library-settings-selected-backup-witness-$destination")
        val evidence = File(files, "library-settings-selected-backup-evidence-$destination")
        check(!spent.exists() && !evidence.exists()) { "Refusing to replay a possibly spent Selected export" }
        fun attempts() = checkNotNull(files.list()).filter { it.startsWith("library-out-") }.toSet()
        val earlierAttempts = attempts()
        val original = runBlocking { app.services.storageLocation() }
        check(original.folderLabel == null && !original.needsReconnect && original.activation.number == 1L)
        assertTrue("Do not overwrite an earlier private backup", earlierAttempts.isEmpty() && !File(files, "library-backup-acknowledged").exists())
        val storage = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        val backup = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryBackupViewModel::class.java].session }
        fun enabled(tag: String) = compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().size == 1

        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        compose.waitUntil(20_000) { enabled("library-storage-folder") }
        selectHintedSettingsFiles(instrumentation, app, storage, original.activation, source, select = true)
        compose.waitUntil(25_000) { storage.state.value.let { !it.busy && (it.review != null || it.error) } }
        assertFalse(storage.state.value.error)
        compose.onNodeWithTag("library-storage-open").performClick()
        compose.waitUntil(25_000) {
            storage.state.value.let { !it.busy && it.location?.activation?.number == original.activation.number + 1 }
        }
        val issuing = checkNotNull(storage.state.value.location).activation
        val sourceGrant = (grants.inventory(app).keys - baseline.keys).single()
        assertTrue(Uri.parse(sourceGrant) in grants.spellings(source))
        val retainedGrants = baseline + (sourceGrant to (true to true))
        assertEquals(retainedGrants, grants.inventory(app))
        val observedRootKey = observeSelectedRoot(app, Uri.parse(sourceGrant))
        val pointer = File(files, "library-settings/active-library")
        val pointerBefore = pointer.readBytes()
        val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
        val overview = runBlocking { app.services.loadLibraryAlbum(issuing, album) }
        assertTrue("The selected source must contain a saved scan", overview.pages.isNotEmpty())
        compose.waitUntil(25_000) { backup.state.value.issuedAt == issuing && enabled("library-backup-export") }
        compose.onNodeWithTag("library-backup-export").performScrollTo().performClick()
        val sourceLabel = checkNotNull(storage.state.value.location?.folderLabel)
        compose.onNodeWithText(app.getString(R.string.library_backup_selected_confirmation, sourceLabel)).assertIsDisplayed()
        assertEquals(earlierAttempts, attempts())
        Files.write(spent.toPath(), pointerBefore, CREATE_NEW)
        val mutations = LibraryProviderMutationWitness.start().use { witness ->
            selectHintedSettingsBackupDestination(instrumentation, app, backup, issuing, destination)
            compose.waitUntil(60_000) { backup.state.value.let { !it.busy && (it.completed != null || it.notice != null) } }
            witness.counts().also { counts -> assertTrue("The real writer must create, move, and open for writing", counts.all { it > 0 }) }
        }
        val completed = checkNotNull(backup.state.value.completed) { "The Selected backup was not acknowledged by the live writer" }
        assertEquals(setOf("library-out-${completed.operationId}"), attempts() - earlierAttempts)
        assertEquals(retainedGrants, grants.inventory(app))
        assertArrayEquals(pointerBefore, pointer.readBytes())
        assertEquals(issuing, runBlocking { app.services.storageLocation().activation })
        assertEquals(overview, runBlocking { app.services.loadLibraryAlbum(issuing, album) })
        val attempt = File(files, "library-out-${completed.operationId}")
        val intent = File(attempt, "export.intent").readLines()
        val terminal = File(attempt, "export.complete").readLines()
        val binding = pointerBefore.toString(Charsets.US_ASCII).lines()
        assertEquals("pristinepage-selected-library-export-intent-v1", intent[0])
        assertEquals(listOf(completed.operationId, issuing.libraryId, issuing.number.toString()), intent.subList(1, 4))
        assertEquals(binding.subList(3, 6), intent.subList(18, 21))
        assertEquals(observedRootKey, intent[21])
        assertEquals(observedRootKey, observeSelectedRoot(app, Uri.parse(sourceGrant)))
        assertEquals(listOf("pristinepage-selected-library-export-complete-v1", completed.operationId,
            sha256(File(attempt, "export.intent").readBytes())), terminal)
        Files.write(evidence.toPath(), (listOf(source, destination, completed.operationId, completed.libraryId,
            completed.generationId, completed.folderName, sha256(pointerBefore)) + mutations.map(Int::toString) + observedRootKey)
            .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII), CREATE_NEW)
        // The host must independently verify the entire source and closed child inventories and exact catalog projection.
    }

    /** Independently observe the source key through the actual grant, without asking the production writer for its key. */
    private fun observeSelectedRoot(app: Context, tree: Uri): String {
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return checkNotNull(app.contentResolver.openFileDescriptor(document, "r")).use { held ->
            val stat = Os.fstat(held.fileDescriptor)
            check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_nlink > 0 && stat.st_dev >= 0 && stat.st_ino > 0)
            val buffer = ByteArray(1025)
            val size = File("/proc/self/fdinfo/${held.fd}").inputStream().use { input ->
                var count = 0
                while (count < buffer.size) {
                    val read = input.read(buffer, count, buffer.size - count)
                    if (read < 0) break
                    check(read > 0)
                    count += read
                }
                count
            }
            check(size in 1..1024 && buffer[size - 1] == '\n'.code.toByte())
            val mount = String(buffer, 0, size, Charsets.US_ASCII).lineSequence().single { it.startsWith("mnt_id:") }
                .substringAfter(':').trim().toLong().also { check(it > 0) }
            val exact = "pristinepage-selected-root-v1\n$tree\nObservation(mount=$mount, identity=Identity(device=${stat.st_dev}, inode=${stat.st_ino}))"
            sha256(exact.toByteArray(Charsets.UTF_8))
        }
    }

    @Test fun settingsAcknowledgesTheRetainedSelectedBackupWithoutProviderAccess() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val arguments = InstrumentationRegistry.getArguments()
        val destination = settingsFixtureFolder()
        val operation = arguments.getString("librarySelectedBackupOperation")?.takeIf { UUID.fromString(it).toString() == it }
            ?: error("No exact retained Selected backup was admitted")
        val expectedIntent = arguments.getString("librarySelectedBackupIntent")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
            ?: error("No exact retained Selected intent was admitted")
        val files = app.filesDir.canonicalFile
        val activePointer = File(files, "library-settings/active-library")
        val pointerBefore = activePointer.readBytes()
        val witness = File(files, "library-settings-selected-backup-evidence-$destination")
        require(witness.length() in 1..1024)
        val recorded = witness.readLines()
        require(recorded.size == 11 && recorded[1] == destination && recorded[2] == operation && recorded[6] == sha256(pointerBefore))
        val grantInventory = LibraryIndependentRootGrants.inventory(app)
        LibraryIndependentRootGrants.refuseEffectiveWrite(app, LibraryIndependentRootGrants.spellings(destination))
        val issuing = checkNotNull(app.services.recordedBackupActivation())
        val name = "library-out-$operation"
        val live = File(files, name)
        val archived = File(files, "library-backup-acknowledged/$name")
        fun attempts() = checkNotNull(files.list()).filter { it.startsWith("library-out-") }.toSet()
        val previous = attempts()
        val stage = File(live, "catalog.sqlite")
        val owner = File(live, "export.catalog.owner")
        val oldNames = checkNotNull(live.list()).toSet()
        check(name in previous && !archived.exists() && "export.ack" !in oldNames &&
            stage.isFile && owner.isFile && Files.isSameFile(stage.toPath(), owner.toPath()))
        val intent = File(live, "export.intent").readBytes()
        val completion = File(live, "export.complete").readBytes()
        assertEquals(expectedIntent, sha256(intent))
        assertEquals(listOf("pristinepage-selected-library-export-intent-v1", operation, issuing.libraryId, issuing.number.toString()),
            intent.toString(Charsets.US_ASCII).lineSequence().take(4).toList())
        val holder = ViewModelStore()
        try {
            val session = withContext(Dispatchers.Main) {
                // Use the production Settings state and port with no Activity or picker, isolating
                // readback from ordinary startup's legitimate provider-backed Home work.
                val factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = LibraryBackupViewModel(app.services) as T
                }
                ViewModelProvider(holder, factory)[LibraryBackupViewModel::class.java].session.also { it.show(issuing) }
            }
            val retained = withTimeout(12_000) {
                session.state.first { !it.busy && (it.history != null || it.historyUnavailable) }
            }
            val confirmed = checkNotNull(retained.history).receipts.single { it.receipt.operationId == operation }
            assertTrue(confirmed is LibraryFolderExportState.Completed)
            assertEquals(recorded.subList(3, 6), listOf(confirmed.receipt.libraryId, confirmed.receipt.generationId, confirmed.receipt.folderName))
            assertEquals(null, retained.picker)
            withContext(Dispatchers.Main) { session.acknowledge(confirmed) }
            val after = withTimeout(15_000) { session.state.first { !it.busy } }
            assertTrue(after.canReview)
            assertEquals(null, after.notice)
            assertEquals(null, after.picker)
            assertTrue(checkNotNull(after.history).receipts.none { it.receipt.operationId == operation })
            assertFalse(live.exists())
            assertEquals(previous - name, attempts())
            assertEquals(oldNames - setOf("catalog.sqlite", "export.catalog.owner") + "export.ack", checkNotNull(archived.list()).toSet())
            assertArrayEquals(intent, File(archived, "export.intent").readBytes())
            assertArrayEquals(completion, File(archived, "export.complete").readBytes())
            assertEquals("pristinepage-selected-library-export-acknowledged-v1\n$operation\n$expectedIntent\n",
                File(archived, "export.ack").readText(Charsets.US_ASCII))
            assertEquals(confirmed.receipt, (app.services.inspectConfirmedLibraryBackup(LibraryBackupConfirmation.Ticket(operation, issuing))
                as LibraryFolderExportState.Acknowledged).receipt)
            assertArrayEquals(pointerBefore, activePointer.readBytes())
            assertEquals(grantInventory, LibraryIndependentRootGrants.inventory(app))
            LibraryIndependentRootGrants.refuseEffectiveWrite(app, LibraryIndependentRootGrants.spellings(destination))
        } finally { withContext(Dispatchers.Main) { holder.clear() } }
    }

    private fun selectHintedSettingsBackupDestination(instrumentation: Instrumentation, app: Context,
        backup: LibraryBackupSession, issuing: LibraryActivation, destination: String,
        ui: AndroidComposeTestRule<*, out ComponentActivity> = compose,
    ) {
        val expected = LibraryFolderPickerContract(writable = true).createIntent(app, Unit)
        val component = checkNotNull(expected.component)
        val initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/$destination")
        val launches = AtomicInteger()
        val invalid = AtomicBoolean()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT_TREE) return null
                if (launches.incrementAndGet() != 1 || intent.component != component || intent.flags != expected.flags ||
                    !intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false) || intent.data != null ||
                    intent.hasExtra(DocumentsContract.EXTRA_INITIAL_URI)
                ) invalid.set(true)
                else intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                return null
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            ui.onNodeWithTag("library-backup-choose-folder").performClick()
            ui.waitUntil(12_000) { invalid.get() || backup.state.value.notice != null ||
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == component.packageName }
            assertFalse(invalid.get())
            assertEquals(1, launches.get())
            assertEquals(issuing, checkNotNull(backup.state.value.picker).ticket.issuedAt)
            selectSettingsDestination(instrumentation, component.packageName, destination, navigateFromRoot = false,
                expectedChildren = emptySet(), allowExactWindowTitle = true)
            assertFalse(invalid.get())
            assertEquals(1, launches.get())
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun settingsPublishesOneBackupOfTheSyntheticDefaultLibrary() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val fixture = args.getString("librarySettingsFixture")
        check(fixture == "fresh" || fixture == "retained") { "The witness requires an admitted synthetic guest" }
        val folder = settingsFixtureFolder()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        fun grants() = app.contentResolver.persistedUriPermissions.associate { it.uri.toString() to (it.isReadPermission to it.isWritePermission) }
        val before = grants()
        assertTrue("The synthetic app may not hold any persisted picker grant", before.isEmpty())
        val graph = runBlocking { app.services.imports() }
        assertEquals(1L, graph.activation.number)
        val privateRoot = app.filesDir.canonicalFile
        val evidence = File(privateRoot, "library-settings-native-witness")
        val spent = File(privateRoot, "library-settings-witness-spent-v2")
        val provedNavigationOnly = args.getString("librarySettingsPriorNavigationOnly") == "1"
        val privateLeaves = checkNotNull(privateRoot.list()).toSet()
        check(evidence.name !in privateLeaves && spent.name !in privateLeaves && "library-backup-acknowledged" !in privateLeaves &&
            ("library-settings-witness-spent" in privateLeaves) == provedNavigationOnly && (!provedNavigationOnly || fixture == "retained") &&
            privateLeaves.none { it.startsWith("library-out-") }) { "Refusing to repeat a possible prior backup" }
        val historyBefore = runBlocking { app.services.discoverDefaultBackups(graph.activation) }
        check(historyBefore.receipts.isEmpty() && historyBefore.unresolvedCount == 0)
        val pointer = File(app.filesDir.canonicalFile, "library-settings/active-library")
        val pointerBefore = pointer.readBytes()
        val png = LibraryDefaultFolderExportProbe.originalPng()
        val seededRecipes = if (fixture == "fresh") {
            assertTrue("Refuse an existing default album before any synthetic ingest", runBlocking { graph.store.catalog.list(null, 1).isEmpty() })
            val file = File(app.cacheDir, "editor-journey-fixtures/${UUID.randomUUID()}.png")
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
            check(file.createNewFile())
            file.writeBytes(png)
            val authority = "${app.packageName}.editor-fixtures"
            runBlocking {
                val album = graph.store.documents.createDocument("Synthetic Settings backup")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val committed = graph.photoImports.importProviderReferences(listOf("content://$authority/${file.nameWithoutExtension}"), batch.parentId)
                    .single() as IngestResult.Committed
                val edit = graph.store.editablePages.load(album, committed.pageId)
                val changed = edit.recipe.copy(geometry = (edit.recipe.geometry as GeometryRecipe.None).copy(outputQuarterTurns = 1))
                val saved = graph.store.documents.saveRecipe(committed.pageId, 1, changed) as SaveRecipeResult.Saved
                assertEquals(2L, saved.recipeRevision)
                assertEquals(3L, saved.documentRevision)
                listOf(sha256(RecipeCodec.encode(edit.recipe)), sha256(RecipeCodec.encode(changed)))
            }
        } else null
        val (page, source) = runBlocking {
            val album = graph.store.catalog.list(null, 2).single()
            check(album.title == "Synthetic Settings backup" && album.documentRevision == 3L && !album.hasPendingImport)
            val item = graph.store.catalog.load(album.documentId).pages.single()
            check(item.ordinal == 0 && item.recipeRevision == 2L)
            val saved = graph.store.editablePages.load(album.documentId, item.pageId)
            saved to graph.store.committedSources.load(saved.sourceId)
        }
        assertEquals(sha256(png), source.sourceByteHash)
        assertArrayEquals(png, source.file.readBytes())
        val geometry = page.recipe.geometry as GeometryRecipe.None
        assertEquals(1, geometry.outputQuarterTurns)
        compose.waitUntil(20_000) {
            runBlocking { graph.store.savedOcr.readStatus(page.documentId, page.pageId, 2)?.phase } == SavedOcrWork.PagePhase.READY
        }
        val ocr = settingsFixtureOcr(app, page.pageId.value)
        assertEquals(source.inspection.sourcePixelHash, ocr.pixelHash)
        val revisions = seededRecipes ?: listOf(
            sha256(RecipeCodec.encode(page.recipe.copy(geometry = geometry.copy(outputQuarterTurns = 0)))),
            sha256(RecipeCodec.encode(page.recipe)),
        )
        val stateBefore = settingsFixtureInventory(app, page.documentId.value, page.pageId.value, page.sourceId.value, revisions)
        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("library-backup-export") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("library-backup-export").performClick()
        val picker = checkNotNull(LibraryFolderPickerContract(writable = true).createIntent(app, Unit).component).packageName
        check(spent.createNewFile()) { "The synthetic witness already spent its one confirmation" }
        compose.onNodeWithTag("library-backup-choose-folder").performClick()
        // Let Compose schedule the chooser effect before switching to standalone system-window navigation.
        compose.waitUntil(12_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == picker }
        selectSettingsDestination(instrumentation, picker, folder)
        compose.waitUntil(40_000) {
            compose.onAllNodes(hasTestTag("library-backup-completed")).fetchSemanticsNodes().size == 1
        }
        val history = runBlocking { app.services.discoverDefaultBackups(graph.activation) }
        assertEquals(0, history.unresolvedCount)
        val receipt = (history.receipts.single() as LibraryFolderExportState.Completed).receipt
        assertEquals(before, grants())
        assertArrayEquals(pointerBefore, pointer.readBytes())
        assertArrayEquals(png, runBlocking { graph.store.committedSources.load(page.sourceId).file.readBytes() })
        assertEquals(stateBefore, settingsFixtureInventory(app, page.documentId.value, page.pageId.value, page.sourceId.value, revisions))
        assertEquals(ocr, settingsFixtureOcr(app, page.pageId.value))
        check(evidence.createNewFile())
        evidence.writeText(listOf(page.documentId.value, page.pageId.value, page.sourceId.value, source.inspection.sourcePixelHash,
            revisions[0], revisions[1], receipt.libraryId, receipt.generationId, receipt.folderName, ocr.engine, ocr.version,
            ocr.layout, ocr.producer, ocr.intentHash, ocr.textHash).joinToString("\n", postfix = "\n"))
    }

    /** Never report the recognized text, even for a synthetic scan. The closed backup must match its exact accepted producer and bytes. */
    private data class SettingsFixtureOcr(val pixelHash: String, val engine: String, val version: Int, val layout: String,
        val producer: String, val intentHash: String, val textHash: String)

    private fun settingsFixtureOcr(context: Context, page: String): SettingsFixtureOcr =
        SQLiteDatabase.openDatabase(context.getDatabasePath("pristinepage.db").path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
            db.rawQuery("""
                SELECT r.pageId,r.recipeRevision,r.sourcePixelSha256,r.engineId,r.engineVersion,r.layout,
                       w.resultJobId,j.canonicalInputSha256,w.projectionVersion,j.state,
                       CASE WHEN length(CAST(coalesce(r.verbatimText,r.indexedText) AS BLOB))<=4096
                            THEN CAST(coalesce(r.verbatimText,r.indexedText) AS BLOB) END
                  FROM OcrResult r LEFT JOIN OcrPageWork w ON w.pageId=r.pageId
                  LEFT JOIN Job j ON j.jobId=w.resultJobId LIMIT 2
            """.trimIndent(), null).use { c ->
                check(c.moveToFirst() && c.getString(0) == page && c.getLong(1) == 2L && c.getLong(8) == 1L &&
                    c.getString(9) == "SUCCEEDED" && !c.isNull(10)) { "The sole fixture OCR result must belong to the accepted revision" }
                SettingsFixtureOcr(c.getString(2), c.getString(3), c.getInt(4), c.getString(5),
                    c.getString(6), c.getString(7), sha256(c.getBlob(10))).also { check(!c.moveToNext()) }
            }
        }

    /** The visible catalog omits removed pages. Before granting a test write, independently inspect the whole synthetic saved inventory. */
    private fun settingsFixtureInventory(context: Context, document: String, page: String, source: String, revisions: List<String>): List<String?> =
        SQLiteDatabase.openDatabase(context.getDatabasePath("pristinepage.db").path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
            val expectedCounts = mapOf("Document" to 1, "Page" to 1, "Source" to 1, "SourceBlob" to 1, "LibraryScanName" to 1,
                "RecipeRevision" to 2, "UndoEntry" to 1, "Mask" to 0, "RecipeMask" to 0, "AtelierDraft" to 0)
            fun row(sql: String, args: Array<String>): List<String?> = db.rawQuery(sql, args).use { c ->
                check(c.moveToFirst())
                List(c.columnCount) { c.getString(it) }.also { check(!c.moveToNext()) }
            }
            for ((table, count) in expectedCounts) {
                assertEquals("Unexpected retained $table inventory", listOf(count.toString()),
                    row("SELECT COUNT(*) FROM (SELECT 1 FROM `$table` LIMIT ${count + 1})", emptyArray()))
            }
            val membership = row("""
                SELECT d.title,d.documentRevision,d.lifecycle,p.state,p.ordinal,p.currentRecipeRevision,n.filename,b.byteSha256,
                       b.byteCount,s.pixelSha256
                  FROM Document d JOIN Page p ON p.documentId=d.documentId JOIN Source s ON s.sourceId=p.sourceId
                  JOIN SourceBlob b ON b.sourceBlobId=s.sourceBlobId JOIN LibraryScanName n ON n.pageId=p.pageId AND n.documentId=d.documentId
                 WHERE d.documentId=? AND p.pageId=? AND s.sourceId=? LIMIT 2
            """.trimIndent(), arrayOf(document, page, source))
            assertEquals(listOf("Synthetic Settings backup", "3", "ACTIVE", "ACTIVE", "0", "2", "Scan $page.png",
                sha256(LibraryDefaultFolderExportProbe.originalPng()), "81"), membership.take(9))
            val history = db.rawQuery("""
                SELECT recipeRevision,parentRevision,CASE WHEN length(canonicalRecipe)<=524288 THEN canonicalRecipe END
                  FROM RecipeRevision WHERE pageId=? AND sourceId=? ORDER BY recipeRevision LIMIT 3
            """.trimIndent(), arrayOf(page, source)).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        check(!c.isNull(2))
                        add(listOf(c.getString(0), c.getString(1), sha256(c.getBlob(2))))
                    }
                }
            }
            assertEquals(listOf(listOf("1", null, revisions[0]), listOf("2", "1", revisions[1])), history)
            val undo = row("""
                SELECT action,appliedDocumentRevision,state,expiresAt,
                       CASE WHEN length(beforeState)<=524288 THEN hex(beforeState) END,
                       CASE WHEN length(afterState)<=524288 THEN hex(afterState) END
                  FROM UndoEntry WHERE documentId=? LIMIT 2
            """.trimIndent(), arrayOf(document))
            assertEquals(listOf("RECIPE_EDIT", "3", "AVAILABLE"), undo.take(3))
            check(undo.drop(3).none { it.isNullOrEmpty() })
            membership + history.flatten() + undo
        }

    private fun selectSettingsDestination(instrumentation: Instrumentation, picker: String, folder: String,
        selectFolder: Boolean = true, navigateFromRoot: Boolean = true,
        expectedChildren: Set<String> = setOf("catalogs", "generations", "objects"), allowExactWindowTitle: Boolean = false,
        touchNavigation: Boolean = false, restorePreviouslyHidden: Boolean = false, receivedResult: (() -> Boolean)? = null,
    ) {
        val affirmative = setOf("SELECT", "Select", "SÉLECTIONNER", "Sélectionner", "Use this folder", "USE THIS FOLDER", "Choose this folder")
        fun containsUnder(root: AccessibilityNodeInfo, text: String, within: String) =
            root.findByTextInFixture(text).any { node ->
                node.isVisibleToUser && node.packageName?.toString() == picker &&
                    generateSequence(node) { it.parent }.any { it.viewIdResourceName?.substringAfterLast('/') == within }
            }
        fun atTarget(root: AccessibilityNodeInfo): Boolean {
            // The direct API 28 route can expose only the current folder in its header. Allow that form only for a nonce-bound test name, not a matching row in the directory listing.
            val syntheticTitle = allowExactWindowTitle && root.findByTextInFixture(folder).any { node ->
                node.isVisibleToUser && node.packageName?.toString() == picker && node.viewIdResourceName == "android:id/title" &&
                    generateSequence(node) { it.parent }.none { it.viewIdResourceName?.substringAfterLast('/') == "dir_list" }
            }
            return (containsUnder(root, folder, "dropdown_breadcrumb") || syntheticTitle) &&
                expectedChildren.all { containsUnder(root, it, "dir_list") }
        }
        fun unique(root: AccessibilityNodeInfo, labels: Set<String>, parentId: String? = null): AccessibilityNodeInfo? {
            val matches = linkedSetOf<AccessibilityNodeInfo>()
            val pending = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var visits = 0
            while (pending.isNotEmpty()) {
                check(++visits <= 1_000)
                val label = pending.removeFirst()
                repeat(label.childCount) { index -> label.getChild(index)?.let(pending::addLast) }
                if (!label.isEnabled || !label.isVisibleToUser || label.packageName?.toString() != picker ||
                    (label.text?.toString() !in labels && label.contentDescription?.toString() !in labels)) continue
                if (parentId != null && generateSequence(label) { it.parent }
                        .none { it.viewIdResourceName?.substringAfterLast('/') == parentId }) continue
                val action = if (parentId == "dir_list") {
                    if (label.viewIdResourceName != "android:id/title") continue
                    generateSequence(label) { it.parent }.firstOrNull {
                        it.isFocusable && it.parent?.viewIdResourceName?.substringAfterLast('/') == parentId
                    }
                } else generateSequence(label) { it.parent }.firstOrNull { it.isClickable }
                action?.takeIf { it.isEnabled && it.isVisibleToUser && it.packageName?.toString() == picker }?.let(matches::add)
            }
            check(matches.size <= 1) { "The synthetic Settings destination did not expose a unique Files control" }
            return matches.singleOrNull()
        }
        fun select(step: String, labels: Set<String>, parent: String? = null, guard: (AccessibilityNodeInfo) -> Boolean = { true }) {
            var confirmed: AccessibilityNodeInfo? = null
            await(instrumentation, picker, step) { root ->
                if (!guard(root)) return@await false
                val first = unique(root, labels, parent) ?: return@await false
                val current = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
                if (current.packageName?.toString() != picker || current.windowId != root.windowId || !guard(current)) return@await false
                val control = unique(current, labels, parent) ?: return@await false
                val expectedBounds = Rect().also(first::getBoundsInScreen)
                if (expectedBounds.isEmpty || !control.refresh() || !control.isEnabled || !control.isVisibleToUser) return@await false
                if (Rect().also(control::getBoundsInScreen) != expectedBounds || unique(current, labels, parent) != control) return@await false
                confirmed = control
                true
            }
            val control = checkNotNull(confirmed)
            // A semantic acknowledgment did not establish navigation on this picker. Exercise real user touches while keeping the same live identity and geometry checks.
            if (touchNavigation) tap(instrumentation, control)
            else if (control.isClickable) check(control.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Files did not acknowledge $step" }
            else {
                check(parent == "dir_list")
                tap(instrumentation, control)
            }
        }
        fun finishExactRoute() {
            if (!selectFolder) {
                await(instrumentation, picker, "exact destination before cancellation", ::atTarget)
                // Back from nested directories can pop one level; callers verify cancellation of the entire chooser.
                return
            }
            select("exact synthetic destination", affirmative, guard = ::atTarget)
            // API 28 direct return was qualified separately. Do not authorize a second, unverified prompt.
            val appPackage = instrumentation.targetContext.packageName
            val deadline = SystemClock.uptimeMillis() + 12_000
            while (SystemClock.uptimeMillis() < deadline) {
                // When the caller owns the registry, its actual result is decisive; an app window alone is not.
                if (receivedResult?.invoke() == true) return
                val root = instrumentation.uiAutomation.rootInActiveWindow
                if (receivedResult == null && root?.packageName?.toString() == appPackage) return
                if (root?.packageName?.toString() == picker &&
                    unique(root, setOf("Allow", "ALLOW", "Autoriser", "AUTORISER")) != null) error("Unqualified additional Files confirmation")
                SystemClock.sleep(125)
            }
            error(if (receivedResult == null) "Files did not return after the one exact selection"
                  else "Files did not deliver its registered result after the one exact touch")
        }
        if (!navigateFromRoot) return finishExactRoute()
        val drawer = setOf("Show roots", "Afficher les répertoires racines")
        val options = setOf("More options", "Plus d'options", "Plus d’options")
        val showStorage = setOf("Show internal storage", "Aff. mémoire stockage interne")
        val hideStorage = setOf("Hide internal storage", "Masquer mém. stock. int.")
        val automation = instrumentation.uiAutomation
        fun hasVisibilityChoice(root: AccessibilityNodeInfo) =
            (unique(root, showStorage) != null) xor (unique(root, hideStorage) != null)
        fun preferenceMenu(step: String): AccessibilityNodeInfo {
            val open = automation.rootInActiveWindow
            if (open?.packageName?.toString() == picker && hasVisibilityChoice(open)) return open
            select("Files options for $step", options)
            return await(instrumentation, picker, step, ::hasVisibilityChoice)
        }
        fun isFilesToolbar(root: AccessibilityNodeInfo) =
            !hasVisibilityChoice(root) && unique(root, options) != null && unique(root, drawer) != null
        fun dismissPreferenceMenu() {
            if (touchNavigation) {
                val live = await(instrumentation, picker, "current Files overflow or toolbar") {
                    hasVisibilityChoice(it) || isFilesToolbar(it)
                }
                if (isFilesToolbar(live)) return
                val down = SystemClock.uptimeMillis()
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    val key = KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0)
                    key.source = InputDevice.SOURCE_KEYBOARD
                    check(automation.injectInputEvent(key, true))
                }
            } else check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            if (touchNavigation) await(instrumentation, picker, "Files toolbar after menu dismissal", ::isFilesToolbar)
        }
        fun reconcilePreferenceToggle(shown: Set<String>) {
            if (!touchNavigation) return
            val settled = await(instrumentation, picker, "Files toolbar or updated overflow menu") {
                isFilesToolbar(it) || unique(it, shown) != null
            }
            // A changed menu item proves the toggle took effect. Close that positively observed popup, never issue a second toggle.
            if (!isFilesToolbar(settled)) dismissPreferenceMenu()
        }
        // Inspect the real platform menu once; the primary-storage root is hidden by default on the fresh API 28 guest.
        val menu = preferenceMenu("initial internal storage preference")
        val wasHidden = unique(menu, showStorage) != null
        var changed = false
        var navigationFailure: Throwable? = null
        try {
            if (wasHidden) {
                changed = true // Reconcile even if the touch is accepted but its effect is not delivered cleanly.
                select("show internal storage", showStorage)
                reconcilePreferenceToggle(hideStorage)
            } else dismissPreferenceMenu()
            select("root drawer", drawer)
            select("primary storage", setOf(Build.MODEL, "Internal storage", "Stockage interne", "Stockage interne partagé"), "roots_list")
            select("Documents", setOf("Documents"), "dir_list")
            if (touchNavigation) await(instrumentation, picker, "Documents breadcrumb") {
                containsUnder(it, "Documents", "dropdown_breadcrumb")
            }
            select("synthetic folder", setOf(folder), "dir_list") { containsUnder(it, "Documents", "dropdown_breadcrumb") }
            await(instrumentation, picker, "exact destination before restoring Files preference", ::atTarget)
        } catch (failure: Throwable) {
            navigationFailure = failure
            throw failure
        } finally {
            if (changed || restorePreviouslyHidden) {
                try {
                    val visible = preferenceMenu("restore internal storage preference")
                    if (unique(visible, hideStorage) != null) {
                        select("restore hidden internal storage", hideStorage)
                        reconcilePreferenceToggle(showStorage)
                    }
                    await(instrumentation, picker, "settled Files restoration menu or toolbar") {
                        unique(it, showStorage) != null || (!hasVisibilityChoice(it) && unique(it, options) != null)
                    }
                    val restored = preferenceMenu("verify restored internal storage preference")
                    check(unique(restored, showStorage) != null) { "Files did not restore the hidden internal storage preference" }
                    dismissPreferenceMenu()
                } catch (restorationFailure: Throwable) {
                    val original = navigationFailure
                    if (original == null) throw restorationFailure
                    original.addSuppressed(restorationFailure)
                }
            }
        }
        // Android 9 can move back to Documents when its hidden-root preference changes. This is a new
        // navigation action on the positively observed parent, never another folder confirmation.
        val settled = await(instrumentation, picker, "settled exact fixture or its Documents parent") {
            atTarget(it) || (containsUnder(it, "Documents", "dropdown_breadcrumb") && unique(it, setOf(folder), "dir_list") != null)
        }
        if (!atTarget(settled)) {
            select("synthetic folder after Files preference restoration", setOf(folder), "dir_list") {
                containsUnder(it, "Documents", "dropdown_breadcrumb")
            }
        }
        finishExactRoute()
    }

    private fun AccessibilityNodeInfo.findByTextInFixture(text: String): List<AccessibilityNodeInfo> =
        findAccessibilityNodeInfosByText(text).filter { it.text?.toString() == text || it.contentDescription?.toString() == text }

    @Test fun defaultAppGraphUsesItsDurableActivationBeforeAndAfterActivityRecreation() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PristinePageApplication
        val initial = runBlocking { app.services.imports().activation }
        assertEquals(1L, initial.number)
        assertEquals(initial, runBlocking { AndroidLibraryStartup(app).requireDefaultActivation() })
        compose.activityRule.scenario.recreate()
        val reopened = runBlocking { app.services.imports().activation }
        assertEquals(initial, reopened)
        assertEquals(initial, runBlocking { AndroidLibraryStartup(app).requireDefaultActivation() })
    }

    @Test fun exactFilesTreeExposesSyncableDirectoryDescriptors() = verifyJourney { resolver, tree, _, _, _ ->
        LibraryProviderDirectoryProbe.verify(resolver, tree)
    }

    @Test fun persistsExactFilesReadForColdAncestry() = verifyJourney(holdReadForColdAncestry = true)

    @Test fun persistsIndependentFilesRootsAndAnchor() {
        withIndependentFilesSelections(chooseAnchor = true) { app, folder, selected, before ->
            LibraryIndependentRootGrants.save(app, folder, selected, before)
        }
    }

    @Test fun separatesIndependentlySelectedRootsWithoutAParentGrant() {
        withIndependentFilesSelections(chooseAnchor = false) { app, folder, selected, before ->
            val witness = LibraryIndependentRootGrants
            fun requireNoParentAccess() {
                check(witness.inventory(app) == before + selected.associate { it.toString() to (true to false) }) {
                    "The persisted grant inventory changed unexpectedly"
                }
                witness.refuseParentAccess(app, folder)
            }
            requireNoParentAccess()
            val scratch = File(app.filesDir.canonicalFile, "tree-read-${UUID.randomUUID()}").apply { check(mkdir()) }
            val catalogs = runBlocking {
                LibraryDescriptorAncestryWitness.verifyPairWithSharedOwner(app, scratch, selected[0], selected[1], ::requireNoParentAccess)
            }
            assertEquals(selected, catalogs.map { it.tree })
            for (catalog in catalogs) {
                assertEquals("9e940d7b-76c7-45ea-b5e4-0ad86f26ea13", catalog.libraryId)
                assertEquals("25c49d9b-02d8-418f-b982-154980d89cfb", catalog.generationId)
                assertEquals(1, catalog.albums)
                assertEquals(1, catalog.scans)
            }
            val preview = runBlocking {
                LibraryDescriptorAncestryWitness.estimateMerge(app, scratch, catalogs[0], catalogs[1], ::requireNoParentAccess)
            }
            assertEquals(1, preview.albums)
            assertEquals(listOf("Synthetic.png"), preview.names)
            assertEquals(1, preview.matchedOriginals)
            assertEquals(0L, preview.missingBytes)
            assertTrue(preview.closedCatalogBytes > 0)
            assertTrue(preview.requiredDestinationBytes >= preview.closedCatalogBytes)
            assertEquals(4, preview.retainedRevisions)
            assertEquals(emptyList<String>(), scratch.list()?.toList())

            val canceled = assertThrows(CancellationException::class.java) {
                runBlocking {
                    val caller = checkNotNull(coroutineContext[Job])
                    LibraryDescriptorAncestryWitness.estimateMerge(app, scratch, catalogs[0], catalogs[1]) {
                        requireNoParentAccess()
                        val stageClosed = scratch.listFiles().orEmpty().any { File(it, "candidate.sqlite").isFile }
                        if (stageClosed) caller.cancel(CancellationException("Cancel the closed synthetic candidate"))
                    }
                }
            }
            assertEquals("Cancel the closed synthetic candidate", canceled.message)
            assertEquals(emptyList<String>(), scratch.list()?.toList())
            requireNoParentAccess()
        }
    }

    @Test fun selectedFilesMergeAppendsOnlyTheMissingOriginalAndKeepsItsPredecessor() {
        val args = InstrumentationRegistry.getArguments()
        val witness = LibraryDescriptorAncestryWitness
        val operation = UUID.fromString(requireNotNull(args.getString("librarySelectedAppendOperation"))).toString()
        val expectedMissing = requireNotNull(args.getString("librarySelectedAppendBytes")).toLong()
        check(expectedMissing in 70_000..71_000)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true) { app, folder, selected, before ->
            fun requireAuthority() {
                val expected = before + mapOf(selected[0].toString() to (true to true), selected[1].toString() to (true to false))
                assertEquals(expected, LibraryIndependentRootGrants.inventory(app))
                LibraryIndependentRootGrants.refuseParentAccess(app, folder)
            }
            val scratch = File(app.filesDir.canonicalFile, "tree-read-${UUID.randomUUID()}").apply { check(mkdir()) }
            runBlocking {
                assertEquals(null, witness.completedMerge(app, operation))
                val inputs = witness.verifyPairWithSharedOwner(app, scratch, selected[0], selected[1], ::requireAuthority)
                assertEquals(selected, inputs.map { it.tree })
                assertTrue(inputs.all { it.albums == 1 && it.scans == 1 })
                val plan = witness.estimateMerge(app, scratch, inputs[0], inputs[1], ::requireAuthority)
                assertEquals(listOf("Synthetic.png", "Additional synthetic.png"), plan.names)
                assertEquals(0, plan.matchedOriginals)
                assertEquals(expectedMissing, plan.missingBytes)
                assertEquals(operation, witness.publishMerge(app, scratch, operation, inputs[0], inputs[1], ::requireAuthority))
                val reopened = witness.verifyPairWithSharedOwner(app, scratch, selected[0], selected[1], ::requireAuthority)
                assertEquals(operation, reopened[0].generationId)
                assertEquals(1, reopened[0].albums)
                assertEquals(2, reopened[0].scans)
                assertEquals(inputs[1].generationId, reopened[1].generationId)
                assertEquals(1, reopened[1].scans)
            }
            requireAuthority()
        }
        // Construct a new private reader only after the Files fixture grants are restored.
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        runBlocking { assertEquals(operation, witness.completedMerge(app, operation)) }
    }

    @Test fun selectedFilesMergeCanAppendTwiceWithoutReusingAnOlderStage() {
        val args = InstrumentationRegistry.getArguments()
        val first = UUID.fromString(requireNotNull(args.getString("librarySelectedAppendOperation"))).toString()
        val second = UUID.fromString(requireNotNull(args.getString("librarySelectedRepeatOperation"))).toString()
        val expectedMissing = requireNotNull(args.getString("librarySelectedAppendBytes")).toLong()
        check(first != second && expectedMissing in 70_000..71_000)
        val witness = LibraryDescriptorAncestryWitness
        lateinit var isolated: Context
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true) { app, folder, selected, before ->
            fun requireAuthority() {
                val expected = before + mapOf(selected[0].toString() to (true to true), selected[1].toString() to (true to false))
                assertEquals(expected, LibraryIndependentRootGrants.inventory(app))
                LibraryIndependentRootGrants.refuseParentAccess(app, folder)
            }
            // The earlier one-shot witness remains in the ordinary app-files root. Only this exact synthetic batch can use its fresh private scope.
            val files = File(app.filesDir.canonicalFile, "library-selected-repeat-$first").apply { check(mkdir()) }
            isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "read-scratch").apply { check(mkdir()) }
            val destination = selected[0]
            val source = selected[1]
            fun openFirstStage(): ParcelFileDescriptor {
                val root = DocumentsContract.getTreeDocumentId(destination)
                val id = DocumentsContract.buildDocumentUriUsingTree(destination, "$root/merge-staging-$first")
                return checkNotNull(app.contentResolver.openFileDescriptor(id, "r"))
            }
            runBlocking {
                val initial = witness.verifyPairWithSharedOwner(isolated, scratch, destination, source, ::requireAuthority)
                assertEquals(1, initial[0].scans)
                assertEquals(expectedMissing, witness.estimateMerge(isolated, scratch, initial[0], initial[1], ::requireAuthority).missingBytes)
                assertEquals(first, witness.publishMerge(isolated, scratch, first, initial[0], initial[1], ::requireAuthority))
                val once = witness.verifyPairWithSharedOwner(isolated, scratch, destination, source, ::requireAuthority)
                assertEquals(first, once[0].generationId)
                assertEquals(2, once[0].scans)
                assertEquals(initial[1].generationId, once[1].generationId)
                openFirstStage().use { priorStage ->
                    val dryRun = witness.estimateMerge(isolated, scratch, once[0], once[1], ::requireAuthority)
                    assertEquals(0L, dryRun.missingBytes)
                    assertEquals(1, dryRun.matchedOriginals)
                    assertEquals(second, witness.publishMerge(isolated, scratch, second, once[0], once[1], ::requireAuthority))
                    openFirstStage().use { witness.requireSameIdentity(priorStage, it) }
                }
                val twice = witness.verifyPairWithSharedOwner(isolated, scratch, destination, source, ::requireAuthority)
                assertEquals(second, twice[0].generationId)
                assertEquals(1, twice[0].albums)
                assertEquals(2, twice[0].scans)
                assertEquals(initial[1].generationId, twice[1].generationId)
            }
            requireAuthority()
        }
        // A fresh reader of the exact private receipts does not require either of the fixture grants.
        runBlocking {
            assertEquals(first, witness.completedMerge(isolated, first))
            assertEquals(second, witness.completedMerge(isolated, second))
        }
    }

    @Test fun endsProcessAfterSelectedAppendCompletionBeforeDelivery() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val operation = UUID.fromString(requireNotNull(InstrumentationRegistry.getArguments()
            .getString("librarySelectedAppendOperation"))).toString()
        val witness = LibraryDescriptorAncestryWitness
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true) { app, folder, selected, before ->
            val grants = LibraryIndependentRootGrants
            fun requireAuthority() {
                assertEquals(before + mapOf(selected[0].toString() to (true to true), selected[1].toString() to (true to false)),
                    grants.inventory(app))
                grants.refuseParentAccess(app, folder)
            }
            val files = File(app.filesDir.canonicalFile, "library-selected-death-$operation").apply { check(mkdir()) }
            val scope = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "read-scratch").apply { check(mkdir()) }
            runBlocking {
                val inputs = witness.verifyPairWithSharedOwner(scope, scratch, selected[0], selected[1], ::requireAuthority)
                witness.publishMergeBeforeDelivery(scope, scratch, operation, inputs[0], inputs[1], ::requireAuthority) { generation ->
                    assertEquals(operation, generation)
                    requireAuthority()
                    // These two modes were issued only to this synthetic case. Restore them before deliberately ending the app process.
                    app.contentResolver.releasePersistableUriPermission(selected[0], Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    grants.releaseReadDelta(app, selected) { assertEquals(before, grants.inventory(app)) }
                    suspendCancellableCoroutine<Nothing> {
                        instrumentation.sendStatus(72, Bundle().apply {
                            putString("selectedAppendDeathOperation", operation)
                            putInt("selectedAppendDeathPid", Process.myPid())
                            putString("selectedAppendDeathGrantInventory", LibraryAncestryGrantWitness.fingerprint(before))
                        })
                        Process.killProcess(Process.myPid())
                    }
                }
            }
            error("The selected append must lose its process before delivering success")
        }
    }

    @Test fun oneFilesSelectionPublishesOnlyAClosedEditedCatalog() {
        val operation = requireNotNull(InstrumentationRegistry.getArguments().getString("librarySelectedAppendOperation"))
        require(UUID.fromString(operation).toString() == operation)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, folder, selections, before ->
            val tree = selections.single()
            val grants = LibraryIndependentRootGrants
            fun requireAuthority() {
                assertEquals(before + (tree.toString() to (true to true)), grants.inventory(app))
                grants.refuseParentAccess(app, folder)
            }
            val files = File(app.filesDir.canonicalFile, "library-selected-editor-$operation").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val reader = AndroidLibraryTreeRead(isolated, scratch)
            val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
            val witness = LibraryDescriptorAncestryWitness
            runBlocking {
                val unbound = reader.verify(tree)
                val baseline = witness.verifyRecipeEditTarget(reader, tree)
                val page = reader.openWorkingCatalog(baseline) { it.load(album).pages.single() }
                assertEquals(2L, page.recipeRevision)
                val unboundError = runCatching {
                    witness.appendSelectedRecipeEdit(isolated, scratch, operation, unbound, album, page.pageId,
                        page.recipeRevision, 2) { error("An unbound verification attempted edit admission") }
                }.exceptionOrNull()
                assertTrue(unboundError is IOException)
                assertEquals("The selected catalog edit requires the confirmed physical root", unboundError?.message)
                val edited = witness.appendSelectedRecipeEdit(isolated, scratch, operation, baseline, album, page.pageId,
                    page.recipeRevision, 2, ::requireAuthority)
                assertEquals(operation, edited)
                val reopened = reader.verify(tree)
                assertEquals(operation, reopened.generationId)
                assertEquals(baseline.libraryId, reopened.libraryId)
                val current = reader.openWorkingCatalog(reopened) { it.load(album).pages.single() }
                assertEquals(page.pageId, current.pageId)
                assertEquals(page.sourceId, current.sourceId)
                assertEquals(3L, current.recipeRevision)
                val forbidProvider = object : ContextWrapper(isolated) {
                    override fun getApplicationContext(): Context = this
                    override fun getContentResolver(): ContentResolver = error("Spent edit attempted provider access")
                }
                val refusal = runCatching {
                    witness.appendSelectedRecipeEdit(forbidProvider, scratch, operation, baseline, album, page.pageId,
                        page.recipeRevision, 2) {}
                }.exceptionOrNull()
                assertTrue(refusal is IOException)
                assertEquals("The catalog revision attempt is already spent", refusal?.message)
                assertEquals(operation, reader.verify(tree).generationId)
                requireAuthority()
                // Remove only this test's write mode. The remaining read grant may inspect the successor, not nominate a new edit.
                app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                assertEquals(before + (tree.toString() to (true to false)), grants.inventory(app))
                val readOnly = runCatching { witness.verifyRecipeEditTarget(reader, tree) }.exceptionOrNull()
                assertTrue(readOnly is IOException)
                assertEquals("The exact library folder is not writable", readOnly?.message)
            }
            assertFalse(File(files, "library-settings").exists())
            assertFalse(files.walkTopDown().any { it.name == "original.bin" })
        }
    }

    @Test fun selectedRecipeReceiptBindsTheExactIssuingActivation() {
        val operation = requireNotNull(InstrumentationRegistry.getArguments().getString("librarySelectedAppendOperation"))
        require(UUID.fromString(operation).toString() == operation)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, folder, selections, before ->
            val tree = selections.single()
            val files = File(app.filesDir.canonicalFile, "library-selected-editor-$operation").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val witness = LibraryDescriptorAncestryWitness
            val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
            runBlocking {
                val activation = witness.seedRecipeEditBinding(isolated, scratch, tree)
                val startup = AndroidLibraryStartup(isolated)
                val page = startup.useSelectedCatalog(scratch) { _, catalog -> catalog.load(album).pages.single() }
                val activePointer = File(files, "library-settings/active-library")
                val expectedPointer = activePointer.readBytes().toList()
                val recover = InstrumentationRegistry.getArguments().getString("libraryRecoverSelectedRecipePointer") == "true"
                val stale = activation.copy(number = activation.number - 1)
                val unused = File(files, "never-open-this-scratch")
                val forbidProvider = object : ContextWrapper(isolated) {
                    override fun getApplicationContext(): Context = this
                    override fun getContentResolver(): ContentResolver = error("Refused edit or private inspection attempted provider access")
                }
                assertEquals("library_activation_changed", (runCatching {
                    witness.publishBoundRecipeEdit(forbidProvider, unused, stale, operation, album, page.pageId, 2, 2)
                }.exceptionOrNull() as RepositoryFailure).error.safeMessageKey)
                assertFalse(unused.exists())
                assertFalse(File(files, "catalog-recipe-attempts-v1").exists())
                assertEquals(null, witness.observeInterruptedRecipeSuccessor(isolated, scratch, activation))
                val child = witness.publishBoundRecipeEdit(isolated, scratch, activation, operation, album, page.pageId, 2, 2)
                assertEquals(operation, child.generationId)
                assertEquals(activation, child.issuedAt)
                assertEquals(page.pageId, child.page)
                assertEquals(3L, child.revision)
                assertTrue(child.reopenWithoutProvider(forbidProvider))
                assertEquals(operation, witness.observeInterruptedRecipeSuccessor(isolated, scratch, activation))
                val staged = File(files, "catalog-recipe-attempts-v1/$operation")
                // This operation is created by this test, not retained predecessor evidence. Temporarily withhold one leaf without modifying its bytes.
                for (leaf in listOf(File(staged, "recipe-edit.complete"), File(files, "catalog-revision-spends/$operation.spent"))) {
                    val parked = File(files, "withheld-${leaf.name}-$operation").toPath()
                    val path = leaf.toPath()
                    val exactBytes = leaf.readBytes()
                    check(Files.notExists(parked) && Files.isRegularFile(path))
                    Files.move(path, parked, ATOMIC_MOVE)
                    try {
                        val failure = runCatching { witness.observeInterruptedRecipeSuccessor(isolated, scratch, activation) }.exceptionOrNull()
                        assertTrue(failure is IOException)
                        if (recover) {
                            val refused = runCatching { witness.recoverInterruptedRecipeSuccessor(isolated, scratch, activation) }.exceptionOrNull()
                            assertTrue(refused is IOException)
                            assertEquals("The selected edit could not be settled", refused?.message)
                        }
                        assertFalse(leaf.exists())
                        assertEquals(expectedPointer, activePointer.readBytes().toList())
                        assertEquals(before + (tree.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
                    } finally {
                        check(Files.notExists(path))
                        Files.move(parked, path, ATOMIC_MOVE)
                    }
                    assertArrayEquals(exactBytes, leaf.readBytes())
                }
                val spent = runCatching {
                    witness.publishBoundRecipeEdit(forbidProvider, unused, activation, operation, album, page.pageId, 2, 2)
                }.exceptionOrNull()
                assertTrue(spent is IOException)
                assertEquals("The catalog revision attempt is already spent", spent?.message)
                assertEquals(expectedPointer, activePointer.readBytes().toList())
                assertEquals(operation, AndroidLibraryTreeRead(isolated, scratch).verify(tree).generationId)
                assertTrue(File(staged, "recipe-edit.intent").isFile)
                assertTrue(File(staged, "recipe-edit.complete").isFile)
                assertEquals(before + (tree.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
                LibraryIndependentRootGrants.refuseParentAccess(app, folder)
                // The retained bound-only case deliberately leaves the predecessor active for its existing host oracle.
                if (recover) {
                    val advanced = witness.recoverInterruptedRecipeSuccessor(isolated, scratch, activation)
                    assertEquals(activation.copy(number = activation.number + 1), advanced)
                    val current = checkNotNull(advanced)
                    val reopened = AndroidLibraryStartup(isolated).loadSelectedEditablePage(scratch, current, album, page.pageId)
                    assertEquals(child.revision, reopened.recipeRevision)
                    assertEquals(2, reopened.recipe.geometry.outputQuarterTurns)
                    assertEquals(null, witness.recoverInterruptedRecipeSuccessor(isolated, scratch, current))
                    assertEquals(before + (tree.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
                    // Remove only the write mode acquired by this test. No second picker or reacquisition is needed.
                    val advancedPointer = activePointer.readBytes()
                    app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    assertEquals(before + (tree.toString() to (true to false)), LibraryIndependentRootGrants.inventory(app))
                    val refused = runCatching { witness.recoverInterruptedRecipeSuccessor(isolated, scratch, current) }.exceptionOrNull()
                    assertTrue(refused is IOException)
                    assertEquals("The exact library folder is not writable", refused?.message)
                    assertArrayEquals(advancedPointer, activePointer.readBytes())
                }
            }
        }
    }

    @Test fun endsProcessAfterSelectedRecipeCompletionBeforeAdoption() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val operation = requireNotNull(InstrumentationRegistry.getArguments().getString("librarySelectedAppendOperation"))
        require(UUID.fromString(operation).toString() == operation)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true,
            verifiedTouchResult = true, requireFocusedLaunch = true, pickerCompose = retainedPicker) { app, _, selections, before ->
            val tree = selections.single()
            val files = File(app.filesDir.canonicalFile, "library-recipe-death-$operation").apply { check(mkdir()) }
            val scope = isolatedFolderDeathContext(app, files)
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val witness = LibraryDescriptorAncestryWitness
            val startup = AndroidLibraryStartup(scope)
            val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
            runBlocking {
                val issuing = witness.seedRecipeEditBinding(scope, scratch, tree)
                val page = startup.useSelectedCatalog(scratch) { _, catalog -> catalog.load(album).pages.single() }
                val pointer = File(files, "library-settings/active-library")
                val predecessor = pointer.readBytes()
                assertEquals(2L, page.recipeRevision)
                val receipt = witness.publishBoundRecipeEdit(scope, scratch, issuing, operation, album, page.pageId, 2L, 2)
                assertEquals(operation, receipt.generationId)
                assertEquals(3L, receipt.revision)
                assertEquals(page.pageId, receipt.page)
                assertEquals(operation, witness.observeInterruptedRecipeSuccessor(scope, scratch, issuing))
                assertArrayEquals(predecessor, pointer.readBytes())
                assertEquals(before + (tree.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
                // Keep just this fixture's exact writable grant for cold Reconnect; do not run any cleanup or pointer adoption before terminating.
                suspendCancellableCoroutine<Nothing> {
                    instrumentation.sendStatus(73, Bundle().apply {
                        putString("recipeDeathOperation", operation)
                        putInt("recipeDeathPid", Process.myPid())
                        putString("recipeDeathPointer", sha256(predecessor))
                        putString("recipeDeathGrantInventory", LibraryAncestryGrantWitness.fingerprint(before))
                    })
                    Process.killProcess(Process.myPid())
                }
            }
            error("The recipe writer process survived its armed death boundary")
        }
    }

    /** Isolate an Android instrumentation death from the picker, persisted-grant handoff and catalog publication. */
    @Test fun endsInstrumentedProcessWithoutOpeningTheLibrary() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val challenge = requireNotNull(args.getString("libraryProcessDiagnostic"))
        check(Build.VERSION.SDK_INT == 28 && UUID.fromString(challenge).toString() == challenge)
        check(instrumentation.targetContext.packageName == "app.pristinepage.debug")
        instrumentation.sendStatus(75, Bundle().apply {
            putString("diagnosticChallenge", challenge)
            putInt("diagnosticPid", Process.myPid())
        })
        Process.killProcess(Process.myPid())
        java.util.concurrent.CountDownLatch(1).await()
        error("The diagnostic process survived its armed death boundary")
    }

    @Test fun coldProcessReconnectsTheCompletedRecipeWithoutRepublishing() {
        val args = InstrumentationRegistry.getArguments()
        val operation = requireNotNull(args.getString("librarySelectedAppendOperation"))
        val oldPid = requireNotNull(args.getString("libraryRecipeDeathPreviousPid")?.toIntOrNull())
        val predecessor = requireNotNull(args.getString("libraryRecipeDeathPointer"))
        val startingFingerprint = requireNotNull(args.getString("libraryRecipeDeathGrantInventory"))
        require(UUID.fromString(operation).toString() == operation)
        require(oldPid > 0 && Process.myPid() != oldPid)
        require(listOf(predecessor, startingFingerprint).all { it.matches(Regex("[a-f0-9]{64}")) })

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val grants = LibraryIndependentRootGrants
        val folder = requireNotNull(args.getString("libraryFixtureFolder"))
        val exactTrees = grants.spellings(grants.paths(folder).first()).map(Uri::toString)
        val inventory = grants.inventory(app)
        val exactTree = exactTrees.single { inventory[it] == (true to true) }
        val baseline = inventory - exactTree
        assertEquals(startingFingerprint, LibraryAncestryGrantWitness.fingerprint(baseline))
        val tree = Uri.parse(exactTree)
        val files = File(app.filesDir.canonicalFile, "library-recipe-death-$operation")
        check(files.isDirectory && files.canonicalFile == files)
        val scratch = File(files, "scratch")
        check(scratch.isDirectory && scratch.canonicalFile == scratch)
        val pointer = File(files, "library-settings/active-library")
        assertEquals(predecessor, sha256(pointer.readBytes()))
        val liveAttempt = File(files, "catalog-recipe-attempts-v1/$operation")
        assertTrue(File(liveAttempt, "recipe-edit.complete").isFile)
        val settled = File(files, "catalog-recipe-acknowledged-v1/$operation")
        assertFalse(settled.exists())

        val published = reconnectPublication(app.contentResolver, tree, operation)
        val startup = AndroidLibraryStartup(isolatedFolderDeathContext(app, files))
        val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
        runBlocking {
            val issuing = startup.location().activation
            assertEquals(2L, issuing.number)
            val beforeRecovery = recipeRecoveryInputs(app, tree, liveAttempt) { published.first().third }
            val adopted = try {
                startup.reconnectSelectedFolder(scratch, issuing, tree)
            } catch (failure: IOException) {
                val afterRecovery = recipeRecoveryInputs(app, tree, liveAttempt) {
                    reconnectPublication(app.contentResolver, tree, operation).first().third
                }
                throw AssertionError("Cold recipe inputs before Reconnect: $beforeRecovery; after refusal: $afterRecovery", failure)
            }
            assertEquals(issuing.copy(number = 3L), adopted)
            val page = startup.useSelectedCatalog(scratch) { observed, catalog ->
                assertEquals(adopted, observed)
                catalog.load(album).pages.single()
            }
            val editable = startup.loadSelectedEditablePage(scratch, adopted, album, page.pageId)
            assertEquals(3L, editable.recipeRevision)
            assertEquals(2, editable.recipe.geometry.outputQuarterTurns)
            assertEquals(adopted, startup.reconnectSelectedFolder(scratch, adopted, tree))
        }
        assertEquals(published, reconnectPublication(app.contentResolver, tree, operation))
        assertFalse(liveAttempt.exists())
        assertFalse(File(settled, "catalog.sqlite").exists())
        assertFalse(File(settled, "recipe-edit.catalog-owner").exists())
        assertTrue(File(settled, "recipe-edit.complete").isFile)
        assertTrue(File(files, "catalog-revision-spends/$operation.spent").isFile)
        assertEquals(inventory, grants.inventory(app))
        // Remove only the modes proven absent before the writer acquired this synthetic grant.
        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        grants.releaseReadDelta(app, listOf(tree)) { assertEquals(baseline, grants.inventory(app)) }
    }

    private fun isolatedFolderDeathContext(app: Context, files: File): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = files
    }

    /** A failed diagnostic read must not prevent Reconnect or hide its exception. */
    private fun recipeRecoveryInputs(app: Context, tree: Uri, attempt: File, markerSha256: () -> String): String {
        fun observe(check: () -> Boolean): String = try {
            if (check()) "match" else "mismatch"
        } catch (_: Exception) { "unavailable" }

        val intent = runCatching {
            val leaf = File(attempt, "recipe-edit.intent")
            check(leaf.length() in 1L..1024L)
            leaf.readBytes()
        }.getOrNull()
        val fields = intent?.toString(Charsets.US_ASCII)?.split('\n')?.takeIf { it.size == 20 && it.last().isEmpty() }
        val completion = observe {
            val leaf = File(attempt, "recipe-edit.complete")
            check(leaf.length() in 1L..256L)
            leaf.readText(Charsets.US_ASCII) == "pristinepage-recipe-edit-complete-v1\n${sha256(checkNotNull(intent))}\n"
        }
        val unacknowledged = observe {
            val leaf = File(attempt, "recipe-edit.adopted").toPath()
            check(Files.exists(leaf, NOFOLLOW_LINKS) || Files.notExists(leaf, NOFOLLOW_LINKS))
            Files.notExists(leaf, NOFOLLOW_LINKS)
        }
        val successor = observe {
            val expected = checkNotNull(fields).subList(12, 19).joinToString("\n", postfix = "\n")
            sha256(expected.toByteArray(Charsets.US_ASCII)) == markerSha256()
        }
        val root = observe { observeSelectedRoot(app, tree) == checkNotNull(fields)[4] }
        return "exactCompletion=$completion; unacknowledged=$unacknowledged; exactSuccessor=$successor; exactRoot=$root"
    }

    @Test fun competingSelectedApplyCannotStrandAnInterruptedMove() {
        val phase = InstrumentationRegistry.getArguments().getString("libraryMoveInterruption")
        check(phase == "issuing" || phase == "adopted")
        val afterSwitch = phase == "adopted"
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, bothWritable = true,
            verifiedTouchResult = afterSwitch) { app, folder, trees, before ->
            val (source, target) = trees
            val files = File(app.filesDir.canonicalFile, "library-move-interlock-$folder").apply { check(mkdir()) }
            val scope = isolatedFolderDeathContext(app, files)
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val pointer = File(files, "library-settings/active-library")
            val moveStages = File(files, "library-selected-merge-v1/merge-stages")
            val witness = LibraryDescriptorAncestryWitness
            val startup = AndroidLibraryStartup(scope)
            val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
            runBlocking {
                val issuing = witness.seedRecipeEditBinding(scope, scratch, source)
                val stop = java.io.IOException("Interrupt this exact synthetic Move without replay")
                val interrupted = runCatching {
                    witness.interruptSelectedMove(scope, scratch, issuing, target, afterSwitch) { throw stop }
                }
                assertTrue(interrupted.exceptionOrNull() === stop)
                val operation = checkNotNull(moveStages.list()).single()
                val attempt = File(moveStages, operation)
                fun retained() = checkNotNull(attempt.listFiles()).associate { it.name to sha256(it.readBytes()) }
                val retainedBefore = retained()
                assertTrue("selected-merge.complete" in retainedBefore)
                assertFalse("move.ack" in retainedBefore)
                val observed = startup.location().activation
                assertEquals(issuing.number + if (afterSwitch) 1 else 0, observed.number)
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Recoverable(operation), startup.selectedMoveStatus(observed))
                val binding = pointer.readBytes()
                val published = reconnectPublication(app.contentResolver, target, operation)
                val page = startup.useSelectedCatalog(scratch) { _, catalog -> catalog.load(album).pages.first() }
                val edit = UUID.randomUUID().toString()
                var invoked = false
                val refused = runCatching {
                    startup.advanceSelectedRecipeEdit(scratch, observed, edit, album, page.pageId, 2,
                        RecipeAdmission { _, _ -> null }, onPublicationStarted = { invoked = true }) {
                        invoked = true
                        it.copy(geometry = it.geometry.withOutputQuarterTurns(3))
                    }
                }
                val message = "An earlier Move needs attention before changing the library"
                assertEquals(message, refused.exceptionOrNull()?.message)
                assertFalse("The competing Save reached its edit or writer", invoked)
                assertFalse(File(files, "catalog-recipe-attempts-v1/$edit").exists())
                assertEquals(message, runCatching { startup.returnToDefault(observed) }.exceptionOrNull()?.message)
                assertArrayEquals(binding, pointer.readBytes())
                assertEquals(retainedBefore, retained())
                assertEquals(published, reconnectPublication(app.contentResolver, target, operation))
                val originalNode = Os.lstat(pointer.path)
                LibraryProviderMutationWitness.start().use { mutations ->
                    val recovered = checkNotNull(startup.recoverSelectedMove(scratch, observed, operation))
                    assertEquals(issuing.number + 1, recovered.number)
                    assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, startup.selectedMoveStatus(recovered))
                    assertEquals(listOf(0, 0, 0), mutations.counts())
                }
                if (afterSwitch) {
                    val verified = Os.lstat(pointer.path)
                    assertEquals(originalNode.st_dev to originalNode.st_ino, verified.st_dev to verified.st_ino)
                    assertArrayEquals(binding, pointer.readBytes())
                }
                assertEquals(retainedBefore, retained() - "move.ack")
                assertEquals(published, reconnectPublication(app.contentResolver, target, operation))
                assertEquals(before + trees.associate { it.toString() to (true to true) }, LibraryIndependentRootGrants.inventory(app))
            }
        }
    }

    @Test fun endsProcessAfterSelectedMoveCompletionBeforePointerReplacement() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, bothWritable = true,
            verifiedTouchResult = true, requireFocusedLaunch = true, pickerCompose = retainedPicker) { app, folder, trees, before ->
            val (source, target) = trees
            val files = File(app.filesDir.canonicalFile, "library-move-death-$folder").apply { check(mkdir()) }
            val scope = isolatedFolderDeathContext(app, files)
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val pointer = File(files, "library-settings/active-library")
            val witness = LibraryDescriptorAncestryWitness
            runBlocking {
                val issuing = witness.seedRecipeEditBinding(scope, scratch, source)
                val predecessor = pointer.readBytes()
                assertEquals(2L, issuing.number)
                assertEquals(before + trees.associate { it.toString() to (true to true) }, LibraryIndependentRootGrants.inventory(app))
                witness.moveBeforePointerReplacement(scope, scratch, issuing, target) { operation, destinationId ->
                    assertArrayEquals(predecessor, pointer.readBytes())
                    check(destinationId != issuing.libraryId)
                    val attempt = File(files, "library-selected-merge-v1/merge-stages/$operation")
                    check(File(attempt, "move.intent").isFile && File(attempt, "selected-merge.complete").isFile)
                    instrumentation.sendStatus(74, Bundle().apply {
                        putString("moveDeathOperation", operation)
                        putInt("moveDeathPid", Process.myPid())
                        putString("moveDeathPointer", sha256(predecessor))
                        putString("moveDeathDestination", destinationId)
                        putString("moveDeathGrantInventory", LibraryAncestryGrantWitness.fingerprint(before))
                    })
                    // Never return to the pointer replacement, even if process termination is delayed.
                    Process.killProcess(Process.myPid())
                    java.util.concurrent.CountDownLatch(1).await()
                    error("The Move writer survived its armed death boundary")
                }
            }
            error("Move returned without proving its death boundary")
        }
    }

    @Test fun coldProcessAdoptsTheCompletedMoveWithoutRepublishing() {
        val args = InstrumentationRegistry.getArguments()
        val operation = requireNotNull(args.getString("libraryMoveDeathOperation"))
        val previousPid = requireNotNull(args.getString("libraryMoveDeathPreviousPid")?.toIntOrNull())
        val predecessor = requireNotNull(args.getString("libraryMoveDeathPointer"))
        val destinationId = requireNotNull(args.getString("libraryMoveDeathDestination"))
        val startingGrantFingerprint = requireNotNull(args.getString("libraryMoveDeathGrantInventory"))
        require(listOf(operation, destinationId).all { UUID.fromString(it).toString() == it })
        require(previousPid > 0 && Process.myPid() != previousPid)
        require(listOf(predecessor, startingGrantFingerprint).all { it.matches(Regex("[a-f0-9]{64}")) })

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val grants = LibraryIndependentRootGrants
        val folder = requireNotNull(args.getString("libraryFixtureFolder"))
        val inventory = grants.inventory(app)
        val trees = grants.paths(folder).take(2).map { path ->
            grants.spellings(path).single { inventory[it.toString()] == (true to true) }
        }
        val baseline = inventory - trees.map(Uri::toString).toSet()
        assertEquals(startingGrantFingerprint, LibraryAncestryGrantWitness.fingerprint(baseline))
        val files = File(app.filesDir.canonicalFile, "library-move-death-$folder")
        val scratch = File(files, "scratch")
        check(files.isDirectory && files.canonicalFile == files && scratch.isDirectory && scratch.canonicalFile == scratch)
        val pointer = File(files, "library-settings/active-library")
        assertEquals(predecessor, sha256(pointer.readBytes()))
        val scope = isolatedFolderDeathContext(app, files)
        val target = trees[1]
        val publication = reconnectPublication(app.contentResolver, target, operation)
        val witness = LibraryDescriptorAncestryWitness
        runBlocking {
            val issued = AndroidLibraryStartup(scope).location().activation
            assertEquals(2L, issued.number)
            check(issued.libraryId != destinationId)
            val adopted = LibraryActivation(destinationId, 3L)
            assertEquals(adopted, witness.recoverSelectedMove(scope, scratch, operation))
            val switched = pointer.readBytes()
            assertEquals(adopted, AndroidLibraryStartup(scope).location().activation)
            assertEquals(adopted, witness.recoverSelectedMove(scope, scratch, operation))
            assertArrayEquals(switched, pointer.readBytes())
        }
        assertEquals(publication, reconnectPublication(app.contentResolver, target, operation))
        assertEquals(inventory, grants.inventory(app))
        trees.forEach { app.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        grants.releaseReadDelta(app, trees) { assertEquals(baseline, grants.inventory(app)) }
    }

    @Test fun endsProcessWithAnUnacknowledgedSettingsMove() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val expectedPointer = requireNotNull(args.getString("settingsMoveIssuingPointer"))
        val expectedActivation = requireNotNull(args.getString("settingsMoveIssuingActivation")?.toLongOrNull())
        val expectedGrants = requireNotNull(args.getString("settingsMoveIssuingGrantInventory"))
        require(listOf(expectedPointer, expectedGrants).all { it.matches(Regex("[a-f0-9]{64}")) } &&
            expectedActivation in 2 until Long.MAX_VALUE)

        val ownsHost = runnerOwnsMoveActivity()
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true,
            verifiedTouchResult = true, pickerCompose = if (ownsHost) ownedPicker else interruptionCompose) { app, _, trees, before ->
            val target = trees.single()
            val files = app.filesDir.canonicalFile
            val pointer = File(files, "library-settings/active-library")
            val scratch = File(files, "library-working-scratch")
            check(scratch.isDirectory && scratch.canonicalFile == scratch)
            val predecessor = pointer.readBytes()
            assertEquals(expectedPointer, sha256(predecessor))
            val grants = LibraryIndependentRootGrants
            assertEquals(before + (target.toString() to (true to true)), grants.inventory(app))
            assertEquals(expectedGrants, LibraryAncestryGrantWitness.fingerprint(before))
            // End the picker Activity before interrupting the writer; do not start ordinary MainActivity on this process.
            if (ownsHost) ownedPicker.activityRule.finishAndAwaitDestruction()
            else finishColdWitnessActivity(interruptionCompose.activityRule.scenario)
            LibraryProviderMutationWitness.start().use { mutations ->
                runBlocking {
                    val startup = AndroidLibraryStartup(app)
                    val issuing = startup.location().activation
                    assertEquals(expectedActivation, issuing.number)
                    assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, startup.selectedMoveStatus(issuing))
                    LibraryDescriptorAncestryWitness.moveBeforePointerReplacement(app, scratch, issuing, target) { operation, destinationId ->
                        assertTrue(destinationId != issuing.libraryId)
                        assertArrayEquals(predecessor, pointer.readBytes())
                        val attempt = File(files, "library-selected-merge-v1/merge-stages/$operation")
                        assertTrue(File(attempt, "selected-merge.complete").isFile)
                        assertFalse(File(attempt, "move.ack").exists())
                        val counts = mutations.counts()
                        assertTrue("The physical writer must exercise every observed provider mutation site", counts.all { it > 0 })
                        instrumentation.sendStatus(74, Bundle().apply {
                            putString("moveDeathOperation", operation)
                            putInt("moveDeathPid", Process.myPid())
                            putString("moveDeathPointer", expectedPointer)
                            putString("moveDeathDestination", destinationId)
                            putString("moveDeathGrantInventory", expectedGrants)
                            putString("moveDeathProviderCalls", counts.joinToString(","))
                        })
                        Process.killProcess(Process.myPid())
                        java.util.concurrent.CountDownLatch(1).await()
                        error("The Settings Move writer survived its armed death boundary")
                    }
                }
            }
            error("The Settings Move returned before the armed interruption")
        }
    }

    @Test fun moveDoesNotAcknowledgeAfterLosingTheDestinationWriteGrant() {
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, bothWritable = true,
            verifiedTouchResult = true) { app, folder, trees, before ->
            val (source, destination) = trees
            val files = File(app.filesDir.canonicalFile, "library-move-interlock-$folder").apply { check(mkdir()) }
            val scope = isolatedFolderDeathContext(app, files)
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val startup = AndroidLibraryStartup(scope)
            val witness = LibraryDescriptorAncestryWitness
            val grants = LibraryIndependentRootGrants
            val pointer = File(files, "library-settings/active-library")
            val stages = File(files, "library-selected-merge-v1/merge-stages")
            LibraryProviderMutationWitness.start().use { mutations -> runBlocking {
                val issuing = witness.seedRecipeEditBinding(scope, scratch, source)
                var observed: LibraryActivation? = null
                var switched: ByteArray? = null
                var beforeLoss: List<Int>? = null
                val result = runCatching {
                    witness.observeSelectedMovePointer(scope, scratch, issuing, destination) { exactAdopted ->
                        observed = exactAdopted
                        switched = pointer.readBytes()
                        beforeLoss = mutations.counts().also { counts -> assertTrue(counts.all { it > 0 }) }
                        app.contentResolver.releasePersistableUriPermission(destination, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        assertEquals(before + (source.toString() to (true to true)) + (destination.toString() to (true to false)),
                            grants.inventory(app))
                    }
                }
                val failure = result.exceptionOrNull() as? RepositoryFailure ?: error("Move did not report permission loss")
                assertEquals(OperationErrorCode.PERMISSION_LOST, failure.error.code)
                assertEquals("library_reconnect_required", failure.error.safeMessageKey)
                val counts = checkNotNull(beforeLoss)
                assertEquals("Live Move tried a provider mutation after losing write access", counts, mutations.counts())
                val adopted = checkNotNull(observed)
                assertEquals(issuing.number + 1, adopted.number)
                assertEquals(adopted, startup.location().activation)
                assertTrue(startup.location().needsReconnect)
                assertArrayEquals(checkNotNull(switched), pointer.readBytes())
                val operation = checkNotNull(stages.list()).single()
                val attempt = File(stages, operation)
                assertTrue(File(attempt, "selected-merge.complete").isFile)
                assertFalse(File(attempt, "move.ack").exists())
                assertEquals(3, checkNotNull(attempt.list()).count { it.matches(Regex("[a-f0-9]{64}\\.spent")) })
                val retained = reconnectPublication(app.contentResolver, destination, operation)
                val recovery = runCatching { startup.recoverSelectedMove(scratch, adopted, operation) }.exceptionOrNull() as? RepositoryFailure
                assertEquals(OperationErrorCode.PERMISSION_LOST, recovery?.error?.code)
                assertEquals("Recovery tried a provider mutation without the retained write grant", counts, mutations.counts())
                assertArrayEquals(checkNotNull(switched), pointer.readBytes())
                assertFalse(File(attempt, "move.ack").exists())
                assertEquals(retained, reconnectPublication(app.contentResolver, destination, operation))
            } }
        }
    }

    @Test fun reconnectAdoptsACompletedSelectedImportWithoutReplayingTheWriter() {
        val challenge = checkNotNull(InstrumentationRegistry.getArguments().getString("libraryImportChallenge"))
        check(UUID.fromString(challenge).toString() == challenge)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, verifiedTouchResult = true,
            pickerCompose = ownedPicker) { app, folder, trees, before ->
            val (destination, source) = trees
            // Refuse before any writer if the exact picker cannot finish without AndroidX Test's companion Activity.
            ownedPicker.activityRule.finishAndAwaitDestruction()
            val files = File(app.filesDir.canonicalFile, "library-import-cutover-$folder").apply { check(mkdir()) }
            val scope = isolatedFolderDeathContext(app, files)
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val selected = LibraryDescriptorAncestryWitness
            val pointer = File(files, "library-settings/active-library")
            val journal = File(files, "library-selected-merge-v1/merge-stages")
            LibraryProviderMutationWitness.start().use { provider -> runBlocking {
                val issuing = selected.seedRecipeEditBinding(scope, scratch, destination)
                val original = pointer.readBytes()
                val previous = pointer.readLines()[4]
                val previousPublication = reconnectPublication(app.contentResolver, destination, previous)
                val incoming = AndroidLibraryTreeRead(scope, scratch).verify(source).generationId
                val incomingPublication = reconnectPublication(app.contentResolver, source, incoming)
                val sourceRoot = importProofRoot(app, source)
                val destinationRoot = importProofRoot(app, destination)
                fun retainedAttempt(operation: String): Map<String, String> {
                    val leaves = checkNotNull(File(journal, operation).listFiles())
                    assertTrue(leaves.size in 5..8 && leaves.any { it.name == "selected-merge.complete" })
                    return leaves.associate { it.name to sha256(it.readBytes()) }
                }
                var exactOperation: String? = null
                val interrupted = IOException("Stop delivery before the Selected Import pointer swap")
                val refusal = runCatching {
                    selected.interruptSelectedImportBeforePointer(scope, scratch, issuing, source) { operation ->
                        exactOperation = operation
                        assertArrayEquals(original, pointer.readBytes())
                        assertTrue(File(journal, "$operation/selected-merge.complete").isFile)
                        assertTrue(provider.counts().all { it > 0 })
                        throw interrupted
                    }
                }.exceptionOrNull()
                assertSame(interrupted, refusal)
                val operation = checkNotNull(exactOperation)
                val writerCounts = provider.counts()
                val published = reconnectPublication(app.contentResolver, destination, operation)
                val retained = retainedAttempt(operation)
                assertEquals(incomingPublication, reconnectPublication(app.contentResolver, source, incoming))
                app.contentResolver.releasePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val grants = before + (destination.toString() to (true to true))
                assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
                val startup = AndroidLibraryStartup(scope)
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.ImportInterrupted, startup.selectedMoveStatus(issuing))
                assertTrue(runCatching { startup.returnToDefault(issuing) }.isFailure)
                assertTrue(runCatching {
                    startup.reconnectSelectedFolder(scratch, issuing, destination, allowImportRecovery = false)
                }.isFailure)
                assertTrue(runCatching {
                    startup.reconnectSelectedFolder(scratch, issuing, destination, allowImportRecovery = true, allowSuccessor = false)
                }.isFailure)
                assertArrayEquals(original, pointer.readBytes())
                assertEquals(writerCounts, provider.counts())
                val beforeRecovery = provider.readCounts()
                val adopted = startup.reconnectSelectedFolder(scratch, issuing, destination, allowImportRecovery = true)
                val recovered = provider.readCounts()
                assertTrue(recovered.queries > beforeRecovery.queries && recovered.fileOpens > beforeRecovery.fileOpens &&
                    recovered.assetOpens > beforeRecovery.assetOpens)
                assertEquals(issuing.copy(number = issuing.number + 1), adopted)
                assertEquals(operation, pointer.readLines()[4])
                assertEquals(adopted, startup.reconnectSelectedFolder(scratch, adopted, destination, allowSuccessor = false))
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, startup.selectedMoveStatus(adopted))
                assertEquals(writerCounts, provider.counts())
                assertEquals(published, reconnectPublication(app.contentResolver, destination, operation))
                assertEquals(previousPublication, reconnectPublication(app.contentResolver, destination, previous))
                assertEquals(retained, retainedAttempt(operation))
                assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
                // Collect descriptor evidence only after verifying that the recovery itself performed no extra mutations.
                val incomingObject = checkNotNull(InstrumentationRegistry.getArguments().getString("libraryIncomingObject"))
                check(incomingObject.matches(Regex("[a-f0-9]{64}")))
                val proof = importPublicationProof(app, destination, operation, incomingObject, destinationRoot)
                File(files, "import-descriptor-proof.txt").writeText(
                    listOf("import-descriptor-v1", source.toString(), sourceRoot, destination.toString(), destinationRoot, *proof.toTypedArray())
                        .joinToString("\n", postfix = "\n"), Charsets.US_ASCII)
                File(files, "import-process-proof.txt").writeText("$challenge\n${Process.myPid()}\n", Charsets.US_ASCII)
            } }
        }
    }

    /** Exercise the two authentic result callbacks and grant restoration without the failed manual finish or any library writer. */
    @Test fun returnsTwoIndependentFilesResultsWithoutOpeningTheLibrary() {
        val args = InstrumentationRegistry.getArguments()
        val challenge = checkNotNull(args.getString("libraryImportChallenge"))
        check(Build.VERSION.SDK_INT == 28 && UUID.fromString(challenge).toString() == challenge)
        var prior: Map<String, Pair<Boolean, Boolean>>? = null
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val folder = settingsFixtureFolder()
        val scope = File(app.filesDir.canonicalFile, "library-import-cutover-$folder")
        assertFalse(scope.exists())
        LibraryProviderMutationWitness.start().use { provider ->
            withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, verifiedTouchResult = true, requireFocusedLaunch = true,
                pickerCompose = retainedPicker) { _, passedFolder, trees, before ->
                assertEquals(folder, passedFolder)
                check(trees.size == 2 && trees.distinct().size == 2)
                prior = before
                assertEquals(before + mapOf(trees[0].toString() to (true to true), trees[1].toString() to (true to false)),
                    LibraryIndependentRootGrants.inventory(app))
                retainedPicker.waitUntil(10_000) {
                    retainedPicker.runOnUiThread {
                        val host = retainedPicker.activity
                        !host.isFinishing && host.lifecycle.currentState == Lifecycle.State.RESUMED && host.hasWindowFocus()
                    }
                }
            }
            assertEquals(prior, LibraryIndependentRootGrants.inventory(app))
            assertFalse(scope.exists())
            assertEquals(listOf(0, 0, 0), provider.counts())
            assertEquals(0, provider.readAttemptCount())
        }
        val proof = File(app.filesDir.canonicalFile, "library-independent-results-$folder")
        Files.write(proof.toPath(), "$challenge\n${Process.myPid()}\n".toByteArray(Charsets.US_ASCII), CREATE_NEW)
    }

    @Test fun withholdsSelectedImportBeforePointerReplacement() {
        val args = InstrumentationRegistry.getArguments()
        val challenge = checkNotNull(args.getString("libraryImportChallenge"))
        val incomingObject = checkNotNull(args.getString("libraryIncomingObject"))
        check(UUID.fromString(challenge).toString() == challenge && incomingObject.matches(Regex("[a-f0-9]{64}")))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val boot = requireSelectedImportBoot(app, args)
        var preserveDestination = false
        lateinit var proof: String
        lateinit var expectedGrants: Map<String, Pair<Boolean, Boolean>>
        val folder = settingsFixtureFolder()
        val files = File(app.filesDir.canonicalFile, "library-import-cutover-$folder")
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, verifiedTouchResult = true, requireFocusedLaunch = true,
            pickerCompose = retainedPicker, retainWritableDestination = { preserveDestination }) { _, _, trees, before ->
            val (destination, source) = trees
            check(files.mkdir())
            val scope = isolatedFolderDeathContext(app, files)
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val pointer = File(files, "library-settings/active-library")
            val selected = LibraryDescriptorAncestryWitness
            expectedGrants = before + (destination.toString() to (true to true))
            LibraryProviderMutationWitness.start().use { provider -> runBlocking {
                val issuing = selected.seedRecipeEditBinding(scope, scratch, destination)
                assertEquals(2L, issuing.number)
                val predecessor = pointer.readBytes()
                val sourceRoot = importProofRoot(app, source)
                val destinationRoot = importProofRoot(app, destination)
                val incoming = AndroidLibraryTreeRead(scope, scratch).verify(source).generationId
                val incomingBefore = reconnectPublication(app.contentResolver, source, incoming)
                var exactOperation: String? = null
                val interrupted = IOException("Retain the completed Selected Import before replacing the issuing pointer")
                // Preserve the exact synthetic destination if publication becomes uncertain; the incoming read grant is always unwound.
                preserveDestination = true
                assertSame(interrupted, runCatching {
                    selected.interruptSelectedImportBeforePointer(scope, scratch, issuing, source) { operation ->
                        exactOperation = operation
                        assertArrayEquals(predecessor, pointer.readBytes())
                        assertTrue(File(files, "library-selected-merge-v1/merge-stages/$operation/selected-merge.complete").isFile)
                        assertTrue(provider.counts().all { it > 0 })
                        throw interrupted
                    }
                }.exceptionOrNull())
                val operation = checkNotNull(exactOperation)
                assertArrayEquals(predecessor, pointer.readBytes())
                assertEquals(incomingBefore, reconnectPublication(app.contentResolver, source, incoming))
                val descriptor = importPublicationProof(app, destination, operation, incomingObject, destinationRoot)
                Files.write(File(files, "import-descriptor-proof.txt").toPath(),
                    listOf("import-descriptor-v1", source.toString(), sourceRoot, destination.toString(), destinationRoot, *descriptor.toTypedArray())
                        .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII), CREATE_NEW)
                proof = listOf(challenge, Process.myPid().toString(), boot.toString(), operation, sha256(predecessor),
                    LibraryAncestryGrantWitness.fingerprint(before)).joinToString("\n", postfix = "\n")
            } }
        }
        assertEquals(expectedGrants, LibraryIndependentRootGrants.inventory(app))
        Files.write(File(files, "cold-import-issuing-proof.txt").toPath(), proof.toByteArray(Charsets.US_ASCII), CREATE_NEW)
    }

    @Test fun coldProcessReconnectsTheCompletedSelectedImport() {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val boot = requireSelectedImportBoot(app, args)
        val challenge = checkNotNull(args.getString("libraryImportChallenge"))
        val operation = checkNotNull(args.getString("librarySelectedImportOperation"))
        val writer = checkNotNull(args.getString("librarySelectedImportWriterPid")?.toIntOrNull())
        val issuingHash = checkNotNull(args.getString("librarySelectedImportIssuingPointer"))
        val startingGrants = checkNotNull(args.getString("librarySelectedImportPriorGrants"))
        check(listOf(challenge, operation).all { UUID.fromString(it).toString() == it } &&
            listOf(issuingHash, startingGrants).all { it.matches(Regex("[a-f0-9]{64}")) } &&
            writer > 0 && Process.myPid() != writer)
        val folder = settingsFixtureFolder()
        val witness = LibraryIndependentRootGrants
        val (destinationPath, sourcePath) = witness.paths(folder)
        val owned = witness.inventory(app)
        val destination = witness.spellings(destinationPath).single { owned[it.toString()] == (true to true) }
        check(witness.spellings(sourcePath).none { it.toString() in owned })
        val previous = owned - destination.toString()
        assertEquals(startingGrants, LibraryAncestryGrantWitness.fingerprint(previous))
        witness.refuseParentAccess(app, folder)
        val files = File(app.filesDir.canonicalFile, "library-import-cutover-$folder")
        val scratch = File(files, "scratch")
        check(files.isDirectory && files.canonicalFile == files && scratch.isDirectory && scratch.canonicalFile == scratch)
        assertEquals(listOf(challenge, writer.toString(), boot.toString(), operation, issuingHash, startingGrants),
            File(files, "cold-import-issuing-proof.txt").readLines(Charsets.US_ASCII))
        val pointer = File(files, "library-settings/active-library")
        assertEquals(issuingHash, sha256(pointer.readBytes()))
        val startup = AndroidLibraryStartup(isolatedFolderDeathContext(app, files))
        LibraryProviderMutationWitness.start().use { provider -> runBlocking {
            val issuing = startup.location(allowBootstrap = false).activation
            assertEquals(2L, issuing.number)
            assertEquals(AndroidLibraryStartup.SelectedMoveStatus.ImportInterrupted, startup.selectedMoveStatus(issuing))
            val adopted = startup.reconnectSelectedFolder(scratch, issuing, destination, allowImportRecovery = true)
            assertEquals(issuing.copy(number = 3L), adopted)
            assertEquals(operation, pointer.readLines()[4])
            val sealed = pointer.readBytes()
            assertEquals(adopted, startup.reconnectSelectedFolder(scratch, adopted, destination, allowSuccessor = false))
            assertArrayEquals(sealed, pointer.readBytes())
            assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, startup.selectedMoveStatus(adopted))
            assertTrue(provider.readAttemptCount() > 0)
            assertEquals(listOf(0, 0, 0), provider.counts())
        } }
        assertEquals(owned, witness.inventory(app))
        Files.write(File(files, "cold-import-adopted-proof.txt").toPath(),
            "$challenge\n${Process.myPid()}\n$boot\n$operation\n${sha256(pointer.readBytes())}\n".toByteArray(Charsets.US_ASCII), CREATE_NEW)
    }

    private fun requireSelectedImportBoot(app: Context, args: Bundle): Int {
        val boot = checkNotNull(args.getString("librarySelectedImportBoot")?.toIntOrNull())
        check(boot > 0 && Build.VERSION.SDK_INT == 28)
        assertEquals(boot, android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT))
        return boot
    }

    private fun importProofRoot(app: Context, tree: Uri): String =
        openImportProofDescriptor(app, tree, "").use { importDescriptorDirectory(it) }

    private fun openImportProofDescriptor(app: Context, tree: Uri, suffix: String): ParcelFileDescriptor {
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree) + suffix)
        return checkNotNull(app.contentResolver.openFileDescriptor(document, "r"))
    }

    private fun importDescriptorDirectory(held: ParcelFileDescriptor): String {
        val stat = Os.fstat(held.fileDescriptor)
        check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_dev >= 0 && stat.st_ino > 0 && stat.st_nlink > 0)
        val info = ByteArray(1025)
        val size = File("/proc/self/fdinfo/${held.fd}").inputStream().use { stream ->
            var used = 0
            while (used < info.size) {
                val count = stream.read(info, used, info.size - used)
                if (count == -1) break
                check(count > 0)
                used += count
            }
            used
        }
        check(size in 1..1024 && info[size - 1] == '\n'.code.toByte())
        val mount = String(info, 0, size, Charsets.US_ASCII).lineSequence().single { it.startsWith("mnt_id:") }
            .substringAfter(':').trim().toLong()
        check(mount > 0)
        return "$mount:${stat.st_dev}:${stat.st_ino}"
    }

    private fun importPublicationProof(app: Context, tree: Uri, operation: String, incoming: String, root: String): List<String> {
        check(UUID.fromString(operation).toString() == operation)
        return publicationDescriptorProof(app, tree, root, "merge-staging-$operation",
            listOf("catalogs/$operation.sqlite", "generations/$operation.complete", "objects/$incoming"))
    }

    private fun publicationDescriptorProof(app: Context, tree: Uri, root: String, stage: String, leaves: List<String>): List<String> {
        fun assertNamed(parent: ParcelFileDescriptor, name: String, child: ParcelFileDescriptor, directory: Boolean) {
            val nameStat = Os.lstat("/proc/self/fd/${parent.fd}/$name")
            val heldStat = Os.fstat(child.fileDescriptor)
            check((if (directory) OsConstants.S_ISDIR(nameStat.st_mode) else OsConstants.S_ISREG(nameStat.st_mode)) &&
                nameStat.st_dev == heldStat.st_dev && nameStat.st_ino == heldStat.st_ino &&
                nameStat.st_ino > 0 && (directory || heldStat.st_nlink == 1L))
        }
        return openImportProofDescriptor(app, tree, "").use { heldRoot ->
            check(importDescriptorDirectory(heldRoot) == root)
            openImportProofDescriptor(app, tree, "/$stage").use { stageDescriptor ->
                assertNamed(heldRoot, stage, stageDescriptor, true)
                listOf(importDescriptorDirectory(stageDescriptor)) + leaves.map { leaf ->
                        val name = leaf.substringBefore('/')
                        openImportProofDescriptor(app, tree, "/$name").use { parent ->
                            assertNamed(heldRoot, name, parent, true)
                            openImportProofDescriptor(app, tree, "/$leaf").use { file ->
                                assertNamed(parent, leaf.substringAfter('/'), file, false)
                                val node = Os.fstat(file.fileDescriptor)
                                "$leaf\t${importDescriptorDirectory(parent)}\t${node.st_dev}:${node.st_ino}"
                            }
                        }
                    }
            }
        }
    }

    @Test fun moveToEmptySelectedFolderRecoversWithoutPublishingAgain() {
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, bothWritable = true,
            emptyRight = true, verifiedTouchResult = true) { app, folder, trees, grants ->
            val (source, destination) = trees
            val files = File(app.filesDir.canonicalFile, "library-empty-move-$folder").apply { check(mkdir()) }
            val scope = isolatedFolderDeathContext(app, files)
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val pointer = File(files, "library-settings/active-library")
            LibraryProviderMutationWitness.start().use { provider -> runBlocking {
                val issuing = LibraryDescriptorAncestryWitness.seedRecipeEditBinding(scope, scratch, source)
                val startup = AndroidLibraryStartup(scope)
                val old = pointer.readBytes()
                val retained = reconnectPublication(app.contentResolver, source, pointer.readLines()[4])
                val empty = startup.prepareFolder(scratch, issuing, destination) as AndroidLibraryStartup.FolderPreview.Empty
                val interrupted = IOException("Interrupt the verified Move before pointer replacement")
                val failure = runCatching { startup.confirmEmptySelectedMove(scratch, empty, {}, { throw interrupted }) }.exceptionOrNull()
                assertSame(interrupted, failure)
                assertArrayEquals(old, pointer.readBytes())
                val afterWriter = provider.counts()
                assertTrue(afterWriter.all { it > 0 })
                val recoverable = startup.selectedMoveStatus(issuing) as AndroidLibraryStartup.SelectedMoveStatus.Recoverable
                val originalCounts = provider.readCounts()
                val freshStartup = AndroidLibraryStartup(scope)
                val adopted = freshStartup.recoverSelectedMove(scratch, issuing, recoverable.operation)
                assertEquals(issuing.copy(number = issuing.number + 1), adopted)
                val reads = provider.readCounts()
                assertTrue(reads.queries > originalCounts.queries && reads.fileOpens > originalCounts.fileOpens &&
                    reads.assetOpens > originalCounts.assetOpens)
                assertEquals(afterWriter, provider.counts())
                assertEquals(retained, reconnectPublication(app.contentResolver, source, String(old, Charsets.US_ASCII).lines()[4]))
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, freshStartup.selectedMoveStatus(checkNotNull(adopted)))
                assertEquals(null, freshStartup.recoverSelectedMove(scratch, adopted, recoverable.operation))
                assertEquals(grants + (source.toString() to (true to true)) + (destination.toString() to (true to true)),
                    LibraryIndependentRootGrants.inventory(app))
            } }
        }
    }

    @Test fun defaultWriterContentionDoesNotCacheSkippedStartupOrRetireAnOcrWake() = runBlocking {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val fixture = java.nio.file.Files.createTempDirectory(application.cacheDir.toPath(), "default-move-lane-").toFile()
        val files = File(fixture, "files").apply { check(mkdir()) }
        val databases = File(fixture, "databases").apply { check(mkdir()) }
        val scope = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getDatabasePath(name: String) = File(databases, name)
        }
        val services = ApplicationServices(scope, ApplicationImageBudget.create(64), SourceInput { error("No original was requested") })
        var graph: ApplicationImports? = null
        try {
            val issuing = AndroidLibraryStartup(scope).requireDefaultActivation()
            java.nio.channels.FileChannel.open(File(files, "library-selected-merge-v1.lock").toPath(),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    val refused = runCatching { services.imports().also { graph = it } }.exceptionOrNull() as RepositoryFailure
                    assertEquals(OperationErrorCode.STORAGE_FAILED, refused.error.code)
                    assertTrue(refused.error.retryable)
                    assertFalse(File(databases, "pristinepage.db").exists())
                }
                graph = services.imports()
                assertEquals(issuing, checkNotNull(graph).activation)
                val wake = app.pristinepage.ocr.ActivationBoundOcrWake(issuing, SavedOcrWork.Target(
                    app.pristinepage.data.model.PageId("aa000000-0000-4000-8000-000000000001"),
                    app.pristinepage.data.model.JobId("aa000000-0000-4000-8000-000000000002")))
                channel.lock().use {
                    val result = app.pristinepage.ocr.OcrPageDelivery.deliverBound(wake.encode()) {
                        services.recognizeDefaultOcrPage(it.activation, it.target) { _, _, _ -> error("OCR execution reached the runtime") }
                    }
                    assertEquals(app.pristinepage.ocr.OcrPageDelivery.Result.RETRY, result)
                }
            }
        } finally {
            graph?.close()
            check(fixture.deleteRecursively() && !fixture.exists())
        }
    }

    @Test fun defaultMoveToAnEmptyFilesFolderReopensTheSavedScanAndPreservesTheDefaultCopy() {
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, bothWritable = true,
            emptyRight = true, verifiedTouchResult = true) { app, folder, trees, grants ->
            val (untouched, destination) = trees
            val fixture = File(app.filesDir.canonicalFile, "library-default-empty-move-$folder").apply { check(mkdir()) }
            val files = File(fixture, "files").apply { check(mkdir()) }
            val databases = File(fixture, "databases").apply { check(mkdir()) }
            val scope = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
                override fun getDatabasePath(name: String) = File(databases, name)
            }
            val png = LibraryDefaultFolderExportProbe.originalPng()
            val reference = "content://fixture.documents/default-move-original"
            val services = ApplicationServices(scope, ApplicationImageBudget.create(64), SourceInput {
                check(it == reference)
                png.inputStream()
            })
            LibraryProviderMutationWitness.start().use { provider -> runBlocking {
                val graph = services.imports()
                val issuing = graph.activation
                val album = graph.store.documents.createDocument("Synthetic Default Move")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val page = graph.photoImports.importProviderReferences(listOf(reference), batch.parentId).single() as IngestResult.Committed
                val original = graph.store.committedSources.load(page.sourceId).file
                val old = graph.store.editablePages.load(album, page.pageId)
                val rotated = old.recipe.copy(geometry = (old.recipe.geometry as GeometryRecipe.None).copy(outputQuarterTurns = 1))
                assertTrue(graph.store.documents.saveRecipe(page.pageId, 1, rotated) is SaveRecipeResult.Saved)
                val preview = services.inspectLibraryFolder(issuing, destination) as AndroidLibraryStartup.FolderPreview.Empty
                val published = AtomicReference<AndroidLibraryStartup.Location>()
                services.confirmEmptyMove(issuing, preview, retainDestination = {}, deliver = published::set)
                val activation = checkNotNull(published.get()).activation
                assertEquals(issuing.copy(number = issuing.number + 1), activation)
                assertTrue(provider.counts().all { it > 0 })
                assertEquals(rotated, services.loadLibraryEditorPage(EditorIdentity(album, page.pageId, activation)).recipe)
                assertArrayEquals(png, original.readBytes())
                val counts = provider.counts()
                val returned = services.returnToDefaultLibrary(activation)
                assertEquals(issuing.copy(number = issuing.number + 2), returned)
                assertEquals(rotated, services.loadDefaultEditorPage(EditorIdentity(album, page.pageId, returned)).recipe)
                assertArrayEquals(png, original.readBytes())
                assertEquals(counts, provider.counts())
                assertEquals(grants + (untouched.toString() to (true to true)) + (destination.toString() to (true to true)),
                    LibraryIndependentRootGrants.inventory(app))
            } }
        }
    }

    @Test fun endsProcessBeforeAdoptingTheCompletedEmptyDefaultMove() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val app = instrument.targetContext.applicationContext
        val folder = settingsFixtureFolder()
        val boot = observedColdDefaultMoveBoot(app, args)
        val challenge = requireNotNull(args.getString("libraryEmptyMoveChallenge"))
        require(UUID.fromString(challenge).toString() == challenge)
        val proofRoot = File(app.filesDir.canonicalFile, "library-default-cold-empty-$folder")
        var preserveDestination = false
        retainedPicker.waitUntil(10_000) {
            retainedPicker.runOnUiThread {
                val host = retainedPicker.activity
                host.lifecycle.currentState == Lifecycle.State.RESUMED && host.hasWindowFocus()
            }
        }
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true,
            verifiedTouchResult = true, pickerCompose = retainedPicker, emptyLeft = true,
            retainWritableDestination = { preserveDestination }) { _, _, trees, baseline ->
            val destination = trees.single()
            val context = isolatedDefaultMoveContext(app, proofRoot, create = true)
            val scratch = File(context.filesDir, "scratch").apply { check(mkdir()) }
            val image = LibraryDefaultFolderExportProbe.originalPng()
            val storage = ApplicationServices(context, ApplicationImageBudget.create(64), SourceInput { image.inputStream() })
            val pointer = File(context.filesDir, "library-settings/active-library")
            LibraryProviderMutationWitness.start().use { provider -> runBlocking {
                val graph = storage.imports()
                val issuing = graph.activation
                assertEquals(1L, issuing.number)
                val before = pointer.readBytes()
                val album = graph.store.documents.createDocument("Synthetic cold Default Move")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val page = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/cold-default-move"),
                    batch.parentId).single() as IngestResult.Committed
                val original = graph.store.committedSources.load(page.sourceId).file
                val root = importProofRoot(app, destination)
                val preview = storage.inspectLibraryFolder(issuing, destination) as AndroidLibraryStartup.FolderPreview.Empty
                graph.store.moveDefaultToEmptyFolder(scratch, preview, retainDestination = { preserveDestination = true }) {
                    assertTrue(preserveDestination)
                    assertArrayEquals(before, pointer.readBytes())
                    assertArrayEquals(image, original.readBytes())
                    val move = File(context.filesDir, "library-empty-move-v1").listFiles()!!.single()
                    check(File(move, "move-empty.complete").isFile)
                    check(provider.counts().all { it > 0 })
                    assertEquals(baseline + (destination.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
                    val leaves = listOf("catalogs/${move.name}.sqlite", "generations/${move.name}.complete", "objects/${sha256(image)}")
                    val descriptors = (listOf(root) + publicationDescriptorProof(app, destination, root, "staging", leaves))
                        .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII)
                    Files.write(File(proofRoot, "cold-move-descriptors.txt").toPath(), descriptors, CREATE_NEW,
                        java.nio.file.StandardOpenOption.SYNC)
                    instrument.sendStatus(77, Bundle().apply {
                        putString("coldEmptyMoveChallenge", challenge)
                        putInt("coldEmptyMovePid", Process.myPid())
                        putInt("coldEmptyMoveBoot", boot)
                        putString("coldEmptyMoveOperation", move.name)
                        putString("coldEmptyMoveIssuing", sha256(before))
                        putString("coldEmptyMoveLibrary", issuing.libraryId)
                        putString("coldEmptyMoveRoot", root)
                        putString("coldEmptyMoveDescriptors", sha256(descriptors))
                        putString("coldEmptyMoveCatalogIdentity", "${album.value}/${page.pageId.value}/${page.sourceId.value}")
                        putString("coldEmptyMoveOriginal", original.parentFile!!.name)
                    })
                    // The checkpoint follows provider and receipt closure. Do not unwind into a second publication or the private swap.
                    Process.killProcess(Process.myPid())
                    java.util.concurrent.CountDownLatch(1).await()
                    error("The stopped Empty Move writer unexpectedly survived")
                }
            } }
        }
        error("The completed Empty Move did not stop before adoption")
    }

    @Test fun confirmedRetirementReclaimsOnlyTheDefaultOriginalAfterAnAcknowledgedMove() = verifyDefaultRetirement(frozen = false)

    @Test fun retirementRefusesAnOldOriginalStillPinnedByItsFrozenExport() = verifyDefaultRetirement(frozen = true)

    @Test fun interruptedRetirementKeepsTheExactPrivateCustodyCopy() = verifyDefaultRetirement(frozen = false, interrupted = true)

    @Test fun anyReclaimRecordRefusesRetirementBeforeSpendingTheLiveConfirmation() =
        verifyDefaultRetirement(frozen = false, checkReclaimLedger = true)

    private fun verifyDefaultRetirement(frozen: Boolean, interrupted: Boolean = false, checkReclaimLedger: Boolean = false) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val folder = settingsFixtureFolder()
        var preserveDestination = false
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true,
            verifiedTouchResult = true, pickerCompose = retainedPicker, emptyLeft = true, requireFocusedLaunch = true,
            retainWritableDestination = { preserveDestination }) { _, _, trees, baseline ->
            val destination = trees.single()
            val proofRoot = File(app.filesDir.canonicalFile, "library-default-retirement-$folder")
            val context = isolatedDefaultMoveContext(app, proofRoot, create = true)
            val image = LibraryDefaultFolderExportProbe.originalPng()
            val storage = ApplicationServices(context, ApplicationImageBudget.create(64), SourceInput { image.inputStream() })
            runBlocking {
                val graph = storage.imports()
                val issuing = graph.activation
                val album = graph.store.documents.createDocument("Synthetic Default retirement")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val page = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/default-retirement"),
                    batch.parentId).single() as IngestResult.Committed
                val original = graph.store.committedSources.load(page.sourceId).file
                val unrelated = File(original.parentFile, "unrelated-fixture").apply { writeText("keep this") }
                val database = context.getDatabasePath("pristinepage.db")
                if (frozen) {
                    val overview = graph.store.catalog.load(album)
                    val review = checkNotNull(AlbumExportReview.prepare(overview, null))
                    storage.generateDefaultAlbumExport(issuing, review, ExportSettings(ExportFormat.JPEG,
                        listOf(PageOutputSettings(page.pageId, OutputSpec(PixelSize(1, 1), RenderPurpose.EXPORT))), null,
                        AlbumJpegQuality.BALANCED.settings, emptyList(), AlbumExportScope(overview.document.title, listOf(1))), NamedExportRequest())
                    observeMatchedRoom(database) { db ->
                        db.rawQuery("SELECT ownerType FROM SourceReference WHERE sourceId=? AND ownerType='EXPORT_PAGE'",
                            arrayOf(page.sourceId.value)).use { cursor -> assertTrue(cursor.moveToFirst()) }
                    }
                }
                val move = storage.inspectLibraryFolder(issuing, destination) as AndroidLibraryStartup.FolderPreview.Empty
                var delivered: AndroidLibraryStartup.Location? = null
                storage.confirmEmptyMove(issuing, move, retainDestination = { preserveDestination = true }) { delivered = it }
                val selected = checkNotNull(delivered).activation
                val pointer = File(context.filesDir, "library-settings/active-library")
                val before = pointer.readBytes()
                val generation = pointer.readLines()[4]
                val publication = reconnectPublication(app.contentResolver, destination, generation)
                assertEquals(listOf(database.name), checkNotNull(database.parentFile?.list()).toList())
                val databaseBefore = database.readBytes()
                val seals = File(context.filesDir, "store/staging").walkTopDown().filter { it.name == "seal.json" }.toList()
                val seal = seals.single()
                val receipt = seal.readBytes()
                val beforeRetirement = listOf("pristinepage-default-retirement-before-v1", generation,
                    importProofRoot(app, destination), sha256(databaseBefore), sha256(receipt), checkNotNull(original.parentFile).name
                ).joinToString("\n", postfix = "\n")
                Files.write(File(proofRoot, "retirement-before.txt").toPath(), beforeRetirement.toByteArray(Charsets.US_ASCII),
                    CREATE_NEW, java.nio.file.StandardOpenOption.SYNC)
                val custody = File(context.filesDir, "library-default-retirement-v1/original.owner")
                val stopAtCustody = "Synthetic interruption after the original directory barrier"
                LibraryProviderMutationWitness.start {
                    if (interrupted && Files.notExists(original.toPath(), NOFOLLOW_LINKS) &&
                        Files.isRegularFile(custody.toPath(), NOFOLLOW_LINKS)
                    ) throw IOException(stopAtCustody)
                }.use { provider ->
                    if (frozen) {
                        val refusal = runCatching { storage.prepareDefaultRetirement(selected) }.exceptionOrNull() as? RepositoryFailure
                        assertEquals("library_default_source_pinned", refusal?.error?.safeMessageKey)
                        assertArrayEquals(image, original.readBytes())
                        assertFalse(File(context.filesDir, "library-default-retirement-v1").exists())
                    } else if (checkReclaimLedger) {
                        val review = storage.prepareDefaultRetirement(selected)
                        for ((state, wrongDocument) in listOf("INTENT" to false, "MOVED" to false, "INTENT" to true,
                            "MALFORMED" to false, "COMMITTED" to false)) {
                            seedRetirementReclaim(database, state, issuing, wrongDocument)
                            val injected = database.readBytes()
                            val refusal = runCatching { storage.retireDefaultOriginal(review) }.exceptionOrNull()
                            assertEquals("The old Default catalog contains unresolved ingest stage reclaim evidence", refusal?.message)
                            assertArrayEquals(injected, database.readBytes())
                            assertArrayEquals(image, original.readBytes())
                            assertArrayEquals(before, pointer.readBytes())
                            assertArrayEquals(receipt, seal.readBytes())
                            assertFalse(custody.parentFile?.exists() ?: true)
                            // Restore only the test-owned file's exact pre-injection bytes and original node. Reusing the same offer then proves refusal did not spend it.
                            java.io.RandomAccessFile(database, "rw").use {
                                it.write(databaseBefore)
                                it.setLength(databaseBefore.size.toLong())
                                it.fd.sync()
                            }
                        }
                        storage.retireDefaultOriginal(review)
                        assertTrue(Files.notExists(original.toPath(), NOFOLLOW_LINKS))
                    } else if (interrupted) {
                        val review = storage.prepareDefaultRetirement(selected)
                        val refusal = runCatching { storage.retireDefaultOriginal(review) }.exceptionOrNull()
                        assertEquals(stopAtCustody, refusal?.message)
                        assertTrue(Files.notExists(original.toPath(), NOFOLLOW_LINKS))
                        assertArrayEquals(image, custody.readBytes())
                        assertTrue(Files.notExists(File(custody.parentFile, "retirement.complete").toPath(), NOFOLLOW_LINKS))
                        assertEquals(AndroidLibraryStartup.DefaultCopyStatus.Unconfirmed, AndroidLibraryStartup(context).location().defaultCopy)
                        assertTrue(runCatching { storage.returnToDefaultLibrary(selected) }.isFailure)
                    } else {
                        showRetirementSettings(context, storage, selected) {
                            retainedPicker.onNodeWithTag("library-storage-review-retirement").assertIsEnabled().performClick()
                            retainedPicker.waitUntil(30_000) {
                                retainedPicker.onAllNodes(hasTestTag("library-storage-confirm-retirement")).fetchSemanticsNodes().size == 1
                            }
                            assertArrayEquals(image, original.readBytes())
                            assertArrayEquals(before, pointer.readBytes())
                            retainedPicker.onNodeWithTag("library-storage-confirm-retirement").assertIsEnabled().performClick()
                            val removed = context.getString(R.string.library_default_original_removed)
                            retainedPicker.waitUntil(45_000) {
                                retainedPicker.onAllNodes(hasText(removed)).fetchSemanticsNodes().size == 1
                            }
                            retainedPicker.onNodeWithText(removed).assertIsDisplayed()
                            retainedPicker.onNodeWithTag("library-storage-use-default").assertDoesNotExist()
                        }
                        assertTrue(Files.notExists(original.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        assertTrue(runCatching { storage.returnToDefaultLibrary(selected) }.isFailure)
                    }
                    assertEquals(listOf(0, 0, 0), provider.counts())
                }
                assertEquals("keep this", unrelated.readText())
                assertArrayEquals(databaseBefore, database.readBytes())
                assertArrayEquals(receipt, seal.readBytes())
                assertArrayEquals(before, pointer.readBytes())
                assertEquals(publication, reconnectPublication(app.contentResolver, destination, generation))
                val treeId = DocumentsContract.getTreeDocumentId(destination)
                val payload = DocumentsContract.buildDocumentUriUsingTree(destination, "$treeId/objects/${sha256(image)}")
                java.io.DataInputStream(checkNotNull(app.contentResolver.openInputStream(payload))).use { input ->
                    assertArrayEquals(image, ByteArray(image.size).also(input::readFully))
                    assertEquals(-1, input.read())
                }
                assertEquals(page.sourceId, storage.loadLibraryEditorPage(EditorIdentity(album, page.pageId, selected)).sourceId)
                assertEquals(selected, AndroidLibraryStartup(context).location().activation)
                assertEquals(baseline + (destination.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
            }
        }
    }

    private fun seedRetirementReclaim(database: File, state: String, issuing: LibraryActivation, wrongDocument: Boolean) {
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { sql ->
            assertEquals(9, sql.version)
            val generation = when (state) {
                "COMMITTED" -> 3
                "MOVED" -> 2
                else -> 1
            }
            sql.execSQL("""INSERT INTO IngestStageReclaim(reclaimId,formatVersion,libraryId,activation,storeRootKey,ingestTransactionId,
                ingestAttempt,itemId,documentId,stageRole,binding,bindingSha256,state,generation,reservedAt,movedAt,movedWitness,committedAt)
                SELECT ?,1,?,?,?,t.transactionId,t.attempt,i.sessionId,coalesce(?,i.documentId),'COMMITTED_INGEST_ORIGINAL_PART',
                    X'00',?,?,?,0,?,?,? FROM FileTransaction t JOIN ImportSession i ON i.transactionId=t.transactionId
                WHERE t.kind='INGEST' AND t.state='COMMITTED'""",
                arrayOf(UUID.randomUUID().toString(), issuing.libraryId, issuing.number, "a".repeat(64),
                    UUID.randomUUID().toString().takeIf { wrongDocument }, "b".repeat(64), state, generation,
                    0.takeIf { generation > 1 }, byteArrayOf(1).takeIf { generation > 1 }, 0.takeIf { generation == 3 }))
            sql.rawQuery("SELECT count(*) FROM IngestStageReclaim", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
        }
        assertEquals(listOf(database.name), checkNotNull(database.parentFile?.list()).toList())
    }

    private fun showRetirementSettings(
        context: Context, storage: ApplicationServices, selected: LibraryActivation, verify: () -> Unit,
    ) {
        val store = ViewModelStore()
        val owner = retainedPicker.runOnUiThread {
            val factory = object : ViewModelProvider.Factory {
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = checkNotNull(modelClass.cast(
                    if (modelClass == LibraryStorageViewModel::class.java) LibraryStorageViewModel(context, storage) {}
                    else LibraryBackupViewModel(storage),
                ))
            }
            val models = ViewModelProvider(store, factory)
            val settings = models[LibraryStorageViewModel::class.java]
            val backup = models[LibraryBackupViewModel::class.java].session
            retainedPicker.activity.setContent {
                MaterialTheme { LibraryStorageSettings(settings, backup, selected) }
            }
            settings
        }
        try {
            retainedPicker.waitUntil(25_000) { owner.state.value.moveStatus == AndroidLibraryStartup.SelectedMoveStatus.Clear }
            verify()
        } finally {
            retainedPicker.runOnUiThread { store.clear() }
        }
    }

    @Test fun coldProcessReadsTheCompletedEmptyDefaultMove() {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val boot = observedColdDefaultMoveBoot(app, args)
        val writtenBoot = requireNotNull(args.getString("libraryEmptyMoveIssuingBoot")?.toIntOrNull())
        val writer = requireNotNull(args.getString("libraryEmptyMoveWriterPid")?.toIntOrNull())
        val operation = requireNotNull(args.getString("libraryEmptyMoveOperation"))
        val library = requireNotNull(args.getString("libraryExpectedDefaultId"))
        val priorPointer = requireNotNull(args.getString("libraryEmptyMoveIssuingPointer"))
        check(writer > 0 && writtenBoot in 1..boot && (writtenBoot < boot || writer != Process.myPid()))
        check(listOf(operation, library).all { UUID.fromString(it).toString() == it } && priorPointer.matches(Regex("[a-f0-9]{64}")))
        val folder = settingsFixtureFolder()
        val proofRoot = File(app.filesDir.canonicalFile, "library-default-cold-empty-$folder")
        val readback = File(proofRoot, "cold-move-readback.txt").toPath()
        check(Files.notExists(readback, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        val context = isolatedDefaultMoveContext(app, proofRoot, create = false)
        val startup = AndroidLibraryStartup(context)
        val services = ApplicationServices(context, ApplicationImageBudget.create(64), SourceInput { error("Recovery must never reopen the ingest input") })
        val pointer = File(context.filesDir, "library-settings/active-library")
        val absentLegacySource = args.getString("libraryEmptyMoveLegacyAbsentRoot") == "true"
        val storeRoot = File(context.filesDir, "store").toPath()
        val attempt = File(context.filesDir, "library-empty-move-v1/$operation")
        val retained = if (absentLegacySource) {
            assertEquals("The legacy fixture must recover on its issuing boot", writtenBoot, boot)
            assertTrue(Files.notExists(storeRoot, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            listOf("move-empty.intent", "move-empty.complete", "catalog.sqlite").associateWith { sha256(File(attempt, it).readBytes()) }
        } else emptyMap()
        val issuing = LibraryActivation(library, 1)
        val grants = LibraryIndependentRootGrants.inventory(app)
        LibraryIndependentRootGrants.spellings(LibraryIndependentRootGrants.paths(folder).first())
            .single { grants[it.toString()] == (true to true) }
        assertEquals(priorPointer, sha256(pointer.readBytes()))
        LibraryProviderMutationWitness.start().use { provider -> runBlocking {
            assertEquals(issuing, services.storageLocation().activation)
            if (boot == writtenBoot) {
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Recoverable(operation, canKeepDefault = true),
                    startup.selectedMoveStatus(issuing))
                val adopted = requireNotNull(services.recoverSelectedMove(issuing, operation))
                assertEquals(issuing.copy(number = 2), adopted)
                assertEquals(adopted, services.storageLocation().activation)
                assertEquals(operation, pointer.readLines()[4])
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, startup.selectedMoveStatus(adopted))
                assertTrue(provider.readAttemptCount() > 0)
                if (absentLegacySource) {
                    assertTrue(Files.notExists(storeRoot, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    for ((leaf, digest) in retained) assertEquals(digest, sha256(File(attempt, leaf).readBytes()))
                }
            } else {
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.DefaultRetained(operation), startup.selectedMoveStatus(issuing))
                val refusal = runCatching { services.recoverSelectedMove(issuing, operation) }.exceptionOrNull()
                assertTrue(refusal is IOException && refusal.message == "The retained Move cannot be completed on this boot")
                assertEquals(AndroidLibraryStartup.SelectedMoveStatus.DefaultRetained(operation), startup.selectedMoveStatus(issuing))
                assertEquals(priorPointer, sha256(pointer.readBytes()))
                assertEquals(0, provider.readAttemptCount())
            }
            assertEquals(listOf(0, 0, 0), provider.counts())
        } }
        assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
        Files.write(readback, "$boot\n${Process.myPid()}\n$operation\n${sha256(pointer.readBytes())}\n"
            .toByteArray(Charsets.US_ASCII), CREATE_NEW)
    }

    private fun observedColdDefaultMoveBoot(app: Context, args: Bundle, argument: String = "libraryColdEmptyMoveBoot"): Int {
        val boot = requireNotNull(args.getString(argument)?.toIntOrNull())
        check(boot > 0 && Build.VERSION.SDK_INT == 28)
        assertEquals(boot, android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT))
        return boot
    }

    private fun isolatedDefaultMoveContext(app: Context, root: File, create: Boolean): Context {
        val files = File(root, "files")
        val databases = File(root, "databases")
        if (create) check(root.mkdir() && files.mkdir() && databases.mkdir())
        check(listOf(root, files, databases).all { it.isDirectory && it.canonicalFile == it })
        return object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getDatabasePath(name: String) = File(databases, name)
        }
    }

    @Test fun endsProcessBeforeAdoptingTheCompletedPopulatedDefaultMove() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val app = instrumentation.targetContext.applicationContext
        val boot = observedColdDefaultMoveBoot(app, args, "libraryColdPopulatedMoveBoot")
        val challenge = requireNotNull(args.getString("libraryPopulatedMoveChallenge"))
        val predecessor = requireNotNull(args.getString("libraryDestinationPredecessor"))
        val predecessorMarker = requireNotNull(args.getString("libraryDestinationPredecessorMarkerSha256"))
        require(listOf(challenge, predecessor).all { UUID.fromString(it).toString() == it })
        require(predecessorMarker.matches(Regex("[a-f0-9]{64}")))
        val folder = settingsFixtureFolder()
        val proofRoot = File(app.filesDir.canonicalFile, "library-default-cold-populated-$folder")
        val context = isolatedDefaultMoveContext(app, proofRoot, create = true)
        val scratch = File(context.filesDir, "scratch").apply { check(mkdir()) }
        val image = LibraryDefaultFolderExportProbe.originalPng()
        val services = ApplicationServices(context, ApplicationImageBudget.create(64), SourceInput { image.inputStream() })
        val pointer = File(context.filesDir, "library-settings/active-library")
        var preserveDestination = false
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true,
            verifiedTouchResult = true, requireFocusedLaunch = true, pickerCompose = retainedPicker,
            retainWritableDestination = { preserveDestination }) { _, _, trees, baseline ->
            val destination = trees.single()
            val expectedGrants = baseline + (destination.toString() to (true to true))
            LibraryProviderMutationWitness.start().use { provider -> runBlocking {
                val graph = services.imports()
                val issuing = graph.activation
                assertEquals(1L, issuing.number)
                val before = pointer.readBytes()
                val album = graph.store.documents.createDocument("Saved in Default before Move")
                val batch = graph.store.imports.beginImport(album, 1, null)
                val page = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/default-populated-move"),
                    batch.parentId).single() as IngestResult.Committed
                val original = graph.store.committedSources.load(page.sourceId).file
                val originalNode = coldPopulatedMoveOriginal(original, image)
                val root = importProofRoot(app, destination)
                val baselinePublication = reconnectPublication(app.contentResolver, destination, predecessor)
                assertEquals(predecessorMarker, baselinePublication.first().third)
                val verified = AndroidLibraryTreeRead(context, scratch).verify(destination)
                assertEquals(predecessor, verified.generationId)
                assertEquals(listOf(1, 1), listOf(verified.albums, verified.scans))
                assertTrue(issuing.libraryId != verified.libraryId)
                val existing = services.inspectLibraryFolder(issuing, destination) as AndroidLibraryStartup.FolderPreview.Existing
                assertEquals(listOf(1, 1), listOf(existing.token.albums, existing.token.scans))
                val review = AndroidLibraryStartup(context).prepareDefaultPopulatedMove(existing.token)
                graph.store.moveDefaultToPopulatedFolder(scratch, review, retainDestination = { preserveDestination = true }) {
                    assertTrue(preserveDestination)
                    assertEquals(boot, observedColdDefaultMoveBoot(app, args, "libraryColdPopulatedMoveBoot"))
                    assertArrayEquals(before, pointer.readBytes())
                    assertEquals(originalNode, coldPopulatedMoveOriginal(original, image))
                    assertEquals(expectedGrants, LibraryIndependentRootGrants.inventory(app))
                    assertTrue(provider.counts().all { it > 0 })
                    assertEquals(baselinePublication, reconnectPublication(app.contentResolver, destination, predecessor))
                    val move = File(context.filesDir, "library-default-populated-move-v1").listFiles()!!.single()
                    val operation = move.name
                    check(UUID.fromString(operation).toString() == operation && operation != predecessor)
                    val completion = coldPopulatedMoveCompletion(move)
                    val settings = checkNotNull(pointer.parentFile)
                    val pending = settings.listFiles()!!.single {
                        it.name.matches(Regex("\\.active-library-[0-9]{1,20}\\.pending"))
                    }.readBytes()
                    val marker = File(settings, "folder-verifications/$operation-$operation").readBytes()
                    assertEquals(listOf("pristinepage-library-v1", verified.libraryId, operation, predecessor),
                        marker.toString(Charsets.US_ASCII).lineSequence().take(4).toList())
                    val publication = reconnectPublication(app.contentResolver, destination, operation)
                    assertEquals(sha256(marker), publication.first().third)
                    val leaves = listOf("catalogs/$operation.sqlite", "generations/$operation.complete", "objects/${sha256(image)}")
                    val descriptors = (listOf(root) + publicationDescriptorProof(app, destination, root, "merge-staging-$operation", leaves))
                        .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII)
                    Files.write(File(proofRoot, "cold-move-descriptors.txt").toPath(), descriptors, CREATE_NEW,
                        java.nio.file.StandardOpenOption.SYNC)
                    val fields = linkedMapOf(
                        "Challenge" to challenge, "Pid" to Process.myPid().toString(), "Boot" to boot.toString(),
                        "Operation" to operation, "Issuing" to sha256(before), "Library" to issuing.libraryId,
                        "Tree" to destination.toString(), "Root" to root, "Predecessor" to predecessor,
                        "DestinationLibrary" to verified.libraryId, "CatalogIdentity" to "${album.value}/${page.pageId.value}/${page.sourceId.value}",
                        "Original" to original.parentFile!!.name, "OriginalNode" to originalNode,
                        "Descriptors" to sha256(descriptors), "Completion" to sha256(completion), "PendingPointer" to sha256(pending),
                        "PredecessorPublication" to coldPopulatedMovePublication(baselinePublication),
                        "ChildPublication" to coldPopulatedMovePublication(publication),
                        "Grants" to LibraryAncestryGrantWitness.fingerprint(expectedGrants),
                    )
                    val proof = fields.entries.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" }
                        .toByteArray(Charsets.US_ASCII)
                    Files.write(File(proofRoot, "cold-move-issuing.txt").toPath(), proof, CREATE_NEW,
                        java.nio.file.StandardOpenOption.SYNC)
                    instrumentation.sendStatus(78, Bundle().apply {
                        fields.forEach { (key, value) -> putString("coldPopulatedMove$key", value) }
                        putString("coldPopulatedMoveProof", sha256(proof))
                    })
                    // The writer's provider scopes and completion record are closed. The separate adoption check still holds its read-only root; end the process without unwinding into pointer replacement.
                    Process.killProcess(Process.myPid())
                    CountDownLatch(1).await()
                    error("The stopped populated Move writer unexpectedly survived")
                }
            } }
        }
        error("The completed populated Move did not stop before adoption")
    }

    @Test fun coldProcessReadsTheCompletedPopulatedDefaultMove() {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val boot = observedColdDefaultMoveBoot(app, args, "libraryColdPopulatedMoveBoot")
        val folder = settingsFixtureFolder()
        val proofRoot = File(app.filesDir.canonicalFile, "library-default-cold-populated-$folder")
        val context = isolatedDefaultMoveContext(app, proofRoot, create = false)
        val proofFile = File(proofRoot, "cold-move-issuing.txt")
        check(Files.isRegularFile(proofFile.toPath(), NOFOLLOW_LINKS) && proofFile.length() in 1..4096)
        val proof = proofFile.readBytes()
        val proofHash = sha256(proof)
        assertEquals(requireNotNull(args.getString("libraryPopulatedMoveWriterProof")), proofHash)
        val text = proof.toString(Charsets.US_ASCII)
        check(text.endsWith('\n'))
        val rows = text.dropLast(1).split('\n')
        val fields = rows.associate {
            val (key, value) = it.split('=', limit = 2)
            key to value
        }
        check(fields.size == rows.size)
        assertEquals(requireNotNull(args.getString("libraryPopulatedMoveChallenge")), fields.getValue("Challenge"))
        assertEquals(boot.toString(), fields.getValue("Boot"))
        val writer = fields.getValue("Pid").toInt()
        check(writer > 0 && writer != Process.myPid())
        val operation = fields.getValue("Operation")
        val predecessor = fields.getValue("Predecessor")
        val (album, page, source) = fields.getValue("CatalogIdentity").split('/')
        val blob = fields.getValue("Original")
        check(listOf(operation, predecessor, album, page, source, blob).all { UUID.fromString(it).toString() == it })
        val destination = Uri.parse(fields.getValue("Tree"))
        val grants = LibraryIndependentRootGrants.inventory(app)
        val targetPath = LibraryIndependentRootGrants.paths(folder).first()
        check(destination in LibraryIndependentRootGrants.spellings(targetPath))
        assertEquals(true to true, grants[destination.toString()])
        assertEquals(fields.getValue("Grants"), LibraryAncestryGrantWitness.fingerprint(grants))
        LibraryIndependentRootGrants.refuseParentAccess(app, folder)
        val pointer = File(context.filesDir, "library-settings/active-library")
        val move = File(context.filesDir, "library-default-populated-move-v1").listFiles()!!.single()
        assertEquals(operation, move.name)
        val completion = coldPopulatedMoveCompletion(move)
        assertEquals(fields.getValue("Completion"), sha256(completion))
        val original = File(context.filesDir, "store/sources/$blob/original.bin")
        val image = LibraryDefaultFolderExportProbe.originalPng()
        fun requireCopies() {
            assertEquals(fields.getValue("OriginalNode"), coldPopulatedMoveOriginal(original, image))
            assertEquals(fields.getValue("Root"), importProofRoot(app, destination))
            assertEquals(fields.getValue("PredecessorPublication"),
                coldPopulatedMovePublication(reconnectPublication(app.contentResolver, destination, predecessor)))
            assertEquals(fields.getValue("ChildPublication"),
                coldPopulatedMovePublication(reconnectPublication(app.contentResolver, destination, operation)))
        }
        val issuing = LibraryActivation(fields.getValue("Library"), 1)
        val expected = LibraryActivation(fields.getValue("DestinationLibrary"), 2)
        check(issuing.libraryId != expected.libraryId)
        val services = ApplicationServices(context, ApplicationImageBudget.create(64),
            SourceInput { error("Recovery must never reopen the ingest input") })
        val readback = File(proofRoot, "cold-move-readback.txt").toPath()
        check(Files.notExists(readback, NOFOLLOW_LINKS))
        assertEquals(fields.getValue("Issuing"), sha256(pointer.readBytes()))
        requireCopies()
        // Consume the reader admission before invoking recovery, even if the instrumentation later fails to deliver its result.
        Files.write(File(proofRoot, "cold-move-reader-started.txt").toPath(),
            "$boot\n${Process.myPid()}\n$operation\n$proofHash\n".toByteArray(Charsets.US_ASCII), CREATE_NEW,
            java.nio.file.StandardOpenOption.SYNC)
        val ack = File(move, "move-default-populated.ack")
        LibraryProviderMutationWitness.start().use { provider -> runBlocking {
            val startup = AndroidLibraryStartup(context)
            val location = services.existingStorageLocation()
            assertEquals(issuing, location.activation)
            assertTrue(location.folderLabel == null)
            assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Recoverable(operation, canKeepDefault = true),
                startup.selectedMoveStatus(issuing))
            val readsBefore = provider.readAttemptCount()
            assertEquals(expected, services.recoverSelectedMove(issuing, operation))
            assertTrue(provider.readAttemptCount() > readsBefore)
            val adopted = services.existingStorageLocation()
            assertEquals(expected, adopted.activation)
            assertTrue(adopted.folderLabel != null && !adopted.needsReconnect)
            assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, startup.selectedMoveStatus(expected))
            assertEquals(fields.getValue("PendingPointer"), sha256(pointer.readBytes()))
            val reopened = services.loadLibraryAlbum(expected, DocumentId(album)).pages.single()
            assertEquals(page, reopened.pageId.value)
            assertEquals(source, reopened.sourceId.value)
            val child = AndroidLibraryTreeRead(context, File(context.filesDir, "scratch")).verify(destination)
            assertEquals(operation, child.generationId)
            assertEquals(expected.libraryId, child.libraryId)
            assertEquals(listOf(2, 2), listOf(child.albums, child.scans))
            assertEquals(listOf(0, 0, 0), provider.counts())
        } }
        val expectedAck = "pristinepage-default-populated-move-adopted-v1\n${sha256(completion)}\n${expected.number}\n"
            .toByteArray(Charsets.US_ASCII)
        assertArrayEquals(expectedAck, ack.readBytes())
        assertEquals(fields.getValue("Completion"), sha256(File(move, "move-default-populated.complete").readBytes()))
        requireCopies()
        assertEquals(grants, LibraryIndependentRootGrants.inventory(app))
        assertEquals(boot, observedColdDefaultMoveBoot(app, args, "libraryColdPopulatedMoveBoot"))
        Files.write(readback, "$boot\n${Process.myPid()}\n$operation\n${sha256(pointer.readBytes())}\n"
            .toByteArray(Charsets.US_ASCII), CREATE_NEW, java.nio.file.StandardOpenOption.SYNC)
    }

    private fun coldPopulatedMoveCompletion(move: File): ByteArray {
        val intent = File(move, "move-default-populated.intent").readBytes()
        val expected = "pristinepage-default-populated-move-complete-v1\n${move.name}\n${sha256(intent)}\n"
            .toByteArray(Charsets.US_ASCII)
        val completion = File(move, "move-default-populated.complete").readBytes()
        assertArrayEquals(expected, completion)
        assertTrue(Files.notExists(File(move, "move-default-populated.ack").toPath(), NOFOLLOW_LINKS))
        return completion
    }

    private fun coldPopulatedMoveOriginal(original: File, expected: ByteArray): String {
        val node = Os.lstat(original.path)
        check(OsConstants.S_ISREG(node.st_mode) && node.st_size == expected.size.toLong() && node.st_ino > 0)
        assertArrayEquals(expected, original.readBytes())
        return "${node.st_dev}:${node.st_ino}"
    }

    private fun coldPopulatedMovePublication(publication: List<Triple<Long, Long, String>>): String =
        sha256(publication.joinToString("\n", postfix = "\n") {
            (device, inode, hash) -> "$device:$inode:$hash"
        }.toByteArray(Charsets.US_ASCII))

    @Test fun defaultMoveToPopulatedFilesFolderRecoversWithoutReplayingTheWriter() {
        val predecessor = UUID.fromString(requireNotNull(
            InstrumentationRegistry.getArguments().getString("libraryDestinationPredecessor"))).toString()
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true,
            verifiedTouchResult = true) { app, folder, trees, grants ->
            val destination = trees.single()
            val owned = Files.createTempDirectory(app.filesDir.canonicalFile.toPath(), "default-populated-move-").toFile()
            val files = File(owned, "files").apply { check(mkdir()) }
            val databases = File(owned, "databases").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
                override fun getDatabasePath(name: String) = File(databases, name)
            }
            val scratch = File(files, "move-scratch").apply { check(mkdir()) }
            val image = LibraryDefaultFolderExportProbe.originalPng()
            val services = ApplicationServices(isolated, ApplicationImageBudget.create(64), SourceInput { image.inputStream() })
            val startup = AndroidLibraryStartup(isolated)
            try {
                runBlocking { services.imports().use { graph ->
                    val issuing = graph.activation
                    val album = graph.store.documents.createDocument("Saved in Default before Move")
                    val batch = graph.store.imports.beginImport(album, 1, null)
                    val page = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/default-populated-move"),
                        batch.parentId).single() as IngestResult.Committed
                    val original = graph.store.committedSources.load(page.sourceId).file
                    val existing = services.inspectLibraryFolder(issuing, destination) as AndroidLibraryStartup.FolderPreview.Existing
                    val review = startup.prepareDefaultPopulatedMove(existing.token)
                    val parent = reconnectPublication(app.contentResolver, destination, predecessor)
                    val pointer = File(files, "library-settings/active-library")
                    val before = pointer.readBytes()
                    val interrupted = IOException("Stop before the Default populated Move pointer replacement")
                    val expectedGrants = grants + (destination.toString() to (true to true))
                    LibraryProviderMutationWitness.start().use { provider ->
                        assertSame(interrupted, runCatching {
                            graph.store.moveDefaultToPopulatedFolder(scratch, review, {}, beforePointerReplace = { throw interrupted })
                        }.exceptionOrNull())
                        assertArrayEquals(before, pointer.readBytes())
                        assertArrayEquals(image, original.readBytes())
                        val status = startup.selectedMoveStatus(issuing) as AndroidLibraryStartup.SelectedMoveStatus.Recoverable
                        assertTrue(status.canKeepDefault)
                        val publication = reconnectPublication(app.contentResolver, destination, status.operation)
                        val writes = provider.counts()
                        assertTrue(writes.all { it > 0 })
                        val originalIdentity = Os.stat(original.path).let { it.st_dev to it.st_ino }
                        java.io.RandomAccessFile(original, "rw").use { file ->
                            assertEquals(image.size.toLong(), file.length())
                            assertEquals(image[0].toInt() and 255, file.readUnsignedByte())
                            try {
                                file.seek(0)
                                file.writeByte(image[0].toInt().xor(1))
                                file.fd.sync()
                                // A closed destination is not permission to adopt after the issuing original's bytes change.
                                val refusal = runCatching { services.recoverSelectedMove(issuing, status.operation) }.exceptionOrNull()
                                assertTrue(refusal is IOException)
                                assertArrayEquals(before, pointer.readBytes())
                                assertEquals(writes, provider.counts())
                                assertEquals(publication, reconnectPublication(app.contentResolver, destination, status.operation))
                                assertEquals(parent, reconnectPublication(app.contentResolver, destination, predecessor))
                                assertEquals(expectedGrants, LibraryIndependentRootGrants.inventory(app))
                            } finally {
                                file.seek(0)
                                file.writeByte(image[0].toInt())
                                file.fd.sync()
                            }
                        }
                        assertEquals(originalIdentity, Os.stat(original.path).let { it.st_dev to it.st_ino })
                        assertArrayEquals(image, original.readBytes())
                        val adopted = checkNotNull(services.recoverSelectedMove(issuing, status.operation))
                        assertEquals(issuing.number + 1, adopted.number)
                        assertTrue(issuing.libraryId != adopted.libraryId)
                        assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, startup.selectedMoveStatus(adopted))
                        assertEquals(page.pageId, services.loadLibraryAlbum(adopted, album).pages.single().pageId)
                        assertEquals(publication, reconnectPublication(app.contentResolver, destination, status.operation))
                        assertEquals(parent, reconnectPublication(app.contentResolver, destination, predecessor))
                        assertEquals(writes, provider.counts())
                        assertEquals(expectedGrants, LibraryIndependentRootGrants.inventory(app))
                    }
                    LibraryIndependentRootGrants.refuseParentAccess(app, folder)
                    val adopted = services.storageLocation().activation
                    val returned = services.returnToDefaultLibrary(adopted)
                    assertEquals(issuing.copy(number = issuing.number + 2), returned)
                    services.imports().use {
                        assertEquals(page.pageId, services.loadLibraryAlbum(returned, album).pages.single().pageId)
                    }
                    assertArrayEquals(image, original.readBytes())
                } }
            } finally {
                check(owned.deleteRecursively() && !owned.exists()) { "The isolated Default populated Move fixture remained open" }
            }
        }
    }

    @Test fun defaultEditAfterInterruptedMoveCanKeepBothCopiesWithoutReplayingTheWriter() {
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, bothWritable = true,
            emptyRight = true, verifiedTouchResult = true) { app, folder, trees, grants ->
            val (untouched, destination) = trees
            val fixture = File(app.filesDir.canonicalFile, "library-default-keep-$folder").apply { check(mkdir()) }
            val files = File(fixture, "files").apply { check(mkdir()) }
            val databases = File(fixture, "databases").apply { check(mkdir()) }
            val scope = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
                override fun getDatabasePath(name: String) = File(databases, name)
            }
            val services = ApplicationServices(scope, ApplicationImageBudget.create(64), SourceInput {
                LibraryDefaultFolderExportProbe.originalPng().inputStream()
            })
            val scratch = File(files, "move-scratch").apply { check(mkdir()) }
            val pointer = File(files, "library-settings/active-library")
            LibraryProviderMutationWitness.start().use { provider -> runBlocking {
                services.imports().use { graph ->
                    val issuing = graph.activation
                    val album = graph.store.documents.createDocument("Synthetic Move recovery")
                    val batch = graph.store.imports.beginImport(album, 1, null)
                    val page = graph.photoImports.importProviderReferences(listOf("content://fixture.documents/move-keep"), batch.parentId)
                        .single() as IngestResult.Committed
                    val original = graph.store.committedSources.load(page.sourceId).file
                    val originalBytes = original.readBytes()
                    val old = pointer.readBytes()
                    val preview = services.inspectLibraryFolder(issuing, destination) as AndroidLibraryStartup.FolderPreview.Empty
                    val interrupted = IOException("Stop before Default Move pointer publication")
                    val failure = runCatching {
                        graph.store.moveDefaultToEmptyFolder(scratch, preview, {}, beforePointerReplace = { throw interrupted })
                    }.exceptionOrNull()
                    assertSame(interrupted, failure)
                    assertArrayEquals(old, pointer.readBytes())
                    val startup = AndroidLibraryStartup(scope)
                    val pending = startup.selectedMoveStatus(issuing) as AndroidLibraryStartup.SelectedMoveStatus.Recoverable
                    assertTrue(pending.canKeepDefault)
                    val publication = reconnectPublication(app.contentResolver, destination, pending.operation)
                    val providerWrites = provider.counts()
                    assertTrue(providerWrites.all { it > 0 })
                    val saved = graph.store.editablePages.load(album, page.pageId)
                    val changed = saved.recipe.copy(geometry = (saved.recipe.geometry as GeometryRecipe.None).copy(outputQuarterTurns = 1))
                    assertTrue(services.saveDefaultEditorPage(EditorIdentity(album, page.pageId, issuing), saved.recipeRevision, changed) is SaveRecipeResult.Saved)
                    assertTrue(runCatching { services.recoverSelectedMove(issuing, pending.operation) }.isFailure)
                    assertArrayEquals(old, pointer.readBytes())
                    val reads = provider.readAttemptCount()
                    services.keepDefaultAfterMove(issuing, pending.operation)
                    assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Clear, AndroidLibraryStartup(scope).selectedMoveStatus(issuing))
                    assertTrue(runCatching { services.recoverSelectedMove(issuing, pending.operation) }.isFailure)
                    assertEquals(reads, provider.readAttemptCount())
                    assertEquals(providerWrites, provider.counts())
                    assertEquals(changed, graph.store.editablePages.load(album, page.pageId).recipe)
                    assertArrayEquals(old, pointer.readBytes())
                    assertArrayEquals(originalBytes, original.readBytes())
                    assertEquals(publication, reconnectPublication(app.contentResolver, destination, pending.operation))
                    assertEquals(grants + (untouched.toString() to (true to true)) + (destination.toString() to (true to true)),
                        LibraryIndependentRootGrants.inventory(app))
                }
            } }
        }
    }

    @Test fun coldSettingsRecoversTheExactCompletedMoveWithoutWriting() {
        val compose = if (runnerOwnsMoveActivity()) ownedMain else this.compose
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as PristinePageApplication
        val args = InstrumentationRegistry.getArguments()
        val operation = requireNotNull(args.getString("libraryMoveDeathOperation"))
        val previousPid = requireNotNull(args.getString("libraryMoveDeathPreviousPid")?.toIntOrNull())
        val destinationId = requireNotNull(args.getString("libraryMoveDeathDestination"))
        val issuingDigest = requireNotNull(args.getString("settingsMoveIssuingPointer"))
        val adoptedDigest = requireNotNull(args.getString("settingsMoveAdoptedPointer"))
        val expectedActivation = requireNotNull(args.getString("settingsMoveIssuingActivation")?.toLongOrNull())
        val boot = requireNotNull(args.getString("settingsMoveBoot")?.toIntOrNull())
        require(listOf(operation, destinationId).all { UUID.fromString(it).toString() == it })
        require(listOf(issuingDigest, adoptedDigest).all { it.matches(Regex("[a-f0-9]{64}")) } && issuingDigest != adoptedDigest)
        require(previousPid > 0 && Process.myPid() != previousPid && expectedActivation in 2 until Long.MAX_VALUE)
        assertTrue(boot > 0)
        assertEquals(boot, android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT))
        val grants = LibraryIndependentRootGrants
        val before = grants.inventory(app)
        val targetPath = grants.paths(settingsFixtureFolder()).first()
        val target = grants.spellings(targetPath).single { before[it.toString()] == (true to true) }
        val files = app.filesDir.canonicalFile
        val pointer = File(files, "library-settings/active-library")
        val attempt = File(files, "library-selected-merge-v1/merge-stages/$operation")
        val ack = File(attempt, "move.ack")
        assertFalse(ack.exists())
        assertEquals(issuingDigest, sha256(pointer.readBytes()))
        val publication = reconnectPublication(app.contentResolver, target, operation)
        val owner = compose.runOnUiThread { ViewModelProvider(compose.activity)[LibraryStorageViewModel::class.java] }
        val recover = "library-storage-move-recover"
        compose.onNodeWithTag("atelier-settings").performClick()
        compose.onNodeWithTag("settings-open-library_storage").performClick()
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag(recover) and isEnabled()).fetchSemanticsNodes().size == 1 }
        val ready = owner.state.value
        assertEquals(AndroidLibraryStartup.SelectedMoveStatus.Recoverable(operation), ready.moveStatus)
        assertEquals(expectedActivation, ready.location?.activation?.number)
        compose.onNodeWithTag("library-storage-folder").assertIsNotEnabled()
        compose.onNodeWithTag("library-storage-import").assertIsNotEnabled()
        compose.onNodeWithTag("library-storage-use-default").assertIsNotEnabled()
        assertFalse(ack.exists())
        assertEquals(issuingDigest, sha256(pointer.readBytes()))

        val adopted = LibraryActivation(destinationId, expectedActivation + 1)
        compose.onNodeWithTag(recover).performScrollTo().performClick()
        compose.waitUntil(60_000) { owner.state.value.let { !it.busy && (it.error ||
            it.location?.activation == adopted && it.moveStatus == AndroidLibraryStartup.SelectedMoveStatus.Clear) } }
        assertFalse(owner.state.value.error)
        assertEquals(adoptedDigest, sha256(pointer.readBytes()))
        assertTrue(ack.isFile)
        assertEquals(publication, reconnectPublication(app.contentResolver, target, operation))
        assertEquals(before, grants.inventory(app))
        val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
        assertEquals(listOf(0, 1), runBlocking { app.services.loadLibraryAlbum(adopted, album) }.pages.map { it.ordinal })
        compose.onNodeWithTag(recover).assertDoesNotExist()
    }

    @Test fun selectedRecipeAdvancesOnlyTheVerifiedDirectSuccessor() {
        val operation = requireNotNull(InstrumentationRegistry.getArguments().getString("librarySelectedAppendOperation"))
        require(UUID.fromString(operation).toString() == operation)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, folder, selections, before ->
            val tree = selections.single()
            val files = File(app.filesDir.canonicalFile, "library-selected-editor-$operation").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val witness = LibraryDescriptorAncestryWitness
            val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
            runBlocking {
                val old = witness.seedRecipeEditBinding(isolated, scratch, tree)
                val startup = AndroidLibraryStartup(isolated)
                val page = startup.useSelectedCatalog(scratch) { _, catalog -> catalog.load(album).pages.single() }
                val (advanced, saved) = witness.saveAndAdvanceSelectedRecipe(isolated, scratch, old, operation, album, page.pageId, 2, 2)
                assertEquals(old.copy(number = old.number + 1), advanced)
                assertEquals(page.pageId, saved.pageId)
                assertEquals(3L, saved.recipeRevision)
                val reopened = AndroidLibraryStartup(isolated)
                assertEquals(advanced, reopened.useSelectedCatalog(scratch) { activation, _ -> activation })
                val exact = reopened.loadSelectedEditablePage(scratch, advanced, album, page.pageId)
                assertEquals(saved.recipeRevision, exact.recipeRevision)
                assertEquals(saved.recipeHash, exact.recipeHash)
                assertEquals(2, exact.recipe.geometry.outputQuarterTurns)
                val obsolete = runCatching { reopened.loadSelectedEditablePage(scratch, old, album, page.pageId) }.exceptionOrNull()
                assertEquals("library_activation_changed", (obsolete as RepositoryFailure).error.safeMessageKey)
                assertEquals(before + (tree.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
                LibraryIndependentRootGrants.refuseParentAccess(app, folder)
            }
        }
    }

    @Test fun selectedRecipeSettlesTwoEditsWithoutRetainingCatalogStages() {
        val args = InstrumentationRegistry.getArguments()
        val ids = listOf("librarySelectedAppendOperation", "librarySelectedSecondOperation").map { key ->
            requireNotNull(args.getString(key)).also { check(UUID.fromString(it).toString() == it) }
        }
        check(ids.distinct().size == 2)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, folder, selections, before ->
            val tree = selections.single()
            val files = File(app.filesDir.canonicalFile, "library-selected-editor-${ids.first()}").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val witness = LibraryDescriptorAncestryWitness
            val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
            runBlocking {
                var active = witness.seedRecipeEditBinding(isolated, scratch, tree)
                val startup = AndroidLibraryStartup(isolated)
                val page = startup.useSelectedCatalog(scratch) { _, catalog -> catalog.load(album).pages.single() }
                var revision = 2L
                val firstPublication = ids.mapIndexed { index, operation ->
                    val turns = index + 2
                    val (adopted, saved) = witness.saveAndAdvanceSelectedRecipe(
                        isolated, scratch, active, operation, album, page.pageId, revision, turns, requireSettled = true)
                    assertEquals(active.copy(number = active.number + 1), adopted)
                    assertEquals(page.pageId, saved.pageId)
                    val reopened = startup.loadSelectedEditablePage(scratch, adopted, album, page.pageId)
                    assertEquals(revision + 1, reopened.recipeRevision)
                    assertEquals(saved.recipeHash, reopened.recipeHash)
                    assertEquals(turns, reopened.recipe.geometry.outputQuarterTurns)
                    assertFalse(File(files, "catalog-recipe-attempts-v1/$operation").exists())
                    val archived = File(files, "catalog-recipe-acknowledged-v1/$operation").list().orEmpty().toSet()
                    assertEquals(5, archived.size)
                    assertTrue(archived.containsAll(setOf("recipe-edit.intent", "recipe-edit.complete", "recipe-edit.adopted")))
                    assertTrue(archived.count { it.matches(Regex("[a-f0-9]{64}\\.spent")) } == 2)
                    active = adopted
                    revision = reopened.recipeRevision
                    reconnectPublication(app.contentResolver, tree, operation)
                }.first()
                assertEquals(firstPublication, reconnectPublication(app.contentResolver, tree, ids.first()))
                assertEquals(before + (tree.toString() to (true to true)), LibraryIndependentRootGrants.inventory(app))
                LibraryIndependentRootGrants.refuseParentAccess(app, folder)
            }
        }
    }

    @Test fun selectedRecipeDoesNotReclaimOrWriteAgainAfterLosingWriteAuthority() {
        val args = InstrumentationRegistry.getArguments()
        val (first, refusedOperation) = listOf("librarySelectedAppendOperation", "librarySelectedSecondOperation").map { key ->
            requireNotNull(args.getString(key)).also { check(UUID.fromString(it).toString() == it) }
        }
        check(first != refusedOperation)
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, folder, selections, before ->
            val tree = selections.single()
            val files = File(app.filesDir.canonicalFile, "library-selected-editor-$first").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val pointer = File(files, "library-settings/active-library")
            val attempt = File(files, "catalog-recipe-attempts-v1/$first")
            val catalog = File(attempt, "catalog.sqlite")
            val owner = File(attempt, "recipe-edit.catalog-owner")
            val witness = LibraryIndependentRootGrants
            val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
            runBlocking {
                val issuing = LibraryDescriptorAncestryWitness.seedRecipeEditBinding(isolated, scratch, tree)
                val adopted = issuing.copy(number = issuing.number + 1)
                val startup = AndroidLibraryStartup(isolated)
                val page = startup.useSelectedCatalog(scratch) { _, loaded -> loaded.load(album).pages.single() }
                var capturedPointer: ByteArray? = null
                val firstResult = runCatching {
                    startup.advanceSelectedRecipeEdit(scratch, issuing, first, album, page.pageId, 2,
                        RecipeAdmission { _, _ -> null },
                        onPointerVerified = { observed ->
                            assertEquals(adopted, observed)
                            assertEquals(null, capturedPointer)
                            capturedPointer = pointer.readBytes()
                            app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                            assertEquals(before + (tree.toString() to (true to false)), witness.inventory(app))
                        }) { it.copy(geometry = it.geometry.withOutputQuarterTurns(2)) }
                }
                assertEquals("library_reconnect_required", (firstResult.exceptionOrNull() as RepositoryFailure).error.safeMessageKey)
                val exactPointer = checkNotNull(capturedPointer)
                assertEquals(first, pointer.readLines()[4])
                assertArrayEquals(exactPointer, pointer.readBytes())
                val publication = reconnectPublication(app.contentResolver, tree, first)
                val reader = AndroidLibraryTreeRead(isolated, scratch)
                assertEquals(first, reader.verify(tree).generationId)
                val privateBefore = attempt.listFiles()!!.associate { it.name to sha256(it.readBytes()) }
                assertTrue(privateBefore.keys.containsAll(setOf("recipe-edit.intent", "recipe-edit.complete", catalog.name, owner.name)))
                assertFalse("recipe-edit.adopted" in privateBefore)
                assertTrue(Files.isSameFile(catalog.toPath(), owner.toPath()))
                val refused = runCatching {
                    startup.advanceSelectedRecipeEdit(scratch, adopted, refusedOperation, album, page.pageId, 3,
                        RecipeAdmission { _, _ -> null },
                        onPublicationStarted = { error("Revoked authority reached publication") }) {
                        error("Revoked authority reached the recipe mutation")
                    }
                }
                assertEquals("library_reconnect_required", (refused.exceptionOrNull() as RepositoryFailure).error.safeMessageKey)
                assertArrayEquals(exactPointer, pointer.readBytes())
                assertEquals(privateBefore, attempt.listFiles()!!.associate { it.name to sha256(it.readBytes()) })
                assertTrue(Files.isSameFile(catalog.toPath(), owner.toPath()))
                assertFalse(File(files, "catalog-recipe-attempts-v1/$refusedOperation").exists())
                assertFalse(File(files, "catalog-revision-spends/$refusedOperation.spent").exists())
                assertEquals(publication, reconnectPublication(app.contentResolver, tree, first))
                assertEquals(before + (tree.toString() to (true to false)), witness.inventory(app))
                witness.refuseParentAccess(app, folder)
            }
        }
    }

    @Test fun opensSelectedAlbumGridAndVerifiedOriginalWhileBrowsing() {
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, _, selections, _ ->
            val tree = selections.single()
            val files = File(app.filesDir.canonicalFile, "library-open-fixture-${UUID.randomUUID()}").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val start = AndroidLibraryStartup(isolated)
            runBlocking {
                val previous = start.requireDefaultActivation()
                val preview = start.prepareOpenExistingFolder(scratch, previous, tree)
                assertEquals(previous, start.recordedDefaultActivation())
                assertEquals(1, preview.albums)
                val selected = start.openVerifiedExistingFolder(scratch, preview)
                assertEquals(previous.number + 1, selected.number)
                assertEquals(null, start.recordedDefaultActivation())
                val catalog = AndroidLibraryStartup(isolated).useSelectedCatalog(scratch) { active, current ->
                    assertEquals(selected, active)
                    current.list(null, 10)
                }
                assertEquals(1, catalog.single().pageCount)
                val services = ApplicationServices(isolated)
                val document = catalog.single().documentId
                val page = services.loadLibraryAlbum(selected, document).pages.single()
                val editor = EditorIdentity(document, page.pageId, selected)
                coroutineScope {
                    val originals = async { services.originalLibraryEditor(editor, page.sourceId.value).use { it.bitmap.getPixel(0, 0) } }
                    val metadata = async { services.loadLibraryEditorPage(editor) }
                    assertEquals(page.pageId, metadata.await().pageId)
                    assertEquals(0xff132b47.toInt(), originals.await())
                }
                val owner = SupervisorJob()
                val clicked = AtomicReference<EditorIdentity?>()
                try {
                    interruptionCompose.runOnUiThread {
                        val session = ImportLibrarySession(ApplicationLibraryActions(isolated, null, services), LibraryIdentity(),
                            CoroutineScope(owner + Dispatchers.Main.immediate))
                        val preferences = AtelierPreferences(isolated)
                        interruptionCompose.activity.setContent {
                            val state by session.state.collectAsStateWithLifecycle()
                            MaterialTheme {
                                AtelierLibraryScreen(session, state, preferences,
                                    { services.loadLibraryAlbum(selected, it) },
                                    { album, tile -> services.renderLibraryThumbnail(selected, album, tile) },
                                    onSettings = {},
                                    onEdit = { documentId, pageId -> clicked.set(EditorIdentity(documentId, pageId, selected)) },
                                )
                            }
                        }
                    }
                    fun awaitTag(tag: String) = interruptionCompose.waitUntil(25_000) {
                        interruptionCompose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    val albumTag = "atelier-album-${document.value}"
                    awaitTag(albumTag)
                    interruptionCompose.onNodeWithTag(albumTag).performClick()
                    val pageTag = "original-page-${page.pageId.value}"
                    interruptionCompose.waitUntil(25_000) {
                        interruptionCompose.onAllNodes(hasTestTag(pageTag)).fetchSemanticsNodes().isNotEmpty()
                    }
                    interruptionCompose.onNodeWithTag("atelier-add-pages").assertIsNotEnabled()
                    interruptionCompose.onNodeWithTag(pageTag).assertIsEnabled().performClick()
                    assertEquals(editor, clicked.get())
                } finally {
                    // As in EditorHostTest, stop the actual task rather than depend on ActivityScenario's API 28 helper Activity.
                    val host = interruptionCompose.activity
                    assertTrue(interruptionCompose.runOnUiThread { host.moveTaskToBack(true) })
                    owner.cancelAndJoin()
                    withTimeout(15_000) {
                        while (withContext(Dispatchers.Main) { host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) } ||
                            services.budget.usedBytes != 0L) delay(20)
                    }
                    assertEquals(Lifecycle.State.CREATED, withContext(Dispatchers.Main) { host.lifecycle.currentState })
                }
                val accepted = services.loadLibraryEditorPage(editor)
                services.originalLibraryEditor(editor, page.sourceId.value).use { original ->
                    assertEquals(page.sourceId.value, original.sourceId)
                    assertEquals(accepted.recipe.geometry.source.sourceSize, original.inspection.normalizedSize)
                    assertEquals(0xff132b47.toInt(), original.bitmap.getPixel(0, 0))
                    assertEquals(0xff637b89.toInt(), original.bitmap.getPixel(2, 1))
                    assertTrue(services.budget.usedBytes > 0)
                }
                assertEquals(0L, services.budget.usedBytes)
                val foreign = runCatching { services.originalLibraryEditor(editor, UUID.randomUUID().toString()).close() }.exceptionOrNull()
                assertEquals("editor_page_unavailable", (foreign as RepositoryFailure).error.safeMessageKey)
                val repeated = runCatching { start.openVerifiedExistingFolder(scratch, preview) }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_activation_changed", repeated.error.safeMessageKey)
                app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val writeRevoked = runCatching { services.originalLibraryEditor(editor, page.sourceId.value).close() }.exceptionOrNull()
                assertEquals("library_reconnect_required", (writeRevoked as RepositoryFailure).error.safeMessageKey)
                assertTrue(start.location().needsReconnect)
                app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val unavailable = runCatching {
                    AndroidLibraryStartup(isolated).useSelectedCatalog(scratch) { _, _ -> error("A removed grant cannot open the catalog") }
                }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_reconnect_required", unavailable.error.safeMessageKey)
                val deniedOriginal = runCatching { services.originalLibraryEditor(editor, page.sourceId.value).close() }.exceptionOrNull()
                assertEquals("library_reconnect_required", (deniedOriginal as RepositoryFailure).error.safeMessageKey)
                assertEquals(0L, services.budget.usedBytes)
                assertEquals(null, start.recordedDefaultActivation())
            }
        }
    }

    @Test fun startEmptyRefusesANestedStageOfTheCurrentFilesLibrary() {
        val leaf = requireNotNull(InstrumentationRegistry.getArguments().getString("libraryNestedEmptyStage"))
        require(leaf.startsWith("merge-staging-") && UUID.fromString(leaf.removePrefix("merge-staging-")).toString() ==
            leaf.removePrefix("merge-staging-"))
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, nestedEmptyLeaf = leaf) { app, _, selections, _ ->
            val (current, nested) = selections
            val files = File(app.filesDir.canonicalFile, "library-nested-start-${UUID.randomUUID()}").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val scratch = File(files, "scratch").apply { check(mkdir()) }
            val startup = AndroidLibraryStartup(isolated)
            fun contents(): Int {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(nested, DocumentsContract.getTreeDocumentId(nested))
                return checkNotNull(app.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null))
                    .use { it.count }
            }
            runBlocking {
                val before = LibraryDescriptorAncestryWitness.seedRecipeEditBinding(isolated, scratch, current)
                val pointer = File(files, "library-settings/active-library")
                val retained = pointer.readBytes().toList()
                assertEquals(0, contents())
                val preview = startup.prepareFolder(scratch, before, nested) as AndroidLibraryStartup.FolderPreview.Empty
                val refusal = runCatching { startup.startVerifiedEmptyFolder(scratch, preview) }.exceptionOrNull()
                assertTrue(refusal is IOException)
                assertEquals("The selected library folders have no usable common-ancestry hint", refusal?.message)
                assertEquals(retained, pointer.readBytes().toList())
                assertEquals(0, contents())
                assertEquals(before, startup.useSelectedCatalog(scratch) { activation, _ -> activation })
            }
        }
    }

    @Test fun unconfirmedDefaultGraphCloseFencesBothSuccessorAndReturn() {
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, _, selections, _ ->
            val tree = selections.single()
            val isolated = File(app.filesDir.canonicalFile, "library-cutover-observer-${UUID.randomUUID()}").apply { check(mkdir()) }
            val files = File(isolated, "files").apply { check(mkdir()) }
            val databases = File(isolated, "databases").apply { check(mkdir()) }
            val context = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
                override fun getDatabasePath(name: String): File = File(databases, name)
            }
            runBlocking {
                val services = ApplicationServices(context)
                val graph = services.imports()
                val issuing = graph.activation
                graph.store.documents.createDocument("Retained Default graph witness")
                val preview = services.inspectLibraryFolder(issuing, tree)
                // Hold the real store through its Room invalidation collector, without starting or exposing any OCR job.
                val ready = CompletableDeferred<Unit>()
                val observer = launch {
                    graph.store.savedOcr.observeSearchChanges().collect {
                        ready.complete(Unit)
                        awaitCancellation()
                    }
                }
                try {
                    withTimeout(15_000) { ready.await() }
                    val failedClose = runCatching { services.selectLibraryFolder(issuing, preview) {} }.exceptionOrNull() as RepositoryFailure
                    assertEquals("ordinary_export_store_in_use", failedClose.error.safeMessageKey)
                    val selected = services.storageLocation()
                    assertEquals(issuing.number + 1, selected.activation.number)
                    assertNotNull(selected.folderLabel)
                    val startup = runCatching { services.openLibraryPresentation() }.exceptionOrNull() as RepositoryFailure
                    assertEquals("library_graph_close_unconfirmed", startup.error.safeMessageKey)
                    val returnToDefault = runCatching { services.returnToDefaultLibrary(selected.activation) }.exceptionOrNull() as RepositoryFailure
                    assertEquals("library_graph_close_unconfirmed", returnToDefault.error.safeMessageKey)
                    assertEquals(selected, services.storageLocation())
                } finally {
                    observer.cancelAndJoin()
                    graph.close()
                }
            }
        }
    }

    @Test fun selectedEditorDisplaysActualOriginalAndFrameWithoutWrite() {
        withIndependentFilesSelections(chooseAnchor = false, writableDestination = true, singleDestination = true) { app, _, selections, _ ->
            val tree = selections.single()
            val files = File(app.filesDir.canonicalFile, "library-editor-controls-${UUID.randomUUID()}").apply { check(mkdir()) }
            val isolated = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            val services = ApplicationServices(isolated)
            runBlocking {
                val startup = AndroidLibraryStartup(isolated)
                val previous = startup.requireDefaultActivation()
                val scratch = File(files, "scratch").apply { check(mkdir()) }
                val preview = startup.prepareOpenExistingFolder(scratch, previous, tree)
                val selected = startup.openVerifiedExistingFolder(scratch, preview)
                val album = startup.useSelectedCatalog(scratch) { _, catalog -> catalog.list(null, 10).single() }
                val page = services.loadLibraryAlbum(selected, album.documentId).pages.single()
                val identity = EditorIdentity(album.documentId, page.pageId, selected)
                val framePixel = AtomicReference<Int?>(null)
                val exited = java.util.concurrent.atomic.AtomicBoolean()
                val model = interruptionCompose.runOnUiThread {
                    val factory = object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            EditorViewModel(services) { _, _, _ -> error("A preview-only route cannot publish a saved edit") } as T
                    }
                    val editor = ViewModelProvider(interruptionCompose.activity, factory)[EditorViewModel::class.java]
                    editor.open(identity)
                    interruptionCompose.activity.setContent {
                        val session by editor.session.collectAsStateWithLifecycle()
                        MaterialTheme {
                            session?.let {
                                PageEditorScreen(allowSave = false, loadOriginal = { source ->
                                    services.originalLibraryEditor(identity, source).also { preview ->
                                        framePixel.set(preview.bitmap.getPixel(0, 0))
                                    }
                                }).Content(it) { exited.set(true) }
                            }
                        }
                    }
                    editor
                }
                try {
                    interruptionCompose.waitUntil(25_000) { model.session.value?.preview?.value?.display != null }
                    assertEquals(identity, model.state.value.identity)
                    interruptionCompose.onNodeWithTag("editor-tool-original").performClick()
                    interruptionCompose.waitUntil(25_000) {
                        model.session.value?.preview?.value?.let { it.view == EditorView.ORIGINAL && !it.previous && it.display != null } == true
                    }
                    interruptionCompose.runOnUiThread {
                        val bitmap = checkNotNull(model.session.value?.preview?.value?.display).bitmap
                        assertEquals(3, bitmap.width)
                        assertEquals(2, bitmap.height)
                        assertEquals(0xff637b89.toInt(), bitmap.getPixel(2, 1))
                    }
                    interruptionCompose.onNodeWithTag("editor-tool-shape").performClick()
                    interruptionCompose.onNodeWithTag("editor-shape-perspective").performScrollTo().performClick()
                    interruptionCompose.waitUntil(25_000) { framePixel.get() == 0xff132b47.toInt() }
                    interruptionCompose.onNodeWithTag("atelier-frame-canvas").assertExists()
                    interruptionCompose.onNodeWithTag("editor-apply").assertIsNotEnabled()
                    interruptionCompose.onNodeWithTag("editor-back").performClick()
                    interruptionCompose.onNodeWithTag("editor-apply-exit").assertDoesNotExist()
                    interruptionCompose.onNodeWithTag("editor-discard-exit").performClick()
                    interruptionCompose.waitUntil(15_000) { exited.get() }
                    assertEquals(2L, services.loadLibraryEditorPage(identity).recipeRevision)
                    assertEquals(selected, services.storageLocation().activation)
                } finally {
                    interruptionCompose.runOnUiThread { model.closeEditor() }
                    interruptionCompose.waitUntil(15_000) { services.budget.usedBytes == 0L }
                }
            }
        }
    }

    private fun withIndependentFilesSelections(chooseAnchor: Boolean, writableDestination: Boolean = false, singleDestination: Boolean = false,
        nestedEmptyLeaf: String? = null, bothWritable: Boolean = false, verifiedTouchResult: Boolean = false,
        emptyRight: Boolean = false, emptyLeft: Boolean = false, requireFocusedLaunch: Boolean = false,
        pickerCompose: AndroidComposeTestRule<*, LibraryInterruptionPickerActivity> = interruptionCompose,
        retainWritableDestination: () -> Boolean = { false },
        use: (Context, String, List<Uri>, Map<String, Pair<Boolean, Boolean>>) -> Unit,
    ) {
        check(!writableDestination || !chooseAnchor)
        check(!singleDestination || writableDestination)
        check(!bothWritable || (writableDestination && !chooseAnchor && !singleDestination && nestedEmptyLeaf == null))
        check(!emptyRight || bothWritable)
        check(!emptyLeft || singleDestination && !emptyRight)
        check(nestedEmptyLeaf == null || (!chooseAnchor && writableDestination && !singleDestination))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val folder = requireNotNull(InstrumentationRegistry.getArguments().getString("libraryFixtureFolder"))
        val witness = LibraryIndependentRootGrants
        val paths = witness.paths(folder)
        val nested = nestedEmptyLeaf?.let { "${paths.first()}/$it" }
        val all = (paths + listOfNotNull(nested)).flatMap(witness::spellings)
        val before = witness.inventory(app)
        if (!chooseAnchor) {
            // This witness is pinned to the API 28 guest. Admit only a sparse starting inventory; never ask Android to prune someone else's grant to make room.
            check(Build.VERSION.SDK_INT == 28 && before.size <= 8) { "Synthetic selections need a sparse API 28 grant inventory" }
            witness.refuseParentAccess(app, folder)
        }
        check(all.none { it.toString() in before })
        InstrumentationRegistry.getArguments().getString("libraryPriorIndependentFolder")?.let { old ->
            witness.paths(old) // Reuse the same exact fixture-folder syntax guard.
            val oldPaths = listOf(old, "$old/Library-Left", "$old/Library-Right")
            val oldTrees = oldPaths.flatMap(witness::spellings)
            check(old != folder && oldTrees.none { it.toString() in before }) { "An earlier synthetic picker grant needs reconciliation" }
            witness.refuseEffectiveWrite(app, oldTrees)
        }
        witness.requireNewRecord(app, folder)
        witness.refuseEffectiveWrite(app, all)
        val selected = ArrayList<Uri>(paths.size)
        fun isWritable(index: Int) = writableDestination && (index == 0 || nested != null || bothWritable)
        fun expectedModes() = selected.mapIndexed { index, uri -> uri.toString() to (true to isWritable(index)) }.toMap()
        var handedOff = false
        try {
            val targets = if (nested != null) listOf(paths.first(), nested) else if (chooseAnchor) paths else paths.take(if (singleDestination) 1 else 2)
            for ((index, path) in targets.withIndex()) {
                val result = AtomicReference<ActivityResult>()
                val platform = LibraryFolderPickerContract(writable = isWritable(index))
                if (requireFocusedLaunch) {
                    try {
                        pickerCompose.waitUntil(10_000) {
                            pickerCompose.runOnUiThread {
                                val host = pickerCompose.activity
                                !host.isFinishing && host.lifecycle.currentState == Lifecycle.State.RESUMED && host.hasWindowFocus()
                            }
                        }
                    } catch (failure: ComposeTimeoutException) {
                        throw AssertionError("Files request ${index + 1} had no resumed, focused result host before launch", failure)
                    }
                }
                val initial = DocumentsContract.buildDocumentUri(witness.AUTHORITY, "primary:Documents/$path")
                val (host, intent, launcher) = pickerCompose.runOnUiThread {
                    val host = pickerCompose.activity
                    val intent = platform.createIntent(host, Unit).putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                    val launcher = host.activityResultRegistry.register("library-independent-root-$index",
                        ActivityResultContracts.StartActivityForResult()) { result.set(it) }
                    Triple(host, intent, launcher)
                }
                val picker = requireNotNull(intent.component).packageName
                var qualifiedStart = false
                try {
                    pickerCompose.runOnUiThread {
                        if (requireFocusedLaunch) {
                            launchFromFocusedFilesHost(instrumentation, host, intent, initial, index) { launcher.launch(intent) }
                        } else launcher.launch(intent)
                    }
                    qualifiedStart = true
                    val anchor = path == folder
                    if (anchor) {
                        selectSettingsDestination(instrumentation, picker, folder, navigateFromRoot = false,
                            expectedChildren = paths.take(2).map { it.substringAfterLast('/') }.toSet(), allowExactWindowTitle = true)
                    } else {
                         selectSettingsDestination(instrumentation, picker, path.substringAfterLast('/'),
                               navigateFromRoot = false, expectedChildren = if (path == nested || emptyRight && index == 1 || emptyLeft && index == 0) emptySet()
                              else setOf("catalogs", "generations", "objects"),
                             allowExactWindowTitle = true, touchNavigation = verifiedTouchResult,
                             receivedResult = if (verifiedTouchResult) ({ result.get() != null }) else null)
                    }
                    pickerCompose.waitUntil(10_000) { result.get() != null }
                    val raw = requireNotNull(result.get())
                    val picked = platform.parseResult(raw.resultCode, raw.data) as? LibraryFolderPickerContract.Picked
                        ?: error("Files did not return the expected synthetic tree")
                    check(picked.uri in witness.spellings(path))
                    check(witness.inventory(app) == before + expectedModes())
                    // Remember the exact previously absent URI before the platform persistence call; reconcile on failure.
                    selected += picked.uri
                    val handoff = LibraryFolderGrantHandoff(app)
                    val exact = if (isWritable(index)) handoff.persistWrite(picked) else handoff.persistRead(picked)
                    assertEquals(picked.uri, exact)
                    check(witness.inventory(app) == before + expectedModes())
                } catch (failure: Throwable) {
                    val observedResult = result.get()
                    if (qualifiedStart && observedResult == null &&
                        instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == picker
                    ) {
                        try {
                            cancelExactFiles(instrumentation, picker, app.packageName) { timeout, condition ->
                                 pickerCompose.waitUntil(timeout, condition)
                            }
                             pickerCompose.waitUntil(5_000) { result.get() != null }
                            assertEquals(Activity.RESULT_CANCELED, result.get().resultCode)
                        } catch (cancelFailure: Throwable) {
                            failure.addSuppressed(cancelFailure)
                        }
                    }
                    if (requireFocusedLaunch) throw AssertionError(
                        "Files request ${index + 1}; exact start attempt observed=$qualifiedStart; " +
                            "callback at failure=${observedResult?.resultCode}; final callback=${result.get()?.resultCode}", failure)
                    throw failure
                } finally {
                    pickerCompose.runOnUiThread { launcher.unregister() }
                }
            }
            use(app, folder, selected, before)
            handedOff = chooseAnchor
        } finally {
            if (!handedOff) {
                val retained = if (retainWritableDestination()) {
                    check(writableDestination && !chooseAnchor && !bothWritable && nested == null && selected.isNotEmpty())
                    selected.first()
                } else null
                try {
                    for ((index, destination) in selected.withIndex()) {
                        if (destination != retained && isWritable(index) && witness.inventory(app)[destination.toString()]?.second == true) {
                            // This URI was absent from the entire prior inventory and only this exact synthetic picker asked for its write mode.
                            app.contentResolver.releasePersistableUriPermission(destination, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        }
                    }
                } finally {
                    witness.releaseReadDelta(app, selected.filterNot { it == retained }) {
                        assertEquals(before + listOfNotNull(retained?.let { it.toString() to (true to true) }), witness.inventory(app))
                    }
                }
            }
        }
    }

    private fun launchFromFocusedFilesHost(
        instrumentation: Instrumentation, host: LibraryInterruptionPickerActivity, intent: Intent, initial: Uri, index: Int, launch: () -> Unit,
    ) {
        check(!host.isFinishing && host.lifecycle.currentState == Lifecycle.State.RESUMED && host.hasWindowFocus()) {
            "The Files result host lost focus before request ${index + 1}"
        }
        val expected = Intent(intent)
        var attempts = 0
        var exact = true
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(outgoing: Intent): Instrumentation.ActivityResult? {
                if (outgoing.action == Intent.ACTION_OPEN_DOCUMENT_TREE) {
                    attempts++
                    exact = exact && outgoing.filterEquals(expected) && outgoing.flags == expected.flags &&
                        outgoing.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false) &&
                        outgoing.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI) == initial
                }
                return null
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            launch()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        check(attempts == 1 && exact) { "Files request ${index + 1} did not dispatch its one exact tree intent; observed=$attempts" }
    }

    @Test fun actualFilesCapacityRefusesBeforePublication() = verifyJourney(probeCapacityOnly = true)

    @Test fun grantedTreeCanStageAndPublishOneSyntheticFileWithoutOverwriting() = verifyJourney(probeWrite = true)

    @Test fun defaultLibraryExportsItsOriginalAndAcceptedEditIntoANewFilesBackup() = verifyJourney(exportBackup = true)

    @Test fun endsProcessAfterBackupCommitBeforeDelivery() = verifyJourney(backupDeath = backupDeathOperation())

    @Test fun endsProcessAfterPayloadBeforeTheCompletionMarker() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val folder = requireNotNull(InstrumentationRegistry.getArguments().getString("libraryFixtureFolder"))
        check(folder.matches(Regex("PristinePage-tree-[0-9a-f]{12}")))
        val operation = backupDeathOperation()
        val authority = "com.android.externalstorage.documents"
        val expectedId = "primary:Documents/$folder"
        val exactTrees = listOf(expectedId, "home:$folder").map { DocumentsContract.buildTreeDocumentUri(authority, it) }
        fun grants() = app.contentResolver.persistedUriPermissions.associate { it.uri.toString() to (it.isReadPermission to it.isWritePermission) }
        val before = grants()
        check(exactTrees.none { it.toString() in before })
        for (tree in exactTrees) {
            assertEquals(PackageManager.PERMISSION_DENIED,
                app.checkUriPermission(tree, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }
        val result = AtomicReference<ActivityResult>()
        val platform = LibraryFolderPickerContract(writable = true)
        val picker = interruptionCompose.runOnUiThread {
            val host = interruptionCompose.activity
            val intent = platform.createIntent(host, Unit).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri(authority, expectedId))
            host.activityResultRegistry.register("library-pre-marker-witness", ActivityResultContracts.StartActivityForResult()) {
                result.set(it)
            }.launch(intent)
            requireNotNull(intent.component).packageName
        }
        interruptionCompose.waitUntil(12_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == picker }
        selectSettingsDestination(instrumentation, picker, folder, navigateFromRoot = false)
        interruptionCompose.waitUntil(10_000) { result.get() != null }
        val raw = requireNotNull(result.get())
        val picked = platform.parseResult(raw.resultCode, raw.data) as? LibraryFolderPickerContract.Picked
            ?: error("Files did not return a writable synthetic folder")
        assertTrue(picked.uri in exactTrees && picked.grant.returnedWrite)
        assertEquals(before, grants())
        runBlocking {
            LibraryDefaultFolderExportProbe.verify(app, picked, operation = operation, beforeMarker = { library, generation, bindings ->
                assertEquals(before, grants())
                instrumentation.sendStatus(72, Bundle().apply {
                    putString("backupDeathOperation", operation)
                    putInt("backupDeathPid", Process.myPid())
                    putString("backupDeathReceipt", "$library:$generation")
                    putString("backupDeathBindings", bindings.joinToString(":"))
                    putString("backupDeathGrantInventory", LibraryAncestryGrantWitness.fingerprint(before))
                })
                Process.killProcess(Process.myPid())
                // Never return from this boundary and create a marker if termination is unexpectedly delayed.
                CountDownLatch(1).await(10, TimeUnit.SECONDS)
                error("The process did not terminate at the pre-marker checkpoint")
            })
        }
        error("The publication did not stop before creating its marker")
    }

    @Test fun checksTheBackupDeathPickerRouteWithoutSelection() = verifyJourney(backupDeathPickerOnly = true)

    @Test fun runnerOwnedFilesCancelsWithoutSelection() = cancelRunnerOwnedFiles()

    /** Qualifies only the real Files cancellation and process boundary; this does not issue a Move. */
    @Test fun endsProcessAfterRealFilesCancellationWithoutAWrite() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val challenge = requireNotNull(InstrumentationRegistry.getArguments().getString("libraryPickerDeathChallenge"))
        check(Build.VERSION.SDK_INT == 28 && UUID.fromString(challenge).toString() == challenge)
        check(instrumentation.targetContext.packageName == "app.pristinepage.debug" && runnerOwnsMoveActivity())
        LibraryProviderMutationWitness.start().use { witness ->
            cancelRunnerOwnedFiles()
            assertEquals(listOf(0, 0, 0), witness.counts())
            assertEquals(0, witness.readAttemptCount())
        }
        instrumentation.sendStatus(76, Bundle().apply {
            putString("pickerDeathChallenge", challenge)
            putInt("pickerDeathPid", Process.myPid())
            putString("pickerDeathCanceled", "1")
            putString("pickerDeathProvider", "0:0:0:0")
        })
        Process.killProcess(Process.myPid())
        java.util.concurrent.CountDownLatch(1).await()
        error("The process survived after arming the exact Files-cancellation diagnostic")
    }

    private fun cancelRunnerOwnedFiles() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val folder = settingsFixtureFolder()
        val witness = LibraryIndependentRootGrants
        val before = witness.inventory(app)
        assertTrue(witness.spellings(folder).none { it.toString() in before })
        val platform = LibraryFolderPickerContract(writable = true)
        val result = AtomicReference<ActivityResult>()
        val (picker, launcher) = ownedPicker.runOnUiThread {
            val host = ownedPicker.activity
            val request = platform.createIntent(host, Unit).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri(witness.AUTHORITY, "primary:Documents/$folder"))
            val registered = host.activityResultRegistry.register("runner-owned-files-cancel", ActivityResultContracts.StartActivityForResult()) {
                result.set(it)
            }
            registered.launch(request)
            requireNotNull(request.component).packageName to registered
        }
        try {
            selectSettingsDestination(instrumentation, picker, folder, selectFolder = false, navigateFromRoot = false)
            assertTrue(cancelExactFiles(instrumentation, picker, app.packageName) { timeout, condition ->
                ownedPicker.waitUntil(timeout, condition)
            } > 0)
            ownedPicker.waitUntil(10_000) { result.get() != null }
            val canceled = requireNotNull(result.get())
            assertEquals(Activity.RESULT_CANCELED, canceled.resultCode)
            assertEquals(null, canceled.data)
            assertEquals(LibraryFolderPickerContract.Canceled, platform.parseResult(canceled.resultCode, canceled.data))
            assertEquals(before, witness.inventory(app))
        } finally {
            ownedPicker.runOnUiThread { launcher.unregister() }
        }
    }

    private fun backupDeathOperation() =
        InstrumentationRegistry.getArguments().getString("libraryBackupDeathOperation")?.let {
            it.also { value -> require(UUID.fromString(value).toString() == value) }
        } ?: error("No exclusive synthetic backup death operation")

    @Test fun durableFolderSelectionReopensExactCatalogAndRefusesRevocation() {
        lateinit var context: Context
        lateinit var spool: File
        lateinit var pointer: File
        verifyJourney(revokeAfterProbe = { tree ->
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
            val retained = pointer.readBytes()
            val late = assertThrows(RepositoryFailure::class.java) {
                runBlocking {
                    AndroidLibraryStartup(context).useSelectedCatalog(spool) { _, catalog ->
                        assertEquals(1, catalog.list(null, 2).size)
                        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        "Unpublishable after grant loss"
                    }
                }
            }
            assertEquals("library_reconnect_required", late.error.safeMessageKey)
            assertTrue(retained.contentEquals(pointer.readBytes()))
            assertTrue(spool.list().orEmpty().isEmpty())
        }) { resolver, tree, _, selected, scratch ->
            val files = File(scratch, "selection-fixture").apply { check(mkdir()) }
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
            context = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            }
            spool = File(files, "verify").apply { check(mkdir()) }
            val notSelected = assertThrows(RepositoryFailure::class.java) {
                runBlocking { AndroidLibraryStartup(context).useSelectedCatalog(spool) { _, _ -> error("Unexpected selection") } }
            }
            assertEquals("library_folder_not_selected", notSelected.error.safeMessageKey)
            assertEquals(listOf("verify"), files.list().orEmpty().toList())
            val settings = File(files, "library-settings").apply { check(mkdir()) }
            val markerDir = File(settings, "folder-verifications").apply { check(mkdir()) }
            val grantDir = File(settings, "folder-grants").apply { check(mkdir()) }
            val grantId = "aaaaaaaa-aaaa-4aaa-8aaa-000000000011"
            val generation = selected.generationId
            val grant = checksummed("pristinepage-library-grant-v1\n$grantId\n1\n$tree\n")
            File(grantDir, grantId).writeBytes(grant)
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val markerUri = DocumentsContract.buildDocumentUriUsingTree(tree, "$rootId/generations/$generation.complete")
            val marker = checkNotNull(resolver.openInputStream(markerUri)).use { input ->
                val result = ByteArrayOutputStream()
                repeat(256) {
                    val next = input.read()
                    if (next == -1) return@use result.toByteArray()
                    result.write(next)
                }
                error("Expected a bounded generation marker")
            }
            pointer = File(settings, "active-library")
            val support = File(markerDir, "$grantId-$generation")
            fun selectWith(markerBytes: ByteArray) {
                support.writeBytes(markerBytes)
                pointer.writeBytes(checksummed("pristinepage-active-library-v2\n${selected.libraryId}\n2\n$grantId\n$generation\n${sha256(grant + markerBytes)}\n"))
            }
            selectWith(marker)
            runBlocking {
                val album = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
                val startup = AndroidLibraryStartup(context)
                val expected = LibraryActivation(selected.libraryId, 2)
                val listed = startup.useSelectedCatalog(spool) { _, catalog -> catalog.load(album).pages.single() }
                val reopened = startup.loadSelectedEditablePage(spool, expected, album, listed.pageId)
                assertEquals(album, reopened.documentId)
                assertEquals(listed.pageId, reopened.pageId)
                assertEquals(listed.sourceId, reopened.sourceId)
                assertEquals(2L, reopened.recipeRevision)
                // Revision 2's literal digest from the independent host fixture, not a hash recomputed with the app's codec.
                assertEquals("0d0d5f0f7fe4177c302382deebd3ac931e9102137593dabeb50b27977b53222d", reopened.recipeHash)
                assertTrue(spool.list().orEmpty().isEmpty())
                val unavailableScratch = File(files, "no-stale-editor-scratch")
                val obsoleteEditor = runCatching {
                    startup.loadSelectedEditablePage(unavailableScratch, expected.copy(number = 1), album, listed.pageId)
                }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_activation_changed", obsoleteEditor.error.safeMessageKey)
                assertFalse(unavailableScratch.exists())
                assertTrue(spool.list().orEmpty().isEmpty())
                repeat(2) {
                    AndroidLibraryStartup(context).useSelectedCatalog(spool) { activation, catalog ->
                        assertEquals(LibraryActivation(selected.libraryId, 2), activation)
                        assertEquals(2L, catalog.load(album).pages.single().recipeRevision)
                        assertFalse(files.walkTopDown().any { it.name == "original.bin" })
                    }
                }
                val stale = runCatching {
                    AndroidLibraryStartup(context).useSelectedCatalog(spool) { _, catalog ->
                        pointer.writeBytes(checksummed("pristinepage-active-library-v1\n${selected.libraryId}\n3\n-\n-\n"))
                        try {
                            val obsolete = runCatching { catalog.load(album) }.exceptionOrNull() as RepositoryFailure
                            assertEquals("library_reconnect_required", obsolete.error.safeMessageKey)
                        } finally { selectWith(marker) }
                    }
                }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_reconnect_required", stale.error.safeMessageKey)
                val wrong = marker.copyOf()
                wrong[wrong.lastIndex - 1] = if (wrong[wrong.lastIndex - 1] == '0'.code.toByte()) '1'.code.toByte() else '0'.code.toByte()
                selectWith(wrong)
                val refused = runCatching {
                    AndroidLibraryStartup(context).useSelectedCatalog(spool) { _, _ -> error("Changed recorded catalog crossed admission") }
                }.exceptionOrNull() as RepositoryFailure
                assertEquals("library_reconnect_required", refused.error.safeMessageKey)
                selectWith(marker)
            }
        }
        val retained = pointer.readBytes()
        val lost = assertThrows(RepositoryFailure::class.java) {
            runBlocking { AndroidLibraryStartup(context).useSelectedCatalog(spool) { _, _ -> error("Revoked folder returned a catalog") } }
        }
        assertEquals("library_reconnect_required", lost.error.safeMessageKey)
        assertTrue(retained.contentEquals(pointer.readBytes()))
    }

    private fun checksummed(body: String): ByteArray {
        val bytes = body.toByteArray(Charsets.US_ASCII)
        return bytes + "${sha256(bytes)}\n".toByteArray(Charsets.US_ASCII)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun populatingAWorkingRoomCatalogDoesNotMaterializeTheOriginal() = verifyJourney { _, _, reader, selected, scratch ->
        runBlocking {
            reader.openWorkingCatalog(selected) { catalog ->
                val sourceAlbum = DocumentId("aaaaaaaa-aaaa-4aaa-8aaa-000000000001")
                val album = catalog.load(sourceAlbum)
                assertEquals("Synthetic folder test", album.document.title)
                assertEquals(2L, album.document.documentRevision)
                assertEquals(1, album.pages.size)
                assertEquals(2L, album.pages.single().recipeRevision)
                assertNotNull(scratch.walkTopDown().firstOrNull { it.name == "working.sqlite" })
                assertFalse(scratch.walkTopDown().any { it.name == "original.bin" || it.name == "objects" })
            }
            repeat(4) {
                val canceled = runCatching {
                    reader.openWorkingCatalog(selected) { throw CancellationException("Canceled after the catalog opened") }
                }
                assertTrue(canceled.exceptionOrNull() is CancellationException)
            }
            reader.openWorkingCatalog(selected) { catalog -> assertEquals(1, catalog.list(null, 2).size) }
        }
        assertTrue("Only this attempt's own working catalog is retired", scratch.list().orEmpty().isEmpty())
    }

    private fun verifyJourney(
        probeWrite: Boolean = false,
        exportBackup: Boolean = false,
        backupDeath: String? = null,
        backupDeathPickerOnly: Boolean = false,
        holdReadForColdAncestry: Boolean = false,
        probeCapacityOnly: Boolean = false,
        revokeAfterProbe: ((Uri) -> Unit)? = null,
        probe: ((ContentResolver, Uri, AndroidLibraryTreeRead, AndroidLibraryTreeRead.Verified, File) -> Unit)? = null,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        val folder = InstrumentationRegistry.getArguments().getString("libraryFixtureFolder")
            ?.takeIf { it.matches(Regex("PristinePage-tree-[0-9a-f]{12}")) } ?: error("No exact synthetic folder was staged")
        val arguments = InstrumentationRegistry.getArguments()
        val originalDigest = arguments.getString("libraryFixtureOriginal")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            ?: error("No populated synthetic folder was staged")
        val expected = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Documents/$folder")
        val home = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "home:$folder")
        val exactFixtureTrees = setOf(expected.toString(), home.toString())
        val existing = { app.contentResolver.persistedUriPermissions.associate { it.uri.toString() to (it.isReadPermission to it.isWritePermission) } }
        val before = existing()
        assertFalse(before.keys.any { it in exactFixtureTrees })
        if (probeCapacityOnly) {
            for (fixtureTree in listOf(expected, home)) {
                assertEquals("The synthetic fixture already has effective write access", PackageManager.PERMISSION_DENIED,
                    app.checkUriPermission(fixtureTree, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            }
        }
        val isolatedWritableRoute = backupDeath != null || backupDeathPickerOnly || probeCapacityOnly
        val platform = LibraryFolderPickerContract(writable = isolatedWritableRoute)
        val result = AtomicReference<ActivityResult>()
        val receipt = CountDownLatch(1)
        val registration = compose.runOnUiThread {
            val activity = compose.activity
            val intent = platform.createIntent(activity, Unit).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri(requireNotNull(expected.authority), DocumentsContract.getTreeDocumentId(expected)))
            val launcher = activity.activityResultRegistry.register("library-files-native-witness", ActivityResultContracts.StartActivityForResult()) {
                result.set(it)
                receipt.countDown()
            }
            launcher.launch(intent)
            (requireNotNull(intent.component).packageName) to launcher
        }
        var readHandedOff = false
        try {
            val picker = registration.first
            if (isolatedWritableRoute) {
                compose.waitUntil(12_000) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == picker }
                selectSettingsDestination(instrumentation, picker, folder, selectFolder = !backupDeathPickerOnly, navigateFromRoot = false)
                if (backupDeathPickerOnly) {
                    cancelExactFiles(instrumentation, picker, app.packageName)
                    compose.waitUntil(10_000) { receipt.count == 0L }
                    val canceled = requireNotNull(result.get())
                    assertEquals(LibraryFolderPickerContract.Canceled, platform.parseResult(canceled.resultCode, canceled.data))
                    assertEquals(before, existing())
                    return
                }
            } else {
                // Files may briefly show navigation controls before resolving the initial URI. Do not open the drawer during that transition.
                val labels = setOf("SELECT", "Select", "SÉLECTIONNER", "Sélectionner", "Use this folder", "USE THIS FOLDER", "Choose this folder")
                val choice = await(instrumentation, picker, "exact fixture and affirmative action") {
                    it.hasText(folder) && it.hasText("catalogs") && it.hasText("generations") && labels.any { name -> it.find(name) != null }
                }
                val button = labels.firstNotNullOfOrNull { choice.find(it) } ?: error("Files did not expose a folder confirmation")
                tap(instrumentation, button)
                if (!receipt.await(4, TimeUnit.SECONDS)) {
                    val confirm = await(instrumentation, picker, "optional Files confirmation") { it.allowButton() != null }
                    tap(instrumentation, confirm.allowButton() ?: error("No Files confirmation"))
                }
            }
            assertTrue("Files did not return a selection", receipt.await(10, TimeUnit.SECONDS))
            val raw = requireNotNull(result.get())
            val selection = platform.parseResult(raw.resultCode, raw.data)
            val picked = selection as? LibraryFolderPickerContract.Picked ?: error(
                "Files returned $selection; result=${raw.resultCode}; flags=${raw.data?.flags}; " +
                    "exactTree=${raw.data?.data?.toString() == expected.toString()}; clipItems=${raw.data?.clipData?.itemCount}; " +
                    "clipMatches=${raw.data?.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri?.toString() == expected.toString()}; " +
                    resultShape(raw.data?.data, expected, folder),
            )
            assertTrue("Files returned a tree other than the exact synthetic directory", picked.uri.toString() in exactFixtureTrees)
            if (arguments.getString("libraryExpectHome") == "1") {
                assertTrue("Files did not return the exact Documents namespace", picked.uri.toString() == home.toString())
            }
            if (probeCapacityOnly) {
                assertTrue("Files did not return write permission for the synthetic capacity probe", picked.grant.returnedWrite)
                assertEquals(before, existing())
                runBlocking { LibraryBackupCapacityWitness.verifyRealProviderRefusal(app, picked.uri) }
                assertEquals(before, existing())
                return
            }
            if (backupDeath != null) {
                assertTrue(before.isEmpty())
                assertEquals(before, existing())
                runBlocking {
                    LibraryDefaultFolderExportProbe.verify(app, picked, operation = backupDeath, beforeDelivery = { completed, bindings ->
                        // No receiver is resumed or fallback exception thrown after arming death.
                        suspendCancellableCoroutine<Nothing> {
                            instrumentation.sendStatus(71, Bundle().apply {
                                putString("backupDeathOperation", completed.operationId)
                                putInt("backupDeathPid", Process.myPid())
                                putString("backupDeathReceipt", "${completed.libraryId}:${completed.generationId}")
                                putString("backupDeathBindings", bindings.joinToString(":"))
                            })
                            Process.killProcess(Process.myPid())
                        }
                    })
                }
                error("The publication must lose its process before delivering success")
            }
            if (exportBackup) {
                val temporary = AndroidLibraryWritableFolder(app)
                val other = DocumentsContract.buildTreeDocumentUri(requireNotNull(picked.uri.authority), "home:${folder}-other")
                assertTrue(runBlocking { temporary.availableFromFilesResult(picked.uri) } > 0)
                val sibling = assertThrows(IOException::class.java) { runBlocking { temporary.availableFromFilesResult(other) } }
                assertEquals("The exact library folder is not writable", sibling.message)
                var checks = 0
                val drift = object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this
                    override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int {
                        assertEquals(picked.uri, uri)
                        // Checks 1–2 guard directory query; 3 guards open, and 4 must guard delivery of that descriptor.
                        return if (++checks >= 4) PackageManager.PERMISSION_DENIED else super.checkUriPermission(uri, pid, uid, modeFlags)
                    }
                }
                val revoked = assertThrows(IOException::class.java) {
                    runBlocking { AndroidLibraryWritableFolder(drift).availableFromFilesResult(picked.uri) }
                }
                assertEquals("The exact library folder is not writable", revoked.message)
                assertEquals(4, checks)
                assertEquals("Checking temporary write access must not persist any permission", before, existing())
            }
            val handoff = LibraryFolderGrantHandoff(app)
            val uri = handoff.persistRead(picked)
            assertEquals(before + (uri.toString() to (true to false)), existing())
            if (holdReadForColdAncestry) {
                compose.runOnUiThread { registration.second.unregister() }
                LibraryAncestryGrantWitness.save(app, folder, uri, before)
                readHandedOff = true
                return
            }
            // API 28 may expose filesDir through /data/user/0 rather than the canonical app-owned storage path.
            val scratch = File(app.filesDir.canonicalFile, "tree-read-${UUID.randomUUID()}").apply { check(mkdir()) }
            val first = runBlocking { AndroidLibraryTreeRead(app, scratch).verify(uri) }
            assertEquals("9e940d7b-76c7-45ea-b5e4-0ad86f26ea13", first.libraryId)
            assertEquals("25c49d9b-02d8-418f-b982-154980d89cfb", first.generationId)
            assertEquals(1, first.albums)
            assertEquals(1, first.scans)
            // Promote only this exact fixture grant while the original picker recipient still owns its transient write permission.
            val writeObservation = if (probeWrite) runCatching {
                val destination = AndroidLibraryWritableFolder(app)
                assertThrows(IOException::class.java) { runBlocking { destination.availableBytes(uri) } }
                LibraryProviderWriteProbe.verify(app.contentResolver, uri) {
                    handoff.persistWrite(picked).also {
                        LibraryProviderMutationWitness.start().use { reads ->
                            assertTrue(runBlocking { destination.availableBytes(it) } > 0)
                            assertEquals(2, reads.readCounts().queries)
                            assertEquals(2, reads.readCounts().fileOpens)
                            assertEquals(0, reads.readCounts().assetOpens)
                            assertEquals(listOf(0, 0, 0), reads.counts())
                        }
                        LibraryProviderMutationWitness.start().use { reads ->
                            val bound = runBlocking { LibraryDescriptorAncestryWitness.verifyRecipeEditTarget(AndroidLibraryTreeRead(app, scratch), it) }
                            assertEquals(first.generationId, bound.generationId)
                            val observed = reads.readCounts()
                            assertTrue("The read backend must count resolver queries", observed.queries > 0)
                            assertTrue("The read backend must count root descriptor opens", observed.fileOpens > 0)
                            assertTrue("The read backend must count asset descriptor opens", observed.assetOpens > 0)
                            assertEquals(listOf(0, 0, 0), reads.counts())
                        }
                        val alias = if (it == home) expected else home
                        assertThrows(IOException::class.java) { runBlocking { destination.availableBytes(alias) } }
                        assertTrue(runBlocking { destination.availableBytes(it) } > 0)
                    }
                }
                assertThrows(IOException::class.java) { runBlocking { destination.availableBytes(uri) } }
            } else if (exportBackup) runCatching {
                val flag = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val backup = try { runBlocking { LibraryDefaultFolderExportProbe.verify(app, picked) } } finally {
                    if (existing()[uri.toString()]?.second == true) app.contentResolver.releasePersistableUriPermission(uri, flag)
                }
                try { reopenExportedChild(app, instrumentation, uri, backup, scratch) }
                finally { backup.assertSourceUnchanged() }
            } else null
            val different = DocumentsContract.buildTreeDocumentUri(requireNotNull(uri.authority), "primary:Documents/${folder}-different")
            val wrongRoot = assertThrows(IOException::class.java) {
                runBlocking { AndroidLibraryTreeRead(app, scratch).verify(different, first) }
             }
             assertEquals("The verified library belongs to a different selected folder", wrongRoot.message)
             compose.runOnUiThread { registration.second.unregister() }
            compose.activityRule.scenario.recreate()
            val again = runBlocking { AndroidLibraryTreeRead(app, scratch).verify(Uri.parse(uri.toString()), first) }
            assertEquals(first.generationId, again.generationId)
            val fixtureBlob = SourceBlobId("aaaaaaaa-aaaa-4aaa-8aaa-000000000003")
            val bytes = ByteArrayOutputStream()
            runBlocking { AndroidLibraryTreeRead(app, scratch).copyOriginal(again, fixtureBlob, bytes) }
            assertTrue(bytes.size() > 65_536)
            assertEquals(originalDigest, MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) })
            val unrelated = ByteArrayOutputStream()
            assertThrows(IOException::class.java) {
                runBlocking { AndroidLibraryTreeRead(app, scratch).copyOriginal(again, SourceBlobId(UUID.randomUUID().toString()), unrelated) }
            }
            assertEquals(0, unrelated.size())

            var canceledWrites = 0
            assertThrows(CancellationException::class.java) {
                runBlocking {
                    val owner = requireNotNull(currentCoroutineContext()[Job])
                    val canceledSink = onWrite {
                        if (++canceledWrites == 1) owner.cancel()
                    }
                    AndroidLibraryTreeRead(app, scratch).copyOriginal(again, fixtureBlob, canceledSink)
                }
            }
            assertEquals("Cancellation must prevent the next chunk from reaching the sink", 1, canceledWrites)
            val observation = probe?.let { runCatching { it(app.contentResolver, uri, AndroidLibraryTreeRead(app, scratch), again, scratch) } }
            if (revokeAfterProbe != null) {
                observation?.getOrThrow()
                revokeAfterProbe(uri)
            } else {
                var writes = 0
                val disposable = onWrite { length ->
                    if (++writes == 1) {
                        assertTrue("Revocation must occur before the entire original is copied", length in 1 until bytes.size())
                        app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                assertThrows(IOException::class.java) {
                    runBlocking { AndroidLibraryTreeRead(app, scratch).copyOriginal(again, fixtureBlob, disposable) }
                }
                assertTrue("The probe must revoke from an in-progress stream, not at admission", writes > 0)
            }
            assertEquals(before, existing())
            assertThrows(IOException::class.java) { runBlocking { AndroidLibraryTreeRead(app, scratch).verify(uri, first) } }
            val afterRevocation = ByteArrayOutputStream()
            assertThrows(IOException::class.java) {
                runBlocking { AndroidLibraryTreeRead(app, scratch).copyOriginal(again, fixtureBlob, afterRevocation) }
            }
            assertEquals(0, afterRevocation.size())
            writeObservation?.getOrThrow()
            observation?.getOrThrow()
        } finally {
            for (fixtureTree in exactFixtureTrees.takeUnless { readHandedOff }.orEmpty()) {
                existing()[fixtureTree]?.let { (read, write) ->
                    val modes = (if (read) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                        (if ((probeWrite || exportBackup) && write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                    if (modes != 0) app.contentResolver.releasePersistableUriPermission(Uri.parse(fixtureTree), modes)
                }
            }
            val activePackage = instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()
            if (activePackage == registration.first) instrumentalBack(instrumentation)
        }
    }

    private fun reopenExportedChild(app: Context, instrumentation: Instrumentation, parent: Uri, backup: LibraryDefaultFolderExportProbe.Backup, scratch: File) {
        val authority = requireNotNull(parent.authority)
        val id = "${DocumentsContract.getTreeDocumentId(parent)}/${backup.receipt.folderName}"
        val expected = DocumentsContract.buildTreeDocumentUri(authority, id)
        val resolver = app.contentResolver
        val before = resolver.persistedUriPermissions.associate { it.uri.toString() to (it.isReadPermission to it.isWritePermission) }
        check(expected.toString() !in before)
        val platform = LibraryFolderPickerContract()
        val result = AtomicReference<ActivityResult>()
        val received = CountDownLatch(1)
        val registration = compose.runOnUiThread {
            val activity = compose.activity
            val intent = platform.createIntent(activity, Unit)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(authority, id))
            val launcher = activity.activityResultRegistry.register("library-backup-child-witness", ActivityResultContracts.StartActivityForResult()) {
                result.set(it)
                received.countDown()
            }
            launcher.launch(intent)
            requireNotNull(intent.component).packageName to launcher
        }
        try {
            val labels = setOf("SELECT", "Select", "SÉLECTIONNER", "Sélectionner", "Use this folder", "USE THIS FOLDER", "Choose this folder")
            val choice = await(instrumentation, registration.first, "completed backup child") { root ->
                root.hasText(backup.receipt.folderName) && root.hasText("catalogs") && root.hasText("generations") &&
                    labels.any { root.find(it) != null }
            }
            tap(instrumentation, checkNotNull(labels.firstNotNullOfOrNull { choice.find(it) }))
            if (!received.await(4, TimeUnit.SECONDS)) {
                val confirmed = await(instrumentation, registration.first, "optional backup folder confirmation") { it.allowButton() != null }
                tap(instrumentation, checkNotNull(confirmed.allowButton()))
            }
            assertTrue(received.await(10, TimeUnit.SECONDS))
            val raw = checkNotNull(result.get())
            val picked = platform.parseResult(raw.resultCode, raw.data) as LibraryFolderPickerContract.Picked
            assertEquals(expected.toString(), picked.uri.toString())
            assertEquals(expected, LibraryFolderGrantHandoff(app).persistRead(picked))
            assertEquals(before + (expected.toString() to (true to false)),
                resolver.persistedUriPermissions.associate { it.uri.toString() to (it.isReadPermission to it.isWritePermission) })
            val reader = AndroidLibraryTreeRead(app, scratch)
            val verified = runBlocking { reader.verify(expected) }
            assertEquals(backup.receipt.libraryId, verified.libraryId)
            assertEquals(backup.receipt.generationId, verified.generationId)
            var file: File? = null
            val budget = ApplicationImageBudget.create(64)
            val decoder = AndroidSourceInspector(budget)
            val output = OutputSpec(backup.inspection.normalizedSize, RenderPurpose.PREVIEW)
            lateinit var escaped: ScopedCommittedOriginals
            val files = File(app.filesDir.canonicalFile, "backup-activation-witness-${UUID.randomUUID()}").apply { check(mkdir()) }
            val startup = AndroidLibraryStartup(object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            })
            val loanDirectory = File(files, "verify").apply { check(mkdir()) }
            val settings = File(files, "library-settings").apply { check(mkdir()) }
            val grantDir = File(settings, "folder-grants").apply { check(mkdir()) }
            val markers = File(settings, "folder-verifications").apply { check(mkdir()) }
            val grantId = UUID.randomUUID().toString()
            val grantBytes = checksummed("pristinepage-library-grant-v1\n$grantId\n1\n$expected\n")
            val markerUri = DocumentsContract.buildDocumentUriUsingTree(expected, "$id/generations/${verified.generationId}.complete")
            val generationBytes = checkNotNull(resolver.openInputStream(markerUri)).use { input ->
                val out = ByteArrayOutputStream()
                repeat(257) {
                    val byte = input.read()
                    if (byte == -1) return@use out.toByteArray()
                    out.write(byte)
                }
                error("The marker exceeded its maximum extent")
            }
            File(grantDir, grantId).writeBytes(grantBytes)
            File(markers, "$grantId-${verified.generationId}").writeBytes(generationBytes)
            val pointer = File(settings, "active-library")
            val recorded = checksummed("pristinepage-active-library-v2\n${verified.libraryId}\n2\n$grantId\n${verified.generationId}\n${sha256(grantBytes + generationBytes)}\n")
            pointer.writeBytes(recorded)
            runBlocking {
                startup.useSelectedLibrary(loanDirectory) { activation, catalog, sources ->
                    assertEquals(LibraryActivation(verified.libraryId, 2), activation)
                    escaped = sources
                    val page = catalog.load(backup.album).pages.single()
                    assertEquals(backup.page, page.pageId)
                    assertEquals(backup.revision, page.recipeRevision)
                    assertEquals(backup.source, page.sourceId)
                    val producer = backup.producer
                    val wrong = producer.copy(source = producer.source.copy(createdAt = producer.source.createdAt + 1))
                    val refused = runCatching {
                        sources.withOriginal(page.sourceId, wrong) { _, _ -> error("The row-only mismatch reached the original") }
                    }.exceptionOrNull() as RepositoryFailure
                    assertEquals(OperationErrorCode.INTEGRITY_FAILED, refused.error.code)
                    val bound = ScopedCommittedOriginals { source, _, consume -> sources.withOriginal(source, producer, consume) }
                    SourceDecoder(bound, decoder).decode(page.sourceId.value, output).use {
                        assertEquals(backup.inspection, it.inspection)
                        assertTrue(budget.usedBytes > 0)
                        assertFalse(files.walkTopDown().any { original -> original.name == "original.bin" })
                    }
                }
            }
            assertEquals(0L, budget.usedBytes)
            assertTrue(checkNotNull(loanDirectory.list()).isEmpty())
            assertThrows(IOException::class.java) {
                runBlocking { escaped.withOriginal(backup.source, null) { _, _ -> error("Retired catalog offered a file") } }
            }
            val successor = checksummed("pristinepage-active-library-v1\n${verified.libraryId}\n3\n-\n-\n")
            var nativeBeforeSwitch = false
            val stale = assertThrows(RepositoryFailure::class.java) {
                runBlocking {
                    startup.useSelectedLibrary(loanDirectory) { _, catalog, sources ->
                        val page = catalog.load(backup.album).pages.single()
                        val switching = SourceDecoder(sources, SourceFileDecoder { original, digest ->
                            val decoded = decoder.decodeFile(original, digest)
                            try {
                                pointer.writeBytes(successor)
                                nativeBeforeSwitch = true
                                decoded
                            } catch (failure: Throwable) {
                                decoded.close()
                                throw failure
                            }
                        })
                        switching.decode(page.sourceId.value, output).use { error("Stale activation delivered native pixels") }
                    }
                }
            }
            assertTrue(nativeBeforeSwitch)
            assertEquals("library_reconnect_required", stale.error.safeMessageKey)
            assertArrayEquals(successor, pointer.readBytes())
            assertEquals(0L, budget.usedBytes)
            assertTrue(checkNotNull(loanDirectory.list()).isEmpty())
            runBlocking {
                reader.withVerifiedOriginal(verified, backup.blob) {
                    file = it
                    assertArrayEquals(backup.original, it.readBytes())
                    assertEquals(backup.inspection, decoder.inspect(it, backup.digest))
                }
            }
            assertFalse(checkNotNull(file).exists())
            runBlocking {
                val entered = CompletableDeferred<File>()
                val loan = launch {
                    reader.withVerifiedOriginal(verified, backup.blob) {
                        entered.complete(it)
                        awaitCancellation()
                    }
                }
                file = entered.await()
                loan.cancelAndJoin()
                assertTrue(loan.isCancelled)
            }
            assertFalse(checkNotNull(file).exists())
            file = null
            var revokedInsideCodec = false
            assertThrows(IOException::class.java) {
                runBlocking {
                    reader.openWorkingOriginals(verified) { sources ->
                        val revoking = SourceDecoder(sources, SourceFileDecoder { original, digest ->
                            file = original
                            val decoded = decoder.decodeFile(original, digest)
                            try {
                                assertEquals(backup.inspection, decoded.inspection)
                                resolver.releasePersistableUriPermission(expected, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                revokedInsideCodec = true
                                decoded
                            } catch (failure: Throwable) {
                                decoded.close()
                                throw failure
                            }
                        })
                        revoking.decode(backup.source.value, output).use { error("Revoked check delivered native pixels") }
                    }
                }
            }
            assertTrue(revokedInsideCodec)
            assertFalse(checkNotNull(file).exists())
            assertEquals(0L, budget.usedBytes)
            assertThrows(IOException::class.java) {
                runBlocking { reader.withVerifiedOriginal(verified, backup.blob) { error("Revoked backup lent an original") } }
            }
            assertTrue(checkNotNull(scratch.list()).isEmpty())
        } finally {
            compose.runOnUiThread { registration.second.unregister() }
            if (resolver.persistedUriPermissions.any { it.uri.toString() == expected.toString() && it.isReadPermission }) {
                resolver.releasePersistableUriPermission(expected, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun onWrite(receiveCount: (Int) -> Unit): OutputStream = object : OutputStream() {
        override fun write(value: Int) = error("Expected a bounded bulk write")
        override fun write(bytes: ByteArray, offset: Int, length: Int) = receiveCount(length)
    }

    /** Report only structural information about a returned URI; no raw path or non-fixture title. */
    private fun resultShape(actual: Uri?, expected: Uri, folder: String): String {
        if (actual == null) return "No data URI"
        val parts = actual.pathSegments
        val id = if (DocumentsContract.isTreeUri(actual)) DocumentsContract.getTreeDocumentId(actual) else null
        val expectedId = DocumentsContract.getTreeDocumentId(expected)
        val relative = id?.substringAfter(':', missingDelimiterValue = "")
        val exactAuthority = actual.encodedAuthority == expected.encodedAuthority
        val canonical = id != null && exactAuthority &&
            DocumentsContract.buildTreeDocumentUri(requireNotNull(expected.authority), id).toString() == actual.toString()
        return "content=${actual.scheme == "content"}; authorityMatches=$exactAuthority; tree=${id != null}; " +
            "segments=${parts.size}; documentSegment=${parts.getOrNull(2) == "document"}; extras=${actual.encodedQuery != null || actual.encodedFragment != null}; " +
            "canonical=$canonical; primary=${id?.startsWith("primary:")}; exactId=${id == expectedId}; " +
            "exactRelative=${relative == "Documents/$folder"}; fixtureLeaf=${relative?.trimEnd('/')?.endsWith("/$folder")}; " +
            "trailingSlash=${id?.endsWith('/')}; slashAfterVolume=${relative?.startsWith('/')}; relativeSegments=${relative?.split('/')?.size}"
    }

    private fun await(instrumentation: Instrumentation, picker: String, stage: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 12_000
        var last: AccessibilityNodeInfo? = null
        var sawFilesWindow = false
        while (SystemClock.uptimeMillis() < deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null) last = root
            if (root?.packageName?.toString() == picker) {
                sawFilesWindow = true
                if (predicate(root)) return root
            }
            SystemClock.sleep(125)
        }
        val foreground = last?.packageName?.toString()
        val observed = if (foreground == picker) buildList { last.collectLabels(this) } else emptyList()
        error("Files did not reach $stage; foreground=$foreground; visible=$observed; filesWindowSeen=$sawFilesWindow")
    }

    private fun AccessibilityNodeInfo.collectLabels(output: MutableList<String>) {
        if (output.size >= 32) return
        if (isVisibleToUser && (text != null || contentDescription != null)) {
            output += listOf(text, contentDescription, viewIdResourceName).filterNotNull()
                .joinToString(" / ") { value -> value.take(100).toString().filterNot(Char::isISOControl) }
        }
        for (i in 0 until childCount) getChild(i)?.collectLabels(output)
    }
    private fun AccessibilityNodeInfo.hasText(value: String) = find(value) != null
    private fun AccessibilityNodeInfo.allowButton() = find("Allow") ?: find("ALLOW") ?: find("Autoriser") ?: find("AUTORISER")

    private fun AccessibilityNodeInfo.find(value: String): AccessibilityNodeInfo? {
        if (isVisibleToUser && (text?.toString() == value || contentDescription?.toString() == value)) return this
        for (i in 0 until childCount) getChild(i)?.find(value)?.let { return it }
        return null
    }

    private fun tap(instrumentation: Instrumentation, node: AccessibilityNodeInfo) {
        val bounds = Rect().also(node::getBoundsInScreen)
        check(node.isEnabled && node.isVisibleToUser && !bounds.isEmpty)
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally { event.recycle() }
        }
    }

    private fun instrumentalBack(instrumentation: Instrumentation) {
        instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }
}
