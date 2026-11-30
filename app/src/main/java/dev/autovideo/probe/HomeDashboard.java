package dev.autovideo.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Native, width-aware home screen. The web browser is not needed to draw it. */
public final class HomeDashboard extends ScrollView {
    public interface Listener {
        void open(String url);
        void openBrowser();
        void openLocalVideos();
        void openMenu(View anchor);
        void resumePage();
        void manage(SiteStore.Entry entry);
    }

    private AppTheme.Palette colors;
    private AppTheme.Layout layout;
    private final SharedPreferences prefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener themeListener = (preferences, key) -> {
        if (AppTheme.isThemeKey(key)) refreshTheme();
    };
    private final SiteStore store;
    private final Listener listener;
    private final LinearLayout content;
    private int tileColumns = 2, keyColumns = 2;
    private boolean splitConsole, compactHeader;
    private int railWidth = 172;
    private record HomeContent(boolean resume, String title, String engine,
                               SiteStore.HomeSections sections) {}
    private HomeContent rendered;

    public HomeDashboard(Context context, SiteStore store, Listener listener) {
        super(context);
        this.store = store;
        this.listener = listener;
        prefs = context.getSharedPreferences("probe", Context.MODE_PRIVATE);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        content = column();
        content.setPadding(dp(12), dp(6), dp(12), dp(12));
        addView(content, new ScrollView.LayoutParams(-1, -2));
        refresh(false, "");
    }

    public void refresh(boolean canResume, String resumeTitle) {
        render(canResume, !canResume || resumeTitle == null ? "" : resumeTitle, false);
    }

    public void refreshTheme() {
        render(false);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        prefs.registerOnSharedPreferenceChangeListener(themeListener);
        refreshTheme();
    }

