# Rimoat

## 0. 默认协作与分级验证（最高优先级）

> **优先级**：本节优先于本文件其他章节和 `docs/` 中的构建、测试、Lint 与模拟器规则；用户当前明确指令优先。

- 始终使用通俗的简体中文沟通。修改后说明改了什么、实际验证结果、测试耗时、截图位置及能否运行预览；未运行的检查不得宣称通过。

### Android UI 与功能验证规范（分级双轨制）

1. **第一顺位（日常 90% 场景，默认强制使用）：Robolectric + Roborazzi**
   - 凡修改 Jetpack Compose 界面布局、样式、文案、主题适配、表单输入、按钮点击、页面状态流转及常规 Bug 修复，一律在 `src/test/` 编写或更新相关 JVM 本地测试，无需用户另行要求。
   - 使用 `./gradlew :app:recordRoborazziDebug --tests '<相关测试类>' --console=plain -q`（Windows 用 `.\gradlew.bat`，其他模块替换 `:app:`）运行交互，通过 `captureRoboImage()` 导出交互前后的**无损 WebP** 截图（长期格式，不改回 PNG），并直接打开图片做视觉验收，确认界面、文字和操作结果正常，非白屏或黑屏。
   - 保持 `isIncludeAndroidResources = true` 与 `GraphicsMode.NATIVE`；复用真实页面与资源，编写有意义的交互与状态断言。已有参考图先核对差异，符合预期再更新，严禁重录掩盖回归；比对使用 `verifyRoborazziDebug`。
   - MD3E 组件与动效修改须覆盖点击、选择、忙碌禁用与操作结果并校验截图；弹簧动画按状态收敛等待，不依赖固定补间时长。Dialog 等独立宿主的大字号测试在创建内容前调用 `RuntimeEnvironment.setFontScale()` 设置真实资源字号，核对实际 `fontScale` 与按钮滚动可达性，不得仅在外层覆盖 `LocalDensity`。
   - **严禁**在常规开发中启动 Android CLI 无头模拟器（QEMU）或调用 ADB；不得因测试未写、依赖下载或编译失败改走模拟器。

2. **第二顺位（特殊 10% 场景，仅作备用）：Android CLI + 无头 QEMU + ADB**
   - 仅当涉及 JVM 无法真实模拟的能力（WebView、视频播放、地图、相机预览、系统原生权限弹窗、真实软键盘遮挡、通知栏、跨应用跳转）或大功能彻底完工后的最终全链路冒烟验收时，才允许启用。
   - **启用前必须说明原因**：启动前先用一句话向用户说明为何 Roborazzi 无法覆盖该能力或本次全链路验收范围。
   - **用完即焚（强制回收）**：本次启动的每个无头 QEMU 无论成败或中断，结束前必须通过 `try/finally` 执行 `adb -s <本次序列号> emu kill`（ADB 不可用时仅停止已核实属于本次启动的 QEMU 进程），核验退出，绝不常驻后台或误关用户已有实例。
   - 完整保留现有 Android CLI / 无头 QEMU / ADB 脚本与配置作为备用，不删除或破坏。

### 执行范围与失败上限

- 纯文档、AI 规则文件修改只做静态检查，不运行 Gradle、测试或模拟器；应用里的文案修改属于第一顺位，不能当作文档例外。
- 默认只运行本次改动相关的测试，用 `--tests` 限定范围。不自动扩展为全量单元测试、Lint、`check`、`build`、release/optimized 构建或全部 Instrumentation；第二顺位确需的最小构建和设备测试按需执行，其他重型检查由用户明确要求。
- 每条 Gradle 命令都必须带 `--console=plain -q`。失败时只检查关键错误，不输出大段堆栈。
- **最多修复重编译 2 次**：首次编译失败后，最多修复并重试两次；仍失败就立即停止，用通俗中文说明阻碍，不继续循环或自动改走 QEMU。

### Git 提交与一键发版

- 每完成一个小功能并经用户确认后，主动执行一次规范 `git commit`（英语 `type(scope): summary`，scope 可省），仅提交已确认的相关改动。
- 严禁删除、覆盖或破坏 APK 签名配置、密钥及 GitHub Secrets，保持构建脚本与工作流签名引用有效，不得为绕过构建失败移除签名或换密钥。
- 用户说“发版”或“发布新版本”时，自动按以下固定顺序执行：

