import subprocess
import unittest
from pathlib import Path
from urllib.parse import quote
from unittest.mock import patch

from run_settings_move_cold_handoff import bound_cold_destination, cold_settings_command, c


FOLDER = "PristinePage-tree-0123456789ab"
PATH = f"/sdcard/Documents/{FOLDER}/Library-Left-0123456789ab"
BEFORE, AFTER, GRANTS = "a" * 64, "b" * 64, "c" * 64
OPERATION = "a0000000-0000-4000-8000-000000000001"
DESTINATION = "b0000000-0000-4000-8000-000000000001"


class SettingsMoveColdHandoffTest(unittest.TestCase):
    def test_runner_owned_refusal_allows_only_the_exact_test_install_and_cancellation(self):
        from run_settings_move_interlock_ldplayer import (
            RUNNER_OWNED_PICKER_CASE, require_runner_owned_refusal_trace,
        )
        from run_settings_move_cold_handoff import picker_only_command

        package, case = RUNNER_OWNED_PICKER_CASE.split("#")
        failure = (f"INSTRUMENTATION_STATUS: class={package}\nINSTRUMENTATION_STATUS: test={case}\n"
                   "INSTRUMENTATION_STATUS_CODE: 1\n"
                   f"INSTRUMENTATION_STATUS: class={package}\nINSTRUMENTATION_STATUS: test={case}\n"
                   "INSTRUMENTATION_STATUS: stack=java.lang.IllegalStateException: The exact runner-owned Activity did not report destruction\n"
                   "INSTRUMENTATION_STATUS_CODE: -2\nINSTRUMENTATION_RESULT: stream=\n"
                   "FAILURES!!!\nTests run: 1,  Failures: 1\nINSTRUMENTATION_CODE: -1\n")
        apk = "exact-test.apk"
        install = {"argv": ["install", "-r", "-t", "--no-streaming", apk], "exit": 0, "stdout": "Success\n"}
        cancel = {"argv": list(picker_only_command(FOLDER, runner_owned=True)), "exit": 0, "stdout": failure}
        require_runner_owned_refusal_trace([install, cancel], FOLDER, apk, failure)
        for rows in ([cancel, install], [install, cancel, cancel], [install, cancel, {"argv": ["shell", "mkdir", "elsewhere"]}],
                     [install, cancel, {"argv": ["shell", "am", "start", "-n", "unrelated/.Activity"]}],
                     [install, cancel, {"argv": ["shell", "settings", "put", "global", "boot_count", "24"]}],
                     [{**install, "argv": [*install["argv"][:-1], "wrong.apk"]}, cancel]):
            with self.subTest(rows=rows), self.assertRaisesRegex(RuntimeError, "exact runner-owned cancellation refusal"):
                require_runner_owned_refusal_trace(rows, FOLDER, apk, failure)

    def test_cancel_diagnostic_installs_only_the_test_and_never_hands_off_to_a_writer(self):
        from unittest.mock import Mock, patch
        import run_settings_move_interlock_ldplayer as interlock

        grants, retained, leaves = (), (FOLDER, {}), {"kept"}
        previous = {interlock.c.APP: "prior-app", interlock.c.TEST: "prior-test"}
        candidate = {**previous, interlock.c.TEST: "new-test"}
        sealed, digest = object(), "receipt"
        run, adb, current, boot_check, preserve = (Mock() for _ in range(5))
        run.installed_hash.side_effect = candidate.__getitem__
        private = Mock(return_value="kept\n")
        with patch.object(interlock, "capture_retained_cancel_fixture", return_value="original") as capture, \
                patch.object(interlock, "install_successor") as install, \
                patch.object(interlock, "qualify_picker_self_death") as diagnostic, \
                patch.object(interlock, "qualify_cold_settings_after_install", side_effect=AssertionError("Move launch")):
            interlock.run_picker_self_death_after_preflight(run, adb, private, current, boot_check, 25, grants,
                                                            retained, preserve, leaves, previous, candidate, sealed, digest)
            capture.assert_called_once_with(adb, retained)
            install.assert_called_once_with(run, adb, current, previous, candidate, sealed, digest, grants,
                                            admission=interlock.INSTALL_SELF_DEATH, test_only=True)
            args = diagnostic.call_args.args
            self.assertEqual((run, adb, boot_check, 25, grants, retained), args[:-1])
            args[-1]()
            preserve.assert_called_once_with()
            capture.return_value = "substituted-node"
            with self.assertRaisesRegex(RuntimeError, "cancellation fixture changed"):
                args[-1]()
            capture.return_value = "original"
            private.return_value = "kept\nunexpected\n"
            with self.assertRaisesRegex(RuntimeError, "cancellation fixture changed"):
                args[-1]()
            with self.assertRaisesRegex(RuntimeError, "changed the active store"):
                interlock.run_picker_self_death_after_preflight(run, adb, private, current, boot_check, 25, grants,
                                                                retained, preserve, leaves, previous, candidate, sealed, digest)
            self.assertEqual(diagnostic.call_count, 1)

    def test_retained_cancellation_capacity_is_remeasured_after_sealing(self):
        from types import SimpleNamespace
        from unittest.mock import patch
        import run_settings_move_interlock_ldplayer as interlock

        floor = 13 * 1024**3
        with patch.object(interlock.shutil, "disk_usage", side_effect=[
                SimpleNamespace(free=floor + 100), SimpleNamespace(free=floor + 100),
                SimpleNamespace(free=floor), SimpleNamespace(free=floor - 1)]):
            interlock.require_picker_self_death_capacity(("worktree", "vms"), artifact_bytes=100)
            with self.assertRaisesRegex(RuntimeError, "capacity"):
                interlock.require_picker_self_death_capacity(("worktree", "vms"))

    def test_only_fixture_free_pinned_instrumentation_can_admit_cold_move(self):
        from run_settings_move_cold_handoff import require_isolated_files_manifest

        base = ("E: manifest\n  E: application\n  E: instrumentation\n"
                '    A: android:name="androidx.test.runner.AndroidJUnitRunner"\n'
                f'    A: android:targetPackage="{c.APP}"\n')
        require_isolated_files_manifest(base)
        for extra in ('  E: provider\n    A: android:name="app.pristinepage.testing.SyntheticDocumentsProvider"\n',
                      '  E: application\n    E: provider\n      A: android:name="other.Provider"\n',
                      '    A: android:authorities="app.pristinepage.debug.test.documents"\n',
                      '    A: action="android.content.action.DOCUMENTS_PROVIDER"\n'):
            with self.subTest(extra=extra), self.assertRaises(RuntimeError):
                require_isolated_files_manifest(base + extra)
        with self.assertRaises(RuntimeError):
            require_isolated_files_manifest(base.replace(c.APP, c.TEST))
        wrong_runner = base.replace('android:name="androidx.test.runner.AndroidJUnitRunner"', 'android:name="other.Runner"')
        with self.assertRaises(RuntimeError):
            require_isolated_files_manifest(wrong_runner.replace("  E: application\n",
                '  E: application\n    A: android:label="androidx.test.runner.AndroidJUnitRunner"\n'))
        with self.assertRaises(RuntimeError):
            require_isolated_files_manifest(wrong_runner + '  E: instrumentation\n    A: android:name="androidx.test.runner.AndroidJUnitRunner"\n')

    def test_only_one_exact_writable_grant_can_extend_all_preserved_grants(self):
        prefix = "content://com.android.externalstorage.documents/tree/"
        old = (prefix + "home%3Aalready", True, "com.android.externalstorage", 3, 100)
        for document in (f"home:{FOLDER}/Library-Left-0123456789ab", f"primary:Documents/{FOLDER}/Library-Left-0123456789ab"):
            new = (prefix + quote(document, safe=""), True, "com.android.externalstorage", 3, 101)
            self.assertEqual(new[0], bound_cold_destination((old,), (old, new), PATH))
            wrong = (new[0].replace("Left", "Right"), *new[1:])
            for inventory in ((), (old,), (new,), (old, wrong), (old, new, new), (old, new[:3] + (1, 101)),
                              (old[:-1] + (150,), new), (old, new, wrong)):
                with self.subTest(inventory=inventory), self.assertRaises(RuntimeError):
                    bound_cold_destination((old,), inventory, PATH)

    def test_writer_and_actual_settings_recovery_use_distinct_exact_launch_arguments(self):
        prefix = ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class")
        shared = ("-e", "libraryFixtureFolder", FOLDER, "-e", "settingsMoveIssuingPointer", BEFORE,
                  "-e", "settingsMoveIssuingActivation", "3")
        self.assertEqual((*prefix, c.SETTINGS_MOVE_DEATH_CASE, *shared,
                          "-e", "settingsMoveIssuingGrantInventory", GRANTS, c.RUNNER),
                         cold_settings_command(FOLDER, BEFORE, 3, initial_grants=GRANTS))
        self.assertEqual((*prefix, "app.pristinepage.LibraryFolderFilesJourneyTest#coldSettingsRecoversTheExactCompletedMoveWithoutWriting",
                          *shared, "-e", "libraryMoveDeathOperation", OPERATION, "-e", "libraryMoveDeathPreviousPid", "5013",
                          "-e", "libraryMoveDeathDestination", DESTINATION, "-e", "settingsMoveAdoptedPointer", AFTER,
                          "-e", "settingsMoveBoot", "20", c.RUNNER),
                         cold_settings_command(FOLDER, BEFORE, 3, recovery=(OPERATION, "5013", DESTINATION, AFTER, 20)))
        for options in ({}, {"initial_grants": "unknown"}, {"recovery": (OPERATION, "5013", DESTINATION, BEFORE, 20)},
                        {"recovery": (OPERATION, "5013", DESTINATION, AFTER, 0)},
                        {"recovery": (OPERATION, "5013", DESTINATION, AFTER, 20), "initial_grants": GRANTS}):
            with self.subTest(options=options), self.assertRaises(RuntimeError):
                cold_settings_command(FOLDER, BEFORE, 3, **options)

    def test_runner_owned_witness_selects_the_new_cancel_case_and_exact_move_host(self):
        from run_settings_move_cold_handoff import picker_only_command

        picker = picker_only_command(FOLDER, runner_owned=True)
        self.assertIn("app.pristinepage.LibraryFolderFilesJourneyTest#runnerOwnedFilesCancelsWithoutSelection", picker)
        self.assertEqual(("runnerOwnsMoveActivity", "1", c.RUNNER), picker[-3:])
        writer = cold_settings_command(FOLDER, BEFORE, 3, initial_grants=GRANTS, runner_owned=True)
        recover = cold_settings_command(FOLDER, BEFORE, 3, recovery=(OPERATION, "5013", DESTINATION, AFTER, 20), runner_owned=True)
        self.assertIn(c.SETTINGS_MOVE_DEATH_CASE, writer)
        for argv in (writer, recover):
            self.assertEqual(("-e", "runnerOwnsMoveActivity", "1", c.RUNNER), argv[-4:])

    def test_runner_owned_batch_forwards_its_host_and_never_writes_after_cancel_refusal(self):
        import run_settings_move_interlock_ldplayer as interlock

        inputs = ("run", "adb", "private", "current", "same boot", 24, "grants", "preserve", "old Move", Path("catalog.sqlite"))
        retained = (FOLDER, {})
        with patch.object(interlock, "confirm_no_writer_files_cancellation") as cancel, \
                patch.object(interlock, "exercise_cold_settings", return_value="verified") as exercise:
            cancel.side_effect = RuntimeError("Files did not exit")
            with self.assertRaisesRegex(RuntimeError, "Files did not exit"):
                interlock.qualify_cold_settings_after_install(*inputs, retained=retained, runner_owned=True)
            exercise.assert_not_called()
            cancel.side_effect = None
            self.assertEqual("verified", interlock.qualify_cold_settings_after_install(*inputs, retained=retained, runner_owned=True))
            cancel.assert_called_with("run", "adb", "current", 24, "grants", "preserve",
                                      retained=retained, require_boot="same boot", runner_owned=True)
            exercise.assert_called_once_with("run", "adb", "private", "same boot", 24, "grants", "old Move", Path("catalog.sqlite"),
                                             runner_owned=True)

    def test_runner_owned_postflight_checks_cancel_fixture_even_after_move_recovery(self):
        import run_settings_move_interlock_ldplayer as interlock

        retained = (FOLDER, {"objects/" + "a" * 64: "a" * 64})
        with patch.object(c, "verify_unchanged_settings_destination",
                          side_effect=RuntimeError("retained cancellation fixture changed")) as verify:
            with self.assertRaisesRegex(RuntimeError, "retained cancellation fixture changed"):
                interlock.verify_retained_cancel_fixture("adb", retained)
            verify.assert_called_once_with("adb", f"/sdcard/Documents/{FOLDER}", retained[1])

    def test_cancellation_process_diagnosis_identifies_each_package_without_inventing_a_writer_pid(self):
        observed = (f"selected-process:413:{c.APP}\nselected-process:419:{c.TEST}:fixture\n"
                    "selected-process-observed:package:absent\n")
        proof = c.observe_selected_writer_processes(lambda *args, **options: observed, None)
        self.assertEqual({"writerPid": None, "writerPresent": False,
                          "packageProcesses": [{"pid": 413, "name": c.APP}, {"pid": 419, "name": f"{c.TEST}:fixture"}]}, proof)
        for text in (observed.replace("package:absent", "package:present"), observed.replace("419", "413"),
                     observed.replace(f"{c.TEST}:fixture", "another.app"), observed.replace("package:", "413:")):
            with self.subTest(text=text), self.assertRaises(RuntimeError):
                c.observe_selected_writer_processes(lambda *args, **options: text, None)

    def test_picker_refusal_admission_rejects_other_mutations_after_the_one_picker(self):
        from run_settings_move_cold_handoff import PICKER_CASE, picker_only_command, require_returned_picker_refusal

        fields = (f"INSTRUMENTATION_STATUS: class={PICKER_CASE.split('#')[0]}\n"
                  f"INSTRUMENTATION_STATUS: test={PICKER_CASE.split('#')[1]}\n")
        transcript = (fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + "INSTRUMENTATION_STATUS_CODE: 0\n"
                      "INSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        absence, _ = c.selected_process_absence_command(None)
        picker = dict(argv=list(picker_only_command(FOLDER)), exit=0, stdout=transcript)
        denied = dict(argv=list(absence), exit=71, stdout="selected-processes-refused:package-present\n")
        require_returned_picker_refusal([picker, denied], FOLDER, transcript)
        for row in (picker, dict(argv=["shell", "am", "force-stop", c.APP], exit=0),
                    dict(argv=["shell", "mkdir", PATH], exit=0), dict(argv=list(absence), exit=0,
                         stdout="selected-processes-absent:package\n")):
            with self.subTest(row=row), self.assertRaises(RuntimeError):
                require_returned_picker_refusal([picker, denied, row], FOLDER, transcript)

    def test_returning_control_requires_the_exact_activity_attribution_and_no_second_launch(self):
        from run_settings_move_cold_handoff import PICKER_CASE, picker_only_command, require_picker_activity_diagnosis

        fields = (f"INSTRUMENTATION_STATUS: class={PICKER_CASE.split('#')[0]}\n"
                  f"INSTRUMENTATION_STATUS: test={PICKER_CASE.split('#')[1]}\n")
        transcript = (fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields + "INSTRUMENTATION_STATUS_CODE: 0\n"
                      "INSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
        launch = dict(argv=list(picker_only_command(FOLDER)), exit=0, stdout=transcript)
        process = {"pid": 8504, "name": c.TEST}
        event = (f"12345.062  1597  1614 I am_proc_start: [0,8504,10061,{c.TEST},activity,"
                 f"{c.TEST}/androidx.test.core.app.InstrumentationActivityInvoker$EmptyActivity]\n")
        require_picker_activity_diagnosis([launch], FOLDER, transcript, [process], [process], "", event, 12345, 12346, 12347)
        for rows, later, starts in (([launch, launch], [process], event),
                                    ([launch], [dict(process, pid=8505)], event),
                                    ([launch], [process], event.replace("EmptyActivity", "OtherActivity")),
                                    ([launch], [process], event.replace("[0,", "[1,"))):
            with self.subTest(rows=rows, later=later, starts=starts), self.assertRaises(RuntimeError):
                require_picker_activity_diagnosis(rows, FOLDER, transcript, [process], later, "", starts, 12345, 12346, 12347)

    def test_direct_finish_replaces_only_the_new_reviewed_test_package(self):
        from run_settings_move_interlock_ldplayer import successor_package_files

        installed = {c.APP: "a" * 64, c.TEST: "b" * 64}
        corrected = dict(installed)
        corrected[c.TEST] = "c" * 64
        original = Path("retained") / "exact-original.apk"
        self.assertEqual({c.APP: original, c.TEST: c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"},
                         successor_package_files(installed, corrected, retained_app=original))
        for pair in (installed, {c.APP: "d" * 64, c.TEST: corrected[c.TEST]}, {c.TEST: corrected[c.TEST]}):
            with self.subTest(pair=pair), self.assertRaises(RuntimeError):
                successor_package_files(installed, pair, retained_app=original)
        with self.assertRaises(RuntimeError):
            successor_package_files(installed, corrected)

    def test_missing_console_serial_can_only_repeat_one_complete_identity_check(self):
        from run_local_ocr_airplane import verify_target

        class Guest:
            generation, index, serial = "exact-claim", 3, "emulator-5560"

            def __init__(self, replies, identity_changes=False):
                self.replies = iter(replies)
                self.identity_changes = identity_changes
                self.verifications = 0
                self.calls = 0

            def owned(self):
                self.verifications += 1
                return dict(generation=self.generation, runtime_processes=((11, 101), (12, 102)))

            def inventory(self):
                return ()

            def exact(self, _):
                return ["3", "exact", "0", "0", "1", "11", "99" if self.identity_changes and self.verifications == 2 else "12"]

            def process(self, pid):
                return {"running": True, "start": pid + 90}

            def protocol(self):
                return 41

            def command(self, args, **_):
                assert args == ["console", "adb", "--index", "3", "--command", "get-serialno"]
                self.calls += 1
                return next(self.replies)

        stable = Guest(["\r\n", "emulator-5560\n"])
        verify_target(stable, {"CONSOLE": "console"}, retry_empty_serial=True)
        self.assertEqual((2, 2), (stable.verifications, stable.calls))
        for replies, changed, expected in ((["", ""], False, (2, 2)), (["other", "emulator-5560"], False, (1, 1)),
                                          (["", "emulator-5560"], True, (2, 1))):
            with self.subTest(replies=replies, changed=changed):
                refused = Guest(replies, changed)
                with self.assertRaises(RuntimeError):
                    verify_target(refused, {"CONSOLE": "console"}, retry_empty_serial=True)
                self.assertEqual(expected, (refused.verifications, refused.calls))

    def test_start_reason_requires_new_unique_user_zero_event_for_the_exact_process(self):
        from run_settings_move_cold_handoff import picker_process_attribution

        def event(pid, name=c.APP, user=0, seconds=12345, reason="activity"):
            return f"{seconds}.062  1598  1598 I am_proc_start: [{user},{pid},10060,{name},{reason},app/Fixture]\n"

        process = {"pid": 413, "name": c.APP}
        no_match = [dict(process, attribution="unattributed")]
        found = [dict(process, attribution="matched-start-event", reason="activity", component="app/Fixture")]
        match = event(413)
        self.assertEqual(found, picker_process_attribution([process], "", match, 12345, 12346))
        for before, after in ((match, match), ("", match + event(413, reason="service")), ("", event(413, user=1)),
                              ("", event(413, c.TEST)), ("", event(144)), ("", event(413, seconds=12340)),
                              ("", event(413, seconds=12346)),
                              (None, match), ("", None)):
            with self.subTest(before=before, after=after):
                self.assertEqual(no_match, picker_process_attribution([process], before, after, 12345, 12346))

    def test_lost_probe_is_unknown_and_does_not_discard_independent_observations(self):
        from run_settings_move_cold_handoff import normalize_picker_command_exit, record_picker_probe

        class Recorder:
            def __init__(self):
                self.proofs = {}

            def path(self, name):
                return name

            def save(self, path, proof, *, durable):
                assert durable and path not in self.proofs
                self.proofs[path] = proof

        def timed_out():
            raise subprocess.TimeoutExpired(["adb", "<scoped>"], 1)

        def command_failure(argv, **_):
            raise AssertionError(dict(argv=list(map(str, argv)), exit=72, stdout="", stderr=""))

        run = Recorder()
        self.assertEqual([413], record_picker_probe(run, lambda: None, "immediate", lambda: [413]))
        self.assertIsNone(record_picker_probe(run, lambda: None, "absence", timed_out))
        self.assertIsNone(record_picker_probe(run, lambda: None, "logcat",
            lambda: normalize_picker_command_exit(command_failure, ["adb", "shell", "logcat"])))
        self.assertEqual("later", record_picker_probe(run, lambda: None, "events", lambda: "later"))
        self.assertEqual({"picker-diagnostic-immediate.json": {"status": "observed", "value": [413]},
                          "picker-diagnostic-absence.json": {"status": "unknown", "failureType": "TimeoutExpired"},
                          "picker-diagnostic-logcat.json": {"status": "unknown", "failureType": "CalledProcessError"},
                          "picker-diagnostic-events.json": {"status": "observed", "value": "later"}}, run.proofs)
        with self.assertRaises(AssertionError):
            normalize_picker_command_exit(lambda *_: command_failure(["not-exact"]), ["adb", "shell", "logcat"])

    def test_picker_self_death_requires_exact_challenge_positive_pid_and_zero_provider_mutations(self):
        from run_settings_move_cold_handoff import PICKER_SELF_DEATH_CASE, read_picker_self_death

        challenge = "aaaaaaaa-aaaa-4aaa-8aaa-000000000091"
        owner, method = PICKER_SELF_DEATH_CASE.split("#")
        transcript = (
            f"INSTRUMENTATION_STATUS: class={owner}\nINSTRUMENTATION_STATUS: test={method}\n"
            "INSTRUMENTATION_STATUS_CODE: 1\n"
            f"INSTRUMENTATION_STATUS: pickerDeathChallenge={challenge}\n"
            "INSTRUMENTATION_STATUS: pickerDeathPid=1234\n"
            "INSTRUMENTATION_STATUS: pickerDeathCanceled=1\n"
            "INSTRUMENTATION_STATUS: pickerDeathProvider=0:0:0:0\n"
            "INSTRUMENTATION_STATUS_CODE: 76\n"
            "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
        )
        self.assertEqual("1234", read_picker_self_death(transcript, challenge))
        for old, new in ((challenge, challenge[:-1] + "2"), ("1234", "0"), ("0:0:0:0", "0:1:0:0"),
                         ("pickerDeathCanceled=1", "pickerDeathCanceled=0"), ("Process crashed.", "finished")):
            with self.subTest(changed=old), self.assertRaises(RuntimeError):
                read_picker_self_death(transcript.replace(old, new), challenge)

    def test_picker_self_death_does_not_qualify_an_unattributed_crash_or_launch_move(self):
        from run_settings_move_cold_handoff import (
            PICKER_SELF_DEATH_ADMISSION, PICKER_SELF_DEATH_CASE, PICKER_START_EVENTS, qualify_picker_self_death,
        )

        starts = []
        writes = {}
        spent = []
        challenge = "aaaaaaaa-aaaa-4aaa-8aaa-000000000091"
        owner, method = PICKER_SELF_DEATH_CASE.split("#")
        event = f"100.5 42 42 I am_proc_start: [0,1234,10000,{c.APP},instrumentation,runner]\n"

        class Run:
            raw = Path("unused/cancellation")
            generation = "same-claim"

            def path(self, name):
                if name.endswith(".txt"):
                    return Output()
                return name

            def save(self, path, value, *, durable):
                assert durable and path not in writes
                writes[path] = value

        class Output:
            def write_text(self, text, *, encoding):
                writes["transcript"] = text

        def adb(*args, **options):
            if args == ("shell", PICKER_START_EVENTS):
                return event  # A start event that was present before the diagnostic is not positive attribution.
            if args == ("shell", "date", "+%s"):
                return "100\n"
            if args[1:3] == ("am", "instrument"):
                starts.append(args)
                self.assertIn(PICKER_SELF_DEATH_CASE, args)
                self.assertIn(challenge, args)
                return (
                    f"INSTRUMENTATION_STATUS: class={owner}\nINSTRUMENTATION_STATUS: test={method}\n"
                    "INSTRUMENTATION_STATUS_CODE: 1\n"
                    f"INSTRUMENTATION_STATUS: pickerDeathChallenge={challenge}\n"
                    "INSTRUMENTATION_STATUS: pickerDeathPid=1234\n"
                    "INSTRUMENTATION_STATUS: pickerDeathCanceled=1\n"
                    "INSTRUMENTATION_STATUS: pickerDeathProvider=0:0:0:0\n"
                    "INSTRUMENTATION_STATUS_CODE: 76\n"
                    "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
                )
            self.fail(f"Unexpected guest operation: {args}")

        module = "run_settings_move_cold_handoff"
        with patch(f"{module}.uuid4", return_value=challenge), patch(f"{module}.c.read_app_persisted_grants", return_value=()), \
                patch(f"{module}.c.verify_unchanged_settings_destination"), patch(f"{module}.c.require_selected_cold_process"), \
                patch(f"{module}.await_writer_exit_with_evidence"), patch(f"{module}.c.spend_settings_retry",
                        side_effect=lambda _storage, name, value: spent.append((name, value))), \
                self.assertRaisesRegex(RuntimeError, "armed PID is not uniquely attributed"):
            qualify_picker_self_death(Run(), adb, lambda: None, 25, (), (FOLDER, {}), lambda: None)
        self.assertEqual(1, len(starts))
        self.assertEqual([(PICKER_SELF_DEATH_ADMISSION, dict(generation="same-claim", boot=25, folder=FOLDER,
                                                           challenge=challenge))], spent)
        self.assertNotIn("picker-self-death-outcome.json", writes)
