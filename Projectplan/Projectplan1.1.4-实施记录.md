# 项目计划书 new1.017 实施记录（v1.1.4 / versionCode 20）

基线：`Projectplan/new/new1.017.md`、v1.1.3（versionCode 19）。

## 问题

- 用户在手机端安装 v1.1.3 后，真实站点（`https://yymh1627.com`）每日任务改为在 `LOGIN` 步骤超时失败：截图显示 `7R9VHP7` 失败（重试次数 2，`步骤：LOGIN`），错误为
  `点击登录后未确认登录成功（超时）｜url=https://yymh1627.com/#/pages/channels/anime page=动漫 搜索动漫 … app=1.1.3(19)`；下一条 `8XZ119H` 正在 `LOGIN`。
- 收藏/点赞/阅读均为 0/3，签到、领奖、清书架、退出均未执行（登录阶段即失败）。v1.1.3 未改登录逻辑，问题来自 v1.1.2 已有登录流程在真实站点成功跳转时序下暴露的竞态缺陷。

## 根因

对照真实站点 `pages-extents-login` 前端与无头 Chrome 实测，完整链路如下：

1. 真实站点提交登录成功后**不会立即离开登录页**：`storeMemberUser` 写入 `userInfo`/`memberSession` 后，`uni.showToast({title:"登录成功", mask:true})`（约 1.6s），再 `setTimeout(() => uni.switchTab({url:"../user/index"}), 2000)` 才跳到用户中心。toast 淡出到 `switchTab` 之间有短暂窗口，密码框重新可见（无头 Chrome 约 80ms，真机更慢时窗口更大）。
2. `AuthFlow.login()` 主循环把「找到密码输入框 → 填表并提交」放在 `if (submitted)` 之前，且填表分支不判断 `submitted`。提交后下一次轮询若落在上述窗口内，就会**再次填表并再次点击登录**。
3. 第二次填表/点击过程中，第一次登录的 2 秒定时器触发，页面 `switchTab` 到 `/pages/user/index`。此时 `AuthFlow` 的 `snap2` 是新页面快照：`findPasswordInput(snap2)` 失败后回退使用旧快照的 `pwd`，`findLoginButton(snap2)` 返回空节点后又回退使用旧快照的 `preBtnNode`，随后 `tap(btn.id)` 用**旧页面的数字节点 id** 去点新页面。
4. `DomScripts.SNAPSHOT` 每次快照都把 `window.__agNodes` 重置为从 0 开始编号的数组。新页面同号节点指向完全不同的元素——本次即底部 tabbar 的「动漫」。一次误点使页面跳到 `#/pages/channels/anime`。
5. `AuthRecognizer.isLoggedIn()` 只认「系统设置/退出登录/个人中心」等登录后标志；动漫页没有这些标志，也没有密码框，`submitted` 已为 true，于是持续轮询到超时；诊断快照正好记录到 `url=#/pages/channels/anime`、`page=动漫…`。这与用户截图完全一致（错误账号/密码不会跳到动漫页，只会在登录页提示「帐号或密码错误」）。
6. 连带缺陷：旧循环在密码框可见时优先重新填表，错误密码 toast 消失后也会被反复重提，可能在 1.6s 窗口外错过报错而只报超时；`loginErrorText` 只检查快照节点，toast 未进入节点时会漏识别。

## 修改

1. **登录只提交一次，提交后只核对结果（`AuthFlow.kt`）**
   - 主循环调整顺序：`isLoggedIn` → `loginErrorText` → `challengeReason` → `if (submitted)` 核对分支 → 表单填写分支。
   - `submitted=true` 后不再进入填表/点击分支；密码框短暂重新可见时只等待站点跳转或报错，不再重复提交。
   - 填表后必须使用同一次新快照（`snap2`）中仍存在的密码框与登录按钮：若填写期间页面已切换（表单节点消失/按钮找不到），不再回退旧节点，直接回到主循环核对登录结果。
   - 点击登录按钮前不使用跨快照旧按钮；`tap` 返回失败（含 `STALE_NODE`）时不再直接终止账号，而是回到主循环重新快照，若已登录则确认成功。
   - `onBeforeSubmit` 改为在 `tap` 成功后回调，避免节点失效未实际点击却标记已尝试。
   - 新增 `storedLoginCheck: suspend () -> Boolean = { false }` 兜底参数：仅在页面**已完全没有密码框节点**时检查本地登录态；若站点登录成功但落在无「退出登录」标志的页面（或用户中心尚未刷新），可确认登录成功并继续后续 `readUserInfo` 账号匹配校验。
   - `DailyFlow.prepareAndLogin()` 传入探测：本地 `userInfo` 包含目标账号且 `memberSession` 非空才返回 true；随后仍执行原有 `readUserInfo` 并校验目标账号。

