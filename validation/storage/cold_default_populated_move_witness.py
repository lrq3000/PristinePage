"""Read the process-death checkpoint of one exact Default-to-populated Files Move."""

import re
from uuid import uuid4

from cold_default_empty_move_witness import DIRECTORY, HEX, TEST, verify_publication_spends
from default_populated_move_readback import (
    ISOLATED_ORIGINAL, checks as c, observe_default_move_attempt, sealed_fields, verify_cold_default_populated_move,
    read_synthetic_move_history, verify_isolated_default_move_history,
)
from files_launch_observation import observe_dispatch
from run_isolated_default_move_recovery_ldplayer import GENERATION, observe_destination
from run_isolated_selected_import_recovery_ldplayer import package_starts
from run_ordinary_default_move_ldplayer import catalog_originals, copy_closed_private_catalog, default_move_source_identity
from run_retained_default_move_ldplayer import require_next_instrumentation_start
from run_selected_recipe_death_ldplayer import await_writer_exit_with_evidence, grant_fingerprint, require_guest_documents

WRITER = f"{TEST}#endsProcessBeforeAdoptingTheCompletedPopulatedDefaultMove"
READER = f"{TEST}#coldProcessReadsTheCompletedPopulatedDefaultMove"
PREFIX = "coldPopulatedMove"
FIELDS = (
    "Challenge", "Pid", "Boot", "Operation", "Issuing", "Library", "Tree", "Root", "Predecessor",
    "DestinationLibrary", "CatalogIdentity", "Original", "OriginalNode", "Descriptors", "Completion",
    "PendingPointer", "PredecessorPublication", "ChildPublication", "Grants",
)


def read_writer_checkpoint(output, boot, challenge, predecessor):
    error = "The populated Move writer did not reach its exact interrupted boundary"
    status = c.read_deliberate_process_death(output, WRITER, "78", error)
    c.need(set(status) == {PREFIX + field for field in (*FIELDS, "Proof")}, error)
    proof = {field: status[PREFIX + field] for field in FIELDS}
    proof["Proof"] = status[PREFIX + "Proof"]
    catalog = proof["CatalogIdentity"].split("/")
    c.need(type(boot) is int and 0 < boot < 2**31 and proof["Boot"] == str(boot) and
           proof["Challenge"] == challenge and proof["Predecessor"] == predecessor and
           proof["Operation"] != predecessor and proof["Library"] != proof["DestinationLibrary"] and
           len(catalog) == 3 and all(re.fullmatch(c.UUID_TEXT, value) for value in (
               challenge, predecessor, proof["Operation"], proof["Library"], proof["DestinationLibrary"], proof["Original"], *catalog)) and
           re.fullmatch(r"[1-9][0-9]{0,8}", proof["Pid"]) and re.fullmatch(DIRECTORY, proof["Root"]) and
           re.fullmatch(r"[0-9]{1,19}:[1-9][0-9]{0,18}", proof["OriginalNode"]) and
           all(re.fullmatch(HEX, proof[key]) for key in ("Issuing", "Descriptors", "Completion", "PendingPointer",
                                                       "PredecessorPublication", "ChildPublication", "Grants", "Proof")), error)
    c.need(re.fullmatch(r"content://com\.android\.externalstorage\.documents/tree/[!-~]{1,4000}", proof["Tree"]) and
           c.sha256(writer_record(proof)).hexdigest() == proof["Proof"], error)
    return proof


def writer_record(proof):
    """Reconstruct the single file emitted before the scoped PID was stopped."""
    return "".join(f"{key}={proof[key]}\n" for key in FIELDS).encode("ascii")


