# 项目计划书 V1.011 实施记录（v1.0.11 / versionCode 12）

基线：`Projectplan1.011.md`、`Projectplan1.10.md`（v1.0.10 / versionCode 11）。

## 根因
- 退出确认弹窗 `uni.showModal` 已出现（`pageText` 含「退出当前帐户？ 取消 确定」），但确认按钮在快照里缺失/未标记 `inDialog`：
  - 离屏 WebView 中 `.uni-fade-enter { opacity: 0 }` 可能不推进，`DomScripts.SNAPSHOT` 的 `styleVisible` 过滤掉确认按钮；
  - 确认按钮文案依赖 uni-app 本地化（简中/繁中/英文）或站点自定义文案；
  - 旧逻辑识别不到确认按钮后仍继续点击被 `div.uni-mask` 遮挡的页面级「退出登录」，最终超时并误报「未找到页面级退出登录入口」。

## 修改
1. **多语言 + 结构识别**
   - `AuthRecognizer.dialogConfirmButton` 扩展确认词：简中/繁中/英文（`确定/確定/OK/Confirm/Yes` 等）与退出语境独立确认词（`退出/退出登录/退出当前帐户` 等），排除 `取消/Cancel/关闭/Close/返回/否/No/注销`。
   - 弹窗语境与候选范围解耦：只要处于退出确认语境，`inDialog=false` 的独立确认词/弹层主按钮也可命中；`clipped`/`obscured` 只作为排序扣分不再直接丢弃（背景被遮挡按钮除外）。
   - 结构兜底：弹层内未知文案按钮排除取消后优先 primary 语义，否则按底部/最右侧选择。
   - 新增 `AuthRecognizer.isLogoutConfirmContext`：支持整页明确退出确认文案，或背景退出登录被 uni-mask/模态遮罩且存在取消+确认词；先从文本中剔除背景「退出登录」，避免「确定 + 退出登录」拼接误判无关更新弹窗。
   - 新增 `AuthRecognizer.dialogFailureDiagnostic`：输出弹层语境、遮罩信息、页面文本片段、最多 20 个按钮/可点击候选（文案/tag/class/inDialog/clipped/obscured/rect）。
2. **DOM 级弹层确认兜底**
   - 新增 Worker 命令 `clickModalConfirm`（`WorkerProtocol.T_CLICK_MODAL_CONFIRM` → `WebHost` → `WebPage.clickModalConfirm` → `DomScripts.CLICK_MODAL_CONFIRM` → `RemotePageGateway.clickModalConfirm`）。
   - JS 直接在当前 DOM 的弹层容器（`uni-modal`/`role=dialog`/自定义 modal/popup）内查找按钮，不经过 `styleVisible`/opacity 过滤；支持 `opacity:0`、`uni-fade-enter` 过渡未完成；排除取消/关闭词与背景页面级退出登录；点击后返回 `ModalConfirmResult`（found/clicked/text/tag/className/container/rect/candidates/reason）。
   - 新增 `PageGateway.clickModalConfirm()` 默认实现与 `ModalConfirmResult` 模型。
3. **退出循环**
   - `AuthFlow.logoutForClaim`：确认弹层语境成立但快照无确认节点时，只走 DOM 弹层确认兜底（最多 2 次），不再点击遮罩后的背景退出入口；确认失败明确报「退出确认弹窗已出现…确认按钮」并附候选诊断，不再误报「未找到页面级退出登录入口」。
   - 确认按钮点击后以「进入未登录态」或「退出确认弹层语境消失」判断弹层关闭。
4. **版本/界面**
   - `versionCode = 12`、`versionName = "1.0.11"`；设置页文案更新为「领取流程（V1.11 退出弹层 DOM 确认兜底）」。

## 测试
- 新增识别测试：繁中/英文/自定义确认词（`inDialog=false`）、未知文案结构兜底（右侧主按钮）、`clipped` 确认按钮、取消/关闭保护、遮罩+退出登录语境、失败诊断内容。
- 新增流程测试：快照缺失确认按钮走 DOM 弹层确认并成功退出、DOM 确认失败 2 次后带候选诊断且不重点背景退出、英文 `OK` 确认且不点 `Cancel`。
- JS 脚本用 Node 最小 DOM 验证：`opacity:0` uni-modal（简中 `确定`）、英文 `OK`、繁中 `確定`、未知文案选右侧主按钮、无关更新弹窗不点击。
- 本地全量单测与 debug 打包：156 个测试通过（0 失败），`assembleDebug` 成功；已安装 `HA2CMD94` 验证 `versionName=1.0.11-debug` / `versionCode=12`。

## 不在本次范围
- 离屏 WebView `screenshot()` 空白/OCR 与 attach 窗口改造（后续单独排期）；不改登录、改密、等待节奏与「更换帐号」策略。