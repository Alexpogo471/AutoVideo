package dev.autovideo.probe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.UUID;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Car-only fallback editor for a specifically selected DOM field. The car IME edits a real
 * native EditText; fixed JavaScript writes that text back to the captured field. There is no
 * JavascriptInterface or native entry point exposed to frames. Field text exists only in the
 * page, transient Java objects, and the native editor; it is never logged or persisted.
 */
public final class WebFieldEditor {
    private final Context context;
    private final WebView web;
    private final FrameLayout host;
    private final CarInputBridge inputBridge;
    private final String key = "__autovideo_editor_" + UUID.randomUUID().toString().replace("-", "");
    private Consumer<Boolean> editingListener;
    private Consumer<String> statusListener;
    private LinearLayout bar;
    private EditText editor;
    private TextWatcher watcher;
    private boolean destroyed;
    private boolean editing;
    private boolean pending;
    private boolean keyboardObserved;
    private long keyboardStarted;
    private long generation;
    private String token = "";
    private final Runnable flush = () -> apply(false);
    private final Runnable keyboardMonitor = this::monitorKeyboard;

    public WebFieldEditor(Context context, WebView web, FrameLayout host, CarInputBridge inputBridge) {
        this.context = context;
        this.web = web;
        this.host = host;
        this.inputBridge = inputBridge;
    }

    public void setEditingListener(Consumer<Boolean> listener) { editingListener = listener; }
    public void setStatusListener(Consumer<String> listener) { statusListener = listener; }

    /** Returns whether capture was queued; its result and errors arrive asynchronously. */
    public boolean requestInput() {
        return requestInput(true);
    }

    public boolean requestInput(boolean explain) {
        if (destroyed) return false;
        if (pending) return true;
        if (editing) {
            openKeyboard(generation);
            return true;
        }
        stop();
        pending = true;
        long request = ++generation;
        token = Long.toString(request);
        String capture = String.format(Locale.ROOT, """
                (function(k,t){
                  try {
                    var root=document, d=root, e=d.activeElement;
                    for(var i=0;i<24 && e;i++) {
                      if(e.shadowRoot && e.shadowRoot.activeElement) {e=e.shadowRoot.activeElement;continue;}
                      if(e.tagName==='IFRAME' || e.tagName==='FRAME') {
                        try {d=e.contentDocument;if(!d)return JSON.stringify({ok:false,code:'frame'});e=d.activeElement;continue;}
                        catch(x){return JSON.stringify({ok:false,code:'frame'});}
                      }
                      break;
                    }
                    if(!e || !e.isConnected || e.disabled || e.readOnly)
                      return JSON.stringify({ok:false,code:'field'});
                    var tag=e.tagName.toLowerCase(), type=(e.type||'text').toLowerCase();
                    var rich=e.isContentEditable;
                    if(tag==='input' && !/^(text|search|email|url|tel|number|password)$/.test(type))
                      return JSON.stringify({ok:false,code:'field'});
                    if(tag!=='input' && tag!=='textarea' && !rich)
                      return JSON.stringify({ok:false,code:'field'});
                    if(rich && tag!=='input' && tag!=='textarea') {
                      while(e.parentElement && e.parentElement.isContentEditable)e=e.parentElement;
                    }
                    var value=(tag==='input'||tag==='textarea')?String(e.value):String(e.innerText||e.textContent||'');
                    var start=value.length,end=value.length;
                    try {if(typeof e.selectionStart==='number'){start=e.selectionStart;end=e.selectionEnd;}}catch(x){}
                    window[k]={node:e,root:root,doc:e.ownerDocument,token:t};
                    return JSON.stringify({ok:true,tag:tag,type:type,value:value,start:start,end:end,
                      multiline:tag==='textarea'||rich,maxLength:e.maxLength||-1});
                  } catch(x){return JSON.stringify({ok:false,code:'field'});}
                })(%s,%s)
                """, JSONObject.quote(key), JSONObject.quote(token));
        try {
            web.evaluateJavascript(capture, result -> {
                if (destroyed || request != generation) return;
                pending = false;
                try {
                    JSONObject data = object(result);
                    if (!data.optBoolean("ok")) {
                        if (explain) status("frame".equals(data.optString("code"))
                                ? "Поле находится во внешнем фрейме. Откройте исходный сайт или введите текст на телефоне."
                                : "Сначала коснитесь нужного поля поиска на странице, затем нажмите «Ввод».");
                        return;
                    }
                    showEditor(data, request);
                } catch (Exception malformed) {
                    if (explain) status("Не удалось подключиться к выбранному полю страницы.");
                }
            });
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            pending = false;
            if (explain) status("Браузер сейчас не может открыть редактор поля.");
            return false;
        }
    }

