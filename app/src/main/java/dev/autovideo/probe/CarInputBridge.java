package dev.autovideo.probe;

import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.webkit.WebView;
import android.widget.EditText;

import com.google.android.apps.auto.sdk.CarActivity;
import com.google.android.gms.car.input.CarEditable;
import com.google.android.gms.car.input.CarEditableListener;
import com.google.android.gms.car.input.InputManager;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Connects native EditText editors to the legacy car IME. Page-field editing is delegated to
 * the configured webInputRequest callback; this class never uses Chromium's InputConnection.
 * No JavaScript interface, DOM text extraction, or input logging is used here.
 * Android Auto remains responsible for keyboard availability and its input restrictions.
 *
 * All public methods are called on the car/browser UI thread. The returned InputConnection
 * preserves the delegate's handler; its mutating callbacks do not inspect Android Views.
 */
public final class CarInputBridge {
    private final CarActivity host;
    private final WebView web;
    private final Handler uiHandler;
    private final float tapSlopSquared;
    private Consumer<String> statusListener;
    private Runnable webInputRequest;
    private boolean attached;
    private boolean destroyed;
    private volatile EditorSession session;
    private InputManager inputManager;
    private boolean tapCandidate;
    private float touchDownX;
    private float touchDownY;
    private final Runnable touchRequest = () -> {
        if (webInputRequest != null) webInputRequest.run();
    };

    public CarInputBridge(CarActivity host, WebView web) {
        this.host = host;
        this.web = web;
        uiHandler = new Handler(web.getWebViewLooper());
        float touchSlop = ViewConfiguration.get(web.getContext()).getScaledTouchSlop();
        tapSlopSquared = touchSlop * touchSlop;
    }

    public void setStatusListener(Consumer<String> listener) { statusListener = listener; }
    public void setWebInputRequest(Runnable request) { webInputRequest = request; }
    public boolean isInputActive() {
        try { return inputManager != null && inputManager.isValid() && inputManager.isInputActive(); }
        catch (RuntimeException | LinkageError ignored) { return false; }
    }

