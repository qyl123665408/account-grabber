# 项目计划书 V1.05（真实站点退出登录精准定位）

**项目：网站账号自动领取与分组管理 App（Android）— 1.05 修复版本**

> 基线：`Projectplan1.04.md`（v1.0.4，我的页内层滚动）
> 触发：用户真机运行 v1.0.4 在真实站点 `yymh1627.com` 领取账号 740378 时仍失败：
> `失败步骤 LOGOUT / LOGOUT_FAILED: 未找到页面级「退出登录」入口（已尝试我的页滚动与子页回退，不点更换帐号） page=帐号 url=.../#/pages/user/index`
> 范围：只改「改密成功 → 我的页定位退出登录 → 退出」这一段与快照弹层判定；不改弹窗提取、改密、规则、调度

---

## 1. 问题复盘

- v1.0.4 的 `SCROLL_BOTTOM` 会遍历 `scrollHeight > clientHeight + 4` 的容器并设置 `scrollTop`，但真实站点是 uni-app H5：
  - 页面骨架可能有多层 `position:absolute/fixed` 的整页容器，内层才是真正滚动区（`uni-scroll-view` / 内部 `div` / 自定义滚动组件）；
  - 仅靠 JS 猜「哪个容器在滚」并赋值 `scrollTop` 并不可靠，只要漏一层或滚动由组件内部接管，最下方的「退出登录」仍停在视口外；
  - 视口外的「退出登录」在 `findPageLogout()` 里分数不足，不会被点击。
- 同时存在两个放大问题：
  1. `SNAPSHOT.inDialog()` 把任意大面积 `fixed/absolute` 容器都当弹层（v1.0.4 只排除了「自身可滚动」的容器），整页外层 wrapper 会误伤页面节点；
  2. 滚动后 `waitFor` 把 `s.nodes.any { it.inDialog }` 当完成条件，若整页或残留 toast 被误判为弹层，等待会立即返回，3 轮滚动在页面还没滚到位时就空转耗尽；
  3. 自定义按钮若文字拆成多个子元素且外层不是语义 `<button>`，旧快照只读直接文本节点，可能采不到完整「退出登录」。

## 2. 修复方案（V1.05）

核心思路：**不再猜滚动容器，直接定位 DOM 中的「退出登录」节点本身，用浏览器原生 `scrollIntoView` 把它带进视口后再点。**

| 模块 | 修改 |
|---|---|
| `engine-web` `DomScripts.kt` | 新增 `buildScrollNodeIntoViewScript(nodeId)`：对 `window.__agNodes[nodeId]` 执行原生 `scrollIntoView({block:'center'})`（优先 `behavior:'instant'`）；`SNAPSHOT.inDialog` 的大面积 fixed/absolute 兜底增加 `hasModalLayer`（z-index ≥ 50 或半透明遮罩）并排除 `isPageRoot`（`#app`/`uni-app`/`uni-page*`/含 tabbar 的骨架）；快照对 `.logout`/`.btn`/`button`/`uni-button` 等节点回读 `innerText`，兼容文字拆分的退出按钮 |
| `engine-web` `WebPage.kt` | 新增 `scrollNodeIntoView(nodeId)`：调用上述脚本并等待 400ms |
| `core-model` `Page.kt` | `PageGateway` 新增 `scrollNodeIntoView(nodeId)`（默认实现返回 false，兼容现有实现与测试） |
| `worker` `WorkerProtocol.kt`、`WebHost.kt` | 新增 IPC：`T_SCROLL_NODE = "scrollNode"` 与 `ScrollNodePayload(nodeId)` |
| `engine-scheduler` `RemotePageGateway.kt` | 转发 `scrollNodeIntoView` |
| `engine-recognition` `AuthRecognizer.kt` | 新增 `findLogoutTargetAnywhere(snap, rules)`（不限视口，只认退出白名单，绝不包含「更换帐号」）；`findPageLogout` 允许「弹层内且可点击的精确退出登录按钮」，拒绝不可点击的弹层标题；弹层内扣 5 分；保留视口外不作为直接点击候选 |
| `engine-flow` `AuthFlow.kt` | `logoutForClaim` 滚动阶段优先用 `findLogoutTargetAnywhere` 找节点 → `scrollNodeIntoView` → 再取快照点页面级退出；找不到节点（懒加载）才走 `scrollToBottom` 兜底；滚动等待条件只等 `findPageLogout != null`（不再被 `any inDialog` 提前打断）；点退出后的等待改为 `isLoggedOut || dialogConfirmButton != null`；失败文案追加 DOM 诊断（命中节点数、vp/dlg/obs/clk/y、可滚动目标 id） |
| `engine-flow` `ClaimFlow.kt` | 改密后退出步骤超时下限由 8s 提到 15s，给「定位节点 + 兜底滚动 + 回退归一化」留足时间 |
| `app` `SettingsScreen.kt` | 流程说明更新为 V1.05：我的页定位退出登录按钮并滚动到视口内 |
| `app/build.gradle.kts` | `versionCode = 6`、`versionName = "1.0.5"` |
| 测试 | `AuthRecognitionTest` 新增弹层误判/不可点击标题/白名单测试；`AuthFlowTest` 新增「直接 scrollIntoView 找到视口外退出按钮，且不再盲滚」回归 |

## 3. 验收

- 单测：`:core-config:test :engine-flow:testDebugUnitTest :engine-recognition:testDebugUnitTest :engine-scheduler:testDebugUnitTest :core-update:testDebugUnitTest` 全通过。
- 本地无头 Chrome DOM 夹具验证：`#app` + absolute 页面 wrapper + 内层滚动容器中「退出登录」初始 `inDialog=false, inViewport=false`；`scrollIntoView` 后 `inViewport=true`；带 z-index/半透明遮罩弹窗仍判定 `inDialog=true`。
- 真机 Mock（`scrollLayout=nested`）：3 个槽位日志均出现 `已定位并滚动到「退出登录」入口（第 1 次）` → `点击页面级退出入口：退出登录`，分组 3/3 `SUCCESS`，Mock 会话全部 `loggedIn=false`。
- 发布：v1.0.5 / versionCode 6，提交推送、打 tag、GitHub Actions Release，校验 APK 大小/SHA-256/签名及 `update.json`。