# BITANIME 90.0 — OTA Configuration & Publishing Guide

> **Security Rule:** Never commit `.keystore`, `.jks`, `.p12`, Base64 key dumps, or passwords into the repository or share them in chat. Use GitHub Actions Repository Secrets only.

## 1. Configure GitHub Actions Secrets (Exact Names)
In your GitHub repository go to **Settings → Secrets and variables → Actions → New repository secret** and set these 4 secrets using your existing permanent release keystore:
1. `KEYSTORE_BASE64` — Base64-encoded release keystore file
2. `KEYSTORE_PASSWORD` — Keystore password
3. `KEY_ALIAS` — Signing key alias
4. `KEY_PASSWORD` — Key password

### If Your Old Signing Key Was Previously Exposed
If an older archive containing the private keystore was ever pushed to a public repository:
- Understand that Android requires the **same certificate** for in-place updates; rotating to a new keystore will require users to export a JSON backup from Settings, uninstall the old app, install the newly signed APK, and import their backup.
- Plan any key rotation deliberately with a clear notice; never silently swap keys mid-channel.

## 2. How Endpoint Injection Works
- During GitHub Actions builds, `BITANIME_OTA_REPO` is populated from `${{ github.repository }}`, injecting:
  - `ota_manifest_url`: `https://github.com/<OWNER>/<REPO>/releases/latest/download/latest.json`
  - `ota_releases_page_url`: `https://github.com/<OWNER>/<REPO>/releases`
- Local builds without `BITANIME_OTA_REPO` cleanly display **"OTA not configured in this build"** instead of faking an "up to date" state.
- For **public** GitHub repositories, no token is needed or embedded in the APK. For **private** repositories, host `latest.json` and the signed APK on a public HTTPS server or authenticated backend — never embed a GitHub PAT in the APK.

## 3. Publish a Signed OTA Release (`v90.0`)
1. Upload `BITANIME_v90_Source_Safe.zip` (no `signing/` folder) to `main` and ensure `.github/workflows/build-apk.yml` matches the workflow inside the ZIP.
2. Push tag `v90.0` (or run **Actions → Build & Publish BitAnime Pro v90.0 → Run workflow** with `publish_release = true`).
3. Verify the workflow publishes `BitAnime-Pro-v90.0-Release-Signed.apk`, real `latest.json` (with exact SHA-256 and byte size), and `SHA256SUMS.txt` under GitHub Releases.
4. For testing an actual OTA upgrade path, bump `versionName` to `90.1` and `versionCode` to `95` in `android/app/build.gradle`, publish tag `v90.1`, and run **Settings → App Updates → Check for Updates** on the installed signed `v90.0` build.
