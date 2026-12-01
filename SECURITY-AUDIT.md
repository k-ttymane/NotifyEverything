# Source audit — v3 to v4

Scope: v3 ZIP, Java engine, Activity, privileged Shizuku service, AIDL interface, manifest, Gradle settings, and Python ADB launcher. Manual source review and host-side tests; not an independent security certification.

| Finding | Change in v4 |
| --- | --- |
| Privileged Binder methods trusted any holder of the Binder | Enforce exact app UID before clearing Binder identity. Use Shizuku v13+ Context constructor; refuse root backend. Shutdown permits the owning app or shell controller only. |
| Incomplete channel inventory could be treated as success | Strict per-user package parsing; independent per-package/UID channel-count reconciliation against notification service preferences; abort Apply on unreadable or mismatched preflight; combined final audit and baseline. |
| PCC scanning used an entire notification dump without checking section boundaries | Parse the installed PackagePreferences section only; validate PCC owner UID and package before writing; report unmapped live records. No active notification contents are included in the report. |
| PCC groups were read but not unblocked | Attempt updates only for validated PCC records; re-read group status and channels. |
| Blanket fallback `pm grant` repeatedly tried packages without notification permission | Remove redundant shell grant fallback; use notification service API and verify, report unavailable/denied state. This avoids modifying permission flags by hand. |
| Unbounded subprocess waits and output | Concurrent command reader, 60-second output deadline, 5-second exit deadline, 32 Mi-character command limit and cleanup. Binder call time itself is not bounded. |
| Log injection from channel IDs or exceptions | Escape control and Unicode format characters in report fields. Reports remain human-readable diagnostics, not a signed or structured security log. |
| Private reports could be exported without a warning | Explicit warning, user-selected destination, immutable export snapshot, background file write, no automatic report persistence. No network permission or app backup. |
| UI could get stuck connecting or accept malformed report length | Connection timeout, Shizuku death listener, recheck permission before operation, strict chunk sizing, bounded report transfer, no automatic retries or writes on launch. |
| ADB fallback could switch device and leaked report text to terminal | Pin serial, check shell UID, random temporary path, read-only device dex, exclusive report file, cleanup in finally. No shell=True. Windows file ACLs are inherited, not guaranteed private by mode 0600. |
| Maintainability | Expanded Activity/service, named constants, comments on privileged boundaries, inventory parser and limitations, shared strict inventory helper, host-side regression tests. Remaining reflective engine code retains some compact legacy formatting. |

## Verification performed

- Java engine compiled using `javac --release 8 -Xlint:all,-options` with no source warnings.
- Host-side parser regression tests: ordinary/PCC counts, deleted records, section boundaries, truncated dump rejection, control character escaping.
- The user's supplied notification dump was tested locally: 523 live channels across 694 preference records (including empty records). No private fixture is distributed.
- Python syntax check, XML parse, ZIP CRC integrity check.

## Still requires real-device verification

- Full Gradle APK build, merged manifest inspection, Android lint, dependency vulnerability scan, and device testing of Shizuku's Context UID and caller checks. The Android SDK and Gradle are unavailable in the review environment. No APK is included.
- Run the read-only audit first; confirm correct counts and check service authorization. Try Apply only after reviewing the results. Android hidden APIs and dumpsys formatting are not stable contracts. The strict preflight may abort if the device does not match the expected format, if channels change mid-scan, or if permissions cannot be read.
- The 51 previously protected channels cannot be assumed writable. The ten previously missed PCC channels are not yet proven writable. App-wide permission exceptions remain possible. No automatic undo, no atomic settings transaction, no guarantee that all future channels or all heads-up notifications will be configured. The baseline report is diagnostic and cannot be imported to restore settings.
- The app does not continuously monitor or reapply settings. Reports have a transfer length limit but are assembled in memory. The shell worker can be interrupted by process/device shutdown; a new audit is necessary after interruption.

Shizuku UserService documentation: https://github.com/RikkaApps/Shizuku-API/blob/master/README.md
