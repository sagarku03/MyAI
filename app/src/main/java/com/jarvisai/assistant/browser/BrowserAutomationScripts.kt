package com.jarvisai.assistant.browser

/**
 * JavaScript payloads injected into WebViews during autonomous AI browser sessions.
 * Note: Android soft keyboard suppression is handled natively by
 * `BackgroundPlayWebView.suppressSoftKeyboard` (`onCreateInputConnection`), so we do NOT
 * mutate `inputmode="none"` across the page's DOM elements (avoiding anti-bot DOM mutation
 * detection). When [pinZoom] is `true`, viewport zoom is pinned using a non-enumerable state slot.
 */
object BrowserAutomationScripts {

    /**
     * Legacy compatibility wrapper routing to [agentInputLock].
     */
    fun inputLock(enabled: Boolean): String = agentInputLock(enabled, pinZoom = enabled)

    /**
     * Browser MCP viewport zoom lock:
     * - Leaves `<meta name="viewport">` untouched during light busy locks ([pinZoom] = false).
     * - Does NOT mutate `inputmode="none"` on `<input>`/`<textarea>` elements (native WebView
     *   `suppressSoftKeyboard` suppresses the IME cleanly without leaving DOM footprints).
     * - Stores internal state on a non-enumerable `Symbol.for` property so `Object.keys(window)`
     *   and anti-bot property scanners never detect automation globals.
     */
    fun agentInputLock(enabled: Boolean, pinZoom: Boolean = false): String {
        return """
            (function (on, pinZoom) {
              try {
                var KEY = typeof Symbol === 'function' ? Symbol.for('__ag_vp_pin') : '__ag_vp_pin';
                var S = window[KEY];
                function restoreMeta() {
                  var meta = document.querySelector('meta[name="viewport"]');
                  if (meta && S) {
                    if (S.created) meta.remove();
                    else if (S.original == null) meta.removeAttribute('content');
                    else meta.setAttribute('content', S.original);
                  }
                }
                if (!on) {
                  if (!S) return true;
                  if (window.visualViewport && S.pin) window.visualViewport.removeEventListener('resize', S.pin);
                  if (S.pinning) restoreMeta();
                  try { delete window[KEY]; } catch (e) { window[KEY] = null; }
                  return true;
                }
                if (!S) {
                  S = { pinning: false, width: Math.max(1, Math.round(window.innerWidth || 390)) };
                  try {
                    Object.defineProperty(window, KEY, { value: S, configurable: true, writable: true, enumerable: false });
                  } catch (e) {
                    window[KEY] = S;
                  }
                  S.pin = function () {
                    if (!S.pinning) return;
                    var meta = document.querySelector('meta[name="viewport"]');
                    if (!meta) {
                      meta = document.createElement('meta');
                      meta.name = 'viewport';
                      (document.head || document.documentElement).appendChild(meta);
                    }
                    var vv = window.visualViewport;
                    var screenWidth = vv ? vv.width * vv.scale : window.innerWidth;
                    var scale = screenWidth / S.width;
                    scale = Math.abs(scale - 1) < 0.01 ? 1 : Math.max(0.05, Math.round(scale * 10000) / 10000);
                    var content = 'width=' + S.width + ', initial-scale=' + scale + ', minimum-scale=' + scale + ', maximum-scale=' + scale + ', user-scalable=no';
                    if (meta.getAttribute('content') !== content) meta.setAttribute('content', content);
                  };
                  S.setPin = function (want) {
                    if (want && !S.pinning) {
                      var meta0 = document.querySelector('meta[name="viewport"]');
                      S.original = meta0 && meta0.getAttribute('content');
                      S.created = !meta0;
                      S.width = Math.max(1, Math.round(window.innerWidth || 390));
                      S.pinning = true;
                    } else if (!want && S.pinning) {
                      S.pinning = false;
                      restoreMeta();
                    }
                    S.pin();
                  };
                  if (window.visualViewport) window.visualViewport.addEventListener('resize', S.pin);
                }
                S.setPin(pinZoom);
                return true;
              } catch (err) {
                return false;
              }
            })($enabled, $pinZoom);
        """.trimIndent()
    }
}
