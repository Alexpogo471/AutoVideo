package dev.autovideo.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Real frame injection and trusted touch; synthetic media avoids network/codec dependencies. */
final class VideoFullscreenChecks {
    private static final String FIXTURE = """
            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0}button{position:absolute;left:0;top:0;width:100%;height:48px}
            video{position:absolute;left:0;top:50px;width:100%;height:180px}</style>
            <button id="start" onclick="v.dispatchEvent(new Event('playing'))">Start video</button>
            <div id="player"><video id="v"></video></div><script>
            window.source='clip-1';window.duration=600;window.requests=0;
            window.v=document.getElementById('v');
            Object.defineProperties(v,{paused:{get:()=>false},ended:{get:()=>false},
              readyState:{get:()=>4},duration:{get:()=>window.duration},currentSrc:{get:()=>window.source}});
            v.requestFullscreen=function(){requests++;return Promise.resolve();};
            window.fixtureReady=true;parent.postMessage('fixtureReady','*');
            </script>
            """;

    static void run(Instrumentation instrumentation) throws Exception {
        Activity activity = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AtomicReference<WebView> holder = new AtomicReference<>();
        AtomicReference<VideoFullscreen> controller = new AtomicReference<>();
        AtomicInteger expanded = new AtomicInteger();
        try {
            instrumentation.runOnMainSync(() -> {
                WebView web = new WebView(activity);
                holder.set(web);
                web.getSettings().setJavaScriptEnabled(true);
                FrameLayout frame = new FrameLayout(activity);
                frame.addView(web, new FrameLayout.LayoutParams(800, 700));
                activity.setContentView(frame);
                controller.set(VideoFullscreen.install(web, expanded::incrementAndGet));
                controller.get().setEnabled(true);
                web.setWebViewClient(new WebViewClient() {
                    @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                        controller.get().onPageStarted();
                    }
                    @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                        if (!"fullscreen-player.test".equals(request.getUrl().getHost())) return null;
                        return new WebResourceResponse("text/html", "UTF-8",
                                new ByteArrayInputStream(FIXTURE.getBytes(StandardCharsets.UTF_8)));
                    }
                });
                web.loadDataWithBaseURL("https://fullscreen.test/", FIXTURE, "text/html", "UTF-8", null);
            });
            WebView web = holder.get();
            waitFor(instrumentation, web, "window.fixtureReady===true", "fixture did not load");
            SystemClock.sleep(150);
            eval(instrumentation, web, "v.dispatchEvent(new Event('playing'))");
            SystemClock.sleep(150);
            check(expanded.get() == 0, "autoplay without a user action expanded the page");
            tapStart(instrumentation, web);
            waitCount(expanded, 1, "user-started video did not expand");
            SystemClock.sleep(350);
            eval(instrumentation, web, "v.dispatchEvent(new Event('playing'))");
            SystemClock.sleep(150);
            check(expanded.get() == 1, "buffering expanded the same video twice");
            instrumentation.runOnMainSync(() -> controller.get().suppressCurrentVideo());
            tapStart(instrumentation, web);
            SystemClock.sleep(150);
            check(expanded.get() == 1, "explicit exit was undone for the same video");
            eval(instrumentation, web, "source='clip-2'");
            tapStart(instrumentation, web);
            waitCount(expanded, 2, "new video was suppressed with the old video");
            instrumentation.runOnMainSync(() -> controller.get().setEnabled(false));
            eval(instrumentation, web, "source='disabled-clip'");
            tapStart(instrumentation, web);
            SystemClock.sleep(150);
            check(expanded.get() == 2, "disabled preference still expanded video");
            instrumentation.runOnMainSync(() -> controller.get().setEnabled(true));
            for (String filter : new String[]{"v.muted=true", "v.loop=true", "duration=5",
                    "v.style.width='80px'", "document.getElementById('player').className='ad-showing'"}) {
                eval(instrumentation, web, "source='filtered-'+Math.random();v.muted=false;v.loop=false;duration=600;"
                        + "v.style.width='100%';document.getElementById('player').className='';" + filter);
                tapStart(instrumentation, web);
                SystemClock.sleep(80);
                check(expanded.get() == 2, "preview/ad filter failed: " + filter);
            }
            // A different-origin embedded player receives its own document-start handler.
            instrumentation.runOnMainSync(() -> web.loadDataWithBaseURL("https://fullscreen.test/frames", """
                    <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
                    <style>html,body{margin:0;width:100%;height:100%}iframe{border:0;width:100%;height:100%}</style>
                    <script>addEventListener('message',e=>{if(e.data==='fixtureReady')window.fixtureReady=true})</script>
                    <iframe src="https://fullscreen-player.test/" allow="fullscreen"></iframe>
                    """, "text/html", "UTF-8", null));
            waitFor(instrumentation, web, "window.fixtureReady===true", "cross-origin fixture did not load");
            SystemClock.sleep(150);
            tap(instrumentation, web, 100, 50);
            waitCount(expanded, 3, "cross-origin player did not expand");
            instrumentation.runOnMainSync(() -> controller.get().close());
        } finally {
            instrumentation.runOnMainSync(() -> {
                if (controller.get() != null) controller.get().close();
                if (holder.get() != null) { holder.get().stopLoading(); holder.get().destroy(); }
                activity.finish();
            });
        }
    }

    private static void tapStart(Instrumentation instrumentation, WebView web) throws Exception {
        JSONObject point = new JSONObject(eval(instrumentation, web,
                "(function(){var r=document.getElementById('start').getBoundingClientRect();return {x:(r.left+r.width/2)*visualViewport.scale*devicePixelRatio,y:(r.top+r.height/2)*visualViewport.scale*devicePixelRatio};})()"));
        tap(instrumentation, web, (float) point.optDouble("x"), (float) point.optDouble("y"));
    }

    private static void tap(Instrumentation instrumentation, WebView web, float x, float y) {
        instrumentation.runOnMainSync(() -> {
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent up = MotionEvent.obtain(now, now + 30, MotionEvent.ACTION_UP, x, y, 0);
            web.dispatchTouchEvent(down); web.dispatchTouchEvent(up);
            down.recycle(); up.recycle();
        });
    }

    private static String eval(Instrumentation instrumentation, WebView web, String script) throws Exception {
        AtomicReference<String> value = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        instrumentation.runOnMainSync(() -> web.evaluateJavascript(script, result -> { value.set(result); done.countDown(); }));
        check(done.await(5, TimeUnit.SECONDS), "JavaScript timed out");
        return value.get();
    }

    private static void waitFor(Instrumentation instrumentation, WebView web, String expression, String message) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            if ("true".equals(eval(instrumentation, web, expression))) return;
            SystemClock.sleep(80);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(message);
    }

    private static void waitCount(AtomicInteger value, int expected, String message) {
        long deadline = SystemClock.uptimeMillis() + 4000;
        while (value.get() < expected && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(80);
        check(value.get() == expected, message + ": " + value.get());
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
