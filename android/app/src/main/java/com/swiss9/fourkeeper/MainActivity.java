package com.swiss9.fourkeeper;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.core.splashscreen.SplashScreen;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    /** Boot-only flags; the playback settings live in the plugin's own prefs. */
    private static final String BOOT_PREFS = "fourkeeper_boot";

    @Override
    public void onCreate(Bundle savedInstanceState) {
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
        /* After the first frame, so the system dialog never delays startup. */
        getWindow().getDecorView().post(this::askOnceAboutBatteryOptimizations);
    }

    /**
     * Doze freezes the WebView and the ExoPlayer service once the screen is off,
     * which is exactly when background audio has to keep running. Android only
     * accepts the direct exemption dialog for apps that declare the permission,
     * so it is asked once and then never again.
     */
    private void askOnceAboutBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power == null || power.isIgnoringBatteryOptimizations(getPackageName())) return;
        SharedPreferences prefs = getSharedPreferences(BOOT_PREFS, MODE_PRIVATE);
        if (prefs.getBoolean("batteryPromptDone", false)) return;
        prefs.edit().putBoolean("batteryPromptDone", true).apply();
        try {
            startActivity(new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName())
            ));
        } catch (Exception error) {
            /* Some ROMs hide the direct dialog; the settings list still works. */
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }
}