1. **检查本地改动**：用 `git status` 与 diff 核对暂存、未暂存及未跟踪文件，明确发布范围；保留已有工作，不擅自丢弃或混入无关文件（Git 仅反映磁盘状态，不得据此断言编辑器无未保存内容）。
2. **编写更新说明**：以上一发布 git tag 为基准，审阅至今全部代码改动（含拟发布本地改动），用面向普通用户、通俗易懂的简体中文和英文概括变化，覆盖保存至根目录 `RELEASE_NOTES.md`（不追加历史或流水账），固定模板：

   ```markdown
   ### 简体中文

   本次版本的中文更新说明。
   ### English

   English release notes for this version.
   ```

3. **建议版本并等待确认**：小修补递增末位（如 `v1.0.1`），新功能递增中位并归零末位（如 `v1.1.0`）。将建议版本号、完整中英文更新说明及需同步的版本字段一并发给用户；未收到“确认/可以”前严禁提交、打 tag 或推送。
4. **确认后自动发布**：收到确认后同步版本字段，以英语提交信息提交 `RELEASE_NOTES.md`、版本变更与已确认代码，创建对应 tag 并连同发布分支一起推送 GitHub 触发打包工作流。核对推送与工作流状态；失败如实说明，严禁擅自覆盖已有 tag 或强制推送。

本文件保留核心约束与现行工具索引：

| 任务 | 参考文档与工具 |
|---|---|
| 项目概览、架构与命令 | [README.md](README.md) |
| UI、交互与小组件规范 | [DESIGN.md](DESIGN.md) |
| USB/串口红外协议说明 | [USB 红外协议说明](docs/USB_IR_PROTOCOLS.md) |
| 核心回归与 XML 校验 | [tools/core_regression_suite.py](tools/core_regression_suite.py) |
| CI 与发布工作流测试 | [tools/test_release_workflow.py](tools/test_release_workflow.py) |
| 小组件预览同步与校验 | [tools/sync_widget_previews.py](tools/sync_widget_previews.py) |
| 公开仓库隐私与路径审计 | [tools/audit_public_files.py](tools/audit_public_files.py) |
| 国际化与码库标签审计 | [tools/audit_i18n.py](tools/audit_i18n.py) |
| 品牌图标与矢量资源校验 | [tools/verify_brand_assets.py](tools/verify_brand_assets.py) |

## 1. 技术栈与运行环境
- **语言与构建**：Kotlin `2.2.10`（AGP 内置）、KSP `2.3.6`、AGP `9.5.2`、Gradle `9.6.0`、JDK 21、`compileSdk 37.1`（`minSdk 24`/`targetSdk 35`，纯 Kotlin/JVM 构建，无 NDK/CMake 依赖）。全部插件与库版本集中维护在 [gradle/libs.versions.toml](gradle/libs.versions.toml)，各模块自持 `consumer-rules.pro` 混淆规则（`app/proguard-rules.pro` 仅留应用级规则）；本机 JDK 路径仅在当前进程配置，不写入受跟踪文件。
- **UI、导航与 DI**：Compose BOM `2026.11.01`、MD3E、Navigation 3 `1.2.2`、AppCompat `1.7.1`、Lifecycle `2.11.1`、Koin `4.1.1`（`AppModules.kt` 前台与小组件共享进程图）；`MainActivity` 与 `WidgetConfigurationActivity` 均继承 `AppCompatActivity`。
- **测试与小组件**：Robolectric `4.14.1` + Roborazzi `1.79.0`（原生图形 + 无损 WebP，见第 0 节）；Glance `1.2.0` + WorkManager `2.11.2`（不受 Compose BOM 管理，见第 8 节）。
- **持久化与硬件**：Room `2.8.5`（SQLite WAL `rimoat.db`）+ `kotlinx.serialization-json` `1.7.3` + `SharedPreferences`（业务离线；应用内更新声明 `INTERNET`/`REQUEST_INSTALL_PACKAGES`，仅经用户触发直连 GitHub Releases，或经同意走 `gh-proxy.com`/`gh-proxy.org` 代理）；内置 `ConsumerIrManager`、USB/串口（`usb-serial-for-android` `3.9.0`）、音频发射与外置接收学习。

