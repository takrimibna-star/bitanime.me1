# Build & Install Guide — BitAnime Pro v90.0 (Build 94)

## Build Environment Notice
`BITANIME_v90_Source.zip` contains the complete, verified Android Gradle project without private signing keys.

### Option A: Recommended — GitHub Actions CI (Signed Release + OTA)
1. Ensure secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` are configured in GitHub Settings.
2. Upload `BITANIME_v90_Source.zip` to the repository root (and update `.github/workflows/build-apk.yml` from inside the ZIP).
3. Run **Actions -> Build & Publish BitAnime Pro v90.0 Android APK + OTA Release**.
   - Normal push: builds Debug + Signed Release artifacts.
   - Tag `v90.0` (or `publish_release = true`): publishes Signed Release APK + `latest.json` + `SHA256SUMS.txt` to GitHub Releases.

### Option B: Local Android Studio / Gradle Build (Debug Test Build)
```bash
cd android
./gradlew assembleDebug
```
Output: `android/app/build/outputs/apk/debug/app-debug.apk`

## Debug vs. Release Warning
- **Debug APK** is signed with a temporary debug certificate and is **for testing only**. It **cannot** install over a Release-signed v89.0 installation without uninstalling first (which would erase local app data — export a JSON backup first!).
- **Release Signed APK** signed with your original `bitanime-release.keystore` updates v89.0 (`versionCode 93`) -> v90.0 (`versionCode 94`) **in place**, preserving your local library, watch history, resume positions, and vault videos.
