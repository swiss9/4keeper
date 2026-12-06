package com.swiss9.fourkeeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;
/* The compat session lives in androidx.media's bundled legacy package, which is
 * also the token type MediaStyle.setMediaSession() takes. */
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;

import java.util.Locale;

/**
 * Owns the ExoPlayer that {@link VideoPlayerActivity} displays and keeps it
 * running in the foreground, so audio continues after the activity is destroyed
 * or the app is minimized.
 *
 * <p>The player belongs to this service: an activity binds, calls
 * {@link #getPlayer()} and attaches its surface. Releasing the window therefore
 * no longer stops playback, and the MediaSession stays published.</p>
 */
public class MediaPlaybackService extends Service {

    /** Notification action: stops playback and drops the notification. */
    public static final String ACTION_STOP = "com.swiss9.fourkeeper.STOP_PLAYBACK";

    /** A page video is playing: the WebView's own player owns the sound. */
    public static final String ACTION_WEB_START = "com.swiss9.fourkeeper.WEB_START";
    public static final String ACTION_WEB_END = "com.swiss9.fourkeeper.WEB_END";
    public static final String ACTION_WEB_TOGGLE = "com.swiss9.fourkeeper.WEB_TOGGLE";

    /** The media a start request is for, so the item exists before the notification. */
    public static final String EXTRA_URL = "media_url";
    /** What to call it in the notification and on the lock screen. */
    public static final String EXTRA_TITLE = "media_title";

    private static final String CHANNEL_ID = "media_playback";
    private static final int NOTIFICATION_ID = 4104;
    private static final String TAG = "MediaService";

    private final LocalBinder binder = new LocalBinder();
    private ExoPlayer player;
    private MediaSession session;
    /* Web mode: no player here at all, only a session that drives the page. */
    private boolean webMode;
    private MediaSessionCompat webSession;
    /* What the page last told us: the notification shows the video's name, its
     * clock and a progress bar, and none of that exists natively. */
    private volatile String webTitle = "";
    private volatile long webPositionMs;
    private volatile long webDurationMs;
    private volatile boolean webPlaying;
    private volatile long lastNotifySecond;

    private volatile boolean foregrounded;

    /* The one live service, so the page bridge can push progress without a bind. */
    private static volatile MediaPlaybackService current;

    /** Starts (or refreshes) the foreground notification for a page video. */
    public static void startWeb(Context context, String title) {
        Intent intent = new Intent(context, MediaPlaybackService.class);
        intent.setAction(ACTION_WEB_START);
        intent.putExtra(EXTRA_TITLE, title == null ? "" : title);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (Exception e) {
            Log.e(TAG, "Could not start the web playback service", e);
        }
    }

    /**
     * Position, duration and title of the page's own player, sent about once a
     * second while it plays. Called from the WebView's JS thread, so it only
     * touches fields and re-posts the notification; it never binds or blocks.
     */
    public static void updateWebProgress(String title, long positionMs, long durationMs,
                                         boolean playing) {
        MediaPlaybackService service = current;
        if (service == null || !service.webMode) return;
        if (title != null && !title.trim().isEmpty()) service.webTitle = title.trim();
        service.webPositionMs = Math.max(0L, positionMs);
        service.webDurationMs = Math.max(0L, durationMs);
        service.webPlaying = playing;
        long second = System.currentTimeMillis() / 1000L;
        /* One post per second: the clock only changes that often, and a busy
         * page can report every frame. */
        if (!playing || second == service.lastNotifySecond) return;
        service.lastNotifySecond = second;
        service.setWebMetadata();
        service.refreshNotification();
    }

