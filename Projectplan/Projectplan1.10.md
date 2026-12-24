# 项目计划书 V1.10（修复退出登录确认弹层未识别导致的 LOGOUT 超时）

**项目：网站账号自动领取与分组管理 App（Android）— 1.10 退出确认兜底版**

> 基线：`Projectplan1.09.md`（v1.0.9，节奏/关页修复）
> 触发：用户反馈 v1.0.9 真实站点失败；失败卡片（创建 12-24 18:04:22）：
> `失败步骤：LOGOUT`，`LOGOUT_FAILED: 未找到页面级「退出登录」入口 ... page=帐号 url=.../pages/user/index`
> 诊断：`命中=1 [vp=true,dlg=false,obs=true,clk=true,y=489,by=div.uni-mask[pos=fixed,z=999,pe=auto,txt=]] 可滚动目标=56`
> 证据：`versionName=1.0.9,versionCode=10,passwordChanged=true`；页面文本末尾已出现
> `退出当前帐户？ 取消 确定`，说明点击退出登录后确认弹层已经打开，但流程未点「确定」，卡在遮罩后的退出按钮直到超时。

---

## 1. 根因

1. 真实站点点击「退出登录」后弹出 uni-app `uni.showModal` 确认框（`div.uni-mask` 遮罩 + 取消/确定）。
2. v1.0.9 的 `AuthFlow.logoutForClaim` 只在 `snap.nodes.any { it.inDialog }` 时才调用 `dialogConfirmButton`；真实页面快照里确认弹层节点未被可靠标成 `inDialog`，而整页文本已经明确包含「退出当前帐户？ 取消 确定」。
3. 于是流程识别不到确认按钮，退出按钮被 `div.uni-mask` 遮住（`obs=true`），反复触发 DOM click 兜底也无响应，直到超时；同时循环把 `deadline` 检查放在确认弹层处理之前，晚间出现的确认框也可能被直接判超时。

## 2. V1.10 修复

1. **确认弹层文本兜底识别**（`AuthRecognizer.dialogConfirmButton`）：
   - 保持原有 `inDialog` 强识别；当 `inDialog` 弹层语境不成立时，若整页文本出现明确退出确认语境（`退出当前帐户/账号/帐号`、`确认退出`、`确定退出` 等，或同时含 `退出/取消/确定`），允许按独立确认词兜底识别。
   - 兜底仅接受独立确认词：`确定/确认/确认退出/确定退出/好的/是`，排除页面级 `退出登录` 按钮和弹层标题，绝不点 `取消` 等危险文案。
   - 返回 reason=`OK_TEXT_MODAL` 便于日志区分。
2. **退出流程优先处理确认框**（`AuthFlow.logoutForClaim`）：
   - 把登录态确认 → 退出确认弹层处理放在 `deadline` 检查之前，晚出现的确认框也能被点击。
   - 首次用普通点击，确认框仍在则第二次改用 DOM click；同一签名/节点最多 2 次，仍无效抛出明确错误（带确认按钮 id/inDialog/reason、当前页）。
   - 确认框关闭后给页面 2.5 秒进入未登录态，避免立刻重复点退出入口。
   - 失败诊断追加：`确认按钮=<id:text:dlg>` 或 `未识别(reason)`、是否含退出确认弹层文案。
3. **版本**：`versionCode=11 / versionName="1.0.10"`，设置页标题更新为 V1.10。

## 3. 测试

- `AuthFlowTest`：新增「退出登录 → 出现 `退出当前帐户？ 取消 确定`，确认按钮 inDialog=false，仍应点确定并成功退出」回归。
- `AuthRecognitionTest`：新增 `uni-modal` 文字兜底识别用例 + 无关「更新提示 取消/确定」不误触发用例。
- 全量 150 个单元测试通过（0 失败 0 跳过），`assembleDebug` 通过；测试平板 HA2CMD94 安装 v1.0.10-debug 确认版本与启动。

## 4. 发布

- 提交推送 main、打 tag `v1.0.10`、GitHub Actions 构建 Release，校验 APK 大小/SHA-256/签名与 `update.json`。