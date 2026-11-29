"""One API 28 guest for recipe death and cold Reconnect, with an optional isolated Move witness."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.

from argparse import ArgumentParser
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from urllib.parse import quote
from uuid import uuid4

from retain_test_apk import retain_apk
from run_settings_reconnect_ldplayer import checks as c, import_recipe_history, require_guest_documents, verify_selected_edits


INSTALL_TIMEOUT_RELEASE = "7ae6797dcce8f44374c41d755946951a03583ab67401fca88856d5a67f55b1d8"
INSTALL_PROBE_RELEASE = "6086dbddfce02c154c5d60fbdede9954571808d4085ec9c308c1ccc693e54745"
INSTALL_HELP_RELEASE = "830b4932793115ff8afba9ba12b0cb59b1b765d6531230365dce956999190d0f"
RECIPE_DEATH_RELEASE = "bd09e336735b0d21fd0965f21d5268bef1c6e5715bba0c1cdf6641c721c2574f"
COLD_RECIPE_REFUSAL = "3bf0d587dd29444d6090d975240287b1581218b83cc9a108d10ea70444783bf6"
GUEST_PURPOSE = "pristinepage-library-app-tree"
PROCESS_DIAGNOSTIC_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsInstrumentedProcessWithoutOpeningTheLibrary"


def require_local_transport(record):
    config = Path(record["installation"]) / "vms/config" / f"leidian{record['index']}.config"
    c.need(config.resolve(strict=True) == config and 0 < config.stat().st_size <= 64 * 1024,
           "The retained stopped guest config is not admitted")
    settings = json.loads(config.read_bytes())
    c.need(settings.get("statusSettings.playerName") == record["name"] and settings.get("basicSettings.adbDebug") == 1,
           "The retained stopped guest no longer has its exact local-only transport")


def require_build_receipt(receipt, source, pair):
    c.need(0 < len(receipt) <= 65536 and json.loads(receipt) == dict(source=source, sha256=pair),
           "The retained exact build receipt does not bind this source and APK pair")


def require_headless_test_successor(prior, candidate):
    c.need(set(prior) == set(candidate) == {c.APP, c.TEST} and candidate[c.APP] == prior[c.APP] and
           candidate[c.TEST] != prior[c.TEST], "The headless witness may replace only the exact prior test APK")


def require_released_slot(coordinator):
    """Read-only preflight; the shared allocator rechecks all of this under its lock."""
    slot = json.loads((coordinator / "allocation-owner.json").read_bytes())
    c.need(slot["state"] == "released", "Shared allocation slot is not released")
    for path in coordinator.glob("*.json"):
        record = json.loads(path.read_bytes())
        c.need(not record.get("reservedKiB", 0) and record.get("state") not in
               {"provisioning", "launching", "shutdown_failed", "launch_failed"}, "An unresolved shared claim exists")


def require_fresh_admission(receipt, slot, *, source, guest, include_move, rows):
    """Bind the coordinator's reuse-first decision to the current clean candidate, batch and pool."""
    c.need(slot.get("state") == "released" and re.fullmatch(c.UUID_TEXT, slot.get("generation", "")),
           "The reviewed fresh admission requires the exact released allocator generation")
    current = sha256(json.dumps(rows, separators=(",", ":"), sort_keys=True).encode("ascii")).hexdigest()
    c.need(receipt == dict(decision="no-compatible-released-guest", source=source, guest=guest, includeMove=include_move,
                           releasedGeneration=slot["generation"], inventorySha256=current),
           "No exact coordinator reuse-first decision for the current pool and batch")


def require_initial_install_timeout(trace, prefix, retained):
    scoped = [row for row in trace if row["argv"][:3] == prefix]
    probe = ["shell", "pm", "list", "packages", c.APP]
    empty = [i for i, row in enumerate(scoped) if row["argv"][3:] == probe and row.get("exit") == 0 and row.get("stdout") == ""]
    targets = [i for i, row in enumerate(scoped) if row["argv"][3:] == ["install", str(retained)]
               and row.get("exit") is None and row.get("timeout") == 120]
    c.need(len(empty) == len(targets) == 1 and empty[0] < targets[0] == len(scoped) - 1
           and all(not {"install", "instrument", "push", "mkdir", "rm", "force-stop"}.intersection(row["argv"])
                   for row in trace if row is not scoped[targets[0]]), "Not the exact pre-writer install timeout")


def admit_install_timeout(manifest, parent, source, pair, guest, include_move):
    raw = manifest.parent
    c.need(manifest.resolve(strict=True) == manifest and raw.parent == parent
           and manifest.name == f"{raw.name}-final-manifest.json", "Unexpected retained install timeout path")
    anchor = c.settings_run_anchors(raw, INSTALL_TIMEOUT_RELEASE)
    claim, artifacts, shutdown = (json.loads(anchor(name)) for name in ("claim.json", "artifacts.json", "shutdown.json"))
    proof = json.loads(manifest.read_bytes())
    stopped = proof["recordSnapshot"]
    c.need(source == artifacts["source"] and include_move is artifacts["includeMove"] and guest == claim["name"] == stopped["name"]
           and claim["purpose"] == GUEST_PURPOSE and claim["api"] == 28 and proof["generation"] == claim["generation"] == shutdown["generation"]
           and shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False
           and shutdown["originalProcesses"] == claim["runtime_processes"] and {p: pinfo["sha256"] for p, pinfo in artifacts["proof"].items()} == pair,
           "The retained release does not bind this guest, build and batch")
    retained = raw / f"{c.APP}.apk"
    require_initial_install_timeout([json.loads(line) for line in anchor("commands.jsonl").splitlines()],
                                    [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]], retained)
    return claim, stopped


INSTALLER_PROBE = ["shell", "dumpsys", "-t", "10", "package", "installs"]
INSTALLER_HELP = ["shell", "cmd", "package", "help"]


def require_idle_installer(adb):
    output = adb(*INSTALLER_PROBE)
    # Android 9 retains active install sessions across boot. A missing header or truncated/different dump is not absence.
    envelope = re.fullmatch(r"\s*Active install sessions:[ \t]*\n([\s\S]*?)^Historical install sessions:[ \t]*\n[\s\S]*?"
                            r"^Legacy install sessions:[ \t]*\n[ \t]*\{\}[ \t]*\s*", output, re.MULTILINE)
    error = "Cannot prove that the prior APK install session ended"
    c.need(len(output) <= 256 * 1024 and envelope and all(output.count(f"{kind} install sessions:") == 1
           for kind in ("Active", "Historical", "Legacy")), error)
    active = envelope[1].strip("\n")
    if not active.strip():
        return
    # The exact image may have one System UID CoreService update staged. Its owner, flags and payload extent cannot be the timed-out ADB APK.
    session = re.fullmatch(r"  Session ([1-9][0-9]*):\n((?:    [^\n]+\n)+)\s*", active + "\n")
    c.need(session and re.search(r"(?m)^    userId=0 mOriginalInstallerUid=1000 mInstallerPackageName=com\.android\.coreservice mInstallerUid=1000 *$",
                                 session[2])
           and re.search(r"(?m)^    mode=1 installFlags=0x12 installLocation=1 sizeBytes=12698527 appPackageName=null appIcon=false appLabel=null *$",
                         session[2])
           and re.search(rf"(?m)^    createdMillis=[0-9]+ stageDir=/data/app/vmdl{session[1]}\.tmp stageCid=null *$", session[2])
           and all(session[2].count(field) == 1 for field in ("mInstallerUid=", "appPackageName=", "installFlags=", "stageDir=")), error)


def require_no_replace_install(adb):
    # API 28 can print the complete help and exit -1 (ADB exposes this as 255).
    output = adb(*INSTALLER_HELP, allowed=(0, 255))
    c.need(output.startswith("Package manager (package) commands:\n") and
           re.search(r"(?m)^[ \t]*-R: disallow replacement of existing application[ \t]*$", output),
           "The guest does not confirm a no-replace install mode")


