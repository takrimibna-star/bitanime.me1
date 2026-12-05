package com.bitanime.pro;

import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.net.Uri;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Rational;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.animation.OvershootInterpolator;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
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
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IMedia;
import org.videolan.libvlc.util.VLCVideoLayout;

/**
 * BitAnime.pro v72.0 — True YouTube × MX Player Pro Native Hybrid Player
 * Single live TextureView engine (Media3 ExoPlayer 1.4.1 + LibVLC 3.6.0) hosted inside MainActivity:
 *  - STATE_PORTRAIT: Pinned 16:9 YouTube player above scrollable anime details & episode orbs
 *  - STATE_FULLSCREEN: Seamless 0ms expansion into full MX Player Pro Landscape HUD
 *  - STATE_MINIMIZED: Live 72dp YouTube Mini-Bar (video keeps playing while browsing!)
 *  - Real Android PiP, 200% Audio Boost, Real Equalizer, Gallery Screenshot, External .SRT/.ASS,
 *    Night Mode, Auto-Next, Loop, Mute, Sleep Timer, A-B Repeat, Pinch-to-Zoom + Pan, Hold 2x,
 *    Accumulating Double-Tap ±10s, Vertical Brightness/Volume Bars & Horizontal Precision Seek!
 */
public class BitAnimeHybridPlayer {

    public interface HostCallbacks {
        void onLayoutStateChanged(int mode);
        void onProgressSync(long posMs, long durMs, boolean isPlaying);
        void onEpisodeNavRequested(String direction);
        void onOpenEpisodePickerRequested();
        void onAutoNextTriggered();
        void onPickExternalSubtitleRequested();
        void onPlayerClosed(long posMs, long durMs);
    }

    public static final int VIEW_HIDDEN = 0;
    public static final int VIEW_PORTRAIT = 1;
    public static final int VIEW_FULLSCREEN = 2;
    public static final int VIEW_MINIMIZED = 3;

    private static final String MODE_HW = "hw";
    private static final String MODE_SW = "sw";
    private static final String MODE_HWP = "hw+";

    private final MainActivity activity;
    private final FrameLayout hostContainer;
    private final HostCallbacks callbacks;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Views
    private View rootView;
    private FrameLayout videoStage;
    private PlayerView exoPlayerView;
    private VLCVideoLayout vlcVideoLayout;
    private FrameLayout overlayRoot;
    private LinearLayout miniBar;

    // Engines + AudioFX
    private ExoPlayer exoPlayer;
    private LibVLC libVLC;
    private MediaPlayer vlcPlayer;
    private ParcelFileDescriptor activeVlcPfd;
    private LoudnessEnhancer exoLoudness;
    private Equalizer exoEqualizer;

    // State
    private int viewMode = VIEW_HIDDEN;
    private String sourcePath = "";
    private String videoTitle = "BitAnime Episode";
    private String activeDecoder = MODE_HW;
    private String externalSubPath = "";
    private long requestedStartPos = 0L;
    private long lastKnownPos = 0L;
    private long lastKnownDur = 0L;
    private long lastProgressSyncTs = 0L;
    private boolean firstFrameRendered = false;
    private boolean autoSwitchedToSw = false;
    private boolean controlsVisible = true;
    private boolean locked = false;
    private boolean seeking = false;
    private boolean resumeAfterPause = false;
    private boolean inPipMode = false;

    // MX Pro Features State
    private final float[] speedSteps = new float[]{0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f};
    private float currentSpeed = 1.0f;
    private int fitMode = 0; // 0=Fit, 1=Crop, 2=Stretch, 3=16:9
    private float zoomScale = 1.0f;
    private float panX = 0f;
    private float panY = 0f;
    private boolean showRemainingTime = true;
    private boolean isMuted = false;
    private boolean isLooping = false;
    private boolean isNightMode = false;
    private boolean isAutoNext = true;
    private boolean isBackgroundPlay = false;
    private int audioBoostLevel = 0; // 0=100%, 1=150%, 2=200%
    private int eqPresetIdx = 0;
    private boolean quickToolsExpanded = false; // v88.0 Exact MX Player default: collapsed 5-icon bar + '>'!
    private boolean isFullscreenPortrait = false;
    private long abPointA = -1L;
    private long abPointB = -1L;
    private boolean sleepAtEndOfEp = false;

    // Gesture State
    private boolean isScaling = false;
    private boolean isLongPress2x = false;
    private int gestureMode = 0; // 0=none, 1=brightness, 2=volume, 3=seek, 4=pan, 5=vertical_swipe
    private float gestureStartX = 0f;
    private float gestureStartY = 0f;
    private float gestureStartBrightness = 0.5f;
    private float gestureStartPanX = 0f;
    private float gestureStartPanY = 0f;
    private float gestureStartVolumeNorm = 0.5f;
    private long gestureSeekBasePos = 0L;
    private long gestureSeekTargetPos = 0L;
    private int accumSeekSec = 0;
    private long lastDoubleTapTs = 0L;
    private int lastDoubleTapSide = 0;

    // UI References
    private View nightDimmer;
    private ProgressBar loadingSpinner;
    private TextView gestureHud;
    private TextView seekDeltaHud;
    private TextView resetZoomPill;
    private LinearLayout leftMeterBox;
    private View leftMeterFill;
    private TextView leftMeterLabel;
    private ImageView leftMeterIcon;
    private ImageView rightMeterIcon;
    private LinearLayout rightMeterBox;
    private View rightMeterFill;
    private TextView rightMeterLabel;

    private LinearLayout topContainer;
    private ImageView topLeftIcon;
    private TextView titleView;
    private TextView decoderBadgeBtn;
    private LinearLayout mxCompactToolsRow;
    private TextView compactSpeedBadge;
    private ImageView compactBgPlayIcon;
    private ImageView compactEqIcon;
    private HorizontalScrollView mxQuickToolsScroll;
    private LinearLayout mxQuickToolsRow;
    private ImageView mxToolsCollapseBtn;
    private FrameLayout leftMeterTrack;
    private FrameLayout rightMeterTrack;

    private LinearLayout portraitCenterRow;
    private ImageView portraitPlayBtn;

    private LinearLayout bottomContainer;
    private TextView timeLeftView;
    private TextView timeRightView;
    private SeekBar seekBar;
    private LinearLayout mxBottomActionRow;
    private LinearLayout ytBottomActionRow;
    private ImageView mxPlayPauseBtn;
    private TextView ytZoomLabel;
    private LinearLayout unlockPill;

    // Quick tool icon backgrounds (for active tinting)
    private ImageView toolNightIcon, toolAutoNextIcon, toolLoopIcon, toolMuteIcon,
            toolSleepIcon, toolAbIcon, toolBoostIcon, toolEqIcon, toolBgPlayIcon;
    private TextView toolSpeedBadge;

    // Mini bar views
    private TextView miniTitleView;
    private ImageView miniPosterView;
    private String miniPosterUrl = "";
    private View miniProgressFill;
    private LinearLayout loadingPillBox;
    private TextView loadingPillText;
    private TextView leftRippleOverlay;
    private TextView rightRippleOverlay;
    private TextView hold2xTopPill;
    private TextView scrubPreviewPill;
    private LinearLayout autoNextCard;
    private TextView autoNextCountdownText;
    private int autoNextSecondsLeft = 5;
    private long subDelayUs = 0L;
    private long audioDelayUs = 0L;
    private final Runnable autoNextCountdownTick = new Runnable() {
        @Override
        public void run() {
            if (autoNextCard == null || autoNextCard.getVisibility() != View.VISIBLE) return;
            if (autoNextSecondsLeft <= 1) {
                autoNextCard.setVisibility(View.GONE);
                callbacks.onAutoNextTriggered();
                return;
            }
            autoNextSecondsLeft--;
            if (autoNextCountdownText != null) {
                autoNextCountdownText.setText("Next episode in " + autoNextSecondsLeft + "s");
            }
            handler.postDelayed(this, 1000);
        }
    };
    private TextView miniSubView;
    private ImageView miniPlayBtn;

    private final Runnable hideControlsRunnable = () -> setControlsVisible(false);
    private final Runnable hideHudRunnable = () -> {
        if (gestureHud != null) gestureHud.setVisibility(View.GONE);
        if (seekDeltaHud != null) seekDeltaHud.setVisibility(View.GONE);
        if (leftMeterBox != null) leftMeterBox.setVisibility(View.GONE);
        if (rightMeterBox != null) rightMeterBox.setVisibility(View.GONE);
        if (leftRippleOverlay != null) leftRippleOverlay.setVisibility(View.GONE);
        if (rightRippleOverlay != null) rightRippleOverlay.setVisibility(View.GONE);
        if (scrubPreviewPill != null) scrubPreviewPill.setVisibility(View.GONE);
        accumSeekSec = 0;
    };
    private final Runnable sleepTimerRunnable = () -> {
        pausePlayback();
        showHud("Sleep Timer: Playback Paused");
    };
    private final Runnable blackScreenWatchdog;
    private final Runnable progressTicker = new Runnable() {
        @Override
        public void run() {
            if (viewMode != VIEW_HIDDEN) {
                updateProgressUi();
                if (abPointA >= 0 && abPointB > abPointA + 500) {
                    long cur = getCurrentPositionSafe();
                    if (cur >= abPointB) seekToExact(abPointA);
                }
                long now = System.currentTimeMillis();
                if (now - lastProgressSyncTs >= 2500L && lastKnownDur > 1000L) {
                    lastProgressSyncTs = now;
                    callbacks.onProgressSync(lastKnownPos, lastKnownDur, isPlayingSafe());
                }
            }
            handler.postDelayed(this, 300);
        }
    };

    public BitAnimeHybridPlayer(MainActivity activity, FrameLayout hostContainer, HostCallbacks callbacks) {
        this.activity = activity;
        this.hostContainer = hostContainer;
        this.callbacks = callbacks;
        this.blackScreenWatchdog = () -> {
            if (viewMode == VIEW_HIDDEN || this.activity.isFinishing() || this.activity.isDestroyed()) return;
            if (!firstFrameRendered && !MODE_SW.equals(activeDecoder)) {
                autoSwitchedToSw = true;
                long pos = Math.max(requestedStartPos, getCurrentPositionSafe());
                showHud("Switching to SW Decoder...");
                startEngine(MODE_SW, pos);
            }
        };
        inflateAndBuild();
    }

