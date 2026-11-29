import unittest
from hashlib import sha256
import json
from unittest.mock import Mock, patch


PLAY_UPDATE = (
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

    def test_one_more_delivery_keeps_the_fourth_writer_spent(self):
        from run_fresh_matched_default_import_ldplayer import continued_delivery_witnesses

        leaf = "files/library-matched-import-delivery-PristinePage-tree-aaaaaaaaaaaa"
        self.assertEqual((leaf, leaf + "-successor"), continued_delivery_witnesses(leaf, 3))
        self.assertEqual((leaf + "-successor", leaf + "-fifth"), continued_delivery_witnesses(leaf, 4))
        for unsupported in (2, 5, "4"):
            with self.subTest(prior=unsupported), self.assertRaisesRegex(RuntimeError, "extent"):
                continued_delivery_witnesses(leaf, unsupported)

    def test_background_play_services_update_is_not_a_candidate_installer(self):
        from run_fresh_matched_default_import_ldplayer import require_no_candidate_install

        update = PLAY_UPDATE
        require_no_candidate_install(lambda *_: update)
        for changed in (update.replace("com.google.android.gms", "app.pristinepage.debug"),
                        update.replace("com.google.android.gms", "null"),
                        update.replace("vmdl123456789", "vmdl123456780"),
                        update.replace("mOriginalInstallerUid=10031", "mOriginalInstallerUid=2000")):
            with self.subTest(payload=changed), self.assertRaises(RuntimeError):
                require_no_candidate_install(lambda *_: changed)

    def test_committing_play_services_waits_only_for_the_exact_session_to_close(self):
        from run_fresh_matched_default_import_ldplayer import require_no_candidate_install

        committing = (PLAY_UPDATE.replace("0.01953287", "1.0").replace("mSealed=false", "mSealed=true")
                      .replace("mRelinquished=false", "mRelinquished=true").replace("mBridges=3", "mBridges=4"))
        idle = "Active install sessions:\n\nHistorical install sessions:\n\nLegacy install sessions:\n  {}\n"
        probe = Mock(side_effect=[committing, idle])
        require_no_candidate_install(probe, pause=lambda _: None)
        self.assertEqual(2, probe.call_count)
        for drift in (committing.replace("123456789", "123456780"), committing.replace("com.google.android.gms", "app.pristinepage.debug")):
            probe = Mock(side_effect=[committing, drift, idle])
            with self.subTest(drift=drift), self.assertRaises(RuntimeError):
                require_no_candidate_install(probe, pause=lambda _: None)
            self.assertEqual(2, probe.call_count)
        probe = Mock(return_value=committing)
        with self.assertRaisesRegex(RuntimeError, "did not close"):
            require_no_candidate_install(probe, pause=lambda _: None)
        self.assertEqual(9, probe.call_count)

    def test_queued_play_store_self_update_has_no_writer_or_progress(self):
        from run_fresh_matched_default_import_ldplayer import require_no_candidate_install

        queued = (PLAY_UPDATE.replace("0x4012", "0xc012").replace("com.google.android.gms", "com.android.vending")
                  .replace("Services Google Play", "Google Play Store").replace("0.01953287", "0.0")
                  .replace("0.015626296", "0.0").replace("mBridges=3", "mBridges=0"))
        require_no_candidate_install(lambda *_: queued, pause=lambda _: self.fail("The self-update is only queued"))
        for changed in (queued.replace("mProgress=0.0", "mProgress=0.01"),
                        queued.replace("mFds=0", "mFds=1"), queued.replace("mBridges=0", "mBridges=1"),
                        queued.replace("appPackageName=com.android.vending", "appPackageName=app.pristinepage.debug")):
            with self.subTest(changed=changed), self.assertRaises(RuntimeError):
                require_no_candidate_install(lambda *_: changed)

    def test_only_two_identified_play_updates_may_be_observed_until_commit_ends(self):
        from run_fresh_matched_default_import_ldplayer import require_no_candidate_install

        header, body = PLAY_UPDATE.split("  Session ", 1)
        services, tail = body.split("Historical install sessions:", 1)
        store = (services.replace("123456789", "987654321").replace("0x4012", "0xc012")
                 .replace("com.google.android.gms", "com.android.vending").replace("0.01953287", "1.0")
                 .replace("mSealed=false", "mSealed=true").replace("mRelinquished=false", "mRelinquished=true")
                 .replace("mBridges=3", "mBridges=4"))
        both = header + "  Session " + store + "  Session " + services + "Historical install sessions:" + tail
        probe = Mock(side_effect=[both, PLAY_UPDATE])
        require_no_candidate_install(probe, pause=lambda _: None)
        self.assertEqual(2, probe.call_count)
        for invalid in (both.replace("appPackageName=com.android.vending", "appPackageName=app.pristinepage.debug"),
                        both.replace("mode=1 installFlags=0xc012", "mode=1 installFlags=0x4012")):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                require_no_candidate_install(lambda *_: invalid, pause=lambda _: None)

    def test_exact_stopped_seed_does_not_repeat_installs_directory_creation_or_seed(self):
        from run_fresh_matched_default_import_ldplayer import require_seed_continuation

        spent = {"provision", "install", "stage-baseline", "seed-and-export"}
        seed = dict(pid=5315, boot="1", instrumentSucceeded=True, processAbsent=True)
        self.assertEqual("2", require_seed_continuation(spent, seed, "2"))
        for phases, terminal, boot in ((spent - {"seed-and-export"}, seed, "2"), (spent | {"stage-source"}, seed, "2"),
                                      (spent, dict(seed, processAbsent=False), "2"), (spent, seed, "1")):
            with self.subTest(phases=phases, terminal=terminal, boot=boot), self.assertRaises(RuntimeError):
                require_seed_continuation(phases, terminal, boot)

    def test_system_image_staged_package_and_staged_play_services_are_not_candidate_installs(self):
        from run_fresh_matched_default_import_ldplayer import require_no_candidate_install

        core = (
            "  Session 1620610321:\n"
            "    userId=0 mOriginalInstallerUid=1000 mInstallerPackageName=com.android.coreservice mInstallerUid=1000\n"
            "    createdMillis=1795908344481 stageDir=/data/app/vmdl1620610321.tmp stageCid=null\n"
            "    mode=1 installFlags=0x12 installLocation=1 sizeBytes=7667712 appPackageName=null appIcon=false appLabel=null\n"
            "    originatingUri=null originatingUid=-1 referrerUri=null abiOverride=null\n"
            "    volumeUuid=null grantedRuntimePermissions=null installerPackageName=null\n"
            "    mClientProgress=0.0 mProgress=0.0 mSealed=false mPermissionsManuallyAccepted=false mRelinquished=false\n"
            "    mDestroyed=false mFds=0 mBridges=1 mFinalStatus=0 mFinalMessage=null\n"
        )
        output = PLAY_UPDATE.replace("Historical install sessions:", core + "Historical install sessions:")
        require_no_candidate_install(lambda *_: output, pause=lambda _: self.fail("Neither updater is committing"))
        committing = (core.replace("mClientProgress=0.0 mProgress=0.0", "mClientProgress=1.0 mProgress=0.90000004")
                      .replace("mSealed=false", "mSealed=true").replace("mRelinquished=false", "mRelinquished=true"))
        waiting = output.replace(core, committing)
        probe = Mock(side_effect=[waiting, PLAY_UPDATE])
        require_no_candidate_install(probe, pause=lambda _: None)
        self.assertEqual(2, probe.call_count)
        probe = Mock(side_effect=[waiting, output])
        with self.assertRaisesRegex(RuntimeError, "committing Play update set changed"):
            require_no_candidate_install(probe, pause=lambda _: None)
        for change in (core.replace("7667712", "224618537"), core.replace("mInstallerUid=1000", "mInstallerUid=2000"),
                       core.replace("appPackageName=null", "appPackageName=app.pristinepage.debug.test")):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                require_no_candidate_install(lambda *_: output.replace(core, change), pause=lambda _: None)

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

    def test_ready_guest_needs_positive_process_absence_even_before_seed(self):
        from run_fresh_matched_default_import_ldplayer import INSTALLER_PROBE, NativePhases, c, close

        for observation in ("selected-processes-refused:package-present\n", "selected-processes-absent:package\n"):
            with self.subTest(observation=observation):
                run = Mock(generation="new-generation", serial="emulator-5554")
                run.owned.return_value = {"state": "running"}
                run.path.return_value = "cleanup-pending.json"

                def command(argv, **kwargs):
                    self.assertEqual(["scoped-adb", "-s", run.serial], argv[:3])
                    if argv[3:] == INSTALLER_PROBE:
                        return "Active install sessions:\n\nHistorical install sessions:\n\nLegacy install sessions:\n  {}\n"
                    self.assertEqual("shell", argv[3])
                    self.assertEqual((0, 71), kwargs["allowed"])
                    return observation

                run.command.side_effect = command
                phases = NativePhases(lambda *_: self.fail("No phase should spend"))
                host = {"ADB": "scoped-adb"}
                with patch.object(c, "recheck_target"), patch.object(c, "close_owned") as host_close, \
                        patch("run_library_restore_ldplayer.release_proof") as proof:
                    if "refused" in observation:
                        with self.assertRaisesRegex(RuntimeError, "package-present"):
                            close(run, host, phases)
                        run.close_owned.assert_not_called()
                        proof.assert_not_called()
                        run.save.assert_called_once_with("cleanup-pending.json", {
                            "generation": "new-generation", "phase": None,
                            "reason": "process-absence-or-shutdown-lock-not-verified",
                        }, durable=True)
                    else:
                        close(run, host, phases)
                        run.close_owned.assert_called_once_with()
                        proof.assert_called_once_with(run)
                        run.save.assert_not_called()
                    host_close.assert_not_called()

    def test_partial_boot_closes_through_allocator_without_adb(self):
        from run_fresh_matched_default_import_ldplayer import NativePhases, c, close

        run = Mock()
        run.owned.return_value = {"state": "launching"}
        with patch.object(c, "close_owned") as host_close:
            close(run, {}, NativePhases(lambda *_: self.fail("No phase should spend")))
            host_close.assert_called_once_with(run)
        run.command.assert_not_called()

    def test_pool_does_not_treat_a_stopped_registration_as_fresh(self):
        from run_fresh_matched_default_import_ldplayer import require_empty_pool

        guest = "agent-pristinepage-tree-bc972b6a7d4e"
        require_empty_pool(guest, [], [], set())
        unrelated = ["0", "retained", "0", "0", "0", "-1", "-1"]
        for rows, disks in (([unrelated], set()), ([], {"leidian0"})):
            with self.subTest(rows=rows, disks=disks), self.assertRaisesRegex(RuntimeError, "pool"):
                require_empty_pool(guest, rows, [], disks)

    def test_replacement_preserves_the_exact_stopped_guest_and_rejects_live_or_changed_state(self):
        from run_fresh_matched_default_import_ldplayer import require_replacement_pool

        guest = "agent-pristinepage-tree-bc972b6a7d4e"
        preserved = "agent-pristinepage-tree-6aefa5ab06fd"
        generation = "a" * 32
        row = ["0", preserved, "0", "0", "0", "-1", "-1"]
        record = dict(name=preserved, index=0, state="stopped-released", shutdown_verified=True, consumers=[],
                      owner=None, keep_running=False, handoff_to=None, generation=generation, claim_generation=generation,
                      cleanup_attempt=dict(state="completed", generation=generation), shutdown_processes=[[10, 20], [30, 40]])
        raw = json.dumps(record).encode()
        review = dict(pool=[row], preservedRecordSha256=sha256(raw).hexdigest())
        require_replacement_pool(guest, [row], review, {"leidian0"}, raw, lambda _: None)
        for rows, payload, disks, live in (
            ([row], raw, {"leidian0"}, lambda pid: dict(start=20, running=True) if pid == 10 else None),
            ([row], json.dumps(dict(record, owner="another session")).encode(), {"leidian0"}, lambda _: None),
            ([row, ["1", "unknown", "0", "0", "0", "-1", "-1"]], raw, {"leidian0"}, lambda _: None),
            ([row], raw, {"leidian0", "leidian1"}, lambda _: None),
        ):
            with self.subTest(rows=rows, disks=disks), self.assertRaises(RuntimeError):
                require_replacement_pool(guest, rows, review, disks, payload, live)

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
