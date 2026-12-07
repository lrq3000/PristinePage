package app.pristinepage.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

/** Ordinary catalog ports shared by the two Room schema owners. The private ledger has no port here. */
abstract class CatalogRoomDatabase : RoomDatabase() {
    abstract fun catalog(): CatalogDao
    abstract fun atelierDrafts(): AtelierDraftDao
    abstract fun importSessions(): ImportSessionDao
    abstract fun jobLeases(): JobLeaseDao
    abstract fun ingestPreparation(): IngestPreparationDao
    abstract fun ingestCompletion(): IngestCompletionDao
    abstract fun ingestPhases(): IngestPhaseDao
    abstract fun ingestRecovery(): IngestRecoveryDao
    abstract fun referenceAudit(): ReferenceAuditDao
    abstract fun exportSnapshots(): ExportSnapshotDao
    internal abstract fun ocrResults(): OcrResultDao
    internal abstract fun ocrPageWork(): OcrPageWorkDao
    internal abstract fun ocrTextPublication(): OcrTextPublicationDao
    internal abstract fun libraryScanNames(): LibraryScanNameDao
}

/** Default's private working database. Migration authority is installed only by the Default builder. */
@Database(entities = [
    DocumentRow::class, SourceBlobRow::class, SourceRow::class, PageRow::class, RecipeRevisionRow::class, ImportSessionRow::class,
    UndoEntryRow::class, ConfirmationRow::class, MaskRow::class, RecipeMaskRow::class, SourceReferenceRow::class, MaskReferenceRow::class,
    AssetPinRow::class, RenderReferenceRow::class, ExportSnapshotRow::class, ExportPageRow::class, JobRow::class, RenderedPageRow::class,
    ExportArtifactRow::class, FileTransactionRow::class, PublicationRow::class, ShareLeaseRow::class, AtelierDraftRow::class,
    OcrResultRow::class, OcrResultFtsRow::class, OcrPageWorkRow::class, SourceCaptureDayRow::class, OcrTextPublicationRow::class,
    LibraryScanNameRow::class, IngestStageReclaimRow::class, PageOrientationReviewRow::class,
], version = PRIVATE_CATALOG_SCHEMA, exportSchema = true)
abstract class PristineDatabase : CatalogRoomDatabase() {
    internal abstract fun ingestStageReclaims(): IngestStageReclaimDao
    internal abstract fun pageOrientationReviews(): PageOrientationReviewDao
}

internal const val PRIVATE_CATALOG_SCHEMA = 10

/** Pinned to the original fresh-v8 shape and identity. Closed portable and mutable Selected v8 have separate row policies. */
@Database(entities = [
    DocumentRow::class, SourceBlobRow::class, SourceRow::class, PageRow::class, RecipeRevisionRow::class, ImportSessionRow::class,
    UndoEntryRow::class, ConfirmationRow::class, MaskRow::class, RecipeMaskRow::class, SourceReferenceRow::class, MaskReferenceRow::class,
    AssetPinRow::class, RenderReferenceRow::class, ExportSnapshotRow::class, ExportPageRow::class, JobRow::class, RenderedPageRow::class,
    ExportArtifactRow::class, FileTransactionRow::class, PublicationRow::class, ShareLeaseRow::class, AtelierDraftRow::class,
    OcrResultRow::class, OcrResultFtsRow::class, OcrPageWorkRow::class, SourceCaptureDayRow::class, OcrTextPublicationRow::class,
    LibraryScanNameRow::class,
], version = PORTABLE_CATALOG_SCHEMA, exportSchema = false)
internal abstract class PortableV8Database : CatalogRoomDatabase()

internal const val PORTABLE_CATALOG_SCHEMA = 8
internal const val PORTABLE_V8_ROOM_IDENTITY = "651bb494aea4ddf4c27c21a98d1289fb"

internal fun privateCatalogMigrations() = arrayOf(
    AtelierDraftMigration, OcrIndexMigration, OcrWorkMigration, SourceCaptureDayMigration,
    OcrTextPublicationMigration, OcrTextPublicationRetryMigration, LibraryScanNameMigration, IngestStageReclaimMigration,
    PageOrientationReviewMigration,
)
