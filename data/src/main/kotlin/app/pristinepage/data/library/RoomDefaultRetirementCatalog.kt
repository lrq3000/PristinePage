package app.pristinepage.data.library

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.util.FtsTableInfo
import androidx.room.util.TableInfo
import app.pristinepage.data.db.CatalogRoomDatabase
import app.pristinepage.data.db.PORTABLE_CATALOG_SCHEMA
import app.pristinepage.data.db.PRIVATE_CATALOG_SCHEMA
import app.pristinepage.data.db.PortableV8Database
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.db.RetainingRoomOpenHelper
import java.io.File
import java.io.IOException

/** The owner must supply its authenticated disposable clone, never the authoritative Default or portable Move catalog. */
internal class RoomDefaultRetirementCatalog(private val app: Context) {
    suspend fun <T> useClone(file: File, load: suspend (CatalogRoomDatabase) -> T): T {
        val (version, identity) = readClosedCatalog(file, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES) { sql ->
            sql.version to sql.rawQuery(RoomLibraryCatalogReader.ROOM_IDENTITY, null).use(::readIdentity)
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
            val clone = Room.databaseBuilder(context, schema, file.name)
                .openHelperFactory(RetainingRoomOpenHelper(create = false))
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
            AutoCloseable { clone.close() }.use {
                val actual = clone.openHelper.writableDatabase
                if (actual.path != file.path || actual.version != version) invalidSchema()
                val expectedEntries = model.query(RoomLibraryCatalogReader.SCHEMA_QUERY).use(::readSchema)
                val actualEntries = actual.query(RoomLibraryCatalogReader.SCHEMA_QUERY).use(::readSchema)
                // Private tables created by earlier migrations can differ in raw SQL. Compare their Room structure; require the same schema objects and trigger definitions.
                fun objects(entries: List<List<String?>>) = entries.map {
                    if (it[0] == "trigger" || it[0] == "view") it else it.take(3)
                }
                if (objects(actualEntries) != objects(expectedEntries)) invalidSchema()
                for (entry in expectedEntries.filter { it[0] == "table" }) {
                    val name = checkNotNull(entry[1])
                    val equal = if (entry[3]?.startsWith("CREATE VIRTUAL TABLE", ignoreCase = true) == true) {
                        FtsTableInfo.read(model, name) == FtsTableInfo.read(actual, name)
                    } else {
                        TableInfo.read(model, name) == TableInfo.read(actual, name)
                    }
                    if (!equal) invalidSchema()
                    // Room's TableInfo compares index keys and uniqueness, but does not distinguish a substituted partial index.
                    actual.query("PRAGMA index_list(`$name`)").use { indexes ->
                        while (indexes.moveToNext()) if (indexes.getInt(4) != 0) invalidSchema()
                    }
                }
                return load(clone)
            }
        }
    }

    private fun invalidSchema(): Nothing = throw IOException("The closed Default catalog schema differs")
}
