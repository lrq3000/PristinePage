package app.pristinepage.data.repository

import app.pristinepage.data.db.ExportArtifactRow
import app.pristinepage.data.db.FileTransactionRow
import app.pristinepage.data.db.JobRow
import app.pristinepage.data.db.PublicationRow
import app.pristinepage.data.db.ShareLeaseRow
import app.pristinepage.data.files.DerivedByteLimitExceeded
import app.pristinepage.data.files.DerivedFileTarget
import app.pristinepage.data.files.DerivedKind
import app.pristinepage.data.files.SealedDerived
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.*

/** A cancellation may release a lease only when there is no owner or that owner is positively ENDED. */
internal fun cancellationMayClearLease(owner: String?, state: LeaseOwnerState?): Boolean =
    owner == null || state == LeaseOwnerState.ENDED

/** The ENDED decision is valid only for the exact lease row observed before the decision. */
internal fun cancellationLeaseStillCurrent(
    observedOwner: String?, observedUntil: Long?, observedAttempt: Long,
    currentOwner: String?, currentUntil: Long?, currentAttempt: Long,
): Boolean = observedOwner == currentOwner && observedUntil == currentUntil && observedAttempt == currentAttempt

/** Foreground and resumed production of one named artifact through the same private readiness transaction. */
class NamedAlbumExports internal constructor(private val store: PrivateImportStore.ExportComposition) {
    interface Encoder {
        suspend fun check(snapshot: ExportSnapshot): OperationError?
        suspend fun prepare(snapshot: ExportSnapshot): PreparedArtifact
    }

    interface PreparedArtifact : AutoCloseable {
        fun write(sink: OutputStream, checkpoint: () -> Unit)
        fun verify(closed: File, checkpoint: () -> Unit)
    }

    /** Frozen display filename, but no exposed filesystem path. Only the issuing store may copy this exact artifact. */
    class Ready internal constructor(
        internal val issuer: NamedAlbumExports,
        internal val artifact: ExportArtifactRow,
        internal val journal: FileTransactionRow,
        val filename: String,
        val ticket: NamedExportTicket? = null,
    ) {
        val mime: String get() = artifact.mime
        val byteCount: Long get() = artifact.byteCount
        val sha256: String get() = artifact.byteSha256
        val artifactId: String get() = artifact.artifactId
    }

    private val dao = store.database.exportSnapshots()
    private val metadata = RoomMetadataAccess(store.database)
    private val jobs = store.database.jobLeases()

    suspend fun exportDurably(
        activation: LibraryActivation, documentId: DocumentId, revision: Long, settings: ExportSettings,
        profile: OrdinaryExportProfile, encoder: Encoder, sourceLoan: PrivateImportStore.DefaultSourceRead,
        request: NamedExportRequest = NamedExportRequest(),
        offer: suspend (NamedExportTicket) -> Unit,
    ): Ready = withContext(Dispatchers.IO) {
        storage(documentId.value) {
            store.lifetime.retain(documentId.value) {
                sourceLoan.use(store.sourceScope) {
                    // Enter the derived-file lane only after validating the issuing graph's loan.
                    store.owners.withOrdinaryDerivedLane(JobId(documentId.value)) {
                        request.deliver(cancel = ::settleCancellation) {
                            val ticket = snapshots(profile, encoder).freezeNamed(documentId, revision, settings, activation, request::committed)
                            if (request.cancelRequested) throw CancellationException("Named export canceled")
                            // Best effort only. The committed scoped Room row remains discoverable if delivery is lost here.
                            offer(ticket)
                            produceTicket(ticket, encoder) { request.cancelRequested }
                        }
                    }
                }
            }
        }
    }

    class PendingPage internal constructor(
        val tickets: List<NamedExportTicket>, val continuation: Long?, val through: Long?,
    )

    /** One bounded inspection window; the Room continuation is transient and never enters a scheduler payload. */
    suspend fun pending(activation: LibraryActivation, after: Long?, through: Long?, limit: Int): PendingPage =
        withContext(Dispatchers.IO) {
            require(limit in 1..32)
            store.lifetime.retain(activation.libraryId) {
                val ceiling = through ?: dao.namedWakeCeiling() ?: return@retain PendingPage(emptyList(), null, null)
                val rows = dao.namedWakeRows(namedExportScope(activation), after, ceiling, limit)
                val tickets = rows.mapNotNull { row -> row.jobId?.let { NamedExportTicket(activation, JobId(it)) } }
                val continuation = rows.lastOrNull()?.position?.takeIf { rows.size == limit && it < ceiling }
                PendingPage(tickets, continuation, ceiling)
            }
        }