## 2. 模块与包结构规范
11 模块分层（[settings.gradle.kts](settings.gradle.kts)），核心层单向依赖由 `ModuleBoundaryTest` 守卫，特性模块仅依赖核心层且彼此隔离：
- **核心层**（自底向上）：`:core-model`（`Models`/`AcSettings`/`AcTimerSchedule`/`ApplianceType`/`IrSignal`、收藏频道宏定义及纯单测）→ `:core-i18n`（`core-i18n/src/main/res/values*/`、`AppLanguage`/`AppStrings`/`UiText`/`AtomicLocalFile` 与格式化映射）→ `:core-ir`（`IrTransmitter`/`IrTransmitterManager`/`IrProtocolEncoder`、内置/USB/串口短保活/音频发射及 `hardware/learning/`，含 `UsbSerialIrLearner` 支持 `USB IR Toy v2` 与 `YS-IRTM` 学习）→ `:core-data`（`RimoatDatabase`、迁移、`RemoteRepository`、`RemoteBackupCodec`、`RemoteCommandExecutor`、`RemoteCommandJournal`、`AcSignalStore`/纯 Kotlin 101 协议空调编码引擎 `ac/AcProtocolEngine`、`Protocol670AcEncoder`、`IrDatabaseRepository`（含繁体品牌名 `name_tw` 与本地化码库键名）、`StaticButtonSignalGrouping` 与偏好）→ `:core-ui`（`ui/theme/`、`ui/motion/`、`ui/components/`、备份与学习通用弹窗）。
- **特性层**：`:feature-home`（首页、悬浮搜索、级联筛选与统一接收硬件门控）、`:feature-control`（遥控面板、验证结论、收藏频道宏与接收硬件门控）、`:feature-pairing`（码库匹配、反馈撤销、按波形分组的 1.5 秒自动试按、暂停和返回上一组与空调试按状态承接）、`:feature-learning`（学习向导与草稿）、`:feature-widget`（Glance 小组件、配置页与 `WidgetRuntime`）。
- **应用入口**：`:app`（`IrRemoteApplication`、`AppModules`、`MainActivity`、`UsbAttachActivity`、`RemoteQuickTileService`、`AppNavHost`、`SettingsScreen`、`RemoteShortcutManager`、`app/src/main/assets/` 与集成/Roborazzi 测试 `app/src/test/`）。

## 3. 核心硬件抽象层（统一接口）
UI 与小组件层不得感知信号发送通道，所有发射统一经 `IrTransmitterManager`（或 `RemoteCommandExecutor`）路由：
- **接口与信号**：以 `:core-model` 的 `hardware/IrSignal.kt`（`IrSignal.Raw` 微秒脉冲、`IrSignal.Nec` 地址与命令码）和 `:core-ir` 的 `hardware/IrTransmitter.kt`（`IrTransmitter`、`TransmitterType`）为准。
- **编码转换、授权与接收门控**：`IrSignal.Nec` 发往仅支持脉冲的通道前经 `IrProtocolEncoder` 转为 38000Hz `IrSignal.Raw`；已连接并授权外置 USB/串口设备时优先路由外置（`UsbAttachActivity` 声明 `USB_DEVICE_ATTACHED` 支持持久授权，串口会话按短保活复用），否则回退内置红外或模拟模式。接收学习统一支持内置 OEM、USB 接收头与串口 `UsbSerialIrLearner`（`USB IR Toy v2`/`YS-IRTM`）；首页、搜索、控制页、布局编辑与验证结论共用接收硬件门控。受限学习入口保留禁用外观，首次点击或使用无障碍操作即提示原因。普通受限遥控键保留连按提示。

