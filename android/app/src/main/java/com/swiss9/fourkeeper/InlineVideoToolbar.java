package com.swiss9.fourkeeper;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * Layer B: the compact floating toolbar over a page video.
 *
 * <p>Independent of the fullscreen player: it owns its own visibility, its own
 * timers and its own layout, and only reads {@link VideoSession}. It never adds
 * a touch listener of any kind — the WebView receives every gesture outside the
 * three buttons, so YouTube's speed menu, timestamps, captions and seeking are
 * untouched.
 */
final class InlineVideoToolbar extends FrameLayout implements VideoSession.Observer {

    interface Host {
        int activeTabId();

        /** The WebView the toolbar is laid out over. */
        View activePageView();

        /** The dashboard is up, so nothing may float over the page. */
        boolean browserBusy();

        void requestPip();

        void toastMessage(String message);
    }

    private static final long PAUSE_GRACE_MS = 2200;

    private final Host host;
    private final LinearLayout pill;
    private final PlayerUi.IconView playIcon;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideAfterPause = this::refresh;
    private boolean visible;
    /** Last moment the page player was seen playing; the pause grace runs off it. */
    private long lastPlayingAt;

    InlineVideoToolbar(Context context, Host host) {
        super(context);
        this.host = host;
        setLayoutParams(new FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        /* The overlay itself must never eat a touch: only the pill does. */
        setClickable(false);
        setFocusable(false);

        pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setPadding(PlayerUi.dp(context, 2), PlayerUi.dp(context, 2),
            PlayerUi.dp(context, 2), PlayerUi.dp(context, 2));
        pill.setBackground(PlayerUi.rounded(PlayerUi.FLOATING, PlayerUi.dp(context, 20),
            Math.max(1, PlayerUi.dp(context, 0.5f)), 0x1AFFFFFF));
        pill.setElevation(PlayerUi.dp(context, 8));
        pill.setAlpha(0f);
        pill.setVisibility(GONE);

        FrameLayout playButton = PlayerUi.iconButton(context, "play", 40, v -> togglePlay());
        playIcon = (PlayerUi.IconView) playButton.getChildAt(0);
        pill.addView(playButton);
        pill.addView(PlayerUi.iconButton(context, "pip", 40, v -> host.requestPip()));
        pill.addView(PlayerUi.iconButton(context, "expand", 40, v -> openFullscreen()));

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, PlayerUi.dp(context, 44));
        params.gravity = Gravity.TOP | Gravity.START;
        pill.setLayoutParams(params);
        addView(pill);
    }

    @Override
    public void onSessionChanged(VideoSession session) {
        if (session == null || session.tabId != host.activeTabId()) return;
        apply(session);
    }

    /** Called when the tab, the dashboard or the browser bounds changed. */
    void refresh() {
        apply(VideoSession.of(host.activeTabId()));
    }

    private void apply(VideoSession session) {
        View page = host.activePageView();
        boolean show = session != null && page != null
            && session.tabId == host.activeTabId()
            && session.hasVideo && session.visible
            && !session.pageFullscreen
            && session.pageWidth > 0 && page.getWidth() > 0
            && !host.browserBusy();

        handler.removeCallbacks(hideAfterPause);
        if (!show) {
            setVisible(false);
            return;
        }
        /* A paused page video gets a moment to be resumed before the toolbar
         * leaves it alone; a playing one keeps the controls. Comparing times
         * instead of re-posting on every pass is what makes the grace expire. */
        long now = SystemClock.uptimeMillis();
        if (session.playing) lastPlayingAt = now;
        long paused = now - lastPlayingAt;
        if (!session.playing && paused >= PAUSE_GRACE_MS) {
            setVisible(false);
            return;
        }
        if (!session.playing) {
            handler.postDelayed(hideAfterPause, Math.max(16, PAUSE_GRACE_MS - paused));
        }
        setVisible(true);
        playIcon.setIcon(session.playing ? "pause" : "play");
        place(session, page);
    }

    private void place(VideoSession session, View page) {
        float scaleX = page.getWidth() / (float) session.pageWidth;
        float scaleY = session.pageHeight > 0
            ? page.getHeight() / (float) session.pageHeight : scaleX;
        int width = pill.getWidth() > 0 ? pill.getWidth() : PlayerUi.dp(getContext(), 132);
        int height = pill.getHeight() > 0 ? pill.getHeight() : PlayerUi.dp(getContext(), 44);
        int margin = PlayerUi.dp(getContext(), 10);

        int x = page.getLeft() + Math.round(session.rectLeft * scaleX) + margin;
        int y = page.getTop() + Math.round(session.rectTop * scaleY) + margin;
        /* Never leave the page behind (a video can be wider than the viewport)
         * and never sit under the browser's own chrome. */
        int maxX = page.getLeft() + Math.max(0, page.getWidth() - width - margin);
        int maxY = page.getTop() + Math.max(0, page.getHeight() - height - margin);
        x = Math.max(page.getLeft() + margin, Math.min(x, maxX));
        y = Math.max(page.getTop() + margin, Math.min(y, maxY));
        pill.setX(x);
        pill.setY(y);
    }

    private void setVisible(boolean next) {
        if (next == visible) {
            if (next) pill.setVisibility(VISIBLE);
            return;
        }
        visible = next;
        pill.animate().cancel();
        if (next) {
            pill.setVisibility(VISIBLE);
            pill.animate().alpha(1f).setDuration(180).start();
        } else {
            pill.animate().alpha(0f).setDuration(140).withEndAction(() -> {
                if (!visible) pill.setVisibility(GONE);
            }).start();
        }
    }

    private void togglePlay() {
        VideoSession session = VideoSession.of(host.activeTabId());
        if (session == null) return;
        boolean wasPlaying = session.playing;
        playIcon.setIcon(wasPlaying ? "play" : "pause");
        session.command(wasPlaying ? "pause" : "play");
        handler.postDelayed(this::refresh, 450);
    }

    private void openFullscreen() {
        final VideoSession session = VideoSession.of(host.activeTabId());
        if (session == null) return;
        final int tabId = session.tabId;
        session.command("fullscreen");
        /* The page owns fullscreen: if its player refuses, say so instead of
         * leaving a button that looks broken. */
        handler.postDelayed(() -> {
            VideoSession now = VideoSession.of(tabId);
            if (now == null || !now.pageFullscreen) {
                host.toastMessage("This page does not allow fullscreen.");
            }
        }, 1400);
    }
}
