# 项目计划书 new1.014 实施记录（v1.0.14 / versionCode 15）

基线：`Projectplan/new/new1.014.md`、v1.0.13（versionCode 14）。

## 修改

1. **账号字段与文案修正**
   - 核对并保留现有保存链路：`username = dist.account`（分发账号）、`password = groupPassword`（改密后的当前密码）；初始密码只进 `initPassword`，不进账号列。
   - 账号页分组展开区文案改为「账号：…」「密码：…」；复制提示改「已复制：账号,密码」；帮助文案改「只显示改密成功的账号；点击分组查看账号和密码。领取失败请到「日志」查看。」；改密提示改「已领取账号的密码不变」。

2. **手动添加本地账号**
   - 模型 `AccountRepository` 新增 `insertManualAccount(groupId, username, password, createdAt): ManualAddAccountResult`；新增 `ManualAddAccountResult` 与 `ManualAccountRules`（账号/密码 trim 后非空校验、同组重复检查、组满检查）。
   - `AccountRepositoryImpl.insertManualAccount` 在事务内校验分组、输入、同组重复和容量；写入 `status=SUCCESS`、`passwordCipher=AES(password)`、`initPasswordCipher=null`、来源字段为空；重新统计成功数，达到 `size_limit` 时沿用现有规则置 `COMPLETED`；不访问站点。
   - 账号页顶部新增「手动添加」按钮；无分组时提示「请先到分组页新建分组」。新增 `ManualAddAccountDialog`（分组下拉、账号、密码、取消/添加）；添加成功后关闭对话框、展开对应分组并刷新；空值/重复/组满错误在对话框内直接显示，不产生脏数据。

3. **删除账号（确认/取消）**
   - `AccountDao` 新增 `deleteById(accountId): Int`；`AccountRepository` 新增 `deleteAccount(accountId): Boolean`；仓库事务内只删除该账号行，不改分组状态、不删日志/证据、不访问站点。
   - 每条账号行新增「删除」按钮，弹出确认框「删除账号？」，内容含账号、分组号、仅删本机不影响网站和不可恢复说明；按钮「取消」「确认删除」，提交中锁定；调度运行且为当前组时追加提示；失败原因在对话框内显示。
   - 删除后刷新成功数并收起该行；原本 `COMPLETED` 的分组删除后仍为 `COMPLETED`，`completedAt` 不变，不自动重新开启。

4. **数据库 5→6 与旧等待设置清理**
   - `AppDatabase.version = 6`，新增并注册 `MIGRATION_5_6`：`UPDATE configs SET success_delay_sec = 0 WHERE success_delay_sec <> 0`。
   - 设置页删除「成功后下一轮延迟（秒，默认 0）」输入项，流程说明改为成功后立即进入下一轮；`saveConfig` 与 `AppConfig` 注释标明该字段仅兼容保留；异常/未分发退避逻辑保持不变。

5. **版本**
   - `versionCode = 15`、`versionName = "1.0.14"`。

## 测试与真机验证

- 最终全量单测 **184 个通过，0 失败**（`E:\AndroidBuild\out\ag_v114_final.log`，BUILD SUCCESSFUL）：core-model 4、core-config 19、core-data 12、engine-flow 41、engine-recognition 67、engine-scheduler 19、core-update 22。
- 新增测试：
  - `ManualAccountRulesTest`（4）：trim、空值拒绝、字段不混用、重复/组满提示；
  - `Migration5To6Test`（1）：真实 SQLite 执行迁移，210→0 且保留其他配置；
  - `AccountExportFieldsTest`（4）：CSV/TXT/JSON 中用户名与密码不交换、初始密码不占账号列、包含手动账号、初始密码只作为独立列。
  - `ClaimFlowTest` 保留 QMJU872/809954/Groups1234 字段映射断言；现有 1.011/1.012/1.013 回归用例全部通过。
- `assembleDebug` 成功，产物 `app/build/outputs/apk/debug/app-debug.apk`。
- 真机 `HA2CMD94` 覆盖安装 `1.0.14-debug`（versionCode 15），从 v1.0.13 的 v5 库迁移（旧库备份 `E:\AndroidBuild\out\ag_v113_db_before114.db*`）：
  - 迁移后 `user_version=6`、`configs.success_delay_sec=0`，`base_url/interval_init_sec=210/step=30/min=60/group_size=3` 保留；原分组与成功账号保留。
  - 账号页顶部出现「手动添加」，帮助文案更新；展开组 #22 显示「账号：mock_user_002/003/001」「密码：Groups1234」「复制」「删除」，字段未把初始密码当账号。
  - 新建测试分组 #23 后手动添加 `MANUAL001/Pass1234`：toast「已添加账号：MANUAL001」，组自动展开显示「账号：MANUAL001」「密码：Pass1234」，成功数 0→1，库中 `status=SUCCESS`、来源字段为空、`init_password_cipher` 为空。
  - 删除 `MANUAL001`：弹确认框，点「取消」记录保留；再次删除点「确认删除」后提示「已删除账号：MANUAL001」，列表恢复空状态，成功数 1→0，日志总数前后不变（56492）。
  - 连续手动添加 3 条后组 #23 自动变为 `COMPLETED`（`completed_at=1798122632672`）；组满时再添加被拒、对话框保持打开、库中不新增第 4 条；从已完成组删除一条后成功数 3→2，但分组仍为 `COMPLETED`、`completed_at` 不变，日志数不变。
  - 错误提示真机验证：重复账号在对话框内显示「该账号已存在」；组满显示「该组已满，请选择其他分组或新建分组」；空账号显示「账号不能为空」，均保持对话框打开且未写入脏数据。
  - 核对现有 mock 成功账号与导出字段：用户名/密码列不交换，初始密码未占据账号列。

## 不在本次范围

- 不改 1.011 退出确认识别、1.012 改密即成功/分组页、1.013 `isGuest` 清理/公告弹窗核心逻辑。
- 不提交真实站点验证截图、数据库备份等本机证据目录；本次真机验证为 mock/本地数据操作，未重新运行真实站点点流程。