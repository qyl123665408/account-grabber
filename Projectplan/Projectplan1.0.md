# 项目计划书 V1.2（确认优化稿）

**项目：网站账号自动领取与分组管理 App（Android）**

> 依据：`Projectplan/InitialProjectProposal.md`（V2）
> 范围：交付物第 1 项"简版方案"。本文件不含实现代码；确认后按第 13 节里程碑分文件输出可运行工程。
> 状态：**已确认**。第 14 节已确认决策（含 V1.1 新增第 10、11 项）均已落入本稿。

**修订记录**

| 版本 | 日期 | 说明 |
|---|---|---|
| V1.0 | 2026-12-23 | 初稿 |
| V1.0 优化稿 | 2026-12-23 | 确认全部默认值；所有 WebView 统一放入 Worker 槽位进程（串行=1 槽位，并行=N 槽位，主进程不再创建 WebView）；新增 Worker IPC 协议、WebView 关键设置、识别快照与匹配算法、明文网络策略、测试矩阵与常用命令；补充并发变更、会话清理、日志脱敏、首组自动创建、HTTP continue 语义；里程碑编号改为 P0–P7，避免与需求模块号 M1–M9 混淆 |
| V1.0.1 | 2026-12-23 | 依据 AndroidX WebKit 官方 multi-profile API 更新隔离方案：改为**单个 Web Worker 进程 + 每槽位独立 Profile**（`WebViewCompat.setProfile`），旧 WebView 不支持 `MULTI_PROFILE` 时降级串行；同步调整 Worker IPC、会话清理、配置、风险、测试与里程碑；新增第 15 节"GitHub 开源参考与复用建议" |
| V1.1 | 2026-12-23 | 新增需求 M10 与第 16 节**GitHub 仓库托管与检查更新**：代码与发布物存放于公开仓库 `qyl123665408/account-grabber`；应用内读静态清单 `update.json` 检查新版本、下载并四项校验后安装；同步更新结论速览、模块、目录、配置、权限、界面、风险、自测、里程碑与已确认决策 |
| V1.2 | 2026-12-23 | 明确**更新不用梯子**原则并重写第 16 节：GitHub 只做代码托管与发布源头，用户侧下载走国内可达的静态源（自有 CDN/对象存储 → jsDelivr → 可配置加速代理/raw 兜底）；清单与 APK 统一指向版本化 tag（不再 `@latest` 清单 + `@main` APK 混用）；明确 jsDelivr 单文件约 20MB 上限与超限后的 APK 迁移方案（CDN / Release 资产 + 代理）；新增 GitHub Actions 自动发版/同步 CDN 的中期方案；新增 `updateCdnBaseUrl` 配置 |

---

## 0. 结论速览

| 问题 | 结论 |
|---|---|
| 运行平台 | 仅 Android；`minSdk 26`（Android 8.0），`targetSdk` 取构建时最新稳定版（至少 35）；手机/平板、竖屏/横屏自适应。 |
| WebView 多会话隔离 | **采用 AndroidX WebKit 官方 multi-profile**：所有 WebView 只存在于**一个**独立 Web Worker 进程（`:web`）；并行时 N 个 WebView 各自绑定独立 Profile（`slot-0`…`slot-5`，`WebViewCompat.setProfile` + `ProfileStore`），Cookie/WebStorage/Service Worker/缓存按 Profile 隔离；串行只建 1 个 WebView。主进程只做调度/存储/服务/UI。 |
| 并行前提 | 运行时检测 `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)`（WebView 110+）。不支持时强制串行并提示更新 Android System WebView；Android 版本不设额外门槛（仍 `minSdk 26`）。 |
| 文字识别路线 | **主路线：WebView 注入 JS 读取 DOM 文本 + 按文字匹配定位控件**；**兜底：把 WebView 自身渲染位图交给 ML Kit 中文离线 OCR**（不需要录屏/MediaProjection 权限）。规则全部外置为可编辑 JSON。 |
| 并发 | 并行默认 3；范围 1–6（最多 6 个并发槽位 = WebView + Profile）。手机建议 ≤3，平板建议 ≤4。 |
| 浏览器内核 | 系统 WebView（随 Chrome 更新），不引入 GeckoView 等第三方内核。 |
| 本地 HTTP 服务 | NanoHTTPD，内嵌于主进程，默认 `0.0.0.0:8080`；统一 JSON；Token 默认关闭；内置 Mock 站点供自测。 |
| 存储 | Room + SQLite（WAL）；小组密码、账号密码、初始密码、API Token 用 Android Keystore + AES-GCM 字段级加密。 |
| 后台运行 | 前台服务（Android 14+ 用 `specialUse` 类型，避开 `dataSync` 的时长限制）+ 常驻通知（状态/倒计时/暂停/停止）+ 运行期 `PARTIAL_WAKE_LOCK`（可配置）。 |
| 首次执行 | 开始/继续后立即尝试一次，之后按 210 秒间隔。 |
| 失败退避 | 未分发与流程中途失败都按失败减间隔（可配置），成功立即回 210。 |
| 分组/密码 | 新建组时快照当前 N 与默认小组密码；改设置只影响以后新建组。 |
| 槽位会话 | 运行期间保留槽位 Cookie（任务结束只退出登录）；停止服务/切换模式/关闭无痕时清空。 |
| 代码托管（V1.1） | GitHub 公开仓库 `qyl123665408/account-grabber`（`main` 分支）：计划书、源码、`apk/` 发布包与 `update.json` 同库存放；签名密钥与口令只存本地、不入库。 |
| 检查更新（V1.1，M10；V1.2 补充无梯子原则） | **GitHub 只做代码托管与发布源头，App 不访问 GitHub API、不要求梯子**：读静态清单 `update.json`（自有 CDN 优先 → jsDelivr 3 条线路 → raw 兜底，并发取 `versionCode` 最高的一份）；有新版本提示 → DownloadManager 按 `apkUrls` 顺序换线下载 → SHA-256、包名、版本号、签名证书四项校验 → 调系统安装器覆盖安装；清单与 APK 统一使用版本化 tag，避开 `@main` 缓存与 jsDelivr 约 20MB 单文件上限。 |

---

## 1. 技术选型与理由

### 1.1 技术栈

| 层次 | 选型 | 说明 / 理由 |
|---|---|---|
| 语言 | Kotlin 2.x | 协程、Flow；Android 官方主推 |
| UI | Jetpack Compose + Material 3 + Navigation | 响应式布局用 `WindowSizeClass`；手机底部导航，平板/横屏 NavigationRail + 双栏 |
| 异步 | Kotlin Coroutines / Flow | 调度器、状态流、超时与会话管理 |
| 数据库 | Room + SQLite（WAL，KSP） | 持久化、事务、Flow 观察；崩溃/重启/断电不丢数据 |
| 序列化 | kotlinx.serialization | JSON 配置、接口、规则文件 |
| 浏览器 | Android WebView（系统内核） | 权限最少、可后台运行、DOM 文本准确；见 1.2/1.3 |
| WebView 扩展 | AndroidX WebKit（`androidx.webkit:webkit` ≥1.9，取最新稳定版） | 官方 multi-profile 隔离、`WebViewFeature` 能力探测、渲染进程崩溃监听 |
| 文字识别 | 主：DOM 文本匹配；兜底：ML Kit Text Recognition v2 中文（bundled 离线模型） | 无需录屏授权；见 1.3 |
| 本地 HTTP | NanoHTTPD 2.3.1 | 体积小、无 Netty 包袱；Ktor 作为备选 |
| 加密 | Android Keystore AES-GCM（字段级，自实现 Cipher 封装） | 不引入 SQLCipher 原生库；密钥不可导出 |
| 依赖注入 | 轻量手工容器（`AppContainer`）+ ViewModel Factory | 避免 Hilt 代码生成与主/Worker 进程初始化开销，Worker 启动更快 |
| 前台服务 | AndroidX LifecycleService + 前台通知 | 轮询保活、通知操作 |
| 测试 | JUnit + kotlinx-coroutines-test（假时钟）+ 内置 Mock 站点 | 见第 12 节 |

### 1.2 WebView 多会话隔离（核心结论）

**平台事实（决定方案）：**

1. 同一 App 进程内的 WebView 默认共用进程级 `CookieManager`、`WebStorage`、缓存和数据目录；**不绑定 Profile 时，多个 WebView 共享会话，不能当"无痕窗口"**。
2. AndroidX WebKit 提供官方 **multi-profile** API（`androidx.webkit:webkit` 1.9.0+）：`ProfileStore.getOrCreateProfile(name)` 创建/获取 Profile，`WebViewCompat.setProfile(webView, name)` 在加载前绑定；`Profile` 提供专属的 `CookieManager`、`WebStorage`、`ServiceWorkerController` 等，不同 Profile 之间的数据不共享；Profile 按名称持久化，跨进程/重启保留。
3. 该能力由 WebView Provider 实现，用 `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` 判定；公开资料显示需较新 WebView（110+），以运行时检测为准。不支持时调用会抛 `UnsupportedOperationException`。
4. `WebView.setDataDirectorySuffix()`（API 28+，进程级、创建 WebView 前调用）可作为旧 WebView 的兜底，但需要多进程与数据目录管理；本稿将其列为**可选后续扩展**，默认不实现。

**采用方案：单个 Web Worker 进程 + 每槽位独立 Profile**

- Manifest 只声明 **1 个** `android:process=":web"` 的 `WebHostService`（`exported=false`）；主进程永不创建 WebView。
- Worker 进程内按并发数创建 1..N 个隐藏 WebView（串行=1，上限 6）。每个 WebView 在 `loadUrl` 之前绑定独立 Profile `slot-<index>`（`WebViewCompat.setProfile`），Profile 对象通过 `ProfileStore.getOrCreateProfile` 获取，用于清理该槽位数据。
- 连接/初始化时探测 `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)`：
  - 支持 → 允许并行；并发数 N 对应 N 个 WebView + N 个 Profile。
  - 不支持 → 强制串行（1 个 WebView，默认 profile），无痕开关禁用并提示"当前 Android System WebView 不支持多 Profile，请更新后重试"。
- **Worker 进程**：无 UI、不访问数据库、不写业务数据；提供页面原子操作；大对象（快照/页面文本/截图）写共享 `filesDir/ipc/` 文件，IPC 只传路径。
- **主进程**：持有 Room DB、配置、计时器、分组名额、HTTP 服务与 Compose UI；通过绑定 `WebHostService`（`BIND_IMPORTANT | BIND_AUTO_CREATE`，同 UID 通信）下发带 `slot` 的指令。流程编排、识别匹配、重试、落库全部在主进程。
- **崩溃隔离**：Worker 进程崩溃/被回收 → 所有进行中的尝试失败（`WORKER_CRASH`/`WORKER_TIMEOUT`），调度器重启 Worker 并按退避恢复；单个 WebView 渲染进程崩溃用 `WebViewRenderProcessClient`（按 `WebViewFeature` 支持情况启用）检测并只重建该槽位。
- **无痕开关切换**：必须先停止运行。停调度 → 清理并结束 Worker（见 4.8）→ 重建任务集（保留分组进度和已领账号）→ 用户再开始。运行时界面禁用该开关。
- 并发数上限 6 为产品/性能上限（不再受 Manifest 进程数约束）。

**Worker IPC 指令（主进程 → WebHostService）**

统一信封：请求 `{id, slot, type, payload}`，应答 `{id, ok, error?, file?, data?}`；每条指令由主进程设置超时（`stepTimeoutMs` 或 `pageLoadTimeoutMs` 加 2 秒保护），超时即重启 Worker 并标记该尝试 `WORKER_TIMEOUT`。

| 指令 | 请求 | 应答 | 说明 |
|---|---|---|---|
| `ping` | — | `{pid, webViewVersion, profileSupported, backend}` | 存活/就绪与能力探测 |
| `load` | `{url}` | `{finalUrl, title, httpError?}`，超时=页面加载超时 | 等 `readyState=complete` 并静默稳定 |
| `snapshot` | — | 文件路径：节点快照 + 页面文本 + 视口信息 | 主进程解析并匹配 |
| `waitForText` | `{keywords[], timeoutMs}` | `{matched, text?, rect?}` | 只做"等待出现"，用归一化包含匹配 |
| `tapNode` | `{nodeId}` | `{ok, method}` | 对最近一次快照中的节点执行点击 |
| `typeInto` | `{nodeId, value}` | `{ok}` | 聚焦并写入（原生 setter + input/change 事件；失败回退按键注入） |
| `screenshot` | — | 文件路径 | WebView 渲染位图（无头环境可能为空，见风险） |
| `clearSession` | — | `{ok}` | 按 Profile 清理该槽位数据，详见 4.8 |
| `shutdown` | — | — | 主进程先清理，再结束 Worker 进程 |

- 每次 `snapshot` 生成新的节点 id 注册表（按 slot 隔离）；`tapNode`/`typeInto` 使用失效/不可见节点时返回 `STALE_NODE`，主进程重新快照后再试。
- 点击优先使用真实触摸事件（`dispatchTouchEvent`），步骤验证失败的重试可回退到 `element.click()`；输入优先原生 setter + `input/change` 事件（兼容 Vue/React 受控组件）。
- Worker 不负责匹配/决策；主进程把"哪个节点"作为 nodeId 下发，保持识别逻辑单一来源。

