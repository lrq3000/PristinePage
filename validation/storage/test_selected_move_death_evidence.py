from hashlib import sha256
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch


SOURCE = "c1000000-0000-4000-8000-000000000001"
TARGET = "c1000000-0000-4000-8000-000000000002"
OPERATION = "c1000000-0000-4000-8000-000000000003"
BEFORE = "a" * 64
GRANTS = "b" * 64
START = ("INSTRUMENTATION_STATUS: class=app.pristinepage.LibraryFolderFilesJourneyTest\n"
         "INSTRUMENTATION_STATUS: test=endsProcessAfterSelectedMoveCompletionBeforePointerReplacement\n"
         "INSTRUMENTATION_STATUS_CODE: 1\n")
BOUNDARY = (f"INSTRUMENTATION_STATUS: moveDeathOperation={OPERATION}\n"
            "INSTRUMENTATION_STATUS: moveDeathPid=2441\n"
            f"INSTRUMENTATION_STATUS: moveDeathPointer={BEFORE}\n"
            f"INSTRUMENTATION_STATUS: moveDeathDestination={TARGET}\n"
            f"INSTRUMENTATION_STATUS: moveDeathGrantInventory={GRANTS}\n"
            "INSTRUMENTATION_STATUS_CODE: 74\n")
CRASH = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"


def private_transport(root, read=lambda path, content: content):
    """Implement just the read-only guest commands against real local test files."""
    def run(program, *args):
        path = root / args[-1]
        if program == "stat":
            info = path.stat(follow_symlinks=False)
            label = "directory" if path.is_dir() else "regular file"
            node = f"{label}:{info.st_dev}:{info.st_ino}"
            if args[1] == "%F:%d:%i:%s:%Y:%Z":
                node += f":{info.st_size}:1:2"
            return node + "\n"
        if program == "head":
            return read(path, path.read_bytes()[:int(args[1])]).decode("ascii")
        if program == "ls":
            return "".join(f"{item.name}\n" for item in sorted(path.iterdir()))
        if program == "sha256sum":
            return f"{sha256(path.read_bytes()).hexdigest()}  {args[-1]}\n"
        raise AssertionError(f"Unexpected private transport command: {program}")
    return run


