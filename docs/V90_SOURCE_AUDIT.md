# BITANIME 90.0 — Source & OTA Audit Summary

**Authoritative Baseline Inspected:** `BITANIME_v90_Source_Safe.zip` (`com.bitanime.pro`, `versionName 90.0`, `versionCode 94`, `minSdk 23`, `compileSdk/targetSdk 35`, Java 17)  
**Signing Hygiene:** Verified zero `signing/` directory, zero `.keystore`/`.jks`/`.p12` files, and zero fallback keystore credentials in `android/app/build.gradle`.

## Preserved Architecture & Data
- **Hybrid Android Shell:** `MainActivity.java` + `WebViewAssetLoader` loading `android/app/src/main/assets/public/index.html`.
- **Native Players:** `BitAnimeHybridPlayer.java` (`blackScreenWatchdog` preserved) + `BitAnimeVlcPlayerActivity.java` (LibVLC `3.6.0` + Media3 ExoPlayer `1.4.1`).
- **Navigation:** Preserved familiar 3-tab bottom dock (`Home`, `Weekly`, `My List`), detached Search button, and top-right Settings gear (`#topSettingsBtn`). No Profile tab added.
- **Storage & Bridge:** All 27 `bitanime_*` `localStorage` keys, IndexedDB `BitAnimeV11VaultDB`, private vault copy/delete/byte-count safeguards, and all existing `@JavascriptInterface` bridge methods preserved intact.

## OTA Audit Findings Resolved in This Pass
1. **Persistent Resume Across Restart:** Replaced blind `.tmp` deletion in `cleanupOldFilesAsync()` with `ota_partial_meta.json` validation (tied to `versionCode` + `expectedSha256` + 7-day expiry). Valid partials now survive app restart and surface a **Resume** button.
2. **HTTP 206 `Content-Range` Validation:** Added `parseContentRange()` to verify the server starts at exact `existingBytes` before appending; mismatches cleanly restart from byte 0.
3. **Explicit Pause vs. Discard:** Added `otaPauseDownload()` (preserves partial `.tmp` + metadata) alongside `otaCancelDownload()` / **Discard** (explicitly deletes partial `.tmp` + metadata).
4. **Concurrent Check Guard:** Added `AtomicBoolean checkRunning` preventing duplicate parallel update checks.
5. **Trusted Redirect Validation:** Enforced HTTPS-only + trusted GitHub release/CDN host transitions during redirects and manifest APK URL validation.
6. **Android 15 Unknown-Apps Return Flow:** Added `onHostActivityResumed()` in `BitAnimeOtaUpdater.java` wired to `MainActivity.onResume()` so returning from "Install unknown apps" automatically re-checks permission and continues installation.
7. **Mandatory Update Policy:** Surfaced real `Required` badge + toast when `mandatory: true` or `installedVersionCode < minimumSupportedVersionCode`, without attempting silent install or blocking offline local playback.
8. **CI Single Source of Truth:** Updated `.github/workflows/build-apk.yml` to parse `versionCode`/`versionName` directly from `android/app/build.gradle` and block builds if any keystore or hardcoded password ever appears in source.
