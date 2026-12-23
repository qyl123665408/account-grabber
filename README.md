# 账号领取（AccountGrabber）

安卓手机 / 平板上的站点账号自动领取与分组管理 App（Kotlin + Jetpack Compose + Room + 系统 WebView）。

内置浏览器自动完成"打开网站 → 识别分发结果并提取账号/初始密码 → 登录 → 系统设置 → 修改为小组密码 → 退出登录 → 等待 → 再领取"的循环，把账号按分组保存；支持**串行**与**无痕并行**（单 Web Worker 进程 + 每槽位独立 WebView Profile 隔离）、分组领满停滞、失败退避、本地 HTTP 接口、CSV/TXT/JSON 导出，以及**应用内检查更新**。

> 当前状态：**规划阶段**。需求与方案已确认（`Projectplan/Projectplan1.0.md`，V1.2），将按 P0–P7 里程碑分阶段提交可运行工程与发布包。

## 文档

- [Projectplan/Projectplan1.0.md](Projectplan/Projectplan1.0.md)：项目计划书 V1.2（技术选型、模块划分、状态机、数据表、HTTP 接口、配置、权限、自测、里程碑、GitHub 仓库与无梯子检查更新设计）
- [Projectplan/InitialProjectProposal.md](Projectplan/InitialProjectProposal.md)：项目初期需求（V2）

## 目录

- `Projectplan/`：需求与计划书
- `apk/`：发布用签名安装包（`AccountGrabber-v<版本>.apk`，随 Release 发布）
- `update.json`：应用内检查更新使用的静态清单（首次发布时提交）
- 源码工程（Gradle 多模块）：P0 起加入

## 检查更新（不用梯子）

GitHub 只作为**代码托管与发布源头**，不是用户实际下载的来源。App 检查更新只请求国内可直连的静态文件，**不调用 GitHub API、不要求能访问 github.com**：

1. 并发读取 `update.json` 的清单线路（设置页填了自有 CDN 基址则排第一顺位 → jsDelivr `@latest` ×3 → `raw.githubusercontent.com/main` 兜底），取 `versionCode` 最高的一份；
2. 发现新版本后通过系统 DownloadManager 按 `apkUrls` 顺序换线下载 APK（自有 CDN → jsDelivr → 加速代理 / raw 兜底）；
3. 清单与 APK 一律指向版本化 tag（`@vX.Y.Z`），避开 `@main` 缓存滞后；APK 超过 jsDelivr 约 20 MB 单文件上限后改由自有 CDN / GitHub Release 资产分发，步骤 1 的 `update.json` 仍可走 jsDelivr；
4. 安装前校验 SHA-256、包名、版本号、签名证书指纹四项，全部通过才调起系统安装器覆盖安装；签名才是安全边界；
5. 领取运行中只提示不打断，确认更新会先停止服务再下载安装。

## 发版约定

- 提升 `versionCode`（+1）与 `versionName`，用固定签名密钥构建 release APK 并放入 `apk/`，记录 SHA-256；
- 更新根目录 `update.json`（`versionCode`、`versionName`、`apkUrls`、`apkSha256`、`apkSize`、`notes`）与 `README.md`；
- 提交并打标签 `vX.Y.Z`（tag 快照包含 `update.json` 与 `apk/`），创建同名 GitHub Release 附 APK、`update.json`、`SHA256SUMS.txt`；启用自有 CDN 时同步上传 APK；
- 签名密钥与口令只保存在本地，不入库。

## 许可

[MIT](LICENSE)