"""Exercise the actual private migration and CAS SQL against exported Room schemas."""

from contextlib import closing
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import tempfile
from threading import Barrier
import unittest

from test_ocr_index import DB, SCHEMAS, SEED, INSERT_TEXT, PAGE, DOC, SOURCE, BLOB, create_tables, sync_triggers


ROLE = "COMMITTED_INGEST_ORIGINAL_PART"


def migration():
    source = DB / "IngestStageReclaimMigration.kt"
    if not source.is_file():
        raise AssertionError("Private 8 → 9 migration is missing")
    return re.findall(r'db\.execSQL\("""(.*?)"""\)', source.read_text(encoding="utf-8"), re.S)


def schema(version):
    return json.loads((SCHEMAS / f"{version}.json").read_text(encoding="utf-8"))["database"]


def initialize(db, version):
    for sql in create_tables(version) + (sync_triggers() if version >= 3 else []) + schema(version)["setupQueries"]:
        db.execute(sql)
    db.execute(f"PRAGMA user_version={version}")


def migrate(db):
    with db:
        db.execute("BEGIN")
        for sql in migration():
            db.execute(sql)
        db.execute(schema(9)["setupQueries"][-1])
        db.execute("PRAGMA user_version=9")


def entries(db):
    return db.execute("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name").fetchall()


def preserved_rows(db):
    return {
        name: sorted(db.execute(f'SELECT * FROM "{name}"').fetchall(), key=repr)
        for kind, name, _, _ in entries(db)
        if kind == "table" and name not in ("room_master_table", "IngestStageReclaim")
    }


def ledger_sql(name):
    source = DB / "RoomIngestStageReclaim.kt"
    if not source.is_file():
        raise AssertionError("Private reclaim CAS SQL is missing")
    sql = source.read_text(encoding="utf-8")
    def resolve(key):
        multi, single, integer = re.search(rf'const val {key} = (?:"""(.*?)"""|"([^"\n]*)"|(\d+))', sql, re.S).groups()
        body = multi or single or integer
        return re.sub(r'\$([A-Z_]+)', lambda match: resolve(match[1]), body)
    return resolve(name)


def ingest(db, tx, owner, attempt, state, payload):
    db.execute("""INSERT INTO FileTransaction(transactionId, kind, ownerId, attempt, state, payload, updatedAt)
                  VALUES (?, 'INGEST', ?, ?, ?, ?, 40)""", (tx, owner, attempt, state, payload))


def seed(db):
    db.executescript(SEED + INSERT_TEXT)
    db.execute("INSERT INTO Document VALUES ('deleted','Deleted',7,'TOMBSTONED',1,20,20)")
    db.execute("INSERT INTO Confirmation VALUES ('confirmation','deleted',7,'DELETE_DOCUMENT',0,40,20)")
    db.execute("INSERT INTO AtelierDraft (draftId,stagingDocumentId,state,generation,step,createdAt) VALUES ('draft','deleted','EDITING',2,1,1)")
    for version in (1, 2, 3):
        tx, item = f"transaction-{version}", f"item-{version}"
        ingest(db, tx, item, 1, "COMMITTED", bytes((version, 0, 255)))
        db.execute("""INSERT INTO ImportSession (sessionId,kind,documentId,plannedPageId,state,expectedMembershipToken,
                      transactionId,createdAt,expiresAt) VALUES (?,'ITEM',?,?,'COMMITTED',?,?,1,100)""",
                   (item, DOC, f"page-{version}", "test-membership", tx))
    ingest(db, "pending", "pending-item", 1, "SEALED", b"\x04\x00\xff")
    db.execute("INSERT INTO SourceReference VALUES ('PAGE',?,?,1)", (PAGE, SOURCE))
    db.execute("INSERT INTO SourceCaptureDay VALUES (?, ?, NULL)", (BLOB, "a" * 64))
    db.execute("INSERT INTO LibraryScanName VALUES (?,?,'Retained.png','retained.png')", (PAGE, DOC))
    for snapshot, state in (("ready", "PRIVATE_READY"), ("frozen", "FROZEN")):
        db.execute("""INSERT INTO ExportSnapshot VALUES (?, ?, 1, ?, X'0001FF', ?, 1, 200)""",
                   (snapshot, DOC, "a" * 64, state))
        db.execute("""INSERT INTO Job VALUES (?, 'EXPORT_ASSEMBLY', ?, ?, ?, NULL, X'0002FF', ?, 1, NULL, NULL, 1, X'0003FF', NULL, 1, 3)""",
                   (f"{snapshot}-job", f"{snapshot}-key", "b" * 64, snapshot, "SUCCEEDED" if snapshot == "ready" else "PENDING"))
        db.execute("INSERT INTO AssetPin VALUES ('JOB', ?, ?, 'fixture', X'0004FF')", (f"{snapshot}-job", "c" * 64))
    db.execute("""INSERT INTO ExportArtifact VALUES ('artifact','ready',0,'application/pdf','exports/frozen.pdf',
                  ?, 3, 1, 'VERIFIED','READY',4)""", ("d" * 64,))
    db.execute("INSERT INTO ShareLease VALUES ('share','artifact','share.pdf','ACTIVE',1,200,X'0005FF')")


