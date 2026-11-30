package dev.autovideo.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Shared settings view: no windows are required by the projected car context. */
public final class SettingsPanel extends LinearLayout {
    private AppTheme.Palette colors;
    private String displayedMode;
    private LayoutChoices layoutChoices;
    private final SharedPreferences prefs;
    private final Runnable onBack;
    private final Runnable onDiagnostics;
    private LinearLayout content;
    private ScrollView scroll;
    private final SharedPreferences.OnSharedPreferenceChangeListener themeListener = (preferences, key) -> {
        if (AppTheme.isThemeKey(key)) refreshTheme();
    };

    public SettingsPanel(Context context, Runnable onBack) {
        this(context, onBack, null);
    }

    public SettingsPanel(Context context, Runnable onBack, Runnable onDiagnostics) {
        super(context);
        prefs = context.getSharedPreferences("probe", Context.MODE_PRIVATE);
        this.onBack = onBack;
        this.onDiagnostics = onDiagnostics;
        rebuild();
    }

    private void rebuild() {
        Context context = getContext();
        int oldScroll = scroll == null ? 0 : scroll.getScrollY();
        colors = AppTheme.palette(context);
        displayedMode = AppTheme.mode(context);
        removeAllViews();
        setOrientation(VERTICAL);
        setBackgroundColor(colors.background);

        LinearLayout heading = new LinearLayout(context);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(dp(12), dp(8), dp(16), dp(8));
        Button back = button("‹ Назад", onBack);
        heading.addView(back, new LayoutParams(dp(100), dp(48)));
        TextView title = label("Настройки", 23, colors.text);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setPadding(dp(16), 0, 0, 0);
        heading.addView(title, new LayoutParams(0, -2, 1));
        addView(heading, new LayoutParams(-1, -2));

        scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        content.setPadding(dp(16), dp(4), dp(16), dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, 0, 1));

        themeSettings();

        section("ПОИСК");
        TextView searchHint = label("Слова из адресной строки ищутся здесь. Адрес сайта открывается напрямую.", 14, colors.muted);
        searchHint.setPadding(0, 0, 0, dp(10));
        content.addView(searchHint);
        RadioGroup search = new RadioGroup(context);
        search.setOrientation(VERTICAL);
        search.setPadding(dp(8), dp(6), dp(8), dp(6));
        search.setBackground(shape(colors.panel));
        String[] values = {"google", "yandex", "duckduckgo"};
        String[] names = {"Google", "Яндекс", "DuckDuckGo"};
        String selected = prefs.getString("searchEngine", "google");
        int selectedId = 100;
        for (int i = 0; i < values.length; i++) {
            RadioButton option = new RadioButton(context);
            option.setId(100 + i);
            option.setText(names[i]);
            option.setTextColor(colors.text);
            option.setTextSize(16);
            option.setButtonTintList(toggleColors());
            option.setPadding(dp(8), 0, dp(8), 0);
            option.setMinHeight(dp(50));
            search.addView(option, new RadioGroup.LayoutParams(-1, -2));
            if (values[i].equals(selected)) selectedId = option.getId();
        }
        search.check(selectedId);
        search.setOnCheckedChangeListener((group, checked) -> {
            int index = checked - 100;
            if (index >= 0 && index < values.length)
                prefs.edit().putString("searchEngine", values[index]).apply();
        });
        content.addView(search, new LayoutParams(-1, -2));


        section("ГЛАВНЫЙ ЭКРАН");
        toggle("showHistory", true, "Показывать недавние страницы", "История открытых сайтов на главном экране.");
        toggle("showFavorites", true, "Показывать избранное", "Ваши сохранённые ссылки. Скрытие не удаляет их.");

