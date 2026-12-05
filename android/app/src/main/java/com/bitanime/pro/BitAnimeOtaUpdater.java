package com.bitanime.pro;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Production-hardened Native Android OTA Update Client for BITANIME 90.0.
 *
 * Guarantees:
 * - HTTPS-only manifest & APK fetch with trusted release-host redirect validation.
 * - Persistent resumable partial downloads across app/process restarts (validated via Content-Range).
 * - Explicit Pause (keeps partial progress) vs Cancel & Discard (deletes partial file + metadata).
 * - Duplicate concurrent request protection for both update check and download.
 * - Exact SHA-256 verification + package ID + monotonic versionCode + installed signing-certificate verification.
 * - Android 8–15 unknown-app install permission return handling & user-confirmed installer only (never silent).
 */
public class BitAnimeOtaUpdater {

    public interface EventSink {
        void onOtaEvent(JSONObject payload);
    }

    private static final String PREFS_NAME = "bitanime_ota_prefs";
    private static final String KEY_AUTO_CHECK = "ota_auto_check_enabled";
    private static final String KEY_LAST_CHECK_TS = "ota_last_check_ts";
    private static final String PARTIAL_META_FILE = "ota_partial_meta.json";
    private static final int MAX_MANIFEST_BYTES = 262144; // 256 KB upper bound
    private static final long STORAGE_SAFETY_MARGIN = 35L * 1024L * 1024L; // 35 MB cushion
    private static final long PARTIAL_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L; // 7 days

    private static final Set<String> TRUSTED_GITHUB_HOSTS = new HashSet<>(Arrays.asList(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "codeload.github.com"
    ));

