"""Exercise retention and its budget without building or installing an APK."""

from hashlib import sha256
import json
from pathlib import Path
import os
import tempfile
import unittest

import retain_test_apk as retention


class RetainTestApkTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.storage = self.root / "validation/raw/storage"
        self.source = self.root / "build.apk"
        self.source.write_bytes(b"app")
        self.digest = sha256(b"app").hexdigest()

    def target(self, run):
        directory = self.storage / f"picker-adapter-fixture-{run}"
        directory.mkdir(parents=True)
        return directory / "app.pristinepage.debug.apk"

    def test_two_runs_share_exact_bytes_but_the_build_output_remains_independent(self):
        first, second = self.target("one"), self.target("two")
        self.assertEqual(self.digest, retention.retain_apk(self.source, first, self.digest))
        retention.retain_apk(self.source, second, self.digest, budget=3)
        self.assertTrue(first.samefile(second))
        self.assertFalse(first.samefile(self.source))
        self.source.write_bytes(b"new build")
        self.assertEqual(b"app", second.read_bytes())
        inventory = retention.inventory(self.storage)
        self.assertEqual(3, inventory["unpinned_bytes"])
        self.assertEqual(2, inventory["run_paths"])

    def test_legacy_apk_and_new_candidate_are_charged_before_new_blob_is_created(self):
        old, new = self.target("old"), self.target("new")
        old.write_bytes(b"old")
        with self.assertRaisesRegex(ValueError, "budget"):
            retention.retain_apk(self.source, new, self.digest, budget=5)
        self.assertFalse(new.exists())
        self.assertEqual(b"old", old.read_bytes())
        self.assertEqual(3, retention.inventory(self.storage)["unpinned_bytes"])

    def test_mismatching_source_is_not_published(self):
        new = self.target("new")
        with self.assertRaisesRegex(ValueError, "digest"):
            retention.retain_apk(self.source, new, sha256(b"wrong").hexdigest())
        self.assertFalse(new.exists())
        self.assertEqual(0, retention.inventory(self.storage)["unpinned_bytes"])

    def test_existing_destination_is_not_replaced(self):
        new = self.target("new")
        new.write_bytes(b"someone else's apk")
        with self.assertRaises(FileExistsError):
            retention.retain_apk(self.source, new, self.digest)
        self.assertEqual(b"someone else's apk", new.read_bytes())

    def test_pin_requires_exact_bytes_and_records_a_reviewable_reason(self):
        new = self.target("new")
        retention.retain_apk(self.source, new, self.digest)
        legacy = self.target("legacy")
        legacy.write_bytes(b"app")
        rows = {path.relative_to(self.storage).as_posix(): dict(sha256=self.digest, owner="validation",
                                                               reason="pending recovery", review_by="2099-01-01")
                for path in (new, legacy)}
        (self.storage / "apk-pins.json").write_text(
            json.dumps(rows), encoding="utf8",
        )
        inventory = retention.inventory(self.storage)
        self.assertEqual(0, inventory["unpinned_bytes"])
        self.assertEqual(6, inventory["pinned_bytes"])
        with new.open("r+b") as stream:
            stream.write(b"bad")
        with self.assertRaisesRegex(ValueError, "digest"):
            retention.inventory(self.storage)

    def test_pending_retention_lock_refuses_another_writer(self):
        new = self.target("new")
        lock = self.storage / ".apk-retention.lock"
        lock.mkdir()
        with self.assertRaisesRegex(ValueError, "retention lock"):
            retention.retain_apk(self.source, new, self.digest)
        self.assertTrue(lock.is_dir())
        self.assertFalse(new.exists())

    def test_linked_run_directory_is_not_followed(self):
        other = self.root / "outside"
        other.mkdir()
        new = self.target("new")
        new.parent.rmdir()
        try:
            os.symlink(other, new.parent, target_is_directory=True)
        except OSError as error:
            self.skipTest(f"Local fixture cannot create a symlink: {error}")
        with self.assertRaisesRegex(ValueError, "redirected"):
            retention.retain_apk(self.source, new, self.digest)
        self.assertEqual([], list(other.iterdir()))
