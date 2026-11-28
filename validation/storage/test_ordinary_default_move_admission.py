"""A fresh-slot admission cannot silently move the ordinary witness onto a retained library."""
import unittest

from run_ordinary_default_move_ldplayer import require_fresh_pool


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


if __name__ == "__main__":
    unittest.main()
