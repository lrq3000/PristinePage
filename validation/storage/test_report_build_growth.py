"""Exercise the read-only growth report with real files and a baseline."""

import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest


REPORT = Path(__file__).with_name("report_build_growth.py")


class BuildGrowthReportTest(unittest.TestCase):
    def run_report(self, root, *args):
        return subprocess.run([sys.executable, "-B", str(REPORT), "--root", str(root), *args],
                              capture_output=True, text=True, timeout=10)

    def test_reports_growth_and_shrink_by_output_group_without_writing_into_the_checkout(self):
        with TemporaryDirectory() as place:
            root = Path(place)
            scratch = root / "data/build/test-scratch"
            scratch.mkdir(parents=True)
            (scratch / "spill.bin").write_bytes(b"123")
            before = self.run_report(root, "data/build")
            self.assertEqual(0, before.returncode, before.stderr)
            baseline = root / "before.json"
            baseline.write_text(before.stdout, encoding="utf-8")
            (scratch / "spill.bin").write_bytes(b"1")
            (scratch.parent / "metadata").write_bytes(b"abcd")
            (scratch / "leaked-empty-root").mkdir()
            after = self.run_report(root, "--baseline", str(baseline), "data/build")
            self.assertEqual(0, after.returncode, after.stderr)
            report = json.loads(after.stdout)
            self.assertEqual({"data/build/metadata": 4, "data/build/test-scratch": -2}, report["delta_bytes"])
            self.assertEqual({"data/build/metadata": 4, "data/build/test-scratch": 1}, report["logical_bytes"])
            self.assertEqual(1, report["delta_counts"]["files"])
            self.assertEqual(1, report["delta_counts"]["directories"])
            self.assertGreaterEqual(report["volume_free_bytes"], 0)
            self.assertEqual({"metadata", "test-scratch"}, {path.name for path in scratch.parent.iterdir()})

    def test_rejects_overlapping_or_escaping_output_roots(self):
        with TemporaryDirectory() as place:
            root = Path(place)
            for args, message in ((("../build",), "outside"), (("data/build", "data/build/tmp"), "overlap")):
                with self.subTest(args=args):
                    result = self.run_report(root, *args)
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn(message, result.stderr)

    def test_report_does_not_follow_a_symbolic_link_when_supported(self):
        with TemporaryDirectory() as place:
            root = Path(place)
            build = root / "data/build"
            build.mkdir(parents=True)
            (root / "retained.bin").write_bytes(b"must not be counted")
            link = build / "linked.bin"
            try:
                link.symlink_to(root / "retained.bin")
            except OSError as error:
                self.skipTest(f"Local fixture cannot create a symlink: {error}")
            result = self.run_report(root, "data/build")
            self.assertEqual(0, result.returncode, result.stderr)
            report = json.loads(result.stdout)
            self.assertEqual({}, report["logical_bytes"])
            self.assertEqual(["data/build/linked.bin"], report["skipped_links"])
            self.assertTrue(link.is_symlink())

    def test_reports_external_scratch_and_gates_retained_apks_without_deleting(self):
        with TemporaryDirectory() as place:
            parent = Path(place)
            checkout = parent / "checkout"
            external = parent / "one-run-temp"
            external.mkdir()
            (external / "unclosed.part").write_bytes(b"12345")
            run = checkout / "validation/raw/storage/picker-adapter-example"
            run.mkdir(parents=True)
            apk = run / "app.pristinepage.debug.apk"
            apk.write_bytes(b"123")
            result = self.run_report(checkout, "--apk-budget-bytes", "2", "--external", str(external), "app/build")
            self.assertEqual(1, result.returncode, result.stderr)
            report = json.loads(result.stdout)
            self.assertEqual(3, report["retained_apks"]["unpinned_bytes"])
            self.assertEqual(5, report["external"][external.resolve().as_posix()]["total_logical_bytes"])
            self.assertEqual(b"123", apk.read_bytes())
