"""Independent host controls for the exact populated Default Move receipt."""
from contextlib import closing
from hashlib import sha256
import json
from pathlib import Path
import os
import sqlite3
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

from default_populated_move_readback import (
    CASE, checks, default_populated_move_command, observe_default_move_attempt, require_owned_move_catalog, verify_default_move_scan_history,
    verify_default_populated_move,
)


class DefaultPopulatedMoveReadbackTest(unittest.TestCase):
    default = "aaaaaaaa-aaaa-4aaa-8aaa-000000000001"
    incoming = "aaaaaaaa-aaaa-4aaa-8aaa-000000000002"
    library = "aaaaaaaa-aaaa-4aaa-8aaa-000000000003"
    predecessor = "aaaaaaaa-aaaa-4aaa-8aaa-000000000004"
    operation = "aaaaaaaa-aaaa-4aaa-8aaa-000000000005"
    folder = "/sdcard/Documents/PristinePage-tree-123456abcdef/Library-Left"
    uri = "content://com.android.externalstorage.documents/tree/home%3APristinePage-tree-123456abcdef%2FLibrary-Left"

    def test_terminal_destination_compares_json_snapshots_without_ignoring_node_changes(self):
        from run_isolated_default_move_recovery_ldplayer import record_failed_destination

        folder = "PristinePage-tree-123456abcdef"
        leaf = "catalogs/synthetic.sqlite"
        exact = {"marker": "exact marker\n", "directories": {"catalogs": "directory:1:2"},
                 "proofs": {leaf: {"node": ("1", "3", "8", "9", "9"), "sha256": "a" * 64}}, "payload": None}
        stored = json.loads(json.dumps(exact))
        replaced = dict(exact, proofs={leaf: dict(exact["proofs"][leaf], node=("1", "4", "8", "9", "9"))})

        for observed, expected in ((exact, "unchanged"), (replaced, "partial-or-unverified")):
            with self.subTest(expected=expected), patch("run_isolated_default_move_recovery_ldplayer.observe_destination",
                    return_value=observed, side_effect=[observed, RuntimeError("no direct child")]):
                run = Mock()
                record_failed_destination(run, lambda *_a, **_kw: "", lambda: None, folder, {}, stored)
                result = run.save.call_args.args[1]
                self.assertEqual(expected, result["state"])
                self.assertFalse(result["replayPermitted"])

    def test_witness_captures_failure_inventory_only_after_a_matched_terminal_result(self):
        from selected_settings_export_readback import run_selected_export_witness

        for ended in (True, False):
            with self.subTest(ended=ended):
                run = Mock()
                run.writer_may_be_active = False
                command = ("shell", "am", "instrument")
                preserve, observe_failure = Mock(), Mock()

                def adb(*args, **options):
                    if args == command:
                        if ended:
                            return "terminal synthetic result"
                        raise subprocess.TimeoutExpired(args, options["timeout"])
                    return "4\n"

                with patch("selected_settings_export_readback.checks.read_results", return_value=([], ["isolated"])), \
                        patch("selected_settings_export_readback.await_writer_exit_with_evidence"), \
                        self.assertRaises(RuntimeError if ended else subprocess.TimeoutExpired):
                    run_selected_export_witness(run, adb, Mock(), command, preserve, case="isolated",
                                                on_terminal_failure=observe_failure)
                self.assertEqual(ended, observe_failure.called)
                self.assertEqual(ended, preserve.called)
                self.assertEqual(not ended, run.writer_may_be_active)

    @staticmethod
    def digest(text):
        return sha256(text.encode("ascii")).hexdigest()

    def sealed(self, body):
        return body + self.digest(body) + "\n"

    def evidence(self):
        source = f"pristinepage-library-v1\n{self.default}\n{self.incoming}\n-\n8\n4096\n{'1' * 64}\n"
        predecessor = f"pristinepage-library-v1\n{self.library}\n{self.predecessor}\n-\n8\n8192\n{'2' * 64}\n"
        child = f"pristinepage-library-v1\n{self.library}\n{self.operation}\n{self.predecessor}\n8\n16384\n{'3' * 64}\n"
        grant = self.sealed(f"pristinepage-library-grant-v1\n{self.operation}\n3\n{self.uri}\n")
        merge = f"pristinepage-library-copy-intent-v1\n{'4' * 64}\n{'5' * 64}\n" + predecessor + source + child
        intent = self.sealed(f"pristinepage-default-populated-move-intent-v1\n{self.default}\n1\n24\n" + grant + merge)
        completion = f"pristinepage-default-populated-move-complete-v1\n{self.operation}\n{self.digest(intent)}\n"
        ack = f"pristinepage-default-populated-move-adopted-v1\n{self.digest(completion)}\n2\n"
        pointer = self.sealed(f"pristinepage-active-library-v2\n{self.library}\n2\n{self.operation}\n"
                              f"{self.operation}\n{self.digest(grant + child)}\n")
        return dict(before_pointer=self.sealed(f"pristinepage-active-library-v1\n{self.default}\n1\n-\n-\n"),
                    after_pointer=pointer, destination=self.folder, tree=self.uri, boot=24, operation=self.operation,
                    predecessor_marker=predecessor, child_marker=child, source_catalog=(4096, "1" * 64),
                    intent=intent, completion=completion, acknowledgment=ack)

    def test_binds_independent_catalogs_and_exact_adopted_pointer(self):
        self.assertEqual(self.operation, verify_default_populated_move(**self.evidence()))

    def test_cold_populated_move_requires_exact_staged_pointer_and_same_boot_adoption(self):
        from default_populated_move_readback import verify_cold_default_populated_move

        source = self.evidence()
        pending = source.pop("after_pointer")
        ack = source.pop("acknowledgment")
        initial = source["before_pointer"]
        exact = dict(source, pending_pointer=pending, current_pointer=initial,
                     acknowledgment=None, reader_boot=None)
        self.assertEqual(self.operation, verify_cold_default_populated_move(**exact))
        with self.assertRaises(RuntimeError):
            verify_cold_default_populated_move(**(exact | dict(pending_pointer=initial)))
        with self.assertRaises(RuntimeError):
            verify_cold_default_populated_move(**(exact | dict(acknowledgment=ack)))
        finished = exact | dict(current_pointer=pending, acknowledgment=ack, reader_boot=source["boot"])
        self.assertEqual(self.operation, verify_cold_default_populated_move(**finished))
        for drift in (dict(reader_boot=source["boot"] + 1), dict(current_pointer=initial), dict(acknowledgment=None)):
            with self.subTest(drift=drift), self.assertRaises(RuntimeError):
                verify_cold_default_populated_move(**(finished | drift))

    def test_return_refuses_a_substitute_origin_or_database_on_the_retained_guest(self):
        from run_returned_default_empty_move import retained_default_binding

        evidence = self.evidence()
        intent = evidence["intent"]
        outcome = {"private": {"intent": intent}, "writerBoot": evidence["boot"]}
        original = evidence["before_pointer"]
        exact_source = {"sourceKey": intent.splitlines()[11]}
        self.assertEqual(self.default, retained_default_binding(outcome, original, exact_source))
        alternate = self.sealed(f"pristinepage-active-library-v1\n{self.incoming}\n1\n-\n-\n")
        for pointer, source in ((alternate, exact_source), (original, {"sourceKey": "a" * 64})):
            with self.subTest(pointer=pointer, source=source), self.assertRaises(RuntimeError):
                retained_default_binding(outcome, pointer, source)

    def test_empty_move_requires_returned_default_and_a_new_initial_generation(self):
        from default_populated_move_readback import verify_returned_default_empty_move

        marker = f"pristinepage-library-v1\n{self.default}\n{self.operation}\n-\n8\n4096\n{'1' * 64}\n"
        grant = self.sealed(f"pristinepage-library-grant-v1\n{self.operation}\n3\n{self.uri}\n")
        returned = self.sealed(f"pristinepage-active-library-v1\n{self.default}\n3\n-\n-\n")
        origin = self.sealed(f"pristinepage-active-library-v1\n{self.default}\n1\n-\n-\n")
        descriptor = "7:10:11"
        key = self.digest(f"pristinepage-selected-root-v1\n{self.uri}\nObservation(mount=7, identity=Identity(device=10, inode=11))")
        body = f"pristinepage-empty-destination-move-intent-v1\nDEFAULT\n{self.default}\n3\n24\n{'5' * 64}\n{key}\n"
        intent = self.sealed(body + grant + marker)
        complete = f"pristinepage-empty-destination-move-complete-v1\n{self.operation}\n{self.digest(intent)}\n"
        ack = f"pristinepage-empty-destination-move-adopted-v1\n{self.operation}\n{self.digest(complete)}\n4\n"
        adopted = self.sealed(f"pristinepage-active-library-v2\n{self.default}\n4\n{self.operation}\n"
                              f"{self.operation}\n{self.digest(grant + marker)}\n")
        args = dict(origin=origin, returned=returned, adopted=adopted, destination=self.folder, tree=self.uri,
                    operation=self.operation, boot=24, marker=marker, grant=grant, source_key="5" * 64,
                    intent=intent, complete=complete, ack=ack, catalog=(4096, "1" * 64), destination_descriptor=descriptor)
        self.assertEqual(self.default, verify_returned_default_empty_move(**args))
        for field, changed in (("returned", origin), ("source_key", "4" * 64), ("boot", 25),
                               ("catalog", (8192, "1" * 64)), ("ack", ack.replace("\n4\n", "\n3\n")),
                               ("marker", marker.replace("\n-\n", f"\n{self.predecessor}\n")),
                               ("grant", grant.replace("\n3\n", "\n1\n")), ("adopted", returned),
                               ("destination_descriptor", "7:10:12")):
            with self.subTest(field=field), self.assertRaises(RuntimeError):
                verify_returned_default_empty_move(**(args | {field: changed}))

        changed_intent = self.sealed(body.replace(key, "7" * 64) + grant + marker)
        changed_complete = complete.replace(self.digest(intent), self.digest(changed_intent))
        with self.assertRaises(RuntimeError):
            verify_returned_default_empty_move(**(args | dict(intent=changed_intent, complete=changed_complete,
                ack=ack.replace(self.digest(complete), self.digest(changed_complete)))))

    def test_empty_fixture_check_requires_successful_exact_listing_and_distinct_nodes(self):
        from default_empty_move_readback import note_empty_directory

        folder = "PristinePage-tree-123456abcdef"
        child, _ = checks.independent_fixture_children(folder)
        root = f"/sdcard/Documents/{folder}"
        keys = {
            ("stat", "-c", "%F:%d:%i", root): "directory:2:10\n",
            ("stat", "-c", "%F:%d:%i", f"{root}/{child}"): "directory:2:11\n",
            ("ls", "-A", "-1", root): f"{child}\n",
            ("ls", "-A", "-1", f"{root}/{child}"): "",
        }

        def observe(supplement):
            def adb(shell, *argv):
                self.assertEqual("shell", shell)
                return (keys | supplement)[argv]
            return note_empty_directory(adb, folder)

        self.assertEqual(f"{root}/{child}", observe({})[0])
        for command, output in (
            (("ls", "-A", "-1", root), f"{child}\n{child}\n"),
            (("ls", "-A", "-1", f"{root}/{child}"), "unexpected.txt\n"),
            (("stat", "-c", "%F:%d:%i", f"{root}/{child}"), "directory:2:10\n"),
        ):
            with self.subTest(command=command, output=output), self.assertRaises(RuntimeError):
                observe({command: output})

    def test_cold_empty_move_keeps_copies_when_boot_does_not_match(self):
        from default_populated_move_readback import verify_initial_default_cold_empty_move

        marker = f"pristinepage-library-v1\n{self.default}\n{self.operation}\n-\n8\n4096\n{'1' * 64}\n"
        grant = self.sealed(f"pristinepage-library-grant-v1\n{self.operation}\n3\n{self.uri}\n")
        origin = self.sealed(f"pristinepage-active-library-v1\n{self.default}\n1\n-\n-\n")
        key = self.digest(f"pristinepage-selected-root-v1\n{self.uri}\nObservation(mount=7, identity=Identity(device=10, inode=11))")
        intent = self.sealed(f"pristinepage-empty-destination-move-intent-v1\nDEFAULT\n{self.default}\n1\n24\n{'5' * 64}\n{key}\n" + grant + marker)
        complete = f"pristinepage-empty-destination-move-complete-v1\n{self.operation}\n{self.digest(intent)}\n"
        acknowledgment = f"pristinepage-empty-destination-move-adopted-v1\n{self.operation}\n{self.digest(complete)}\n2\n"
        child = checks.move_pointer(marker, 2, grant)
        facts = dict(origin=origin, issuing=origin, pending=child, destination=self.folder, tree=self.uri,
                     operation=self.operation, issuing_boot=24, marker=marker, grant=grant, source_key="5" * 64,
                     intent=intent, complete=complete, catalog=(4096, "1" * 64), destination_descriptor="7:10:11")
        self.assertEqual("adopted", verify_initial_default_cold_empty_move(**facts, observed_boot=24, active=child, ack=acknowledgment))
        for boot in (25, None):
            self.assertEqual("retained", verify_initial_default_cold_empty_move(**facts, observed_boot=boot, active=origin, ack=None))
            with self.subTest(boot=boot), self.assertRaises(RuntimeError):
                verify_initial_default_cold_empty_move(**facts, observed_boot=boot, active=child, ack=acknowledgment)
        with self.assertRaises(RuntimeError):
            verify_initial_default_cold_empty_move(**facts, observed_boot=24, active=origin, ack=None)
        with self.assertRaises(RuntimeError):
            verify_initial_default_cold_empty_move(**dict(facts, pending=origin), observed_boot=25, active=origin, ack=None)

    def test_cold_empty_move_writer_requires_the_exact_checkpoint_and_process_death(self):
        from cold_default_empty_move_witness import WRITER, read_writer_checkpoint

        test_class, method = WRITER.split("#")
        expected = dict(Challenge=self.operation, Pid="2441", Boot="24", Operation=self.predecessor,
                        Issuing="b" * 64, Library=self.default, Root="7:10:11", Descriptors="c" * 64,
                        CatalogIdentity="/".join((self.default, self.operation, self.predecessor)), Original=self.operation)
        start = f"INSTRUMENTATION_STATUS: class={test_class}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: 1\n"
        details = "".join(f"INSTRUMENTATION_STATUS: coldEmptyMove{key}={value}\n" for key, value in expected.items())
        boundary = "INSTRUMENTATION_STATUS_CODE: 77\nINSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
        self.assertEqual(expected, read_writer_checkpoint(start + details + boundary, 24, self.operation))
        for transcript in (start + details + boundary.replace("Process crashed.", "Process ended."),
                           start + details.replace("coldEmptyMoveBoot=24", "coldEmptyMoveBoot=25") + boundary,
                           start + details.replace("coldEmptyMoveRoot=7:10:11", "coldEmptyMoveRoot=0:10:11") + boundary):
            with self.subTest(output=transcript), self.assertRaises(RuntimeError):
                read_writer_checkpoint(transcript, 24, self.operation)

    def test_cold_populated_writer_checkpoint_binds_full_durable_record(self):
        from cold_default_populated_move_witness import WRITER, read_writer_checkpoint

        test_class, method = WRITER.split("#")
        fields = dict(Challenge=self.operation, Pid="2441", Boot="24", Operation=self.incoming,
                      Issuing="a" * 64, Library=self.default, Tree=self.uri, Root="7:10:11",
                      Predecessor=self.predecessor, DestinationLibrary=self.library,
                      CatalogIdentity="/".join((self.default, self.operation, self.predecessor)),
                      Original=self.operation, OriginalNode="10:51",
                      Descriptors="c" * 64, Completion="d" * 64, PendingPointer="e" * 64,
                      PredecessorPublication="f" * 64, ChildPublication="1" * 64, Grants="2" * 64)
        proof = self.digest("".join(f"{key}={value}\n" for key, value in fields.items()))
        start = f"INSTRUMENTATION_STATUS: class={test_class}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: 1\n"
        details = "".join(f"INSTRUMENTATION_STATUS: coldPopulatedMove{key}={value}\n" for key, value in (fields | dict(Proof=proof)).items())
        boundary = "INSTRUMENTATION_STATUS_CODE: 78\nINSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"
        self.assertEqual(fields | dict(Proof=proof), read_writer_checkpoint(start + details + boundary, 24, self.operation, self.predecessor))
        for transcript in (start + details + boundary.replace("Process crashed.", "Process ended."),
                           start + details.replace("coldPopulatedMovePid=2441", "coldPopulatedMovePid=2442") + boundary):
            with self.subTest(output=transcript), self.assertRaises(RuntimeError):
                read_writer_checkpoint(transcript, 24, self.operation, self.predecessor)

    def test_cold_empty_move_refuses_spends_for_identical_bytes_at_a_different_identity(self):
        from cold_default_empty_move_witness import verify_publication_spends

        catalog = f"catalogs/{self.operation}.sqlite"
        marker = f"generations/{self.operation}.complete"
        original = f"objects/{'a' * 64}"
        descriptor = f"9:7:10\n9:7:11\n{catalog}\t9:7:12\t7:21\n{marker}\t9:7:13\t7:22\n{original}\t9:7:14\t7:23\n"
        root = "home:PristinePage-tree-123456abcdef/Library-Left"
        payloads = {catalog: (4096, "b" * 64), marker: (157, "c" * 64), original: (81, "a" * 64)}
        spends = {}
        for name, parent, inode in ((catalog, 12, 21), (marker, 13, 22), (original, 14, 23)):
            namespace = name.split("/")[0]
            parent_record = f"{root}\t(7, 10)\n{root}\t(7, 10)\n{root}/staging\t(7, 11)\n{root}/{namespace}\t(7, {parent})"
            parent_hash = sha256(parent_record.encode("ascii")).hexdigest()
            key = sha256(name.encode("ascii")).hexdigest()
            extent, digest = payloads[name]
            spends[name] = f"pristinepage-library-move-spent-v1\n{key}\n{parent_hash}\n7:{inode}\n{digest}\n{extent}\n"
        verify_publication_spends(descriptor, self.uri, "9:7:10", payloads, spends)
        for changed in (spends[catalog].replace("\n7:21\n", "\n7:31\n"),
                        spends[catalog].replace(spends[catalog].splitlines()[2], "0" * 64)):
            with self.subTest(spend=changed), self.assertRaises(RuntimeError):
                verify_publication_spends(descriptor, self.uri, "9:7:10", payloads, {**spends, catalog: changed})

    def test_live_attempt_readback_requires_closed_owned_catalogs_and_exact_spends(self):
        with TemporaryDirectory(prefix="pristinepage-ordinary-move-attempt-") as temp:
            root = Path(temp)
            attempt = root / "files/library-default-populated-move-v1" / self.operation
            attempt.mkdir(parents=True)
            records = self.evidence()
            for key in ("intent", "completion", "acknowledgment"):
                leaf = {"intent": "intent", "completion": "complete", "acknowledgment": "ack"}[key]
                (attempt / f"move-default-populated.{leaf}").write_bytes(records[key].encode("ascii"))
            source, candidate = b"closed source fixture", b"closed candidate fixture"
            for name, role, payload in (("source.sqlite", "source", source), ("catalog.sqlite", "candidate", candidate)):
                (attempt / name).write_bytes(payload)
                os.link(attempt / name, attempt / f"move-default-populated.{role}-owner")
            fingerprint = (len(candidate), sha256(candidate).hexdigest())
            catalog_leaf = f"catalogs/{self.operation}.sqlite"
            key = self.digest(catalog_leaf)
            spend = attempt / f"{key}.spent"
            spend.write_bytes(f"pristinepage-library-move-spent-v1\n{key}\n{'a' * 64}\n3:4\n{fingerprint[1]}\n{fingerprint[0]}\n".encode("ascii"))

            def private(*args):
                # The boundary translates Android stat/head/hash output; actual local nodes and bytes back this fixture.
                path = root / args[-1]
                if args[0] == "ls":
                    return "".join(child.name + "\n" for child in sorted(path.iterdir()))
                if args[0] == "head":
                    return path.read_bytes()[:int(args[2])].decode("ascii")
                if args[0] == "sha256sum":
                    return f"{sha256(path.read_bytes()).hexdigest()}  {args[-1]}\n"
                node = path.stat()
                identity = f"{node.st_dev}:{node.st_ino}"
                kind = "directory" if path.is_dir() else "regular file"
                fields = {"%F:%d:%i": f"{kind}:{identity}", "%d:%i:%h": f"{identity}:{node.st_nlink}",
                          "%F:%d:%i:%s:%Y:%Z": f"{kind}:{identity}:{node.st_size}:{int(node.st_mtime)}:{int(node.st_ctime)}"}
                return fields[args[2]] + "\n"

            payloads = {catalog_leaf: fingerprint}
            observed = observe_default_move_attempt(private, self.operation, payloads, fingerprint)
            self.assertEqual((len(source), sha256(source).hexdigest()), observed["source_catalog"])
            self.assertEqual(records["completion"], observed["completion"])
            self.assertEqual(records["acknowledgment"], observed["acknowledgment"])
            spent_bytes = spend.read_bytes()
            spend.write_bytes(spent_bytes.replace(fingerprint[1].encode("ascii"), b"0" * 64))
            with self.assertRaisesRegex(RuntimeError, "exact payload"):
                observe_default_move_attempt(private, self.operation, payloads, fingerprint)
            spend.write_bytes(spent_bytes)
            (attempt / "catalog.sqlite-wal").touch()
            with self.assertRaisesRegex(RuntimeError, "inventory"):
                observe_default_move_attempt(private, self.operation, payloads, fingerprint)
            (attempt / "catalog.sqlite-wal").unlink()
            alias = attempt / "move-default-populated.source-owner"
            alias.unlink()
            alias.write_bytes(source)
            with self.assertRaisesRegex(RuntimeError, "hard-link owner"):
                observe_default_move_attempt(private, self.operation, payloads, fingerprint)
        self.assertFalse(root.exists())

    def test_invokes_only_the_exact_synthetic_settings_journey(self):
        folder = "PristinePage-tree-123456abcdef"
        self.assertEqual(("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                          "-e", "libraryFixtureFolder", folder, "-e", "libraryDestinationPredecessor", self.predecessor,
                          "-e", "libraryDefaultPopulatedMoveFixture", "fresh-synthetic", checks.RUNNER),
                         default_populated_move_command(folder, self.predecessor))
        for name, generation in ((folder + "/Library-Left", self.predecessor), (folder, self.predecessor + "\n")):
            with self.subTest(name=name, generation=generation), self.assertRaises(RuntimeError):
                default_populated_move_command(name, generation)

    def test_isolated_recovery_command_cannot_dispatch_ordinary_settings_or_multiple_cases(self):
        from default_populated_move_readback import isolated_default_move_command

        folder = "PristinePage-tree-123456abcdef"
        expected = "app.pristinepage.LibraryFolderFilesJourneyTest#defaultMoveToPopulatedFilesFolderRecoversWithoutReplayingTheWriter"
        self.assertEqual(("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", expected,
                          "-e", "libraryFixtureFolder", folder, "-e", "libraryDestinationPredecessor", self.predecessor, checks.RUNNER),
                         isolated_default_move_command(folder, self.predecessor))
        for altered in ((folder + "/Library-Left", self.predecessor), (folder, self.predecessor + "," + self.operation)):
            with self.assertRaises(RuntimeError):
                isolated_default_move_command(*altered)

    def test_isolated_destination_requires_one_exact_direct_child_of_the_only_staged_tip(self):
        from default_populated_move_readback import verify_isolated_move_child

        evidence = self.evidence()
        prior = f"{self.predecessor}.complete"
        child = f"{self.operation}.complete"
        self.assertEqual((self.operation, 16384, "3" * 64), verify_isolated_move_child(
            evidence["predecessor_marker"], [prior, child], evidence["child_marker"]))
        for listing, marker in (([child], evidence["child_marker"]),
                                ([prior, child, prior], evidence["child_marker"]),
                                ([prior, child], evidence["child_marker"].replace(self.predecessor, self.incoming)),
                                ([prior, child], evidence["child_marker"].replace(self.library, self.default))):
            with self.assertRaisesRegex(RuntimeError, "exact Default Move successor"):
                verify_isolated_move_child(evidence["predecessor_marker"], listing, marker)

    def test_isolated_destination_readback_preserves_old_nodes_and_requires_empty_stage(self):
        from default_populated_move_readback import ISOLATED_ORIGINAL
        from make_library_folder_picker_fixture import GENERATION
        from run_isolated_default_move_recovery_ldplayer import observe_destination

        folder = "PristinePage-tree-123456abcdef"
        left, _ = checks.independent_fixture_children(folder)
        with TemporaryDirectory(prefix="readback-isolated-destination-") as scratch:
            host = Path(scratch)
            child = host / folder / left
            for name in ("catalogs", "generations", "objects"):
                (child / name).mkdir(parents=True)

            def write(name, data):
                (child / name).write_bytes(data)
                return sha256(data).hexdigest()

            added = b"iVBORw0KGgoAAAANSUhEUgAAAAMAAAACCAIAAAASFvFNAAAAGElEQVR4nGP4z8DAAME2NjYVFRX///8HAD+JCBdips5AAAAAAElFTkSuQmCC"
            from base64 import b64decode
            added = b64decode(added)
            first = write("catalogs/" + GENERATION + ".sqlite", bytes(512))
            prior_marker = f"pristinepage-library-v1\n{self.library}\n{GENERATION}\n-\n8\n512\n{first}\n"
            prior_object = sha256(b"kept").hexdigest()
            inventory = {f"catalogs/{GENERATION}.sqlite": first,
                         f"generations/{GENERATION}.complete": write(f"generations/{GENERATION}.complete", prior_marker.encode("ascii")),
                         f"objects/{prior_object}": write(f"objects/{prior_object}", b"kept")}

            def adb(shell, command, *args):
                self.assertEqual("shell", shell)
                path = host / args[-1].removeprefix("/sdcard/Documents/")
                if command == "ls":
                    return "".join(item.name + "\n" for item in sorted(path.iterdir()))
                if command == "stat":
                    attrs = path.stat()
                    prefix = f"{'directory' if path.is_dir() else 'regular file'}:7:{attrs.st_ino}"
                    return prefix + (f":{attrs.st_size}:{int(attrs.st_mtime)}:{int(attrs.st_ctime)}" if "%s" in args[1] else "") + "\n"
                if command == "head":
                    return path.read_bytes()[:int(args[1])].decode("ascii")
                if command == "sha256sum":
                    return f"{sha256(path.read_bytes()).hexdigest()}  {args[-1]}\n"
                self.fail(f"Unexpected on-device mutation or command: {command}")

            before = observe_destination(adb, folder, inventory)
            data = write(f"catalogs/{self.operation}.sqlite", b"1" * 512)
            write(f"generations/{self.operation}.complete",
                  f"pristinepage-library-v1\n{self.library}\n{self.operation}\n{GENERATION}\n8\n512\n{data}\n".encode("ascii"))
            write(f"objects/{ISOLATED_ORIGINAL[0]}", added)
            stage = child / f"merge-staging-{self.operation}"
            stage.mkdir()
            self.assertEqual(self.operation, observe_destination(adb, folder, inventory, before=before)["payload"]["operation"])
            (stage / "unclosed.temp").write_bytes(b"partial")
            with self.assertRaisesRegex(RuntimeError, "exact isolated Default Move"):
                observe_destination(adb, folder, inventory, before=before)

    def test_byte_identical_catalog_replacement_is_not_a_private_owner(self):
        before = {"node": ("22", "31", "8192", "2", "3"), "sha256": "2" * 64}
        replacement = before | {"node": ("22", "32", "8192", "2", "3")}
        self.assertEqual((8192, "2" * 64), require_owned_move_catalog(before, before, ("22:31:2", "22:31:2")))
        for anchor, stats in ((replacement, ("22:31:2", "22:32:2")), (before, ("22:31:1", "22:31:2")),
                              (before, ("22:32:2", "22:32:2"))):
            with self.subTest(stats=stats), self.assertRaisesRegex(RuntimeError, "owner"):
                require_owned_move_catalog(before, anchor, stats)

    def test_refuses_wrong_boot_physical_locator_and_private_catalog_observation(self):
        for fields in ({"boot": 25}, {"destination": self.folder.replace("Left", "Right")},
                       {"source_catalog": (4096, "a" * 64)}, {"source_catalog": (4097, "1" * 64)},
                       {"operation": self.incoming}):
            with self.subTest(fields=fields), self.assertRaises(RuntimeError):
                verify_default_populated_move(**(self.evidence() | fields))

    def test_fully_resealed_receipt_cannot_use_an_existing_ancestor_id_as_the_source(self):
        evidence = self.evidence()
        predecessor = evidence["predecessor_marker"].replace(f"{self.predecessor}\n-\n", f"{self.predecessor}\n{self.incoming}\n")
        body = "".join(evidence["intent"].splitlines(keepends=True)[:-1]).replace(evidence["predecessor_marker"], predecessor)
        intent = self.sealed(body)
        complete = f"pristinepage-default-populated-move-complete-v1\n{self.operation}\n{self.digest(intent)}\n"
        ack = f"pristinepage-default-populated-move-adopted-v1\n{self.digest(complete)}\n2\n"
        with self.assertRaisesRegex(RuntimeError, "receipt"):
            verify_default_populated_move(**(evidence | dict(predecessor_marker=predecessor, intent=intent,
                                                           completion=complete, acknowledgment=ack)))

    def test_refuses_completion_without_exact_ack_or_pointer_and_retains_the_predecessor_requirement(self):
        evidence = self.evidence()
        for fields in ({"acknowledgment": ""}, {"acknowledgment": evidence["acknowledgment"][:-2] + "3\n"},
                       {"after_pointer": evidence["before_pointer"]}, {"completion": evidence["completion"] + "\n"},
                       {"predecessor_marker": evidence["predecessor_marker"].replace("8192", "4096")},
                       {"child_marker": evidence["child_marker"].replace("16384", "32768")}):
            with self.subTest(fields=list(fields)), self.assertRaises(RuntimeError):
                verify_default_populated_move(**(evidence | fields))

    def test_reopened_catalog_cannot_drop_a_predecessor_recipe_or_rebind_the_default_original(self):
        with TemporaryDirectory(prefix="pristinepage-populated-move-oracle-") as scratch:
            root = Path(scratch)
            source, retained, child = (root / name for name in ("source.sqlite", "prior.sqlite", "child.sqlite"))
            first = ("Synthetic folder test", self.predecessor, self.incoming, "Synthetic.png", "2" * 64, 70106)
            second = ("Synthetic Settings backup", self.default, self.operation, "Default.png", "3" * 64, 81)
            self.write_catalog(source, [second])
            self.write_catalog(retained, [first])
            originals = {"2" * 64: 70106, "3" * 64: 81}
            self.write_catalog(child, [first, second])
            verify_default_move_scan_history(source, retained, child, originals)
            self.write_catalog(child, [first, (*second[:4], "4" * 64, 81)])
            with self.assertRaisesRegex(RuntimeError, "reopened"):
                verify_default_move_scan_history(source, retained, child, originals)
            self.write_catalog(child, [first, second], drop_predecessor_recipe=True)
            with self.assertRaisesRegex(RuntimeError, "reopened"):
                verify_default_move_scan_history(source, retained, child, originals)
            self.write_catalog(child, [first, second], rebind_predecessor_recipe=True)
            with self.assertRaisesRegex(RuntimeError, "reopened"):
                verify_default_move_scan_history(source, retained, child, originals)
            self.write_catalog(child, [first, second])
            with closing(sqlite3.connect(child)) as db, db:
                db.execute("INSERT INTO RecipeRevision VALUES (?,?,3,2,?,?)", (first[2], second[2], b"extra", "e" * 64))
            with self.assertRaisesRegex(RuntimeError, "reopened"):
                verify_default_move_scan_history(source, retained, child, originals)
        self.assertFalse(root.exists())

    def test_isolated_recovery_preserves_the_predecessor_and_exact_synthetic_original(self):
        from default_populated_move_readback import verify_isolated_default_move_history

        with TemporaryDirectory(prefix="pristinepage-isolated-move-oracle-") as scratch:
            root = Path(scratch)
            retained, child = (root / name for name in ("prior.sqlite", "child.sqlite"))
            predecessor = ("Synthetic folder test", self.predecessor, self.incoming, "Synthetic.png", "2" * 64, 70106)
            added = ("Saved in Default before Move", self.default, self.operation, "Default.png",
                     "ebd602840377a3b3cf763cb6828fee67861ff77c444e8fe5894457ef6d99a24d", 81)
            self.write_catalog(retained, [predecessor])
            self.write_catalog(child, [predecessor, added])
            conversion = "android-imagedecoder-v2/api28/0123456789abcdef/srgb-straight-white-exif-v1"
            pixels = bytes.fromhex("ff000000ff000000ff3c3c3c787878ffffff")
            binding = conversion.encode("ascii")
            pixel = sha256(b"pristinepage-source-pixels-v1\0" + len(binding).to_bytes(4, "big") + binding +
                           bytes.fromhex("00000003000000020000000000000012") + pixels).hexdigest()
            recipe = ('{"appearance":{"kind":"none_v1"},"binary":null,"denoise":null,"detail":null,"geometry":'
                      '{"kind":"none_v1","outputQuarterTurns":0,"schemaVersion":1,"source":'
                      f'{{"orientationColorConversionVersion":"{conversion}","sourcePixelHash":"{pixel}",'
                      '"sourceSize":{"height":2,"width":3}}},"schemaVersion":1}').encode("ascii")

            def bind_recipe(db, encoded):
                recipe_hash = sha256(b"pristinepage-recipe-json-v1\0" + len(encoded).to_bytes(4, "big") + encoded).hexdigest()
                db.execute("UPDATE RecipeRevision SET canonicalRecipe=?,recipeSha256=? WHERE pageId=?", (encoded, recipe_hash, added[2]))

            with closing(sqlite3.connect(child)) as db, db:
                db.execute("DELETE FROM RecipeRevision WHERE pageId=? AND recipeRevision=2", (added[2],))
                db.execute("UPDATE Page SET currentRecipeRevision=1 WHERE pageId=?", (added[2],))
                db.execute("UPDATE Source SET pixelSha256=?,width=3,height=2,conversionFingerprint=? WHERE sourceId=?",
                           (pixel, conversion, added[2]))
                bind_recipe(db, recipe)
            objects = {"2" * 64: 70106, added[4]: 81}
            verify_isolated_default_move_history(retained, child, objects, conversion)
            with closing(sqlite3.connect(child)) as db, db:
                bind_recipe(db, recipe.replace(b'"outputQuarterTurns":0', b'"outputQuarterTurns":1'))
            with self.assertRaisesRegex(RuntimeError, "isolated Default Move history"):
                verify_isolated_default_move_history(retained, child, objects, conversion)
            with closing(sqlite3.connect(child)) as db, db:
                bind_recipe(db, recipe)
            with self.assertRaisesRegex(RuntimeError, "isolated Default Move history"):
                verify_isolated_default_move_history(retained, child, {"2" * 64: 70106, added[4]: 80}, conversion)
            with self.assertRaisesRegex(RuntimeError, "isolated Default Move history"):
                verify_isolated_default_move_history(retained, child, objects, conversion.replace("0123", "4321"))
            with closing(sqlite3.connect(child)) as db, db:
                db.execute("UPDATE RecipeRevision SET canonicalRecipe=? WHERE pageId=? AND recipeRevision=2",
                           (b"changed predecessor", predecessor[2]))
            with self.assertRaisesRegex(RuntimeError, "isolated Default Move history"):
                verify_isolated_default_move_history(retained, child, objects, conversion)
        self.assertFalse(root.exists())

    @staticmethod
    def write_catalog(path, scans, *, drop_predecessor_recipe=False, rebind_predecessor_recipe=False):
        with closing(sqlite3.connect(path)) as db, db:
            db.executescript("""
                PRAGMA user_version=8;
                CREATE TABLE IF NOT EXISTS Document(documentId TEXT, title TEXT);
                CREATE TABLE IF NOT EXISTS Page(pageId TEXT, documentId TEXT, sourceId TEXT, ordinal INT, currentRecipeRevision INT);
                CREATE TABLE IF NOT EXISTS LibraryScanName(pageId TEXT, filename TEXT);
                CREATE TABLE IF NOT EXISTS Source(sourceId TEXT, sourceBlobId TEXT, pixelSha256 TEXT, width INT, height INT, conversionFingerprint TEXT);
                CREATE TABLE IF NOT EXISTS SourceBlob(sourceBlobId TEXT, byteSha256 TEXT, byteCount INT);
                CREATE TABLE IF NOT EXISTS RecipeRevision(pageId TEXT, sourceId TEXT, recipeRevision INT, parentRevision INT,
                    canonicalRecipe BLOB, recipeSha256 TEXT);
                DELETE FROM Document; DELETE FROM Page; DELETE FROM LibraryScanName;
                DELETE FROM Source; DELETE FROM SourceBlob; DELETE FROM RecipeRevision;
            """)
            for title, album, page, name, digest, extent in scans:
                db.execute("INSERT INTO Document VALUES (?,?)", (album, title))
                db.execute("INSERT INTO Page VALUES (?,?,?,0,2)", (page, album, page))
                db.execute("INSERT INTO LibraryScanName VALUES (?,?)", (page, name))
                db.execute("INSERT INTO Source(sourceId,sourceBlobId) VALUES (?,?)", (page, page))
                db.execute("INSERT INTO SourceBlob VALUES (?,?,?)", (page, digest, extent))
                producing_source = scans[1][2] if rebind_predecessor_recipe and title == "Synthetic folder test" else page
                db.execute("INSERT INTO RecipeRevision VALUES (?,?,2,1,?,?)", (page, producing_source, b"turn once", "c" * 64))
                if not (drop_predecessor_recipe and title == "Synthetic folder test"):
                    db.execute("INSERT INTO RecipeRevision VALUES (?,?,1,NULL,?,?)", (page, page, b"zero turns", "d" * 64))
