package com.swiss9.fourkeeper;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.splashscreen.SplashScreen;

import com.getcapacitor.BridgeActivity;

import java.io.File;

public class MainActivity extends BridgeActivity {

    private static final String TAG = "4Keeper";
    private static final String PUBLIC_FOLDER = "4Keeper";
    private static final String STORAGE_PREFS = "4keeper_storage";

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
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        Log.d(TAG, "Download folder: " + downloadFolder(this).getAbsolutePath());
        requestStorageAccessOnce();
    }

    /* Asks one time only: no download ever waits for this, the app folder is
     * used until the grant arrives. */
    private void requestStorageAccessOnce() {
        SharedPreferences prefs = getSharedPreferences(STORAGE_PREFS, MODE_PRIVATE);
        if (prefs.getBoolean("asked", false)) return;
        if (canWritePublic(this)) return;
        prefs.edit().putBoolean("asked", true).apply();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startActivity(new Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())
                ));
            } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                requestPermissions(
                    new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE }, 4100);
            }
        } catch (Exception error) {
            /* A device without that settings screen keeps the app folder. */
            Log.w(TAG, "Could not ask for storage access", error);
        }
    }
}
