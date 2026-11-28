"""Read back the two spent synthetic recipe publications without opening PristinePage or replaying either writer."""
# Historical local run pins below are non-authorizing public placeholders; the private evidence is not part of this checkpoint.
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from uuid import uuid4

from run_selected_recipe_death_ldplayer import (
    COLD_RECIPE_REFUSAL, GUEST_PURPOSE, MOVE_SPEND, RECIPE_DEATH_RELEASE, c, grant_fingerprint,
    require_local_transport, require_recipe_death_handoff, require_released_slot,
)


LATEST_RELEASE = "a59e2d45973713e64d5750139191a5f17157e7aef7d3102177333df92071b56f"
LATEST_RUN = "picker-adapter-headless-writers-b1077dbff0ee"
COLD_RUN = "picker-adapter-cold-recipe-fd403e46e631"
ORIGINAL_RUN = "picker-adapter-recipe-death-8307c77e9520"


def digest(text):
    return hashlib.sha256(text.encode("ascii")).hexdigest()


def verify_publication(adb, fixture, inventory, attempt, transcript, grants, baseline, retained=None):
    folder, operation = attempt["folder"], attempt["operation"]
    c.need(re.fullmatch(c.UUID_TEXT, operation), "Wrong retained recipe ID")
    pid, pointer_sha, starting_grants_sha = c.read_recipe_writer_death(transcript, operation)
    c.need(starting_grants_sha == grant_fingerprint(baseline), "The recipe writer's starting grants changed")
    root = f"/sdcard/Documents/{folder}"
    siblings = c.independent_fixture_children(folder)
    left, right = (f"{root}/{name}" for name in siblings)
    c.need(sorted(adb("shell", "ls", "-A", "-1", root).splitlines()) == sorted(siblings), "The retained fixture siblings changed")
    marker, = (leaf for leaf in inventory if leaf.startswith("generations/"))
    c.need(c.sha(fixture / marker) == inventory[marker], "The retained predecessor fixture changed")
    predecessor = (fixture / marker).read_text(encoding="ascii")
    leaf = f"generations/{operation}.complete"
    child = c.read_selected_history_record(lambda *args: adb("shell", *args), f"{left}/{leaf}", 256)
    old, new = c.parse_move_fixture_marker(predecessor), c.parse_move_fixture_marker(child)
    c.need(new[1] == old[1] and new[2] == operation and new[3] == old[2], "The retained recipe child has the wrong ancestry")
    length, catalog_sha = int(new[4]), new[5]
    catalog = f"catalogs/{operation}.sqlite"
    stage = f"merge-staging-{operation}"
    c.verify_unchanged_settings_destination(adb, left, inventory | {leaf: digest(child), catalog: catalog_sha}, extra_names=(stage,))
    c.verify_unchanged_settings_destination(adb, right, inventory)
    c.need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage}").strip(), "The retained external stage is not empty")
    c.need(adb("shell", "stat", "-c", "%s", f"{left}/{catalog}").strip() == str(length), "Closed catalog extent changed")

    def private(*args):
        return adb("shell", "run-as", c.APP, *args)

    scope = f"files/library-recipe-death-{operation}"
    private_attempt = f"{scope}/catalog-recipe-attempts-v1/{operation}"
    settings = f"{scope}/library-settings"
    read = c.read_selected_history_record
    pointer = read(private, f"{settings}/active-library", 320)
    c.need(digest(pointer) == pointer_sha, "The recipe writer's issuing pointer changed")
    completion = c.read_bound_recipe_evidence(adb, scope, private_attempt, left, predecessor, child, catalog_sha, captured_pointer=pointer)
    exact_uri = read(private, f"{settings}/folder-grants/{pointer.splitlines()[3]}", 4352).splitlines()[3]
    after = set(baseline) | {(exact_uri, True, "com.android.externalstorage", 3)}
    c.need(exact_uri not in {item[0] for item in baseline} and after <= set(grants), "The exact fixture grant was lost or changed")
    revision_spend = read(private, f"{scope}/catalog-revision-spends/{operation}.spent", 1024)
    c.need(revision_spend == "pristinepage-catalog-revision-spent-v1\n" + predecessor + child, "The recipe revision spend changed")
    records = {"catalog.sqlite", "recipe-edit.catalog-owner", "recipe-edit.intent", "recipe-edit.complete"}
    actual = set(private("ls", "-A", "-1", private_attempt).splitlines())
    c.need(records <= actual and private("ls", "-A", "-1", f"{scope}/catalog-recipe-attempts-v1").splitlines() == [operation],
           "The unsettled recipe attempt inventory changed")
    spends = c.verify_library_move_spends(adb, private_attempt, actual - records,
                                         {leaf: (len(child.encode("ascii")), digest(child)), catalog: (length, catalog_sha)})
    node = [private("stat", "-c", "%d:%i:%h:%s", f"{private_attempt}/{name}").strip()
            for name in ("catalog.sqlite", "recipe-edit.catalog-owner")]
    c.need(node[0] == node[1] and re.fullmatch(rf"[0-9]+:[1-9][0-9]*:2:{length}", node[0]), "The exact two-link recipe catalog changed")
    if retained is not None:
        c.need(retained["pointerSha256"] == pointer_sha and retained["catalogSha256"] == catalog_sha and
               retained["revisionSpendSha256"] == digest(revision_spend) and all(
                   digest(read(private, f"{private_attempt}/{name}", 1024)) == fingerprint
                   for name, fingerprint in retained["retainedRecordHashes"].items()), "The first spent recipe lost anchored evidence")
    return tuple(sorted(after)), dict(operation=operation, writerPidFromPriorBoot=int(pid), catalogSha256=catalog_sha,
                                     pointerSha256=pointer_sha, completionSha256=completion, spends=spends)


