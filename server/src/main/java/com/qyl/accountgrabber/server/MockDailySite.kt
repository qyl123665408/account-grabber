package com.qyl.accountgrabber.server

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * v1.1.0 Mock 每日任务站点（/mock/daily/）：
 * - 无 isGuest 且无 userInfo：boot 自动注册并记录 regUser（供测试断言不会误触发）
 * - isGuest=1：不自动注册，展示登录入口；预置账号 daily001/DailyPass1、daily002/DailyPass2
 * - 单页 hash 路由（v1.1.2 对齐真实站点）：
 *   首页 /pages/index/index（游客无登录入口）/ 用户中心 tab /pages/user/index（游客「请登录」、登录后底部「退出登录」）
 *   / 独立登录页 /pages/extents/login（无 label、type=password）/ 书架 /pages/my/index（非 tab、无退出登录）
 *   / 详情 / 阅读 / 任务中心；选择器与实测结构一致
 * - 任务进度只存 localStorage.task1；领奖/签到/书架同步走 /mock/daily/api
 */
class MockDailySite {
    data class DailySession(
        val id: String,
        var loggedIn: Boolean = false,
        var account: String = "",
        var autoRegistered: Boolean = false,
        var sign: Boolean = false,
        var favData: String = "[]",
        val claimed: MutableSet<Int> = mutableSetOf(),
    )

    private val accounts = linkedMapOf("daily001" to "DailyPass1", "daily002" to "DailyPass2")
    private val sessions = ConcurrentHashMap<String, DailySession>()
    private val autoSeq = AtomicInteger(0)

    @Volatile var regUserCount: Int = 0

    @Synchronized
    fun reset() {
        sessions.clear()
        autoSeq.set(0)
        regUserCount = 0
    }

    private fun sidOf(session: IHTTPSession): Pair<String, Boolean> {
        val cookie = session.headers["cookie"] ?: ""
        val m = Regex("daily_sid=([A-Za-z0-9-]+)").find(cookie)
        if (m != null) return m.groupValues[1] to false
        return UUID.randomUUID().toString() to true
    }

    private fun ensureSession(session: IHTTPSession): Pair<DailySession, Boolean> {
        val (sid, isNew) = sidOf(session)
        val s = sessions[sid] ?: DailySession(sid).also { sessions[sid] = it }
        return s to isNew
    }

    private fun jsonResponse(content: String, sid: String?, newCookie: Boolean = false): Response {
        val r = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", content)
        if (sid != null && newCookie) r.addHeader("Set-Cookie", "daily_sid=$sid; Path=/mock")
        return r
    }

    private fun htmlResponse(content: String, sid: String?, newCookie: Boolean = false): Response {
        val r = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", content)
        if (sid != null && newCookie) r.addHeader("Set-Cookie", "daily_sid=$sid; Path=/mock")
        return r
    }

    private fun param(session: IHTTPSession, key: String): String? =
        session.parameters[key]?.firstOrNull() ?: session.parameters["postData"]?.firstOrNull()

