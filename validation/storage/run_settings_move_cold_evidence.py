"""Read-only evidence primitives for the real Settings Move interruption witness."""
import re

import run_library_folder_picker_ldplayer as c


def verify_settings_cold_transition(before, after, expected_pointer):
    c.need(before["active"] != expected_pointer == before["pending"] == after["pending"] == after["active"] and
           before["activeNode"]["node"][:2] != after["activeNode"]["node"][:2] and
           before["stable"] == after["stable"] and before["records"] == after["records"] and
           before["directories"] == after["directories"] and
           before["acknowledgment"] is None and after["acknowledgment"] is not None,
           "The cold Settings Move did not preserve its exact retained evidence and adopt a new pointer")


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