    private void refreshNotification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return;
        try {
            manager.notify(NOTIFICATION_ID, buildNotification());
        } catch (Exception e) {
            Log.w(TAG, "Could not update the playback notification", e);
        }
    }

    /** The page stopped its own video: drop the notification with it. */
    public static void stopWeb(Context context) {
        Intent intent = new Intent(context, MediaPlaybackService.class);
        intent.setAction(ACTION_WEB_END);
        try {
            context.startService(intent);
        } catch (Exception e) {
            Log.e(TAG, "Could not end the web playback service", e);
        }
    }

    /** Hands a bound activity the service, and with it the player. */
    public class LocalBinder extends Binder {
        public MediaPlaybackService getService() {
            return MediaPlaybackService.this;
        }
    }

    /** The single player this service owns, created on first use. */
    public ExoPlayer getPlayer() {
        if (player == null) {
            /* Application context: the player must not hold the activity that
             * happened to start it. */
            /* A browser user agent: CDNs that reject unknown clients answer 403
             * to ExoPlayer's own UA, which then looks like "format not
             * supported" in the player. */
            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                .setAllowCrossProtocolRedirects(true);
            player = new ExoPlayer.Builder(
                getApplicationContext(),
                new DefaultMediaSourceFactory(getApplicationContext())
                    .setDataSourceFactory(new DefaultDataSource.Factory(getApplicationContext(), http))
            ).build();
            player.setAudioAttributes(
                new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* true: the player takes audio focus itself, so a call or another
                 * player pauses it instead of the two mixing. */
                true
            );
            /* Keep decoding with the screen off (needs WAKE_LOCK) and pause when
             * headphones are pulled out instead of blasting the speaker. */
            player.setWakeMode(C.WAKE_MODE_LOCAL);
            player.setHandleAudioBecomingNoisy(true);
            player.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int state) {
                    /* Nothing left to play: drop the notification. The player
                     * itself is released in onDestroy(), which only runs once
                     * no activity is bound to it. */
                    if (state == Player.STATE_ENDED) {
                        stopForegroundNow();
                        stopSelf();
                    }
                }
            });
        }
        return player;
    }

    /** The media id the player is on, or "" when it holds nothing yet. */
    private static String currentMediaId(ExoPlayer player) {
        MediaItem item = player.getCurrentMediaItem();
        return item == null ? "" : String.valueOf(item.mediaId);
    }

    /** Starts or refreshes the foreground service for one media URL. */
    public static void start(Context context, String url) {
        Intent intent = new Intent(context, MediaPlaybackService.class);
        intent.putExtra(EXTRA_URL, url);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception e) {
            Log.e(TAG, "Could not start the playback service", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        /* A toggle, stop or end can be the first command a startForegroundService()
         * delivers. Returning without startForeground() is what lets Android kill
         * the app later with ForegroundServiceDidNotStartInTimeException, so
         * satisfy that contract before acting on them. */
        if (!foregrounded && (ACTION_WEB_TOGGLE.equals(action) || ACTION_WEB_END.equals(action)
            || ACTION_STOP.equals(action))) {
            goForeground();
        }
        if (ACTION_WEB_START.equals(action)) {
            /* No player and no media item to prepare, so the notification is the
             * only thing the 5s foreground deadline waits for. */
            webMode = true;
            String title = intent.getStringExtra(EXTRA_TITLE);
            if (title != null && !title.trim().isEmpty()) webTitle = title.trim();
            buildWebSession();
            goForeground();
            return START_STICKY;
        }
        if (ACTION_WEB_TOGGLE.equals(action)) {
            EmbeddedWebViewPlugin.webMediaCommand("toggle");
            return START_STICKY;
        }
        if (ACTION_WEB_END.equals(action)) {
            if (!webMode) {
                /* Started only to be told there is nothing to end: do not
                 * linger as an idle started service. */
                stopSelf();
                return START_STICKY;
            }
            webMode = false;
            releaseWebSession();
            stopForegroundNow();
            stopSelf();
            return START_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            if (webMode) EmbeddedWebViewPlugin.webMediaCommand("pause");
            if (player != null) player.pause();
            stopForegroundNow();
            stopSelf();
            return START_STICKY;
        }
        /* Android kills a foreground service that has not called startForeground()
         * within ~5s of startForegroundService(), but a mediaPlayback notification
         * for a player with no media item is the 0:00 that never starts. So the
         * item goes in first, then the session, then the notification. */
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        String title = intent == null ? null : intent.getStringExtra(EXTRA_TITLE);
        ExoPlayer active;
        try {
            active = getPlayer();
            if (url != null && !url.isEmpty() && !url.equals(currentMediaId(active))) {
                /* The title rides in the item, which is what the session and the
                 * notification read: a bare URL shows up as an empty player. */
                active.setMediaItem(new MediaItem.Builder()
                    .setUri(url)
                    .setMediaId(url)
                    .setMediaMetadata(new MediaMetadata.Builder()
                        .setTitle(nativeTitle(url, title))
                        .setArtist("4Keeper")
                        .build())
                    .build());
                active.prepare();
            }
        } catch (Exception error) {
            /* No player means no notification to post: stop now rather than let
             * the 5s deadline kill the app. */
            Log.e(TAG, "Could not prepare the player", error);
            stopSelf();
            return START_STICKY;
        }
        if (session == null) {
            try {
                session = new MediaSession.Builder(this, active)
                    .setSessionActivity(openApp())
                    .setCallback(new MediaSession.Callback() {
                        /* The default callback already accepts every controller
                         * with the default commands; this logs the connection so
                         * a missing lock-screen control is visible in logcat. */
                        @Override
                        public void onPostConnect(MediaSession mediaSession, MediaSession.ControllerInfo controller) {
                            Log.d(TAG, "Media controller connected: " + controller.getPackageName());
                        }
                    })
                    .build();
            } catch (Exception e) {
                /* No session is still better than no service: the audio keeps
                 * playing, only the lock-screen controls are missing. */
                Log.e(TAG, "Could not build the media session", e);
            }
        }
        /* The session token is what gives the notification its lock-screen controls. */
        goForeground();
        return START_STICKY;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        current = this;
    }

    /* Swiping the app away must not end the audio: the notification is the only
     * handle left, so the foreground notification is re-posted. */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        goForeground();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        if (current == this) current = null;
        releaseWebSession();
        if (session != null) {
            try {
                session.release();
            } catch (Exception e) {
                Log.e(TAG, "Could not release the media session", e);
            }
            session = null;
        }
        if (player != null) {
            try {
                player.release();
            } catch (Exception e) {
                Log.e(TAG, "Could not release the player", e);
            }
            player = null;
        }
        super.onDestroy();
    }

    private void stopForegroundNow() {
        foregrounded = false;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Exception e) {
            Log.e(TAG, "Could not drop the foreground notification", e);
        }
    }

    private void goForeground() {
        if (postForeground(buildNotificationSafe())) return;
        /* The styled notification was refused: a plain one still satisfies the
         * foreground contract, and missing it kills the whole app later. */
        if (postForeground(plainNotification())) return;
        new Handler(Looper.getMainLooper()).post(() ->
            Toast.makeText(getApplicationContext(),
                "Background audio failed to start.", Toast.LENGTH_LONG).show());
    }

    private boolean postForeground(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            foregrounded = true;
            return true;
        } catch (Exception error) {
            /* Denied POST_NOTIFICATIONS on 13+, or a background start: the
             * service then cannot stay alive and the audio dies with the app. */
            foregrounded = false;
            Log.e(TAG, "Foreground Failed", error);
            return false;
        }
    }

    private Notification buildNotificationSafe() {
        try {
            return buildNotification();
        } catch (Exception error) {
            Log.e(TAG, "Could not build the playback notification", error);
            return plainNotification();
        }
    }

    private Notification plainNotification() {
        ensureChannel();
        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("4Keeper")
            .setContentText("Playback")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build();
    }

    private void ensureChannel() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
            /* A channel the user blocked stays blocked (createNotificationChannel
             * cannot re-enable it), so say it in logcat instead of looking dead. */
            NotificationChannel live = manager.getNotificationChannel(CHANNEL_ID);
            if (live != null && live.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                Log.w(TAG, "Notification channel " + CHANNEL_ID + " is blocked in system settings");
            }
        }
    }

    private Notification buildNotification() {
        ensureChannel();
        String title;
        String text;
        if (webMode) {
            title = webTitle.isEmpty() ? "Playing in browser" : webTitle;
            text = webDurationMs > 0
                ? (webPlaying ? "Playing" : "Paused") + "  " + clock(webPositionMs)
                    + " / " + clock(webDurationMs)
                : "4Keeper is playing this page";
        } else {
            MediaItem item = player == null ? null : player.getCurrentMediaItem();
            CharSequence name = item == null ? null : item.mediaMetadata.title;
            title = name == null || name.length() == 0 ? "Playing" : name.toString();
            text = "4Keeper is playing media";
        }
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setSilent(true)
            .setStyle(mediaStyle())
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);
        /* A page video has a clock, so the bar shows where it is; the native
         * player's own progress is not read from this thread. */
        if (webMode && webDurationMs > 0) {
            int permille = (int) Math.min(1000L, webPositionMs * 1000L / webDurationMs);
            builder.setProgress(1000, permille, false).setShowWhen(false);
        }
        /* The compact view shows the first action, so play/pause goes in front
         * of Stop when the page owns the sound. */
        if (webMode) builder.addAction(android.R.drawable.ic_media_pause, "Play/Pause", toggleWebPlayback());
        /* Without Stop the player can keep audio going with no way to end it once
         * the video window is gone. */
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPlayback());
        return builder.build();
    }

    /* "1:05": the notification clock. */
    private static String clock(long ms) {
        long total = Math.max(0L, ms) / 1000L;
        long hours = total / 3600L;
        long minutes = (total % 3600L) / 60L;
        long seconds = total % 60L;
        return hours > 0
            ? String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            : String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    /* The native player is handed a stream URL, not a page title, so its own
     * file name is the best name available for the session. */
    private static String nativeTitle(String url, String title) {
        if (title != null && !title.trim().isEmpty()) return title.trim();
        String last = Uri.parse(url == null ? "" : url).getLastPathSegment();
        return last == null || last.isEmpty() ? "4Keeper" : last;
    }

    /* What the lock screen and Bluetooth controls read: a session with no
     * metadata shows as an anonymous "playing" line. */
    private void setWebMetadata() {
        if (webSession == null) return;
        try {
            webSession.setMetadata(new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE,
                    webTitle.isEmpty() ? "4Keeper" : webTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "4Keeper")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, webDurationMs)
                .build());
        } catch (Exception e) {
            Log.w(TAG, "Could not update the web session metadata", e);
        }
    }

    /* No ExoPlayer in web mode: the session's play/pause go to the page. */
    private void buildWebSession() {
        if (webSession == null) {
            try {
                webSession = new MediaSessionCompat(this, "4KeeperWeb");
                webSession.setCallback(new MediaSessionCompat.Callback() {
                    @Override
                    public void onPlay() {
                        EmbeddedWebViewPlugin.webMediaCommand("play");
                    }

                    @Override
                    public void onPause() {
                        EmbeddedWebViewPlugin.webMediaCommand("pause");
                    }

                    @Override
                    public void onStop() {
                        EmbeddedWebViewPlugin.webMediaCommand("pause");
                    }
                });
                webSession.setActive(true);
            } catch (Exception e) {
                Log.e(TAG, "Could not build the web media session", e);
            }
        }
        setWebMetadata();
    }

    private void releaseWebSession() {
        if (webSession == null) return;
        try {
            webSession.setActive(false);
            webSession.release();
        } catch (Exception e) {
            Log.e(TAG, "Could not release the web media session", e);
        }
        webSession = null;
    }

    /* MediaStyle is what makes Android treat the foreground service as a media
     * session: without it the notification is not a media control and playback
     * is torn down as soon as the app leaves the foreground. */
    private MediaStyle mediaStyle() {
        MediaStyle style = new MediaStyle().setShowActionsInCompactView(0);
        try {
            if (webMode && webSession != null) style.setMediaSession(webSession.getSessionToken());
            else if (session != null) style.setMediaSession(session.getSessionCompatToken());
        } catch (Exception e) {
            /* No token only costs the lock-screen controls. */
            Log.e(TAG, "Could not attach the media session to the notification", e);
        }
        return style;
    }

    /* Back to the player that owns this sound, or to the app when the player
     * holds nothing: a player activity with no URL is a black screen. */
    private PendingIntent openApp() {
        String url = player == null ? "" : currentMediaId(player);
        Intent intent;
        if (url.startsWith("http")) {
            intent = new Intent(this, VideoPlayerActivity.class);
            intent.putExtra(VideoPlayerActivity.EXTRA_URL, url);
        } else {
            intent = new Intent(this, MainActivity.class);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, intent, flags);
    }

    private PendingIntent stopPlayback() {
        Intent intent = new Intent(this, MediaPlaybackService.class);
        intent.setAction(ACTION_STOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, 1, intent, flags);
    }

    private PendingIntent toggleWebPlayback() {
        Intent intent = new Intent(this, MediaPlaybackService.class);
        intent.setAction(ACTION_WEB_TOGGLE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, 2, intent, flags);
    }
}