    private fun bodyJson(rawBody: String): Map<String, String> {
        return try {
            if (!rawBody.trim().startsWith("{")) return emptyMap()
            val el = kotlinx.serialization.json.Json.parseToJsonElement(rawBody)
            val obj = el as? kotlinx.serialization.json.JsonObject ?: return emptyMap()
            obj.mapValues { (_, v) ->
                val prim = v as? kotlinx.serialization.json.JsonPrimitive
                prim?.content ?: v.toString()
            }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun handle(session: IHTTPSession, uri: String, method: Method): Response? {
        val files = HashMap<String, String>()
        if (method == Method.POST) {
            try {
                session.parseBody(files)
            } catch (_: Throwable) {
            }
        }
        val rawBody = files["postData"].orEmpty()
        val (s, isNew) = ensureSession(session)
        return when {
            uri == "/mock/daily/control" -> handleControl(session)
            uri == "/mock/daily/api" -> handleApi(session, s, rawBody)
            uri == "/mock/daily" || uri == "/mock/daily/" -> htmlResponse(PAGE_HTML, s.id, isNew)
            else -> if (uri.startsWith("/mock/daily/")) htmlResponse(PAGE_HTML, s.id, isNew) else null
        }
    }

    private fun handleControl(session: IHTTPSession): Response {
        val q = session.parameters
        if (q["reset"]?.firstOrNull() == "1") reset()
        val action = q["summary"]?.firstOrNull()
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"regUserCount\":").append(regUserCount).append(",")
        sb.append("\"accounts\":[").append(accounts.keys.joinToString(",") { "\"$it\"" }).append("],")
        sb.append("\"sessions\":[")
        sb.append(sessions.values.joinToString(",") { s ->
            "{\"id\":\"${s.id}\",\"loggedIn\":${s.loggedIn},\"account\":\"${s.account}\",\"auto\":${s.autoRegistered},\"sign\":${s.sign},\"favData\":${jsonEscape(s.favData)},\"claimed\":[${s.claimed.joinToString(",")}]}"
        })
        sb.append("],\"summaryAction\":\"${action.orEmpty()}\"}")
        return jsonResponse(sb.toString(), null)
    }

    private fun jsonEscape(v: String): String =
        "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun handleApi(session: IHTTPSession, s: DailySession, rawBody: String): Response {
        val q = session.parameters
        val action = q["action"]?.firstOrNull().orEmpty()
        val body = bodyJson(rawBody)
        fun p(k: String): String = body[k] ?: q[k]?.firstOrNull().orEmpty()
        return when (action) {
            "boot" -> {
                val hasLocalUser = p("hasLocalUser") == "1"
                val hasGuest = p("hasGuest") == "1"
                if (!hasLocalUser && !hasGuest) {
                    val n = autoSeq.incrementAndGet()
                    regUserCount++
                    s.loggedIn = true
                    s.autoRegistered = true
                    s.account = "mock_auto_%03d".format(n)
                    jsonResponse("{\"code\":0,\"autoRegistered\":true,\"account\":\"${s.account}\"}", s.id, false)
                } else {
                    jsonResponse("{\"code\":0,\"autoRegistered\":false,\"account\":\"\"}", s.id, false)
                }
            }
            "userinfo" -> {
                if (!s.loggedIn) jsonResponse("{\"code\":401,\"message\":\"未登录\"}", s.id, false)
                else jsonResponse(
                    "{\"code\":0,\"result\":{\"id\":\"uid_${s.account}\",\"account\":\"${s.account}\",\"sign\":${s.sign}," +
                        "\"balance\":0,\"fav\":{\"favData\":${jsonEscape(s.favData)}}}}",
                    s.id,
                    false,
                )
            }
            "sign" -> {
                if (!s.loggedIn) jsonResponse("{\"code\":401,\"message\":\"未登录\"}", s.id, false)
                else {
                    val first = !s.sign
                    s.sign = true
                    jsonResponse("{\"code\":0,\"result\":{\"signSort\":1,\"isSign\":$first,\"giveCoin\":${if (first) 50 else 0}}}", s.id, false)
                }
            }
            "tasklist" -> {
                if (!s.loggedIn) jsonResponse("{\"code\":401,\"message\":\"未登录\"}", s.id, false)
                else {
                    val result = listOf(1 to 30, 2 to 3, 4 to 3, 6 to 3).joinToString(",") { (no, trigger) ->
                        val ext = if (no == 1) 0 else if (s.claimed.contains(no)) 1 else 0
                        "{\"taskNo\":$no,\"taskType\":1,\"triggerValue\":$trigger,\"giveCoin\":${if (no == 2) 50 else 30},\"ext\":$ext}"
                    }
                    jsonResponse("{\"code\":0,\"result\":[$result]}", s.id, false)
                }
            }
            "claim" -> {
                if (!s.loggedIn) jsonResponse("{\"code\":401,\"message\":\"未登录\"}", s.id, false)
                else {
                    val no = p("taskNo").toIntOrNull() ?: 0
                    if (no !in listOf(2, 4, 6)) jsonResponse("{\"code\":400,\"message\":\"无效任务\"}", s.id, false)
                    else {
                        val first = s.claimed.add(no)
                        jsonResponse("{\"code\":0,\"result\":{\"giveCoin\":${if (first) (if (no == 2) 50 else 30) else 0}}}", s.id, false)
                    }
                }
            }
            "fav" -> {
                if (!s.loggedIn) jsonResponse("{\"code\":401,\"message\":\"未登录\"}", s.id, false)
                else {
                    val msg = p("msg")
                    if (msg.isNotEmpty()) s.favData = msg
                    jsonResponse("{\"code\":0,\"result\":{\"ok\":true}}", s.id, false)
                }
            }
            "login" -> {
                val u = p("username").trim()
                val pw = p("password")
                if (u.isNotEmpty() && accounts[u] != null && accounts[u] == pw) {
                    s.loggedIn = true
                    s.account = u
                    s.autoRegistered = false
                    s.favData = "[]"
                    s.claimed.clear()
                    s.sign = false
                    jsonResponse("{\"code\":0,\"result\":{\"account\":\"$u\"}}", s.id, false)
                } else {
                    jsonResponse("{\"code\":1,\"message\":\"账号或密码错误\"}", s.id, false)
                }
            }
            "logout" -> {
                s.loggedIn = false
                s.account = ""
                jsonResponse("{\"code\":0,\"result\":{\"ok\":true}}", s.id, false)
                // 保留 favData 供测试查看清理结果，不随退出重置
            }
            else -> jsonResponse("{\"code\":404,\"message\":\"unknown action\"}", s.id, false)
        }
    }