def admit_install_probe_refusal(manifest, parent, pair, guest, prior, initial_manifest, *, help_only=False):
    raw = manifest.parent
    c.need(manifest.resolve(strict=True) == manifest and raw.parent == parent
           and manifest.name == f"{raw.name}-final-manifest.json", "Unexpected installer probe refusal location")
    anchor = c.settings_run_anchors(raw, INSTALL_HELP_RELEASE if help_only else INSTALL_PROBE_RELEASE)
    claim, artifacts, shutdown = (json.loads(anchor(name)) for name in ("claim.json", "artifacts.json", "shutdown.json"))
    proof = json.loads(manifest.read_bytes())
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    scoped = [row for row in trace if row["argv"][1:3] == ["-s", claim["serial"]]]
    terminal = [(INSTALLER_PROBE, 0)] + ([(INSTALLER_HELP, 255)] if help_only else [])
    c.need(claim["name"] == guest and claim["index"] == prior["index"] and claim["created"] == prior["created"]
           and claim["ownership_history"][-1]["generation"] == prior["generation"] and artifacts["resumeInstallTimeout"] is True
           and artifacts["admissionSha256"] == c.sha(initial_manifest)
           and {name: value["sha256"] for name, value in artifacts["proof"].items()} == pair
           and claim["generation"] == shutdown["generation"] == proof["generation"]
           and shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False
           and shutdown["originalProcesses"] == claim["runtime_processes"]
           and [(row["argv"][3:], row.get("exit")) for row in scoped[-len(terminal):]] == terminal
           and all(not {"install", "instrument", "push", "mkdir", "rm", "force-stop"}.intersection(row["argv"]) for row in trace),
           "No exact ended pre-install probe refusal")
    require_idle_installer(lambda *_: scoped[-len(terminal)]["stdout"])
    if help_only:
        require_no_replace_install(lambda *_, **kw: scoped[-1]["stdout"])
    return claim, proof["recordSnapshot"]


def install_exact_absent_pair(adb, installed_hash, artifacts, require_target, *, reconcile=False):
    def installed():
        actual = adb("shell", "pm", "list", "packages", c.APP).splitlines()
        mapped = {f"package:{package}": package for package in artifacts}
        c.need(len(actual) == len(set(actual)) and set(actual) <= mapped.keys(), "Unknown PristinePage package inventory")
        return {mapped[name] for name in actual}

    require_target()
    present = installed()
    c.need(not present or (reconcile and present == {c.APP}), "Unexpected already installed app or test package")
    for package, (apk, digest) in artifacts.items():
        require_target()
        c.need(installed() == present and c.sha(apk) == digest, "Package inventory or retained APK changed before install")
        if package not in present:
            flags = ["-t"] if package == c.TEST else []
            # Android 9 accepts -R for explicit no-replace; push then install is the witnessed Files transport.
            c.need(adb("install", *flags, "-R", "--no-streaming", apk, timeout=130).strip().splitlines()[-1:] == ["Success"],
                   "Exact non-streaming package install failed")
            present.add(package)
        c.need(installed_hash(package) == digest, "Installed package digest changed")
    require_target()
    c.need(installed() == set(artifacts), "The exact package pair is not installed")


def ensure_guest_documents(adb):
    probe = ('test -d /sdcard && if test ! -e /sdcard/Documents && test ! -L /sdcard/Documents; '
             'then echo absent; elif test -d /sdcard/Documents && test ! -L /sdcard/Documents; '
             'then echo present; else exit 71; fi')
    state = adb("shell", probe).strip()
    c.need(state in {"absent", "present"}, "The guest-local Documents parent is uncertain")
    if state == "absent":
        adb("shell", "mkdir", "/sdcard/Documents")
    return require_guest_documents(adb)


def await_writer_exit(adb, pid, timeout=12):
    deadline = time.monotonic() + timeout

    def probe(*args, **options):
        remaining = deadline - time.monotonic()
        c.need(remaining >= 0.5, "Writer absence not established within the budget; preserve for a read-only continuation")
        return adb(*args, timeout=min(3, remaining), **options)

    while True:
        try:
            c.require_selected_cold_process(probe, pid)
            return
        except RuntimeError as refusal:
            if not str(refusal).endswith(("(package-present)", "(writer-pid-present)")) or time.monotonic() >= deadline:
                raise
            time.sleep(min(0.5, max(0.0, deadline - time.monotonic())))


def read_headless_diagnostic_death(output, challenge):
    error = "Missing exact no-library diagnostic checkpoint and ensuing Android process crash"
    fields = c.read_deliberate_process_death(output, PROCESS_DIAGNOSTIC_CASE, "75", error)
    c.need(re.fullmatch(c.UUID_TEXT, challenge) and set(fields) == {"diagnosticChallenge", "diagnosticPid"} and
           fields["diagnosticChallenge"] == challenge and re.fullmatch(r"[1-9][0-9]{0,8}", fields["diagnosticPid"]), error)
    return fields["diagnosticPid"]


def await_writer_exit_with_evidence(run, adb, pid, require_boot, evidence):
    """Record why a checked cold launch was withheld; do not stop any package or admit the launch here."""
    try:
        await_writer_exit(adb, pid)
    except (RuntimeError, subprocess.TimeoutExpired) as failure:
        try:
            require_boot()
            observed = c.observe_selected_writer_processes(adb, pid)
            require_boot()
            run.save(run.path(evidence), dict(observed, coldLaunchAdmitted=False), durable=True)
        except Exception as observation:
            failure.add_note(f"Scoped process classification unavailable: {observation}")
        raise


def require_recipe_death_handoff(trace, prefix, output):
    writers = [i for i, row in enumerate(trace) if "instrument" in row["argv"]]
    c.need(len(writers) == 1, "A cold handoff requires exactly one prior instrumentation launch")
    index = writers[0]
    writer = trace[index]
    c.need(writer["argv"][:6] == [*prefix, "shell", "am", "instrument"] and c.RECIPE_DEATH_CASE in writer["argv"]
           and c.RECIPE_COLD_CASE not in writer["argv"] and writer.get("exit") == 0 and writer.get("stdout") == output
           and all(not {"install", "push", "mkdir", "rm", "force-stop"}.intersection(row["argv"]) for row in trace[index + 1:]),
           "The retained writer handoff is not exact")


def grant_fingerprint(inventory):
    uris = {uri: mode for uri, _, _, mode in inventory}
    c.need(len(uris) == len(inventory) and all(mode in (1, 2, 3) and uri.isascii() for uri, mode in uris.items()),
           "Unexpected exact starting grant inventory")
    records = (f"{len(uri)}:{uri}:{str(bool(mode & 1)).lower()}:{str(bool(mode & 2)).lower()}\n"
               for uri, mode in sorted(uris.items()))
    return sha256("".join(records).encode("ascii")).hexdigest()


def retained_recipe_spends(storage, *, first_on_boot, released_from=None):
    lane = "first-on-boot" if first_on_boot else "retained-app"
    if released_from is not None:
        c.need(first_on_boot and re.fullmatch(r"[a-f0-9]{64}", released_from),
               "The new first-on-boot admission requires an exact verified release")
        lane += "-" + released_from
    labels = tuple(f"isolated-recipe-{phase}-{lane}-v1" for phase in ("writer", "reader"))
    c.need(not any((storage / f"settings-retry-spent-{label}.json").exists() for label in labels),
           "The retained recipe admission is spent")
    return labels