2. **快照节点 id 全局单调、跨快照绝不复用（`DomScripts.kt`）**
   - `SNAPSHOT`：`window.__agNodes` 由数组改为对象映射；节点 id 由 `window.__agNodeSeq` 在文档内单调递增生成并记在 DOM 元素 `el.__agNodeId` 上；每次快照只注册当前节点，新页面节点不会复用旧 id。
   - `buildScrollNodeIntoViewScript`、`buildTapScript`、`buildClickFallbackScript`、`buildTypeScript` 全部增加 `isConnected` 校验：节点已脱离文档时直接返回 `STALE_NODE`，不再对旧页面节点派发坐标或点击。

3. **登录报错 toast 兜底（`AuthRecognizer.kt`）**
   - `loginErrorText` 在节点扫描未命中时，检查 `pageText` 末尾 160 字（uni-toast 追加在 body 末尾），按最长匹配返回错误词，避免 toast 被节点过滤/遮挡时只能等到超时。

4. **测试与版本**
   - `AuthFlowTest` 新增 4 个用例：成功跳转前密码框仍可见时不重复提交；填写过程中页面切换时不点旧按钮；无登录后标志页面可用本地登录态确认；错误 toast 漏识别时只提交一次并超时。
   - `AuthRecognitionTest` 新增 1 个用例：报错节点被过滤时从 `pageText` 末尾识别登录报错。
   - `app/build.gradle.kts`：`versionCode = 20`、`versionName = "1.1.4"`。

## 测试与真机验证

- 单测 + debug 构建：`.\gradlew.bat testDebugUnitTest assembleDebug --console=plain`，**BUILD SUCCESSFUL**（日志 `E:\AndroidBuild\out\ag_v114_build1.log`）。
- 全模块测试：`.\gradlew.bat test --console=plain`，**BUILD SUCCESSFUL**（日志 `E:\AndroidBuild\out\ag_v114_test_all.log`）。
- 按唯一结果目录（纯 JVM 模块 `test` + Android 模块 `testDebugUnitTest`，排除 release 重复变体）统计共 **210 个单测通过，0 失败**（core-config 20、core-data 13、core-model 10、core-update 22、engine-flow 47、engine-recognition 70、engine-scheduler 21、server 7；较 v1.1.3 的 205 个新增 5 个）。
- 真实站点无头 Chrome 验证（`E:\AndroidBuild\out\chk_login\diag26.js`，直接注入本次 `DomScripts.SNAPSHOT` 与 `buildTapScript`/`buildClickFallbackScript`）：
  - 登录页快照 20 个节点，id 1–20（密码框 id=6、登录按钮 id=9）；
  - 调用 `uni.switchTab({url:'/pages/user/index'})` 切到用户中心后，用旧登录按钮 id 执行 tap 返回 `{"ok":false,"error":"STALE_NODE"}`，click 兜底返回 `STALE_NODE`；
  - 新页面快照 88 个节点，id 21–108，`monotonicNewIds=true`，旧节点 id 不会被新页面同号元素复用。
- 真机 `HA2CMD94`（TB321FU，Android 16 / API 36），安装 v1.1.4-debug 后确认 `versionName=1.1.4-debug`、`versionCode=20`。
- 验收环境：备份设备原始数据库后，切换到 Mock 每日站点测试库（`http://127.0.0.1:8080/mock/daily/`，分组 23：`daily001`、`daily002`，每日目标 收藏/点赞/阅读各 3），清空批次后点击「开始每日任务」。
- 真机 Mock 结果：**2/2 全部 SUCCESS**（`daily_batches.id=4`、`status=COMPLETED`；`daily_runs.id=8 daily002`、`id=9 daily001`，`shelf/like/read=3`，`sign_in_done/claim_done/cleanup_done/logout_done=1`，`last_error=null`）。
  - 每次登录仅提交一次：日志只有一条 `LOGIN_ASSIST 已提交登录（账号=da******），等待结果`，随后 `LOGIN_ASSIST 已确认登录成功（页面出现登录后标志）`，未出现重复提交、未触发本地登录态兜底、无 WARN/ERROR。
  - 清理与退出日志正常：`书架清理完成：本地与服务端 favData 均为空` → `每日退出：switchTab 用户中心 /pages/user/index（ok=true）… app=1.1.4-debug(20)` → `退出登录已确认（不删 isGuest）`。
  - 完成界面：显示「批次状态：已完成　日期：2026-12-25 … 成功 2 个，失败/部分 0 个，共 2 个」。
- 验收结束后已恢复设备原始数据库（`https://yymh1627.com`、`last_automation_mode=claim`、166 个账号、原分组与 `daily_runs` 3–7 原样保留），并清理 `/data/local/tmp` 临时文件。

## 已知限制与说明

- 本次根因由真实站点前端时序、无头 Chrome 复现与截图 URL 证据定位，并在真机 Mock 站点与真实站点 DOM 脚本上验证；**真实站点完整每日任务仍需用户在手机端安装 v1.1.4 后实测确认**。若仍失败，请把失败卡片与「查看失败证据」截图发回。