        section("ИСТОРИЯ");
        toggle("saveHistory", true, "Сохранять историю", "Добавлять открытые страницы в недавние. При отключении старые записи останутся.");
        LinearLayout confirmation = new LinearLayout(context);
        confirmation.setOrientation(VERTICAL);
        confirmation.setPadding(dp(14), dp(12), dp(14), dp(12));
        confirmation.setBackground(shape(colors.panel));
        TextView question = label("Очистить список недавних?", 16, colors.text);
        question.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        confirmation.addView(question);
        TextView detail = label("Избранное и входы на сайты сохранятся.", 13, colors.muted);
        detail.setPadding(0, dp(6), 0, dp(12));
        confirmation.addView(detail);
        TextView clearResult = label("Список недавних очищен", 14, colors.accent);
        clearResult.setPadding(0, dp(10), 0, 0);
        clearResult.setVisibility(GONE);
        LinearLayout choices = new LinearLayout(context);
        LayoutParams firstChoice = new LayoutParams(0, dp(50), 1);
        firstChoice.rightMargin = dp(8);
        choices.addView(button("Очистить", () -> {
            new SiteStore(context).clearRecent();
            confirmation.setVisibility(GONE);
            clearResult.setVisibility(VISIBLE);
        }), firstChoice);
        choices.addView(button("Отмена", () -> confirmation.setVisibility(GONE)),
                new LayoutParams(0, dp(50), 1));
        confirmation.addView(choices);
        confirmation.setVisibility(GONE);
        Button clear = button("Очистить список недавних", () -> {
            clearResult.setVisibility(GONE);
            confirmation.setVisibility(VISIBLE);
            confirmation.post(() -> confirmation.requestRectangleOnScreen(
                    new android.graphics.Rect(0, 0, confirmation.getWidth(), confirmation.getHeight()), false));
        });
        content.addView(clear, new LayoutParams(-1, dp(50)));
        LayoutParams confirmationParams = new LayoutParams(-1, -2);
        confirmationParams.topMargin = dp(8);
        content.addView(confirmation, confirmationParams);
        content.addView(clearResult, new LayoutParams(-1, -2));

        section("БРАУЗЕР");
        toggle(SiteViewport.FIT_PREFERENCE, false, "Подгонять сайт по ширине",
                "Уменьшать широкие страницы до ширины окна. Выключено — прежний масштаб. Работает на телефоне и в машине.");

        section("В МАШИНЕ");
        toggle("autoFullscreenVideo", true, "Разворачивать видео автоматически",
                "При запуске ролика скрывать панели и разворачивать плеер на всю область AutoVideo. Картой Android Auto управляет система.");
        toggle("browserDesktopCarV2", true, "Версия сайтов для ПК", "Режим по умолчанию. Выбор для отдельных сайтов сохраняется.");
        toggle("hideCarBrowserChrome", true, "Скрывать панель браузера", "После открытия страницы. Адрес и управление доступны свайпом снизу.");

        if (onDiagnostics != null) {
            section("ПОДДЕРЖКА");
            content.addView(button("Диагностика", onDiagnostics), new LayoutParams(-1, dp(50)));
        }

