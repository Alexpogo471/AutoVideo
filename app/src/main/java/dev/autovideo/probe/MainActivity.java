package dev.autovideo.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Phone home and browser, with diagnostics inside settings. */
public final class MainActivity extends Activity {
    private static final int PICK_VIDEO = 21;
    private static final int PICK_VIDEO_FOLDER = 22;
    private SharedPreferences preferences;
    private BrowserPanel browserPanel;
    private FrameLayout shell;
    private SettingsPanel settingsPanel;
    private boolean activityResumed;
    private final SharedPreferences.OnSharedPreferenceChangeListener themeListener = (prefs, key) -> {
        if (AppTheme.isThemeKey(key)) applyTheme();
    };

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("probe", MODE_PRIVATE);
        shell = new FrameLayout(this);
        preferences.registerOnSharedPreferenceChangeListener(themeListener);
        applyTheme();
        shell.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        setContentView(shell);
        try {
            browserPanel = new BrowserPanel(this, false);
            browserPanel.setPhoneMenuListener(anchor -> showSettings());
            browserPanel.setPhoneVideoPicker(this::pickLocalVideo);
            shell.addView(browserPanel.getView(), new FrameLayout.LayoutParams(-1, -1));
            browserPanel.restoreLocalScreen(savedInstanceState);
            if (savedInstanceState != null && savedInstanceState.getBoolean("settingsOpen", false)) showSettings();
        } catch (RuntimeException | LinkageError unavailable) {
            if (browserPanel != null) {
                try { browserPanel.destroy(); } catch (RuntimeException | LinkageError ignored) { }
                browserPanel = null;
            }
            preferences.edit().putString("browserState", "phone: unavailable").apply();
            LinearLayout failure = new LinearLayout(this);
            failure.setOrientation(LinearLayout.VERTICAL);
            failure.setPadding(dp(20), dp(24), dp(20), dp(24));
            TextView message = new TextView(this);
            message.setText("Браузер недоступен. Обновите Android System WebView на телефоне и откройте AutoVideo снова.");
            message.setTextSize(17);
            message.setTextColor(AppTheme.palette(this).text);
            failure.addView(message);
            Button check = new Button(this);
            check.setText("Диагностика");
            check.setOnClickListener(view -> showDiagnostics());
            failure.addView(check);
            shell.addView(failure);
        }
        shell.requestApplyInsets();
    }

    private void pickLocalVideo(boolean folder) {
        Intent picker = new Intent(folder ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT);
        if (!folder) picker.addCategory(Intent.CATEGORY_OPENABLE).setType("video/*");
        picker.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(picker, folder ? PICK_VIDEO_FOLDER : PICK_VIDEO);
        } catch (ActivityNotFoundException ex) {
            Toast.makeText(this, "Системное приложение для выбора файлов недоступно", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if ((requestCode != PICK_VIDEO && requestCode != PICK_VIDEO_FOLDER)
                || resultCode != RESULT_OK || data == null) return;
        if (!new LocalVideoLibrary(this).addSelection(data.getData(), requestCode == PICK_VIDEO_FOLDER, data.getFlags())) {
            Toast.makeText(this, "Не удалось сохранить доступ. Выберите файл или папку в памяти телефона.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showSettings() {
        if (settingsPanel != null || browserPanel == null) return;
        if (activityResumed) browserPanel.onPause();
        browserPanel.getView().setVisibility(View.GONE);
        settingsPanel = new SettingsPanel(this, this::closeSettings, this::showDiagnostics);
        shell.addView(settingsPanel, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeSettings() {
        if (settingsPanel == null) return;
        shell.removeView(settingsPanel);
        settingsPanel = null;
        if (browserPanel != null) {
            browserPanel.getView().setVisibility(View.VISIBLE);
            if (activityResumed) browserPanel.onResume();
        }
    }

    private void showDiagnostics() {
        ScrollView scroll = new ScrollView(this);
        TextView text = new TextView(this);
        text.setText(diagnostics());
        text.setTextColor(AppTheme.palette(this).text);
        scroll.setBackgroundColor(AppTheme.palette(this).background);
        text.setTextSize(13);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextIsSelectable(true);
        text.setPadding(dp(16), dp(12), dp(16), dp(12));
        scroll.addView(text);
        new AlertDialog.Builder(this, AppTheme.palette(this).dark
                ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Диагностика AutoVideo")
                .setView(scroll).setNegativeButton("Закрыть", null)
                .setPositiveButton("Копировать", (dialog, which) -> {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("AutoVideo", diagnostics()));
                    Toast.makeText(this, "Диагностика скопирована", Toast.LENGTH_SHORT).show();
                }).show();
    }

    @Override protected void onResume() {
        super.onResume();
        applyTheme();
        activityResumed = true;
        if (browserPanel != null && settingsPanel == null) browserPanel.onResume();
    }

    @Override protected void onPause() {
        activityResumed = false;
        if (browserPanel != null && settingsPanel == null) browserPanel.onPause();
        super.onPause();
    }

    @Override protected void onStop() {
        if (browserPanel != null) browserPanel.onStop();
        super.onStop();
    }

    @Override protected void onDestroy() {
        preferences.unregisterOnSharedPreferenceChangeListener(themeListener);
        if (browserPanel != null) browserPanel.destroy();
        browserPanel = null;
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (settingsPanel != null) { closeSettings(); return; }
        if (browserPanel != null && browserPanel.goBack()) return;
        super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        outState.putBoolean("settingsOpen", settingsPanel != null);
        if (browserPanel != null) browserPanel.saveLocalScreen(outState);
        super.onSaveInstanceState(outState);
    }

    private String diagnostics() {
        String appVersion;
        try {
            appVersion = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException exception) {
            appVersion = "не определена";
        }
        String androidAuto;
        try {
            PackageInfo info = getPackageManager().getPackageInfo("com.google.android.projection.gearhead", 0);
            androidAuto = info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException exception) {
            androidAuto = "не найден / недоступен приложению";
        }
        return "AutoVideo Public " + appVersion + "\n\n"
                + "Android: " + Build.VERSION.RELEASE + " / API " + Build.VERSION.SDK_INT + "\n"
                + "Android Auto: " + androidAuto + "\n\n"
                + "Автомобильный сервис: " + preferences.getString("carServiceState", "ещё не запускался") + "\n"
                + "Автомобильный экран: " + preferences.getString("carActivityState", "ещё не запускался") + "\n"
                + "Видео в машине: " + preferences.getString("carPlaybackState", "ещё не запускалось") + "\n\n"
                + "Браузер: " + preferences.getString("browserState", "ещё не запускался") + "\n"
                + "\n"
                + "Проекция: отдельный CarActivityService\n"
                + "(экспериментальный интерфейс Android Auto)\n"
                + "Категория: video\n"
                + "Доступность запуска в Android Auto: определяется системой";
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        applyTheme();
    }

    private void applyTheme() {
        AppTheme.Palette colors = AppTheme.palette(this);
        if (shell != null) shell.setBackgroundColor(colors.background);
        getWindow().setStatusBarColor(colors.background);
        getWindow().setNavigationBarColor(colors.background);
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int lightBars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(colors.dark ? 0 : lightBars, lightBars);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility(colors.dark ? decor.getSystemUiVisibility() & ~flags
                    : decor.getSystemUiVisibility() | flags);
        }
        if (browserPanel != null) browserPanel.refreshTheme();
        if (settingsPanel != null) settingsPanel.refreshTheme();
    }
}
