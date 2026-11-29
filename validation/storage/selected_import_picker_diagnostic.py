"""Independently verify the no-writer two-result File picker checkpoint."""
import re

from run_isolated_selected_import_recovery_ldplayer import c, package_starts, require_instrumentation_start
from run_selected_recipe_death_ldplayer import await_writer_exit_with_evidence, require_guest_documents


CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#returnsTwoIndependentFilesResultsWithoutOpeningTheLibrary"
ADMISSION = "selected-import-independent-picker-results-v1"


def require_picker_result_proof(text, challenge, pid):
    c.need(re.fullmatch(c.UUID_TEXT, challenge) and type(pid) is int and 1 <= pid < 10**9 and text == f"{challenge}\n{pid}\n",
           "The two-result proof does not bind the exact observed app PID and challenge")
    return pid


def require_picker_preservation(before, after, proof_leaf, *, succeeded=True):
    expected = dict(before, private=before["private"] | ({proof_leaf} if succeeded else set()))
    c.need(proof_leaf not in before["private"] and after == expected,
           "The picker-only witness changed a library, private scope or persisted grant")


def run_picker_result_diagnostic(run, adb, private, current, boot, anchor, folder, inventories, challenge, admit, ended, preserve):
    """Only the already-staged independent pair may enter this named no-library-writer method."""
    c.independent_fixture_children(folder)
    c.need(re.fullmatch(c.UUID_TEXT, challenge), "Invalid no-writer challenge")
    proof = f"library-independent-results-{folder}"

    def observe():
        current()
        return dict(grants=c.read_app_persisted_grants(adb, with_created=True),
                    private=set(private("ls", "-A", "-1", "files").splitlines()),
                    catalogs=c.observe_move_folders(adb, folder, inventories[1], inventories[0], destination_first=True),
                    pointer=c.read_stable_move_leaf(private, "files/library-settings/active-library", 320),
                    documents=require_guest_documents(adb))

    before = observe()
    c.need(not {proof, f"library-import-cutover-{folder}"}.intersection(before["private"]),
           "The exact test-only private scope is already occupied")
    run.save(run.path("picker-results-before.json"), dict(before, private=sorted(before["private"])), durable=True)
    preserve()
    current()
    c.require_selected_cold_process(adb, None)
    c.need(not package_starts(adb, anchor), "A scoped app process started before the picker diagnostic")
    # The outer lane must fence shutdown and preserve the admission if dispatch is not positively reconciled.
    admit()
    output = adb("shell", "am", "instrument", "--user", "0", "-w", "-r", "-e", "class", CASE,
                 "-e", "libraryFixtureFolder", folder, "-e", "libraryImportChallenge", challenge,
                 c.RUNNER, timeout=240, allowed=(0, 1))
    run.path("picker-results-instrumentation.txt").write_text(output, encoding="utf8")
    # Record exact process termination even for a JUnit test failure; losing attribution is not an ended process.
    current()
    starts = package_starts(adb, anchor)
    pid = require_instrumentation_start(starts)
    await_writer_exit_with_evidence(run, adb, str(pid), current, "picker-results-process-refusal.json")
    current()
    c.need(package_starts(adb, anchor) == starts, "A companion app process ran outside the exact picker diagnostic")
    run.save(run.path("picker-results-process.json"), dict(pid=pid, starts=starts, boot=boot), durable=True)
    result = c.read_results(output, (CASE,))
    c.need(result in (([CASE], []), ([], [CASE])), "The picker diagnostic has no exact terminal result")
    ended()
    succeeded = result == ([CASE], [])
    after = observe()
    run.save(run.path("picker-results-after.json"), dict(after, private=sorted(after["private"])), durable=True)
    require_picker_preservation(before, after, proof, succeeded=succeeded)
    preserve()
    current()
    c.need(succeeded, "The actual two-picker diagnostic did not pass; the exact starting grants and fixtures were preserved")
    require_picker_result_proof(c.read_stable_move_leaf(private, f"files/{proof}", 64)[0], challenge, pid)
    run.save(run.path("picker-results-outcome.json"), dict(boot=boot, pid=pid, challenge=challenge, folder=folder,
             twoFilesResults=True, persistedGrantInventoryRestored=True, providerWriterInvoked=False,
             isolatedLibraryScopeCreated=False, priorAndFixturePreserved=True), durable=True)
