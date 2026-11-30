package dev.autovideo.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Base64;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Real local media: pause/restore top-level and same-origin-frame playback. */
final class CameraPlaybackChecks {
    private static final String URL = "https://camera-playback.test/";

    static void run(Instrumentation instrumentation) throws Exception {
        Activity activity = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AtomicReference<WebView> holder = new AtomicReference<>();
        CountDownLatch loaded = new CountDownLatch(1);
        try {
            instrumentation.runOnMainSync(() -> {
                WebView web = new WebView(activity);
                holder.set(web);
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setMediaPlaybackRequiresUserGesture(false);
                FrameLayout frame = new FrameLayout(activity);
                frame.addView(web, new FrameLayout.LayoutParams(800, 600));
                activity.setContentView(frame);
                web.setWebViewClient(new WebViewClient() {
                    @Override public void onPageFinished(WebView view, String url) { loaded.countDown(); }
                });
                web.loadDataWithBaseURL(URL,
                        "<!doctype html><html><body><audio id='playing'></audio><audio id='paused'></audio><iframe id='frame'></iframe></body></html>",
                        "text/html", "UTF-8", null);
            });
            check(loaded.await(6, TimeUnit.SECONDS), "media fixture did not load");
            WebView web = holder.get();
            eval(instrumentation, web, "var a=document.getElementById('playing'),b=document.getElementById('paused'),"
                    + "fd=document.getElementById('frame').contentDocument;fd.body.innerHTML='<audio id=inside></audio>';"
                    + "var c=fd.getElementById('inside');[a,b,c].forEach(function(v){v.muted=true;v.src="
                    + JSONObject.quote(wavData()) + ";v.load();});true");
            waitFor(instrumentation, web, "[a,b,c].every(function(v){return v.readyState>0;})", "media metadata unavailable");
            eval(instrumentation, web, "a.currentTime=2;b.currentTime=1;c.currentTime=3;a.play();c.play();true");
            waitFor(instrumentation, web, "!a.paused&&b.paused&&!c.paused", "fixture did not begin playback");

            WebPlaybackState checkpoint = WebPlaybackState.fromJavascript(eval(instrumentation, web,
                    WebPlaybackState.CHECKPOINT_SCRIPT));
            check(checkpoint != null && checkpoint.data.getJSONArray("media").length() == 3
                    && !checkpoint.canRetainDocument(true), "checkpoint did not capture both documents");
            check("true".equals(eval(instrumentation, web, "!a.paused&&b.paused&&!c.paused")),
                    "checkpoint interrupted playback");
            WebPlaybackState state = capture(instrumentation, web);
            check(state.canRetainDocument(true), "same-origin media should be retained");
            check(!state.canRetainDocument(false), "persisted state must not authorize retaining a different document");
            check(state.data.getJSONArray("media").length() == 3, "frame media was not captured");
            check("true".equals(eval(instrumentation, web, "a.paused&&b.paused&&c.paused")), "interruption did not pause every player");
            check("true".equals(eval(instrumentation, web, WebPlaybackState.holdStillSafeScript())), "paused tree reported unsafe");
            eval(instrumentation, web, "a.play().catch(function(e){window.holdError=e.name;});true");
            waitFor(instrumentation, web, "a.paused&&window.holdError==='AbortError'", "page resumed playback during camera hold");

            restore(instrumentation, web, state, 1);
            eval(instrumentation, web, WebPlaybackState.releaseHoldScript());
            check("true".equals(eval(instrumentation, web, "!window.__autoVideoCameraHold")),
                    "completed restoration retained document or media references");
            check("true".equals(eval(instrumentation, web,
                    "!a.paused&&b.paused&&!c.paused&&a.currentTime>=2&&a.currentTime<4&&c.currentTime>=3&&c.currentTime<5")),
                    "playing state or position was not restored, or manually paused media restarted");
            eval(instrumentation, web, "a.pause();c.pause();true");
            WebPlaybackState paused = capture(instrumentation, web);
            restore(instrumentation, web, paused, 2);
            check("true".equals(eval(instrumentation, web, "a.paused&&b.paused&&c.paused")), "manually paused page restarted after camera");

            WebPlaybackState beforeReplacement = capture(instrumentation, web);
            eval(instrumentation, web, "var replacement=a.cloneNode(true);a.replaceWith(replacement);a=replacement;a.load();true");
            waitFor(instrumentation, web, "a.readyState>0", "replacement media did not load");
            check("\"blocked\"".equals(eval(instrumentation, web, beforeReplacement.restoreScript(3, true))),
                    "same-duration replacement was mistaken for interrupted media");

            eval(instrumentation, web, "a.play();true");
            waitFor(instrumentation, web, "!a.paused", "same-node replacement fixture did not begin playback");
            WebPlaybackState beforeSourceChange = capture(instrumentation, web);
            eval(instrumentation, web, "fetch(a.src).then(function(r){return r.blob();}).then(function(blob){"
                    + "window.changedSource=URL.createObjectURL(blob);a.src=changedSource;a.load();});true");
            waitFor(instrumentation, web, "window.changedSource&&a.currentSrc===changedSource&&a.readyState>0",
                    "same-node replacement media did not load");
            check("\"blocked\"".equals(eval(instrumentation, web, beforeSourceChange.restoreScript(4, true))),
                    "same video node with a changed source resumed the replacement clip");
            check("true".equals(eval(instrumentation, web, "a.paused")), "replacement clip started automatically");
            check(!beforeSourceChange.data.toString().contains("data:audio") && !beforeSourceChange.data.toString().contains("blob:"),
                    "media URL leaked into persisted playback state");

            WebPlaybackState beforeNewFrame = capture(instrumentation, web);
            eval(instrumentation, web, "var added=document.createElement('iframe');document.body.appendChild(added);true");
            waitFor(instrumentation, web, "!added.isConnected", "new frame was left running behind the camera");
            check("false".equals(eval(instrumentation, web, WebPlaybackState.holdStillSafeScript())),
                    "changed frame tree remained eligible for retention");
            check("\"unsafe\"".equals(eval(instrumentation, web, beforeNewFrame.restoreScript(5, true))),
                    "changed document did not request reload fallback");

            eval(instrumentation, web, WebPlaybackState.releaseHoldScript());
            eval(instrumentation, web,
                    "var opaque=document.createElement('iframe');opaque.sandbox='';opaque.srcdoc='<html><body>opaque</body></html>';document.body.appendChild(opaque);true");
            waitFor(instrumentation, web, "opaque.contentDocument===null", "sandboxed frame did not become opaque");
            WebPlaybackState opaqueState = capture(instrumentation, web);
            check(opaqueState.data.optBoolean("opaqueFrames"), "inaccessible frame was not recorded");
            check(!opaqueState.canRetainDocument(true), "inaccessible player must use reload fallback");
        } finally {
            instrumentation.runOnMainSync(() -> {
                WebView web = holder.get();
                if (web != null) { web.stopLoading(); web.destroy(); }
                activity.finish();
            });
        }
    }

