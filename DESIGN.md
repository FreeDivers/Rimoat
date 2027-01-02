# Rimoat Material 3 Expressive 设计与交互规范

> 应用页面采用 Material 3 Expressive（MD3E）。界面令牌与动效实现统一对应 `ui/theme/`（`Color.kt`、`Shape.kt`、`Spacing.kt`、`Theme.kt`、`Type.kt`）与 `ui/motion/AppMotion.kt`。

## 1. 视觉主题与氛围

**清晰、可靠、便于连续遥控。** MD3E 通过容器层次、按压形变和弹簧反馈表达操作关系；主读数、当前选项和首要操作应一眼可辨，不添加无意义装饰或遮挡按键的动效。

- **统一主题入口：** `IrRemoteTheme` 使用 `MaterialExpressiveTheme`，注入项目 `colorScheme`、`Typography`、`Shapes` 和 `MotionScheme.expressive()`。页面与公共组件读取 `MaterialTheme` 令牌；需要实验性 API 时在最小适用范围声明 `ExperimentalMaterial3ExpressiveApi`。
- **动态取色：** 保留 Android 12+ 的 Material You 颜色方案与用户偏好；关闭动态取色时使用第 2 节的默认配色。MD3E 组件继承当前主题，不另建固定色板。
- **AMOLED 纯黑：** 仅在深色且 `pureBlackBackground` 开启时，将 `background`、`surface`、`surfaceDim`、`surfaceContainerLowest` 四个基础表面设为 `#000000`。此处理在动态或默认颜色方案选定后执行；其余容器、语义色及前景色保持原方案，确保卡片与操作组仍有层次。
- **声音与触觉：** 应用关闭全部 Compose 系统点击音；保留已有触觉分级与硬件反馈。新窗口的声音设置及验证要求见第 6、7 节。

## 2. 色彩系统

### 浅色方案（`LightColorScheme`）
- **Primary：** `#3e6700`（主操作、激活指示与主按钮的自然绿）
- **On-Primary：** `#ffffff`（绿色主表面上的纯白文字与图标）
- **Primary Container：** `#e1eecf`（选中项与激活状态的柔和浅绿容器填充）
- **On-Primary Container：** `#284508`（主色容器内的深林绿文字与图标）
- **Secondary & Tertiary：** `#555d50`（`secondaryContainer = #e8ebe5`）、`#4d635b`（`tertiaryContainer = #dfebe4`）
- **Background & Surface：** `#ffffff`（基础表面）、`#f6f8f3`（`surfaceContainerLow`）、`#eef2e8`（`surfaceContainer`，全屏浅绿画布底色）、`#e4e9dd`（`surfaceContainerHigh`）、`#dbe1d3`（`surfaceContainerHighest`）；`surfaceContainerLowest`（`#ffffff`）作为浅色画布上的纯净卡片表面
- **Border / Outline：** `#747873`（`outline`）、`#d5dbd0`（`outlineVariant`）
- **Text (Primary)：** `#1f1f1f`（`onBackground` / `onSurface`）
- **Text (Muted)：** `#444746`（`onSurfaceVariant`，用于次级标签与当前设置项取值）

### 深色方案（`DarkColorScheme`）
- **Primary：** `#aed67b`（深色表面上的柔和亮绿）
- **On-Primary：** `#203600`
- **Primary Container：** `#314a1a`（`onPrimaryContainer = #d3edb5`）
- **Secondary & Tertiary：** `#c2c8ba`（`secondaryContainer = #3c4337`）、`#b3cfc0`（`tertiaryContainer = #354c40`）
- **Background & Surface：** `#121412`（深色基础画布，AMOLED 纯黑模式为 `#000000`）、`#0e100d`（`surfaceContainerLowest`）、`#1b1f19`（`surfaceContainerLow`，深色画布卡片表面）、`#21261f`（`surfaceContainer`）、`#2b3128`（`surfaceContainerHigh`）、`#353b31`（`surfaceContainerHighest`）
- **Border / Outline：** `#8d9387`（`outline`）、`#363b33`（`outlineVariant`）
- **Text (Primary)：** `#e4e6e1`（`onBackground` / `onSurface`）
- **Text (Muted)：** `#c0c5bb`（`onSurfaceVariant`）

### 全屏画布与分段容器层次（`ExpressiveSurface`）
- **四级表面阶梯：**
  1. **全屏画布（`ExpressiveSurface.canvas`）：** 由 `ProvideExpressiveCanvas` 与 `Scaffold(containerColor = ExpressiveSurface.canvas)`、`MotionContent` 共同维护——浅色使用鼠尾草绿调 `surfaceContainer`（`#eef2e8`），深色使用 `#121412`（或 AMOLED `#000000`）。
  2. **主卡片（`ExpressiveSurface.card`）：** 浅色使用纯白 `surfaceContainerLowest`（`#ffffff`），深色使用 `surfaceContainerLow`（`#1b1f19`），依靠色调对比区分层级，不在分组外再套硬边 `1dp` 边框。
  3. **模态层：** `ModalBottomSheet` 浅色使用 `surfaceContainer`、深色使用 `surfaceContainerLow`（`ExpressiveSurface.sheetContainer`），内容通过 `ProvideExpressiveSheetSurface`（`LocalExpressiveSheetSurface`）声明 Sheet 表面作用域；`AlertDialog` 统一使用 `surfaceContainerHigh` 并提供 `LocalExpressiveDialogSurface`。禁止在 Sheet 或 Dialog 中直接套用 `ProvideExpressiveCanvas` 或深色 `ExpressiveSurface.canvas`，避免与底层背景同色或产生下凹感。
  4. **弹窗与 BottomSheet 内子卡片和输入框：** BottomSheet 内部卡片统一使用 `ExpressiveSurface.sheetCard`（浅色 `surfaceContainerLowest`，深色 `surfaceContainer`），不可用状态行保持比 `sheetCard` 低一档且仍与 `sheetContainer` 可区分的柔和层次（浅色 `surfaceContainerLow`，深色 `sheetCard.copy(alpha = 0.55f)`，避免深色/AMOLED 出现下凹黑块）；Dialog 内部卡片与输入框使用 `ExpressiveSurface.dialogCard`（浅色 `surfaceContainerLowest`，深色 `surfaceContainerHighest`）。`ExpressiveSingleChoiceRow` 与 `ExpressiveCheckboxRow` 自动识别 Dialog / Sheet / Canvas 三种宿主选取对应的未选中底色，确保深浅色模式下的层次升起方向一致。
- **菜单浮层（`ExpressiveSurface.menu`）：** 全应用下拉与级联菜单（`ExpressiveDropdownMenu` / `ExpressiveAnchoredDropdownMenu` / `ExpressiveDropdownMenuGroup`）统一采用无边框 `6dp` 投影（`ExpressiveMenuShadowElevation`，与底部悬浮工具栏一致）并按深浅色及宿主分层——浅色统一使用纯白 `surfaceContainerLowest`（`#ffffff`），深色/AMOLED 页面及 Sheet 宿主使用 `surfaceContainerHigh`（`#2b3128`），深色 Dialog 宿主（`LocalExpressiveDialogSurface`）自动升一档至 `surfaceContainerHighest`（`#353b31`），级联二级子菜单与主菜单保持同色。可选项（`ExpressiveSelectableMenuItem`）未选底色设为透明以透出菜单容器色阶，选中态统一使用 `primaryContainer` / `onPrimaryContainer`。
- **选中态与内容色联动：** 浅色模式下**禁止使用 `secondaryContainer`** 作为画布上的选中态卡片或筛选按钮激活底色（因 `#e8ebe5` 与画布 `#eef2e8` 近乎同色），激活/选中态统一使用 `primaryContainer` + `onPrimaryContainer`（`ExpressiveSurface.selectedCard` / `onSelectedCard`）；所有自定义容器默认通过 `contentColorFor(containerColor)` 自动联动文字与图标颜色。**功能语义特例：** 遥控面板纯白卡片（`ExpressiveSurface.card`）内部的普通未激活圆形按键继续使用 `FilledTonalButton` 默认 `secondaryContainer`（在 `#ffffff` 白卡上 `#e8ebe5` 具清晰对比），以区分遥控实体键与画布筛选控件。
- **卡片内部徽章与独立宿主回退：** 白色卡片内部的功能图标底徽使用 `surfaceContainer` 保持可见对比；脱离 `ProvideExpressiveCanvas` 的独立组件或测试容器自动回退为 `surfaceContainerLow` 卡片底色，防止白底上出现白卡。

### 功能与语义强调色
- **电源红（`AccentPower`）：** `#d32f2f`（电源按键专用强调色）
- **制冷蓝（`AccentCool`）：** `#1976d2`
- **制热橙（`AccentHeat`）：** `#f57c00`
- **成功绿（`AccentSuccess`）：** `#2e7d32`
- **发射反馈：** 使用当前 `colorScheme.primary`（扩散波纹与高亮图标），不叠加实心底晕，随深浅色与动态取色变化，不单独固定波纹颜色。
- **错误（Error）：** `#ba1a1a`（浅色模式 `errorContainer = #ffdad6`）/ `#ffb4ab`（深色模式 `errorContainer = #761b1b`）