def exercise(run, ns, fixture, inventory, folder, operation, adb, *, retained_writer=None, baseline=(), require_boot=None,
             retained_pointer=None, first_on_boot=False, released_from=None, before_writer=lambda: None):
    guest_root = f"/sdcard/Documents/{folder}"

    def private(*args):
        return adb("shell", "run-as", c.APP, *args)

    def require_ordinary_selection():
        if retained_pointer is not None:
            c.need(c.read_stable_move_leaf(private, "files/library-settings/active-library", 320) == retained_pointer,
                   "The retained ordinary Default pointer changed")
        elif "files" in private("ls", "-A", "-1", ".").splitlines():
            c.need("library-settings" not in private("ls", "-A", "-1", "files").splitlines(), "Unexpected ordinary selection")

    c.recheck_target(run, ns)
    require_ordinary_selection()
    c.need(not first_on_boot or retained_pointer is not None, "The first-on-boot recipe requires an exact retained selection")
    c.need(released_from is None or first_on_boot, "The exact verified release is only for a first-on-boot recipe")
    if retained_pointer is not None:
        c.need(retained_writer is None and require_boot is not None and len(baseline) < 8 and
               c.default_settings_pointer_id(retained_pointer[0], 1), "The retained recipe requires a qualified Default and a spare grant slot")
        writer_spend, reader_spend = retained_recipe_spends(run.raw.parent, first_on_boot=first_on_boot, released_from=released_from)
    else:
        writer_spend = "recipe-writer-death-headless-v2" if require_boot else "recipe-writer-death-v1"
        reader_spend = "recipe-cold-headless-v2" if require_boot else "recipe-cold-reconnect-v1"

    docs = require_guest_documents(adb)
    if retained_writer is None:
        c.require_cold_backup_app(adb)
        c.need(c.read_app_persisted_grants(adb) == baseline, "The exact starting grants changed")
        if require_boot is not None:
            require_boot()
            c.require_selected_cold_process(adb, None)
        c.stage_independent_fixture_pair(adb, guest_root, folder, [(fixture, inventory)] * 2,
            lambda: c.need(require_guest_documents(adb) == docs, "The guest Documents parent changed"))
    left, right = [f"{guest_root}/{name}" for name in c.independent_fixture_children(folder)]

    read = c.read_selected_history_record
    scope = f"files/library-recipe-death-{operation}"
    attempt = f"{scope}/catalog-recipe-attempts-v1/{operation}"
    original_marker, = (leaf for leaf in inventory if leaf.startswith("generations/"))
    previous = (fixture / original_marker).read_text(encoding="ascii")
    pointer_path = f"{scope}/library-settings/active-library"
    marker = f"generations/{operation}.complete"
    catalog = f"catalogs/{operation}.sqlite"
    stage = f"merge-staging-{operation}"

    def node(destination, leaf):
        raw = adb("shell", "stat", "-c", "%d:%i:%s:%Y:%Z", f"{destination}/{leaf}").strip()
        c.need(re.fullmatch(r"[0-9]+:[1-9][0-9]*:[0-9]+:[0-9]+:[0-9]+", raw), "Missing provider file identity")
        return raw

    fixture_nodes = {(root, leaf): node(root, leaf) for root in (left, right) for leaf in sorted(inventory)}

    def observe_publication():
        child = read(lambda *args: adb("shell", *args), f"{left}/{marker}", 256)
        fields, old = child.splitlines(), previous.splitlines()
        c.need(len(fields) == 7 and fields[:5] == [old[0], old[1], operation, old[2], old[4]]
               and re.fullmatch(r"[1-9][0-9]{0,6}", fields[5]) and int(fields[5]) <= 2 * 1024 * 1024
               and re.fullmatch(r"[a-f0-9]{64}", fields[6]), "Unexpected recipe publication")
        marker_sha = sha256(child.encode("ascii")).hexdigest()
        c.verify_unchanged_settings_destination(adb, left, inventory | {marker: marker_sha, catalog: fields[6]}, extra_names=(stage,))
        c.verify_unchanged_settings_destination(adb, right, inventory)
        c.need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage}").strip(), "Recipe provider stage is not empty")
        c.need(all(node(root, leaf) == identity for (root, leaf), identity in fixture_nodes.items()), "A preserved fixture file was replaced or rewritten")
        nodes = [node(left, leaf) for leaf in (marker, catalog)]
        c.need(nodes[1].split(":")[2] == fields[5], "The actual recipe catalog extent does not match its marker")
        return child, fields[6], nodes

    c.recheck_target(run, ns)
    if retained_writer is not None:
        pid, _, _ = c.read_recipe_writer_death(retained_writer, operation)
        c.require_selected_cold_process(adb, pid)
    require_ordinary_selection()
    if retained_writer is None:
        c.require_cold_backup_app(adb)
        c.need(c.read_app_persisted_grants(adb) == baseline, "The exact starting grants changed")
        if require_boot is not None:
            require_boot()
            c.require_selected_cold_process(adb, None)
        before_writer()
        # The invocation is permanently spent even if the writer's device response is lost.
        c.spend_settings_retry(run.raw.parent, writer_spend,
                               dict(operation=operation, folder=folder, generation=run.generation))
        run.save(run.path("recipe-death-attempt.json"), {"operation": operation, "folder": folder}, durable=True)
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.RECIPE_DEATH_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation, c.RUNNER,
                     timeout=180, allowed=(0, 1))
        run.path("recipe-death-instrumentation.txt").write_text(output, encoding="utf-8")
    else:
        output = retained_writer
    pid, pointer_hash, initial_grant_hash = c.read_recipe_writer_death(output, operation)
    c.need(initial_grant_hash == grant_fingerprint(baseline), "The writer did not start with the verified grant inventory")
    c.recheck_target(run, ns)
    if retained_writer is None:
        if require_boot is None:
            await_writer_exit(adb, pid)
        else:
            await_writer_exit_with_evidence(run, adb, pid, require_boot, "recipe-death-process-refusal.json")
    else:
        c.require_selected_cold_process(adb, pid)
    child, digest, nodes = observe_publication()
    pointer = read(private, pointer_path, 320)
    c.need(sha256(pointer.encode("ascii")).hexdigest() == pointer_hash, "The writer process already changed its pointer")
    grants = c.read_app_persisted_grants(adb)
    granting = sorted(set(grants) - set(baseline))
    c.need(set(baseline) <= set(grants) and len(granting) == 1 and granting[0][1:] == (True, "com.android.externalstorage", 3),
           "Cold Reconnect needs exactly the synthetic writable grant")
    c.require_bound_recipe_grant_destination(granting[0][0], left)
    c.read_bound_recipe_evidence(adb, scope, attempt, left, previous, child, digest, captured_pointer=pointer)
    grant_id = pointer.splitlines()[3]
    grant = read(private, f"{scope}/library-settings/folder-grants/{grant_id}", 4352)
    c.need(grant.splitlines()[3] == granting[0][0], "The persisted grant is not the exact recorded grant URI")
    revision_spend = f"{scope}/catalog-revision-spends/{operation}.spent"
    prior_spend = read(private, revision_spend, 1024)
    c.need(prior_spend == "pristinepage-catalog-revision-spent-v1\n" + previous + child, "The exact revision was not durably spent")
    expected_records = {"recipe-edit.intent", "recipe-edit.complete"}
    expected_records.update({sha256(leaf.encode("ascii")).hexdigest() + ".spent" for leaf in (marker, catalog)})

    def private_records(directory):
        return {leaf: read(private, f"{directory}/{leaf}", 1024) for leaf in sorted(expected_records)}

    retained_records = private_records(attempt)
    catalog_size = int(child.splitlines()[5])
    private_catalog = [private("stat", "-c", "%d:%i:%h:%s", f"{attempt}/{leaf}").strip()
                       for leaf in ("catalog.sqlite", "recipe-edit.catalog-owner")]
    c.need(private_catalog[0] == private_catalog[1] and re.fullmatch(rf"[0-9]+:[1-9][0-9]*:2:{catalog_size}", private_catalog[0]),
           "The exact two-link private recipe catalog is unavailable")
    for leaf, size, fingerprint in ((marker, len(child.encode("ascii")), sha256(child.encode("ascii")).hexdigest()),
                                     (catalog, catalog_size, digest)):
        key = sha256(leaf.encode("ascii")).hexdigest()
        c.verify_library_move_spend(retained_records[f"{key}.spent"], key, size, fingerprint)
    run.save(run.path("recipe-death-pre-reconnect.json"), {"pid": pid, "pointerSha256": pointer_hash,
             "catalogSha256": digest, "publishedNodes": nodes,
             "retainedRecordHashes": {leaf: sha256(value.encode("ascii")).hexdigest() for leaf, value in retained_records.items()},
             "revisionSpendSha256": sha256(prior_spend.encode("ascii")).hexdigest()}, durable=True)
    c.recheck_target(run, ns)
    if require_boot is not None:
        require_boot()
    c.require_selected_cold_process(adb, pid)
    require_ordinary_selection()
    c.spend_settings_retry(run.raw.parent, reader_spend,
                           dict(operation=operation, folder=folder, generation=run.generation))
    try:
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.RECIPE_COLD_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation,
                     "-e", "libraryRecipeDeathPreviousPid", pid, "-e", "libraryRecipeDeathPointer", pointer_hash,
                     "-e", "libraryRecipeDeathGrantInventory", initial_grant_hash, c.RUNNER, timeout=90)
        run.path("recipe-death-reconnect-instrumentation.txt").write_text(output, encoding="utf-8")
        c.need(c.read_results(output, (c.RECIPE_COLD_CASE,)) == ([c.RECIPE_COLD_CASE], []), "Cold recipe Reconnect did not pass")
    except Exception as failure:
        verification = dict(publicationMatches="unknown", grantMatchesStartingInventory="unknown", replayPermitted=False)
        try:
            c.recheck_target(run, ns)
            if require_boot is not None:
                require_boot()
            c.require_selected_cold_process(adb, pid)
            verification["publicationMatches"] = observe_publication() == (child, digest, nodes)
            verification["grantMatchesStartingInventory"] = c.read_app_persisted_grants(adb) == baseline
        except Exception as observation:
            failure.add_note(f"Read-only preservation could not be confirmed: {observation}")
        run.save(run.path("recipe-death-reconnect-refusal.json"), verification, durable=True)
        raise
    c.recheck_target(run, ns)
    if require_boot is not None:
        require_boot()
    await_writer_exit(adb, pid)
    c.need(observe_publication() == (child, digest, nodes), "Reconnect republished or replaced the recipe")
    archived = f"{scope}/catalog-recipe-acknowledged-v1/{operation}"
    c.need(private_records(archived) == retained_records and read(private, revision_spend, 1024) == prior_spend,
           "Cold Reconnect replaced prior private write evidence")
    c.need(c.read_app_persisted_grants(adb) == baseline, "Cold recipe witness changed the starting grant inventory")
    require_ordinary_selection()
    return verify_selected_edits(run, adb, private, folder, [operation], fixture, inventory, cold_recipe_writer=True)


