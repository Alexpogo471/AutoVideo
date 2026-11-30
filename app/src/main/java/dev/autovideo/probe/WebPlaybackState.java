package dev.autovideo.probe;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** Short-lived playback state only. Never persists media URLs or reads forms, cookies or page text. */
final class WebPlaybackState {
    private static final Pattern PRIVATE_ROUTE = Pattern.compile(
            ".*(?:signin|sign-in|login|log-in|logout|oauth|authorize|authorization|authenticate|activation|activate|callback|password|consent).*");
    private static final Pattern PRIVATE_QUERY = Pattern.compile(
            ".*(?:[?&#]|^)(?:access_token|refresh_token|id_token|token|password|passwd|code|state|ticket|session|sessionid|sid|auth|signature|sig|api_key)=[^&]*.*");
    final String url;
    final JSONObject data;

    private WebPlaybackState(JSONObject data) {
        this.data = data;
        this.url = data.optString("url", "");
    }

    static WebPlaybackState fromJavascript(String result) {
        try {
            Object decoded = new JSONTokener(result).nextValue();
            JSONObject object = decoded instanceof JSONObject ? (JSONObject) decoded
                    : decoded instanceof String ? new JSONObject((String) decoded) : null;
            return fromJson(object);
        } catch (Exception invalid) { return null; }
    }

    static WebPlaybackState fromJson(JSONObject object) {
        if (object == null || !canRestore(object.optString("url", ""))) return null;
        try {
            JSONObject clean = new JSONObject();
            clean.put("url", object.getString("url"));
            clean.put("x", Math.max(0, Math.min(1_000_000, object.optInt("x", 0))));
            clean.put("y", Math.max(0, Math.min(1_000_000, object.optInt("y", 0))));
            JSONArray media = new JSONArray();
            JSONArray original = object.optJSONArray("media");
            if (original != null) for (int i = 0; i < original.length() && media.length() < 8; i++) {
                JSONObject source = original.optJSONObject(i);
                if (source == null) continue;
                JSONArray frame = source.optJSONArray("frame");
                if (frame == null || frame.length() > 2) continue;
                JSONArray path = new JSONArray();
                boolean valid = true;
                for (int j = 0; j < frame.length(); j++) {
                    int index = frame.optInt(j, -1);
                    if (index < 0 || index > 7) { valid = false; break; }
                    path.put(index);
                }
                int index = source.optInt("index", -1);
                if (!valid || index < 0 || index > 15) continue;
                JSONObject item = new JSONObject();
                item.put("frame", path);
                item.put("index", index);
                item.put("time", finite(source.optDouble("time", 0)));
                item.put("duration", finite(source.optDouble("duration", 0)));
                item.put("playing", source.optBoolean("playing", false));
                media.put(item);
            }
            clean.put("media", media);
            clean.put("holdSafe", object.optBoolean("holdSafe", false));
            clean.put("opaqueFrames", object.optBoolean("opaqueFrames", false));
            return new WebPlaybackState(clean);
        } catch (Exception invalid) { return null; }
    }

    static WebPlaybackState fallback(String url, WebPlaybackState checkpoint) {
        try {
            JSONObject value = checkpoint != null && checkpoint.url.equals(url)
                    ? new JSONObject(checkpoint.data.toString()) : new JSONObject().put("url", url);
            JSONArray media = value.optJSONArray("media");
            // A checkpoint can predate the user's Pause. Only fresh interruption
            // capture may authorize automatic playback after a reload.
            if (media != null) for (int i = 0; i < media.length(); i++)
                media.getJSONObject(i).put("playing", false);
            value.put("holdSafe", false);
            return fromJson(value);
        } catch (Exception invalid) { return null; }
    }

    static boolean canRestore(String value) {
        if (value == null || value.length() > 8192) return false;
        try {
            URI uri = new URI(value);
            String host = uri.getHost();
            if (host == null || host.isEmpty() || uri.getUserInfo() != null) return false;
            host = host.toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            if (host.startsWith("accounts.") || host.startsWith("account.") || host.startsWith("auth.")
                    || host.startsWith("login.")) return false;
            String route = ((uri.getPath() == null ? "" : uri.getPath()) + "#"
                    + (uri.getFragment() == null ? "" : uri.getFragment()) + "?"
                    + (uri.getQuery() == null ? "" : uri.getQuery())).toLowerCase(Locale.ROOT);
            return !PRIVATE_ROUTE.matcher(route).matches() && !PRIVATE_QUERY.matcher(route).matches();
        } catch (Exception invalid) { return false; }
    }

