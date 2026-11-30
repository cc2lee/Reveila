package com.reveila.tools.browser

import kotlinx.serialization.Serializable

/**
 * Snapshot of the live, JS-rendered DOM extracted from an embedded WebView / browser engine.
 */
@Serializable
data class LiveBrowserDomSnapshot(
    val url: String = "",
    val title: String = "",
    val statusCode: Int = 200,
    val visibleText: String = "",
    val rawHtml: String = "",
    val elements: List<LiveBrowserDomElement> = emptyList(),
    val cookieHeader: String = "",
    val error: String = ""
)

@Serializable
data class LiveBrowserDomElement(
    val index: Int,
    val tagName: String,
    val type: String = "",
    val name: String = "",
    val elementId: String = "",
    val text: String = "",
    val placeholder: String = "",
    val ariaLabel: String = "",
    val value: String = "",
    val href: String = "",
    val isClickable: Boolean = false,
    val isInputField: Boolean = false,
    val isSecret: Boolean = false,
    val formId: String = ""
)

@Serializable
data class LiveBrowserLoginResult(
    val filledUsername: Boolean = false,
    val filledPassword: Boolean = false,
    val clickedSubmit: Boolean = false,
    val clickedLoginTrigger: Boolean = false,
    val alreadySignedIn: Boolean = false,
    val message: String = "",
    val snapshot: LiveBrowserDomSnapshot = LiveBrowserDomSnapshot()
)

/**
 * Platform live-browser driver (e.g., Android WebView, Desktop WebView/CDP, iOS WKWebView)
 * that executes real JavaScript, observes the rendered interactive DOM, clicks React/SPA
 * buttons, types into controlled inputs, and injects credentials directly without exposing
 * secrets to the LLM.
 */
interface LiveBrowserDriver {
    fun isAvailable(): Boolean = true
    fun navigate(url: String, timeoutMs: Long = 15_000L): LiveBrowserDomSnapshot
    fun snapshot(timeoutMs: Long = 8_000L): LiveBrowserDomSnapshot
    fun click(target: String, timeoutMs: Long = 10_000L): LiveBrowserDomSnapshot
    fun type(target: String, text: String, isSecret: Boolean = false, timeoutMs: Long = 8_000L): LiveBrowserDomSnapshot
    fun fillLoginAndSubmit(
        username: String,
        password: String,
        autoSubmit: Boolean = true,
        timeoutMs: Long = 18_000L
    ): LiveBrowserLoginResult
    fun back(timeoutMs: Long = 10_000L): LiveBrowserDomSnapshot
    fun reload(timeoutMs: Long = 12_000L): LiveBrowserDomSnapshot
}

/**
 * Platform-provided fallback [LiveBrowserDriver] (e.g., headless Chromium via CDP on JVM servers).
 * Returns `null` on platforms that require UI-host registration (Android/iOS) or lack a local binary.
 */
expect fun defaultPlatformLiveBrowserDriver(): LiveBrowserDriver?

/**
 * Converts a [LiveBrowserDomSnapshot] into Reveila's canonical [WebPage] so the LLM,
 * VirtualBrowserTool, and ToolActivityHub all see live JS-rendered elements seamlessly.
 */
