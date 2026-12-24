# 项目计划书 new1.017 实施记录（v1.1.2 / versionCode 18）

基线：`Projectplan/new/new1.017.md`、v1.1.1（versionCode 17）。

## 需求与根因

- 每日任务登录：真实站点首页/游客页没有密码输入框，旧流程未先进入独立登录页 `/pages/extents/login`，导致 `LOGIN` 报「未找到登录表单（密码输入框）」。
- 每日任务退出：旧流程调用通用 `logoutOrSwitch`，在「我的」页直接走系统设置/切换账号导航，没有先滚到用户中心底部的页面级「退出登录」，且可能误入「更换帐号」，导致 `LOGOUT` 报「未找到页面级退出登录入口」。
- 真实站点路由：底部 tab「我的」= `/pages/user/index`（用户中心，游客态有「请登录」，登录后底部有「退出登录」）；独立登录页 = `/pages/extents/login`；「我的漫画」书架 = `/pages/my/index`（非 tab，不能 `switchTab`）。
- Mock 站点路由与真实站点不一致，导致旧真机 Mock 验收无法复现上述问题。

## 修改

1. **每日规则新增真实路由**
   - `Rules.kt` 的 `DailyRules` 新增 `userRoute = "/pages/user/index"`、`loginRoute = "/pages/extents/login"`，保留 `myRoute = "/pages/my/index"` 作为书架页路由。

2. **每日登录先走独立登录页，失败再回退用户中心**
   - `DailyFlow.prepareAndLogin()`：清槽、游客 bootstrap、账号校验完成后，先 `gateway.dailyNavigate(loginRoute, switchTab = false)`，并用 `waitForLoginForm(6~12 秒)` 等待密码输入框出现。
   - 成功：写 `INFO` 日志（含 `navigateTo`、路由、当前 URL/页面文本、`app=1.1.2-debug(18)`）；随后由 `AuthFlow.login()` 在独立登录页填写账号密码。
   - 直接进入失败或密码框超时未出现：写 `WARN` 日志并回退 `switchTab(userRoute)`，由 `AuthFlow.login()` 点击用户中心页面级「请登录」入口。
   - 登录失败、`userInfo` 缺失、账号不匹配（含自动注册保护）时，在失败消息和日志追加 `snapshotDiag()`：当前 URL、页面标题、压缩后的页面文本前 180 字、软件版本，便于定位真实站点页面状态。

3. **每日退出固定走用户中心页面级「退出登录」**
   - `DailyFlow.logout()`：固定先 `gateway.dailyNavigate(userRoute, switchTab = true)` 到用户中心，短暂等待后调用 `auth.logoutForClaim()`；不调用通用 `logoutOrSwitch()`，不进入系统设置，不点「更换帐号」。
   - 切换失败或退出未确认时记录 `LOGOUT_FAILED` 与 `snapshotDiag()`，保留 `logoutDone = false` 的 PARTIAL 判定，槽位 Profile 由调度清理。
   - 成功日志保留「退出登录已确认（不删 isGuest）」。

4. **通用 `AuthFlow.logoutOrSwitch()` 先滚当前页再分层导航**
   - 页面级退出/弹层/登录表单判断后，先对当前页执行 1 次 `scrollToBottom()` 并等待页面级「退出登录」或弹层出现；找不到才进入 `findNavAction()` 的系统设置/切换账号等分层导航。
   - 导航后仍保留最多 3 轮补滚、我的 tab、历史回退兜底；原「改密后回我的页」等场景不受破坏。

5. **Mock 每日站点路由对齐真实站点**
   - tabbar「我的」指向 `/pages/user/index`；删除旧 `/pages/login/login`。
   - `/pages/index/index` 游客态仅显示静态漫画卡片和 tabbar，不出现「请登录」、登录按钮或密码框。
   - `/pages/user/index` 游客态有「请登录」按钮 → `/pages/extents/login`；登录后显示账号卡、我的漫画入口、长占位后的页面底部「退出登录」按钮和 tabbar。
   - `/pages/extents/login` 仅含账号（placeholder「请输入帐号 / 手机号」）与密码（`type="password"`，placeholder「请输入密码」）输入框及「登录」按钮，无 `<label>`；登录成功写 `userInfo`/`memberSession` 后 `uni.switchTab('/pages/user/index')`。
   - `/pages/my/index` 为非 tab 书架页，只有书架编辑/删除，无 tabbar、无退出登录。
   - 退出 API 成功后清理登录态并重置书架状态；若当前已在 `/pages/user/index`，主动 `render()` 重绘游客态，避免同 hash `switchTab` 不触发 `hashchange` 导致注销后仍显示已登录 DOM。

