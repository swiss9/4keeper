package com.swiss9.fourkeeper;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Rational;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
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
 * window is destroyed or the app is minimized. Playback controls are our own
 * (black screen, one round play/pause button, a seek bar) instead of the
 * ExoPlayer controller, and a vertical swipe on the left half changes the
 * screen brightness while the right half changes the media volume.</p>
 */
public class VideoPlayerActivity extends Activity {

    public static final String EXTRA_URL = "video_url";
    public static final String EXTRA_KIND = "kind";

    private static final int AUTO_HIDE_MS = 3500;
    private static final String TAG = "VideoPlayer";

    private ExoPlayer player;
    private PlayerView playerView;
    private ProgressBar spinner;
    private FrameLayout root;
    private LinearLayout controls;
    private TextView playButton;
    private TextView hud;
    private TextView positionLabel;
    private TextView durationLabel;
    private SeekBar seekBar;
    private boolean bound;
    private boolean seeking;
    private String mediaUrl;

    private float brightness = 0.5f;
    private int volume = -1;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable hideControlsTask = () -> setControlsVisible(false);

    private final Player.Listener errorListener = new Player.Listener() {
        @Override
        public void onPlayerError(PlaybackException error) {
            showError(error);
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

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            if (playButton != null) {
                playButton.setText(isPlaying ? "\u23F8" : "\u25B6");
            }
            if (isPlaying) scheduleHide();
            else handler.removeCallbacks(hideControlsTask);
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            bound = true;
            /* The player is built by the service on first use: an init failure
             * here is the exact error the player screen must show. */
            try {
                attach(((MediaPlaybackService.LocalBinder) binder).getService().getPlayer());
            } catch (Exception error) {
                Log.e(TAG, "ExoPlayer init failed", error);
                Toast.makeText(VideoPlayerActivity.this,
                    "Player init failed: " + error, Toast.LENGTH_LONG).show();
                showError(null);
            }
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
        /* The ExoPlayer controller has its own buttons and eats the vertical
         * swipe; every control on this screen is ours. */
        playerView.setUseController(false);
        root.addView(playerView);

        spinner = new ProgressBar(this);
        int spinnerSize = dp(40);
        FrameLayout.LayoutParams spinnerParams =
            new FrameLayout.LayoutParams(spinnerSize, spinnerSize, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        spinnerParams.topMargin = dp(32);
        root.addView(spinner, spinnerParams);

        buildControls();
        root.setOnTouchListener(gestureListener);
        setContentView(root);

        WindowManager.LayoutParams window = getWindow().getAttributes();
        brightness = window.screenBrightness < 0 ? 0.5f : window.screenBrightness;

        AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audio != null) volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);

        Intent intent = getIntent();
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        if (url == null || url.isEmpty()) {
            finish();
            return;
        }
        mediaUrl = url;

        /* The player belongs to the service, so the service is what keeps the
         * audio alive; this activity only attaches to it. The URL travels with
         * the start request, so the service has its media item before it posts
         * the playback notification. */
        try {
            MediaPlaybackService.start(this, mediaUrl);
            bindService(new Intent(this, MediaPlaybackService.class), connection,
                Context.BIND_AUTO_CREATE);
        } catch (Exception error) {
            /* A background-start restriction lands here, not in the player. */
            Log.e(TAG, "Could not start the media service", error);
            Toast.makeText(this, "Media service failed: " + error, Toast.LENGTH_LONG).show();
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            updatePipParams(false);
        }
        handler.post(tick);
    }

    /* -- UI ------------------------------------------------------------- */