**降级策略**

| 环境 | 行为 |
|---|---|
| WebView 支持 MULTI_PROFILE（WebView 110+） | 完整支持串行与无痕并行。 |
| WebView 不支持 MULTI_PROFILE（旧版 WebView） | 强制串行（1 个 WebView/默认 profile），并行开关禁用并提示更新 Android System WebView；串行仍可用。 |
| 内存紧张/进程被回收 | 自动回归低并发；降级事件写入日志并在界面提示。 |
| 无头 WebView 离屏加载/截图不稳定（真机验证项） | 若验证失败，退路：用不可见 Activity 承载 WebView（需另验证）或退化为串行。**不假装支持**，验证方法见第 12 节。 |
| 旧 WebView 也需要并行（可选后续） | 追加"多进程 + `setDataDirectorySuffix`"后端（API 28+）；接口 `IsolationBackend` 预留，当前不实现。 |

**隔离验证方法（必测）**

1. 启动内置 Mock 站点，每个浏览器会话返回并显示一个唯一 sessionId 和独立账号。
2. 并行 3 槽位同时领取：断言三份 sessionId/账号各不相同；在 A 登录、B 不登录互不影响；在 A 点击退出后 B 仍保持登录。Mock 服务端记录每个会话的 Cookie 与状态，可核对。
3. 停止/切换模式后再启动，槽位 Profile 数据已被清空（全新 sessionId）；不清理而重启 App 时，同一 Profile 的持久 Cookie 应保留。
4. 验证 `WebViewFeature.MULTI_PROFILE` 支持情况与 Profile 隔离范围（Cookie、localStorage、Service Worker、缓存）；真机做一次"无头 WebView 离屏加载 + `evaluateJavascript` + 渲染截图"稳定性测试。
5. 用 debug 选项强制 `isolationBackend=serial`，确认并行开关禁用且串行正常。

**替代方案比较**

| 方案 | 隔离性 | 评价 |
|---|---|---|
| 同进程多 WebView 共用默认 profile | 不隔离，只能串行 | 不选 |
| **androidx.webkit multi-profile（每 WebView 独立 Profile）** | 真隔离（profile 级 Cookie/存储/Service Worker/缓存），官方 API | **选** |
| 多进程 + `setDataDirectorySuffix`（API 28+） | 真隔离，但需多进程与数据目录管理 | 备用/后续扩展（旧 WebView 需要并行时） |
| 引入 GeckoView/自编译 Chromium | 可隔离，但体积大、实现与维护成本高、系统版本兼容复杂 | 不选 |
| 系统 Chrome + ADB/无障碍驱动 | 依赖外部设备与连接，后台受限 | 不选 |

> 限制说明：并行隔离是**浏览器状态**隔离，不是 IP/设备隔离。若网站按 IP 或账号维度限流，并行不会增加可领取数量。

### 1.3 文字识别路线

需求要求"通过识别页面/屏幕上的文字定位控件，不硬编码坐标或固定 CSS 选择器"，并优先 WebView 页面文本。方案：

**路线 A（主）：DOM 文本识别 + 文本锚点操作**

- Worker 注入脚本采集**可见文本快照**（JSON）：视口信息、`pageText`、节点数组。每个节点含 `id`（本次快照内递增）、`text`、`tag`、`type`、`rect`（相对视口 CSS 像素）、`visible`、`enabled`、`editable`、`inputValue`（密码只返回长度/占位）。不依赖 id/class/CSS 选择器，也不使用固定屏幕坐标。
- 匹配规则来自 `rules.json`：关键词（精确 > 前缀 > 包含）、正则；把"账号/密码/登录/系统设置/修改密码/原密码/新密码/确认密码/退出登录"等文案和提取正则全部外置，网站改版只改 JSON。
- 匹配与排序（主进程 `TextMatcher`）：
  1. 归一化：trim、折叠空白、去零宽字符、统一全/半角冒号；
  2. 按规则优先级产生候选；
  3. 过滤不可见/禁用节点（可见性用 `getClientRects()/rect + computedStyle`，不要只看 `offsetParent`——fixed 弹窗内 `offsetParent` 为 null，会误判）；
  4. 打分：精确 100 / 前缀 80 / 包含 60 / 正则 50，同分优先按钮/链接/输入控件、再优先面积小且上方、最后按节点 id；
  5. 表单标签与输入框关联：`for`、`aria-labelledby`、嵌套、相邻 DOM、同行对齐等通用启发式（标签文案来自规则）。
- 点击：JS 侧 `scrollIntoView` → 真实触摸事件（坐标换算用 `webViewWidth / visualViewport.width` 现算缩放，不硬编码 density）→ 步骤成功后继续；失败重试时回退 `element.click()`。
- 输入：聚焦 → 原生 setter + `input/change` 事件写入；失败回退聚焦后按键注入。
- 坐标不使用固定值；所有定位都经由"文案匹配 → 节点 → 控件"。

**路线 B（兜底）：WebView 位图 + ML Kit OCR**

- 页面文本中取不到目标时（Canvas 绘制、图片、跨域 iframe、字体反爬等），把 WebView 渲染为 Bitmap，用 ML Kit 中文离线文字识别，按识别块坐标定位并点击。
- **不需要 MediaProjection/录屏权限**：内容全部渲染在自己的 WebView 里，截图对象是 WebView 自身位图。
- 输入仍依赖页面存在可聚焦的 DOM 输入框；如果整个站点是纯 Canvas 交互，则无法可靠完成输入与自动改密，属于已知限制（见第 11 节）。
- 若 WebView 处于无头状态、`draw()` 取不到内容：本次判失败并留证，不会静默改用更高权限方案。

**路线 C（可选，默认关闭）：系统屏幕 OCR**

- 通过 MediaProjection 截屏 + ML Kit，需要每次会话用户授权，Android 14+ 还需 `mediaProjection` 类型前台服务与对应权限。只保留接口和配置开关，不默认启用。

**切换与留证**

- `RecognitionPort` 接口 + `ocrMode = auto | dom | ocr`。`auto`：DOM 优先，连续识别失败达到阈值时本次尝试切 OCR。
- 每步失败保存：截图 + 页面文本 + 节点快照摘要 + 步骤名 + 时间 + `attempt_id`，写日志并关联分组/任务。

**WebView 关键设置**

| 设置 | 值 | 理由 |
|---|---|---|
| Profile 绑定 | 构造 WebView 后、`loadUrl` 前调用 `WebViewCompat.setProfile(webView, "slot-N")`；不支持 `MULTI_PROFILE` 时跳过 | 让该 WebView 使用独立 Profile |
| `javaScriptEnabled` | true | 需要注入脚本读取 DOM/操作控件 |
| `domStorageEnabled` | true | 站点可能用 localStorage/IndexedDB |
| `setAcceptThirdPartyCookies` | true | 兼容跳转/嵌入页；每槽位有独立 Cookie jar |
| 缩放手势 | 关闭（`setSupportZoom(false)` 等） | 固定缩放，点击坐标换算稳定 |
| `useWideViewPort` / `loadWithOverviewMode` | true / false | 按移动端 viewport 布局；坐标用实时缩放换算 |
| `mixedContentMode` | `MIXED_CONTENT_COMPATIBILITY_MODE` | 兼容站点混合内容 |
| `setSupportMultipleWindows` | false | 避免弹窗脱离受控会话（`target=_blank` 在当前页打开） |
| `allowFileAccess` / `allowContentAccess` | false | 最小攻击面 |
| 缓存 | `LOAD_DEFAULT` | 常规行为 |
| `setMediaPlaybackRequiresUserGesture` | true | 无需自动播放 |
| User-Agent | 保持默认（可配置覆盖） | 避免被站点识别为异常 UA |
| `setWebContentsDebuggingEnabled` | 仅 debug 构建开启 | 便于真机调试 |
| `setBackgroundColor` | 白色 | 无头渲染时内容可见 |

### 1.4 其他关键选型

- **不调用任何未公开后台接口**：所有操作通过浏览器页面完成；只使用 WebView 加载页面和读取页面文本。
- **HTTP 服务**：NanoHTTPD（纯 Java，体积小）；JSON 用 kotlinx.serialization。Ktor Server 备选但体量大，暂不采用。
- **计时**：`System.currentTimeMillis()` 持久化 `nextRunAt`（跨重启/断电），用 `SystemClock.elapsedRealtime()` 做进程内单调修正；时间到来由前台服务内协程触发。
- **保活**：前台服务 + 运行期 `PARTIAL_WAKE_LOCK`（`keepAwake=true` 默认）。关闭该选项时用 `AlarmManager.setAndAllowWhileIdle` 唤醒（Doze 下可能延迟数分钟），**不申请精确闹钟权限**。
- **导出**：Android 10+ 写 MediaStore Downloads，Android 8/9 用 SAF；分享用 FileProvider；全程不需要存储权限。
- **网络与明文**：目标站点与 Mock 若为 HTTP，Android 9+ 默认禁止明文，需在 Manifest 允许（见 9.2）；设置页对 `http://` 地址给出安全提示。
- **UI**：Compose + `WindowSizeClass`；不做 WebView 实时预览（后台/离屏 WebView 下不可靠），改为在日志中查看失败截图。
- **检查更新（V1.1，V1.2 修订）**：**更新不用梯子**——只用国内可直连的静态文件（自有 CDN/对象存储优先，jsDelivr 三节点次之，raw/代理兜底），不调用 GitHub API；DownloadManager 按 `apkUrls` 顺序换线下载 + 安装前四项校验（SHA-256、包名、版本号、签名证书）；清单与 APK 统一版本化 tag，详见第 16 节。

### 1.5 关键实现约束

1. 不硬编码坐标、id、class、CSS 选择器；定位只走"文案匹配 → 节点 → 控件"。
2. 所有等待都有超时；禁止无限 `sleep`；页面等待以"识别到目标文案"或显式超时为准。
3. 主进程不创建 WebView；Worker 不访问数据库；数据只由主进程按事务写入。
4. 失败即留证：步骤名 + 截图 + 页面文本 + 时间 + attempt_id；日志不记录明文密码。
5. 名额用"预留"机制，并行下绝不超领；组满立即停滞。
6. 同一时刻只允许一个未满的 ACTIVE/PAUSED 分组。
7. 暂停/停止/组满必须可取消正在进行的协程与 Worker 指令，不能卡住状态机。
8. 接口统一 JSON 信封与错误码；配置/规则文件带版本号并可校验。
9. 并行隔离只使用 Profile：WebView 构造后、`loadUrl` 前绑定；不得用"清空全局 Cookie"模拟并行。
10. 能力检测必须在实际运行的 WebView 环境执行（`WebViewFeature.MULTI_PROFILE`），UI 与调度以检测结果为准。
11. 检查更新只读取网络静态清单并下载 APK，不修改业务数据、不阻塞调度；安装前必须完成 SHA-256、包名、版本号、签名证书四项校验，任一失败即删除更新包并中止，不提供跳过开关。

---

## 2. 模块划分

| 模块 | 职责 | 主要依赖 |
|---|---|---|
| `:core-model` | 数据类、枚举、状态机定义、结果类型、`PageGateway` 接口与快照模型 | — |
| `:core-config` | 配置与规则 JSON 的默认值、读写、校验、迁移 | core-model |
| `:core-data` | Room Entity/DAO/DB、Repository、字段加密、证据文件、导出 | core-model |
| `:engine-web` | Worker 内 WebView 页面实现、JS 注入脚本、快照生成、点击/输入、会话清理 | core-config, core-model |
| `:engine-recognition` | `RecognitionPort`、DOM 识别、ML Kit OCR、文本匹配、标签-输入框关联 | core-model, engine-web(数据模型) |
| `:engine-flow` | 单任务状态机、各步骤实现、重试策略、失败分类、留证 | core-model, core-data, engine-recognition |
| `:engine-scheduler` | 退避策略、分组名额/停滞、暂停/继续/立即执行、任务恢复、槽位管理、Worker IPC 客户端 | engine-flow, core-data, worker(协议) |
| `:worker` | 单个 WebHostService（`:web` 进程）、多 WebView 会话注册表、Messenger 协议、Profile 绑定与清理 | engine-web, core-model |
| `:server` | NanoHTTPD 路由、JSON 响应、鉴权、Mock 站点与 Mock 控制接口 | core-data, engine-scheduler |
| `:core-update` | 更新清单拉取与解析、版本比较、自动检查节流、下载、安装前校验、安装引导（V1.1） | core-model |
| `:app` | Application、MainActivity、Compose 各页面、DI 组装、前台服务 | 全部 |

依赖方向：`app → ui/server/scheduler/update → flow → recognition → web → config/data → model`；`worker → web → model`。识别适配层、流程编排层、调度层、存储层、接口层、更新层六层分离，替换网站地址/规则只需改配置。

---

## 3. 工程目录结构

