package app.pristinepage.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object IngestStageReclaimMigration : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // A pre-existing table or index is a migration failure. Do not silently adopt it or backfill eligibility.
        db.execSQL("""CREATE TABLE `IngestStageReclaim` (`reclaimId` TEXT NOT NULL, `formatVersion` INTEGER NOT NULL, `libraryId` TEXT NOT NULL, `activation` INTEGER NOT NULL, `storeRootKey` TEXT NOT NULL, `ingestTransactionId` TEXT NOT NULL, `ingestAttempt` INTEGER NOT NULL, `itemId` TEXT NOT NULL, `documentId` TEXT NOT NULL, `stageRole` TEXT NOT NULL, `binding` BLOB NOT NULL, `bindingSha256` TEXT NOT NULL, `state` TEXT NOT NULL, `generation` INTEGER NOT NULL, `reservedAt` INTEGER NOT NULL, `movedAt` INTEGER, `movedWitness` BLOB, `committedAt` INTEGER, PRIMARY KEY(`reclaimId`), FOREIGN KEY(`ingestTransactionId`) REFERENCES `FileTransaction`(`transactionId`) ON UPDATE RESTRICT ON DELETE RESTRICT )""")
        db.execSQL("""CREATE UNIQUE INDEX `index_IngestStageReclaim_ingestTransactionId` ON `IngestStageReclaim` (`ingestTransactionId`)""")
        db.execSQL("""CREATE UNIQUE INDEX `index_IngestStageReclaim_itemId_ingestAttempt_stageRole` ON `IngestStageReclaim` (`itemId`, `ingestAttempt`, `stageRole`)""")
        db.execSQL("""CREATE INDEX `index_IngestStageReclaim_documentId_state` ON `IngestStageReclaim` (`documentId`, `state`)""")
        db.execSQL("""CREATE INDEX `index_IngestStageReclaim_state_reclaimId` ON `IngestStageReclaim` (`state`, `reclaimId`)""")
    }
}
