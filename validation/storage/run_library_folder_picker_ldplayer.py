"""Verify the real Files folder handoff on one allocator-owned PristinePage app guest."""

from argparse import ArgumentParser
from contextlib import closing
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
import time
from urllib.parse import quote, unquote
import uuid

from make_library_folder_picker_fixture import make_fixture, synthetic_scan
from retain_test_apk import retain_apk
from run_library_restore_ldplayer import close_owned, inspect_prior_pid, read_results, wait_for_allocator

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "validation/providers"))
from run_local_ocr_airplane import LOCAL_ADB_OVERRIDES, verify_target
from run_local_ocr_guest import (
    APP, TEST, RUNNER, check_installed_pair, exact_apk, install_flags, load_allocator, need, run_type, sha,
)

FILES_CASE = ("app.pristinepage.LibraryFolderFilesJourneyTest"
              "#actualFilesGrantReopensAfterActivityRecreationAndRevocationFailsClosed")
DESCRIPTOR_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#exactFilesTreeExposesSyncableDirectoryDescriptors"
ANCESTRY_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#exactFilesTreeProvesManagedDirectoryAncestry"
ANCESTRY_GRANT_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#persistsExactFilesReadForColdAncestry"
ANCESTRY_COLD_CASE = "app.pristinepage.LibraryProviderAncestryColdTest#provesManagedAncestryWithoutEffectiveWrite"
INDEPENDENT_GRANT_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#persistsIndependentFilesRootsAndAnchor"
INDEPENDENT_DERIVED_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#separatesIndependentlySelectedRootsWithoutAParentGrant"
SELECTED_APPEND_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#selectedFilesMergeAppendsOnlyTheMissingOriginalAndKeepsItsPredecessor"
SELECTED_REPEAT_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#selectedFilesMergeCanAppendTwiceWithoutReusingAnOlderStage"
SELECTED_DEATH_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessAfterSelectedAppendCompletionBeforeDelivery"
SELECTED_DEATH_RECOVERY_CASE = "app.pristinepage.LibrarySelectedAppendDeathRecoveryTest#coldProcessInspectsCompletedSelectedAppendWithoutReplay"
SELECTED_RECIPE_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#oneFilesSelectionPublishesOnlyAClosedEditedCatalog"
BOUND_RECIPE_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#selectedRecipeReceiptBindsTheExactIssuingActivation"
ADVANCED_RECIPE_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#selectedRecipeAdvancesOnlyTheVerifiedDirectSuccessor"
DETACHED_RECIPE_PASSED = "4217fc17c82f844e6b261c59d3aba864bdc2fca24900d610f863070d760078f3"
BOUND_RECIPE_READBACK = "7752ad1d2608da23c5006622340e912526755103b1a76c69c335ffa7bed7dd81"
SELECTED_RECIPE_BASELINE = "6e8a2b6c8dfdc36c323c548667045688a0f7a5024386e610c5616892708ff794"
SELECTED_RECIPE_BOOT_REFUSAL = "3eebda9fc80c090ec377221082f6e715af1c232066bf425daf1cb4108474e7e9"
SELECTED_RECIPE_FRESH_GUEST_KEY = "824a07547898a7b9bc91be9de2c5c25de8131ab7f49b8abfc48d90855a54d2dc"
INDEPENDENT_COLD_CASE = "app.pristinepage.LibraryProviderAncestryColdTest#twoIndependentFilesRootsRequireDisjointPhysicalAncestry"
INDEPENDENT_CHILDREN = ("Library-Left", "Library-Right")
WORKING_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#populatingAWorkingRoomCatalogDoesNotMaterializeTheOriginal"
ACTIVATION_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#defaultAppGraphUsesItsDurableActivationBeforeAndAfterActivityRecreation"
SELECTED_CATALOG_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#durableFolderSelectionReopensExactCatalogAndRefusesRevocation"
ACTIVATION_COMPATIBILITY = (
    "app.pristinepage.SettingsNavigationTest#libraryBackupRequiresAnExplicitConfirmationAndCanBeCanceledInSettings",
    "app.pristinepage.ApplicationCompositionTest#firstActivationPreservesAPopulatedStoreOpenedByThePreviousComposition",
    "app.pristinepage.ApplicationCompositionTest#corruptSelectionRefusesBeforeCreatingTheDefaultStore",
    "app.pristinepage.ApplicationCompositionTest#aFolderSelectionWithLostSupportNeverOpensTheDefaultStore",
    "app.pristinepage.ApplicationCompositionTest#failedRecoveryDoesNotCacheReadinessAndTheSameRootCanRetry",
    "app.pristinepage.ApplicationCompositionTest#cancellationDuringIoDeliveryLeavesNoCachedCanceledGraphAndAllowsRetry",
    "app.pristinepage.ApplicationCompositionTest#aStalePhotoResultCannotBootstrapOrAccessTheDefaultGraph",
    "app.pristinepage.DocumentCatalogIntegrationTest#committedMixedSelectionReopensWithExactOrderedPageMetadataWithoutProviderReads",
    "app.pristinepage.EditorPersistenceIntegrationTest#applicationSavesThenReopensTheExactRecipeAndRendersItsUnchangedSource",
    "app.pristinepage.PhotoResultRoutingTest#idOnlySavedRequestAndRegistryRestoreKeepTheOriginalRoomBatch",
    "app.pristinepage.PhotoResultRoutingTest#scopedPickerStateReopensOnlyItsExactRoutingIdentity",
    "app.pristinepage.LibraryPickerBindingTest#restoredScopedFilesRegistrationClaimsOnlyItsQueuedResult",
    "app.pristinepage.LibraryPickerBindingTest#libraryBackupRegistryDeliversOnlyTheLaunchedWritableSelection",
    "app.pristinepage.ApplicationCompositionTest#aColdBackupReceiptLookupNeverOpensRoomOrTheProvider",
    "app.pristinepage.ApplicationCompositionTest#anEditorContinuationCannotReadSaveOrRenderUnderAnotherActivation",
    "app.pristinepage.ApplicationCompositionTest#anAtelierChooserBelongsToTheDraftAndItsIssuingActivation",
    "app.pristinepage.ApplicationCompositionTest#onlyTheIssuedCameraRequestCanDiscardItsHandoff",
    "app.pristinepage.ApplicationCompositionTest#atelierSaveRefusesAReplacementRevisionAndCanReadBackOnlyTheExactReceipt",
    "app.pristinepage.ApplicationCompositionTest#batchDonePreviewAndUndoCannotDeliverAfterTheirIssuingActivationChanges",
    "app.pristinepage.ApplicationCompositionTest#aThumbnailCannotDeliverPixelsAfterItsLibraryActivationChanges",
    "app.pristinepage.ApplicationCompositionTest#aTextSaveResultFromAnObsoleteActivationNeverReachesItsTransfer",
    "app.pristinepage.ApplicationCompositionTest#anObsoleteAlbumReviewCannotLoadSameIdsFromTheDefaultStore",
    "app.pristinepage.LibraryPickerBindingTest#savedEditorNeedsItsIssuingActivationAndLegacyIdsCannotReopen",
    "app.pristinepage.LibraryPickerBindingTest#savedHomeNavigationRequiresAnExactActivationButLegacyChooserIdentityRemainsSeparate",
    "app.pristinepage.LibraryPickerBindingTest#malformedHomeNavigationDoesNotDiscardAnExactQueuedFilesIdentity",
    "app.pristinepage.EditorHostTest#retainedEditorSurvivesRecreationAndBackgroundWithoutSavingOrRetainingDisplayAllocations",
    "app.pristinepage.LibraryEditorJourneyTest#nonfirstPageAppliesAndRecreatesThroughDefaultNavigationThenReturnsToThatSamePage",
    "app.pristinepage.RenderCoordinatorIntegrationTest#realPrivateSourceRendersThenReopensWithoutProviderAccessOrSourceMutation",
)
WRITE_PROBE_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#grantedTreeCanStageAndPublishOneSyntheticFileWithoutOverwriting"
BACKUP_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#defaultLibraryExportsItsOriginalAndAcceptedEditIntoANewFilesBackup"
DEFAULT_EMPTY_MOVE_CASE = ("app.pristinepage.LibraryFolderFilesJourneyTest"
                           "#defaultMoveToAnEmptyFilesFolderReopensTheSavedScanAndPreservesTheDefaultCopy")
SETTINGS_BACKUP_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsPublishesOneBackupOfTheSyntheticDefaultLibrary"
SETTINGS_PICKER_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#settingsOpensAndCancelsFilesWithoutStartingABackup"
MAIN_SETTINGS_OPEN_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#mainSettingsOpensAnExistingLibraryAndReturnsToTheUnchangedDefault"
MAIN_SETTINGS_APPLY_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#mainSettingsAppliesOneSelectedEditAndReopensTheSamePage"
SETTINGS_OPEN_CANCELED_GUEST = "agent-pristinepage-tree-d5eac64d59bd"
SETTINGS_OPEN_CANCELED_RUN = "picker-adapter-library-tree-14e34a5f3966"
SETTINGS_OPEN_NAVIGATION_RUN = "picker-adapter-library-tree-244aa1a50b23"
SETTINGS_OPEN_NAVIGATION_MANIFEST = "77783b3e16115c3441f36071f91d1e377ae6dc615a1038a6b8083c9fcbe8b9fc"
SETTINGS_OPEN_MENU_MANIFEST = "a0aa2831e567babf6319c43825e1b17cfa01b5159adc7d38a9eaa16ac80d74ff"
SETTINGS_OPEN_PASS_RUN = "picker-adapter-library-tree-ac053d11fb43"
SETTINGS_OPEN_PASS_MANIFEST = "332fd154cb07ef0a27352d32bf0a6a0d888178e32e5ba3c05a58cfd05798e44c"
SETTINGS_APPLY_COLD_RUN = "picker-adapter-library-tree-4db9216db4be"
SETTINGS_APPLY_COLD_MANIFEST = "fa877750cf04d08c37fefed8dbda943883742372d163065b046fdeb4437973a2"
SETTINGS_APPLY_NAVIGATION_RUN = "picker-adapter-library-tree-4cf8aff1e6b0"
SETTINGS_APPLY_NAVIGATION_MANIFEST = "ea9c3c036f4bece7810571fbbc51d0eca28678db920dc00d01216a8f37a7a476"
SETTINGS_OPEN_REFUSALS = {
    SETTINGS_OPEN_NAVIGATION_MANIFEST: (SETTINGS_OPEN_NAVIGATION_RUN, "synthetic folder", "Documents / android:id/title", None),
    SETTINGS_OPEN_MENU_MANIFEST: ("picker-adapter-library-tree-0d2c964e72ee", "root drawer",
                                  "Masquer mém. stock. int. / android:id/title", SETTINGS_OPEN_NAVIGATION_MANIFEST),
}
SETTINGS_RECOVERY_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#coldSettingsRecoversTheExactCompletedBackupWithoutWriting"
BACKUP_DEATH_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessAfterBackupCommitBeforeDelivery"
BACKUP_DEATH_RECOVERY_CASE = "app.pristinepage.LibraryBackupDeathRecoveryTest#coldProcessInspectsInterruptedDeliveryWithoutReplay"
BACKUP_PRE_MARKER_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessAfterPayloadBeforeTheCompletionMarker"
BACKUP_PRE_MARKER_RECOVERY_CASE = "app.pristinepage.LibraryBackupDeathRecoveryTest#coldProcessKeepsInterruptedPublicationUnresolvedWithoutReplay"
BACKUP_DEATH_PICKER_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#checksTheBackupDeathPickerRouteWithoutSelection"
SETTINGS_WITNESS_FILE = "files/library-settings-native-witness"
SETTINGS_COMPLETED_MANIFEST = "cee6ac3fd210d2b36c64dff1b534830368b2677e5ea5b36b1555dc2a15c0029a"
SETTINGS_COLD_MANIFEST = "ae398db885ea47ac131838a3011766e69d4984be224188b1a282ad8d5190adc5"
BACKUP_DEATH_PICKER_FAILURE = "e5deb5f75e5e53dae04a8a655d6f9bfde2671e824876a155564a4323b3a156b0"
BACKUP_MANUAL_CONTROL_FAILURE = "08fe10503d488aa4ec3775157a7d8b2690be375908cb2c7194def2dd6cf64002"
BACKUP_DIRECT_CONTROL_PASS = "b2ac8b7795cb08629b3eb0cf888b1467a464ef8b36810afa76de07acae0d7e24"
BACKUP_DEATH_RECEIPT_ONLY = "b6f9e9329f39c067cecdb1c1130b9f8f28bf65492e17709750c89d38bdfa86cd"
ANCESTRY_GRANT_REFUSAL = "3271a4ebf9f4e0c55a25202fecfc160fef75626fe07ab027c767b7c2ce0b8fd1"
ANCESTRY_FINISHED_GRANT_REFUSAL = "0a2fb4828173346ad9d01ff59d00449ce48c48827d38c1c1882e66dcc6f5083e"
ANCESTRY_EXISTING_GRANT_REFUSAL = "3e3e68c579d04a3dd6c69627b8d30ea0ac151ac9096519c5d0d626b748486076"
ANCESTRY_RETAINED_HANDOFF = "9775b7bb50d47222094d4db81e5cc81ccc40958d1e53d803a938a0b886ccb958"
ANCESTRY_COLD_PASSED = "fdc2edc0be9d2ae93fbbb73900dec9d7952df5f5850a8637ded399782fcec705"
CAPACITY_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#actualFilesCapacityRefusesBeforePublication"
CAPACITY_PASSED = "1e113e46b58e2926ef74e36f4b1e72e32ba38b453602b6a4051b21ac9e5cc665"
BACKUP_DELIVERY_RECOVERY_PASSED = "94965983c698ea277722e113dfd130d7d1df1cf9ee0cdf2dc40ce62bbf626981"
PRE_MARKER_READ_TIMEOUT = "941ce5c60e6db39b3a1e41135f1dfd59bf65766836f56c0e26e643163b3bbd08"
PRE_MARKER_WRITER_STOPPED = "b03c132101aeb5f3f7169230c81533675c3fc5901176d79a6b3231ce4da2e792"
PRE_MARKER_RECOVERY_PASSED = "c5919cf91cda1c7222554f32fc7d339b0870458922dc2279090840eb16101535"
INDEPENDENT_FIRST_PICKER_REFUSAL = "2bf9bd0595719b47826ce3f9d0460791599ddbdaf11aef0666a04a3e7bde0f7e"
INDEPENDENT_GRANTS_RETAINED = "f8d8e889ef209c4aaba178c9737d16881ee3afb362cd67ec621ce59793886084"
INDEPENDENT_COLD_PASSED = "10354effa50ebdf210c7d4d8b5d1fd2709a9388b779414518c2674ffc309095b"
INDEPENDENT_DERIVED_PASSED = "550461e2206a8f887853ded659da4a494215144c64ba53f14f22a5212d3ccdd9"
INDEPENDENT_SHARED_READER_PASSED = "8fbc16be139aa19e4e81d73e2c48ebf0e41199ba42500cfcbcf0df5a47b15081"
INDEPENDENT_CLOSED_DRY_RUN_PASSED = "8730d1669c0f61f82d07eb2ee8d4bcd3d3bd762fed8e73317660e0e640a478db"
SELECTED_APPEND_HOST_REFUSAL = "ea076b07261c53b5d5f3aea812717dc5f974dec05675c5ff8065c0802fd986f4"
SELECTED_APPEND_PASSED = "3498e3282d00a523ed7257524afbe2d357c10bec999e617244bead1a2f1e16a7"
SELECTED_REPEAT_PASSED = "0857432a8308f790866e60559db02729f92bfdacca4a20fc144278c1e1a86200"
SELECTED_DEATH_COLD_REFUSED = "659fbf69c85ca0c8e22a271b57a065706aae28a3b898a54e927d500219fe67fe"
UUID_TEXT = r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"
URI_PERMISSIONS_HEADER = "ACTIVITY MANAGER URI PERMISSIONS (dumpsys activity permissions)"
BACKUP_ORIGINAL = "ebd602840377a3b3cf763cb6828fee67861ff77c444e8fe5894457ef6d99a24d"
OCR_ACTIVATION_CASES = tuple(f"app.pristinepage.ocr.OcrWorkManagerIntegrationTest#{method}" for method in (
    "sameActivationKeepsTheLiveWakeButAnotherActivationDoesNotShareIt",
    "invalidInputFailsBeforeExecutingTheStandardOcrWorker",
    "coldLegacyAndStaleWakesLeaveAnExistingDefaultGraphUnopened",
    "pendingTileUsesOnlyTheLiveWakeForItsSuppliedGeneration",
)) + ("app.pristinepage.ApplicationCompositionTest#aColdWorkerCannotCreateOrBorrowADefaultLibraryUntilTheExactActivationExists",)
OCR_SAVE_CASE = "app.pristinepage.ocr.LocalOcrImportJourneyTest#importedScansAreRecognizedAutomaticallyAndHomeOpensTheSecondPage"
OCR_REDISCOVERY_CASE = (
    "app.pristinepage.ocr.LocalOcrStartupBackfillTest#legacyAndStaleWakesLeaveARealPendingJobForCurrentActivationRediscovery"
)
CASES = (
    "app.pristinepage.LibraryFolderPickerContractTest#retainsTheActualEncodedTreeAndBothReturnedModes",
    "app.pristinepage.LibraryFolderPickerContractTest#rejectsDocumentUrisAndCancelledOrNonpersistentSelections",
    "app.pristinepage.LibraryFolderPickerContractTest#retainsAnExactDocumentsHomeChildButRejectsTheHomeRootAndTraversal",
    FILES_CASE,
)
INPUTS = ("app", "data", "core", "image-android", "test-fixtures", "gradle",
          "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", "buildSrc", "build-logic")


def recheck_target(run, ns, *, retry_empty_serial=False):
    """Retry a deadlined identity read once; reject any observed mismatching identity immediately."""
    if retry_empty_serial:
        return verify_target(run, ns, retry_empty_serial=True)
    try:
        verify_target(run, ns)
    except subprocess.TimeoutExpired:
        verify_target(run, ns)


def read_backup_delivery_death(output, operation, *, before_marker=False):
    """Reject an ordinary assertion failure, an early crash or anything other than the one armed boundary."""
    error = "Missing exact backup checkpoint and ensuing Android process crash"
    checkpoint = read_deliberate_process_death(output, BACKUP_PRE_MARKER_CASE if before_marker else BACKUP_DEATH_CASE,
                                              "72" if before_marker else "71", error)
    keys = {"backupDeathOperation", "backupDeathPid", "backupDeathReceipt", "backupDeathBindings"}
    if before_marker:
        keys.add("backupDeathGrantInventory")
    need(set(checkpoint) == keys and
         checkpoint["backupDeathOperation"] == operation and re.fullmatch(r"[1-9][0-9]{0,8}", checkpoint["backupDeathPid"]) and
         re.fullmatch(rf"{UUID_TEXT}:{UUID_TEXT}", checkpoint["backupDeathReceipt"]) and
         re.fullmatch(rf"{UUID_TEXT}:{UUID_TEXT}:{UUID_TEXT}(?::[a-f0-9]{{64}}){{3}}", checkpoint["backupDeathBindings"]) and
         (not before_marker or re.fullmatch(r"[a-f0-9]{64}", checkpoint["backupDeathGrantInventory"])), error)
    identity = checkpoint["backupDeathPid"], checkpoint["backupDeathReceipt"].split(":"), checkpoint["backupDeathBindings"].split(":")
    return (*identity, checkpoint["backupDeathGrantInventory"]) if before_marker else identity


def read_selected_delivery_death(output, operation):
    error = "Missing exact selected append checkpoint and ensuing Android process crash"
    checkpoint = read_deliberate_process_death(output, SELECTED_DEATH_CASE, "72", error)
    need(set(checkpoint) == {"selectedAppendDeathOperation", "selectedAppendDeathPid", "selectedAppendDeathGrantInventory"} and
         checkpoint["selectedAppendDeathOperation"] == operation and re.fullmatch(r"[1-9][0-9]{0,8}", checkpoint["selectedAppendDeathPid"]) and
         re.fullmatch(r"[a-f0-9]{64}", checkpoint["selectedAppendDeathGrantInventory"]), error)
    return checkpoint["selectedAppendDeathPid"], checkpoint["selectedAppendDeathGrantInventory"]


RECIPE_DEATH_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessAfterSelectedRecipeCompletionBeforeAdoption"
RECIPE_COLD_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#coldProcessReconnectsTheCompletedRecipeWithoutRepublishing"
MOVE_DEATH_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessAfterSelectedMoveCompletionBeforePointerReplacement"
MOVE_COLD_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#coldProcessAdoptsTheCompletedMoveWithoutRepublishing"
SETTINGS_MOVE_DEATH_CASE = "app.pristinepage.LibraryFolderFilesJourneyTest#endsProcessWithAnUnacknowledgedSettingsMove"


def read_recipe_writer_death(output, operation):
    """Admit only this recipe writer's armed boundary, not an unrelated crash or selected append."""
    error = "Missing exact selected recipe checkpoint and ensuing Android process crash"
    fields = read_deliberate_process_death(output, RECIPE_DEATH_CASE, "73", error)
    need(re.fullmatch(UUID_TEXT, operation) and
         set(fields) == {"recipeDeathOperation", "recipeDeathPid", "recipeDeathPointer", "recipeDeathGrantInventory"} and
         fields["recipeDeathOperation"] == operation and re.fullmatch(r"[1-9][0-9]{0,8}", fields["recipeDeathPid"]) and
         all(re.fullmatch(r"[a-f0-9]{64}", fields[key]) for key in ("recipeDeathPointer", "recipeDeathGrantInventory")), error)
    return fields["recipeDeathPid"], fields["recipeDeathPointer"], fields["recipeDeathGrantInventory"]


def read_move_writer_death(output, source, destination):
    """The authenticated process transcript nominates readback only; the host must still prove process absence and exact evidence."""
    error = "Missing exact selected Move checkpoint and ensuing Android process crash"
    fields = read_deliberate_process_death(output, MOVE_DEATH_CASE, "74", error)
    return verify_move_death_fields(fields, source, destination, error)


def read_settings_move_writer_death(output, source, destination):
    error = "Missing exact Settings Move checkpoint, positive provider counts, or ensuing process crash"
    fields = read_deliberate_process_death(output, SETTINGS_MOVE_DEATH_CASE, "74", error)
    counts = fields.pop("moveDeathProviderCalls", "")
    need(re.fullmatch(r"[1-9][0-9]{0,4}(?:,[1-9][0-9]{0,4}){2}", counts), error)
    return (*verify_move_death_fields(fields, source, destination, error), tuple(map(int, counts.split(","))))


def verify_move_death_fields(fields, source, destination, error):
    need(all(re.fullmatch(UUID_TEXT, value) for value in (source, destination)) and source != destination and
         set(fields) == {"moveDeathOperation", "moveDeathPid", "moveDeathPointer", "moveDeathDestination", "moveDeathGrantInventory"} and
         fields["moveDeathDestination"] == destination and re.fullmatch(UUID_TEXT, fields["moveDeathOperation"]) and
         fields["moveDeathOperation"] not in (source, destination) and re.fullmatch(r"[1-9][0-9]{0,8}", fields["moveDeathPid"]) and
         all(re.fullmatch(r"[a-f0-9]{64}", fields[key]) for key in ("moveDeathPointer", "moveDeathGrantInventory")), error)
    return fields["moveDeathOperation"], fields["moveDeathPid"], fields["moveDeathPointer"], fields["moveDeathGrantInventory"]


def read_deliberate_process_death(output, case, status, error):
    target, method = case.split("#")
    lines = output.rstrip(" \r\n").splitlines()
    need(lines[-2:] == ["INSTRUMENTATION_RESULT: shortMsg=Process crashed.", "INSTRUMENTATION_CODE: 0"], error)
    blocks, fields = [], {}
    for line in lines[:-2]:
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            need(sep and key and key not in fields, error)
            fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            blocks.append((line.removeprefix("INSTRUMENTATION_STATUS_CODE: ").strip(), fields))
            fields = {}
        else:
            need(not line.strip() or ("stream" in fields and not line.startswith("INSTRUMENTATION_")), error)
    need(not fields and [code for code, _ in blocks] == ["1", status], error)
    start, checkpoint = blocks[0][1], blocks[1][1]
    need(start.get("class") == target and start.get("test") == method and
         set(start) <= {"class", "test", "current", "id", "numtests", "stream"}, error)
    return checkpoint


def check_fixture_root(namespaces, after, probe_write, probe_passed, backup_export, backup_passed):
    allowed = set(namespaces)
    required = set(namespaces)
    if probe_write:
        allowed.add("isolated-write-probe")
    if probe_passed:
        required.add("isolated-write-probe")
    backups = {name for name in after if re.fullmatch(r"PristinePage-backup-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", name)}
    need(len(backups) <= int(backup_export) and (not backup_passed or len(backups) == 1),
         "Instrumentation made an unexpected number of backup folders")
    need(required <= after <= (allowed | backups), "Instrumentation changed entries outside its synthetic write destinations")
    return next(iter(backups), None)


def select_backup_case(args):
    need(args.settings_retry is None or (args.settings_backup and not args.fresh and
         isinstance(args.settings_retry, str) and re.fullmatch(r"[a-f0-9]{64}", args.settings_retry)),
         "Settings backup requires a fresh standalone run or an exact retained cancel receipt")
    if args.settings_backup:
        need((args.fresh or args.settings_retry) and not any((args.backup_export, args.probe_write, args.ocr_activation, args.working_catalog,
                                     args.probe_directory, args.activation, args.selected_catalog, args.activation_compatibility,
                                     args.expect_home, args.settings_picker_only)),
             "Settings backup requires a fresh standalone app witness or an exact retained cancel receipt")
        return SETTINGS_BACKUP_CASE
    return BACKUP_CASE if args.backup_export else None


def select_settings_picker_case(args):
    if not args.settings_picker_only:
        return None
    need(not any((args.fresh, args.settings_backup, args.backup_export, args.probe_write, args.ocr_activation,
                  args.working_catalog, args.probe_directory, args.activation, args.selected_catalog,
                  args.activation_compatibility, args.expect_home, args.settings_retry)),
         "Settings picker cancellation requires the retained synthetic guest and a standalone invocation")
    return SETTINGS_PICKER_CASE


def select_main_settings_open(args):
    reuse = getattr(args, "settings_open_reuse", False)
    retry = getattr(args, "settings_open_retry", None)
    apply = getattr(args, "settings_apply", None)
    apply_retry = getattr(args, "settings_apply_retry", None)
    if apply is not None:
        identity = {"settings_apply", "settings_apply_retry", "previous", "commit", "app_sha", "test_sha", "guest"}
        need(apply == SETTINGS_OPEN_PASS_MANIFEST and args.guest == SETTINGS_OPEN_CANCELED_GUEST and
             apply_retry in (None, SETTINGS_APPLY_NAVIGATION_MANIFEST) and
             len(args.previous or ()) == 2 and not any(value for name, value in vars(args).items() if name not in identity),
             "Require the standalone selected Apply continuation")
        return MAIN_SETTINGS_APPLY_CASE
    error = "MainActivity Settings Open requires a standalone fresh synthetic app graph"
    if not args.settings_open:
        need(not reuse and retry is None and apply_retry is None, error)
        return None
    identity = {"settings_open", "settings_open_reuse", "settings_open_retry", "fresh", "commit", "app_sha", "test_sha", "guest"}
    if retry is not None:
        identity.add("previous")
    need(sum((args.fresh, reuse, retry is not None)) == 1 and
         (not (reuse or retry is not None) or args.guest == SETTINGS_OPEN_CANCELED_GUEST) and
         (retry is None or retry in SETTINGS_OPEN_REFUSALS and len(args.previous or ()) == 2) and
         not any(value for name, value in vars(args).items() if name not in identity), error)
    return MAIN_SETTINGS_OPEN_CASE


def verify_canceled_settings_open_release(record, previous):
    archive = previous / f"{previous.name}-canceled-release.json"
    observed = json.loads(archive.read_bytes())
    trace = previous / f"{previous.name}-commands.jsonl"
    blocker = previous / f"{previous.name}-canceled-cleanup-blocker.json"
    need(record["name"] == observed["guest"] == SETTINGS_OPEN_CANCELED_GUEST and
         record["generation"] == observed["generation"] == "8f251e03-368e-49cb-98b0-3ab356ece420" and
         record["index"] == observed["index"] and record["shutdown_processes"] == [observed["originalProcess"]] and
         record["runtime_evidence"] == str(archive.resolve()) and observed["shutdownVerified"] is True and
         observed["noRuntimeConsumer"] is True and observed["testLaunched"] is False and observed["storageDeleted"] is False and
         sha(trace) == observed["commandsSha256"] and sha(blocker) == observed["anchoredBlockerSha256"] and
         not any({"install", "instrument", "push"}.intersection(json.loads(row)["argv"])
                 for row in trace.read_text(encoding="utf-8").splitlines()),
         "The exact canceled guest release does not establish an unspent Settings run")


def select_settings_recovery_case(args):
    if args.settings_recover is None:
        return None
    need(re.fullmatch(r"[a-f0-9]{64}", args.settings_recover) and
         not any((args.fresh, args.settings_backup, args.settings_picker_only, args.backup_export, args.probe_write,
                  args.ocr_activation, args.working_catalog, args.probe_directory, args.activation, args.selected_catalog,
                  args.activation_compatibility, args.expect_home, args.settings_retry, args.settings_prior_failure)),
         "Settings receipt recovery requires the retained synthetic guest and a standalone invocation")
    return SETTINGS_RECOVERY_CASE


def select_backup_death_picker_case(args):
    if not args.backup_death_picker_only:
        return None
    need(not any((args.backup_delivery_death, args.settings_backup, args.settings_picker_only, args.settings_retry,
                  args.settings_prior_failure, args.settings_recover, args.fresh, args.backup_export, args.probe_write,
                  args.ocr_activation, args.working_catalog, args.probe_directory, args.activation, args.selected_catalog,
                  args.activation_compatibility, args.expect_home)), "Backup death picker control requires the retained guest and a standalone invocation")
    return BACKUP_DEATH_PICKER_CASE


def verify_backup_receipt_only(receipt, mixed):
    need(receipt is None or (receipt == BACKUP_DEATH_RECEIPT_ONLY and not mixed),
         "Require the exact retained process-death receipt in a standalone read-only invocation")
    return receipt


def select_tree_ancestry(enabled, mixed):
    if not enabled:
        return ()
    need(not mixed, "Actual Files ancestry requires a retained read-only standalone invocation")
    return ANCESTRY_GRANT_CASE, ANCESTRY_COLD_CASE


def select_provider_capacity(enabled, mixed):
    if not enabled:
        return None
    need(not mixed, "Actual provider capacity requires a retained standalone invocation")
    return CAPACITY_CASE


def select_independent_roots(enabled, mixed, *, derived=False, append=False):
    need(not append or (enabled and derived and not mixed), "Selected library append requires the retained standalone derived lane")
    need(not derived or (enabled and not mixed), "Derived Files roots require a retained read-only standalone invocation")
    if not enabled:
        return ()
    need(not mixed, "Actual independent Files roots require a retained read-only standalone invocation")
    if derived:
        return (SELECTED_APPEND_CASE if append else INDEPENDENT_DERIVED_CASE,)
    return INDEPENDENT_GRANT_CASE, INDEPENDENT_COLD_CASE


def require_independent_manifests(proofs):
    broad = r"android\.permission\.(?:READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|MANAGE_EXTERNAL_STORAGE|MANAGE_MEDIA|READ_MEDIA_[A-Z_]+)\b"
    need(all(not re.search(broad, proof["manifest"]) for proof in proofs), "An independent-root APK declares broad storage access")


def independent_fixture_children(folder):
    match = re.fullmatch(r"PristinePage-tree-([a-f0-9]{12})", folder)
    need(match, "Invalid independent-roots synthetic parent")
    return tuple(f"{name}-{match[1]}" for name in INDEPENDENT_CHILDREN)


def verify_independent_picker_refusal(anchor, guest, previous):
    artifacts = json.loads(anchor("artifacts.json"))
    status = json.loads(anchor("independent-roots-grants.json"))
    folder = status["fixture"]
    independent_fixture_children(folder)
    output = anchor("independent-roots-grant-instrumentation.txt")
    launches = [call for line in anchor("commands.jsonl").splitlines() if "instrument" in (call := json.loads(line))["argv"]]
    expected = {"passed": [], "failed": [INDEPENDENT_GRANT_CASE], "installedSha256": previous}
    need(artifacts["guest"] == guest and artifacts["independentRoots"] is True and status["state"] == "cleanup-unconfirmed" and
         json.loads(anchor("outcomes.json")) == expected and read_results(output, (INDEPENDENT_GRANT_CASE,)) == ([], [INDEPENDENT_GRANT_CASE]) and
         "Files did not reach exact synthetic destination" in output and "Library-Left / android:id/title" in output and
         all(f"{leaf} / android:id/title" in output for leaf in ("catalogs", "generations", "objects")) and
         "Suppressed:" not in output and len(launches) == 1 and launches[0]["argv"][-5:] ==
         [INDEPENDENT_GRANT_CASE, "-e", "libraryFixtureFolder", folder, RUNNER],
         "Independent-root retry requires the exact first chooser refusal before any grant handoff")
    return folder, artifacts["fixture"], artifacts["previous"]


def read_independent_grant_record(text, folder):
    paths = (*(f"{folder}/{name}" for name in independent_fixture_children(folder)), folder)
    fields = text.splitlines()
    prefix = "content://com.android.externalstorage.documents/tree/"
    need(len(fields) == 5 and len(text) <= 1024 and text == "\n".join(fields) + "\n" and
         re.fullmatch(r"[1-9][0-9]{0,8}", fields[0]) and re.fullmatch(r"[a-f0-9]{64}", fields[4]) and
         all(uri in {prefix + quote(f"home:{path}", safe=""), prefix + quote(f"primary:Documents/{path}", safe="")}
             for uri, path in zip(fields[1:4], paths)), "The exact independent Files grant record is invalid")
    return fields[0]