```text
account-grabber/                          # GitHub 仓库根目录（qyl123665408/account-grabber）
├─ README.md                              # 项目说明、当前版本、下载与文档入口
├─ LICENSE                                # MIT
├─ .gitignore                             # 排除构建产物、*.jks/*.keystore、keystore.properties；允许 apk/*.apk
├─ update.json                            # 更新清单（V1.1，发版时更新，未发版前可不提交）
├─ apk/                                   # 发布用 APK：AccountGrabber-v<版本>.apk（历史版本保留）
├─ Projectplan/                           # InitialProjectProposal.md、Projectplan1.0.md（本计划书）
├─ settings.gradle.kts
├─ build.gradle.kts
├─ gradle/libs.versions.toml              # 版本目录
├─ app/
│  ├─ build.gradle.kts
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ assets/rules_default.json        # 默认识别规则
│     ├─ res/xml/network_security_config.xml
│     ├─ res/...
│     └─ java/com/<org>/accountgrabber/
│        ├─ App.kt                        # Application 初始化（主/Worker 进程分支）
│        ├─ MainActivity.kt
│        ├─ di/AppContainer.kt
│        ├─ service/AutomationService.kt  # 前台服务、通知、调度生命周期
│        └─ ui/{control,groups,accounts,logs,export,settings}/
├─ core-model/src/main/java/.../model/
│  ├─ Group.kt Account.kt Task.kt Config.kt LogEntry.kt Evidence.kt
│  ├─ Enums.kt                            # 状态/结果/失败类型
│  └─ page/{PageGateway.kt, PageSnapshot.kt, PageNode.kt, PageRect.kt}
├─ core-config/src/main/java/.../config/
│  ├─ AppConfigStore.kt RulesStore.kt Rules.kt RuleValidator.kt
├─ core-data/src/main/java/.../data/
│  ├─ db/{AppDatabase.kt, entity/*.kt, dao/*.kt}
│  ├─ repo/{GroupRepository.kt, AccountRepository.kt, TaskRepository.kt, LogRepository.kt}
│  ├─ crypto/FieldCipher.kt               # Keystore AES-GCM
│  ├─ evidence/EvidenceStore.kt
│  └─ export/Exporter.kt
├─ engine-web/src/main/java/.../web/
│  ├─ WebPage.kt                          # WebView 操作实现（仅 Worker 使用）
│  ├─ DomScripts.kt DomSnapshotFactory.kt
│  ├─ TouchDispatcher.kt InputDispatcher.kt
│  └─ SessionCleaner.kt
├─ engine-recognition/src/main/java/.../recognition/
│  ├─ RecognitionPort.kt DomTextRecognizer.kt OcrRecognizer.kt
│  ├─ TextMatcher.kt FieldAssociator.kt
├─ engine-flow/src/main/java/.../flow/
│  ├─ ClaimFlow.kt ClaimStateMachine.kt RetryPolicy.kt FailureClassifier.kt
│  ├─ TraceRecorder.kt
│  └─ steps/{PrepareStep, AwaitDistributionStep, LoginStep, OpenSettingsStep,
│             ChangePasswordStep, VerifyStep, LogoutStep, SaveStep}.kt
├─ engine-scheduler/src/main/java/.../scheduler/
│  ├─ Scheduler.kt BackoffPolicy.kt GroupGate.kt TaskRegistry.kt
│  ├─ SlotManager.kt WorkerConnection.kt RemotePageGateway.kt SchedulerState.kt
├─ worker/
│  ├─ src/main/AndroidManifest.xml        # 声明单个 WebHostService（android:process=":web"）
│  └─ src/main/java/.../worker/
│     ├─ WebHostService.kt WebHost.kt WorkerProtocol.kt
│     └─ WebSessionRegistry.kt ProfileIsolation.kt
├─ server/src/main/java/.../server/
│  ├─ ApiServer.kt Routes.kt JsonResponses.kt
│  ├─ MockSite.kt MockState.kt
├─ core-update/src/main/java/.../update/   # V1.1 检查更新
│  ├─ UpdateManifest.kt VersionComparator.kt UpdateChecker.kt
│  ├─ UpdateThrottle.kt ApkVerifier.kt UpdateDownloader.kt UpdateInstaller.kt
└─ 测试目录
   ├─ engine-scheduler/src/test/...      # 退避/名额/暂停（假时钟）
   ├─ engine-recognition/src/test/...    # 匹配/提取正则
   ├─ core-config/src/test/...           # 配置校验
   ├─ core-update/src/test/...           # 版本比较/清单解析/多线路取最高/节流（V1.1）
   └─ core-data/src/androidTest/...      # Room 迁移/持久化
```

> 签名密钥与口令放仓库外本地目录（如 `E:\develop\ai项目\账号批量注册以及保存账密\keystore\`），`.gitignore` 排除 `*.jks`、`*.keystore`、`keystore/keystore.properties`，**绝不入库**；首个 Release 使用后永久固定同一签名。

---

## 4. 状态机与流程

### 4.1 全局调度状态

```text
BOOT
 └─→ RESTORE_DB（从数据库恢复分组、任务、配置）
       ├─ 有 ACTIVE/PAUSED 分组且 autoResumeOnLaunch=true → RUNNING
       └─ 否则 → IDLE
IDLE ──(用户点"开始"/HTTP)──→ RUNNING
RUNNING ──(暂停)──→ PAUSED ──(继续)──→ RUNNING（保留各任务剩余时间）
RUNNING ──(分组成功数 == sizeLimit)──→ STAGNATED
STAGNATED ──(用户点"继续下一组"/HTTP continue)──→ RUNNING（新建 ACTIVE 组）
RUNNING/PAUSED/STAGNATED ──(停止服务)──→ STOPPED
STOPPED ──(开始)──→ RUNNING（恢复当前未满分组）
```

- 停滞期：所有任务停止调度，界面显示"已满一组，等待继续"；不点继续不会自动开下一组。
- 暂停：记录每个任务剩余毫秒数，继续时从剩余时间恢复；当前未满组状态置 PAUSED，继续时恢复 ACTIVE。
- 停止服务：取消运行中的协程/指令 → 清理各槽位 Profile 数据 → 结束 Web Worker 进程 → 关闭 HTTP 服务；数据库数据保留。
- 首次开始若没有任何 ACTIVE/PAUSED 分组：自动创建"分组 1"（快照当前 N 与默认小组密码）；默认小组密码为空时禁止开始并提示先设置。

### 4.2 单任务状态机

每个任务（串行 1 个，并行每槽位 1 个）独立运行：

```text
WAIT(倒计时)
  │ 到期 / "立即执行"
  ▼
PREPARE(确认会话可用、按需清理异常登录态、加载 baseUrl)
  ▼
AWAIT_DISTRIBUTION(等待分发结果，窗口 waitAfterLoadMs)
  ├─ 识别到账号+初始密码 ─→ LOGIN
  └─ 超时/未分发 ─→ FAIL(NO_DISTRIBUTION)
LOGIN(识别账号/密码输入框、填入、点登录、等成功标志)
  ▼
OPEN_SETTINGS(点"系统设置")
  ▼
CHANGE_PASSWORD(点"修改密码"、填原密码/新密码/确认密码、提交、等成功提示)
  ▼
LOGOUT(点"退出登录"、等未登录标志)
  ▼
SAVE_SUCCESS(事务：写账号 success + 校验组满)
  │ 成功：interval=210，nextRunAt=now+210
  ▼
WAIT

任一步失败 ─→ 步骤重试(≤ retryCount)
  ├─ 重试成功 → 继续后续步骤
  └─ 重试耗尽 ─→ 记录证据 → SAVE_FAILED(账号记 failed，未拿到账号则只记失败日志)
                 → 尽力退出/清理异常登录态 → FAIL
FAIL ─→ 按 4.5 计算间隔 ─→ WAIT
```

### 4.3 单次领取步骤与判定

| 步骤 | 动作 | 成功判定 |
|---|---|---|
| 0 | 加载网站首页后预检：若已是登录态（异常残留），先退出；退出失败则清理槽位会话并重新加载 | 稳定在未登录/分发态 |
| 1 | 等待页面稳定与分发区出现 | `readyState=complete`、DOM 静默、出现分发标记 |
| 2 | 从 `pageText` 提取账号、初始密码 | 正则命中且两者均非空（规范化为去空格/去全角冒号） |
| 3 | 填账号/初始密码并登录 | 出现"系统设置"或"退出登录"等登录后标志 |
| 4 | 点"系统设置"→"修改密码" | 出现原密码/新密码/确认密码字段 |
| 5 | 填原密码、小组密码（两次）并提交 | 出现"修改成功"类提示 |
| 6 | 退出登录 | 出现登录入口等未登录标志 |
| 7 | 落库 | 事务写入账号成功记录，状态 success，时间、分组、来源任务/槽位、attempt_id |

- 第 2 步的提取规则完全来自 `rules.json`（`distribution.accountRegex/passwordRegex`）。
- 回退：`logout` 失败时，下次任务开始前强制清理槽位会话，避免残留登录态。
- 若某步骤需要先展开菜单/弹窗，按 `settings.entryKeywords` 等逐层匹配；必要时在规则里补充多级关键词。
- 提取到账号后若后续步骤失败：写 failed 账号记录（含账号、初始密码、失败步骤、证据日志），不写 success；该账号可能已被网站消耗，保留数据供人工补救。

### 4.4 等待、重试与超时

- 页面加载超时 `pageLoadTimeoutMs` 默认 20s；步骤动作/等待超时 `stepTimeoutMs` 默认 10s；加载后等待分发 `waitAfterLoadMs` 默认 5s；DOM 静默窗口 `settleQuietMs` 默认 500ms。
- 每个步骤总尝试次数 = `retryCount + 1`（默认 3）。重试用尽才判该步失败；最终失败时采集证据（截图、页面文本、快照）。
- 加载失败按重试次数重新加载；页面验证失败重新取快照；节点失效（`STALE_NODE`）自动重取快照一次，不计入步骤重试。
- "未识别到分发"只在等待窗口结束后判定；窗口内页面有变化可延长（可配）；不无限等待。
- 任何等待/指令都带超时，协程取消可立即中止；Worker 超时视为崩溃级失败。

### 4.5 退避与轮询（需求 M3）

默认参数：初始 210 秒、步长 30 秒、下限 60 秒（均可改，保存时校验：`min>0`、`init>=min`、`step>0`）。

```text
task.intervalSec 初始 = config.intervalInitSec (210)
task.nextRunAt 初始 = now（开始后立即首次尝试，已确认）

onSuccess(task):
    task.intervalSec = config.intervalInitSec          // 立刻恢复 210
    task.nextRunAt   = now + task.intervalSec*1000

onFailure(task, type):
    if (type == NO_DISTRIBUTION || config.backoffOnFlowFailure)
        task.intervalSec = max(config.intervalMinSec,
                               task.intervalSec - config.intervalStepSec)
    task.nextRunAt = now + task.intervalSec*1000
