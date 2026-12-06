# T08-UVDOC-DEVICE-01: LDPlayer qualification

**6 December 2026 — one authorized launch, forwarding verified, stopped before ADB.** The [source review](uvdoc-curved-correction-review-81ac37a4.md) accepted the persistence and provider boundaries. The [device authorization](../../docs/specs/OPERATIONAL_PLAN.md#t08-uvdoc-device-01---uvdoc-curved-correction-qualification) is at `6dd0bec8c1773d30d2419cb667ce9e3f5d3de8ff`. The application and instrumentation sources at that commit match the accepted `81ac37a4b9d13fbaa0440694e8d5ca28f5c1e979`. The signed pair was not installed. The guest and both network helpers have stopped, the allocator claim is released, and the disks are retained.

| Built artifact | Bytes | SHA-256 |
|---|---:|---|
| `app.pristinepage.debug` (`0.11.0-debug`, version code 29) | 254,844,515 | `6e127476aab3e6e2a37bc520adbccbe2b6631f6c89dec31db1e24418a5c86aa6` |
| `app.pristinepage.debug.test` | 5,061,988 | `66d3ef27b521d58f3bae122105f424247958d7cae025a14b76b961ad2557824c` |

`:app:assembleDebug :app:assembleDebugAndroidTest` passed with Gradle 9.3.1, strict offline dependency verification and the existing S-01/I-01 key. Both APK signatures matched certificate SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`. The package names, instrumentation target, absence of network permissions, 16 KiB ZIP alignment and absence of bundled UVDoc weights were checked on the actual APKs. The initial native-payload check compared stripped APK libraries to unstripped AAR libraries and failed. Replaying the NDK strip step on the two verified ARM64 ORT 1.32.0 inputs reproduced the packaged bytes. The cached private ONNX input matched 31,684,150 bytes and SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`; it was never transferred to a guest.

### Initial prelaunch refusal

1. A single `ldconsole add` under the shared allocation lock returned status 8 without output. Readback found exactly one new, stopped, uncloned registration at index 8. The creation-only recovery reused that registration. Both disk files were present; no second guest was added and no prior guest was overwritten. A host-side retention retry also refused an existing APK alias before touching the guest; the existing signed bytes were rehashed and reused.
2. The new guest's 4096 MiB setting and local-only ADB configuration were recorded. Before the allocator dispatched `launch`, its NAT helper exited. The exact helper log reported `FindNATNetworkByName: E_INVALIDARG (0x80070057)`; the host's read-only NAT inventory had no `LdNatNetwork8`. No global network or ADB settings were changed to work around this.
3. Final readback observed `isrunning=stop`, `list2` Android state `0` and player/VM PIDs `-1/-1`. The entire command history contained zero player launches and zero installs. The requested NAT process had exited and no process serving the owned network remained. The retained `data.vmdk` and `sdcard.vmdk` were each 36,765,696 bytes.
4. At that checkpoint, claim release was unresolved. The allocator recorded `launch_failed` on the instance and `released-with-unresolved-shutdown` on the slot, with a 4 GiB startup reservation. The lead subsequently authorized reconciliation on that exact generation and one launch of the same guest.

### Same-guest reconciliation and launch

Guest `agent-pristinepage-uvdoc-5864224bedf6`, index `8`, generation `8bdf9e26-e392-4447-8a92-cf5dc5937cfd`. Under the allocator lock, the runner rechecked the generation and slot, stopped registration, empty runtime process list, 4096 MiB guest configuration, local-only ADB setting, and absence of an engine and network for index 8. Before launch it verified resource headroom. It did not issue another guest `add`.

| UTC | Command or observation | Result |
|---|---|---|
| 08:39:36 | `VBoxManage natnetwork add --netname LdNatNetwork8 --network 172.16.1.0/24 --ipv6 on --dhcp on --enable` | Exit 0. Readback matched network 7: gateway `172.16.1.1`, IPv6 prefix `fd17:625c:f037:1001::/64`, IPv6/DHCP/network enabled, default loopback mapping `127.0.0.1=2`. Other network listings were unchanged. |
| 08:39:37 | `VBoxNetNAT.exe --network LdNatNetwork8 --trunk-type whatever --ip-address 172.16.1.1 --netmask 255.255.255.0` | One explicit engine start, PID 87076. Its identity and interface initialization were verified before launch. |
| 08:41:11 | `ldconsole launch --index 8` | One dispatch, exit 0. The first log/listing observation began immediately; neither the runner nor the operator added a forwarding rule. |
| 08:41:44 | Engine log and `VBoxManage list natnets` | The log recorded `Event: Add IPv4 port-forwarding rule "tcp_5555_8": TCP :5571 -> 172.16.1.5:5555`; the listing simultaneously contained `tcp_5555_8:tcp:[]:5571:[172.16.1.5]:5555`. |
| 08:41:44 | Runner's post-forwarding engine check | **Runner failure.** PID 87076 was still alive with its original start identity. A second process, PID 81508, now had the same executable and network-8 arguments. The runner required exactly one matching PID, although the authorized gate required the rule and a live, identified engine. The assertion stopped the run before the first ADB command. This does not establish an ADB or application failure. |
| 08:41:45–48 | `ldconsole quit --index 8` followed by process and allocator readback | Player PID 27560 and VM PID 85256 both exited with code 0; `isrunning=stop`. The original generation became `stopped-released`, owner null, reservation zero; the slot read back `released`. |
| 08:42:28 | `VBoxManage natnetwork stop --netname LdNatNetwork8` | Exit 0. Both network-8 helpers exited with code 0 and none remained. Network definitions were unchanged, including enabled network 8. Guest disks remained: `data.vmdk` 498,663,424 bytes and `sdcard.vmdk` 38,469,632 bytes. |

### Qualification status

No ADB command ran, so `emulator-5570`, boot completion, API/ABI and package absence were **not verified**. Neither APK was installed; installed sizes and hashes are unavailable. Model import, preview, accept/save/reopen, unchanged original bytes, JPEG export and decode, application refusal/cancellation, inference latency and peak process memory were **not reached**. The one authorized launch was used. A future run needs separate launch authority. To avoid repeating the runner failure, verify the original helper's PID/start identity and the live forwarding rule independently of the count of other helpers for the same network; keep the guest ownership, serial, readiness and package-absence gates.

Raw build, package, allocator and final observation receipts are retained in the worktree's ignored `.local-evidence/uvdoc-device/` directory. The exact signed pair is retained and pinned under `validation/raw/storage/picker-adapter-uvdoc-device-01/`. No release or integration decision is recorded here.