def verify_independent_cold_handoff(anchor, guest, previous):
    artifacts = json.loads(anchor("artifacts.json"))
    status = json.loads(anchor("independent-roots-grants.json"))
    folder = status["fixture"]
    independent_fixture_children(folder)
    need(artifacts["guest"] == guest and artifacts["independentRoots"] is True and
         artifacts["independentRootsRetry"] == INDEPENDENT_FIRST_PICKER_REFUSAL and status["state"] == "cleanup-unconfirmed" and
         {p: artifacts["proof"][p]["sha256"] for p in previous} == previous and
         read_results(anchor("independent-roots-grant-instrumentation.txt"), (INDEPENDENT_GRANT_CASE,)) == ([INDEPENDENT_GRANT_CASE], []),
         "A successful exact independent Files grant handoff was not authenticated")
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    launches = [c for c in trace if "instrument" in c["argv"]]
    records = [c for c in trace if c["argv"][-5:] == ["shell", "run-as", APP, "cat", f"files/independent-ancestry-grants-{folder}"]]
    pids = [c for c in trace if c["argv"][-4:] == ["shell", "pidof", APP, TEST]]
    need(len(launches) == len(records) == 1 and launches[0].get("exit") == records[0].get("exit") == 0 and
         launches[0]["argv"][-8:-2] == [INDEPENDENT_GRANT_CASE, "-e", "libraryFixtureFolder", folder, "-e", "libraryPriorIndependentFolder"] and
         not any("force-stop" in c["argv"] for c in trace), "The retained grant run is not a sole Files handoff")
    record = records[0]["stdout"]
    previous_pid = read_independent_grant_record(record, folder)
    need(len(pids) >= 2 and pids[-2].get("exit") == 1 and not pids[-2]["stdout"].strip() and
         pids[-1].get("exit") == 0 and re.fullmatch(r"[1-9][0-9]{0,8}", pids[-1]["stdout"].strip()) and
         pids[-1]["stdout"].strip() != previous_pid, "No exact cold refusal of an unexpected successor process")
    return folder, artifacts["fixture"], record, artifacts["previous"]


def verify_released_independent_guest(original, stopped):
    stable = ("name", "installation", "index", "created", "worktree", "purpose", "generation", "api", "created_by_agent")
    need(all(stopped.get(key) == original[key] for key in stable) and original["api"] == 28 and original["created_by_agent"] is True and
         stopped["owner"] is None and stopped["state"] == "stopped-released" and stopped["shutdown_verified"] is True and
         len(original["runtime_processes"]) == 2 and stopped["shutdown_processes"] == original["runtime_processes"],
         "The released guest does not match the exact independent-root predecessor")


def verify_released_selected_repeat_guest(original, stopped):
    verify_released_independent_guest(original, stopped)
    generation = original["generation"]
    cleanup = stopped.get("cleanup_attempt") or {}
    need(stopped.get("claim_generation") == generation and stopped.get("consumers") == [] and
         stopped.get("reservedKiB") == 0 and stopped.get("shutdown_ready") is True and stopped.get("evidence_saved") is True and
         stopped.get("keep_running") is False and stopped.get("handoff_to") is None and
         cleanup.get("generation") == generation and cleanup.get("state") == "completed",
         "The repeat needs completed same-generation release, cleanup and evidence with no remaining consumers")


def verify_bound_recipe_release(original, stopped, manifest, snapshot):
    """Prove the synchronous detached runner's release without changing the shared record or treating an unknown roster as empty elsewhere."""
    verify_released_independent_guest(original, stopped)
    generation = original["generation"]
    cleanup = snapshot.get("cleanup_attempt") or {}
    completed = stopped.get("cleanup_attempt") or {}
    error = "The bound edit needs the exact anchored synchronous release"
    need(snapshot.get("generation") == snapshot.get("claim_generation") == cleanup.get("generation") == generation and
         snapshot.get("state") == "shutdown_ready" and snapshot.get("shutdown_verified") is False and
         snapshot.get("shutdown_ready") is True and snapshot.get("evidence_saved") is True and
         snapshot.get("keep_running") is False and snapshot.get("handoff_to") is None and
         snapshot.get("reservedKiB") == 0 and snapshot.get("consumers", []) == [] and
         snapshot.get("shutdown_processes") == original["runtime_processes"] and cleanup.get("state") == "running" and
         bool(stopped.get("stopped")) and bool(completed.get("finished")), error)
    expected = dict(snapshot, owner=None, state="stopped-released", shutdown_verified=True,
                    stopped=stopped["stopped"], runtime_evidence=str(manifest.resolve()),
                    cleanup_attempt=dict(cleanup, state="completed", finished=completed["finished"]))
    if "consumers" not in snapshot and stopped.get("consumers") == []:
        expected["consumers"] = []
    need(stopped == expected, error)


def verify_advanced_recipe_release(original, stopped, manifest, snapshot, intervening):
    if not intervening:
        verify_bound_recipe_release(original, stopped, manifest, snapshot)
        return
    history = stopped.get("ownership_history", [])[-len(intervening):]
    need(1 <= len(intervening) <= 4 and len(set(intervening)) == len(intervening) and
         [row.get("generation") for row in history] == [original["generation"], *intervening[:-1]],
         "The exact intervening release sequence changed")
    prior = history[0]
    # Other allocator clients retain only a projection of the prior claim. Bind that projection to the pinned shutdown snapshot, not to guessed defaults.
    archived = dict(snapshot, owner=None, state="stopped-released", shutdown_verified=True,
                    stopped=prior.get("stopped"), runtime_evidence=str(manifest.resolve()),
                    cleanup_attempt=prior["cleanup_attempt"])
    verify_bound_recipe_release(original, archived, manifest, snapshot)
    need(all(prior.get(k) == archived[k] for k in
             ("generation", "owner", "state", "worktree", "purpose", "shutdown_processes", "stopped", "cleanup_attempt")),
         "The intervening process history does not retain the exact bound release")
    for released in history[1:]:
        cleanup = released.get("cleanup_attempt") or {}
        need(released.get("state") == "stopped-released" and released.get("owner") is None and released.get("stopped") and
             len(released.get("shutdown_processes", ())) == 2 and cleanup.get("state") == "completed" and
             cleanup.get("generation") == released["generation"] and cleanup.get("finished"),
             "An intervening claim is not positively released")
    previous = history[-1]
    verify_released_append_guest(original | dict(generation=previous["generation"], worktree=previous["worktree"],
                                                 runtime_processes=previous["shutdown_processes"]), stopped, intervening[-1])


def verify_released_append_guest(original, stopped, generation):
    """Accept only an explicitly named intervening release on the same disk, retaining the dry-run provenance."""
    stable = ("name", "installation", "index", "created", "api", "created_by_agent")
    history = stopped.get("ownership_history", [])
    prior = history[-1] if history else {}
    cleanup = stopped.get("cleanup_attempt") or {}
    prior_cleanup = prior.get("cleanup_attempt") or {}
    processes = stopped.get("runtime_processes", [])
    need(all(stopped.get(key) == original[key] for key in stable) and original["api"] == 28 and original["created_by_agent"] is True
         and stopped.get("generation") == stopped.get("claim_generation") == generation and generation != original["generation"]
         and stopped.get("owner") is None and stopped.get("state") == "stopped-released"
         and stopped.get("shutdown_verified") is True and stopped.get("shutdown_ready") is True and stopped.get("evidence_saved") is True
         and stopped.get("consumers") == [] and stopped.get("reservedKiB") == 0 and not stopped.get("keep_running")
         and not stopped.get("handoff_to") and len(processes) == 2 and stopped.get("shutdown_processes") == processes
         and cleanup.get("generation") == generation and cleanup.get("state") == "completed"
         and prior.get("generation") == original["generation"] and prior.get("worktree") == original["worktree"]
         and prior.get("state") == "stopped-released" and prior.get("owner") is None
         and prior.get("shutdown_processes") == original["runtime_processes"]
         and prior_cleanup.get("generation") == original["generation"] and prior_cleanup.get("state") == "completed",
         "The selected append guest does not match the exact intervening released claim and dry-run predecessor")


def verify_independent_derived_installed(installed, previous):
    need(installed == previous, "The exact installed predecessor is required for the derived-root witness")


def verify_derived_receipt(anchor, guest, pair):
    artifacts = json.loads(anchor("artifacts.json"))
    status = json.loads(anchor("independent-roots-grants.json"))
    folder = status["fixture"]
    independent_fixture_children(folder)
    need(artifacts["guest"] == guest and artifacts["independentRoots"] is True and artifacts["independentRootsDerived"] is True and
         artifacts["independentRootsRetry"] is None and artifacts["independentRootsHandoff"] is None and
         status["state"] == "prior-inventory-restored" and json.loads(anchor("installed-before.json")) == artifacts["previous"] and
         json.loads(anchor("outcomes.json")) == {"passed": [INDEPENDENT_DERIVED_CASE], "failed": [], "installedSha256": pair},
         "The derived predecessor did not restore the exact grant inventory on the admitted pair")
    return folder, artifacts["fixture"], artifacts["previous"]


def verify_selected_append_host_refusal(transcript):
    need(read_results(transcript, (SELECTED_APPEND_CASE,)) == ([], [SELECTED_APPEND_CASE])
         and "INSTRUMENTATION_STATUS: stack=java.lang.NullPointerException" in transcript
         and "ActivityScenarioRule.getScenario(ActivityScenarioRule.java:127)" in transcript
         and re.search(r"LibraryFolderFilesJourneyTest\.withIndependentFilesSelections[^\n]*LibraryFolderFilesJourneyTest\.kt:703\)",
                       transcript),
         "The exact selected append did not fail before opening Files")


def settings_run_anchors(raw, expected_sha):
    manifest = raw / f"{raw.name}-final-manifest.json"
    need(sha(manifest) == expected_sha, "Retained Settings manifest changed")
    proof = json.loads(manifest.read_bytes())
    need(proof["stage"] == "verified-before-release", "Unverified Settings manifest")
    anchors = proof["evidence"] + proof["ancillaryEvidence"]

    def anchored(suffix):
        path = raw / f"{raw.name}-{suffix}"
        matching = [entry for entry in anchors if Path(entry["path"]).resolve() == path.resolve()]
        need(len(matching) == 1 and matching[0]["bytes"] == path.stat().st_size and matching[0]["sha256"] == sha(path),
             "Retained Settings anchor changed")
        return path.read_text(encoding="utf-8")
    return anchored


def verify_settings_open_navigation_failure(raw, guest, previous, digest):
    """Borrow only the exact pre-selection failure; the live pointer, grants and fixture require separate readback."""
    run_name, failed_step, observation, predecessor = SETTINGS_OPEN_REFUSALS[digest]
    need(raw.name == run_name, "Wrong Settings Open artifact directory")
    anchor = settings_run_anchors(raw, digest)
    artifacts = json.loads(anchor("artifacts.json"))
    claim = json.loads(anchor("claim.json"))
    shutdown = json.loads(anchor("shutdown.json"))
    fixture = json.loads(anchor("settings-open-fixture.json"))
    folder = fixture["folder"]
    transcript = anchor("instrumentation.txt")
    launches = [call for line in anchor("commands.jsonl").splitlines() if "instrument" in (call := json.loads(line))["argv"]]
    need(guest == claim["name"] == artifacts["guest"] and artifacts["mainSettingsOpen"] is True and
         artifacts.get("mainSettingsOpenRetry") == predecessor and bool(artifacts["previous"]) == (predecessor is not None) and
         claim["generation"] == shutdown["generation"] and claim["runtime_processes"] == shutdown["originalProcesses"] and
         shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
         {p: proof["sha256"] for p, proof in artifacts["proof"].items()} == previous and
         json.loads(anchor("outcomes.json")) == {"passed": [], "failed": [MAIN_SETTINGS_OPEN_CASE], "installedSha256": previous} and
         json.loads(anchor("preservation.json")) == {"externalFixtureUnchanged": True, "persistedGrantCount": 0} and
         read_results(transcript, (MAIN_SETTINGS_OPEN_CASE,)) == ([], [MAIN_SETTINGS_OPEN_CASE]) and
         f"Files did not reach {failed_step}; foreground=com.android.documentsui;" in transcript and
         observation in transcript and "Suppressed:" not in transcript and
         re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", folder) and len(launches) == 1 and launches[0].get("exit") == 0 and
         launches[0]["argv"][-8:] == [MAIN_SETTINGS_OPEN_CASE, "-e", "libraryFixtureFolder", folder,
                                     "-e", "librarySettingsOpenFixture", "fresh", RUNNER],
         "The retained Settings Open run does not establish this pre-selection refusal")
    return claim, fixture


def require_initial_settings_pointer(pointer, leaves):
    # The first confirmed departure creates default-origin. Any such record or an unexplained stage disqualifies this pre-selection retry.
    need(default_settings_pointer_id(pointer, 1) and leaves == ["active-library"],
         "The retained graph is not the unchanged initial Default library")


def default_settings_pointer_id(record, activation):
    fields = record.splitlines()
    body = "\n".join(fields[:-1]) + "\n"
    if (len(fields) == 6 and fields[0] == "pristinepage-active-library-v1" and re.fullmatch(UUID_TEXT, fields[1]) and
            fields[2:5] == [str(activation), "-", "-"] and record == body + sha256(body.encode("ascii")).hexdigest() + "\n"):
        return fields[1]
    return None


def require_returned_settings_pointer(pointer, origin, activation):
    identity = default_settings_pointer_id(origin, 1)
    need(identity and default_settings_pointer_id(pointer, activation) == identity,
         "The retained graph is not the exact returned Default library")
    return identity


def verify_settings_open_success(raw, guest, previous):
    anchor = settings_run_anchors(raw, SETTINGS_OPEN_PASS_MANIFEST)
    artifacts, claim, shutdown, fixture = (json.loads(anchor(leaf)) for leaf in
                                          ("artifacts.json", "claim.json", "shutdown.json", "settings-open-fixture.json"))
    need(guest == claim["name"] == artifacts["guest"] and artifacts["mainSettingsOpen"] is True and
         artifacts["mainSettingsOpenRetry"] == SETTINGS_OPEN_MENU_MANIFEST and
         claim["generation"] == shutdown["generation"] and claim["runtime_processes"] == shutdown["originalProcesses"] and
         shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
         {p: proof["sha256"] for p, proof in artifacts["proof"].items()} == previous and
         json.loads(anchor("outcomes.json")) == {"passed": [MAIN_SETTINGS_OPEN_CASE], "failed": [], "installedSha256": previous} and
         json.loads(anchor("preservation.json")) == {"externalFixtureUnchanged": True, "persistedGrantCount": 0} and
         read_results(anchor("instrumentation.txt"), (MAIN_SETTINGS_OPEN_CASE,)) == ([MAIN_SETTINGS_OPEN_CASE], []) and
         re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", fixture["folder"]),
         "No exact completed read-only Settings Open and Return")
    return claim, fixture


def require_settings_apply_grants(observed, expected, prior_folder):
    prefix = "content://com.android.externalstorage.documents/tree/"
    allowed = {prefix + quote(document_id, safe="") for document_id in
               (f"home:{prior_folder}", f"primary:Documents/{prior_folder}")}
    need(observed == expected and len(expected) == 1 and expected[0][0] in allowed and
         expected[0][1:] == (True, "com.android.externalstorage", 3),
         "The Apply baseline is not the exact retained grant of the read-only fixture")


def verify_settings_apply_cold_refusal(raw, guest, previous, prior_claim, prior_folder):
    anchor = settings_run_anchors(raw, SETTINGS_APPLY_COLD_MANIFEST)
    artifacts, claim, shutdown = (json.loads(anchor(leaf)) for leaf in ("artifacts.json", "claim.json", "shutdown.json"))
    history = claim["ownership_history"]
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    observations = [parse_app_persisted_grants(row["stdout"]) for row in trace if row.get("exit") == 0 and
                    any("dumpsys -t 10 activity" in arg for arg in row["argv"])]
    need(guest == claim["name"] == artifacts["guest"] and artifacts["mainSettingsApply"] == SETTINGS_OPEN_PASS_MANIFEST and
         artifacts["previous"] == previous and history and history[-1]["generation"] == prior_claim["generation"] and
         claim["generation"] == shutdown["generation"] and claim["runtime_processes"] == shutdown["originalProcesses"] and
         shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and len(observations) == 1 and
         all(not {"install", "instrument", "push"}.intersection(row["argv"]) for row in trace),
         "The cold Apply refusal did not establish a read-only, pre-install continuation")
    grants = observations[0]
    require_settings_apply_grants(grants, grants, prior_folder)
    return claim, grants


def verify_settings_apply_navigation_refusal(raw, guest, previous, cold_claim, read_only_fixture):
    anchor = settings_run_anchors(raw, SETTINGS_APPLY_NAVIGATION_MANIFEST)
    artifacts, claim, shutdown, fixture, boundary = (json.loads(anchor(leaf)) for leaf in
        ("artifacts.json", "claim.json", "shutdown.json", "settings-open-fixture.json", "settings-apply-boundary.json"))
    spend = json.loads((raw.parent / f"settings-retry-spent-{SETTINGS_OPEN_PASS_MANIFEST}.json").read_bytes())
    transcript = anchor("instrumentation.txt")
    folder = fixture["folder"]
    trace = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    launches = [call for call in trace if "instrument" in call["argv"]]
    pointer_reads = [call for call in trace if call["argv"][-5:] ==
                     [APP, "head", "-c", "321", "files/library-settings/active-library"]]
    expected_call = ["shell", "am", "instrument", "-w", "-r", "-e", "class", MAIN_SETTINGS_APPLY_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySettingsOpenFixture", "apply",
                     "-e", "librarySettingsPriorFolder", read_only_fixture["folder"], RUNNER]
    need(guest == claim["name"] == artifacts["guest"] and artifacts["mainSettingsApply"] == SETTINGS_OPEN_PASS_MANIFEST and
         artifacts["mainSettingsApplyCold"] == SETTINGS_APPLY_COLD_MANIFEST and
         claim["ownership_history"][-1]["generation"] == cold_claim["generation"] and
         shutdown["originalProcesses"] == claim["runtime_processes"] and shutdown["generation"] == claim["generation"] and
         shutdown["ownedShutdownVerified"] is True and shutdown["storageDeleted"] is False and
         {p: proof["sha256"] for p, proof in artifacts["proof"].items()} == previous and
         read_results(transcript, (MAIN_SETTINGS_APPLY_CASE,)) == ([], [MAIN_SETTINGS_APPLY_CASE]) and
         len(launches) == 1 and launches[0]["argv"][3:] == expected_call and launches[0]["exit"] == 0 and
         launches[0]["stdout"] == transcript and len(pointer_reads) == 3 and
         trace.index(pointer_reads[1]) < trace.index(launches[0]) < trace.index(pointer_reads[2]) and
         all(call["exit"] == 0 and call["argv"][:3] == launches[0]["argv"][:3] and
             sha256(call["stdout"].encode("ascii")).hexdigest() == boundary["pointerSha256"] for call in pointer_reads) and
         "Files did not reach Files toolbar after showing internal storage; foreground=com.android.documentsui;" in transcript and
         "Masquer mém. stock. int. / android:id/title" in transcript and
         json.loads(anchor("junit-outcomes.json")) == {"passed": [], "failed": [MAIN_SETTINGS_APPLY_CASE], "installedSha256": previous} and
         json.loads(anchor("preservation.json")) == {"predecessorFilesUnchanged": True, "persistedGrantCount": 1, "priorGrantsUnchanged": True} and
         re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", folder) and folder != read_only_fixture["folder"] and
         fixture["inventory"] == read_only_fixture["inventory"] and fixture["conversion"] == read_only_fixture["conversion"] and
         spend == {"guest": guest, "candidate": raw.name, "destination": folder} and
         boundary["pointerActivation"] == "3" and re.fullmatch(r"[a-f0-9]{64}", boundary["pointerSha256"]) and
         boundary["generationMarkers"] == [leaf.split("/", 1)[1] for leaf in fixture["inventory"] if leaf.startswith("generations/")],
         "Apply retry requires the exact pre-selection failure, unchanged marker, pointer and retained grant")
    return claim, fixture, boundary["pointerSha256"]


def require_settings_apply_private_absence(files, settings, folder):
    retained = {"catalog-recipe-attempts-v1", "catalog-revision-spends", f"library-settings-apply-pointer-{folder}"}
    need(not retained.intersection(files) and not any(name.startswith(".active-library-") and name.endswith(".pending")
         for name in settings), "An earlier selected recipe attempt or pointer stage is retained")


def collect_settings_apply_boundary(instrumentation_terminated, observations):
    """Keep observations independent; without terminal JUnit evidence every observation is provisional."""
    result = dict(instrumentationTerminated=instrumentation_terminated, observationErrors={})
    for name, observe in observations.items():
        try:
            result[name] = observe()
        except Exception as failure:
            result["observationErrors"][name] = type(failure).__name__
    return result


def verify_settings_retry_evidence(raw, expected_sha, guest, previous):
    """Require the exact completed no-write picker control immediately preceding the retained run."""
    anchor = settings_run_anchors(raw, expected_sha)
    need(json.loads(anchor("artifacts.json"))["guest"] == guest, "Settings cancel control belongs to another guest")
    need(json.loads(anchor("outcomes.json")) == {"passed": [SETTINGS_PICKER_CASE], "failed": [], "installedSha256": previous},
         "The exact no-write Settings cancel control did not pass on the predecessor pair")


def verify_ancestry_grant_refusal(anchor, guest, pair, *, before_picker=False):
    case, transcript_leaf, error = (
        (ANCESTRY_GRANT_CASE, "tree-ancestry-grant-instrumentation.txt", "The cold ancestry guest must start without retained URI grants")
        if before_picker else (ANCESTRY_CASE, "tree-ancestry-instrumentation.txt",
                               "Files retained effective write access during the read-only probe expected:<-1> but was:<0>")
    )
    transcript = anchor(transcript_leaf)
    need(json.loads(anchor("artifacts.json"))["guest"] == guest and
         json.loads(anchor("outcomes.json")) == {"passed": [], "failed": [case], "installedSha256": pair} and
         read_results(transcript, (case,)) == ([], [case]) and
         f"INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: {error}" in transcript.splitlines(),
         "Require the exact failed read-only grant boundary on the installed predecessor")


def verify_ancestry_cold_handoff(anchor, guest, pair):
    artifacts = json.loads(anchor("artifacts.json"))
    calls = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    relevant = [call for call in calls if any(op in call["argv"] for op in ("instrument", "force-stop", "pidof"))]
    need(artifacts["guest"] == guest and
         {package: artifacts["proof"][package]["sha256"] for package in pair} == pair and len(relevant) == 3 and
         ANCESTRY_GRANT_CASE in relevant[0]["argv"] and relevant[0].get("exit") == 0 and
         relevant[1]["argv"][-4:] == ["shell", "am", "force-stop", APP] and relevant[1].get("exit") == 0 and
         relevant[2]["argv"][-4:] == ["shell", "pidof", APP, TEST] and relevant[2].get("exit") == 0 and
         re.fullmatch(r"[1-9][0-9]{0,8}", relevant[2].get("stdout", "").strip()) and
         read_results(anchor("tree-ancestry-grant-instrumentation.txt"), (ANCESTRY_GRANT_CASE,)) == ([ANCESTRY_GRANT_CASE], []),
         "Require the exact cold ancestry handoff with no prior cold launch")
    return backup_death_control_destination(anchor, ANCESTRY_GRANT_CASE)


def verify_pre_marker_handoff(anchor, spent, guest, pair):
    artifacts = json.loads(anchor("artifacts.json"))
    attempt = json.loads(anchor("backup-death-attempt.json"))
    operation = attempt["operation"]
    destination, fixture = backup_death_control_destination(anchor, BACKUP_PRE_MARKER_CASE)
    kind = "single-pre-marker-death"
    need(artifacts["guest"] == guest and artifacts["backupPreMarker"] is True and artifacts["backupDeliveryDeath"] == operation and
         re.fullmatch(UUID_TEXT, operation) and {p: artifacts["proof"][p]["sha256"] for p in pair} == pair and
         attempt == {"operation": operation, "destination": destination.rsplit("/", 1)[1], "kind": kind} and
         spent == {"operation": operation, "destination": destination, "kind": kind},
         "The interrupted result is not the exact spent pre-marker attempt")
    launches = [json.loads(line)["argv"] for line in anchor("commands.jsonl").splitlines()]
    need(len([call for call in launches if "instrument" in call]) == 1,
         "An interrupted backup can resume only if it had no prior cold launch")
    checkpoint = read_backup_delivery_death(anchor("backup-death-instrumentation.txt"), operation, before_marker=True)
    return destination, fixture, operation, checkpoint


def verify_pre_marker_read_refusal(anchor, guest, pair, handoff_digest, timed_out_path):
    evidence = json.loads(anchor("artifacts.json"))
    calls = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    timeouts = [call["argv"][-3:] for call in calls if "exit" not in call and call.get("timeout") == 15 and
                "sha256sum" in call["argv"]]
    need(evidence["guest"] == guest and evidence["previous"] == pair and evidence["backupPreMarker"] is True and
         evidence["backupPreMarkerHandoff"] == handoff_digest and json.loads(anchor("installed-before.json")) == pair and
         timeouts == [["shell", "sha256sum", timed_out_path]] and
         not any(any(op in call["argv"] for op in ("instrument", "install", "push", "mkdir", "force-stop")) for call in calls),
         "Ancestry of the pre-marker handoff lacks the exact read-only checksum timeout")


def retry_pre_marker_checksum(adb, *argv, **options):
    try:
        return adb(*argv, **options)
    except subprocess.TimeoutExpired:
        direct_hash = len(argv) == 3 and argv[:2] == ("shell", "sha256sum")
        private_hash = len(argv) == 5 and argv[:4] == ("shell", "run-as", APP, "sha256sum")
        if not (direct_hash or private_hash):
            raise
        return adb(*argv, **(options | {"timeout": 30}))


def verify_backup_death_control(anchor, guest, pair):
    artifacts = json.loads(anchor("artifacts.json"))
    need(artifacts["guest"] == guest and artifacts["backupDeliveryDeath"] is None and
         json.loads(anchor("outcomes.json")) == {
             "passed": [BACKUP_DEATH_PICKER_CASE, DESCRIPTOR_CASE], "failed": [], "installedSha256": pair},
         "Require both exact no-write controls on the admitted pair")
    for leaf, case in (("death-picker-instrumentation.txt", BACKUP_DEATH_PICKER_CASE),
                       ("directory-probe-instrumentation.txt", DESCRIPTOR_CASE)):
        need(read_results(anchor(leaf), (case,)) == ([case], []), "Require both exact no-write controls")


def backup_death_control_destination(anchor, case):
    calls = [json.loads(line)["argv"] for line in anchor("commands.jsonl").splitlines()]
    targets = [call[i + 1] for call in calls for i, arg in enumerate(call[:-1])
               if arg == "libraryFixtureFolder" and case in call]
    need(len(targets) == 1 and re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", targets[0]),
         "Could not recover the exact chooser fixture")
    return f"/sdcard/Documents/{targets[0]}", json.loads(anchor("artifacts.json"))["fixture"]


def backup_death_failed_destination(anchor, host_spend, guest, app_hash):
    failed = json.loads(anchor("artifacts.json"))
    attempted = json.loads(anchor("backup-death-attempt.json"))
    destination, fixture = backup_death_control_destination(anchor, BACKUP_DEATH_CASE)
    transcript = anchor("backup-death-instrumentation.txt")
    need(failed["guest"] == guest and failed["proof"][APP]["sha256"] == app_hash and
         attempted == {"operation": host_spend["operation"], "destination": destination.rsplit("/", 1)[1],
                       "kind": "single-delivery-death"} and host_spend["destination"] == destination and
         read_results(transcript, (BACKUP_DEATH_CASE,)) == ([], [BACKUP_DEATH_CASE]) and
         "Files did not reach synthetic folder; foreground=com.android.documentsui;" in transcript and "backupDeathPid" not in transcript,
         "The retained death attempt was not the exact pre-selection refusal")
    op = attempted["operation"]
    need(re.fullmatch(UUID_TEXT, op), "The spent operation has no exact synthetic ID")
    return (destination, fixture), f"library-export-source-{op}"


def settings_failed_destination(raw, expected_sha, guest, app_sha):
    anchor = settings_run_anchors(raw, expected_sha)
    artifacts = json.loads(anchor("artifacts.json"))
    need(artifacts["guest"] == guest and artifacts["proof"][APP]["sha256"] == app_sha,
         "The earlier Settings witness did not use this synthetic guest and app")
    transcript = anchor("instrumentation.txt")
    first_refused = not artifacts["previous"] and "Files did not reach root drawer; foreground=app.pristinepage.debug;" in transcript
    preflight_refused = artifacts.get("settingsCancel") and "Unexpected retained OcrResult inventory expected:<[0]> but was:<[1]>" in transcript
    navigation_refused = artifacts.get("settingsCancel") and \
        "Files did not reach primary storage; foreground=com.android.documentsui;" in transcript
    need(read_results(transcript, (SETTINGS_BACKUP_CASE,)) == ([], [SETTINGS_BACKUP_CASE]) and
         (first_refused or preflight_refused or navigation_refused),
         "The retained Settings failure is not the exact observed pre-selection boundary")
    calls = [json.loads(line)["argv"] for line in anchor("commands.jsonl").splitlines()]
    candidates = [call[i + 1] for call in calls for i, value in enumerate(call[:-1])
                  if value == "libraryFixtureFolder" and SETTINGS_BACKUP_CASE in call]
    need(len(candidates) == 1 and re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", candidates[0]),
         "The original Settings destination could not be recovered")
    return (f"/sdcard/Documents/{candidates[0]}", artifacts["fixture"]), artifacts.get("settingsPriorFailure"), bool(navigation_refused)


def spend_settings_retry(raw, digest, attempt):
    path = raw / f"settings-retry-spent-{digest}.json"
    try:
        with path.open("x", encoding="utf-8") as file:
            json.dump(attempt, file)
            file.flush()
            os.fsync(file.fileno())
    except FileExistsError as error:
        raise RuntimeError("This Settings retry is already spent") from error


def verify_unchanged_settings_destination(adb, guest_root, files, backup_name=None, *, extra_names=()):
    namespaces = {"catalogs", "generations", "objects"}
    ident = r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"
    locator = rf"(?:catalogs/{ident}\.sqlite|generations/{ident}\.complete|objects/[a-f0-9]{{64}})"
    need({relative.split("/")[0] for relative in files} == namespaces and
         all(re.fullmatch(locator, file) and re.fullmatch(r"[a-f0-9]{64}", digest) for file, digest in files.items()),
         "Invalid retained synthetic inventory")
    expected_root = namespaces | set(extra_names) | ({backup_name} if backup_name is not None else set())
    need(set(adb("shell", "ls", "-A", "-1", guest_root).splitlines()) == expected_root,
         "The first Settings destination is not unchanged; the backup must not be repeated")
    for namespace in namespaces:
        leaves = {relative.split("/", 1)[1] for relative in files if relative.startswith(f"{namespace}/")}
        need(set(adb("shell", "ls", "-A", "-1", f"{guest_root}/{namespace}").splitlines()) == leaves,
             "The first Settings destination contains changed fixture entries")
    for relative, digest in files.items():
        need(adb("shell", "sha256sum", f"{guest_root}/{relative}").split() == [digest, f"{guest_root}/{relative}"],
             "The first Settings destination contains changed fixture bytes")


def stage_synthetic_files(adb, fixture, destination, files):
    # Claim the leaf first; do not touch a child if exclusive mkdir fails.
    adb("shell", "mkdir", destination)
    namespaces = sorted({relative.split("/", 1)[0] for relative in files})
    adb("shell", "mkdir", *(f"{destination}/{namespace}" for namespace in namespaces))
    for relative in files:
        adb("push", fixture / relative, f"{destination}/{relative}")
    verify_unchanged_settings_destination(adb, destination, files)


def stage_independent_fixture_pair(adb, guest_root, folder, fixtures, admit):
    children = independent_fixture_children(folder)
    need(guest_root == f"/sdcard/Documents/{folder}" and len(fixtures) == len(children),
         "The staged independent fixtures must match the exact fresh guest folder")
    admit()
    adb("shell", "mkdir", guest_root)
    for name, entry in zip(children, fixtures):
        destination = f"{guest_root}/{name}"
        if entry is None:
            # An explicitly empty fixture is different from a missing populated inventory.
            adb("shell", "mkdir", destination)
            need(not adb("shell", "ls", "-A", "-1", destination).splitlines(),
                 "The fresh synthetic Move destination is not empty")
        else:
            fixture, files = entry
            stage_synthetic_files(adb, fixture, destination, files)


def exercise_default_empty_move(run, adb, ns, fixture, files, hashes):
    folder = "PristinePage-tree-" + uuid.uuid4().hex[:12]
    parent = f"/sdcard/Documents/{folder}"
    left, right = (f"{parent}/{child}" for child in independent_fixture_children(folder))

    def admit():
        recheck_target(run, ns)

    admit()
    adb("shell", "mkdir", "-p", "/sdcard/Documents")
    # Files requests both nonce-suffixed children. Use the same folder token for staging and for the exact JUnit method.
    stage_independent_fixture_pair(adb, parent, folder, ((fixture, files), None), admit)
    run.save(run.path("default-empty-move-fixture.json"), {"folder": folder, "left": left, "right": right}, durable=True)
    admit()
    output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", DEFAULT_EMPTY_MOVE_CASE,
                 "-e", "libraryFixtureFolder", folder, RUNNER, timeout=210, allowed=(0, 1))
    run.path("default-empty-move-instrumentation.txt").write_text(output, encoding="utf-8")
    admit()
    verify_unchanged_settings_destination(adb, left, files)
    passed, failed = read_results(output, (DEFAULT_EMPTY_MOVE_CASE,))
    run.save(run.path("outcomes.json"), {"passed": passed, "failed": failed, "installedSha256": hashes}, durable=True)
    return bool(failed)


