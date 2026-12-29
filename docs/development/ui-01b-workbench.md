# UI-01B · IDE 式工作台与实窗验收

> 此处保留首轮 W01～W15 记录与当时截图。欢迎窗口与依赖面板的最新 W01～W08 见[收尾验收](ui-01-finish.md)。

2026-12-28 · 基于 [UI-01](ui-01-workspace-lifecycle.md) 的 `c91849a` 延续开发。[交互规范](../design/ui-guidelines.md) · [跨模块接入](module-integration-status.md) · [探针原始输出](ui-01b/workbench.txt)

**先试一遍**　在欢迎窗口选择「体验示例项目」，确认副本路径后点「创建并打开」。保持《潮汐邮局》概览打开，依次点「依赖」「变更」「计划」。回到「依赖」，搜索「乙·岸与桥」，单击结果。缩放并拖动画布，点「变更」再打开「甲 · 远眺」。切回图谱后观察画布位置、节点选择和左侧高亮。最后点顶部项目名称返回概览。

![依赖面板与项目概览](ui-01b/light-dependency.png)

![依赖面板与依赖图](ui-01b/dark-graph.png)

## 1. 原有问题和修改范围

UI-01 已拆出欢迎窗口、独立项目窗口和概览。原活动栏同时控制页签、资源树显隐和依赖选择模式。进入依赖时中央页与资产树看起来几乎不变，双击的含义却已经改变。部分专属工具随标签页反复创建和释放，局部选择、图谱中心和当前标签也容易混淆。

UI-01B 将面板激活与工作页激活分开。点击主入口切换左侧工具，点击具体对象再复用或新建中央标签。会话内缓存面板，重新显示时只同步当前有效的中央上下文。图谱中心、属性区所选节点、左树选择和历史行分别记录。项目概览移到顶部主页按钮和视图菜单，快捷键为 `Shortcut+Shift+H`。关闭最后一页可保留空白，`Shortcut+B` 显隐上次使用的工具面板。

| 入口 | 当前分支可用能力 |
| --- | --- |
| 资产库 | 搜索、分类、定位、刷新、展开与收起。单击选中，双击或 Enter 查看。右键可直接进入依赖图、追溯、历史、相关变更。未装 A 时按精确版打开只读历史，新建与导入显示未接入 |
| 依赖 | 搜索、当前资产、最近查看、以项目名为根的分类树。点结果直接打开依赖图，可另开依赖追溯。没有当前对象时隐藏当前资产区 |
| 变更 | 全部影响、按受影响资产及版本定位、按原因筛选、已处理记录。资产数与原因数分开计算，事件触发刷新 |
| 计划 | 引导选原因、继续未确认预案、正式和已完成计划。跳转不执行步骤，确认后才创建 |
| AI 生成、排版 | 已提供注册与挂载，当前缺 B 的真实页面和工具，禁用并提示原因。计划交接保持既有保护 |
| 后台任务、设置 | 分隔线下独立命令。底部提供任务进度、取消、通知及图谱图片预览。主题在「视图」及应用设置中切换 |

## 2. 实现与模块影响

| 代码 | 职责 |
| --- | --- |
| [SidePanelProvider](../../ui-common/src/main/java/org/panelweft/ui/SidePanelProvider.java)、[SidePanelHandle](../../ui-common/src/main/java/org/panelweft/ui/SidePanelHandle.java)、ViewRegistry、EvidenceViews、PanelCatalog | 在原注册签名上增加可选侧栏能力，校验键和活动归属，适配旧工具与页面 |
| [FxWorkbench](../../app/src/main/java/org/panelweft/app/FxWorkbench.java)、ActivityBar、[SidePanels](../../app/src/main/java/org/panelweft/app/SidePanels.java)、EmptyEditor、BottomPanel | 窗口内导航、生命周期、工作页、属性与任务显示分工。移除资源树临时选择流程 |
| ResourcesTree、[DependencyPanel](../../app/src/main/java/org/panelweft/app/DependencyPanel.java)、AssetSearch、RecentGraphs、HistoryTab、AssetRepository | 共享异步查询和空格容错，保留原名及版本，单独维护检索与最近访问 |
| [ChangesPanel](../../app/src/main/java/org/panelweft/app/ChangesPanel.java)、[PlansPanel](../../app/src/main/java/org/panelweft/app/PlansPanel.java)、RecordPanel、ImpactTab、PlanTab、OverviewQuery、IssueRepository | 增加只读查询，复用既有待处理条件和复核事务。继续原编辑器，按计划 ID 打开执行详情 |
| Desktop、UiPreferences、[WorkspaceHistory](../../app/src/main/java/org/panelweft/app/WorkspaceHistory.java)、WorkspacePanes、GraphTab、GraphStrip、workbench.css | 本机外观、项目级布局恢复、可拖动分隔条、窄窗图谱菜单、双主题视觉状态 |

