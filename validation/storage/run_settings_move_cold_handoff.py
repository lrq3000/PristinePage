"""One-shot Settings Move crash and actual cold Settings recovery, on an already-qualified claim."""
import json
import re
import subprocess
from uuid import uuid4

import run_library_folder_picker_ldplayer as c
from make_library_folder_picker_fixture import GENERATION
from run_selected_recipe_death_ldplayer import await_writer_exit, await_writer_exit_with_evidence, grant_fingerprint
from run_settings_move_cold_evidence import (
    cold_settings_rows, observe_cold_move_target, observe_cold_settings_move_private, verify_cold_settings_rows,
    verify_settings_cold_transition,
)
from run_settings_move_ldplayer import publication_digest, require_clean_working_scratch, require_guest_documents


COLD_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#coldSettingsRecoversTheExactCompletedMoveWithoutWriting"
PICKER_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#checksTheBackupDeathPickerRouteWithoutSelection"
RUNNER_OWNED_PICKER_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#runnerOwnedFilesCancelsWithoutSelection"
PICKER_SELF_DEATH_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessAfterRealFilesCancellationWithoutAWrite"
PICKER_ADMISSION = "settings-move-fixture-provider-control-v1"
PICKER_DIAGNOSTIC_ADMISSION = "settings-move-files-cancel-process-diagnostic-v1"
PICKER_DIRECT_FINISH_ADMISSION = "settings-move-files-cancel-direct-finish-v1"
PICKER_RUNNER_OWNED_ADMISSION = "settings-move-files-cancel-runner-owned-v1"
PICKER_SELF_DEATH_ADMISSION = "settings-move-files-cancel-self-death-v1"
WRITER_ADMISSION = "settings-move-cold-writer-v1"
RECOVERY_ADMISSION = "settings-move-cold-recover-v1"
COLD_SPENDS = (PICKER_ADMISSION, WRITER_ADMISSION, RECOVERY_ADMISSION)
# Unlike the older best-effort event excerpt, this reports a logcat failure before trying to filter its output.
PICKER_START_EVENTS = (
    'events=$(logcat -b events -d -t 150 -v epoch -s am_proc_start:I) || exit 72; '
    r"""printf '%s\n' "$events" | grep -E ',app\.pristinepage\.debug(\.test)?(:[^, ]+)?,|$^'; """
    'status=$?; [ "$status" = 0 ] || [ "$status" = 1 ]'
)


def require_isolated_files_manifest(manifest):
    error = "The exact cold Settings test APK has a provider or lacks the one reviewed instrumentation element"
    lines = manifest.splitlines()
    elements = [(i, elem[1], elem[2]) for i, line in enumerate(lines)
                if (elem := re.fullmatch(r"( +)E: ([\w.-]+)(?: \(line=[0-9]+\))?", line))]
    runners = [(i, indent) for i, indent, kind in elements if kind == "instrumentation"]
    c.need(len(runners) == 1 and not any(kind == "provider" for _, _, kind in elements) and
           not any(value in manifest for value in ("SyntheticDocumentsProvider", f"{c.TEST}.documents",
                                                   "android.content.action.DOCUMENTS_PROVIDER")), error)
    index, indent = runners[0]
    end = next((i for i, depth, kind in elements if i > index and len(depth) <= len(indent)), len(lines))
    direct = [line for line in lines[index + 1:end] if line.startswith(indent + "  A: ")]
    for name, value in (("name", "androidx.test.runner.AndroidJUnitRunner"), ("targetPackage", c.APP)):
        needle = rf"{indent}  A: (?:http://schemas\.android\.com/apk/res/)?android:{name}(?:\(0x[0-9a-fA-F]+\))?="
        matching = [line for line in direct if re.match(needle, line)]
        c.need(len(matching) == 1 and re.fullmatch(needle + rf'"{re.escape(value)}"(?: \(Raw: "{re.escape(value)}"\))?', matching[0]), error)


