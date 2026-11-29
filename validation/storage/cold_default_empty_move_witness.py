"""Observe one nonempty Default-to-empty Move across actual process loss without replay."""
from hashlib import sha256
import json
import os
import re
import shutil
import subprocess
from uuid import uuid4

from default_empty_move_readback import note_empty_directory
from default_populated_move_readback import (
    ISOLATED_ORIGINAL, checks as c, empty_default_move_evidence, read_synthetic_move_history, sealed_fields,
    verify_initial_default_cold_empty_move,
)
from run_ordinary_default_move_ldplayer import default_move_source_identity
from run_selected_recipe_death_ldplayer import await_writer_exit_with_evidence, require_guest_documents


TEST = "app.pristinepage.LibraryFolderFilesJourneyTest"
WRITER = f"{TEST}#endsProcessBeforeAdoptingTheCompletedEmptyDefaultMove"
READER = f"{TEST}#coldProcessReadsTheCompletedEmptyDefaultMove"
HEX = r"[a-f0-9]{64}"
DIRECTORY = r"[1-9][0-9]{0,18}:[0-9]{1,19}:[1-9][0-9]{0,18}"


def read_writer_checkpoint(output, boot, challenge):
    error = "The Empty Move writer did not prove its exact interrupted boundary"
    fields = c.read_deliberate_process_death(output, WRITER, "77", error)
    keys = ("Challenge", "Pid", "Boot", "Operation", "Issuing", "Library", "Root", "Descriptors", "CatalogIdentity", "Original")
    c.need(set(fields) == {"coldEmptyMove" + key for key in keys}, error)
    proof = {key: fields["coldEmptyMove" + key] for key in keys}
    catalog = proof["CatalogIdentity"].split("/")
    c.need(re.fullmatch(c.UUID_TEXT, challenge) and proof["Challenge"] == challenge and proof["Boot"] == str(boot) and
           re.fullmatch(r"[1-9][0-9]{0,8}", proof["Pid"]) and re.fullmatch(HEX, proof["Issuing"]) and
           re.fullmatch(DIRECTORY, proof["Root"]) and re.fullmatch(HEX, proof["Descriptors"]) and len(catalog) == 3 and
           all(re.fullmatch(c.UUID_TEXT, value) for value in (*catalog, proof["Operation"], proof["Library"], proof["Original"])), error)
    return proof


def verify_publication_spends(descriptors, tree, root, payloads, spends, *, staging="staging"):
    error = "The Move descriptor proof does not bind the exact publication"
    rows = descriptors.splitlines()
    c.need(descriptors == "\n".join(rows) + "\n" and len(rows) == 5 and rows[0] == root and
           payloads.keys() == spends.keys() and len(payloads) == 3 and
           (staging == "staging" or re.fullmatch("merge-staging-" + c.UUID_TEXT, staging)), error)

    def directory(node):
        c.need(re.fullmatch(DIRECTORY, node), error)
        return node.split(":")

    mount, device, inode = directory(root)
    stage_mount, stage_device, stage_inode = directory(rows[1])
    c.need((stage_mount, stage_device) == (mount, device) and stage_inode != inode, error)
    root_id = c.unquote(tree.rsplit("/", 1)[1])
    root_record = f"{root_id}\t({device}, {inode})\n"
    seen_names, seen_nodes = set(), {inode, stage_inode}
    for row in rows[2:]:
        fields = row.split("\t")
        c.need(len(fields) == 3, error)
        name, parent, node = fields
        parent_mount, parent_dev, parent_inode = directory(parent)
        final = node.split(":")
        c.need(name in payloads and name not in seen_names and (parent_mount, parent_dev) == (mount, device) and
               re.fullmatch(r"[0-9]+:[1-9][0-9]*", node) and final[0] == device and
               parent_inode != final[1] and not (seen_nodes & {parent_inode, final[1]}), error)
        seen_names.add(name)
        seen_nodes.update((parent_inode, final[1]))
        namespace = name.split("/")[0]
        record = root_record * 2 + f"{root_id}/{staging}\t({device}, {stage_inode})\n{root_id}/{namespace}\t({device}, {parent_inode})"
        c.verify_library_move_spend(spends[name], sha256(name.encode("ascii")).hexdigest(), *payloads[name],
                                    final_node=final, parent_hash=sha256(record.encode("ascii")).hexdigest())


