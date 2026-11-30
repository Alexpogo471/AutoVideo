package dev.autovideo.probe;

import org.json.JSONObject;

/** Uses Chromium's viewport scaling so hit testing stays aligned with the page. */
final class SiteViewport {
    static final String FIT_PREFERENCE = "fitSitesToWidth";

    static String script(String url, boolean desktop, boolean fit, int widthPixels) {
        return SCRIPT + "(" + JSONObject.quote(url) + "," + desktop + "," + fit + "," + widthPixels + ")";
    }

    private static final String SCRIPT = """
            (function(expected,desktop,fit,pixels){
              if(location.href!==expected||!document.head||pixels<=0)return;
              var h=window.__autoVideoDesktopViewport;
              if(!desktop&&!fit){if(h)h.dispose();return;}
              if(!h){
                h=window.__autoVideoDesktopViewport={items:[],boxes:[],timer:0,width:0,passes:0};
                h.dispose=function(){
                  clearTimeout(h.timer);h.observer.disconnect();
                  if(h.resize)h.resize.disconnect();
                  document.removeEventListener('load',h.schedule,true);
                  document.removeEventListener('fullscreenchange',h.schedule);
                  h.items.forEach(function(i){
                    if(i.created)i.node.remove();
                    else if(i.original===null)i.node.removeAttribute('content');
                    else i.node.setAttribute('content',i.original);
                  });
                  delete window.__autoVideoDesktopViewport;
                };
                h.schedule=function(){
                  if(!h.timer)h.timer=setTimeout(function(){h.timer=0;h.apply();},120);
                };
                h.apply=function(){
                  if(document.fullscreenElement)return;
                  var available=h.pixels/(window.devicePixelRatio||1);
                  var base=h.desktop?Math.max(1024,available):available;
                  if(!h.fit)h.width=1024;
                  else {
                    h.width=Math.max(h.width,base);
                    var extent=Math.max(document.documentElement.scrollWidth,document.body?document.body.scrollWidth:0);
                    // Bound correction passes: layouts based on >100vw must not
                    // cause an endless viewport/resize feedback loop.
                    if(extent>h.width+2&&h.passes<4){h.width=Math.min(8192,extent);h.passes++;}
                  }
                  var content=h.fit?'width='+Math.ceil(h.width)+', initial-scale='+
                    Math.max(.1,Math.min(1,available/h.width)).toFixed(5)+', minimum-scale=0.1, maximum-scale=5, user-scalable=yes':
                    'width=1024, user-scalable=yes';
                  var nodes=Array.from(document.head.querySelectorAll('meta[name=viewport i]'));
                  if(!nodes.length){
                    var n=document.createElement('meta');n.name='viewport';
                    h.items.push({node:n,created:true});document.head.appendChild(n);nodes=[n];
                  }
                  nodes.forEach(function(n){
                    if(!h.items.some(function(i){return i.node===n;}))
                      h.items.push({node:n,created:false,original:n.getAttribute('content')});
                    if(n.getAttribute('content')!==content)n.setAttribute('content',content);
                  });
                  if(h.resize){
                    var boxes=h.fit?[document.documentElement]:[];
                    if(h.fit&&document.body)boxes=boxes.concat([document.body],Array.from(document.body.children).slice(0,32));
                    h.boxes.forEach(function(n){if(boxes.indexOf(n)<0)h.resize.unobserve(n);});
                    boxes.forEach(function(n){if(h.boxes.indexOf(n)<0)h.resize.observe(n);});
                    h.boxes=boxes;
                  }
                };
                h.observer=new MutationObserver(h.schedule);
                h.observer.observe(document.head,{childList:true,subtree:true,attributes:true,attributeFilter:['name','content']});
                if(window.ResizeObserver){
                  h.resize=new ResizeObserver(h.schedule);
                }
                document.addEventListener('load',h.schedule,true);
                document.addEventListener('fullscreenchange',h.schedule);
              }
              if(h.fit!==fit||h.desktop!==desktop||h.pixels!==pixels){h.width=0;h.passes=0;}
              h.desktop=desktop;h.fit=fit;h.pixels=pixels;h.apply();h.schedule();
            })
            """;
}
