package dev.autovideo.probe;

import android.content.Context;
import android.content.res.Configuration;

/** Native appearance preferences shared by the phone and projected screen. */
public final class AppTheme {
    public static final String KEY = "themeMode";
    public static final String STYLE_KEY = "themeStyle";
    public static final String KEY_LAYOUT = "homeLayout";
    public static final String AUTO = "auto";
    public static final String LIGHT = "light";
    public static final String DARK = "dark";

    enum Layout {
        TILES("Плитки"), LIST("Список"), CONSOLE("Консоль");

        final String label;
        Layout(String label) { this.label = label; }
    }

    // The enum names are persisted by older installations.
    public enum Style {
        MINT("Хвоя",
                new Palette(false, 0xFFF0F3F1, 0xFFFBFDFC, 0xFFCAD5CF, 0xFF17221D, 0xFF4D6056,
                        0xFF2D6452, 0xFFDDEAE2, 0x262D6452, 0xFF923A26, 0xFF87998E),
                new Palette(true, 0xFF101513, 0xFF1C2420, 0xFF34413B, 0xFFF0F4F1, 0xFFB1BFB6,
                        0xFFA1CAB0, 0xFF26392E, 0x2DA1CAB0, 0xFFF1B597, 0xFF65766B)),
        OCEAN("Сталь",
                new Palette(false, 0xFFEDF1F4, 0xFFFAFCFD, 0xFFC7D2DA, 0xFF18242F, 0xFF4E606D,
                        0xFF375E7B, 0xFFDFE9F1, 0x26375E7B, 0xFF943C2A, 0xFF8496A4),
                new Palette(true, 0xFF10161C, 0xFF1C252D, 0xFF35414D, 0xFFEFF4F8, 0xFFAFBDCA,
                        0xFFA9C7E0, 0xFF283848, 0x2DA9C7E0, 0xFFF0B599, 0xFF627484)),
        AMBER("Янтарь",
                new Palette(false, 0xFFF3F0E9, 0xFFFDFBF7, 0xFFD8CDBA, 0xFF29251D, 0xFF645A48,
                        0xFF875200, 0xFFF4E6CE, 0x26875200, 0xFF913C27, 0xFF978B76),
                new Palette(true, 0xFF191714, 0xFF27231D, 0xFF464034, 0xFFF5F1E9, 0xFFC4BBAB,
                        0xFFEAB96E, 0xFF3C3020, 0x2DEAB96E, 0xFFFFB299, 0xFF7A715E)),
        PLUM("Графит",
                new Palette(false, 0xFFEFF0F0, 0xFFFCFCFC, 0xFFCCCFD0, 0xFF1B1E20, 0xFF53595C,
                        0xFF4C565B, 0xFFE0E4E5, 0x264C565B, 0xFF963B27, 0xFF8B9295),
                new Palette(true, 0xFF121415, 0xFF202324, 0xFF393D3F, 0xFFF2F4F5, 0xFFB6BDBF,
                        0xFFCBD2D5, 0xFF303639, 0x2DCBD2D5, 0xFFF0B49C, 0xFF70777A));

        final String label;
        private final Palette day, night;

        Style(String label, Palette day, Palette night) {
            this.label = label;
            this.day = day;
            this.night = night;
        }
    }

    private AppTheme() { }

    static boolean isThemeKey(String key) {
        return KEY.equals(key) || STYLE_KEY.equals(key) || KEY_LAYOUT.equals(key);
    }

    static Layout layout(Context context) {
        String stored = context.getSharedPreferences("probe", Context.MODE_PRIVATE).getString(KEY_LAYOUT, null);
        for (Layout layout : Layout.values()) {
            if (layout.name().equals(stored)) return layout;
        }
        return Layout.LIST;
    }

    static void setLayout(Context context, Layout layout) {
        context.getSharedPreferences("probe", Context.MODE_PRIVATE).edit()
                .putString(KEY_LAYOUT, layout.name()).apply();
    }

    static Style style(Context context) {
        String value = context.getSharedPreferences("probe", Context.MODE_PRIVATE)
                .getString(STYLE_KEY, Style.MINT.name());
        try {
            return Style.valueOf(value);
        } catch (IllegalArgumentException unknown) {
            return Style.MINT;
        }
    }

    static void setStyle(Context context, Style style) {
        context.getSharedPreferences("probe", Context.MODE_PRIVATE).edit()
                .putString(STYLE_KEY, style.name()).apply();
    }

    public static String mode(Context context) {
        String value = context.getSharedPreferences("probe", Context.MODE_PRIVATE).getString(KEY, AUTO);
        return LIGHT.equals(value) || DARK.equals(value) ? value : AUTO;
    }

    public static void setMode(Context context, String mode) {
        String value = LIGHT.equals(mode) || DARK.equals(mode) ? mode : AUTO;
        context.getSharedPreferences("probe", Context.MODE_PRIVATE).edit().putString(KEY, value).apply();
    }

    public static Palette palette(Context context) {
        String mode = mode(context);
        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return palette(style(context), DARK.equals(mode) || (AUTO.equals(mode) && night));
    }

    static Palette palette(Style style, boolean dark) {
        return dark ? style.night : style.day;
    }

    public static final class Palette {
        public final boolean dark;
        public final int background, panel, border, text, muted, accent, accentSurface, ripple, error, controlTrack;

        private Palette(boolean dark, int background, int panel, int border, int text, int muted,
                        int accent, int accentSurface, int ripple, int error, int controlTrack) {
            this.dark = dark;
            this.background = background;
            this.panel = panel;
            this.border = border;
            this.text = text;
            this.muted = muted;
            this.accent = accent;
            this.accentSurface = accentSurface;
            this.ripple = ripple;
            this.error = error;
            this.controlTrack = controlTrack;
        }
    }
}