def exercise_selected_append(run, adb, ns, raw, guest_root, folder, files, received, hashes, operation, missing, missing_bytes):
    left, right = (f"{guest_root}/{name}" for name in independent_fixture_children(folder))
    verify_unchanged_settings_destination(adb, left, files)
    verify_unchanged_settings_destination(adb, right, received)
    require_cold_backup_app(adb)
    need("library-selected-merge-v1" not in adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines(),
         "A retained selected append must never be repeated")
    status = run.path("independent-roots-grants.json")
    run.save(status, {"fixture": folder, "state": "cleanup-unconfirmed"}, durable=True)
    try:
        recheck_target(run, ns)
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", SELECTED_APPEND_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation,
                     "-e", "librarySelectedAppendBytes", str(missing_bytes), RUNNER, timeout=190)
        run.path("independent-roots-append-instrumentation.txt").write_text(output, encoding="utf-8")
        passed, failed = read_results(output, (SELECTED_APPEND_CASE,))
        if not failed:
            marker_path = f"generations/{operation}.complete"
            catalog_path = f"catalogs/{operation}.sqlite"
            baseline_path, = (name for name in files if name.startswith("generations/"))
            baseline_text = adb("shell", "cat", f"{left}/{baseline_path}")
            baseline = baseline_text.splitlines()
            marker_text = adb("shell", "cat", f"{left}/{marker_path}")
            marker = marker_text.splitlines()
            need(len(baseline) == 7 and len(marker) == 7 and
                 marker[:5] == [baseline[0], baseline[1], operation, baseline[2], baseline[4]] and
                 marker[5].isdigit() and 0 < int(marker[5]) <= 2 * 1024 * 1024 and re.fullmatch(r"[a-f0-9]{64}", marker[6]),
                 "The selected append did not publish one exact successor")
            stage_name = f"merge-staging-{operation}"
            verify_unchanged_settings_destination(adb, left, files | {
                marker_path: sha256(marker_text.encode("ascii")).hexdigest(), catalog_path: marker[6], f"objects/{missing}": missing,
            }, backup_name=stage_name)
            need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage_name}").strip(), "The selected append retained a staged provider file")
            need(adb("shell", "stat", "-c", "%s", f"{left}/{catalog_path}").strip() == marker[5],
                 "The selected append catalog extent differs from its marker")
            catalog = raw / "selected-append-catalog.sqlite"
            adb("pull", f"{left}/{catalog_path}", catalog, timeout=20)
            need(catalog.stat().st_size == int(marker[5]) and sha(catalog) == marker[6], "The pulled selected append catalog changed")
            verify_selected_append_catalog(catalog, synthetic_scan()[0], missing)
            incoming_marker, = (name for name in received if name.startswith("generations/"))
            source_text = adb("shell", "cat", f"{right}/{incoming_marker}")
            stage = f"files/library-selected-merge-v1/merge-stages/{operation}"
            intent = adb("shell", "run-as", APP, "cat", f"{stage}/merge.intent")
            completion = adb("shell", "run-as", APP, "cat", f"{stage}/selected-merge.complete")
            verify_selected_append_records(intent, completion, baseline_text, source_text, marker_text)
            need(adb("shell", "run-as", APP, "sha256sum", f"{stage}/catalog.sqlite").split() ==
                 [marker[6], f"{stage}/catalog.sqlite"], "The private selected append stage differs from the external catalog")
            run.save(run.path("selected-append-readback.json"), {
                "generation": operation, "predecessor": baseline[2], "catalogSha256": marker[6],
                "catalogBytes": int(marker[5]), "missingBytes": missing_bytes, "copiedObjectSha256": missing,
                "privateIntentSha256": sha256(intent.encode("ascii")).hexdigest(),
                "privateCompletionSha256": sha256(completion.encode("ascii")).hexdigest(),
            }, durable=True)
            run.save(status, {"fixture": folder, "state": "prior-inventory-restored"}, durable=True)
        return {"passed": passed, "failed": failed, "installedSha256": hashes}
    finally:
        recheck_target(run, ns)
        need(adb("shell", "ls", "-A", "-1", guest_root).splitlines() == sorted(independent_fixture_children(folder)),
             "The selected append changed its synthetic parent")
        verify_unchanged_settings_destination(adb, right, received)
        # Even a failed move may have published a child. Preserve all evidence; never replay to force a passing result.
        for relative, digest in files.items():
            leaf = f"{left}/{relative}"
            need(adb("shell", "sha256sum", leaf).split() == [digest, leaf],
                 "The selected append changed predecessor or unreferenced fixture bytes")


def verify_selected_append_records(intent, completion, baseline_marker, incoming_marker, successor_marker):
    expected_markers = baseline_marker + incoming_marker + successor_marker
    header = "pristinepage-library-copy-intent-v1\n"
    fields = re.fullmatch(r"([a-f0-9]{64})\n([a-f0-9]{64})\n",
                          intent[len(header):-len(expected_markers)] if expected_markers else "")
    need(intent.startswith(header) and intent.endswith(expected_markers) and fields is not None and fields[1] != fields[2],
         "The private selected append intent does not bind both roots and all three exact markers")
    if completion is not None:
        need(completion == "pristinepage-selected-merge-complete-v1\n" + intent,
             "The private selected append completion does not match its exact intent")
    return fields.groups()


def verify_settings_import_records(intent, completion, baseline_marker, incoming_marker, successor_marker, grant, issuing_pointer):
    error = "The private Settings Import receipt does not bind its exact issuing pointer and successor"
    baseline, _, child = map(parse_move_fixture_marker, (baseline_marker, incoming_marker, successor_marker))
    need(child[1] == baseline[1] and child[3] == baseline[2] and child[2] not in {baseline[2], baseline[3]}, error)
    access = re.fullmatch(rf"(pristinepage-library-grant-v1\n{UUID_TEXT}\n3\n"
                          r"content://com\.android\.externalstorage\.documents/tree/[!-~]{1,4096}\n)([a-f0-9]{64})\n", grant)
    need(access is not None and sha256(access[1].encode("ascii")).hexdigest() == access[2], error)
    fields = issuing_pointer.splitlines()
    need(len(fields) == 7 and re.fullmatch(r"[1-9][0-9]{0,18}", fields[2]) is not None, error)
    activation = int(fields[2])
    need(2 <= activation < 2**63 - 1 and issuing_pointer == move_pointer(baseline_marker, activation, grant), error)

    markers = baseline_marker + incoming_marker + successor_marker
    header = "pristinepage-selected-library-import-intent-v1\n"
    proof = sha256((grant + baseline_marker).encode("ascii")).hexdigest()
    roots = re.fullmatch(rf"([a-f0-9]{{64}})\n([a-f0-9]{{64}})\n{activation}\n{proof}\n",
                         intent[len(header):-len(markers)])
    need(intent.startswith(header) and intent.endswith(markers) and roots is not None and roots[1] != roots[2]
         and completion == "pristinepage-selected-import-complete-v1\n" + intent, error)
    return roots.groups()


def parse_move_fixture_marker(value):
    pattern = (rf"pristinepage-library-v1\n({UUID_TEXT})\n({UUID_TEXT})\n({UUID_TEXT}|-)\n8\n"
               r"([1-9][0-9]{0,6})\n([a-f0-9]{64})\n")
    match = re.fullmatch(pattern, value)
    # The cap is for the known synthetic witness, not a limit on user libraries.
    need(match is not None and match[2] != match[3] and 512 <= int(match[4]) <= 2 * 1024 * 1024 and int(match[4]) % 512 == 0,
         "The synthetic Move generation marker is invalid")
    return match


def verify_pending_move_records(*, move, merge, completion, source_marker, destination_marker, child_marker,
                                source_uri, destination_uri, boot, operation, issuing_pointer, issuing_pointer_sha256,
                                source_grant, destination_grant, source_verification, destination_verification, issuing_activation=2):
    """Authenticate the pre-swap readback and derive the only acceptable successor pointer."""
    error = "The selected Move receipt or pointer does not match its exact confirmation"
    need(type(boot) is int and 0 < boot <= 2**31 - 1 and re.fullmatch(UUID_TEXT, operation) and source_uri != destination_uri, error)
    need(type(issuing_activation) is int and 0 < issuing_activation < 2**63 - 1, error)
    source, dest, child = [parse_move_fixture_marker(value) for value in (source_marker, destination_marker, child_marker)]
    need(source[1] != dest[1] and child[1] == dest[1] and child[2] == operation and child[3] == dest[2] and
         operation not in {source[2], source[3], dest[2], dest[3]}, error)
    dest_root, source_root = verify_selected_append_records(merge, None, destination_marker, source_marker, child_marker)
    grant_pattern = rf"pristinepage-library-grant-v1\n({UUID_TEXT})\n3\n[!-~]{{1,4096}}\n[a-f0-9]{{64}}\n"
    left, right = [re.fullmatch(grant_pattern, record) for record in (source_grant, destination_grant)]
    need(left is not None and right is not None and left[1] != right[1], error)

    def checked(body):
        return body + sha256(body.encode("ascii")).hexdigest() + "\n"

    def grant(grant_id, uri):
        prefix = "content://com.android.externalstorage.documents/tree/"
        need(uri.startswith(prefix) and len(uri) <= 4096 and re.fullmatch(r"[!-\x7e]+", uri[len(prefix):]) and
             not any(bad in uri[len(prefix):] for bad in "/?#"), error)
        return checked(f"pristinepage-library-grant-v1\n{grant_id}\n3\n{uri}\n")

    need(source_grant == grant(left[1], source_uri) and destination_grant == grant(right[1], destination_uri) and
         source_verification == source_marker and destination_verification == child_marker, error)
    move_body = (f"pristinepage-selected-move-intent-v2\n{boot}\n{operation}\n{issuing_activation}\n{source_root}\n{dest_root}\n" +
                 source_grant + destination_grant + source_marker + destination_marker)
    need(move == checked(move_body) and completion == "pristinepage-selected-move-complete-v1\n" + merge + move and
         issuing_pointer == move_pointer(source_marker, issuing_activation, source_grant) and
         sha256(issuing_pointer.encode("ascii")).hexdigest() == issuing_pointer_sha256, error)
    return sha256(completion.encode("ascii")).hexdigest(), move_pointer(child_marker, issuing_activation + 1, destination_grant)


def move_pointer(marker, activation, grant):
    marker_fields = marker.splitlines()
    digest = sha256((grant + marker).encode("ascii")).hexdigest()
    body = f"pristinepage-active-library-v2\n{marker_fields[1]}\n{activation}\n{grant.splitlines()[1]}\n{marker_fields[2]}\n{digest}\n"
    return body + sha256(body.encode("ascii")).hexdigest() + "\n"


def verify_move_recovery_records(pending, *, adopted_pointer, observed_completion_sha256):
    """Compare against evidence pinned before the cold launch, not a new parse of mutable support records."""
    digest, expected = pending
    need(adopted_pointer == expected and observed_completion_sha256 == digest,
         "The recovered Move pointer or completion does not match the pre-launch proof")
    return digest


def verify_move_acknowledgment(pending, adopted_pointer, completion, acknowledgment):
    """Bind the observed acknowledgment to authenticated completion bytes and the exact adopted pointer."""
    digest = verify_move_recovery_records(pending, adopted_pointer=adopted_pointer,
                                          observed_completion_sha256=sha256(completion.encode("ascii")).hexdigest())
    fields = adopted_pointer.splitlines()
    error = "The selected Move acknowledgment does not match the exact adoption"
    need(len(fields) == 7 and fields[0] == "pristinepage-active-library-v2" and
         re.fullmatch(r"[1-9][0-9]{0,18}", fields[2]) and re.fullmatch(r"[a-f0-9]{64}", fields[5]), error)
    expected = f"pristinepage-selected-move-adopted-v1\n{digest}\n{fields[2]}\n{fields[5]}\n"
    need(acknowledgment == expected, error)
    return sha256(acknowledgment.encode("ascii")).hexdigest()


def exercise_selected_repeat(run, adb, ns, raw, guest_root, folder, files, received, hashes, operation, repeat, missing, missing_bytes):
    left, right = (f"{guest_root}/{name}" for name in independent_fixture_children(folder))
    scope = f"library-selected-repeat-{operation}"
    need(re.fullmatch(UUID_TEXT, operation) and re.fullmatch(UUID_TEXT, repeat) and operation != repeat,
         "The selected repeat needs two fresh, distinct IDs")
    verify_unchanged_settings_destination(adb, left, files)
    verify_unchanged_settings_destination(adb, right, received)
    require_cold_backup_app(adb)
    need(scope not in adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines(),
         "A retained selected repeat scope must never be repeated")
    status = run.path("independent-roots-grants.json")
    run.save(status, {"fixture": folder, "state": "cleanup-unconfirmed"}, durable=True)
    try:
        recheck_target(run, ns)
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", SELECTED_REPEAT_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation,
                     "-e", "librarySelectedRepeatOperation", repeat, "-e", "librarySelectedAppendBytes", str(missing_bytes), RUNNER, timeout=260)
        run.path("independent-roots-append-instrumentation.txt").write_text(output, encoding="utf-8")
        passed, failed = read_results(output, (SELECTED_REPEAT_CASE,))
        if not failed:
            labels = ("selected-append", "selected-repeat")
            readings, _ = observe_selected_history(adb, folder, files, received, scope, [operation, repeat],
                                                   catalogs=[raw / f"{label}-catalog.sqlite" for label in labels])
            need(readings[0]["copiedObjectSha256"] == missing and readings[0]["missingBytes"] == missing_bytes,
                 "The selected repeat copied different synthetic bytes")
            for label, record in zip(labels, readings):
                run.save(run.path(f"{label}-readback.json"), record, durable=True)
            run.save(status, {"fixture": folder, "state": "prior-inventory-restored"}, durable=True)
        return {"passed": passed, "failed": failed, "installedSha256": hashes}
    finally:
        recheck_target(run, ns)
        need(adb("shell", "ls", "-A", "-1", guest_root).splitlines() == sorted(independent_fixture_children(folder)),
             "The repeat selected append changed its synthetic parent")
        verify_unchanged_settings_destination(adb, right, received)
        for relative, digest in files.items():
            leaf = f"{left}/{relative}"
            need(adb("shell", "sha256sum", leaf).split() == [digest, leaf],
                 "The repeat selected append changed predecessor or unreferenced fixture bytes")


def exercise_selected_delivery_death(run, adb, ns, raw, guest_root, folder, files, incoming, hashes, operation, grants):
    left, right = (f"{guest_root}/{name}" for name in independent_fixture_children(folder))
    scope = f"library-selected-death-{operation}"
    require_cold_backup_app(adb)
    verify_unchanged_settings_destination(adb, left, files)
    verify_unchanged_settings_destination(adb, right, incoming)
    require_same_repeat_grants(grants, read_app_persisted_grants(adb))
    need(scope not in adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines(),
         "A retained selected death attempt must never be repeated")
    recheck_target(run, ns)
    # Persist the one-use admission before the writer, including when the command or transport loses its result.
    spend_settings_retry(raw.parent, SELECTED_REPEAT_PASSED, dict(operation=operation, destination=folder, kind="selected-delivery-death"))
    run.save(run.path("selected-death-attempt.json"), {"operation": operation, "fixture": folder, "state": "armed"}, durable=True)
    output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", SELECTED_DEATH_CASE,
                 "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation, RUNNER, timeout=180, allowed=(0, 1))
    run.path("selected-death-instrumentation.txt").write_text(output, encoding="utf-8")
    checkpoint = read_selected_delivery_death(output, operation)
    return complete_selected_delivery_death(run, adb, ns, raw, folder, files, incoming, hashes, operation, grants, checkpoint)


def complete_selected_delivery_death(run, adb, ns, raw, folder, files, incoming, hashes, operation, grants, checkpoint):
    old_pid, fingerprint = checkpoint
    scope = f"library-selected-death-{operation}"
    recheck_target(run, ns)
    require_selected_cold_process(adb, old_pid)
    require_same_repeat_grants(grants, read_app_persisted_grants(adb))
    before = observe_selected_history(adb, folder, files, incoming, scope, [operation], catalogs=[raw / "selected-death-catalog.sqlite"])
    run.save(run.path("selected-death-before-cold.json"), before, durable=True)
    recheck_target(run, ns)
    require_selected_cold_process(adb, old_pid)
    try:
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", SELECTED_DEATH_RECOVERY_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation,
                     "-e", "librarySelectedAppendPreviousPid", old_pid,
                     "-e", "librarySelectedAppendGrantInventory", fingerprint, RUNNER, timeout=75, allowed=(0, 1))
        run.path("selected-death-cold-instrumentation.txt").write_text(output, encoding="utf-8")
        passed, failed = read_results(output, (SELECTED_DEATH_RECOVERY_CASE,))
    finally:
        recheck_target(run, ns)
        require_selected_cold_process(adb, old_pid)
        require_same_repeat_grants(grants, read_app_persisted_grants(adb))
        after = observe_selected_history(adb, folder, files, incoming, scope, [operation])
        run.save(run.path("selected-death-after-cold.json"), after, durable=True)
        need(before == after, "Cold selected append recovery changed retained evidence")
    return {"passed": passed, "failed": failed, "installedSha256": hashes}


def select_selected_repeat(enabled, *, selected_append, reassigned, failed_host):
    need(not enabled or (selected_append and reassigned is None and not failed_host),
         "Repeated selected append requires the standalone lane and the exact successful predecessor")
    return enabled


def select_selected_death(enabled, *, selected_append, repeat, reassigned, failed_host):
    need(not enabled or (selected_append and not repeat and reassigned is None and not failed_host),
         "Selected append death requires the exact repeat predecessor and a standalone synthetic scope")
    return enabled


def parse_app_persisted_grants(text, *, with_created=False):
    """Decode only the Android 9 package-filtered grant section, never a global dump."""
    refused = "Could not establish the package-scoped persisted grant inventory"
    rows = text.strip().splitlines()
    need(len(text) <= 65536 and len(rows) >= 3 and rows[0] == URI_PERMISSIONS_HEADER and
         re.fullmatch(r"-{16,}", rows[-1]), refused)
    body = [row for row in rows[1:-1] if row]
    if [row.strip() for row in body] == ["(nothing)"]:
        return ()
    need(len(body) >= 5 and body[0] == "  Granted Uri Permissions:" and re.fullmatch(r"  \* UID [1-9][0-9]{0,4} holds:", body[1]), refused)
    result = {}
    index = 2
    while index < len(body):
        need(index + 2 < len(body), refused)
        uri, package, modes = body[index:index + 3]
        locator = re.fullmatch(r"    UriPermission\{[a-f0-9]+ (content://\S+) \[user (0)\]( \[prefix\])?\}", uri)
        parties = re.fullmatch(rf"      targetUserId=0 sourcePkg=([a-zA-Z0-9._]+) targetPkg={re.escape(APP)}", package)
        bits = re.fullmatch(r"      mode=0x[0-3] owned=0x[0-3] global=0x[0-3] persistable=0x[0-3] persisted=0x([0-3])(?: persistedCreate=([0-9]+))?", modes)
        need(locator is not None and parties is not None and bits is not None, refused)
        if bits[1] != "0":
            grant = (locator[1], bool(locator[3]), parties[1], int(bits[1]))
            need(grant not in result and len(result) < 8, refused)
            if with_created:
                need(bits[2] is not None and re.fullmatch(r"[1-9][0-9]{0,18}", bits[2]) and int(bits[2]) <= 2**63 - 1, refused)
            result[grant] = int(bits[2]) if with_created else None
        index += 3
        while index < len(body) and re.fullmatch(r"      (?:readOwners:|writeOwners:|  \* .+)", body[index]):
            index += 1
    return tuple((*grant, result[grant]) if with_created else grant for grant in sorted(result))


# API 28's direct permissions subcommand ignores -p. Use the package-scoped branch and filter unrelated sections before they reach ADB.
APP_PERSISTED_GRANTS_COMMAND = (f"set -o pipefail; dumpsys -t 10 activity -a -p {APP} | "
                                f"sed -n '/^{URI_PERMISSIONS_HEADER}$/,/^----------------/p'")


def read_app_persisted_grants(adb, *, with_created=False):
    return parse_app_persisted_grants(adb("shell", APP_PERSISTED_GRANTS_COMMAND, timeout=20), with_created=with_created)


def require_same_repeat_grants(expected, actual):
    need(actual == expected, "The package's persisted grant inventory changed")


def verify_library_move_spend(text, key, size, digest, *, final_node=None, parent_hash=None):
    fields = text.splitlines()
    need(0 < len(text.encode("ascii")) <= 512 and text == "\n".join(fields) + "\n" and len(fields) == 6 and
         fields[:2] == ["pristinepage-library-move-spent-v1", key] and re.fullmatch(r"[a-f0-9]{64}", fields[2]) and
         re.fullmatch(r"[0-9]+:[1-9][0-9]*", fields[3]) and fields[4:] == [digest, str(size)],
         "The library move spend does not bind its exact payload")
    if final_node is not None:
        need(fields[3] == ":".join(final_node), "The library move spend does not bind the exact published file identity")
    if parent_hash is not None:
        need(fields[2] == parent_hash, "The library move spend does not bind its exact publication parents")


def verify_library_move_spends(adb, stage, actual_names, payloads):
    expected = {sha256(leaf.encode("ascii")).hexdigest(): proof for leaf, proof in payloads.items()}
    need(actual_names == {f"{key}.spent" for key in expected}, "The selected append move spend inventory differs")
    fingerprints = {}
    for key, (size, digest) in expected.items():
        path = f"{stage}/{key}.spent"
        extent = adb("shell", "run-as", APP, "stat", "-c", "%s", path).strip()
        need(re.fullmatch(r"[1-9][0-9]{0,2}", extent) and int(extent) <= 512, "The library move spend extent is invalid")
        text = adb("shell", "run-as", APP, "cat", path)
        need(len(text.encode("ascii")) == int(extent), "The library move spend extent changed")
        verify_library_move_spend(text, key, size, digest)
        fingerprints[key] = sha256(text.encode("ascii")).hexdigest()
    return fingerprints


def read_selected_history_record(command, path, maximum):
    size = command("stat", "-c", "%s", path).strip()
    error = "Invalid selected history record extent"
    need(re.fullmatch(r"[1-9][0-9]{0,3}", size) and int(size) <= maximum, error)
    text = command("head", "-c", str(maximum + 1), path)
    need(len(text.encode("ascii")) == int(size), error)
    return text


def move_leaf_metadata(command, path, maximum):
    kind = r"regular (?:empty )?file" if maximum == 0 else "regular file"
    observed = re.fullmatch(rf"{kind}:([0-9]+):([1-9][0-9]*):(0|[1-9][0-9]{{0,6}}):([0-9]+):([0-9]+)\n",
                             command("stat", "-c", "%F:%d:%i:%s:%Y:%Z", path))
    need(observed is not None and (1 <= int(observed[3]) <= maximum or maximum == int(observed[3]) == 0),
         "The private Move leaf is not a bounded regular file")
    return observed.groups()


def read_stable_move_leaf(command, path, maximum, *, text=True):
    """Read the exact bounded leaf, including a device-side digest to reject transport newline normalization."""
    before = move_leaf_metadata(command, path, maximum)
    record = command("head", "-c", str(maximum + 1), path) if text else None
    fields = command("sha256sum", path).split()
    need(len(fields) == 2 and fields[1] == path and re.fullmatch(r"[a-f0-9]{64}", fields[0]) and
         (not text or (len(record.encode("ascii")) == int(before[2]) and sha256(record.encode("ascii")).hexdigest() == fields[0])) and
         move_leaf_metadata(command, path, maximum) == before, "The private Move leaf changed during readback")
    return record, {"node": before, "sha256": fields[0]}


def cold_reopen_selected_empty_move(private, moved, read_pointer, read_settings, destination_tree, cold, *, timeout=60):
    """Keep the live Settings operation alive through private acknowledgment and foreground delivery."""
    need(len(moved) == 7 and moved[0] == "pristinepage-active-library-v2" and
         re.fullmatch(r"[1-9][0-9]*", moved[2]) and moved[3] == moved[4] and re.fullmatch(UUID_TEXT, moved[4]),
         "The selected pointer does not name this empty Move")
    activation, operation = moved[2], moved[4]
    attempt = f"files/library-empty-move-v1/{operation}"
    deadline = time.monotonic() + timeout
    while True:
        need(read_pointer() == moved, "The selected pointer changed while waiting for Move delivery")
        if "move-empty.ack" in private("ls", "-A", "-1", attempt).splitlines():
            complete, proof = read_stable_move_leaf(private, f"{attempt}/move-empty.complete", 512)
            ack, _ = read_stable_move_leaf(private, f"{attempt}/move-empty.ack", 512)
            need(re.fullmatch(rf"pristinepage-empty-destination-move-complete-v1\n{operation}\n[a-f0-9]{{64}}\n", complete)
                 and ack == f"pristinepage-empty-destination-move-adopted-v1\n{operation}\n{proof['sha256']}\n{activation}\n",
                 "The empty Move acknowledgment differs")
            if selected_empty_move_settings_ready(read_settings(), destination_tree):
                need(read_pointer() == moved, "The selected pointer changed before cold reopen")
                return cold()
        remaining = deadline - time.monotonic()
        need(remaining > 0, "The selected empty Move was not acknowledged and delivered; do not cold-reopen or Apply")
        time.sleep(min(0.5, remaining))


def selected_tree_settings_label(tree_uri):
    """Mirror Settings' label for an already verified local Files grant."""
    prefix = "content://com.android.externalstorage.documents/tree/"
    encoded = tree_uri.removeprefix(prefix)
    document = unquote(encoded, errors="strict")
    volume, _, relative_path = document.partition(":")
    need(tree_uri.startswith(prefix) and volume in ("home", "primary") and relative_path and
         quote(document, safe="!'()*") == encoded, "Expected an exact local Files tree URI for Settings")
    return relative_path


def selected_empty_move_settings_ready(hierarchy, selected_tree):
    folder_label = selected_tree_settings_label(selected_tree)
    nodes = [node for node in hierarchy.iter("node") if node.get("package") == APP]
    labels = {node.get("text") for node in nodes}
    if folder_label not in labels or "The library folder is unavailable or could not be verified." in labels:
        return False
    parents = {child: node for node in nodes for child in node}
    for node in nodes:
        if node.get("text") != "Change library folder":
            continue
        while node is not None and node.get("clickable") != "true":
            node = parents.get(node)
        if node is not None and node.get("enabled") == "true":
            return True
    return False


def observe_move_private(private, folder, operation, source_generation, payloads, *, settings_move=False, interlock=False,
                         final_nodes=None, late_grant_loss=False):
    """Capture an exact private Move attempt, without changing any guest file."""
    independent_fixture_children(folder)
    need(all(re.fullmatch(UUID_TEXT, item) for item in (operation, source_generation)) and operation != source_generation,
         "Invalid synthetic Move generation")
    need(not (settings_move and interlock) and (not late_grant_loss or interlock), "Move fixture modes are exclusive")
    need((not interlock and final_nodes is None) or (final_nodes is not None and final_nodes.keys() == payloads.keys() and
         all(len(node) == 2 and re.fullmatch(r"[0-9]+:[1-9][0-9]*", ":".join(node)) for node in final_nodes.values())),
         "Missing exact published file identities")
    scope = "files" if settings_move else f"files/library-move-{'interlock' if interlock else 'death'}-{folder}"
    settings = f"{scope}/library-settings"
    grants, verifications = (f"{settings}/{leaf}" for leaf in ("folder-grants", "folder-verifications"))
    storage = f"{scope}/library-selected-merge-v1"
    stages = f"{storage}/merge-stages"
    attempt = f"{stages}/{operation}"
    lane = "library-selected-merge-v1.lock"
    scratch = f"{scope}/{'library-working-scratch' if settings_move else 'scratch'}"

    def directory_nodes(paths):
        observed = {path: private("stat", "-c", "%F:%d:%i", path) for path in paths}
        need(all(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*\n", node) for node in observed.values()),
             "Unexpected private Move directory identity")
        return observed

    def listing(path):
        entries = private("ls", "-A", "-1", path).splitlines()
        need(len(set(entries)) == len(entries), "Ambiguous private Move inventory")
        return set(entries)

    parents = directory_nodes(("files", scope, settings, grants, verifications, storage, stages, attempt, scratch))
    residues = listing(scratch)
    residue = None
    if settings_move or interlock:
        need(not residues, "The acknowledged Settings Move left private scratch")
    else:
        # Death occurs inside the final pair verification, after the two temporary catalog readers already closed.
        need(len(residues) == 1 and all(re.fullmatch(r"library-pair-[0-9]+", leaf) for leaf in residues),
             "Unexpected Move writer-death scratch inventory")
        residue = f"{scratch}/{next(iter(residues))}"
        parents.update(directory_nodes((residue,)))
    stable = {}

    def read(path, maximum, *, text=True):
        record, stable[path] = read_stable_move_leaf(private, path, maximum, text=text)
        return record

    move = read(f"{attempt}/move.intent", 10 * 1024)
    fields = move.split("\n", 13)
    need(len(fields) == 14 and fields[0] == "pristinepage-selected-move-intent-v2" and fields[2] == operation and
         all(re.fullmatch(UUID_TEXT, fields[index]) for index in (7, 12)) and fields[7] != fields[12],
         "Move intent did not name two distinct private grant records")
    source_id, destination_id = fields[7], fields[12]
    source_name, destination_name = f"{source_id}-{source_generation}", f"{destination_id}-{operation}"
    records = {
        "move": move,
        "merge": read(f"{attempt}/merge.intent", 1024),
        "completion": read(f"{attempt}/selected-merge.complete", 12 * 1024),
        "source_grant": read(f"{grants}/{source_id}", 4352),
        "destination_grant": read(f"{grants}/{destination_id}", 4352),
        "source_verification": read(f"{verifications}/{source_name}", 256),
        "destination_verification": read(f"{verifications}/{destination_name}", 256),
    }
    origin = read(f"{settings}/default-origin", 320)
    read(f"{scope}/{lane}", 0, text=False)
    catalog = f"catalogs/{operation}.sqlite"
    marker = f"generations/{operation}.complete"
    need(len(payloads) == 3 and {catalog, marker} <= payloads.keys() and
         all(re.fullmatch(r"objects/[a-f0-9]{64}", name) for name in payloads.keys() - {catalog, marker}),
         "The fixture must publish exactly one catalog, marker, and new original")
    read(f"{attempt}/catalog.sqlite", 2 * 1024 * 1024, text=False)
    fingerprint = stable[f"{attempt}/catalog.sqlite"]
    need((int(fingerprint["node"][2]), fingerprint["sha256"]) == payloads[catalog], "The retained Move catalog differs from the destination")
    spent = {sha256(leaf.encode("ascii")).hexdigest(): leaf for leaf in payloads}
    for key, leaf in spent.items():
        verify_library_move_spend(read(f"{attempt}/{key}.spent", 512), key, *payloads[leaf],
                                  final_node=None if final_nodes is None else final_nodes[leaf])
    settings_entries = listing(settings)
    known = {"active-library", "folder-grants", "folder-verifications", "default-origin"}
    pending = settings_entries - known
    active, active_node = read_stable_move_leaf(private, f"{settings}/active-library", 320)
    attempt_records = {"catalog.sqlite", "merge.intent", "move.intent", "selected-merge.complete"} | {f"{key}.spent" for key in spent}
    if settings_move or interlock:
        need(not pending, "The acknowledged Settings Move has unexpected private pointer stages")
        settlement = {"acknowledgment": None if late_grant_loss else read(f"{attempt}/move.ack", 256)}
        if settings_move:
            issuing_path = f"{scope}/library-settings-move-witness-{folder}"
            settlement["issuing"] = read(issuing_path, 320)
            need(active_node["node"][:2] != stable[issuing_path]["node"][:2], "The Settings Move pointer aliases the witness")
        if not late_grant_loss:
            attempt_records.add("move.ack")
    else:
        need(len(pending) == 1 and all(re.fullmatch(r"\.active-library-[0-9]+\.pending", item) for item in pending),
             "The exact unpublished Move pointer stage was not retained")
        pending_path = f"{settings}/{next(iter(pending))}"
        settlement = {"pending": read(pending_path, 320)}
        need(active_node["node"][:2] != stable[pending_path]["node"][:2], "The active Move pointer aliases the dead writer's pending file")
    expected = {
        settings: known | pending,
        grants: {source_id, destination_id},
        verifications: {source_name, destination_name},
        storage: {"merge-stages"},
        stages: {operation},
        attempt: attempt_records,
        scratch: residues,
    }
    if not settings_move:
        expected[scope] = {"library-settings", "library-selected-merge-v1", lane, "scratch"}
        if residue is not None:
            expected[residue] = set()
    need(all(listing(path) == entries for path, entries in expected.items()) and directory_nodes(parents) == parents,
         "Unexpected retained private Move inventory")
    return {"active": active, "activeNode": active_node, "origin": origin, **settlement, "records": records, "stable": stable, "parents": parents}


def verify_move_private_transition(before, after, pending):
    need(before["stable"] == after["stable"] and before["parents"] == after["parents"] and before["records"] == after["records"] and
         before["active"] != pending[1] and before["pending"] == after["pending"] == pending[1] and
         before["activeNode"]["node"][:2] != after["activeNode"]["node"][:2],
         "The cold Move changed retained private evidence or did not replace the active pointer")
    completion = sha256(after["records"]["completion"].encode("ascii")).hexdigest()
    return verify_move_recovery_records(pending, adopted_pointer=after["active"], observed_completion_sha256=completion)


def verify_pending_move_private(observed, **fixture):
    pending = verify_pending_move_records(**observed["records"], issuing_pointer=observed["active"], **fixture)
    need(observed["pending"] == pending[1], "The unpublished Move pointer does not match the sole confirmed successor")
    return pending


def observe_move_folders(adb, folder, source_files, destination_files, *, operation=None, baseline=None,
                         destination_first=False):
    """Observe both exact synthetic trees without staging, adopting, or changing grants."""
    error = "The exact synthetic Move folder inventory changed"
    need((operation is None and baseline is None) or (re.fullmatch(UUID_TEXT, operation or "") and baseline is not None), error)
    left, right = independent_fixture_children(folder)
    if destination_first:
        left, right = right, left
    parent = f"/sdcard/Documents/{folder}"
    source, destination = f"{parent}/{left}", f"{parent}/{right}"
    namespaces = {"catalogs", "generations", "objects"}
    locator = rf"(?:catalogs/{UUID_TEXT}\.sqlite|generations/{UUID_TEXT}\.complete|objects/[a-f0-9]{{64}})"

    def guest(*args):
        return adb("shell", *args)

    listings = {}

    def observe_directory(path, entries):
        node = guest("stat", "-c", "%F:%d:%i", path)
        need(re.fullmatch(r"directory:[0-9]+:[1-9][0-9]*\n", node) and
             sorted(guest("ls", "-A", "-1", path).splitlines()) == sorted(entries), error)
        listings[path] = entries
        return node

    def starter(files):
        need(len(files) == 4 and all(re.fullmatch(locator, leaf) and re.fullmatch(r"[a-f0-9]{64}", digest)
                                    for leaf, digest in files.items()), error)
        markers = [leaf for leaf in files if leaf.startswith("generations/")]
        objects = [leaf for leaf in files if leaf.startswith("objects/")]
        need(len(markers) == 1 and f"catalogs/{markers[0].split('/')[1].removesuffix('.complete')}.sqlite" in files and
             len(objects) == 2 and all(leaf == f"objects/{files[leaf]}" for leaf in objects), error)
        return markers[0]

    start_source, start_destination = starter(source_files), starter(destination_files)
    directories = {parent: observe_directory(parent, {left, right})}
    merged = dict(destination_files)
    child_marker, extras, payloads = None, set(), {}
    if operation is not None:
        stage = f"merge-staging-{operation}"
        extras.add(stage)
        directories[f"{destination}/{stage}"] = observe_directory(f"{destination}/{stage}", ())
        marker, catalog = f"generations/{operation}.complete", f"catalogs/{operation}.sqlite"
        missing = source_files.keys() - destination_files.keys()
        missing = {leaf for leaf in missing if leaf.startswith("objects/")}
        need(len(missing) == 1 and marker not in merged and catalog not in merged, error)
        incoming, = missing
        child_marker, marker_node = read_stable_move_leaf(guest, f"{destination}/{marker}", 256)
        child, expected = (parse_move_fixture_marker(text) for text in (child_marker, baseline["destination_marker"]))
        need(child[1] == expected[1] and child[2] == operation and child[3] == expected[2], error)
        merged.update({incoming: source_files[incoming], marker: marker_node["sha256"], catalog: child[5]})
        payloads = {marker: (int(marker_node["node"][2]), marker_node["sha256"]), catalog: (int(child[4]), child[5]),
                    incoming: (int(baseline["nodes"][f"{source}/{incoming}"]["node"][2]), source_files[incoming])}

    nodes, marker_texts = {}, {}
    for root, files, additions in ((source, source_files, set()), (destination, merged, extras)):
        directories[root] = observe_directory(root, namespaces | additions)
        for namespace in sorted(namespaces):
            entries = {leaf.split("/")[1] for leaf in files if leaf.startswith(namespace + "/")}
            directories[f"{root}/{namespace}"] = observe_directory(f"{root}/{namespace}", entries)
        for leaf, digest in sorted(files.items()):
            path = f"{root}/{leaf}"
            is_marker = leaf.startswith("generations/")
            text, fingerprint = read_stable_move_leaf(guest, path, 256 if is_marker else 2 * 1024 * 1024, text=is_marker)
            need(fingerprint["sha256"] == digest and
                 (leaf not in payloads or root != destination or int(fingerprint["node"][2]) == payloads[leaf][0]), error)
            nodes[path] = fingerprint
            if is_marker:
                marker_texts[path] = text
    source_marker, destination_marker = marker_texts[f"{source}/{start_source}"], marker_texts[f"{destination}/{start_destination}"]
    first, predecessor = (parse_move_fixture_marker(text) for text in (source_marker, destination_marker))
    for root, name, record in ((source, start_source, first), (destination, start_destination, predecessor)):
        catalog_node = nodes.get(f"{root}/catalogs/{record[2]}.sqlite")
        need(name == f"generations/{record[2]}.complete" and record[3] == "-" and catalog_node and
             (int(catalog_node["node"][2]), catalog_node["sha256"]) == (int(record[4]), record[5]), error)
    need(directories[source] != directories[destination] and first[1] != predecessor[1], error)
    if baseline is not None:
        need(all(nodes.get(path) == proof for path, proof in baseline["nodes"].items()) and
             all(directories.get(path) == node for path, node in baseline["directories"].items()) and
             marker_texts[f"{destination}/{marker}"] == child_marker, error)
    need(all(observe_directory(path, listings[path]) == node for path, node in directories.items()), error)
    return dict(source_marker=source_marker, destination_marker=destination_marker, child_marker=child_marker,
                payloads=payloads, directories=directories, nodes=nodes)


def observe_selected_history(adb, folder, files, incoming, scope, operations, *, catalogs=None):
    """Authenticate the exact provider chain and private evidence, without granting access or writing on the guest."""
    root = f"/sdcard/Documents/{folder}"
    children = independent_fixture_children(folder)
    need(adb("shell", "ls", "-A", "-1", root).splitlines() == sorted(children), "The selected history parent changed")
    need(len(operations) in (1, 2) and len(set(operations)) == len(operations) and
         all(re.fullmatch(UUID_TEXT, value) for value in operations) and
         scope in {f"library-selected-death-{operations[0]}", f"library-selected-repeat-{operations[0]}"},
         "The selected history scope and generation IDs must be exact")
    left, right = (f"{root}/{name}" for name in children)
    baseline, = (leaf for leaf in files if leaf.startswith("generations/"))
    source, = (leaf for leaf in incoming if leaf.startswith("generations/"))
    def guest(*args):
        return adb("shell", *args)
    baseline_text = read_selected_history_record(guest, f"{left}/{baseline}", 256)
    source_text = read_selected_history_record(guest, f"{right}/{source}", 256)
    need(sha256(baseline_text.encode("ascii")).hexdigest() == files[baseline] and
         sha256(source_text.encode("ascii")).hexdigest() == incoming[source], "Selected history inputs diverged from their evidence")
    missing, payload, _ = synthetic_scan(alternate=True)
    inventory = files | {f"objects/{missing}": missing}
    stages, results, fingerprints = [], [], {}
    storage = f"files/{scope}/library-selected-merge-v1"
    journal = f"{storage}/merge-stages"

    def private(*args):
        return adb("shell", "run-as", APP, *args)

    def identity(command, path):
        value = command("stat", "-c", "%d:%i", path).strip()
        need(re.fullmatch(r"[0-9]+:[1-9][0-9]*", value), "The selected history node cannot be identified")
        return value

    need(set(private("ls", "-A", "-1", f"files/{scope}").splitlines()) ==
         {"library-selected-merge-v1", "library-selected-merge-v1.lock", "read-scratch"} and
         not private("ls", "-A", "-1", f"files/{scope}/read-scratch").strip() and
         private("ls", "-A", "-1", storage).splitlines() == ["merge-stages"] and
         set(private("ls", "-A", "-1", journal).splitlines()) == set(operations), "The selected history private scope changed")
    keys = None
    for index, operation in enumerate(operations):
        repeated = index > 0
        prior = baseline_text.splitlines()
        marker, catalog = f"generations/{operation}.complete", f"catalogs/{operation}.sqlite"
        text = read_selected_history_record(guest, f"{left}/{marker}", 256)
        elements = text.splitlines()
        need(len(prior) == len(elements) == 7 and elements[:5] == [prior[0], prior[1], operation, prior[2], prior[4]] and
             re.fullmatch(r"[1-9][0-9]{0,6}", elements[5]) and int(elements[5]) <= 2 * 1024 * 1024 and
             re.fullmatch(r"[a-f0-9]{64}", elements[6]), "The selected history marker is not the exact successor")
        extent, digest = int(elements[5]), elements[6]
        need(adb("shell", "stat", "-c", "%s", f"{left}/{catalog}").strip() == str(extent), "The selected catalog extent changed")
        stage_name = f"merge-staging-{operation}"
        need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage_name}").strip(), "The selected history provider stage is not empty")
        stages.append(stage_name)
        fingerprints[stage_name] = identity(guest, f"{left}/{stage_name}")
        if catalogs is not None:
            local = catalogs[index]
            adb("pull", f"{left}/{catalog}", local, timeout=20)
            need(local.stat().st_size == extent and sha(local) == digest, "The pulled selected history catalog changed")
            verify_selected_append_catalog(local, synthetic_scan()[0], missing, repeated=repeated)
        attempt = f"{journal}/{operation}"
        intent = read_selected_history_record(private, f"{attempt}/merge.intent", 1024)
        receipt = read_selected_history_record(private, f"{attempt}/selected-merge.complete", 1024)
        bound = verify_selected_append_records(intent, receipt, baseline_text, source_text, text)
        need(keys is None or keys == bound, "The selected history receipts refer to different roots")
        keys = bound
        need(private("sha256sum", f"{attempt}/catalog.sqlite").split() == [digest, f"{attempt}/catalog.sqlite"],
             "The selected history private catalog differs from the external catalog")
        marker_digest = sha256(text.encode("ascii")).hexdigest()
        payloads = {catalog: (extent, digest), marker: (len(text.encode("ascii")), marker_digest)}
        if not repeated:
            payloads[f"objects/{missing}"] = (len(payload), missing)
        known = {"catalog.sqlite", "merge.intent", "selected-merge.complete"}
        names = set(private("ls", "-A", "-1", attempt).splitlines())
        need(known <= names, "The selected history lost private records")
        fingerprints[operation] = {
            "spends": verify_library_move_spends(adb, attempt, names - known, payloads),
            "nodes": {leaf: identity(private, f"{attempt}/{leaf}") for leaf in sorted(names)},
        }
        inventory.update({marker: marker_digest, catalog: digest})
        results.append(dict(generation=operation, predecessor=prior[2], catalogSha256=digest, catalogBytes=extent,
                            missingBytes=0 if repeated else len(payload), copiedObjectSha256=None if repeated else missing,
                            privateIntentSha256=sha256(intent.encode("ascii")).hexdigest(),
                            privateCompletionSha256=sha256(receipt.encode("ascii")).hexdigest()))
        baseline_text = text
    verify_unchanged_settings_destination(adb, right, incoming)
    verify_unchanged_settings_destination(adb, left, inventory, extra_names=stages)
    return results, fingerprints


