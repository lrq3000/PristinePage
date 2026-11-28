"""A fresh-slot admission cannot silently move the ordinary witness onto a retained library."""
import unittest

from run_ordinary_default_move_ldplayer import (
    ISOLATED_ORIGINAL, catalog_originals, require_add_registration, require_fresh_default, require_fresh_pool,
)
from make_library_folder_picker_fixture import synthetic_scan


class OrdinaryDefaultMoveAdmissionTest(unittest.TestCase):
    guest = "agent-pristinepage-tree-f09876543210"
    roster = {"generation": "a" * 36, "sha256": "b" * 64, "guests": [{"name": "retained", "index": 5}]}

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


if __name__ == "__main__":
    unittest.main()