def observe_move(run, adb, private, folder, empty, proof, *, phase, catalog, collect_catalog=False):
    error = "The exact private and external Empty Move evidence changed"
    operation = proof["Operation"]
    scope = f"files/library-default-cold-empty-{folder}/"
    settings = f"{scope}files/library-settings"
    namespace = f"{scope}files/library-empty-move-v1"
    attempt = f"{namespace}/{operation}"
    root, directories = empty
    stored = {}
    guest = lambda *args: adb("shell", *args)

    def leaf(path, extent, *, text=True):
        value, node = c.read_stable_move_leaf(private, path, extent, text=text)
        stored[path] = (extent, node)
        return value

    active, active_node = c.read_stable_move_leaf(private, f"{settings}/active-library", 320)
    origin = leaf(f"{settings}/default-origin", 320)
    c.need(c.default_settings_pointer_id(origin, 1) == proof["Library"] and
           sha256(origin.encode("ascii")).hexdigest() == proof["Issuing"], error)
    known = {"active-library", "default-origin", "folder-grants", "folder-verifications"}
    settings_names = set(private("ls", "-A", "-1", settings).splitlines())
    pending = settings_names - known
    c.need(known <= settings_names and len(pending) == 1 and all(
        re.fullmatch(r"\.active-library-[0-9]{1,20}\.pending", name) for name in pending), error)
    pending_path = f"{settings}/{next(iter(pending))}"
    stage = leaf(pending_path, 320)
    c.need(stored[pending_path][1]["node"][:2] != active_node["node"][:2], error)
    grant = leaf(f"{settings}/folder-grants/{operation}", 4352)
    tree = sealed_fields(grant, 5, 4352)[3]
    c.require_bound_recipe_grant_destination(tree, root)
    marker = leaf(f"{settings}/folder-verifications/{operation}-{operation}", 256)
    fields = c.parse_move_fixture_marker(marker)
    extent, digest = int(fields[4]), fields[5]
    original_hash, original_bytes = ISOLATED_ORIGINAL
    objects = {f"catalogs/{operation}.sqlite": (extent, digest), f"objects/{original_hash}": (original_bytes, original_hash),
               f"generations/{operation}.complete": (len(marker.encode("ascii")), sha256(marker.encode("ascii")).hexdigest())}

    def external():
        c.need(all(guest("stat", "-c", "%F:%d:%i", name).strip() == node for name, node in directories.items()) and
               guest("ls", "-A", "-1", root.rsplit("/", 1)[0]).splitlines() == [root.rsplit("/", 1)[1]] and
               guest("ls", "-A", "-1", f"{root}/staging").splitlines() == [], error)
        c.verify_unchanged_settings_destination(adb, root, {name: digest for name, (_, digest) in objects.items()}, extra_names={"staging"})
        return {name: c.read_stable_move_leaf(guest, f"{root}/{name}", bound, text=False)[1] for name, (bound, _) in objects.items()}

    published = external()
    c.need(all((int(published[key]["node"][2]), published[key]["sha256"]) == value for key, value in objects.items()), error)
    intent = leaf(f"{attempt}/move-empty.intent", 10 * 1024)
    complete = leaf(f"{attempt}/move-empty.complete", 512)
    ack_path = f"{attempt}/move-empty.ack"
    ack, ack_node = c.read_stable_move_leaf(private, ack_path, 512) if phase == "adopted" else (None, None)
    descriptors = leaf(f"{scope}cold-move-descriptors.txt", 1024)
    c.need(sha256(descriptors.encode("ascii")).hexdigest() == proof["Descriptors"], error)
    spends, spend_names = {}, set()
    for name in objects:
        key = sha256(name.encode("ascii")).hexdigest()
        spend = f"{key}.spent"
        spends[name] = leaf(f"{attempt}/{spend}", 512)
        spend_names.add(spend)
    verify_publication_spends(descriptors, tree, proof["Root"], objects, spends)
    leaf(f"{attempt}/catalog.sqlite", extent, text=False)
    closed = stored[f"{attempt}/catalog.sqlite"][1]
    c.need((int(closed["node"][2]), closed["sha256"]) == (extent, digest), error)
    original = f"{scope}files/store/sources/{proof['Original']}/original.bin"
    leaf(original, original_bytes, text=False)
    data = stored[original][1]
    c.need((int(data["node"][2]), data["sha256"]) == (original_bytes, original_hash), error)
    physical = default_move_source_identity(private, scope)
    scratch_roots = tuple(f"{scope}files/{leaf}" for leaf in ("scratch", "library-working-scratch"))
    c.need(all(not private("ls", "-A", "-1", directory).splitlines() for directory in scratch_roots),
           "The stopped Empty Move left unverified scratch")
    evidence = dict(destination=root, tree=tree, operation=operation, marker=marker, grant=grant, source_key=physical["sourceKey"],
                    intent=intent, complete=complete, catalog=(extent, digest), destination_descriptor=proof["Root"])
    expected, _ = empty_default_move_evidence(proof["Library"], 1, boot=int(proof["Boot"]), **evidence)
    c.need(stage == expected and (phase != "pending" or active == origin), error)
    if collect_catalog:
        c.need(not catalog.exists(), "The new closed catalog evidence path is already occupied")
        adb("pull", f"{root}/catalogs/{operation}.sqlite", catalog, timeout=25)
    c.need(catalog.is_file(), "The exact retained closed catalog is unavailable")
    rows, originals = read_synthetic_move_history(catalog, (1,), error)
    row, = rows
    database = str(catalog.resolve(strict=True))
    vfs = []
    if os.name == "nt":
        vfs = ["-vfs", "win32-longpath"]
        database = "\\\\?\\UNC\\" + database[2:] if database.startswith("\\\\") else "\\\\?\\" + database
    reader = shutil.which("sqlite3")
    c.need(reader is not None, "The independent SQLite reader is unavailable")
    result = subprocess.run([reader, "-batch", "-bail", "-readonly", *vfs, database, "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                            check=True, capture_output=True, text=True, timeout=15)
    recipe = json.loads(row[10])
    c.need(catalog.stat().st_size == extent and c.sha(catalog) == digest and row[0] == "Synthetic cold Default Move" and
           "/".join(str(row[i]) for i in (1, 2, 12)) == proof["CatalogIdentity"] and originals == dict((ISOLATED_ORIGINAL,)) and
           recipe["geometry"]["kind"] == recipe["appearance"]["kind"] == "none_v1" and recipe["geometry"]["outputQuarterTurns"] == 0 and
           result.stdout.splitlines() == ["ok"] and not result.stderr, error)
    expected_names = {"catalog.sqlite", "move-empty.intent", "move-empty.complete", *spend_names}
    if ack is not None:
        expected_names.add("move-empty.ack")
    c.need(private("ls", "-A", "-1", namespace).splitlines() == [operation] and
           set(private("ls", "-A", "-1", attempt).splitlines()) == expected_names and
           set(private("ls", "-A", "-1", settings).splitlines()) == settings_names and
           private("ls", "-A", "-1", f"{settings}/folder-grants").splitlines() == [operation] and
           private("ls", "-A", "-1", f"{settings}/folder-verifications").splitlines() == [f"{operation}-{operation}"] and
           all(not private("ls", "-A", "-1", directory).splitlines() for directory in scratch_roots) and
           all(c.read_stable_move_leaf(private, path, limit, text=False)[1] == node for path, (limit, node) in stored.items()) and
           (ack_node is None or c.read_stable_move_leaf(private, ack_path, 512) == (ack, ack_node)) and
           external() == published and default_move_source_identity(private, scope) == physical, error)
    return dict(evidence=evidence, origin=origin, pending=stage, active=active, activeNode=active_node,
                ack=ack, ackNode=ack_node, stable=stored, publication=published, physical=physical)


def recover(run, adb, private, current, boot, folder, empty, proof, before, grants, catalog, instrument):
    current()
    grants = tuple(map(tuple, grants))
    expected = observe_move(run, adb, private, folder, empty, proof, phase="pending", catalog=catalog)
    c.need(json.dumps(expected, sort_keys=True) == json.dumps(before, sort_keys=True),
           "The issuing Empty Move changed before the reader was admitted")
    c.need(c.read_app_persisted_grants(adb, with_created=True) == grants, "The cold Move's exact grant changed")
    scope = f"files/library-default-cold-empty-{folder}"
    c.need("cold-move-readback.txt" not in private("ls", "-A", "-1", scope).splitlines(),
           "The exact cold reader witness path is already occupied")
    writer = proof["Pid"]
    same = boot == int(proof["Boot"])
    if same:
        await_writer_exit_with_evidence(run, adb, writer, current, "cold-empty-move-writer-process-refusal.json")
    pid = instrument("cold-empty-move-read", READER, "-e", "libraryFixtureFolder", folder, "-e", "libraryColdEmptyMoveBoot", str(boot),
                     "-e", "libraryEmptyMoveIssuingBoot", proof["Boot"], "-e", "libraryEmptyMoveWriterPid", writer,
                     "-e", "libraryEmptyMoveOperation", proof["Operation"], "-e", "libraryExpectedDefaultId", proof["Library"],
                     "-e", "libraryEmptyMoveIssuingPointer", proof["Issuing"])
    current()
    phase = "adopted" if same else "pending"
    after = observe_move(run, adb, private, folder, empty, proof, phase=phase, catalog=catalog)
    status = verify_initial_default_cold_empty_move(origin=after["origin"], issuing=before["active"], pending=after["pending"],
        active=after["active"], ack=after["ack"], issuing_boot=int(proof["Boot"]), observed_boot=boot, **after["evidence"])
    witness = f"{scope}/cold-move-readback.txt"
    read, _ = c.read_stable_move_leaf(private, witness, 150)
    def same_evidence(key):
        return json.dumps(before[key], sort_keys=True) == json.dumps(after[key], sort_keys=True)

    c.need(read == f"{boot}\n{pid}\n{proof['Operation']}\n{sha256(after['active'].encode('ascii')).hexdigest()}\n" and
           (not same or str(pid) != writer) and all(same_evidence(key) for key in ("stable", "publication", "physical")) and
           same_evidence("activeNode") != same and c.read_app_persisted_grants(adb, with_created=True) == grants,
           "The cold Move changed a retained original, receipt, grant or unexpected pointer")
    return dict(status=status, boot=boot, readerPid=pid, writerPid=int(writer), operation=proof["Operation"], after=after)


def observe_two_moves(run, adb, private, current, adopted, ready, refused):
    """Seal both disjoint fixtures only while their terminal observations still agree."""
    current()
    folder, empty, proof, _, grants, catalog = adopted
    other_folder, other_empty, other_proof, before, held, other_catalog = refused
    first = observe_move(run, adb, private, folder, empty, proof, phase="adopted", catalog=catalog)
    second = observe_move(run, adb, private, other_folder, other_empty, other_proof, phase="pending", catalog=other_catalog)
    c.need(first == ready["after"] and second == before and folder != other_folder and
           not (set(empty[1].values()) & set(other_empty[1].values())) and
           first["evidence"]["tree"] != second["evidence"]["tree"] and
           all(proof[key] != other_proof[key] for key in ("Operation", "Library", "Pid", "Challenge", "Root")) and
           proof["Boot"] == other_proof["Boot"] == str(ready["boot"]) and
           int(other_proof["Pid"]) != ready["readerPid"] and set(grants) < set(held) and
           c.read_app_persisted_grants(adb, with_created=True) == held,
           "The adopted witness and the separate refusal fixture were not both preserved")
    current()
    return dict(adopted=ready, adoptedWriter=proof, pendingWriter=other_proof, pending=second, grants=held, replayPermitted=False)


def prepare_move(run, adb, private, current, boot, phases, write, *, prefix):
    folder = "PristinePage-tree-" + uuid4().hex[:12]
    left, _ = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    documents = require_guest_documents(adb)
    grants = c.read_app_persisted_grants(adb, with_created=True)
    current()
    c.need(require_guest_documents(adb) == documents and len(grants) <= 6, "The synthetic Move parent or grant headroom changed")
    phases.start(f"stage-{prefix}", str(boot))
    adb("shell", "mkdir", parent)
    adb("shell", "mkdir", f"{parent}/{left}")
    empty = note_empty_directory(adb, folder)
    phases.end(f"stage-{prefix}")
    challenge = str(uuid4())
    proof = write(f"write-{prefix}", WRITER, challenge, "-e", "libraryFixtureFolder", folder, "-e",
                  "libraryColdEmptyMoveBoot", str(boot), "-e", "libraryEmptyMoveChallenge", challenge)
    current()
    catalog = run.path(f"{prefix}-closed.sqlite")
    before = observe_move(run, adb, private, folder, empty, proof, phase="pending", catalog=catalog, collect_catalog=True)
    held = c.read_app_persisted_grants(adb, with_created=True)
    added = set(held) - set(grants)
    c.need(set(grants) <= set(held) and len(added) == 1 and next(iter(added))[:4] ==
           (before["evidence"]["tree"], True, "com.android.externalstorage", 3) and require_guest_documents(adb) == documents,
           "The stopped Move writer did not preserve the exact preexisting grants and sole new destination grant")
    run.save(run.path(f"{prefix}-pending.json"), dict(folder=folder, empty=empty, proof=proof, before=before, grants=held,
             documents=documents, catalogSha256=c.sha(catalog)), durable=True)
    return folder, empty, proof, before, held, catalog
