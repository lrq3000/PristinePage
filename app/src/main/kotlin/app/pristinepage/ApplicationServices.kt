package app.pristinepage

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrError
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.capture.GuidedDefaultMethodPublication
import app.pristinepage.capture.PhotoImportController
import app.pristinepage.capture.SelectedAlbumPublicationObserver
import app.pristinepage.capture.PhotoImportKind
import app.pristinepage.capture.PhotoImportRequest
import app.pristinepage.capture.SelectedAtelierDraftActions
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryBackupHistory
import app.pristinepage.data.library.DefaultImportStatus
import app.pristinepage.data.library.DefaultLibraryOperations
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.SelectedAtelierAppendTarget
import app.pristinepage.data.library.SelectedAtelierDraftStore
import app.pristinepage.data.library.LibraryFolderExportReceipt
import app.pristinepage.data.library.LibraryFolderExportRequest
import app.pristinepage.data.library.LibraryFolderExportState
import app.pristinepage.data.library.SelectedLibraryOcr
import app.pristinepage.data.model.AlbumOrder
import app.pristinepage.data.model.AlbumPage
import app.pristinepage.data.model.AlbumPosition
import app.pristinepage.data.model.BatchRecipeChange
import app.pristinepage.data.model.ConfirmationId
import app.pristinepage.data.model.DocumentDeletionReceipt
import app.pristinepage.data.model.DocumentDeletionReview
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.DocumentSummary
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.ExportSettings
import app.pristinepage.data.model.ImportSessionId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RecoveryReport
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.UndoId
import app.pristinepage.editor.EditorIdentity
import app.pristinepage.editor.BatchCorrectionProof
import app.pristinepage.editor.BatchPreviewDelivery
import app.pristinepage.editor.SelectedEditorSaveDelivery
import app.pristinepage.data.library.CatalogRevisionSpendUnconfirmed
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.repository.PrivateImportStore
import app.pristinepage.data.repository.ImportSessionLifecycle
import app.pristinepage.data.repository.AtelierAcquisition
import app.pristinepage.data.repository.AlbumSearchQuery
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.AtelierSavedPages
import app.pristinepage.data.repository.DocumentCatalog
import app.pristinepage.data.repository.DocumentRepository
import app.pristinepage.data.repository.EditablePages
import app.pristinepage.data.repository.SourceInput
import app.pristinepage.data.repository.SavedOcrWork
import app.pristinepage.data.repository.SavedOcrWork.TextSaveOutcome
import app.pristinepage.data.repository.SourceMetadataQuery
import app.pristinepage.data.repository.ImportInitializationCleanup
import app.pristinepage.data.repository.NamedAlbumExports
import app.pristinepage.data.repository.NamedExportRequest
import app.pristinepage.data.repository.NamedExportTicket
import app.pristinepage.export.NamedExportWake
import app.pristinepage.export.ExportPagePlan
import app.pristinepage.image.decode.AndroidSourceInspector
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.image.decode.SourceDecoder
import app.pristinepage.image.export.AlbumArtifactEncoder
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.image.render.DefaultRenderCoordinator
import app.pristinepage.image.render.GeometryEngine
import app.pristinepage.image.render.AppearanceEngine
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.image.provider.ProviderAppearanceRuntime
import app.pristinepage.image.ocr.SavedOcrPreparer
import app.pristinepage.image.preview.OriginalPreviewBitmap
import app.pristinepage.image.preview.OriginalPreviewBitmapLoader
import app.pristinepage.image.preview.OriginalPreviewLoader
import app.pristinepage.image.preview.RenderedPreviewBitmap
import app.pristinepage.image.preview.RenderedPreviewBitmapLoader
import app.pristinepage.library.LibraryBackupConfirmation
import app.pristinepage.library.LibraryBackupPickerRegistration
import app.pristinepage.library.LibraryFolderGrantHandoff
import app.pristinepage.library.AtelierThumbnailLoader
import app.pristinepage.library.AlbumExportReview
import app.pristinepage.library.HomePageCursor
import app.pristinepage.library.HomePageSearchHit
import app.pristinepage.library.HomePageSearchPage
import app.pristinepage.library.LibraryStartup
import app.pristinepage.library.SelectedAlbumRenameProgress
import app.pristinepage.library.LibraryFolderPickerContract
import app.pristinepage.library.queryHomePages
import java.io.FileNotFoundException
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An explicit application-owned composition, not an Activity-scoped allowance or a global lookup registry. Construction opens no DB/provider; the first suspending request serializes initialization and actual recovery. A failed/canceled initialization is not cached as a clean startup. */
class ApplicationServices internal constructor(context: Context, internal val budget: ImageAllocationBudget, private val provider: SourceInput,
    openNeural: (Context, ImageAllocationBudget, ProviderAppearanceRuntime?) -> NeuralPageDetection,
    private val appearanceFactory: (Context, ImageAllocationBudget) -> ProviderAppearanceRuntime?) {
    constructor(context: Context, budget: ImageAllocationBudget, provider: SourceInput,
        appearanceFactory: (Context, ImageAllocationBudget) -> ProviderAppearanceRuntime? = { _, _ -> null }) :
        this(context, budget, provider, { c, b, runtime ->
            if (runtime != null) NeuralPageDetection.open(c, b, runtime)
            else NeuralPageDetection.openWithoutAppearance(c, b)
        }, appearanceFactory)

    /** Test and host composition seam with an explicit neural detector factory. */
    constructor(context: Context, budget: ImageAllocationBudget, provider: SourceInput,
        openNeural: (Context, ImageAllocationBudget, ProviderAppearanceRuntime?) -> NeuralPageDetection) :
        this(context, budget, provider, openNeural, { _, _ -> null })
    private companion object {
        val displayNames = OptionalSourceDisplayName(Dispatchers.IO.asExecutor(), timeoutMillis = 750)

        fun defaultSourceInput(context: Context): SourceInput = object : SourceInput {
            private val resolver = context.applicationContext.contentResolver

            override fun open(boundReference: String): java.io.InputStream {
                // SourceStore has already checked the exact private binding; do not expand the foreground photo route into an arbitrary file/network URI loader.
                val uri = Uri.parse(boundReference)
                require(uri.scheme == "content")
                return resolver.openInputStream(uri) ?: throw FileNotFoundException("Selected source is unavailable")
            }

            override suspend fun suggestedDisplayName(boundReference: String): String? {
                val uri = Uri.parse(boundReference)
                if (uri.scheme != "content" || uri.authority == "${context.packageName}.capture-staging") return null
                return displayNames.read {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.count != 1 || !it.moveToFirst()) return@use null
                        val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index < 0 || it.getType(index) != android.database.Cursor.FIELD_TYPE_STRING) return@use null
                        it.getString(index)?.takeIf { name -> name.length <= 160 }
                    }
                }
            }
        }
    }

    private val context = context.applicationContext
    private val appearanceRuntime by lazy { appearanceFactory(this.context, budget) }
    private val neuralGeometry by lazy { openNeural(this.context, budget, appearanceRuntime) }

    internal fun providerAppearanceRuntime(): ProviderAppearanceRuntime? = appearanceRuntime
    internal fun batchDocQuadReady(checkpoint: () -> Unit): Boolean =
        neuralGeometry.availability(checkpoint) == NeuralPageDetection.Availability.READY

    internal suspend fun batchRecipeAdmission(pages: List<EditablePage>): app.pristinepage.image.render.ClassicalRecipeAdmission {
        // Draft gestures are synchronous on Main. Take one capability snapshot for the draft; the actual repository save rechecks.
        val available = pages.any { it.recipe.geometry is app.pristinepage.core.recipe.GeometryRecipe.RoughCropDewarp } &&
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                neuralGeometry.curvedAvailability { job.ensureActive() } == NeuralPageDetection.Availability.READY
            }
        return app.pristinepage.image.render.ClassicalRecipeAdmission(neuralGeometry.appearanceRuntime()) { available }
    }
    private val initialization = Mutex()
    private val atelierPhotoGate = Mutex()
    private data class AtelierPhoto(val draftId: String, val generation: Long, val request: PhotoImportRequest)
    private var atelierPhoto: AtelierPhoto? = null // One reservation in the sole unfinished Atelier draft; never restored from picker data.
    private val libraryStartup = AndroidLibraryStartup(this.context)
    // The selected reader rebuilds one bounded working graph at a time. Queue metadata and pixels before that lease, together with generation transitions.
    private val selectedLibraryTransition = Mutex()
    private val selectedDecodeQueue = Mutex()
    private val selectedDrafts by lazy {
        val inspector = AndroidSourceInspector(budget)
        val queuedInspector = object : SourceInspector {
            override suspend fun inspect(file: File, expectedByteSha256: String) =
                selectedDecodeQueue.withLock { inspector.inspect(file, expectedByteSha256) }

            override suspend fun inspectForIngest(file: File, expectedByteSha256: String) =
                selectedDecodeQueue.withLock { inspector.inspectForIngest(file, expectedByteSha256) }
        }
        SelectedAtelierDraftStore(context, provider, queuedInspector, neuralGeometry.recipeAdmission())
    }
    private val selectedAtelier by lazy {
        SelectedAtelierDraftActions(context, selectedDrafts, budget, selectedDecodeQueue,
            requireSelected = { issued ->
                val current = existingStorageLocation()
                if (current.activation != issued || current.folderLabel == null) activationChanged()
                if (!current.selectedRecipeWritable) throw RepositoryFailure(
                    OperationError(OperationErrorCode.PERMISSION_LOST, false, "library_reconnect_required", null))
            },
            requireAppendTarget = { issued, target ->
                requireSelectedAppendCapacity(issued, target, additionalPages = 1)
            })
    }

    internal suspend fun <T> useSelectedAtelier(action: suspend SelectedAtelierDraftActions.() -> T): T =
        withSelectedLibraryLane { selectedAtelier.action() }
    private var initialized: ApplicationImports? = null
    private var defaultOperations: DefaultLibraryOperations<ApplicationImports>? = null
    private data class OperationDelivery<T : Any>(val value: T?)
    private data class ReconciledPage(val target: SavedOcrWork.Target?)
    private data class ActiveImport(val batch: ImportSessionId?)

    internal suspend fun recordedDefaultActivation(): LibraryActivation? = libraryStartup.recordedDefaultActivation()

    internal suspend fun storageLocation() = libraryStartup.location()

    internal suspend fun existingStorageLocation() = libraryStartup.location(allowBootstrap = false)

    private suspend fun selectedLibraryScratch(create: Boolean = true): File = withContext(Dispatchers.IO) {
        val files = context.filesDir.canonicalFile
        val requested = File(files, "library-working-scratch")
        if (!create) return@withContext requested
        if ((!requested.isDirectory && !requested.mkdir()) || requested.canonicalFile != requested || !requested.isDirectory) {
            throw IOException("The selected library scratch directory is unavailable")
        }
        requested
    }

    internal suspend fun openLibraryPresentation(): LibraryStartup {
        val location = storageLocation()
        val folderLabel = location.folderLabel ?: return imports().let { LibraryStartup(it.startupRecovery, it.activation) }
        val activation = location.activation
        val report = RecoveryReport(0, 0, 0, 0, 0, emptyList())
        val unavailable = LibraryStartup(report, activation, selectedFolder = true, reconnect = true, selectedFolderLabel = folderLabel)
        if (location.needsReconnect) return unavailable
        return try {
            withSelectedLibraryLane {
                libraryStartup.useIssuedSelectedCatalog(selectedLibraryScratch(), activation) { _, _ ->
                    unavailable.copy(reconnect = false, selectedRecipeWritable = location.selectedRecipeWritable)
                }
            }
        } catch (failure: RepositoryFailure) {
            if (failure.error.safeMessageKey != "library_reconnect_required") throw failure
            unavailable
        }
    }

    internal suspend fun inspectLibraryFolder(activation: LibraryActivation, tree: Uri): AndroidLibraryStartup.FolderPreview =
        withSelectedLibraryLane { libraryStartup.prepareFolder(selectedLibraryScratch(), activation, tree) }

    internal suspend fun selectedMoveStatus(activation: LibraryActivation): AndroidLibraryStartup.SelectedMoveStatus =
        withSelectedLibraryLane { libraryStartup.selectedMoveStatus(activation) }

    internal suspend fun checkEarlierSetupAttempts(activation: LibraryActivation) =
        withSelectedLibraryLane { libraryStartup.checkEarlierSetupAttempts(selectedLibraryScratch(create = false), activation) }

    internal suspend fun keepDefaultAfterMove(activation: LibraryActivation, operation: String) =
        withSelectedLibraryLane { libraryStartup.keepDefaultAfterMove(activation, operation) }

    internal suspend fun resumeDeferredDefaultRecovery(activation: LibraryActivation) {
        withDefaultLibrary(activation) { graph -> graph.reconcileStartupIfDeferred { canRunDefaultAutomaticWork(activation) } }
    }

    /** Settings can inspect the exact initialized graph, but cannot initialize or reconcile one. */
    internal suspend fun defaultImportStatus(activation: LibraryActivation, operation: String?): DefaultImportStatus = withSelectedLibraryLane {
        val operations = initialization.withLock {
            if (initialized?.activation == activation) defaultOperations else null
        }
        operations?.use(activation) { it.store.defaultFolderImportStatus(activation, operation) } ?: DefaultImportStatus.Unavailable
    }

    internal suspend fun inspectSelectedMove(target: AndroidLibraryStartup.ExistingFolderPreview): AndroidLibraryStartup.SelectedMovePreview =
        withSelectedLibraryLane { libraryStartup.prepareSelectedMove(selectedLibraryScratch(), target) }

    internal suspend fun inspectDefaultPopulatedMove(target: AndroidLibraryStartup.ExistingFolderPreview): AndroidLibraryStartup.DefaultPopulatedMovePreview =
        withSelectedLibraryLane { libraryStartup.prepareDefaultPopulatedMove(target) }

    internal suspend fun confirmSelectedMove(preview: AndroidLibraryStartup.SelectedMovePreview,
        retainDestination: () -> Unit,
    ): LibraryActivation = withSelectedLibraryLane {
        libraryStartup.confirmSelectedMove(selectedLibraryScratch(), preview, retainDestination)
    }

    internal suspend fun confirmEmptyMove(activation: LibraryActivation, preview: AndroidLibraryStartup.FolderPreview.Empty,
        retainDestination: () -> Unit, deliver: (AndroidLibraryStartup.Location) -> Unit,
    ) = withSelectedLibraryLane {
        val current = storageLocation()
        if (current.activation != activation) activationChanged()
        val scratch = selectedLibraryScratch()
        val next = if (current.folderLabel == null) departDefault(activation) { graph ->
            if (!graph.store.defaultFolderImportStatus(activation, null).permitsAnotherImport) {
                throw IOException("An earlier Import needs attention")
            }
            graph.store.moveDefaultToEmptyFolder(scratch, preview, retainDestination)
        } else libraryStartup.confirmEmptySelectedMove(scratch, preview, retainDestination)
        deliverVerifiedSelectedLocation(next, deliver, verifyEmptyMoveIn = scratch)
    }

    internal suspend fun confirmDefaultPopulatedMove(preview: AndroidLibraryStartup.DefaultPopulatedMovePreview,
        retainDestination: () -> Unit, deliver: (AndroidLibraryStartup.Location) -> Unit,
    ) = withSelectedLibraryLane {
        val scratch = selectedLibraryScratch()
        val next = departDefault(preview.issuedAt) { graph ->
            if (!graph.store.defaultFolderImportStatus(preview.issuedAt, null).permitsAnotherImport) {
                throw IOException("An earlier Import needs attention")
            }
            graph.store.moveDefaultToPopulatedFolder(scratch, preview, retainDestination)
        }
        val observed = libraryStartup.confirmPopulatedMoveLocation(next, scratch)
        currentCoroutineContext().ensureActive()
        deliver(observed)
    }

    internal suspend fun recoverSelectedMove(activation: LibraryActivation, operation: String): LibraryActivation? = withSelectedLibraryLane {
        val current = storageLocation()
        if (current.activation != activation) activationChanged()
        val scratch = selectedLibraryScratch()
        if (current.folderLabel == null) {
            val (next, populated) = departDefault(activation) { graph ->
                val merged = graph.store.recoverDefaultMoveToPopulatedFolder(scratch, activation, operation)
                if (merged != null) merged to true
                else (graph.store.recoverDefaultMoveToEmptyFolder(scratch, activation, operation)
                    ?: throw IOException("The retained Move could not be verified")) to false
            }
            if (populated) libraryStartup.confirmPopulatedMoveLocation(next, scratch)
            else libraryStartup.confirmWritableFolderLocation(next, verifyEmptyMoveIn = scratch)
            next
        } else libraryStartup.recoverSelectedMove(scratch, activation, operation)
    }

    internal suspend fun reconnectLibrary(activation: LibraryActivation, tree: Uri, alreadyHadWritableGrant: Boolean, allowSuccessor: Boolean,
        beforePointerReplace: () -> Unit,
        deliver: (AndroidLibraryStartup.Location) -> Unit,
    ) = withSelectedLibraryLane {
        val scratch = selectedLibraryScratch()
        val next = libraryStartup.reconnectSelectedFolder(scratch, activation, tree,
            allowImportRecovery = alreadyHadWritableGrant, allowSuccessor = allowSuccessor, beforePointerReplace = beforePointerReplace)
        val observed = libraryStartup.confirmReconnectedFolderLocation(next, scratch)
        currentCoroutineContext().ensureActive()
        deliver(observed)
    }

    internal suspend fun returnToDefaultLibrary(activation: LibraryActivation): LibraryActivation =
        withSelectedLibraryLane { libraryStartup.returnToDefault(activation) }

    internal suspend fun prepareDefaultRetirement(activation: LibraryActivation): AndroidLibraryStartup.DefaultRetirementReview =
        withClosedDefaultForRetirement { libraryStartup.prepareDefaultRetirement(selectedLibraryScratch(), activation) }

    internal suspend fun retireDefaultOriginal(review: AndroidLibraryStartup.DefaultRetirementReview) =
        withClosedDefaultForRetirement { libraryStartup.retireDefaultOriginal(selectedLibraryScratch(), review) }

    private suspend fun <T> withClosedDefaultForRetirement(operation: suspend () -> T): T = withSelectedLibraryLane {
        initialization.withLock {
            if (initialized != null || defaultOperations != null) throw IOException("The old Default graph is still owned")
            operation()
        }
    }

    internal suspend fun inspectSelectedImport(activation: LibraryActivation, source: Uri): AndroidLibraryStartup.SelectedImportPreview =
        withSelectedLibraryLane { libraryStartup.prepareSelectedImport(selectedLibraryScratch(), activation, source) }

    internal suspend fun importIntoSelected(preview: AndroidLibraryStartup.SelectedImportPreview,
        beforeProviderMutation: () -> Unit, deliver: (AndroidLibraryStartup.Location) -> Unit,
    ) = withSelectedLibraryLane {
        val next = libraryStartup.importIntoSelected(selectedLibraryScratch(), preview, beforeProviderMutation)
        deliverVerifiedSelectedLocation(next, deliver)
    }

    private suspend fun deliverVerifiedSelectedLocation(next: LibraryActivation, deliver: (AndroidLibraryStartup.Location) -> Unit,
        verifyEmptyMoveIn: File? = null,
    ) {
        val observed = libraryStartup.confirmWritableFolderLocation(next, verifyEmptyMoveIn)
        currentCoroutineContext().ensureActive()
        deliver(observed)
    }

    internal suspend fun inspectDefaultFolderImport(activation: LibraryActivation, source: Uri): app.pristinepage.data.library.DefaultFolderImportPreview =
        withSelectedLibraryLane {
            withDefaultLibrary(activation) { graph -> graph.store.inspectDefaultFolderImport(activation, source, selectedLibraryScratch()) }
                ?: activationChanged()
        }

    internal suspend fun importIntoDefaultFolder(preview: app.pristinepage.data.library.DefaultFolderImportPreview,
        beforeIntent: () -> Unit,
    ): LibraryActivation =
        withSelectedLibraryLane {
            val activation = preview.issuedAt
            val scratch = selectedLibraryScratch()
            initialization.withLock {
                requireSameDefault(activation)
                requireDefaultGraphReady()
                val graph = initialized ?: openDefault(activation)
                checkNotNull(defaultOperations).exclusiveCutover(activation) {
                    graph.store.importIntoDefaultFolder(preview, scratch, beforeIntent)
                    requireSameDefault(activation)
                    activation
                } ?: throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "library_busy", null))
            }
        }

    internal suspend fun selectLibraryFolder(activation: LibraryActivation, preview: AndroidLibraryStartup.FolderPreview,
        beforePointerReplace: () -> Unit,
    ): LibraryActivation =
        withSelectedLibraryLane {
            val old = storageLocation()
            if (old.activation != activation) activationChanged()
            val scratch = selectedLibraryScratch()
            suspend fun adopt(beforeDefaultDeparture: (suspend () -> Unit)? = null) = when (preview) {
                is AndroidLibraryStartup.FolderPreview.Existing ->
                    libraryStartup.openVerifiedExistingFolder(scratch, preview.token, beforeDefaultDeparture, beforePointerReplace)
                is AndroidLibraryStartup.FolderPreview.Empty ->
                    libraryStartup.startVerifiedEmptyFolder(scratch, preview, beforeDefaultDeparture, beforePointerReplace)
            }
            if (old.folderLabel != null) return@withSelectedLibraryLane adopt()
            departDefault(activation) { graph -> adopt(graph.store::requireNoUnfinishedLibraryWork) }
        }

    private suspend fun <T : Any> departDefault(activation: LibraryActivation, change: suspend (ApplicationImports) -> T): T =
        initialization.withLock {
            requireSameDefault(activation)
            requireDefaultGraphReady()
            val graph = initialized ?: openDefault(activation)
            val oldOperations = checkNotNull(defaultOperations)
            try {
                oldOperations.cutoverAndRetire(activation, hasLeft = { libraryStartup.recordedDefaultActivation() != activation }) {
                    graph.store.requireNoUnfinishedLibraryWork()
                    change(graph)
                } ?: throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "library_busy", null))
            } finally {
                if (oldOperations.isRetired() && !oldOperations.hasPendingGraphClose()) {
                    initialized = null
                    defaultOperations = null
                }
                // An unacknowledged close retains its old owner and blocks another ordinary graph in this process.
            }
        }

    internal suspend fun loadLibraryAlbum(issuedAt: LibraryActivation, document: DocumentId): DocumentOverview {
        val active = storageLocation()
        if (active.activation != issuedAt) activationChanged()
        if (active.folderLabel == null) return loadDefaultAlbum(issuedAt, document)
        return withSelectedLibraryLane {
            libraryStartup.useIssuedSelectedCatalog(selectedLibraryScratch(), issuedAt) { catalog, _ -> catalog.load(document) }
        }
    }

    internal suspend fun readLibraryHomeAlbums(issuedAt: LibraryActivation?, query: AlbumSearchQuery?, order: AlbumOrder,
        locale: Locale, after: AlbumPosition?, limit: Int,
    ): AlbumPage {
        val active = storageLocation()
        if (active.activation != issuedAt) activationChanged()
        if (active.folderLabel == null) return readDefaultHomeAlbums(issuedAt, query, order, locale, after, limit)
        return withSelectedLibraryLane {
            libraryStartup.useIssuedSelectedCatalog(selectedLibraryScratch(), active.activation) { _, albums ->
                if (query == null) albums.listAlbums(order, locale, after, limit)
                else albums.searchAlbums(query, order, locale, after, limit)
            }
        }
    }

    internal suspend fun renderLibraryThumbnail(issuedAt: LibraryActivation, album: DocumentSummary, tile: DocumentPage): RenderedPreviewBitmap {
        val active = storageLocation()
        if (active.activation != issuedAt) activationChanged()
        if (active.folderLabel == null) return renderDefaultLibraryThumbnail(issuedAt, album, tile)
        return selectedLibraryPixels(issuedAt) { _, pages, decoder ->
            AtelierThumbnailLoader(pages::load, selectedRenderer(decoder), RenderedPreviewBitmapLoader(budget)).load(album, tile)
        }
    }

    internal suspend fun loadLibraryEditorPage(identity: EditorIdentity): EditablePage {
        val active = storageLocation()
        if (active.activation != identity.issuedAt) activationChanged()
        if (active.folderLabel == null) return loadDefaultEditorPage(identity)
        return withSelectedLibraryLane {
            libraryStartup.loadSelectedEditablePage(selectedLibraryScratch(), identity.issuedAt, identity.documentId, identity.pageId)
        }
    }

    internal suspend fun renderLibraryEditor(identity: EditorIdentity, request: RenderRequest): RenderResult {
        val active = storageLocation()
        if (active.activation != identity.issuedAt) activationChanged()
        if (active.folderLabel == null) return renderDefaultEditor(identity, request)
        return selectedLibraryPixels(identity.issuedAt) { _, pages, decoder ->
            val page = pages.load(identity.documentId, identity.pageId)
            if (request.pageId != page.pageId.value || request.sourceId != page.sourceId.value ||
                request.recipeRevision != page.recipeRevision) activationChanged()
            selectedRenderer(decoder).render(request)
        }
    }

    internal suspend fun originalLibraryEditor(identity: EditorIdentity, sourceId: String): OriginalPreviewBitmap {
        val active = storageLocation()
        if (active.activation != identity.issuedAt) activationChanged()
        if (active.folderLabel == null) return originalDefaultEditor(identity, sourceId)
        return selectedLibraryPixels(identity.issuedAt) { catalog, _, decoder ->
            // Once the portable catalog opens, frame admission uses the saved slot rather than exercising the accepted recipe.
            if (editorPage(catalog, identity).sourceId.value != sourceId) editorPageUnavailable(identity)
            selectedDecodeQueue.withLock { OriginalPreviewBitmapLoader(OriginalPreviewLoader(decoder, budget), budget).load(sourceId) }
        }
    }

    private fun selectedRenderer(decoder: SourceDecoder) =
        DefaultRenderCoordinator(decoder, neuralGeometry.geometryEngine(), AppearanceEngine(budget, neuralGeometry.appearanceRuntime()), queue = selectedDecodeQueue)

    private suspend fun <T : AutoCloseable> selectedLibraryPixels(issuedAt: LibraryActivation,
        produce: suspend (DocumentCatalog, EditablePages, SourceDecoder) -> T,
    ): T {
        var provisional: T? = null
        try {
            withSelectedLibraryLane {
                libraryStartup.useIssuedSelectedPageSources(selectedLibraryScratch(), issuedAt) { catalog, pages, originals ->
                    val decoder = SourceDecoder(originals, AndroidSourceInspector(budget), budget)
                    provisional = produce(catalog, pages, decoder)
                }
            }
            currentCoroutineContext().ensureActive()
            return checkNotNull(provisional).also { provisional = null }
        } finally { provisional?.close() }
    }

    internal suspend fun saveLibraryEditorPage(identity: EditorIdentity, revision: Long, recipe: Recipe,
        delivery: SelectedEditorSaveDelivery,
    ): Pair<LibraryActivation, SaveRecipeResult> {
        val active = storageLocation()
        if (active.activation != identity.issuedAt) activationChanged()
        if (active.folderLabel == null) return identity.issuedAt to saveDefaultEditorPage(identity, revision, recipe)
        return delivery.run {
            withSelectedLibraryLane {
                val scratch = selectedLibraryScratch()
                val result = try {
                    libraryStartup.advanceSelectedRecipeEdit(scratch, identity.issuedAt,
                        java.util.UUID.randomUUID().toString(), identity.documentId, identity.pageId, revision, neuralGeometry.recipeAdmission(),
                        onPublicationStarted = ::publicationStarted, onPointerVerified = ::pointerVerified) { recipe }
                } catch (_: CatalogRevisionSpendUnconfirmed) {
                    throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "editor_save_attempt_unconfirmed", identity.pageId.value))
                }
                when (result) {
                    is AndroidLibraryStartup.SelectedRecipeSave.Refused -> identity.issuedAt to result.result
                    is AndroidLibraryStartup.SelectedRecipeSave.Activated -> {
                        val reopen = libraryStartup.loadSelectedEditablePage(scratch, result.activation, identity.documentId, identity.pageId)
                        if (reopen.recipeRevision != result.saved.recipeRevision || reopen.recipeHash != result.saved.recipeHash ||
                            reopen.documentRevision != result.saved.documentRevision) activationChanged()
                        result.activation to result.saved
                    }
                }
            }
        }
    }

    /** Only a live, launched confirmation can enter the exact Files grant and provider-write lane. */
    internal suspend fun exportConfirmedLibrary(delivery: LibraryBackupPickerRegistration.Delivery): LibraryFolderExportReceipt? {
        if (!delivery.isPending()) return null
        try {
            val ticket = delivery.ticket
            val picked = delivery.selection as? LibraryFolderPickerContract.Picked ?: return null
            if (!picked.grant.returnedWrite) return null
            val active = libraryStartup.location(allowBootstrap = false)
            if (active.activation != ticket.issuedAt || active.needsReconnect) return null
            if (active.folderLabel == null) return exportConfirmedDefaultLibrary(delivery)
            return withSelectedLibraryLane {
                val current = libraryStartup.location(allowBootstrap = false)
                if (current != active || !delivery.consume(current.activation)) return@withSelectedLibraryLane null
                val request = bindLiveBackupRequest(ticket, picked)
                val receipt = libraryStartup.exportSelectedBackup(selectedLibraryScratch(), request)
                if (libraryStartup.recordedActivation() != ticket.issuedAt) activationChanged()
                receipt
            }
        } finally { delivery.cancel() }
    }

    internal suspend fun recordedBackupActivation(): LibraryActivation? = libraryStartup.recordedActivation()

    internal suspend fun discoverLibraryBackups(issuedAt: LibraryActivation) =
        AndroidLibraryBackupHistory(context).discoverForSettings(issuedAt)

    internal suspend fun inspectConfirmedLibraryBackup(ticket: LibraryBackupConfirmation.Ticket) =
        AndroidLibraryBackupHistory(context).inspectForSettings(ticket.operationId, ticket.issuedAt)

    internal suspend fun acknowledgeConfirmedLibraryBackup(ticket: LibraryBackupConfirmation.Ticket, receipt: LibraryFolderExportReceipt) {
        if (ticket.operationId != receipt.operationId) throw IOException("This backup does not match the retained confirmation")
        AndroidLibraryBackupHistory(context).acknowledgeForSettings(ticket.issuedAt, receipt)
    }

    internal suspend fun archiveAcknowledgedLibraryBackup(ticket: LibraryBackupConfirmation.Ticket) =
        AndroidLibraryBackupHistory(context).archiveForSettings(ticket.operationId, ticket.issuedAt)

    private suspend fun bindLiveBackupRequest(
        ticket: LibraryBackupConfirmation.Ticket, selection: LibraryFolderPickerContract.Picked,
    ): LibraryFolderExportRequest = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val exact = LibraryFolderGrantHandoff(context).resolveLiveWrite(selection)
        if (exact.toString() != selection.uri.toString()) throw IOException("The export destination identity changed")
        LibraryFolderExportRequest.bindLiveFilesResult(ticket.operationId, ticket.issuedAt, exact, returnedModes = 3)
    }

    internal suspend fun exportConfirmedDefaultLibrary(
        delivery: LibraryBackupPickerRegistration.Delivery,
    ): LibraryFolderExportReceipt? {
        if (!delivery.isPending()) return null
        val ticket = delivery.ticket
        val selection = delivery.selection
        if (selection !is LibraryFolderPickerContract.Picked || !selection.grant.returnedWrite) {
            delivery.cancel()
            return null
        }
        val issue = ticket.issuedAt
        try {
            return withDefaultLibrary(issue) { graph ->
                if (!delivery.consume(libraryStartup.recordedDefaultActivation())) return@withDefaultLibrary EditorValue(null)
                // Spend authority before checking the destination. The live backup never acquires a persistent grant.
                AndroidLibraryBackupHistory(context).preflightNew(ticket.operationId, issue)
                val request = bindLiveBackupRequest(ticket, selection)
                requireSameDefault(issue)
                val receipt = graph.store.exportLibraryTo(request)
                requireSameDefault(issue)
                EditorValue(receipt)
            }?.value
        } finally { delivery.cancel() }
    }

    internal suspend fun inspectConfirmedDefaultBackup(ticket: LibraryBackupConfirmation.Ticket): LibraryFolderExportState =
        AndroidLibraryBackupHistory(context).inspect(ticket.operationId, ticket.issuedAt)

    internal suspend fun discoverDefaultBackups(issuedAt: LibraryActivation) =
        AndroidLibraryBackupHistory(context).discoverActive(issuedAt)

    internal suspend fun acknowledgeConfirmedDefaultBackup(ticket: LibraryBackupConfirmation.Ticket, receipt: LibraryFolderExportReceipt) {
        if (ticket.operationId != receipt.operationId) throw IOException("This backup does not match the retained confirmation")
        AndroidLibraryBackupHistory(context).acknowledge(receipt, ticket.issuedAt)
    }

    internal suspend fun archiveAcknowledgedDefaultBackup(ticket: LibraryBackupConfirmation.Ticket): Boolean =
        AndroidLibraryBackupHistory(context).archiveAcknowledged(ticket.operationId, ticket.issuedAt)

    constructor(context: Context) : this(context, { _, _ -> null })

    constructor(context: Context, appearanceFactory: (Context, ImageAllocationBudget) -> ProviderAppearanceRuntime?) : this(
        context.applicationContext,
        ApplicationImageBudget.create(checkNotNull(context.applicationContext.getSystemService(ActivityManager::class.java)).largeMemoryClass),
        defaultSourceInput(context),
        appearanceFactory,
    )

    suspend fun imports(): ApplicationImports = initialization.withLock {
        val expected = libraryStartup.requireDefaultActivation()
        requireDefaultGraphReady()
        initialized?.takeIf { it.activation == expected }?.also { graph ->
            graph.reconcileStartupIfDeferred { canRunDefaultAutomaticWork(expected) }
        } ?: openDefault(expected)
    }

    private fun requireDefaultGraphReady() {
        if (defaultOperations?.hasPendingGraphClose() == true) {
            throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "library_graph_close_unconfirmed", null))
        }
    }

    /** One lock order for folder operations: transition, then inspect the Default owner. An uncertain close fences every successor, not only Default imports. */
    private suspend fun <T> withSelectedLibraryLane(operation: suspend () -> T): T = selectedLibraryTransition.withLock {
        initialization.withLock { requireDefaultGraphReady() }
        operation()
    }

    internal suspend fun reconcileDefaultOcrBatch(
        issuedAt: LibraryActivation, configuration: OcrConfiguration?, after: SavedOcrWork.Continuation?, limit: Int,
    ): SavedOcrWork.Reconciliation? = withDefaultLibrary(issuedAt) { graph ->
        OperationDelivery(if (canRunDefaultAutomaticWork(issuedAt)) {
            graph.reconcileStartupIfDeferred { true }
            graph.store.savedOcr.reconcile(configuration, after, limit)
        } else null)
    }?.value

    /** A refused lease is not an admitted Room lookup with no pending target. The scheduler must leave a refused pass incomplete. */
    internal suspend fun reconcileDefaultOcrPage(
        issuedAt: LibraryActivation, document: DocumentId, page: PageId, configuration: OcrConfiguration?,
    ): SavedOcrWork.Target? {
        val observed = withDefaultLibrary(issuedAt) { graph ->
            OperationDelivery(if (!canRunDefaultAutomaticWork(issuedAt)) null
                else ReconciledPage(graph.store.savedOcr.reconcilePage(document, page, configuration)))
        }?.value ?: throw RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", null))
        return observed.target
    }

    /**
     * Record a durable terminal refusal for a saved page whose orientation is unresolved. It is not a recognition
     * attempt and does not read pixels; it prevents a later startup backfill from treating the page as a normal input.
     */
    internal suspend fun refuseDefaultOcrPage(
        issuedAt: LibraryActivation, document: DocumentId, page: PageId, configuration: OcrConfiguration?, error: OcrError,
    ): Boolean = withDefaultLibrary(issuedAt) { graph ->
        if (configuration == null || !canRunDefaultAutomaticWork(issuedAt)) false
        else graph.store.savedOcr.refusePage(document, page, configuration, error)
    } ?: false

    internal suspend fun recognizeDefaultOcrPage(
        issuedAt: LibraryActivation, target: SavedOcrWork.Target, sessions: SavedOcrPreparer.SessionFactory,
    ): SavedOcrWork.Outcome = withDefaultLibrary(issuedAt) { graph ->
        if (canRunDefaultAutomaticWork(issuedAt)) {
            try {
                graph.store.withDefaultSourceRead { loan ->
                    graph.store.savedOcr.execute(target, SavedOcrPreparer(graph.sourceRenderer, graph.budget, sessions, loan))
                }
            } catch (failure: RepositoryFailure) {
                if (failure.error.safeMessageKey != "default_source_unavailable") throw failure
                SavedOcrWork.Outcome.BUSY
            }
        } else SavedOcrWork.Outcome.BUSY
    } ?: if (libraryStartup.recordedDefaultActivation() == issuedAt) SavedOcrWork.Outcome.BUSY else SavedOcrWork.Outcome.OBSOLETE

    internal suspend fun reserveDefaultPhotoBatch(issuedAt: LibraryActivation, album: DocumentId, revision: Long): ImportSessionId =
        withDefaultLibrary(issuedAt) { it.store.imports.beginImport(album, revision, null).parentId } ?: activationChanged()

    internal suspend fun findDefaultPhotoBatch(issuedAt: LibraryActivation, album: DocumentId): ImportSessionId? =
        (withDefaultLibrary(issuedAt) {
            val batch = it.store.catalog.activeImport(album)
            requireSameDefault(issuedAt)
            ActiveImport(batch)
        } ?: activationChanged()).batch

    internal data class AtelierOpening(val draft: AtelierDraftView, val needsResume: Boolean,
        val frozen: SelectedAtelierDraftStore.FrozenReview? = null,
    )

    internal suspend fun openSelectedAtelier(issued: LibraryActivation, title: String, target: DocumentSummary?): AtelierOpening =
        useSelectedAtelier {
            val append = target?.let { SelectedAtelierAppendTarget(it.documentId, it.documentRevision) }
            val opened = open(issued, title, append)
            AtelierOpening(opened.draft, opened.needsResume, opened.frozen)
        }

    internal suspend fun openDefaultAtelier(issuedAt: LibraryActivation, title: String, target: DocumentSummary?): AtelierOpening =
        useDefaultAtelier(issuedAt) { atelier, _ ->
            val pending = atelier.pending()
            if (pending != null) AtelierOpening(pending, true)
            else AtelierOpening(atelier.create(title, target?.documentId, target?.documentRevision), false)
        }

    internal suspend fun reserveDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView, kind: PhotoImportKind) =
        atelierPhotoGate.withLock {
            useDefaultAtelier(issuedAt) { atelier, _ ->
                PhotoImportRequest(atelier.begin(draft, camera = kind == PhotoImportKind.CAMERA).value, kind, issuedAt)
                    .also { atelierPhoto = AtelierPhoto(draft.id, draft.generation, it) }
            }
        }

    internal suspend fun refreshDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView) =
        useDefaultAtelier(issuedAt) { atelier, _ -> atelier.refresh(draft) }

    internal suspend fun finishDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView) =
        useDefaultAtelier(issuedAt) { atelier, _ -> atelier.finish(draft) }

    internal suspend fun navigateDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId, step: Int) =
        useDefaultAtelier(issuedAt) { atelier, _ -> atelier.navigate(draft, page, step) }

    internal suspend fun addToDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView) =
        useDefaultAtelier(issuedAt) { atelier, _ -> atelier.addMore(draft) }

    internal suspend fun abandonDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView) =
        useDefaultAtelier(issuedAt) { atelier, _ -> atelier.abandon(draft) }

    internal suspend fun loadDefaultAtelierPage(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId) =
        useDefaultAtelier(issuedAt) { atelier, _ -> atelier.load(draft, page) }

    internal suspend fun checkpointDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView, page: PageId, revision: Long, recipe: Recipe) =
        useDefaultAtelier(issuedAt) { atelier, renderer -> atelier.checkpoint(draft, page, revision, recipe, renderer) }

    internal class AtelierSave(
        val issuedAt: LibraryActivation, val draft: AtelierDraftView, reviewed: List<EditablePage>,
        ocrReviewPageIds: Set<PageId> = emptySet(),
    ) {
        val reviewed: List<EditablePage> = java.util.Collections.unmodifiableList(reviewed.toList())
        val ocrReviewPageIds: Set<PageId> = java.util.Collections.unmodifiableSet(ocrReviewPageIds.toSet())

        fun publishedGuidedOcrPages(savedPages: List<PageId>, savedIdFor: (PageId) -> PageId?): List<PageId> {
            val published = savedPages.toSet()
            val blocked = ocrReviewPageIds.mapNotNullTo(mutableSetOf(), savedIdFor)
            return reviewed.mapNotNull { page ->
                savedIdFor(page.pageId)?.takeIf { it in published && it !in blocked }
            }.distinct()
        }
    }

    internal suspend fun freezeDefaultAtelierSave(
        issuedAt: LibraryActivation, draft: AtelierDraftView, selected: EditablePage, needsOrientationReview: (EditablePage) -> Boolean = { false },
    ): AtelierSave =
        useDefaultAtelier(issuedAt) { atelier, _ ->
            freezeGuidedAtelierReview(issuedAt, draft, selected, needsOrientationReview) { atelier.load(draft, it) }
        }

    internal suspend fun freezeSelectedAtelierSave(issuedAt: LibraryActivation, draft: AtelierDraftView, selected: EditablePage): AtelierSave =
        useSelectedAtelier { freezeGuidedAtelierReview(issuedAt, draft, selected) { load(issuedAt, draft, it) } }

    /**
     * Batch mode has no selected wizard page in its caller, but the repository still requires the final review step
     * before publication. The caller advances the draft there; this method reloads every live page and keeps the existing
     * publish witnesses, renderer proof and single-revision publication. A changed draft, pending import or non-editing
     * draft refuses before any review list is returned.
     */
    internal suspend fun freezeDefaultAtelierBatchSave(issuedAt: LibraryActivation, draft: AtelierDraftView,
        ocrReviewPageIds: Set<PageId> = emptySet()): AtelierSave =
        useDefaultAtelier(issuedAt) { atelier, _ ->
            val live = atelier.refresh(draft)
            if (live.generation != draft.generation || live.pending != null || !live.editing) atelierReviewChanged()
            AtelierSave(issuedAt, live, live.pages.map { atelier.load(live, it.pageId) }, ocrReviewPageIds)
        }

    internal suspend fun freezeSelectedAtelierBatchSave(issuedAt: LibraryActivation, draft: AtelierDraftView): AtelierSave =
        useSelectedAtelier {
            val live = refresh(issuedAt, draft)
            if (live.generation != draft.generation || live.pending != null || !live.editing) atelierReviewChanged()
            AtelierSave(issuedAt, live, live.pages.map { load(issuedAt, live, it.pageId) })
        }

    internal suspend fun saveDefaultAtelier(input: AtelierSave, publication: GuidedDefaultMethodPublication? = null): AtelierSavedPages =
        useDefaultAtelier(input.issuedAt) { atelier, renderer ->
            if (publication == null) atelier.save(input.draft, input.reviewed, renderer, input.ocrReviewPageIds)
            else atelier.saveNotifyingFreshPublication(input.draft, input.reviewed, publication.observe(renderer),
                input.ocrReviewPageIds, publication::recordFreshDefaultPublication)
        }

    internal suspend fun recoverDefaultAtelierSave(input: AtelierSave): AtelierSavedPages? =
        useDefaultAtelier(input.issuedAt) { atelier, _ -> EditorValue(atelier.inspectSaved(input.draft, input.reviewed)) }.value

    internal suspend fun saveSelectedAtelier(
        input: AtelierSave, publication: SelectedAlbumPublicationObserver? = null, onSpent: () -> Unit,
    ): AndroidLibraryStartup.SelectedAtelierSave =
        withSelectedLibraryLane {
            selectedAtelier.publicationTarget(input.issuedAt, input.draft)?.let { target ->
                // Refuse a known oversize append while its draft can still be corrected or abandoned.
                requireSelectedAppendCapacity(input.issuedAt, target, input.reviewed.size)
            }
            val scratch = selectedLibraryScratch()
            val outcome = try {
                libraryStartup.advanceSelectedAtelierSave(scratch, input.issuedAt, selectedDrafts, input.draft, input.reviewed,
                    { originals ->
                        val renderer = selectedRenderer(SourceDecoder(originals, AndroidSourceInspector(budget), budget))
                        publication?.observe(renderer) ?: renderer
                    }, onSpent, {})
            } catch (_: CatalogRevisionSpendUnconfirmed) {
                onSpent()
                throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "selected_atelier_save_unconfirmed", null))
            }
            libraryStartup.useIssuedSelectedCatalog(scratch, outcome.activation) { catalog, _ ->
                val reopened = catalog.load(outcome.saved.document)
                if (reopened.pages.takeLast(outcome.saved.pages.size).map(DocumentPage::pageId) != outcome.saved.pages) activationChanged()
            }
            outcome
        }

    private suspend fun requireSelectedAppendCapacity(issued: LibraryActivation, target: SelectedAtelierAppendTarget, additionalPages: Int) {
        libraryStartup.useIssuedSelectedCatalog(selectedLibraryScratch(), issued) { catalog, _ ->
            val live = catalog.load(target.documentId).document
            if (live.documentRevision != target.expectedRevision || live.hasPendingImport) atelierReviewChanged()
            if (live.pageCount > 100 - additionalPages || live.documentRevision == Long.MAX_VALUE) throw RepositoryFailure(
                OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "document_page_limit", null))
        }
    }

    /** The wizard and its retained editor receive only detached values; raw ports stay within the lease. */
    private suspend fun <T : Any> useDefaultAtelier(issuedAt: LibraryActivation, operation: suspend (AtelierAcquisition, RenderCoordinator) -> T): T =
        withDefaultLibrary(issuedAt) { graph ->
            graph.store.withDefaultSourceRead { loan ->
                val value = operation(graph.store.atelier, graph.sourceRenderer.usingDefaultSource(loan))
                try { requireSameDefault(issuedAt) } catch (failure: RepositoryFailure) {
                    if (value !is AtelierSavedPages) throw failure
                    throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "atelier_save_delivery_unconfirmed", null))
                }
                value
            }
        } ?: activationChanged()

    internal suspend fun useDefaultAtelierPhoto(issuedAt: LibraryActivation, draft: AtelierDraftView, request: PhotoImportRequest,
        allowAlreadySettled: Boolean = false,
        route: suspend (PhotoImportController, ImportSessionLifecycle) -> Unit,
    ): AtelierDraftView = atelierPhotoGate.withLock {
        if (request.issuedAt != issuedAt) activationChanged()
        withDefaultLibrary(issuedAt) { graph ->
            val owner = atelierPhoto
            if (request.canDeliver && (owner == null || owner.request !== request || owner.draftId != draft.id || owner.generation != draft.generation)) {
                atelierPhotoExpired()
            }
            val current = graph.store.atelier.refresh(draft)
            if (current.generation != draft.generation) atelierPhotoExpired()
            if (current.pending == null && allowAlreadySettled) {
                requireSameDefault(issuedAt)
                return@withDefaultLibrary current // A previous command already settled it; no provider, cancellation or cleanup replay.
            }
            if (current.pending != request.session) atelierPhotoExpired()
            route(graph.photoImports, graph.store.lifecycle)
            val observed = graph.store.atelier.refresh(draft)
            if (observed.generation != draft.generation) atelierPhotoExpired()
            requireSameDefault(issuedAt)
            observed
        } ?: activationChanged()
    }

    private fun atelierPhotoExpired(): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.SESSION_EXPIRED, false, "photo_request_expired", null))

    internal suspend fun renderDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView, request: RenderRequest): RenderResult =
        activationPixels(issuedAt) { graph ->
            val live = graph.store.atelier.load(draft, PageId(request.pageId))
            if (request.sourceId != live.sourceId.value) draftSourceUnavailable()
            graph.renderer.render(request)
        }

    internal suspend fun originalDefaultAtelier(issuedAt: LibraryActivation, draft: AtelierDraftView, sourceId: String, longEdge: Int): OriginalPreviewBitmap =
        activationPixels(issuedAt) { graph ->
            val live = graph.store.atelier.refresh(draft)
            if (live.generation != draft.generation || live.pages.none { it.sourceId.value == sourceId }) draftSourceUnavailable()
            graph.originalPreview(sourceId, longEdge)
        }

    private fun draftSourceUnavailable(): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "draft_source_unavailable", null))

    internal suspend fun loadDefaultBatchPages(issuedAt: LibraryActivation, album: DocumentOverview): List<EditablePage> =
        withDefaultLibrary(issuedAt) { graph ->
            val id = album.document.documentId
            suspend fun requireAlbum() {
                val live = graph.store.catalog.load(id)
                if (live.document.documentRevision != album.document.documentRevision || live.pages != album.pages) batchChanged()
            }
            requireAlbum()
            val pages = album.pages.map { graph.store.editablePages.load(id, it.pageId) }
            if (pages.indices.any { i ->
                    val page = pages[i]
                    val expected = album.pages[i]
                    page.documentRevision != album.document.documentRevision ||
                        page.recipeRevision != expected.recipeRevision || page.sourceId != expected.sourceId
                }) batchChanged()
            requireSameDefault(issuedAt)
            requireAlbum()
            requireSameDefault(issuedAt)
            pages
        } ?: activationChanged()

    internal suspend fun loadDefaultAlbum(issuedAt: LibraryActivation, album: DocumentId): DocumentOverview =
        readDefaultHome(issuedAt) { it.store.catalog.load(album) }

    internal suspend fun createDefaultAlbum(issuedAt: LibraryActivation?, title: String): DocumentId =
        withDefaultLibrary(issuedAt ?: activationChanged()) { it.store.documents.createDocument(title) } ?: activationChanged()

    internal suspend fun renameDefaultAlbum(issuedAt: LibraryActivation?, album: DocumentId, revision: Long, title: String): DocumentMutationResult =
        withDefaultLibrary(issuedAt ?: activationChanged()) { it.store.documents.renameDocument(album, revision, title) } ?: activationChanged()

    internal suspend fun reviewDefaultAlbumDeletion(issuedAt: LibraryActivation, album: DocumentSummary): DocumentDeletionReview =
        withSelectedLibraryLane {
            requireDefaultDeletionLane(issuedAt)
            readDefaultHome(issuedAt) { it.store.documents.prepareDocumentDeletion(album.documentId, album.documentRevision) }
        }

    internal suspend fun cancelDefaultAlbumDeletion(issuedAt: LibraryActivation, confirmation: ConfirmationId) {
        withDefaultLibrary(issuedAt) { it.store.documents.cancelDocumentDeletion(confirmation) }
    }

    internal suspend fun deleteDefaultAlbum(issuedAt: LibraryActivation, review: DocumentDeletionReview): DocumentMutationResult =
        withSelectedLibraryLane {
            requireDefaultDeletionLane(issuedAt)
            defaultAlbumMutation(issuedAt, "album_delete_delivery_unconfirmed") {
                it.deleteDocument(review.documentId, review.documentRevision, review.confirmationId)
            }
        }

    internal suspend fun readDefaultAlbumDeletion(issuedAt: LibraryActivation, album: DocumentId, confirmation: ConfirmationId?): DocumentDeletionReceipt? =
        readDefaultHome(issuedAt) { EditorValue(it.store.documents.readDocumentDeletion(album, confirmation)) }.value

    private suspend fun requireDefaultDeletionLane(issuedAt: LibraryActivation) {
        if (libraryStartup.selectedMoveStatus(issuedAt) != AndroidLibraryStartup.SelectedMoveStatus.Clear) {
            throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT, true, "album_delete_work_unresolved", null))
        }
    }

    internal suspend fun renameSelectedAlbum(issuedAt: LibraryActivation, document: DocumentId, revision: Long, title: String,
        progress: SelectedAlbumRenameProgress): DocumentMutationResult = withSelectedLibraryLane {
        val scratch = selectedLibraryScratch()
        val edit = try {
            libraryStartup.advanceSelectedAlbumRename(scratch, issuedAt, java.util.UUID.randomUUID().toString(),
                document, revision, title, onPublicationStarted = progress::spent, onPointerVerified = progress::verified)
        } catch (_: CatalogRevisionSpendUnconfirmed) {
            if (!progress.hasSpent) progress.spent()
            throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "album_rename_unconfirmed", document.value))
        }
        when (edit) {
            is AndroidLibraryStartup.SelectedAlbumRename.Refused -> edit.result
            is AndroidLibraryStartup.SelectedAlbumRename.Activated -> {
                val reopened = libraryStartup.useIssuedSelectedCatalog(scratch, edit.activation) { catalog, _ -> catalog.load(document).document }
                if (reopened.documentRevision != edit.result.documentRevision || reopened.title != title) activationChanged()
                edit.result
            }
        }
    }

    internal suspend fun loadDefaultAlbumExport(issuedAt: LibraryActivation, review: AlbumExportReview): List<ExportPagePlan> =
        readDefaultHome(issuedAt) { graph ->
            review.pages.map {
                val page = graph.store.editablePages.load(review.documentId, it.page.pageId)
                if (page.documentRevision != review.expectedDocumentRevision || page.recipeRevision != it.page.recipeRevision ||
                    page.sourceId != it.page.sourceId || page.pageId != it.page.pageId) {
                    throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT, false, "named_export_review_changed", null))
                }
                ExportPagePlan(page, it.page.ordinal + 1)
            }
        }

    internal suspend fun generateDefaultAlbumExport(issuedAt: LibraryActivation, review: AlbumExportReview,
        settings: ExportSettings, request: NamedExportRequest,
    ): NamedAlbumExports.Ready = readDefaultHome(issuedAt) { graph ->
        graph.store.withDefaultSourceRead { loan ->
            graph.store.albumExports.exportDurably(issuedAt, review.documentId, review.expectedDocumentRevision, settings,
                AlbumArtifactEncoder.PROFILE, namedEncoder(graph, loan), loan, request) { ticket ->
                // Scheduler delivery cannot turn a committed foreground export into a failed Generate.
                try { NamedExportWake.offer(context, ticket) }
                catch (canceled: kotlinx.coroutines.CancellationException) { throw canceled }
                catch (_: Exception) { /* Exact ticket remains available for the recovery walk. */ }
            }
        }
    }

    internal suspend fun pendingDefaultNamedExports(
        issuedAt: LibraryActivation, after: Long?, through: Long?, limit: Int,
    ): NamedAlbumExports.PendingPage? =
        withDefaultLibrary(issuedAt) { graph ->
            OperationDelivery(if (canRunDefaultAutomaticWork(issuedAt)) {
                graph.store.albumExports.pending(issuedAt, after, through, limit).also { requireSameDefault(issuedAt) }
            } else null)
        }?.value

    internal suspend fun offerPendingDefaultNamedExport(ticket: NamedExportTicket): Unit =
        useDefaultAlbumExport(ticket.activation) { store, confirm ->
            val eligible = store.shouldOfferWake(ticket)
            confirm()
            if (eligible) NamedExportWake.offer(context, ticket)
        }

    /** Return false only for a temporarily blocked exact Default graph; stale deliveries are inert. */
    internal suspend fun executeDefaultNamedExport(ticket: NamedExportTicket): Boolean {
        if (recordedDefaultActivation() != ticket.activation) return true
        return withDefaultLibrary(ticket.activation) { graph ->
            if (!canRunDefaultAutomaticWork(ticket.activation)) false
            else {
                graph.store.withDefaultSourceRead { loan ->
                    graph.store.albumExports.execute(ticket, namedEncoder(graph, loan), loan)
                    true
                }
            }
        } ?: (recordedDefaultActivation() != ticket.activation)
    }

    /** One exact private-ready re-entry; still no chooser, external replay or file path in the result. */
    internal suspend fun reopenDefaultNamedExport(ticket: NamedExportTicket): NamedAlbumExports.Ready =
        readDefaultHome(ticket.activation) { it.store.albumExports.reopen(ticket) }

    private fun namedEncoder(graph: ApplicationImports, loan: PrivateImportStore.DefaultSourceRead) =
        AlbumArtifactEncoder.withAppearance(File(context.cacheDir.canonicalFile, "album-export-scratch"), loan,
            graph.sourceRenderer.usingDefaultSource(loan), graph.budget, context.filesDir,
            neuralGeometry.appearanceRuntime()) { checkpoint ->
            neuralGeometry.curvedAvailability(checkpoint) == NeuralPageDetection.Availability.READY
        }

    /** Borrow the issuing port through the actual external operation and its cleanup; nothing returns a live port. */
    internal suspend fun <T : Any> useDefaultAlbumExport(issuedAt: LibraryActivation,
        operation: suspend (NamedAlbumExports, suspend () -> Unit) -> T): T =
        withDefaultLibrary(issuedAt) { graph -> operation(graph.store.albumExports) { requireSameDefault(issuedAt) } } ?: activationChanged()

    internal fun requireDefaultAlbumWriteOnIo(issuedAt: LibraryActivation) {
        if (libraryStartup.recordedDefaultActivationOnIo() != issuedAt) activationChanged()
    }

    internal suspend fun mayOpenDefaultAlbumShare(id: String, name: String, size: Long): Boolean {
        val issuedAt = recordedDefaultActivation()?.takeIf { it.number == 1L } ?: return false
        return useDefaultAlbumExport(issuedAt) { store, confirm -> store.canOpenShare(id, name, size).also { confirm() } }
    }

    internal suspend fun readDefaultHomeAlbums(issuedAt: LibraryActivation?, query: AlbumSearchQuery?, order: AlbumOrder,
        locale: Locale, after: AlbumPosition?, limit: Int): AlbumPage = readDefaultHome(issuedAt) { graph ->
        if (query == null) graph.store.albums.listAlbums(order, locale, after, limit)
        else graph.store.albumSearch.searchAlbums(query, order, locale, after, limit)
    }

    internal suspend fun readLibraryHomePage(issuedAt: LibraryActivation?, query: String): HomePageSearchPage {
        val expected = issuedAt ?: activationChanged()
        val active = existingStorageLocation()
        if (active.activation != expected) activationChanged()
        return if (active.folderLabel == null) readDefaultHomePage(expected, query, null)
        else readSelectedHomePage(expected, query, null)
    }

    private suspend fun readDefaultHomePage(issuedAt: LibraryActivation, query: String, cursor: HomePageCursor?): HomePageSearchPage =
        readDefaultHome(issuedAt) { graph -> queryHomePages(graph, query, cursor) { readDefaultHomePage(issuedAt, query, it) } }

    private suspend fun readSelectedHomePage(issuedAt: LibraryActivation, query: String, after: PageId?): HomePageSearchPage {
        // Existing explicit metadata selectors retain their meaning; Selected only has the saved OCR page stream.
        if (SourceMetadataQuery.parse(query) != null) return HomePageSearchPage(emptyList(), null)
        val window = readSelectedOcr(issuedAt) { scratch -> libraryStartup.findSelectedOcr(scratch, issuedAt, query, after, 20) }
        return HomePageSearchPage(window.matches.map { HomePageSearchHit(it.hit, it.albumTitle, it.pageNumber, issuedAt) },
            window.nextAfter?.let { position -> { readSelectedHomePage(issuedAt, query, position) } })
    }

    private suspend fun <T> readSelectedOcr(issuedAt: LibraryActivation, read: suspend (File) -> T): T = withSelectedLibraryLane {
        if (libraryStartup.recordedActivation() != issuedAt) activationChanged()
        read(selectedLibraryScratch())
    }

    private suspend fun <T : Any> readDefaultHome(issuedAt: LibraryActivation?, read: suspend (ApplicationImports) -> T): T {
        val expected = issuedAt ?: activationChanged()
        return withDefaultLibrary(expected) { graph ->
            val result = read(graph)
            requireSameDefault(expected)
            result
        } ?: activationChanged()
    }

    /** An idle observer is not a graph-change lease. Its Room subscription owns only the issuing store's read lifetime; a switch must drain the foreground collector. */
    private fun <T> observeDefaultOcr(issuedAt: LibraryActivation?, observe: (SavedOcrWork) -> Flow<T>): Flow<T> = flow {
        val expected = issuedAt ?: activationChanged()
        val issuingStore = initialization.withLock {
            requireSameDefault(expected)
            requireDefaultGraphReady()
            initialized?.takeIf { it.activation == expected }?.store?.savedOcr ?: activationChanged()
        }
        observe(issuingStore).collect {
            requireSameDefault(expected)
            emit(it)
        }
    }

    internal fun observeDefaultHomeSearch(issuedAt: LibraryActivation?): Flow<Unit> =
        observeDefaultOcr(issuedAt, SavedOcrWork::observeSearchChanges)

    internal fun observeDefaultAlbumOcrTarget(issuedAt: LibraryActivation, album: DocumentId, tile: DocumentPage): Flow<SavedOcrWork.Target?> =
        observeDefaultOcr(issuedAt) { it.observePendingTarget(album, tile.pageId, tile.recipeRevision) }

    internal suspend fun openLibraryPageHit(issuedAt: LibraryActivation, hit: HomePageSearchHit): DocumentOverview? {
        if (hit.issuedAt != issuedAt) return null
        val selected = hit.selectedOcrHit
        if (selected != null) return readSelectedOcr(issuedAt) { scratch ->
            libraryStartup.openSelectedOcrHit(scratch, issuedAt, selected)
        }
        return (withDefaultLibrary(issuedAt) { graph ->
            val album = graph.store.catalog.load(hit.document)
            currentCoroutineContext().ensureActive()
            val matched = hit.belongsTo(album) && hit.stillMatches()
            requireSameDefault(issuedAt)
            EditorValue(album.takeIf { matched })
        } ?: activationChanged()).value
    }

    internal suspend fun renderDefaultLibraryThumbnail(
        issuedAt: LibraryActivation, album: DocumentSummary, tile: DocumentPage,
    ): RenderedPreviewBitmap = activationPixels(issuedAt, revalidate = { graph ->
        val current = graph.store.catalog.load(album.documentId)
        if (current.document.documentRevision != album.documentRevision || tile !in current.pages) activationChanged()
    }) { graph ->
        AtelierThumbnailLoader(graph.store.editablePages::load, graph.renderer, RenderedPreviewBitmapLoader(graph.budget))
            .load(album, tile)
    }

    internal suspend fun renderDefaultBatchPreview(issuedAt: LibraryActivation, page: EditablePage, request: RenderRequest): BatchPreviewDelivery =
        activationPixels(issuedAt, revalidate = { graph ->
            requireBatchPage(graph, page)
            requireSameDefault(issuedAt)
        }) { graph ->
            requireBatchPage(graph, page)
            if (request.pageId != page.pageId.value || request.sourceId != page.sourceId.value ||
                request.recipeRevision != page.recipeRevision) batchChanged()
            graph.renderer.render(request).use { result ->
                if (result.request != request || result.status != RenderStatus.OK) {
                    throw RepositoryFailure(OperationError(OperationErrorCode.PROCESSING_FAILED, true, "batch_preview_failed", null))
                }
                val stages = result.stages.toList()
                val bitmap = RenderedPreviewBitmapLoader(graph.budget).convert(result)
                BatchPreviewDelivery(bitmap, BatchCorrectionProof(request, stages))
            }
        }

    private suspend fun requireBatchPage(graph: ApplicationImports, page: EditablePage) {
        val live = try { graph.store.editablePages.load(page.documentId, page.pageId) }
        catch (failure: RepositoryFailure) {
            if (failure.error.code == OperationErrorCode.SOURCE_UNAVAILABLE) batchChanged()
            throw failure
        }
        if (live != page) batchChanged()
    }

    internal suspend fun applyDefaultBatch(issuedAt: LibraryActivation, album: DocumentId, revision: Long, changes: List<BatchRecipeChange>) =
        defaultAlbumMutation(issuedAt, "batch_mutation_delivery_unconfirmed") { it.applyBatchRecipes(album, revision, changes) }

    internal suspend fun undoDefaultBatch(issuedAt: LibraryActivation, undo: UndoId, revision: Long) =
        defaultAlbumMutation(issuedAt, "batch_mutation_delivery_unconfirmed") { it.undoDocumentEdit(undo, revision) }

    /**
     * The visible duplicate/move/remove commands reuse the same activation-bound delivery fence as the batch:
     * a committed write that can no longer be re-verified is reported as unconfirmed, never as a canceled edit.
     */
    internal suspend fun duplicateDefaultPage(issuedAt: LibraryActivation, page: PageId, revision: Long) =
        defaultAlbumMutation(issuedAt, "page_duplicate_delivery_unconfirmed") { it.duplicatePage(page, revision) }

    internal suspend fun reorderDefaultPages(issuedAt: LibraryActivation, document: DocumentId, revision: Long, pageIds: List<PageId>) =
        defaultAlbumMutation(issuedAt, "page_move_delivery_unconfirmed") { it.reorderPages(document, revision, pageIds) }

    internal suspend fun removeDefaultPage(issuedAt: LibraryActivation, page: PageId, revision: Long) =
        defaultAlbumMutation(issuedAt, "page_remove_delivery_unconfirmed") { it.removePage(page, revision) }

    internal suspend fun undoDefaultPageCommand(issuedAt: LibraryActivation, undo: UndoId, revision: Long) =
        defaultAlbumMutation(issuedAt, "page_undo_delivery_unconfirmed") { it.undoDocumentEdit(undo, revision) }

    private suspend fun defaultAlbumMutation(issuedAt: LibraryActivation, deliveryError: String,
        operation: suspend (DocumentRepository) -> DocumentMutationResult): DocumentMutationResult {
        var started = false
        try {
            return withDefaultLibrary(issuedAt) { graph ->
                started = true
                val applied = operation(graph.store.documents)
                try { requireSameDefault(issuedAt) }
                catch (failure: RepositoryFailure) {
                    if (applied is DocumentMutationResult.Applied) {
                        throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, deliveryError, null))
                    }
                    // Do not expose obsolete conflict details, but keep a proved no-write result distinct from an uncertain save.
                    return@withDefaultLibrary DocumentMutationResult.Rejected(failure.error)
                }
                applied
            } ?: activationChanged()
        } catch (refused: RepositoryFailure) {
            if (started) throw refused
            return DocumentMutationResult.Rejected(refused.error)
        }
    }

    private fun batchChanged(): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT, false, "batch_snapshot_changed", null))

    internal suspend fun loadDefaultEditorPage(identity: EditorIdentity) =
        defaultEditorOperation(identity) { it.store.editablePages.load(identity.documentId, identity.pageId) }

    internal suspend fun saveDefaultEditorPage(identity: EditorIdentity, revision: Long, recipe: Recipe) =
        defaultEditorOperation(identity) { graph ->
            editorPage(graph.store.catalog, identity)
            graph.store.documents.saveRecipe(identity.pageId, revision, recipe)
        }

    internal suspend fun readDefaultEditorOcrStatus(identity: EditorIdentity, revision: Long): SavedOcrWork.PageStatus? =
        defaultEditorOperation(identity) { it.store.savedOcr.readStatus(identity.documentId, identity.pageId, revision) }

    internal suspend fun readDefaultEditorOcrText(identity: EditorIdentity, revision: Long): SavedOcrWork.ReadText? =
        defaultEditorOperation(identity) { it.store.savedOcr.readText(identity.documentId, identity.pageId, revision) }

    internal suspend fun readSelectedEditorOcrText(identity: EditorIdentity, revision: Long): SelectedLibraryOcr.Text? =
        readSelectedOcr(identity.issuedAt) { scratch ->
            libraryStartup.readSelectedOcrText(scratch, identity.issuedAt, identity.documentId, identity.pageId, revision)
        }

    internal suspend fun prepareDefaultTextExport(
        issuedAt: LibraryActivation, observed: SavedOcrWork.TextExportObservation,
    ): SavedOcrWork.PreparedTextExport? = defaultTextOperation(issuedAt) { it.prepareTextExport(observed) }

    internal suspend fun recoverDefaultTextPublications(issuedAt: LibraryActivation): SavedOcrWork.TextSaveRecovery {
        // The legacy rows have no activation field. They are admissible only on the original default graph, never reattached after a return to it.
        if (issuedAt.number != 1L) throw RepositoryFailure(
            OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_text_recovery_activation_unqualified", null),
        )
        return defaultTextOperation(issuedAt, SavedOcrWork::recoverTextPublications)
    }

    /** Keep the issuing graph through picker wait, actual transfer, and the old journal's terminal write or cleanup. */
    internal suspend fun publishDefaultTextExport(
        issuedAt: LibraryActivation, prepared: SavedOcrWork.PreparedTextExport,
        choose: suspend (String) -> String?, transfer: suspend (String, ByteArray, suspend () -> Boolean) -> TextSaveOutcome,
    ): TextSaveOutcome = withDefaultLibrary(issuedAt) { graph ->
        var obsolete = false
        suspend fun admitted(): Boolean {
            if (!obsolete) obsolete = libraryStartup.recordedDefaultActivation() != issuedAt
            return !obsolete
        }
        val outcome = graph.store.savedOcr.publishPreparedText(prepared, choose = pick@{ consent ->
            if (!admitted()) return@pick null
            val target = choose(consent)
            // The old journal can close a definitely obsolete chooser with no target. Do not bind its returned URI or open a provider.
            target.takeIf { admitted() }
        }) { target, bytes ->
            if (admitted()) transfer(target, bytes, ::admitted) else TextSaveOutcome.DESTINATION_REFUSED
        }
        try {
            if (!admitted()) activationChanged()
        } catch (failure: RepositoryFailure) {
            when (outcome) {
                TextSaveOutcome.READBACK_VERIFIED, TextSaveOutcome.OUTPUT_COMPLETED, TextSaveOutcome.NEEDS_VERIFICATION, TextSaveOutcome.PARTIAL_EXTERNAL ->
                    throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "library_text_output_delivery_unconfirmed", null))
                else -> throw failure
            }
        }
        outcome
    } ?: activationChanged()

    /** Preparation/recovery issue only detached opaque results from the checked graph. */
    private suspend fun <T> defaultTextOperation(issuedAt: LibraryActivation, operation: suspend (SavedOcrWork) -> T): T =
        (withDefaultLibrary(issuedAt) { graph ->
            val value = operation(graph.store.savedOcr)
            requireSameDefault(issuedAt)
            EditorValue(value)
        } ?: activationChanged()).value

    internal suspend fun rerunDefaultEditorOcr(identity: EditorIdentity, observed: SavedOcrWork.PageStatus, configuration: OcrConfiguration) =
        defaultEditorOperation(identity) { it.store.savedOcr.requestRerun(observed, configuration) }

    /** Explicit user proof for a review-only page with no current job settings to reuse. */
    internal suspend fun confirmDefaultEditorOcr(identity: EditorIdentity, configuration: OcrConfiguration) =
        defaultEditorOperation(identity) {
            it.store.savedOcr.confirmOrientationAndEnqueue(identity.documentId, identity.pageId, configuration)
        }

    private data class EditorValue<out T>(val value: T)
    private suspend fun <T> defaultEditorOperation(identity: EditorIdentity, operation: suspend (ApplicationImports) -> T): T {
        val delivered = withDefaultLibrary(identity.issuedAt) { graph ->
            val value = operation(graph)
            // Withhold obsolete reads and receipts. A completed write remains in the issuing library even if the view cannot acknowledge it.
            try {
                requireSameDefault(identity.issuedAt)
            } catch (failure: RepositoryFailure) {
                if (value !is SaveRecipeResult.Saved) throw failure
                throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "editor_save_delivery_unconfirmed", identity.pageId.value))
            }
            EditorValue(value)
        } ?: activationChanged()
        return delivered.value
    }

    internal suspend fun renderDefaultEditor(identity: EditorIdentity, request: RenderRequest): RenderResult =
        editorPixels(identity, request.sourceId) { graph ->
            if (request.pageId != identity.pageId.value) editorPageUnavailable(identity)
            graph.renderer.render(request)
        }

    internal suspend fun originalDefaultEditor(identity: EditorIdentity, sourceId: String): OriginalPreviewBitmap =
        editorPixels(identity, sourceId) { it.originalPreview(sourceId) }

    private suspend fun editorPage(catalog: DocumentCatalog, identity: EditorIdentity): DocumentPage =
        catalog.load(identity.documentId).pages.singleOrNull { it.pageId == identity.pageId }
            ?: editorPageUnavailable(identity)

    private fun editorPageUnavailable(identity: EditorIdentity): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "editor_page_unavailable", identity.pageId.value))

    /** Recheck saved membership at admission and before returning the pixel loan. A later tombstone does not revoke a detached loan or clear pixels already displayed. */
    private suspend fun <T : AutoCloseable> editorPixels(identity: EditorIdentity, sourceId: String, produce: suspend (ApplicationImports) -> T): T {
        suspend fun requireSource(graph: ApplicationImports) {
            if (editorPage(graph.store.catalog, identity).sourceId.value != sourceId) editorPageUnavailable(identity)
        }
        return activationPixels(identity.issuedAt, revalidate = ::requireSource) { graph ->
            requireSource(graph)
            produce(graph)
        }
    }

    private suspend fun requireSameDefault(issuedAt: LibraryActivation) {
        if (libraryStartup.recordedDefaultActivation() != issuedAt) activationChanged()
    }

    private suspend fun <T : AutoCloseable> activationPixels(issuedAt: LibraryActivation,
        revalidate: suspend (ApplicationImports) -> Unit = {}, produce: suspend (ApplicationImports) -> T,
    ): T {
        var provisional: T? = null
        try {
            withDefaultLibrary(issuedAt) { graph ->
                provisional = produce(graph)
                requireSameDefault(issuedAt)
                revalidate(graph)
            } ?: activationChanged()
            currentCoroutineContext().ensureActive()
            return checkNotNull(provisional).also { provisional = null }
        } finally { provisional?.close() }
    }

    /** Only the photo adapter borrows these two ports, through ingest/cancellation and camera-file cleanup. Nothing graph-backed is returned. */
    internal suspend fun useDefaultPhotoRouting(
        issuedAt: LibraryActivation?, route: suspend (PhotoImportController, ImportSessionLifecycle) -> Unit,
    ) {
        withDefaultLibrary(issuedAt ?: activationChanged()) { route(it.photoImports, it.store.lifecycle) } ?: activationChanged()
    }

    private fun activationChanged(): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", null))

    /** Borrow only for the typed operations above; never return a graph, store, or live port from this boundary. */
    private suspend fun <T : Any> withDefaultLibrary(
        issuedAt: LibraryActivation, operation: suspend CoroutineScope.(ApplicationImports) -> T,
    ): T? {
        val operations = initialization.withLock {
            requireDefaultGraphReady()
            val graph = initialized ?: run {
                if (libraryStartup.recordedDefaultActivation() != issuedAt) return null
                openDefault(issuedAt)
            }
            if (graph.activation != issuedAt) return null
            checkNotNull(defaultOperations)
        }
        return operations.use(issuedAt) { graph ->
            OperationDelivery(
                if (libraryStartup.recordedDefaultActivation() == issuedAt) operation(graph) else null,
            )
        }?.value
    }

    private suspend fun openDefault(activation: LibraryActivation): ApplicationImports {
        // A busy observation must not publish a graph with a permanently skipped startup pass.
        val canReconcile = canRunDefaultAutomaticWork(activation)
        val normalizer = AndroidSourceInspector(budget)
        val decodeQueue = Mutex()
        // Scope the queue to normalization, not a provider read or the surrounding ingest transaction.
        val ingress = object : SourceInspector {
            override suspend fun inspect(file: File, expectedByteSha256: String) =
                decodeQueue.withLock { normalizer.inspect(file, expectedByteSha256) }

            override suspend fun inspectForIngest(file: File, expectedByteSha256: String) =
                decodeQueue.withLock { normalizer.inspectForIngest(file, expectedByteSha256) }
        }
        val store = PrivateImportStore.openDefault(context, provider, ingress, neuralGeometry.recipeAdmission(), activation)
        try {
            // A verified completed Move may still need its exact source projection. Do not run background startup repairs ahead of the explicit recovery action.
            val report = if (!canReconcile) {
                RecoveryReport(0, 0, 0, 0, 0, emptyList())
            } else store.documents.reconcile()
            currentCoroutineContext().ensureActive()
            return ApplicationImports(store, PhotoImportController(store.selections, store.sources, store), SourceDecoder(store.scopedDefaultOriginals(), normalizer, budget),
                budget, report, activation, decodeQueue, startupDeferred = !canReconcile, geometryEngine = neuralGeometry.geometryEngine(),
                appearance = neuralGeometry.appearanceRuntime())
                .also {
                    defaultOperations = DefaultLibraryOperations(activation, it)
                    initialized = it
                }
        } catch (failure: Throwable) {
            ImportInitializationCleanup.close(store)
            throw failure
        }
    }

    private suspend fun canRunDefaultAutomaticWork(activation: LibraryActivation): Boolean =
        when (try { libraryStartup.selectedMoveStatus(activation) }
            catch (canceled: kotlinx.coroutines.CancellationException) { throw canceled }
            catch (failure: RepositoryFailure) {
                if (failure.error.retryable) throw failure
                AndroidLibraryStartup.SelectedMoveStatus.Unavailable
            }
            catch (_: Exception) { AndroidLibraryStartup.SelectedMoveStatus.Unavailable }) {
            AndroidLibraryStartup.SelectedMoveStatus.Clear, AndroidLibraryStartup.SelectedMoveStatus.Incomplete -> true
            else -> false
        }
}