    private void inflateAndBuild() {
        hostContainer.removeAllViews();
        rootView = LayoutInflater.from(activity).inflate(R.layout.view_bitanime_hybrid_player, hostContainer, false);
        hostContainer.addView(rootView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        videoStage = rootView.findViewById(R.id.hybrid_video_stage);
        exoPlayerView = rootView.findViewById(R.id.hybrid_exo_view);
        vlcVideoLayout = rootView.findViewById(R.id.hybrid_vlc_view);
        overlayRoot = rootView.findViewById(R.id.hybrid_overlay_root);
        miniBar = rootView.findViewById(R.id.hybrid_mini_bar);

        buildHybridOverlayUi();
        buildMiniBarUi();
        installHybridGestures();
    }

    // =========================================================================
    // PUBLIC CONTROL API (CALLED FROM MainActivity & JS BRIDGE)
    // =========================================================================
    public boolean isActive() { return viewMode != VIEW_HIDDEN; }
    public boolean isFullscreen() { return viewMode == VIEW_FULLSCREEN; }
    public boolean isMinimized() { return viewMode == VIEW_MINIMIZED; }
    public boolean isBackgroundPlayEnabled() { return isBackgroundPlay; }
    public int getViewMode() { return viewMode; }

    public void setMiniPosterUrl(String url) {
        final String clean = (url != null) ? url.trim() : "";
        miniPosterUrl = clean;
        if (miniPosterView == null) return;
        if (clean.isEmpty() || clean.startsWith("data:")) {
            activity.runOnUiThread(() -> {
                if (miniPosterView != null) {
                    miniPosterView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                    miniPosterView.setImageResource(R.drawable.ic_splash_bitanime_vector);
                }
            });
            return;
        }
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(clean);
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(5000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                if (conn.getResponseCode() == 200) {
                    try (InputStream is = conn.getInputStream()) {
                        final Bitmap bmp = BitmapFactory.decodeStream(is);
                        if (bmp != null && clean.equals(miniPosterUrl)) {
                            activity.runOnUiThread(() -> {
                                if (miniPosterView != null) {
                                    miniPosterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                    miniPosterView.setImageBitmap(bmp);
                                }
                            });
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    public void playMedia(String pathOrUri, String title, long resumeMs, String preferredDecoder, boolean startFullscreen) {
        if (pathOrUri == null || pathOrUri.trim().isEmpty()) return;
        sourcePath = pathOrUri.trim();
        videoTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "BitAnime Episode";
        requestedStartPos = Math.max(0L, resumeMs);
        lastKnownPos = requestedStartPos;
        lastKnownDur = 0L;
        externalSubPath = "";
        abPointA = -1L;
        abPointB = -1L;
        zoomScale = 1.0f;
        panX = 0f;
        panY = 0f;
        autoSwitchedToSw = false;
        sleepAtEndOfEp = false;
        subDelayUs = 0L;
        audioDelayUs = 0L;
        cancelAutoNextCountdown();

        final boolean keepFs = startFullscreen || (viewMode == VIEW_FULLSCREEN);
        releaseEngines(false);
        if (hold2xTopPill != null) hold2xTopPill.setVisibility(View.GONE);
        if (leftRippleOverlay != null) leftRippleOverlay.setVisibility(View.GONE);
        if (rightRippleOverlay != null) rightRippleOverlay.setVisibility(View.GONE);
        if (scrubPreviewPill != null) scrubPreviewPill.setVisibility(View.GONE);
        if (resetZoomPill != null) resetZoomPill.setVisibility(View.GONE);
        if (seekBar != null) { seekBar.setProgress(0); seekBar.setSecondaryProgress(0); }
        if (timeLeftView != null) timeLeftView.setText(formatTime(requestedStartPos));

        if (titleView != null) titleView.setText(videoTitle);
        if (miniTitleView != null) miniTitleView.setText(videoTitle);

        applyViewMode(keepFs ? VIEW_FULLSCREEN : VIEW_PORTRAIT);

        String mode = pickOptimalInitialDecoder(sourcePath, preferredDecoder);
        startEngine(mode, requestedStartPos);

        handler.removeCallbacks(progressTicker);
        handler.post(progressTicker);
        setControlsVisible(true);
    }

    public void setViewMode(int targetMode) {
        if (viewMode == VIEW_HIDDEN && targetMode != VIEW_HIDDEN) return;
        applyViewMode(targetMode);
    }

    public void toggleFullscreen() {
        if (viewMode == VIEW_FULLSCREEN) applyViewMode(VIEW_PORTRAIT);
        else if (viewMode != VIEW_HIDDEN) applyViewMode(VIEW_FULLSCREEN);
    }

    public void minimizeToMiniBar() {
        if (viewMode != VIEW_HIDDEN) applyViewMode(VIEW_MINIMIZED);
    }

    public void expandFromMiniBar() {
        if (viewMode == VIEW_MINIMIZED) applyViewMode(VIEW_PORTRAIT);
    }

    public void closePlayer() {
        long pos = getCurrentPositionSafe();
        long dur = getDurationSafe();
        handler.removeCallbacksAndMessages(null);
        cancelAutoNextCountdown();
        if (hold2xTopPill != null) hold2xTopPill.setVisibility(View.GONE);
        if (leftRippleOverlay != null) leftRippleOverlay.setVisibility(View.GONE);
        if (rightRippleOverlay != null) rightRippleOverlay.setVisibility(View.GONE);
        if (scrubPreviewPill != null) scrubPreviewPill.setVisibility(View.GONE);
        if (resetZoomPill != null) resetZoomPill.setVisibility(View.GONE);
        if (miniProgressFill != null) miniProgressFill.setVisibility(View.GONE);
        releaseEngines(false);
        viewMode = VIEW_HIDDEN;
        locked = false;
        inPipMode = false;
        hostContainer.setVisibility(View.GONE);
        activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        callbacks.onLayoutStateChanged(VIEW_HIDDEN);
        callbacks.onPlayerClosed(pos, dur);
    }

    public boolean handleBackPressed() {
        if (viewMode == VIEW_FULLSCREEN) {
            if (locked) {
                toggleLock();
                return true;
            }
            applyViewMode(VIEW_PORTRAIT);
            return true;
        }
        if (viewMode == VIEW_PORTRAIT) {
            minimizeToMiniBar();
            return true;
        }
        return false;
    }

    public void onActivityPause() {
        if (viewMode == VIEW_HIDDEN) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInPictureInPictureMode()) {
            return;
        }
        if (isBackgroundPlay) {
            return; // Keep audio playing in background!
        }
        if (isPlayingSafe()) {
            resumeAfterPause = true;
            pausePlayback();
        }
    }

    public void onActivityResume() {
        if (viewMode == VIEW_HIDDEN) return;
        if (resumeAfterPause) {
            resumeAfterPause = false;
            resumePlayback();
        }
    }

    public void onConfigurationChanged(Configuration newConfig) {
        if (viewMode == VIEW_PORTRAIT) {
            applyPortraitDimensions();
        }
        applyFitMode();
        applyZoomTransform();
    }

    public void onPipModeChanged(boolean isPip) {
        inPipMode = isPip;
        if (viewMode == VIEW_HIDDEN) return;
        if (isPip) {
            // Fill entire PiP window cleanly with zero controls!
            ViewGroup.LayoutParams hlp = hostContainer.getLayoutParams();
            hlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            hlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            hostContainer.setLayoutParams(hlp);
            FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            );
            videoStage.setLayoutParams(vlp);
            miniBar.setVisibility(View.GONE);
            overlayRoot.setVisibility(View.GONE);
            callbacks.onLayoutStateChanged(VIEW_FULLSCREEN);
        } else {
            overlayRoot.setVisibility(View.VISIBLE);
            applyViewMode(viewMode == VIEW_FULLSCREEN ? VIEW_FULLSCREEN : VIEW_PORTRAIT);
        }
    }

    public boolean enterPipMode() {
        if (viewMode == VIEW_HIDDEN) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(16, 9))
                    .build();
                return activity.enterPictureInPictureMode(params);
            } catch (Exception e) {
                Toast.makeText(activity, "PiP not supported on this device", Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(activity, "PiP requires Android 8.0+", Toast.LENGTH_SHORT).show();
        }
        return false;
    }

    public void applyExternalSubtitleFile(String localFilePath) {
        if (localFilePath == null || localFilePath.isEmpty()) return;
        externalSubPath = localFilePath;
        if (vlcPlayer != null) {
            try {
                vlcPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(new File(localFilePath)), true);
                showHud("Subtitle Loaded");
                return;
            } catch (Exception ignored) {}
        }
        if (exoPlayer != null) {
            long curPos = getCurrentPositionSafe();
            startExoPlayerEngine(curPos);
            showHud("Subtitle Loaded");
        }
    }

    public void togglePlayPauseExternal() { togglePlayPause(); }
    public void cycleSpeedExternal() {
        int nextIdx = 3;
        for (int i = 0; i < speedSteps.length; i++) {
            if (Math.abs(speedSteps[i] - currentSpeed) < 0.05f) {
                nextIdx = (i + 1) % speedSteps.length;
                break;
            }
        }
        setPlaybackSpeed(speedSteps[nextIdx]);
    }
    public void openAudioPickerExternal() { showAudioTrackPicker(); }
    public void openSubtitlePickerExternal() { showSubtitleTrackPicker(); }
    public void switchDecoderExternal(String mode) {
        if (viewMode == VIEW_HIDDEN) return;
        long pos = getCurrentPositionSafe();
        String target = MODE_SW.equalsIgnoreCase(mode) ? MODE_SW : (MODE_HWP.equalsIgnoreCase(mode) ? MODE_HWP : MODE_HW);
        startEngine(target, pos);
    }

    public void destroy() {
        handler.removeCallbacksAndMessages(null);
        releaseEngines();
    }

    // =========================================================================
    // LAYOUT STATE SWITCHING (0ms SEAMLESS YOUTUBE <-> MX PRO <-> MINI-BAR)
    // =========================================================================
    private void applyViewMode(int target) {
        viewMode = target;
        hostContainer.setTranslationX(0f);
        hostContainer.setAlpha(1f);
        hostContainer.setVisibility(target == VIEW_HIDDEN ? View.GONE : View.VISIBLE);

        if (target == VIEW_PORTRAIT || target == VIEW_FULLSCREEN) {
            if (rootView != null) {
                rootView.setBackgroundColor(Color.BLACK);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    rootView.setClipToOutline(false);
                    rootView.setElevation(0f);
                }
            }
            if (videoStage != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                videoStage.setClipToOutline(false);
                videoStage.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            }
        }
        if (target == VIEW_PORTRAIT) {
            locked = false;
            unlockPill.setVisibility(View.GONE);
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            miniBar.setVisibility(View.GONE);
            overlayRoot.setVisibility(View.VISIBLE);
            applyPortraitDimensions();

            // Portrait = Clean YouTube UI
            topLeftIcon.setImageResource(R.drawable.ic_mx_down);
            isFullscreenPortrait = false;
            syncMxQuickToolsMode();
            mxBottomActionRow.setVisibility(View.GONE);
            ytBottomActionRow.setVisibility(View.VISIBLE);
            portraitCenterRow.setVisibility(View.VISIBLE);
            topContainer.setPadding(dp(8), dp(6), dp(8), dp(10));
            bottomContainer.setPadding(dp(10), dp(6), dp(10), dp(6));

            callbacks.onLayoutStateChanged(VIEW_PORTRAIT);
            setControlsVisible(true);

        } else if (target == VIEW_FULLSCREEN) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            miniBar.setVisibility(View.GONE);
            overlayRoot.setVisibility(View.VISIBLE);

            ViewGroup.LayoutParams hlp = hostContainer.getLayoutParams();
            hlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            hlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            hostContainer.setLayoutParams(hlp);

            videoStage.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ));

            // Fullscreen = 100% Exact MX Player UI (Collapsed 5-icon bar by default + expandable full bar!)
            topLeftIcon.setImageResource(R.drawable.ic_mx_back);
            portraitCenterRow.setVisibility(View.VISIBLE);
            ytBottomActionRow.setVisibility(View.GONE);
            mxBottomActionRow.setVisibility(View.VISIBLE);
            int sidePad = isFullscreenPortrait ? dp(14) : dp(28);
            topContainer.setPadding(sidePad, dp(12), sidePad, dp(10));
            bottomContainer.setPadding(sidePad, dp(10), sidePad, dp(14));
            syncMxQuickToolsMode();