fun LiveBrowserDomSnapshot.toWebPage(): WebPage {
    val mappedElements = elements.map { el ->
        val label = el.text.ifBlank { el.ariaLabel }.ifBlank { el.placeholder }
        InteractiveElement(
            index = el.index,
            tagName = el.tagName.lowercase(),
            type = el.type.ifBlank { null },
            name = el.name.ifBlank { null },
            elementId = el.elementId.ifBlank { null },
            text = label,
            placeholder = el.placeholder.ifBlank { null },
            value = if (el.isSecret) null else el.value.ifBlank { null },
            href = el.href.ifBlank { null },
            selector = "[data-reveila-id=\"${el.index}\"]",
            isClickable = el.isClickable,
            isInputField = el.isInputField,
            isSecret = el.isSecret,
            formId = el.formId.ifBlank { null }
        )
    }

    // Group input elements by formId (or synthetic form "live-form-0" if inputs exist)
    val inputEls = mappedElements.filter { it.isInputField }
    val forms = if (inputEls.isEmpty()) {
        emptyList()
    } else {
        inputEls.groupBy { it.formId ?: "live-form-0" }.entries.mapIndexed { idx, (fId, fields) ->
            WebForm(
                index = idx,
                id = fId,
                action = url,
                method = "POST",
                fields = fields.map { f ->
                    FormField(
                        name = f.name ?: f.elementId ?: "field_${f.index}",
                        type = f.type ?: "text",
                        value = f.value.orEmpty(),
                        isSecret = f.isSecret
                    )
                }.toMutableList()
            )
        }
    }

    val parsedForChallenge = HtmlParser.parse(
        url = url,
        statusCode = statusCode,
        rawHtml = rawHtml.ifBlank { "<html><head><title>$title</title></head><body>$visibleText</body></html>" },
        headers = emptyMap()
    )

    return WebPage(
        url = url,
        title = title.ifBlank { parsedForChallenge.title },
        statusCode = statusCode,
        contentText = visibleText.ifBlank { parsedForChallenge.contentText },
        elements = mappedElements,
        forms = forms,
        rawHtml = rawHtml,
        headers = emptyMap(),
        isSecurityChallenge = parsedForChallenge.isSecurityChallenge,
        detectedChallengeType = parsedForChallenge.detectedChallengeType
    )
}

/**
 * Framework-safe JavaScript helpers injected into live WebViews to extract visible interactive
 * elements, click React/SPA controls, type into controlled inputs, and inject login credentials
 * without leaking secrets.
 */
object LiveBrowserJsScripts {

