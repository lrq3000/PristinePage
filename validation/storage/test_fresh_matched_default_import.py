import unittest


class FreshMatchedDefaultImportTest(unittest.TestCase):
    def test_sealed_review_nominates_the_exact_local_predecessor_receipt(self):
        from hashlib import sha256
        import json
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from unittest.mock import patch

        from run_fresh_matched_default_import_ldplayer import qualify

        class VerifiedReceipt(Exception):
            pass

        old_pair = {"app": "synthetic unchanged app", "test": "previous test"}
        successor_pair = dict(old_pair, test="successor test")
        body = json.dumps(dict(source="synthetic predecessor", sha256=old_pair)).encode("ascii")
        digest = sha256(body).hexdigest()
        review = dict(source="synthetic successor", sha256=successor_pair, previousReceiptSha256=digest)
        with TemporaryDirectory(prefix="qualified-predecessor-") as scratch:
            storage = Path(scratch)
            package = storage / f"picker-adapter-apk-qualification-{digest[:12]}"
            package.mkdir()
            receipt = package / "build-receipt.json"
            receipt.write_bytes(body)
            with patch("run_fresh_matched_default_import_ldplayer.require_headless_test_successor",
                       side_effect=VerifiedReceipt) as successor:
                with self.assertRaises(VerifiedReceipt):
                    qualify(storage, review, "unused")
                successor.assert_called_once_with(old_pair, successor_pair)
                with self.assertRaisesRegex(RuntimeError, "reviewed predecessor receipt digest"):
                    qualify(storage, dict(review, previousReceiptSha256="../unreviewed"), "unused")
                receipt.write_bytes(body + b"\n")
                with self.assertRaisesRegex(RuntimeError, "Prior independently qualified build receipt changed"):
                    qualify(storage, review, "unused")
        self.assertFalse(Path(scratch).exists())

    def test_background_play_services_update_is_not_a_candidate_installer(self):
        from run_fresh_matched_default_import_ldplayer import require_no_candidate_install

        update = (
            "Active install sessions:\n"
            "  Session 123456789:\n"
            "    userId=0 mOriginalInstallerUid=10031 mInstallerPackageName=com.android.vending mInstallerUid=10031\n"
            "    createdMillis=1795904153495 stageDir=/data/app/vmdl123456789.tmp stageCid=null\n"
            "    mode=1 installFlags=0x4012 installLocation=1 sizeBytes=-1 appPackageName=com.google.android.gms appIcon=false\n"
            "    appLabel=Services Google Play originatingUri=null originatingUid=-1 referrerUri=null abiOverride=null\n"
            "    volumeUuid=null grantedRuntimePermissions=null installerPackageName=null\n"
            "    mClientProgress=0.01953287 mProgress=0.015626296 mSealed=false mPermissionsManuallyAccepted=false\n"
            "    mRelinquished=false mDestroyed=false mFds=0 mBridges=3 mFinalStatus=0 mFinalMessage=null\n"
            "Historical install sessions:\n\nLegacy install sessions:\n  {}\n"
        )
        require_no_candidate_install(lambda *_: update)
        for changed in (update.replace("com.google.android.gms", "app.pristinepage.debug"),
                        update.replace("com.google.android.gms", "null"),
                        update.replace("vmdl123456789", "vmdl123456780"),
                        update.replace("mOriginalInstallerUid=10031", "mOriginalInstallerUid=2000")):
            with self.subTest(payload=changed), self.assertRaises(RuntimeError):
                require_no_candidate_install(lambda *_: changed)

    def test_only_exact_terminal_phase_clears_cleanup_block(self):
        from run_fresh_matched_default_import_ldplayer import NativePhases

        spent = []
        active = NativePhases(lambda phase, boot: spent.append((phase, boot)))
        active.start("install", "1")
        self.assertEqual("install", active.pending)
        with self.assertRaises(RuntimeError):
            active.start("seed-and-export", "1")
        with self.assertRaises(RuntimeError):
            active.end("seed-and-export")
        self.assertEqual([("install", "1")], spent)
        self.assertEqual("install", active.pending)
        active.end("install")
        self.assertIsNone(active.pending)
        self.assertEqual("install", active.last)

    def test_pool_does_not_treat_a_stopped_registration_as_fresh(self):
        from run_fresh_matched_default_import_ldplayer import require_empty_pool

        guest = "agent-pristinepage-tree-bc972b6a7d4e"
        require_empty_pool(guest, [], [], set())
        unrelated = ["0", "retained", "0", "0", "0", "-1", "-1"]
        for rows, disks in (([unrelated], set()), ([], {"leidian0"})):
            with self.subTest(rows=rows, disks=disks), self.assertRaisesRegex(RuntimeError, "pool"):
                require_empty_pool(guest, rows, [], disks)

    def test_backup_witness_must_name_exact_initial_pointer_and_generation(self):
        from run_fresh_matched_default_import_ldplayer import baseline_fields

        library, doc, page, source, backup, generation = (f"aaaaaaaa-aaaa-4aaa-8aaa-{i:012d}" for i in range(1, 7))
        name = f"PristinePage-backup-{generation}"
        witness = f"fresh-matched-default-v1\n{library}\n{doc}\n{page}\n{source}\n{backup}\n{generation}\n{name}\n"
        marker = f"pristinepage-library-v1\n{backup}\n{generation}\n-\n8\n4096\n{'a' * 64}\n"
        self.assertEqual(([doc, page, source], name, generation, 4096, "a" * 64),
                         baseline_fields(witness, marker, library))
        for wrong_witness, wrong_marker in ((witness, marker.replace(backup, library)),
                                            (witness.replace(library, backup), marker),
                                            (witness.rstrip("\n"), marker),
                                            (witness.replace(name, "../elsewhere"), marker)):
            with self.subTest(witness=wrong_witness, marker=wrong_marker), self.assertRaises(RuntimeError):
                baseline_fields(wrong_witness, wrong_marker, library)