- UI-01B 无项目库迁移、冻结 Java 签名或影响判定算法变更。资产名称匹配对使用同一查询服务的模块也生效，原名、查重和排序保持原规则。
- A 继续贡献库导航、`LIBRARY`、`EDIT` 和原工具。联合装配过滤旧项目入口。B 通过任务与页面导航注册真实实现，可用 `SidePanelProvider` 提供独立面板。旧的标签专属工具跟随右侧属性区。参见[接入规则](../design/ui-guidelines.md#3-注册与生命周期)。本轮不合入或改写成员分支。
- 默认启动仍到欢迎窗口，重开项目默认恢复工作区，尊重已关闭的恢复选项。三处尺寸和显隐、最后面板、最近 8 个精确版本和可恢复页面按项目保存。搜索、滚动、展开和未确认预案只在本会话保留。放弃预案仍需确认，正式计划可在重开后查看。

## 3. 自动化验证

macOS arm64，JDK 21，JavaFX 21.0.13。`./mvnw -B -ntp clean verify` 构建成功，**307 项通过，失败、错误和跳过均为 0**。其中 core-api 12，persistence 12，test-support 25，core 77，ui-common 11，asset-editor 1，generation 3，app 166。冻结契约及架构检查通过。正式 JAR 的 `--smoke` 通过。

- `PanelCatalogTest`、`ViewRegistryTest` 覆盖固定入口、缺席模块、重复注册、延迟创建、旧工具与会话边界。
- `WorkspaceHistoryTest`、`UiPreferencesTest` 覆盖损坏及外项目记录、主动清空、尺寸限制、最近版本顺序和上限、精确路由。
- `AssetOperationsTest` 以不同空格形式检索同一对象。`RecordPanelsTest` 让同一成稿产生两个原因，仅复核一个，检查余下原因、关闭再打开后的历史，以及正式和已完成计划的只读路由。
- [WorkbenchProbe](../../app/src/test/java/org/panelweft/app/WorkbenchProbe.java) 单独运行实际 JavaFX 工作台，使用控件事件、选择模型和真实 SQLite 项目，图形路径未计入 307 项。另行运行 LifecycleProbe、RedesignProbe、PlanProbe（正常及 `--review`）、EvidenceProbe、GraphProbe、InteractionProbe、VersionProbe。九次运行均通过。已有候选流程回归沿用测试参与方，未调用外部模型。

## 4. W01～W15 检查结果

下表对应 UI-01B 验收编号。实窗以自动化方式操作，不代表逐项人工鼠键测试。W08 和 W09 的写入仅发生在隔离的离线副本。

| 编号 | 已验证结果 |
| --- | --- |
| W01 | 初始唯一标签为概览，资产库展开，属性和底部收起。顶部有主页图标和完整项目名提示 |
| W02 | 资产库、依赖、变更、计划、资产库轮换，仅左侧高亮和面板变化，概览仍是同一实例 |
| W03 | 重复点击收起，取消持续高亮。顶部按钮恢复，原搜索和树选择仍在 |
| W04 | 无结果有明确提示。「乙·岸与桥」命中带空格名称，单击直达图谱，次级动作打开追溯 |
| W05 | 林遥 V2 只读历史页与树上另选的甲分离。查看图谱、平移缩放、打开甲的复核记录，再切回历史和图谱，几何、视口和选择保留 |
| W06 | 林遥 V1 标为历史。打开 V1 图谱并选择其他节点后中心仍是 V1，正式当前指针仍是 V2 |
| W07 | 从不同于原选中的资产行调用四个菜单命令，核对精确版与重复打开复用。资产库保持展开 |
| W08 | 复核一个原因，待复核由 6 降至 5。核对面板中的资产和原因计数、其余原因 ID、已处理记录及回执 |
| W09 | 两步预案离开后继续，原输入相同。显式预览并确认一次，只创建一个正式计划。重开详情复用，首步仍为 READY |
| W10 | 项目名与视图菜单返回同一个概览，校验快捷键绑定，左侧保留依赖，当前资产区已清空 |
| W11 | 关闭全部标签、重开仍为空白，从计划面板再次进入正式详情 |
| W12 | 拖动左侧宽度 264 → 227，收起后关闭项目。新会话恢复 14 页、活动概览、隐藏的依赖面板及最近版本，计划、原因和待交付检查未见新增业务操作。生命周期回归另验证跳过 3 个无效入口 |
| W13 | 同时打开两个独立示例，分别选择面板和资产，核对图谱、搜索与最近记录隔离。关闭一个窗口后另一个仍可操作 |
| W14 | 下列六档均取得实际 Scene 尺寸，检查活动栏、标题、主页、中央可用宽度和重叠。窄窗切换左右区域及底部内容，图谱缩至 382 宽时成功打开带文字的更多菜单 |
| W15 | 四个已接入面板、空白、折叠和图谱均采集双主题。检查活动栏悬停 CSS、激活边条、禁用透明度、真实弹出菜单文字色和目录校验错误样式。尚未逐控件人工遍历所有悬停和错误组合 |

一次较早的批量运行在工作台断言通过后出现 macOS Glass 退出线程异常。探针已在关闭桌面并等待处置后，等待 FX 回调并检查没有遗留窗口。单独复跑及最终回归未再出现。Windows 实机 DPI、A/B 联合编辑与生成、真实服务和发布包均未纳入本轮验收。

## 5. 运行截图

在可用区域 2560×1314 的显示器上运行。下列 28 张 PNG 为显示中项目窗口的 JavaFX Scene 快照，尺寸按逻辑像素计，不含系统标题栏。首张图谱和六档中的 1280×800 共用一组链接。

| 状态 | 浅色 | 深色 |
| --- | --- | --- |
| 初始资产库与项目概览 | [浅色](ui-01b/light-overview.png) | [深色](ui-01b/dark-overview.png) |
| 依赖面板与项目概览 | [浅色](ui-01b/light-dependency.png) | [深色](ui-01b/dark-dependency.png) |
| 依赖面板与图谱 · 1280×800 | [浅色](ui-01b/light-graph.png) | [深色](ui-01b/dark-graph.png) |
| 林遥历史 V1 | [浅色](ui-01b/light-history.png) | [深色](ui-01b/dark-history.png) |
| 变更管理与影响清单 | [浅色](ui-01b/light-changes.png) | [深色](ui-01b/dark-changes.png) |
| 继续编辑未确认预案 | [浅色](ui-01b/light-draft.png) | [深色](ui-01b/dark-draft.png) |
| 更新计划与执行详情 | [浅色](ui-01b/light-plan.png) | [深色](ui-01b/dark-plan.png) |
| 工具面板收起 | [浅色](ui-01b/light-collapsed.png) | [深色](ui-01b/dark-collapsed.png) |
| 关闭全部标签 | [浅色](ui-01b/light-empty.png) | [深色](ui-01b/dark-empty.png) |
| 图谱 · 865×592 | [浅色](ui-01b/light-graph-865.png) | [深色](ui-01b/dark-graph-865.png) |
| 图谱 · 880×640 | [浅色](ui-01b/light-graph-880.png) | [深色](ui-01b/dark-graph-880.png) |
| 图谱 · 1024×768 | [浅色](ui-01b/light-graph-1024.png) | [深色](ui-01b/dark-graph-1024.png) |
| 图谱 · 1440×900 | [浅色](ui-01b/light-graph-1440.png) | [深色](ui-01b/dark-graph-1440.png) |
| 图谱 · 1920×1080 | [浅色](ui-01b/light-graph-1920.png) | [深色](ui-01b/dark-graph-1920.png) |

## 6. 复测

使用 JDK 21 和可显示窗口的桌面环境。从仓库根目录执行，Windows 将 Maven 换成 `.\mvnw.cmd`，类路径分隔符换成分号。

```sh
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
out=$(mktemp -d)
java -Duser.home="$out/home" -Djava.io.tmpdir="$out" \
  --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp 'app/target/test-classes:app/target/panelweft.jar:app/target/lib/*' \
  org.panelweft.app.WorkbenchProbe "$out/screens"
```

在显示器可用区小于目标尺寸时，探针将仍挂载在 Scene 的工作台根节点按目标大小布局并单独标为 `root`。此类记录不能作为原生窗口达到目标尺寸的证据。上表引用的运行六档均使用实际窗口。

手工启动时去掉 `--smoke`。建议额外体验「林遥」历史 V1 打开图谱、选择其他节点查看属性、回到概览，以及在未确认预案中切换面板和取消关页。这样可验证版本、焦点和编辑内容分别保留。
