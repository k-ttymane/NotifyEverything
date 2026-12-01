# Notify Everything 4.0 — security and verification review

Complete source project, replacing v3. The app ID stays `com.notifyeverything` and both the APK version code and Shizuku service version are 4. This is a one-time configuration utility, not a notification listener or persistent override.

## Build on Windows 11

1. Extract the ZIP and open `NotifyEverything-v4` (containing `settings.gradle`) in Android Studio.
2. Use your previously working SDK Platform 35, Build Tools 35.0.0, Gradle 8.11.1, Android Gradle Plugin 8.9.2 and Java 17 or compatible newer JDK. Shizuku API and Provider 13.1.5 are retrieved from the configured Gradle repositories. No new dependencies. The Gradle wrapper binaries are not bundled; use your existing local Gradle installation.
3. Sync and choose Build > Generate Bundle(s) / APK(s) > Generate APK(s), or run `gradle :app:assembleDebug` from the project directory.
4. Output: `app/build/outputs/apk/debug/app-debug.apk`. Install over v3 using the same debug signing key, or uninstall v3 first if Android rejects the signature.

## Use

Start Shizuku v13+ through wireless debugging or ADB (non-root shell UID 2000), open the app and connect. Run **Audit all packages — no changes** first. Save a baseline report if desired. Then press **Enable everything + pop up** and confirm. Apply performs its own preflight and refuses writes if inventory coverage/read checks fail. A second complete audit runs after the attempted changes; check the combined status and detailed ordinary/PCC/coverage sections. Keep the app open during the operation. Reports are diagnostic, not automatic rollback files. Revoke Shizuku access or stop Shizuku when finished.

The app targets all enumerated live channels, including system packages and accessible secondary users. It raises importance below High to 4, preserves higher priorities and existing sounds, adds default sound where absent, enables vibration, and attempts to enable app notifications and unblock groups. It also attempts these channel/group updates for validated PCC UID mappings. It does not change system-wide DND or heads-up settings, unlock critical importance protections, invent channels, or grant notification permission to sandbox UIDs. It reports the global heads-up override without changing it.

## Security and privacy

No network permission, no telemetry, no boot receiver, no background notification listener, no root requirement. The exported Shizuku provider retains its required signature-level platform permission. The privileged user service accepts reads and mutations only from the exact owning application UID; the shell controller may also shut it down. Reports stay in memory until explicitly exported via Android's file picker. Reports can contain package names, channel IDs, account identifiers and sound URIs. Review before sharing. Choose a local file destination if you do not want cloud storage. Do not distribute your own exported reports or private debug signing key.

## Independent audit caveats

The engine compares per-package/UID live channel counts from `dumpsys notification` with fresh Binder reads, in addition to enumerating packages and channels. Counts are not exact ID-set comparisons and snapshots are not atomic. Unexpected dump formats or unreadable inventories cause preflight to stop rather than silently proceeding. A channel that is created later is not covered. PCC permission status uses the installed owner's permission as a proxy, not proof of sandbox notification delivery. Apps without channels or with unavailable app permissions are reported separately. Protected system channels may remain below High. Runtime modes, grouping and notification rate limits can still suppress heads-up display. The global setting may be `null` (no explicit override). Read the full report; the app does not certify actual delivery.

## ADB fallback

Requires Python 3, `adb`, `javac`, and `d8` on PATH. Run `python adb_bulk.py` for a read-only audit; `python adb_bulk.py --apply` to request changes. It pins the selected device serial, refuses root ADB, and saves a local report. Temporary dex is removed on exit where possible. Select a single authorized device or set `ANDROID_SERIAL`. No Shizuku needed.

## Tests

Host-side parser and report escaping tests (no SDK required):

```
javac --release 8 -d test-classes app/src/main/java/com/notifyeverything/Engine.java tests/EngineTest.java
java -cp test-classes com.notifyeverything.EngineTest
```

Optionally append a local notification dump path to the Java command to test the real-device dump format. No private device dumps are bundled. See `SECURITY-AUDIT.md` for scope, findings and outstanding tests.
