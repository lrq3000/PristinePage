"""Exercise the real pre-push hook against isolated Git objects; never push."""

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

from verify_public_identity import APPROVED_EMAIL, ROOT


class PublicHistoryTest(unittest.TestCase):
    shell = "sh"

    @classmethod
    def setUpClass(cls):
        cls.base = cls.git("rev-parse", "43a796c").strip()
        objects = cls.git("rev-parse", "--path-format=absolute", "--git-path", "objects").strip()
        cls.scratch = tempfile.TemporaryDirectory(prefix="pristinepage-history-test-")
        cls.addClassCleanup(cls.scratch.cleanup)
        path = Path(cls.scratch.name)
        repository = path / "test.git"
        # A local warn installation must not change the default-mode test or the existing blocking controls.
        local_git_vars = cls.git("rev-parse", "--local-env-vars").splitlines()
        cls.env = {key: value for key, value in os.environ.items() if key not in local_git_vars}
        cls.env.pop("PRISTINEPAGE_PUBLIC_HISTORY_MODE", None)
        cls.env.update(GIT_DIR=str(repository), GIT_ALTERNATE_OBJECT_DIRECTORIES=objects,
                       GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
                       GIT_AUTHOR_NAME="Synthetic validation", GIT_COMMITTER_NAME="Synthetic validation",
                       GIT_AUTHOR_EMAIL=APPROVED_EMAIL, GIT_COMMITTER_EMAIL=APPROVED_EMAIL)
        cls.git("init", "--quiet", "--bare", "--template=")
        cls.hook = path / "pre-push"
        shutil.copyfile(ROOT / "validation/git/public-pre-push", cls.hook)
        helper = ROOT / "validation/git/check_public_history.py"
        if helper.exists():
            shutil.copyfile(helper, path / helper.name)
        cls.tree = cls.git("rev-parse", f"{cls.base}^{{tree}}").strip()
        cls.private_commit = cls.commit(cls.base, cls.tree, "Separate local synthetic evidence")

    @classmethod
    def git(cls, *args, value=None):
        return subprocess.check_output(
            ["git", "--no-replace-objects", *args], cwd=ROOT,
            input=None if value is None else value.encode("utf-8"), env=getattr(cls, "env", None),
        ).decode("utf-8")

    @classmethod
    def commit(cls, parent, tree, message):
        return cls.git("commit-tree", tree, "-p", parent, "--no-gpg-sign", "-m", message).strip()

    def add_file(self, path, content):
        oid = self.git("hash-object", "-w", "--stdin", value=content).strip()
        entry_type = "100644 blob"
        for name in reversed(path.split("/")):
            oid = self.git("mktree", value=f"{entry_type} {oid}\t{name}\n").strip()
            entry_type = "040000 tree"
        return oid

    def push_check(self, tip, *, target="refs/heads/main", hook=None, **environment):
        return subprocess.run(
            [self.shell, str(hook or self.hook), "origin", "https://github.com/lrq3000/PristinePage.git"],
            cwd=ROOT, env=dict(self.env, **environment), text=True, capture_output=True,
            input=f"refs/heads/test-publication {tip} {target} {self.base}\n",
        )

    def assert_blocked(self, tip, value, reason):
        result = self.push_check(tip)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn(reason, result.stderr)
        self.assertNotIn(value, result.stderr + result.stdout)

    def test_rejects_resolvable_local_only_abbreviation_in_removed_content(self):
        reference = self.private_commit[:7]
        contaminated = self.commit(self.base, self.add_file("notes.md", f"See `{reference}`.\n"), "Add evidence")
        self.assert_blocked(self.commit(contaminated, self.tree, "Restore public tree"), reference, "non-public")

    def test_rejects_local_only_reference_in_commit_message(self):
        reference = self.private_commit.upper()
        self.assert_blocked(self.commit(self.base, self.tree, f"See {reference}."), reference, "non-public")

    def test_rejects_local_only_reference_in_path(self):
        reference = self.private_commit[:9]
        tip = self.commit(self.base, self.add_file(f"reference-{reference}.md", "synthetic"), "Add note")
        self.assert_blocked(tip, reference, "non-public")

    def test_rejects_local_path_in_a_commit_message(self):
        private_value = "Q:" + "\\Users\\specimen\\test-receipt.txt"
        self.assert_blocked(self.commit(self.base, self.tree, f"See {private_value}."), private_value, "workstation")

    def test_rejects_unapproved_email_in_added_content(self):
        private_value = "synthetic-person@" + "example.invalid"
        tip = self.commit(self.base, self.add_file("notes.md", private_value), "Add note")
        self.assert_blocked(tip, private_value, "address needs destination approval")

    def test_warn_flag_and_hook_modes_report_same_content_without_blocking(self):
        private_value = "synthetic-person@" + "example.invalid"
        tip = self.commit(self.base, self.add_file("notes.md", private_value), "Add note")
        self.assert_blocked(tip, private_value, "address needs destination approval")
        self.git("config", "--local", "pristinepage.publicHistoryMode", "warn")
        self.addCleanup(self.git, "config", "--local", "--unset", "pristinepage.publicHistoryMode")
        results = {
            "checker flag": subprocess.run(
                [sys.executable, "-B", str(self.hook.with_name("check_public_history.py")), "--warn-only", tip],
                cwd=ROOT, env=self.env, text=True, capture_output=True,
            ),
            "hook config": self.push_check(tip),
            "hook environment": self.push_check(
                tip, PRISTINEPAGE_PUBLIC_HISTORY_MODE="warn",
                GIT_CONFIG_COUNT="1", GIT_CONFIG_KEY_0="pristinepage.publicHistoryMode", GIT_CONFIG_VALUE_0="block",
            ),
        }
        for route, result in results.items():
            with self.subTest(route=route):
                self.assert_warning(result, "address needs destination approval")
                self.assertNotIn(private_value, result.stderr + result.stdout)
        blocked = self.push_check(tip, PRISTINEPAGE_PUBLIC_HISTORY_MODE="block")
        self.assertEqual(blocked.returncode, 1, blocked.stderr)
        self.assertIn("address needs destination approval", blocked.stderr)

    def test_warn_mode_reports_ref_refusals_without_blocking(self):
        result = self.push_check(self.base, target="refs/tags/synthetic", PRISTINEPAGE_PUBLIC_HISTORY_MODE="warn")
        self.assert_warning(result, "only branch updates")

    def test_warn_mode_reports_missing_checker_without_blocking(self):
        with tempfile.TemporaryDirectory(dir=self.scratch.name) as directory:
            hook = Path(directory) / "pre-push"
            shutil.copyfile(self.hook, hook)
            result = self.push_check(self.base, hook=hook, PRISTINEPAGE_PUBLIC_HISTORY_MODE="warn")
            self.assert_warning(result, "installed outbound content checker is missing")

    def test_invalid_mode_does_not_disable_enforcement(self):
        result = self.push_check(self.base, PRISTINEPAGE_PUBLIC_HISTORY_MODE="typo")
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("mode must be block or warn", result.stderr)

    def assert_warning(self, result, reason):
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Warning from the public-history guard", result.stderr)
        self.assertIn(reason, result.stderr)

    def test_accepts_the_reviewed_kotlin_label_in_its_original_commit(self):
        result = self.push_check("51b972d7c69494f7be2b92448bedababebcda319")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_accepts_the_reviewed_portability_labels_in_their_exact_history(self):
        result = self.push_check("35e5519c1ca84ad95f8e46771bf108442311bbd0")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_does_not_generalize_the_kotlin_label_exception(self):
        label = "this@" + "SavedOcrApplicationTest.target"
        tip = self.commit(self.base, self.add_file("Fixture.kt", f'val contact = "{label}"\n'), "Synthetic fixture")
        self.assert_blocked(tip, label, "address needs destination approval")

    def test_refuses_the_same_added_line_in_another_commit(self):
        label = "this@" + "SavedOcrApplicationTest.target"
        file_name = "app/src/test/kotlin/app/pristinepage/ocr/SavedOcrApplicationTest.kt"
        tip = self.commit(self.base, self.add_file(file_name, f"                assertEquals({label}, target)\n"), "Synthetic fixture")
        self.assert_blocked(tip, label, "address needs destination approval")

    def test_rejects_private_evidence_path(self):
        private_value = "output.keystore"
        tip = self.commit(self.base, self.add_file(private_value, "synthetic"), "Add file")
        self.assert_blocked(tip, private_value, "private artifact class")

    def test_rejects_a_gitlink_path_even_when_local_configuration_ignores_submodules(self):
        private_value = f"reference-{self.private_commit[:7]}"
        tree = self.git("mktree", value=f"160000 commit {self.base}\t{private_value}\n").strip()
        tip = self.commit(self.base, tree, "Add synthetic gitlink")
        self.env = dict(self.env, GIT_CONFIG_COUNT="1", GIT_CONFIG_KEY_0="diff.ignoreSubmodules",
                        GIT_CONFIG_VALUE_0="all")
        self.assert_blocked(tip, private_value, "non-public")

    def test_allows_public_and_outgoing_references(self):
        valid = self.commit(self.base, self.tree, f"Published baseline: {self.base[:7]}")
        tip = self.commit(valid, self.add_file("notes.md", f"See {valid}.\n"), f"See {valid[:8]}.")
        result = self.push_check(tip)
        self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--shell", default="sh")
    args, rest = parser.parse_known_args()
    PublicHistoryTest.shell = args.shell
    unittest.main(argv=[__file__, *rest])