## 4. 本地数据模型与持久化
- **Room 权威库（`rimoat.db`，WAL，schema 导出至 `core-data/schemas/`）**：含 `remotes`（分块读取防 2 MiB `CursorWindow` 溢出）、`trash_remotes`、`rooms`、`storage_meta`（迁移与撤销导入事务标记）；按键、布局、空调状态与验证结论以 JSON 存于列内。旧 `filesDir/remotes/*.json`、`.trash`、`rooms.json` 及挂起日志由 `LegacyJsonToRoomMigrator` 原子迁入。
- **JSON 文件职责**：外部备份走 `RemoteBackupCodec`（v2 导出复用导入上限 ≤500 遥控器/房间、≤8 MiB UTF-8；另支持 Flipper `.ir`/Pronto/LIRC）；`migration/before-import.json`（两阶段提交，独立容量策略）存导入撤销快照；`remote-commands.json` + `.log`（`RemoteCommandJournal` 非阻塞页缓存快速路径追加 NDJSON 增量并定期压缩）存命令日志；`widgets.json`（`WidgetStore`）、`serial_ir.json`、`wizard-drafts/` 存小组件、串口与学习草稿。
- **轻量偏好（`SharedPreferences`）**：`rimoat_theme_prefs`、`rimoat_launch_prefs`、`rimoat_touchpad_prefs`、`rimoat_transmitter`、`rimoat_update_prefs`、`rimoat_language`（Android ≤12）及 `ir_db_meta`/`ac_signal_store_meta`。
- **兼容性**：演进 `@Serializable` 模型须给新增字段默认值，不破坏 `AcSettings.isLegacyState()`/`nativeState()`/`stateKey()` 及旧库/备份反序列化；改 Room 结构须导出 schema 并补迁移测试。

## 5. 严格编码规范
1. **禁止传统 XML 界面布局**：应用页用 Jetpack Compose，小组件主体用 Jetpack Glance。保留 `AndroidManifest.xml`、USB filter、Widget provider 元数据及必要资源；`res/layout` 仅限小组件预览、初始加载与失败回退最小布局（优先复用 Glance 内置资源，详见第 8 节），禁止新增 XML 页面或小组件主界面。
2. **触觉与无声点击**：遥控按键触发须调用 `LocalHapticFeedback.current.performHapticFeedback(HapticFeedbackType.LongPress)` 或 `VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)`。全局关闭点击音：主题及 Dialog/Popup 等独立宿主统一 `SoundEffectOnInteraction(enabled = false)`，不开启默认点击音或新增自定义音效，保留现有触觉。
3. **非阻塞硬件 I/O**：`ConsumerIrManager.transmit()` 与 USB/串口传输置于 `withContext(Dispatchers.IO)`，确保高频连按不阻塞主线程。
4. **防御性硬件检查**：妥善处理缺失 `FEATURE_CONSUMER_IR` 与 USB 动态插拔，严禁崩溃；无硬件时提供模拟/日志模式。
5. **复用成熟协议**：红外发射、通信、编码或码库异常优先对照 [USB 红外协议说明](docs/USB_IR_PROTOCOLS.md) 与开源成熟协议规范排查，避免重复造轮子。


### 5.1 Android 国际化与多语言规范（i18n）

1. **文案资源化**：Kotlin、Compose、Glance 与允许保留的 XML 中禁止硬编码用户可见文案（标题、按钮、提示、错误、状态、无障碍名称）。统一在 `res/values/` 定义并通过 `stringResource`、`getString` 或统一封装读取（XML 用 `@string/...`）；可按模块拆分为 `strings.xml`、`screen_strings.xml`、`widget_strings.xml` 等，各语言目录键名一致。纯 JVM 测试回退限于统一封装或测试夹具，不得另建独立翻译源。
2. **命名约定**：新增键名用小写 `snake_case`，按 `<screen_or_module>_<element>_<description>` 命名（跨页复用可用 `common_` 前缀）；键名表达用途，不含语言标识，不随译文改名。
3. **完整句子与位置占位符**：动态文案采用完整句子与 `%1$s`、`%2$d` 位置占位符，禁用无编号 `%s`/`%d` 或拼接已译片段；各语言参数索引与类型必须一致，允许按语法调整词序。
4. **XML 转义**：ASCII 单/双引号用 `\'`、`\"` 转义，遵守 `&`、`<` 等 XML 转义规则；编辑后先做静态校验，再按第 0 节第一顺位运行本地测试与截图验收。
5. **复数与禁译标记**：数量影响措辞时用 `<plurals>`（`pluralStringResource` / `getQuantityString`）。固定品牌标识、URL、协议名及纯开发调试文本标记 `translatable="false"`；有官方译名的品牌不一概禁译，用户可见错误不得标为调试文本跳过翻译。
6. **布局适应性**：文本容器与按钮优先自适应、权重、换行或滚动，防译文截断；正圆遥控键、图标与 `>=48dp` 触控热区保持规定尺寸，长标签在控件外换行并配完整无障碍名称。间距与对齐用 `start`/`end`，物理方向键与方向语义图标不随 RTL 机械镜像。
7. **展示与持久化分离**：切换语言不得改写用户自定义遥控器名、房间名、按键名或已存信号。内置键、枚举与码库名在展示边界按稳定 ID 映射本地化；业务逻辑、编码与序列化严禁依赖译文或批量改写持久化中文标签。
8. **切换与目录约束**：资源集中维护于 `core-i18n/src/main/res/`（默认英语 `values/` 与 `values-en/` 完全一致，另有 `values-zh/`、`values-b+zh+Hant/`、`values-ja/`），禁止静态永久缓存译文。地区限定须用 `values-en-rUS`、`values-zh-rTW` 或 BCP 47（`values-b+zh+Hant`），禁用 `values-en-US`/`values-zh-TW`；Manifest `localeConfig` 与 `app/src/main/res/xml/locales_config.xml` 保持同步。
9. **ViewModel 文案状态**：禁止为读字符串向 ViewModel 注入或持有 Activity/View Context。提示与错误统一用 `UiText` 携带 `@StringRes`/`@PluralsRes` 与参数在展示层解析（`DynamicString` 仅限用户输入或外部动态文本）；底层返回稳定错误类型（`AppError`），禁止按译文前缀判断错误类型或在 ViewModel 中缓存已译字符串。
10. **语言切换 API 与日期数字**：应用内切换统一由 `AppLanguage` 调用 `AppCompatDelegate.setApplicationLocales(LocaleListCompat)`，与 Android 13+ `LocaleManager`、`locales_config.xml` 及 Android ≤12 `rimoat_language` 共享单一来源；`AppLanguage.wrap(context)` 仅限 Widget 与后台非 Activity Context，严禁放入 Activity `attachBaseContext` 或改用 `updateConfiguration()` / `Locale.setDefault()`。日期、预计时间、持续时长与数字（`NumberFormat`）按应用资源 Locale 格式化并遵循 12/24 小时制、明确时区与 `minSdk 24` 兼容性；协议数值、JSON、稳定 ID 与机器日志保持机器格式。

