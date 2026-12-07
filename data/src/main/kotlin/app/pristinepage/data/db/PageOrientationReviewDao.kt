package app.pristinepage.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** A page-level durable stop for unresolved orientation. Its existence is authoritative over any OCR job state. */
@Dao
internal abstract class PageOrientationReviewDao {
    @Query("SELECT EXISTS(SELECT 1 FROM PageOrientationReview WHERE pageId=:page)")
    abstract fun exists(page: String): Boolean

    @Query("SELECT * FROM PageOrientationReview WHERE pageId=:page")
    abstract fun read(page: String): PageOrientationReviewRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun insert(row: PageOrientationReviewRow): Long

    @Query("DELETE FROM PageOrientationReview WHERE pageId=:page")
    abstract fun clear(page: String): Int
}