            callbacks.onLayoutStateChanged(VIEW_FULLSCREEN);
            setControlsVisible(true);

        } else if (target == VIEW_MINIMIZED) {
            locked = false;
            zoomScale = 1.0f;
            panX = 0f;
            panY = 0f;
            applyZoomTransform();
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);

            // v85.0: Crisp Studio-Grade Floating Bottom Pill (Opaque dark glass -> ZERO text bleed!)
            if (rootView != null) {
                rootView.setBackground(roundBg(Color.parseColor("#FA12141B"), Color.parseColor("#42FFFFFF"), 31));
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    rootView.setClipToOutline(true);
                    rootView.setElevation(dp(18));
                }
            }

            // Keep playback engine alive cleanly in 1dp background surface while showing crisp Poster/Logo inside pill!
            FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(1, 1, Gravity.START | Gravity.TOP);
            videoStage.setLayoutParams(vlp);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                videoStage.setClipToOutline(false);
            }

            overlayRoot.setVisibility(View.GONE);
            miniBar.setVisibility(View.VISIBLE);
            miniBar.setBackgroundColor(Color.TRANSPARENT);
            FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            );
            mlp.leftMargin = 0;
            miniBar.setLayoutParams(mlp);

            callbacks.onLayoutStateChanged(VIEW_MINIMIZED);
        }
        applyFitMode();
        applyZoomTransform();
    }

    private void applyPortraitDimensions() {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int screenW = Math.min(dm.widthPixels, dm.heightPixels);
        int h169 = Math.round(screenW * 9f / 16f);
        ViewGroup.LayoutParams hlp = hostContainer.getLayoutParams();
        hlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        hlp.height = Math.max(dp(200), h169);
        hostContainer.setLayoutParams(hlp);

        videoStage.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
    }

    // =========================================================================
    // UI BUILDER (100% CRISP VECTOR DRAWABLES — ZERO CARTOON EMOJIS!)
    // =========================================================================
    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.getResources().getDisplayMetrics()));
    }

    private GradientDrawable roundBg(int fill, int stroke, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(radiusDp));
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }

    private void attachPremiumTouch(final View target, final View.OnClickListener listener) {
        target.setHapticFeedbackEnabled(true);
        target.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(0.86f).scaleY(0.86f).alpha(0.82f).setDuration(70).start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(190).setInterpolator(new OvershootInterpolator(1.5f)).start();
            }
            return false;
        });
        target.setOnClickListener(v -> {
            try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) {}
            scheduleAutoHide();
            if (listener != null) listener.onClick(v);
        });
    }

    private ImageView makeVectorBtn(int iconRes, int sizeDp, int padDp, int bgColor, View.OnClickListener listener) {
        ImageView iv = new ImageView(activity);
        iv.setImageResource(iconRes);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp));
        iv.setColorFilter(Color.WHITE);
        if (bgColor != 0) iv.setBackground(roundBg(bgColor, Color.parseColor("#32ffffff"), sizeDp / 2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        iv.setLayoutParams(lp);
        attachPremiumTouch(iv, listener);
        return iv;
    }

    // v89.0 EXACT MX Player borderless solid dark charcoal circle button (image_cfe45f.png: ZERO white stroke!)
    private ImageView makeMxCircleBtn(int iconRes, int sizeDp, int padDp, View.OnClickListener listener) {
        ImageView iv = new ImageView(activity);
        iv.setImageResource(iconRes);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp));
        iv.setColorFilter(Color.WHITE);
        iv.setBackground(roundBg(Color.parseColor("#C42B2D31"), 0, sizeDp / 2));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        attachPremiumTouch(iv, listener);
        return iv;
    }

    private LinearLayout makeMxToolCircle(int iconRes, String label, View.OnClickListener listener, ImageView[] outIcon) {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setMinimumWidth(dp(56));
        col.setPadding(dp(6), dp(2), dp(6), dp(2));

        ImageView circle = new ImageView(activity);
        circle.setImageResource(iconRes);
        circle.setScaleType(ImageView.ScaleType.FIT_CENTER);
        circle.setPadding(dp(10), dp(10), dp(10), dp(10));
        circle.setColorFilter(Color.WHITE);
        circle.setBackground(roundBg(Color.parseColor("#C42B2D31"), 0, 21));
        col.addView(circle, new LinearLayout.LayoutParams(dp(42), dp(42)));

        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#e2e8f0"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        tlp.topMargin = dp(5);
        col.addView(tv, tlp);

        if (outIcon != null && outIcon.length > 0) outIcon[0] = circle;
        attachPremiumTouch(col, listener);
        return col;
    }

    private void syncMxQuickToolsMode() {
        if (mxCompactToolsRow == null || mxQuickToolsScroll == null || mxToolsCollapseBtn == null) return;
        if (viewMode != VIEW_FULLSCREEN) {
            mxCompactToolsRow.setVisibility(View.GONE);
            mxToolsCollapseBtn.setVisibility(View.GONE);
            mxQuickToolsScroll.setVisibility(View.GONE);
            return;
        }
        if (quickToolsExpanded) {
            mxCompactToolsRow.setVisibility(View.GONE);
            mxToolsCollapseBtn.setVisibility(View.VISIBLE);
            mxQuickToolsScroll.setVisibility(View.VISIBLE);
            mxQuickToolsScroll.setAlpha(0f);
            mxQuickToolsScroll.animate().alpha(1f).setDuration(150).start();
        } else {
            mxToolsCollapseBtn.setVisibility(View.GONE);
            mxQuickToolsScroll.setVisibility(View.GONE);
            mxCompactToolsRow.setVisibility(View.VISIBLE);
            mxCompactToolsRow.setAlpha(0f);
            mxCompactToolsRow.animate().alpha(1f).setDuration(150).start();
        }
    }

    private void tintToolIcon(ImageView iv, boolean active) {
        if (iv == null) return;
        iv.setBackground(roundBg(
            active ? Color.parseColor("#D929B6F6") : Color.parseColor("#C42B2D31"),
            0,
            21
        ));
    }

    private void buildHybridOverlayUi() {
        overlayRoot.removeAllViews();

        // 1. Night Mode soft eye-protection overlay
        nightDimmer = new View(activity);
        nightDimmer.setBackgroundColor(Color.parseColor("#6E040308"));
        nightDimmer.setVisibility(View.GONE);
        nightDimmer.setClickable(false);
        overlayRoot.addView(nightDimmer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // 2. Sleek Glass Buffering Pill (YouTube × Studio Smooth Loader)
        loadingPillBox = new LinearLayout(activity);
        loadingPillBox.setOrientation(LinearLayout.HORIZONTAL);
        loadingPillBox.setGravity(Gravity.CENTER_VERTICAL);
        loadingPillBox.setPadding(dp(14), dp(9), dp(16), dp(9));
        loadingPillBox.setBackground(roundBg(Color.parseColor("#D60b0d14"), Color.parseColor("#35ffffff"), 22));
        loadingPillBox.setVisibility(View.GONE);

        loadingSpinner = new ProgressBar(activity);
        loadingSpinner.setIndeterminateTintList(ColorStateList.valueOf(Color.parseColor("#38BDF8")));
        loadingPillBox.addView(loadingSpinner, new LinearLayout.LayoutParams(dp(22), dp(22)));

        loadingPillText = new TextView(activity);
        loadingPillText.setText("  Loading...");
        loadingPillText.setTextColor(Color.WHITE);
        loadingPillText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        loadingPillText.setTypeface(Typeface.DEFAULT_BOLD);
        loadingPillBox.addView(loadingPillText);

        overlayRoot.addView(loadingPillBox, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ));

        // 2B. YouTube Curved Double-Tap Seek Ripple Overlays (Left -10s / Right +10s)
        leftRippleOverlay = new TextView(activity);
        leftRippleOverlay.setText("« -10s");
        leftRippleOverlay.setTextColor(Color.WHITE);
        leftRippleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        leftRippleOverlay.setTypeface(Typeface.DEFAULT_BOLD);
        leftRippleOverlay.setGravity(Gravity.CENTER);
        leftRippleOverlay.setPadding(dp(18), dp(14), dp(22), dp(14));
        leftRippleOverlay.setBackground(roundBg(Color.parseColor("#66000000"), Color.parseColor("#33ffffff"), 32));
        leftRippleOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams lrLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.START
        );
        lrLp.leftMargin = dp(24);
        overlayRoot.addView(leftRippleOverlay, lrLp);

        rightRippleOverlay = new TextView(activity);
        rightRippleOverlay.setText("+10s »");
        rightRippleOverlay.setTextColor(Color.WHITE);
        rightRippleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        rightRippleOverlay.setTypeface(Typeface.DEFAULT_BOLD);
        rightRippleOverlay.setGravity(Gravity.CENTER);
        rightRippleOverlay.setPadding(dp(22), dp(14), dp(18), dp(14));
        rightRippleOverlay.setBackground(roundBg(Color.parseColor("#66000000"), Color.parseColor("#33ffffff"), 32));
        rightRippleOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams rrLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.END
        );
        rrLp.rightMargin = dp(24);
        overlayRoot.addView(rightRippleOverlay, rrLp);

        // 2C. YouTube Top-Center Hold-to-2x Speed Pill
        hold2xTopPill = new TextView(activity);
        hold2xTopPill.setText("2x  ▶▶");
        hold2xTopPill.setTextColor(Color.WHITE);
        hold2xTopPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hold2xTopPill.setTypeface(Typeface.DEFAULT_BOLD);
        hold2xTopPill.setPadding(dp(14), dp(6), dp(14), dp(6));
        hold2xTopPill.setBackground(roundBg(Color.parseColor("#D80a0c12"), Color.parseColor("#45ffffff"), 18));
        hold2xTopPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams h2Lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL
        );
        h2Lp.topMargin = dp(18);
        overlayRoot.addView(hold2xTopPill, h2Lp);

        // 2D. YouTube Scrubbing Time Preview Pill (above seekbar)
        scrubPreviewPill = new TextView(activity);
        scrubPreviewPill.setText("0:00 / 0:00");
        scrubPreviewPill.setTextColor(Color.WHITE);
        scrubPreviewPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        scrubPreviewPill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        scrubPreviewPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        scrubPreviewPill.setBackground(roundBg(Color.parseColor("#DE0b0d14"), Color.parseColor("#40ffffff"), 14));
        scrubPreviewPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams spLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        spLp.bottomMargin = dp(76);
        overlayRoot.addView(scrubPreviewPill, spLp);

        // v76.0: Clean YouTube Screen — Decluttered overlay

        // 2F. YouTube Auto-Next Episode 5s Countdown Card
        autoNextCard = new LinearLayout(activity);
        autoNextCard.setOrientation(LinearLayout.VERTICAL);
        autoNextCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        autoNextCard.setBackground(roundBg(Color.parseColor("#EB0c0f18"), Color.parseColor("#45ffffff"), 16));
        autoNextCard.setVisibility(View.GONE);

        autoNextCountdownText = new TextView(activity);
        autoNextCountdownText.setText("Next episode in 5s");
        autoNextCountdownText.setTextColor(Color.WHITE);
        autoNextCountdownText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        autoNextCountdownText.setTypeface(Typeface.DEFAULT_BOLD);
        autoNextCard.addView(autoNextCountdownText);

        LinearLayout anBtnRow = new LinearLayout(activity);
        anBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams anRowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        anRowLp.topMargin = dp(8);

        TextView playNowBtn = new TextView(activity);
        playNowBtn.setText("Play Now");
        playNowBtn.setTextColor(Color.WHITE);
        playNowBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        playNowBtn.setTypeface(Typeface.DEFAULT_BOLD);
        playNowBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        playNowBtn.setBackground(roundBg(Color.parseColor("#e11d48"), 0, 14));
        playNowBtn.setOnClickListener(v -> {
            cancelAutoNextCountdown();
            callbacks.onAutoNextTriggered();
        });
        anBtnRow.addView(playNowBtn);

        TextView cancelNextBtn = new TextView(activity);
        cancelNextBtn.setText("Cancel");
        cancelNextBtn.setTextColor(Color.parseColor("#cbd5e1"));
        cancelNextBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        cancelNextBtn.setTypeface(Typeface.DEFAULT_BOLD);
        cancelNextBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        cancelNextBtn.setBackground(roundBg(Color.parseColor("#33ffffff"), 0, 14));
        LinearLayout.LayoutParams cnLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cnLp.leftMargin = dp(8);
        cancelNextBtn.setOnClickListener(v -> cancelAutoNextCountdown());
        anBtnRow.addView(cancelNextBtn, cnLp);

        autoNextCard.addView(anBtnRow, anRowLp);
        FrameLayout.LayoutParams anCardLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END
        );
        anCardLp.rightMargin = dp(16);
        anCardLp.bottomMargin = dp(68);
        overlayRoot.addView(autoNextCard, anCardLp);

        // 3. Center Gesture Pill HUD (Zoom / Speed / Decoder / A-B)
        gestureHud = new TextView(activity);
        gestureHud.setTextColor(Color.WHITE);
        gestureHud.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        gestureHud.setTypeface(Typeface.DEFAULT_BOLD);
        gestureHud.setPadding(dp(14), dp(7), dp(14), dp(7));
        gestureHud.setBackground(roundBg(Color.parseColor("#CC0a0c12"), Color.parseColor("#44ffffff"), 20));
        gestureHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        );
        hudLp.bottomMargin = dp(52);
        overlayRoot.addView(gestureHud, hudLp);

        // 4. Precision Seek HUD (EXACT MX Player 00:31: Giant bold centered white time + delta)
        seekDeltaHud = new TextView(activity);
        seekDeltaHud.setTextColor(Color.WHITE);
        seekDeltaHud.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f);
        seekDeltaHud.setTypeface(Typeface.DEFAULT_BOLD);
        seekDeltaHud.setGravity(Gravity.CENTER);
        seekDeltaHud.setShadowLayer(10f, 0f, 3f, Color.BLACK);
        seekDeltaHud.setPadding(dp(12), dp(6), dp(12), dp(6));
        seekDeltaHud.setBackgroundColor(Color.TRANSPARENT);
        seekDeltaHud.setVisibility(View.GONE);
        overlayRoot.addView(seekDeltaHud, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ));

        // 5. Floating "Reset 100%" Zoom Pill (Visible only when zoomed != 100%)
        resetZoomPill = new TextView(activity);
        resetZoomPill.setText("100%");
        resetZoomPill.setTextColor(Color.WHITE);
        resetZoomPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        resetZoomPill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        resetZoomPill.setPadding(dp(12), dp(5), dp(12), dp(5));
        resetZoomPill.setBackground(roundBg(Color.parseColor("#CCe11d48"), Color.parseColor("#66ffffff"), 16));
        resetZoomPill.setVisibility(View.GONE);
        resetZoomPill.setOnClickListener(v -> {
            zoomScale = 1.0f;
            panX = 0f;
            panY = 0f;
            applyZoomTransform();
            showHud("Zoom 100%");
        });
        FrameLayout.LayoutParams rzLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        rzLp.bottomMargin = dp(64);
        overlayRoot.addView(resetZoomPill, rzLp);

        // 6. v87.0 EXACT MX PLAYER VERTICAL METERS (00:37 & 00:40): Left=Volume, Right=Brightness
        leftMeterBox = buildVerticalMeter(R.drawable.ic_mx_volume, true);
        FrameLayout.LayoutParams lLp = new FrameLayout.LayoutParams(dp(46), dp(168), Gravity.CENTER_VERTICAL | Gravity.START);
        lLp.leftMargin = dp(28);
        overlayRoot.addView(leftMeterBox, lLp);

        rightMeterBox = buildVerticalMeter(R.drawable.ic_mx_sun, false);
        FrameLayout.LayoutParams rLp = new FrameLayout.LayoutParams(dp(46), dp(168), Gravity.CENTER_VERTICAL | Gravity.END);
        rLp.rightMargin = dp(28);
        overlayRoot.addView(rightMeterBox, rLp);

        // ==================== TOP CONTAINER ====================
        topContainer = new LinearLayout(activity);
        topContainer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable topGrad = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.parseColor("#DD000000"), Color.parseColor("#55000000"), Color.TRANSPARENT}
        );
        topContainer.setBackground(topGrad);

        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        // Authentic borderless MX Player Back arrow (00:00 & 00:04)
        topLeftIcon = makeVectorBtn(R.drawable.ic_mx_down, 38, 7, 0, v -> {
            if (viewMode == VIEW_FULLSCREEN) applyViewMode(VIEW_PORTRAIT);
            else minimizeToMiniBar();
        });
        topRow.addView(topLeftIcon);

        titleView = new TextView(activity);
        titleView.setText(videoTitle);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setShadowLayer(5f, 0f, 1.5f, Color.BLACK);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = dp(8);
        titleLp.rightMargin = dp(6);
        topRow.addView(titleView, titleLp);

        LinearLayout.LayoutParams iconGap = new LinearLayout.LayoutParams(dp(36), dp(36));
        iconGap.leftMargin = dp(4);

        ImageView audioBtn = makeVectorBtn(R.drawable.ic_mx_audio, 36, 7, 0, v -> showAudioTrackPicker());
        topRow.addView(audioBtn, iconGap);

        ImageView subsBtn = makeVectorBtn(R.drawable.ic_mx_subtitles, 36, 7, 0, v -> showSubtitleTrackPicker());
        topRow.addView(subsBtn, iconGap);

        // Authentic MX Player clean bold white "HW" text (NO ugly rounded border box — exact 00:00 & 00:04!)
        decoderBadgeBtn = new TextView(activity);
        decoderBadgeBtn.setText("HW");
        decoderBadgeBtn.setTextColor(Color.WHITE);
        decoderBadgeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        decoderBadgeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        decoderBadgeBtn.setShadowLayer(5f, 0f, 1.5f, Color.BLACK);
        decoderBadgeBtn.setIncludeFontPadding(false);
        decoderBadgeBtn.setSingleLine(true);
        decoderBadgeBtn.setMinWidth(dp(34));
        decoderBadgeBtn.setGravity(Gravity.CENTER);
        decoderBadgeBtn.setPadding(dp(7), dp(6), dp(7), dp(6));
        decoderBadgeBtn.setBackgroundColor(Color.TRANSPARENT);
        attachPremiumTouch(decoderBadgeBtn, v -> { scheduleAutoHide(); cycleDecoderMode(); });
        LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        decLp.leftMargin = dp(5);
        topRow.addView(decoderBadgeBtn, decLp);

        ImageView moreBtn = makeVectorBtn(R.drawable.ic_mx_more, 34, 7, 0, v -> showMoreMenu());
        topRow.addView(moreBtn, iconGap);

        topContainer.addView(topRow);

        // MX Player Pro Collapsible Quick-Tools Row (Fullscreen Mode — Exact image_e657bf.jpg!)
        LinearLayout toolsWrapper = new LinearLayout(activity);
        toolsWrapper.setOrientation(LinearLayout.HORIZONTAL);
        toolsWrapper.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams twLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        twLp.topMargin = dp(6);

        mxQuickToolsScroll = new HorizontalScrollView(activity);
        mxQuickToolsScroll.setHorizontalScrollBarEnabled(false);
        mxQuickToolsScroll.setHorizontalFadingEdgeEnabled(true);
        mxQuickToolsScroll.setFadingEdgeLength(dp(20));
        mxQuickToolsRow = new LinearLayout(activity);
        mxQuickToolsRow.setOrientation(LinearLayout.HORIZONTAL);
        mxQuickToolsRow.setGravity(Gravity.CENTER_VERTICAL);
        mxQuickToolsRow.setPadding(dp(2), dp(2), dp(28), dp(2));

        ImageView[] holder = new ImageView[1];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_night, "Night", v -> toggleNightMode(), holder));
        toolNightIcon = holder[0];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_autonext, "Auto-Next", v -> toggleAutoNext(), holder));
        toolAutoNextIcon = holder[0];
        tintToolIcon(toolAutoNextIcon, isAutoNext);

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_loop, "Loop", v -> toggleLoop(), holder));
        toolLoopIcon = holder[0];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_mute, "Mute", v -> toggleMute(), holder));
        toolMuteIcon = holder[0];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_sleep, "Sleep", v -> showSleepTimerDialog(), holder));
        toolSleepIcon = holder[0];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_ab, "A-B", v -> cycleAbRepeat(), holder));
        toolAbIcon = holder[0];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_boost, "Boost", v -> cycleAudioBoost(), holder));
        toolBoostIcon = holder[0];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_eq, "EQ", v -> showEqualizerDialog(), holder));
        toolEqIcon = holder[0];

        // Speed circle with crisp "1X" text badge (exact MX Player look!)
        LinearLayout speedCol = new LinearLayout(activity);
        speedCol.setOrientation(LinearLayout.VERTICAL);
        speedCol.setGravity(Gravity.CENTER_HORIZONTAL);
        speedCol.setMinimumWidth(dp(62));
        speedCol.setPadding(dp(8), dp(3), dp(8), dp(3));
        toolSpeedBadge = new TextView(activity);
        toolSpeedBadge.setText("1X");
        toolSpeedBadge.setTextColor(Color.WHITE);
        toolSpeedBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        toolSpeedBadge.setTypeface(Typeface.DEFAULT_BOLD);
        toolSpeedBadge.setGravity(Gravity.CENTER);
        toolSpeedBadge.setBackground(roundBg(Color.parseColor("#C42B2D31"), 0, 21));
        speedCol.addView(toolSpeedBadge, new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView speedLbl = new TextView(activity);
        speedLbl.setText("Speed");
        speedLbl.setTextColor(Color.parseColor("#e2e8f0"));
        speedLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        speedLbl.setSingleLine(true);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        slLp.topMargin = dp(5);
        speedCol.addView(speedLbl, slLp);
        attachPremiumTouch(speedCol, v -> { scheduleAutoHide(); showSpeedDialog(); });
        mxQuickToolsRow.addView(speedCol);

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_screenshot, "Screenshot", v -> captureScreenshotToGallery(), holder));

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_bgplay, "Background", v -> toggleBackgroundPlay(), holder));
        toolBgPlayIcon = holder[0];

        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_autonext, "Episodes", v -> callbacks.onOpenEpisodePickerRequested(), holder));
        mxQuickToolsRow.addView(makeMxToolCircle(R.drawable.ic_mx_rotate, "Rotation", v -> toggleOrientationInFullscreen(), holder));

        mxQuickToolsScroll.addView(mxQuickToolsRow);

        // === STATE 1: EXACT MX PLAYER DEFAULT COLLAPSED 5-ICON BAR (image_cfe45f.png: Borderless #C42B2D31 42dp + 32dp '>') ===
        mxCompactToolsRow = new LinearLayout(activity);
        mxCompactToolsRow.setOrientation(LinearLayout.HORIZONTAL);
        mxCompactToolsRow.setGravity(Gravity.CENTER_VERTICAL);
        mxCompactToolsRow.setPadding(dp(2), dp(2), dp(2), dp(2));

        LinearLayout.LayoutParams cGap = new LinearLayout.LayoutParams(dp(42), dp(42));
        cGap.leftMargin = dp(11);

        compactEqIcon = makeMxCircleBtn(R.drawable.ic_mx_eq, 42, 10, v -> showEqualizerDialog());
        mxCompactToolsRow.addView(compactEqIcon, new LinearLayout.LayoutParams(dp(42), dp(42)));

        compactSpeedBadge = new TextView(activity);
        compactSpeedBadge.setText("1X");
        compactSpeedBadge.setTextColor(Color.WHITE);
        compactSpeedBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        compactSpeedBadge.setTypeface(Typeface.DEFAULT_BOLD);
        compactSpeedBadge.setGravity(Gravity.CENTER);
        compactSpeedBadge.setBackground(roundBg(Color.parseColor("#C42B2D31"), 0, 21));
        attachPremiumTouch(compactSpeedBadge, v -> { scheduleAutoHide(); showSpeedDialog(); });
        mxCompactToolsRow.addView(compactSpeedBadge, cGap);

        ImageView compactShotBtn = makeMxCircleBtn(R.drawable.ic_mx_screenshot, 42, 10, v -> captureScreenshotToGallery());
        mxCompactToolsRow.addView(compactShotBtn, cGap);

        compactBgPlayIcon = makeMxCircleBtn(R.drawable.ic_mx_bgplay, 42, 10, v -> toggleBackgroundPlay());
        mxCompactToolsRow.addView(compactBgPlayIcon, cGap);

        ImageView compactRotBtn = makeMxCircleBtn(R.drawable.ic_mx_rotate, 42, 9, v -> toggleOrientationInFullscreen());
        mxCompactToolsRow.addView(compactRotBtn, cGap);

        ImageView compactExpandBtn = makeMxCircleBtn(R.drawable.ic_mx_chevron_right, 32, 6, v -> {
            scheduleAutoHide();
            quickToolsExpanded = true;
            syncMxQuickToolsMode();
        });
        LinearLayout.LayoutParams expLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        expLp.leftMargin = dp(11);
        mxCompactToolsRow.addView(compactExpandBtn, expLp);

        // === STATE 2: EXPANDED COLLAPSE CHEVRON '<' (32dp borderless) + FULL LABELED SCROLLABLE BAR ===
        mxToolsCollapseBtn = makeMxCircleBtn(R.drawable.ic_mx_chevron_right, 32, 6, v -> {
            scheduleAutoHide();
            quickToolsExpanded = false;
            syncMxQuickToolsMode();
        });
        mxToolsCollapseBtn.setRotation(180f);
        LinearLayout.LayoutParams tBtnLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        tBtnLp.gravity = Gravity.TOP;
        tBtnLp.topMargin = dp(7);
        tBtnLp.rightMargin = dp(10);

        toolsWrapper.addView(mxCompactToolsRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        toolsWrapper.addView(mxToolsCollapseBtn, tBtnLp);
        toolsWrapper.addView(mxQuickToolsScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topContainer.addView(toolsWrapper, twLp);
        syncMxQuickToolsMode();

        overlayRoot.addView(topContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ));

        // ==================== YOUTUBE PORTRAIT CENTER ROW ====================
        portraitCenterRow = new LinearLayout(activity);
        portraitCenterRow.setOrientation(LinearLayout.HORIZONTAL);
        portraitCenterRow.setGravity(Gravity.CENTER);

        ImageView ytPrevBtn = makeVectorBtn(R.drawable.ic_mx_prev, 46, 11, Color.parseColor("#990e1018"), v -> callbacks.onEpisodeNavRequested("prev"));
        portraitCenterRow.addView(ytPrevBtn);

        portraitPlayBtn = makeVectorBtn(R.drawable.ic_mx_pause, 58, 13, Color.parseColor("#D810121b"), v -> togglePlayPause());
        portraitPlayBtn.setBackground(roundBg(Color.parseColor("#D810121b"), Color.parseColor("#66f43f5e"), 29));
        LinearLayout.LayoutParams pPlayLp = new LinearLayout.LayoutParams(dp(58), dp(58));
        pPlayLp.leftMargin = dp(28);
        pPlayLp.rightMargin = dp(28);
        portraitCenterRow.addView(portraitPlayBtn, pPlayLp);

        ImageView ytNextBtn = makeVectorBtn(R.drawable.ic_mx_next, 46, 11, Color.parseColor("#990e1018"), v -> callbacks.onEpisodeNavRequested("next"));
        portraitCenterRow.addView(ytNextBtn);

        overlayRoot.addView(portraitCenterRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ));

        // ==================== BOTTOM BAR (SHARED SCRUBBER + MODE-SPECIFIC CONTROLS) ====================
        bottomContainer = new LinearLayout(activity);
        bottomContainer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable botGrad = new GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            new int[]{Color.parseColor("#E0000000"), Color.parseColor("#55000000"), Color.TRANSPARENT}
        );
        bottomContainer.setBackground(botGrad);

        // Seek Row
        LinearLayout seekRow = new LinearLayout(activity);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);

        timeLeftView = new TextView(activity);
        timeLeftView.setText("0:00");
        timeLeftView.setTextColor(Color.WHITE);
        timeLeftView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        timeLeftView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        seekRow.addView(timeLeftView);

        seekBar = new SeekBar(activity);
        seekBar.setMax(1000);
        seekBar.setProgressTintList(ColorStateList.valueOf(Color.parseColor("#29B6F6")));
        seekBar.setSecondaryProgressTintList(ColorStateList.valueOf(Color.parseColor("#66FFFFFF")));
        seekBar.setThumbTintList(ColorStateList.valueOf(Color.parseColor("#38BDF8")));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#55ffffff")));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sbLp.leftMargin = dp(6);
        sbLp.rightMargin = dp(6);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && lastKnownDur > 0) {
                    long target = (long) ((progress / 1000.0) * lastKnownDur);
                    timeLeftView.setText(formatTime(target));
                    updateRightTimeLabel(target, lastKnownDur);
                    if (scrubPreviewPill != null) {
                        scrubPreviewPill.setText(formatTime(target) + " / " + formatTime(lastKnownDur));
                        scrubPreviewPill.setVisibility(View.VISIBLE);
                    }
                }
            }
            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                seeking = true;
                handler.removeCallbacks(hideControlsRunnable);
                if (scrubPreviewPill != null && lastKnownDur > 0) {
                    scrubPreviewPill.setText(formatTime(lastKnownPos) + " / " + formatTime(lastKnownDur));
                    scrubPreviewPill.setVisibility(View.VISIBLE);
                }
            }
            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                if (scrubPreviewPill != null) scrubPreviewPill.setVisibility(View.GONE);
                if (lastKnownDur > 0) {
                    long target = (long) ((bar.getProgress() / 1000.0) * lastKnownDur);
                    seekToExact(target);
                }
                scheduleAutoHide();
            }
        });
        seekRow.addView(seekBar, sbLp);

        timeRightView = new TextView(activity);
        timeRightView.setText("0:00");
        timeRightView.setTextColor(Color.parseColor("#cbd5e1"));
        timeRightView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        timeRightView.setTypeface(Typeface.MONOSPACE);
        timeRightView.setOnClickListener(v -> {
            showRemainingTime = !showRemainingTime;
            updateRightTimeLabel(lastKnownPos, lastKnownDur);
            scheduleAutoHide();
        });
        seekRow.addView(timeRightView);
        bottomContainer.addView(seekRow);

        // --- Row A: YouTube Portrait Bottom Row ([Zoom/Fit]   [Spacer]   [PiP] [Fullscreen]) ---
        ytBottomActionRow = new LinearLayout(activity);
        ytBottomActionRow.setOrientation(LinearLayout.HORIZONTAL);
        ytBottomActionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ytRowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        ytRowLp.topMargin = dp(2);

        ytZoomLabel = new TextView(activity);
        ytZoomLabel.setText("Fit");
        ytZoomLabel.setTextColor(Color.parseColor("#e2e8f0"));
        ytZoomLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        ytZoomLabel.setTypeface(Typeface.DEFAULT_BOLD);
        ytZoomLabel.setPadding(dp(9), dp(4), dp(9), dp(4));
        ytZoomLabel.setBackground(roundBg(Color.parseColor("#55000000"), Color.parseColor("#2Affffff"), 12));
        attachPremiumTouch(ytZoomLabel, v -> { scheduleAutoHide(); cycleFitMode(); });
        ytBottomActionRow.addView(ytZoomLabel);

        ytBottomActionRow.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        ImageView ytPipBtn = makeVectorBtn(R.drawable.ic_mx_pip, 32, 6, 0, v -> enterPipMode());
        ytBottomActionRow.addView(ytPipBtn);

        ImageView ytFsBtn = makeVectorBtn(R.drawable.ic_mx_fullscreen, 34, 6, 0, v -> applyViewMode(VIEW_FULLSCREEN));
        ytBottomActionRow.addView(ytFsBtn, iconGap);

        bottomContainer.addView(ytBottomActionRow, ytRowLp);

        // --- Row B: EXACT MX PLAYER PRO FULLSCREEN BOTTOM ROW ---
        // Left: [Lock] | Center: [Prev] [Play/Pause] [Next] | Right: [Fit/Aspect] [PiP] [Exit FS]
        mxBottomActionRow = new LinearLayout(activity);
        mxBottomActionRow.setOrientation(LinearLayout.HORIZONTAL);
        mxBottomActionRow.setGravity(Gravity.CENTER_VERTICAL);
        mxBottomActionRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams mxRowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        mxRowLp.topMargin = dp(6);

        ImageView mxLockBtn = makeVectorBtn(R.drawable.ic_mx_lock, 42, 9, 0, v -> toggleLock());
        mxBottomActionRow.addView(mxLockBtn);

        mxBottomActionRow.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        // v114.0: Prev / Play-Pause / Next stay centered in portraitCenterRow (MX/Pro standard)
        ImageView mxPrevBtn = makeVectorBtn(R.drawable.ic_mx_prev, 44, 8, 0, v -> callbacks.onEpisodeNavRequested("prev"));
        mxPrevBtn.setVisibility(View.GONE);
        mxBottomActionRow.addView(mxPrevBtn);

        mxPlayPauseBtn = makeVectorBtn(R.drawable.ic_mx_pause, 52, 7, 0, v -> togglePlayPause());
        mxPlayPauseBtn.setVisibility(View.GONE);
        mxBottomActionRow.addView(mxPlayPauseBtn);

        ImageView mxNextBtn = makeVectorBtn(R.drawable.ic_mx_next, 44, 8, 0, v -> callbacks.onEpisodeNavRequested("next"));
        mxNextBtn.setVisibility(View.GONE);
        mxBottomActionRow.addView(mxNextBtn);

        mxBottomActionRow.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        ImageView mxAspectBtn = makeVectorBtn(R.drawable.ic_mx_aspect, 40, 8, 0, v -> cycleFitMode());
        mxBottomActionRow.addView(mxAspectBtn);

        LinearLayout.LayoutParams fsGap = new LinearLayout.LayoutParams(dp(40), dp(40));
        fsGap.leftMargin = dp(8);
        ImageView mxPipBtn = makeVectorBtn(R.drawable.ic_mx_pip, 40, 8, 0, v -> enterPipMode());
        mxBottomActionRow.addView(mxPipBtn, fsGap);

        ImageView mxExitFsBtn = makeVectorBtn(R.drawable.ic_mx_fullscreen_exit, 40, 8, 0, v -> applyViewMode(VIEW_PORTRAIT));
        mxBottomActionRow.addView(mxExitFsBtn, fsGap);

        bottomContainer.addView(mxBottomActionRow, mxRowLp);

        overlayRoot.addView(bottomContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ));

        // 7. Unlock Screen Pill (Shown when Locked)
        unlockPill = new LinearLayout(activity);
        unlockPill.setOrientation(LinearLayout.HORIZONTAL);
        unlockPill.setGravity(Gravity.CENTER_VERTICAL);
        unlockPill.setPadding(dp(12), dp(7), dp(14), dp(7));
        unlockPill.setBackground(roundBg(Color.parseColor("#CC0c0f16"), Color.parseColor("#55ffffff"), 20));
        unlockPill.setVisibility(View.GONE);
        ImageView uIcon = new ImageView(activity);
        uIcon.setImageResource(R.drawable.ic_mx_unlock);
        uIcon.setColorFilter(Color.WHITE);
        unlockPill.addView(uIcon, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView uTxt = new TextView(activity);
        uTxt.setText("  Unlock");
        uTxt.setTextColor(Color.WHITE);
        uTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        uTxt.setTypeface(Typeface.DEFAULT_BOLD);
        unlockPill.addView(uTxt);
        unlockPill.setOnClickListener(v -> toggleLock());
        FrameLayout.LayoutParams ulLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START
        );
        ulLp.leftMargin = dp(18);
        ulLp.topMargin = dp(18);
        overlayRoot.addView(unlockPill, ulLp);
    }

    private void buildMiniBarUi() {
        miniBar.removeAllViews();
        miniBar.setPadding(dp(8), dp(7), dp(10), dp(7));
        miniBar.setBackgroundColor(Color.TRANSPARENT);
        miniBar.setGravity(Gravity.CENTER_VERTICAL);

        // 1. Crisp Rounded Anime Poster / BitAnime Vector Logo on Left (NEVER a blank black box!)
        miniPosterView = new ImageView(activity);
        miniPosterView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        miniPosterView.setImageResource(R.drawable.ic_splash_bitanime_vector);
        miniPosterView.setBackground(roundBg(Color.parseColor("#1D202B"), Color.parseColor("#30FFFFFF"), 12));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            miniPosterView.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
                }
            });
            miniPosterView.setClipToOutline(true);
        }
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        pLp.rightMargin = dp(10);
        miniBar.addView(miniPosterView, pLp);

        // 2. Clean Title + Live Progress Subtitle
        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setGravity(Gravity.CENTER_VERTICAL);

        miniTitleView = new TextView(activity);
        miniTitleView.setText(videoTitle);
        miniTitleView.setTextColor(Color.WHITE);
        miniTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        miniTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        miniTitleView.setSingleLine(true);
        miniTitleView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(miniTitleView);

        miniSubView = new TextView(activity);
        miniSubView.setText("Playing • Swipe to dismiss");
        miniSubView.setTextColor(Color.parseColor("#a1a1aa"));
        miniSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        miniSubView.setSingleLine(true);
        miniSubView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(miniSubView);

        miniBar.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // 3. Exact 3 Requested Controls: [⏮ Prev]  [▶/⏸ Play/Pause]  [⏭ Next]
        ImageView prevBtn = makeVectorBtn(R.drawable.ic_mx_prev, 34, 7, 0, v -> callbacks.onEpisodeNavRequested("prev"));
        miniBar.addView(prevBtn);

        miniPlayBtn = makeVectorBtn(R.drawable.ic_mx_pause, 38, 7, Color.parseColor("#24FFFFFF"), v -> togglePlayPause());
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        playLp.leftMargin = dp(2);
        playLp.rightMargin = dp(2);
        miniBar.addView(miniPlayBtn, playLp);

        ImageView nextBtn = makeVectorBtn(R.drawable.ic_mx_next, 34, 7, 0, v -> callbacks.onEpisodeNavRequested("next"));
        miniBar.addView(nextBtn);

        // Live inset progress line cleanly curved inside floating pill
        miniProgressFill = new View(activity);
        miniProgressFill.setBackground(roundBg(Color.parseColor("#F43F5E"), 0, 2));
        miniProgressFill.setVisibility(View.GONE);
        if (rootView instanceof FrameLayout) {
            FrameLayout.LayoutParams mpBarLp = new FrameLayout.LayoutParams(0, dp(2), Gravity.BOTTOM | Gravity.START);
            mpBarLp.leftMargin = dp(18);
            mpBarLp.bottomMargin = dp(1);
            ((FrameLayout) rootView).addView(miniProgressFill, mpBarLp);
        }

        // Smooth Full-Pill Swipe Left/Right to Dismiss + Tap to Expand!
        final float[] swipeDownX = new float[1];
        final boolean[] isMiniSwiping = new boolean[1];
        View.OnTouchListener swipeDismissTouch = (v, ev) -> {
            if (viewMode != VIEW_MINIMIZED || hostContainer == null) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                swipeDownX[0] = ev.getRawX();
                isMiniSwiping[0] = false;
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                float dx = ev.getRawX() - swipeDownX[0];
                if (Math.abs(dx) > dp(12)) {
                    isMiniSwiping[0] = true;
                    hostContainer.setTranslationX(dx);
                    float alpha = Math.max(0.20f, 1f - Math.abs(dx) / (float) Math.max(1, dp(200)));
                    hostContainer.setAlpha(alpha);
                    return true;
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (isMiniSwiping[0]) {
                    float dx = ev.getRawX() - swipeDownX[0];
                    isMiniSwiping[0] = false;
                    if (Math.abs(dx) > dp(95)) {
                        float exitX = dx > 0 ? dp(380) : -dp(380);
                        hostContainer.animate().translationX(exitX).alpha(0f).setDuration(170).withEndAction(() -> {
                            hostContainer.setTranslationX(0f);
                            hostContainer.setAlpha(1f);
                            closePlayer();
                        }).start();
                    } else {
                        hostContainer.animate().translationX(0f).alpha(1f).setDuration(180).start();
                    }
                } else if (act == MotionEvent.ACTION_UP) {
                    expandFromMiniBar();
                }
                return true;
            }
            return false;
        };
        miniPosterView.setOnTouchListener(swipeDismissTouch);
        textCol.setOnTouchListener(swipeDismissTouch);
        miniBar.setOnTouchListener(swipeDismissTouch);
    }

    private LinearLayout buildVerticalMeter(int iconRes, boolean isLeft) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(4), dp(6), dp(4), dp(6));
        box.setBackgroundColor(Color.TRANSPARENT);
        box.setVisibility(View.GONE);

        TextView valTv = new TextView(activity);
        valTv.setText("50%");
        valTv.setTextColor(Color.WHITE);
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        valTv.setTypeface(Typeface.DEFAULT_BOLD);
        valTv.setIncludeFontPadding(false);
        valTv.setShadowLayer(6f, 0f, 2f, Color.BLACK);
        box.addView(valTv);

        FrameLayout track = new FrameLayout(activity);
        track.setBackground(roundBg(Color.parseColor("#66FFFFFF"), 0, 4));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(4), 0, 1f);
        tLp.topMargin = dp(10);
        tLp.bottomMargin = dp(10);

        int mxBlue = Color.parseColor("#38BDF8");
        View fill = new View(activity);
        fill.setBackground(roundBg(mxBlue, 0, 4));
        track.addView(fill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44), Gravity.BOTTOM));
        box.addView(track, tLp);

        ImageView icon = new ImageView(activity);
        icon.setImageResource(iconRes);
        icon.setColorFilter(Color.WHITE);
        box.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));

        if (isLeft) {
            leftMeterLabel = valTv;
            leftMeterFill = fill;
            leftMeterIcon = icon;
            leftMeterTrack = track;
        } else {
            rightMeterLabel = valTv;
            rightMeterFill = fill;
            rightMeterIcon = icon;
            rightMeterTrack = track;
        }
        return box;
    }

    private void showVerticalMeter(boolean isLeft, float fraction, String label) {
        LinearLayout box = isLeft ? leftMeterBox : rightMeterBox;
        LinearLayout otherBox = isLeft ? rightMeterBox : leftMeterBox;
        View fill = isLeft ? leftMeterFill : rightMeterFill;
        TextView tv = isLeft ? leftMeterLabel : rightMeterLabel;
        if (box == null || fill == null || tv == null) return;
        if (otherBox != null) otherBox.setVisibility(View.GONE);
        if (box.getVisibility() != View.VISIBLE) {
            box.setAlpha(0f);
            box.setVisibility(View.VISIBLE);
            box.animate().alpha(1f).setDuration(120).start();
        }
        if (isLeft && leftMeterIcon != null) {
            leftMeterIcon.setImageResource(fraction <= 0.01f ? R.drawable.ic_mx_mute : R.drawable.ic_mx_volume);
        }
        tv.setText(label);
        ViewGroup.LayoutParams lp = fill.getLayoutParams();
        FrameLayout tr = isLeft ? leftMeterTrack : rightMeterTrack;
        int trackH = (tr != null && tr.getHeight() > dp(20)) ? tr.getHeight() : dp(104);
        lp.height = Math.max(dp(3), Math.round(trackH * Math.max(0f, Math.min(1f, fraction))));
        fill.setLayoutParams(lp);
        handler.removeCallbacks(hideHudRunnable);
        handler.postDelayed(hideHudRunnable, 1200);
    }

    // =========================================================================
    // PRECISION GESTURES (EXACT MX PLAYER + YOUTUBE MIX!)
    // =========================================================================
    private void installHybridGestures() {
        final AudioManager audioManager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);

        final ScaleGestureDetector scaleDetector = new ScaleGestureDetector(activity, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
                if (locked) return false;
                isScaling = true;
                gestureMode = 0;
                return true;
            }
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                if (locked) return false;
                zoomScale = Math.max(0.50f, Math.min(3.00f, zoomScale * detector.getScaleFactor()));
                if (zoomScale <= 1.02f) { panX = 0f; panY = 0f; }
                applyZoomTransform();
                showHud("Zoom " + Math.round(zoomScale * 100f) + "%");
                return true;
            }
            @Override
            public void onScaleEnd(@NonNull ScaleGestureDetector detector) {
                if (Math.abs(zoomScale - 1.0f) < 0.06f) {
                    zoomScale = 1.0f;
                    panX = 0f;
                    panY = 0f;
                    applyZoomTransform();
                }
                handler.postDelayed(() -> isScaling = false, 160);
            }
        });

        final GestureDetector tapDetector = new GestureDetector(activity, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) { return true; }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                if (locked) {
                    unlockPill.setVisibility(View.VISIBLE);
                    handler.removeCallbacks(hideControlsRunnable);
                    handler.postDelayed(() -> { if (locked) unlockPill.setVisibility(View.GONE); }, 2500);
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
                long now = System.currentTimeMillis();
                if (e.getX() < w * 0.35f) {
                    accumSeekSec = (now - lastDoubleTapTs < 950 && lastDoubleTapSide == -1) ? (accumSeekSec - 10) : -10;
                    lastDoubleTapTs = now;
                    lastDoubleTapSide = -1;
                    seekBy(-10000);
                    showSeekRipple(true, "« " + accumSeekSec + "s");
                } else if (e.getX() > w * 0.65f) {
                    accumSeekSec = (now - lastDoubleTapTs < 950 && lastDoubleTapSide == 1) ? (accumSeekSec + 10) : 10;
                    lastDoubleTapTs = now;
                    lastDoubleTapSide = 1;
                    seekBy(10000);
                    showSeekRipple(false, "+" + accumSeekSec + "s »");
                } else {
                    togglePlayPause();
                }
                return true;
            }

            @Override
            public void onLongPress(@NonNull MotionEvent e) {
                if (locked || isScaling || gestureMode != 0) return;
                isLongPress2x = true;
                applyPlaybackSpeedRaw(2.0f);
                if (hold2xTopPill != null) {
                    hold2xTopPill.setVisibility(View.VISIBLE);
                    hold2xTopPill.setScaleX(0.9f);
                    hold2xTopPill.setScaleY(0.9f);
                    hold2xTopPill.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                }
            }
        });

        overlayRoot.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
            if (!scaleDetector.isInProgress()) {
                tapDetector.onTouchEvent(event);
            }
            int action = event.getActionMasked();
            int w = Math.max(1, overlayRoot.getWidth());
            int h = Math.max(1, overlayRoot.getHeight());

            if (action == MotionEvent.ACTION_DOWN) {
                gestureMode = 0;
                gestureStartX = event.getX();
                gestureStartY = event.getY();
                gestureStartPanX = panX;
                gestureStartPanY = panY;
                WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
                if (lp.screenBrightness < 0f) {
                    float sysB = 0.5f;
                    try {
                        int rawB = Settings.System.getInt(activity.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                        sysB = Math.max(0.05f, Math.min(1.0f, rawB / 255f));
                    } catch (Exception ignored) {}
                    gestureStartBrightness = sysB;
                } else {
                    gestureStartBrightness = lp.screenBrightness;
                }
                if (audioManager != null) {
                    int maxV = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    int curV = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                    gestureStartVolumeNorm = curV / (float) maxV;
                }
                gestureSeekBasePos = getCurrentPositionSafe();
                gestureSeekTargetPos = gestureSeekBasePos;
            } else if (action == MotionEvent.ACTION_MOVE && !locked && !isScaling && !isLongPress2x && event.getPointerCount() == 1) {
                float dx = event.getX() - gestureStartX;
                float dy = gestureStartY - event.getY(); // positive = swipe UP

                if (gestureMode == 0 && (Math.abs(dx) > dp(14) || Math.abs(dy) > dp(14))) {
                    if (Math.abs(dx) > Math.abs(dy) * 1.25f) {
                        gestureMode = (zoomScale > 1.06f && Math.abs(dy) > dp(8)) ? 4 : 3;
                    } else {
                        // v88.0 Exact MX Player 50/50 Gesture Split in Fullscreen (LEFT = Brightness -> Right Bar; RIGHT = Volume -> Left Bar!)
                        if (viewMode == VIEW_FULLSCREEN) {
                            if (gestureStartX < w * 0.50f) gestureMode = 1;
                            else gestureMode = 2;
                        } else {
                            if (gestureStartX < w * 0.44f) gestureMode = 1;
                            else if (gestureStartX > w * 0.56f) gestureMode = 2;
                            else if (zoomScale > 1.06f) gestureMode = 4;
                            else gestureMode = 5;
                        }
                    }
                }

                if (gestureMode == 1) {
                    // LEFT HAND = Brightness -> RIGHT meter (00:37)
                    float nextB = Math.max(0.04f, Math.min(1.0f, gestureStartBrightness + (dy / (h * 0.72f))));
                    WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
                    lp.screenBrightness = nextB;
                    activity.getWindow().setAttributes(lp);
                    showVerticalMeter(false, nextB, Math.round(nextB * 100f) + "%");
                } else if (gestureMode == 2 && audioManager != null) {
                    // RIGHT HAND = Volume -> LEFT meter (00:40)
                    float nextNorm = Math.max(0f, Math.min(1.0f, gestureStartVolumeNorm + (dy / (h * 0.72f))));
                    int maxV = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    int targetV = Math.round(nextNorm * maxV);
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetV, 0);
                    int displayPct = Math.round(nextNorm * (100 + audioBoostLevel * 50));
                    showVerticalMeter(true, nextNorm, displayPct + "%");
                } else if (gestureMode == 3) {
                    long deltaMs = (long) ((dx / (float) w) * 110000f);
                    long dur = getDurationSafe();
                    gestureSeekTargetPos = Math.max(0L, dur > 0 ? Math.min(dur - 500, gestureSeekBasePos + deltaMs) : (gestureSeekBasePos + deltaMs));
                    long diffSec = (gestureSeekTargetPos - gestureSeekBasePos) / 1000L;
                    String sign = diffSec >= 0 ? "+" : "-";
                    if (seekDeltaHud != null) {
                        seekDeltaHud.setText(formatTime(gestureSeekTargetPos) + "\n[" + sign + formatTime(Math.abs(diffSec) * 1000L) + "]");
                        seekDeltaHud.setVisibility(View.VISIBLE);
                    }
                    if (timeLeftView != null) timeLeftView.setText(formatTime(gestureSeekTargetPos));
                    updateRightTimeLabel(gestureSeekTargetPos, dur > 0 ? dur : lastKnownDur);
                    if (seekBar != null && (dur > 0 || lastKnownDur > 0)) {
                        long useDur = dur > 0 ? dur : lastKnownDur;
                        seekBar.setProgress((int) Math.min(1000, Math.max(0, (gestureSeekTargetPos * 1000L) / useDur)));
                    }
                } else if (gestureMode == 4 && zoomScale > 1.04f) {
                    float maxPanX = (w * (zoomScale - 1f)) * 0.5f;
                    float maxPanY = (h * (zoomScale - 1f)) * 0.5f;
                    panX = Math.max(-maxPanX, Math.min(maxPanX, gestureStartPanX + dx));
                    panY = Math.max(-maxPanY, Math.min(maxPanY, gestureStartPanY - dy));
                    applyZoomTransform();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (isLongPress2x) {
                    isLongPress2x = false;
                    if (hold2xTopPill != null) hold2xTopPill.setVisibility(View.GONE);
                    applyPlaybackSpeedRaw(currentSpeed);
                }
                if (gestureMode == 3) {
                    seekToExact(gestureSeekTargetPos);
                    handler.removeCallbacks(hideHudRunnable);
                    handler.postDelayed(hideHudRunnable, 600);
                } else if (gestureMode == 5 && !locked) {
                    float dy = gestureStartY - event.getY();
                    if (viewMode == VIEW_PORTRAIT) {
                        if (dy > dp(52)) applyViewMode(VIEW_FULLSCREEN);
                        else if (dy < -dp(58)) minimizeToMiniBar();
                    } else if (viewMode == VIEW_FULLSCREEN && dy < -dp(95)) {
                        applyViewMode(VIEW_PORTRAIT);
                    }
                }
                gestureMode = 0;
            }
            return true;
        });
    }

    // =========================================================================
    // DUAL ENGINE (10ms MediaExtractor Pre-Flight -> ExoPlayer HW / LibVLC SW)
    // =========================================================================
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
                extractor.setDataSource(activity, Uri.parse(pathOrUri), null);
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
                if (m.contains("ac3") || m.contains("eac3") || m.contains("dts")
                        || m.contains("truehd") || m.contains("mlp") || m.contains("vorbis")) {
                    return MODE_SW;
                }
                if (m.contains("hevc") || m.contains("h265")) {
                    int prof = fmt.containsKey(MediaFormat.KEY_PROFILE) ? fmt.getInteger(MediaFormat.KEY_PROFILE) : 0;
                    if (prof >= 2) return MODE_SW;
                }
                if (m.contains("avc") || m.contains("h264")) {
                    int prof = fmt.containsKey(MediaFormat.KEY_PROFILE) ? fmt.getInteger(MediaFormat.KEY_PROFILE) : 0;
                    if (prof >= 16) return MODE_SW;
                }
                if (m.contains("x-ssa") || m.contains("ass")) return MODE_SW;
            }
        } catch (Exception ignored) {
            if (lower.contains(".mkv")) return MODE_SW;
        } finally {
            try { extractor.release(); } catch (Exception ignored) {}
        }
        return MODE_HW;
    }

    private void startEngine(String mode, long startPosMs) {
        handler.removeCallbacks(blackScreenWatchdog);
        releaseEngines();

        activeDecoder = mode;
        firstFrameRendered = false;
        requestedStartPos = Math.max(0L, startPosMs);
        setLoadingState(true, "Loading...");
        if (decoderBadgeBtn != null) decoderBadgeBtn.setText(activeDecoder.toUpperCase(Locale.US));

        if (MODE_HW.equals(mode)) {
            startExoPlayerEngine(requestedStartPos);
        } else {
            startLibVlcEngine(MODE_HWP.equals(mode), requestedStartPos);
        }
    }

    private void startExoPlayerEngine(long startPosMs) {
        try {
            vlcVideoLayout.setVisibility(View.GONE);
            exoPlayerView.setVisibility(View.VISIBLE);
            applyFitMode();
            applyZoomTransform();

            exoPlayer = new ExoPlayer.Builder(activity).build();
            exoPlayerView.setPlayer(exoPlayer);
            exoPlayer.setPlaybackParameters(new PlaybackParameters(currentSpeed));
            exoPlayer.setRepeatMode(isLooping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
            exoPlayer.setVolume(isMuted ? 0f : 1f);

            exoPlayer.addListener(new Player.Listener() {
                @Override
                public void onRenderedFirstFrame() {
                    firstFrameRendered = true;
                    handler.removeCallbacks(blackScreenWatchdog);
                    setLoadingState(false, null);
                    attachExoAudioEffects();
                }
                @Override
                public void onTracksChanged(@NonNull Tracks tracks) {
                    boolean hasV = false, supV = false, hasA = false, supA = false;
                    for (Tracks.Group g : tracks.getGroups()) {
                        if (g.getType() == C.TRACK_TYPE_VIDEO) {
                            hasV = true;
                            for (int i = 0; i < g.length; i++) if (g.isTrackSupported(i)) { supV = true; break; }
                        } else if (g.getType() == C.TRACK_TYPE_AUDIO) {
                            hasA = true;
                            for (int i = 0; i < g.length; i++) if (g.isTrackSupported(i)) { supA = true; break; }
                        }
                    }
                    if ((hasV && !supV) || (hasA && !supA)) {
                        if (!autoSwitchedToSw) {
                            autoSwitchedToSw = true;
                            long pos = Math.max(requestedStartPos, getCurrentPositionSafe());
                            handler.post(() -> startEngine(MODE_SW, pos));
                        }
                    }
                }
                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_BUFFERING) {
                        setLoadingState(true, "Buffering...");
                    } else if (state == Player.STATE_READY && firstFrameRendered) {
                        setLoadingState(false, null);
                    } else if (state == Player.STATE_ENDED) {
                        handleEpisodeEnded();
                    }
                }
                @Override
                public void onIsPlayingChanged(boolean playing) { updatePlayIcons(playing); }
                @Override
                public void onPlayerError(@NonNull PlaybackException error) {
                    if (!autoSwitchedToSw) {
                        autoSwitchedToSw = true;
                        long pos = Math.max(requestedStartPos, getCurrentPositionSafe());
                        startEngine(MODE_SW, pos);
                    } else {
                        showFatalError();
                    }
                }
            });

            MediaItem.Builder mib = new MediaItem.Builder().setUri(resolveUri(sourcePath));
            if (externalSubPath != null && !externalSubPath.isEmpty()) {
                String mime = externalSubPath.endsWith(".vtt") ? MimeTypes.TEXT_VTT
                        : (externalSubPath.endsWith(".ass") || externalSubPath.endsWith(".ssa") ? MimeTypes.TEXT_SSA : MimeTypes.APPLICATION_SUBRIP);
                MediaItem.SubtitleConfiguration subCfg = new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(new File(externalSubPath)))
                    .setMimeType(mime)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build();
                mib.setSubtitleConfigurations(Collections.singletonList(subCfg));
            }
            exoPlayer.setMediaItem(mib.build());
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

            ArrayList<String> opts = new ArrayList<>();
            opts.add("--no-video-title-show");
            opts.add("--audio-time-stretch");
            opts.add("--file-caching=500");
            opts.add("--network-caching=1000");
            opts.add("--drop-late-frames");
            opts.add("--skip-frames");
            if (useHwPlus) {
                opts.add("--avcodec-hw=any");
            } else {
                opts.add("--avcodec-hw=none");
                opts.add("--avcodec-threads=0");
                opts.add("--avcodec-fast");
                opts.add("--avcodec-skiploopfilter=1");
                opts.add("--android-display-chroma=RV32");
            }

            libVLC = new LibVLC(activity, opts);
            vlcPlayer = new MediaPlayer(libVLC);
            vlcPlayer.attachViews(vlcVideoLayout, null, true, true);
            applyFitMode();
            applyZoomTransform();

            Media media = null;
            if (sourcePath.startsWith("content://")) {
                Uri u = Uri.parse(sourcePath);
                try {
                    activeVlcPfd = activity.getContentResolver().openFileDescriptor(u, "r");
                    if (activeVlcPfd != null) media = new Media(libVLC, activeVlcPfd.getFileDescriptor());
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

            if (externalSubPath != null && !externalSubPath.isEmpty()) {
                try { vlcPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(new File(externalSubPath)), true); } catch (Exception ignored) {}
            }

            final boolean[] didSeek = new boolean[]{false};
            vlcPlayer.setEventListener(event -> activity.runOnUiThread(() -> {
                if (vlcPlayer == null) return;
                switch (event.type) {
                    case MediaPlayer.Event.Vout:
                        if (event.getVoutCount() > 0) {
                            firstFrameRendered = true;
                            handler.removeCallbacks(blackScreenWatchdog);
                            setLoadingState(false, null);
                        }
                        break;
                    case MediaPlayer.Event.Playing:
                        updatePlayIcons(true);
                        if (!useHwPlus) {
                            firstFrameRendered = true;
                            setLoadingState(false, null);
                        }
                        vlcPlayer.setRate(currentSpeed);
                        applyAudioBoostToActiveEngine();
                        applyEqualizerToActiveEngine();
                        if (!didSeek[0] && startPosMs > 1200) {
                            didSeek[0] = true;
                            vlcPlayer.setTime(startPosMs);
                        }
                        break;
                    case MediaPlayer.Event.Paused:
                        updatePlayIcons(false);
                        break;
                    case MediaPlayer.Event.EndReached:
                        handleEpisodeEnded();
                        break;
                    case MediaPlayer.Event.EncounteredError:
                        if (useHwPlus) {
                            long pos = Math.max(requestedStartPos, getCurrentPositionSafe());
                            startEngine(MODE_SW, pos);
                        } else {
                            showFatalError();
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
            else showFatalError();
        }
    }

    private void handleEpisodeEnded() {
        if (lastKnownDur > 0) lastKnownPos = lastKnownDur;
        callbacks.onProgressSync(lastKnownPos, lastKnownDur, false);
        updatePlayIcons(false);
        if (sleepAtEndOfEp) {
            sleepAtEndOfEp = false;
            tintToolIcon(toolSleepIcon, false);
            showHud("Sleep Timer: Episode Finished");
            return;
        }
        if (isLooping) {
            startEngine(activeDecoder, 0L);
            return;
        }
        if (isAutoNext) {
            startAutoNextCountdown();
        }
    }

    private Uri resolveUri(String s) {
        if (s.startsWith("content://") || s.startsWith("http://") || s.startsWith("https://") || s.startsWith("file://")) {
            return Uri.parse(s);
        }
        return Uri.fromFile(new File(s));
    }

    private void releaseEngines() {
        releaseEngines(true);
    }

    private void releaseEngines(boolean preservePos) {
        handler.removeCallbacks(blackScreenWatchdog);
        releaseExoAudioEffects();
        if (exoPlayer != null) {
            if (preservePos) {
                try {
                    lastKnownPos = Math.max(lastKnownPos, exoPlayer.getCurrentPosition());
                    long d = exoPlayer.getDuration();
                    if (d != C.TIME_UNSET && d > 0) lastKnownDur = d;
                } catch (Exception ignored) {}
            }
            try { exoPlayerView.setPlayer(null); } catch (Exception ignored) {}
            try { exoPlayer.release(); } catch (Exception ignored) {}
            exoPlayer = null;
        }
        if (vlcPlayer != null) {
            if (preservePos) {
                try {
                    long t = vlcPlayer.getTime();
                    long l = vlcPlayer.getLength();
                    if (t > 0) lastKnownPos = t;
                    if (l > 0) lastKnownDur = l;
                } catch (Exception ignored) {}
            }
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

    // =========================================================================
    // REAL AUDIO BOOST (200%), REAL EQUALIZER & REAL GALLERY SCREENSHOT!
    // =========================================================================
    private void attachExoAudioEffects() {
        releaseExoAudioEffects();
        if (exoPlayer == null) return;
        try {
            int sid = exoPlayer.getAudioSessionId();
            if (sid == C.AUDIO_SESSION_ID_UNSET || sid == 0) return;
            exoLoudness = new LoudnessEnhancer(sid);
            exoEqualizer = new Equalizer(0, sid);
            applyAudioBoostToActiveEngine();
            applyEqualizerToActiveEngine();
        } catch (Exception ignored) {}
    }

    private void releaseExoAudioEffects() {
        if (exoLoudness != null) {
            try { exoLoudness.release(); } catch (Exception ignored) {}
            exoLoudness = null;
        }
        if (exoEqualizer != null) {
            try { exoEqualizer.release(); } catch (Exception ignored) {}
            exoEqualizer = null;
        }
    }

    private void cycleAudioBoost() {
        audioBoostLevel = (audioBoostLevel + 1) % 3;
        applyAudioBoostToActiveEngine();
        tintToolIcon(toolBoostIcon, audioBoostLevel > 0);
        int pct = 100 + audioBoostLevel * 50;
        showHud("Audio Boost: " + pct + "%");
    }

    private void applyAudioBoostToActiveEngine() {
        if (vlcPlayer != null) {
            vlcPlayer.setVolume(isMuted ? 0 : (100 + audioBoostLevel * 50));
        }
        if (exoLoudness != null) {
            try {
                if (audioBoostLevel == 0) {
                    exoLoudness.setTargetGain(0);
                    exoLoudness.setEnabled(false);
                } else {
                    exoLoudness.setTargetGain(audioBoostLevel == 1 ? 650 : 1250);
                    exoLoudness.setEnabled(true);
                }
            } catch (Exception ignored) {}
        }
    }

    private void showEqualizerDialog() {
        final String[] presets = new String[]{"Normal (Flat)", "Anime Vocals", "Bass Boost", "Cinema Surround", "Headphones", "Rock / Action"};
        new AlertDialog.Builder(activity)
            .setTitle("Audio Equalizer")
            .setSingleChoiceItems(presets, eqPresetIdx, (d, which) -> {
                eqPresetIdx = which;
                applyEqualizerToActiveEngine();
                tintToolIcon(toolEqIcon, eqPresetIdx > 0);
                showHud("EQ: " + presets[which]);
                d.dismiss();
            })
            .setNegativeButton("Close", null)
            .show();
    }

    private void applyEqualizerToActiveEngine() {
        if (vlcPlayer != null) {
            try {
                if (eqPresetIdx == 0) {
                    vlcPlayer.setEqualizer(null);
                } else {
                    int count = MediaPlayer.Equalizer.getPresetCount();
                    // Map our 5 curated presets cleanly onto VLC's built-in preset indices
                    int[] vlcMap = new int[]{0, 12, 4, 8, 6, 11};
                    int idx = Math.min(Math.max(0, count - 1), vlcMap[Math.min(eqPresetIdx, vlcMap.length - 1)]);
                    MediaPlayer.Equalizer eq = MediaPlayer.Equalizer.createFromPreset(idx);
                    vlcPlayer.setEqualizer(eq);
                }
            } catch (Exception ignored) {}
        }
        if (exoEqualizer != null) {
            try {
                if (eqPresetIdx == 0) {
                    exoEqualizer.setEnabled(false);
                } else {
                    short numPresets = exoEqualizer.getNumberOfPresets();
                    if (numPresets > 0) {
                        short chosen = (short) ((eqPresetIdx - 1) % numPresets);
                        exoEqualizer.usePreset(chosen);
                        exoEqualizer.setEnabled(true);
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    private TextureView findActiveTextureView(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextureView) return (TextureView) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextureView tv = findActiveTextureView(vg.getChildAt(i));
                if (tv != null) return tv;
            }
        }
        return null;
    }

    private void captureScreenshotToGallery() {
        try {
            TextureView tv = findActiveTextureView(videoStage);
            if (tv == null || !tv.isAvailable()) {
                Toast.makeText(activity, "Video frame not ready yet", Toast.LENGTH_SHORT).show();
                return;
            }
            Bitmap bmp = tv.getBitmap();
            if (bmp == null) {
                Toast.makeText(activity, "Could not capture frame", Toast.LENGTH_SHORT).show();
                return;
            }
            String fileName = "BitAnime_" + System.currentTimeMillis() + ".png";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/BitAnime");
                Uri uri = activity.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream os = activity.getContentResolver().openOutputStream(uri)) {
                        if (os != null) bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                    }
                }
            } else {
                File dir = activity.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
                if (dir != null) {
                    if (!dir.exists()) dir.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(new File(dir, fileName))) {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                    }
                }
            }
            bmp.recycle();
            showHud("Screenshot Saved to Gallery");
        } catch (Exception e) {
            Toast.makeText(activity, "Screenshot failed", Toast.LENGTH_SHORT).show();
        }
    }

    // =========================================================================
    // MX PLAYER PRO TOOLS & CONTROLS
    // =========================================================================
    private void applyZoomTransform() {
        if (videoStage != null) {
            videoStage.setScaleX(zoomScale);
            videoStage.setScaleY(zoomScale);
            videoStage.setTranslationX(panX);
            videoStage.setTranslationY(panY);
        }
        if (resetZoomPill != null) {
            boolean zoomed = Math.abs(zoomScale - 1.0f) > 0.06f && viewMode != VIEW_MINIMIZED && !locked;
            resetZoomPill.setVisibility(zoomed ? View.VISIBLE : View.GONE);
            if (zoomed) resetZoomPill.setText(Math.round(zoomScale * 100f) + "%  ✕");
        }
    }

    private void toggleNightMode() {
        isNightMode = !isNightMode;
        if (nightDimmer != null) nightDimmer.setVisibility(isNightMode ? View.VISIBLE : View.GONE);
        tintToolIcon(toolNightIcon, isNightMode);
        showHud(isNightMode ? "Night Mode ON" : "Night Mode OFF");
    }

    private void toggleAutoNext() {
        isAutoNext = !isAutoNext;
        tintToolIcon(toolAutoNextIcon, isAutoNext);
        showHud(isAutoNext ? "Auto-Next Episode ON" : "Auto-Next OFF");
    }

    private void toggleLoop() {
        isLooping = !isLooping;
        if (exoPlayer != null) exoPlayer.setRepeatMode(isLooping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        tintToolIcon(toolLoopIcon, isLooping);
        showHud(isLooping ? "Loop Episode ON" : "Loop OFF");
    }

    private void toggleMute() {
        isMuted = !isMuted;
        if (exoPlayer != null) exoPlayer.setVolume(isMuted ? 0f : 1f);
        if (vlcPlayer != null) vlcPlayer.setVolume(isMuted ? 0 : (100 + audioBoostLevel * 50));
        tintToolIcon(toolMuteIcon, isMuted);
        showHud(isMuted ? "Muted" : "Unmuted");
    }

    private void toggleBackgroundPlay() {
        isBackgroundPlay = !isBackgroundPlay;
        tintToolIcon(toolBgPlayIcon, isBackgroundPlay);
        tintToolIcon(compactBgPlayIcon, isBackgroundPlay);
        showHud(isBackgroundPlay ? "Background Play ON" : "Background Play OFF");
    }

    private void showSleepTimerDialog() {
        final String[] opts = new String[]{"Off", "15 Minutes", "30 Minutes", "45 Minutes", "60 Minutes", "End of Episode"};
        final long[] ms = new long[]{0L, 15 * 60000L, 30 * 60000L, 45 * 60000L, 60 * 60000L, -1L};
        new AlertDialog.Builder(activity)
            .setTitle("Sleep Timer")
            .setItems(opts, (d, which) -> {
                handler.removeCallbacks(sleepTimerRunnable);
                sleepAtEndOfEp = false;
                if (ms[which] > 0) {
                    handler.postDelayed(sleepTimerRunnable, ms[which]);
                    tintToolIcon(toolSleepIcon, true);
                    showHud("Sleep Timer: " + opts[which]);
                } else if (ms[which] == -1L) {
                    sleepAtEndOfEp = true;
                    tintToolIcon(toolSleepIcon, true);
                    showHud("Sleep Timer: End of Episode");
                } else {
                    tintToolIcon(toolSleepIcon, false);
                    showHud("Sleep Timer OFF");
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
            tintToolIcon(toolAbIcon, true);
            showHud("A-B Repeat: Point A (" + formatTime(abPointA) + ")");
        } else if (abPointB < 0) {
            if (cur <= abPointA + 500) {
                showHud("Move forward to set Point B");
                return;
            }
            abPointB = cur;
            tintToolIcon(toolAbIcon, true);
            showHud("Looping " + formatTime(abPointA) + " → " + formatTime(abPointB));
        } else {
            abPointA = -1L;
            abPointB = -1L;
            tintToolIcon(toolAbIcon, false);
            showHud("A-B Repeat Cleared");
        }
    }

    private void showSpeedDialog() {
        CharSequence[] labels = new CharSequence[speedSteps.length];
        int checked = 3;
        for (int i = 0; i < speedSteps.length; i++) {
            labels[i] = formatSpeedLabel(speedSteps[i]) + (Math.abs(speedSteps[i] - 1.0f) < 0.01f ? " (Normal)" : "");
            if (Math.abs(speedSteps[i] - currentSpeed) < 0.05f) checked = i;
        }
        new AlertDialog.Builder(activity)
            .setTitle("Playback Speed")
            .setSingleChoiceItems(labels, checked, (d, which) -> {
                setPlaybackSpeed(speedSteps[which]);
                d.dismiss();
            })
            .setNegativeButton("Close", null)
            .show();
    }

    private void setPlaybackSpeed(float spd) {
        currentSpeed = Math.max(0.25f, Math.min(3.0f, spd));
        applyPlaybackSpeedRaw(currentSpeed);
        String lbl = formatSpeedLabel(currentSpeed);
        if (toolSpeedBadge != null) toolSpeedBadge.setText(lbl);
        showHud("Speed " + lbl);
    }

    private void applyPlaybackSpeedRaw(float spd) {
        if (exoPlayer != null) exoPlayer.setPlaybackParameters(new PlaybackParameters(spd));
        if (vlcPlayer != null) vlcPlayer.setRate(spd);
    }

    private String formatSpeedLabel(float spd) {
        if (Math.abs(spd - Math.round(spd)) < 0.01f) return String.format(Locale.US, "%.0fX", spd);
        return String.format(Locale.US, "%.2gX", spd);
    }

    private void cycleDecoderMode() {
        long curPos = getCurrentPositionSafe();
        String next = MODE_HW.equals(activeDecoder) ? MODE_SW : (MODE_SW.equals(activeDecoder) ? MODE_HWP : MODE_HW);
        showHud("Decoder: " + next.toUpperCase(Locale.US));
        startEngine(next, curPos);
    }

    private void cycleFitMode() {
        fitMode = (fitMode + 1) % 4;
        zoomScale = 1.0f;
        panX = 0f;
        panY = 0f;
        applyFitMode();
        applyZoomTransform();
        String[] names = new String[]{"Fit", "Crop", "Stretch", "16:9"};
        if (ytZoomLabel != null) ytZoomLabel.setText(names[fitMode]);
        showHud("Screen: " + names[fitMode]);
    }

    private void applyFitMode() {
        if (exoPlayerView != null) {
            if (fitMode == 0) exoPlayerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
            else if (fitMode == 1) exoPlayerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM);
            else if (fitMode == 2) exoPlayerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL);
            else exoPlayerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH);
        }
        if (vlcPlayer != null) {
            if (fitMode == 0) vlcPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT);
            else if (fitMode == 1) vlcPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_FIT_SCREEN);
            else if (fitMode == 2) vlcPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_FILL);
            else vlcPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_16_9);
        }
    }

    private void toggleOrientationInFullscreen() {
        int cur = activity.getResources().getConfiguration().orientation;
        if (cur == Configuration.ORIENTATION_LANDSCAPE) {
            isFullscreenPortrait = true;
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else {
            isFullscreenPortrait = false;
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        int sidePad = isFullscreenPortrait ? dp(14) : dp(28);
        if (topContainer != null) topContainer.setPadding(sidePad, dp(12), sidePad, dp(10));
        if (bottomContainer != null) bottomContainer.setPadding(sidePad, dp(10), sidePad, dp(14));
    }

    private void toggleLock() {
        locked = !locked;
        if (locked) {
            setControlsVisible(false);
            unlockPill.setVisibility(View.VISIBLE);
            showHud("Controls Locked");
        } else {
            unlockPill.setVisibility(View.GONE);
            setControlsVisible(true);
            showHud("Controls Unlocked");
        }
    }

    private void showMoreMenu() {
        final CharSequence[] items = new CharSequence[]{
            "Switch Episode",
            "Switch Decoder (" + activeDecoder.toUpperCase(Locale.US) + ")",
            "Playback Speed (" + formatSpeedLabel(currentSpeed) + ")",
            "Audio Boost (" + (100 + audioBoostLevel * 50) + "%)",
            "Audio Equalizer",
            "Load External Subtitle (.srt / .ass / .vtt)",
            "Subtitle Sync Delay (" + (subDelayUs / 1000L) + "ms)",
            "Audio Sync Delay (" + (audioDelayUs / 1000L) + "ms)",
            "Take Screenshot to Gallery",
            "Sleep Timer",
            "Night Mode (" + (isNightMode ? "ON" : "OFF") + ")",
            "Background Play (" + (isBackgroundPlay ? "ON" : "OFF") + ")",
            "Picture-in-Picture (PiP)",
            "Close Player"
        };
        new AlertDialog.Builder(activity)
            .setTitle("YouTube × MX Pro Controls")
            .setItems(items, (d, which) -> {
                switch (which) {
                    case 0: callbacks.onOpenEpisodePickerRequested(); break;
                    case 1: cycleDecoderMode(); break;
                    case 2: showSpeedDialog(); break;
                    case 3: cycleAudioBoost(); break;
                    case 4: showEqualizerDialog(); break;
                    case 5: callbacks.onPickExternalSubtitleRequested(); break;
                    case 6: showSyncDelayDialog(true); break;
                    case 7: showSyncDelayDialog(false); break;
                    case 8: captureScreenshotToGallery(); break;
                    case 9: showSleepTimerDialog(); break;
                    case 10: toggleNightMode(); break;
                    case 11: toggleBackgroundPlay(); break;
                    case 12: enterPipMode(); break;
                    case 13: closePlayer(); break;
                    default: break;
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    // =========================================================================
    // TRACK PICKERS (AUDIO + EMBEDDED & EXTERNAL SUBTITLES)
    // =========================================================================
    private void showAudioTrackPicker() {
        if (exoPlayer != null) {
            showExoTrackPicker(C.TRACK_TYPE_AUDIO, "Audio Track");
        } else if (vlcPlayer != null) {
            MediaPlayer.TrackDescription[] tracks = vlcPlayer.getAudioTracks();
            if (tracks == null || tracks.length == 0) {
                Toast.makeText(activity, "No audio tracks found", Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence[] names = new CharSequence[tracks.length];
            for (int i = 0; i < tracks.length; i++) names[i] = tracks[i].name != null ? tracks[i].name : ("Track " + (i + 1));
            new AlertDialog.Builder(activity)
                .setTitle("Audio Track")
                .setItems(names, (d, which) -> { if (vlcPlayer != null) vlcPlayer.setAudioTrack(tracks[which].id); })
                .setNegativeButton("Cancel", null)
                .show();
        }
    }

    private void showSubtitleTrackPicker() {
        if (exoPlayer != null) {
            showExoTrackPicker(C.TRACK_TYPE_TEXT, "Subtitles");
        } else if (vlcPlayer != null) {
            MediaPlayer.TrackDescription[] tracks = vlcPlayer.getSpuTracks();
            final List<String> names = new ArrayList<>();
            final List<Integer> ids = new ArrayList<>();
            names.add("+ Load External Subtitle (.srt / .ass / .vtt)");
            ids.add(-999);
            if (tracks != null) {
                for (int i = 0; i < tracks.length; i++) {
                    names.add(tracks[i].name != null ? tracks[i].name : ("Subtitle " + (i + 1)));
                    ids.add(tracks[i].id);
                }
            }
            new AlertDialog.Builder(activity)
                .setTitle("Subtitles")
                .setItems(names.toArray(new CharSequence[0]), (d, which) -> {
                    int id = ids.get(which);
                    if (id == -999) callbacks.onPickExternalSubtitleRequested();
                    else if (vlcPlayer != null) vlcPlayer.setSpuTrack(id);
                })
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
            labels.add("+ Load External Subtitle (.srt / .ass / .vtt)");
            groups.add(null);
            indices.add(-999);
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

        new AlertDialog.Builder(activity)
            .setTitle(dialogTitle)
            .setItems(labels.toArray(new CharSequence[0]), (d, which) -> {
                if (exoPlayer == null) return;
                int idx = indices.get(which);
                if (idx == -999) {
                    callbacks.onPickExternalSubtitleRequested();
                    return;
                }
                TrackSelectionParameters.Builder b = exoPlayer.getTrackSelectionParameters().buildUpon();
                if (groups.get(which) == null) {
                    b.setTrackTypeDisabled(trackType, true);
                } else {
                    b.setTrackTypeDisabled(trackType, false)
                     .clearOverridesOfType(trackType)
                     .addOverride(new TrackSelectionOverride(groups.get(which).getMediaTrackGroup(), idx));
                }
                exoPlayer.setTrackSelectionParameters(b.build());
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    // =========================================================================
    // PLAYBACK & UI HELPERS
    // =========================================================================
    private boolean isPlayingSafe() {
        try {
            if (exoPlayer != null) return exoPlayer.isPlaying();
            if (vlcPlayer != null) return vlcPlayer.isPlaying();
        } catch (Exception ignored) {}
        return false;
    }

    private void togglePlayPause() {
        if (isPlayingSafe()) pausePlayback();
        else resumePlayback();
    }

    private void pausePlayback() {
        if (exoPlayer != null && exoPlayer.isPlaying()) exoPlayer.pause();
        if (vlcPlayer != null && vlcPlayer.isPlaying()) vlcPlayer.pause();
        updatePlayIcons(false);
    }

    private void resumePlayback() {
        if (exoPlayer != null) exoPlayer.play();
        if (vlcPlayer != null) vlcPlayer.play();
        updatePlayIcons(true);
    }

    private void updatePlayIcons(boolean playing) {
        int res = playing ? R.drawable.ic_mx_pause : R.drawable.ic_mx_play;
        if (portraitPlayBtn != null) portraitPlayBtn.setImageResource(res);
        if (mxPlayPauseBtn != null) mxPlayPauseBtn.setImageResource(res);
        if (miniPlayBtn != null) miniPlayBtn.setImageResource(res);
    }

    private long getCurrentPositionSafe() {
        try {
            if (exoPlayer != null) return Math.max(0L, exoPlayer.getCurrentPosition());
            if (vlcPlayer != null) return Math.max(0L, vlcPlayer.getTime());
        } catch (Exception ignored) {}
        return lastKnownPos;
    }

    private long getDurationSafe() {
        try {
            if (exoPlayer != null) {
                long d = exoPlayer.getDuration();
                return (d != C.TIME_UNSET && d > 0) ? d : lastKnownDur;
            }
            if (vlcPlayer != null) {
                long l = vlcPlayer.getLength();
                return l > 0 ? l : lastKnownDur;
            }
        } catch (Exception ignored) {}
        return lastKnownDur;
    }

    private void seekToExact(long targetMs) {
        long dur = getDurationSafe();
        long clamped = Math.max(0L, dur > 0 ? Math.min(dur - 400, targetMs) : targetMs);
        lastKnownPos = clamped;
        if (exoPlayer != null) exoPlayer.seekTo(clamped);
        else if (vlcPlayer != null) vlcPlayer.setTime(clamped);
        updateProgressUi();
    }

    private void seekBy(long deltaMs) { seekToExact(getCurrentPositionSafe() + deltaMs); }

    private void animateOverlayVisibility(View v, boolean show) {
        if (v == null) return;
        v.animate().cancel();
        if (show) {
            if (v.getVisibility() != View.VISIBLE) {
                v.setAlpha(0f);
                v.setVisibility(View.VISIBLE);
            }
            v.animate().alpha(1f).setDuration(170).start();
        } else if (v.getVisibility() == View.VISIBLE) {
            v.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                if (!controlsVisible || locked || inPipMode) v.setVisibility(View.GONE);
            }).start();
        }
    }

    private void setControlsVisible(boolean visible) {
        controlsVisible = visible;
        boolean show = (visible && !locked && !inPipMode);
        animateOverlayVisibility(topContainer, show);
        animateOverlayVisibility(bottomContainer, show);
        if (portraitCenterRow != null) {
            animateOverlayVisibility(portraitCenterRow, show);
        }
        if (show) scheduleAutoHide();
        else handler.removeCallbacks(hideControlsRunnable);
    }

    private void scheduleAutoHide() {
        handler.removeCallbacks(hideControlsRunnable);
        if (!locked && !seeking && viewMode != VIEW_MINIMIZED) {
            handler.postDelayed(hideControlsRunnable, 3400);
        }
    }

    private void showHud(String msg) {
        if (gestureHud == null) return;
        gestureHud.setText(msg);
        gestureHud.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideHudRunnable);
        handler.postDelayed(hideHudRunnable, 1300);
    }

    private void updateRightTimeLabel(long posMs, long durMs) {
        if (timeRightView == null) return;
        if (showRemainingTime && durMs > 0) {
            timeRightView.setText("-" + formatTime(Math.max(0L, durMs - posMs)));
        } else {
            timeRightView.setText(formatTime(durMs));
        }
    }

    private void updateProgressUi() {
        long pos = getCurrentPositionSafe();
        long dur = getDurationSafe();
        if (pos > 0) lastKnownPos = pos;
        if (dur > 0) lastKnownDur = dur;
        if (!seeking) {
            if (timeLeftView != null) timeLeftView.setText(formatTime(lastKnownPos));
            updateRightTimeLabel(lastKnownPos, lastKnownDur);
            if (seekBar != null && lastKnownDur > 0) {
                seekBar.setProgress((int) Math.min(1000, Math.max(0, (lastKnownPos * 1000L) / lastKnownDur)));
                if (exoPlayer != null) {
                    long bufPos = exoPlayer.getBufferedPosition();
                    if (bufPos > 0) {
                        seekBar.setSecondaryProgress((int) Math.min(1000, Math.max(0, (bufPos * 1000L) / lastKnownDur)));
                    }
                } else {
                    seekBar.setSecondaryProgress(1000);
                }
            }
        }
        if (miniProgressFill != null) {
            if (viewMode == VIEW_MINIMIZED && lastKnownDur > 0 && rootView != null && rootView.getWidth() > 0) {
                miniProgressFill.setVisibility(View.VISIBLE);
                int availW = Math.max(0, rootView.getWidth() - dp(36));
                int targetW = (int) Math.round(availW * Math.min(1.0, Math.max(0.0, (double) lastKnownPos / lastKnownDur)));
                ViewGroup.LayoutParams mplp = miniProgressFill.getLayoutParams();
                if (mplp.width != targetW) {
                    mplp.width = targetW;
                    miniProgressFill.setLayoutParams(mplp);
                }
            } else {
                miniProgressFill.setVisibility(View.GONE);
            }
        }
        if (miniSubView != null && viewMode == VIEW_MINIMIZED) {
            miniSubView.setText(formatTime(lastKnownPos) + " / " + formatTime(lastKnownDur) + " • Swipe to close");
        }
    }

    private void showFatalError() {
        setLoadingState(false, null);
        new AlertDialog.Builder(activity)
            .setTitle("Could not play this file")
            .setMessage("Try switching to SW Decoder or re-selecting the video file.")
            .setPositiveButton("Try SW Decoder", (d, w) -> startEngine(MODE_SW, lastKnownPos))
            .setNegativeButton("Close", (d, w) -> closePlayer())
            .show();
    }

    private void setLoadingState(boolean visible, String msg) {
        if (loadingPillBox != null) {
            loadingPillBox.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (loadingPillText != null && msg != null) {
            loadingPillText.setText("  " + msg);
        }
    }

    private void showSeekRipple(boolean isLeft, String text) {
        TextView target = isLeft ? leftRippleOverlay : rightRippleOverlay;
        TextView other = isLeft ? rightRippleOverlay : leftRippleOverlay;
        if (other != null) other.setVisibility(View.GONE);
        if (target == null) return;
        target.setText(text);
        target.setVisibility(View.VISIBLE);
        target.setAlpha(0f);
        target.setScaleX(0.86f);
        target.setScaleY(0.86f);
        target.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140).start();
        handler.removeCallbacks(hideHudRunnable);
        handler.postDelayed(hideHudRunnable, 900);
    }

    private void startAutoNextCountdown() {
        cancelAutoNextCountdown();
        if (autoNextCard == null || viewMode == VIEW_HIDDEN || viewMode == VIEW_MINIMIZED) {
            callbacks.onAutoNextTriggered();
            return;
        }
        autoNextSecondsLeft = 5;
        if (autoNextCountdownText != null) autoNextCountdownText.setText("Next episode in 5s");
        autoNextCard.setVisibility(View.VISIBLE);
        handler.postDelayed(autoNextCountdownTick, 1000);
    }

    private void cancelAutoNextCountdown() {
        handler.removeCallbacks(autoNextCountdownTick);
        if (autoNextCard != null) autoNextCard.setVisibility(View.GONE);
    }

    private void showSyncDelayDialog(boolean isSubtitle) {
        if (vlcPlayer == null) {
            showHud("Switch to SW Decoder for sync delay");
            return;
        }
        final String[] labels = new String[]{"-2.0s", "-1.0s", "-0.5s", "-0.25s", "0ms (Reset)", "+0.25s", "+0.5s", "+1.0s", "+2.0s"};
        final long[] valsUs = new long[]{-2000000L, -1000000L, -500000L, -250000L, 0L, 250000L, 500000L, 1000000L, 2000000L};
        new AlertDialog.Builder(activity)
            .setTitle(isSubtitle ? "Subtitle Sync Delay" : "Audio Sync Delay")
            .setItems(labels, (d, which) -> {
                if (vlcPlayer == null) return;
                if (isSubtitle) {
                    subDelayUs = valsUs[which];
                    vlcPlayer.setSpuDelay(subDelayUs);
                    showHud("Subtitle Sync: " + labels[which]);
                } else {
                    audioDelayUs = valsUs[which];
                    vlcPlayer.setAudioDelay(audioDelayUs);
                    showHud("Audio Sync: " + labels[which]);
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    public void showEpisodePickerDialog(final String[] labels, final int currentIdx) {
        if (labels == null || labels.length == 0) return;
        new AlertDialog.Builder(activity)
            .setTitle("Switch Episode")
            .setSingleChoiceItems(labels, Math.max(0, Math.min(currentIdx, labels.length - 1)), (d, which) -> {
                d.dismiss();
                callbacks.onEpisodeNavRequested("ep:" + (which + 1));
            })
            .setNegativeButton("Close", null)
            .show();
    }

    private String formatTime(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }
}
