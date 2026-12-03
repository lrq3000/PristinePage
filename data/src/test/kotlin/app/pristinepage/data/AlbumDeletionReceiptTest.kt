package app.pristinepage.data

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.data.db.AlbumDeletionFact
import app.pristinepage.data.db.AlbumDeletionQueries
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumDeletionReceiptTest {
    @Test fun eitherIntactOwnerSpellingRetainsTheCommittedTextExport() {
        for (owner in owners) {
            assertEquals(
                listOf(journal(owner, "JOURNAL"), AlbumDeletionFact("TEXT_EXPORT", transaction, "COMMITTED", null)),
                facts(owner, payload("21")),
            )
        }
    }

    @Test fun modernOwnerWithUndecodableCountIsUnresolved() = assertUnresolved(modernOwner, payload("2x"))

    @Test fun modernOwnerWithContradictoryCountIsUnresolved() = assertUnresolved(modernOwner, payload("20"))

    @Test fun legacyOwnerWithUndecodableCountIsUnresolved() = assertUnresolved(artifact, payload("2x"))

    @Test fun legacyOwnerWithContradictoryCountIsUnresolved() = assertUnresolved(artifact, payload("20"))

    @Test fun canonicalReceiptsWithContradictoryDigestsAreUnresolved() {
        for (owner in owners) assertUnresolved(owner, payload("21", "a".repeat(64)))
    }

    @Test fun missingBoundedReceiptProofKeepsAnAttributedJournalUnresolved() {
        for (owner in owners) assertUnresolved(owner, null)
    }

    private fun assertUnresolved(owner: String, payload: ByteArray?) {
        assertEquals(
            listOf(AlbumDeletionFact("TEXT_EXPORT", transaction, "UNVERIFIED", null), journal(owner, "UNKNOWN_JOURNAL")),
            facts(owner, payload),
        )
    }

    private fun facts(owner: String, payload: ByteArray?): List<AlbumDeletionFact> {
        // The SQLite tests exercise this projection on the Room v8 DDL; the cursor double supplies those rows to the real Kotlin reader.
        val rows = listOf(
            listOf("TEXT_EXPORT", transaction, "COMMITTED", null, payload, owner, 1L, digest, 21L),
            listOf("JOURNAL", transaction, journal(owner, "JOURNAL").binding, "COMMITTED", null, null, null, null, null),
        )
        var index = -1
        val cursor = proxy<Cursor> { name, args ->
            when (name) {
                "moveToNext" -> ++index < rows.size
                "isNull" -> rows[index][args.single() as Int] == null
                "getString", "getBlob", "getLong" -> rows[index][args.single() as Int]
                "close" -> null
                else -> error("Unexpected cursor method: $name")
            }
        }
        val db = proxy<SupportSQLiteDatabase> { name, _ ->
            check(name == "query")
            cursor
        }
        return AlbumDeletionQueries(db).facts(album)
    }

    private fun journal(owner: String, kind: String) =
        AlbumDeletionFact(kind, transaction, "$owner/OCR_TEXT/COMMITTED/1/7", "COMMITTED")

    private fun payload(count: String, resultDigest: String = digest) =
        listOf("pristinepage-ocr-text-export-v1", transaction, artifact, producer, "f".repeat(64), resultDigest, count)
            .joinToString("\u0000").encodeToByteArray()

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T =
        T::class.java.cast(Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        })!!

    private companion object {
        const val album = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
        const val transaction = "aaaaaaaa-aaaa-4aaa-8aaa-000000000002"
        const val artifact = "aaaaaaaa-aaaa-4aaa-8aaa-000000000003"
        const val producer = "aaaaaaaa-aaaa-4aaa-8aaa-000000000004"
        val digest = "e".repeat(64)
        const val modernOwner = "ocr:$producer/$artifact"
        val owners = listOf(artifact, modernOwner)
    }
}