def pinned_selected_death_predecessor(raw, guest, installed):
    anchor = settings_run_anchors(raw, SELECTED_REPEAT_PASSED)
    artifact = json.loads(anchor("artifacts.json"))
    claim = json.loads(anchor("claim.json"))
    grants = json.loads(anchor("independent-roots-grants.json"))
    readings = [json.loads(anchor(f"{label}-readback.json")) for label in ("selected-append", "selected-repeat")]
    operations = [row["generation"] for row in readings]
    need(raw.name == "picker-adapter-library-tree-23f912ee54cb" and artifact["guest"] == guest == claim["name"] and
         operations == [artifact["selectedRootAppend"], artifact["selectedRepeat"]] and readings[1]["predecessor"] == operations[0] and
         grants["state"] == "prior-inventory-restored" and
         json.loads(anchor("outcomes.json")) == {"passed": [SELECTED_REPEAT_CASE], "failed": [], "installedSha256": installed} and
         read_results(anchor("independent-roots-append-instrumentation.txt"), (SELECTED_REPEAT_CASE,)) == ([SELECTED_REPEAT_CASE], []),
         "The exact successful repeat predecessor was not verified")
    independent_fixture_children(grants["fixture"])
    missing, payload, _ = synthetic_scan(alternate=True)
    for index, (label, row) in enumerate(zip(("selected-append", "selected-repeat"), readings)):
        catalog = raw / f"{label}-catalog.sqlite"
        need(catalog.stat().st_size == row["catalogBytes"] and sha(catalog) == row["catalogSha256"] and
             row["missingBytes"] == (0 if index else len(payload)) and row["copiedObjectSha256"] == (None if index else missing),
             "A retained repeat catalog or original-copy record changed")
        verify_selected_append_catalog(catalog, synthetic_scan()[0], missing, repeated=index == 1)
    legacy = json.loads(anchor("legacy-selected-append-private.json"))
    grant_record = json.loads(anchor("repeat-prior-grants.json"))
    spends = pinned_selected_repeat_spends(anchor("commands.jsonl"), operations)
    expected = dict(legacy=legacy, grants=grant_record, spends=spends)
    return claim, (grants["fixture"], artifact["fixture"], artifact["incomingFixture"], readings, expected), artifact["previous"]


def verify_selected_death_handoff_trace(trace):
    instrumentation = [(index, record) for index, record in enumerate(trace) if "instrument" in record["argv"]]
    proof = [(index, record) for index, record in enumerate(trace)
             if any(arg.startswith("rows=$(ps -A -o PID,NAME 2>&1)") for arg in record["argv"])]
    need(len(instrumentation) == len(proof) == 1 and instrumentation[0][0] < proof[0][0] and
         SELECTED_DEATH_CASE in instrumentation[0][1]["argv"] and instrumentation[0][1].get("exit") == 0 and
         proof[0][1].get("exit") == 71 and not proof[0][1].get("stdout") and not proof[0][1].get("stderr") and
         not any("force-stop" in record["argv"] for record in trace),
         "The exact interrupted selected append did not stop at cold admission")
    return instrumentation[0][1]


