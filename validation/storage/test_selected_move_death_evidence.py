from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest


SOURCE = "c1000000-0000-4000-8000-000000000001"
TARGET = "c1000000-0000-4000-8000-000000000002"
OPERATION = "c1000000-0000-4000-8000-000000000003"
BEFORE = "a" * 64
GRANTS = "b" * 64
START = ("INSTRUMENTATION_STATUS: class=app.pristinepage.LibraryFolderFilesJourneyTest\n"
         "INSTRUMENTATION_STATUS: test=endsProcessAfterSelectedMoveCompletionBeforePointerReplacement\n"
         "INSTRUMENTATION_STATUS_CODE: 1\n")
BOUNDARY = (f"INSTRUMENTATION_STATUS: moveDeathOperation={OPERATION}\n"
            "INSTRUMENTATION_STATUS: moveDeathPid=2441\n"
            f"INSTRUMENTATION_STATUS: moveDeathPointer={BEFORE}\n"
            f"INSTRUMENTATION_STATUS: moveDeathDestination={TARGET}\n"
            f"INSTRUMENTATION_STATUS: moveDeathGrantInventory={GRANTS}\n"
            "INSTRUMENTATION_STATUS_CODE: 74\n")
CRASH = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"


class SelectedMoveDeathEvidenceTest(unittest.TestCase):
    def test_only_an_exact_armed_move_can_nominate_cold_process_readback(self):
        from run_library_folder_picker_ldplayer import read_move_writer_death

        self.assertEqual((OPERATION, "2441", BEFORE, GRANTS), read_move_writer_death(START + BOUNDARY + CRASH, SOURCE, TARGET))
        for changed in (
            START + CRASH,
            START + BOUNDARY + BOUNDARY + CRASH,
            START + BOUNDARY.replace(TARGET, SOURCE) + CRASH,
            START + BOUNDARY.replace("2441", "0") + CRASH,
            START + BOUNDARY.replace(OPERATION, "not-a-uuid") + CRASH,
            START + BOUNDARY.replace("CODE: 74", "CODE: 73") + CRASH,
            START + BOUNDARY + CRASH.replace("Process crashed.", "Assertion failed."),
        ):
            with self.subTest(changed=changed), self.assertRaises(RuntimeError):
                read_move_writer_death(changed, SOURCE, TARGET)

    def test_move_fixtures_bind_distinct_library_ids_without_changing_any_original(self):
        from make_library_folder_picker_fixture import GENERATION, make_fixture, synthetic_scan

        with TemporaryDirectory(prefix="pristinepage-move-host-fixtures-") as temporary:
            base = Path(temporary)
            source, target = base / "source", base / "target"
            first = make_fixture(source, with_scan=True, library=SOURCE)
            second = make_fixture(target, with_scan=True, alternate_scan=True, library=TARGET)
            for root, inventory, identity, alternate in ((source, first, SOURCE, False), (target, second, TARGET, True)):
                marker = (root / f"generations/{GENERATION}.complete").read_bytes()
                payload = next(name for name in inventory if name == f"objects/{synthetic_scan(alternate)[0]}")
                self.assertEqual(identity, marker.splitlines()[1].decode("ascii"))
                self.assertEqual(inventory[f"generations/{GENERATION}.complete"], sha256(marker).hexdigest())
                self.assertEqual(synthetic_scan(alternate)[1], (root / payload).read_bytes())
            self.assertNotEqual(first, second)
            with self.assertRaises(ValueError):
                make_fixture(base / "invalid", with_scan=True, library="invalid")
            self.assertFalse((base / "invalid").exists())

    def test_move_receipt_and_both_pointers_bind_exact_independent_evidence(self):
        from run_library_folder_picker_ldplayer import verify_move_recovery_records, verify_pending_move_records

        def checked(body):
            return body + sha256(body.encode("ascii")).hexdigest() + "\n"

        source_generation = "c2000000-0000-4000-8000-000000000001"
        target_generation = "c2000000-0000-4000-8000-000000000002"
        source_grant = "c3000000-0000-4000-8000-000000000001"
        target_grant = "c3000000-0000-4000-8000-000000000002"
        uri = "content://com.android.externalstorage.documents/tree/"
        source_uri, target_uri = uri + "home%3ASource", uri + "home%3ATarget"
        source_root, target_root = "d" * 64, "e" * 64
        old_source = f"pristinepage-library-v1\n{SOURCE}\n{source_generation}\n-\n8\n512\n{'1' * 64}\n"
        old_target = f"pristinepage-library-v1\n{TARGET}\n{target_generation}\n-\n8\n1024\n{'2' * 64}\n"
        child = f"pristinepage-library-v1\n{TARGET}\n{OPERATION}\n{target_generation}\n8\n1536\n{'3' * 64}\n"
        left = checked(f"pristinepage-library-grant-v1\n{source_grant}\n3\n{source_uri}\n")
        right = checked(f"pristinepage-library-grant-v1\n{target_grant}\n3\n{target_uri}\n")
        move_body = (f"pristinepage-selected-move-intent-v2\n42\n{OPERATION}\n2\n{source_root}\n{target_root}\n" +
                     left + right + old_source + old_target)
        move = checked(move_body)
        merge = f"pristinepage-library-copy-intent-v1\n{target_root}\n{source_root}\n" + old_target + old_source + child
        completion = "pristinepage-selected-move-complete-v1\n" + merge + move
        source_binding = sha256((left + old_source).encode("ascii")).hexdigest()
        target_binding = sha256((right + child).encode("ascii")).hexdigest()
        prior = checked(f"pristinepage-active-library-v2\n{SOURCE}\n2\n{source_grant}\n{source_generation}\n{source_binding}\n")
        adopted = checked(f"pristinepage-active-library-v2\n{TARGET}\n3\n{target_grant}\n{OPERATION}\n{target_binding}\n")
        evidence = dict(move=move, merge=merge, completion=completion, source_marker=old_source, destination_marker=old_target,
                        child_marker=child, source_uri=source_uri, destination_uri=target_uri, boot=42, operation=OPERATION,
                        issuing_pointer=prior, issuing_pointer_sha256=sha256(prior.encode("ascii")).hexdigest(),
                        source_grant=left, destination_grant=right, source_verification=old_source, destination_verification=child)
        digest = sha256(completion.encode("ascii")).hexdigest()
        pending = verify_pending_move_records(**evidence)
        self.assertEqual((digest, adopted), pending)
        self.assertEqual(digest, verify_move_recovery_records(pending, adopted_pointer=adopted, observed_completion_sha256=digest))
        changed_right = checked(right.rsplit("\n", 2)[0].replace(target_grant, source_generation) + "\n")
        changed_move = checked(move_body.replace(right, changed_right))
        changed_completion = "pristinepage-selected-move-complete-v1\n" + merge + changed_move
        changed_digest, changed_pointer = verify_pending_move_records(**(evidence | {
            "destination_grant": changed_right, "move": changed_move, "completion": changed_completion,
        }))
        for actual, receipt in ((prior, digest), (changed_pointer, digest), (adopted, changed_digest), (changed_pointer, changed_digest)):
            with self.subTest(actual=actual, receipt=receipt), self.assertRaises(RuntimeError):
                verify_move_recovery_records(pending, adopted_pointer=actual, observed_completion_sha256=receipt)
        wrong_uri = checked(right.rsplit("\n", 2)[0].replace(target_uri, uri + "home%3AOther") + "\n")
        wrong_checksum = right.rsplit("\n", 2)[0] + "\n" + ("0" * 64) + "\n"
        for change in ({"boot": 43}, {"destination_uri": source_uri}, {"issuing_pointer_sha256": BEFORE},
                       {"source_grant": right}, {"destination_grant": left}, {"destination_grant": wrong_uri},
                       {"destination_grant": wrong_checksum}, {"source_grant": ""}, {"destination_grant": ""},
                       {"source_verification": old_target}, {"destination_verification": old_target},
                       {"source_verification": ""}, {"destination_verification": ""},
                       {"issuing_pointer": adopted}, {"completion": "pristinepage-selected-merge-complete-v1\n" + merge},
                       {"move": checked(move_body.replace("\n42\n", "\n042\n"))},
                       {"child_marker": child.replace(target_generation, source_generation)}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                verify_pending_move_records(**(evidence | change))
        self_linked = old_source.replace("\n-\n", f"\n{source_generation}\n")
        impossible_merge = merge.replace(old_source, self_linked)
        impossible_move = checked(move_body.replace(old_source, self_linked))
        impossible_binding = sha256((left + self_linked).encode("ascii")).hexdigest()
        impossible_pointer = checked(prior.rsplit("\n", 2)[0].replace(source_binding, impossible_binding) + "\n")
        with self.assertRaises(RuntimeError):
            verify_pending_move_records(**(evidence | dict(source_marker=self_linked, source_verification=self_linked,
                merge=impossible_merge, move=impossible_move, completion="pristinepage-selected-move-complete-v1\n" + impossible_merge + impossible_move,
                issuing_pointer=impossible_pointer, issuing_pointer_sha256=sha256(impossible_pointer.encode("ascii")).hexdigest())))


if __name__ == "__main__":
    unittest.main()
