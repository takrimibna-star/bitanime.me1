# BITANIME 90.0 — Honest Build & QA Report

**Audit Date:** 2026-12-01  
**Sandbox Capabilities:** Python 3 + OpenJDK 17 JRE (`java` only). **No `javac`, no Gradle, no Android SDK 35, no `apksigner`, no physical Redmi 13C 4G / Android 15 device, and no GitHub repository credentials.**  
No `NOT RUN` test has been promoted to `PASS`.

## 1. Automated Static Checks (Executed in Sandbox)
| # | Check | Status | Evidence |
|---|---|---|---|
| 1 | Authoritative baseline verified (`BITANIME_v90_Source_Safe.zip`) | **PASS** | `com.bitanime.pro`, `versionName "90.0"`, `versionCode 94`, `minSdk 23`, `targetSdk 35` |
| 2 | Zero private signing material or fallback passwords in source | **PASS** | 0 `signing/`, `.keystore`, `.jks`, `.p12`, or hardcoded password strings across entire archive |
| 3 | XML well-formedness (`AndroidManifest.xml`, `file_paths.xml`, `strings.xml`, layouts, drawables) | **PASS** | Parsed with `xml.etree.ElementTree`, 0 errors |
| 4 | Java syntax/brace balance (`MainActivity.java`, `BitAnimeOtaUpdater.java`, `BitAnimeHybridPlayer.java`, `BitAnimeVlcPlayerActivity.java`) | **PASS** | Balanced tokens & braces across all 4 Java sources; `blackScreenWatchdog` intact |
| 5 | HTML/JS syntax balance & unguarded DOM ID audit (`index.html`) | **PASS** | Balanced `<script>` tags, all patched JS functions & DOM element IDs verified |
| 6 | Navigation, bridge & storage preservation audit | **PASS** | Preserved 3-tab dock + Search + Settings gear, all 27 `bitanime_*` keys, `BitAnimeV11VaultDB`, and all legacy `@JavascriptInterface` methods |
| 7 | GitHub Actions workflow bash syntax (`bash -n`) & single-source version check | **PASS** | All `run: |` bash blocks passed `bash -n` with 0 errors |
| 8 | OTA manifest template JSON schema check (`updates/latest.json`) | **PASS** | Valid JSON; explicitly marked as CI placeholder template |

## 2. Build, Signing & Release Publication Checks (Blocked in Sandbox)
| # | Check | Status | Exact Reason |
|---|---|---|---|
| 9 | Clean Gradle `assembleDebug` (`Java 17` / `Gradle 8.11.1` / `SDK 35`) | **NOT RUN** | `javac`, `gradle`, and Android SDK 35 are absent in this sandbox (run via `.github/workflows/build-apk.yml`) |
| 10 | `apksigner verify` & `aapt dump badging` on Debug APK | **NOT RUN** | Requires Android Build-Tools `35.0.0` in GitHub Actions |
| 11 | Signed Release APK build & same-certificate fingerprint verification | **NOT RUN** | Private keystore is kept out of source & sandbox; requires GitHub Actions Secrets |
| 12 | Live GitHub Release publish (`latest.json`, `SHA256SUMS.txt`, Release APK) | **NOT RUN** | No GitHub remote/token in sandbox |

## 3. Physical Device Test Matrix (Redmi 13C 4G / Android 15) — **NOT RUN**
Run these checks on your phone once GitHub Actions produces the signed Release APK:
1. **In-Place Upgrade & Data Safety:** Export JSON backup from current app → install same-key signed Release APK → verify library, posters, watched flags, resume times, playlists, and offline vault videos survive intact.
2. **UI & Insets (Android 15):** Verify Home hero, shelves, 3-tab dock, detached Search, Settings scrollability, Details episode search/sort, delete confirmation (leaves gallery file untouched), and Weekly Schedule day counts/timezone without bottom-dock overlap.
3. **Hybrid Video Player:** Play short & long local MKV/MP4 files; verify seek, rotation, brightness/volume gestures, audio/subtitles, speed, PiP, background/foreground resume, external "Open with", and `HW`/`SW` fallback.
4. **End-to-End OTA Matrix:**
   - Up-to-date check on `v90.0` (Build 94) → shows "You are on the latest version".
   - Offline check → clear offline error; app stays usable.
   - Publish test `v90.1` (Build 95) signed with same key → verify Update Available, Release Notes, **Pause → force-close app → reopen → Resume**, **Discard** (deletes `.tmp`), SHA-256 verification, Android 15 "Install unknown apps" return flow, and user-confirmed install.
   - Negative security tests: corrupted SHA-256 (rejected + deleted), Debug-signed APK over Release app (signing-certificate mismatch rejected), lower `versionCode` (downgrade refused).

## 4. Known Issues & Open Prerequisites
- **No Compiled APK in This Handoff:** Because this environment lacks `javac`, Gradle, Android SDK 35, and the private signing key, `BitAnime-Pro-v90.0-Debug.apk` and `BitAnime-Pro-v90.0-Release-Signed.apk` must be built by GitHub Actions using `.github/workflows/build-apk.yml`.
- **`updates/latest.json` Is a Template Until CI Publishes:** Real `apkUrl`, `apkSizeBytes`, `sha256`, and `publishedAt` are generated automatically by GitHub Actions when a signed Release is published.
- **Public Keystore Exposure Risk:** If an older ZIP containing `signing/` was ever uploaded to a public repository, treat that key as compromised and plan a documented key-rotation migration (backup JSON → uninstall → fresh signed install → restore JSON).
