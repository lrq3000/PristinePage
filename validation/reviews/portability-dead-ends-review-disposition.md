# Portability dead ends — review disposition and verification ledger

## Candidate and independent review

Branch `fix/portability-dead-ends`, base `9b500713` (public main, 0.10.0). The independent review returned no Critical or data-integrity finding on `1b22fe64`; it allowed a device pass and made main integration conditional. This is the implementation disposition for that review, not a second independent verdict. Earlier receipt records are unchanged.

| Original commit | Purpose | Host milestone |
|---|---|---|
| `efce299a35445a5926daf1a1ac923e49bda39500` | Reject exact active picker result and verified physical alias before Import review | Two behavioral REDs; 9 data and 16 app GREEN |
| `f6a8d94ebe7f8079a05e23ec774a4386c87612d8` | Reject an identical, independently verified Selected backup | Missing API RED; 57 data and 17 app GREEN |
| `1b22fe64b6f4fffa1a779fa24d5622cba57dc40b` | Recover eligible private Start-empty attempts under the selected write lease | Fifth allocation blocked before the change; missing API and pre-rename retry RED; 85 data and 20 app GREEN |

Review corrections: `6c7ae055a3b76536266a40c87fe14234db753bce`. Host-test prerequisite: `a3646b336d110f206a1fce5c410b5972a8dbed4d`.

## Confirmed findings

- **A1 — Fixed.** If a later barrier fails, Settings says some releases may already have completed. It does not claim that none did or report an uncertain count. A two-attempt regression checks the first directory's archival through successful injected barriers, the second directory's retention, and a later successful check.
- **B1 — Fixed.** All explicit location replacements clear both notices, even when the activation is unchanged. Passive refresh retains notices only for the same activation; rendering is additionally scoped to the current presented activation.
- **B2 — Fixed in source.** Import and recovery result notices use a polite accessibility live region. The Files instrumentation witness asserts the semantics for the Import notice; device announcement is unverified.
- **B3 — Fixed.** **Recover unused setup slots** is placed with the folder-changing action. Its explanation identifies private archival and says library folders and files stay where they are.
- **B4 — Fixed.** An earlier disposition whose active entry is already absent increments the settled count after exact readback. Only this invocation's confirmed removal of an active attempt name counts as a released slot.
- **B6 — Fixed.** Import preparation failures use backup-specific verification copy rather than describing the active folder as unavailable. The separate active-folder and identical-backup refusals remain typed.
- **B8 — Fixed.** The recovery action is below **Change library folder** / **Reconnect library**. Four blocked slots point to **Change library folder** only when ordinary folder change is eligible; reconnect and unresolved Move presentations omit that guidance. Default remains able to use the action because it can be the issuing library for Start empty.

## Verification and limits