### 5.2 产品文案设计规范（UX Writing）

- **适用范围与多语言协同**：适用于应用及小组件配置/提示中的全部用户可见文案（简 `values-zh/`、繁 `values-b+zh+Hant/`、英 `values/` 与 `values-en/`、日 `values-ja/` 同步保持自然真人语调、原因裁剪与去免责原则，由 `tools/audit_i18n.py` 统一校验；第 1、5 条中文句法与禁用词专用于简/繁中文）。标准遥控按键短名（如“电源”“音量+”）、硬件与协议专有名词（如 `NEC`、`Flipper .ir`、`YS-IRTM`、`IR Toy`）、桌面小组件盘面静态标签、开源许可原文及机器日志保持原有规范。凡增删占位符或调整语义，必须同步修改 Kotlin 调用处与五套语言目录，确保参数签名一致。
- **产品语调基准**：面向轻松 C 端生活工具，沟通姿态像懂行、靠谱、说话利索的同事当面提醒——有温度但克制，不端架子当说明书，也绝不刻意卖萌套近乎；同时严守状态真实性（明确区分物理红外发射、演示/模拟与未连接/未授权，不伪造电器实时状态）。

1. **中文气口与句法（省主语、不断气、去翻译腔）**：
   - **顺势省主语**：同一语境果断删掉多余的“您/你的/我们/系统/该操作”（能说“改好了”，绝不说“您的设置已被系统成功修改”）。
   - **消灭伪动词与被动句**：删掉“进行…操作”“完成…配置”“实现…功能”“被成功…”等说明书语法，直接用具体动词（如“再试一次”替代“进行重试操作”）。
   - **句间自然黏合**：单条提示含两句话时，绝不拆成两句孤立断气的短句；在转折、因果或递进处自然带上“不过、顺便、如果…就…、先…再…”或句末轻助词“了”，让上下句一口气顺下来。
2. **密度与跳读设计（分层留白，一处只说一件事）**：
   - **拒绝高密度长句**：单句不超过一个核心信息点，保证用户 1 秒跳读抓住重点。
   - **结构化呼吸感**：弹窗（Modal）、空状态（Empty State）与功能引导严格按【标题直接给核心状态或确认问题】+【正文用一句平实人话解释后果或下一步，绝不复读标题】+【按钮直接写具体动作动词】分层。
   - **节奏随场景起伏**：报错、阻断与按钮文案短促干脆，直给解法；首次引导与完成态可放慢半拍，以长短句结合带出具体使用画面。