6. **诊断与版本**
   - `AppContainer` 向 `DailyFlow` 传入 `appVersion = "${versionInfo.versionName}(${versionInfo.versionCode})"`。
   - `app/build.gradle.kts`：`versionCode = 18`、`versionName = "1.1.2"`。

7. **单测**
   - `AuthFlowTest`：改为「先滚当前页找页面级退出并点击，不跳系统设置」；新增「滚动后仍无页面级退出才回退设置→更换帐号」；更新改密后退出相关期望，确认不再提前跳设置或回退。
   - 新增 `server/.../MockDailySiteRouteTest.kt`（6 个用例）：断言 tabbar、游客首页、用户中心、独立登录页、非 tab 书架页、`doLogout()` 的同 hash 重绘与路由。
   - `DailyConfigRulesTest`：补充 `DailyRules` 默认 `userRoute`/`loginRoute` 断言。

## 测试与真机验证

- 单测 + 构建：`.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon`，**BUILD SUCCESSFUL**；全部模块合计 **243 个单测通过，0 失败**（`E:\AndroidBuild\out\ag_v112_build3.log`）。
- 真机 `HA2CMD94`（TB321FU，Android 16 / API 36），debug 包 `com.qyl.accountgrabber.debug`，安装后确认 `versionName=1.1.2-debug`、`versionCode=18`。
- 验收环境：使用设备数据库备份副本切换为 Mock 站点 `http://127.0.0.1:8080/mock/daily/`，每日任务指定分组 23（含手动添加账号 `daily001`、`daily002`），清空当日 `daily_batches`/`daily_runs` 后推送运行；原数据库完整备份在 `E:\AndroidBuild\out\ag_v112_run\orig_full\`。
- 第一轮真机运行：登录已走 `/pages/extents/login`，签到、收藏/点赞/阅读、领奖、书架清理全成功；但 `LOGOUT` 点击「退出登录」后仍停留登录态。定位为 Mock `doLogout()` 在当前已是 `/pages/user/index` 时 `uni.switchTab` 同 hash 不触发重载，页面保留旧已登录 DOM；修为同 hash 时主动 `render()` 重绘游客态。
- 修复后重建、重装、重清测试 DB 再跑：**连续 2 个账号全部 SUCCESS（2/2）**。
  - `daily_runs`：id=8 `daily002`、id=9 `daily001`，`batch_id=4`，`status=SUCCESS`，`shelf/like/read=3`，`sign_in/claim/cleanup/logout=1`，`last_step=SAVE`，`last_error=null`。
  - 成功日志（节选）：
    - id 56807/56834：`已通过 navigateTo 进入独立登录页 /pages/extents/login，页面已出现密码输入框：url=http://127.0.0.1:8080/mock/daily/#/pages/extents/login ... app=1.1.2-debug(18)`（未经回退分支）。
    - id 56825/56852：`每日退出：switchTab 用户中心 /pages/user/index（ok=true）... 退出登录 ... app=1.1.2-debug(18)`。
    - id 56827–56829 / 56854–56856：定位并滚动到「退出登录」→ 点击页面级退出入口 → 退出登录已确认（不删 isGuest）。
    - 全程无「未找到页面级退出登录入口」「账号切换已停止」「更换帐号」或系统设置相关记录。
  - 完成界面：`ui_after2.xml` 显示「批次状态：已完成 … 成功 2 个，失败/部分 0 个，共 2 个」。
- 验收结束后已 `force-stop` 应用，将设备数据库恢复为验收前原始备份（`base_url=https://yymh1627.com`、`last_automation_mode=claim`、真实账号分组保留），并恢复 `660` 文件权限。

## 已知限制与说明

- 本次真机验收在 Mock 每日站点完成（真实路由、游客页、登录页、用户中心/书架分离均已按真实站点截图对齐）；**真实站点 `https://yymh1627.com` 的 v1.1.2 每日任务实际运行仍未执行**，需用真实账号另行验证。
- 过程证据为应用界面截图、真机数据库运行记录与诊断日志；运行中的独立 WebView 登录页和用户中心退出画面未单独截屏（自动化在后台 Worker WebView 完成）。