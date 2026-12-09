# T-11 selected album export - device receipt

Date: 2026-12-09. Final candidate: `feat/t11-selected-export` at `bf216848fa4f8516b105066ffe15d6630d26540b` (test/runner hardening at `91ac136f447183da3a221755de2d06abc9bc51ea`), based on `main` `eb36e634dcd056f293c22a7ee0f3f7be9b9d4ace` (0.18.0, code 37). Documentation follows the code candidate.

## Artifacts

| Role | Bytes | SHA-256 |
| --- | ---: | --- |
| Debug application | 255,113,563 | `df88703e20e07d014e1e3efeda1bb5923b5713f153f27b367b40e80a7482f2e8` |
| Debug Android test | 6,674,290 | `ef229b5c9ef5d36923f40c06e774d2c14250acfeabe489408463dbffb86f4d91` |
| Data self-target Room test | 7,978,700 | `44172610d7d58d38b2beb00d3924324cf31961a69808b840ab16ab99f7e8cecc` |

All were copied to the local digest-addressed store before the run. The runner requires `manifest.sourceCommit == HEAD`, re-reads each installed `base.apk`, requires the exact self-target or app test registration, and cleared app data before the journey. The final run recorded `apkSourceCommit=runnerHead=bf216848…`.

## Target

One exclusively claimed agent-created LDPlayer 9 guest, `agent-pristinepage-t11-selected-ac380ba7f353`, index 2, serial `emulator-5558`, Android 9 / API 28. The per-index `LdNatNetwork2` engine was already live at process 45648 and was observed, not started a second time. The allocator recorded the claim and released it after both original processes exited.

## Results

| Case | Command | Result |
| --- | --- | --- |
| Selected Room freeze and positions | `app.pristinepage.data.RoomExportSnapshotIntegrationTest#selectedSubsetFreezesOnlyThosePagesInAlbumOrderWithTheirRecipes` | `OK (1 test)` |
| Mismatched settings pages vs positions | `app.pristinepage.data.RoomExportSnapshotIntegrationTest#selectedPositionsMustNameTheSameSettingsPages` | `OK (1 test)` |
| Selected UI PDF, ZIP, JPEG and share | `app.pristinepage.AlbumExportJourneyTest#selectedPagesExportWithFrozenOrderRecipesAndSharedBytes` | `OK (1 test)` |

The app journey selected pages 1 and 3 explicitly from the batch grid, saved one clockwise quarter turn to both through Done, reopened the clean selection, and exported the selected subset through the ordinary dialog. The frozen document revision was 6. The selected positions are `[1, 3]`; the page IDs are `7f337d49-4859-45d1-b91e-ae65147e3987` and `ceef3ba2-cf62-42e6-91a7-9a9f1e5b55e5` in that order. Both selected recipes are at revision 2; their hashes are `9e67ab212b0033fde38450374b75660f35837e5a81b2dfa47d5c8e26327360bb` and `b76303d362984fdfea5591df1ccf987b0ce244dc53a965ce79cae71485422c8b`.

| Artifact | Bytes | SHA-256 | Shape |
| --- | ---: | --- | --- |
| Selected PDF | 6,424 | `6e9b4a0d92a4c222842b9843a56ec7d4e1bbd5d0ee639f6c925ec88f81f08c02` | 2 pages, 320×512 and 512×288 points |
| Selected ZIP | 9,962 | `134fe983f27fa6123fb6da0a162d6bb2a0d8fd06b7621066afb733d85ee79757` | `…_1.jpg` and `…_3.jpg`, 640×1024 and 1024×576 |
| Selected JPEG | 4,649 | `91a67ca80a69f2acb2da31b0454b261d09df431e5b14c74a46b2e2adf9afe94b` | `…_3.jpg`, 1024×576 |
| Provider-read PDF | 6,424 | same as the selected PDF | 2 pages |

The PDF pages rendered red then green at the expected rotated sizes; the ZIP members and the single-page JPEG matched the same saved quarter turns and colours. No page 2 or page 4 appeared in any selected artifact. The runner parsed the PDF `/MediaBox` and `/Count`, the ZIP member JPEG dimensions and the selected JPEG dimensions, and all matched the receipt and per-page identity.

## Selection-to-export identity