    private static final Pattern CONTENT_RANGE_PATTERN =
        Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);

    private final Context appContext;
    private final EventSink sink;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean checkRunning = new AtomicBoolean(false);
    private final AtomicBoolean downloadRunning = new AtomicBoolean(false);
    private final AtomicBoolean pauseRequested = new AtomicBoolean(false);
    private final AtomicBoolean discardRequested = new AtomicBoolean(false);
    private final AtomicBoolean awaitingInstallPermission = new AtomicBoolean(false);

    private volatile File verifiedApkFile = null;
    private volatile int verifiedVersionCode = -1;
    private volatile String verifiedVersionName = "";

    public BitAnimeOtaUpdater(Context context, EventSink sink) {
        this.appContext = context.getApplicationContext();
        this.sink = sink;
        cleanupOldFilesAsync();
    }

    private SharedPreferences prefs() {
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isAutoCheckEnabled() {
        return prefs().getBoolean(KEY_AUTO_CHECK, false);
    }

    public void setAutoCheckEnabled(boolean enabled) {
        prefs().edit().putBoolean(KEY_AUTO_CHECK, enabled).apply();
    }

    public String getManifestUrl() {
        try {
            int resId = appContext.getResources().getIdentifier("ota_manifest_url", "string", appContext.getPackageName());
            if (resId != 0) {
                String v = appContext.getString(resId);
                return v != null ? v.trim() : "";
            }
        } catch (Exception ignored) {}
        return "";
    }

    public String getReleasesPageUrl() {
        try {
            int resId = appContext.getResources().getIdentifier("ota_releases_page_url", "string", appContext.getPackageName());
            if (resId != 0) {
                String v = appContext.getString(resId);
                return v != null ? v.trim() : "";
            }
        } catch (Exception ignored) {}
        return "";
    }

    public int getInstalledVersionCode() {
        try {
            PackageInfo pi = appContext.getPackageManager().getPackageInfo(appContext.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) pi.getLongVersionCode();
            }
            return pi.versionCode;
        } catch (Exception e) {
            return 94;
        }
    }

    public String getInstalledVersionName() {
        try {
            PackageInfo pi = appContext.getPackageManager().getPackageInfo(appContext.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "90.0";
        } catch (Exception e) {
            return "90.0";
        }
    }

    public JSONObject getStatusJson() {
        JSONObject o = new JSONObject();
        try {
            String mUrl = getManifestUrl();
            String rUrl = getReleasesPageUrl();
            int installedCode = getInstalledVersionCode();
            o.put("applicationId", appContext.getPackageName());
            o.put("versionName", getInstalledVersionName());
            o.put("versionCode", installedCode);
            o.put("otaConfigured", isValidHttpsUrl(mUrl));
            o.put("manifestUrl", mUrl);
            o.put("releasesPageUrl", rUrl);
            o.put("autoCheckEnabled", isAutoCheckEnabled());
            o.put("lastCheckTs", prefs().getLong(KEY_LAST_CHECK_TS, 0L));
            o.put("checking", checkRunning.get());
            o.put("downloading", downloadRunning.get());
            o.put("awaitingInstallPermission", awaitingInstallPermission.get());
            boolean ready = verifiedApkFile != null && verifiedApkFile.exists() && verifiedVersionCode > installedCode;
            o.put("readyToInstall", ready);
            o.put("readyVersionName", ready ? verifiedVersionName : "");
            o.put("readyVersionCode", ready ? verifiedVersionCode : -1);

            JSONObject partial = readValidPartialMeta(installedCode);
            if (partial != null) {
                File tf = new File(getOtaDir(), partial.optString("tmpFileName", ""));
                if (tf.exists() && tf.length() > 0) {
                    o.put("hasResumablePartial", true);
                    o.put("partialVersionName", partial.optString("versionName", ""));
                    o.put("partialVersionCode", partial.optInt("versionCode", -1));
                    o.put("partialBytes", tf.length());
                    o.put("partialTotalBytes", partial.optLong("totalBytes", -1L));
                    o.put("partialApkUrl", partial.optString("apkUrl", ""));
                    o.put("partialSha256", partial.optString("expectedSha256", ""));
                    o.put("partialAssetName", partial.optString("assetName", ""));
                } else {
                    o.put("hasResumablePartial", false);
                }
            } else {
                o.put("hasResumablePartial", false);
            }

            Set<String> certs = getInstalledCertSha256Set();
            o.put("installedCertSha256", certs.isEmpty() ? "" : certs.iterator().next());
        } catch (Exception ignored) {}
        return o;
    }

    public void checkForUpdates(final boolean userInitiated) {
        if (!checkRunning.compareAndSet(false, true)) {
            if (userInitiated) {
                emitState("CHECKING", "Update check already in progress...", null);
            }
            return;
        }
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String manifestUrl = getManifestUrl();
                if (!isValidHttpsUrl(manifestUrl)) {
                    emitState("NOT_CONFIGURED", "OTA update endpoint is not configured in this build. Build via GitHub Actions on your repository to enable in-app updates.", null);
                    return;
                }
                if (!isNetworkConnected()) {
                    emitState("ERROR", "No internet connection. Connect to the internet and try again.", null);
                    return;
                }

                emitState("CHECKING", "Checking for updates...", null);

                conn = openHttpsConnectionWithRedirects(manifestUrl, 9000, 12000, 0L);
                int code = conn.getResponseCode();
                if (code == 403 || code == 429) {
                    emitState("ERROR", "GitHub rate limit reached (HTTP " + code + "). Try again later or open the Releases page.", null);
                    return;
                }
                if (code == 404) {
                    emitState("ERROR", "No published update manifest (latest.json) was found on the release channel yet.", null);
                    return;
                }
                if (code < 200 || code >= 300) {
                    emitState("ERROR", "Update server returned HTTP " + code + ".", null);
                    return;
                }

                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int total = 0;
                try (InputStream is = new BufferedInputStream(conn.getInputStream())) {
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        total += n;
                        if (total > MAX_MANIFEST_BYTES) {
                            emitState("ERROR", "Update manifest exceeded maximum allowed size (256 KB).", null);
                            return;
                        }
                        baos.write(buf, 0, n);
                    }
                }

                String raw = baos.toString(StandardCharsets.UTF_8.name());
                JSONObject manifest = new JSONObject(raw);
                int remoteCode = manifest.optInt("versionCode", -1);
                String remoteName = manifest.optString("versionName", "").trim();
                String apkUrl = manifest.optString("apkUrl", "").trim();
                String sha256 = manifest.optString("sha256", "").trim().toLowerCase(Locale.US);
                String assetName = manifest.optString("apkAssetName", "BitAnime-Pro-Update.apk").trim();
                int minSupported = manifest.optInt("minimumSupportedVersionCode", 1);
                boolean mandatoryFlag = manifest.optBoolean("mandatory", false);
                String publishedAt = manifest.optString("publishedAt", "").trim();
                long apkSizeBytes = manifest.optLong("apkSizeBytes", 0L);

                if (remoteCode <= 0 || remoteName.isEmpty() || !isValidHttpsUrl(apkUrl) || !isValidSha256Hex(sha256)) {
                    emitState("ERROR", "Malformed update manifest (missing valid versionCode, HTTPS apkUrl, or SHA-256).", null);
                    return;
                }
                if (!isTrustedDownloadTarget(manifestUrl, apkUrl)) {
                    emitState("ERROR", "Rejected untrusted APK download host in update manifest.", null);
                    return;
                }

                prefs().edit().putLong(KEY_LAST_CHECK_TS, System.currentTimeMillis()).apply();

                int installedCode = getInstalledVersionCode();
                boolean isMandatory = (remoteCode > installedCode) && (mandatoryFlag || installedCode < minSupported);

                JSONObject extra = new JSONObject();
                extra.put("installedVersionName", getInstalledVersionName());
                extra.put("installedVersionCode", installedCode);
                extra.put("versionName", remoteName);
                extra.put("versionCode", remoteCode);
                extra.put("apkAssetName", assetName);
                extra.put("apkUrl", apkUrl);
                extra.put("sha256", sha256);
                extra.put("minimumSupportedVersionCode", minSupported);
                extra.put("mandatory", isMandatory);
                extra.put("publishedAt", publishedAt);
                extra.put("apkSizeBytes", apkSizeBytes);
                JSONArray notes = manifest.optJSONArray("releaseNotes");
                extra.put("releaseNotes", notes != null ? notes : new JSONArray());

                if (remoteCode <= installedCode) {
                    emitState("UP_TO_DATE", "You are on the latest version (v" + getInstalledVersionName() + " · Build " + installedCode + ").", extra);
                } else {
                    String msg = isMandatory
                        ? ("Required update available: v" + remoteName + " (Build " + remoteCode + ")")
                        : ("Update available: v" + remoteName + " (Build " + remoteCode + ")");
                    emitState("UPDATE_AVAILABLE", msg, extra);
                }
            } catch (org.json.JSONException je) {
                emitState("ERROR", "Malformed update manifest JSON.", null);
            } catch (Exception e) {
                emitState("ERROR", "Update check failed: " + safeMsg(e), null);
            } finally {
                if (conn != null) conn.disconnect();
                checkRunning.set(false);
            }
        });
    }

    public void downloadUpdate(final String apkUrl, final String expectedSha256, final int expectedVersionCode, final String versionName, final String assetName) {
        if (!downloadRunning.compareAndSet(false, true)) {
            emitState("DOWNLOADING", "An update download is already in progress.", null);
            return;
        }
        pauseRequested.set(false);
        discardRequested.set(false);

        executor.execute(() -> {
            HttpURLConnection conn = null;
            File tmpFile = null;
            long lastDownloadedBytes = 0L;
            long lastTotalBytes = -1L;

            try {
                if (!isValidHttpsUrl(apkUrl)) {
                    emitState("ERROR", "Invalid HTTPS download URL.", null);
                    return;
                }
                String manifestUrl = getManifestUrl();
                if (isValidHttpsUrl(manifestUrl) && !isTrustedDownloadTarget(manifestUrl, apkUrl)) {
                    emitState("ERROR", "Rejected untrusted APK download host.", null);
                    return;
                }
                String cleanSha = expectedSha256 != null ? expectedSha256.trim().toLowerCase(Locale.US) : "";
                if (!isValidSha256Hex(cleanSha)) {
                    emitState("ERROR", "Update manifest is missing a valid SHA-256 checksum.", null);
                    return;
                }
                int installedCode = getInstalledVersionCode();
                if (expectedVersionCode <= installedCode) {
                    emitState("ERROR", "Refusing downgrade or duplicate install (remote build " + expectedVersionCode + " <= installed " + installedCode + ").", null);
                    return;
                }
                if (!isNetworkConnected()) {
                    emitState("ERROR", "No internet connection for downloading update.", null);
                    return;
                }

                File dir = getOtaDir();
                String safeName = sanitizeApkFileName(assetName, expectedVersionCode);
                File finalApk = new File(dir, safeName);
                String tmpName = safeName + ".tmp";
                tmpFile = new File(dir, tmpName);

                // Reuse already verified APK if present and matching SHA-256 + signer
                if (finalApk.exists() && finalApk.length() > 0 && cleanSha.equals(computeFileSha256(finalApk))) {
                    String verifyErr = verifyApkPackageAndSigner(finalApk, installedCode);
                    if (verifyErr == null) {
                        clearPartialMeta();
                        verifiedApkFile = finalApk;
                        verifiedVersionCode = expectedVersionCode;
                        verifiedVersionName = versionName != null ? versionName : "";
                        JSONObject ready = new JSONObject();
                        ready.put("versionName", verifiedVersionName);
                        ready.put("versionCode", verifiedVersionCode);
                        ready.put("sha256", cleanSha);
                        ready.put("sizeBytes", finalApk.length());
                        emitState("READY_TO_INSTALL", "Update already downloaded and verified. Tap Install Update to confirm.", ready);
                        return;
                    } else {
                        finalApk.delete();
                    }
                }

                // Check if an existing partial .tmp belongs to THIS exact versionCode + expectedSha256
                long existingBytes = 0L;
                JSONObject prevMeta = readValidPartialMeta(installedCode);
                if (prevMeta != null
                        && prevMeta.optInt("versionCode", -1) == expectedVersionCode
                        && cleanSha.equals(prevMeta.optString("expectedSha256", ""))
                        && tmpName.equals(prevMeta.optString("tmpFileName", ""))
                        && tmpFile.exists()
                        && tmpFile.length() > 0) {
                    existingBytes = tmpFile.length();
                } else {
                    if (tmpFile.exists()) tmpFile.delete();
                    clearPartialMeta();
                }

                conn = openHttpsConnectionWithRedirects(apkUrl, 12000, 20000, existingBytes);
                int code = conn.getResponseCode();

                boolean append = false;
                long totalBytes = -1L;
                if (code == 206 && existingBytes > 0L) {
                    // Strictly validate Content-Range header before appending!
                    String cr = conn.getHeaderField("Content-Range");
                    long[] parsedRange = parseContentRange(cr);
                    if (parsedRange != null && parsedRange[0] == existingBytes) {
                        append = true;
                        totalBytes = parsedRange[2] > 0 ? parsedRange[2] : (existingBytes + Math.max(0L, conn.getContentLengthLong()));
                    } else {
                        // Server returned unexpected range; restart cleanly from 0 to avoid APK corruption
                        conn.disconnect();
                        tmpFile.delete();
                        existingBytes = 0L;
                        conn = openHttpsConnectionWithRedirects(apkUrl, 12000, 20000, 0L);
                        code = conn.getResponseCode();
                    }
                } else if (code == 416 && existingBytes > 0L) {
                    conn.disconnect();
                    tmpFile.delete();
                    existingBytes = 0L;
                    conn = openHttpsConnectionWithRedirects(apkUrl, 12000, 20000, 0L);
                    code = conn.getResponseCode();
                }

                if (code == 404) {
                    emitState("ERROR", "APK asset was not found on the release server (HTTP 404).", null);
                    return;
                }
                if (code == 403 || code == 429) {
                    emitState("ERROR", "Download rate-limited by server (HTTP " + code + ").", null);
                    return;
                }
                if (code != 200 && code != 206) {
                    emitState("ERROR", "Download failed with HTTP " + code + ".", null);
                    return;
                }
                if (!append) {
                    existingBytes = 0L;
                    totalBytes = conn.getContentLengthLong();
                }

                long freeBytes = dir.getUsableSpace();
                long needed = (totalBytes > 0 ? Math.max(0L, totalBytes - existingBytes) : 80L * 1024L * 1024L) + STORAGE_SAFETY_MARGIN;
                if (freeBytes > 0 && freeBytes < needed) {
                    emitState("ERROR", "Not enough free storage space to download this update.", null);
                    return;
                }

                // Persist partial metadata immediately so process/app restart can resume safely
                writePartialMeta(expectedVersionCode, versionName, cleanSha, apkUrl, safeName, tmpName, totalBytes);

                long downloaded = existingBytes;
                lastDownloadedBytes = downloaded;
                lastTotalBytes = totalBytes;
                long lastEmitTs = 0L;
                int lastPct = -1;

                try (InputStream is = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream fos = new FileOutputStream(tmpFile, append)) {
                    byte[] buf = new byte[65536];
                    int read;
                    while ((read = is.read(buf)) != -1) {
                        if (discardRequested.get()) {
                            throw new InterruptedException("DISCARDED_BY_USER");
                        }
                        if (pauseRequested.get()) {
                            fos.flush();
                            throw new InterruptedException("PAUSED_BY_USER");
                        }
                        fos.write(buf, 0, read);
                        downloaded += read;
                        lastDownloadedBytes = downloaded;
                        long now = System.currentTimeMillis();
                        int pct = totalBytes > 0 ? (int) Math.min(99, Math.max(0, (downloaded * 100L) / totalBytes)) : -1;
                        if ((pct != lastPct && pct >= 0) || (now - lastEmitTs) >= 250L) {
                            lastPct = pct;
                            lastEmitTs = now;
                            JSONObject prog = new JSONObject();
                            prog.put("downloadedBytes", downloaded);
                            prog.put("totalBytes", totalBytes);
                            prog.put("percent", pct);
                            prog.put("resumed", append);
                            emitState("DOWNLOADING", pct >= 0 ? ("Downloading update (" + pct + "%)...") : "Downloading update...", prog);
                        }
                    }
                    fos.flush();
                }

                emitState("VERIFYING", "Verifying SHA-256 checksum and APK signature...", null);

                String actualSha = computeFileSha256(tmpFile);
                if (!cleanSha.equals(actualSha)) {
                    tmpFile.delete();
                    clearPartialMeta();
                    emitState("ERROR", "Checksum mismatch! Downloaded APK was rejected and deleted for your safety.", null);
                    return;
                }

                String verifyErr = verifyApkPackageAndSigner(tmpFile, installedCode);
                if (verifyErr != null) {
                    tmpFile.delete();
                    clearPartialMeta();
                    emitState("ERROR", verifyErr, null);
                    return;
                }

                if (finalApk.exists()) finalApk.delete();
                if (!tmpFile.renameTo(finalApk)) {
                    tmpFile.delete();
                    clearPartialMeta();
                    emitState("ERROR", "Could not finalize verified APK file.", null);
                    return;
                }
                tmpFile = null;
                clearPartialMeta();

                verifiedApkFile = finalApk;
                verifiedVersionCode = expectedVersionCode;
                verifiedVersionName = versionName != null ? versionName : "";

                JSONObject ready = new JSONObject();
                ready.put("versionName", verifiedVersionName);
                ready.put("versionCode", verifiedVersionCode);
                ready.put("sha256", actualSha);
                ready.put("sizeBytes", finalApk.length());
                emitState("READY_TO_INSTALL", "Verified v" + verifiedVersionName + " (SHA-256 & signature matched). Tap Install Update to confirm.", ready);

            } catch (InterruptedException ie) {
                if ("PAUSED_BY_USER".equals(ie.getMessage())) {
                    JSONObject pInfo = new JSONObject();
                    try {
                        int pct = lastTotalBytes > 0 ? (int) Math.min(99, Math.max(0, (lastDownloadedBytes * 100L) / lastTotalBytes)) : -1;
                        pInfo.put("downloadedBytes", lastDownloadedBytes);
                        pInfo.put("totalBytes", lastTotalBytes);
                        pInfo.put("percent", pct);
                        pInfo.put("versionName", versionName != null ? versionName : "");
                        pInfo.put("versionCode", expectedVersionCode);
                    } catch (Exception ignored) {}
                    emitState("PAUSED", "Download paused. Partial file saved — tap Resume Download anytime.", pInfo);
                } else {
                    if (tmpFile != null && tmpFile.exists()) tmpFile.delete();
                    clearPartialMeta();
                    emitState("CANCELLED", "Download cancelled and partial file discarded.", null);
                }
            } catch (Exception e) {
                // Keep partial .tmp + metadata on unexpected network drop so user can Resume!
                JSONObject errInfo = new JSONObject();
                try {
                    errInfo.put("canResume", tmpFile != null && tmpFile.exists() && tmpFile.length() > 0);
                    errInfo.put("downloadedBytes", lastDownloadedBytes);
                    errInfo.put("totalBytes", lastTotalBytes);
                } catch (Exception ignored) {}
                emitState("ERROR", "Download interrupted (" + safeMsg(e) + "). Tap Resume Download to continue.", errInfo);
            } finally {
                if (conn != null) conn.disconnect();
                downloadRunning.set(false);
            }
        });
    }

    /** Pause download cleanly while preserving the partial .tmp file & resume metadata. */
    public void pauseDownload() {
        if (downloadRunning.get()) {
            pauseRequested.set(true);
        }
    }

    /** Cancel download and explicitly discard any saved partial .tmp file & metadata. */
    public void cancelAndDiscardDownload() {
        if (downloadRunning.get()) {
            discardRequested.set(true);
        } else {
            executor.execute(() -> {
                deletePartialFilesOnly();
                emitState("CANCELLED", "Partial download discarded.", null);
            });
        }
    }

    /** Backwards-compatible alias kept for existing JS bridge callers. */
    public void cancelDownload() {
        cancelAndDiscardDownload();
    }

    public String launchVerifiedInstaller(Context activityContext) {
        try {
            File apk = verifiedApkFile;
            if (apk == null || !apk.exists() || apk.length() == 0) {
                emitState("ERROR", "No verified update APK is ready to install.", null);
                return "NO_APK";
            }

            // Re-verify package & signing certificate right before launching installer
            String verifyErr = verifyApkPackageAndSigner(apk, getInstalledVersionCode());
            if (verifyErr != null) {
                apk.delete();
                verifiedApkFile = null;
                emitState("ERROR", verifyErr, null);
                return "VERIFY_FAILED";
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (!appContext.getPackageManager().canRequestPackageInstalls()) {
                    awaitingInstallPermission.set(true);
                    Intent permIntent = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + appContext.getPackageName())
                    );
                    permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activityContext.startActivity(permIntent);
                    emitState("NEEDS_INSTALL_PERMISSION", "Allow 'Install unknown apps' for BitAnime, then return to continue installation.", null);
                    return "NEEDS_PERMISSION";
                }
            }

            awaitingInstallPermission.set(false);
            Uri apkUri = FileProvider.getUriForFile(appContext, appContext.getPackageName() + ".fileprovider", apk);
            Intent installIntent = new Intent(Intent.ACTION_VIEW);
            installIntent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activityContext.startActivity(installIntent);
            emitState("INSTALL_PROMPT_SHOWN", "Android installer opened. Please confirm the update on screen (Android requires your confirmation).", null);
            return "LAUNCHED";
        } catch (Exception e) {
            emitState("ERROR", "Could not open Android package installer: " + safeMsg(e), null);
            return "ERROR";
        }
    }

    /** Called from MainActivity.onResume() to smoothly handle return from Android 8–15 'Install unknown apps'. */
    public void onHostActivityResumed(Context activityContext) {
        if (!awaitingInstallPermission.get()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (appContext.getPackageManager().canRequestPackageInstalls()) {
                awaitingInstallPermission.set(false);
                if (verifiedApkFile != null && verifiedApkFile.exists()) {
                    launchVerifiedInstaller(activityContext);
                } else {
                    emitState("READY_TO_INSTALL", "Install permission granted. Tap Install Update to continue.", null);
                }
            } else {
                emitState("NEEDS_INSTALL_PERMISSION", "'Install unknown apps' permission is still disabled. Enable it to install the verified update.", null);
            }
        }
    }

    public boolean openReleasesPage(Context activityContext) {
        try {
            String url = getReleasesPageUrl();
            if (!isValidHttpsUrl(url)) return false;
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activityContext.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void shutdown() {
        pauseRequested.set(true);
        try { executor.shutdownNow(); } catch (Exception ignored) {}
    }

    private String verifyApkPackageAndSigner(File apkFile, int installedCode) {
        try {
            PackageManager pm = appContext.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
            PackageInfo archiveInfo = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
            if (archiveInfo == null) {
                return "Unsupported or corrupted APK file.";
            }
            if (!appContext.getPackageName().equals(archiveInfo.packageName)) {
                return "Package mismatch: APK belongs to '" + archiveInfo.packageName + "', expected '" + appContext.getPackageName() + "'.";
            }
            int archiveCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? (int) archiveInfo.getLongVersionCode()
                : archiveInfo.versionCode;
            if (archiveCode <= installedCode) {
                return "Refusing downgrade: APK build " + archiveCode + " is not newer than installed build " + installedCode + ".";
            }

            Set<String> installedCerts = getInstalledCertSha256Set();
            Set<String> archiveCerts = extractCertSha256Set(archiveInfo);
            if (installedCerts.isEmpty() || archiveCerts.isEmpty()) {
                return "Could not read APK signing certificate for verification.";
            }
            boolean match = false;
            for (String c : archiveCerts) {
                if (installedCerts.contains(c)) {
                    match = true;
                    break;
                }
            }
            if (!match) {
                return "Signing certificate mismatch! This APK was signed with a different key (e.g. Debug vs Release) and cannot update your installed app in place.";
            }
            return null;
        } catch (Exception e) {
            return "APK verification failed: " + safeMsg(e);
        }
    }

    private Set<String> getInstalledCertSha256Set() {
        try {
            PackageManager pm = appContext.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
            PackageInfo pi = pm.getPackageInfo(appContext.getPackageName(), flags);
            return extractCertSha256Set(pi);
        } catch (Exception e) {
            return new HashSet<>();
        }
    }

    private Set<String> extractCertSha256Set(PackageInfo pi) {
        Set<String> out = new HashSet<>();
        if (pi == null) return out;
        try {
            Signature[] sigs = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                SigningInfo si = pi.signingInfo;
                if (si != null) {
                    sigs = si.hasMultipleSigners() ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
                }
            } else {
                sigs = pi.signatures;
            }
            if (sigs != null) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                for (Signature s : sigs) {
                    if (s == null) continue;
                    md.reset();
                    out.add(toHex(md.digest(s.toByteArray())));
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private HttpURLConnection openHttpsConnectionWithRedirects(String rawUrl, int connectMs, int readMs, long rangeStart) throws Exception {
        String current = rawUrl;
        String originHost = extractHost(rawUrl);
        for (int hops = 0; hops < 5; hops++) {
            if (!isValidHttpsUrl(current)) {
                throw new SecurityException("Only HTTPS update URLs are allowed");
            }
            String hopHost = extractHost(current);
            if (!isAllowedHostTransition(originHost, hopHost)) {
                throw new SecurityException("Blocked redirect to untrusted host: " + hopHost);
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("User-Agent", "BitAnimePro/" + getInstalledVersionName() + " (Android)");
            conn.setRequestProperty("Accept", "*/*");
            if (rangeStart > 0L) {
                conn.setRequestProperty("Range", "bytes=" + rangeStart + "-");
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    throw new Exception("Redirect missing Location header");
                }
                current = new URL(new URL(current), loc.trim()).toString();
                continue;
            }
            return conn;
        }
        throw new Exception("Too many HTTPS redirects");
    }

    private File getOtaDir() {
        File dir = new File(appContext.getFilesDir(), "ota_updates");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private void writePartialMeta(int versionCode, String versionName, String expectedSha256, String apkUrl, String assetName, String tmpFileName, long totalBytes) {
        try {
            JSONObject meta = new JSONObject();
            meta.put("versionCode", versionCode);
            meta.put("versionName", versionName != null ? versionName : "");
            meta.put("expectedSha256", expectedSha256);
            meta.put("apkUrl", apkUrl);
            meta.put("assetName", assetName);
            meta.put("tmpFileName", tmpFileName);
            meta.put("totalBytes", totalBytes);
            meta.put("updatedAt", System.currentTimeMillis());
            File mf = new File(getOtaDir(), PARTIAL_META_FILE);
            try (FileOutputStream fos = new FileOutputStream(mf, false)) {
                fos.write(meta.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    private JSONObject readValidPartialMeta(int installedCode) {
        try {
            File mf = new File(getOtaDir(), PARTIAL_META_FILE);
            if (!mf.exists() || mf.length() == 0 || mf.length() > 16384) return null;
            byte[] data = new byte[(int) mf.length()];
            try (FileInputStream fis = new FileInputStream(mf)) {
                int r = fis.read(data);
                if (r <= 0) return null;
            }
            JSONObject meta = new JSONObject(new String(data, StandardCharsets.UTF_8));
            int vc = meta.optInt("versionCode", -1);
            String sha = meta.optString("expectedSha256", "");
            long updatedAt = meta.optLong("updatedAt", 0L);
            String tmpName = meta.optString("tmpFileName", "");
            if (vc <= installedCode || !isValidSha256Hex(sha) || tmpName.isEmpty()) return null;
            if (updatedAt <= 0L || (System.currentTimeMillis() - updatedAt) > PARTIAL_MAX_AGE_MS) return null;
            File tf = new File(getOtaDir(), tmpName);
            if (!tf.exists() || tf.length() <= 0L) return null;
            return meta;
        } catch (Exception e) {
            return null;
        }
    }

    private void clearPartialMeta() {
        try {
            File mf = new File(getOtaDir(), PARTIAL_META_FILE);
            if (mf.exists()) mf.delete();
        } catch (Exception ignored) {}
    }

    private void deletePartialFilesOnly() {
        try {
            clearPartialMeta();
            File[] files = getOtaDir().listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f != null && f.isFile() && f.getName().endsWith(".tmp")) {
                    f.delete();
                }
            }
        } catch (Exception ignored) {}
    }

    private void cleanupOldFilesAsync() {
        executor.execute(() -> {
            try {
                File dir = getOtaDir();
                File[] files = dir.listFiles();
                if (files == null) return;
                int installedCode = getInstalledVersionCode();
                JSONObject validPartial = readValidPartialMeta(installedCode);
                String keepTmpName = validPartial != null ? validPartial.optString("tmpFileName", "") : "";
                if (validPartial == null) {
                    clearPartialMeta();
                }

                for (File f : files) {
                    if (f == null || !f.isFile()) continue;
                    String name = f.getName();
                    if (PARTIAL_META_FILE.equals(name)) continue;
                    if (name.endsWith(".tmp")) {
                        // Preserve valid non-expired partial download for resume across app restarts!
                        if (!name.equals(keepTmpName)) {
                            f.delete();
                        }
                        continue;
                    }
                    if (name.endsWith(".apk")) {
                        String err = verifyApkPackageAndSigner(f, installedCode);
                        if (err != null) {
                            f.delete();
                        } else {
                            // Restore already-verified pending APK across app restart
                            PackageInfo pi = appContext.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
                            if (pi != null) {
                                int vc = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                                    ? (int) pi.getLongVersionCode()
                                    : pi.versionCode;
                                if (vc > verifiedVersionCode) {
                                    verifiedApkFile = f;
                                    verifiedVersionCode = vc;
                                    verifiedVersionName = pi.versionName != null ? pi.versionName : "";
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    private boolean isNetworkConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            Network active = cm.getActiveNetwork();
            if (active == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    private static long[] parseContentRange(String header) {
        if (header == null) return null;
        Matcher m = CONTENT_RANGE_PATTERN.matcher(header.trim());
        if (!m.matches()) return null;
        try {
            long start = Long.parseLong(m.group(1));
            long end = Long.parseLong(m.group(2));
            String totStr = m.group(3);
            long total = "*".equals(totStr) ? -1L : Long.parseLong(totStr);
            if (start < 0 || end < start) return null;
            return new long[]{start, end, total};
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractHost(String rawUrl) {
        try {
            String h = new URL(rawUrl).getHost();
            return h != null ? h.toLowerCase(Locale.US) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isAllowedHostTransition(String originHost, String targetHost) {
        if (targetHost.isEmpty()) return false;
        if (targetHost.equals(originHost)) return true;
        if ("github.com".equals(originHost) && TRUSTED_GITHUB_HOSTS.contains(targetHost)) return true;
        return false;
    }

    private static boolean isTrustedDownloadTarget(String manifestUrl, String apkUrl) {
        String mHost = extractHost(manifestUrl);
        String aHost = extractHost(apkUrl);
        return isAllowedHostTransition(mHost, aHost);
    }

    private static boolean isValidHttpsUrl(String url) {
        return url != null && url.trim().toLowerCase(Locale.US).startsWith("https://") && url.trim().length() > 12;
    }

    private static boolean isValidSha256Hex(String hex) {
        return hex != null && hex.matches("^[0-9a-f]{64}$");
    }

    private static String sanitizeApkFileName(String raw, int versionCode) {
        String clean = (raw != null ? raw : "").replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!clean.toLowerCase(Locale.US).endsWith(".apk")) {
            clean = "BitAnime-Pro-build-" + versionCode + ".apk";
        }
        return clean;
    }

    private static String computeFileSha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        try (InputStream is = new BufferedInputStream(new FileInputStream(file))) {
            int n;
            while ((n = is.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String safeMsg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.trim().isEmpty()) ? e.getClass().getSimpleName() : m.trim();
    }

    private void emitState(String state, String message, JSONObject extra) {
        if (sink == null) return;
        try {
            JSONObject payload = extra != null ? new JSONObject(extra.toString()) : new JSONObject();
            payload.put("state", state);
            payload.put("message", message);
            sink.onOtaEvent(payload);
        } catch (Exception ignored) {}
    }
}
