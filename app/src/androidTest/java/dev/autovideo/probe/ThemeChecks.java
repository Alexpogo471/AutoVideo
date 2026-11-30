package dev.autovideo.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.RadioButton;
import android.widget.Switch;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Exercises native controls and separate day/night display configurations with isolated preferences. */
final class ThemeChecks {
    static void run(Instrumentation instrumentation) {
        Activity host = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(), Activity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            SharedPreferences prefs = instrumentation.getTargetContext()
                    .getSharedPreferences("autovideo_theme_test", Context.MODE_PRIVATE);
            try {
                check(prefs.edit().clear().commit(), "theme preferences reset failed");
                Context day = displayContext(instrumentation.getTargetContext(), prefs, false);
                Context night = displayContext(instrumentation.getTargetContext(), prefs, true);
                check(AppTheme.AUTO.equals(AppTheme.mode(day)), "new installation must follow display mode");
                check(!AppTheme.palette(day).dark && AppTheme.palette(night).dark,
                        "automatic theme ignores display day/night mode");
                check(AppTheme.style(day) == AppTheme.Style.MINT, "legacy default palette changed");

                SettingsPanel panel = new SettingsPanel(day, () -> { });
                radio(panel, "Тёмная").performClick();
                check(AppTheme.DARK.equals(AppTheme.mode(day)) && AppTheme.palette(day).dark,
                        "dark selection is not persisted or cannot override daytime");
                SettingsPanel restored = new SettingsPanel(day, () -> { });
                check(radio(restored, "Тёмная").isChecked(), "reopened settings lost dark selection");
                check(title(restored).getCurrentTextColor() == AppTheme.palette(day).text,
                        "reopened settings have stale text contrast");
                check(restored.getBackground() instanceof ColorDrawable
                                && ((ColorDrawable) restored.getBackground()).getColor() == AppTheme.palette(day).background,
                        "reopened settings have stale background");

                radio(restored, "Светлая").performClick();
                check(!AppTheme.palette(night).dark, "light selection cannot override nighttime");
                SettingsPanel nightPanel = new SettingsPanel(night, () -> { });
                check(radio(nightPanel, "Светлая").isChecked(), "theme selection is not shared between display contexts");
                radio(nightPanel, "Автоматическая").performClick();
                check(!AppTheme.palette(day).dark && AppTheme.palette(night).dark,
                        "returning to automatic theme does not follow each display");

                Switch fullscreen = fullscreenSwitch(nightPanel);
                check(fullscreen.isChecked(), "automatic fullscreen should be enabled initially");
                fullscreen.performClick();
                check(!prefs.getBoolean("autoFullscreenVideo", true), "fullscreen switch did not save user choice");
                check(!fullscreenSwitch(new SettingsPanel(day, () -> { })).isChecked(),
                        "reopened settings lost fullscreen choice");
                colorChoices(host, day, night);
                preserveOpenScreen(night);
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                host.setContentView(new FrameLayout(host));
                host.finish();
                prefs.edit().clear().commit();
            }
        });
        if (failure.get() != null) throw new AssertionError("theme and video settings: " + failure.get(), failure.get());
    }

    private static void colorChoices(Activity host, Context phone, Context car) {
        SettingsPanel phoneSettings = new SettingsPanel(phone, () -> { }, () -> { });
        SettingsPanel carSettings = new SettingsPanel(car, () -> { });
        FrameLayout screens = new FrameLayout(host);
        screens.addView(phoneSettings);
        screens.addView(carSettings);
        host.setContentView(screens);

        Set<Integer> dayAccents = new HashSet<>();
        Set<Integer> nightAccents = new HashSet<>();
        for (AppTheme.Style style : new AppTheme.Style[] {
                AppTheme.Style.MINT, AppTheme.Style.OCEAN, AppTheme.Style.AMBER, AppTheme.Style.PLUM }) {
            radio(phoneSettings, style.label).performClick();
            check(AppTheme.AUTO.equals(AppTheme.mode(car)), "choosing a palette changed the display mode");
            check(AppTheme.style(car) == style, "car lost phone selection " + style);
            check(!AppTheme.palette(phone).dark && AppTheme.palette(car).dark, "automatic brightness changed");
            check(radio(carSettings, style.label).isChecked(), "other open settings did not update for " + style);
            check(color(phoneSettings) == AppTheme.palette(style, false).background
                    && color(carSettings) == AppTheme.palette(style, true).background,
                    "swatch selection did not repaint both screens for " + style);
            dayAccents.add(AppTheme.palette(phone).accent);
            nightAccents.add(AppTheme.palette(car).accent);
        }
        check(dayAccents.size() == 4 && nightAccents.size() == 4, "palette accents must differ in each display mode");
        radio(carSettings, "Светлая").performClick();
        check(AppTheme.style(phone) == AppTheme.Style.PLUM && !AppTheme.palette(car).dark,
                "changing mode lost the selected color");
        radio(carSettings, AppTheme.Style.OCEAN.label).performClick();
        check(radio(phoneSettings, AppTheme.Style.OCEAN.label).isChecked(), "phone missed car palette change");
        SettingsPanel reopened = new SettingsPanel(phone, () -> { });
        check(radio(reopened, AppTheme.Style.OCEAN.label).isChecked()
                && radio(reopened, "Светлая").isChecked(), "mode and palette did not survive reopening");
    }

    static void writePreview(Instrumentation instrumentation) {
        instrumentation.runOnMainSync(() -> {
            Context target = instrumentation.getTargetContext();
            SharedPreferences prefs = target.getSharedPreferences("autovideo_theme_preview", Context.MODE_PRIVATE);
            Configuration config = new Configuration(target.getResources().getConfiguration());
            int width = 704, height = 318, gap = 16, caption = 38;
            config.orientation = Configuration.ORIENTATION_LANDSCAPE;
            config.screenWidthDp = width;
            config.screenHeightDp = height;
            config.densityDpi = 160;
            config.fontScale = 1f;
            Context car = displayContext(target.createConfigurationContext(config), prefs, true);
            Bitmap sheet = Bitmap.createBitmap(width * 2 + gap * 3, (height + caption) * 2 + gap * 3,
                    Bitmap.Config.ARGB_8888);
            try {
                prefs.edit().clear().commit();
                Canvas canvas = new Canvas(sheet);
                canvas.drawColor(0xff17191d);
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setTextSize(23);
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                int index = 0;
                for (AppTheme.Style style : AppTheme.Style.values()) {
                    AppTheme.setStyle(car, style);
                    HomeDashboard home = new HomeDashboard(car, new SiteStore(car), new HomeDashboard.Listener() {
                        public void open(String url) { }
                        public void openBrowser() { }
                        public void openLocalVideos() { }
                        public void openMenu(View anchor) { }
                        public void resumePage() { }
                        public void manage(SiteStore.Entry entry) { }
                    });
                    int w = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
                    int h = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY);
                    home.measure(w, h);
                    home.layout(0, 0, width, height);
                    // The offscreen view already knows its width. Apply its new column count now.
                    home.refresh(false, "");
                    home.measure(w, h);
                    home.layout(0, 0, width, height);
                    int left = gap + (index % 2) * (width + gap);
                    int top = gap + (index / 2) * (height + caption + gap);
                    paint.setColor(AppTheme.palette(car).accent);
                    canvas.drawCircle(left + 8, top + 16, 6, paint);
                    paint.setColor(0xfff3f4f7);
                    canvas.drawText(style.label, left + 24, top + 24, paint);
                    canvas.save();
                    canvas.translate(left, top + caption);
                    canvas.clipRect(0, 0, width, height);
                    home.draw(canvas);
                    canvas.restore();
                    index++;
                }
                try (OutputStream file = target.openFileOutput("theme-preview.png", Context.MODE_PRIVATE)) {
                    check(sheet.compress(Bitmap.CompressFormat.PNG, 100, file), "could not encode preview");
                } catch (IOException error) {
                    throw new AssertionError("could not write theme preview", error);
                }
            } finally {
                sheet.recycle();
                prefs.edit().clear().commit();
            }
        });
    }

    private static void preserveOpenScreen(Context car) {
        BrowserPanel browser = new BrowserPanel(car, true);
        try {
            View root = browser.getView();
            tile(root, "Мои видео").performClick();
            View files = find(root, view -> view instanceof LocalVideosPanel);
            check(files != null, "local film library did not open");
            AppTheme.setStyle(car, AppTheme.Style.AMBER);
            browser.refreshTheme();
            check(find(root, view -> view instanceof LocalVideosPanel) == files
                    && color(files) == AppTheme.palette(car).background, "theme change replaced or failed to recolor open library");
            check(browser.goBack(), "back failed after changing the library theme");

            tile(root, "Браузер").performClick();
            EditText address = (EditText) find(root, view -> view instanceof EditText);
            check(address != null, "missing browser address");
            address.setText("example.org/watch");
            AppTheme.setStyle(car, AppTheme.Style.PLUM);
            browser.refreshTheme();
            check(find(root, view -> view instanceof EditText) == address && "example.org/watch".contentEquals(address.getText()),
                    "editing state lost when browser colors changed");
            check(color(root) == AppTheme.palette(car).background, "browser retained the previous color palette");
        } finally {
            browser.destroy();
        }
    }

    private static View tile(View root, String title) {
        View match = find(root, view -> view.isClickable() && view.getContentDescription() != null
                && view.getContentDescription().toString().startsWith(title + "."));
        check(match != null, "missing dashboard tile " + title);
        return match;
    }

    private static int color(View view) {
        check(view.getBackground() instanceof ColorDrawable, "expected a native background color");
        return ((ColorDrawable) view.getBackground()).getColor();
    }

    static Context displayContext(Context base, SharedPreferences prefs, boolean night) {
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        return new ContextThemeWrapper(base.createConfigurationContext(config),
                android.R.style.Theme_Material_NoActionBar) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return prefs;
            }
        };
    }

    static RadioButton radio(View root, String label) {
        View match = find(root, view -> view instanceof RadioButton
                && label.contentEquals(((RadioButton) view).getText()));
        check(match != null, "missing theme option: " + label);
        return (RadioButton) match;
    }

    private static TextView title(View root) {
        View match = find(root, view -> view instanceof TextView
                && "Настройки".contentEquals(((TextView) view).getText()));
        check(match != null, "missing settings title");
        return (TextView) match;
    }

    private static Switch fullscreenSwitch(View root) {
        View match = find(root, view -> view instanceof Switch
                && "Разворачивать видео автоматически".contentEquals(view.getContentDescription()));
        check(match != null, "missing automatic fullscreen switch");
        return (Switch) match;
    }

    static View find(View view, java.util.function.Predicate<View> predicate) {
        if (predicate.test(view)) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = find(group.getChildAt(i), predicate);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