    private void buildControls() {
        /* Bottom bar: position, seek bar, duration. */
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), 0, dp(16), 0);

        positionLabel = new TextView(this);
        positionLabel.setTextColor(Color.WHITE);
        positionLabel.setTextSize(12f);
        positionLabel.setText("0:00");
        bar.addView(positionLabel);

        seekBar = new SeekBar(this);
        seekBar.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#59FFFFFF")));
        seekBar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        LinearLayout.LayoutParams seekParams =
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        seekParams.leftMargin = dp(12);
        seekParams.rightMargin = dp(12);
        bar.addView(seekBar, seekParams);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar barView, int progress, boolean fromUser) {
                if (fromUser && positionLabel != null) positionLabel.setText(formatTime(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar barView) {
                seeking = true;
                handler.removeCallbacks(hideControlsTask);
            }

            @Override
            public void onStopTrackingTouch(SeekBar barView) {
                seeking = false;
                if (player != null) player.seekTo(barView.getProgress());
                scheduleHide();
            }
        });

        durationLabel = new TextView(this);
        durationLabel.setTextColor(Color.WHITE);
        durationLabel.setTextSize(12f);
        durationLabel.setText("0:00");
        bar.addView(durationLabel);

        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackgroundColor(Color.parseColor("#99000000"));
        controls.setPadding(0, dp(8), 0, dp(12));
        controls.addView(bar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        FrameLayout.LayoutParams controlsParams = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        );
        root.addView(controls, controlsParams);

        /* One round button in the middle, the only control that has to be
         * reachable without looking. */
        playButton = new TextView(this);
        playButton.setText("\u25B6");
        playButton.setTextColor(Color.WHITE);
        playButton.setTextSize(28f);
        playButton.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.parseColor("#66000000"));
        playButton.setBackground(circle);
        playButton.setContentDescription("Play or pause");
        playButton.setOnClickListener(v -> {
            if (player == null) return;
            if (player.isPlaying()) {
                player.pause();
                setControlsVisible(true);
            } else {
                player.play();
                scheduleHide();
            }
        });
        FrameLayout.LayoutParams playParams = new FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER);
        root.addView(playButton, playParams);

        hud = new TextView(this);
        hud.setTextColor(Color.WHITE);
        hud.setTextSize(14f);
        hud.setGravity(Gravity.CENTER);
        hud.setPadding(dp(18), dp(8), dp(18), dp(8));
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(20));
        pill.setColor(Color.parseColor("#B3000000"));
        hud.setBackground(pill);
        hud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudParams =
            new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hudParams.topMargin = dp(88);
        root.addView(hud, hudParams);
    }

    private void setControlsVisible(boolean visible) {
        if (controls != null) controls.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (playButton != null) playButton.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) scheduleHide();
        else handler.removeCallbacks(hideControlsTask);
    }

    private void toggleControls() {
        boolean visible = controls != null && controls.getVisibility() == View.VISIBLE;
        setControlsVisible(!visible);
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideControlsTask);
        handler.postDelayed(hideControlsTask, AUTO_HIDE_MS);
    }

    /* Position is polled instead of listened to: Player.Listener.onEvents fires
     * per event and the bar only needs to move twice a second. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (player != null && seekBar != null && !seeking) {
                long duration = player.getDuration();
                long position = player.getCurrentPosition();
                if (duration > 0) {
                    seekBar.setMax((int) duration);
                    seekBar.setProgress((int) position);
                    if (durationLabel != null) durationLabel.setText(formatTime(duration));
                }
                if (positionLabel != null) positionLabel.setText(formatTime(position));
            }
            handler.postDelayed(this, 500);
        }
    };

    /** Swipe up/down on the left half for brightness, the right half for volume. */
    private final View.OnTouchListener gestureListener = new View.OnTouchListener() {
        private float startX;
        private float lastY;
        private int mode; // 0 = undecided, 1 = brightness, 2 = volume

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = event.getX();
                    lastY = event.getY();
                    mode = 0;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = lastY - event.getY(); // positive: finger went up
                    lastY = event.getY();
                    if (mode == 0 && Math.abs(dy) > dp(4)) {
                        mode = startX < view.getWidth() / 2f ? 1 : 2;
                    }
                    if (mode == 1) adjustBrightness(dy / view.getHeight() * 1.5f);
                    else if (mode == 2) adjustVolume(dy / view.getHeight() * 1.5f);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (mode != 0) hud.setVisibility(View.GONE);
                    else if (Math.abs(event.getX() - startX) < dp(12)) toggleControls();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    hud.setVisibility(View.GONE);
                    return true;
                default:
                    return false;
            }
        }
    };

    private void adjustBrightness(float delta) {
        brightness = Math.max(0.02f, Math.min(1f, brightness + delta));
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.screenBrightness = brightness;
        getWindow().setAttributes(params);
        showHud("Brightness " + Math.round(brightness * 100) + "%");
    }

    private void adjustVolume(float delta) {
        AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return;
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        if (volume < 0) volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        volume = Math.max(0, Math.min(max, Math.round(volume + delta * max)));
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0);
        showHud("Volume " + Math.round(max == 0 ? 0 : volume * 100f / max) + "%");
    }

    private void showHud(String text) {
        if (hud == null) return;
        hud.setText(text);
        hud.setVisibility(View.VISIBLE);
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
        String current = player.getCurrentMediaItem() == null
            ? ""
            : String.valueOf(player.getCurrentMediaItem().mediaId);
        if (!mediaUrl.equals(current)) {
            player.stop();
            player.setMediaItem(MediaItem.fromUri(mediaUrl));
            player.prepare();
        } else if (player.getPlaybackState() == Player.STATE_ENDED) {
            /* The same media that already finished: play() alone does nothing on
             * an ended player, it has to be rewound first. */
            player.seekTo(0);
        }
        player.setPlayWhenReady(true);
        spinner.setVisibility(player.getPlaybackState() == Player.STATE_READY ? View.GONE : View.VISIBLE);
        if (playButton != null) playButton.setText(player.isPlaying() ? "\u23F8" : "\u25B6");
        scheduleHide();
    }

    /* singleTask re-uses this instance, so a second Play tap arrives here. The
     * same URL is not a no-op: the video may have ended, which dropped the
     * notification and stopped the service, so both are armed again. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        if (url == null || url.isEmpty()) return;
        mediaUrl = url;
        try {
            MediaPlaybackService.start(this, mediaUrl);
        } catch (Exception error) {
            Log.e(TAG, "Could not restart the media service", error);
        }
        if (player != null) attach(player);
    }

    private void showError(PlaybackException error) {
        if (root == null || isFinishing()) return;
        if (spinner != null) spinner.setVisibility(View.GONE);
        if (controls != null) controls.setVisibility(View.GONE);
        if (playButton != null) playButton.setVisibility(View.GONE);
        /* The exact reason: a dead URL and an unsupported codec both end as a
         * black screen otherwise, with nothing to act on. */
        String reason = error == null
            ? "unknown error"
            : error.getErrorCodeName()
                + (error.getMessage() == null ? "" : ": " + error.getMessage());
        Log.e(TAG, "Player error: " + reason, error);
        Toast.makeText(this, "Source error: " + reason, Toast.LENGTH_LONG).show();
        TextView message = new TextView(this);
        message.setText("Could not play this source.\n" + reason);
        message.setTextColor(Color.parseColor("#a1a1aa"));
        message.setTextSize(14f);
        message.setGravity(Gravity.CENTER);
        message.setPadding(48, 48, 48, 48);
        root.addView(message, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
    }

    private static String formatTime(long millis) {
        if (millis < 0) millis = 0;
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        if (hours > 0) {
            return hours + ":" + String.format("%02d", minutes % 60) + ":" + String.format("%02d", seconds % 60);
        }
        return minutes + ":" + String.format("%02d", seconds % 60);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    /* ------------------------------------------------------------------ PiP */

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
        if (isInPictureInPictureMode) {
            setControlsVisible(false);
            if (spinner != null) spinner.setVisibility(View.GONE);
            if (hud != null) hud.setVisibility(View.GONE);
        } else {
            setControlsVisible(true);
        }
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
        handler.removeCallbacksAndMessages(null);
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
