# 项目计划书 addfunction1.0 实施记录（v1.1.0 / versionCode 16）

基线：`Projectplan/new/addfunction1.0.md`、v1.0.14（versionCode 15）。

## 修改

1. **每日任务模型与规则**
   - 新增 `Daily.kt`：`DailyScope`（ALL / GROUPS）、`DailyTargets`（shelf/like/read，默认 3/3/3，含 `includeWatchTask` 兼容字段）、`DailyConfig`、`DailyBatchStatus`（RUNNING / COMPLETED / STOPPED）、`DailyRunStatus`（PENDING / RUNNING / SUCCESS / FAILED / PARTIAL）、`DailyBatchInfo`、`DailyRunInfo`、`DailySnapshot`、`DailyLog`。
   - 校验规则：范围必须是 ALL 或至少 1 个分组；收藏/点赞/阅读取值 0–10 且不能全部为 0；观看 30 分钟任务标记为 1.0 不支持。
   - `AutomationModes` 新增 `DAILY = "daily"`；`AppConfig` 新增 `dailyConfigJson`（默认 `{}`）与 `lastAutomationMode`（默认 `claim`）。

2. **数据库 7 与迁移**
   - `AppDatabase.version = 7`，新增并注册 `MIGRATION_6_7`：
     - 新表 `daily_batches`（`run_date` 唯一索引，保存范围/分组/目标/配置快照、状态与起止时间）；
     - 新表 `daily_runs`（批次 + 账号唯一索引，保存账号名、分组、状态、收藏/点赞/阅读计数、签到/领奖/清书架/退出标志、当前步骤、重试次数、错误信息与证据日志 id）；
     - `configs` 新增 `daily_config_json`、`last_automation_mode`，旧数据回填默认值。
   - `DailyRepository` / `DailyRepositoryImpl` 提供批次查询/创建/更新、运行列表、插入/更新及按账号查询。

3. **Web Worker 每日桥接**
   - `WorkerProtocol` / `WebHost` / `WebPage` 新增 `DailyBridgeScripts` 与 `RemotePageGateway` 对应能力：同源启动页写入 `isGuest` 并校验未误注册（`bootstrapDailyGuest`）、页面内 `$httpRequest` 调用站点 API、打开任务中心/书籍详情/我的书架、读取与写入站点本地存储、清槽。
   - `TraceRecorder` 支持记录每日运行日志（`dailyRunId`）。

4. **DailyFlow 单账号流程**
   - 新建 `DailyFlow.kt`，严格按 `PREPARE → LOGIN → TASK_CENTER → TASKS → CLAIM → CLEANUP → LOGOUT` 执行：
     - `PREPARE`：清槽 0 → 同源启动页 `bootstrapDailyGuest` 写 `isGuest` → 校验页面为游客且无登录账号/会员信息，杜绝误触发自动注册；
     - `LOGIN`：复用 `AuthFlow.login` 登录该账号（使用账号自身密码），回读 `userInfo` 必须包含目标账号；发现 `mock_auto_` 或游客态丢失即判 `AUTO_REGISTERED_ACCOUNT`；
     - `TASK_CENTER`：进入任务中心并确认签到（`user/getUserInfo` 的 `sign`，失败时用 `user/checkSign` 兜底一次）；
     - `TASKS`：首页按序选书进入详情，执行收藏、点赞、阅读，逐本核对页面计数与 `favList/praiseList` 本地状态，目标不足说明候选不足或未达目标；
     - `CLAIM`：逐个点击 `.l-v-i-r-btn-give` 最多 12 次，再用 `user/getTaskList` 复查 taskNo 2/4/6 为 `ext=1`；
     - `CLEANUP`：核对我的书架与 `favList`，走「编辑 → 逐个 `.close-btn` → 完成 → 进入书籍详情触发 `onHide`」的 UI 清理，兼容 `.m-c-menu` 内层 span；若仍不为空则调用 `user/updateUserFav(msg="[]")` 兜底，最后同时复查本地与服务端均为空；
     - `LOGOUT`：复用 `AuthFlow.logoutForClaim`，不删除 `isGuest`；退出失败置 `logoutDone=false`。
   - 结果判定：全部成功返回 `SUCCESS`；领奖成功后清书架/退出失败返回 `PARTIAL`；领奖前失败为 `FAILED`。失败写入 ERROR 日志、当前步骤、错误原因与失败截图证据（`evidenceLogId`）。
   - 修复退出登录误判：`AuthRecognizer` 拆出强判据 `isLoggedOutStrong()`（密码框、登录页提示、登录入口，不再使用「有我的 tab 且无退出按钮」弱兜底）；`AuthFlow.logoutForClaim` 循环入口改用强判据，点击后的 `waitFor` 仍用 `isLoggedOut`。`isLoggedOut` 开头保留 `isLoggedIn` 提前返回，避免已登录页面被弱兜底误判。

