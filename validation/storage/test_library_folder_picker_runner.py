from argparse import Namespace
from contextlib import closing
from hashlib import sha256
from pathlib import Path
import json
import sqlite3
import shutil
from subprocess import TimeoutExpired, run
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, call, patch
from uuid import UUID
from make_library_folder_picker_fixture import synthetic_scan

from run_library_folder_picker_ldplayer import (
    check_fixture_root, read_backup_delivery_death, recheck_target, require_independent_manifests, select_backup_case, select_backup_death_picker_case, select_independent_roots, select_provider_capacity, select_settings_picker_case, select_settings_recovery_case, select_tree_ancestry, settings_completed_destination, spend_settings_retry, verify_released_independent_guest,
    finish_pre_marker_outcome, independent_fixture_children, read_independent_grant_record, retry_pre_marker_checksum, verify_ancestry_cold_handoff, verify_ancestry_grant_refusal, verify_backup_death_control, verify_backup_death_intent, verify_backup_receipt_only, verify_pre_marker_handoff, verify_pre_marker_read_refusal, verify_settings_catalog, verify_settings_ocr, verify_settings_retry_evidence,
    verify_independent_derived_installed, verify_derived_receipt, verify_selected_append_catalog, verify_released_append_guest,
    stage_independent_fixture_pair, verify_selected_append_host_refusal, verify_selected_append_records, select_selected_repeat,
    verify_released_selected_repeat_guest, parse_app_persisted_grants, require_same_repeat_grants, verify_library_move_spend,
)
from run_local_ocr_guest import read_boot_serial


