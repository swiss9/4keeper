package com.swiss9.fourkeeper;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Layer A: the one playback session per tab that both player layers read.
 *
 * <p>Nothing here decides what to draw. The page agent reports what its own
 * player is doing; {@link InlineVideoToolbar} and {@link FullscreenVideoPlayer}
 * each keep their own visibility and take what they need. The page stays the
 * owner of playback, so no second engine exists.
 */
public final class VideoSession {

    /** Sends one script to the tab's WebView; the plugin owns the tabs. */
    public interface CommandSink {
        void send(int tabId, String script);
    }

    public interface Observer {
        /** Main thread only, and only when a field that affects layout changed. */
        void onSessionChanged(VideoSession session);
    }

    private static final String TAG = "4Keeper";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Integer, VideoSession> SESSIONS = new HashMap<>();
    private static final List<Observer> OBSERVERS = new ArrayList<>();
    private static volatile CommandSink commandSink;

    public final int tabId;

    public boolean hasVideo;
    public boolean playing;
    public boolean ended;
    /** The video is on screen, in a player the user is actually watching. */
    public boolean visible;
    public boolean pageFullscreen;
    public boolean muted;
    public String title = "";
    public double positionMs;
    public double durationMs;
    public double rate = 1;
    public double volume = 1;
    public int videoWidth;
    public int videoHeight;
    /** The video's box in CSS pixels, clamped to the viewport by the page. */
    public float rectLeft;
    public float rectTop;
    public float rectWidth;
    public float rectHeight;
    public int pageWidth;
    public int pageHeight;
    public long updatedAt;

    /** Layout-relevant fields only: position changes twice a second and must
     * not relayout the toolbar. */
    private String signature = "";

    private VideoSession(int tabId) {
        this.tabId = tabId;
    }

    public static void setCommandSink(CommandSink sink) {
        commandSink = sink;
    }

    /** Main thread only. Returns null for a tab that never reported. */
    public static VideoSession of(int tabId) {
        return SESSIONS.get(tabId);
    }

    public static void addObserver(Observer observer) {
        if (observer != null && !OBSERVERS.contains(observer)) OBSERVERS.add(observer);
    }

    public static void removeObserver(Observer observer) {
        OBSERVERS.remove(observer);
    }

    /** Called from the JavaScript bridge thread. */
    public static void update(final int tabId, final JSONObject json) {
        if (json == null) return;
        MAIN.post(() -> apply(tabId, json));
    }

    private static void apply(int tabId, JSONObject json) {
        VideoSession session = SESSIONS.get(tabId);
        if (session == null) {
            session = new VideoSession(tabId);
            SESSIONS.put(tabId, session);
        }
        session.hasVideo = json.optBoolean("hasVideo", false);
        session.playing = json.optBoolean("playing", false);
        session.ended = json.optBoolean("ended", false);
        session.visible = json.optBoolean("visible", false);
        session.pageFullscreen = json.optBoolean("fullscreen", false);
        session.muted = json.optBoolean("muted", false);
        session.title = json.optString("title", session.title);
        session.positionMs = json.optDouble("pos", session.positionMs);
        session.durationMs = json.optDouble("dur", session.durationMs);
        session.rate = json.optDouble("rate", 1);
        session.volume = json.optDouble("volume", 1);
        session.videoWidth = json.optInt("vw", 0);
        session.videoHeight = json.optInt("vh", 0);
        session.rectLeft = (float) json.optDouble("l", 0);
        session.rectTop = (float) json.optDouble("t", 0);
        session.rectWidth = (float) json.optDouble("w", 0);
        session.rectHeight = (float) json.optDouble("h", 0);
        session.pageWidth = json.optInt("pw", 0);
        session.pageHeight = json.optInt("ph", 0);
        session.updatedAt = System.currentTimeMillis();

        String next = session.signature();
        if (!next.equals(session.signature)) {
            session.signature = next;
            dispatch(session);
        }
    }

    private String signature() {
        return hasVideo + "/" + playing + "/" + visible + "/" + pageFullscreen + "/" + muted
            + "/" + title + "/" + videoWidth + "x" + videoHeight
            + "/" + (int) rectLeft + "," + (int) rectTop
            + "," + (int) rectWidth + "," + (int) rectHeight
            + "/" + pageWidth + "x" + pageHeight;
    }

    /** A closed tab must not keep the toolbar or PiP alive. */
    public static void remove(final int tabId) {
        MAIN.post(() -> {
            VideoSession session = SESSIONS.remove(tabId);
            if (session == null) return;
            session.hasVideo = false;
            session.playing = false;
            session.visible = false;
            session.pageFullscreen = false;
            dispatch(session);
        });
    }

    /** The activity is going away: forget everything, notify once. */
    public static void release() {
        MAIN.post(() -> {
            List<VideoSession> gone = new ArrayList<>(SESSIONS.values());
            SESSIONS.clear();
            for (VideoSession session : gone) {
                session.hasVideo = false;
                session.playing = false;
                session.visible = false;
                dispatch(session);
            }
        });
    }

    /** Re-announce a tab's session, even when no field changed: switching tabs
     * must move PiP and the notification to the tab that is now on screen. */
    public static void announce(final int tabId) {
        MAIN.post(() -> {
            VideoSession session = SESSIONS.get(tabId);
            if (session != null) dispatch(session);
        });
    }

    private static void dispatch(VideoSession session) {
        for (Observer observer : new ArrayList<>(OBSERVERS)) {
            try {
                observer.onSessionChanged(session);
            } catch (Exception error) {
                /* A broken layer must never take the other one down. */
                Log.w(TAG, "Session observer failed", error);
            }
        }
    }

    /** True while a page player is actually producing sound. */
    public boolean watching() {
        return hasVideo && playing && visible;
    }

    public void command(String op) {
        command(op, "");
    }

    /** Asks the page's own player to do something. Thread-safe. */
    public void command(String op, String arg) {
        final CommandSink sink = commandSink;
        if (sink == null || op == null) return;
        final String script = "(function(){try{var s=window.__4KSession;if(s)s.cmd("
            + JSONObject.quote(op) + "," + JSONObject.quote(arg == null ? "" : arg)
            + ");}catch(e){}})()";
        sink.send(tabId, script);
    }
}
