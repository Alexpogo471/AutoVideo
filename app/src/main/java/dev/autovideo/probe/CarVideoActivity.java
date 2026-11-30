package dev.autovideo.probe;

import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.apps.auto.sdk.CarActivity;

/** Legacy projected screen instantiated by Android Auto's CarActivityHost. */
public final class CarVideoActivity extends CarActivity {
    private SharedPreferences preferences;
    private FrameLayout content;
    private BrowserPanel browser;
    private boolean resumed;
    private final SharedPreferences.OnSharedPreferenceChangeListener themeListener = (prefs, key) -> {
        if (AppTheme.isThemeKey(key)) applyTheme();
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("probe", MODE_PRIVATE);
        record("carActivityState", "created");
        content = new FrameLayout(this);
        preferences.registerOnSharedPreferenceChangeListener(themeListener);
        applyTheme();
        setContentView(content);
        showBrowser();
        if (browser != null) browser.restoreLocalScreen(state);
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (browser != null) browser.saveLocalScreen(state);
    }

    private void showBrowser() {
        if (browser != null) return;
        content.removeAllViews();
        try {
            browser = new BrowserPanel(this, true);
            content.addView(browser.getView(), new FrameLayout.LayoutParams(-1, -1));
            if (resumed) browser.onResume();
            record("carBrowserState", "created");
        } catch (RuntimeException | LinkageError error) {
            if (browser != null) {
                try { browser.destroy(); }
                catch (RuntimeException | LinkageError ignored) { }
                browser = null;
            }
            showBrowserError();
            record("carBrowserState", "unavailable");
        }
    }

    private void showBrowserError() {
        content.removeAllViews();
        LinearLayout error = new LinearLayout(this);
        error.setOrientation(LinearLayout.VERTICAL);
        error.setGravity(Gravity.CENTER);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        error.setPadding(padding, padding, padding, padding);
        TextView message = new TextView(this);
        message.setText("Браузер недоступен. Проверьте Android System WebView на телефоне.");
        message.setTextColor(AppTheme.palette(this).text);
        message.setTextSize(18);
        message.setGravity(Gravity.CENTER);
        error.addView(message, new LinearLayout.LayoutParams(-1, -2));
        Button retry = new Button(this);
        retry.setText("Повторить");
        retry.setAllCaps(false);
        retry.setOnClickListener(view -> showBrowser());
        error.addView(retry, new LinearLayout.LayoutParams(-2, -2));
        content.addView(error, new FrameLayout.LayoutParams(-1, -1));
    }

    @Override public void onResume() {
        super.onResume();
        applyTheme();
        resumed = true;
        record("carActivityState", "resumed");
        if (browser != null) browser.onResume();
    }

    @Override public void onPause() {
        resumed = false;
        if (browser != null) browser.onPause();
        record("carActivityState", "paused");
        super.onPause();
    }

    @Override public void onStop() {
        if (browser != null) browser.onStop();
        record("carActivityState", "stopped");
        super.onStop();
    }

    @Override public void onDestroy() {
        preferences.unregisterOnSharedPreferenceChangeListener(themeListener);
        if (browser != null) {
            browser.destroy();
            browser = null;
        }
        record("carActivityState", "destroyed");
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (browser != null && browser.goBack()) return;
        super.onBackPressed();
    }

    private void record(String key, String value) {
        if (preferences != null) preferences.edit().putString(key, value).apply();
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        applyTheme();
    }

    private void applyTheme() {
        if (content != null) content.setBackgroundColor(AppTheme.palette(this).background);
        if (browser != null) browser.refreshTheme();
    }
}