- The Room guard froze only the selected pages in album order, with their current canonical recipes and hashes, and kept the unselected page out. It compares the frozen `recipeHash` and recipe bytes with the selected pages' stored `RecipeRevision` rows and asserts the snapshot document revision. A later edit to the unselected page did not alter the frozen rows.
- A settings list whose page IDs did not match the selected positions was rejected as `export_pages_changed` before a snapshot was written.
- The final receipt records per-page identity for each artifact: position, page ID, recipe revision, recipe SHA-256 and output width/height. The PDF snapshot is `cac8cd03-3396-4f80-a7fe-37186007b639`; ZIP `11e5f6ea-eae9-4955-b440-fd983b047bb9`; JPEG `b1a6986b-6971-4bae-8138-9b2b52f48f6b`.
- For the PDF and ZIP, the identity is positions `[1,3]`, page IDs `[7f337d49…, ceef3ba2…]`, revisions `[2,2]`, outputs `[640×1024, 1024×576]`. For the JPEG it is position `3`, page ID `ceef3ba2…`, revision 2, output `1024×576`. The app test checked the same rows against the current `Page`/`RecipeRevision` rows, and the runner cross-checked the identity against `selectedPageIds`/`selectedPositions`, the parsed PDF, the ZIP members and the JPEG.
- The batch selection was explicit in the UI: selected count 1 after the first long-press, 2 after adding page 3, and 1 again after page 1 was deselected for the JPEG. A dirty rotation after the exports disabled the selected export action; the draft was then discarded without touching the saved artifacts.

## Share and lease

The selected PDF was shared through the existing `FinishedExportProvider` path. The provider returned the exact file name and byte count, served the same 6,424 bytes and 2-page PDF, and refused a write-mode open. The system chooser was started and dismissed without selecting a recipient. Stop sharing removed the copy, refused new reads and metadata queries, and left the private selected PDF unavailable to the provider. The receipt's `providerReadback`, `chooserDismissed` and `shareRevoked` markers are set from those observed steps. No external destination was committed.

## PDF envelope and capacity

The selected two-page request totals 1,245,184 pixels, below the measured 2,097,152-pixel envelope. The output sizes are 640×1024 and 1024×576 after the saved quarter turns, and the PDF page sizes are 320×512 and 512×288 points. The selected PDF path uses the same admission, native writer, frozen-page renderer, readback and journal as the ordinary PDF path. Larger selected subsets remain subject to the explicit envelope and the API 28 readback gate.

## Host checks

- `:core:test :test-fixtures:test :image-android:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug`: **1,159 tests, 0 failures, 1 known `UvDocCpuParityTest` skip**; lint **0 errors**, 31 warnings and 1 hint, none introduced by this slice. The app `AlbumExportReviewTest` selected-order/position tests and the image `AlbumPdfAdmissionTest` envelope tests passed.
- The full data module run was **not green on this worktree**: two attempts each recorded one `TemporaryFolder` cleanup failure in a different pre-existing library test (`LocalSelectedLibraryAuthorityTest#aCanonicalButChangedPrivateGenerationRecordCannotSupplyANewExpectedDigest` and `LocalLibraryRecipeEditJournalTest#settlementRechecksTheActualPointerAfterAcknowledgmentBeforeUnlinking`, message `Unable to clean up temporary folder …`). Each named class passed when run alone. This is an environment/test-cleanup flake, not a selected-export product failure. The previous integrated-main full suite on the same production tree recorded 2,649 JVM tests with one known skip; no green full-suite claim is made for this test-only branch.
- The two selected Room guards are Android instrumentation and passed on the exact data APK above.

## Independent review

The independent export/persistence review returned **PASS WITH MINOR LIMITATIONS - 0 Critical, 0 Important, 5 Minor** on candidate `f47adc1d`. The dispositions are in [t11-selected-export-review-dispositions.md](../reviews/t11-selected-export-review-dispositions.md). M1-M4 are fixed in the hardened runner/tests; M5's dirty-draft gate is fixed and the failed-Done/conflict control remains covered by existing host tests. The final device run above passed the hardened checks.

## Limits

- External destinations and a real share recipient were not exercised; the chooser was dismissed.
- API 26/27 PDF readback remains unmeasured and refused.
- Selected exports with a provider/neural recipe, masks or accepted-degraded output were not exercised; the admitted selected path uses classical saved recipes.
- Selected-folder library albums are outside this default-library witness; the same activation guard remains.
- Real document/photo fidelity, text/stroke edges, selected albums beyond the measured PDF envelope, PDF cancellation/process-death, performance/thermal and TalkBack/large-font controls remain untested.
- Save as was offered but no destination copy was committed; the accepted JPEG/ZIP publication path covers the shared copy code.
- The full data JVM suite has the environmental cleanup flake above; it is not a selected-export blocker but it is an unresolved verification gap.
- The failed-Done/conflict selected-export UI gate is a residual Minor; the saved-page-only data path and existing batch state tests contain it.

## Version

No production, schema, dependency or build behavior changed; the branch adds tests, a runner and evidence. The exact tested app remains 0.18.0/code 37. If the integration process requires a distinct build identity for this acceptance merge, the smallest chronological bump is **0.18.1/code 38**; otherwise retain 0.18.0/code 37.
