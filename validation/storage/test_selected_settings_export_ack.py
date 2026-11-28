"""Host controls for the separate, never-replay Selected backup acknowledgment."""
import subprocess
import unittest
from unittest.mock import Mock, patch


class SelectedSettingsExportAcknowledgmentTest(unittest.TestCase):
    def test_lost_ack_result_does_not_release_or_read_back_without_same_boot_process_absence(self):
        import run_selected_settings_export_ack_ldplayer as ack

        command = ack.acknowledgment_command("PristinePage-tree-abcdef012345", "12345678-1234-4abc-8abc-123456789abc", "a" * 64)
        for outcome in ("same-boot-absent", "still-running", "boot-changed"):
            with self.subTest(outcome=outcome):
                run = Mock()
                run.writer_may_be_active = False
                events = []

                def adb(*args, **options):
                    if args == ("shell", "settings", "get", "global", "boot_count"):
                        return "3\n" if outcome == "boot-changed" and events else "2\n"
                    self.assertEqual(command, args)
                    self.assertTrue(run.writer_may_be_active)
                    events.append("dispatch")
                    raise subprocess.TimeoutExpired(args, options["timeout"])

                def process_probe(_run, _adb, pid, require_boot, evidence):
                    self.assertIsNone(pid)
                    self.assertEqual("selected-ack-writer-process-refusal.json", evidence)
                    require_boot()
                    events.append("process-probe")
                    if outcome == "still-running":
                        raise RuntimeError("The exact package is still running")

                with patch("selected_settings_export_readback.await_writer_exit_with_evidence", side_effect=process_probe), \
                        self.assertRaises(subprocess.TimeoutExpired):
                    ack.run_selected_ack_witness(run, adb, lambda: None, command, lambda: events.append("preserve"))
                self.assertEqual(outcome != "same-boot-absent", run.writer_may_be_active)
                self.assertEqual(["dispatch"] + (["process-probe"] if outcome != "boot-changed" else []) +
                                 (["preserve"] if outcome == "same-boot-absent" else []), events)
                self.assertTrue(any(call.args[1].get("replayPermitted") is False for call in run.save.call_args_list))

    def test_launch_requires_the_exact_operation_and_intent_without_export_arguments(self):
        from run_selected_settings_export_ack_ldplayer import acknowledgment_command

        destination = "PristinePage-tree-abcdef012345"
        operation = "12345678-1234-4abc-8abc-123456789abc"
        intent = "a" * 64
        args = acknowledgment_command(destination, operation, intent)
        self.assertEqual(("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class",
                          "app.pristinepage.LibraryFolderFilesJourneyTest#settingsAcknowledgesTheRetainedSelectedBackupWithoutProviderAccess",
                          "-e", "libraryFixtureFolder", destination, "-e", "librarySelectedBackupOperation", operation,
                          "-e", "librarySelectedBackupIntent", intent,
                          "app.pristinepage.debug.test/androidx.test.runner.AndroidJUnitRunner"), args)
        for invalid in ((destination + "/child", operation, intent), (destination, "../foreign", intent), (destination, operation, "A" * 64)):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                acknowledgment_command(*invalid)

    def test_archive_requires_the_same_directory_and_all_other_records(self):
        from run_selected_settings_export_ack_ldplayer import verify_archived_attempt

        stage = {"node": ("8", "13", "512", "1", "1"), "sha256": "4" * 64}
        intent = {"node": ("8", "14", "100", "1", "1"), "sha256": "a" * 64}
        complete = {"node": ("8", "15", "101", "1", "1"), "sha256": "b" * 64}
        before = dict(node="directory:8:12", leaves={"catalog.sqlite": stage, "export.catalog.owner": stage,
                                                     "export.intent": intent, "export.complete": complete, "c" * 64 + ".spent": complete})
        terminal = {"node": ("8", "16", "120", "1", "1"), "sha256": "d" * 64}
        after = dict(node=before["node"], leaves={"export.intent": intent, "export.complete": complete,
                                                 "c" * 64 + ".spent": complete, "export.ack": terminal})
        verify_archived_attempt(before, after, terminal["sha256"])
        for actual in (dict(after, node="directory:8:19"),
                       dict(after, leaves={k: v for k, v in after["leaves"].items() if not k.endswith(".spent")}),
                       dict(after, leaves=after["leaves"] | {"catalog.sqlite": stage}),
                       dict(after, leaves=after["leaves"] | {"export.ack": intent})):
            with self.subTest(actual=actual), self.assertRaises(RuntimeError):
                verify_archived_attempt(before, actual, terminal["sha256"])

    def test_a_lone_or_byte_identical_extra_copy_cannot_authorize_acknowledgment(self):
        from run_selected_settings_export_ack_ldplayer import require_unacknowledged_attempt

        proof = {"node": ("8", "12", "512", "0", "0"), "sha256": "a" * 64}
        receipt = ("library", "generation", 512, proof["sha256"])
        records = {leaf: proof for leaf in ("catalog.sqlite", "export.catalog.owner", "export.intent", "export.complete")}
        records |= {value * 64 + ".spent": proof for value in "bcd"}
        require_unacknowledged_attempt(records, receipt, records)
        for changed in ({leaf: evidence for leaf, evidence in records.items() if leaf != "export.catalog.owner"},
                        records | {"export.catalog.owner": dict(proof, node=("8", "13", "512", "0", "0"))},
                        records | {"export.ack": proof}):
            with self.subTest(changed=changed), self.assertRaisesRegex(RuntimeError, "unacknowledged closed pair"):
                require_unacknowledged_attempt(changed, receipt, records)

    def test_a_resealed_intent_or_missing_spend_cannot_replace_the_pinned_writer_snapshot(self):
        from run_selected_settings_export_ack_ldplayer import require_unacknowledged_attempt

        proof = {"node": ("8", "12", "512", "0", "0"), "sha256": "a" * 64}
        receipt = ("library", "generation", 512, proof["sha256"])
        original = {leaf: proof for leaf in ("catalog.sqlite", "export.catalog.owner", "export.intent", "export.complete")}
        original |= {value * 64 + ".spent": proof for value in "bcd"}
        for changed in (original | {"export.intent": dict(proof, sha256="7" * 64)},
                        {key: value for key, value in original.items() if not key.endswith(".spent")}):
            with self.subTest(changed=changed), self.assertRaisesRegex(RuntimeError, "exact writer"):
                require_unacknowledged_attempt(changed, receipt, original)

    def test_catalog_anchor_requires_exactly_two_synthetic_names_on_the_owned_inode(self):
        from selected_settings_export_readback import require_private_catalog_anchor

        attempt = "files/library-out-operation"
        proof = {"node": ("8", "12", "512", "0", "0"), "sha256": "a" * 64}
        leaves = {"catalog.sqlite": proof, "export.catalog.owner": proof}
        for identities, accepted in ((("8:12:2", "8:12:2"), True), (("8:12:3", "8:12:3"), False),
                                     (("8:12:2", "8:13:2"), False), (("8:20:2", "8:20:2"), False)):
            with self.subTest(identities=identities):
                probe = Mock(side_effect=identities)
                if accepted:
                    require_private_catalog_anchor(probe, attempt, leaves)
                else:
                    with self.assertRaisesRegex(RuntimeError, "two exact private names"):
                        require_private_catalog_anchor(probe, attempt, leaves)

    def test_acknowledgment_cannot_publish_success_when_the_final_pair_changed(self):
        from run_selected_settings_export_ack_ldplayer import seal_acknowledgment_outcome

        run = Mock()
        pair = {"app": "a" * 64, "test": "b" * 64}
        outcome = {"operation": "12345678-1234-4abc-8abc-123456789abc", "replayPermitted": False}
        run.installed_hash.side_effect = (pair["app"], "c" * 64)
        with self.assertRaisesRegex(RuntimeError, "exact pair changed"):
            seal_acknowledgment_outcome(run, pair, outcome)
        run.save.assert_not_called()

        run.installed_hash.side_effect = pair.__getitem__
        seal_acknowledgment_outcome(run, pair, outcome)
        run.path.assert_called_once_with("selected-ack-outcome.json")
        run.save.assert_called_once_with(run.path.return_value, outcome | {"installedSha256": pair}, durable=True)


if __name__ == "__main__":
    unittest.main()
