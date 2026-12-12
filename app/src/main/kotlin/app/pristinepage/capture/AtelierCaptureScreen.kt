package app.pristinepage.capture

import android.Manifest
import android.content.pm.PackageManager
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pristinepage.R
import app.pristinepage.batch.BatchPageNote
import app.pristinepage.batch.BatchPageProgress
import app.pristinepage.batch.BatchRunState
import app.pristinepage.batch.BatchStage
import app.pristinepage.batch.BatchStageStatus
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.design.CarnetViewfinderTheme
import app.pristinepage.editor.PageEditorScreen
import app.pristinepage.editor.shapeBlocksApply
import app.pristinepage.image.preview.OriginalPreviewBitmap
import app.pristinepage.library.LibraryPhotoResult
import app.pristinepage.library.acquisitionError
import app.pristinepage.library.errorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AtelierCaptureScreen(
    state: AtelierCaptureState, owner: AtelierCaptureViewModel, registry: ActivityResultRegistry, grid: Boolean,
    window: Window,
    loadOriginal: suspend (String) -> OriginalPreviewBitmap,
    loadQueueTile: suspend (String) -> OriginalPreviewBitmap,
) {
    val draft = state.draft
    val batch = state.batch
    if (batch != null) {
        BatchAutoProgressScreen(batch, owner::cancelBatch)
        return
    }
    var confirmExit by rememberSaveable { mutableStateOf(false) }
    var review by rememberSaveable { mutableStateOf(false) }
    var confirmSkip by rememberSaveable { mutableStateOf(false) }
    val editor = state.editor
    val edit = editor?.state?.collectAsStateWithLifecycle()?.value
    val preview = editor?.preview?.collectAsStateWithLifecycle()?.value
    val canLeave = !state.busy && state.request == null && edit?.saving != true
    fun askBeforeLeaving() {
        editor?.cancelGeometryAnalysis()
        confirmExit = true
    }
    fun back() {
        if (!canLeave) return
        if (state.frozenReview) { owner.leave(abandon = false); return }
        if (review && draft?.editing == false) { review = false; return }
        if (draft?.pages.isNullOrEmpty() && draft?.pending == null && !state.photoNeedsRefresh) owner.leave(abandon = true)
        else askBeforeLeaving()
    }
    BackHandler { back() }
    if (state.frozenReview) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.atelier_selected_frozen_review), style = MaterialTheme.typography.headlineSmall)
            if (state.saveNeedsCheck) Text(stringResource(R.string.atelier_selected_save_unconfirmed))
            else {
                Text(stringResource(R.string.atelier_import_count, draft?.pages?.size ?: 0))
                state.error?.let { Text(acquisitionError(it), color = MaterialTheme.colorScheme.error) }
                Button(owner::saveFrozenSelected, enabled = !state.busy) { Text(stringResource(R.string.atelier_wizard_save)) }
            }
            TextButton({ owner.leave(false) }, enabled = !state.busy) { Text(stringResource(R.string.atelier_back)) }
        }
    } else if (state.resumeChoice) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.atelier_import_resume_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(if (draft?.target == null) R.string.atelier_import_resume_new else R.string.atelier_import_resume_append))
            state.error?.let { Text(acquisitionError(it), color = MaterialTheme.colorScheme.error) }
            Button(owner::resumeChoice, enabled = !state.busy) { Text(stringResource(R.string.atelier_import_resume)) }
            TextButton({ owner.leave(false) }, enabled = !state.busy) { Text(stringResource(R.string.atelier_back)) }
            TextButton({ confirmExit = true }, enabled = !state.busy && draft?.pending == null && !state.photoNeedsRefresh,
                modifier = Modifier.testTag("atelier-resume-abandon")) { Text(stringResource(R.string.atelier_import_abandon)) }
        }
    } else
    if (draft?.editing == true && editor != null && edit != null && preview != null) {
        val selected = draft.selected
        val move = !state.busy && !state.saveNeedsCheck && edit.page != null && !edit.saving && !edit.loading && !edit.shapeBlocksApply(preview)
        val step = listOf(R.string.atelier_wizard_frame, R.string.atelier_rotation, R.string.editor_looks)[draft.step]
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Text(stringResource(R.string.atelier_wizard_progress, draft.step + 1, stringResource(step)),
                Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                draft.pages.forEachIndexed { index, page ->
                    FilterChip(selected == page.pageId, { owner.navigate(page.pageId, draft.step) },
                        { Text(stringResource(R.string.page_number, index + 1)) }, enabled = move)
                }
            }
            state.error?.let { Text(acquisitionError(it), color = MaterialTheme.colorScheme.error) }
            state.unavailableCorrection?.takeIf { draft.step == 2 }?.let {
                Text(stringResource(R.string.atelier_remembered_correction_unavailable, stringResource(it.label)),
                    modifier = Modifier.padding(horizontal = 12.dp))
            }
            Box(Modifier.weight(1f)) {
                key(editor, draft.step) {
                    PageEditorScreen(loadOriginal = loadOriginal, guidedStep = draft.step,
                         guidedBusy = state.busy || state.saveNeedsCheck || confirmExit || confirmSkip,
                        guidedCorrectionSeedRevision = state.correctionSeedRevision,
                        guidedOutlineMessage = when (state.outlineHint) {
                            GuidedOutlineHint.NO_EDGES -> R.string.atelier_frame_no_edges
                            GuidedOutlineHint.UNAVAILABLE -> R.string.atelier_remembered_outline_unavailable
                            GuidedOutlineHint.NEURAL_REVIEW -> R.string.atelier_remembered_neural_outline
                            GuidedOutlineHint.UNKNOWN -> R.string.atelier_remembered_outline_unknown
                            null -> null
                        },
                         guidedNeuralOutline = state.outlineHint == GuidedOutlineHint.NEURAL_REVIEW,
                         guidedRotationMessage = if (!state.unverifiedOrientation) null
                             else if (state.selectedFolder) R.string.atelier_rotation_review
                             else R.string.atelier_rotation_review_ocr)
                        .Content(editor, ::askBeforeLeaving)
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    if (draft.step == 0) owner.addMore() else selected?.let { owner.navigate(it, draft.step - 1) }
                }, enabled = move) { Text(stringResource(if (draft.step == 0) R.string.atelier_add_pages else R.string.atelier_back)) }
                if (draft.step == 0) TextButton({ editor.cancelGeometryAnalysis(); confirmSkip = true }, enabled = canLeave,
                    modifier = Modifier.testTag("atelier-wizard-skip-frame")) { Text(stringResource(R.string.atelier_wizard_skip_frame)) }
                if (state.saveNeedsCheck) {
                    Button(owner::checkSave, enabled = !state.busy) { Text(stringResource(R.string.atelier_wizard_check_save)) }
                } else {
                    Button(onClick = {
                        if (draft.step == 2) owner.save() else selected?.let { owner.navigate(it, draft.step + 1) }
                    }, enabled = move, modifier = Modifier.testTag("atelier-wizard-next")) {
                        Text(stringResource(if (draft.step == 2) R.string.atelier_wizard_save else R.string.atelier_wizard_next))
                    }
                }
            }
        }
    } else if ((review || state.batchMode || state.batchCanceled || state.saveNeedsCheck) && draft != null) {
        // The review pane must remain usable when large fonts, import-issue rows or a larger bottom inset make the
        // content taller than the viewport. Scroll the whole pane so the primary action is always reachable.
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.atelier_review_import), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.atelier_import_count, draft.pages.size))
            AtelierImportStrip(draft.pages, loadQueueTile)
            FilterChip(
                selected = state.batchMode,
                onClick = { owner.setBatchMode(!state.batchMode) },
                enabled = !state.busy,
                label = { Text(stringResource(R.string.batch_mode)) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("batch-mode-toggle"),
            )
            // The cancellation outcome and the long mode description occupy the same band on a 1280x720 screen.
            // Showing both pushed the retry action below the safe area; the outcome message alone explains the state.
            if (state.batchMode && !state.batchCanceled) {
                Text(stringResource(R.string.batch_mode_description), style = MaterialTheme.typography.bodySmall)
            }
            state.error?.let { Text(acquisitionError(it), color = MaterialTheme.colorScheme.error) }
            if (state.batchCanceled) Text(stringResource(R.string.batch_canceled))
            if (state.saveNeedsCheck) Button(owner::checkSave, enabled = !state.busy) { Text(stringResource(R.string.atelier_wizard_check_save)) }
            AtelierImportFeedback(state.importIssues)
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton({ review = false; owner.setBatchMode(false) },
                enabled = !state.busy && !state.saveNeedsCheck && !draft.editing) {
                Text(stringResource(R.string.atelier_review_add_more))
            }
            if (state.batchMode) TextButton({ review = true; owner.setBatchMode(false) }, enabled = !state.busy,
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.batch_use_manual)) }
            Button(
                onClick = if (state.batchMode) owner::startBatch else owner::finish,
                enabled = !state.busy && !state.saveNeedsCheck && !draft.editing && draft.pending == null &&
                    draft.pages.isNotEmpty() && !state.photoNeedsRefresh,
                modifier = Modifier.testTag(if (state.batchMode) "batch-start" else "atelier-finish-import"),
            ) {
                Text(if (state.batchMode) stringResource(R.string.batch_start, draft.pages.size)
                    else stringResource(R.string.atelier_finish_import))
            }
        }
    } else {
        DisposableEffect(window) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            val lightStatus = bars.isAppearanceLightStatusBars
            val lightNavigation = bars.isAppearanceLightNavigationBars
            bars.isAppearanceLightStatusBars = false
            bars.isAppearanceLightNavigationBars = false
            onDispose {
                bars.isAppearanceLightStatusBars = lightStatus
                bars.isAppearanceLightNavigationBars = lightNavigation
            }
        }
        CarnetViewfinderTheme {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                AtelierViewfinder(state, owner, registry, grid, ::back, { review = true }, loadQueueTile)
            }
        }
    }
    LaunchedEffect(draft?.editing) { if (draft?.editing == true && !state.batchMode) review = false }
    if (confirmSkip && draft?.editing == true && draft.step == 0) AlertDialog(
        onDismissRequest = { confirmSkip = false },
        title = { Text(stringResource(R.string.atelier_wizard_skip_frame_title)) },
        text = { Text(stringResource(R.string.atelier_wizard_skip_frame_body)) },
        confirmButton = { TextButton({ confirmSkip = false; owner.skipPerspective() },
            enabled = canLeave, modifier = Modifier.testTag("atelier-wizard-confirm-skip")) { Text(stringResource(R.string.atelier_wizard_skip_frame)) } },
        dismissButton = { TextButton({ confirmSkip = false }) { Text(stringResource(R.string.atelier_batch_keep)) } },
    )
    if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false },
        title = { Text(stringResource(R.string.atelier_import_pause)) },
        text = { Text(stringResource(if (edit?.dirty == true) R.string.atelier_import_pause_dirty_body else R.string.atelier_import_pause_body)) },
        confirmButton = { TextButton({ confirmExit = false; owner.leave(false) }, enabled = canLeave) {
            Text(stringResource(R.string.atelier_import_keep_draft))
        } },
        dismissButton = {
                TextButton({ confirmExit = false; owner.leave(true) },
                    enabled = canLeave && draft?.pending == null && !state.photoNeedsRefresh && !state.saveNeedsCheck,
                    modifier = Modifier.testTag("atelier-resume-abandon-confirm")) {
                Text(stringResource(R.string.atelier_import_abandon))
            }
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AtelierViewfinder(state: AtelierCaptureState, owner: AtelierCaptureViewModel, registry: ActivityResultRegistry,
    grid: Boolean, back: () -> Unit, review: () -> Unit, loadOriginal: suspend (String) -> OriginalPreviewBitmap) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val draft = state.draft
    var sources by rememberSaveable { mutableStateOf(false) }
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var cameraError by remember { mutableStateOf<OperationErrorCode?>(null) }
    var ready by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<CameraController?>(null) }
    var activeShot by remember { mutableStateOf<PhotoImportRequest?>(null) }
    var cameraEpoch by remember { mutableIntStateOf(0) }
    var flash by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    val request = state.request
    if (request != null && request.kind != PhotoImportKind.CAMERA) {
        DisposableEffect(registry, request) {
            val registration = PhotoPickerRegistration(registry, request) { origin, result ->
                val handoff = when (result) {
                    is PhotoSelection.Selected -> LibraryPhotoResult.Selected(result.uris.map { it.toString() }, result.offeredReadFlags)
                    is PhotoSelection.Rejected -> LibraryPhotoResult.Rejected(result.error)
                    PhotoSelection.Canceled -> LibraryPhotoResult.Canceled
                }
                owner.delivered(origin, handoff)
            }
            if (owner.claim(request)) try { registration.launch() } catch (_: RuntimeException) {
                owner.delivered(request, LibraryPhotoResult.Rejected(OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "picker_unavailable", null)))
            }
            onDispose { registration.close() }
        }
    }
    LaunchedEffect(request) {
        if (request?.kind == PhotoImportKind.CAMERA) {
            // The durable reservation may finish after CameraX loses its stream. Never hold the draft hostage to an unstarted still.
            withTimeoutOrNull(6_000) { snapshotFlow { ready || !granted || cameraError != null }.first { it } }
            if (!owner.claim(request)) return@LaunchedEffect
            if (!ready || !granted) {
                owner.delivered(request, LibraryPhotoResult.Rejected(OperationError(
                    if (granted) OperationErrorCode.PROVIDER_UNAVAILABLE else OperationErrorCode.PERMISSION_LOST,
                    false, "camera_not_ready", null)))
                return@LaunchedEffect
            }
            activeShot = request
            if (camera?.takePhoto(CaptureStage(context, request.batchId), flash) != true) {
                activeShot = null
                owner.delivered(request, LibraryPhotoResult.Rejected(OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "camera_not_ready", null)))
            }
        }
    }
    val idle = draft != null && !state.busy && !state.photoNeedsRefresh && request == null && draft.pending == null
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(back, enabled = !state.busy) { Text(stringResource(R.string.atelier_back)) }
            Text(stringResource(R.string.take_photo), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.atelier_import_count, draft?.pages?.size ?: 0))
        }
        state.error?.let { Text(acquisitionError(it), color = MaterialTheme.colorScheme.error) }
        AtelierImportFeedback(state.importIssues)
        cameraError?.let { Text(errorText(it), color = MaterialTheme.colorScheme.error) }
        if (granted && cameraError != null && !ready && idle) {
            TextButton({ cameraError = null; cameraEpoch++ }) { Text(stringResource(R.string.atelier_camera_retry)) }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.photoNeedsRefresh && !state.busy) {
            TextButton(owner::refreshPhoto) { Text(stringResource(R.string.atelier_import_refresh)) }
        } else if (draft?.pending != null && request == null && !state.busy) {
            Text(stringResource(R.string.atelier_import_interrupted))
            TextButton(owner::cancelPending) { Text(stringResource(R.string.atelier_import_clear_pending)) }
        }
        Box(Modifier.fillMaxWidth().weight(1f).clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
            if (granted && draft != null) {
                val preview = remember(context) { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
                AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize().testTag("camera-preview"))
                DisposableEffect(lifecycle, preview, draft.id, cameraEpoch) {
                    val controller = CameraController(context, lifecycle, preview, null, { ready = it }) { result ->
                        val shot = activeShot
                        activeShot = null
                        if (shot != null) {
                            cameraEpoch++
                            owner.delivered(shot, result)
                        }
                        else { cameraError = (result as? LibraryPhotoResult.Rejected)?.error?.code; false }
                    }
                    camera = controller
                    onDispose { controller.close(); if (camera === controller) { camera = null; ready = false } }
                }
                if (ready && grid) Canvas(Modifier.fillMaxSize().testTag("atelier-camera-grid")) {
                    for (i in 1..2) {
                        val x = size.width * i / 3; val y = size.height * i / 3
                        val line = Color.White.copy(alpha = .45f)
                        drawLine(line, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        drawLine(line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                }
                if (idle && ready && camera?.hasFlash == true) {
                    FilterChip(flash, { flash = !flash }, { Text(stringResource(if (flash) R.string.atelier_flash_on else R.string.atelier_flash_off)) },
                        colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).heightIn(min = 48.dp).testTag("atelier-camera-flash"))
                }
            } else if (draft != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.atelier_import_without_camera))
                TextButton({ permission.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.atelier_import_retry_camera)) }
            }
        }
        if (draft?.pages?.isNotEmpty() == true) AtelierImportStrip(draft.pages, loadOriginal)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton({ sources = true }, enabled = idle, modifier = Modifier.testTag("atelier-camera-import")) {
                Icon(painterResource(R.drawable.ic_atelier_import_grid), stringResource(R.string.atelier_import_sources))
            }
            Button({ owner.reserve(PhotoImportKind.CAMERA) }, enabled = idle && ready, modifier = Modifier.testTag("camera-shutter")) {
                Text(stringResource(R.string.camera_shutter))
            }
            TextButton(review, enabled = idle && draft.pages.isNotEmpty(), modifier = Modifier.testTag("atelier-review-import")) {
                Text(stringResource(R.string.atelier_review_import))
            }
        }
    }
    if (sources) ModalBottomSheet(onDismissRequest = { sources = false }) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(R.string.atelier_import_sources), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.atelier_import_sdr_note), style = MaterialTheme.typography.bodySmall)
            TextButton({ sources = false; owner.reserve(PhotoImportKind.GALLERY) }, modifier = Modifier.testTag("atelier-import-gallery")) {
                Text(stringResource(R.string.atelier_import_gallery))
            }
            TextButton({ sources = false; owner.reserve(PhotoImportKind.FILES) }, modifier = Modifier.testTag("atelier-import-files")) {
                Text(stringResource(R.string.atelier_import_files))
            }
        }
    }
}

