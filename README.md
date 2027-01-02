<div align="center">
  <img src="docs/images/rimoat_banner.svg" alt="Rimoat" width="100%" />

  <p>一个红外遥控器软件，支持多种设备。</p>

  <p align="center">
    <a href="https://github.com/FreeDivers/Rimoat/stargazers"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/github/stars/FreeDivers/Rimoat?style=flat&label=Stars&labelColor=2A3320&color=4E7F08" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/github/stars/FreeDivers/Rimoat?style=flat&label=Stars&labelColor=E8EDE0&color=3E6700" /><img alt="GitHub Stars" src="https://img.shields.io/github/stars/FreeDivers/Rimoat?style=flat&label=Stars&labelColor=E8EDE0&color=3E6700" /></picture></a>
    <a href="https://github.com/FreeDivers/Rimoat/releases"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/github/v/release/FreeDivers/Rimoat?style=flat&label=Release&labelColor=2A3320&color=4E7F08" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/github/v/release/FreeDivers/Rimoat?style=flat&label=Release&labelColor=E8EDE0&color=3E6700" /><img alt="GitHub Release" src="https://img.shields.io/github/v/release/FreeDivers/Rimoat?style=flat&label=Release&labelColor=E8EDE0&color=3E6700" /></picture></a>
    <a href="https://github.com/FreeDivers/Rimoat/commits"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/github/last-commit/FreeDivers/Rimoat?style=flat&label=Last%20Commit&labelColor=2A3320&color=4E7F08" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/github/last-commit/FreeDivers/Rimoat?style=flat&label=Last%20Commit&labelColor=E8EDE0&color=3E6700" /><img alt="Last Commit" src="https://img.shields.io/github/last-commit/FreeDivers/Rimoat?style=flat&label=Last%20Commit&labelColor=E8EDE0&color=3E6700" /></picture></a>
    <picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/badge/Language-Kotlin-4E7F08?style=flat&labelColor=2A3320" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/badge/Language-Kotlin-3E6700?style=flat&labelColor=E8EDE0" /><img alt="Language: Kotlin" src="https://img.shields.io/badge/Language-Kotlin-3E6700?style=flat&labelColor=E8EDE0" /></picture>
    <a href="LICENSE"><picture><source media="(prefers-color-scheme: dark)" srcset="https://img.shields.io/badge/License-GPL--3.0-4E7F08?style=flat&labelColor=2A3320" /><source media="(prefers-color-scheme: light)" srcset="https://img.shields.io/badge/License-GPL--3.0-3E6700?style=flat&labelColor=E8EDE0" /><img alt="License: GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-3E6700?style=flat&labelColor=E8EDE0" /></picture></a>
  </p>

  <p>
    简体中文 | <a href="README.en.md">English</a>
  </p>
</div>

## 软件特色

- 离线匹配常见家电。可用原遥控器再按一个键缩小范围，也可跳过补录直接试按。自动试按每隔 1.5 秒试一组不同的信号，支持暂停、返回上一组和撤销反馈。
- 红外信号学习（支持 USB 接收头、`USB IR Toy v2`、`YS-IRTM` 串口模块与兼容内置接收器）
- 外接 USB/串口/音频红外发射与持久化 USB 插入授权
- 收藏多位频道宏
- Material 3 Expressive 界面、桌面小组件与系统快捷设置磁贴（支持锁屏直达）

## 软件截图

<div align="center">
  <table>
    <tr>
      <td align="center"><img src="docs/images/home-v2-zh.webp" alt="遥控器首页" width="210" /><br /><sub>遥控器首页</sub></td>
      <td align="center"><img src="docs/images/ac-remote-v2-zh.webp" alt="空调遥控" width="210" /><br /><sub>空调遥控</sub></td>
      <td align="center"><img src="docs/images/tv-remote-zh.webp" alt="电视遥控" width="210" /><br /><sub>电视遥控</sub></td>
    </tr>
    <tr>
      <td align="center"><img src="docs/images/appliance-types-v2-zh.webp" alt="设备类型" width="210" /><br /><sub>设备类型</sub></td>
      <td align="center"><img src="docs/images/brands-v2-zh.webp" alt="品牌列表" width="210" /><br /><sub>品牌列表</sub></td>
      <td align="center"><img src="docs/images/widgets-v2-zh.webp" alt="2×2 空调小组件" width="210" /><br /><sub>2×2 空调小组件</sub></td>
    </tr>
  </table>
</div>

## 支持的语言

- 简体中文
- 繁體中文
- English
- 日本語

## 工程结构与本地存储

Rimoat 采用离线优先的 11 模块分层架构（见 [settings.gradle.kts](settings.gradle.kts)，依赖方向由 `ModuleBoundaryTest` 校验；全部插件与依赖版本集中于 [gradle/libs.versions.toml](gradle/libs.versions.toml)，各库模块自持 `consumer-rules.pro` 混淆规则）：

