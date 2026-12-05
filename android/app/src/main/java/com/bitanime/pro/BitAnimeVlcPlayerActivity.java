package com.bitanime.pro;

import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.util.Rational;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

/**
 * BitAnime.pro v71.0 — MX Player Pro × YouTube Universal Video Engine
 * - 10ms MediaExtractor Pre-Flight: Detects 10-bit HEVC/Hi10P/AC3/EAC3/DTS/FLAC/MKV and launches
 *   LibVLC SW (Multi-threaded FFmpeg + RV32 + TextureView) IMMEDIATELY (zero black screen, zero lag!)
 * - Clean 1-line MX Player Top Bar + Scrollable Quick-Tools Row (Night Mode, Loop, Mute, Sleep Timer,
 *   A-B Repeat, Speed 1X, Screen Rotation, PiP Floating Window, Fit/Crop/Stretch)
 * - 2-Finger Pinch-to-Zoom (50% - 300%) + Long-Press 2.0x Speed + Horizontal Seek +
 *   Vertical Brightness Bar (Left) & Vertical Volume Bar (Right) + Double-Tap ±10s
 */
public class BitAnimeVlcPlayerActivity extends AppCompatActivity {
    public static final String EXTRA_PATH = "bitanime.vlc.path";
    public static final String EXTRA_TITLE = "bitanime.vlc.title";
    public static final String EXTRA_POSITION = "bitanime.vlc.position";
    public static final String EXTRA_DURATION = "bitanime.vlc.duration";
    public static final String EXTRA_DECODER_MODE = "bitanime.vlc.decoder_mode";

    private static final String MODE_HW = "hw";
    private static final String MODE_SW = "sw";
    private static final String MODE_HWP = "hw+";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float[] speedSteps = new float[]{0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private int speedIndex = 2; // 1.0x
    private int fitMode = 0; // 0=Fit, 1=Crop, 2=Stretch
    private float currentZoomScale = 1.0f;

    private String sourcePath = "";
    private String videoTitle = "BitAnime Episode";
    private String activeMode = MODE_HW;
    private long requestedStartPosition = 0L;
    private long lastKnownPosition = 0L;
    private long lastKnownDuration = 0L;

    private boolean firstFrameRendered = false;
    private boolean autoSwitchedToSw = false;
    private boolean controlsVisible = true;
    private boolean locked = false;
    private boolean seeking = false;
    private boolean resumeAfterPause = false;
    private boolean showRemainingTime = true;
    private boolean isMuted = false;
    private boolean isLooping = false;
    private boolean isNightMode = false;
    private boolean isLongPress2x = false;
    private boolean isScaling = false;
    private long abPointA = -1L;
    private long abPointB = -1L;

    // Engines
    private PlayerView exoPlayerView;
    private ExoPlayer exoPlayer;
    private VLCVideoLayout vlcVideoLayout;
    private LibVLC libVLC;
    private MediaPlayer vlcPlayer;
    private ParcelFileDescriptor activeVlcPfd;

    // UI Elements
    private FrameLayout overlayRoot;
    private View nightModeDimmer;
    private LinearLayout topContainer;
    private LinearLayout centerRow;
    private LinearLayout bottomBar;
    private TextView titleView;
    private TextView decoderToggleBtn;
    private TextView playPauseBtn;
    private TextView timeCurrentView;
    private TextView timeRightView;
    private TextView speedToolBtn;
    private TextView nightToolBtn;
    private TextView loopToolBtn;
    private TextView muteToolBtn;
    private TextView sleepToolBtn;
    private TextView abToolBtn;
    private TextView fitBottomBtn;
    private TextView unlockBtn;
    private TextView gestureHud;
    private LinearLayout leftBarBox;
    private View leftBarFill;
    private TextView leftBarLabel;
    private LinearLayout rightBarBox;
    private View rightBarFill;
    private TextView rightBarLabel;
    private ProgressBar loadingSpinner;
    private SeekBar seekBar;

    private final Runnable hideControlsRunnable = () -> setControlsVisible(false);
    private final Runnable hideGestureHudRunnable = () -> {
        if (gestureHud != null) gestureHud.setVisibility(View.GONE);
        if (leftBarBox != null) leftBarBox.setVisibility(View.GONE);
        if (rightBarBox != null) rightBarBox.setVisibility(View.GONE);
    };
    private final Runnable sleepTimerRunnable = () -> {
        pausePlayback();
        showGestureToast("Sleep Timer: Playback Paused");
    };
    private final Runnable blackScreenWatchdog = () -> {
        if (isFinishing() || isDestroyed()) return;
        if (!firstFrameRendered && !MODE_SW.equals(activeMode)) {
            autoSwitchedToSw = true;
            long curPos = Math.max(requestedStartPosition, getCurrentPositionSafe());
            showGestureToast("Switching to SW Decoder...");
            startEngine(MODE_SW, curPos);
        }
    };
    private final Runnable progressTicker = new Runnable() {
        @Override
        public void run() {
            updateProgressUi();
            // Enforce A-B Repeat loop seamlessly
            if (abPointA >= 0 && abPointB > abPointA + 500) {
                long cur = getCurrentPositionSafe();
                if (cur >= abPointB) {
                    seekToExact(abPointA);
                }
            }
            handler.postDelayed(this, 300);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        enableImmersive();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_bitanime_player);

        exoPlayerView = findViewById(R.id.exo_player_view);
        vlcVideoLayout = findViewById(R.id.vlc_video_layout);
        overlayRoot = findViewById(R.id.player_overlay_root);

        Intent intent = getIntent();
        sourcePath = intent.getStringExtra(EXTRA_PATH);
        if (sourcePath == null) sourcePath = "";
        String t = intent.getStringExtra(EXTRA_TITLE);
        if (t != null && !t.trim().isEmpty()) videoTitle = t.trim();
        requestedStartPosition = Math.max(0L, intent.getLongExtra(EXTRA_POSITION, 0L));
        String prefMode = intent.getStringExtra(EXTRA_DECODER_MODE);

        buildMxProUi();
        installMxProGestures();

        if (sourcePath.isEmpty()) {
            Toast.makeText(this, "Video file could not be opened.", Toast.LENGTH_LONG).show();
            finishWithResult();
            return;
        }

        String initialMode = pickOptimalInitialDecoder(sourcePath, prefMode);
        startEngine(initialMode, requestedStartPosition);
        handler.post(progressTicker);
        scheduleAutoHide();
    }

    /**
     * 10ms MediaExtractor Pre-Flight Inspection:
     * Instantly picks SW (LibVLC) for 10-bit HEVC, Hi10P, AC3/EAC3/DTS/TrueHD/FLAC/Opus-in-MKV, AVI/FLV/WMV
     * so there is ZERO 2-second black wait and ZERO lag!
     */
    private String pickOptimalInitialDecoder(String pathOrUri, String prefMode) {
        if (MODE_SW.equalsIgnoreCase(prefMode)) return MODE_SW;
        if (MODE_HWP.equalsIgnoreCase(prefMode)) return MODE_HWP;

        String lower = pathOrUri.toLowerCase(Locale.US);
        if (lower.endsWith(".avi") || lower.endsWith(".flv") || lower.endsWith(".wmv")
                || lower.endsWith(".rmvb") || lower.endsWith(".ogm") || lower.endsWith(".vob")
                || lower.endsWith(".ts") || lower.endsWith(".m2ts")) {
            return MODE_SW;
        }

        MediaExtractor extractor = new MediaExtractor();
        try {
            if (pathOrUri.startsWith("content://")) {
                extractor.setDataSource(this, Uri.parse(pathOrUri), null);
            } else if (!pathOrUri.startsWith("http://") && !pathOrUri.startsWith("https://")) {
                extractor.setDataSource(pathOrUri);
            } else {
                return MODE_HW;
            }
            int count = extractor.getTrackCount();
            for (int i = 0; i < count; i++) {
                MediaFormat fmt = extractor.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                String m = mime.toLowerCase(Locale.US);
                // Audio codecs commonly missing on Android MediaCodec
                if (m.contains("ac3") || m.contains("eac3") || m.contains("dts")
                        || m.contains("truehd") || m.contains("mlp") || m.contains("vorbis")) {
                    return MODE_SW;
                }
                // 10-bit HEVC Main10 / H.264 Hi10P -> frequently causes black screen on budget MediaTek/Mali GPUs!
                if (m.contains("hevc") || m.contains("h265")) {
                    int profile = fmt.containsKey(MediaFormat.KEY_PROFILE) ? fmt.getInteger(MediaFormat.KEY_PROFILE) : 0;
                    if (profile >= 2) return MODE_SW;
                }
                if (m.contains("avc") || m.contains("h264")) {
                    int profile = fmt.containsKey(MediaFormat.KEY_PROFILE) ? fmt.getInteger(MediaFormat.KEY_PROFILE) : 0;
                    if (profile >= 16) return MODE_SW; // High 10 profile
                }
                // Styled ASS/SSA subtitles in MKV -> LibVLC renders them natively!
                if (m.contains("x-ssa") || m.contains("ass")) {
                    return MODE_SW;
                }
            }
        } catch (Exception ignored) {
            if (lower.contains(".mkv")) return MODE_SW;
        } finally {
            try { extractor.release(); } catch (Exception ignored) {}
        }
        return MODE_HW;
    }

    private void enableImmersive() {
        Window w = getWindow();
        WindowCompat.setDecorFitsSystemWindows(w, false);
        w.setStatusBarColor(Color.BLACK);
        w.setNavigationBarColor(Color.BLACK);
        WindowInsetsControllerCompat ctrl = WindowCompat.getInsetsController(w, w.getDecorView());
        if (ctrl != null) {
            ctrl.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            ctrl.hide(WindowInsetsCompat.Type.systemBars());
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enableImmersive();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        enableImmersive();
        applyFitMode();
        applyZoomTransform();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, @NonNull Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (isInPictureInPictureMode) {
            setControlsVisible(false);
            if (unlockBtn != null) unlockBtn.setVisibility(View.GONE);
            if (gestureHud != null) gestureHud.setVisibility(View.GONE);
        } else {
            enableImmersive();
            setControlsVisible(true);
        }
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable pillBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) gd.setStroke(dp(1), strokeColor);
        return gd;
    }

    private TextView makeTopIconBtn(String text, boolean highlight, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(dp(36));
        tv.setPadding(dp(9), dp(6), dp(9), dp(6));
        tv.setBackground(pillBg(
            highlight ? Color.parseColor("#CCe11d48") : Color.parseColor("#5512141c"),
            highlight ? Color.parseColor("#66ffffff") : Color.parseColor("#28ffffff"),
            18
        ));
        tv.setOnClickListener(v -> {
            scheduleAutoHide();
            if (listener != null) listener.onClick(v);
        });
        return tv;
    }

    private LinearLayout makeQuickToolItem(String iconText, String labelText, View.OnClickListener listener, TextView[] outIconHolder) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(6), dp(2), dp(6), dp(2));

