package app.pristinepage.data.library

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.data.db.CatalogRoomDatabase
import app.pristinepage.data.db.PORTABLE_CATALOG_SCHEMA
import app.pristinepage.data.db.PRIVATE_CATALOG_SCHEMA
import app.pristinepage.data.db.PortableV8Database
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.db.RetainingRoomOpenHelper
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.SCHEMA_BOUNDS
import java.io.File
import java.io.IOException

/** The owner must supply its authenticated disposable clone, never the authoritative Default or portable Move catalog. */
internal class RoomDefaultRetirementCatalog(private val app: Context) {
    suspend fun <T> useClone(file: File, load: suspend (CatalogRoomDatabase) -> T): T {
        StandaloneCatalogHeader.requirePrivateClone(file.toPath(), RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
        // SQLite can create WAL sidecars even on a read-only open and leave them behind when it closes. Use the disposable clone's write access to close its journal before validation can refuse.
        val (version, identity, entries) = openCatalogWithoutRepair(file, SQLiteDatabase.OPEN_READWRITE) { sql ->
            sql.rawQuery("PRAGMA journal_mode=DELETE", null).use {
                if (!it.moveToFirst() || it.getString(0) != "delete") throw IOException("The closed Default catalog clone could not leave WAL mode")
            }
            Triple(sql.version, sql.rawQuery(RoomLibraryCatalogReader.ROOM_IDENTITY, null).use(::readIdentity),
                sql.rawQuery(PRIVATE_SCHEMA_QUERY, null).use { readSchema(it, PRIVATE_SCHEMA_MAX) })
        }
        val schema = when (version) {
            PRIVATE_CATALOG_SCHEMA -> PristineDatabase::class.java
            PORTABLE_CATALOG_SCHEMA -> PortableV8Database::class.java // Same physical schema, with private v8 rows and no portable row policy.
            else -> throw IOException("Unsupported private Default catalog schema")
        }
        val context = object : ContextWrapper(app) {
            override fun getDatabasePath(name: String): File {
                check(name == file.name)
                return file
            }
        }
        val fresh = Room.inMemoryDatabaseBuilder(app, schema).build()
        AutoCloseable { fresh.close() }.use {
            val model = fresh.openHelper.readableDatabase
            if (model.query(RoomLibraryCatalogReader.ROOM_IDENTITY).use(::readIdentity) != identity) invalidSchema()
            val expected = model.query(PRIVATE_SCHEMA_QUERY).use { readSchema(it, PRIVATE_SCHEMA_MAX) }
            if (entries.size != expected.size || entries.indices.any { !matchesPrivateSchemaEntry(entries[it], expected[it]) }) {
                invalidSchema()
            }
            val clone = Room.databaseBuilder(context, schema, file.name)
                .openHelperFactory(RetainingRoomOpenHelper(create = false))
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
            AutoCloseable { clone.close() }.use {
                val actual = clone.openHelper.writableDatabase
                if (actual.path != file.path || actual.version != version) invalidSchema()
                return load(clone)
            }
        }
    }

    private fun invalidSchema(): Nothing = throw IOException("The closed Default catalog schema differs")

    private companion object {
        // v9 has 132 schema entries plus optional Android locale metadata. Fetch one overflow sentinel, including metadata.
        const val PRIVATE_SCHEMA_MAX = 160
        const val PRIVATE_SCHEMA_QUERY = "SELECT $SCHEMA_BOUNDS, CASE WHEN $SCHEMA_BOUNDS THEN type END, CASE WHEN $SCHEMA_BOUNDS THEN name END, CASE WHEN $SCHEMA_BOUNDS THEN tbl_name END, CASE WHEN $SCHEMA_BOUNDS THEN sql END FROM sqlite_master ORDER BY type,name LIMIT 161"
    }
}

/** Older explicit migrations omit a space before FK-list punctuation on these six tables. Accept only that known alternate from the trusted fresh SQL. */
internal fun matchesPrivateSchemaEntry(stored: List<String?>, fresh: List<String?>): Boolean =
    stored == fresh || (fresh[0] == "table" && fresh[1] in legacyPrivateTableSql &&
        stored.take(3) == fresh.take(3) && stored[3] == fresh[3]?.replace(" ,", ",")?.replace(" )", ")"))

private val legacyPrivateTableSql = setOf("AtelierDraft", "OcrPageWork", "OcrResult", "OcrTextPublication", "SourceCaptureDay", "PageOrientationReview")

/** Retirement admits only a singleton ingest in this authenticated root. Any row either occupies that ingest or has unresolved attribution; neither may outlive retirement. */
internal fun requireClearDefaultRetirementLedger(database: SupportSQLiteDatabase) {
    if (database.version == PORTABLE_CATALOG_SCHEMA) return
    check(database.version == PRIVATE_CATALOG_SCHEMA)
    database.query("SELECT 1 FROM IngestStageReclaim LIMIT 1").use {
        if (it.moveToFirst()) throw IOException("The old Default catalog contains unresolved ingest stage reclaim evidence")
    }
}