def bound_cold_destination(previous, observed, path):
    old, current = set(previous), set(observed)
    new = current - old
    c.need(len(old) == len(previous) and len(current) == len(observed) and old <= current and len(new) == 1,
           "Cold Settings Move requires the complete old grant set plus one writable destination")
    uri, prefix, provider, mode, created = next(iter(new))
    c.need((prefix, provider, mode) == (True, "com.android.externalstorage", 3) and type(created) is int and created > 0,
           "The cold Settings destination did not retain the exact writable Files grant")
    c.require_bound_recipe_grant_destination(uri, path)
    return uri


def cold_settings_command(folder, issuing, activation, *, initial_grants=None, recovery=None, runner_owned=False):
    c.independent_fixture_children(folder)
    c.need(re.fullmatch(r"[a-f0-9]{64}", issuing) and type(activation) is int and 2 <= activation < 2**63 - 1 and
           (recovery is None) != (initial_grants is None), "The Settings Move witness command has ambiguous authority")
    common = ("-e", "libraryFixtureFolder", folder, "-e", "settingsMoveIssuingPointer", issuing,
              "-e", "settingsMoveIssuingActivation", str(activation))
    if recovery is None:
        c.need(re.fullmatch(r"[a-f0-9]{64}", initial_grants), "The Settings writer needs its starting grant fingerprint")
        case, specific = c.SETTINGS_MOVE_DEATH_CASE, ("-e", "settingsMoveIssuingGrantInventory", initial_grants)
    else:
        operation, pid, destination, adopted, boot = recovery
        c.need(all(re.fullmatch(c.UUID_TEXT, ident) for ident in (operation, destination)) and
               re.fullmatch(r"[1-9][0-9]{0,8}", pid) and re.fullmatch(r"[a-f0-9]{64}", adopted) and adopted != issuing and
               type(boot) is int and 0 < boot <= 2**31 - 1, "Cold Settings recovery needs the exact death handoff")
        case = COLD_CASE
        specific = ("-e", "libraryMoveDeathOperation", operation, "-e", "libraryMoveDeathPreviousPid", pid,
                    "-e", "libraryMoveDeathDestination", destination, "-e", "settingsMoveAdoptedPointer", adopted,
                    "-e", "settingsMoveBoot", str(boot))
    host = ("-e", "runnerOwnsMoveActivity", "1") if runner_owned else ()
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", case, *common, *specific, *host, c.RUNNER)


def picker_only_command(folder, *, runner_owned=False):
    c.independent_fixture_children(folder)
    route, options = (RUNNER_OWNED_PICKER_CASE, ("-e", "runnerOwnsMoveActivity", "1")) if runner_owned else (PICKER_CASE, ())
    return ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", route, "-e",
            "libraryFixtureFolder", folder, "-e", "libraryFixtureOriginal", c.synthetic_scan()[0], *options, c.RUNNER)


def read_picker_self_death(output, challenge):
    error = "Missing exact real Files cancellation and deliberate no-writer process-death evidence"
    fields = c.read_deliberate_process_death(output, PICKER_SELF_DEATH_CASE, "76", error)
    c.need(re.fullmatch(c.UUID_TEXT, challenge) and
           set(fields) == {"pickerDeathChallenge", "pickerDeathPid", "pickerDeathCanceled", "pickerDeathProvider"} and
           fields["pickerDeathChallenge"] == challenge and re.fullmatch(r"[1-9][0-9]{0,8}", fields["pickerDeathPid"]) and
           fields["pickerDeathCanceled"] == "1" and fields["pickerDeathProvider"] == "0:0:0:0", error)
    return fields["pickerDeathPid"]