class SelectedMoveDeathEvidenceTest(unittest.TestCase):
    def test_retained_recipe_first_on_boot_has_distinct_writer_and_reader_spends(self):
        from run_selected_recipe_death_ldplayer import retained_recipe_spends

        with TemporaryDirectory() as temporary:
            storage = Path(temporary)
            (storage / "settings-retry-spent-isolated-recipe-writer-retained-app-v1.json").touch()
            with self.assertRaisesRegex(RuntimeError, "admission is spent"):
                retained_recipe_spends(storage, first_on_boot=False)
            self.assertEqual(("isolated-recipe-writer-first-on-boot-v1", "isolated-recipe-reader-first-on-boot-v1"),
                             retained_recipe_spends(storage, first_on_boot=True))
            (storage / "settings-retry-spent-isolated-recipe-reader-first-on-boot-v1.json").touch()
            with self.assertRaisesRegex(RuntimeError, "admission is spent"):
                retained_recipe_spends(storage, first_on_boot=True)

    def test_recipe_release_admission_preserves_both_spent_predecessor_lanes(self):
        from run_selected_recipe_death_ldplayer import retained_recipe_spends

        with TemporaryDirectory() as temporary:
            storage = Path(temporary)
            for previous in ("retained-app", "first-on-boot"):
                (storage / f"settings-retry-spent-isolated-recipe-writer-{previous}-v1.json").touch()
            release = "c" * 64
            admitted = ("isolated-recipe-writer-first-on-boot-" + release + "-v1",
                        "isolated-recipe-reader-first-on-boot-" + release + "-v1")
            self.assertEqual(admitted, retained_recipe_spends(storage, first_on_boot=True, released_from=release))
            (storage / f"settings-retry-spent-{admitted[0]}.json").touch()
            with self.assertRaisesRegex(RuntimeError, "admission is spent"):
                retained_recipe_spends(storage, first_on_boot=True, released_from=release)
            with self.assertRaisesRegex(RuntimeError, "verified release"):
                retained_recipe_spends(storage, first_on_boot=True, released_from="../unknown")

    def test_recipe_death_refuses_ordinary_app_state_before_staging_a_fixture(self):
        from run_selected_recipe_death_ldplayer import exercise

        def adb(*args):
            if args[3:] == ("ls", "-A", "-1", "."):
                return "files\n"
            if args[3:] == ("ls", "-A", "-1", "files"):
                return "library-settings\n"
            self.fail(f"Unexpected command before initial selection admission: {args}")

        fixture = {"generations/fixture.complete": "b" * 64}
        with (TemporaryDirectory() as temporary,
              patch("run_selected_recipe_death_ldplayer.require_guest_documents", return_value="1:2"),
              patch("run_library_folder_picker_ldplayer.recheck_target"),
              patch("run_library_folder_picker_ldplayer.stage_independent_fixture_pair",
                    side_effect=AssertionError("Staging reached with an occupied ordinary selection"))):
            root = Path(temporary)
            run = SimpleNamespace(raw=root)
            with self.assertRaisesRegex(RuntimeError, "Unexpected ordinary selection"):
                exercise(run, {}, root, fixture, "PristinePage-tree-0123456789ab", OPERATION, adb)
            self.assertEqual([], list(root.iterdir()))

    def test_settings_move_death_requires_positive_counts_from_the_real_provider_writer(self):
        from run_library_folder_picker_ldplayer import read_settings_move_writer_death

        start = START.replace("endsProcessAfterSelectedMoveCompletionBeforePointerReplacement",
                              "endsProcessWithAnUnacknowledgedSettingsMove")
        measured = BOUNDARY.replace("INSTRUMENTATION_STATUS_CODE: 74\n", "INSTRUMENTATION_STATUS: moveDeathProviderCalls=9,3,3\n"
                                    "INSTRUMENTATION_STATUS_CODE: 74\n")
        self.assertEqual((OPERATION, "2441", BEFORE, GRANTS, (9, 3, 3)), read_settings_move_writer_death(start + measured + CRASH, SOURCE, TARGET))
        for invalid in (start + BOUNDARY + CRASH, START + measured + CRASH,
                        start + measured.replace("9,3,3", "9,0,3") + CRASH,
                        start + measured.replace("9,3,3", "9,3,3,1") + CRASH):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                read_settings_move_writer_death(invalid, SOURCE, TARGET)

    def test_armed_move_without_positive_writer_exit_never_launches_recovery(self):
        from run_selected_recipe_death_ldplayer import exercise_move
        from run_library_folder_picker_ldplayer import MOVE_DEATH_CASE

        folder = "PristinePage-tree-0123456789ab"
        calls = []

        def adb(*args, **options):
            calls.append(args)
            if args == ("shell", "settings", "get", "global", "boot_count"):
                return "42\n"
            if args[:2] == ("shell", "pidof"):
                return ""
            if args[:4] == ("shell", "run-as", "app.pristinepage.debug", "ls"):
                return "library-recipe-death-protected\n"
            if args[1:3] == ("am", "instrument"):
                self.assertIn(MOVE_DEATH_CASE, args)
                return START + BOUNDARY.replace(GRANTS, sha256(b"").hexdigest()) + CRASH
            if args[0] == "shell" and "ps -A" in args[1]:
                return "selected-processes-refused:writer-pid-present\n"
            self.fail(f"Unexpected device command: {args}")

        with (TemporaryDirectory(prefix="pristinepage-move-runner-") as temporary,
              patch("run_selected_recipe_death_ldplayer.time.monotonic", side_effect=(0, 0, 12)),
              patch("run_selected_recipe_death_ldplayer.require_guest_documents", return_value="1:2"),
              patch("run_library_folder_picker_ldplayer.stage_independent_fixture_pair"),
              patch("run_library_folder_picker_ldplayer.read_app_persisted_grants", return_value=()),
              patch("run_library_folder_picker_ldplayer.observe_move_folders", return_value={
                  "source_marker": f"pristinepage-library-v1\n{SOURCE}\n{SOURCE}\n-\n8\n512\n{'a' * 64}\n",
                  "destination_marker": f"pristinepage-library-v1\n{TARGET}\n{TARGET}\n-\n8\n512\n{'b' * 64}\n",
              })):
            class Run:
                raw = Path(temporary) / "run"
                generation = "39254b9e-5687-4fdc-b4ab-1ec6080104bd"

                def path(self, name):
                    return self.raw / name

                def save(self, path, record, *, durable):
                    path.write_text(json.dumps(record), encoding="ascii")

            run = Run()
            run.raw.mkdir()
            with self.assertRaisesRegex(RuntimeError, "writer-pid-present"):
                exercise_move(run, adb, folder, [(Path("left"), {}), (Path("right"), {})], require_target=lambda: None)
            self.assertTrue((run.raw.parent / "settings-retry-spent-move-writer-death-v1.json").is_file())
            self.assertTrue(run.path("move-death-instrumentation.txt").is_file())
            self.assertFalse(run.path("move-death-pre-cold.json").exists())
            refusal = json.loads(run.path("move-death-refusal.json").read_text("ascii"))
            self.assertEqual("armed-crash-observed", refusal["lastPhase"])
            self.assertEqual("unknown", refusal["checks"]["processAbsence"])
            self.assertFalse(refusal["replayPermitted"])
            after_refusal = tuple(calls)
            with self.assertRaisesRegex(RuntimeError, "already spent"):
                exercise_move(run, adb, folder, [(Path("left"), {}), (Path("right"), {})], require_target=lambda: None)
            self.assertEqual(after_refusal, tuple(calls))
        self.assertEqual(1, sum("instrument" in call for call in calls))
        self.assertFalse(any("force-stop" in call for call in calls))

    def test_fresh_admission_is_bound_to_reviewed_released_inventory_and_batch(self):
        from run_selected_recipe_death_ldplayer import require_fresh_admission

        rows = [["2", "retained", "0", "0", "0", "-1", "-1"]]
        scope = dict(source="a" * 40, guest="agent-pristinepage-tree-0123456789ab", include_move=True)
        receipt = dict(decision="no-compatible-released-guest", source=scope["source"], guest=scope["guest"], includeMove=True,
                       releasedGeneration=OPERATION, inventorySha256=sha256(json.dumps(rows, separators=(",", ":")).encode("ascii")).hexdigest())
        slot = dict(state="released", generation=OPERATION)
        self.assertIsNone(require_fresh_admission(receipt, slot, **scope, rows=rows))
        for changed_slot, changed_rows, changed_scope in (
            (slot | {"generation": SOURCE}, rows, scope),
            (slot | {"state": "released-with-unresolved-shutdown"}, rows, scope),
            (slot, [], scope),
            (slot, rows, scope | {"include_move": False}),
        ):
            with self.subTest(changed_slot=changed_slot, changed_rows=changed_rows, changed_scope=changed_scope), self.assertRaises(RuntimeError):
                require_fresh_admission(receipt, changed_slot, **changed_scope, rows=changed_rows)

    def test_retained_move_cannot_stage_with_room_for_only_one_grant(self):
        from run_selected_recipe_death_ldplayer import exercise_move

        folder = "PristinePage-tree-123456abcdef"
        grants = tuple((f"content://fixture.documents/tree/{i}", True, "fixture.documents", 3) for i in range(7))
        with TemporaryDirectory() as temporary:
            run = SimpleNamespace(raw=Path(temporary), generation=OPERATION)
            with self.assertRaisesRegex(RuntimeError, "two spare grant slots"):
                exercise_move(run, None, folder, [(Path("left"), {}), (Path("right"), {})],
                              require_target=lambda: self.fail("The unsafe request reached the guest"),
                              starting_grants=grants, expected_boot=12, retained_pointer=("verified", {}))
            self.assertEqual([], list(run.raw.iterdir()))

    def test_only_an_exact_armed_move_can_nominate_cold_process_readback(self):
        from run_library_folder_picker_ldplayer import read_move_writer_death

        self.assertEqual((OPERATION, "2441", BEFORE, GRANTS), read_move_writer_death(START + BOUNDARY + CRASH, SOURCE, TARGET))
        for changed in (
            START + CRASH,
            START + BOUNDARY + BOUNDARY + CRASH,
            START + BOUNDARY.replace(TARGET, SOURCE) + CRASH,
            START + BOUNDARY.replace("2441", "0") + CRASH,
            START + BOUNDARY.replace(OPERATION, "not-a-uuid") + CRASH,
            START + BOUNDARY.replace("CODE: 74", "CODE: 73") + CRASH,
            START + BOUNDARY + CRASH.replace("Process crashed.", "Assertion failed."),
        ):
            with self.subTest(changed=changed), self.assertRaises(RuntimeError):
                read_move_writer_death(changed, SOURCE, TARGET)

    def test_move_fixtures_bind_distinct_library_ids_without_changing_any_original(self):
        from make_library_folder_picker_fixture import GENERATION, make_fixture, synthetic_scan

        with TemporaryDirectory(prefix="pristinepage-move-host-fixtures-") as temporary:
            base = Path(temporary)
            source, target = base / "source", base / "target"
            first = make_fixture(source, with_scan=True, library=SOURCE)
            second = make_fixture(target, with_scan=True, alternate_scan=True, library=TARGET)
            for root, inventory, identity, alternate in ((source, first, SOURCE, False), (target, second, TARGET, True)):
                marker = (root / f"generations/{GENERATION}.complete").read_bytes()
                payload = next(name for name in inventory if name == f"objects/{synthetic_scan(alternate)[0]}")
                self.assertEqual(identity, marker.splitlines()[1].decode("ascii"))
                self.assertEqual(inventory[f"generations/{GENERATION}.complete"], sha256(marker).hexdigest())
                self.assertEqual(synthetic_scan(alternate)[1], (root / payload).read_bytes())
            self.assertNotEqual(first, second)
            with self.assertRaises(ValueError):
                make_fixture(base / "invalid", with_scan=True, library="invalid")
            self.assertFalse((base / "invalid").exists())

    def test_move_receipt_and_both_pointers_bind_exact_independent_evidence(self):
        from run_library_folder_picker_ldplayer import verify_move_acknowledgment, verify_move_recovery_records, verify_pending_move_private, verify_pending_move_records

        def checked(body):
            return body + sha256(body.encode("ascii")).hexdigest() + "\n"

        source_generation = "c2000000-0000-4000-8000-000000000001"
        target_generation = "c2000000-0000-4000-8000-000000000002"
        source_grant = "c3000000-0000-4000-8000-000000000001"
        target_grant = "c3000000-0000-4000-8000-000000000002"
        uri = "content://com.android.externalstorage.documents/tree/"
        source_uri, target_uri = uri + "home%3ASource", uri + "home%3ATarget"
        source_root, target_root = "d" * 64, "e" * 64
        old_source = f"pristinepage-library-v1\n{SOURCE}\n{source_generation}\n-\n8\n512\n{'1' * 64}\n"
        old_target = f"pristinepage-library-v1\n{TARGET}\n{target_generation}\n-\n8\n1024\n{'2' * 64}\n"
        child = f"pristinepage-library-v1\n{TARGET}\n{OPERATION}\n{target_generation}\n8\n1536\n{'3' * 64}\n"
        left = checked(f"pristinepage-library-grant-v1\n{source_grant}\n3\n{source_uri}\n")
        right = checked(f"pristinepage-library-grant-v1\n{target_grant}\n3\n{target_uri}\n")
        move_body = (f"pristinepage-selected-move-intent-v2\n42\n{OPERATION}\n2\n{source_root}\n{target_root}\n" +
                     left + right + old_source + old_target)
        move = checked(move_body)
        merge = f"pristinepage-library-copy-intent-v1\n{target_root}\n{source_root}\n" + old_target + old_source + child
        completion = "pristinepage-selected-move-complete-v1\n" + merge + move
        source_binding = sha256((left + old_source).encode("ascii")).hexdigest()
        target_binding = sha256((right + child).encode("ascii")).hexdigest()
        prior = checked(f"pristinepage-active-library-v2\n{SOURCE}\n2\n{source_grant}\n{source_generation}\n{source_binding}\n")
        adopted = checked(f"pristinepage-active-library-v2\n{TARGET}\n3\n{target_grant}\n{OPERATION}\n{target_binding}\n")
        evidence = dict(move=move, merge=merge, completion=completion, source_marker=old_source, destination_marker=old_target,
                        child_marker=child, source_uri=source_uri, destination_uri=target_uri, boot=42, operation=OPERATION,
                        issuing_pointer=prior, issuing_pointer_sha256=sha256(prior.encode("ascii")).hexdigest(),
                        source_grant=left, destination_grant=right, source_verification=old_source, destination_verification=child)
        digest = sha256(completion.encode("ascii")).hexdigest()
        pending = verify_pending_move_records(**evidence)
        self.assertEqual((digest, adopted), pending)
        record_fields = {"move", "merge", "completion", "source_grant", "destination_grant", "source_verification", "destination_verification"}
        observed = {"active": prior, "pending": adopted, "records": {key: evidence[key] for key in record_fields}}
        fixture = {key: value for key, value in evidence.items() if key not in record_fields | {"issuing_pointer"}}
        self.assertEqual(pending, verify_pending_move_private(observed, **fixture))
        with self.assertRaises(RuntimeError):
            verify_pending_move_private(observed | {"pending": prior}, **fixture)
        self.assertEqual(digest, verify_move_recovery_records(pending, adopted_pointer=adopted, observed_completion_sha256=digest))
        acknowledgment = f"pristinepage-selected-move-adopted-v1\n{digest}\n3\n{target_binding}\n"
        self.assertEqual(sha256(acknowledgment.encode("ascii")).hexdigest(),
                         verify_move_acknowledgment(pending, adopted, completion, acknowledgment))
        for pointer, record, ack in (
            (prior, completion, acknowledgment), (adopted, completion + "\n", acknowledgment),
            (adopted, completion, acknowledgment.replace("\n3\n", "\n2\n")),
            (adopted, completion, acknowledgment.replace(target_binding, source_binding)),
            (adopted, completion, acknowledgment.rstrip("\n")), (adopted, completion, acknowledgment + "\n"),
        ):
            with self.subTest(pointer=pointer, record=record, ack=ack), self.assertRaises(RuntimeError):
                verify_move_acknowledgment(pending, pointer, record, ack)
        live_move = checked(move_body.replace(f"{OPERATION}\n2\n", f"{OPERATION}\n16\n"))
        live_completion = "pristinepage-selected-move-complete-v1\n" + merge + live_move
        live_prior = checked(f"pristinepage-active-library-v2\n{SOURCE}\n16\n{source_grant}\n{source_generation}\n{source_binding}\n")
        live_adopted = checked(f"pristinepage-active-library-v2\n{TARGET}\n17\n{target_grant}\n{OPERATION}\n{target_binding}\n")
        live_evidence = evidence | dict(move=live_move, completion=live_completion, issuing_pointer=live_prior,
                                       issuing_pointer_sha256=sha256(live_prior.encode("ascii")).hexdigest())
        self.assertEqual((sha256(live_completion.encode("ascii")).hexdigest(), live_adopted),
                         verify_pending_move_records(**live_evidence, issuing_activation=16))
        with self.assertRaises(RuntimeError):
            verify_pending_move_records(**live_evidence, issuing_activation=15)
        changed_right = checked(right.rsplit("\n", 2)[0].replace(target_grant, source_generation) + "\n")
        changed_move = checked(move_body.replace(right, changed_right))
        changed_completion = "pristinepage-selected-move-complete-v1\n" + merge + changed_move
        changed_digest, changed_pointer = verify_pending_move_records(**(evidence | {
            "destination_grant": changed_right, "move": changed_move, "completion": changed_completion,
        }))
        for actual, receipt in ((prior, digest), (changed_pointer, digest), (adopted, changed_digest), (changed_pointer, changed_digest)):
            with self.subTest(actual=actual, receipt=receipt), self.assertRaises(RuntimeError):
                verify_move_recovery_records(pending, adopted_pointer=actual, observed_completion_sha256=receipt)
        wrong_uri = checked(right.rsplit("\n", 2)[0].replace(target_uri, uri + "home%3AOther") + "\n")
        wrong_checksum = right.rsplit("\n", 2)[0] + "\n" + ("0" * 64) + "\n"
        for change in ({"boot": 43}, {"destination_uri": source_uri}, {"issuing_pointer_sha256": BEFORE},
                       {"source_grant": right}, {"destination_grant": left}, {"destination_grant": wrong_uri},
                       {"destination_grant": wrong_checksum}, {"source_grant": ""}, {"destination_grant": ""},
                       {"source_verification": old_target}, {"destination_verification": old_target},
                       {"source_verification": ""}, {"destination_verification": ""},
                       {"issuing_pointer": adopted}, {"completion": "pristinepage-selected-merge-complete-v1\n" + merge},
                       {"move": checked(move_body.replace("\n42\n", "\n042\n"))},
                       {"child_marker": child.replace(target_generation, source_generation)}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                verify_pending_move_records(**(evidence | change))
        self_linked = old_source.replace("\n-\n", f"\n{source_generation}\n")
        impossible_merge = merge.replace(old_source, self_linked)
        impossible_move = checked(move_body.replace(old_source, self_linked))
        impossible_binding = sha256((left + self_linked).encode("ascii")).hexdigest()
        impossible_pointer = checked(prior.rsplit("\n", 2)[0].replace(source_binding, impossible_binding) + "\n")
        with self.assertRaises(RuntimeError):
            verify_pending_move_records(**(evidence | dict(source_marker=self_linked, source_verification=self_linked,
                merge=impossible_merge, move=impossible_move, completion="pristinepage-selected-move-complete-v1\n" + impossible_merge + impossible_move,
                issuing_pointer=impossible_pointer, issuing_pointer_sha256=sha256(impossible_pointer.encode("ascii")).hexdigest())))

    def test_private_move_paths_capture_only_explained_and_preserved_evidence(self):
        from run_library_folder_picker_ldplayer import observe_move_private, verify_move_private_transition

        folder = "PristinePage-tree-0123456789ab"
        sg, dg = "c3000000-0000-4000-8000-000000000001", "c3000000-0000-4000-8000-000000000002"
        catalog = b"m" * 512
        digest = sha256(catalog).hexdigest()
        with TemporaryDirectory(prefix="pristinepage-move-private-") as temporary:
            root = Path(temporary)
            scope = root / "files" / f"library-move-death-{folder}"
            settings = scope / "library-settings"
            attempt = scope / "library-selected-merge-v1" / "merge-stages" / OPERATION
            intent = "\n".join(["pristinepage-selected-move-intent-v2", "42", OPERATION, "2", "c" * 64, "d" * 64,
                               "pristinepage-library-grant-v1", sg, "3", "source-uri", "e" * 64,
                               "pristinepage-library-grant-v1", dg, "3", "destination-uri", "f" * 64, ""])
            paths = {
                attempt / "catalog.sqlite": catalog,
                attempt / "move.intent": intent.encode("ascii"),
                attempt / "merge.intent": b"merge\n",
                attempt / "selected-merge.complete": b"completed\n",
                settings / "active-library": b"old pointer\n",
                settings / ".active-library-123.pending": b"new pointer\n",
                settings / "folder-grants" / sg: b"source grant\n",
                settings / "folder-grants" / dg: b"destination grant\n",
                settings / "folder-verifications" / f"{sg}-{SOURCE}": b"source marker\n",
                settings / "folder-verifications" / f"{dg}-{OPERATION}": b"destination marker\n",
                settings / "default-origin": b"retained origin\n",
                scope / "library-selected-merge-v1.lock": b"",
            }
            payloads = {f"catalogs/{OPERATION}.sqlite": (len(catalog), digest),
                        f"generations/{OPERATION}.complete": (128, "b" * 64), f"objects/{'c' * 64}": (32, "c" * 64)}
            for leaf, (size, proof) in payloads.items():
                key = sha256(leaf.encode("ascii")).hexdigest()
                paths[attempt / f"{key}.spent"] = f"pristinepage-library-move-spent-v1\n{key}\n{'a' * 64}\n1:4\n{proof}\n{size}\n".encode("ascii")
            for path, content in paths.items():
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content)
            residue = scope / "scratch" / "library-pair-123"
            residue.mkdir(parents=True)

            ordinary = root / "files"
            for path, content in paths.items():
                if path.name.endswith(".pending"):
                    continue
                new = ordinary / path.relative_to(scope)
                new.parent.mkdir(parents=True, exist_ok=True)
                new.write_bytes(b"new pointer\n" if new.name == "active-library" else content)
            (ordinary / "library-working-scratch").mkdir()
            issued = ordinary / f"library-settings-move-witness-{folder}"
            issued.write_bytes(b"old pointer\n")
            ordinary_attempt = ordinary / attempt.relative_to(scope)
            ack = ordinary_attempt / "move.ack"
            ack.write_bytes(b"acknowledged\n")
            ordinary_receipt = observe_move_private(private_transport(root), folder, OPERATION, SOURCE, payloads, settings_move=True)
            self.assertEqual("new pointer\n", ordinary_receipt["active"])
            self.assertEqual("old pointer\n", ordinary_receipt["issuing"])
            self.assertEqual("acknowledged\n", ordinary_receipt["acknowledgment"])
            (ordinary_attempt / "alien.part").write_bytes(b"preserve")
            with self.assertRaises(RuntimeError):
                observe_move_private(private_transport(root), folder, OPERATION, SOURCE, payloads, settings_move=True)
            self.assertEqual(b"preserve", (ordinary_attempt / "alien.part").read_bytes())

            interlock = ordinary / f"library-move-interlock-{folder}"
            for path, content in paths.items():
                if path.name.endswith(".pending"):
                    continue
                new = interlock / path.relative_to(scope)
                new.parent.mkdir(parents=True, exist_ok=True)
                new.write_bytes(b"new pointer\n" if new.name == "active-library" else content)
            (interlock / "scratch").mkdir()
            interlock_ack = interlock / attempt.relative_to(scope) / "move.ack"
            interlock_ack.write_bytes(b"acknowledged\n")
            final_nodes = {leaf: ("1", "4") for leaf in payloads}

            def observe_interlock():
                return observe_move_private(private_transport(root), folder, OPERATION, SOURCE, payloads,
                                            interlock=True, final_nodes=final_nodes)

            recovered = observe_interlock()
            self.assertEqual("new pointer\n", recovered["active"])
            self.assertEqual("acknowledged\n", recovered["acknowledgment"])
            self.assertNotIn("issuing", recovered)
            self.assertNotIn("pending", recovered)
            final_nodes[f"catalogs/{OPERATION}.sqlite"] = ("1", "5")
            with self.assertRaisesRegex(RuntimeError, "exact published file identity"):
                observe_interlock()
            final_nodes[f"catalogs/{OPERATION}.sqlite"] = ("1", "4")
            extra = interlock / "scratch" / "unexplained"
            extra.mkdir()
            with self.assertRaisesRegex(RuntimeError, "left private scratch"):
                observe_interlock()
            extra.rmdir()
            interlock_ack.rename(interlock / "orphan.ack")
            with self.assertRaises((RuntimeError, FileNotFoundError)):
                observe_interlock()
            (interlock / "orphan.ack").rename(root / "retained.ack")
            lost = observe_move_private(private_transport(root), folder, OPERATION, SOURCE, payloads,
                                        interlock=True, final_nodes=final_nodes, late_grant_loss=True)
            self.assertIsNone(lost["acknowledgment"])
            (root / "retained.ack").rename(interlock_ack)
            with self.assertRaises(RuntimeError):
                observe_move_private(private_transport(root), folder, OPERATION, SOURCE, payloads,
                                     interlock=True, final_nodes=final_nodes, late_grant_loss=True)

            from run_settings_move_cold_evidence import observe_cold_settings_move_private
            next_id = "c3000000-0000-4000-8000-000000000009"
            next_grant = "c3000000-0000-4000-8000-000000000008"
            next_attempt = ordinary_attempt.parent / next_id
            next_attempt.mkdir()
            shutil_files = ("catalog.sqlite", "merge.intent", "selected-merge.complete")
            for leaf in shutil_files:
                (next_attempt / leaf).write_bytes((ordinary_attempt / leaf).read_bytes())
            (next_attempt / "move.intent").write_text(intent.replace(OPERATION, next_id).replace(sg, dg).replace("destination-uri", "later-uri")
                .replace(f"pristinepage-library-grant-v1\n{dg}\n3\nlater-uri", f"pristinepage-library-grant-v1\n{next_grant}\n3\nlater-uri"),
                encoding="ascii", newline="\n")
            later_settings = ordinary / "library-settings"
            (later_settings / "folder-grants" / next_grant).write_bytes(b"later grant\n")
            (later_settings / "folder-verifications" / f"{next_grant}-{next_id}").write_bytes(b"later marker\n")
            (later_settings / ".active-library-345.pending").write_bytes(b"later pointer\n")
            (ordinary / "library-working-scratch" / "library-pair-456").mkdir()
            later_payloads = {leaf.replace(OPERATION, next_id): proof for leaf, proof in payloads.items()}
            for leaf, (size, proof) in later_payloads.items():
                key = sha256(leaf.encode("ascii")).hexdigest()
                (next_attempt / f"{key}.spent").write_text(f"pristinepage-library-move-spent-v1\n{key}\n{'a' * 64}\n1:4\n{proof}\n{size}\n",
                    encoding="ascii", newline="\n")
            (ordinary_attempt / "alien.part").rename(root / "ordinary-alien.part")
            later_nodes = {leaf: ("1", "4") for leaf in later_payloads}
            def observe_real_cold(adopted):
                return observe_cold_settings_move_private(private_transport(root), ordinary_receipt, OPERATION, next_id,
                                                          later_payloads, later_nodes, adopted=adopted)

            pending_settings = observe_real_cold(False)
            self.assertEqual("new pointer\n", pending_settings["active"])
            self.assertEqual("later pointer\n", pending_settings["pending"])
            self.assertIsNone(pending_settings["acknowledgment"])
            (later_settings / "active-library").rename(root / "retained-ordinary-pointer")
            (later_settings / "active-library").write_bytes(b"later pointer\n")
            (next_attempt / "move.ack").write_bytes(b"later ack\n")
            adopted_settings = observe_real_cold(True)
            self.assertEqual(pending_settings["stable"], adopted_settings["stable"])
            self.assertEqual("later ack\n", adopted_settings["acknowledgment"])
            (ordinary_attempt / "alien.part").write_bytes(b"unexpected\n")
            with self.assertRaises(RuntimeError):
                observe_real_cold(True)

            def observe():
                return observe_move_private(private_transport(root), folder, OPERATION, SOURCE, payloads)

            before = observe()
            self.assertEqual("old pointer\n", before["active"])
            self.assertEqual("new pointer\n", before["pending"])
            completion_sha = sha256(b"completed\n").hexdigest()
            active = settings / "active-library"
            active.write_bytes(b"new pointer\n")
            with self.assertRaises(RuntimeError):
                verify_move_private_transition(before, observe(), (completion_sha, "new pointer\n"))
            active.rename(settings / "retained-old-inode")
            os.link(settings / ".active-library-123.pending", active)
            (settings / "retained-old-inode").rename(root / "retained-old-inode")
            with self.assertRaises(RuntimeError):
                verify_move_private_transition(before, observe(), (completion_sha, "new pointer\n"))
            (settings / "cold-stage").write_bytes(b"new pointer\n")
            (settings / "cold-stage").replace(active)
            verify_move_private_transition(before, observe(), (completion_sha, "new pointer\n"))
            extra = residue.parent / "library-pair-456"
            extra.mkdir()
            with self.assertRaises(RuntimeError):
                observe()
            self.assertTrue(extra.is_dir())
            extra.rename(root / "retained-extra-scratch")
            (settings / "folder-grants" / sg).write_bytes(b"Changed\n")
            with self.assertRaises(RuntimeError):
                verify_move_private_transition(before, observe(), (completion_sha, "new pointer\n"))
            alien = attempt / ".unexplained"
            alien.write_bytes(b"preserve")
            with self.assertRaises(RuntimeError):
                observe()
            self.assertEqual(b"preserve", alien.read_bytes())

    def test_private_move_record_read_rejects_same_byte_replacement_and_nonregular_leaf(self):
        from run_library_folder_picker_ldplayer import read_stable_move_leaf

        with TemporaryDirectory(prefix="pristinepage-move-private-") as temporary:
            root = Path(temporary)
            payload = b"synthetic exact evidence\n"
            (root / "receipt").write_bytes(payload)
            replace_on_read = False

            def read(path, content):
                if replace_on_read:
                    path.rename(root / "retained-receipt")
                    path.write_bytes(content)
                return content

            private = private_transport(root, read)

            record, identity = read_stable_move_leaf(private, "receipt", 64)
            self.assertEqual(payload.decode("ascii"), record)
            self.assertEqual(sha256(payload).hexdigest(), identity["sha256"])
            (root / "receipt").write_bytes(payload.replace(b"\n", b"\r\n"))
            with self.assertRaises(RuntimeError):
                read_stable_move_leaf(private_transport(root, lambda _, data: data.replace(b"\r\n", b"\n")), "receipt", 64)
            (root / "receipt").write_bytes(payload)
            replace_on_read = True
            with self.assertRaises(RuntimeError):
                read_stable_move_leaf(private, "receipt", 64)
            self.assertEqual(payload, (root / "retained-receipt").read_bytes())
            self.assertEqual(payload, (root / "receipt").read_bytes())
            (root / "receipt").rename(root / "replacement")
            (root / "receipt").mkdir()
            with self.assertRaises(RuntimeError):
                read_stable_move_leaf(private, "receipt", 64)

    def test_move_lock_accepts_the_android_empty_regular_file_label_only_for_zero_bytes(self):
        from run_library_folder_picker_ldplayer import read_stable_move_leaf

        path = "files/library-selected-merge-v1.lock"
        def transport(kind, size):
            return lambda verb, *_: (f"{kind}:2066:1050398:{size}:1795790535:1795790535\n" if verb == "stat"
                                    else f"{sha256(b'').hexdigest()}  {path}\n")

        _, identity = read_stable_move_leaf(transport("regular empty file", 0), path, 0, text=False)
        self.assertEqual(("2066", "1050398", "0", "1795790535", "1795790535"), identity["node"])
        for kind, size, cap in (("directory", 0, 0), ("symbolic link", 0, 0), ("regular empty file", 1, 1), ("regular empty file", 0, 1)):
            with self.subTest(kind=kind, size=size, cap=cap), self.assertRaises(RuntimeError):
                read_stable_move_leaf(transport(kind, size), path, cap, text=False)

    def test_move_folders_preserve_source_predecessor_and_unowned_originals(self):
        from make_library_folder_picker_fixture import GENERATION, make_fixture, synthetic_scan
        from run_library_folder_picker_ldplayer import observe_move_folders

        folder = "PristinePage-tree-0123456789ab"
        with TemporaryDirectory(prefix="pristinepage-move-folders-") as temporary:
            root = Path(temporary)
            parent = root / folder
            parent.mkdir()
            source, target = (parent / f"Library-{side}-0123456789ab" for side in ("Left", "Right"))
            left_files = make_fixture(source, with_scan=True, alternate_scan=True, library=SOURCE)
            right_files = make_fixture(target, with_scan=True, library=TARGET)
            private = private_transport(root)

            replace_stage = False

            def adb(prefix, program, *args):
                self.assertEqual("shell", prefix)
                relative = args[-1].removeprefix("/sdcard/Documents/")
                result = private(program, *args[:-1], relative)
                if replace_stage and program == "stat" and args[-1].endswith(f"/merge-staging-{OPERATION}") and not (root / "old-stage").exists():
                    (root / relative).rename(root / "old-stage")
                    (root / relative).mkdir()
                return result.replace(f"  {relative}\n", f"  {args[-1]}\n") if program == "sha256sum" else result

            baseline = observe_move_folders(adb, folder, left_files, right_files)
            catalog = b"C" * 512
            child = f"pristinepage-library-v1\n{TARGET}\n{OPERATION}\n{GENERATION}\n8\n512\n{sha256(catalog).hexdigest()}\n"
            extra_digest, extra_bytes, _ = synthetic_scan(alternate=True)
            (target / f"catalogs/{OPERATION}.sqlite").write_bytes(catalog)
            (target / f"generations/{OPERATION}.complete").write_bytes(child.encode("ascii"))
            (target / f"objects/{extra_digest}").write_bytes(extra_bytes)
            stage = target / f"merge-staging-{OPERATION}"
            stage.mkdir()

            def observe():
                return observe_move_folders(adb, folder, left_files, right_files, operation=OPERATION, baseline=baseline)

            published = observe()
            self.assertEqual(child, published["child_marker"])
            self.assertEqual((len(extra_bytes), extra_digest), published["payloads"][f"objects/{extra_digest}"])
            self.assertEqual(published, observe())
            (stage / "unexplained").write_bytes(b"preserve")
            with self.assertRaises(RuntimeError):
                observe()
            (stage / "unexplained").rename(root / "retained-stage-entry")
            replace_stage = True
            with self.assertRaises(RuntimeError):
                observe()
            self.assertTrue((root / "old-stage").is_dir())
            replace_stage = False
            (source / f"objects/{extra_digest}").rename(root / "retired-original")
            (source / f"objects/{extra_digest}").write_bytes(extra_bytes)
            with self.assertRaises(RuntimeError):
                observe()
            self.assertEqual(extra_bytes, (root / "retired-original").read_bytes())

    def test_cold_settings_target_admits_only_the_direct_child_and_expected_original(self):
        from make_library_folder_picker_fixture import GENERATION, make_fixture, synthetic_scan
        from run_settings_move_cold_evidence import observe_cold_move_target

        folder = "PristinePage-tree-0123456789ab"
        target = f"{folder}/Library-Left-0123456789ab"
        with TemporaryDirectory(prefix="pristinepage-settings-cold-target-") as temporary:
            root = Path(temporary)
            (root / folder).mkdir()
            inventory = make_fixture(root / target, with_scan=True, library=TARGET)
            actual = private_transport(root)

            def adb(prefix, program, *args):
                self.assertEqual("shell", prefix)
                relative = args[-1].removeprefix("/sdcard/Documents/")
                result = actual(program, *args[:-1], relative)
                return result.replace(f"  {relative}\n", f"  {args[-1]}\n") if program == "sha256sum" else result

            baseline = observe_cold_move_target(adb, folder, inventory)
            catalog = b"C" * 512
            marker = f"pristinepage-library-v1\n{TARGET}\n{OPERATION}\n{GENERATION}\n8\n512\n{sha256(catalog).hexdigest()}\n"
            incoming, payload, _ = synthetic_scan(alternate=True)
            (root / target / f"catalogs/{OPERATION}.sqlite").write_bytes(catalog)
            (root / target / f"generations/{OPERATION}.complete").write_text(marker, encoding="ascii", newline="\n")
            (root / target / f"objects/{incoming}").write_bytes(payload)
            (root / target / f"merge-staging-{OPERATION}").mkdir()
            post = observe_cold_move_target(adb, folder, inventory, operation=OPERATION, baseline=baseline,
                                            original=(len(payload), incoming))
            self.assertEqual(marker, post["child"])
            self.assertEqual((len(payload), incoming), post["payloads"][f"objects/{incoming}"])
            old = root / target / f"catalogs/{GENERATION}.sqlite"
            old.rename(root / "old-catalog")
            old.write_bytes((root / "old-catalog").read_bytes())
            with self.assertRaises(RuntimeError):
                observe_cold_move_target(adb, folder, inventory, operation=OPERATION, baseline=baseline,
                                         original=(len(payload), incoming))

    def test_cold_settings_adoption_is_not_accepted_if_recovery_changes_the_old_pending_stage(self):
        from run_settings_move_cold_evidence import verify_settings_cold_transition

        before = dict(active="issuing pointer", activeNode={"node": ("1", "5"), "sha256": "a" * 64},
                      pending="adopted pointer", stable={"pending": "pinned pending node"}, records={"completion": "done"},
                      directories={"scratch": "pinned scratch"}, acknowledgment=None)
        after = dict(before, active="adopted pointer", activeNode={"node": ("1", "6"), "sha256": "b" * 64},
                     acknowledgment="ack")
        verify_settings_cold_transition(before, after, "adopted pointer")
        for change in (dict(stable={"pending": "replaced pending node"}), dict(activeNode=before["activeNode"]),
                       dict(active="unrelated pointer"), dict(acknowledgment=None), dict(pending="unrelated stage")):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                verify_settings_cold_transition(before, after | change, "adopted pointer")

    def test_cold_settings_preserves_complete_remapped_history_for_matching_scan(self):
        from run_settings_move_cold_evidence import verify_cold_settings_rows

        base, extra = "a" * 64, "b" * 64
        first, second, alternate, turned = b"first", b"second", b"alternate", b"turned"
        def row(name, order, digest, current, revision, body, parent):
            identity = sha256(b"pristinepage-recipe-json-v1\0" + len(body).to_bytes(4, "big") + body).hexdigest()
            return ("Synthetic folder test", name, order, digest, current, revision, 1, body, identity, parent)

        destination = [row("Synthetic.png", 0, base, 2, 1, first, None), row("Synthetic.png", 0, base, 2, 2, second, 1)]
        incoming = [*destination, row("Additional synthetic.png", 1, extra, 2, 1, alternate, None),
                    row("Additional synthetic.png", 1, extra, 2, 2, turned, 1)]
        merged = [row("Synthetic.png", 0, base, 4, 1, first, None), row("Synthetic.png", 0, base, 4, 2, second, 1),
                  row("Synthetic.png", 0, base, 4, 3, first, None), row("Synthetic.png", 0, base, 4, 4, second, 3),
                  *incoming[2:]]
        verify_cold_settings_rows(destination, incoming, merged)
        for invalid in (merged[:-1], merged + merged[:1], [*merged[:3], (*merged[3][:-1], 1), *merged[4:]],
                        [*merged[:5], (*merged[5][:4], 4, *merged[5][5:])]):
            with self.subTest(invalid=invalid), self.assertRaises(RuntimeError):
                verify_cold_settings_rows(destination, incoming, invalid)


if __name__ == "__main__":
    unittest.main()