    fun jsStringLiteral(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /**
     * Walks the live rendered DOM, tags visible interactive elements with `data-reveila-id="1..N"`,
     * masks password fields, and returns a compact JSON snapshot.
     */
    const val EXTRACT_DOM_SNAPSHOT_JS: String = """
(function() {
  try {
    function collectRoots(root, out) {
      if (!root) return;
      out.push(root);
      try {
        var all = root.querySelectorAll('*');
        for (var i = 0; i < all.length; i++) {
          var n = all[i];
          if (n.shadowRoot) collectRoots(n.shadowRoot, out);
          if (n.tagName === 'IFRAME') {
            try { if (n.contentDocument) collectRoots(n.contentDocument, out); } catch (_) {}
          }
        }
      } catch (_) {}
    }
    var selector = 'a[href], button, input, textarea, select, [role="button"], [role="link"], [role="textbox"], [role="combobox"], [role="option"], [role="menuitem"], [tabindex="0"], [onclick]';
    var roots = [];
    collectRoots(document, roots);
    var nodes = [];
    roots.forEach(function(r) {
      try {
        var list = r.querySelectorAll(selector);
        for (var j = 0; j < list.length; j++) nodes.push(list[j]);
      } catch (_) {}
    });
    var elements = [];
    var idx = 0;
    var seen = new Set();
    for (var i = 0; i < nodes.length && elements.length < 80; i++) {
      var el = nodes[i];
      if (!el || seen.has(el)) continue;
      seen.add(el);
      var tag = (el.tagName || '').toLowerCase();
      var type = (el.getAttribute('type') || '').toLowerCase();
      if (type === 'hidden') continue;
      var style = window.getComputedStyle(el);
      if (!style || style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') continue;
      var rect = el.getBoundingClientRect();
      if (rect.width < 2 || rect.height < 2) continue;

      idx++;
      el.setAttribute('data-reveila-id', String(idx));
      var isInput = (tag === 'input' || tag === 'textarea' || tag === 'select' || el.getAttribute('role') === 'textbox' || el.isContentEditable);
      var isSecret = (type === 'password');
      var isClickable = (!isInput || type === 'submit' || type === 'button' || type === 'checkbox' || type === 'radio');
      var rawText = (el.innerText || el.textContent || el.getAttribute('value') || '').replace(/\s+/g, ' ').trim().slice(0, 80);
      var aria = (el.getAttribute('aria-label') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().slice(0, 80);
      if (!rawText && !aria) {
        var svg = el.querySelector && el.querySelector('svg');
        var svgTitle = svg && svg.querySelector && svg.querySelector('title');
        var iconHint = (svgTitle && svgTitle.textContent) ||
          (svg && (svg.getAttribute('aria-label') || svg.getAttribute('name') || svg.getAttribute('data-testid'))) ||
          el.getAttribute('data-testid') || '';
        if (!iconHint) {
          var cls = ((el.className && typeof el.className === 'string' ? el.className : '') + ' ' + (svg && typeof svg.className === 'string' ? svg.className : '')).toLowerCase();
          var m = cls.match(/(star|favorite|fav|save|bookmark|heart|close|dismiss|search|menu|account|profile|delete|remove|edit|add|plus)/);
          if (m) iconHint = 'icon:' + m[1];
        }
        if (iconHint) {
          var parentTxt = (el.parentElement && el.parentElement.innerText ? el.parentElement.innerText : '').replace(/\s+/g, ' ').trim().slice(0, 40);
          aria = parentTxt ? (iconHint.trim().slice(0, 35) + ' (' + parentTxt + ')') : iconHint.trim().slice(0, 60);
        }
      }
      var ph = (el.getAttribute('placeholder') || '').replace(/\s+/g, ' ').trim().slice(0, 80);
      var val = isSecret ? '' : (typeof el.value === 'string' ? el.value.slice(0, 80) : '');
      var href = (el.getAttribute('href') || '').slice(0, 200);
      var formId = (el.form && (el.form.id || el.form.name)) ? (el.form.id || el.form.name) : '';

      elements.push({
        index: idx,
        tagName: tag,
        type: type,
        name: (el.getAttribute('name') || '').slice(0, 60),
        elementId: (el.id || '').slice(0, 60),
        text: rawText,
        placeholder: ph,
        ariaLabel: aria,
        value: val,
        href: href,
        isClickable: isClickable,
        isInputField: isInput,
        isSecret: isSecret,
        formId: formId
      });
    }
    var visibleText = (document.body && document.body.innerText ? document.body.innerText : '')
      .replace(/\n{3,}/g, '\n\n')
      .trim()
      .slice(0, 4000);
    return JSON.stringify({
      url: window.location.href || '',
      title: document.title || '',
      visibleText: visibleText,
      elements: elements
    });
  } catch (e) {
    return JSON.stringify({ url: window.location.href || '', title: document.title || '', error: String(e), elements: [] });
  }
})();
"""

    /**
     * Clicks an element by `data-reveila-id`, CSS selector, element id/name, or visible text/aria-label.
     */
    fun buildClickScript(target: String): String {
        val lit = jsStringLiteral(target.trim())
        return """
(function() {
  try {
    var target = $lit;
    var el = null;
    if (/^\d+$/.test(target)) {
      el = document.querySelector('[data-reveila-id="' + target + '"]');
    }
    if (!el && target) {
      try { el = document.querySelector(target); } catch (_) {}
    }
    if (!el && target) {
      el = document.getElementById(target) || document.querySelector('[name="' + target.replace(/"/g, '\\"') + '"]');
    }
    if (!el && target) {
      var lower = target.toLowerCase();
      var candidates = document.querySelectorAll('a, button, [role="button"], [role="link"], input[type="submit"], input[type="button"], [data-reveila-id]');
      for (var i = 0; i < candidates.length; i++) {
        var c = candidates[i];
        var txt = ((c.innerText || c.textContent || c.getAttribute('aria-label') || c.getAttribute('title') || c.value || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
        if (txt === lower || txt.indexOf(lower) >= 0) {
          var r = c.getBoundingClientRect();
          if (r.width >= 2 && r.height >= 2) { el = c; break; }
        }
      }
    }
    if (!el) return JSON.stringify({ ok: false, error: 'Element not found: ' + target });
    try { el.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' }); } catch (_) {}
    try { el.focus(); } catch (_) {}
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(evtName) {
      try { el.dispatchEvent(new MouseEvent(evtName, { bubbles: true, cancelable: true, view: window })); } catch (_) {}
    });
    el.click();
    return JSON.stringify({ ok: true, clickedTag: (el.tagName || '').toLowerCase(), clickedText: (el.innerText || el.getAttribute('aria-label') || '').trim().slice(0, 60) });
  } catch (e) {
    return JSON.stringify({ ok: false, error: String(e) });
  }
})();
"""
    }

    /**
     * Types text into a React/Vue/standard controlled input using native prototype value setter.
     */
    fun buildTypeScript(target: String, value: String): String {
        val tLit = jsStringLiteral(target.trim())
        val vLit = jsStringLiteral(value)
        return """
(function() {
  try {
    var target = $tLit;
    var val = $vLit;
    var el = null;
    if (/^\d+$/.test(target)) {
      el = document.querySelector('[data-reveila-id="' + target + '"]');
    }
    if (!el && target) {
      try { el = document.querySelector(target); } catch (_) {}
    }
    if (!el && target) {
      el = document.getElementById(target) || document.querySelector('[name="' + target.replace(/"/g, '\\"') + '"]');
    }
    if (!el && target) {
      var lower = target.toLowerCase();
      var inputs = document.querySelectorAll('input, textarea, [role="textbox"]');
      for (var i = 0; i < inputs.length; i++) {
        var inp = inputs[i];
        var hay = ((inp.name || '') + ' ' + (inp.id || '') + ' ' + (inp.placeholder || '') + ' ' + (inp.getAttribute('aria-label') || '')).toLowerCase();
        if (hay.indexOf(lower) >= 0) { el = inp; break; }
      }
    }
    if (!el) return JSON.stringify({ ok: false, error: 'Input not found: ' + target });
    try { el.scrollIntoView({ behavior: 'instant', block: 'center' }); } catch (_) {}
    el.focus();
    var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
    var setter = proto && Object.getOwnPropertyDescriptor(proto, 'value') && Object.getOwnPropertyDescriptor(proto, 'value').set;
    if (setter) { setter.call(el, val); } else { el.value = val; }
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    return JSON.stringify({ ok: true });
  } catch (e) {
    return JSON.stringify({ ok: false, error: String(e) });
  }
})();
"""
    }

    /**
     * Finds visible username/email + password inputs across the document, Shadow DOMs, and
     * same-origin iframes, fills them via React-safe native setters + InputEvent/change/blur,
     * and optionally clicks the submit button.
     *
     * SECURITY: Never echoes the password in the returned JSON.
     */
    fun buildLoginScript(username: String, password: String, autoSubmit: Boolean): String {
        val uLit = jsStringLiteral(username)
        val pLit = jsStringLiteral(password)
        return """
(function() {
  try {
    function collectRoots(root, out) {
      if (!root) return;
      out.push(root);
      try {
        var all = root.querySelectorAll('*');
        for (var i = 0; i < all.length; i++) {
          var n = all[i];
          if (n.shadowRoot) collectRoots(n.shadowRoot, out);
          if (n.tagName === 'IFRAME') {
            try { if (n.contentDocument) collectRoots(n.contentDocument, out); } catch (_) {}
          }
        }
      } catch (_) {}
    }
    function queryAllDeep(sel) {
      var roots = [];
      collectRoots(document, roots);
      var res = [];
      roots.forEach(function(r) {
        try {
          var list = r.querySelectorAll(sel);
          for (var i = 0; i < list.length; i++) res.push(list[i]);
        } catch (_) {}
      });
      return res;
    }
    function isVisible(el) {
      if (!el) return false;
      var st = window.getComputedStyle(el);
      if (!st || st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
      var r = el.getBoundingClientRect();
      return r.width >= 2 && r.height >= 2;
    }
    function setReactValue(el, val) {
      try { el.scrollIntoView({ behavior: 'instant', block: 'center' }); } catch (_) {}
      el.focus();
      var prevVal = el.value;
      // 1. Try native Chromium execCommand('insertText') first so React/Vue/Angular/WebComponents
      //    receive a genuine browser input event.
      var usedExec = false;
      try {
        if (typeof el.select === 'function') el.select();
        if (document.execCommand && document.execCommand('insertText', false, val) && el.value === val) {
          usedExec = true;
        }
      } catch (_) {}
      // 2. Fallback to native prototype value setter + React 18 _valueTracker reset
      if (!usedExec || el.value !== val) {
        var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
        var setter = proto && Object.getOwnPropertyDescriptor(proto, 'value') && Object.getOwnPropertyDescriptor(proto, 'value').set;
        if (setter) { setter.call(el, val); } else { el.value = val; }
        try {
          if (el._valueTracker) { el._valueTracker.setValue(prevVal === val ? '' : prevVal); }
        } catch (_) {}
        try { el.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, data: val, inputType: 'insertText' })); }
        catch (_) { el.dispatchEvent(new Event('input', { bubbles: true })); }
      }
      el.dispatchEvent(new Event('change', { bubbles: true }));
      el.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: 'a' }));
      return el.value === val || (el.value && el.value.length > 0);
    }
    function realClick(el) {
      try { el.scrollIntoView({ behavior: 'instant', block: 'center' }); } catch (_) {}
      try { el.focus(); } catch (_) {}
      ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(n) {
        try { el.dispatchEvent(new MouseEvent(n, { bubbles: true, cancelable: true, view: window })); } catch (_) {}
      });
      el.click();
    }

    var inputs = queryAllDeep('input').filter(isVisible);
    var passInput = inputs.find(function(i) {
      var t = (i.type || '').toLowerCase();
      var hay = ((i.name || '') + ' ' + (i.id || '') + ' ' + (i.placeholder || '') + ' ' + (i.getAttribute('aria-label') || '')).toLowerCase();
      return t === 'password' || hay.indexOf('password') >= 0 || hay.indexOf('passwd') >= 0;
    });
    function isCandidateUserInput(i, allowPlainText) {
      if (!i || i === passInput) return false;
      var t = (i.type || '').toLowerCase();
      if (t === 'hidden' || t === 'submit' || t === 'button' || t === 'checkbox' || t === 'radio' || t === 'search') return false;
      var hay = ((i.name || '') + ' ' + (i.id || '') + ' ' + (i.placeholder || '') + ' ' + (i.getAttribute('aria-label') || '') + ' ' + (i.autocomplete || '')).toLowerCase();
      if (hay.indexOf('search') >= 0 || hay.indexOf('city') >= 0 || hay.indexOf('zip') >= 0 || hay.indexOf('location') >= 0) return false;
      return t === 'email' || hay.indexOf('email') >= 0 || hay.indexOf('user') >= 0 || hay.indexOf('login') >= 0 || hay.indexOf('account') >= 0 || (allowPlainText && (t === 'text' || t === ''));
    }
    var formInputs = (passInput && passInput.form)
      ? Array.prototype.slice.call(passInput.form.querySelectorAll('input')).filter(isVisible)
      : [];
    var userInput = formInputs.find(function(i) { return isCandidateUserInput(i, false); })
      || formInputs.find(function(i) { return isCandidateUserInput(i, true); });
    if (!userInput && passInput) {
      // Pick the closest valid input preceding passInput in DOM order (avoids header search bars)
      var passIdx = inputs.indexOf(passInput);
      for (var p = passIdx - 1; p >= 0; p--) {
        if (isCandidateUserInput(inputs[p], true)) { userInput = inputs[p]; break; }
      }
    }
    if (!userInput) {
      userInput = inputs.find(function(i) { return isCandidateUserInput(i, false); });
    }

    if (!userInput && !passInput) {
      var triggers = queryAllDeep('a, button, [role="button"], [role="link"]').filter(isVisible);
      var loginTrigger = triggers.find(function(c) {
        var txt = ((c.innerText || c.textContent || c.getAttribute('aria-label') || c.getAttribute('title') || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
        return txt === 'log in' || txt === 'sign in' || txt === 'login' || txt === 'signin' ||
               txt.indexOf('log in') >= 0 || txt.indexOf('sign in') >= 0;
      });
      if (loginTrigger) {
        realClick(loginTrigger);
        return JSON.stringify({ filledUsername: false, filledPassword: false, clickedSubmit: false, clickedLoginTrigger: true, alreadySignedIn: false, message: 'Clicked login trigger button to open sign-in form.' });
      }
      var bodyLower = ((document.body && document.body.innerText) ? document.body.innerText : '').toLowerCase();
      var userLower = ($uLit || '').toLowerCase();
      var allControls = queryAllDeep('a, button, [role="button"], [role="link"], [role="menuitem"]');
      var hasSignedInControl = allControls.some(function(c) {
        var txt = ((c.innerText || c.textContent || c.getAttribute('aria-label') || c.getAttribute('title') || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
        var href = (c.getAttribute('href') || '').toLowerCase();
        var attrs = ((c.getAttribute('data-testid') || '') + ' ' + (c.id || '') + ' ' + (c.getAttribute('aria-label') || '')).toLowerCase();
        return txt === 'log out' || txt === 'sign out' || txt === 'logout' || txt === 'signout' ||
               txt === 'my account' || txt === 'manage account' ||
               txt.indexOf('sign out') >= 0 || txt.indexOf('log out') >= 0 ||
               href.indexOf('logout') >= 0 || href.indexOf('signout') >= 0 || href.indexOf('/account') >= 0 || href.indexOf('/member') >= 0 ||
               attrs.indexOf('logout') >= 0 || attrs.indexOf('signout') >= 0 || attrs.indexOf('accountmenu') >= 0 || attrs.indexOf('user-profile') >= 0 || attrs.indexOf('userprofile') >= 0;
      });
      var hasStoredEmail = false;
      if (userLower.length > 3) {
        if (bodyLower.indexOf(userLower) >= 0) {
          hasStoredEmail = true;
        } else {
          try {
            for (var k = 0; k < window.localStorage.length; k++) {
              var lk = window.localStorage.key(k);
              var lv = (window.localStorage.getItem(lk) || '').toLowerCase();
              if (lv.indexOf(userLower) >= 0) { hasStoredEmail = true; break; }
            }
          } catch (_) {}
        }
      }
      if (hasSignedInControl || hasStoredEmail) {
        return JSON.stringify({ filledUsername: false, filledPassword: false, clickedSubmit: false, clickedLoginTrigger: false, alreadySignedIn: true, message: 'Already signed in.' });
      }
      return JSON.stringify({ filledUsername: false, filledPassword: false, clickedSubmit: false, clickedLoginTrigger: false, alreadySignedIn: false, message: 'No visible login inputs or Sign In button found on page.' });
    }

    var filledUser = false;
    var filledPass = false;
    if (userInput) { filledUser = !!setReactValue(userInput, $uLit); }
    if (passInput) { filledPass = !!setReactValue(passInput, $pLit); }

    var clickedSubmit = false;
    if ($autoSubmit) {
      var scopeRoot = (passInput && passInput.form) || (userInput && userInput.form) || document;
      var buttons = Array.prototype.slice.call(scopeRoot.querySelectorAll('button, input[type="submit"], input[type="button"], [role="button"]')).filter(isVisible);
      if (buttons.length === 0) {
        buttons = queryAllDeep('button, input[type="submit"], [role="button"]').filter(isVisible);
      }
      var submitBtn = buttons.find(function(b) {
        if (b.disabled) return false;
        var t = (b.type || '').toLowerCase();
        var txt = ((b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
        return t === 'submit' || txt === 'log in' || txt === 'sign in' || txt === 'login' || txt === 'continue' || txt === 'next' || txt.indexOf('sign in') >= 0 || txt.indexOf('log in') >= 0;
      });
      if (submitBtn) {
        realClick(submitBtn);
        clickedSubmit = true;
      }
    }
    return JSON.stringify({
      filledUsername: filledUser,
      filledPassword: filledPass,
      clickedSubmit: clickedSubmit,
      clickedLoginTrigger: false,
      message: clickedSubmit ? 'Credentials injected and Sign In submitted.' : 'Credentials injected; submit button pending.'
    });
  } catch (e) {
    return JSON.stringify({ filledUsername: false, filledPassword: false, clickedSubmit: false, clickedLoginTrigger: false, message: 'Login script error: ' + String(e) });
  }
})();
"""
    }

    /**
     * Separate post-fill submit click script run after a short delay so React/Formik validation
     * has time to re-enable a disabled Sign In button.
     */
    const val SUBMIT_LOGIN_BUTTON_JS: String = """
(function() {
  try {
    function collectRoots(root, out) {
      if (!root) return;
      out.push(root);
      try {
        var all = root.querySelectorAll('*');
        for (var i = 0; i < all.length; i++) {
          var n = all[i];
          if (n.shadowRoot) collectRoots(n.shadowRoot, out);
          if (n.tagName === 'IFRAME') {
            try { if (n.contentDocument) collectRoots(n.contentDocument, out); } catch (_) {}
          }
        }
      } catch (_) {}
    }
    function queryAllDeep(sel) {
      var roots = [];
      collectRoots(document, roots);
      var res = [];
      roots.forEach(function(r) {
        try {
          var list = r.querySelectorAll(sel);
          for (var i = 0; i < list.length; i++) res.push(list[i]);
        } catch (_) {}
      });
      return res;
    }
    function isVisible(el) {
      if (!el) return false;
      var st = window.getComputedStyle(el);
      if (!st || st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
      var r = el.getBoundingClientRect();
      return r.width >= 2 && r.height >= 2;
    }
    var passInput = queryAllDeep('input[type="password"]').filter(isVisible)[0];
    var clickableSel = 'button, input[type="submit"], input[type="button"], [role="button"], a, span, div, img, [tabindex], [onclick]';
    var formButtons = (passInput && passInput.form)
      ? Array.prototype.slice.call(passInput.form.querySelectorAll(clickableSel)).filter(isVisible)
      : [];
    var allButtons = queryAllDeep(clickableSel).filter(isVisible);
    function isLoginSubmitText(txt) {
      if (!txt || txt.length > 32) return false;
      return txt === 'log in' || txt === 'sign in' || txt === 'login' || txt === 'continue' || txt === 'next' || txt === 'submit' ||
        txt.indexOf('sign in') >= 0 || txt.indexOf('log in') >= 0;
    }
    function isNaturallyClickable(el) {
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'button' || tag === 'a' || tag === 'input' || el.getAttribute('role') === 'button' || el.hasAttribute('onclick')) return true;
      var st = window.getComputedStyle(el);
      return !!(st && st.cursor === 'pointer');
    }
    function getElementActionLabel(b) {
      return ((b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || b.getAttribute('alt') || b.getAttribute('title') || '') + '')
        .replace(/\s+/g, ' ').trim().toLowerCase();
    }
    var submitBtn = formButtons.find(function(b) {
      if (!isNaturallyClickable(b)) return false;
      var disabled = !!b.disabled || b.getAttribute('aria-disabled') === 'true';
      var t = (b.type || '').toLowerCase();
      var txt = getElementActionLabel(b);
      return !disabled && (isLoginSubmitText(txt) || (t === 'submit' && txt.indexOf('search') < 0));
    }) || allButtons.find(function(b) {
      if (!isNaturallyClickable(b)) return false;
      var disabled = !!b.disabled || b.getAttribute('aria-disabled') === 'true';
      if (disabled) return false;
      if (b.closest && (b.closest('header') || b.closest('nav'))) return false;
      var txt = getElementActionLabel(b);
      if (!txt || txt.indexOf('search') >= 0 || txt.indexOf('google') >= 0 || txt.indexOf('apple') >= 0 || txt.indexOf('facebook') >= 0) return false;
      return isLoginSubmitText(txt);
    });
    var buttons = formButtons.length > 0 ? formButtons : allButtons;
    if (!submitBtn) {
      if (passInput) {
        try {
          passInput.focus();
          passInput.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, cancelable: true, key: 'Enter', code: 'Enter', keyCode: 13 }));
          passInput.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, cancelable: true, key: 'Enter', code: 'Enter', keyCode: 13 }));
        } catch (_) {}
      }
      if (passInput && passInput.form) {
        try {
          if (typeof passInput.form.requestSubmit === 'function') {
            passInput.form.requestSubmit();
            return JSON.stringify({ clickedSubmit: true, message: 'Submitted login form via requestSubmit().' });
          }
          passInput.form.submit();
          return JSON.stringify({ clickedSubmit: true, message: 'Submitted login form via form.submit().' });
        } catch (_) {}
      }
      var debugBtns = buttons.slice(0, 8).map(function(b) {
        return (b.tagName || '') + ':' + ((b.innerText || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().slice(0, 24)) + '(dis=' + !!b.disabled + ')';
      }).join(', ');
      return JSON.stringify({ clickedSubmit: false, message: 'No enabled Sign In submit button found. Visible buttons: [' + debugBtns + ']' });
    }
    try { submitBtn.scrollIntoView({ behavior: 'instant', block: 'center' }); } catch (_) {}
    try { submitBtn.focus(); } catch (_) {}
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function(n) {
      try { submitBtn.dispatchEvent(new MouseEvent(n, { bubbles: true, cancelable: true, view: window })); } catch (_) {}
    });
    submitBtn.click();
    return JSON.stringify({ clickedSubmit: true, message: 'Clicked Sign In submit button (' + ((submitBtn.innerText || submitBtn.value || '').trim().slice(0, 30)) + ').' });
  } catch (e) {
    return JSON.stringify({ clickedSubmit: false, message: 'Submit error: ' + String(e) });
  }
})();
"""
}