    /** A local worker has no publication authority until it obtains resource admission and a fresh exact Room lease. */
    suspend fun execute(ticket: NamedExportTicket, encoder: Encoder, sourceLoan: PrivateImportStore.DefaultSourceRead) = withContext(Dispatchers.IO) {
        storage(ticket.jobId.value) {
            store.lifetime.retain(ticket.jobId.value) {
                sourceLoan.use(store.sourceScope) {
                    store.owners.withOrdinaryDerivedLane(ticket.jobId) {
                        when (metadata.transaction { readScopedJob(ticket).state }) {
                            "SUCCEEDED" -> readReady(ticket) // A missed success acknowledgment must never re-encode.
                            "CANCELED", "FAILED" -> Unit
                            else -> produceTicket(ticket, encoder) { false }
                        }
                        Unit
                    }
                }
            }
        }
    }

    suspend fun reopen(ticket: NamedExportTicket): Ready = withContext(Dispatchers.IO) {
        storage(ticket.jobId.value) {
            store.lifetime.retain(ticket.jobId.value) {
                store.owners.withOrdinaryDerivedLane(ticket.jobId) { readReady(ticket) }
            }
        }
    }

    suspend fun status(ticket: NamedExportTicket): NamedExportDisposition = withContext(Dispatchers.IO) {
        storage(ticket.jobId.value) {
            store.lifetime.retain(ticket.jobId.value) {
                val observed = metadata.transaction { readScopedJob(ticket) }
                terminalDisposition(observed)?.let { return@retain it }
                if (!couldHaveUnleasedMarker(observed)) return@retain NamedExportDisposition.PENDING
                // A live cooperating writer holds this lane across both registration and lease acquisition.
                store.owners.withOrdinaryDerivedLane(ticket.jobId) {
                    val job = metadata.transaction { readScopedJob(ticket) }
                    terminalDisposition(job) ?: if (hasUnleasedMarker(ticket.jobId, job)) {
                        NamedExportDisposition.OWNER_SLOT_BLOCKED
                    } else NamedExportDisposition.PENDING
                }
            }
        }
    }

    suspend fun shouldOfferWake(ticket: NamedExportTicket): Boolean = ticket.shouldOfferNamedWake(::status)

    private fun couldHaveUnleasedMarker(job: JobRow): Boolean =
        job.leaseOwner == null && job.attempt in 0 until NAMED_EXPORT_ATTEMPTS &&
            job.state in setOf("ADMITTED", "WAITING_RESOURCE", "RETRYABLE")

    private fun hasUnleasedMarker(jobId: JobId, row: JobRow): Boolean =
        couldHaveUnleasedMarker(row) && store.owners.namedAttemptOccupied(jobId, row.attempt + 1)

    suspend fun cancel(ticket: NamedExportTicket): Boolean =
        settleCancellation(ticket) == NamedExportDisposition.CANCELED