def pinned_selected_death_handoff(raw, guest, pair):
    anchor = settings_run_anchors(raw, SELECTED_DEATH_COLD_REFUSED)
    artifacts = json.loads(anchor("artifacts.json"))
    claim = json.loads(anchor("claim.json"))
    attempt = json.loads(anchor("selected-death-attempt.json"))
    shutdown = json.loads(anchor("shutdown.json"))
    transcript = [json.loads(row) for row in anchor("commands.jsonl").splitlines()]
    writer = verify_selected_death_handoff_trace(transcript)
    operation, folder = attempt["operation"], attempt["fixture"]
    independent_fixture_children(folder)
    need(re.fullmatch(UUID_TEXT, operation) and raw.name == "picker-adapter-library-tree-0f3bb6abf393" and
         artifacts["selectedDeath"] is True and artifacts["selectedRootAppend"] == operation and
         artifacts["guest"] == claim["name"] == guest and attempt["state"] == "armed" and
         writer["argv"][-7:] == ["-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation, RUNNER] and
         shutdown["generation"] == claim["generation"] and shutdown["stage"] == "verified-before-release" and
         shutdown["ownedShutdownVerified"] is True and shutdown["usageReleased"] is False and
         all(node["running"] is False for node in shutdown["after"]) and
         pair == {package: sha(raw / f"{package}.apk") for package in (APP, TEST)},
         "The interrupted selected append does not bind the exact released guest, attempt and installed pair")
    spent = json.loads((raw.parent / f"settings-retry-spent-{SELECTED_REPEAT_PASSED}.json").read_bytes())
    need(spent == dict(operation=operation, destination=folder, kind="selected-delivery-death"),
         "The interrupted selected append admission is not the exact spent attempt")
    checkpoint = read_selected_delivery_death(anchor("selected-death-instrumentation.txt"), operation)
    return claim, (folder, operation, artifacts["fixture"], artifacts["incomingFixture"], checkpoint), artifacts["previous"]


def pinned_selected_repeat_spends(transcript, operations):
    journal = f"files/library-selected-repeat-{operations[0]}/library-selected-merge-v1/merge-stages"
    expected = {operation: {} for operation in operations}
    for line in transcript.splitlines():
        record = json.loads(line)
        args = record["argv"]
        if args[-5:-1] != ["shell", "run-as", APP, "cat"]:
            continue
        match = re.fullmatch(rf"{journal}/({UUID_TEXT})/([a-f0-9]{{64}})\.spent", args[-1])
        if match:
            operation, key = match.groups()
            need(operation in expected and key not in expected[operation] and record.get("exit") == 0 and not record.get("stderr") and
                 0 < len(record["stdout"]) <= 512, "The pinned selected repeat spend evidence is ambiguous")
            expected[operation][key] = sha256(record["stdout"].encode("ascii")).hexdigest()
    need([len(expected[op]) for op in operations] == [3, 2], "The pinned selected repeat spend evidence is incomplete")
    return expected


def require_selected_death_prior_evidence(expected, grants, legacy, observed):
    records, fingerprints = observed
    spends = {op: fingerprints.get(op, {}).get("spends") for op in expected["spends"]}
    need(len(records) == 2 and grants == expected["grants"] and legacy == expected["legacy"] and spends == expected["spends"],
         "The pinned selected repeat evidence changed before installation")


def pinned_selected_repeat_predecessor(raw, guest, installed):
    anchor = settings_run_anchors(raw, SELECTED_APPEND_PASSED)
    artifact = json.loads(anchor("artifacts.json"))
    grants = json.loads(anchor("independent-roots-grants.json"))
    readback = json.loads(anchor("selected-append-readback.json"))
    claim = json.loads(anchor("claim.json"))
    need(raw.name == "picker-adapter-library-tree-6a2d8a67bc65" and artifact["guest"] == guest == claim["name"]
         and artifact["selectedRootAppend"] == readback["generation"] and re.fullmatch(UUID_TEXT, readback["generation"])
         and grants["state"] == "prior-inventory-restored"
         and json.loads(anchor("outcomes.json")) == {"passed": [SELECTED_APPEND_CASE], "failed": [], "installedSha256": installed}
         and read_results(anchor("independent-roots-append-instrumentation.txt"), (SELECTED_APPEND_CASE,)) == ([SELECTED_APPEND_CASE], []),
         "The exact successful selected append predecessor was not verified")
    independent_fixture_children(grants["fixture"])
    catalog = raw / "selected-append-catalog.sqlite"
    need(catalog.stat().st_size == readback["catalogBytes"] and sha(catalog) == readback["catalogSha256"],
         "The successful selected append catalog anchor changed")
    verify_selected_append_catalog(catalog, synthetic_scan()[0], readback["copiedObjectSha256"])
    return claim, (grants["fixture"], artifact["fixture"], artifact["incomingFixture"], readback), artifact["previous"]


def observe_legacy_selected_append(adb, receipt):
    folder, files, incoming, readback = receipt
    root = f"/sdcard/Documents/{folder}"
    children = independent_fixture_children(folder)
    need(adb("shell", "ls", "-A", "-1", root).splitlines() == sorted(children),
         "The retained selected append parent inventory changed")
    left, right = (f"{root}/{name}" for name in children)
    operation = readback["generation"]
    marker = f"generations/{operation}.complete"
    catalog = f"catalogs/{operation}.sqlite"
    baseline, = (name for name in files if name.startswith("generations/"))
    source, = (name for name in incoming if name.startswith("generations/"))
    before_text = adb("shell", "cat", f"{left}/{baseline}")
    source_text = adb("shell", "cat", f"{right}/{source}")
    child_text = adb("shell", "cat", f"{left}/{marker}")
    child = child_text.splitlines()
    original = before_text.splitlines()
    need(len(original) == 7 and len(child) == 7 and original[2] == readback["predecessor"] and
         child[:5] == [original[0], original[1], operation, original[2], original[4]] and
         child[5:] == [str(readback["catalogBytes"]), readback["catalogSha256"]],
         "The retained selected append marker changed")
    missing = readback["copiedObjectSha256"]
    verify_unchanged_settings_destination(adb, left, files | {
        marker: sha256(child_text.encode("ascii")).hexdigest(), catalog: child[6], f"objects/{missing}": missing,
    }, backup_name="merge-staging")
    need(not adb("shell", "ls", "-A", "-1", f"{left}/merge-staging").strip(), "The retained selected write stage is not empty")
    verify_unchanged_settings_destination(adb, right, incoming)
    private = "files/library-selected-merge-v1"
    def private_list(path):
        return set(adb("shell", "run-as", APP, "ls", "-A", "-1", path).splitlines())
    need(private_list(private) == {"merge-stages"} and private_list(f"{private}/merge-stages") == {operation},
         "The retained private selected append namespace changed")
    stage = f"{private}/merge-stages/{operation}"
    names = private_list(stage)
    spend_names = names - {"catalog.sqlite", "merge.intent"}
    need({"catalog.sqlite", "merge.intent"} <= names, "The retained selected append private inventory changed")
    verify_library_move_spends(adb, stage, spend_names, {
        catalog: (readback["catalogBytes"], readback["catalogSha256"]),
        marker: (len(child_text.encode("ascii")), sha256(child_text.encode("ascii")).hexdigest()),
        f"objects/{missing}": (readback["missingBytes"], missing),
    })
    intent = adb("shell", "run-as", APP, "cat", f"{stage}/merge.intent")
    verify_selected_append_records(intent, None, before_text, source_text, child_text)
    observed = {}
    for name in sorted(names):
        path = f"{stage}/{name}"
        fields = adb("shell", "run-as", APP, "sha256sum", path).split()
        need(len(fields) == 2 and fields[1] == path and re.fullmatch(r"[a-f0-9]{64}", fields[0]),
             "The retained selected append private leaf could not be fingerprinted")
        observed[name] = fields[0]
    need(observed["catalog.sqlite"] == child[6] and observed["merge.intent"] == sha256(intent.encode("ascii")).hexdigest(),
         "The retained selected append private catalog or intent changed")
    return observed


def verify_selected_append_catalog(catalog, destination_digest, incoming_digest, *, repeated=False):
    with closing(sqlite3.connect(catalog.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("""
            SELECT d.title, n.filename, p.ordinal, b.byteSha256, p.currentRecipeRevision, r.recipeRevision, r.parentRevision
            FROM Document d JOIN Page p USING(documentId) JOIN LibraryScanName n USING(pageId)
            JOIN Source s USING(sourceId) JOIN SourceBlob b USING(sourceBlobId) JOIN RecipeRevision r ON p.pageId=r.pageId
            ORDER BY p.ordinal, r.recipeRevision LIMIT 7
        """).fetchall()
        incoming_current = 4 if repeated else 2
        expected = [
            ("Synthetic folder test", "Synthetic.png", 0, destination_digest, 2, 1, None),
            ("Synthetic folder test", "Synthetic.png", 0, destination_digest, 2, 2, 1),
            ("Synthetic folder test", "Additional synthetic.png", 1, incoming_digest, incoming_current, 1, None),
            ("Synthetic folder test", "Additional synthetic.png", 1, incoming_digest, incoming_current, 2, 1),
        ]
        if repeated:
            expected += [
                ("Synthetic folder test", "Additional synthetic.png", 1, incoming_digest, 4, 3, None),
                ("Synthetic folder test", "Additional synthetic.png", 1, incoming_digest, 4, 4, 3),
            ]
        need(rows == expected and db.execute("SELECT count(*) FROM Document").fetchone() == (1,)
             and db.execute("SELECT count(*) FROM Page").fetchone() == (2,),
              "The actual selected append catalog lost the album order, originals or full recipe history")


def verify_selected_recipe_catalog(catalog, predecessor, original_digest, *, issuing_revision=2):
    """Read-only oracle for the exact one-scan fixture and its single recipe edit; verify prior history and Undo independently."""
    error = "The selected recipe catalog changed more than the bound recipe edit"
    need(issuing_revision in (2, 3), "Only the first and second fixture edits are admissible")
    saved_revision = issuing_revision + 1
    paths = [candidate.resolve() for candidate in (predecessor, catalog)]
    need(all(0 < item.stat().st_size <= 2 * 1024 * 1024 and
             not any(Path(str(item) + suffix).exists() for suffix in ("-wal", "-shm", "-journal")) for item in paths), error)
    with (closing(sqlite3.connect(paths[0].as_uri() + "?mode=ro&immutable=1", uri=True)) as before,
          closing(sqlite3.connect(paths[1].as_uri() + "?mode=ro&immutable=1", uri=True)) as after):
        def rows(db, query):
            return db.execute(query).fetchmany(16)
        need(rows(after, "PRAGMA foreign_key_check") == [] and rows(after, "PRAGMA quick_check") == [("ok",)], error)
        documents = "SELECT documentId,CAST(title AS BLOB),documentRevision,lifecycle,createdAt,updatedAt,deletedAt FROM Document"
        old_docs, new_docs = rows(before, documents), rows(after, documents)
        need(len(old_docs) == len(new_docs) == 1, error)
        old, new = old_docs[0], new_docs[0]
        changed_at = new[5]
        need(isinstance(changed_at, int) and changed_at > 0 and
             new == (*old[:2], saved_revision, *old[3:5], changed_at, old[6]) and old[2] == issuing_revision, error)
        pages = "SELECT pageId,documentId,sourceId,currentRecipeRevision,state,ordinal,removedAt,createdAt FROM Page"
        old_pages, new_pages = rows(before, pages), rows(after, pages)
        need(len(old_pages) == len(new_pages) == 1 and old_pages[0][3] == issuing_revision and
             new_pages[0] == (*old_pages[0][:3], saved_revision, *old_pages[0][4:]), error)
        page, document, source = old_pages[0][:3]
        need(document == old[0], error)
        for table in ("LibraryScanName", "SourceBlob", "SourceCaptureDay"):
            need(rows(after, f"SELECT * FROM {table}") == rows(before, f"SELECT * FROM {table}"), error)
        need(rows(after, "SELECT byteSha256 FROM SourceBlob") == [(original_digest,)], error)
        sources = "SELECT sourceId,sourceBlobId,pixelSha256,width,height,exifOrientation,conversionFingerprint,profileSha256,state,createdAt,refCount FROM Source"
        old_sources = rows(before, sources)
        refs_before = 3 if issuing_revision == 2 else 5
        need(len(old_sources) == 1 and old_sources[0][0] == source and old_sources[0][-1] == refs_before and
             rows(after, sources) == [(*old_sources[0][:-1], refs_before + 2)], error)
        revisions = "SELECT pageId,recipeRevision,sourceId,recipeSchemaVersion,canonicalRecipe,recipeSha256,parentRevision,createdAt FROM RecipeRevision ORDER BY recipeRevision"
        past, current = rows(before, revisions), rows(after, revisions)
        need(len(past) == issuing_revision and len(current) == saved_revision and current[:-1] == past and
             [row[1] for row in past] == list(range(1, saved_revision)) and past[-1][:4] == (page, issuing_revision, source, 1), error)
        recipe = json.loads(past[-1][4])
        need(recipe["geometry"]["outputQuarterTurns"] == issuing_revision - 1, error)
        recipe["geometry"]["outputQuarterTurns"] = issuing_revision
        encoded = json.dumps(recipe, sort_keys=True, separators=(",", ":")).encode("ascii")
        fingerprint = sha256(b"pristinepage-recipe-json-v1\0" + len(encoded).to_bytes(4, "big") + encoded).hexdigest()
        need(current[-1] == (page, saved_revision, source, 1, encoded, fingerprint, issuing_revision, changed_at), error)
        undo = "SELECT undoId,documentId,action,appliedDocumentRevision,state,expiresAt,beforeState,afterState FROM UndoEntry ORDER BY appliedDocumentRevision"
        earlier, revised = rows(before, undo), rows(after, undo)
        need(len(earlier) == issuing_revision - 2 and len(revised) == issuing_revision - 1 and revised[:-1] == earlier and
             revised[-1][1:6] == (document, "RECIPE_EDIT", saved_revision, "AVAILABLE", changed_at + 86_400_000), error)
        for index, revision in enumerate((issuing_revision, saved_revision), 6):
            binding = {"version": 1, "pages": [{"pageId": page, "sourceId": source, "recipeRevision": revision}]}
            need(json.loads(revised[-1][index]) == binding, error)
        references = "SELECT ownerType,ownerId,sourceId FROM SourceReference"
        expected_refs = set(rows(before, references)) | {("RECIPE_HISTORY", f"recipe-v1/{page}/{saved_revision}", source), ("UNDO", revised[-1][0], source)}
        found_refs = rows(after, references)
        need(len(found_refs) == len(expected_refs) and set(found_refs) == expected_refs, error)
        for table in ("OcrResult", "OcrPageWork", "Job"):
            need(not rows(after, f"SELECT 1 FROM {table} LIMIT 1"), error)
        return fingerprint


def verify_settings_apply_destination(run, adb, destination, fixture, inventory, default_id, *, issuing=4, expected_operation=None):
    """Independently reopen the actual closed successor; the instrumentation only qualifies the foreground acknowledgment."""
    baseline, = (leaf for leaf in inventory if leaf.startswith("generations/"))
    initial_text = (fixture / baseline).read_text(encoding="ascii")
    initial = initial_text.splitlines()
    published = set(adb("shell", "ls", "-A", "-1", f"{destination}/generations").splitlines())
    children = published - {baseline.split("/", 1)[1]}
    need(len(published) == 2 and len(children) == 1, "Apply must publish exactly one new generation")
    marker_name, = children
    match = re.fullmatch(rf"({UUID_TEXT})\.complete", marker_name)
    need(match, "Apply published an invalid generation name")
    operation = match[1]
    need(expected_operation is None or operation == expected_operation, "The closed catalog is not the known setup publication")
    marker_leaf, catalog_leaf = f"generations/{marker_name}", f"catalogs/{operation}.sqlite"
    marker = read_selected_history_record(lambda *args: adb("shell", *args), f"{destination}/{marker_leaf}", 256)
    fields = marker.splitlines()
    need(len(initial) == len(fields) == 7 and fields[:5] == [initial[0], initial[1], operation, initial[2], initial[4]] and
         re.fullmatch(r"[1-9][0-9]{0,6}", fields[5]) and int(fields[5]) <= 2 * 1024 * 1024 and
         re.fullmatch(r"[a-f0-9]{64}", fields[6]), "Apply did not publish the exact direct successor")
    stage = f"merge-staging-{operation}"
    verify_unchanged_settings_destination(adb, destination, inventory | {
        marker_leaf: sha256(marker.encode("ascii")).hexdigest(), catalog_leaf: fields[6]}, backup_name=stage)
    need(not adb("shell", "ls", "-A", "-1", f"{destination}/{stage}").strip() and
         adb("shell", "stat", "-c", "%s", f"{destination}/{catalog_leaf}").strip() == fields[5],
         "The foreground edit left incomplete staging")
    catalog = run.path("settings-apply-catalog.sqlite")
    adb("pull", f"{destination}/{catalog_leaf}", catalog, timeout=20)
    need(catalog.stat().st_size == int(fields[5]) and sha(catalog) == fields[6], "The readback catalog differs from the marker")
    original, _, _ = synthetic_scan()
    recipe = verify_selected_recipe_catalog(catalog, fixture / f"catalogs/{initial[2]}.sqlite", original)
    def private(*args):
        return adb("shell", "run-as", APP, *args)
    root = "files/library-settings"
    selected = read_selected_history_record(private, f"files/library-settings-apply-pointer-{destination.rsplit('/', 1)[1]}", 320)
    attempt = f"files/catalog-recipe-attempts-v1/{operation}"
    receipt = read_bound_recipe_evidence(adb, "files", attempt, destination, initial_text, marker, fields[6],
                                         advanced=True, issuing=issuing, captured_pointer=selected)
    spend = read_selected_history_record(private, f"files/catalog-revision-spends/{operation}.spent", 1024)
    need(spend == "pristinepage-catalog-revision-spent-v1\n" + initial_text + marker, "Apply lost the catalog revision spend")
    extras = {"catalog.sqlite", "recipe-edit.intent", "recipe-edit.complete", "recipe-edit.catalog-owner"}
    leaves = set(private("ls", "-A", "-1", attempt).splitlines())
    moves = verify_library_move_spends(adb, attempt, leaves - extras, {
        catalog_leaf: (int(fields[5]), fields[6]), marker_leaf: (len(marker.encode("ascii")), sha256(marker.encode("ascii")).hexdigest())})
    pointer = read_selected_history_record(private, f"{root}/active-library", 320)
    origin = read_selected_history_record(private, f"{root}/default-origin", 320)
    need(require_returned_settings_pointer(pointer, origin, issuing + 2) == default_id, "The journey did not return to the same Default library")
    run.save(run.path("settings-apply-readback.json"), dict(generation=operation, predecessor=initial[2],
              catalogSha256=fields[6], recipeSha256=recipe, originalInventoryUnchanged=True, selectedActivation=issuing + 1,
             receiptSha256=receipt, revisionSpendSha256=sha256(spend.encode("ascii")).hexdigest(), moveSpends=moves,
              returnedActivation=issuing + 2), durable=True)


def require_selected_recipe_predecessor(installed, expected_pair, ordinary, expected_ordinary, grants, expected_grants):
    need(installed == expected_pair and ordinary == expected_ordinary and grants == expected_grants,
         "The selected edit predecessor APKs, private state or persisted grants changed")


def verify_selected_recipe_boot_only_trace(trace, index):
    """Whitelist the failed launch and read-only transport probes; no Android command can qualify for a retry."""
    suffix = ("--index", str(index))
    permitted_hosts = {
        ("pwsh", ("-NoProfile", "-Command", "(Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory")),
        ("adb.exe", ("version",)),
        ("ldconsole.exe", ("list2",)),
        ("ldconsole.exe", ("isrunning", *suffix)),
    }
    phase, probes = "before", 0
    error = "The selected edit is not a boot-only refusal"
    for row in trace:
        exe, *tail = row["argv"]
        call = Path(exe).name.lower(), tuple(tail)
        need(row.get("exit") == 0, error)
        if call in permitted_hosts:
            continue
        if call == ("ldconsole.exe", ("launch", *suffix)):
            need(phase == "before", error)
            phase = "launched"
        elif call == ("ldconsole.exe", ("adb", *suffix, "--command", "get-serialno")):
            reply = (row.get("stdout", "") + "\n" + row.get("stderr", "")).strip()
            need(phase == "launched" and re.fullmatch(r"error: device (?:offline|'emulator-[0-9]+' not found)", reply), error)
            probes += 1
        else:
            need(call == ("ldconsole.exe", ("quit", *suffix)) and phase == "launched" and probes > 0, error)
            phase = "stopped"
    need(phase == "stopped", error)


def selected_recipe_boot_retry_owner(root, original, previous, candidate):
    raw = root / "picker-adapter-library-tree-00860c6898ca"
    anchor = settings_run_anchors(raw, SELECTED_RECIPE_BOOT_REFUSAL)
    artifacts = json.loads(anchor("artifacts.json"))
    shutdown = json.loads(anchor("shutdown.json"))
    manifest = json.loads((raw / f"{raw.name}-final-manifest.json").read_bytes())
    snapshot = manifest["recordSnapshot"]
    stable = ("name", "installation", "index", "created", "worktree", "purpose", "api", "created_by_agent")
    history = snapshot.get("ownership_history", [])
    need(all(snapshot.get(key) == original[key] for key in stable) and history and
         history[-1]["generation"] == original["generation"] and history[-1]["shutdown_processes"] == original["runtime_processes"] and
         artifacts["guest"] == original["name"] and artifacts["selectedRecipe"] is True and artifacts["previous"] == previous and
         {package: row["sha256"] for package, row in artifacts["proof"].items()} == candidate and
         snapshot["serial"] is None and manifest["generation"] == shutdown["generation"] == snapshot["generation"] and
         shutdown["stage"] == "verified-before-release" and shutdown["ownedShutdownVerified"] is True and
         shutdown["storageDeleted"] is False and
         snapshot["runtime_processes"] == shutdown["originalProcesses"] == [[node["pid"], node["start"]] for node in shutdown["after"]] and
         len(shutdown["after"]) == 2 and all(node["running"] is False for node in shutdown["after"]),
         "The exact prior selected edit boot-only evidence changed")
    verify_selected_recipe_boot_only_trace([json.loads(line) for line in anchor("commands.jsonl").splitlines()], original["index"])
    return snapshot


def verify_fresh_recipe_scope(before, after, scope, *, expect_created=True):
    expected = before | {scope}
    need(scope not in before and "library-settings" not in before and
         (after == expected or (not expect_created and after == before)),
         "The fresh selected edit changed private library state outside its exact attempt")


def recipe_private_scopes(adb):
    text = adb("shell", f"run-as {APP} sh -c 'if [ -d files ]; then ls -A -1 files; fi'")
    return {leaf for leaf in text.splitlines() if leaf.startswith("library-")}


def verify_bound_recipe_receipt(intent, completion, old_marker, new_marker, pointer, grant, *, advanced=False, issuing=2):
    error = "The bound recipe receipt does not match its active binding and exact catalogs"
    def checked(fields, text):
        body = "\n".join(fields[:-1]) + "\n"
        return text == body + sha256(body.encode("ascii")).hexdigest() + "\n"
    old, new = old_marker.splitlines(), new_marker.splitlines()
    active_marker, marker_text = (new, new_marker) if advanced else (old, old_marker)
    active, access, observed = (value.splitlines() for value in (pointer, grant, intent))
    need(len(old) == len(new) == 7 and len(active) == 7 and len(access) == 5 and len(observed) == 19 and
         active[:3] == ["pristinepage-active-library-v2", old[1], str(issuing + int(advanced))] and active[4] == active_marker[2] and
         re.fullmatch(UUID_TEXT, active[3]) and access[:3] == ["pristinepage-library-grant-v1", active[3], "3"] and
         access[3].startswith("content://com.android.externalstorage.documents/tree/") and
         checked(active, pointer) and checked(access, grant) and active[5] == sha256((grant + marker_text).encode("ascii")).hexdigest() and
         observed[:4] == ["pristinepage-recipe-edit-intent-v1", str(issuing), active[3], sha256((grant + old_marker).encode("ascii")).hexdigest()] and
         re.fullmatch(r"[a-f0-9]{64}", observed[4]) and intent == "\n".join(observed[:5]) + "\n" + old_marker + new_marker and
         completion == f"pristinepage-recipe-edit-complete-v1\n{sha256(intent.encode('ascii')).hexdigest()}\n", error)
    return active[3], sha256(completion.encode("ascii")).hexdigest()


def require_bound_recipe_grant_destination(uri, destination):
    prefix = "content://com.android.externalstorage.documents/tree/"
    base = "/sdcard/Documents/"
    path = destination.removeprefix(base)
    expected = {prefix + quote(document_id, safe="") for document_id in (f"home:{path}", f"primary:Documents/{path}")}
    need(destination.startswith(base) and uri in expected, "The receipt did not bind the exact Files-selected synthetic folder")


def require_bound_recovery_writer(trace, serial, folder, operation):
    launches = [call for call in trace if "instrument" in call["argv"]]
    expected = ["-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class", BOUND_RECIPE_CASE,
                "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation, RUNNER]
    need(len(launches) == 1 and launches[0].get("exit") == 0 and launches[0]["argv"][1:] == expected,
         "The trace did not record the sole spent bound writer")


def read_bound_recipe_evidence(adb, private, attempt, left, predecessor, successor, catalog_digest, *, advanced=False, issuing=2, captured_pointer=None):
    def app_files(*args):
        return adb("shell", "run-as", APP, *args)
    settings = f"{private}/library-settings"
    pointer = captured_pointer if captured_pointer is not None else read_selected_history_record(app_files, f"{settings}/active-library", 320)
    fields = pointer.splitlines()
    need(len(fields) == 7 and re.fullmatch(UUID_TEXT, fields[3]), "The bound recipe receipt has no exact grant identifier")
    grant_id = fields[3]
    grant = read_selected_history_record(app_files, f"{settings}/folder-grants/{grant_id}", 4352)
    intent = read_selected_history_record(app_files, f"{attempt}/recipe-edit.intent", 1024)
    completion = read_selected_history_record(app_files, f"{attempt}/recipe-edit.complete", 256)
    _, receipt_digest = verify_bound_recipe_receipt(intent, completion, predecessor, successor, pointer, grant, advanced=advanced, issuing=issuing)
    require_bound_recipe_grant_destination(grant.splitlines()[3], left)
    previous_id = predecessor.splitlines()[2]
    catalog = f"{attempt}/catalog.sqlite"
    node = app_files("stat", "-c", "%d:%i", catalog).strip()
    if advanced:
        next_id = successor.splitlines()[2]
        need(read_selected_history_record(app_files, f"{settings}/folder-verifications/{grant_id}-{next_id}", 256) == successor,
             "The advanced pointer has no exact successor verification")
    need(read_selected_history_record(app_files, f"{settings}/folder-verifications/{grant_id}-{previous_id}", 256) == predecessor and
         re.fullmatch("[0-9]+:[1-9][0-9]*", node) and
         node == app_files("stat", "-c", "%d:%i", f"{attempt}/recipe-edit.catalog-owner").strip() and
         app_files("sha256sum", catalog).split() == [catalog_digest, catalog],
         "The bound recipe receipt lost the original binding or staged catalog owner")
    return receipt_digest


def preserve_detached_recipe(adb, files, attempt, readback):
    folder, operation = attempt["folder"], attempt["operation"]
    children = independent_fixture_children(folder)
    parent = f"/sdcard/Documents/{folder}"
    need(operation == readback["generation"] and re.fullmatch(UUID_TEXT, operation), "The detached edit predecessor changed")
    need(adb("shell", "ls", "-A", "-1", parent).splitlines() == sorted(children), "The detached edit parent changed")
    left, right = (f"{parent}/{name}" for name in children)
    verify_unchanged_settings_destination(adb, right, files)
    marker, catalog, stage = f"generations/{operation}.complete", f"catalogs/{operation}.sqlite", f"merge-staging-{operation}"
    text = read_selected_history_record(lambda *args: adb("shell", *args), f"{left}/{marker}", 256)
    need(text.splitlines()[2:4] == [operation, readback["predecessor"]] and
         text.splitlines()[-2:] == [str(readback["catalogBytes"]), readback["catalogSha256"]], "The detached edit marker changed")
    marker_hash = sha256(text.encode("ascii")).hexdigest()
    verify_unchanged_settings_destination(adb, left, files | {marker: marker_hash, catalog: readback["catalogSha256"]}, backup_name=stage)
    nodes = attempt["before"]
    need(set(nodes) == set(files) | {"objects", "catalogs", "generations"}, "The earlier detached fixture identity inventory changed")
    for leaf, expected in nodes.items():
        actual = adb("shell", "stat", "-c", "%d:%i:%s", f"{left}/{leaf}").strip()
        need((actual if "/" in leaf else actual.rsplit(":", 1)[0]) == expected, "The earlier detached fixture node was replaced")
    need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage}").strip(), "The detached edit stage changed")
    scope = f"files/library-selected-editor-{operation}"
    private = f"{scope}/catalog-recipe-attempts-v1/{operation}"
    def app_files(*args):
        return adb("shell", "run-as", APP, *args)
    spend = read_selected_history_record(app_files, f"{scope}/catalog-revision-spends/{operation}.spent", 1024)
    catalog_copy = f"{private}/catalog.sqlite"
    names = set(app_files("ls", "-A", "-1", private).splitlines())
    need(app_files("sha256sum", catalog_copy).split() == [readback["catalogSha256"], catalog_copy] and
         sha256(spend.encode("ascii")).hexdigest() == readback["revisionSpendSha256"] and
         verify_library_move_spends(adb, private, names - {"catalog.sqlite"},
             {catalog: (readback["catalogBytes"], readback["catalogSha256"]), marker: (len(text.encode("ascii")), marker_hash)}) ==
         readback["moveSpends"], "The detached edit private evidence changed")


def exercise_selected_recipe_edit(run, adb, ns, raw, fixture, files, hashes, *, fresh=False, bound=False, advanced=False,
                                  recovery_authority=None):
    """One picker and one new operation; preserve an ambiguous result rather than rerunning it."""
    recover = recovery_authority is not None
    need(not recover or (bound and not fresh and not advanced and re.fullmatch(r"[0-9a-f]{64}", recovery_authority)
                         and not (raw.parent / f"settings-retry-spent-{recovery_authority}.json").exists()),
         "Pointer recovery requires a new isolated bound edit and an unspent admission")
    folder = "PristinePage-tree-" + uuid.uuid4().hex[:12]
    operation = str(uuid.uuid4())
    parent = f"/sdcard/Documents/{folder}"
    children = independent_fixture_children(folder)
    left, right = (f"{parent}/{name}" for name in children)
    private = f"files/library-selected-editor-{operation}"
    scope = private.rsplit("/", 1)[1]
    initial_private = recipe_private_scopes(adb)
    def identify(path):
        value = adb("shell", "stat", "-c", "%d:%i:%s", path).strip()
        need(re.fullmatch(r"[0-9]+:[1-9][0-9]*:[0-9]+", value), "The selected edit fixture node identity is unavailable")
        return value
    def admit():
        recheck_target(run, ns)
        require_cold_backup_app(adb)
        need({package: run.installed_hash(package) for package in hashes} == hashes and
             scope not in recipe_private_scopes(adb),
             "The selected edit does not have an exact installed pair and fresh private scope")
    if fresh:
        admit()
        need(not initial_private and not read_app_persisted_grants(adb), "Fresh selected edit needs no prior library or grants")
        adb("shell", "mkdir", "-p", "/sdcard/Documents")
    stage_independent_fixture_pair(adb, parent, folder, ((fixture, files), (fixture, files)), admit)
    before = {leaf: identify(f"{left}/{leaf}") for leaf in (*files, "catalogs", "generations", "objects")}
    # For directories compare identity, not extent: new catalog and marker legitimately change directory sizes.
    for directory in ("catalogs", "generations", "objects"):
        before[directory] = before[directory].rsplit(":", 1)[0]
    source_catalog, = (leaf for leaf in files if leaf.startswith("catalogs/"))
    source_marker, = (leaf for leaf in files if leaf.startswith("generations/"))
    initial = read_selected_history_record(lambda *args: adb("shell", *args), f"{left}/{source_marker}", 256)
    run.save(run.path("selected-recipe-attempt.json"), {"folder": folder, "operation": operation, "before": before}, durable=True)
    try:
        admit()
        if recover:
            authority = recovery_authority
        elif advanced:
            authority = (sha256(f"selected-recipe-advance-fresh-v1:{ns['NAME']}".encode("ascii")).hexdigest()
                         if fresh else BOUND_RECIPE_READBACK)
        else:
            authority = (DETACHED_RECIPE_PASSED if bound else sha256(f"selected-recipe-fresh-v1:{ns['NAME']}".encode("ascii")).hexdigest()
                         if fresh else SELECTED_RECIPE_BASELINE)
        spend_settings_retry(raw.parent, authority, dict(operation=operation, destination=folder, kind="selected-recipe-edit"))
        case = ADVANCED_RECIPE_CASE if advanced else BOUND_RECIPE_CASE if bound else SELECTED_RECIPE_CASE
        recovery_args = ("-e", "libraryRecoverSelectedRecipePointer", "true") if recover else ()
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", case,
                     "-e", "libraryFixtureFolder", folder, "-e", "librarySelectedAppendOperation", operation,
                     *recovery_args, RUNNER, timeout=190)
        run.path("selected-recipe-instrumentation.txt").write_text(output, encoding="utf-8")
        passed, failed = read_results(output, (case,))
        if not failed:
            if fresh:
                verify_fresh_recipe_scope(initial_private, recipe_private_scopes(adb), scope)
            marker_leaf, catalog_leaf = f"generations/{operation}.complete", f"catalogs/{operation}.sqlite"
            marker = read_selected_history_record(lambda *args: adb("shell", *args), f"{left}/{marker_leaf}", 256)
            prior, fields = initial.splitlines(), marker.splitlines()
            need(len(prior) == len(fields) == 7 and fields[:5] == [prior[0], prior[1], operation, prior[2], prior[4]] and
                 re.fullmatch(r"[1-9][0-9]{0,6}", fields[5]) and int(fields[5]) <= 2 * 1024 * 1024 and
                 re.fullmatch(r"[a-f0-9]{64}", fields[6]), "The selected edit marker is not the exact successor")
            marker_hash = sha256(marker.encode("ascii")).hexdigest()
            stage = f"merge-staging-{operation}"
            verify_unchanged_settings_destination(adb, left, files | {marker_leaf: marker_hash, catalog_leaf: fields[6]}, backup_name=stage)
            need(not adb("shell", "ls", "-A", "-1", f"{left}/{stage}").strip() and
                 identify(f"{left}/{catalog_leaf}").rsplit(":", 1)[1] == fields[5], "The selected edit has incomplete provider staging")
            catalog = raw / "selected-recipe-catalog.sqlite"
            adb("pull", f"{left}/{catalog_leaf}", catalog, timeout=20)
            need(catalog.stat().st_size == int(fields[5]) and sha(catalog) == fields[6], "The selected edited catalog changed")
            recipe = verify_selected_recipe_catalog(catalog, fixture / source_catalog, synthetic_scan()[0])
            def app_files(*args):
                return adb("shell", "run-as", APP, *args)
            spend = read_selected_history_record(app_files, f"{private}/catalog-revision-spends/{operation}.spent", 1024)
            need(spend == "pristinepage-catalog-revision-spent-v1\n" + initial + marker, "The edit spend does not bind both exact catalogs")
            attempt = f"{private}/catalog-recipe-attempts-v1/{operation}"
            leaves = set(app_files("ls", "-A", "-1", attempt).splitlines())
            staged_catalog = f"{attempt}/catalog.sqlite"
            need(app_files("sha256sum", staged_catalog).split() == [fields[6], staged_catalog], "The private closed catalog differs")
            extras = {"catalog.sqlite"}
            receipt_digest = None
            if bound or advanced:
                receipt_digest = read_bound_recipe_evidence(adb, private, attempt, left, initial, marker, fields[6], advanced=advanced or recover)
                extras.update(("recipe-edit.intent", "recipe-edit.complete", "recipe-edit.catalog-owner"))
            move_spends = verify_library_move_spends(adb, attempt, leaves - extras,
                {catalog_leaf: (int(fields[5]), fields[6]), marker_leaf: (len(marker.encode("ascii")), marker_hash)})
            run.save(run.path("selected-recipe-readback.json"), {"generation": operation, "predecessor": prior[2],
                "catalogSha256": fields[6], "catalogBytes": int(fields[5]), "recipeSha256": recipe, "originalCopies": 0,
                "revisionSpendSha256": sha256(spend.encode("ascii")).hexdigest(), "moveSpends": move_spends,
                "boundReceiptSha256": receipt_digest}, durable=True)
        return {"passed": passed, "failed": failed, "installedSha256": hashes}
    finally:
        recheck_target(run, ns)
        if fresh:
            verify_fresh_recipe_scope(initial_private, recipe_private_scopes(adb), scope, expect_created=False)
        verify_unchanged_settings_destination(adb, right, files)
        need(adb("shell", "ls", "-A", "-1", parent).splitlines() == sorted(children),
             "The single-root edit affected the synthetic parent")
        for leaf, old in before.items():
            current = identify(f"{left}/{leaf}")
            need((current if "/" in leaf else current.rsplit(":", 1)[0]) == old, "A selected edit replaced a retained node")
        for leaf, digest in files.items():
            need(adb("shell", "sha256sum", f"{left}/{leaf}").split() == [digest, f"{left}/{leaf}"], "A selected edit changed retained bytes")


def exercise_independent_roots(run, adb, ns, guest_root, folder, files, hashes, prior_folder, retained_record=None, *, derived=False):
    children = independent_fixture_children(folder)
    def verify_fixtures():
        recheck_target(run, ns)
        need(adb("shell", "ls", "-A", "-1", guest_root).splitlines() == sorted(children),
             "The independent roots anchor gained unexpected entries")
        for name in children:
            verify_unchanged_settings_destination(adb, f"{guest_root}/{name}", files)

    verify_fixtures()
    require_cold_backup_app(adb)
    passed, failed = [], []
    status_path = run.path("independent-roots-grants.json")
    run.save(status_path, {"fixture": folder, "state": "cleanup-unconfirmed"}, durable=True)
    try:
        schedule = ((INDEPENDENT_DERIVED_CASE, "derived"),) if derived else (
            (INDEPENDENT_GRANT_CASE, "grant"), (INDEPENDENT_COLD_CASE, "cold"))
        for case, phase in schedule if retained_record is None else schedule[1:]:
            recheck_target(run, ns)
            if phase == "cold":
                # A different matching process is not authority to stop it.
                record = f"files/independent-ancestry-grants-{folder}"
                size = adb("shell", "run-as", APP, "stat", "-c", "%s", record).strip()
                need(size.isdecimal() and 0 < int(size) <= 1024, "The exact read grant handoff is not readable")
                text = adb("shell", "run-as", APP, "cat", record)
                pid = read_independent_grant_record(text, folder)
                need(len(text) == int(size) and (retained_record is None or text == retained_record),
                     "The retained independent Files grant record has changed")
                active = adb("shell", "pidof", APP, TEST, allowed=(0, 1)).split()
                if active:
                    need(retained_record is None and active == [pid] and adb("shell", "pidof", APP, allowed=(0, 1)).split() == active,
                         "A different process blocks the cold read; read-grant cleanup is unconfirmed")
                    adb("shell", "am", "force-stop", APP)
                require_cold_backup_app(adb)
            prior = ("-e", "libraryPriorIndependentFolder", prior_folder) if prior_folder and phase in ("grant", "derived") else ()
            output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", case,
                         "-e", "libraryFixtureFolder", folder, *prior, RUNNER, timeout=155)
            run.path(f"independent-roots-{phase}-instrumentation.txt").write_text(output, encoding="utf-8")
            successes, failures = read_results(output, (case,))
            passed.extend(successes)
            failed.extend(failures)
            if failures:
                break
            if phase in ("cold", "derived"):
                run.save(status_path, {"fixture": folder, "state": "prior-inventory-restored"}, durable=True)
    finally:
        verify_fixtures()
    return {"passed": passed, "failed": failed, "installedSha256": hashes}


def verify_settings_ocr(db, expected):
    rows = db.execute("""
        SELECT r.pageId,r.recipeRevision,r.sourcePixelSha256,r.engineId,r.engineVersion,r.layout,
               w.resultJobId,j.canonicalInputSha256,w.projectionVersion,j.state,
               CASE WHEN length(CAST(coalesce(r.verbatimText,r.indexedText) AS BLOB))<=4096
                    THEN CAST(coalesce(r.verbatimText,r.indexedText) AS BLOB) END
          FROM OcrResult r LEFT JOIN OcrPageWork w ON w.pageId=r.pageId
          LEFT JOIN Job j ON j.jobId=w.resultJobId LIMIT 2
    """).fetchall()
    need(len(rows) == 1 and rows[0][:9] == expected[:9] and rows[0][9] == "SUCCEEDED" and
         isinstance(rows[0][10], bytes) and sha256(rows[0][10]).hexdigest() == expected[9],
         "Settings backup lost the exact OCR text or producer binding")


def settings_completed_destination(raw, digest, guest, previous):
    anchor = settings_run_anchors(raw, digest)
    artifacts = json.loads(anchor("artifacts.json"))
    need(artifacts["guest"] == guest and {package: artifacts["proof"][package]["sha256"] for package in previous} == previous and
         json.loads(anchor("outcomes.json")) == {"passed": [SETTINGS_BACKUP_CASE], "failed": [], "installedSha256": previous},
         "No exact completed Settings backup on the admitted synthetic guest")
    need(read_results(anchor("instrumentation.txt"), (SETTINGS_BACKUP_CASE,)) == ([SETTINGS_BACKUP_CASE], []),
         "Instrumentation did not pass the exact Settings publication")
    claim = json.loads(anchor("claim.json"))
    proof = json.loads((raw / f"{raw.name}-final-manifest.json").read_bytes())
    need(claim["name"] == guest and claim["generation"] == proof["generation"] and claim["state"] == "running" and
         claim["created_by_agent"] is True and claim["purpose"] == "pristinepage-library-app-tree" and claim["api"] == 28 and
         len(claim["runtime_processes"]) == 2, "The original Settings execution has no exact synthetic guest claim")
    calls = [json.loads(line) for line in anchor("commands.jsonl").splitlines()]
    marker_path = rf"(/sdcard/Documents/PristinePage-tree-[a-f0-9]{{12}}/PristinePage-backup-({UUID_TEXT}))/generations/\2\.complete"
    markers = [(match, call["stdout"]) for call in calls if call["argv"][-3:-1] == ["shell", "cat"] and call.get("exit") == 0
               if (match := re.fullmatch(marker_path, call["argv"][-1]))]
    witnesses = [call["stdout"] for call in calls if
                 call["argv"][-5:] == ["shell", "run-as", APP, "cat", SETTINGS_WITNESS_FILE] and call.get("exit") == 0]
    need(len(markers) == len(witnesses) == 1, "Exactly one anchored backup marker and private witness are required")
    (match, marker_text), witness = markers[0], witnesses[0]
    backup, generation = match.groups()
    marker = marker_text.splitlines()
    need(len(marker) == 7 and marker[0] == "pristinepage-library-v1" and re.fullmatch(UUID_TEXT, marker[1]) and
         marker[2:4] == [generation, "-"] and re.fullmatch(r"[1-9][0-9]{0,5}", marker[4]) and
         re.fullmatch(r"[1-9][0-9]{0,6}", marker[5]) and 0 < int(marker[5]) <= 2 * 1024 * 1024 and
         re.fullmatch(r"[a-f0-9]{64}", marker[6]), "The retained backup marker is invalid")
    need(len(witness.splitlines()) == 15 and witness.splitlines()[6:9] == [marker[1], generation, backup.rsplit("/", 1)[1]],
         "The anchored private witness does not identify the exact closed backup")
    catalog = raw / "settings-closed-catalog.sqlite"
    need(catalog.stat().st_size == int(marker[5]) and sha(catalog) == marker[6],
         "The retained catalog does not match the anchored closed-folder readback")
    return (backup, generation, marker_text, artifacts["fixture"], witness), claim


def verify_completed_destination(adb, backup, generation, marker_text, fixture, witness):
    parent, folder = backup.rsplit("/", 1)
    verify_unchanged_settings_destination(adb, parent, fixture, backup_name=folder)
    verify_closed_backup(adb, backup, generation, marker_text)
    need(adb("shell", "run-as", APP, "cat", SETTINGS_WITNESS_FILE) == witness, "The private publication witness changed")


def verify_closed_backup(adb, backup, generation, marker_text):
    need(set(adb("shell", "ls", "-A", "-1", backup).splitlines()) ==
         {"catalogs", "generations", "objects", "staging"}, "Completed destination layout changed")
    need(not adb("shell", "ls", "-A", "-1", f"{backup}/staging").strip(), "Unexpected staging bytes in the completed backup")
    for namespace, leaf in (("catalogs", f"{generation}.sqlite"), ("generations", f"{generation}.complete"),
                            ("objects", BACKUP_ORIGINAL)):
        need(adb("shell", "ls", "-A", "-1", f"{backup}/{namespace}").splitlines() == [leaf],
             "Completed destination inventory changed")
    need(adb("shell", "cat", f"{backup}/generations/{generation}.complete") == marker_text, "Completed marker identity drifted")
    for relative, digest in ((f"catalogs/{generation}.sqlite", marker_text.splitlines()[6]),
                             (f"objects/{BACKUP_ORIGINAL}", BACKUP_ORIGINAL)):
        path = f"{backup}/{relative}"
        need(adb("shell", "sha256sum", path).split() == [digest, path], "Completed backup bytes changed")


def verify_completed_guest(original, current):
    stable = ("name", "installation", "index", "created", "worktree", "purpose")
    need(all(current.get(k) == original[k] for k in stable) and current.get("api") == 28 and
         current.get("created_by_agent") is True and
         any(entry["generation"] == original["generation"] and entry["shutdown_processes"] == original["runtime_processes"]
              for entry in current["ownership_history"]), "The current allocator claim is not the retained publication guest")


def protected_completed_backups(raw, guest):
    cold = settings_run_anchors(raw / "picker-adapter-library-tree-bb9159f6e027", SETTINGS_COLD_MANIFEST)
    ordinary_baseline = json.loads(cold("recovery-after.json"))
    need(json.loads(cold("recovery-before.json")) == ordinary_baseline, "The original cold backup baseline drifted")
    original = raw / "picker-adapter-library-tree-e3a9881e2bdd"
    anchor = settings_run_anchors(original, SETTINGS_COMPLETED_MANIFEST)
    pair = json.loads(anchor("outcomes.json"))["installedSha256"]
    completed, claim = settings_completed_destination(original, SETTINGS_COMPLETED_MANIFEST, guest, pair)
    death = settings_run_anchors(raw / "picker-adapter-library-tree-329ddeb38f65", BACKUP_DEATH_RECEIPT_ONLY)
    attempt = json.loads(death("backup-death-attempt.json"))
    target, fixture = backup_death_control_destination(death, BACKUP_DEATH_CASE)
    operation = attempt["operation"]
    _, (_, generation), _ = read_backup_delivery_death(death("backup-death-instrumentation.txt"), operation)
    recovered = settings_run_anchors(raw / "picker-adapter-library-tree-d0a368cd0ec6", BACKUP_DELIVERY_RECOVERY_PASSED)
    baseline = json.loads(recovered("death-after-reopen.json"))
    need(baseline == json.loads(recovered("death-before-reopen.json")) and baseline["operation"] == operation and
         attempt["destination"] == target.rsplit("/", 1)[1], "The earlier death recovery lost its exact baseline")
    return completed, claim, ordinary_baseline, (target, fixture, generation, operation, baseline)


def verify_interrupted_external(adb, fixture_root, fixture, generation, payloads):
    name = f"PristinePage-backup-{generation}"
    backup = f"{fixture_root}/{name}"
    verify_unchanged_settings_destination(adb, fixture_root, fixture, backup_name=name)
    namespaces = {"generations", "staging", "catalogs", "objects"}
    need(set(adb("shell", "ls", "-A", "-1", backup).splitlines()) == namespaces,
         "Interrupted backup namespaces changed")
    for namespace in sorted(namespaces):
        expected = sorted(key.split("/", 1)[1] for key in payloads if key.startswith(namespace + "/"))
        need(adb("shell", "ls", "-A", "-1", f"{backup}/{namespace}").splitlines() == expected,
             "Interrupted backup has an unexpected marker, stage or payload")
    for leaf, (size, digest) in payloads.items():
        path = f"{backup}/{leaf}"
        need(adb("shell", "stat", "-c", "%F:%s", path).strip() == f"regular file:{size}" and
             adb("shell", "sha256sum", path).split() == [digest, path], "Interrupted backup payload changed")


def interrupted_backup_preservation(raw, recovery, guest, pair):
    writer = settings_run_anchors(raw / "picker-adapter-library-tree-b0b27bd6debd", PRE_MARKER_WRITER_STOPPED)
    spent = json.loads((raw / f"settings-retry-spent-{CAPACITY_PASSED}.json").read_bytes())
    target, fixture, operation, (_, (library, generation), _, _) = verify_pre_marker_handoff(writer, spent, guest, pair)
    baseline = json.loads(recovery("death-after-reopen.json"))
    need(baseline["operation"] == operation and json.loads(recovery("death-before-reopen.json")) == baseline,
         "Interrupted-publication fingerprint baseline changed")

    def check(adb):
        isolated = f"files/library-export-source-{operation}"
        current = settings_private_baseline(adb, f"{isolated}/files", before_marker=True)
        need(current == baseline, "The predecessor's interrupted private backup changed")
        marker = verify_backup_death_intent(adb, isolated, operation, target.rsplit("/", 1)[1], None, current, before_marker=True).splitlines()
        need(len(marker) == 7 and marker[:5] == ["pristinepage-library-v1", library, generation, "-", "8"] and
             re.fullmatch(r"[1-9][0-9]{0,6}", marker[5]) and re.fullmatch(r"[a-f0-9]{64}", marker[6]),
             "The protected interruption lost its exact catalog binding")
        verify_interrupted_external(adb, target, fixture, generation,
                                    {f"catalogs/{generation}.sqlite": (int(marker[5]), marker[6]),
                                     f"objects/{BACKUP_ORIGINAL}": (81, BACKUP_ORIGINAL)})
    return check


def settings_private_baseline(adb, root="files", *, before_marker=False):
    """Observe bounded evidence without starting the app or deriving authority from a prior record."""
    def private(*arguments):
        return adb("shell", "run-as", APP, *arguments)

    leaves = [leaf for leaf in private("ls", "-A", "-1", root).splitlines()
              if leaf.startswith("library-out-") or leaf == "library-backup-acknowledged"]
    need(len(leaves) == 1 and re.fullmatch(rf"library-out-{UUID_TEXT}", leaves[0]),
         "Expected one retained active backup attempt and no archive")
    attempt = f"{root}/{leaves[0]}"
    need(private("stat", "-c", "%F", attempt).strip() == "directory", "The backup attempt is not an exact directory")
    need(private("stat", "-c", "%F", f"{root}/library-settings").strip() == "directory", "The active pointer parent changed")
    records = private("ls", "-A", "-1", attempt).splitlines()
    required = {"export.intent", "catalog.sqlite", "export.catalog.owner"} if before_marker else {"export.intent", "export.complete"}
    need(2 <= len(records) <= 16 and len(set(records)) == len(records) and required <= set(records) and
         (not before_marker or "export.complete" not in records) and "export.ack" not in records and
         all(re.fullmatch(r"[a-zA-Z0-9_.-]{1,128}", leaf) and leaf not in (".", "..") for leaf in records),
         "The retained backup journal inventory is not an unacknowledged completion")
    fingerprints = {}
    for path in [f"{root}/library-settings/active-library", *(f"{attempt}/{leaf}" for leaf in records)]:
        metadata = re.fullmatch(r"regular file:([1-9][0-9]{0,6})", private("stat", "-c", "%F:%s", path).strip())
        need(metadata and int(metadata[1]) <= 2 * 1024 * 1024,
             "The retained backup journal extent is unexpected")
        digest = private("sha256sum", path).split()
        need(len(digest) == 2 and digest[1] == path and re.fullmatch(r"[a-f0-9]{64}", digest[0]),
             "The retained backup journal hash is unavailable")
        fingerprints[path] = [int(metadata[1]), digest[0]]
    return dict(operation=leaves[0].removeprefix("library-out-"), files=fingerprints)


def require_cold_backup_app(adb):
    need(not adb("shell", "pidof", APP, TEST, allowed=(0, 1)).strip(), "The app and test process must be absent")


def selected_process_absence_command(writer_pid):
    need(writer_pid is None or re.fullmatch(r"[1-9][0-9]{0,8}", writer_pid), "Invalid selected writer process identity")
    claimed = writer_pid or "package"
    # Prove a successful guest process inventory that includes its own shell, and return only the package-scoped result.
    script = (
        'refuse() { printf "selected-processes-refused:%s\\n" "$1"; exit 71; }; '
        'rows=$(ps -A -o PID,NAME 2>&1) || refuse unavailable; '
        'printf "%s\\n" "$rows" | (read -r first second && [ "$first $second" = "PID NAME" ] || refuse header; '
        'observer=0; while read -r pid name; do '
        'case "$pid" in ""|*[!0-9]*) refuse row ;; esac; '
        f'case "$name" in "") refuse row ;; {APP}|{APP}:*|{TEST}|{TEST}:*) refuse package-present ;; esac; '
        + (f'[ "$pid" != "{writer_pid}" ] || refuse writer-pid-present; ' if writer_pid else "") +
        '[ "$pid" != "$$" ] || observer=1; done; '
        f'[ "$observer" = 1 ] || refuse observer; printf "selected-processes-absent:{claimed}\\n")'
    )
    return ("shell", script), claimed


def require_selected_cold_process(adb, writer_pid):
    command, claimed = selected_process_absence_command(writer_pid)
    reply = adb(*command, allowed=(0, 71))
    diagnostic = re.fullmatch(r"selected-processes-refused:(unavailable|header|row|package-present|writer-pid-present|observer)\n", reply)
    detail = f" ({diagnostic[1]})" if diagnostic else ""
    need(reply == f"selected-processes-absent:{claimed}\n", "Could not establish exact selected process absence" + detail)


def observe_selected_writer_processes(adb, writer_pid):
    """Diagnostic only: classify scoped package rows and, when provided, the exact armed PID."""
    error = "Could not classify the scoped PristinePage processes"
    need(writer_pid is None or re.fullmatch(r"[1-9][0-9]{0,8}", writer_pid), error)
    subject = writer_pid or "package"
    script = (
        'refuse() { printf "selected-process-observation-refused\\n"; exit 71; }; '
        'rows=$(ps -A -o PID,NAME 2>&1) || refuse; '
        'printf "%s\\n" "$rows" | (read -r first second && [ "$first $second" = "PID NAME" ] || refuse; '
        'observer=0; writer=absent; scoped=0; while read -r pid name; do '
        'case "$pid" in ""|*[!0-9]*) refuse ;; esac; [ -n "$name" ] || refuse; '
        '[ "$pid" != "$$" ] || observer=1; ' +
        (f'[ "$pid" != "{writer_pid}" ] || writer=present; ' if writer_pid else "") +
        f'case "$name" in {APP}|{APP}:*|{TEST}|{TEST}:*) '
        'scoped=$((scoped+1)); [ "$scoped" -le 8 ] || refuse; '
        'printf "selected-process:%s:%s\\n" "$pid" "$name" ;; esac; done; '
        f'[ "$observer" = 1 ] || refuse; printf "selected-process-observed:{subject}:%s\\n" "$writer")'
    )
    observed = adb("shell", script, allowed=(0, 71))
    lines = observed.splitlines()
    need(len(observed) <= 2048 and observed.endswith("\n") and 1 <= len(lines) <= 9, error)
    summary = re.fullmatch(rf"selected-process-observed:{subject}:(absent|present)", lines[-1])
    need(summary is not None and (writer_pid is not None or summary[1] == "absent"), error)
    package_pattern = rf"(?:{re.escape(APP)}|{re.escape(TEST)})(?::[a-zA-Z0-9_\.]{{1,128}})?"
    package_processes = []
    seen = set()
    for line in lines[:-1]:
        process = re.fullmatch(rf"selected-process:([1-9][0-9]{{0,8}}):({package_pattern})", line)
        need(process is not None and process[1] not in seen, error)
        need(process[1] != writer_pid or summary[1] == "present", error)
        seen.add(process[1])
        package_processes.append(dict(pid=int(process[1]), name=process[2]))
    return dict(writerPid=int(writer_pid) if writer_pid else None, writerPresent=summary[1] == "present", packageProcesses=package_processes)


def finish_pre_marker_outcome(outcome, preservation_checks, record, *, label="Pre-marker backup"):
    failures = []
    for check in preservation_checks:
        try:
            check()
        except Exception as failure:
            failures.append(failure)
    if failures:
        raise ExceptionGroup(f"{label} preservation checks failed", failures)
    if outcome is not None:
        record(outcome)


def inspect_abnormal_backup_death(run, adb, fixture_root, isolated, operation):
    """Retain only bounded listings of the exact test-owned directories; no guessed paths or write retry."""
    private_root = f"{isolated}/files"
    observations = {}
    for label, arguments in (
        ("destination", ("shell", "ls", "-A", "-1", fixture_root)),
        ("privateStore", ("shell", "run-as", APP, "ls", "-A", "-1", private_root)),
        ("privateAttempt", ("shell", "run-as", APP, "ls", "-A", "-1", f"{private_root}/library-out-{operation}")),
    ):
        try:
            result = adb(*arguments, timeout=12, allowed=(0, 1, 2)).splitlines()
            observations[label] = result if len(result) <= 24 and all(len(line) <= 256 for line in result) else None
        except (RuntimeError, subprocess.SubprocessError):
            observations[label] = None
    run.save(run.path("death-abnormal-inventory.json"), observations, durable=True)


def verify_backup_death_intent(adb, isolated, operation, parent, marker, baseline, *, before_marker=False):
    attempt = f"{isolated}/files/library-out-{operation}"
    leaves = {}
    for leaf in (("export.intent",) if before_marker else ("export.intent", "export.complete")):
        path = f"{attempt}/{leaf}"
        extent, digest = baseline["files"][path]
        need(extent <= 5000, "The retained private export record exceeds its limit")
        text = adb("shell", "run-as", APP, "cat", path)
        raw = text.encode("ascii")
        need(len(raw) == extent and sha256(raw).hexdigest() == digest, "The retained export record changed")
        leaves[leaf] = text
    text = leaves["export.intent"]
    fields = text.splitlines()
    trees = {"content://com.android.externalstorage.documents/tree/" + quote(value, safe="")
             for value in (f"primary:Documents/{parent}", f"home:{parent}")}
    retained_marker = "\n".join(fields[11:18]) + "\n"
    need(len(fields) == 19 and fields[:2] == ["pristinepage-library-export-intent-v2", operation] and
         fields[6:9] == ["pristinepage-library-grant-v1", operation, "3"] and fields[9] in trees and
         (marker is None if before_marker else retained_marker == marker) and text == "\n".join(fields) + "\n" and
         sha256(text[:-(len(fields[-1]) + 1)].encode("ascii")).hexdigest() == fields[-1] and
         (before_marker or leaves["export.complete"] == f'pristinepage-library-export-complete-v2\n{operation}\n{sha256(text.encode("ascii")).hexdigest()}\n'),
         "The external marker does not match the exact completed private intent" if not before_marker else
         "The interrupted publication does not match its exact private intent")
    return retained_marker


def exercise_backup_delivery_death(run, adb, ns, raw, fixture_root, fixture, fixture_digest, operation, hashes, authorization, *, before_marker=False):
    """Spend a new isolated synthetic attempt once; no retry or cleanup even if the test loses its result."""
    require_cold_backup_app(adb)
    folder = fixture_root.rsplit("/", 1)[1]
    isolated = f"files/library-export-source-{operation}"
    need(isolated.rsplit("/", 1)[1] not in adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines(),
         "The isolated test source is not new")
    verify_unchanged_settings_destination(adb, fixture_root, fixture)
    extras = ("-e", "libraryBackupDeathOperation", operation)
    # Spend one exact test admission, never replay a writer after an uncertain result.
    kind = "single-pre-marker-death" if before_marker else "single-delivery-death"
    spend_settings_retry(raw.parent, authorization, dict(operation=operation, destination=fixture_root, kind=kind))
    run.save(run.path("backup-death-attempt.json"), {"operation": operation, "destination": folder, "kind": kind}, durable=True)
    try:
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", BACKUP_PRE_MARKER_CASE if before_marker else BACKUP_DEATH_CASE,
                     "-e", "libraryFixtureFolder", folder, "-e", "libraryFixtureOriginal", fixture_digest,
                     *extras, RUNNER, timeout=150, allowed=(0, 1))
        run.path("backup-death-instrumentation.txt").write_text(output, encoding="utf-8")
        observed = read_backup_delivery_death(output, operation, before_marker=before_marker)
    except (RuntimeError, subprocess.SubprocessError):
        recheck_target(run, ns)
        inspect_abnormal_backup_death(run, adb, fixture_root, isolated, operation)
        raise
    recheck_target(run, ns)
    if before_marker:
        return complete_pre_marker_death(run, adb, ns, raw, fixture_root, fixture, operation, hashes, observed)
    return complete_backup_delivery_death(run, adb, ns, raw, fixture_root, fixture, operation, hashes, observed)