def main():
    c.need(__debug__ and len(sys.argv) == 1 and Path.cwd().resolve() == c.ROOT and
           not any(os.environ.get(key) for key in c.LOCAL_ADB_OVERRIDES), "Require the exact assigned worktree and scoped transport")
    history = c.ROOT / "validation/raw/storage"
    previous, cold, latest = (history / name for name in (ORIGINAL_RUN, COLD_RUN, LATEST_RUN))
    original = c.settings_run_anchors(previous, RECIPE_DEATH_RELEASE)
    refusal = c.settings_run_anchors(cold, COLD_RECIPE_REFUSAL)
    recent = c.settings_run_anchors(latest, LATEST_RELEASE)
    claim, artifacts, attempt = (json.loads(recent(name)) for name in ("claim.json", "artifacts.json", "recipe-death-attempt.json"))
    first_attempt = json.loads(original("recipe-death-attempt.json"))
    recent_writer = recent("recipe-death-instrumentation.txt")
    trace = [json.loads(line) for line in recent("commands.jsonl").splitlines()]
    require_recipe_death_handoff(trace, [str(Path(claim["installation"]) / "adb.exe"), "-s", claim["serial"]], recent_writer)
    c.need(first_attempt["operation"] != attempt["operation"] and first_attempt["folder"] != attempt["folder"] and
           json.loads(recent("headless-refusal.json"))["replayPermitted"] is False and
           not any((history / f"settings-retry-spent-{label}.json").exists() for label in ("recipe-cold-headless-v2", MOVE_SPEND)),
           "Expected two distinct spent writers, with no second cold launch or Move")
    c.need(json.loads((history / "settings-retry-spent-recipe-writer-death-headless-v2.json").read_bytes()) ==
           dict(operation=attempt["operation"], folder=attempt["folder"], generation=claim["generation"]), "The exact writer spend changed")
    pair = {name: info["sha256"] for name, info in artifacts["proof"].items()}
    c.need(set(pair) == {c.APP, c.TEST}, "Ambiguous retained installed pair")
    manifest = latest / f"{latest.name}-final-manifest.json"
    snapshot = json.loads(manifest.read_bytes())["recordSnapshot"]
    prefix = "picker-adapter-recipe-readback-" + uuid4().hex[:12]
    raw = history / prefix
    ns = c.load_allocator(c.ROOT, claim["name"], raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])

    def admit(record):
        require_released_slot(ns["COORD"])
        c.verify_bound_recipe_release(claim, record, manifest, snapshot)
        require_local_transport(record)

    class Readback(c.run_type(ns, purpose=GUEST_PURPOSE, operation="PristinePage spent recipe readback", admit_released=admit)):
        def process(self, pid):
            return c.inspect_prior_pid(super().process, pid)

    raw.mkdir()
    with (raw / f"{prefix}-artifacts.json").open("x", encoding="ascii") as record:
        json.dump(dict(priorRelease=LATEST_RELEASE, firstWriterRelease=RECIPE_DEATH_RELEASE,
                       priorColdRelease=COLD_RECIPE_REFUSAL, installedSha256=pair, readOnly=True), record)
        record.flush()
        os.fsync(record.fileno())
    run = Readback(prefix, None, 0)
    try:
        c.wait_for_allocator(run, lambda: run.prepare(False, None, False), before_claim=True)
        c.recheck_target(run, ns)
        c.need(run.owned()["api"] == claim["api"] == 28 and
               {name: run.installed_hash(name) for name in pair} == pair, "The exact retained app or test APK changed")

        def adb(*args, **options):
            return run.command([ns["ADB"], "-s", run.serial, *args], **options)

        c.require_selected_cold_process(adb, None)
        before = c.read_app_persisted_grants(adb)
        old_inventory = json.loads(original("artifacts.json"))["fixture"]
        old_grants, old = verify_publication(adb, previous / "synthetic-library", old_inventory, first_attempt,
                                             original("recipe-death-instrumentation.txt"), before, (),
                                             json.loads(refusal("recipe-death-pre-reconnect.json")))
        after, new = verify_publication(adb, latest / "synthetic-library", artifacts["recipeFixture"], attempt,
                                        recent_writer, before, old_grants)
        c.recheck_target(run, ns)
        c.require_selected_cold_process(adb, None)
        c.need(before == after == c.read_app_persisted_grants(adb), "The exact two retained writable grants changed")
        run.save(run.path("outcomes.json"), {"old": old, "new": new, "grantInventoryUnchanged": True,
                 "sameBootAsWriter": False, "replayPermitted": False}, durable=True)
    finally:
        if run.claimed:
            c.close_owned(run)
    print("Both spent recipe publications and the exact two retained writable grants verified. No instrumentation or replay.", flush=True)


if __name__ == "__main__":
    main()
