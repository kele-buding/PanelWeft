# PanelWeft 工作台 UI 开发指南

工作台交互遵循[全局 UI 规范](../design/ui-guidelines.md)，当前操作路径和实窗验证见 [UI-01B](ui-01b-workbench.md)。本文面向资产编辑、生成与排版等模块的开发者。新页面依赖 `ui-common` 和 `core-api`，由 `app` 统一装配。第一次接入可以先看[可编译的只读预览面板](../../ui-common/src/test/java/org/panelweft/ui/examples/VersionPreviewExample.java)，再按第 8、9 节接入页面。

## 1. 设计原则

- 顶部菜单提供全局命令。左侧活动栏只切换工具面板，用户从面板选择工作对象。中央标签承载文字、图像、表格或画布，右侧检查所选对象。底部面板展示后台任务、通知与图谱图片预览，状态栏补充反馈。
- 页面按“选择对象、查看依据、执行操作”的顺序组织。常用操作就近放，次要操作收进菜单。保留清楚的键盘焦点和可用状态。用细分隔线、对齐和留白分组。
- 按钮写具体动作，如“查看依赖图”“加载更多”。旧版与当前版同时出现时标明“引用版本”“当前版本”。区分更正引用、恢复版本和重新生成，确认提示应说明影响范围及历史是否保留。
- 控件、样式、图标来自 [ui-common](../../ui-common/src/main/java/org/panelweft/ui/)。业务服务、页面状态与绘图规则由对应模块负责。公共控件不读数据库，不持有项目目录。

### 窗口与项目入口

按 [UI-01 设计与验收记录](ui-01-workspace-lifecycle.md)组织窗口。欢迎窗口独立显示品牌、新建、打开、离线示例、设置和最近项目。「体验示例项目」先预览保存路径，经「创建并打开」确认后再生成副本。最近记录按项目身份和目录寻址，同名用最短可区分目录提示。欢迎窗口仅在有未确认操作或读取失败时提供[核对与重试](ui-01-finish.md)。重新定位先核实原项目身份，移除只改本机索引。新建向导归属欢迎窗口，提交时保持表单并禁止重复操作。未得出创建结果时只核对原键，创建成功后打开失败只重试打开。

每个已打开的项目有独立工作台。窗口标题保留项目名称，文件菜单可唤起欢迎窗口或另开项目。首次打开项目时左侧展开资产库，中央打开可关闭、可复用的项目概览，右侧和底部收起。重开项目时优先恢复有效工作区。点击顶部主页图标或项目名、选择「视图 → 项目概览」或按 `Shortcut+Shift+H` 都可返回概览，保持左侧面板不变。`Shortcut` 在 macOS 上为 Command，在 Windows 和 Linux 上为 Ctrl。

概览先展示创作内容和能继续的工作，宽度不足时改为单栏滚动。空项目只开放已接入的操作。最近保存取正式版本的实际保存时间，分类计数含已停用资产，待办分别列出问题数和去重后的受影响资产数。

## 2. 浅色和深色主题

[Theme](../../ui-common/src/main/java/org/panelweft/ui/Theme.java) 统一定义两套色板。首次启动默认浅色。各项目的「视图 → 切换浅色或深色主题」、应用设置中的「界面主题」及欢迎窗口共用同一选择。全局主题存于本机 `workspace.properties`，启动选项、导航模式、减少动效与窗口位置存于 `desktop.properties`。面板布局按项目保存，见第 8 节。配置缺失或无法读取时使用默认值。

| 用途 | JavaFX CSS 查找色 | Canvas 使用 `Theme` 同名字段 |
| --- | --- | --- |
| 主内容、工具区、画布 | `-pw-paper`、`-pw-panel`、`-pw-canvas` | `paper`、`panel`、`canvas` |
| 正文、辅助文本、分隔线 | `-pw-ink`、`-pw-muted`、`-pw-line` | `ink`、`muted`、`line` |
| 悬停、焦点或主操作、选中背景 | `-pw-hover`、`-pw-accent`、`-pw-selected` | `hover`、`accent`、`selected` |
| 需关注、严重错误、已解决 | `-pw-warning`、`-pw-danger`、`-pw-success` | `warning`、`danger`、`success` |
| 画布点阵、连线 | `-pw-dot`、`-pw-edge` | `dot`、`edge` |