    /** Observes taps without consuming them or preventing WebView scrolling. */
    public void attach() {
        if (destroyed || attached) return;
        attached = true;
        web.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    web.removeCallbacks(touchRequest);
                    touchDownX = event.getX();
                    touchDownY = event.getY();
                    tapCandidate = event.getPointerCount() == 1;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (tapCandidate && !withinTapSlop(event)) {
                        tapCandidate = false;
                        web.removeCallbacks(touchRequest);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    web.removeCallbacks(touchRequest);
                    if (tapCandidate && withinTapSlop(event)
                            && event.getEventTime() - event.getDownTime()
                            < ViewConfiguration.getLongPressTimeout()) {
                        // Chromium updates focused-frame/editor state after the actual tap.
                        web.postDelayed(touchRequest, 180);
                    }
                    tapCandidate = false;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    tapCandidate = false;
                    web.removeCallbacks(touchRequest);
                    break;
            }
            return false;
        });
    }

    private boolean withinTapSlop(MotionEvent event) {
        if (event.getPointerCount() != 1) return false;
        float dx = event.getX() - touchDownX;
        float dy = event.getY() - touchDownY;
        return dx * dx + dy * dy <= tapSlopSquared;
    }

    public void detach() {
        web.removeCallbacks(touchRequest);
        if (attached) web.setOnTouchListener(null);
        attached = false;
        stopInput();
    }

    /** Optional adapter for native URL and prompt EditTexts outside the WebView. */
    public boolean requestInput(EditText field, Runnable onSubmit) {
        if (!ready() || field == null || !field.isEnabled()) return false;
        stopInput();
        field.requestFocus();
        EditorInfo info = new EditorInfo();
        final InputConnection connection;
        try {
            connection = field.onCreateInputConnection(info);
        } catch (RuntimeException | LinkageError unavailable) {
            status("Поле не предоставило интерфейс ввода Android Auto.");
            return false;
        }
        if (connection == null) {
            status("Не удалось подключить клавиатуру к выбранному полю.");
            return false;
        }
        return start(connection, info, onSubmit, true);
    }

    private boolean ready() {
        if (destroyed || !attached) { status("Интерфейс ввода ещё не подключён."); return false; }
        if (Looper.myLooper() != web.getWebViewLooper()) { status("Вызов ввода вне потока браузера."); return false; }
        return true;
    }

    private boolean start(InputConnection connection, EditorInfo info, Runnable submit, boolean report) {
        stopInput();
        try {
            InputManager manager = host.a();
            if (manager == null || !manager.isValid()) {
                if (report) status("Android Auto сейчас не предоставляет клавиатуру.");
                return false;
            }
            EditorSession next = new EditorSession(connection, info, submit);
            session = next;
            inputManager = manager;
            manager.startInput(next);
            if (report) status("Клавиатура Android Auto запрошена для выбранного поля.");
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            stopInput();
            if (report) status("Не удалось открыть клавиатуру Android Auto для этого поля.");
            return false;
        }
    }

    /** Also call before navigation, pause, replacing a WebView, or showing another editor. */
    public void stopInput() {
        web.removeCallbacks(touchRequest);
        tapCandidate = false;
        EditorSession old = session;
        session = null;
        if (old != null) old.enabled = false;
        InputManager manager = inputManager;
        inputManager = null;
        if (manager != null && old != null) {
            try {
                if (manager.isCurrentCarEditable(old)) manager.stopInput();
            } catch (RuntimeException | LinkageError ignored) { /* The host can disconnect first. */ }
        }
    }

    public void destroy() {
        if (destroyed) return;
        detach();
        destroyed = true;
        statusListener = null;
        webInputRequest = null;
    }

    private void status(String message) {
        if (!destroyed && statusListener != null) statusListener.accept(message);
    }

    private static boolean submits(int action) {
        action &= EditorInfo.IME_MASK_ACTION;
        return action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_SEARCH
                || action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_DONE;
    }

    private final class EditorSession implements CarEditable {
        private final EditorInfo initial;
        private final InputConnection connection;
        private final Runnable nativeSubmit;
        private final AtomicBoolean nativeSubmitQueued = new AtomicBoolean();
        private volatile CarEditableListener listener;
        private volatile boolean enabled = true;

        EditorSession(InputConnection target, EditorInfo initial, Runnable nativeSubmit) {
            this.initial = initial;
            this.nativeSubmit = nativeSubmit;
            connection = new InputConnectionWrapper(target, false) {
                private boolean allowed() { return enabled && session == EditorSession.this && !destroyed; }

                @Override public boolean commitText(CharSequence text, int cursor) {
                    return allowed() && super.commitText(text, cursor);
                }
                @Override public boolean setComposingText(CharSequence text, int cursor) {
                    return allowed() && super.setComposingText(text, cursor);
                }
                @Override public boolean setComposingRegion(int start, int end) {
                    return allowed() && super.setComposingRegion(start, end);
                }
                @Override public boolean deleteSurroundingText(int before, int after) {
                    return allowed() && super.deleteSurroundingText(before, after);
                }
                @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
                    return allowed() && super.deleteSurroundingTextInCodePoints(before, after);
                }
                @Override public boolean setSelection(int start, int end) {
                    if (!allowed() || !super.setSelection(start, end)) return false;
                    // Only report a selection explicitly accepted by the actual editor. Do not infer
                    // cursor positions from text lengths: composition/JS/Unicode can change them.
                    CarEditableListener callback = listener;
                    if (callback != null && nativeSubmit != null) callback.onUpdateSelection(-1, -1, start, end);
                    return true;
                }
                @Override public boolean performEditorAction(int action) {
                    if (!allowed()) return false;
                    if (nativeSubmit != null && submits(action)) {
                        return submitOnce();
                    }
                    boolean accepted = super.performEditorAction(action);
                    if (!accepted && submits(action)) {
                        // Preserve normal native editor handling when no submit callback was supplied.
                        long time = android.os.SystemClock.uptimeMillis();
                        accepted = super.sendKeyEvent(new KeyEvent(time, time, KeyEvent.ACTION_DOWN,
                                KeyEvent.KEYCODE_ENTER, 0));
                        accepted |= super.sendKeyEvent(new KeyEvent(time, time, KeyEvent.ACTION_UP,
                                KeyEvent.KEYCODE_ENTER, 0));
                    }
                    if (submits(action)) {
                        Runnable finish = () -> uiHandler.post(() -> {
                            if (session == EditorSession.this) stopInput();
                        });
                        android.os.Handler targetHandler = getHandler();
                        if (targetHandler != null) targetHandler.post(finish);
                        else finish.run();
                    }
                    return accepted;
                }
                @Override public boolean sendKeyEvent(KeyEvent event) {
                    if (!allowed()) return false;
                    if (nativeSubmit != null && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                        return event.getAction() != KeyEvent.ACTION_DOWN
                                || performEditorAction(EditorInfo.IME_ACTION_DONE);
                    }
                    return super.sendKeyEvent(event);
                }
                @Override public boolean finishComposingText() {
                    return allowed() && super.finishComposingText();
                }
                @Override public boolean performContextMenuAction(int id) {
                    return allowed() && super.performContextMenuAction(id);
                }
            };
        }

        private boolean submitOnce() {
            if (!nativeSubmitQueued.compareAndSet(false, true)) return true;
            // The browser's native start page leaves WebView detached. View.post()
            // would wait for attachment, which itself depends on this submit.
            boolean posted = uiHandler.post(() -> {
                if (session != this || destroyed) return;
                try {
                    nativeSubmit.run();
                } finally {
                    // The callback may start a new editor; do not close that session.
                    if (session == this) stopInput();
                }
            });
            if (!posted) nativeSubmitQueued.set(false);
            return posted;
        }

        @Override public InputConnection onCreateInputConnection(EditorInfo out) {
            if (session != this || destroyed) return null;
            // Preserve keyboard type, password flags, IME actions and initial selection without
            // extracting/duplicating surrounding text. The native EditText owns the editor.
            out.inputType = initial.inputType;
            out.imeOptions = initial.imeOptions | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
            out.privateImeOptions = initial.privateImeOptions;
            out.actionLabel = initial.actionLabel;
            out.actionId = initial.actionId;
            out.initialSelStart = initial.initialSelStart;
            out.initialSelEnd = initial.initialSelEnd;
            out.initialCapsMode = initial.initialCapsMode;
            out.hintText = initial.hintText;
            out.label = initial.label;
            out.packageName = initial.packageName;
            out.fieldId = initial.fieldId;
            out.fieldName = initial.fieldName;
            out.hintLocales = initial.hintLocales;
            out.contentMimeTypes = initial.contentMimeTypes;
            return connection;
        }

        @Override public void setCarEditableListener(CarEditableListener listener) {
            this.listener = listener;
            if (listener != null && initial.initialSelStart >= 0 && initial.initialSelEnd >= 0)
                listener.onUpdateSelection(initial.initialSelStart, initial.initialSelEnd,
                        initial.initialSelStart, initial.initialSelEnd);
        }

        @Override public void setInputEnabled(boolean enabled) { this.enabled = enabled; }
    }
}
