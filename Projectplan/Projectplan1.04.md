# 项目计划书 V1.04（我的页内部滚动与退出登录优化）

**项目：网站账号自动领取与分组管理 App（Android）— 1.04 优化版本**

> 基线：`Projectplan1.03.md`（v1.0.3，弹窗 → 我的 → 核对登录态 → 系统设置 → 改密 → 退出登录）
> 依据：用户提供的 7 张真实站点界面截图与反馈「界面可以滚动，退出登录在我的界面最下方，不要不知道滚动」
> 范围：只优化「进入我的页 → 向下滚动到底 → 找到并点击退出登录」这一段的滚动与识别；不改动弹窗提取、关闭弹窗、改密、规则、计时器等已通过部分
> 状态：已实施并进入 v1.0.4 发布

**修订记录**

| 版本 | 日期 | 说明 |
|---|---|---|
| V1.04 | 2026-12-24 | 修复「我的」页使用内部滚动容器时只滚 window 导致找不到底部「退出登录」的问题；增加多轮滚动、内层滚动容器识别、弹层误判保护与嵌套滚动 Mock 验收场景 |

---

## 1. 问题与根因

### 1.1 真实页面结构（来自截图）

- 登录后「我的」页为：红色头像/信息头图 + 菜单列表（任务中心 / 问题反馈 / 绑定手机 / 在线客服 / 常见问题 / 系统设置 / 加入代理）+ 页面最下方红色描边「退出登录」按钮。
- 底部导航「首页 / 我的」固定悬浮在屏幕底部，列表与退出登录在其上方滚动。
- 页面较长，顶部首屏看不到「退出登录」，必须把列表滚动到最下方才会出现；真实站点使用内层滚动容器（类似 uni-app scroll-view / `overflow-y:auto` 的 div），`window.scrollY` 不变。

### 1.2 根因

| 位置 | 现状（v1.0.3） | 问题 |
|---|---|---|
| `engine-web/.../DomScripts.kt` → `SCROLL_BOTTOM` | 只对 `window` / `document.scrollingElement` 执行 `scrollTo` | 真实站点页面本身不滚动，内容在内部滚动容器里；执行后列表纹丝不动，退出登录始终在视口外 |
| `engine-flow/.../AuthFlow.kt` → `logoutForClaim()` | 每个页面签名只调用一次 `scrollToBottom()` | 内层列表懒加载时第一次滚动可能尚未渲染退出入口，之后不会再滚 |
| `AuthFlow.logoutForClaim()` | 先滚动，再点底部「我的」 | 在漫画首页等根页面会先做无效滚动；应先进「我的」页再滚动 |
| `DomScripts.kt` → `inDialog()` | 任何 fixed/absolute 且面积较大的容器都判为弹层 | 若站点把整页滚动容器做成 fixed/absolute，整页节点会被误判 `inDialog`，`findPageLogout` 直接过滤，滚动也找不到 |
| `AuthRecognizer.findPageLogout()` | 视口外的「退出登录」分数低于阈值不算候选 | 本身合理（必须先滚进视口再点），但放大了上面滚动失效的影响 |

### 1.3 结论

不是「退出登录不存在」，也不是识别文案错了；是程序只滚动 window，没有滚动页面内部的滚动容器，所以位于「我的」页最下方的「退出登录」永远没有进入视口。

---

## 2. 目标流程（只改退出登录段）

```text
改密成功「修改成功」
  → 我的页（从改密/系统设置子页历史回退归一化）
  → 底部「我的」进入我的页（若当前不在我的页）
  → 向下滚动到底（同时兼容 window 与任意内部滚动容器，最多 3 轮）
  → 识别进入视口的页面级「退出登录」
  → 点击（JS confirm 自动确认）
  → 出现未登录标志 → SAVE_SUCCESS
```

---

## 3. 修改清单

| 文件 | 修改 |
|---|---|
| `engine-web/.../DomScripts.kt` | `SCROLL_BOTTOM` 改为：先滚 window/document，再遍历页面所有 `clientHeight > 0 && scrollHeight > clientHeight + 4` 的容器（uni-scroll-view、overflow-y:auto 的 div 等），逐个滚到底并派发 `scroll` 事件；滚动前临时 `scrollBehavior=auto` 避免 smooth 动画未到位。`SNAPSHOT` 的 `inDialog` 大面积 fixed/absolute 判断排除「可滚动的页面容器」，避免整页节点被误判为弹层 |
| `engine-web/.../WebPage.kt` | `scrollToBottom()` 增加返回值有效性判断与 350ms 等待，确保内层滚动完成后重新取快照 |
| `engine-flow/.../AuthFlow.kt` | `logoutForClaim()`：非「我的」页先点底部「我的」再滚动；同一页面签名最多滚动 3 轮应对懒加载；新增 `looksLikeMinePage()` 避免在我的页重复点「我的」tab；通用 `logoutOrSwitch()` 同步支持每页最多 3 轮滚动；日志记录滚动次数 |
| `server/.../MockState.kt`、`MockSite.kt` | popup 变体新增 `scrollLayout=nested` 控制项：我的页内容放入内部滚动容器 `.page-scroll`，body 固定 100vh、overflow:hidden，底部导航固定，window 不可滚动，只有内层列表能滚到最下方「退出登录」（用于真机回归） |
| `engine-flow/.../AuthFlowTest.kt` | 新增两条回归：① 非我的页先点「我的」再滚动，且退出成功；② 第一次滚动懒加载未出退出入口时，第二轮滚动后成功退出 |
| `app/.../SettingsScreen.kt` | 流程说明更新为 V1.04：我的页向下滚动到底（含内层滚动容器）→ 退出登录 |
| `app/build.gradle.kts` | `versionCode = 5`、`versionName = "1.0.4"` |

---

## 4. 测试与验收

### 4.1 单元测试

- `:engine-flow:testDebugUnitTest`、`:engine-recognition:testDebugUnitTest`、`:core-config:test` 全部通过。
- 新增用例：
  - `logoutForClaim clicks mine tab before scrolling on non mine page then scrolls inner list to bottom`
  - `logoutForClaim retries scrolling when inner list lazy loads logout only on second scroll`

### 4.2 Mock 站点真机验收（HA2CMD94，nested scroll）

Mock 控制：`/mock/control?reset=1&variant=popup&popup=show&popupClose=icon&autoLogin=1&logoutEntry=1&scrollLayout=nested`

- 验收标准：
  1. 我的页 `window` 不可滚动，只有内部 `.page-scroll` 能滚到最下方；
  2. 日志出现 `CLAIM_LOGOUT 已滚动页面到底部查找「退出登录」入口（第 1 次）`；
  3. 随后出现 `CLAIM_LOGOUT 点击页面级退出入口：退出登录`（不是通过「弹层确认」误触，也不是回退/更换帐号）；
  4. 3 个槽位均 `SUCCESS`，Mock 会话 `loggedIn=false`，`STAGNATED` 分组已满 3/3。

### 4.3 发布验收

- `versionCode 5 / versionName 1.0.4`，打 `v1.0.4` tag 触发 GitHub Actions Release；
- 校验 `update.json` 版本/大小/SHA-256、Release APK 直链与签名证书与 v1.0.3 一致（同一 release.jks，可覆盖升级）。