    private static double finite(double value) {
        return Double.isFinite(value) && value >= 0 ? Math.min(value, 604800) : 0;
    }

    boolean canRetainDocument(boolean freshCapture) {
        return freshCapture && data.optBoolean("holdSafe", false)
                && !data.optBoolean("opaqueFrames", false)
                && data.optJSONArray("media") != null && data.optJSONArray("media").length() > 0;
    }

    static final String CHECKPOINT_SCRIPT = captureScript(false, null, false);
    static final String PAUSE_SCRIPT = captureScript(true, null, false);

    static String captureScript(boolean pause, String expectedUrl, boolean allowDocumentHold) {
        // Keeping a paused document avoids reloading a site's player, adverts and
        // transient playback URL. Every reachable frame must be controllable;
        // otherwise BrowserPanel unloads the page and uses the bounded fallback.
        boolean capture = !pause || allowDocumentHold;
        return "(function(){"
                + (expectedUrl == null ? "" : "if(new URL(" + JSONObject.quote(expectedUrl) + ").href!==location.href)return null;")
                + "var s={url:location.href,x:Math.round(scrollX),y:Math.round(scrollY),media:[],opaqueFrames:false},"
                + "safe=true,count=0;"
                + (allowDocumentHold ? "var docs=[],frames=[];" : "")
                + "function scan(d,path){if(!d||path.length>2||++count>8){safe=false;return;}"
                + "var nodes=d.querySelectorAll('video,audio');"
                + (allowDocumentHold ? "docs.push({doc:d,path:path,nodes:Array.from(nodes)});"
                    + "if(nodes.length>16||d.querySelector('object,embed'))safe=false;" : "")
                + "nodes.forEach(function(v,i){"
                + (capture ? "if(v.readyState>0){if(i<16&&s.media.length<8)"
                    + "s.media.push({frame:path,index:i,time:isFinite(v.currentTime)?v.currentTime:0,"
                    + "duration:isFinite(v.duration)?v.duration:0,playing:!v.paused&&!v.ended});else safe=false;}" : "")
                + (pause ? "try{v.pause();}catch(ignore){safe=false;}" : "")
                + "});var children=d.querySelectorAll('iframe,frame');if(children.length>8)safe=false;"
                + "for(var i=0;i<8&&i<children.length;i++){try{var f=children[i],child=f.contentDocument;"
                + "if(!child){s.opaqueFrames=true;safe=false;continue;}"
                + (allowDocumentHold ? "frames.push({node:f,doc:child,src:f.getAttribute('src'),srcdoc:f.getAttribute('srcdoc')});" : "")
                + "scan(child,path.concat(i));}catch(ignore){s.opaqueFrames=true;safe=false;}}}scan(document,[]);"
                + (pause && allowDocumentHold ? holdDocumentScript() : "")
                + (capture ? "return JSON.stringify(s);" : "") + "})()";
    }

    private static String holdDocumentScript() {
        return "s.holdSafe=safe&&s.media.length>0&&docs.every(function(r){return r.nodes.every(function(v){return v.paused||v.ended;});});"
                + "if(s.holdSafe){"
                + releaseHoldScript() + ";"
                + "var h=window.__autoVideoCameraHold={held:true,unsafe:false,url:location.href,documents:docs,frames:frames};"
                + "h.validate=function(){if(!h.held)return false;if(h.url!==location.href)h.unsafe=true;"
                + "h.frames.forEach(function(f){try{if(!f.node.isConnected||f.node.contentDocument!==f.doc"
                + "||f.node.getAttribute('src')!==f.src||f.node.getAttribute('srcdoc')!==f.srcdoc){h.unsafe=true;f.node.remove();}}"
                + "catch(ignore){h.unsafe=true;f.node.remove();}});"
                + "h.documents.forEach(function(r){r.doc.querySelectorAll('iframe,frame,object,embed').forEach(function(f){"
                + "if(!h.frames.some(function(known){return known.node===f;})){h.unsafe=true;f.remove();}});"
                + "r.doc.querySelectorAll('video,audio').forEach(function(v){if(!v.paused&&!v.ended){try{v.pause();}catch(ignore){h.unsafe=true;}}});});"
                + "return !h.unsafe;};"
                // Source identity is held only in this renderer, never returned
                // in the captured JSON. Sites may reuse a video node for a new clip.
                + "docs.forEach(function(r){r.sources=r.nodes.map(function(v){return {current:v.currentSrc,src:v.getAttribute('src'),object:v.srcObject};});"
                + "r.prototype=r.doc.defaultView.HTMLMediaElement.prototype;r.originalPlay=r.prototype.play;"
                + "r.play=function(){if(h.held)return Promise.reject(new DOMException('Page paused','AbortError'));return r.originalPlay.apply(this,arguments);};"
                + "r.listener=function(e){if(h.held&&e.target.pause)e.target.pause();};"
                + "r.observer=new MutationObserver(h.validate);r.prototype.play=r.play;"
                + "r.doc.addEventListener('play',r.listener,true);r.doc.addEventListener('load',h.validate,true);"
                + "r.observer.observe(r.doc.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src','srcdoc']});});} ";
    }

