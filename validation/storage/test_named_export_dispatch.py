"""Exercise the actual named-export DAO transitions on exported Room v8 DDL."""

import json
import re
import sqlite3
import unittest
from pathlib import Path
from uuid import UUID

from test_default_store_inventory import SCHEMA


DAO = Path(__file__).resolve().parents[2] / "data/src/main/kotlin/app/pristinepage/data/db/ExportSnapshotDao.kt"


class NamedExportDispatchTest(unittest.TestCase):
    def setUp(self):
        schema = json.loads(SCHEMA.read_text(encoding="utf-8"))["database"]
        self.assertEqual(8, schema["version"])
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA foreign_keys=ON")
        for entity in schema["entities"]:
            table = entity["tableName"]
            if table == "OcrResultFts":
                continue
            self.db.execute(entity["createSql"].replace("${TABLE_NAME}", table))
            for index in entity.get("indices", []):
                self.db.execute(index["createSql"].replace("${TABLE_NAME}", table))
        self.document, self.snapshot, self.job, self.owner, library = (
            str(UUID(int=index)) for index in range(1, 6)
        )
        self.scope = f"named-album-scope-v1/{library}/1".encode("ascii")
        self.db.execute("INSERT INTO Document VALUES (?, 'Synthetic', 1, 'ACTIVE', 0, 0, NULL)", (self.document,))
        self.db.execute("INSERT INTO ExportSnapshot VALUES (?, ?, 1, ?, ?, 'FROZEN', 1, ?)",
                        (self.snapshot, self.document, "a" * 64, b"settings", 2**63 - 1))
        self.insert_job(self.job, self.scope)

    def insert_job(self, job, scope):
        self.db.execute("""INSERT INTO Job
            (jobId,kind,idempotenceKey,canonicalInputSha256,snapshotId,input,state,attempt,leaseGeneration,checkpoint,createdAt,updatedAt)
            VALUES (?, 'ALBUM_ARTIFACT', ?, ?, ?, ?, 'PENDING', 0, 0, ?, 1, 1)""",
                        (job, f"named-album-out-v1/{job}", "b" * 64,
                         self.snapshot, b"frozen input", scope))

    def query(self, method, **bind):
        if method == "namedWakeRows":
            bind.setdefault("through", 2**63 - 1)
        pattern = r'@Query\("""((?:(?!""").)*)"""\)\s*internal abstract fun ' + method + r'\('
        match = re.search(pattern, DAO.read_text(encoding="utf-8"), re.S)
        self.assertIsNotNone(match, f"Missing production named-export query: {method}")
        return self.db.execute(match.group(1), bind)

    def test_scan_advances_past_invalid_and_other_activation_rows_within_the_same_budget(self):
        self.db.execute("UPDATE Job SET rowid=? WHERE jobId=?", (-(2**63), self.job))
        self.insert_job("malformed", self.scope)
        self.insert_job(str(UUID(int=20)), self.scope[:-1] + b"2")
        self.insert_job(str(UUID(int=21)), self.scope)
        first = self.query("namedWakeRows", scope=self.scope, after=None, limit=2).fetchall()
        self.assertEqual([(-(2**63), self.job), (-(2**63) + 1, None)], first)
        second = self.query("namedWakeRows", scope=self.scope, after=first[-1][0], limit=2).fetchall()
        self.assertEqual([(-(2**63) + 2, None), (-(2**63) + 3, str(UUID(int=21)))], second)
        self.assertEqual([], self.query("namedWakeRows", scope=self.scope, after=second[-1][0], limit=2).fetchall())

    def test_committed_wake_reappears_after_missed_enqueue_and_stays_in_its_activation(self):
        second = str(UUID(int=20))
        self.insert_job(second, self.scope)
        self.insert_job(str(UUID(int=21)), self.scope[:-1] + b"2")
        self.insert_job(str(UUID(int=22)), None)
        self.db.commit()
        first = self.query("namedWakeRows", scope=self.scope, after=None, limit=1).fetchone()
        self.assertEqual(self.job, first[1])
        following = self.query("namedWakeRows", scope=self.scope, after=first[0], limit=32).fetchall()
        self.assertEqual([second, None, None], [job for _, job in following])
        self.db.execute("UPDATE ExportSnapshot SET state='PRIVATE_READY' WHERE snapshotId=?", (self.snapshot,))
        self.assertEqual([None] * 4, [job for _, job in self.query("namedWakeRows", scope=self.scope, after=None, limit=32)])

    def test_scan_round_has_a_fixed_high_water_mark_despite_later_inserts(self):
        first_row = self.db.execute("SELECT rowid FROM Job WHERE jobId=?", (self.job,)).fetchone()[0]
        later = str(UUID(int=20))
        self.insert_job(later, self.scope)
        old_round = self.query("namedWakeRows", scope=self.scope, after=None, through=first_row, limit=32)
        self.assertEqual([(first_row, self.job)], old_round.fetchall())
        new_round = self.query("namedWakeRows", scope=self.scope, after=None, through=first_row + 1, limit=32)
        self.assertEqual([(first_row, self.job), (first_row + 1, later)], new_round.fetchall())

    def test_recovery_cas_refuses_different_owner_generation_and_terminal_state(self):
        self.db.execute("""UPDATE Job SET state='RUNNING', attempt=2, leaseGeneration=2,
            leaseOwner=?, leaseUntil=900, updatedAt=7 WHERE jobId=?""", (self.owner, self.job))
        observed = dict(jobId=self.job, scope=self.scope, previous="RUNNING", attempt=2,
                        owner=self.owner, deadline=900, previousAudit=7, previousError=None,
                        next="ADMITTED", nextOwner=None, nextDeadline=None, error=None, audit=8)
        for field, value in (("attempt", 1), ("owner", str(UUID(int=90))), ("deadline", 901),
                             ("scope", self.scope[:-1] + b"2"), ("previous", "INTERRUPTED")):
            with self.subTest(field=field):
                self.assertEqual(0, self.query("transitionNamedJob", **(observed | {field: value})).rowcount)
        self.assertEqual(1, self.query("transitionNamedJob", **observed).rowcount)
        self.assertEqual(0, self.query("transitionNamedJob", **observed).rowcount)
        self.assertEqual(("ADMITTED", 2, None, None), self.db.execute(
            "SELECT state, leaseGeneration, leaseOwner, leaseUntil FROM Job WHERE jobId=?", (self.job,)
        ).fetchone())
        self.db.execute("UPDATE Job SET state='SUCCEEDED' WHERE jobId=?", (self.job,))
        self.assertEqual(0, self.query("transitionNamedJob", **(observed | {
            "previous": "SUCCEEDED", "owner": None, "deadline": None, "previousAudit": 8
        })).rowcount)

    def test_retirement_admits_only_explicitly_canceled_virgin_job_without_consumers(self):
        args = dict(jobId=self.job, snapshot=self.snapshot, owner="named-album-v1:" + self.job, scope=self.scope)
        gate = lambda: self.query("unstartedNamedRetirementAllowed", **args).fetchone()[0]
        self.assertEqual(0, gate())
        self.db.execute("UPDATE ExportSnapshot SET state='CANCELED' WHERE snapshotId=?", (self.snapshot,))
        self.db.execute("UPDATE Job SET state='CANCELED', errorCode='CANCELED' WHERE jobId=?", (self.job,))
        self.assertEqual(1, gate())
        self.db.execute("UPDATE Job SET attempt=1, leaseGeneration=1 WHERE jobId=?", (self.job,))
        self.assertEqual(0, gate())
        self.db.execute("UPDATE Job SET attempt=0, leaseGeneration=0 WHERE jobId=?", (self.job,))
        artifact = str(UUID(int=81))
        self.db.execute("INSERT INTO ExportArtifact VALUES (?,?,0,'image/jpeg',?,?,42,1,'NAMED_ALBUM_READBACK_V1','READY',0)",
                        (artifact, self.snapshot, "synthetic path", "b" * 64))
        self.db.execute("INSERT INTO ShareLease VALUES (?,?,?,'ACTIVE',100,200,NULL)",
                        (str(UUID(int=82)), artifact, "synthetic share"))
        self.assertEqual(0, gate())

    def test_cold_artifact_projection_refuses_raw_page_count_alias(self):
        artifact = str(UUID(int=81))
        args = dict(artifact=artifact, snapshot=self.snapshot, mime="image/jpeg",
                    path=f"exports/{self.snapshot}/{artifact}.bin", pages=1)
        self.db.execute("INSERT INTO ExportArtifact VALUES (?,?,0,'image/jpeg',?,?,42,1,'NAMED_ALBUM_READBACK_V1','READY',0)",
                        (artifact, self.snapshot, args["path"], "b" * 64))
        self.assertIsNotNone(self.query("namedReadyArtifact", **args).fetchone())
        self.db.execute("UPDATE ExportArtifact SET pageCount=4294967297")
        self.assertIsNone(self.query("namedReadyArtifact", **args).fetchone())

    def test_retirement_releases_only_the_exact_uvdoc_pin(self):
        owner = f"export-page-v1/{self.snapshot}/0"
        other = f"export-page-v1/{UUID(int=42)}/0"
        pin = dict(owner=owner, hash="54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6",
                   provider="paddle_uvdoc_image_source_v1", manifest=b"frozen descriptor")
        for kind, key in [("EXPORT_PAGE", owner), ("EXPORT_PAGE", other), ("RECIPE_HISTORY", owner)]:
            self.db.execute("INSERT INTO AssetPin VALUES (?,?,?,?,?)", (kind, key, pin["hash"], pin["provider"], pin["manifest"]))
        for mismatch in [dict(owner="unknown"), dict(hash="0" * 64), dict(provider="other"), dict(manifest=b"changed")]:
            self.assertEqual(0, self.query("releaseExportAssetPin", **(pin | mismatch)).rowcount)
        self.assertEqual((1,), self.query("namedRetirementHasOtherPin", owner=owner).fetchone())
        self.assertEqual(1, self.query("releaseExportAssetPin", **pin).rowcount)
        self.assertEqual((0,), self.query("namedRetirementHasOtherPin", owner=owner).fetchone())
        self.assertEqual(0, self.query("releaseExportAssetPin", **pin).rowcount)
        self.assertEqual({("EXPORT_PAGE", other), ("RECIPE_HISTORY", owner)},
                         set(self.db.execute("SELECT ownerType,ownerId FROM AssetPin")))

    def test_final_attempt_is_rediscovered_for_terminal_settlement(self):
        self.db.execute("""UPDATE Job SET state='RUNNING', attempt=3, leaseGeneration=3,
            leaseOwner=?, leaseUntil=900 WHERE jobId=?""", (self.owner, self.job))
        self.assertEqual(self.job, self.query("namedWakeRows", scope=self.scope, after=None, limit=1).fetchone()[1])
        self.db.execute("UPDATE Job SET state='FAILED' WHERE jobId=?", (self.job,))
        self.assertIsNone(self.query("namedWakeRows", scope=self.scope, after=None, limit=1).fetchone()[1])

    def test_scoped_completion_rejects_terminal_attempt_outside_production_limit(self):
        for attempt in (0, 1, 3, 4):
            with self.subTest(attempt=attempt):
                self.db.execute("UPDATE Job SET state='SUCCEEDED', attempt=?, leaseGeneration=?", (attempt, attempt))
                result = self.query("scopedNamedCompletionMatches", id=self.job, snapshot=self.snapshot,
                                    scope=self.scope, attempt=attempt).fetchone()[0]
                self.assertEqual(int(1 <= attempt <= 3), result)


if __name__ == "__main__":
    unittest.main()
