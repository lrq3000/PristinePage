# T08-UVDOC-DEVICE-01: LDPlayer qualification

**6 December 2026 — blocked before Android boot.** The [source review](uvdoc-curved-correction-review-81ac37a4.md) accepted the persistence and provider boundaries. The [device authorization](../../docs/specs/OPERATIONAL_PLAN.md#t08-uvdoc-device-01---uvdoc-curved-correction-qualification) is at `6dd0bec8c1773d30d2419cb667ce9e3f5d3de8ff`. The application and instrumentation sources at that commit match the accepted `81ac37a4b9d13fbaa0440694e8d5ca28f5c1e979`. This run produced a signed pair, but did not install it or exercise UVDoc on Android.

| Built artifact | Bytes | SHA-256 |
|---|---:|---|
| `app.pristinepage.debug` (`0.11.0-debug`, version code 29) | 254,844,515 | `6e127476aab3e6e2a37bc520adbccbe2b6631f6c89dec31db1e24418a5c86aa6` |
| `app.pristinepage.debug.test` | 5,061,988 | `66d3ef27b521d58f3bae122105f424247958d7cae025a14b76b961ad2557824c` |

`:app:assembleDebug :app:assembleDebugAndroidTest` passed with Gradle 9.3.1, strict offline dependency verification and the existing S-01/I-01 key. Both APK signatures matched certificate SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`. The package names, instrumentation target, absence of network permissions, 16 KiB ZIP alignment and absence of bundled UVDoc weights were checked on the actual APKs. The initial native-payload check compared stripped APK libraries to unstripped AAR libraries and failed. Replaying the NDK strip step on the two verified ARM64 ORT 1.32.0 inputs reproduced the packaged bytes. The cached private ONNX input matched 31,684,150 bytes and SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`; it was never transferred to a guest.

### Device attempt

1. A single `ldconsole add` under the shared allocation lock returned status 8 without output. Readback found exactly one new, stopped, uncloned registration at index 8. The creation-only recovery reused that registration. Both disk files were present; no second guest was added and no prior guest was overwritten. A host-side retention retry also refused an existing APK alias before touching the guest; the existing signed bytes were rehashed and reused.
2. The new guest's 4096 MiB setting and local-only ADB configuration were recorded. Before the allocator dispatched `launch`, its NAT helper exited. The exact helper log reported `FindNATNetworkByName: E_INVALIDARG (0x80070057)`; the host's read-only NAT inventory had no `LdNatNetwork8`. No global network or ADB settings were changed to work around this.
3. Final readback observed `isrunning=stop`, `list2` Android state `0` and player/VM PIDs `-1/-1`. The entire command history contained zero player launches and zero installs. The requested NAT process had exited and no process serving the owned network remained. The retained `data.vmdk` and `sdcard.vmdk` were each 36,765,696 bytes.
4. **Claim release remains unresolved.** The allocator recorded `launch_failed` on the instance and `released-with-unresolved-shutdown` on the slot, with a 4 GiB startup reservation. Its creation-only recovery requires an unknown index, while this generation already records index 8; its normal shutdown path requires two original runtime process identities, which never existed. The lead has the exact generation and private command receipts for reconciliation. A stopped guest is not proof of allocator release.

### Qualification status

Package absence was **not verified** inside Android. Neither APK was installed; installed sizes and hashes are unavailable. Model import, preview, accept/save/reopen, unchanged original bytes, JPEG export and decode, application refusal/cancellation, inference latency and peak process memory were **not reached**. The prelaunch failure is infrastructure evidence only. Keep the signed pair and the guest disk for a coordinated retry on this same registration. Before either install, require verified guest ownership, readiness, and positive absence of both packages.

Raw build, package, allocator and final observation receipts are retained in the worktree's ignored `.local-evidence/uvdoc-device/` directory. The exact signed pair is retained and pinned under `validation/raw/storage/picker-adapter-uvdoc-device-01/`. No release or integration decision is recorded here.
