package app.pristinepage.data.repository

import android.content.Context
import android.net.Uri
import androidx.annotation.RestrictTo
import androidx.room.Room
import app.pristinepage.data.db.DefaultInventoryQueries
import app.pristinepage.data.db.PageOrientationReviewRow
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.db.RetainingRoomOpenHelper
import app.pristinepage.data.db.CatalogRoomDatabase
import app.pristinepage.data.db.privateCatalogMigrations
import app.pristinepage.data.files.DerivedFiles
import app.pristinepage.data.files.AndroidInventoryTopology
import app.pristinepage.data.files.InventoryDirectories
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.library.AndroidLibraryBackupHistory
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidDefaultSourceScope
import app.pristinepage.data.library.DefaultSourceScope
import app.pristinepage.data.library.DefaultImportStatus
import app.pristinepage.data.library.LibraryFolderExportReceipt
import app.pristinepage.data.library.RoomDefaultImportHistory
import app.pristinepage.data.library.RoomLibraryFolderExport
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryFolderExportRequest
import app.pristinepage.data.library.LibraryFolderExportState
import app.pristinepage.data.library.LibrarySnapshotAdmission
import app.pristinepage.data.library.androidPrivateLibraryNode
import app.pristinepage.data.library.requireDefaultNotRetired
import app.pristinepage.data.library.withDefaultInventoryAdmission
import app.pristinepage.data.model.ExportSnapshot
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.ImportSessionId
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.OrdinaryExportProfile
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RecoveryReport
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.model.TransactionId
import java.io.File
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Owns one private database and its import participants. The application retains this scope; Activities receive ports, never construct Room or close a store still used by another consumer. Closing this database does not release process-lifetime ownership locks or delete retained files. */
class PrivateImportStore private constructor(
    private val context: Context,
    private val database: PristineDatabase,
    private val root: File,
    private val privateFiles: Path,
    private val physicalSourceScope: DefaultSourceScope,
    private val sourceScope: DefaultSourceScope,
    private val sourceRecovery: DefaultSourceRecovery,
    private val defaultImportHistory: RoomDefaultImportHistory,
    private val owners: FileOperationOwners,
    private val terminalPngVerification: RoomTerminalPngReads.AcquiredSetVerification?,
    val documents: DocumentRepository,
    private val sessionPorts: RoomImportSessions,
    val sources: BoundSourceIngest,
    private val boundIngress: BoundSourceIngest,
    private val originals: CommittedSources,
    private val documentCatalog: RoomDocumentCatalog,
    val editablePages: EditablePages,
    internal val atelierDrafts: RoomAtelierDrafts,
    val atelier: AtelierAcquisition,
) : AutoCloseable {
    val catalog: DocumentCatalog get() = documentCatalog
    val albums: AlbumCatalog get() = documentCatalog
    val albumSearch: SearchableAlbumCatalog get() = documentCatalog
    private val exportLifetime = OrdinaryExportLifetime(database::close)
    val savedOcr: SavedOcrWork by lazy { SavedOcrWork.bind(OcrComposition.from(this)) }
    val sourceMetadata: RoomSourceMetadataSearch by lazy { SourceMetadataComposition.bind(this) }

    val imports: ImportSessionCommands = object : ImportSessionCommands {
        override suspend fun beginImport(documentId: DocumentId, expectedDocumentRevision: Long, anchorPageId: PageId?) =
            withDefaultSourceRead { sessionPorts.beginImport(documentId, expectedDocumentRevision, anchorPageId) }

        override suspend fun reserveImportItems(sessionId: ImportSessionId, count: Int) =
            withDefaultSourceRead { sessionPorts.reserveImportItems(sessionId, count) }

        override suspend fun bindImportItem(sessionId: ImportSessionId, ordinal: Int, uri: Uri) =
            withDefaultSourceRead { sessionPorts.bindImportItem(sessionId, ordinal, uri) }
    }

    val selections = ImportSelections { session, references ->
        withDefaultSourceRead { sessionPorts.prepareSelection(session, references) }
    }

    val lifecycle: ImportSessionLifecycle = object : ImportSessionLifecycle {
        override suspend fun cancelBatch(sessionId: ImportSessionId) =
            withDefaultSourceRead { sessionPorts.cancelBatch(sessionId) }

        override suspend fun cancelUnboundBatch(sessionId: ImportSessionId) =
            withDefaultSourceRead { sessionPorts.cancelUnboundBatch(sessionId) }
    }

    /** Compatibility for existing synthetic assertions. Production callers borrow an original through a scoped consumer. */
    @get:RestrictTo(RestrictTo.Scope.TESTS)
    val committedSources: CommittedSources get() = originals

    override fun close() = exportLifetime.close()

    /** Take before a decode/execution queue. Pass the loan to every nested original reader; it expires before return. */
    suspend fun <T> withDefaultSourceRead(read: suspend (DefaultSourceRead) -> T): T {
        var result: T? = null
        try {
            return sourceScope.read { lease -> read(DefaultSourceRead(sourceScope, lease, originals)).also { result = it } }
        } catch (failure: Throwable) {
            // A cancellation can prevent delivery after a renderer transferred an owned raster to this boundary.
            try { (result as? AutoCloseable)?.close() }
            catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            if (failure is IOException) {
                throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "default_source_unavailable", null))
            }
            throw failure
        }
    }

    class DefaultSourceRead internal constructor(
        private val scope: DefaultSourceScope,
        private val lease: DefaultSourceScope.Lease,
        private val sources: CommittedSources,
    ) : ScopedCommittedOriginals {
        override suspend fun withOriginal(
            sourceId: SourceId, expected: ExportSourceBinding?, read: suspend (CommittedSourceBinding, File) -> Unit,
        ) = use(scope) {
            val source = if (expected == null) sources.load(sourceId)
                else (sources as ProducerCommittedSources).loadForProducer(sourceId, expected)
            read(source.binding(), source.file)
        }

        internal suspend fun <T> use(expected: DefaultSourceScope, read: suspend () -> T): T =
            expected.read(lease) { read() }
    }

    /** For standalone decode callers which have not entered a render, OCR or export queue. */
    fun scopedDefaultOriginals(): ScopedCommittedOriginals = ScopedCommittedOriginals { id, expected, read ->
        withDefaultSourceRead { loan -> loan.withOriginal(id, expected, read) }
    }

    /** Keep selection preparation and every child's first replay in the same graph-bound shared loan. */
    suspend fun <T> withDefaultPhotoImport(run: suspend (ImportSelections, BoundSourceIngest) -> T): T =
        withDefaultSourceRead { loan ->
            val prepare = ImportSelections { session, references ->
                loan.use(sourceScope) { sessionPorts.prepareSelection(session, references) }
            }
            val ingest = object : BoundSourceIngest {
                override suspend fun ingestBoundProvider(boundReference: String, session: ImportSessionId): IngestResult =
                    loan.use(sourceScope) { boundIngress.ingestBoundProvider(boundReference, session) }
            }
            run(prepare, ingest)
        }

    /** Enter the source scope before the app serializes deferred startup bookkeeping. */
    suspend fun withDefaultRecovery(recover: suspend (suspend () -> RecoveryReport) -> Unit) {
        try {
            sourceScope.read { lease -> recover { sourceRecovery.reconcile(lease) } }
        } catch (_: IOException) {
            DefaultSourceRecovery.unavailable()
        }
    }

    /** Caller holds the exact issuing Default graph through this scope. The session owns only bounded in-process cursors and cannot reopen or recover the store. */
    internal suspend fun withDefaultInventory(
        activation: LibraryActivation, inspect: suspend (DefaultInventorySession) -> Unit,
    ) = exportLifetime.retainLibraryBackup {
        withContext(Dispatchers.IO) {
            if (!database.isOpen || root.toPath() != privateFiles.resolve("store")) inventoryUnavailable()
            val scanner = DefaultStoreInventory(DefaultInventoryQueries(database.openHelper.readableDatabase),
                InventoryDirectories(root.toPath(), { androidPrivateLibraryNode(it).first }, ::androidPrivateLibraryNode,
                    requireSecureStreams = true, androidTopology = AndroidInventoryTopology(privateFiles)))
            scanner.use { inventory ->
                val session = DefaultInventorySession(inventory.start) { ticket, budget, consume ->
                    try {
                        val page = withContext(Dispatchers.IO) {
                            val active = { coroutineContext.ensureActive() }
                            withDefaultInventoryAdmission(privateFiles, activation, ::androidPrivateLibraryNode, active, sourceScope) {
                                inventory.read(ticket, budget, active)
                            }
                        }
                        val active = { coroutineContext.ensureActive() }
                        // Reacquire on the resumed recipient context; no dispatcher handoff or suspension may occur before consumption.
                        withDefaultInventoryAdmission(privateFiles, activation, ::androidPrivateLibraryNode, active) {
                            consume(page)
                        }
                    } catch (canceled: CancellationException) {
                        inventory.close()
                        throw canceled
                    } catch (_: IOException) {
                        inventory.close()
                        inventoryUnavailable()
                    } catch (_: SecurityException) {
                        inventory.close()
                        inventoryUnavailable()
                    }
                }
                inspect(session)
            }
        }
    }

    private fun inventoryUnavailable(): Nothing =
        throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "default_inventory_unavailable", null))

    /** The caller retains the issuing Default graph. An observed duplicate remains in place; no durable reclaim authority is installed. */
    internal suspend fun inspectCommittedIngestStage(activation: LibraryActivation, transaction: TransactionId): CommittedIngestStageInspection =
        exportLifetime.retainLibraryBackup {
            withContext(Dispatchers.IO) {
                if (!database.isOpen || root.toPath() != privateFiles.resolve("store")) inventoryUnavailable()
                val checkpoint = { coroutineContext.ensureActive() }
                try {
                    withDefaultInventoryAdmission(privateFiles, activation, ::androidPrivateLibraryNode, checkpoint, sourceScope) {
                        InventoryDirectories(root.toPath(), { androidPrivateLibraryNode(it).first }, ::androidPrivateLibraryNode,
                            requireSecureStreams = true, androidTopology = AndroidInventoryTopology(privateFiles)).use { directories ->
                            RoomCommittedIngestStageInspection(database, directories).inspect(transaction, checkpoint)
                        }
                    }
                } catch (_: IOException) {
                    inventoryUnavailable()
                } catch (_: SecurityException) {
                    inventoryUnavailable()
                }
            }
        }

    /** Observe the existing owner only, without reopening Room or obtaining a file or provider write lane. */
    suspend fun defaultFolderImportStatus(activation: LibraryActivation, operation: String?): DefaultImportStatus =
        exportLifetime.retainLibraryBackup {
            withContext(Dispatchers.IO) {
                val startup = AndroidLibraryStartup(context)
                val checkpoint = { coroutineContext.ensureActive() }
                checkpoint()
                val origin = startup.observeDefaultImportOrigin(privateFiles, activation)
                defaultImportHistory.discoverOnIo(activation, operation, origin, checkpoint) {
                    checkpoint()
                    if (startup.observeDefaultImportOrigin(privateFiles, activation) != origin) throw IOException("The Default library history owner changed")
                }
            }
        }

    /** Refuse an unfinished draft/import under the old graph's cutover fence. This reads existing rows and does not retire anything. */
    suspend fun requireNoUnfinishedLibraryWork() = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        RoomMetadataAccess(database).transaction {
            LibrarySnapshotAdmission.verifyInTransaction(database.openHelper.readableDatabase, checkpoint)
        }
    }

    /** The caller holds the issuing Default graph exclusively through publication, adoption and graph retirement. */
    suspend fun moveDefaultToEmptyFolder(scratch: File, preview: app.pristinepage.data.library.AndroidLibraryStartup.FolderPreview.Empty,
        retainDestination: () -> Unit, beforePointerReplace: () -> Unit = {},
    ): app.pristinepage.data.library.LibraryActivation =
        app.pristinepage.data.library.AndroidLibraryStartup(context).confirmEmptyMove(scratch, preview, retainDestination, beforePointerReplace,
            app.pristinepage.data.library.DefaultEmptyMoveSource(context, database, root, physicalSourceScope, ::requireNoUnfinishedLibraryWork))

    suspend fun recoverDefaultMoveToEmptyFolder(scratch: File, activation: app.pristinepage.data.library.LibraryActivation, operation: String):
        app.pristinepage.data.library.LibraryActivation? =
        app.pristinepage.data.library.AndroidLibraryStartup(context).recoverEmptyMove(scratch, activation, operation,
            app.pristinepage.data.library.DefaultEmptyMoveSource(context, database, root, physicalSourceScope, ::requireNoUnfinishedLibraryWork))

    /** The application must keep the exact Default graph exclusively borrowed throughout this live cutover. */
    suspend fun moveDefaultToPopulatedFolder(scratch: File, preview: AndroidLibraryStartup.DefaultPopulatedMovePreview,
        retainDestination: () -> Unit, beforePointerReplace: () -> Unit = {},
    ): app.pristinepage.data.library.LibraryActivation =
        AndroidLibraryStartup(context).confirmDefaultPopulatedMove(scratch, preview,
            app.pristinepage.data.library.DefaultPopulatedMoveSource(context, database, root, physicalSourceScope, ::requireNoUnfinishedLibraryWork),
            retainDestination, beforePointerReplace)

    suspend fun recoverDefaultMoveToPopulatedFolder(scratch: File, activation: app.pristinepage.data.library.LibraryActivation, operation: String):
        app.pristinepage.data.library.LibraryActivation? =
        AndroidLibraryStartup(context).recoverDefaultPopulatedMove(scratch, activation, operation,
            app.pristinepage.data.library.DefaultPopulatedMoveSource(context, database, root, physicalSourceScope, ::requireNoUnfinishedLibraryWork))

    /** A detached review of the current Default graph and the exact read-only Files source. */
    suspend fun inspectDefaultFolderImport(activation: app.pristinepage.data.library.LibraryActivation, source: android.net.Uri, scratch: File):
        app.pristinepage.data.library.DefaultFolderImportPreview =
        sourceScope.read {
            app.pristinepage.data.library.RoomDefaultFolderImport(context, database, root, scratch, defaultImportHistory).prepare(activation, source)
        }

    /** Application retains the exclusive Default graph loan; this does not replace or close that graph. */
    suspend fun importIntoDefaultFolder(preview: app.pristinepage.data.library.DefaultFolderImportPreview, scratch: File,
        beforeIntent: () -> Unit,
    ) = app.pristinepage.data.library.RoomDefaultFolderImport(context, database, root, scratch, defaultImportHistory)
        .confirm(preview, sourceScope, beforeIntent)

    /** Caller must have obtained the exact writable Files capability for an explicit backup. Does not change the active location. */
    suspend fun exportLibraryTo(request: LibraryFolderExportRequest): LibraryFolderExportReceipt =
        exportLibraryTo(request, null)

    /** Internal per-call observation; ordinary exports cannot select a checkpoint from their URI, journal, or preferences. */
    @JvmSynthetic
    internal suspend fun exportLibraryTo(request: LibraryFolderExportRequest,
        beforeMarker: ((String, String) -> Nothing)?,
    ): LibraryFolderExportReceipt = exportLifetime.retainLibraryBackup {
        sourceScope.read {
            RoomLibraryFolderExport(context, database, root).write(request, beforeMarker?.let { observer ->
                { generation -> observer(generation.libraryId, generation.id) }
            })
        }
    }

    /** Recovery observes only the private result of the exact operation; never reopens the provider for a write. */
    suspend fun inspectLibraryExport(operationId: String, issuedAt: LibraryActivation): LibraryFolderExportState =
        AndroidLibraryBackupHistory(context).inspect(operationId, issuedAt)

    suspend fun acknowledgeLibraryExport(receipt: LibraryFolderExportReceipt, issuedAt: LibraryActivation): Unit =
        AndroidLibraryBackupHistory(context).acknowledge(receipt, issuedAt)

    /** Pair the readonly metadata reader with the issuing store's exact database and retirement boundary. */
    internal class SourceMetadataComposition private constructor(store: PrivateImportStore) {
        internal val database = store.database
        internal val lifetime = store.exportLifetime

        companion object {
            @JvmSynthetic
            internal fun bind(store: PrivateImportStore) = RoomSourceMetadataSearch.bind(SourceMetadataComposition(store))
        }
    }

    // Internal only and lazy: the import-only path does not construct derived-file or export participants.
    internal val ordinaryExport: OrdinaryExport by lazy { ExportComposition.bind(this) }
    val albumExports: NamedAlbumExports by lazy { ExportComposition.bindNamed(this) }

    /** Only guarded services cross this boundary. In particular, no caller can retrieve or supply this store's write ports. */
    internal class OrdinaryExport private constructor(private val composition: ExportComposition) {
        internal fun assembly(preflight: suspend (ExportSnapshot, List<JobId>) -> OperationError?): RoomFreshExportAssembly =
            RoomFreshExportAssembly.forOrdinaryExport(composition, preflight)

        internal fun terminalReads(profile: OrdinaryExportProfile): RoomTerminalPngReads.Retained =
            RoomTerminalPngReads.Retained(composition, profile)

        internal fun renderFiles(): RoomRenderFileExecution = RoomRenderFileExecution(composition)

        internal fun renderCompletion(): RoomRenderCompletion = RoomRenderCompletion(renderFiles())

        companion object {
            internal fun from(composition: ExportComposition): OrdinaryExport = OrdinaryExport(composition)
        }
    }

    /** Construction input for the guarded implementations, not a returned capability. Private creation takes only an already opened store, never a database/root/owner tuple. */
    internal class ExportComposition private constructor(store: PrivateImportStore) {
        internal val database = store.database
        internal val owners = store.owners
        internal val files = DerivedFiles(store.root)
        internal val lifetime = store.exportLifetime
        internal val sourceScope = store.sourceScope
        internal val terminalPngVerification = store.terminalPngVerification

        companion object {
            internal fun bind(store: PrivateImportStore): OrdinaryExport = OrdinaryExport.from(ExportComposition(store))
            internal fun bindNamed(store: PrivateImportStore): NamedAlbumExports = NamedAlbumExports(ExportComposition(store))
        }
    }

    /** Only an opened store can supply this paired database, lifetime and ownership registry. */
    internal class OcrComposition private constructor(store: PrivateImportStore) {
        internal val database = store.database
        internal val owners = store.owners
        internal val lifetime = store.exportLifetime
        private val root = store.root
        internal fun derivedFiles() = DerivedFiles(root)

        companion object {
            @JvmSynthetic
            internal fun from(store: PrivateImportStore): OcrComposition = OcrComposition(store)
        }
    }

    companion object {
        /** Compose the same Room ingress and Atelier ports for an already independently admitted private database and byte root. */
        internal fun bindAtelier(
            database: CatalogRoomDatabase, files: SourceFiles, owners: FileOperationOwners, provider: SourceInput,
            inspector: SourceInspector, admission: RecipeAdmission, recoverDefault: Boolean,
            deletionActivation: LibraryActivation? = null,
            sourceScope: DefaultSourceScope? = null,
        ): AtelierPorts {
            val metadata = RoomMetadataAccess(database, deletionActivation)
            val defaultDatabase = if (recoverDefault) requireNotNull(database as? PristineDatabase) else null
            val sessions = RoomImportSessions(database)
            val completion = RoomIngestCompletion(database, files)
            val ingress = RoomSourceStore(files, provider, inspector, RoomIngestPreparation(database), RoomIngestLookup(database),
                completion, completion, RoomIngestPhases(database), RoomJobLeases(database, owners), owners,
                restarts = defaultDatabase?.let { RoomIngestRestarts(it, files, owners) })
            // A temporary provider reference is not a retained read grant. Selected drafts do not run the Default recovery pass.
            val sources = if (sourceScope == null) ingress else object : BoundSourceIngest {
                override suspend fun ingestBoundProvider(boundReference: String, session: ImportSessionId): IngestResult =
                    try {
                        // Includes initial replay, staging-inspector use, restart, completion and their descriptor cleanup.
                        sourceScope.read { ingress.ingestBoundProvider(boundReference, session) }
                    } catch (_: IOException) {
                        IngestResult.Rejected(session, OperationError(OperationErrorCode.STORAGE_FAILED, true, "default_source_busy", session.value))
                    }
            }
            val coordinator = defaultDatabase?.let { RoomStoreRecovery(it, RoomRecoveryCoordinator(it, files, owners)) }
            val scopedRecovery = if (coordinator == null || sourceScope == null) null else DefaultSourceRecovery(sourceScope, coordinator)
            val orientationReview = defaultDatabase?.let { db ->
                OrientationReviewWriter { records, createdAt ->
                    val reviews = db.pageOrientationReviews()
                    var inserted = 0
                    for (record in records) {
                        if (reviews.insert(PageOrientationReviewRow(
                                record.pageId.value, "orientation_unresolved", record.recipeRevision,
                                record.recipeSha256, record.orientationSignature, createdAt,
                            )) == -1L
                        ) throw IllegalStateException("orientation_review_write_failed")
                        inserted++
                    }
                    inserted
                }
            }
            val documents = RoomDocumentRepository(metadata, admission, recovery = scopedRecovery ?: coordinator,
                orientationReview = orientationReview)
            val draftRows = database.atelierDrafts()
            val drafts = RoomAtelierDrafts(metadata, draftRows, sessions)
            val editable = RoomEditablePages(metadata, database.catalog())
            val originals = RoomCommittedSources(metadata, database.catalog(), files)
            return AtelierPorts(metadata, sessions, sources, originals, editable, documents, drafts,
                AtelierAcquisition(drafts, draftRows, editable, documents), scopedRecovery, ingress)
        }

        /** No destructive migration fallback, provider resumption or optimistic renderer admission. Opening verifies Room on IO; cancellation during result dispatch closes the database even if the caller never receives the constructed owner. */
        @JvmStatic @JvmOverloads suspend fun open(context: Context, provider: SourceInput, inspector: SourceInspector, admission: RecipeAdmission = RecipeAdmission { _, _ -> OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "renderer_unavailable", null) }): PrivateImportStore =
            openStore(context, provider, inspector, admission, null, null)

        suspend fun openForDefaultActivation(context: Context, issuedAt: LibraryActivation, provider: SourceInput,
            inspector: SourceInspector, admission: RecipeAdmission,
        ): PrivateImportStore = openStore(context, provider, inspector, admission, null, issuedAt)

        /** The application holds the issuing Default activation through each deletion command. Selected and detached stores do not install this port. */
        suspend fun openDefault(context: Context, provider: SourceInput, inspector: SourceInspector, admission: RecipeAdmission,
            activation: LibraryActivation): PrivateImportStore = openStore(context, provider, inspector, admission, null, activation)

        /** Trusted construction only; neither the opened store nor its export facade can replace this pair. No verifier is wired by the import-only entry. */
        @JvmSynthetic
        internal suspend fun openWithTerminalPngVerification(
            context: Context, provider: SourceInput, inspector: SourceInspector, admission: RecipeAdmission,
            verification: RoomTerminalPngReads.AcquiredSetVerification,
        ): PrivateImportStore = openStore(context, provider, inspector, admission, verification, null)

        private suspend fun openStore(
            context: Context, provider: SourceInput, inspector: SourceInspector, admission: RecipeAdmission,
            verification: RoomTerminalPngReads.AcquiredSetVerification?, activation: LibraryActivation? = null,
        ): PrivateImportStore {
            var opened: PristineDatabase? = null
            try {
                return withContext(Dispatchers.IO) {
                    coroutineContext.ensureActive()
                    val privateFiles = context.applicationContext.filesDir.canonicalFile.toPath()
                    requireDefaultNotRetired(privateFiles)
                    val startup = AndroidLibraryStartup(context)
                    val issuedAt = activation ?: startup.requireDefaultActivation()
                    val storeDirectory = privateFiles.resolve("store")
                    val physicalSourceScope = AndroidDefaultSourceScope(privateFiles).scope
                    val database = Room.databaseBuilder(context.applicationContext, PristineDatabase::class.java, "pristinepage.db")
                        .openHelperFactory(RetainingRoomOpenHelper())
                         .addMigrations(*privateCatalogMigrations()).build()
                    opened = database
                    val databasePath = context.applicationContext.getDatabasePath("pristinepage.db").toPath()
                    val (sql, databaseNode) = physicalSourceScope.read {
                        startup.requireDefaultSourceIssuer(privateFiles, issuedAt, checkMove = false)
                        database.openHelper.writableDatabase to androidPrivateLibraryNode(databasePath)
                    }
                    val sourceScope = physicalSourceScope.forIssuer {
                        if (!database.isOpen || androidPrivateLibraryNode(databasePath) != databaseNode) {
                            throw IOException("The issuing Default catalog changed")
                        }
                        startup.requireDefaultSourceIssuer(privateFiles, issuedAt)
                    }
                    val root = storeDirectory.toFile()
                    val files = SourceFiles(root)
                    val owners = FileOperationOwners(root)
                    // Direct/test callers remain fail-closed by default. Application supplies the image-owned structural policy explicitly; data never imports rendering or infers capability from a stored recipe name.
                    val atelier = bindAtelier(database, files, owners, provider, inspector, admission, recoverDefault = true,
                        deletionActivation = activation, sourceScope = sourceScope)
                    coroutineContext.ensureActive()
                    PrivateImportStore(context.applicationContext, database, root, privateFiles, physicalSourceScope, sourceScope, checkNotNull(atelier.sourceRecovery),
                        RoomDefaultImportHistory(sql, privateFiles, root),
                        owners, verification, atelier.documents, atelier.sessions, atelier.sources, atelier.boundIngress,
                        atelier.originals, RoomDocumentCatalog(atelier.metadata, database.catalog()),
                        atelier.editable, atelier.drafts, atelier.acquisition)
                }
            } catch (failure: Throwable) {
                // Preserve the initiating structured failure/cancellation even if close encounters another storage fault. No reset, schema rewrite or file cleanup is attempted.
                ImportInitializationCleanup.close(opened?.let { database -> AutoCloseable { database.close() } })
                when (failure) {
                    is CancellationException -> throw failure
                    is RepositoryFailure -> throw failure
                    is Exception -> throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "private_store_open_failed", null))
                    else -> throw failure
                }
            }
        }
    }

    internal class DefaultSourceRecovery(private val scope: DefaultSourceScope, private val coordinator: RoomStoreRecovery) : RecoveryCoordinator {
        override suspend fun reconcile() = reconcile(null)

        suspend fun reconcile(lease: DefaultSourceScope.Lease?): RecoveryReport = try {
            scope.read(lease) { coordinator.reconcile() }
        } catch (_: IOException) {
            unavailable()
        }

        companion object {
            fun unavailable(): Nothing =
                throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "store_recovery_failed", null))
        }
    }

    internal class AtelierPorts(
        val metadata: RoomMetadataAccess, val sessions: RoomImportSessions, val sources: BoundSourceIngest, val originals: RoomCommittedSources,
        val editable: EditablePages, val documents: DocumentRepository, val drafts: RoomAtelierDrafts, val acquisition: AtelierAcquisition,
        val sourceRecovery: DefaultSourceRecovery?,
        val boundIngress: BoundSourceIngest,
    )
}
