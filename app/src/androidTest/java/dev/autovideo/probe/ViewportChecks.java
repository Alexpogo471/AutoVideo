package dev.autovideo.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Real Chromium layout and touch tests, using local HTML in the separate debug app. */
final class ViewportChecks {
    private static final String URL = "https://viewport.test/";
    private static final String HTML = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"></head>
            <body style="margin:0"><div id="wide" style="width:1600px;height:1000px;background:#234">
            <button id="target" onclick="window.clicked=true" style="position:absolute;left:1450px;top:50px;width:120px;height:100px">Tap</button>
            </div></body></html>
            """;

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
                web.getSettings().setUseWideViewPort(true);
                web.getSettings().setLoadWithOverviewMode(true);
                FrameLayout frame = new FrameLayout(activity);
                frame.addView(web, new FrameLayout.LayoutParams(800, 600));
                activity.setContentView(frame);
                web.setWebViewClient(new WebViewClient() {
                    @Override public void onPageFinished(WebView view, String url) { loaded.countDown(); }
                });
                web.loadDataWithBaseURL(URL, HTML, "text/html", "UTF-8", null);
            });
            check(loaded.await(6, TimeUnit.SECONDS), "fixture did not load");
            WebView web = holder.get();
            eval(instrumentation, web, SiteViewport.script(URL, true, false, 800));
            waitFor(instrumentation, web, "document.querySelector('meta').content==='width=1024, user-scalable=yes'", "legacy mode changed");
            eval(instrumentation, web, SiteViewport.script(URL, true, true, 800));
            waitFor(instrumentation, web, fits(), "1600px page does not fit");
            // Actual input to the rightmost button must still hit its DOM target.
            JSONObject point = new JSONObject(eval(instrumentation, web,
                    "(function(){var r=document.getElementById('target').getBoundingClientRect();return {x:(r.left+r.width/2)*visualViewport.scale*devicePixelRatio,y:(r.top+r.height/2)*visualViewport.scale*devicePixelRatio};})()"));
            instrumentation.runOnMainSync(() -> {
                long now = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                        (float) point.optDouble("x"), (float) point.optDouble("y"), 0);
                MotionEvent up = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, down.getX(), down.getY(), 0);
                web.dispatchTouchEvent(down); web.dispatchTouchEvent(up);
                down.recycle(); up.recycle();
            });
            waitFor(instrumentation, web, "window.clicked===true", "scaled right-edge button missed touch");
            instrumentation.runOnMainSync(() -> web.setLayoutParams(new FrameLayout.LayoutParams(500, 600)));
            eval(instrumentation, web, SiteViewport.script(URL, true, true, 500));
            waitFor(instrumentation, web, fits(), "page does not fit narrower split window");
            SystemClock.sleep(350); // Let initial viewport callbacks settle before a late resize.
            eval(instrumentation, web, "document.getElementById('wide').style.width='1800px'");
            waitFor(instrumentation, web, fits(), "late width change was not fitted");
            eval(instrumentation, web, SiteViewport.script(URL, true, false, 500));
            waitFor(instrumentation, web, "document.querySelector('meta').content==='width=1024, user-scalable=yes'", "cannot switch fit off");
            waitFor(instrumentation, web, "visualViewport.scale>=.249", "ordinary zoom limit was not restored");
            eval(instrumentation, web, SiteViewport.script(URL, false, false, 500));
            waitFor(instrumentation, web, "document.querySelector('meta').content==='width=device-width, initial-scale=1'&&!window.__autoVideoDesktopViewport", "original viewport was not restored");
            eval(instrumentation, web, SiteViewport.script(URL, false, true, 500));
            waitFor(instrumentation, web, fits(), "wide mobile page does not fit");
            // Chromium clamps page scale to 0.1 even with a smaller minimum in
            // the meta tag. Beyond that limit, retain access via normal scrolling.
            eval(instrumentation, web, "document.getElementById('wide').style.width='1900px'");
            waitFor(instrumentation, web, "Math.abs(visualViewport.scale-.1)<.001&&document.documentElement.scrollWidth===1900",
                    "extremely wide page should remain scrollable at the engine zoom limit");
        } finally {
            instrumentation.runOnMainSync(() -> {
                WebView web = holder.get();
                if (web != null) { web.stopLoading(); web.destroy(); }
                activity.finish();
            });
        }
    }

    private static String fits() {
        return "visualViewport.width+5>=document.documentElement.scrollWidth&&visualViewport.width<2200";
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
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(message + ": " + eval(instrumentation, web,
                "JSON.stringify({visual:visualViewport.width,scale:visualViewport.scale,width:document.documentElement.scrollWidth,meta:document.querySelector('meta').content})"));
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