    @Override protected void onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(themeListener);
        super.onDetachedFromWindow();
    }

    @Override protected void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        render(true);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // Use the space Android Auto assigns to this panel, including when the map is next to it.
        int width = Math.round(MeasureSpec.getSize(widthSpec) / getResources().getDisplayMetrics().density);
        float scale = Math.max(1f, getResources().getConfiguration().fontScale);
        boolean split = width >= 540 * scale;
        boolean compact = width < 270 * scale;
        int rail = Math.round(172 * scale);
        int inner = width - 24;
        int tiles = columnsFor(inner, 126 * scale, 4);
        int keys = columnsFor(split ? inner - rail - 12 : inner, 146 * scale, 3);
        if (width > 0 && (tiles != tileColumns || keys != keyColumns || split != splitConsole
                || compact != compactHeader || rail != railWidth)) {
            tileColumns = tiles;
            keyColumns = keys;
            splitConsole = split;
            compactHeader = compact;
            railWidth = rail;
            render(true);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private int columnsFor(int available, float minimum, int max) {
        return Math.max(1, Math.min(max, (int) ((available + 8) / (minimum + 8))));
    }

    private void render(boolean force) {
        render(rendered.resume(), rendered.title(), force);
    }

    private void render(boolean canResume, String resumeTitle, boolean force) {
        AppTheme.Layout selected = AppTheme.layout(getContext());
        AppTheme.Palette palette = AppTheme.palette(getContext());
        HomeContent next = new HomeContent(canResume, resumeTitle, prefs.getString("searchEngine", "google"), store.homeSections());
        if (!force && selected == layout && palette == colors && next.equals(rendered)) return;
        rendered = next;
        if (layout != selected) scrollTo(0, 0);
        layout = selected;
        colors = palette;
        setBackgroundColor(colors.background);
        content.removeAllViews();

        LinearLayout header = row();
        TextView title = headline("AutoVideo", 24);
        title.setAccessibilityHeading(true);
        header.addView(title, weighted());
        LinearLayout settings = row();
        settings.setGravity(Gravity.CENTER);
        settings.setMinimumWidth(dp(48));
        settings.setPadding(dp(10), 0, dp(10), 0);
        settings.addView(icon("settings", colors.muted), square(22));
        if (!compactHeader) {
            TextView name = label("Настройки", 16, colors.text);
            name.setPadding(dp(7), 0, 0, 0);
            settings.addView(name);
        }
        interactive(settings, colors.panel, colors.border, 8);
        settings.setContentDescription("Открыть настройки AutoVideo");
        settings.setOnClickListener(listener::openMenu);
        header.addView(settings, new LinearLayout.LayoutParams(-2, dp(48)));
        header.setMinimumHeight(dp(50));
        content.addView(header);

        List<View> services = new ArrayList<>();
        services.add(service("VK Видео", "Видео и трансляции", "vk", colors.dark ? 0xff73adff : 0xff1466c4,
                () -> listener.open("https://vkvideo.ru/")));
        services.add(service("Rutube", "Видео и эфиры", "rutube", colors.dark ? 0xffb0c2d2 : 0xff4d6579,
                () -> listener.open("https://rutube.ru/")));
        services.add(service("Кинопоиск", "Фильмы и сериалы", "kinopoisk", colors.dark ? 0xffedaa69 : 0xffab5717,
                () -> listener.open("https://hd.kinopoisk.ru/")));
        services.add(service("Twitch", "Прямые эфиры", "twitch", colors.dark ? 0xffaf9ce3 : 0xff685095,
                () -> listener.open("https://www.twitch.tv/directory")));

        List<View> tools = new ArrayList<>(2);
        tools.add(service("Браузер", "Поиск: " + BrowserAddress.engineName(next.engine()),
                "browser", colors.accent, listener::openBrowser));
        tools.add(service("Мои видео", "Фильмы с телефона", "player", colors.accent, listener::openLocalVideos));
        if (layout == AppTheme.Layout.CONSOLE) {
            addConsole(services, tools);
        } else {
            if (canResume) addResume(content);
            section(content, "Сервисы");
            services.addAll(tools);
            addEntries(content, services, tileColumns);
        }

        List<SiteStore.Entry> favorites = next.sections().favoriteSites();
        if (!favorites.isEmpty()) {
            section(content, "Избранное");
            List<View> cards = new ArrayList<>(favorites.size());
            for (SiteStore.Entry entry : favorites) {
                String host = Uri.parse(entry.url).getHost();
                View card = service(entry.title, host == null ? "Сайт" : host, "browser", colors.accent,
                        () -> listener.open(entry.url));
                card.setOnLongClickListener(v -> { listener.manage(entry); return true; });
                card.setContentDescription(entry.title + ". Удерживайте, чтобы изменить или удалить.");
                cards.add(card);
            }
            addEntries(content, cards, layout == AppTheme.Layout.CONSOLE ? keyColumns : tileColumns);
        }

        List<SiteStore.Entry> recent = next.sections().recentSites();
        if (!recent.isEmpty()) {
            section(content, "Недавние");
            for (int i = 0; i < Math.min(6, recent.size()); i++) content.addView(recentLink(recent.get(i)));
        }
    }

    private void addConsole(List<View> services, List<View> tools) {
        LinearLayout quick = column();
        quick.setPadding(dp(8), 0, dp(8), dp(4));
        quick.setBackground(shape(colors.panel, colors.border, 8));
        section(quick, "Быстрый доступ");
        if (rendered.resume()) addResume(quick);
        addGrid(quick, tools, splitConsole ? 1 : Math.min(2, keyColumns));

        LinearLayout bank = column();
        section(bank, "Сервисы");
        addGrid(bank, services, keyColumns);
        LinearLayout console = splitConsole ? row() : column();
        if (splitConsole) {
            console.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rail = new LinearLayout.LayoutParams(dp(railWidth), -2);
            rail.rightMargin = dp(12);
            console.addView(quick, rail);
            console.addView(bank, weighted());
        } else {
            console.addView(quick);
            console.addView(bank);
        }
        LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(-1, -2);
        bounds.topMargin = dp(8);
        content.addView(console, bounds);
    }

    private void addResume(LinearLayout parent) {
        LinearLayout resume = row();
        resume.setMinimumHeight(dp(62));
        resume.setPadding(dp(10), dp(6), dp(8), dp(6));
        interactive(resume, colors.accentSurface, colors.accent, 8);
        resume.setOnClickListener(v -> listener.resumePage());
        resume.addView(icon("resume", colors.accent), square(25));
        LinearLayout words = column();
        words.setPadding(dp(8), 0, 0, 0);
        TextView name = headline("Вернуться к странице", 17);
        name.setMaxLines(2);
        words.addView(name);
        String resumeTitle = rendered.title();
        if (!resumeTitle.isEmpty()) words.addView(label(resumeTitle, 14, colors.muted));
        resume.addView(words, weighted());
        resume.setContentDescription(resumeTitle.isEmpty() ? "Вернуться к странице" : "Вернуться к странице. " + resumeTitle);
        LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(-1, -2);
        bounds.topMargin = parent == content ? dp(8) : 0;
        bounds.bottomMargin = dp(6);
        parent.addView(resume, bounds);
    }

    private void section(LinearLayout parent, String text) {
        TextView title = label(text, 15, colors.muted);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setPadding(dp(2), dp(7), 0, dp(7));
        title.setAccessibilityHeading(true);
        parent.addView(title);
    }

    private View service(String title, String detail, String kind, int accent, Runnable action) {
        LinearLayout card;
        switch (layout) {
            case TILES -> {
                card = column();
                card.setGravity(Gravity.CENTER);
                card.setPadding(dp(5), dp(8), dp(5), dp(8));
                card.setMinimumHeight(dp(84));
                card.addView(icon(kind, accent), square(32));
                TextView name = headline(title, 17);
                name.setPadding(0, dp(6), 0, 0);
                name.setGravity(Gravity.CENTER);
                card.addView(name, new LinearLayout.LayoutParams(-1, -2));
                interactive(card, colors.panel, colors.border, 12);
            }
            case LIST -> {
                card = row();
                card.setMinimumHeight(dp(62));
                card.setPadding(dp(15), dp(6), dp(14), dp(6));
                card.addView(icon(kind, accent), square(30));
                TextView name = headline(title, 20);
                name.setPadding(dp(14), 0, dp(8), 0);
                card.addView(name, weighted());
                if (splitConsole) card.addView(label(detail, 15, colors.muted), weighted());
                card.addView(icon("next", colors.muted), square(18));
                interactive(card, colors.panel, Color.TRANSPARENT, 0);
            }
            case CONSOLE -> {
                card = row();
                card.setMinimumHeight(dp(58));
                card.setPadding(dp(9), dp(6), dp(7), dp(6));
                card.addView(icon(kind, colors.accent), square(24));
                TextView name = headline(title, 17);
                name.setPadding(dp(8), 0, 0, 0);
                card.addView(name, weighted());
                interactive(card, colors.background, colors.border, 6);
            }
            default -> throw new AssertionError(layout);
        }
        card.setContentDescription(title + ". " + detail);
        card.setOnClickListener(v -> action.run());
        return card;
    }

    private void addEntries(LinearLayout parent, List<View> entries, int columns) {
        if (layout != AppTheme.Layout.LIST) {
            addGrid(parent, entries, columns);
            return;
        }
        LinearLayout group = column();
        group.setBackground(shape(colors.panel, Color.TRANSPARENT, 8));
        group.setClipToOutline(true);
        for (View entry : entries) {
            if (group.getChildCount() > 0) {
                View divider = new View(getContext());
                divider.setBackgroundColor(colors.border);
                LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, dp(1));
                line.leftMargin = dp(59);
                group.addView(divider, line);
            }
            group.addView(entry);
        }
        parent.addView(group);
    }

    private void addGrid(LinearLayout parent, List<View> entries, int columns) {
        for (int index = 0; index < entries.size(); index += columns) {
            LinearLayout line = row();
            for (int col = 0; col < columns; col++) {
                View cell = index + col < entries.size() ? entries.get(index + col) : new View(getContext());
                LinearLayout.LayoutParams bounds = weighted();
                if (col > 0) bounds.leftMargin = dp(8);
                line.addView(cell, bounds);
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = dp(6);
            parent.addView(line, params);
        }
    }

    private View recentLink(SiteStore.Entry entry) {
        LinearLayout card = row();
        card.setPadding(dp(10), dp(3), 0, dp(3));
        interactive(card, Color.TRANSPARENT, Color.TRANSPARENT, 6);
        card.setOnClickListener(v -> listener.open(entry.url));
        card.setOnLongClickListener(v -> { listener.manage(entry); return true; });
        LinearLayout words = column();
        words.addView(headline(entry.title, 17));
        String host = Uri.parse(entry.url).getHost();
        words.addView(label(host == null ? entry.url : host, 14, colors.muted));
        card.addView(words, weighted());
        TextView manage = label("⋮", 23, colors.muted);
        manage.setGravity(Gravity.CENTER);
        interactive(manage, Color.TRANSPARENT, Color.TRANSPARENT, 6);
        manage.setOnClickListener(v -> listener.manage(entry));
        manage.setContentDescription("Действия со ссылкой " + entry.title);
        card.addView(manage, square(48));
        return card;
    }

    private void interactive(View view, int color, int stroke, int radius) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, shape(color, colors.accent, radius));
        states.addState(new int[]{}, shape(color, stroke, radius));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(colors.ripple),
                states, shape(Color.WHITE, Color.TRANSPARENT, radius)));
        view.setFocusable(true);
        view.setClickable(true);
    }

    private GradientDrawable shape(int color, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private ServiceIcon icon(String kind, int color) {
        return new ServiceIcon(getContext(), kind, color);
    }

    private LinearLayout.LayoutParams square(int size) {
        return new LinearLayout.LayoutParams(dp(size), dp(size));
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, -2, 1);
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private TextView headline(String text, int size) {
        TextView view = label(text, size, colors.text);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(getContext());
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setIncludeFontPadding(false);
        return label;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    /** Crisp vector marks scale with the projected display without image downloads. */
    private static final class ServiceIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final String kind;
        private final int color;
        private final int ink;

        ServiceIcon(Context context, String kind, int color) {
            super(context);
            this.kind = kind;
            this.color = color;
            this.ink = AppTheme.palette(context).background;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.scale(getWidth() / 32f, getHeight() / 32f);
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
            if ("rutube".equals(kind)) {
                canvas.drawRoundRect(1, 5, 31, 27, 7, 7, paint);
                paint.setColor(ink);
                triangle(canvas, 13, 10, 23, 16, 13, 22);
                paint.setColor(Color.rgb(255, 97, 111));
                canvas.drawCircle(28, 6, 4, paint);
            } else if ("twitch".equals(kind)) {
                canvas.drawRoundRect(2, 3, 30, 25, 5, 5, paint);
                triangle(canvas, 8, 24, 8, 30, 16, 24);
                paint.setColor(ink);
                canvas.drawRect(12, 9, 15, 19, paint);
                canvas.drawRect(19, 9, 22, 19, paint);
            } else if ("browser".equals(kind)) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2);
                canvas.drawCircle(16, 16, 13, paint);
                canvas.drawOval(10, 3, 22, 29, paint);
                canvas.drawLine(3, 16, 29, 16, paint);
                canvas.drawLine(6, 9, 26, 9, paint);
                canvas.drawLine(6, 23, 26, 23, paint);
            } else if ("settings".equals(kind)) {
                canvas.save();
                for (int tooth = 0; tooth < 8; tooth++) {
                    canvas.drawRoundRect(14, 2, 18, 8, 1, 1, paint);
                    canvas.rotate(45, 16, 16);
                }
                canvas.restore();
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(4);
                canvas.drawCircle(16, 16, 9, paint);
            } else if ("next".equals(kind)) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(3);
                paint.setStrokeCap(Paint.Cap.ROUND);
                path.rewind();
                path.moveTo(12, 6);
                path.lineTo(22, 16);
                path.lineTo(12, 26);
                canvas.drawPath(path, paint);
            } else if ("player".equals(kind)) {
                canvas.drawRoundRect(2, 5, 15, 14, 3, 3, paint);
                canvas.drawRoundRect(2, 10, 30, 27, 3, 3, paint);
                paint.setColor(ink);
                triangle(canvas, 13, 13, 21, 18, 13, 23);
            } else if ("resume".equals(kind)) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2);
                canvas.drawCircle(16, 16, 13, paint);
                paint.setStyle(Paint.Style.FILL);
                triangle(canvas, 13, 9, 23, 16, 13, 23);
            } else {
                canvas.drawRoundRect(1, 1, 31, 31, 9, 9, paint);
                paint.setColor(ink);
                paint.setTypeface(Typeface.DEFAULT_BOLD);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize("vk".equals(kind) ? 15 : 24);
                canvas.drawText("vk".equals(kind) ? "VK" : "К", 16, "vk".equals(kind) ? 21 : 24, paint);
            }
            canvas.restore();
        }

        private void triangle(Canvas canvas, float x1, float y1, float x2, float y2, float x3, float y3) {
            path.rewind();
            path.moveTo(x1, y1);
            path.lineTo(x2, y2);
            path.lineTo(x3, y3);
            path.close();
            canvas.drawPath(path, paint);
        }
    }
}
