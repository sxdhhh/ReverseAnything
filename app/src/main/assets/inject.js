/*
 * ════════════════════════════════════════════════════════════════════
 *  WebInject MCP —— 页面内代理脚本（injected at document_start）
 * ════════════════════════════════════════════════════════════════════
 *
 * 这个脚本运行在**宿主应用的 WebView 里**，职责有四块：
 *
 *   1. 注入 eruda 控制台（用户可见）
 *   2. hook fetch / XHR 抓包（数据 → Android）
 *   3. 提供 DOM 快照 / 点击 / 滚动 / 取 JS 源码（AI 操控页面）
 *   4. 与 Android 侧通信（@JavascriptInterface 或 prompt 兜底）
 *
 * ## 为什么抓包要用 JS 而不是只用 native hook
 *
 * Native 层（shouldInterceptRequest / WebResourceRequest）能看到**所有**请求，
 * 包括页面内核自己发的。但它拿不到**响应体** —— 那是 WebView 内部的流，
 * 宿主 API 不暴露。
 *
 * JS 层相反：fetch/XHR 的响应体拿得到，但看不见内核级请求。
 *
 * 所以两层**都要**，并且用 `source` 字段区分。AI 查「这个接口返回什么」
 * 用 js 来源；查「页面一共发了多少请求」用全部来源。
 *
 * ## 幂等
 *
 * 页面可能被多次注入（SPA 路由切换、WebView 复用）。所有状态挂在一个
 * 带版本戳的全局对象上，重复注入直接 return。
 */