## 3. 字体与排版

- **字体族：** 系统无衬线字体（Android `Roboto`），搭配中日韩系统原生字体回退（`Typography()` 默认角色）。
- **角色映射与层级：**
  - `displayLarge`：空调目标温度主读数
  - `headlineSmall`（或 `titleLarge`）：红外学习工作区卡片内的当前按键标题（避免在普通内容卡片内使用 `headlineLarge` 导致字号过大失衡）
  - `titleLarge` / `titleMedium`：页面顶栏与遥控器卡片标题
  - `labelLarge` + `primary`（统一通过 `SectionHeader` 渲染）：全应用分组标题（设置页、品牌页、对码页、发射源弹窗、遥控分组、房间选择、小组件配置页等）统一采用同一角色并固定左侧对齐基准，避免同一应用内出现多套分组标题样式
  - `bodyLarge` / `bodyMedium`：主界面标签与设置行；表单错误提示与辅助说明统一使用 `bodySmall` / `bodyMedium` + 对应语义色（`error`、`onSurfaceVariant`）；字号、字重与行高沿用 `Typography()` 对应角色
  - `labelLarge` / `labelMedium`：按钮、分类与选项组标签；弹窗按钮明确主次（普通主确认用 `Button`，危险/不可逆操作用 `Button(colors = expressiveDestructiveButtonColors())` 即 `error` / `onError`，取消/关闭用 `TextButton`，均保持 `shapes = ButtonDefaults.shapes()` 与 `heightIn(min = 48.dp)`，不在 `dismissButton` 槽位嵌套 `FlowRow`）
- **字号缩放与单位：** 布局尺寸使用 `dp`，字号使用 `sp`。所有页面必须通过文本自然换行或滚动适配最高 `200%` 系统字体缩放与 `320dp` 窄屏视口，严禁缩小触控热区或截断核心数值与单位。

## 4. MD3E 组件与形状规范

- **官方组件优先：** 使用当前工程 Material 3 版本的 Expressive API，不手绘标准按钮、单选控件或进度条。`Card`、`ListItem`、`SearchBar`、`Slider`、`Switch`、`Checkbox`、`DropdownMenu`、`ModalBottomSheet` 和页签等继续按其任务语义使用，不为统一外形改变交互含义。
- **无边框色调分层原则：** 全应用在分段卡片、表单选择、搜索筛选芯片、弹窗操作区和底部操作栏中，避免混用带 `1dp`/`2dp` 硬边 `BorderStroke` 的 `OutlinedButton` 或选中描边，统一用无边框 `FilledTonalButton` 与容器色阶表达状态与层级。**功能语义特例：** 遥控面板单键学习态（`isLearningMode` 下 `OutlinedButton` / `OutlinedIconButton` 与电视双联摇杆 `1dp` 描边）及面板布局编辑器隐藏态磁贴（`1dp` 描边）保留描边视觉，用于明确区分待录码与已隐藏键位。
- **形状令牌：** 保留 `Shapes()` 的组件默认角色：`extraSmall`（4dp）、`small`（8dp）、`medium`（12dp）、`large`（16dp）、`extraLarge`（28dp）。这些是静止状态的通用令牌，不能据此覆盖所有官方组件为同一圆角。按钮组、切换按钮和浮动工具栏使用各自的官方形状与按压行为。
- **标准按钮形变：** `Button`、`FilledTonalButton`、`TextButton` 等使用 `ButtonDefaults.shapes()`；图标按钮使用 `IconButtonDefaults.shapes()`，图标切换按钮使用 `toggleableShapes()`。新增代码优先选择 `shapes` 重载，并用命名参数传入 `modifier`，避免仍落入静态 `shape` 重载。
- **官方分段列表与复合容器（`ExpressiveSegmented`）：** 标准分段列表行统一使用基于官方 Material 3 `SegmentedListItem` 封装的 `ExpressiveSegmentedListItem`（单选行 `ExpressiveSingleChoiceRow` 在无 `footer` 时亦直接使用 `SegmentedListItem(selected = ...)`），通过 `expressiveSegmentedListItemShapes` 将官方 `ListItemDefaults.segmentedShapes` 对齐为组首尾外侧 `20dp`、相邻内侧 `4dp`、按压 `14dp`，条目间距直接引用 `ListItemDefaults.SegmentedGap`（`2dp`）；标准带图标/副标题行 `heightIn(min = 64.dp)`，单行无副标题紧凑编辑行 `56dp`，常规与单选行左侧图标底徽统一 `40dp`（遥控主卡保留 `44dp`）。复合布局容器（如遥控器卡片、品牌行、内嵌展开子项的设置卡、带 `footer` 的单选行）保留 `ExpressiveSegmentedSurface` 与 `rememberSegmentedExpressiveShape`。形变只改变轮廓和视觉反馈，不改变布局占位、焦点顺序或点击区域；不可点击容器保持静态。
- **顶栏与双页切换角色：** 首页与其余浏览管理类页面（分类、设置、房间管理、回收站、关于、开源许可列表）统一在竖屏使用可折叠 `MediumFlexibleTopAppBar`（`ExpressivePageTopBar`），横屏宽窗口自动切换为紧凑 `TopAppBar` 以节省纵向空间（不设置底部 Navigation Bar）；首页顶栏显示应用名主标题与联动筛选状态的动态副标题（空库时隐藏副标题），右侧保留发射源状态按钮与设置入口；遥控面板、布局编辑、品牌筛选、对码与学习工作区使用单行紧凑 `ExpressiveCompactTopBar`。双页内容切换采用居中次级轻量切换器 `ExpressivePageSwitcher`（高度 `>= 48dp`，轨道 `surfaceContainerHigh`，滑块 `primaryContainer` / `onPrimaryContainer`，单行省略），不以满饱和 `primary` 抢夺主内容焦点。

| 场景 | 首选组件与使用规则 |
|---|---|
| 短筛选、定时预设、开关切换 | `ToggleButton`（统一使用 `expressiveToggleButtonColors()`：未选底色按 Canvas / Sheet / Dialog 宿主自适应，选中统一 `primary` / `onPrimary`；形状统一使用官方默认 `ToggleButtonDefaults.shapes()`，即未选胶囊、选中翻圆角方，增强无色觉依赖辨识）；首页全屏搜索多选筛选芯片使用无边框 `CircleShape` `FilterChip`（未选 `ExpressiveSurface.card` + `onSurface`，激活 `primaryContainer` + `onPrimaryContainer` 配勾选图标）；选中状态由页面状态驱动，重复点选不产生第二份状态。 |
| 搜索框、表单与弹窗输入框 | 首页有数据时在底部标准表面 `HorizontalFloatingToolbar` 内嵌同心圆角悬浮 `SearchBar` 胶囊（浅色 `surfaceContainer`、深色 `surfaceContainerHighest`，极窄屏配大字号自动收敛为搜索图标），点击后在底部原位展开全屏底部单手搜索层（`BottomExpandedFullScreenSearchBar`）：结果列表位于上方并带底部柔和渐隐，多选筛选芯片停靠在输入栏正上方，全宽胶囊搜索栏（`SearchBarDefaults.InputField`，色阶平滑插值至浅色 `ExpressiveSurface.card` / 深色 `surfaceContainerHigh`，配 `2dp` 轻投影）紧贴软键盘（IME）或系统导航栏上方；品牌页与开源许可列表的原地过滤使用 `RemoteSearchBar`（基于非废弃 `SearchBarDefaults.InputField(textFieldState, searchBarState)`，避免 `SearchBar(state)` 内置 `DisableSoftKeyboard` 拦截原地输入）；表单与弹窗输入统一使用 `ExpressiveTextField`（`TextFieldDefaults.roundedShape` 与 `tonalColors()`，无底边线并按卡片/弹窗层级自适应填充色）。 |
| 全宽单选列表（通道、串口模块等） | `ExpressiveSingleChoiceRow`（无 `footer` 时直用官方 `SegmentedListItem(selected = ...)`，含 `40dp` 圆形图标底徽与右侧选中标志；已移除旧别名 `SingleChoiceListItem`）；保留 `Role.RadioButton` 与 `selected` 合并语义，避免全宽条目按胶囊翻方导致比例失调。 |
| 全宽多选列表与弹窗单行复选（快捷方式、房间分配、小组件按键、备份导入、弹窗“记住选择”） | `ExpressiveCheckboxRow` + `ExpressiveCheckbox`（`22dp`、`6dp` 圆润圆角方形复选框，未选为透明底 `2dp` `onSurfaceVariant` 描边，选中为 `primary` 实底与 `onPrimary` 圆润对勾并带 `fastSpatialSpec` 微弹、退场零回弹）。复选框统一居右；整行选中平滑过渡至 `primaryContainer` / `onPrimaryContainer` 且左侧图标徽章同步切换 `primary` / `onPrimary`，与 `ExpressiveSingleChoiceRow` 视觉同源；带图标或副标题的列表行最小 `64dp`，弹窗内纯单行紧凑为 `52–56dp`（保证 `>= 48dp` 热区），保留 `Role.Checkbox` 语义与无声点击。 |
| 同一任务的并列确认动作 | 在容器内依据实测译文宽度切换横向并排 `Row` 或纵向堆叠 `Column`（如对码确认“无响应 / 有响应”通过 `BoxWithConstraints` 自适应），不使用溢出菜单折叠隐藏。 |
| 页面底部单一或简单动作栏 | 竖屏锚定底栏统一使用 `ExpressiveDockedActionBar`（顶部 `28dp` 圆角 `ExpressiveSurface.card` + `navigationBarsPadding()` + `52dp` 主按钮），内部直接放置无边框 `Button`、`FilledTonalButton` 或 `TextButton`，不为单个主按钮或窄屏操作额外嵌套外层 `HorizontalFloatingToolbar`；`ModalBottomSheet` 标题栏统一使用 `ExpressiveSheetHeader`。 |
| 多个相关悬浮快捷操作 | 首页有数据时，竖屏与横屏统一在右下角使用 `FloatingActionButtonMenu`（标准 `ToggleFloatingActionButton`，不搭配 `ExtendedFloatingActionButton`），展开“匹配遥控器”与“学习遥控器”两项平级入口，配半透明点击遮罩与返回键收起；空库时隐藏 FAB Menu，改在中央空状态提供双按钮。 |
| 一个主动作及其同一任务的替代操作 | 评估 `SplitButtonLayout`；前提是主次关系明确。测试发射与保存、恢复与永久删除等含义不同的操作继续独立呈现。 |
| 不确定耗时的加载、恢复或发送等待 | 整页/区域居中加载统一使用 `ContainedLoadingIndicator`；按钮内嵌忙碌态统一使用 `ExpressiveButtonLoadingIndicator`（`18dp` + 继承 `LocalContentColor.current`）。仅在真实忙碌状态显示，结束即移除。 |
| 空状态与错误状态页 | 全应用统一收口到公共 `ExpressiveEmptyState`（常规整页 `88dp` 徽章，房间/搜索/列表内局部空态 `72dp` 徽章，错误态支持 `errorContainer` / `onErrorContainer`），不使用纯文字或无底徽裸图标空态。 |
| 下载进度、已学习数量或外设配置加载 | `LinearWavyProgressIndicator`；已知进度绑定真实数值，未知进度使用不确定模式。静态完成比例关闭波浪平移，不模拟任务前进。 |
| 红外接收等待 | `ContainedLoadingIndicator` 配合真实剩余秒数；可以使用确定进度形变表示剩余比例，不能把它描述为电器自身倒计时。 |

