"""Reopen the verified synthetic Default import in Settings; no fresh guest, seed, chooser, or writer."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import sys
from uuid import uuid4

from retain_test_apk import retain_apk
from run_default_settings_import_ldplayer import CASE as PRIOR_CASE, PURPOSE, c, observe_source, write_inputs
from run_selected_recipe_death_ldplayer import INSTALLER_PROBE, require_idle_installer, require_local_transport, require_released_slot
from run_settings_move_interlock_ldplayer import check_successor, install_successor


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsShowsTheRetainedDefaultImportWithoutReplayingIt"
PRIOR = "picker-adapter-default-folder-import-178344707876"
RELEASE = "77c8158acfc0391d2b2f479cc7854466362e389056f1a094c2b30574aa8ea3df"
PREINSTALL_REFUSAL = "picker-adapter-default-import-readback-59d1c28ad63d"
PREINSTALL_RELEASE = "96641732a2ca82a88b488fd5aeee87bbbacdef9182c50291c8b3c6f90e6a1801"
INSTALLER_REFUSAL = "picker-adapter-default-import-readback-5047255f4cd4"
INSTALLER_RELEASE = "637fd3df8f0d2590e5d93681d47346762878a8a938543bff06383c2c20cd4c7d"
REVIEW = "default-settings-import-readback-review.json"
INSTALL = "default-settings-import-readback-install-v1"
READ = "default-settings-import-readback-v1"
HEX = r"[a-f0-9]{64}"
INTENTS = "files/store/library-default-import-intents"
STAGES = "files/store/library-default-import-stages"
SETTINGS = "files/library-settings"


def retained_import_command(operation, intent_digest, catalog_digest, original_digest, original_bytes):
    c.need(re.fullmatch(c.UUID_TEXT, operation) and
           all(re.fullmatch(HEX, digest) for digest in (intent_digest, catalog_digest, original_digest))
           and type(original_bytes) is int and 1 <= original_bytes <= 100 * 1024**2,
           "Invalid Default receipt witness challenge")
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
            "-e", "libraryRetainedDefaultOperation", operation, "-e", "libraryRetainedDefaultIntent", intent_digest,
            "-e", "libraryRetainedDefaultCatalog", catalog_digest, "-e", "libraryRetainedDefaultOriginal", original_digest,
            "-e", "libraryRetainedDefaultOriginalBytes", str(original_bytes), c.RUNNER)


def receipt_binding(record, operation, owner, *, expected_marker=None):
    c.need(0 < len(record) <= 512 * 1024 and re.fullmatch(r"(?:[ -~]*\n)+", record) and
           all(re.fullmatch(c.UUID_TEXT, value) for value in (operation, owner)), "Invalid exact retained Default intent")
    fields = record.splitlines()
    c.need(len(fields) >= 16 and fields[0] == "pristinepage-default-import-intent-v1" and re.fullmatch(HEX, fields[1]) and
           re.fullmatch(r"0|[1-9][0-9]{0,3}", fields[2]), "Invalid Default intent header")
    count = int(fields[2])
    offset = 3 + 3 * count
    c.need(count <= 4096 and len(fields) == offset + 13, "Unrecognized Default intent size")
    for slot in range(3, offset, 3):
        blob, extent, digest = fields[slot:slot + 3]
        c.need(re.fullmatch(c.UUID_TEXT, blob) and re.fullmatch(r"[1-9][0-9]{0,8}", extent) and
               int(extent) <= 100 * 1024**2 and re.fullmatch(HEX, digest), "Invalid retained original projection")
    tag, attempt, issued, activation, length, digest, *marker = fields[offset:]
    c.need(tag == "pristinepage-default-import-complete-v1" and (attempt, issued, activation) == (operation, owner, "1")
           and re.fullmatch(r"[1-9][0-9]{0,7}", length) and int(length) <= 32 * 1024**2 and re.fullmatch(HEX, digest)
           and marker[0] == "pristinepage-library-v1" and
           (expected_marker is None or "\n".join(marker) + "\n" == expected_marker), "The Default import receipt binding changed")
    return int(length), digest


def observe_private(adb, expected_marker, expected_original, expected_extent):
    def private(*argv):
        return adb("shell", "run-as", c.APP, *argv)

    def lone(directory, predicate):
        leaves = private("ls", "-A", "-1", directory).splitlines()
        c.need(len(leaves) == 1 and predicate(leaves[0]), "Unexpected retained Default evidence inventory")
        return leaves[0]

    def regular(path):
        observed = private("stat", "-c", "%F:%s:%d:%i", path).strip()
        mode = re.fullmatch(r"regular file:([1-9][0-9]*):[0-9]+:[1-9][0-9]*", observed)
        c.need(mode, "The exact private receipt node is unavailable")
        return observed, int(mode[1])

    pointer_leaf = lone(SETTINGS, lambda leaf: leaf == "active-library")
    pointer_path = f"{SETTINGS}/{pointer_leaf}"
    pointer_node, pointer_size = regular(pointer_path)
    c.need(pointer_size <= 320, "The retained pointer is oversized")
    pointer = private("cat", pointer_path)
    owner = c.default_settings_pointer_id(pointer, 1)
    c.need(owner and len(pointer) == pointer_size, "The retained initial Default pointer changed")
    operation = lone(INTENTS, lambda leaf: re.fullmatch(c.UUID_TEXT, leaf))
    lone(STAGES, lambda leaf: leaf == operation)
    intent = f"{INTENTS}/{operation}/{lone(f'{INTENTS}/{operation}', lambda leaf: leaf == 'intent')}"
    catalog = f"{STAGES}/{operation}/{lone(f'{STAGES}/{operation}', lambda leaf: leaf == 'candidate.sqlite')}"
    intent_node, intent_size = regular(intent)
    catalog_node, catalog_size = regular(catalog)
    c.need(intent_size <= 512 * 1024, "The retained private intent is oversized")
    record = private("cat", intent)
    expected_length, catalog_digest = receipt_binding(record, operation, owner, expected_marker=expected_marker)
    c.need(intent_size == len(record) and expected_length == catalog_size and
           private("sha256sum", catalog).split() == [catalog_digest, catalog], "The retained Default catalog bytes changed")
    count, blob, length, digest = record.splitlines()[2:6]
    c.need(count == "1" and (length, digest) == (str(expected_extent), expected_original),
           "The retained import does not identify the exact synthetic original")
    original = f"files/store/sources/{blob}/original.bin"
    original_node, original_length = regular(original)
    c.need(original_length == expected_extent and private("sha256sum", original).split() == [expected_original, original],
           "The private imported original changed")
    db_node, _ = regular("databases/pristinepage.db")
    return dict(operation=operation, owner=owner, intentSha256=sha256(record.encode("ascii")).hexdigest(),
                catalogSha256=catalog_digest, pointerSha256=sha256(pointer.encode("ascii")).hexdigest(),
                originalSha256=expected_original, nodes=dict(intent=intent_node, catalog=catalog_node, pointer=pointer_node,
                                                             original=original_node, database=db_node.split(":")[2:]))


def prior_readback(storage):
    previous = storage / PRIOR
    anchor = c.settings_run_anchors(previous, RELEASE)
    manifest = previous / f"{PRIOR}-final-manifest.json"
    frozen = json.loads(manifest.read_bytes())
    claim, shutdown, artifacts, source, after = (json.loads(anchor(name)) for name in
        ("claim.json", "shutdown.json", "artifacts.json", "source-before.json", "source-after.json"))
    c.need(frozen["generation"] == claim["generation"] == shutdown["generation"] and
           claim["runtime_processes"] == shutdown["originalProcesses"] and shutdown["ownedShutdownVerified"] is True
           and shutdown["storageDeleted"] is False and c.read_results(anchor("instrumentation.txt"), (PRIOR_CASE,)) == ([PRIOR_CASE], [])
           and json.loads(anchor("outcome.json")) == dict(populatedDefaultImport=True, sourceUnchanged=True,
                exactGrantsRestored=True, replayPermitted=False)
           and after == dict(nodes=source["nodes"], grants=source["grants"], unchanged=True) and not source["grants"],
           "The retained Default import has no exact successful preservation and release proof")
    markers = [leaf for leaf in source["inventory"] if re.fullmatch(rf"generations/{c.UUID_TEXT}\.complete", leaf)]
    c.need(len(markers) == 1, "The original source generation is ambiguous")
    marker = previous / "synthetic-source" / markers[0]
    c.need(c.sha(marker) == source["inventory"][markers[0]], "The retained source generation changed")
    return manifest, frozen["recordSnapshot"], claim, source, marker.read_bytes().decode("ascii"), {
        name: info["sha256"] for name, info in artifacts["proof"].items()
    }


def require_readback_admission(volumes, spends, seal, seal_digest, *, artifact_bytes=0):
    c.need(not any(path.exists() for path in spends), "The exact Default readback admission is spent")
    c.need(seal.is_file() and 0 < seal.stat().st_size <= 4096 and c.sha(seal) == seal_digest,
           "The exact Default readback review seal changed")
    c.need(min(shutil.disk_usage(path).free for path in volumes) >= 13 * 1024**3 + artifact_bytes,
           "The exact Default readback has insufficient disk capacity")


def require_source_observation(source, nodes, grants):
    c.need(nodes == source["nodes"], "The retained source node inventory changed")
    c.need(grants == tuple(tuple(grant) for grant in source["grants"]), "The retained source grants changed")


def require_preinstall_readback_trace(rows, serial, folder, *, installer=False):
    """Accept only the bounded read-only ADB commands from an aborted preinstall scan."""
    process_probe, _ = c.selected_process_absence_command(None)
    probes = {("get-state",), ("shell", "pm", "path", "android"),
              ("shell", c.APP_PERSISTED_GRANTS_COMMAND), process_probe}
    probes.update(("shell", "getprop", name) for name in ("sys.boot_completed", "ro.build.version.sdk", "ro.product.cpu.abilist"))
    if installer:
        probes.add(tuple(INSTALLER_PROBE))
    last_probe = None
    for row in rows:
        args = row["argv"]
        if Path(args[0]).name.lower() != "adb.exe" or args[1:] == ["version"]:
            continue
        suffix = tuple(args[3:])
        file_probe = (suffix[:-1] in (("shell", "ls", "-A", "-1"), ("shell", "sha256sum"),
                                      ("shell", "stat", "-c", "%F:%d:%i"))
                      and (suffix[-1] == folder or suffix[-1].startswith(folder + "/")))
        private_probe = installer and suffix[:3] == ("shell", "run-as", c.APP) and suffix[-1].startswith(
            ("files/library-settings", "files/store/library-default-import-", "files/store/sources/", "databases/pristinepage.db")) and suffix[3:-1] in (
                ("ls", "-A", "-1"), ("stat", "-c", "%F:%s:%d:%i"), ("cat",), ("sha256sum",))
        c.need(args[1:3] == ["-s", serial] and row["exit"] == 0 and (suffix in probes or file_probe or private_probe),
               "The retained readback did not stop before installation or fixture mutation")
        last_probe = suffix
    expected = tuple(INSTALLER_PROBE) if installer else ("shell", c.APP_PERSISTED_GRANTS_COMMAND)
    c.need(last_probe == expected, "The retained readback did not stop at the expected observation")


def require_unrelated_installer_or_idle(adb, *, play_session=("413828705", "1795806987667"), allow_progress=False, observe_commit=False):
    """Admit only the exact reviewed unsealed Play update; never cancel it or admit a candidate-package session."""
    result = adb(*INSTALLER_PROBE)
    if not allow_progress:
        # Preserve the separate historical readback policy. It is not the live Move's stricter install admission.
        try:
            return require_idle_installer(lambda *_: result)
        except RuntimeError:
            pass
    error = "Cannot establish an idle installer or the exact unrelated staged Play services update"
    parts = re.fullmatch(r"\s*Active install sessions:[ \t]*\n(.*?)^Historical install sessions:[ \t]*\n.*?"
                         r"^Legacy install sessions:[ \t]*\n[ \t]*\{\}[ \t]*\s*", result, re.MULTILINE | re.DOTALL)
    c.need(len(result) <= 256 * 1024 and parts and all(result.count(f"{kind} install sessions:") == 1
           for kind in ("Active", "Historical", "Legacy")), error)
    if not parts[1].strip():
        return "idle"
    session, created = play_session
    c.need(re.fullmatch(r"[1-9][0-9]{0,9}", session) and re.fullmatch(r"[1-9][0-9]{12}", created), error)
    # A reviewed unrelated staged update may make forward progress. All writer/closure flags must still be exact.
    progress = r"(?:0(?:\.[0-9]{1,10})?|1(?:\.0{1,10})?)" if allow_progress else r"0\.0"
    separator = r"(?: | +\n    )" if allow_progress else " "
    remainder = r"(?: | *\n    )" if allow_progress else r" *\n    "
    session_profile = (
        rf"  Session {session}:\n"
        r"    userId=0 mOriginalInstallerUid=10031 mInstallerPackageName=com\.android\.vending mInstallerUid=10031 *\n"
        rf"    createdMillis={created} stageDir=/data/app/vmdl{session}\.tmp stageCid=null *\n"
        r"    mode=1 installFlags=0x4012 installLocation=1 sizeBytes=-1 appPackageName=com\.google\.android\.gms appIcon=false *\n"
        r"    appLabel=[^=\n]{1,100} originatingUri=null originatingUid=-1 referrerUri=null abiOverride=null *\n"
        r"    volumeUuid=null grantedRuntimePermissions=null installerPackageName=null *\n")
    staged = (rf"    mClientProgress={progress} mProgress={progress} mSealed=false mPermissionsManuallyAccepted=false{separator}"
              rf"mRelinquished=false{remainder}mDestroyed=false mFds=0 mBridges=0 mFinalStatus=0 mFinalMessage=null *\n\s*")
    if re.fullmatch(session_profile + staged, parts[1]):
        return "staged"
    # This result is observation-only. A sealed installer with an active bridge must never qualify a replacement.
    committing = (rf"    mClientProgress=1\.0 mProgress={progress} mSealed=true mPermissionsManuallyAccepted=false{separator}"
                  rf"mRelinquished=true{remainder}mDestroyed=false mFds=0 mBridges=1 mFinalStatus=0 mFinalMessage=null *\n\s*")
    c.need(allow_progress and observe_commit and re.fullmatch(session_profile + committing, parts[1]), error)
    return "committing"


def preinstall_readback_release(storage, prior, source, installed, reviewed, *, installer=False):
    run, digest = (INSTALLER_REFUSAL, INSTALLER_RELEASE) if installer else (PREINSTALL_REFUSAL, PREINSTALL_RELEASE)
    raw = storage / run
    anchor = c.settings_run_anchors(raw, digest)
    manifest = raw / f"{raw.name}-final-manifest.json"
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    claim, shutdown, artifact = (json.loads(anchor(name)) for name in ("claim.json", "shutdown.json", "artifacts.json"))
    # This runner's allocator retained a compact history tuple, not the full older cleanup record.
    history = dict(generation=prior["generation"], stopped=claim.get("stopped"), shutdown_processes=prior["runtime_processes"])
    stable = ("name", "index", "installation", "created", "worktree", "purpose", "api")
    c.need(all(claim[key] == prior[key] for key in stable) and history["stopped"] and
           claim["ownership_history"] == prior["ownership_history"] + [history] and
           claim["generation"] == shutdown["generation"] == snapshot["generation"] != prior["generation"] and
           claim["runtime_processes"] == shutdown["originalProcesses"] and shutdown["ownedShutdownVerified"] is True and
           shutdown["storageDeleted"] is False and artifact["priorRelease"] == RELEASE and artifact["installedSha256"] == installed and
           all(artifact["review"][key] == reviewed[key] for key in ("source", "sha256", "receiptSha256")) and
           (raw / f"{raw.name}-default-before.json").exists() == installer, "The exact preinstall refusal no longer matches")
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    require_preinstall_readback_trace(trace, claim["serial"], f"/sdcard/Documents/{source['folder']}", installer=installer)
    if installer:
        require_unrelated_installer_or_idle(lambda *_: next(row["stdout"] for row in trace if row["argv"][3:] == INSTALLER_PROBE))
        prior_private = json.loads(anchor("default-before.json"))
    else:
        prior_private = None
    return manifest, snapshot, claim, prior_private


def main(args):
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES),
           "Require the assigned worktree and existing scoped local ADB")
    continue_preinstall = args[:1] == ["--continue-exact-preinstall"]
    continue_installer = args[:1] == ["--continue-exact-installer-refusal"]
    args = args[1:] if continue_preinstall or continue_installer else args
    c.need(len(args) == 2, "Usage: run_default_settings_import_readback.py [--continue-exact-preinstall|--continue-exact-installer-refusal] RECEIPT SHA256")
    storage = c.ROOT / "validation/raw/storage"
    manifest, snapshot, previous, source, marker, installed = prior_readback(storage)
    receipt, digest = Path(args[0]), args[1]
    seal = storage / REVIEW
    c.need(seal.is_file() and 0 < seal.stat().st_size <= 4096, "Missing the exact Default readback review seal")
    seal_bytes = seal.read_bytes()
    seal_digest = sha256(seal_bytes).hexdigest()
    pair, inputs, inspection, reviewed = check_successor(receipt, digest, installed, seal)
    c.need(json.loads(seal_bytes) == reviewed, "The exact Default readback review seal changed during artifact inspection")
    prior_private = None
    if continue_preinstall or continue_installer:
        manifest, snapshot, previous, _ = preinstall_readback_release(storage, previous, source, installed, reviewed)
        if continue_installer:
            manifest, snapshot, previous, prior_private = preinstall_readback_release(storage, previous, source, installed, reviewed, installer=True)
    label = "picker-adapter-default-import-readback-" + uuid4().hex[:12]
    raw = storage / label
    ns = c.load_allocator(c.ROOT, previous["name"], raw, "pristinepage-default-readback-" + os.environ["OPENCODE_SESSION_ID"])
    spends = tuple(storage / f"settings-retry-spent-{name}.json" for name in (INSTALL, READ))
    volumes = (c.ROOT, ns["CONSOLE"].parent / "vms")

    def admit(record):
        require_readback_admission(volumes, spends, seal, seal_digest)
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(previous, record, manifest, snapshot)
        require_local_transport(record)

    class Run(c.run_type(ns, purpose=PURPOSE, operation="PristinePage Default import readback", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    require_released_slot(ns["COORD"])
    require_readback_admission(volumes, spends, seal, seal_digest, artifact_bytes=sum(path.stat().st_size for path in inputs.values()))
    raw.mkdir()
    retained = {}
    for name, path in inputs.items():
        retained[name] = raw / f"{name}.apk"
        retain_apk(path, retained[name], pair[name])
    write_inputs(raw, label, dict(priorRelease=RELEASE, installedSha256=installed, proof=inspection,
                                 review=reviewed, reviewSha256=seal_digest,
                                 preinstallRefusal=INSTALLER_RELEASE if continue_installer else PREINSTALL_RELEASE if continue_preinstall else None))

    run = Run(label, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)

        def current():
            c.recheck_target(run, ns)
            c.need(run.owned()["api"] == 28, "Wrong Default readback API")

        def adb(*argv, **options):
            return run.command([ns["ADB"], "-s", run.serial, *argv], **options)

        def verify_source():
            require_source_observation(source, observe_source(adb, source["folder"], source["inventory"]),
                                       c.read_app_persisted_grants(adb, with_created=True))

        current()
        c.require_selected_cold_process(adb, None)
        verify_source()
        def private_snapshot():
            return observe_private(adb, marker, source["original"], source["extent"])

        before = private_snapshot()
        c.need(prior_private is None or before == prior_private, "The exact private evidence from the preinstall refusal changed")
        run.save(run.path("default-before.json"), before, durable=True)
        require_readback_admission(volumes, spends, seal, seal_digest)
        install_successor(run, adb, current, installed, pair, retained, digest,
                          tuple(tuple(grant) for grant in source["grants"]), admission=INSTALL,
                          require_installer=require_unrelated_installer_or_idle if continue_installer else None)
        current()
        c.require_selected_cold_process(adb, None)
        verify_source()
        c.need(private_snapshot() == before, "The package update changed the Default copy evidence")
        require_readback_admission(volumes, (spends[1],), seal, seal_digest)
        c.spend_settings_retry(storage, READ, dict(generation=run.generation, receiptSha256=digest, operation=before["operation"]))
        try:
            result = adb(*retained_import_command(before["operation"], before["intentSha256"], before["catalogSha256"],
                                                  source["original"], source["extent"]),
                         timeout=165, allowed=(0, 1))
            run.path("instrumentation.txt").write_text(result, encoding="utf-8")
        finally:
            current()
            verify_source()
            after = private_snapshot()
            run.save(run.path("default-after.json"), after, durable=True)
            c.need(after == before and {name: run.installed_hash(name) for name in pair} == pair, "Readback changed retained evidence")
        c.need(c.read_results(result, (CASE,)) == ([CASE], []), "The historical Settings readback did not pass")
        run.save(run.path("outcome.json"), dict(historicalSettingsImport=True, originalWriterReplayed=False,
                 actualWriterDeathExercised=False, providerMutations=0), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified historical Default import in Settings with unchanged evidence and no replay.")


if __name__ == "__main__":
    main(sys.argv[1:])
