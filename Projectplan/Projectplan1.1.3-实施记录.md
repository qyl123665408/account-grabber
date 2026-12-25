# 项目计划书 new1.017 实施记录（v1.1.3 / versionCode 19）

基线：`Projectplan/new/new1.017.md`、v1.1.2（versionCode 18）。

## 问题与根因

- 真实站点（`https://yymh1627.com`）v1.1.2 每日任务每日清理阶段全部失败：截图显示 `JATA717`、`93DNH3S`、`QE3XP60`、`8YIW8W5` 均为 `CLEANUP_FAILED：local=3 server=0`，`清书架=✗`、`退出=✗`（`退出=✗` 是 CLEANUP 抛错后未执行 LOGOUT 的连带结果，并非退出逻辑本身报错）。
- 阅读真实站点前端 `pages-my-index.76b9ff0e.js` 并对照用户操作说明「漫画书架 → 编辑 → 每本漫画封面右上角小叉移除」确认：
  1. 书架页 `/pages/my/index` 的 `.m-c-menu` 是**外层容器**，本身没有点击事件；整块文本为「我的书架 (3) 编辑」，旧规则选择器 `.m-c-menu` + 文本严格等于「编辑」匹配 0 个节点。
  2. 点击事件 `changeEdit(1,"storeEdit")` 只绑定在容器右侧的 `.m-c-m-r` 上，其文本归一化后恰为「编辑」。
  3. 编辑态下 `.m-c-menu .edit-btn` 有「清空」和「完成」两个按钮，`.close-btn`（小叉）渲染在每本封面右上角，点击后调用 `delItem` 并更新本地 `favList`。
  4. 离开书架页触发 `onHide` 时，站点把本地 `favList` 通过 `/user/updateUserFav` 同步；旧流程没进入编辑态，小叉不出现，本地删除 0 本，`onHide` 不触发同步，API 兜底把服务端清到 0，最终 `local=3 server=0`。
- 旧退路 `${selector} span` 依赖标准 `<span>`，而真实站点是 uni-app 的 `v-uni-view`/`v-uni-text` 自定义标签，也无法命中。

## 修改

1. **每日书架规则改为真实节点**
   - `Rules.kt` 的 `DailyRules`：默认 `shelfMenuSelector` 由 `.m-c-menu` 改为 `.m-c-menu .m-c-m-r`；新增 `shelfDoneSelector = ".m-c-menu .edit-btn"`；`shelfDeleteSelector` 保持 `.close-btn`。

2. **旧规则迁移**
   - `RulesStore.kt` 的 `RulesCodec.migrate`：旧默认 `.m-c-menu`（或空值）自动迁移为 `.m-c-menu .m-c-m-r`；空 `shelfDoneSelector` 补为 `.m-c-menu .edit-btn`；用户自定义的非默认选择器保留；迁移幂等。

3. **书架清理流程贴合真实交互**
   - `DailyFlow.cleanupShelf()`：点击 `.m-c-menu .m-c-m-r` 的「编辑」，等待 `.close-btn` 出现；未出现时对同一选择器做一次无文本点击兜底，仍失败则记录 WARN 诊断（含选择器、点击结果、页面快照）。
   - 逐个点击 `.close-btn` 删除（最多 `本地数量 + 3` 次，每次间隔 450ms）；删除完成后按文本「完成」点击 `.m-c-menu .edit-btn`，避开「清空」按钮。
   - 通过 `uni.navigateTo(/pages/comic/info?id=...)` 离开书架页触发展示 `onHide` 同步；随后读取服务端 `favData` 复查，非空才走 `/user/updateUserFav` API 兜底；最后要求本地 `favList` 与服务端 `favData` 均为空才判定 `SUCCESS`。
   - 删除已失效的 `${selector} span` 退路。

4. **Mock 每日站点对齐真实 DOM**
   - `MockDailySite.kt` 书架页：`.m-c-menu` 改为无点击事件的容器，内含左侧 `.m-c-m-l` 标题与右侧 `.m-c-m-r`；编辑态在 `.m-c-m-r` 内渲染 `.edit-btn.edit-clear`（清空）与 `.edit-btn`（完成）；每本封面渲染 `.close-btn`（文本「×」）并绑定移除；新增 `clearShelf()` 同步清空 `favList` 与状态。
   - 对应更新样式：`.m-c-menu` 两端分布、新增 `.m-c-m-r` 与 `.m-c-menu .edit-btn` 样式。