    private void showEditor(JSONObject data, long request) {
        bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(AppTheme.palette(context).panel);
        LinearLayout fieldColumn = new LinearLayout(context);
        fieldColumn.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText("password".equals(data.optString("type")) ? "Ввод пароля" : "Поиск / ввод");
        title.setTextColor(AppTheme.palette(context).muted);
        title.setTextSize(10);
        fieldColumn.addView(title, new LinearLayout.LayoutParams(-1, dp(13)));
        editor = new EditText(context);
        String type = data.optString("type");
        int inputType = InputType.TYPE_CLASS_TEXT;
        if ("password".equals(type)) inputType |= InputType.TYPE_TEXT_VARIATION_PASSWORD;
        else if ("email".equals(type)) inputType |= InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;
        else if ("url".equals(type)) inputType |= InputType.TYPE_TEXT_VARIATION_URI;
        else if ("tel".equals(type)) inputType = InputType.TYPE_CLASS_PHONE;
        else if ("number".equals(type)) inputType = InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED;
        editor.setInputType(inputType);
        editor.setSingleLine(!data.optBoolean("multiline"));
        if ("password".equals(type)) editor.setTransformationMethod(
                android.text.method.PasswordTransformationMethod.getInstance());
        editor.setMaxLines(2);
        editor.setTextColor(AppTheme.palette(context).text);
        editor.setBackgroundTintList(ColorStateList.valueOf(AppTheme.palette(context).accent));
        editor.setTextSize(17);
        editor.setPadding(dp(5), 0, dp(5), 0);
        editor.setImeOptions(("search".equals(type) ? EditorInfo.IME_ACTION_SEARCH : EditorInfo.IME_ACTION_DONE)
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        editor.setShowSoftInputOnFocus(false);
        int maxLength = data.optInt("maxLength", -1);
        if (maxLength > 0) editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        editor.setText(data.optString("value"));
        int length = editor.length();
        int start = Math.max(0, Math.min(length, data.optInt("start", length)));
        int end = Math.max(start, Math.min(length, data.optInt("end", length)));
        editor.setSelection(start, end);
        fieldColumn.addView(editor, new LinearLayout.LayoutParams(-1, dp(43)));
        bar.addView(fieldColumn, new LinearLayout.LayoutParams(0, -1, 1));
        Button close = new Button(context);
        close.setText("×");
        close.setTextSize(22);
        close.setTextColor(AppTheme.palette(context).text);
        close.setBackgroundTintList(ColorStateList.valueOf(AppTheme.palette(context).panel));
        close.setContentDescription("Закрыть ввод");
        close.setOnClickListener(view -> { apply(false); stop(); });
        bar.addView(close, new LinearLayout.LayoutParams(dp(52), -1));
        watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable value) {
                web.removeCallbacks(flush);
                web.postDelayed(flush, 35);
            }
        };
        editor.addTextChangedListener(watcher);
        editor.setOnClickListener(view -> openKeyboard(request));
        host.addView(bar, new FrameLayout.LayoutParams(-1, dp(56), Gravity.TOP));
        setEditing(true);
        editor.post(() -> openKeyboard(request));
    }

    private void openKeyboard(long request) {
        if (destroyed || request != generation || !editing || editor == null) return;
        keyboardObserved = false;
        keyboardStarted = SystemClock.uptimeMillis();
        if (!inputBridge.requestInput(editor, () -> apply(true))) {
            status("Не удалось открыть штатную клавиатуру для поля страницы.");
            return;
        }
        web.removeCallbacks(keyboardMonitor);
        web.postDelayed(keyboardMonitor, 300);
    }

    public void refreshTheme() {
        if (bar == null || editor == null) return;
        AppTheme.Palette colors = AppTheme.palette(context);
        bar.setBackgroundColor(colors.panel);
        editor.setTextColor(colors.text);
        editor.setBackgroundTintList(ColorStateList.valueOf(colors.accent));
        if (bar.getChildAt(0) instanceof LinearLayout fields && fields.getChildAt(0) instanceof TextView title)
            title.setTextColor(colors.muted);
        if (bar.getChildAt(1) instanceof Button close) {
            close.setTextColor(colors.text);
            close.setBackgroundTintList(ColorStateList.valueOf(colors.panel));
        }
    }

    private void apply(boolean submit) {
        if (destroyed || !editing || editor == null) return;
        web.removeCallbacks(flush);
        long request = generation;
        String value = editor.getText().toString();
        int start = Math.max(0, editor.getSelectionStart());
        int end = Math.max(start, editor.getSelectionEnd());
        String script = String.format(Locale.ROOT, """
                (function(k,t,value,start,end,submit){
                  try {
                    var s=window[k],e=s&&s.node;
                    if(!s || s.token!==t || s.root!==document || !e || !e.isConnected || e.ownerDocument!==s.doc)
                      return JSON.stringify({ok:false,code:'stale'});
                    if(e.disabled||e.readOnly)return JSON.stringify({ok:false,code:'stale'});
                    var tag=e.tagName.toLowerCase(),w=e.ownerDocument.defaultView;
                    if(tag==='input'||tag==='textarea') {
                      var proto=tag==='input'?w.HTMLInputElement.prototype:w.HTMLTextAreaElement.prototype;
                      var setter=Object.getOwnPropertyDescriptor(proto,'value').set;
                      setter.call(e,value);
                      try {e.setSelectionRange(Math.min(start,value.length),Math.min(end,value.length));}catch(x){}
                    } else if(e.isContentEditable) e.textContent=value;
                    else return JSON.stringify({ok:false,code:'stale'});
                    var input;
                    try {input=new w.InputEvent('input',{bubbles:true,composed:true,inputType:'insertReplacementText',data:value});}
                    catch(x){input=new w.Event('input',{bubbles:true,composed:true});}
                    e.dispatchEvent(input);
                    e.dispatchEvent(new w.Event('change',{bubbles:true,composed:true}));
                    if(submit) {
                      if(!e.isConnected)return JSON.stringify({ok:false,code:'stale'});
                      var go=e.dispatchEvent(new w.KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true,composed:true}));
                      e.dispatchEvent(new w.KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,composed:true}));
                      var form=e.form;
                      if(go && form && form.isConnected && form.checkValidity() && typeof form.requestSubmit==='function')form.requestSubmit();
                    }
                    return JSON.stringify({ok:true});
                  } catch(x){return JSON.stringify({ok:false,code:'update'});}
                })(%s,%s,%s,%d,%d,%s)
                """, JSONObject.quote(key), JSONObject.quote(token), JSONObject.quote(value), start, end, submit);
        try {
            web.evaluateJavascript(script, result -> {
                if (destroyed || request != generation) return;
                try {
                    JSONObject reply = object(result);
                    if (!reply.optBoolean("ok")) {
                        stop();
                        status("Поле страницы изменилось. Снова коснитесь нужного поля и нажмите «Ввод».");
                    } else if (submit) stop();
                } catch (Exception malformed) {
                    stop();
                    status("Сайт не подтвердил изменение выбранного поля.");
                }
            });
        } catch (RuntimeException | LinkageError unavailable) {
            stop();
            status("Не удалось передать текст выбранному полю страницы.");
        }
    }

    private void monitorKeyboard() {
        if (destroyed || !editing) return;
        if (inputBridge.isInputActive()) keyboardObserved = true;
        else if (keyboardObserved || SystemClock.uptimeMillis() - keyboardStarted >= 1500) {
            apply(false);
            stop();
            return;
        }
        web.postDelayed(keyboardMonitor, 300);
    }

    /** Discards only the native mirror/captured reference; it never clears the page field. */
    public void stop() {
        ++generation;
        pending = false;
        web.removeCallbacks(flush);
        web.removeCallbacks(keyboardMonitor);
        if (editing) inputBridge.stopInput();
        if (editor != null) {
            if (watcher != null) editor.removeTextChangedListener(watcher);
            editor.setOnClickListener(null);
            editor.setText("");
        }
        editor = null;
        watcher = null;
        if (bar != null) host.removeView(bar);
        bar = null;
        setEditing(false);
        String previous = token;
        token = "";
        if (!previous.isEmpty()) {
            try {
                web.evaluateJavascript("(function(k,t){var s=window[k];if(s&&s.token===t)delete window[k];})("
                        + JSONObject.quote(key) + "," + JSONObject.quote(previous) + ")", null);
            } catch (RuntimeException | LinkageError ignored) { /* The page may already be gone. */ }
        }
    }

    public void destroy() {
        if (destroyed) return;
        stop();
        destroyed = true;
        editingListener = null;
        statusListener = null;
    }

    private void setEditing(boolean value) {
        if (editing == value) return;
        editing = value;
        if (editingListener != null) editingListener.accept(value);
    }
    private void status(String message) {
        if (!destroyed && statusListener != null) statusListener.accept(message);
    }
    private static JSONObject object(String result) throws Exception {
        Object value = new JSONTokener(result).nextValue();
        return value instanceof JSONObject ? (JSONObject) value : new JSONObject(String.valueOf(value));
    }
    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
}
