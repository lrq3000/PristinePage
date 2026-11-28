"""Host controls for the retained synthetic Default Settings observation; no emulator access."""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from run_default_settings_import_readback import CASE, retained_import_command, receipt_binding
from run_default_settings_import_ldplayer import c


class DefaultSettingsImportReadbackTest(unittest.TestCase):
    operation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
    owner = "aaaaaaaa-aaaa-4aaa-8aaa-000000000002"
    library = "aaaaaaaa-aaaa-4aaa-8aaa-000000000003"
    generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000004"

    def test_exact_readback_command_cannot_seed_or_launch_a_picker(self):
        args = retained_import_command(self.operation, "a" * 64, "b" * 64, "c" * 64, 81)
        self.assertEqual(("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                          "-e", "libraryRetainedDefaultOperation", self.operation,
                          "-e", "libraryRetainedDefaultIntent", "a" * 64,
                          "-e", "libraryRetainedDefaultCatalog", "b" * 64,
                          "-e", "libraryRetainedDefaultOriginal", "c" * 64,
                          "-e", "libraryRetainedDefaultOriginalBytes", "81", c.RUNNER), args)
        for invalid in ("/tmp/file", self.operation.upper(), self.operation + "\n"):
            with self.subTest(invalid=invalid), self.assertRaises((ValueError, RuntimeError)):
                retained_import_command(invalid, "a" * 64, "b" * 64, "c" * 64, 81)
        with self.assertRaises((ValueError, RuntimeError)):
            retained_import_command(self.operation, "a" * 64, "b" * 64, "c" * 64, 0)

    def test_catalog_binding_refuses_earlier_or_unrelated_recipe_evidence(self):
        marker = ["pristinepage-library-v1", self.library, self.generation, "-", "8", "4096", "d" * 64]
        header = ["pristinepage-default-import-intent-v1", "a" * 64, "1", self.generation, "81", "e" * 64]
        receipt = ["pristinepage-default-import-complete-v1", self.operation, self.owner, "1", "8192", "b" * 64, *marker]
        def encoded(fields):
            return "\n".join(fields) + "\n"
        self.assertEqual((8192, "b" * 64), receipt_binding(encoded(header + receipt), self.operation, self.owner))
        for changed in (["8", *receipt[1:]], [receipt[0], self.generation, *receipt[2:]],
                        [*receipt[:2], self.library, *receipt[3:]], [*receipt[:3], "2", *receipt[4:]]):
            with self.subTest(changed=changed[:4]), self.assertRaises((ValueError, RuntimeError)):
                receipt_binding(encoded(header + changed), self.operation, self.owner)
        with self.assertRaises((ValueError, RuntimeError)):
            receipt_binding(encoded(header + receipt) + "extra\n", self.operation, self.owner)

    def test_locked_admission_refuses_reduced_capacity_after_retaining_the_pair(self):
        from run_default_settings_import_readback import require_readback_admission

        minimum = 13 * 1024**3
        pair_bytes = 200 * 1024**2
        with TemporaryDirectory(prefix="pristinepage-default-readback-policy-") as directory:
            seal = Path(directory) / "review.json"
            seal.write_bytes(b'{"independent":"reviewed"}\n')
            fingerprint = sha256(seal.read_bytes()).hexdigest()
            volumes = ("build", "vm")
            free = {"build": minimum + pair_bytes, "vm": minimum + pair_bytes}
            with patch("run_default_settings_import_readback.shutil.disk_usage",
                       side_effect=lambda name: type("Disk", (), {"free": free[name]})()):
                require_readback_admission(volumes, (), seal, fingerprint, artifact_bytes=pair_bytes)
                free["build"] -= pair_bytes
                require_readback_admission(volumes, (), seal, fingerprint)
                free["vm"] = minimum - 1
                with self.assertRaisesRegex(RuntimeError, "capacity"):
                    require_readback_admission(volumes, (), seal, fingerprint)
        self.assertFalse(Path(directory).exists())

    def test_empty_runtime_grants_match_the_json_empty_list_without_relaxing_node_checks(self):
        from run_default_settings_import_readback import require_source_observation

        source = {"nodes": {".": "directory:29:1310758"}, "grants": []}
        require_source_observation(source, {".": "directory:29:1310758"}, ())
        with self.assertRaisesRegex(RuntimeError, "source"):
            require_source_observation(source, {".": "directory:29:1310759"}, ())
        with self.assertRaisesRegex(RuntimeError, "grants"):
            require_source_observation(source, {".": "directory:29:1310758"},
                                       (("content://fixture/root", True, "fixture", 1, 320),))

    def test_preinstall_refusal_cannot_be_reused_after_package_or_fixture_changes(self):
        from run_default_settings_import_readback import require_preinstall_readback_trace

        prefix = ["adb.exe", "-s", "emulator-5562"]
        scope = "/sdcard/Documents/PristinePage-tree-a0b1c2d3e4f5"
        process_probe, _ = c.selected_process_absence_command(None)
        commands = [{"argv": [*prefix, *process_probe], "exit": 0},
                    {"argv": [*prefix, "shell", "ls", "-A", "-1", scope], "exit": 0},
                    {"argv": [*prefix, "shell", c.APP_PERSISTED_GRANTS_COMMAND], "exit": 0}]
        require_preinstall_readback_trace(commands, "emulator-5562", scope)
        for mutation in (["install", "old.apk"], ["shell", "am", "instrument"], ["shell", "rm", scope], ["push", "owned", scope]):
            with self.subTest(mutation=mutation), self.assertRaisesRegex(RuntimeError, "before installation"):
                require_preinstall_readback_trace([*commands, {"argv": [*prefix, *mutation], "exit": 0}], "emulator-5562", scope)

    def test_locked_admission_refuses_replaced_review_or_spent_run_at_full_capacity(self):
        from run_default_settings_import_readback import require_readback_admission

        with TemporaryDirectory(prefix="pristinepage-default-readback-policy-") as directory:
            seal = Path(directory) / "review.json"
            spend = Path(directory) / "spent.json"
            original = b'{"independent":"reviewed"}\n'
            seal.write_bytes(original)
            fingerprint = sha256(original).hexdigest()
            with patch("run_default_settings_import_readback.shutil.disk_usage",
                       return_value=type("Disk", (), {"free": 18 * 1024**3})()):
                require_readback_admission(("build",), (spend,), seal, fingerprint)
                seal.write_bytes(original.rstrip())
                with self.assertRaisesRegex(RuntimeError, "review seal"):
                    require_readback_admission(("build",), (spend,), seal, fingerprint)
                seal.write_bytes(original)
                spend.touch(exist_ok=False)
                with self.assertRaisesRegex(RuntimeError, "spent"):
                    require_readback_admission(("build",), (spend,), seal, fingerprint)
        self.assertFalse(Path(directory).exists())


if __name__ == "__main__":
    unittest.main()
