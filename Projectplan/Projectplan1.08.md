# 项目计划书 V1.08（修复 v1.0.7 快照耗时导致的 Worker snapshot 超时）

**项目：网站账号自动领取与分组管理 App（Android）— 1.08 快照性能修复版**

> 基线：`Projectplan1.07.md`（v1.0.7，遮挡退出按钮 DOM click）
> 触发：用户反馈 v1.0.7 运行失败；失败卡片（账号 `310390`，分组 1，槽位 1 / 任务 12，创建时间 `12-24 17:02:00`）：
> `失败步骤：OPEN_SETTINGS`，`错误：WORKER_TIMEOUT: Worker 响应超时（snapshot，15000ms）`。
> 范围：只修快照（SNAPSHOT）性能与快照应答健壮性，不改登录/改密/退出/冷却节奏。

---

## 1. 根因

- v1.0.7 为了让退出失败卡片能显示「谁盖住了退出按钮」，在 `DomScripts.SNAPSHOT` 中新增 `obscurerOf(el, r)`。
- 真实站点「我的」页（即 v1.0.6 报 `obs=true` 的页面）上大量节点中心点被同一层遮挡，每个被遮挡节点都会执行：
  - `document.elementFromPoint`
  - `window.getComputedStyle(top)`
  - `top.innerText || top.textContent`（`innerText` 会强制同步布局/样式计算）
- 页面节点上百个时，这些重复计算在低端手机上把 SNAPSHOT 脚本拖到十几秒以上，Worker 主线程进而在 `evaluateJavascript` 调用/兜底读取 WebView 状态时阻塞超过 15s，主进程 `RemotePageGateway.snapshot()` 报 `WORKER_TIMEOUT（snapshot，15000ms）`，任务在 `OPEN_SETTINGS` 失败。
- 另有两个隐患：
  1. 快照超时兜底里仍直接读 `webView.url` / `webView.title`，渲染进程卡顿时可能再次阻塞主线程；
  2. `WebHostService` 发送应答失败（例如 Binder 事务过大）时静默 `catch`，主进程只能等到 15s 超时才报错，看不到真实原因。

## 2. V1.08 修复

1. **快照遮挡摘要缓存 + 去掉 innerText**（`DomScripts.kt`）：
   - `obscurerOf` 使用 `WeakMap` 按遮挡元素缓存摘要；同一层遮住整页时只计算一次样式与文字摘要。
   - 不再读取 `innerText`；只扫描 `top.childNodes` 的直接文本节点（最多 24 字）或 `aria-label/title`，不触发额外布局。
   - 摘要长度上限从 140 降为 120，降低快照 JSON 体积。
2. **快照超时兜底不再回查 WebView getter**（`WebPage.kt`）：
   - 缓存 `lastUrl` / `lastTitle`（`onPageStarted`、`doUpdateVisitedHistory`、`onReceivedTitle`、`onPageFinished` 更新）。
   - `snapshot()` 的 8s JS 超时兜底直接使用缓存值；`load()` 超时也用缓存 URL。
3. **快照应答失败可诊断**（`WebHostService.kt`）：
   - `target.send(replyMsg)` 失败时不再静默吞掉；尝试立即发送最小错误应答 `WORKER_SEND_FAILED:<异常类>:<信息>`，避免主进程只能等到 `WORKER_TIMEOUT`。
4. **快照等待余量**（`RemotePageGateway.kt`）：
   - `snapshot` IPC 超时由 15s 调整为 20s；Worker 内部 JS 超时 8s 仍会兜底返回，不会无限等待。
5. **版本**：`versionCode=9 / versionName="1.0.8"`，设置页流程说明更新为 V1.08。

## 3. 修改清单

| 模块 | 文件 | 修改 |
|---|---|---|
| engine-web | `DomScripts.kt` | `obscurerOf` 增加 WeakMap 缓存、移除 innerText、摘要压缩到 120 字 |
| engine-web | `WebPage.kt` | 缓存 lastUrl/lastTitle，快照/加载超时兜底不再回调 WebView getter |
| worker | `WebHostService.kt` | 应答发送失败时回最小错误应答，不再静默超时 |
| engine-scheduler | `RemotePageGateway.kt` | snapshot IPC 超时 15s → 20s |
| app | `build.gradle.kts`、`SettingsScreen.kt` | `versionCode=9 / versionName="1.0.8"`；流程说明更新为 V1.08 |

## 4. 验收

- 全量单元测试（`:core-config:test :engine-flow:testDebugUnitTest :engine-recognition:testDebugUnitTest :engine-scheduler:testDebugUnitTest :core-update:testDebugUnitTest`）与 `assembleDebug` 通过。
- 发布 v1.0.8 / versionCode 9：提交推送 main、打 tag `v1.0.8`、GitHub Actions 构建 Release，校验 APK 大小/SHA-256/签名与 `update.json`。