# PristinePage 0.10.1 — LDPlayer qualification

**Partial qualification, 2026-12-02.** The exact `0.10.1-debug` build (Android code `26`) ran on Android API 28 in LDPlayer with synthetic inputs. The named Files revocation test passed on its second setup, a real Files import produced a saved one-page Selected album, and independent readback verified its draft settlement. The first subsequent append displayed a storage error and did not publish. No physical-device, production performance, or release acceptance is claimed.

## Candidate and evidence

- Source: `e71a7b640efb14c3967a8e20912f63d392dca3ff`.
- App APK SHA-256: `e2a6e3ba9d23921cffad00c51320bc76fb07ec7f8e05dd5dee203b610de299b1`.
- Instrumentation APK SHA-256: `e96910aeb70627442395a17a2ad219a2988aa6e96e81b365c2fc280fa0dfeb3a`.
- The [evidence manifest](device-qualification-0.10.1/evidence-manifest.json) hashes the three tracked summaries and selected source artifacts. Raw artifacts are retained locally under `validation/raw/storage/device-qualification-0101/`. Fixture identifiers in URI templates are redacted; the full callbacks remain in local evidence.

## Files and permissions

- **Dedicated Reconnect passed.** The real chooser returned `RESULT_OK` (`-1`) and flags `0x000000C3` (read, write, persistable, prefix). Reconnect restored the exact persisted read/write grant (mode `3`) and reopened the same catalog tip without changing provider files. The picker-to-result check took 9,135 ms.
- **Exact self-import refusal passed.** The alternate navigation hint used `primary:Documents`, but Files returned the already-active `content://com.android.externalstorage.documents/tree/home%3A{active-fixture}` with the same result and flags. The app refused before taking a provisional grant. Pointer, grant, and provider hashes remained unchanged. The picker-to-refusal check took 5,259 ms.
- **Physical alias remains inconclusive.** The attempted external-storage symlink returned `Operation not permitted`. In the second control, Files displayed the chosen synthetic folder, `catalogs`, `generations`, `objects`, `staging`, and the folder confirmation; it again returned the active `home:` URI rather than `content://com.android.externalstorage.documents/tree/primary%3ADocuments%2F{active-fixture}`. The distinct-alias and provisional read-release assertions were not reached.
- **Revocation passed on a separate synthetic tree.** The first attempt stopped on `LibraryProviderBusy`. After an ordinary Return to the retained Default library, the unchanged `actualFilesGrantReopensAfterActivityRecreationAndRevocationFailsClosed` test passed 1/1 in 6,483 ms of host elapsed time. It verified the reopened original digest, withdrew the fixture's persisted read grant during the copy, and refused subsequent access. Both unrelated mode-3 grants and all provider hashes remained unchanged. This does not establish a remount result.
- **Selected cold reopen passed.** An explicit cold launch of `MainActivity` took 1,336 ms (`TotalTime`), reopened the original album, and preserved its selection, grant and provider files.

## Acquisition and settlement

- **Start an empty library passed.** The genuine Files result for a separate, empty synthetic destination returned flags `0x000000C3`. Confirmation advanced activation 2 → 3 and added a mode-3 grant while preserving the original grant and both prior provider trees.
- **PNG navigation and empty cancellation passed.** A tap on the exact Downloads subfolder exposed the 25,934-byte PNG inside it. The visibility check took 14,861 ms. Back canceled the picker from Downloads; the app returned to **Imported: 0**, then exited the empty draft without changing the selected library. The earlier compiled five-save test failed upstream of selection and did not use a direct URI.
- **One-page save and private archive verified.** A real Files import was abandoned through **Leave this scan? → Abandon draft**. A separate import then saved one page and advanced activation 3 → 4. The first hierarchy showing **Saved pages: 1** was collected by a command begun 15,427 ms after the Save tap began and completed before the next command at 18,817 ms. Independent readback verified both archived originals against the input SHA-256, two source seals, the settlement seal, absence of the issuing live slot, the closed one-page catalog, and unchanged earlier provider bytes and grants.
- **First subsequent append failed.** Files selected the PNG and the edit wizard reached **Save album**. The app displayed “Storage work failed. Saved pages are retained. Check free space and retry or refresh.” Activation, provider inventory and grants were unchanged. The exception behind that message was not captured; the save was not replayed. A verified next write, five-save repetition, and append timings remain open.

## Lifecycle and remaining cases

Ordinary Return to Default advanced activation 4 → 5 without changing the provider inventory or the two retained grants. The isolated writer-death Move was withheld because the required app-and-test-process absence check did not pass after the revocation test; no Move writer was dispatched. True remount, interrupted-writer recovery, repeated Move/Return/Import, and the separate partial-copy refusal remain open.

The retained-guest gate was 15 GiB before launch (8 GiB floor plus 7 GiB reserve), measured under the shared allocator lock. Final admission measured 36,278,112,256 bytes free; after the run, 36,275,638,272 bytes remained with no growth violations. The two owned guest processes exited with code 0; the guest was stopped and released with both installed APKs and its disk intact. Timing is emulator- and workload-specific and includes observation overhead where stated.
