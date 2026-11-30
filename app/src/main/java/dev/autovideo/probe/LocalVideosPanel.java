package dev.autovideo.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;

/** The phone selects sources. Both displays read the same library. */
final class LocalVideosPanel extends LinearLayout {
    private static final ExecutorService SCANS = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LocalVideoLibrary library;
    private final SharedPreferences sources;
    private final Runnable back, addFolder, addVideo;
    private final BiConsumer<Uri, String> play;
    private final SharedPreferences.OnSharedPreferenceChangeListener sourceChanged = (prefs, key) -> {
        if (LocalVideoLibrary.SOURCES.equals(key)) refresh();
    };
    private final MoviesAdapter adapter = new MoviesAdapter();
    private List<LocalVideoLibrary.Video> videos = Collections.emptyList();
    private AppTheme.Palette colors;
    private TextView status;
    private String message = "Загружаем список…";
    private boolean warning;
    private CancellationSignal scan;

    LocalVideosPanel(Context context, Runnable back, Runnable addFolder, Runnable addVideo,
                     BiConsumer<Uri, String> play) {
        super(context);
        this.back = back;
        this.addFolder = addFolder;
        this.addVideo = addVideo;
        this.play = play;
        library = new LocalVideoLibrary(context);
        sources = context.getSharedPreferences(LocalVideoLibrary.PREFS, Context.MODE_PRIVATE);
        setOrientation(VERTICAL);
        refreshTheme();
    }

    void refreshTheme() {
        AppTheme.Palette palette = AppTheme.palette(getContext());
        if (palette == colors) return;
        colors = palette;
        removeAllViews();
        setBackgroundColor(colors.background);
        setPadding(dp(12), dp(6), dp(12), 0);

        LinearLayout header = new LinearLayout(getContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView home = action("‹", back);
        home.setTextSize(27);
        home.setContentDescription("На главный экран");
        header.addView(home, new LayoutParams(dp(48), dp(48)));
        TextView title = label("Мои видео", 22, colors.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(12), 0, dp(4), 0);
        header.addView(title, new LayoutParams(0, -2, 1));
        TextView reload = action("↻", this::refresh);
        reload.setContentDescription("Обновить список видео");
        reload.setTextSize(24);
        header.addView(reload, new LayoutParams(dp(48), dp(48)));
        addView(header, new LayoutParams(-1, -2));

        if (addFolder != null && addVideo != null) {
            LinearLayout actions = new LinearLayout(getContext());
            actions.setPadding(0, dp(8), 0, 0);
            LayoutParams first = new LayoutParams(0, -2, 1);
            first.rightMargin = dp(8);
            actions.addView(action("Добавить папку", addFolder), first);
            actions.addView(action("Добавить видео", addVideo), new LayoutParams(0, -2, 1));
            addView(actions, new LayoutParams(-1, -2));
        }

        status = label("", 15, colors.muted);
        status.setPadding(dp(4), dp(12), dp(4), dp(6));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(status, new LayoutParams(-1, -2));
        showStatus();

        ListView list = new ListView(getContext());
        list.setPadding(0, dp(8), 0, dp(8));
        list.setClipToPadding(false);
        list.setDivider(new ColorDrawable(colors.background));
        list.setDividerHeight(dp(6));
        list.setSelector(new ColorDrawable(colors.ripple));
        list.setDrawSelectorOnTop(true);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, index, id) -> {
            LocalVideoLibrary.Video video = adapter.getItem(index);
            play.accept(video.uri, video.title);
        });
        addView(list, new LayoutParams(-1, 0, 1));
    }

    @Override protected void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        refreshTheme();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        sources.registerOnSharedPreferenceChangeListener(sourceChanged);
        refreshTheme();
        refresh();
    }

    @Override protected void onDetachedFromWindow() {
        sources.unregisterOnSharedPreferenceChangeListener(sourceChanged);
        if (scan != null) scan.cancel();
        scan = null;
        super.onDetachedFromWindow();
    }

    void refresh() {
        if (!isAttachedToWindow()) return;
        if (scan != null) scan.cancel();
        CancellationSignal request = new CancellationSignal();
        scan = request;
        SCANS.execute(() -> {
            try {
                LocalVideoLibrary.Listing listing = library.list(request);
                main.post(() -> {
                    if (scan != request) return;
                    scan = null;
                    videos = listing.videos;
                    warning = listing.unavailableSources > 0;
                    if (warning) {
                        message = "Часть файлов недоступна. Проверьте выбранные файлы и папки на телефоне.";
                    } else if (videos.isEmpty()) {
                        message = addVideo != null
                                ? "Видео пока нет. Добавьте фильм или папку с видео."
                                : "Видео пока нет. Откройте «Мои видео» на телефоне и добавьте фильм или папку.";
                    } else {
                        message = "";
                    }
                    showStatus();
                    adapter.notifyDataSetChanged();
                });
            } catch (RuntimeException error) {
                if (request.isCanceled()) return;
                main.post(() -> {
                    if (scan != request) return;
                    scan = null;
                    warning = true;
                    message = "Не удалось прочитать список видео. Проверьте доступ к файлам на телефоне и обновите список.";
                    showStatus();
                });
            }
        });
    }

    private void showStatus() {
        status.setText(message);
        status.setTextColor(warning ? colors.error : colors.muted);
        status.setVisibility(message.isEmpty() ? GONE : VISIBLE);
    }

    private final class MoviesAdapter extends BaseAdapter {
        @Override public int getCount() { return videos.size(); }
        @Override public LocalVideoLibrary.Video getItem(int position) { return videos.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            MovieRow row = recycled == null ? new MovieRow() : (MovieRow) recycled;
            LocalVideoLibrary.Video video = getItem(position);
            row.title.setText(video.title);
            long seconds = library.position(video.uri) / 1000;
            row.progress.setText(seconds > 0 ? "Продолжить с " + DateUtils.formatElapsedTime(seconds) : "");
            row.progress.setVisibility(seconds > 0 ? VISIBLE : GONE);
            return row;
        }
    }

    private final class MovieRow extends LinearLayout {
        final TextView title, progress;

        MovieRow() {
            super(LocalVideosPanel.this.getContext());
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(54));
            setPadding(dp(14), dp(8), dp(14), dp(8));
            setBackground(shape(colors.panel));
            title = label("", 17, colors.text);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            addView(title);
            progress = label("", 14, colors.accent);
            addView(progress);
        }
    }

    private TextView action(String text, Runnable callback) {
        TextView view = label(text, 15, colors.text);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setPadding(dp(6), dp(4), dp(6), dp(4));
        view.setFocusable(true);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(colors.ripple), shape(colors.panel), null));
        view.setOnClickListener(v -> callback.run());
        return view;
    }

    private GradientDrawable shape(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(14));
        return shape;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(getContext());
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        return label;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
