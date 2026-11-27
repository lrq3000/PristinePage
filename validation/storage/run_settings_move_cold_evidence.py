"""Read-only evidence primitives for the real Settings Move interruption witness."""
from contextlib import closing
from pathlib import Path
import re
import sqlite3

import run_library_folder_picker_ldplayer as c


def cold_settings_rows(path):
    catalog = path.resolve(strict=True)
    c.need(0 < catalog.stat().st_size <= 2 * 1024 * 1024 and
           not any(Path(str(catalog) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")),
           "Cold Move readback requires an exact closed catalog")
    with closing(sqlite3.connect(catalog.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        c.need(db.execute("PRAGMA integrity_check").fetchall() == [("ok",)] and not db.execute("PRAGMA foreign_key_check").fetchmany(1) and
               db.execute("SELECT count(*) FROM Document").fetchone() == (1,) and
               db.execute("SELECT count(*) FROM Page").fetchone() in {(1,), (2,)}, "The cold Settings catalog is not the admitted closed fixture")
        return db.execute("""SELECT d.title,n.filename,p.ordinal,b.byteSha256,p.currentRecipeRevision,r.recipeRevision,
                     r.recipeSchemaVersion,r.canonicalRecipe,r.recipeSha256,r.parentRevision
              FROM Page p JOIN Document d USING(documentId) JOIN LibraryScanName n USING(pageId)
              JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId) JOIN RecipeRevision r USING(pageId)
              ORDER BY p.ordinal,r.recipeRevision LIMIT 8""").fetchall()


def verify_cold_settings_rows(predecessor, source, child):
    error = "The cold Settings Move did not preserve exact page order and canonical recipe history"
    c.need(len(predecessor) == 2 and len(source) == 4 and len(child) == 6 and predecessor == source[:2] and
           source[0][1:3] == source[1][1:3] == ("Synthetic.png", 0) and
           source[2][1:3] == source[3][1:3] == ("Additional synthetic.png", 1), error)
    for rows in (predecessor, source[2:]):
        c.need(rows[0][:5] == rows[1][:5] and rows[0][4:7] == (2, 1, 1) and rows[1][4:7] == (2, 2, 1) and
               rows[0][-1] is None and rows[1][-1] == 1, error)
    # The matching base scan keeps its destination identity and appends the source's full history;
    # the second scan has no match and keeps its own accepted revision and history.
    old_first, old_second = predecessor
    expected = [(*old_first[:4], 4, *old_first[5:]), (*old_second[:4], 4, *old_second[5:]),
                (*old_first[:4], 4, 3, *old_first[6:]), (*old_second[:4], 4, 4, *old_second[6:-1], 3), *source[2:]]
    c.need(child == expected, error)
    for row in child:
        recipe = row[7]
        c.need(type(recipe) is bytes and c.sha256(b"pristinepage-recipe-json-v1\0" + len(recipe).to_bytes(4, "big") + recipe).hexdigest() == row[8], error)


def verify_settings_cold_transition(before, after, expected_pointer):
    c.need(before["active"] != expected_pointer == before["pending"] == after["pending"] == after["active"] and
           before["activeNode"]["node"][:2] != after["activeNode"]["node"][:2] and
           before["stable"] == after["stable"] and before["records"] == after["records"] and
           before["directories"] == after["directories"] and
           before["acknowledgment"] is None and after["acknowledgment"] is not None,
           "The cold Settings Move did not preserve its exact retained evidence and adopt a new pointer")


def observe_cold_settings_move_private(private, prior, prior_id, operation, payloads, final_nodes, *, adopted):
    """Read the new attempt and the unchanged acknowledged attempt in the ordinary Settings namespace."""
    error = "The ordinary Settings namespace contains unexpected Move evidence"
    c.need(all(re.fullmatch(c.UUID_TEXT, ident) for ident in (prior_id, operation)) and prior_id != operation and
           prior["acknowledgment"] and len(payloads) == 3 and final_nodes.keys() == payloads.keys() and
           all(len(node) == 2 and re.fullmatch(r"[0-9]+:[1-9][0-9]*", ":".join(node)) for node in final_nodes.values()), error)
    scope = "files"
    settings = f"{scope}/library-settings"
    grants, verifications = (f"{settings}/{leaf}" for leaf in ("folder-grants", "folder-verifications"))
    volume = f"{scope}/library-selected-merge-v1"
    stages = f"{volume}/merge-stages"
    old = f"{stages}/{prior_id}"
    attempt = f"{stages}/{operation}"
    scratch = f"{scope}/library-working-scratch"
    stable = {}

    def read(path, limit, *, text=True):
        raw, stable[path] = c.read_stable_move_leaf(private, path, limit, text=text)
        return raw

    def leaves(path):
        rows = private("ls", "-A", "-1", path).splitlines()
        c.need(len(set(rows)) == len(rows), error)
        return set(rows)

    def parents(paths):
        seen = {path: private("stat", "-c", "%F:%d:%i", path) for path in paths}
        c.need(all(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*\n", value) for value in seen.values()), error)
        return seen

    def immediate(path):
        return {leaf.rsplit("/", 1)[1] for leaf in prior["stable"] if leaf.rsplit("/", 1)[0] == path}

    old_evidence = {path: dict(proof, node=tuple(proof["node"])) for path, proof in prior["stable"].items()}
    for path, expected in old_evidence.items():
        size = int(expected["node"][2])
        read(path, size, text=False)
        c.need(stable[path] == expected, error)

    move = read(f"{attempt}/move.intent", 10 * 1024)
    fields = move.split("\n", 13)
    known_grants = immediate(grants)
    c.need(len(fields) == 14 and fields[0] == "pristinepage-selected-move-intent-v2" and fields[2] == operation and
           all(re.fullmatch(c.UUID_TEXT, fields[index]) for index in (7, 12)) and
           fields[7] in known_grants and fields[12] not in known_grants, error)
    source, destination = fields[7], fields[12]
    source_leaf, destination_leaf = f"{source}-{prior_id}", f"{destination}-{operation}"
    c.need(source_leaf in immediate(verifications), error)
    records = dict(move=move, merge=read(f"{attempt}/merge.intent", 1024),
        completion=read(f"{attempt}/selected-merge.complete", 12 * 1024),
        source_grant=read(f"{grants}/{source}", 4352), destination_grant=read(f"{grants}/{destination}", 4352),
        source_verification=read(f"{verifications}/{source_leaf}", 256),
        destination_verification=read(f"{verifications}/{destination_leaf}", 256))
    c.need(records["source_grant"] == prior["records"]["destination_grant"] and
           records["source_verification"] == prior["records"]["destination_verification"] and
           all(stable[path] == proof for path, proof in old_evidence.items()), error)

    catalog = f"catalogs/{operation}.sqlite"
    marker = f"generations/{operation}.complete"
    extra = payloads.keys() - {catalog, marker}
    c.need({catalog, marker} <= payloads.keys() and all(re.fullmatch(r"objects/[0-9a-f]{64}", leaf) for leaf in extra), error)
    catalog_path = f"{attempt}/catalog.sqlite"
    read(catalog_path, 2 * 1024 * 1024, text=False)
    node = stable[catalog_path]
    c.need((int(node["node"][2]), node["sha256"]) == payloads[catalog], error)
    spend_keys = set()
    for leaf, proof in payloads.items():
        key = c.sha256(leaf.encode("ascii")).hexdigest()
        spend_keys.add(f"{key}.spent")
        c.verify_library_move_spend(read(f"{attempt}/{key}.spent", 512), key, *proof, final_node=final_nodes[leaf])

    settings_known = {"active-library", "default-origin", "folder-grants", "folder-verifications"}
    pending = leaves(settings) - settings_known
    residue = leaves(scratch)
    c.need(len(pending) == 1 and all(re.fullmatch(r"\.active-library-[0-9]+\.pending", leaf) for leaf in pending) and
           len(residue) == 1 and all(re.fullmatch(r"library-pair-[0-9]+", leaf) for leaf in residue), error)
    pending_path = f"{settings}/{next(iter(pending))}"
    residue_path = f"{scratch}/{next(iter(residue))}"
    stage_pointer = read(pending_path, 320)
    active, active_node = c.read_stable_move_leaf(private, f"{settings}/active-library", 320)
    previous_active = dict(prior["activeNode"], node=tuple(prior["activeNode"]["node"]))
    c.need(active_node["node"][:2] != stable[pending_path]["node"][:2] and
           (adopted or (active == prior["active"] and active_node == previous_active)), error)
    expected_new = {"catalog.sqlite", "merge.intent", "move.intent", "selected-merge.complete"} | spend_keys
    acknowledgment = None
    if adopted:
        acknowledgment, _ = c.read_stable_move_leaf(private, f"{attempt}/move.ack", 256)
        expected_new.add("move.ack")
    expected = {settings: settings_known | pending, grants: known_grants | {destination},
        verifications: immediate(verifications) | {destination_leaf}, volume: {"merge-stages"}, stages: {prior_id, operation},
        old: immediate(old), attempt: expected_new, scratch: residue, residue_path: set()}
    directories = parents((*prior["parents"], attempt, residue_path))
    c.need(all(directories[path] == proof for path, proof in prior["parents"].items()) and
           all(leaves(path) == expected_entries for path, expected_entries in expected.items()) and
           parents(directories) == directories, error)
    return dict(active=active, activeNode=active_node, pending=stage_pointer, acknowledgment=acknowledgment,
                records=records, stable=stable, directories=directories)


def observe_cold_move_target(adb, folder, inventory, *, operation=None, baseline=None, original=None):
    """Observe the one fresh target separately from the already-populated, retained Settings source."""
    name, _ = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    target = f"{parent}/{name}"
    namespaces = ("catalogs", "generations", "objects")
    error = "The exact cold Settings Move destination changed"
    locator = rf"(?:catalogs/{c.UUID_TEXT}\.sqlite|generations/{c.UUID_TEXT}\.complete|objects/[0-9a-f]{{64}})"
    markers = [leaf for leaf in inventory if leaf.startswith("generations/")]
    c.need(len(inventory) == 4 and len(markers) == 1 and all(
           re.fullmatch(locator, leaf) and re.fullmatch(r"[0-9a-f]{64}", digest) and
           (not leaf.startswith("objects/") or leaf == f"objects/{digest}") for leaf, digest in inventory.items()), error)
    if operation is None:
        c.need(baseline is None and original is None, error)
    else:
        c.need(re.fullmatch(c.UUID_TEXT, operation) and baseline is not None and original is not None, error)

    def guest(*args):
        return adb("shell", *args)

    def directory(path, children):
        before = guest("stat", "-c", "%F:%d:%i", path)
        c.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*\n", before) and
               sorted(guest("ls", "-A", "-1", path).splitlines()) == sorted(children), error)
        return before

    required = dict(inventory)
    old_leaf, = markers
    old, old_node = c.read_stable_move_leaf(guest, f"{target}/{old_leaf}", 256)
    predecessor = c.parse_move_fixture_marker(old)
    old_catalog = f"catalogs/{predecessor[2]}.sqlite"
    c.need(old_leaf == f"generations/{predecessor[2]}.complete" and predecessor[3] == "-" and
           inventory.get(old_catalog) == predecessor[5] and old_node["sha256"] == inventory[old_leaf], error)
    child, payloads, stage = None, {}, None
    if operation is not None:
        marker, catalog = f"generations/{operation}.complete", f"catalogs/{operation}.sqlite"
        size, digest = original
        leaf = f"objects/{digest}"
        c.need(type(size) is int and 0 < size <= 2 * 1024 * 1024 and re.fullmatch(r"[0-9a-f]{64}", digest) and
               not {marker, catalog, leaf}.intersection(required), error)
        child, child_node = c.read_stable_move_leaf(guest, f"{target}/{marker}", 256)
        committed = c.parse_move_fixture_marker(child)
        c.need(committed[1] == predecessor[1] and committed[2] == operation and committed[3] == predecessor[2] and
               old == baseline["predecessor"], error)
        payloads = {marker: (int(child_node["node"][2]), child_node["sha256"]), catalog: (int(committed[4]), committed[5]), leaf: original}
        required.update({name: proof[1] for name, proof in payloads.items()})
        stage = f"merge-staging-{operation}"

    listings = {parent: {name}, target: set(namespaces) | ({stage} if stage else set())}
    listings.update({f"{target}/{ns}": {leaf.split("/")[1] for leaf in required if leaf.startswith(f"{ns}/")} for ns in namespaces})
    if stage:
        listings[f"{target}/{stage}"] = set()
    directories = {path: directory(path, items) for path, items in listings.items()}
    nodes = {old_leaf: old_node}
    for leaf, digest in sorted(required.items()):
        if leaf == old_leaf:
            continue
        _, node = c.read_stable_move_leaf(guest, f"{target}/{leaf}", 2 * 1024 * 1024, text=False)
        c.need(node["sha256"] == digest and (leaf not in payloads or int(node["node"][2]) == payloads[leaf][0]), error)
        nodes[leaf] = node
    c.need(int(nodes[old_catalog]["node"][2]) == int(predecessor[4]) and
           (operation is None or nodes[marker] == child_node) and
           (baseline is None or (all(nodes.get(leaf) == proof for leaf, proof in baseline["nodes"].items()) and
             all(directories.get(path) == proof for path, proof in baseline["directories"].items()))) and
           all(directory(path, listings[path]) == proof for path, proof in directories.items()), error)
    return dict(predecessor=old, child=child, payloads=payloads, nodes=nodes, directories=directories)
