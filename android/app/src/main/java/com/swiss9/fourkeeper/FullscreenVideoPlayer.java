package com.swiss9.fourkeeper;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/**
 * Layer C: the dedicated fullscreen player.
 *
 * <p>Lives in MainActivity's decor view because the site's fullscreen view
 * belongs to the WebView's own window and cannot be moved into another activity.
 * It hosts that view and draws its own chrome above it. Gestures exist only
 * here: inline playback is never touched.
 *
 * <p>Independent of {@link InlineVideoToolbar}: both read {@link VideoSession},
 * neither references the other.
 */
public final class FullscreenVideoPlayer extends FrameLayout {

    private static final String TAG = "4Keeper";
    private static final long AUTO_HIDE_MS = 3200;
    private static final long TICK_MS = 500;
    private static final float BRIGHTNESS_OVERRIDE_NONE = -1f;

    private static FullscreenVideoPlayer current;

    public static boolean isOpen() {
        return current != null;
    }

    /**
     * Hosts the site's own fullscreen view. Returns false when the player cannot
     * be built, so the caller can hand the callback back instead of leaving the
     * page on a black screen.
     */
    public static boolean show(Activity activity, View pageView,
                               WebChromeClient.CustomViewCallback callback, int tabId) {
        if (!(activity instanceof ComponentActivity) || pageView == null) return false;
        try {
            /* Repeated fullscreen entry must never stack two players. */
            if (current != null) current.finishNow(false);
            FullscreenVideoPlayer player = new FullscreenVideoPlayer(activity, tabId);
            ((ViewGroup) activity.getWindow().getDecorView()).addView(
                player, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            current = player;
            player.hostPage(pageView, callback);
            return true;
        } catch (Exception error) {
            Log.e(TAG, "Could not open the fullscreen player", error);
            return false;
        }
    }

    /** The site left fullscreen on its own; tear down without answering it. */
    public static void hidePage() {
        FullscreenVideoPlayer player = current;
        if (player != null) player.finishNow(true);
    }

    /** The activity is going away. */
    public static void release(Activity activity) {
        FullscreenVideoPlayer player = current;
        if (player != null && player.activity == activity) player.finishNow(true);
    }

    private final Activity activity;
    private final int tabId;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable autoHide = () -> setControlsVisible(false);
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
            handler.postDelayed(this, TICK_MS);
        }
    };

    private FrameLayout videoSlot;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout speedRow;
    private FrameLayout hud;
    private TextView hudLabel;
    private ProgressBar hudBar;
    private TextView titleView;
    private TextView timeView;
    private TextView speedView;
    private SeekBar seekBar;
    private PlayerUi.IconView playIcon;
    private FrameLayout unlockButton;

    private WebChromeClient.CustomViewCallback pageCallback;
    private View pageView;
    private boolean finished;
    private boolean controlsVisible = true;
    private boolean locked;
    private boolean draggingSeek;
    private boolean speedOpen;

    private OnBackPressedCallback backCallback;
    private final VideoSession.Observer sessionObserver = this::onSession;
    private int originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private float originalBrightness = BRIGHTNESS_OVERRIDE_NONE;
    private boolean brightnessTouched;

    private static final int NONE = 0;
    private static final int BRIGHTNESS = 1;
    private static final int VOLUME = 2;
    private static final int SEEK = 3;
    private int gesture = NONE;
    private float downX;
    private float downY;
    private float startBrightness;
    private int startVolume;
    private int maxVolume;
    private long startPosition;
    private long seekTarget;
    private boolean tapClaimed;

    private FullscreenVideoPlayer(Activity activity, int tabId) {
        super(activity);
        this.activity = activity;
        this.tabId = tabId;
        setBackgroundColor(PlayerUi.BACKGROUND);
        setFocusable(true);
        setFocusableInTouchMode(true);
        buildUi(activity);
    }

    /* ---------------------------------------------------------------- ui --- */

    private void buildUi(Activity context) {
        videoSlot = new FrameLayout(context);
        addView(videoSlot, new LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* Top: close, title, lock. A single floating row, no scrim. */
        topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(PlayerUi.dp(context, 12), PlayerUi.dp(context, 10),
            PlayerUi.dp(context, 12), PlayerUi.dp(context, 10));
        topBar.setBackgroundColor(PlayerUi.FLOATING);
        FrameLayout closeButton = PlayerUi.iconButton(context, "close", 44, v -> requestClose());
        topBar.addView(closeButton);
        titleView = PlayerUi.text(context, 14, PlayerUi.PRIMARY, true);
        titleView.setPadding(PlayerUi.dp(context, 10), 0, PlayerUi.dp(context, 10), 0);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
            0, PlayerUi.dp(context, 44), 1f);
        titleView.setLayoutParams(titleParams);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topBar.addView(titleView);
        topBar.addView(PlayerUi.iconButton(context, "lock", 44, v -> setLocked(true)));
        LayoutParams topParams = new LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        topParams.gravity = Gravity.TOP;
        topBar.setLayoutParams(topParams);
        addView(topBar);

        /* Bottom: play, time, seek, speed. */
        bottomBar = new LinearLayout(context);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        int pad = PlayerUi.dp(context, 4);
        bottomBar.setPadding(pad, pad, pad, pad);
        bottomBar.setBackground(PlayerUi.rounded(PlayerUi.FLOATING,
            PlayerUi.dp(context, 28), Math.max(1, PlayerUi.dp(context, 0.5f)), 0x1AFFFFFF));
        FrameLayout playButton = PlayerUi.iconButton(context, "play", 44, v -> togglePlay());
        playIcon = (PlayerUi.IconView) playButton.getChildAt(0);
        bottomBar.addView(playButton);

        timeView = PlayerUi.text(context, 12, PlayerUi.SECONDARY, false);
        timeView.setTypeface(android.graphics.Typeface.MONOSPACE);
        timeView.setGravity(Gravity.CENTER);
        timeView.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, PlayerUi.dp(context, 44)));
        timeView.setPadding(PlayerUi.dp(context, 6), 0, PlayerUi.dp(context, 6), 0);
        bottomBar.addView(timeView);

        seekBar = new SeekBar(context);
        seekBar.setMax(1000);
        seekBar.setPadding(0, 0, 0, 0);
        seekBar.setProgressTintList(android.content.res.ColorStateList.valueOf(PlayerUi.PRIMARY));
        seekBar.setProgressBackgroundTintList(
            android.content.res.ColorStateList.valueOf(0x40FFFFFF));
        seekBar.setThumbTintList(android.content.res.ColorStateList.valueOf(PlayerUi.PRIMARY));
        seekBar.setLayoutParams(new LinearLayout.LayoutParams(
            0, PlayerUi.dp(context, 44), 1f));
        bottomBar.addView(seekBar);

        speedView = PlayerUi.text(context, 12, PlayerUi.PRIMARY, true);
        speedView.setText("1\u00d7");
        speedView.setGravity(Gravity.CENTER);
        int speedSize = PlayerUi.dp(context, 44);
        speedView.setLayoutParams(new LinearLayout.LayoutParams(speedSize, speedSize));
        speedView.setClickable(true);
        speedView.setContentDescription("Playback speed");
        speedView.setOnClickListener(v -> toggleSpeedRow());
        bottomBar.addView(speedView);

        LayoutParams bottomParams = new LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, 56));
        bottomParams.gravity = Gravity.BOTTOM;
        bottomParams.setMargins(PlayerUi.dp(context, 12), 0,
            PlayerUi.dp(context, 12), PlayerUi.dp(context, 12));
        bottomBar.setLayoutParams(bottomParams);
        addView(bottomBar);

        speedRow = new LinearLayout(context);
        speedRow.setOrientation(LinearLayout.HORIZONTAL);
        speedRow.setGravity(Gravity.CENTER);
        speedRow.setVisibility(GONE);
        String[] speeds = new String[] {"0.5", "0.75", "1", "1.25", "1.5", "2"};
        for (String value : speeds) {
            TextView chip = PlayerUi.text(context, 13, PlayerUi.PRIMARY, true);
            chip.setText(value + "\u00d7");
            chip.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams chipParams =
                new LinearLayout.LayoutParams(PlayerUi.dp(context, 52), PlayerUi.dp(context, 36));
            chipParams.setMargins(PlayerUi.dp(context, 3), 0, PlayerUi.dp(context, 3), 0);
            chip.setLayoutParams(chipParams);
            chip.setBackground(PlayerUi.rounded(PlayerUi.FLOATING, PlayerUi.dp(context, 18)));
            chip.setClickable(true);
            chip.setOnClickListener(v -> setSpeed(value));
            speedRow.addView(chip);
        }
        LayoutParams speedParams = new LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        speedParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        speedParams.bottomMargin = PlayerUi.dp(context, 76);
        speedRow.setLayoutParams(speedParams);
        addView(speedRow);

        /* The adjustment HUD: one label and one thin bar, centred. */
        hud = new FrameLayout(context);
        hud.setBackground(PlayerUi.rounded(PlayerUi.SURFACE, PlayerUi.dp(context, 14),
            Math.max(1, PlayerUi.dp(context, 0.5f)), 0x1AFFFFFF));
        hud.setPadding(PlayerUi.dp(context, 16), PlayerUi.dp(context, 10),
            PlayerUi.dp(context, 16), PlayerUi.dp(context, 10));
        hud.setAlpha(0f);
        hud.setVisibility(GONE);
        hudLabel = PlayerUi.text(context, 13, PlayerUi.PRIMARY, true);
        hudLabel.setGravity(Gravity.CENTER);
        hud.addView(hudLabel, new LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, 20)));
        hudBar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        hudBar.setMax(100);
        hudBar.setProgressTintList(android.content.res.ColorStateList.valueOf(PlayerUi.PRIMARY));
        hudBar.setProgressBackgroundTintList(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF));
        FrameLayout.LayoutParams barParams = new FrameLayout.LayoutParams(
            PlayerUi.dp(context, 120), PlayerUi.dp(context, 4));
        barParams.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        hudBar.setLayoutParams(barParams);
        hud.addView(hudBar);
        FrameLayout.LayoutParams hudParams = new FrameLayout.LayoutParams(
            PlayerUi.dp(context, 168), PlayerUi.dp(context, 52));
        hudParams.gravity = Gravity.CENTER;
        hud.setLayoutParams(hudParams);
        addView(hud);

        /* Locked: one small unlock target, everything else is deaf. */
        unlockButton = PlayerUi.iconButton(context, "unlock", 44, v -> setLocked(false));
        unlockButton.setBackground(PlayerUi.rounded(0x99000000, PlayerUi.dp(context, 22)));
        FrameLayout.LayoutParams unlockParams = new FrameLayout.LayoutParams(
            PlayerUi.dp(context, 44), PlayerUi.dp(context, 44));
        unlockParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        unlockParams.leftMargin = PlayerUi.dp(context, 16);
        unlockButton.setLayoutParams(unlockParams);
        unlockButton.setVisibility(GONE);
        addView(unlockButton);

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                seekTarget = targetFor(progress);
                timeView.setText(format(seekTarget) + " / " + format(duration()));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                draggingSeek = true;
                handler.removeCallbacks(autoHide);
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                draggingSeek = false;
                seekTo(seekTarget);
                scheduleAutoHide();
            }
        });
    }

    private void hostPage(View view, WebChromeClient.CustomViewCallback callback) {
        pageView = view;
        pageCallback = callback;
        view.setBackgroundColor(Color.BLACK);
        videoSlot.addView(view, new LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        /* The session already knows the video's shape; landscape-only rotation,
         * portrait videos keep the phone as it is. */
        originalOrientation = activity.getRequestedOrientation();
        VideoSession session = VideoSession.of(tabId);
        if (session != null && session.videoWidth > 0 && session.videoHeight >= session.videoWidth) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        } else {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        hideSystemBars();
        registerBack();
        VideoSession.addObserver(sessionObserver);
        tick();
        handler.postDelayed(ticker, TICK_MS);
        scheduleAutoHide();
    }

    /* ---------------------------------------------------------- lifecycle --- */

    private void registerBack() {
        if (!(activity instanceof ComponentActivity)) return;
        backCallback = new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                requestClose();
            }
        };
        ((ComponentActivity) activity).getOnBackPressedDispatcher().addCallback(backCallback);
    }

    private void onSession(VideoSession session) {
        if (session == null || session.tabId != tabId || finished) return;
        titleView.setText(session.title == null ? "" : session.title);
    }

    private void tick() {
        if (finished) return;
        VideoSession session = VideoSession.of(tabId);
        if (session == null) return;
        playIcon.setIcon(session.playing ? "pause" : "play");
        if (titleView.getText().length() == 0 && session.title != null) {
            titleView.setText(session.title);
        }
        if (!draggingSeek) {
            seekBar.setProgress(progressFor(session.positionMs, session.durationMs));
            timeView.setText(format((long) session.positionMs) + " / "
                + format(session.durationMs == 0 ? 0 : (long) session.durationMs));
        }
        String rate = trimRate(session.rate);
        if (!rate.equals(speedView.getText().toString())) speedView.setText(rate);
    }

    private void requestClose() {
        VideoSession session = VideoSession.of(tabId);
        if (session != null) session.command("fullscreen-exit");
        /* If the site does not answer, the player still has to close. */
        handler.postDelayed(() -> {
            if (!finished) finishNow(false);
        }, 700);
    }

    private void finishNow(boolean pageAlreadyHidden) {
        if (finished) return;
        finished = true;
        if (current == this) current = null;
        handler.removeCallbacksAndMessages(null);
        VideoSession.removeObserver(sessionObserver);
        restoreFullscreenState();
        if (pageCallback != null && !pageAlreadyHidden) {
            try {
                pageCallback.onCustomViewHidden();
            } catch (Exception ignored) {
            }
        }
        pageCallback = null;
        pageView = null;
        if (videoSlot != null) videoSlot.removeAllViews();
        ViewParent parent = getParent();
        if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(this);
    }

    private void restoreFullscreenState() {
        try {
            if (backCallback != null) {
                backCallback.remove();
                backCallback = null;
            }
            /* Put the window exactly as it was: a stale brightness value would
             * follow the user into every other screen. */
            if (brightnessTouched) {
                WindowManager.LayoutParams params = activity.getWindow().getAttributes();
                params.screenBrightness = originalBrightness;
                activity.getWindow().setAttributes(params);
                brightnessTouched = false;
            }
            activity.setRequestedOrientation(originalOrientation);
            Window window = activity.getWindow();
            WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
            controller.show(WindowInsetsCompat.Type.systemBars());
        } catch (Exception error) {
            Log.w(TAG, "Restoring fullscreen failed", error);
        }
    }

    private void hideSystemBars() {
        Window window = activity.getWindow();
        WindowInsetsControllerCompat controller =
            WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setSystemBarsBehavior(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(WindowInsetsCompat.Type.systemBars());
    }

    /* ------------------------------------------------------------- chrome --- */

    private void setControlsVisible(boolean visible) {
        if (locked) visible = false;
        if (controlsVisible == visible) {
            if (visible) scheduleAutoHide();
            return;
        }
        controlsVisible = visible;
        float alpha = visible ? 1f : 0f;
        topBar.animate().cancel();
        bottomBar.animate().cancel();
        if (visible) {
            topBar.setVisibility(VISIBLE);
            bottomBar.setVisibility(VISIBLE);
        }
        topBar.animate().alpha(alpha).translationY(visible ? 0 : -topBar.getHeight())
            .setDuration(180).withEndAction(() -> {
                if (!controlsVisible) topBar.setVisibility(INVISIBLE);
            }).start();
        bottomBar.animate().alpha(alpha).translationY(visible ? 0 : bottomBar.getHeight())
            .setDuration(180).withEndAction(() -> {
                if (!controlsVisible) bottomBar.setVisibility(INVISIBLE);
            }).start();
        if (!visible && speedOpen) setSpeedRowOpen(false);
        if (visible) scheduleAutoHide();
        else handler.removeCallbacks(autoHide);
    }

    private void scheduleAutoHide() {
        handler.removeCallbacks(autoHide);
        VideoSession session = VideoSession.of(tabId);
        if (session == null || !session.playing) return;
        handler.postDelayed(autoHide, AUTO_HIDE_MS);
    }

    private void wake() {
        if (controlsVisible) scheduleAutoHide();
    }

    private void setLocked(boolean next) {
        locked = next;
        if (next) {
            setControlsVisible(false);
            unlockButton.setVisibility(VISIBLE);
            showHud("Screen locked", 100);
            handler.postDelayed(() -> {
                if (locked && hudLabel.getText().toString().equals("Screen locked")) {
                    hud.animate().alpha(0f).setDuration(200).withEndAction(
                        () -> hud.setVisibility(GONE)).start();
                }
            }, 1400);
        } else {
            unlockButton.setVisibility(GONE);
            controlsVisible = false;
            setControlsVisible(true);
            wake();
        }
    }

    private void togglePlay() {
        VideoSession session = VideoSession.of(tabId);
        if (session == null) return;
        playIcon.setIcon(session.playing ? "play" : "pause");
        session.command(session.playing ? "pause" : "play");
        wake();
    }

    private void toggleSpeedRow() {
        setSpeedRowOpen(!speedOpen);
    }

    private void setSpeedRowOpen(boolean open) {
        speedOpen = open;
        speedRow.animate().cancel();
        if (open) {
            speedRow.setVisibility(VISIBLE);
            speedRow.setAlpha(0f);
            speedRow.animate().alpha(1f).setDuration(160).start();
            handler.removeCallbacks(autoHide);
        } else {
            speedRow.animate().alpha(0f).setDuration(140).withEndAction(() -> {
                if (!speedOpen) speedRow.setVisibility(GONE);
            }).start();
            scheduleAutoHide();
        }
    }

    private void setSpeed(String value) {
        float rate = 1f;
        try {
            rate = Float.parseFloat(value);
        } catch (Exception ignored) {
        }
        VideoSession session = VideoSession.of(tabId);
        if (session != null) session.command("rate", value);
        speedView.setText(trimRate(rate));
        setSpeedRowOpen(false);
        wake();
    }

    private void showHud(String label, int percent) {
        hudLabel.setText(label);
        hudBar.setProgress(Math.max(0, Math.min(100, percent)));
        hud.animate().cancel();
        hud.setVisibility(VISIBLE);
        hud.animate().alpha(1f).setDuration(120).start();
        handler.removeCallbacks(hideHud);
        handler.postDelayed(hideHud, 900);
    }

    private final Runnable hideHud = () -> hud.animate().alpha(0f).setDuration(220)
        .withEndAction(() -> hud.setVisibility(GONE)).start();

    /* ----------------------------------------------------------- gestures --- */

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (finished) return true;
        if (locked) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                return !inside(unlockButton, event);
            }
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            gesture = NONE;
            tapClaimed = false;
            if (controlsVisible) {
                /* Our chrome and the site's controls both work; a drag is claimed
                 * by onTouchEvent only after it leaves the slop. */
                if (inside(topBar, event) || inside(bottomBar, event)
                    || (speedOpen && inside(speedRow, event))) {
                    return false;
                }
                return false;
            }
            /* Controls hidden: the first clean tap brings ours back. */
            if (tapZone(event)) {
                tapClaimed = true;
                return true;
            }
            return false;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && gesture == NONE) {
            float dx = event.getX() - downX;
            float dy = event.getY() - downY;
            int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.2f) return true;
            /* Horizontal seeking only while the chrome is out of the way: it
             * would fight the site's own progress bar otherwise. */
            if (!controlsVisible && Math.abs(dx) > slop * 1.5f
                && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                return true;
            }
            if (tapClaimed && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                tapClaimed = false;
                return false;
            }
            return tapClaimed;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (finished) return true;
        if (locked) return true;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                gesture = NONE;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (gesture == NONE) beginGesture(event);
                else stepGesture(event);
                return true;
            case MotionEvent.ACTION_UP:
                if (gesture == NONE) {
                    /* Claimed tap: show the chrome again. */
                    setControlsVisible(true);
                    tapClaimed = false;
                    return true;
                }
                if (gesture == SEEK) seekTo(seekTarget);
                endGesture();
                return true;
            case MotionEvent.ACTION_CANCEL:
                endGesture();
                return true;
            default:
                return true;
        }
    }

    private void beginGesture(MotionEvent event) {
        float dx = event.getX() - downX;
        float dy = event.getY() - downY;
        int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.2f) {
            if (downX < getWidth() / 2f) {
                gesture = BRIGHTNESS;
                startBrightness = currentBrightness();
                showHud("Brightness " + Math.round(startBrightness * 100) + "%",
                    Math.round(startBrightness * 100));
            } else {
                gesture = VOLUME;
                maxVolume = maxVolume();
                startVolume = currentVolume();
                showHud("Volume " + volumePercent(startVolume) + "%", volumePercent(startVolume));
            }
            return;
        }
        if (!controlsVisible && Math.abs(dx) > slop * 1.5f
            && Math.abs(dx) > Math.abs(dy) * 1.5f) {
            gesture = SEEK;
            VideoSession session = VideoSession.of(tabId);
            startPosition = session == null ? 0 : (long) session.positionMs;
            seekTarget = startPosition;
            showHud(format(startPosition), progressFor(startPosition, duration()));
        }
    }

    private void stepGesture(MotionEvent event) {
        float dy = downY - event.getY();
        if (gesture == BRIGHTNESS) {
            float value = clamp(startBrightness + (dy / Math.max(1, getHeight())) * 1.4f, 0.02f, 1f);
            setBrightness(value);
            int percent = Math.round(value * 100);
            showHud("Brightness " + percent + "%", percent);
        } else if (gesture == VOLUME) {
            int next = Math.round(startVolume + (dy / Math.max(1, getHeight())) * maxVolume * 1.4f);
            next = Math.max(0, Math.min(maxVolume, next));
            setVolume(next);
            int percent = volumePercent(next);
            showHud("Volume " + percent + "%", percent);
        } else if (gesture == SEEK) {
            long duration = duration();
            float dx = event.getX() - downX;
            long shift = (long) ((dx / Math.max(1, getWidth())) * 120000f);
            seekTarget = Math.max(0, Math.min(duration > 0 ? duration - 500 : Long.MAX_VALUE,
                startPosition + shift));
            showHud(format(seekTarget) + " / " + format(duration),
                progressFor(seekTarget, duration));
        }
    }

    private void endGesture() {
        gesture = NONE;
        handler.removeCallbacks(hideHud);
        handler.postDelayed(hideHud, 350);
        scheduleAutoHide();
    }

    private boolean tapZone(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        return x > getWidth() * 0.12f && x < getWidth() * 0.88f
            && y > getHeight() * 0.16f && y < getHeight() * 0.84f;
    }

    private static boolean inside(View view, MotionEvent event) {
        if (view == null || view.getVisibility() != VISIBLE) return false;
        float x = event.getX();
        float y = event.getY();
        return x >= view.getX() && x <= view.getX() + view.getWidth()
            && y >= view.getY() && y <= view.getY() + view.getHeight();
    }

    /* ------------------------------------------------------ system levels --- */

    private float currentBrightness() {
        WindowManager.LayoutParams params = activity.getWindow().getAttributes();
        float value = params.screenBrightness;
        if (value < 0) {
            /* System brightness: start the gesture from where the screen is. */
            try {
                value = android.provider.Settings.System.getInt(
                    activity.getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
            } catch (Exception ignored) {
                value = 0.5f;
            }
            if (!brightnessTouched) originalBrightness = params.screenBrightness;
        }
        return clamp(value, 0.02f, 1f);
    }

    private void setBrightness(float value) {
        WindowManager.LayoutParams params = activity.getWindow().getAttributes();
        if (!brightnessTouched) {
            originalBrightness = params.screenBrightness;
            brightnessTouched = true;
        }
        params.screenBrightness = clamp(value, 0.02f, 1f);
        activity.getWindow().setAttributes(params);
    }

    private AudioManager audio() {
        return (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
    }

    private int maxVolume() {
        AudioManager manager = audio();
        return manager == null ? 15 : manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
    }

    private int currentVolume() {
        AudioManager manager = audio();
        return manager == null ? 0 : manager.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    private void setVolume(int index) {
        AudioManager manager = audio();
        if (manager == null) return;
        try {
            manager.setStreamVolume(AudioManager.STREAM_MUSIC,
                Math.max(0, Math.min(maxVolume(), index)), 0);
        } catch (Exception ignored) {
        }
    }

    private int volumePercent(int index) {
        int max = Math.max(1, maxVolume());
        return Math.round(index * 100f / max);
    }

    /* --------------------------------------------------------------- maths --- */

    private long duration() {
        VideoSession session = VideoSession.of(tabId);
        return session == null ? 0 : Math.max(0, (long) session.durationMs);
    }

    private long targetFor(int progress) {
        long duration = duration();
        if (duration <= 0) return 0;
        return duration * Math.max(0, Math.min(1000, progress)) / 1000;
    }

    private int progressFor(double positionMs, double durationMs) {
        if (durationMs <= 0) return 0;
        return (int) Math.max(0, Math.min(1000, Math.round(positionMs * 1000 / durationMs)));
    }

    private void seekTo(long positionMs) {
        VideoSession session = VideoSession.of(tabId);
        if (session != null) session.command("seek", String.valueOf(Math.max(0, positionMs)));
        scheduleAutoHide();
    }

    private static String format(long ms) {
        long total = Math.max(0, ms) / 1000;
        long minutes = total / 60;
        long seconds = total % 60;
        return minutes + ":" + (seconds < 10 ? "0" + seconds : String.valueOf(seconds));
    }

    private static String trimRate(double rate) {
        if (rate <= 0) rate = 1;
        String text = rate == Math.rint(rate)
            ? String.valueOf((int) rate)
            : String.valueOf(Math.round(rate * 100) / 100f);
        return text + "\u00d7";
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        /* The window keeps the same view: the chrome is laid out by gravity and
         * the site's view already fills the slot. */
        if (locked) unlockButton.setVisibility(VISIBLE);
    }
}
