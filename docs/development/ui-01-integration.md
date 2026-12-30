# UI-01 最终修订与模块 A 联合验收

2026-12-29 · [Draft PR #19](https://github.com/kele-buding/PanelWeft/pull/19) · [下载本轮截图 ZIP](ui-01-integration/PanelWeft-UI01-A-screenshots.zip) · [运行记录](ui-01-integration/verification.txt) · [交互规范](../design/ui-guidelines.md)

**建议进入 UI-01 人工验收。** 从欢迎窗口创建一个独立的《潮汐邮局》。在资产库搜索「林遥」并双击，改一句设定，切到依赖面板再回来，保存并从历史打开旧版。再搜索「潮信」查看下游，选中「尾声 · 暮色」核对两跳路径。原文和图片从资产库底部「导入」进入。

## 版本及装配

在 `codex/ui-01-workspace-lifecycle` 的 `8503486` 上以 `0e1ad06` 合并 [PR #18](https://github.com/kele-buding/PanelWeft/pull/18) 所在的 `origin/main@0d520b8`，保留两侧父提交。合并没有文本冲突。集成提交 `4e69fb8`，欢迎与依赖修订 `2056d5b`，测试 `dff7575`。工作区原有的上轮截图压缩包未加入提交。

| 问题 | 当前行为和核对位置 |
| --- | --- |
| 项目页、工具和导航归属重叠 | [ProjectRuntime](../../app/src/main/java/org/panelweft/app/ProjectRuntime.java) 按项目提供 EditorServices。[EvidenceViews](../../app/src/main/java/org/panelweft/app/EvidenceViews.java) 获取 AssetEditorModule.contributions，过滤旧项目入口与 PROJECTS，一次注册。欢迎窗口创建、最近、打开项目。StartViews 保留概览，顶部项目名可返回。窗口释放时一起清理模块 |
| 两套库争用同一入口 | 左侧以项目名为根的资源树负责搜索、分类与版本定位，接入 A 的新建和导入工具。完整列表和批量操作进入唯一的中央资产管理页。双击、Enter 和右键按类型定位。取消已可用路径的编辑器占位，缺少写入能力的种类保留版本详情 |
| 混用编号、确切引用、草稿和计划步骤 | [RouteChecks](../../app/src/main/java/org/panelweft/app/RouteChecks.java) 核对会话、引用、位置和草稿归属。[EditorRoutes](../../app/src/main/java/org/panelweft/app/EditorRoutes.java) 异步重读当前指针，比较实际基准和读写状态。较晚的旧响应不得抢焦点。历史页按确切版分别保留，草稿在正式绑定前按草稿编号隔离，计划步骤单独校验 |
| 另一份草稿先完成保存 | 若已有编辑页取得新版写入权，原干净页留在原基准并以只读方式显示。普通干净设定页仍可随当前版本刷新。保留未提交输入，绝不以一次资产编号相同判定可以覆盖 |
| 页签和整窗关闭 | [LeaveChecks](../../app/src/main/java/org/panelweft/app/LeaveChecks.java) 先收集决定，再保存或暂存，放弃前复查输入次序。暂存等待对应快照落地。清理未触碰的序号 0 草稿后再次检查。未决写入、失败或期间继续输入会阻止相应关闭。关闭失败时保留会话 |
| 恢复顺序 | [PendingPanel](../../app/src/main/java/org/panelweft/app/PendingPanel.java) 与编辑器按原操作归属协调。恢复中的草稿先查询未交付记录，失败可重试。较新稿交给原编辑器完成绑定后再确认。已提交但确认交付失败时只重试确认 |
| 保存、导入、启停和切版 | 复用项目事件。资源树、概览、最近和版本信息按可见性刷新。依赖图与追溯合并同次事件，保留视角、所选节点及路径面板状态。影响清单沿用现有复核逻辑，计划编辑时重验预览有效性，保留未确认输入 |

未改冻结契约、Core 依赖算法、版本规则、数据库结构与持久化语义。生产代码通过公共服务访问项目。下述中断测试仅对已关闭的一次性项目副本注入故障，使用正式服务执行写入和核对。无新增依赖。

## 模块 A 接入表

| 能力 | 状态 | 工作台入口及验收范围 |
| --- | --- | --- |
| A-S1 项目入口 | PASS | 欢迎窗口和独立项目运行时负责新建、打开、重复激活、迁移、锁和恢复。保留旧提供者兼容接口，不挂常驻项目管理页 |
| 资产浏览与定位 | PASS | 树与资产管理页共享会话。搜索、分类、列表、右键、精确版本与历史只读。章节和暂缺写入能力的类型进入详情 |
| 角色、场景、道具 | PASS | 「新建」三类入口，角色编辑、多版保存与道具草稿恢复。场景实窗覆盖建页与空白关页，未逐字段手工复测三类的所有组合 |
| 暂存、恢复、离开与核对 | PASS | 页签和整窗的取消、暂存、保存，以及编辑中较新输入保护、原操作核对和未交付结果恢复。放弃和异步乱序另有回归测试 |
| A-S2-01 原文 | PASS | UTF-8 TXT 预览、名称与单章导入，合法性和限额另有模块测试 |
| A-S2-02 图片 | PASS | 素材及画格分两批，每批两项，PNG/JPEG 逐项准备与正式结果。部分文件失败、取消和格式确认由模块测试覆盖 |
| A-S2-03 画格手修 | PASS | 资产管理选当前版本追加，V1 与 V2 独立。查看 V1 不提供追加操作 |
| A-S2-04 参考图 | PASS | 受控预览、选择精确版并在保存后核验引用 |
| A-S2-05 整书 | PASS | 章节编辑、添加、重排、整书保存、树更新、旧版只读、同一小说的纯编号与精确版复用 |

原始交付记录见 [A-S1](d1-d2-a.md)、[A-S2](d3-d4-a.md)、[上轮 UI-01](ui-01-finish.md)。其中独立开发时的缺模块说明只适用于当时的提交。

## 联合实测

macOS Apple Silicon、JDK 21、JavaFX 21.0.13、本机显示倍率 2×。每个探针单独设置临时用户目录和临时文件目录。正式 JAR 独立执行启动检查。集成探针在同一打包产物上通过 Desktop、新窗口、真实服务、临时 SQLite 项目、控件事件和选择模型操作。文件和目录从原生选择器返回边界传入。截图取自显示中的 Scene 或明确标注的挂载根布局。

| 路径 | 结果 | 实测依据 |
| --- | --- | --- |
| A | PASS | 欢迎窗口创建示例。双击林遥，切换标签和面板后保留输入。V2 保存成 V3，树提示、历史 3 行、概览最近项和真实影响指向 V3 |
| B | PASS | 树、概览、历史、图谱、追溯复用同一当前设定页。V1、V2 各自只读。小说纯编号和精确版保持同一脏页。另用真实服务切换当前版后重新解析 |
| C | PASS | 标签与整窗取消后页面和内容保留，暂存后新会话恢复，继续保存到 V4。新建场景、道具未输入即关页或关窗，重开没有空白稿 |
| D | PASS | TXT 导入、改章与重排、整书 V2，核对章节详情。图片与画格分别逐项导入、预览、追加手修稿、校验历史。引用图片后重读正式角色 |
| E | PASS | 潮信已停用，下游有直接和两层间接使用。切换方向与筛选，拖动、收起、展开路径，打开相关画格并返回，核对选择和缩放位置。会话事件刷新图谱、追溯与树 |
| F | PASS | 两项目各编辑林遥。A 的恢复草稿保存至 V4，干净的 V3 独立只读，B 的正式基准、草稿、输入和标签不变。同实例复用窗口，另一 JVM 持锁时拒绝并在释放后重试 |
| G | PASS | 写入终态中断后保留原键、拒绝关闭，核对为失败后保留输入，再次保存只新增一个版本。另测已提交未交付的序号 8 与第 9 次输入，重开后改绑到 V1、原键交付、版本总数 1。实测目录丢失、错选、迁移和未确认创建。关闭后迟到的保存、读取、事件由 TabLifecycleTest、DraftRebindReviewTest、ProjectRuntimeTest.k03 控制时序验证 |

关键探针为 [EditorWorkbenchProbe](../../app/src/test/java/org/panelweft/app/EditorWorkbenchProbe.java)、[EditorImportProbe](../../app/src/test/java/org/panelweft/app/EditorImportProbe.java)、[DependencyFinishProbe](../../app/src/test/java/org/panelweft/app/DependencyFinishProbe.java)、[LauncherFinishProbe](../../app/src/test/java/org/panelweft/app/LauncherFinishProbe.java) 和 [LauncherRecoveryProbe](../../app/src/test/java/org/panelweft/app/LauncherRecoveryProbe.java)。原工作台、生命周期、布局、计划两种模式、证据、图谱、交互和版本探针继续执行。候选回归沿用测试参与方。

### 构建及运行

```sh
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
```

使用 JDK 21 和本机已有的 Maven Wrapper 3.9.11 缓存。Surefire 共 **540** 项，失败 0，错误 0，跳过 0。core-api 12、persistence 12、test-support 25、core 77、ui-common 11、asset-editor 209、generation 3、app 191。FrozenContractTest、ModuleBoundaryTest、EditorRoutesTest 通过。启动检查和 14 次桌面探针另计。命令、屏幕实测与逐项输出见[运行记录](ui-01-integration/verification.txt)。

迭代时发现整书保存终态与确认交付混用，现已区分两者并保留确认失败时的离开保护。修正欢迎探针在列表刷新时读取空标签的时序。原生命周期探针将 LIBRARY 当作未接入模块，现额外断言恢复唯一真实资产库，另用 GENERATE 检查跳过，仍要求三项失效记录全部跳过。旧 RedesignProbe 的默认大屏断言在本机不满足，使用仓库已有 compactScreen 模式覆盖小屏，原生大屏另列为未运行。

## 双主题与截图

| 逻辑尺寸 | 浅色 | 深色 | 核对范围 |
| --- | --- | --- | --- |
| 865 × 592 | PASS | PASS | 真实 Scene。设定、原文、图片和手修入口，图谱 517 × 439、默认 85%，路径和菜单可达 |
| 1024 × 768 | PASS | PASS | 真实 Scene。欢迎、设定、整书、图谱，默认 85% |
| 1280 × 800 | PASS | PASS | 真实 Scene。双主题主要路径、历史、预览、依赖、面板和关闭保护 |
| 1440 × 900 | PASS 根布局 | PASS 根布局 | 原生窗口 NOT RUN。请求后实际 Scene 为 1440 × 823，另将正在显示的根节点临时排到目标尺寸，再恢复原布局 |

工作台使用公共主题、思源黑体和图标。编辑区优先留给正文，次要元数据可收起。窄面板收紧按钮，优先保留保存和新建导入。图谱默认不低于 85%，主动适应与手动缩小可突破，中心标识、选中、历史、停用及影响分开显示。箭头表示来源用于制作成稿，追溯详情逐跳写明谁引用了谁。路径详情按内容定高，可拖动、折叠和滚动。无来源、无使用、筛选空、待核实和查询失败分别呈现。欢迎窗口重名优先显示有效父目录，核实成功后可明确确认并打开，错误提示只保留当次问题。

[下载 152 张原始 PNG](ui-01-integration/PanelWeft-UI01-A-screenshots.zip) · 10.34 MiB。浅色、深色各 76 张。实窗内容区 132 张、对话框 8 张、弹出菜单 2 张、挂载根布局 10 张。未混入独立控件截图。包内 README 按文件标示尺寸和探针，未包含数据库、临时目录内容或用户项目。以下为原图选览。

| 分类 | 数量 | 预览 |
| --- | ---: | --- |
| 欢迎与项目 | 32 | [同名项目](ui-01-integration/light-duplicates.png) · [创建结果](ui-01-integration/dark-recovery-results.png) |
| 资产与设定 | 20 | [窄窗设定](ui-01-integration/dark-editor-865.png) · [保存后继续输入](ui-01-integration/light-saved-new-input.png) |
| 原文与章节 | 14 | [窄窗章节调整](ui-01-integration/light-novel-reorder-865.png) |
| 图片与画格 | 26 | [受控预览](ui-01-integration/dark-image-preview-865.png) · [画格版本](ui-01-integration/light-frame-versions-1280.png) |
| 依赖图与追溯 | 24 | [85% 缩放](ui-01-integration/light-dependency-865.png) · [间接使用路径](ui-01-integration/dark-indirect-path-865.png) |
| 关闭与恢复 | 16 | [离开保护](ui-01-integration/light-close.png) · [新输入改绑](ui-01-integration/dark-rebound.png) |
| 工作台与计划 | 20 | [变更面板](ui-01-integration/light-changes.png) |

![窄窗角色编辑，未保存修改和保存按钮](ui-01-integration/dark-editor-865.png)

![潮信的下游使用和分析中心](ui-01-integration/light-dependency-865.png)

![追溯所选资产的直接和间接关系](ui-01-integration/dark-indirect-path-865.png)

## 结论与责任

| 判定 | 范围及后续负责人 |
| --- | --- |
| PASS | 本轮 540 项自动化、正式 JAR smoke、14 次 JavaFX 探针和上表列明的 A～G 路径。实窗探针覆盖主要交互，截图按样本复查 |
| FAIL | 最终复测无未解决失败。首轮问题及修订见构建记录 |
| BLOCKED | B 的生产提供者尚未接入该工作台。B 负责真实生成、候选、排版、输出和任务核对，组长待三方同版后验收整链 |
| NOT RUN | 原生 1440 × 900 和更大屏幕、Windows/Linux 桌面与多档 DPI、原生选择器内部交互、Finder 最终选择、全量人工鼠标键盘走查、安装包、付费模型。组长负责安排真机、平台与正式发布复验 |
| DEFERRED | A 的自动分章、剧本、分镜与计划手改步骤交接留给后续阶段。组长另排 UI-02 版本对照与停用确认专项。PR #19 保留 Draft 等待人工验收 |
