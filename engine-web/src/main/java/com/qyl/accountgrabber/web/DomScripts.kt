package com.qyl.accountgrabber.web

/**
 * 注入 WebView 的 JS 脚本（计划书 1.3 路线 A）。
 * 不依赖 id/class/CSS 选择器与固定坐标：快照采集可见文本节点，tap/type 按快照内递增节点 id 操作。
 */
object DomScripts {

    /** 采集可见文本快照；返回 JSON 字符串。节点注册到 window.__agNodes，供后续 tapNode/typeInto 使用。 */
    val SNAPSHOT = """
(function(){
  try {
    function norm(s){ return String(s||'').replace(/\u200b/g,'').replace(/\s+/g,' ').trim(); }
    var winW = window.innerWidth || 0, winH = window.innerHeight || 0;
    var all = document.querySelectorAll('body *');
    var registry = [];
    var nodes = [];
    var id = 0;
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      var tag = el.tagName ? el.tagName.toLowerCase() : '';
      if (tag === 'script' || tag === 'style' || tag === 'noscript' || tag === 'meta' || tag === 'link' || tag === 'head') continue;
      var cs;
      try { cs = window.getComputedStyle(el); } catch (e) { continue; }
      if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity) === 0) continue;
      var r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue;
      var rawText = '';
      for (var k = 0; k < el.childNodes.length; k++) {
        var ch = el.childNodes[k];
        if (ch.nodeType === 3) rawText += ch.nodeValue + ' ';
      }
      rawText = norm(rawText);
      var editable = (tag === 'input' || tag === 'textarea' || tag === 'select');
      var inputValue = '';
      var inputLength = 0;
      if (tag === 'input') {
        var type = (el.getAttribute('type') || 'text').toLowerCase();
        var v = el.value || '';
        inputLength = v.length;
        inputValue = (type === 'password') ? new Array(v.length + 1).join('\u2022') : v;
      } else if (tag === 'textarea') {
        var v2 = el.value || '';
        inputLength = v2.length;
        inputValue = v2;
      }
      var label = norm(el.getAttribute('aria-label') || el.getAttribute('placeholder') || '');
      if (!label && el.id) {
        try {
          var lb = document.querySelector('label[for="' + el.id.replace(/"/g, '\\"') + '"]');
          if (lb) label = norm(lb.innerText || lb.textContent);
        } catch (e2) {}
      }
      var clickable = (tag === 'button' || tag === 'a' || tag === 'input' || tag === 'textarea' || tag === 'select' ||
        el.getAttribute('role') === 'button' || typeof el.onclick === 'function' || cs.cursor === 'pointer');
      if (!rawText && !editable && !label && !clickable) continue;
      var inViewport = (r.bottom > 0 && r.right > 0 && r.top < winH && r.left < winW);
      var disabled = (el.disabled === true) || (el.getAttribute('aria-disabled') === 'true');
      registry.push(el);
      nodes.push({
        id: id++,
        text: rawText,
        label: label,
        tag: tag,
        type: (el.getAttribute('type') || ''),
        rect: { x: r.left, y: r.top, width: r.width, height: r.height },
        visible: true,
        enabled: !disabled,
        editable: editable,
        inputValue: inputValue,
        inputLength: inputLength,
        inViewport: inViewport
      });
    }
    window.__agNodes = registry;
    var pageText = norm(document.body ? document.body.innerText : '');
    return JSON.stringify({
      pageText: pageText,
      nodes: nodes,
      finalUrl: location.href,
      title: document.title,
      viewportWidth: winW,
      viewportHeight: winH,
      devicePixelRatio: window.devicePixelRatio || 1,
      takeAt: Date.now()
    });
  } catch (e) {
    return JSON.stringify({ error: String(e) });
  }
})()
""".trimIndent()

    /** 返回页面纯文本（waitForText 轮询用） */
    val PAGE_TEXT = "(function(){ try { return String((document.body && document.body.innerText) || ''); } catch(e) { return ''; } })()"

    val READY_STATE = "String(document.readyState || '')"

    /**
     * 把节点滚动到视口中央并返回视口坐标与缩放信息；tapNode 的触摸派发在 Worker 侧用真实 MotionEvent 完成。
     */
    fun buildTapScript(nodeId: Int): String = """
(function(){
  try {
    var el = window.__agNodes ? window.__agNodes[$nodeId] : null;
    if (!el) return JSON.stringify({ ok: false, error: 'STALE_NODE' });
    try { el.scrollIntoView({ block: 'center', inline: 'center' }); } catch (e) {}
    var r = el.getBoundingClientRect();
    var winW = window.innerWidth || 0, winH = window.innerHeight || 0;
    return JSON.stringify({ ok: true, x: r.left + r.width / 2, y: r.top + r.height / 2, w: r.width, h: r.height, innerWidth: winW, innerHeight: winH });
  } catch (e) { return JSON.stringify({ ok: false, error: String(e) }); }
})()
""".trimIndent()

    /** 回退点击：对节点调用原生 click() */
    fun buildClickFallbackScript(nodeId: Int): String = """
(function(){
  try {
    var el = window.__agNodes ? window.__agNodes[$nodeId] : null;
    if (!el) return 'STALE_NODE';
    if (typeof el.click === 'function') { el.click(); return 'CLICK_OK'; }
    el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    return 'CLICK_EVENT_OK';
  } catch (e) { return 'ERROR:' + String(e); }
})()
""".trimIndent()

    /** 聚焦并写入输入框（原生 setter + input/change 事件，兼容 Vue/React 受控组件） */
    fun buildTypeScript(nodeId: Int, jsonValueLiteral: String): String = """
(function(){
  try {
    var el = window.__agNodes ? window.__agNodes[$nodeId] : null;
    if (!el) return 'STALE_NODE';
    var value = $jsonValueLiteral;
    el.scrollIntoView({ block: 'center', inline: 'center' });
    try { el.focus(); } catch (e) {}
    var proto = (el.tagName === 'TEXTAREA') ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) { desc.set.call(el, value); } else { el.value = value; }
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    return 'TYPE_OK';
  } catch (e) { return 'ERROR:' + String(e); }
})()
""".trimIndent()

    /** 清理该页面痕迹（Profile 级清理在 Kotlin 侧做，这里清 JS 可见的存储与 Service Worker） */
    val CLEAR_JS = """
(function(){
  try {
    if (navigator.serviceWorker && navigator.serviceWorker.getRegistrations) {
      navigator.serviceWorker.getRegistrations().then(function(rs){ rs.forEach(function(r){ try { r.unregister(); } catch(e){} }); }).catch(function(){});
    }
    if (window.caches && caches.keys) { caches.keys().then(function(ks){ ks.forEach(function(k){ caches.delete(k); }); }).catch(function(){}); }
    try { localStorage.clear(); } catch (e) {}
    try { sessionStorage.clear(); } catch (e) {}
    try { if (indexedDB && indexedDB.databases) { indexedDB.databases().then(function(dbs){ dbs.forEach(function(d){ if (d && d.name) indexedDB.deleteDatabase(d.name); }); }).catch(function(){}); } } catch (e) {}
    return 'CLEARED';
  } catch (e) { return 'ERROR:' + String(e); }
})()
""".trimIndent()

    /** 把任意文本转成安全的 JS 字符串字面量（作为 buildTypeScript 的 jsonValueLiteral 参数） */
    fun jsonStringLiteral(value: String): String {
        val sb = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003c")
                '>' -> sb.append("\\u003e")
                '&' -> sb.append("\\u0026")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> sb.append(c)
            }
        }
        sb.append("\"")
        return sb.toString()
    }
}