class LibraryFolderPickerRunnerTest(unittest.TestCase):
    def test_selected_settings_readiness_matches_full_label_from_exact_tree(self):
        from xml.etree import ElementTree
        from run_library_folder_picker_ldplayer import selected_empty_move_settings_ready

        prefix = "content://com.android.externalstorage.documents/tree/"

        def settings(label):
            return ElementTree.fromstring(f"""
                <hierarchy>
                  <node package="app.pristinepage.debug" text="{label}" />
                  <node package="app.pristinepage.debug" clickable="true" enabled="true">
                    <node package="app.pristinepage.debug" text="Change library folder" enabled="true" />
                  </node>
                </hierarchy>
            """)

        for document, full_label in (
            ("home%3ASynthetic%20scan%20fixture%2FSelected-source", "Synthetic scan fixture/Selected-source"),
            ("primary%3ADocuments%2FSynthetic%20scan%20fixture%2FMove-target", "Documents/Synthetic scan fixture/Move-target"),
        ):
            with self.subTest(document=document):
                self.assertTrue(selected_empty_move_settings_ready(settings(full_label), prefix + document))
                self.assertFalse(selected_empty_move_settings_ready(settings(full_label.rsplit("/", 1)[1]), prefix + document))

        with self.assertRaisesRegex(RuntimeError, "exact local Files tree URI"):
            selected_empty_move_settings_ready(settings("Synthetic scan fixture/Selected-source"), "Selected-source")

    def test_selected_empty_move_waits_for_acknowledgment_and_ui_before_cold_reopen(self):
        from xml.etree import ElementTree
        from run_library_folder_picker_ldplayer import cold_reopen_selected_empty_move

        operation = "ab4f3c96-1172-4232-a8a7-15c137d4301c"
        moved = ["pristinepage-active-library-v2", "6f3a90d9-724f-4799-a0d3-f7fb7f5aa46e", "4", operation, operation,
                 "b" * 64, "c" * 64]
        attempt = f"files/library-empty-move-v1/{operation}"
        complete = f"pristinepage-empty-destination-move-complete-v1\n{operation}\n{'a' * 64}\n"
        ack = f"pristinepage-empty-destination-move-adopted-v1\n{operation}\n{sha256(complete.encode()).hexdigest()}\n4\n"
        events = []
        leaves = {"move-empty.complete": complete, ".pristinepage-123.part": ack}

        def private(command, *args):
            path = args[-1]
            if command == "ls":
                self.assertEqual(("-A", "-1", attempt), args)
                events.append("inventory")
                return "\n".join(leaves)
            self.assertTrue(path.startswith(attempt + "/"))
            contents = leaves[path.removeprefix(attempt + "/")]
            if command == "stat":
                return f"regular file:10:11:{len(contents)}:100:100\n"
            if command == "sha256sum":
                return f"{sha256(contents.encode()).hexdigest()}  {path}\n"
            self.assertEqual("head", command)
            return contents

        destination = "Synthetic scan fixture/Move-target"
        tree_uri = "content://com.android.externalstorage.documents/tree/home%3ASynthetic%20scan%20fixture%2FMove-target"

        def settings(enabled):
            events.append("settings read")
            return ElementTree.fromstring(f"""
                <hierarchy>
                  <node package="app.pristinepage.debug" text="{destination}" />
                  <node package="app.pristinepage.debug" clickable="true" enabled="{enabled}">
                    <node package="app.pristinepage.debug" text="Change library folder" enabled="true" />
                  </node>
                </hierarchy>
            """)

        cold = Mock(side_effect=lambda: events.append("cold reopen") or "new process")
        # A visible pointer and even the exact acknowledgment bytes in a private stage do not complete the Move.
        with self.assertRaisesRegex(RuntimeError, "Move was not acknowledged and delivered"):
            cold_reopen_selected_empty_move(private, moved, lambda: moved, lambda: settings("true"), tree_uri, cold, timeout=0)
        self.assertEqual(["inventory"], events)

        leaves["move-empty.ack"] = leaves.pop(".pristinepage-123.part")
        events.clear()
        with self.assertRaisesRegex(RuntimeError, "Move was not acknowledged and delivered"):
            cold_reopen_selected_empty_move(private, moved, lambda: moved, lambda: settings("false"), tree_uri, cold, timeout=0)
        cold.assert_not_called()

        events.clear()
        self.assertEqual("new process",
                         cold_reopen_selected_empty_move(private, moved, lambda: moved, lambda: settings("true"), tree_uri, cold, timeout=0))
        self.assertEqual(["inventory", "settings read", "cold reopen"], events)
        cold.assert_called_once()

        leaves["move-empty.ack"] = ack.replace("\n4\n", "\n5\n")
        with self.assertRaisesRegex(RuntimeError, "The empty Move acknowledgment differs"):
            cold_reopen_selected_empty_move(private, moved, lambda: moved, lambda: settings("true"), tree_uri, cold, timeout=0)
        cold.assert_called_once()

    def test_recipe_death_admits_only_the_exact_armed_writer_and_its_cold_bindings(self):
        from run_library_folder_picker_ldplayer import read_recipe_writer_death

        operation = "ab4f3c96-1172-4232-a8a7-15c137d4301c"
        pointer, grants = "a" * 64, "b" * 64
        start = ("INSTRUMENTATION_STATUS: class=app.pristinepage.LibraryFolderFilesJourneyTest\n"
                 "INSTRUMENTATION_STATUS: test=endsProcessAfterSelectedRecipeCompletionBeforeAdoption\n"
                 "INSTRUMENTATION_STATUS_CODE: 1\n")
        checkpoint = (f"INSTRUMENTATION_STATUS: recipeDeathOperation={operation}\n"
                      f"INSTRUMENTATION_STATUS: recipeDeathPointer={pointer}\n"
                      f"INSTRUMENTATION_STATUS: recipeDeathGrantInventory={grants}\n"
                      "INSTRUMENTATION_STATUS: recipeDeathPid=2441\n"
                      "INSTRUMENTATION_STATUS_CODE: 73\n")
        crash = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
        self.assertEqual(("2441", pointer, grants), read_recipe_writer_death(start + checkpoint + crash, operation))
        for output in (
            start + crash,
            start + checkpoint.replace("2441", "0") + crash,
            start + checkpoint.replace(pointer, "abc") + crash,
            start + checkpoint.replace(operation, "5058bf7a-6cc4-489e-9ee4-29c2915a098f") + crash,
            start + checkpoint.replace("CODE: 73", "CODE: 72") + crash,
            start + checkpoint + checkpoint + crash,
            start + checkpoint + crash.replace("Process crashed.", "Assertion failed."),
        ):
            with self.subTest(output=output), self.assertRaises(RuntimeError):
                read_recipe_writer_death(output, operation)

    def test_recipe_death_refuses_cold_launch_when_writer_pid_is_still_present(self):
        from run_selected_recipe_death_ldplayer import exercise
        from run_library_folder_picker_ldplayer import RECIPE_DEATH_CASE

        op, folder = "ab4f3c96-1172-4232-a8a7-15c137d4301c", "PristinePage-tree-123456abc123"
        commands = []
        def adb(*args, **kwargs):
            commands.append(args)
            if args[:4] == ("shell", "stat", "-c", "%d:%i:%s:%Y:%Z"):
                return "7:12:28:100:101\n"
            if args[:2] == ("shell", "pidof") or args[:4] == ("shell", "run-as", "app.pristinepage.debug", "ls"):
                return ""
            if args[1:3] == ("am", "instrument"):
                self.assertIn(RECIPE_DEATH_CASE, args)
                return ("INSTRUMENTATION_STATUS: class=app.pristinepage.LibraryFolderFilesJourneyTest\n"
                        "INSTRUMENTATION_STATUS: test=endsProcessAfterSelectedRecipeCompletionBeforeAdoption\n"
                        "INSTRUMENTATION_STATUS_CODE: 1\n"
                        f"INSTRUMENTATION_STATUS: recipeDeathOperation={op}\n"
                        f"INSTRUMENTATION_STATUS: recipeDeathPointer={'a' * 64}\n"
                        "INSTRUMENTATION_STATUS: recipeDeathGrantInventory=e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855\n"
                        "INSTRUMENTATION_STATUS: recipeDeathPid=2441\n"
                        "INSTRUMENTATION_STATUS_CODE: 73\n"
                        "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n")
            if args[0] == "shell" and "ps -A" in args[1]:
                return "selected-processes-refused:writer-pid-present\n"
            self.fail(f"Unexpected Android action: {args}")

        with (TemporaryDirectory(prefix="pristinepage-recipe-death-test-") as tmp,
              patch("run_selected_recipe_death_ldplayer.time.monotonic", side_effect=(0, 0, 12)),
              patch("run_selected_recipe_death_ldplayer.require_guest_documents", return_value="1:2"),
              patch("run_library_folder_picker_ldplayer.stage_independent_fixture_pair"),
              patch("run_library_folder_picker_ldplayer.recheck_target"),
              patch("run_library_folder_picker_ldplayer.read_app_persisted_grants", return_value=())):
            class Run:
                raw = Path(tmp) / "run"
                generation = "39254b9e-5687-4fdc-b4ab-1ec6080104bd"

                def path(self, name):
                    return self.raw / name

                def save(self, path, record, *, durable):
                    path.write_text(json.dumps(record), encoding="utf8")

            run = Run()
            run.raw.mkdir()
            fixture = Path(tmp) / "fixture"
            (fixture / "generations").mkdir(parents=True)
            leaf = f"generations/{op}.complete"
            (fixture / leaf).write_text("synthetic preexisting marker", encoding="ascii")
            with self.assertRaisesRegex(RuntimeError, "writer-pid-present"):
                exercise(run, None, fixture, {leaf: "b" * 64}, folder, op, adb)
            self.assertTrue((run.raw.parent / "settings-retry-spent-recipe-writer-death-v1.json").is_file())
            self.assertTrue(run.path("recipe-death-instrumentation.txt").is_file())
        self.assertEqual(1, sum("instrument" in call for call in commands))
        self.assertFalse(any("force-stop" in call for call in commands))

    def test_recipe_death_rechecks_only_the_known_teardown_race(self):
        from run_selected_recipe_death_ldplayer import await_writer_exit

        for first, expected in (("package-present", 2), ("header", 1)):
            with self.subTest(first=first):
                responses = iter((f"selected-processes-refused:{first}\n", "selected-processes-absent:2441\n"))
                calls = []

                def adb(verb, script, *, allowed, timeout):
                    self.assertEqual("shell", verb)
                    self.assertIn("ps -A", script)
                    self.assertIn("2441", script)
                    self.assertEqual((0, 71), allowed)
                    self.assertLessEqual(timeout, 3)
                    calls.append(script)
                    return next(responses)

                with (patch("run_selected_recipe_death_ldplayer.time.monotonic", return_value=0),
                      patch("run_selected_recipe_death_ldplayer.time.sleep")):
                    if expected == 1:
                        with self.assertRaisesRegex(RuntimeError, "header"):
                            await_writer_exit(adb, "2441")
                    else:
                        await_writer_exit(adb, "2441")
                self.assertEqual(expected, len(calls))

    def test_recipe_death_never_starts_a_probe_after_the_deadline(self):
        from run_selected_recipe_death_ldplayer import await_writer_exit

        with patch("run_selected_recipe_death_ldplayer.time.monotonic", side_effect=(0, 12)):
            with self.assertRaisesRegex(RuntimeError, "read-only continuation"):
                await_writer_exit(lambda *args, **kw: self.fail("Process probe started past its deadline"), "2441")

    def test_package_absence_can_be_checked_without_matching_a_pid_from_an_older_boot(self):
        from run_library_folder_picker_ldplayer import require_selected_cold_process

        def adb(verb, command, *, allowed):
            self.assertEqual("shell", verb)
            self.assertIn("ps -A", command)
            self.assertIn("app.pristinepage.debug", command)
            self.assertNotIn("writer-pid-present", command)
            return "selected-processes-absent:package\n"

        require_selected_cold_process(adb, None)
        with self.assertRaisesRegex(RuntimeError, "package-present"):
            require_selected_cold_process(lambda *a, **kw: "selected-processes-refused:package-present\n", None)

    def test_post_crash_observation_distinguishes_writer_absence_from_a_replacement_package_process(self):
        from run_library_folder_picker_ldplayer import observe_selected_writer_processes

        def adb(verb, command, *, allowed):
            self.assertEqual("shell", verb)
            self.assertIn("ps -A -o PID,NAME", command)
            self.assertIn("2441", command)
            self.assertEqual((0, 71), allowed)
            return ("selected-process:2874:app.pristinepage.debug\n"
                    "selected-process:2993:app.pristinepage.debug.test:worker\n"
                    "selected-process-observed:2441:absent\n")

        self.assertEqual({"writerPid": 2441, "writerPresent": False, "packageProcesses": [
            {"pid": 2874, "name": "app.pristinepage.debug"}, {"pid": 2993, "name": "app.pristinepage.debug.test:worker"},
        ]}, observe_selected_writer_processes(adb, "2441"))

    def test_post_crash_observation_refuses_truncated_conflicting_or_unrelated_process_rows(self):
        from run_library_folder_picker_ldplayer import observe_selected_writer_processes

        for reply in ("", "selected-process-observed:2442:absent\n",
                      "selected-process:2441:app.pristinepage.debug\nselected-process-observed:2441:absent\n",
                      "selected-process:2447:android\nselected-process-observed:2441:absent\n",
                      "selected-process:2447:app.pristinepage.debug\nselected-process:2447:app.pristinepage.debug.test\n"
                      "selected-process-observed:2441:absent\n", "selected-process-observed:2441:present\ntrailing\n"):
            with self.subTest(reply=reply):
                with self.assertRaises(RuntimeError):
                    observe_selected_writer_processes(lambda *a, **kw: reply, "2441")

    def test_cold_admission_remains_refused_even_if_the_later_diagnostic_sees_no_process(self):
        from run_selected_recipe_death_ldplayer import await_writer_exit_with_evidence

        class Evidence:
            saved = None

            def path(self, label):
                return label

            def save(self, path, observed, *, durable):
                self.saved = (path, observed, durable)

        run = Evidence()
        boots = []
        with patch("run_selected_recipe_death_ldplayer.await_writer_exit", side_effect=RuntimeError("No cold admission")):
            with self.assertRaisesRegex(RuntimeError, "No cold admission"):
                await_writer_exit_with_evidence(run, lambda *a, **kw: "selected-process-observed:2441:absent\n", "2441",
                                               lambda: boots.append(3), "refusal.json")
        self.assertEqual([3, 3], boots)
        self.assertEqual(("refusal.json", {"writerPid": 2441, "writerPresent": False, "packageProcesses": [],
                                          "coldLaunchAdmitted": False}, True), run.saved)

    def test_a_headless_process_diagnostic_requires_the_exact_challenge_and_death(self):
        from run_selected_recipe_death_ldplayer import read_headless_diagnostic_death

        challenge = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        test = "endsInstrumentedProcessWithoutOpeningTheLibrary"
        witness = ("INSTRUMENTATION_STATUS: class=app.pristinepage.LibraryFolderFilesJourneyTest\n"
                   f"INSTRUMENTATION_STATUS: test={test}\n"
                   "INSTRUMENTATION_STATUS_CODE: 1\n"
                   f"INSTRUMENTATION_STATUS: diagnosticChallenge={challenge}\n"
                   "INSTRUMENTATION_STATUS: diagnosticPid=2441\n"
                   "INSTRUMENTATION_STATUS_CODE: 75\n"
                   "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\n"
                   "INSTRUMENTATION_CODE: 0\n")
        self.assertEqual("2441", read_headless_diagnostic_death(witness, challenge))
        for wrong in (witness.replace(challenge, "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"),
                      witness.replace("75\n", "73\n"),
                      witness.replace("Process crashed.", "No diagnostic death"),
                      witness.replace("diagnosticPid=2441", "diagnosticPid=0")):
            with self.assertRaises(RuntimeError):
                read_headless_diagnostic_death(wrong, challenge)

    def test_a_no_library_diagnostic_binds_both_readback_grant_observations(self):
        from run_recipe_process_diagnostic_ldplayer import reconciled_grant_inventory

        # The real permission parser is covered separately; this gate joins both records from the anchored readback.
        header = "ACTIVITY MANAGER URI PERMISSIONS (dumpsys activity permissions)"
        responses = [{"exit": 0, "stdout": header + f"\n{n}"} for n in (1, 2)]
        same = (("content://one", True, "com.android.externalstorage", 3),
                ("content://two", True, "com.android.externalstorage", 3))
        with patch("run_recipe_process_diagnostic_ldplayer.c.parse_app_persisted_grants", side_effect=[same, same]):
            self.assertEqual(same, reconciled_grant_inventory(responses))
        with patch("run_recipe_process_diagnostic_ldplayer.c.parse_app_persisted_grants", side_effect=[same, same[:1]]):
            with self.assertRaises(RuntimeError):
                reconciled_grant_inventory(responses)
        with patch("run_recipe_process_diagnostic_ldplayer.c.parse_app_persisted_grants", return_value=same):
            with self.assertRaises(RuntimeError):
                reconciled_grant_inventory(responses[:1])

    def test_recipe_death_admission_binds_both_build_artifacts_and_release_state(self):
        from run_selected_recipe_death_ldplayer import require_build_receipt, require_released_slot

        source = "a" * 40
        pair = {"app.pristinepage.debug": "b" * 64, "app.pristinepage.debug.test": "c" * 64}
        exact = json.dumps({"source": source, "sha256": pair}).encode("ascii")
        require_build_receipt(exact, source, pair)
        for payload, commit in ((exact, "f" * 40), (exact.replace(b"c" * 64, b"d" * 64), source)):
            with self.assertRaisesRegex(RuntimeError, "source and APK pair"):
                require_build_receipt(payload, commit, pair)
        with TemporaryDirectory(prefix="pristinepage-recipe-admission-test-") as temporary:
            history = Path(temporary)
            slot = history / "allocation-owner.json"
            slot.write_text('{"state":"released-with-unresolved-shutdown"}', encoding="ascii")
            with self.assertRaisesRegex(RuntimeError, "not released"):
                require_released_slot(history)
            slot.write_text('{"state":"released"}', encoding="ascii")
            blocker = history / "unrelated-guest.json"
            blocker.write_text('{"state":"shutdown_failed"}', encoding="ascii")
            with self.assertRaisesRegex(RuntimeError, "unresolved shared claim"):
                require_released_slot(history)
            blocker.write_text('{"state":"stopped-released"}', encoding="ascii")
            require_released_slot(history)

    def test_recipe_death_retry_reconciles_packages_before_using_nonstreaming(self):
        from run_selected_recipe_death_ldplayer import install_exact_absent_pair

        with TemporaryDirectory(prefix="pristinepage-install-test-") as temporary:
            artifacts = {}
            for package in ("app.pristinepage.debug", "app.pristinepage.debug.test"):
                path = Path(temporary) / f"{package}.apk"
                path.write_bytes(package.encode("ascii"))
                artifacts[package] = (path, sha256(path.read_bytes()).hexdigest())
            app, test = artifacts
            for before, expected in (({}, [app, test]), ({app: artifacts[app][1]}, [test]),
                                     ({app: "0" * 64}, None), ({test: artifacts[test][1]}, None)):
                with self.subTest(before=before):
                    installed, writes = dict(before), []

                    def adb(*args, **kwargs):
                        if args[:4] == ("shell", "pm", "list", "packages"):
                            return "".join(f"package:{name}\n" for name in installed)
                        self.assertEqual("install", args[0])
                        self.assertIn("--no-streaming", args)
                        self.assertIn("-R", args)
                        self.assertNotIn("-r", args)
                        package = args[-1].stem
                        self.assertEqual(package == test, "-t" in args)
                        self.assertNotIn(package, installed)
                        writes.append(package)
                        installed[package] = sha256(args[-1].read_bytes()).hexdigest()
                        return "Performing Push Install\nSuccess\n"

                    if expected is None:
                        with self.assertRaises(RuntimeError):
                            install_exact_absent_pair(adb, installed.__getitem__, artifacts, lambda: None, reconcile=True)
                        self.assertEqual([], writes)
                    else:
                        install_exact_absent_pair(adb, installed.__getitem__, artifacts, lambda: None, reconcile=True)
                        self.assertEqual(expected, writes)

    def test_recipe_install_resume_demands_positive_empty_session_inventory(self):
        from run_selected_recipe_death_ldplayer import require_idle_installer

        complete = "Active install sessions:\n\nHistorical install sessions:\n\nLegacy install sessions:\n  {}\n"
        require_idle_installer(lambda *args, **kw: complete)
        system = ("  Session 1829126036:\n"
                  "    userId=0 mOriginalInstallerUid=1000 mInstallerPackageName=com.android.coreservice mInstallerUid=1000 \n"
                  "    createdMillis=1795777943978 stageDir=/data/app/vmdl1829126036.tmp stageCid=null \n"
                  "    mode=1 installFlags=0x12 installLocation=1 sizeBytes=12698527 appPackageName=null appIcon=false appLabel=null \n"
                  "    mDestroyed=false mFds=0 mBridges=1 mFinalStatus=0 mFinalMessage=null \n")
        def dump(rows):
            return complete.replace("\n\nHistorical", f"\n{rows}\nHistorical")
        require_idle_installer(lambda *args, **kw: dump(system))
        for output in ("", "Active install sessions:\n", complete.replace("\n\nHistorical", "\n  Session 7:\n\nHistorical"),
                       complete.replace("  {}", "  {7=true}"), complete + "DUMP TIMEOUT\n",
                       dump(system.replace("com.android.coreservice", "com.android.shell")),
                       dump(system.replace("mInstallerUid=1000", "mInstallerUid=2000")),
                       dump(system.replace("appPackageName=null", "appPackageName=app.pristinepage.debug")),
                       dump(system.replace("sizeBytes=12698527", "sizeBytes=218798095")),
                       dump(system + "  Session 7:\n    unidentified\n")):
            with self.subTest(output=output), self.assertRaises(RuntimeError):
                require_idle_installer(lambda *args, **kw: output)

    def test_recipe_install_accepts_the_api28_help_exit_only_with_exact_no_replace_support(self):
        from run_selected_recipe_death_ldplayer import require_no_replace_install

        def sdk_help(*argv, allowed):
            self.assertEqual(("shell", "cmd", "package", "help"), argv)
            self.assertIn(255, allowed)
            return "Package manager (package) commands:\n      -R: disallow replacement of existing application\n"

        require_no_replace_install(sdk_help)
        with self.assertRaisesRegex(RuntimeError, "no-replace"):
            require_no_replace_install(lambda *args, **kw: "-R: replace existing application\n")

    def test_recipe_death_retry_accepts_only_the_first_uncertain_install_not_a_writer(self):
        from run_selected_recipe_death_ldplayer import require_initial_install_timeout

        adb = "C:/test/adb.exe"
        serial = "emulator-5556"
        app = "app.pristinepage.debug"
        retained = Path("synthetic") / f"{app}.apk"
        prefix = [adb, "-s", serial]
        probe = {"argv": [*prefix, "shell", "pm", "list", "packages", app], "exit": 0, "stdout": ""}
        install = {"argv": [*prefix, "install", str(retained)], "exit": None, "timeout": 120}
        require_initial_install_timeout([probe, install], prefix, retained)
        for trace in ([install], [probe, dict(install, exit=0)], [probe, install, install],
                      [probe, install, {"argv": [*prefix, "shell", "am", "instrument"]}],
                      [dict(probe, stdout=f"package:{app}"), install]):
            with self.subTest(trace=trace), self.assertRaises(RuntimeError):
                require_initial_install_timeout(trace, prefix, retained)

    def test_recipe_recovery_continuation_refuses_any_prior_cold_launch(self):
        from run_selected_recipe_death_ldplayer import require_recipe_death_handoff, c

        apk = [r"C:\LDPlayer\LDPlayer9\adb.exe", "-s", "emulator-5560"]
        output = "exact already authenticated writer transcript"
        writer = {"argv": [*apk, "shell", "am", "instrument", "-e", "class", c.RECIPE_DEATH_CASE], "exit": 0, "stdout": output}
        self.assertIsNone(require_recipe_death_handoff([writer], apk, output))
        for trace in ([writer, writer], [writer, {"argv": [*apk, "shell", "am", "instrument", c.RECIPE_COLD_CASE]}],
                      [dict(writer, stdout="unrelated crash")], [writer, {"argv": [*apk, "shell", "rm", "something"]}]):
            with self.subTest(trace=trace), self.assertRaises(RuntimeError):
                require_recipe_death_handoff(trace, apk, output)

    def test_recipe_reconnect_fingerprint_preserves_every_exact_starting_grant(self):
        from run_selected_recipe_death_ldplayer import grant_fingerprint

        read = ("content://com.android.externalstorage.documents/tree/home%3AOld", True, "com.android.externalstorage", 1)
        write = ("content://com.android.externalstorage.documents/tree/home%3AElse", True, "com.android.externalstorage", 3)
        self.assertEqual("badc91eb2b878a7fe58c5316db6054961065ecda5b3f012f0a669e1b875f5fe2",
                         grant_fingerprint((read, write)))
        self.assertEqual(sha256(b"").hexdigest(), grant_fingerprint(()))
        with self.assertRaises(RuntimeError):
            grant_fingerprint((read, read))

    def test_headless_writer_admission_accepts_only_a_new_test_apk_on_the_exact_prior_app(self):
        from run_selected_recipe_death_ldplayer import require_headless_test_successor
        from run_library_folder_picker_ldplayer import APP, TEST

        prior = {APP: "a" * 64, TEST: "b" * 64}
        require_headless_test_successor(prior, {APP: "a" * 64, TEST: "c" * 64})
        for candidate in (prior, {APP: "c" * 64, TEST: "d" * 64}, {TEST: "c" * 64}):
            with self.subTest(candidate=candidate), self.assertRaises(RuntimeError):
                require_headless_test_successor(prior, candidate)

    def test_main_settings_open_admits_only_a_standalone_fresh_graph(self):
        from run_library_folder_picker_ldplayer import MAIN_SETTINGS_OPEN_CASE, select_main_settings_open
        exact = Namespace(settings_open=True, fresh=True, previous=None, settings_backup=False, probe_write=False)
        self.assertEqual(MAIN_SETTINGS_OPEN_CASE, select_main_settings_open(exact))
        self.assertIsNone(select_main_settings_open(Namespace(settings_open=False)))
        for changed in ({"fresh": False}, {"previous": ["retained"]}, {"settings_backup": True}, {"probe_write": True}):
            with self.assertRaisesRegex(RuntimeError, "standalone fresh"):
                select_main_settings_open(Namespace(**(vars(exact) | changed)))

    def test_main_settings_open_can_use_the_exact_canceled_guest_before_first_install(self):
        from run_library_folder_picker_ldplayer import MAIN_SETTINGS_OPEN_CASE, SETTINGS_OPEN_CANCELED_GUEST, select_main_settings_open
        exact = Namespace(settings_open=True, settings_open_reuse=True, guest=SETTINGS_OPEN_CANCELED_GUEST,
                          fresh=False, previous=None)
        self.assertEqual(MAIN_SETTINGS_OPEN_CASE, select_main_settings_open(exact))
        for changed in ({"guest": "different"}, {"fresh": True}, {"previous": ["earlier.apk"]},
                        {"settings_open": False}, {"probe_write": True}):
            with self.assertRaisesRegex(RuntimeError, "standalone fresh"):
                select_main_settings_open(Namespace(**(vars(exact) | changed)))

    def test_main_settings_open_retry_requires_its_exact_preselection_failure_and_pair(self):
        from run_library_folder_picker_ldplayer import MAIN_SETTINGS_OPEN_CASE, SETTINGS_OPEN_CANCELED_GUEST, SETTINGS_OPEN_NAVIGATION_MANIFEST, SETTINGS_OPEN_MENU_MANIFEST, select_main_settings_open
        exact = Namespace(settings_open=True, fresh=False, settings_open_retry=SETTINGS_OPEN_NAVIGATION_MANIFEST,
                          guest=SETTINGS_OPEN_CANCELED_GUEST, previous=["app.apk", "test.apk"])
        self.assertEqual(MAIN_SETTINGS_OPEN_CASE, select_main_settings_open(exact))
        self.assertEqual(MAIN_SETTINGS_OPEN_CASE, select_main_settings_open(
            Namespace(**(vars(exact) | {"settings_open_retry": SETTINGS_OPEN_MENU_MANIFEST}))))
        for changed in ({"settings_open_retry": "f" * 64}, {"guest": "other"}, {"previous": None},
                        {"settings_open_reuse": True}, {"fresh": True}, {"backup_export": True}):
            with self.assertRaisesRegex(RuntimeError, "standalone fresh"):
                select_main_settings_open(Namespace(**(vars(exact) | changed)))

    def test_main_settings_open_retry_rejects_an_advanced_or_uncertain_pointer(self):
        from run_library_folder_picker_ldplayer import require_initial_settings_pointer
        def encoded(body):
            return body + sha256(body.encode("ascii")).hexdigest() + "\n"
        header = "pristinepage-active-library-v1\nb3d000d6-44ce-48f8-a66d-5737add1db3c\n"
        initial = encoded(header + "1\n-\n-\n")
        require_initial_settings_pointer(initial, ["active-library"])
        for pointer, leaves in ((encoded(header + "3\n-\n-\n"), ["active-library"]),
                                (initial, ["active-library", "default-origin"]),
                                (initial[:-3] + "ff\n", ["active-library"]), ("", [])):
            with self.assertRaisesRegex(RuntimeError, "unchanged initial Default"):
                require_initial_settings_pointer(pointer, leaves)

    def test_main_settings_apply_can_only_continue_the_exact_read_only_witness(self):
        from run_library_folder_picker_ldplayer import (MAIN_SETTINGS_APPLY_CASE, SETTINGS_APPLY_NAVIGATION_MANIFEST,
            SETTINGS_OPEN_CANCELED_GUEST, SETTINGS_OPEN_PASS_MANIFEST, select_main_settings_open)
        exact = Namespace(settings_open=False, fresh=False, settings_apply=SETTINGS_OPEN_PASS_MANIFEST,
                          guest=SETTINGS_OPEN_CANCELED_GUEST, previous=["app.apk", "test.apk"])
        self.assertEqual(MAIN_SETTINGS_APPLY_CASE, select_main_settings_open(exact))
        self.assertEqual(MAIN_SETTINGS_APPLY_CASE, select_main_settings_open(
            Namespace(**(vars(exact) | {"settings_apply_retry": SETTINGS_APPLY_NAVIGATION_MANIFEST}))))
        for changed in ({"settings_apply": "f" * 64}, {"guest": "other"}, {"previous": None},
                        {"settings_apply_retry": "f" * 64}, {"settings_open": True}, {"fresh": True}, {"probe_write": True}):
            with self.assertRaisesRegex(RuntimeError, "standalone selected Apply"):
                select_main_settings_open(Namespace(**(vars(exact) | changed)))

    def test_main_settings_apply_requires_exact_returned_default_and_origin(self):
        from run_library_folder_picker_ldplayer import require_returned_settings_pointer
        def encoded(library, activation):
            body = f"pristinepage-active-library-v1\n{library}\n{activation}\n-\n-\n"
            return body + sha256(body.encode("ascii")).hexdigest() + "\n"
        default = "b3d000d6-44ce-48f8-a66d-5737add1db3c"
        require_returned_settings_pointer(encoded(default, 3), encoded(default, 1), 3)
        for pointer, origin in ((encoded(default, 1), encoded(default, 1)),
                                (encoded(default, 3), encoded(default, 3)),
                                (encoded(default, 3), encoded("b3d000d7" + default[8:], 1))):
            with self.assertRaisesRegex(RuntimeError, "exact returned Default"):
                require_returned_settings_pointer(pointer, origin, 3)

    def test_main_settings_apply_refuses_an_unrelated_or_changed_cold_grant(self):
        from run_library_folder_picker_ldplayer import require_settings_apply_grants
        folder = "PristinePage-tree-6795e2ab4479"
        exact = (("content://com.android.externalstorage.documents/tree/home%3A" + folder, True,
                  "com.android.externalstorage", 3),)
        require_settings_apply_grants(exact, exact, folder)
        for observed in ((), (exact[0][:3] + (1,),), (exact[0][:1] + (False,) + exact[0][2:],),
                         (("content://com.android.externalstorage.documents/tree/home%3Aother", *exact[0][1:]),)):
            with self.assertRaisesRegex(RuntimeError, "exact retained grant"):
                require_settings_apply_grants(observed, exact, folder)

    def test_settings_apply_refuses_unsettled_private_writes_even_with_an_unchanged_pointer(self):
        from run_library_folder_picker_ldplayer import require_settings_apply_private_absence
        folder = "PristinePage-tree-ef264581e55a"
        stable = ["active-library", "default-origin"]
        require_settings_apply_private_absence(["library-settings"], stable, folder)
        for files, settings in (
            (["library-settings", "catalog-recipe-attempts-v1"], stable),
            (["library-settings", "catalog-revision-spends"], stable),
            (["library-settings", f"library-settings-apply-pointer-{folder}"], stable),
            (["library-settings"], stable + [".active-library-test.pending"]),
        ):
            with self.assertRaisesRegex(RuntimeError, "earlier selected recipe attempt"):
                require_settings_apply_private_absence(files, settings, folder)

    def test_settings_apply_failure_readback_does_not_hide_other_boundaries(self):
        from run_library_folder_picker_ldplayer import collect_settings_apply_boundary
        def refusal():
            raise RuntimeError("predecessor hash refused")
        boundary = collect_settings_apply_boundary(False, {
            "predecessorFilesUnchanged": refusal,
            "pointerActivation": lambda: "3",
            "generationMarkers": lambda: ["only-predecessor.complete"],
            "persistedGrantCount": lambda: 1,
        })
        self.assertEqual(boundary, {
            "instrumentationTerminated": False, "observationErrors": {"predecessorFilesUnchanged": "RuntimeError"},
            "pointerActivation": "3", "generationMarkers": ["only-predecessor.complete"], "persistedGrantCount": 1,
        })

    def test_cutover_continuation_accepts_only_an_unlaunched_observer_on_the_exact_installed_pair(self):
        from run_selected_folder_open_ldplayer import CONTROLS_CASE, CUTOVER_CASE, PREVIEW_PASS_SHA, verify_unlaunched_cutover
        pair = {"app.pristinepage.debug": "a" * 64, "app.pristinepage.debug.test": "b" * 64}
        guest, serial, folder = "test-guest", "emulator-5556", "PristinePage-tree-1234567890ab"
        record = {"source": "c" * 40, "predecessor": PREVIEW_PASS_SHA, "guest": guest, "reusedReadFixture": True, "previous": {}}
        transcript = (f"INSTRUMENTATION_STATUS: class={CONTROLS_CASE.split('#')[0]}\n"
                      f"INSTRUMENTATION_STATUS: test={CONTROLS_CASE.split('#')[1]}\n"
                      "INSTRUMENTATION_STATUS_CODE: 1\n"
                      f"INSTRUMENTATION_STATUS: class={CONTROLS_CASE.split('#')[0]}\n"
                      f"INSTRUMENTATION_STATUS: test={CONTROLS_CASE.split('#')[1]}\n"
                      "INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        command = ["adb", "-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class",
                   CONTROLS_CASE, "-e", "libraryFixtureFolder", folder,
                   "app.pristinepage.debug.test/androidx.test.runner.AndroidJUnitRunner"]
        trace = [
            {"argv": command, "exit": 0, "stdout": transcript},
            {"argv": ["adb", "-s", serial, "shell", "pidof", *pair], "exit": 0, "stdout": "4058\n"},
        ]
        verify_unlaunched_cutover(record, guest, serial, folder, record["source"], {}, pair, pair, transcript, trace)
        for changed in (trace + [{"argv": ["adb", "instrument", CUTOVER_CASE]}],
                        trace[:1], [trace[0], trace[1] | {"stdout": ""}],
                        trace + [{"argv": ["adb", "push", "payload"]}]):
            with self.assertRaisesRegex(RuntimeError, "unlaunched cutover"):
                verify_unlaunched_cutover(record, guest, serial, folder, record["source"], {}, pair, pair, transcript, changed)
        with self.assertRaisesRegex(RuntimeError, "unlaunched cutover"):
            verify_unlaunched_cutover(record, guest, serial, folder, record["source"], {}, pair,
                                     pair | {"app.pristinepage.debug.test": "d" * 64}, transcript, trace)

    def test_read_only_preview_batch_refuses_a_spent_or_incomplete_predecessor(self):
        from run_selected_folder_open_ldplayer import CASE, TEARDOWN_STOP_SHA, verify_preview_pass
        pair = {"app.pristinepage.debug": "a" * 64, "app.pristinepage.debug.test": "b" * 64}
        record = {"predecessor": TEARDOWN_STOP_SHA, "guest": "test-guest", "reusedReadFixture": True}
        outcome = {"passed": [CASE], "failed": [], "installedSha256": pair}
        preservation = dict(externalFixturesUnchanged=True, advancedReceiptUnchanged=True,
                            persistedGrantCount=0, ordinaryPointerAbsent=True)
        trace = [{"argv": ["adb", "-s", "emulator-5556", "shell", "am", "instrument", "-e", "class", CASE]}]
        verify_preview_pass(record, "test-guest", pair, outcome, preservation, trace)
        for incompatible in (outcome | {"failed": [CASE]}, outcome | {"installedSha256": {}}, outcome | {"passed": []}):
            with self.assertRaisesRegex(RuntimeError, "selected preview predecessor"):
                verify_preview_pass(record, "test-guest", pair, incompatible, preservation, trace)
        with self.assertRaisesRegex(RuntimeError, "selected preview predecessor"):
            verify_preview_pass(record, "test-guest", pair, outcome, preservation, trace + [{"argv": ["adb", "push", "x", "y"]}])

    def test_selected_open_teardown_retry_requires_exact_read_only_predecessor(self):
        from run_selected_folder_open_ldplayer import CASE, STAGING_STOP_SHA, verify_teardown_failure
        folder = "PristinePage-tree-1234567890ab"
        pair = {"app.pristinepage.debug": "a" * 64, "app.pristinepage.debug.test": "b" * 64}
        claim = {"name": "test-guest", "serial": "emulator-5556", "ownership_history": [{"generation": "previous"}]}
        record = {"predecessor": STAGING_STOP_SHA, "previous": pair, "guest": claim["name"], "reusedReadFixture": True}
        outcome = {"passed": [], "failed": [CASE], "installedSha256": pair}
        preservation = dict(externalFixturesUnchanged=True, advancedReceiptUnchanged=True,
                            persistedGrantCount=0, ordinaryPointerAbsent=True)
        transcript = ("java.lang.AssertionError: expected:<0> but was:<56>\n"
                      "LibraryFolderFilesJourneyTest.kt:1023")
        trace = [{"argv": ["adb", "-s", claim["serial"], "shell", "am", "instrument", "-w", "-r",
                          "-e", "class", CASE, "-e", "libraryFixtureFolder", folder,
                          "app.pristinepage.debug.test/androidx.test.runner.AndroidJUnitRunner"], "exit": 0}]
        verify_teardown_failure(record, claim, "previous", folder, pair, outcome, preservation, transcript, trace)
        for wrong in ([*trace, {"argv": ["adb", "push", "unknown", "fixture"]}],
                      [trace[0] | {"argv": [*trace[0]["argv"][:-2], "unverified", trace[0]["argv"][-1]]}]):
            with self.assertRaisesRegex(RuntimeError, "teardown predecessor"):
                verify_teardown_failure(record, claim, "previous", folder, pair, outcome, preservation, transcript, wrong)
        with self.assertRaisesRegex(RuntimeError, "teardown predecessor"):
            verify_teardown_failure(record, claim, "previous", folder, pair, outcome, preservation, "unrelated exception", trace)

    def test_native_preview_fixture_changes_only_the_recorded_pixel_binding(self):
        fingerprint = "android-imagedecoder-v2/api28/0123456789abcdef/srgb-straight-white-exif-v1"
        old_digest, old_payload, old_rows = synthetic_scan()
        digest, payload, rows = synthetic_scan(conversion=fingerprint)
        self.assertEqual((old_digest, old_payload), (digest, payload))
        self.assertEqual(old_rows[0], rows[0])
        self.assertIn(f"'{fingerprint}'", rows[1])
        self.assertIn("2981671c3ce9d742ecd1d6fc560562bffcd8d79a7522c91b859dadf108fa4cf2", rows[1])
        self.assertNotEqual(old_rows[-2], rows[-2])
        with self.assertRaises(ValueError):
            synthetic_scan(conversion="not a native policy")

    def test_bound_recipe_receipt_does_not_accept_mismatched_activation_or_catalog(self):
        from run_library_folder_picker_ldplayer import verify_bound_recipe_receipt
        library, prior, child, grant_id = map(self._uuid, (1, 2, 3, 4))
        old_marker = f"pristinepage-library-v1\n{library}\n{prior}\n-\n8\n512\n{'a' * 64}\n"
        new_marker = f"pristinepage-library-v1\n{library}\n{child}\n{prior}\n8\n512\n{'b' * 64}\n"
        uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FSynthetic"
        def signed(body):
            return body + sha256(body.encode("ascii")).hexdigest() + "\n"
        grant = signed(f"pristinepage-library-grant-v1\n{grant_id}\n3\n{uri}\n")
        grant_hash = sha256((grant + old_marker).encode("ascii")).hexdigest()
        pointer = signed(f"pristinepage-active-library-v2\n{library}\n2\n{grant_id}\n{prior}\n{grant_hash}\n")
        intent = f"pristinepage-recipe-edit-intent-v1\n2\n{grant_id}\n{grant_hash}\n{'d' * 64}\n{old_marker}{new_marker}"
        completion = f"pristinepage-recipe-edit-complete-v1\n{sha256(intent.encode('ascii')).hexdigest()}\n"
        verify_bound_recipe_receipt(intent, completion, old_marker, new_marker, pointer, grant)
        activated_hash = sha256((grant + new_marker).encode("ascii")).hexdigest()
        activated = signed(f"pristinepage-active-library-v2\n{library}\n3\n{grant_id}\n{child}\n{activated_hash}\n")
        verify_bound_recipe_receipt(intent, completion, old_marker, new_marker, activated, grant, advanced=True)
        for wrong in (pointer, activated.replace(f"\n{child}\n", f"\n{prior}\n"), activated.replace("\n3\n", "\n4\n")):
            with self.assertRaisesRegex(RuntimeError, "bound recipe receipt"):
                verify_bound_recipe_receipt(intent, completion, old_marker, new_marker, wrong, grant, advanced=True)
        for bad in (intent.replace("\n2\n", "\n3\n", 1), intent.replace("b" * 64, "c" * 64)):
            forged = f"pristinepage-recipe-edit-complete-v1\n{sha256(bad.encode('ascii')).hexdigest()}\n"
            with self.assertRaisesRegex(RuntimeError, "bound recipe receipt"):
                verify_bound_recipe_receipt(bad, forged, old_marker, new_marker, pointer, grant)

    def test_bound_recipe_grant_names_the_exact_child_in_either_files_root(self):
        from run_library_folder_picker_ldplayer import require_bound_recipe_grant_destination
        left = "/sdcard/Documents/PristinePage-tree-1234567890ab/Library-Left-1234567890ab"
        prefix = "content://com.android.externalstorage.documents/tree/"
        child = "PristinePage-tree-1234567890ab%2FLibrary-Left-1234567890ab"
        for exact in ("home%3A" + child, "primary%3ADocuments%2F" + child):
            require_bound_recipe_grant_destination(prefix + exact, left)
        for wrong in ("home%3A" + child.replace("Left", "Right"), "home%3ADocuments%2F" + child,
                      "home%3A" + child + "?copy=1", "home%3A" + child.replace("%2F", "/"),
                      "primary%3A" + child):
            with self.subTest(wrong=wrong), self.assertRaisesRegex(RuntimeError, "exact Files-selected"):
                require_bound_recipe_grant_destination(prefix + wrong, left)

    def test_bound_edit_recovery_requires_sole_successful_instrumentation_for_the_spent_attempt(self):
        from run_library_folder_picker_ldplayer import BOUND_RECIPE_CASE, RUNNER, require_bound_recovery_writer
        operation = self._uuid(3)
        folder = "PristinePage-tree-1234567890ab"
        call = {"argv": ["adb.exe", "-s", "emulator-5554", "shell", "am", "instrument", "-w", "-r",
                         "-e", "class", BOUND_RECIPE_CASE, "-e", "libraryFixtureFolder", folder,
                         "-e", "librarySelectedAppendOperation", operation, RUNNER], "exit": 0}
        require_bound_recovery_writer([call], "emulator-5554", folder, operation)
        for unexpected in ([], [call, call], [call | {"exit": 1}], [call | {"argv": call["argv"][:-2] + [self._uuid(5), RUNNER]}]):
            with self.subTest(unexpected=unexpected), self.assertRaisesRegex(RuntimeError, "sole spent bound writer"):
                require_bound_recovery_writer(unexpected, "emulator-5554", folder, operation)

    def test_fresh_recipe_witness_requires_only_its_own_new_private_scope(self):
        from run_library_folder_picker_ldplayer import verify_fresh_recipe_scope
        scope = "library-selected-editor-7bde9de8-6e8e-4a84-9ec3-25a58670daeb"
        before = {"existing-synthetic-control"}
        verify_fresh_recipe_scope(before, before | {scope}, scope)
        verify_fresh_recipe_scope(before, before, scope, expect_created=False)
        verify_fresh_recipe_scope(before, before | {scope}, scope, expect_created=False)
        with self.assertRaisesRegex(RuntimeError, "fresh selected edit"):
            verify_fresh_recipe_scope(before, before | {"library-settings"}, scope, expect_created=False)
        for prior, actual in ((before, before), (before, {scope}), (before, before | {scope, "library-settings"}),
                              (before | {scope}, before | {scope})):
            with self.subTest(prior=prior, actual=actual), self.assertRaisesRegex(RuntimeError, "fresh selected edit"):
                verify_fresh_recipe_scope(prior, actual, scope)

    def test_recipe_boot_retry_requires_no_android_command_and_no_usable_serial(self):
        from run_library_folder_picker_ldplayer import verify_selected_recipe_boot_only_trace
        trace = [
            {"argv": ["adb.exe", "version"], "exit": 0},
            {"argv": ["ldconsole.exe", "launch", "--index", "4"], "exit": 0},
            {"argv": ["ldconsole.exe", "adb", "--index", "4", "--command", "get-serialno"],
             "exit": 0, "stderr": "error: device offline"},
            {"argv": ["ldconsole.exe", "quit", "--index", "4"], "exit": 0},
        ]
        verify_selected_recipe_boot_only_trace(trace, 4)
        changed = trace[2] | {"stdout": "emulator-5554", "stderr": ""}
        guest_read = {"argv": ["adb.exe", "-s", "emulator-5554", "shell", "pm", "path", "android"], "exit": 0}
        guest_install = {"argv": ["adb.exe", "-s", "emulator-5554", "install", "candidate.apk"], "exit": 0}
        for unexpected in (changed, guest_read, guest_install):
            with self.subTest(unexpected=unexpected), self.assertRaisesRegex(RuntimeError, "boot-only"):
                verify_selected_recipe_boot_only_trace([*trace[:2], unexpected, *trace[2:]], 4)

    def test_selected_recipe_admission_refuses_a_candidate_pair_or_drifted_retained_state(self):
        from run_library_folder_picker_ldplayer import require_selected_recipe_predecessor
        pair = {"app": "prior", "test": "prior-test"}
        ordinary = {"pointer": "prior-pointer"}
        grants = {"quantity": 1, "sha256": "original-grant-digest"}
        require_selected_recipe_predecessor(pair, pair, ordinary, ordinary, grants, grants)
        for actual in (({"app": "candidate", "test": "candidate-test"}, ordinary, grants),
                       (pair, {"pointer": "different"}, grants),
                       (pair, ordinary, {"quantity": 1, "sha256": "different"})):
            with self.subTest(actual=actual), self.assertRaisesRegex(RuntimeError, "selected edit predecessor"):
                require_selected_recipe_predecessor(actual[0], pair, actual[1], ordinary, actual[2], grants)

    def test_repeat_refuses_contradictory_release_and_cleanup_metadata(self):
        original = dict(name="synthetic", installation="installed", index=3, created="creation", worktree="owned",
                        purpose="library", api=28, created_by_agent=True, generation="exact", runtime_processes=[[15, 42], [17, 47]])
        stopped = original | dict(state="stopped-released", claim_generation="exact", shutdown_verified=True,
                                  shutdown_ready=True, evidence_saved=True, owner=None, consumers=[], reservedKiB=0,
                                  keep_running=False, handoff_to=None, shutdown_processes=original["runtime_processes"],
                                  cleanup_attempt={"generation": "exact", "state": "completed"})
        verify_released_selected_repeat_guest(original, stopped)
        for mismatch in (dict(claim_generation="later"), dict(consumers=["work"]), dict(reservedKiB=4),
                         dict(cleanup_attempt={"generation": "exact", "state": "running"}), dict(evidence_saved=False)):
            with self.assertRaisesRegex(RuntimeError, "same-generation"):
                verify_released_selected_repeat_guest(original, stopped | mismatch)

    def test_bound_edit_reuses_only_the_exact_anchored_synchronous_release(self):
        from run_library_folder_picker_ldplayer import verify_bound_recipe_release
        original = dict(name="synthetic", installation="installed", index=3, created="creation", worktree="owned",
                        purpose="library", api=28, created_by_agent=True, generation="exact", runtime_processes=[[15, 42], [17, 47]])
        snapshot = original | dict(state="shutdown_ready", claim_generation="exact", shutdown_verified=False,
                                   shutdown_ready=True, evidence_saved=True, owner="writer", reservedKiB=0,
                                   keep_running=False, handoff_to=None, shutdown_processes=original["runtime_processes"],
                                   cleanup_attempt={"generation": "exact", "state": "running", "token": "cleanup"})
        manifest = Path("retained-manifest.json").resolve()
        stopped = snapshot | dict(owner=None, state="stopped-released", shutdown_verified=True, stopped="stopped",
                                  runtime_evidence=str(manifest),
                                  cleanup_attempt=snapshot["cleanup_attempt"] | {"state": "completed", "finished": "stopped"})
        verify_bound_recipe_release(original, stopped, manifest, snapshot)
        verify_bound_recipe_release(original, stopped | {"consumers": []}, manifest, snapshot)
        for bad in (stopped | {"consumers": ["live"]}, stopped | {"consumers": None},
                    stopped | {"runtime_evidence": str(manifest.with_name("unrelated.json"))},
                    stopped | {"cleanup_attempt": stopped["cleanup_attempt"] | {"token": "different"}},
                    stopped | {"ownership_history": [{"owner": "other"}]}):
            with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                verify_bound_recipe_release(original, bad, manifest, snapshot)
        with self.assertRaisesRegex(RuntimeError, "same-generation"):
            verify_released_selected_repeat_guest(original, stopped)
        with self.assertRaises(RuntimeError):
            verify_bound_recipe_release(original, stopped, manifest, snapshot | {"consumers": ["live"]})

    def test_advanced_edit_only_accepts_the_named_intervening_release_and_pinned_bound_history(self):
        from run_library_folder_picker_ldplayer import verify_advanced_recipe_release
        original = dict(name="synthetic", installation="installed", index=3, created="creation", worktree="owned",
                        purpose="library", api=28, created_by_agent=True, generation=self._uuid(1), runtime_processes=[[15, 42], [17, 47]])
        snapshot = original | dict(state="shutdown_ready", claim_generation=original["generation"], shutdown_verified=False,
                                  shutdown_ready=True, evidence_saved=True, owner="other", reservedKiB=0,
                                  keep_running=False, handoff_to=None, shutdown_processes=original["runtime_processes"],
                                  cleanup_attempt={"generation": original["generation"], "state": "running", "token": "exact"})
        stopped = snapshot | dict(state="stopped-released", owner=None, stopped="done", shutdown_verified=True,
                                  cleanup_attempt=snapshot["cleanup_attempt"] | {"state": "completed", "finished": "done"})
        prior = {k: stopped[k] for k in ("generation", "owner", "state", "worktree", "purpose", "shutdown_processes", "stopped", "cleanup_attempt")}
        generation = self._uuid(2)
        processes = [[25, 52], [27, 57]]
        later = stopped | dict(generation=generation, claim_generation=generation, worktree="other", consumers=[],
                               runtime_processes=processes, shutdown_processes=processes, ownership_history=[prior],
                               cleanup_attempt={"generation": generation, "state": "completed", "finished": "done"})
        manifest = Path("retained-advance-predecessor.json").resolve()
        verify_advanced_recipe_release(original, later, manifest, snapshot, [generation])
        final = self._uuid(3)
        interim = {k: later[k] for k in prior} | {"stopped": "interim complete"}
        latest = later | dict(generation=final, claim_generation=final, ownership_history=[prior, interim],
                              cleanup_attempt={"generation": final, "state": "completed"})
        verify_advanced_recipe_release(original, latest, manifest, snapshot, [generation, final])
        for named, record in (([final], latest), ([generation, final], latest | {"ownership_history": [prior, interim | {"owner": "active"}]}),
                              ([final], later), ([generation], later | {"consumers": ["live"]}),
                              ([generation], later | {"ownership_history": [prior | {"shutdown_processes": processes}]}),
                              ([generation], later | {"ownership_history": [prior | {"cleanup_attempt": prior["cleanup_attempt"] | {"token": "other"}}]})):
            with self.subTest(named=named, record=record), self.assertRaises(RuntimeError):
                verify_advanced_recipe_release(original, record, manifest, snapshot, named)

    def test_repeat_refuses_grant_mode_drift_before_the_new_fixture_is_written(self):
        from run_library_folder_picker_ldplayer import APP, URI_PERMISSIONS_HEADER
        initial = (f"{URI_PERMISSIONS_HEADER}\n  Granted Uri Permissions:\n  * UID 10234 holds:\n"
                   "    UriPermission{123 content://synthetic/tree/folder [user 0] [prefix]}\n"
                   f"      targetUserId=0 sourcePkg=synthetic.docs targetPkg={APP}\n"
                   "      mode=0x3 owned=0x0 global=0x0 persistable=0x3 persisted=0x3 persistedCreate=42\n"
                   "-------------------------------------------------------------------------------\n")
        before = parse_app_persisted_grants(initial)
        require_same_repeat_grants(before, parse_app_persisted_grants(initial.replace("UriPermission{123", "UriPermission{456")))
        after = parse_app_persisted_grants(initial.replace("persisted=0x3", "persisted=0x1"))
        def deny_write(*args, **kwargs):
            self.fail("The new fixture was touched before checking its preserved permissions")
        folder = "PristinePage-tree-0123456789ab"
        with self.assertRaisesRegex(RuntimeError, "persisted grant inventory changed"):
            stage_independent_fixture_pair(deny_write, f"/sdcard/Documents/{folder}", folder, (("left", {}), ("right", {})),
                                           lambda: require_same_repeat_grants(before, after))
        for wrong in (initial.replace(f" targetPkg={APP}", " targetPkg=foreign.app"), initial.rsplit("\n", 2)[0]):
            with self.assertRaisesRegex(RuntimeError, "package-scoped"):
                parse_app_persisted_grants(wrong)

    def test_correctly_named_spend_cannot_authorize_a_different_payload(self):
        key = sha256(b"catalogs/exact.sqlite").hexdigest()
        good = f"pristinepage-library-move-spent-v1\n{key}\n{'b' * 64}\n42:15\n{'c' * 64}\n512\n"
        verify_library_move_spend(good, key, 512, "c" * 64)
        for wrong in (good.replace("c" * 64, "d" * 64), good.replace("\n512\n", "\n513\n"), good.replace("42:15", "42:0")):
            with self.assertRaisesRegex(RuntimeError, "move spend"):
                verify_library_move_spend(wrong, key, 512, "c" * 64)

    def test_repeat_mode_is_not_allowed_to_accept_a_reassigned_or_failed_prior_attempt(self):
        self.assertTrue(select_selected_repeat(True, selected_append=True, reassigned=None, failed_host=False))
        for selected_append, reassigned, failed in ((False, None, False), (True, self._uuid(9), False), (True, None, True)):
            with self.assertRaisesRegex(RuntimeError, "exact successful predecessor"):
                select_selected_repeat(True, selected_append=selected_append, reassigned=reassigned, failed_host=failed)

    def test_selected_delivery_death_requires_its_own_case_id_and_exact_crash(self):
        from run_library_folder_picker_ldplayer import read_selected_delivery_death
        operation = self._uuid(7)
        start = ("INSTRUMENTATION_STATUS: class=app.pristinepage.LibraryFolderFilesJourneyTest\n"
                 "INSTRUMENTATION_STATUS: test=endsProcessAfterSelectedAppendCompletionBeforeDelivery\n"
                 "INSTRUMENTATION_STATUS_CODE: 1\n")
        boundary = (f"INSTRUMENTATION_STATUS: selectedAppendDeathOperation={operation}\n"
                    "INSTRUMENTATION_STATUS: selectedAppendDeathPid=2345\n"
                    f"INSTRUMENTATION_STATUS: selectedAppendDeathGrantInventory={'a' * 64}\n"
                    "INSTRUMENTATION_STATUS_CODE: 72\n")
        crash = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
        self.assertEqual(("2345", "a" * 64), read_selected_delivery_death(start + boundary + crash, operation))
        for output in (start + crash, start + boundary * 2 + crash, start + boundary,
                       start + boundary.replace("2345", "0") + crash,
                       start + boundary.replace(operation, self._uuid(8)) + crash,
                       start.replace("BeforeDelivery", "WrongBoundary") + boundary + crash):
            with self.assertRaisesRegex(RuntimeError, "exact selected append checkpoint"):
                read_selected_delivery_death(output, operation)

    def test_selected_death_is_not_a_repeat_or_reassignment_mode(self):
        from run_library_folder_picker_ldplayer import select_selected_death
        self.assertTrue(select_selected_death(True, selected_append=True, repeat=False, reassigned=None, failed_host=False))
        for append, repeat, reassigned, failed in ((False, False, None, False), (True, True, None, False),
                                                   (True, False, self._uuid(9), False), (True, False, None, True)):
            with self.assertRaisesRegex(RuntimeError, "exact repeat predecessor"):
                select_selected_death(True, selected_append=append, repeat=repeat, reassigned=reassigned, failed_host=failed)

    def test_unexplained_successor_process_never_starts_cold_or_replays_writer(self):
        from run_library_folder_picker_ldplayer import exercise_selected_delivery_death, SELECTED_DEATH_CASE
        folder, operation = "PristinePage-tree-0123456789ab", self._uuid(7)
        commands = []

        def adb(*args, **kwargs):
            commands.append(args)
            if args[:2] == ("shell", "pidof"):
                return "3456\n" if any("instrument" in call for call in commands) else ""
            if args[0] == "shell" and "ps -A" in args[1]:
                return ""
            if args[1:3] == ("am", "instrument"):
                return "captured"
            if "run-as" in args and "ls" in args:
                return ""
            self.fail(f"Unadmitted command: {args}")

        with (TemporaryDirectory(prefix="pristinepage-selected-death-test-") as temporary,
              patch("run_library_folder_picker_ldplayer.verify_unchanged_settings_destination"),
              patch("run_library_folder_picker_ldplayer.read_app_persisted_grants", return_value=()),
              patch("run_library_folder_picker_ldplayer.recheck_target"),
              patch("run_library_folder_picker_ldplayer.read_selected_delivery_death", return_value=("2345", "a" * 64)),
              patch("run_library_folder_picker_ldplayer.observe_selected_history", side_effect=AssertionError("Must not inspect before cold admission"))):
            class Run:
                def path(self, name):
                    return Path(temporary) / name

                def save(self, path, record, *, durable):
                    path.write_text(json.dumps(record), encoding="utf8")

            (Path(temporary) / "evidence").mkdir()
            with self.assertRaisesRegex(RuntimeError, "process absence"):
                exercise_selected_delivery_death(Run(), adb, None, Path(temporary) / "evidence",
                                                  f"/sdcard/Documents/{folder}", folder, {}, {}, {}, operation, ())
            self.assertTrue((Path(temporary) / "selected-death-attempt.json").is_file())
        instruments = [call for call in commands if "instrument" in call]
        self.assertEqual(1, len(instruments))
        self.assertIn(SELECTED_DEATH_CASE, instruments[0])
        self.assertFalse(any("force-stop" in call for call in commands))

    def test_selected_cold_admission_requires_positive_absence_not_empty_or_failed_output(self):
        from run_library_folder_picker_ldplayer import require_selected_cold_process
        def result(reply):
            def command(mode, script, **kwargs):
                self.assertEqual("shell", mode)
                self.assertIn("ps -A -o PID,NAME 2>&1", script)
                self.assertIn("2345", script)
                self.assertIn("app.pristinepage.debug.test", script)
                return reply
            return command
        require_selected_cold_process(result("selected-processes-absent:2345\n"), "2345")
        for reply in ("", "ps: invalid option\n", "selected-processes-absent:3456\n", "selected-processes-absent:2345\nerror\n"):
            with self.assertRaisesRegex(RuntimeError, "process absence"):
                require_selected_cold_process(result(reply), "2345")

    def test_retained_append_death_refuses_any_unexpected_replay_or_cold_launch(self):
        from run_library_folder_picker_ldplayer import verify_selected_death_handoff_trace, SELECTED_DEATH_CASE, SELECTED_DEATH_RECOVERY_CASE
        writer = {"argv": ["adb", "shell", "am", "instrument", "-w", "-r", "-e", "class", SELECTED_DEATH_CASE], "exit": 0}
        refused = {"argv": ["adb", "shell", "rows=$(ps -A -o PID,NAME 2>&1)"], "exit": 71, "stdout": "", "stderr": ""}
        verify_selected_death_handoff_trace([writer, refused])
        for trace in ([writer, writer, refused], [writer, refused | {"exit": 0}], [refused, writer],
                      [writer, refused, writer | {"argv": writer["argv"][:-1] + [SELECTED_DEATH_RECOVERY_CASE]}],
                      [writer, refused, {"argv": ["adb", "shell", "am", "force-stop", "app.pristinepage.debug"]}]):
            with self.assertRaisesRegex(RuntimeError, "exact interrupted selected append"):
                verify_selected_death_handoff_trace(trace)

    def test_selected_death_prior_evidence_refuses_already_changed_spend_bytes_and_grants(self):
        from run_library_folder_picker_ldplayer import require_selected_death_prior_evidence
        records = [{"operation": "one"}, {"operation": "two"}]
        expected = {"grants": {"quantity": 0, "sha256": "a" * 64}, "legacy": {"older": "b" * 64},
                    "spends": {"one": {"leaf": "c" * 64}, "two": {"leaf": "d" * 64}}}
        observed = (records, {op: {"spends": leaves} for op, leaves in expected["spends"].items()})
        require_selected_death_prior_evidence(expected, expected["grants"], expected["legacy"], observed)
        for grants, legacy, snapshot in (
            (expected["grants"] | {"quantity": 1}, expected["legacy"], observed),
            (expected["grants"], {"older": "e" * 64}, observed),
            (expected["grants"], expected["legacy"], (records, observed[1] | {"one": {"spends": {"leaf": "f" * 64}}})),
        ):
            with self.assertRaisesRegex(RuntimeError, "pinned selected repeat evidence"):
                require_selected_death_prior_evidence(expected, grants, legacy, snapshot)

    def test_repeat_receipt_requires_the_exact_intent_and_all_three_markers(self):
        def marker(suffix, predecessor):
            return (f"pristinepage-library-v1\n{self._uuid(99)}\n{self._uuid(suffix)}\n{predecessor}\n"
                    f"8\n512\n{'c' * 64}\n")

        # Distinguish input markers solely by exact generation and predecessor fields.
        baseline, incoming, child = marker(1, "-"), marker(2, "-"), marker(3, self._uuid(1))
        intent = "pristinepage-library-copy-intent-v1\n" + "a" * 64 + "\n" + "b" * 64 + "\n" + baseline + incoming + child
        receipt = "pristinepage-selected-merge-complete-v1\n" + intent
        self.assertEqual(("a" * 64, "b" * 64), verify_selected_append_records(intent, receipt, baseline, incoming, child))
        for wrong_intent, wrong_receipt, wrong_child in (
            (intent + "\n", receipt, child),
            (intent, receipt.replace("b" * 64, "d" * 64), child),
            (intent, receipt, marker(4, self._uuid(1))),
        ):
            with self.assertRaisesRegex(RuntimeError, "selected append"):
                verify_selected_append_records(wrong_intent, wrong_receipt, baseline, incoming, wrong_child)

    def test_selected_settings_import_completion_binds_the_issuing_pointer_and_cannot_use_the_detached_format(self):
        from run_library_folder_picker_ldplayer import move_pointer, verify_settings_import_records

        def marker(library, generation, predecessor="-"):
            return (f"pristinepage-library-v1\n{self._uuid(library)}\n{self._uuid(generation)}\n{predecessor}\n"
                    f"8\n512\n{'c' * 64}\n")

        baseline = marker(99, 1)
        incoming = marker(98, 2)
        child = marker(99, 3, self._uuid(1))
        grant_body = ("pristinepage-library-grant-v1\n" + self._uuid(4) +
                      "\n3\ncontent://com.android.externalstorage.documents/tree/primary%3ADocuments%2FTarget\n")
        grant = grant_body + sha256(grant_body.encode("ascii")).hexdigest() + "\n"
        issuing = move_pointer(baseline, 13, grant)
        parsed = issuing.splitlines()
        header = "pristinepage-selected-library-import-intent-v1\n"
        completed = "pristinepage-selected-import-complete-v1\n"
        roots = ("a" * 64, "b" * 64)
        intent = header + "\n".join((*roots, "13", parsed[5])) + "\n" + baseline + incoming + child
        self.assertEqual(roots, verify_settings_import_records(intent, completed + intent, baseline, incoming, child, grant, issuing))
        detached = "pristinepage-library-copy-intent-v1\n" + "\n".join(roots) + "\n" + baseline + incoming + child
        for candidate, receipt, prior in (
            (detached, "pristinepage-selected-merge-complete-v1\n" + detached, issuing),
            (intent, "pristinepage-selected-merge-complete-v1\n" + intent, issuing),
            (intent, completed + intent, move_pointer(baseline, 14, grant)),
            (intent, completed + intent, move_pointer(child, 13, grant)),
            (intent, completed + intent, issuing.replace(parsed[5], "e" * 64)),
        ):
            with self.assertRaisesRegex(RuntimeError, "Settings Import"):
                verify_settings_import_records(candidate, receipt, baseline, incoming, child, grant, prior)

    def test_selected_history_reads_no_unbounded_record(self):
        from run_library_folder_picker_ldplayer import read_selected_history_record
        path = "generations/synthetic.complete"
        for claimed in ("0", "257", "12 unexpected", "1"):
            calls = []
            def command(*args):
                calls.append(args)
                if args[0] == "stat":
                    return claimed
                return "too many bytes\n"
            with self.assertRaisesRegex(RuntimeError, "selected history record"):
                read_selected_history_record(command, path, 256)
            self.assertEqual(2 if claimed == "1" else 1, len(calls))

    @staticmethod
    def _uuid(suffix):
        return f"10000000-0000-4000-8000-{suffix:012d}"

    def test_derived_roots_admits_only_the_two_selection_witness(self):
        case = "app.pristinepage.LibraryFolderFilesJourneyTest#separatesIndependentlySelectedRootsWithoutAParentGrant"
        self.assertEqual((case,), select_independent_roots(True, False, derived=True))
        for enabled, mixed in ((False, False), (True, True)):
            with self.assertRaisesRegex(RuntimeError, "standalone"):
                select_independent_roots(enabled, mixed, derived=True)

    def test_selected_append_needs_the_standalone_derived_lane(self):
        case = "app.pristinepage.LibraryFolderFilesJourneyTest#selectedFilesMergeAppendsOnlyTheMissingOriginalAndKeepsItsPredecessor"
        self.assertEqual((case,), select_independent_roots(True, False, derived=True, append=True))
        for enabled, mixed, derived in ((False, False, True), (True, True, True), (True, False, False)):
            with self.assertRaisesRegex(RuntimeError, "standalone"):
                select_independent_roots(enabled, mixed, derived=derived, append=True)

    def test_selected_recipe_oracle_checks_both_transitions_and_preserves_prior_undo(self):
        from run_library_folder_picker_ldplayer import verify_selected_recipe_catalog
        from make_library_folder_picker_fixture import make_fixture, synthetic_scan
        with TemporaryDirectory(prefix="pristinepage-recipe-oracle-") as temporary:
            root = Path(temporary)
            before = root / "baseline"
            make_fixture(before, with_scan=True)
            baseline, = (before / "catalogs").glob("*.sqlite")
            predecessor = baseline
            for issuing, turns, saved, timestamp, refs in ((2, 2, 3, 20, 5), (3, 3, 4, 30, 7)):
                candidate = root / f"edited-{saved}.sqlite"
                shutil.copyfile(predecessor, candidate)
                with closing(sqlite3.connect(candidate)) as db:
                    document, = db.execute("SELECT documentId FROM Document").fetchone()
                    page, source = db.execute("SELECT pageId,sourceId FROM Page").fetchone()
                    prior, = db.execute("SELECT canonicalRecipe FROM RecipeRevision WHERE recipeRevision=?", (issuing,)).fetchone()
                    recipe = json.loads(prior)
                    recipe["geometry"]["outputQuarterTurns"] = turns
                    encoded = json.dumps(recipe, sort_keys=True, separators=(",", ":")).encode()
                    digest = sha256(b"pristinepage-recipe-json-v1\0" + len(encoded).to_bytes(4, "big") + encoded).hexdigest()
                    db.execute("INSERT INTO RecipeRevision VALUES (?,?,?,1,?,?,?,?)",
                               (page, saved, source, encoded, digest, issuing, timestamp))
                    db.execute("UPDATE Document SET documentRevision=?,updatedAt=?", (saved, timestamp))
                    db.execute("UPDATE Page SET currentRecipeRevision=?", (saved,))
                    def state(revision):
                        return json.dumps(dict(version=1, pages=[dict(pageId=page, sourceId=source, recipeRevision=revision)]),
                                          separators=(",", ":")).encode()
                    undo = self._uuid(saved + 5)
                    db.execute("INSERT INTO UndoEntry VALUES (?,?,?,?, 'RECIPE_EDIT',?,?,'AVAILABLE')",
                               (undo, document, state(issuing), state(saved), saved, 86_400_000 + timestamp))
                    db.execute("INSERT INTO SourceReference VALUES ('RECIPE_HISTORY',?,?,?)", (f"recipe-v1/{page}/{saved}", source, timestamp))
                    db.execute("INSERT INTO SourceReference VALUES ('UNDO',?,?,?)", (undo, source, timestamp))
                    db.execute("UPDATE Source SET refCount=?", (refs,))
                    db.commit()
                good = candidate.read_bytes()
                before_bytes = predecessor.read_bytes()
                verify_selected_recipe_catalog(candidate, predecessor, synthetic_scan()[0], issuing_revision=issuing)
                self.assertEqual(good, candidate.read_bytes())
                self.assertEqual(before_bytes, predecessor.read_bytes())
                for sql in ("UPDATE Document SET title='Synthetic'",
                            "UPDATE UndoEntry SET afterState=beforeState WHERE appliedDocumentRevision=3",
                            "UPDATE RecipeRevision SET parentRevision=1 WHERE recipeRevision=3",
                            "UPDATE Source SET refCount=3"):
                    candidate.write_bytes(good)
                    with closing(sqlite3.connect(candidate)) as db:
                        db.execute(sql)
                        db.commit()
                    with self.subTest(issuing=issuing, mutation=sql), self.assertRaisesRegex(RuntimeError, "selected recipe catalog"):
                        verify_selected_recipe_catalog(candidate, predecessor, synthetic_scan()[0], issuing_revision=issuing)
                candidate.write_bytes(good)
                predecessor = candidate

    def test_selected_append_host_oracle_rejects_missing_recipe_history(self):
        with TemporaryDirectory(prefix="pristinepage-append-catalog-test-") as temporary:
            path = Path(temporary) / "catalog.sqlite"
            with closing(sqlite3.connect(path)) as db:
                db.executescript("""
                    CREATE TABLE Document(documentId, title);
                    CREATE TABLE Page(pageId, documentId, sourceId, ordinal, currentRecipeRevision);
                    CREATE TABLE LibraryScanName(pageId, filename);
                    CREATE TABLE Source(sourceId, sourceBlobId);
                    CREATE TABLE SourceBlob(sourceBlobId, byteSha256);
                    CREATE TABLE RecipeRevision(pageId, recipeRevision, parentRevision);
                    INSERT INTO Document VALUES(1,'Synthetic folder test');
                    INSERT INTO Page VALUES(9,1,7,0,2),(2,1,8,1,2);
                    INSERT INTO LibraryScanName VALUES(9,'Synthetic.png'),(2,'Additional synthetic.png');
                    INSERT INTO Source VALUES(7,17),(8,18);
                    INSERT INTO SourceBlob VALUES(17,'old'),(18,'incoming');
                    INSERT INTO RecipeRevision VALUES(9,1,NULL),(9,2,1),(2,1,NULL),(2,2,1);
                """)
                verify_selected_append_catalog(path, "old", "incoming")
                with self.assertRaisesRegex(RuntimeError, "recipe history"):
                    verify_selected_append_catalog(path, "old", "incoming", repeated=True)
                db.executescript("""
                    UPDATE Page SET currentRecipeRevision=4 WHERE pageId=2;
                    INSERT INTO RecipeRevision VALUES(2,3,NULL),(2,4,3);
                """)
                verify_selected_append_catalog(path, "old", "incoming", repeated=True)
                db.execute("UPDATE RecipeRevision SET parentRevision=1 WHERE pageId=2 AND recipeRevision=4")
                db.commit()
                with self.assertRaisesRegex(RuntimeError, "recipe history"):
                    verify_selected_append_catalog(path, "old", "incoming", repeated=True)
                db.executescript("""
                    UPDATE Page SET currentRecipeRevision=2 WHERE pageId=2;
                    DELETE FROM RecipeRevision WHERE pageId=2 AND recipeRevision>2;
                """)
                db.execute("DELETE FROM RecipeRevision WHERE pageId=2 AND recipeRevision=1")
                db.commit()
                with self.assertRaisesRegex(RuntimeError, "recipe history"):
                    verify_selected_append_catalog(path, "old", "incoming")

    def test_derived_roots_refuses_even_the_candidate_as_preinstalled_baseline(self):
        predecessor = {"app": "a", "test": "b"}
        verify_independent_derived_installed(predecessor.copy(), predecessor)
        for installed in ({"app": "c", "test": "d"}, {"app": "a", "test": "d"}, {}):
            with self.assertRaisesRegex(RuntimeError, "installed predecessor"):
                verify_independent_derived_installed(installed, predecessor)

    def test_successor_requires_a_passed_derived_case_with_exact_grant_restoration(self):
        pair = {"app": "a", "test": "b"}
        old_pair = {"app": "c", "test": "d"}
        folder = "PristinePage-tree-0123456789ab"
        case = "app.pristinepage.LibraryFolderFilesJourneyTest#separatesIndependentlySelectedRootsWithoutAParentGrant"
        anchors = {
            "artifacts.json": dict(guest="guest", independentRoots=True, independentRootsDerived=True,
                                   independentRootsHandoff=None, independentRootsRetry=None, previous=old_pair, fixture={"file": "digest"}),
            "installed-before.json": old_pair,
            "outcomes.json": dict(passed=[case], failed=[], installedSha256=pair),
            "independent-roots-grants.json": dict(fixture=folder, state="prior-inventory-restored"),
        }
        def read(key):
            return json.dumps(anchors[key])
        self.assertEqual((folder, {"file": "digest"}, old_pair), verify_derived_receipt(read, "guest", pair))
        anchors["independent-roots-grants.json"]["state"] = "cleanup-unconfirmed"
        with self.assertRaisesRegex(RuntimeError, "derived.*restore"):
            verify_derived_receipt(read, "guest", pair)

    def test_independent_cold_handoff_binds_exact_order_and_both_nested_paths(self):
        folder = "PristinePage-tree-0123456789ab"
        prefix = "content://com.android.externalstorage.documents/tree/"
        rows = ["3948", prefix + f"home%3A{folder}%2FLibrary-Left-0123456789ab",
                prefix + f"primary%3ADocuments%2F{folder}%2FLibrary-Right-0123456789ab",
                prefix + f"home%3A{folder}", "d"*64]
        self.assertEqual("3948", read_independent_grant_record("\n".join(rows) + "\n", folder))
        for wrong in ([rows[0], rows[2], rows[1], *rows[3:]], [*rows[:2], rows[1], *rows[3:]],
                      [*rows[:3], prefix + "home%3A", rows[4]], [*rows[:-1], "a"*65]):
            with self.assertRaisesRegex(RuntimeError, "independent.*grant"):
                read_independent_grant_record("\n".join(wrong) + "\n", folder)

    def test_independent_fixture_children_use_the_exact_attempt_nonce(self):
        self.assertEqual(("Library-Left-0123456789ab", "Library-Right-0123456789ab"),
                         independent_fixture_children("PristinePage-tree-0123456789ab"))
        with self.assertRaisesRegex(RuntimeError, "synthetic parent"):
            independent_fixture_children("PristinePage-tree-../other")

    def test_move_pair_stages_the_exact_nonce_named_empty_destination(self):
        folder = "PristinePage-tree-0123456789ab"
        parent = f"/sdcard/Documents/{folder}"
        left = f"{parent}/Library-Left-0123456789ab"
        right = f"{parent}/Library-Right-0123456789ab"
        inventory = {"synthetic": "inventory"}
        admission = Mock()
        adb = Mock(return_value="")
        with patch("run_library_folder_picker_ldplayer.stage_synthetic_files") as populated:
            stage_independent_fixture_pair(adb, parent, folder, (("source", inventory), None), admission)
            populated.assert_called_once_with(adb, "source", left, inventory)
        admission.assert_called_once_with()
        self.assertEqual([call("shell", "mkdir", parent), call("shell", "mkdir", right),
                          call("shell", "ls", "-A", "-1", right)], adb.call_args_list)

    def test_default_empty_move_rerun_checks_the_exact_files_destination_before_dispatch(self):
        from run_library_folder_picker_ldplayer import exercise_default_empty_move, RUNNER

        nonce = UUID("01234567-89ab-4cde-8123-456789abcdef")
        folder = "PristinePage-tree-0123456789ab"
        parent = f"/sdcard/Documents/{folder}"
        left, right = f"{parent}/Library-Left-0123456789ab", f"{parent}/Library-Right-0123456789ab"
        case = ("app.pristinepage.LibraryFolderFilesJourneyTest"
                "#defaultMoveToAnEmptyFilesFolderReopensTheSavedScanAndPreservesTheDefaultCopy")
        cls, method = case.split("#")
        status = f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\n"
        report = (status + "INSTRUMENTATION_STATUS_CODE: 1\n" + status + "INSTRUMENTATION_STATUS_CODE: 0\n"
                  "INSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        marker = "01234567-89ab-4cde-8123-456789abcdef"
        leaves = {"objects": "a" * 64, "catalogs": f"{marker}.sqlite", "generations": f"{marker}.complete"}
        inventory = {f"{namespace}/{name}": "b" * 64 for namespace, name in leaves.items()}
        hashes = {"app": "c" * 64, "test": "d" * 64}

        for empty in (True, False):
            with (self.subTest(empty=empty), TemporaryDirectory(prefix="default-empty-move-host-") as tmp,
                  patch("run_library_folder_picker_ldplayer.uuid.uuid4", return_value=nonce),
                  patch("run_library_folder_picker_ldplayer.recheck_target")):
                root = Path(tmp)
                run = Mock()
                run.path.side_effect = lambda name: root / name
                adb = Mock()
                staging = [
                    call("shell", "mkdir", "-p", "/sdcard/Documents"),
                    call("shell", "mkdir", parent),
                    call("shell", "mkdir", left),
                    call("shell", "mkdir", *(f"{left}/{namespace}" for namespace in sorted(leaves))),
                    *(call("push", root / name, f"{left}/{name}") for name in inventory),
                ]
                verify_left = [
                    call("shell", "ls", "-A", "-1", left),
                    *(call("shell", "ls", "-A", "-1", f"{left}/{namespace}")
                      for namespace in ("catalogs", "generations", "objects")),
                    *(call("shell", "sha256sum", f"{left}/{name}") for name in inventory),
                ]
                responses = {
                    left: "\n".join(leaves),
                    **{f"{left}/{namespace}": name for namespace, name in leaves.items()},
                    right: "" if empty else "unexpected",
                }

                def command(*args, **opts):
                    if args[:4] == ("shell", "ls", "-A", "-1"):
                        return responses[args[-1]]
                    if args[:2] == ("shell", "sha256sum"):
                        name = args[-1].removeprefix(left + "/")
                        return f"{inventory[name]}  {args[-1]}"
                    if args[:3] == ("shell", "am", "instrument"):
                        return report
                    return ""

                adb.side_effect = command
                expected = staging + verify_left + [
                    call("shell", "mkdir", right), call("shell", "ls", "-A", "-1", right)
                ]
                if empty:
                    self.assertFalse(exercise_default_empty_move(run, adb, {}, root, inventory, hashes))
                    dispatch = call("shell", "am", "instrument", "-w", "-r", "-e", "class", case,
                                    "-e", "libraryFixtureFolder", folder, RUNNER, timeout=210, allowed=(0, 1))
                    expected += [dispatch, *verify_left]
                    self.assertLess(adb.call_args_list.index(call("shell", "ls", "-A", "-1", right)),
                                    adb.call_args_list.index(dispatch))
                    self.assertEqual(report, (root / "default-empty-move-instrumentation.txt").read_text(encoding="utf-8"))
                    run.save.assert_any_call(root / "outcomes.json",
                                             {"passed": [case], "failed": [], "installedSha256": hashes}, durable=True)
                else:
                    with self.assertRaisesRegex(RuntimeError, "Move destination is not empty"):
                        exercise_default_empty_move(run, adb, {}, root, inventory, hashes)
                    self.assertFalse((root / "default-empty-move-instrumentation.txt").exists())
                self.assertCountEqual(expected, adb.call_args_list)

    def test_independent_probe_rejects_broad_permissions_from_either_apk(self):
        require_independent_manifests(({"manifest": "E: manifest"}, {"manifest": "E: instrumentation"}))
        for name in ("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES"):
            with self.assertRaisesRegex(RuntimeError, "broad storage"):
                require_independent_manifests(({"manifest": "E: manifest"}, {"manifest": f'android.permission.{name}'}))

    def test_independent_probe_requires_exact_released_generation_and_processes(self):
        original = dict(name="synthetic", installation="installed", index=3, created="creation", worktree="owned", purpose="library",
                        api=28, created_by_agent=True, generation="exact", runtime_processes=[[15, 42], [17, 47]])
        stopped = original | dict(state="stopped-released", shutdown_verified=True, owner=None, shutdown_processes=original["runtime_processes"])
        verify_released_independent_guest(original, stopped)
        for mismatch in (dict(generation="later"), dict(shutdown_processes=[]), dict(owner="other"), dict(index=2)):
            with self.assertRaisesRegex(RuntimeError, "released.*predecessor"):
                verify_released_independent_guest(original, stopped | mismatch)

    def test_append_reconciles_one_exact_release_without_forgetting_its_dry_run_guest(self):
        original = dict(name="synthetic", installation="installed", index=3, created="creation", worktree="owned",
                        purpose="library", api=28, created_by_agent=True, generation="dry-run", runtime_processes=[[15, 42], [17, 47]])
        history = dict(generation="dry-run", worktree="owned", state="stopped-released", owner=None,
                       cleanup_attempt={"state": "completed", "generation": "dry-run"}, shutdown_processes=original["runtime_processes"])
        released = original | dict(worktree="other", purpose="other", generation="later", claim_generation="later",
                                   state="stopped-released", shutdown_verified=True, shutdown_ready=True, evidence_saved=True,
                                   owner=None, keep_running=False, handoff_to=None, consumers=[], reservedKiB=0,
                                   cleanup_attempt={"state": "completed", "generation": "later"},
                                   runtime_processes=[[25, 62], [27, 67]], shutdown_processes=[[25, 62], [27, 67]],
                                   ownership_history=[history])
        verify_released_append_guest(original, released, "later")
        for mismatch in (dict(generation="changed"), dict(claim_generation="earlier"), dict(owner="active"), dict(index=2),
                         dict(ownership_history=[]), dict(cleanup_attempt={"state": "running", "generation": "later"}),
                         dict(reservedKiB=4), dict(shutdown_processes=[[25, 62], [27, 68]]), dict(consumers=["ongoing"])):
            with self.assertRaisesRegex(RuntimeError, "selected append guest"):
                verify_released_append_guest(original, released | mismatch, "later")

    def test_a_failed_post_install_preservation_check_prevents_any_fixture_staging(self):
        def refuse():
            raise RuntimeError("Protected fixture changed after installation")
        def adb(*args, **kwargs):
            self.fail("Guest mutation was reached before post-install admission")
        folder = "PristinePage-tree-0123456789ab"
        with self.assertRaisesRegex(RuntimeError, "after installation"):
            stage_independent_fixture_pair(adb, f"/sdcard/Documents/{folder}", folder, (("local", {}), ("source", {})), refuse)

    def test_only_the_before_picker_host_failure_allows_another_append_attempt(self):
        from run_library_folder_picker_ldplayer import SELECTED_APPEND_CASE
        cls, test = SELECTED_APPEND_CASE.split("#")
        status = f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={test}\n"
        transcript = status + "INSTRUMENTATION_STATUS_CODE: 1\n" + status + (
            "INSTRUMENTATION_STATUS: stack=java.lang.NullPointerException\n"
            "\tat androidx.test.ext.junit.rules.ActivityScenarioRule.getScenario(ActivityScenarioRule.java:127)\n"
            "\tat app.pristinepage.LibraryFolderFilesJourneyTest.withIndependentFilesSelections$lambda$4(LibraryFolderFilesJourneyTest.kt:703)\n"
            "INSTRUMENTATION_STATUS_CODE: -2\nINSTRUMENTATION_RESULT: stream=\n"
            "FAILURES!!!\nTests run: 1,  Failures: 1\nINSTRUMENTATION_CODE: -1\n"
        )
        verify_selected_append_host_refusal(transcript)
        with self.assertRaisesRegex(RuntimeError, "before opening Files"):
            verify_selected_append_host_refusal(transcript.replace("ActivityScenarioRule.getScenario", "ActivityScenarioRule.getActivity"))

    def test_interruption_checksum_retries_only_timeout_on_the_same_read(self):
        calls = []
        def read(*args, **kwargs):
            calls.append((args, kwargs))
            if len(calls) == 1:
                raise TimeoutExpired("sha256sum", 15)
            return "same path"
        args = ("shell", "sha256sum", "/sdcard/Documents/synthetic")
        self.assertEqual("same path", retry_pre_marker_checksum(read, *args))
        self.assertEqual([(args, {}), (args, {"timeout": 30})], calls)
        calls.clear()
        with self.assertRaises(TimeoutExpired):
            retry_pre_marker_checksum(read, "shell", "am", "instrument")
        self.assertEqual(1, len(calls))

    def test_interruption_continuation_refusal_must_not_have_launched_a_test_or_changed_a_fixture(self):
        proof = {"app.pristinepage.debug": "a"*64, "app.pristinepage.debug.test": "b"*64}
        artifact = {"previous": proof, "guest": "assigned", "backupPreMarker": True, "backupPreMarkerHandoff": "c"*64}
        before = {"artifacts.json": json.dumps(artifact), "installed-before.json": json.dumps(proof)}
        path = "/sdcard/Documents/synthetic/objects/payload"
        observed = [dict(argv=["shell", "sha256sum", path], timeout=15)]
        def anchor(calls):
            return (before | {"commands.jsonl": "\n".join(map(json.dumps, calls))}).__getitem__
        verify_pre_marker_read_refusal(anchor(observed), "assigned", proof, "c"*64, path)
        for command in (("shell", "am", "instrument"), ("install", "apk"), ("push", "a", "b"), ("shell", "mkdir", "a")):
            with self.assertRaisesRegex(RuntimeError, "read-only.*timeout"):
                verify_pre_marker_read_refusal(anchor(observed + [dict(argv=list(command))]), "assigned", proof, "c"*64, path)
        with self.assertRaisesRegex(RuntimeError, "read-only.*timeout"):
            verify_pre_marker_read_refusal(anchor([dict(argv=["shell", "sha256sum", path], exit=1)]), "assigned", proof, "c"*64, path)

    def test_interruption_outcome_requires_both_independent_preservation_checks(self):
        calls = []
        def fail():
            calls.append("ordinary")
            raise RuntimeError("ordinary backup changed")
        with self.assertRaisesRegex(ExceptionGroup, "preservation"):
            finish_pre_marker_outcome({"passed": ["cold"]}, (fail, lambda: calls.append("earlier death")), calls.append)
        self.assertEqual(["ordinary", "earlier death"], calls)
        finish_pre_marker_outcome({"passed": ["cold"]}, (lambda: calls.append("first"), lambda: calls.append("second")), calls.append)
        self.assertEqual(["first", "second", {"passed": ["cold"]}], calls[-3:])

    @patch("run_library_folder_picker_ldplayer.verify_target")
    def test_once_only_read_retry_for_a_timeout(self, verify):
        verify.side_effect = [TimeoutExpired("get-serialno", 12), None]
        recheck_target("claim", "coordinator")
        self.assertEqual(2, verify.call_count)

    @patch("run_library_folder_picker_ldplayer.verify_target")
    def test_positive_mismatch_never_retried(self, verify):
        verify.side_effect = RuntimeError("different guest")
        with self.assertRaisesRegex(RuntimeError, "different guest"):
            recheck_target("claim", "coordinator")
        verify.assert_called_once_with("claim", "coordinator")

    def test_boot_serial_timeout_remains_inside_the_existing_readiness_budget(self):
        def deadline():
            raise TimeoutExpired("get-serialno", 12)

        self.assertIsNone(read_boot_serial(deadline))
        self.assertEqual("emulator-5558", read_boot_serial(lambda: " emulator-5558\n"))
        self.assertIsNone(read_boot_serial(lambda: "error: device not found"))

    def test_complete_backup_allows_only_one_new_canonical_child(self):
        original = {"catalogs", "generations", "objects"}
        backup = "PristinePage-backup-10000000-aaaa-4aaa-8aaa-000000000001"
        result = original | {backup}
        self.assertEqual(backup, check_fixture_root(original, result, False, False, True, True))
        for wrong in (original, result | {"unrelated"}, result | {backup[:-1] + "2"}, result - {"objects"}):
            with self.assertRaises(RuntimeError):
                check_fixture_root(original, wrong, False, False, True, True)
        with self.assertRaises(RuntimeError):
            check_fixture_root(original, result, False, False, False, False)
        self.assertEqual(backup, check_fixture_root(original, result, False, False, True, False))

    def test_settings_backup_does_not_run_on_a_retained_or_mixed_guest_batch(self):
        flags = dict(settings_backup=True, fresh=True, backup_export=False, probe_write=False, ocr_activation=False,
                     working_catalog=False, probe_directory=False, activation=False, selected_catalog=False,
                     activation_compatibility=False, expect_home=False, settings_picker_only=False, settings_retry=None)
        self.assertEqual("app.pristinepage.LibraryFolderFilesJourneyTest#settingsPublishesOneBackupOfTheSyntheticDefaultLibrary",
                         select_backup_case(Namespace(**flags)))
        for key in flags.keys() - {"settings_backup"}:
            with self.subTest(key=key), self.assertRaisesRegex(RuntimeError, "fresh.*standalone"):
                select_backup_case(Namespace(**(flags | {key: not flags[key]})))
        self.assertIsNone(select_backup_case(Namespace(**(flags | {"settings_backup": False}))))
        self.assertEqual("app.pristinepage.LibraryFolderFilesJourneyTest#settingsPublishesOneBackupOfTheSyntheticDefaultLibrary",
                         select_backup_case(Namespace(**(flags | {"fresh": False, "settings_retry": "a" * 64}))))

    def test_picker_cancellation_is_standalone_on_the_retained_synthetic_guest(self):
        flags = dict(settings_picker_only=True, settings_backup=False, fresh=False, backup_export=False,
                     probe_write=False, ocr_activation=False, working_catalog=False, probe_directory=False,
                     activation=False, selected_catalog=False, activation_compatibility=False, expect_home=False,
                     settings_retry=None)
        case = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsOpensAndCancelsFilesWithoutStartingABackup"
        self.assertEqual(case, select_settings_picker_case(Namespace(**flags)))
        for key in flags.keys() - {"settings_picker_only"}:
            with self.subTest(key=key), self.assertRaisesRegex(RuntimeError, "retained.*standalone"):
                select_settings_picker_case(Namespace(**(flags | {key: "a" * 64 if key == "settings_retry" else True})))
        self.assertIsNone(select_settings_picker_case(Namespace(**(flags | {"settings_picker_only": False}))))

    def test_retained_settings_run_requires_the_same_verified_guest_and_completed_cancel_control(self):
        import json

        case = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsOpensAndCancelsFilesWithoutStartingABackup"
        before = {"app.pristinepage.debug": "a" * 64, "app.pristinepage.debug.test": "b" * 64}
        with TemporaryDirectory() as scratch:
            raw = Path(scratch)
            artifacts = raw / f"{raw.name}-artifacts.json"
            outcomes = raw / f"{raw.name}-outcomes.json"
            manifest = raw / f"{raw.name}-final-manifest.json"
            artifacts.write_text(json.dumps({"guest": "exact-test-guest"}), encoding="utf-8")
            outcomes.write_text(json.dumps({"passed": [case], "failed": [], "installedSha256": before}), encoding="utf-8")
            manifest.write_text(json.dumps({"stage": "verified-before-release", "evidence": [],
                                            "ancillaryEvidence": [{"path": str(p), "bytes": p.stat().st_size,
                                                                   "sha256": sha256(p.read_bytes()).hexdigest()}
                                                                  for p in (artifacts, outcomes)]}), encoding="utf-8")
            digest = sha256(manifest.read_bytes()).hexdigest()
            verify_settings_retry_evidence(raw, digest, "exact-test-guest", before)
            with self.assertRaisesRegex(RuntimeError, "another guest"):
                verify_settings_retry_evidence(raw, digest, "other-guest", before)
            with self.assertRaisesRegex(RuntimeError, "manifest"):
                verify_settings_retry_evidence(raw, "0" * 64, "exact-test-guest", before)
            with self.assertRaisesRegex(RuntimeError, "exact.*cancel"):
                verify_settings_retry_evidence(raw, digest, "exact-test-guest", before | {"app.pristinepage.debug.test": "c" * 64})
            outcomes.write_text("{}", encoding="utf-8")
            with self.assertRaisesRegex(RuntimeError, "anchor"):
                verify_settings_retry_evidence(raw, digest, "exact-test-guest", before)

    def test_retry_authority_is_spent_even_when_the_guest_never_confirms(self):
        with TemporaryDirectory() as scratch:
            root = Path(scratch)
            spend_settings_retry(root, "a" * 64, {"guest": "synthetic", "retry": "first"})
            with self.assertRaisesRegex(RuntimeError, "already spent"):
                spend_settings_retry(root, "a" * 64, {"guest": "synthetic", "retry": "second"})
            self.assertIn('"retry": "first"', (root / ("settings-retry-spent-" + "a" * 64 + ".json")).read_text())

    def test_cold_receipt_recovery_requires_the_exact_standalone_retained_result(self):
        flags = dict(settings_recover="a" * 64, settings_backup=False, settings_picker_only=False, settings_retry=None,
                     fresh=False, backup_export=False, probe_write=False, ocr_activation=False, working_catalog=False,
                     probe_directory=False, activation=False, selected_catalog=False, activation_compatibility=False, expect_home=False,
                     settings_prior_failure=None)
        case = "app.pristinepage.LibraryFolderFilesJourneyTest#coldSettingsRecoversTheExactCompletedBackupWithoutWriting"
        self.assertEqual(case, select_settings_recovery_case(Namespace(**flags)))
        for key in flags.keys() - {"settings_recover"}:
            with self.subTest(key=key), self.assertRaisesRegex(RuntimeError, "retained.*standalone"):
                select_settings_recovery_case(Namespace(**(flags | {key: True})))
        self.assertIsNone(select_settings_recovery_case(Namespace(**(flags | {"settings_recover": None}))))

    def test_failed_death_picker_control_cannot_be_combined_with_a_write(self):
        flags = dict(backup_death_picker_only=True, backup_delivery_death=False, settings_backup=False,
                     settings_picker_only=False, settings_retry=None, settings_prior_failure=None, settings_recover=None,
                     fresh=False, backup_export=False, probe_write=False, ocr_activation=False, working_catalog=False,
                     probe_directory=False, activation=False, selected_catalog=False, activation_compatibility=False, expect_home=False)
        self.assertEqual("app.pristinepage.LibraryFolderFilesJourneyTest#checksTheBackupDeathPickerRouteWithoutSelection",
                         select_backup_death_picker_case(Namespace(**flags)))
        for key in flags.keys() - {"backup_death_picker_only"}:
            with self.subTest(key=key), self.assertRaisesRegex(RuntimeError, "standalone"):
                select_backup_death_picker_case(Namespace(**(flags | {key: True})))

    def test_death_receipt_only_rejects_other_modes_and_unauthenticated_receipts(self):
        pin = "b6f9e9329f39c067cecdb1c1130b9f8f28bf65492e17709750c89d38bdfa86cd"
        self.assertIsNone(verify_backup_receipt_only(None, False))
        self.assertEqual(pin, verify_backup_receipt_only(pin, False))
        for receipt, mixed in ((pin, True), ("0"*64, False)):
            with self.assertRaisesRegex(RuntimeError, "exact.*standalone"):
                verify_backup_receipt_only(receipt, mixed)

    def test_actual_tree_ancestry_is_a_standalone_read_only_batch(self):
        self.assertEqual(("app.pristinepage.LibraryFolderFilesJourneyTest#persistsExactFilesReadForColdAncestry",
                          "app.pristinepage.LibraryProviderAncestryColdTest#provesManagedAncestryWithoutEffectiveWrite"),
                         select_tree_ancestry(True, False))
        self.assertEqual((), select_tree_ancestry(False, True))
        with self.assertRaisesRegex(RuntimeError, "read-only.*standalone"):
            select_tree_ancestry(True, True)

    def test_actual_provider_capacity_refusal_is_a_single_nonpublication_case(self):
        self.assertIsNone(select_provider_capacity(False, True))
        self.assertEqual("app.pristinepage.LibraryFolderFilesJourneyTest#actualFilesCapacityRefusesBeforePublication",
                         select_provider_capacity(True, False))
        with self.assertRaisesRegex(RuntimeError, "capacity.*standalone"):
            select_provider_capacity(True, True)

    def test_independent_roots_require_exact_grant_handoff_and_no_mixed_writer(self):
        self.assertEqual((
            "app.pristinepage.LibraryFolderFilesJourneyTest#persistsIndependentFilesRootsAndAnchor",
            "app.pristinepage.LibraryProviderAncestryColdTest#twoIndependentFilesRootsRequireDisjointPhysicalAncestry",
        ), select_independent_roots(True, False))
        self.assertEqual((), select_independent_roots(False, True))
        with self.assertRaisesRegex(RuntimeError, "independent.*standalone"):
            select_independent_roots(True, True)

    def test_ancestry_continuation_requires_the_exact_grant_boundary_refusal(self):
        cls, method = "app.pristinepage.LibraryFolderFilesJourneyTest", "exactFilesTreeProvesManagedDirectoryAncestry"
        case = f"{cls}#{method}"
        pair = {"app.pristinepage.debug": "a" * 64, "app.pristinepage.debug.test": "b" * 64}
        fields = f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\n"
        errors = "Files retained effective write access during the read-only probe expected:<-1> but was:<0>"
        transcript = fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + (
            f"INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: {errors}\n"
            "INSTRUMENTATION_STATUS_CODE: -2\nINSTRUMENTATION_RESULT: stream=\n"
            "FAILURES!!!\nTests run: 1,  Failures: 1\nINSTRUMENTATION_CODE: -1\n")
        evidence = {"artifacts.json": json.dumps({"guest": "assigned"}),
                    "outcomes.json": json.dumps({"passed": [], "failed": [case], "installedSha256": pair}),
                    "tree-ancestry-instrumentation.txt": transcript}
        verify_ancestry_grant_refusal(evidence.__getitem__, "assigned", pair)
        for guest, apks, trace in (("other", pair, transcript), ("assigned", {}, transcript),
                                   ("assigned", pair, transcript.replace(errors, "Unrelated failure"))):
            with self.subTest(guest=guest, apks=apks, trace=trace), self.assertRaisesRegex(RuntimeError, "grant boundary"):
                verify_ancestry_grant_refusal((evidence | {"tree-ancestry-instrumentation.txt": trace}).__getitem__, guest, apks)

    def test_ancestry_continuation_can_admit_the_observed_pre_picker_refusal(self):
        cls, method = "app.pristinepage.LibraryFolderFilesJourneyTest", "persistsExactFilesReadForColdAncestry"
        case = f"{cls}#{method}"
        pair = {"app.pristinepage.debug": "a" * 64, "app.pristinepage.debug.test": "b" * 64}
        fields = f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\n"
        text = "The cold ancestry guest must start without retained URI grants"
        transcript = fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + (
            f"INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: {text}\n"
            "INSTRUMENTATION_STATUS_CODE: -2\nINSTRUMENTATION_RESULT: stream=\n"
            "FAILURES!!!\nTests run: 1,  Failures: 1\nINSTRUMENTATION_CODE: -1\n")
        evidence = {"artifacts.json": json.dumps({"guest": "assigned"}),
                    "outcomes.json": json.dumps({"passed": [], "failed": [case], "installedSha256": pair}),
                    "tree-ancestry-grant-instrumentation.txt": transcript}
        verify_ancestry_grant_refusal(evidence.__getitem__, "assigned", pair, before_picker=True)
        with self.assertRaisesRegex(RuntimeError, "grant boundary"):
            verify_ancestry_grant_refusal((evidence | {"tree-ancestry-grant-instrumentation.txt":
                transcript.replace(text, "An unexpected URI was returned")}).__getitem__, "assigned", pair, before_picker=True)

    def test_cold_ancestry_handoff_refuses_any_prior_cold_launch(self):
        cls, method = "app.pristinepage.LibraryFolderFilesJourneyTest", "persistsExactFilesReadForColdAncestry"
        case = f"{cls}#{method}"
        folder = "PristinePage-tree-012345abcdef"
        app, test = "app.pristinepage.debug", "app.pristinepage.debug.test"
        pair = {app: "a" * 64, test: "b" * 64}
        fields = f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\n"
        transcript = fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + (
            "INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        calls = [dict(argv=["shell", "am", "instrument", case, "libraryFixtureFolder", folder], exit=0),
                 dict(argv=["shell", "am", "force-stop", app], exit=0),
                 dict(argv=["shell", "pidof", app, test], exit=0, stdout="3749\n")]
        evidence = {"artifacts.json": json.dumps({"guest": "assigned", "proof": {k: {"sha256": v} for k, v in pair.items()}, "fixture": {}}),
                    "tree-ancestry-grant-instrumentation.txt": transcript}
        def anchor(loaded):
            return (evidence | {"commands.jsonl": "\n".join(map(json.dumps, loaded))}).__getitem__
        self.assertEqual((f"/sdcard/Documents/{folder}", {}), verify_ancestry_cold_handoff(anchor(calls), "assigned", pair))
        replay = dict(argv=["shell", "am", "instrument", "app.pristinepage.LibraryProviderAncestryColdTest#provesManagedAncestryWithoutEffectiveWrite"])
        with self.assertRaisesRegex(RuntimeError, "cold.*handoff"):
            verify_ancestry_cold_handoff(anchor([*calls, replay]), "assigned", pair)

    def test_death_retry_requires_both_no_write_controls_on_the_same_exact_pair(self):
        def transcript(case):
            cls, method = case.split("#")
            fields = f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\n"
            return fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + (
                "INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")

        prefix = "app.pristinepage.LibraryFolderFilesJourneyTest#"
        picker = prefix + "checksTheBackupDeathPickerRouteWithoutSelection"
        descriptor = prefix + "exactFilesTreeExposesSyncableDirectoryDescriptors"
        pair = {"app": "a"*64, "test": "b"*64}
        def receipt(passed):
            return {
                "artifacts.json": json.dumps({"guest": "synthetic", "backupDeliveryDeath": None}),
                "outcomes.json": json.dumps({"passed": passed, "failed": [], "installedSha256": pair}),
                "death-picker-instrumentation.txt": transcript(picker),
                "directory-probe-instrumentation.txt": transcript(descriptor),
            }
        verify_backup_death_control(receipt([picker, descriptor]).__getitem__, "synthetic", pair)
        with self.assertRaisesRegex(RuntimeError, "exact.*controls"):
            verify_backup_death_control(receipt([picker]).__getitem__, "synthetic", pair)
        with self.assertRaisesRegex(RuntimeError, "exact.*controls"):
            verify_backup_death_control(receipt([picker, descriptor]).__getitem__, "synthetic", pair | {"test": "c"*64})

    def test_cold_recovery_does_not_trust_a_replaced_local_catalog(self):
        case = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsPublishesOneBackupOfTheSyntheticDefaultLibrary"
        class_name, method = case.split("#")
        fields = f"INSTRUMENTATION_STATUS: class={class_name}\nINSTRUMENTATION_STATUS: test={method}\n"
        transcript = fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + (
            "INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        pair = {"app.pristinepage.debug": "a" * 64, "app.pristinepage.debug.test": "b" * 64}
        generation = "10000000-aaaa-4aaa-8aaa-000000000001"
        library = "10000000-aaaa-4aaa-8aaa-000000000002"
        backup = f"/sdcard/Documents/PristinePage-tree-0123456789ab/PristinePage-backup-{generation}"
        catalog = b"verified"
        marker = f"pristinepage-library-v1\n{library}\n{generation}\n-\n8\n8\n{sha256(catalog).hexdigest()}\n"
        witness = "\n".join(["info"] * 6 + [library, generation, backup.rsplit("/", 1)[1]] + ["info"] * 6) + "\n"
        with TemporaryDirectory() as scratch:
            raw = Path(scratch)
            entries = {
                "artifacts.json": {"guest": "exact-test-guest", "fixture": {},
                                   "proof": {p: {"sha256": sha} for p, sha in pair.items()}},
                "outcomes.json": {"passed": [case], "failed": [], "installedSha256": pair},
                "claim.json": {"name": "exact-test-guest", "generation": generation, "state": "running",
                               "created_by_agent": True, "api": 28, "purpose": "pristinepage-library-app-tree",
                               "created": "fixture", "index": 3, "installation": "sample", "worktree": "sample",
                               "runtime_processes": [[10, 100], [11, 101]]},
                "commands.jsonl": [
                    {"argv": ["adb", "shell", "getprop", "sys.boot_completed"], "timeout": 1},
                    {"argv": ["adb", "shell", "cat", f"{backup}/generations/{generation}.complete"], "exit": 0, "stdout": marker},
                    {"argv": ["adb", "shell", "run-as", "app.pristinepage.debug", "cat", "files/library-settings-native-witness"], "exit": 0, "stdout": witness},
                ],
                "instrumentation.txt": transcript,
            }

            def pin(inputs):
                anchors = []
                for suffix, value in inputs.items():
                    path = raw / f"{raw.name}-{suffix}"
                    text = "\n".join(map(json.dumps, value)) if suffix == "commands.jsonl" else value if isinstance(value, str) else json.dumps(value)
                    path.write_bytes(text.encode("utf-8"))
                    anchors.append({"path": str(path), "bytes": path.stat().st_size, "sha256": sha256(path.read_bytes()).hexdigest()})
                manifest = raw / f"{raw.name}-final-manifest.json"
                manifest.write_text(json.dumps({"stage": "verified-before-release", "generation": generation,
                                                "evidence": anchors, "ancillaryEvidence": []}), encoding="utf-8")
                return sha256(manifest.read_bytes()).hexdigest()

            local = raw / "settings-closed-catalog.sqlite"
            local.write_bytes(catalog)
            for invalid in (entries | {"instrumentation.txt": "No execution"}, {k: v for k, v in entries.items() if k != "instrumentation.txt"}):
                with self.assertRaisesRegex(RuntimeError, "Instrumentation|anchor"):
                    settings_completed_destination(raw, pin(invalid), "exact-test-guest", pair)
            digest = pin(entries)
            settings_completed_destination(raw, digest, "exact-test-guest", pair)
            local.write_bytes(b"replaced")
            with self.assertRaisesRegex(RuntimeError, "retained catalog"):
                settings_completed_destination(raw, digest, "exact-test-guest", pair)

    def test_settings_ocr_readback_binds_even_empty_text_to_the_exact_producer(self):
        with closing(sqlite3.connect(":memory:")) as db:
            db.executescript("""
                CREATE TABLE OcrResult(pageId,recipeRevision,sourcePixelSha256,engineId,engineVersion,layout,indexedText,verbatimText);
                CREATE TABLE OcrPageWork(pageId,resultJobId,projectionVersion);
                CREATE TABLE Job(jobId,canonicalInputSha256,state);
                INSERT INTO OcrResult VALUES ('page',2,'pixels','engine',1,'AUTOMATIC','',NULL);
                INSERT INTO OcrPageWork VALUES ('page','producer',1);
                INSERT INTO Job VALUES ('producer','input','SUCCEEDED');
            """)
            expected = ("page", 2, "pixels", "engine", 1, "AUTOMATIC", "producer", "input", 1, sha256(b"").hexdigest())
            verify_settings_ocr(db, expected)
            db.execute("UPDATE OcrResult SET verbatimText='unexpected'")
            with self.assertRaisesRegex(RuntimeError, "OCR.*binding"):
                verify_settings_ocr(db, expected)
            db.execute("UPDATE OcrResult SET verbatimText=NULL")
            db.execute("UPDATE Job SET canonicalInputSha256='different'")
            with self.assertRaisesRegex(RuntimeError, "OCR.*binding"):
                verify_settings_ocr(db, expected)

    def test_backup_delivery_death_requires_exact_checkpoint_and_process_crash(self):
        operation = "10000000-aaaa-4aaa-8aaa-000000000001"
        uuid = "10000000-aaaa-4aaa-8aaa-000000000002"
        receipt = ":".join((uuid, uuid))
        bindings = ":".join((uuid, uuid, uuid, "a"*64, "b"*64, "c"*64))
        trace = (
            "INSTRUMENTATION_STATUS: class=app.pristinepage.LibraryFolderFilesJourneyTest\n"
            "INSTRUMENTATION_STATUS: test=endsProcessAfterBackupCommitBeforeDelivery\n"
            "INSTRUMENTATION_STATUS_CODE: 1\n"
            f"INSTRUMENTATION_STATUS: backupDeathOperation={operation}\n"
            "INSTRUMENTATION_STATUS: backupDeathPid=3021\n"
            f"INSTRUMENTATION_STATUS: backupDeathReceipt={receipt}\n"
            f"INSTRUMENTATION_STATUS: backupDeathBindings={bindings}\n"
            "INSTRUMENTATION_STATUS_CODE: 71\n"
            "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\n"
            "INSTRUMENTATION_CODE: 0\n"
        )
        self.assertEqual(("3021", receipt.split(":"), bindings.split(":")), read_backup_delivery_death(trace, operation))
        prior_marker = trace.replace("endsProcessAfterBackupCommitBeforeDelivery", "endsProcessAfterPayloadBeforeTheCompletionMarker").replace(
            "INSTRUMENTATION_STATUS_CODE: 71", f"INSTRUMENTATION_STATUS: backupDeathGrantInventory={'d'*64}\nINSTRUMENTATION_STATUS_CODE: 72")
        self.assertEqual(("3021", receipt.split(":"), bindings.split(":"), "d"*64),
                         read_backup_delivery_death(prior_marker, operation, before_marker=True))
        for wrong, before_marker in ((trace, True), (prior_marker, False), (prior_marker.replace("STATUS_CODE: 72", "STATUS_CODE: 71"), True),
                                     (prior_marker.replace(f"INSTRUMENTATION_STATUS: backupDeathGrantInventory={'d'*64}\n", ""), True)):
            with self.assertRaisesRegex(RuntimeError, "checkpoint"):
                read_backup_delivery_death(wrong, operation, before_marker=before_marker)
        folder = "PristinePage-tree-012345abcdef"
        pair = {"app.pristinepage.debug": "e"*64, "app.pristinepage.debug.test": "f"*64}
        case = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessAfterPayloadBeforeTheCompletionMarker"
        evidence = {"artifacts.json": json.dumps({"guest": "assigned", "backupPreMarker": True, "fixture": {},
                    "backupDeliveryDeath": operation, "proof": {package: {"sha256": sha} for package, sha in pair.items()}}),
                    "backup-death-attempt.json": json.dumps({"operation": operation, "destination": folder, "kind": "single-pre-marker-death"}),
                    "backup-death-instrumentation.txt": prior_marker}
        spent = {"operation": operation, "destination": f"/sdcard/Documents/{folder}", "kind": "single-pre-marker-death"}
        calls = [dict(argv=["shell", "am", "instrument", case, "libraryFixtureFolder", folder], exit=0)]
        def anchor(log):
            return (evidence | {"commands.jsonl": "\n".join(map(json.dumps, log))}).__getitem__
        self.assertEqual((spent["destination"], {}, operation, ("3021", receipt.split(":"), bindings.split(":"), "d"*64)),
                         verify_pre_marker_handoff(anchor(calls), spent, "assigned", pair))
        with self.assertRaisesRegex(RuntimeError, "prior cold launch"):
            verify_pre_marker_handoff(anchor(calls + [dict(argv=["shell", "am", "instrument", "other"])]), spent, "assigned", pair)
        with self.assertRaisesRegex(RuntimeError, "spent"):
            verify_pre_marker_handoff(anchor(calls), spent | {"operation": uuid}, "assigned", pair)
        for bad in (trace.replace("Process crashed.", "Test failed."), trace.replace(operation, operation[:-1] + "2"),
                    trace.replace("backupDeathPid=3021", "backupDeathPid=3021\nINSTRUMENTATION_STATUS: backupDeathPid=501"),
                    trace.replace("backupDeathPid=3021", "backupDeathPid=3021\nINSTRUMENTATION_STATUS: backupDeathPid=malformed"),
                    trace.replace("INSTRUMENTATION_STATUS_CODE: 1\n", "").replace(
                        "INSTRUMENTATION_STATUS_CODE: 71", "INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 71"),
                    trace.replace("INSTRUMENTATION_RESULT: shortMsg=", "INSTRUMENTATION_CODE: -1\nINSTRUMENTATION_RESULT: shortMsg="),
                    trace.replace("STATUS_CODE: 71", "STATUS_CODE: 0"), trace + "INSTRUMENTATION_CODE: -1\n"):
            with self.assertRaisesRegex(RuntimeError, "checkpoint"):
                read_backup_delivery_death(bad, operation)

    def test_death_readback_rejects_a_valid_private_intent_for_another_catalog(self):
        operation = "10000000-aaaa-4aaa-8aaa-000000000001"
        library = "10000000-aaaa-4aaa-8aaa-000000000002"
        generation = "10000000-aaaa-4aaa-8aaa-000000000003"
        parent = "PristinePage-tree-0123456789ab"
        isolated = f"files/library-export-source-{operation}"
        attempt = f"{isolated}/files/library-out-{operation}"
        marker = f"pristinepage-library-v1\n{library}\n{generation}\n-\n8\n536576\n{'a'*64}\n"
        digest = lambda text: sha256(text.encode("ascii")).hexdigest()
        grant = f"pristinepage-library-grant-v1\n{operation}\n3\ncontent://com.android.externalstorage.documents/tree/home%3A{parent}\n"

        def evidence(record_marker):
            body = f"pristinepage-library-export-intent-v2\n{operation}\n{library}\n1\n1\n1\n{grant}{digest(grant)}\n{record_marker}"
            intent = f"{body}{digest(body)}\n"
            complete = f"pristinepage-library-export-complete-v2\n{operation}\n{digest(intent)}\n"
            leaves = {f"{attempt}/export.intent": intent, f"{attempt}/export.complete": complete}
            return lambda *cmd: leaves[cmd[-1]], {"files": {path: (len(value), digest(value)) for path, value in leaves.items()}}

        adb, baseline = evidence(marker)
        verify_backup_death_intent(adb, isolated, operation, parent, marker, baseline)
        adb, baseline = evidence(marker.replace("a"*64, "b"*64))
        with self.assertRaisesRegex(RuntimeError, "does not match.*intent"):
            verify_backup_death_intent(adb, isolated, operation, parent, marker, baseline)

    def test_settings_readback_rejects_a_valid_catalog_with_another_source_binding(self):
        first, second = (b'{"geometry":{"outputQuarterTurns":0}}', b'{"geometry":{"outputQuarterTurns":1}}')
        original = "5" * 64
        expected = ("album", "page", "source", "pixels", sha256(first).hexdigest(), sha256(second).hexdigest())
        with TemporaryDirectory() as root:
            path = Path(root) / "closed.sqlite"
            with closing(sqlite3.connect(path)) as db:
                db.executescript("""
                    CREATE TABLE Document(documentId TEXT PRIMARY KEY, title TEXT, documentRevision INTEGER);
                    CREATE TABLE SourceBlob(sourceBlobId TEXT PRIMARY KEY, byteSha256 TEXT, byteCount INTEGER);
                    CREATE TABLE Source(sourceId TEXT PRIMARY KEY, sourceBlobId TEXT REFERENCES SourceBlob, pixelSha256 TEXT);
                    CREATE TABLE Page(pageId TEXT PRIMARY KEY, documentId TEXT REFERENCES Document,
                        sourceId TEXT REFERENCES Source, currentRecipeRevision INTEGER, ordinal INTEGER);
                    CREATE TABLE LibraryScanName(pageId TEXT REFERENCES Page, documentId TEXT REFERENCES Document, filename TEXT);
                    CREATE TABLE RecipeRevision(pageId TEXT REFERENCES Page, sourceId TEXT REFERENCES Source,
                        recipeRevision INTEGER, parentRevision INTEGER, canonicalRecipe BLOB);
                    CREATE TABLE UndoEntry(documentId TEXT REFERENCES Document, action TEXT, appliedDocumentRevision INTEGER, state TEXT);
                    CREATE TABLE OcrResult(resultId TEXT);
                    INSERT INTO Document VALUES ('album','Synthetic Settings backup',3);
                    INSERT INTO Page VALUES ('page','album','source',2,0);
                    INSERT INTO Source VALUES ('source','blob','pixels');
                    INSERT INTO LibraryScanName VALUES ('page','album','Scan page.png');
                    INSERT INTO UndoEntry VALUES ('album','RECIPE_EDIT',3,'AVAILABLE');
                """)
                db.execute("INSERT INTO SourceBlob VALUES ('blob',?,75)", (original,))
                db.executemany("INSERT INTO RecipeRevision VALUES ('page','source',?,?,?)", [(1,None,first),(2,1,second)])
                db.commit()
                # Exercise the real FTS4 capability required by a Room backup, not just the host Python build's regular tables.
                run([shutil.which("sqlite3"), "-batch", "-bail", str(path), "CREATE VIRTUAL TABLE FixtureSearch USING fts4(text)"],
                    check=True, timeout=10, capture_output=True)
                verify_settings_catalog(path, original, 75, expected)
                db.execute("UPDATE Source SET pixelSha256 = 'another normalized binding'")
                db.commit()
                self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
                with self.assertRaisesRegex(RuntimeError, "scan.*binding"):
                    verify_settings_catalog(path, original, 75, expected)