internal suspend fun freezeGuidedAtelierReview(
    issuedAt: LibraryActivation, draft: AtelierDraftView, selected: EditablePage,
    needsOrientationReview: (EditablePage) -> Boolean = { false }, load: suspend (PageId) -> EditablePage,
): ApplicationServices.AtelierSave {
    if (!draft.editing || draft.step != 2 || draft.selected != selected.pageId) atelierReviewChanged()
    val ordered = draft.pages.map { item ->
        val live = load(item.pageId)
        val isSelected = item.pageId == selected.pageId
        val revision = if (isSelected) selected.recipeRevision else item.recipeRevision
        if (live.pageId != item.pageId || live.sourceId != item.sourceId || live.recipeRevision != revision ||
            isSelected && (live.documentId != selected.documentId || live.recipeHash != selected.recipeHash)) atelierReviewChanged()
        live
    }
    if (ordered.none { it.pageId == selected.pageId }) atelierReviewChanged()
    val reviewIds = ordered.filter(needsOrientationReview).mapTo(mutableSetOf()) { it.pageId }
    return ApplicationServices.AtelierSave(issuedAt, draft, ordered, reviewIds)
}

private fun atelierReviewChanged(): Nothing =
    throw RepositoryFailure(OperationError(OperationErrorCode.REVISION_CONFLICT, false, "draft_preview_changed", null))