(function () {
  'use strict';

  // ── 幂等保护 ────────────────────────────────────────────────
  // 版本号变化时允许重装（用户在设置页改了 CDN 或我们升级了脚本）。
  var REV = __REV__;
  var KEY = '__WEBINJECT_MCP__';
  if (window[KEY] && window[KEY].rev === REV) return;
  if (window[KEY]) {
    try { window[KEY].destroy(); } catch (e) { /* 旧实例清理失败不阻塞 */ }
  }

  // ── 配置（由 Android 侧注入） ───────────────────────────────
  var CFG = {
    erudaCdn: __ERUDA_CDN__,
    injectEruda: __INJECT_ERUDA__,
    showFloat: __SHOW_FLOAT__,
    captureEnabled: __CAPTURE_ENABLED__,
    bridgeName: '__WEBINJECT_BRIDGE__'
  };

  var state = {
    rev: REV,
    startedAt: Date.now(),
    erudaReady: false,
    seq: 0,
    installedHooks: [],
    destroyed: false
  };

  // ════════════════════════════════════════════════════════════
  //  与 Android 的通信
  // ════════════════════════════════════════════════════════════

  /**
   * 把数据送给 Android。
   *
   * ## 为什么不只用 @JavascriptInterface
   *
   * `addJavascriptInterface` 在 API 17+ 需要显式注解，且**只在主 frame 可用**。
   * 更麻烦的是：某些页面会出于安全考虑覆写 `window.prompt` / 删掉注入对象
   * （反调试），导致桥接失效。
   *
   * 所以优先走 JavascriptInterface，失败则降级到 `prompt()` 通道 ——
   * Android 侧 `onJsPrompt` 能收到，这条链路几乎不会被页面破坏。
   */
  function send(type, payload) {
    if (state.destroyed) return;
    var msg;
    try {
      msg = JSON.stringify({ t: type, d: payload, ts: Date.now() });
    } catch (e) {
      // 循环引用等序列化失败：退化成字符串
      msg = JSON.stringify({ t: type, d: { error: 'serialize_failed', msg: String(e) }, ts: Date.now() });
    }
    // 1) 首选：注入的 Java 对象
    try {
      var b = window[CFG.bridgeName];
      if (b && typeof b.post === 'function') {
        b.post(msg);
        return;
      }
    } catch (e) { /* 落到下面 */ }
    // 2) 兜底：prompt 通道。Android 侧 onJsPrompt 里识别前缀。
    try {
      window.prompt('__WEBINJECT__' + msg, '');
    } catch (e) { /* 页面彻底禁了 prompt，放弃 */ }
  }

  // ════════════════════════════════════════════════════════════
  //  抓包：fetch
  // ════════════════════════════════════════════════════════════

  /**
   * 响应体读取策略。
   *
   * `Response.body` 是**一次性流**。clone() 之后读副本不影响页面，
   * 但 clone 会占用内存（body 被 tee 成两份）。所以：
   *   - 只对文本类 Content-Type 读 body
   *   - 读取有大小上限
   *   - 读失败绝不影响页面（try/catch 包住，返回 undefined）
   */
  var TEXT_TYPES = /^(text\/|application\/(json|xml|javascript|x-www-form-urlencoded|graphql))/i;

  function shouldReadBody(contentType, size) {
    if (size && size > 2 * 1024 * 1024) return false;   // >2MB 不读
    if (!contentType) return true;                       // 未知类型试一下
    return TEXT_TYPES.test(contentType);
  }

  function headersToObject(h) {
    var o = {};
    try {
      if (!h) return o;
      if (typeof h.forEach === 'function') {
        h.forEach(function (v, k) { o[k] = v; });
      } else if (Array.isArray(h)) {
        h.forEach(function (p) { if (p && p.length === 2) o[p[0]] = p[1]; });
      } else if (typeof h === 'object') {
        Object.keys(h).forEach(function (k) { o[k] = h[k]; });
      }
    } catch (e) { /* 忽略 */ }
    return o;
  }

  function installFetchHook() {
    if (!CFG.captureEnabled) return;
    var origFetch = window.fetch;
    if (!origFetch || origFetch.__ewi_hooked) return;

    var hooked = function (input, init) {
      var start = Date.now();
      var url = '';
      var method = 'GET';
      var reqHeaders = {};
      var reqBody = null;

      try {
        if (typeof input === 'string') {
          url = input;
        } else if (input && input.url) {
          url = input.url;
          method = (input.method || 'GET').toUpperCase();
          reqHeaders = headersToObject(input.headers);
        }
        if (init) {
          if (init.method) method = String(init.method).toUpperCase();
          if (init.headers) reqHeaders = Object.assign(reqHeaders, headersToObject(init.headers));
          if (typeof init.body === 'string') {
            reqBody = init.body.length > 65536 ? init.body.slice(0, 65536) + '…[截断]' : init.body;
          } else if (init.body) {
            reqBody = '[非文本 body: ' + (init.body.constructor ? init.body.constructor.name : typeof init.body) + ']';
          }
        }
      } catch (e) { /* 解析失败也要继续，至少记录 url */ }

      return origFetch.apply(this, arguments).then(function (resp) {
        try {
          var ct = resp.headers && resp.headers.get ? resp.headers.get('content-type') : '';
          var len = resp.headers && resp.headers.get ? parseInt(resp.headers.get('content-length') || '0', 10) : 0;
          var rec = {
            source: 'js',
            method: method,
            url: resolveUrl(url),
            pageUrl: location.href,
            pageTitle: document.title,
            requestHeaders: reqHeaders,
            requestBody: reqBody,
            status: resp.status,
            statusText: resp.statusText,
            responseHeaders: headersToObject(resp.headers),
            durationMs: Date.now() - start
          };

          if (shouldReadBody(ct, len)) {
            // clone 后读副本，页面自己的 body 不受影响
            resp.clone().text().then(function (txt) {
              rec.responseBody = txt.length > 262144 ? txt.slice(0, 262144) : txt;
              rec.responseTruncated = txt.length > 262144;
              rec.responseBodyBytes = txt.length;
              send('capture', rec);
            }).catch(function () {
              send('capture', rec);   // 读 body 失败也要把请求记下来
            });
            return;                   // 已在 then 里 send
          }
          send('capture', rec);
        } catch (e) {
          send('capture', { source: 'js', url: resolveUrl(url), method: method,
                            pageUrl: location.href, error: 'hook_error: ' + e.message });
        }
        return resp;
      }, function (err) {
        send('capture', {
          source: 'js', method: method, url: resolveUrl(url),
          pageUrl: location.href, pageTitle: document.title,
          requestHeaders: reqHeaders, requestBody: reqBody,
          durationMs: Date.now() - start,
          error: String(err && err.message ? err.message : err)
        });
        throw err;
      });
    };

    hooked.__ewi_hooked = true;
    window.fetch = hooked;
    state.installedHooks.push(function () { window.fetch = origFetch; });
  }

  // ════════════════════════════════════════════════════════════
  //  抓包：XMLHttpRequest
  // ════════════════════════════════════════════════════════════

  function installXhrHook() {
    if (!CFG.captureEnabled) return;
    var XHR = window.XMLHttpRequest;
    if (!XHR || !XHR.prototype || XHR.prototype.__ewi_hooked) return;

    var origOpen = XHR.prototype.open;
    var origSend = XHR.prototype.send;
    var origSetHeader = XHR.prototype.setRequestHeader;

    XHR.prototype.open = function (method, url) {
      this.__ewi = {
        method: String(method || 'GET').toUpperCase(),
        url: resolveUrl(url),
        headers: {},
        start: 0
      };
      return origOpen.apply(this, arguments);
    };

    XHR.prototype.setRequestHeader = function (k, v) {
      try { if (this.__ewi) this.__ewi.headers[k] = v; } catch (e) { /* 忽略 */ }
      return origSetHeader.apply(this, arguments);
    };

    XHR.prototype.send = function (body) {
      var self = this;
      if (self.__ewi) {
        self.__ewi.start = Date.now();
        if (typeof body === 'string') {
          self.__ewi.body = body.length > 65536 ? body.slice(0, 65536) + '…[截断]' : body;
        }
        self.addEventListener('loadend', function () {
          try {
            var info = self.__ewi;
            var ct = '';
            var rh = {};
            try {
              var raw = self.getAllResponseHeaders() || '';
              raw.trim().split(/[\r\n]+/).forEach(function (line) {
                var i = line.indexOf(':');
                if (i > 0) {
                  var k = line.slice(0, i).trim();
                  var v = line.slice(i + 1).trim();
                  rh[k] = v;
                  if (k.toLowerCase() === 'content-type') ct = v;
                }
              });
            } catch (e) { /* 忽略 */ }

            var rec = {
              source: 'js',
              method: info.method,
              url: info.url,
              pageUrl: location.href,
              pageTitle: document.title,
              requestHeaders: info.headers,
              requestBody: info.body || null,
              status: self.status,
              statusText: self.statusText,
              responseHeaders: rh,
              durationMs: Date.now() - info.start
            };

            // responseType 不是 text 时 responseText 会抛异常
            var bodyText = null;
            try {
              if (self.responseType === '' || self.responseType === 'text' || self.responseType === 'json') {
                bodyText = self.responseType === 'json'
                  ? JSON.stringify(self.response)
                  : self.responseText;
              }
            } catch (e) { /* 二进制响应，跳过 */ }

            if (bodyText != null && shouldReadBody(ct, bodyText.length)) {
              rec.responseBody = bodyText.length > 262144 ? bodyText.slice(0, 262144) : bodyText;
              rec.responseTruncated = bodyText.length > 262144;
              rec.responseBodyBytes = bodyText.length;
            } else if (bodyText != null) {
              rec.responseBodyBytes = bodyText.length;
              rec.responseBody = '[非文本或过大，已省略 ' + bodyText.length + ' 字符]';
            }

            if (self.status === 0) rec.error = 'network_error_or_cors';
            send('capture', rec);
          } catch (e) {
            send('capture', { source: 'js', url: self.__ewi ? self.__ewi.url : '',
                              pageUrl: location.href, error: 'xhr_hook_error: ' + e.message });
          }
        });
      }
      return origSend.apply(this, arguments);
    };

    XHR.prototype.__ewi_hooked = true;
    state.installedHooks.push(function () {
      XHR.prototype.open = origOpen;
      XHR.prototype.send = origSend;
      XHR.prototype.setRequestHeader = origSetHeader;
      delete XHR.prototype.__ewi_hooked;
    });
  }

  function resolveUrl(u) {
    try { return new URL(String(u), location.href).href; }
    catch (e) { return String(u); }
  }

  // ════════════════════════════════════════════════════════════
  //  页面快照
  // ════════════════════════════════════════════════════════════

  var MAX_HTML = 3 * 1024 * 1024;
  var MAX_TEXT = 512 * 1024;

  /**
   * 为可交互元素打上稳定 id。
   *
   * ## 为什么要写进 DOM
   *
   * AI 看到「按钮『提交』在 (120, 340)」，下次要点了 —— 它得能**重新找到
   * 那个元素**。坐标会因滚动/布局变化偏移，文本会因 i18n 变化。
   * 写一个 `data-ewi-id` 属性在 DOM 上，selector 就稳定了。
   *
   * 这个属性对页面无害（不会被 CSS 选中），用户也看不见。
   */
  var idSeq = 0;
  function tagInteractive(root) {
    var SEL = 'a,button,input,select,textarea,[role=button],[role=link],[onclick],[tabindex]';
    var out = [];
    var nodes;
    try { nodes = root.querySelectorAll(SEL); } catch (e) { return out; }

    for (var i = 0; i < nodes.length && out.length < 400; i++) {
      var el = nodes[i];
      if (!el || el.__ewiTagged) continue;
      try {
        var r = el.getBoundingClientRect();
        // 跳过零尺寸（display:none / 未渲染）
        if (r.width <= 0 && r.height <= 0) continue;

        var id = ++idSeq;
        el.setAttribute('data-ewi-id', String(id));
        el.__ewiTagged = true;

        var tag = el.tagName.toLowerCase();
        var type = 'other';
        if (tag === 'a') type = 'link';
        else if (tag === 'button') type = 'button';
        else if (tag === 'input' || tag === 'select' || tag === 'textarea') type = 'input';
        else if (el.getAttribute && el.getAttribute('role') === 'button') type = 'button';

        out.push({
          selector: '[data-ewi-id="' + id + '"]',
          text: (el.innerText || el.value || el.placeholder || el.getAttribute('aria-label') || '')
                  .trim().slice(0, 100),
          tag: tag,
          type: type,
          rect: { x: r.left, y: r.top, width: r.width, height: r.height },
          visible: r.bottom > 0 && r.right > 0 &&
                   r.top < window.innerHeight && r.left < window.innerWidth,
          value: (tag === 'input' || tag === 'select' || tag === 'textarea') ? String(el.value || '') : null,
          disabled: !!el.disabled
        });
      } catch (e) { /* 单个元素失败不影响整体 */ }
    }
    return out;
  }

  function collectResources() {
    var scripts = [];
    var resources = [];
    try {
      var ss = document.getElementsByTagName('script');
      for (var i = 0; i < ss.length; i++) {
        var s = ss[i];
        if (!s.src) continue;
        scripts.push({
          url: resolveUrl(s.src),
          kind: 'script',
          size: 0,
          crossOrigin: isCrossOrigin(s.src),
          failed: false
        });
      }
      var imgs = document.getElementsByTagName('img');
      for (var j = 0; j < imgs.length && resources.length < 200; j++) {
        var im = imgs[j];
        if (!im.src) continue;
        resources.push({
          url: resolveUrl(im.src),
          kind: 'img',
          size: (im.naturalWidth || 0) * (im.naturalHeight || 0) * 4,
          crossOrigin: isCrossOrigin(im.src),
          failed: im.complete && im.naturalWidth === 0
        });
      }
      var links = document.querySelectorAll('link[rel=stylesheet],link[rel=icon],link[rel=preload]');
      for (var k = 0; k < links.length && resources.length < 400; k++) {
        var l = links[k];
        if (!l.href) continue;
        resources.push({
          url: resolveUrl(l.href),
          kind: 'link',
          size: 0,
          crossOrigin: isCrossOrigin(l.href),
          failed: false
        });
      }
    } catch (e) { /* 忽略 */ }
    return { scripts: scripts, resources: resources };
  }

  function isCrossOrigin(u) {
    try { return new URL(u, location.href).origin !== location.origin; }
    catch (e) { return false; }
  }

  /**
   * 生成页面快照。
   *
   * 同步执行 —— 因为它要么被 Android 同步调用（evaluateJavascript 回调），
   * 要么被 MCP 触发后立即返回。页面很大时会有几十毫秒卡顿，
   * 可接受（用户主动触发）。
   */
  function snapshot() {
    var html = '';
    var htmlTruncated = false;
    try {
      html = document.documentElement.outerHTML || '';
      if (html.length > MAX_HTML) {
        html = html.slice(0, MAX_HTML);
        htmlTruncated = true;
      }
    } catch (e) {
      html = '[读取 DOM 失败: ' + e.message + ']';
    }

    var text = '';
    try {
      text = (document.body && document.body.innerText) || '';
      if (text.length > MAX_TEXT) text = text.slice(0, MAX_TEXT);
    } catch (e) { /* 忽略 */ }

    var res = collectResources();

    return {
      url: location.href,
      title: document.title || '',
      html: html,
      htmlTruncated: htmlTruncated,
      text: text,
      scripts: res.scripts,
      resources: res.resources,
      viewportWidth: window.innerWidth,
      viewportHeight: window.innerHeight,
      scrollX: window.scrollX || 0,
      scrollY: window.scrollY || 0,
      scrollHeight: Math.max(
        document.body ? document.body.scrollHeight : 0,
        document.documentElement ? document.documentElement.scrollHeight : 0
      ),
      interactive: tagInteractive(document)
    };
  }

  // ════════════════════════════════════════════════════════════
  //  操控：点击 / 输入 / 滚动
  // ════════════════════════════════════════════════════════════

  /**
   * 按 selector 点击。
   *
   * ## 为什么用 dispatchEvent 而不是 el.click()
   *
   * `el.click()` 只触发 click 事件，**不会**触发 pointerdown/pointerup。
   * 大量前端框架（React 的部分版本、大量 Vue 组件库、以及所有依赖
   * pointer 事件的移动端组件）只听 pointer 系列，用 click() 点不动。
   *
   * 所以按真实手指的顺序发一整套事件。
   */
  function clickSelector(selector) {
    var el;
    try { el = document.querySelector(selector); } catch (e) { return { ok: false, error: 'bad_selector' }; }
    if (!el) return { ok: false, error: 'not_found' };

    try {
      var r = el.getBoundingClientRect();
      if (r.width === 0 && r.height === 0) return { ok: false, error: 'zero_size' };
      if (el.disabled) return { ok: false, error: 'disabled' };

      // 先滚到可见区域 —— 不可见的元素收不到事件
      if (r.top < 0 || r.bottom > window.innerHeight) {
        el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
      }

      var cx = r.left + r.width / 2;
      var cy = r.top + r.height / 2;
      var opts = { bubbles: true, cancelable: true, clientX: cx, clientY: cy, view: window };

      ['pointerover', 'pointerenter', 'pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click']
        .forEach(function (type) {
          var Ev = type.indexOf('pointer') === 0 && window.PointerEvent ? PointerEvent : MouseEvent;
          try {
            el.dispatchEvent(new Ev(type, Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts)));
          } catch (e) { /* 某些事件构造失败不影响后续 */ }
        });

      // 补一套触摸事件（移动端组件常监听 touchstart）
      try {
        if (window.TouchEvent && el.ontouchstart !== undefined) {
          var t = new Touch({ identifier: 1, target: el, clientX: cx, clientY: cy });
          el.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, touches: [t], targetTouches: [t], changedTouches: [t] }));
          el.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, touches: [], targetTouches: [], changedTouches: [t] }));
        }
      } catch (e) { /* 忽略 */ }

      // 表单元素额外触发 change
      try {
        if (el.tagName === 'INPUT' || el.tagName === 'SELECT' || el.tagName === 'TEXTAREA') {
          el.focus();
        }
      } catch (e) { /* 忽略 */ }

      return { ok: true, x: cx, y: cy, tag: el.tagName.toLowerCase(), text: (el.innerText || '').slice(0, 100) };
    } catch (e) {
      return { ok: false, error: String(e.message || e) };
    }
  }

  /**
   * 给输入框填值。
   *
   * ⚠️ 关键点：React 等框架用 value tracker 拦截赋值，
   * 直接 `el.value = x` 不会触发 onChange。必须走
   * 原型上的原生 setter，再手动 dispatch input 事件。
   */
  function setValue(selector, value) {
    var el;
    try { el = document.querySelector(selector); } catch (e) { return { ok: false, error: 'bad_selector' }; }
    if (!el) return { ok: false, error: 'not_found' };

    try {
      var proto =
        el.tagName === 'INPUT' ? window.HTMLInputElement.prototype :
        el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : null;
      if (proto) {
        var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
        setter.call(el, String(value));
      } else {
        el.value = String(value);
      }
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
      return { ok: true, value: String(value) };
    } catch (e) {
      return { ok: false, error: String(e.message || e) };
    }
  }

  function scrollTo(x, y) {
    try {
      window.scrollTo({ left: x, top: y, behavior: 'instant' });
      return { ok: true, scrollX: window.scrollX, scrollY: window.scrollY };
    } catch (e) {
      return { ok: false, error: String(e.message || e) };
    }
  }

  /** 等页面 DOM 稳定（用于点击后等渲染）。 */
  function waitStable(timeoutMs) {
    return new Promise(function (resolve) {
      var last = -1, same = 0, start = Date.now();
      var timer = setInterval(function () {
        var h = document.documentElement ? document.documentElement.innerHTML.length : 0;
        if (h === last) same++; else { same = 0; last = h; }
        var elapsed = Date.now() - start;
        if (same >= 2 || elapsed > timeoutMs) {
          clearInterval(timer);
          resolve({ ok: true, elapsedMs: elapsed, stable: same >= 2 });
        }
      }, 100);
    });
  }

  // ════════════════════════════════════════════════════════════
  //  JS 源码获取
  // ════════════════════════════════════════════════════════════

  /**
   * 取某个 JS 的源码。
   *
   * 两条路：
   *   1. 页面内 `<script>` 是内联的 → 直接读 textContent
   *   2. 外链 → fetch 下来（同源可直接读，跨域可能被 CORS 拒）
   *
   * 跨域失败时返回明确错误，让 AI 知道「取不到」而不是「页面没有」。
   */
  function fetchScriptSource(url) {
    // 先找内联脚本
    try {
      var ss = document.getElementsByTagName('script');
      for (var i = 0; i < ss.length; i++) {
        if (ss[i].src && resolveUrl(ss[i].src) === resolveUrl(url)) {
          if (!ss[i].src) {
            return Promise.resolve({ ok: true, url: url, source: ss[i].textContent || '', bytes: (ss[i].textContent || '').length });
          }
        }
      }
      // 再找内联（无 src）
      for (var j = 0; j < ss.length; j++) {
        if (!ss[j].src && ss[j].textContent && ss[j].textContent.length > 0) {
          // 无 src 的内联脚本无法按 URL 匹配，只有请求的就是内联时才返回第一个
        }
      }
    } catch (e) { /* 忽略 */ }

    return fetch(resolveUrl(url), { credentials: 'include' })
      .then(function (r) {
        if (!r.ok) return { ok: false, error: 'http_' + r.status, url: url };
        return r.text().then(function (t) {
          var MAX = 1024 * 1024;
          return {
            ok: true,
            url: url,
            source: t.length > MAX ? t.slice(0, MAX) : t,
            truncated: t.length > MAX,
            bytes: t.length
          };
        });
      })
      .catch(function (e) {
        return { ok: false, error: 'cors_or_network: ' + (e.message || e), url: url };
      });
  }

  // ════════════════════════════════════════════════════════════
  //  eruda 注入
  // ════════════════════════════════════════════════════════════

  function loadEruda() {
    if (!CFG.injectEruda || state.erudaReady) return;
    if (window.eruda) { initEruda(); return; }

    var s = document.createElement('script');
    s.src = CFG.erudaCdn;
    s.async = true;
    s.onload = initEruda;
    s.onerror = function () {
      send('log', { level: 'warn', msg: 'eruda 加载失败，检查 CDN：' + CFG.erudaCdn });
    };
    (document.head || document.documentElement).appendChild(s);
  }

  function initEruda() {
    try {
      if (!window.eruda) return;
      window.eruda.init({ defaults: { displaySize: 50, transparency: 0.9 } });
      state.erudaReady = true;
      send('log', { level: 'info', msg: 'eruda 已就绪' });
    } catch (e) {
      send('log', { level: 'error', msg: 'eruda init 失败: ' + e.message });
    }
  }

  // ════════════════════════════════════════════════════════════
  //  悬浮入口
  // ════════════════════════════════════════════════════════════

  function installFloatingButton() {
    if (!CFG.showFloat || document.getElementById('__ewi_fab__')) return;

    var fab = document.createElement('div');
    fab.id = '__ewi_fab__';
    fab.style.cssText = [
      'position:fixed', 'right:16px', 'bottom:120px', 'width:44px', 'height:44px',
      'border-radius:22px', 'background:rgba(28,28,32,0.86)', 'color:#7FD4FF',
      'display:flex', 'align-items:center', 'justify-content:center',
      'font:600 13px/1 -apple-system,sans-serif', 'z-index:2147483647',
      'box-shadow:0 4px 16px rgba(0,0,0,0.35)', 'cursor:pointer',
      'user-select:none', '-webkit-user-select:none', 'touch-action:none',
      'border:1px solid rgba(127,212,255,0.35)'
    ].join(';');
    fab.textContent = 'MCP';

    var drag = null;
    fab.addEventListener('pointerdown', function (e) {
      drag = { x: e.clientX, y: e.clientY, moved: false };
      fab.setPointerCapture(e.pointerId);
    });
    fab.addEventListener('pointermove', function (e) {
      if (!drag) return;
      if (Math.abs(e.clientX - drag.x) > 4 || Math.abs(e.clientY - drag.y) > 4) drag.moved = true;
    });
    fab.addEventListener('pointerup', function (e) {
      if (drag && !drag.moved) {
        // 点击：打开 eruda
        try {
          if (window.eruda) {
            window.eruda.show();
            if (window.eruda.get && window.eruda.get('console')) window.eruda.get('console').show();
          } else {
            loadEruda();
          }
        } catch (err) { /* 忽略 */ }
      }
      drag = null;
    });

    (document.body || document.documentElement).appendChild(fab);
  }

  // ════════════════════════════════════════════════════════════
  //  对外 API（Android 通过 evaluateJavascript 调用）
  // ════════════════════════════════════════════════════════════

  window.__ewi = {
    /** 取快照。Android 侧 JSON.parse 结果。 */
    snapshot: function () {
      try { return JSON.stringify(snapshot()); }
      catch (e) { return JSON.stringify({ error: String(e.message || e) }); }
    },

    click: function (selector) {
      return JSON.stringify(clickSelector(selector));
    },

    setValue: function (selector, value) {
      return JSON.stringify(setValue(selector, value));
    },

    scroll: function (x, y) {
      return JSON.stringify(scrollTo(x, y));
    },

    waitStable: function (timeoutMs) {
      return waitStable(timeoutMs || 2000).then(function (r) { return JSON.stringify(r); });
    },

    scriptSource: function (url) {
      return fetchScriptSource(url).then(function (r) { return JSON.stringify(r); });
    },

    eruda: function (show) {
      try {
        if (!window.eruda) { loadEruda(); return JSON.stringify({ ok: false, loading: true }); }
        if (show) window.eruda.show(); else window.eruda.hide();
        return JSON.stringify({ ok: true, visible: !!show });
      } catch (e) { return JSON.stringify({ ok: false, error: String(e.message || e) }); }
    },

    health: function () {
      return JSON.stringify({
        rev: REV,
        erudaReady: state.erudaReady,
        hooks: state.installedHooks.length,
        uptimeMs: Date.now() - state.startedAt,
        url: location.href,
        title: document.title
      });
    },

    destroy: function () {
      state.destroyed = true;
      state.installedHooks.forEach(function (fn) { try { fn(); } catch (e) { /* 忽略 */ } });
      state.installedHooks = [];
      var fab = document.getElementById('__ewi_fab__');
      if (fab) fab.remove();
      try { if (window.eruda) window.eruda.destroy(); } catch (e) { /* 忽略 */ }
    }
  };

  // ════════════════════════════════════════════════════════════
  //  启动
  // ════════════════════════════════════════════════════════════

  function boot() {
    installFetchHook();
    installXhrHook();

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', function () {
        loadEruda();
        installFloatingButton();
      }, { once: true });
    } else {
      loadEruda();
      installFloatingButton();
    }

    send('log', {
      level: 'info',
      msg: '注入完成 rev=' + REV + ' hooks=' + state.installedHooks.length
    });
  }

  window[KEY] = state;
  boot();
})();
