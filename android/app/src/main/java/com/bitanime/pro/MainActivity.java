package com.bitanime.pro;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.http.HttpResponseCache;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.os.Build;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebViewAssetLoader;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {
    private static final int BITANIME_PICK_VIDEO_REQUEST = 41071;
    private static final int WEBVIEW_FILE_CHOOSER_REQUEST = 41072;
    private static final int BITANIME_PICK_SUBTITLE_REQUEST = 41073;

    private WebView webView = null;
    private View contentRoot = null;
    private FrameLayout rootFrame = null;
    private LinearLayout mainVerticalStack = null;
    private FrameLayout nativePlayerHost = null;
    private FrameLayout fullscreenContainer = null;
    private View customFullscreenView = null;
    private int miniBottomOffsetDp = 92;
    private WebChromeClient.CustomViewCallback customViewCallback = null;
    private ValueCallback<Uri[]> filePathCallback = null;

    private BitAnimeHybridPlayer hybridPlayer = null;
    private BitAnimeOtaUpdater otaUpdater = null;
    private boolean isImmersiveFs = false;
    private ConnectivityManager connectivityManager = null;
    private ConnectivityManager.NetworkCallback networkCallback = null;
    private String pendingPickEpisodeKey = "";

    private static class WriteSession {
        final File file;
        final OutputStream stream;
        WriteSession(File f, OutputStream s) { this.file = f; this.stream = s; }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            File httpCacheDir = new File(getCacheDir(), "bitanime_http_cache");
            if (HttpResponseCache.getInstalled() == null) {
                HttpResponseCache.install(httpCacheDir, 50L * 1024L * 1024L);
            }
        } catch (Exception ignored) {}
        Window window = getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);
        requestHighestRefreshRate(window);
        window.setStatusBarColor(Color.parseColor("#060709"));
        window.setNavigationBarColor(Color.parseColor("#060709"));
        WindowInsetsControllerCompat insetsCtrl = WindowCompat.getInsetsController(window, window.getDecorView());
        if (insetsCtrl != null) {
            insetsCtrl.setAppearanceLightStatusBars(false);
            insetsCtrl.setAppearanceLightNavigationBars(false);
        }

        setContentView(R.layout.activity_main);
        contentRoot = findViewById(android.R.id.content);
        rootFrame = findViewById(R.id.root_frame);
        mainVerticalStack = findViewById(R.id.main_vertical_stack);
        nativePlayerHost = findViewById(R.id.native_player_host);
        webView = findViewById(R.id.main_webview);
        fullscreenContainer = findViewById(R.id.fullscreen_container);

        if (contentRoot != null) {
            contentRoot.setBackgroundColor(Color.parseColor("#060709"));
            ViewCompat.setOnApplyWindowInsetsListener(contentRoot, (v, windowInsets) -> {
                if (isImmersiveFs) {
                    v.setPadding(0, 0, 0, 0);
                } else {
                    Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                    Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());
                    int bottomPad = Math.max(bars.bottom, ime.bottom);
                    v.setPadding(bars.left, bars.top, bars.right, bottomPad);
                }
                return windowInsets;
            });
            ViewCompat.requestApplyInsets(contentRoot);
        }

        setupHybridPlayer();
        setupWebView();
        registerRealtimeNetworkMonitor();
        cleanupStaleVaultTempFiles();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (hybridPlayer != null && hybridPlayer.handleBackPressed()) {
                    return;
                }
                if (customFullscreenView != null && customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                    return;
                }
                if (webView != null) {
                    webView.evaluateJavascript("(function(){ return (window.__bitAnimeHandleBack ? window.__bitAnimeHandleBack() : 'exit'); })()", val -> {
                        if (val == null || !val.contains("handled")) { moveTaskToBack(true); }
                    });
                } else {
                    moveTaskToBack(true);
                }
            }
        });
    }

    private void requestHighestRefreshRate(Window window) {
        if (window == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            Display display = getWindowManager() != null ? getWindowManager().getDefaultDisplay() : null;
            if (display == null) return;
            Display.Mode[] modes = display.getSupportedModes();
            if (modes == null || modes.length == 0) return;
            Display.Mode current = display.getMode();
            int curW = current != null ? current.getPhysicalWidth() : 0;
            int curH = current != null ? current.getPhysicalHeight() : 0;
            Display.Mode bestMode = current;
            float bestHz = current != null ? current.getRefreshRate() : 60f;
            for (Display.Mode m : modes) {
                if (m == null) continue;
                boolean sameRes = (curW == 0 || (m.getPhysicalWidth() == curW && m.getPhysicalHeight() == curH));
                if (sameRes && m.getRefreshRate() > bestHz + 0.5f) {
                    bestHz = m.getRefreshRate();
                    bestMode = m;
                }
            }
            if (bestMode != null) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.preferredDisplayModeId = bestMode.getModeId();
                window.setAttributes(lp);
            }
        } catch (Exception ignored) {}
    }

    private void setupHybridPlayer() {
        if (nativePlayerHost == null) return;
        hybridPlayer = new BitAnimeHybridPlayer(this, nativePlayerHost, new BitAnimeHybridPlayer.HostCallbacks() {
            @Override
            public void onLayoutStateChanged(int mode) {
                runOnUiThread(() -> {
                    boolean fs = (mode == BitAnimeHybridPlayer.VIEW_FULLSCREEN);
                    boolean isMini = (mode == BitAnimeHybridPlayer.VIEW_MINIMIZED);
                    if (nativePlayerHost != null && rootFrame != null && mainVerticalStack != null) {
                        float density = getResources().getDisplayMetrics().density;
                        if (isMini) {
                            // Float as Apple Music pill cleanly at bottom above dock (ZERO top bar!)
                            if (nativePlayerHost.getParent() != rootFrame) {
                                ViewGroup curParent = (ViewGroup) nativePlayerHost.getParent();
                                if (curParent != null) curParent.removeView(nativePlayerHost);
                                FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        Math.round(62 * density),
                                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
                                );
                                int sideM = Math.round(14 * density);
                                flp.leftMargin = sideM;
                                flp.rightMargin = sideM;
                                flp.bottomMargin = Math.round(miniBottomOffsetDp * density);
                                rootFrame.addView(nativePlayerHost, flp);
                            } else {
                                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) nativePlayerHost.getLayoutParams();
                                flp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                                flp.height = Math.round(62 * density);
                                flp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                                int sideM = Math.round(14 * density);
                                flp.leftMargin = sideM;
                                flp.rightMargin = sideM;
                                flp.bottomMargin = Math.round(miniBottomOffsetDp * density);
                                nativePlayerHost.setLayoutParams(flp);
                            }
                            nativePlayerHost.setBackgroundColor(Color.TRANSPARENT);
                            nativePlayerHost.bringToFront();
                        } else {
                            if (nativePlayerHost.getParent() != mainVerticalStack) {
                                ViewGroup curParent = (ViewGroup) nativePlayerHost.getParent();
                                if (curParent != null) curParent.removeView(nativePlayerHost);
                                int targetH = fs ? ViewGroup.LayoutParams.MATCH_PARENT
                                        : (mode == BitAnimeHybridPlayer.VIEW_HIDDEN ? 0
                                        : Math.max(Math.round(210 * density), Math.round(Math.min(
                                                getResources().getDisplayMetrics().widthPixels,
                                                getResources().getDisplayMetrics().heightPixels) * 9f / 16f)));
                                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT, targetH
                                );
                                mainVerticalStack.addView(nativePlayerHost, 0, llp);
                            }
                            nativePlayerHost.setBackgroundColor(Color.BLACK);
                        }
                    }
                    if (webView != null) {
                        webView.setVisibility(fs ? View.GONE : View.VISIBLE);
                    }
                    setImmersiveSystemBars(fs);
                    String stateName = mode == BitAnimeHybridPlayer.VIEW_FULLSCREEN ? "fullscreen"
                            : (mode == BitAnimeHybridPlayer.VIEW_PORTRAIT ? "portrait"
                            : (mode == BitAnimeHybridPlayer.VIEW_MINIMIZED ? "minimized" : "hidden"));
                    evalJs("if(window.__bitAnimeNativeStateChanged){window.__bitAnimeNativeStateChanged('" + stateName + "');}");
                });
            }

            @Override
            public void onProgressSync(long posMs, long durMs, boolean isPlaying) {
                runOnUiThread(() -> evalJs(
                    "if(window.__bitAnimeNativeProgress){window.__bitAnimeNativeProgress("
                    + posMs + "," + durMs + "," + (isPlaying ? "true" : "false") + ");}"
                ));
            }

            @Override
            public void onEpisodeNavRequested(String direction) {
                runOnUiThread(() -> evalJs(
                    "if(window.__bitAnimeNativePlayerNav){window.__bitAnimeNativePlayerNav("
                    + JSONObject.quote(direction) + ");}"
                ));
            }

            @Override
            public void onOpenEpisodePickerRequested() {
                runOnUiThread(() -> evalJs(
                    "if(window.__bitAnimeRequestNativeEpPicker){window.__bitAnimeRequestNativeEpPicker();}"
                ));
            }

            @Override
            public void onAutoNextTriggered() {
                runOnUiThread(() -> evalJs(
                    "if(window.__bitAnimeNativePlayerNav){window.__bitAnimeNativePlayerNav('autonext');}"
                ));
            }

            @Override
            public void onPickExternalSubtitleRequested() {
                runOnUiThread(() -> {
                    try {
                        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType("*/*");
                        startActivityForResult(intent, BITANIME_PICK_SUBTITLE_REQUEST);
                    } catch (Exception ignored) {}
                });
            }

            @Override
            public void onPlayerClosed(long posMs, long durMs) {
                runOnUiThread(() -> evalJs(
                    "if(window.__bitAnimeNativeVlcReturned){window.__bitAnimeNativeVlcReturned(" + posMs + "," + durMs + ");}"
                ));
            }
        });
    }

    private void evalJs(String js) {
        try {
            if (webView != null) webView.evaluateJavascript(js, null);
        } catch (Exception ignored) {}
    }

    private void setupWebView() {
        if (webView == null) return;
        webView.setBackgroundColor(Color.parseColor("#060709"));
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
        ws.setSupportMultipleWindows(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            ws.setLoadsImagesAutomatically(true);
            ws.setBlockNetworkImage(false);
        try {
            String ua = ws.getUserAgentString();
            if (ua != null && ua.contains("; wv)")) {
                ws.setUserAgentString(ua.replace("; wv)", ")"));
            }
        } catch (Exception ignored) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try { ws.setOffscreenPreRaster(true); } catch (Exception ignored) {}
        }
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        webView.setDrawingCacheEnabled(false);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setScrollbarFadingEnabled(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            } catch (Exception ignored) {}
        }
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        otaUpdater = new BitAnimeOtaUpdater(this, payload -> runOnUiThread(() -> evalJs(
            "if(window.__bitAnimeOtaEvent){window.__bitAnimeOtaEvent(" + payload.toString() + ");}"
        )));
        webView.addJavascriptInterface(new BitAnimeNativeBridge(), "BitAnimeAndroid");

        final WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
            .setDomain("bitanime.pro")
            .addPathHandler("/", new WebViewAssetLoader.AssetsPathHandler(this))
            .build();

        webView.setWebViewClient(new WebViewClient() {
            @Nullable
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (u == null) return false;
                if ("bitanime.pro".equalsIgnoreCase(u.getHost())) return false;
                if (request.isForMainFrame()) {
                    try {
                        Intent ext = new Intent(Intent.ACTION_VIEW, u);
                        ext.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(ext);
                        return true;
                    } catch (Exception ignored) {}
                }
                return false;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, WEBVIEW_FILE_CHOOSER_REQUEST);
                    return true;
                } catch (Exception e) {
                    try {
                        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                        fallback.addCategory(Intent.CATEGORY_OPENABLE);
                        fallback.setType("*/*");
                        startActivityForResult(Intent.createChooser(fallback, "Select File"), WEBVIEW_FILE_CHOOSER_REQUEST);
                        return true;
                    } catch (Exception ex) {
                        filePathCallback = null;
                        return false;
                    }
                }
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customFullscreenView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customFullscreenView = view;
                customViewCallback = callback;
                if (fullscreenContainer != null) {
                    fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ));
                    fullscreenContainer.setVisibility(View.VISIBLE);
                }
                if (webView != null) webView.setVisibility(View.GONE);
                setImmersiveSystemBars(true);
            }

            @Override
            public void onHideCustomView() {
                if (customFullscreenView == null) return;
                if (fullscreenContainer != null) {
                    fullscreenContainer.removeView(customFullscreenView);
                    fullscreenContainer.setVisibility(View.GONE);
                }
                customFullscreenView = null;
                if (customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                    customViewCallback = null;
                }
                if (webView != null) webView.setVisibility(View.VISIBLE);
                setImmersiveSystemBars(false);
            }
        });

        webView.loadUrl("https://bitanime.pro/public/index.html");
    }

    private void setImmersiveSystemBars(boolean enable) {
        isImmersiveFs = enable;
        Window w = getWindow();
        WindowInsetsControllerCompat ctrl = WindowCompat.getInsetsController(w, w.getDecorView());
        if (ctrl != null) {
            if (enable) {
                ctrl.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                ctrl.hide(WindowInsetsCompat.Type.systemBars());
            } else {
                ctrl.show(WindowInsetsCompat.Type.systemBars());
            }
        }
        if (contentRoot != null) {
            if (enable) contentRoot.setPadding(0, 0, 0, 0);
            else ViewCompat.requestApplyInsets(contentRoot);
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (hybridPlayer != null) hybridPlayer.onConfigurationChanged(newConfig);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (hybridPlayer != null && hybridPlayer.isActive()
                && !hybridPlayer.isMinimized()
                && !hybridPlayer.isBackgroundPlayEnabled()) {
            hybridPlayer.enterPipMode();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, @NonNull Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (hybridPlayer != null) hybridPlayer.onPipModeChanged(isInPictureInPictureMode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == WEBVIEW_FILE_CHOOSER_REQUEST) {
            if (filePathCallback != null) {
                Uri[] results = null;
                if (resultCode == Activity.RESULT_OK && data != null) {
                    if (data.getClipData() != null) {
                        int count = data.getClipData().getItemCount();
                        results = new Uri[count];
                        for (int i = 0; i < count; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                    } else if (data.getData() != null) {
                        results = new Uri[]{data.getData()};
                    }
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
            return;
        }
        if (requestCode == BITANIME_PICK_SUBTITLE_REQUEST) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null && hybridPlayer != null) {
                Uri uri = data.getData();
                String subName = queryDisplayName(uri, "external.srt");
                String ext = subName.toLowerCase().endsWith(".ass") ? ".ass"
                        : (subName.toLowerCase().endsWith(".vtt") ? ".vtt" : ".srt");
                File subDir = new File(getCacheDir(), "subs");
                if (!subDir.exists()) subDir.mkdirs();
                File out = new File(subDir, "sub_" + System.currentTimeMillis() + ext);
                try (InputStream is = getContentResolver().openInputStream(uri);
                     FileOutputStream fos = new FileOutputStream(out)) {
                    if (is != null) {
                        byte[] buf = new byte[16384];
                        int r;
                        while ((r = is.read(buf)) != -1) fos.write(buf, 0, r);
                        hybridPlayer.applyExternalSubtitleFile(out.getAbsolutePath());
                    }
                } catch (Exception ignored) {}
            }
            return;
        }
        if (requestCode == BITANIME_PICK_VIDEO_REQUEST) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                final Uri uri = data.getData();
                try {
                    final int takeFlags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
                    getContentResolver().takePersistableUriPermission(
                        uri, takeFlags != 0 ? takeFlags : Intent.FLAG_GRANT_READ_URI_PERMISSION
                    );
                } catch (Exception ignored) {}

                final String displayName = queryDisplayName(uri, "Episode_Video.mkv");
                final long fileSize = queryFileSize(uri);
                final String epKey = pendingPickEpisodeKey != null ? pendingPickEpisodeKey : "";
                copyVideoToPrivateVaultAsync(epKey, uri, displayName, fileSize);
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private String queryDisplayName(Uri uri, String fallback) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String s = c.getString(idx);
                    if (s != null && !s.trim().isEmpty()) return s.trim();
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private long queryFileSize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) {}
        return 0L;
    }

    private boolean checkDeviceOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network active = cm.getActiveNetwork();
            if (active == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) { return false; }
    }

    private String checkDeviceNetworkType() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "Offline";
            Network active = cm.getActiveNetwork();
            if (active == null) return "Offline";
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return "Offline";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile Data";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            return "Online";
        } catch (Exception e) { return "Online"; }
    }

    private void notifyWebNetworkState() {
        final boolean online = checkDeviceOnline();
        final String netType = checkDeviceNetworkType().replace("'", "");
        runOnUiThread(() -> evalJs(
            "if(window.__bitAnimeOnNetworkChange){window.__bitAnimeOnNetworkChange(" + (online ? "true" : "false") + ", '" + netType + "');}"
        ));
    }

    private void registerRealtimeNetworkMonitor() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connectivityManager == null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) { notifyWebNetworkState(); }
                @Override
                public void onLost(@NonNull Network network) { notifyWebNetworkState(); }
                @Override
                public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) { notifyWebNetworkState(); }
            };
            connectivityManager.registerNetworkCallback(
                new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                networkCallback
            );
        } catch (Exception ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
        if (hybridPlayer != null) hybridPlayer.onActivityResume();
        if (otaUpdater != null) otaUpdater.onHostActivityResumed(this);
        notifyWebNetworkState();
    }

    @Override
    protected void onPause() {
        if (hybridPlayer != null) hybridPlayer.onActivityPause();
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        try {
            if (connectivityManager != null && networkCallback != null) {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            }
        } catch (Exception ignored) {}
        if (otaUpdater != null) {
            otaUpdater.shutdown();
            otaUpdater = null;
        }
        if (hybridPlayer != null) {
            hybridPlayer.destroy();
            hybridPlayer = null;
        }
        if (webView != null) {
            try { webView.destroy(); } catch (Exception ignored) {}
            webView = null;
        }
        super.onDestroy();
    }

    private File getPrivateVaultDir() {
        File dir = new File(getFilesDir(), "bitanime_vault");
        if (!dir.exists()) dir.mkdirs();
        // Ensure .nomedia exists so Android MediaStore/Gallery never indexes app private copies
        File noMedia = new File(dir, ".nomedia");
        if (!noMedia.exists()) {
            try { noMedia.createNewFile(); } catch (Exception ignored) {}
        }
        return dir;
    }

    private void cleanupStaleVaultTempFiles() {
        try {
            File dir = getPrivateVaultDir();
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f != null && f.isFile() && f.getName().endsWith(".tmp")) {
                    f.delete();
                }
            }
        } catch (Exception ignored) {}
    }

    private String sanitizeVaultPrefix(String epKey) {
        String s = (epKey == null || epKey.trim().isEmpty()) ? "ep" : epKey.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        if (s.length() > 64) s = s.substring(0, 64);
        return s + "__";
    }

    private String extractVideoExtension(String displayName) {
        if (displayName != null) {
            int dot = displayName.lastIndexOf('.');
            if (dot >= 0 && dot < displayName.length() - 1) {
                String ext = displayName.substring(dot).toLowerCase();
                if (ext.matches("\\.(mp4|mkv|webm|mov|m4v|avi|flv|ts|m2ts|wmv|3gp|ogm)")) {
                    return ext;
                }
            }
        }
        return ".mkv";
    }

    private void deleteOldVaultFilesForEpisode(String epKey, File keepFile) {
        try {
            String prefix = sanitizeVaultPrefix(epKey);
            File dir = getPrivateVaultDir();
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f != null && f.isFile() && f.getName().startsWith(prefix)) {
                    if (keepFile == null || !f.getAbsolutePath().equals(keepFile.getAbsolutePath())) {
                        f.delete();
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private boolean isInsidePrivateVault(File file) {
        if (file == null) return false;
        try {
            String vaultCanon = getPrivateVaultDir().getCanonicalPath();
            String fileCanon = file.getCanonicalPath();
            return fileCanon.startsWith(vaultCanon + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    private void copyVideoToPrivateVaultAsync(final String epKey, final Uri sourceUri, final String displayName, final long expectedSize) {
        runOnUiThread(() -> evalJs(
            "if(window.__bitAnimeVaultCopyProgress){window.__bitAnimeVaultCopyProgress("
            + JSONObject.quote(epKey) + ",1," + JSONObject.quote(displayName) + ");}"
        ));

        Thread worker = new Thread(() -> {
            File tmpFile = null;
            try {
                File vaultDir = getPrivateVaultDir();
                long freeBytes = vaultDir.getUsableSpace();
                long safetyMargin = 40L * 1024L * 1024L; // 40MB safety cushion
                if (expectedSize > 0 && freeBytes > 0 && freeBytes < (expectedSize + safetyMargin)) {
                    runOnUiThread(() -> evalJs(
                        "if(window.__bitAnimeVaultCopyError){window.__bitAnimeVaultCopyError("
                        + JSONObject.quote(epKey) + ",'Not enough phone storage to copy this video into App Vault.');}"
                    ));
                    return;
                }

                String prefix = sanitizeVaultPrefix(epKey);
                String ext = extractVideoExtension(displayName);
                String baseName = prefix + System.currentTimeMillis() + ext;
                tmpFile = new File(vaultDir, baseName + ".tmp");
                File finalFile = new File(vaultDir, baseName);

                long copied = 0L;
                int lastPct = 1;
                long lastNotifyTs = System.currentTimeMillis();

                try (InputStream is = getContentResolver().openInputStream(sourceUri);
                     OutputStream os = new BufferedOutputStream(new FileOutputStream(tmpFile, false), 524288)) {
                    if (is == null) throw new Exception("Unable to read selected video file");
                    byte[] buf = new byte[524288]; // 512KB fast copy buffer
                    int read;
                    while ((read = is.read(buf)) != -1) {
                        os.write(buf, 0, read);
                        copied += read;
                        long now = System.currentTimeMillis();
                        int pct = expectedSize > 0
                            ? (int) Math.min(99, Math.max(2, (copied * 100L) / expectedSize))
                            : Math.min(95, lastPct + 1);
                        if (pct >= lastPct + 3 || (now - lastNotifyTs) >= 220) {
                            lastPct = pct;
                            lastNotifyTs = now;
                            final int reportPct = pct;
                            runOnUiThread(() -> evalJs(
                                "if(window.__bitAnimeVaultCopyProgress){window.__bitAnimeVaultCopyProgress("
                                + JSONObject.quote(epKey) + "," + reportPct + "," + JSONObject.quote(displayName) + ");}"
                            ));
                        }
                    }
                    os.flush();
                }

                if (!tmpFile.exists() || tmpFile.length() == 0) {
                    throw new Exception("Copied video file is empty");
                }
                if (!tmpFile.renameTo(finalFile)) {
                    finalFile = tmpFile;
                }
                tmpFile = null;

                // Clean up any older video file previously saved for this exact episode slot
                deleteOldVaultFilesForEpisode(epKey, finalFile);

                final String savedPath = finalFile.getAbsolutePath();
                final long finalBytes = finalFile.length();
                runOnUiThread(() -> {
                    evalJs("if(window.__bitAnimeVaultCopyProgress){window.__bitAnimeVaultCopyProgress("
                        + JSONObject.quote(epKey) + ",100," + JSONObject.quote(displayName) + ");}");
                    evalJs("if(window.__bitAnimeNativeVideoPicked){window.__bitAnimeNativeVideoPicked("
                        + JSONObject.quote(epKey) + ","
                        + JSONObject.quote(savedPath) + ","
                        + JSONObject.quote(displayName) + ","
                        + finalBytes + ");}");
                });
            } catch (Exception e) {
                if (tmpFile != null && tmpFile.exists()) {
                    try { tmpFile.delete(); } catch (Exception ignored) {}
                }
                final String errMsg = (e.getMessage() != null && !e.getMessage().isEmpty())
                    ? e.getMessage() : "Failed to save video into Private App Vault.";
                runOnUiThread(() -> evalJs(
                    "if(window.__bitAnimeVaultCopyError){window.__bitAnimeVaultCopyError("
                    + JSONObject.quote(epKey) + "," + JSONObject.quote(errMsg) + ");}"
                ));
            }
        }, "BitAnimeVaultCopier");
        worker.setDaemon(true);
        worker.start();
    }

    private File getCacheVideoFile(String cacheKey) {
        File dir = new File(getCacheDir(), "shared_videos");
        if (!dir.exists()) dir.mkdirs();
        String safe = (cacheKey == null || cacheKey.isEmpty()) ? "episode.mp4" : cacheKey.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.length() > 90) safe = safe.substring(safe.length() - 90);
        return new File(dir, safe);
    }

    private boolean launchHybridPlayback(String sourcePathOrUri, String title, long resumeMs, String decoderMode, boolean fullscreen) {
        if (hybridPlayer == null || sourcePathOrUri == null || sourcePathOrUri.trim().isEmpty()) return false;
        runOnUiThread(() -> hybridPlayer.playMedia(sourcePathOrUri, title, resumeMs, decoderMode, fullscreen));
        return true;
    }

    private boolean launchVideoIntent(File out, String mimeType, String title) {
        try {
            if (out == null || !out.exists() || out.length() == 0) return false;
            Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", out);
            String resolvedMime = (mimeType != null && mimeType.startsWith("video/")) ? mimeType : "video/*";
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, resolvedMime);
            intent.setClipData(ClipData.newRawUri(title != null ? title : out.getName(), uri));
            intent.putExtra("title", title != null ? title : out.getName());
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            List<ResolveInfo> resList = getPackageManager().queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
            for (ResolveInfo ri : resList) grantUriPermission(ri.activityInfo.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(intent, "Open with MX Player / VLC");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            runOnUiThread(() -> { try { startActivity(chooser); } catch (Exception ignored) {} });
            return true;
        } catch (Exception e) { return false; }
    }

    private class BitAnimeNativeBridge {
        private final Map<String, WriteSession> pendingSessions = new ConcurrentHashMap<>();

        @JavascriptInterface
        public boolean isNetworkOnline() { return checkDeviceOnline(); }

        @JavascriptInterface
        public String getNetworkType() { return checkDeviceNetworkType(); }

        @JavascriptInterface
        public void performHaptic(String style) {
            final View target = webView != null ? webView : contentRoot;
            if (target == null) return;
            final String mode = style != null ? style.trim().toLowerCase() : "light";
            runOnUiThread(() -> {
                try {
                    int flag = HapticFeedbackConstants.CLOCK_TICK;
                    if ("medium".equals(mode) || "tap".equals(mode)) {
                        flag = HapticFeedbackConstants.KEYBOARD_TAP;
                    } else if ("heavy".equals(mode) || "long".equals(mode)) {
                        flag = HapticFeedbackConstants.LONG_PRESS;
                    } else if ("confirm".equals(mode) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        flag = HapticFeedbackConstants.CONFIRM;
                    }
                    target.performHapticFeedback(flag, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public boolean pickLocalVideoNative(String episodeKey) {
            try {
                pendingPickEpisodeKey = episodeKey != null ? episodeKey : "";
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "video/*", "application/x-matroska", "application/octet-stream"
                });
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                runOnUiThread(() -> { try { startActivityForResult(intent, BITANIME_PICK_VIDEO_REQUEST); } catch (Exception ignored) {} });
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean playInlineNativeVideo(String uriOrPath, String title, long resumeMs, String decoderMode) {
            return launchHybridPlayback(uriOrPath, title, resumeMs, decoderMode, false);
        }

        @JavascriptInterface
        public boolean playUriInNativePlayer(String uriOrPath, String title, long resumeMs, String decoderMode) {
            return launchHybridPlayback(uriOrPath, title, resumeMs, decoderMode, false);
        }

        @JavascriptInterface
        public void nativeToggleFullscreen() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.toggleFullscreen(); });
        }

        @JavascriptInterface
        public void nativeMinimizePlayer() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.minimizeToMiniBar(); });
        }

        @JavascriptInterface
        public void nativeExpandPlayer() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.expandFromMiniBar(); });
        }

        @JavascriptInterface
        public void nativeClosePlayer() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.closePlayer(); });
        }

        @JavascriptInterface
        public void nativeSetMiniPoster(String posterUrl) {
            if (hybridPlayer != null) hybridPlayer.setMiniPosterUrl(posterUrl);
        }

        @JavascriptInterface
        public void nativeSetMiniBottomOffset(int offsetDp) {
            final int clamped = Math.max(76, Math.min(220, offsetDp));
            miniBottomOffsetDp = clamped;
            runOnUiThread(() -> {
                if (nativePlayerHost != null && hybridPlayer != null
                        && hybridPlayer.getViewMode() == BitAnimeHybridPlayer.VIEW_MINIMIZED
                        && nativePlayerHost.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                    float density = getResources().getDisplayMetrics().density;
                    FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) nativePlayerHost.getLayoutParams();
                    int targetPx = Math.round(clamped * density);
                    if (flp.bottomMargin != targetPx) {
                        flp.bottomMargin = targetPx;
                        nativePlayerHost.setLayoutParams(flp);
                    }
                }
            });
        }

        @JavascriptInterface
        public String nativeFetchText(String rawUrl) {
            if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
            HttpURLConnection conn = null;
            try {
                URL url = new URL(rawUrl.trim());
                String host = url.getHost() != null ? url.getHost().toLowerCase() : "";
                boolean allowed = host.equals("wallhaven.cc") || host.endsWith(".wallhaven.cc")
                        || host.equals("graphql.anilist.co") || host.equals("api.jikan.moe")
                        || host.equals("kitsu.io") || host.equals("dubbing.fandom.com")
                        || host.equals("en.wikipedia.org") || host.equals("news.google.com")
                        || host.equals("www.crunchyroll.com") || host.equals("www.animenewsnetwork.com");
                if (!allowed) return "";
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(5000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "BitAnimePro/86.0 (Android)");
                conn.setRequestProperty("Accept", "application/json, text/xml, application/xml, text/plain, */*");
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) return "";
                try (InputStream is = conn.getInputStream();
                     ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int read;
                    int total = 0;
                    while ((read = is.read(buf)) != -1 && total < 600_000) {
                        bos.write(buf, 0, read);
                        total += read;
                    }
                    return bos.toString("UTF-8");
                }
            } catch (Exception ignored) {
                return "";
            } finally {
                if (conn != null) conn.disconnect();
            }
        }

        @JavascriptInterface
        public void nativeTogglePlayPause() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.togglePlayPauseExternal(); });
        }

        @JavascriptInterface
        public void nativeCycleSpeed() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.cycleSpeedExternal(); });
        }

        @JavascriptInterface
        public void nativeOpenSubtitles() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.openSubtitlePickerExternal(); });
        }

        @JavascriptInterface
        public void nativeOpenAudioTracks() {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.openAudioPickerExternal(); });
        }

        @JavascriptInterface
        public boolean nativeEnterPip() {
            if (hybridPlayer == null) return false;
            runOnUiThread(() -> hybridPlayer.enterPipMode());
            return true;
        }

        @JavascriptInterface
        public void nativeShowEpisodePicker(String labelsJson, int currentIdx) {
            runOnUiThread(() -> {
                if (hybridPlayer == null || labelsJson == null) return;
                try {
                    org.json.JSONArray arr = new org.json.JSONArray(labelsJson);
                    String[] labels = new String[arr.length()];
                    for (int i = 0; i < arr.length(); i++) labels[i] = arr.optString(i, "Episode " + (i + 1));
                    hybridPlayer.showEpisodePickerDialog(labels, currentIdx);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void nativeSwitchDecoder(String mode) {
            runOnUiThread(() -> { if (hybridPlayer != null) hybridPlayer.switchDecoderExternal(mode); });
        }

        @JavascriptInterface
        public boolean deleteNativeVaultVideo(String pathOrUri) {
            try {
                if (pathOrUri == null || pathOrUri.trim().isEmpty()) return false;
                String trimmed = pathOrUri.trim();
                if (trimmed.startsWith("content://") || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                    return false;
                }
                File f = new File(trimmed);
                if (f.exists() && isInsidePrivateVault(f)) {
                    return f.delete();
                }
                return false;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean isNativeVaultFileExists(String pathOrUri) {
            try {
                if (pathOrUri == null || pathOrUri.trim().isEmpty()) return false;
                String trimmed = pathOrUri.trim();
                if (trimmed.startsWith("content://")) {
                    try (android.os.ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(Uri.parse(trimmed), "r")) {
                        return pfd != null;
                    } catch (Exception ex) { return false; }
                }
                File f = new File(trimmed);
                return f.exists() && f.length() > 0;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public long getNativeVaultTotalBytes() {
            long total = 0L;
            try {
                File[] files = getPrivateVaultDir().listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f != null && f.isFile() && !f.getName().equals(".nomedia") && !f.getName().endsWith(".tmp")) {
                            total += f.length();
                        }
                    }
                }
            } catch (Exception ignored) {}
            return total;
        }

        @JavascriptInterface
        public boolean clearAllNativeVaultVideos() {
            try {
                File[] files = getPrivateVaultDir().listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f != null && f.isFile() && !f.getName().equals(".nomedia")) {
                            f.delete();
                        }
                    }
                }
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean openExternalUri(String uriString, String title) {
            try {
                if (uriString == null || uriString.trim().isEmpty()) return false;
                String trimmed = uriString.trim();
                if (!trimmed.startsWith("content://") && !trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                    File localFile = new File(trimmed);
                    if (localFile.exists() && localFile.length() > 0) {
                        return launchVideoIntent(localFile, "video/*", title);
                    }
                    return false;
                }
                Uri uri = Uri.parse(trimmed);
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uri, "video/*");
                intent.putExtra("title", title != null ? title : "BitAnime Episode");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                Intent chooser = Intent.createChooser(intent, "Open with MX Player / VLC");
                chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                runOnUiThread(() -> { try { startActivity(chooser); } catch (Exception ignored) {} });
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public void setPlayerOrientation(String mode) {
            runOnUiThread(() -> {
                try {
                    if ("landscape".equalsIgnoreCase(mode)) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    else if ("portrait".equalsIgnoreCase(mode)) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                    else setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void setImmersiveFullscreen(boolean enable) {
            runOnUiThread(() -> setImmersiveSystemBars(enable));
        }

        @JavascriptInterface
        public boolean hasCachedVideo(String cacheKey) {
            try { File f = getCacheVideoFile(cacheKey); return f.exists() && f.length() > 1024; } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean playCachedVlcVideo(String cacheKey, String title, long resumeMs) {
            File f = getCacheVideoFile(cacheKey);
            if (!f.exists() || f.length() < 1024) return false;
            return launchHybridPlayback(f.getAbsolutePath(), title, resumeMs, "auto", false);
        }

        @JavascriptInterface
        public boolean openCachedVideo(String cacheKey, String mimeType, String title) {
            return launchVideoIntent(getCacheVideoFile(cacheKey), mimeType, title);
        }

        @JavascriptInterface
        public String beginLocalVideo(String cacheKey) {
            try {
                File out = getCacheVideoFile(cacheKey);
                if (out.exists()) out.delete();
                OutputStream bos = new BufferedOutputStream(new FileOutputStream(out, false), 262144);
                String id = UUID.randomUUID().toString();
                pendingSessions.put(id, new WriteSession(out, bos));
                return id;
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public void appendLocalVideoChunk(String sessionId, String base64Data) {
            try {
                WriteSession s = pendingSessions.get(sessionId);
                if (s == null || base64Data == null) return;
                s.stream.write(Base64.decode(base64Data, Base64.DEFAULT));
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public boolean finishAndPlayVlcVideo(String sessionId, String title, long resumeMs) {
            WriteSession s = pendingSessions.remove(sessionId);
            if (s == null) return false;
            try { s.stream.flush(); s.stream.close(); } catch (Exception ignored) {}
            if (!s.file.exists() || s.file.length() == 0) return false;
            return launchHybridPlayback(s.file.getAbsolutePath(), title, resumeMs, "auto", false);
        }

        @JavascriptInterface
        public boolean finishAndOpenLocalVideo(String sessionId, String mimeType, String title) {
            WriteSession s = pendingSessions.remove(sessionId);
            if (s == null) return false;
            try { s.stream.flush(); s.stream.close(); } catch (Exception ignored) {}
            return launchVideoIntent(s.file, mimeType, title);
        }

        @JavascriptInterface
        public boolean openVideoUrl(String url, String title) {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(Uri.parse(url), "video/*");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                Intent chooser = Intent.createChooser(intent, "Open stream in MX Player / VLC");
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                runOnUiThread(() -> { try { startActivity(chooser); } catch (Exception ignored) {} });
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean openExternalUrl(String url) {
            try {
                if (url == null || url.trim().isEmpty()) return false;
                final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                runOnUiThread(() -> { try { startActivity(intent); } catch (Exception ignored) {} });
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean shareJsonBackup(String fileName, String jsonContent) {
            try {
                File out = getCacheVideoFile(fileName);
                try (FileOutputStream fos = new FileOutputStream(out, false)) {
                    fos.write(jsonContent.getBytes(StandardCharsets.UTF_8));
                }
                Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", out);
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_STREAM, uri);
                intent.putExtra(Intent.EXTRA_SUBJECT, out.getName());
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                Intent chooser = Intent.createChooser(intent, "Save / Share BitAnime Backup");
                chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                runOnUiThread(() -> { try { startActivity(chooser); } catch (Exception ignored) {} });
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String otaGetStatusJson() {
            try {
                return otaUpdater != null ? otaUpdater.getStatusJson().toString() : "{}";
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface
        public void otaSetAutoCheck(boolean enabled) {
            if (otaUpdater != null) otaUpdater.setAutoCheckEnabled(enabled);
        }

        @JavascriptInterface
        public boolean otaCheckForUpdates(boolean userInitiated) {
            if (otaUpdater == null) return false;
            otaUpdater.checkForUpdates(userInitiated);
            return true;
        }

        @JavascriptInterface
        public boolean otaDownloadUpdate(String apkUrl, String sha256, int versionCode, String versionName, String assetName) {
            if (otaUpdater == null) return false;
            otaUpdater.downloadUpdate(apkUrl, sha256, versionCode, versionName, assetName);
            return true;
        }

        @JavascriptInterface
        public void otaPauseDownload() {
            if (otaUpdater != null) otaUpdater.pauseDownload();
        }

        @JavascriptInterface
        public void otaCancelDownload() {
            if (otaUpdater != null) otaUpdater.cancelAndDiscardDownload();
        }

        @JavascriptInterface
        public String otaInstallVerifiedUpdate() {
            if (otaUpdater == null) return "NO_UPDATER";
            final String[] res = new String[]{"LAUNCHED"};
            runOnUiThread(() -> {
                if (otaUpdater != null) otaUpdater.launchVerifiedInstaller(MainActivity.this);
            });
            return res[0];
        }

        @JavascriptInterface
        public boolean otaOpenReleasesPage() {
            if (otaUpdater == null) return false;
            runOnUiThread(() -> {
                if (otaUpdater != null) otaUpdater.openReleasesPage(MainActivity.this);
            });
            return true;
        }
    }
}
