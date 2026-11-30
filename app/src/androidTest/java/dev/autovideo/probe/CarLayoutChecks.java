package dev.autovideo.probe;

import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.view.View;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import static dev.autovideo.probe.ThemeChecks.find;
import static dev.autovideo.probe.ThemeChecks.radio;

/** Renders native home views at the size of the projected app pane, using only fixture preferences. */
final class CarLayoutChecks {
    private static final int SPLIT = 420, WIDE = 760, HEIGHT = 320;
    private static final String FAVORITE = "Мой кинотеатр", RECENT = "Вчерашний эфир";
    private static final String[] LABELS = {"VK Видео", "Rutube",
            "Кинопоиск", "Twitch", "Браузер", "Мои видео", FAVORITE, RECENT};
    private static final String[] DESTINATIONS = {"https://vkvideo.ru/", "https://rutube.ru/", "https://hd.kinopoisk.ru/",
            "https://www.twitch.tv/directory", "browser", "local", "https://example.org/cinema",
            "https://example.org/watch"};

    static void run(Instrumentation test, boolean preview) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        test.runOnMainSync(() -> {
            Context target = test.getTargetContext();
            SharedPreferences prefs = target.getSharedPreferences("car_layout_fixture", Context.MODE_PRIVATE);
            Bitmap sheet = null;
            try {
                require(prefs.edit().clear().commit(), "could not reset layout fixture");
                Context car = context(target, prefs, SPLIT);
                checkSettings(target, car, prefs);
                SiteStore store = new SiteStore(car);
                store.addFavorite(FAVORITE, DESTINATIONS[6]);
                store.recordVisit(RECENT, DESTINATIONS[7]);
                checkHomeRefresh(car, prefs, store);
                if (preview) {
                    sheet = Bitmap.createBitmap(SPLIT + WIDE + 48, 3 * (HEIGHT + 44) + 16, Bitmap.Config.ARGB_8888);
                    sheet.eraseColor(0xff111418);
                }
                for (AppTheme.Layout layout : AppTheme.Layout.values()) {
                    AppTheme.setLayout(car, layout);
                    for (int width : new int[]{360, SPLIT, WIDE}) {
                        Context display = context(target, prefs, width);
                        Actions actions = new Actions();
                        HomeDashboard home = new HomeDashboard(display, new SiteStore(display), actions);
                        size(home, width);
                        if (width == SPLIT) {
                            size(home, WIDE);
                            checkGeometry(home, layout, WIDE);
                            size(home, SPLIT);
                        }
                        checkGeometry(home, layout, width);
                        if (sheet != null && width != 360) capture(target, home, layout, width, sheet);
                        for (int n = 0; n < LABELS.length; n++) {
                            View control = action(home, LABELS[n]);
                            Rect rect = bounds(home, control);
                            require(rect.width() >= 48 && rect.height() >= 48 && rect.left >= 0 && rect.right <= width,
                                    layout + " " + width + ": small or clipped target " + LABELS[n] + " " + rect);
                            actions.last = "";
                            control.performClick();
                            require(DESTINATIONS[n].equals(actions.last), layout + ": broken action " + LABELS[n]);
                        }
                        action(home, FAVORITE).performLongClick();
                        require(("manage:" + DESTINATIONS[6]).equals(actions.last), "favorite management missing");
                        action(home, "Настройки").performClick();
                        require("settings".equals(actions.last), "settings missing");
                        home.refresh(true, "Тестовая страница");
                        action(home, "Вернуться к странице").performClick();
                        require("resume".equals(actions.last), "resume missing");
                    }
                }
                if (sheet != null) save(target, sheet, "car-layouts.png");
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                if (sheet != null) sheet.recycle();
                prefs.edit().clear().commit();
            }
        });
        if (failure.get() != null) throw new AssertionError("layout checks: " + failure.get(), failure.get());
    }

    private static void checkHomeRefresh(Context car, SharedPreferences prefs, SiteStore store) {
        Actions actions = new Actions();
        HomeDashboard home = new HomeDashboard(car, store, actions);
        size(home, SPLIT);
        View original = action(home, "VK Видео");
        for (int i = 0; i < 100; i++) home.refresh(false, "");
        require(action(home, "VK Видео") == original, "identical refresh recreated the home screen");
        prefs.edit().putBoolean("showHistory", false).apply();
        home.refresh(false, "");
        require(find(home, v -> v instanceof TextView t && RECENT.contentEquals(t.getText())) == null,
                "history stayed visible");
        View hidden = action(home, "VK Видео");
        store.recordVisit("Позже", "https://example.org/later");
        home.refresh(false, "");
        require(action(home, "VK Видео") == hidden, "hidden history rebuilt the screen");
        prefs.edit().putBoolean("showHistory", true).apply();
        home.refresh(false, "");
        action(home, "Позже").performClick();
        require("https://example.org/later".equals(actions.last), "updated history is missing");
        store.addFavorite("Новое имя", DESTINATIONS[6]);
        home.refresh(true, "Первая страница");
        action(home, "Новое имя").performClick();
        require(DESTINATIONS[6].equals(actions.last), "renamed favorite is missing");
        home.refresh(true, "Вторая страница");
        require(find(home, v -> v instanceof TextView t && "Вторая страница".contentEquals(t.getText())) != null,
                "resume title did not update");
        store.addFavorite(FAVORITE, DESTINATIONS[6]);
        store.clearRecent();
        store.recordVisit(RECENT, DESTINATIONS[7]);
    }

    private static Context context(Context target, SharedPreferences prefs, int width) {
        Configuration config = new Configuration(target.getResources().getConfiguration());
        config.orientation = Configuration.ORIENTATION_LANDSCAPE;
        config.screenWidthDp = width;
        config.screenHeightDp = HEIGHT;
        config.densityDpi = 160;
        config.fontScale = 1;
        return ThemeChecks.displayContext(target.createConfigurationContext(config), prefs, true);
    }

    private static void checkSettings(Context target, Context car, SharedPreferences prefs) {
        Context phone = ThemeChecks.displayContext(target, prefs, false);
        require(AppTheme.layout(car) == AppTheme.Layout.LIST, "unexpected default home layout");
        radio(new SettingsPanel(phone, () -> {}, () -> {}), "Плитки").performClick();
        BrowserPanel browser = new BrowserPanel(car, true);
        try {
            action(browser.getView(), "Настройки").performClick();
            View settings = find(browser.getView(), view -> view instanceof SettingsPanel);
            require(settings != null && radio(settings, "Плитки").isChecked(), "phone choice missing on head unit");
            radio(settings, "Консоль").performClick();
            require(browser.goBack(), "back from head-unit settings failed");
            require(find(browser.getView(), view -> view instanceof HomeDashboard) != null, "did not return home");
            require(radio(new SettingsPanel(phone, () -> {}, () -> {}), "Консоль").isChecked(),
                    "head-unit choice missing on phone");
            radio(new SettingsPanel(phone, () -> {}), "Список").performClick();
            require(AppTheme.layout(car) == AppTheme.Layout.LIST, "list selection lost");
        } finally { browser.destroy(); }
    }

    private static void size(HomeDashboard home, int width) {
        home.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
        home.layout(0, 0, width, HEIGHT);
    }

    private static void checkGeometry(HomeDashboard home, AppTheme.Layout layout, int width) {
        Rect first = bounds(home, action(home, LABELS[0]));
        Rect second = bounds(home, action(home, LABELS[1]));
        Rect browser = bounds(home, action(home, "Браузер"));
        boolean correct = switch (layout) {
            case LIST -> first.width() >= width * .82 && first.left == second.left && first.bottom <= second.top;
            case TILES -> first.right <= second.left && first.top == second.top && browser.top > first.top;
            case CONSOLE -> width == WIDE ? browser.right <= first.left : browser.bottom <= first.top;
        };
        require(correct, layout + " at " + width + ": First service " + first + ", second " + second + ", browser " + browser);
    }

    private static Rect bounds(HomeDashboard home, View child) {
        Rect rect = new Rect(0, 0, child.getWidth(), child.getHeight());
        home.offsetDescendantRectToMyCoords(child, rect);
        return rect;
    }

    private static View action(View root, String label) {
        View v = find(root, view -> (view instanceof TextView text && label.contentEquals(text.getText()))
                || (view.isClickable() && view.getContentDescription() != null
                && (view.getContentDescription().toString().startsWith(label + ".")
                || label.equalsIgnoreCase(view.getContentDescription().toString())
                || ("Настройки".equals(label) && view.getContentDescription().toString().equals("Открыть настройки AutoVideo")))));
        while (v != null && !v.isClickable()) v = v.getParent() instanceof View parent ? parent : null;
        require(v != null, "missing control: " + label);
        return v;
    }

    private static void capture(Context target, HomeDashboard home, AppTheme.Layout layout, int width, Bitmap sheet)
            throws IOException {
        Bitmap image = Bitmap.createBitmap(width, HEIGHT, Bitmap.Config.ARGB_8888);
        try {
            home.draw(new Canvas(image));
            String suffix = width == WIDE ? "wide" : "split";
            save(target, image, "car-layout-" + layout.name().toLowerCase(Locale.ROOT) + "-" + suffix + ".png");
            int x = width == WIDE ? SPLIT + 32 : 16;
            int y = layout.ordinal() * (HEIGHT + 44) + 16;
            String name = switch (layout) { case LIST -> "Список"; case TILES -> "Плитки"; case CONSOLE -> "Консоль"; };
            Canvas canvas = new Canvas(sheet);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(0xffe4e7eb);
            paint.setTextSize(17);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            canvas.drawText(name + "  ·  " + width + " × " + HEIGHT + " dp", x, y + 18, paint);
            canvas.drawBitmap(image, null, new Rect(x, y + 28, x + width, y + 28 + HEIGHT), null);
        } finally { image.recycle(); }
    }

    private static void save(Context target, Bitmap image, String name) throws IOException {
        try (OutputStream out = target.openFileOutput(name, Context.MODE_PRIVATE)) {
            require(image.compress(Bitmap.CompressFormat.PNG, 100, out), "could not encode " + name);
        }
    }

    private static final class Actions implements HomeDashboard.Listener {
        String last = "";
        public void open(String url) { last = url; }
        public void openBrowser() { last = "browser"; }
        public void openLocalVideos() { last = "local"; }
        public void openMenu(View anchor) { last = "settings"; }
        public void resumePage() { last = "resume"; }
        public void manage(SiteStore.Entry entry) { last = "manage:" + entry.url; }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
