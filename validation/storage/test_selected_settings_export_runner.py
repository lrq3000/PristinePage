"""Host controls for one-shot Selected Export allocation and fixture routing."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch


class SelectedSettingsExportRunnerTest(unittest.TestCase):
    def test_ended_registration_requires_the_spent_claim_and_exact_apk_review(self):
        from hashlib import sha256
        import run_selected_settings_export_ldplayer as runner

        guest = "agent-pristinepage-tree-abcdef123456"
        generation = "4fc39104-7ebd-4d9d-9845-288a9aef198a"
        prior_pool = {"generation": "41d60c56-a6f1-4d6b-832f-fb9ce14f03fe", "sha256": "c" * 64, "guests": []}
        original = {"source": "a" * 40, "receiptSha256": "b" * 64, "sha256": {"app": "d" * 64, "test": "e" * 64},
                    "target": {"mode": "fresh", "guest": guest, "generation": prior_pool["generation"],
                               "poolSha256": prior_pool["sha256"], "dispositions": {}}}
        with TemporaryDirectory(prefix="selected-export-evidence-") as temporary:
            storage = Path(temporary).resolve()
            console = storage / "ldconsole.exe"
            prior = storage / "picker-adapter-selected-settings-export-0123456789ab"
            prior.mkdir()

            def persist(path, document):
                content = json.dumps(document).encode("ascii")
                path.write_bytes(content)
                return sha256(content).hexdigest()

            old_review = persist(storage / runner.REVIEW, original)
            trace = prior / f"{prior.name}-commands.jsonl"
            lines = [{"argv": argv, "exit": status, "stdout": "", "stderr": ""} for argv, status in (
                ([str(console), "list2"], 0),
                (["pwsh", "-NoProfile", "-Command", "(Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory"], 0),
                ([str(storage / "adb.exe"), "version"], 0),
                ([str(console), "add", "--name", guest], 5))]
            commands = "".join(json.dumps(line) + "\n" for line in lines).encode("ascii")
            trace.write_bytes(commands)
            inputs = persist(prior / f"{prior.name}-artifacts.json",
                             {"review": original, "reviewSha256": old_review, "pool": prior_pool})
            spend = storage / f"settings-retry-spent-{runner.ADMISSION}.json"
            spend_fields = {"guest": guest, "generation": generation, "receiptSha256": original["receiptSha256"],
                            "reviewSha256": old_review, "mode": "fresh"}
            spend_digest = persist(spend, spend_fields)
            target = {"guest": guest, "generation": generation, "run": prior.name, "traceSha256": sha256(commands).hexdigest(),
                      "inputsSha256": inputs, "originalReviewSha256": old_review, "originalSpendSha256": spend_digest,
                      "registrationFiles": {}, "mode": "registration-recovery"}
            review = original | {"target": target}
            observe = lambda verdict: runner.require_recovery_evidence(storage, console, guest, verdict)
            self.assertEqual((prior, prior_pool, [], 5), observe(review))
            with self.assertRaisesRegex(RuntimeError, "not bound"):
                observe(review | {"sha256": {"app": "0" * 64, "test": "e" * 64}})
            rewritten = persist(spend, spend_fields | {"generation": prior_pool["generation"]})
            with self.assertRaisesRegex(RuntimeError, "not bound"):
                observe(review | {"target": target | {"originalSpendSha256": rewritten}})

    def test_registration_recovery_refuses_an_add_that_did_not_end_before_launch(self):
        import run_selected_settings_export_ldplayer as runner

        console = Path("C:/isolated/ldconsole.exe")
        guest = "agent-pristinepage-tree-abcdef123456"
        roster = "0,other,0,0,0,-1,-1,1280,720,240\n"
        before = {"argv": [str(console), "list2"], "exit": 0, "stdout": roster, "stderr": ""}
        ram = {"argv": ["pwsh", "-NoProfile", "-Command",
                        "(Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory"],
               "exit": 0, "stdout": "28562428\n", "stderr": ""}
        protocol = {"argv": [str(console.parent / "adb.exe"), "version"], "exit": 0, "stdout": "Android Debug Bridge version 1.0.41\n", "stderr": ""}
        add = {"argv": [str(console), "add", "--name", guest], "exit": 5, "stdout": "", "stderr": ""}
        trace = [before, ram, protocol, add]
        parse = lambda commands: runner.require_ended_registration_add(commands, console, guest)
        self.assertEqual(([["0", "other", "0", "0", "0", "-1", "-1", "1280", "720", "240"]], 5), parse(trace))
        for commands in (trace[:-1], trace + [{"argv": [str(console), "launch", "--index", "5"], "exit": 0}],
                         [*trace[:-1], {"argv": add["argv"], "timeout": 95}],
                         [before, ram, protocol, add | {"argv": [str(console), "add", "--name", "other"]}]):
            with self.subTest(commands=commands), self.assertRaisesRegex(RuntimeError, "ended.*add"):
                parse(commands)

    def test_recovery_requires_the_unique_stopped_registration_and_reviewed_disk_bytes(self):
        from hashlib import sha256
        import run_selected_settings_export_ldplayer as runner

        guest = "agent-pristinepage-tree-abcdef123456"
        with TemporaryDirectory(prefix="selected-export-registration-") as temporary:
            installation = Path(temporary).resolve()
            vm = installation / "vms"
            (vm / "config").mkdir(parents=True)
            (vm / "leidian5").mkdir()
            config = vm / "config/leidian5.config"
            config.write_text(json.dumps({"statusSettings.playerName": guest}), encoding="ascii")
            data, sdcard = (vm / "leidian5" / name for name in ("data.vmdk", "sdcard.vmdk"))
            data.write_bytes(b"data")
            sdcard.write_bytes(b"sdcard")
            pins = {path.name: sha256(path.read_bytes()).hexdigest() for path in (config, data, sdcard)}
            before = [["0", "other", "0", "0", "0", "-1", "-1", "1280", "720", "240"]]
            added = ["5", guest, "0", "0", "0", "-1", "-1", "1280", "720", "240"]
            confirm = lambda after: runner.require_recovered_registration(before, after, guest, 5, installation, pins)
            self.assertEqual(5, confirm([*before, added]))
            with self.assertRaises(RuntimeError):
                confirm([["0", "other", "0", "0", "1", "123", "124", "1280", "720", "240"], added])
            with self.assertRaises(RuntimeError):
                confirm([*before, ["4", *added[1:]]])
            with self.assertRaises(RuntimeError):
                confirm([*before, [*added[:5], "123", *added[6:]]])
            data.write_bytes(b"DATA")
            with self.assertRaisesRegex(RuntimeError, "registration files changed"):
                confirm([*before, added])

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
