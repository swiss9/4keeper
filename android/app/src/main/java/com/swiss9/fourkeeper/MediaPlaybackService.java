package com.swiss9.fourkeeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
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
import android.support.v4.media.session.MediaSessionCompat;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;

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

    private static final String CHANNEL_ID = "media_playback";
    private static final int NOTIFICATION_ID = 4104;
    private static final String TAG = "MediaService";

    private final LocalBinder binder = new LocalBinder();
    private ExoPlayer player;
    private MediaSession session;
    /* Web mode: no player here at all, only a session that drives the page. */
    private boolean webMode;
    private MediaSessionCompat webSession;

    /** Starts (or refreshes) the foreground notification for a page video. */
    public static void startWeb(Context context) {
        Intent intent = new Intent(context, MediaPlaybackService.class);
        intent.setAction(ACTION_WEB_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (Exception e) {
            Log.e(TAG, "Could not start the web playback service", e);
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
        if (ACTION_WEB_START.equals(action)) {
            /* No player and no media item to prepare, so the notification is the
             * only thing the 5s foreground deadline waits for. */
            webMode = true;
            buildWebSession();
            goForeground();
            return START_STICKY;
        }
        if (ACTION_WEB_TOGGLE.equals(action)) {
            EmbeddedWebViewPlugin.webMediaCommand("toggle");
            return START_STICKY;
        }
        if (ACTION_WEB_END.equals(action)) {
            if (!webMode) return START_STICKY;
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
        ExoPlayer active;
        try {
            active = getPlayer();
            if (url != null && !url.isEmpty() && !url.equals(currentMediaId(active))) {
                active.setMediaItem(MediaItem.fromUri(url));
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
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Exception e) {
            Log.e(TAG, "Could not drop the foreground notification", e);
        }
    }

    private void goForeground() {
        Notification notification = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            /* Denied POST_NOTIFICATIONS on 13+, or a background start: the
             * service then cannot stay alive and the audio dies with the app. */
            Log.e(TAG, "Foreground Failed", e);
            new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(getApplicationContext(),
                    "Background audio failed to start.", Toast.LENGTH_LONG).show());
        }
    }

    private Notification buildNotification() {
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
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(webMode ? "Playing in browser" : "Playing")
            .setContentText(webMode ? "4Keeper is playing this page" : "4Keeper is playing media")
            .setContentIntent(openApp())
            .setOngoing(true)
            .setSilent(true)
            .setStyle(mediaStyle())
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);
        /* The compact view shows the first action, so play/pause goes in front
         * of Stop when the page owns the sound. */
        if (webMode) builder.addAction(android.R.drawable.ic_media_pause, "Play/Pause", toggleWebPlayback());
        /* Without Stop the player can keep audio going with no way to end it once
         * the video window is gone. */
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPlayback());
        return builder.build();
    }

    /* No ExoPlayer in web mode: the session's play/pause go to the page. */
    private void buildWebSession() {
        if (webSession != null) return;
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
