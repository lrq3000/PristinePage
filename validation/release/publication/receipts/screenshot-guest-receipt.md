# Screenshot guest receipt — sanitized

Date: 2026-12-09. Historical store-screenshot guest; this is not the corrected-release proof guest (`agent-pristinepage-batch-94ebea5ddec3`, index 1, `emulator-5556`).

| Field | Value |
| --- | --- |
| Guest name | `agent-pristinepage-t12-018ccbbe3fbc` |
| Guest index | 2 |
| Backend | LDPlayer 9, Android 9 / API 28 |
| Serial | `emulator-5558` |
| App | Retained 0.18.0-debug APK SHA-256 `d7972f76f76dccec1f803c9c9eb46f0398063aaf67b97b242fe2499b94429ec7`, 255,338,466 bytes |
| Claim | Exclusive, through the existing shared LDPlayer allocator |
| Shutdown | Verified for both original runtime processes; usage released |
| Removal | `ldconsole remove --index 2`, exit 0 |
| Absence | Guest name absent from `list2`; `vms/leidian2` absent |
| Guest disk | 2,789,448,476 bytes before removal |
| Free-space delta | +2,788,589,568 bytes, measured on the LDPlayer volume |
| Allocation record | Updated to `removed`, `storageDeleted=true`, with the retirement receipt path |
| Preserved | Guest 0 (base) and guest 1 (another session's batch guest) were not touched |

The raw allocator transcript, UI dumps, screenshots and `guest-retirement.json` are retained in the worktree's ignored `.local-evidence/`; this sanitized receipt omits workstation-specific path strings.

Capture limits: five draft screenshots were retained. Album/editor/export captures were not obtained because two later boots of the same guest failed ADB readiness after successful boots; the guest was retired instead of being repeatedly re-provisioned. No feature acceptance was re-run for screenshots.
