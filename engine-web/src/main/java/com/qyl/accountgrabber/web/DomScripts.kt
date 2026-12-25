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
    function norm(s){ return String(s||'').replace(/[\u200b\u200c\u200d\ufeff]/g,'').replace(/[\s\u00a0\u3000]+/g,' ').trim(); }
    // 弹窗文本保留视觉行结构：每行内部折叠空白，空行丢弃
    function normLines(s){ return String(s||'').replace(/\r/g,'').split('\n').map(function(x){ return norm(x); }).filter(function(x){ return x.length > 0; }).join('\n'); }
    var winW = window.innerWidth || 0, winH = window.innerHeight || 0;
    var visCache = new Map();
    function styleVisible(el){
      if (!el || el.nodeType !== 1) return true;
      if (visCache.has(el)) return visCache.get(el);
      var cs;
      try { cs = window.getComputedStyle(el); } catch (e) { visCache.set(el, true); return true; }
      var ok = !!cs && cs.display !== 'none' && cs.visibility !== 'hidden' && cs.visibility !== 'collapse' && parseFloat(cs.opacity) > 0.01;
      if (ok && el.parentElement && el.parentElement !== document.documentElement) ok = styleVisible(el.parentElement);
      visCache.set(el, ok);
      return ok;
    }
    var dialogCache = new Map();
    // 页面自身的内部滚动容器（如 uni-scroll-view / overflow-y:auto 的整页容器）即使固定定位也不是弹层
    function isPageScrollContainer(el, cs){
      try {
        if (!el || el.nodeType !== 1) return false;
        if (!el.clientHeight || el.scrollHeight <= el.clientHeight + 4) return false;
        var oy = String((cs && cs.overflowY) || '');
        if (oy === 'auto' || oy === 'scroll' || oy === 'overlay') return true;
        var tag = String(el.tagName || '').toLowerCase();
        var cls = String(el.getAttribute('class') || '').toLowerCase();
        return tag === 'uni-scroll-view' || cls.indexOf('scroll-view') >= 0 || cls.indexOf('page-scroll') >= 0;
      } catch (e) { return false; }
    }
    // 整页骨架容器（uni-app 页面根节点 / body / #app）：即使 position 是 fixed/absolute 也不是弹层
    function isPageRoot(el){
      try {
        if (!el || el.nodeType !== 1) return false;
        var tag = String(el.tagName || '').toLowerCase();
        var id = String(el.id || '').toLowerCase();
        if (tag === 'html' || tag === 'body' || tag === 'uni-app' || tag === 'uni-page' ||
            tag === 'uni-page-wrapper' || tag === 'uni-page-body' || tag === 'uni-tabbar') return true;
        if (id === 'app' || id === 'root' || id === 'app-root' || id === 'main') return true;
        if (el.querySelector && el.querySelector('uni-tabbar, uni-page-body, .uni-page-wrapper')) return true;
        return false;
      } catch (e) { return false; }
    }
    // 只有高层级或带半透明遮罩的大面积 fixed/absolute 容器才按弹层兜底；普通页面 wrapper 的 z-index 很低/为 auto
    function hasModalLayer(cs){
      try {
        if (!cs) return false;
        var z = parseInt(cs.zIndex, 10);
        if (!isNaN(z) && z >= 50) return true;
        var bg = String(cs.backgroundColor || '');
        var m = bg.match(/rgba?\([^)]*,\s*([0-9.]+)\s*\)/);
        if (m) {
          var a = parseFloat(m[1]);
          if (bg.indexOf('rgba') === 0 && a > 0.01 && a < 0.95) return true;
        }
      } catch (e) {}
      return false;
    }
    function inDialog(el){
      if (dialogCache.has(el)) return dialogCache.get(el);
      var cur = el, depth = 0, res = false;
      while (cur && cur.nodeType === 1 && depth <= 12) {
        var role = String(cur.getAttribute('role') || '').toLowerCase();
        var ariaModal = String(cur.getAttribute('aria-modal') || '').toLowerCase();
        if (role === 'dialog' || role === 'alertdialog' || ariaModal === 'true') { res = true; break; }
        var clsId = (String(cur.getAttribute('class') || '') + ' ' + String(cur.id || '')).toLowerCase();
        // 类名/ID 按分词匹配弹层关键字，避免 confirmPwd 这类输入框 id 被当成“confirm 弹层”
        if (/(^|[\s_-])(modal|dialog|popup|sheet|confirm|alert|overlay)([\s_-]|$)/.test(clsId)) {
          var cs2; try { cs2 = window.getComputedStyle(cur); } catch (e2) { cs2 = null; }
          var pos = cs2 ? cs2.position : '';
          var rr = cur.getBoundingClientRect();
          if (pos === 'fixed' || pos === 'absolute' || (winH > 0 && rr.height > 0 && rr.height < winH * 0.92)) { res = true; break; }
        }
        // 无障碍语义：role=dialog/alertdialog 或 aria-modal=true
        var roleAttr = String(cur.getAttribute('role') || '').toLowerCase();
        if (roleAttr === 'dialog' || roleAttr === 'alertdialog' || cur.getAttribute('aria-modal') === 'true') { res = true; break; }
        // 无 dialog 类名时：固定/绝对定位的大面积浮层（半透明遮罩或弹窗卡片）
        var cs3; try { cs3 = window.getComputedStyle(cur); } catch (e3) { cs3 = null; }
        var p3 = cs3 ? cs3.position : '';
        if ((p3 === 'fixed' || p3 === 'absolute') && winW > 0 && winH > 0) {
          var r3 = cur.getBoundingClientRect();
          if (r3.width >= winW * 0.45 && r3.height >= winH * 0.18 &&
              !isPageScrollContainer(cur, cs3) && !isPageRoot(cur) && hasModalLayer(cs3)) { res = true; break; }
        }
        cur = cur.parentElement; depth++;
      }
      dialogCache.set(el, res);
      return res;
    }
    var barCache = new Map();
    function inBar(el){
      if (barCache.has(el)) return barCache.get(el);
      var cur = el, depth = 0, res = false;
      while (cur && cur.nodeType === 1 && depth <= 12) {
        var tg = cur.tagName ? cur.tagName.toLowerCase() : '';
        if (tg === 'header' || tg === 'nav' || tg === 'footer') { res = true; break; }
        var clsId = (String(cur.getAttribute('class') || '') + ' ' + String(cur.id || '')).toLowerCase();
        if (/(^|[\s_-])(topbar|top-bar|navbar|nav-bar|tabbar|tab-bar|bottombar|bottom-bar|bottom-nav|u-tabbar|uni-tabbar|footer|header)(\s|$|[-_])/.test(clsId)) { res = true; break; }
        cur = cur.parentElement; depth++;
      }
      barCache.set(el, res);
      return res;
    }
    function isClipped(el, r){
      var cur = el.parentElement, depth = 0;
      while (cur && cur.nodeType === 1 && depth <= 30) {
        var cs; try { cs = window.getComputedStyle(cur); } catch (e) { break; }
        if (cs && (cs.overflow === 'hidden' || cs.overflow === 'clip' || cs.overflowX === 'hidden' || cs.overflowX === 'clip' || cs.overflowY === 'hidden' || cs.overflowY === 'clip')) {
          var pr = cur.getBoundingClientRect();
          if (pr.width > 0 && pr.height > 0) {
            var ccx = r.left + r.width / 2, ccy = r.top + r.height / 2;
            if (ccx < pr.left || ccx > pr.right || ccy < pr.top || ccy > pr.bottom) return true;
          }
        }
        cur = cur.parentElement; depth++;
      }
      return false;
    }
    // 返回遮挡中心点的最上层元素摘要；未遮挡返回空串（真实站点退出按钮在视口内但可能被透明层/固定栏盖住）。
    // V1.08：整页被同一层盖住时每个节点都会命中同一遮挡物；按元素缓存摘要，且不读 innerText（会强制同步布局），
    // 避免快照在低端机上因大量重复样式/布局计算卡住主线程而触发 Worker snapshot 超时。
    var obscurerCache = (typeof WeakMap !== 'undefined') ? new WeakMap() : null;
    function obscurerOf(el, r){
      try {
        var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
        if (cx < 0 || cy < 0 || cx > winW || cy > winH) return '';
        var top = document.elementFromPoint(cx, cy);
        if (!top) return '';
        if (top === el || el.contains(top) || top.contains(el)) return '';
        if (obscurerCache) {
          var cached = obscurerCache.get(top);
          if (cached) return cached;
        }
        var tg = String(top.tagName || '').toLowerCase();
        var idPart = top.id ? ('#' + String(top.id)) : '';
        var clsPart = '';
        var clsRaw = String(top.getAttribute('class') || '').trim();
        if (clsRaw) clsPart = '.' + clsRaw.split(/\s+/).slice(0, 2).join('.');
        var cs = null;
        try { cs = window.getComputedStyle(top); } catch (e2) {}
        var txt = '';
        try {
          var kids = top.childNodes || [];
          for (var k = 0; k < kids.length && txt.length < 24; k++) {
            if (kids[k].nodeType === 3) txt += (kids[k].nodeValue || '');
          }
          if (!txt) txt = String(top.getAttribute('aria-label') || top.getAttribute('title') || '');
        } catch (e3) {}
        var summary = (tg + idPart + clsPart + '[pos=' + (cs ? cs.position : '') + ',z=' + (cs ? cs.zIndex : '') +
          ',pe=' + (cs ? cs.pointerEvents : '') + ',txt=' + norm(txt).slice(0, 16) + ']').slice(0, 120);
        if (obscurerCache) obscurerCache.set(top, summary);
        return summary;
      } catch (e) { return ''; }
    }
    function isSemanticClickable(tag, role, cls, cs, el){
      if (tag === 'button' || tag === 'a' || tag === 'input' || tag === 'textarea' || tag === 'select') return true;
      if (role === 'button') return true;
      if (/-button$/.test(tag) || /^button-/.test(tag) || tag === 'uni-button' || tag === 'van-button' || tag === 'taro-button-core') return true;
      var toks = String(cls || '').toLowerCase().split(/\s+/);
      for (var t = 0; t < toks.length; t++) {
        var tk = toks[t];
        if (!tk) continue;
        if (tk === 'btn' || tk === 'button' || tk === 'submit' || tk.indexOf('btn-') === 0 || tk.indexOf('btn_') === 0 || /-btn$/.test(tk)) return true;
      }
      if (typeof el.onclick === 'function') return true;
      return !!(cs && cs.cursor === 'pointer');
    }
    var all = document.querySelectorAll('body *');
    // V1.1.4：节点 id 在本文档内全局单调递增并记在 DOM 元素上，绝不在新快照里复用旧 id。
    // 否则页面切换（如登录成功 switchTab）后，旧快照按钮 id 会指向新页面同号节点，造成误点（实测误点“动漫”tab）。
    var registry = {};
    var nodes = [];
    window.__agNodeSeq = window.__agNodeSeq || 0;
    // V1.1.1：弹窗根元素去重收集（取最上层可见弹层根，保留视觉行顺序）
    var dialogRoots = [];
    var dialogRootSeen = [];
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      var tag = el.tagName ? el.tagName.toLowerCase() : '';
      if (tag === 'script' || tag === 'style' || tag === 'noscript' || tag === 'meta' || tag === 'link' || tag === 'head') continue;
      var cs;
      try { cs = window.getComputedStyle(el); } catch (e) { continue; }
      if (!styleVisible(el)) continue;
      var r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue;
      var cls = String(el.getAttribute('class') || '');
      var role = String(el.getAttribute('role') || '').toLowerCase();
      var allClickable = isSemanticClickable(tag, role, cls, cs, el);
      var rawText = '';
      for (var k = 0; k < el.childNodes.length; k++) {
        var ch = el.childNodes[k];
        if (ch.nodeType === 3) rawText += ch.nodeValue + ' ';
      }
      rawText = norm(rawText);
      // 自定义按钮（uni-button / van-button / .btn / .logout-* 等）的文字常包在子元素里，直接文本节点为空：回读 innerText
      if (!rawText) {
        var clickHint = allClickable || /(logout|quit|exit|signout|sign-out|log-out|log_out|btn|button)/i.test(cls + ' ' + tag);
        if (clickHint) {
          var inner = norm(el.innerText || el.textContent || '');
          if (inner && inner.length <= 40) rawText = inner;
        }
      }
      var editable = (tag === 'input' || tag === 'textarea' || tag === 'select');
      var inputValue = '';
      var inputLength = 0;
      if (tag === 'input') {
        var type = String(el.getAttribute('type') || 'text').toLowerCase();
        var v = el.value || '';
        inputLength = v.length;
        inputValue = (type === 'password') ? new Array(v.length + 1).join('\u2022') : v;
      } else if (tag === 'textarea') {
        var v2 = el.value || '';
        inputLength = v2.length;
        inputValue = v2;
      }
      var label = norm(el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('alt') || el.getAttribute('placeholder') || '');
      if (!label && el.id) {
        try {
          var lb = document.querySelector('label[for="' + el.id.replace(/"/g, '\\"') + '"]');
          if (lb) label = norm(lb.innerText || lb.textContent);
        } catch (e2) {}
      }
      var inDlg = inDialog(el);
      if (inDlg) {
        // 沿 DOM 向上找最外层仍属于弹层的祖先（排除页面根节点），同一弹层只保留一个根
        var dtop = el, dp = el.parentElement, dd = 0;
        while (dp && dp.nodeType === 1 && dd < 20) {
          if (!inDialog(dp) || isPageRoot(dp)) break;
          dtop = dp; dp = dp.parentElement; dd++;
        }
        if (dialogRootSeen.indexOf(dtop) < 0) { dialogRootSeen.push(dtop); dialogRoots.push(dtop); }
      }
      // 弹窗内的小尺寸图标元素（img/svg/i/span/div 等）：纯图标关闭按钮没有文字，也要进快照供坐标/位置判定
      var iconCandidate = inDlg && /^(img|svg|i|em|span|div|a|button)$/.test(tag) && r.width <= 160 && r.height <= 160;
      if (!rawText && !editable && !label && !allClickable && !iconCandidate) continue;
      var inViewport = (r.bottom > 0 && r.right > 0 && r.top < winH && r.left < winW);
      var disabled = (el.disabled === true) || (el.getAttribute('aria-disabled') === 'true');
      var obscuredBy = (inViewport && (editable || rawText.length > 0 || label.length > 0)) ? obscurerOf(el, r) : '';
      var nid = el.__agNodeId;
      if (!nid) { nid = (++window.__agNodeSeq); try { el.__agNodeId = nid; } catch (eId) {} }
      registry[nid] = el;
      nodes.push({
        id: nid,
        text: rawText,
        label: label,
        tag: tag,
        type: (el.getAttribute('type') || ''),
        className: cls,
        role: role,
        checked: el.checked === true,
        inDialog: inDlg,
        clickable: allClickable,
        clipped: inViewport ? isClipped(el, r) : false,
        obscured: obscuredBy !== '',
        obscuredBy: obscuredBy,
        inBar: inBar(el),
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
    // V1.1.1：优先 innerText（视觉行），不可用回退 textContent；多个弹窗根按 DOM 顺序合并
    var dialogText = '';
    for (var di = 0; di < dialogRoots.length; di++) {
      var droot = dialogRoots[di];
      if (!styleVisible(droot)) continue;
      var dtext = '';
      try { dtext = String(droot.innerText || ''); } catch (de) {}
      if (!norm(dtext)) { try { dtext = String(droot.textContent || ''); } catch (de2) {} }
      dtext = normLines(dtext);
      if (dtext) dialogText += (dialogText ? '\n' : '') + dtext;
    }
    return JSON.stringify({
      pageText: pageText,
      dialogText: dialogText,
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

    /**
     * 滚动到页面底部（我的页列表懒加载“退出登录”时用）。
     * 不仅滚动 window/document，还扫描页面内所有可滚动容器（uni-app 的 scroll-view / overflow-y:auto 的 div 等）：
     * 实际站点底部导航固定、内容在内部滚动容器里，只滚 window 不会移动页面，退出登录永远不会进入视口。
     */
    val SCROLL_BOTTOM = """
(function(){
  try {
    var winH = window.innerHeight || 0;
    var moved = 0;
    var de = document.scrollingElement || document.documentElement;
    if (de) {
      try {
        var prevDoc = document.documentElement.style.scrollBehavior || '';
        document.documentElement.style.scrollBehavior = 'auto';
        var beforeWin = window.pageYOffset || de.scrollTop || 0;
        var docH = Math.max(de.scrollHeight || 0, document.body ? document.body.scrollHeight : 0, winH);
        try { window.scrollTo(0, docH); } catch (e) {}
        de.scrollTop = docH;
        if (document.body) document.body.scrollTop = docH;
        var afterWin = window.pageYOffset || de.scrollTop || 0;
        if (afterWin > beforeWin + 1) moved++;
        document.documentElement.style.scrollBehavior = prevDoc;
      } catch (e) {}
    }
    var targets = [];
    var all = document.querySelectorAll('*');
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      var tag = el.tagName ? el.tagName.toLowerCase() : '';
      if (tag === 'html' || tag === 'head' || tag === 'script' || tag === 'style' || tag === 'link' || tag === 'meta') continue;
      try {
        if (el.clientHeight > 0 && el.scrollHeight > el.clientHeight + 4) targets.push(el);
      } catch (e) {}
    }
    for (var j = 0; j < targets.length; j++) {
      var t = targets[j];
      try {
        var before = t.scrollTop;
        var prev = t.style.scrollBehavior || '';
        t.style.scrollBehavior = 'auto';
        t.scrollTop = t.scrollHeight;
        if (t.scrollTop > before + 1) moved++;
        t.dispatchEvent(new Event('scroll', { bubbles: true }));
        t.style.scrollBehavior = prev;
      } catch (e) {}
    }
    try { window.dispatchEvent(new Event('scroll')); } catch (e) {}
    return JSON.stringify({ moved: moved, targets: targets.length });
  } catch (e) { return ''; }
})()
""".trimIndent()

    /** 返回页面纯文本（waitForText 轮询用） */
    val PAGE_TEXT = "(function(){ try { return String((document.body && document.body.innerText) || ''); } catch(e) { return ''; } })()"

    val READY_STATE = "String(document.readyState || '')"

    /**
     * 把指定快照节点用浏览器原生 scrollIntoView 滚到视口中央。
     * 真实站点「我的」页可能是多层嵌套滚动容器，逐个猜 scrollTop 容易漏；直接对“退出登录”节点本身滚动最稳。
     */
    fun buildScrollNodeIntoViewScript(nodeId: Int): String = """
(function(){
  try {
    var el = window.__agNodes ? window.__agNodes[$nodeId] : null;
    if (!el || el.isConnected === false || (el.isConnected === undefined && document.documentElement && !document.documentElement.contains(el))) return JSON.stringify({ ok: false, error: 'STALE_NODE' });
    try { el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' }); }
    catch (e0) {
      try { el.scrollIntoView({ block: 'center', inline: 'center' }); }
      catch (e) { try { el.scrollIntoView(true); } catch (e2) {} }
    }
    return JSON.stringify({ ok: true, y: el.getBoundingClientRect().top });
  } catch (e) { return JSON.stringify({ ok: false, error: String(e) }); }
})()
""".trimIndent()

    /**
     * 把节点滚动到视口中央并返回视口坐标与缩放信息；tapNode 的触摸派发在 Worker 侧用真实 MotionEvent 完成。
     */
    fun buildTapScript(nodeId: Int): String = """
(function(){
  try {
    var el = window.__agNodes ? window.__agNodes[$nodeId] : null;
    if (!el || el.isConnected === false || (el.isConnected === undefined && document.documentElement && !document.documentElement.contains(el))) return JSON.stringify({ ok: false, error: 'STALE_NODE' });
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
    if (!el || el.isConnected === false || (el.isConnected === undefined && document.documentElement && !document.documentElement.contains(el))) return 'STALE_NODE';
    if (typeof el.click === 'function') { el.click(); return 'CLICK_OK'; }
    el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    return 'CLICK_EVENT_OK';
  } catch (e) { return 'ERROR:' + String(e); }
})()
""".trimIndent()

    /**
     * V1.11 DOM 级退出确认弹层兜底：不依赖 SNAPSHOT 的 styleVisible/opacity 过滤，
     * 直接在弹层容器（uni-modal/role=dialog/自定义 modal/popup）内找主确认按钮并 DOM click。
     * 返回 JSON 字符串（ModalConfirmResult）。
     */
    val CLICK_MODAL_CONFIRM = """
(function(){
  try {
    function norm(s){ return String(s || '').replace(/\s+/g, ' ').trim(); }
    function compact(s){ return norm(s).replace(/\s+/g, ''); }
    function tagOf(el){ return (el && el.tagName) ? String(el.tagName).toLowerCase() : ''; }
    function clsOf(el){
      try { return String((el && el.getAttribute && el.getAttribute('class')) || '') + ' ' + String((el && el.id) || ''); } catch(e){ return ''; }
    }
    function inModal(el){
      var cur = el, depth = 0;
      while (cur && cur.nodeType === 1 && depth <= 16) {
        var tg = tagOf(cur);
        var cls = clsOf(cur);
        var role = '';
        var aria = '';
        try { role = String(cur.getAttribute('role') || '').toLowerCase(); } catch(e1){}
        try { aria = String(cur.getAttribute('aria-modal') || '').toLowerCase(); } catch(e2){}
        if (tg === 'uni-modal' || role === 'dialog' || role === 'alertdialog' || aria === 'true') return true;
        if (/(^|[\s_-])(modal|dialog|popup|confirm|alert|overlay|mask)([\s_-]|$)/i.test(cls)) return true;
        cur = cur.parentElement; depth++;
      }
      return false;
    }
    function modalText(){
      var out = [];
      var sels = ['uni-modal', '.uni-modal', '.uni-dialog', '.uni-popup', '.uni-popup__wrapper', '[role="dialog"]', '[aria-modal="true"]'];
      for (var i=0;i<sels.length;i++) {
        var list = [];
        try { list = document.querySelectorAll(sels[i]); } catch(e){ list = []; }
        for (var j=0;j<list.length;j++) {
          var el = list[j];
          if (!el) continue;
          var cs = null;
          try { cs = window.getComputedStyle(el); } catch(e2){}
          if (cs && (cs.display === 'none' || cs.visibility === 'hidden')) continue;
          try { out.push(String(el.textContent || '')); } catch(e3){}
        }
      }
      return compact(out.join(' '));
    }
    function contextOk(){
      var page = compact(document.body ? (document.body.innerText || document.body.textContent || '') : '');
      var modal = modalText();
      var strong = /退出当前帐|退出当前账|退出此帐|退出此账|退出帐号？|退出账号？|是否退出|退出登录吗|退出登陆吗|要退出吗|确定要退出|确认要退出|logoutcurrentaccount|signoutcurrentaccount|log\s*out|sign\s*out/i;
      if (strong.test(modal) || strong.test(page)) return true;
      // 去掉页面背景「退出登录」入口，避免“确定 + 退出登录”拼接成“确定退出”误判无关弹窗
      var pageNoLogout = page.replace(/退出登录/g, '').replace(/退出登陆/g, '');
      if (/确认退出|确定退出/.test(modal) || /确认退出|确定退出/.test(pageNoLogout)) return true;
      var allText = page + ' ' + modal;
      var allLow = allText.toLowerCase();
      var hasLogout = /退出登录|退出登陆|退出帐号|退出账号|退出当前帐|退出当前账/.test(allText);
      var hasCancel = allText.indexOf('取消') >= 0 || allLow.indexOf('cancel') >= 0 || allText.indexOf('關閉') >= 0 || allText.indexOf('关闭') >= 0;
      var hasOk = allText.indexOf('确定') >= 0 || allText.indexOf('確定') >= 0 || allText.indexOf('确认') >= 0 || allText.indexOf('確認') >= 0 || allLow.indexOf('ok') >= 0 || allLow.indexOf('confirm') >= 0;
      // 仅凭页面背景里有「退出登录」+ 任意弹窗的取消/确定会误点无关弹窗（更新提示等）；
      // 结构兜底还要求弹层自身文案带退出/切换/账号语义。
      var modalLogout = /退出|切换|更换帐|更换账|当前帐|当前账|注销登录|log\s*out|sign\s*out|logout|signout/i.test(modal);
      return hasLogout && hasCancel && hasOk && modal.length > 0 && modalLogout;
    }
    if (!contextOk()) {
      return JSON.stringify({found:false, clicked:false, reason:'NOT_LOGOUT_CONFIRM_CONTEXT'});
    }
    var cancelRe = /取消|关闭|關閉|返回|注销|註銷|^否$|^不$|^no$|^nope$|^cancel$|^close$|^back$/i;
    var confirmWords = ['确定','確定','确认','確認','确认退出','確認退出','确定退出','確定退出','好的','好','是','继续','繼續','ok','okay','confirm','yes','退出','退出登录','退出登陆','退出当前账号','退出当前帐号','退出当前帐户','退出当前账户'];
    function normEn(s){ return compact(s).toLowerCase(); }
    var confirmSet = {};
    for (var wi=0; wi<confirmWords.length; wi++) confirmSet[normEn(confirmWords[wi])] = true;
    var all = document.querySelectorAll('body *');
    var cands = [];
    var modalContainerSeen = false;
    for (var ai=0; ai<all.length; ai++) {
      var el = all[ai];
      if (!el || el.nodeType !== 1) continue;
      var tg = tagOf(el);
      if (tg === 'script' || tg === 'style' || tg === 'noscript' || tg === 'meta' || tg === 'link' || tg === 'head') continue;
      if (!inModal(el)) continue;
      modalContainerSeen = true;
      var raw = '';
      try { raw = norm(el.innerText || ''); } catch(e0){}
      if (!raw) { try { raw = norm(el.textContent || ''); } catch(e1){} }
      if (!raw) { try { raw = norm((el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('title'))) || ''); } catch(e2){} }
      if (!raw || raw.length > 24) continue;
      // 只保留最深层文本节点，避免按钮容器和内部 span 重复
      var childSame = false;
      for (var ci=0; ci<el.children.length; ci++) {
        var ct = '';
        try { ct = norm(el.children[ci].innerText || el.children[ci].textContent || ''); } catch(e3){}
        if (ct === raw) { childSame = true; break; }
      }
      if (childSame) continue;
      var cls = '';
      try { cls = String((el.getAttribute && el.getAttribute('class')) || ''); } catch(e4){}
      var idStr = '';
      try { idStr = String(el.id || ''); } catch(e5){}
      var clsLow = (cls + ' ' + idStr + ' ' + tg).toLowerCase();
      var roleLow = '';
      try { roleLow = String((el.getAttribute && el.getAttribute('role')) || '').toLowerCase(); } catch(e6){}
      var pointer = false;
      try { pointer = (window.getComputedStyle(el).cursor === 'pointer'); } catch(e7){}
      var isBtn = (tg === 'button' || tg === 'a' || tg === 'uni-button') || roleLow === 'button' ||
        /(^|[\s_-])(btn|button|primary|confirm)([\s_-]|$)/i.test(clsLow) ||
        typeof el.onclick === 'function' || pointer;
      var compactRaw = compact(raw);
      var t = normEn(raw);
      var isCancel = cancelRe.test(compactRaw) || cancelRe.test(t);
      var isConfirm = !!confirmSet[t];
      var primary = /primary|confirm|sure|right/.test(clsLow) && !/default|cancel|close/.test(clsLow);
      // 弹层内普通标题/说明（非按钮、非确认词、非主按钮）不作为候选
      if (!isBtn && !isConfirm && !primary) continue;
      if (isCancel) continue;
      var r = null;
      try { r = el.getBoundingClientRect(); } catch(e8){}
      if (!r || r.width <= 0 || r.height <= 0) continue;
      var sc = 0;
      if (isConfirm) sc += 40;
      if (primary) sc += 30;
      if (isBtn) sc += 10;
      try {
        var p = el.parentElement;
        if (p) {
          var ps = clsOf(p).toLowerCase();
          if (/footer|ft|actions|btns|buttons|btn-group/.test(ps)) sc += 5;
        }
      } catch(e9){}
      cands.push({el:el, text:raw, tag:tg, cls:cls, rect:r, score:sc});
    }
    if (!cands.length) {
      return JSON.stringify({found: modalContainerSeen, clicked:false, reason: modalContainerSeen ? 'MODAL_BUTTONS_NOT_FOUND' : 'NO_MODAL_CONTAINER'});
    }
    cands.sort(function(a,b){
      if (b.score !== a.score) return b.score - a.score;
      var ay = a.rect.top + a.rect.height / 2, by = b.rect.top + b.rect.height / 2;
      if (Math.abs(by - ay) > 1) return by - ay;
      var ax = a.rect.left + a.rect.width / 2, bx = b.rect.left + b.rect.width / 2;
      if (Math.abs(bx - ax) > 1) return bx - ax;
      return 0;
    });
    var best = cands[0];
    var summary = [];
    for (var mi=0; mi<cands.length && mi<12; mi++) {
      var c = cands[mi];
      summary.push(c.text + '|' + c.tag + '|' + String(c.cls).slice(0,36) + '|score=' + c.score +
        '|rect=' + Math.round(c.rect.left) + ',' + Math.round(c.rect.top) + ',' + Math.round(c.rect.width) + 'x' + Math.round(c.rect.height));
    }
    var clicked = false;
    try {
      if (typeof best.el.click === 'function') { best.el.click(); clicked = true; }
    } catch(e10){}
    if (!clicked) {
      try {
        var ev = document.createEvent('MouseEvents');
        ev.initEvent('click', true, true);
        best.el.dispatchEvent(ev);
        clicked = true;
      } catch(e11){}
    }
    var cont = '';
    try {
      var cur = best.el.parentElement, d = 0;
      while (cur && cur.nodeType === 1 && d <= 16) {
        var cc = (clsOf(cur) + ' ' + tagOf(cur)).toLowerCase();
        if (/uni-modal|modal|dialog|popup|confirm/.test(cc)) {
          cont = (tagOf(cur) + '.' + String((cur.getAttribute && cur.getAttribute('class')) || '').split(/\s+/).slice(0,2).join('.')).slice(0,80);
          break;
        }
        cur = cur.parentElement; d++;
      }
    } catch(e12){}
    return JSON.stringify({
      found: true,
      clicked: clicked,
      text: best.text,
      tag: best.tag,
      className: best.cls,
      container: cont,
      rect: {x: best.rect.left, y: best.rect.top, width: best.rect.width, height: best.rect.height},
      candidates: summary,
      reason: clicked ? 'DOM_CLICKED' : 'CLICK_FAILED'
    });
  } catch(e) {
    return JSON.stringify({found:false, clicked:false, reason:'JS_ERROR:' + String(e)});
  }
})()
""".trimIndent()

    /** 聚焦并写入输入框（原生 setter + input/change 事件，兼容 Vue/React 受控组件） */
    fun buildTypeScript(nodeId: Int, jsonValueLiteral: String): String = """
(function(){
  try {
    var el = window.__agNodes ? window.__agNodes[$nodeId] : null;
    if (!el || el.isConnected === false || (el.isConnected === undefined && document.documentElement && !document.documentElement.contains(el))) return 'STALE_NODE';
    var value = $jsonValueLiteral;
    el.scrollIntoView({ block: 'center', inline: 'center' });
    try { el.focus(); } catch (e) {}
    var proto = (el.tagName === 'TEXTAREA') ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) { desc.set.call(el, value); } else { el.value = value; }
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    if (String(el.value) !== String(value)) return 'TYPE_MISMATCH';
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

    /**
     * V1.013：删除指定 localStorage / sessionStorage 键并逐个回读验证。
     * 返回 JSON 字符串：{ok, stillLocal, stillSession, reason}；调用方解析成 StorageCleanupResult。
     */
    fun buildClearStorageScript(localStorageKeys: List<String>, sessionStorageKeys: List<String>): String {
        fun jsArray(keys: List<String>): String =
            keys.joinToString(",", "[", "]") { jsonStringLiteral(it) }
        return """
(function(){
  var localKeys = ${jsArray(localStorageKeys)};
  var sessionKeys = ${jsArray(sessionStorageKeys)};
  var stillLocal = [];
  var stillSession = [];
  var errors = [];
  function removeKeys(storage, name, keys, still) {
    if (!keys || keys.length === 0) return;
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      try { storage.removeItem(k); } catch (e) { errors.push(name + '.remove:' + String(e)); }
      try { if (storage.getItem(k) !== null) still.push(k); } catch (e) { errors.push(name + '.read:' + String(e)); still.push(k); }
    }
  }
  try { removeKeys(localStorage, 'localStorage', localKeys, stillLocal); }
  catch (e) { errors.push('localStorage:' + String(e)); for (var i = 0; i < localKeys.length; i++) stillLocal.push(localKeys[i]); }
  try { removeKeys(sessionStorage, 'sessionStorage', sessionKeys, stillSession); }
  catch (e) { errors.push('sessionStorage:' + String(e)); for (var j = 0; j < sessionKeys.length; j++) stillSession.push(sessionKeys[j]); }
  return JSON.stringify({
    ok: stillLocal.length === 0 && stillSession.length === 0 && errors.length === 0,
    stillLocal: stillLocal,
    stillSession: stillSession,
    reason: errors.join(';')
  });
})()
""".trimIndent()
    }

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