def qualify_picker_self_death(run, adb, require_boot, boot, initial_grants, retained, verify_retained):
    """Exercise one real cancellation then self-death, without invoking the Move writer or recovery."""
    folder, inventory = retained
    c.independent_fixture_children(folder)
    target = f"/sdcard/Documents/{folder}"

    def preserve():
        require_boot()
        c.need(c.read_app_persisted_grants(adb, with_created=True) == initial_grants, "The exact cancellation grant inventory changed")
        c.verify_unchanged_settings_destination(adb, target, inventory)
        verify_retained()

    def epoch():
        value = adb("shell", "date", "+%s", timeout=10).strip()
        c.need(re.fullmatch(r"[0-9]{1,10}", value), "No exact Android event clock")
        return int(value)

    preserve()
    c.require_selected_cold_process(adb, None)
    before = adb("shell", PICKER_START_EVENTS, timeout=18)
    earliest = epoch()
    challenge = str(uuid4())
    run.save(run.path("picker-self-death-before.json"),
             dict(boot=boot, challenge=challenge, earliestEpoch=earliest, startEvents=before), durable=True)
    require_boot()
    c.spend_settings_retry(run.raw.parent, PICKER_SELF_DEATH_ADMISSION,
                           dict(generation=run.generation, boot=boot, folder=folder, challenge=challenge))
    command = ("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", PICKER_SELF_DEATH_CASE,
               "-e", "libraryFixtureFolder", folder, "-e", "libraryPickerDeathChallenge", challenge,
               "-e", "runnerOwnsMoveActivity", "1", c.RUNNER)
    try:
        output = adb(*command, timeout=105, allowed=(0, 1))
        run.path("picker-self-death-instrumentation.txt").write_text(output, encoding="utf-8")
        pid = read_picker_self_death(output, challenge)
        require_boot()
        await_writer_exit_with_evidence(run, adb, pid, require_boot, "picker-self-death-process-refusal.json")
        cutoff = epoch() + 1
        after = adb("shell", PICKER_START_EVENTS, timeout=18)
        run.save(run.path("picker-self-death-after.json"),
                 dict(boot=boot, exclusiveCutoffEpoch=cutoff, startEvents=after), durable=True)
        attributed, = picker_process_attribution([dict(pid=int(pid), name=c.APP)], before, after, earliest, cutoff)
        c.need(attributed.get("attribution") == "matched-start-event",
               "The armed PID is not uniquely attributed to the exact instrumented application")
    finally:
        preserve()
    c.require_selected_cold_process(adb, pid)
    require_boot()
    run.save(run.path("picker-self-death-outcome.json"),
             dict(boot=boot, challenge=challenge, pid=pid, attribution=attributed, grantsUnchanged=True, fixtureUnchanged=True,
                  allPackagesAndPidAbsent=True, providerCounts=[0, 0, 0, 0], writerLaunched=False, recoveryLaunched=False),
             durable=True)


def require_returned_picker_refusal(rows, folder, transcript):
    """Confirm the retained attempt spent only cancel-and-return, never a Move or recovery launch."""
    picker = list(picker_only_command(folder))
    seen = [i for i, row in enumerate(rows) if "instrument" in row["argv"]]
    c.need(len(seen) == 1 and rows[seen[0]].get("exit") == 0 and rows[seen[0]]["argv"] == picker and
           rows[seen[0]].get("stdout") == transcript and c.read_results(transcript, (PICKER_CASE,)) == ([PICKER_CASE], []),
           "The retained cancelled Files instrumentation is not exact")
    absence, _ = c.selected_process_absence_command(None)
    after = rows[seen[0] + 1:]
    c.need(1 <= len(after) <= 64 and all(row["argv"] == list(absence) and row.get("exit") == 71 and
           row.get("stdout") == "selected-processes-refused:package-present\n" for row in after),
           "The released cancellation was not a bounded process-presence refusal")


