package com.swiss9.fourkeeper;

import android.Manifest;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Rational;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.splashscreen.SplashScreen;

import com.getcapacitor.BridgeActivity;

import java.io.File;

public class MainActivity extends BridgeActivity {

    private static final String TAG = "4Keeper";
    private static final String PUBLIC_FOLDER = "4Keeper";

    /** Set by the page's own player through the browser plugin: a video is
     * playing, so leaving the app goes to PiP instead of the home screen. */
    public static volatile boolean webVideoPlaying;

    /** The size the page's player reported, for the PiP window's shape. */
    public static volatile int webVideoWidth;
    public static volatile int webVideoHeight;

    /** PiP and the background notification follow the shared session: the page
     * player is the only source of truth, and it reports to one place. */
    private final VideoSession.Observer sessionObserver = session -> {
        if (session == null || session.tabId != EmbeddedWebViewPlugin.activeTabIdOf()) return;
        webVideoWidth = session.videoWidth;
        webVideoHeight = session.videoHeight;
        boolean playing = session.hasVideo && session.playing;
        if (playing == webVideoPlaying) return;
        webVideoPlaying = playing;
        if (playing) MediaPlaybackService.startWeb(this, session.title);
        else MediaPlaybackService.stopWeb(this);
    };

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            VideoSession session = VideoSession.of(EmbeddedWebViewPlugin.activeTabIdOf());
            if (session != null && webVideoPlaying) {
                MediaPlaybackService.updateWebProgress(session.title,
                    (long) session.positionMs, (long) session.durationMs, session.playing);
            }
            mainHandler.postDelayed(this, 1000);
        }
    };

    /** Entered from the page's PiP button and from onUserLeaveHint. */
    public void enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (isInPictureInPictureMode()) return;
        try {
            enterPictureInPictureMode(new PictureInPictureParams.Builder()
                .setAspectRatio(pipRatio())
                .build());
        } catch (Exception error) {
            Log.w(TAG, "Picture-in-picture refused", error);
        }
    }

    /* The small window keeps the video's own shape: a 9:16 clip in a 16:9 window
     * is a stamp in the middle. Android also refuses a ratio outside 1:2.39. */
    private static Rational pipRatio() {
        int width = webVideoWidth;
        int height = webVideoHeight;
        if (width <= 0 || height <= 0) return new Rational(16, 9);
        double ratio = Math.max(1 / 2.39, Math.min(2.39, (double) width / height));
        return new Rational((int) Math.round(ratio * 1000), 1000);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (webVideoPlaying) enterPip();
    }

    /* In PiP the window shows the page, not the dashboard behind it. */
    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration config) {
        super.onPictureInPictureModeChanged(inPip, config);
        EmbeddedWebViewPlugin.setPipMode(inPip);
    }

    /**
     * Where every download goes: the public Download/4Keeper when Android lets
     * the app write there, otherwise the app's own Download folder so a missing
     * permission costs the public path but never the download.
     */
    public static File downloadFolder(Context context) {
        File publicDir = new File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            PUBLIC_FOLDER
        );
        if (canWritePublic(context)) {
            try {
                if (publicDir.isDirectory() || publicDir.mkdirs()) return publicDir;
            } catch (Exception error) {
                Log.e(TAG, "Could not create " + publicDir, error);
            }
        }
        File fallback = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (fallback == null) fallback = new File(context.getFilesDir(), "Download");
        if (!fallback.exists()) fallback.mkdirs();
        return fallback;
    }

    /* API 30+ gates public storage behind "All files access"; 29 works through
     * requestLegacyExternalStorage and older versions through the runtime
     * WRITE_EXTERNAL_STORAGE grant. */
    private static boolean canWritePublic(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) return true;
        return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        /* Native chrome follows the phone's night setting; web pages are handled
         * per tab by applyDarkMode(), never by the app theme. */
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        /* Must be the first call: it hands the launch theme to the splash screen
         * API, which then hides itself on the bridge's first frame instead of
         * showing a blank window while the WebView boots. */
        SplashScreen.installSplashScreen(this);
        SystemBarStyle navigationBarStyle = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
            : SystemBarStyle.auto(Color.TRANSPARENT, Color.argb(0x66, 0, 0, 0));
        EdgeToEdge.enable(
            this,
            SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle
        );
        registerPlugin(EmbeddedWebViewPlugin.class);
        installCrashHandler();
        super.onCreate(savedInstanceState);
        VideoSession.addObserver(sessionObserver);
        progressTick.run();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        Log.d(TAG, "Download folder: " + downloadFolder(this).getAbsolutePath());
    }

    @Override
    public void onDestroy() {
        VideoSession.removeObserver(sessionObserver);
        mainHandler.removeCallbacks(progressTick);
        FullscreenVideoPlayer.release(this);
        super.onDestroy();
    }

    /* The app dies before any UI can report why, so Logcat is the only witness:
     * "CRASH Fatal" plus the full stack is what makes the next report usable. */
    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler previous =
            Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            Log.e("CRASH", "Fatal", error);
            try {
                Runnable toast = () -> Toast.makeText(
                    getApplicationContext(), "Crashed: " + error, Toast.LENGTH_LONG).show();
                /* A crash on the main thread never runs a posted toast. */
                if (Looper.myLooper() == Looper.getMainLooper()) toast.run();
                else new Handler(Looper.getMainLooper()).post(toast);
            } catch (Exception ignored) {
            }
            /* Still die: a handler that swallows a crash leaves the app in an
             * unknown state, and the stack has already been logged. */
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }
}
