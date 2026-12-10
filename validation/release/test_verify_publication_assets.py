"""Focused tests for the publication model/notice bundle gate."""

import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from verify_publication_assets import (
    DEFAULT_MANIFEST,
    PublicationBundleError,
    load_manifest,
    verify_archive,
    verify_source_notices,
)

MANDATORY_NOTICES = {
    "assets/notices/SOURCE-OFFER.txt",
    "assets/notices/LICENSE-AGPL-3.0.txt",
    "assets/notices/NOTICE-INDEX.txt",
}


def pin(path, data):
    return {"path": path, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def manifest_for(notices, models=None):
    return {"models": models or [], "notices": notices}


class PublicationBundleTest(unittest.TestCase):
    def test_source_notice_bundle_passes_with_exact_bytes(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            (root / "notices").mkdir()
            (root / "notices" / "one.txt").write_bytes(b"notice one")
            notices = [pin("assets/notices/one.txt", b"notice one")]
            verify_source_notices(root, notices)

    def test_source_notice_bundle_fails_when_required_notice_is_missing(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            (root / "notices").mkdir()
            notices = [pin("assets/notices/missing.txt", b"required")]
            with self.assertRaisesRegex(PublicationBundleError, "missing"):
                verify_source_notices(root, notices)

    def test_source_notice_bundle_fails_on_wrong_hash_and_extra_file(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            (root / "notices").mkdir()
            (root / "notices" / "one.txt").write_bytes(b"changed")
            notices = [pin("assets/notices/one.txt", b"original")]
            with self.assertRaisesRegex(PublicationBundleError, "hash|size"):
                verify_source_notices(root, notices)
            (root / "notices" / "one.txt").write_bytes(b"original")
            (root / "notices" / "extra.txt").write_bytes(b"extra")
            with self.assertRaisesRegex(PublicationBundleError, "unexpected"):
                verify_source_notices(root, notices)

    def test_archive_passes_with_exact_models_and_notices(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            archive = root / "app.aab"
            model = b"model bytes"
            notice = b"notice bytes"
            with zipfile.ZipFile(archive, "w") as bundle:
                bundle.writestr("base/assets/models/model.ort", model)
                bundle.writestr("base/assets/notices/one.txt", notice)
            manifest = manifest_for(
                [pin("assets/notices/one.txt", notice)],
                [pin("assets/models/model.ort", model)],
            )
            verify_archive(archive, manifest, "aab")

    def test_archive_fails_when_model_is_missing(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            archive = root / "app.apk"
            with zipfile.ZipFile(archive, "w") as bundle:
                bundle.writestr("assets/notices/one.txt", b"notice")
            manifest = manifest_for(
                [pin("assets/notices/one.txt", b"notice")],
                [pin("assets/models/model.ort", b"model")],
            )
            with self.assertRaisesRegex(PublicationBundleError, "model.*missing"):
                verify_archive(archive, manifest, "apk")

    def test_archive_fails_when_notice_is_missing_or_model_hash_differs(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            archive = root / "app.apk"
            with zipfile.ZipFile(archive, "w") as bundle:
                bundle.writestr("assets/models/model.ort", b"changed model")
            manifest = manifest_for(
                [pin("assets/notices/missing.txt", b"notice")],
                [pin("assets/models/model.ort", b"model")],
            )
            with self.assertRaises(PublicationBundleError):
                verify_archive(archive, manifest, "apk")

    def test_manifest_rejects_duplicate_paths_and_bad_shapes(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            path = root / "manifest.json"
            path.write_text(json.dumps({
                "models": [pin("assets/models/a.ort", b"a")],
                "notices": [
                    pin("assets/notices/a.txt", b"a"),
                    pin("assets/notices/a.txt", b"b"),
                ],
            }), encoding="utf-8")
            with self.assertRaisesRegex(PublicationBundleError, "duplicate"):
                load_manifest(path)
            path.write_text(json.dumps({
                "models": [pin("assets/models/a.ort", b"a")],
                "notices": [pin("notices/a.txt", b"a")],
            }), encoding="utf-8")
            with self.assertRaisesRegex(PublicationBundleError, "path"):
                load_manifest(path)

    def test_canonical_manifest_includes_mandatory_notices(self):
        paths = {entry["path"] for entry in load_manifest()["notices"]}
        self.assertTrue(MANDATORY_NOTICES <= paths, MANDATORY_NOTICES - paths)

    def test_manifest_refuses_coordinated_mandatory_notice_deletion(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "manifest.json"
            data = json.loads(DEFAULT_MANIFEST.read_text(encoding="utf-8"))
            data["notices"] = [entry for entry in data["notices"]
                               if entry["path"] != "assets/notices/SOURCE-OFFER.txt"]
            path.write_text(json.dumps(data), encoding="utf-8")
            with self.assertRaisesRegex(PublicationBundleError, "mandatory|SOURCE-OFFER"):
                load_manifest(path)


if __name__ == "__main__":
    unittest.main()