def structure(db):
    """Compare what Room validates; a historical CREATE INDEX may use different whitespace or quote style."""
    tables = [name for kind, name, _, _ in entries(db) if kind == "table"]
    def pragma(operation, name):
        return db.execute(f'PRAGMA {operation}("{name}")').fetchall()
    return {
        table: (pragma("table_info", table), pragma("foreign_key_list", table),
                sorted((name, unique, origin, partial, pragma("index_xinfo", name))
                       for _, name, unique, origin, partial in pragma("index_list", table)))
        for table in tables
    }


class IngestStageReclaimSqlTest(unittest.TestCase):
    def test_reserve_never_grows_the_ledger_past_readable_capacity(self):
        insert = ledger_sql("INSERT_INTENT")

        def id_(number):
            return f"aaaaaaaa-aaaa-4aaa-8aaa-{number:012d}"

        def slot(number):
            return (id_(number), 1, id_(1), 1, "a" * 64, id_(2000 + number), 1, id_(4000 + number), DOC, ROLE,
                    b"binding", "b" * 64, 10)

        def reserve(db, row):
            return db.execute(insert, (*row, row[5], row[7], row[6])).rowcount

        def seed(db, row):
            db.execute("INSERT INTO IngestStageReclaim VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                       (*row[:12], "INTENT", 1, row[12], None, None, None))

        with closing(sqlite3.connect(":memory:")) as db:
            db.execute("PRAGMA foreign_keys=ON")
            initialize(db, 9)
            for number in range(1, 1027):
                row = slot(number)
                ingest(db, row[5], row[7], row[6], "COMMITTED", b"\x00\xff")
                if number < 1024:
                    seed(db, row)
            self.assertEqual((1023,), db.execute("SELECT COUNT(*) FROM IngestStageReclaim").fetchone())
            last = slot(1024)
            self.assertEqual(1, reserve(db, last))
            self.assertEqual(0, reserve(db, slot(1025)))
            self.assertEqual((1024,), db.execute("SELECT COUNT(*) FROM IngestStageReclaim").fetchone())

            self.assertEqual((1024,), db.execute(ledger_sql("KEY_COVERAGE")).fetchone())
            keys = {"transaction": last[5], "item": last[7], "attempt": last[6], "id": last[0]}
            selected = "SELECT state,generation FROM IngestStageReclaim WHERE " + ledger_sql("KEY_LOOKUP")
            self.assertEqual([("INTENT", 1)], db.execute(selected, keys).fetchall())
            self.assertEqual(1, db.execute(ledger_sql("AUTHORIZE_MOVE"), (11, b"witness", *last)).rowcount)
            self.assertEqual([("MOVED", 2)], db.execute(selected, keys).fetchall())
            self.assertEqual(1, db.execute(ledger_sql("ACKNOWLEDGE"), (12, *last, 11, b"witness")).rowcount)
            self.assertEqual([("COMMITTED", 3)], db.execute(selected, keys).fetchall())

            seed(db, slot(1025))
            self.assertEqual((1025,), db.execute(ledger_sql("KEY_COVERAGE")).fetchone())
            self.assertEqual(0, reserve(db, slot(1026)))
            self.assertEqual((1025,), db.execute("SELECT COUNT(*) FROM IngestStageReclaim").fetchone())

    def test_private_schema_query_includes_every_fts_trigger_and_detects_a_changed_tail(self):
        source = DB.parent / "library/RoomDefaultRetirementCatalog.kt"
        reader = DB.parent / "library/RoomLibraryCatalogReader.kt"
        values = dict(re.findall(r'const val (\w+) = "([^"\n]*)"', reader.read_text(encoding="utf-8")))
        private_values = dict(re.findall(r'const val (\w+) = "([^"\n]*)"', source.read_text(encoding="utf-8")))
        query = private_values.get("PRIVATE_SCHEMA_QUERY", values["SCHEMA_QUERY"]).replace(
            "$SCHEMA_BOUNDS", values["SCHEMA_BOUNDS"])
        with closing(sqlite3.connect(":memory:")) as db:
            initialize(db, 9)
            db.execute("CREATE TABLE android_metadata (locale TEXT)")
            expected = db.execute(query).fetchall()
            self.assertEqual(len(entries(db)), len(expected))
            names = [name for kind, name, _, _ in entries(db) if kind == "trigger"]
            self.assertEqual(4, len(names))
            self.assertEqual(names, [row[2] for row in expected if row[1] == "trigger"])
            name = names[-1]
            db.execute(f"DROP TRIGGER `{name}`")
            self.assertNotEqual(expected, db.execute(query).fetchall())
            db.execute(f"CREATE TRIGGER `{name}` AFTER INSERT ON OcrResult BEGIN SELECT 1; END")
            self.assertNotEqual(expected, db.execute(query).fetchall())
            for number in range(32):
                db.execute(f"CREATE TRIGGER extra_{number} AFTER INSERT ON Document BEGIN SELECT 1; END")
            self.assertGreater(len(entries(db)), 161)
            self.assertEqual(161, len(db.execute(query).fetchall()))

    def test_insert_antijoin_refuses_a_competing_item_attempt_stored_as_blob(self):
        def id_(n):
            return f"aaaaaaaa-aaaa-4aaa-8aaa-{n:012d}"
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute("PRAGMA foreign_keys=ON")
            initialize(db, 9)
            ingest(db, id_(1), id_(3), 1, "COMMITTED", b"\x00\xff")
            ingest(db, id_(2), id_(4), 1, "COMMITTED", b"\x00\xff")
            row = (id_(5), 1, id_(6), 1, "a" * 64, id_(1), 1, id_(3).encode(), id_(7), ROLE,
                   b"binding", "b" * 64, 10)
            insert = "INSERT INTO IngestStageReclaim(reclaimId,formatVersion,libraryId,activation,storeRootKey,ingestTransactionId," \
                     "ingestAttempt,itemId,documentId,stageRole,binding,bindingSha256,reservedAt,state,generation)" \
                     " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'INTENT',1)"
            db.execute(insert, row)
            candidate = (id_(8), *row[1:5], id_(2), 1, id_(3), *row[8:])
            statement = ledger_sql("INSERT_INTENT")
            parameters = (*candidate, id_(2), id_(3), 1)
            self.assertEqual(0, db.execute(statement, parameters).rowcount)
            self.assertEqual((1,), db.execute("SELECT COUNT(*) FROM IngestStageReclaim").fetchone())
            for malformed in (id_(3).upper(), id_(3) + "\x00", "bad-item"):
                with self.subTest(malformed=malformed):
                    db.execute("UPDATE IngestStageReclaim SET itemId=?", (malformed,))
                    self.assertEqual(0, db.execute(statement, parameters).rowcount)
            db.execute("UPDATE IngestStageReclaim SET itemId=?", (id_(4),))
            self.assertEqual(1, db.execute(statement, parameters).rowcount)

    def test_every_populated_supported_upgrade_chain_reaches_the_private_v9_structure(self):
        migrations = {}
        for path in DB.glob("*Migration.kt"):
            text = path.read_text(encoding="utf-8")
            for start, end, body in re.findall(r"Migration\((\d+), (\d+)\) \{(.*?)(?:\n\}|$)", text, re.S):
                self.assertEqual(int(start) + 1, int(end))
                migrations[int(start)] = re.findall(r'db\.execSQL\("""(.*?)"""\)', body, re.S)
        self.assertEqual(set(range(1, 9)), migrations.keys())
        with closing(sqlite3.connect(":memory:")) as fresh:
            initialize(fresh, 9)
            expected = structure(fresh)
            for version in range(1, 9):
                with self.subTest(version=version), closing(sqlite3.connect(":memory:")) as db:
                    db.execute("PRAGMA foreign_keys=ON")
                    initialize(db, version)
                    db.executescript(SEED + (INSERT_TEXT if version >= 3 else ""))
                    db.commit()
                    before = preserved_rows(db)
                    with db:
                        db.execute("BEGIN")
                        for start in range(version, 9):
                            for sql in migrations[start]:
                                db.execute(sql)
                            if start == 2:
                                for trigger in sync_triggers():
                                    db.execute(trigger)
                        db.execute(schema(9)["setupQueries"][-1])
                        db.execute("PRAGMA user_version=9")
                    self.assertEqual(expected, structure(db))
                    after = preserved_rows(db)
                    self.assertEqual(before, {table: after[table] for table in before})
                    self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
                    self.assertEqual([("ok",)], db.execute("PRAGMA integrity_check").fetchall())

    def test_empty_and_populated_v8_match_fresh_v9_and_preserve_rows_and_files_on_two_reopens(self):
        for populated in (False, True):
            with self.subTest(populated=populated), tempfile.TemporaryDirectory(prefix="reclaim-sql-") as directory:
                root = Path(directory)
                path = root / "library.db"
                originals = root / "store"
                originals.mkdir()
                for name in ("sources/original.bin", "staging/original.part", "staging/seal.json", "exports/frozen.pdf"):
                    child = originals / name
                    child.parent.mkdir(exist_ok=True)
                    child.write_bytes(name.encode() + b"\x00\xff")

                def manifest():
                    return {str(p.relative_to(originals)): None if p.is_dir() else hashlib.sha256(p.read_bytes()).digest()
                            for p in originals.rglob("*")}

                before_files = manifest()
                with closing(sqlite3.connect(path)) as db, closing(sqlite3.connect(":memory:")) as fresh:
                    db.execute("PRAGMA foreign_keys=ON")
                    initialize(db, 8)
                    if populated:
                        seed(db)
                    db.commit()
                    before_rows = preserved_rows(db)
                    migrate(db)
                    initialize(fresh, 9)
                    self.assertEqual(entries(fresh), entries(db))
                for _ in range(2):
                    with closing(sqlite3.connect(path)) as reopened:
                        self.assertEqual(9, reopened.execute("PRAGMA user_version").fetchone()[0])
                        self.assertEqual((schema(9)["identityHash"],), reopened.execute(
                            "SELECT identity_hash FROM room_master_table WHERE id=42").fetchone())
                        self.assertEqual(before_rows, preserved_rows(reopened))
                        self.assertEqual([], reopened.execute("SELECT * FROM IngestStageReclaim").fetchall())
                        self.assertEqual([], reopened.execute("PRAGMA foreign_key_check").fetchall())
                        self.assertEqual([("ok",)], reopened.execute("PRAGMA integrity_check").fetchall())
                        self.assertEqual([(PAGE,)] if populated else [], reopened.execute(
                            "SELECT pageId FROM OcrResult WHERE rowid IN (SELECT docid FROM OcrResultFts WHERE OcrResultFts MATCH 'ecole')"
                        ).fetchall())
                    self.assertEqual(before_files, manifest())

    def test_ddl_error_rolls_back_table_and_indexes(self):
        with closing(sqlite3.connect(":memory:")) as db:
            initialize(db, 8)
            # A pre-existing wrong index is a migration failure, never an idempotent success.
            db.execute("CREATE INDEX index_IngestStageReclaim_state_reclaimId ON FileTransaction(state)")
            db.commit()
            before = entries(db)
            with self.assertRaises(sqlite3.OperationalError):
                migrate(db)
            self.assertEqual(before, entries(db))
            self.assertEqual((8,), db.execute("PRAGMA user_version").fetchone())

    def test_spent_keys_survive_activation_changes_and_restrict_the_ingest_receipt(self):
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute("PRAGMA foreign_keys=ON")
            initialize(db, 8)
            db.commit()
            migrate(db)
            ingest(db, "transaction", "item", 1, "COMMITTED", b"\x00\xff")
            ingest(db, "other-transaction", "other-item", 1, "COMMITTED", b"\x00\xff")
            row = ("reclaim", 1, "library", 1, "root", "transaction", 1, "item", DOC, ROLE,
                   b"binding", "a" * 64, "COMMITTED", 3, 10, 11, b"witness", 12)
            insert = "INSERT INTO IngestStageReclaim VALUES (" + ",".join("?" * len(row)) + ")"
            db.execute(insert, row)
            for name, changes in {
                "reclaim ID": {5: "other-transaction", 7: "other-item"},
                "transaction across activation": {0: "other", 3: 2, 7: "other-item"},
                "item attempt across transaction": {0: "other", 5: "other-transaction"},
                "missing journal": {0: "other", 5: "missing", 7: "other-item"},
            }.items():
                with self.subTest(name=name), self.assertRaises(sqlite3.IntegrityError):
                    db.execute(insert, tuple(changes.get(i, value) for i, value in enumerate(row)))
            for statement in ("DELETE FROM FileTransaction", "UPDATE FileTransaction SET transactionId='changed'"):
                with self.assertRaises(sqlite3.IntegrityError):
                    db.execute(statement + " WHERE transactionId='transaction'")
            for where, index in (
                ("ingestTransactionId='transaction'", "ingestTransactionId"),
                (f"itemId='item' AND ingestAttempt=1 AND stageRole='{ROLE}'", "itemId_ingestAttempt_stageRole"),
                ("documentId='doc' AND state='COMMITTED'", "documentId_state"),
                ("state='COMMITTED' AND reclaimId > 'a' ORDER BY reclaimId LIMIT 2", "state_reclaimId"),
            ):
                plan = db.execute("EXPLAIN QUERY PLAN SELECT binding FROM IngestStageReclaim WHERE " + where)
                self.assertIn("index_IngestStageReclaim_" + index, str(plan.fetchall()))

    def test_exact_cas_refuses_wrong_phase_generation_and_binding_even_at_same_digest(self):
        with closing(sqlite3.connect(":memory:")) as db:
            initialize(db, 9)
            ingest(db, "transaction", "item", 1, "COMMITTED", b"\x00\xff")
            scalars = ("reclaim", 1, "library", 1, "a" * 64, "transaction", 1, "item", DOC, ROLE,
                       b"binding", "b" * 64, 10)
            # The INSERT attempts both keys even when the writer already ran an earlier lookup.
            insert = ledger_sql("INSERT_INTENT")
            keys = ("transaction", "item", 1)
            self.assertEqual(1, db.execute(insert, (*scalars, *keys)).rowcount)
            self.assertEqual(0, db.execute(insert, (*scalars, *keys)).rowcount)
            move = ledger_sql("AUTHORIZE_MOVE")
            ack = ledger_sql("ACKNOWLEDGE")
            self.assertEqual(0, db.execute(ack, (12, *scalars, 11, b"witness")).rowcount)
            self.assertEqual(0, db.execute(move, (11, b"witness", *scalars[:10], b"changed", *scalars[11:])).rowcount)
            db.execute("UPDATE IngestStageReclaim SET generation=2")
            self.assertEqual(0, db.execute(move, (11, b"witness", *scalars)).rowcount)
            db.execute("UPDATE IngestStageReclaim SET generation=1")
            self.assertEqual(1, db.execute(move, (11, b"witness", *scalars)).rowcount)
            self.assertEqual(0, db.execute(move, (11, b"witness", *scalars)).rowcount)
            self.assertEqual(0, db.execute(ack, (12, *scalars, 11, b"changed")).rowcount)
            self.assertEqual(1, db.execute(ack, (9, *scalars, 11, b"witness")).rowcount)
            self.assertEqual(0, db.execute(ack, (12, *scalars, 11, b"witness")).rowcount)
            self.assertEqual(("COMMITTED", 3, 10, 11, b"witness", 9), db.execute(
                "SELECT state,generation,reservedAt,movedAt,movedWitness,committedAt FROM IngestStageReclaim"
            ).fetchone())

    def test_storage_class_sizes_and_phase_masks_are_checked_before_materialization(self):
        with closing(sqlite3.connect(":memory:")) as db:
            initialize(db, 9)
            id36 = "a" * 36
            row = (id36, 1, id36, 1, "a" * 64, id36, 1, id36, id36, ROLE,
                   b"binding", "a" * 64, "INTENT", 1, 10, None, None, None)
            db.execute("INSERT INTO IngestStageReclaim VALUES (" + ",".join("?" * len(row)) + ")", row)
            valid = ledger_sql("ROW_SHAPE")
            self.assertEqual((1,), db.execute(f"SELECT {valid} FROM IngestStageReclaim").fetchone())
            for alteration in (
                "binding=CAST(binding AS TEXT)", "binding=zeroblob(16385)", "binding=X''",
                "documentId=documentId||char(0)||'suffix'", "storeRootKey=CAST(storeRootKey AS BLOB)",
                "activation=2.5", "ingestAttempt=2147483648", "state='FUTURE'", "formatVersion=2",
                "generation=2", "movedAt=0", "committedAt=1", "movedWitness=X'00'",
                "state='MOVED',generation=2", "state='COMMITTED',generation=3,movedAt=2,movedWitness=X'01'",
                "state='MOVED',generation=2,movedAt=2,movedWitness=zeroblob(1025)",
            ):
                with self.subTest(alteration=alteration):
                    db.execute("SAVEPOINT corrupt")
                    db.execute("UPDATE IngestStageReclaim SET " + alteration)
                    self.assertEqual((0,), db.execute(f"SELECT {valid} FROM IngestStageReclaim").fetchone())
                    db.execute("ROLLBACK TO corrupt")
                    db.execute("RELEASE corrupt")

    def test_two_connections_contend_for_the_same_item_attempt_and_rollback_preserves_the_winner(self):
        with tempfile.TemporaryDirectory(prefix="reclaim-race-") as directory:
            path = Path(directory) / "library.db"
            with closing(sqlite3.connect(path)) as db:
                initialize(db, 9)
                for transaction in ("a", "b"):
                    ingest(db, transaction, f"owner-{transaction}", 1, "COMMITTED", b"\x00\xff")
                db.commit()
            insert = ledger_sql("INSERT_INTENT")
            barrier = Barrier(2, timeout=5)

            def reserve(transaction):
                binding = (transaction, 1, "library", 1, "a" * 64, transaction, 1, "item", DOC, ROLE,
                           b"binding", "b" * 64, 10)
                with closing(sqlite3.connect(path)) as db, db:
                    db.execute("PRAGMA foreign_keys=ON")
                    barrier.wait()
                    changed = db.execute(insert, (*binding, transaction, "item", 1)).rowcount
                    return binding if changed == 1 else None

            with ThreadPoolExecutor(max_workers=2) as pool:
                winners = [value for value in pool.map(reserve, ("a", "b")) if value is not None]
            self.assertEqual(1, len(winners))
            chosen = winners[0]
            with closing(sqlite3.connect(path)) as db:
                db.execute("BEGIN")
                self.assertEqual(1, db.execute(ledger_sql("AUTHORIZE_MOVE"), (11, b"witness", *chosen)).rowcount)
                db.rollback()
                self.assertEqual([(chosen[0], "INTENT", 1, None)], db.execute(
                    "SELECT reclaimId,state,generation,movedWitness FROM IngestStageReclaim"
                ).fetchall())


if __name__ == "__main__":
    unittest.main()
