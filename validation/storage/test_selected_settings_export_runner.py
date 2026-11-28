"""Host controls for one-shot Selected Export allocation and fixture routing."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch


class SelectedSettingsExportRunnerTest(unittest.TestCase):
    def test_final_refusal_precedes_allocator_mutation_or_command_dispatch(self):
        import run_selected_settings_export_ldplayer as runner

        with TemporaryDirectory(prefix="selected-export-claim-") as temporary:
            root = Path(temporary)
            slot = root / "allocation-owner.json"
            stopped = {"state": "released", "generation": "prior"}
            slot.write_text(json.dumps(stopped), encoding="utf-8")
            console = root / "ldconsole.exe"
            (root / "vms").mkdir()
            adb = root / "adb.exe"

            class Host:
                lock = root / "allocation.lock"
                record = root / "fresh.json"
                generation = "new-claim"
                claimed = False
                inventory = lambda self: []
                protocol = lambda self, allow_absent: 41

                def command(self, args, **_options):
                    if args[0] == "pwsh":
                        return str(32 * 1024 * 1024)
                    if args == [adb, "version"]:
                        return "1.0.41"
                    self.fail_unexpected_command(args)

                @staticmethod
                def fail_unexpected_command(args):
                    raise AssertionError(f"Unexpected allocator mutation: {args}")

                @staticmethod
                def save(path, value, **_options):
                    path.write_text(json.dumps(value), encoding="utf-8")

            Host.slot = slot
            ns = dict(PickerAdapterRun=Host, CONSOLE=console, ADB=adb, now=lambda: "utc", ROOT=root, COORD=root,
                      NAME="fresh", OWNER="exact-runner")
            refused = Mock(side_effect=RuntimeError("Capacity lost before claim"))
            Run = runner.c.run_type(ns, before_claim=refused)
            run = Run()
            with patch("run_local_ocr_guest.shutil.disk_usage", return_value=type("Disk", (), {"free": 20 * 2**30})()):
                with self.assertRaisesRegex(RuntimeError, "Capacity lost"):
                    run.prepare(True, None, True)
            refused.assert_called_once_with("new-claim")
            self.assertFalse(run.claimed)
            self.assertFalse(run.lock.exists())
            self.assertFalse(run.record.exists())
            self.assertEqual(stopped, json.loads(slot.read_bytes()))

    def test_complete_review_envelope_including_target_is_pinned(self):
        from hashlib import sha256
        from run_selected_settings_export_ldplayer import require_review_envelope

        original = b'{"target":{"mode":"released"}}'
        seal = sha256(original).hexdigest()
        self.assertEqual({"target": {"mode": "released"}}, require_review_envelope(original, seal))
        with self.assertRaisesRegex(RuntimeError, "review envelope"):
            require_review_envelope(original.replace(b"released", b"fresh"), seal)

    def test_retained_uninstalled_package_blocks_first_install(self):
        from run_selected_settings_export_ldplayer import require_package_baseline

        probe = Mock(return_value="")
        require_package_baseline(probe)
        probe.assert_called_once_with("shell", "pm", "list", "packages", "--user", "0", "-u", "app.pristinepage.debug")
        probe.return_value = "package:app.pristinepage.debug\n"
        with self.assertRaisesRegex(RuntimeError, "retained package state"):
            require_package_baseline(probe)

    def test_copy_reservation_does_not_admit_a_later_low_disk_state(self):
        from types import SimpleNamespace
        from run_selected_settings_export_ldplayer import require_capacity

        floor = 13 * 1024**3
        with patch("run_selected_settings_export_ldplayer.shutil.disk_usage", side_effect=[
                SimpleNamespace(free=floor + 100), SimpleNamespace(free=floor + 100),
                SimpleNamespace(free=floor - 1), SimpleNamespace(free=floor + 100)]):
            require_capacity(("worktree", "vms"), [], 13, extra=100)
            with self.assertRaisesRegex(RuntimeError, "disk headroom"):
                require_capacity(("worktree", "vms"), [], 13)

    def test_review_requires_the_exact_checkout_target_and_live_pool(self):
        import run_selected_settings_export_ldplayer as runner

        guest = "agent-pristinepage-tree-0123456789ab"
        previous = "agent-pristinepage-tree-123456789abc"
        pool = dict(generation="1" * 36, sha256="2" * 64, guests=[{"name": previous}])
        reuse = dict(mode="fresh", guest=guest, generation=pool["generation"], poolSha256=pool["sha256"],
                     dispositions={previous: "Retained Move test state"})
        runner.require_reviewed_target(reuse, guest, pool)
        for modified in (dict(reuse, guest=previous), dict(reuse, poolSha256="0" * 64), dict(reuse, dispositions={}),
                         dict(reuse, dispositions={previous: "compatible"})):
            with self.subTest(modified=modified), self.assertRaises(RuntimeError):
                runner.require_reviewed_target(modified, guest, pool)
        released = {"name": previous, "release": dict(api=28, owner=None, state="stopped-released",
                    generation="3" * 36, shutdown_verified=True, purpose="pristinepage-library-app-tree",
                    keep_running=False, handoff_to=None, radio_recovery_required=False)}
        prior_pool = dict(pool, guests=[released])
        reuse = dict(mode="released", guest=previous, generation=pool["generation"], poolSha256=pool["sha256"],
                     priorGeneration=released["release"]["generation"])
        self.assertEqual("released", runner.require_reviewed_target(reuse, previous, prior_pool))
        for observed in (dict(prior_pool, guests=[]), dict(prior_pool, guests=[dict(released, release=dict(released["release"], owner="new"))])):
            with self.subTest(observed=observed), self.assertRaises(RuntimeError):
                runner.require_reviewed_target(reuse, previous, observed)

    def test_two_fresh_roots_are_needed_before_entering_the_writer(self):
        import run_selected_settings_export_ldplayer as runner

        run, adb, check, fixture, inventory, storage = (Mock() for _ in range(6))
        source = "PristinePage-tree-0123456789ab"
        target = "PristinePage-tree-123456789abc"
        with patch.object(runner, "ensure_guest_documents", return_value="8:16"), \
                patch.object(runner, "require_guest_documents", return_value="8:16") as documents, \
                patch.object(runner.c, "stage_synthetic_files") as stage, \
                patch.object(runner, "exercise_selected_settings_export") as witness:
            runner.exercise_on_installed_pair(run, adb, check, storage, fixture, inventory, source, target)
            stage.assert_called_once_with(adb, fixture, "/sdcard/Documents/" + source, inventory)
            adb.assert_called_once_with("shell", "mkdir", "/sdcard/Documents/" + target)
            passed = witness.call_args.args
            self.assertEqual((run, adb, storage, fixture, inventory, source, target), passed[:2] + passed[3:])
            passed[2]()
            documents.return_value = "8:17"
            with self.assertRaisesRegex(RuntimeError, "Documents directory changed"):
                passed[2]()
            documents.return_value = "8:16"
            adb.side_effect = RuntimeError("already exists")
            with self.assertRaisesRegex(RuntimeError, "already exists"):
                runner.exercise_on_installed_pair(run, adb, check, storage, fixture, inventory, source, target)
            self.assertEqual(witness.call_count, 1)
            with self.assertRaises(RuntimeError):
                runner.exercise_on_installed_pair(run, adb, check, storage, fixture, inventory, source, source)
            self.assertEqual(stage.call_count, 2)


if __name__ == "__main__":
    unittest.main()