def observe_populated_move(adb, private, folder, inventory, predecessor, proof, *, before=None, reader_pid=None):
    """Join the writer checkpoint to physical and private custody before and after its one permitted reader."""
    error = "The exact interrupted Default-to-populated Move evidence changed"
    c.need((before is None) == (reader_pid is None), error)
    c.independent_fixture_children(folder)
    operation, boot = proof["Operation"], int(proof["Boot"])
    scope = f"files/library-default-cold-populated-{folder}"
    files = f"{scope}/files"
    settings = f"{files}/library-settings"
    phase_before = before is None
    guest = lambda *args: adb("shell", *args)

    def leaf(path, bound):
        return c.read_stable_move_leaf(private, path, bound)[0]

    c.need(leaf(f"{scope}/cold-move-issuing.txt", 4096).encode("ascii") == writer_record(proof), error)
    current, active_identity = c.read_stable_move_leaf(private, f"{settings}/active-library", 320)
    origin = leaf(f"{settings}/default-origin", 320)
    c.need(c.default_settings_pointer_id(origin, 1) == proof["Library"] and
           c.sha256(origin.encode("ascii")).hexdigest() == proof["Issuing"], error)
    required = {"active-library", "default-origin", "folder-grants", "folder-verifications"}
    names = set(private("ls", "-A", "-1", settings).splitlines())
    pending = names - required
    c.need(required <= names and len(pending) == 1 and
           re.fullmatch(r"\.active-library-[0-9]{1,20}\.pending", next(iter(pending))), error)
    pending_name = next(iter(pending))
    pending, pending_identity = c.read_stable_move_leaf(private, f"{settings}/{pending_name}", 320)
    c.need(pending_identity["node"][:2] != active_identity["node"][:2], error)
    c.need(c.sha256(pending.encode("ascii")).hexdigest() == proof["PendingPointer"], error)
    grant = leaf(f"{settings}/folder-grants/{operation}", 4352)
    tree = sealed_fields(grant, 5, 4352)[3]
    marker = leaf(f"{settings}/folder-verifications/{operation}-{operation}", 256)
    descriptors = leaf(f"{scope}/cold-move-descriptors.txt", 1024)
    c.need(tree == proof["Tree"] and c.sha256(descriptors.encode("ascii")).hexdigest() == proof["Descriptors"], error)

    external = observe_destination(adb, folder, inventory, before=predecessor)
    payload = external["payload"]
    root = payload["catalog"].rsplit("/", 2)[0]
    mount, device, inode = proof["Root"].split(":")
    c.need(payload["operation"] == operation and
           external["directories"][root] == f"directory:{device}:{inode}" and
           c.read_stable_move_leaf(guest, f"{root}/generations/{operation}.complete", 256)[0] == marker and
           c.parse_move_fixture_marker(marker)[1] == proof["DestinationLibrary"], error)
    for generation, key in ((proof["Predecessor"], "PredecessorPublication"), (operation, "ChildPublication")):
        records = (external["proofs"][name] for name in (f"generations/{generation}.complete", f"catalogs/{generation}.sqlite"))
        fields = "".join(":".join((*entry["node"][:2], entry["sha256"])) + "\n" for entry in records)
        c.need(c.sha256(fields.encode("ascii")).hexdigest() == proof[key], error)
    added = {name: (int(entry["node"][2]), entry["sha256"]) for name, entry in external["proofs"].items() if name not in inventory}
    candidate = (payload["extent"], payload["sha256"])
    private_proof = observe_default_move_attempt(private, operation, added, candidate, files=files, acknowledged=not phase_before)
    attempt = f"{files}/library-default-populated-move-v1/{operation}"
    spends = {name: leaf(f"{attempt}/{c.sha256(name.encode('ascii')).hexdigest()}.spent", 512) for name in added}
    verify_publication_spends(descriptors, tree, proof["Root"], added, spends, staging=f"merge-staging-{operation}")
    stage = descriptors.splitlines()[1].split(":", 1)[1]
    c.need(external["directories"][f"{root}/merge-staging-{operation}"] == f"directory:{stage}", error)
    for row in descriptors.splitlines()[2:]:
        name, directory, node = row.split("\t")
        namespace = name.split("/", 1)[0]
        c.need(external["directories"][f"{root}/{namespace}"] == f"directory:{directory.split(':', 1)[1]}" and
               ":".join(external["proofs"][name]["node"][:2]) == node, error)

    source_key = default_move_source_identity(private, f"{scope}/")
    binding = f"pristinepage-selected-root-v1\n{tree}\nObservation(mount={mount}, identity=Identity(device={device}, inode={inode}))"
    destination_key = c.sha256(binding.encode("ascii")).hexdigest()
    intent_fields = private_proof["intent"].splitlines()
    c.need(intent_fields[4:9] == grant.splitlines() and intent_fields[10:12] == [destination_key, source_key["sourceKey"]] and
           c.sha256(private_proof["completion"].encode("ascii")).hexdigest() == proof["Completion"], error)
    _, original = c.read_stable_move_leaf(private, f"{files}/store/sources/{proof['Original']}/original.bin", ISOLATED_ORIGINAL[1], text=False)
    c.need(":".join(original["node"][:2]) == proof["OriginalNode"] and
           (original["sha256"], int(original["node"][2])) == ISOLATED_ORIGINAL, error)
    ack = private_proof.pop("acknowledgment", None)
    if ack is not None:
        private_proof["fingerprints"].pop("move-default-populated.ack")
    verify_cold_default_populated_move(pending_pointer=pending, current_pointer=current, acknowledgment=ack,
        reader_boot=boot if reader_pid is not None else None, before_pointer=origin, destination=root, tree=tree,
        boot=boot, operation=operation, predecessor_marker=external["marker"], child_marker=marker,
        **{key: private_proof[key] for key in ("source_catalog", "intent", "completion")})
    grants = c.read_app_persisted_grants(adb, with_created=True)
    c.need(grant_fingerprint(tuple(row[:4] for row in grants)) == proof["Grants"] and
           private("ls", "-A", "-1", f"{settings}/folder-grants").splitlines() == [operation] and
           private("ls", "-A", "-1", f"{settings}/folder-verifications").splitlines() == [f"{operation}-{operation}"], error)
    frozen = dict(external=external, privateProof=private_proof, original=original, source=source_key, origin=origin,
                  pendingName=pending_name, pendingIdentity=pending_identity,
                  grants=grants)
    if before is not None:
        c.need(int(proof["Pid"]) != reader_pid and before["frozen"] == frozen and
               active_identity["node"][:2] != before["activeIdentity"]["node"][:2] and
               leaf(f"{scope}/cold-move-reader-started.txt", 150) == f"{boot}\n{reader_pid}\n{operation}\n{proof['Proof']}\n" and
               leaf(f"{scope}/cold-move-readback.txt", 150) ==
               f"{boot}\n{reader_pid}\n{operation}\n{c.sha256(current.encode('ascii')).hexdigest()}\n", error)
    return dict(frozen=frozen, activeIdentity=active_identity, operation=operation, ack=ack, candidate=candidate)