3. **内容质感（具体白描替代空洞拔高，回应潜台词）**：
   - **只讲可感知的具体变化**：删掉自嗨式价值拔高与抽象形容词，换成具体动作或结果。
   - **点破当下潜台词**：针对用户此刻最担心的顾虑补半句定心丸（如学习或编辑保存受阻时，自然交代“刚录好的信号还在，别担心”）。
4. **原因裁剪法则（屏蔽底层死因，只留可感知结果与动作）**：
   - **屏蔽用户修不了的底层死因**：严禁向用户暴露代码级概念（接口认领、端点、句柄、音频焦点、编码器、PCM 样本、事务提交/回滚、字节计数、ID 标识校验、原始异常类名）。硬件或系统异常统一折叠为“没连上 / 发送中断 + 重新插拔 / 检查授权 / 重试”，底层细节仅写入 `Log`。
   - **删掉理所当然的状态免责**：操作、读取、校验或删除失败时，严禁画蛇添足解释“数据未更新”“原文件已保留”“当前数据未被修改/未受影响”（唯一例外：目标文件确实可能已被清空或只写入一部分、需提示用户换新文件名重新导出时，才如实说明）。
   - **只在用户可动手调整时给具体区间**：仅在填写表单、调高音量或配置硬件参数（波特率、串口序号、模块地址、字数/数量上限、载波范围）时给出合法区间；其余场景只给下一步动作。
5. **绝对禁区（负面清单 — 出现即重写，由 `tools/audit_i18n.py` 强制拦截）**：
   - **禁用否定对比与说教句式**：严禁“不是…而是…”“不仅…更是…”“没有…也没有…”“先别急着…先…”“重新定义”“不止于…”。
   - **禁用伪口语与油腻卖萌**：严禁“咱、就是说、摸清、要稳”及刻意儿化音；严禁“开小差啦、亲、宝子、小主”，禁止滥用波浪号`~`及句末“哦、呢、呀”。
   - **禁用怪异缩句与排比强迫症**：禁止“宾语前置+单字动词”口号体（如“进度看清，账目算准”）；禁止为凑字数对称硬拼三个四字短语或连续三句相同句式。
   - **禁用互联网黑话与空洞比喻**：严禁“赋能、抓手、闭环、心智、丝滑、沉浸式、保驾护航、第二大脑”及生硬文学比喻。
   - **禁用论证腔与消极否定词**：严禁出现“不是、而是、不完全、不足以证明、不能证明、不能仅凭、只能证明、不能只看、不能只凭、不能仅看、不能做、不足以说明、不必然、并非、并不是、不是说、尚不能、不代表、不能据此、不等于、不意味着、不能确认、不能简单、不构成、不能、不一定、不能把、不保证、更准确地说、不能承诺、无法证明、不能确定、不能当作、无法说明、不能断定、不能仅靠、并不能、不能说明、不能推出、不能断言、不能视为、只能说明、不能认定、并不、不等同于、不证明”及同类词汇（界面表达限制时改用正向表述，如“仅支持…”“请填…（…除外）”“暂不支持…”）。
6. **语感校准标尺（正反参考）**：
   - *异常提示（黏合断气句 + 屏蔽死因/回应顾虑）*：❌ `USB 接口认领失败。您的数据未更新。请检查连接后进行重试操作。` → ✅ `没连上 USB 红外器，拔下来重插一下再试试？`
   - *确认弹窗（信息分层 + 动词按钮）*：❌ `您确定要退出当前学习页面吗？未保存的学习信息将被系统永久清除。 [确定] [取消]` → ✅ 标题 `还没保存，确定退出吗？` / 正文 `现在退出的话，刚录的按键就白学了。` / 按钮 `[继续学习]` `[放弃并退出]`
   - *引导与更新说明（去否定对比、缩句与黑话）*：❌ `这不仅是一次匹配升级，更是遥控体验的重构！先别急着翻列表，把原遥控摸清，方案找准。` → ✅ `对码现在能直接识别原遥控器的信号了。对着接收器按一下，就能筛出匹配的方案。`
   - *轻提示（省主语 + 去被动翻译腔）*：❌ `您的备份导出任务已被系统成功保存，请前往文件夹进行查看。` → ✅ `备份存好了，也可以直接分享给其他设备。`

## 6. Android 开发与验证

