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

    def test_exact_unrelated_update_does_not_admit_any_other_installer_session(self):
        from run_default_settings_import_readback import require_unrelated_installer_or_idle

        header = "Active install sessions:\n"
        footer = "\nHistorical install sessions:\n\nLegacy install sessions:\n  {}\n"
        staged = ("  Session 413828705:\n"
                  "    userId=0 mOriginalInstallerUid=10031 mInstallerPackageName=com.android.vending mInstallerUid=10031 \n"
                  "    createdMillis=1795806987667 stageDir=/data/app/vmdl413828705.tmp stageCid=null \n"
                  "    mode=1 installFlags=0x4012 installLocation=1 sizeBytes=-1 appPackageName=com.google.android.gms appIcon=false \n"
                  "    appLabel=Services Google Play originatingUri=null originatingUid=-1 referrerUri=null abiOverride=null \n"
                  "    volumeUuid=null grantedRuntimePermissions=null installerPackageName=null \n"
                  "    mClientProgress=0.0 mProgress=0.0 mSealed=false mPermissionsManuallyAccepted=false mRelinquished=false \n"
                  "    mDestroyed=false mFds=0 mBridges=0 mFinalStatus=0 mFinalMessage=null \n")
        for acceptable in ("", staged):
            require_unrelated_installer_or_idle(lambda *args: header + acceptable + footer)
        for forbidden in (staged.replace("com.google.android.gms", c.APP),
                          staged.replace("mSealed=false", "mSealed=true"),
                          staged.replace("mInstallerUid=10031", "mInstallerUid=2000"),
                          staged.replace("1795806987667", "1795806987668"), staged + "\n" + staged):
            with self.subTest(case=forbidden), self.assertRaisesRegex(RuntimeError, "installer"):
                require_unrelated_installer_or_idle(lambda *args: header + forbidden + footer)

    def test_installer_change_after_the_first_update_leaves_the_second_unrun_and_the_admission_spent(self):
        from run_default_settings_import_readback import INSTALL, install_successor
        from types import SimpleNamespace

        with TemporaryDirectory(prefix="pristinepage-default-install-fence-") as directory:
            root = Path(directory)
            raw = root / "run"
            raw.mkdir()
            trial = SimpleNamespace(raw=raw, generation=self.operation)
            current = {c.APP: "a" * 64, c.TEST: "b" * 64}
            installed = dict(current)
            files = {name: raw / f"{name}.apk" for name in current}
            for name, path in files.items():
                path.write_bytes(name.encode("ascii"))
            pair = {name: c.sha(path) for name, path in files.items()}
            trial.installed_hash = installed.__getitem__
            updates = []

            def adb(*args, **options):
                self.assertEqual("install", args[0])
                name, = (name for name, path in files.items() if path == args[-1])
                installed[name] = pair[name]
                updates.append(name)
                return "Success\n"

            def check_installer(_):
                if updates:
                    raise RuntimeError("New installer session")

            with self.assertRaisesRegex(RuntimeError, "New installer"):
                install_successor(trial, adb, lambda: None, current, pair, files, "e" * 64, (),
                                  admission=INSTALL, require_installer=check_installer)
            self.assertEqual([c.APP], updates)
            self.assertEqual(current[c.TEST], installed[c.TEST])
            self.assertTrue((root / f"settings-retry-spent-{INSTALL}.json").is_file())
        self.assertFalse(Path(directory).exists())

    def test_retained_apk_replaced_during_installer_probe_is_never_dispatched_or_spent(self):
        from run_default_settings_import_readback import INSTALL, install_successor
        from types import SimpleNamespace

        with TemporaryDirectory(prefix="pristinepage-default-install-fence-") as directory:
            root = Path(directory)
            raw = root / "run"
            raw.mkdir()
            previous = {c.APP: "a" * 64, c.TEST: "b" * 64}
            files = {name: raw / f"{name}.apk" for name in previous}
            for name, path in files.items():
                path.write_bytes(name.encode("ascii"))
            pair = {name: c.sha(path) for name, path in files.items()}
            trial = SimpleNamespace(raw=raw, generation=self.operation, installed_hash=previous.__getitem__)

            def adb(*args, **options):
                self.fail(f"A changed successor must not be passed to ADB: {args[0]}")

            def replace_during_probe(_):
                files[c.APP].write_bytes(b"changed after preflight")

            with self.assertRaisesRegex(RuntimeError, "retained APK changed"):
                install_successor(trial, adb, lambda: None, previous, pair, files, "e" * 64, (),
                                  admission=INSTALL, require_installer=replace_during_probe)
            self.assertFalse((root / f"settings-retry-spent-{INSTALL}.json").exists())
        self.assertFalse(Path(directory).exists())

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
