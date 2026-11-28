import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from run_default_settings_import_ldplayer import (
    CASE, c, default_import_command, fresh_allocator, is_exact_fresh_allocation, observe_source, read_pool_before_admission,
    require_exact_stopped_registration, write_inputs,
)


FOLDER = "PristinePage-tree-aabbccddeeff"
DIGEST = "f" * 64
SOURCE = "/sdcard/Documents/PristinePage-tree-aabbccddeeff/Library-Left-aabbccddeeff"
LOCATIONS = {"objects": [DIGEST], "catalogs": ["aaaaaaaa-aaaa-4aaa-8aaa-000000000003.sqlite"],
             "generations": ["aaaaaaaa-aaaa-4aaa-8aaa-000000000003.complete"]}
INVENTORY = {f"{namespace}/{leaf}": DIGEST for namespace, names in LOCATIONS.items() for leaf in names}


class DefaultSettingsImportJourneyTest(unittest.TestCase):
    def test_nonzero_add_recovers_only_its_unique_new_stopped_registration(self):
        prior = [["3", "retained", "0", "0", "0", "-1", "-1"]]
        new = ["4", "fresh", "0", "0", "0", "-1", "-1"]
        self.assertEqual(4, require_exact_stopped_registration(prior, [*prior, new], "fresh", 4))
        for rows, code in ((prior, 4), ([*prior, new], 3), ([new], 4), ([*prior, new, new], 4),
                           ([*prior, [*new[:4], "1", "12", "13"]], 4)):
            with self.subTest(rows=rows, code=code), self.assertRaises(RuntimeError):
                require_exact_stopped_registration(prior, rows, "fresh", code)

    def test_fresh_allocator_allows_observed_add_status_but_uses_the_shared_registration_checks(self):
        with patch.object(c, "run_type", return_value="shared allocator") as allocator:
            self.assertEqual("shared allocator", fresh_allocator({"COORD": "fixture"}))
        self.assertEqual(16, allocator.call_args.kwargs["fresh_disk_floor_gib"])
        self.assertIn(3, allocator.call_args.kwargs["add_statuses"])
        self.assertNotIn(4, allocator.call_args.kwargs["add_statuses"])

    @unittest.skipUnless(os.name == "nt", "Uses the Windows LDPlayer allocator constructor without executing a console command")
    def test_exact_shared_allocator_reads_pool_before_review_without_reusing_the_runner_transcript(self):
        home = Path(os.environ["LOCALAPPDATA"]) / "Temp/opencode"
        with TemporaryDirectory(dir=home, prefix="pristinepage-default-admission-") as scratch:
            raw = Path(scratch)
            ns = c.load_allocator(c.ROOT, "inventory-only", raw, "default-import-host-regression")
            ns["COORD"] = raw
            ns["PickerAdapterRun"].__init__.__globals__["COORD"] = raw
            label = "picker-adapter-default-folder-import-001122334455"
            (raw / "allocation-owner.json").write_text(json.dumps({"state": "released", "generation": "aaaaaaaa-aaaa-4aaa-8aaa-000000000003"}))
            guest = "agent-pristinepage-tree-aabbccddeeff"
            record = raw / (guest + ".json")
            safe = dict(state="stopped-released", purpose="portability", owner=None, shutdown_verified=True, keep_running=False, handoff_to=None)
            record.write_text(json.dumps(safe))
            base = c.run_type(ns)
            with patch.object(base, "command", side_effect=lambda argv: f"1,{guest},0,0,0,-1,-1\n"):
                pool = read_pool_before_admission(ns, base, raw, label)
            self.assertEqual(guest, pool["guests"][0]["name"])
            self.assertTrue(pool["guests"][0]["release"]["shutdown_verified"])
            self.assertNotEqual(label, pool["inventoryPrefix"])
            self.assertFalse((raw / f"{label}-commands.jsonl").exists())
            write_inputs(raw, label, {"inventoryPrefix": pool["inventoryPrefix"], "source": "verified"})
            execution = base(label, None, 0)
            self.assertEqual("verified", execution.input["source"])
            self.assertNotEqual(execution.transcript, raw / f"{pool['inventoryPrefix']}-commands.jsonl")
            record.write_text(json.dumps(dict(safe, keep_running=True)))
            with patch.object(base, "command", side_effect=lambda argv: f"1,{guest},0,0,0,-1,-1\n"):
                changed = read_pool_before_admission(ns, base, raw, label + "-next")
            self.assertNotEqual(pool["sha256"], changed["sha256"])

    def test_only_the_independently_named_new_guest_can_spend_provisioning(self):
        console = r"C:\LDPlayer\LDPlayer9\ldconsole.exe"
        guest = "agent-pristinepage-tree-aabbccddeeff"
        self.assertTrue(is_exact_fresh_allocation([console, "add", "--name", guest], console, guest))
        for command in ([console, "list2"], [console, "add", "--name", guest + "-other"],
                        [console, "copy", "--name", guest], ["other", "add", "--name", guest]):
            self.assertFalse(is_exact_fresh_allocation(command, console, guest))

    def test_fresh_default_command_names_one_real_settings_journey_and_exact_original(self):
        expected = ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                    "-e", "libraryFixtureFolder", FOLDER, "-e", "libraryFixtureOriginal", DIGEST,
                    "-e", "libraryFixtureOriginalBytes", "70106", "-e", "libraryDefaultImportFreshSeed", "1", c.RUNNER)
        self.assertEqual(expected, default_import_command(FOLDER, DIGEST, 70106))
        for folder, digest, extent in (("../Documents", DIGEST, 1), (FOLDER, DIGEST.upper(), 1),
                                        (FOLDER, DIGEST, True), (FOLDER, DIGEST, 0)):
            with self.subTest(folder=folder, extent=extent), self.assertRaises((ValueError, RuntimeError)):
                default_import_command(folder, digest, extent)

    def test_independent_source_readback_rejects_mutation_or_replacement_of_a_managed_leaf(self):
        def fake_adb(*args, **_):
            path = args[-1]
            if args[:4] == ("shell", "ls", "-A", "-1"):
                if path == SOURCE:
                    return "catalogs\ngenerations\nobjects\n"
                if path == SOURCE.rsplit("/", 1)[0]:
                    return "Library-Left-aabbccddeeff\n"
                return "\n".join(LOCATIONS[path.rsplit("/", 1)[-1]]) + "\n"
            if args[:2] == ("shell", "stat"):
                inode = 12 if path == SOURCE else 13 + len(path)
                kind = "directory" if path.rsplit("/", 1)[-1] in ("catalogs", "generations", "objects") or path == SOURCE else "regular file"
                return f"{kind}:1:{inode}\n"
            if args[:2] == ("shell", "sha256sum"):
                return f"{DIGEST}  {path}\n"
            self.fail(f"Unexpected or mutating command: {args}")

        snapshot = observe_source(fake_adb, FOLDER, INVENTORY)
        self.assertEqual("directory:1:12", snapshot["."])
        for operation, changed in (("stat", "regular file:1:999"), ("sha256sum", "e" * 64)):
            def substitute(*args, **kwargs):
                if args[1] == operation and args[-1] == f"{SOURCE}/objects/{DIGEST}":
                    return changed + (f"  {args[-1]}\n" if operation == "sha256sum" else "\n")
                return fake_adb(*args, **kwargs)

            with self.subTest(operation=operation):
                if operation == "sha256sum":
                    with self.assertRaises(RuntimeError):
                        observe_source(substitute, FOLDER, INVENTORY)
                else:
                    self.assertNotEqual(snapshot, observe_source(substitute, FOLDER, INVENTORY))
