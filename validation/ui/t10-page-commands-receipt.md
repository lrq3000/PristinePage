# T-10 visible page commands and batch cold readback - device receipt

Date: 2026-12-09. Candidate: `feat/t10-multipage-command-ui` at `08030a94384c08dc1276fb3bddb176a4a239236d`, based on `main` `93cea8b8f7476e1419764423930ace686cd3be05` (0.16.0, code 34). Source commit and clean tree were recorded by the runner before the build; product, test and runner sources were clean.

## Artifacts

| Role | Bytes | SHA-256 |
| --- | ---: | --- |
| Debug application | 255,573,217 | `02979d6f2567202509ca5acf35442f0b22073427fb830de4976e6a463e4c3fd2` |
| Debug Android test | 5,377,834 | `d314fbb0869874fa352db9db9ecca62375ea0aa9963556af7b008e9ef6554acb` |

The runner installed both with `--no-streaming`, re-read each installed `base.apk` hash, and required the exact instrumentation registration `app.pristinepage.debug.test/androidx.test.runner.AndroidJUnitRunner (target=app.pristinepage.debug)`.

## Target

One exclusively claimed agent-created LDPlayer 9 guest, index 2, serial `emulator-5558`, Android 9 / API 28, supported ABIs including `arm64-v8a`. The shared allocator recorded the claim generation and released it after verified shutdown of both original processes. No physical device, other guest, network permission or real photograph was used.

## Results

| Case | Command | Result |
| --- | --- | --- |
| Visible page commands | `app.pristinepage.library.PageCommandsJourneyTest` (2 cases) | `OK (2 tests)` |
| Batch Done phase one | `BatchEditingJourneyTest#changingSelectionSavesAndReopensTheExactPagesWithOneUndo` with `batchLeaveSaved=true` | `OK (1 test)`, wrote the cold checkpoint |
| Cold readback | `BatchColdReadbackTest#savedBatchDoneIsDurableAndVisibleAfterRelaunch` with the checkpoint document and dead PID | `OK (1 test)` |

The batch phase logged the synthetic document and issuing PID `3997`; the runner then force-stopped the application, required `pidof` to be empty, and passed both identifiers to the readback. The readback asserted a different `Process.myPid()` before reading.

## What the cases establish

- Duplicate inserts the copy immediately after its source and shares the immutable source ID; its visible Undo restores the exact original page ID order.
- Move earlier swaps two adjacent stable page IDs; the visible Undo restores the original order and consumes its notice.
- Remove asks first; Cancel writes nothing; confirm removes the page and compacts the order; the visible Undo restores the exact page ID order.
- A command sent after another writer changed the album shows the refresh state, sends no overwrite, and succeeds after the album refresh.
- Batch Done saves the four accumulated rotations and two different appearance settings; a new process reads `90/180/180/0` degrees, Paper shadow at 60% and Color Boost back from the durable recipes and shows the same values in the batch grid.
- Every seeded original remains byte-identical after the command journeys and the batch save.

## Limits

The pages are synthetic and the target is one API 28 LDPlayer guest. The receipt does not establish physical-device behavior, performance, TalkBack or long-press interaction on the new overflow, Selected-folder hiding on a device (the code gate hides the commands because no page-membership writer exists there), the flat five-acquisition Downloads diagnostic, process death during a batch save (only the post-relaunch readback), or release, rights and publication acceptance. The saved-batch Undo token is deliberately not persisted across a new process and was not expected there; the readback verifies the saved recipes, not a resurrected token.

## Provenance note

The device batch ran on the application and test sources at `08030a94`, and the runner recorded that source commit and a clean tree before building. A later whitespace-only style commit was reverted, so the app, data, core, image and Gradle sources at the branch tip are byte-identical to the device-tested candidate; only documentation and the runner's widened dirty-source check changed afterwards. APK packaging is not byte-reproducible on this host: rebuilding the same source produced different APK hashes, so the two digests above identify the exact tested build rather than a reproducible rebuild. Those two APK files were overwritten by later rebuilds and are not retained; that is a retention gap in this run. A future device batch must copy the exact APKs to a digest-addressed store before any rebuild, and any source change after a device run requires a new run rather than a hash comparison.

The executed run used the runner at `08030a94`, which recorded the source commit and refused dirty product, test, build and runner paths. After the run, the check was widened to the complete non-ignored worktree so a dirty `test-fixtures`, root build file or provider helper is also refused; that provenance-only change did not alter any recorded result.
