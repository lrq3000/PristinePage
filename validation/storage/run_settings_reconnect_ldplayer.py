"""Qualify Settings Reconnect and isolated selected-editor scenarios, each on new synthetic data."""

from argparse import ArgumentParser
from contextlib import closing
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
from tempfile import TemporaryDirectory
import uuid

from run_settings_direct_files_ldplayer import (
    checks, prior_recovery_release, verify_prior_settings_recovery, PREDECESSOR_MANIFEST, RECOVERY_PASSED_MANIFEST, TEST_SOURCE,
)
from make_library_folder_picker_fixture import make_fixture


APPLY_RELEASE = "6fff22d7ed9aa23df6925142b438deba2002d53b3e0e39d0e648a83de0678ff4"
DOCUMENTS_PROBE_REFUSAL = "e0b0cccd9d949cd1da2016bde97107299949c89155b8261b314eed358550446c"
CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#mainSettingsReconnectsAnInterruptedEditWithoutRepublishingIt"
RECONNECT_RELEASE = "bc559ad1e7d301f68706e9efc242a0dfd279064022a48b5b07fca9eb32bcd21e"
SETTLED_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#selectedRecipeSettlesTwoEditsWithoutRetainingCatalogStages"
SETTLED_RELEASE = "886c247d11e2167d616b8ecd35f5c3bdcded2a97419980324ecc93ba8d39879b"
GRANT_LOSS_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#selectedRecipeDoesNotReclaimOrWriteAgainAfterLosingWriteAuthority"
GRANT_LOSS_RELEASE = "4d5afc4d0917a339749eca9754c754a3b19bc8ae81db78b1158eb3751f23197c"
ORDINARY_APPLY_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#mainSettingsAppliesAndSettlesASelectedEditWithoutTestEnablement"
ORDINARY_APPLY_READBACK_TIMEOUT = "80858bc5c3e0ad1c254363b1cee40967b73676d276b852b9bafbfd4de0bf2b2c"
ORDINARY_APPLY_RELEASE = "e072b0dbae9122a6100a94ec9277fa801883e147a144e3e43117d0c28f366bdc"
IMPORT_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsCopiesAndMergesAReadOnlyFilesLibrary"
BRIDGE_SOURCE = "data/src/debug/kotlin/app/pristinepage/data/library/LibraryDescriptorAncestryWitness.kt"


def retained_inputs(args, history):
    c = checks
    def local_anchor(manifest, digest):
        manifest = manifest.resolve(strict=True)
        raw = manifest.parent
        c.need(raw.parent == history.resolve() and manifest.name == f"{raw.name}-final-manifest.json", "Unexpected release location")
        return manifest, c.settings_run_anchors(raw, digest)

    manifest, apply = local_anchor(args.apply, APPLY_RELEASE)
    _, original = local_anchor(args.original, PREDECESSOR_MANIFEST)
    protected_anchor = c.settings_run_anchors(history / c.SETTINGS_OPEN_PASS_RUN, c.SETTINGS_OPEN_PASS_MANIFEST)
    guest = c.SETTINGS_OPEN_CANCELED_GUEST
    fixture, protected = (json.loads(anchor("settings-open-fixture.json")) for anchor in (original, protected_anchor))
    _, _, _, synthetic, recovery_attempt, recovery_readback = prior_recovery_release(args.recovery, history, guest, fixture, protected)
    claim, artifacts, boundary, prior = (json.loads(apply(name)) for name in
        ("claim.json", "artifacts.json", "settings-apply-boundary.json", "settings-apply-readback.json"))
    c.need(guest == claim["name"] == artifacts["guest"] and artifacts["immediateRelease"] == RECOVERY_PASSED_MANIFEST
           and artifacts["fixture"] == fixture and artifacts["protected"] == protected
           and c.read_results(apply("settings-apply-instrumentation.txt"), (c.MAIN_SETTINGS_APPLY_CASE,)) == ([c.MAIN_SETTINGS_APPLY_CASE], [])
           and boundary["instrumentationTerminated"] and not boundary["observationErrors"]
           and all(boundary[key] for key in ("startingGrantAndProtectedFixture", "predecessorFilesUnchanged", "isolatedRecoveryUnchanged"))
           and boundary["pointer"]["activation"] == "6" and prior["returnedActivation"] == 6,
           "The foreground Apply predecessor was not verified")
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    c.need(c.sha(manifest) == APPLY_RELEASE, "The admitted release changed")
    traces = [[json.loads(line) for line in anchor("commands.jsonl").splitlines()] for anchor in (original, apply)]
    def grant_reads(trace):
        return [c.parse_app_persisted_grants(row["stdout"]) for row in trace if row["exit"] == 0 and len(row["argv"]) == 5
                and row["argv"][4].startswith(f"set -o pipefail; dumpsys -t 10 activity -a -p {c.APP} | ")]
    original_grants = grant_reads(traces[0])
    apply_grants = grant_reads(traces[1])
    c.need(original_grants and apply_grants and all(grant == original_grants[0] for grant in original_grants),
           "Starting grants are not anchored")
    baseline = original_grants[0]
    c.require_settings_apply_grants(baseline, baseline, protected["folder"])
    c.need(apply_grants[-1] == baseline, "Apply did not restore the starting grants")
    grant_rows = [row["stdout"] for row in traces[1] if row["exit"] == 0 and row["argv"][-4:-1] == ["head", "-c", "4353"]
                  and row["argv"][-1].startswith("files/library-settings/folder-grants/")]
    c.need(len(grant_rows) == 1, "The exact formerly selected Apply grant is not authenticated")
    former_uri = grant_rows[0].splitlines()[3]
    c.require_bound_recipe_grant_destination(former_uri, f"/sdcard/Documents/{fixture['folder']}")
    former = (former_uri, True, "com.android.externalstorage", 3)
    return manifest, snapshot, guest, fixture, protected, synthetic, recovery_attempt, recovery_readback, claim, artifacts, boundary, prior, baseline, former