```

- 连续未分发：210 → 180 → 150 → 120 → 90 → 60 → 60 …（封底不再减）。
- 任一成功立刻回到 210。
- 串行/并行规则相同，每条任务各持一份 interval/nextRunAt（并行模式互不影响）。
- "立即执行一次"：把所有任务 `nextRunAt` 设为 now 并唤醒调度；结果按上面规则正常计算。
- "暂停/继续"：冻结/恢复剩余时间，不改 interval。
- 配置里修改间隔参数后，从下一次计算开始对所有任务生效。

### 4.6 分组、名额与停滞（需求 M4）

- 同时只允许一个 `ACTIVE`/`PAUSED` 分组（正在领取的组），其他组为 `COMPLETED`。
- 新建分组时**快照**当时的 `groupSize` 为 `sizeLimit`、当时的默认小组密码为 `groupPassword`；之后改设置只影响以后新建的组，不回溯修改旧组（满足"互不覆盖"；已确认）。
- **名额预留**：任务开始前先占位，保证并行时不超领：

```text
remaining        = group.sizeLimit - group.successCount
availableToStart = remaining - inFlightReservations
if remaining <= 0        → enterStagnated()
if availableToStart <= 0 → 该任务本轮不启动，等待占用释放
否则 → 占用一个名额，执行领取；成功则提交并释放，失败则释放
```

- 组内成功数达到 `sizeLimit`：进入 STAGNATED，所有任务停止、通知与界面提示"已满一组，等待继续"。
- "继续下一组"：新建 ACTIVE 分组（名称自动生成，可改名），所有任务 interval 重置为初始值、`nextRunAt=now`（已确认），开始领取；新组快照当前 N 与默认小组密码（为空则要求先设置）。
- 组内失败记录不占名额。
- 修改 N：只影响后续新建组；已有组大小不变。N 校验范围 1–500，默认 10。
- 删除分组：二次确认后级联删除其账号与失败记录；当前 ACTIVE/PAUSED 组不能直接删（需先停止）。
- 分组可改名、查看进度（已领/上限）、查看/导出账号、查看/修改该组密码（只影响该组之后领取的账号）。

### 4.7 重启恢复与并发变更

- 每个任务的状态、interval、nextRunAt 持久化；前台服务重启或 App 重新打开后从 DB 恢复。
- 若恢复时 `nextRunAt` 已过期：立即执行一次。
- 未满分组继续留在 ACTIVE/PAUSED；停滞状态（满组）恢复为 STAGNATED，等待用户继续。
- 服务被系统杀死后由 `START_STICKY` 尝试重启；手动停止后不自动重启。
- 重启后不恢复运行中已中断的那次流程（按失败/放弃处理，记日志）；不会生成不完整成功记录。
- 并发变更：并行模式减少数量时，多余任务在当前尝试结束后回收；增加数量时新任务以初始间隔、`nextRunAt=now` 启动。运行时修改并发需先暂停（保存后提示生效方式）；切换模式必须先停止。
- Worker 进程重启后，未完成尝试记失败并从数据库恢复；WebView 重新绑定原 Profile（持久数据仍在）。

### 4.8 槽位会话生命周期

| 事件 | 槽位 WebView（Worker 内） | 槽位 Profile 数据（Cookie/存储/缓存） |
|---|---|---|
| 开始/继续 | 创建或复用，绑定 `slot-i` Profile | 新槽位为空；老槽位延续 |
| 任务成功（已退出登录） | 保留 | 保留（登录态已由退出步骤移除） |
| 到点未分发（NO_DISTRIBUTION） | 保留 | 保留（仍是未登录访客） |
| 流程中途失败且退出确认成功 | 保留 | 保留 |
| 流程中途失败且可能残留登录态 | 销毁并重建该槽位 WebView | **清空**（防残留） |
| 暂停 | 保留 | 保留 |
| 停滞（组满） | 保留（可配置空闲回收） | 保留 |
| 点击"继续下一组" | 复用 | 保留 |
| 停止服务 / 关闭无痕 / 切换模式 | 结束全部 WebView 与 Worker | **清空各槽位 Profile** |
| Worker 被系统杀死后重启 | 重建 WebView 并重新绑定 Profile | 持久数据保留，仅内存会话 Cookie 丢失 |
| 单个渲染进程崩溃 | 只重建该槽位 WebView | 保留 |
| WebView 不支持 MULTI_PROFILE | 只保留槽位 0 的默认 profile WebView | 无并行槽位，无隔离需求 |

`clearSession(slot)` 清理清单（Profile 后端优先）：
- JS：注销 Service Worker、删除 CacheStorage、清 IndexedDB/localStorage/sessionStorage；
- 通过该 `slot` 绑定的 `Profile` 调用 `profile.getCookieManager().removeAllCookies()` + `flush()`、`profile.getWebStorage().deleteAllData()`、`profile.getServiceWorkerController()` 相关清理；
- `webView.clearCache(true)`、`clearHistory()`、`clearFormData()`；
- `WebViewDatabase.clearFormData()` + `clearHttpAuthUsernamePassword()` 作为全局兜底（默认 profile/串行降级时使用）；
- 清理完成后：失败残留场景销毁并重建该槽位 WebView；停止/切换场景清理全部槽位后结束 Worker 进程。

> 说明 1：不再按任务结束清空 Profile（已确认默认）。网站"退出后需等一段时间才能再分发"很可能依赖会话状态，每个任务结束就清空会改变网站行为；"流程结束后登录态不残留"由退出步骤与失败时清空保证。`clearSlotOnTaskEnd=false`。
> 说明 2：不把 `ProfileStore.deleteProfile` 作为主清理手段（它要求没有存活的 WebView，并存在内存状态限制/异步删除）；清空 Profile 数据并重建 WebView 足够，必要时可在停止服务后评估删除。

### 4.9 失败分类

| 类型 | 含义 | 是否减间隔（默认） | 记录 |
|---|---|---|---|
| `NO_DISTRIBUTION` | 到点打开页面后未识别到分发账号 | 是 | 失败日志 + 截图/页面文本，不写账号行 |
| `EXTRACT_FAILED` | 页面有内容但账号/密码正则提取失败 | 是 | 失败日志 + 证据 |
| `LOGIN_FAILED` | 填账号/初始密码或点登录失败 | 是 | failed 账号（含账号、初始密码）+ 证据 |
| `CHANGE_PASSWORD_FAILED` | 改密失败/无成功提示 | 是 | failed 账号（含初始密码）+ 证据 |
| `LOGOUT_FAILED` | 退出后未见未登录标志 | 是 | failed 账号 + 证据，强制清理会话 |
| `WORKER_CRASH`/`WORKER_TIMEOUT`/`NETWORK_ERROR`/`UNKNOWN` | 进程崩溃/超时、网络异常、其他 | 是 | 失败日志 + 证据 |

`backoffOnFlowFailure=true` 为已确认默认（流程中途失败也按失败减间隔）。失败账号记录保留初始密码（`keepInitPassword=true`）供人工补救；只有完整成功并确认退出后才写 success。

---

## 5. 数据设计

### 5.1 数据表（Room / SQLite）

**groups**

| 列 | 类型 | 说明 |
|---|---|---|
| id | INTEGER PK AUTOINCREMENT | |
| name | TEXT NOT NULL | 可改名 |
| group_password_cipher | BLOB NOT NULL | 该组密码（AES-GCM，创建时快照） |
| size_limit | INTEGER NOT NULL | 创建时快照的 N |
| status | TEXT NOT NULL | ACTIVE / PAUSED / COMPLETED |
| created_at | INTEGER NOT NULL | epoch ms |
| completed_at | INTEGER NULL | 组满时间 |

**accounts**

| 列 | 类型 | 说明 |
|---|---|---|
| id | INTEGER PK AUTOINCREMENT | |
| group_id | INTEGER NOT NULL FK→groups.id ON DELETE CASCADE | |
| username | TEXT NOT NULL | 账号 |
| password_cipher | BLOB NULL | 小组密码（成功后必填） |
| init_password_cipher | BLOB NULL | 初始密码（可选保留） |
| status | TEXT NOT NULL | SUCCESS / FAILED |
| created_at | INTEGER NOT NULL | 领取时间 |
| source_task_id | INTEGER NULL | 来源任务 |
| source_slot | INTEGER NULL | 来源槽位 |
| attempt_id | TEXT NULL | 本次领取尝试 id（关联日志/证据） |
| failure_step | TEXT NULL | 失败步骤 |
| last_error | TEXT NULL | 失败原因 |
| evidence_log_id | INTEGER NULL | 证据日志 |

索引：`(group_id, status)`、`username`、`attempt_id`。

**tasks**

| 列 | 类型 | 说明 |
|---|---|---|
| id | INTEGER PK AUTOINCREMENT | |
| mode | TEXT NOT NULL | SERIAL / PARALLEL |
| slot_index | INTEGER NOT NULL | 0..5（串行为 0） |
| state | TEXT NOT NULL | IDLE/WAITING/PREPARE/.../FAILED |
| interval_sec | INTEGER NOT NULL | 当前轮询间隔 |
| next_run_at | INTEGER NULL | 下次执行时间（epoch ms） |
| last_attempt_id | TEXT NULL | |
| last_result | TEXT NULL | SUCCESS / FAILED / NO_DISTRIBUTION |
| last_result_at | INTEGER NULL | |
| last_step | TEXT NULL | |
| updated_at | INTEGER NOT NULL | |

**configs**（单行，id=1；默认值见第 8 节）

字段：`base_url, interval_init_sec, interval_step_sec, interval_min_sec, group_size, concurrency, incognito, retry_count, http_port, http_bind_lan, api_token_cipher, ocr_mode, page_load_timeout_ms, wait_after_load_ms, step_timeout_ms, settle_quiet_ms, keep_awake, auto_resume_on_launch, backoff_on_flow_failure, first_run_immediately, keep_init_password, clear_slot_on_task_end, evidence_retention_days, default_group_password_cipher, rules_file, mock_enabled, isolation_backend, update_check_enabled, update_check_interval_hours, update_last_check_at, update_skipped_version_code, update_cdn_base_url, update_manifest_url`（最后 6 个为 V1.1/V1.2 检查更新新增，见 16.7）。

**logs**

| 列 | 类型 | 说明 |
|---|---|---|
| id | INTEGER PK AUTOINCREMENT | |
| time | INTEGER | epoch ms |
| level | TEXT | DEBUG/INFO/WARN/ERROR |
| group_id | INTEGER NULL | |
| task_id | INTEGER NULL | |
| attempt_id | TEXT NULL | 一次领取尝试的 id |
| slot_index | INTEGER NULL | |
| step | TEXT | PREPARE/LOGIN/... |
| message | TEXT | 已脱敏，不含明文密码 |
| screenshot_path | TEXT NULL | 证据 png |
| page_text_path | TEXT NULL | 证据 txt |
| detail_json | TEXT NULL | 结构化详情（脱敏） |

索引：`(time)`、`(group_id, task_id)`、`(attempt_id)`。

### 5.2 加密、脱敏与备份

- 加密字段：`group_password_cipher`、`password_cipher`、`init_password_cipher`、`api_token_cipher`、`default_group_password_cipher`。算法 AES/GCM/NoPadding，每次随机 IV，密钥存 Android Keystore（不可导出）。
- 日志脱敏：message/detail 中不出现明文密码；账号按需部分打码；错误信息只写步骤与原因。
- 证据文件（截图/页面文本）可能含明文密码，保存在应用私有目录；保留期由 `evidenceRetentionDays`（默认 7 天）与数量上限控制，启动时清理；导出日志默认不含截图，可选打包。
- 界面默认隐藏密码，点击眼睛或复制时才显示；剪贴板提示可能被其他应用读取。
- `allowBackup=false`（或备份规则排除 DB 与证据），避免换机后密文无法解密/数据泄露。卸载后密钥销毁，旧数据不可解密。
- 说明写入 App 内"设置-安全说明"：Root/已解锁设备无法保证绝对安全。

### 5.3 证据文件

```text
files/evidence/<yyyyMMdd>/<attemptId>_<step>_<timestamp>.png
files/evidence/<yyyyMMdd>/<attemptId>_<step>_<timestamp>.txt
files/ipc/<requestId>/...        # Worker → 主进程的临时快照/截图，处理完删除
files/rules.json
```

- 日志列表点开可看截图 + 页面文本；支持导出日志（JSON/TXT，可选 zip 带截图）。
- `attemptId` 格式建议 `yyyyMMddHHmmss-<slot>-<short uuid>`。

---

## 6. 外部 HTTP 接口（需求 M6）

- 服务随前台服务/App 运行启动，监听 `0.0.0.0:<port>`（默认 8080，可配置 1024–65535）；设置页显示当前局域网访问地址（`NetworkInterface` 列出各网卡 IP）。
- 生命周期：与前台服务一致；暂停/停滞时仍可用；停止服务时关闭。端口被占用：记录错误、通知提示、自动化继续，设置页可改端口后重启服务。
- 统一 JSON：
  - 成功：`{"ok":true,"data":...}`
  - 失败：`{"ok":false,"error":{"code":"...","message":"..."}}`
- 鉴权：默认无 Token（已确认，仅局域网使用）；设置填写 `apiToken` 后所有请求需带 `X-Api-Token`，否则 401。设置页给出明文风险提示。
- 请求处理在服务线程解析，调度操作切换到主进程协程并等待结果（带超时）。

| 方法 | 路径 | 参数 | 说明 |
|---|---|---|---|
| GET | `/groups` | — | 分组列表（含进度、状态、大小、组密码？默认含） |
| GET | `/groups/{id}/accounts` | `page`（默认1）、`pageSize`（默认50，最大200）、`status`（`success` 或 `failed`，可选） | 某分组账号，分页 |
| GET | `/status` | — | 模式、当前分组、已领数量、倒计时、是否停滞、并发任务状态、隔离后端/能力 |
| POST | `/groups/{id}/continue` | — | 继续：恢复暂停/新建下一组 |
| GET | `/health` | — | 服务存活与版本（扩展）：`{status, versionName, versionCode, serverTime}`（V1.1 补充版本字段） |

**GET /status 示例**

```json
{
  "ok": true,
  "data": {
    "mode": "parallel",
    "isolationBackend": "profile",
    "incognito": true,
    "running": true,
    "stagnated": false,
    "currentGroup": { "id": 3, "name": "分组 3", "claimed": 4, "sizeLimit": 10 },
    "nextRunAt": 1766500000000,
    "countdownSec": 143,
    "concurrency": 3,
    "tasks": [
      { "slot": 0, "state": "WAITING", "intervalSec": 210, "nextRunAt": 1766500000000, "countdownSec": 143, "lastResult": "success" },
      { "slot": 1, "state": "WAITING", "intervalSec": 180, "nextRunAt": 1766499900000, "countdownSec": 43, "lastResult": "no_distribution" }
    ],
    "serverTime": 1766499857000
  }
}
```

**GET /groups 示例**

```json
{
  "ok": true,
  "data": [
    { "id": 3, "name": "分组 3", "status": "ACTIVE", "sizeLimit": 10, "claimed": 4,
      "groupPassword": "Team@2026", "createdAt": 1766400000000 }
  ]
}
```

**GET /groups/3/accounts?page=1&pageSize=2&status=success 示例**

```json
{
  "ok": true,
  "data": {
    "page": 1, "pageSize": 2, "total": 4,
    "items": [
      { "id": 101, "username": "user_a", "password": "Team@2026", "initPassword": null,
        "status": "success", "createdAt": 1766499999000, "sourceTaskId": 1 }
    ]
  }
}
```

**POST /groups/{id}/continue 语义**

- 目标组是当前 PAUSED 组且调度为 PAUSED → 恢复运行（`action=resumed`）。
- 调度处于 STAGNATED 且目标组是最近完成的组 → 新建下一组并开始（`action=nextGroupCreated`，返回新组信息）。
- 组是 ACTIVE 且已在运行 → 409 `CONFLICT`。
- 组不存在 → 404；非当前组/非最近完成组 → 409。
- 新建下一组需要默认小组密码非空；否则 409 `CONFLICT` 并说明原因。

```json
{ "ok": true, "data": { "action": "resumed", "group": { "id": 3, "status": "ACTIVE" } } }
```

**错误码**

| HTTP | code | 场景 |
|---|---|---|
| 400 | `INVALID_ARGUMENT` | page/pageSize/status/端口等参数非法 |
| 401 | `UNAUTHORIZED` | 启用 Token 但缺失/错误 |
| 404 | `GROUP_NOT_FOUND` | 分组 id 不存在 |
| 409 | `CONFLICT` | 分组状态不允许该操作（如未停滞却 continue 到下一组） |
| 500 | `INTERNAL_ERROR` | 未预期异常 |
| 503 | `SERVICE_UNAVAILABLE` | 调度未就绪/服务停止 |

> 安全提示：接口会返回明文账号密码，仅限可信局域网使用；不要在公网暴露端口。不做 CORS（面向本机/局域网程序调用）。

---

## 7. 导出（需求 M7）

- 范围：指定分组或全部分组；默认只导出 `success`，可选包含 `failed`。
- 格式：
  - **CSV**：表头，列顺序可配置（如 `group,username,password,createdAt,status`）；编码 UTF-8（可选 BOM）。
  - **TXT**：每行 `账号,密码`；可选包含分组/时间列（按配置模板）。
  - **JSON**：数组，对象含 `group`、`username`、`password`、`initPassword?`、`status`、`createdAt`、`sourceTaskId`；pretty 可选。
- 保存位置：Android 10+ → `Download/AccountGrabber/<分组名>_<时间戳>.<ext>`（MediaStore）；Android 8/9 → 系统文件选择器（SAF）；不需要存储权限。
- 也提供"分享"：FileProvider 分享单个文件；文件较大时可打包 zip。
- 文件名过滤非法字符；重名自动加序号。
- 导出结果与界面数据一致（同一 Repository 查询）。

---

## 8. 配置示例（需求 M8）

### 8.1 识别规则 `rules.json`（默认放 assets，首次启动复制到 `files/rules.json`，App 内可编辑/导入/导出/恢复默认）

```json
{
  "schemaVersion": 1,
  "normalize": { "trim": true, "collapseSpaces": true },
  "distribution": {
    "markers": ["账号", "密码", "初始密码", "已为您分配"],
    "accountRegex": [
      "(?:账号|用户名|登录名)\\s*[:：]?\\s*([A-Za-z0-9][A-Za-z0-9._@-]{1,63})"
    ],
    "passwordRegex": [
      "(?:初始)?密码\\s*[:：]?\\s*([!-~]{4,64})"
    ]
  },
  "login": {
    "accountLabels": ["账号", "用户名", "登录账号", "手机号/账号"],
    "passwordLabels": ["密码", "登录密码"],
    "submitButtons": ["登录", "立即登录"],
    "successMarkers": ["系统设置", "退出登录", "个人中心"]
  },
  "settings": {
    "entryKeywords": ["系统设置", "设置"],
    "changePasswordKeywords": ["修改密码", "更改密码", "重置密码"]
  },
  "changePassword": {
    "oldPasswordLabels": ["原密码", "当前密码", "旧密码"],
    "newPasswordLabels": ["新密码", "新登录密码"],
    "confirmPasswordLabels": ["确认密码", "确认新密码", "重复密码"],
    "submitButtons": ["确定", "保存", "修改", "提交"],
    "successMarkers": ["修改成功", "密码修改成功", "操作成功"]
  },
  "logout": {
    "buttons": ["退出登录", "退出", "注销"],
    "loggedOutMarkers": ["登录", "账号登录"]
  }
}
```

- 保存前校验 JSON 合法性、正则是否可编译，错误提示到具体位置；通过后热加载，无需重启。
- 规则只是示例，需按实际页面文案调整；`[!-~]` 表示可见 ASCII，若密码含中文/空格请改规则。
- 新增可选字段时为向后兼容：旧规则缺字段时用默认值补齐。

### 8.2 运行配置默认值（设置页可改、保存、恢复默认）

```json
{
  "baseUrl": "",
  "intervalInitSec": 210, "intervalStepSec": 30, "intervalMinSec": 60,
  "groupSize": 10, "concurrency": 3, "incognito": false,
  "retryCount": 2, "httpPort": 8080, "httpBindLan": true,
  "apiToken": "",
  "ocrMode": "auto",
  "pageLoadTimeoutMs": 20000, "waitAfterLoadMs": 5000,
  "stepTimeoutMs": 10000, "settleQuietMs": 500,
  "keepAwake": true, "autoResumeOnLaunch": true,
  "backoffOnFlowFailure": true, "firstRunImmediately": true,
  "keepInitPassword": true, "clearSlotOnTaskEnd": false,
  "evidenceRetentionDays": 7,
  "defaultGroupPassword": "",
  "rulesFile": "files/rules.json",
  "mockEnabled": true,
  "isolationBackend": "auto",
  "updateCheckEnabled": true,
  "updateCheckIntervalHours": 24,
  "updateCdnBaseUrl": "",
  "updateManifestUrl": ""
}
```

校验规则：
- `intervalMinSec >= 10`，`intervalInitSec >= intervalMinSec`，`intervalStepSec >= 1`；
- `concurrency` 1–6（WebView 不支持 `MULTI_PROFILE` 时强制 1）；
- `groupSize` 1–500；
- `httpPort` 1024–65535；
- `retryCount` 0–10；
- `baseUrl` 必须 http/https 且非空才能开始；
- `defaultGroupPassword` 非空才能新建分组；
- `isolationBackend` 取值 `auto|profile|serial`；`profile` 但 WebView 不支持时回退 `serial` 并记录告警（供测试/诊断）；
- `updateCheckIntervalHours` 1–168；`updateCdnBaseUrl` 为自有 CDN/对象存储基址（http/https，留空 = 第一顺位未启用；非空时清单地址为 `<基址>/update.json`，APK 地址由清单给出）（V1.2）；`updateManifestUrl` 仅 debug 构建生效（http/https，留空走官方线路），release 忽略（V1.1）；
- 修改规则的立即生效点为下一次识别调用。

---

## 9. Android 权限与后台运行（需求 M9）

### 9.1 权限清单

| 权限 | 类型 | 用途 | 何时申请 |
|---|---|---|---|
| `INTERNET` | 普通 | 加载网页、局域网 HTTP 服务 | 安装时 |
| `FOREGROUND_SERVICE` | 普通 | 前台服务 | 安装时 |
| `FOREGROUND_SERVICE_SPECIAL_USE` | 普通 | Android 14+ 前台服务类型声明 | 安装时 |
| `WAKE_LOCK` | 普通 | 运行期保活计时（`keepAwake`） | 安装时 |
| `POST_NOTIFICATIONS` | 运行时 | Android 13+ 常驻通知 | 首次开始前申请；拒绝则提示，仍可运行但通知不可见 |
| `SCHEDULE_EXACT_ALARM` | 特殊 | **默认不申请**；仅当用户选择"省电唤醒"模式时引导开启 | 可选 |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | 普通 | 仅系统屏幕 OCR 启用时 | 默认不启用 |
| `REQUEST_INSTALL_PACKAGES` | 特殊（V1.1） | 检查更新下载新 APK 后调起系统安装器 | 用户点"立即更新"时检查 `canRequestPackageInstalls()`，未授权则跳转"安装未知应用"设置页，授权返回后继续 |
| 存储/媒体权限 | — | 不需要（MediaStore/SAF 导出） | — |

不申请：相机、位置、通讯录、短信、录音、悬浮窗、无障碍、`ACCESS_NETWORK_STATE`（局域网 IP 用 `NetworkInterface` 枚举）。

Manifest 要点：`<application allowBackup="false" usesCleartextTraffic=...>`；1 个 Web Worker Service（`WebHostService`，`android:process=":web"`，`exported=false`）；前台服务声明 `foregroundServiceType="specialUse"` 及 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 属性；`FileProvider`（`${applicationId}.fileprovider`，仅暴露更新包 `external-files-path`/`cache-path` 的 `update.apk`，`exported=false`，`grantUriPermissions=true`）。

### 9.2 网络与明文策略

- 目标网站或 Mock 使用 HTTP 时，Android 9+ 默认禁止明文加载：采用 `network_security_config.xml` 允许明文（`cleartextTrafficPermitted="true"`），并在设置页对 `http://` 地址给出风险提示（推荐 HTTPS）。Mock 使用 `http://127.0.0.1:<port>/mock/`，也必须允许明文。
- 站点若为自签 HTTPS：默认不信任；可在设置中配置"信任自签证书"（仅 debug/内测使用，给出警告），生产建议正常证书。
- 入站 HTTP 服务不受明文出站策略影响；端口占用时给出明确错误与修改入口。

