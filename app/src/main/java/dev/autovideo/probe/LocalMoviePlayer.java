package dev.autovideo.probe;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Player for a user-selected document on either the phone or the projected display. */
final class LocalMoviePlayer extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private static final int CHECKPOINT_MS = 5_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final LocalVideoLibrary library;
    private final Uri uri;
    private final TextureView picture;
    private final LinearLayout header, controls;
    private final TextView message, time;
    private final Button play, enableSound;
    private final SeekBar timeline;
    private final AudioManager audio;
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
    private final AudioFocusRequest focusRequest;
    private CancellationSignal openingFile;
    private MediaPlayer player;
    private Surface surface;
    private boolean hostActive, playWhenReady, hasFocus, transientLoss, playingSilently;
    private boolean prepared, completed, failed, released, dragging;
    private int duration, position, lastSaved;
    // Android may complete an older seek after the user has chosen a new target.
    private int requestedSeek = -1, issuedSeek = -1;

    private final Runnable hideControls = () -> setControls(false);
    private final Runnable progress = new Runnable() {
        @Override public void run() {
            if (!prepared || !player.isPlaying()) return;
            readPosition();
            if (!headerVisible() || Math.abs(position - lastSaved) >= CHECKPOINT_MS) savePosition();
            updateTime();
            scheduleProgress();
        }
    };

    LocalMoviePlayer(Context context, Uri video, String title, boolean playWhenReady, Runnable back) {
        super(context);
        uri = video;
        library = new LocalVideoLibrary(context);
        position = lastSaved = (int) Math.min(Integer.MAX_VALUE, library.position(uri));
        this.playWhenReady = playWhenReady;
        audio = context.getSystemService(AudioManager.class);
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes).setOnAudioFocusChangeListener(this::audioFocusChanged, main)
                .build();

        setBackgroundColor(Color.BLACK);
        picture = new TextureView(context);
        picture.setSurfaceTextureListener(this);
        addView(picture, new LayoutParams(-1, -1));
        setOnClickListener(v -> setControls(!headerVisible()));

        message = label("Открываем видео…", 17);
        message.setGravity(Gravity.CENTER);
        addView(message, new LayoutParams(-1, -2, Gravity.CENTER));
        header = bar();
        Button goBack = button("Назад", back);
        header.addView(goBack);
        TextView name = label(title, 16);
        name.setPadding(dp(8), 0, dp(8), 0);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        enableSound = button("Вкл. звук", () -> {
            playingSilently = false;
            startIfReady();
            setControls(true);
        });
        enableSound.setContentDescription("Видео без звука. Нажмите, чтобы включить звук.");
        enableSound.setVisibility(GONE);
        header.addView(enableSound);
        addView(header, new LayoutParams(-1, -2, Gravity.TOP));

        controls = bar();
        play = button("", this::togglePlayback);
        controls.addView(play);
        timeline = new SeekBar(context);
        timeline.setContentDescription("Позиция фильма");
        timeline.setEnabled(false);
        controls.addView(timeline, new LinearLayout.LayoutParams(0, dp(48), 1));
        time = label("", 13);
        time.setPadding(0, 0, dp(8), 0);
        controls.addView(time);
        addView(controls, new LayoutParams(-1, -2, Gravity.BOTTOM));
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                main.removeCallbacks(hideControls);
            }
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user) {
                    showTime(value);
                    // Keyboard and accessibility actions do not send touch tracking callbacks.
                    if (!dragging) seek(value);
                }
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                seek(bar.getProgress());
                setControls(true);
            }
        });
        refreshTheme();
        updatePlayButton();
    }

    void refreshTheme() {
        // Playback controls use the dark variant even when the dashboard is in daylight.
        AppTheme.Palette colors = AppTheme.palette(AppTheme.style(getContext()), true);
        int overlay = (colors.panel & 0x00ffffff) | 0xe6000000;
        header.setBackgroundColor(overlay);
        controls.setBackgroundColor(overlay);
        ColorStateList accent = ColorStateList.valueOf(colors.accent);
        timeline.setProgressTintList(accent);
        timeline.setThumbTintList(accent);
        timeline.setProgressBackgroundTintList(ColorStateList.valueOf(colors.controlTrack));
    }

    boolean wantsPlayback() { return playWhenReady; }

    void onHostResume() {
        if (released) return;
        hostActive = true;
        openIfPossible();
        startIfReady();
    }

    void onHostPause() {
        hostActive = false;
        pauseDecoder();
        abandonFocus();
    }

    void release() {
        if (released) return;
        released = true;
        closeDecoder();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        openIfPossible();
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        if (prepared) fitPicture(player.getVideoWidth(), player.getVideoHeight());
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        closeDecoder();
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) { }

    private void openIfPossible() {
        if (!hostActive || released || failed || player != null || !picture.isAvailable()) return;
        MediaPlayer opening = new MediaPlayer();
        player = opening;
        opening.setAudioAttributes(attributes);
        surface = new Surface(picture.getSurfaceTexture());
        opening.setSurface(surface);
        opening.setOnPreparedListener(mp -> {
            if (mp != player) return;
            prepared = true;
            duration = Math.max(0, mp.getDuration());
            timeline.setMax(duration);
            timeline.setEnabled(duration > 0);
            message.setVisibility(GONE);
            fitPicture(mp.getVideoWidth(), mp.getVideoHeight());
            if (duration > 0 && position >= duration) position = 0;
            if (position > 0 && duration > 0) seek(position);
            else startIfReady();
            updateTime();
        });
        opening.setOnSeekCompleteListener(mp -> {
            if (mp != player || issuedSeek == -1) return;
            int finished = issuedSeek;
            issuedSeek = -1;
            if (requestedSeek != finished) {
                issueSeek();
                return;
            }
            requestedSeek = -1;
            startIfReady();
            updateTime();
        });
        opening.setOnVideoSizeChangedListener((mp, w, h) -> {
            if (mp == player) fitPicture(w, h);
        });
        opening.setOnCompletionListener(mp -> {
            if (mp != player || requestedSeek >= 0) return;
            completed = true;
            playWhenReady = false;
            position = 0;
            savePosition();
            abandonFocus();
            setKeepScreenOn(false);
            updateTime();
            updatePlayButton();
            setControls(true);
        });
        opening.setOnErrorListener((mp, what, extra) -> {
            if (mp == player) reportError();
            return true;
        });
        ContentResolver resolver = getContext().getContentResolver();
        CancellationSignal cancel = new CancellationSignal();
        openingFile = cancel;
        FILES.execute(() -> {
            try {
                AssetFileDescriptor file = resolver.openAssetFileDescriptor(uri, "r", cancel);
                main.post(() -> prepareFile(opening, file));
            } catch (IOException | RuntimeException error) {
                main.post(() -> { if (opening == player) reportError(); });
            }
        });
    }

    private void prepareFile(MediaPlayer opening, AssetFileDescriptor file) {
        try (AssetFileDescriptor source = file) {
            if (player != opening) return;
            openingFile = null;
            if (source == null) {
                reportError();
                return;
            }
            opening.setDataSource(source);
            opening.prepareAsync();
        } catch (IOException | RuntimeException error) {
            if (opening == player) reportError();
        }
    }

    private void fitPicture(int width, int height) {
        int viewWidth = picture.getWidth(), viewHeight = picture.getHeight();
        if (width <= 0 || height <= 0 || viewWidth == 0 || viewHeight == 0) return;
        float ratio = (width / (float) height) / (viewWidth / (float) viewHeight);
        Matrix matrix = new Matrix();
        matrix.setScale(Math.min(1f, ratio), Math.min(1f, 1f / ratio), viewWidth / 2f, viewHeight / 2f);
        picture.setTransform(matrix);
    }

    private void togglePlayback() {
        if (failed) {
            failed = false;
            playWhenReady = true;
            message.setText("Открываем видео…");
            openIfPossible();
        } else {
            playWhenReady = !playWhenReady;
            if (playWhenReady) {
                if (completed) seek(0);
                else startIfReady();
            } else {
                pauseDecoder();
                abandonFocus();
            }
        }
        updatePlayButton();
        setControls(true);
    }

    private void startIfReady() {
        if (!prepared || !hostActive || !playWhenReady || transientLoss || requestedSeek >= 0) return;
        if (!hasFocus && !playingSilently) {
            // The projected activity can be ineligible for audio focus even while visible.
            hasFocus = audio != null
                    && audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            playingSilently = !hasFocus;
            float volume = hasFocus ? 1f : 0f;
            player.setVolume(volume, volume);
            enableSound.setVisibility(playingSilently ? VISIBLE : GONE);
        }
        message.setVisibility(GONE);
        if (!player.isPlaying()) player.start();
        setKeepScreenOn(true);
        scheduleProgress();
        scheduleHide();
    }

    private void audioFocusChanged(int change) {
        if (!hasFocus || released) return;
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            transientLoss = false;
            startIfReady();
        } else if (change < 0) {
            transientLoss = true;
            pauseDecoder();
            if (change == AudioManager.AUDIOFOCUS_LOSS) {
                playWhenReady = false;
                abandonFocus();
                updatePlayButton();
            }
            setControls(true);
        }
    }

    private void abandonFocus() {
        if (hasFocus && audio != null) audio.abandonAudioFocusRequest(focusRequest);
        hasFocus = false;
        transientLoss = false;
        playingSilently = false;
        enableSound.setVisibility(GONE);
    }

    private void pauseDecoder() {
        main.removeCallbacks(progress);
        main.removeCallbacks(hideControls);
        if (prepared) {
            if (player.isPlaying()) player.pause();
            readPosition();
            savePosition();
        }
        setKeepScreenOn(false);
    }

    private void closeDecoder() {
        if (openingFile != null) {
            openingFile.cancel();
            openingFile = null;
        }
        pauseDecoder();
        abandonFocus();
        prepared = false;
        requestedSeek = issuedSeek = -1;
        if (player != null) {
            player.release();
            player = null;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
        timeline.setEnabled(false);
    }

    private void reportError() {
        // An errored MediaPlayer no longer accepts position or playback queries.
        prepared = false;
        savePosition();
        closeDecoder();
        failed = true;
        playWhenReady = false;
        message.setText("Не удалось открыть фильм. Проверьте доступ к файлу и его формат.");
        message.setVisibility(VISIBLE);
        updatePlayButton();
        setControls(true);
    }

    private void seek(int millis) {
        if (!prepared || duration <= 0) return;
        completed = false;
        position = requestedSeek = Math.max(0, Math.min(millis, duration - 1));
        savePosition();
        if (issuedSeek < 0) issueSeek();
    }

    private void issueSeek() {
        issuedSeek = requestedSeek;
        player.seekTo(issuedSeek, MediaPlayer.SEEK_CLOSEST);
    }

    private void readPosition() {
        if (!completed && requestedSeek < 0) position = Math.max(0, player.getCurrentPosition());
    }

    private void savePosition() {
        if (position == lastSaved) return;
        library.savePosition(uri, position);
        lastSaved = position;
    }

    private void setControls(boolean visible) {
        header.setVisibility(visible ? VISIBLE : GONE);
        controls.setVisibility(visible ? VISIBLE : GONE);
        if (visible) {
            if (prepared) readPosition();
            updateTime();
        }
        if (prepared && player.isPlaying()) scheduleProgress();
        scheduleHide();
    }

    private void scheduleProgress() {
        main.removeCallbacks(progress);
        main.postDelayed(progress, headerVisible() ? 500 : CHECKPOINT_MS);
    }

    private boolean headerVisible() { return header.getVisibility() == VISIBLE; }

    private void scheduleHide() {
        main.removeCallbacks(hideControls);
        if (headerVisible() && !dragging && prepared && player.isPlaying()) {
            main.postDelayed(hideControls, 3500);
        }
    }

    private void updatePlayButton() {
        play.setText(failed ? "Повторить" : playWhenReady ? "Пауза" : completed ? "Сначала" : "Смотреть");
    }

    private void updateTime() {
        if (dragging || !headerVisible()) return;
        int shown = completed ? duration : position;
        timeline.setProgress(shown);
        showTime(shown);
    }

    private void showTime(int millis) {
        time.setText(DateUtils.formatElapsedTime(millis / 1000L) + " / "
                + DateUtils.formatElapsedTime(duration / 1000L));
    }

    private LinearLayout bar() {
        LinearLayout bar = new LinearLayout(getContext());
        bar.setGravity(Gravity.CENTER_VERTICAL);
        return bar;
    }

    private TextView label(String value, int size) {
        TextView label = new TextView(getContext());
        label.setText(value);
        label.setTextColor(Color.WHITE);
        label.setTextSize(size);
        return label;
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(getContext(), null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setMinHeight(dp(48));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
