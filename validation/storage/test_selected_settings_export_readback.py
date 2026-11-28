"""Host-only controls for verifying a real Selected Settings export receipt independently."""
from hashlib import sha256
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tempfile
import unittest
from contextlib import closing
from unittest.mock import Mock, patch

from make_library_folder_picker_fixture import GENERATION, make_fixture, synthetic_scan
from selected_settings_export_readback import (
    CASE, exercise_selected_settings_export, observe_backup_child, require_source_grant_delta, selected_settings_export_command,
    verify_saved_projection, verify_selected_receipt,
)


def digest(text):
    return sha256(text.encode("ascii")).hexdigest()


def record(*fields):
    return "\n".join(fields) + "\n"


def sealed(*fields):
    body = record(*fields)
    return body + record(digest(body))


class SelectedSettingsExportReadbackTest(unittest.TestCase):
    def setUp(self):
        self.source, self.destination = "PristinePage-tree-123456789abc", "PristinePage-tree-23456789abcd"
        self.source_id, self.source_generation, self.source_grant, self.operation, self.backup_id, self.generation = (
            f"aaaaaaaa-aaaa-4aaa-8aaa-{i:012d}" for i in range(1, 7)
        )
        prefix = "content://com.android.externalstorage.documents/tree/home%3A"
        source_marker = record("pristinepage-library-v1", self.source_id, self.source_generation, "-", "8", "4096", "a" * 64)
        grant = sealed("pristinepage-library-grant-v1", self.source_grant, "3", prefix + self.source)
        verification = digest(grant + source_marker)
        pointer = sealed("pristinepage-active-library-v2", self.source_id, "4", self.source_grant, self.source_generation, verification)
        target = sealed("pristinepage-library-grant-v1", self.operation, "3", prefix + self.destination)
        backup_marker = record("pristinepage-library-v1", self.backup_id, self.generation, "-", "8", "8192", "b" * 64)
        intent = sealed("pristinepage-selected-library-export-intent-v1", self.operation, self.source_id, "4", "8", "22",
                        *target.splitlines(), *backup_marker.splitlines(), self.source_grant, self.source_generation, verification, "c" * 64)
        self.input = dict(source=self.source, destination=self.destination, operation=self.operation,
                          pointer=pointer, source_grant=grant, source_marker=source_marker,
                          intent=intent, completion=record("pristinepage-selected-library-export-complete-v1", self.operation, digest(intent)))

    def test_exact_selected_envelope_yields_only_the_new_generation(self):
        observed = verify_selected_receipt(**self.input)
        self.assertEqual((self.backup_id, self.generation, 8192, "b" * 64), observed)

    def test_selected_source_verification_must_exist_and_match_the_granted_marker(self):
        from selected_settings_export_readback import observe_selected_source_verification

        path = f"files/library-settings/folder-verifications/{self.source_grant}-{self.source_generation}"
        marker = self.input["source_marker"]
        proof = {"sha256": digest(marker), "node": ("8", "44", str(len(marker)), "1", "1")}
        private = Mock()
        with patch("selected_settings_export_readback.checks.read_stable_move_leaf", return_value=(marker, proof)) as read:
            self.assertEqual((path, proof), observe_selected_source_verification(private, self.input["pointer"], marker))
            read.assert_called_once_with(private, path, 256)
            read.return_value = (marker.replace("4096", "8192"), proof)
            with self.assertRaisesRegex(RuntimeError, "source generation verification"):
                observe_selected_source_verification(private, self.input["pointer"], marker)
            read.side_effect = RuntimeError("No exact verification node")
            with self.assertRaisesRegex(RuntimeError, "No exact verification node"):
                observe_selected_source_verification(private, self.input["pointer"], marker)

    def test_uncertain_writer_is_not_cleaned_up_or_read_back_until_same_boot_exit_is_proved(self):
        from selected_settings_export_readback import run_selected_export_witness

        for prove_exit, same_boot in ((False, True), (True, True), (True, False)):
            events = []
            run = Mock()
            run.writer_may_be_active = False
            require_current = lambda: events.append("identity")
            preserve = lambda: events.append("readback")

            def adb(*args, **options):
                if args == ("shell", "settings", "get", "global", "boot_count"):
                    return "24\n" if same_boot or "writer" not in events else "25\n"
                self.assertEqual(selected_settings_export_command(self.source, self.destination), args)
                self.assertTrue(run.writer_may_be_active)
                self.assertGreaterEqual(options["timeout"], 240)
                events.append("writer")
                raise subprocess.TimeoutExpired(args, options["timeout"])

            def await_exit(_run, _adb, pid, boot, _evidence):
                self.assertIsNone(pid)
                self.assertTrue(run.writer_may_be_active)
                boot()
                events.append("exit-probe")
                if not prove_exit:
                    raise RuntimeError("Still running")

            with self.subTest(prove_exit=prove_exit, same_boot=same_boot), \
                    patch("selected_settings_export_readback.await_writer_exit_with_evidence", side_effect=await_exit), \
                    self.assertRaises(subprocess.TimeoutExpired):
                run_selected_export_witness(run, adb, require_current,
                                            selected_settings_export_command(self.source, self.destination), preserve)
            self.assertEqual(not (prove_exit and same_boot), run.writer_may_be_active)
            self.assertEqual(["writer"] + (["exit-probe"] if same_boot else []) + (["readback"] if prove_exit and same_boot else []),
                             [event for event in events if event != "identity"])
            self.assertTrue(any(call.args[1].get("replayPermitted") is False for call in run.save.call_args_list))

    def test_independently_resealed_wrong_source_or_destination_does_not_admit(self):
        for field, invalid in ((4, "-1"), (9, "content://com.android.externalstorage.documents/tree/home%3A" + self.source),
                               (18, self.operation), (19, self.generation), (20, "f" * 64)):
            with self.subTest(field=field), self.assertRaises((ValueError, RuntimeError)):
                fields = self.input["intent"].splitlines()[:-1]
                fields[field] = invalid
                if field == 9:
                    fields[10] = digest(record(*fields[6:10]))
                intent = sealed(*fields)
                completion = record("pristinepage-selected-library-export-complete-v1", self.operation, digest(intent))
                verify_selected_receipt(**(self.input | dict(intent=intent, completion=completion)))

    def test_default_or_changed_completion_cannot_admit_the_typed_intent(self):
        for final in (self.input["completion"].replace("selected-library-export-complete-v1", "library-export-complete-v2"),
                      self.input["completion"].replace(self.operation, self.source_grant), ""):
            with self.subTest(final=final), self.assertRaises((ValueError, RuntimeError)):
                verify_selected_receipt(**(self.input | dict(completion=final)))

    def test_native_command_only_targets_the_exact_writer_and_disjoint_synthetic_inputs(self):
        command = selected_settings_export_command(self.source, self.destination)
        self.assertEqual(("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                          "-e", "libraryFixtureFolder", self.destination,
                          "-e", "librarySelectedBackupSourceFolder", self.source), command[:-1])
        for destination in (self.source, self.source + "/child", "../Documents", self.destination + "\n"):
            with self.subTest(destination=destination), self.assertRaises(RuntimeError):
                selected_settings_export_command(self.source, destination)

    def test_api_28_grant_readback_uses_provider_package_not_content_authority(self):
        old = ("retained", True, "com.android.externalstorage", 1, 1)
        source = ("exact-source-tree", True, "com.android.externalstorage", 3, 2)
        require_source_grant_delta((old,), (old, source), "exact-source-tree")
        for current in ((source,), (old, (*source[:2], "com.android.externalstorage.documents", 3, 2)),
                        (old, source, ("destination", *source[1:]))):
            with self.subTest(current=current), self.assertRaisesRegex(RuntimeError, "exact source grant"):
                require_source_grant_delta((old,), current, "exact-source-tree")

    def test_later_child_observation_cannot_substitute_its_destination_parent(self):
        from selected_settings_export_readback import verify_destination_parent

        parent = f"/sdcard/Documents/{self.destination}"
        verify_destination_parent(self.destination, {"directories": {parent: "directory:8:22"}}, "directory:8:22")
        with self.assertRaisesRegex(RuntimeError, "pre-writer destination"):
            verify_destination_parent(self.destination, {"directories": {parent: "directory:8:27"}}, "directory:8:22")

    def test_every_exact_published_leaf_has_one_bound_spend(self):
        from selected_settings_export_readback import require_selected_backup_spends

        obj = "a" * 64
        expected = {f"objects/{obj}": (obj, 100, ("8", "17")), f"catalogs/{self.generation}.sqlite": ("b" * 64, 512, ("8", "18")),
                    f"generations/{self.generation}.complete": ("c" * 64, 160, ("8", "19"))}
        parents = {"objects": "4e046b0ebf62cedfeb3b0f586c785ab54006e70b534a2b8a432e9f2566643a7a",
                   "catalogs": "0ed869cc03e6072d6974545dff20cac534678ba457e4817079ee5044b54f65b2",
                   "generations": "d908b74d1c27e3a7e33d78ff2e96bfd75fad512535d3674347cb7531893cbc7a"}
        parent = f"/sdcard/Documents/{self.destination}"
        root = f"{parent}/PristinePage-backup-{self.generation}"
        directories = {parent: "directory:8:22", root: "directory:8:23"} | {
            f"{root}/{name}": f"directory:8:{node}" for name, node in
            (("catalogs", 24), ("generations", 25), ("objects", 26), ("staging", 27))}
        destination_tree = "content://com.android.externalstorage.documents/tree/home%3A" + self.destination
        records = {}
        for path, (hash_value, size, node) in expected.items():
            key = digest(path)
            records[key + ".spent"] = record("pristinepage-library-move-spent-v1", key, parents[path.split("/")[0]],
                                             ":".join(node), hash_value, str(size))
        require_selected_backup_spends(records, expected, destination_tree, parent, root, directories)
        for refused in ({}, {key: value for key, value in records.items() if not value.endswith("160\n")},
                        {key: value.replace("8:17", "8:99") for key, value in records.items()},
                        {key: value.replace("512\n", "513\n") for key, value in records.items()},
                        {key: value.replace(parents["objects"], parents["catalogs"]) for key, value in records.items()}):
            with self.subTest(refused=refused), self.assertRaisesRegex(RuntimeError, "exact publication spend"):
                require_selected_backup_spends(refused, expected, destination_tree, parent, root, directories)
        for tree, seen in ((destination_tree.replace("home%3A", "primary%3ADocuments%2F"), directories),
                           (destination_tree, directories | {f"{root}/staging": "directory:8:99"})):
            with self.subTest(tree=tree, seen=seen), self.assertRaisesRegex(RuntimeError, "exact publication spend"):
                require_selected_backup_spends(records, expected, tree, parent, root, seen)

    def test_closed_child_readback_distinguishes_an_identical_replacement_original(self):
        with tempfile.TemporaryDirectory(prefix="selected-backup-child-") as temporary:
            parent = Path(temporary) / "destination"
            parent.mkdir()
            fixture = parent / f"PristinePage-backup-{GENERATION}"
            make_fixture(fixture, with_scan=True)
            (fixture / "staging").mkdir()
            marker = fixture / "generations" / f"{GENERATION}.complete"
            _, library, generation, _, _, extent, catalog_hash = marker.read_text("ascii").splitlines()
            name = synthetic_scan()[0]
            original = fixture / "objects" / name
            prefix = f"/sdcard/Documents/{self.destination}"

            def adb(*args):
                self.assertEqual("shell", args[0])
                path = parent / args[-1].removeprefix(prefix).lstrip("/")
                if args[1:4] == ("ls", "-A", "-1"):
                    return "".join(entry.name + "\n" for entry in path.iterdir())
                if args[1:3] == ("stat", "-c"):
                    stat = path.stat()
                    if args[3] == "%F:%d:%i":
                        return f"directory:{stat.st_dev}:{stat.st_ino}\n"
                    return f"regular file:{stat.st_dev}:{stat.st_ino}:{stat.st_size}:1:1\n"
                if args[1] == "sha256sum":
                    return f"{sha256(path.read_bytes()).hexdigest()}  {args[-1]}\n"
                if args[1] == "head":
                    return path.read_text("ascii")
                self.fail(f"Unexpected readback: {args}")

            receipt = library, generation, int(extent), catalog_hash
            before = observe_backup_child(adb, self.destination, receipt)
            outside = parent.parent / "retained-original"
            original.rename(outside)
            shutil.copyfile(outside, original)
            self.assertFalse(original.samefile(outside))
            self.assertEqual(outside.read_bytes(), original.read_bytes())
            after = observe_backup_child(adb, self.destination, receipt)
            self.assertEqual(before["originals"], after["originals"])
            self.assertNotEqual(before, after)

    def test_nonempty_destination_cannot_spend_or_launch_the_selected_writer(self):
        source = f"/sdcard/Documents/{self.source}"
        target = f"/sdcard/Documents/{self.destination}"
        inventory = {
            f"catalogs/{self.source_generation}.sqlite": "a" * 64,
            f"generations/{self.source_generation}.complete": "b" * 64,
            f"objects/{'c' * 64}": "c" * 64,
        }
        checked = []

        def adb(*args, **_options):
            checked.append(args)
            if args[0] != "shell" or args[1:3] == ("am", "instrument"):
                self.fail("An inadmissible witness reached a guest mutation")
            if len(args) == 2:
                if "ps -A -o PID,NAME" in args[1]:
                    return "selected-processes-absent:package\n"
                if "dumpsys " in args[1]:
                    return "ACTIVITY MANAGER URI PERMISSIONS (dumpsys activity permissions)\n  (nothing)\n----------------\n"
            if args[1:4] == ("ls", "-A", "-1"):
                leaf = args[4]
                if leaf == source:
                    return "catalogs\ngenerations\nobjects\n"
                if leaf == target:
                    return "existing-file\n"
                ns = leaf.rsplit("/", 1)[-1]
                return "".join(key.split("/")[1] + "\n" for key in inventory if key.startswith(ns + "/"))
            if args[1:3] == ("stat", "-c"):
                leaf = args[4]
                if args[3] == "%F:%d:%i":
                    inode = {target: 33, source: 22, f"{source}/catalogs": 23, f"{source}/generations": 24, f"{source}/objects": 25}[leaf]
                    return f"directory:8:{inode}\n"
                return "regular file:8:44:512:1:1\n"
            if args[1] == "sha256sum":
                leaf = args[2]
                return f"{inventory[leaf.removeprefix(source + '/')]}  {leaf}\n"
            self.fail(f"Unexpected observation {args!r}")

        class NoSpend:
            def path(self, _):
                raise AssertionError("Ineligible witness should not leave run outputs")

        with self.assertRaisesRegex(RuntimeError, "fresh empty non-aliased"):
            exercise_selected_settings_export(NoSpend(), adb, lambda: None, None, None, inventory, self.source, self.destination)
        self.assertIn(("shell", "ls", "-A", "-1", target), checked)

    @unittest.skipUnless(shutil.which("sqlite3"), "Existing FTS4-capable CLI is unavailable")
    def test_exact_saved_projection_detects_an_independently_changed_title_and_original_inventory(self):
        with tempfile.TemporaryDirectory(prefix="selected-backup-projection-") as temporary:
            root = Path(temporary)
            make_fixture(root / "source", with_scan=True)
            make_fixture(root / "changed", with_scan=True, title="Synthetic changed catalog")
            before = root / "source" / "catalogs" / f"{GENERATION}.sqlite"
            catalog = root / "changed" / "catalogs" / f"{GENERATION}.sqlite"
            name, original, _ = synthetic_scan()
            verify_saved_projection(before, before, {name: len(original)})
            with self.assertRaisesRegex(RuntimeError, "lost or changed saved catalog rows"):
                verify_saved_projection(before, catalog, {name: len(original)})
            with self.assertRaisesRegex(RuntimeError, "independently verified originals"):
                verify_saved_projection(before, before, {name: len(original) + 1})
            cloned = root / "bounded.sqlite"
            shutil.copyfile(before, cloned)
            with closing(sqlite3.connect(cloned)) as db:
                db.execute("UPDATE SourceBlob SET sourceCount=99")
                db.commit()
            verify_saved_projection(before, cloned, {name: len(original)})
            for modify in ("PRAGMA user_version=7", "UPDATE room_master_table SET identity_hash='0123456789ab0123456789ab01234567'",
                           "CREATE INDEX extra_selected_witness ON Document(documentRevision)"):
                shutil.copyfile(before, cloned)
                with closing(sqlite3.connect(cloned)) as db:
                    db.execute(modify)
                    db.commit()
                with self.subTest(modify=modify), self.assertRaisesRegex(RuntimeError, "portable SQLite schema"):
                    verify_saved_projection(before, cloned, {name: len(original)})


if __name__ == "__main__":
    unittest.main()