        TextView saved = label("Настройки сохраняются сразу и используются на этом телефоне и в Android Auto.", 13, colors.muted);
        saved.setPadding(0, dp(14), 0, 0);
        content.addView(saved);
        scroll.post(() -> scroll.scrollTo(0, oldScroll));
    }

    public void refreshTheme() {
        if (colors != AppTheme.palette(getContext()) || !displayedMode.equals(AppTheme.mode(getContext()))) {
            rebuild();
        } else {
            layoutChoices.sync();
        }
    }

    @Override protected void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        refreshTheme();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        prefs.registerOnSharedPreferenceChangeListener(themeListener);
        refreshTheme();
    }

    @Override
    protected void onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(themeListener);
        super.onDetachedFromWindow();
    }

    private void themeSettings() {
        section("ОФОРМЛЕНИЕ");
        TextView layoutTitle = label("Компоновка главного экрана", 18, colors.text);
        layoutTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        layoutTitle.setPadding(0, 0, 0, dp(8));
        content.addView(layoutTitle);
        layoutChoices = new LayoutChoices();
        content.addView(layoutChoices, new LayoutParams(-1, -2));

        TextView paletteTitle = label("Цвет интерфейса", 16, colors.text);
        paletteTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        paletteTitle.setPadding(0, dp(14), 0, dp(8));
        content.addView(paletteTitle);
        content.addView(new PaletteChoices(), new LayoutParams(-1, -2));

        TextView modeTitle = label("Дневной и ночной режим", 16, colors.text);
        modeTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        modeTitle.setPadding(0, dp(10), 0, dp(4));
        content.addView(modeTitle);
        TextView hint = label("В автоматическом режиме палитра следует дневному или ночному режиму каждого экрана.", 14, colors.muted);
        hint.setPadding(0, 0, 0, dp(10));
        content.addView(hint);
        RadioGroup choices = new RadioGroup(getContext());
        choices.setOrientation(VERTICAL);
        choices.setPadding(dp(8), dp(6), dp(8), dp(6));
        choices.setBackground(shape(colors.panel));
        String[] values = {AppTheme.AUTO, AppTheme.LIGHT, AppTheme.DARK};
        String[] names = {"Автоматическая", "Светлая", "Тёмная"};
        String selected = AppTheme.mode(getContext());
        for (int i = 0; i < values.length; i++) {
            RadioButton option = new RadioButton(getContext());
            option.setId(View.generateViewId());
            option.setTag(values[i]);
            option.setText(names[i]);
            option.setTextColor(colors.text);
            option.setTextSize(16);
            option.setButtonTintList(toggleColors());
            option.setPadding(dp(8), 0, dp(8), 0);
            option.setMinHeight(dp(50));
            choices.addView(option, new RadioGroup.LayoutParams(-1, -2));
            if (values[i].equals(selected)) choices.check(option.getId());
        }
        choices.setOnCheckedChangeListener((group, checked) -> {
            RadioButton choice = group.findViewById(checked);
            if (choice != null) AppTheme.setMode(getContext(), (String) choice.getTag());
        });
        content.addView(choices, new LayoutParams(-1, -2));
    }

    private final class LayoutChoices extends RadioGroup {
        private final Drawable[] glyphs = new Drawable[AppTheme.Layout.values().length];
        private boolean arranged;

        LayoutChoices() {
            super(SettingsPanel.this.getContext());
            for (AppTheme.Layout layout : AppTheme.Layout.values()) {
                glyphs[layout.ordinal()] = layoutGlyph(layout);
                RadioButton option = new RadioButton(getContext());
                option.setId(View.generateViewId());
                option.setTag(layout);
                option.setText(layout.label);
                option.setTextSize(16);
                option.setTextColor(colors.text);
                option.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                option.setAllCaps(false);
                option.setButtonDrawable(null);
                option.setCompoundDrawablePadding(dp(5));
                option.setPadding(dp(8), dp(6), dp(8), dp(6));
                option.setBackground(layoutButtonBackground());
                addView(option);
            }
            sync();
            setOnCheckedChangeListener((group, checked) -> {
                RadioButton choice = group.findViewById(checked);
                if (choice != null && choice.getTag() != AppTheme.layout(getContext())) {
                    AppTheme.setLayout(getContext(), (AppTheme.Layout) choice.getTag());
                }
            });
        }

        void sync() {
            AppTheme.Layout selected = AppTheme.layout(getContext());
            RadioButton choice = findViewWithTag(selected);
            if (choice != null && !choice.isChecked()) check(choice.getId());
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            float scale = Math.max(1f, getResources().getConfiguration().fontScale);
            boolean horizontal = MeasureSpec.getSize(widthSpec) >= dp(Math.round(280 * scale));
            if (!arranged || horizontal != (getOrientation() == HORIZONTAL)) {
                setOrientation(horizontal ? HORIZONTAL : VERTICAL);
                for (int i = 0; i < getChildCount(); i++) {
                    RadioButton choice = (RadioButton) getChildAt(i);
                    Drawable glyph = glyphs[((AppTheme.Layout) choice.getTag()).ordinal()];
                    choice.setGravity(horizontal ? Gravity.CENTER : Gravity.START | Gravity.CENTER_VERTICAL);
                    choice.setMinHeight(dp(horizontal ? 68 : 50));
                    choice.setCompoundDrawablesRelative(null, horizontal ? glyph : null, horizontal ? null : glyph, null);
                    RadioGroup.LayoutParams size = (RadioGroup.LayoutParams) choice.getLayoutParams();
                    size.width = horizontal ? 0 : LayoutParams.MATCH_PARENT;
                    size.height = LayoutParams.WRAP_CONTENT;
                    size.weight = horizontal ? 1f : 0f;
                    size.setMarginStart(i > 0 && horizontal ? dp(6) : 0);
                    size.topMargin = i > 0 && !horizontal ? dp(4) : 0;
                    choice.setLayoutParams(size);
                }
                arranged = true;
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    private Drawable layoutButtonBackground() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, layoutShape(colors.accentSurface, colors.text, 3));
        states.addState(new int[]{android.R.attr.state_checked}, layoutShape(colors.accentSurface, colors.accent, 2));
        states.addState(new int[]{}, layoutShape(colors.panel, colors.border, 1));
        return new RippleDrawable(ColorStateList.valueOf(colors.ripple), states, null);
    }

    private GradientDrawable layoutShape(int fill, int border, int strokeWidth) {
        GradientDrawable card = shape(fill);
        card.setCornerRadius(dp(8));
        card.setStroke(dp(strokeWidth), border);
        return card;
    }

    /** A small plan of the dashboard, drawn in a 36 by 20 dp box. */
    private Drawable layoutGlyph(AppTheme.Layout layout) {
        int[][] cells = switch (layout) {
            case TILES -> new int[][]{{0,0,16,9}, {20,0,36,9}, {0,12,16,20}, {20,12,36,20}};
            case LIST -> new int[][]{{0,0,36,4}, {0,8,36,12}, {0,16,36,20}};
            case CONSOLE -> new int[][]{{0,0,11,20}, {15,0,36,8}, {15,12,36,20}};
        };
        Drawable[] blocks = new Drawable[cells.length];
        for (int i = 0; i < cells.length; i++) {
            GradientDrawable block = new GradientDrawable();
            block.setColor(i == 0 ? colors.accent : colors.muted);
            block.setCornerRadius(dp(1));
            blocks[i] = block;
        }
        LayerDrawable glyph = new LayerDrawable(blocks);
        for (int i = 0; i < cells.length; i++) {
            int[] rect = cells[i];
            glyph.setLayerInset(i, dp(rect[0]), dp(rect[1]), dp(36 - rect[2]), dp(20 - rect[3]));
        }
        glyph.setBounds(0, 0, dp(36), dp(20));
        return glyph;
    }

    /** Two generous columns, or one when the projected area becomes narrow. */
    private final class PaletteChoices extends LinearLayout {
        private final List<RadioButton> options = new ArrayList<>();
        private int columns = 1;

        PaletteChoices() {
            super(SettingsPanel.this.getContext());
            setOrientation(VERTICAL);
            for (AppTheme.Style style : AppTheme.Style.values()) {
                AppTheme.Palette preview = AppTheme.palette(style, colors.dark);
                RadioButton option = new RadioButton(getContext());
                option.setId(View.generateViewId());
                option.setTag(style);
                option.setText(style.label);
                option.setTextColor(preview.text);
                option.setTextSize(16);
                option.setAllCaps(false);
                option.setMinHeight(dp(52));
                option.setPadding(dp(12), dp(10), dp(12), dp(10));
                option.setButtonTintList(new ColorStateList(
                        new int[][]{{android.R.attr.state_checked}, {}},
                        new int[]{preview.accent, preview.muted}));
                option.setCompoundDrawables(null, null, swatch(preview), null);
                option.setCompoundDrawablePadding(dp(8));
                option.setContentDescription("Цвет интерфейса " + style.label);
                option.setOnClickListener(view -> {
                    AppTheme.setStyle(getContext(), style);
                    updateSelection();
                });
                options.add(option);
            }
            updateSelection();
            arrange();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int next = MeasureSpec.getSize(widthSpec) >= dp(360) ? 2 : 1;
            if (next != columns) {
                columns = next;
                arrange();
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        private void arrange() {
            removeAllViews();
            for (RadioButton option : options) {
                if (option.getParent() instanceof LinearLayout parent) parent.removeView(option);
            }
            for (int index = 0; index < options.size(); index += columns) {
                LinearLayout row = new LinearLayout(getContext());
                for (int column = 0; column < columns && index + column < options.size(); column++) {
                    LayoutParams params = new LayoutParams(0, -1, 1);
                    if (column + 1 < columns) params.setMarginEnd(dp(8));
                    row.addView(options.get(index + column), params);
                }
                LayoutParams params = new LayoutParams(-1, -2);
                params.bottomMargin = dp(8);
                addView(row, params);
            }
        }

        private void updateSelection() {
            AppTheme.Style selected = AppTheme.style(getContext());
            for (RadioButton option : options) {
                AppTheme.Style style = (AppTheme.Style) option.getTag();
                AppTheme.Palette preview = AppTheme.palette(style, colors.dark);
                boolean checked = style == selected;
                option.setChecked(checked);
                GradientDrawable card = shape(preview.panel);
                card.setStroke(dp(checked ? 2 : 1), checked ? preview.accent : colors.border);
                option.setBackground(new RippleDrawable(ColorStateList.valueOf(preview.ripple), card, null));
            }
        }
    }

    private Drawable swatch(AppTheme.Palette preview) {
        int[] values = {preview.background, preview.accentSurface, preview.accent};
        Drawable[] chips = new Drawable[values.length];
        for (int i = 0; i < values.length; i++) {
            GradientDrawable chip = shape(values[i]);
            chip.setCornerRadius(dp(6));
            chip.setStroke(dp(1), preview.border);
            chips[i] = chip;
        }
        LayerDrawable swatch = new LayerDrawable(chips);
        for (int i = 0; i < chips.length; i++)
            swatch.setLayerInset(i, dp(i * 18), 0, dp((chips.length - i - 1) * 18), 0);
        swatch.setBounds(0, 0, dp(52), dp(16));
        return swatch;
    }

    private void section(String text) {
        TextView title = label(text, 12, colors.muted);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setLetterSpacing(.08f);
        title.setPadding(0, dp(22), 0, dp(10));
        content.addView(title);
    }

    private void toggle(String key, boolean defaultValue, String title, String description) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(10), dp(12));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(colors.ripple), shape(colors.panel), null));
        LinearLayout words = new LinearLayout(getContext());
        words.setOrientation(VERTICAL);
        TextView name = label(title, 16, colors.text);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        words.addView(name);
        TextView hint = label(description, 13, colors.muted);
        hint.setPadding(0, dp(4), dp(8), 0);
        words.addView(hint);
        row.addView(words, new LayoutParams(0, -2, 1));
        Switch control = new Switch(getContext());
        control.setContentDescription(title);
        control.setThumbTintList(toggleColors());
        control.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{(colors.accent & 0x00FFFFFF) | 0x80000000, colors.controlTrack}));
        control.setChecked(prefs.getBoolean(key, defaultValue));
        control.setMinHeight(dp(48));
        control.setOnCheckedChangeListener((button, checked) -> prefs.edit().putBoolean(key, checked).apply());
        row.addView(control, new LayoutParams(-2, dp(48)));
        row.setOnClickListener(view -> control.toggle());
        LayoutParams params = new LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        content.addView(row, params);
    }

    private Button button(String title, Runnable action) {
        Button button = new Button(getContext());
        button.setText(title);
        button.setTextColor(colors.text);
        button.setTextSize(15);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(colors.ripple), shape(colors.panel), null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(getContext());
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        return label;
    }

    private ColorStateList toggleColors() {
        return new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{colors.accent, colors.muted});
    }

    private GradientDrawable shape(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(14));
        return shape;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
