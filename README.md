# BitAnime Pro v90.0 (Build 94) — Android Hybrid Streaming & Offline Vault

## Verified App Metadata
- **Application ID:** `com.bitanime.pro`
- **Version Name:** `90.0`
- **Version Code:** `94`
- **minSdk / compileSdk / targetSdk:** `23` / `35` / `35`
- **Stack:** Java 17, Gradle 8.11.1, AndroidX WebKit, LibVLC `3.6.0`, Media3 ExoPlayer `1.4.1`

## What's New in v90.0
- Native Android OTA update client (`BitAnimeOtaUpdater.java`) with HTTPS manifest fetch, resumable download, SHA-256 verification, package & signing-certificate match, and Android user-confirmed install.
- Automated GitHub Releases OTA publishing workflow (`.github/workflows/build-apk.yml`).
- Restrained Premium Dark Streaming UI refresh (`#090A0F` / `#151821` / `#F02D65`) preserving familiar v89 navigation.
- Episode search/sort, delete confirmation safety, timezone-aware Weekly Schedule, and managed vault storage readout.

See `BUILD_AND_INSTALL.md`, `docs/V90_SOURCE_AUDIT.md`, `docs/V90_OTA_SETUP.md`, and `docs/V90_QA_REPORT.md` for full details.