def confirm_no_writer_files_cancellation(run, adb, require_current, boot, grants, verify_retained, *, retained=None, require_boot=None,
                                        runner_owned=False):
    """Qualify actual Files and package exit without spending the writer or adding a URI grant."""
    require_current()
    doc = require_guest_documents(adb)
    if retained is None:
        folder = "PristinePage-tree-" + uuid4().hex[:12]
        target = f"/sdcard/Documents/{folder}"
        fixture = run.raw / "component-control-fixture"
        inventory = c.make_fixture(fixture, with_scan=True, library=str(uuid4()))
        c.need(require_guest_documents(adb) == doc, "The synthetic Files staging parent changed")
        c.stage_synthetic_files(adb, fixture, target, inventory)
        admission = PICKER_ADMISSION
    else:
        c.need(require_boot is not None, "The direct Activity finish needs an independent boot check")
        folder, inventory = retained
        c.independent_fixture_children(folder)
        target = f"/sdcard/Documents/{folder}"
        c.verify_unchanged_settings_destination(adb, target, inventory)
        admission = PICKER_RUNNER_OWNED_ADMISSION if runner_owned else PICKER_DIRECT_FINISH_ADMISSION
    verify_retained()
    require_current()
    c.spend_settings_retry(run.raw.parent, admission, dict(generation=run.generation, boot=boot, folder=folder))
    case = RUNNER_OWNED_PICKER_CASE if runner_owned else PICKER_CASE
    output = adb(*picker_only_command(folder, runner_owned=runner_owned), timeout=105, allowed=(0, 1))
    run.path("fixture-provider-picker-instrumentation.txt").write_text(output, encoding="utf8")
    c.need(c.read_results(output, (case,)) == ([case], []), "The real no-writer Files control did not cancel")
    if retained is None:
        await_writer_exit(adb, None)
    else:
        await_writer_exit_with_evidence(run, adb, None, require_boot, "fixture-provider-picker-process-refusal.json")
    require_current()
    c.need(c.read_app_persisted_grants(adb, with_created=True) == grants and require_guest_documents(adb) == doc,
           "The no-writer Files control changed the exact grants or Documents parent")
    c.verify_unchanged_settings_destination(adb, target, inventory)
    verify_retained()
    run.save(run.path("fixture-provider-picker-confirmed.json"),
             dict(boot=boot, closedWithoutSelection=True, packagesAbsent=True, providerWritePermitted=False), durable=True)


def picker_process_attribution(processes, before, after, earliest, latest):
    event = re.compile(r"([0-9]+)(?:\.[0-9]+)?\s+[0-9]+\s+[0-9]+\s+I am_proc_start:\s*"
                       r"\[0,([1-9][0-9]{0,8}),[1-9][0-9]*,([^,]+),([^,]{1,100}),([^,\]]{1,300})\]")
    eligible = []
    if before is not None and after is not None and earliest is not None and latest is not None and 0 <= latest - earliest <= 150:
        old = set(before.splitlines())
        for line in after.splitlines():
            match = event.fullmatch(line.strip())
            # The upper bound is read before that particular ps sample. Reject its whole boundary second.
            if line not in old and match and earliest <= int(match[1]) < latest:
                eligible.append((int(match[2]), *match.groups()[2:]))
    result = []
    for process in processes:
        matches = [(reason, component) for pid, name, reason, component in eligible
                   if (pid, name) == (process["pid"], process["name"])]
        if len(matches) == 1:
            reason, component = matches[0]
            result.append(dict(process, attribution="matched-start-event", reason=reason, component=component))
        else:
            result.append(dict(process, attribution="unattributed"))
    return result


def require_picker_activity_diagnosis(rows, folder, transcript, immediate, terminal, before, after, earliest, first, last):
    """A changed test host is justified only by an attributed companion Activity after the single cancelled chooser."""
    launches = [row for row in rows if "instrument" in row["argv"]]
    c.need(len(launches) == 1 and launches[0].get("exit") == 0 and
           launches[0]["argv"] == list(picker_only_command(folder)) and launches[0].get("stdout") == transcript and
           c.read_results(transcript, (PICKER_CASE,)) == ([PICKER_CASE], []),
           "The diagnostic does not show exactly one passing Files cancellation")
    samples = [picker_process_attribution(processes, before, after, earliest, cutoff)
               for processes, cutoff in ((immediate, first), (terminal, last))]
    c.need(len(samples[0]) == 1 and samples[0] == samples[1] and samples[0][0]["name"] == c.TEST and
           samples[0][0].get("reason") == "activity" and samples[0][0].get("component") ==
           f"{c.TEST}/androidx.test.core.app.InstrumentationActivityInvoker$EmptyActivity",
           "The same surviving test package process was not uniquely attributed to the AndroidX companion Activity")


def normalize_picker_command_exit(command, argv, **options):
    try:
        return command(argv, **options)
    except AssertionError as failure:
        # The shared allocator expresses unexpected process exits as its exact traced command entry.
        # Do not translate any other internal assertion or target/lifecycle failure.
        entry = failure.args[0] if len(failure.args) == 1 else None
        if type(entry) is not dict or entry.get("argv") != list(map(str, argv)) or type(entry.get("exit")) is not int:
            raise
        raise subprocess.CalledProcessError(entry["exit"], argv) from failure


