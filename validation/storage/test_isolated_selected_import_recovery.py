from contextlib import closing
from hashlib import sha256
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from make_library_folder_picker_fixture import GENERATION, make_fixture, synthetic_scan
from run_library_folder_picker_ldplayer import APP, TEST, move_pointer
from run_isolated_selected_import_recovery_ldplayer import (
    CASE, new_package_starts, require_cutover, require_instrumentation_start, run_observed_import, verify_descriptor_proof,
    exercise_cold_import, observe_recovered_import, package_starts, selected_pending_pointer_leaf, verify_cold_import_transition,
    verify_exact_histories,
)


class IsolatedSelectedImportRecoveryTest(unittest.TestCase):
    def test_cold_import_reserves_inventory_space_before_staging(self):
        folder = "PristinePage-tree-123456abcdef"
        grants = [(f"content://fixture.documents/tree/{index}", True, "fixture.documents", 3, index + 1)
                  for index in range(8)]
        with TemporaryDirectory() as scratch:
            raw = Path(scratch)
            with patch("run_isolated_selected_import_recovery_ldplayer.c.read_app_persisted_grants", return_value=tuple(grants)):
                with self.assertRaisesRegex(RuntimeError, "spare slot"):
                    exercise_cold_import(SimpleNamespace(raw=raw), None, lambda *_: self.fail("The saturated writer reached the guest"),
                                         None, "11", folder, None, None, None, None)
            self.assertEqual([], list(raw.iterdir()))

    def test_cold_import_observer_requires_valid_default_origin_before_checking_attempts(self):
        folder = "PristinePage-tree-123456abcdef"
        uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2F" + folder + "%2FLibrary-Left-123456abcdef"
        library = "10000000-0000-4000-8000-000000000001"
        child_id = "30000000-0000-4000-8000-000000000001"
        grant_id = "40000000-0000-4000-8000-000000000001"
        base = f"pristinepage-library-v1\n{library}\n{GENERATION}\n-\n8\n512\n{'a' * 64}\n"
        child = f"pristinepage-library-v1\n{library}\n{child_id}\n{GENERATION}\n8\n512\n{'b' * 64}\n"
        body = f"pristinepage-library-grant-v1\n{grant_id}\n3\n{uri}\n"
        grant = body + sha256(body.encode()).hexdigest() + "\n"
        stage = ".active-library-12.pending"

        def leaf(_command, path, _maximum, **_kwargs):
            name = path.rsplit("/", 1)[1]
            item = {"active-library": move_pointer(base, 2, grant), grant_id: grant,
                    f"{grant_id}-{GENERATION}": base, f"{grant_id}-{child_id}": child,
                    stage: move_pointer(child, 3, grant), "default-origin": "malformed\n"}[name]
            return item, {"node": ("1", "2" if name == stage else "3")}

        def private(*args):
            self.assertTrue(args[-1].endswith("/library-settings"), "A malformed Default origin reached the attempt observer")
            return f"active-library\ndefault-origin\nfolder-grants\nfolder-verifications\n{stage}\n"

        module = "run_isolated_selected_import_recovery_ldplayer"
        with patch(f"{module}.c.read_stable_move_leaf", side_effect=leaf), patch(
            f"{module}.c.observe_move_folders", return_value={"destination_marker": base, "child_marker": child},
        ):
            with self.assertRaisesRegex(RuntimeError, "Default origin"):
                observe_recovered_import(None, None, private, folder, None, None, None, None,
                                         pending_operation=child_id, cold=True)

    def test_cold_settings_inventory_requires_one_exact_interrupted_pointer_stage(self):
        issuing = {"active-library", "default-origin", "folder-grants", "folder-verifications"}
        stage = ".active-library-15101122222222222222.pending"
        self.assertEqual(stage, selected_pending_pointer_leaf(issuing | {stage}))
        for leaves in (issuing, issuing | {stage, ".active-library-2.pending"}, issuing | {stage, "unexpected"}):
            with self.subTest(inventory=leaves), self.assertRaisesRegex(RuntimeError, "selection records"):
                selected_pending_pointer_leaf(leaves)

    def test_terminal_import_checks_the_exact_pid_through_the_shared_process_probe(self):
        with TemporaryDirectory() as scratch:
            evidence = Path(scratch)
            main = f"1.3 281 281 I am_proc_start: [0,701,10001,{APP},added application,{APP}]"
            anchor = "1.2 281 281 I am_proc_start: [0,700,10001,com.earlier,service,com.earlier/.Service]"
            type_name, method = CASE.split("#")
            pair = f"INSTRUMENTATION_STATUS: class={type_name}\nINSTRUMENTATION_STATUS: test={method}\n"
            transcript = (pair + "INSTRUMENTATION_STATUS_CODE: 1\n" + pair + "INSTRUMENTATION_STATUS_CODE: -2\n"
                          "INSTRUMENTATION_RESULT: stream=\nFAILURES!!!\nTests run: 1,  Failures: 1\nINSTRUMENTATION_CODE: -1\n")
            commands = []

            def adb(*args, **_):
                commands.append(args)
                if args == ("instrument",):
                    return transcript
                script = args[1]
                if "logcat" in script:
                    return f"{anchor}\n{main}\n" if ("instrument",) in commands else f"{anchor}\n"
                if "selected-processes-absent:701" in script:
                    self.assertIn(f"{APP}|{APP}:*|{TEST}|{TEST}:*", script)
                    return "selected-processes-absent:701\n"
                if "selected-processes-absent:package" in script:
                    return "selected-processes-absent:package\n"
                self.fail(f"Unexpected guest probe: {args}")

            run = SimpleNamespace(writer_may_be_active=False, path=lambda name: evidence / name, generation="synthetic",
                                  save=lambda path, content, **_: path.write_text(str(content), encoding="utf8"))
            failure = []
            with self.assertRaisesRegex(RuntimeError, "reported a terminal failure"):
                run_observed_import(run, adb, lambda: None, ("instrument",), lambda: None, lambda: failure.append(True),
                                    anchor, None, "fixture", "challenge", lambda: None)
            self.assertEqual([True], failure)
            self.assertFalse(run.writer_may_be_active)

    def test_descriptor_proof_checks_both_intent_roots_and_the_exact_parent_and_final_inode(self):
        folder = "PristinePage-tree-123456abcdef"
        base = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2F" + folder + "%2FLibrary-"
        child = "30000000-0000-4000-8000-000000000001"
        source, target = (f"/sdcard/Documents/{folder}/Library-{side}" for side in ("Right", "Left"))
        paths = (f"catalogs/{child}.sqlite", f"generations/{child}.complete", f"objects/{'a' * 64}")
        roots = tuple(sha256(f"pristinepage-selected-root-v1\n{base}{side}\n"
                             f"Observation(mount=7, identity=Identity(device=10, inode={inode}))".encode()).hexdigest()
                      for side, inode in (("Left", 22), ("Right", 11)))
        evidence = "\n".join(("import-descriptor-v1", base + "Right", "7:10:11", base + "Left", "7:10:22", "7:10:23",
                              *(f"{leaf}\t7:10:{24 + index}\t10:{34 + index}" for index, leaf in enumerate(paths)))) + "\n"
        observed = verify_descriptor_proof(evidence, source, target, base + "Left", roots, dict.fromkeys(paths))
        doc = f"primary:Documents/{folder}/Library-Left"
        parent_input = f"{doc}\t(10, 22)\n{doc}\t(10, 22)\n{doc}/merge-staging-{child}\t(10, 23)\n{doc}/catalogs\t(10, 24)"
        self.assertEqual((sha256(parent_input.encode()).hexdigest(), ("10", "34")), observed[paths[0]])
        for changed in (evidence.replace("7:10:11", "8:10:11"), evidence.replace("\t10:35", "\t10:34")):
            with self.assertRaises(RuntimeError):
                verify_descriptor_proof(changed, source, target, base + "Left", roots, dict.fromkeys(paths))

    def test_start_event_window_requires_an_exact_surviving_anchor(self):
        anchor = "1.1 281 281 I unrelated: [old]"
        unrelated = "1.2 281 281 I am_proc_start: [0,700,10001,com.other,service,com.other/.Svc]"
        start = "1.3 281 281 I am_proc_start: [0,701,10001,app.pristinepage.debug,added application,app.pristinepage.debug]"
        self.assertEqual([start], new_package_starts(anchor, "\n".join((anchor, unrelated, start))))
        self.assertEqual([], new_package_starts(anchor, "\n".join((anchor, unrelated))))
        for output in (start, f"{anchor}\n{start}\n{anchor}"):
            with self.assertRaisesRegex(RuntimeError, "anchor"):
                new_package_starts(anchor, output)

    def test_package_start_probe_keeps_older_anchor_when_recent_events_fill_the_window(self):
        anchor = "1.2 281 281 I am_proc_start: [0,700,10001,com.earlier,service,com.earlier/.Service]"
        start = f"1.3 281 281 I am_proc_start: [0,701,10001,{APP},added application,{APP}]"

        def adb(_shell, command, **_options):
            # Android's count cutoff applies before the tag/package filters. A valid older anchor can remain in the ring.
            return f"{start}\n" if " -t " in command else f"{anchor}\n{start}\n"

        self.assertEqual([start], package_starts(adb, anchor))

    def test_dispatch_start_requires_the_attributed_package_pid_without_companions(self):
        main = "1.3 281 281 I am_proc_start: [0,701,10001,app.pristinepage.debug,added application,app.pristinepage.debug]"
        companion = "1.4 281 281 I am_proc_start: [0,702,10002,app.pristinepage.debug.test,activity,app.pristinepage.debug.test/.EmptyActivity]"
        require_instrumentation_start([main], 701)
        for starts, pid in (([main], 702), ([companion], 702), ([main, companion], 701),
                            ([main.replace("added application", "content provider")], 701)):
            with self.assertRaisesRegex(RuntimeError, "instrumentation start"):
                require_instrumentation_start(starts, pid)

    def test_catalog_rejects_valid_sqlite_with_changed_recipe_or_missing_history_pin(self):
        with TemporaryDirectory() as scratch:
            root = Path(scratch)
            for name, alternate in (("left", False), ("right", True), ("child", False)):
                make_fixture(root / name, with_scan=True, alternate_scan=alternate)
            left, right, child = (root / name / "catalogs" / f"{GENERATION}.sqlite" for name in ("left", "right", "child"))
            with closing(sqlite3.connect(child)) as db, db:
                for sql in synthetic_scan(alternate=True)[2]:
                    if sql.startswith("INSERT INTO Page "):
                        sql = sql.replace("'ACTIVE',0,NULL,0", "'ACTIVE',1,NULL,0")
                    db.execute(sql)
            verify_exact_histories(left, right, child)
            with closing(sqlite3.connect(child)) as db, db:
                db.execute("DELETE FROM SourceReference WHERE ownerType='RECIPE_HISTORY' AND ownerId LIKE '%daaaaaaa%'")
            with self.assertRaisesRegex(RuntimeError, "pins"):
                verify_exact_histories(left, right, child)
            with closing(sqlite3.connect(child)) as db, db:
                for sql in synthetic_scan(alternate=True)[2]:
                    if "INSERT INTO SourceReference" in sql and "RECIPE_HISTORY" in sql:
                        db.execute(sql)
                recipe = b'{"substituted":true}'
                digest = sha256(b"pristinepage-recipe-json-v1\0" + len(recipe).to_bytes(4, "big") + recipe).hexdigest()
                db.execute("UPDATE RecipeRevision SET canonicalRecipe=?,recipeSha256=? WHERE pageId LIKE 'daaaaaaa-%' AND recipeRevision=2",
                           (recipe, digest))
            with self.assertRaisesRegex(RuntimeError, "history"):
                verify_exact_histories(left, right, child)

    def test_cutover_binds_exact_child_and_grant_in_the_left_fixture(self):
        left = "/sdcard/Documents/PristinePage-tree-123456abcdef/Library-Left"
        uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FPristinePage-tree-123456abcdef%2FLibrary-Left"
        library = "10000000-0000-4000-8000-000000000001"
        parent = "20000000-0000-4000-8000-000000000001"
        child_id = "30000000-0000-4000-8000-000000000001"
        grant_id = "40000000-0000-4000-8000-000000000001"

        def marker(generation, predecessor):
            return f"pristinepage-library-v1\n{library}\n{generation}\n{predecessor}\n8\n512\n{'a' * 64}\n"

        grant_body = f"pristinepage-library-grant-v1\n{grant_id}\n3\n{uri}\n"
        grant = grant_body + sha256(grant_body.encode()).hexdigest() + "\n"
        baseline = marker(parent, "-")
        child = marker(child_id, parent)
        after = move_pointer(child, 3, grant)
        self.assertEqual(move_pointer(baseline, 2, grant), require_cutover(after, baseline, child, grant, left))
        for pointer, destination in ((after, left.replace("Left", "Right")), (move_pointer(baseline, 3, grant), left),
                                     (move_pointer(child, 2, grant), left), (move_pointer(child, 4, grant), left)):
            with self.subTest(destination=destination, activation=pointer.splitlines()[2]):
                with self.assertRaises(RuntimeError):
                    require_cutover(pointer, baseline, child, grant, destination)

        # A closed child must be independently observed while the exact predecessor is still selected.
        issuing = move_pointer(baseline, 2, grant)
        self.assertEqual(issuing, require_cutover(issuing, baseline, child, grant, left, before_adoption=True))
        for pointer in (after, move_pointer(baseline, 1, grant), move_pointer(child, 2, grant)):
            with self.subTest(pointer=pointer):
                with self.assertRaises(RuntimeError):
                    require_cutover(pointer, baseline, child, grant, left, before_adoption=True)

        shared = dict(operation=child_id, publication={"destination_marker": baseline, "child_marker": child},
                      spends={"data": "spent"}, stable={"closed-catalog": "retained"}, grant=grant, replayPermitted=False)
        old_node, new_node = {"node": ["1", "10"]}, {"node": ["1", "20"]}
        pending = dict(shared, pointer=issuing, pointerNode=old_node)
        adopted = dict(shared, pointer=after, pointerNode=new_node)
        self.assertEqual(after, verify_cold_import_transition(pending, adopted))
        for change in (dict(stable={}), dict(spends={}), dict(pointerNode=old_node), dict(pointer=issuing),
                       dict(publication={}), dict(replayPermitted=True)):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                verify_cold_import_transition(pending, dict(adopted, **change))
