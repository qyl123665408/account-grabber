# 项目计划书 V1.07（退出登录按钮被遮挡时改用 DOM 点击）

**项目：网站账号自动领取与分组管理 App（Android）— 1.07 退出兜底修复版**

> 基线：`Projectplan1.06.md`（v1.0.6，领取后关页冷却）
> 触发：用户反馈 v1.0.6 仍在「退出登录」步骤失败；失败卡片（账号 `702380`，槽位 1 / 任务 12）给出新诊断：
> `诊断：命中=1 [vp=true,dlg=false,obs=true,clk=true,y=489] 可滚动目标=56`。
> 范围：只改退出登录节点筛选与遮挡场景的点击方式、补充遮挡物诊断与单测；不改冷却节奏/改密/登录流程。

---

## 1. 根因

- `findLogoutTargetAnywhere` 已找到唯一精确的「退出登录」按钮：`vp=true`（视口内）、`dlg=false`（非弹层）、`clk=true`（可点击），但 `obs=true`（中心点被其他元素遮挡）。
- `AuthRecognizer.findPageLogout` 的候选过滤条件包含 `if (n.obscured) return false`，把这个节点直接丢弃；因此主分支 6a 虽然反复调用 `scrollNodeIntoView(56)`，随后 `waitFor { findPageLogout != null }` 永远等不到结果。
- 该按钮本来就在视口内，滚动不会改变遮挡关系；最终超时并报「未找到页面级退出登录入口」。
- 旧快照只记录布尔值 `obscured`，没有记录遮挡元素，无法从失败卡片判断具体是哪一层盖住了按钮。

## 2. V1.07 修复

1. **识别放行被遮挡的精确退出按钮**（`AuthRecognizer.findPageLogout`）：
   - 仅当节点文本精确命中安全退出白名单、`clickable-like`、`inViewport && !clipped && !inBar` 时，允许 `obscured=true` 通过筛选（评分扣 10 分，仍可被选中）。
   - 不可点击的文字、视口外节点、底栏节点即使被遮挡仍不选中。
2. **遮挡时改用 DOM click 绕过遮挡层**（`AuthFlow.logoutForClaim`）：
   - `pageLogout.obscured == true` 时不走坐标触摸（触摸会落到遮挡层），直接调用 `gateway.tapNode(id, fallbackClick = true)` → `WebPage.clickFallback` → `el.click()` / `MouseEvent('click',{bubbles:true})`，触发按钮自身/父容器的 click 监听。
   - 同一页面签名 + 节点最多尝试 2 次 DOM 点击，每次等待 3 秒观察是否出现登录页或退出确认弹层；仍无效则继续走原有滚动/兜底并最终超时。
   - 日志记录：`退出入口在视口内但被遮挡（遮挡物=...），改用 DOM 点击：退出登录（第 N 次）`。
3. **补遮挡物诊断**：
   - `DomScripts.SNAPSHOT` 新增 `obscurerOf(el, r)`，用 `document.elementFromPoint` 取最上层遮挡元素，记录 `tag#id.class[pos=...,z=...,pe=...,txt=...]`；`PageNode` 新增 `obscuredBy` 字段。
   - 失败诊断在 `obs=true` 后追加 `by=...`，若 DOM 点击仍失败，下一张失败卡片可直接看到遮挡物类型/层级。
4. **单测**：
   - `AuthRecognitionTest`：被遮挡但精确可点击的视口内退出按钮可被选中；不可点击文字、视口外节点被拒绝。
   - `AuthFlowTest`：`vp=true,dlg=false,obs=true,clk=true` 按钮直接走 DOM click 成功退出，不产生坐标触摸、不先盲滚底部。

## 3. 修改清单

| 模块 | 文件 | 修改 |
|---|---|---|
| core-model | `Page.kt` | `PageNode` 新增 `obscuredBy: String = ""` |
| engine-web | `DomScripts.kt` | `isObscured` 改为 `obscurerOf`，快照输出 `obscuredBy` |
| engine-recognition | `AuthRecognizer.kt` | `findPageLogout` 放行视口内、精确、可点击的遮挡节点；遮挡扣分 |
| engine-flow | `AuthFlow.kt` | 遮挡退出按钮走 DOM click（最多 2 次、3 秒观察）；失败诊断追加遮挡物 |
| 测试 | `AuthRecognitionTest.kt`、`AuthFlowTest.kt` | 遮挡按钮识别边界 + DOM click 退出回归 |
| app | `build.gradle.kts`、`SettingsScreen.kt` | `versionCode=8 / versionName="1.0.7"`；流程说明更新为 V1.07 |

## 4. 验收

- 云主机（JDK 17 + Android SDK 34）执行
  `:core-config:test :engine-flow:testDebugUnitTest :engine-recognition:testDebugUnitTest :engine-scheduler:testDebugUnitTest :core-update:testDebugUnitTest assembleDebug` 全部通过。
- 发布 v1.0.7 / versionCode 8：提交推送 main、打 tag `v1.0.7`、GitHub Actions 构建 Release，校验 APK 大小/SHA-256/签名与 `update.json`。
