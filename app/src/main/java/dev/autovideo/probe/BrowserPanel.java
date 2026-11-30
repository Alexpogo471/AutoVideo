package dev.autovideo.probe;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared browser UI for a phone Activity and a legacy car ContextWrapper. */
public final class BrowserPanel {
    private AppTheme.Palette palette;
    private int BG;
    private int TEXT;
    private int MUTED;
    private final Context context;
    private final boolean carMode;
    private final SharedPreferences prefs;
    private final TvControlFrame root;
    private final LinearLayout normal;
    private final LinearLayout controls;
    private final FrameLayout pageArea;
    private final EditText address;
    private final LinearLayout addressRow;
    private final Button addressSubmit;
    private Consumer<View> phoneMenuListener;
    private final TextView status;
    private final LinearLayout tvControls;
    private final SiteStore siteStore;
    private HomeDashboard dashboard;
    private Consumer<Boolean> phoneVideoPicker;
    private LocalVideosPanel localVideos;
    private LocalMoviePlayer localPlayer;
    private Uri localMovieUri;
    private String localMovieTitle;
    private static final String CAR_SESSION = "carInterruptedSessionV1";
    private static final long CAR_SESSION_TTL = 120_000;
    private int sessionGeneration;
    private boolean firstResume = true;
    private boolean pauseCapturePending;
    private boolean documentHoldCandidate;
    private boolean heldCarDocument;
    private boolean restoringSameDocument;
    private JSONObject pendingCarSession;
    private WebPlaybackState checkpoint;
    private WebPlaybackState restoringWeb;
    private int restoreAttempts;
    private final Runnable checkpointTask = this::captureCheckpoint;
    private final Runnable restoreTask = this::applyWebRestore;
    private final Runnable pausedWebUnload = this::unloadInterruptedWeb;
    private final Runnable heldDocumentMonitor = this::checkHeldDocument;
    private final Runnable delayedCarResume = () -> {
        pauseCapturePending = false;
        resumeCarSession();
    };
    private final android.os.Handler browserHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable persistCookies = () -> CookieManager.getInstance().flush();
    private final Runnable resizeViewport = () -> applySiteViewport(this.web.getUrl());
    private WebView web;
    private VideoFullscreen videoFullscreen;
    private CarInputBridge carInput;
    private WebFieldEditor fieldEditor;
    private String mobileAgent;
    private String lastUrl = "";
    private boolean desktop;
    private boolean tvExpanded;
    private boolean tvControlsRevealed;
    private final Runnable hideTvControls = () -> {
        tvControlsRevealed = false;
        updateChromeVisibility();
    };
    private boolean resumed;
    private boolean destroyed;
    private boolean suspended;
    private boolean atHome = true;
    private boolean browserStart;
    private boolean settingsMode;
    private boolean mainPageFailed;
    private boolean webEditing;
    private FrameLayout fullscreen;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private View prompt;
    private Runnable promptCancel;
    private PermissionRequest pendingPermission;
    private final SharedPreferences.OnSharedPreferenceChangeListener browserPreferenceListener = (preferences, key) -> {
        if (AppTheme.isThemeKey(key)) browserHandler.post(this::refreshTheme);
        if (VideoFullscreen.PREFERENCE.equals(key))
            browserHandler.post(() -> { if (!destroyed) updateChromeVisibility(); });
    };