5. **测试与版本**
   - `MockDailySiteRouteTest` 新增书架编辑入口真实 DOM 断言（容器无 onclick、编辑绑定在 `.m-c-m-r`、存在「完成」按钮、小叉绑定删除）；共 7 用例。
   - `DailyConfigRulesTest` 补充书架新默认选择器断言（6 用例）。
   - `RulesMigrationTest` 新增旧 `.m-c-menu` 迁移、自定义保留、幂等用例（8 用例）。
   - `app/build.gradle.kts`：`versionCode = 19`、`versionName = "1.1.3"`。

## 测试与真机验证

- 单测 + debug 构建：`.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon`，**BUILD SUCCESSFUL**（1m38s，日志 `E:\AndroidBuild\out\ag_v113_build1.log`）。
- 全模块测试：`.\gradlew.bat test --no-daemon`，**BUILD SUCCESSFUL**（1m10s，日志 `E:\AndroidBuild\out\ag_v113_test_all.log`）。按唯一结果目录（纯 JVM 模块 `test` + Android 模块 `testDebugUnitTest`，排除 release 重复变体）统计共 **205 个单测通过，0 失败**（core-config 20、core-data 13、core-model 10、core-update 22、engine-flow 43、engine-recognition 69、engine-scheduler 21、server 7）。说明：v1.1.2 实施记录中的「243 个」把 `testReleaseUnitTest` 重复计入，口径偏大，实际同一套用例。
- 真机 `HA2CMD94`（TB321FU，Android 16 / API 36），安装 v1.1.3-debug 后确认 `versionName=1.1.3-debug`、`versionCode=19`。
- 验收环境：备份设备原始数据库后，切换到 Mock 每日站点测试库（`http://127.0.0.1:8080/mock/daily/`，分组 23：`daily001`、`daily002`，每日目标 收藏/点赞/阅读各 3），清空当日批次后点击「开始每日任务」。
- 真机 Mock 结果：**2/2 全部 SUCCESS**（`daily_batches.id=4`，`status=COMPLETED`；`daily_runs.id=8 daily002`、`id=9 daily001`，`shelf/like/read=3`，`sign_in_done/claim_done/cleanup_done/logout_done=1`，`last_error=null`）。
  - 清理与退出日志（两账号一致）：
    - `书架编辑删除：逐项点击 3 次（本地删除前 3 本）`（v1.1.2 为 0 次，且不再出现「点击编辑后未出现删除小叉」WARN）
    - `书架清理完成：本地与服务端 favData 均为空`
    - `每日退出：switchTab 用户中心 /pages/user/index（ok=true）… app=1.1.3-debug(19)`
    - `已定位并滚动到「退出登录」入口（第 1 次）` → `点击页面级退出入口：退出登录` → `退出登录已确认（不删 isGuest）`
    - 未出现 `CLEANUP_FAILED`、`LOGOUT_FAILED` 或 API 兜底清理记录。
  - 完成界面：显示「批次状态：已完成 日期：2026-12-25 … 成功 2 个，失败/部分 0 个，共 2 个」。
- 验收结束后恢复设备原始数据库（`https://yymh1627.com`、`last_automation_mode=claim`、分组与 166 个账号原样保留、`daily_config` 原值恢复），并清理 `/data/local/tmp` 临时文件。

## 已知限制与说明

- 本次修复依据真实站点前端 DOM 代码，并在真机 Mock 站点（书架容器、编辑节点、完成/清空按钮、小叉、退出弹窗均按真实结构对齐）验收通过；**真实站点每日任务仍需用户在手机端安装 v1.1.3 后实测确认**。若真实站点仍有差异，请把失败卡片与「查看失败证据」截图发回。
- 真机验收过程中开始过一次每日任务但前台被浏览器切走、未产生运行记录，原因未确认（应用无崩溃日志）；重新将应用切到前台后正常跑通。