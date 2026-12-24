package com.qyl.accountgrabber.web

/** v1.1.0 每日任务专用桥脚本：固定模板 + 规则选择器/路由/存储键/API 白名单，不接受任意 JS。 */
object DailyBridgeScripts {
    private fun js(value: String) = DomScripts.jsonStringLiteral(value)
    private fun nullableJs(value: String?): String = if (value == null) "null" else js(value)

    /** 同源 bootstrap 文档：只写固定 guest 标记并清账号级本地状态 */
    fun bootstrapHtml(): String = """
        <!doctype html><html><head><meta charset="utf-8"><title>DAILY_GUEST_BOOTSTRAP</title></head><body>
        <script>
        (function(){
          try {
            localStorage.setItem('isGuest', '{"type":"number","data":1}');
            localStorage.removeItem('userInfo');
            localStorage.removeItem('memberSession');
            localStorage.removeItem('task1');
            localStorage.removeItem('favList');
            localStorage.removeItem('praiseList');
            sessionStorage.setItem('announcement:home', '1');
            document.title = 'DAILY_GUEST_BOOTSTRAP_OK';
          } catch (e) {
            document.title = 'DAILY_GUEST_BOOTSTRAP_ERR:' + e;
          }
        })();
        </script>
        </body></html>
    """.trimIndent()

    fun readStorageScript(scope: String, keys: List<String>): String {
        val keyArr = keys.joinToString(",", "[", "]") { js(it) }
        val storeExpr = if (scope == "session") "sessionStorage" else "localStorage"
        return """
            (function(){
              try {
                var keys = $keyArr, st = window.$storeExpr, out = {};
                for (var i = 0; i < keys.length; i++) out[keys[i]] = st.getItem(keys[i]);
                return JSON.stringify({ok:true, json:JSON.stringify(out)});
              } catch (e) { return JSON.stringify({ok:false, json:'{}', reason:String(e && e.message || e)}); }
            })()
        """.trimIndent()
    }

    private fun visibleFilterFn(): String = """
        function(el){
          if (!el) return false;
          var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
          if (cs && (cs.display === 'none' || cs.visibility === 'hidden')) return false;
          var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
          return !r || (r.width > 0 && r.height > 0);
        }
    """.trimIndent()

    private fun normTextFn(): String = """
        function(el){
          return ((el && (el.innerText || el.textContent)) || '').replace(/\s+/g, ' ').trim();
        }
    """.trimIndent()

    fun queryScript(selector: String, textEquals: String?, nth: Int): String = """
        (function(){
          try {
            var all = Array.prototype.slice.call(document.querySelectorAll(${js(selector)}));
            var vis = ${visibleFilterFn()};
            var norm = ${normTextFn()};
            var te = ${nullableJs(textEquals)};
            var list = all.filter(function(el){
              if (!vis(el)) return false;
              return te === null ? true : norm(el) === te;
            });
            var el = list[${nth.coerceAtLeast(0)}] || null;
            return JSON.stringify({
              ok:true,
              found:!!el,
              count:list.length,
              text:el ? norm(el).slice(0, 300) : '',
              value:el ? ((el.getAttribute && (el.getAttribute('data-id') || el.id)) || '') : '',
              url:location.href
            });
          } catch (e) { return JSON.stringify({ok:false, found:false, reason:String(e && e.message || e), url:location.href}); }
        })()
    """.trimIndent()

    fun clickScript(selector: String, textEquals: String?, nth: Int, all: Boolean): String = """
        (function(){
          try {
            var allNodes = Array.prototype.slice.call(document.querySelectorAll(${js(selector)}));
            var vis = ${visibleFilterFn()};
            var norm = ${normTextFn()};
            var te = ${nullableJs(textEquals)};
            var list = allNodes.filter(function(el){
              if (!vis(el)) return false;
              return te === null ? true : norm(el) === te;
            });
            var clicked = 0;
            if (${if (all) "true" else "false"}) {
              for (var i = 0; i < list.length; i++) {
                try { list[i].click(); clicked++; } catch (e) {}
              }
            } else {
              var el = list[${nth.coerceAtLeast(0)}] || null;
              if (el) { el.click(); clicked = 1; }
            }
            var first = list[0] || null;
            return JSON.stringify({
              ok:true,
              found:list.length > 0,
              clicked:clicked,
              count:list.length,
              text:first ? norm(first).slice(0, 300) : '',
              value:(first && first.getAttribute && (first.getAttribute('data-id') || first.id)) || '',
              url:location.href
            });
          } catch (e) { return JSON.stringify({ok:false, found:false, clicked:0, reason:String(e && e.message || e), url:location.href}); }
        })()
    """.trimIndent()

    /** uni.navigateTo（离开书架页必须）或 uni.switchTab */
    fun navigateScript(route: String, switchTab: Boolean): String = """
        (function(){
          try {
            if (typeof uni === 'undefined') return 'NO_UNI';
            if (${if (switchTab) "true" else "false"}) {
              uni.switchTab({url:${js(route)}});
            } else {
              uni.navigateTo({url:${js(route)}});
            }
            return 'NAV_OK';
          } catch (e) { return 'NAV_ERR:' + String(e && e.message || e); }
        })()
    """.trimIndent()

    /**
     * 页面上下文 $httpRequest 调用：不直接返回 Promise，而是把结果写到 window.__agDailyApi 供主进程轮询。
     * 端点由调用方从 rules.daily 白名单传入。
     */
    fun apiKickoffScript(endpoint: String, dataJson: String): String = """
        (function(){
          try {
            window.__agDailyApi = {done:false, ok:false, raw:'', error:''};
            var pages = (typeof getCurrentPages === 'function') ? getCurrentPages() : [];
            var fn = null, vm = null;
            for (var i = pages.length - 1; i >= 0; i--) {
              var p = pages[i] || {};
              var cand = p.${'$'}vm || p.vm || p;
              if (cand && typeof cand.${'$'}httpRequest === 'function') { vm = cand; fn = cand.${'$'}httpRequest; break; }
            }
            if (!fn) {
              window.__agDailyApi = {done:true, ok:false, raw:'', error:'NO_HTTP_REQUEST'};
              return 'DONE';
            }
            var data = JSON.parse(${js(dataJson)});
            Promise.resolve(fn.call(vm, {url:${js(endpoint)}, data:data}, false)).then(function(res){
              var raw = '';
              try { raw = JSON.stringify(res); } catch (e) { raw = String(res); }
              window.__agDailyApi = {done:true, ok:true, raw:raw, error:''};
            }).catch(function(err){
              window.__agDailyApi = {done:true, ok:false, raw:'', error:String(err && err.message || err)};
            });
            return 'STARTED';
          } catch (e) {
            try { window.__agDailyApi = {done:true, ok:false, raw:'', error:String(e && e.message || e)}; } catch (_) {}
            return 'ERR:' + String(e && e.message || e);
          }
        })()
    """.trimIndent()

    fun apiPollScript(): String =
        "(function(){var r=window.__agDailyApi; if(!r) return ''; if(!r.done) return 'PENDING'; return JSON.stringify({ok:r.ok,raw:r.raw||'',error:r.error||''});})()"
}