# 项目计划书 new1.013 实施记录（v1.0.13 / versionCode 14）

基线：`Projectplan/new/new1.013.md`、`Projectplan/new/分发验证结果.md`、v1.0.12（versionCode 13）。

## 修改

1. **退出后清理站点会话标记**
   - `LogoutRules` 新增 `clearLocalStorageKeys = ["isGuest"]`、`clearSessionStorageKeys = ["announcement:home"]`；旧 `rules.json` 解码时以默认值补齐，无需数据库迁移。
   - 新增页面网关能力 `PageGateway.clearStorageKeys()`：Worker 新增 `clearStorageKeys` 协议与 WebHost 处理，`DomScripts.buildClearStorageScript()` 删除指定键并回读，`WebPage` / `RemotePageGateway` 透传结果 `StorageCleanupResult(ok, stillLocal, stillSession, reason)`。
   - `ClaimFlow.runPopupLogout()` 在退出确认成功并进入未登录态后调用 `clearLogoutSiteState()`：成功写 INFO `CLAIM_LOGOUT_CLEANUP`「退出后已清 isGuest / 公告会话标记」；清理失败不降级账号成功结果，置 `needSessionReset=true` 并写 WARN（含残留键与原因），由调度器清槽位会话/关页兜底。

2. **成功后默认不等待，异常/未分发退避独立**
   - `AppConfig` 新增 `successDelaySec = 0`（设置页可配，范围 `0..86400`）；`BackoffPolicy.onSuccess` 按该值计算，默认 `nextRunAt = now`。
   - `intervalInitSec`（默认 210）、`intervalStepSec`（30）、`intervalMinSec`（60）仅用于异常/未分发退避：成功后的首次未分发从 `intervalInitSec - step` 即 180 秒起步，后续 150/120/90/60；其他失败回到 210 秒。
   - `TaskRegistry.ensureSlots()` 升级后若旧任务 `lastResult=success` 且仍按旧版 210 秒等待，则按新 `successDelaySec` 重置 `nextRunAt`。
   - 设置页新增「成功后下一轮延迟（秒，默认 0）」并更新退避项文案与流程说明。

3. **区分真实分发弹窗与无账号公告弹窗**
   - `PopupRecognizer.PopupInfo` 新增 `complete`；`visible` 仅认完整账号+密码（且命中强标记或弹窗容器）。只有公告文案/标题（如「备用网址、永久邮箱、在线客服【账号】、我已截图」）不算可见、不算分发。
   - `ClaimFlow.awaitPopup()`：无账号公告等待到超时按 `NO_DISTRIBUTION`；存在真实弹窗容器但账密提取不完整仍反馈 `POPUP_EXTRACT_FAILED`；OCR 兜底仅在真实分发语境且提取完整时采用。

4. **数据库 4→5 与配置映射**
   - `AppDatabase.version = 5`，新增并注册 `MIGRATION_4_5`：`ALTER TABLE configs ADD COLUMN success_delay_sec INTEGER NOT NULL DEFAULT 0`。
   - `ConfigEntity`、`ConfigRepositoryImpl.toConfig/toEntity` 映射 `successDelaySec`；配置校验补充范围检查；RuleValidator 校验退出清理键数组。

5. **Mock 站点补充分发阻断场景**
   - `popup` 变体入口 `/mock/` 检查 `localStorage.isGuest`：有则进入 `/mock/popup/guest`（仅无账号公告框），无则 `/mock/popup/home` 分发账号并展示账号弹窗；`announcement:home` 每会话只展示一次；`/mock/popup/loggedout` 写 `localStorage.isGuest=1`。

6. **版本**
   - `versionCode = 14`、`versionName = "1.0.13"`。

## 测试与真机验证

- 本地全量单元测试 **175 个通过，0 失败**：ConfigValidation 12 + RulesMigration 7 + Migration3To4 6 + Migration4To5 1 + UpdateCore 22 + AuthFlow 22 + ClaimFlow 19 + AuthRecognition 38 + PopupRecognizer 13 + Recognition 16 + SchedulerLogic 19。
- 新增/加强用例：`Migration4To5Test` 真实 SQLite 执行迁移 SQL；`PopupRecognizerTest` 公告框不可见/不完整/不 anyFound；`ClaimFlowTest` 退出后才清两键且日志顺序正确、清理失败保持成功并 `needSessionReset=true`、公告等到超时 `NO_DISTRIBUTION`、公告后出现真实弹窗仍可成功；`SchedulerLogicTest` 成功默认 0 秒、成功后首次未分发从 180 秒递减、其他失败回到 210 秒、清理失败仍成功且 0 秒。
- `assembleDebug` 成功，产物 `app/build/outputs/apk/debug/app-debug.apk`。
- 真机 `HA2CMD94` 覆盖安装 `1.0.13-debug`（versionCode 14），从 v1.0.12 的 v4 旧库迁移（旧库已备份 `E:\AndroidBuild\out\ag_v113_db_backup\`）：
  - 迁移后 `user_version=5`、`configs.success_delay_sec=0`，其余配置保持（`interval_init_sec=210, step=30, min=60`）。
  - 第一轮（分组 20 完成后启动，Mock popup 变体）：3 槽位全部成功领取 `mock_user_001~003`，日志均出现 `CLAIM_LOGOUT_CLEANUP 退出后已清 isGuest / 公告会话标记（localStorage=isGuest, sessionStorage=announcement:home）`，调度日志 `成功后延迟 0 秒，立即进入下一轮新页面（closedAt=...，nextRunAt=...）` 且 `closedAt=nextRunAt`，任务 `interval_sec=0`。
  - 第二轮（强制停止并重启 App 后新建分组 21，同一应用 WebView Profile，Mock 重新以 popup 变体启动）：无需等待再次 3 槽位全部成功领取新一批 `mock_user_001~003`，同样完成两键清理并 0 秒结算，未进入游客公告分支。

## 不在本次范围

- 不改 1.011 退出确认识别与 1.012 改密即成功/账号页分组/只导成功语义。
- 不提交真实站点验证截图等本机证据目录。