MOVE_SPEND = "move-writer-death-v1"
RETAINED_MOVE_SPEND = "isolated-move-writer-retained-app-v1"
RETAINED_MOVE_RECOVERY = "isolated-move-reader-retained-app-v1"


def exercise_move(run, adb, folder, fixtures, *, require_target, starting_grants=(), expected_boot=None, retained_pointer=None):
    """One spent writer, then at most one independently gated private recovery phase on that same guest."""
    c.need(len(starting_grants) <= 6, "The cold Move readback needs two spare grant slots")
    retained = retained_pointer is not None
    writer_admission = RETAINED_MOVE_SPEND if retained else MOVE_SPEND
    c.need(not (run.raw.parent / f"settings-retry-spent-{writer_admission}.json").exists(), "The Move writer admission is already spent")
    if retained:
        c.need(expected_boot is not None and c.default_settings_pointer_id(retained_pointer[0], 1) and
               not (run.raw.parent / f"settings-retry-spent-{RETAINED_MOVE_RECOVERY}.json").exists(),
               "The isolated Move needs a verified retained Default pointer and unspent cold read")
    (source_fixture, source_files), (destination_fixture, destination_files) = fixtures
    parent = f"/sdcard/Documents/{folder}"
    source_name, destination_name = c.independent_fixture_children(folder)
    scope = f"library-move-death-{folder}"

    def private(*args):
        return adb("shell", "run-as", c.APP, *args)

    def read_boot():
        observed = adb("shell", "settings", "get", "global", "boot_count").strip()
        c.need(re.fullmatch(r"[1-9][0-9]{0,9}", observed) and int(observed) <= 2**31 - 1,
               "Cannot observe a positive Android boot count")
        return int(observed)

    def ordinary_selection_preserved():
        if retained:
            return c.read_stable_move_leaf(private, "files/library-settings/active-library", 320) == retained_pointer
        return "library-settings" not in private("ls", "-A", "-1", "files").splitlines()

    def require_grants():
        all_grants = set(c.read_app_persisted_grants(adb))
        actual = sorted(all_grants - set(starting_grants))
        c.need(set(starting_grants) <= all_grants and len(actual) == 2 and all(entry[1:] == (True, "com.android.externalstorage", 3) for entry in actual),
               "Move recovery requires exactly the two writable synthetic grants")
        selected = []
        for name in (source_name, destination_name):
            child = f"{folder}/{name}"
            expected = {"content://com.android.externalstorage.documents/tree/" + quote(doc, safe="")
                        for doc in (f"home:{child}", f"primary:Documents/{child}")}
            matching = [entry[0] for entry in actual if entry[0] in expected]
            c.need(len(matching) == 1, "A persisted grant did not identify the exact selected Move child")
            selected.extend(matching)
        return tuple(selected)

    require_target()
    c.require_cold_backup_app(adb)
    boot = read_boot()
    c.need(expected_boot is None or expected_boot == boot, "The Android boot changed before the Move batch")
    docs = require_guest_documents(adb)
    starting_files = set(private("ls", "-A", "-1", "files").splitlines())
    c.need(c.read_app_persisted_grants(adb) == starting_grants and scope not in starting_files and ordinary_selection_preserved(),
           "The Move needs exact starting grants, the preserved ordinary selection, and an unused isolated scope")
    c.stage_independent_fixture_pair(adb, parent, folder, fixtures,
        lambda: c.need(require_guest_documents(adb) == docs, "The guest Documents parent changed"))
    baseline = c.observe_move_folders(adb, folder, source_files, destination_files)
    source = c.parse_move_fixture_marker(baseline["source_marker"])
    destination = c.parse_move_fixture_marker(baseline["destination_marker"])
    require_target()
    c.need(read_boot() == boot, "The Android boot changed before the Move writer")
    if expected_boot is not None:
        c.require_selected_cold_process(adb, None)
    c.spend_settings_retry(run.raw.parent, writer_admission, dict(generation=run.generation, folder=folder, boot=boot))
    phase = "writer-spent"
    operation, pid, publication, prior, pinned = None, None, None, None, None
    checks = dict.fromkeys(("processAbsence", "boot", "documents", "providerInventory", "privateEvidence", "grants", "ordinaryFiles"), "unknown")

    def observe_folders():
        return c.observe_move_folders(adb, folder, source_files, destination_files, operation=operation, baseline=baseline)

    def observe_private():
        return c.observe_move_private(private, folder, operation, source[2], publication["payloads"])

    try:
        run.save(run.path("move-death-fixture.json"), {"boot": boot, "folder": folder, "baseline": baseline}, durable=True)
        writer = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.MOVE_DEATH_CASE,
                     "-e", "libraryFixtureFolder", folder, c.RUNNER, timeout=240, allowed=(0, 1))
        run.path("move-death-instrumentation.txt").write_text(writer, encoding="utf-8")
        operation, pid, pointer_sha, initial_grant_hash = c.read_move_writer_death(writer, source[1], destination[1])
        c.need(initial_grant_hash == grant_fingerprint(starting_grants), "The Move writer did not start with the verified grant inventory")
        phase = "armed-crash-observed"
        require_target()
        def require_boot():
            c.need(read_boot() == boot, "The Android boot changed after the Move writer")

        await_writer_exit_with_evidence(run, adb, pid, require_boot, "move-death-process-refusal.json")
        phase = "writer-absence-verified"
        c.need(read_boot() == boot and require_guest_documents(adb) == docs, "The Move boot or Documents parent changed")
        uris = require_grants()
        publication = observe_folders()
        prior = observe_private()
        pinned = c.verify_pending_move_private(prior, source_marker=publication["source_marker"], destination_marker=publication["destination_marker"],
            child_marker=publication["child_marker"], source_uri=uris[0], destination_uri=uris[1], boot=boot, operation=operation,
            issuing_pointer_sha256=pointer_sha)
        catalog = run.path("move-death-catalog.sqlite")
        leaf = f"catalogs/{operation}.sqlite"
        adb("pull", f"{parent}/{destination_name}/{leaf}", catalog, timeout=25)
        c.need((catalog.stat().st_size, c.sha(catalog)) == publication["payloads"][leaf], "The actual closed Move catalog changed")
        history = import_recipe_history(catalog)  # This first SQL open enforces a closed catalog with no sidecars.
        c.verify_selected_append_catalog(catalog, c.synthetic_scan()[0], c.synthetic_scan(alternate=True)[0])
        c.need(history == import_recipe_history(destination_fixture / f"catalogs/{destination[2]}.sqlite") +
               import_recipe_history(source_fixture / f"catalogs/{source[2]}.sqlite"), "The Move catalog lost canonical recipe history")
        run.save(run.path("move-death-pre-cold.json"), {"pid": pid, "boot": boot, "operation": operation, "publication": publication,
                 "private": prior, "expectedPointer": pinned[1], "completionSha256": pinned[0], "grants": uris}, durable=True)
        phase = "pre-cold-evidence-pinned"
        require_target()
        c.need(read_boot() == boot and require_grants() == uris, "The Move boot or grant identity changed at cold admission")
        c.require_selected_cold_process(adb, pid)
        c.need(ordinary_selection_preserved(), "The isolated Move changed the ordinary selection before cold admission")
        if retained:
            c.spend_settings_retry(run.raw.parent, RETAINED_MOVE_RECOVERY,
                                   dict(generation=run.generation, folder=folder, boot=boot, operation=operation, writer=pid))
        phase = "cold-landing-uncertain"
        cold = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", c.MOVE_COLD_CASE, "-e", "libraryFixtureFolder", folder,
                   "-e", "libraryMoveDeathOperation", operation, "-e", "libraryMoveDeathPreviousPid", pid,
                   "-e", "libraryMoveDeathPointer", pointer_sha, "-e", "libraryMoveDeathDestination", destination[1],
                   "-e", "libraryMoveDeathGrantInventory", initial_grant_hash, c.RUNNER, timeout=180)
        run.path("move-death-cold-instrumentation.txt").write_text(cold, encoding="utf-8")
        c.need(c.read_results(cold, (c.MOVE_COLD_CASE,)) == ([c.MOVE_COLD_CASE], []), "Cold Move did not pass")
        phase = "cold-instrumentation-returned"
        require_target()
        await_writer_exit(adb, pid)
        c.need(read_boot() == boot and require_guest_documents(adb) == docs and observe_folders() == publication,
               "Cold Move changed its boot, parent or external file inventory")
        after = observe_private()
        c.verify_move_private_transition(prior, after, pinned)
        c.need(c.read_app_persisted_grants(adb) == starting_grants and ordinary_selection_preserved() and
               set(private("ls", "-A", "-1", "files").splitlines()) == starting_files | {scope},
               "Cold Move did not restore its starting grant and ordinary app-file inventory")
        return {"operation": operation, "boot": boot, "private": after, "catalogSha256": publication["payloads"][leaf][1],
                "completionSha256": pinned[0], "providerInventoryUnchanged": True, "grantsRestored": True}
    except Exception as failure:
        def check(label, read):
            try:
                checks[label] = "verified" if read() else "changed"
            except Exception:
                pass

        # Never probe mutable evidence if the scoped process-absence fence cannot be established.
        if phase not in {"writer-spent", "armed-crash-observed"}:
            try:
                require_target()
                c.require_selected_cold_process(adb, pid)
                checks["processAbsence"] = "verified"
            except Exception:
                pass
        if checks["processAbsence"] == "verified":
            check("boot", lambda: read_boot() == boot)
            if checks["boot"] == "verified":
                check("documents", lambda: require_guest_documents(adb) == docs)
                if checks["documents"] == "verified" and publication is not None:
                    check("providerInventory", lambda: observe_folders() == publication)
                    if pinned is not None:
                        check("privateEvidence", lambda: bool(c.verify_move_private_transition(prior, observe_private(), pinned)))
                check("grants", lambda: c.read_app_persisted_grants(adb) == starting_grants)
                check("ordinaryFiles", lambda: ordinary_selection_preserved() and
                      set(private("ls", "-A", "-1", "files").splitlines()) == starting_files | {scope})
        try:
            run.save(run.path("move-death-refusal.json"), {"lastPhase": phase, "failureType": type(failure).__name__,
                     "pid": pid, "operation": operation, "checks": checks, "replayPermitted": False}, durable=True)
        except Exception as record_failure:
            failure.add_note(f"Durable Move refusal record could not be saved: {record_failure}")
        raise


