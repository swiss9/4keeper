package com.swiss9.fourkeeper;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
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
import androidx.core.graphics.Insets;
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
 * <p>The site's own fullscreen controls are rendered inside the view WebView hands
 * over, so no margin can move them. The chrome therefore floats over the picture,
 * Quetta-style: the header row at the top, the rail at the bottom edge, the
 * transport centred on the picture. While visible it may cover the site's own
 * controls; the auto-hide resolves that and hidden chrome takes no touch.
 *
 * <p>Independent of {@link InlineVideoToolbar}: both read {@link VideoSession},
 * neither references the other.
 */
public final class FullscreenVideoPlayer extends FrameLayout {

    private static final String TAG = "4Keeper";
    private static final long AUTO_HIDE_MS = 3200;
    private static final long TICK_MS = 500;
    private static final long SEEK_STEP_MS = 10000;
    private static final float BRIGHTNESS_OVERRIDE_NONE = -1f;

    private static final int HEADER_H = 52;
    private static final int HEADER_SCRIM_H = 100;
    private static final int RAIL_SCRIM_H = 120;
    private static final int SEEK_H = 36;
    private static final int ROW_H = 44;
    private static final int RAIL_H = SEEK_H + ROW_H;
    private static final int TRANSPORT_W = 208;
    private static final int TRANSPORT_H = 72;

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
    private final Runnable geometryUpdate = this::applyChromeGeometry;
    private final Runnable autoHide = () -> setControlsVisible(false);
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
            handler.postDelayed(this, TICK_MS);
        }
    };

    private FrameLayout videoSlot;
    private FrameLayout headerScrim;
    private FrameLayout header;
    private LinearLayout transport;
    private LinearLayout rail;
    private FrameLayout railScrim;
    private LinearLayout speedRow;
    private LinearLayout moreMenu;
    private FrameLayout lockButton;
    private FrameLayout muteButton;
    private FrameLayout unlockButton;
    private FrameLayout hud;
    private TextView hudLabel;
    private ProgressBar hudBar;
    private TextView titleView;
    private TextView timeView;
    private TextView speedView;
    private TextView moreMuteLabel;
    private SeekBar seekBar;
    private View[] chrome = new View[0];
    private PlayerUi.IconView playIcon;
    private PlayerUi.IconView muteIcon;

    private WebChromeClient.CustomViewCallback pageCallback;
    private View pageView;
    private boolean finished;
    private boolean controlsVisible = true;
    private boolean locked;
    private boolean draggingSeek;
    private boolean speedOpen;
    private boolean moreOpen;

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
    /** The touch could still become a clean tap on the picture, not our chrome. */
    private boolean tapCandidate;
    /** Whether the locked player is holding the current touch stream. */
    private boolean lockedGrab;
    /** The video's own box inside this view: letterboxed, never the whole screen. */
    private final Rect content = new Rect();
    private int insetTop;
    private int insetBottom;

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

        /* Header: back, title, overflow as a floating row over the picture. */
        headerScrim = new FrameLayout(context);
        headerScrim.setBackground(PlayerUi.scrim());
        LayoutParams headerScrimParams = new LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, HEADER_SCRIM_H));
        headerScrimParams.gravity = Gravity.TOP | Gravity.START;
        addView(headerScrim, headerScrimParams);

        header = new FrameLayout(context);
        header.setClickable(true);
        titleView = PlayerUi.text(context, 16, PlayerUi.PRIMARY, false);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setGravity(Gravity.CENTER);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        int side = PlayerUi.dp(context, 54);
        FrameLayout.LayoutParams titleParams = new FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        titleParams.setMargins(side, 0, side, 0);
        header.addView(titleView, titleParams);
        FrameLayout back = PlayerUi.iconButton(context, "back", 44, v -> requestClose());
        back.setContentDescription("Exit fullscreen");
        FrameLayout.LayoutParams backParams = new FrameLayout.LayoutParams(
            PlayerUi.dp(context, 44), PlayerUi.dp(context, 44));
        backParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        backParams.leftMargin = PlayerUi.dp(context, 6);
        header.addView(back, backParams);
        FrameLayout more = PlayerUi.iconButton(context, "more", 44, v -> setMoreOpen(!moreOpen));
        more.setContentDescription("More options");
        FrameLayout.LayoutParams moreParams = new FrameLayout.LayoutParams(
            PlayerUi.dp(context, 44), PlayerUi.dp(context, 44));
        moreParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        moreParams.rightMargin = PlayerUi.dp(context, 6);
        header.addView(more, moreParams);
        LayoutParams headerParams = new LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, HEADER_H));
        headerParams.gravity = Gravity.TOP | Gravity.START;
        addView(header, headerParams);

        /* Lock: its own control at the right edge, where a thumb finds it. */
        lockButton = PlayerUi.iconButton(context, "lock", 44, 0x6618181B, v -> setLocked(true));
        lockButton.setContentDescription("Lock controls");
        int lockRadius = PlayerUi.dp(context, 22);
        lockButton.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x33FFFFFF),
            PlayerUi.rounded(0x6618181B, lockRadius, Math.max(1, PlayerUi.dp(context, 0.5f)),
                0x33FFFFFF),
            PlayerUi.rounded(Color.WHITE, lockRadius)));
        FrameLayout.LayoutParams lockParams = new FrameLayout.LayoutParams(
            PlayerUi.dp(context, 44), PlayerUi.dp(context, 44));
        lockParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        lockParams.rightMargin = PlayerUi.dp(context, 10);
        addView(lockButton, lockParams);

        /* Centre: back 10 s, play/pause, forward 10 s, plain white over the picture. */
        transport = new LinearLayout(context);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER_VERTICAL);
        transport.setClickable(true);
        FrameLayout rewind = PlayerUi.iconButton(context, "rewind", 48,
            v -> seekBy(-SEEK_STEP_MS));
        rewind.setContentDescription("Back 10 seconds");
        transport.addView(rewind);
        FrameLayout play = PlayerUi.iconButton(context, "play", 72, v -> togglePlay());
        playIcon = (PlayerUi.IconView) play.getChildAt(0);
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(
            PlayerUi.dp(context, 72), PlayerUi.dp(context, 72));
        playParams.setMargins(PlayerUi.dp(context, 20), 0, PlayerUi.dp(context, 20), 0);
        transport.addView(play, playParams);
        FrameLayout forward = PlayerUi.iconButton(context, "forward", 48,
            v -> seekBy(SEEK_STEP_MS));
        forward.setContentDescription("Forward 10 seconds");
        transport.addView(forward);
        LayoutParams transportParams = new LayoutParams(
            PlayerUi.dp(context, TRANSPORT_W), PlayerUi.dp(context, TRANSPORT_H));
        transportParams.gravity = Gravity.TOP | Gravity.START;
        addView(transport, transportParams);

        /* Rail: full-width seekbar, then time on the left and utilities on the right. */
        railScrim = new FrameLayout(context);
        railScrim.setBackground(PlayerUi.scrim());
        LayoutParams railScrimParams = new LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, RAIL_SCRIM_H));
        railScrimParams.gravity = Gravity.BOTTOM | Gravity.START;
        addView(railScrim, railScrimParams);

        rail = new LinearLayout(context);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setClickable(true);
        seekBar = new SeekBar(context);
        seekBar.setMax(1000);
        seekBar.setSplitTrack(false);
        seekBar.setPadding(PlayerUi.dp(context, 16), 0, PlayerUi.dp(context, 16), 0);
        seekBar.setProgressTintList(ColorStateList.valueOf(PlayerUi.PRIMARY));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x3DFFFFFF));
        seekBar.setThumbTintList(ColorStateList.valueOf(PlayerUi.PRIMARY));
        rail.addView(seekBar, new LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, SEEK_H)));

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(PlayerUi.dp(context, 4), 0, PlayerUi.dp(context, 4), 0);
        timeView = PlayerUi.text(context, 12, 0xE6FFFFFF, false);
        timeView.setTypeface(Typeface.MONOSPACE);
        timeView.setSingleLine(true);
        LinearLayout.LayoutParams timeParams =
            new LinearLayout.LayoutParams(0, PlayerUi.dp(context, ROW_H), 1f);
        timeParams.leftMargin = PlayerUi.dp(context, 12);
        row.addView(timeView, timeParams);
        speedView = PlayerUi.text(context, 13, PlayerUi.PRIMARY, true);
        speedView.setText("1\u00d7");
        speedView.setGravity(Gravity.CENTER);
        speedView.setClickable(true);
        speedView.setContentDescription("Playback speed");
        speedView.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x33FFFFFF), null, null));
        speedView.setOnClickListener(v -> toggleSpeedRow());
        row.addView(speedView, new LinearLayout.LayoutParams(
            PlayerUi.dp(context, 48), PlayerUi.dp(context, ROW_H)));
        muteButton = PlayerUi.iconButton(context, "volume", 44, v -> toggleMute());
        muteButton.setContentDescription("Mute");
        muteIcon = (PlayerUi.IconView) muteButton.getChildAt(0);
        row.addView(muteButton, new LinearLayout.LayoutParams(
            PlayerUi.dp(context, 44), PlayerUi.dp(context, ROW_H)));
        rail.addView(row, new LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, ROW_H)));
        LayoutParams railParams = new LayoutParams(
            LayoutParams.MATCH_PARENT, PlayerUi.dp(context, RAIL_H));
        railParams.gravity = Gravity.TOP | Gravity.START;
        addView(rail, railParams);

        /* Speed chips: six presets, against the rail. */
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
                new LinearLayout.LayoutParams(PlayerUi.dp(context, 46), PlayerUi.dp(context, 36));
            chipParams.setMargins(PlayerUi.dp(context, 3), 0, PlayerUi.dp(context, 3), 0);
            chip.setLayoutParams(chipParams);
            chip.setBackground(PlayerUi.rounded(PlayerUi.FLOATING, PlayerUi.dp(context, 18)));
            chip.setClickable(true);
            chip.setOnClickListener(v -> setSpeed(value));
            speedRow.addView(chip);
        }
        LayoutParams speedParams = new LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        speedParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        speedRow.setLayoutParams(speedParams);
        addView(speedRow);

        /* Overflow menu: opens upward above the rail. */
        moreMenu = new LinearLayout(context);
        moreMenu.setOrientation(LinearLayout.VERTICAL);
        moreMenu.setBackground(PlayerUi.rounded(0xE618181B, PlayerUi.dp(context, 14),
            Math.max(1, PlayerUi.dp(context, 0.5f)), 0x26FFFFFF));
        moreMenu.setElevation(PlayerUi.dp(context, 12));
        moreMenu.setPadding(0, PlayerUi.dp(context, 4), 0, PlayerUi.dp(context, 4));
        moreMenu.setClickable(true);
        moreMenu.setVisibility(GONE);
        addMenuRow(context, "Playback speed", v -> {
            setMoreOpen(false);
            setSpeedRowOpen(true);
        });
        moreMuteLabel = addMenuRow(context, "Mute", v -> {
            setMoreOpen(false);
            toggleMute();
        });
        addMenuRow(context, "Exit fullscreen", v -> requestClose());
        LayoutParams menuParams = new LayoutParams(
            PlayerUi.dp(context, 180), LayoutParams.WRAP_CONTENT);
        menuParams.gravity = Gravity.BOTTOM | Gravity.END;
        menuParams.rightMargin = PlayerUi.dp(context, 8);
        addView(moreMenu, menuParams);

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
        hudBar.setProgressTintList(ColorStateList.valueOf(PlayerUi.PRIMARY));
        hudBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FFFFFF));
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
        unlockButton.setContentDescription("Unlock controls");
        unlockButton.setBackground(PlayerUi.rounded(0xCC000000, PlayerUi.dp(context, 22),
            Math.max(1, PlayerUi.dp(context, 0.5f)), 0x4DFFFFFF));
        unlockButton.setElevation(PlayerUi.dp(context, 8));
        FrameLayout.LayoutParams unlockParams = new FrameLayout.LayoutParams(
            PlayerUi.dp(context, 44), PlayerUi.dp(context, 44));
        unlockParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        unlockParams.leftMargin = PlayerUi.dp(context, 16);
        unlockButton.setLayoutParams(unlockParams);
        unlockButton.setVisibility(GONE);
        addView(unlockButton);

        chrome = new View[] {headerScrim, header, transport, railScrim, rail, lockButton};

        /* Cutouts move the usable picture; the chrome follows. */
        setOnApplyWindowInsetsListener((view, windowInsets) -> {
            Insets bars = WindowInsetsCompat.toWindowInsetsCompat(windowInsets, view)
                .getInsets(WindowInsetsCompat.Type.systemBars());
            if (bars.top != insetTop || bars.bottom != insetBottom) {
                insetTop = bars.top;
                insetBottom = bars.bottom;
                requestChromeGeometry();
            }
            return windowInsets;
        });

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

    private TextView addMenuRow(Context context, String label, View.OnClickListener click) {
        TextView row = PlayerUi.text(context, 13, PlayerUi.PRIMARY, false);
        row.setText(label);
        row.setSingleLine(true);
        row.setClickable(true);
        row.setPadding(PlayerUi.dp(context, 16), 0, PlayerUi.dp(context, 16), 0);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), null, null));
        row.setOnClickListener(click);
        moreMenu.addView(row, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, PlayerUi.dp(context, ROW_H)));
        return row;
    }

    /* ---------------------------------------------------------- lifecycle --- */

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
        activity.setRequestedOrientation(session != null
            && session.videoWidth > session.videoHeight
            ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        hideSystemBars();
        registerBack();
        VideoSession.addObserver(sessionObserver);
        tick();
        handler.postDelayed(ticker, TICK_MS);
        scheduleAutoHide();
        requestChromeGeometry();
    }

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
        applyChromeGeometry();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        requestChromeGeometry();
    }

    /** Geometry changes layout params, so it waits for the layout pass to end. */
    private void requestChromeGeometry() {
        removeCallbacks(geometryUpdate);
        post(geometryUpdate);
    }

    /* ---------------------------------------------------------- geometry --- */

    /**
     * Places the chrome over the picture, Quetta-style: the header row and its
     * scrim at the safe top, the rail and its scrim at the bottom edge, the
     * transport centred on the picture, the menu and chips opening upward above
     * the rail. One placement for every screen: the chrome floats over the video
     * and over the site's own controls while it is visible.
     */
    private void applyChromeGeometry() {
        if (finished || getWidth() == 0 || getHeight() == 0) return;
        updateContentBox();
        int width = getWidth();
        int height = getHeight();
        int gap = PlayerUi.dp(activity, 8);
        int headerH = PlayerUi.dp(activity, HEADER_H);
        int railH = PlayerUi.dp(activity, RAIL_H);
        int headerTop = insetTop;
        int railTop = height - insetBottom - railH;

        LayoutParams headerParams = (LayoutParams) header.getLayoutParams();
        if (headerParams.topMargin != headerTop) {
            headerParams.topMargin = headerTop;
            header.setLayoutParams(headerParams);
        }

        LayoutParams headerScrimParams = (LayoutParams) headerScrim.getLayoutParams();
        if (headerScrimParams.topMargin != headerTop) {
            headerScrimParams.topMargin = headerTop;
            headerScrim.setLayoutParams(headerScrimParams);
        }

        LayoutParams railParams = (LayoutParams) rail.getLayoutParams();
        if (railParams.topMargin != railTop) {
            railParams.topMargin = railTop;
            rail.setLayoutParams(railParams);
        }

        LayoutParams railScrimParams = (LayoutParams) railScrim.getLayoutParams();
        if (railScrimParams.bottomMargin != insetBottom) {
            railScrimParams.bottomMargin = insetBottom;
            railScrim.setLayoutParams(railScrimParams);
        }

        int clusterW = PlayerUi.dp(activity, TRANSPORT_W);
        int clusterH = PlayerUi.dp(activity, TRANSPORT_H);
        int minTop = headerTop + headerH + gap;
        int maxTop = Math.max(minTop, railTop - gap - clusterH);
        int left = content.centerX() - clusterW / 2;
        int top = content.centerY() - clusterH / 2;
        left = Math.max(gap, Math.min(left, Math.max(gap, width - gap - clusterW)));
        top = Math.max(minTop, Math.min(top, maxTop));
        setPosition(transport, left, top);

        /* The menu and the speed chips open upward, above the rail. */
        int menuBottom = height - railTop + gap;
        LayoutParams menuParams = (LayoutParams) moreMenu.getLayoutParams();
        if (menuParams.gravity != (Gravity.BOTTOM | Gravity.END)
            || menuParams.bottomMargin != menuBottom || menuParams.topMargin != 0) {
            menuParams.gravity = Gravity.BOTTOM | Gravity.END;
            menuParams.topMargin = 0;
            menuParams.bottomMargin = menuBottom;
            moreMenu.setLayoutParams(menuParams);
        }

        int chipsBottom = height - railTop + PlayerUi.dp(activity, 10);
        LayoutParams speedParams = (LayoutParams) speedRow.getLayoutParams();
        if (speedParams.gravity != (Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL)
            || speedParams.topMargin != 0 || speedParams.bottomMargin != chipsBottom) {
            speedParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            speedParams.topMargin = 0;
            speedParams.bottomMargin = chipsBottom;
            speedRow.setLayoutParams(speedParams);
        }
    }

    private void setPosition(View view, int left, int top) {
        LayoutParams params = (LayoutParams) view.getLayoutParams();
        if (params.leftMargin == left && params.topMargin == top) return;
        params.leftMargin = left;
        params.topMargin = top;
        view.setLayoutParams(params);
    }

    /**
     * The picture's own box: the page's reported video rect when it is a real
     * fullscreen one, otherwise the centred letterbox of the video's shape.
     */
    private void updateContentBox() {
        int width = getWidth();
        int height = getHeight();
        content.set(0, 0, width, height);
        if (width <= 0 || height <= 0) return;
        VideoSession session = VideoSession.of(tabId);
        if (session == null) return;
        if (session.pageWidth > 0 && session.pageHeight > 0
            && session.rectWidth > 0 && session.rectHeight > 0) {
            float sx = width / (float) session.pageWidth;
            float sy = height / (float) session.pageHeight;
            int left = Math.max(0, Math.round(session.rectLeft * sx));
            int top = Math.max(0, Math.round(session.rectTop * sy));
            int right = Math.min(width, Math.round((session.rectLeft + session.rectWidth) * sx));
            int bottom =
                Math.min(height, Math.round((session.rectTop + session.rectHeight) * sy));
            /* A stale inline rect (measured before fullscreen) must not pull the
             * chrome out of the picture. */
            if (right - left >= width / 2 && bottom - top >= height / 2) {
                content.set(left, top, right, bottom);
                return;
            }
        }
        if (session.videoWidth <= 0 || session.videoHeight <= 0) return;
        float scale = Math.min(width / (float) session.videoWidth,
            height / (float) session.videoHeight);
        int pictureWidth = Math.round(session.videoWidth * scale);
        int pictureHeight = Math.round(session.videoHeight * scale);
        int left = (width - pictureWidth) / 2;
        int top = (height - pictureHeight) / 2;
        content.set(left, top, left + pictureWidth, top + pictureHeight);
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
        muteIcon.setIcon(session.muted ? "mute" : "volume");
        String muteLabel = session.muted ? "Unmute" : "Mute";
        if (!muteLabel.equals(moreMuteLabel.getText().toString())) moreMuteLabel.setText(muteLabel);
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
        if (!visible) {
            setSpeedRowOpen(false);
            setMoreOpen(false);
            handler.removeCallbacks(autoHide);
        } else {
            scheduleAutoHide();
        }
        for (View part : chrome) {
            part.animate().cancel();
            if (visible) part.setVisibility(VISIBLE);
            part.animate().alpha(visible ? 1f : 0f)
                .setDuration(visible ? 160 : 220)
                .withEndAction(() -> {
                    if (!controlsVisible) part.setVisibility(INVISIBLE);
                }).start();
        }
    }

    private void scheduleAutoHide() {
        handler.removeCallbacks(autoHide);
        if (finished || locked || speedOpen || moreOpen || draggingSeek) return;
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

    private void seekBy(long deltaMs) {
        VideoSession session = VideoSession.of(tabId);
        if (session != null) session.command("seekBy", String.valueOf(deltaMs));
        wake();
    }

    private void toggleMute() {
        VideoSession session = VideoSession.of(tabId);
        if (session != null) session.command("mute");
        wake();
    }

    private void toggleSpeedRow() {
        setSpeedRowOpen(!speedOpen);
    }

    private void setSpeedRowOpen(boolean open) {
        speedOpen = open;
        if (open) setMoreOpen(false);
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

    private void setMoreOpen(boolean open) {
        if (moreOpen == open) return;
        moreOpen = open;
        if (open) setSpeedRowOpen(false);
        moreMenu.animate().cancel();
        if (open) {
            moreMenu.setVisibility(VISIBLE);
            moreMenu.setAlpha(0f);
            moreMenu.animate().alpha(1f).setDuration(140).start();
            handler.removeCallbacks(autoHide);
        } else {
            moreMenu.animate().alpha(0f).setDuration(120).withEndAction(() -> {
                if (!moreOpen) moreMenu.setVisibility(GONE);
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

    /* A tap is never taken from the site. Every tap on the picture reaches the
     * page's own player, so its play button, settings, captions and progress bar
     * behave exactly as without us; a clean tap only flips our own chrome. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (!finished && !locked) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    gesture = NONE;
                    tapCandidate = !inside(header, event) && !inside(transport, event)
                        && !inside(rail, event) && !inside(lockButton, event)
                        && !(speedOpen && inside(speedRow, event))
                        && !(moreOpen && inside(moreMenu, event))
                        && !inside(hud, event);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (tapCandidate) {
                        int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                        if (Math.abs(event.getX() - downX) > slop
                            || Math.abs(event.getY() - downY) > slop) {
                            tapCandidate = false;
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (tapCandidate) {
                        tapCandidate = false;
                        if (speedOpen) setSpeedRowOpen(false);
                        else if (moreOpen) setMoreOpen(false);
                        else setControlsVisible(!controlsVisible);
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    tapCandidate = false;
                    break;
                default:
                    break;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (finished) return true;
        if (locked) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                lockedGrab = !inside(unlockButton, event);
                return lockedGrab;
            }
            /* Whatever the DOWN decided stands. Stealing the UP as well would
             * cancel the unlock button's click and leave the player deaf. */
            return lockedGrab;
        }
        /* Only a drag is taken from the site; taps stay where they landed. */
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
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (finished) return true;
        if (locked) return true;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                /* Nobody under us wanted the stream; gestures need it. */
                return true;
            case MotionEvent.ACTION_MOVE:
                if (gesture == NONE) beginGesture(event);
                else stepGesture(event);
                return true;
            case MotionEvent.ACTION_UP:
                if (gesture == SEEK) seekTo(seekTarget);
                if (gesture != NONE) endGesture();
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (gesture != NONE) endGesture();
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
