"""Read-only host oracle for the isolated ordinary Default → empty Files cutover."""
import re
import shutil
import subprocess

from default_populated_move_readback import (ISOLATED_ORIGINAL, checks as c, read_synthetic_move_history,
                                              verify_returned_default_empty_move)
from run_ordinary_default_move_ldplayer import default_move_source_identity, sealed_tree


def note_empty_directory(adb, folder):
    left, _ = c.independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    root = f"{parent}/{left}"

    def node(path):
        identity = adb("shell", "stat", "-c", "%F:%d:%i", path).strip()
        c.need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*", identity), "An empty-fixture directory cannot be identified")
        return identity

    nodes = {path: node(path) for path in (parent, root)}
    c.need(len(set(nodes.values())) == 2 and adb("shell", "ls", "-A", "-1", parent).splitlines() == [left] and
           adb("shell", "ls", "-A", "-1", root).splitlines() == [] and
           all(node(path) == observed for path, observed in nodes.items()), "The destination is not positively empty and stable")
    return root, nodes


def verify_empty_move_publication(run, adb, private, folder, empty, *, boot, origin, returned, original, prior_catalog, grants):
    root, old_dirs = empty
    parent, child = root.rsplit("/", 1)
    settings = "files/library-settings"
    witness = f"files/library-default-empty-move-settings-witness-{folder}"
    guest = lambda *args: adb("shell", *args)

    def require_dirs():
        c.need(all(guest("stat", "-c", "%F:%d:%i", path).strip() == node for path, node in old_dirs.items()) and
               guest("ls", "-A", "-1", parent).splitlines() == [child] and
               guest("ls", "-A", "-1", f"{root}/staging").splitlines() == [], "The confirmed empty root changed")

    generations = guest("ls", "-A", "-1", f"{root}/generations").splitlines()
    c.need(len(generations) == 1 and re.fullmatch(c.UUID_TEXT + r"\.complete", generations[0]),
           "The empty folder does not contain one new generation")
    operation = generations[0].removesuffix(".complete")
    marker_path = f"generations/{operation}.complete"
    marker, marker_proof = c.read_stable_move_leaf(guest, f"{root}/{marker_path}", 256)
    generation = c.parse_move_fixture_marker(marker)
    digest, extent = ISOLATED_ORIGINAL
    listing = {marker_path: marker_proof["sha256"], f"catalogs/{operation}.sqlite": generation[5], f"objects/{digest}": digest}
    c.verify_unchanged_settings_destination(adb, root, listing, extra_names={"staging"})
    require_dirs()
    external = {name: c.read_stable_move_leaf(guest, f"{root}/{name}", 2 * 1024 * 1024, text=False)[1]
                for name in listing}
    verified_catalog = int(generation[4]), generation[5]
    c.need(external[marker_path] == marker_proof and int(external[f"objects/{digest}"]["node"][2]) == extent and
           (int(external[f"catalogs/{operation}.sqlite"]["node"][2]), external[f"catalogs/{operation}.sqlite"]["sha256"]) == verified_catalog,
           "The produced empty Move extent or marker changed")

    namespace = "files/library-empty-move-v1"
    attempt = f"{namespace}/{operation}"
    c.need(private("ls", "-A", "-1", namespace).splitlines() == [operation], "Ambiguous private Empty Move attempt")
    records = {
        "intent": ("move-empty.intent", 10 * 1024),
        "complete": ("move-empty.complete", 512),
        "ack": ("move-empty.ack", 512),
    }
    spends = {c.sha256(leaf.encode("ascii")).hexdigest() + ".spent": (int(proof["node"][2]), proof["sha256"])
              for leaf, proof in external.items()}
    expected_private = {"catalog.sqlite", *(leaf for leaf, _ in records.values()), *spends}
    c.need(set(private("ls", "-A", "-1", attempt).splitlines()) == expected_private, "Unexpected private Empty Move evidence")
    journal = {key: c.read_stable_move_leaf(private, f"{attempt}/{leaf}", bound) for key, (leaf, bound) in records.items()}
    spend_proofs = {}
    for leaf, proof in spends.items():
        text, spend_proofs[leaf] = c.read_stable_move_leaf(private, f"{attempt}/{leaf}", 512)
        c.verify_library_move_spend(text, leaf.removesuffix(".spent"), *proof)
    catalog_proof = c.read_stable_move_leaf(private, f"{attempt}/catalog.sqlite", 2 * 1024 * 1024, text=False)[1]
    c.need((int(catalog_proof["node"][2]), catalog_proof["sha256"]) == verified_catalog,
           "The closed private Empty Move catalog does not match the external generation")

    texts = {"origin": (f"{settings}/default-origin", 320), "returned": (witness, 320), "adopted": (f"{settings}/active-library", 320),
             "descriptor": (f"files/library-default-empty-move-descriptor-{folder}", 4352),
             "grant": (f"{settings}/folder-grants/{operation}", 4352),
             "recordedMarker": (f"{settings}/folder-verifications/{operation}-{operation}", 256)}
    observed = {key: c.read_stable_move_leaf(private, leaf, bound) for key, (leaf, bound) in texts.items()}
    c.need(observed["origin"][0] == origin and observed["returned"][0] == returned and observed["recordedMarker"][0] == marker,
           "The original Default, explicit Return or observed generation differs")
    grant = observed["grant"][0]
    tree = sealed_tree(grant)
    descriptor = observed["descriptor"][0].splitlines(keepends=True)
    c.need(len(descriptor) == 3 and descriptor[:2] == ["empty-move-descriptor-v1\n", tree + "\n"] and
           descriptor[2].endswith("\n"), "The pre-confirmation provider descriptor is not bound to the exact Files tree")
    physical = default_move_source_identity(private)
    library = verify_returned_default_empty_move(origin=origin, returned=returned, adopted=observed["adopted"][0],
        destination=root, tree=tree, operation=operation, boot=boot, marker=marker, grant=grant, source_key=physical["sourceKey"],
        catalog=verified_catalog, destination_descriptor=descriptor[2][:-1], **{key: value[0] for key, value in journal.items()})
    persisted = c.read_app_persisted_grants(adb, with_created=True)
    c.need(len(persisted) == len(grants) + 1 and set(grants) < set(persisted) and
           next(iter(set(persisted) - set(grants)))[:4] == (tree, True, "com.android.externalstorage", 3),
           "The prior grants and new exact writable grant do not agree")

    path = run.path("default-empty-move.sqlite")
    adb("pull", f"{root}/catalogs/{operation}.sqlite", path, timeout=25)
    error = "The reopened Empty Move did not preserve the verified Default scan and recipe history"
    new_history = read_synthetic_move_history(path, (2,), error)
    prior_history = read_synthetic_move_history(prior_catalog, (2,), error)
    cli = subprocess.run([shutil.which("sqlite3"), "-batch", "-bail", "-readonly", path,
                          "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                         check=True, capture_output=True, text=True, timeout=15)
    c.need(new_history == prior_history and new_history[1] == {digest: extent} and
           cli.stdout.splitlines() == ["ok"] and not cli.stderr and
           (path.stat().st_size, c.sha(path)) == verified_catalog, error)
    c.need(c.read_stable_move_leaf(private, original["path"], extent, text=False)[1] == original["proof"] and
           default_move_source_identity(private) == physical and c.read_app_persisted_grants(adb, with_created=True) == persisted and
           private("ls", "-A", "-1", namespace).splitlines() == [operation] and
           set(private("ls", "-A", "-1", attempt).splitlines()) == expected_private and
           c.read_stable_move_leaf(private, f"{attempt}/catalog.sqlite", 2 * 1024 * 1024, text=False)[1] == catalog_proof and
           all(c.read_stable_move_leaf(private, f"{attempt}/{leaf}", 512, text=False)[1] == proof for leaf, proof in spend_proofs.items()) and
           all(c.read_stable_move_leaf(private, leaf, bound, text=False)[1] == observed[key][1] for key, (leaf, bound) in texts.items()) and
           all(c.read_stable_move_leaf(private, f"{attempt}/{leaf}", bound, text=False)[1] == journal[key][1]
               for key, (leaf, bound) in records.items()) and
           all(c.read_stable_move_leaf(guest, f"{root}/{name}", 2 * 1024 * 1024, text=False)[1] == edge for name, edge in external.items()),
           "The independently reopened Empty Move evidence changed")
    require_dirs()
    c.verify_unchanged_settings_destination(adb, root, listing, extra_names={"staging"})
    return dict(operation=operation, library=library, activation=4, grants=persisted, pointer=observed["adopted"][0],
                catalog=verified_catalog, original=original, private={key: value[0] for key, value in journal.items()}, replayPermitted=False)