- **核心层**（自底向上单向依赖）：`:core-model`（领域模型、收藏频道宏定义及纯业务单测）、`:core-i18n`（多语言资源与本地化封装）、`:core-ir`（内置/USB/串口短保活/音频发射与 `UsbSerialIrLearner` 等红外接收学习）、`:core-data`（Room 数据库、离线码库查询与繁体品牌名 `name_tw`、纯 Kotlin 参数化空调协议引擎、`StaticButtonSignalGrouping`、非阻塞页缓存命令日志 `RemoteCommandJournal`、备份/撤销与命令执行）、`:core-ui`（MD3E 主题、动效原语与通用组件）。
- **特性层**（仅依赖核心层，彼此隔离）：`:feature-home`（首页、搜索、级联筛选与统一接收硬件门控）、`:feature-control`（通用/空调遥控面板、验证结论、收藏频道宏与接收硬件门控）、`:feature-pairing`（离线码库匹配、多键联合识别、按波形分组自动试按、反馈撤销与空调试按状态承接）、`:feature-learning`（自定义红外学习向导）、`:feature-widget`（Jetpack Glance 桌面小组件、配置页与 `WidgetRuntime` 状态差异定向刷新）。
- **应用入口**：`:app`（Koin 依赖图 `AppModules`、`MainActivity`、`UsbAttachActivity` 持久 USB 授权、`RemoteQuickTileService` 快捷设置磁贴、Navigation 3 导航、设置页、桌面快捷方式、离线资产 `app/src/main/assets/` 与集成/Roborazzi 测试）。

遥控器、房间、红外码库与偏好数据 100% 本地离线保存在设备端，无云端账号、无后台统计或数据上传。应用声明的网络（`INTERNET`）与安装（`REQUEST_INSTALL_PACKAGES`）权限仅用于用户在「设置 -> 检查更新」中手动检查并安装 GitHub Releases 新版本（默认仅直连 GitHub 官方地址；仅在直连失败且经用户弹窗明确确认后，才通过展示的第三方代理镜像重试）：

- **Room 数据库（`rimoat.db`，WAL 模式）**：遥控器、回收站、房间与存储元数据的权威存储；旧版 JSON 文件在首次升级时由 `LegacyJsonToRoomMigrator` 原子迁移入库。
- **离线只读码库资产**：`app/src/main/assets/` 下的 `catalog_v1.db`（经 Git LFS 跟踪，含繁体品牌名 `name_tw` 与本地化键名映射；开源扩展部分整合自 `Lucaslhm/Flipper-IRDB`、`lirc-remotes`、`smartHomeHub/SmartIR`、`bengtmartensson/GirrLib` 与 `irext/database`（`MIT`））、`ac_index.json` 与 `ac_features.json`，配合 `:core-data` 纯 Kotlin 参数化空调编码引擎离线生成全部 103 套空调协议的基础状态、定时与扩展动作波形。
- **JSON 与轻量偏好**：外部备份（`RemoteBackup` JSON v2，导出前执行与导入一致的容量与往返校验；另支持 Flipper `.ir` / Pronto Hex / LIRC 导入导出）、导入撤销快照（`migration/before-import.json`）、非阻塞追加式命令日志（`remote-commands.json` + `.log`）、小组件配置（`widgets.json`）、串口配置（`serial_ir.json`）、学习草稿（`wizard-drafts/`）以及 `SharedPreferences`（外观、冷启动、触控板、发射源与 Android 12 及以下语言）。

详细界面规范与外设协议分别见 [DESIGN.md](DESIGN.md) 与 [docs/USB_IR_PROTOCOLS.md](docs/USB_IR_PROTOCOLS.md)。

## 构建与验证

构建环境需要 JDK 21、Android SDK（`compileSdk 37.1`、`minSdk 24`、`targetSdk 35`）及 Git LFS 资产（克隆后执行 `git lfs pull`）。Windows 下可将 `./gradlew` 替换为 `.\gradlew.bat`：

```bash
# 构建 Debug APK
./gradlew :app:assembleDebug --console=plain -q

# 运行纯模块单元测试（例如 core-model）
./gradlew :core-model:testDebugUnitTest --console=plain -q

# 定向运行应用层单元测试
./gradlew :app:testDebugUnitTest --tests 'org.qinyan.rimoat.ModuleBoundaryTest' --console=plain -q

# 本地 Roborazzi 无损 WebP 视觉验证（基准图位于本地被忽略的 app/src/test/screenshots/）
./gradlew :app:verifyRoborazziDebug --tests 'org.qinyan.rimoat.ui.screens.HomeSearchDiscoveryRoborazziTest' --console=plain -q

# 运行与 GitHub Actions PR / 发布门禁一致的核心回归套件（静态审计 + 全仓 11 模块非视觉单测 + XML 命中校验）与发布 Lint
python -B tools/core_regression_suite.py
./gradlew :app:lintRelease --console=plain -q

# 单独运行静态审计
python -B tools/audit_i18n.py
python -B tools/audit_public_files.py
python -B tools/test_release_workflow.py
```

## 参与共建

欢迎通过 [GitHub Issues](https://github.com/FreeDivers/Rimoat/issues) 或 [Pull Requests](https://github.com/FreeDivers/Rimoat/pulls) 为项目提供意见与建议，共同完善 Rimoat。

## 开源协议

本项目基于 [GNU General Public License v3.0 or later (`GPL-3.0-or-later`)](LICENSE) 开源，完整条款见根目录 [LICENSE](LICENSE)。
