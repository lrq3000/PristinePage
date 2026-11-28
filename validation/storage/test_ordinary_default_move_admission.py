"""A fresh-slot admission cannot silently move the ordinary witness onto a retained library."""
import unittest
from unittest.mock import patch

from run_ordinary_default_move_ldplayer import (
    ISOLATED_ORIGINAL, catalog_originals, require_add_registration, require_fresh_default, require_fresh_pool,
)
from make_library_folder_picker_fixture import synthetic_scan


class OrdinaryDefaultMoveAdmissionTest(unittest.TestCase):
    guest = "agent-pristinepage-tree-f09876543210"
    roster = {"generation": "a" * 36, "sha256": "b" * 64, "guests": [{"name": "retained", "index": 5}]}

    def test_move_process_attribution_preserves_the_diagnostic_prefix(self):
        from run_retained_default_move_ldplayer import require_next_instrumentation_start

        first = "1795878693.633  1606  1622 I am_proc_start: [0,5439,10060,app.pristinepage.debug,added application,app.pristinepage.debug]"
        writer = first.replace("8693.633", "8698.633").replace("5439", "5639")
        test_activity = writer.replace("app.pristinepage.debug,", "app.pristinepage.debug.test,", 1)
        self.assertEqual(5639, require_next_instrumentation_start([first], [first, writer]))
        for starts in ([writer], [first, test_activity, writer], [first, writer, test_activity], [first]):
            with self.subTest(starts=starts), self.assertRaises(RuntimeError):
                require_next_instrumentation_start([first], starts)

    def test_exact_reviewed_roster_and_unoccupied_registration(self):
        require_fresh_pool(self.guest, self.roster, self.roster)
        for current, reviewed in (
            (self.roster | {"generation": "c" * 36}, self.roster),
            (self.roster | {"sha256": "d" * 64}, self.roster),
            (self.roster | {"guests": [{"name": self.guest, "index": 5}]},) * 2,
        ):
            with self.subTest(current=current), self.assertRaisesRegex(RuntimeError, "fresh Default Move"):
                require_fresh_pool(self.guest, current, reviewed)

    def test_first_install_inspection_refuses_existing_private_state(self):
        require_fresh_default(lambda *args, **kw: "cache\ncode_cache\n")
        for state in ("cache\nfiles\n", "databases\n", "cache\ncache\n"):
            with self.subTest(state=state), self.assertRaisesRegex(RuntimeError, "fresh baseline"):
                require_fresh_default(lambda *args, **kw: state)

    def test_positional_add_status_must_match_the_unique_stopped_registration(self):
        before = [[str(i), f"existing-{i}", "1", "2", "0", "-1", "-1"] for i in range(6)]
        created = ["6", self.guest, "1", "2", "0", "-1", "-1"]
        for code in (0, 6):
            require_add_registration(before, before + [created], self.guest, code)
        for after, code in ((before, 6), (before + [created], 4),
                            (before + [created[:4] + ["1", "123", "456"]], 6),
                            (before[1:] + [created], 6)):
            with self.subTest(after=after, code=code), self.assertRaisesRegex(RuntimeError, "registration"):
                require_add_registration(before, after, self.guest, code)

    def test_catalog_originals_do_not_consume_preserved_unreferenced_objects(self):
        default, default_size = ISOLATED_ORIGINAL
        incoming, image, _ = synthetic_scan()
        unreferenced = "f" * 64
        proof = {f"objects/{digest}": {"sha256": digest, "node": ["1", "2", str(size)]}
                 for digest, size in ((default, default_size), (incoming, len(image)), (unreferenced, 3))}
        self.assertEqual({default: default_size, incoming: len(image)}, catalog_originals(proof))
        self.assertIn(f"objects/{unreferenced}", proof)
        proof[f"objects/{default}"]["sha256"] = unreferenced
        with self.assertRaisesRegex(RuntimeError, "originals"):
            catalog_originals(proof)

    def test_retained_command_is_a_different_case_and_refuses_the_spent_folder(self):
        from default_populated_move_readback import CASE, retained_default_move_command, retained_default_picker_close_command

        previous = "PristinePage-tree-123456abcdef"
        destination = "PristinePage-tree-fedcba654321"
        generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
        cmd = retained_default_move_command(destination, generation, previous)
        self.assertNotIn(CASE, cmd)
        self.assertIn("app.pristinepage.LibraryFolderFilesJourneyTest#settingsMovesTheRetainedSyntheticDefaultIntoANewFilesLibrary", cmd)
        self.assertEqual(("-e", "libraryDefaultPopulatedMoveFixture", "retained-synthetic", "-e", "libraryPriorMoveFixture", previous), cmd[-7:-1])
        for new, old in ((previous, previous), (destination, "unknown/input")):
            with self.subTest(new=new, old=old), self.assertRaises(RuntimeError):
                retained_default_move_command(new, generation, old)
        diagnostic = retained_default_picker_close_command(destination)
        self.assertIn("app.pristinepage.LibraryFolderFilesJourneyTest#retainedDefaultSettingsCancelsFilesWithoutStartingAMove", diagnostic)
        self.assertNotIn("libraryDefaultPopulatedMoveFixture", diagnostic)
        self.assertNotIn("libraryDestinationPredecessor", diagnostic)

    def test_retained_baseline_refuses_changed_pointer_original_grant_or_journal(self):
        from run_retained_default_move_ldplayer import require_retained_baseline, c

        folder = "PristinePage-tree-123456abcdef"
        pointer_node = {"node": ["1", "2", "139", "0", "0"], "sha256": "a" * 64}
        original_node = {"node": ["1", "3", "81", "0", "0"], "sha256": ISOLATED_ORIGINAL[0]}
        phase = dict(pointerIdentity=pointer_node, original=original_node)
        original_path = "files/store/sources/aaaaaaaa-aaaa-4aaa-8aaa-000000000001/original.bin"

        for change in ("none", "pointer", "original", "grant", "journal"):
            def leaf(command, path, bound, *, text=True):
                proof = original_node if path == original_path else pointer_node
                node = tuple(proof["node"])
                if change == "original" and path == original_path:
                    node = ("1", "5", *node[2:])
                content = "changed" if change == "pointer" and path.endswith("/active-library") else "default\n"
                return content if text else None, dict(proof, node=node)

            def private(*cmd):
                if cmd[-1] == "files":
                    return "library-default-import-native-seed-spent\n" + ("library-empty-move-v1\n" if change == "journal" else "")
                return "aaaaaaaa-aaaa-4aaa-8aaa-000000000001\n"

            with self.subTest(change=change), patch.object(c, "read_stable_move_leaf", side_effect=leaf), \
                    patch.object(c, "default_settings_pointer_id", return_value="default"), \
                    patch.object(c, "read_app_persisted_grants", return_value=(("unexpected",),) if change == "grant" else ()):
                if change == "none":
                    self.assertEqual((original_path, dict(original_node, node=tuple(original_node["node"]))),
                                     require_retained_baseline(private, None, folder, phase))
                else:
                    with self.assertRaises(RuntimeError):
                        require_retained_baseline(private, None, folder, phase)

    def test_manifest_bound_source_release_accepts_legacy_record_but_not_a_changed_claim(self):
        from pathlib import Path
        from run_retained_default_move_ldplayer import require_retained_release

        manifest = Path("synthetic-release/final-manifest.json").resolve()
        g = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
        processes = [[10, 11], [20, 21]]
        claim = dict(name=self.guest, installation="synthetic", index=6, created="first", worktree="synthetic", owner="writer",
                     purpose="Default Move", generation=g, api=28, created_by_agent=True, runtime_processes=processes)
        cleanup = dict(generation=g, state="running", token="exact")
        snapshot = dict(claim, claim_generation=g, owner="writer", state="shutdown_ready", shutdown_verified=False,
                        shutdown_ready=True, evidence_saved=True, keep_running=False, handoff_to=None, reservedKiB=0,
                        shutdown_processes=processes, cleanup_attempt=cleanup)
        stopped = dict(snapshot, owner=None, state="stopped-released", shutdown_verified=True, stopped="later",
                       runtime_evidence=str(manifest), cleanup_attempt=dict(cleanup, state="completed", finished="later"))
        require_retained_release(claim, stopped, manifest, snapshot)
        for changed in (dict(stopped, consumers=["another consumer"]), dict(stopped, index=7),
                        dict(stopped, cleanup_attempt=dict(stopped["cleanup_attempt"], token="replacement"))):
            with self.assertRaises(RuntimeError):
                require_retained_release(claim, changed, manifest, snapshot)

    def test_terminal_observation_cannot_clear_partial_destination_or_private_uncertainty(self):
        import json
        from unittest.mock import Mock
        from run_retained_default_move_ldplayer import record_terminal_failure, c

        source = ("exact/original.bin", {"sha256": ISOLATED_ORIGINAL[0]})
        for destination, private_files, residual, expected in (
                ("unchanged", "seed\n", "", True),
                ("partial-or-unverified", "seed\n", "", False),
                ("unchanged", "library-default-populated-move-v1\n", "", False),
                ("unchanged", "library-working-scratch\n", "library-pair-456\n", False)):
            run = Mock()
            run.path.return_value.read_bytes.return_value = json.dumps({"state": destination}).encode()
            def private(*args):
                if args[0] == "stat":
                    return "directory:1:2\n"
                return private_files if args[-1] == "files" else residual

            with self.subTest(destination=destination, private=private_files, residual=residual), \
                    patch("run_retained_default_move_ldplayer.record_failed_destination"), \
                    patch("run_retained_default_move_ldplayer.require_retained_baseline", return_value=source), \
                    patch.object(c, "read_app_persisted_grants", return_value=()), \
                    patch.object(c, "read_stable_move_leaf", side_effect=[("pointer", {}), (None, source[1])]):
                self.assertIs(record_terminal_failure(run, private, None, lambda: None, lambda: None,
                                                      source, {}, "old", "new", {}, {}), expected)
                saved = run.save.call_args.args[1]
                self.assertFalse(saved["replayPermitted"])
                self.assertIs(saved["reconciled"], expected)


if __name__ == "__main__":
    unittest.main()