def complete_pre_marker_death(run, adb, ns, raw, fixture_root, fixture, operation, hashes, checkpoint):
    old_pid, (library, generation), bindings, grants = checkpoint
    require_cold_backup_app(adb)
    isolated = f"files/library-export-source-{operation}"
    folder = fixture_root.rsplit("/", 1)[1]
    backup_name = f"PristinePage-backup-{generation}"
    backup = f"{fixture_root}/{backup_name}"
    before = settings_private_baseline(adb, f"{isolated}/files", before_marker=True)
    need(before["operation"] == operation, "The interrupted private attempt does not match the terminated operation")
    marker = verify_backup_death_intent(adb, isolated, operation, folder, None, before, before_marker=True).splitlines()
    need(len(marker) == 7 and marker[:5] == ["pristinepage-library-v1", library, generation, "-", "8"] and
         re.fullmatch(r"[1-9][0-9]{0,6}", marker[5]) and int(marker[5]) <= 2 * 1024 * 1024 and
         re.fullmatch(r"[a-f0-9]{64}", marker[6]), "The private intent does not bind the stopped generation and catalog")
    catalog_name = f"{generation}.sqlite"
    payloads = {f"objects/{BACKUP_ORIGINAL}": (81, BACKUP_ORIGINAL), f"catalogs/{catalog_name}": (int(marker[5]), marker[6])}
    spends = {sha256(leaf.encode("ascii")).hexdigest(): proof for leaf, proof in payloads.items()}
    attempt = f"{isolated}/files/library-out-{operation}"
    need({Path(name).name for name in before["files"] if name.startswith(attempt + "/")} ==
         {"export.intent", "catalog.sqlite", "export.catalog.owner", *(f"{key}.spent" for key in spends)},
         "The interrupted attempt does not hold exactly the two closed payload move spends and no completion")
    for name in ("catalog.sqlite", "export.catalog.owner"):
        need(before["files"][f"{attempt}/{name}"] == [int(marker[5]), marker[6]],
             "The private catalog stage differs from the interrupted intent")
    def stage_owner():
        paths = [f"{attempt}/{name}" for name in ("catalog.sqlite", "export.catalog.owner")]
        ids = [adb("shell", "run-as", APP, "stat", "-c", "%d:%i:%h", path).strip() for path in paths]
        need(ids[0] == ids[1] and re.fullmatch(r"[0-9]+:[1-9][0-9]*:2", ids[0]),
             "The interrupted catalog no longer has its exact second hard-link name")
        return ids[0]
    before_owner = stage_owner()
    for key, (size, digest) in spends.items():
        path = f"{attempt}/{key}.spent"
        extent, recorded = before["files"][path]
        need(extent <= 512, "The interrupted move spend exceeds its bound")
        text = adb("shell", "run-as", APP, "cat", path)
        need(len(text) == extent and sha256(text.encode("ascii")).hexdigest() == recorded,
             "The interrupted move spend changed")
        verify_library_move_spend(text, key, size, digest)

    def verify_external():
        verify_interrupted_external(adb, fixture_root, fixture, generation, payloads)

    verify_external()
    catalog = raw / "interrupted-publication-catalog.sqlite"
    adb("pull", f"{backup}/catalogs/{catalog_name}", catalog, timeout=20)
    need(catalog.stat().st_size == int(marker[5]) and sha(catalog) == marker[6], "Interrupted catalog differs from the private intent")
    verify_settings_catalog(catalog, BACKUP_ORIGINAL, 81, bindings, title="Synthetic default backup")
    run.save(run.path("death-before-reopen.json"), before, durable=True)
    try:
        recheck_target(run, ns)
        require_cold_backup_app(adb)
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", BACKUP_PRE_MARKER_RECOVERY_CASE,
                     "-e", "libraryBackupDeathOperation", operation, "-e", "libraryBackupDeathGeneration", generation,
                     "-e", "libraryBackupDeathLibrary", library, "-e", "libraryBackupDeathPreviousPid", old_pid,
                     "-e", "libraryFixtureFolder", folder, "-e", "libraryBackupDeathGrantInventory", grants, RUNNER, timeout=120)
        run.path("backup-death-recovery-instrumentation.txt").write_text(output, encoding="utf-8")
    finally:
        recheck_target(run, ns)
        verify_external()
        after = settings_private_baseline(adb, f"{isolated}/files", before_marker=True)
        run.save(run.path("death-after-reopen.json"), after, durable=True)
        need(after == before and stage_owner() == before_owner,
             "Cold interruption inspection changed the private intent, payload spends, catalog owner or pointer")
    passed, failed = read_results(output, (BACKUP_PRE_MARKER_RECOVERY_CASE,))
    return {"passed": passed, "failed": failed, "installedSha256": hashes, "preMarkerDeathPid": old_pid}


def complete_backup_delivery_death(run, adb, ns, raw, fixture_root, fixture, operation, hashes, checkpoint):
    old_pid, (library, generation), bindings = checkpoint
    require_cold_backup_app(adb)
    folder = fixture_root.rsplit("/", 1)[1]
    isolated = f"files/library-export-source-{operation}"
    backup_name = f"PristinePage-backup-{generation}"
    backup = f"{fixture_root}/{backup_name}"
    marker_path = f"{backup}/generations/{generation}.complete"
    marker_extent = adb("shell", "stat", "-c", "%s", marker_path).strip()
    need(re.fullmatch(r"[1-9][0-9]{0,2}", marker_extent) and int(marker_extent) <= 256,
         "Invalid bounded death-witness marker")
    marker_text = adb("shell", "cat", marker_path)
    marker = marker_text.splitlines()
    need(len(marker) == 7 and marker[:5] == ["pristinepage-library-v1", library, generation, "-", "8"] and
         marker_text == "\n".join(marker) + "\n" and re.fullmatch(r"[1-9][0-9]{0,6}", marker[5]) and
         int(marker[5]) <= 2 * 1024 * 1024 and re.fullmatch(r"[a-f0-9]{64}", marker[6]), "Invalid closed death-witness marker")
    need(adb("shell", "sha256sum", marker_path).split() == [sha256(marker_text.encode("ascii")).hexdigest(), marker_path],
         "Closed death-witness marker does not have its literal canonical bytes")
    verify_unchanged_settings_destination(adb, fixture_root, fixture, backup_name=backup_name)
    verify_closed_backup(adb, backup, generation, marker_text)
    catalog = raw / "interrupted-delivery-catalog.sqlite"
    adb("pull", f"{backup}/catalogs/{generation}.sqlite", catalog, timeout=20)
    need(catalog.stat().st_size == int(marker[5]) and sha(catalog) == marker[6], "The independently pulled backup catalog changed")
    verify_settings_catalog(catalog, BACKUP_ORIGINAL, 81, bindings, title="Synthetic default backup")
    before = settings_private_baseline(adb, f"{isolated}/files")
    need(before["operation"] == operation, "The durable attempt does not match the terminated operation")
    verify_backup_death_intent(adb, isolated, operation, folder, marker_text, before)
    run.save(run.path("death-before-reopen.json"), before, durable=True)
    extras = ("-e", "libraryBackupDeathOperation", operation)
    try:
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", BACKUP_DEATH_RECOVERY_CASE,
                     *extras, "-e", "libraryBackupDeathGeneration", generation, "-e", "libraryBackupDeathPreviousPid", old_pid,
                     "-e", "libraryBackupDeathLibrary", library, "-e", "libraryFixtureFolder", folder, RUNNER, timeout=100)
        run.path("backup-death-recovery-instrumentation.txt").write_text(output, encoding="utf-8")
    finally:
        recheck_target(run, ns)
        verify_unchanged_settings_destination(adb, fixture_root, fixture, backup_name=backup_name)
        verify_closed_backup(adb, backup, generation, marker_text)
        after = settings_private_baseline(adb, f"{isolated}/files")
        run.save(run.path("death-after-reopen.json"), after, durable=True)
        need(before == after, "Recovery changed the isolated backup attempt or pointer")
    passed, failed = read_results(output, (BACKUP_DEATH_RECOVERY_CASE,))
    run.save(run.path("outcomes.json"), {"passed": passed, "failed": failed, "installedSha256": hashes,
                                         "deliveryDeathPid": old_pid}, durable=True)
    print(f"Cold recovery after backup delivery death: {len(passed)} passed, {len(failed)} failed.", flush=True)
    return bool(failed)


def verify_settings_catalog(path, digest, extent, expected, expected_ocr=None, *, title="Synthetic Settings backup"):
    album, page, source, pixels, revision1, revision2 = expected
    cli = shutil.which("sqlite3")
    need(cli is not None, "The existing FTS4-capable SQLite CLI is required")
    checks = subprocess.run([cli, "-batch", "-bail", "-readonly", str(path), "PRAGMA integrity_check; PRAGMA foreign_key_check;"],
                            capture_output=True, text=True, timeout=15, check=True)
    need(checks.stdout.splitlines() == ["ok"], "Settings backup catalog failed independent integrity or foreign-key readback")
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
        for table in ("Document", "Page", "SourceBlob", "Source", "LibraryScanName"):
            need(db.execute(f"SELECT COUNT(*) FROM {table}").fetchone() == (1,), "Settings backup included or omitted unrelated records")
        if expected_ocr is None:
            need(db.execute("SELECT 1 FROM OcrResult LIMIT 1").fetchone() is None, "Settings backup included unexpected OCR text")
        else:
            verify_settings_ocr(db, expected_ocr)
        rows = db.execute("""
            SELECT d.documentId,d.title,d.documentRevision,p.pageId,p.currentRecipeRevision,p.ordinal,s.sourceId,
                   s.pixelSha256,b.byteSha256,b.byteCount,n.filename,n.documentId
              FROM Document d JOIN Page p ON p.documentId=d.documentId JOIN Source s ON s.sourceId=p.sourceId
              JOIN SourceBlob b ON b.sourceBlobId=s.sourceBlobId JOIN LibraryScanName n ON n.pageId=p.pageId LIMIT 2
        """).fetchall()
        need(rows == [(album, title, 3, page, 2, 0, source, pixels, digest, extent, f"Scan {page}.png", album)],
             "Settings backup scan binding differed from the exact synthetic album, original or logical name")
        revisions = db.execute("""
            SELECT pageId,sourceId,recipeRevision,parentRevision,canonicalRecipe FROM RecipeRevision ORDER BY recipeRevision LIMIT 3
        """).fetchall()
        need([(p, s, rev, parent, sha256(recipe).hexdigest(), json.loads(recipe)["geometry"]["outputQuarterTurns"])
              for p, s, rev, parent, recipe in revisions] == [
                  (page, source, 1, None, revision1, 0), (page, source, 2, 1, revision2, 1)
              ], "Settings backup lost the exact revision sequence or saved rotation")
        need(db.execute("SELECT documentId,action,appliedDocumentRevision,state FROM UndoEntry LIMIT 2").fetchall() ==
             [(album, "RECIPE_EDIT", 3, "AVAILABLE")], "Settings backup lost the retained Undo")