[ThemeManager](../../ui-common/src/main/java/org/panelweft/ui/ThemeManager.java) 将同一色板生成内存样式表，在场景根节点和弹出控件声明查找色和字体，给主场景及其所属窗口安装公共样式。自建对话框需在显示前设置 `initOwner`，确保所有者能追溯到所属工作台或欢迎窗口。保留页面实例，切换主题时只更新样式和绘制。

Canvas 通过构造参数接收工作台已有的 `ThemeManager`。绘制时读 `themes.current()`，监听 `themes.themeProperty()` 触发重绘，关闭页面时移除监听。背景、线条、文字、图标都使用上表中的字段。业务页面不要改写场景根节点的 `style`。

## 3. 字体加载及中文支持

[Typography](../../ui-common/src/main/java/org/panelweft/ui/Typography.java) 优先加载随 `ui-common` 分发的简体中文字体 `Source Han Sans CN`。两份原始 OTF 文件来自 [Adobe 官方思源黑体 CN 目录](https://github.com/adobe-fonts/source-han-sans/tree/a4f7cf94edfb9d7ffbdfc4841de276358bd7e0f2/SubsetOTF/CN)。打包时应保留 [fonts](../../ui-common/src/main/resources/org/panelweft/ui/fonts/) 中的 `SourceHanSansCN-Regular.otf`、`SourceHanSansCN-Bold.otf` 和 [SIL Open Font License 1.1](../../ui-common/src/main/resources/org/panelweft/ui/fonts/LICENSE.txt)。

工作台在 `Application.init()` 调用 `Typography.initialize()`，在首个场景和画布创建前通过 `Font.loadFont` 加载常规体与粗体。两个字体应当同族且字体名不同。加载或校验失败时，从 JavaFX 可见的本机字体族中依次选择 `Source Han Sans SC` → `Noto Sans CJK SC` → `Noto Sans SC` → `PingFang SC` → `Microsoft YaHei UI` → `Microsoft YaHei` → `WenQuanYi Micro Hei` → `System`。

- CSS 继承 `Typography.FAMILY`。Canvas 使用 `Typography.font(13, false)` 或 `Typography.font(14, true)`。两个位置都通过公共配置选择字重。
- 正文使用 13–14 px，辅助信息 12 px，面板标题 14 px，页面标题 16–18 px。避免靠任意加粗或字号跳变表达状态。
- 源文件及资源使用 UTF-8。检查字体时比对 `Typography.FAMILY`、`Typography.font(13, false).getName()`、`Typography.font(14, true).getName()` 和实际控件应用 CSS 后的字体名。字体族存在不保证所有字形都来自该字体，尤其要留意回退到 `System` 的机器。
- 在实际窗口的列表、菜单、提示、对话框和画布上检查“路径、直接、角色、修改、依赖、骨骼、资源、返回、边界、漫画、版本、显示”和“画格 A-12 · V3（上格）”。打包后重复启动，检查常规与加粗文本的地区字形是否一致。

## 4. 图标使用

[Icon](../../ui-common/src/main/java/org/panelweft/ui/Icon.java) 用同一组本地线性 SVG 路径绘制控件和画布图标。资产类型使用 `Icon.kind(kind)`。普通控件调用 `node()` 得到 16 px 图标，一级导航用 `node(19)`。每次为新父节点创建独立的图标节点。画布调用 `Icon.IMAGE.draw(gc, x, y, 16, themes.current().muted)`。

纯图标操作优先使用 `Ui.icon(Icon.REFRESH, "刷新资源", this::reload)`，它同时设置可访问名称和 Tooltip。自建 `MenuButton` 或 `ToggleButton` 可用 `Ui.describe(button, "操作名称")`。禁用时调用 `setDisable(true)`，保留原生按钮的键盘操作。画布上的主要动作也要有可聚焦的控件入口。

## 5. 间距和尺寸

按 4 px 的基础间距组织布局。下表为逻辑像素参考值。优先设首选尺寸、最小尺寸和伸缩策略，给系统缩放及中文字体保留空间。

| 元素 | 建议或现有默认值 |
| --- | --- |
| 相邻按钮、行内间距 | 4–8，`Ui.toolbar` 使用 6 |
| 面板内边距、分组间距 | 8、12、16 |
| 紧凑控件、普通控件 | 公共按钮最小高度 28，普通操作可用 30–34 |
| 工具栏、标签、状态栏 | 工具栏最小高度 40，标签约 34–40，状态栏最小高度 25 |
| 欢迎窗口、工作台 | 默认约 960 × 620、1280 × 800，按当前可用屏幕限制尺寸和位置 |
| 一级导航、分隔线、控件圆角 | 标准导航宽 76，紧凑宽 48，分隔线 1，控件圆角通常 5 |
| 左侧工具面板、属性区、底部面板 | 初始宽 264、宽 268、高 164，拖动范围分别为 180–440、230–480、116–340，受可用空间限制 |

缩窄窗口时优先保留中央工作区。左右两侧无法并列时，按用户显式操作切换显示的一侧，菜单和顶部按钮可重新展开。允许文本区域收缩，必要时给长名称提供完整 Tooltip。用 `HBox.setHgrow` 和 `VBox.setVgrow` 分配剩余空间。隐藏占位时同步设置 `visible` 与 `managed`。多操作工具栏优先用支持溢出的原生 `ToolBar`，属性正文允许纵向滚动。

## 6. 公共样式类

[controls.css](../../ui-common/src/main/resources/org/panelweft/ui/controls.css) 随主题安装，覆盖 JavaFX 原生控件。在节点的 `getStyleClass()` 上增加类名时省略开头的点，保留原生样式类。

| 样式类 | 使用场景 |
| --- | --- |
| `.headline`、`.section`、`.tool-title` | 页面、分组、工具面板标题 |
| `.muted`、`.hint`、`.subtitle` | 次要说明、提示与副标题 |
| `.primary`、`.danger`、`.flat`、`.soft` | 主按钮、危险操作、弱化边框、浅强调操作 |
| `.toolbar`、`.icon-button`、`.glyph` | 工具栏、纯图标按钮、线性图标路径 |
| `.badge` 配合 `.accent`、`.warning`、`.danger`、`.success` | 焦点、版本变化、停用或损坏、已解决。始终带文字 |
| `.error` | 错误信息和图标 |
| `.thumbnail-view`、`.thumbnail-message` | 缩略图背景和反馈。控件还暴露 `.thumbnail-placeholder`、`:loading`、`:busy`、`:error` 供扩展 |

[workbench.css](../../app/src/main/resources/org/panelweft/app/workbench.css) 由应用主场景加载，另有 `.side-header`、`.side-list`、`.side-group`、`.side-row`、`.side-note`、`.search-field`、`.explorer`、`.inspector` 和 `.filmstrip` 等工作台布局样式。独立测试窗口只有公共样式时，不能依赖这些应用样式。模块新增选择器请限制在自己的根类下，避免影响别的标签页。

## 7. 常用组件

[Ui](../../ui-common/src/main/java/org/panelweft/ui/Ui.java) 提供小型组合方法，输入、选择和列表沿用原生控件。

| 需求 | 推荐用法 |
| --- | --- |
| 普通、主、危险按钮 | 用 `Ui.button("保存", Icon.SAVE, this::save)`，主操作追加 `primary`。破坏性操作用 `danger` 并说明后果。单个操作区只强调首要动作 |
| 图标按钮和工具栏 | 用 `Ui.icon`、`Ui.toolbar`、`Ui.spacer()`。原生 `ToolBar` 可加 `toolbar` 类 |
| 搜索 | `Ui.row(4, Icon.SEARCH.node(), field, clear)` 加 `search-field`，内部使用 `TextField` 与清空按钮。提供提示、可访问名称、回车搜索和输入防抖 |
| 输入和选择 | `TextField`、`TextArea`、`ComboBox`、`ChoiceBox`、`Spinner`。配可见字段名，提示文本只补充格式。展示中文选项，提交时保留真实标识 |
| 表格、列表、资源树 | `TableView`、`ListView`、`TreeView`。按稳定标识保留选择，按服务游标加载更多。复用单元格时清除旧文字、图标、提示、状态类及订阅。参见[项目资源树](../../app/src/main/java/org/panelweft/app/ResourcesTree.java) |
| 状态和属性组 | `Ui.badge("版本变化", "warning")`、`Ui.section("引用信息", content)`。普通启用状态无需额外绿色标记 |
| 空状态 | 用 `list.setPlaceholder(Ui.label("尚无图片", "muted"))`，搜索无结果时提供清除筛选入口 |
| 加载状态 | `Ui.label("正在读取…", "muted")` 配合必要的 `ProgressIndicator`，只禁用有冲突的操作 |
| 错误状态 | `Ui.label("读取失败，请重试", "error")` 和重试按钮。通过 `Workbench.notifyUser` 提供工作台反馈，避免在界面输出异常栈、路径或凭据 |
| 缩略图 | `ThumbnailView` 负责占位、等比缩放和消息，Canvas 可直接订阅 `ThumbnailService`，详见第 11 节 |
| 确认 | 调用 `Workbench.confirm(title, prompt)`，仅在结果为 `Status.OK` 且值为 `true` 时继续。独立窗口可用 `Ui.confirmation(owner, title, message)`，先注册关闭回调再调用 `show()` |

### 基础动效

[Motion](../../ui-common/src/main/java/org/panelweft/ui/Motion.java) 在 FX 线程用原生淡入淡出和缓出曲线处理导航悬停（90 ms）、内容与缩略图（125 ms）、工具面板（165 ms）。使用 `hover`、`fade`、`image`、`expand` 或 `collapse`。同一节点的新过渡中止旧过渡，释放时用 `Motion.cancel(node)` 清理。已绑定透明度的控件保留自己的绑定。

「减少动效」跳过过渡。收起面板时的回调只处理节点移除等界面清理。业务请求、标签激活和键盘操作无需等待过渡完成。切换主题或页面时保留控件、输入和焦点。

## 8. 标签页接入

1. 实现 [TabProvider](../../ui-common/src/main/java/org/panelweft/ui/TabProvider.java)，`views()` 只声明本模块负责的 `View`。`create(target)` 构造一个 [WorkspaceTab](../../ui-common/src/main/java/org/panelweft/ui/WorkspaceTab.java)，`content()` 返回稳定的根节点，`location()` 返回当前定位信息。
2. 通过 `Workbench.open(target)` 请求打开并处理失败结果。项目内定位需要当前窗口的有效 `Session`。全局 `SETTINGS` 及唤起欢迎窗口的 `PROJECTS` 可不带会话。`PROJECTS` 只带当前会话时打开本项目概览。`TRACE` 需要 `exact`。比较必须是同一资产的两个版本。历史版本始终传具体 `Ref`。
3. `activate(target)` 可能在当前标签上再次调用。`position`、`linkPosition` 用于移动焦点。未指定精确版本的 `EDIT`、`PAGE` 按资产或新草稿复用，绑定资产后更新定位。不要重复订阅或覆盖未保存的输入。具体复用规则见 [ViewRegistry](../../app/src/main/java/org/panelweft/app/ViewRegistry.java)。
4. `deactivate()` 暂停可见性相关的读取和预览，保留编辑状态。`close()` 释放事件订阅、监听器、计时器和本页持有的资源。关闭标签不应关闭共享服务。
5. 由 `dirty()` 反映未保存状态，`enabled()` 描述可执行的 `SAVE`、`UNDO`、`REDO`，`execute` 返回真实的异步结果。只读页面可参考 [StartViews](../../app/src/main/java/org/panelweft/app/StartViews.java) 的设置标签。
6. `requestLeave()` 只收集 `CLEAN`、`SAVE`、`DISCARD`、`CANCEL` 意向。工作台先收集选择，再保存，最后确认放弃。确认放弃后才在 `discardConfirmed()` 中清理。保存失败时保持编辑内容，未核对的操作要能继续恢复。

**读取与写入分开处理。** 每组可能互相替代的查询独立使用一个 [LatestRequest](../../ui-common/src/main/java/org/panelweft/ui/LatestRequest.java)。在 FX 线程 `start(session)`，用 `deliver` 在渲染前核对会话和请求。选择变化或关闭时 `invalidate()`。丢弃回调可能在后台执行，只释放资源，不操作界面。

对返回持久回执的写入使用 [ReceiptDelivery](../../ui-common/src/main/java/org/panelweft/ui/ReceiptDelivery.java)。保留原操作键，结果未知时用 `lookup()` 核对。先显示终态和应用绑定，再确认交付。交付确认失败时单独重试确认。按钮在提交、核对和交付期间须反映真实状态，未受理的点击不能令界面一直等待。

### 工作区恢复

启用「重新打开项目时恢复上次工作区」后，[WorkspaceHistory](../../app/src/main/java/org/panelweft/app/WorkspaceHistory.java) 按项目身份读取本机 `workspaces/<项目标识>.properties`。正常关闭成功后保存可恢复路由、活动标签、最后使用的工具面板、三处面板的显隐与尺寸、图谱网格和最近查看的依赖版本。临时搜索、筛选、选择、滚动和分组展开状态由本次会话的面板实例保留。

重开时以新会话逐个校验模块、精确版本、比较对象和计划步骤。跳过失效标签并提示，忽略不存在的最近查看项。用户主动关闭全部标签会留下明确的空白记录，重开后仍显示返回概览、搜索资产等可用操作。其他情况下若无标签可恢复，打开概览。草稿仍由 `DraftService` 和原操作键保护。

新增可恢复页面时先核实稳定身份和重开行为。不得序列化旧会话、控件、资源句柄、连接、任务或凭据，不得在激活时自动保存、重新生成、采纳、发布或重提未决操作。

## 9. 导航和工具面板接入

[ActivityBar](../../app/src/main/java/org/panelweft/app/ActivityBar.java) 依次显示资产库、依赖、变更、计划、AI 生成、排版。后台任务和设置位于下方分隔线后。默认图标配文字，可在「视图」、活动栏右键菜单或应用设置中切换紧凑模式。缺少真实提供者的入口禁用并提示原因。

| 操作 | 面板和标签的状态 |
| --- | --- |
| 点击可用的业务入口 | 显示相应工具面板。只有当前展开的入口带 `.selected`、强调色条和粗体标识。悬停、按下、键盘焦点、禁用分别使用 `:hover`、`:armed`、`:focus-visible`、`:disabled` |
| 再次点击当前入口 | 收起面板并取消高亮。顶部显隐按钮或 `Shortcut+B` 恢复上次面板 |
| 打开对象、切换或关闭标签 | 中央按路由复用或新增标签，左侧维持原有面板。关闭最后一个标签后保留空白工作区 |
| 切换工具面板 | 保留中央标签的焦点对象、编辑输入、图谱缩放和视口。重新显示原面板时保留本次会话的局部状态 |

资产树单击只选择，双击或 Enter 打开资产。依赖面板搜索结果可直接打开对应版本的依赖图，另有「依赖追溯」入口。资产库与依赖面板使用相同的项目名根节点与文件夹图标，各自维护展开和查询状态。面板中的「当前资产」来自活动标签的有效上下文，不能取资产树的局部选择。图谱提供中心版本，属性区单独跟随选中节点。概览、空白工作区和其他没有明确对象的页面应清除之前的资产信息。

- 导航用 `NavigationContribution` 声明稳定键、中文名、可见条件和当前项目的目标 `Location`。[PanelCatalog](../../app/src/main/java/org/panelweft/app/PanelCatalog.java) 按目标 `View` 关联面板。解析导航时只获取位置，禁止发起写入或业务任务。
- 新的左侧主面板实现 [SidePanelProvider](../../ui-common/src/main/java/org/panelweft/ui/SidePanelProvider.java)。`activity()` 与导航的目标视图一致，`supports(target)` 检查适用性，`create(target)` 返回 [SidePanelHandle](../../ui-common/src/main/java/org/panelweft/ui/SidePanelHandle.java)。[SidePanels](../../app/src/main/java/org/panelweft/app/SidePanels.java) 负责标题、停靠与按项目延迟创建。提供者用 `node()` 返回稳定正文，`actions()` 返回标题栏按钮。工作台在显示前先传 `context(location)` 再执行 `activate()`，可见时继续分发上下文变化。隐藏调用 `deactivate()`，保留输入。关闭项目调用 `close()`，停止读取、解除监听、释放订阅。
- 已有 `ToolPaneProvider` 可继续使用。支持活动入口目标的工具随对应左侧面板挂载，只支持具体标签的工具由右侧检查器按需创建和释放。已有导航和标签提供者、尚无专属主面板时，左侧保留打开相应页面的明确按钮。
- 资产库由应用提供公共树，A 可注册 `LIBRARY`、`EDIT` 等实际页面和配套工具。B 的生成面板按导航目标注册到 `TASK` 或 `GENERATE`，排版面板注册到 `PAGE`。每个活动目标只注册一个主面板，标签提供者与面板提供者分别校验。
- 在 [EvidenceViews.install](../../app/src/main/java/org/panelweft/app/EvidenceViews.java) 所在装配层汇总导航、工具面板和标签提供者，统一调用一次 `Workbench.register(entries, panes, tabs)`。导航与工具的键共用命名空间，必须非空且唯一。每个 `View` 只能有一个标签提供者。`PROJECTS` 由应用保留，旧项目导航和旧项目列表不再作为模块入口。详见[联合装配说明](module-integration-status.md)。
- `Workbench` 没有公开主题、缩略图或运行时对象的取值方法。由装配层传入所需的公共接口、共享服务和线程安全的当前会话供应器。业务模块无需引用 `app` 包内实现。

## 10. 属性检查器使用

先看 [GraphDetails](../../app/src/main/java/org/panelweft/app/GraphDetails.java) 的“引用版本”和“当前版本”两行。检查器跟随选择，切换对象时先清掉旧缩略图、详情和待完成的查询，再按本次选择填充。旧版的标题和预览来自精确版本，当前版本可单独查询。历史与相邻项按需展开，操作只针对选中对象。

组装方式为 `ScrollPane` 配合 `setFitToWidth(true)`，内部放间隔 8–12 的 `VBox`，可用 `Ui.row`、`Ui.spacer` 和 `Ui.section` 划分字段与可折叠区域。没有选择时显示简短空状态并禁用相关操作。

[FxWorkbench](../../app/src/main/java/org/panelweft/app/FxWorkbench.java) 在右侧装配图谱属性和适用的标签专属工具。切换标签时释放旧标签专属工具，切换左侧活动栏保持当前检查对象。底部 [BottomPanel](../../app/src/main/java/org/panelweft/app/BottomPanel.java) 按窗口维护后台任务和通知，图谱激活时另提供图片预览。

## 11. 资源缩略图加载

每个工作台共享一个 [ThumbnailService](../../ui-common/src/main/java/org/panelweft/ui/ThumbnailService.java)。构造参数为 `AssetQueryService`、`ResourceService` 和当前 `Session` 的线程安全供应器。只为可见项取图。

1. 属性区和虚拟列表使用 `new ThumbnailView(thumbnails, Icon.IMAGE.node(24))`。在 FX 线程调用 `view.show(session, exact)`，传入引用当时的 `Ref`。切换到无图对象、单元格清空或标签停用时 `view.clear()`，最终释放时 `view.close()`。
2. Canvas 调用 `thumbnails.request(session, exact, ready)`，保存返回的 `Subscription`，离开可视区或切换选择时关闭它。回调异步送达 FX 线程。`preview.image()` 有值就绘制，`empty()` 时显示图标，`busy()` 时允许稍后重试，其他失败展示 `message()`。会话失效或已取消的请求可能没有回调。
3. 图片和画格读取指定版本的图像资源。页面按该版 `PageLayout` 的整格或上下格读取精确画格版本，缺格时回退到占位图标。该组合只作预览。正式导出另走导出快照和受控读取流程。
4. 服务在后台逐张通过 `ReadUse.THUMBNAIL` 读取，单张请求上限为 512 × 320。在句柄有效期内解码并释放流和句柄，共用资源服务的解码额度。会话内复用资源和目标尺寸相同的小图，像素缓存按每像素 4 字节估算，上限为 64 MiB 和 2,048 项。缓存命中不能证明原件当前可用。
5. 显式刷新时调用 `invalidateCache()` 再请求当前视图的可见项。它清理共享缓存，保留其他视图的订阅。会话结束时工作台调用 `clear()` 作废本会话订阅，释放工作台时调用 `close()`。其他项目的预览独立运行。

## 12. 禁止的实现方式

- 禁止在模块页面复制色板、覆盖全局字体、批量内联 `setStyle`，或用 Emoji、Unicode 字符模拟正式图标。不得复制无再分发许可的系统字体。
- 避免宣传横幅、重复的大卡片、渐变、玻璃效果、发光装饰和无意义动画。不能只用颜色表达错误或版本差异。
- 禁止在 FX 线程等待数据库、文件读取、图片解码或异步结果。禁止在后台线程直接更新 JavaFX 节点，禁止旧会话或失效查询覆盖当前选择。
- 禁止用文件路径绕过资源服务，用当前版本代替历史引用，或用预览图参与正式渲染。不得为每个单元格新建线程池或共享服务实例。
- 不绕过工作台的路由、离开确认、操作键或回执核对。公共组件不替代各模块的业务校验。图谱保持只读，引用更正和版本恢复走各自的明确操作。

## 13. 实际可编译示例

[VersionPreviewExample.java](../../ui-common/src/test/java/org/panelweft/ui/examples/VersionPreviewExample.java) 是放在测试源码中的标签专属 `ToolPaneProvider` 示例，接入后由右侧检查器承载，不会自动注册到应用。它在有精确版本的 `TRACE` 目标上显示可折叠的“引用版本”区，读取该版本名称和版号，为图片、画格、页面请求预览，释放面板时使旧查询失效并关闭缩略图控件。

从仓库根目录使用 JDK 21 编译示例和依赖模块。

```sh
./mvnw -pl ui-common -am test-compile
```

Windows 使用 `mvnw.cmd -pl ui-common -am test-compile`。可从 `ui-common/target/test-classes/org/panelweft/ui/examples/` 检查编译结果。

实际接入时将示例逻辑放到负责模块，改用该模块唯一的键和适用视图。由装配层传入查询服务、已有缩略图服务和会话供应器，将实例加入第 9 节的工具面板列表。不要从生产代码依赖测试源码。

编译只检查类型和接口。接入后还需在真实窗口检查浅色、深色、不同缩放与窄窗口，快速切换版本、收起属性、切换项目并关闭标签，确认无旧图回填、未保存内容丢失或焦点错位。
