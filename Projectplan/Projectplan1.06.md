# 项目计划书 V1.06（领取后关页冷却：3.5 分钟 → 3 分钟 → 每次减 30 秒 → 最低 1 分钟）

**项目：网站账号自动领取与分组管理 App（Android）— 1.06 节奏修复版**

> 基线：`Projectplan1.05.md`（v1.0.5，退出登录节点直滚）
> 触发：用户确认真实站点「歪歪漫画」有分发间隔，纠正设计：上一个账号改密并退出登录后应**刷新页面、关闭页面**，等待 **3 分 30 秒**再打开检查是否分发；没有分发则**关闭页面再等 3 分钟**，之后每次减少 **30 秒**，最低 **1 分钟**。
> 范围：只改等待节奏、页面关闭/刷新生命周期、未分发重试方式与相关配置迁移；不改登录态/改密/退出识别。

---

## 1. 原实现偏差

1. **持久化配置是调试值**：设备数据库 `configs` 里仍是 `interval_init_sec=15 / interval_step_sec=10 / interval_min_sec=10`，成功后只等 15 秒，不是 210 秒。
2. **等待期间页面一直开着**：成功退出登录后 WebView 停留在站点上，没有「刷新页面 → 关闭页面 → 到点重新打开」。
3. **未分发会原地连续重载**：`runPopupClaim` 用 `RetryPolicy(retryCount=2)` 包住 `load + awaitPopup`，一个冷却周期内连续打开 3 次（每次等 20 秒弹窗窗口），不是「打开检查一次 → 没分发就关页面等 3 分钟」。
4. **其他失败也递减等待**：`backoffOnFlowFailure` 默认 `true`，改密/登录等失败也会把等待减 30 秒，和「没有分发才递减」不符。
5. **配置项文案误导**：界面写「成功/失败递增步长」，实际是「未分发时每次减少」；最短等待允许小于 60 秒。

## 2. V1.06 设计

固定默认节奏（可在设置调整，最短不低于 60 秒）：

| 阶段 | 动作 | 等待 |
|---|---|---|
| 账号领取成功（改密成功 + 退出登录确认） | 刷新当前页 → 关闭槽位页面（保留 Profile/Cookie）→ 落库 `success` | **210 秒（3 分 30 秒）** |
| 等待到期 | 重新创建页面并打开站点，等注册成功弹窗（默认 20 秒检查窗口） | — |
| 未出现弹窗（NO_DISTRIBUTION） | **不原地重试**，关闭槽位页面 | **180 秒（3 分钟）** |
| 仍未分发 | 再次打开检查 → 关闭页面 | **150 秒** |
| 依次递减 | 同上 | 120 → 90 → **60 秒**，之后保持 60 秒 |
| 任意一次领取成功 | 重置节奏 | 回到 210 秒 |

其他流程失败（网络错误、改密失败、退出失败）不再递减等待（`backoffOnFlowFailure` 默认改为 `false`）；失败需清会话时仍走 `clearSession`，否则关闭页面。

## 3. 修改清单

| 模块 | 文件 | 修改 |
|---|---|---|
| core-model | `Page.kt` | `PageGateway` 新增 `refresh()`、`closePage()`（默认实现 false 兼容假网关） |
| core-model | `AppConfig.kt` | `backoffOnFlowFailure` 默认 `false`；间隔默认保持 210/30/60 |
| core-config | `Config.kt` | `intervalMinSec` 校验下限改为 **60 秒（1 分钟）** |
| core-data | `AppDatabase.kt` | 数据库版本 2→3，新增 `MIGRATION_2_3`：把旧的 `15/10/10` 调试配置迁回 `210/30/60`，并把 `backoff_on_flow_failure` 归零 |
| engine-web | `WebPage.kt` | 新增 `refresh()`：`WebView.reload()` 并等 `onPageFinished`（6 秒超时，结果仅用于日志） |
| worker | `WebSessionRegistry.kt`、`WebHost.kt`、`WorkerProtocol.kt` | 新增 IPC `T_REFRESH="refresh"`、`T_CLOSE_PAGE="closePage"`；`closePage` 仅从注册表移除并 `destroy()` WebView，**不调用 SessionCleaner**（保留 Cookie/Profile，下次 load 按同一 Profile 重建页面） |
| engine-scheduler | `RemotePageGateway.kt` | 转发 `refresh()` / `closePage()` |
| engine-scheduler | `Scheduler.kt` | 成功：`refresh()` → `closePage()`（若 `clearSlotOnTaskEnd=true` 仍走 `clearSession`）→ 写任务 `interval=210, nextRunAt=now+210s`，日志记录刷新结果与等待秒数；未分发：关闭页面 + 等待 180 秒日志；其他失败：需清会话则 clearSession，否则 closePage |
| engine-flow | `RetryPolicy.kt`、`ClaimFlow.kt` | `RetryPolicy.run` 支持 `shouldRetry`；领取弹窗阶段对 `NO_DISTRIBUTION` 返回 false——未分发只打开检查一次就退出本次尝试，交给调度器按冷却等待；网络等错误仍按 `retryCount` 重试 |
| app | `SettingsScreen.kt`、`build.gradle.kts` | 间隔文案改为「领取成功后等待 / 未分发时每次减少 / 最短等待」，流程说明更新为 V1.06；版本号 `versionCode=7 / versionName="1.0.6"` |
| 测试 | `ClaimFlowTest.kt`、`SchedulerLogicTest.kt`、`ConfigValidationTest.kt` | 新增：retryCount=2 时未分发只 load 一次；默认配置为 210/30/60 且 `backoffOnFlowFailure=false`；最短等待 <60 秒被拒绝 |

## 4. 验收

- 单测：core-config、engine-flow、engine-recognition、engine-scheduler、core-update 全部通过；`assembleDebug` 通过。
- 旧库迁移（真机 HA2CMD94）：数据库 `user_version=2→3`，配置从 `(15,10,10,backoff=1)` 迁移为 `(210,30,60,backoff=0)`。
- Mock 成功场景（nested 滚动，3 槽位）：3/3 `SUCCESS`，退出登录日志仍走「已定位并滚动到退出登录入口」；调度日志出现
  `领取成功：退出登录后刷新页面=成功，已关闭槽位页面；等待 210 秒后重新打开网站检查分发`，任务 `interval_sec=210`，界面显示 `倒计时 ~178s / 间隔 210s`。
- Mock 未分发场景（`popup=none`，新分组 20）：
  - 第 1 轮：三个槽位各只打开检查一次（20 秒弹窗窗口），无原地二次 load；日志 `未分发：已关闭槽位页面；等待 180 秒后重新打开网站检查分发`，任务 `interval_sec=180`。
  - 第 2 轮：距第 1 轮关闭约 **180 秒**后自动重新打开，仍无弹窗，关闭页面并记录 `等待 150 秒`，任务 `interval_sec=150`。
  - 递减序列由 `BackoffPolicy` 单测覆盖：210→180→150→120→90→60→60。
- 发布：v1.0.6 / versionCode 7，提交推送 main、打 tag `v1.0.6`、GitHub Actions 构建 Release，校验 APK 大小/SHA-256/签名与 `update.json`。