def run(args):
    need(__debug__ and ROOT == Path.cwd().resolve() and not any(os.environ.get(k) for k in LOCAL_ADB_OVERRIDES),
         "Require the exact build worktree and default scoped ADB transport")
    need(re.fullmatch(r"[a-f0-9]{40}", args.commit) is not None and
         subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip() == args.commit and
         not subprocess.check_output(["git", "diff", args.commit, "--", *INPUTS]) and
         not subprocess.check_output(["git", "ls-files", "--others", "--exclude-standard", "--", *INPUTS]),
         "The checked-out production/test build inputs do not match the admitted source")
    need(re.fullmatch(r"agent-pristinepage-tree-[a-f0-9]{12}", args.guest), "Require a dedicated library app-test guest name")
    default_empty_move = getattr(args, "default_empty_move", False)
    if default_empty_move:
        base_arguments = {"commit", "app_sha", "test_sha", "guest", "previous", "default_empty_move"}
        need(args.previous and not any(value for name, value in vars(args).items() if name not in base_arguments),
             "Default Empty Move requires an exact retained pair and a standalone invocation")
    settings_open = select_main_settings_open(args)
    reuse_empty_settings = args.settings_open_reuse
    retry_open = args.settings_open_retry
    apply_open = args.settings_apply
    apply_retry = args.settings_apply_retry
    absent_before_install = args.fresh or reuse_empty_settings
    need(absent_before_install != bool(args.previous), "Choose first admission or an exact retained predecessor pair")
    picker_case = select_settings_picker_case(args)
    recovery_case = select_settings_recovery_case(args)
    backup_case = select_backup_case(args)
    death_picker_case = select_backup_death_picker_case(args)
    death_receipt = verify_backup_receipt_only(args.backup_death_receipt_only,
        any((args.fresh, args.backup_delivery_death, args.backup_death_retry, death_picker_case, picker_case,
             recovery_case, backup_case, args.probe_write, args.ocr_activation, args.working_catalog, args.probe_directory,
             args.activation, args.selected_catalog, args.activation_compatibility, args.expect_home,
             args.settings_retry, args.settings_prior_failure, args.tree_ancestry)))
    ancestry_cases = select_tree_ancestry(args.tree_ancestry,
        any((args.fresh, args.backup_delivery_death, args.backup_death_retry, death_picker_case, picker_case,
             recovery_case, backup_case, args.probe_write, args.ocr_activation, args.working_catalog, args.probe_directory,
             args.activation, args.selected_catalog, args.activation_compatibility, args.expect_home,
             args.settings_retry, args.settings_prior_failure)))
    ancestry_resume = args.tree_ancestry_handoff
    need(ancestry_resume is None or (ancestry_cases and ancestry_resume == ANCESTRY_RETAINED_HANDOFF),
         "An ancestry handoff requires the exact stopped run and standalone ancestry mode")
    capacity_case = select_provider_capacity(args.provider_capacity,
        any((args.fresh, args.backup_delivery_death, args.backup_death_retry, death_receipt, death_picker_case,
             ancestry_cases, picker_case, recovery_case, backup_case, args.probe_write, args.ocr_activation,
             args.working_catalog, args.probe_directory, args.activation, args.selected_catalog,
             args.activation_compatibility, args.expect_home, args.settings_retry, args.settings_prior_failure)))
    if args.backup_delivery_death:
        need(not any((args.fresh, args.settings_picker_only, args.settings_recover, backup_case, args.probe_write,
                      args.ocr_activation, args.working_catalog, args.probe_directory, args.activation, args.selected_catalog,
                      args.activation_compatibility, args.expect_home, args.settings_retry, args.settings_prior_failure)),
             "Backup delivery death needs the exact retained guest and a standalone invocation")
    before_marker = args.backup_pre_marker
    pre_marker_handoff = args.backup_pre_marker_handoff
    need(pre_marker_handoff is None or before_marker, "A pre-marker handoff is only admitted in pre-marker mode")
    if before_marker:
        need(not any((args.fresh, args.backup_delivery_death, args.backup_death_retry, death_receipt, death_picker_case,
                      ancestry_cases, capacity_case, picker_case, recovery_case, backup_case, args.probe_write,
                      args.ocr_activation, args.working_catalog, args.probe_directory, args.activation,
                      args.selected_catalog, args.activation_compatibility, args.expect_home, args.settings_retry,
                      args.settings_prior_failure)),
             "Pre-marker death needs an exact retained guest and a standalone invocation")
    independent_derived = args.independent_roots_derived
    selected_append = args.selected_root_append
    bound_recipe = args.selected_bound_recipe_edit
    advanced_recipe = args.selected_advanced_recipe_edit
    advanced_release = args.selected_advanced_released_generation
    need(advanced_release is None or (advanced_recipe and not args.fresh and 1 <= len(advanced_release) <= 4 and
         all(re.fullmatch(UUID_TEXT, generation) for generation in advanced_release)),
         "Intervening releases require the retained advanced recipe mode and exact consecutive generations")
    selected_recipe = args.selected_recipe_edit or bound_recipe or advanced_recipe
    need(not (bound_recipe or advanced_recipe) or
         not (args.selected_recipe_edit or args.selected_recipe_boot_retry or (bound_recipe and (args.fresh or advanced_recipe))),
         "Choose a standalone selected recipe witness and its authorized guest")
    if selected_recipe and args.fresh and not advanced_recipe:
        need(sha256(args.guest.encode("ascii")).hexdigest() == SELECTED_RECIPE_FRESH_GUEST_KEY,
             "Fresh selected edit requires its exact admitted guest name")
    if advanced_recipe and args.fresh:
        authority = sha256(f"selected-recipe-advance-fresh-v1:{args.guest}".encode("ascii")).hexdigest()
        need(not (raw_path := ROOT / "validation/raw/storage" / f"settings-retry-spent-{authority}.json").exists(),
             f"The isolated fresh advancement spend already exists: {raw_path.name}")
    need(not args.selected_recipe_boot_retry or (selected_recipe and not args.fresh), "Boot-only retry requires retained selected recipe mode")
    append_release = args.selected_append_released_generation
    append_host_recovery = args.selected_append_host_recovery
    selected_repeat = select_selected_repeat(args.selected_append_repeat, selected_append=selected_append,
                                            reassigned=append_release, failed_host=append_host_recovery)
    selected_death_recovery = args.selected_append_death_recover
    need(not (args.selected_append_death and selected_death_recovery), "Select either a fresh write or read-only inspection, never both")
    selected_death = select_selected_death(args.selected_append_death or selected_death_recovery, selected_append=selected_append,
                                          repeat=selected_repeat, reassigned=append_release, failed_host=append_host_recovery)
    need(append_release is None or (selected_append and re.fullmatch(UUID_TEXT, append_release)),
         "Reassignment is valid only for a standalone selected append and one exact released generation")
    need(not append_host_recovery or (selected_append and append_release is None),
         "The exact pre-picker host recovery requires a standalone selected append")
    independent_cases = select_independent_roots(args.independent_roots,
        any((args.fresh, args.backup_delivery_death, args.backup_death_retry, death_receipt, death_picker_case,
             ancestry_cases, before_marker, capacity_case, picker_case, recovery_case, backup_case, args.probe_write,
             args.ocr_activation, args.working_catalog, args.probe_directory, args.activation, args.selected_catalog,
              args.activation_compatibility, args.expect_home, args.settings_retry, args.settings_prior_failure)),
         derived=independent_derived, append=selected_append)
    need(args.independent_roots_retry is None or (independent_cases and args.independent_roots_retry == INDEPENDENT_FIRST_PICKER_REFUSAL),
         "Only the exact first independent-root chooser refusal can be retried")
    independent_handoff = args.independent_roots_handoff
    need(independent_handoff is None or (independent_cases and not args.independent_roots_retry and independent_handoff == INDEPENDENT_GRANTS_RETAINED),
         "The independent-roots handoff requires the exact standalone grant receipt")
    need(not independent_derived or not (args.independent_roots_retry or independent_handoff),
         "Derived independent roots may not repeat or continue a previous selection")
    need(not selected_recipe or not any((before_marker, args.backup_delivery_death, args.backup_death_retry,
             death_receipt, death_picker_case, ancestry_cases, capacity_case, picker_case, recovery_case, backup_case,
             args.probe_write, args.ocr_activation, args.working_catalog, args.probe_directory, args.activation,
             args.selected_catalog, args.activation_compatibility, args.expect_home, args.settings_retry,
             args.settings_prior_failure, independent_cases)), "Selected recipe edit requires a standalone app guest")
    need(bool(args.settings_retry) == bool(args.settings_prior_failure), "A retained retry requires the exact first failure receipt")
    if args.ocr_activation:
        need(not any((args.fresh, args.expect_home, args.probe_directory, args.working_catalog, args.activation, args.selected_catalog,
                      args.activation_compatibility, args.probe_write, args.backup_export)),
             "The OCR regression batch requires the retained app guest and does not operate on Files fixtures")
    prefix = "picker-adapter-library-tree-" + uuid.uuid4().hex[:12]
    raw = ROOT / "validation/raw/storage" / prefix
    stage = ROOT / "validation/raw/providers" / ("ocr-app-standard-r28c" if default_empty_move else "ocr-app-standard-full")
    built = {
        APP: ROOT / "app/build/outputs/apk/debug/app-debug.apk",
        TEST: ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
    }
    disk_floor = 16 if args.fresh else 12
    need(shutil.disk_usage(ROOT).free >= disk_floor * 1024**3 + sum(path.stat().st_size for path in built.values()),
         "Not enough disk for the exact retained APK pair and the guest floor")
    raw.mkdir()
    hashes = dict(zip(built, [args.app_sha, args.test_sha]))
    proof = {package: exact_apk(path, hashes[package], stage, package == TEST) for package, path in built.items()}
    if independent_cases or selected_recipe or settings_open or default_empty_move:
        require_independent_manifests(proof.values())
    previous = {}
    open_retry = None
    expected_apply_grants = None
    retained_apply_fixture = None
    prior_destinations = []
    prior_navigation_only = False
    completed = None
    publication_claim = None
    capacity_claim = None
    pinned_cold_baseline = None
    protected_death_backup = None
    refused_death_destinations = []
    refused_death_private = None
    retained_death = None
    retained_ancestry = None
    retained_pre_marker = None
    pre_marker_claim = None
    pre_marker_latest_claim = None
    independent_claim = None
    independent_prior = None
    independent_retained = None
    independent_protected = None
    prior_derived = []
    failed_append_fixture = None
    prior_successful_append = None
    prior_successful_repeat = None
    selected_death_retained = None
    recipe_baseline = None
    recipe_boot_retry = None
    recipe_interrupted = None
    recipe_interrupted_expected = None
    recipe_retained = None
    bound_baseline = None
    bound_release = None
    advanced_baseline = None
    protect_interrupted = None
    death_authority = CAPACITY_PASSED if before_marker else args.backup_death_retry or SETTINGS_COLD_MANIFEST
    death_operation = str(uuid.uuid4()) if args.backup_delivery_death or before_marker else None
    append_operation = str(uuid.uuid4()) if selected_append else None
    repeat_operation = str(uuid.uuid4()) if selected_repeat else None
    need(not selected_death or selected_death_recovery or not (raw.parent / f"settings-retry-spent-{SELECTED_REPEAT_PASSED}.json").exists(),
         "The selected delivery-death authorization was already spent; do not launch another writer")
    need(args.backup_death_retry is None or (death_operation and args.backup_death_retry == BACKUP_DIRECT_CONTROL_PASS),
         "Retry requires the exact new no-write batch receipt")
    if args.previous:
        for package, file in zip(built, args.previous):
            path = Path(file).resolve()
            need(path.is_relative_to(ROOT / "validation/raw/storage") and path.name == f"{package}.apk",
                 "The predecessor must be the retained evidence file for this package")
            previous[package] = sha(path)
            exact_apk(path, previous[package], stage, package == TEST)
        if retry_open:
            prior = raw.parent / SETTINGS_OPEN_REFUSALS[retry_open][0]
            need(all(Path(path).resolve().parent == prior.resolve() for path in args.previous) and
                 hashes[APP] == previous[APP] and hashes[TEST] != previous[TEST] and
                 not (raw.parent / f"settings-retry-spent-{retry_open}.json").exists(),
                 "Only an unspent, test-only Settings Open continuation is admitted")
            open_retry = verify_settings_open_navigation_failure(prior, args.guest, previous, retry_open)
        if apply_open:
            prior = raw.parent / SETTINGS_OPEN_PASS_RUN
            nav = raw.parent / SETTINGS_APPLY_NAVIGATION_RUN
            retained_pair = nav if apply_retry else prior
            need(all(Path(path).resolve().parent == retained_pair.resolve() for path in args.previous) and
                 hashes[TEST] != previous[TEST] and (hashes[APP] == previous[APP]) == bool(apply_retry) and
                 not (raw.parent / f"settings-retry-spent-{apply_retry or apply_open}.json").exists(),
                 "Only the unspent checked Apply successor pair is admitted")
            prior_pair = {p: sha(prior / f"{p}.apk") for p in built} if apply_retry else previous
            open_retry = verify_settings_open_success(prior, args.guest, prior_pair)
            prior_claim, prior_fixture = open_retry
            cold_claim, expected_apply_grants = verify_settings_apply_cold_refusal(
                raw.parent / SETTINGS_APPLY_COLD_RUN, args.guest, prior_pair, prior_claim, prior_fixture["folder"])
            if apply_retry:
                nav_claim, retained_apply_fixture, expected_pointer_sha = verify_settings_apply_navigation_refusal(
                    nav, args.guest, previous, cold_claim, prior_fixture)
                retained_fixture_path = nav / "synthetic-library"
                need(all(sha(retained_fixture_path / leaf) == digest for leaf, digest in retained_apply_fixture["inventory"].items()),
                     "The retained host Apply fixture changed")
                open_retry = nav_claim, prior_fixture
            else:
                open_retry = cold_claim, prior_fixture
        if advanced_recipe:
            from run_bound_recipe_readback_ldplayer import WRITER, WRITER_SHA256, readback
            writer = raw.parent / WRITER
            observed = raw.parent / "picker-adapter-library-tree-2e4518656e0a"
            need({Path(file).resolve().parent for file in args.previous} == {writer.resolve()} and
                 not (raw.parent / f"settings-retry-spent-{BOUND_RECIPE_READBACK}.json").exists(),
                 "The active edit requires the exact bound predecessor and an unspent admission")
            prior = settings_run_anchors(writer, WRITER_SHA256)
            cold = settings_run_anchors(observed, BOUND_RECIPE_READBACK)
            observed_artifact = json.loads(cold("artifacts.json"))
            writer_artifact = json.loads(prior("artifacts.json"))
            writer_claim = json.loads(prior("claim.json"))
            recipe_baseline = json.loads(cold("claim.json"))
            observed_proof = json.loads(cold("bound-recipe-readback.json"))
            shutdown = json.loads(cold("shutdown.json"))
            need(writer_artifact["guest"] == observed_artifact["guest"] == recipe_baseline["name"] == args.guest and
                 observed_artifact["boundWriterManifest"] == WRITER_SHA256 and observed_proof["installedSha256"] == previous and
                 observed_proof["pointerActivation"] == 2 and observed_proof["persistedGrants"] == [] and
                 shutdown["generation"] == recipe_baseline["generation"] and shutdown["originalProcesses"] == recipe_baseline["runtime_processes"] and
                 shutdown["ownedShutdownVerified"] is True and shutdown["isrunning"] == "stop" and shutdown["storageDeleted"] is False and
                 recipe_baseline["ownership_history"] and writer_claim["generation"] == recipe_baseline["ownership_history"][-1]["generation"],
                 "The exact observed bound predecessor or guest changed")
            manifest = observed / f"{observed.name}-final-manifest.json"
            manifest_bytes = manifest.read_bytes()
            need(sha256(manifest_bytes).hexdigest() == BOUND_RECIPE_READBACK, "Bound readback manifest changed")
            bound_release = manifest, json.loads(manifest_bytes)["recordSnapshot"]
            pinned = settings_run_anchors(raw.parent / "picker-adapter-library-tree-5e7909463a3e", DETACHED_RECIPE_PASSED)
            bound_baseline = (json.loads(pinned("artifacts.json"))["fixture"], json.loads(pinned("selected-recipe-attempt.json")),
                              json.loads(pinned("selected-recipe-readback.json")))
            advanced_baseline = writer_artifact["fixture"], json.loads(prior("selected-recipe-attempt.json")), observed_proof, readback
        elif bound_recipe:
            old = raw.parent / "picker-adapter-library-tree-5e7909463a3e"
            need({Path(file).resolve().parent for file in args.previous} == {old.resolve()} and
                 not (raw.parent / f"settings-retry-spent-{DETACHED_RECIPE_PASSED}.json").exists(),
                 "The bound edit requires the exact detached predecessor and an unspent admission")
            pinned = settings_run_anchors(old, DETACHED_RECIPE_PASSED)
            recipe_baseline = json.loads(pinned("claim.json"))
            artifact = json.loads(pinned("artifacts.json"))
            need(artifact["selectedRecipeFresh"] and artifact["guest"] == recipe_baseline["name"] == args.guest and
                 json.loads(pinned("outcomes.json")) == {"passed": [SELECTED_RECIPE_CASE], "failed": [], "installedSha256": previous},
                  "The exact detached predecessor did not pass on this app guest")
            manifest = old / f"{old.name}-final-manifest.json"
            manifest_bytes = manifest.read_bytes()
            need(sha256(manifest_bytes).hexdigest() == DETACHED_RECIPE_PASSED, "Detached release manifest changed")
            snapshot = json.loads(manifest_bytes)["recordSnapshot"]
            shutdown = json.loads(pinned("shutdown.json"))
            need(shutdown["generation"] == recipe_baseline["generation"] and
                 shutdown["originalProcesses"] == recipe_baseline["runtime_processes"] and
                 shutdown["stage"] == "verified-before-release" and shutdown["ownedShutdownVerified"] is True and
                 shutdown["isrunning"] == "stop" and shutdown["storageDeleted"] is False and
                 read_results(pinned("selected-recipe-instrumentation.txt"), (SELECTED_RECIPE_CASE,)) == ([SELECTED_RECIPE_CASE], []),
                 "The detached predecessor did not finish its synchronous test and shut down")
            bound_release = manifest, snapshot
            bound_baseline = artifact["fixture"], json.loads(pinned("selected-recipe-attempt.json")), json.loads(pinned("selected-recipe-readback.json"))
        elif selected_recipe:
            old = raw.parent / "picker-adapter-library-tree-e569733fb1fa"
            need({Path(file).resolve().parent for file in args.previous} == {old.resolve()} and
                 not (raw.parent / f"settings-retry-spent-{SELECTED_RECIPE_BASELINE}.json").exists(),
                 "Selected recipe edit requires the exact released cold-recovery pair and an unspent admission")
            pinned = settings_run_anchors(old, SELECTED_RECIPE_BASELINE)
            recipe_baseline = json.loads(pinned("claim.json"))
            need(recipe_baseline["name"] == json.loads(pinned("artifacts.json"))["guest"] == args.guest and
                 json.loads(pinned("outcomes.json")) == {"passed": [SELECTED_DEATH_RECOVERY_CASE], "failed": [], "installedSha256": previous},
                 "The selected edit predecessor did not pass cold recovery on the exact guest and APKs")
            _, recipe_interrupted, repeat_pair = pinned_selected_death_handoff(
                raw.parent / "picker-adapter-library-tree-0f3bb6abf393", args.guest, previous)
            recipe_interrupted_expected = json.loads(pinned("selected-death-after-cold.json"))
            _, repeat, legacy_pair = pinned_selected_death_predecessor(raw.parent / "picker-adapter-library-tree-23f912ee54cb",
                                                                      args.guest, repeat_pair)
            _, legacy, _ = pinned_selected_repeat_predecessor(raw.parent / "picker-adapter-library-tree-6a2d8a67bc65",
                                                              args.guest, legacy_pair)
            recipe_retained = repeat, legacy, {name: json.loads(pinned(name + ".json")) for name in
                ("repeat-prior-grants", "recovery-before", "legacy-selected-append-private", "protected-selected-repeat")}
            if args.selected_recipe_boot_retry:
                recipe_boot_retry = selected_recipe_boot_retry_owner(raw.parent, recipe_baseline, previous, hashes)
        if recovery_case:
            parents = {Path(file).resolve().parent for file in args.previous}
            need(len(parents) == 1 and previous[APP] == hashes[APP] and args.settings_recover == SETTINGS_COMPLETED_MANIFEST,
                 "Require the independently pinned successful backup receipt and exact prior app")
            completed, publication_claim = settings_completed_destination(parents.pop(), args.settings_recover, args.guest, previous)
        if independent_cases:
            parents = {Path(file).resolve().parent for file in args.previous}
            need(len(parents) == 1, "Independent roots require one exact predecessor receipt")
            root = parents.pop()
            recovery_pair = previous
            if args.independent_roots_retry or independent_handoff or independent_derived:
                if independent_derived:
                    dry_pair = previous
                    legacy_pair = previous
                    if selected_death:
                        repeat_pair = previous
                        if selected_death_recovery:
                            need(previous == hashes, "Read-only selected recovery requires the exact already-installed APK pair")
                            independent_claim, selected_death_retained, repeat_pair = pinned_selected_death_handoff(root, args.guest, previous)
                            append_operation = selected_death_retained[1]
                            root = raw.parent / "picker-adapter-library-tree-23f912ee54cb"
                        repeat_claim, prior_successful_repeat, legacy_pair = pinned_selected_death_predecessor(root, args.guest, repeat_pair)
                        if not selected_death_recovery:
                            independent_claim = repeat_claim
                        root = raw.parent / "picker-adapter-library-tree-6a2d8a67bc65"
                    if selected_repeat or selected_death:
                        legacy_claim, prior_successful_append, recovered_pair = pinned_selected_repeat_predecessor(root, args.guest, legacy_pair)
                        if selected_repeat:
                            independent_claim = legacy_claim
                        root = raw.parent / "picker-adapter-library-tree-f417bf74e32d"
                    if append_host_recovery or selected_repeat or selected_death:
                        recovered_pair = recovered_pair if prior_successful_append else previous
                        failed = settings_run_anchors(root, SELECTED_APPEND_HOST_REFUSAL)
                        verify_selected_append_host_refusal(failed("independent-roots-append-instrumentation.txt"))
                        artifact = json.loads(failed("artifacts.json"))
                        status = json.loads(failed("independent-roots-grants.json"))
                        need(artifact["guest"] == args.guest and artifact["selectedRootAppend"] and artifact["incomingFixture"]
                             and artifact["appendInterveningRelease"] and status["state"] == "cleanup-unconfirmed"
                             and json.loads(failed("outcomes.json")) == {"passed": [], "failed": [SELECTED_APPEND_CASE], "installedSha256": recovered_pair}
                             and (legacy_pair[APP] == recovered_pair[APP] if prior_successful_append else
                                  previous[APP] == hashes[APP] and previous[TEST] != hashes[TEST]),
                             "The failed host attempt and corrected successor do not match the pinned history")
                        dry_pair = json.loads(failed("installed-before.json"))
                        need(dry_pair == artifact["previous"], "The failed append did not start from the exact dry-run pair")
                        if not prior_successful_append:
                            independent_claim = json.loads(failed("claim.json"))
                        failed_append_fixture = status["fixture"], artifact["fixture"], artifact["incomingFixture"]
                        root = raw.parent / "picker-adapter-library-tree-d0bcd64ff487"
                    latest = settings_run_anchors(root, INDEPENDENT_CLOSED_DRY_RUN_PASSED if selected_append else INDEPENDENT_SHARED_READER_PASSED)
                    folder, contents, prior_pair = verify_derived_receipt(latest, args.guest, dry_pair)
                    need(read_results(latest("independent-roots-derived-instrumentation.txt"), (INDEPENDENT_DERIVED_CASE,)) ==
                         ([INDEPENDENT_DERIVED_CASE], []), "The exact derived predecessor did not pass its instrumented case")
                    prior_derived.append((folder, contents))
                    if independent_claim is None:
                        independent_claim = json.loads(latest("claim.json"))
                    if selected_append:
                        shared = settings_run_anchors(raw.parent / "picker-adapter-library-tree-620643f16b20", INDEPENDENT_SHARED_READER_PASSED)
                        folder, contents, prior_pair = verify_derived_receipt(shared, args.guest, prior_pair)
                        prior_derived.append((folder, contents))
                    derived = settings_run_anchors(raw.parent / "picker-adapter-library-tree-c402147a3b32", INDEPENDENT_DERIVED_PASSED)
                    folder, contents, prior_pair = verify_derived_receipt(derived, args.guest, prior_pair)
                    prior_derived.append((folder, contents))
                    cold = settings_run_anchors(raw.parent / "picker-adapter-library-tree-2cb71680ebd0", INDEPENDENT_COLD_PASSED)
                    granted = settings_run_anchors(raw.parent / "picker-adapter-library-tree-185be1bd3f81",
                                                  INDEPENDENT_GRANTS_RETAINED)
                    folder, contents, record, refused_pair = verify_independent_cold_handoff(granted, args.guest, prior_pair)
                    cold_artifact = json.loads(cold("artifacts.json"))
                    need(cold_artifact["guest"] == args.guest and cold_artifact["fixture"] == contents and
                         cold_artifact["independentRootsHandoff"] == INDEPENDENT_GRANTS_RETAINED and
                         json.loads(cold("outcomes.json")) == {"passed": [INDEPENDENT_COLD_CASE], "failed": [], "installedSha256": prior_pair} and
                         json.loads(cold("independent-roots-grants.json")) == {"fixture": folder, "state": "prior-inventory-restored"} and
                         read_results(cold("independent-roots-cold-instrumentation.txt"), (INDEPENDENT_COLD_CASE,)) ==
                         ([INDEPENDENT_COLD_CASE], []), "The exact predecessor did not prove cold read and grant restoration")
                    independent_protected = folder, contents, record
                    root = raw.parent / "picker-adapter-library-tree-ec1a12a0878f"
                elif independent_handoff:
                    need(previous == hashes, "Cold independent-root readback must not replace either APK")
                    granted = settings_run_anchors(root, INDEPENDENT_GRANTS_RETAINED)
                    folder, contents, record, refused_pair = verify_independent_cold_handoff(granted, args.guest, previous)
                    independent_retained = folder, contents, record
                    independent_claim = json.loads(granted("claim.json"))
                    root = raw.parent / "picker-adapter-library-tree-ec1a12a0878f"
                else:
                    need(previous[APP] == hashes[APP], "The chooser-only retry must not replace the app")
                    refused_pair = previous
                refusal = settings_run_anchors(root, INDEPENDENT_FIRST_PICKER_REFUSAL)
                prior_folder, prior_files, recovery_pair = verify_independent_picker_refusal(refusal, args.guest, refused_pair)
                independent_prior = prior_folder, prior_files
                if independent_claim is None:
                    independent_claim = json.loads(refusal("claim.json"))
                root = raw.parent / "picker-adapter-library-tree-c90ea22ee998"
            old = settings_run_anchors(root, PRE_MARKER_RECOVERY_PASSED)
            outcomes = json.loads(old("outcomes.json"))
            need(json.loads(old("artifacts.json"))["guest"] == args.guest and outcomes["installedSha256"] == recovery_pair and
                 outcomes["passed"] == [BACKUP_PRE_MARKER_RECOVERY_CASE] and not outcomes["failed"] and
                 read_results(old("backup-death-recovery-instrumentation.txt"), (BACKUP_PRE_MARKER_RECOVERY_CASE,)) ==
                 ([BACKUP_PRE_MARKER_RECOVERY_CASE], []), "The exact native recovery predecessor did not pass")
            if independent_claim is None:
                independent_claim = json.loads(old("claim.json"))
            completed, publication_claim, pinned_cold_baseline, protected_death_backup = protected_completed_backups(raw.parent, args.guest)
            protect_interrupted = interrupted_backup_preservation(raw.parent, old, args.guest, recovery_pair)
            capacity = settings_run_anchors(raw.parent / "picker-adapter-library-tree-417110df4323", CAPACITY_PASSED)
            refused_death_destinations.append(backup_death_control_destination(capacity, CAPACITY_CASE))
        if before_marker:
            parents = {Path(file).resolve().parent for file in args.previous}
            spend_path = raw.parent / f"settings-retry-spent-{death_authority}.json"
            need(len(parents) == 1, "Missing exact released pre-marker predecessor")
            predecessor = parents.pop()
            if pre_marker_handoff:
                need(re.fullmatch(r"[a-f0-9]{64}", pre_marker_handoff) and previous == hashes,
                     "The pre-marker handoff is read-only and cannot replace either APK")
                if pre_marker_handoff == PRE_MARKER_READ_TIMEOUT:
                    refusal = settings_run_anchors(predecessor, PRE_MARKER_READ_TIMEOUT)
                    writer_pin = json.loads(refusal("artifacts.json"))["backupPreMarkerHandoff"]
                    writer_path = raw.parent / "picker-adapter-library-tree-b0b27bd6debd"
                    handoff = settings_run_anchors(writer_path, writer_pin)
                    pre_marker_latest_claim = json.loads(refusal("claim.json"))
                else:
                    writer_pin = pre_marker_handoff
                    handoff = settings_run_anchors(predecessor, writer_pin)
                retained_pre_marker = verify_pre_marker_handoff(handoff, json.loads(spend_path.read_bytes()), args.guest, previous)
                pre_marker_claim = json.loads(handoff("claim.json"))
                death_operation = retained_pre_marker[2]
                old_path = raw.parent / "picker-adapter-library-tree-417110df4323"
                capacity_pair = json.loads(handoff("artifacts.json"))["previous"]
            else:
                need(not spend_path.exists(), "Pre-marker admission is already spent")
                old_path = predecessor
                capacity_pair = previous
            old = settings_run_anchors(old_path, CAPACITY_PASSED)
            need(json.loads(old("artifacts.json"))["guest"] == args.guest and
                 json.loads(old("outcomes.json")) == {"passed": [CAPACITY_CASE], "failed": [], "installedSha256": capacity_pair} and
                 read_results(old("provider-capacity-instrumentation.txt"), (CAPACITY_CASE,)) == ([CAPACITY_CASE], []),
                 "The exact native capacity predecessor did not pass")
            capacity_claim = json.loads(old("claim.json"))
            refused_death_destinations.append(backup_death_control_destination(old, CAPACITY_CASE))
            completed, publication_claim, pinned_cold_baseline, protected_death_backup = protected_completed_backups(raw.parent, args.guest)
            if pre_marker_latest_claim:
                verify_pre_marker_read_refusal(refusal, args.guest, previous, writer_pin,
                                               f"{protected_death_backup[0]}/objects/{synthetic_scan()[0]}")
        if capacity_case:
            parents = {Path(file).resolve().parent for file in args.previous}
            need(len(parents) == 1, "Require the exact released pair from the cold ancestry run")
            old = settings_run_anchors(parents.pop(), ANCESTRY_COLD_PASSED)
            need(json.loads(old("artifacts.json"))["guest"] == args.guest and
                 json.loads(old("outcomes.json")) == {"passed": [ANCESTRY_COLD_CASE], "failed": [], "installedSha256": previous} and
                 read_results(old("tree-ancestry-cold-instrumentation.txt"), (ANCESTRY_COLD_CASE,)) == ([ANCESTRY_COLD_CASE], []),
                 "The capacity probe must use the exact released app guest and predecessor pair")
            capacity_claim = json.loads(old("claim.json"))
            refused_death_destinations.append(backup_death_control_destination(old, ANCESTRY_COLD_CASE))
        if ancestry_cases:
            parents = {Path(file).resolve().parent for file in args.previous}
            need(len(parents) == 1 and previous[APP] == hashes[APP],
                 "Require the exact released app pair for the ancestry continuation")
            predecessor = parents.pop()
            if ancestry_resume:
                need(previous == hashes, "Cold ancestry handoff must not change either APK")
                handoff = settings_run_anchors(predecessor, ancestry_resume)
                retained_ancestry = verify_ancestry_cold_handoff(handoff, args.guest, previous)
                prior = raw.parent / "picker-adapter-library-tree-8e93d48f6993"
            else:
                need(previous[TEST] != hashes[TEST], "Require changed instrumentation for a new ancestry fixture")
                prior = predecessor
            old = settings_run_anchors(prior, ANCESTRY_EXISTING_GRANT_REFUSAL)
            if not ancestry_resume:
                verify_ancestry_grant_refusal(old, args.guest, previous, before_picker=True)
            refused_death_destinations.append(backup_death_control_destination(old, ANCESTRY_GRANT_CASE))
            finished = settings_run_anchors(raw.parent / "picker-adapter-library-tree-d41f13a3e0aa", ANCESTRY_FINISHED_GRANT_REFUSAL)
            refused_death_destinations.append(backup_death_control_destination(finished, ANCESTRY_CASE))
            first = settings_run_anchors(raw.parent / "picker-adapter-library-tree-62c66f5beb8e", ANCESTRY_GRANT_REFUSAL)
            refused_death_destinations.append(backup_death_control_destination(first, ANCESTRY_CASE))
        if (death_operation and not before_marker) or death_receipt:
            parents = {Path(file).resolve().parent for file in args.previous}
            need(len(parents) == 1 and previous[APP] == hashes[APP], "Require the exact retained cold recovery pair")
            predecessor = parents.pop()
            cold_run = (raw.parent / "picker-adapter-library-tree-bb9159f6e027" if args.backup_death_retry or death_receipt else predecessor)
            cold_anchor = settings_run_anchors(cold_run, SETTINGS_COLD_MANIFEST)
            cold_outcome = json.loads(cold_anchor("outcomes.json"))
            need(cold_outcome == {"passed": [SETTINGS_RECOVERY_CASE], "failed": [],
                                  "installedSha256": cold_outcome["installedSha256"]} and
                 cold_outcome["installedSha256"][APP] == hashes[APP] and
                 (args.backup_death_retry or death_receipt or cold_outcome["installedSha256"] == previous),
                 "The original cold recovery evidence did not pass on the retained pair")
            pinned_cold_baseline = json.loads(cold_anchor("recovery-after.json"))
            need(json.loads(cold_anchor("recovery-before.json")) == pinned_cold_baseline,
                 "The pinned ordinary backup changed during cold recovery")
            need(death_receipt or not (raw.parent / f"settings-retry-spent-{death_authority}.json").exists(),
                 "This isolated backup death authorization is already spent")
            if death_receipt:
                need(hashes == previous, "Receipt-only recovery must not update either APK")
                old = settings_run_anchors(predecessor, death_receipt)
                artifacts = json.loads(old("artifacts.json"))
                attempt = json.loads(old("backup-death-attempt.json"))
                need(artifacts["guest"] == args.guest and artifacts["previous"] == previous and
                     {p: artifacts["proof"][p]["sha256"] for p in previous} == previous and
                     re.fullmatch(UUID_TEXT, attempt["operation"]) and attempt["operation"] == artifacts["backupDeliveryDeath"] and
                     artifacts["backupDeathRetry"] == BACKUP_DIRECT_CONTROL_PASS,
                     "The previous process death does not match the exact retained guest, pair and spend")
                destination, inventory = backup_death_control_destination(old, BACKUP_DEATH_CASE)
                spent = json.loads((raw.parent / f"settings-retry-spent-{BACKUP_DIRECT_CONTROL_PASS}.json").read_bytes())
                need(attempt["destination"] == destination.rsplit("/", 1)[1] and spent == {
                    "operation": attempt["operation"], "destination": destination, "kind": "single-delivery-death"},
                     "The previous process-death destination does not match the spent authorization")
                checkpoint = read_backup_delivery_death(old("backup-death-instrumentation.txt"), attempt["operation"])
                pid_results = [call for line in old("commands.jsonl").splitlines() if
                               (call := json.loads(line))["argv"][-4:] == ["shell", "pidof", APP, TEST]]
                need(len(pid_results) == 3 and all(call.get("exit") == 1 and not call["stdout"].strip() for call in pid_results[:2]) and
                     pid_results[-1].get("exit") == 0 and re.fullmatch(r"[1-9][0-9]{0,8}", pid_results[-1]["stdout"].strip()) and
                     checkpoint[0] != pid_results[-1]["stdout"].strip(),
                     "No verified post-checkpoint refusal with a different process")
                retained_death = destination, inventory, attempt["operation"], checkpoint
            if args.backup_death_retry:
                need(hashes == previous, "Retry requires the same app and test APKs as the direct no-write controls")
                control = settings_run_anchors(predecessor, BACKUP_DIRECT_CONTROL_PASS)
                verify_backup_death_control(control, args.guest, previous)
                refused_death_destinations.append(backup_death_control_destination(control, BACKUP_DEATH_PICKER_CASE))
                manual = settings_run_anchors(raw.parent / "picker-adapter-library-tree-8892e54640f8", BACKUP_MANUAL_CONTROL_FAILURE)
                refused_death_destinations.append(backup_death_control_destination(manual, BACKUP_DEATH_PICKER_CASE))
                prior_spent = json.loads((raw.parent / f"settings-retry-spent-{SETTINGS_COLD_MANIFEST}.json").read_bytes())
                failed_anchor = settings_run_anchors(raw.parent / "picker-adapter-library-tree-9649cfde8d90", BACKUP_DEATH_PICKER_FAILURE)
                refused, refused_death_private = backup_death_failed_destination(failed_anchor, prior_spent, args.guest, hashes[APP])
                refused_death_destinations.append(refused)
            original_run = raw.parent / "picker-adapter-library-tree-e3a9881e2bdd"
            pub_anchor = settings_run_anchors(original_run, SETTINGS_COMPLETED_MANIFEST)
            pub_pair = json.loads(pub_anchor("outcomes.json"))["installedSha256"]
            completed, publication_claim = settings_completed_destination(original_run, SETTINGS_COMPLETED_MANIFEST, args.guest, pub_pair)
        if death_picker_case:
            parents = {Path(file).resolve().parent for file in args.previous}
            need(len(parents) == 1 and previous[APP] == hashes[APP], "Require the exact retained failed navigation-control pair")
            manual_anchor = settings_run_anchors(parents.pop(), BACKUP_MANUAL_CONTROL_FAILURE)
            manual = json.loads(manual_anchor("artifacts.json"))
            need(manual["guest"] == args.guest and json.loads(manual_anchor("outcomes.json")) ==
                 {"passed": [], "failed": [BACKUP_DEATH_PICKER_CASE], "installedSha256": previous},
                 "The retained manual navigation control is not the exact installed predecessor")
            refused_death_destinations.append(backup_death_control_destination(manual_anchor, BACKUP_DEATH_PICKER_CASE))
            failed_anchor = settings_run_anchors(raw.parent / "picker-adapter-library-tree-9649cfde8d90", BACKUP_DEATH_PICKER_FAILURE)
            failed = json.loads(failed_anchor("artifacts.json"))
            attempted = json.loads(failed_anchor("backup-death-attempt.json"))
            need(failed["guest"] == args.guest and
                 failed["proof"][APP]["sha256"] == hashes[APP] and
                 re.fullmatch(r"PristinePage-tree-[a-f0-9]{12}", attempted["destination"]) and
                 read_results(failed_anchor("backup-death-instrumentation.txt"), (BACKUP_DEATH_CASE,)) == ([], [BACKUP_DEATH_CASE]),
                 "The retained death attempt was not the exact failed chooser invocation")
            refused_death_destinations.append((f"/sdcard/Documents/{attempted['destination']}", failed["fixture"]))
        if args.settings_retry:
            parents = {Path(file).resolve().parent for file in args.previous}
            need(len(parents) == 1, "Settings cancel predecessor APKs must share the exact receipt")
            need(previous[APP] == hashes[APP], "Settings retry must use the byte-identical app from the cancel control")
            verify_settings_retry_evidence(parents.pop(), args.settings_retry, args.guest, previous)
            pair = args.settings_prior_failure
            seen = set()
            while pair is not None:
                old_run, old_sha = pair
                need(re.fullmatch(r"picker-adapter-library-tree-[a-f0-9]{12}", old_run) and
                     re.fullmatch(r"[a-f0-9]{64}", old_sha) and old_run not in seen and len(seen) < 4,
                     "Invalid retained Settings witness chain")
                seen.add(old_run)
                prior = (raw.parent / old_run).resolve()
                need(prior.parent == raw.parent.resolve() and prior.name == old_run, "Earlier witness is not a local retained receipt")
                destination, pair, navigation_only = settings_failed_destination(prior, old_sha, args.guest, hashes[APP])
                prior_destinations.append(destination)
                prior_navigation_only = prior_navigation_only or navigation_only
    retained = {}
    for package, path in built.items():
        saved = raw / f"{package}.apk"
        retain_apk(path, saved, hashes[package])
        retained[package] = saved
    fixture = raw / "synthetic-library"
    if apply_retry:
        fixture = retained_fixture_path
    without_generic_fixture = args.ocr_activation or recovery_case or death_receipt or settings_open
    files = (selected_death_retained[2] if selected_death_retained else independent_retained[1] if independent_retained else retained_pre_marker[1] if pre_marker_handoff else retained_ancestry[1] if ancestry_resume else {} if without_generic_fixture
              else make_fixture(fixture, with_scan=True))
    original = None if without_generic_fixture else synthetic_scan()[0]
    if original:
        need(files.get(f"objects/{original}") == original, "The populated Files fixture lacks its exact original")
    alternate_fixture = raw / "synthetic-incoming"
    received = selected_death_retained[3] if selected_death_retained else make_fixture(alternate_fixture, with_scan=True, alternate_scan=True) if selected_append else None
    missing, missing_bytes = (None, None)
    if selected_append:
        missing, payload, _ = synthetic_scan(alternate=True)
        missing_bytes = len(payload)
        need(f"objects/{missing}" not in files and received[f"objects/{missing}"] == missing,
             "The selected append fixture must have one exact missing original")
    (raw / f"{prefix}-artifacts.json").write_text(
        json.dumps(dict(proof=proof, source=args.commit, fixture=files, previous=previous, guest=args.guest,
                        settingsCancel=args.settings_retry, settingsPriorFailure=args.settings_prior_failure,
                         settingsCompleted=args.settings_recover, mainSettingsOpen=bool(settings_open),
                         mainSettingsOpenRetry=retry_open, mainSettingsApply=apply_open,
                         mainSettingsApplyCold=SETTINGS_APPLY_COLD_MANIFEST if apply_open else None,
                         mainSettingsApplyRetry=apply_retry, backupDeliveryDeath=death_operation,
                        backupDeathRetry=args.backup_death_retry, backupDeathReceiptOnly=death_receipt,
                        treeAncestryHandoff=ancestry_resume, backupPreMarker=before_marker,
                        backupPreMarkerHandoff=pre_marker_handoff, independentRoots=bool(independent_cases),
                        independentRootsRetry=args.independent_roots_retry, independentRootsHandoff=independent_handoff,
                         independentRootsDerived=independent_derived, selectedRootAppend=append_operation, selectedRepeat=repeat_operation,
                          selectedDeath=selected_death, selectedDeathReadOnly=bool(selected_death_retained), selectedRecipe=selected_recipe,
                          selectedRecipeBootRetry=bool(recipe_boot_retry), selectedRecipeFresh=selected_recipe and args.fresh,
                            selectedBoundRecipe=bound_recipe, selectedAdvancedRecipe=advanced_recipe, advancedInterveningRelease=advanced_release,
                         appendInterveningRelease=append_release, appendHostRecovery=append_host_recovery, incomingFixture=received)),
        encoding="utf-8",
    )
    ns = load_allocator(ROOT, args.guest, raw, "pristinepage-tree-" + os.environ["OPENCODE_SESSION_ID"])

    def admit_independent(record):
        if open_retry:
            claim, _ = open_retry
            run_name = (SETTINGS_APPLY_NAVIGATION_RUN if apply_retry else SETTINGS_APPLY_COLD_RUN) if apply_open else SETTINGS_OPEN_REFUSALS[retry_open][0]
            manifest = raw.parent / run_name / f"{run_name}-final-manifest.json"
            need(record["generation"] == claim["generation"] and record["shutdown_processes"] == claim["runtime_processes"] and
                 Path(record["runtime_evidence"]).resolve() == manifest.resolve(),
                 "The Settings Open retry is not the immediately released navigation attempt")
        elif reuse_empty_settings:
            verify_canceled_settings_open_release(record, raw.parent / SETTINGS_OPEN_CANCELED_RUN)
        elif advanced_recipe and bound_release:
            verify_advanced_recipe_release(recipe_baseline, record, *bound_release, advanced_release)
        elif bound_release:
            verify_bound_recipe_release(recipe_baseline, record, *bound_release)
        elif recipe_baseline:
            verify_released_selected_repeat_guest(recipe_boot_retry or recipe_baseline, record)
        elif append_release:
            verify_released_append_guest(independent_claim, record, append_release)
        elif selected_repeat or selected_death:
            verify_released_selected_repeat_guest(independent_claim, record)
        else:
            verify_released_independent_guest(independent_claim, record)

    class FolderRun(run_type(ns, purpose="pristinepage-library-app-tree", operation="PristinePage Files tree",
                             fresh_disk_floor_gib=16, add_statuses=(0, 1, 2, 3),
                               admit_released=admit_independent if independent_claim or recipe_baseline or reuse_empty_settings or open_retry else None,
                              reassign_released=bool(append_release or advanced_release))):
        def process(self, pid):
            return inspect_prior_pid(super().process, pid)

    run = FolderRun(prefix, None, 0)
    pre_marker_outcome = None
    pre_marker_preservation = ()
    independent_outcome = None
    independent_preservation = ()
    recipe_outcome = None
    recipe_preservation = ()
    check_prior_apply_fixture = None
    print(f"Runtime evidence: {raw.relative_to(ROOT)}", flush=True)
    try:
        wait_for_allocator(run, lambda: run.prepare(args.fresh, None, args.fresh), before_claim=True)
        recheck_target(run, ns)
        if selected_recipe or settings_open or default_empty_move:
            need(run.owned()["api"] == 28, "This Files witness requires API 28")
        if recipe_baseline:
            current = run.owned()
            verify_completed_guest(recipe_baseline, current)
            expected_release = advanced_release[-1] if advanced_release else (recipe_boot_retry or recipe_baseline)["generation"]
            need(current["ownership_history"][-1]["generation"] == expected_release,
                 "The selected edit does not follow its exact verified release")
        if capacity_claim:
            verify_completed_guest(capacity_claim, run.owned())
        if independent_claim:
            current = run.owned()
            verify_completed_guest(independent_claim, current)
            need(current["ownership_history"][-1]["generation"] == (append_release or independent_claim["generation"]),
                 "The independent-roots predecessor is no longer the guest's immediately preceding claim")
        if pre_marker_claim:
            current = run.owned()
            verify_completed_guest(pre_marker_claim, current)
            if pre_marker_latest_claim:
                verify_completed_guest(pre_marker_latest_claim, current)
            latest = pre_marker_latest_claim or pre_marker_claim
            need(current["ownership_history"][-1]["generation"] == latest["generation"],
                 "Read-only pre-marker handoff is no longer the immediately preceding run; refusing another cold launch")
        target = [ns["ADB"], "-s", run.serial]

        def adb_once(*argv, **options):
            return run.command([*target, *argv], **options)

        def adb(*argv, **options):
            return retry_pre_marker_checksum(adb_once, *argv, **options) if pre_marker_handoff else adb_once(*argv, **options)

        def check_protected_death_backup():
            prior_target, prior_fixture, prior_generation, prior_op, prior_baseline = protected_death_backup
            name = f"PristinePage-backup-{prior_generation}"
            path = f"{prior_target}/{name}"
            marker = adb("shell", "cat", f"{path}/generations/{prior_generation}.complete")
            isolated = f"files/library-export-source-{prior_op}"
            current = settings_private_baseline(adb, f"{isolated}/files")
            need(current == prior_baseline, "The earlier interrupted-delivery private backup changed")
            verify_backup_death_intent(adb, isolated, prior_op, prior_target.rsplit("/", 1)[1], marker, current)
            verify_unchanged_settings_destination(adb, prior_target, prior_fixture, backup_name=name)
            verify_closed_backup(adb, path, prior_generation, marker)

        present = set(adb("shell", "pm", "list", "packages", APP).splitlines())
        expected = set() if absent_before_install else {f"package:{p}" for p in built}
        need(present == expected, "The exact expected package set did not match; nothing was replaced")
        installed = {p: run.installed_hash(p) if f"package:{p}" in present else None for p in built}
        if recipe_baseline:
            need(installed == previous, "The selected edit predecessor APK pair was not installed")
        elif open_retry:
            need(installed == previous, "The exact Settings Open predecessor APK pair was not installed")
            require_cold_backup_app(adb)
            _, old_fixture = open_retry
            def require_starting_grants():
                observed = read_app_persisted_grants(adb)
                if apply_open:
                    require_settings_apply_grants(observed, expected_apply_grants, old_fixture["folder"])
                else:
                    need(not observed, "The navigation refusal left a retained grant")
            require_starting_grants()
            def read_default_pointer():
                path = "files/library-settings"
                def private(*argv):
                    return adb("shell", "run-as", APP, *argv)
                pointer = read_selected_history_record(private, f"{path}/active-library", 320)
                if apply_open:
                    origin = read_selected_history_record(private, f"{path}/default-origin", 320)
                    if apply_retry:
                        need(sha256(pointer.encode("ascii")).hexdigest() == expected_pointer_sha, "The refused Apply pointer changed")
                    return require_returned_settings_pointer(pointer, origin, 3)
                require_initial_settings_pointer(pointer, private("ls", "-A", "-1", path).splitlines())
                return pointer
            initial_pointer = read_default_pointer()
            def verify_prior_settings_fixture():
                recheck_target(run, ns)
                verify_unchanged_settings_destination(adb, f"/sdcard/Documents/{old_fixture['folder']}", old_fixture["inventory"])
            verify_prior_settings_fixture()
            if apply_open:
                def require_unspent_settings_apply():
                    def entries(path):
                        return adb("shell", "run-as", APP, "ls", "-A", "-1", path).splitlines()
                    require_settings_apply_private_absence(entries("files"), entries("files/library-settings"),
                                                           retained_apply_fixture["folder"] if apply_retry else None)
                require_unspent_settings_apply()
                check_prior_apply_fixture = verify_prior_settings_fixture
            if apply_retry:
                verify_unchanged_settings_destination(adb, f"/sdcard/Documents/{retained_apply_fixture['folder']}", retained_apply_fixture["inventory"])
        elif independent_derived:
            verify_independent_derived_installed(installed, previous)
        elif not absent_before_install:
            check_installed_pair(installed, previous, hashes)
        run.save(run.path("installed-before.json"), installed, durable=True)
        if bound_baseline:
            require_cold_backup_app(adb)
            def check_bound_predecessor():
                recheck_target(run, ns)
                need(not read_app_persisted_grants(adb) and "library-settings" not in recipe_private_scopes(adb),
                     "The bound recipe fixture changed the ordinary active binding or persisted grants")
                preserve_detached_recipe(adb, *bound_baseline)
                if advanced_baseline:
                    prior_files, prior_attempt, proof, read_prior = advanced_baseline
                    observed = read_prior(run, adb, ns, prior_files, prior_attempt, (proof["catalogBytes"], proof["catalogSha256"]))
                    need(observed == {key: proof[key] for key in observed}, "The retained bound receipt or staged evidence changed")
            check_bound_predecessor()
            recipe_preservation = (check_bound_predecessor,)
        elif recipe_baseline:
            old_folder, old_operation, old_files, old_incoming, _ = recipe_interrupted
            require_cold_backup_app(adb)
            repeat, legacy, expected = recipe_retained
            repeat_folder, repeat_files, repeat_incoming, repeat_records, _ = repeat
            repeat_operations = [row["generation"] for row in repeat_records]
            def check_recipe_retention():
                recheck_target(run, ns)
                grants = read_app_persisted_grants(adb)
                grant_digest = {"quantity": len(grants), "sha256": sha256(json.dumps(grants).encode("utf8")).hexdigest()}
                # Both preflight and teardown check retained state; package replacement is separately authorized for the run.
                require_selected_recipe_predecessor(installed, previous, settings_private_baseline(adb), expected["recovery-before"],
                                                    grant_digest, expected["repeat-prior-grants"])
                observed = observe_selected_history(adb, old_folder, old_files, old_incoming,
                                                    f"library-selected-death-{old_operation}", [old_operation])
                need(json.loads(json.dumps(observed)) == recipe_interrupted_expected, "The earlier interrupted append evidence changed")
                need(observe_legacy_selected_append(adb, legacy) == expected["legacy-selected-append-private"],
                     "The earlier selected append evidence changed")
                observed_repeat = observe_selected_history(adb, repeat_folder, repeat_files, repeat_incoming,
                    f"library-selected-repeat-{repeat_operations[0]}", repeat_operations)
                need(json.loads(json.dumps(observed_repeat)) == expected["protected-selected-repeat"], "The earlier repeat evidence changed")
            check_recipe_retention()
            recipe_preservation = (check_recipe_retention,)
        if independent_cases and not selected_death_retained:
            require_cold_backup_app(adb)
        def require_fresh_append_scope():
            private = adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines()
            name = (f"library-selected-death-{append_operation}" if selected_death else
                    f"library-selected-repeat-{append_operation}" if selected_repeat else "library-selected-merge-v1")
            need(name not in private, "A retained selected append must never be repeated")

        if selected_append and not selected_death_retained:
            require_fresh_append_scope()
        if completed:
            verify_completed_guest(publication_claim, run.owned())
            if selected_death_retained:
                require_selected_cold_process(adb, selected_death_retained[4][0])
            else:
                require_cold_backup_app(adb)
            verify_completed_destination(adb, *completed)
            baseline = settings_private_baseline(adb)
            need(not (death_operation or death_receipt or independent_cases) or baseline == pinned_cold_baseline,
                 "The retained ordinary private backup no longer matches its pinned cold baseline")
            run.save(run.path("recovery-before.json"), baseline, durable=True)
        if protected_death_backup:
            check_protected_death_backup()
        for refused in refused_death_destinations:
            verify_unchanged_settings_destination(adb, *refused)
        if refused_death_private:
            need(refused_death_private not in adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines(),
                 "A prior death attempt has private data; no new publication")
        if before_marker or independent_cases:
            def check_ordinary():
                recheck_target(run, ns)
                verify_completed_destination(adb, *completed)
                need(settings_private_baseline(adb) == baseline, "The retained ordinary backup attempt changed")

            def check_prior_death():
                recheck_target(run, ns)
                check_protected_death_backup()

            def check_capacity_fixture():
                recheck_target(run, ns)
                for refused in refused_death_destinations:
                    verify_unchanged_settings_destination(adb, *refused)

            # Cover APK replacement and fixture staging as well as the writer and the cold reader.
            checks = (check_ordinary, check_prior_death, check_capacity_fixture)
            if independent_cases:
                def check_interrupted():
                    recheck_target(run, ns)
                    protect_interrupted(adb)
                check_interrupted()
                independent_preservation = (*checks, check_interrupted)
                if prior_successful_append:
                    grants_before = read_app_persisted_grants(adb)
                    grant_record = {
                        "quantity": len(grants_before),
                        "sha256": sha256(json.dumps(grants_before).encode("utf8")).hexdigest(),
                    }
                    run.save(run.path("repeat-prior-grants.json"), grant_record, durable=True)
                    def check_prior_grants():
                        recheck_target(run, ns)
                        require_same_repeat_grants(grants_before, read_app_persisted_grants(adb))
                    independent_preservation = (*independent_preservation, check_prior_grants)
                    protected_append = observe_legacy_selected_append(adb, prior_successful_append)
                    run.save(run.path("legacy-selected-append-private.json"), protected_append, durable=True)
                    def check_prior_successful_append():
                        recheck_target(run, ns)
                        need(observe_legacy_selected_append(adb, prior_successful_append) == protected_append,
                             "The earlier successful selected append changed")
                    independent_preservation = (*independent_preservation, check_prior_successful_append)
                if prior_successful_repeat:
                    prior_folder, prior_files, prior_incoming, expected, anchors = prior_successful_repeat
                    operations = [row["generation"] for row in expected]
                    def observe_prior_repeat():
                        recheck_target(run, ns)
                        return observe_selected_history(adb, prior_folder, prior_files, prior_incoming,
                                                        f"library-selected-repeat-{operations[0]}", operations)
                    protected_repeat = observe_prior_repeat()
                    need(protected_repeat[0] == expected, "The two earlier successful selected receipts changed")
                    require_selected_death_prior_evidence(anchors, grant_record, protected_append, protected_repeat)
                    run.save(run.path("protected-selected-repeat.json"), protected_repeat, durable=True)
                    def check_prior_repeat():
                        need(observe_prior_repeat() == protected_repeat, "The earlier successful selected history changed")
                    independent_preservation = (*independent_preservation, check_prior_repeat)
                if independent_prior:
                    def check_prior_picker():
                        recheck_target(run, ns)
                        prior_folder, inventory = independent_prior
                        root = f"/sdcard/Documents/{prior_folder}"
                        need(adb("shell", "ls", "-A", "-1", root).splitlines() == sorted(INDEPENDENT_CHILDREN),
                             "The refused earlier independent fixture changed")
                        for name in INDEPENDENT_CHILDREN:
                            verify_unchanged_settings_destination(adb, f"{root}/{name}", inventory)
                        need(f"independent-ancestry-grants-{prior_folder}" not in
                             adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines(),
                             "The refused earlier chooser unexpectedly created a grant handoff")
                    check_prior_picker()
                    independent_preservation = (*independent_preservation, check_prior_picker)
                if independent_protected:
                    def check_prior_cold():
                        recheck_target(run, ns)
                        prior_folder, inventory, record = independent_protected
                        root = f"/sdcard/Documents/{prior_folder}"
                        children = independent_fixture_children(prior_folder)
                        need(adb("shell", "ls", "-A", "-1", root).splitlines() == sorted(children),
                             "The verified earlier independent fixture changed")
                        for name in children:
                            verify_unchanged_settings_destination(adb, f"{root}/{name}", inventory)
                        need(adb("shell", "run-as", APP, "cat", f"files/independent-ancestry-grants-{prior_folder}") == record,
                             "The earlier independent fixture record changed")
                    check_prior_cold()
                    independent_preservation = (*independent_preservation, check_prior_cold)
                if prior_derived:
                    def check_prior_derived():
                        recheck_target(run, ns)
                        private = adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines()
                        for prior_folder, inventory in prior_derived:
                            root = f"/sdcard/Documents/{prior_folder}"
                            children = independent_fixture_children(prior_folder)
                            need(adb("shell", "ls", "-A", "-1", root).splitlines() == sorted(children),
                                 "A previous derived roots fixture changed")
                            for name in children:
                                verify_unchanged_settings_destination(adb, f"{root}/{name}", inventory)
                            need(f"independent-ancestry-grants-{prior_folder}" not in private,
                                 "A previous derived roots fixture unexpectedly retained a grant handoff")
                    check_prior_derived()
                    independent_preservation = (*independent_preservation, check_prior_derived)
                if failed_append_fixture:
                    def check_failed_append():
                        recheck_target(run, ns)
                        prior_folder, left, right = failed_append_fixture
                        parent = f"/sdcard/Documents/{prior_folder}"
                        children = independent_fixture_children(prior_folder)
                        need(adb("shell", "ls", "-A", "-1", parent).splitlines() == sorted(children),
                             "The refused selected append parent changed")
                        for name, inventory in zip(children, (left, right)):
                            verify_unchanged_settings_destination(adb, f"{parent}/{name}", inventory)
                    check_failed_append()
                    independent_preservation = (*independent_preservation, check_failed_append)
            else:
                pre_marker_preservation = checks
        for p, path in retained.items():
            flags = None if selected_death_retained else install_flags(p, installed[p], hashes[p], previous.get(TEST), previous.get(APP))
            if flags is not None:
                need(sha(path) == hashes[p], "Candidate changed before installation")
                result = adb("install", *flags, "--no-streaming", path, timeout=130)
                need(result.strip().splitlines()[-1:] == ["Success"], "APK installation did not acknowledge success")
            need(run.installed_hash(p) == hashes[p], "Installed APK differs from the admitted candidate")
        need(adb("shell", "pm", "list", "instrumentation", APP).splitlines() ==
             [f"instrumentation:{RUNNER} (target={APP})"], "The instrumentation registry differs")
        if default_empty_move:
            return exercise_default_empty_move(run, adb, ns, fixture, files, hashes)
        if settings_open:
            require_cold_backup_app(adb)
            if open_retry:
                require_starting_grants()
            else:
                need(not read_app_persisted_grants(adb), "The MainActivity graph must not have a persisted grant")
            fingerprint = adb("shell", "getprop", "ro.build.fingerprint").strip()
            need(re.fullmatch(r"[A-Za-z0-9_.+:/,-]{12,256}", fingerprint), "Missing exact Android build fingerprint")
            policy = f"android-imagedecoder-v2/api28/{sha256(fingerprint.encode()).hexdigest()[:16]}/srgb-straight-white-exif-v1"
            if open_retry:
                need(read_default_pointer() == initial_pointer, "The Default pointer changed during APK replacement")
                need(policy == old_fixture["conversion"], "The retained scan no longer matches the native conversion")
            if apply_open:
                require_unspent_settings_apply()
            if retry_open or apply_retry:
                source = retained_apply_fixture if apply_retry else old_fixture
                folder, inventory = source["folder"], source["inventory"]
            else:
                if not apply_open:
                    need("library-settings" not in recipe_private_scopes(adb), "The fresh MainActivity graph already has an active pointer")
                inventory = make_fixture(fixture, with_scan=True, conversion=policy)
                folder = "PristinePage-tree-" + uuid.uuid4().hex[:12]
            destination = f"/sdcard/Documents/{folder}"
            run.save(run.path("settings-open-fixture.json"), dict(folder=folder, inventory=inventory, conversion=policy), durable=True)
            if not retry_open and not apply_retry:
                adb("shell", "mkdir", "-p", "/sdcard/Documents")
                stage_synthetic_files(adb, fixture, destination, inventory)
            verify_unchanged_settings_destination(adb, destination, inventory)
            recheck_target(run, ns)
            if apply_open:
                check_prior_apply_fixture()
            if retry_open or apply_open:
                spend_settings_retry(raw.parent, retry_open or apply_retry or apply_open, dict(guest=args.guest, candidate=prefix, destination=folder))
            prior_folder_arg = ("-e", "librarySettingsPriorFolder", old_fixture["folder"]) if apply_open else ()
            restore_hidden_arg = ("-e", "librarySettingsRestoreHidden", "true") if apply_retry else ()
            junit_terminated = False
            try:
                output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", settings_open,
                             "-e", "libraryFixtureFolder", folder, "-e", "librarySettingsOpenFixture", "apply" if apply_open else "fresh",
                             *prior_folder_arg, *restore_hidden_arg, RUNNER, timeout=260)
                run.path("instrumentation.txt").write_text(output, encoding="utf-8")
                passed, failed = read_results(output, (settings_open,))
                junit_terminated = True
                run.save(run.path("junit-outcomes.json" if apply_open else "outcomes.json"),
                         dict(passed=passed, failed=failed, installedSha256=hashes), durable=True)
            finally:
                if apply_open:
                    active_failure = sys.exc_info()[1]
                    def predecessor_unchanged():
                        for leaf, digest in inventory.items():
                            path = f"{destination}/{leaf}"
                            need(adb("shell", "sha256sum", path).split() == [digest, path], "The foreground edit changed a predecessor file")
                        return True
                    def pointer_proof():
                        pointer = read_selected_history_record(lambda *argv: adb("shell", "run-as", APP, *argv),
                                                               "files/library-settings/active-library", 320)
                        return dict(sha256=sha256(pointer.encode("ascii")).hexdigest(), activation=pointer.splitlines()[2])
                    def grant_proof():
                        observed = read_app_persisted_grants(adb)
                        return dict(count=len(observed), priorUnchanged=observed == expected_apply_grants)
                    def check(observe):
                        recheck_target(run, ns)
                        return observe()
                    observations = {
                        "pointer": pointer_proof,
                        "generationMarkers": lambda: adb("shell", "ls", "-A", "-1", f"{destination}/generations").splitlines(),
                        "grants": grant_proof,
                        "predecessorFilesUnchanged": predecessor_unchanged,
                    }
                    boundary = collect_settings_apply_boundary(junit_terminated, {
                        name: (lambda observe=observe: check(observe)) for name, observe in observations.items()
                    })
                    try:
                        run.save(run.path("settings-apply-boundary.json"), boundary, durable=True)
                    except Exception as evidence_failure:
                        if active_failure is None:
                            raise
                        active_failure.add_note(f"Apply boundary retention failed: {type(evidence_failure).__name__}")
                else:
                    recheck_target(run, ns)
                    verify_unchanged_settings_destination(adb, destination, inventory)
                    grants = read_app_persisted_grants(adb)
                    run.save(run.path("preservation.json"), dict(externalFixtureUnchanged=True, persistedGrantCount=len(grants)), durable=True)
            if apply_open:
                need(failed or (not boundary["observationErrors"] and boundary["grants"]["priorUnchanged"]),
                     "The successful JUnit journey did not verify the starting grant inventory and predecessor files")
            else:
                need(failed or not grants, "The successful journey did not restore the starting grant inventory")
            if apply_open and not failed:
                verify_settings_apply_destination(run, adb, destination, fixture, inventory, initial_pointer)
                check_prior_apply_fixture()
                run.save(run.path("outcomes.json"),
                         dict(passed=passed, failed=[], readOnlyFixtureUnchanged=True, installedSha256=hashes), durable=True)
                check_prior_apply_fixture = None
            print(f"MainActivity Settings {'Apply' if apply_open else 'Open'}: {len(passed)} passed, {len(failed)} failed.", flush=True)
            return bool(failed)
        if selected_recipe:
            if args.fresh:
                def check_fresh_recipe_grants():
                    recheck_target(run, ns)
                    need(not read_app_persisted_grants(adb), "The fresh selected edit left a persisted grant")
                check_fresh_recipe_grants()
                recipe_preservation = (check_fresh_recipe_grants,)
            recipe_outcome = exercise_selected_recipe_edit(run, adb, ns, raw, fixture, files, hashes, fresh=args.fresh, bound=bound_recipe,
                                                           advanced=advanced_recipe)
            return bool(recipe_outcome["failed"])
        if death_receipt:
            recheck_target(run, ns)
            try:
                destination, inventory, operation, checkpoint = retained_death
                return complete_backup_delivery_death(run, adb, ns, raw, destination, inventory, operation, hashes, checkpoint)
            finally:
                recheck_target(run, ns)
                verify_completed_destination(adb, *completed)
                need(settings_private_baseline(adb) == baseline, "The retained ordinary backup attempt changed")
        if recovery_case:
            recheck_target(run, ns)
            need(settings_private_baseline(adb) == baseline and not adb("shell", "pidof", APP, TEST, allowed=(0, 1)).strip(),
                 "The prelaunch backup journal or cold process state changed")
            parent, folder = completed[0].rsplit("/", 2)[1:]
            try:
                output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", recovery_case,
                             "-e", "settingsCompletedFolder", folder, "-e", "settingsCompletedParent", parent,
                             "-e", "settingsCompletedOperation", baseline["operation"], RUNNER, timeout=100)
                run.path("instrumentation.txt").write_text(output, encoding="utf-8")
            finally:
                # Read back even after a malformed runner response or timeout, but only on the verified target.
                recheck_target(run, ns)
                verify_completed_destination(adb, *completed)
                after = settings_private_baseline(adb)
                run.save(run.path("recovery-after.json"), after, durable=True)
                need(after == baseline, "Cold recovery changed the private backup journal or active pointer")
            passed, failed = read_results(output, (recovery_case,))
            run.save(run.path("outcomes.json"), {"passed": passed, "failed": failed, "installedSha256": hashes}, durable=True)
            print(f"Cold Settings receipt recovery: {len(passed)} passed, {len(failed)} failed.", flush=True)
            return bool(failed)
        if args.ocr_activation:
            recheck_target(run, ns)
            outcomes = []
            for label, cases, deadline in (("transport", OCR_ACTIVATION_CASES, 150),
                                           ("rediscovery", (OCR_REDISCOVERY_CASE,), 230),
                                           ("save-edit", (OCR_SAVE_CASE,), 540)):
                output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", ",".join(cases), RUNNER, timeout=deadline)
                run.path(f"ocr-{label}-instrumentation.txt").write_text(output, encoding="utf-8")
                passed, failed = read_results(output, cases)
                outcomes.append({"batch": label, "passed": passed, "failed": failed})
                if failed:
                    break
            run.save(run.path("outcomes.json"), {"batches": outcomes, "installedSha256": hashes}, durable=True)
            for result in outcomes:
                print(f"LDPlayer OCR {result['batch']}: {len(result['passed'])} passed, {len(result['failed'])} failed.", flush=True)
            return any(result["failed"] for result in outcomes)

        if death_operation and not pre_marker_handoff:
            need(not (raw.parent / f"settings-retry-spent-{death_authority}.json").exists(),
                 "This isolated backup death authorization became spent before fixture staging")
        if independent_cases:
            if selected_death_retained:
                folder, operation, _, _, checkpoint = selected_death_retained
                independent_outcome = complete_selected_delivery_death(run, adb, ns, raw, folder, files, received,
                                                                      hashes, operation, grants_before, checkpoint)
                return bool(independent_outcome["failed"])
            folder = independent_retained[0] if independent_retained else "PristinePage-tree-" + uuid.uuid4().hex[:12]
            guest_root = f"/sdcard/Documents/{folder}"
            if not independent_retained:
                def admit_fixtures():
                    recheck_target(run, ns)
                    if selected_append:
                        for check in independent_preservation:
                            check()
                        need({p: run.installed_hash(p) for p in hashes} == hashes,
                             "The selected append APK pair changed after installation")
                        require_cold_backup_app(adb)
                        require_fresh_append_scope()
                        recheck_target(run, ns)
                stage_independent_fixture_pair(adb, guest_root, folder,
                    ((fixture, files), (alternate_fixture, received) if selected_append else (fixture, files)), admit_fixtures)
            if selected_death:
                independent_outcome = exercise_selected_delivery_death(run, adb, ns, raw, guest_root, folder, files, received,
                                                                       hashes, append_operation, grants_before)
            elif selected_repeat:
                independent_outcome = exercise_selected_repeat(run, adb, ns, raw, guest_root, folder, files, received,
                                                                hashes, append_operation, repeat_operation, missing, missing_bytes)
            elif selected_append:
                independent_outcome = exercise_selected_append(run, adb, ns, raw, guest_root, folder, files, received,
                                                                hashes, append_operation, missing, missing_bytes)
            else:
                independent_outcome = exercise_independent_roots(run, adb, ns, guest_root, folder, files, hashes,
                                                                independent_prior[0] if independent_prior else None,
                                                                independent_retained[2] if independent_retained else None,
                                                                derived=independent_derived)
            return bool(independent_outcome["failed"])
        if ancestry_resume or pre_marker_handoff:
            guest_root = retained_pre_marker[0] if pre_marker_handoff else retained_ancestry[0]
            folder = guest_root.rsplit("/", 1)[1]
            if not pre_marker_handoff:
                verify_unchanged_settings_destination(adb, guest_root, files)
        else:
            folder = "PristinePage-tree-" + uuid.uuid4().hex[:12]
            guest_root = f"/sdcard/Documents/{folder}"
            adb("shell", "mkdir", "-p", "/sdcard/Documents")
            namespaces = sorted({relative.split("/", 1)[0] for relative in files})
            # The root reservation must succeed before touching any child, even if a colliding folder already exists.
            adb("shell", "mkdir", guest_root)
            adb("shell", "mkdir", *(f"{guest_root}/{namespace}" for namespace in namespaces))
            for relative, digest in files.items():
                adb("push", fixture / relative, f"{guest_root}/{relative}")
                need(adb("shell", "sha256sum", f"{guest_root}/{relative}").split()[0] == digest,
                     "The synthetic Files fixture differed after staging")
            need(set(adb("shell", "ls", "-A", "-1", guest_root).splitlines()) == set(namespaces),
                 "The fresh fixture contains an unexpected root entry before instrumentation")
        recheck_target(run, ns)
        if death_operation:
            if before_marker:
                if pre_marker_handoff:
                    pre_marker_outcome = complete_pre_marker_death(run, adb, ns, raw, guest_root, files, death_operation,
                                                                   hashes, retained_pre_marker[3])
                else:
                    pre_marker_outcome = exercise_backup_delivery_death(run, adb, ns, raw, guest_root, files, original,
                                                                        death_operation, hashes, death_authority, before_marker=True)
                return bool(pre_marker_outcome["failed"])
            try:
                return exercise_backup_delivery_death(run, adb, ns, raw, guest_root, files, original, death_operation, hashes, death_authority)
            finally:
                recheck_target(run, ns)
                verify_completed_destination(adb, *completed)
                need(settings_private_baseline(adb) == baseline, "The retained ordinary backup attempt changed")
                for refused in refused_death_destinations:
                    verify_unchanged_settings_destination(adb, *refused)
                if refused_death_private:
                    need(refused_death_private not in adb("shell", "run-as", APP, "ls", "-A", "-1", "files").splitlines(),
                         "The failed death attempt gained unexpected private data")
        if death_picker_case or ancestry_cases or capacity_case:
            # Both ancestry probes use one exact Files read grant in the fresh process. Do not reboot the VM between stages.
            all_passed, all_failed = [], []
            try:
                if capacity_case:
                    verify_unchanged_settings_destination(adb, guest_root, files)
                schedule = tuple(zip(ancestry_cases, ("tree-ancestry-grant", "tree-ancestry-cold"))) if ancestry_cases else (
                    (death_picker_case, "death-picker"), (DESCRIPTOR_CASE, "directory-probe"))
                if capacity_case:
                    schedule = ((capacity_case, "provider-capacity"),)
                if ancestry_resume:
                    schedule = schedule[1:]
                for case, name in schedule:
                    if case == ANCESTRY_COLD_CASE:
                        recheck_target(run, ns)
                        if not ancestry_resume:
                            adb("shell", "am", "force-stop", APP)
                        require_cold_backup_app(adb)
                    output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", case,
                                 "-e", "libraryFixtureFolder", folder, "-e", "libraryFixtureOriginal", original, RUNNER, timeout=155)
                    run.path(f"{name}-instrumentation.txt").write_text(output, encoding="utf-8")
                    passed, failed = read_results(output, (case,))
                    all_passed.extend(passed)
                    all_failed.extend(failed)
                    if failed:
                        break
            finally:
                recheck_target(run, ns)
                verify_unchanged_settings_destination(adb, guest_root, files)
                for refused in refused_death_destinations:
                    verify_unchanged_settings_destination(adb, *refused)
            run.save(run.path("outcomes.json"), {"passed": all_passed, "failed": all_failed, "installedSha256": hashes}, durable=True)
            label = "provider capacity" if capacity_case else "descriptor/ancestry" if ancestry_cases else "picker/descriptor"
            print(f"LDPlayer no-write {label} batch: {len(all_passed)} passed, {len(all_failed)} failed.", flush=True)
            return bool(all_failed)
        if prior_destinations:
            for previous_destination in prior_destinations:
                verify_unchanged_settings_destination(adb, *previous_destination)
            spend_settings_retry(raw.parent, args.settings_retry, dict(guest=args.guest, candidate=prefix,
                abandonedDestinations=[item[0] for item in prior_destinations], authorizedDestination=guest_root))
        original_args = ["-e", "libraryFixtureOriginal", original]
        if args.expect_home:
            original_args += ["-e", "libraryExpectHome", "1"]
        scenarios = (picker_case,) if picker_case else (SETTINGS_BACKUP_CASE,) if args.settings_backup else (*CASES, *((DESCRIPTOR_CASE,) if args.probe_directory else ()),
                     *((WORKING_CASE,) if args.working_catalog else ()),
                     *((ACTIVATION_CASE,) if args.activation else ()),
                     *((SELECTED_CATALOG_CASE,) if args.selected_catalog else ()),
                     *(ACTIVATION_COMPATIBILITY if args.activation_compatibility else ()),
                     *((WRITE_PROBE_CASE,) if args.probe_write else ()),
                     *((BACKUP_CASE,) if args.backup_export else ()))
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", ",".join(scenarios),
                     "-e", "libraryFixtureFolder", folder, *original_args,
                     *(("-e", "librarySettingsFixture", "retained" if args.settings_retry else "fresh")
                       if args.settings_backup else ()),
                     *(("-e", "librarySettingsPriorNavigationOnly", "1") if prior_navigation_only else ()),
                     RUNNER, timeout=210)
        run.path("instrumentation.txt").write_text(output, encoding="utf-8")
        passed, failed = read_results(output, scenarios)
        for relative, digest in files.items():
            need(adb("shell", "sha256sum", f"{guest_root}/{relative}").split()[0] == digest,
                 "Instrumentation changed an existing library fixture file")
        after = set(adb("shell", "ls", "-A", "-1", guest_root).splitlines())
        backup_passed = backup_case is not None and backup_case in passed
        backup_name = check_fixture_root(namespaces, after, args.probe_write, WRITE_PROBE_CASE in passed,
                                         backup_case is not None, backup_passed)
        if backup_passed:
            backup = f"{guest_root}/{backup_name}"
            need(set(adb("shell", "ls", "-A", "-1", backup).splitlines()) == {*namespaces, "staging"},
                 "The backup does not contain only its expected namespaces")
            need(not adb("shell", "ls", "-A", "-1", f"{backup}/staging").strip(), "A complete backup retained a staged file")
            generation = backup_name.removeprefix("PristinePage-backup-")
            for namespace, leaf in (("catalogs", f"{generation}.sqlite"), ("generations", f"{generation}.complete")):
                need(adb("shell", "ls", "-A", "-1", f"{backup}/{namespace}").splitlines() == [leaf],
                     "The backup has an unexpected catalog or marker")
            marker = adb("shell", "cat", f"{backup}/generations/{generation}.complete").splitlines()
            need(len(marker) == 7 and marker[0] == "pristinepage-library-v1" and marker[2:4] == [generation, "-"],
                 "The guest backup has the wrong completion record")
            # Independently calculated from the exact encoded PNG in LibraryDefaultFolderExportProbe.
            digest = BACKUP_ORIGINAL
            need(adb("shell", "ls", "-A", "-1", f"{backup}/objects").splitlines() == [digest],
                 "The backup has an unexpected original locator")
            for leaf, digest in ((f"objects/{digest}", digest), (f"catalogs/{generation}.sqlite", marker[6])):
                need(adb("shell", "sha256sum", f"{backup}/{leaf}").split()[0] == digest, "Backup bytes do not match their recorded digest")
            if args.settings_backup:
                witness = adb("shell", "run-as", APP, "cat", SETTINGS_WITNESS_FILE).splitlines()
                uuid_text = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
                need(len(witness) == 15 and all(re.fullmatch(uuid_text, x) for x in witness[:3] + witness[6:8] + witness[12:13])
                     and all(re.fullmatch(r"[0-9a-f]{64}", x) for x in witness[3:6] + witness[13:15])
                     and re.fullmatch(r"[a-zA-Z0-9_-]{1,100}", witness[9]) and re.fullmatch(r"[1-9][0-9]{0,8}", witness[10])
                     and re.fullmatch(r"[A-Z_]{1,32}", witness[11])
                     and witness[6:9] == [marker[1], marker[2], backup_name], "Settings receipt did not match the closed folder")
                need(adb("shell", "stat", "-c", "%s", f"{backup}/objects/{BACKUP_ORIGINAL}").strip() == "81",
                     "Settings fixture original extent differs")
                catalog = raw / "settings-closed-catalog.sqlite"
                need(marker[5].isdigit() and 0 < int(marker[5]) <= 2 * 1024 * 1024, "Settings fixture catalog extent is unexpected")
                need(adb("shell", "stat", "-c", "%s", f"{backup}/catalogs/{generation}.sqlite").strip() == marker[5],
                     "Settings fixture catalog extent differs from its marker")
                adb("pull", f"{backup}/catalogs/{generation}.sqlite", catalog, timeout=20)
                need(catalog.stat().st_size == int(marker[5]) and sha(catalog) == marker[6], "Pulled Settings catalog changed")
                engine, version, layout, producer, intent, text = witness[9:]
                verify_settings_catalog(catalog, BACKUP_ORIGINAL, 81, witness[:6],
                                        (witness[1], 2, witness[3], engine, int(version), layout, producer, intent, 1, text))
        for namespace in namespaces:
            expected_leaves = {relative.split("/", 1)[1] for relative in files if relative.startswith(f"{namespace}/")}
            need(set(adb("shell", "ls", "-A", "-1", f"{guest_root}/{namespace}").splitlines()) == expected_leaves,
                 "Instrumentation changed the namespace of the existing fixture")
        for previous_destination in prior_destinations:
            verify_unchanged_settings_destination(adb, *previous_destination)
        run.save(run.path("outcomes.json"), {"passed": passed, "failed": failed, "installedSha256": hashes}, durable=True)
        print(f"LDPlayer Files grant: {len(passed)} passed, {len(failed)} failed. " + ", ".join(failed), flush=True)
        return bool(failed)
    finally:
        try:
            if check_prior_apply_fixture:
                check_prior_apply_fixture()
            if recipe_preservation:
                finish_pre_marker_outcome(recipe_outcome, recipe_preservation,
                                          lambda value: run.save(run.path("outcomes.json"), value, durable=True), label="Selected Files edit")
                if recipe_outcome is not None:
                    print(f"Selected Files edit: {len(recipe_outcome['passed'])} passed, {len(recipe_outcome['failed'])} failed; retained evidence verified.", flush=True)
            if independent_preservation:
                finish_pre_marker_outcome(independent_outcome, independent_preservation,
                                          lambda value: run.save(run.path("outcomes.json"), value, durable=True),
                                          label="Independent roots")
                if independent_outcome is not None:
                    print(f"Independent Files roots: {len(independent_outcome['passed'])} passed, "
                          f"{len(independent_outcome['failed'])} failed; predecessor preservation verified.", flush=True)
            if pre_marker_preservation:
                finish_pre_marker_outcome(pre_marker_outcome, pre_marker_preservation,
                                          lambda value: run.save(run.path("outcomes.json"), value, durable=True))
                if pre_marker_outcome:
                    print(f"Cold recovery of interrupted publication: {len(pre_marker_outcome['passed'])} passed, "
                          f"{len(pre_marker_outcome['failed'])} failed; predecessor preservation verified.", flush=True)
        finally:
            if run.claimed:
                close_owned(run)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    for field in ("commit", "app_sha", "test_sha", "guest"):
        parser.add_argument(field)
    parser.add_argument("--fresh", action="store_true")
    parser.add_argument("--expect-home", action="store_true", help="Require the actual AOSP Documents namespace")
    parser.add_argument("--probe-directory", action="store_true")
    parser.add_argument("--working-catalog", action="store_true")
    parser.add_argument("--activation", action="store_true")
    parser.add_argument("--selected-catalog", action="store_true")
    parser.add_argument("--activation-compatibility", action="store_true")
    parser.add_argument("--probe-write", action="store_true", help="Write only in a fresh synthetic probe subdirectory")
    parser.add_argument("--backup-export", action="store_true", help="Export an isolated default library into a separately named backup child")
    parser.add_argument("--default-empty-move", action="store_true",
                        help="Rerun the isolated Default Move into an exact empty Files child on a retained app-test guest")
    parser.add_argument("--settings-backup", action="store_true", help="Exercise real Settings publication on an admitted synthetic guest")
    parser.add_argument("--settings-picker-only", action="store_true", help="Open and cancel Files from Settings on the retained synthetic guest; never select a destination")
    parser.add_argument("--settings-open", action="store_true", help="Open a complete synthetic library from the real MainActivity Settings and return to Default on a fresh app guest")
    parser.add_argument("--settings-open-reuse", action="store_true", help="Reclaim only the canceled Settings guest that stopped before its first APK install")
    parser.add_argument("--settings-open-retry", metavar="NAVIGATION_MANIFEST_SHA", help="Retry only the anchored preselection failure on its unchanged Default and synthetic folder")
    parser.add_argument("--settings-apply", metavar="OPEN_PASS_MANIFEST_SHA", help="Exercise one foreground selected recipe edit on an independent synthetic folder")
    parser.add_argument("--settings-apply-retry", metavar="NAVIGATION_MANIFEST_SHA", help="Continue only the Apply fixture stopped before Files selection")
    parser.add_argument("--settings-recover", metavar="COMPLETED_MANIFEST_SHA", help="Read the existing Settings receipt after a cold launch; never open a picker")
    parser.add_argument("--backup-delivery-death", action="store_true", help="One isolated native process death after commit but before delivery; never replay")
    parser.add_argument("--backup-pre-marker", action="store_true",
                        help="One isolated publication interrupted after payload verification and before its marker; never replay")
    parser.add_argument("--backup-pre-marker-handoff", metavar="INTERRUPTED_MANIFEST_SHA",
                        help="Read-only completion of an exact spent pre-marker witness whose cold test never started")
    parser.add_argument("--backup-death-retry", metavar="NO_WRITE_MANIFEST_SHA",
                        help="Spend the new exact direct no-write controls after verifying the safe previous refusal")
    parser.add_argument("--backup-death-receipt-only", metavar="DEATH_MANIFEST_SHA",
                        help="Verify the exact retained process-death result without launching Files or the writer")
    parser.add_argument("--backup-death-picker-only", action="store_true",
                        help="Reach the exact writable chooser folder, cancel without a grant, then separately verify read-only local descriptors")
    parser.add_argument("--tree-ancestry", action="store_true",
                        help="Observe read-only physical ancestry for two children of one verified Files tree")
    parser.add_argument("--tree-ancestry-handoff", metavar="GRANT_MANIFEST_SHA",
                        help="Use only the exact retained Files read grant; skip fixture staging and the chooser")
    parser.add_argument("--independent-roots", action="store_true",
                        help="Prove read-only descriptor separation for two exact Files-selected synthetic roots")
    parser.add_argument("--independent-roots-retry", metavar="REFUSED_MANIFEST_SHA",
                        help="Use the exact first pre-selection refusal as predecessor, preserving its fixture")
    parser.add_argument("--independent-roots-handoff", metavar="GRANTED_MANIFEST_SHA",
                        help="Continue only the first cold read of the exact retained Files selections")
    parser.add_argument("--independent-roots-derived", action="store_true",
                         help="With --independent-roots, select only two roots and verify ancestry without a parent grant")
    parser.add_argument("--selected-root-append", action="store_true",
                        help="With standalone derived roots, append one missing original to the fresh synthetic destination")
    parser.add_argument("--selected-append-released-generation", metavar="GENERATION",
                        help="Reconcile one exact intervening released claim; still require the installed dry-run pair and preserved fixtures")
    parser.add_argument("--selected-append-repeat", action="store_true",
                        help="Run two new selected appends in one isolated synthetic scope after the exact successful release")
    parser.add_argument("--selected-append-death", action="store_true",
                        help="Run one selected append, end its process after the private receipt, then inspect without replay")
    parser.add_argument("--selected-append-death-recover", action="store_true",
                        help="Read back the exact retained interruption using its already-installed pair; never launch a writer")
    parser.add_argument("--selected-append-host-recovery", action="store_true",
                        help="Use the pinned failure before Files launch; verify both previous fixture trees before a new test-only attempt")
    parser.add_argument("--selected-recipe-edit", action="store_true",
                        help="Publish one closed catalog-only edit through a single Files grant on an admitted app guest")
    parser.add_argument("--selected-recipe-boot-retry", action="store_true",
                        help="Permit one retry on the exact released guest after its pinned boot-only refusal")
    parser.add_argument("--selected-bound-recipe-edit", action="store_true",
                        help="Record one active-binding recipe receipt on the exact released detached-edit guest without advancing the pointer")
    parser.add_argument("--selected-advanced-recipe-edit", action="store_true",
                         help="Verify one new isolated live receipt and direct pointer advance; retain the exact bound and detached predecessors")
    parser.add_argument("--selected-advanced-released-generation", metavar="GENERATION", action="append",
                        help="Name each exact intervening stopped release in order without relaxing installed pair or retained evidence checks")
    parser.add_argument("--provider-capacity", action="store_true",
                        help="Verify the real Files capacity gate with an unattainable synthetic requirement and no publication")
    parser.add_argument("--settings-retry", metavar="CANCEL_MANIFEST_SHA", help="Permit one new confirmation on the exact retained, independently canceled fixture")
    parser.add_argument("--settings-prior-failure", nargs=2, metavar=("RUN_ID", "MANIFEST_SHA"), help="Verify the exact first pre-selection failure and its unchanged destination")
    parser.add_argument("--ocr-activation", action="store_true", help="Test scoped WorkManager wakes and ordinary synthetic save/edit; no Files fixture")
    parser.add_argument("--previous", nargs=2, metavar=("APP_APK", "TEST_APK"))
    raise SystemExit(run(parser.parse_args()))
