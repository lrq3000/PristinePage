"""Host controls for the retained synthetic Default Settings observation; no emulator access."""
import unittest

from run_default_settings_import_readback import CASE, retained_import_command, receipt_binding
from run_default_settings_import_ldplayer import c


class DefaultSettingsImportReadbackTest(unittest.TestCase):
    operation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
    owner = "aaaaaaaa-aaaa-4aaa-8aaa-000000000002"
    library = "aaaaaaaa-aaaa-4aaa-8aaa-000000000003"
    generation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000004"

    def test_exact_readback_command_cannot_seed_or_launch_a_picker(self):
        args = retained_import_command(self.operation, "a" * 64, "b" * 64, "c" * 64, 81)
        self.assertEqual(("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                          "-e", "libraryRetainedDefaultOperation", self.operation,
                          "-e", "libraryRetainedDefaultIntent", "a" * 64,
                          "-e", "libraryRetainedDefaultCatalog", "b" * 64,
                          "-e", "libraryRetainedDefaultOriginal", "c" * 64,
                          "-e", "libraryRetainedDefaultOriginalBytes", "81", c.RUNNER), args)
        for invalid in ("/tmp/file", self.operation.upper(), self.operation + "\n"):
            with self.subTest(invalid=invalid), self.assertRaises((ValueError, RuntimeError)):
                retained_import_command(invalid, "a" * 64, "b" * 64, "c" * 64, 81)
        with self.assertRaises((ValueError, RuntimeError)):
            retained_import_command(self.operation, "a" * 64, "b" * 64, "c" * 64, 0)

    def test_catalog_binding_refuses_earlier_or_unrelated_recipe_evidence(self):
        marker = ["pristinepage-library-v1", self.library, self.generation, "-", "8", "4096", "d" * 64]
        header = ["pristinepage-default-import-intent-v1", "a" * 64, "1", self.generation, "81", "e" * 64]
        receipt = ["pristinepage-default-import-complete-v1", self.operation, self.owner, "1", "8192", "b" * 64, *marker]
        def encoded(fields):
            return "\n".join(fields) + "\n"
        self.assertEqual((8192, "b" * 64), receipt_binding(encoded(header + receipt), self.operation, self.owner))
        for changed in (["8", *receipt[1:]], [receipt[0], self.generation, *receipt[2:]],
                        [*receipt[:2], self.library, *receipt[3:]], [*receipt[:3], "2", *receipt[4:]]):
            with self.subTest(changed=changed[:4]), self.assertRaises((ValueError, RuntimeError)):
                receipt_binding(encoded(header + changed), self.operation, self.owner)
        with self.assertRaises((ValueError, RuntimeError)):
            receipt_binding(encoded(header + receipt) + "extra\n", self.operation, self.owner)


if __name__ == "__main__":
    unittest.main()
