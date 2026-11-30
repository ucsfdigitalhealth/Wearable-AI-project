# WearableAI Android — BLE sync, CSV export, Dropbox, passive sensing

The Android app follows the screen hierarchy and CSV workflow on the [`ios` branch](https://github.com/ucsfdigitalhealth/Wearable-AI-project/tree/ios/ios/screenshots) and the sensor schema used by the [`data-pipeline` branch](https://github.com/ucsfdigitalhealth/Wearable-AI-project/tree/data-pipeline/backend). Android shows recorded values when available. The iOS screenshots use simulated data.

## Implemented

| Workflow | Android location | Status |
|---|---|---|
| Scan / connect / auto reconnect over Polar BLE | More → Device | Needs physical device test |
| Start / stop supported offline sensor streams | More → Device / Recording Settings | Needs device firmware test |
| Download offline PPG / ACC / GYRO / MAG / HR files | More → Sync Recordings | Needs physical device test |
| Export all or a custom date range, grouped per stream and day | More → Export to CSV | Daily export covered by unit tests |
| Share CSVs or save a single recording stream | More → Export to CSV / Recordings | Uses Android’s system share sheet and file picker |
| Dropbox OAuth2 PKCE and file selection | More → Upload to Dropbox | Requires study Dropbox app key and live account test |
| Foreground passive GPS, ACC/GYRO, step counter, screen and app state | More → Phone Data | Needs Android phone and permission test |
| Live HR, PPG and acceleration | More → Live Data | Needs wearable test |

This implementation does **not** claim production readiness, sustained 100-hour data validation, automatic cloud sync, or complete backend feature extraction. Ethan owns the Python analysis. No wearable hardware was available for testing in this environment.

## Build

1. Open **the `android/` directory** in Android Studio. Android 13+ (`minSdk 33`), JDK 21, Android SDK 35 required. Polar BLE SDK resolves through JitPack.
2. Sync Gradle. Install on a **physical Android phone** with Bluetooth. The Android Emulator cannot test the real Verity Sense BLE workflow.
3. Grant Bluetooth scan/connect permissions when prompted. The scan resumes after permission is granted.
4. Go to **More → Device**, scan and select the Verity Sense. Wait until offline recording is ready.
5. Start recording from Device. **More → Sync Recordings** stops active sensor recording, downloads it and saves daily CSVs.
6. Open **More → Export to CSV** to select streams and a time range. The export opens Android’s share sheet. Tap an exported file to choose where to save it. A custom range selects recording days, and the saved daily files include all recordings for those days.
7. Open **More → Phone Data** and turn on collection. Grant location permission. Android shows an ongoing foreground-service notification until collection stops.

> If testing with your **existing local Android Studio project**, copy/adapt these components to that project rather than replacing its `MainActivity` without comparing the current code.

## Dropbox setup

1. Register a Dropbox app with **App Folder** access and `files.content.write` scope. No app secret is used (OAuth2 PKCE).
2. Add `DROPBOX_APP_KEY=YOUR_PUBLIC_APP_KEY` to your local **`~/.gradle/gradle.properties`** (do not commit tokens or secrets). Rebuild the APK so the callback scheme matches.
3. Set the participant ID in **More → Study & Settings**. Open **More → Upload to Dropbox**, connect Dropbox and select the files to upload.
4. Destination: `/VeritySense_Study/<participant ID>/<YYYY-MM-DD>/<CSV filename>` relative to the Dropbox app's root. The user is asked to connect Dropbox **once per app process**, as credentials are intentionally held in memory only. Production needs encrypted credential persistence before auto-upload is implemented.
5. Files over 140 MB are rejected rather than silently failing the single-request Dropbox limit; add chunked upload sessions before full-day production recordings.

There are **no embedded Dropbox credentials**, no silent uploads, and no fake or simulated upload success. If the key is not configured, local CSV export still works.

## Schema

Polar samples use **semicolon** separators and match the headers in `backend/data/samples/` and the iOS `SessionCSV.swift`:

```
Phone timestamp;sensor timestamp [ns];channel 0;channel 1;channel 2;ambient
2000-01-01T00:00:00.000;0;100;101;102;10

Phone timestamp;sensor timestamp [ns];X [mg];Y [mg];Z [mg]
2000-01-01T00:00:00.000;0;30;0;1000
```

* The Polar `sensor timestamp [ns]` is **nanoseconds since UTC 2000-01-01**. No reinterpretation as Unix time.
* For offline recordings the displayed `Phone timestamp` is **reconstructed UTC time from the Polar sample timestamp**, not a measured phone receipt time; name retained for backend schema compatibility. This is important during cross-device validation.
* `ppg` uses Verity Sense's 3 optical channels and 1 ambient channel. Samples with fewer than four channels are skipped, as on iOS.
* ACC values are in milli-g; GYRO in degrees/second; MAG in gauss (according to SDK output conventions).
* HR rows use `Phone timestamp;sensor timestamp [ns];HR [bpm];PPI [ms];contact`, with multiple intervals joined by `|`.
* Phone passive files are **comma**-delimited, use `timestamp_ns` Unix epoch ns, and are named `phone_gps_*`, `phone_motion_*`, `phone_activity_*`, `phone_screen_*`.
* **Important discrepancy:** Ethan's `demo_ppg.txt` and `demo_acc.txt` contain ISO phone timestamps inconsistent with 2000-epoch sensor timestamps (for example `599628000000000000` ns maps to **2019-01-01 03:20 UTC**, not 2026-06-10). Verify the intended interpretation against actual Verity Sense files before running backend time-alignment analyses.

## Storage/report

- Internal local path: `files/Exports/YYYY-MM-DD/` inside the app sandbox; accessible through UI and exported via Storage Access Framework. No unnecessary external-storage permission.
- CSVs are written to a temporary `.partial` file then renamed; incomplete failed syncs do not overwrite previous finished CSV files.
- Daily exports use `<stream>_<yyyyMMdd>.csv`. Source files retain the sensor type, recording start and SHA-256 digest prefix of sensor ID and source path for deduplication.
- The app preserves originals of upgraded legacy phone CSVs in its private `LegacyPhoneData/` directory. Android supplies step counts and writes `unknown` for activity classification.
- Device recordings are **never deleted automatically** after sync; review the CSVs first.
- Data is **not encrypted at rest beyond Android application sandbox protections**. If studying identifiable health data or location data, obtain study-approved encryption, participant consent, access control, retention/deletion policy, and backend transfer safeguards before deployment.
- Upload requires explicit user interaction; Dropbox uses OAuth2 PKCE and Dropbox app-folder scope.
- Foreground phone collection stops on process death; Android battery management/location permissions can reduce sampling. This app does not claim always-on capture or full availability after device reboot.
- See `QA_CHECKLIST.md` for what must be demonstrated before a presentation or study rollout.

## Unit test

Run `gradle testDebugUnitTest assembleDebug` in `android/` using Gradle 8.9. The tests cover timestamp and CSV encoding, iOS-style daily grouping and date selection, HR/PPI formatting, and legacy phone CSV migration.