    /** Deliberate cancellation races the readiness transaction; no file/reader lock is held by this command. */
    suspend fun settleCancellation(ticket: NamedExportTicket): NamedExportDisposition = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        storage(ticket.jobId.value) {
            store.lifetime.retain(ticket.jobId.value) {
                val observation = metadata.transaction {
                    val job = readScopedJob(ticket)
                    if (job.state in setOf("CANCELED", "SUCCEEDED", "FAILED")) return@transaction job to null
                    val id = ExportSnapshotId(checkNotNull(job.snapshotId))
                    job to RoomExportSnapshots.SnapshotRead.capture(dao, id, System::currentTimeMillis, freshOnly = true, detach = true)
                }
                val (observed, captured) = observation
                if (captured == null) return@retain checkNotNull(terminalDisposition(observed))
                // A cancellation requested after a process death can retire only
                // when the named writer is positively ENDED. A live writer keeps
                // the lease until its own unwind clears it after the terminal
                // journal; UNKNOWN remains conservative and is not released.
                val ownerState = observed.leaseOwner?.let { store.owners.refresh(it) }
                if (!cancellationMayClearLease(observed.leaseOwner, ownerState)) {
                    return@retain NamedExportDisposition.UNSETTLED
                }
                val endedOwner = observed.leaseOwner != null && ownerState == LeaseOwnerState.ENDED
                val frozen = captured.authenticate()
                val id = frozen.snapshotId
                metadata.transaction {
                    val job = readScopedJob(ticket)
                    terminalDisposition(job)?.let { return@transaction it }
                    // Tie the ENDED decision to the exact observed lease. A retry
                    // may have reclaimed the slot between the two reads; a new
                    // live owner must never be cleared with the old decision.
                    if (!cancellationLeaseStillCurrent(observed.leaseOwner, observed.leaseUntil, observed.attempt,
                            job.leaseOwner, job.leaseUntil, job.attempt)
                    ) refuse(id.value, OperationErrorCode.REVISION_CONFLICT, "named_export_cancellation_race")
                    verifyJob(ticket, frozen, job)
                    captured.requireSameContent(RoomExportSnapshots.SnapshotRead.capture(dao, id, System::currentTimeMillis, freshOnly = true))
                    context.ensureActive()
                    val now = System.currentTimeMillis()
                    if (dao.transitionNamedJob(job.jobId, namedExportScope(ticket.activation), job.state, job.attempt,
                            job.leaseOwner, job.leaseUntil, job.updatedAt, job.errorCode, "CANCELED",
                            job.leaseOwner.takeUnless { endedOwner }, job.leaseUntil.takeUnless { endedOwner },
                            OperationErrorCode.CANCELED.name, now) != 1 ||
                        dao.failNamedAlbumSnapshot(id.value, captured.record.snapshotSha256, "CANCELED") != 1
                    ) refuse(id.value, OperationErrorCode.REVISION_CONFLICT, "named_export_snapshot_changed")
                    // A previous retryable attempt leaves a RETRYABLE journal.
                    // The job is now terminal, so close that evidence row in the
                    // same transaction; the row is retained, never deleted.
                    dao.closeNamedExportJournal(job.jobId, "CANCELED", OperationErrorCode.CANCELED.name, now)
                    context.ensureActive()
                    NamedExportDisposition.CANCELED
                }
            }
        }
    }

    private fun terminalDisposition(job: JobRow): NamedExportDisposition? = when (job.state) {
        "SUCCEEDED" -> NamedExportDisposition.READY
        "FAILED" -> NamedExportDisposition.FAILED
        "CANCELED" -> NamedExportDisposition.CANCELED
        else -> null
    }

    /**
     * Explicit, metadata-only retirement of an unstarted canceled request. Ready exports, attempted jobs and all filesystem evidence are outside this command.
     * Its snapshot header and canonical job remain as no-replay evidence. Other owners' source pins are neither removed nor reinterpreted.
     */
    suspend fun retireUnstarted(ticket: NamedExportTicket): Boolean = retire(ticket, terminal = false)

    /**
     * Terminal retirement of a failed, interrupted or started-canceled named request
     * after its lease is gone and before any ready artifact exists. It releases the
     * exact export-page/source pins, deletes the export pages and expires the
     * snapshot; the terminal job and journal rows remain as evidence. It refuses a
     * live lease, a ready artifact, a rendered page or a job pin it does not own.
     */
    suspend fun retireTerminal(ticket: NamedExportTicket): Boolean = retire(ticket, terminal = true)

    /**
     * Durable discovery for the case where the in-memory retained ticket is
     * gone after process death. It names only bounded terminal jobs that still
     * pass the exact lease/artifact/rendered/pin gates and retries each through
     * the same atomic [retireTerminal]. It never invents a new export or grants
     * access to an unverified artifact.
     */
    suspend fun retireTerminalOrphans(activation: LibraryActivation): Int = withContext(Dispatchers.IO) {
        val scope = namedExportScope(activation)
        val candidates = metadata.transaction { dao.terminalNamedRetirementCandidates(scope) }
        var retired = 0
        for (id in candidates) {
            try {
                if (retireTerminal(NamedExportTicket(activation, JobId(id)))) retired++
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) {
                // One damaged candidate must not prevent later exact gates from
                // retiring. The failure remains observable through the unchanged
                // candidate row and the returned count.
            }
        }
        retired
    }

    private suspend fun retire(ticket: NamedExportTicket, terminal: Boolean): Boolean = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val key = ticket.jobId
        storage(key.value) {
            store.lifetime.retain(key.value) {
                store.owners.withOrdinaryDerivedLane(key) retirement@{
                    val scope = namedExportScope(ticket.activation)
                    val owner = artifactOwner(key)
                    fun allowed(): Boolean {
                        val current = readScopedJob(ticket)
                        val snapshot = current.snapshotId ?: return false
                        return if (terminal) {
                            dao.terminalNamedRetirementAllowed(key.value, snapshot, scope)
                        } else {
                            dao.unstartedNamedRetirementAllowed(key.value, snapshot, owner, scope)
                        }
                    }
                    val captured = metadata.transaction {
                        val job = readScopedJob(ticket)
                        val id = ExportSnapshotId(checkNotNull(job.snapshotId))
                        if (!allowed()) return@transaction null
                        job to RoomExportSnapshots.SnapshotRead.capture(dao, id, System::currentTimeMillis,
                            detach = true, canceledRetirement = !terminal, terminalRetirement = terminal)
                    } ?: return@retirement false
                    val (job, before) = captured
                    val frozen = before.authenticate()
                    val id = frozen.snapshotId
                    val now = System.currentTimeMillis()
                    metadata.transaction {
                        context.ensureActive()
                        if (!allowed() || !sameJob(job, readScopedJob(ticket))) return@transaction false
                        verifyJob(ticket, frozen, job)
                        before.requireSameContent(RoomExportSnapshots.SnapshotRead.capture(dao, id, { now },
                            canceledRetirement = !terminal, terminalRetirement = terminal))
                        val pins = frozen.pages.map { page ->
                            val pageOwner = "export-page-v1/${id.value}/${page.ordinal}"
                            val source = page.sourceId.value
                            val hasUv = page.assetSetHash == OrdinaryExportProfile.uvDocAssetSetHash ||
                                page.assetSetHash == OrdinaryExportProfile.uvDocGcAssetSetHash
                            val hasGc = page.assetSetHash == OrdinaryExportProfile.gcAssetSetHash ||
                                page.assetSetHash == OrdinaryExportProfile.uvDocGcAssetSetHash
                            if (hasUv) {
                                // Capture validated the exact pin. Remove it only in this atomic retirement of its owner.
                                if (frozen.settings.format !in setOf(ExportFormat.JPEG, ExportFormat.IMAGE_ZIP, ExportFormat.PNG) || dao.releaseExportAssetPin(pageOwner,
                                        app.pristinepage.core.recipe.PaddleUvDoc.SHA256, app.pristinepage.core.recipe.PaddleUvDoc.ID, page.providers) != 1) integrity(id.value)
                            }
                            if (hasGc) {
                                if (frozen.settings.format !in setOf(ExportFormat.JPEG, ExportFormat.IMAGE_ZIP, ExportFormat.PNG) || dao.releaseExportAssetPin(pageOwner,
                                        app.pristinepage.core.recipe.GcdrNetGc.ASSET_SHA256, app.pristinepage.core.recipe.GcdrNetGc.PROVIDER_ID, page.providers) != 1) integrity(id.value)
                            }
                            if (!hasUv && !hasGc && page.assetSetHash != OrdinaryExportProfile.emptyAssetSetHash) integrity(id.value)
                            if (page.acceptedRenderId != null || !page.masks.contentEquals("[]".encodeToByteArray()) ||
                                !dao.exactNamedExportPin(pageOwner, source) || dao.namedRetirementHasOtherPin(pageOwner)
                            ) integrity(id.value)
                            pageOwner to source
                        }
                        val counts = pins.groupingBy { it.second }.eachCount().mapValues { (source, released) ->
                            val count = metadata.queries.countSourceReferences(source)
                            if (count < released || dao.namedSourceCounter(source) != count) integrity(id.value)
                            count - released
                        }
                        context.ensureActive()
                        for ((pageOwner, source) in pins) if (dao.releaseNamedExportPin(pageOwner, source) != 1) integrity(id.value)
                        for ((source, remaining) in counts) {
                            if (metadata.queries.countSourceReferences(source) != remaining ||
                                metadata.queries.setSourceRefCount(source, remaining) != 1 || dao.namedSourceCounter(source) != remaining
                            ) integrity(id.value)
                        }
                        val expired = if (terminal) {
                            dao.expireTerminalNamedSnapshot(id.value, frozen.snapshotHash)
                        } else {
                            dao.expireCanceledNamedSnapshot(id.value, frozen.snapshotHash)
                        }
                        if (dao.deleteRetiredNamedPages(id.value) != pins.size || expired != 1) integrity(id.value)
                        context.ensureActive()
                        true
                    }
                }
            }
        }
    }

    private fun snapshots(profile: OrdinaryExportProfile, encoder: Encoder) =
        RoomExportSnapshots(store.database, FileExportSourceProof(SourceFiles(store.files.canonicalRoot)),
            ExportAdmission(encoder::check), profile.rendererVersion, profile.encodingVersion, profile.backend, profile.precision)

    private suspend fun produceTicket(ticket: NamedExportTicket, encoder: Encoder, explicitlyCanceled: () -> Boolean): Ready {
        val row = metadata.transaction { readScopedJob(ticket) }
        if (hasUnleasedMarker(ticket.jobId, row)) store.owners.spentNamedAttempt(ticket.jobId)
        val snapshot = ExportSnapshotId(checkNotNull(row.snapshotId))
        val assembly = RoomFreshExportAssembly.forNamedAlbum(store, namedExportScope(ticket.activation)) { frozen, _ -> encoder.check(frozen) }
        val prepared = assembly.prepare(snapshot)
        if (prepared.jobId != ticket.jobId) integrity(ticket.jobId.value)
        val admitted = assembly.admitNamed(prepared, store.owners::refresh)
        return store.owners.runNamedAttempt(prepared.jobId, admitted.attempt + 1) { requester ->
            val acquired = assembly.acquire(admitted, requester, 600_000)
            produce(prepared.snapshot, acquired, encoder, ticket, explicitlyCanceled)
        }
    }

    private fun readScopedJob(ticket: NamedExportTicket): JobRow {
        val id = ticket.jobId.value
        val snapshot = dao.scopedNamedSnapshot(id, namedExportScope(ticket.activation))
            ?: refuse(id, OperationErrorCode.SOURCE_UNAVAILABLE, "named_export_scope_unavailable")
        requireOpaqueId(snapshot)
        if (dao.assemblyJobReadIsBounded(id) != true || dao.renderJobLeaseReadIsBounded(id) != true) integrity(id)
        val job = jobs.job(id) ?: integrity(id)
        if (job.snapshotId != snapshot || job.attempt != job.leaseGeneration ||
            (job.leaseOwner == null) != (job.leaseUntil == null)) integrity(id)
        return job
    }

    private fun verifyJob(ticket: NamedExportTicket, snapshot: ExportSnapshot, job: JobRow) {
        NamedAlbumJobInput.verify(ticket.jobId, snapshot, AssemblyJobIdentityRow(job.jobId, job.kind, job.idempotenceKey,
            job.canonicalInputSha256, job.snapshotId, job.input))
        if (dao.renderJobIdByKey(NamedAlbumJobInput.key(snapshot.snapshotId)) != job.jobId) integrity(job.jobId)
    }

    private suspend fun readReady(ticket: NamedExportTicket): Ready {
        val context = currentCoroutineContext()
        val active = { context.ensureActive() }
        val (job, captured) = metadata.transaction {
            val job = readScopedJob(ticket)
            val id = ExportSnapshotId(checkNotNull(job.snapshotId))
            val snapshot = RoomExportSnapshots.SnapshotRead.capture(dao, id, System::currentTimeMillis, detach = true)
            if (snapshot.record.state == "FROZEN" && job.state != "SUCCEEDED") {
                refuse(id.value, OperationErrorCode.REVISION_CONFLICT, "named_export_not_ready")
            }
            if (job.state != "SUCCEEDED" || job.attempt !in 1..NAMED_EXPORT_ATTEMPTS || job.leaseOwner != null || job.errorCode != null ||
                snapshot.record.state != "PRIVATE_READY") integrity(job.jobId)
            job to snapshot
        }
        active()
        val frozen = captured.authenticate()
        val id = frozen.snapshotId.value
        fun readMetadata(): Pair<ExportArtifactRow, FileTransactionRow> {
            val current = readScopedJob(ticket)
            if (!sameJob(job, current)) integrity(id)
            verifyJob(ticket, frozen, current)
            val snapshot = RoomExportSnapshots.SnapshotRead.capture(dao, frozen.snapshotId, System::currentTimeMillis)
            if (snapshot.record.state != "PRIVATE_READY") integrity(id)
            captured.requireSameContent(snapshot)
            val artifactId = dao.exportArtifactIdsForSnapshot(id, 2).singleOrNull() ?: integrity(id)
            requireOpaqueId(artifactId)
            val path = "exports/$id/$artifactId.bin"
            val bytes = artifactPayload(frozen, artifactId)
            val artifact = dao.namedReadyArtifact(artifactId, id, mime(frozen.settings), path, frozen.pages.size) ?: integrity(id)
            val owner = artifactOwner(ticket.jobId)
            if (dao.namedCommittedJournalCount(owner) != 1L) integrity(id)
            val journal = dao.namedReadyJournal(owner, job.attempt, path, bytes,
                artifact.byteSha256, artifact.byteCount) ?: integrity(id)
            requireOpaqueId(journal.transactionId)
            return artifact to journal
        }
        val (artifact, journal) = metadata.transaction(::readMetadata)
        inspectReadyFile(artifact, journal, active) { _, _ -> }
        metadata.transaction {
            val (afterArtifact, afterJournal) = readMetadata()
            if (artifact != afterArtifact || journal != afterJournal.copy(payload = journal.payload) ||
                !journal.payload.contentEquals(afterJournal.payload)) integrity(id)
        }
        active()
        return Ready(this, artifact, journal, AlbumExportNames(checkNotNull(frozen.settings.albumScope)).file(frozen.settings.format), ticket)
    }

    suspend fun export(documentId: DocumentId, revision: Long, settings: ExportSettings, profile: OrdinaryExportProfile, encoder: Encoder,
        sourceLoan: PrivateImportStore.DefaultSourceRead,
    ): Ready =
        withContext(Dispatchers.IO) {
            storage(documentId.value) {
                if (settings.albumScope == null) refuse(documentId.value, OperationErrorCode.INVALID_INPUT, "named_export_scope_required")
                store.lifetime.retain(documentId.value) {
                    sourceLoan.use(store.sourceScope) {
                        // Serialize under the existing derived-file lane, from freeze through completion.
                        store.owners.withOrdinaryDerivedLane(JobId(documentId.value)) {
                            val frozen = snapshots(profile, encoder).freezeExport(documentId, revision, settings)
                            val assembly = RoomFreshExportAssembly.forNamedAlbum(store) { snapshot, _ ->
                                if (snapshot.snapshotHash != frozen.snapshotHash) OperationError(OperationErrorCode.INTEGRITY_FAILED, false, "named_export_snapshot_mismatch", documentId.value)
                                else null
                            }
                            val admitted = assembly.admit(assembly.prepare(frozen.snapshotId))
                            store.owners.run { owner ->
                                val acquired = assembly.acquire(admitted, owner, 600_000)
                                produce(frozen, acquired, encoder, null) { true }
                            }
                        }
                    }
                }
            }
        }

    private suspend fun produce(frozen: ExportSnapshot, acquired: RoomFreshExportAssembly.Acquired, encoder: Encoder,
        ticket: NamedExportTicket?, explicitlyCanceled: () -> Boolean,
    ): Ready {
        val context = currentCoroutineContext()
        val snapshot = frozen.snapshotId.value
        val tx = UUID.randomUUID().toString()
        val artifactId = UUID.randomUUID().toString()
        val target = DerivedFileTarget(DerivedKind.EXPORT, artifactId, snapshot)
        val owner = artifactOwner(acquired.lease.jobId)
        val stage = "staging/$tx/derived.part"
        val final = "exports/$snapshot/$artifactId.bin"
        val payload = artifactPayload(frozen, artifactId)
        val mime = mime(frozen.settings)
        return try {
            finish(frozen, acquired, encoder, context, tx, artifactId, owner, stage, final, payload, mime, target, ticket)
        } catch (failure: Throwable) {
            val code = if (ticket != null && explicitlyCanceled()) OperationErrorCode.CANCELED else when (failure) {
                is CancellationException -> OperationErrorCode.CANCELED
                is RepositoryFailure -> failure.error.code
                is DerivedByteLimitExceeded, is OutOfMemoryError -> OperationErrorCode.RESOURCE_LIMIT
                is IOException -> OperationErrorCode.STORAGE_FAILED
                else -> OperationErrorCode.PROCESSING_FAILED
            }
            val state = when {
                code == OperationErrorCode.CANCELED -> if (explicitlyCanceled()) "CANCELED" else "INTERRUPTED"
                ticket != null && code == OperationErrorCode.STORAGE_FAILED -> "RETRYABLE"
                ticket != null && code == OperationErrorCode.RESOURCE_LIMIT && failure !is DerivedByteLimitExceeded -> "WAITING_RESOURCE"
                else -> "FAILED"
            }
            // Retain private bytes and the exact owner of the last attempt. A late cancel cannot undo a ready commit.
            withContext(NonCancellable) {
                val unwind = currentCoroutineContext()
                runCatching {
                    acquired.failAlbum(unwind, code, state) { now ->
                        val journalState = if (state in setOf("INTERRUPTED", "WAITING_RESOURCE", "RETRYABLE")) "RETRYABLE" else state
                        dao.failNamedAlbumIntent(tx, owner, acquired.attempt, stage, final, payload, journalState, now, code.name)
                        if (state in setOf("CANCELED", "FAILED") && dao.failNamedAlbumSnapshot(snapshot, frozen.snapshotHash, state) != 1) {
                            refuse(snapshot, OperationErrorCode.REVISION_CONFLICT, "named_export_snapshot_changed")
                        }
                    }
                }
            }
            throw failure
        }
    }

    private suspend fun finish(frozen: ExportSnapshot, acquired: RoomFreshExportAssembly.Acquired, encoder: Encoder,
        context: kotlin.coroutines.CoroutineContext, tx: String, artifactId: String, owner: String, stage: String, final: String,
        payload: ByteArray, mime: String, target: DerivedFileTarget, ticket: NamedExportTicket?): Ready {
        val active = { context.ensureActive() }
        val snapshot = frozen.snapshotId.value
        fun advance(previous: String, next: String, audit: Long, before: SealedDerived? = null, after: SealedDerived? = before) {
            if (dao.advanceNamedAlbumArtifact(tx, owner, acquired.attempt, stage, final, payload, previous, next, audit,
                    before?.sealSha256, before?.staged?.byteSha256, before?.staged?.byteCount,
                    after?.sealSha256, after?.staged?.byteSha256, after?.staged?.byteCount) != 1) {
                refuse(snapshot, OperationErrorCode.REVISION_CONFLICT, "named_export_journal_changed")
            }
        }
        acquired.albumTransaction(context) { now, fence ->
            dao.insertRenderIntent(FileTransactionRow(tx, "EXPORT", owner, "INTENT", stage, final,
                null, null, null, payload, acquired.attempt, null, now))
            fence()
            advance("INTENT", "COPYING", now)
        }
        fun live() = acquired.albumTransaction(context) { _, _ -> }
        val sealed = encoder.prepare(frozen).use { prepared ->
            live()
            val staged = store.files.stage(tx, target, MAX_ARTIFACT_BYTES, { prepared.write(it, active) }, active)
            live()
            store.files.readStaged(staged, active) { prepared.verify(it, active) }
            store.files.sealWithFence(staged, payload, active, ::live)
        }
        acquired.albumTransaction(context) { now, _ -> advance("COPYING", "SEALED", now, after = sealed) }
        if (ticket == null) store.files.moveWithFence(sealed, active, allowVerifiedExisting = false, authorize = ::live)
        else store.files.moveExclusive(sealed, active, ::live)
        acquired.albumTransaction(context) { now, _ -> advance("SEALED", "MOVED", now, sealed) }
        val digest = sealed.staged.byteSha256
        val length = sealed.staged.byteCount
        lateinit var artifact: ExportArtifactRow
        acquired.completeAlbum(context, write = { header, now ->
            artifact = ExportArtifactRow(artifactId, snapshot, 0, mime, final, digest, length, frozen.pages.size,
                "NAMED_ALBUM_READBACK_V1", "READY", now)
            dao.insertNamedAlbumArtifact(artifact)
            advance("MOVED", "COMMITTED", now, sealed)
            if (dao.markOrdinaryPngSnapshotPrivateReady(snapshot, header.documentId, header.documentRevision, header.snapshotSha256,
                    header.settings, header.createdAt, header.retainedUntil, now) != 1) {
                refuse(snapshot, OperationErrorCode.REVISION_CONFLICT, "named_export_snapshot_changed")
            }
        }, verify = {
            if (!dao.namedAlbumJournalMatches(tx, owner, acquired.attempt, stage, final, payload, sealed.sealSha256, digest, length) ||
                !matches(artifact) || dao.namedCommittedJournalCount(owner) != 1L ||
                dao.exportArtifactIdsForSnapshot(snapshot, 2) != listOf(artifactId)) {
                refuse(snapshot, OperationErrorCode.INTEGRITY_FAILED, "named_export_commit_mismatch")
            }
        })
        active()
        return Ready(this, artifact, FileTransactionRow(tx, "EXPORT", owner, "COMMITTED", stage, final, sealed.sealSha256,
            digest, length, payload, acquired.attempt, null, artifact.createdAt),
            AlbumExportNames(checkNotNull(frozen.settings.albumScope)).file(frozen.settings.format), ticket)
    }

    /** Reauthenticate the immutable artifact immediately before a single bounded, read-only source borrow. */
    suspend fun copy(ready: Ready, write: (InputStream, () -> Unit) -> Unit) = withContext(Dispatchers.IO) {
        require(ready.issuer === this@NamedAlbumExports)
        val artifact = ready.artifact
        val journal = ready.journal
        val context = currentCoroutineContext()
        val active = { context.ensureActive() }
        storage(artifact.artifactId) {
            store.lifetime.retain(artifact.snapshotId) {
                store.owners.withOrdinaryDerivedLane(JobId(artifact.snapshotId)) {
                    if (!metadata.transaction {
                        matchesReady(ready) && dao.namedAlbumJournalMatches(journal.transactionId, journal.ownerId, journal.attempt,
                            checkNotNull(journal.stagingPath), artifact.relativePath, journal.payload, checkNotNull(journal.sealSha256),
                            artifact.byteSha256, artifact.byteCount)
                    }) refuse(artifact.artifactId, OperationErrorCode.INTEGRITY_FAILED, "named_export_commit_mismatch")
                    inspectReadyFile(artifact, journal, active) { file, _ ->
                        file.inputStream().buffered().use { write(it, active) }
                    }
                }
            }
        }
    }

    private fun inspectReadyFile(artifact: ExportArtifactRow, journal: FileTransactionRow, checkpoint: () -> Unit,
        readback: (File, ByteArray) -> Unit,
    ) {
        val target = DerivedFileTarget(DerivedKind.EXPORT, artifact.artifactId, artifact.snapshotId)
        if (store.files.inspectBoundFinal(journal.transactionId, checkNotNull(journal.sealSha256), target,
                MAX_ARTIFACT_BYTES, checkpoint, authenticate = { sha, count, payload ->
                    require(sha == artifact.byteSha256 && count == artifact.byteCount && payload.contentEquals(journal.payload))
                }, readback = readback) == null
        ) integrity(artifact.artifactId)
    }

    private fun matches(row: ExportArtifactRow): Boolean =
        dao.namedAlbumArtifactMatches(row.artifactId, row.snapshotId, row.relativePath, row.mime, row.byteCount, row.byteSha256, row.pageCount, System.currentTimeMillis())

    private fun matchesReady(ready: Ready): Boolean = matches(ready.artifact) && (ready.ticket?.let {
        dao.scopedNamedCompletionMatches(it.jobId.value, ready.artifact.snapshotId, namedExportScope(it.activation), ready.journal.attempt)
    } ?: true)

    class Publication internal constructor(internal val ready: Ready, val id: String)

    suspend fun prepareSaveAs(ready: Ready): Publication = withContext(Dispatchers.IO) {
        require(ready.issuer === this@NamedAlbumExports)
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        metadata.transaction {
            if (!matchesReady(ready)) integrity(ready.artifactId)
            dao.insertNamedPublication(PublicationRow(id, ready.artifactId, null, "WAITING_DESTINATION", id, false,
                ready.sha256, ready.byteCount, 0, null, null, now, now))
        }
        Publication(ready, id)
    }

    suspend fun updateSaveAs(attempt: Publication, previous: String, next: String, uri: String? = null,
        sent: Long = 0, readback: Boolean = false, error: OperationErrorCode? = null) = withContext(Dispatchers.IO) {
        val ready = attempt.ready
        require(ready.issuer === this@NamedAlbumExports && sent in 0..ready.byteCount)
        require(uri == null || uri.length <= 4096 && uri.startsWith("content://"))
        require(when (previous) {
            "WAITING_DESTINATION" -> next == "CANCELED" && uri == null || next == "WRITING" && uri != null
            "WRITING" -> uri != null && next in setOf("OUTPUT_COMPLETED", "READBACK_VERIFIED", "PARTIAL_EXTERNAL", "NEEDS_VERIFICATION")
            else -> false
        })
        require(!readback || next == "READBACK_VERIFIED" && sent == ready.byteCount)
        require(next !in setOf("OUTPUT_COMPLETED", "READBACK_VERIFIED", "NEEDS_VERIFICATION") || sent == ready.byteCount)
        metadata.transaction {
            if (!matchesReady(ready) || dao.updateNamedPublication(attempt.id, ready.artifactId, previous, next, uri, sent,
                    ready.sha256.takeIf { readback }, error?.name, ready.sha256, ready.byteCount, System.currentTimeMillis()) != 1) {
                refuse(ready.artifactId, OperationErrorCode.REVISION_CONFLICT, "named_export_publication_changed")
            }
        }
    }

    suspend fun recordShare(ready: Ready, shareId: String, filename: String): Long = withContext(Dispatchers.IO) {
        require(ready.issuer === this@NamedAlbumExports)
        requireOpaqueId(shareId)
        require(filename == ready.filename && filename.isNotBlank() && filename.encodeToByteArray().size <= 255 &&
            filename.none { it.isISOControl() || it in "/\\:" } && !filename.startsWith("."))
        val now = System.currentTimeMillis()
        val expires = Math.addExact(now, 86_400_000L)
        metadata.transaction {
            if (!matchesReady(ready)) integrity(ready.artifactId)
            dao.insertNamedShareLease(ShareLeaseRow(shareId, ready.artifactId, "shared-exports/$shareId/$filename",
                "ACTIVE", now, expires, null))
        }
        expires
    }

    suspend fun revokeShare(ready: Ready, shareId: String) = withContext(Dispatchers.IO) {
        require(ready.issuer === this@NamedAlbumExports)
        requireOpaqueId(shareId)
        metadata.transaction {
            if (dao.revokeNamedShareLease(shareId, ready.artifactId) != 1) {
                refuse(ready.artifactId, OperationErrorCode.REVISION_CONFLICT, "named_export_share_changed")
            }
        }
    }

    suspend fun canOpenShare(shareId: String, filename: String, size: Long): Boolean = withContext(Dispatchers.IO) {
        requireOpaqueId(shareId)
        require(filename.isNotBlank() && filename.encodeToByteArray().size <= 255 && filename.none { it.isISOControl() || it in "/\\:" })
        store.lifetime.retain(shareId) {
            dao.namedShareCanOpen(shareId, "shared-exports/$shareId/$filename", size, System.currentTimeMillis())
        }
    }

    private inline fun <T> storage(id: String, action: () -> T): T = try { action() }
    catch (canceled: CancellationException) { throw canceled }
    catch (failure: RepositoryFailure) { throw failure }
    catch (_: DerivedByteLimitExceeded) { refuse(id, OperationErrorCode.RESOURCE_LIMIT, "named_export_byte_limit") }
    catch (_: OutOfMemoryError) { refuse(id, OperationErrorCode.RESOURCE_LIMIT, "named_export_allocation") }
    catch (_: SecurityException) { refuse(id, OperationErrorCode.PERMISSION_LOST, "named_export_permission") }
    catch (_: IOException) { throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "named_export_io", id)) }
    catch (_: Exception) { refuse(id, OperationErrorCode.INTEGRITY_FAILED, "named_export_verification_failed") }

    companion object {
        const val MAX_ARTIFACT_BYTES = 256L * 1024L * 1024L
        /** The scratch and artifact may share a volume. Charge both byte ceilings plus seal/metadata headroom on either volume. */
        fun jpegDiskAdmitted(scratchUsableBytes: Long, artifactUsableBytes: Long): Boolean =
            minOf(scratchUsableBytes, artifactUsableBytes) >= 2 * MAX_ARTIFACT_BYTES + 1024 * 1024
        private fun artifactOwner(job: JobId) = "named-album-v1:${job.value}"
        private fun artifactPayload(snapshot: ExportSnapshot, artifact: String) =
            "pristinepage-named-album-v1\u0000${snapshot.snapshotHash}\u0000${snapshot.snapshotId.value}\u0000$artifact".encodeToByteArray()

        internal fun mime(settings: ExportSettings): String = when (settings.format) {
            ExportFormat.JPEG -> "image/jpeg"
            ExportFormat.IMAGE_ZIP -> "application/zip"
            ExportFormat.PDF -> "application/pdf"
            // A named PNG export is a direct image for one page and an ordered
            // image set in the established ZIP container for multiple pages.
            ExportFormat.PNG -> if (settings.pages.size == 1) "image/png" else "application/zip"
        }

        private fun sameJob(a: JobRow, b: JobRow): Boolean =
            a == b.copy(input = a.input, checkpoint = a.checkpoint) && a.input.contentEquals(b.input) &&
                a.checkpoint.contentEquals(b.checkpoint)

        private fun integrity(id: String): Nothing =
            refuse(id, OperationErrorCode.INTEGRITY_FAILED, "named_export_commit_mismatch")

        private fun refuse(id: String, code: OperationErrorCode, key: String): Nothing =
            throw RepositoryFailure(OperationError(code, false, key, id))
    }
}