### 9.3 后台运行策略

- 使用 `specialUse` 类型前台服务，**不用 `dataSync`**：Android 15 对 `dataSync` 有 6 小时/24 小时的累计限制，不适合长轮询。
- 常驻通知：显示模式、当前分组进度、各任务倒计时、运行/暂停/停滞状态；提供"暂停/继续"与"停止"按钮；点击回到 App。通知更新节流（如每秒一次倒计时或状态变化时）。
- 计时可靠性：默认持有 `PARTIAL_WAKE_LOCK`（运行期间；停止/暂停时释放），锁屏后仍按时触发；通知里提示耗电。关闭 `keepAwake` 则改用 `AlarmManager.setAndAllowWhileIdle`，Doze 下可能延迟数分钟。
- 电池优化：设置页提供引导按钮跳转"电池优化/忽略优化"与各厂商自启动/后台管理说明（不申请 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`，避免商店审查问题）。
- Android 12+ 前台服务启动限制：只能从用户可见的界面操作启动；不在开机时自动启动（不申请 `BOOT_COMPLETED`），重启手机后用户需重新打开 App。
- OEM 杀后台：说明 MIUI/ColorOS/HarmonyOS 等需要关闭省电、加自启动白名单、锁定后台；无法保证 100% 存活。
- 锁屏/息屏：FGS 存活 + 未手动停止 + 未被系统/OEM 杀死 + 保持唤醒时仍运行。
- Android 14+ 需在 Manifest 声明 FGS 类型与权限；Play 上架需填写 specialUse 用途说明（本项目建议侧载/内部使用）。

---

## 10. 界面设计要点

| 页面 | 内容 |
|---|---|
| 控制台（首页） | 模式（串行/无痕并行）、运行状态、当前分组进度条、下次执行倒计时、"开始/暂停/继续/立即执行/停止"、停滞横幅（"已满一组，等待继续"+"继续下一组"）、各槽位任务卡片（状态/间隔/倒计时/上次结果）、最近日志摘要；发现新版本横幅（V1.1：空闲时可一键更新；运行中只提示不打断） |
| 分组 | 列表（进度、状态、大小、创建时间）；新建、改名、删除、查看账号、修改组密码、设为当前 |
| 账号 | 按分组/状态筛选、搜索；展示账号、密码（默认隐藏，可点开/复制）、初始密码、时间、来源任务；失败记录可查看失败步骤与证据 |
| 日志 | 级别/分组/任务/步骤筛选；详情含截图与页面文本；导出日志 |
| 导出 | 分组范围、格式、编码/列顺序、是否含失败、是否含初始密码；保存/分享 |
| 设置 | 网站地址、间隔参数、N、并发、重试、端口、无痕开关、规则文件编辑/导入/导出/恢复默认、Token、保持唤醒、自动恢复、Mock 测试面板（reset/deny/clear 状态）、电池优化引导、访问地址显示、WebView 版本与多 Profile 支持/隔离后端、安全与隐私说明；**版本与更新（V1.1）**：当前版本号、检查更新按钮、自动检查开关、上次检查时间、新版本说明与下载进度（见 16.6） |

- 响应式：`WindowSizeClass`——compact 用底部导航 + 单栏；medium/expanded 用 NavigationRail + 列表/详情双栏（横屏平板）。横竖屏切换不丢输入状态。
- 无痕开关：运行中禁用并提示先停止/暂停；WebView 不支持 `MULTI_PROFILE` 时禁用并提示更新 Android System WebView（设置页显示当前 WebView 版本/支持情况）。
- 所有操作有成功/失败提示；危险操作二次确认；倒计时每秒刷新，状态变化立即刷新。
- 通知权限未授予时，设置页提供重新申请入口。

---

## 11. 已知限制与风险

| 风险/限制 | 影响 | 应对 / 说明 |
|---|---|---|
| 未绑定 Profile 的 WebView 不隔离 | 若误用同进程多页面会串号 | 并行必须为每个 WebView 绑定独立 Profile（加载前 `setProfile`）；主进程不创建 WebView；测试断言隔离 |
| `MULTI_PROFILE` 依赖较新 WebView（WebView 110+） | 旧 WebView 无法并行 | 运行时检测 `WebViewFeature.MULTI_PROFILE`；不支持时强制串行并提示更新 Android System WebView；多进程+后缀作为可选后续后端 |
| 无头 WebView 在 Worker 进程的离屏加载/截图稳定性 | 极端机型上可能取不到内容或截图为空 | 第 12 节真机必测；失败退路：不可见 Activity 承载或退化串行，并如实提示 |
| Worker 进程优先级/绑定 | 主进程被杀时 Worker 可能仍在跑或被杀 | 主进程前台服务 + `BIND_IMPORTANT`；`onServiceDisconnected`/超时回收；重启后恢复任务 |
| Web Worker 崩溃/单个渲染进程崩溃 | Worker 崩溃影响全部槽位 | Worker 崩溃记 `WORKER_CRASH`、重启并按退避恢复；渲染进程崩溃用 `WebViewRenderProcessClient` 只重建该槽位 |
| 单 Worker 内 N 个 WebView + Chromium 渲染进程，内存占用高 | 低内存设备可能被系统杀 | 默认 3、上限 6；手机建议 ≤3；被回收时恢复任务并临时降并发 |
| Profile 数据持久化/缓存隔离取决于 WebView 实现 | 若某版本不隔离缓存，可能跨槽位读到静态资源缓存 | 真机验证 Cookie/localStorage/Service Worker/缓存；记录 WebView 版本；必要时对该版本禁用并行 |
| 厂商省电/后台清理 | 前台服务/Worker 被杀，轮询中断 | 通知常驻、电池优化引导、启动自动恢复；无法 100% 保证 |
| 网站改版/文案变化 | 识别失败 | 规则外置可编辑；失败留证（截图+页面文本）便于调整规则 |
| 分发区用 Canvas/图片/字体反爬 | DOM 取不到账号密码 | 自动切 WebView 位图 OCR 兜底；纯 Canvas 交互无法可靠输入，明确限制 |
| 网站按 IP/账号限流 | 并行不增加产量，可能被限制 | 属于网站侧策略；如实说明，不绕过验证码/风控 |
| 流程中途失败后账号已被消耗 | 无法再次领取该账号 | 保存 failed 记录及初始密码供人工补救；失败后清理异常登录态再退避重试 |
| 网站有原需求未提及的步骤（邮箱/短信验证） | 无法自动完成 | 当前假设无验证；若存在需重新评估，不能假装支持 |
| 锁屏/Doze 计时 | 省电模式下触发延迟 | 默认保持唤醒；或告知延迟风险 |
| 保留槽位 Cookie 与网站冷却 | 若每轮被强制清空可能改变网站行为 | 已按确认默认保留；`clearSlotOnTaskEnd` 可改 |
| 明文 HTTP（站点/Mock/接口） | 局域网监听与页面加载的安全风险 | 允许明文仅因内网/HTTP 需要；设置页提示；接口可选 Token；建议 HTTPS |
| 安全：接口明文、证据含密码、数据库可被 Root 读取 | 局域网/本机泄露风险 | 可选 Token、仅可信局域网、字段加密、证据保留期限、关闭备份 |
| Play 商店 policy | specialUse FGS 审查、自动化类应用合规 | 建议侧载/内部使用；如上架需说明用途并遵守政策 |
| ML Kit 中文模型体积 | APK 增大 | bundled 离线模型，约十几 MB；换取离线可用 |
| 系统 WebView 版本碎片 | 不同设备 DOM/渲染行为差异 | 只依赖标准 DOM API；真机/多版本测试 |
| GitHub raw / jsDelivr 在部分网络不可达、限流或节点缓存不一致（V1.1） | 检查更新失败或短时拿到旧清单 | 4 条线路并发取 `versionCode` 最高的一份 + `raw.githubusercontent.com/main` 兜底；不调用 GitHub API；失败静默不影响领取，手动检查明确提示原因 |
| 更新包被篡改或签名不一致（V1.1） | 安装被拒或安全风险 | 安装前校验 SHA-256、包名、版本号、签名证书指纹，任一不符删除更新包并中止，不提供"忽略校验" |
| 用户未授予"安装未知应用"（V1.1） | 无法拉起系统安装器 | 引导到系统设置页授权，返回后继续安装 |
| 更新安装会重启进程（V1.1） | 中断进行中的领取 | 运行/暂停/停滞期间只提示不自动安装；用户确认后先走正常停止流程（清 Profile、结束 Worker、关 HTTP）再下载安装 |

---

## 12. 自测方案（不连真实网站）

### 12.1 内置 Mock 站点

- 随 App 的 HTTP 服务一并启动，路径 `/mock/`；可把 `baseUrl` 设为 `http://127.0.0.1:8080/mock/`（真机/模拟器均可）。
- 行为模拟：未登录访问 → 分发账号/密码并显示；登录成功 → 显示"系统设置"与"退出登录"；"修改密码"页面支持原密码/新密码/确认密码并提示"修改成功"；退出后回到未登录页；每个会话有唯一 sessionId（显示在页面与测试面板）。
- 控制接口：`GET /mock/control?reset=1` 重置；`GET /mock/control?deny=N` 接下来 N 次访问不显示账号（测退避）；`GET /mock/control?clear=1` 只清会话；状态可在 App"设置-测试面板"或 curl 查看。
- Mock 只在 `mockEnabled=true` 时暴露；不影响真实站点流程。