@Composable private fun BatchAutoProgressScreen(batch: BatchRunState, cancel: () -> Unit) {
    // Back must not finish the Activity while the private draft is being checkpointed. A publish in progress is not cancelable.
    BackHandler { if (!batch.saving) cancel() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.batch_processing_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.atelier_import_count, batch.pages.size))
        val terminal = setOf(BatchStageStatus.DONE, BatchStageStatus.DEGRADED, BatchStageStatus.UNRESOLVED,
            BatchStageStatus.REFUSED, BatchStageStatus.FAILED, BatchStageStatus.SKIPPED, BatchStageStatus.QUEUED)
        val completed = batch.pages.count { page ->
            page.stages.filterKeys { it != BatchStage.OCR }.values.all { it in terminal }
        }
        Text(stringResource(R.string.batch_progress_count, completed, batch.pages.size))
        LinearProgressIndicator(Modifier.fillMaxWidth())
        if (batch.saving) Text(stringResource(R.string.batch_saving))
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(batch.pages, key = { it.pageId.value }) { page -> BatchPageRow(page) }
        }
        if (!batch.saving) Button(cancel, Modifier.heightIn(min = 48.dp).testTag("batch-cancel")) {
            Text(stringResource(R.string.batch_cancel))
        }
    }
}

@Composable private fun BatchPageRow(page: BatchPageProgress) {
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth().testTag("batch-page-${page.ordinal}")) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.batch_page_label, page.ordinal), style = MaterialTheme.typography.titleSmall)
            for (stage in BatchStage.entries) {
                val status = page.stages[stage] ?: BatchStageStatus.PENDING
                val color = when {
                    status == BatchStageStatus.FAILED -> MaterialTheme.colorScheme.error
                    status == BatchStageStatus.UNRESOLVED || status == BatchStageStatus.REFUSED -> MaterialTheme.colorScheme.tertiary
                    status == BatchStageStatus.DEGRADED -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text("${batchStageLabel(stage)}: ${batchStatusLabel(stage, status)}",
                    style = MaterialTheme.typography.bodySmall, color = color)
            }
            val notes = page.fallbackNotes
            val primary = page.note?.takeUnless {
                (it == BatchPageNote.NEURAL_UNAVAILABLE || it == BatchPageNote.NEURAL_NO_PROPOSAL) &&
                    (BatchPageNote.OUTLINE_CLASSICAL_FALLBACK in notes || BatchPageNote.OUTLINE_WHOLE_IMAGE_FALLBACK in notes)
            }
            for (note in notes + listOfNotNull(primary)) {
                Text(batchNoteLabel(note), style = MaterialTheme.typography.bodySmall,
                    color = if (page.stages.values.any { it == BatchStageStatus.FAILED }) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable internal fun BatchFallbackNotice(notes: List<BatchPageNote>, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.batch_fallback_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                notes.forEach { Text(batchNoteLabel(it)) }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.atelier_close)) } },
    )
}