5. **DailyScheduler 与模式互斥**
   - 新建 `AutomationGate.kt`（claim/daily 模式互斥闸门）与 `DailyScheduler.kt`：
     - 按设备本地日期唯一建批次；同一批次快照保存 `scope/groupIds/targets`，之后改配置只影响次日/后续批次；
     - 只选 `status=SUCCESS` 且密码非空的账号（含手动添加账号，使用账号自身密码），按批次快照分组过滤；不改账号状态、密码、分组、领取进度；
     - 同批已有 `SUCCESS` 跳过，`PENDING` 继续，新添加账号同日自动补入；`FAILED/PARTIAL` 仅走「重试失败」；每次重试 `attemptCount + 1`；
     - 每账号前后 `clearSession()` 清槽位 0，账号之间无冷却等待；结果实时落库（计数、四标志、步骤、证据日志）；
     - 批次完成/停止/失败正确落库；`runLoop` finally 先把 `scope=null; job=null` 再 publish，修复完成后 UI 仍显示运行中的问题；全部成功时点「开始每日任务」只提示已跳过，不再把已完成批次改成 RUNNING；
     - `recoverOnLaunch()`：上次 RUNNING 批次标记 `STOPPED`，RUNNING/PENDING 运行记录标记 `FAILED(INTERRUPTED_BY_APP_KILL)`；若 `lastAutomationMode=daily` 则清槽。
   - `Scheduler.kt`：构造参数注入同一 `AutomationGate`；开始时检查每日任务是否占用并 `tryAcquire(CLAIM)`，停止时释放；`restoreIfNeeded()` 在 `lastAutomationMode=DAILY` 或每日占用时拒绝自动恢复领取。

6. **App 界面与接入**
   - `AppContainer` 新增每日仓库、互斥闸门、`DailyScheduler` 与 `DailyFlow` 工厂；`AppViewModel` 新增每日快照/日志、保存配置、开始/停止、重试失败、启动恢复；每日运行中拒绝应用更新。
   - 底部导航新增「每日」页签（控制台 / 分组 / 每日 / 账号 / 日志 / 设置）。新增 `DailyScreen.kt`：批次状态与日期、目标摘要、账号池统计、当前账号步骤、互斥提示；开始/停止/重试失败；范围（全部/指定分组 chips）、收藏/点赞/阅读 0–10 步进、恢复默认 3/3/3、保存；运行列表（状态、3 项计数、签到/领奖/清书架/退出标志、步骤、重试次数、错误、查看失败证据）；每日日志证据列表。运行列表卡片已移除整卡点击，避免误触。

7. **Mock 每日站点与版本**
   - `MockDailySite`：`bodyJson()` 用 `JsonPrimitive.content` 正确还原 `msg` 中带引号的 JSON；登录/退出不删除 `isGuest`；我的书架菜单 onclick 移到容器 div；实现签到、任务计数、领奖、清书架、退出等接口与 `/mock/daily/control` 控制摘要（含 `regUserCount`、sessions `loggedIn/account/sign/favData/claimed`）。
   - `versionCode = 16`、`versionName = "1.1.0"`。

## 测试与真机验证

- 最终全量单测 **233 个通过，0 失败**（`E:\AndroidBuild\out\ag_v110_final.log`，BUILD SUCCESSFUL）。
- 新增测试：
  - `DailyConfigRulesTest`：默认目标 3/3/3、范围校验、不能全 0、模式常量；
  - `Migration6To7Test`：真实 SQLite 执行 6→7 迁移，校验建表/索引/列默认值/`run_date` 唯一约束/插入 run；
  - `AutomationGateTest`：claim/daily 互斥获取释放与恢复判定；
  - 既有 `AuthFlowTest`（41）等全部保留通过，覆盖退出强判据改动。
- `assembleDebug` 成功，产物 `app/build/outputs/apk/debug/app-debug.apk`。
- 真机 `HA2CMD94` Mock 每日站点验证（v1.1.0-debug，versionCode 16，DB v7）：
  - 清空每日批次后从全新进程开始，两账号 `daily001/daily002` 串行执行：全部 `SUCCESS`，收藏/点赞/阅读 = 3/3/3，签到=1、领奖=1、清书架=1、退出=1；UI 自动显示「批次状态：已完成」「每日任务结束」，不再残留「正在执行/运行中」；
  - Mock 控制摘要：`regUserCount:0`（未误触发自动注册）；两账号 session 均 `loggedIn:false`、`account:""`（确认真实调用了退出登录，而非仅页面误判），`favData:"[]"`、`claimed:[2,4,6]`、`sign:true`；
  - 跨设备本地日期（2026-12-25）新批次再次运行两账号，全部成功且 session 再次真实登出；同一天已完成批次再点「开始每日任务」提示已跳过，批次保持「已完成」，不会误变「运行中」；
  - 手动添加错误密码账号 `daily003` 后执行：已完成的 `daily001/daily002` 跳过，仅执行新增的 `daily003`，在 `LOGIN` 步骤失败并记录「登录失败：账号或密码错误」，批次进度显示成功 2 / 失败或部分 1 / 共 3；点「重试失败」两次后该账号 `attemptCount=3`、仍为 `FAILED`，其余账号不受影响，原账号状态/密码/分组/领取进度未改动。

## 不在本次范围 / 已知限制

- **真实站点 E0 尚未验证**：真实站点 `https://yymh1627.com` 的 `bootstrapDailyGuest` 写入、`$httpRequest` 调用、登录、任务中心领奖与书架 onHide 清空流程仅按实测经验文档与 Mock 实现，发布前建议先在真实站点用单个账号小范围验证。
- 「观看 30 分钟任务」不支持，界面已明确标注；每日任务为前台/进程内协程执行，未接入前台服务，杀进程后靠 `recoverOnLaunch()` 标记中断，不自动恢复，也不会自动恢复上次的领取模式。
- 未修改账号领取模式既有流程（1.011–1.014）与自动注册核心逻辑；不提交真实站点截图、数据库备份等本机证据目录。