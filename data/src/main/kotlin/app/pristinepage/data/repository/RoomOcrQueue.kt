package app.pristinepage.data.repository

import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrError
import app.pristinepage.core.ocr.OcrInput
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.db.JobRow
import app.pristinepage.data.db.OcrPageWorkRow
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.db.SourceReferenceRow
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** An observed current job, not a lease. The exact job and intent must still match inside enqueue. */
internal data class OcrRerunBinding(val job: JobId, val intent: OcrJobInput)

/** Recheck the full stored successor, including zero starts and lease, and the observed pin state. Room detaches BLOB arrays on read. */
internal fun ocrRerunReadbackMatches(expected: JobRow, actual: JobRow, wasPinned: Boolean, isPinned: Boolean): Boolean =
    wasPinned == isPinned && expected.input.contentEquals(actual.input) && expected == actual.copy(input = expected.input)

/** The caller supplies the effective configuration from its verified asset registry; the queue neither resolves files nor grants an attempt. */
internal class RoomOcrQueue(
    database: PristineDatabase,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val auditClock: () -> Long = System::currentTimeMillis,
) {
    private val metadata = RoomMetadataAccess(database)
    private val work = database.ocrPageWork()
    private val catalog = database.catalog()
    private val current = RoomOcrCurrentWork(database)
    private val reviews = database.pageOrientationReviews()

    suspend fun enqueue(page: EditablePage, configuration: OcrConfiguration, rerun: Boolean,
        observed: OcrRerunBinding? = null, confirmOrientation: Boolean = false): JobId = withContext(dispatcher) {
        val active = coroutineContext
        val id = page.pageId
        try {
            active.ensureActive()
            if (configuration.languagePacks == null || RecipeCodec.hash(page.recipe) != page.recipeHash) {
                refuse(OperationErrorCode.INVALID_INPUT, "ocr_queue_input_invalid", id)
            }
            val bytes = RecipeCodec.encode(page.recipe)
            val sourceBinding = page.recipe.geometry.source
            val base = OcrJobInput(page.documentId, OcrInput(id.value, page.recipeRevision, sourceBinding.sourcePixelHash),
                page.sourceId, page.recipeHash, 1, configuration)
            val result = metadata.transaction {
                active.ensureActive()
                if (!current.isSavedInputInTransaction(base)) refuse(OperationErrorCode.REVISION_CONFLICT, "ocr_input_changed", id)
                val old = current.readStoredInTransaction(id)
                // A page-level review marker outranks every job pointer. Only an explicit orientation confirmation or
                // an output-turn proof may clear it; a color, crop, perspective or curve edit must not.
                val marker = reviews.read(id.value)
                if (marker != null) {
                    when {
                        confirmOrientation -> reviews.clear(id.value)
                        orientationProofClears(marker.recipeSha256, marker.orientationSignature, page.recipe, page.recipeHash) ->
                            reviews.clear(id.value)
                        else -> throw RepositoryFailure(OperationError(
                            OperationErrorCode.INVALID_INPUT, false, "ocr_orientation_review_required", id.value,
                        ))
                    }
                } else if (!confirmOrientation && old != null &&
                    canceledOrientationRequiresReview(old.job.state, old.job.errorCode, oldOrientationRecipe(old), page.recipe)
                ) {
                    // Pre-v10 terminals have no marker. Keep the same review stop until the user rotates the page or
                    // explicitly confirms it; otherwise an ordinary rerun would recognize a page known to be unresolved.
                    throw RepositoryFailure(OperationError(
                        OperationErrorCode.INVALID_INPUT, false, "ocr_orientation_review_required", id.value,
                    ))
                }
                val sourceId = page.sourceId.value
                if (catalog.sourceReadIsBounded(sourceId) != true || catalog.recipeReadIsBounded(id.value, page.recipeRevision) != true) {
                    invalid(id)
                }
                val source = catalog.source(sourceId) ?: invalid(id)
                val recipe = catalog.recipe(id.value, page.recipeRevision) ?: invalid(id)
                if (sourceBinding != SourceBinding(source.pixelSha256, PixelSize(source.width, source.height), source.conversionFingerprint) ||
                    !recipe.canonicalRecipe.contentEquals(bytes) || recipe.recipeSchemaVersion != page.recipe.schemaVersion ||
                    source.refCount != catalog.countSourceReferences(sourceId)
                ) invalid(id)

                val predecessorPinned = if (observed != null) {
                    if (!rerun || old == null || old.job.jobId != observed.job.value ||
                        old.intent != observed.intent || !current.isSavedInputInTransaction(old.intent)
                    ) refuse(OperationErrorCode.REVISION_CONFLICT, "ocr_rerun_observation_changed", id)
                    val pinned = work.hasAnyJobPin(old.job.jobId)
                    if (!RoomOcrAttempts.hasConsistentStoredState(old.job) ||
                        (pinned && !work.hasExactJobPin(old.job.jobId, sourceId)) ||
                        (!pinned && old.job.state in setOf("PENDING", "ADMITTED", "RUNNING"))
                    ) invalid(id)
                    pinned
                } else false
                if (old != null && !rerun &&
                    old.intent.documentId == base.documentId && old.intent.sourceId == base.sourceId &&
                    old.intent.input == base.input && old.intent.recipeSha256 == base.recipeSha256
                ) {
                    // Default preference changes do not relabel or restart an existing input.
                    if (old.job.state in setOf("PENDING", "ADMITTED", "RUNNING") && !work.hasExactJobPin(old.job.jobId, sourceId)) {
                        invalid(id)
                    }
                    active.ensureActive()
                    return@transaction JobId(old.job.jobId)
                }
                val generation = old?.intent?.generation?.let {
                    if (it == Long.MAX_VALUE) refuse(OperationErrorCode.RESOURCE_LIMIT, "ocr_generation_limit", id)
                    it + 1
                } ?: 1L
                val intent = base.copy(generation = generation)
                val payload = intent.encode()
                val job = JobId(UUID.randomUUID().toString())
                val now = auditClock()
                val inserted = JobRow(job.value, OcrJobInput.KIND, intent.key, intent.digest, null, null, payload,
                    "PENDING", 0, null, null, 0, null, null, now, now)
                work.insertJob(inserted)
                if (catalog.insertReference(SourceReferenceRow("JOB", job.value, sourceId, now)) == -1L ||
                    !work.hasExactJobPin(job.value, sourceId)
                ) invalid(id)
                val newCount = catalog.countSourceReferences(sourceId)
                if (newCount <= source.refCount || newCount - source.refCount != 1L ||
                    catalog.setSourceRefCount(sourceId, newCount) != 1
                ) invalid(id)
                active.ensureActive()
                if (old == null) {
                    work.insertPointer(OcrPageWorkRow(id.value, job.value, generation, intent.digest, payload.size, null, null))
                } else if (work.replaceCurrent(id.value, old.job.jobId, old.intent.generation, old.job.canonicalInputSha256,
                        old.job.input.size, job.value, generation, intent.digest, payload.size) != 1
                ) refuse(OperationErrorCode.REVISION_CONFLICT, "ocr_job_no_longer_current", id)
                val written = current.readInTransaction(id) ?: invalid(id)
                if (written.job.jobId != job.value || written.intent != intent || written.job.state != "PENDING" ||
                    written.resultJobId != old?.resultJobId || written.projectionVersion != old?.projectionVersion ||
                    !work.hasExactJobPin(job.value, sourceId) || !work.sourcePinCountMatches(sourceId, newCount)
                ) invalid(id)
                if (observed != null) {
                    val pinned = work.hasAnyJobPin(observed.job.value)
                    if (!ocrRerunReadbackMatches(inserted, written.job, predecessorPinned, pinned) ||
                        (pinned && !work.hasExactJobPin(observed.job.value, sourceId))
                    ) invalid(id)
                }
                active.ensureActive()
                job
            }
            active.ensureActive()
            result
        } catch (canceled: CancellationException) { throw canceled }
        catch (failure: RepositoryFailure) { throw failure }
        catch (_: IllegalArgumentException) { invalid(id) }
        catch (_: Exception) { refuse(OperationErrorCode.STORAGE_FAILED, "ocr_queue_write_failed", id, retryable = true) }
    }

    /**
     * Store a terminal refusal for a saved page without creating an attempt or reading pixels. The current pointer is
     * replaced with a canceled generation, so later backfill scans see terminal work and do not enqueue the page as an
     * ordinary OCR input. A deliberate rerun or a recipe edit can still create a fresh generation.
     *
     * No source pin is created: a canceled job owns no producer output. The ordinary terminal-job cleanup path therefore
     * has nothing to release, and album deletion treats this explicit refusal as settled rather than unknown work.
     */
    suspend fun refuse(page: EditablePage, configuration: OcrConfiguration, error: OcrError): Boolean = withContext(dispatcher) {
        val active = coroutineContext
        val id = page.pageId
        try {
            active.ensureActive()
            if (configuration.languagePacks == null || RecipeCodec.hash(page.recipe) != page.recipeHash) return@withContext false
            val bytes = RecipeCodec.encode(page.recipe)
            val sourceBinding = page.recipe.geometry.source
            val base = OcrJobInput(page.documentId, OcrInput(id.value, page.recipeRevision, sourceBinding.sourcePixelHash),
                page.sourceId, page.recipeHash, 1, configuration)
            metadata.transaction {
                active.ensureActive()
                if (!current.isSavedInputInTransaction(base)) return@transaction false
                val sourceId = page.sourceId.value
                if (catalog.sourceReadIsBounded(sourceId) != true || catalog.recipeReadIsBounded(id.value, page.recipeRevision) != true) {
                    return@transaction false
                }
                val source = catalog.source(sourceId) ?: return@transaction false
                val recipe = catalog.recipe(id.value, page.recipeRevision) ?: return@transaction false
                if (sourceBinding != SourceBinding(source.pixelSha256, PixelSize(source.width, source.height), source.conversionFingerprint) ||
                    !recipe.canonicalRecipe.contentEquals(bytes) || recipe.recipeSchemaVersion != page.recipe.schemaVersion ||
                    source.refCount != catalog.countSourceReferences(sourceId)
                ) return@transaction false

                val old = current.readStoredInTransaction(id)
                // An active producer may still publish an old generation. Do not overwrite it behind its lease.
                if (old != null && old.job.state in setOf("PENDING", "ADMITTED", "RUNNING")) return@transaction false
                if (old != null && old.job.state == "CANCELED" && old.job.errorCode == error.name &&
                    old.intent.input == base.input && old.intent.sourceId == base.sourceId &&
                    old.intent.recipeSha256 == base.recipeSha256
                ) return@transaction true

                val generation = old?.intent?.generation?.let {
                    if (it == Long.MAX_VALUE) return@transaction false
                    it + 1
                } ?: 1L
                val intent = base.copy(generation = generation)
                val payload = intent.encode()
                val job = JobId(UUID.randomUUID().toString())
                val now = auditClock()
                val inserted = JobRow(job.value, OcrJobInput.KIND, intent.key, intent.digest, null, null, payload,
                    "CANCELED", 0, null, null, 0, null, error.name, now, now)
                work.insertJob(inserted)
                if (old == null) {
                    work.insertPointer(OcrPageWorkRow(id.value, job.value, generation, intent.digest, payload.size, null, null))
                } else if (work.replaceCurrent(id.value, old.job.jobId, old.intent.generation, old.job.canonicalInputSha256,
                        old.job.input.size, job.value, generation, intent.digest, payload.size) != 1
                ) return@transaction false

                val written = current.readInTransaction(id) ?: return@transaction false
                written.job.jobId == job.value && written.intent == intent && written.job.state == "CANCELED" &&
                    written.job.errorCode == error.name && written.job.attempt == 0L &&
                    written.job.leaseOwner == null && written.job.leaseUntil == null && written.job.leaseGeneration == 0L &&
                    written.resultJobId == old?.resultJobId && written.projectionVersion == old?.projectionVersion
            }
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (failure: RepositoryFailure) {
            throw failure
        } catch (_: Exception) {
            false
        }
    }

    /** Decode the exact recipe that produced a legacy cancellation. A missing or invalid history is conservative. */
    private fun oldOrientationRecipe(current: RoomOcrCurrentWork.Current): Recipe? =
        try {
            catalog.recipe(current.intent.input.pageId, current.intent.input.recipeRevision)?.let {
                RecipeCodec.decode(it.canonicalRecipe)
            }
        } catch (_: IllegalArgumentException) { null }

    private fun invalid(page: PageId): Nothing = refuse(OperationErrorCode.INTEGRITY_FAILED, "ocr_queue_binding_invalid", page)

    private fun refuse(code: OperationErrorCode, key: String, page: PageId, retryable: Boolean = false): Nothing =
        throw RepositoryFailure(OperationError(code, retryable, key, page.value))
}
