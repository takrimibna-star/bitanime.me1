# BITANIME signing security

This source bundle intentionally excludes every release keystore, Base64 keystore copy, signing-info file, and signing password.

For a signed release, store these values only as protected GitHub Actions secrets:
- KEYSTORE_BASE64
- KEYSTORE_PASSWORD
- KEY_ALIAS
- KEY_PASSWORD

The Android project is configured to read them from the build environment. Never paste the keystore, Base64 text, passwords, or signing information into Gemini, a public repository, issue tracker, or build artifact. Keep a separately encrypted offline backup.

If a signing key has already been published or shared with an untrusted party, treat it as compromised. Do not casually replace it: an installed Android app normally requires the same signing identity for in-place updates. Plan any key rotation and migration deliberately.
