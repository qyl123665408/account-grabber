# 项目计划书 new1.015 实施记录（v1.1.1 / versionCode 17）

基线：`Projectplan/new/new1.015.md`、v1.1.0（versionCode 16）。

> 版本号说明：计划书写的 v1.0.15 / versionCode 16 已被已发布的 v1.1.0 占用（versionCode 16，且 1.1.0 > 1.0.15）。Android 不允许同 versionCode 或低版本覆盖升级，因此本次按连续升级发布为 **v1.1.1 / versionCode 17**，修复内容与计划书一致。

## 修改

1. **弹窗真实视觉文本 `dialogText`**
   - `DomScripts.SNAPSHOT` 新增 `dialogText`：
     - 取当前最上层可见弹窗根元素（沿 DOM 向上找仍属于弹层的祖先，排除页面根节点，同一弹层去重；多个弹层根按 DOM 顺序合并）；
     - 优先读取 `innerText`（保留视觉行顺序），为空/不可用时回退 `textContent`；
     - 每行内部折叠空白、去掉空行；无需弹窗时返回空串。
   - `PageSnapshot` 新增 `dialogText: String = ""`（向后兼容旧 Worker/旧快照 JSON）。
   - `PopupRecognizer.info()` 优先使用 `snap.dialogText`，再退回 Kotlin 视觉行拼接；`extract()` 与 OCR 校验同步受益。

2. **Kotlin 侧视觉行兜底**
   - `PopupRecognizer.dialogText(nodes)` 不再按快照节点顺序直接拼接，而是按 `rect` 的 `y/x` 还原视觉行（行容差 24px）：
     - 同一行内冒号标签（`账号：`/`密码：`）排在纯值之前，修复真实 DOM 中“父节点值在子标签之前”的错序；
     - 多行按 y 从上到下拼接。

3. **OCR 兜底不再用错误 DOM 账号覆盖完整 OCR**
   - `ClaimFlow.awaitPopup()`：当 DOM 提取不完整、OCR 提取完整时，整对采用 OCR 的 `account + initPassword`，不再用 `ext.account ?: ocrDist.account` 把错误 DOM 账号（如把密码值 `809954` 提取成账号）带入保存结果；DOM 与 OCR 不一致时写 `WARN` 日志（`CLAIM_POPUP_EXTRACT`，含掩码账号对比）。
   - `ClaimFlow.awaitDistribution()`（旧版表单兼容路径）同样处理：OCR 完整时整对采用 OCR，不一致写 `WARN`。
   - OCR 不完整时仅保留原 DOM 部分结果，不改变既有失败判定。

4. **Mock 站点“真实 DOM 节点顺序”变体与设置页入口**
   - `MockState` 新增 `popupDom`（`flat` 默认 / `real`），`/mock/control?popupDom=real` 切换，`reset=1` 恢复 `flat`，summary 返回该字段。
   - `MockSite` 的 `popupDom=real` 弹窗结构改为：
     ```html
     <div class="reg-line"><span class="reg-label">账号：</span>mock_user_001</div>
     <div class="reg-line"><span class="reg-label">密码：</span>Init@...</div>
     ```
     使快照节点顺序变成“父节点值在前、子标签在后”，复现真实站点 DOM。
   - 设置页 Mock 面板新增按钮「弹窗变体·真实 DOM 顺序」，一键发送 `reset=1&variant=popup&popup=show&popupClose=icon&popupDom=real`。

5. **版本号**
   - `app/build.gradle.kts`：`versionCode = 17`、`versionName = "1.1.1"`。

## 测试与真机验证

- 新增单测：
  - `PopupRecognizerTest.real site DOM order parent value before child label extracts correct pair via dialogText`：使用真实 DOM 节点顺序夹具；先证明旧平铺逻辑会错把 `809954` 当账号，再验证 `dialogText` 可立即识别并提取 `QMJU872 / 809954`；
  - `PopupRecognizerTest.kotlin visual line fallback pairs parent value with child label when dialogText missing`：无 `dialogText`（旧 Worker/老快照）时 Kotlin 视觉行兜底同样提取正确；
  - `ClaimFlowTest.popup OCR fallback adopts complete OCR pair instead of wrong DOM account`：DOM 仅提取到错误账号 `809954` 且缺密码，OCR 完整给出 `QMJU872 / 809954`，最终保存与结果均为 OCR 正确账密对，并写 `WARN` 日志。
- 全量单测：**236 个通过，0 失败**（`E:\AndroidBuild\out\ag_v111_final.log`，BUILD SUCCESSFUL）。
- 真机 `HA2CMD94` 验证（v1.1.1-debug / versionCode 17，Mock `variant=popup&popupDom=real`）：
  - 从设置页点击「弹窗变体·真实 DOM 顺序」，控制接口确认 `variant=popup`、`popupDom=real`；
  - 控制台点「开始」完整跑通注册弹窗 → 关小叉 → 我的页 → 系统设置 → 修改密码 → 保存成功账号 → 退出登录：
    - 新分组「分组 23」（id 24）3/3 完成，保存账号为 `mock_user_002`、`mock_user_001`、`mock_user_003`，全部 `SUCCESS`，初始密码均已落库（`init_password_cipher` 非空）；
    - Mock 服务端 3 个会话最终 `loggedIn:false` 并轮换到下一批 `mock_user_004/005/006`，证明提取和后续流程均正确，没有出现 `账号=809954` 之类错配；
  - 真机流程无右分发后死循环/超时，三个槽位一次全部成功。

## 已知限制

- 真实站点 `https://yymh1627.com` 的 E0 真机验证仍未进行；本次通过真实节点顺序的 Mock 变体复现并验证了错序场景。
- `dialogText` 依赖 `inDialog` 对弹层根的识别；若真实站点弹层既无 dialog/aria 语义也无弹层类名且不满足浮层几何规则，仍会退回整页 `pageText`（`body.innerText` 本身是视觉顺序，通常仍可正确提取），Kotlin 视觉行兜底仅覆盖节点流。