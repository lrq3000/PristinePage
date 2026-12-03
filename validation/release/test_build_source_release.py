import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest
import zipfile


HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
BUILDER = HERE / "build_source_release.py"
GOLDEN_SHA = "68e0ba55fd57a1bbbf6d844a600bd1a53ecc060e6d723e683ea719fb31d541b4"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def invoke(*args):
    return subprocess.run([sys.executable, "-B", BUILDER, *args], capture_output=True, text=True)


class Fixture(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.repo = self.root / "git"
        self.repo.mkdir()
        self.git("init", "-q")
        self.git("config", "user.name", "Fixture")
        self.git("config", "user.email", "fixture@localhost")
        self.git("config", "core.autocrlf", "false")
        (self.repo / "LICENSE").write_bytes(b"GNU AFFERO GENERAL PUBLIC LICENSE\n")
        (self.repo / "gradlew").write_bytes(b"#!/bin/sh\n")
        (self.repo / "gradle.lockfile").write_bytes(b"fixture:library:1=debugRuntimeClasspath\n")
        self.git("add", ".")
        self.git("update-index", "--chmod=+x", "gradlew")
        self.git("commit", "-qm", "fixture")
        (self.repo / "gradlew").write_bytes(b"#!/bin/sh\r\n")
        self.bundle = self.root / "bundle"
        self.bundle.mkdir()
        self.files = {
            "Tesseract4Android/" + "a" * 115: b"wrapper\n",
            "build-inputs/candidate/tesseract4android.aar": b"aar",
            "build-inputs/ocr-app-standard-full/pins.tsv": f"code\tbytes\tsha256\neng\t4\t{sha(b'pack')}\n".encode(),
            "build-inputs/ocr-app-standard-full/assets/ocr-local/tessdata/eng.traineddata": b"pack",
            "dependency-source/example.txt": b"dependency\n",
            "third-party/LICENSES.zip": b"notices",
            "provenance/git.json": b"{}\n",
        }
        self.groups = {
            "tesseract": ["Tesseract4Android/"],
            "ocr_packs": ["build-inputs/ocr-app-standard-full/assets/ocr-local/tessdata/",
                          "build-inputs/ocr-app-standard-full/pins.tsv"],
            "candidate_aar": ["build-inputs/candidate/"],
            "dependency_sources": ["dependency-source/"],
            "notices": ["third-party/"],
            "provenance": ["provenance/"],
        }
        self.archive = self.bundle / "inputs.tar.gz"
        self.lock = self.root / "source_inputs.lock.json"
        self.apk = self.root / "fixture.apk"
        self.apk.write_bytes(b"exact fixture binary\n")
        self.output = self.root / "out"
        with zipfile.ZipFile(self.bundle / "SOURCE-INPUTS.zip", "w") as archive:
            archive.writestr("source.txt", b"additional source\n")
        (self.bundle / "RUNTIME-SOURCE-COVERAGE.json").write_bytes(b"[]\n")
        (self.bundle / "SOURCE-DELIVERY.md").write_bytes(b"Previous review.\n")
        self.write_inputs()

    def git(self, *args):
        return subprocess.check_output(["git", "-C", self.repo, *args]).strip()

    def write_inputs(self, extra=None):
        with tarfile.open(self.archive, "w:gz", format=tarfile.PAX_FORMAT) as archive:
            for name, data in reversed(list(self.files.items())):
                member = tarfile.TarInfo(f"input/{name}")
                member.size = len(data)
                archive.addfile(member, io.BytesIO(data))
            if extra:
                extra.name = "input/" + extra.name
                archive.addfile(extra, io.BytesIO())
        artifact = {}
        for path in self.bundle.iterdir():
            contents = path.read_bytes()
            artifact[path.name] = {"size": len(contents), "sha256": sha(contents)}
        groups = {}
        for group, prefixes in self.groups.items():
            lines = [f"{name}\t{len(data)}\t{sha(data)}\n" for name, data in sorted(self.files.items())
                     if any(name.startswith(prefix) for prefix in prefixes)]
            groups[group] = {"paths": prefixes, "files": len(lines), "sha256": sha("".join(lines).encode())}
        lock_data = {
            "schema": 1, "assets": artifact, "archive": self.archive.name, "archive_root": "input",
            "groups": groups, "ocr_pack_count": 1, "app_excludes": [],
            "dependency_inputs": {
                "gradle.lockfile": sha((self.repo / "gradle.lockfile").read_bytes()),
                "gradlew": sha(b"#!/bin/sh\n"),
            },
        }
        self.lock.write_text(json.dumps(lock_data), encoding="utf-8")

    def build(self, *args, output=None):
        return invoke("build", "--repo", self.repo, "--ref", "HEAD", "--lock", self.lock, "--bundle", self.bundle,
                      "--version", "1.2.3", "--apk", self.apk, "--output", output or self.output, *args)

    def test_end_to_end_and_manifest_are_reproducible(self):
        first = self.build()
        self.assertEqual(first.returncode, 0, first.stderr)
        second = self.root / "another"
        # A Windows checkout may change the lock's line endings without changing any pin.
        original_lock = json.loads(self.lock.read_bytes())
        self.lock.write_bytes((json.dumps(original_lock, indent=2) + "\n").replace("\n", "\r\n").encode())
        self.assertEqual(self.build(output=second).returncode, 0)
        self.assertEqual({p.name: sha(p.read_bytes()) for p in self.output.iterdir()},
                         {p.name: sha(p.read_bytes()) for p in second.iterdir()})
        archive = next(self.output.glob("*.tar.gz"))
        with archive.open("rb") as stream:
            self.assertEqual(stream.read(10), bytes.fromhex("1f8b08000000000000ff"))
        with tarfile.open(archive, "r:gz") as opened:
            members = opened.getmembers()
            names = [m.name for m in members]
            self.assertEqual(names, sorted(names))
            self.assertTrue(all(m.isfile() and (m.mtime, m.uid, m.gid, m.uname, m.gname) == (0, 0, 0, "", "")
                                for m in members))
            top = "PristinePage-1.2.3-source/"
            launcher = opened.getmember(top + "PristinePage/gradlew")
            self.assertEqual(launcher.mode, 0o755)
            self.assertEqual(opened.extractfile(launcher).read(), b"#!/bin/sh\n")
            self.assertEqual(opened.getmember(top + "PristinePage/LICENSE").mode, 0o644)
            self.assertEqual(opened.getmember(top + "Tesseract4Android/" + "a" * 115).pax_headers["path"],
                             top + "Tesseract4Android/" + "a" * 115)
            inventory = opened.extractfile(top + "CONTENTS.tsv").read()
            self.assertNotIn(b"CONTENTS.tsv", inventory)
            self.assertIn(f"PristinePage/gradlew\t10\t{sha(b'#!/bin/sh' + bytes([10]))}\n".encode(), inventory)
        manifest = json.loads((self.output / "source-manifest.json").read_bytes())
        self.assertEqual(manifest["apk"]["sha256"], sha(self.apk.read_bytes()))
        checksum_names = []
        for line in (self.output / "SHA256SUMS").read_text().splitlines():
            digest, name = line.split("  ")
            self.assertEqual(digest, sha((self.output / name).read_bytes()))
            checksum_names.append(name)
        self.assertEqual(checksum_names, sorted(p.name for p in self.output.iterdir() if p.name != "SHA256SUMS"))
        result = invoke("verify", "--lock", self.lock, "--output", self.output, "--apk", self.apk)
        self.assertEqual(result.returncode, 0, result.stderr)
        (self.output / "SOURCE-DELIVERY.md").write_bytes(b"changed")
        self.assertNotEqual(invoke("verify", "--lock", self.lock, "--output", self.output).returncode, 0)

    def test_dry_run_does_not_create_output_or_allow_dependency_drift(self):
        self.assertEqual(self.build("--dry-run").returncode, 0)
        self.assertFalse(self.output.exists())
        (self.repo / "gradle.lockfile").write_bytes(b"fixture:library:2=debugRuntimeClasspath\n")
        self.git("add", "gradle.lockfile")
        self.git("commit", "-qm", "dependency drift")
        result = self.build("--dry-run")
        self.assertIn("dependency", result.stderr)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(self.output.exists())

    def test_current_reviewed_pin_overrides_one_input_without_changing_the_golden_profile(self):
        from build_source_release import read_lock

        before = json.loads(self.lock.read_bytes())
        reviewed = b"fixture:library:1=debugRuntimeClasspath,releaseRuntimeClasspath\n"
        before["current"] = {"dependency_inputs": {"gradle.lockfile": sha(reviewed)}}
        self.lock.write_text(json.dumps(before), encoding="utf-8")
        (self.repo / "gradle.lockfile").write_bytes(reviewed)
        self.git("add", "gradle.lockfile")
        self.git("commit", "-qm", "reviewed metadata update")
        result = self.build("--dry-run")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(read_lock(self.lock, golden=True)["dependency_inputs"], before["dependency_inputs"])

    def test_existing_directory_is_untouched(self):
        self.output.mkdir()
        existing = self.output / "keep"
        existing.write_bytes(b"existing")
        self.assertNotEqual(self.build().returncode, 0)
        self.assertEqual(list(self.output.iterdir()), [existing])
        self.assertEqual(existing.read_bytes(), b"existing")

    def test_unsafe_archive_members_are_rejected_before_publication(self):
        for name, kind in (("../escape", tarfile.REGTYPE), ("/absolute", tarfile.REGTYPE),
                           ("bad\\name", tarfile.REGTYPE), ("key.P12", tarfile.REGTYPE),
                           ("link", tarfile.SYMTYPE), ("device", tarfile.CHRTYPE), ("fifo", tarfile.FIFOTYPE),
                           ("hardlink", tarfile.LNKTYPE), ("folder", tarfile.DIRTYPE),
                           ("dependency-source/EXAMPLE.txt", tarfile.REGTYPE)):
            with self.subTest(name=name):
                member = tarfile.TarInfo(name)
                member.type = kind
                self.write_inputs(member)
                result = self.build()
                self.assertNotEqual(result.returncode, 0)
                self.assertRegex(result.stderr, "Unsafe path|Non-regular TAR|Duplicate or conflicting path")
                self.assertFalse(self.output.exists())

    def test_ocr_pack_receipt_must_match_each_pack_even_with_a_pinned_archive(self):
        self.files["build-inputs/ocr-app-standard-full/assets/ocr-local/tessdata/eng.traineddata"] = b"bad!"
        self.write_inputs()
        result = self.build()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("OCR pack", result.stderr)
        self.assertFalse(self.output.exists())

    def test_self_consistent_output_with_changed_dependency_source_is_refused(self):
        result = self.build()
        self.assertEqual(result.returncode, 0, result.stderr)
        archive = next(self.output.glob("*.tar.gz"))
        with tarfile.open(archive, "r:gz") as opened:
            files = [(member, opened.extractfile(member).read()) for member in opened]
        original = b"dependency\n"
        changed = b"tampered!!\n"
        with tempfile.TemporaryFile() as staging:
            with gzip.GzipFile(filename="", mode="wb", fileobj=staging, mtime=0, compresslevel=4) as gz:
                with tarfile.open(fileobj=gz, mode="w", format=tarfile.PAX_FORMAT) as tar:
                    for member, data in files:
                        if member.name.endswith("/dependency-source/example.txt"):
                            data = changed
                        elif member.name.endswith("/CONTENTS.tsv"):
                            data = data.replace(sha(original).encode(), sha(changed).encode())
                            tsv = data
                        tar.addfile(member, io.BytesIO(data))
            staging.seek(0)
            archive.write_bytes(staging.read())
        manifest_path = self.output / "source-manifest.json"
        manifest = json.loads(manifest_path.read_bytes())
        manifest["contents_sha256"] = sha(tsv)
        manifest["assets"][archive.name] = {"size": archive.stat().st_size, "sha256": sha(archive.read_bytes())}
        manifest_path.write_text(json.dumps(manifest), encoding="utf-8")
        sums = self.output / "SHA256SUMS"
        sums.write_bytes("".join(f"{sha(p.read_bytes())}  {p.name}\n" for p in sorted(self.output.iterdir())
                                 if p != sums).encode())
        result = invoke("verify", "--lock", self.lock, "--output", self.output, "--apk", self.apk)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Source input group differs: dependency_sources", result.stderr)


class Golden(unittest.TestCase):
    @unittest.skipUnless(os.environ.get("PRISTINEPAGE_GOLDEN_BUNDLE"), "requires exact published input bundle")
    def test_published_archive_is_reassembled_byte_for_byte(self):
        with tempfile.TemporaryDirectory() as scratch:
            output = Path(scratch) / "reproduced"
            args = ("--repo", REPO, "--ref", "5c73452b8a3df8b1269ccb12a01ec175922ff9b2",
                    "--bundle", os.environ["PRISTINEPAGE_GOLDEN_BUNDLE"], "--version", "0.10.2", "--golden",
                    "--output", output)
            dry = invoke("build", *args, "--dry-run")
            self.assertEqual(dry.returncode, 0, dry.stderr)
            self.assertFalse(output.exists())
            result = invoke("build", *args)
            self.assertEqual(result.returncode, 0, result.stderr)
            expected = {
                "PristinePage-0.10.2-source-supplemented.tar.gz": (359727174, GOLDEN_SHA),
                "SOURCE-INPUTS.zip": (629202, "43ca293d00c7ef91687d190a14009e2a9653e0d8d56b37ad532b12e566c5a232"),
                "SOURCE-DELIVERY.md": (None, "c686466f1360ed765c070775f16801978773dc19bfcc060285317f81fa0d70e2"),
                "source-manifest.json": (None, "ee9bbc78ac5848729db71ccc8b5d066e5a69cf079a23baab89df8ec00736e1d3"),
                "RUNTIME-SOURCE-COVERAGE.json": (None, "2a021868c0acbf5f8f394c66f0b8ab0c1579ba37cb2bfcaf2509ea1230cb5fba"),
                "SHA256SUMS": (None, "719558f858cfce41501bae6872f4797bd6d2a1cbb1dc8b27e38693962f0d5739"),
            }
            for name, (size, digest) in expected.items():
                with (output / name).open("rb") as stream:
                    self.assertEqual(hashlib.file_digest(stream, "sha256").hexdigest(), digest, name)
                if size is not None:
                    self.assertEqual((output / name).stat().st_size, size)
            result = invoke("verify", "--output", output, "--golden")
            self.assertEqual(result.returncode, 0, result.stderr)
            with gzip.open(next(output.glob("*.tar.gz"))) as stream:
                self.assertTrue(stream.read(512))


if __name__ == "__main__":
    unittest.main()