    private static WebPlaybackState capture(Instrumentation instrumentation, WebView web) throws Exception {
        WebPlaybackState result = WebPlaybackState.fromJavascript(eval(instrumentation, web,
                WebPlaybackState.captureScript(true, URL, true)));
        check(result != null, "capture did not return a valid playback state");
        return result;
    }

    private static void restore(Instrumentation instrumentation, WebView web, WebPlaybackState state, int token) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 3000;
        do {
            String result = eval(instrumentation, web, state.restoreScript(token, true));
            if ("\"done\"".equals(result)) return;
            check("\"waiting\"".equals(result), "unexpected restore result: " + result);
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("media restore timed out");
    }

    private static String wavData() {
        // Eight seconds of silent 8-bit PCM. No network and no audible test sound.
        byte[] bytes = new byte[44 + 8 * 8000];
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(bytes.length - 8).putInt(0x45564157).putInt(0x20746d66)
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(8000).putInt(8000)
                .putShort((short) 1).putShort((short) 8).putInt(0x61746164).putInt(bytes.length - 44);
        Arrays.fill(bytes, 44, bytes.length, (byte) 128);
        return "data:audio/wav;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    private static String eval(Instrumentation instrumentation, WebView web, String script) throws Exception {
        AtomicReference<String> value = new AtomicReference<>();
        CountDownLatch finished = new CountDownLatch(1);
        instrumentation.runOnMainSync(() -> web.evaluateJavascript(script, result -> { value.set(result); finished.countDown(); }));
        check(finished.await(5, TimeUnit.SECONDS), "JavaScript timed out");
        return value.get();
    }

    private static void waitFor(Instrumentation instrumentation, WebView web, String condition, String message) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 4000;
        do {
            if ("true".equals(eval(instrumentation, web, condition))) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(message);
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
