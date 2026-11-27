import unittest
from urllib.parse import quote

from run_settings_move_cold_handoff import bound_cold_destination, cold_settings_command, c


FOLDER = "PristinePage-tree-0123456789ab"
PATH = f"/sdcard/Documents/{FOLDER}/Library-Left-0123456789ab"
BEFORE, AFTER, GRANTS = "a" * 64, "b" * 64, "c" * 64
OPERATION = "a0000000-0000-4000-8000-000000000001"
DESTINATION = "b0000000-0000-4000-8000-000000000001"


class SettingsMoveColdHandoffTest(unittest.TestCase):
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