def record_picker_probe(run, require_boot, name, probe):
    """Save each independent read-only observation even if the next ADB command loses its response."""
    require_boot()
    try:
        value = probe()
    except (RuntimeError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as failure:
        run.save(run.path(f"picker-diagnostic-{name}.json"),
                 dict(status="unknown", failureType=type(failure).__name__), durable=True)
        return None
    run.save(run.path(f"picker-diagnostic-{name}.json"), dict(status="observed", value=value), durable=True)
    return value


def diagnose_no_writer_files_cancellation(run, adb, observe_adb, require_current, require_boot, boot, grants, retained, verify_retained):
    """Run only an observational cancel-with-diagnostics control on the already staged synthetic fixture."""
    folder, inventory = retained
    target = f"/sdcard/Documents/{folder}"
    verify_retained()
    c.verify_unchanged_settings_destination(adb, target, inventory)
    require_current()
    def probe(name, operation):
        return record_picker_probe(run, require_boot, name, operation)

    def device_epoch():
        epoch = observe_adb("shell", "date", "+%s", timeout=10).strip()
        c.need(re.fullmatch(r"[0-9]{1,10}", epoch), "No exact Android event clock")
        return int(epoch)

    before = probe("before-start-events", lambda: observe_adb("shell", PICKER_START_EVENTS, timeout=15))
    earliest = probe("before-epoch", device_epoch)
    c.need(before is not None and earliest is not None, "The diagnostic cannot prove its event window before opening Files")
    require_current()
    c.spend_settings_retry(run.raw.parent, PICKER_DIAGNOSTIC_ADMISSION, dict(generation=run.generation, boot=boot, folder=folder))
    result = adb(*picker_only_command(folder), timeout=105, allowed=(0, 1))
    run.path("picker-diagnostic-instrumentation.txt").write_text(result, encoding="utf8")
    def observe_absence():
        await_writer_exit(observe_adb, None)
        return True

    immediate_epoch = probe("immediate-before-epoch", device_epoch)
    immediate = probe("immediate-processes", lambda: c.observe_selected_writer_processes(observe_adb, None))
    absence_verified = probe("absence", observe_absence)
    terminal_epoch = probe("terminal-before-epoch", device_epoch)
    terminal = probe("terminal-processes", lambda: c.observe_selected_writer_processes(observe_adb, None))
    after = probe("after-start-events", lambda: observe_adb("shell", PICKER_START_EVENTS, timeout=15))
    require_boot()
    c.need(c.read_results(result, (PICKER_CASE,)) == ([PICKER_CASE], []) and
           c.read_app_persisted_grants(adb, with_created=True) == grants,
           "The diagnostic cancellation or preserved grants changed")
    # The existing private/provider preservation checks do not require package launch or any writable access.
    c.verify_unchanged_settings_destination(adb, target, inventory)
    verify_retained()
    attributed = [None if sample is None else picker_process_attribution(sample["packageProcesses"], before, after, earliest, cutoff)
                  for sample, cutoff in ((immediate, immediate_epoch), (terminal, terminal_epoch))]
    run.save(run.path("picker-diagnostic-outcome.json"), dict(boot=boot, immediate=attributed[0], terminal=attributed[1],
             absenceVerified=absence_verified is True, pickerReturned=True,
             providerWriterLaunched=False, recoveryLaunched=False, grantsUnchanged=True, fixtureUnchanged=True), durable=True)


def exercise_cold_settings(run, adb, private, require_boot, boot, grants, ordinary, source_catalog, *, runner_owned=False):
    build, ordinary_folder, prior_id, ordinary_baseline, previous = ordinary
    prior = previous["private"]
    pointer, activation = prior["active"], 3
    issuing_digest = publication_digest(pointer)
    source_uri = prior["records"]["destination_grant"].splitlines()[3]
    source_marker = previous["publication"]["child_marker"]
    source_id = c.parse_move_fixture_marker(source_marker)[1]
    original_digest, original_bytes, _ = c.synthetic_scan(alternate=True)
    original = len(original_bytes), original_digest
    c.need(tuple(previous["publication"]["payloads"][f"objects/{original_digest}"]) == original and
           any(item[0] == source_uri and item[1:4] == (True, "com.android.externalstorage", 3) for item in grants),
           "The original Settings Move no longer supplies the exact writable source and incoming original")
    source_identity = tuple(previous["publication"]["payloads"][f"catalogs/{prior_id}.sqlite"])
    c.need((source_catalog.stat().st_size, c.sha(source_catalog)) == source_identity, "The retained source catalog changed")
    source_rows = cold_settings_rows(source_catalog)
    require_boot()
    c.require_selected_cold_process(adb, None)
    require_clean_working_scratch(private)
    files = set(private("ls", "-A", "-1", "files").splitlines())
    c.need("library-working-scratch" in files and c.read_app_persisted_grants(adb, with_created=True) == grants,
           "Cold Settings requires the exact starting grants and existing clean scratch")
    documents = require_guest_documents(adb)

    def same_source():
        c.need(require_guest_documents(adb) == documents, "The guest-local Documents parent changed")
        publication = c.observe_move_folders(adb, ordinary_folder, build["sourceInventory"], build["destinationInventory"],
                                             operation=prior_id, baseline=ordinary_baseline)
        c.need(json.loads(json.dumps(publication)) == previous["publication"], "The retained ordinary source or its predecessor changed")
        return publication

    original_scope = c.observe_move_private(private, ordinary_folder, prior_id,
        c.parse_move_fixture_marker(same_source()["source_marker"])[2], previous["publication"]["payloads"], settings_move=True)
    c.need(json.loads(json.dumps(original_scope)) == prior, "The active selection or earlier acknowledged journal changed")
    c.need(not any((run.raw.parent / f"settings-retry-spent-{spend}.json").exists() for spend in (WRITER_ADMISSION, RECOVERY_ADMISSION)),
           "A cold Settings phase is already spent")
    folder = "PristinePage-tree-" + uuid4().hex[:12]
    target_name, _ = c.independent_fixture_children(folder)
    destination_id = str(uuid4())
    fixture = run.raw / "cold-settings-destination"
    inventory = c.make_fixture(fixture, with_scan=True, library=destination_id)
    destination_rows = cold_settings_rows(fixture / f"catalogs/{GENERATION}.sqlite")
    c.need(source_id != destination_id and len(destination_rows) == 2 and len(source_rows) == 4 and
           source_rows[:2] == destination_rows and f"objects/{original_digest}" not in inventory,
           "The new destination does not have the exact matching base scan")
    parent = f"/sdcard/Documents/{folder}"
    target = f"{parent}/{target_name}"
    grants_digest = grant_fingerprint(tuple(row[:-1] for row in grants))
    require_boot()
    c.require_selected_cold_process(adb, None)
    c.need(require_guest_documents(adb) == documents, "The staging parent changed")
    adb("shell", "mkdir", parent)
    c.stage_synthetic_files(adb, fixture, target, inventory)
    baseline = observe_cold_move_target(adb, folder, inventory)
    run.save(run.path("cold-settings-destination-before.json"), dict(folder=folder, inventory=inventory,
             boot=boot, baseline=baseline, issuingPointerSha256=issuing_digest), durable=True)
    require_boot()
    c.need(c.read_app_persisted_grants(adb, with_created=True) == grants and
           c.read_selected_history_record(private, "files/library-settings/active-library", 320) == pointer,
           "The exact starting selection or grant set changed")
    c.require_selected_cold_process(adb, None)
    phase, operation, pid = "writer-unconfirmed", None, None
    c.spend_settings_retry(run.raw.parent, WRITER_ADMISSION, dict(generation=run.generation, folder=folder, boot=boot))
    try:
        writer = cold_settings_command(folder, issuing_digest, activation, initial_grants=grants_digest, runner_owned=runner_owned)
        output = adb(*writer, timeout=240, allowed=(0, 1))
        run.path("cold-settings-writer-instrumentation.txt").write_text(output, encoding="utf8")
        operation, pid, reported_pointer, reported_grants, writes = c.read_settings_move_writer_death(output, source_id, destination_id)
        c.need(reported_pointer == issuing_digest and reported_grants == grants_digest,
               "The armed writer did not bind the exact issuing selection")
        phase = "writer-death-observed"
        require_boot()
        await_writer_exit_with_evidence(run, adb, pid, require_boot, "cold-settings-writer-process-refusal.json")
        require_boot()
        phase = "writer-absence-verified"
        complete_grants = c.read_app_persisted_grants(adb, with_created=True)
        destination_uri = bound_cold_destination(grants, complete_grants, target)
        same_source()

        def target_publication():
            return observe_cold_move_target(adb, folder, inventory, operation=operation, baseline=baseline, original=original)

        published = target_publication()
        nodes = {leaf: published["nodes"][leaf]["node"][:2] for leaf in published["payloads"]}

        def evidence(adopted):
            return observe_cold_settings_move_private(private, prior, prior_id, operation, published["payloads"], nodes, adopted=adopted)

        before = evidence(False)
        pending = c.verify_pending_move_private(before, source_marker=source_marker, destination_marker=published["predecessor"],
            child_marker=published["child"], source_uri=source_uri, destination_uri=destination_uri, boot=boot,
            operation=operation, issuing_pointer_sha256=issuing_digest, issuing_activation=activation)
        leaf = f"catalogs/{operation}.sqlite"
        catalog = run.path("cold-settings-child-catalog.sqlite")
        adb("pull", f"{target}/{leaf}", catalog, timeout=25)
        size, digest = published["payloads"][leaf]
        c.need((catalog.stat().st_size, c.sha(catalog)) == (size, digest), "The closed cold Settings catalog changed")
        verify_cold_settings_rows(destination_rows, source_rows, cold_settings_rows(catalog))
        run.save(run.path("cold-settings-pre-recovery.json"), dict(boot=boot, operation=operation, writerPid=pid,
            writerProviderMutationCalls=writes, prior=before, published=published, expectedAdoptedPointer=pending[1],
            completionSha256=pending[0], grants=complete_grants), durable=True)
        require_boot()
        c.need(c.read_app_persisted_grants(adb, with_created=True) == complete_grants and
               set(private("ls", "-A", "-1", "files").splitlines()) == files and
               c.read_selected_history_record(private, "files/library-settings/active-library", 320) == before["active"],
               "The activation, grants or private scope changed before Settings recovery")
        require_boot()
        c.require_selected_cold_process(adb, pid)
        c.spend_settings_retry(run.raw.parent, RECOVERY_ADMISSION, dict(generation=run.generation, boot=boot, operation=operation, writerPid=pid))
        phase = "recovery-unconfirmed"
        recover = cold_settings_command(folder, issuing_digest, activation,
            recovery=(operation, pid, destination_id, publication_digest(pending[1]), boot), runner_owned=runner_owned)
        output = adb(*recover, timeout=180, allowed=(0, 1))
        run.path("cold-settings-recovery-instrumentation.txt").write_text(output, encoding="utf8")
        c.need(c.read_results(output, (COLD_CASE,)) == ([COLD_CASE], []), "Cold recovery did not pass in actual Settings")
        phase = "recovery-returned"
        require_boot()
        await_writer_exit_with_evidence(run, adb, pid, require_boot, "cold-settings-recovery-process-refusal.json")
        require_boot()
        same_source()
        after = evidence(True)
        verify_settings_cold_transition(before, after, pending[1])
        ack = c.verify_move_acknowledgment(pending, after["active"], after["records"]["completion"], after["acknowledgment"])
        c.need(target_publication() == published and c.read_app_persisted_grants(adb, with_created=True) == complete_grants and
               set(private("ls", "-A", "-1", "files").splitlines()) == files,
               "Settings recovery changed provider bytes, file nodes, grant lifetime or the private scope")
        require_boot()
        c.require_selected_cold_process(adb, pid)
        return dict(boot=boot, operation=operation, private=after, published=published, destinationCatalogSha256=digest,
            grants=complete_grants, completionSha256=pending[0], acknowledgmentSha256=ack,
            writerProviderMutationCalls=writes, recoveryProviderMutationCalls=[0, 0, 0], sourcePreserved=True, replayPermitted=False)
    except Exception as failure:
        run.save(run.path("cold-settings-refusal.json"), dict(lastPhase=phase, failureType=type(failure).__name__,
                 writerPid=pid, operation=operation, preservation="unverified", replayPermitted=False), durable=True)
        raise
