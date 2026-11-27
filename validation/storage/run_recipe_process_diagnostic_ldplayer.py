"""Run one isolated, no-library process-death control on the exact retained LDPlayer app."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4

from run_retained_recipe_readback_ldplayer import LATEST_RELEASE, LATEST_RUN
from run_selected_recipe_death_ldplayer import (
    GUEST_PURPOSE, MOVE_SPEND, PROCESS_DIAGNOSTIC_CASE, await_writer_exit_with_evidence, c,
    read_headless_diagnostic_death, require_build_receipt, require_headless_test_successor,
    require_idle_installer, require_local_transport, require_released_slot,
)


READBACK_RELEASE = "4b5356c1fb4410f38a7344ba835799a4165162a71ac0a6ef13ad9a3b7f4b13e1"
ADMISSION = "recipe-headless-process-diagnostic-v1"


def reconciled_grant_inventory(trace):
    observations = [c.parse_app_persisted_grants(row["stdout"]) for row in trace
                    if row.get("exit") == 0 and row.get("stdout", "").startswith(c.URI_PERMISSIONS_HEADER)]
    c.need(len(observations) == 2 and observations[0] == observations[1] and len(observations[0]) == 2 and
           all(grant[1:] == (True, "com.android.externalstorage", 3) for grant in observations[0]),
           "No exact stable recipe grant baseline")
    return observations[0]


def run_diagnostic(receipt, receipt_sha, manifest):
    history = c.ROOT / "validation/raw/storage"
    manifest = manifest.absolute()
    previous = manifest.parent
    c.need(__debug__ and Path.cwd().resolve() == c.ROOT and not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES) and
           manifest.resolve(strict=True) == manifest and previous.parent == history and
           manifest.name == f"{previous.name}-final-manifest.json", "Require the assigned worktree and exact retained readback")
    anchor = c.settings_run_anchors(previous, READBACK_RELEASE)
    claim, prior_artifacts, prior_readback = (json.loads(anchor(key)) for key in ("claim.json", "artifacts.json", "outcomes.json"))
    c.need(prior_artifacts["priorRelease"] == LATEST_RELEASE and prior_artifacts["readOnly"] is True and
           prior_readback["grantInventoryUnchanged"] is True and prior_readback["replayPermitted"] is False,
           "The two spent recipe publications must remain retained")
    expected_grants = reconciled_grant_inventory(json.loads(row) for row in anchor("commands.jsonl").splitlines())
    installed = prior_artifacts["installedSha256"]
    original = history / "picker-adapter-recipe-death-8307c77e9520"
    old_test = history / LATEST_RUN / f"{c.TEST}.apk"
    c.need(c.sha(old_test) == installed[c.TEST], "The retained test-only predecessor has changed")

    raw_receipt = receipt.read_bytes()
    c.need(len(raw_receipt) <= 65536 and sha256(raw_receipt).hexdigest() == receipt_sha,
           "The independently checked diagnostic APK receipt changed")
    source = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    c.need(not subprocess.check_output(["git", "--no-optional-locks", "status", "--porcelain"]),
           "Require the exact clean diagnostic build")
    pair = json.loads(raw_receipt)["sha256"]
    require_build_receipt(raw_receipt, source, pair)
    require_headless_test_successor(installed, pair)
    stage = c.ROOT / "validation/raw/providers/ocr-app-standard-full"
    app = original / f"{c.APP}.apk"
    successor = c.ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    proof = {name: c.exact_apk(file, pair[name], stage, name == c.TEST)
             for name, file in ((c.APP, app), (c.TEST, successor))}
    c.require_independent_manifests(proof.values())
    c.need(shutil.disk_usage(c.ROOT).free >= 13 * 1024**3, "Insufficient disk above the approved floor")
    c.need(not any((history / f"settings-retry-spent-{label}.json").exists() for label in (ADMISSION, MOVE_SPEND)),
           "The diagnostic or gated Move has already been attempted")
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    prefix = "picker-adapter-recipe-process-" + uuid4().hex[:12]
    evidence = history / prefix
    ns = c.load_allocator(c.ROOT, claim["name"], evidence, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)
        c.need(not (history / f"settings-retry-spent-{ADMISSION}.json").exists(), "The no-library control is already spent")

    class Run(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage no-library process diagnostic", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    evidence.mkdir()
    retained = evidence / f"{c.TEST}.apk"
    with successor.open("rb") as origin, retained.open("xb") as output:
        shutil.copyfileobj(origin, output)
    c.need(c.sha(retained) == pair[c.TEST], "Diagnostic test copy changed")
    with (evidence / f"{prefix}-artifacts.json").open("x", encoding="utf8") as record:
        json.dump(dict(source=source, priorRelease=READBACK_RELEASE, proof=proof, receiptSha256=receipt_sha), record)
        record.flush()
        os.fsync(record.fileno())

    run = Run(prefix, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == claim["api"] == 28 and
               {name: run.installed_hash(name) for name in installed} == installed, "APK or guest admission changed")

        def adb(*args, **options):
            return run.command([ns["ADB"], "-s", run.serial, *args], **options)

        def boot():
            value = adb("shell", "settings", "get", "global", "boot_count").strip()
            c.need(re.fullmatch(r"[1-9][0-9]{0,9}", value) and int(value) <= 2**31 - 1, "Android boot identity unavailable")
            return int(value)

        before_boot = boot()

        def require_boot():
            c.need(boot() == before_boot, "The no-library control changed Android boots")

        c.require_selected_cold_process(adb, None)
        grants = c.read_app_persisted_grants(adb)
        scopes = c.recipe_private_scopes(adb)
        c.need(grants == expected_grants and "library-settings" not in scopes and
               {f"library-recipe-death-{prior_readback[k]['operation']}" for k in ("old", "new")} <= scopes,
               "The retained private application or grant baseline changed")
        require_idle_installer(adb)
        flags = c.install_flags(c.TEST, installed[c.TEST], pair[c.TEST], installed[c.TEST], require_installed=True)
        c.recheck_target(run, ns)
        require_boot()
        c.require_selected_cold_process(adb, None)
        c.need(c.sha(retained) == pair[c.TEST], "The retained diagnostic test APK changed immediately before install")
        challenge = str(uuid4())
        c.spend_settings_retry(history, ADMISSION, dict(challenge=challenge, generation=run.generation, buildReceipt=receipt_sha))
        c.need(adb("install", *flags, "--no-streaming", retained, timeout=130).strip().splitlines()[-1:] == ["Success"],
               "Exact test-only diagnostic install failed")
        c.need({name: run.installed_hash(name) for name in pair} == pair and
               adb("shell", "pm", "list", "instrumentation", c.APP).strip() == f"instrumentation:{c.RUNNER} (target={c.APP})",
               "Wrong diagnostic instrumentation package")
        require_boot()
        c.require_selected_cold_process(adb, None)
        c.need(c.read_app_persisted_grants(adb) == grants, "The test-only update changed retained grants")
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", PROCESS_DIAGNOSTIC_CASE,
                     "-e", "libraryProcessDiagnostic", challenge, c.RUNNER, timeout=65, allowed=(0, 1))
        run.path("process-instrumentation.txt").write_text(output, encoding="utf8")
        pid = read_headless_diagnostic_death(output, challenge)
        c.recheck_target(run, ns)
        await_writer_exit_with_evidence(run, adb, pid, require_boot, "diagnostic-process-refusal.json")
        require_boot()
        c.need(c.recipe_private_scopes(adb) == scopes and c.read_app_persisted_grants(adb) == grants,
               "No-library control changed the private scope or retained grant inventory")
        run.save(run.path("outcomes.json"), dict(boot=before_boot, diagnosticDeath=True, scopedProcessesAbsent=True,
                 libraryRecoveryLaunched=False, replayPermitted=False), durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Verified same-boot process absence in the no-library diagnostic; no recipe or Move recovery was run.", flush=True)


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("Supply the exact build receipt, its SHA-256, and the released readback manifest")
    run_diagnostic(Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3]))
