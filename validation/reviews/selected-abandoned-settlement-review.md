# Selected abandoned-draft settlement - independent review receipt

## Scope

Production commit `fb5615d9` (parent `33318c0c`, published main 0.9.6 / Android code 24) and the test/ledger follow-up `47d3fde5`. The change admits a retained non-empty `ABANDONED` Selected draft into the terminal-slot archive so the next draft can publish at the same library activation. The evaluated debug APK is `app/build/outputs/apk/debug/app-debug.apk`, SHA-256 `1bf09ba462ff061308bd5a5bf67a95c12122daff8cab30e2e70f536f11f5b3ee`, package `app.pristinepage.debug`, version `0.9.6-debug` / code 24, signed by the S-01 local development certificate (SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`).

Two fresh-context reviewers ran under OpenCode with DeepSeek V4.1 Flash 1017. The persistence reviewer read the settlement, namespace, binding, draft-store, receipt and test files and ran the focused SQLite and JVM checks read-only. The final-artifact auditor read the APK, evidence files, commits and guest record and ran the SQLite staging-schema tests. Neither reviewer modified a file or used the emulator.

## Persistence review

**Verdict: conditional pass.** No Critical finding and no confirmed normal-path unsafe admission. The published receipt remains bound to its exact review hash, generation and page set; retained abandoned imports are bound to their exact pages, sources, originals and seals; the archive move remains atomic and identity-checked. Confirmed residual limits:

- The ownership marker and process lock are count- and shape-checked, not bound to a specific transaction. Production operation owners are independent random IDs and the database has no link to them. The ledger now states this limit.
- A canceled `ImportSession` without a `FileTransaction` is admitted as a terminal session row. A canceled, quarantined or retried `FileTransaction` is still refused, so those retained bytes remain in the active slot. This is a deliberate fail-closed limit.
- A corrupt or tampered slot can retain a committed `BATCH`/`ITEM` row without page or file evidence; normal Room paths do not create one. This remains a residual exactness gap.
- The host tests exercise the SQL and the file accounting separately, not the integrated verifier. The device regression supplies the integrated normal-path proof.

Disposition: the ledger claims were corrected; a direct parent-predicate regression, a quarantined-retry negative `CASE` and an owner-count negative archive case were added; the normal path was exercised on the device. The residual limits remain open requirements, not passed behavior.

## Final artifact audit

**Verdict: no Critical; the core final-artifact claims are supported.** Confirmed: the local APK hash, package, version and S-01 signer; the activation-9 archive counts (3 `ABANDONED`, 1 `COMMITTED`, 2 committed `FileTransaction` rows, 6 sessions with 2 `CANCELED` and 4 `COMMITTED`, 2 pages, 2 private blobs); the archived `pristinepage-selected-atelier-archived-v2` seal for activation-9; the five unchanged original object hashes; the published catalog (1 document, 6 pages, 6 blob rows with 5 distinct hashes); the Open/Move/Return/reopen pointer activations 11/12/13/14; the diff scope; the focused 26-case JVM class; and the verified guest release.

Unverified in retained re-readable evidence: the device-side installed-byte hash and the post-Move source-library retention. Both were observed during the session (the installed `sha256sum` returned the APK hash, and the source folder retained its five objects), but the post-hoc readback claim hit the known offline ADB transport and was stopped and released without a fresh re-read. They are evidence-recording gaps, not demonstrated failures. A later readback attempt booted the guest but ADB stayed `offline`; one scoped reconnect did not recover it, and the claim was stopped and verified released.

Minor corrections: the matrix JSON pointer labels are now `grantId` and `admittedGenerationId` rather than the imprecise `generation`/`catalog`; the full data suite was rerun on the final tree and retained 1,388 JVM cases in 132 suites with no failures, errors or skips; the guest record's stale descriptive `note` is superseded by its current `stopped-released` state, verified shutdown and status note.

## Evidence

- Device settlement readback: `validation/raw/storage/picker-adapter-abandon-settle-023a8de6705f/abandon-settle-qualification.json`, `abandon-settle-journey.json`, `activation-9-atelier.sqlite`, `activation-10-tip.sqlite`, `activation-9-settlement.seal`.
- Settings matrix: `validation/raw/storage/picker-adapter-abandon-settle-023a8de6705f/settings-matrix-qualification.json` plus the `matrix-*`, `move-*`, `return-*` and `reconnect-*` UI dumps.
- Host checks: `validation/storage/test_atelier_stage_schema.py` (13 SQLite staging-schema cases), `data/src/test/kotlin/app/pristinepage/data/library/SelectedAtelierDraftNamespaceTest.kt` (26 selected draft-namespace cases), and the retained `data/build/test-results/testDebugUnitTest` full-suite XML (1,388 cases, 132 suites).
- Guest release: the shared allocator record for `agent-pristinepage-tree-26bc3f87dc4e` records `stopped-released`, no owner, no reservation, verified shutdown; the shutdown and recovery manifests are under `validation/raw/storage/picker-adapter-abandon-settle-shutdown-*` and `picker-adapter-abandon-settle-recover-*`.

## Limits

- The dedicated permission-loss/interrupted-import `Reconnect library` action was not induced. The matrix's fourth leg used the visible `Open this library` action from Default; that path is qualified, not the dedicated reconnect state.
- Canceled, quarantined and retried `FileTransaction` rows still refuse settlement by design.
- Ownership markers and process locks are not transaction-bound.
- The installed-byte and post-Move source-retention claims lack a retained post-hoc re-read.
- This receipt covers the normal-path device regression and the visible Settings matrix on the synthetic API 28 LDPlayer guest; it is not physical-device, performance, production-signing or publication acceptance.