/** One identity/lifetime for foreground import and later source consumption. Reports describe implemented recovery domains only; a blocked report is not successful provider resumption or all-domain integrity proof. */
class ApplicationImports internal constructor(val store: PrivateImportStore, val photoImports: PhotoImportController, val decoder: SourceDecoder,
    val budget: ImageAllocationBudget, initialRecovery: RecoveryReport, val activation: LibraryActivation,
    private val decodeQueue: Mutex = Mutex(), startupDeferred: Boolean = false, geometryEngine: GeometryEngine = GeometryEngine(budget),
    appearance: ProviderAppearanceRuntime? = null,
) : AutoCloseable {
    @Volatile var startupRecovery = initialRecovery
        private set
    @Volatile private var startupDeferred = startupDeferred
    private val startupRecoveryLane = Mutex()

    internal suspend fun reconcileStartupIfDeferred(admit: suspend () -> Boolean) {
        if (!startupDeferred || !admit()) return
        store.withDefaultRecovery { reconcile ->
            startupRecoveryLane.withLock {
                if (startupDeferred) {
                    startupRecovery = reconcile()
                    startupDeferred = false
                }
            }
        }
    }

    internal val sourceRenderer = DefaultRenderCoordinator(decoder, geometryEngine, AppearanceEngine(budget, appearance), queue = decodeQueue)
    /** One queue per initialized Application graph, sharing the SAME decoded/intermediate/retained-output allowance. A val, not a factory/getter: Activity/editor consumers must not create independent processing slots or budgets. Construction opens no files and starts no work. */
    val renderer: RenderCoordinator = object : RenderCoordinator {
        override suspend fun render(request: RenderRequest): RenderResult = try {
            store.withDefaultSourceRead { sourceRenderer.usingDefaultSource(it).render(request) }
        } catch (failure: RepositoryFailure) {
            if (failure.error.safeMessageKey != "default_source_unavailable") throw failure
            RenderResult(request, RenderStatus.STORAGE_FAILED, null, emptyList(), listOf(failure.error.safeMessageKey))
        }
    }

    /** Source overlays and recipe results can be requested together, but cannot both hold a full-source decode. */
    internal suspend fun originalPreview(sourceId: String, longEdge: Int = 1024): OriginalPreviewBitmap =
        store.withDefaultSourceRead { loan ->
            decodeQueue.withLock {
                OriginalPreviewBitmapLoader(OriginalPreviewLoader(decoder.withCommittedSources(loan), budget), budget)
                    .load(sourceId, longEdge)
            }
        }

    override fun close() = store.close()
}
