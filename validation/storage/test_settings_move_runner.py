import unittest
from urllib.parse import quote

from run_settings_move_ldplayer import bound_move_grants


class SettingsMoveRunnerTest(unittest.TestCase):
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
