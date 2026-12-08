package dev.mirutime.core.host

import kotlinx.serialization.json.JsonPrimitive

/**
 * Scripts shared by every WebView host (Android app, JVM plugin tester).
 *
 * Plugins never send JS: only a validated CSS selector is interpolated, as a
 * JSON string literal. Keeping the page-side code in one place prevents the
 * tester and the app from drifting (the probe drives what `webview_capture`
 * reports).
 */
object WebviewScripts {

    const val HTML: String = "document.documentElement.outerHTML"

    const val PROBE_JSON: String = "JSON.stringify(window.__miruProbe||null)"

    const val LOCAL_STORAGE: String = "JSON.stringify(Object.assign({}, localStorage))"

    fun selectorPresent(selector: String): String =
        "(function(){return document.querySelector(${quote(selector)})?'1':'0';})()"

    /**
     * Full pointer sequence: handlers bound to pointerdown/mouseup (not only
     * to `click`) still fire. Synthetic events carry `isTrusted=false`, so a
     * page that gates on real user activation ignores them.
     */
    fun click(selector: String): String =
        "(function(){var e=document.querySelector(${quote(selector)});" +
            "if(!e)return false;" +
            "try{e.scrollIntoView({block:'center'});" +
            "var r=e.getBoundingClientRect();" +
            "var o={bubbles:true,cancelable:true,view:window," +
            "clientX:r.left+r.width/2,clientY:r.top+r.height/2};" +
            // Hover bindings (data-px-hover-bound, pxv-hit) arm the handler
            // before the press; without move/over/enter the click is ignored.
            "try{e.focus();}catch(x){}" +
            "if(window.PointerEvent){['pointerover','pointerenter','pointermove'].forEach(function(t){" +
            "e.dispatchEvent(new PointerEvent(t,o));});" +
            "e.dispatchEvent(new PointerEvent('pointerdown',o));" +
            "e.dispatchEvent(new PointerEvent('pointerup',o));}" +
            "['mouseover','mouseenter','mousemove'].forEach(function(t){" +
            "e.dispatchEvent(new MouseEvent(t,o));});" +
            "e.dispatchEvent(new MouseEvent('mousedown',o));" +
            "e.dispatchEvent(new MouseEvent('mouseup',o));}catch(x){}" +
            "e.click();return true;})()"

    /**
     * Wraps fetch/XHR (and blob URLs) so the player's own requests are visible
     * even when they never hit shouldInterceptRequest (blob/MSE), and disables
     * service workers: a SW handles fetches before the WebView's network
     * callback, which would hide every request of a SW-based player. The
     * hidden page has no reason to keep a worker alive.
     */
    val PROBE: String = """
        (function(){
          if (window.__miruProbe) return;
          var P = window.__miruProbe = {fetch:[],xhr:[],dom:[],perf:[],blob:[],sw:null};
          function push(a, x, max){ try { if (a.length < max) a.push(x); } catch(e){} }
          try {
            var sw = navigator.serviceWorker;
            if (sw) {
              P.sw = { controller: !!sw.controller };
              try { sw.getRegistrations().then(function(rs){ rs.forEach(function(r){ try{ r.unregister(); }catch(e){} }); }); } catch(e){}
              try {
                sw.register = function(){
                  return Promise.reject(new Error('mirutime: service worker disabled for capture'));
                };
              } catch(e){}
            }
          } catch(e){}
          var of = window.fetch;
          if (of) {
            window.fetch = function(input, init){
              var url = (typeof input === 'string') ? input : (input && input.url) || '';
              var p = of.apply(this, arguments);
              try {
                p.then(function(r){
                  try { r.clone().text().then(function(t){ push(P.fetch, {url:url,status:r.status,body:String(t).slice(0,20000)}, 50); }); } catch(e){}
                });
              } catch(e){}
              return p;
            };
          }
          var oo = XMLHttpRequest.prototype.open;
          var os = XMLHttpRequest.prototype.send;
          XMLHttpRequest.prototype.open = function(m, u){ this.__m = m; this.__u = u; return oo.apply(this, arguments); };
          XMLHttpRequest.prototype.send = function(){
            var x = this;
            x.addEventListener('load', function(){
              try { var t = x.responseText; if (typeof t === 'string') push(P.xhr, {url:x.__u,method:x.__m,status:x.status,body:t.slice(0,20000)}, 50); } catch(e){}
            });
            return os.apply(this, arguments);
          };
          var oc = URL.createObjectURL;
          if (oc) { URL.createObjectURL = function(b){ var u = oc.apply(URL, arguments); push(P.blob, {url:u,type:(b && b.type) || ''}, 20); return u; }; }
          function scan(){
            try {
              var out=[];
              document.querySelectorAll('video,source,audio,iframe').forEach(function(e){
                var s = e.src || e.currentSrc || '';
                if (s) out.push({tag:e.tagName.toLowerCase(), src:s, type:e.type || ''});
              });
              P.dom = out;
            } catch(e){}
            try {
              P.perf = performance.getEntriesByType('resource').map(function(e){ return {name:e.name, initiatorType:e.initiatorType}; });
            } catch(e){}
          }
          window.addEventListener('load', scan);
          setTimeout(scan, 1500);
        })();
    """.trimIndent()

    private fun quote(value: String): String = JsonPrimitive(value).toString()
}
