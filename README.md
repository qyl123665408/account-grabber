# 账号领取（AccountGrabber）

安卓手机 / 平板上的站点账号自动领取与分组管理 App（Kotlin + Jetpack Compose + Room + 系统 WebView）。

内置浏览器自动完成"打开网站 → 识别分发结果并提取账号/初始密码 → 登录 → 系统设置 → 修改为小组密码 → 退出登录 → 等待 → 再领取"的循环，把账号按分组保存；支持**串行**与**无痕并行**（单 Web Worker 进程 + 每槽位独立 WebView Profile 隔离）、分组领满停滞、失败退避、本地 HTTP 接口、CSV/TXT/JSON 导出，以及**应用内检查更新**。

> 当前状态：**规划阶段**。需求与方案已确认（`Projectplan/Projectplan1.0.md`，V1.1），将按 P0–P7 里程碑分阶段提交可运行工程与发布包。

## 文档

- [Projectplan/Projectplan1.0.md](Projectplan/Projectplan1.0.md)：项目计划书 V1.1（技术选型、模块划分、状态机、数据表、HTTP 接口、配置、权限、自测、里程碑、GitHub 仓库与检查更新设计）
- [Projectplan/InitialProjectProposal.md](Projectplan/InitialProjectProposal.md)：项目初期需求（V2）

## 目录

- `Projectplan/`：需求与计划书
- `apk/`：发布用签名安装包（`AccountGrabber-v<版本>.apk`，随 Release 发布）
- `update.json`：应用内检查更新使用的静态清单（首次发布时提交）
- 源码工程（Gradle 多模块）：P0 起加入

## 检查更新

App 内「设置 → 版本与更新」可手动检查，启动后默认每 24 小时自动检查一次：

1. 并发读取 `update.json` 的 4 条线路（jsDelivr `@latest` ×3 + `raw.githubusercontent.com/main` 兜底），取 `versionCode` 最高的一份；不调用 GitHub API；
2. 发现新版本后通过系统 DownloadManager 下载 APK；
3. 安装前校验 SHA-256、包名、版本号、签名证书指纹四项，全部通过才调起系统安装器覆盖安装；
4. 领取运行中只提示不打断，确认更新会先停止服务再下载安装。

## 发版约定

- 提升 `versionCode`（+1）与 `versionName`，用固定签名密钥构建 release APK 并放入 `apk/`；
- 更新根目录 `update.json`（`versionCode`、`versionName`、`apkUrls`、`apkSha256`、`notes`）与 `README.md`；
- 提交并打标签 `vX.Y.Z`，创建同名 GitHub Release 附 APK、`update.json`、`SHA256SUMS.txt`。
- 签名密钥与口令只保存在本地，不入库。

## 许可

[MIT](LICENSE)