### 12.2 自动化测试（JVM 单测，`./gradlew test`）

- 退避：假时钟下 210→180→150→120→90→60→60，成功后 210；立即执行、暂停/继续不改 interval；`firstRunImmediately` 语义。
- 名额：并行 3、剩余 1 时只启动 1 个；成功/失败释放；组满进入停滞；继续后新建组且 N/密码快照正确。
- 配置校验：非法端口/并发/间隔/N/空 baseUrl/空默认小组密码。
- 规则：账号/密码提取（含冒号、空格、换行变体）、关键词匹配优先级、标签-输入框关联、规则文件校验。
- 状态机：每步失败重试次数、失败类型映射、成功落库事务、失败不留成功记录、证据关联 attempt_id。
- 加密：字段加解密往返；日志脱敏断言不含明文密码。
- 隔离后端选择：强制 `serial`/`profile` 配置时的并发钳制与回退告警（平台 API 行为放入设备测试）。
- 检查更新（V1.1/V1.2，`core-update/src/test`）：版本比较（`versionCode` 优先：大于/等于/小于）；清单解析（必填缺失、`apkSha256` 非 64 位 hex、非 https 线路、超 256 KB 均拒绝，未知字段忽略，`apkUrls` 保序）；清单线路构造（debug 覆盖 > 自有 CDN `updateCdnBaseUrl` > jsDelivr 三节点 > raw main；CDN 为空时跳过）；4 线路竞速取最高（模拟各线超时/失败/旧版本）；自动检查 24h 节流与 `update_last_check_at` 更新；SHA-256 比对判定。

### 12.3 设备验收矩阵（对应需求第十节）

| 验收（需求 §10） | 步骤 | 预期 |
|---|---|---|
| 1 串行领满+停滞+继续 | 配 Mock 站点，串行，N=2，开始 | 立即首次领取成功，之后按 210 秒（可改小）间隔；领满 2 个进入停滞，显示"已满一组，等待继续"；不点继续不再领；点继续后新建组并开始 |
| 2 并行隔离/回串行 | 开无痕开关，并发 3，分组剩余 ≥3 | 三槽位同时领取，sessionId/账号不同；退出其一不影响其他；日志按槽位独立；关闭开关后回到串行 |
| 3 退避递减 | Mock 设置 deny，观察退避 | 间隔按配置递减并封底；任一次成功立即回初始值；界面/`/status`/日志一致 |
| 4 改 N/组密码独立 | 修改 N，继续新组；改默认密码后再继续 | 后续新组按新 N；旧组大小不变；各组密码互不影响 |
| 5 杀 App 重开 | 领取后 `adb shell am force-stop` 再打开 | 账号、未完成组进度、配置均在；可继续领取该组 |
| 6 HTTP 与导出 | curl 调接口；导出 CSV/TXT/JSON | 接口返回符合示例与错误码；导出内容与界面一致；Android 10+ 写入 Download/AccountGrabber，低版本弹 SAF |
| 7 UI/日志可复现 | 手机竖屏 + 平板横屏；故障注入（Mock 去掉成功提示、断网） | 布局完整无遮挡；横竖屏不丢状态；失败可重试、留证、日志复现完整步骤，不卡死其他任务 |
| 附加 A | WebView 不支持 MULTI_PROFILE（旧版 WebView 或设置 `isolationBackend=serial`） | 并行开关禁用并提示更新 Android System WebView；串行可领取 |
| 附加 B | Profile 隔离与清理 | 各槽位 sessionId/登录态互不影响；停止后清空、重启后持久 Cookie 仍在；`adb shell run-as <包名> kill <:web 进程 pid>`（debug 包）后 Worker 重启、任务恢复、Profile 数据仍在 |
| 附加 C | 无头 WebView 稳定性 | 离屏加载、`evaluateJavascript`、截图均可用；若失败则记录并按退路执行 |
| 附加 D | 规则编辑 | 编辑错误 JSON/正则被拦截；导入/导出/恢复默认可用；改后无需重启生效 |
| 附加 E | 能力探测与设置展示 | 设置页正确显示 WebView 包名/版本、`MULTI_PROFILE` 支持情况与当前隔离后端；测试开关切换后界面状态一致 |
| 附加 F（V1.1） | 检查更新全流程（Mock 清单） | debug 构建把 `updateManifestUrl` 指向 `http://127.0.0.1:8080/mock/update.json`：发现新版本 → 弹更新说明 → 下载 → 四项校验通过 → 系统安装器覆盖安装成功且数据保留；清单 `versionCode` 等于本机 → 手动检查提示"已是最新"；断网 → 手动检查提示原因、自动检查静默；篡改 APK 或换签名包 → 校验失败并删除更新包 |
| 附加 G（V1.1/V1.2） | 运行中提示与无梯子线路 | 领取运行中发现新版本只显示横幅不打断，确认更新后先停止服务再下载安装；**关闭代理/无梯子网络**下，jsDelivr `@latest` 与 raw main 线路能取到清单并完成下载升级（首发后可用）；设置页填写自有 CDN 基址后，CDN 清单排第一顺位 |

### 12.4 常用命令

```bash
# HTTP 接口
curl http://<手机IP>:8080/status
curl http://<手机IP>:8080/groups
curl "http://<手机IP>:8080/groups/3/accounts?page=1&pageSize=20&status=success"
curl -X POST http://<手机IP>:8080/groups/3/continue

# Mock 控制
curl "http://127.0.0.1:8080/mock/control?deny=3"
curl "http://127.0.0.1:8080/mock/control?reset=1"

# 检查更新（V1.1）
curl https://raw.githubusercontent.com/qyl123665408/account-grabber/main/update.json
curl "http://127.0.0.1:8080/mock/update.json"

# 设备辅助
adb shell am force-stop <包名>
adb shell am start -n <包名>/.MainActivity
adb shell run-as <包名> kill <:web 进程 pid>   # 通过 ps -A 找到 :web 进程
adb logcat -s AccountGrabber:V
```

---

## 13. 实施里程碑（确认后分文件输出代码）

| 阶段 | 内容 | 可验证结果 |
|---|---|---|
| P0 骨架 | GitHub 仓库 `qyl123665408/account-grabber` 初始化与首次推送（V1.1）；多模块工程、Gradle 版本目录、Manifest（含 1 个 `:web` Worker Service）、基础编译、明文网络策略 | 仓库可访问、`main` 有首个提交；可 `assembleDebug`、空页面可启动 |
| P1 数据/配置 | Room 表与迁移、加密、配置/规则读写校验、Repository、脱敏日志 | 单测通过；重启数据保留 |
| P2 Web/识别 | WebHostService（单 Worker 进程 + multi-profile 探测/绑定）、Messenger 协议、WebPage、DOM 快照、文本匹配、输入/点击、清理 | 对 Mock 完成一次串行领取（人工触发） |
| P3 流程/调度 | 状态机、重试、退避、分组名额、首组自动创建、暂停/继续/立即执行、恢复 | 单测 + Mock 串行端到端、退避/停滞验收 |
| P4 并行 | 多 Profile 并发、槽位管理、并发变更、隔离验证、渲染进程/Worker 崩溃恢复、旧 WebView 降级串行 | 并行 3 槽位互不串号；降级逻辑 |
| P5 界面/服务 | Compose 全部页面、前台服务、通知、电池引导、自适应、Mock 测试面板 | 手机/平板 UI、后台运行、通知操作 |
| P6 接口/导出/更新 | HTTP 路由、鉴权、Mock 站点、导出/分享；检查更新 `:core-update`（清单线路：debug 覆盖/自有 CDN/jsDelivr/raw 并发取最高、版本比较与节流、DownloadManager 按 `apkUrls` 顺序换线下载、四项校验、安装引导、Mock 更新清单）（V1.1/V1.2） | curl 用例、导出核对；Mock 更新全流程验收（12.3 附加 F） |
| P7 收尾 | 真机验证、风险项验证（无头 WebView）、日志导出、API 文档、构建/安装/自测说明；首个 GitHub Release（APK + `update.json` + `SHA256SUMS.txt`，版本化 tag）+ 可选 GitHub Actions `release.yml` 自动发版/同步 CDN，并用旧版在无梯子网络实测应用内覆盖升级（V1.1/V1.2） | 需求第十节验收清单逐项通过；旧版能从 jsDelivr/raw 等国内可达线路发现并升级到新版 |