    public BrowserPanel(Context context, boolean carMode) {
        this.context = context;
        this.carMode = carMode;
        palette = AppTheme.palette(context);
        BG = palette.background;
        TEXT = palette.text;
        MUTED = palette.muted;
        prefs = context.getSharedPreferences("probe", Context.MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(browserPreferenceListener);
        siteStore = new SiteStore(context);
        desktop = prefs.getBoolean(carMode ? "browserDesktopCarV2" : "browserDesktop", carMode);
        root = new TvControlFrame(context, carMode);
        root.setTouchInfoListener(info -> {
            prefs.edit().putString("carTouchInfo", info).apply();
            if (resumed && (pendingCarSession != null || restoringWeb != null)) cancelCarSession();
        });
        root.setOnRevealControls(this::revealTvControls);
        root.setBackgroundColor(BG);
        normal = column();
        normal.setPadding(dp(4), dp(4), dp(4), dp(4));
        root.addView(normal, new FrameLayout.LayoutParams(-1, -1));

        controls = new LinearLayout(context);
        controls.addView(button("Назад", this::goBack), new LinearLayout.LayoutParams(0, dp(48), 1));
        controls.addView(button("Домой", this::home), new LinearLayout.LayoutParams(0, dp(48), 1));
        Button more = button("⋮", this::showBrowserMenu);
        more.setContentDescription("Меню браузера");
        controls.addView(more, new LinearLayout.LayoutParams(dp(56), dp(48)));
        normal.addView(controls, new LinearLayout.LayoutParams(-1, dp(48)));

        address = new EditText(context);
        address.setSingleLine(true);
        address.setTextSize(14);
        address.setTextColor(TEXT);
        address.setHintTextColor(MUTED);
        address.setBackgroundTintList(ColorStateList.valueOf(palette.accent));
        address.setHint("Поиск или адрес сайта");
        address.setInputType(InputType.TYPE_CLASS_TEXT);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setFocusable(true);
        address.setFocusableInTouchMode(true);
        if (carMode) {
            address.setShowSoftInputOnFocus(false);
            address.setOnClickListener(v -> { if (carInput != null) carInput.requestInput(address, this::openAddress); });
        }
        address.setContentDescription("Поиск или адрес сайта без https");
        address.setOnEditorActionListener((v, action, event) -> {
            int imeAction = action & EditorInfo.IME_MASK_ACTION;
            boolean submit = imeAction == EditorInfo.IME_ACTION_GO || imeAction == EditorInfo.IME_ACTION_DONE
                    || imeAction == EditorInfo.IME_ACTION_SEARCH || imeAction == EditorInfo.IME_ACTION_SEND;
            boolean enter = event != null && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER);
            if (!submit && !enter) return false;
            if (event == null || (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0))
                openAddress();
            return true;
        });
        addressRow = new LinearLayout(context);
        addressRow.addView(address, new LinearLayout.LayoutParams(0, dp(48), 1));
        addressSubmit = button("→", this::openAddress);
        addressRow.addView(addressSubmit, new LinearLayout.LayoutParams(dp(56), dp(48)));
        normal.addView(addressRow, new LinearLayout.LayoutParams(-1, dp(48)));
        status = label("", 12, MUTED);
        status.setMaxLines(2);
        status.setPadding(dp(4), dp(2), dp(4), dp(4));
        normal.addView(status, new LinearLayout.LayoutParams(-1, -2));
        pageArea = new FrameLayout(context);
        normal.addView(pageArea, new LinearLayout.LayoutParams(-1, 0, 1));
        // Hidden by default. An explicit edge swipe reveals controls briefly
        // without resizing the site viewport or keeping buttons over a film.
        tvControls = new LinearLayout(context);
        tvControls.setElevation(dp(24));
        tvControls.setBackgroundColor(BG);
        tvControls.addView(button("Назад", () -> {
            resetTvControls();
            goBack();
        }), new LinearLayout.LayoutParams(0, dp(48), 1));
        tvControls.addView(button("Домой", this::home), new LinearLayout.LayoutParams(0, dp(48), 1));
        tvControls.addView(button("Адрес / поиск", () -> {
            resetTvControls();
            hideFullscreen();
            setTvExpanded(false);
            requestAddressInput();
        }),
                new LinearLayout.LayoutParams(0, dp(48), 1));
        tvControls.setVisibility(View.GONE);
        root.addView(tvControls, new FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM));
        root.setControlOverlay(tvControls, pressed -> {
            root.removeCallbacks(hideTvControls);
            if (!pressed && tvControlsRevealed) root.postDelayed(hideTvControls, 8000);
        });
        createWebView();
        updateSearchUi();
        home(false);
    }

    public View getView() { return root; }
    public void setPhoneMenuListener(Consumer<View> listener) { phoneMenuListener = listener; }
    void setPhoneVideoPicker(Consumer<Boolean> picker) { phoneVideoPicker = picker; }

    @SuppressLint("SetJavaScriptEnabled")
    private void createWebView() {
        web = new WebView(context);
        web.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft) {
                browserHandler.removeCallbacks(resizeViewport);
                browserHandler.postDelayed(resizeViewport, 160);
            }
        });
        web.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && restoringWeb != null)
                cancelCarSession();
            return false;
        });
        if (carMode && context instanceof com.google.android.apps.auto.sdk.CarActivity host) {
            carInput = new CarInputBridge(host, web);
            carInput.setStatusListener(this::setStatus);
            carInput.attach();
            fieldEditor = new WebFieldEditor(context, web, root, carInput);
            fieldEditor.setEditingListener(this::setWebEditing);
            fieldEditor.setStatusListener(this::setStatus);
            carInput.setWebInputRequest(() -> fieldEditor.requestInput(false));
        }
        WebView.setWebContentsDebuggingEnabled(false);
        web.setBackgroundColor(Color.BLACK);
        mobileAgent = web.getSettings().getUserAgentString();
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.getSettings().setSafeBrowsingEnabled(true);
        web.getSettings().setMediaPlaybackRequiresUserGesture(true);
        web.getSettings().setSupportMultipleWindows(false);
        web.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        videoFullscreen = VideoFullscreen.install(web, () -> {
            if (webUiActive() && prompt == null) setTvExpanded(true);
        });
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        applyAgent();
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (carMode && !resumed) return true;
                if (atHome || suspended || destroyed) return true;
                if (!request.isForMainFrame()) return false;
                if (request.hasGesture() && restoringWeb != null) cancelCarSession();
                Uri uri = request.getUrl();
                if (validUrl(uri.toString())) {
                    if ("GET".equalsIgnoreCase(request.getMethod())
                            && desktop != desktopFor(uri.toString())) {
                        navigate(uri.toString());
                        return true;
                    }
                    return false;
                }
                if ("intent".equalsIgnoreCase(uri.getScheme())) {
                    try {
                        Intent intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                        String fallback = intent.getStringExtra("browser_fallback_url");
                        if (validUrl(fallback)) { navigate(fallback); return true; }
                    } catch (Exception ignored) { }
                }
                setStatus("Сайт предлагает открыть другое приложение. Попробуйте версию для ПК.");
                return true;
            }
            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                // A late callback from the outgoing page must not touch the dashboard
                // or queue another blank navigation while we are leaving the player.
                if (!validUrl(url) || destroyed || atHome) return;
                if (videoFullscreen != null) videoFullscreen.onPageStarted();
                if (carMode && !resumed) {
                    heldCarDocument = false;
                    documentHoldCandidate = false;
                    unloadInterruptedWeb();
                    return;
                }
                if (suspended) {
                    web.stopLoading();
                    web.loadUrl("about:blank");
                    return;
                }
                resetTvControls();
                stopInput();
                mainPageFailed = false;
                clearPrompt(true);
                lastUrl = url;
                // Do not change UA here: a POST navigation must not be restarted.
                // Explicit navigation and GET interception select the site's mode.
                checkpoint = null;
                address.setText(url);
                record("loading");
                setStatus("Загрузка · " + hostname(url));
            }
            @Override public void onPageCommitVisible(WebView view, String url) {
                applySiteViewport(url);
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (!validUrl(url) || destroyed || suspended || atHome || mainPageFailed) return;
                lastUrl = url;
                if (!carMode) prefs.edit().putString("browserPhoneUrl", url).apply();
                record("page loaded");
                siteStore.recordVisit(view.getTitle(), url);
                setStatus((desktop ? "Версия ПК" : "Мобильная версия") + " · " + hostname(url));
                applySiteViewport(url);
                web.evaluateJavascript("(function(){if(window.__autoVideoScrollHook)return;window.__autoVideoScrollHook=true;"
                        + "document.addEventListener('pointerdown',function(e){window.__autoVideoScrollTarget=e.target;},true);"
                        + "document.addEventListener('touchstart',function(e){window.__autoVideoScrollTarget=e.target;},true);})()", null);
                browserHandler.removeCallbacks(persistCookies);
                browserHandler.postDelayed(persistCookies, 1500);
                if (restoringWeb != null) {
                    browserHandler.removeCallbacks(restoreTask);
                    browserHandler.post(restoreTask);
                } else scheduleCheckpoint();
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (!request.isForMainFrame() || destroyed || suspended || atHome) return;
                mainPageFailed = true;
                setTvExpanded(false);
                record("page error " + error.getErrorCode());
                setStatus("Страница не загрузилась (" + error.getErrorCode() + "). Проверьте интернет и адрес.");
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                if (destroyed || suspended || atHome) return;
                String url = error.getUrl();
                // A failed image/subframe must not replace the main page's status.
                if (!samePage(url, lastUrl)) return;
                mainPageFailed = true;
                setTvExpanded(false);
                record("TLS error " + error.getPrimaryError());
                setStatus(error.hasError(SslError.SSL_IDMISMATCH)
                        ? "Сертификат сайта выдан для другого домена. HTTPS не открыт."
                        : "Ошибка сертификата сайта. HTTPS не открыт.");
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (!request.isForMainFrame() || destroyed || suspended || atHome) return;
                mainPageFailed = true;
                setTvExpanded(false);
                record("HTTP error " + response.getStatusCode());
                setStatus("Сайт ответил ошибкой HTTP " + response.getStatusCode());
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            private Bitmap videoPoster;

            @Override public Bitmap getDefaultVideoPoster() {
                if (videoPoster == null)
                    videoPoster = Bitmap.createBitmap(new int[]{Color.rgb(13, 19, 29)}, 1, 1, Bitmap.Config.ARGB_8888);
                return videoPoster;
            }

            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                showFullscreen(view, callback);
            }
            @Override public void onHideCustomView() { hideFullscreen(); }
            @Override public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                if (!webUiActive()) { result.cancel(); return true; }
                showPrompt(hostname(url) + "\n" + shorten(message), null,
                        ignored -> result.confirm(), result::cancel);
                return true;
            }
            @Override public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                if (!webUiActive()) { result.cancel(); return true; }
                showPrompt(hostname(url) + "\n" + shorten(message), null,
                        ignored -> result.confirm(), result::cancel);
                return true;
            }
            @Override public boolean onJsBeforeUnload(WebView view, String url, String message, JsResult result) {
                // A website must not veto unloading when its host leaves the foreground.
                if (destroyed || !resumed || suspended || atHome) result.confirm();
                else showPrompt("Покинуть страницу " + hostname(url) + "?\n" + shorten(message), null,
                        ignored -> result.confirm(), result::cancel);
                return true;
            }
            @Override public boolean onJsPrompt(WebView view, String url, String message, String initial, JsPromptResult result) {
                if (!webUiActive()) { result.cancel(); return true; }
                showPrompt(hostname(url) + "\n" + shorten(message), initial == null ? "" : initial,
                        result::confirm, result::cancel);
                return true;
            }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                callback.invoke(origin, false, false);
            }
            @Override public void onPermissionRequest(PermissionRequest request) {
                String origin = request.getOrigin().toString();
                boolean protectedMedia = Arrays.asList(request.getResources())
                        .contains(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID);
                if (!webUiActive() || !validUrl(origin) || !protectedMedia) {
                    request.deny();
                    return;
                }
                Set<String> allowed = prefs.getStringSet("browserProtectedOrigins", new HashSet<>());
                if (allowed.contains(origin)) {
                    request.grant(new String[]{PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID});
                    return;
                }
                clearPrompt(true);
                pendingPermission = request;
                showPrompt("Разрешить защищённое воспроизведение для " + hostname(origin) + "?", null, ignored -> {
                    if (pendingPermission != request || destroyed || !resumed) return;
                    pendingPermission = null;
                    Set<String> updated = new HashSet<>(prefs.getStringSet("browserProtectedOrigins", new HashSet<>()));
                    updated.add(origin);
                    prefs.edit().putStringSet("browserProtectedOrigins", updated).apply();
                    request.grant(new String[]{PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID});
                }, () -> {
                    if (pendingPermission == request) { pendingPermission = null; request.deny(); }
                });
            }
            @Override public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingPermission == request) { pendingPermission = null; clearPrompt(false); }
            }
        });
    }

    private void home() {
        home(true);
    }

    private void home(boolean explicit) {
        if (destroyed) return;
        closeLocalMovie();
        localVideos = null;
        boolean leavingPage = !atHome && !suspended;
        // Mark the page closed before any WebView callbacks can re-enter fullscreen.
        atHome = true;
        browserStart = false;
        settingsMode = false;
        if (explicit) cancelCarSession();
        resetTvControls();
        stopInput();
        clearPrompt(true);
        WebChromeClient.CustomViewCallback callback = detachFullscreen();
        normal.setVisibility(View.VISIBLE);
        setTvExpanded(false);
        pageArea.removeAllViews();
        if (dashboard == null) dashboard = new HomeDashboard(context, siteStore, new HomeDashboard.Listener() {
            @Override public void open(String url) { navigate(url); }
            @Override public void openBrowser() { BrowserPanel.this.openBrowser(); }
            @Override public void openLocalVideos() { showLocalVideos(); }
            @Override public void openMenu(View anchor) {
                if (carMode) showCarSettings();
                else if (phoneMenuListener != null) phoneMenuListener.accept(anchor);
            }
            @Override public void resumePage() { returnToPage(); }
            @Override public void manage(SiteStore.Entry entry) { manageEntry(entry); }
        });
        if (dashboard.getParent() instanceof ViewGroup parent) parent.removeView(dashboard);
        pageArea.addView(dashboard, new FrameLayout.LayoutParams(-1, -1));
        refreshDashboard();
        address.setText("");
        updateChromeVisibility();
        // Install the native home UI before asking Chromium to release the old
        // player. Never let deferred cleanup stop a newly opened page.
        web.getSettings().setBlockNetworkLoads(true);
        notifyFullscreenClosed(callback);
        if (leavingPage) browserHandler.post(() -> {
            if (destroyed || !atHome) return;
            pauseMedia();
            web.onPause();
            web.stopLoading();
            web.loadUrl("about:blank");
        });
    }

    private void showCarSettings() {
        home();
        settingsMode = true;
        pageArea.removeAllViews();
        pageArea.addView(new SettingsPanel(context, this::home), new FrameLayout.LayoutParams(-1, -1));
        updateChromeVisibility();
    }

    private void showLocalVideos() {
        if (destroyed) return;
        if (localVideos == null) {
            // Entered from the dashboard, including after restoring an Activity.
            cancelCarSession();
            localVideos = new LocalVideosPanel(context, this::home,
                    phoneVideoPicker == null ? null : () -> phoneVideoPicker.accept(true),
                    phoneVideoPicker == null ? null : () -> phoneVideoPicker.accept(false),
                    (uri, title) -> showLocalMovie(uri, title, true));
        }
        closeLocalMovie();
        pageArea.removeAllViews();
        pageArea.addView(localVideos, new FrameLayout.LayoutParams(-1, -1));
    }

    private void showLocalMovie(Uri uri, String title, boolean playWhenReady) {
        closeLocalMovie();
        localMovieUri = uri;
        localMovieTitle = title;
        localPlayer = new LocalMoviePlayer(context, uri, title, playWhenReady, this::showLocalVideos);
        pageArea.removeAllViews();
        pageArea.addView(localPlayer, new FrameLayout.LayoutParams(-1, -1));
        if (resumed) localPlayer.onHostResume();
    }

    private void closeLocalMovie() {
        if (localPlayer != null) localPlayer.release();
        localPlayer = null;
        localMovieUri = null;
        localMovieTitle = null;
    }

    void saveLocalScreen(Bundle state) {
        if (localVideos == null) return;
        state.putBoolean("localVideosOpen", true);
        if (localPlayer == null) return;
        state.putString("localMovieUri", localMovieUri.toString());
        state.putString("localMovieTitle", localMovieTitle);
        state.putBoolean("localMoviePlaying", localPlayer.wantsPlayback());
    }

    void restoreLocalScreen(Bundle state) {
        if (state == null || !state.getBoolean("localVideosOpen")) return;
        showLocalVideos();
        String uri = state.getString("localMovieUri");
        if (uri != null) showLocalMovie(Uri.parse(uri), state.getString("localMovieTitle", "Видео"),
                state.getBoolean("localMoviePlaying"));
    }

    private String searchName() {
        return BrowserAddress.engineName(prefs.getString("searchEngine", "google"));
    }

    private void updateSearchUi() {
        address.setHint("Поиск " + searchName() + " или адрес сайта");
        address.setContentDescription("Поиск " + searchName() + " или адрес сайта без https");
        addressSubmit.setContentDescription("Открыть адрес или найти: " + searchName());
    }

    private boolean expandPageByDefault() {
        return carMode && prefs.getBoolean("hideCarBrowserChrome", true);
    }

    private void refreshDashboard() {
        if (dashboard != null && dashboard.getParent() == pageArea) dashboard.refresh(validUrl(lastUrl),
                hostname(lastUrl));
    }

    private void returnToPage() {
        cancelCarSession();
        if (!validUrl(lastUrl)) return;
        android.webkit.WebBackForwardList history = web.copyBackForwardList();
        int previous = history.getCurrentIndex() - 1;
        if (!suspended && previous >= 0 && lastUrl.equals(history.getItemAtIndex(previous).getUrl())) {
            atHome = false;
            browserStart = false;
            pageArea.removeAllViews();
            if (web.getParent() instanceof ViewGroup parent) parent.removeView(web);
            pageArea.addView(web, new FrameLayout.LayoutParams(-1, -1));
            web.getSettings().setBlockNetworkLoads(false);
            web.onResume();
            address.setText(lastUrl);
            setTvExpanded(expandPageByDefault());
            updateChromeVisibility();
            web.goBack();
        } else navigate(lastUrl);
    }

    private void manageEntry(SiteStore.Entry entry) {
        SiteStore.Entry saved = siteStore.favorite(entry.url);
        if (saved == null) { editTile(entry.url, entry.title); return; }
        showActions("Плитка «" + saved.title + "»", actions -> {
            addBrowserMenuAction(actions, "Переименовать", () -> editTile(saved.url, saved.title));
            addBrowserMenuAction(actions, "Удалить плитку", () ->
                    showPrompt("Удалить плитку «" + saved.title + "» с главного экрана?", null, ignored -> {
                        siteStore.removeFavorite(saved.url);
                        refreshDashboard();
                    }, () -> { }));
        });
    }

    private void saveCurrentPage() {
        String url = validUrl(web.getUrl()) ? web.getUrl() : lastUrl;
        SiteStore.Entry saved = siteStore.favorite(url);
        if (saved != null) { manageEntry(saved); return; }
        editTile(url, url.equals(web.getUrl()) ? web.getTitle() : hostname(url));
    }

    private void editTile(String url, String title) {
        if (!SiteStore.canFavorite(url)) {
            showPrompt("Откройте обычную страницу сайта, чтобы сохранить плитку. Страницы входа и ссылки с данными авторизации не сохраняются.",
                    null, ignored -> { }, () -> { });
            return;
        }
        showPrompt("Название плитки · " + hostname(url), SiteStore.suggestedTitle(title, url), value -> {
            siteStore.addFavorite(value, url);
            refreshDashboard();
            setStatus("Плитка «" + SiteStore.suggestedTitle(value, url) + "» сохранена в избранном");
            if (!prefs.getBoolean("showFavorites", true))
                showPrompt("Плитка сохранена. Чтобы видеть её на главном экране, включите «Показывать избранное» в настройках.",
                        null, ignored -> { }, () -> { });
        }, () -> { });
    }

    private void openAddress() {
        String entered = address.getText().toString().trim();
        if (entered.isEmpty() && suspended) entered = lastUrl;
        String destination = BrowserAddress.resolve(entered, prefs.getString("searchEngine", "google"));
        if (destination == null) {
            setStatus("Введите слова для поиска или адрес сайта, например rutube.ru");
            return;
        }
        navigate(destination);
    }

    private void openBrowser() {
        home();
        browserStart = true;
        desktop = prefs.getBoolean(carMode ? "browserDesktopCarV2" : "browserDesktop", carMode);
        applyAgent();
        lastUrl = "";
        pageArea.removeAllViews();
        ScrollView scroll = new ScrollView(context);
        LinearLayout start = column();
        start.setPadding(dp(16), dp(16), dp(16), dp(16));
        start.addView(label("Браузер", 24, TEXT));
        TextView help = label("Поисковик: " + searchName() + ". Введите название или вопрос. Адрес вроде rutube.ru откроется сразу, без https://.", 16, MUTED);
        help.setPadding(0, dp(12), 0, dp(16));
        start.addView(help);
        start.addView(button("Поиск или адрес", this::requestAddressInput), new LinearLayout.LayoutParams(-1, dp(56)));
        scroll.addView(start);
        pageArea.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        record("browser ready");
        setStatus((desktop ? "Браузер для ПК" : "Мобильный браузер") + " · поиск: " + searchName());
        updateChromeVisibility();
        root.post(this::requestAddressInput);
    }

    private void requestAddressInput() {
        if (destroyed || !resumed) return;
        updateSearchUi();
        address.requestFocus();
        address.selectAll();
        if (carInput != null) carInput.requestInput(address, this::openAddress);
        else {
            InputMethodManager input = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (input != null) input.showSoftInput(address, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void navigate(String url) {
        navigate(url, false);
    }

    private void navigate(String url, boolean restoring) {
        if (destroyed) return;
        if (!validUrl(url)) { setStatus("Введите HTTPS-адрес."); return; }
        if (!restoring) cancelCarSession();
        stopInput();
        clearPrompt(true);
        hideFullscreen();
        suspended = false;
        atHome = false;
        browserStart = false;
        lastUrl = url;
        mainPageFailed = false;
        desktop = desktopFor(url);
        if (desktop) {
            url = DesktopSitePolicy.desktopUrl(url);
            lastUrl = url;
        }
        applyAgent();
        setTvExpanded(expandPageByDefault());
        pageArea.removeAllViews();
        if (web.getParent() instanceof ViewGroup parent) parent.removeView(web);
        pageArea.addView(web, new FrameLayout.LayoutParams(-1, -1));
        web.stopLoading();
        web.getSettings().setBlockNetworkLoads(false);
        web.onResume();
        address.setText(url);
        if (!carMode) prefs.edit().putString("browserPhoneUrl", url).apply();
        record("requested");
        setStatus("Загрузка · " + hostname(url));
        updateChromeVisibility();
        web.loadUrl(url);
    }

    public boolean goBack() {
        if (destroyed) return false;
        if (localPlayer != null) { showLocalVideos(); return true; }
        if (localVideos != null) { home(); return true; }
        if (videoFullscreen != null) videoFullscreen.suppressCurrentVideo();
        if (prompt != null) { clearPrompt(true); return true; }
        if (settingsMode) { home(); return true; }
        if (fullscreen != null) {
            hideFullscreen();
            return true;
        }
        if (browserStart) { home(); return true; }
        if (!atHome && !suspended && web.canGoBack()) {
            android.webkit.WebBackForwardList history = web.copyBackForwardList();
            for (int previous = history.getCurrentIndex() - 1; previous >= 0; previous--) {
                String url = history.getItemAtIndex(previous).getUrl();
                if (validUrl(url)) {
                    stopInput();
                    desktop = desktopFor(url);
                    applyAgent();
                    setTvExpanded(expandPageByDefault());
                    web.goBackOrForward(previous - history.getCurrentIndex());
                    return true;
                }
            }
            home();
            return true;
        }
        if (!atHome) { home(); return true; }
        return false;
    }

    private void showBrowserMenu() {
        showActions(desktop ? "Браузер · ПК" : "Браузер · мобильная версия", actions -> {
            String currentUrl = validUrl(web.getUrl()) ? web.getUrl() : lastUrl;
            if (!atHome && validUrl(currentUrl)) {
                addBrowserMenuAction(actions, siteStore.isFavorite(currentUrl) ? "Изменить плитку" : "Добавить плитку",
                        this::saveCurrentPage);
                addBrowserMenuAction(actions, "Обновить страницу", () -> navigate(lastUrl));
            }
            addBrowserMenuAction(actions, desktop ? "Открыть мобильную версию" : "Открыть версию ПК", this::toggleDesktop);
            if (!atHome) addBrowserMenuAction(actions,
                    prefs.getBoolean(SiteViewport.FIT_PREFERENCE, false) ? "Масштаб: вернуть обычный" : "Масштаб: по ширине окна", () -> {
                        boolean fit = !prefs.getBoolean(SiteViewport.FIT_PREFERENCE, false);
                        prefs.edit().putBoolean(SiteViewport.FIT_PREFERENCE, fit).apply();
                        applySiteViewport(web.getUrl());
                        setStatus(fit ? "Масштаб по ширине окна" : "Обычный масштаб");
                    });
            if (carMode && !atHome) addBrowserMenuAction(actions, "Клавиатура для поля на сайте", () -> {
                address.clearFocus();
                requestKeyboard();
            });
        });
    }

    private void showActions(String heading, Consumer<LinearLayout> populate) {
        if (destroyed || !resumed) return;
        stopInput();
        clearPrompt(true);
        resetTvControls();
        FrameLayout overlay = new FrameLayout(context);
        overlay.setBackgroundColor((BG & 0x00ffffff) | 0xeb000000);
        overlay.setClickable(true);
        ScrollView scroll = new ScrollView(context);
        LinearLayout actions = column();
        actions.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = label(heading, 18, TEXT);
        title.setPadding(0, 0, 0, dp(12));
        actions.addView(title);
        populate.accept(actions);
        addBrowserMenuAction(actions, "Закрыть меню", () -> { });
        scroll.addView(actions);
        overlay.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        prompt = overlay;
        promptCancel = null;
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        updateChromeVisibility();
    }

    private void addBrowserMenuAction(LinearLayout container, String title, Runnable action) {
        Button item = button(title, () -> { clearPrompt(false); action.run(); });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(48));
        params.bottomMargin = dp(8);
        container.addView(item, params);
    }

    private void toggleDesktop() {
        desktop = !desktop;
        String currentUrl = validUrl(web.getUrl()) ? web.getUrl() : lastUrl;
        if (validUrl(currentUrl)) {
            prefs.edit().putBoolean(desktopKey(currentUrl), desktop)
                    .putBoolean(desktopKey(DesktopSitePolicy.desktopUrl(currentUrl)), desktop).apply();
            // A mobile host can keep serving its mobile document even after UA changes.
            web.setInitialScale(0);
            navigate(desktop ? DesktopSitePolicy.desktopUrl(currentUrl) : currentUrl);
        } else {
            prefs.edit().putBoolean(carMode ? "browserDesktopCarV2" : "browserDesktop", desktop).apply();
            applyAgent();
            setStatus((desktop ? "Браузер для ПК" : "Мобильный браузер") + " · поиск: " + searchName());
        }
    }
    private String desktopKey(String url) {
        return carMode ? "desktopCarV2:" + DesktopSitePolicy.preferenceHost(url) : "desktop:" + hostname(url);
    }
    private boolean desktopFor(String url) {
        return prefs.getBoolean(desktopKey(url),
                prefs.getBoolean(carMode ? "browserDesktopCarV2" : "browserDesktop", carMode));
    }
    private void setTvExpanded(boolean expanded) {
        if (tvExpanded == expanded) return;
        resetTvControls();
        tvExpanded = expanded;
        updateChromeVisibility();
    }
    private void resetTvControls() {
        root.removeCallbacks(hideTvControls);
        tvControlsRevealed = false;
        tvControls.setVisibility(View.GONE);
    }
    private void revealTvControls() {
        if (destroyed || !resumed || atHome
                || suspended || prompt != null || webEditing) return;
        resetTvControls();
        tvControlsRevealed = true;
        updateChromeVisibility();
        tvControls.bringToFront();
        root.postDelayed(hideTvControls, 8000);
    }
    private void updateChromeVisibility() {
        if (videoFullscreen != null) videoFullscreen.setEnabled(webUiActive()
                && prompt == null && !webEditing
                && prefs.getBoolean(VideoFullscreen.PREFERENCE, true));
        boolean compact = webEditing || tvExpanded || (atHome && !browserStart);
        controls.setVisibility(compact ? View.GONE : View.VISIBLE);
        addressRow.setVisibility(compact ? View.GONE : View.VISIBLE);
        status.setVisibility(compact ? View.GONE : View.VISIBLE);
        tvControls.setVisibility(tvControlsRevealed && !atHome && !webEditing
                ? View.VISIBLE : View.GONE);
        if (tvControls.getVisibility() == View.VISIBLE) tvControls.bringToFront();
        root.setEdgeRevealEnabled(!atHome && resumed
                && !suspended && prompt == null && !webEditing);
        int padding = compact ? 0 : dp(6);
        normal.setPadding(padding, padding, padding, padding);
    }
    private void applyAgent() {
        String agent = mobileAgent;
        if (desktop) {
            Matcher chrome = Pattern.compile("Chrome/([0-9.]+)").matcher(mobileAgent);
            String version = chrome.find() ? chrome.group(1) : "";
            agent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + (version.isEmpty() ? "" : "Chrome/" + version + " ") + "Safari/537.36";
        }
        // Setting a changed UA during a load restarts that load in Chromium.
        if (!agent.equals(web.getSettings().getUserAgentString())) web.getSettings().setUserAgentString(agent);
        web.getSettings().setUseWideViewPort(desktop);
        web.getSettings().setLoadWithOverviewMode(true);
    }

    private void applySiteViewport(String url) {
        if (!webUiActive() || !validUrl(url) || webEditing || fullscreen != null) return;
        // Desktop UA alone still honors width=device-width. Use a real layout
        // viewport, not a visual transform, so Chromium keeps touch coordinates correct.
        web.evaluateJavascript(SiteViewport.script(url, desktop,
                prefs.getBoolean(SiteViewport.FIT_PREFERENCE, false), web.getWidth()), null);
    }

    private void showFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (!webUiActive() || fullscreen != null) {
            notifyFullscreenClosed(callback);
            return;
        }
        stopInput();
        clearPrompt(true);
        resetTvControls();
        fullscreen = new FrameLayout(context);
        FrameLayout layer = fullscreen;
        layer.setBackgroundColor(Color.BLACK);
        if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
        layer.addView(view, new FrameLayout.LayoutParams(-1, -1));
        normal.setVisibility(View.INVISIBLE);
        root.addView(fullscreen, new FrameLayout.LayoutParams(-1, -1));
        tvControls.bringToFront();
        fullscreenCallback = callback;
        root.setKeepScreenOn(true);
        updateChromeVisibility();
    }
    private void hideFullscreen() {
        if (fullscreen == null) return;
        WebChromeClient.CustomViewCallback callback = detachFullscreen();
        resetTvControls();
        normal.setVisibility(View.VISIBLE);
        updateChromeVisibility();
        notifyFullscreenClosed(callback);
        browserHandler.post(resizeViewport);
    }

    private WebChromeClient.CustomViewCallback detachFullscreen() {
        if (fullscreen == null) return null;
        FrameLayout layer = fullscreen;
        WebChromeClient.CustomViewCallback callback = fullscreenCallback;
        fullscreen = null;
        fullscreenCallback = null;
        layer.setVisibility(View.INVISIBLE);
        root.removeView(layer);
        layer.removeAllViews();
        root.setKeepScreenOn(false);
        return callback;
    }

    private void notifyFullscreenClosed(WebChromeClient.CustomViewCallback callback) {
        if (callback == null) return;
        try {
            callback.onCustomViewHidden();
        } catch (RuntimeException error) {
            android.util.Log.w("AutoVideo", "Could not close the old fullscreen player", error);
        }
    }

    private void showPrompt(String message, String initial, Consumer<String> accept, Runnable cancel) {
        clearPrompt(true);
        resetTvControls();
        FrameLayout overlay = new FrameLayout(context);
        overlay.setBackgroundColor(Color.argb(220, 0, 0, 0));
        overlay.setClickable(true);
        LinearLayout box = column();
        box.setBackgroundColor(BG);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        box.addView(label(message, 16, TEXT));
        EditText input = null;
        if (initial != null) {
            input = new EditText(context);
            input.setText(initial);
            input.setTextColor(TEXT);
            input.setBackgroundTintList(ColorStateList.valueOf(palette.accent));
            input.setSingleLine(true);
            box.addView(input, new LinearLayout.LayoutParams(-1, dp(52)));
        }
        EditText text = input;
        LinearLayout buttons = new LinearLayout(context);
        buttons.addView(button(initial != null ? "Готово" : "Продолжить", () -> {
            String value = text == null ? "" : text.getText().toString();
            clearPrompt(false);
            accept.accept(value);
        }), new LinearLayout.LayoutParams(0, dp(48), 1));
        buttons.addView(button("Отмена", () -> clearPrompt(true)), new LinearLayout.LayoutParams(0, dp(48), 1));
        box.addView(buttons);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(box);
        overlay.addView(scroll, new FrameLayout.LayoutParams(-1, -2,
                carMode && initial != null ? Gravity.TOP : Gravity.CENTER));
        prompt = overlay;
        promptCancel = cancel;
        root.addView(prompt, new FrameLayout.LayoutParams(-1, -1));
        updateChromeVisibility();
        if (text != null && carInput != null) {
            text.setShowSoftInputOnFocus(false);
            text.setOnClickListener(v -> carInput.requestInput(text, () -> {
                String value = text.getText().toString();
                clearPrompt(false);
                accept.accept(value);
            }));
        }
    }
    private void clearPrompt(boolean cancel) {
        if (prompt == null) return;
        stopInput();
        Runnable onCancel = promptCancel;
        promptCancel = null;
        root.removeView(prompt);
        prompt = null;
        updateChromeVisibility();
        if (cancel && onCancel != null) onCancel.run();
    }

    public void onResume() {
        if (destroyed) return;
        refreshTheme();
        resumed = true;
        if (localPlayer != null) localPlayer.onHostResume();
        updateSearchUi();
        browserHandler.removeCallbacks(pausedWebUnload);
        browserHandler.removeCallbacks(heldDocumentMonitor);
        if (carMode && firstResume && pendingCarSession == null) pendingCarSession = readCarSession();
        firstResume = false;
        if (carMode && pendingCarSession != null) {
            if (pauseCapturePending) browserHandler.postDelayed(delayedCarResume, 200);
            else resumeCarSession();
        }
        if (!atHome && !suspended && pendingCarSession == null) web.onResume();
        applySiteViewport(web.getUrl());
        if (atHome) refreshDashboard();
        updateChromeVisibility();
        if (suspended && pendingCarSession == null)
            setStatus("Страница остановлена. Нажмите «Открыть», чтобы вернуться.");
        scheduleCheckpoint();
    }
    public void onPause() {
        if (destroyed) return;
        if (localPlayer != null) localPlayer.onHostPause();
        boolean wasResumed = resumed;
        // Capture before changing the page or closing Chromium's full-screen view.
        // A second onPause from onStop must not overwrite wasPlaying with false.
        if (carMode && wasResumed) captureCarSession();
        resumed = false;
        browserHandler.removeCallbacks(checkpointTask);
        browserHandler.removeCallbacks(restoreTask);
        browserHandler.removeCallbacks(delayedCarResume);
        resetTvControls();
        updateChromeVisibility();
        stopInput();
        clearPrompt(true);
        hideFullscreen();
        if (!carMode || !pauseCapturePending) pauseMedia();
        web.onPause();
        // Allow the renderer one bounded capture window before unloading a player
        // whose pause cannot be confirmed. onStop must not race this callback.
        if (carMode && !atHome) browserHandler.postDelayed(pausedWebUnload, 500);
        browserHandler.removeCallbacks(persistCookies);
        CookieManager.getInstance().flush();
    }
    public void onStop() {
        if (destroyed) return;
        if (resumed) onPause();
        // home() already unloads the outgoing player. Repeated blank navigations
        // here would put a second blank entry between Home and the previous site.
        if (atHome || suspended) return;
        if (carMode && (heldCarDocument || (documentHoldCandidate && pauseCapturePending))) return;
        setTvExpanded(false);
        // Unload cross-origin players too. The foreground car session can reopen
        // its saved URL; no hidden renderer or player runs behind the camera.
        suspended = true;
        web.stopLoading();
        web.loadUrl("about:blank");
        record("suspended");
        setStatus(carMode && pendingCarSession != null ? "Вернёмся к странице после переключения экрана"
                : "Страница остановлена. Нажмите «Открыть», чтобы вернуться.");
    }
    public void destroy() {
        if (destroyed) return;
        onPause();
        closeLocalMovie();
        if (fieldEditor != null) fieldEditor.destroy();
        if (carInput != null) carInput.destroy();
        if (videoFullscreen != null) videoFullscreen.close();
        destroyed = true;
        prefs.unregisterOnSharedPreferenceChangeListener(browserPreferenceListener);
        ++sessionGeneration;
        browserHandler.removeCallbacksAndMessages(null);
        web.stopLoading();
        web.loadUrl("about:blank");
        if (web.getParent() instanceof ViewGroup parent) parent.removeView(web);
        web.removeAllViews();
        web.destroy();
        record("closed");
    }
    private void pauseMedia() {
        web.evaluateJavascript(WebPlaybackState.PAUSE_SCRIPT, null);
    }

    private void cancelCarSession() {
        if (!carMode) return;
        ++sessionGeneration;
        if (heldCarDocument || documentHoldCandidate) {
            if (resumed && !destroyed && !atHome) web.evaluateJavascript(WebPlaybackState.releaseHoldScript(), null);
            heldCarDocument = false;
            documentHoldCandidate = false;
        }
        pauseCapturePending = false;
        pendingCarSession = null;
        restoringWeb = null;
        checkpoint = null;
        browserHandler.removeCallbacks(checkpointTask);
        browserHandler.removeCallbacks(restoreTask);
        browserHandler.removeCallbacks(delayedCarResume);
        browserHandler.removeCallbacks(pausedWebUnload);
        browserHandler.removeCallbacks(heldDocumentMonitor);
        prefs.edit().remove(CAR_SESSION).apply();
    }


    private void scheduleCheckpoint() {
        browserHandler.removeCallbacks(checkpointTask);
        if (carMode && webUiActive() && restoringWeb == null)
            browserHandler.postDelayed(checkpointTask, 2000);
    }

    private void captureCheckpoint() {
        if (!carMode || !webUiActive() || restoringWeb != null) return;
        final int generation = sessionGeneration;
        web.evaluateJavascript(WebPlaybackState.CHECKPOINT_SCRIPT, result -> {
            if (destroyed || !webUiActive() || generation != sessionGeneration || restoringWeb != null) return;
            checkpoint = WebPlaybackState.fromJavascript(result);
            scheduleCheckpoint();
        });
    }

    private void captureCarSession() {
        if (atHome || browserStart) { cancelCarSession(); return; }
        WebPlaybackState interruptedRestore = restoringWeb;
        final int generation = ++sessionGeneration;
        pauseCapturePending = false;
        heldCarDocument = false;
        documentHoldCandidate = false;
        browserHandler.removeCallbacks(restoreTask);
        try {
            JSONObject state = new JSONObject();
            state.put("elapsed", android.os.SystemClock.elapsedRealtime());
            state.put("wall", System.currentTimeMillis());
            String url = web.getUrl();
            if (validUrl(url) && !WebPlaybackState.canRestore(url)) {
                cancelCarSession();
                return;
            }
            if (!WebPlaybackState.canRestore(url)) url = lastUrl;
            WebPlaybackState fallback = interruptedRestore != null ? interruptedRestore
                    : WebPlaybackState.fallback(url, checkpoint);
            if (fallback == null) { cancelCarSession(); return; }
            state.put("mode", "web");
            state.put("web", fallback.data);
            state.put("expanded", tvExpanded || fullscreen != null);
            state.put("desktop", desktop);
            pendingCarSession = state;
            restoringWeb = null;
            persistCarSession();
            pauseCapturePending = true;
            documentHoldCandidate = true;
            // Capturing and pausing in one script avoids recording our own pause.
            web.evaluateJavascript(WebPlaybackState.captureScript(true, url, documentHoldCandidate), result -> {
                if (destroyed || generation != sessionGeneration || pendingCarSession == null) return;
                WebPlaybackState captured = WebPlaybackState.fromJavascript(result);
                // The decision only uses this interruption's fresh capture, never
                // a checkpoint or a persisted record from a different renderer.
                heldCarDocument = documentHoldCandidate && captured != null && captured.canRetainDocument(true)
                        && !suspended && captured.url.equals(web.getUrl());
                documentHoldCandidate = false;
                record(heldCarDocument ? "camera: retained paused document" : "camera: reload required");
                // A repeated interruption during restore must not mistake our own
                // pause for a new user decision to leave the video paused.
                if (captured != null && interruptedRestore == null) {
                    try { pendingCarSession.put("web", captured.data); }
                    catch (Exception ignored) { }
                    if (restoringWeb != null) {
                        restoringWeb = captured;
                        browserHandler.removeCallbacks(restoreTask);
                        browserHandler.post(restoreTask);
                    }
                    persistCarSession();
                }
                pauseCapturePending = false;
                browserHandler.removeCallbacks(delayedCarResume);
                if (!resumed) unloadInterruptedWeb();
                else if (restoringWeb == null) resumeCarSession();
            });
        } catch (Exception invalid) { cancelCarSession(); }
    }

    private void persistCarSession() {
        if (carMode && pendingCarSession != null)
            prefs.edit().putString(CAR_SESSION, pendingCarSession.toString()).apply();
    }

    private void unloadInterruptedWeb() {
        if (destroyed || resumed || !carMode || atHome || suspended) return;
        if (heldCarDocument && currentCarSession(pendingCarSession)) {
            browserHandler.removeCallbacks(heldDocumentMonitor);
            browserHandler.postDelayed(heldDocumentMonitor, 1000);
            return;
        }
        heldCarDocument = false;
        documentHoldCandidate = false;
        suspended = true;
        web.stopLoading();
        web.loadUrl("about:blank");
        web.onPause();
        record("interrupted");
    }

    private void checkHeldDocument() {
        if (destroyed || resumed || !heldCarDocument) return;
        if (!currentCarSession(pendingCarSession)) {
            heldCarDocument = false;
            unloadInterruptedWeb();
            return;
        }
        final int generation = sessionGeneration;
        web.evaluateJavascript(WebPlaybackState.holdStillSafeScript(), result -> {
            if (destroyed || resumed || !heldCarDocument || generation != sessionGeneration) return;
            if (!"true".equals(result)) {
                heldCarDocument = false;
                unloadInterruptedWeb();
            } else browserHandler.postDelayed(heldDocumentMonitor, 1000);
        });
    }

    private boolean currentCarSession(JSONObject value) {
        if (value == null) return false;
        long elapsedAge = android.os.SystemClock.elapsedRealtime() - value.optLong("elapsed", -CAR_SESSION_TTL);
        long wallAge = System.currentTimeMillis() - value.optLong("wall", 0);
        return elapsedAge >= 0 && elapsedAge <= CAR_SESSION_TTL && wallAge >= 0 && wallAge <= CAR_SESSION_TTL
                && Math.abs(elapsedAge - wallAge) < 5000;
    }

    private JSONObject readCarSession() {
        try {
            JSONObject saved = new JSONObject(prefs.getString(CAR_SESSION, "{}"));
            if ("web".equals(saved.optString("mode")) && currentCarSession(saved)) return saved;
        } catch (Exception invalid) { }
        prefs.edit().remove(CAR_SESSION).apply();
        return null;
    }

    private void resumeCarSession() {
        if (!carMode || destroyed || !resumed || pendingCarSession == null || restoringWeb != null) return;
        if (!currentCarSession(pendingCarSession)) { cancelCarSession(); return; }
        JSONObject saved = pendingCarSession;
        WebPlaybackState state = WebPlaybackState.fromJson(saved.optJSONObject("web"));
        if (state == null) { cancelCarSession(); return; }
        restoringSameDocument = !suspended && !atHome
                && state.url.equals(web.getUrl());
        restoringWeb = state;
        restoreAttempts = 0;
        if (restoringSameDocument) {
            web.onResume();
            web.getSettings().setBlockNetworkLoads(false);
            browserHandler.post(restoreTask);
        } else navigate(state.url, true);
        setTvExpanded(saved.optBoolean("expanded", expandPageByDefault()));
        setStatus("Возвращаем страницу после переключения экрана…");
        updateChromeVisibility();
    }

    private void applyWebRestore() {
        if (!webUiActive() || restoringWeb == null || pendingCarSession == null) return;
        if (!currentCarSession(pendingCarSession)) { finishWebRestore(true); return; }
        final int generation = sessionGeneration;
        final WebPlaybackState state = restoringWeb;
        restoreAttempts++;
        web.evaluateJavascript(state.restoreScript(generation, restoringSameDocument), result -> {
            if (destroyed || !webUiActive() || generation != sessionGeneration || restoringWeb != state) return;
            if ("\"unsafe\"".equals(result)) {
                heldCarDocument = false;
                restoringSameDocument = false;
                restoreAttempts = 0;
                navigate(state.url, true);
                return;
            }
            if ("\"done\"".equals(result)) { finishWebRestore(false); return; }
            if ("\"blocked\"".equals(result) || "\"route\"".equals(result) || restoreAttempts >= 20) {
                finishWebRestore(true);
                return;
            }
            browserHandler.postDelayed(restoreTask, 500);
        });
    }

    private void finishWebRestore(boolean manualPlayback) {
        if (resumed && !destroyed) web.evaluateJavascript(WebPlaybackState.releaseHoldScript(), null);
        heldCarDocument = false;
        documentHoldCandidate = false;
        restoringWeb = null;
        pendingCarSession = null;
        pauseCapturePending = false;
        browserHandler.removeCallbacks(restoreTask);
        prefs.edit().remove(CAR_SESSION).apply();
        if (manualPlayback) {
            // Keep the saved viewing area even if one embedded player needs a
            // manual tap. A different player may already have resumed correctly.
            setStatus("Страница восстановлена. Если видео не продолжилось, нажмите ▶ на сайте.");
        } else setStatus("Вернулись к странице · " + hostname(lastUrl));
        scheduleCheckpoint();
    }
    private boolean webUiActive() {
        return !destroyed && resumed && !atHome && !suspended;
    }
    private void record(String state) {
        prefs.edit().putString("browserState", (carMode ? "car: " : "phone: ") + state).apply();
    }
    private static boolean validUrl(String value) {
        if (value == null || value.trim().isEmpty()) return false;
        try {
            Uri uri = Uri.parse(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && !uri.getHost().isEmpty() && uri.getUserInfo() == null;
        } catch (RuntimeException ignored) { return false; }
    }
    private static boolean samePage(String first, String second) {
        if (!validUrl(first) || !validUrl(second)) return false;
        return Uri.parse(first).buildUpon().fragment(null).build().equals(Uri.parse(second).buildUpon().fragment(null).build());
    }
    private static String hostname(String url) {
        if (!validUrl(url)) return "";
        return Uri.parse(url).getHost();
    }
    private static String shorten(String text) { return text == null ? "" : text.substring(0, Math.min(2048, text.length())); }
    private void setStatus(String message) {
        if (!destroyed) status.setText(message);
    }
    private void stopInput() {
        if (fieldEditor != null) fieldEditor.stop();
        if (carInput != null) carInput.stopInput();
    }
    private void setWebEditing(boolean editing) {
        if (destroyed || webEditing == editing) return;
        webEditing = editing;
        updateChromeVisibility();
        // The legacy host overlays its keyboard without resizing our virtual display.
        // Leave a compact page viewport above it, then let Chromium reveal the real editor.
        FrameLayout.LayoutParams page = new FrameLayout.LayoutParams(-1, editing ? dp(64) : -1, Gravity.TOP);
        page.topMargin = editing ? dp(56) : 0;
        web.setLayoutParams(page);
        if (!editing) browserHandler.post(resizeViewport);
        if (editing) web.postDelayed(() -> {
            if (destroyed || !webEditing) return;
            web.evaluateJavascript("(function reveal(doc,depth){if(depth>4)return;var el=doc.activeElement;if(!el)return;"
                    + "el.scrollIntoView({block:'center',inline:'nearest'});"
                    + "if(el.tagName==='IFRAME'){try{if(el.contentDocument)reveal(el.contentDocument,depth+1);}catch(ignore){}}})(document,0)", null);
        }, 220);
    }
    private void requestKeyboard() {
        if (carInput == null) { setStatus("Клавиатура недоступна: автомобильный интерфейс ввода не подключён."); return; }
        if (address.hasFocus()) carInput.requestInput(address, this::openAddress);
        else if (fieldEditor != null) fieldEditor.requestInput();
    }
    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private TextView label(String text, int sp, int color) {
        TextView view = new TextView(context);
        view.setText(text); view.setTextSize(sp); view.setTextColor(color);
        return view;
    }
    private Button button(String title, Runnable action) {
        Button button = new Button(context);
        button.setText(title); button.setTextColor(TEXT); button.setTextSize(14); button.setAllCaps(false);
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        styleButton(button);
        button.setMinWidth(dp(48));
        button.setMinimumWidth(dp(48));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void styleButton(Button button) {
        button.setTextColor(TEXT);
        GradientDrawable background = new GradientDrawable();
        background.setColor(palette.panel);
        background.setCornerRadius(dp(12));
        background.setStroke(dp(1), palette.border);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.ripple), background, null));
    }

    /** Recolor native chrome in place; a playing page and its login stay intact. */
    public void refreshTheme() {
        if (destroyed) return;
        AppTheme.Palette next = AppTheme.palette(context);
        if (palette == next) return;
        AppTheme.Palette previous = palette;
        palette = next;
        BG = next.background;
        TEXT = next.text;
        MUTED = next.muted;
        recolorNative(root, previous);
        root.setBackgroundColor(BG);
        tvControls.setBackgroundColor(BG);
        address.setTextColor(TEXT);
        address.setHintTextColor(MUTED);
        address.setBackgroundTintList(ColorStateList.valueOf(palette.accent));
        status.setTextColor(MUTED);
        if (dashboard != null) dashboard.refreshTheme();
        if (localPlayer != null) localPlayer.refreshTheme();
        if (fieldEditor != null) fieldEditor.refreshTheme();
    }

    private void recolorNative(View view, AppTheme.Palette previous) {
        // Never recolor a site's WebView, Chromium's video layer, or a self-themed panel.
        if (view == web || view == fullscreen || view instanceof HomeDashboard || view == localPlayer) return;
        if (view instanceof LocalVideosPanel videos) { videos.refreshTheme(); return; }
        if (view instanceof SettingsPanel settings) { settings.refreshTheme(); return; }
        if (view instanceof Button button) styleButton(button);
        else if (view instanceof TextView text) {
            int color = text.getCurrentTextColor();
            if (color == previous.text) text.setTextColor(TEXT);
            else if (color == previous.muted) text.setTextColor(MUTED);
            if (text instanceof EditText) text.setBackgroundTintList(ColorStateList.valueOf(palette.accent));
        }
        if (view.getBackground() instanceof android.graphics.drawable.ColorDrawable background) {
            int color = background.getColor();
            if ((color & 0x00ffffff) == (previous.background & 0x00ffffff))
                view.setBackgroundColor((color & 0xff000000) | (BG & 0x00ffffff));
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) recolorNative(group.getChildAt(i), previous);
    }
}