def admit_documents_probe_refusal(manifest, history, prior_claim, guest, previous, pair, source):
    """Only the anchored pre-install probe failure may continue on the unchanged candidate and guest."""
    c = checks
    manifest = manifest.resolve(strict=True)
    raw = manifest.parent
    c.need(raw.parent == history.resolve() and manifest.name == f"{raw.name}-final-manifest.json",
           "Unexpected pre-install refusal location")
    anchor = c.settings_run_anchors(raw, DOCUMENTS_PROBE_REFUSAL)
    claim, artifacts = (json.loads(anchor(name)) for name in ("claim.json", "artifacts.json"))
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    scoped = [row for row in trace if row["argv"][1:3] == ["-s", claim["serial"]]]
    c.need(guest == claim["name"] == artifacts["guest"] and artifacts["immediateRelease"] == APPLY_RELEASE and
           claim["ownership_history"][-1]["generation"] == prior_claim["generation"] and artifacts["previous"] == previous and
           {p: artifacts["proof"][p]["sha256"] for p in pair} == pair and artifacts["source"] == source and
           scoped and scoped[-1]["argv"][3:] == ["shell", "readlink", "-f", "/sdcard"] and scoped[-1]["exit"] == 1 and
           all(not {"install", "instrument", "mkdir", "push", "force-stop", "rm"}.intersection(row["argv"]) for row in trace),
           "No exact unchanged pre-install Documents probe refusal")
    return manifest, json.loads(manifest.read_bytes())["recordSnapshot"], claim


def require_guest_documents(adb):
    # /sdcard itself is an Android alias. Check the exact Documents leaf, not whether the shell can canonicalize the alias.
    reply = adb("shell", 'test -d /sdcard/Documents && test ! -L /sdcard/Documents && stat -c "%d:%i" /sdcard/Documents').strip()
    checks.need(re.fullmatch(r"[0-9]+:[1-9][0-9]*", reply), "The guest-local Documents parent is not an identified directory")
    return reply