    private static final String UNHOOK_MEDIA = "(function(){var h=window.__autoVideoCameraHold;if(!h||!h.held)return;h.held=false;"
                + "h.documents.forEach(function(r){r.observer.disconnect();r.doc.removeEventListener('play',r.listener,true);"
                + "r.doc.removeEventListener('load',h.validate,true);if(r.prototype.play===r.play)r.prototype.play=r.originalPlay;});})()";

    static String releaseHoldScript() {
        return UNHOOK_MEDIA + ";delete window.__autoVideoCameraHold";
    }

    static String holdStillSafeScript() {
        return "(function(){var h=window.__autoVideoCameraHold;return !!(h&&h.held&&!h.unsafe"
                + "&&h.validate());})()";
    }

    String restoreScript(long token, boolean sameDocument) {
        // JS state records completed work across bounded Java retries. A rejected
        // play() is final and shown as a manual-resume message instead of looping.
        // Retain node/source identities across retries, then release them in finishWebRestore.
        return UNHOOK_MEDIA + ";(function(s,token,same){if(new URL(s.url).href!==location.href)return 'route';"
                + "var hold=window.__autoVideoCameraHold;if(hold&&hold.unsafe)return 'unsafe';"
                + "var r=window.__autoVideoRestore;if(!r||r.token!==token)r=window.__autoVideoRestore={token:token,items:{},scroll:false};"
                + "if(!r.scroll){window.scrollTo(s.x||0,s.y||0);r.scroll=true;}var waiting=0,blocked=0,matched=0;"
                + "s.media.forEach(function(m,i){var state=r.items[i];if(state==='ok'){matched++;return;}"
                + "if(state==='blocked'){blocked++;return;}if(state==='pending'){waiting++;return;}"
                + "var d=document;try{m.frame.forEach(function(n){d=d.querySelectorAll('iframe,frame')[n].contentDocument;});}catch(ignore){d=null;}"
                + "if(!d){waiting++;return;}var v=d.querySelectorAll('video,audio')[m.index];"
                + "if(!v||v.readyState===0){waiting++;return;}"
                + "var held=window.__autoVideoCameraHold;"
                + "if(same&&held&&held.documents){var original=held.documents.find(function(f){return f.path.join('.')===m.frame.join('.');});"
                + "if(!original||original.doc!==d||original.nodes[m.index]!==v){r.items[i]='blocked';blocked++;return;}"
                + "var source=original.sources[m.index];if(!source||source.current!==v.currentSrc||source.src!==v.getAttribute('src')"
                + "||source.object!==v.srcObject){r.items[i]='blocked';blocked++;return;}}"
                + "if((!same&&!(m.duration>0))||(m.duration>0&&(!isFinite(v.duration)||Math.abs(v.duration-m.duration)>Math.max(2,m.duration*.01)))){waiting++;return;}"
                + "try{if(m.time>0&&isFinite(v.duration)&&v.duration>m.time)v.currentTime=m.time;}catch(ignore){waiting++;return;}"
                + "if(!m.playing){v.pause();r.items[i]='ok';matched++;return;}"
                + "try{var p=v.play();if(p&&p.then){r.items[i]='pending';p.then(function(){r.items[i]='ok';},function(){r.items[i]='blocked';});waiting++;}"
                + "else if(!v.paused){r.items[i]='ok';matched++;}else{r.items[i]='blocked';blocked++;}}catch(ignore){r.items[i]='blocked';blocked++;}});"
                + "return blocked||(!s.media.length&&s.opaqueFrames)?'blocked':waiting?'waiting':'done';})(" + data + "," + token + "," + sameDocument + ")";
    }
}
