"""Host controls for a picker-only admission; neither test can start Android."""
import unittest


class SelectedImportPickerDiagnosticTest(unittest.TestCase):
    def test_proof_must_bind_exact_current_instrumentation_process(self):
        from selected_import_picker_diagnostic import require_picker_result_proof

        challenge = "aaaaaaaa-aaaa-4aaa-8aaa-000000000080"
        self.assertEqual(3421, require_picker_result_proof(f"{challenge}\n3421\n", challenge, 3421))
        for transcript, pid in ((f"{challenge}\n3421\n", 1337), (f"{challenge}\n3421\nextra\n", 3421),
                                (f"{challenge}\n03421\n", 3421), (f"{challenge[:-1]}1\n3421\n", 3421)):
            with self.subTest(transcript=transcript, pid=pid), self.assertRaises(RuntimeError):
                require_picker_result_proof(transcript, challenge, pid)

    def test_diagnostic_cannot_hide_a_writer_or_an_unrestored_grant(self):
        from selected_import_picker_diagnostic import require_picker_preservation

        baseline = dict(grants=(("retained", True, "owner", 3, 41),), private={"library-settings"},
                        catalogs={"synthetic": "node-and-bytes"}, pointer="original")
        proof = "library-independent-results-PristinePage-tree-aaaaaaaaaaaa"
        after = dict(baseline, private=baseline["private"] | {proof})
        require_picker_preservation(baseline, after, proof)
        for changed in (dict(after, grants=()), dict(after, pointer="new pointer"), dict(after, catalogs={}),
                        dict(after, private=after["private"] | {"library-import-cutover-PristinePage-tree-aaaaaaaaaaaa"}),
                        dict(after, private=baseline["private"])):
            with self.subTest(state=changed), self.assertRaises(RuntimeError):
                require_picker_preservation(baseline, changed, proof)

    def test_proof_reports_only_the_allowed_private_delta(self):
        from selected_import_picker_diagnostic import require_picker_preservation

        proof = "library-independent-results-PristinePage-tree-aaaaaaaaaaaa"
        before = dict(grants=(), private={"library-settings", proof}, catalogs={}, pointer="original", documents="29:1")
        with self.assertRaisesRegex(RuntimeError, "private scope"):
            require_picker_preservation(before, before, proof)

    def test_failed_diagnostic_requires_exact_preservation_without_a_success_proof(self):
        from selected_import_picker_diagnostic import require_picker_preservation

        proof = "library-independent-results-PristinePage-tree-aaaaaaaaaaaa"
        baseline = dict(grants=(("retained", True, "owner", 3, 41),), private={"library-settings"},
                        catalogs={"synthetic": "node-and-bytes"}, pointer="original", documents="29:1")
        require_picker_preservation(baseline, baseline, proof, succeeded=False)
        for changed in (dict(baseline, grants=()), dict(baseline, private=baseline["private"] | {proof})):
            with self.subTest(state=changed), self.assertRaisesRegex(RuntimeError, "private scope"):
                require_picker_preservation(baseline, changed, proof, succeeded=False)
