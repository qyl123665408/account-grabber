# 项目计划书 V1.012 实施记录（v1.0.12 / versionCode 13）

基线：`Projectplan1.012.md`、v1.0.11（versionCode 12）。

## 修改

1. **改密成功即账号成功（立即落库）**
   - `ClaimFlow.runPopupChangePassword()` 确认「修改成功」提示后立即调用 `persistPopupSuccess()` 保存 `SUCCESS` 账号（账号名、小组密码、按配置保留初始密码、分组/槽位/attemptId/创建时间）。
   - 保存失败按 `retryCount` 重试并写 `SAVE_SUCCESS` 告警日志；确实无法入库时返回失败，不写失败账号行，失败证据 `detailJson` 追加完整 `account=`，日志保留脱敏账号与错误。
   - `AccountRepositoryImpl.saveSuccess()` 增加幂等：同一分组内同一 `attemptId` 或同一账号名已有 `SUCCESS` 时不重复插入/不重复计数，已有分组完成状态不重复触发完成事件。
   - `ClaimStateMachine` 允许 `CHANGE_PASSWORD → SAVE_SUCCESS → LOGOUT → SAVE_SUCCESS`（旧表单流程 `CHANGE_PASSWORD → LOGOUT → SAVE_SUCCESS` 保持兼容）。

2. **退出失败不降级**
   - `runPopupLogout()` 不再抛 `StepFailure(LOGOUT/LOGOUT_FAILED)`；退出登录失败/异常时只写 `CLAIM_LOGOUT_CLEANUP` WARN 告警（含页面诊断），标记 `needSessionReset=true`，本次 `ClaimOutcome.result` 保持 `SUCCESS`。
   - 改密已落库后若后续步骤抛出任何异常，`run()` 兜底由 `finishSavedSuccessAfterPostSaveFailure()` 返回成功结果（`needSessionReset=true`），不进入 `handleFailure()`。
   - 成功等待仍为 210 秒，退出成功或清理/关页完成后起算。

3. **失败只写日志/证据**
   - `handleFailure()` 删除 `saveFailed` 调用；改密前失败、弹窗/自动登录失败不再写 `accounts` 表；失败截图/页面文本/账号/错误仍写入日志与证据。

4. **调度器成功分支清槽位会话兜底**
   - `AttemptSettlementPolicy.settle()`：`ClaimResult.SUCCESS` 且 `outcome.needSessionReset=true` 时先 `clearSession()`；清会话成功即结束，失败才 `closePage()` 兜底；仍按 `backoff.onSuccess` 等待 210 秒。
   - `Scheduler` 成功分支按清会话/关页结果写 WARN（清会话成功或关页成功）或 ERROR（两者均未确认）清理日志，`lastResult="success"`、`lastStep="SAVE_SUCCESS"`、`if (outcome.groupCompleted) enterStagnated(group)` 不变。

5. **DB 3→4 历史迁移**
   - `AppDatabase.version = 4`，新增并注册 `MIGRATION_3_4`（SQL 抽到 `Migration3To4Sql` 便于 SQLite 实测）。
   - `status='FAILED' AND password_cipher IS NOT NULL` → `SUCCESS`，清空 `failure_step` / `last_error`，保留账号密码与证据日志 id。
   - 去重：同组同账号名/同 attemptId 已有 `SUCCESS`，或同一批可转换失败记录有重复时，只保留最早一条，其余保留为 FAILED（不显示、不计数）。
   - 无密码旧失败记录保留作审计；达到 `size_limit` 的未完成组置 `COMPLETED`，`completed_at` 优先保留原值、其次取该组最晚成功时间、否则迁移时刻；旧 `COMPLETED` 缺 `completed_at` 补全。

6. **账号页重构与导出**
   - `AccountsScreen` 改为分组折叠列表：顶层显示 `组 #id · 组名`、`成功 X 个（上限 N）`，点击展开；展开只显示成功账号的「账号名」「账号密码」与复制按钮，支持空组提示、加载`更多分页（每页 50，支持 >200 条）；移除状态筛选、失败卡片、失败证据入口与账号搜索。
   - `AppViewModel` 改为 `expandedGroups` + `groupAccounts` 分组状态；按 `AccountStatus.SUCCESS` 分页查询/统计；监听调度快照（当前分组成功数、槽位结果、调度状态）自动刷新分组与已展开列表；切到账号页/点刷新时重载。
   - 导出只导 `SUCCESS` 账号：`AccountRepository.listForExport(groupIds)` 移除 `includeFailed` 参数；导出对话框移除「包含失败记录」开关。
   - 设置页删除无效的「持久化弹窗账密草稿」开关（`claimPersistPopupDraft` 字段与 DB 列仅保留兼容，不再显示）。

7. **版本**
   - `versionCode = 13`、`versionName = "1.0.12"`；设置页领取流程说明更新。

## 测试与真机验证

- 新增 `Migration3To4Test`（真实 SQLite 执行迁移 SQL）：有密码 failed→success、无密码保留、重复失败只转一条、同账号/同 attemptId 已有成功不重复转、分组完成与 `completed_at` 重算、旧 COMPLETED 补完成时间；共 6 个通过。
- `ClaimFlowTest` 更新/新增：成功流程在退出登录开始前已保存成功账号（`SAVE_SUCCESS` 早于 `CLAIM_LOGOUT`）；改密成功+退出失败保持 `SUCCESS`、无 failed 行、写清理告警、`needSessionReset=true`；保存瞬时失败重试成功；保存重试耗尽仍失败且不写账号表、证据保留完整账号；改密前失败不再写 failed 账号。共 15 个通过。
- `SchedulerLogicTest` 新增：成功+退出清理失败清槽位会话并 210 秒、清会话失败回退关页、清会话/关页均失败仍成功并 210 秒；共 17 个通过。
- 本地全量单元测试 167 个通过（ConfigValidation 12 + RulesMigration 7 + Migration3To4 6 + UpdateCore 22 + AuthFlow 22 + ClaimFlow 15 + AuthRecognition 38 + PopupRecognizer 12 + Recognition 16 + SchedulerLogic 17），0 失败；`assembleDebug` 成功。
- 真机 `HA2CMD94` 覆盖安装 v1.0.12-debug（versionCode 13）验证：
  - 旧 v3 数据库迁移到 v4；原 96 条 FAILED/57 条 SUCCESS → 迁移后 87 条 FAILED/66 条 SUCCESS，12 条带密码历史 failed 中 9 条转成功、3 条因同名已有成功去重保留，分组 12 成功数变为 12；
  - 账号页实际显示分组折叠卡片（组 #21 成功 0 个展开空状态；组 #20 成功 3 个展开显示账号名/账号密码/复制）；
  - 迁移前旧库已备份到 `E:\AndroidBuild\out\ag_v112_db_backup`（仅本机测试备份，不提交仓库）。

## 不在本次范围

- 不改 1.011 退出确认按钮识别、弹窗提取与改密字段；1.013 的站点 `isGuest`/Profile 下一轮注册问题另行处理。