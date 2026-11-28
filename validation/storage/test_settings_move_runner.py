import unittest
import json
from hashlib import sha256
from subprocess import TimeoutExpired
from types import SimpleNamespace
from urllib.parse import quote

from run_settings_move_ldplayer import bound_move_grants, record_settings_refusal, require_clean_working_scratch, retained_pre_open_grants
from run_settings_move_readback_ldplayer import retry_read_once


class SettingsMoveRunnerTest(unittest.TestCase):
    def test_failed_picker_verification_keeps_its_original_fixture_after_another_readback(self):
        from run_settings_move_interlock_ldplayer import failed_picker_check

        seen = []
        def observe(folder, left, right):
            seen.append((folder, left, right))
            return {"fixture": "failed picker"}
        folder, fixtures, expected, proved = "older", [("old left", {"l": 1}), ("old right", {"r": 2})], {"fixture": "failed picker"}, (
            {"publication": "issuing publication", "private": "issuing private"})
        verify = failed_picker_check(observe, folder, fixtures, expected, proved, ("five grants",))
        folder, fixtures, expected, proved = "later", [("new left", {}), ("new right", {})], {}, {}
        verify(("issuing publication", "issuing private"), lambda: ("five grants",))
        self.assertEqual([("older", {"l": 1}, {"r": 2})], seen)
        with self.assertRaises(RuntimeError):
            verify(("different publication", "issuing private"), lambda: ("five grants",))
        with self.assertRaises(RuntimeError):
            verify(("issuing publication", "issuing private"), lambda: ("different grants",))

    def test_valid_build_receipt_does_not_admit_a_different_reviewed_candidate(self):
        from run_settings_move_interlock_ldplayer import c, verify_reviewed_successor

        source, host = "a" * 40, "b" * 40
        pair = {c.APP: "1" * 64, c.TEST: "2" * 64}
        receipt = json.dumps(dict(source=source, sha256=pair)).encode("ascii")
        digest = sha256(receipt).hexdigest()
        approved = dict(source=source, harness=host, receiptSha256=digest, sha256=pair)
        self.assertEqual(pair, verify_reviewed_successor(receipt, host, approved))
        other = json.dumps(dict(source=source, sha256=pair | {c.TEST: "3" * 64})).encode("ascii")
        for payload, checkout, review in (
            (other, host, approved), (receipt, "c" * 40, approved),
            (receipt, host, approved | {"source": host}),
            (receipt, host, approved | {"sha256": pair | {c.TEST: "3" * 64}}),
        ):
            with self.subTest(checkout=checkout, review=review), self.assertRaises(RuntimeError):
                verify_reviewed_successor(payload, checkout, review)

    def test_exact_grant_inventory_distinguishes_reacquisition_of_the_same_uri_and_modes(self):
        from run_library_folder_picker_ldplayer import parse_app_persisted_grants, URI_PERMISSIONS_HEADER

        grant = (f"{URI_PERMISSIONS_HEADER}\n  Granted Uri Permissions:\n  * UID 10060 holds:\n"
                 "    UriPermission{abcd content://com.android.externalstorage.documents/tree/home%3Atest [user 0] [prefix]}\n"
                 "      targetUserId=0 sourcePkg=com.android.externalstorage targetPkg=app.pristinepage.debug\n"
                 "      mode=0x3 owned=0x0 global=0x0 persistable=0x3 persisted=0x3 persistedCreate=1795790535190\n"
                 "------------------\n")
        original = parse_app_persisted_grants(grant, with_created=True)
        recovered = parse_app_persisted_grants(grant.replace("1795790535190", "1795790535390"), with_created=True)
        self.assertEqual(1795790535190, original[0][-1])
        self.assertEqual(original[0][:-1], recovered[0][:-1])
        self.assertNotEqual(original, recovered)
        with self.assertRaises(RuntimeError):
            parse_app_persisted_grants(grant.replace(" persistedCreate=1795790535190", ""), with_created=True)

    def test_failed_adopted_picker_can_leave_only_its_exact_first_writable_grant(self):
        from run_settings_move_interlock_ldplayer import require_adopted_picker_grants

        root = "content://com.android.externalstorage.documents/tree/"
        common = True, "com.android.externalstorage", 3
        folder = "PristinePage-tree-0123456789ab"
        origin = (root + "home%3Abefore", *common, 100)
        left = (root + quote(f"home:{folder}/Library-Left-0123456789ab", safe=""), *common, 101)
        right = (root + quote(f"home:{folder}/Library-Right-0123456789ab", safe=""), *common, 101)
        require_adopted_picker_grants((origin,), (origin, left), folder)
        for actual in ((origin,), (left,), (origin, right), (origin, left, right),
                       (origin[:-1] + (102,), left), (origin, left[:3] + (1, 101))):
            with self.subTest(actual=actual), self.assertRaises(RuntimeError):
                require_adopted_picker_grants((origin,), actual, folder)

    def test_fresh_adopted_and_late_grant_use_distinct_named_instrumentation_admissions(self):
        from run_settings_move_interlock_ldplayer import CASE, LATE_GRANT_CASE, c, phase_command

        folder = "PristinePage-tree-0123456789ab"
        self.assertEqual(("shell", "am", "instrument", "-w", "-r", "-e", "class", CASE, "-e", "libraryFixtureFolder",
                          folder, "-e", "libraryMoveInterruption", "adopted", c.RUNNER), phase_command(folder, "adopted-fresh"))
        self.assertEqual(("shell", "am", "instrument", "-w", "-r", "-e", "class", LATE_GRANT_CASE, "-e", "libraryFixtureFolder",
                          folder, c.RUNNER), phase_command(folder, "late-grant"))
        with self.assertRaises(RuntimeError):
            phase_command(folder, "issuing-fresh")

    def test_late_grant_readback_only_accepts_exact_spend_and_earlier_adopted_readback(self):
        from run_settings_move_interlock_ldplayer import verify_late_grant_handoff

        folder, generation = "PristinePage-tree-0123456789ab", "known-release"
        adopted = dict(writerBoot=17, readbackBoot=18, appLaunched=False, processDeathExercised=False, replayPermitted=False)
        spend = dict(generation=generation, phase="late-grant", boot=18, folder=folder)
        refused = dict(lastPhase="instrumentation-returned", failureType="RuntimeError", preservation="unverified", replayPermitted=False)
        verify_late_grant_handoff(adopted, spend, refused, generation, folder, 17, 18)
        for prior, spent, failed in (
            (adopted | {"readbackBoot": 17}, spend, refused), (adopted | {"appLaunched": True}, spend, refused),
            (adopted, spend | {"phase": "adopted-fresh"}, refused), (adopted, spend | {"boot": 17}, refused),
            (adopted, spend, refused | {"lastPhase": "instrumentation-unconfirmed"}),
            (adopted, spend, refused | {"replayPermitted": True}),
        ):
            with self.subTest(prior=prior, spent=spent, failed=failed), self.assertRaises(RuntimeError):
                verify_late_grant_handoff(prior, spent, failed, generation, folder, 17, 18)

    def test_unsettled_normal_return_allows_readback_but_not_an_extra_launch_or_force_stop(self):
        from run_settings_move_interlock_ldplayer import CASE, c, phase_command, verify_returned_control

        folder = "PristinePage-tree-0123456789ab"
        cls, method = CASE.split("#")
        output = f"""INSTRUMENTATION_STATUS: class={cls}
INSTRUMENTATION_STATUS: test={method}
INSTRUMENTATION_STATUS_CODE: 1
INSTRUMENTATION_STATUS: class={cls}
INSTRUMENTATION_STATUS: test={method}
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_RESULT: stream=
OK (1 test)
INSTRUMENTATION_CODE: -1
"""
        prefix = ["adb.exe", "-s", "emulator-5560"]
        launch = dict(argv=[*prefix, *phase_command(folder, "adopted-fresh")], exit=0, stdout=output)
        command, _ = c.selected_process_absence_command(None)
        probe = dict(argv=[*prefix, *command],
                     exit=71, stdout="selected-processes-refused:package-present\n")
        self.assertIsNone(verify_returned_control([launch, probe], prefix, "adopted-fresh", folder, output))
        for rows in ([launch, launch, probe], [launch, probe, dict(argv=[*prefix, "shell", "am", "force-stop"])],
                     [launch, probe | {"argv": [*prefix, "shell", "ps -A -o PID,NAME; am force-stop other"]}],
                     [launch, probe | {"stdout": "selected-processes-absent:package\n", "exit": 0}],
                     [launch | {"stdout": output + "Process crashed."}, probe], [launch]):
            with self.subTest(rows=rows), self.assertRaises(RuntimeError):
                verify_returned_control(rows, prefix, "adopted-fresh", folder, output)

    def test_grants_bind_both_exact_children_and_preserve_predecessors(self):
        parent = "/sdcard/Documents/PristinePage-tree-0123456789ab"
        source, destination = "Library-Left-0123456789ab", "Library-Right-0123456789ab"
        provider = "com.android.externalstorage"
        uri = "content://com.android.externalstorage.documents/tree/"
        previous = (uri + "home%3Aprevious", True, provider, 3)
        left = (uri + quote(f"primary:Documents/PristinePage-tree-0123456789ab/{source}", safe=""), True, provider, 3)
        right = (uri + quote(f"home:PristinePage-tree-0123456789ab/{destination}", safe=""), True, provider, 3)
        self.assertEqual((left[0], right[0]), bound_move_grants((previous, right, left), (previous,), parent, source, destination))
        for actual in ((left, right), (previous, left, right[:-1] + (1,)), (previous, left, right, right),
                       (previous, left, (uri + "home%3Aother", True, provider, 3))):
            with self.subTest(actual=actual), self.assertRaises(RuntimeError):
                    bound_move_grants(actual, (previous,), parent, source, destination)

    def test_pre_open_failure_retains_only_the_exact_source_grant_if_present(self):
        prefix = "content://com.android.externalstorage.documents/tree/"
        previous = (prefix + "home%3Aprevious", True, "com.android.externalstorage", 3)
        folder = "PristinePage-tree-0123456789ab"
        left = (prefix + quote(f"home:{folder}/Library-Left-0123456789ab", safe=""), *previous[1:])
        right = (prefix + quote(f"home:{folder}/Library-Right-0123456789ab", safe=""), *previous[1:])
        self.assertEqual((previous,), retained_pre_open_grants((previous,), (previous,), folder))
        self.assertEqual(tuple(sorted((left, previous))), retained_pre_open_grants((previous, left), (previous,), folder))
        for actual in ((left,), (previous, left, left), (previous, left[:-1] + (1,)), (previous, right), (previous, left, right)):
            with self.subTest(actual=actual), self.assertRaises(RuntimeError):
                retained_pre_open_grants(actual, (previous,), folder)

    def test_only_absent_or_stable_empty_working_scratch_is_admitted(self):
        def listing(entries, counts=()):
            nodes = iter(counts)
            def private(*args):
                if args[-1] == "files":
                    return entries
                if args[0] == "stat":
                    return next(nodes)
                return ""
            return private

        require_clean_working_scratch(listing("library-settings\n"))
        require_clean_working_scratch(listing("library-working-scratch\n", ("directory:1:2\n", "directory:1:2\n")))
        for state in (("symbolic link:1:2\n",), ("directory:1:2\n", "directory:1:3\n")):
            with self.assertRaises(RuntimeError):
                require_clean_working_scratch(listing("library-working-scratch\n", state))
        def residue(*args):
            return ("directory:1:2\n" if args[0] == "stat" else "library-working-scratch\n" if args[-1] == "files" else "owned-uncertain\n")
        with self.assertRaises(RuntimeError):
            require_clean_working_scratch(residue)

    def test_post_spend_failure_is_durably_unknown_and_never_replayable(self):
        writes = []
        run = SimpleNamespace(path=lambda name: name, save=lambda name, value, **opts: writes.append((name, value, opts)))
        record_settings_refusal(run, "instrumentation-returned", RuntimeError("not admitted"))
        self.assertEqual([("settings-move-refusal.json", dict(lastPhase="instrumentation-returned", failureType="RuntimeError",
            cutover="unknown", preservation="unverified", replayPermitted=False), {"durable": True})], writes)

    def test_only_a_known_read_can_rebind_and_retry_after_a_timeout(self):
        calls = []
        def command(*args, **_):
            calls.append(args)
            if calls.count(args) == 1:
                raise TimeoutExpired(args, 15)
            return "readback"

        def bind():
            calls.append("exact claimed guest")

        path = "/sdcard/Documents/PristinePage-tree-0123456789ab"
        self.assertEqual("readback", retry_read_once(command, bind, "shell", "stat", "-c", "%F", path))
        self.assertEqual([("shell", "stat", "-c", "%F", path), "exact claimed guest", ("shell", "stat", "-c", "%F", path)], calls)
        with self.assertRaises(TimeoutExpired):
            retry_read_once(command, bind, "shell", "mkdir", path)
        self.assertEqual(4, len(calls))