def run_witness(run, adb, private, target, current, boot, phases, event_anchor, preserve, fixture_scratch):
    """Run one cold Move with separate durable writer/reader spends after the caller pins its guest and APKs."""
    def dispatch(phase, case, timeout, *args, picker=False):
        current()
        c.require_selected_cold_process(adb, None)
        starts = package_starts(adb, event_anchor)
        c.need(len(starts) == (0 if picker else 1), "Unexpected scoped process start before the cold Move phase")
        phases.start(phase, str(boot))

        def launch():
            return adb("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", case,
                       *args, c.RUNNER, timeout=timeout, allowed=(0, 1))

        output = observe_dispatch(target[0], target[2], run, adb, launch) if picker else launch()
        run.path(f"{phase}-instrumentation.txt").write_text(output, encoding="utf8")
        current()
        try:
            pid = require_next_instrumentation_start(starts, package_starts(adb, event_anchor))
        except Exception:
            c.require_selected_cold_process(adb, None)
            phases.end(phase)
            raise
        await_writer_exit_with_evidence(run, adb, str(pid), current, f"{phase}-process-refusal.json")
        phases.end(phase)
        return output, pid

    current()
    folder = f"PristinePage-tree-{uuid4().hex[:12]}"
    left, _ = c.independent_fixture_children(folder)
    destination = f"/sdcard/Documents/{folder}"
    directories = require_guest_documents(adb)
    document_names = set(adb("shell", "ls", "-A", "-1", "/sdcard/Documents").splitlines())
    grants_before = c.read_app_persisted_grants(adb, with_created=True)
    # Keep SQLite CLI creation under the invocation's short, owned root on Windows.
    fixture = fixture_scratch / "predecessor"
    inventory = c.make_fixture(fixture, with_scan=True, library=str(uuid4()))
    phases.start("stage-cold-populated-move", str(boot))
    adb("shell", "mkdir", destination)
    c.stage_synthetic_files(adb, fixture, f"{destination}/{left}", inventory)
    predecessor = observe_destination(adb, folder, inventory)
    phases.end("stage-cold-populated-move")

    current()
    c.require_selected_cold_process(adb, None)
    c.need(require_guest_documents(adb) == directories and c.read_app_persisted_grants(adb, with_created=True) == grants_before,
           "The isolated populated Move baseline changed before the writer")
    preserve(grants_before)
    challenge = str(uuid4())
    run.save(run.path("cold-populated-move-before-writer.json"), dict(folder=folder, boot=boot, challenge=challenge,
             inventory=inventory, predecessor=predecessor, grants=grants_before), durable=True)
    output, writer_pid = dispatch("write-cold-populated-move", WRITER, 240, "-e", "libraryFixtureFolder", folder,
        "-e", "libraryColdPopulatedMoveBoot", str(boot), "-e", "libraryPopulatedMoveChallenge", challenge,
        "-e", "libraryDestinationPredecessor", GENERATION, "-e", "libraryDestinationPredecessorMarkerSha256",
        inventory[f"generations/{GENERATION}.complete"], picker=True)
    proof = read_writer_checkpoint(output, boot, challenge, GENERATION)
    c.need(int(proof["Pid"]) == writer_pid, "The durable checkpoint did not come from the identified instrumentation process")
    before = observe_populated_move(adb, private, folder, inventory, predecessor, proof)
    grants = before["frozen"]["grants"]
    added = set(grants) - set(grants_before)
    c.need(set(grants_before) < set(grants) and len(added) == 1 and
           next(iter(added))[:4] == (proof["Tree"], True, "com.android.externalstorage", 3), "The exact retained grants changed")
    preserve(grants)
    source = run.path("cold-populated-source.sqlite")
    child = run.path("cold-populated-child.sqlite")
    operation = proof["Operation"]
    copy_closed_private_catalog(target,
        f"files/library-default-cold-populated-{folder}/files/library-default-populated-move-v1/{operation}/source.sqlite",
        source, before["frozen"]["privateProof"]["source_catalog"])
    adb("pull", before["frozen"]["external"]["payload"]["catalog"], child, timeout=25)
    error = "The cold populated Move did not preserve exact page and recipe history"
    c.need((child.stat().st_size, c.sha(child)) == before["candidate"], error)
    fingerprint = adb("shell", "getprop", "ro.build.fingerprint").strip()
    c.need(re.fullmatch(r"[A-Za-z0-9_./:-]{12,256}", fingerprint), "The exact Android conversion fingerprint is unavailable")
    conversion = f"android-imagedecoder-v2/api28/{c.sha256(fingerprint.encode('ascii')).hexdigest()[:16]}/srgb-straight-white-exif-v1"
    prior_catalog = fixture / "catalogs" / f"{GENERATION}.sqlite"
    verify_isolated_default_move_history(prior_catalog, child, catalog_originals(before["frozen"]["external"]["proofs"]), conversion)
    original_rows, original_objects = read_synthetic_move_history(source, (1,), error)
    child_rows, _ = read_synthetic_move_history(child, (1, 2), error)
    row, = original_rows
    c.need("/".join((row[1], row[2], row[12])) == proof["CatalogIdentity"] and
           child_rows[0] == row and original_objects == dict((ISOLATED_ORIGINAL,)), error)
    run.save(run.path("cold-populated-move-before-reader.json"), dict(folder=folder, proof=proof, evidence=before), durable=True)
    current()
    c.need(require_guest_documents(adb) == directories and
           set(adb("shell", "ls", "-A", "-1", "/sdcard/Documents").splitlines()) == document_names | {folder} and
           observe_populated_move(adb, private, folder, inventory, predecessor, proof) == before, error)
    await_writer_exit_with_evidence(run, adb, proof["Pid"], current, "cold-populated-writer-final-process-refusal.json")
    output, pid = dispatch("read-cold-populated-move", READER, 180, "-e", "libraryFixtureFolder", folder,
        "-e", "libraryColdPopulatedMoveBoot", str(boot), "-e", "libraryPopulatedMoveChallenge", challenge,
        "-e", "libraryPopulatedMoveWriterProof", proof["Proof"])
    c.need(c.read_results(output, (READER,)) == ([READER], []), "The exact cold populated Move reader did not pass")
    current()
    after = observe_populated_move(adb, private, folder, inventory, predecessor, proof, before=before, reader_pid=pid)
    c.need(require_guest_documents(adb) == directories and
           set(adb("shell", "ls", "-A", "-1", "/sdcard/Documents").splitlines()) == document_names | {folder}, error)
    preserve(grants)
    return dict(folder=folder, boot=boot, writerPid=int(proof["Pid"]), readerPid=pid, evidence=after)