每阶段提交完整文件与运行说明；最终附 Gradle 依赖、构建命令、真机/模拟器安装步骤、HTTP 接口文档、自测步骤与发版步骤（16.2）。

---

## 14. 已确认决策

| # | 决策项 | 确认值 | 落地方式 |
|---|---|---|---|
| 1 | 隔离方案（V1.0.1 优化） | 单 Web Worker 进程 + 每槽位 AndroidX WebKit multi-profile；默认并发 3、上限 6；仅当 `MULTI_PROFILE` 可用时允许并行，否则强制串行并提示更新 WebView | `ProfileStore`/`WebViewCompat.setProfile`；运行时 `WebViewFeature` 检测；`concurrency` 限制；运行中禁用无痕开关 |
| 2 | 首次执行 | 开始/继续后立即尝试一次 | `firstRunImmediately=true`；新组任务 `nextRunAt=now` |
| 3 | 流程中途失败 | 也按失败减间隔 | `backoffOnFlowFailure=true`（可改） |
| 4 | 组密码与 N | 新建组时快照，之后改设置只影响新组 | Group 存 `group_password_cipher`/`size_limit` |
| 5 | 槽位会话 | 运行期间保留 Cookie；停止/切换模式/清理时清空 | `clearSlotOnTaskEnd=false`；`clearSession` 清单见 4.8 |
| 6 | 目标站点文字形态 | 按 DOM 文本实现；未知时由 `ocrMode=auto` 自动兜底 | 首次真实站点运行时验证，必要时调整规则 |
| 7 | HTTP 鉴权 | 默认不加 Token；设置里可启用 | `apiToken` 为空即关闭；启用后校验 `X-Api-Token` |
| 8 | 机型/并发 | 默认并发 3，上限 6；手机建议 ≤3、平板 ≤4 | 界面与文档提示；可随时配置 |
| 9 | 开源复用 | 直接依赖 AndroidX WebKit、ML Kit、NanoHTTPD 等官方/明确许可证库；其余相似项目仅作参考，不复制无许可证项目代码 | 见第 15 节；引入依赖前核对许可证与版本 |
| 10 | 代码托管（V1.1） | GitHub 公开仓库 `qyl123665408/account-grabber`，默认分支 `main`；计划书、源码、`apk/` 与 `update.json` 同库存放；签名密钥与口令只存本地、不入库 | README/LICENSE/.gitignore + 初始推送；发版流程与目录约定见 16.1/16.2 |
| 11 | 检查更新（V1.1，M10；V1.2 修订） | **更新不用梯子**：GitHub 只做代码托管与发布源头；App 读静态清单 `update.json`（自有 CDN 优先 → jsDelivr `@latest`/版本化 tag ×3 → raw 兜底，并发取 `versionCode` 最高），DownloadManager 按 `apkUrls` 顺序换线下载，SHA-256 + 包名 + 版本号 + 签名证书四项校验通过才调起系统安装器；运行中只提示不打断 | 见第 16 节；默认每 24 小时自动检查一次，设置页可手动检查；清单与 APK 统一版本化 tag |

> 说明：V1.0.1 依据 AndroidX WebKit 官方 multi-profile 能力，将默认隔离实现由"多进程 + 数据目录后缀"优化为"单 Worker 进程 + 每槽位 Profile"；原多进程方案保留为可选后续兜底（API 28+，旧 WebView 也需要并行时）。其余已确认项不变。

---

## 15. GitHub 开源参考与复用建议

> 选型原则：1) 官方或维护活跃、许可证明确的库直接作依赖（AndroidX/Google 优先）；2) 与本项目高度相似但**没有许可证**的项目只读思路、不复制代码；3) 任何引入的代码保留版权/许可证声明，并在构建说明/关于页登记。表中星标、许可证为 2026-12-23 查询结果，实施前复查。

### 15.1 建议直接采用/参考的库