运行第 0 节对应轨道的 Gradle 或设备验证时，遵守以下基础约束：
- 使用项目 `.\gradlew.bat` 并在当前进程配置兼容 JDK，禁止在 `gradle.properties` 中固化本机 Java 路径；所有 Gradle 命令必须带 `--console=plain -q`。
- 第二顺位设备命令明确指定 `--device=<serial>` 或 `-s <serial>`；同一设备的 Instrumentation 串行运行并检查独立 PASS，不与 Android CLI layout 同时占用 UiAutomation；测试包、主包与 ABI 必须匹配。
- 保护用户遥控器、房间、回收站和设置；修改模拟器字体、主题、尺寸、密度或旋转前记录原值并恢复；所有设备截图转存为 ≤ 1 MB 的 WebP；未实际运行的项目不得记为通过。

测试、CI 与码库约束：
- 纯模块单测位于所属模块，集成、`ModuleBoundaryTest`、`MotionConventionGuardTest` 与 Roborazzi 在 `:app`。PR（`.github/workflows/ci.yml`）与标签发布（`.github/workflows/release.yml`）共用 `python -B tools/core_regression_suite.py`（覆盖全部 11 模块非视觉单测与静态审计，强制核验每类 XML 命中 `> 0`）并执行 `./gradlew :app:lintRelease --console=plain -q`。
- `app/src/main/assets/` 下 `catalog_v1.db` 由 Git LFS 跟踪，101 套空调协议（913 套码库遥控器、39 套定时协议与扩展动作）统一由 `:core-data` 纯 Kotlin 参数化协议引擎离线合成；更新码库时同步维护 `ac_index.json`、`ac_features.json` 与 `CatalogUpgrade.VERSION`。

## 7. 设计规范

- 视觉、配色、字体、间距、组件样式、动效与交互细则以 [DESIGN.md](DESIGN.md) 与 `ui/theme/`（`Color.kt`、`Shape.kt`、`Spacing.kt`、`Theme.kt`、`Type.kt`）为准；改 UI 前先对照 [DESIGN.md](DESIGN.md)，涉及官方组件与 API 结合当前依赖查阅 `https://developer.android.com` 与 `https://m3.material.io/components`。
- 采用 MD3E（`MaterialExpressiveTheme` + `MotionScheme.expressive()`，高频遥控区局部 `MotionScheme.standard()`），从 `MaterialTheme.motionScheme` 或 `AppMotion` 读取弹簧：严格区分 Spatial 与 Effects（`dampingRatio = 1.0f` 零过冲），退场空间动效统一临界阻尼（`1.0f`），严禁硬截断欠阻尼 Spatial 进度、私改 `SpringSpec` 系数或建固定补间表。弹窗、浮层与同屏切换统一复用 `ui/motion/` 原语（`MotionContent` / `MotionAlertDialog` / `MotionBasicAlertDialog` / `MotionPopup` / `ExpressiveAnchoredDropdownMenu` / `ExpandSection` / `InlineNotice` / `StateSwap` / `StateFade` / `animateLayoutChange` / `animateItem`），由 JVM 守卫测试自动拦截裸写。
- 全屏页以 `ProvideExpressiveCanvas` 与 `ExpressiveSurface` 维持四级表面阶梯，遵守选中态 `primaryContainer`、统一分组标题与弹窗按钮主次规范；无边框页禁用硬边 `BorderStroke` / `OutlinedButton`，`ModalBottomSheet` 与 `AlertDialog` 内禁用深色 `ExpressiveSurface.canvas`。顶栏按角色选用 `ExpressivePageTopBar`（无底部 Navigation Bar）或 `ExpressiveCompactTopBar`；双页切换用 `ExpressivePageSwitcher`；短筛选/预设用 `ToggleButton`，全宽单选用 `ExpressiveSingleChoiceRow`（保留 `Role.RadioButton` / `selected`）；首页有数据时用底部 `HorizontalFloatingToolbar`（同心 `SearchBar` + `BottomExpandedFullScreenSearchBar` + 级联筛选）配右下角 `FloatingActionButtonMenu`，空库隐藏浮栏与 FAB；加载用 `LoadingIndicator` / `ContainedLoadingIndicator` / `LinearWavyProgressIndicator`。
- 完整保留 Material You 动态取色与 `pureBlackBackground`（AMOLED 纯黑仅覆盖既定基础表面）。UI 调整不得改动 ViewModel 业务逻辑或 `hardware/`，普通 App UI 任务不顺带修改 `widget/`。