@Composable internal fun SelectedRecoveryNotice(notice: SelectedAtelierNotice, dismiss: () -> Unit) {
    if (notice.reviewRecoveredPages) {
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.atelier_selected_recovered_saved)) },
            text = { Text(stringResource(R.string.atelier_selected_recovered_review)) },
            confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.atelier_close)) } },
        )
    } else {
        BatchFallbackNotice(notice.fallbacks.toList(), dismiss)
    }
}

@Composable private fun batchStageLabel(stage: BatchStage): String = stringResource(when (stage) {
    BatchStage.ORIENTATION -> R.string.batch_step_orientation
    BatchStage.GEOMETRY -> R.string.batch_step_geometry
    BatchStage.ILLUMINATION -> R.string.batch_step_illumination
    BatchStage.OCR -> R.string.batch_step_ocr
})

@Composable private fun batchStatusLabel(stage: BatchStage, status: BatchStageStatus): String = stringResource(when {
    stage == BatchStage.OCR && status == BatchStageStatus.QUEUED -> R.string.batch_status_queued
    status == BatchStageStatus.PENDING -> R.string.batch_status_pending
    status == BatchStageStatus.RUNNING -> R.string.batch_status_running
    status == BatchStageStatus.DONE -> R.string.batch_status_done
    status == BatchStageStatus.DEGRADED -> R.string.batch_status_degraded
    status == BatchStageStatus.UNRESOLVED -> R.string.batch_status_needs_review
    status == BatchStageStatus.REFUSED -> R.string.batch_status_refused
    status == BatchStageStatus.FAILED -> R.string.batch_status_failed
    status == BatchStageStatus.SKIPPED -> R.string.batch_status_skipped
    else -> R.string.batch_status_queued
})

