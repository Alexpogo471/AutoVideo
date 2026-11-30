package dev.autovideo.probe;

import android.os.SystemClock;
import android.webkit.WebView;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Optional fullscreen for a user-started video, including embedded players.
 * The frame bridge accepts a few bounded commands only; it cannot open URLs,
 * read native data, or execute code. No page or media addresses leave the page.
 */
final class VideoFullscreen implements AutoCloseable {
    static final String PREFERENCE = "autoFullscreenVideo";
    private static final long USER_START_WINDOW_MS = 8000;
    private final WebView web;
    private final Runnable onExpand;
    private final String bridgeName = "__autoVideoFullscreen_" + UUID.randomUUID().toString().replace("-", "");
    private final List<JavaScriptReplyProxy> frames = new ArrayList<>();
    private ScriptHandler script;
    private boolean listenerAdded;
    private boolean enabled;
    private boolean closed;
    private long lastGesture = -USER_START_WINDOW_MS;
    private long lastExpansion = -1000;

    static VideoFullscreen install(WebView web, Runnable onExpand) {
        VideoFullscreen controller = new VideoFullscreen(web, onExpand);
        controller.attach();
        return controller;
    }

    private VideoFullscreen(WebView web, Runnable onExpand) {
        this.web = web;
        this.onExpand = onExpand;
    }

