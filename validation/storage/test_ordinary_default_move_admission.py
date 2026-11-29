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

    def test_default_source_proof_requires_physical_directory_and_database_identity(self):
        from hashlib import sha256
        from run_ordinary_default_move_ldplayer import default_move_source_identity

        package = "app.pristinepage.debug"
        canonical = f"/data/data/{package}/files/store"
        database = "regular file:2066:7932\n"
        directory = "directory:2066:4812\n"
        rows = {
            ("sh", "-c", "'cd files/store && pwd -P'"): canonical + "\n",
            ("stat", "-c", "%F:%d:%i", "files/store"): directory,
            ("stat", "-c", "%F:%d:%i", canonical): directory,
            ("stat", "-c", "%F:%d:%i", "databases/pristinepage.db"): database,
            ("stat", "-c", "%F:%d:%i", f"/data/data/{package}/databases/pristinepage.db"): database,
        }
        root = sha256(f"2066\n4812\n{canonical}".encode("ascii")).hexdigest()
        expected = sha256(f"pristinepage-default-move-source-v1\n{root}\n2066\n7932\n".encode("ascii")).hexdigest()
        self.assertEqual(expected, default_move_source_identity(lambda *argv: rows[argv])["sourceKey"])
        for command, result in (
            (("sh", "-c", "'cd files/store && pwd -P'"), f"/sdcard/Android/data/{package}/files/store\n"),
            (("stat", "-c", "%F:%d:%i", "files/store"), "symbolic link:2066:4812\n"),
            (("stat", "-c", "%F:%d:%i", canonical), "directory:2066:4813\n"),
            (("stat", "-c", "%F:%d:%i", "databases/pristinepage.db"), "regular file:2066:7933\n"),
        ):
            with self.subTest(command=command), self.assertRaises(RuntimeError):
                default_move_source_identity(lambda *argv: (rows | {command: result})[argv])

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

    def test_retained_baseline_admits_only_the_initial_default_without_an_origin(self):
        from hashlib import sha256
        from run_retained_default_move_ldplayer import require_retained_baseline, c

        folder = "PristinePage-tree-123456abcdef"
        body = "pristinepage-active-library-v1\naaaaaaaa-aaaa-4aaa-8aaa-000000000001\n1\n-\n-\n"
        pointer = body + sha256(body.encode("ascii")).hexdigest() + "\n"
        pointer_node = {"node": ["1", "2", str(len(pointer)), "0", "0"], "sha256": sha256(pointer.encode("ascii")).hexdigest()}
        original_node = {"node": ["1", "3", "81", "0", "0"], "sha256": ISOLATED_ORIGINAL[0]}
        phase = dict(pointerIdentity=pointer_node, original=original_node)
        original_path = "files/store/sources/aaaaaaaa-aaaa-4aaa-8aaa-000000000001/original.bin"

        for change in ("none", "origin", "pending", "settings redirected", "pointer", "original", "grant", "journal"):
            def leaf(command, path, bound, *, text=True):
                if path.endswith("/default-origin") and change != "origin":
                    raise RuntimeError(f"No such file: {path}")
                proof = original_node if path == original_path else pointer_node
                node = tuple(proof["node"])
                if change == "original" and path == original_path:
                    node = ("1", "5", *node[2:])
                content = "changed" if change == "pointer" and path.endswith("/active-library") else pointer
                return content if text else None, dict(proof, node=node)

            def private(*cmd):
                if cmd == ("ls", "-A", "-1", "files"):
                    return "library-default-import-native-seed-spent\n" + ("library-empty-move-v1\n" if change == "journal" else "")
                if cmd == ("ls", "-A", "-1", "files/store/sources"):
                    return "aaaaaaaa-aaaa-4aaa-8aaa-000000000001\n"
                if cmd == ("stat", "-c", "%F:%d:%i", "files/library-settings"):
                    return "symbolic link:1:4\n" if change == "settings redirected" else "directory:1:4\n"
                if cmd == ("ls", "-A", "-1", "files/library-settings"):
                    extra = {"origin": "default-origin\n", "pending": ".active-library-pending\n"}
                    return "active-library\n" + extra.get(change, "")
                self.fail(f"Unexpected private observation: {cmd}")

            with self.subTest(change=change), patch.object(c, "read_stable_move_leaf", side_effect=leaf), \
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

    def test_preflight_refusal_allows_only_the_recorded_read_only_command_prefix(self):
        from hashlib import sha256
        from pathlib import Path
        from run_retained_default_move_ldplayer import require_preinstall_refusal_trace, c

        target = [str(Path("LDPlayer") / "adb.exe"), "-s", "emulator-5566"]
        claim = dict(installation="LDPlayer", serial="emulator-5566", index=6, supported_abis=["x86_64", "arm64-v8a"])
        console = str(Path("LDPlayer") / "ldconsole.exe")
        launch = dict(argv=[console, "launch", "--index", "6"], exit=0, stdout="", stderr="")
        serial = dict(argv=[console, "adb", "--index", "6", "--command", "get-serialno"], exit=0, stdout="emulator-5566\n\n", stderr="")
        quit = dict(argv=[console, "quit", "--index", "6"], exit=0, stdout="", stderr="")
        path = "files/library-settings/default-origin"
        private = ["shell", "run-as", c.APP]
        stat = ["stat", "-c", "%F:%d:%i:%s:%Y:%Z"]
        leaf = lambda path: [[*private, *stat, path], [*private, "head", "-c", "321", path],
                             [*private, "sha256sum", path], [*private, *stat, path]]
        boot = ["shell", "settings", "get", "global", "boot_count"]
        absent = list(c.selected_process_absence_command(None)[0])
        log = ["shell", 'events=$(logcat -b events -d -t 1500 -v epoch -s am_proc_start:I) || exit 72; printf "%s\\n" "$events" | tail -n 1']
        folder = "PristinePage-tree-123456abcdef"
        commands = [["get-state"], ["shell", "getprop", "sys.boot_completed"], ["shell", "pm", "path", "android"],
                    ["shell", "getprop", "ro.build.version.sdk"], ["shell", "getprop", "ro.product.cpu.abilist"],
                    boot, boot, absent, log, *leaf("files/library-settings/active-library"),
                    *leaf(f"files/library-default-populated-move-witness-{folder}"), [*private, *stat, path]]
        trace = [dict(argv=target + command, exit=0, stdout="", stderr="") for command in commands]
        for row, text in zip(trace, ("device", "1", "package:/system/framework/framework-res.apk", "28", "x86_64,arm64-v8a")):
            row["stdout"] = text + "\n"
        trace[5]["stdout"] = trace[6]["stdout"] = "3\n"
        trace[7]["stdout"] = "selected-processes-absent:package\n"
        trace[8]["stdout"] = "1795878693.633  1606  1622 I am_proc_start: [0,5439,10060,other,added application,other]\n"
        body = "pristinepage-active-library-v1\naaaaaaaa-aaaa-4aaa-8aaa-000000000001\n1\n-\n-\n"
        text = body + sha256(body.encode("ascii")).hexdigest() + "\n"
        digest = sha256(text.encode("ascii")).hexdigest()
        phase = dict(newBoot="2", pointerIdentity={"node": ["1", "2", str(len(text)), "4", "5"], "sha256": digest})
        for start, inode in ((9, 2), (13, 3)):
            trace[start]["stdout"] = trace[start + 3]["stdout"] = f"regular file:1:{inode}:{len(text)}:4:5\n"
            trace[start + 1]["stdout"] = text
            trace[start + 2]["stdout"] = f'{digest}  {commands[start + 2][-1]}\n'
        trace[-1].update(exit=1, stderr=f"stat: '{path}': No such file or directory\n")
        run = lambda rows: [launch, serial, *rows, quit]
        self.assertEqual(3, require_preinstall_refusal_trace(run(trace), claim, folder, phase))
        for changed in (
                [launch, *run(trace)],
                [launch, *run(trace)[2:]],
                run(trace + [dict(argv=target + ["install", "-r", "unexpected.apk"])]),
                run(trace + [dict(argv=["other/adb.exe", "-s", "emulator-5566", "shell", "mkdir", "/unexpected"])]),
                run([dict(trace[0], stdout="")] + trace[1:]),
                run(trace[:6] + [dict(trace[6], stdout="4\n")] + trace[7:]),
                run(trace[:7] + [dict(trace[7], stdout="")] + trace[8:]),
                run(trace[:10] + [dict(trace[10], stdout="")] + trace[11:]),
                run(trace[:-1] + [dict(trace[-1], stderr="permission denied\n")]),
                run(trace[:-1])):
            with self.assertRaises(RuntimeError):
                require_preinstall_refusal_trace(changed, claim, folder, phase)

    def test_corrected_admission_cannot_replace_the_qualified_app_or_earlier_receipts(self):
        from run_retained_default_move_ldplayer import require_origin_successor, c

        prior = dict(guest="guest", failedRun="earlier-move", failedInputsSha256="inputs", failedSnapshotSha256="snapshot",
                     failedTranscriptSha256="transcript", readbackRun="preservation", readbackManifestSha256="preservation manifest",
                     sha256={c.APP: "app", c.TEST: "old-test"})
        review = dict(prior, sha256={c.APP: "app", c.TEST: "new-test"})
        require_origin_successor(prior, review)
        for key in prior.keys() - {"sha256"}:
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                require_origin_successor(prior, dict(review, **{key: "unrelated"}))
        for pair in ({c.APP: "different", c.TEST: "new-test"}, prior["sha256"]):
            with self.assertRaises(RuntimeError):
                require_origin_successor(prior, dict(review, sha256=pair))

    def test_exact_unrelated_installer_does_not_block_or_admit_an_unknown_writer(self):
        from run_default_settings_import_readback import require_unrelated_installer_or_idle

        active = """Active install sessions:
  Session 1431855450:
    userId=0 mOriginalInstallerUid=10031 mInstallerPackageName=com.android.vending mInstallerUid=10031
    createdMillis=1795878701968 stageDir=/data/app/vmdl1431855450.tmp stageCid=null
    mode=1 installFlags=0x4012 installLocation=1 sizeBytes=-1 appPackageName=com.google.android.gms appIcon=false
    appLabel=Services Google Play originatingUri=null originatingUid=-1 referrerUri=null abiOverride=null
    volumeUuid=null grantedRuntimePermissions=null installerPackageName=null
    mClientProgress=0.60998976 mProgress=0.4879918 mSealed=false mPermissionsManuallyAccepted=false mRelinquished=false
    mDestroyed=false mFds=0 mBridges=0 mFinalStatus=0 mFinalMessage=null

Historical install sessions:
Legacy install sessions:
  {}
"""
        args = dict(play_session=("1431855450", "1795878701968"), allow_progress=True)
        require_unrelated_installer_or_idle(lambda *_: active, **args)
        wrapped = active.replace("false mRelinquished=", "false \n    mRelinquished=").replace("mRelinquished=false\n    mDestroyed", "mRelinquished=false mDestroyed")
        require_unrelated_installer_or_idle(lambda *_: wrapped, **args)
        require_unrelated_installer_or_idle(lambda *_: "Active install sessions:\nHistorical install sessions:\nLegacy install sessions:\n  {}\n", **args)
        for old, new in (("com.google.android.gms", "app.pristinepage.debug"), ("mSealed=false", "mSealed=true"),
                         ("mFds=0", "mFds=1"), ("1431855450", "1234567"), ("1795878701968", "1795878701967"),
                         ("0.60998976", "2.0")):
            with self.subTest(field=old), self.assertRaises(RuntimeError):
                require_unrelated_installer_or_idle(lambda *_: active.replace(old, new), **args)
        unknown_target = active.replace("10031", "1000").replace("com.android.vending", "com.android.coreservice").replace(
            "installFlags=0x4012 installLocation=1 sizeBytes=-1 appPackageName=com.google.android.gms",
            "installFlags=0x12 installLocation=1 sizeBytes=12698527 appPackageName=null").replace(
            "appIcon=false\n    appLabel=Services Google Play", "appIcon=false appLabel=null\n   ").replace(
            "mSealed=false", "mSealed=true").replace("mRelinquished=false", "mRelinquished=true").replace("mFds=0 mBridges=0", "mFds=1 mBridges=1")
        with self.assertRaises(RuntimeError):
            require_unrelated_installer_or_idle(lambda *_: unknown_target, **args)
        from run_retained_default_move_ldplayer import await_idle_move_installer
        idle = "Active install sessions:\nHistorical install sessions:\nLegacy install sessions:\n  {}\n"
        committing = wrapped.replace("0.60998976", "1.0").replace("0.4879918", "0.90000004").replace(
            "mSealed=false", "mSealed=true").replace("mRelinquished=false", "mRelinquished=true").replace("mBridges=0", "mBridges=1")
        checks = []
        samples = iter((active, committing, idle))
        await_idle_move_installer(lambda *_: next(samples), args["play_session"], lambda: checks.append("current"),
                                  pause=lambda _: checks.append("read again"))
        self.assertEqual(["current", "read again", "current", "read again", "current"], checks)
        for sample in (unknown_target, committing.replace("1431855450", "1234567")):
            with self.assertRaises(RuntimeError):
                await_idle_move_installer(lambda *_: sample, args["play_session"], lambda: None,
                                          pause=lambda _: self.fail("An unrecognized session must not be awaited"))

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