@Composable private fun batchNoteLabel(note: BatchPageNote): String = stringResource(when (note) {
    BatchPageNote.ORIENTATION_AMBIGUOUS -> R.string.batch_note_orientation_ambiguous
    BatchPageNote.ORIENTATION_UPSIDE_DOWN -> R.string.batch_note_orientation_upside_down
    BatchPageNote.NEURAL_UNAVAILABLE -> R.string.batch_note_neural_unavailable
    BatchPageNote.NEURAL_NO_PROPOSAL -> R.string.batch_note_neural_no_proposal
    BatchPageNote.OUTLINE_CLASSICAL_FALLBACK -> R.string.batch_note_outline_classical_fallback
    BatchPageNote.OUTLINE_WHOLE_IMAGE_FALLBACK -> R.string.batch_note_outline_whole_image_fallback
    BatchPageNote.NO_PAGE_BOUNDARY -> R.string.batch_note_no_page_boundary
    BatchPageNote.GEOMETRY_FALLBACK -> R.string.batch_note_geometry_fallback
    BatchPageNote.APPEARANCE_FALLBACK -> R.string.batch_note_appearance_fallback
    BatchPageNote.NO_ENHANCEMENT_FALLBACK -> R.string.batch_note_no_enhancement_fallback
    BatchPageNote.SOURCE_UNAVAILABLE -> R.string.batch_note_source_unavailable
    BatchPageNote.CONFLICT -> R.string.batch_note_conflict
    BatchPageNote.PROCESSING_FAILED -> R.string.batch_note_processing_failed
    BatchPageNote.RESOURCE_LIMIT -> R.string.batch_note_resource_limit
    BatchPageNote.STORAGE_FAILED -> R.string.batch_note_storage_failed
    BatchPageNote.OCR_QUEUED -> R.string.batch_note_ocr_queued
    BatchPageNote.OCR_UNAVAILABLE -> R.string.batch_note_ocr_unavailable
    BatchPageNote.OCR_NEEDS_REVIEW -> R.string.batch_note_ocr_needs_review
    BatchPageNote.OSD_UNAVAILABLE -> R.string.batch_note_osd_unavailable
    BatchPageNote.SHAPE_NO_FRAME -> R.string.batch_note_shape_no_frame
    BatchPageNote.SHAPE_NO_PROPOSAL -> R.string.batch_note_shape_no_proposal
    BatchPageNote.SHAPE_RESOURCE_LIMIT -> R.string.batch_note_shape_resources
    BatchPageNote.SHAPE_RENDER_REFUSED -> R.string.batch_note_shape_render_refused
    BatchPageNote.SHAPE_EDITED_PAGE_RETAINED -> R.string.batch_note_shape_existing_retained
})

