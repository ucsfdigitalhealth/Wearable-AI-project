# Android QA checklist — what is implemented vs. verified

## Before presenting to Ali

- [ ] Open `android/` in Android Studio and confirm `assembleDebug` is green.
- [ ] Run unit tests with `gradle testDebugUnitTest`.
- [ ] On Android 13+ phone, grant Bluetooth permissions and scan the actual Polar Verity Sense.
- [ ] Verify connect, disconnect, reconnect, battery level, firmware and offline-recording readiness.
- [ ] Start PPG + ACC offline recording, move away from the phone, reconnect, stop, sync.
- [ ] Compare downloaded sample count/timestamps to Polar SDK reference output. Check units and UTC conversion.
- [ ] Sync the same recording twice. Verify one CSV per stream per day, one header per file, and no duplicate sample rows.
- [ ] Export a custom date range and verify stream selection, the daily filenames and Android's share sheet against the iPhone flow.
- [ ] Open resulting PPG/ACC CSVs in Ethan's Python loader and compare sample data and statistics.
- [ ] Confirm data files remain after app process restart; test low-storage error paths.
- [ ] Grant/revoke GPS and motion permissions, start phone collection, lock screen, move phone, stop.
- [ ] Check GPS, ACC, GYRO, step-counter and screen/app-state CSV contents. Test background recording with a visible notification.
- [ ] Register the study Dropbox app, configure public app key, connect via PKCE, upload a small CSV, verify remote folder structure.
- [ ] Test Dropbox authentication cancellation, network loss, invalid participant ID and large-file rejection.
- [ ] Establish encrypted storage, data governance, participant consent, transfer policy, and long-term retention before live participant data collection.

## Ownership / handoff

- Android Kotlin BLE, local CSV, foreground phone data, Android UI, Dropbox integration: **Aiden** — code drafted in this package, unverified on real devices.
- iOS SwiftUI app: **Beni** — reference branch `ios` and its screenshots.
- Backend CSV parsing, feature engineering and server storage: **Ethan** — reference branch `data-pipeline`.

## Known unfinished work

- Not integrated into Aiden's unpublished local Android Studio files.
- No real Polar Verity Sense or Dropbox account available for device/transfer verification.
- Verify live HR, PPG and acceleration charts on a physical sensor.
- No robust chunked Dropbox upload >140 MB, encrypted credential persistence, WorkManager background upload, or server-side feature extraction.
- No Phone Data scheduling over device reboot; Android foreground service is an opt-in, user-visible session.
