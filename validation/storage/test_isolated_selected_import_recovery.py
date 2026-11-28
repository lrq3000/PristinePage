from hashlib import sha256
import unittest

from run_library_folder_picker_ldplayer import move_pointer
from run_isolated_selected_import_recovery_ldplayer import require_cutover


class IsolatedSelectedImportRecoveryTest(unittest.TestCase):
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
