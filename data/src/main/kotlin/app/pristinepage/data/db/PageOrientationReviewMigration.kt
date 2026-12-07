package app.pristinepage.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v10 adds the durable page-level orientation review marker. It starts empty: historical pages were not marked by the
 * previous best-effort OCR refusal, and inventing a marker for them would misstate their review state.
 */
internal object PageOrientationReviewMigration : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS `PageOrientationReview` (`pageId` TEXT NOT NULL, `reason` TEXT NOT NULL, `recipeRevision` INTEGER NOT NULL, `recipeSha256` TEXT NOT NULL, `orientationSignature` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`pageId`), FOREIGN KEY(`pageId`) REFERENCES `Page`(`pageId`) ON UPDATE NO ACTION ON DELETE CASCADE )""")
    }
}
