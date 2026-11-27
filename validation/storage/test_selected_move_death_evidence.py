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


if __name__ == "__main__":
    unittest.main()
