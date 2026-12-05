# BITANIME 90.0 — Changelog & File-by-File Summary

## Release Metadata
- `applicationId`: `com.bitanime.pro`
- `versionName`: `90.0` (candidate release baseline; bump to `90.1` / `versionCode 95` once `90.0` is published)
- `versionCode`: `94`

## File-by-File Changes
- `android/app/src/main/java/com/bitanime/pro/BitAnimeOtaUpdater.java`
  - Added persistent partial-download metadata (`ota_partial_meta.json`) so interrupted or paused downloads survive app/process restart and resume safely.
  - Added strict HTTP `206` `Content-Range` parsing (`parseContentRange`) before appending bytes.
  - Split **Pause** (`pauseDownload`) from **Cancel & Discard** (`cancelAndDiscardDownload`).
  - Added `AtomicBoolean checkRunning` guard against duplicate concurrent checks.
  - Added HTTPS + trusted GitHub release/CDN host redirect verification (`isAllowedHostTransition`).
  - Added `onHostActivityResumed()` to handle Android 8–15 "Install unknown apps" return flow automatically.
- `android/app/src/main/java/com/bitanime/pro/MainActivity.java`
  - Wired `otaUpdater.onHostActivityResumed(this)` inside `onResume()`.
  - Exposed `otaPauseDownload()` on `BitAnimeNativeBridge` while keeping all 36 legacy bridge methods intact.
- `android/app/src/main/assets/public/index.html`
  - Added honest **Pause**, **Resume**, and **Discard** controls + **Required** (`mandatory`) badge + Package/Version **About** row in Settings.
  - Made Settings popover cleanly scrollable (`max-h: 78dvh`) on compact phones like Redmi 13C 4G.
  - Refined Home Hero controls and bottom clearance so the preserved 3-tab dock never covers hero thumbnails or bottom rows.
- `.github/workflows/build-apk.yml`
  - Reads `versionCode` and `versionName` dynamically from `android/app/build.gradle` (single source of truth).
  - Fails fast if any `signing/` folder, keystore file, or hardcoded password exists in source.
  - Verifies OTA updater safeguards (`parseContentRange`, `onHostActivityResumed`) and `blackScreenWatchdog` before building.
- `docs/V90_SOURCE_AUDIT.md`, `docs/V90_OTA_SETUP.md`, `docs/V90_QA_REPORT.md`, `docs/V90_CHANGELOG.md`, `BUILD_AND_INSTALL.md`, `updates/latest.json`
  - Updated with honest `PASS / FAIL / NOT RUN` audit results, known issues list, and safe CI setup instructions.
