package dev.mirutime.app.features.network.cf

import android.os.Handler
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.mirutime.core.network.security.isTransportAllowed
import java.net.URI
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

// Site-side Turnstile state read from the page by [CfTurnstileWeb.SCRIPT].
// Coordinates are CSS pixels of the top document's viewport.
data class CfTurnstileState(
    val widget: Boolean = false,
    val clickX: Float = 0f,
    val clickY: Float = 0f,
    val dpr: Float = 0f,
    val zoom: Float = 1f,
    val token: Boolean = false,
    val seen: Boolean = false,
    val challengeLink: String? = null,
)

data class CfTapPoint(val x: Float, val y: Float)

data class CfTouchEvent(val action: Int, val x: Float, val y: Float, val source: Int)

// Native tap sequence sink. Abstract so unit tests never construct a WebView.
fun interface CfClickDispatcher {
    fun dispatch(events: List<CfTouchEvent>)
}

// Parses/validates the page state, converts CSS px to WebView px and dispatches
// a real touch sequence (DOWN -> short MOVE -> UP) with tiny jitter.
class CfTurnstile(
    private val dispatcher: CfClickDispatcher,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val jitter: () -> Float = { Random.nextFloat() * JITTER_MAX },
) {
    fun parseState(raw: String?): CfTurnstileState? = parseState(raw, clock())

    fun tap(state: CfTurnstileState, viewWidth: Int, viewHeight: Int, webScale: Float): Boolean {
        val point = toViewPoint(state, viewWidth, viewHeight, webScale) ?: return false
        val jx = jitter().coerceIn(0f, JITTER_MAX)
        val jy = jitter().coerceIn(0f, JITTER_MAX)
        dispatcher.dispatch(touchEvents(point, jx, jy))
        return true
    }

    companion object {
        const val STALE_MS = 5_000L
        private const val JITTER_MAX = 1.5f
        private const val MAX_ZOOM = 4f
        private val JSON = Json

        // evaluateJavascript hands back a JSON literal. Invalid JSON, wrong
        // field types or a stale snapshot are rejected (null), never partially
        // trusted.
        fun parseState(raw: String?, nowMs: Long): CfTurnstileState? {
            if (raw.isNullOrBlank() || raw == "null") return null
            val obj = runCatching { JSON.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            fun bool(name: String): Boolean? =
                (obj[name] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            fun number(name: String): Float? {
                val value = (obj[name] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
                if (!value.isFinite()) return null
                return value.toFloat()
            }
            val widget = bool("widget") ?: return null
            val token = bool("token") ?: return null
            val x = number("x") ?: return null
            val y = number("y") ?: return null
            // WebView serializes large epoch numbers as `1.798706636891e+12`;
            // parse as a double (ms precision fits) instead of a strict Long.
            val tsValue = (obj["ts"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
            if (!tsValue.isFinite()) return null
            if (abs(nowMs - tsValue.toLong()) > STALE_MS) return null
            val dpr = number("dpr")?.takeIf { it > 0f } ?: 0f
            val zoom = number("zoom")?.takeIf { it > 0f } ?: 1f
            val seen = bool("seen") ?: false
            val link = (obj["link"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            return CfTurnstileState(
                widget = widget,
                clickX = x,
                clickY = y,
                dpr = dpr,
                zoom = zoom,
                token = token,
                seen = seen,
                challengeLink = link,
            )
        }

        // CSS px -> WebView px. web.scale already carries devicePixelRatio;
        // dpr is the fallback when scale is unavailable, visualViewport.scale
        // (zoom) multiplies it. Result is clamped to the view bounds.
        fun toViewPoint(
            state: CfTurnstileState,
            viewWidth: Int,
            viewHeight: Int,
            webScale: Float,
        ): CfTapPoint? {
            if (!state.widget) return null
            if (viewWidth <= 0 || viewHeight <= 0) return null
            if (!state.clickX.isFinite() || !state.clickY.isFinite()) return null
            val base = if (webScale.isFinite() && webScale > 0f) webScale else state.dpr
            if (!base.isFinite() || base <= 0f) return null
            val zoom = if (state.zoom.isFinite() && state.zoom > 0f) state.zoom.coerceIn(1f, MAX_ZOOM) else 1f
            val factor = base * zoom
            val maxX = (viewWidth - 1).coerceAtLeast(0).toFloat()
            val maxY = (viewHeight - 1).coerceAtLeast(0).toFloat()
            val x = state.clickX * factor
            val y = state.clickY * factor
            // Reject a point outside the WebView instead of clamping it to an
            // edge: a stale/offscreen widget coordinate must never turn into a
            // tap on an unrelated control.
            if (!x.isFinite() || !y.isFinite()) return null
            if (x < 0f || y < 0f || x > maxX || y > maxY) return null
            return CfTapPoint(x, y)
        }

        fun touchEvents(point: CfTapPoint, jitterX: Float, jitterY: Float): List<CfTouchEvent> {
            val source = InputDevice.SOURCE_TOUCHSCREEN
            val x = point.x + jitterX
            val y = point.y + jitterY
            return listOf(
                CfTouchEvent(MotionEvent.ACTION_DOWN, point.x, point.y, source),
                CfTouchEvent(MotionEvent.ACTION_MOVE, x, y, source),
                CfTouchEvent(MotionEvent.ACTION_UP, x, y, source),
            )
        }

        // Challenge-link auto-navigation is a siteTurnstile-only fallback: on a
        // real Cloudflare/DDoS-Guard/Anubis page a link containing
        // "challenge"/"verify" could take the hidden WebView off the
        // interstitial and break the existing bypass. At most one hop.
        fun followableChallengeLink(
            siteTurnstile: Boolean,
            alreadyFollowed: Boolean,
            link: String?,
            currentUrl: String?,
        ): String? {
            if (!siteTurnstile || alreadyFollowed) return null
            return safeChallengeLink(link, currentUrl)
        }

        // A challenge-page link is followed only when it stays on the same host
        // as the page that offered it and passes the transport URL policy.
        fun safeChallengeLink(link: String?, currentUrl: String?): String? {
            if (link.isNullOrBlank() || currentUrl.isNullOrBlank()) return null
            val resolved = runCatching { URI(currentUrl).resolve(link.trim()) }.getOrNull() ?: return null
            if (!isTransportAllowed(resolved.toString())) return null
            val fromHost = runCatching { URI(currentUrl).host }.getOrNull()?.lowercase() ?: return null
            val toHost = runCatching { resolved.host }.getOrNull()?.lowercase() ?: return null
            if (fromHost != toHost) return null
            return resolved.toString()
        }
    }
}

// Native WebView touch sink: real MotionEvents on Main with a short press
// duration, matching a finger tap (Chromium synthesizes trusted pointer/mouse
// events from them).
internal class WebViewCfClickDispatcher(
    private val web: WebView,
    private val handler: Handler,
) : CfClickDispatcher {
    override fun dispatch(events: List<CfTouchEvent>) {
        if (events.isEmpty()) return
        val downTime = SystemClock.uptimeMillis()
        var delayMs = 0L
        for (event in events) {
            handler.postDelayed({
                val eventTime = SystemClock.uptimeMillis()
                val motion = MotionEvent.obtain(downTime, eventTime, event.action, event.x, event.y, 0).apply {
                    source = event.source
                }
                try {
                    web.dispatchTouchEvent(motion)
                } finally {
                    motion.recycle()
                }
            }, delayMs)
            delayMs += if (event.action == MotionEvent.ACTION_DOWN) 40L else 45L
        }
    }
}

// Shared script/state plumbing for the hidden and visible CF WebViews.
internal object CfTurnstileWeb {
    const val READ_STATE_JS =
        "(function(){try{return window.__miruCfState||null;}catch(e){return null;}})()"

    fun supportsDocumentStart(): Boolean = runCatching {
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    }.getOrDefault(false)

    fun installDocumentStart(web: WebView): Boolean {
        if (!supportsDocumentStart()) return false
        return runCatching {
            WebViewCompat.addDocumentStartJavaScript(web, SCRIPT, setOf("*"))
            true
        }.getOrDefault(false)
    }

    // Fallback for WebViews without DOCUMENT_START_SCRIPT: inject on
    // onPageStarted/onPageFinished (the script guards against double install).
    // The flag enables the iframe-rect fallback only in this degraded mode:
    // with document-start the CF-frame report carries the exact checkbox
    // point, and a premature iframe-rect click can hit too early.
    fun injectFallback(web: WebView) {
        runCatching {
            web.evaluateJavascript("window.__miruCfAllowFallback=true;\n$SCRIPT", null)
        }
    }

    // Constant script, no interpolation of plugin/page data. Runs in every
    // frame: captures closed shadow roots (without changing their mode),
    // finds the Turnstile checkbox inside challenges.cloudflare.com frames,
    // relays coordinates/token up to the top document and exposes a fresh,
    // validated state snapshot there. Never clicks from JS.
    val SCRIPT = """
(function() {
  'use strict';
  if (window.__miruCfInstalled) return;
  try {
    Object.defineProperty(window, '__miruCfInstalled', {
      value: true, configurable: false, enumerable: false, writable: false
    });
  } catch (e) {
    try { window.__miruCfInstalled = true; } catch (e2) {}
  }
  var HOST = (location.hostname || '').toLowerCase();
  function hostEnds(name, suffix) {
    if (!name) return false;
    if (name === suffix) return true;
    if (name.length <= suffix.length) return false;
    var tail = name.slice(name.length - suffix.length);
    return tail === suffix && name.charAt(name.length - suffix.length - 1) === '.';
  }
  var IS_CF = hostEnds(HOST, 'challenges.cloudflare.com') || hostEnds(HOST, 'challenges.cloudflare-cn.com');
  var IS_TOP = (window === window.top);
  var topSeen = false;
  var roots = [];
  function isCfOrigin(origin) {
    if (!origin) return false;
    try {
      var u = new URL(origin);
      if (u.protocol !== 'https:') return false;
      var h = u.hostname.toLowerCase();
      return hostEnds(h, 'challenges.cloudflare.com') || hostEnds(h, 'challenges.cloudflare-cn.com');
    } catch (e) {
      return false;
    }
  }
  function selfIsCfOrigin() {
    if (IS_CF) return true;
    try { return isCfOrigin('' + (window.origin || '')); } catch (e) { return false; }
  }

  // Capture the returned ShadowRoot reference for closed roots too. The mode
  // stays closed (element.shadowRoot still returns null for the page/CF).
  try {
    var origAttach = Element.prototype.attachShadow;
    if (origAttach && !origAttach.__miruAttach) {
      var patchedAttach = function(init) {
        var root = origAttach.call(this, init);
        try { roots.push({ host: this, root: root }); } catch (e) {}
        return root;
      };
      patchedAttach.__miruAttach = true;
      Element.prototype.attachShadow = patchedAttach;
    }
  } catch (e) {}

  function walkNode(node, fn) {
    if (!node) return;
    if (node.nodeType === 1) fn(node);
    var kids = node.children || [];
    for (var i = 0; i < kids.length; i++) walkNode(kids[i], fn);
    if (node.shadowRoot) walkNode(node.shadowRoot, fn);
  }
  function walkElements(fn) {
    walkNode(document.documentElement, fn);
    for (var r = 0; r < roots.length; r++) {
      try {
        if (roots[r] && roots[r].root) walkNode(roots[r].root, fn);
      } catch (e) {}
    }
  }
  function visibleRect(el) {
    try {
      if (!el || !el.getBoundingClientRect) return null;
      var rect = el.getBoundingClientRect();
      if (!rect || !(rect.width >= 8) || !(rect.height >= 8)) return null;
      var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
      var cs = win.getComputedStyle ? win.getComputedStyle(el) : null;
      if (cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0')) return null;
      var doc = win.document;
      var vw = win.innerWidth || (doc && doc.documentElement && doc.documentElement.clientWidth) || 0;
      var vh = win.innerHeight || (doc && doc.documentElement && doc.documentElement.clientHeight) || 0;
      if (vw > 0 && (rect.right <= 0 || rect.left >= vw)) return null;
      if (vh > 0 && (rect.bottom <= 0 || rect.top >= vh)) return null;
      return rect;
    } catch (e) {
      return null;
    }
  }
  function findCheckbox() {
    var best = null;
    walkElements(function(el) {
      if (best) return;
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute && el.getAttribute('type') || '').toLowerCase();
      var role = (el.getAttribute && el.getAttribute('role') || '').toLowerCase();
      if ((tag === 'input' && type === 'checkbox') || role === 'checkbox') {
        var r = visibleRect(el);
        if (r) best = { rect: r };
      }
    });
    if (!best) {
      walkElements(function(el) {
        if (best) return;
        if ((el.tagName || '').toLowerCase() === 'label') {
          var r = visibleRect(el);
          if (r) best = { rect: r };
        }
      });
    }
    return best;
  }
  function readToken() {
    var token = '';
    walkElements(function(el) {
      if (token) return;
      if ((el.tagName || '').toLowerCase() === 'input' && el.name === 'cf-turnstile-response') {
        if (typeof el.value === 'string' && el.value.length > 0) token = el.value;
      }
    });
    if (!token) {
      try {
        if (window.turnstile && typeof window.turnstile.getResponse === 'function') {
          var g = window.turnstile.getResponse();
          if (typeof g === 'string' && g.length > 0) token = g;
        }
      } catch (e) {}
    }
    return token;
  }
  function collectFrames() {
    var out = [];
    walkElements(function(el) {
      if ((el.tagName || '').toLowerCase() === 'iframe' && out.indexOf(el) < 0) out.push(el);
    });
    return out;
  }
  function findFrame(source) {
    if (!source) return null;
    var frames = collectFrames();
    for (var i = 0; i < frames.length; i++) {
      try {
        if (frames[i].contentWindow === source) return frames[i];
      } catch (e) {}
    }
    return null;
  }
  function frameIsCf(frame) {
    try {
      var src = '' + (frame.src || '');
      if (!src) return false;
      var m = src.match(/^https?:\/\/([^\/?#:]+)/i);
      if (!m) return false;
      var h = m[1].toLowerCase();
      return hostEnds(h, 'challenges.cloudflare.com') || hostEnds(h, 'challenges.cloudflare-cn.com');
    } catch (e) {
      return false;
    }
  }

  var reports = [];
  function pruneReports(now) {
    for (var i = reports.length - 1; i >= 0; i--) {
      if (now - reports[i].at > 2500) reports.splice(i, 1);
    }
  }
  function reportFor(source) {
    for (var i = 0; i < reports.length; i++) {
      if (reports[i].source === source) return reports[i];
    }
    return null;
  }
  window.addEventListener('message', function(ev) {
    var d = ev.data;
    if (!d || typeof d !== 'object' || d.__miru !== 1) return;
    if (d.widget !== true && d.token !== true && !d.cf) return;
    // Only the CF challenge origin (or a subdomain) may report widget/token
    // state. about:blank/srcdoc frames inside a CF frame inherit its origin,
    // so ev.origin is still the CF origin; a foreign/site frame is rejected.
    if (!isCfOrigin(ev.origin)) return;
    var frame = findFrame(ev.source);
    if (!frame) return;
    var rect = visibleRect(frame);
    if (!rect) return;
    var hasPoint = typeof d.x === 'number' && isFinite(d.x) &&
                   typeof d.y === 'number' && isFinite(d.y);
    var nx = hasPoint ? rect.left + d.x : 0;
    var ny = hasPoint ? rect.top + d.y : 0;
    if (d.widget === true) {
      if (!hasPoint) return;
      // The checkbox centre must lie inside its own iframe and inside this
      // document's viewport; never relay an offscreen/offscreen-frame point.
      if (d.x < 0 || d.y < 0 || d.x > rect.width || d.y > rect.height) return;
      var vw = window.innerWidth || (document.documentElement && document.documentElement.clientWidth) || 0;
      var vh = window.innerHeight || (document.documentElement && document.documentElement.clientHeight) || 0;
      if (vw > 0 && (nx < 0 || nx > vw)) return;
      if (vh > 0 && (ny < 0 || ny > vh)) return;
    }
    if (IS_TOP) {
      var now = Date.now();
      pruneReports(now);
      var entry = reportFor(ev.source);
      if (!entry) {
        entry = { source: ev.source, at: now, widget: false, token: false, x: 0, y: 0, seen: false };
        reports.push(entry);
      }
      entry.at = now;
      entry.widget = d.widget === true;
      entry.token = d.token === true;
      if (entry.widget) { entry.x = nx; entry.y = ny; }
      entry.seen = entry.seen || d.seen === true || entry.widget || entry.token;
    } else {
      // A non-top relay must itself be a CF-origin frame; otherwise the
      // parent rejects it (and a site frame must never forward CF data).
      if (!selfIsCfOrigin()) return;
      try {
        window.parent.postMessage({
          __miru: 1, relay: true, cf: d.cf === true,
          widget: d.widget === true, token: d.token === true,
          x: nx, y: ny, seen: d.seen === true
        }, '*');
      } catch (e) {}
    }
  }, false);

  function findChallengeLink() {
    if (!IS_TOP) return '';
    var found = '';
    walkElements(function(el) {
      if (found) return;
      if ((el.tagName || '').toLowerCase() !== 'a' || !el.href) return;
      var href = '' + el.href;
      var text = (((el.textContent || '') + ' ' + href)).toLowerCase();
      if (text.indexOf('challenge') < 0 && text.indexOf('verify') < 0) return;
      try {
        var u = new URL(href, location.href);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') return;
        if (u.hostname.toLowerCase() !== HOST) return;
        if (u.pathname.toLowerCase().indexOf('challenge') < 0 && text.indexOf('challenge') < 0) return;
        found = u.href;
      } catch (e) {}
    });
    return found;
  }

  function buildState() {
    var now = Date.now();
    pruneReports(now);
    var token = readToken() !== '';
    var widget = false;
    var wx = 0;
    var wy = 0;
    var live = false;
    var seen = topSeen;
    for (var i = 0; i < reports.length; i++) {
      var r = reports[i];
      live = true;
      if (r.seen) seen = true;
      if (r.token) token = true;
      if (r.widget) {
        widget = true;
        wx = r.x;
        wy = r.y;
      }
    }
    if (!widget && !live && window.__miruCfAllowFallback === true) {
      var frames = collectFrames();
      for (var f = 0; f < frames.length; f++) {
        if (!frameIsCf(frames[f])) continue;
        var rect = visibleRect(frames[f]);
        if (rect) {
          var fx = rect.left + Math.min(30, rect.width / 4);
          var fy = rect.top + rect.height / 2;
          var fvw = window.innerWidth || (document.documentElement && document.documentElement.clientWidth) || 0;
          var fvh = window.innerHeight || (document.documentElement && document.documentElement.clientHeight) || 0;
          if (fvw > 0 && (fx < 0 || fx > fvw)) continue;
          if (fvh > 0 && (fy < 0 || fy > fvh)) continue;
          widget = true;
          wx = fx;
          wy = fy;
          break;
        }
      }
    }
    if (token || widget) seen = true;
    topSeen = seen;
    var vv = window.visualViewport;
    var zoom = (vv && vv.scale) ? vv.scale : 1;
    return {
      widget: widget,
      token: token,
      x: wx,
      y: wy,
      dpr: window.devicePixelRatio || 0,
      zoom: zoom,
      link: findChallengeLink(),
      seen: seen,
      ts: now
    };
  }

  if (IS_TOP) {
    try {
      Object.defineProperty(window, '__miruCfState', {
        get: function() { return buildState(); },
        configurable: false,
        enumerable: false
      });
    } catch (e) {}
  }

  if (IS_CF) {
    var cfSeen = false;
    var cfTick = function() {
      try {
        var checkbox = findCheckbox();
        var tok = readToken() !== '';
        if (checkbox || tok) cfSeen = true;
        var msg = {
          __miru: 1, cf: true, widget: !!checkbox, token: tok,
          seen: cfSeen, x: 0, y: 0
        };
        if (checkbox) {
          var r = checkbox.rect;
          msg.x = r.left + r.width / 2;
          msg.y = r.top + r.height / 2;
        }
        try { window.parent.postMessage(msg, '*'); } catch (e) {}
      } catch (e) {}
    };
    setInterval(cfTick, 350);
    cfTick();
  }
})();
"""
}