- **A2.** The host tests exercise the production import preparation route from the exact URI check or typed import result through the no-review/no-writer consequence, provisional cleanup, and notice; platform grant and provider calls are injected at the host boundary. `LibraryFolderFilesJourneyTest.settingsRejectsExactAndPhysicallyAliasedImportSourcesBeforeReviewOrWriter` is the Android witness for the real picker, alternate provider spelling, provisional read-grant cleanup, polite semantics, unchanged pointer, no writer calls, and no review. An actual `home:`/`primary:Documents/` alias return must be observed; an exact rereturn is not alias evidence. Exact-content fixtures exercise independent saved revision, Undo and saved OCR differences, plus corrupt and missing originals.
- **A3.** Focused strict-offline rerun: `:data:testDebugUnitTest` for `LocalEmptyLibraryAttemptsTest`, `LibraryTreeAncestryHintTest`, `LibraryRootSeparationTest`, `LibraryCatalogMergeTest`, `LibraryBackupReadTest` and `LibraryMergePayloadsTest`, plus `:app:testDebugUnitTest` for `LibraryStorageRoutingTest`. All 87 data and 23 app tests passed, with zero failures, errors or skips. Invocation scratch was removed and checked.
- Initial full run: `:data:testDebugUnitTest :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` ran 1,402 data cases with no failures and 342 app cases with nine failures. Android test Kotlin compilation passed. The nine failures were in the unchanged `ImportLibrarySessionTest` (five) and `LibraryPageSelectionTest` (four), all from the JVM Android stub for `android.util.Log.w` called directly by `ImportLibrarySession`. The existing Android adapter now owns those diagnostics, preserving their production tag and contents while allowing the host state tests to exercise the real failure handling.
- After the diagnostics correction the focused app check passed all 93 cases across `ImportLibrarySessionTest` (35), `LibraryPageSelectionTest` (35) and `LibraryStorageRoutingTest` (23), including the nine previously failing assertions.
- Final strict-offline full verification on `a3646b336d110f206a1fce5c410b5972a8dbed4d`: `:data:testDebugUnitTest :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` completed successfully. Gradle reused the unchanged data test inputs and 132 reports from the preceding full data run (**1,402 passing**); it executed all 48 app suites (**342 passing**) and compiled the Android test sources again. The final XMLs contain zero failures, errors or skips. This verifies 1,744 JVM cases on the final source inputs; the real Files witness is compile-only.
- **A4.** This branch-local receipt preserves the original review scope and the implementation dispositions separately.
- **B5 — Follow-up residual.** Finding text was not supplied; disposition requires the original finding.
- **B7 — Follow-up residual.** Finding text was not supplied; disposition requires the original finding.
- **B9 — Follow-up residual.** Finding text was not supplied; disposition requires the original finding.
- **B10 — Follow-up residual.** Finding text was not supplied; disposition requires the original finding.
- **B11 — Follow-up residual.** Finding text was not supplied; disposition requires the original finding.
- **B12 — Follow-up residual.** Finding text was not supplied; disposition requires the original finding.
- Identical-backup detection is scoped to Selected. Large verified backups may incur a separate bounded byte-comparison pass; provider latency, real Android directory barriers, external interference, and accessibility announcements remain device or follow-up checks.

The host runs used the pinned local Gradle/JDK/SDK inputs with strict dependency verification, an offline read-only dependency cache, and the per-invocation growth check. The initial full run left about 2.24 MB of existing fixture families' scratch under `data/build/test-source-files` and `data/build/render-producer-test-*`; the checked teardown root and per-invocation Java scratch were empty or absent. Logs, XML, and growth receipts are local evidence.

## Device pass — planned, not run

After review disposition, use the existing allocator and one exclusively claimed compatible LDPlayer guest with synthetic, guest-local fixtures. Admit the exact source and debug app/test APK hashes, signer, package IDs and version; verify boot and package-manager readiness on the scoped ADB target. Keep the 4 GiB available-RAM policy, 13/16 GiB retained/fresh native floors and separate build headroom and artifact guards. Each writable control has its own new destination and confirmation.

1. Run the named Files instrumentation witness with the admitted fixture (`libraryImportSelfFixture=true`, `libraryFixtureFolder=PristinePage-tree-<12 hex digits>`). Require the exact and alternate URI cases with zero provider writer calls, no review, unchanged active pointer, original grants intact and alternate read grant released. If Files canonicalizes both paths, keep the alias test open and arrange a separately admitted real-grant witness. A disjoint, different source must reach review and may be canceled there.
2. With a populated Selected library, export a distinct ordinary backup containing saved edits, Undo and saved OCR. Confirm its new library UUID and exact contents independently. Import it and require the identical notice, no review and no mutation. Separately test a backup with a changed saved revision and a damaged or inaccessible backup; the former reaches review and the latter shows the backup-verification notice. Compare saved history, current generation, Undo, OCR and original bytes.
3. Use a disposable owner to fill four v2 attempt slots and retain separate legacy evidence. Prove a new empty-destination allocation is refused. Tap **Recover unused setup slots** and verify **1 released / 3 blocked**, repeat for **0 / 3**, and verify a fresh Start empty confirmation can use the recovered capacity. In a separate all-uncertain fixture, require **0 / 4** and verify Open existing is still available when eligible. Include an exact earlier completed disposition (settled, no new slot released), a failed barrier message, and polite accessibility semantics. Verify pointer, grant inventory, provider calls, all external files, and retained uncertain private bytes before and after the explicit recovery.
4. Preserve sanitized observations and verify both owned emulator processes exit and the allocator releases the claim. Device verification is still pending. No APK, device, publication or integration operation was performed in this review correction.