## 8. 桌面小组件工程边界

视觉、响应式断点、系统圆角及按钮/文案禁令以 [DESIGN.md](DESIGN.md) 第 9 节为准；工程实现遵守以下边界：

- 主体使用 Glance `1.2.0`（不受 Compose BOM 管理，不自动升级工具链），与 App Compose 独立维护，不嵌入 `MaterialExpressiveTheme`、Compose 控件或弹簧；配置页用 Compose（最小配置 Activity 先设 `RESULT_CANCELED`，保存后同 ID 返回 `RESULT_OK`，取消保留旧配置，删组件只删实例设置）。新组件先明确场景、首要操作、至少三种空间布局及验收方案。
- 应用启动与 Robolectric 共用 `ComposeCompatibility.initialize()`（仅关闭 `ComposeUiFlags.isVectorDrawCacheSharingEnabled`，R8 一致，不作仅测试绕过）。保留各 `GlanceAppWidget` 独立类身份与 `ActionCallback` 反射入口。
- 发射统一经共用仓库、命令管线与 `IrTransmitterManager`（支持冷启动与互斥，按 AppWidget id 绑定，Action 用稳定 ID 重读最新数据；模拟状态不覆盖已存状态，沿用 App 通道设置）。快速点击采用有界策略，不静默合并加减、不积无界队列、不延迟重试或自动重放；默认 `updatePeriodMillis=0`。
- 共享 `WidgetLayoutSizes` 与预览尺寸桶（不把 options / `LocalSize` 当精确测量），热区 `>=48dp`、间距 `>=8dp`，按尺寸增减信息与列数而非等比缩放。`WidgetVisualTheme` 与 `LocalWidgetSurfaces` 同步日夜、动态色与颜色模式（不含 `pureBlackBackground`，不得宣称小组件支持 AMOLED 纯黑）。`WidgetRuntime` 按全局与单遥控视觉状态差异定向刷新受影响实例，跳过无关高频时间戳刷新，并处理加载/错误回退、删除恢复与失效绑定。
- 修改小组件视觉须校验真实 Glance 内容、配置预览（允许滚动，屏蔽发射/跳转/音效）和四语言日夜/窄高/200% 字号预览；选择器静态图由 `WidgetPickerPreviewRoborazziTest` 生成审阅并经 `tools/sync_widget_previews.py` 同步。

## 9. 公开仓库合规与洁净规范（强制执行）

受 Git 跟踪的全部文件（源码、注释、字符串资源、测试、配置、脚本、文档与提交信息）须保持通用专业，严禁引入以下 5 类内容：

1. **版权与私有协议敏感词**：严禁提及闭源安装包拆解、二进制协议分析、流量截取或第三方闭源软件名；协议注释只写客观技术规格（字节偏移、帧结构、脉冲时序），不引用未入库外部/本地目录。
2. **个人设备痕迹与隐私**：严禁写入个人主目录绝对路径、开发者真机品牌/型号、真实或模拟器序列号（ADB serial）、MAC、内网 IP 或真实密钥/口令；夹具与示例用中性占位符，提交前经 `python -B tools/audit_public_files.py` 校验。
3. **开发流水账**：严禁在注释、测试名、资源或文档记录修改轮次、阶段号、日期戳或 AI 调试流水账；注释只写当前“是什么 / 为什么”。
4. **AI 防御性套话**：严禁在代码、脚本、文案或文档写入生硬免责套话；汇报直接陈述实际通过的测试与未运行项。
5. **过程验证与日志归档文档**：**彻底禁止**在仓库内新增或追加过程性验证报告、维护日记、独立设计流水文档、命令日志、证据 JSON 或排查记录；验证结论、耗时与截图验收结果仅在当前对话回复说明。仓库允许保留的截图仅限 `app/src/test/screenshots/*.webp` 与 `docs/images/*.webp`，临时产物结束前清理干净。
6. **规则文件体积预算与静态检查**：根目录 `AGENTS.md` 保持 UTF-8 小于 32,768 字节（建议 24 KiB 内）；修改后核对 `(Get-Item -LiteralPath AGENTS.md).Length`、本地链接有效性及 `python -B tools/audit_public_files.py`，纯规则修改不跑 Gradle 或模拟器。
