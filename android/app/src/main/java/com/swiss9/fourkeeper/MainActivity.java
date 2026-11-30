package com.swiss9.fourkeeper;

import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.splashscreen.SplashScreen;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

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
    }
}
