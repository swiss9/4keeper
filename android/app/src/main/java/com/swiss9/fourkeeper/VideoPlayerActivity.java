package com.swiss9.fourkeeper;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

/**
 * Full-screen ExoPlayer surface opened from the in-page media sniffer.
 *
 * <p>The player itself lives in {@link MediaPlaybackService}: this activity binds
 * to it and attaches its {@link PlayerView}, so the audio keeps going when the
 * window is destroyed or the app is minimized. Entering picture-in-picture is
 * still automatic.</p>
 */
public class VideoPlayerActivity extends Activity {

    public static final String EXTRA_URL = "video_url";
    public static final String EXTRA_KIND = "kind";

    private ExoPlayer player;
    private PlayerView playerView;
    private ProgressBar spinner;
    private FrameLayout root;
    private boolean bound;
    private String mediaUrl;

    private final Player.Listener errorListener = new Player.Listener() {
        @Override
        public void onPlayerError(PlaybackException error) {
            showError();
        }
    };

    /* The surface is black until the first frame: progress shows while the
     * player is not READY, and again whenever it re-buffers. */
    private final Player.Listener uiListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (spinner != null) {
                spinner.setVisibility(state == Player.STATE_READY ? View.GONE : View.VISIBLE);
            }
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            bound = true;
            attach(((MediaPlaybackService.LocalBinder) binder).getService().getPlayer());
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        playerView = new PlayerView(this);
        playerView.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        root.addView(playerView);
        spinner = new ProgressBar(this);
        int spinnerSize = Math.round(40 * getResources().getDisplayMetrics().density);
        root.addView(spinner, new FrameLayout.LayoutParams(spinnerSize, spinnerSize, Gravity.CENTER));
        setContentView(root);

        Intent intent = getIntent();
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        if (url == null || url.isEmpty()) {
            finish();
            return;
        }
        mediaUrl = url;

        /* The player belongs to the service, so the service is what keeps the
         * audio alive; this activity only attaches to it. */
        MediaPlaybackService.start(this);
        try {
            bindService(new Intent(this, MediaPlaybackService.class), connection,
                Context.BIND_AUTO_CREATE);
        } catch (Exception ignored) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            updatePipParams(false);
        }
    }

    /* Attaches the service-owned player. Re-attaching to the same media keeps
     * its position instead of restarting the video. */
    private void attach(ExoPlayer servicePlayer) {
        if (servicePlayer == null || isFinishing() || isDestroyed()) return;
        player = servicePlayer;
        playerView.setPlayer(player);
        /* attach() also runs from onNewIntent, so the listeners are replaced
         * instead of piling up. */
        player.removeListener(errorListener);
        player.removeListener(uiListener);
        player.addListener(errorListener);
        player.addListener(uiListener);
        spinner.setVisibility(View.VISIBLE);
        MediaItem current = player.getCurrentMediaItem();
        if (current == null || !mediaUrl.equals(current.mediaId)) {
            player.stop();
            player.setMediaItem(MediaItem.fromUri(mediaUrl));
            player.prepare();
        }
        player.setPlayWhenReady(true);
    }

    /* singleTask re-uses this instance, so a second Play tap arrived here as a
     * no-op: mediaUrl never changed and attach() was never called again. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        if (url == null || url.isEmpty() || url.equals(mediaUrl)) return;
        mediaUrl = url;
        if (player != null) attach(player);
    }

    private void showError() {
        if (root == null || isFinishing()) return;
        if (spinner != null) spinner.setVisibility(View.GONE);
        Toast.makeText(this, "Format not supported. Try downloading instead.", Toast.LENGTH_LONG).show();
        TextView message = new TextView(this);
        message.setText("Format not supported.\nTry downloading it instead.");
        message.setTextColor(Color.parseColor("#a1a1aa"));
        message.setTextSize(14f);
        message.setGravity(Gravity.CENTER);
        message.setPadding(48, 48, 48, 48);
        root.addView(message, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
    }

    /* The PiP window keeps the video's own aspect ratio, clamped to the range
     * Android accepts, and auto-enter is set on S+ so Home shrinks it. */
    private void updatePipParams(boolean autoEnter) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            setPictureInPictureParams(buildPipParams(autoEnter));
        } catch (Exception ignored) {
        }
    }

    private PictureInPictureParams buildPipParams(boolean autoEnter) {
        PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder();
        builder.setAspectRatio(pipRatio());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter);
        }
        return builder.build();
    }

    private Rational pipRatio() {
        int width = player == null ? 0 : player.getVideoSize().width;
        int height = player == null ? 0 : player.getVideoSize().height;
        if (width <= 0 || height <= 0) return new Rational(16, 9);
        if (width > height * 2.39f) width = Math.round(height * 2.39f);
        if (height > width * 2.39f) height = Math.round(width * 2.39f);
        return new Rational(Math.max(1, width), Math.max(1, height));
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isInPictureInPictureMode()) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                updatePipParams(true);
            } else {
                updatePipParams(false);
                enterPictureInPictureMode();
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (playerView != null) playerView.setUseController(!isInPictureInPictureMode);
    }

    @Override
    protected void onPause() {
        super.onPause();
        /* Auto-enter must be armed before the activity leaves the foreground. */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isFinishing()) {
            updatePipParams(true);
        }
    }

    /* Back closes the player window only. The service was started with
     * startService(), so it outlives this activity and the audio keeps going
     * while the tab the user came from is already underneath. */
    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    protected void onDestroy() {
        /* Detach the surface but never release the player here: the service
         * owns it and keeps playing. */
        if (player != null) {
            player.removeListener(errorListener);
            player.removeListener(uiListener);
            player = null;
        }
        if (playerView != null) {
            playerView.setPlayer(null);
        }
        if (bound) {
            try {
                unbindService(connection);
            } catch (Exception ignored) {
            }
            bound = false;
        }
        /* Unbind only: the service was started, not just bound, so it survives
         * this activity and keeps the player (and the audio) alive. Stopping it
         * is the notification's Stop action or the end of the media. */
        super.onDestroy();
    }
}
