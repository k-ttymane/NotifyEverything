# Notify Everything (source project, NOT a built APK)

Android app for bulk enabling live notification channels and setting High importance, vibration and sound. Uses Shizuku (ADB shell or root), not accessibility or an internet service. Includes a scan-only mode, confirmation, per-channel verification and exportable report. System packages are included, and the engine attempts all Android user IDs returned by `pm list users`. It does not resurrect deleted channels or invent app-specific channels that do not exist yet. Apps lacking notification permission declarations, protected channels and restricted profiles may fail; the report lists errors. Android can still suppress heads-up alerts based on runtime conditions. No automatic undo. No persistent service or repeated override of preferences is intended.

## Build
Open this directory as a project in Android Studio, use JDK 17, install Android SDK Platform 35, and use Gradle 8.11.1 with Android Gradle Plugin 8.9.2. Sync dependencies (network required). Use Build > Build Bundle(s) / APK(s) > Build APK(s), or run `gradle :app:assembleDebug` with Gradle 8.11.1 installed. The debug APK is signed automatically and written to `app/build/outputs/apk/debug/app-debug.apk`. No Gradle wrapper binaries are included.

## Run
1. Install Shizuku from https://shizuku.rikka.app/download/ and start it via Wireless debugging (see https://shizuku.rikka.app/guide/setup/).
2. Install the built APK, open Notify Everything, connect and grant Shizuku access.
3. Scan, optionally save the baseline report, then choose Enable everything + pop up. Save the resulting report.
4. Revoke Shizuku access and stop Shizuku when finished. Rerunning apply overrides manually silenced categories again.

## ADB-only alternative
The exact same engine can be run with no app or Shizuku. With JDK 17 and Android SDK Build Tools (`d8`) on PATH, run the included `adb_bulk.py` using Python 3. Dry run: `python adb_bulk.py`. Apply: `python adb_bulk.py --apply`. The report is written locally. ADB must see exactly one authorized device (or set ANDROID_SERIAL).

## Verification status
The pure Java engine was compiled using javac. Full Android build, Shizuku binding, and actual firmware behavior have not been tested in this environment. No APK is included. The source is a best-effort implementation, not a guarantee of successful modification of every channel. A report with errors is not proof that all notifications were enabled. Check global notification organizer, cooldown, Do Not Disturb and vibration settings separately.