def main():
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(k) for k in c.LOCAL_ADB_OVERRIDES),
           "Require the assigned worktree and default scoped ADB")
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--app-sha256", required=True)
    parser.add_argument("--test-sha256", required=True)
    parser.add_argument("--build-receipt", type=Path, required=True,
                        help="Reviewed local build receipt binding commit and both APK SHA-256 values")
    parser.add_argument("--guest", "--fresh-guest", required=True, help="Exact agent-pristinepage-tree-<12 lowercase hex> name")
    admission_choice = parser.add_mutually_exclusive_group(required=True)
    admission_choice.add_argument("--fresh-admission", type=Path,
                        help="Local coordinator decision: no compatible released guest, bound to the allocator generation and exact pool inventory")
    admission_choice.add_argument("--resume-install-timeout", type=Path,
                                  help="Exact released prior manifest for the first install timeout; reuse the same guest and APKs")
    parser.add_argument("--prior-install-probe-refusal", type=Path, action="append", default=[],
                        help="Exact subsequent release(s) after read-only installer probes, in chronological order")
    parser.add_argument("--include-move", action="store_true", help="After recipe recovery, spend one separate synthetic Move witness in this same claim")
    args = parser.parse_args()
    runner_source = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    source = args.commit
    c.need(re.fullmatch(r"[a-f0-9]{40}", source) and not subprocess.check_output(["git", "status", "--porcelain"], text=True),
           "Require committed candidate and clean runner sources")
    resume = args.resume_install_timeout is not None
    probes = args.prior_install_probe_refusal
    c.need(len(probes) <= 2 and (not probes or resume), "Unadmitted installer probe sequence")
    if resume:
        unchanged = subprocess.run(["git", "diff", "--quiet", source, runner_source, "--", ".",
            ":(exclude)docs/specs/TODO.md", ":(exclude)validation/storage/library-folder-android.md",
            ":(exclude)validation/storage/run_selected_recipe_death_ldplayer.py",
            ":(exclude)validation/storage/test_library_folder_picker_runner.py"], check=False)
        c.need(unchanged.returncode == 0, "Retained APK build inputs changed")
    else:
        c.need(source == runner_source, "Require the exact committed APK candidate")
    receipt = args.build_receipt
    c.need(receipt.is_file() and 0 < receipt.stat().st_size <= 65536, "Missing bounded local build receipt")
    receipt_bytes = receipt.read_bytes()
    pair = {c.APP: args.app_sha256, c.TEST: args.test_sha256}
    require_build_receipt(receipt_bytes, source, pair)
    c.need(re.fullmatch(r"agent-pristinepage-tree-[a-f0-9]{12}", args.guest), "Invalid isolated guest name")
    parent = c.ROOT / "validation/raw/storage"
    c.need(parent.resolve() == parent and parent.is_dir() and not (parent / "settings-retry-spent-recipe-writer-death-v1.json").exists(),
           "This writer admission is already spent or its evidence path changed")
    c.need(not args.include_move or not (parent / f"settings-retry-spent-{MOVE_SPEND}.json").exists(), "The Move writer admission is already spent")
    provisioning_id = "recipe-writer-death-fresh-guest-v1"
    continuation_id = "recipe-writer-death-nonstreaming-install-v1"
    provisioning_spend = parent / f"settings-retry-spent-{provisioning_id}.json"
    if resume:
        manifest = args.resume_install_timeout.absolute()
        original, prior = admit_install_timeout(manifest, parent, source, pair, args.guest, args.include_move)
        c.need(json.loads(provisioning_spend.read_bytes()) == dict(guest=args.guest, generation=prior["generation"], commit=source),
               "No exact prior provisioning evidence")
        for step, probe in enumerate(probes):
            spent = parent / f"settings-retry-spent-{continuation_id}.json"
            c.need(json.loads(spent.read_bytes()) == dict(guest=args.guest, prior=prior["generation"], source=source),
                   "The exact pre-install probe admission changed")
            initial_manifest, manifest = manifest, probe.absolute()
            original, prior = admit_install_probe_refusal(manifest, parent, pair, args.guest, prior, initial_manifest, help_only=step == 1)
            continuation_id = ("recipe-writer-death-probed-install-v1", "recipe-writer-death-verified-install-v1")[step]
        c.need(not (parent / f"settings-retry-spent-{continuation_id}.json").exists(), "No exact unspent install continuation")
        admission_bytes = manifest.read_bytes()
    else:
        admission = args.fresh_admission
        c.need(admission.is_file() and 0 < admission.stat().st_size <= 65536, "Missing bounded coordinator reuse-first decision")
        admission_bytes = admission.read_bytes()
        fresh_admission = json.loads(admission_bytes)
        c.need(not provisioning_spend.exists(), "The fresh guest allowance was already assigned")
    c.need(shutil.disk_usage(c.ROOT).free >= (13 if resume else 17) * 1024**3, "Need headroom for the verified APK pair and guest")
    prefix = "picker-adapter-recipe-death-" + uuid4().hex[:12]
    raw = parent / prefix
    ns = c.load_allocator(c.ROOT, args.guest, raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])
    require_released_slot(ns["COORD"])
    data = {
        c.APP: (c.ROOT / "app/build/outputs/apk/debug/app-debug.apk", args.app_sha256),
        c.TEST: (c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk", args.test_sha256),
    }
    proof = {package: c.exact_apk(apk, digest, c.ROOT / "validation/raw/providers/ocr-app-standard-full", package == c.TEST)
             for package, (apk, digest) in data.items()}
    c.require_independent_manifests(proof.values())
    raw.mkdir()
    retained = {}
    for package, (apk, digest) in data.items():
        target = raw / f"{package}.apk"
        retain_apk(apk, target, digest)
        retained[package] = target
    fixture = raw / "synthetic-library"
    inventory = c.make_fixture(fixture, with_scan=True)
    operation, folder = str(uuid4()), "PristinePage-tree-" + uuid4().hex[:12]
    move_fixtures = []
    if args.include_move:
        for side, alternate in (("source", True), ("destination", False)):
            path = raw / f"synthetic-move-{side}"
            move_fixtures.append((path, c.make_fixture(path, with_scan=True, alternate_scan=alternate, library=str(uuid4()))))
    with (raw / f"{prefix}-artifacts.json").open("x", encoding="utf-8") as output:
        json.dump({"source": source, "proof": proof, "fixture": inventory, "folder": folder, "operation": operation,
                    "runnerSource": runner_source, "resumeInstallTimeout": resume,
                    "buildReceiptSha256": sha256(receipt_bytes).hexdigest(),
                    "admissionSha256": sha256(admission_bytes).hexdigest(), "includeMove": args.include_move}, output)
        output.flush()
        os.fsync(output.fileno())

    def admit_released(record):
        c.verify_bound_recipe_release(original, record, manifest, prior)
        require_local_transport(record)
        require_released_slot(ns["COORD"])
        c.spend_settings_retry(parent, continuation_id, dict(guest=args.guest, prior=prior["generation"], source=source))

    class RecipeRun(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage selected recipe writer death",
                                fresh_disk_floor_gib=16, add_statuses=(0, 1, 2, 3), admit_released=admit_released if resume else None)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

        def inventory(self):
            rows = super().inventory()
            if not self.claimed and not resume:
                # prepare calls this before it records any claim or launches, while it holds the shared allocator lock.
                require_released_slot(ns["COORD"])
                require_fresh_admission(fresh_admission, json.loads(self.slot.read_text()), source=source, guest=args.guest,
                                         include_move=args.include_move, rows=rows)
                c.spend_settings_retry(parent, provisioning_id, dict(guest=args.guest, generation=self.generation, commit=source))
            return rows

    run = RecipeRun(prefix, None, 0)
    try:
        require_released_slot(ns["COORD"])
        c.wait_for_allocator(run, lambda: run.prepare(not resume, None, not resume), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == 28, "Recipe death fixture requires API 28")

        def adb(*a, **kw):
            return run.command([ns["ADB"], "-s", run.serial, *a], **kw)

        if resume:
            c.recheck_target(run, ns)
            require_idle_installer(adb)
        require_no_replace_install(adb)
        c.require_cold_backup_app(adb)
        install_exact_absent_pair(adb, run.installed_hash, {name: (apk, pair[name]) for name, apk in retained.items()},
                                  lambda: c.recheck_target(run, ns), reconcile=resume)
        c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})",
               "Wrong installed instrumentation target")
        c.recheck_target(run, ns)
        ensure_guest_documents(adb)
        result = exercise(run, ns, fixture, inventory, folder, operation, adb)
        run.save(run.path("outcomes.json"), result, durable=True)
        if args.include_move:
            prior = json.loads(run.path("recipe-death-pre-reconnect.json").read_text("utf-8"))

            def require_move_target():
                c.recheck_target(run, ns)
                c.need(all(run.installed_hash(package) == expected for package, expected in pair.items()),
                       "The verified APK pair changed")

            await_writer_exit(adb, prior["pid"])
            move = exercise_move(run, adb, "PristinePage-tree-" + uuid4().hex[:12], move_fixtures, require_target=require_move_target)
            run.save(run.path("move-death-outcomes.json"), move, durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Recipe writer exited; cold Reconnect adopted the verified publication and the guest was released.", flush=True)
    if args.include_move:
        print("Move writer exited; cold recovery adopted the exact child and both folder inventories were preserved.", flush=True)


def continue_recipe_recovery(manifest):
    """One recovery launch from the exact armed writer; no installation, restaging or writer invocation."""
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(k) for k in c.LOCAL_ADB_OVERRIDES),
           "Require the assigned worktree and default scoped ADB")
    parent = c.ROOT / "validation/raw/storage"
    manifest = manifest.absolute()
    previous = manifest.parent
    c.need(manifest.resolve(strict=True) == manifest and previous.parent == parent
           and manifest.name == f"{previous.name}-final-manifest.json", "Unexpected retained recipe writer release")
    anchor = c.settings_run_anchors(previous, RECIPE_DEATH_RELEASE)
    original, evidence, shutdown, attempt = (json.loads(anchor(name)) for name in
        ("claim.json", "artifacts.json", "shutdown.json", "recipe-death-attempt.json"))
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    folder, operation = (attempt[key] for key in ("folder", "operation"))
    c.need(re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", folder) and re.fullmatch(c.UUID_TEXT, operation)
           and evidence["folder"] == folder and evidence["operation"] == operation and original["api"] == 28
           and shutdown["generation"] == original["generation"] and shutdown["ownedShutdownVerified"] is True
           and shutdown["storageDeleted"] is False and shutdown["originalProcesses"] == original["runtime_processes"],
           "The retained recipe attempt or shutdown changed")
    writer = anchor("recipe-death-instrumentation.txt")
    pid, _, _ = c.read_recipe_writer_death(writer, operation)
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    require_recipe_death_handoff(trace, [str(Path(original["installation"]) / "adb.exe"), "-s", original["serial"]], writer)
    spends = lambda label: parent / f"settings-retry-spent-{label}.json"
    c.need(json.loads(spends("recipe-writer-death-v1").read_bytes()) ==
           dict(operation=operation, folder=folder, generation=original["generation"]) and
           not any(spends(label).exists() for label in ("recipe-cold-reconnect-v1", "recipe-cold-claim-v1", MOVE_SPEND)),
           "The writer admission or recovery budget changed")
    fixture = previous / "synthetic-library"
    inventory = evidence["fixture"]
    c.need(fixture.resolve(strict=True) == fixture and all(
        re.fullmatch(r"(?:objects/[a-f0-9]{64}|generations/[a-f0-9-]{36}\.complete|catalogs/[a-f0-9-]{36}\.sqlite)", leaf)
        and (fixture / leaf).resolve(strict=True) == fixture / leaf and c.sha(fixture / leaf) == digest
        for leaf, digest in inventory.items()), "The retained recipe fixture changed")
    pair = {name: value["sha256"] for name, value in evidence["proof"].items()}
    c.need(set(pair) == {c.APP, c.TEST}, "No exact APK pair in retained evidence")
    apk_proofs = [c.exact_apk(previous / f"{name}.apk", digest, c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
                  for name, digest in pair.items()]
    c.require_independent_manifests(apk_proofs)
    prefix = "picker-adapter-cold-recipe-" + uuid4().hex[:12]
    raw = parent / prefix
    guest = original["name"]
    ns = c.load_allocator(c.ROOT, guest, raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])

    def admit_released(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(original, record, manifest, snapshot)
        require_local_transport(record)
        c.spend_settings_retry(parent, "recipe-cold-claim-v1", dict(operation=operation, prior=original["generation"]))

    class Recovery(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage cold recipe Reconnect", admit_released=admit_released)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    raw.mkdir()
    with (raw / f"{prefix}-artifacts.json").open("x", encoding="ascii") as artifact:
        json.dump(dict(source=evidence["source"], pair=pair, recipeWriterRelease=RECIPE_DEATH_RELEASE,
                       operation=operation, folder=folder), artifact)
        artifact.flush()
        os.fsync(artifact.fileno())
    run = Recovery(prefix, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == 28 and all(run.installed_hash(name) == digest for name, digest in pair.items()),
               "Retained guest or exact installed bytes changed")

        def adb(*args, **options):
            return run.command([ns["ADB"], "-s", run.serial, *args], **options)

        c.require_selected_cold_process(adb, pid)
        result = exercise(run, ns, fixture, inventory, folder, operation, adb, retained_writer=writer)
        run.save(run.path("outcomes.json"), result, durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Recovered the exact spent recipe publication; no writer or install ran.", flush=True)


def run_headless_pair(receipt, expected_receipt, manifest):
    """A different witness: new synthetic roots and test scopes, with the spent recipe preserved verbatim."""
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(k) for k in c.LOCAL_ADB_OVERRIDES),
           "Require the assigned worktree and default scoped ADB")
    parent = c.ROOT / "validation/raw/storage"
    manifest = manifest.absolute()
    prior = manifest.parent
    c.need(manifest.resolve(strict=True) == manifest and prior.parent == parent
           and manifest.name == f"{prior.name}-final-manifest.json", "Unexpected prior cold refusal")
    anchor = c.settings_run_anchors(prior, COLD_RECIPE_REFUSAL)
    original, evidence, retained, refusal = (json.loads(anchor(leaf)) for leaf in
        ("claim.json", "artifacts.json", "recipe-death-pre-reconnect.json", "recipe-death-reconnect-refusal.json"))
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    c.need(refusal == dict(publicationMatches=True, grantMatchesStartingInventory=False, replayPermitted=False)
           and evidence["recipeWriterRelease"] == RECIPE_DEATH_RELEASE, "The historical refusal must remain spent")
    old_writer = parent / "picker-adapter-recipe-death-8307c77e9520"
    recipe_run = c.settings_run_anchors(old_writer, RECIPE_DEATH_RELEASE)
    old_inventory = json.loads(recipe_run("artifacts.json"))["fixture"]
    old_folder, old_operation = (evidence[x] for x in ("folder", "operation"))
    c.need(re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", old_folder) and re.fullmatch(c.UUID_TEXT, old_operation),
           "Invalid prior synthetic fixture identity")
    old_left, old_right = (f"/sdcard/Documents/{old_folder}/{name}" for name in c.independent_fixture_children(old_folder))
    prior_trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    prior_grants = [c.parse_app_persisted_grants(call["stdout"]) for call in prior_trace
                    if call.get("exit") == 0 and call.get("stdout", "").startswith(c.URI_PERMISSIONS_HEADER)]
    c.need(len(prior_grants) == 2 and prior_grants[0] == prior_grants[1] and len(prior_grants[0]) == 1
           and prior_grants[0][0][1:] == (True, "com.android.externalstorage", 3), "The exact prior grant is not anchored")
    c.require_bound_recipe_grant_destination(prior_grants[0][0][0], old_left)
    old_marker, = (leaf for leaf in old_inventory if leaf.startswith("generations/"))
    old_marker_path = old_writer / "synthetic-library" / old_marker
    c.need(c.sha(old_marker_path) == old_inventory[old_marker], "The prior fixture marker changed")
    predecessor = old_marker_path.read_text(encoding="ascii")
    old_child_leaf = f"generations/{old_operation}.complete"
    expected_child, = {call["stdout"] for call in prior_trace if call.get("exit") == 0 and call["argv"][-1] == f"{old_left}/{old_child_leaf}"
                       and call.get("stdout", "").startswith("pristinepage-library-v1\n")}
    old_pair = evidence["pair"]
    c.need(json.loads((parent / "settings-retry-spent-recipe-cold-reconnect-v1.json").read_bytes()) ==
           dict(operation=old_operation, folder=old_folder, generation=original["generation"]), "Prior cold admission changed")
    source = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    c.need(not subprocess.check_output(["git", "status", "--porcelain"], text=True)
           and receipt.is_file() and 0 < receipt.stat().st_size <= 65536, "Require the exact clean committed build")
    build = receipt.read_bytes()
    c.need(sha256(build).hexdigest() == expected_receipt, "The independently reviewed build receipt changed")
    pair = json.loads(build)["sha256"]
    require_build_receipt(build, source, pair)
    require_headless_test_successor(old_pair, pair)
    labels = ("recipe-headless-batch-v2", "recipe-writer-death-headless-v2", "recipe-cold-headless-v2", MOVE_SPEND)
    c.need(not any((parent / f"settings-retry-spent-{label}.json").exists() for label in labels)
           and shutil.disk_usage(c.ROOT).free >= 13 * 1024**3, "Headless batch authority or capacity is unavailable")
    paths = {c.APP: old_writer / f"{c.APP}.apk",
             c.TEST: c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"}
    artifact_proofs = {name: c.exact_apk(path, pair[name], c.ROOT / "validation/raw/providers/ocr-app-standard-full", name == c.TEST)
                       for name, path in paths.items()}
    c.require_independent_manifests(artifact_proofs.values())
    prefix = "picker-adapter-headless-writers-" + uuid4().hex[:12]
    raw = parent / prefix
    ns = c.load_allocator(c.ROOT, original["name"], raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])
    raw.mkdir()
    # The app APK already has a retained, released witness; retain only the new test APK here.
    test = raw / f"{c.TEST}.apk"
    retain_apk(paths[c.TEST], test, pair[c.TEST])
    fixture = raw / "synthetic-library"
    inventory = c.make_fixture(fixture, with_scan=True, library=str(uuid4()))
    move_fixtures = []
    for side, alternate in (("source", True), ("destination", False)):
        path = raw / f"synthetic-move-{side}"
        move_fixtures.append((path, c.make_fixture(path, with_scan=True, alternate_scan=alternate, library=str(uuid4()))))
    with (raw / f"{prefix}-artifacts.json").open("x", encoding="utf8") as output:
        json.dump(dict(source=source, proof=artifact_proofs, prior=COLD_RECIPE_REFUSAL, recipeFixture=inventory,
                       buildReceiptSha256=sha256(build).hexdigest()), output)
        output.flush()
        os.fsync(output.fileno())

    def admit_released(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(original, record, manifest, snapshot)
        require_local_transport(record)
        c.need(not (parent / f"settings-retry-spent-{labels[0]}.json").exists(), "The successor installation admission is already spent")

    class Headless(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage headless writer witnesses", admit_released=admit_released)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    run = Headless(prefix, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == original["api"], "The exact guest API changed")

        def adb(*args, **options):
            return run.command([ns["ADB"], "-s", run.serial, *args], **options)

        def private(*args):
            return adb("shell", "run-as", c.APP, *args)

        def boot():
            value = adb("shell", "settings", "get", "global", "boot_count").strip()
            c.need(re.fullmatch(r"[1-9][0-9]{0,9}", value) and int(value) <= 2**31 - 1, "Cannot verify a positive Android boot identity")
            return int(value)

        c.need({name: run.installed_hash(name) for name in old_pair} == old_pair, "Exact prior installed pair changed")
        c.require_selected_cold_process(adb, None)
        starting_boot = boot()
        def require_boot():
            c.need(boot() == starting_boot, "The Android boot changed")

        starting_grants = c.read_app_persisted_grants(adb)
        c.need(starting_grants == prior_grants[0], "The exact previously retained fixture grant changed")

        def preserve(*, allow_new_grants=False):
            marker = old_child_leaf
            catalog = f"catalogs/{old_operation}.sqlite"
            stage = f"merge-staging-{old_operation}"
            read = c.read_selected_history_record
            child = read(lambda *args: adb("shell", *args), f"{old_left}/{marker}", 256)
            c.need(child == expected_child and child.splitlines()[2] == old_operation and child.splitlines()[-1] == retained["catalogSha256"],
                   "Prior published recipe identity changed")
            c.verify_unchanged_settings_destination(adb, old_left, old_inventory | {marker: sha256(child.encode("ascii")).hexdigest(),
                                                    catalog: retained["catalogSha256"]}, extra_names=(stage,))
            c.verify_unchanged_settings_destination(adb, old_right, old_inventory)
            c.need(not adb("shell", "ls", "-A", "-1", f"{old_left}/{stage}").strip(), "Prior provider stage changed")
            scope = f"files/library-recipe-death-{old_operation}"
            pointer = read(private, f"{scope}/library-settings/active-library", 320)
            c.need(sha256(pointer.encode("ascii")).hexdigest() == retained["pointerSha256"], "Prior refusal pointer changed")
            prior_attempt = f"{scope}/catalog-recipe-attempts-v1/{old_operation}"
            c.read_bound_recipe_evidence(adb, scope, prior_attempt, old_left, predecessor, child,
                                         retained["catalogSha256"], captured_pointer=pointer)
            for leaf, digest in retained["retainedRecordHashes"].items():
                record = read(private, f"{prior_attempt}/{leaf}", 1024)
                c.need(sha256(record.encode("ascii")).hexdigest() == digest, "Prior private evidence changed")
            spend = read(private, f"{scope}/catalog-revision-spends/{old_operation}.spent", 1024)
            c.need(sha256(spend.encode("ascii")).hexdigest() == retained["revisionSpendSha256"], "Prior revision spend changed")
            grants = c.read_app_persisted_grants(adb)
            c.need(set(starting_grants) <= set(grants) and (allow_new_grants or grants == starting_grants),
                   "The prior exact persisted grant or baseline inventory changed")
            require_boot()
            return grants == starting_grants

        def require_move_target():
            c.recheck_target(run, ns)
            c.need(all(run.installed_hash(package) == expected for package, expected in pair.items()), "The verified APK pair changed")

        try:
            preserve()
            c.recheck_target(run, ns)
            require_idle_installer(adb)
            old = run.installed_hash(c.TEST)
            c.need(old == old_pair[c.TEST] and c.sha(test) == pair[c.TEST], "Exact test update inputs changed")
            flags = c.install_flags(c.TEST, old, pair[c.TEST], old_pair[c.TEST], require_installed=True)
            require_boot()
            c.require_selected_cold_process(adb, None)
            c.spend_settings_retry(parent, labels[0], dict(source=source, prior=original["generation"], buildReceipt=expected_receipt))
            c.need(adb("install", *flags, "--no-streaming", test, timeout=130).strip().splitlines()[-1:] == ["Success"],
                   "Exact test successor install failed")
            require_move_target()
            c.need(adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})",
                   "Wrong installed instrumentation target")
            c.require_selected_cold_process(adb, None)
            preserve()
            recipe = exercise(run, ns, fixture, inventory, "PristinePage-tree-" + uuid4().hex[:12], str(uuid4()), adb,
                              baseline=starting_grants, require_boot=require_boot)
            preserve()
            run.save(run.path("outcomes.json"), dict(recipe=recipe, boot=starting_boot, oldRecipePreserved=True), durable=True)
            move = exercise_move(run, adb, "PristinePage-tree-" + uuid4().hex[:12], move_fixtures,
                                 require_target=require_move_target, starting_grants=starting_grants, expected_boot=starting_boot)
            preserve()
            run.save(run.path("move-death-outcomes.json"), move, durable=True)
        except Exception as failure:
            intact = "unknown"
            grant_baseline = "unknown"
            try:
                c.recheck_target(run, ns)
                require_boot()
                c.require_selected_cold_process(adb, None)
                grant_baseline = preserve(allow_new_grants=True)
                intact = "verified"
            except Exception as observation:
                failure.add_note(f"Prior evidence preservation not established: {observation}")
            run.save(run.path("headless-refusal.json"), dict(oldRecipePreservation=intact, grantBaseline=grant_baseline, replayPermitted=False), durable=True)
            raise
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Both isolated headless writer witnesses and prior refusal preservation were verified.", flush=True)


if __name__ == "__main__":
    if len(os.sys.argv) == 3 and os.sys.argv[1] == "--continue-spent-recipe":
        continue_recipe_recovery(Path(os.sys.argv[2]))
    elif len(os.sys.argv) == 5 and os.sys.argv[1] == "--headless-pair":
        run_headless_pair(Path(os.sys.argv[2]), os.sys.argv[3], Path(os.sys.argv[4]))
    else:
        main()