引入或修改组件前，查阅 [Material 3 Components](https://m3.material.io/components) 与 [Android Material 3 in Compose](https://developer.android.com/develop/ui/compose/designsystems/material3)，对照工程实际依赖核实 API、默认形状和无障碍行为。Glance 小组件使用第 9 节的独立组件规则。

## 5. 间距与布局

- **基准单位与分段间距：** 以 `4dp` 为基准单位；分段列表项之间统一使用 `2dp`（`ExpressiveShapeTokens.SegmentedGap`）制造清晰的组内微切分感。
- **间距阶梯：** `[2, 4, 8, 12, 16, 20, 24dp]`
  - `2dp`：分段容器组内相邻卡片间隔（`SegmentedGap`）
  - `4–8dp`：图标与文字间距、相邻可交互圆键的最小间距（`>= 8dp`）
  - `12–16dp`：卡片内容内边距、表单参数间距（`12dp`）、数字键盘横向间距（`16dp`）
  - `20–24dp`：分组段落间距、卡片外圆角令牌与弹窗内边距
- **响应式适配（视口断点 `320dp`、`480dp`、`569dp`）：** 网格与操作行通过测量实际本地化文本宽度（`TextMeasurer` + `BoxWithConstraints`），在窄屏或 `200%` 大字号下自动在 `1`、`2`、`3` 列之间切换，避免短标签逐字折行。
- **横屏与宽窗口布局（`width >= 480dp && width > height * 1.2`）：** 使用扣除系统安全区域、不受输入法遮挡影响的窗口尺寸判断。按任务组织双栏：主控与扩展、筛选与结果、列表与详情、预览与编辑分别并排，两栏独立滚动。`480–599dp` 外边距与栏间距使用 `8dp`，更宽窗口使用 `16dp`，列表侧栏按内容分配并限制可读宽度。保持既有遥控按键尺寸与 `48dp` 触控区域，窄栏和大字号通过减少列数、换行与局部滚动适配。搜索、选择、编辑草稿、页签及数字键展开状态由横竖布局共用。

## 6. 弹簧动效与交互（`AppMotion`）

### 6.1 核心设计原则

- **舒适顺滑、不喧宾夺主：** 以物理连续性和自然减速为核心，严格按元素的**属性类型（Spatial vs Effects）**、**视觉尺寸（小 / 中 / 大与全屏）**及**操作语义（进场 / 交互 / 退场）**分配速度档位与阻尼刚度。
- **严禁类型混用：** 位移、尺寸、缩放、旋转、圆角形变使用 **Spatial**；颜色、透明度、阴影抬升（`elevation`）、确定进度值使用 **Effects**（`dampingRatio = 1.0f`，绝不过冲）。
- **退场零回弹：** 所有消失、收起、移出类空间动效统一采用临界阻尼（`dampingRatio = 1.0f`），避免收缩归零后反弹露头或干扰注意力。
- **严禁截断欠阻尼弹簧：** 不得对欠阻尼 Spatial 弹簧进度直接做 `coerceIn(0f, 1f)` 硬截断，避免画面撞墙停死或尾段空转锁死点击；仅允许在渲染安全边界做必要保护（如圆角 `coerceAtLeast(0f)`、透明度 `0f..1f`）。
- **禁止业务层私改物理参数：** 所有自定义弹簧集中收口在 `AppMotion`，禁止在业务组件中强转 `SpringSpec` 乘系数或另建固定时长补间表。
- **统一来源与连续性：** `AppMotion.current` 读取 `MaterialTheme.motionScheme`。在组合中读取方案后供手势或协程回调使用，不在回调内调用 Composable。按下、释放、取消和反向切换从当前视觉状态衔接；退出期间保留必要的显示内容，并立即禁用已关闭页面或弹层的交互。

### 6.2 官方 MD3E 六槽位物理基线（`MaterialTheme.motionScheme`）

全局使用 `MotionScheme.expressive()`，高频密集遥控区局部使用 `MotionScheme.standard()`（`ζ` = `dampingRatio`，`k` = `stiffness`，质量为 `1`）：

| 令牌 | Expressive (`ζ` / `k`) | Standard (`ζ` / `k`) | 适用属性与元素尺寸 |
|---|---|---|---|
| `fastSpatial` | `0.6f` / `800f` (~420ms) | `0.9f` / `1400f` (~229ms) | 小尺寸元素的位移、缩放、旋转、形变（开关、小图标、按键） |
| `defaultSpatial` | `0.8f` / `380f` (~475ms) | `0.9f` / `700f` (~324ms) | 中等尺寸元素的位移、尺寸、形变（卡片、对话框、局部展开、滑块） |
| `slowSpatial` | `0.8f` / `200f` (~655ms) | `0.9f` / `300f` (~496ms) | 大尺寸 / 全屏元素的位移与容器变换（整页切换、大面板） |
| `fastEffects` | `1.0f` / `3800f` (~149ms) | `1.0f` / `3800f` (~149ms) | 小尺寸元素或快速退场的颜色、透明度、阴影变化 |
| `defaultEffects` | `1.0f` / `1600f` (~230ms) | `1.0f` / `1600f` (~230ms) | 中等尺寸元素的颜色、透明度、阴影、确定进度值变化 |
| `slowEffects` | `1.0f` / `800f` (~326ms) | `1.0f` / `800f` (~326ms) | 大尺寸 / 全屏透明度过渡、水波纹渐隐或强调色回归 |

### 6.3 `AppMotion` 语义化扩展弹簧令牌

`AppMotion` 在官方令牌之外集中定义导航、布局、浮层和卡片反馈使用的弹簧。

| 语义令牌 | `dampingRatio` (`ζ`) | `stiffness` (`k`) | 适用职责 |
|---|---|---|---|
| `pageSpatialSpec` | `1.0f` | `1000f` | 整页侧滑、双页吸附 |
| `pageRevertSpatialSpec` | `1.0f` | `1400f` | 预测性返回取消回正 |
| `layoutSpatialSpec` | `1.0f` | `700f` | 普通区域展开、折叠、尺寸变化与卡片移出 |
| `compactLayoutSpatialSpec` | `1.0f` | `1400f` | 单行提示、短距离浮层和展开箭头 |
| `dialogEnterSpatialSpec` / `menuEnterSpatialSpec` | `1.0f` | `1000f` | 对话框和锚定菜单入场 |
| `highlightEffectsSpec` | `1.0f` | `350f` | 列表卡片高亮底色柔和消散 |
| `textFieldMotionScheme` | `1.0f`（Spatial） | `1400f` / `700f` / `1000f` | `ExpressiveTextField` 局部动效方案，使 Material 3 内部浮动标签零过冲、不引发布局高度弹跳 |

### 6.4 全应用元素级动效选型与参数规范

**A. 全屏导航与大尺寸容器变换**
- **整页侧滑（`MotionContent` `SLIDE` 与 `AppNavHost` `NavDisplay`）**使用 `pageSpatialSpec`。中断时从当前图层位置接续，预测性返回取消使用 `pageRevertSpatialSpec`；新建遥控器保存后直接进入对应的 `RemoteControl` 面板（`AppNavigator.completeRemoteCreation`），确保立即试按使用。
- **整页交叉淡化（`MotionContent` `CROSSFADE`）**使用 `defaultEffectsSpec`。
- **遥控双页水平滑动（`RemoteControlPages` `HorizontalPager`）**的点击翻页和手势吸附均使用 `pageSpatialSpec`。胶囊指示器读取 Pager 的连续位置，选页回调在页面收稳时触发。

**B. 弹窗、浮层与条件显隐**
- **对话框（`MotionAlertDialog` / `MotionBasicAlertDialog`）**默认固定系统窗口布局高度并让弹窗表面在窗口内垂直居中包裹内容，避免内部向下展开或折叠时逐帧触发 `WindowManager` 重排与缓冲区重建；由 Compose 入场，使用 `dialogEnterSpatialSpec` 缩放（`0.94 → 1.0`）与 `defaultEffectsSpec` 淡入，使用 `RimoatDialogAnimation` 的 `150ms` 系统窗口动画退场。`animateSize` 默认关闭（`false`），内部变高统一由 `ExpandSection`、`InlineNotice` 或 `StateSwap` 驱动，禁止在外层圆角 `Surface` 之外叠加 `animateContentSize` 裁切底部圆角与操作按钮。
- **串口模块配置**固定窗口的布局范围，弹窗表面居中并按内容包裹。选择模块时，参数区用 `ExpandSection` 在单列布局的模块列表下方展开。横屏宽窗口保留双栏，参数区在右栏展开，两栏独立滚动。取消和保存留在弹窗底部。
- **页内锚定菜单（`ExpressiveAnchoredDropdownMenu`）**使用 `menuEnterSpatialSpec` 展开，使用 `compactLayoutSpatialSpec` 收起，透明度使用 `fastEffectsSpec`。
- **悬浮气泡（`MotionPopup`）**显隐均使用 `compactLayoutSpatialSpec` 与 `fastEffectsSpec`。
- **条件显隐块（`ExpandSection` / `InlineNotice` / 对码确认区）**按尺寸使用弹簧。单行提示用 `compactLayoutSpatialSpec`，数字键盘、折叠列表和对码操作区用 `layoutSpatialSpec`。透明度统一使用 `fastEffectsSpec`。
- **同屏内容切换（`StateFade` / `StateSwap`）**按尺寸选用 Effects。小元素用 `fastEffectsSpec`，中大局部区域用 `defaultEffectsSpec`，整页空态与列表切换用 `slowEffectsSpec`。`StateSwap` 的尺寸变化默认使用 `layoutSpatialSpec`，紧凑区域使用 `compactLayoutSpatialSpec`。学习工作区直接交接状态，由外层统一动画高度，旧控件立即退出布局和无障碍树。
- **底部提示条（`AppSnackbarHost`）：** 使用 `defaultEffectsSpec` 淡入 + `fastEffectsSpec` 淡出（如叠加位移，进场用 `0.85f / 800f`，退场用 `compactLayoutSpatialSpec`）。

**C. 列表、卡片、切换器与编辑器**
- **全宽分段卡片按压形变（`ExpressiveSegmentedSurface` / `RemoteCard` / `ExpressiveSingleChoiceRow` / `ExpressiveCheckboxRow`）：** 使用 Standard `defaultSpatialSpec`（`0.9f / 700f`），圆角插值仅做 `coerceAtLeast(0f)` 防负值，不截断上限，保持温润稳重；形变只改变轮廓和视觉反馈，不改变布局占位、焦点顺序或点击区域。
- **卡片高亮渐隐（`RemoteCard`）：** 使用 `highlightEffectsSpec`（`1.0f / 350f`）。
- **双页切换器（`ExpressivePageSwitcher`）**在图层更新胶囊位置。独立切换时使用 `pageSpatialSpec`，连接 Pager 时跟随页位置。文字颜色使用 `defaultEffectsSpec`。
- **面板编辑器磁贴（`RemotePanelEditor`）：** 拖拽缩放使用 Spatial `0.8f / 800f`；拖拽阴影抬升（`shadowElevation`）严格归属 Effects，使用 `fastEffectsSpec`（`1.0f / 3800f`）或 `defaultEffectsSpec`（`1.0f / 1600f`）；显隐底色使用 `defaultEffectsSpec`；列表项重排使用 `defaultSpatialSpec`。

**D. 高频遥控按键与状态微动效**
- **高频遥控区（`RemoteButtonView`、`RemoteIconButton`、`DpadKey`、`TvRockerHalf`）：** 局部使用 `MaterialTheme(motionScheme = MotionScheme.standard())` 的 `fastSpatialSpec`（`0.9f / 1400f`），全系统一按压缩放为 `0.96f` + 圆角形变（含空调温度加减 `RemoteIconButton`）。正圆按键保持既定静止尺寸，形变不能推动邻键、缩小热区或产生大幅回弹；方向键的物理方位及中心确认区域始终稳定。
- **发射天线水波纹（`StatusIndicator`）：** 采用混合节拍且聚焦波纹本身（不铺实心底晕）：单次发射触发向外减速扩散的高对比双圈脉冲波纹（`560ms` `LinearOutSlowInEasing`，`9dp → 30dp`）并同步点亮 `primary` 天线图标与 `fastSpatialSpec` 初速度弹跳；连续发射时延长活跃窗口并以稳定节拍（前一波纹行进至 `45%` 后）衔接单圈雷达波，旧波纹自然走完不被打断，避免高速连发叠成杂乱重影。
- **旋转展开箭头（`NumpadToggle`、`TransmitterSelectionBottomSheet`）**使用 `compactLayoutSpatialSpec` 更新图层旋转。
- **确定进度与倒计时（`IrListeningRipple`、`LearningKeyWorkspace`、`AppUpdateDialog`）：** 使用 `defaultEffectsSpec`（`1.0f / 1600f`）。

### 6.5 原语禁令与全局行为边界

`ui/motion/` 是应用内浮层与同界面内容切换动效的唯一入口，所有新增及重构界面均按以下选型表选用对应原语：

| 场景 | 必须使用 | 禁止写法 / 说明 |
|---|---|---|
| 整页 / 多步骤跳转 | `MotionContent` | 禁止裸 `when (step)` 硬切 |
| 对话框 | `MotionAlertDialog` / `MotionBasicAlertDialog` | 禁止直接调用原生 `AlertDialog` / `BasicAlertDialog` |
| 悬浮气泡 / 页内锚定菜单 | `MotionPopup` / `ExpressiveAnchoredDropdownMenu`（或 `ExpressiveDropdownMenu`） | 禁止裸 `if (...) Popup(...)` |
| 同屏条件显隐块（进度条、横幅、折叠区、数字键盘、状态标签区） | `ExpandSection` | 禁止裸 `if (show) ...` |
| 表单错误与行内状态提示 | `InlineNotice` | 基于 `ExpandSection` 且退场期间保留旧文案，禁止裸 `error?.let { Text(...) }` |
| 同屏变高多状态切换（加载态→内容、弹窗多阶段、横屏切页） | `StateSwap` | 淡入淡出由原语处理。交叉淡化用 `SizeTransform`，直接交接在外层插值尺寸。禁止使用关闭尺寸动画的 `StateFade` 或裸 `if/else` |
| 同屏等高切换（按钮文案、图标、宽屏双栏固定右侧详情） | `StateFade` | 显式仅用于等高场景 |
| 列表筛选 / 增删 / 重排与动态容器 | `Modifier.animateItem(...)` / `Modifier.animateLayoutChange()` | 列表项必用 `Modifier.animateItem(...)`；BottomSheet、卡片、底部操作栏内部有动态子项时配合 `Modifier.animateLayoutChange()` |
| 旋转类展开箭头 | 单图标 `animateFloatAsState` 旋转 | 不硬切不同方向图标 |

- **状态反馈真实性：** 发射波纹只由实际发送结果事件触发，演示通道明确标为模拟发送；学习、加载等连续动画必须对应实际进行中的任务，不能常驻作装饰。
- **系统动效设置：** Compose 动画响应系统动画时长缩放，`animator duration scale 0x` 时直接到达目标视觉状态；上述 Android 窗口动画遵循系统窗口动画缩放设置。不能通过自建计时循环绕过缩放设置；关闭动画也不能阻止按钮操作、菜单关闭或状态更新。
- **硬件时序独立：** 长按识别、连发间隔、接收超时、反馈保持窗口和触觉限频继续由现有逻辑控制，不能换成弹簧结束回调或随系统动效缩放改变。末次发送后的 `600ms` 反馈保持窗口与其后的弹簧淡出属于不同职责。
- **关闭点击音：** 主题内容统一使用 `SoundEffectOnInteraction(enabled = false)`。`Dialog`、`Popup`、`DropdownMenu`、`ModalBottomSheet` 等新宿主必须在其内容内部再次关闭；只包在调用外部不能保证新窗口继承。`ButtonGroup` 的溢出项使用可控制内容的 `customItem`，在 `menuContent` 内关闭点击音并保留选项启用状态及提交后关闭。关闭系统点击音不移除 `HapticHelper` 或其他现有触觉，不新增应用自定义点击音。

## 7. 无障碍设计（Accessibility）

### 对比度标准
- **白底（`#ffffff`）配主文字（`#1f1f1f`）：** 对比度 ≈ **16.5:1**（超过 WCAG AAA `7:1`）
- **主色绿（`#3e6700`）配纯白文字（`#ffffff`）：** 对比度 ≈ **6.7:1**（超过交互控件 WCAG AA `4.5:1`）
- **白底（`#ffffff`）配次级文字（`#444746`）：** 对比度 ≈ **9.3:1**（超过 WCAG AAA `7:1`）
- **浅色画布（`#eef2e8`）配主文字（`#1f1f1f`）：** 对比度 ≈ **14.5:1**（超过 WCAG AAA `7:1`）
- **深色画布（`#121412`）配深色主绿（`#aed67b`）：** 对比度 ≈ **11.2:1**（超过 WCAG AAA `7:1`）

### 基础无障碍要求
- **最小触控热区：** 应用页面与桌面小组件的所有可点击目标不小于 `48dp × 48dp`，相邻可点击目标间距不少于 `8dp`。
- **语义播报：** 分组标题声明 `heading()`；动态状态更新（空调温度/模式摘要、对码反馈、学习倒计时、搜索无结果）声明 `liveRegion = Polite`。
- **触觉反馈分级：** 遥控按键按下（`ACTION_DOWN`）保留清脆的 `EFFECT_CLICK`；滑块步进与长按连发保留 `EFFECT_TICK`（限频 `60ms`）；物理红外发送完成保留轻柔完成反馈。每次反馈由单一振动后端触发，模拟模式不伪造物理完成振动；MD3E 控件形变与系统点击音设置不得改变这些规则。
- **选择与忙碌语义：** 单选按钮组提供分组与选中语义，切换开关保留开关语义，多选复选框保持多选含义。进度与倒计时播报来自实际状态，装饰图形不重复播报；忙碌时按钮应真实禁用，不能仅变灰。

---

## 8. 应用页面与交互细则

### 8.1 文案与状态真实性

- **任务导向与零废话原则：** 页面、面板、表单与弹窗只呈现能帮助用户完成当前任务、理解当前数据或决定下一步操作的信息；严禁在界面上堆砌业务规则约束、上限条文、重复标题、重复相邻或下方按钮含义、底层编码/存储实现细节、固件与接口协议约束以及对当前操作无帮助的解释；全应用与小组件禁止使用 `U+00B7`（`·`）分隔符。中文语调、句法气口、原因裁剪与负面禁区词表统一遵循 [AGENTS.md](AGENTS.md) 第 5.2 节。
- **业务规则承载方式：** 字数/数量/体积上限、格式与索引范围、硬件/状态前置条件等业务规则，一律通过**控件前置限制**（禁用、输入截断、键盘类型、过滤不可选项）、**字段级按需校验**、**不可逆操作提交前确认**（仅陈述真实影响后果）与**操作失败后反馈**（瞬态 `Snackbar` 或行内 `InlineNotice`）体现，不得写成常驻说明文字堆在界面中。
- **状态反馈真实性：** 严格区分真实红外发射、演示/模拟模式（“演示模式 / 模拟发送 / 模拟设定”）与未连接/未授权。单向红外发射不伪装成电器实时开机、室温或真实硬件倒计时；所有 MD3E 进度组件遵守同一规则。

### 8.2 首页、筛选与遥控器卡片（`RemoteListScreen`）

- **顶栏与动态副标题：** 首页采用 `ExpressivePageTopBar`（竖屏可折叠 `MediumFlexibleTopAppBar`，横屏紧凑 `TopAppBar`），主标题为应用名，副标题在空库时隐藏、默认无筛选时显示遥控器数量（`screen_remote_count`）、启用房间/电器类型/最近使用筛选后经 `StateFade` 联动显示当前条件与命中数量（使用 `home_subtitle_filtered`，禁用 `U+00B7`）；右侧保留发射源状态按钮（`HardwareStatusButton`）与设置入口，不设底部 Navigation Bar，空库时顶栏保持显示确保发射源与设置随时可达。
- **底部单手悬浮工具栏、全屏搜索与级联菜单：** 有数据时（含筛选无结果态），竖屏在底部左侧放置标准表面底部悬浮工具栏（高 `64dp`、`6dp` 投影，浅色 `ExpressiveSurface.card` / 深色 `surfaceContainerHigh`），与右下角 `FloatingActionButtonMenu`（`56dp`）保持 `12dp` 间距并垂直居中对齐；横屏取消旧左侧筛选边栏，将限定最大宽度的底部悬浮工具栏与 `FloatingActionButtonMenu` 一并聚拢在**右下角**。列表通过 `FloatingToolbarDefaults.floatingToolbarVerticalNestedScroll` 联动显隐：下滑或点击右下角添加按钮展开 FAB Menu 时，浮栏沿水平方向向右平滑收缩并收进右侧添加按钮内（退场采用临界阻尼 `layoutSpatialSpec` 零回弹、高度随收敛微缩至 `44dp` 以完全藏入按钮背后，内容与投影同步渐隐），上滑、回到顶部或收起 FAB Menu 且此前处于展开态时以 `defaultSpatialSpec` 从添加按钮左侧平滑展开；右下角 `FloatingActionButtonMenu` 始终保持标准 `56dp` 紧凑尺寸常驻，不随收起过度放大；列表不可滚、无障碍触控浏览开启或筛选菜单/搜索展开时浮栏保持展开（展开 FAB Menu 时仍优先收起）。浮栏内依次放置：
  1. **同心悬浮搜索胶囊（`SearchBar`）与底部单手全屏搜索：** 高 `48dp`（与 `64dp` 外胶囊及 `8dp` 内边距严格同心），极窄屏配 `200%` 大字号自动收敛为纯搜索图标；点击后在底部原位展开全屏单手搜索层（`BottomExpandedFullScreenSearchBar`，左侧 `Search` ↔ `ArrowBack` 旋转交叉淡化，全宽 `56dp` 胶囊搜索栏随 `WindowInsets.ime` 紧贴软键盘或系统导航栏上方并随大字号自动增高、配 `2dp` 轻投影，严格避让状态栏与水平 IME 安全区，并在浮动键盘可见态下正确延迟释放窗口；横屏/宽屏弹出键盘导致纵向空间紧促时自动切换为搜索栏与筛选芯片同排紧凑布局，上下滑动结果列表自动收起软键盘），筛选行默认停靠于搜索栏正上方并采用无边框 `CircleShape` `FilterChip`（仅保留「遥控器」「房间」「品牌」三项筛选，不附加具体电器类型芯片；未选 `ExpressiveSurface.card` + `onSurface`，选中 `primaryContainer` + `onPrimaryContainer` 与勾选图标），上方结果列表支持底部柔和边缘渐隐并针对全量遥控器、房间与离线品牌库实时检索（不受主页当前分类或房间筛选限制），点击遥控器卡片直接进入遥控面板，结果项不挂左右滑动手势；品牌结果行点击整行直接走匹配流程（单品类品牌自动跳过类型页），行尾 `end = 8.dp` 溢出菜单（`MoreVert`、`>= 48dp` 热区）展开 `ExpressiveDropdownMenu`，提供「匹配遥控器」与「学习遥控器」两项入口。
  2. **排序与筛选级联菜单图标按钮：** `48dp` `FilledIconToggleButton`（`toggleableShapes(shape = CircleShape, checkedShape = CircleShape)`，未选与激活态均保持与外层 `64dp` 工具栏胶囊同心的正圆），非默认排序、选中特定房间或选中特定电器类型时亮 `primaryContainer` / `onPrimaryContainer` 圆形底色；点击向上弹出基于 `DropdownMenuPopup` + `DropdownMenuGroup` 的 MD3E 级联菜单（`MenuWithCascadingMenus`）：一级分段 1 仅显示入口标题（不附带当前筛选项副文案），包含「排序方式」（向内侧展开二级单选：名称 / 最近使用）、「房间」（仅存在房间时显示，无房间时自动隐藏；向内侧展开二级单选：全部房间及各房间名）与「电器类型」（向内侧展开二级单选：全部及当前已添加的电器类型，纯文本无前置品类图标），点选二级项后立即收起整套菜单；非默认筛选或排序时一级菜单底部追加独立分段「重置筛选」一键还原房间、分类与排序（退场期间锁定分组数防高度跳变）。所有主/子菜单弹窗内部均关闭系统点击音。
- **双栏大卡片网格、空状态与 FAB Menu：** 空库时彻底隐藏底部 `HorizontalFloatingToolbar` 与 `FloatingActionButtonMenu`，居中展示带 `88dp` 主色容器图标的空状态卡片，下方提供自适应并排或纵向堆叠的双按钮——主按钮「匹配遥控器」（`Button`）与次按钮「学习遥控器」（`FilledTonalButton`）。有数据时，竖屏使用 `2` 列大卡片 `LazyVerticalGrid`（`320dp` 窄屏且 `fontScale >= 1.75` 自动降为 `1` 列），横屏统一全宽自适应多列网格（`GridCells.Adaptive(172.dp)`，约 `3–4` 列），行列间距 `12dp` 且底部预留浮栏、FAB 与系统导航栏避让内边距（网格边到边滚过浮栏下方）；仅在实际读取期间展示波浪进度。首页大卡片使用 `RemoteGridCard`（独立 `20dp` 圆角、按压形变 `28dp` 配 `0.98f` 微缩放，最小高 `152dp`），上半区为左侧 `44dp` 分类图标底徽（`animateColorAsState` 收藏高亮）与右上收藏星标（弹簧缩放显隐）及 `MoreVert` 菜单按钮（`>= 48dp` 热区），下半区展示名称（最多 2 行）与房间/品牌副信息（禁用 `U+00B7`）；取消双栏窄卡的左右滑手势与全屏左右滑切分类以防误触，改为点击进入遥控面板、点击 `MoreVert` 或**长按卡片**（带触觉反馈）呼出同一分段管理菜单。右下角 `FloatingActionButtonMenu`（标准 `ToggleFloatingActionButton`）展开「匹配遥控器」与「学习遥控器」两项平级入口，配半透明遮罩与返回键收起。仅首次使用的空库页在缺少发射器或 USB 未获授权时显示一句简短说明，通道恢复后立即移除。保留顶栏、匹配、学习和恢复备份入口，不额外请求授权。首页空状态、FAB Menu 与搜索品牌溢出菜单中的学习入口共用独立的接收硬件判断（`HomeHardwareCapability`）。受限时保留禁用外观，首次点击或使用 TalkBack 自定义操作即通过 `Snackbar` 说明原因，连续点击不堆叠提示。

### 8.3 遥控面板、定时与布局编辑

- **基础按键与方向盘：** 顶栏使用 `ExpressiveCompactTopBar` 提供学习开关与发射源入口，编辑面板与屏幕旋转位于溢出菜单；学习模式下顶栏下方显示带退出操作的状态条。静止发射按键为正圆：电源与常规按键均为 `64dp`、数字键 `56dp`（横向间距 `16dp`），按压保留第 6 节的标准形变。方向盘采用 `CircleShape` 一体化圆形转盘（`>= 196dp`，默认 `208dp`），内嵌同心圆盘与 `64dp` 中央确认键，焦点按“上 → 左 → 确认 → 右 → 下”遍历，物理左右不随 RTL 镜像。
- **电视、分组卡片与电源键语义：** 电视竖屏将“音量+/音量-”与“频道+/频道-”分别封装在 `36dp` 圆角竖向双联摇杆胶囊中；功能分组统一置于 `24dp` 圆角卡片内，**分组标题归属一致——统一置于卡片内顶部并在合并组间加细分割线**，不再出现部分在卡外、部分在卡内的混用。各遥控面板电源键统一语义色规范：常规及静态面板（电视、风扇等）电源键统一使用电源红（`AccentPower`），动态状态型空调面板按开关机状态区分或与通用电源红保持清晰边界，避免动态空调绿键与静态面板红键混用冲突。`RemoteButtonView` 依据 `icon`、`buttonKey` 与 `iconName` 补全语义图标（返回、主页、菜单、静音、信源、退出等），`0–9` 与 `OK` 保持纯文本键。
- **空调卡片与直选：** 空调主卡（`28dp` 圆角）整合状态标签胶囊、`displayLarge` 温度、加减键、电源切换键及底部分隔的模式/风速/定时状态条（状态条屏蔽重复播报）。模式、风速、风向等下拉直选按键采用无实底的紧凑“文字 + 下箭头”行与同行普通按键底部对齐，不再在圆键下方挂载 `48dp` 同色实底胶囊；直选菜单采用 MD3E `ExpressiveDropdownMenu`（`SelectableDropdownMenuItem`）。
- **定时、分页、收藏频道与编辑：** 定时底部弹窗采用模态层表面（`ExpressiveSurface.sheetContainer` 配 `ProvideExpressiveSheetSurface`，不直接套用 `ProvideExpressiveCanvas` 或深色 `ExpressiveSurface.canvas`）、弹窗内读数卡片使用 `ExpressiveSurface.sheetCard`、圆形胶囊 `ToggleButton` 预设及底部直排动作按钮（窄屏/大字自动纵向全宽排列）。扩展功能 `<= 6` 个且不超可用高度 `30%`（或 `240dp`）时同页合并，否则通过 `ExpressivePageSwitcher` 切换“常规功能 / 更多功能”。遥控面板支持收藏多位频道宏（按序连发数字键）；布局编辑采用 `18dp`/`24dp` 预览卡片与统一语义图标，隐藏态保留 `1dp` 描边提示，拖动仅作轻微抬升与弹簧重排。控制页顶栏学习开关、布局编辑器与验证结论页共用统一接收硬件门控（`ControlReceiveCapability`）；不可用按键与受限学习入口内容色统一为 `onSurface.copy(alpha = 0.38f)`。受限学习入口沿用首页的首次点击与无障碍提示，忙碌、遮罩和转场期间避免误触。普通受限遥控键保留 `5 秒` 内连按 `3 次` 弹出诊断 `Snackbar` 的规则。系统快捷设置磁贴（`RemoteQuickTileService`）可在解锁与锁屏态直达最近使用的遥控面板。

### 8.4 添加、品牌、对码与红外学习

- **匹配对码：** “匹配遥控器”保持“选择类型 → 选择品牌 → 按键对码 → 确认保存”，分类选择页与品牌页均内嵌 `CaptureMatchEntryCard` 识别实体遥控器入口；“学习遥控器”从首页直达红外学习向导，返回时直接回到首页。匹配向导与学习向导第一步共用 `ApplianceTypeCard`（`20dp → 28dp` 按压形变、`12dp` `MaterialTheme.shapes.medium` 图标底徽，学习向导有进度返回时额外展示 `primaryContainer` 选中态与勾选角标），确认表单置于 `24dp` 卡片内。品牌页展示 `38dp` `primaryContainer` 首字母方徽、字母分组下的分段白卡行（支持繁体中文品牌名 `name_tw` 与本地化码库键名）、胶囊搜索框及右侧 A–Z/`#` 快速索引。
- **切换方案时的资料** 随当前方案更新标题、图标、品牌、品类、型号和保存资料，手动切换、自动前进或恢复进度时均遵循这一规则。默认名称按当前语言显示品牌与型号，缺少型号时显示品牌与品类。用户改过的名称原样保留。再次接收沿用最初的搜索范围，返回时恢复原筛选条件。
- **多键识别** 首次接收后还有多套方案时，按已知信号的区分能力建议下一个按键，可换键、跳过或撤销补录。沿用首次选择的搜索范围，误按、超时、断开或取消时保留已有结果。随时可以手动试按或保存，只有用户确认电器有反应的按键才记为亲自验证。
- **自动试按** 先显示将要试按的按键，按实际发射波形分组，每轮每组只自动发送一次，间隔 1.5 秒。未反馈时保留未确认状态。可随时暂停，确认有响应时自动暂停。回到上一组只切换焦点，可补充反馈或手动重试。继续时跳过已试组，到末组后停止。切到后台、离开页面、发送失败或重新识别时停止本轮调度。
- **对码确认：** 顶部采用无外层卡片堆叠的轻量居中方案条（`< 方案 X / Y ▾ >`，支持左右切换与多套方案弹窗选择），接收识别保留完整候选与命中信息，方案列表按需加载，按稳定方案 ID 切换。保留“撤销上一步反馈”，空调候选在切换与保存阶段承接当前试按状态。中央主舞台置于 `28dp` 圆角主卡内，每次仅聚焦展示当前 1 个推荐按键（`80–96dp` 放大正圆键配 `headlineSmall` 加粗按键名，多键时底部附轻量的“换个按键”入口）；按键延续无边框四态视觉编码——未测为默认中性圆；待确认为 `primary` 实心圆；已测有效为 `primaryContainer` 底配右上角 `24dp` `primary` 勾号角标；已测无效保持中性底配右上角 `24dp` `error` 叉号角标（视觉层清除语义，由 `RemoteButtonView` 的 `stateDescription` 播报状态）。底栏采用单层原地切换（`StateSwap`）：平时仅展示全宽 `52dp` 胶囊“使用此方案”（未测通前为低调 `FilledTonalButton`，测通至少 1 个按键后升级为主色 `Button`，不叠放收敛横幅）；待确认响应时原地切换为问题标题与依据实测译文宽度自适应并排或堆叠的“无响应（`FilledTonalButton`）/ 有响应（`Button`）”，确认后平滑切回“使用此方案”。当所有候选方案试完一轮均无响应时，通过简洁引导对话框（“继续手动试 / 重新开始对码”）兜底；发射失败与演示模式模拟发送由 `TransmitFeedbackBanner` 承接，码库关闭等非发射错误交由 `AppSnackbarHost` 提示；确认保存成功后直接进入新建遥控器的 `RemoteControl` 面板。
- **学习配置与工作区：** 学习向导分为“选择电器类型 → 学习按键 → 保存遥控器”三步，支持内置 OEM 接收器、USB 红外接收头及串口红外模块（`UsbSerialIrLearner`：`USB IR Toy v2` 与 `YS-IRTM`）：第一步与品牌匹配分类页共用顶栏标题解析逻辑（无预填品牌为“选择电器类型”，带普通品牌为“选择 %1$s 的电器类型”，带“其他”品牌为“选择其他品牌的电器类型”），主体为自适应 1–3 列 `20dp` 圆角图标徽章卡片网格（无内嵌表单或底部主按钮，全新空草稿及仅带初始预填品牌进入时均无默认选中态且不触发放弃草稿弹窗，有进度返回时高亮当前类型与勾选徽章；点选即进学习，改类型时弹出保留/清空确认框）。第二步采用 `ExpressiveCompactTopBar`，右侧仅保留发射源状态按钮（`HardwareStatusButton`，内置 `TransmitWaves` 水波纹与发射源选择弹窗）与溢出菜单（`MoreVert` + `ExpressiveDropdownMenu`，收口屏幕旋转；“跳过剩余”位于工作区卡片内），物理测试发送成功仅由顶栏水波纹反馈，模拟发送与失败通过底部 `TransmitFeedbackBanner` 提示；工作区顶部状态条（未命名时回退显示电器类型名）与 `24dp` 主卡展示 `headlineSmall` 当前按键名，等待接收使用 `ContainedLoadingIndicator` 与真实剩余秒数，捕获后展示真实波形、脉冲数、时长与频率，已学进度使用确定的 `LinearWavyProgressIndicator`，队列按钮使用 `16dp` 圆角切片。第三步保存页整体对齐匹配保存页 `ConfirmRemoteView`：顶部采用 `RemoteCardContent` 实时预览卡（默认按“品牌 + 品类”或“品类”生成名称，未手动改名时随品牌更新，从首页搜索带品牌进入时自动预填并在保存时写入 `brandIdx`），下方为“编辑名称 / 编辑品牌（可选） / 编辑房间（可选）”三行分段编辑卡（编辑名称在预览卡内原地切换 `ExpressiveTextField` 与勾选确认键；编辑品牌直达品牌库选择页并支持自定义输入与清除品牌；编辑房间以 `MotionAlertDialog` 承载 `RoomPickerField`），其下以 `SectionHeader`（`已学习 X 键`）承接已学按键分段列表（横屏双栏左侧为预览卡、编辑行与动作区，右侧为 `SectionHeader` 与分段按键列表），底部操作栏采用自适应单行并排（左“继续学习”色调按钮 + 右带勾选与加载态的“保存”主按钮，窄屏/大字自动堆叠），错误提示统一经 `InlineNotice` 呈现；保存成功后直接进入新建遥控器的 `RemoteControl` 面板，方便立即试按使用。
- **学习动作：** 测试发射与确认/保存直接在底部容器内按可用宽度并排或纵向排列，横纵阈值按静态最宽文案（`Test transmission`）固定测算，测试按钮内以不可见占位层锁定固有宽度并以 `StateFade` 原地切换 `Sending` 加载态，点击测试期间按钮尺寸与邻近按钮位置不抖动；单键学习对话框与主体保持统一透明/高容器层级，禁用条件及取消、重录、跳过、继续学习回调不变。

### 8.5 设置、发射通道与管理页面

- **设置页：** 按「外观」「遥控与操作」「数据与管理」「应用」四组组织（双栏左放「外观 + 数据与管理」、右放「遥控与操作 + 应用」），通过 `SettingsSectionScope` 按可见项自动生成 `ExpressiveSegmentedSurface` 分段卡片，不使用外层硬边描边；`纯黑背景` 仅在「跟随系统」或「深色」模式下显示（选「浅色」时平滑收起）。「屏幕旋转」（摘要 `已开启` / `已关闭`，展开后保留内嵌小卡片）与「备份与导入」（默认收起、不显示摘要，展开后区分备份、本地备份导入、红外文件导入与条件出现的撤销图标）统一收口为 `SettingsExpandableCard` 默认折叠卡片；`外置 USB 授权` 仅在从设置页打开「发射通道」底部弹窗时通过 `extraSettings` 槽位呈现。每行最小高 `64dp`，取值右对齐并保留锚点菜单；开关使用 `Switch`，多项备份导入及全应用复选场景统一使用 `ExpressiveCheckboxRow` / `ExpressiveCheckbox`。
- **发射通道与串口：** 通道与串口模块类型使用 `ExpressiveSingleChoiceRow` 分段单选列表，分别呈现可用、待授权、未连接（置灰并保持对比）与演示状态；透明 `UsbAttachActivity` 声明 `USB_DEVICE_ATTACHED` 以支持系统持久化“始终允许”授权，USB 串口会话采用短保活复用，串口配置读取使用波浪加载指示器。
- **房间管理与回收站：** 统一采用 `ExpressivePageTopBar`、`ProvideExpressiveCanvas` 与 `ExpressiveSegmentedSurface`（卡片内徽章使用 `surfaceContainer` 保持浅/深色可辨）；具体房间页在竖屏使用无副标题的可折叠 `MediumFlexibleTopAppBar`，横屏双栏保持紧凑顶栏，普通房间（非分配态）顶栏右侧平铺「重命名」编辑图标与错误红「移除房间」删除图标（左栏保留「+ 新建房间」）；空房间及分配态空库居中呈现 `72dp` `primaryContainer` 图标徽章与「暂无遥控器」（普通空房间直接内嵌居中「分配遥控器」主按钮并隐藏底部栏），有遥控器时以计数 `SectionHeader`（复用 `screen_remote_count`）承接单行分段卡片并在底部锚定 `52dp` 胶囊主按钮；回收站横屏详情置于 `24dp` 卡片。
- **关于、开源许可与弹窗：** 关于、开源库列表及详情均采用 `ProvideExpressiveCanvas`、`ExpressivePageTopBar`、`ExpressiveSegmentedSurface` 与 `20–28dp` 内容卡片（关于页以全出血品牌横幅与底部版本徽章组成身份卡片，横屏大字号下自适应缩紧卡片与版本徽章圆角以防裁剪）；备份导入与更新弹窗保留真实进度与错误状态。

### 8.6 UI 验证与预览

- 修改布局、主题、选项状态、反馈或点击音时，同步更新相关 Robolectric/Roborazzi 交互测试。使用真实页面与资源、`GraphicsMode.NATIVE` 和无损 WebP；覆盖操作前后、单次回调、选中/禁用语义以及受影响的弹层。
- 截图覆盖相应的浅深色、动态色或纯黑分支，并检查 `320dp` 与 `200%` 字号下的关键操作可达性。先审阅已有截图差异，再记录符合预期的基准；保存后直接打开确认文字、形变与操作结果，不用重新录图掩盖回归。
- 系统点击音用真实触摸验证，覆盖主页面及新建 Dialog/Popup 宿主；触觉回调保持原有测试。系统动效缩放的验证不应改变连发与学习超时。
- Compose 预览统一使用 `IrRemoteTheme`；截图基准仅放在 `app/src/test/screenshots/*.webp`。测试范围、命令与备用设备验证条件遵循 `AGENTS.md` 第 0 节。

---

## 9. Android 桌面小组件设计规范（Glance 静态 MD3E）

桌面小组件（单键遥控、遥控面板、电器状态）采用 Jetpack Glance `1.2.0`（`glance-appwidget` 与 `glance-material3` 同版本），以静态形状、容器层次、语义配色和文字字重表达 MD3E。Glance 依赖单独维护，不受 Compose BOM 管理；不将 `MaterialExpressiveTheme`、Compose `ButtonGroup`、浮动工具栏、加载指示器或 `MotionScheme` 按压动画嵌入 Glance 主体；小组件外框、交互与刷新能力以实际 Host 和 Glance API 为准。配置 Activity 的 Compose 页面使用应用主题，主体仍使用 `GlanceTheme`，双方共享数据与适用的颜色语义。设计严格遵守 **Google Widget Quality Tier 1** 规范。在设计与实现前须对照以下 Android Developers 官方文档，并核实当前工程依赖与 SDK 版本是否支持对应 API：

| 官方文档依据 | 本项目采用的核心准则 |
|---|---|
| [Android Widget Design Guidelines](https://developer.android.com/design/ui/mobile/guides/widgets) | 单一核心场景、一眼可扫读的状态摘要与一步直达的发射动作。 |
| [Widget Quality Guidelines](https://developer.android.com/docs/quality-guidelines/widget-quality) | Tier 1 分级标准、响应式尺寸覆盖、四边网格对齐、Header 规范、配色与内容同步。 |
| [Canonical Widget Layouts](https://developer.android.com/design/ui/mobile/guides/widgets/layouts) | Text、Toolbar、List/Grid 的信息组织方式；这是布局用途，不表示可嵌入 Compose 浮动工具栏。 |
| [Widget Style](https://developer.android.com/design/ui/mobile/guides/widgets/style) / [Configuration](https://developer.android.com/design/ui/mobile/guides/widgets/configuration) | 系统 OEM 外框圆角、Material 语义配色、字体层级与系统配置/重配入口。 |
| [Jetpack Glance](https://developer.android.com/develop/ui/compose/glance) / [Jetpack Compose](https://developer.android.com/develop/ui/compose) | 小组件主体使用 Glance，App 与配置页使用 Compose；二者共享设计令牌与数据仓库，不混用不兼容的 UI 组件。 |

1. **响应式尺寸与信息层级**：
   - 使用 `SizeMode.Responsive` 与 `WidgetLayoutSizes` 共享尺寸桶；配置页预览通过 `canonicalPreviewSize()` 选择同一套布局。`LocalSize` 只用于选择布局，不能当作 Host 最终精确尺寸。禁止等比缩放文字或缩小触控区域。
   - **紧凑型（`128dp × 64dp`、`280dp × 64dp`）**：优先保留电器识别、关键读数与首要操作；窄宽度只显示必要信息，宽条形增加有效识别或操作，不拉伸空白。
   - **中等型（`152dp × 168dp`、`224dp × 144dp`、`280dp × 144dp` 等）**：展示名称、设定状态和常用按键；少量按键采用识别信息与按钮并排的操作行，网格列数不超过实际配置数量。
   - **展开型（高 `240dp`，宽组件另有 `280dp × 320dp`）**：增加状态摘要、按组操作或可滚动列表；布局应利用新增空间，不能仅放大原有按钮。长名称、大字号与 RTL 场景保留必要信息及操作可达性。
   - 上述尺寸是当前内容桶，不等同于 Launcher 网格格数。外部预览和真实 Host 分别验证紧凑、中等、展开，以及窄高和宽矮布局；核心读数、主操作与副操作的层级在各尺寸保持一致。

2. **网格填充与系统圆角规范**：
   - 最外层容器必须使用 `GlanceModifier.fillMaxSize().appWidgetBackground()`，**严禁添加外边距（outer margin）**，确保填满桌面网格四条边。
   - 外层背景圆角使用系统资源 `android.R.dimen.system_app_widget_background_radius`，内部卡片圆角使用 `android.R.dimen.system_app_widget_inner_radius`（低版本提供兼容回退）。内容内边距放在独立内层：当前紧凑桶横向 `8dp`、纵向 `4dp`，常规桶四周 `12dp`，以保留必要的触控空间；不将应用内 Compose 的形状令牌套用到小组件外框。

3. **静态形状、配色与无障碍**：
   - 外层包裹 `GlanceTheme`，由 `WidgetVisualTheme` 视觉桥接读取既有 `dynamicColor` 与 `colorMode`。默认色取自主 App 的 `LightColorScheme` / `DarkColorScheme`；Android 12+ 动态色取自对应的动态方案，分别处理跟随系统、强制浅色和强制深色，不能另造一套相近但不同的绿色主题。
   - `LocalWidgetSurfaces` 将主 App 的 `surfaceContainerLow` 映射为小组件背景，将 `surfaceContainerHigh` 映射为内部读数/内容容器（`widgetContainer`），并补充第三级嵌套控件表面色（`nestedControl`，如浅色 `surfaceContainerLowest` / 深色 `surfaceContainerHighest`）用于放在 `widgetContainer` 内部的按钮，避免按钮与父容器同色消失。主键与电源使用 `primary` / `onPrimary`；活动副键使用 `primaryContainer` / `onPrimaryContainer`；普通副键使用容器色 / `onSurface`；错误保留 `errorContainer` / `onErrorContainer`，不把每个电源操作都画成失败警示。
   - 小组件背景和前景以颜色 provider 适配系统日夜及应用颜色模式，容器必须有可辨层次。当前小组件颜色输入不含 `pureBlackBackground`；应用 AMOLED 逻辑保持不变，不声称小组件外框已应用纯黑覆盖。
   - 电器识别标题使用 `FontWeight.Bold`，紧凑布局 `14sp`、宽裕布局 `18sp`；面板网格名称 `13sp`。温度使用 Bold 与主题 `primary`，常规宽裕布局 `36sp`、紧凑布局 `20sp`；字体缩放达到 `150%` 时分别使用 `24sp`、`16sp` 并继续遵循系统缩放。次级房间和辅助信息使用 `onSurfaceVariant`，不添加装饰性彩色标题或额外解释行。
   - 宽裕单键组件在大字号时为名称与房间保留 `80dp` 高的识别区；其中高度小于 `208dp` 的空调布局隐藏次级房间行并改用 `56dp` 名称区，完整无障碍名称仍包含房间。状态组件的宽矮布局使用 `56dp` 读数区，大字号名称区为 `56dp` 并收起房间；宽高布局大字号名称区为 `80dp`。窄高布局在至多两排副键时使用 `48dp` 名称区、`48dp` 紧凑读数区与 `8dp` 间隔，确保 `152dp × 240dp` 和 `200%` 字号下四个常用操作全部可见。面板列表识别区保留 `8dp` 起始内边距。其余高空调状态布局在正常字号下使用 `88dp` 读数区容纳辅助图标，大字号读数区为 `56dp`。
   - 所有可点击按钮的最小触控热区不少于 `48.dp × 48.dp`；当前首要操作与电源使用 `SquareIconButton`，副操作使用 `CircleIconButton`；允许按任务使用圆形、圆角方形或静态胶囊，形状表达主次关系且同类操作一致。单键组件空间充足时首要操作可为 `56dp`，其他布局维持至少 `48dp`；不按动画帧变化形状。图标按钮**仅展示应用内已有图标**并配完整无障碍名称，除面板网格外不显示按钮外操作名；面板网格以按键名为主标签，同一遥控器的名称在顶部加粗显示一次，混合遥控器时各键下显示 `12sp` 遥控器名并收起房间行，列间距为 `8dp`。不显示“上次发送/上次设定”或任何发射状态文字，禁止使用 `U+00B7` 分隔号；无房间时直接收起房间行，不留空行或占位文字。
   - 文本必须显式设置 `maxLines`（超出省略），防止小尺寸或大字号下文字被异常裁切；发送失败仅在实际失败的按键上显示警示图标与无障碍说明，点按重试该动作。

4. **状态闭环与 XML 配置**：
   - 包含 `Loading`（加载中）、`Empty` / 未配置 / 绑定失效（空状态引导点击添加或重新选择遥控器）和 `Content`（正常数据展示与直接发射）三种完整 UI 状态切换；`WidgetRuntime` 按全局与单遥控视觉状态差异定向刷新受影响小组件实例，避免无关高频时间戳触发全量重绘。
   - 配套完整的 `res/xml/` 小组件元数据（包含 Android 12+ 的 `targetCellWidth`、`targetCellHeight`、`minWidth`、`minHeight`、`resizeMode="horizontal|vertical"`、`updatePeriodMillis="0"`、`previewLayout` / `previewImage`、`configure` Activity）以及 `AndroidManifest.xml` 中的 `Receiver` 注册代码。
   - Launcher 选择器的静态预览由 `WidgetPickerPreviewRoborazziTest` 复用真实 Glance 内容生成，覆盖英语、日语、简体中文、繁体中文及日夜主题；视觉修改须同步 `widget_picker_*` 与 `widget_preview_*` 的无损 WebP 资源。录图并视觉验收后运行 `python -B tools/sync_widget_previews.py --sync` 同步资源，省略 `--sync` 时只校验尺寸、透明格式与文件一致性。配置页的实时预览保留列表滚动，所有点击、长按和音效仅在预览 Host 内屏蔽，不能发射信号或跳转页面；缓存键包含字号和密度。