    private void attach() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return;
        try {
            WebViewCompat.addWebMessageListener(web, bridgeName, Collections.singleton("*"),
                    (view, message, origin, mainFrame, reply) -> {
                        if (closed || message.getType() != WebMessageCompat.TYPE_STRING) return;
                        String value = message.getData();
                        if ("ready".equals(value)) {
                            if (!frames.contains(reply)) {
                                if (frames.size() == 64) frames.remove(0);
                                frames.add(reply);
                            }
                            send(reply, enabled ? "state:1" : "state:0");
                        } else if (enabled && "gesture".equals(value)) {
                            lastGesture = SystemClock.uptimeMillis();
                        } else if (enabled && isExpansionRequest(value)) {
                            long now = SystemClock.uptimeMillis();
                            if (now - lastGesture > USER_START_WINDOW_MS || now - lastExpansion < 300) return;
                            lastExpansion = now;
                            send(reply, "grant:" + value.substring(7));
                            onExpand.run();
                        }
                    });
            listenerAdded = true;
            script = WebViewCompat.addDocumentStartJavaScript(web, source(bridgeName), Collections.singleton("*"));
        } catch (RuntimeException | LinkageError unsupported) {
            if (listenerAdded) {
                WebViewCompat.removeWebMessageListener(web, bridgeName);
                listenerAdded = false;
            }
        }
    }

    /** Call with preference && active page. Disabling never changes the page's own fullscreen. */
    void setEnabled(boolean value) {
        if (closed || enabled == value) return;
        enabled = value;
        if (!value) lastGesture = -USER_START_WINDOW_MS;
        broadcast(value ? "state:1" : "state:0");
    }

    /** Call for a main-frame page load, before its new document sends ready. */
    void onPageStarted() {
        frames.clear();
        lastGesture = -USER_START_WINDOW_MS;
        lastExpansion = -1000;
    }

    /** Explicit Back / exit must not be undone by buffering or a repeated playing event. */
    void suppressCurrentVideo() {
        if (!closed) broadcast("suppress");
    }

    @Override public void close() {
        if (closed) return;
        broadcast("close");
        closed = true;
        enabled = false;
        frames.clear();
        if (script != null) { script.remove(); script = null; }
        if (listenerAdded) {
            WebViewCompat.removeWebMessageListener(web, bridgeName);
            listenerAdded = false;
        }
    }

    private void broadcast(String message) {
        for (JavaScriptReplyProxy frame : frames) send(frame, message);
    }

    private static void send(JavaScriptReplyProxy frame, String message) {
        try { frame.postMessage(message); }
        catch (RuntimeException ignored) { /* A frame may have navigated since its last event. */ }
    }

    private static boolean isExpansionRequest(String value) {
        if (value == null || !value.startsWith("expand:") || value.length() < 8 || value.length() > 12) return false;
        for (int i = 7; i < value.length(); i++)
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        return true;
    }

    static String source(String bridgeName) {
        return "(function(name){" + """
              'use strict';
              var bridge=window[name];if(!bridge)return;
              var enabled=false,closed=false,sequence=0,pending=null,fullVideo=null;
              var videos=new WeakMap();
              function send(value){try{bridge.postMessage(value);}catch(ignore){}}
              function record(v){
                var src=v.currentSrc||v.src||'',s=videos.get(v);
                if(!s||s.src!==src){s={src:src,dismissed:false,announced:false};videos.set(v,s);}
                return s;
              }
              function meaningful(v){
                if(!v||v.tagName!=='VIDEO'||!v.isConnected||v.paused||v.ended||v.readyState<1
                    ||v.muted||v.volume===0||v.loop||document.visibilityState==='hidden')return false;
                if(isFinite(v.duration)&&v.duration>0&&v.duration<10)return false;
                if(v.closest('.ad-showing,.video-ads,.advertisement,[data-ad],[data-ad-status="filled"]'))return false;
                var r=v.getBoundingClientRect(),w=innerWidth,h=innerHeight;
                if(w<1||h<1||r.width<160||r.height<90||r.bottom<=0||r.right<=0||r.left>=w||r.top>=h)return false;
                var visible=Math.max(0,Math.min(w,r.right)-Math.max(0,r.left))
                    *Math.max(0,Math.min(h,r.bottom)-Math.max(0,r.top));
                if(visible<r.width*r.height*.5||(r.width<w*.45&&visible<w*h*.2))return false;
                var style=getComputedStyle(v);
                return style.display!=='none'&&style.visibility!=='hidden'&&Number(style.opacity)!==0;
              }
              function gesture(e){
                if(!enabled||!e.isTrusted)return;
                if(e.type==='keydown'&&e.key!=='Enter'&&e.key!==' '&&e.key!=='MediaPlayPause')return;
                send('gesture');
              }
              function playing(e){
                var v=e.target;if(!enabled||!meaningful(v))return;
                var s=record(v);if(s.dismissed||s.announced)return;
                var id=sequence=sequence%99999+1;pending={id:id,v:v,s:s};send('expand:'+id);
              }
              function fullscreenChanged(){
                var element=document.fullscreenElement||document.webkitFullscreenElement;
                if(element){
                  var v=element.tagName==='VIDEO'?element:element.querySelector('video');
                  if(v){fullVideo=v;record(v).announced=true;}
                }else if(fullVideo){record(fullVideo).dismissed=true;fullVideo=null;}
              }
              function suppress(){
                pending=null;
                document.querySelectorAll('video').forEach(function(v){
                  var s=videos.get(v);if(s&&(s.announced||!v.paused))s.dismissed=true;
                });
              }
              function close(){
                enabled=false;closed=true;pending=null;
                document.removeEventListener('pointerdown',gesture,true);
                document.removeEventListener('keydown',gesture,true);
                document.removeEventListener('playing',playing,true);
                document.removeEventListener('fullscreenchange',fullscreenChanged,true);
                document.removeEventListener('webkitfullscreenchange',fullscreenChanged,true);
                bridge.onmessage=null;
              }
              bridge.onmessage=function(e){
                if(closed)return;var data=e.data;
                if(data==='state:0'){enabled=false;pending=null;}
                else if(data==='state:1')enabled=true;
                else if(data==='suppress')suppress();
                else if(data==='close')close();
                else if(typeof data==='string'&&data.indexOf('grant:')===0&&pending&&data==='grant:'+pending.id){
                  var p=pending;pending=null;
                  if(!enabled||!meaningful(p.v)||record(p.v)!==p.s||p.s.dismissed)return;
                  p.s.announced=true;
                  if(document.fullscreenElement||document.webkitFullscreenElement)return;
                  if(navigator.userActivation&&!navigator.userActivation.isActive)return;
                  try{
                    var request=p.v.requestFullscreen||p.v.webkitRequestFullscreen;
                    if(request){var result=request.call(p.v);if(result&&result.catch)result.catch(function(){});}
                  }catch(ignore){}
                }
              };
              document.addEventListener('pointerdown',gesture,true);
              document.addEventListener('keydown',gesture,true);
              document.addEventListener('playing',playing,true);
              document.addEventListener('fullscreenchange',fullscreenChanged,true);
              document.addEventListener('webkitfullscreenchange',fullscreenChanged,true);
              send('ready');
            """ + "})(" + JSONObject.quote(bridgeName) + ");";
    }
}