def admit_editor_release(manifest, history, guest, *, kind="reconnect"):
    c = checks
    manifest = manifest.resolve(strict=True)
    raw = manifest.parent
    c.need(raw.parent == history.resolve() and manifest.name == f"{raw.name}-final-manifest.json",
           "Unexpected Reconnect release location")
    case, digest, readback_name = {
        "settled": (SETTLED_CASE, SETTLED_RELEASE, "settled-readback.json"),
        "grant-loss": (GRANT_LOSS_CASE, GRANT_LOSS_RELEASE, "grant-loss-readback.json"),
        "reconnect": (CASE, RECONNECT_RELEASE, "settings-apply-readback.json"),
    }[kind]
    anchor = c.settings_run_anchors(raw, digest)
    claim, artifacts, observed, readback, outcomes = (json.loads(anchor(name)) for name in
        ("claim.json", "artifacts.json", "reconnect-boundary.json", readback_name, "outcomes.json"))
    pair = {p: artifacts["proof"][p]["sha256"] for p in (c.APP, c.TEST)}
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    launches = [row for row in trace if "instrument" in row["argv"]]
    if kind == "settled":
        readback_ok = (readback["privateCatalogLinksAbsent"] and readback["originalInventoryUnchanged"] and
                       [edit["activation"] for edit in readback["edits"]] == [3, 4])
    elif kind == "grant-loss":
        readback_ok = (readback["privateCatalogLinksRetained"] and not readback["privateCatalogLinksAbsent"] and
                       readback["originalInventoryUnchanged"] and [edit["activation"] for edit in readback["edits"]] == [3])
    else:
        readback_ok = readback["selectedActivation"] == 8 and readback["returnedActivation"] == 9
    c.need(claim["name"] == artifacts["guest"] == guest and len(launches) == 1
           and outcomes == dict(passed=[case], failed=[], installedSha256=pair)
           and c.read_results(anchor("instrumentation.txt"), (case,)) == ([case], [])
           and observed["instrumentationTerminated"] and not observed["observationErrors"]
           and observed["pointer"] == "9" and observed["grantUnchanged"] and observed["priorUnchanged"]
           and readback_ok,
           "Exact completed predecessor editor evidence is required")
    command = launches[0]["argv"]
    c.need(command[1:4] == ["-s", claim["serial"], "shell"] and case in command and launches[0]["exit"] == 0,
           "Missing exact predecessor instrumentation")
    folder = command[command.index("libraryFixtureFolder") + 1]
    c.need(re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", folder), "Invalid retained Reconnect fixture")
    return manifest, json.loads(manifest.read_bytes())["recordSnapshot"], claim, pair, folder, readback


def admit_ordinary_readback(manifest, history, guest, pair, previous):
    """Continue only the exact completed instrumentation whose independent preservation read timed out."""
    c = checks
    manifest = manifest.resolve(strict=True)
    raw = manifest.parent
    c.need(raw.parent == history.resolve() and manifest.name == f"{raw.name}-final-manifest.json", "Unexpected Apply readback release")
    anchor = c.settings_run_anchors(raw, ORDINARY_APPLY_READBACK_TIMEOUT)
    claim, artifacts, observed = (json.loads(anchor(name)) for name in ("claim.json", "artifacts.json", "reconnect-boundary.json"))
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    launches = [i for i, row in enumerate(trace) if "instrument" in row["argv"]]
    installs = [i for i, row in enumerate(trace) if "install" in row["argv"]]
    c.need(claim["name"] == artifacts["guest"] == guest and artifacts["previous"] == previous
           and {p: artifacts["proof"][p]["sha256"] for p in pair} == pair and len(launches) == 1 and len(installs) == 2
           and installs[-1] < launches[0], "Wrong exact foreground readback pair or launch")
    caller = trace[launches[0]]
    argv = caller["argv"]
    folder = argv[argv.index("libraryFixtureFolder") + 1]
    c.need(caller["exit"] == 0 and argv[1:5] == ["-s", claim["serial"], "shell", "am"] and ORDINARY_APPLY_CASE in argv
           and re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", folder)
           and c.read_results(anchor("instrumentation.txt"), (ORDINARY_APPLY_CASE,)) == ([ORDINARY_APPLY_CASE], [])
           and observed["instrumentationTerminated"] and observed["observationErrors"] == {"priorUnchanged": "TimeoutExpired"}
           and observed["pointer"] == "12" and observed["grantUnchanged"] and len(observed["generationMarkers"]) == 2
           and observed["appSha256"] == pair[c.APP] and observed["testSha256"] == pair[c.TEST],
           "The foreground witness did not reach the exact readback-only boundary")
    def preinstall(*args):
        matches = [row["stdout"] for row in trace[:installs[0]] if row["exit"] == 0
                   and row["argv"][1:] == ["-s", claim["serial"], "shell", "run-as", c.APP, "ls", "-A", "-1", *args]]
        c.need(matches, "Missing pre-install inventory evidence")
        return set(matches[-1].splitlines())
    history_names = (preinstall("files/catalog-recipe-acknowledged-v1")
                     if "catalog-recipe-acknowledged-v1" in preinstall("files") else set())
    inventory = (preinstall("files/catalog-recipe-attempts-v1"), history_names, preinstall("files/catalog-revision-spends"))
    return manifest, json.loads(manifest.read_bytes())["recordSnapshot"], claim, folder, observed, inventory


def admit_import_release(manifest, history, guest):
    c = checks
    manifest = manifest.resolve(strict=True)
    raw = manifest.parent
    c.need(raw.parent == history.resolve() and manifest.name == f"{raw.name}-final-manifest.json", "Unexpected ordinary Apply release")
    anchor = c.settings_run_anchors(raw, ORDINARY_APPLY_RELEASE)
    artifacts, result, proof, claim = (json.loads(anchor(name)) for name in
                                      ("artifacts.json", "outcomes.json", "settled-readback.json", "claim.json"))
    pair = {p: artifacts["proof"][p]["sha256"] for p in (c.APP, c.TEST)}
    c.need(guest == artifacts["guest"] == claim["name"] and result == dict(readbackOnly=True,
           retainedOutcomeSha256=ORDINARY_APPLY_READBACK_TIMEOUT, passed=[ORDINARY_APPLY_CASE], failed=[], installedSha256=pair)
           and len(proof["edits"]) == 1 and proof["edits"][0]["activation"] == 11 and proof["privateCatalogLinksAbsent"]
           and proof["originalInventoryUnchanged"], "The released foreground archive has not been qualified")
    return manifest, json.loads(manifest.read_bytes())["recordSnapshot"], claim, pair, proof


def import_recipe_history(catalog):
    path = catalog.resolve()
    c = checks
    c.need(0 < path.stat().st_size <= 2 * 1024 * 1024 and
           not any(Path(str(path) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")),
           "Import readback needs a bounded closed catalog")
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        c.need(db.execute("PRAGMA quick_check").fetchall() == [("ok",)] and
               not db.execute("PRAGMA foreign_key_check").fetchmany(1), "Import catalog integrity check failed")
        return db.execute("""SELECT n.filename,r.recipeRevision,r.recipeSchemaVersion,r.canonicalRecipe,r.recipeSha256,r.parentRevision
            FROM RecipeRevision r JOIN LibraryScanName n USING(pageId) JOIN Page p USING(pageId)
            ORDER BY p.ordinal,r.recipeRevision LIMIT 5""").fetchall()


def verify_settings_import(runner, adb, private, folder, synthetic, inventory, source, source_history, received, default):
    c = checks
    root = f"/sdcard/Documents/{folder}"
    names = c.independent_fixture_children(folder)
    c.need(adb("shell", "ls", "-A", "-1", root).splitlines() == sorted(names), "The Import fixture parent changed")
    left, right = (f"{root}/{name}" for name in names)
    c.verify_unchanged_settings_destination(adb, right, received)
    base, = (n for n in inventory if n.startswith("generations/"))
    original = (synthetic / base).read_text(encoding="ascii")
    settings = "files/library-settings"
    pointer = c.read_selected_history_record(private, f"files/library-settings-import-pointer-{folder}", 320)
    fields = pointer.splitlines()
    c.need(len(fields) == 7 and re.fullmatch(c.UUID_TEXT, fields[3]) and re.fullmatch(c.UUID_TEXT, fields[4]),
           "Import did not return an exact selected binding")
    grant_id, operation = fields[3:5]
    leaf, catalog = f"generations/{operation}.complete", f"catalogs/{operation}.sqlite"
    child = c.read_selected_history_record(lambda *a: adb("shell", *a), f"{left}/{leaf}", 256)
    before, tip = original.splitlines(), child.splitlines()
    c.need(len(tip) == 7 and tip[:5] == [before[0], before[1], operation, before[2], before[4]]
           and re.fullmatch("[1-9][0-9]{0,6}", tip[5]) and int(tip[5]) <= 2 * 1024 * 1024
           and re.fullmatch("[0-9a-f]{64}", tip[6]), "Import did not append the exact child")
    marker_sha = sha256(child.encode("ascii")).hexdigest()
    grant = c.read_selected_history_record(private, f"{settings}/folder-grants/{grant_id}", 4352)
    access = grant.splitlines()
    c.need(len(access) == 5 and access[:3] == ["pristinepage-library-grant-v1", grant_id, "3"] and
           grant == "\n".join(access[:-1]) + "\n" + sha256(("\n".join(access[:-1])+"\n").encode("ascii")).hexdigest() + "\n",
           "The exact destination grant receipt changed")
    c.require_bound_recipe_grant_destination(access[3], left)
    digest = sha256((grant + child).encode("ascii")).hexdigest()
    body = f"pristinepage-active-library-v2\n{tip[1]}\n14\n{grant_id}\n{operation}\n{digest}\n"
    c.need(pointer == body + sha256(body.encode("ascii")).hexdigest() + "\n"
           and all(c.read_selected_history_record(private, f"{settings}/folder-verifications/{grant_id}-{g}", 256) == text
                   for g, text in ((before[2], original), (operation, child))), "Import selection failed exact verification")
    missing, payload, _ = c.synthetic_scan(True)
    new_object = f"objects/{missing}"
    stage = f"merge-staging-{operation}"
    c.verify_unchanged_settings_destination(adb, left, inventory | {leaf: marker_sha, catalog: tip[6], new_object: missing}, backup_name=stage)
    c.need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage}").strip(), "Import left a provider temp file")
    closed = runner.path("settings-import-catalog.sqlite")
    adb("pull", f"{left}/{catalog}", closed, timeout=25)
    c.need(closed.stat().st_size == int(tip[5]) and c.sha(closed) == tip[6], "Wrong closed Import catalog")
    c.verify_selected_append_catalog(closed, c.synthetic_scan()[0], missing)
    c.need(import_recipe_history(closed) == import_recipe_history(synthetic / f"catalogs/{before[2]}.sqlite") + source_history,
           "Import changed canonical recipe bytes or hashes")
    attempt = f"files/library-selected-merge-v1/merge-stages/{operation}"
    intent = c.read_selected_history_record(private, f"{attempt}/merge.intent", 1024)
    receipt = c.read_selected_history_record(private, f"{attempt}/selected-merge.complete", 1100)
    issuing = c.read_selected_history_record(private, f"files/library-settings-import-issuer-{folder}", 320)
    c.need(issuing == c.move_pointer(original, 13, grant), "The Settings Import issuing pointer changed")
    c.verify_settings_import_records(intent, receipt, original, source, child, grant, issuing)
    c.need(private("sha256sum", f"{attempt}/catalog.sqlite").split() == [tip[6], f"{attempt}/catalog.sqlite"],
           "The private Import catalog changed")
    extras = {"catalog.sqlite", "merge.intent", "selected-merge.complete"}
    spends = c.verify_library_move_spends(adb, attempt, set(private("ls", "-A", "-1", attempt).splitlines()) - extras,
        {leaf: (len(child.encode("ascii")), marker_sha), catalog: (int(tip[5]), tip[6]), new_object: (len(payload), missing)})
    c.need(c.require_returned_settings_pointer(c.read_selected_history_record(private, f"{settings}/active-library", 320),
                c.read_selected_history_record(private, f"{settings}/default-origin", 320), 15) == default,
           "Import changed the original Default identity")
    runner.save(runner.path("settings-import-readback.json"), dict(operation=operation, activation=14, returnedActivation=15,
        copiedObjectSha256=missing, catalogSha256=tip[6], moveSpends=spends, sourceUnchanged=True), durable=True)


def verify_selected_edits(runner, adb, private, folder, operations, synthetic, inventory, *, refused=None, retained=None,
                          foreground_inventory=None, cold_recipe_writer=False):
    c = checks
    foreground = foreground_inventory is not None
    root = f"/sdcard/Documents/{folder}"
    if foreground:
        left, right, scope = root, None, "files"
    else:
        left, right = [f"{root}/{name}" for name in c.independent_fixture_children(folder)]
        witness_scope = "library-recipe-death" if cold_recipe_writer else "library-selected-editor"
        scope = f"files/{witness_scope}-{operations[0]}"
    settings = f"{scope}/library-settings"
    read = c.read_selected_history_record
    final = read(private, f"files/library-settings-apply-pointer-{folder}" if foreground else f"{settings}/active-library", 320)
    grant_id = final.splitlines()[3]
    grant = read(private, f"{settings}/folder-grants/{grant_id}", 4352)
    c.require_bound_recipe_grant_destination(grant.splitlines()[3], left)
    baseline, = (name for name in inventory if name.startswith("generations/"))
    previous = (synthetic / baseline).read_text(encoding="ascii")
    previous_db = synthetic / f"catalogs/{previous.splitlines()[2]}.sqlite"
    expected = dict(inventory)
    stages, receipts = [], []
    active_inventory = private("ls", "-A", "-1", f"{scope}/catalog-recipe-attempts-v1").splitlines()
    history = f"{scope}/catalog-recipe-acknowledged-v1"
    spent = set(private("ls", "-A", "-1", f"{scope}/catalog-revision-spends").splitlines())
    if foreground:
        prior_active, prior_history, prior_spent = foreground_inventory
        c.need(set(active_inventory) == prior_active
               and set(private("ls", "-A", "-1", history).splitlines()) == prior_history | set(operations)
               and spent == prior_spent | {f"{operation}.spent" for operation in operations},
               "Foreground Apply must add only the new archived receipt and spend")
    else:
        c.need(spent == {f"{operation}.spent" for operation in operations}, "Unexpected selected revision spend")
        c.need(sorted(adb("shell", "ls", "-A", "-1", root).splitlines()) ==
               sorted(c.independent_fixture_children(folder)), "The synthetic sibling inventory changed")
    if not foreground and refused is None:
        c.need(not active_inventory and set(private("ls", "-A", "-1", history).splitlines()) == set(operations),
               "The expected attempts must have left the active inventory exactly once")
    elif refused is not None:
        c.need(active_inventory == list(operations) and len(operations) == 1 and refused not in operations and
               history.rsplit("/", 1)[-1] not in private("ls", "-A", "-1", scope).splitlines(),
               "Write loss must leave exactly one active unacknowledged attempt")
    for index, operation in enumerate(operations):
        marker_leaf, catalog_leaf = f"generations/{operation}.complete", f"catalogs/{operation}.sqlite"
        child = read(lambda *a: adb("shell", *a), f"{left}/{marker_leaf}", 256)
        fields, prior = child.splitlines(), previous.splitlines()
        c.need(len(fields) == 7 and fields[:5] == [prior[0], prior[1], operation, prior[2], prior[4]]
               and re.fullmatch(r"[1-9][0-9]{0,6}", fields[5]) and int(fields[5]) <= 2 * 1024 * 1024
               and re.fullmatch(r"[a-f0-9]{64}", fields[6]), "Wrong settled edit ancestry")
        marker_sha = sha256(child.encode("ascii")).hexdigest()
        expected.update({marker_leaf: marker_sha, catalog_leaf: fields[6]})
        db = retained[index] if retained is not None else runner.path(f"settled-catalog-{index + 1}.sqlite")
        if retained is None:
            adb("pull", f"{left}/{catalog_leaf}", db, timeout=20)
        c.need(db.stat().st_size == int(fields[5]) and c.sha(db) == fields[6], "Wrong closed catalog bytes")
        recipe = c.verify_selected_recipe_catalog(db, previous_db, c.synthetic_scan()[0], issuing_revision=2 + index)
        attempt = f"{history}/{operation}" if refused is None else f"{scope}/catalog-recipe-attempts-v1/{operation}"
        intent = read(private, f"{attempt}/recipe-edit.intent", 1024)
        completed = read(private, f"{attempt}/recipe-edit.complete", 256)
        bound_sha = sha256((grant + child).encode("ascii")).hexdigest()
        issuing = (10 if foreground else 2) + index
        body = f"pristinepage-active-library-v2\n{fields[1]}\n{issuing + 1}\n{grant_id}\n{operation}\n{bound_sha}\n"
        pointer = body + sha256(body.encode("ascii")).hexdigest() + "\n"
        if index == len(operations) - 1:
            c.need(final == pointer, "The final pointer is not the verified last child")
        _, receipt = c.verify_bound_recipe_receipt(intent, completed, previous, child, pointer, grant, advanced=True, issuing=issuing)
        c.need(read(private, f"{settings}/folder-verifications/{grant_id}-{prior[2]}", 256) == previous
               and read(private, f"{settings}/folder-verifications/{grant_id}-{operation}", 256) == child
               and read(private, f"{scope}/catalog-revision-spends/{operation}.spent", 1024) ==
                   "pristinepage-catalog-revision-spent-v1\n" + previous + child, "Missing exact archive or revision spend evidence")
        extras = {"recipe-edit.intent", "recipe-edit.complete"}
        if refused is None:
            adopted = read(private, f"{attempt}/recipe-edit.adopted", 256)
            c.need(adopted == f"pristinepage-recipe-edit-adopted-v1\n{receipt}\n{issuing + 1}\n{bound_sha}\n", "Wrong adoption acknowledgment")
            extras.add("recipe-edit.adopted")
        else:
            state = [private("stat", "-c", "%d:%i:%h:%s", f"{attempt}/{leaf}").strip()
                     for leaf in ("catalog.sqlite", "recipe-edit.catalog-owner")]
            c.need(state[0] == state[1] and re.fullmatch(rf"[0-9]+:[1-9][0-9]*:2:{fields[5]}", state[0]) and
                   private("sha256sum", f"{attempt}/catalog.sqlite").split() == [fields[6], f"{attempt}/catalog.sqlite"],
                   "Write loss did not preserve the exact two-link private catalog")
            extras.update({"catalog.sqlite", "recipe-edit.catalog-owner"})
        leaves = set(private("ls", "-A", "-1", attempt).splitlines())
        spends = c.verify_library_move_spends(adb, attempt, leaves - extras,
            {marker_leaf: (len(child.encode("ascii")), marker_sha), catalog_leaf: (int(fields[5]), fields[6])})
        stage = f"merge-staging-{operation}"
        c.need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage}").strip(), "A provider stage still retains bytes")
        stages.append(stage)
        receipts.append(dict(operation=operation, activation=issuing + 1, catalogSha256=fields[6], recipeSha256=recipe,
                             receiptSha256=receipt, moveSpends=spends))
        previous, previous_db = child, db
    c.verify_unchanged_settings_destination(adb, left, expected, extra_names=stages)
    if right is not None:
        c.verify_unchanged_settings_destination(adb, right, inventory)
    result = dict(edits=receipts, privateCatalogLinksAbsent=refused is None, originalInventoryUnchanged=True)
    if refused is not None:
        result.update(refusedOperation=refused, privateCatalogLinksRetained=True)
    if retained is None:
        runner.save(runner.path("settled-readback.json" if refused is None else "grant-loss-readback.json"), result, durable=True)
    return result


def run(args):
    c = checks
    root = c.ROOT
    c.need(__debug__ and Path.cwd().resolve() == root and not any(os.environ.get(k) for k in c.LOCAL_ADB_OVERRIDES),
           "Require the exact checkout and default verified ADB transport")
    history = root / "validation/raw/storage"
    (manifest, snapshot, guest, fixture, protected, synthetic, recovery_attempt, recovery_readback,
     claim, artifacts, prior_boundary, prior, baseline, former) = retained_inputs(args, history)
    c.need(c.sha(root / TEST_SOURCE) == args.source_sha, "The built test source changed")
    paths = {c.APP: root / "app/build/outputs/apk/debug/app-debug.apk",
             c.TEST: root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"}
    pair = dict(zip(paths, (args.app_sha, args.test_sha)))
    previous = {p: artifacts["proof"][p]["sha256"] for p in paths}
    authority = sha256(f"settings-reconnect-edit-v1:{guest}".encode("ascii")).hexdigest()
    release = APPLY_RELEASE
    foreground = args.foreground_after is not None
    readback_only = args.readback_after is not None
    importing = args.import_after is not None
    grant_loss = args.grant_loss_after is not None
    two_edits = args.settled_after is not None
    isolated_editor = two_edits or grant_loss
    advanced = isolated_editor or foreground
    prior_reconnect = None
    c.need(sum(arg is not None for arg in (args.settled_after, args.grant_loss_after, args.foreground_after, args.probe_refusal)) <= 1,
           "Choose exactly one predecessor admission")
    c.need((args.reconnect_evidence is not None) == (grant_loss or foreground) and
           (args.settled_evidence is not None) == foreground, "The successor requires its exact retained editor evidence")
    c.need(not (readback_only or importing) or foreground and not (readback_only and importing),
           "Choose an exact read-only or Import successor to the foreground chain")
    c.need((args.ordinary_apply_evidence is not None) == importing, "Import requires the exact prior write and independent readback")
    if advanced:
        reconnect_manifest, reconnect_snapshot, reconnect_claim, reconnect_pair, prior_folder, prior_reconnect = admit_editor_release(
            args.settled_after if two_edits else args.reconnect_evidence, history, guest)
        release = RECONNECT_RELEASE
        authority = sha256(f"selected-two-settled-edits-v1:{guest}".encode("ascii")).hexdigest()
        c.need(args.bridge_sha and c.sha(root / BRIDGE_SOURCE) == args.bridge_sha, "The built witness bridge changed")
        if two_edits:
            manifest, snapshot, claim, previous = reconnect_manifest, reconnect_snapshot, reconnect_claim, reconnect_pair
        if grant_loss or foreground:
            settled_manifest, settled_snapshot, settled_claim, settled_pair, settled_folder, settled_proof = admit_editor_release(
                args.grant_loss_after if grant_loss else args.settled_evidence, history, guest, kind="settled")
        if grant_loss:
            manifest, snapshot, claim, previous = settled_manifest, settled_snapshot, settled_claim, settled_pair
            release = SETTLED_RELEASE
            authority = sha256(f"selected-recipe-grant-loss-v1:{guest}".encode("ascii")).hexdigest()
        if foreground:
            manifest, snapshot, claim, previous, loss_folder, loss_proof = admit_editor_release(
                args.foreground_after, history, guest, kind="grant-loss")
            release = GRANT_LOSS_RELEASE
            authority = sha256(f"selected-recipe-ordinary-apply-v1:{guest}".encode("ascii")).hexdigest()
    else:
        c.need(args.bridge_sha is None, "Bridge identity applies only to isolated editor tests")
    if args.probe_refusal is not None:
        manifest, snapshot, claim = admit_documents_probe_refusal(
            args.probe_refusal, history, claim, guest, previous, pair, args.source_sha)
        release = DOCUMENTS_PROBE_REFUSAL
    spent_path = history / f"settings-retry-spent-{authority}.json"
    c.need(pair[c.TEST] != previous[c.TEST] and (pair[c.APP] == previous[c.APP]) == grant_loss and
           spent_path.is_file() == (readback_only or importing) and
           shutil.disk_usage(root).free >= 12 * 1024**3 + sum(p.stat().st_size for p in paths.values()),
           "Need the exact APK successor, unspent authority and retained-artifact headroom")
    if readback_only or importing:
        loss_manifest = manifest
        apply_pair = pair
        apply_timeout = args.readback_after
        if importing:
            import_release = admit_import_release(args.import_after, history, guest)
            apply_pair = import_release[3]
            apply_timeout = args.ordinary_apply_evidence
        manifest, snapshot, claim, readback_folder, old_observation, foreground_inventory = admit_ordinary_readback(
            apply_timeout, history, guest, apply_pair, previous)
        c.need(json.loads(spent_path.read_bytes()) == dict(folder=readback_folder, operation=None, kind="ordinary-selected-apply",
               operations=[], previous=previous, candidate=apply_pair), "The spent foreground intent does not match")
        release = ORDINARY_APPLY_READBACK_TIMEOUT
        if importing:
            manifest, snapshot, claim, previous, foreground_proof = import_release
            release = ORDINARY_APPLY_RELEASE
            authority = sha256(f"settings-import-first-v1:{guest}".encode("ascii")).hexdigest()
            c.need(not (history / f"settings-retry-spent-{authority}.json").exists() and all(pair[p] != previous[p] for p in pair),
                   "The selected Import requires an unspent admission and an exact successor pair")
    stage = root / "validation/raw/providers/ocr-app-standard-full"
    proof = {p: c.exact_apk(paths[p], pair[p], stage, p == c.TEST) for p in paths}
    c.require_independent_manifests(proof.values())
    purpose = ("settings-import" if importing else "ordinary-apply-readback" if readback_only else "ordinary-selected-apply" if foreground else
               "selected-grant-loss" if grant_loss else "settled-edits" if two_edits else "settings-reconnect")
    prefix = f"picker-adapter-{purpose}-" + uuid.uuid4().hex[:12]
    raw = history / prefix
    raw.mkdir()
    saved = {p: raw / f"{p}.apk" for p in paths}
    if not readback_only:
        for package, path in paths.items():
            shutil.copyfile(path, saved[package])
            c.need(c.sha(saved[package]) == pair[package], "The retained APK changed")
    (raw / f"{prefix}-artifacts.json").write_text(json.dumps(dict(guest=guest, previous=previous, proof=proof, source=args.source_sha,
        immediateRelease=release, protected=protected, applyReadback=prior, bridgeSource=args.bridge_sha), indent=2), encoding="utf-8")
    ns = c.load_allocator(root, guest, raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])
    base = c.run_type(ns, purpose="pristinepage-library-app-tree", operation=purpose,
                      admit_released=lambda record: c.verify_bound_recipe_release(claim, record, manifest, snapshot))

    class ReconnectRun(base):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    runner = ReconnectRun(prefix, None, 0)
    print(f"Runtime evidence: {raw.relative_to(root)}", flush=True)
    try:
        c.wait_for_allocator(runner, lambda: runner.prepare(False, None, False), before_claim=True)
        c.recheck_target(runner, ns)
        c.need(runner.owned()["api"] == 28, "The real Files route is qualified on API 28 only")

        def adb(*a, **kw):
            if readback_only:
                # No APK installation, app launch, instrumentation, picker, or guest write in a post-run continuation.
                grant_probe = (f"set -o pipefail; dumpsys -t 10 activity -a -p {c.APP} | "
                               f"sed -n '/^{c.URI_PERMISSIONS_HEADER}$/,/^----------------/p'")
                c.need(a[0] == "pull" or a[0] == "shell" and (a[1] in {
                    "run-as", "ls", "stat", "head", "cat", "sha256sum", "pidof", "getprop",
                } or a[1:] == ("pm", "list", "packages", c.APP) or a[1:] == (grant_probe,)), "Non-read-only ADB operation")
                if a[:2] == ("shell", "run-as"):
                    c.need(a[2] == c.APP and a[3] in {"ls", "stat", "head", "cat", "sha256sum"}, "Non-read-only private command")
                kw.setdefault("timeout", 25)
            if importing and (a[:2] == ("shell", "sha256sum") or a[:4] == ("shell", "run-as", c.APP, "sha256sum")):
                kw.setdefault("timeout", 25)
            return runner.command([ns["ADB"], "-s", runner.serial, *a], **kw)

        def private(*a):
            return adb("shell", "run-as", c.APP, *a)

        original_files = fixture["inventory"]
        initial_leaf, = (leaf for leaf in original_files if leaf.startswith("generations/"))
        old_marker = (synthetic / initial_leaf).read_text(encoding="ascii")
        settings = "files/library-settings"
        pointer_path = f"{settings}/active-library"

        def preserve_recipe(folder, readback, issuing):
            destination = f"/sdcard/Documents/{folder}"
            operation = readback["generation"]
            marker = f"generations/{operation}.complete"
            catalog = f"catalogs/{operation}.sqlite"
            child = c.read_selected_history_record(lambda *a: adb("shell", *a), f"{destination}/{marker}", 256)
            c.verify_unchanged_settings_destination(adb, destination, original_files | {
                marker: sha256(child.encode("ascii")).hexdigest(), catalog: readback["catalogSha256"]},
                backup_name=f"merge-staging-{operation}")
            captured = c.read_selected_history_record(private, f"files/library-settings-apply-pointer-{folder}", 320)
            attempt = f"files/catalog-recipe-attempts-v1/{operation}"
            receipt = c.read_bound_recipe_evidence(adb, "files", attempt, destination, old_marker, child, readback["catalogSha256"],
                advanced=True, issuing=issuing, captured_pointer=captured)
            spend = c.read_selected_history_record(private, f"files/catalog-revision-spends/{operation}.spent", 1024)
            leaves = set(private("ls", "-A", "-1", attempt).splitlines())
            extras = {"catalog.sqlite", "recipe-edit.intent", "recipe-edit.complete", "recipe-edit.catalog-owner"}
            c.need(receipt == readback["receiptSha256"] and sha256(spend.encode("ascii")).hexdigest() == readback["revisionSpendSha256"]
                   and not adb("shell", "ls", "-A", "-1", f"{destination}/merge-staging-{operation}").strip()
                   and c.verify_library_move_spends(adb, attempt, leaves - extras, {
                       catalog: (int(child.splitlines()[5]), readback["catalogSha256"]),
                       marker: (len(child.encode("ascii")), sha256(child.encode("ascii")).hexdigest()),
                   }) == readback["moveSpends"], "Prior foreground edit evidence changed")

        def preserve():
            c.recheck_target(runner, ns)
            c.verify_unchanged_settings_destination(adb, f"/sdcard/Documents/{protected['folder']}", protected["inventory"])
            preserve_recipe(fixture["folder"], prior, 4)
            if prior_reconnect is not None:
                preserve_recipe(prior_folder, prior_reconnect, 7)
            def preserve_isolated(source, folder, proof, refused=None):
                retained_catalogs = tuple(source.parent / f"{source.parent.name}-settled-catalog-{n}.sqlite"
                                          for n in range(1, len(proof["edits"]) + 1))
                operations = [edit["operation"] for edit in proof["edits"]]
                c.need(verify_selected_edits(runner, adb, private, folder, operations, synthetic,
                    original_files, refused=refused, retained=retained_catalogs) == proof, "Prior isolated editor evidence changed")

            if grant_loss or foreground:
                preserve_isolated(settled_manifest, settled_folder, settled_proof)
            if foreground:
                preserve_isolated(loss_manifest if readback_only or importing else manifest, loss_folder, loss_proof, loss_proof["refusedOperation"])
            if importing:
                preserved = verify_selected_edits(runner, adb, private, readback_folder, [foreground_proof["edits"][0]["operation"]],
                    synthetic, original_files, retained=(manifest.parent / f"{manifest.parent.name}-settled-catalog-1.sqlite",),
                    foreground_inventory=foreground_inventory)
                c.need(preserved == foreground_proof, "The prior foreground archive changed")
            return verify_prior_settings_recovery(adb, original_files, synthetic, recovery_attempt, recovery_readback)

        def starting_pointer():
            pointer = c.read_selected_history_record(private, pointer_path, 320)
            origin = c.read_selected_history_record(private, f"{settings}/default-origin", 320)
            if not advanced:
                c.need(sha256(pointer.encode("ascii")).hexdigest() == prior_boundary["pointer"]["sha256"], "The returned Default pointer changed")
            default_id = c.require_returned_settings_pointer(pointer, origin, 12 if readback_only or importing else 9 if advanced else 6)
            # Return uses the same original Default identity at either activation; authenticate it against the older exact pointer as well.
            if advanced:
                body = f"pristinepage-active-library-v1\n{default_id}\n6\n-\n-\n"
                exact = body + sha256(body.encode("ascii")).hexdigest() + "\n"
                c.need(sha256(exact.encode("ascii")).hexdigest() == prior_boundary["pointer"]["sha256"], "Default origin changed")
            return default_id

        c.require_cold_backup_app(adb)
        c.need(set(adb("shell", "pm", "list", "packages", c.APP).splitlines()) == {f"package:{p}" for p in paths}
               and {p: runner.installed_hash(p) for p in paths} == (pair if readback_only else previous), "Wrong installed predecessor pair")
        fingerprint = adb("shell", "getprop", "ro.build.fingerprint").strip()
        policy = f"android-imagedecoder-v2/api28/{sha256(fingerprint.encode()).hexdigest()[:16]}/srgb-straight-white-exif-v1"
        c.need(policy == fixture["conversion"], "The fixture requires the retained native decoder identity")
        default = starting_pointer()
        preserve()
        before = c.read_app_persisted_grants(adb)
        c.need(before == baseline if advanced else before in (baseline, tuple(sorted((*baseline, former)))),
               "The cold grant inventory is not the exact admitted baseline")
        def verify_foreground(folder, markers, inventory):
            expected_marker, = [leaf.split("/", 1)[1] for leaf in original_files if leaf.startswith("generations/")]
            added = set(markers) - {expected_marker}
            c.need(len(added) == 1 and expected_marker in markers, "Ordinary Apply must publish one child")
            match = re.fullmatch(rf"({c.UUID_TEXT})\.complete", next(iter(added)))
            c.need(match is not None, "Invalid foreground child locator")
            verify_selected_edits(runner, adb, private, folder, [match[1]], synthetic, original_files, foreground_inventory=inventory)
            c.need(c.require_returned_settings_pointer(c.read_selected_history_record(private, pointer_path, 320),
                c.read_selected_history_record(private, f"{settings}/default-origin", 320), 12) == default,
                "Ordinary Apply did not return to the original Default")

        if readback_only:
            markers = adb("shell", "ls", "-A", "-1", f"/sdcard/Documents/{readback_folder}/generations").splitlines()
            c.need(markers == old_observation["generationMarkers"], "The completed generation inventory was changed")
            verify_foreground(readback_folder, markers, foreground_inventory)
            c.need(c.read_app_persisted_grants(adb) == before, "Readback did not preserve baseline grants")
            runner.save(runner.path("outcomes.json"), dict(readbackOnly=True, retainedOutcomeSha256=release,
                passed=[ORDINARY_APPLY_CASE], failed=[], installedSha256=pair), durable=True)
            print("One completed foreground Apply independently verified; no writer replay.", flush=True)
            return False
        folder = "PristinePage-tree-" + uuid.uuid4().hex[:12]
        new_operation = None if foreground else str(uuid.uuid4())
        operations = (new_operation, str(uuid.uuid4())) if isolated_editor else (new_operation,)
        new_destination = f"/sdcard/Documents/{folder}"
        parent = require_guest_documents(adb)
        settings_names = private("ls", "-A", "-1", settings).splitlines()
        c.need(not any(n.startswith(".active-library-") and n.endswith(".pending") for n in settings_names)
               and (foreground or (new_operation not in private("ls", "-A", "-1", "files/catalog-recipe-attempts-v1").splitlines()
                   and f"{new_operation}.spent" not in private("ls", "-A", "-1", "files/catalog-revision-spends").splitlines())),
               "A pointer stage or the new operation ID is already occupied")
        if isolated_editor:
            scope = f"library-selected-editor-{new_operation}"
            c.need(scope not in private("ls", "-A", "-1", "files").splitlines(), "The isolated two-edit scope already exists")
        if importing:
            c.need("library-selected-merge-v1" not in private("ls", "-A", "-1", "files").splitlines(),
                   "An earlier ordinary Import attempt was retained")
        elif foreground:
            def names(leaf, optional=False):
                if optional and leaf not in private("ls", "-A", "-1", "files").splitlines():
                    return set()
                return set(private("ls", "-A", "-1", f"files/{leaf}").splitlines())
            foreground_inventory = (names("catalog-recipe-attempts-v1"), names("catalog-recipe-acknowledged-v1", True),
                                    names("catalog-revision-spends"))
            c.need(len(foreground_inventory[0]) < 4 and len(foreground_inventory[1]) < 128 and
                   f"library-settings-apply-pointer-{folder}" not in private("ls", "-A", "-1", "files").splitlines(),
                   "No fresh foreground archive slot or pointer capture")
        c.recheck_target(runner, ns)
        c.spend_settings_retry(history, authority, dict(folder=folder, operation=new_operation,
            kind=purpose,
            operations=() if foreground else operations, previous=previous, candidate=pair))
        former_args = ("-e", "librarySettingsSecondPriorFolder", fixture["folder"]) if former in before else ()
        terminated = False
        try:
            for package, apk in saved.items():
                c.recheck_target(runner, ns)
                installed = runner.installed_hash(package)
                c.need(installed == previous[package], "The installed predecessor changed before update")
                flags = c.install_flags(package, installed, pair[package], previous[c.TEST], previous[c.APP])
                if flags is None:
                    c.need(grant_loss and package == c.APP and c.sha(apk) == installed, "Wrong retained app")
                    continue
                c.need(c.sha(apk) == pair[package] and adb("install", *flags, "--no-streaming", apk, timeout=130).strip().splitlines()[-1:] == ["Success"]
                       and runner.installed_hash(package) == pair[package], "Could not install the exact Reconnect APK")
            c.need(adb("shell", "pm", "list", "instrumentation", c.APP).splitlines() ==
                   [f"instrumentation:{c.RUNNER} (target={c.APP})"], "The instrumentation target changed")
            c.require_cold_backup_app(adb)
            c.need(starting_pointer() == default and c.read_app_persisted_grants(adb) == before, "Installation changed the baseline")
            c.need(require_guest_documents(adb) == parent, "The guest-local Documents parent changed")
            if importing:
                with TemporaryDirectory(prefix="pristinepage-settings-import-", dir=Path(os.environ["LOCALAPPDATA"]) / "Temp/opencode") as temporary:
                    host_incoming = Path(temporary) / "incoming"
                    received = make_fixture(host_incoming, with_scan=True, alternate_scan=True, conversion=fixture["conversion"])
                    incoming_marker, = (n for n in received if n.startswith("generations/"))
                    source = (host_incoming / incoming_marker).read_text(encoding="ascii")
                    source_history = import_recipe_history(host_incoming / f"catalogs/{source.splitlines()[2]}.sqlite")
                    c.stage_independent_fixture_pair(adb, new_destination, folder, ((synthetic, original_files), (host_incoming, received)),
                        lambda: c.recheck_target(runner, ns))
                c.need(not Path(temporary).exists(), "The owned Import fixture did not clean up")
                case = IMPORT_CASE
                options = ("-e", "librarySettingsPriorFolder", protected["folder"])
            elif isolated_editor:
                c.stage_independent_fixture_pair(adb, new_destination, folder, ((synthetic, original_files),) * 2,
                    lambda: c.recheck_target(runner, ns))
                case = GRANT_LOSS_CASE if grant_loss else SETTLED_CASE
                options = ("-e", "librarySelectedSecondOperation", operations[1])
            else:
                c.stage_synthetic_files(adb, synthetic, new_destination, original_files)
                case = ORDINARY_APPLY_CASE if foreground else CASE
                mode = "ordinary-apply" if foreground else "reconnect-edit"
                options = ("-e", "librarySettingsOpenFixture", mode, "-e", "librarySettingsPriorFolder", protected["folder"],
                           *former_args, "-e", "librarySettingsExactHint", "true")
            output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", case,
                         "-e", "libraryFixtureFolder", folder, *options,
                         *(() if foreground else ("-e", "librarySelectedAppendOperation", new_operation)), c.RUNNER, timeout=260)
            runner.path("instrumentation.txt").write_text(output, encoding="utf-8")
            passed, failed = c.read_results(output, (case,))
            terminated = True
        finally:
            def checked(observe):
                c.recheck_target(runner, ns)
                return observe()

            observations = dict(
                appSha256=lambda: runner.installed_hash(c.APP),
                testSha256=lambda: runner.installed_hash(c.TEST),
                pointer=lambda: c.read_selected_history_record(private, pointer_path, 320).splitlines()[2],
                generationMarkers=lambda: adb("shell", "ls", "-A", "-1", f"{new_destination}/{c.independent_fixture_children(folder)[0]}/generations"
                    if isolated_editor or importing else f"{new_destination}/generations").splitlines(),
                priorUnchanged=preserve,
                grantUnchanged=lambda: c.read_app_persisted_grants(adb) == before)
            observed = c.collect_settings_apply_boundary(terminated, {
                name: lambda observe=observe: checked(observe) for name, observe in observations.items()
            })
            runner.save(runner.path("reconnect-boundary.json"), observed, durable=True)
        if not failed:
            c.need(not observed["observationErrors"] and observed["priorUnchanged"] and observed["grantUnchanged"]
                   and observed["appSha256"] == pair[c.APP] and observed["testSha256"] == pair[c.TEST],
                   "The Reconnect case did not preserve the exact starting grant and fixtures")
            c.recheck_target(runner, ns)
            if importing:
                verify_settings_import(runner, adb, private, folder, synthetic, original_files, source, source_history, received, default)
            elif isolated_editor:
                c.need(starting_pointer() == default, "The isolated witness changed the ordinary selection")
                verify_selected_edits(runner, adb, private, folder, operations[:1] if grant_loss else operations,
                                      synthetic, original_files, refused=operations[1] if grant_loss else None)
            elif foreground:
                verify_foreground(folder, observed["generationMarkers"], foreground_inventory)
            else:
                c.verify_settings_apply_destination(runner, adb, new_destination, synthetic, original_files, default,
                                                    issuing=7, expected_operation=new_operation)
        runner.save(runner.path("outcomes.json"), dict(passed=passed, failed=failed, installedSha256=pair), durable=True)
        print(f"{purpose}: {len(passed)} passed, {len(failed)} failed.", flush=True)
        return bool(failed)
    finally:
        if runner.claimed:
            c.close_owned(runner)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    for arg in ("app_sha", "test_sha", "source_sha"):
        parser.add_argument(arg)
    for arg in ("apply", "original", "recovery"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("--probe-refusal", type=Path, help="Exact pre-install Documents probe refusal; never retry after a mutation")
    parser.add_argument("--settled-after", type=Path, help="Exact released Reconnect witness; uses a distinct isolated two-edit case")
    parser.add_argument("--grant-loss-after", type=Path, help="Exact released two-edit witness for the distinct write-grant loss case")
    parser.add_argument("--foreground-after", type=Path, help="Exact released grant-loss witness for fresh ordinary foreground Apply")
    parser.add_argument("--readback-after", type=Path, help="Read only after the exact completed foreground instrumentation and timed-out host check")
    parser.add_argument("--import-after", type=Path, help="Exact released ordinary Apply readback before a distinct selected Import")
    parser.add_argument("--ordinary-apply-evidence", type=Path, help="Exact completed foreground Apply runtime for the Import successor")
    parser.add_argument("--settled-evidence", type=Path, help="Prior two-edit evidence protected by the ordinary foreground case")
    parser.add_argument("--reconnect-evidence", type=Path, help="Prior Reconnect evidence protected by the grant-loss case")
    parser.add_argument("--bridge-sha", help="Exact built debug bridge source identity for the two-edit case")
    raise SystemExit(run(parser.parse_args()))