@Composable private fun AtelierImportFeedback(issues: List<AtelierImportIssue>) {
    var details by remember(issues) { mutableStateOf(false) }
    issues.firstOrNull { it.position == null }?.error?.let {
        Text(acquisitionError(it), color = MaterialTheme.colorScheme.error)
    }
    val items = issues.filter { it.position != null }
    if (items.isEmpty()) return
    TextButton({ details = true }, modifier = Modifier.testTag("atelier-import-issues")) {
        Text(stringResource(R.string.atelier_import_issues, items.size))
    }
    if (details) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text(stringResource(R.string.atelier_import_issue_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in items) {
                    val position = checkNotNull(item.position)
                    val error = item.error
                    Text(if (error == null) stringResource(R.string.atelier_import_item_pending, position)
                        else stringResource(R.string.item_rejected, position, acquisitionError(error)))
                }
            }
        },
        confirmButton = { TextButton({ details = false }) { Text(stringResource(R.string.atelier_close)) } },
    )
}

@Composable private fun AtelierImportStrip(pages: List<DocumentPage>, load: suspend (String) -> OriginalPreviewBitmap) {
    // Only visible queue tiles retain a small display; originals still go through the verified full-source decoder.
    LazyRow(Modifier.fillMaxWidth().testTag("atelier-import-queue"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(pages, key = { it.pageId.value }) { page ->
            var thumbnail by remember(page.sourceId) { mutableStateOf<OriginalPreviewBitmap?>(null) }
            var failed by remember(page.sourceId) { mutableStateOf(false) }
            LaunchedEffect(page.sourceId) {
                var owned: OriginalPreviewBitmap? = null
                try {
                    owned = load(page.sourceId.value)
                    thumbnail = owned
                    awaitCancellation()
                } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) { failed = true }
                finally { thumbnail = null; owned?.close() }
            }
            Surface(shape = MaterialTheme.shapes.small, tonalElevation = 2.dp) {
                Box(Modifier.size(60.dp), contentAlignment = Alignment.Center) {
                    val preview = thumbnail
                    if (preview != null) Image(preview.bitmap.asImageBitmap(), stringResource(R.string.page_number, page.ordinal + 1),
                        Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else if (failed) Text(stringResource(R.string.page_number, page.ordinal + 1))
                    else CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}