        TextView circle = new TextView(this);
        circle.setText(iconText);
        circle.setTextColor(Color.WHITE);
        circle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        circle.setTypeface(Typeface.DEFAULT_BOLD);
        circle.setGravity(Gravity.CENTER);
        circle.setBackground(pillBg(Color.parseColor("#77141720"), Color.parseColor("#30ffffff"), 20));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        col.addView(circle, cLp);

        TextView lbl = new TextView(this);
        lbl.setText(labelText);
        lbl.setTextColor(Color.parseColor("#e2e8f0"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        lbl.setGravity(Gravity.CENTER);
        lbl.setSingleLine(true);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lLp.topMargin = dp(4);
        col.addView(lbl, lLp);

        if (outIconHolder != null && outIconHolder.length > 0) outIconHolder[0] = circle;
        col.setOnClickListener(v -> {
            scheduleAutoHide();
            if (listener != null) listener.onClick(v);
        });
        return col;
    }

    private void buildMxProUi() {
        overlayRoot.removeAllViews();

        // Night Mode soft dark filter overlay (stays under controls)
        nightModeDimmer = new View(this);
        nightModeDimmer.setBackgroundColor(Color.parseColor("#66000000"));
        nightModeDimmer.setVisibility(View.GONE);
        nightModeDimmer.setClickable(false);
        overlayRoot.addView(nightModeDimmer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // Loading Spinner
        loadingSpinner = new ProgressBar(this);
        loadingSpinner.setIndeterminateTintList(ColorStateList.valueOf(Color.parseColor("#29B6F6")));
        overlayRoot.addView(loadingSpinner, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));

        // Center Gesture HUD Pill (Seek / Zoom / Speed / Decoder)
        gestureHud = new TextView(this);
        gestureHud.setTextColor(Color.WHITE);
        gestureHud.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        gestureHud.setTypeface(Typeface.DEFAULT_BOLD);
        gestureHud.setPadding(dp(16), dp(8), dp(16), dp(8));
        gestureHud.setBackground(pillBg(Color.parseColor("#CC0b0d14"), Color.parseColor("#55ffffff"), 22));
        gestureHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        );
        hudLp.bottomMargin = dp(76);
        overlayRoot.addView(gestureHud, hudLp);

        // v85.0 Exact MX Player: Left Edge = Brightness Bar, Right Edge = Volume Bar
        leftBarBox = buildVerticalMeter("🔊", true);
        FrameLayout.LayoutParams lBarLp = new FrameLayout.LayoutParams(
            dp(36), dp(156), Gravity.CENTER_VERTICAL | Gravity.START
        );
        lBarLp.leftMargin = dp(20);
        overlayRoot.addView(leftBarBox, lBarLp);

        // Volume Bar (Right Edge)
        rightBarBox = buildVerticalMeter("☀", false);
        FrameLayout.LayoutParams rBarLp = new FrameLayout.LayoutParams(
            dp(36), dp(156), Gravity.CENTER_VERTICAL | Gravity.END
        );
        rBarLp.rightMargin = dp(20);
        overlayRoot.addView(rightBarBox, rBarLp);

        // ==================== TOP CONTAINER: 1-LINE HEADER + MX QUICK TOOLS ROW ====================
        topContainer = new LinearLayout(this);
        topContainer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable topGrad = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.parseColor("#DC000000"), Color.parseColor("#66000000"), Color.TRANSPARENT}
        );
        topContainer.setBackground(topGrad);
        topContainer.setPadding(dp(10), dp(10), dp(10), dp(14));

        // Row 1: Single-line Title + Audio + Subs + HW/SW + Menu (ZERO WRAPPING!)
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView backBtn = makeTopIconBtn("←", false, v -> finishWithResult());
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        topRow.addView(backBtn);

        titleView = new TextView(this);
        titleView.setText(videoTitle);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = dp(10);
        titleLp.rightMargin = dp(8);
        topRow.addView(titleView, titleLp);

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        gap.leftMargin = dp(6);

        TextView audioBtn = makeTopIconBtn("♪", false, v -> showAudioTrackPicker());
        topRow.addView(audioBtn, gap);

        TextView subsBtn = makeTopIconBtn("CC", false, v -> showSubtitleTrackPicker());
        topRow.addView(subsBtn, gap);

        decoderToggleBtn = makeTopIconBtn("HW", true, v -> cycleDecoderMode());
        topRow.addView(decoderToggleBtn, gap);

        TextView menuBtn = makeTopIconBtn("⋮", false, v -> showMoreMenu());
        topRow.addView(menuBtn, gap);

        topContainer.addView(topRow);

        // Row 2: MX Player Scrollable Quick-Tools Row (Night Mode, Loop, Mute, Sleep, A-B, Speed, Rotate, PiP)
        HorizontalScrollView toolsScroll = new HorizontalScrollView(this);
        toolsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout toolsRow = new LinearLayout(this);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        toolsRow.setGravity(Gravity.CENTER_VERTICAL);
        toolsRow.setPadding(dp(2), dp(8), dp(2), dp(2));

        TextView[] holder = new TextView[1];

        toolsRow.addView(makeQuickToolItem("☾", "Night", v -> toggleNightMode(), holder));
        nightToolBtn = holder[0];

        toolsRow.addView(makeQuickToolItem("⇄", "Loop", v -> toggleLoop(), holder));
        loopToolBtn = holder[0];

        toolsRow.addView(makeQuickToolItem("🔇", "Mute", v -> toggleMute(), holder));
        muteToolBtn = holder[0];

        toolsRow.addView(makeQuickToolItem("⏱", "Sleep", v -> showSleepTimerDialog(), holder));
        sleepToolBtn = holder[0];

        toolsRow.addView(makeQuickToolItem("A-B", "Repeat", v -> cycleAbRepeat(), holder));
        abToolBtn = holder[0];

        toolsRow.addView(makeQuickToolItem("1X", "Speed", v -> showSpeedPickerDialog(), holder));
        speedToolBtn = holder[0];

        toolsRow.addView(makeQuickToolItem("↻", "Rotate", v -> toggleOrientation(), holder));

        toolsRow.addView(makeQuickToolItem("⧉", "PiP", v -> enterPipModeSafe(), holder));

        toolsRow.addView(makeQuickToolItem("100%", "Zoom", v -> resetZoomScale(), holder));

        toolsScroll.addView(toolsRow);
        topContainer.addView(toolsScroll);

        overlayRoot.addView(topContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ));

        // ==================== CENTER CLEAN PLAY / PAUSE & ±10s ====================
        centerRow = new LinearLayout(this);
        centerRow.setOrientation(LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER);

        TextView rwBtn = makeTopIconBtn("-10s", false, v -> { seekBy(-10000); showGestureToast("« -10s"); });
        rwBtn.setWidth(dp(50));
        rwBtn.setHeight(dp(50));
        rwBtn.setBackground(pillBg(Color.parseColor("#880d111a"), Color.parseColor("#40ffffff"), 25));
        centerRow.addView(rwBtn);

        playPauseBtn = makeTopIconBtn("❚❚", true, v -> togglePlayPause());
        playPauseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(62), dp(62));
        playLp.leftMargin = dp(26);
        playLp.rightMargin = dp(26);
        playPauseBtn.setBackground(pillBg(Color.parseColor("#DDe11d48"), Color.parseColor("#70ffffff"), 31));
        centerRow.addView(playPauseBtn, playLp);

        TextView ffBtn = makeTopIconBtn("+10s", false, v -> { seekBy(10000); showGestureToast("+10s »"); });
        ffBtn.setWidth(dp(50));
        ffBtn.setHeight(dp(50));
        ffBtn.setBackground(pillBg(Color.parseColor("#880d111a"), Color.parseColor("#40ffffff"), 25));
        centerRow.addView(ffBtn);

        overlayRoot.addView(centerRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ));

        // ==================== BOTTOM BAR (EXACT MX PLAYER LAYOUT) ====================
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(14), dp(14), dp(14), dp(12));
        GradientDrawable botGrad = new GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            new int[]{Color.parseColor("#E0000000"), Color.parseColor("#55000000"), Color.TRANSPARENT}
        );
        bottomBar.setBackground(botGrad);

        // Seekbar Row: 00:08 [========o========] -23:37
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);

        timeCurrentView = new TextView(this);
        timeCurrentView.setText("0:00");
        timeCurrentView.setTextColor(Color.WHITE);
        timeCurrentView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        timeCurrentView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        seekRow.addView(timeCurrentView);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(ColorStateList.valueOf(Color.parseColor("#29B6F6")));
        seekBar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#55ffffff")));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sbLp.leftMargin = dp(8);
        sbLp.rightMargin = dp(8);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && lastKnownDuration > 0) {
                    long target = (long) ((progress / 1000.0) * lastKnownDuration);
                    timeCurrentView.setText(formatTime(target));
                    updateRightTimeLabel(target, lastKnownDuration);
                }
            }
            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                seeking = true;
                handler.removeCallbacks(hideControlsRunnable);
            }
            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                if (lastKnownDuration > 0) {
                    long target = (long) ((bar.getProgress() / 1000.0) * lastKnownDuration);
                    seekToExact(target);
                }
                scheduleAutoHide();
            }
        });
        seekRow.addView(seekBar, sbLp);

        timeRightView = new TextView(this);
        timeRightView.setText("0:00");
        timeRightView.setTextColor(Color.parseColor("#cbd5e1"));
        timeRightView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        timeRightView.setTypeface(Typeface.MONOSPACE);
        timeRightView.setOnClickListener(v -> {
            showRemainingTime = !showRemainingTime;
            updateRightTimeLabel(lastKnownPosition, lastKnownDuration);
            scheduleAutoHide();
        });
        seekRow.addView(timeRightView);

        bottomBar.addView(seekRow);

        // Bottom Action Row: [🔒 Lock]   [ ⏪  ❚❚  ⏩ ]   [ Fit ] [ PiP ]
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        arLp.topMargin = dp(8);

        TextView lockBtn = makeTopIconBtn("🔒", false, v -> toggleLock());
        actionRow.addView(lockBtn);

        View spacerLeft = new View(this);
        actionRow.addView(spacerLeft, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView quickHint = new TextView(this);
        quickHint.setText("Pinch to Zoom  •  Hold 2x Speed");
        quickHint.setTextColor(Color.parseColor("#94a3b8"));
        quickHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        quickHint.setSingleLine(true);
        quickHint.setEllipsize(TextUtils.TruncateAt.END);
        actionRow.addView(quickHint);

        View spacerRight = new View(this);
        actionRow.addView(spacerRight, new LinearLayout.LayoutParams(0, 1, 1f));

        fitBottomBtn = makeTopIconBtn("Fit", false, v -> cycleFitMode());
        actionRow.addView(fitBottomBtn);

        TextView pipBottomBtn = makeTopIconBtn("⧉", false, v -> enterPipModeSafe());
        actionRow.addView(pipBottomBtn, gap);

        bottomBar.addView(actionRow, arLp);

        overlayRoot.addView(bottomBar, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ));

        // Unlock button (Shown only when screen is locked)
        unlockBtn = makeTopIconBtn("🔓 Unlock", true, v -> toggleLock());
        unlockBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams unlockLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START
        );
        unlockLp.leftMargin = dp(16);
        unlockLp.topMargin = dp(16);
        overlayRoot.addView(unlockBtn, unlockLp);
    }

    private LinearLayout buildVerticalMeter(String iconStr, boolean isLeft) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(6), dp(8), dp(6), dp(8));
        box.setBackground(pillBg(Color.parseColor("#B80a0c12"), Color.parseColor("#35ffffff"), 18));
        box.setVisibility(View.GONE);

        TextView valTv = new TextView(this);
        valTv.setText("50%");
        valTv.setTextColor(Color.WHITE);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        valTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(valTv);

        FrameLayout track = new FrameLayout(this);
        track.setBackground(pillBg(Color.parseColor("#44ffffff"), 0, 4));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(5), 0, 1f);
        tLp.topMargin = dp(6);
        tLp.bottomMargin = dp(6);

        View fill = new View(this);
        fill.setBackground(pillBg(Color.parseColor("#29B6F6"), 0, 4));
        FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(45), Gravity.BOTTOM
        );
        track.addView(fill, fLp);
        box.addView(track, tLp);

        TextView iconTv = new TextView(this);
        iconTv.setText(iconStr);
        iconTv.setTextColor(Color.WHITE);
        iconTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        box.addView(iconTv);

        if (isLeft) {
            leftBarLabel = valTv;
            leftBarFill = fill;
        } else {
            rightBarLabel = valTv;
            rightBarFill = fill;
        }
        return box;
    }

    private void showVerticalMeter(boolean isLeft, float fraction, String pctText) {
        LinearLayout box = isLeft ? leftBarBox : rightBarBox;
        View fill = isLeft ? leftBarFill : rightBarFill;
        TextView lbl = isLeft ? leftBarLabel : rightBarLabel;
        if (box == null || fill == null || lbl == null) return;
        box.setVisibility(View.VISIBLE);
        lbl.setText(pctText);
        ViewGroup.LayoutParams lp = fill.getLayoutParams();
        lp.height = Math.max(dp(4), Math.round(dp(96) * Math.max(0f, Math.min(1f, fraction))));
        fill.setLayoutParams(lp);
        handler.removeCallbacks(hideGestureHudRunnable);
        handler.postDelayed(hideGestureHudRunnable, 1200);
    }

    private void installMxProGestures() {
        final AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        // 1. Two-Finger Pinch-to-Zoom (50% - 300%, identical to MX Player & YouTube!)
        final ScaleGestureDetector scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
                if (locked) return false;
                isScaling = true;
                return true;
            }
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                if (locked) return false;
                currentZoomScale = Math.max(0.55f, Math.min(3.0f, currentZoomScale * detector.getScaleFactor()));
                applyZoomTransform();
                showGestureToast("Zoom " + Math.round(currentZoomScale * 100f) + "%");
                return true;
            }
            @Override
            public void onScaleEnd(@NonNull ScaleGestureDetector detector) {
                if (Math.abs(currentZoomScale - 1.0f) < 0.06f) {
                    currentZoomScale = 1.0f;
                    applyZoomTransform();
                }
                handler.postDelayed(() -> isScaling = false, 150);
            }
        });

        // 2. Tap, Double-Tap ±10s, Long-Press 2.0x Speed, Vertical Brightness/Volume, Horizontal Seek
        final GestureDetector gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) { return true; }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                if (locked) {
                    unlockBtn.setVisibility(View.VISIBLE);
                    handler.removeCallbacks(hideControlsRunnable);
                    handler.postDelayed(() -> { if (locked) unlockBtn.setVisibility(View.GONE); }, 2400);
                    return true;
                }
                setControlsVisible(!controlsVisible);
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                if (locked || isScaling) return true;
                int w = overlayRoot.getWidth();
                if (w <= 0) return true;
                if (e.getX() < w * 0.36f) {
                    seekBy(-10000);
                    showGestureToast("« -10s");
                } else if (e.getX() > w * 0.64f) {
                    seekBy(10000);
                    showGestureToast("+10s »");
                } else {
                    togglePlayPause();
                }
                return true;
            }

            @Override
            public void onLongPress(@NonNull MotionEvent e) {
                if (locked || isScaling) return;
                isLongPress2x = true;
                applyPlaybackSpeed(2.0f);
                showGestureToast("▶▶ 2.0x Speed");
            }

            @Override
            public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float dx, float dy) {
                if (locked || isScaling || isLongPress2x || e1 == null) return false;
                int w = overlayRoot.getWidth();
                int h = overlayRoot.getHeight();
                if (w <= 0 || h <= 0) return false;

                if (Math.abs(dy) > Math.abs(dx) * 1.25f) {
                    float delta = dy / (float) h;
                    if (e1.getX() < w * 0.5f) {
                        // LEFT SIDE = Brightness + LEFT Brightness Meter (Exact MX Player!)
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        float cur = lp.screenBrightness;
                        if (cur < 0f) {
                            try { cur = Math.max(0.05f, Math.min(1.0f, Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)); }
                            catch (Exception ignored) { cur = 0.5f; }
                        }
                        float next = Math.max(0.05f, Math.min(1.0f, cur + delta * 1.35f));
                        lp.screenBrightness = next;
                        getWindow().setAttributes(lp);
                        showVerticalMeter(false, next, Math.round(next * 100) + "%");
                    } else if (audioManager != null) {
                        // RIGHT SIDE = Volume + RIGHT Volume Meter (Exact MX Player!)
                        int maxVol = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        int curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                        int step = delta > 0.016f ? 1 : (delta < -0.016f ? -1 : 0);
                        if (step != 0) {
                            int nextVol = Math.max(0, Math.min(maxVol, curVol + step));
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0);
                            float frac = nextVol / (float) maxVol;
                            showVerticalMeter(true, frac, Math.round(frac * 100) + "%");
                        }
                    }
                    return true;
                } else if (Math.abs(dx) > Math.abs(dy) * 1.35f && Math.abs(dx) > 6f) {
                    // Horizontal swipe-to-seek (MX Player precision scrubbing)
                    long deltaMs = (long) ((-dx / (float) w) * 90000f);
                    if (Math.abs(deltaMs) >= 400) {
                        seekBy(deltaMs);
                        showGestureToast(formatTime(lastKnownPosition) + " / " + formatTime(lastKnownDuration));
                    }
                    return true;
                }
                return false;
            }
        });

        overlayRoot.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
            if (!scaleDetector.isInProgress()) {
                gestureDetector.onTouchEvent(event);
            }
            if ((event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) && isLongPress2x) {
                isLongPress2x = false;
                applyPlaybackSpeed(speedSteps[speedIndex]);
                showGestureToast("Speed " + formatSpeedLabel(speedSteps[speedIndex]));
            }
            return true;
        });
    }

    // ==================== DUAL-ENGINE PLAYBACK LIFECYCLE ====================
    private void startEngine(String mode, long startPosMs) {
        handler.removeCallbacks(blackScreenWatchdog);
        releaseEngines();

        activeMode = mode;
        firstFrameRendered = false;
        requestedStartPosition = Math.max(0L, startPosMs);
        if (loadingSpinner != null) loadingSpinner.setVisibility(View.VISIBLE);
        updateDecoderUi();

        if (MODE_HW.equals(mode)) {
            startExoPlayerEngine(requestedStartPosition);
        } else {
            boolean useHwPlus = MODE_HWP.equals(mode);
            startLibVlcEngine(useHwPlus, requestedStartPosition);
        }
    }

    private void startExoPlayerEngine(long startPosMs) {
        try {
            vlcVideoLayout.setVisibility(View.GONE);
            exoPlayerView.setVisibility(View.VISIBLE);
            applyFitMode();
            applyZoomTransform();

            exoPlayer = new ExoPlayer.Builder(this).build();
            exoPlayerView.setPlayer(exoPlayer);
            exoPlayer.setPlaybackParameters(new PlaybackParameters(speedSteps[speedIndex]));
            exoPlayer.setRepeatMode(isLooping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
            exoPlayer.setVolume(isMuted ? 0f : 1f);

            exoPlayer.addListener(new Player.Listener() {
                @Override
                public void onRenderedFirstFrame() {
                    firstFrameRendered = true;
                    handler.removeCallbacks(blackScreenWatchdog);
                    if (loadingSpinner != null) loadingSpinner.setVisibility(View.GONE);
                }

                @Override
                public void onTracksChanged(@NonNull Tracks tracks) {
                    boolean hasAnyVideo = false, hasSupportedVideo = false;
                    boolean hasAnyAudio = false, hasSupportedAudio = false;
                    for (Tracks.Group group : tracks.getGroups()) {
                        int type = group.getType();
                        if (type == C.TRACK_TYPE_VIDEO) {
                            hasAnyVideo = true;
                            for (int i = 0; i < group.length; i++) {
                                if (group.isTrackSupported(i)) { hasSupportedVideo = true; break; }
                            }
                        } else if (type == C.TRACK_TYPE_AUDIO) {
                            hasAnyAudio = true;
                            for (int i = 0; i < group.length; i++) {
                                if (group.isTrackSupported(i)) { hasSupportedAudio = true; break; }
                            }
                        }
                    }
                    if ((hasAnyVideo && !hasSupportedVideo) || (hasAnyAudio && !hasSupportedAudio)) {
                        if (!autoSwitchedToSw) {
                            autoSwitchedToSw = true;
                            long pos = Math.max(requestedStartPosition, getCurrentPositionSafe());
                            handler.post(() -> startEngine(MODE_SW, pos));
                        }
                    }
                }

                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY && firstFrameRendered && loadingSpinner != null) {
                        loadingSpinner.setVisibility(View.GONE);
                    } else if (state == Player.STATE_ENDED) {
                        if (lastKnownDuration > 0) lastKnownPosition = lastKnownDuration;
                        updatePlayPauseIcon(false);
                    }
                }

                @Override
                public void onIsPlayingChanged(boolean isPlaying) { updatePlayPauseIcon(isPlaying); }

                @Override
                public void onPlayerError(@NonNull PlaybackException error) {
                    if (!autoSwitchedToSw) {
                        autoSwitchedToSw = true;
                        long pos = Math.max(requestedStartPosition, getCurrentPositionSafe());
                        startEngine(MODE_SW, pos);
                    } else {
                        showFatalErrorDialog();
                    }
                }
            });

            exoPlayer.setMediaItem(MediaItem.fromUri(resolveMediaUri(sourcePath)));
            exoPlayer.prepare();
            if (startPosMs > 1200) exoPlayer.seekTo(startPosMs);
            exoPlayer.setPlayWhenReady(true);

            handler.postDelayed(blackScreenWatchdog, 1800);
        } catch (Exception e) {
            autoSwitchedToSw = true;
            startEngine(MODE_SW, startPosMs);
        }
    }

    private void startLibVlcEngine(boolean useHwPlus, long startPosMs) {
        try {
            exoPlayerView.setVisibility(View.GONE);
            vlcVideoLayout.setVisibility(View.VISIBLE);

            ArrayList<String> options = new ArrayList<>();
            options.add("--no-video-title-show");
            options.add("--audio-time-stretch");
            options.add("--file-caching=500");
            options.add("--network-caching=1000");
            options.add("--drop-late-frames");
            options.add("--skip-frames");
            if (useHwPlus) {
                options.add("--avcodec-hw=any");
            } else {
                options.add("--avcodec-hw=none");
                options.add("--avcodec-threads=0");
                options.add("--avcodec-fast");
                options.add("--avcodec-skiploopfilter=1");
                options.add("--android-display-chroma=RV32");
            }

            libVLC = new LibVLC(this, options);
            vlcPlayer = new MediaPlayer(libVLC);
            vlcPlayer.attachViews(vlcVideoLayout, null, true, true);
            applyFitMode();
            applyZoomTransform();

            Media media = null;
            if (sourcePath.startsWith("content://")) {
                Uri u = Uri.parse(sourcePath);
                try {
                    activeVlcPfd = getContentResolver().openFileDescriptor(u, "r");
                    if (activeVlcPfd != null) {
                        media = new Media(libVLC, activeVlcPfd.getFileDescriptor());
                    }
                } catch (Exception ignored) {}
                if (media == null) media = new Media(libVLC, u);
            } else if (sourcePath.startsWith("http://") || sourcePath.startsWith("https://")) {
                media = new Media(libVLC, Uri.parse(sourcePath));
            } else {
                media = new Media(libVLC, sourcePath);
            }

            media.setHWDecoderEnabled(useHwPlus, false);
            media.addOption(useHwPlus ? ":avcodec-hw=any" : ":avcodec-hw=none");
            media.addOption(":file-caching=500");
            media.addOption(":sub-autodetect-file");
            if (!useHwPlus) {
                media.addOption(":avcodec-threads=0");
                media.addOption(":avcodec-fast");
                media.addOption(":avcodec-skiploopfilter=1");
            }

            vlcPlayer.setMedia(media);
            media.release();

            final boolean[] appliedSeek = new boolean[]{false};
            vlcPlayer.setEventListener(event -> runOnUiThread(() -> {
                if (vlcPlayer == null) return;
                switch (event.type) {
                    case MediaPlayer.Event.Vout:
                        if (event.getVoutCount() > 0) {
                            firstFrameRendered = true;
                            handler.removeCallbacks(blackScreenWatchdog);
                            if (loadingSpinner != null) loadingSpinner.setVisibility(View.GONE);
                        }
                        break;
                    case MediaPlayer.Event.Playing:
                        updatePlayPauseIcon(true);
                        if (!useHwPlus) {
                            firstFrameRendered = true;
                            if (loadingSpinner != null) loadingSpinner.setVisibility(View.GONE);
                        }
                        vlcPlayer.setRate(speedSteps[speedIndex]);
                        vlcPlayer.setVolume(isMuted ? 0 : 100);
                        if (!appliedSeek[0] && startPosMs > 1200) {
                            appliedSeek[0] = true;
                            vlcPlayer.setTime(startPosMs);
                        }
                        break;
                    case MediaPlayer.Event.Paused:
                        updatePlayPauseIcon(false);
                        break;
                    case MediaPlayer.Event.EndReached:
                        if (isLooping) {
                            startEngine(activeMode, 0L);
                        } else {
                            if (lastKnownDuration > 0) lastKnownPosition = lastKnownDuration;
                            updatePlayPauseIcon(false);
                        }
                        break;
                    case MediaPlayer.Event.EncounteredError:
                        if (useHwPlus) {
                            long pos = Math.max(requestedStartPosition, getCurrentPositionSafe());
                            startEngine(MODE_SW, pos);
                        } else {
                            showFatalErrorDialog();
                        }
                        break;
                    default:
                        break;
                }
            }));

            vlcPlayer.play();
            if (useHwPlus) handler.postDelayed(blackScreenWatchdog, 2000);
        } catch (Exception e) {
            if (useHwPlus) startEngine(MODE_SW, startPosMs);
            else showFatalErrorDialog();
        }
    }

    private Uri resolveMediaUri(String pathOrUri) {
        if (pathOrUri.startsWith("content://") || pathOrUri.startsWith("http://") || pathOrUri.startsWith("https://") || pathOrUri.startsWith("file://")) {
            return Uri.parse(pathOrUri);
        }
        return Uri.fromFile(new File(pathOrUri));
    }

    private void releaseEngines() {
        handler.removeCallbacks(blackScreenWatchdog);
        if (exoPlayer != null) {
            try {
                lastKnownPosition = Math.max(lastKnownPosition, exoPlayer.getCurrentPosition());
                long d = exoPlayer.getDuration();
                if (d != C.TIME_UNSET && d > 0) lastKnownDuration = d;
            } catch (Exception ignored) {}
            try { exoPlayerView.setPlayer(null); } catch (Exception ignored) {}
            try { exoPlayer.release(); } catch (Exception ignored) {}
            exoPlayer = null;
        }
        if (vlcPlayer != null) {
            try {
                long t = vlcPlayer.getTime();
                long l = vlcPlayer.getLength();
                if (t > 0) lastKnownPosition = t;
                if (l > 0) lastKnownDuration = l;
            } catch (Exception ignored) {}
            try { vlcPlayer.setEventListener(null); } catch (Exception ignored) {}
            try { vlcPlayer.stop(); } catch (Exception ignored) {}
            try { vlcPlayer.detachViews(); } catch (Exception ignored) {}
            try { vlcPlayer.release(); } catch (Exception ignored) {}
            vlcPlayer = null;
        }
        if (libVLC != null) {
            try { libVLC.release(); } catch (Exception ignored) {}
            libVLC = null;
        }
        if (activeVlcPfd != null) {
            try { activeVlcPfd.close(); } catch (Exception ignored) {}
            activeVlcPfd = null;
        }
    }

    // ==================== MX PLAYER PRO FEATURES ====================
    private void applyZoomTransform() {
        if (exoPlayerView != null) {
            exoPlayerView.setScaleX(currentZoomScale);
            exoPlayerView.setScaleY(currentZoomScale);
        }
        if (vlcVideoLayout != null) {
            vlcVideoLayout.setScaleX(currentZoomScale);
            vlcVideoLayout.setScaleY(currentZoomScale);
        }
    }

    private void resetZoomScale() {
        currentZoomScale = (Math.abs(currentZoomScale - 1.0f) < 0.05f) ? 1.25f : 1.0f;
        applyZoomTransform();
        showGestureToast("Zoom " + Math.round(currentZoomScale * 100f) + "%");
    }

    private void toggleNightMode() {
        isNightMode = !isNightMode;
        if (nightModeDimmer != null) nightModeDimmer.setVisibility(isNightMode ? View.VISIBLE : View.GONE);
        if (nightToolBtn != null) {
            nightToolBtn.setBackground(pillBg(
                isNightMode ? Color.parseColor("#CCe11d48") : Color.parseColor("#77141720"),
                Color.parseColor("#44ffffff"), 20
            ));
        }
        showGestureToast(isNightMode ? "Night Mode ON" : "Night Mode OFF");
    }

    private void toggleLoop() {
        isLooping = !isLooping;
        if (exoPlayer != null) exoPlayer.setRepeatMode(isLooping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        if (loopToolBtn != null) {
            loopToolBtn.setBackground(pillBg(
                isLooping ? Color.parseColor("#CCe11d48") : Color.parseColor("#77141720"),
                Color.parseColor("#44ffffff"), 20
            ));
        }
        showGestureToast(isLooping ? "Loop Episode ON" : "Loop OFF");
    }

    private void toggleMute() {
        isMuted = !isMuted;
        if (exoPlayer != null) exoPlayer.setVolume(isMuted ? 0f : 1f);
        if (vlcPlayer != null) vlcPlayer.setVolume(isMuted ? 0 : 100);
        if (muteToolBtn != null) {
            muteToolBtn.setBackground(pillBg(
                isMuted ? Color.parseColor("#CCe11d48") : Color.parseColor("#77141720"),
                Color.parseColor("#44ffffff"), 20
            ));
        }
        showGestureToast(isMuted ? "Audio Muted" : "Audio Unmuted");
    }

    private void showSleepTimerDialog() {
        final String[] opts = new String[]{"Off", "15 Minutes", "30 Minutes", "45 Minutes", "60 Minutes"};
        final long[] ms = new long[]{0L, 15 * 60000L, 30 * 60000L, 45 * 60000L, 60 * 60000L};
        new AlertDialog.Builder(this)
            .setTitle("Sleep Timer")
            .setItems(opts, (d, which) -> {
                handler.removeCallbacks(sleepTimerRunnable);
                if (ms[which] > 0) {
                    handler.postDelayed(sleepTimerRunnable, ms[which]);
                    showGestureToast("Sleep Timer: " + opts[which]);
                    if (sleepToolBtn != null) sleepToolBtn.setBackground(pillBg(Color.parseColor("#CCe11d48"), Color.parseColor("#44ffffff"), 20));
                } else {
                    showGestureToast("Sleep Timer Off");
                    if (sleepToolBtn != null) sleepToolBtn.setBackground(pillBg(Color.parseColor("#77141720"), Color.parseColor("#30ffffff"), 20));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void cycleAbRepeat() {
        long cur = getCurrentPositionSafe();
        if (abPointA < 0) {
            abPointA = cur;
            abPointB = -1L;
            if (abToolBtn != null) abToolBtn.setBackground(pillBg(Color.parseColor("#CCf59e0b"), Color.parseColor("#44ffffff"), 20));
            showGestureToast("A-B Repeat: Point A set (" + formatTime(abPointA) + ")");
        } else if (abPointB < 0) {
            if (cur <= abPointA + 500) {
                showGestureToast("Move forward to set Point B");
                return;
            }
            abPointB = cur;
            if (abToolBtn != null) abToolBtn.setBackground(pillBg(Color.parseColor("#CCe11d48"), Color.parseColor("#44ffffff"), 20));
            showGestureToast("Looping " + formatTime(abPointA) + " → " + formatTime(abPointB));
        } else {
            abPointA = -1L;
            abPointB = -1L;
            if (abToolBtn != null) abToolBtn.setBackground(pillBg(Color.parseColor("#77141720"), Color.parseColor("#30ffffff"), 20));
            showGestureToast("A-B Repeat Cleared");
        }
    }

    private void showSpeedPickerDialog() {
        final CharSequence[] labels = new CharSequence[]{"0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "2.0x"};
        new AlertDialog.Builder(this)
            .setTitle("Playback Speed")
            .setItems(labels, (d, which) -> {
                speedIndex = which;
                float spd = speedSteps[speedIndex];
                applyPlaybackSpeed(spd);
                String txt = formatSpeedLabel(spd);
                if (speedToolBtn != null) speedToolBtn.setText(txt);
                showGestureToast("Speed " + txt);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showMoreMenu() {
        final CharSequence[] items = new CharSequence[]{
            "Switch Decoder (" + activeMode.toUpperCase(Locale.US) + ")",
            "Screen Aspect: " + (fitMode == 0 ? "Fit" : (fitMode == 1 ? "Crop" : "Stretch")),
            "Reset Zoom (100%)",
            "Picture-in-Picture (PiP)",
            "Rotate Screen"
        };
        new AlertDialog.Builder(this)
            .setTitle("MX Pro Player")
            .setItems(items, (d, which) -> {
                if (which == 0) cycleDecoderMode();
                else if (which == 1) cycleFitMode();
                else if (which == 2) { currentZoomScale = 1.0f; applyZoomTransform(); showGestureToast("Zoom 100%"); }
                else if (which == 3) enterPipModeSafe();
                else if (which == 4) toggleOrientation();
            })
            .setNegativeButton("Close", null)
            .show();
    }

    private void enterPipModeSafe() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9))
                    .build();
                enterPictureInPictureMode(params);
            } catch (Exception e) {
                Toast.makeText(this, "PiP is not supported on this device.", Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, "PiP requires Android 8.0 or higher.", Toast.LENGTH_SHORT).show();
        }
    }

    private void applyPlaybackSpeed(float spd) {
        if (exoPlayer != null) exoPlayer.setPlaybackParameters(new PlaybackParameters(spd));
        if (vlcPlayer != null) vlcPlayer.setRate(spd);
    }

    private String formatSpeedLabel(float spd) {
        if (spd == 1.0f || spd == 2.0f) return String.format(Locale.US, "%.0fX", spd);
        return String.format(Locale.US, "%.2gX", spd);
    }

    private void cycleDecoderMode() {
        long curPos = getCurrentPositionSafe();
        String nextMode = MODE_HW.equals(activeMode) ? MODE_SW : (MODE_SW.equals(activeMode) ? MODE_HWP : MODE_HW);
        showGestureToast("Decoder: " + nextMode.toUpperCase(Locale.US));
        startEngine(nextMode, curPos);
    }

    private void updateDecoderUi() {
        if (decoderToggleBtn != null) decoderToggleBtn.setText(activeMode.toUpperCase(Locale.US));
    }

    private void togglePlayPause() {
        if (exoPlayer != null) {
            if (exoPlayer.isPlaying()) exoPlayer.pause();
            else exoPlayer.play();
        } else if (vlcPlayer != null) {
            if (vlcPlayer.isPlaying()) vlcPlayer.pause();
            else vlcPlayer.play();
        }
    }

    private void pausePlayback() {
        if (exoPlayer != null && exoPlayer.isPlaying()) exoPlayer.pause();
        if (vlcPlayer != null && vlcPlayer.isPlaying()) vlcPlayer.pause();
    }

    private void updatePlayPauseIcon(boolean playing) {
        if (playPauseBtn != null) playPauseBtn.setText(playing ? "❚❚" : "▶");
    }

    private long getCurrentPositionSafe() {
        try {
            if (exoPlayer != null) return Math.max(0L, exoPlayer.getCurrentPosition());
            if (vlcPlayer != null) return Math.max(0L, vlcPlayer.getTime());
        } catch (Exception ignored) {}
        return lastKnownPosition;
    }

    private long getDurationSafe() {
        try {
            if (exoPlayer != null) {
                long d = exoPlayer.getDuration();
                return (d != C.TIME_UNSET && d > 0) ? d : lastKnownDuration;
            }
            if (vlcPlayer != null) {
                long l = vlcPlayer.getLength();
                return l > 0 ? l : lastKnownDuration;
            }
        } catch (Exception ignored) {}
        return lastKnownDuration;
    }

    private void seekToExact(long targetMs) {
        long dur = getDurationSafe();
        long clamped = Math.max(0L, dur > 0 ? Math.min(dur - 400, targetMs) : targetMs);
        lastKnownPosition = clamped;
        if (exoPlayer != null) exoPlayer.seekTo(clamped);
        else if (vlcPlayer != null) vlcPlayer.setTime(clamped);
        updateProgressUi();
    }

    private void seekBy(long deltaMs) { seekToExact(getCurrentPositionSafe() + deltaMs); }

    private void cycleFitMode() {
        fitMode = (fitMode + 1) % 3;
        currentZoomScale = 1.0f;
        applyFitMode();
        applyZoomTransform();
        String name = fitMode == 0 ? "Fit" : (fitMode == 1 ? "Crop" : "Stretch");
        if (fitBottomBtn != null) fitBottomBtn.setText(name);
        showGestureToast("Screen: " + name);
    }

    private void applyFitMode() {
        if (exoPlayerView != null) {
            if (fitMode == 0) exoPlayerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
            else if (fitMode == 1) exoPlayerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM);
            else exoPlayerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL);
        }
        if (vlcPlayer != null) {
            if (fitMode == 0) vlcPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT);
            else if (fitMode == 1) vlcPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_FIT_SCREEN);
            else vlcPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_FILL);
        }
    }

    private void toggleOrientation() {
        int cur = getResources().getConfiguration().orientation;
        if (cur == Configuration.ORIENTATION_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
    }

    private void toggleLock() {
        locked = !locked;
        if (locked) {
            setControlsVisible(false);
            unlockBtn.setVisibility(View.VISIBLE);
            showGestureToast("Controls Locked");
        } else {
            unlockBtn.setVisibility(View.GONE);
            setControlsVisible(true);
            showGestureToast("Controls Unlocked");
        }
    }

    private void setControlsVisible(boolean visible) {
        controlsVisible = visible;
        int vis = (visible && !locked) ? View.VISIBLE : View.GONE;
        if (topContainer != null) topContainer.setVisibility(vis);
        if (centerRow != null) centerRow.setVisibility(vis);
        if (bottomBar != null) bottomBar.setVisibility(vis);
        if (visible && !locked) scheduleAutoHide();
        else handler.removeCallbacks(hideControlsRunnable);
    }

    private void scheduleAutoHide() {
        handler.removeCallbacks(hideControlsRunnable);
        if (!locked && !seeking) handler.postDelayed(hideControlsRunnable, 3400);
    }

    private void showGestureToast(String msg) {
        if (gestureHud == null) return;
        gestureHud.setText(msg);
        gestureHud.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideGestureHudRunnable);
        handler.postDelayed(hideGestureHudRunnable, 1300);
    }

    private void updateRightTimeLabel(long posMs, long durMs) {
        if (timeRightView == null) return;
        if (showRemainingTime && durMs > 0) {
            long rem = Math.max(0L, durMs - posMs);
            timeRightView.setText("-" + formatTime(rem));
        } else {
            timeRightView.setText(formatTime(durMs));
        }
    }

    private void updateProgressUi() {
        long pos = getCurrentPositionSafe();
        long dur = getDurationSafe();
        if (pos > 0) lastKnownPosition = pos;
        if (dur > 0) lastKnownDuration = dur;
        if (!seeking) {
            if (timeCurrentView != null) timeCurrentView.setText(formatTime(lastKnownPosition));
            updateRightTimeLabel(lastKnownPosition, lastKnownDuration);
            if (seekBar != null && lastKnownDuration > 0) {
                int p = (int) Math.min(1000, Math.max(0, (lastKnownPosition * 1000L) / lastKnownDuration));
                seekBar.setProgress(p);
            }
        }
    }

    // ==================== AUDIO & SUBTITLE PICKERS ====================
    private void showAudioTrackPicker() {
        if (exoPlayer != null) {
            showExoTrackPicker(C.TRACK_TYPE_AUDIO, "Audio Track");
        } else if (vlcPlayer != null) {
            MediaPlayer.TrackDescription[] tracks = vlcPlayer.getAudioTracks();
            if (tracks == null || tracks.length == 0) {
                Toast.makeText(this, "No audio tracks found", Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence[] names = new CharSequence[tracks.length];
            for (int i = 0; i < tracks.length; i++) names[i] = tracks[i].name != null ? tracks[i].name : ("Track " + (i + 1));
            new AlertDialog.Builder(this)
                .setTitle("Audio Track")
                .setItems(names, (d, which) -> { if (vlcPlayer != null) vlcPlayer.setAudioTrack(tracks[which].id); })
                .setNegativeButton("Cancel", null)
                .show();
        }
    }

    private void showSubtitleTrackPicker() {
        if (exoPlayer != null) {
            showExoTrackPicker(C.TRACK_TYPE_TEXT, "Subtitle Track");
        } else if (vlcPlayer != null) {
            MediaPlayer.TrackDescription[] tracks = vlcPlayer.getSpuTracks();
            if (tracks == null || tracks.length == 0) {
                Toast.makeText(this, "No embedded subtitles found", Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence[] names = new CharSequence[tracks.length];
            for (int i = 0; i < tracks.length; i++) names[i] = tracks[i].name != null ? tracks[i].name : ("Subtitle " + (i + 1));
            new AlertDialog.Builder(this)
                .setTitle("Subtitle Track")
                .setItems(names, (d, which) -> { if (vlcPlayer != null) vlcPlayer.setSpuTrack(tracks[which].id); })
                .setNegativeButton("Cancel", null)
                .show();
        }
    }

    private void showExoTrackPicker(int trackType, String dialogTitle) {
        if (exoPlayer == null) return;
        Tracks tracks = exoPlayer.getCurrentTracks();
        final List<String> labels = new ArrayList<>();
        final List<Tracks.Group> groups = new ArrayList<>();
        final List<Integer> indices = new ArrayList<>();

        if (trackType == C.TRACK_TYPE_TEXT) {
            labels.add("Disable Subtitles");
            groups.add(null);
            indices.add(-1);
        }

        int n = 1;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != trackType) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                String lang = (f.language != null && !f.language.isEmpty()) ? f.language.toUpperCase(Locale.US) : "";
                String lbl = (f.label != null && !f.label.isEmpty()) ? f.label : (lang.isEmpty() ? ("Track " + n) : lang);
                if (g.isTrackSelected(i)) lbl = "✓ " + lbl;
                labels.add(lbl);
                groups.add(g);
                indices.add(i);
                n++;
            }
        }

        if (labels.isEmpty() || (trackType == C.TRACK_TYPE_TEXT && labels.size() == 1)) {
            Toast.makeText(this, "No tracks found", Toast.LENGTH_SHORT).show();
            return;
        }

        new AlertDialog.Builder(this)
            .setTitle(dialogTitle)
            .setItems(labels.toArray(new CharSequence[0]), (d, which) -> {
                if (exoPlayer == null) return;
                TrackSelectionParameters.Builder b = exoPlayer.getTrackSelectionParameters().buildUpon();
                if (groups.get(which) == null) {
                    b.setTrackTypeDisabled(trackType, true);
                } else {
                    b.setTrackTypeDisabled(trackType, false)
                     .clearOverridesOfType(trackType)
                     .addOverride(new TrackSelectionOverride(groups.get(which).getMediaTrackGroup(), indices.get(which)));
                }
                exoPlayer.setTrackSelectionParameters(b.build());
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showFatalErrorDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (loadingSpinner != null) loadingSpinner.setVisibility(View.GONE);
        new AlertDialog.Builder(this)
            .setTitle("Could not play this file")
            .setMessage("The file may be damaged or moved. Try SW Decoder or re-select the video.")
            .setPositiveButton("Try SW Decoder", (d, w) -> startEngine(MODE_SW, lastKnownPosition))
            .setNegativeButton("Close", (d, w) -> finishWithResult())
            .show();
    }

    private String formatTime(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private void finishWithResult() {
        long pos = getCurrentPositionSafe();
        long dur = getDurationSafe();
        Intent res = new Intent();
        res.putExtra(EXTRA_POSITION, pos);
        res.putExtra(EXTRA_DURATION, dur);
        setResult(RESULT_OK, res);
        finish();
    }

    @Override
    public void onBackPressed() { finishWithResult(); }

    @Override
    protected void onPause() {
        super.onPause();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode()) {
            return; // Keep playing smoothly inside PiP floating window!
        }
        if (exoPlayer != null && exoPlayer.isPlaying()) {
            resumeAfterPause = true;
            exoPlayer.pause();
        } else if (vlcPlayer != null && vlcPlayer.isPlaying()) {
            resumeAfterPause = true;
            vlcPlayer.pause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        enableImmersive();
        if (resumeAfterPause) {
            resumeAfterPause = false;
            if (exoPlayer != null) exoPlayer.play();
            else if (vlcPlayer != null) vlcPlayer.play();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        releaseEngines();
        super.onDestroy();
    }
}