    companion object {
        internal val PAGE_HTML: String = """
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Mock 每日任务</title>
<style>
body{font-family:sans-serif;margin:0;padding:0 0 64px;background:#f6f6f6;color:#222}
.header{background:#e8382f;color:#fff;padding:14px 16px;font-size:18px;font-weight:bold}
.card{background:#fff;margin:10px;padding:14px;border-radius:8px}
.mh-item{display:inline-block;width:30%;vertical-align:top;background:#fff;margin:1%;padding:10px;box-sizing:border-box;border:1px solid #eee;border-radius:8px;cursor:pointer}
.cover{height:80px;background:#ffd400;border-radius:6px;margin-bottom:8px}
button{display:block;width:100%;padding:12px;margin:8px 0;border:none;border-radius:8px;background:#e8382f;color:#fff;font-size:16px}
.v-btn{background:#ff9800}.v-btn-dis{background:#aaa}.m-btn2{background:#e8382f}
.b-mask{display:inline-block;background:#4caf50;color:#fff;padding:4px 10px;border-radius:10px;font-size:12px}
.t-m-list-view-item{background:#fff;margin:10px;padding:12px;border:1px solid #eee;border-radius:8px}
.l-v-i-r-btn-give{display:inline-block;width:auto;padding:6px 14px;background:#4caf50;border-radius:14px;font-size:14px;margin:0}
.tabbar{position:fixed;left:0;right:0;bottom:0;height:54px;background:#fff;border-top:1px solid #eee;display:flex}
.tabbar a{flex:1;text-align:center;padding-top:17px;color:#666;text-decoration:none;font-size:14px}
.spacer{height:900px}
.close-btn{display:inline-block;width:auto;padding:6px 12px;background:#e8382f;color:#fff;border-radius:12px;font-size:13px;margin-left:8px}
.login-out-btn{background:#e8382f;color:#fff;border:none;border-radius:8px}
.m-c-menu{display:flex;justify-content:space-between;align-items:center;padding:8px 12px;color:#e8382f}
.m-c-m-l{color:#333}
.m-c-m-r{cursor:pointer;padding:6px 10px;color:#e8382f}
.m-c-menu .edit-btn{cursor:pointer;padding:6px 10px}
input{display:block;width:100%;box-sizing:border-box;padding:10px;margin:4px 0 12px;font-size:16px}
.err{color:#d33;margin:8px 0}
</style></head><body>
<div id="app"></div>
<script>
var DAILY_ACCOUNTS = ['daily001','daily002'];
function wrap(data){ return JSON.stringify({type:'object', data:data}); }
function unwrap(raw){ try { var v=JSON.parse(raw); if(v && typeof v==='object' && 'type' in v && 'data' in v) return v.data; return v; } catch(e){ return null; } }
function localGetObj(k){ return unwrap(localStorage.getItem(k)); }
function localSetObj(k,v){ localStorage.setItem(k, wrap(v)); }
function api(action, data, cb){
  fetch('/mock/daily/api?action='+action,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data||{})})
    .then(function(r){return r.json();}).then(function(j){ if(cb) cb(j); }).catch(function(e){ if(cb) cb({code:-1,message:String(e)}); });
}
function today(){ var d=new Date(); return d.getFullYear()+'-'+('0'+(d.getMonth()+1)).slice(-2)+'-'+('0'+d.getDate()).slice(-2); }
var TASK_CONFIG = {1:30, 2:3, 4:3, 6:3};
function getTask1(){ var d=localGetObj('task1'); if(!d || d.time!==today()) return {time:today(), list:[]}; return d; }
function taskCount(t){ var s=getTask1(); for(var i=0;i<s.list.length;i++){ if(s.list[i].taskNo===t) return s.list[i].num; } return 0; }
function taskFinish(t){
  var cap=TASK_CONFIG[t]||0; if(!cap) return;
  var s=getTask1(); var found=false;
  for(var i=0;i<s.list.length;i++){ if(s.list[i].taskNo===t){ if(s.list[i].num<cap) s.list[i].num++; found=true; break; } }
  if(!found){ if(1<=cap) s.list.push({taskNo:t,num:1}); }
  localSetObj('task1', s);
}
function favList(){ var a=localGetObj('favList'); return Array.isArray(a)?a:[]; }
function praiseList(){ var a=localGetObj('praiseList'); return Array.isArray(a)?a:[]; }
function saveFav(a){ localSetObj('favList', a); }
function savePraise(a){ localSetObj('praiseList', a); }
function parseHash(){
  var h=(location.hash||'#/pages/index/index').replace(/^#/,'');
  var q={}; var parts=h.split('?'); var path=parts[0]||'/pages/index/index';
  if(parts[1]){ parts[1].split('&').forEach(function(kv){ var p=kv.split('='); q[decodeURIComponent(p[0])]=decodeURIComponent(p[1]||''); }); }
  return {path:path, q:q};
}
function go(url){ location.hash = '#'+url; }
window.uni = {
  navigateTo: function(o){ go(o.url); },
  switchTab: function(o){ go(o.url); },
  navigateBack: function(){ if(history.length>1) history.back(); }
};
window.__vm = {
  ${'$'}httpRequest: function(opts){
    var parts=(opts.url||'').split('/'); var ep=parts[parts.length-1];
    var map={getUserInfo:'userinfo', getTaskList:'tasklist', checkSign:'sign', updateUserFav:'fav'};
    var act=map[ep]||ep;
    return apiPromise(act, opts.data||{});
  }
};
window.getCurrentPages = function(){ return [{ ${'$'}vm: window.__vm }]; };
function apiPromise(action, data){
  return fetch('/mock/daily/api?action='+action,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data||{})}).then(function(r){return r.json();});
}
function getUserInfo(){ return localGetObj('userInfo'); }
function show(html){ document.getElementById('app').innerHTML = html; }
function tabbar(){
  return '<nav class="tabbar"><a onclick="uni.switchTab({url:\'/pages/index/index\'})">首页</a><a onclick="uni.switchTab({url:\'/pages/user/index\'})">我的</a></nav>';
}
function goLoginPage(){ go('/pages/extents/login'); }

function doLogin(){
  var u=document.getElementById('loginUser').value || '';
  var p=document.getElementById('loginPwd').value || '';
  api('login',{username:u,password:p},function(j){
    if(j && j.code===0){
      localStorage.setItem('userInfo', wrap({account:j.result.account, id:'uid_'+j.result.account}));
      localStorage.setItem('memberSession', wrap({session:'ok'}));
      // 真实站点登录后不会把游客标记删掉；退出登录也不删 isGuest（每日任务安全红线）
      // 登录成功回到 tab 用户中心（真实站点行为），而不是书架页
      uni.switchTab({url:'/pages/user/index'});
    } else {
      var e=document.getElementById('loginErr'); if(e) e.innerText=(j&&j.message)||'登录失败';
    }
  });
}
function doLogout(){
  api('logout',{},function(){
    localStorage.removeItem('userInfo');
    localStorage.removeItem('memberSession');
    shelfStartLen=-1; shelfEditing=false;
    // 真实站点退出后回游客态 tab 用户中心（显示「请登录」）。
    // 当前已在用户中心时 go(相同 hash) 不触发 hashchange，必须主动 render()，
    // 否则页面仍留着旧 DOM 的「退出登录」，自动化会误判未退出并反复点击。
    if(parseHash().path==='/pages/user/index'){
      render();
    } else {
      uni.switchTab({url:'/pages/user/index'});
    }
  });
}
function renderTask(rows, user){
  var signed = user && user.result && user.result.sign;
  var html='<div class="header">任务中心</div>';
  html+='<div class="card">'+(signed?'<span class="b-mask">已签到</span>':'<span>未签到</span>')+' <span>本周累计签到1天</span></div>';
  var names={1:'观看漫画30分钟',2:'阅读3本漫画',4:'点赞3次',6:'收藏3本漫画'};
  (rows.result||[]).forEach(function(t){
    var no=t.taskNo; var cnt=(no===1?taskCount(1):taskCount(no)); var trig=t.triggerValue||TASK_CONFIG[no]||3;
    if(cnt>trig) cnt=trig;
    html+='<div class="t-m-list-view-item"><span>'+names[no]+'</span> <span>+'+t.giveCoin+'</span> <span>'+cnt+'/'+trig+'</span> ';
    if(t.ext===1) html+='<span>已领取</span>';
    else if(no===2||no===4||no===6) {
      if(cnt>=trig) html+='<button class="l-v-i-r-btn-give" onclick="claimReward('+no+')">领取</button>';
      else html+='<span>去完成</span>';
    } else html+='<span>去完成</span>';
    html+='</div>';
  });
  html+='<div class="header" style="font-size:14px;margin-top:10px">每日任务</div>'+tabbar();
  show(html);
}
function claimReward(no){
  api('claim',{taskNo:no},function(){ loadTaskCenter(); });
}
function loadTaskCenter(){
  show('<div class="card">任务中心加载中...</div>');
  api('sign',{},function(){
    api('tasklist',{},function(rows){
      api('userinfo',{},function(user){ renderTask(rows, user); });
    });
  });
}
var shelfStartLen = -1;
var shelfEditing = false;
function render(){
  var r=parseHash(); var path=r.path; var user=getUserInfo();
  if(path==='/pages/extents/login'){
    // 真实站点登录页：无可见 label，只有 placeholder + type=password
    show('<div class="header">登录</div><div class="card"><div id="loginErr" class="err"></div>'+
      '<input id="loginUser" name="username" type="text" placeholder="请输入帐号 / 手机号" autocomplete="off">'+
      '<input id="loginPwd" name="password" type="password" placeholder="请输入密码">'+
      '<button onclick="doLogin()">登录</button><a onclick="uni.switchTab({url:\'/pages/index/index\'})">返回首页</a></div>');
    return;
  }
  if(path==='/pages/index/index'){
    if(!user){
      // 真实站点首页游客态没有登录入口/表单：只展示内容，不提供登录捷径，
      // 避免掩盖「每日任务必须先进登录页/用户中心」的路由要求
      var guestHtml='<div class="header">首页</div><div>';
      ['c1','c2','c3','c4'].forEach(function(id,i){
        guestHtml+='<div class="mh-item"><div class="cover"></div><div>漫画 '+(i+1)+'</div></div>';
      });
      guestHtml+='</div>'+tabbar(); show(guestHtml); return;
    }
    var html='<div class="header">首页 '+user.account+'</div><div>';
    ['c1','c2','c3','c4'].forEach(function(id,i){
      html+='<div class="mh-item" data-id="'+id+'" onclick="go(\'/pages/comic/info?id='+id+'\')"><div class="cover"></div><div>漫画 '+(i+1)+'</div></div>';
    });
    html+='</div>'+tabbar(); show(html); return;
  }
  if(path==='/pages/comic/info'){
    var id=r.q.id||'c1'; var fav=favList(); var praised=praiseList();
    var isFav=fav.indexOf(id)>=0; var isPraised=praised.indexOf(id)>=0;
    show('<div class="header">漫画详情 '+id+'</div><div class="card"><h2>漫画 '+id+'</h2>'+
      '<button class="m-btn'+(isFav?' m-btn-act':'')+'" onclick="doFav()">'+(isFav?'已收藏':'加入书架')+'</button>'+
      (isPraised?'<button class="v-btn-dis" disabled>已点赞</button>':'<button class="v-btn" onclick="doLike()">点赞</button>')+
      '<button class="m-btn2" onclick="doRead()">立即阅读</button></div>'+tabbar());
    return;
  }
  if(path==='/pages/comic/content'){
    var key=location.hash;
    if(window.__lastContentKey!==key){ window.__lastContentKey=key; taskFinish(2); }
    show('<div class="header">阅读</div><div class="card"><h2>章节内容</h2><p>正在阅读 '+ (r.q.id||'') +'</p></div>'+tabbar());
    return;
  }
  if(path==='/pages/extents/task'){ loadTaskCenter(); return; }
  if(path==='/pages/user/index'){
    if(!user){
      // tab「我的」用户中心游客态：顶部「请登录」入口（AuthFlow.login 回退时点击进入独立登录页）
      show('<div class="header">帐号</div><div class="card"><p>请登录后同步书架与任务进度</p>'+
        '<button onclick="go(\'/pages/extents/login\')">请登录</button></div>'+tabbar());
      return;
    }
    // 登录后：用户中心底部是页面级「退出登录」，系统设置/更换帐号不在每日退出路径里
    show('<div class="header">帐号</div><div class="card"><p>账号：'+user.account+'</p><p>密码：******</p></div>'+
      '<div class="card"><a onclick="uni.navigateTo({url:\'/pages/my/index\'})">我的漫画 ›</a></div>'+
      '<div class="spacer"></div><div class="card"><button class="login-out-btn" onclick="doLogout()">退出登录</button></div>'+tabbar());
    return;
  }
  if(path==='/pages/my/index'){
    if(!user){
      // 非 tab 书架页（/pages/my/index）：没有底部导航，也没有退出登录入口
      show('<div class="header">我的漫画</div><div class="card"><p>暂无书架内容</p></div>');
      return;
    }
    if(shelfStartLen<0) shelfStartLen=favList().length;
    var fav=favList();
    var listHtml='';
    fav.forEach(function(id){
      listHtml+='<div class="shelf-row">'+id+(shelfEditing?'<button class="close-btn" onclick="removeShelf(\''+id+'\')">×</button>':'')+'</div>';
    });
    if(!fav.length) listHtml='<p>书架为空</p>';
    // 对齐真实站点：外层 .m-c-menu 不绑定点击；「编辑」在右侧 .m-c-m-r 上，编辑态为“清空/完成”两个 .edit-btn
    show('<div class="header">我的漫画</div>'+
      '<div class="card"><div class="m-c-menu"><div class="m-c-m-l">我的书架 ('+fav.length+')</div>'+
      (shelfEditing
        ? '<div class="m-c-m-r"><span class="edit-btn edit-clear" onclick="clearShelf()">清空</span><span class="edit-btn" onclick="toggleShelfEdit()">完成</span></div>'
        : '<div class="m-c-m-r" onclick="toggleShelfEdit()"> 编辑 </div>')+
      '</div></div>'+
      '<div class="card">'+listHtml+'</div>');
    return;
  }
  go('/pages/index/index');
}
function toggleShelfEdit(){ shelfEditing=!shelfEditing; render(); }
function clearShelf(){ saveFav([]); shelfEditing=false; render(); }
function removeShelf(id){
  var a=favList().filter(function(x){return x!==id;});
  saveFav(a); render();
}
function doFav(){
  var id=parseHash().q.id||'c1'; var fav=favList();
  if(fav.indexOf(id)<0){ fav.unshift(id); saveFav(fav); taskFinish(6); api('fav',{msg:JSON.stringify(fav)},function(){ render(); }); }
  else render();
}
function doLike(){
  var id=parseHash().q.id||'c1'; var p=praiseList();
  if(p.indexOf(id)<0){ p.push(id); savePraise(p); taskFinish(4); render(); }
  else render();
}
function doRead(){
  var id=parseHash().q.id||'c1';
  go('/pages/comic/content?id=read_'+id+'_'+Date.now());
}
window.addEventListener('hashchange', function(){
  var prevPath=window.__prevPath||''; var r=parseHash();
  if(prevPath==='/pages/my/index' && r.path!=='/pages/my/index'){
    var fav=favList();
    if(shelfStartLen>=0 && fav.length!==shelfStartLen){
      api('fav',{msg:JSON.stringify(fav)},function(){ shelfStartLen=-1; shelfEditing=false; });
    }
    shelfStartLen=-1; shelfEditing=false;
  }
  window.__prevPath=r.path;
  render();
});
function boot(){
  if(!location.hash) location.hash='#/pages/index/index';
  var hasLocalUser = !!getUserInfo();
  var hasGuest = !!localStorage.getItem('isGuest');
  var done=function(){ window.__prevPath=parseHash().path; render(); };
  if(!hasLocalUser && !hasGuest){
    api('boot',{hasLocalUser:'0',hasGuest:'0'},function(j){
      if(j && j.autoRegistered && j.account){
        localStorage.setItem('userInfo', wrap({account:j.account,id:'uid_'+j.account}));
      }
      done();
    });
  } else {
    done();
  }
}
boot();
</script></body></html>
        """.trimIndent()
    }
}