| 项目 | 许可证 | 用法 | 在本项目中的用途 |
|---|---|---|---|
| [androidx/androidx · webkit](https://github.com/androidx/androidx)（API：[WebViewCompat](https://developer.android.com/reference/androidx/webkit/WebViewCompat)、[Profile](https://developer.android.com/reference/androidx/webkit/Profile)、[ProfileStore](https://developer.android.com/reference/androidx/webkit/ProfileStore)） | Apache-2.0 | 依赖 `androidx.webkit:webkit`（≥1.9，取最新稳定版） | `WebViewCompat.setProfile` / `ProfileStore` 实现 multi-profile 隔离；`WebViewFeature.MULTI_PROFILE` 检测；`WebViewRenderProcessClient` 监听渲染进程崩溃 |
| [googlesamples/mlkit](https://github.com/googlesamples/mlkit) | Apache-2.0 | 参考示例；少量集成胶水代码可复用（保留声明） | 中文离线 OCR 初始化、输入图像、结果解析（第 1.3 节兜底路线） |
| [NanoHttpd/nanohttpd](https://github.com/NanoHttpd/nanohttpd) | BSD-3-Clause | 直接依赖 `org.nanohttpd:nanohttpd` | 第 6 节 HTTP 接口与第 12 节 Mock 站点；体积小、无 Netty；维护活跃度一般但 API 稳定 |
| [android/compose-samples](https://github.com/android/compose-samples) | Apache-2.0 | 参考 | NavigationRail / WindowSizeClass 自适应布局、表单/列表页面写法 |
| （可选）[Justson/AgentWeb](https://github.com/Justson/AgentWeb) | Apache-2.0 | 默认不引入，仅参考 | WebView 配置/下载/JS 桥的成熟做法；本项目 WebView 需求简单，直接用系统 WebView 更可控、少一层依赖 |
| （可选）[react-native-webview PR #3950（profile）](https://github.com/react-native-webview/react-native-webview/pull/3950) | 仓库 MIT（复用代码需保留声明） | 参考 | `androidx.webkit` 1.9+ 的 Profile 用法、能力检测与不支持时的降级写法 |

> 自写即可、无需引库：CSV/JSON 导出（字段少）、字段级 AES-GCM 封装、Worker 协议与匹配逻辑。Tink 主仓库已归档、SQLCipher 对本需求偏重，均不引入。

### 15.2 相似完整 App / 架构参考（不复制代码）

| 项目 | 许可证 | 可参考点 | 使用限制 |
|---|---|---|---|
| [william12233/multi-checkin](https://github.com/william12233/multi-checkin) | 仓库未声明 | **multi-profile 实战**（`WebViewCompat.setProfile` 做多账号隔离）、JSON 步骤脚本（clickText/waitForText/js）、可见性判断不能用 `offsetParent`（fixed 弹窗会误判）、Google OAuth 弹窗/UA 坑、固定签名覆盖安装 | 无许可证=默认保留全部权利：**只读参考，不复制代码/文本** |
| [SirHQ/signin-app](https://github.com/SirHQ/signin-app) | 仓库未声明 | 隐藏 WebView + 前台服务 + 进度/失败明细/失败重试 + JSON 配置导入导出；与 M9/M7 接近 | 只读参考，不复制 |
| [flamyoad/Honnoki PR #60](https://github.com/flamyoad/Honnoki/pull/60) | 仓库未声明 | 多进程 WebView 共用数据目录崩溃（Fatal Exception）的原因与 `setDataDirectorySuffix` 只在非主进程使用的 workaround | 只读参考；仅当启用可选多进程后端时用于排错 |
| [unknown-user-status/kiro-minibrowser](https://github.com/unknown-user-status/kiro-minibrowser) | 仓库未声明 | WebView + 本地 HTTP API + `window.Android` JS bridge + 虚拟光标/等待/提取；与第 6 节接口和第 1.3 节识别思路相近 | 只读参考 |
| [lemonhall/agent-browser-kotlin](https://github.com/lemonhall/agent-browser-kotlin) | 其他（NOASSERTION，未明确） | WebView 上的 Playwright 风格闭环、单文件 JS 注入 | 许可证不清，勿复制 |
| [loyality7/webdroid](https://github.com/loyality7/webdroid) | Apache-2.0 | 离屏 WebView（附加/脱离宿主两种模式）、Playwright 风格 API、CDP+webkit 双后端、渲染进程恢复、整体超时、SSRF 防护；可作为 P2 的 **PoC 候选/代码来源**（保留声明） | 很新（2 stars、开放 issue 多、当前仅 SNAPSHOT，需源码构建）；API 以 CSS 选择器为主，与"只按文字定位"冲突，只复用底层执行/生命周期，不整体照搬 |
| [nigelbasa/droidwright](https://github.com/nigelbasa/droidwright) | MIT | 离屏 WebView 的 Playwright 风格 API 设计、Expo 封装 | React Native/Expo 项目；Kotlin 原生工程仅参考 |

### 15.3 复用分工（省 token）

- **直接依赖**：AndroidX WebKit（Profile/Feature/RenderProcessClient）、Room、Compose、Navigation、kotlinx.serialization、ML Kit、NanoHTTPD、Lifecycle、Coroutines。隔离/存储/UI/OCR/HTTP 的大头不写。
- **参考或少量复用**：ML Kit 示例的输入/解析胶水；Compose samples 的自适应布局；multi-checkin 的 Profile 用法与可见性判断坑；WebDroid 的离屏执行层（若 PoC 通过）。
- **自写（GitHub 无现成且项目特有）**：Profile 隔离策略与清理、领取状态机/退避/名额、文案匹配与标签-字段关联、Mock 站点、HTTP 接口与导出、Room 结构。
- **P2 的 PoC 门禁**：先花约半天验证 WebDroid（离屏加载 + JS 执行 + 截图 + 注入点击在目标机型是否稳定）。可用则引入其 Apache-2.0 执行层（保留 NOTICE）并只对接我们的文本匹配/空槽位调度；不可用则按本计划自写最小 `WebPage`（约几百行）。无论哪种，主进程的识别/调度/存储不依赖它。
- **不引入**：GeckoView/自编译 Chromium（体积与复杂度）、SQLCipher（字段加密够用）、Tink（主仓库已归档）、Auto.js/AutoX 系无障碍方案（本方案通过 WebView DOM，权限更少）、AgentWeb/JsBridge（无必要，直接用 `evaluateJavascript`，避免 `addJavascriptInterface` 的攻击面）。
- **合规**：引入 Apache-2.0/BSD/MIT 代码需在 `NOTICE`/关于页保留声明；无许可证项目禁止复制；实质改写也注明来源。

### 15.4 版本与风险控制

- P0/P2 开始时锁定 `libs.versions.toml` 的稳定版本；WebDroid 等新项目只用 tag/commit 固定，不把 SNAPSHOT 带进 release。
- 新增依赖前检查：许可证、维护活跃度、minSdk、APK 体积、WebView/Profile 兼容性、隐私（无外传数据）。
- 参考项目的星标/许可证以仓库 LICENSE 与 API 为准，可能变化；本表仅作选型起点。

确认后的实现以本计划书为准；如实际站点（第 6 项）与假设不符，先调整 `rules.json`/选择 OCR，再评估流程改动。

---

## 16. GitHub 仓库托管与检查更新（M10，V1.1 新增，V1.2 修订）

> **无梯子原则（V1.2）**：GitHub 只是**代码托管与发布源头**，不是用户实际下载更新的来源。App 检查更新与下载只会请求国内可直连的**静态文件**（自有 CDN/对象存储 → jsDelivr → 可配置加速代理/raw 兜底），任一条线路可达即可完成更新；**全程不调用 GitHub API、不内置梯子、不要求用户能访问 github.com**。镜像只是传输通道，真正的安全边界是安装前的四项校验（尤其 APK 签名证书）。

### 16.1 仓库与目录约定

- **仓库**：`https://github.com/qyl123665408/account-grabber`（公开，默认分支 `main`），与现有公开项目（`mancang`、`web-image-grab`）同一账号。
- **定位**：GitHub 仓库 = 源码、计划书、发布记录与版本标签的来源；用户侧更新流量主要走 16.2 的国内可达线路。
- **存放内容**：

| 路径 | 内容 | 说明 |
|---|---|---|
| `Projectplan/` | `InitialProjectProposal.md`、`Projectplan1.0.md`（本计划书） | 需求与方案基线，版本变更记入修订记录 |
| 工程源码（第 3 节） | Gradle 多模块工程 | P0 起随阶段提交 |
| `.github/workflows/release.yml` | GitHub Actions 发版工作流（V1.2，可选启用） | tag 推送时自动构建、生成 `update.json`、建 Release、可选同步 CDN（见 16.2） |
| `apk/AccountGrabber-v<versionName>.apk` | 发布用签名 APK | 历史版本保留；APK ≤ 20 MB 时可作 jsDelivr 线路来源，超过 20 MB 时仅作仓库记录，分发改走 CDN / Release 资产（16.2） |
| `update.json` | 更新清单（根目录） | 发版时更新（16.4）；**未发布首个版本前不提交**，避免 App 查到不存在的包 |
| `SHA256SUMS.txt` | 发布包 SHA-256 | 与 APK 同批更新 |
| `README.md` | 项目说明、当前版本号、下载与文档入口 | 每次发版同步 |
| `LICENSE` | MIT | 与 `web-image-grab` 一致 |
| `.gitignore` | 排除 `build/`、`out/`、`.gradle/`、`*.jks`、`*.keystore`、`keystore/keystore.properties` 等；保留 `apk/*.apk` | 密钥与口令绝不入库 |

- **签名密钥**：放仓库外本地目录（如 `E:\develop\ai项目\账号批量注册以及保存账密\keystore\`）；首个 Release 起签名永久固定——应用内覆盖升级依赖"新包签名证书 == 已安装应用签名"。
- **分支**：`main` 始终保持可构建；阶段性开发可用 `feat/p0`… 分支后合并。

### 16.2 更新分发渠道（按可靠性排序，V1.2）

| 顺位 | 渠道 | 地址形态 | 角色 | 注意 |
|---|---|---|---|---|
| 1 | **自有 CDN / 对象存储**（阿里 OSS、腾讯 COS、七牛、Cloudflare R2 + 自定义域名） | 清单 `<cdnBase>/update.json`；APK `<cdnBase>/releases/v<版本>/AccountGrabber-v<版本>.apk` | **主更新源**：`updateCdnBaseUrl` 配置后自动排第一顺位；未配置则跳过 | 最稳、商业软件主流做法；大陆 CDN 需备案、有流量成本 |
| 2 | **jsDelivr 镜像**（gcore / fastly / cdn 三节点） | `https://<节点>.jsdelivr.net/gh/qyl123665408/account-grabber@v<版本>/apk/AccountGrabber-v<版本>.apk`（清单用 `@latest/update.json`） | 未配置 CDN 时的第一顺位；长期作备用 | **单文件约 20 MB 上限**；只能取仓库文件、取不到 Release 资产；`@main` 缓存滞后，APK 必须用版本化 tag |
| 3 | **GitHub 加速代理**（可配置列表） | `https://<代理前缀>/https://github.com/qyl123665408/account-grabber/releases/download/v<版本>/AccountGrabber-v<版本>.apk` | 下载备用（用于 Release 资产） | 公共代理随时挂、速度不稳，**不硬编码单个代理**，写在 `apkUrls` 或配置数组里按序换线 |
| 4 | **raw.githubusercontent.com / GitHub Release** | `https://raw.githubusercontent.com/qyl123665408/account-grabber/v<版本>/apk/...` | 最终兜底 / 发布记录 | 国内可能不可达，仅保底；`update.json` 的 `@latest` 解析依赖 tag/release 存在 |

- **版本化不可变 URL（V1.2 修订）**：清单里的 APK 地址一律指向**具体版本 tag**（`@v1.0.1` 或 raw 的 `/v1.0.1/`），不再出现"清单用 `@main`、APK 用 `@main`"或 `@latest` 与 `@main` 混用；`@latest` 只用于清单本身解析"最新 tag"。每次发版必须真的创建 tag + Release，并把 `update.json` 提交进该 tag，否则客户端会拿到旧清单。
- **APK 体积红线**：jsDelivr 单文件约 20 MB。APK ≤ 20 MB → 可放仓库 `apk/` 走 jsDelivr；预计引入 bundled ML Kit 中文离线模型后 APK 会超过 20 MB，届时：APK 主源改为 ① 自有 CDN ② GitHub Release 资产 + 可配置代理 ③ raw Release 资产，`update.json`（几 KB）继续放仓库走 jsDelivr/raw。`update.json` 的 `apkUrls` 为有序数组，客户端只按顺序尝试，不关心每条 URL 属于哪种渠道。
- **中期演进（GitHub Actions，可选）**：`.github/workflows/release.yml` 监听 `v*` tag 推送：构建 release APK → 计算 SHA-256/大小 → 生成指向该 tag 不可变 URL 的 `update.json` → 创建 GitHub Release 并上传 APK/`update.json`/`SHA256SUMS.txt` →（若仓库 Secrets 配了对象存储凭据）上传 APK 与清单到 CDN，未配置则跳过该步 → 提交 `update.json` 到 `main`。目标链路：**GitHub 开发 → CI 构建 → CDN 分发 → 客户端多源校验更新**。首版先手工按 16.3 发版，workflow 在 P7 接入。

### 16.3 发版流程（每次发版按序执行）

1. 提升 `versionCode`（整数，每次 +1）与 `versionName`（如 `1.0.1`）；用固定密钥构建 release APK，复制为 `apk/AccountGrabber-v<versionName>.apk`，计算并记录 SHA-256，更新 `SHA256SUMS.txt`。
2. 若已启用自有 CDN：把 APK 上传到 `<cdnBase>/releases/v<versionName>/AccountGrabber-v<versionName>.apk`（未启用则跳过）。
3. 更新根目录 `update.json`：`versionCode`、`versionName`、`apkUrls`（按 16.2 顺位：自有 CDN → jsDelivr `@v<版本>` ×3（仅当 APK ≤ 20 MB）→ 代理/Release/raw 兜底）、`apkSha256`、`apkSize`、`notes`。
4. 更新 `README.md` 当前版本与下载说明；提交 `release: vX.Y.Z`。
5. 打标签 `vX.Y.Z` 并推送（tag 快照包含 `update.json` 与该版本 `apk/`）；在 GitHub 创建同名 Release，上传 APK、`update.json`、`SHA256SUMS.txt`（P7 起由 Actions 自动完成）。
6. 校验：`curl` 各清单线路（CDN、jsDelivr `@latest`、raw `main`）的 `versionCode` 与本版本一致；在**未开代理/无梯子**的网络上用上一版 App 点"检查更新"能发现并完成升级。

### 16.4 更新清单 `update.json`

```json
{
  "versionCode": 2,
  "versionName": "1.0.1",
  "apkUrls": [
    "https://cdn.example.com/account-grabber/releases/v1.0.1/AccountGrabber-v1.0.1.apk",
    "https://gcore.jsdelivr.net/gh/qyl123665408/account-grabber@v1.0.1/apk/AccountGrabber-v1.0.1.apk",
    "https://fastly.jsdelivr.net/gh/qyl123665408/account-grabber@v1.0.1/apk/AccountGrabber-v1.0.1.apk",
    "https://cdn.jsdelivr.net/gh/qyl123665408/account-grabber@v1.0.1/apk/AccountGrabber-v1.0.1.apk",
    "https://raw.githubusercontent.com/qyl123665408/account-grabber/v1.0.1/apk/AccountGrabber-v1.0.1.apk"
  ],
  "apkSha256": "<64 位小写 hex>",
  "apkSize": 18345678,
  "notes": "v1.0.1 更新说明（纯文本，约 500 字内）"
}
```

- `apkUrls[0]` 为自有 CDN 占位示例，**未启用 CDN 时删除该行**；数组顺序即下载尝试顺序；APK 超 20 MB 时去掉 3 条 jsDelivr，改为 CDN + Release 资产 / 代理 / raw。
- 必填：`versionCode`（≥1）、`versionName`、`apkUrls`（至少 1 条且均为 `https`；兼容 `apkUrl` + `apkUrlFallback` 两字段写法）、`apkSha256`（64 位 hex）。
- 可选：`apkSize`、`notes`、`publishedAt`、`force`（布尔，默认 `false`；仅用于不兼容的强制升级）。
- 解析用 kotlinx.serialization `ignoreUnknownKeys=true`（新增字段向后兼容）；清单 >256 KB、必填缺失、hex 非法或线路非 https 均判本次获取失败；首版单通道，不做多版本/多渠道。

### 16.5 检查更新流程（App 内）

- **入口**：设置页「版本与更新」手动按钮；App 启动后在主进程后台自动检查（`updateCheckEnabled=true` 且距 `update_last_check_at` ≥ `updateCheckIntervalHours` 默认 24 小时）。
- **清单线路**（全部并发 GET，单线超时 7s，总等待 ≤9s；首条成功后最多再等 3s 收其他线路；URL 带 `?t=时间戳` 绕缓存；取所有成功响应中 `versionCode` 最大的一份）：
  1. debug 构建且 `updateManifestUrl` 非空 → 只用该地址（测试钩子）；
  2. `updateCdnBaseUrl` 非空 → `<基址>/update.json`（自有 CDN，第一顺位）；
  3. jsDelivr 三节点 `@latest/update.json`（gcore / fastly / cdn）；
  4. `https://raw.githubusercontent.com/qyl123665408/account-grabber/main/update.json`（兜底）。
  **不调用 GitHub API**（api.github.com 更易被墙/限流；静态文件即可）。
- **比较**：`remote.versionCode > 本机 versionCode` → 有新版本；否则视为已是最新（`versionName` 仅展示）。无论结果如何都更新 `update_last_check_at`。手动检查才提示"已是最新"或失败原因；自动检查失败静默、不打扰。
- **发现新版本**：自动检查 → 控制台顶部横幅"发现新版本 vX.Y.Z，查看"；手动检查 → 弹窗显示版本号、更新说明、包大小、`force` 标记。
- **与调度互斥**：处于 RUNNING/PAUSED/STAGNATED 时只提示、不下载不安装；用户点"更新"时弹窗确认"将先停止服务再更新"，确认后走 4.1 正常停止流程（清 Profile、结束 Worker、关 HTTP）再进入下载。空闲（IDLE/STOPPED）直接下载。
- **跳过此版本**：弹窗提供"跳过此版本"（记 `update_skipped_version_code`），仅抑制自动横幅；手动检查仍提示，可随时更新。

### 16.6 下载、校验与安装

1. **下载**：`DownloadManager` 到应用专属外部目录 `Android/data/<包名>/files/Download/update.apk`（不需要存储权限，支持断点续传）；`VISIBILITY_VISIBLE_NOTIFY_COMPLETED` 显示下载通知；按 `apkUrls` 顺序尝试（CDN → jsDelivr → 代理/raw），单线路失败自动换下一条，全部失败给出提示。下载中可取消。
2. **安装前校验**（四项全部通过才调起安装器；任一失败删除更新包并提示原因，不提供"忽略校验"——镜像只是传输通道，签名才是安全边界）：
   - 文件 SHA-256 == 清单 `apkSha256`（若清单带 `apkSize` 同时核对字节数）；
   - `PackageManager.getPackageArchiveInfo` 可解析，且包名 == 本应用包名；
   - 归档 `versionCode` > 本机 `versionCode`（防降级/同版本重装）；
   - 签名证书 SHA-256 指纹 == 当前已安装应用签名（API 28+ `GET_SIGNING_CERTIFICATES`，API 26/27 `GET_SIGNATURES`）。
3. **安装**：`FileProvider`（`${applicationId}.fileprovider`，只暴露 `update.apk`）生成 content URI → `ACTION_VIEW`（MIME `application/vnd.android.package-archive`，`FLAG_GRANT_READ_URI_PERMISSION | FLAG_ACTIVITY_NEW_TASK`）。若 `canRequestPackageInstalls()` 为 false，先跳 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 授权页，返回后继续。
4. **结果**：用户在系统安装器确认后覆盖安装，进程重启；Room 数据库（迁移）与分组进度保留。已下载未安装的包再次检查时可复用（重新做 SHA-256 校验）。

### 16.7 配置、状态与测试钩子

- `configs` 新增列：`update_check_enabled`（默认 1）、`update_check_interval_hours`（默认 24，范围 1–168）、`update_last_check_at`（epoch ms，可空）、`update_skipped_version_code`（可空）、`update_cdn_base_url`（可空，自有 CDN 基址，V1.2）、`update_manifest_url`（可空，仅 debug 生效）。
- `:core-update` 对外接口（供 UI/前台服务调用）：`check(manual): UpdateCheckResult`（`UpToDate` / `UpdateAvailable(manifest)` / `Failed(reason)`）、`download(manifest)`、`verifyAndInstall(file, manifest)`；内部拆 `UpdateChecker`（线路并发与节流）、`VersionComparator`、`UpdateManifest`（序列化与校验）、`ApkVerifier`、`UpdateDownloader`、`UpdateInstaller`，均为纯逻辑或薄 Android 封装，便于 JVM 单测。
- 设置页「版本与更新」：当前 `versionName (versionCode)`、检查更新按钮、自动检查开关、上次检查时间、新版本说明与下载进度、自有 CDN 基址（可留空）。
- **测试钩子**：debug 构建可填 `updateManifestUrl` 指向 `http://127.0.0.1:8080/mock/update.json`；Mock 服务新增 `/mock/update.json`（可配 `versionCode`/`versionName`/`apkUrls`/`apkSha256`/`force`）与 `/mock/update.apk`（测试包）；release 构建忽略 `updateManifestUrl`。
- **安全**：默认线路只接受 https 清单与下载线路（debug 覆盖/回环地址除外）；清单只含版本元数据、不执行任何服务端下发的脚本/代码；下载的 APK 必须通过 16.6 四项校验。

### 16.8 验证要求

- JVM 单测（`core-update/src/test`）：见 12.2 检查更新条目（含清单线路顺序与 `apkUrls` 合规校验）。
- 设备验收：见 12.3 附加 F（Mock 清单全流程）、附加 G（运行中只提示不打断；**关闭代理/无梯子**网络下 jsDelivr 与 raw 线路能取到清单；配置 `updateCdnBaseUrl` 后 CDN 排第一顺位）。
