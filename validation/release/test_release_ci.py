from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


class ReleaseIntegrity(unittest.TestCase):
    def test_publication_is_preflighted_and_never_clobbers(self):
        from release_ci import publish_assets
        from build_source_release import file_pin

        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch)
            (path / "APK").write_bytes(b"synthetic APK")
            (path / "LICENSES.zip").write_bytes(b"synthetic licenses")
            pins = {name: file_pin(path / name) for name in ("APK", "LICENSES.zip")}

            class Releases:
                release = {"id": 1, "draft": False, "body": "Existing notes"}
                assets = {"LICENSES.zip": pins["LICENSES.zip"]}

                def find(self, tag):
                    return self.release

                def verify_tag(self, tag, commit, *, optional=False):
                    self.commit = commit
                    return True

                def asset_pins(self, release):
                    return self.assets.copy()

                def edit(self, release, **changes):
                    self.release.update(changes)

                def upload(self, tag, asset):
                    if asset.name in self.assets:
                        raise AssertionError("existing file uploaded")
                    self.assets[asset.name] = file_pin(asset)

            remote = Releases()
            remote.assets = {"LICENSES.zip": {"sha256": "0" * 64, "size": 1}}
            with self.assertRaisesRegex(ValueError, "mismatch"):
                publish_assets(remote, "v1.2.3", "7" * 40, path, pins, "Source link", binary=True)
            self.assertEqual(remote.release["body"], "Existing notes")
            self.assertNotIn("APK", remote.assets)

            remote.assets = {"LICENSES.zip": pins["LICENSES.zip"]}
            publish_assets(remote, "v1.2.3", "7" * 40, path, pins, "Source link", binary=True)
            self.assertEqual(remote.release["body"], "Source link\n\nExisting notes")
            self.assertEqual(remote.assets, pins)
            publish_assets(remote, "v1.2.3", "7" * 40, path, pins, "Source link", binary=True)
            self.assertEqual(remote.release["body"], "Source link\n\nExisting notes")

    def test_release_trigger_rejects_source_tags_and_historical_version(self):
        from release_ci import release_version

        self.assertEqual(release_version("v1.2.3"), "1.2.3")
        self.assertEqual(release_version("v1.2.3-debug"), "1.2.3")
        for tag in ("v0.10.2", "v0.10.2-debug", "v0.10.2-source", "v1.2.3-source", "../v1.2.3", "v1.02.3"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release_version(tag)

    def test_dispatch_ref_is_scoped_to_pr(self):
        from release_ci import select_pr_ref

        with patch("release_ci.remote_pr_refs", return_value={"head": "a" * 40, "merge": "b" * 40}):
            self.assertEqual(select_pr_ref("24", ""), "b" * 40)
            self.assertEqual(select_pr_ref("24", "refs/pull/24/head"), "a" * 40)
            self.assertEqual(select_pr_ref("24", "a" * 40), "a" * 40)
            for ref in ("refs/heads/main", "refs/pull/25/head", "c" * 40):
                with self.subTest(ref=ref), self.assertRaises(ValueError):
                    select_pr_ref("24", ref)

    def test_draft_without_a_source_tag_must_target_the_exact_commit(self):
        from release_ci import publish_assets

        class WrongDraft:
            def verify_tag(self, tag, commit, *, optional=False):
                return False

            def find(self, tag):
                return {"id": 1, "draft": True, "target_commitish": "another-branch"}

        with self.assertRaisesRegex(ValueError, "target"):
            publish_assets(WrongDraft(), "v1.2.3-source", "7" * 40, Path("."), {}, "Source", binary=False)
