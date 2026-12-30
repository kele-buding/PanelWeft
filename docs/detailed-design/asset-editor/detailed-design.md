# PanelWeft 模块 A 详细设计说明书

**模块**：Maven `asset-editor`（`org.panelweft.editor`）　**负责人**：模块 A 负责人（杨允喆）

**正式版本**　v1.1　**冻结日期**　2026-12-25　**原作者**　杨允喆　**统一定稿**　组长

**设计基线**　SRS v1.2、概要设计 v1.1、公共接口契约 v1.1、全组详细设计、测试与开发计划 v1.1。按[分阶段开发与验收任务书](../../development/development-acceptance-plan.md)执行，配套[测试与实现计划](verification-and-plan.md)。

**版本历史**　前两行为模块 A 的独立稿次，正式版采用全组统一编号。

| 日期 | 版本 | 说明 | 作者 |
| --- | --- | --- | --- |
| 2026-12-24 | 分册 v1.0 | 第一版详细设计，覆盖 F04、F05 全部 A 主责需求及公共契约调用、内部类、数据、算法、界面、线程和异常设计。未宣称实现或测试已通过。 | 模块 A 负责人 |
| 2026-12-24 | 分册 v1.1 | 按组长 PR #8 评审 A-D01～A-D09 修订：恢复正式 SRS/README 基线；明确计划步骤失效阻断、整书 N/M/B/C 章版关系、保存未决与回执改绑次序、初始化与项目交接、精确版本取图与引用用途、夹具能力分层、工时重排及已确定公共语义落实。 | 模块 A 负责人 |
| 2026-12-24 | 正式 v1.0 | A-R01～A-R03 统一保存判定及计划失败恢复，明确重确认去重与章版示例，配套检查 T35、T42～T45。 | 组长统一定稿 |
| 2026-12-25 | 正式 v1.1 | 依 PR #10 保留 P0 多选串行导入、全序调序与按脚本只读筛选，收敛选版和冲突交互，保护首存在途新分镜。保留 PR #9 历史版本。 | 组长统一定稿 |

> 本文只覆盖模块 A 的两项独立业务功能：F04 创作资产管理（A01、A04、A05、A09、A10）与 F05 小说改编编辑器（A02、A03、A06～A08、A11～A14）。Core 内部实现、公共基础设施、模块 B 的生成与排版、正式页面与导出不在本文范围内。所有接口名称、DTO、错误码和事件均以冻结的 `docs/design/public-interface-contract-v1.0.md` 为准；模块内部类型为拟创建实现类，编码时可调整内部实现，但不得改变公共契约、数据所有权和事务边界。

---

## 1. 引言

### 1.1 编写目的

本文把已确认的需求和冻结的公共接口转化为可以直接指导编码、单元测试和集成测试的模块 A 内部设计，说明：

- 模块 A 的包结构、组件职责、依赖方向和公共服务的构造器注入方式；
- F04、F05 各子功能的输入、输出、算法、处理流程、类设计、失败恢复和界面状态；
- A 不拥有正式资产、版本、引用、草稿、资源或回执的持久化；A 只维护界面编辑状态和短期查询/导入状态，正式数据全部通过 `core-api` 服务访问；
- 每项主责需求（A01～A14）到设计小节、公共接口编号 PI、测试编号的追踪；
- 线程、取消、迟到响应、会话切换、草稿与保存顺序、资源句柄和订阅释放的共享机制；
- 仍需实测的技术参数、风险与降级处置（已确定的公共接口/范围语义不再作为待确认项）。

预期读者为组长、模块 A 实现者与测试者，以及联调时的模块 B 负责人。

### 1.2 背景及负责人

PanelWeft 是本地单用户 JavaFX 桌面应用，每个项目窗口只持有一个项目会话，同一应用可同时打开不同项目，除外部 AI 调用外均可离线完成。组长负责 `core-api`、`core`、`persistence`、`ui-common`、`app`、公共 `test-support` 及 F01～F03；模块 A 负责人负责 `asset-editor`（`org.panelweft.editor`）的 F04 创作资产管理和 F05 小说改编编辑器；模块 B 负责人负责 `generation` 的 F06、F07。

A 提供资产管理、编辑器及其导航和工具贡献，项目窗口与所有标签由 app 统一装配。A 通过构造器注入公共接口，按需调用 `ProjectService`、`AssetQueryService`、`AssetCommandService`、`StructureService`、`DraftService`、`ResourceService`、`DependencyService`、`UpdatePlanService`、`TaskManager`、`EventBus` 和 `Workbench`，不依赖 `generation`、`core` 实现、`persistence` 或模块 B 的任何类。

> **UI-01B 联合装配说明**　以[工作台设计规范](../../design/ui-guidelines.md)和 §4.5 为准。本分册保留原稿的 `ProjectsTab`、项目入口控制器、切换流程和线框，供独立分支联调时核对。联合装配由 app 的欢迎窗口和文件菜单承接新建、最近项目、打开及创建回执核对。打开另一项目会建立独立窗口，已打开的同一项目直接聚焦。A 的项目入口交互与校验可由 app 复用，不再另挂一级“项目”或注册第二个 `PROJECTS`。项目锁、会话交接和草稿保护沿用公共服务。

### 1.3 术语

| 术语 | 本文字义 |
| --- | --- |
| 正式资产/版本 | Core 登记并分配 `AssetId`、`VersionId` 的持久对象；当前版由 `Summary.current`/`Current` 表示，实际用版由具体 `Ref` 指向 |
| Ref | 由 `AssetId` 与 `VersionId` 组成的确切版本定位；A 不自行生成、不按名称或“最新”代替 |
| 编辑状态/草稿 | A 内存中的编辑状态（`EditState`）与经 `DraftService` 持久化的最近成功完整草稿（`Draft`）是两层；草稿不增正式版本、不触发影响分析 |
| `DraftId`/编辑次序 | 每个编辑对象一个稳定 `DraftId`；文本、字段、引用、顺序、撤销、重做等每次编辑递增 `sequence`，以 `DraftMark(draft, sequence)` 冻结提交 |
| 原稿/基准 | 编辑开始时读取的正式版本 `base Ref`；`baseLinkRevision` 同时冻结当时 `Detail.linkRevision` |
| CHECK/UNKNOWN | `Status.CHECK` 为需用户核对的未执行结果（重名、版本/结构冲突）；`Status.UNKNOWN` 缺终态证据，必须按原 `OpKey` 核对，不得重提 |
| `PreparedImage` | `ResourceService.prepare` 的本次准备结果，含 `PreparationId`、`ImageInfo`、`extensionMismatch`；不同准备号可共享同一 `ResourceId` |
| 按脚本筛选 | 在项目全序中只读显示关联所选脚本确切版的已存分镜。清除筛选后才能在全序内调整顺序 |
| `P0`/`P1`/`P2` | SRS 交付优先级；A 主责中 A13、A14 及 A02 的离线自动分章为 P1；筛选调序、复杂筛选、并行导入和高级批次管理为 P2 |

### 1.4 参考资料

| 资料 | 路径 | 用途 |
| --- | --- | --- |
| SRS v1.2 | [正式需求](../../../02-小组文档资料/01%20需求/PanelWeft_软件需求规格说明书.docx) | 功能、质量要求、数据项、优先级、T 场景 |
| 概要设计 v1.1 | [概要设计](../../software-architecture-design-v1.0.md) | 模块边界、技术栈、数据所有权、事务、UI、运行机制 |
| 公共接口契约 v1.1 | [接口契约](../../design/public-interface-contract-v1.0.md) | 确切 Java 签名、结果语义、时序、§11.1 测试替身、§11.3 分章六例 |
| 公共接口需求清单 | `docs/design-preparation/public-interface-requirements.md` | PI-01～PI-35、R1～R9 与勘误追踪 |
| 组长详细设计分册 v1.1 | [核心设计](../core/detailed-design.md) | F01～F03、持久化/恢复、工作台与测试设施；§3.1.6 章版基准、§3.3 计划步骤、§4.6 草稿保存交错、§4.7 解码预算、§6.1 会话交接 |
| 组长测试与实现计划 v1.1 | [核心计划](../core/verification-and-plan.md) | J19～J24、11 天任务与联调安排、DecodeBudget 验证口径 |
| 模块 A 设计准备报告 | `docs/design-preparation/module-a/module-preparation.md`、`interface-requirements.md`、`technical-research.md` | 交互准备、候选技术方案和小探针结论（仅作参考，冲突时以正式基线为准） |
| 课程详细设计模板 | `docs/提交包模板.rar` 内 `ETC_01_详细设计说明书.doc`、`项目评审基本要求.docx` | 十项栏目和图表/算法/类/界面要求 |
| 详细设计阶段任务书 | 原作者持有的课程分工材料，仓库内执行依据见[全组索引](../README.md) | 分工边界、交付文件、验收标准 |

---

## 2. 程序系统结构

### 2.1 模块边界及内部包结构

`asset-editor` 的编译依赖为 `core-api`、`ui-common`（主代码）；`test-support`（仅 test）。按概要设计 §3.1，A **没有专属持久化表**，因此不依赖 `persistence`；若后续确需少量界面偏好，也只能保存非业务、非项目内容，并需组长批准后再决定是否引入 `persistence` 或 Java Preferences。首版不落盘任何 A 专属业务数据。

模块边界如下：

| 范围 | A 负责 | A 不负责 |
| --- | --- | --- |
| 项目入口 | 项目列表、新建与打开的交互校验和核对逻辑，联合装配时交给 app 的统一入口复用 | 项目持久化、目录初始化、独占锁、会话交接、跨重启恢复协调器（app/Core） |
| 创作资产 | 设定字段、参考图选版与预览、图片批量导入、外部手修稿追加、项目资产浏览检索 | 分配资产/版本/资源 ID、写入资源文件、保存引用/问题/历史（Core） |
| 小说改编 | 原文 TXT 严格读取、单章 P0 与离线分章 P1 预览、章节增删改序、脚本/分镜编辑、具体版引用、全序调序与只读筛选、草稿/保存、P1 撤销/复制/移除 | 正式版本和章节组合的存储、引用校验/环路检测/影响分析/问题复核（Core）、页面与导出（B） |
| 工作台 | 提供 `LIBRARY`、`EDIT` 的 `TabProvider`、资产库导航与工具面板贡献 | 主窗口、全局菜单栏、全局服务定位器、标签路由外壳（app/`ui-common`） |

内部包结构（拟创建，包内可见类可按需要合并，但不得跨包反向依赖）：

```text
org.panelweft.editor
├── app/          AssetEditorModule、EditorServices、EditorContributions、NewDraftIntentCache
├── runtime/      UiScheduler、JavaFxScheduler、RequestToken、PendingRecoveryCoordinator、
│                 EditorEventRouter、EditorJobTracker、PreviewLoader
├── model/        纯 Java 编辑/视图状态：AssetListState、AssetDetailState、
│                 SettingsEditState、ReferenceSlot、NovelEditState、ChapterDraft、
│                 ScriptEditState、ShotEditState、ShotOrderSnapshot、ShotFilterMatch、
│                 ImportBatchState、ImportItemState、HandEditState、DraftState、
│                 SaveAttempt、PendingCheck、UndoStack、UndoCommand、LeaveConsent
├── service/      用例控制器：ProjectEntryController、AssetBrowserController、
│                 AssetSearchModel、SettingsEditorController、ReferencePickerController、
│                 ImageImportController、HandEditController、TxtImportController、
│                 Utf8TxtReader、ChapterSplitPlanner、NovelEditorController、
│                 ScriptEditorController、ShotEditorController、ShotFilterMatcher、
│                 ShotOrderPlanner、ShotCopyRemoveController、DraftCoordinator、
│                 SaveCoordinator、EditUndoController、PlanStepHandoff
├── ui/           ProjectsTab、LibraryTab、EditTab、各子面板与内嵌对话框：
│                 ProjectListPane、CreateProjectPane、AssetBrowserPane、AssetDetailPane、
│                 SettingsEditorPane、ReferencePickerPane、ImageImportPane、HandEditPane、
│                 NovelImportPane、NovelEditorPane、ScriptEditorPane、ShotEditorPane、
│                 SaveStatusBar、DraftRecoveryPane、ConflictPane、PendingRecoveryPane
└── ui/contribution/ ProjectNavigation、LibraryNavigation、ProjectToolPaneProvider、
                  LibraryToolPaneProvider、EditorTabProvider、EditorDialogs
```

依赖方向：

```mermaid
flowchart TB
    UI["editor.ui / ui.contribution"] --> SVC["editor.service"]
    UI --> RT["editor.runtime"]
    SVC --> MODEL["editor.model"]
    SVC --> RT
    SVC --> API["core-api 公共接口与 DTO"]
    UI --> UIC["ui-common 工作台契约与 JavaFX"]
    UI --> API
    RT --> API
    APP["editor.app 装配入口"] --> UI
    APP --> SVC
    APP --> API
    MODEL --> API
```

- 包依赖单向：`ui` 只能通过 `service` 控制器和 `model` 不可变视图状态操作，不直接向 `core-api` 发写命令；`service` 不引用 `javafx.scene.Node`，只通过 `UiScheduler` 回到界面线程；`model` 不持有 JavaFX 控件。
- 不使用静态单例、ServiceLoader、全局 `ServiceLocator` 或模块级静态可变业务状态。`AssetEditorModule` 是被 app 构造的装配入口，所有服务经 `EditorServices` 构造参数传入，再经构造器传给各控制器。
- `EditorTabProvider` 只创建标签页；标签页关闭时释放其控制器、订阅、句柄、定时器和本地作业等待，不触发保存或写操作。

### 2.2 组件结构、依赖、公共服务注入

**装配入口与贡献（原模块包，联合装配适配见 §4.5）**

```mermaid
flowchart LR
    APP["app 启动装配"] --> MOD["AssetEditorModule"]
    MOD --> CONTRIB["EditorContributions"]
    CONTRIB --> NAV["NavigationContribution ×2"]
    CONTRIB --> PANE["ToolPaneProvider ×2"]
    CONTRIB --> TABS["EditorTabProvider"]
    APP --> REG["Workbench.register"]
    REG --> NAV
    REG --> PANE
    REG --> TABS
    TABS --> PT["ProjectsTab: PROJECTS"]
    TABS --> LT["LibraryTab: LIBRARY"]
    TABS --> ET["EditTab: EDIT"]
    PT --> PC["ProjectEntryController"]
    LT --> BC["AssetBrowserController"]
    LT --> IC["ImageImportController / HandEditController"]
    ET --> EC["Settings/Script/Shot/NovelEditorController"]
    ET --> DC["DraftCoordinator / SaveCoordinator"]
```

`AssetEditorModule` 对外只暴露：

```java
// asset-editor | org.panelweft.editor.app
public record EditorServices(
    ProjectService projects,
    AssetQueryService queries,
    AssetCommandService commands,
    StructureService structures,
    DraftService drafts,
    ResourceService resources,
    DependencyService dependencies,
    UpdatePlanService plans,
    TaskManager tasks,
    EventBus events
) {}

public final class AssetEditorModule {
    public AssetEditorModule(EditorServices services, Workbench workbench) {}
    public EditorContributions contributions() {}
    public void dispose() {}
}

public record EditorContributions(
    List<NavigationContribution> navigation,
    List<ToolPaneProvider> toolPanes,
    List<TabProvider> tabs
) {}
```

每个项目窗口由 app 构造公共服务及工作台，注入 `AssetEditorModule`，在 `EvidenceViews.install` 中适配各模块贡献并统一调用一次 `Workbench.register`，然后显示窗口。`EditorServices` 仅是用构造参数打包的服务引用，不是服务定位器；各控制器构造函数仍显式列出自己实际使用的接口。A 不接收 `GenerationPort`、`CandidateService`、`CredentialStore`、`PlatformService`、`ProjectStorage`、`ProjectTransactions`、`CoreParticipant` 或任何 Core/B 内部仓储。

**主要控制器与公共服务对应表**

| 控制器/组件 | 构造注入的公共服务 | 额外依赖 | 主要职责 |
| --- | --- | --- | --- |
| `ProjectEntryController` | `ProjectService` | `UiScheduler`、`Workbench` | 项目列表、新建、打开/切换、创建未知核对、提交前校验 |
| `AssetBrowserController` / `AssetSearchModel` | `AssetQueryService` | `UiScheduler`、`Workbench` | 分类/名称检索、分页、摘要/详情/版本、迟到丢弃 |
| `ReferencePickerController` | `AssetQueryService`、`StructureService`、`ResourceService` | `UiScheduler`、`PreviewLoader` | 选取设定引用、图片参考图、脚本原文/章节、具体版本 |
| `SettingsEditorController` | `AssetCommandService`、`AssetQueryService` | `DraftCoordinator` | 角色/场景/道具设定、参考图关联、重名确认、保存 |
| `ImageImportController` | `ResourceService`、`AssetCommandService`、`ProjectService` | `TaskManager`、`EventBus`、`UiScheduler` | 后台多选串行导入、逐项准备/提交/结果/取消/未决核对 |
| `HandEditController` | `ResourceService`、`AssetCommandService`、`AssetQueryService`、`DraftService` | `SaveCoordinator`、`PreviewLoader` | 外部手修稿准备、基准选择、冲突、回执核对、准备释放 |
| `TxtImportController` / `Utf8TxtReader` / `ChapterSplitPlanner` | `StructureService`、`ProjectService` | `TaskManager`、`UiScheduler` | 严格 UTF-8 读取、单章 P0、离线分章 P1 预览与调整、导入提交 |
| `NovelEditorController` | `StructureService`、`AssetQueryService` | `SaveCoordinator`、`EditUndoController` | 章节增删改序、正文校对、NovelEdit 提交、绑定改绑 |
| `ScriptEditorController` | `AssetQueryService`、`AssetCommandService` | `ReferencePickerController`、`SaveCoordinator` | 剧情/动作/对白、原文出处、引用、保存 |
| `ShotEditorController` / `ShotFilterMatcher` / `ShotOrderPlanner` | `StructureService`、`AssetQueryService`、`AssetCommandService`、`DependencyService` | `TaskManager`、`SaveCoordinator`、`EditUndoController` | 分镜正文/引用、全序读取、只读筛选、全序调序、P1 复制/移除、保存 |
| `DraftCoordinator` | `DraftService` | `UiScheduler` | `DraftId`/次序/自动暂存/恢复/清理/迟到回执 |
| `SaveCoordinator` | `AssetCommandService`（或由具体控制器传入动作执行器）、`ProjectService` | `UiScheduler` | 正式保存快照、CHECK/FAILED/UNKNOWN/回执、绑定改绑、未知核对 |
| `EditorEventRouter` | `EventBus` | `UiScheduler` | 订阅/去重/按需重读/注销；不发布业务事实 |
| `PreviewLoader` | `ResourceService` | `TaskManager`、`UiScheduler` | 缩略图/大图按需读取、句柄关闭、失败上报、缓存上限 |
| `PendingRecoveryCoordinator` | `ProjectService`、`AssetCommandService` | 具体动作定位回调、`UiScheduler` | 重开/激活时用 `pending` 发现未交付项、查询原结果、交付后 `acknowledge` |
| `PlanStepHandoff` | `UpdatePlanService` | `UiScheduler` | 计划步骤进入手工编辑时读取/复验计划、步骤、目标与前置；落实 STARTED/READY_TO_ACCEPT 反馈、失效阻断与 `Write.step`，不实现计划视图 |

**A 使用的公共 API（按契约精确签名）**

- 项目：`ProjectService.recent()`、`create(CreateProject)`、`open(Session previous, ProjectId target, Path directory)`、`current()`、`pending(Optional<Session>)`、`creation(OpKey)`、`acknowledge(Optional<Session>, OpKey, Status)`、`close(Session)`（`close` 由 app 协调，A 不主动调用；A 只在 `ProjectService.open` 失败时保持原上下文）。
- 查询：`AssetQueryService.search(Window, Filter)`、`summary(Query, AssetId)`、`detail(Query, Ref)`、`versions(Window, AssetId, Purpose)`；`StructureService.chapters(Query, Ref novel)`、`order(Query, OrderKind)`。
- 编辑提交：`AssetCommandService.save(Write, AssetEdit)`、`importImage(Write, ImportImage)`、`receipt(Query, OpKey)`；`StructureService.saveNovel(Write, NovelEdit)`、`saveShots(Write, ShotOrder)`。
- 草稿：`DraftService.list(Window, AssetId)`（`asset` 传 `null` 表示含未建稿，按已确认公共语义）、`read(Query, DraftId)`、`put(Session, DraftMark, Edit)`、`discard(Session, DraftMark through)`。
- 资源：`ResourceService.prepare(Session, Path)`、`inspect(Query, ResourceId)`、`acquire(Query, ReadImage)`、`release(Session, PreparationId)`、`ImageHandle.info()/stream()/close()`；A 不使用 `releaseExport/freezeExport`（属 B 导出）。
- 依赖：`DependencyService.usage(Query, AssetId)`（P1 移除分镜前查询引用方）；A 不调用 `correct/review/recheck`（Core 视图负责）。
- 计划（手工步骤交接）：`UpdatePlanService.get(Query, UUID plan)`、`feedback(Write, Feedback)`；A 只支持从 `Location.plan/step` 进入的手工步骤上下文，不创建/管理计划。计划上下文失效时阻断正式保存，只有用户明确退出上下文后才转为普通编辑（§4.6）。
- 任务/事件/工作台：`TaskManager.submit/jobs/cancel`、`Job.completion()`、`JobControl.report/cancellationRequested()`；`EventBus.subscribe(Optional<Session>, Set<Topic>, Consumer<Event>)`/`Subscription.close()`；`Workbench.register/open/prepareLeave/confirm/notifyUser/showJob`；`WorkspaceTab` 全部方法；`Location`、`View`、`Leave`、`TabAction`。

A **不调用**：`CandidateService`、`GenerationPort`、`CredentialStore`、`PlatformService`、`VersionService.switchTo/restore/setActive/compare`、`UpdatePlanService.preview/create/list`、`AssetQueryService.freezeExport`、`ResourceService.releaseExport`、`ProjectStorage/ProjectTransactions`、`CoreParticipant/CandidateParticipant`。这些均由组长或模块 B 负责。

**公共依赖注入规则**

1. `AssetEditorModule` 构造时校验注入引用非空；不缓存到任何静态字段。
2. 每个标签页在 `create(Location)` 时从注入的服务构造自己的控制器；同一会话的多个标签页各自持有状态与订阅，不共享可变 UI 状态；通过 Core 查询保持一致。
3. 对话框/子面板由所属标签页创建，用 `Workbench.confirm` 做用户确认，用 `Workbench.notifyUser/showJob` 显示安全消息和进度；不创建独立 `Stage` 主窗口或全局菜单。
4. 测试通过构造器注入 `InMemoryContractFixture` 的接口和测试用 `UiScheduler`（直接在当前线程执行或可手动推进），无需 JavaFX 运行时即可测控制器/状态机；UI 测试通过真实 `Workbench` 注册。

### 2.3 需求追踪表及共享组件

**需求追踪总表（A 全部 14 条主责需求）**

| 需求编号 | 优先级 | 功能 | 设计小节/主要类 | PI 编号（或内部实现） | 对应测试编号（设计，未执行） |
| --- | --- | --- | --- | --- | --- |
| SRS-A01 创建与切换项目 | P0 | F04 | §3.1.6、§3.1.7、§3.1.8、§4.4；`ProjectEntryController`、`ProjectListPane`、`LeaveCoordinator` | PI-01、02、32、34 | A-DD-T01、T02、T03、T38、T40 |
| SRS-A04 建立与修订设定档案 | P0 | F04 | §3.1.4～3.1.10；`SettingsEditorController`、`SettingsEditState` | PI-04、06、08、13、14 | A-DD-T06、T34、T35、T36 |
| SRS-A05 关联与预览参考图 | P0 | F04 | §3.1.6、§3.1.8、§3.1.10；`ReferencePickerController`、`PreviewLoader` | PI-04、05、08、13 | A-DD-T07、T08、T17 |
| SRS-A09 串行批量导入图片与外部手修稿 | P0 | F04 | §3.1.6、§3.1.7、§3.1.8；`ImageImportController`、`HandEditController` | PI-05～09、12～14、33 | A-DD-T09～T16、T36、T39 |
| SRS-A10 浏览与查找项目资产 | P0 | F04 | §3.1.4～3.1.10；`AssetBrowserController`、`AssetSearchModel` | PI-03、04、05、32、34 | A-DD-T04、T05、T17、T40 |
| SRS-A02 导入小说原文 | P0（分章 P1） | F05 | §3.2.6～3.2.10；`TxtImportController`、`Utf8TxtReader`、`ChapterSplitPlanner`、`NovelImportPane` | PI-05、06、07、10、33 | A-DD-T18～T24 |
| SRS-A03 编辑原文与组织章节 | P0 | F05 | §3.2.6～3.2.10；`NovelEditorController`、`NovelEditState`、`ChapterDraft` | PI-08、10、13、14、32 | A-DD-T25、T33～T35、T37、T38、T44、T45 |
| SRS-A06 编写脚本并标明出处 | P0 | F05 | §3.2.4～3.2.10；`ScriptEditorController`、`ScriptEditState` | PI-04、06、08、13、14、17 | A-DD-T26、T33～T35 |
| SRS-A07 编辑分镜与调整全序、筛选只读 | P0 | F05 | §3.2.6～3.2.10；`ShotEditorController`、`ShotOrderPlanner`、`ShotFilterMatcher` | PI-04、08、11、13、14、34 | A-DD-T27～T29、T33～T35 |
| SRS-A08 选取具体版本作为引用 | P0 | F05 | §3.2.4、§3.2.6、§3.2.8；`ReferencePickerController`、`LinkMapper` | PI-04、08、17（Core 校验） | A-DD-T26、T27、T35 |
| SRS-A11 暂存草稿与离开保护 | P0 | F05 | §3.2.6、§3.2.8、§4.2、§4.4；`DraftCoordinator`、`SaveCoordinator`、`LeaveCoordinator` | PI-08、09、13、14、21、32 | A-DD-T33、T34、T37、T38、T39、T42、T43 |
| SRS-A12 校验并提交正式保存 | P0 | F05 | §3.2.6、§3.2.7、§3.2.8；`SaveCoordinator`、`SaveAttempt`、`PendingCheck`、`PlanStepHandoff` | PI-06、08、09、13、14、21、32 | A-DD-T33～T36、T38、T39、T42、T43 |
| SRS-A13 撤销与重做编辑操作 | P1 | F05 | §3.2.6、§3.2.8；`EditUndoController`、`UndoStack`、`UndoCommand` | 内部实现；正式保存仍走 PI-08、13 | A-DD-T32 |
| SRS-A14 分镜复制与安全移除 | P1 | F05 | §3.2.6、§3.2.8；`ShotCopyRemoveController`、`ShotOrderPlanner` | PI-11、18、08、09 | A-DD-T30、T31、T32 |

> P0/P1 边界：A02 的“整篇单章导入”与 A03 章节编辑为 P0；A02 条内的“离线自动分章”为 P1；A13、A14 为 P1。本设计不把 P1 列成 P0，也不引入 P2（自动章节拆并/智能分章、标签/通用替换、模型辅助等）。 P0 复用任务、保存、回执和草稿交付组件，A 负责冻结与改绑本模块业务快照。共用提示区只读对照当前稿与本地稿，保留逐项核对、用户明确重定、取消和确认放弃重载。高级冲突界面延期。未启用的增强功能不注册入口和快捷键，后文的 P1 算法、类与草图仅作扩展依据。

**非功能质量要求承接**

| 质量编号 | 本模块落实点 | 验证/测试 |
| --- | --- | --- |
| N01 完整保存 | 正式保存以冻结完整 `Edit`/`Write` 单次交给 Core；批量导入逐文件独立 `OperationId`/回执；重试同号同内容 | A-DD-T09～T16、T24、T25、T33～T36、T39 |
| N02 项目隔离 | 所有请求绑定 `Session`，回调复核 `Session`/`Query.request`；切换项目后旧标签关闭、旧响应丢弃；不落盘原文件路径作为正式数据 | A-DD-T01～T03、T40 |
| N03 恢复编辑 | 草稿经 `DraftService`，按 `DraftMark` 递增；重开只恢复最近成功暂存并标未保存；正式保存成功后才改写基准 | A-DD-T33、T34、T37、T39 |
| N04 离线操作 | 不调用网络或 B；外部手修稿、设定、脚本、分镜、原文编辑仅依赖 Core 本地接口 | 全部离线用例（无外部调用断言） |
| N05 外发保护 | A 不持有、不显示、不记录凭据；日志/错误只含标识和安全 `Problem.message` | 代码审查 + A-DD-T02、T09、T40 |
| N06 文件处理 | TXT 严格 UTF-8 解码；PNG/JPEG 由 `ResourceService.prepare` 按真实内容核对，拒绝伪装/截断；文本仅作纯数据 | A-DD-T08、T09、T15、T18、T23 |
| N07 可理解性 | 所有状态同时用文字（未保存/暂存/保存中/冲突/失败/待核对/草稿已恢复/只读/停用/失效）；放弃与解除可取消 | UI 用例 A-DD-T03、T06、T07、T31、T38、T41 |
| N08 界面响应 | 所有 I/O、解码、查询在后台或 Core 异步完成；FX 线程只更新控件；长任务有进度/取消/等待文字 | A-DD-T09、T10、T18、T41 |
| N09 容量边界 | 列表分页、缩略图按需、预览单活、多选串行提交、逐项错误隔离、资源不足保留成功项 | A-DD-T04、T09～T11、T17 |
| N10 兼容性 | 中文/空格路径只作 `Path` 传给 Core；文本/图像展示纯 JavaFX；不改写换行和原文 | A-DD-T18、T25、T09 |
| N11 记录核对 | 每次正式写按原操作号核对回执；结果只按 Core 返回展示；A 不伪造版本号/状态 | A-DD-T16、T36、T39、T15 |

**共享组件使用矩阵**

| 共享组件 | F04 使用 | F05 使用 | 说明 |
| --- | --- | --- | --- |
| `UiScheduler`/`RequestToken` | 项目切换、资产查询、预览 | 原文读取、保存、草稿 | 所有异步回调回 FX 线程前复核 token |
| `PreviewLoader` | 参考图、手修稿、素材预览 | 原文不涉及；分镜无图片预览（B 画格预览） | 句柄释放、迟到丢弃、失败上报 `inspect` |
| `DraftCoordinator` | 设定编辑、手修稿追加 | 原文/章节、脚本、分镜 | 统一 `DraftId`/次序/自动暂存/恢复/清理 |
| `SaveCoordinator` | 设定保存、图片导入、手修保存 | 原文整书、脚本、分镜保存 | 统一四态处理、CHECK/UNKNOWN、绑定改绑 |
| `PendingRecoveryCoordinator` | 批量导入、手修、设定 | 原文、脚本、分镜 | 重开经 `pending` 反查，不另存恢复清单 |
| `EditorEventRouter` | 资产状态/版本/问题刷新 | 版本/当前/引用/顺序刷新 | 只订阅并按需重读，不自动重做写命令 |
| `EditUndoController` | 设定字段/参考图选择（P1 范围内） | 文本、章序、分镜序、引用、未提交增删/复制 | 本地会话历史，保存后撤销只产生草稿 |
| `ReferencePickerController` | 参考图、素材版本 | 角色/场景/道具、脚本来源/章节、脚本版本 | 复用检索和版本选择，统一 SELECT/MANAGE 语义 |
| `PlanStepHandoff` | 手工更新步骤（设定/手修等） | 手工更新步骤（原文/脚本/分镜） | 仅 `Location.plan/step` 存在时启用；失效阻断正式保存，不静默转普通编辑 |

---

## 3. 功能模块设计说明

### 3.1 F04 创作资产管理

#### 3.1.1 模块编号

`asset-editor · F04 创作资产管理`，主责需求 A01、A04、A05、A09、A10；Maven 模块 `asset-editor`（`org.panelweft.editor`）。

#### 3.1.2 功能描述（范围与优先级）

F04 让创作者建立并切换相互隔离的项目，集中管理角色/场景/道具设定与参考图、批量导入图片素材/新画格、追加外部手修稿，并在当前项目内按类型和名称片段浏览、查找、预览资产。全部为 P0。

| 子功能 | 范围 | 不在本模块 |
| --- | --- | --- |
| 项目入口与资产浏览 | 项目列表/新建/打开/切换交互；单栏列表与共用详情区，按类型、名称片段检索、分页、加载/空/失败/迟到状态；当前版、版本总数、停用/失效/问题状态显示；同名项按 `AssetId` 区分 | 项目目录初始化/锁/迁移/会话交接（`ProjectService`/app）；Core 通用版本历史/对照视图（组长） |
| 设定档案及参考图 | 角色/场景/道具共用一份按类型切换字段的表单，新建与修订；名称非空、同类重名 CHECK 确认；描述字段；从项目图片资产中选具体版本作参考图、等比例预览、改选、解除（先可取消）；保存后仅影响本设定 | 资源文件复制/登记/版本号分配（Core）；停用资产界面（Core 视图） |
| 批量图片导入 | 选择多个本地 PNG/JPEG；固定一批一种新建类型（`IMAGE` 或 `FRAME`）；按选择顺序串行异步 `prepare`；真实格式与扩展名不符提示确认；逐文件名称/备注；每项独立 `OperationId`/回执；重名 CHECK 按项确认；四类结果（已完成/失败/未知/未开始）；部分失败保留成功项；取消未开始项；准备释放 | 外部手修稿追加（单列）；候选图登记/清理（B） |
| 外部手修稿登记 | 选择既有 `FRAME` 目标及其具体基准版；准备新原图；填写名称、可选来源备注/变更说明、可选实际引用；格式差异提示；冲突与回执核对；原稿与共享资源不被破坏 | 生成候选采纳（B/联合用例）；页面换图（B） |

**边界说明**：项目创建、持久化、会话交接由公共服务协调；A 负责入口和交互。资产来源（`Origin`）由 Core 自动记录；来源备注与变更说明均可选，A 不把它们作为强制导入条件。A 不自行分配正式资产、版本、资源 ID；不建立第二套资产库、版本表或资源目录。

#### 3.1.3 与本模块相关的代码表和表

A **没有自有数据库代码表**，也不直接访问任何 Core 表或资源文件。下表列出 A 读取或通过服务提交的数据及其所有权；“本模块操作”只通过公共接口。

**表 F04-1　与本模块相关的数据及访问边界**

| 名称（逻辑对象） | 所有者/存储 | 主要字段/键/约束（逻辑） | 本模块操作 |
| --- | --- | --- | --- |
| 项目 `ProjectInfo`（D01） | Core/app，项目索引与项目库 | `ProjectId` 主键、非空名称（可同名）、简介可空、目录、可读写观察值 | 读取：`recent/current`；提交：`CreateProject`；打开：`open`；不直接写表 |
| 资产摘要/版本/详情（D02/D03/D07/D08） | Core 项目 SQLite + 资源目录 | `AssetId`、`Kind`、名称、`active`、`current Ref`、版本号/总数、`Access`、`Ability`、`problems`；`AssetVersion` 唯一 `(asset_id, version_no)`；`Link` 具体输入版本/用途/位置 | 读取：`search/summary/detail/versions/chapters`；提交：`save/importImage/saveNovel/saveShots`（经服务）；不直接写表 |
| 资产内容 | Core 版本快照 | 设定/脚本/分镜 `TextContent(text,action,dialogue)`；图片 `ImageContent(resource)`；原文 `NovelContent`；布局 `PageLayout`（A 不写） | 读取：`detail`；经保存提交新内容 |
| 引用与更正 `Link/Correction`（D08） | Core | `input Ref`、`use`、稳定 `position`、可选 `note`、成对 `sourceNovel/chapterIndex` | 随 `save/saveNovel/saveShots` 提交完整集合；只读 `detail.original/effective/corrections`；不直接调用 `correct` |
| 草稿（D06） | Core 项目库；A 只读服务 | `DraftId` 键、`sequence`、`kind`、`base`、`savedAt`、完整 `Edit` 快照；自动暂存无长期回执，不增版本 | `put/list/read/discard`；A 内存持有当前编辑状态，不复制存储 |
| 资源与准备（PI-05） | Core 资源目录 + 登记表 | `ResourceId`、真实格式、宽高、`Access`、项目相对路径；每次 `prepare` 独立 `PreparationId`、会话、资源、状态 | `prepare/inspect/acquire/release`；只读流；不直接读写资源文件 |
| 正式回执与未决索引（PI-09/14） | Core/app | `OpKey(project,action,OperationId)` 唯一；`Receipt` 绑定 `Binding(local,saved,versionNumber)`、`objects`、`changed` 等；`PendingOperation` 定位 | `receipt/pending/acknowledge/creation`；A 不存恢复清单、不自行写回执 |
| 依赖使用信息（PI-18，P1） | Core | `Usage(asset,revision,users)`、`Edge` | 只在 A14 移除分镜前只读 `usage`；F04 仅显示摘要问题集合 |

**表 F04-2　DTO、编辑状态、持久状态与文件区分**

| 类别 | 内容 | 来源/生命周期 | 约束 |
| --- | --- | --- | --- |
| 公共 DTO | `ProjectInfo/CreateProject/Context`、`Filter/Window/Batch<Summary>`、`Detail/VersionInfo`、`PreparedImage/ImageInfo/PreparedImage`、`Write/Receipt/Lookup`、`AssetEdit/ImportImage/ShotMember/ShotOrder`、`Event` 等 | `core-api`，创建后不可变 | A 不修改字段、不复制成第二套持久模型；只构造合法请求 |
| 编辑状态 | `SettingsEditState`、`HandEditState`、`ImportBatchState/ImportItemState`、`DraftState`、`SaveAttempt`、`PendingCheck`、`AssetListState` 等 | 仅在 A 内存，标签页关闭/会话切换即释放 | 不写入项目目录；不保存凭据/原文件副本；保存/暂存只传 Core 请求 |
| 持久状态 | 正式资产/版本/引用/草稿/资源/回执/未决索引 | 由 Core/app 持久化 | A 不建表、不 SQL、不直接依赖 `persistence` |
| 文件 | 用户选择的 TXT/PNG/JPEG 只作为 `ResourceService.prepare` 或严格读取的授权输入路径；Core 将图片复制入受管资源目录 | 输入路径临时；资源身份 `ResourceId` 长期；A 不写项目目录 | 不保存原始路径作为正式作品数据；预览只在内存/JavaFX 图像对象中 |
| A 专属持久数据 | 无。首版不建表、不写本地文件、不使用 Java Preferences 保存业务正文或草稿 | — | 若后续需要列宽等纯 UI 偏好，须组长批准并只存非敏感界面值 |

**事务归属**：A 不开启数据库事务，也不实现跨服务事务。项目创建/打开、正式保存（含版本、内容、引用、资源消费、影响与回执）、逐项导入、草稿 `put/discard` 均由 Core/app 在项目写入器事务内原子完成；A 只在收到终态 `Result` 后更新内存编辑状态和界面，不把多个服务调用拼成 A 侧事务。联合采纳/清理及页面/导出事务属组长与模块 B，A 不参与。

**表 F04-3　本地关键状态字段**

| 状态类 | 主要字段 | 约束/生命周期 |
| --- | --- | --- |
| `AssetListState` | `Session session`；`Query currentQuery`；`Filter filter`；`long revision`；`Integer nextOffset`；`List<Summary> items`；`LoadPhase phase`（IDLE/LOADING/LOADED/EMPTY/FAILED）；`Problem lastProblem`；`boolean loadingMore` | `session` 与 `currentQuery` 不可变；items 只追加/替换，不修改 DTO；关闭或会话失效丢弃 |
| `AssetDetailState` | `AssetId asset`；`Ref shownRef`；`Detail detail`；`List<VersionInfo> versions`；`LoadPhase phase`；`Problem lastProblem` | 只展示精确 `shownRef`；当前版切换由 Core 结果刷新，不拿当前版冒充历史版 |
| `SettingsEditState` | `DraftId draftId`；`long sequence`；`Kind kind`（仅 CHARACTER/SCENE/PROP）；`Ref base`；`Long baseLinkRevision`；`String name/description`；`List<ReferenceSlot> references`；`String sourceNote/changeNote`；`SaveStatus` | `kind` 创建后不可改；`ReferenceSlot` 有稳定 `position` 和 `Ref`；`base/baseLinkRevision` 成对 |
| `ReferenceSlot` | `String position`（如 `ref-1`）；`Ref ref`；`String displayName`；`long versionNumber`；`Access access`；`boolean removalPending` | position 在同一版本内稳定且不复用；解除先置 `removalPending` 可撤销，保存才提交 |
| `ImportBatchState` | `UUID batchId`；`Kind kind`（仅 IMAGE/FRAME）；`List<ImportItemState> items`；`int nextIndex`；`boolean cancelRequested`；`Job<?> job`；`Session session` | 一批固定一种类型；一个 batch 一个 `UUID`；仅一项执行中，每项独立操作号/准备/结果；即使图片相同也分别判定，不以 `DraftId`/编辑草稿表示 |
| `ImportItemState` | `UUID rowKey`（仅本地行标识，不发送 Core）；`Path sourceFile`；`String name/sourceNote/changeNote`；`ItemPhase`（WAITING/PREPARING/READY/WAITING_FORMAT/SUBMITTING/SUCCESS/FAILED/UNKNOWN/NEEDS_CONFIRM/CANCELLED）；`PreparedImage prepared`；`boolean formatConfirmed`；`Evidence pendingConfirm`；`OperationId currentOp`；`OpKey currentKey`；`Receipt receipt`；`Problem problem`；`Ref savedRef` | 批量图片导入无需编辑草稿 `DraftMark`，`Write.submitted=null`；`currentOp/currentKey` 在 UNKNOWN 时保留；禁止换新号重提；恢复按原操作键、批次与资源定位，不依赖 `submitted.draft`；成功/失败/未知/未开始四类可见 |
| `HandEditState` | `DraftId draftId`；`long sequence`；`Ref targetFrame`；`Ref base`；`long baseLinkRevision`；`String name`；`String sourceNote/changeNote`；`List<Link> inputs`；`PreparedImage prepared`（或恢复/释放后为 null）；`boolean preparationReleased`；`String sourceDisplay`；`SaveStatus`；`PendingCheck pendingCheck` | `prepared` 非空且未释放时持有 `PreparationId`；暂存不消费有效准备，暂存确定成功后可释放该准备；无准备正式保存必须先以同一 `DraftMark` 成功暂存并由草稿保护资源；保存成功/放弃时释放；恢复草稿后可能无准备但由同一 `DraftId` 草稿保护资源 |

#### 3.1.4 输入信息

**项目入口与浏览**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 | 频度/介质 |
| --- | --- | --- | --- | --- |
| 新建项目名称 | `String` | 用户输入 | `strip()` 后非空；保留原大小写；允许同名项目；空白定位名称栏 | 按次，键盘 |
| 项目简介 | `String` | 用户输入 | 可空 | 按次 |
| 项目目录 | `Path` | 用户通过目录选择器授权 | 非空、可读/可写由 `ProjectService.create` 校验；A 不拼接内部目录；中文/空格路径原样传递 | 按次 |
| 打开目标 | `ProjectId`/`Path` | 最近列表或目录选择 | 最近项目带 `ProjectId`；首次发现可 `target=null` 仅给目录；打开前从 `ProjectService.current()`/活动上下文取得实际 `previous Session`（仅无活动项目时为空）；A 不自行创建会话、不预清旧页；同一实例并发切换由 app 报 `STATE_CONFLICT` | 按次 |
| 检索条件 | `Kind` 可空、`String fragment`、`Purpose`、`boolean includeDisabled` | 用户输入 | `fragment` 为纯文本，空/纯空白当取消名称过滤；不把输入当正则；`MANAGE` 默认 `includeDisabled=false`；分页 `limit` 用验证后的配置（默认 50，待测） | 每次条件变更/翻页 |
| 翻页游标 | `Window(query, offset, limit, revision)` | 本地状态 | 首批 `offset=0, revision=null`；后页沿用查询条件、同一 `Query.request` 和返回 `revision`，`offset=nextOffset`；末页 `nextOffset=null` | 按需 |
| 选中的资产/版本 | `AssetId`、`Ref` | 列表/历史引用/计划定位 | 必须属于当前 `Session.project()`；不跨项目；名称不用于定位 | 按次 |

**设定档案与参考图**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 设定类型 `kind` | `Character/Scene/Prop` 对应 `Kind.CHARACTER/SCENE/PROP` | 用户选择 | 新建固定，已有不可改；改类型须新建档案 |
| 名称 `name` | `String` | 用户输入 | `strip()` 后非空；保留原大小写；同项目同类完整同名由 Core 返回 `CHECK/DUPLICATE_NAME`，展示 matches 后可确认继续；名称空在本地阻止提交 |
| 描述 `description` | `String` | 用户输入 | 任意纯文本可空；以 `TextContent(description, "", "")` 提交，不执行其中的标记/脚本 |
| 参考图选择 | `List<ReferenceSlot>`，每项 `Ref`（`Kind.IMAGE` 的具体版本）+ 稳定 `position` | 参考图选择器 | 只选当前项目可用图片版本：`VersionInfo.ability.selectable()==true`；必须按所选 `Ref` 调用 `AssetQueryService.detail`，核实 `Detail.kind==IMAGE`、`Detail.info().content()==AVAILABLE`，从 `Detail.content()` 的 `ImageContent.resource()` 取真实资源号（`VersionInfo.content()` 是 `Access`，不能强转 `ImageContent`）；无效/坏图禁止新增；可改选/解除；解除先可取消；保存时提交完整集合，`Use.REFERENCE_IMAGE` |
| 编辑基准 | `Ref base`、`Long baseLinkRevision` | 打开/恢复时读取 | 已有资产成对必填；新建均为空；保存前复核仍是当前编辑基准；引用更正会改变 `linkRevision` |
| 备注 | `String sourceNote/changeNote` | 用户输入 | 可选；空白转 `null`；不强制填写 |

**批量图片导入**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 导入模式 | `IMAGE`（素材）或 `FRAME`（新画格） | 用户选择 | 一批一个类型；同批不混用；追加手修另走 `HandEdit`，不混入批量新建 |
| 文件列表 | `List<Path>` | 文件选择器（授权本地路径） | 可选多个；只接受 PNG/JPEG 真实内容；空/不可读/伪装/损坏由 `prepare` 明确失败；A 不用扩展名放行 |
| 每项名称 | `String` | 默认文件名去扩展名，可改 | `strip()` 后非空；保留大小写；某项为空只阻止该项提交，不阻断其他项 |
| 每项备注 | `String sourceNote/changeNote` | 用户输入 | 可选；空白转 `null` |
| 格式差异确认 | `boolean formatSeen` | 本地 `PreparedImage.extensionMismatch` + 用户确认 | `extensionMismatch=true` 时必须向用户展示真实格式与文件名差异，用户确认后才传 `true` 并提交；未确认不提交；无差异传 `false` |
| 批次标识 | `UUID batch` | 本地首次开始导入时生成 | 一批一个；取消剩余不更换；重开恢复时由 `PendingOperation.batch` 反查 |
| 逐项操作身份 | `OperationId`（每项独立）；`UUID rowKey` 仅本地界面行 | 本地生成 | 每个文件独立 `Write(session, opId, confirmed, null, null)` 与独立 `OperationId`；无需编辑草稿 `DraftMark`；同次确认重复点击复用原号；失败后重新确认用新号；未知保留原号查回执；待核对定位用 `PendingOperation` 的操作键/批次/资源 |

**外部手修稿登记**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 目标画格 | `AssetId`（`Kind.FRAME`） | 画格/资产选择器 | 当前项目内；历史版本可显示但若基准不是有效原稿由 Core 校验；目标从 `AssetQueryService.detail` 读取 |
| 原稿基准 | `Ref base`、`long baseLinkRevision` | `detail(base)` | `base` 必须是 FRAME 的具体版；`baseLinkRevision=detail.linkRevision`；编辑中引用更正后旧值会得到 `CHECK` |
| 手修文件 | `Path` | 文件选择器（单个） | 一张 PNG/JPEG；真实格式由 `ResourceService.prepare` 检验；扩展名差异提示后由用户确认 |
| 名称 | `String` | 默认原画格名，可改 | `strip()` 非空；保留大小写；同名由 Core 返回 CHECK |
| 备注 | `String sourceNote/changeNote` | 用户输入 | 各可选；空白转 `null`；不强制 |
| 实际引用集合 | `List<Link> inputs` | 用户主动选择（默认可为空） | 完整目标集合；**不自动继承原版引用**；外部稿没有已知依据可空列表，也可主动登记实际使用的具体版（如设定 V2）；按表 F05-2 允许 `CHARACTER/SCENE/PROP` 及 `MATERIAL→IMAGE/FRAME`（FRAME 所有者），每项 `Ref` 须当前项目存在/类型匹配/可读（素材/画格按所选 Ref `detail` 核实），由 Core 校验归属/自引/环路；位置稳定 |
| 从草稿恢复/已释放准备时 | `PreparationId` 为空（草稿已保护资源） | `DraftService.read` 或已确认暂存后释放 | 无准备正式保存必须确保同一 `DraftId`、同一 `DraftMark` 当前次序的暂存已成功且图像/资源受保护；次序变化后先以同稿 `put` 成功再保存；不得凭空构造准备号；暂存不消费有效准备，暂存成功后允许显式释放该准备 |

#### 3.1.5 输出信息

| 输出 | 类型/展示 | 产生时机 | 说明 |
| --- | --- | --- | --- |
| 项目列表/当前项目 | 列表项含名称、`ProjectId` 文本、简介、目录、可读写观察值；当前项目栏显示名称与 ID | `recent/current/open` 成功 | 同名项目按 `ProjectId` 区分；创建成功但未打开时不伪造会话；切换失败时保留原工作区 |
| 资产摘要列表 | 行：名称、`AssetId` 文本、`Kind`、当前版号/版本总数、启停、内容 `Access`、`Ability` 可用性、`problems` 文字标签 | 搜索/翻页成功 | 空页显示“无匹配结果”，失败显示原因+重试，均不当作“项目为空”；同名分行 |
| 资产详情/预览 | 类型化内容文本/图片占位或等比例预览；版本信息、引用、来源/变更备注、问题；停用/失效/只读以文字说明 | 选中/定位/保存后重读 | 当前版和历史版按 `Ref` 独立显示；图片不可读只影响该预览区，显示原因+重试 |
| 设定保存结果 | `SaveStatus`：已保存/未保存/暂存中/草稿已暂存/保存中/需要核对/冲突/失败/待核对；成功显示新版本号、当前版号与总数 | 保存/暂存/Core 结果 | 成功后只清已覆盖内容；保存期间新输入仍标未保存 |
| 批量导入结果 | 逐项状态：未开始/准备中/待格式确认/提交中/已完成（资产 ID、版本号、名称）/失败（安全原因）/未知（待核对）；批次汇总成功、失败、待核对、未开始数 | 逐项结果返回 | 成功项可立即浏览/预览/编辑；取消剩余仅停止未开始项，不撤销成功项；部分完成不报整批成功 |
| 手修稿结果 | 新版本号或“与原稿一致，未新增版本”；旧版/旧引用不变；冲突差异（`Problem.differences`）与当前稿入口 | `save` 结果 | 成功/无变化才结清已消费准备；暂存成功后可按设计释放或保留有效准备；CHECK/确定失败保留可用准备与输入；UNKNOWN 保留原操作号与准备 |
| 草稿/恢复提示 | 最近成功暂存时间、`DraftId`、草稿起始基准；是否基准已变；恢复/丢弃选项 | `list/read` 与打开编辑页 | 恢复后标未保存；草稿不增版本、不触发影响分析 |
| 错误与反馈 | 安全 `Problem.code/message/location/diagnostic/matches/differences/evidence` 映射为文字；必要时 `Workbench.notifyUser` | 所有调用失败/CHECK/UNKNOWN | 禁止输出堆栈、原始正文、凭据或安全敏感路径内容；诊断号可给维护者 |

#### 3.1.6 算法

**算法 F04-A1　项目创建/打开与 UNKNOWN 核对**

输入：用户表单（名称、简介、目录）或选择的目标项目；当前 `Session`（可空）。输出：成功进入新项目工作区，或保留原工作区与输入并给出原因/核对状态。

```text
createProject(form):
  name = form.name.strip()
  if name is empty: mark field error; return
  snapshot = (projectId = new ProjectId(UUID), operation = new OperationId(UUID),
              directory, name, description)
  # 同一确认双击复用 snapshot；结果未知时不生成新 ProjectId/OperationId
  result = await projects.create(CreateProject(...snapshot))
  case result.status:
    OK:
      # create 只初始化，不激活；成功后 refreshRecent 并把新项目列入可选
      refreshRecent()
      # 初始化成功回执的交付确认在创建作用域 Optional.empty()
      acknowledge(Optional.empty(), OpKey(projectId, CREATE_PROJECT, op), Status.OK)
      if form.autoOpen:
        # 自动打开前取得实际活动 Context；仅无活动项目时 previous 为空
        active = await projects.current()
        previous = active.OK ? active.value.map(Context::session).orElse(null) : currentSessionOrNull()
        # 已有脏项目 A 时 previous=A.session，由 app 统一协调保存/放弃/取消与旧工作区保护
        openProject(projectId, directory, previous)
      else: select in list
    CHECK/FAILED:
      keep form & snapshot ids; show Problem; if FAILED definitive mark form editable
      # 参数修正或问题消除后重试使用新 OperationId（名称可保留）
    UNKNOWN:
      state = CREATION_PENDING; store key = OpKey(projectId, CREATE_PROJECT, op)
      # 不重新 create；查询 ProjectService.creation(key) 或 pending(Optional.empty())
      verifyCreation(key):
        r = await projects.creation(key)
        if r.status != OK: keep pending; show "初始化结果待核对" (NO_RECORD 也只是 UNKNOWN)
        else: inner = r.value.outcome            # Result<Receipt>
          if inner.status == OK:
            # 不凭回执构造 ProjectInfo；按原项目号和目录经 recent/open 取真实 ProjectInfo
            info = await findRealProjectInfo(projectId, directory)   # recent 或只读核对，不重建
            if info.OK:
              refreshRecent(); display 原项目/回执
              # 在本机初始化作用域 Optional.empty() 确认交付
              acknowledge(Optional.empty(), key, Status.OK)
              if form.autoOpen:
                active = await projects.current()
                previous = active.OK ? active.value.map(Context::session).orElse(null) : null
                openProject(info.value.id(), info.value.directory(), previous)
            else keep pending; show "项目定位待核对"
          if inner.status == FAILED or inner.status == CHECK:
            apply terminal problem; acknowledge(Optional.empty(), key, inner.status)
            allow new confirmation with new op after problem resolved
          else: keep pending
      # 无会话时 pending(Optional.empty()) 返回目录/键，重新定位同一项目目录
```

```text
openProject(targetId?, directory?, previousSession?):
  if handoffInFlight: show "正在切换，请稍候"; return
  handoffInFlight = true
  # previousSession 为当前活动 Session（无活动项目时为空）；A 不自行建 Session/预清旧页
  # 不预先清空旧工作区；旧页离开由 app 的 ProjectHandover 在 open 内回调 Workbench.prepareLeave 收集
  result = await projects.open(previousSession, targetId, directory)
  handoffInFlight = false
  case result:
    OK context: # app 已完成交接并发布新会话；A 不把旧标签数据带入新会话
      clear old query tokens/previews (旧标签由工作台关闭)
      # 页面/标签导航由 app 统一协调，A 不重复 Workbench.open、不递归打开项目
      show 新项目 Context 供当前项目页/资料库使用
    FAILED/CHECK: # 目标预检/载入失败，app 已恢复原上下文
      keep old tab state, selection, dirty edits; show "目标项目加载失败：原因 [重试]"
    UNKNOWN:
      # open 没有正式 Action，不借用 pending/creation
      # 结果不明时只核实 ProjectService.current() 与 app 交接状态
      cur = await projects.current()
      if cur.status == OK and cur.value.present and target matches(cur.value.get.project):
        adopt cur.value.get as new Context; 旧页由 app/工作台按交接结果处理
      else:
        keep old workspace and selection; show "项目切换结果待核对，请稍后核对当前项目" [核对]
      never query pending/creation for open; never create session or clear old page locally
```

**算法 F04-A2　资产检索、分页与迟到丢弃**

```text
# 状态：listState.session, listState.currentQuery, requestGeneration
refresh(filter):
  validate session; newRequest = new Query(session, new UUID)
  requestGeneration += 1; generation = requestGeneration
  listState = loading(newRequest, filter, preserveOldItems = hasVerifiedPage)
  call search(Window(newRequest, 0, limit, null), filter)
  on callback (any thread) -> ui.run:
    if tab closed or session changed or generation != requestGeneration: return  # 迟到丢弃
    case result.status:
      OK batch:
        listState.revision = batch.revision; nextOffset = batch.nextOffset
        items = batch.items (dedupe by AssetId if needed); phase = items.empty ? EMPTY : LOADED
        # 以 batch.query.request 与当前 newRequest 核对
      FAILED:
        if code == STALE_QUERY: refresh(filter)  # 丢弃旧页，从头读
        else: phase = FAILED; keep old items if any (显示“刷新失败，保留旧结果”)
      CHECK/UNKNOWN: treat as FAILED display (queries 正常不返回)，不自动重试

loadMore():
  if nextOffset == null or loadingMore or phase != LOADED: return
  # 沿用同一 Query.request、filter 与 revision
  call search(Window(currentQuery, nextOffset, limit, revision), filter)
  on callback -> ui.run:
    if generation changed/session changed: return
    OK batch:
      if batch.revision != revision: discard and refresh(filter)  # 数据已变从头读
      else append(batch.items); nextOffset = batch.nextOffset
    FAILED: keep items; show inline "加载更多失败 [重试]"
```

查询 `Filter` 构造：库/浏览用 `Purpose.MANAGE`，`includeDisabled` 由“显示停用”复选框控制（默认 false）；选择器用 `Purpose.SELECT`，`includeDisabled=false`；`fragment = input.strip().isEmpty() ? null : input.strip()`（不为空时原样作为片段，不编译正则）。按 `Search` 返回稳定顺序，A 不重新排序。切换类型/清空条件/切换项目都新建请求号并递增 generation；旧请求回调只记录安全计数，不弹错误、不更新 UI。

**算法 F04-A3　参考图关联校验与保存**

```text
addReference(ref, versionInfo):
  # ref 为 versions(..., Purpose.SELECT) 返回的具体版；不可用历史版/新版本用当前版代替
  # VersionInfo.content() 是 Access，不是内容对象，不能强转 ImageContent
  if versionInfo.ref != ref or versionInfo.ability.selectable == false:
      show reason (ASSET/VERSION/RESOURCE ...); reject
  det = await queries.detail(new Query(session, new UUID), ref)
  if det.status != OK: show safe reason; reject
  if det.value.kind != Kind.IMAGE or !(det.value.content() instanceof ImageContent img):
      reject (wrong kind)
  if det.value.info().content() != Access.AVAILABLE:
      show resource access reason; reject
  resourceId = img.resource()
  # 预览读取由 PreviewLoader 按确切版本/资源加载；首次解码失败或流异常据此 inspect
  if acquire preview fails (or stream decode error):
      resources.inspect(new Query(session, new UUID), resourceId) # 报告资源号
      show placeholder + retry; reject adding until readable
  ensure unique slot position: position = "ref-" + nextStableNumber()
  references.add(ReferenceSlot(position, ref, ...)); editSequence++; scheduleAutosave()

removeReference(slot):
  slot.removalPending = !slot.removalPending  # 先可取消；界面标“将解除（待保存）”
  editSequence++ if changed; scheduleAutosave()

validateSave(SettingsEditState s):
  if s.name.strip().isEmpty -> error location "name"
  if s.kind not in {CHARACTER, SCENE, PROP} -> error
  links = complete ordered List<Link>:
    for slot in s.references where !slot.removalPending:
      new Link(slot.ref, Use.REFERENCE_IMAGE, slot.position, null, null, null)
  content = new TextContent(s.description, "", "")
  return AssetEdit(s.kind, s.base, s.baseLinkRevision, s.name.strip(), content, links,
                   null, blankToNull(s.sourceNote), blankToNull(s.changeNote))
```

保存由 `SaveCoordinator` 按统一流程提交（§3.2.6）：`CHECK/DUPLICATE_NAME` 展示 `matches` 和身份差异，确认后新 `OperationId`+`Evidence`；`CHECK/VERSION_CONFLICT` 展示当前版/差异，保留本地设定与输入，用户查看后可选“重定基准”（新 `OperationId`，`base=current Ref`、`baseLinkRevision=current detail.linkRevision`，保留本地内容/引用）或“取消/重载（另行确认放弃）”；`FAILED` 保留输入；`UNKNOWN` 保留操作原号核对。保存前若存在不可读的既有参考图，允许保留/移除/改选，新关联在添加阶段已阻止；保存失败原数据不变。

**算法 F04-A4　按选择顺序串行批量导入（A09、Q08、T18）**

```text
startBatch(modeKind, files, names, notes, batchId = new UUID):
  if modeKind not in {IMAGE, FRAME} or files.empty or batchRunning: reject
  freeze selection order, kind and batchId
  batch.job = tasks.submit(session, "导入图片（N 项）", true, control -> {
    for item in frozenItems:   # await 表示异步续接，不阻塞 FX 或占住线程等待用户
      if session invalid: stop and discard stale UI callbacks
      if cancelRequested or control.cancellationRequested(): markRemainingNotStarted(); break
      atomically claim WAITING -> PREPARING   # 与取消剩余串行判定
      if name.strip().empty: fail item and report; continue
      prep = await resources.prepare(session, item.sourceFile)
      if session invalid: release only this unused preparation if permitted; stop
      if prep failed: fail item with safe reason and report; continue
      if prep unknown: protect for Core recovery, report pending; continue
      item.prepared = prep.value
      if item.prepared.extensionMismatch:
         item.phase = WAITING_FORMAT
         if not await confirmActualFormat(item): abandonOnlyThisItemAndReport(); continue
         item.formatConfirmed = true
      await submitOne(item, batch, null)   # 重名确认亦异步续接，结果逐项落实
      report current index, total and outcome
    return local summary from item states
  })
```

单批只建一个可取消本地作业，复用单文件准备、确认和提交逻辑。在本项准备、格式确认、提交、重名决定或释放未完成时不启动下一项。等待确认只暂停本批，不持有事务，不阻塞 FX。续接前复核会话、批次、行和确认内容。用户拒绝本项时释放本项未消费且未受保护的准备，注明“本项放弃”，计为未完成的失败项。只有会话失效、项目不能安全写入等全局错误才停批。普通失败或已落实为待核对的本项不阻塞后续独立文件。

每项完成或进入待核对后用 `JobControl.report` 报告已处理数与总数。批次结束时成功、失败（含明确放弃当前项）、待核对及未开始四类互斥，合计等于选择数。未决核实后只改原行及两类计数，不能重复累计。重启通过 `pending` 的批号、资源和原键找回已提交未交付项，未开始文件不自动重导。

```text
submitOne(item, batch, confirmedEvidence=null):
  if item.currentOp != null and item.phase in {SUBMITTING, UNKNOWN}: return  # 禁止新号绕过
  name = item.name.strip(); if name empty: fail local; return
  if item.prepared == null: return
  if item.prepared.extensionMismatch and not item.formatConfirmed: show format confirm; return
  if confirmedEvidence == null:
    item.currentOp = new OperationId(UUID); item.pendingConfirm = null
  else:
    item.currentOp = new OperationId(UUID); item.pendingConfirm = confirmedEvidence
  item.currentKey = OpKey(project, IMPORT_IMAGE, item.currentOp)
  item.phase = SUBMITTING
  # 批量图片导入不是编辑草稿提交：无需 DraftMark，submitted 传 null
  write = Write(session, item.currentOp, item.pendingConfirm, null, null)
  img = ImportImage(batch.batchId, batch.kind, item.prepared.image.id(),
                    item.prepared.preparation, name,
                    blankToNull(item.sourceNote), blankToNull(item.changeNote),
                    item.prepared.extensionMismatch && item.formatConfirmed)
  result = await commands.importImage(write, img)
  switch result.status:
    OK:
      item.phase=SUCCESS; item.receipt=result.value; item.savedRef=firstBinding.saved
      item.pendingConfirm=null
      refresh library/search (事件驱动，不自动重复写)
      # 终态落实到对象后按原状态确认；UNKNOWN 不确认
      acknowledge_if_pending(item.currentKey, Status.OK)
    CHECK: # 仅 DUPLICATE_NAME
      item.phase=NEEDS_CONFIRM; item.problem=result.problem
      acknowledge_if_pending(item.currentKey, Status.CHECK)  # 已展示并落实到条目后
      # 保留本项准备与输入。等待当前用户选择，不启动下一项
      #   放弃 -> release 本项未消费且未受保护的准备，记为已放弃
      #   确认原内容 -> 串行调用 submitOne(item,batch,evidence)，使用新号
      #   更改名称或备注 -> 清旧确认，核实输入后以新号调用 submitOne
    FAILED:
      item.phase=FAILED; item.problem=result.problem; release only own unconsumed unprotected preparation
      acknowledge_if_pending(item.currentKey, Status.FAILED)
      if code == SESSION_INVALID: stop batch; 旧会话结果丢弃
      # 确定未提交后再次确认需重新准备并使用新 OperationId，预算失败不改 Access
    UNKNOWN:
      item.phase=UNKNOWN # 保留 currentOp/currentKey/prepared；可核对
      recordPendingEntry(item)
      # 不自动重试，不释放准备，不换号，不 acknowledge

cancelRemaining():
  serialize with item claim: batch.cancelRequested=true; mark only WAITING items CANCELLED
  tasks.cancel(session, batch.job.id())   # 请求协作取消，不中断已启动的单文件流程
  # 本项按正常四态收尾。SUCCESS 不回滚，UNKNOWN 保护原键与准备。
```

批内“同图”处理：每个文件独立 `prepare` -> 每次成功另发唯一 `PreparationId`，即使 SHA-256 相同复用 `ResourceId`；每项仍独立 `ImportImage`/`OperationId`/名称/备注，可能产生多个共享同一资源的素材版本（同级/不同名由 Core 按请求建新资产），资源保护由每份准备/版本分别引用，`release` 只放弃本项准备。准备失败/取消/成功过后的 `release` 幂等；`UNKNOWN` 或正在提交时释放可能返回 `RESOURCE_BUSY`，保留并稍后核对。

**算法 F04-A5　外部手修稿准备、保存与冲突**

```text
startHandEdit(targetFrame, baseRef, file, fields):
  detail = await queries.detail(query, baseRef)  # baseRef 必须 FRAME；读取 linkRevision 与旧引用
  if FAILED: show cannot load baseline; keep previous; return
  prep = await resources.prepare(session, file)
  if FAILED: show reason; no state created; return
  if UNKNOWN: show "准备结果待核对"; do not submit; return (残留由 Core 核对)
  if prep.extensionMismatch: show actual format vs file extension; wait confirm
  state = HandEditState(draftId=new DraftId, sequence=1, targetFrame=targetFrame.asset,
                        base=baseRef, baseLinkRevision=detail.linkRevision,
                        name=defaultName, content=ImageContent(prep.image.id),
                        preparation=prep.preparation, inputs=userSelectedLinks,
                        notes=...)
  # 不自动复制旧版 inputs；旧版是否引用与新版实际依据无关
```

编辑器保存统一经 §3.2.6 的 `submitChecked` 核对，提交快照为 `AssetEdit(Kind.FRAME, base, baseLinkRevision, name.strip(), ImageContent(resourceId), inputs, preparationIfLive, sourceNote, changeNote)` + `Write(session, opId, evidence, DraftMark(draftId, seqFrozen), step)`。A 在保存前已展示扩展名/真实格式差异并由用户确认。暂存不消费有效准备；自动暂存成功（草稿落盘时 `preparation` 已按契约置空并建立草稿资源保护）后，A 可显式 `release(preparation)` 并置 `preparationReleased=true`。若 `preparationIfLive == null`（恢复草稿或已释放准备），且本地没有可用的有效准备，提交前必须确认同一 `DraftId` 的当前 `DraftMark` 已有成功的草稿暂存（次序变化时先以去掉 `preparation` 的同一 `Edit` `put`，等待 OK，且草稿图像/次序/资源保护匹配），再用同一 `DraftMark` 提交；若 `put` 失败/未知则不得提交正式保存，保留输入与核对。若内存中仍有有效未释放准备，可直接保存，无需先暂存；prepare 返回资源预算超限/`RESOURCE_BUSY` 时显示原因并可稍后重试，不当作损坏或新增问题。

保存结果：

- `OK`：若 `receipt.changed()==false` 或无有效变化，显示“与原稿一致，未新增版本”，不增版；按回执 `versions` 的 `Binding(local=draftId,saved,versionNumber)` 更新基准（无变化时仍为原版）并保留旧版/旧引用；有效准备视为已消费/结清（若曾暂存释放，已释放无副作用）；清理本地状态并释放本地准备（`release` 返回 DONE 幂等）。
- `OK` 且 `changed()==true`：新版本为 `binding.saved`，旧版仍可查，其他页面/引用不变；重新 `queries.summary/detail(binding.saved)` 读取新 `linkRevision` 和当前版号/总数；若保存期间有新输入（`sequence > seqFrozen`），只把已提交绑定应用到新基准，保留新输入标未保存并按改绑流程安排暂存。
- `CHECK/DUPLICATE_NAME`：展示 `matches`（同名当前版）；用户可取消（保留本地文件/prep/输入）或确认（新 `OperationId`+`Evidence`；若名称/字段已改，不使用旧 token，重新从新快照校验）。目标未执行。
- `CHECK/VERSION_CONFLICT`：`Problem.differences` 给出 `seen`（本地 base）和 `current`（现行版）；保留手修文件、准备、名称/备注/引用；提供“查看当前稿”（只读 `detail(current)`，可并排展示）、“重定基准后继续”（用户确认后新 `OperationId`，`base=current`、`baseLinkRevision=currentDetail.linkRevision`，保留本地 image/inputs，重新提交；旧版本历史不变）、“取消保存”；不自动合并，不把当前版图片当手修文件。
- `CHECK/STRUCTURE_CONFLICT`（若引用修订冲突）：按差异展示，重定 `baseLinkRevision` 需用户确认；同样保留本地。
- `FAILED`：保留输入、准备、草稿；显示安全原因；问题消除后用户重试使用新 `OperationId`；若 `SESSION_INVALID` 丢弃旧会话结果并由工作台关闭。
- `UNKNOWN/PENDING`：进入 `SaveStatus.AWAITING_VERIFY`，`SaveCoordinator` 保留未决 `SaveAttempt` 与原 `OpKey(project, SAVE_ASSET, opId)` 及冻结快照，不释放仍受保护的准备，不提交新号；用户点“核对”或重开经 `pending` 定位，调用 `AssetCommandService.receipt(Query(session,new UUID), key)`；外层 `OK` 后：内层 `OK` 应用上述成功一次并 `acknowledge(Status.OK)`；内层 `CHECK` 恢复冲突/重确认界面并 `acknowledge(Status.CHECK)`；内层 `FAILED` 应用失败并 `acknowledge(Status.FAILED)`；外层失败或内层 `UNKNOWN/PENDING` 保持待核对、不清稿、不确认、不换号。

#### 3.1.7 处理流程（含接口与失败、恢复分支）

**主流程 F04-P1：项目创建/切换与资产浏览**

```mermaid
sequenceDiagram
    actor U as 用户
    participant PT as ProjectsTab
    participant PS as ProjectService
    participant WB as Workbench
    participant LT as LibraryTab
    participant Q as AssetQueryService
    U->>PT: 填名称/目录并创建
    PT->>PS: create(CreateProject)
    PS-->>PT: OK ProjectInfo / UNKNOWN
    alt OK 且自动打开
        PT->>PS: current() 取实际活动 Context（仅无项目时 previous=null）
        PT->>PS: open(previous, target, directory)
        PS->>WB: prepareLeave(旧会话)（app 内部协调）
        alt 可交接且目标载入成功
            PS-->>PT: OK Context(新 Session)
            Note over PT,PS: app 统一协调交接与导航；A 不重复 Workbench.open/不递归打开
        else 取消/目标失败
            PS-->>PT: FAILED/取消；保留旧上下文
            PT-->>U: 原因 + 重试；旧内容与未保存修改仍在
        end
    else UNKNOWN
        PT->>PS: creation(OpKey) / pending(empty)
        PS-->>PT: Result<Lookup> / PendingOperation
        PT-->>U: 按 recent/open 找真实项目；内层 OK/FAILED 交付后 acknowledge；不重复创建
    end
```

**主流程 F04-P2：设定修订与参考图保存**

```mermaid
sequenceDiagram
    actor U as 作者
    participant ST as SettingsEditorController
    participant RP as ReferencePickerController
    participant RS as ResourceService
    participant DC as DraftCoordinator
    participant SC as SaveCoordinator
    participant C as Core AssetCommandService
    U->>ST: 新建/编辑设定，填名称与描述
    U->>RP: 添加参考图，查当前项目图片版本
    RP->>RS: acquire(THUMBNAIL/PREVIEW)
    RS-->>RP: OK ImageHandle / FAILED
    RP->>RP: 等比例显示；用 try-with-resources 关闭
    RP-->>ST: 选定具体 Ref
    ST->>DC: 自动暂存 DraftMark(D, seq) + AssetEdit
    ST->>SC: 保存意图经 submitChecked 核对后冻结
    SC->>C: save(Write(opId, mark, step), AssetEdit)
    alt OK
        C-->>SC: Receipt(Binding, affected)
        SC->>ST: 更新 base/版本/状态；保留保存后新输入
    else CHECK 重名/版本冲突
        C-->>SC: CHECK Problem(matches/differences/evidence)
        SC-->>U: 展示差异/同名项；确认重名或重定基准
        U->>SC: confirmCheck 或 saveRebased 再经同一检查
    else UNKNOWN
        C-->>SC: UNKNOWN/PENDING
        SC-->>ST: 结果待核对；保留输入与操作号
    else FAILED
        C-->>SC: FAILED Problem
        SC-->>ST: 保留输入，显示原因
    end
```

**主流程 F04-P3：批量图片导入（逐项、部分失败、取消、恢复）**

```mermaid
flowchart TD
    S["选择模式 IMAGE/FRAME 与多文件"] --> B["生成 batch UUID；逐项本地 rowKey/名称/备注；不建编辑草稿"]
    B --> J["TaskManager.submit 单批可取消作业"]
    J --> N{"还有未开始项且未取消？"}
    N -->|"是"| P["后台准备下一项，复核会话与预算"]
    N -->|"否"| Z["显示成功、失败、待核对、未开始汇总"]
    P -->|"OK PreparedImage"| M{"extensionMismatch?"}
    P -->|"FAILED/UNKNOWN"| F["该项失败/待核对；其他项继续"]
    M -->|"是"| W["异步确认本项格式，不阻塞 FX"]
    M -->|"否"| I["AssetCommandService.importImage(独立 OperationId+回执)"]
    W -->|"确认"| I
    W -->|"放弃本项"| R0["仅释放本项安全可释放的准备"]
    R0 --> F
    I --> R{"结果四态；Write.submitted=null"}
    R -->|"OK"| OK["该项完成：资产/版本/绑定；保留成功项；落实后 acknowledge OK"]
    R -->|"CHECK 重名"| C["展示 matches，落实后确认交付"]
    C -->|"重确认，新号与依据"| I
    C -->|"放弃本项"| R0
    R -->|"FAILED"| F
    R -->|"UNKNOWN"| U["待核对：保留原 OpKey 与准备；不改号重提"]
    F --> A["更新本项与进度，已启动项正常收尾"]
    U --> Q["pending(按操作键/批次/资源)/receipt 反查；终态落实后 acknowledge，未知不确认"]
    OK --> A
    U --> A
    A --> N
```

**主流程 F04-P4：外部手修稿追加（含未知/冲突）**

```mermaid
sequenceDiagram
    actor U as 画师
    participant HE as HandEditController
    participant RS as ResourceService
    participant SC as SaveCoordinator
    participant C as AssetCommandService
    U->>HE: 选画格、基准版、PNG/JPEG
    HE->>C: detail(baseRef) 读 linkRevision
    HE->>RS: prepare(session,file)
    RS-->>HE: OK PreparedImage（可能 extensionMismatch）
    HE-->>U: 有差异先展示确认；填名称/备注/可选引用
    HE->>SC: 保存冻结快照
    SC->>C: save(Write, AssetEdit(FRAME, base, linkRevision, ImageContent, inputs, prep))
    alt OK changed
        C-->>SC: Receipt Binding(saved)
        SC->>C: summary/detail(saved) 重读新版本
        SC-->>HE: 新版本+旧版保留；释放准备
    else OK unchanged
        C-->>SC: Receipt changed=false
        SC-->>HE: 未新增版本，结清准备，原稿不变
    else CHECK 冲突
        C-->>SC: Problem differences/evidence
        SC-->>HE: 保留文件/准备/输入；查看当前稿；不自动覆盖
    else UNKNOWN
        C-->>SC: PENDING
        SC-->>HE: 原 OpKey 待核对；不释放准备；receipt 核对
    else FAILED
        C-->>SC: Problem
        SC-->>HE: 保留输入与准备（可重试/取消释放），原稿共享资源不变
    end
```

**异常与恢复分支汇总（F04）**

| 场景 | A 的动作 | 保留/释放 | 下一步 |
| --- | --- | --- | --- |
| `Session` 失效/切换项目 | 丢弃旧会话所有迟到查询/保存/预览回调；旧标签由工作台关闭 | 旧输入由离开保护先处理；不写入新项目 | 重新选择/打开已授权项目 |
| 查询失败/空结果 | 失败保留旧页/显示原因+重试；空页显示“无匹配” | 不伪造空列表 | 重试/修改条件 |
| 重名 CHECK | 展示 matches 身份/当前版；取消或确认 | 保留准备/输入/草稿 | 新 `OperationId`+`Evidence`；证据变化重新 CHECK |
| 版本/结构冲突 CHECK | 展示 differences 和当前稿；不自动合并/覆盖 | 保留本地输入与准备/草稿 | 确认重定基准（新号）或取消/重载（先确认放弃） |
| 确定失败 FAILED | 显示安全原因；定位字段/资源 | 保留输入。手修准备按草稿保护，批量失败释放可释放的本项准备 | 问题消除后新 `OperationId` 重试 |
| 未知 UNKNOWN/PENDING | 记录 `OpKey`；禁新号重提；`pending`/`receipt` 核对 | 保留输入、准备、占用保护 | 有终态证据才交付并 `acknowledge` |
| 批量部分失败/中断 | 逐项结果独立；成功项保留；取消仅停止未开始项 | 成功项不回滚；在途项正常收尾；UNKNOWN 保留 | 失败项重选/重试；重开用 `pending` 找回 |
| 图片不可读/损坏 | 占位+原因+重试；首次解码失败调 `inspect` 报告 | 已有设定字段/已选图片保留；不删共享资源 | 修复文件/资源后重试；新关联无效禁止添加 |
| 准备释放 `RESOURCE_BUSY` | 提示仍在提交/待核对，不强行释放 | 保留占用 | 等原操作终结/核对后再释放 |

#### 3.1.8 类设计

##### 3.1.8.1 类图

```mermaid
classDiagram
    direction TB
    class AssetEditorModule
    class EditorServices
    class EditorContributions
    class ProjectEntryController
    class AssetBrowserController
    class AssetSearchModel
    class SettingsEditorController
    class ReferencePickerController
    class ImageImportController
    class HandEditController
    class PreviewLoader
    class DraftCoordinator
    class SaveCoordinator
    class PendingRecoveryCoordinator
    class EditorEventRouter
    class EditUndoController
    class ProjectService
    class AssetQueryService
    class AssetCommandService
    class ResourceService
    class DraftService
    class DependencyService
    class TaskManager
    class EventBus
    class Workbench

    AssetEditorModule --> EditorServices
    AssetEditorModule --> EditorContributions
    EditorServices --> ProjectService
    EditorServices --> AssetQueryService
    EditorServices --> AssetCommandService
    EditorServices --> DraftService
    EditorServices --> ResourceService

    ProjectEntryController --> ProjectService
    ProjectEntryController --> Workbench
    AssetBrowserController --> AssetQueryService
    AssetBrowserController --> AssetSearchModel
    AssetBrowserController --> PreviewLoader
    SettingsEditorController --> AssetQueryService
    SettingsEditorController --> DraftCoordinator
    SettingsEditorController --> SaveCoordinator
    SettingsEditorController --> ReferencePickerController
    ReferencePickerController --> AssetQueryService
    ReferencePickerController --> PreviewLoader
    ImageImportController --> ResourceService
    ImageImportController --> AssetCommandService
    ImageImportController --> TaskManager
    HandEditController --> ResourceService
    HandEditController --> AssetCommandService
    HandEditController --> SaveCoordinator
    HandEditController --> DraftCoordinator
    DraftCoordinator --> DraftService
    SaveCoordinator --> AssetCommandService
    SaveCoordinator --> PendingRecoveryCoordinator
    PendingRecoveryCoordinator --> ProjectService
    PendingRecoveryCoordinator --> AssetCommandService
    PreviewLoader --> ResourceService
    PreviewLoader --> TaskManager
    EditorEventRouter --> EventBus
    EditorEventRouter --> AssetQueryService
```

##### 3.1.8.2 类说明与关键方法

以下按“类/包｜职责｜主要字段及生命周期｜关键方法、输入/返回与异常｜依赖对象或公共服务”给出。实现时可以拆小类或重命名，但必须保留职责、公共调用和状态约束。

**1. `AssetEditorModule` / `org.panelweft.editor.app`**

| 项 | 内容 |
| --- | --- |
| 职责 | 模块 A 唯一公共装配入口；创建贡献集合，不创建服务实现、不注册全局状态 |
| 主要字段 | `EditorServices services`、`Workbench workbench`、构造后固定的 `EditorContributions contributions`；生命周期与 app 相同 |
| 关键方法 | `AssetEditorModule(EditorServices, Workbench)` 校验非空；`EditorContributions contributions()` 返回不可变列表；`void dispose()` 幂等，清除 `NewDraftIntentCache` 并使后续 `create` 拒绝 |
| 依赖 | 公共接口、`ui-common` |

**2. `EditorServices` / `org.panelweft.editor.app`**：不可变 record，打包 `ProjectService`、`AssetQueryService`、`AssetCommandService`、`StructureService`、`DraftService`、`ResourceService`、`DependencyService`、`UpdatePlanService`、`TaskManager`、`EventBus`。不是服务定位器，控制器构造函数只声明实际使用的字段。

**3. `EditorTabProvider` / `org.panelweft.editor.ui.contribution`**

- 职责：实现 `TabProvider`，`views() = Set.of(View.PROJECTS, View.LIBRARY, View.EDIT)`；按 `Location` 创建对应标签页；校验定位字段。
- 关键方法：`WorkspaceTab create(Location target)`：`PROJECTS` 允许无会话或带会话；`LIBRARY` 要求会话非空，可选 `asset/exact` 作初始定位；`EDIT` 要求会话非空且 `asset != null || draft != null || exact != null`，否则抛 `IllegalArgumentException`（由工作台转为失败结果，不创建空标签）。遇到 `exact` 指向历史非当前版时创建只读详情/冲突提示，不自动改用当前版。
- 依赖：`EditorServices`、`Workbench`、`NewDraftIntentCache`、`UiScheduler`。

**4. `ProjectEntryController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 项目列表、新建、打开/切换；处理创建/打开 UNKNOWN 核对；不负责 ProjectService 内部交接 |
| 主要字段 | `Session current`（可为空，来自 app 活动上下文/`ProjectService.current()`）；`List<ProjectInfo> recent`；`CreateProjectDraft form`；`ProjectId pendingProjectId`、`OperationId pendingCreationOp`；`boolean openInFlight`；`boolean creationAutoOpen`；单实例生命周期 |
| 关键方法 | `CompletionStage<Result<List<ProjectInfo>>> refreshRecent()`；`CompletionStage<Result<ProjectInfo>> create(CreateProject form)`（空白本地失败；固定 id/op；只初始化不激活；OK 后在 `Optional.empty()` 作用域确认创建交付；UNKNOWN 保持）；`CompletionStage<Result<Context>> open(ProjectId target, Path dir)`（先取实际活动 `previous Session`；不预清旧上下文；不自行导航/建会话）；`CompletionStage<Result<Lookup>> verifyCreation(OpKey key)`（仅外层 OK 读取内层 `Result<Receipt>`；内层 OK 经 `recent/open` 找真实 ProjectInfo 并确认交付；内层 FAILED/CHECK 落实后按原状态 `acknowledge(Optional.empty())`；内层 UNKNOWN 保持）；`void resetForSession(Context context)`（仅刷新显示） |
| 异常映射 | `INVALID_ARGUMENT` 定位名称/目录；`FORBIDDEN`/`SESSION_INVALID` 保留输入提示重选；`STATE_CONFLICT` 重复/并发切换提示稍候；`PENDING` 保持待核对；网络无（本地） |
| 依赖 | `ProjectService`、`Workbench`、`UiScheduler` |

**5. `AssetSearchModel` / `AssetBrowserController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 分页检索状态机；封装请求号、generation、分页 revision/nextOffset、迟到丢弃、空/失败区分；可被 Library 与各选择器复用（仅 filter/目的不同） |
| 主要字段 | `Session session`；`Filter filter`；`Query currentQuery`；`long revision`；`Integer nextOffset`；`List<Summary> items`；`LoadPhase phase`；`Problem problem`；`int generation`；`int pageLimit`（配置注入，默认 50） |
| 关键方法 | `void reload(Filter filter)`；`void loadMore()`；`void clear()`；`List<Summary> snapshot()`；回调 `void onBatch(Batch<Summary>)`/`void onProblem(Problem)`（仅 UI 状态更新） |
| 规则 | 条件变更/刷新必须新 `Query.request` UUID；后页沿用同请求号和 revision；`STALE_QUERY` 从头读；失败保留旧 items 且标记 stale；旧 generation 回调丢弃 |
| 依赖 | `AssetQueryService`、`UiScheduler` |

`AssetBrowserController`：持有 `AssetListState`、`AssetDetailState`、`ReferencePicker` 所需的 `versions`；方法 `select(AssetId)`、`pin(Ref exact)`、`refreshDetail()`、`versions(AssetId, Purpose)`；详情回调复核 `detailRequest` 与 session；预览通过 `PreviewLoader`；不修改 items DTO。

**6. `ReferencePickerController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 统一资产/版本选择：参考图（`Kind.IMAGE` + `Purpose.SELECT`，最终 `save` 用 `Use.REFERENCE_IMAGE`）、脚本/分镜引用（按用途与允许 `Kind` 集合校验）、脚本原文来源（`Kind.NOVEL/CHAPTER` + 版本 + `chapters`）。用途映射见 §3.2.4 表 F05-2 |
| 主要字段 | `Session session`；`Set<Kind> allowedKinds`；`AssetSearchModel search`；`AssetId selectedAsset`；`List<VersionInfo> versions`；`Integer versionsNextOffset`；`Ref selectedRef`；`List<ChapterEntry> chapters`；`ChapterEntry selectedChapter`；`Ref sourceNovelRef` |
| 关键方法 | `start(Set<Kind> allowed, Use use)`；`search(fragment)`；`loadVersions(assetId)`（`versions(Window(query,0,limit,null), assetId, Purpose.SELECT)`，后页沿用 revision）；`loadChapters(Ref novelRef)`（`StructureService.chapters(query, novel)`，校验指定书版与章序，生成 `sourceNovel` 与 0 起 `chapterIndex`）；`boolean selectable(VersionInfo, Ref)`（检查 `ability.selectable()`；图片/素材/画格须再按所选 `Ref` 调用 `detail` 核实类型、`Detail.info().content()==AVAILABLE` 并从 `Detail.content()` 的 `ImageContent.resource()` 取资源号，禁止从 `VersionInfo.content()` 强转）；`Ref confirm()` 返回确切 `Ref`，绝不返回“最新”；`void cancel()` |
| 异常 | `ASSET_MISSING`/`VERSION_MISSING` 标出重选；`RESOURCE_UNREADABLE`/`INVALID_ARGUMENT`/`RESOURCE_BUSY`（预算或截断/超限）显示原因并禁用或延后确认（不当作原件损坏）；`SESSION_INVALID` 关闭选择器；`STALE_QUERY` 重读首批 |
| 依赖 | `AssetQueryService`、`AssetQueryService`+`ResourceService`（预览）、`StructureService`、`PreviewLoader` |

**7. `SettingsEditorController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 设定（角色/场景/道具）的新建、加载、校验、参考图增改解除、保存与草稿 |
| 主要字段 | `SettingsEditState state`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`AssetQueryService queries`；`UiScheduler ui`；`boolean disposed` |
| 关键方法 | `CompletionStage<Result<Detail>> open(AssetId asset)` / `openDraft(DraftId draft)`（读取详情/草稿，草稿基准已变展示提示）；`void onFieldChanged(field)`（校验本地、seq++、调度暂存）；`boolean addReference(VersionInfo v)`/`void toggleRemove(ReferenceSlot)`；`Result<AssetEdit> buildEdit(long frozenSeq)`（校验名称非空、kind 合法、链接完整）；`CompletionStage<Result<Receipt>> save()`（委托 `SaveCoordinator`，子类提供 `EditCodec` 适配）；`void close()`（释放订阅/预览句柄/定时器；不主动释放已由草稿保护的准备） |
| 依赖 | `AssetQueryService`、`AssetCommandService`、`DraftCoordinator`、`SaveCoordinator`、`ReferencePickerController` |

`EditCodec` 内部接口（`model` 或 `service`）：`Edit encode(long seq, boolean withPreparation)`、`T applySaveOk(Receipt, Write, long submittedSeq)`、`void rebindAfterSave(...)`；`Settings/Script/Shot/Novel` 各自实现，避免重复四态处理。

**8. `ImageImportController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 批量图片导入的批次模型、单作业串行后台准备/提交、格式确认、取消、四态展示、未知核对、准备释放 |
| 主要字段 | `Session session`；`ImportBatchState batch`；`AssetCommandService commands`；`ResourceService resources`；`TaskManager tasks`；`ProjectService projects`；`UiScheduler ui`；`Job<?> batchJob`；`int generation` |
| 关键方法 | `void startBatch(Kind kind, List<ImportItemInput> inputs)`（kind 仅 IMAGE/FRAME；生成 batch UUID；每项只建本地 `rowKey`，无需 DraftId/DraftMark）；`void confirmFormat(ImportItemState item)`（确认差异后设 formatSeen 条件）；`CompletionStage<Result<Receipt>> submitOne(item,batch,evidence)`（构造 `Write(session, opId, confirmed, null, null)`/`ImportImage` 并调用 `importImage`）；`CompletionStage<Result<Receipt>> confirmDuplicate(item)`（新 OperationId+Evidence，`Write.submitted=null`）；`void cancelRemaining()`；`CompletionStage<Result<Lookup>> verifyItem(item)`（外层 OK 后内层 OK/CHECK/FAILED 应用并按原状态 ack；UNKNOWN 保持）；`void close()`（先停止领取并等待在途收尾、仅释放本项未受保护的闲置准备、移除订阅；不撤销成功项） |
| 约束 | 一个 `batchId` 一个 kind，单作业串行、按项异步确认，取消剩余只阻止领取新项；每项独立 `OperationId`/回执，`Write.submitted=null`；失败/`INVALID_ARGUMENT`（含预算超限）项不阻断其他项；同图不同准备不共享 `PreparationId`；`RESOURCE_BUSY` 提示稍后重试，不改资源状态/不登记损坏；UNKNOWN 不换号、不释放保护、不确认；`formatSeen` 仅差异确认后 true，无差异可传 false；恢复按原操作键/批次/资源定位，不依赖 `submitted.draft` |
| 依赖 | `ResourceService`、`AssetCommandService`、`ProjectService`、`TaskManager`、`EventBus`、`UiScheduler` |

**9. `HandEditController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 外部手修稿目标/基准选择、准备文件、格式提示、可选引用、草稿、保存与冲突/未知 |
| 主要字段 | `HandEditState state`；`ResourceService resources`；`AssetCommandService commands`；`AssetQueryService queries`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`UiScheduler ui`；`boolean baseLoaded` |
| 关键方法 | `CompletionStage<Result<Detail>> selectTarget(AssetId frameId, Ref baseRef)`（读 linkRevision）；`CompletionStage<Result<PreparedImage>> chooseFile(Path file)`（`prepare`；失败不留状态；UNKNOWN/残留提示；预算超限/`RESOURCE_BUSY` 可稍后重试）；`Result<AssetEdit> buildEdit(boolean includePreparation)`；`CompletionStage<Result<Receipt>> save()`（保存前已确认格式差异；无有效准备时先确保同稿当前 `DraftMark` 暂存成功并保护资源，再 save）；`CompletionStage<Result<Lookup>> verifyUnknown()`；`void rebase(Ref current)`（用户确认后更新 base/linkRevision，保留本地内容/准备，新 op）；`void afterDraftStaged()`（可释放有效准备并记录已释放）；`void cancelAndRelease()`（未提交时 release 准备；保存消费后释放为幂等）；`void close()` |
| 异常 | 基线加载失败不能提交；`extensionMismatch` 未确认不能提交；`VERSION_CONFLICT` 保留本地/准备，显示差异；`RESOURCE_BUSY` 不强行释放；`RESOURCE_UNREADABLE`/`INVALID_ARGUMENT` 区分坏图与预算超限；`SESSION_INVALID` 丢弃 |
| 依赖 | `ResourceService`、`AssetCommandService`、`AssetQueryService`、`DraftCoordinator`、`SaveCoordinator` |

**10. `PreviewLoader` / `org.panelweft.editor.runtime`**

| 项 | 内容 |
| --- | --- |
| 职责 | 通过 `ResourceService.acquire` 读取受限流并转为 JavaFX 图像；管理单次句柄、按需加载、取消/丢弃、失败上报、容量有界缓存 |
| 主要字段 | `Session session`；`AssetQueryService? / ResourceService resources`；`TaskManager tasks`；`UiScheduler ui`；`Map<CacheKey, Image> lruCache`（上限配置，默认待测）；`Map<RequestId, ActiveLoad>`；`int generation`；`int maxConcurrent`（默认 2，待测） |
| 关键方法 | `void requestThumbnail(ResourceId id, int w, int h, Consumer<PreviewState> onState)`；`void requestPreview(ResourceId id, Consumer<PreviewState> onState)`；`void cancel(RequestId)`；`void close()`（关闭所有活动请求、取消作业、清空缓存、释放所有未关闭句柄） |
| 实现要点 | 后台工作通过 `TaskManager.submit(session,"读取图片",true, ...)` 执行：`acquire(Query(session,new UUID), ReadImage(id, THUMBNAIL, w, h, null))` → 在后台读取并在计算线程完成解码/缩放（FX 线程不得同步解码或构造会触发解码的图片）→ 在 `finally` 立即关闭流与 `ImageHandle`，`close()` 幂等并交还 Core `DecodeBudget` 额度；回调只在 `session`、`generation`、request 都有效时把已就绪图像应用到目标单元格/详情；流中途异常或解码异常调用 `resources.inspect(Query(session,new UUID), id)` 报告，`RESOURCE_UNREADABLE` 显示占位/原因/重试，`INVALID_ARGUMENT`（单图超限/尺寸非法）与 `RESOURCE_BUSY`（并发预算不足）按临时失败显示并可重试，不当作损坏、不登记问题；取消、切换/关闭、异常或迟到均释放句柄与本次读取保护。按项目/ResourceId/目标宽高缓存解码后结果，按解码后字节数淘汰，LRU 初值 64 MiB（与 DecodeBudget 分开计量）；缓存是可重建显示缓存，不能证明原件可用，缺图不命中缓存。 |
| 依赖 | `ResourceService`、`TaskManager`、`UiScheduler` |

**11. `DraftCoordinator` / `org.panelweft.editor.service`** 与 **`DraftState` / `SaveAttempt` / `PendingCheck` / `org.panelweft.editor.model`**

- `DraftState` 字段：`DraftId id`；`long nextSequence`（下一个编辑号或当前号，初始 0；首次编辑后为 1）；`long lastAckedSequence`；`DraftHead lastHead`；`long lastAckedAtMillis`；`PutInFlight inFlight`（`DraftMark mark`、`Edit snapshot`、`PutPurpose`）；`boolean dirty`；`SaveStatus saveStatus`；`Problem lastProblem`；`PendingCheck check`；`boolean draftConflict`；`boolean disposed`。
- `PutInFlight`：`DraftMark mark`、`Edit snapshot`、`CompletionStage<Result<DraftHead>> pending`；同一时刻至多一个 `put` 在途，之后的新编辑排队（`queuedLatest=true`），保存期间暂停新 `put` 启动（除已发起的）。
- `PendingCheck` 保存 `Problem` 和产生该结果的原 `SaveAttempt`。原 `Write`、冻结 `Edit`、编辑次序、Session、计划身份与修订用于比较，不能直接复制旧步骤或确认令牌。只有当前未消费的重名确认才可按 §3.2.6 取 `Problem.evidence`。
- `SaveAttempt`：`OperationId opId`；`Action action`；`DraftMark submitted`；`Write write`；`Edit snapshot`；`long snapshotSeq`；`UUID plan`、`UUID step`、`Long planRevision`（独立保存均为空）；本轮确认凭据 `confirmation`；`SavePhase`（SUBMITTING/OK/CHECK/FAILED/UNKNOWN）；`Receipt receipt`；`Problem problem`；`boolean terminalApplied`；`CompletionStage<Result<Receipt>> future`（同一确认重复点击复用）。`SaveCoordinator.pendingUnknown` 在所有入口保留未决 `SaveAttempt`/原 `OpKey`/冻结快照直到终态落实并交付，不因回调返回 `UNKNOWN` 清空。
- `DraftCoordinator` 关键方法：
  - `DraftMark markNewEdit()`：递增 `nextSequence`，标记 dirty，调度暂存；返回新 `DraftMark`。
  - `void onEdit(Edit latestSnapshot)`：保存当前快照引用，调度防抖/最大周期暂存（§3.2.6 算法），保存期间只标记 `queued`，不启动新 `put`。
  - `CompletionStage<Result<DraftHead>> putNow(DraftMark mark, Edit snapshot)`：DraftService.put；回调处理按 §3.2.6 规则。
  - `CompletionStage<Result<Optional<Draft>>> read(DraftId id)`、`list(AssetId assetOrNull)`、`discard(DraftMark through)`。
  - `void onSaveStarted(SaveAttempt attempt)` / `void onSaveTerminal(SaveAttempt attempt, Result<Receipt> result)`（先由控制器按回执改绑主稿、嵌套成员、版本与结构依据，再处理后续输入）/ `void onSaveUnknown(SaveAttempt attempt)`：`onSaveTerminal` 保留 pending 未决状态直到终态落实并交付；只对匹配 `DraftId`/`sequence`/会话的冻结快照生效，丢弃旧标签/旧会话回调。
  - `CompletionStage<DraftReconcile> reconcileAfterSave(DraftMark submitted, Receipt receipt, Edit expectedRebound)`：通过 `DraftService.read` 比对同稿实际内容、基准和编辑关系；Core 已改绑同序稿且与实际内容/基准一致才复用；同序异内容不得覆盖，保留当前输入并报草稿冲突；不能仅凭 `head.sequence` 较大认定已存。
  - `void close()`：`disposed=true`，停止定时器；不发任何写命令。
- `DraftCoordinator` 不解释业务内容，只保存/恢复 `Edit` 快照；由具体控制器通过 `EditCodec` 编解码当前 `EditState`。
- 依赖：`DraftService`、`UiScheduler`、当前会话/标签存活探测回调。

**12. `SaveCoordinator` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 统一正式保存：冻结快照、生成/复用操作号、调用具体提交动作、处理四态、CHECK 确认/差异、UNKNOWN 核对、绑定改绑、pending 交付后确认 |
| 主要字段 | `Session session`；`AssetCommandService commands`；`DraftCoordinator drafts`；`PendingRecoveryCoordinator pending`；`PlanStepHandoff planStep`；`UiScheduler ui`；`SaveAttempt inFlight`（进行中）；`Map<DraftId, SaveAttempt> pendingUnknown`（未决，直到终态落实并交付）；`PendingCheck pendingCheck`（当前待确认）和 `boolean disposed` |
| 关键方法 | `save(SaveRequest)`、`confirmCheck(PendingCheck)` 与 `saveRebased(PendingCheck, Edit)` 均返回 `CompletionStage<Result<Receipt>>`。按钮、快捷键、直接调用、离开保存和计划交接统一进入 `submitChecked`，仅此处可为编辑提交分配操作号。`onResult` 处理直接返回与 `verifyUnknown` 查回的同一结果。按原键去重，`completeTerminal` 落实终态后调用 `acknowledge`，确认失败只补交付。分派、条件和恢复见 §3.2.6 F05-A5。 |
| 四态规则 | 见 §3.2.6 与 §4.1；`CHECK` 永不自动当失败；`UNKNOWN` 永不自动重提新号；`OK` 后才更新正式版本状态；`FAILED` 只在有确定结论时显示；`Lookup` 只有外层 OK 才读取内层 `outcome`，内层 CHECK 恢复冲突/重确认 |
| 依赖 | `AssetCommandService`、`ProjectService`、`DraftCoordinator`、`UiScheduler` |

**13. `PendingRecoveryCoordinator` / `org.panelweft.editor.runtime`**

| 项 | 内容 |
| --- | --- |
| 职责 | 标签页激活/重开时经 `ProjectService.pending(Optional.of(session))` 获取本项目未交付项；按动作和定位字段路由到 `ImportItemState`/手修/编辑草稿/批次显示；调用 `receipt(Query,key)` 核对原结果；终态展示并落实到对象后才 `acknowledge(scope,key,status)`；不存恢复清单、不重做写 |
| 关键方法 | `CompletionStage<Result<List<PendingOperation>>> scan()`；`CompletionStage<Result<Lookup>> verify(PendingOperation p)`；`CompletionStage<Result<Unit>> acknowledge(OpKey key, Status seen)`；`boolean matches(String action, PendingOperation p, ...)` |
| 路由 | `IMPORT_IMAGE`：按原操作键、`batch`、`resource` 匹配导入项（批量导入无编辑草稿，不依赖 `submitted.draft`）；已无内存批次时显示“历史导入未决项”；`SAVE_ASSET`/`SAVE_NOVEL`/`SAVE_SHOTS`：按 `submitted.draft` 或 `asset` 定位编辑标签（`Location.draft`/`asset`），无打开标签时项目/资料库显示待核对条目并可打开定位；`CREATE_PROJECT` 只由项目入口用 `creation` 核对，无会话 scope 用 `Optional.empty()`，且不在项目内 `pending(session)` 中 |
| 依赖 | `ProjectService`、`AssetCommandService`、`UiScheduler` |

**14. `EditorEventRouter` / `org.panelweft.editor.runtime`**

- 职责：每个标签页激活时用 `eventBus.subscribe(Optional.of(session), topics, consumer)` 订阅与自身相关的主题（`VERSION_CREATED`、`CURRENT_CHANGED`、`ASSET_STATE_CHANGED`、`LINKS_CHANGED`、`ISSUES_CHANGED`、`ORDER_CHANGED`；不订阅 `TASK_CHANGED/CANDIDATE_CHANGED` 等 B 主题）；收到通知后在 FX 线程复核当前 `Session`、标签存活、视图相关性和 `Event` 去重 `id`；按需重读摘要/详情/顺序，不覆盖有脏编辑的内容；自身操作的事件只刷新展示，不重复写命令；`deactivate` 可暂停刷新（记录 pending dirty 标记，激活时重读），`close` 幂等 `Subscription.close()` 并取消界面调度。
- 关键方法：`void bind(Session session, Consumer<Event> handler)`；`void onEvent(Event e)`（去重/防抖/丢弃旧会话）；`void close()`。

**15. `EditorJobTracker` / `org.panelweft.editor.runtime`**

- 职责：保存当前标签页提交的 `Job<?>` 句柄与取消状态；把 `JobControl.report(Progress)` 转 `Workbench.showJob(JobView)`（需取得 `JobView` 由 `TaskManager.jobs` 或本地构造，实际以公共通知为准）；关闭时取消仍可取消的作业并忽略迟到完成；不创建自己的线程池（只经 `TaskManager` 或 Core 返回的 `CompletionStage`）。
- 关键方法：`<T> Job<T> submit(String label, boolean cancellable, Function<JobControl, CompletionStage<Result<T>>> work)`；`void cancel(UUID jobId)`；`void close()`。

**16. `EditUndoController` / `UndoStack` / `UndoCommand` / `org.panelweft.editor.service`（P1）**

- 职责：当前编辑会话内的文本/字段、章序、分镜序、引用选择、未提交章节/分镜增删复制操作历史；只影响草稿/内存，不调用正式历史写操作。
- `UndoStack`：`Deque<UndoCommand> undo`、`Deque<UndoCommand> redo`、`int maxDepth`（默认 200 可配置）；`UndoCommand` 为纯数据命令（`apply(EditState)/revert(EditState)`、局部前后值或完整快照的不可变引用），`EditState` 更新后返回新快照。
- 方法：`recordChange(UndoCommand)`（清空 redo）；`boolean canUndo()/canRedo()`；`CompletionStage<Result<Unit>> undo()/redo()`（成功应用后 `draftCoordinator.markNewEdit()` 递增序号并自动暂存；失败恢复原状态并说明原因）；`void clear()`（切换对象/项目/关闭会话清空）；`void onFormalSaveOk()`（**保留**栈，后续撤销产生新编辑序号与草稿，不回滚正式版）。无可用操作时 `enabled()` 不含 `UNDO/REDO`，`WorkspaceTab.execute` 拒绝。

**17. UI 贡献与标签页类（`org.panelweft.editor.ui` / `.ui.contribution`）**

下表保留原模块包声明。UI-01B 使用 `LibraryNavigation` 挂接公共资产库，项目导航、项目工具和项目列表标签只记录原设计。原有工具的挂载位置及关闭时机见 §4.5。

| 类 | 职责 | 关键行为/字段 |
| --- | --- | --- |
| `ProjectNavigation` | `NavigationContribution` | `key="asset-editor.projects"`, `label="项目"`, `visible(session)=true`, `destination(session)=Location(PROJECTS, null, ...)`；不新建窗口 |
| `LibraryNavigation` | `NavigationContribution` | `key="asset-editor.library"`, `label="资料库"`, `visible(session)=session.isPresent()`, `destination=Location(LIBRARY, session.orElse(null), ...)` |
| `ProjectToolPaneProvider` | `ToolPaneProvider` | `key="asset-editor.project-tools"`, `supports(target)=target.view()==PROJECTS`；面板：最近项目、新建项目、待核对项入口（不复制恢复清单） |
| `LibraryToolPaneProvider` | `ToolPaneProvider` | `key="asset-editor.library-tools"`, `supports(target)= (view==LIBRARY 或 view==EDIT)`；面板：类型切换、检索框、新建设定/脚本/分镜/原文、导入图片、待核对/草稿提示、编辑器章节/分镜大纲（按当前标签内容提供） |
| `ProjectsTab` implements `WorkspaceTab` | 项目选择/新建/切换 | 持有 `ProjectEntryController`；`content()` 为 `ProjectListPane`+`CreateProjectPane`+`PendingRecoveryPane`（新建/待核对内嵌）；`dirty()` 仅在新建表单有未提交输入时提示；按契约离开项目时不当作正式草稿，可 `CLEAN` 但放弃输入需提示。本设计：项目页新建表单不是项目正式修改，可在填写时提示放弃；`requestLeave` 对本页返回 `CLEAN` 不阻止切换，仅若创建/打开操作在途/UNKNOWN 时 `CANCEL` 并要求核对；`execute` 返回 `STATE_CONFLICT`（无保存/撤销） |
| `LibraryTab` implements `WorkspaceTab` | 项目资料库、详情/预览、批量导入/手修子页 | 持有 `AssetBrowserController`、`ImageImportController`、`HandEditController`、`PreviewLoader`、`EditorEventRouter`；主布局左侧类型/搜索/列表，右侧详情/操作；子页在标签内容区内切换（不另开主窗口）；`dirty()` 为存在未提交批量项/手修/预览输入？批量导入成功项已正式提交不脏；存在准备中/待确认/未提交手修/未完成导入项返回 true（离开需处理）；否则 false；`requestLeave` 见 §4.4；`close` 幂等释放订阅/预览/未消费准备，不撤销成功项 |
| `EditTab` implements `WorkspaceTab` | 按 `Location`/详情 kind/draft 打开对应编辑面板 | 面板含设定、原文/章节、脚本、分镜、外部手修；持有对应 `EditorController`、`DraftCoordinator`、`SaveCoordinator`、`EditUndoController`、`EditorEventRouter`、`PlanStepHandoff`；`dirty()` 委托状态；`enabled()` 含 `SAVE`（dirty 且可写且没有阻断冲突/UNKNOWN 且计划上下文可保存时）以及 P1 `UNDO/REDO`（可撤销/重做时；只在本次会话）；`execute(SAVE/UNDO/REDO)` 走对应控制器；首存成功后按 `Receipt.versions`/`Binding.local` 与 `saved.asset` 更新自身 `Location`（外壳重读按新键复用）；`requestLeave`/`discardConfirmed` 见 §4.4；`close` 幂等释放定时器/订阅/草稿回调/预览/准备（不主动释放已由 Core 保护的草稿） |
| `EditorDialogs` | 内嵌确认/提示构造 | 调用 `Workbench.confirm(title,prompt)` 做是/否确认；`notifyUser(message, Optional<Problem>)`；复杂选择用标签内容区 `DialogPane`/侧面板覆盖层，不创建新 `Stage` |

**关键方法签名（控制器级，供编码直接落地）**

| 类 | 方法 | 输入 | 返回/异常 |
| --- | --- | --- | --- |
| `SaveCoordinator` | `save(SaveRequest req)` | 编辑意图与所属草稿，不能由上层指定操作号或步骤 | `CompletionStage<Result<Receipt>>`。未决只核对原键，同次在途返回同一 future。局部检查未通过不产生 Core 写入或回执 |
| `SaveCoordinator` | `confirmCheck(PendingCheck check)`、`saveRebased(PendingCheck check, Edit edit)` | 选中冲突与用户确认的处理方式 | 回到 `submitChecked` 核对当前计划、所见快照和确认依据。合法同名确认只取对应 `Evidence`，重定基准不带旧证据 |
| `DraftCoordinator` | `putNow(DraftMark, Edit)` | 同一 `DraftId` 递增序列的完整快照 | `CompletionStage<Result<DraftHead>>`；从不抛网络异常，业务失败以 Result 完成 |
| `DraftCoordinator` | `restore(DraftId)` | 当前会话中的草稿号 | `CompletionStage<Result<Optional<Draft>>>`；`Optional.empty` 表示无可恢复稿，读失败为 `FAILED` |
| `ImageImportController` | `submitOne(ImportItemState,ImportBatchState,Evidence)` | 已 `prepare` 项 | `CompletionStage<Result<Receipt>>`；调用方更新 `ImportItemState`（FX 线程） |
| `HandEditController` | `save()` | 已加载目标/基准/准备（可为空但须同稿草稿保护） | `CompletionStage<Result<Receipt>>`；成功后应用绑定并结清准备；计划上下文失效时不进入保存 |
| `AssetSearchModel` | `reload(Filter)` | 新条件 | 无返回；完成时经回调通知 UI；旧请求结果丢弃 |
| `ShotEditorController` | `save()` | 完整 `ShotOrder` | `CompletionStage<Result<Receipt>>`；`OK` 更新 order revision 与绑定；`CHECK/STRUCTURE_CONFLICT` 保留本地 |
| `NovelEditorController` | `save()` | 完整 `NovelEdit` | `CompletionStage<Result<Receipt>>` |
| `EditUndoController` | `undo()/redo()` | — | `CompletionStage<Result<Unit>>`；同步状态更新后安排暂存 |

#### 3.1.9 应说明的问题与限制

1. **A 没有专属表/迁移**：不建空表、不写项目库、不使用 persistence；所有正式数据以 Core 服务返回为准。重开恢复只经 `ProjectService.pending`、`AssetCommandService.receipt`、`ProjectService.creation`（仅创建）和 `DraftService`，不另存恢复清单或本地草稿文件。
2. **正式 ID 不可由 A 生成**：A 只为新项目在首次创建确认时生成 `ProjectId`（契约明确创建向导生成），为编辑对象生成 `DraftId`、为正式写生成 `OperationId`、为批量导入生成 `UUID batch`，为界面查询生成 `Query.request`；批量导入项与本地行不发送 `DraftId`/`DraftMark`；正式 `AssetId/VersionId/ResourceId/PreparationId` 全部来自 Core。
3. **同名与换版**：项目允许同名，按 `ProjectId` 区分；资产同项目同类重名由 Core 权威检查返回 `CHECK/DUPLICATE_NAME`，A 不本地预判阻断，也不自动覆盖；不同名/不同类的资产由 `AssetId` 分行。参考图关联固定具体 `Ref`，上游素材出新版不改变已保存引用。
4. **格式差异**：`ResourceService.prepare` 按实际解码返回 `extensionMismatch`；A 必须展示实际格式与文件名差异后才能传 `formatSeen=true` 提交导入。对 `AssetEdit`（手修）没有 `formatSeen` 字段，A 同样在提交前提示并由用户确认；不因扩展名放行伪装图或拒绝真实格式。未拿到 `PreparedImage`（失败/未知）不提交。
5. **准备与草稿资源保护**：每个成功 `prepare` 有独立 `PreparationId`；同图复用 `ResourceId` 不复用准备号。暂存不消费有效准备；暂存成功后可显式 `release(preparation)`，草稿已建立资源保护。无准备正式保存必须先核对同一 `DraftId`、同一 `DraftMark` 当前次序的暂存成功及资源保护，图像/次序变化须先成功 `put`。A 不直接删除原件或共享资源；`release` 只释放本会话指定准备，消费后重复释放返回 DONE；`RESOURCE_BUSY`/提交中可能表示仍受保护，A 保留并在原操作核对/终结后重试或交由 Core 回收；预算/占用失败不当作原件损坏、不登记 `BROKEN`。
6. **只读/无权限/停用**：核心返回 `readable/writable`、`Ability`、`Access`、`active`；A 用文字显示原因，只读时禁用保存入口但保留浏览/预览，最终仍由 Core 拒绝；参考图新增要求 `selectable && AVAILABLE`，已有失效引用保留显示并允许解除/改选，不自行清空或删除。
7. **大量图片/长任务**：批量导入逐项准备/提交、严格单项串行、JavaFX 线程不阻塞；进度仅在能确定总量时显示数字/百分比，否则显示当前阶段和已完成项数。预览按选中项加载、单活、按解码后字节数有界缓存（初值 64 MiB）；图片解码/缩放只在后台线程，句柄与流在完成/异常/取消/迟到时后台关闭并交还 `DecodeBudget`；`INVALID_ARGUMENT`（单图超限/尺寸非法）与 `RESOURCE_BUSY`（并发预算不足）可重试且不当作损坏。
8. **不能解决的技术风险与实测项**：`DecodeBudget` 总额与单边/像素阈值、缓存与并发参数、`DraftService` 交错时序和真实进程恢复、整书 N/M/B/C 场景与计划步骤时序需按组长 J19～J24、真实 Core 联调实测；A 不替代 Core 的资源回收/恢复协调器。
9. **模板“视图和触发器/存储过程”不适用**：A 无数据库视图/触发器/存储过程；错误处理以 `Result/Problem` 为准，错误码表见 §4.7，不在前端仅弹窗了事。

#### 3.1.10 界面设计与说明

界面仅画模块 A 标签页内部布局，全部放入工作台主区域；不新增主窗口/全局菜单栏。颜色只作辅助，所有状态有文字。 资产列表只有一个主列区，单击选项后共用详情区才读详情。设定、脚本、分镜和手修按引用用途复用同一版本选择器，不为每行创建预览。

**F04-UI1 项目列表与新建（`ProjectsTab`）**

```text
项目列表                                              [新建项目]
┌──────────────────────────────────────────────────────────────┐
│ 星港 · 项目标识 550e8400-…     简介……  可读写    [打开]       │
│ 星港 · 项目标识 9f1c2a10-…     简介……  只读      [打开]       │
└──────────────────────────────────────────────────────────────┘
当前项目：星港（550e8400-…）   [切换/打开其他项目]
待核对（初始化来自 ProjectService.pending(Optional.empty()) / creation）：初始化 2026-12-24… [核对] [重试读取]
新建项目：名称* [去空白后非空] 简介 [可选] 目录 [选择目录] [创建并打开] [取消]
错误：名称不能为空（定位名称栏）/ 创建结果待核对：保留原表单，经 creation 核对且不重复创建；自动打开由 app 统一协调，取消/失败保留原工作区
```

交互：空名称定位名称栏并聚焦；创建失败保留输入；创建按钮在结果未知时显示“核对初始化”，不生成新项目；同名项目都列出完整 `ProjectId` 文本（可显示短前缀 + 提示完整值，作为显示层处理，最终标识以 Core 返回为准）。打开/切换时当前项目有未保存修改，走 §4.4 离开保护；目标载入失败留在原项目并显示“重试/取消”，不使用空白窗口。

**F04-UI2 资料库与资产详情（`LibraryTab`）**

```text
当前项目：星港（550e8400-…）  可编辑 / 只读    [导入图片…] [追加手修稿…] [导入原文…] [新建：角色 场景 道具 脚本 分镜]
类型：[全部][原文][角色][场景][道具][脚本][分镜][素材][画格]  按名称查找 [________] [查找] [清空]  [ ]显示停用
┌──────────────────────────────────────────┬────────────────────────────────────────┐
│ 名称        资产标识短码  类型  当前/总数 状态              │ 详情 / 预览（只读）                      │
│ 小安        7f3a…         角色   v2 / 3    可用              │ 缩略图/占位（原因 + [重试]）              │
│ 小安        91c2…         角色   v1 / 1    停用·问题         │ 名称、完整资产标识、类型、当前版号/版本总数 │
│ 校服参考图  I-05…         素材   v1 / 2    可用              │ 描述/正文；参考图列表（名称+标识+具体版本）│
│ …按需加载更多                                             │ [打开编辑] [关联参考图]（按类型） [新建分镜…] │
└──────────────────────────────────────────┴────────────────────────────────────────┘
页脚：加载中… / 无匹配结果，请调整类型或名称 / 加载失败：原因 [重试] / 尚有更多 [加载更多]
浮层/子页：导入图片面板、手修稿面板、待核对项面板、草稿恢复面板（均在当前标签内容区内）
```

状态与控件：类型/搜索变更发出新 `Query.request`，旧结果迟到不覆盖；翻页沿用同一查询与 revision；查询失败保留旧页并显示失败条；无数据成功显示空状态。选中资产读取详情/版本，详情区按 kind 显示：
- 角色/场景/道具：描述、参考图列表（名称+资产标识+版本号），选中一项后可等比预览大图/改选/解除（待保存可撤销），`[保存]` 启用状态由 dirty 决定；
- 原文/章节：显示章节目录与正文入口（打开 `EditTab`）；脚本/分镜：显示摘要/正文与引用入口（`打开编辑`/`生成`入口为 B，不在 A 画）；图片素材/画格：缩略图/预览占位，停用/失效文字标签；手修追加按钮选择目标画格；
- 版本选择：显示 Core 返回的当前版/历史版；不可用版本/资源失效显示原因，不能把当前版当历史版。

**F04-UI3 设定编辑与参考图选择（`EditTab` 内 `SettingsEditorPane` + `ReferencePickerPane`）**

```text
角色设定：小安（7f3a…）  当前版本 v2 / 共 3 版   状态：未保存（草稿已暂存 seq 4）
类型：角色（创建后不可改；需要其他类型请新建档案）
基本字段：名称* [小安          ]  描述 [外貌/环境/用途……                    ]
参考图 [添加/选择参考图…]
已关联：校服参考图 v1、校服参考图 v2（已选）
选中项：名称、资产标识、具体版本 v2，按需显示一张缩略图或占位
[查看大图] [更换] [解除*]
待保存变更：参考图待解除（可取消）      [保存] [放弃修改…]
```

参考图选择器子页：

```text
选择参考图（当前项目：星港）  类型：[图片素材]  名称 [________] [查找] [清空]
┌──────────────────────────────────────────────────────────────┐
│ 名称      资产标识  类型  具体版本  状态/不可选原因  选中后预览 │
└──────────────────────────────────────────────────────────────┘
[查看所选版本大图] [选定] [取消]
加载中… / 无匹配 / 读取失败：原因 [重试] / 版本列表：v2 当前、v1 历史（不可选时显示原因）
```

行为：名称空白本地阻止并定位；重名由保存结果 `CHECK` 触发可取消确认（显示 matches 的名称/ID/当前版，确认后新号+Evidence，取消保留编辑）；参考图添加只允许可选且可读版本，预览失败只影响该位置（占位/原因/重试），不丢其他字段/已选图；解除先标“将解除（待保存）”可取消，保存成功后才提交；上游素材出新版默认不替换当前引用，必须显式“更换”选具体版；取消/关闭前走离开保护。

**F04-UI4 批量图片导入（`ImageImportPane` 内嵌子页）**

```text
导入图片（PNG / JPEG）
方式：(•) 作为素材 IMAGE  ( ) 作为新画格 FRAME        （追加手修稿请走独立入口）
文件列表：                                                  [多选文件…] [清空]
┌─────────────────────────────────────────────────────────────────────────────┐
│ ☑ ref_01.png   名称[ref_01     ] 来源备注[可选] 变更说明[可选] 状态：已完成 v1 │
│ ☑ page_02.jpg  名称[page_02    ] …                             状态：已完成 资产ID… v1  │
│ ☑ fake.png     名称[fake       ] …                             状态：失败：不是有效 PNG/JPEG │
│ ☑ renamed.png  名称[renamed    ] 真实格式 JPEG（扩展名 .png）   [差异确认] 状态：待确认格式 │
└─────────────────────────────────────────────────────────────────────────────┘
批次进度：已处理 3 / 4，成功 2，失败 1，正在确认 1，待核对 0，未开始 0    [取消剩余] [关闭]
结果提示：成功项已保留可浏览；失败项原因：…；待核对项：[核对]（停止等待不会撤销已成功项）
```

行为：一批一种类型，开始后 `batchId` 固定；每行独立状态/名称/备注/准备/操作；格式差异行必须点 `[差异确认]` 才提交；失败行（含预算超限/`RESOURCE_BUSY` 临时忙）保留原因，修正后重新确认准备，不当作损坏；取消剩余只阻止未开始项，当前项正常收尾，已成功项保留；导入期间工作台可继续浏览、查找、预览；`待核对` 项显示阶段与原操作（显示“核对原操作”，不显示新保存按钮）；关闭前若有未提交/待核对项走离开保护。 文件选择器一次多选，开始后锁定本批名单。样例最后一项已开始，取消剩余禁用。最终汇总遵循 F04-A4。

**F04-UI5 外部手修稿登记（`HandEditPane` 内嵌子页）**

```text
追加外部手修稿
目标画格：[甲（甲…） v2 当前 ▼]   原稿基准版本：[甲 v2 / 可查看历史版本 ▼]   状态：未保存（草稿已暂存）
文件：手修.png  真实格式 PNG / 2000×1500  扩展名一致（若不一致显示：[格式差异确认]）
名称* [甲            ]  来源备注 [可选]  变更说明 [可选]
原稿预览：缩略图/占位（不可读时显示原因，不阻止仍可查看版本身份）
实际引用（可选，不自动继承原稿）：[添加引用…]  角色 小安 v2 [移除] / 无已知引用
[保存] [取消并释放准备]   保存中… / 冲突：基础版本已更新 [查看当前稿] [重定基准…] [取消保存] / 结果待核对 [核对]
```

行为：目标/基准从正式数据读取，修改目标或基准使旧准备/基准失效并重新确认；文件准备失败不进入保存，`extensionMismatch` 需在保存前展示并确认；暂存不消费有效准备，暂存成功后可释放该准备（此后保存须核对同稿 `DraftMark`/资源保护）；实际引用可选、默认空、不自动继承原版，按表 F05-2 类型/用途校验；保存结果按四态显示；冲突保留本地文件与输入，查看当前稿只读，重定基准须用户确认且旧版保留；等待核对时所有保存入口阻断新号提交，`取消并释放准备` 仅在确定未提交/失败时释放成功，UNKNOWN 时提示占用仍保留。手修稿面板可独立于批量导入；`EditTab` 中通过 `Location.draft` 恢复草稿时显示“已恢复，基准为 v?，当前已变”提示。

---

### 3.2 F05 小说改编编辑器

#### 3.2.1 模块编号

`asset-editor · F05 小说改编编辑器`，主责需求 A02、A03、A06、A07、A08、A11、A12、A13、A14；Maven 模块 `asset-editor`（`org.panelweft.editor`）。

#### 3.2.2 功能描述（范围与优先级）

F05 把本地 UTF-8 小说原文导入为可追溯的原文/章节资产，在编辑器中整理章节、编写脚本和有序分镜，选择具体版本引用，并通过统一草稿与保存机制保护编辑内容。优先级：除 A02 条内“离线自动分章”与 A13、A14 为 P1 外，其余为 P0。

| 子功能 | 需求/优先级 | 范围内 | 范围外 |
| --- | --- | --- | --- |
| 原文导入与章节编辑 | A02（单章 P0，离线分章 P1）、A03（P0） | 严格 UTF-8 读取、BOM 处理、保留段落换行、非空校验、读取进度/取消；整篇单章默认“第一章”可改名与备注；P1 独立标题行离线识别、候选预览、纠误/改名/边界调整/回退单篇、序言与未归属文字保留；整书事务提交、章增删改名调序校对、旧版保留 | AI 分章、多级卷章、任意拆并工具（P2）；Core 章节/组合存储实现；B 页面 |
| 脚本编辑 | A06、A08（P0） | 新建/修订脚本；名称非空、剧情/动作/对白至少一项非空；可选整部原文具体版或章节具体版作为来源（保 `sourceNovel`/`chapterIndex`）；引用角色/场景/道具具体版本（允许合法历史版）及备注；保存/冲突 | 原文被脚本回写、自动从剧情推断引用（Core/用户）；生成（B） |
| 分镜编辑与编排 | A07（P0）、A14（P1） | 分镜名称、画面描述/动作/对白（可空显示待补充）、可选脚本具体版与其它制作引用；读取全项目唯一 `SHOTS` 顺序；全序调序（按脚本筛选仅可查看）；P1 复制（独立本地身份/新 AssetId）与安全移除（先 `usage` 查引用方并确认，只从当前编排移除）；完整 `ShotOrder` 提交、结构冲突 | 脚本顺序表（禁止）、页面（B）、自动拆分/跨项目编排 |
| 编辑会话与草稿 | A11、A12（P0），A13（P1） | 每编辑对象稳定 `DraftId`+递增编辑次序；防抖+周期自动暂存；恢复最近成功稿并标未保存/基准比对；正式保存按点击快照、四态、重名 CHECK、版本/结构冲突、未知回执核对、保存后继续编辑改绑；离开保护；P1 会话撤销/重做（文本字段、章序、分镜序、引用、未提交增删复制），不回滚正式历史 | 本地第二套草稿库、跨会话撤销历史、Core 正式历史/版本管理（组长） |

#### 3.2.3 与本模块相关的代码表和表

同 F04，A 无自有数据库表；F05 相关数据均为 Core 所有。重点差异如下（字段/所有权见表 F04-1，不重复）：

| 名称 | 所有者/存储 | 主要字段/约束 | 本模块操作 |
| --- | --- | --- | --- |
| 原文/章节（D02/D07） | Core | `Kind.NOVEL` 资产/版本；`NovelContent(source, chapters=List<ChapterEntry(chapter Ref,title)>)` 锁定该组合的章版 M；`Kind.CHAPTER` 章版本，正文 `TextContent`；章资产另有独立当前版 C | `summary(章资产)` 读独立当前版 C；`chapters(query,N)`/`detail(N)` 读组合章版 M；`detail(M)` 读正文；`saveNovel` 提交整书；只通过 Core 版本动作切章/恢复，A 不直接改章指针 |
| 脚本（D07/D08） | Core | `TextContent(text=剧情, action=动作, dialogue=对白)`；`Link` 引用具体版本；`Use.SOURCE` 可带 `sourceNovel=novelRef, chapterIndex`；`Use.SCRIPT` 只在分镜 | `detail/versions` 读；`AssetCommandService.save(AssetEdit)` 提交 |
| 分镜（D07/D08） | Core | `Kind.SHOT`；`TextContent(画面描述, action, dialogue)`；`Inputs` 完整引用集合（`Use.SCRIPT` 最多一条；角色/场景/道具引用可带 note）；项目唯一 `Order(SHOTS, revision, List<AssetId>)` | `order(query, SHOTS)` 读全序；`saveShots` 提交 `ShotOrder`；`usage(asset)` 在移除前查使用方 |
| 草稿（D06） | Core | `Draft` 的 `Edit` 可为 `NovelEdit`（整书组合暂存，含 N、章 local/B、顺序、removed）、`AssetEdit`（已有分镜正文/设定/脚本等单独暂存）、`ShotOrder`（编排/新增/副本/移除结构暂存）；`DraftMark(draft, sequence)` 递增；`DraftHead.kind/base/savedAt` | `DraftService.put/list/read/discard`；A 内存维护 `EditState` 与序号；`ShotOrder` 草稿按结构依据与 `Binding.local` 改绑成员，已有分镜正文用单独 `AssetEdit` 草稿 |
| 回执/未决（PI-09/14） | Core/app | `OpKey(project, SAVE_NOVEL/SAVE_SHOTS/SAVE_ASSET/FEEDBACK, OperationId)`；`Receipt.versions` 的 `Binding(local,saved,versionNumber)` 用于主稿与嵌套章/分镜改绑；`structureRevision` 返回结构修订 | `receipt/pending/acknowledge`；不另存清单 |

**事务归属**：同 F04 §3.1.3。`NovelEdit` 整书（原文、变化章版、组合顺序、影响与回执）以及 `ShotOrder`（完整顺序、成员内容/新副本、移除、影响与回执）均由 `StructureService.saveNovel/saveShots` 在 Core 项目写入器的一个事务内原子提交；A 不拆分事务、不先写一部分章节/分镜，也不在 A 侧拼接跨服务事务。草稿 `put/discard` 不产生正式版本或长期操作回执，仍按项目/草稿事务持久化。

**表 F05-1　F05 本地关键状态字段**

| 状态类 | 主要字段 | 约束/生命周期 |
| --- | --- | --- |
| `NovelEditState` | `DraftId draftId`；`long sequence`；`boolean firstImport`；`String name`；`String source`（仅首导导入文本，后续为 null）；`Ref baseN`（整书编辑基准 N）；`Ref currentNovel`（编辑时读到的现行原文 Ref，用于对照/冲突提示）；`List<ChapterDraft> chapters`；`Set<AssetId> removed`；`String sourceNote/changeNote`；`int selectedChapter`；`SaveStatus` | `firstImport=baseN==null`；`source` 去 BOM 后完整原文，只读保留；`chapters` 顺序即目标顺序；编辑基准四个值分工见下；从历史整书继续须先对照现行组合或由核心视图切回/恢复后重读，不把历史组合直接当现行组合提交；历史组合只读展示，不自动跟随当前版 |
| `ChapterDraft` | `DraftId local`；`AssetId assetId`（已有章；新章 null）；`Ref M`（N 组合锁定的章版）；`Ref B`（本章编辑基准）；`Ref C`（章资产独立当前版，打开/恢复时另查 `summary(assetId)`）；`String title`（`strip()` 后非空）；`String body`；`Span original`（首导 UTF-16 左闭右开）；`boolean removedPending` 或从列表移出并记录在 `removed` | 首次导入区间连续覆盖 `[0, source.length())` 不重叠；调序只改列表顺序；未改且 B=M（标题正文同 M）复用 M，即使 C 已变，纯调序只增书版；改章/换版 B≠C 先 CHECK `Change(B,C)`，用户可选保留 M、对照后采用 C 或明确重定 B=C；不得静默跟随 C；移除仅退出新编排并进入 `removed`，章资产/指针不动；草稿保留 N、各章 local/B、完整顺序与 removed，重开按 N 还原 M 并另查 C，独立切章不自动改写草稿基准 |
| `SplitProposal` / `TitleMatch` | `String source`；`List<SplitChapter>`（`Span span`、`String title`、`String body`、`TitleMatch matchedLine`）；`boolean singleChapterFallback`；`Span preambleSpan`；`boolean separatePreface` | 只在导入预览阶段存在；用户调整/确认后转为 `NovelEdit` 的 chapters+source；不得修改 `source` 字符 |
| `TitleMatch` | `int lineStart`、`int contentStart`、`int contentEnd`、`int lineEnd`（UTF-16 区间，`lineEnd` 含原换行符）；`String rawLine`；`String title`；`RuleId rule` | `lineStart..lineEnd` 在 UTF-16 索引上合法且整取 CRLF/代理对；`title` 来自 `rawLine.strip()`，只匹配独立行 |
| `ScriptEditState` | `DraftId draftId`；`long sequence`；`Ref base`；`Long baseLinkRevision`；`String name/plot/action/dialogue`；`SourceSelection source`（NONE/WHOLE_NOVEL/CHAPTER）；`List<ReferenceSlot> references`；`List<UndoCommand> undo/redo`（P1）；`String sourceNote/changeNote`；`SaveStatus` | `source=CHAPTER` 保存 `sourceNovel Ref`、`chapter Ref`、`chapterIndex`（0 起）与展示标题；引用位置稳定 |
| `ShotEditState` / `ShotOrderSnapshot` | `DraftId orderDraftId`；`long orderSequence`；`long orderRevision`；`List<ShotRow> rows`；`Ref filterScript`；`ShotFilterMatch filterMatch`；`DraftId selectedLocal`；`List<Removal> pendingRemovals`；`SaveStatus` | 编排/新增/副本/移除使用 `orderDraftId` 的 `ShotOrder` 草稿（DraftHead.kind=SHOT、base=null，依据在 `ShotOrder.revision/members.base/removed，filterScript=null`）；已有分镜正文/引用修改另用每行 `contentDraftId` 的 `AssetEdit` 草稿（DraftHead.kind=SHOT、base=行当前 Ref）；两类草稿分开暂存、正式保存合并为完整 `ShotOrder`；`rows` 顺序即本地目标序，保持选中身份；`ShotRow` 含 `DraftId local`（成员身份，已有分镜内容草稿用其 `contentDraftId`）、`DraftId contentDraftId`（已有资产专用，恢复时按资产查草稿）、`AssetId assetId`（新稿 null）、`Ref base`（新稿 null）、`Ref copiedFrom`（副本可选）、`boolean dirty`、`boolean newOrCopied`、`boolean removedPending`；`filterMatch` 仅用于展示，绑定 `orderRevision` 与所选脚本版本，不写入草稿 |
| `ShotFilterMatch` | `long orderRevision`；`Ref filterScript`；`List<AssetId> fullOrder`；`List<AssetId> matches`（全序中的有序子集）；`boolean valid` | 仅当当前 `order.revision`、成员/当前版/核实脚本归属未变时有效；事件/重读后作废 |
| `UndoStack`/`UndoCommand` | `Deque<UndoCommand> undo/redo`；`int maxDepth`；每条命令的记录序号与不可变前后快照/差异 | 只属于当前编辑会话；切对象/项目/重开清空；新编辑清空 redo；不持久化 |
| `LeaveConsent` | `DraftId draftId`；`long consentSequence`；`Leave choice`；`long createdAt` | 用于 `discardConfirmed` 拒绝旧答复丢弃新编辑 |

#### 3.2.4 输入信息

**原文导入与章节编辑**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| TXT 文件 | `Path`（授权路径） | 文件选择器 | 非空可读；按严格 UTF-8 流式受控读取解码（`CodingErrorAction.REPORT`）；首个 BOM 仅作编码标记去除；保留段落与所有换行字符；去 BOM 后非空（含至少一个非空白字符）；含 NUL/控制字符按纯文本数据展示，不执行；单个原文字节/字符超配置硬限额时明确失败，不截断；非法字节/GBK 解码失败停止，不产生资产 |
| 原文名称 | `String` | 用户输入 | `strip()` 后非空；保留大小写；默认取文件名去扩展名？界面可预填，用户确认；首导保存名 |
| 导入模式 | `SINGLE_CHAPTER`（P0）/`AUTO_SPLIT`（P1）/`EDIT_PREVIEW` | 用户选择 | 无标题或识别失败回退单章；取消预览不调用保存 |
| 来源/变更备注 | `String sourceNote/changeNote` | 用户输入 | 各可选；空白转 null；首导的备注随批新章？契约：原文首导两项备注随本批新章；后续随本次新建的原文及章版保存；A 在 `NovelEdit` 顶层填写，由 Core 处理 |
| 分章规则参数 | 内置规则集（固定） | 本地 `ChapterSplitPlanner` | 仅识别独立标题行；示例规则见 §3.2.6；不读取/不调用 AI，不自定义脚本；规则失败回退单章 |
| 预览调整 | 标题改名、指定/取消标题行、切分/合并边界、切回整篇、是否独立序言 | 用户操作 | 所有调整在 `source` 的 UTF-16 区间上操作，保持连续覆盖、不修改 `source`；空标题/非法边界阻止对应调整 |
| 章节标题 | `String` | 用户输入 | `strip()` 后非空；空标题定位该章 |
| 章节正文 | `String` | 用户输入 `TextArea` | 纯文本可空串；保留换行；不执行标记/脚本 |
| 章节顺序 | `List<ChapterDraft>` | 用户上移/下移 | 完整有序列表；正文随章节；新章本地 `DraftId` 且 B=null（不得借空 B 冒充旧身份）；已有章按 AssetId 保留 `M/B/C`，提交完整有序章节 |
| 移除章节 | `Set<AssetId>` | 用户删除并确认 | 仅移出新编排，旧版/旧引用保留；待保存前可撤销；`removed` 必须包含所有旧成员中不在新列表的章节 |
| 编辑基准（整书/章版四值） | `N=NovelEdit.base`；`M`=N 组合锁定章版；`B=ChapterEdit.base`；`C`=章资产独立当前版 | 打开：`summary(novel)`、`chapters(N)`/`detail(N)`、`detail(M)`、`summary(章资产)`；恢复草稿：按 N 重算 M 并另查 C | N 须等于原文当前 Ref，否则 CHECK `Change(N,current)`；从历史整书继续须先对照现行组合或明确切回/恢复后重读并按 AssetId 核对成员；未改且 B=M 复用 M；改章/换版时 B≠C 整单 CHECK `Change(B,C)`，用户可选保留 M、对照后采用 C 或明确重定 B=C 后保留本地修改另存；B=C 且内容等于 C 不增章版，否则新建章版；任一冲突整单不写并保留完整章序/正文；`original Span` 只在首次导入提供 |
| 草稿标记 | `DraftMark(DraftId, long sequence)` | 本地 `DraftCoordinator` | 同一 Novel 编辑会话 `DraftId` 稳定；每次文本/标题/顺序/增删/撤销/重做递增 |

**脚本编辑**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 名称 | `String` | 用户输入 | `strip()` 非空；同类重名 CHECK 可确认 |
| 剧情/动作/对白 | 3 个 `String` | `TextArea` | 至少一项 `strip()` 非空；映射 `TextContent(text=剧情, action=动作, dialogue=对白)` |
| 原文来源 | `SourceSelection` 可选 | 参考/来源选择器 | 不选=无；整部：具体原文版 `Ref`（`Kind.NOVEL` 具体版），`Link(input=novelRef, use=SOURCE, position="source", sourceNovel=null, chapterIndex=null)`；单章：先核对其所属书版与章序，再 `chapters(query, novelRef)` 列章，选 `ChapterEntry`，`Link(input=chapterRef, use=SOURCE, position="source", sourceNovel=novelRef, chapterIndex=该版中0起序位)`；章节不存在/章序不匹配时本地阻止并提示；不自动改用最新；脚本来源 `SOURCE → NOVEL/CHAPTER` |
| 引用列表 | `List<ReferenceSlot>` | 引用选择器 | 按用途与目标类型选择（完整映射见表 F05-2）：脚本/分镜可引用 `CHARACTER/SCENE/PROP` 具体版，脚本/分镜/手修画格可按条件引用 `MATERIAL → IMAGE/FRAME`，每项具体 `Ref`、对应 `Use`、稳定 `position`（`ref-N`）、可选 `note`；允许合法历史版；跨项目/不存在/类型不符由 Core 报错，自引/成环展示闭环并保留输入；A 不按名称推断；不以当前公共 Fake 较窄支持范围限制正式业务 |
| 备注/基准 | `sourceNote/changeNote`；`base/baseLinkRevision` | 用户/打开 | 同 F04；保存按点击快照 |

**分镜编辑与编排**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 分镜名称 | `String` | 用户输入 | `strip()` 非空；新建/副本名称默认/可改；重名 CHECK 可确认 |
| 画面描述/动作/对白 | 3 个 `String` | 用户输入 | 均可空串；全空显示“待补充”，仍可保存（名称非空）；映射 `TextContent(desc, action, dialogue)` |
| 脚本关联 | 可选 `Ref`（`Kind.SCRIPT` 具体版） | 脚本版本选择器 | 每分镜最多一条 `Use.SCRIPT`，`position="script"`；可不选；指定历史版可用；不自动随当前版变化 |
| 其它引用 | `List<ReferenceSlot>` | 引用选择器 | 角色/场景/道具具体版 `CHARACTER/SCENE/PROP`；素材/画格按条件 `MATERIAL → IMAGE/FRAME`（见表 F05-2）；同脚本约束 |
| 编排阅读 | `Order(SHOTS, revision, members)` | `StructureService.order(query, SHOTS)` | 全项目唯一有序列表；A 不另存脚本顺序表；`order.revision` 为提交依据 |
| 完整目标顺序 | `ShotOrder.revision, members, removed, filterScript` | 本地编辑 | `members` 必须覆盖项目完整顺序（除 `removed` 集合）；成员不重复、不跨项目；每项已有成员带 `base`（不改内容可 `edit=null`），新/副本 `edit` 必填；`edit.base` 与成员 `base` 一致；首版 `filterScript=null`，P0 的 `removed` 为空。筛选时不提交任何编排 |
| 筛选脚本 | `Ref filterScript`（`Kind.SCRIPT` 具体版） | 用户选择/清除 | 仅用于只读查看。按成员当前版 `effective` 中 `Use.SCRIPT` 及 `input==filterScript` 命中，修订变化后重读 |
| 复制操作（P1） | 原分镜、副本名称、插入位置 | 用户 | 副本 `ShotMember.local=new DraftId`、`base=null`、`copiedFrom=原分镜当前 Ref`、`edit=AssetEdit(SHOT, null,null,副本名,复制原内容,复制原引用,原来源备注?... )`；复制来源不自动算制作引用；位置默认原项之后可改 |
| 移除操作（P1） | 目标 `AssetId`、`Usage.revision`、确认依据 | 用户 + `DependencyService.usage` | 查询失败/UNKNOWN 停止；展示 `users`；确认后 `Removal(asset, usage.revision)`；保存前可撤销；写前 Core 复验修订/实际位置 |
| 草稿/保存 | 编排草稿 `ShotOrder` 的 `DraftMark(orderDraftId, seq)`；已有分镜正文单独 `AssetEdit` 草稿 `DraftMark(contentDraftId, seq)`；`OperationId`；计划内 `Write.step` | 本地/计划入口 | 编排/新增/副本/移除用 `ShotOrder` 草稿，已有分镜正文用单独草稿；正式提交合并完整 `ShotOrder`；`Write.submitted` 取本次冻结的顶层草稿标记（含编排/结构变更时取 orderDraft；仅一个已有分镜正文修改时取该内容草稿），各成员 `ShotMember.local` 与 `Binding.local` 改绑；计划上下文失效时阻断正式保存 |

**表 F05-2　引用用途与目标类型对应（脚本、分镜、画格、设定）**

| 所有者/用途 | `Use` | 允许输入 `Kind` | 约束与适用条件 |
| --- | --- | --- | --- |
| 脚本 | `SOURCE` | `NOVEL` 或 `CHAPTER` | 可选且最多一条；整书直接引用书版；单章引用章版并核对该书版章序，携带 `sourceNovel` 与 0 起 `chapterIndex`；不自动跟随新版 |
| 分镜 | `SCRIPT` | `SCRIPT` | 可选且最多一条，`position="script"`；可指定合法历史脚本版 |
| 脚本/分镜/手修画格（FRAME） | `CHARACTER` / `SCENE` / `PROP` | 分别仅 `CHARACTER` / `SCENE` / `PROP` | 具体版本；允许合法历史版；可填 `note` 说明用途；设置/原文/页面不使用 |
| 设定（角色/场景/道具） | `REFERENCE_IMAGE` | `IMAGE` | 具体版本；新增须 `selectable` 且通过 `detail(ref)` 核对 `IMAGE` 内容及 `AVAILABLE`，资源号取 `Detail.content()` 的 `ImageContent.resource()`；解除先可取消 |
| 脚本/分镜/手修画格（FRAME） | `MATERIAL` | `IMAGE` 或 `FRAME` | 仅用于该成稿实际使用的图像素材/画格参考；须显式用户选择具体版，`selectable` 且经 `detail(ref)` 核对类型与内容可读（图片/画格资源从 `ImageContent.resource()` 取）；不得用于设定（设定用 `REFERENCE_IMAGE`）、原文/章节或替代 `SOURCE`/`SCRIPT`；历史版可用，损坏/不可读版本禁止新增 |
| 页面（B） | `PANEL` | 画格等 | 属 B/页面事务，A 不创建/提交；A 中不提供该用途 |

> 当前公共 Fake 的 `accepts` 仅支持部分引用子集（如 SOURCE 抛 unsupported、MATERIAL 仅 SHOT→IMAGE）；正式 A 业务按本表与冻结契约/真实 Core 实现，不因 Fake 范围缩减；测试分层见 `verification-and-plan.md` §1.2、§2。

#### 3.2.5 输出信息

| 输出 | 类型/展示 | 产生时机 | 说明 |
| --- | --- | --- | --- |
| TXT 预览/分章提案 | 原文全文只读预览、读取阶段/进度/取消反馈；P1 时各候选标题、正文、边界区间（可选显示字符索引）、序言/未归属段、规则是否命中；无标题/失败回退单章提示 | 读取/识别完成 | 确认前不调用保存、不产生正式资产；纯文本展示，不执行内容 |
| 分章调整结果 | 调整后的标题/正文/边界/章序；区间连续覆盖显示；不能调整的边界给出原因 | 用户操作 | 只改预览状态，不改 `source`；取消不产生写入 |
| 原文/章节编辑状态 | 名称、整书基准 N、各章组合锁定版 M/编辑基准 B/独立当前版 C（文字显示）；编辑状态（已保存/未保存/草稿已暂存 seq/保存中/冲突/失败/待核对）；章节列表顺序、选中章标题/正文；新建/移除待保存标记 | 打开/编辑/保存/草稿恢复 | 保存后刷新绑定与版本；旧版由 Core 保留；独立切章只更新 C 并提示，不静默改 B/M 或已有组合 |
| `NovelEdit` 提交结果 | `Receipt` 的 `Binding` 列表（主稿在首、变化章成员）→ 新原文版/章版改绑；`structureRevision`（如有）；旧版仍可读；冲突 `Problem.differences`（`Change(N,current)` 或 `Change(B,C)`） | `saveNovel` 返回 | 首次导入后切换为编辑已有原文；整单失败保留完整本地调整；仅调序只增书版；移除只退出新组合，章资产/指针不动 |
| 脚本编辑状态/保存结果 | 字段校验错误定位（名称/至少一项内容/来源章节）；引用列表（名称/ID/用途/具体版本）；保存成功新版本/当前版；引用/环错误展示 `cycle`；冲突差异 | 保存/刷新 | 来源保持所选具体版；不改写原文 |
| 分镜顺序与筛选结果 | 连续显示序号（1 起）、名称、标识、状态/待补充、草稿/保存状态；筛选只读标记与返回全序入口；新/副本/移除待保存标记；引用方列表（`Usage.users`） | 读取/筛选/编辑/移除查询 | 调序不改变分镜标识/正文/引用；筛选不写入；P1 移除只移出当前编排，历史/下游保留 |
| 结构化保存结果 | 新 order revision/回执绑定（新/变更成员）；新/副本身份；结构冲突差异；移除引用方变更提示 | `saveShots` | `CHECK/STRUCTURE_CONFLICT` 保留本地完整顺序与修改；不自动重发 |
| 草稿/撤销状态 | `UNDO/REDO` 可用性（`WorkspaceTab.enabled`）；草稿恢复提示（草稿 seq/基准、当前是否已变；整书按 N 还原 M/另查 C）；计划上下文状态/阻断原因；离开确认结果 | 编辑/恢复/激活 | 撤销/重做后刷新未保存标记并安排暂存；不回滚正式历史；草稿恢复后未保存且不自动改基准 |

#### 3.2.6 算法

**算法 F05-A1　严格 UTF-8 读取与原文预处理（A02 P0/P1 共用）**

输入：授权 `Path`、`Session`、`JobControl`；输出：完整 `String source`（UTF-16）或失败。

```text
readTxt(path, control, limits):   # limits.maxSourceBytes / limits.maxSourceChars 由配置注入，初值待实测
  if !Files.isRegularFile(path) or !Files.isReadable(path): fail(INVALID_ARGUMENT/READABLE)
  if Files.size(path) == 0: fail(EMPTY)
  if Files.size(path) > limits.maxSourceBytes:
      return FAILED(INVALID_ARGUMENT, "原文超过读取限额", location="file", 明确限额值)  # 不截断
  decoder = UTF_8.newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
  open InputStream in = Files.newInputStream(path)
  reader = new InputStreamReader(in, decoder)  # 或显式 CharBuffer 分块，检查取消
  # 初始容量只是分配提示，不限制后续增长；任何上限必须显式检查并明确失败
  StringBuilder out = new StringBuilder(min(Files.size(path), 64 * 1024))
  long bytesRead = 0; long charsRead = 0
  loop:
    if control.cancellationRequested(): close; return FAILED(CANCELLED)
    read chars into buffer (8K chars); if -1 break
    bytesRead += consumedBytes; charsRead += count
    if bytesRead > limits.maxSourceBytes or charsRead > limits.maxSourceChars:
        close; return FAILED(INVALID_ARGUMENT, "原文超过读取限额", location="file")
        # 明确失败、保留上次状态，禁止截断原文/静默丢后缀
    append; report Progress("读取原文", bytesRead, totalBytes if known else null)
  catch MalformedInputException/CharacterCodingException:
    close; return FAILED(INVALID_ARGUMENT, "非 UTF-8 编码，请转换后重选")
  finally close stream
  if out starts with '\uFEFF': delete only first char  # BOM 仅编码标记，不入正文
  source = out.toString()
  if source.isBlank(): fail(INVALID_ARGUMENT, "原文为空")
  return OK(source)  # 原始段落/CRLF/LF/空白原样保留
```

- 读取在后台 `TaskManager.submit(session, "读取原文", cancellable=true, ...)` 执行；FX 线程只显示阶段/确定或不确定进度和取消按钮；取消只停止未提交的读取/预览，不产生任何项目写入。受控读取的堆/字符内存须实测（V01），超限明确失败，不截断原文。
- 严格解码器不允许替换字符；解码失败即停止并提示用户转换编码后重选；GBK/截断多字节/非法字节同样失败。
- BOM 只去首字符；其余 U+FEFF 若在正文中出现按原文保留（不批量删除）。换行不做 CRLF 归一化，保留字节解码后的原字符。

**算法 F05-A2　离线自动分章（A02 条内 P1）**

输入：`source`（去 BOM 严格解码后的 UTF-16 文本）。输出：`SplitProposal`（候选章列表或单章回退）。全程本地正则/文本规则，无 AI、无外部调用、不修改 `source`。

*行扫描与 UTF-16 区间*

```text
scanLines(source):
  lines = []
  i = 0
  while i < source.length():
    lineStart = i
    while i < len and source.charAt(i) not in {'\n','\r'}: i++   # 按 code unit 扫描，不会切 surrogate
    contentEnd = i
    if i < len:
      if source.charAt(i)=='\r' and i+1 < len and source.charAt(i+1)=='\n': i += 2
      else: i += 1
    lineEnd = i  # 含原换行符；contentEnd 排除换行
    lines.add(Line(start=lineStart, contentEnd=contentEnd, end=lineEnd))
  # 保证每个 Line 的 start/end 在 CRLF 对上整取，不出现 CR 与 LF 分属两次
```

*独立标题行规则（示例规则集，固定顺序尝试，命中即取第一条）*

设 `raw = source.substring(line.start, line.contentEnd)`，`trimmed = raw.strip()`（仅用于匹配/标题文本，原文不变）。仅当 `trimmed` 非空且整行（锚定 `^...$`）匹配下列之一才为候选标题；`trimmed` 不包含正文句内文字，行长上限 60 个 UTF-16 字符，标题部分不含句末标点 `。！？!?；;`：

| 规则 | 正则（`u` 模式，锚定整行 `trimmed`） | 示例 | 拒绝例 |
| --- | --- | --- | --- |
| R1 汉文章回 | `^第[0-9０-９零〇一二三四五六七八九十百千万两]+[章回节卷篇](?:[ \t\u3000]+[^。！？!?；;]{1,30})?$` | 第一章；第十二章 初遇；第123章；第十二回 | `他读到第三章才睡着`（不锚定失败）；`第一章写得不错。`（含句号/超范围） |
| R2 特殊篇名 | `^(?:序章\|序言\|楔子\|尾声\|后记)(?:[ \t\u3000]+[^。！？!?；;]{1,20})?$` | 序章；楔子；尾声 | `续写序章之后`（不锚定失败） |
| R3 英文 Chapter | `^(?i:chapter)[ \t\u3000]+[0-9０-９]{1,4}(?:[ \t\u3000]*[:：.\-—]?[ \t\u3000]*[^。！？!?；;]{1,30})?$` | Chapter 01；CHAPTER 12 初遇 | `chapter is long`（无数字）；句中文本 |

规则约束：

1. 只认**整行**；先 `strip()` 再匹配，因此行首尾允许空白；标题行内容整体独立成行，行内不得有第二个句子/正文；匹配失败不报错，仅视为正文，不拆分。
2. `trimmed` 用作候选标题文本（保留原大小写与字符，不改变源）；行内多余连续空白在展示标题中保留原值（或界面仅为显示折叠，不改存储标题）。
3. 识别过程按行线性 O(totalChars)，预编译正则，使用有限长度量词避免回溯爆炸；`source` 只读，不进入正则作为整段（逐行匹配）。
4. 任一行正则/索引异常视为识别失败：捕获后整体回退单章，不丢原文，不提交半成品。

*候选切分、序言与未归属文字*

```text
plan(source):
  lines = scanLines(source)
  matches = [line for line in lines if matchesTitle(line)]
  if matches.isEmpty(): return singleChapter("第一章", span=[0, source.length()), body=source)
  # 以命中标题行起点切段：每个命中标题开始一个新章候选；第一段从 0 开始
  if matches[0].lineStart > 0:
     preambleSpan = Span(0, matches[0].lineStart)  # 包含首标题前的所有文字和换行
     # 默认：并入首章正文；用户可选“单独的序言章”
  for k in 0..matches.size-1:
     spanStart = (k == 0 ? 0 : matches[k].lineStart)   # 首章包含 preamble
     spanEnd = (k+1 < size ? matches[k+1].lineStart : source.length())
     title = matches[k].title
     # 正文分离：span 内除去本标题行（含其后的换行终止符）
     body = source[spanStart .. matches[k].contentStart) + source[matches[k].lineEnd .. spanEnd]
     # 对 k==0，spanStart..titleStart 即 preamble（含换行）；无 preamble 则为空
     chapter = SplitChapter(span=Span(spanStart, spanEnd), title=title, body=body, matchedLine=matches[k])
  # 若用户勾选“单独序言”且 preamble 非空:
  #   preface = SplitChapter(span=preambleSpan, title="序言", body=source[preambleSpan], matchedLine=null)
  #   firstChapter.span.start = matches[0].lineStart; firstChapter.body 去掉 preamble
  # 尾部未归属文字自然包含在最后一行 spanEnd..source.length() 的章节正文内
```

- 区间性质：输出章节 span 按序首尾相接，`span[0].start=0`，每个 `span[i].end==span[i+1].start`，最后一个 `end==source.length()`；无重叠、无遗漏。标题行仍在 `source` 中，`body` 仅做展示/章内容分离，不改变 `source`；若用户选择保留标题在正文中，可另存 `body` 包含标题行？本设计默认分离；界面上允许切换“标题行是否显示在正文”（仅编辑模型展示，不修改源），但第一章 `body` 与 `source` 的追溯由 `original Span` 保证。
- 无标题/识别失败/用户“改回整篇”：返回单章 `title="第一章"`（可改名）、`span=[0,len)`、`body=source`、`singleChapterFallback=true`；无预定义资产名时默认取文件名去扩展名（用户可改），来源备注可选。确认前不调用 `saveNovel`；取消预览不写入，不产生资产/版本/引用/问题。
- 标题纠误调整：`rename(i,newTitle)` 只改 `title`（非空校验）；`toggleTitleLine(line)`：若把候选标题取消，将其 span 合并到前一章（若第一章则合并入下一章，若唯一则回退单章），合并后章节 `title` 保留前章名、`body` 重新由源区间按分离规则生成，源不改；若把普通行设为标题，在当前章 span 内该行起点处切成两章（要求前章剩余正文允许为空，后章标题=trimmed），区间连续；`moveBoundary(i, newStart)` 只允许落到行首/行尾（不切 CRLF/代理对），调整相邻两章 span 并重算 body；任何调整后校验覆盖性质，失败则撤销该次调整并提示。
- 确认提交：把 `SplitProposal` 转成 `NovelEdit(base=null, name, source, chapters=..., removed=empty, sourceNote, changeNote)`；首次导入每章 `ChapterEdit(local=new DraftId, base=null, title=title.strip(), body=body, original=span)`；主 `DraftId` 为本次导入编辑会话；调用 `StructureService.saveNovel` 一次提交。成功后按 `Receipt.versions`/Binding 更新本地（§3.2.6 草稿/保存流程），关闭预览进入已有原文编辑。

*六个验收分支对应*

| 用例 | 本算法覆盖点 |
| --- | --- |
| A02-P1-01 | BOM 去掉不入正文；空行不拆；八类标题（第一章/第十二章 初遇/第123章/第十二回/序章/楔子/尾声/Chapter 01）按原序识别；预览无正式写入 |
| A02-P1-02 | 句内“他读到第三章才睡着”不匹配；重命名/取消疑似标题/调整边界/切回单章只保存最终核准；不改源 |
| A02-P1-03 | 首标题前序言默认入首章 `body`，可选独立序言章；尾部文字留在最后 span；核对 span 与回读正文无重漏 |
| A02-P1-04 | 无标题/识别失败回单章，默认“第一章”可改；非法 UTF-8 在 F05-A1 停止 |
| A02-P1-05 | 调整后取消不调用 `saveNovel`；原文/章节/版本/引用/待复核数不增 |
| A02-P1-06 | 成功后重开 `chapters/detail` 逐章核对；改一章并调序保存新原文版，旧组合仍可还原；首写失败整单回滚 |

**算法 F05-A3　按实际脚本版本只读筛选，清除后全序调序**

输入为已存的项目完整编排快照、所选脚本确切版和各分镜当前版详情。输出 `ShotFilterMatch` 有序命中列表，或提示读取失败、匹配失效需重读。筛选不包含未保存的本地引用修改，保留原全序、编辑与选中项。

```text
match(snapshot, filterScript, detailReader):
  # 读取前后同一修订核对；detailReader 对每个成员读取 summary.current -> detail(current)
  before = structure.order(query, SHOTS)
  if before.FAILED/UNKNOWN: return FAILED before
  if before.value.revision != snapshot.orderRevision: return STALE
  hits = []
  for idx, assetId in before.value.members:
     sum = await queries.summary(query, assetId)   # 读当前版
     if sum.FAILED/UNKNOWN: return FAILED
     det = await queries.detail(query, sum.value.current)
     if det.FAILED/UNKNOWN: return FAILED
     matched = det.value.effective.exists(link ->
                 link.use == Use.SCRIPT && link.input == filterScript)
     if matched: hits.add(assetId)
  after = structure.order(query, SHOTS)             # 读后复核同一修订
  if after.FAILED/UNKNOWN or after.value.revision != before.value.revision: return STALE
  return ShotFilterMatch(R=before.value.revision, filterScript, fullOrder=before.value.members,
                         matches=hits, valid=true)
```

- 若读取过程中收到 `ORDER_CHANGED`、`CURRENT_CHANGED`、`LINKS_CHANGED`（无论事件来源是自己/他人/引用更正未增版），`EditorEventRouter` 标记当前匹配失效/版本 generation++；回调检查有效会话、generation、快照 revision 与 `filterMatch.valid`，失效即重读，不显示迟到匹配；重读期间显示“筛选依据已变化，正在重读”，可取消回到未筛选。
- 任一成员详情读取失败：筛选不可用，显示原因和重试；不回退为“部分命中”避免漏显。`filterScript` 为空/清除时退出筛选，显示全序。
- 仅按全局相对顺序显示命中分镜，复用只读详情。筛选页隐藏新建、正文编辑、调序与保存入口，快捷键和命令层同样拒绝。进入、退出或刷新筛选不使编辑变脏、不生成草稿、不调用 `saveShots`。已有脏稿的暂存不受影响，离开需保存时先回全序核对。

完整调序仅在清除筛选、确认当前全序和原基准仍有效后进行。

```text
moveUnfiltered(rows, from, to):
  if filter active or target invalid or abs(to-from) != 1: reject
  swap adjacent rows, retain selection by stable identity
  increment orderSequence and schedule full order draft

buildSaveOrder():
  if filter active or order snapshot stale: stop and show reason
  members = complete local order with stable local, original base and edits
  return ShotOrder(originalRevision, members, [], null)  # P0
```

- 甲、乙、丙、丁中仅甲和丙关联脚本 S 的选定版本。筛选显示甲、丙，移动尝试写入数为零。回到全序选中丙，上移两次得到丙、甲、乙、丁，确认后重开仍是该序，乙的对白和引用不变，纯调序不增分镜内容版。取消调序恢复原序且不覆盖其他输入。
- `SaveCoordinator.submitChecked` 提交 `StructureService.saveShots`，携带原修订、完整成员、准确基准和顶层 DraftMark。若顺序、成员、当前版或脚本归属已变（含不增版更正），先重读。提交竞态返回 `CHECK/STRUCTURE_CONFLICT` 时整单不写，保留选中、输入和提议全序，使用共用对照，用户再次核准才以新键提交。不得把旧顺序自动套到新结构上。
- 后台逐项读取 O(n)，可取消。P2 才考虑筛选内调序。Core 的服务级命中槽位置换与非命中保护仍由 K12 直测，A 的 T27～T29 不发送这种命令。

**算法 F05-A4　完整编排（A07 P0）、复制与安全移除（A14 P1）**

输入：`ShotEditorController` 当前全序/选中/正文编辑、用户复制或移除操作；输出：`ShotOrder` 或受阻原因。

*普通调序与内容编辑*

- 非筛选调序：直接在当前全序列表移动成员，`filterScript=null`；同样保持选中身份；P0 可取消未确认调序，撤销栈另属 P1。
- 正文/引用编辑：选中已有分镜的字段编辑进入 `ShotEditState`，使用该行 `contentDraftId` 单独暂存 `AssetEdit(kind=SHOT, base=member.base, baseLinkRevision=member.baseLinkRevision, name, content, inputs, preparation=null, sourceNote, changeNote)`（`DraftHead.kind=SHOT, base=member.base`）；编排/新增/副本/移除使用 `orderDraftId` 暂存 `ShotOrder`（`DraftHead.kind=SHOT, base=null`，结构依据在 `ShotOrder` 内），两类草稿分开。正式 `saveShots` 合并完整 `ShotOrder`：已有成员带 `base`（不改内容 `edit=null`），新/副本成员 `edit` 必填，`edit.base` 与成员 `base` 一致；未修改成员可 `edit=null`；`members` 完整；`filterScript=null`，`removed` 首版为空，副本与移除参数仅 P1 启用。新/变更成员由 Core 分配 Versions；仅调序不新增内容版本（Core 按契约判断）；A 不自行决定只建哪些版本。
- `saveShots` 成功：`Receipt.versions` 按 `Binding.local`（成员 `local`/内容草稿关联）映射到新 `Ref`/版本号，更新行 `base/current`、清除已覆盖修改/移除待保存标记；`Receipt.structureRevision`（若返回）作为新 `order.revision`，否则重读 `order`；重读订单/详情确认权威结果；选中保持（新副本绑定其 local 后选中新副本）；保存后新输入（`sequence > submittedSeq`）先改绑主稿/成员/版本/结构依据再保留并安排草稿；已存同序异内容不覆盖。

*复制（P1 A14）*

```text
copyShot(sourceAssetId, sourceCurrentRef, newName, insertAfterIndex):
  # 读取源分镜详情，复制具体内容与引用版本，不复制来源/引用关系本身
  det = await queries.detail(query, sourceCurrentRef)
  if det.FAILED: show reason; return
  if det.kind != SHOT: reject
  text = (TextContent) det.content
  copiedLinks = det.effective.map(link -> new Link(link.input, link.use, link.position, link.note,
                                                    link.sourceNovel, link.chapterIndex))
  # 若 name 空 -> 默认 "原名称 副本"；去空白后校验；重名由 Core CHECK 可确认
  local = new DraftId(UUID.randomUUID())   # 仅新成员/副本的本地身份，不创建编辑草稿 DraftMark
  edit = new AssetEdit(Kind.SHOT, null, null, newName.strip(), text, copiedLinks, null,
                       sourceNote?, changeNote?)
  member = new ShotMember(local, null, det.info.ref, edit)
  rows.insert(insertAfterIndex+1, new ShotRow(assetId=null, local=local, base=null,
             copiedFrom=det.info.ref, name=newName.strip(), edit=edit, isNewOrCopied=true))
  selected = local; markOrderChange(); scheduleOrderDraftAutosave()
```

副本在正式保存前只用 `local DraftId` 作为临时身份，不冒用正式 `AssetId`；其正文/引用与源独立（修改副本不影响原分镜/旧版）；`copiedFrom` 保留原分镜具体版；正式保存成功由 Core 分配新 `AssetId` 与版本，Binding(local→saved) 更新行标识；原分镜及其历史/下游引用不变。

*安全移除（P1 A14）*

```text
requestRemove(assetIdOrLocal):
  if row is new/copied not saved:  # 未正式存在，仅移除本地草稿项
     if user confirms local removal: remove row local; record UndoCommand; markLocalChange(); return
  # 已保存分镜：只从当前编排移除，不物理删除，先查各版引用方
  usageResult = await dependencies.usage(query, assetId)
  if usageResult.status != OK:
     # 读失败/UNKNOWN/异常：禁止据此移除，保留编排和输入
     show "引用查询失败，无法移除" + reason/retry; return
  show 引用方列表 usageResult.value.users (Edge.output 页面/画格版本, link位置);
  if user cancels: keep unchanged; return
  if user confirms:
     pendingRemovals.add(new Removal(assetId, usageResult.value.revision))
     rows.remove(row)   # 当前本地序列少一项；仍保留原快照用于取消/撤销
     if row has unsaved content change -> keep its edit? # 被移除的已保存分镜不提交内容修改，移除集合带 usageRevision
     markLocalChange(); scheduleAutosave()
```

保存时：`ShotOrder(revision, members=当前保留的完整有序成员, removed=pendingRemovals（每项含最近一次 usage.revision）, filterScript=null)`；若多个移除分别查询 `usage` 并各自记录 revision；保存前不得使用过期的 usageRevision；若保存前引用/使用位置修订变化，Core 返回 `CHECK/STRUCTURE_CONFLICT`，A 保留本地移除意图但展示冲突，需重新查询引用方并确认后再提交（新号）。保存成功：原分镜资产仍存在、历史与旧引用/页面/画格可追溯；仅当前编排不再包含它。查询失败绝不自动移除；取消/保存失败恢复原顺序/保留待处理修改。

**算法 F05-A5　整书/分镜草稿、自动暂存、正式保存与改绑（A11、A12 核心）**

这是模块 A 共用机制，详细字段/状态见 F04 第 11、12 类及 §4.2；此处给出可执行伪代码。`DraftService.list(window, null)` 包含未建稿；`NovelEdit` 整书组合暂存、已有分镜正文用单独 `AssetEdit` 草稿、编排用 `ShotOrder` 草稿；批量图片导入不使用编辑草稿 `DraftMark`。

*整书章节版本基准 N/M/B/C 与保存判定（A-D03/J19/J20）*

整书编辑同时维护四个依据，禁止用“章当前版”静默替换组合锁定版：

- `N = NovelEdit.base`：本次整书编辑起始的原文具体版，必须等于提交时原文当前 Ref；不等则 `CHECK/VERSION_CONFLICT` 附 `Change(N, currentNovel)`。
- `M`：原文版 N 的 `NovelContent.chapters`/`chapters(query,N)` 按章 `AssetId` 索引后锁定的章版 Ref。
- `B = ChapterEdit.base`：该章本次编辑基准（打开时默认 M；用户明确重定后可为 C）。
- `C`：该章资产独立当前版，由 `summary(query, chapterAssetId).current` 另查，与 N/M/B 独立。

```text
saveNovelDecision(state, firstImport, N, chapters, removed):
  if !firstImport:
    curN = (await queries.summary(query, novel.assetId)).current
    if N != curN:
      # 历史整书继续：先对照现行组合或明确切回/恢复后重读；不自动改用当前版。
      # A 可向用户显示预检差异，但仍以完整 NovelEdit 交 Core 复核并返回权威 CHECK Change(N, curN)
      localWarnings.add(Change(N, curN))
    MList = await structures.chapters(query, N)   # 或 detail(N).content.chapters；按章 AssetId 建索引
    for oldChapterAssetId in MList.ids not in chapters.assets and not in removed:
      return INVALID_ARGUMENT/缺确认移除集合
    for each chapter in target order:
      if chapter is new (assetId == null):
        require chapter.local unique and chapter.B == null
        # 新章建立启用独立资产、首版 1、当前指向首版；旧章不得借空 B 冒充原身份
        emit ChapterEdit(local, base=null, title, body, original=null)
      else:
        if chapter.assetId not in MList.ids: return ILLEGAL_REFERENCE
        M = MList[chapter.assetId].chapter
        B = chapter.B
        C = (await queries.summary(query, chapter.assetId)).current
        if B == M and chapter.title == detail(M).name and chapter.body == detail(M).content.text:
          # 未改且 B=M：复用 M，即使 C 已变化；纯调序只增书版
          emit ChapterEdit(local, base=M, title, body, original=null)
        else:
          if B != C:
            # 不静默跟随 C；A 可显示预检差异，仍以原 B 完整提交由 Core 返回权威 CHECK/Change(B,C)
            # 保留全书输入、整单不写；用户选择保留 M、采用 C 或明确重定 B=C 后再提交
            localWarnings.add(Change(B, C))
          # B=C 时允许继续：内容等于 C 则复用 C 不重建章版，否则另存新章版并移动当前指针
          # B≠C 时仍提交 base=B，由 Core 返回权威 CHECK，整单不写
          emit ChapterEdit(local, base=B, title, body, original=null)
    # removed 只从新组合移除：旧章资产、其当前指针、历史、下游引用均不动
  else:
    # 首导：source 保持完整去 BOM 原文；Span 连续覆盖 [0, source.length())；每章 base=null、original=Span
    emit NovelEdit(base=null, source=fullSource, chapters=..., removed=empty)
  return NovelEdit(base=N or null, name, source=(firstImport?fullSource:null),
                   chapters=targetOrder, removed=exactMissingOldMembers, sourceNote, changeNote)
```

- 从历史整书继续：先展示现行组合差异，或由用户在核心视图明确执行切换/恢复后重读，按 `AssetId` 核对新增/保留/移除成员；A 不自行调用 `VersionService.switchTo/restore`。历史章若已退出当前组合，不能按序位覆盖或当现行组合直接提交。
- 草稿恢复：整书草稿保留 N、各章 local 与 B、完整目标顺序和 removed；重开按 N 还原 M，再另查 C，按本节逐章核对并提示冲突/基准差异；独立切章只改变 C，不自动重写草稿 B。仅本稿成功回执按 `Binding.local` 自动改绑成员。
- 首次导入成功后按 Binding 将 `firstImport` 置 false，`source=null`、`original=null`，后续修订只交 N/成员/删除集合/改稿，不重送 `source`。
- **J19、J20 对照**　书 2 为 [上1, 下2]。切回书 1 再仅调序得到书 3 [下1, 上1]，下章当前仍为 2。独立切章不改书 3 的任何槽位，切换不增版，恢复另存只给所恢复的资产分配新号。另从书 3 且下章当前为 2 出发，同时改下章、增末章、确认移除上章，经核对后以 B=下2 保留新内容，成功得书 4 [下3, 末1]。上章仅退出新组合，保留资产、指针、历史、已有引用及必要资源。

*分镜正文与编排分开暂存*

```text
# 已有分镜正文/引用修改：
contentDraftId = row.contentDraftId      # 稳定；DraftHead.kind=SHOT, base=row.base
await DraftService.put(session, DraftMark(contentDraftId, row.contentSequence),
      AssetEdit(SHOT, row.base, row.baseLinkRevision, name, content, inputs, null, sourceNote, changeNote))
# 全序编排与新增，副本和移除仅 P1，筛选状态禁止写入
orderDraftId = state.orderDraftId         # DraftHead.kind=SHOT, base=null；依据在 ShotOrder 内
await DraftService.put(session, DraftMark(orderDraftId, state.orderSequence),
      ShotOrder(revision, fullMembersWithNewAndCopiedEdits, pendingRemovals, null))
```

- 已有分镜正文草稿以资产为基准单独恢复；`ShotOrder` 草稿按结构依据恢复完整顺序与新增内容（副本、移除仅 P1），不恢复筛选；正式 `saveShots` 合并两者构造完整 `ShotOrder`。`ShotMember.local`（已有分镜可等于其 `contentDraftId`）与 `Binding.local` 用于回执改绑/清理成员；`Write.submitted` 取本次冻结的顶层 DraftMark：含编排/新增/副本/移除或合并多个正文时，以完整组合更新顶层次序并取 orderDraft 标记，仅修改一个已有分镜正文时取该分镜内容草稿标记；其余已修改成员通过 `ShotMember.local`/`Binding.local` 核对改绑。不得把整书的 `NovelEdit` 暂存混入分镜正文。

*编辑序号与自动暂存*

```text
onUserEdit(change, draftChannel):
  state.apply(change)                 # 在 FX 线程
  mark = draftChannel.markNewEdit()   # nextSequence++, dirty=true, saveStatus=DIRTY
  latestSnapshot = codec.encode(mark.sequence, draftChannel.hasLivePreparation())
  draftChannel.scheduleAutosave(latestSnapshot)  # 防抖 + 最大周期；若正式保存在途，仅标记 queued

autosaveTick(draftChannel):
  if disposed or !dirty or draftChannel.putInFlight != null or formalSaveInFlight:
      return
  mark = DraftMark(draftId, state.sequence)
  snapshot = codec.encode(mark.sequence, draftChannel.hasLivePreparation())
  inFlight = PutInFlight(mark, snapshot)
  result = await drafts.put(session, mark, snapshot)
  onPutResult(inFlight, result):
    if disposed or session changed or draftId changed: return  # 迟到丢弃
    if inFlight.mark.sequence < lastAckedSequence: return
    case result:
      OK head:
        lastAckedSequence = max(lastAckedSequence, head.sequence)
        lastHead = head; draftSavedAt = head.savedAt
        saveStatus = (state.sequence <= lastAckedSequence) ? DRAFT_SAVED : DIRTY
        if handEdit: afterDraftStaged()  # 可释放有效准备；草稿已保护资源
        if state.sequence > lastAckedSequence: scheduleAutosave()
      FAILED problem:
        draftStatus = FAILED; show "草稿暂存失败：原因 [重试]"
        # 内存修改与上次成功稿保留；不把 dirty 置 false
      UNKNOWN/PENDING:
        draftStatus = UNKNOWN
        # 核对实际内容/基准/编辑关系，不仅凭 head.sequence 较大认定已存
        r = await drafts.read(Query(session,new UUID), draftId)
        if r.status != OK: keep UNKNOWN; preserve input; no newer overwrite
        else if r.value.present and editMatches(r.value, inFlight.snapshot, mark):
             adopt stored head; lastAckedSequence = max(...); if newer input scheduleAutosave
        else: preserve input; retry same mark/content later（put 幂等）; never overwrite different content
```

- 初始：新对象 `draftId=new DraftId(UUID)`，序号从 0 开始，首次有效编辑递增为 1；已有对象打开序号 0；从草稿恢复 `sequence=head.sequence`、`lastAckedSequence=head.sequence` 但仍相对正式稿 `dirty=true`。
- 触发策略建议（配置项，待实测）：停顿防抖 800 ms、连续输入最长 5 s 触发一次；保存/离开/切换前冲刷；同一 DraftId 至多一个在途 put；正式保存在途时暂停新 put 启动（已发起的请求继续处理）。暂存不消费有效准备，暂存成功后可显式释放；旧暂存迟到按会话/DraftId/实际内容/基准判断，不能覆盖或复活新稿。

*恢复*

```text
openEditor(target):
  detail = await queries.detail(query, target.asset currentRef if existing)  # 读正式当前版
  # 已有资产 DraftService.list(Window(query,0,50,null), assetId)；未建稿/编排草稿 list(Window(query,0,50,null), null)
  if list/read failed: open official current normally; show "草稿读取失败 [重试]"; 不阻塞、不清空输入; return
  for head in candidates by savedAt desc:
      draft = await drafts.read(Query(session,new UUID), head.id)
      if FAILED: show retry; keep official current; continue
      if restore:
          state = codec.decode(draft.edit)   # 完整快照，含引用/顺序/正文
          sequence = head.sequence; lastAckedSequence = head.sequence
          draftStatus = RESTORED; saveStatus = DIRTY_UNSAVED   # 恢复后仍标未保存
          if novel: N = draft.baseN/local chapter B; M = resolve from N; C = summary per chapter; show baseline diffs
          if shot: restore orderDraft and per-asset contentDraft; combine without silently changing bases
          if currentRef != null and base != currentRef: show "起始版本已变，保存需对照重定基准"
          # 不自动保存/不自动跟随当前版
      if discard: await drafts.discard(session, DraftMark(head.id, head.sequence)); only on OK remove prompt
```

- 手修恢复：`Draft.edit` 为 `AssetEdit` 且 `preparation==null`，草稿已有资源保护；若用户改了名称/备注使序号增加，先以同稿去掉 preparation 的 `Edit` `put` 成功并核对同一 `DraftMark`/资源保护，再 `save`；不释放不存在的准备号。
- 整书草稿恢复按 N 还原 M、另查 C，按 `saveNovelDecision` 逐章提示 B/C 冲突；独立切章不重写 B。

*正式保存状态机（所有入口由 SaveCoordinator 统一拦截）*

```text
save(req)                   -> submitChecked(FRESH, req, null)
confirmCheck(check)          -> submitChecked(CONFIRM, null, check)
saveRebased(check, approved) -> submitChecked(REBASE, approved, check)

submitChecked(intent, request, check):   # FX 串行决策，异步复验/用户对话返回后重过整道检查
  if disposed or not sameLiveSession(): return local FAILED(SESSION_INVALID)
  if pendingUnknown.any(): return pendingUnknown.result()  # 只核对原键
  if planStep?.mode == FEEDBACK_UNKNOWN: return originalFeedbackPending()
  confirmation = user decision associated with this request or check
  if inFlight != null:
      if sameConfirmation(inFlight, intent, request, check, state): return inFlight.future
      return local FAILED(STATE_CONFLICT)
  require confirmation is current and not consumed
  if planStep != null and !planStep.canSave(): return local FAILED(STATE_CONFLICT)
  ctx = currentContext()  # 无计划或已确认 EXITED -> (null,null,null)，ACTIVE -> (plan,step,revision)
  mark = DraftMark(draftId, state.sequence); action = codec.action()
  snapshot = codec.encode(mark.sequence, topDraftChannel.hasLivePreparation())
  evidence = null
  if intent == FRESH:
      require request still matches this session, target, draft and snapshot; require pendingCheck == null
  else:
      require check is pendingCheck and not consumed and user confirmed this decision
      prior = check.attempt
      require same session, action, target, mark, snapshot and ctx as prior
      if intent == CONFIRM:
          require check.problem.code == DUPLICATE_NAME and same displayed matches
          evidence = check.problem.evidence
          require evidence != null and evidence.prior == prior.opId and token still matches
      else:  # 版本或结构冲突，对照确认后在本地生成新的编辑稿，无旧 Evidence
          require check.problem.code in {VERSION_CONFLICT, STRUCTURE_CONFLICT}
          require accepted comparison and latest bases match request
          snapshot, mark = codec.stageRebase(request, nextSequence)
  require valid local fields, exact draft channel, target, references and snapshot
  require ctx still valid for snapshot and mark (including restricted retry)
  # 最终检查到登记 inFlight 之间不让出执行权
  if intent == REBASE: install approved edit and mark, keep dirty
  if check != null: consume check; pendingCheck = null
  consume confirmation
  opId = new OperationId(UUID.randomUUID())
  write = Write(session, opId, evidence, mark, ctx.step)
  attempt = freeze SaveAttempt(opId, action, mark, write, snapshot, ctx, confirmation, future)
  inFlight = attempt; saveStatus = SAVING
  dispatch codec.submit(attempt) asynchronously; deliver result on FX via onResult
  return attempt.future

onResult(attempt, result):
    if disposed/session changed or attempt.terminalApplied or not currentAttempt(attempt): return
    # 旧会话结果留给原项目恢复；同键串行应用，核对期间未决锁不提前释放
    case result.status:
      OK receipt:
        # 次序固定：1) 先改绑主稿、嵌套成员、版本与结构依据
        codec.applyBindings(state, receipt, attempt)
        # 主稿 Binding.local -> 新资产/版本/结构基准；嵌套章节/分镜成员按 Binding.local 改绑
        # 原文/分镜/设定重新读 detail/summary/order 获取新 linkRevision、current、order revision
        # P0 新分镜在途不允许移除。章节移除照常改绑，分镜正式移除仅 P1。
        if novel or A14 enabled: codec.convertRemovedNewMembersToPendingRemoval(state, receipt, attempt)
        # 2) 再处理保存期间新输入（seq > submitted）；同 DraftId 改绑新基准
        if state.sequence > attempt.snapshotSeq:
            state.dirty = true; saveStatus = DIRTY
            codec.applyRebindForSubsequent(state, receipt, attempt)
            reconcile = await drafts.reconcileAfterSave(attempt.submitted, receipt, expectedRebound)
            if reconcile.sameSeqDifferentContent:
                state.draftConflict = true; keep input; show 草稿次序冲突（禁止覆盖同序异内容）
            else:
                drafts.onSaveTerminal(attempt, result) # 按新基准/结构冻结并暂存最新快照
        else:
            state.dirty = false; saveStatus = SAVED
        # 3) 若 attempt.step 非空，关闭本步保存入口；重读 plans.get 对照 DONE/结果，读失败只补读
        pendingUnknown.remove(attempt); attempt.terminalApplied = true
        acknowledge(scope=Optional.of(session), attempt.key(), Status.OK)
      CHECK problem:
        saveStatus = CHECK; pendingCheck = PendingCheck(problem, attempt)
        # 本地输入完整保留；展示 matches/differences/current；不置 clean
        pendingUnknown.remove(attempt); attempt.terminalApplied = true
        acknowledge(scope=Optional.of(session), attempt.key(), Status.CHECK)
        # 仅未变的同名确认可带 Evidence；编辑变化使旧确认失效，另行发起普通保存
        # 普通版本/结构冲突不能靠 Evidence 绕过，重定基准由用户确认后新号提交
      FAILED problem:
        saveStatus = FAILED; show problem; keep dirty/input
        if attempt.step != null: planStep.beginRecovery(attempt)  # 先转 RESTORING，阻止重入
        pendingUnknown.remove(attempt); attempt.terminalApplied = true
        acknowledge(scope=Optional.of(session), attempt.key(), Status.FAILED)
        if attempt.step != null: planStep.feedbackReadyToAcceptAfterSaveFailure(attempt)  # §4.6
      UNKNOWN/PENDING:
        saveStatus = AWAITING_VERIFY
        # 以原 OpKey(project, attempt.action, attempt.opId) 登记
        pendingUnknown.put(attempt)   # 保留原 OpKey/冻结快照/输入；不置 clean、不释放保护、不确认
        # inFlight 终结但 pendingUnknown 仍拦截所有保存入口；只允许 verifyUnknown()
        # 可编辑内容保留并暂存为新草稿，但正式保存必须等原操作核对
    # 处理完成或转交未决后才解除匹配的 inFlight，结束原 future；核对不二次完成
```

*统一提交边界与 CHECK 确认（A-R01、A-R02）*

- 按钮、快捷键、`execute(SAVE)`、直接调用、离开保存、计划交接及重确认均走上面的 `submitChecked`。`codec.action()` 按单资产、整书、分镜编排分别选 `SAVE_ASSET/save`、`SAVE_NOVEL/saveNovel`、`SAVE_SHOTS/saveShots`。不含独立的图片导入批次。`require` 未满足时终止本次决策，字段错误提示 `INVALID_ARGUMENT`，条件变化提示 `STATE_CONFLICT`，均无新操作号、Core 写入或正式回执。未决反馈显示其原键，不将反馈回执当成保存回执。
- 同一确认由会话、意图、稿件身份及次序、冻结内容、计划上下文和本次用户确认凭据判别。在途相同点击仅共享 future，其他请求不排队。保存被受理前先消费本轮确认。已消费的重复事件、旧弹窗、旧会话回调均不能触发新提交，即便上一请求已经失败。明确重试须重新确认。已提交后通信中断按结果未知处理。
- 比较含目标版本、关联修订、结构基准、引用和成员。编辑、切换对象、退出计划、计划失效或修订变化、新 CHECK 均使旧确认作废。重开后原快照或确认来源无法核实也须重读对照。关闭过期提示后由用户重新保存，不自动重发。只传原问题给出的同名证据，服务端发现依据变化仍返回 CHECK。重定基准必须再次满足计划目标，受限重存不得改稿。

*结果未知核对（外层/内层）*

```text
verifyUnknown(attempt):
  require same live session and pendingUnknown still owns attempt
  lookup = await commands.receipt(Query(session, new UUID), attempt.key())
  if session changed or attempt no longer pending: return
  if lookup.status != OK: keep AWAITING_VERIFY; show "查询失败，稍后核对"; return
  inner = lookup.value.outcome
  if inner.status == UNKNOWN: keep AWAITING_VERIFY; return  # 不确认、不换号
  onResult(attempt, inner)  # OK、CHECK、FAILED 同一落地路径，包含计划失败后的复验
```

- `Lookup` 外层失败/查无记录不得改变原结论或触发重提；`receipt` 外层 OK 且内层 UNKNOWN/PENDING 继续保留原号。正常返回和恢复查回的持久化 OK、CHECK、FAILED 都在真实落实后按原状态调用 `acknowledge(Optional.of(session), key, status)`；`CREATE_PROJECT` 用 `Optional.empty()`；UNKNOWN 不确认。确认失败不改变回执，下次仍可经 `pending` 找回。
- **保存期间继续编辑（T34）**　提交 8 新建分镜后，到原回执核实并完成改绑前，UI 与命令层都拒绝移除该成员。允许第 9 次正文输入，保留原 local，先以 `Binding.local` 绑定正式身份和新基准再暂存 9。旧序、旧会话或重复响应不复活旧稿，不生成删除操作。已存同序稿仅在内容、基准和编辑关系一致时复用。章节移除仍按正式成员改绑待确认。P1 开放复制与安全移除后，若恢复出新分镜的移除意图，必须按正式身份重新查询 `usage` 并经用户确认。
- 计划内保存：`Write.step` 与正式业务同事务由 Core 推进 `DONE`；`SAVED` 只核实原成功回执键，不重复推进；确定仅保存失败，按原稿复验、反馈 `READY_TO_ACCEPT` 成功并查回 `AWAITING_ACCEPTANCE` 后回到受限 `ACTIVE`，由用户重存原手稿。具体状态与失败/未知分支见 §4.6 `PlanStepHandoff`。

**算法 F05-A6　撤销/重做（P1 A13）**

```text
recordLocalChange(cmd):
  if applyingUndoRedo: return
  undoStack.push(cmd); redoStack.clear()
  # 新编辑截断重做；命令为不可变前后差异/快照

undo():
  if disposed or undoStack.empty: return FAILED(STATE_CONFLICT)
  cmd = undoStack.peek()
  try: cmd.revert(state)        # 仅本地编辑内容/字段/顺序/引用/未提交增删复制
  catch: keep state; show reason; return FAILED
  undoStack.pop(); redoStack.push(cmd)
  drafts.markNewEdit()          # 撤销也递增编辑序号并标未保存/安排暂存
  # 不回滚正式版本/停用/归档/导出；不调用任何正式写接口

redo():
  if disposed or redoStack.empty: return FAILED(STATE_CONFLICT)
  cmd = redoStack.pop()
  try: cmd.apply(state)
  catch: redoStack.push(cmd); keep state; return FAILED
  undoStack.push(cmd); drafts.markNewEdit(); scheduleAutosave()

onFormalSaveOk(receipt, bindings):
  # 同一会话内保留 undo/redo 栈；不将其视作回滚正式版
  # 后续撤销产生更晚 sequence 的草稿与未保存状态，保存会形成新正式版本
  # 命令中的临时身份按 Binding.local 改绑为正式 AssetId/Ref；新成员若在本会话后续输入中已移除，
  # 撤销不得复活临时 DraftId，只按正式成员身份生成待确认移除/恢复意图（分镜仍须 usage 查询确认）
  rebindCommandsToFormalIdentities(bindings)
  dropUnmappableCommands()   # 无法映射到正式身份的命令裁剪并提示，不绕过移除确认
onNewMemberRemovedAfterSave(localId, formalAssetId):
  # 保存 8 新建的章节或 P1 恢复出的分镜在输入 9 中移除：保留正式成员的待确认移除意图
  # 章节加入 removed 待确认；分镜重新 usage 查询并经用户确认后才加入 Removal
  rebindUndoToFormalMember(localId, formalAssetId, removalIntent=true)
clearOnObjectOrProjectChange()  # 切换对象/项目/关闭会话清空；重开不恢复操作栈
```

- 支持命令：文本/字段修改（记录前后值或不可变快照）、章序/分镜序（前后有序本地身份列表）、引用添加/改选/移除（完整槽位/Ref 前后值）、未提交章节或分镜的增/删/复制（本地新 item 增删及原状态）。不纳入 UI 选择/滚动/弹窗/焦点的变化；不把自动暂存/保存请求记入栈。正式保存成功后按 `Binding.local` 将命令中的临时身份改为正式身份；不能复活临时的未提交成员，也不能绕过移除前 `usage` 查询/确认。
- TextArea 自带 `Ctrl+Z/Ctrl+Y` 必须由编辑器控件事件过滤器消费并路由到 `EditUndoController`（或禁用原生撤销），避免只撤文本、不撤字段/引用导致不同步；`WorkspaceTab.enabled()` 只在可撤销/重做且非保存中/无冲突时提供 `UNDO/REDO`；`execute` 前再检查 live 状态；无可用操作时禁用菜单与快捷键。
- 撤销后另作修改 `recordLocalChange` 清空 redo；撤销/重做失败保持操作前状态和原因；撤销后的草稿以调整后的最新快照为准（序号递增）；关闭对象/项目或重开不沿用旧操作栈。

#### 3.2.7 处理流程（含接口与失败、恢复分支）

**主流程 F05-P1：TXT 导入与离线分章预览**

```mermaid
sequenceDiagram
    actor U as 作者
    participant TP as TxtImportController
    participant TM as TaskManager
    participant SC as SaveCoordinator
    participant PS as StructureService
    U->>TP: 选择 TXT，确认名称/备注
    TP->>TM: submit("读取原文", cancellable=true)
    TM-->>TP: 阶段进度/取消反馈
    TM-->>TP: OK source / FAILED(decode/cancel)
    alt 读取失败
        TP-->>U: 原因+转换编码后重选；无资产残留
    else 读取成功
        TP->>TP: 单章 P0 或 离线识别标题（ChapSplitPlanner）
        TP-->>U: 预览原文/单章或候选章节、标题、正文、边界、序言
        U->>TP: 纠误/改名/调整边界/改回单篇/确认或取消
        alt 取消
            TP-->>U: 退出预览，无 saveNovel、无正式写入
        else 确认
            TP->>SC: 首导确认，经 submitChecked 核对
            SC->>PS: saveNovel(Write, NovelEdit)
            alt OK
                PS-->>SC: Receipt(Binding 原文+章版, versions)
                SC-->>TP: 落实结果并更新预览
                TP->>PS: chapters 查询组合，另由资产查询读取详情
                TP-->>U: 成功显示名称/创建方式/首版；进入章节编辑
            else CHECK
                PS-->>SC: Problem(matches/differences/evidence)
                SC-->>TP: 落实结果并更新预览
                TP-->>U: 展示重名/冲突；保留预览/输入；确认或取消
            else UNKNOWN
                PS-->>SC: PENDING
                SC-->>TP: 落实结果并更新预览
                TP-->>U: 待核对，保留 OpKey/草稿，不重提
            else FAILED
                PS-->>SC: Problem
                SC-->>TP: 落实结果并更新预览
                TP-->>U: 保留预览与输入，显示原因
            end
        end
    end
```

**主流程 F05-P2：整书章节编辑与提交**

```mermaid
flowchart TD
    O["打开原文当前版：summary(novel)+detail(N)+chapters(N) 得 M，逐章 summary 得 C"] --> E["加载到 NovelEditState（N/M/B/C、完整快照）"]
    E --> D{"有草稿？"}
    D -->|"有"| R["展示草稿 seq/基准；恢复标未保存 或 丢弃/取消"]
    D -->|"无"| W["等待编辑"]
    R --> W
    W --> C["改名/新增/删除确认/移动/正文校对/引用选择"]
    C --> A["每次编辑 seq++；自动暂存 NovelEdit 草稿（N、local/B、顺序、removed）"]
    C --> S["点击保存：SaveCoordinator 核对后冻结完整 NovelEdit 与 Write"]
    S --> CR{"saveNovel 结果"}
    CR -->|"OK"| B["先按 Binding.local 改绑 N/M/B/C/成员/身份；再处理新输入；仅调序只增书版"]
    CR -->|"CHECK Change(B,C)/Change(N,current)"| CF["整单不写；保留完整章序/正文/草稿；对照 B 与 C 或 N 与现行组合；保留 M/采用 C/明确重定 B=C 或切回恢复重读"]
    CR -->|"UNKNOWN"| U["原 OpKey 待核对；pending/receipt 查回（含内层 CHECK）；不清空输入"]
    CR -->|"FAILED"| F["保留顺序/正文/草稿；显示原因；问题消除后新号重试；新成员待移除按正式身份确认"]
    B --> W
```

**主流程 F05-P3：脚本编写与精确来源引用**

```mermaid
sequenceDiagram
    actor U as 作者
    participant SE as ScriptEditorController
    participant RP as ReferencePickerController
    participant Q as AssetQueryService
    participant St as StructureService
    participant SC as SaveCoordinator
    participant C as AssetCommandService
    U->>RP: 选原文来源
    RP->>Q: search(Kind.NOVEL) + versions(...)
    RP->>St: chapters(query, 选定原文具体版)
    St-->>RP: OK List<ChapterEntry> / FAILED
    RP-->>SE: 选定整本 Ref 或 章 Ref+sourceNovel+chapterIndex
    U->>SE: 填名称/剧情/动作/对白，添加角色/场景/道具引用
    SE->>SE: 本地校验名称/至少一项内容/章节存在
    SE->>SC: 保存脚本，经统一检查后冻结稿件并分配操作号
    SC->>C: save(Write, AssetEdit(kind=SCRIPT,...))
    C-->>SC: OK Receipt / CHECK / FAILED / UNKNOWN
    SC-->>SE: 应用结果；来源仍为所选具体版，不随原文新版变化
    Note over SE: 跨项目/不存在/自引/成环由 Core 返回 FAILED；展示 cycle，保留脚本内容
```

**主流程 F05-P4：按脚本只读查看与全序调整（T15/C09）**

```mermaid
sequenceDiagram
    actor U as 作者
    participant SH as ShotEditorController
    participant St as StructureService
    participant Q as AssetQueryService
    participant SC as SaveCoordinator
    U->>SH: 选择脚本确切版作为筛选
    SH->>St: order(SHOTS)
    SH->>Q: 逐成员 summary(current)+detail(current)
    SH->>St: 再读 order 复核 revision
    alt 读取失败或修订变化
        SH-->>U: 提示重读/取消；不使用旧匹配
    else 同一 revision
        SH-->>U: 只读显示甲、丙，编排写入零次
        U->>SH: 清除筛选，选丙并上移两次
        SH->>SH: 全序变为丙、甲、乙、丁，保持选中丙
        SH->>SC: 提交完整编排意图，经 submitChecked 核对
        SC->>St: saveShots(Write, 完整 ShotOrder 且 filterScript 为空)
        alt OK
            St-->>SC: Receipt(structureRevision/Bindings)
            SC-->>SH: 更新 order revision；取消标记/选中保持；不增无关内容版
        else CHECK/STRUCTURE_CONFLICT
            St-->>SC: Problem(differences/current)
            SC-->>SH: 保留本地新序与选中；展示最新结构；不整单写
        else UNKNOWN/FAILED
            SC-->>SH: 保留本地；按四态处理
        end
    end
```

**主流程 F05-P5：复制/安全移除（A14 P1）与未知保存分支**

```mermaid
flowchart TD
    A["选中分镜"] --> B{"复制 或 移除"}
    B -->|"复制"| C["detail(源当前版) → 生成新 local DraftId/copiedFrom/完整内容引用副本"]
    C --> D["插入本地序列；选中副本；自动暂存 ShotOrder 草稿"]
    B -->|"移除已保存分镜"| E["DependencyService.usage(assetId)"]
    E --> F{"查询结果"}
    F -->|"FAILED/UNKNOWN"| G["停止移除；保留编排；显示原因/重试"]
    F -->|"OK Usage"| H["列引用方/位置；用户确认?"]
    H -->|"取消"| G
    H -->|"确认"| I["Removal(assetId, usage.revision)；只从本地当前序列移除"]
    I --> J["SaveCoordinator 核对后保存完整 ShotOrder 与 removed"]
    J --> K{"结果"}
    K -->|"OK"| L["新/副本得新身份；被移除仅退出编排，旧版/下游可追溯"]
    K -->|"CHECK STRUCTURE_CONFLICT"| M["保留本地/待移除；重读引用方/结构后重新确认"]
    K -->|"UNKNOWN"| N["原 OpKey 待核对；不重复移除/不误删；待交付后 acknowledge"]
    K -->|"FAILED"| O["保留原稿与待处理修改；原因展示；可重试"]
```

**主流程 F05-P6：计划内手工步骤交接与失效阻断（A-D02）**

```mermaid
sequenceDiagram
    actor U as 作者
    participant E as PlanStepHandoff
    participant P as UpdatePlanService
    participant S as SaveCoordinator
    participant C as Core
    E->>P: 按 Location 读取计划，只定位不发 STARTED
    opt 用户明确开始，步骤 READY 且目标和前置复验通过
        E->>P: 独立反馈 STARTED，STARTING 期间阻断
        E->>P: OK 后 get 复验 RUNNING，匹配才转 ACTIVE
    end
    opt 无在途或未决操作且用户明确确认退出
        U->>E: EXITED，清空步骤和旧确认，不修改计划
    end
    U->>S: 保存、重确认或重定基准，统一进入 submitChecked
    alt 无计划或 EXITED，独立提交条件满足
        S->>C: 独立保存，Write.step 为空
    else ACTIVE 且全部检查通过
        S->>C: Write.step 为当前步骤 UUID
        alt OK
            C-->>S: Receipt，事务内已完成步骤
            S->>P: 重读 DONE 与结果，不重复推进
        else CHECK
            S-->>U: 展示差异，重确认仍走统一检查
        else 仅保存确定失败
            S->>E: RESTORING，核实失败并复验原稿保护
            E->>P: 核对 BLOCKED，必要时先单独反馈 FAILED
            opt 同一手稿和前置均有效
                E->>P: 另键反馈 READY_TO_ACCEPT
                E->>P: OK 后查回 AWAITING_ACCEPTANCE，复验后转受限 ACTIVE
                E-->>U: 仅可确认重存原稿，仍经统一检查
            end
        else UNKNOWN
            S->>C: 只查原保存键，查明终态后走同一分支
        end
    else 未开始、失效、在途、未决或确认过期
        S-->>U: 无新操作号及保存调用，未知反馈仅按原反馈键核对
    end
```

**异常与恢复分支汇总（F05）**

| 场景 | A 的动作 | 保留/禁止 | 下一步 |
| --- | --- | --- | --- |
| 非法 UTF-8/空文件/读取失败 | 停止预览，不调用保存 | 无正式资产；显示转换编码/非空原因 | 重选文件；重试读取 |
| 分章无标题/识别失败 | 回退单章“第一章”可改名 | 原文无丢失，不改源 | 用户确认单章或纠误 |
| 保存 CHECK 重名 | 展示 matches/身份差异；用户确认 | 保留预览/草稿/准备/输入；不自动覆盖 | 新 `OperationId`+`Evidence`；证据变化再 CHECK |
| 版本/结构冲突 | 展示 `differences`/当前稿/差异；不自动合并 | 保留本地完整调整与顺序/草稿；旧版不变 | 查看后重定基准（新号）或取消/重载（先确认）；结构冲突重读后由用户重应用 |
| 整书 N/M/B/C 冲突 | 展示 `Change(N,current)` 或 `Change(B,C)`，按 AssetId 对照现行组合/章版 | 整单不写；保留完整章序/正文/草稿；不静默跟随 C；移除不删章资产/指针 | 保留 M、采用 C、明确重定 B=C 后保留修改另存、或由核心视图切回/恢复后重读 |
| 计划上下文失效/STARTED 未决 | 显式阻断正式保存并提示原因；只允许查看/暂存或核对原反馈 | 不静默转普通编辑；不新建保存号；不伪报失败 | 核对至终态、重读计划；只有用户明确退出计划上下文后才可普通保存 |
| 计划内仅保存确定失败且手稿有效 | 落实失败，转 RESTORING，核实 BLOCKED 并复验目标、前置与手稿保护后反馈 `READY_TO_ACCEPT` | 不伪造成功，不自动推理或重存 | 反馈成功且查回 `AWAITING_ACCEPTANCE` 后转受限 ACTIVE，用户确认重存原手稿。反馈未知只查原键 |
| 确定失败 FAILED | 定位字段/引用/原因 | 保留正文/顺序/引用/草稿 | 修正后新号重试；引用环展示 `cycle` |
| 未知 UNKNOWN/PENDING | 保留原 `OpKey`/冻结快照，所有保存入口阻断新号 | 保留输入/草稿/必要保护；不把 PENDING 当失败；不确认/不清稿 | `pending`/`receipt` 核对外层/内层（含内层 CHECK）；终态落实后按原状态 acknowledge |
| 保存期间继续输入 | 冻结 seq8；输入 seq9 留内存/草稿队列；回执先改绑主稿/嵌套成员/版本身份/结构依据 | 不用回执清空新输入；禁止移除在途新分镜，章节移除按正式身份核准；同序异内容不覆盖 | 成功后 seq9 仍脏，按新基准暂存后再次保存 |
| 晚到暂存/旧会话响应 | 复核 session、DraftId、序号/generation；丢弃 | 不覆盖新稿/不复活已放弃稿；不应用到新项目 | 页面/标签忽略 |
| 草稿基准已变 | 恢复后标未保存并提示基准差异 | 不自动用当前版覆盖；不自动合并 | 用户对照/重定基准或重载 |
| 移除引用查询失败 | 停止移除 | 不物理删除、不改变编排 | 重试 `usage`；仍失败可取消 |
| 撤销后新编辑 | 清空 redo | 不修改正式版/历史 | 可暂存/保存新的本地状态 |
| 项目切换失败/目标载入失败 | app 恢复旧上下文；A 保留旧内容 | 不进入空白工作区、不把旧数据写入目标 | 重试/取消；旧草稿仍在 |

#### 3.2.8 类设计

##### 3.2.8.1 类图

```mermaid
classDiagram
    direction TB
    class EditorTabProvider
    class EditTab
    class NovelEditorController
    class TxtImportController
    class Utf8TxtReader
    class ChapterSplitPlanner
    class ScriptEditorController
    class ShotEditorController
    class ShotFilterMatcher
    class ShotOrderPlanner
    class ShotCopyRemoveController
    class DraftCoordinator
    class SaveCoordinator
    class PendingRecoveryCoordinator
    class EditUndoController
    class ReferencePickerController
    class EditorEventRouter
    class PlanStepHandoff
    class StructureService
    class AssetQueryService
    class AssetCommandService
    class DraftService
    class DependencyService
    class UpdatePlanService
    class TaskManager

    EditorTabProvider --> EditTab
    EditTab --> NovelEditorController
    EditTab --> ScriptEditorController
    EditTab --> ShotEditorController
    EditTab --> EditUndoController
    TxtImportController --> Utf8TxtReader
    TxtImportController --> ChapterSplitPlanner
    TxtImportController --> StructureService
    TxtImportController --> SaveCoordinator
    NovelEditorController --> StructureService
    NovelEditorController --> AssetQueryService
    NovelEditorController --> SaveCoordinator
    ScriptEditorController --> AssetCommandService
    ScriptEditorController --> AssetQueryService
    ScriptEditorController --> ReferencePickerController
    ScriptEditorController --> SaveCoordinator
    ShotEditorController --> StructureService
    ShotEditorController --> AssetQueryService
    ShotEditorController --> AssetCommandService
    ShotEditorController --> ShotFilterMatcher
    ShotEditorController --> ShotOrderPlanner
    ShotEditorController --> ShotCopyRemoveController
    ShotEditorController --> SaveCoordinator
    ShotCopyRemoveController --> DependencyService
    ShotFilterMatcher --> AssetQueryService
    ShotOrderPlanner --> StructureService
    SaveCoordinator --> DraftCoordinator
    SaveCoordinator --> PendingRecoveryCoordinator
    DraftCoordinator --> DraftService
    EditUndoController --> DraftCoordinator
    EditTab --> PlanStepHandoff
    PlanStepHandoff --> UpdatePlanService
```

##### 3.2.8.2 类说明与关键方法

F04 已说明的共享类（`AssetEditorModule`、`DraftCoordinator`、`SaveCoordinator`、`PendingRecoveryCoordinator`、`EditorEventRouter`、`PreviewLoader`、`EditorTabProvider`、`EditTab` 等）在此引用不重复；下面给出 F05 主要类。

**1. `TxtImportController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 协调 TXT 选择、后台读取、单章/分章预览、用户调整、确认导入与取消；不自行写文件/资产 |
| 主要字段 | `Session session`；`Path selectedFile`；`String source`；`SplitProposal proposal`；`String name/sourceNote/changeNote`；`DraftId draftId`；`SaveAttempt`（导入提交）；`Job<?> readJob`；`boolean previewing`；`UiScheduler ui` |
| 关键方法 | `void chooseFile(Path p)`；`CompletionStage<Result<String>> readSource()`（`TaskManager.submit` + `Utf8TxtReader`，传配置的读取限额）；`void applySingleChapterMode()`；`void runAutoSplit()`（`ChapterSplitPlanner.plan`，P1；无标题自动回退单章）；`void adjust(...)`（改名/合并/拆分/移动边界/回退，校验覆盖）；`CompletionStage<Result<Receipt>> confirmImport()`（校验名称非空、proposal 有效；构 `NovelEdit(base=null, source, chapters,...)`；经 `SaveCoordinator.save` 校验后由 `StructureService.saveNovel` 提交，首导无原稿，不带计划步骤）；`void cancel()`（取消读取/预览，无保存，无残留） |
| 异常 | 非法 UTF-8/空文件：读取失败显示原因，无 `source` 进入保存；超读取限额明确失败不截断；确认名称为空定位；`CHECK` 展示重名/差异；`UNKNOWN` 保留 `DraftMark`/`OpKey` 待核对（所有保存入口阻断新号）；取消/关闭不产生资产 |
| 依赖 | `Utf8TxtReader`、`ChapterSplitPlanner`、`StructureService`、`SaveCoordinator`、`TaskManager`、`UiScheduler` |

**2. `Utf8TxtReader` / `ChapterSplitPlanner` / `org.panelweft.editor.service`**

- `Utf8TxtReader`：纯函数式/可测试读取器；方法 `CompletionStage<Result<String>> read(Path path, JobControl control, TextReadLimits limits)` 或静态 `ReadResult read(InputStream, JobControl, TextReadLimits)`；字段/本地 `CharsetDecoder`（REPORT/BOM/blank 检查）、buffer 大小、显式 `maxSourceBytes/maxSourceChars` 计数器；`StringBuilder` 初始容量只是分配提示，不限制增长；超限明确 `FAILED/INVALID_ARGUMENT` 并关闭流，不截断原文；不依赖 JavaFX，可在单元测试用内存流/临时文件验证；异常转为安全 `Problem`（不暴露原始路径内容）。`read` 可在后台线程调用，通过 `control.report(Progress("读取原文",bytes,total))` 报告进度、检查取消；内存实测见 `verification-and-plan.md` V01。
- `ChapterSplitPlanner`：无状态/可注入规则集；主要方法 `SplitProposal plan(String source)`、`SplitProposal apply(SplitProposal current, SplitEdit edit)`、`Result<List<ChapterEdit>> toChapterEdits(SplitProposal)`、`boolean validateSpans(SplitProposal)`；内含 `TitleRule`（R1～R3 预编译 `Pattern`）与 `Line`/`TitleMatch` 值对象；不访问服务、不写状态；输入规模/边界/性能见 §3.2.6；纯 Java 可单测。

**3. `NovelEditorController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 已有原文的章节加载、编辑、增删改序、校对、草稿恢复、NovelEdit 提交、绑定改绑与冲突 |
| 主要字段 | `Session session`；`Ref novelAsset`；`NovelEditState state`；`AssetQueryService queries`；`StructureService structures`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`EditUndoController undo`；`PlanStepHandoff planStep`；`UiScheduler ui`；`boolean disposed` |
| 关键方法 | `CompletionStage<Result<Detail>> load(Ref currentNovel)`：`queries.detail(query, currentNovel)` 得 `NovelContent`/名称/`linkRevision`；调用 `structures.chapters(query,currentNovel)` 按章 AssetId 建索引得锁定章版 `M`；逐章 `queries.detail(query, M)` 读取正文；对每个已有章另调 `queries.summary(query, chapterAssetId)` 取独立当前版 `C`；设置 `N=currentNovel`、`B=M`、`currentNovel=currentNovel`，全部完成后进入可编辑；任一章节读取失败显示原因+重试，不用空正文冒充；`openDraft(DraftId)`：按草稿 N 还原 M、另查 C，不重写 B、不自动跟随 C；`void addChapter()`（`new DraftId`、assetId=null、B=null、title="新章节"/可改、body=""）；`void renameChapter(int,String)`/`moveChapter(int,to)`/`editBody(int,String)`/`requestRemoveChapter(int)`（确认；原成员记录 removed，旧章资产/指针不动）；`Result<NovelEdit> buildNovelEdit(long seq)` 调用 §3.2.6 `saveNovelDecision` 生成完整有序 `NovelEdit(base=N 或 null, source first/null, chapters(local,B), removed, notes)`；`CompletionStage<Result<Receipt>> save()`（计划校验通过后由 `SaveCoordinator` 调 `structures.saveNovel`）；`void applyBindings(Receipt)`（先改绑主稿 Binding.local 和章节 Binding.local：N=saved、章 base=saved、重读新组合 M、summary C；首导后 `firstImport=false`、`source=null`、`original=null`；再处理后续新输入/移除新成员意图）；`void exitPlanContext()`（显式退出计划上下文后允许普通保存）；`void close()` |
| 异常/约束 | 空标题本地定位；章名重复/重名由 Core CHECK；`CHECK/VERSION_CONFLICT` 附 `Change(N,current)` 或 `Change(B,C)` 整单不写，保留完整本地调整与草稿并展示具体差异；不静默跟随 C、不自动合并；历史整书未对照或未切回/恢复时不得直接提交；`UNKNOWN` 保留未决原键，所有保存入口阻断；读取失败保留旧输入；`chapter.body` 纯文本；计划上下文失效时阻断保存 |
| 依赖 | `AssetQueryService`、`StructureService`、`DraftCoordinator`、`SaveCoordinator`、`EditUndoController` |

**4. `ScriptEditorController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 脚本新建/加载/字段与来源和引用编辑/校验/保存/草稿恢复/撤销（P1） |
| 主要字段 | `ScriptEditState state`；`AssetQueryService queries`；`AssetCommandService commands`；`ReferencePickerController picker`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`EditUndoController undo`；`UiScheduler ui`；`boolean disposed` |
| 关键方法 | `CompletionStage<Result<Detail>> load(Ref current)`（`detail` 得 `TextContent`、`effective` 分 `Use.SOURCE` 与其它引用）；`void onFieldChanged(...)`（seq++，暂存）；`void chooseSourceMode()`（picker 限 `Use.SOURCE`，`Kind.NOVEL` -> `Purpose.SELECT` 版本 -> `chapters(query, novelRef)` -> 整本或章，核对书版与章序）；`void addReference(Ref, Use, note)`/`changeReference`/`removeReference`（按表 F05-2 校验 `CHARACTER/SCENE/PROP/MATERIAL` 对应类型；`MATERIAL` 仅 IMAGE/FRAME 且按所述 Ref 的 detail 核实可读；不可用显示原因）；`Result<AssetEdit> validateAndBuild(long seq)`（名称非空；`plot/action/dialogue` 至少一项非空白；来源章节存在且章序匹配；链接完整构造 `Link`，来源 `position="source"`，引用 `position` 稳定；`TextContent(plot,action,dialogue)`）；`CompletionStage<Result<Receipt>> save()`（计划校验通过后 `commands.save`）；`void applyBindings`；`void close()` |
| 异常 | 空名称/全空正文/无效章/MATERIAL 类型不符本地失败定位；名重 CHECK；版本/结构冲突保留输入；跨项目/不存在/自引/环由 Core 返回 `FAILED` 并展示 `cycle`；来源不随原文新版变化；不自动推断引用；不使用 Fake 较窄范围否定正式业务 |
| 依赖 | `AssetQueryService`、`AssetCommandService`、`ReferencePickerController`、`DraftCoordinator`、`SaveCoordinator`、`EditUndoController` |

**5. `ShotEditorController` / `ShotFilterMatcher` / `ShotOrderPlanner` / `ShotCopyRemoveController` / `org.panelweft.editor.service`**

| 类 | 职责 | 主要字段与关键方法 |
| --- | --- | --- |
| `ShotEditorController` | 分镜编辑主控制器：加载全序与分镜内容、选择、正文/引用/脚本关联编辑、全序调序/只读筛选及 P1 复制/移除操作入口、保存与草稿 | 字段：`ShotEditState state`；`StructureService structures`；`AssetQueryService queries`；`AssetCommandService commands`；`DependencyService dependencies`；`DraftCoordinator orderDrafts`；`Map<DraftId,DraftCoordinator> contentDrafts`；`SaveCoordinator saves`；`EditUndoController undo`；`ShotFilterMatcher matcher`；`ShotOrderPlanner planner`；`ShotCopyRemoveController copyRemove`；`PlanStepHandoff planStep`；`UiScheduler ui`。方法：`CompletionStage<Result<Order>> loadOrder()`；`CompletionStage<Result<Detail>> loadShot(AssetId/Ref)`（按行按需读取选中详情/摘要；列表只摘要，不一次全载全部正文）；`void onFieldChanged(row, field)`（已有分镜用其 contentDraftId 的 `AssetEdit` 草稿、seq++；新/副本在 orderDraft 暂存）；`void moveUnfiltered(from,to)`（orderDraft）；`void setFilterScript(Ref or null)`（启动 `ShotFilterMatcher.match` 后台作业，回调校验 generation、session、失效标记）；`void requestCopy(row)`（orderDraft 新 local/copiedFrom）；`CompletionStage<Result<Usage>> requestRemove(row)`（`usage` 查询/确认后 orderDraft removed）；`ShotOrder buildSaveOrder(long seq)`（合并完整 members、已有分镜 edit 与 contentDraftId、新副本 edit、removals；筛选时拒写，返回全序后 filterScript=null）；`DraftMark topSubmittedMark()`（见 §3.2.6 分镜分开暂存规则）；`CompletionStage<Result<Receipt>> save()`（计划校验通过后 `structures.saveShots`）；`void applyBindings(Receipt)`（先改绑成员/版本/结构基准与 contentDraftId，再处理新输入/章节移除意图及 P1 命令）；`void close()` |
| `ShotFilterMatcher` | 读取每个成员当前版详情并判断是否引用筛选脚本；读取前后复核 order.revision；丢失/变化返回 STALE；不持 UI 状态 | 方法：`CompletionStage<Result<ShotFilterMatch>> match(ShotOrderSnapshot snapshot, Ref filterScript, Query query, JobControl control)`；`boolean hit(Detail d, Ref script)`（`effective` 中存在 `use==SCRIPT && input.equals(script)`）；`void invalidate()`；字段：`AssetQueryService queries`、`StructureService structures`、`UiScheduler ui`（或由控制器回调） |
| `ShotOrderPlanner` | 只负责全序移动与构造完整 `ShotOrder`。筛选时由控制器拒绝调用 | `moveUnfiltered(rows,from,to)` 只做相邻移动，保留选中身份。`build(rows,revision,removed)` 核无重复、无遗漏，始终使用 `filterScript=null`，P0 拒绝非空 removed |
| `ShotCopyRemoveController` | P1 复制内容/引用副本与安全移除：`detail` 读取源、`usage` 查询与确认、本地待移除记录、失败保留 | 方法：`CompletionStage<Result<ShotRow>> prepareCopy(AssetId source, Ref sourceCurrent, String name, int insertAfter)`（完整复制 `TextContent`/引用、新 local、`copiedFrom`；不复制源身份）；`CompletionStage<Result<Usage>> queryUsage(AssetId)`；`void confirmRemove(ShotRow, Usage, Runnable onChanged)`；`void rebaseRemovalAfterConflict(...)`（用户重新确认）；字段：`AssetQueryService`、`DependencyService`、`UiScheduler` |

**6. `EditUndoController` / `UndoStack` / `UndoCommand` / `org.panelweft.editor.service`**（P1，参见 F04 类 16）

- 为各类 `EditState` 提供命令实现：`SetFieldCommand`（文本/字段前后值）、`ReorderChaptersCommand`/`ReorderShotsCommand`（前后有序 local/asset 标识）、`ChangeLinkCommand`（槽位前后 Ref/Link）、`InsertItemCommand`/`RemoveItemCommand`/`CopyItemCommand`（未提交章节/分镜增删复制）。`apply/revert(EditState)` 只改内存状态，不改任何正式对象；`undo/redo` 成功后通过 `DraftCoordinator.markNewEdit()` 递增序号并安排暂存。保存成功后按 `Binding.local` 将命令内临时成员改绑为正式 `AssetId/Ref`；不能复活临时成员、不能绕过移除确认；无法映射的命令裁剪并提示。
- 编辑器 `TextArea` 通过事件过滤器消费快捷键并调用 `EditUndoController`；没有可撤销/重做时 `WorkspaceTab.enabled()` 不含相应 `TabAction`；切换对象/项目/重开 `clear()`；正式保存保留栈（保存后撤销产生草稿）。

**7. `PlanStepHandoff` / `org.panelweft.editor.service`（A-D02 必选，计划内编辑）**

- 职责：只处理 `Location.plan/step` 导致的手工步骤上下文；普通编辑（无 `plan/step`）不启用。不实现计划视图、不创建/修改计划、不重试推理。字段：`UpdatePlanService plans`；`Session session`；`UUID planId`；`UUID stepId`；`Step step`（最新读取）；`long expectedRevision`；`Ref targetBase`；`List<Requirement> inputs`；`PlanMode mode`（`LOCATED`/`STARTING`/`ACTIVE`/`RESTORING`/`BLOCKED`/`EXITED`/`FEEDBACK_UNKNOWN`）；`Write activeFeedbackWrite`/`OpKey activeFeedbackKey`；`UUID activeStep`；`String blockReason`；`SaveAttempt retrySource`（仅重存原手稿时使用）。
- `CompletionStage<Result<Optional<StepContext>>> load(Location target)`：仅当 `target.plan()!=null && target.step()!=null` 时调用 `plans.get(new Query(session,new UUID), planId)`，查找 `stepId`；保留计划、步骤、所见的 `expectedRevision` 与 `StepSpec` 精确目标 `base`、`inputs`、`issues`；两个标识都空按普通编辑，仅缺其一则阻断。两者齐全时 `mode=LOCATED`，打开只定位，**不发 STARTED**。`get` 失败/步骤不存在/不是 `Work.MANUAL`/步骤目标与 `Location` 目标或编辑基准不一致：仍允许查看与暂存草稿，但 `mode=BLOCKED`，`canSave()=false`，界面明确显示原因和“重读计划/退出计划上下文”。
- 用户确认开始：先重新 `get` 并确认所见修订、步骤状态 `READY`、目标原稿与输入/前置成果仍匹配；以新 `OperationId` 调用 `plans.feedback(Write(session, feedbackOp, null, null, stepId), Feedback(planId, stepId, expectedRevision, Fact.STARTED, null, null, null, null))`；`mode=STARTING`，反馈在途时正式保存阻断。反馈 `OK` 后再核实 `get` 返回步骤为 `RUNNING`/目标/前置可用，才 `mode=ACTIVE` 并允许按计划编辑保存；反馈 `FAILED/CHECK` 显示并 `mode=BLOCKED`，不静默转普通编辑；反馈 `UNKNOWN` 保留原反馈 `OpKey`/固定快照，`mode=FEEDBACK_UNKNOWN`，只按原 `OpKey` 用 `receipt`/`pending` 核对（外层 OK 后内层 OK/CHECK/FAILED 按原状态落实并 `acknowledge`，内层 UNKNOWN 保持），禁止新号重发。
- `canSave()` 与 `activeStepId()` 按下表联合取值。上下文读取、会话及有效性判断由 `submitChecked` 统一执行。计划变化立即撤销先前授权，复验前只允许查看、暂存和核对。未决或在途保存、反馈及恢复期间禁止通过退出或切换绕过核对。

| 本地上下文 | 必须具备的依据 | 保存决策 |
| --- | --- | --- |
| 无计划，或用户明确确认退出后 `EXITED` | 退出清空活动步骤、重存授权与旧确认，不改变原计划。对象仍在也允许独立编辑 | 通过其他检查后独立保存，`Write.step=null` |
| `ACTIVE` 普通处理 | `STARTED` 成功并重读为 `RUNNING`，计划修订、步骤、目标、输入和前置成果匹配 | `canSave=true`，用当前步骤 UUID |
| `ACTIVE` 受限重存 | `READY_TO_ACCEPT` 已成功，重读为 `AWAITING_ACCEPTANCE`，另有有效 `retrySource`，用户确认的仍是受保护的同一原稿 | 仅此稿 `canSave=true`，用同一步骤 UUID。变更内容或资源不得沿用授权 |
| `LOCATED / STARTING / RESTORING / BLOCKED / FEEDBACK_UNKNOWN` 或任一依据不符 | 含反馈未终结、目标失效、计划修订过期、完成后再次操作 | `canSave=false`，显示原因，无新保存号、无 Core 保存调用。不能将空步骤当作普通模式 |

- `activeStepId()` 仅在有效 `ACTIVE` 下返回 UUID。`EXITED` 时 `canSave=true` 且步骤为空。`get` 和各反馈的回调必须匹配当前会话、计划、步骤与本次请求，迟到回调不得激活旧上下文。
- 正式保存带 `Write.step=activeStepId`，由 Core 在同一事务内推进步骤 `DONE`。接到成功回执停用本步保存（本地 `BLOCKED`，原因“已提交”），按 `plans.get` 核对步骤与产出，重读失败只补读。A 不把 `Feedback(Fact.SAVED)` 作为完成推进；`SAVED` 仅可按原成功回执键核实已有结果，不重复推进/不重复创建。
- `beginRecovery` 和 `feedbackReadyToAcceptAfterSaveFailure(SaveAttempt failedAttempt)` 只响应带步骤保存的确定 FAILED。先转 `RESTORING`，核对原失败键与计划身份。若步骤仍为本次 RUNNING 或 AWAITING_ACCEPTANCE，按所见修订用独立键反馈 `Fact.FAILED` 记录原因，已由 Core 确认同次 BLOCKED 则跳过。重读 BLOCKED 后，仅当失败限于保存且目标、原稿、输入、前置成果、草稿次序与资源保护全部有效，才以另一操作号和最新修订反馈 `READY_TO_ACCEPT`，手工步骤的 `task/attempt/saved` 均为空。收到 OK 并重新 `get` 验明同一步骤的 `AWAITING_ACCEPTANCE` 及上述条件，设置 `retrySource=failedAttempt` 并返回受限 `ACTIVE`。由用户重新确认带同一步骤保存，不自动提交。
- 每次计划反馈的 `Write.step` 与 `Feedback.step` 指向同一步骤，反馈写入不携带编辑器草稿。任一反馈失败、返回 CHECK 或依据不符均转 `BLOCKED` 并显示原因，保留稿件。反馈未知转 `FEEDBACK_UNKNOWN`，保留各自原键与所处阶段，仅按原反馈键核对。查明终态只恢复该阶段一次，落实后按原状态确认交付。保存未知仅查原保存键，禁止反馈失败或就绪。成功反馈后复读失败保持阻断，补读时不得重发反馈。重开后无法核实原手稿时不得恢复重存授权。

**8. `EditorTabProvider` / `EditTab` 的 `Location` 解析与视图分发**

| Location 字段 | 解析规则 |
| --- | --- |
| `view=PROJECTS` | 联合装配由 app 处理。无会话时显示欢迎窗口，有会话时打开或复用该项目概览 |
| `view=LIBRARY, session!=null` | 创建 `LibraryTab`；`asset/exact` 可作为初始选中/置顶详情；无 asset 显示当前项目列表；不接受无会话 |
| `view=EDIT, session!=null` | 必须 `asset`、`draft`、`exact` 至少一项非空；`asset` 非空时读 `summary`+`detail(current)`（`exact` 若非当前则只读详情提示，不自动换当前）；`draft` 非空时优先经 `DraftService.read` 恢复或新稿意图；`plan/step` 交给 `PlanStepHandoff`；初始加载期间显示加载/失败重试，不创建空实体的假保存 |
| 不支持的字段组合 | 抛参数错误给工作台转为失败；不静默忽略、不自动跨项目定位 |

**主要方法表（F05 关键类）**

| 类.方法 | 输入 | 返回/异常 | 协作对象 |
| --- | --- | --- | --- |
| `TxtImportController.confirmImport()` | 已读取 `source`、合法 proposal/name | `CompletionStage<Result<Receipt>>`；本地失败 immediate FAILED | `SaveCoordinator`→`StructureService.saveNovel` |
| `ChapterSplitPlanner.plan(String)` | 去 BOM UTF-16 `source` | `SplitProposal`；内部规则异常回退单章；不抛业务异常 | 无 |
| `NovelEditorController.buildNovelEdit(long)` | 当前 `NovelEditState`（N/M/B/C、章节顺序、removed）+ 冻结序号 | `Result<NovelEdit>` 或本地/CHECK `Problem`（`Change(N,current)`/`Change(B,C)`） | `AssetQueryService`、`StructureService` |
| `NovelEditorController.applyBindings(Receipt)` | 保存 OK 回执 | 先改绑主稿/章成员/版本/M/C，再处理后续输入；不抛 | `DraftCoordinator` |
| `ScriptEditorController.validateAndBuild(long)` | 当前脚本字段/来源/引用（表 F05-2 用途） | `Result<AssetEdit>`；名称/正文/章节/引用/MATERIAL 无效返回本地 Problem | `ReferencePicker`、`StructureService` |
| `ShotFilterMatcher.match(ShotOrderSnapshot, Ref, Query, JobControl)` | 快照、筛选版、查询上下文 | `CompletionStage<Result<ShotFilterMatch>>`；STALE 表示重读 | `StructureService.order`、`AssetQueryService.summary/detail` |
| `ShotOrderPlanner.moveUnfiltered(...)` | 完整列表、相邻位置 | 新全序，越界或筛选时不改序 | 保持选中，编排稿次序递增 |
| `ShotEditorController.save()` | 当前本地完整序/编辑/移除（orderDraft+contentDrafts 合并） | `CompletionStage<Result<Receipt>>`；`Write.submitted` 按 §3.2.6 顶层标记规则 | `StructureService.saveShots`、`SaveCoordinator` |
| `ShotCopyRemoveController.prepareCopy(...)` | 源当前 Ref、新名、插入位 | `CompletionStage<Result<ShotRow>>`；读取失败保留原编排 | `AssetQueryService.detail` |
| `ShotCopyRemoveController.queryUsage(AssetId)` | 待移除资产 | `CompletionStage<Result<Usage>>`；FAILED/UNKNOWN 停止移除 | `DependencyService.usage` |
| `EditUndoController.undo()/redo()` | 无 | `CompletionStage<Result<Unit>>`；无栈/应用失败显示原因 | `DraftCoordinator` |
| `DraftCoordinator.putNow(DraftMark, Edit)` | 冻结快照 | `CompletionStage<Result<DraftHead>>`；迟到结果由回调丢弃 | `DraftService.put` |
| `PendingRecoveryCoordinator.scan()` | 标签激活/重开 | `CompletionStage<Result<List<PendingOperation>>>`；查无记录不判失败 | `ProjectService.pending` |
| `PlanStepHandoff.canSave()/activeStepId()` | 上下文、稿件及复验结果 | `boolean`/可空 `UUID`。EXITED 可独立保存，ACTIVE 仅按表中授权带步骤保存，其他状态阻断 | `UpdatePlanService`、`SaveCoordinator` |
| `PlanStepHandoff.feedbackReadyToAcceptAfterSaveFailure(...)` | 计划内确定保存失败 | `CompletionStage<Result<Receipt>>`。反馈失败阻断，未知仅核对原反馈键，成功后复验才恢复受限 ACTIVE | `UpdatePlanService`、`ProjectService`、`AssetCommandService` |

#### 3.2.9 应说明的问题与限制

1. **原文无损与区间（已确定）**：`NovelEdit.source` 保留首次确认的完整去 BOM UTF-8 文本（严格解码后的 Java String，保留所有换行/空白）；所有 `ChapterEdit.original` 区间以 UTF-16 下标表示，左闭右开，首尾相接覆盖 `[0, source.length())`，不切 CRLF/代理对。标题可与展示正文分离，标题行保留在 `source` 中，序言/未归属文字保留在首章正文或明确序言章/最后章区间；Core 无须重跑自动分章，只验证覆盖结构与归属。
2. **单章 P0 优先**：整篇单章不依赖规则；默认名“第一章”可改；离线自动分章仅在 P1 且完全本地规则，无 AI、无外部请求、无新工作流；识别失败/无标题回单章，不弹错阻断导入；`A02` 不新增资产类型或服务。
3. **“分镜正文可单独暂存”与编排草稿（已确定）**：已有分镜正文/引用修改使用单独 `AssetEdit` 草稿（`DraftHead.kind=SHOT, base=行当前 Ref`，稳定 `contentDraftId`）；编排/新增/副本/移除使用 `ShotOrder` 草稿（`DraftHead.kind=SHOT, base=null`，依据在 `ShotOrder.revision/members.base/removed，filterScript=null`）；正式 `saveShots` 合并两者，按结构依据与 `Binding.local` 改绑成员/身份。A 不另外建“脚本内分镜顺序表”或第二套分镜库；真实联调按组长 J21/J22 等验证。
4. **脚本筛选只读**　只展示当前正式版实际引用所选脚本版的分镜。筛选不写槽位、草稿或正式序列。清除后在全序调整，`ShotOrder.members` 始终完整，`filterScript=null`。成员、顺序、脚本归属或修订变化时重读，迟到结果不得替换本地输入。
5. **P1 复制与移除**：副本仅复制具体内容与引用版本（`Detail.effective` 中的具体 Ref），不把 `copiedFrom` 当制作引用；副本正式身份由 Core 分配；移除只退出当前编排，不删资产/历史/下游；必须先 `usage` 查询，查询失败或 UNKNOWN 停止，确认后记录 `Removal.usageRevision`；写前 Core 复验。撤销重做可回退未提交的复制/移除，正式保存后撤销只改草稿/新编辑，不回滚正式版。
6. **撤销范围**：P1 限定当前编辑会话，文本字段/章序/分镜序/引用与未提交增删复制；不提供跨对象/跨项目/重开恢复；不纳入正式保存、停用、归档、导出、引用复核决定。保存后保留栈，后续撤销产生较新序号草稿；切换对象/关闭清空。仅通过扩展准入后启用。
7. **章节/来源版本与整书基准（已确定）**：脚本来源必须指定具体原文版或章节版并保留 `sourceNovel` 与 0 起 `chapterIndex`；原文升级不改旧脚本来源；章节不存在或章序不匹配于指定版时本地阻止。整书 N/M/B/C 规则按 §3.2.6 `saveNovelDecision`；不静默跟随 C、不部分提交；移除只退出组合。A 不设计 Core 的版本环检测/更正/历史视图；引用自引/成环/非法由 Core 返回 `Problem.cycle`，A 展示不改写。
8. **限制与不能解决的风险**：长篇 `TextArea` 性能、自动暂存间隔、保存/暂存并发时序、真实 Core 的整书 N/M/B/C 与草稿改绑（J19/J20）、分镜双类草稿与回执（J21/J22）、计划步骤交接时序、`DecodeBudget` 限额（J23/J24）及真实进程恢复需联调实测（`verification-and-plan.md` §3）。A 不能替代 Core 做资源回收、版本恢复或事务恢复协调；遇到 Core UNKNOWN 只核对原操作，不自行判定失败或重发。

#### 3.2.10 界面设计与说明

所有界面均在工作台 `EDIT` 标签页内，按 `Location`/kind 显示对应面板；不新建主窗口，不复制全局菜单；保存/撤销/重做通过工作台 `WorkspaceTab.enabled/execute` 暴露。所有状态文字化。

**F05-UI1 原文导入预览（`NovelImportPane`，P0/P1 共用）**

```text
导入小说原文
文件：[选择 TXT…] 文件名/大小/读取进度：已读 2.3 MB / 5.0 MB [取消读取]
原文名称* [长夜将明           ] 来源备注 [可选] 变更说明 [可选]
方式：(•) 整篇作为一章（P0）  ( ) 识别独立标题分章（P1，本地规则）
状态：读取中… / 读取失败：非 UTF-8，请转换编码后重选 / 原文为空 / 超过读取限额（明确限额，不截断） / 读取完成
┌─ 原文预览（只读，保留段落与换行，不执行内容）─┬─ 分章候选（P1）──────────────────────┐
│ 第一章 初雪                       │ 1. 第一章 初雪  [改名] [取消为正文] [上移][下移] │
│ ……原文文字……                     │    区间 [0, 120)  正文预览……                    │
│                                   │ 2. 第二章 旧站  [改名] [取消为标题]             │
│                                   │ 序言：[并入首章正文 ▼ / 单独为序言章]           │
│                                   │ [添加为标题行…] [调整边界…] [改回整篇一章]       │
└───────────────────────────────────┴───────────────────────────────────────────────┘
[确认导入] [取消]     错误：名称不能为空 / 标题行不能为空 / 识别失败已回退单章（可改名）
```

交互状态：选择文件后后台严格读取，显示确定字节进度（未知时不确定进度/当前阶段），可取消；解码失败阻止进入确认且不保存；单章模式不调用 `ChapterSplitPlanner`，预览全文并默认名“第一章”；P1 识别中显示本地处理状态（无网络），候选可改名/调整/回退，区间重叠/非法边界调整显示原因并保持上次有效预览；调整后取消直接退出，无资产残留；确认后显示“保存中/成功（新原文版号、创建方式外部导入）/重名 CHECK/冲突/未知待核对/失败”，并保留预览/输入供重试或返回修改；保存成功进入 `NovelEditorPane`；`CHECK/UNKNOWN` 期间不丢失原文和候选。

**F05-UI2 原文与章节编辑（`NovelEditorPane`）**

```text
原文：长夜将明（T-03…） 当前版本 v2 / 共 3 版 状态：未保存（草稿已暂存 seq 8） [保存] [放弃修改…]
〔计划步骤横幅：步骤“校对第二章”（计划 r3，状态可执行/RUNNING） [开始处理] [重读计划] [退出计划上下文]〕
  失效时：计划步骤已失效/目标不符：正式保存已阻断，仅查看/可暂存；核对后可重读或明确退出计划上下文
[继续编辑 / 有更早草稿 seq 7：恢复并继续编辑 / 丢弃草稿]（有草稿时提示）
┌─ 章节列表（顺序即保存顺序） ────────┬─ 选中章：第二章 旧站 编辑 ─────────────────────┐
│ 1 第一章 初雪  M v1/C v1 [↑][↓][改名][移除]│ 标题* [第二章 旧站          ]                │
│ 2 第二章 旧站  M v1/B v1/C v2 *未保存 [↑][↓]│ 整书基准 N v2；组合锁定 M v1；编辑基准 B v1；章当前 C v2 │
│ 3 第三章 归途        …                │ 正文（纯文本，保留换行）                     │
│ [新增章节]                           │ ┌───────────────────────────────────────┐   │
│                                      │ │ ……可编辑正文 TextArea……                 │   │
│                                      │ └───────────────────────────────────────┘   │
└──────────────────────────────────────┴──────────────────────────────────────────────┘
底部：来源/创建方式：外部导入 v1      [保存] [撤销] [重做]（P1）
状态条：保存中… / 保存失败：原因 [重试] / 冲突：当前已更新 [查看当前稿] [重定基准…] [取消保存]
冲突差异浮层：Change(N,current) / Change(B,C)（按章 AssetId 对照现行组合/章版）；[保留 M] [对照后采用 C] [明确重定 B=C 后保留修改另存] [取消保存]；重载/放弃需二次确认
```

行为：章节列表按本地保存顺序排列并显示 M/B/C 文字，移动保持选中并预览新顺序，取消移动恢复原序；标题空定位字段，删除/移除先确认（取消不改），移除仅退出新组合、不动章资产/指针；正文 `TextArea` 纯文本，不把标题当正文；XML/脚本字样纯文本显示；保存期间可继续编辑但快照冻结，新输入仍标未保存；草稿恢复按 N 还原 M、另查 C，恢复后标未保存，B/C 不同明确提示，不静默跟随 C；读取失败显示重试不清空已有编辑；冲突保留完整本地调整/顺序，重定基准或重载需确认；计划内编辑失效时保存被阻断且可显式退出上下文；首导成功后 `source` 保留但后续编辑只提交章节修订，不把脚本写回原文。

**F05-UI3 脚本编辑（`ScriptEditorPane`）**

```text
脚本：第一话 初到（SC-01…） 当前版本 v2 / 共 2 版 状态：未保存（草稿已暂存 seq 5）
┌─ 脚本信息/正文 ─────────────────────────┬─ 原文来源（具体版本）──────────────────────┐
│ 名称* [第一话 初到          ]            │ 来源：原文《长夜将明》v1 / 第二章 旧站 [更换] [清除] │
│ 剧情 [....................................]│      （整部原文 v1 / 或 不选来源）           │
│ 动作 [....................................]│ 引用（具体版本；*待保存）：                   │
│ 对白 [....................................]│  角色 小安（A-02…）v2  用途：主角  [改选][移除*] │
│                                          │  场景 旧车站（S-04…）v1  [改选][移除*]          │
│                                          │ [添加引用…]                               │
└──────────────────────────────────────────┴────────────────────────────────────────────┘
底部：[保存] [放弃修改…] / 保存中… / 冲突… / 失败原因 [重试] / 待核对 [核对]
错误：名称不能为空（定位名称）/ 剧情、动作、对白至少一项非空 / 来源章节不存在于原文 v1（定位来源区）
```

行为：引用区只显示确切版本（同名项用资产标识区分）；来源选择器子页复用检索+版本+章节；改选/移除进入待保存，可取消移除；原文新版本不自动改来源；历史版允许选择，不可用版本显示原因并禁用确认；保存结果/冲突/未知按统一状态条；不自动推断引用，不强制制作依据；切换对象/关闭走离开保护。

**F05-UI4 分镜编辑与编排（`ShotEditorPane`）**

```text
分镜：当前原文/脚本项目  顺序修订 r12  状态：未保存（编排草稿已暂存 seq 9 / 本格正文草稿 seq 4）
筛选脚本：[《第一话 初到》v2 ▼] [应用筛选] [清除筛选]  全序 4 格（筛选后只读）
┌─ 分镜顺序（选中保持） ────────────────┬─ 选中：2 检票（P-12…） 正文/引用 ────────────────┐
│ ☐ 1 进站（P-11…） 已保存              │ 名称* [检票                  ]                   │
│ ☑ 2 检票（P-12…） *未保存  待补充     │ 画面描述 [....................................]    │
│ ☐ 3 上车（P-13…） 已保存              │ 动作     [....................................]    │
│ (*) 4 候车（P-14…） 新建*未保存     │ 对白     [....................................]    │
│  [上移] [下移] [取消调序] [添加到末尾]│ 关联脚本版本：[《第一话》v2] [清除] [选版本…]     │
│                                      │ 引用：角色 小安 v1（历史版，可选合法） [改选][移除*] │
│                                      │      [添加引用…]                                │
└──────────────────────────────────────┴────────────────────────────────────────────────┘
筛选中：只显示命中项、实际脚本版和只读详情，提示“清除筛选后在全序调整”
底部：[保存] / 保存中… / 结构冲突：顺序或脚本归属已变 [重读并查看] [取消本地调序]
```

行为：行号按当前本地顺序连续显示（1 起，仅显示，不替代身份）；选中保持；空白正文显示“待补充”而非虚构内容；编排草稿与已有分镜正文草稿分开状态显示；筛选读取详情期间显示“正在核对 N 个分镜…”、可取消；筛选只读，命令层拦截写入；筛选依据变化/`ORDER_CHANGED`/`CURRENT_CHANGED`/`LINKS_CHANGED` 重读并作废旧匹配，不自动提交；全序调序、正文、引用按两类草稿暂存，保存失败保留全部；引用区按表 F05-2 显示用途/类型，`MATERIAL` 只对 IMAGE/FRAME 可用；在 P1 启用后，复制弹窗确认副本名称/插入位置，保存前只显示“新副本*”；移除先显示查询中，查询失败停止不删，确认后列引用方并只移出当前编排，旧版/页面不变；结构冲突保留本地完整顺序/选中并展示差异，重读对照后由用户重新调整或取消；保存成功后选中保持（副本绑定后选中副本）、连续编号，新输入仍标未保存；计划上下文失效时保存被阻断。

**F05-UI5 草稿恢复、冲突与离开确认（共用子页/覆盖层）**

```text
[草稿恢复]  发现“检票”草稿（seq 8，起始版本 v1；当前正式版已为 v2）
             内容预览/摘要（只读）     [恢复并继续编辑（仍标未保存）] [丢弃草稿] [取消]
             草稿读取失败：原因 [重试]（不影响查看当前正式版）

[版本冲突]  保存未完成：当前稿已更新，本次未覆盖。本地基准 v1 / 现行 v2
             差异：…（版本、引用、章节列表）   [查看当前稿（只读）] [重定基准后继续…] [取消保存]
             重新加载当前稿将丢弃本地修改，确认？ [取消] [确认重新加载]

[整书冲突]  Change(B,C)：下章 组合锁定 M v1 / 编辑基准 B v1 / 章当前 C v2
             [保留 M（撤去本章改动）] [对照 B 与 C] [明确重定 B=C 后保留修改另存] [取消保存]

[计划失效]  计划/步骤已变化，正式保存已阻断；可继续查看/暂存，或 [重读计划] [明确退出计划上下文] 后独立保存

[离开确认]  当前“检票”有未保存修改。
             [保存] [放弃修改…] [取消]
             保存失败/冲突/核对未完：保留当前编辑，不关闭；新输入需重新询问
```

所有确认在生效前可取消；放弃需二次确认并说明不可恢复；冲突不自动合并/覆盖；重载前必须确认放弃本地；保存中重复点击复用原确认；结果待核对时只显示核对入口，不显示成功或新的同名提交。

---

## 4. 共享机制与跨模块交互

### 4.1 四态结果与公共契约强制核对

A 对每个公共服务返回统一经 `ResultPolicy`/各控制器处理，不把 `CHECK`/`UNKNOWN` 混同失败：

| 状态 | A 的统一动作 | 允许的下一步 | 禁止 |
| --- | --- | --- | --- |
| `OK` | 读取 `value`，复核 `Session`/tag/请求号；先落实到界面/对象/绑定，再按原状态 `acknowledge` 已持久化终态 | 继续正常流程/按需重读 | 把旧快照当当前；忽略回执变更；未落实即确认 |
| `CHECK` | `value==null`，读取 `problem`；按 code 展示 `matches/differences/cycle/evidence`；保留本地输入/草稿/准备 | `DUPLICATE_NAME` 新 `OperationId`+原 `Evidence` 确认；版本/结构冲突查看差异后重定基准（新号）或取消/重载；证据变化重新 CHECK | 自动当失败丢弃输入；用 Evidence 绕过版本/结构冲突；用旧依据覆盖 |
| `FAILED` | 显示安全原因/定位；按 code 保留/清理资源；明确未生效才允许新尝试；落实后按原状态 `acknowledge` | 问题消除后新号重试；`SESSION_INVALID` 重选项目；字段错误修正 | 把失败当未发生而静默重试；泄露堆栈/正文/路径；UNKNOWN 当失败 |
| `UNKNOWN` | `problem.code==PENDING`；保留原 `OpKey`、未决 `SaveAttempt`/冻结快照、输入与必要准备；不丢弃未决保护；所有保存入口阻断新号 | `pending`/`receipt` 核对原结果（外层 OK 才读内层）；内层 OK/CHECK/FAILED 落实后按原状态 `acknowledge`；UNKNOWN 不确认；证据不足保持待查 | 新 `OperationId` 重提；当失败清除/重建；释放占用导致误删；反复自动推理；换入口绕过 |

**强制核对项落实位置**

| 契约 §4.1 项 | A 的落实位置/行为 |
| --- | --- |
| 1. 区分四态；CHECK 展示差异并重新确认；确定失败才新操作；UNKNOWN 原 OpKey 核对；终态落实后按原状态确认 | §4.1、F04/F05 四态表、`SaveCoordinator`（所有入口未决拦截/外层内层/CHECK）、`ImageImportController.verifyItem`、`PendingRecoveryCoordinator`、§4.6 计划失效阻断 |
| 2. 项目切换/重开核对 Session、`Query.request`、待交付操作、编辑状态；旧会话结果丢弃 | `RequestToken`/generation + `PendingRecoveryCoordinator` + `UiScheduler` 复核 `session`；`ProjectEntryController.open` 不预清旧状态；离开保护 §4.4 |
| 3. 用 Ref 定位具体版；当前版/历史版/版本总数/显示序位独立；停用/失效/变化按 Core 结果不自行判定清空 | `AssetBrowserController`、`ReferencePickerController`、`VersionInfo`/`Detail` 展示、§3.1.9 第 5/6 条；`ASSET_STATE_CHANGED`/`VERSIONS` 事件重读 |
| 4. 同图不同准备用 `PreparationId`；持有预览/草稿等保护按契约释放，不删原件 | `ImageImportController`（每项独立准备/释放）、`HandEditController`（草稿保护与准备）、`PreviewLoader`（handle try-with-resources，close/异常释放） |
| 5. 编辑/暂存/保存按 DraftId 与编辑次序核对；保存后新输入保留，不以收到回执清空更新内容 | `DraftCoordinator`/`DraftState`、`SaveCoordinator`、§3.2.6 算法；先改绑主稿/嵌套成员/版本/结构依据再处理新输入；同序异内容不覆盖；新成员移除按正式身份确认 |
| 6. 提交后事件驱动按需重读；正确订阅/注销；重放/失败不重复业务动作 | `EditorEventRouter`（订阅指定 session topics、去重、`deactivate`/`close` 注销）；事件仅刷新不写；自身成功靠回执，不靠事件触发二次提交 |

**异常代码到 A 的处理表（§4.7）**

| Code | A 的处理（按场景） |
| --- | --- |
| `SESSION_INVALID` | 丢弃旧会话回调；停止该标签新请求；通知工作台关闭/重选项目；保留内存输入直到离开流程处理（不写入新项目） |
| `FORBIDDEN` | 显示无权/只读原因；禁用相应写入口但保留浏览；不绕过 Core 锁 |
| `INVALID_ARGUMENT` | 定位本地字段/参数/文件；原文/图片尺寸或资源预算超限给出限额并明确失败、不截断；保留当前输入；修正或重选后重试 |
| `STALE_QUERY` | 丢弃旧页/旧列表，保留条件，用新请求号从头读（并保留失败提示） |
| `DUPLICATE_NAME`（CHECK） | 展示 `matches` 的同名对象/ID/当前版；可取消；确认用新 `OperationId`+`Evidence`；内容变化重新校验 |
| `ASSET_MISSING`/`VERSION_MISSING` | 指出资产/版本已缺失，重新选择/刷新；不自动用当前版替换 |
| `RESOURCE_UNREADABLE` | 预览占位+原因+重试；`inspect` 报告事实；阻止无效新关联/导出（B）；保留已有字段/引用 |
| `RESOURCE_BUSY` | 准备/占用仍被在途/未决保护或 `DecodeBudget` 并发预算不足：显示原因，准备可稍后重试，暂不释放/不清理，待原操作终结/核对或额度释放；不误删、不当作原件损坏、不登记 `BROKEN` |
| `VERSION_CONFLICT`（CHECK） | 展示 `differences`（`Change(N,current)`/`Change(B,C)`/普通 seen-current）；保留本地内容/草稿/准备；查看当前稿/现行组合；按差异保留 M/采用 C/明确重定基准（新号）或取消/确认放弃后重载；不自动合并、不静默跟随 C |
| `STRUCTURE_CONFLICT`（CHECK） | 分镜/原文/页序结构冲突：整单不写；保留本地完整顺序/选择；展示现行结构；重读对照后重新调整或取消；不自动提交旧 revision；分镜筛选冲突保留本地选中 |
| `ILLEGAL_REFERENCE`/`REFERENCE_CYCLE` | 定位引用/字段；展示 `cycle` 路径（如返回）并保留本地内容；用户改选/移除后新号重试；不执行非法变更 |
| `WAIT_CYCLE` | A 仅在计划步骤上下文显示等待环（计划视图主责）；不建计划/不执行/不伪造反馈 |
| `OPERATION_MISMATCH` | 不改原回执；停止复用同号异内容；提示核对用户意图，生成新操作号前先确认 |
| `PENDING`（UNKNOWN） | 保留原 OpKey/未决 SaveAttempt/冻结快照/输入/必要保护；显示“待核对”；所有保存入口只允许核对原操作；查 `pending`/`receipt`（外层 OK 才读内层，内层 CHECK 恢复）；不重提、不确认、不清稿 |
| `CANCELLED` | 读取任务/读取已安全取消；保留已完成成功项；不把取消成功当已提交；不撤销其他成果 |
| `STATE_CONFLICT` | 读最新状态/阻止不合法当前操作；例如计划上下文失效的正式保存阻断（Core 调用为零）、重复确认状态/条件不允许；保留输入 |
| `PERSISTENCE_ERROR`/`INTERNAL` | 确定失败才报失败；保留最后可靠状态/诊断号；结果不明按 UNKNOWN 核对；不展示堆栈/敏感信息 |

### 4.2 草稿、自动暂存与资源生命周期

- 每个编辑对象新会话生成稳定 `DraftId`，`sequence` 从 0 起，文本/字段/引用/顺序/增删/撤销/重做每次有效变化递增；自动暂存与正式保存都以 `DraftMark(draftId, sequence)` 冻结完整 `Edit` 快照。`DraftService.list(window, null)` 包含未建稿；批量图片导入不使用编辑草稿 `DraftMark`。整书 `NovelEdit` 组合暂存（N、章 local/B、顺序、removed）；分镜编排用 `ShotOrder` 草稿，已有分镜正文用单独 `AssetEdit` 草稿，两类分开。
- 自动暂存默认策略：停顿 800 ms 防抖、连续输入最长 5 s 必须触发一次（可配置，待实测）；同一 `DraftId` 同时最多一个在途 `put`，新编辑排队最新快照；正式保存期间暂停新 `put`（已有在途请求按其回执处理），保存终态后**先**改绑主稿、嵌套成员、版本与结构依据，**再**处理新输入并暂存。
- 恢复：打开对象/项目激活经 `DraftService.list/read` 找最近成功草稿；恢复后 `dirty=true`、保存状态“未保存（已恢复草稿）”，不自动正式保存；整书恢复保留 N、章 local/B、顺序/removed，按 N 还原 M 并另查 C，不重写 B；基准变化提示对照，不以当前版静默替换；草稿读取失败不阻塞正式版打开；丢弃草稿只在用户明确确认后按 `through` 执行，迟到 `put` 不复活。
- 清理/顺序：正式保存由 Core 在同事务推进已处理次序、清除已覆盖稿；A 不自行调用 `discard` 清理新输入；用户放弃经 `discardConfirmed` 只丢弃所确认的 `DraftMark`，有新编辑则拒绝旧放弃。首存在途新分镜禁移除，保留输入 9。若 8 新建的章节在 9 中移除，按 `Binding.local` 转成正式成员待确认移除。P1 撤销栈按正式身份改绑，不复活临时成员。收尾：先按 `Binding.local` 改绑主稿/嵌套成员/版本/结构依据并重读新基准，再判断 `sequence > submittedSeq`；已存同序稿仅在内容、基准、编辑关系一致时复用，同序异内容不得覆盖、保留当前输入。关闭标签/切换项目不触发保存；`close()` 释放定时器/订阅/预览句柄，草稿与未消费准备按 Core 保护和离开流程处置。
- 资源/图片句柄：每个 `PreparedImage` 独立 `PreparationId`；暂存不消费有效准备，暂存成功后可显式释放；A 保留有效准备直到成功消费或用户明确取消/放弃后调用 `release`；`release` 合法重复/消费后返回 DONE，跨会话拒绝，提交中/UNKNOWN 返回 `RESOURCE_BUSY` 时不强行释放。无准备正式保存必须核对同一草稿 `DraftMark` 当前次序及资源保护。图片读取通过 `acquire` 获得单次 `ImageHandle`，后台完成解码/缩放后立即关闭流和句柄（完成/异常/取消/迟到均关闭），关闭时幂等交还 Core 共享 `DecodeBudget` 额度；不保留流给其他线程或跨请求、不在 FX 解码；预览失败/异常调 `inspect` 报告资源号，`RESOURCE_UNREADABLE` 显示占位重试，`INVALID_ARGUMENT`/`RESOURCE_BUSY`（预算超限/并发不足）按临时失败可重试且不当作损坏/不登记问题；不把缓存当作原件可用。`PreviewLoader.close()` 关闭所有活动句柄并取消加载，延迟响应核对 session/generation 后丢弃。

### 4.3 线程、异步回调与过期响应

```mermaid
flowchart LR
    FX["JavaFX Application Thread<br/>输入/状态机 UI/节点更新"] -->|"调用返回 CompletionStage"| SVC["Core / TaskManager 异步执行"]
    SVC -->|"回调任意线程"| UI["UiScheduler.run（Platform.runLater）"]
    UI -->|"核对 session/request/generation/标签存活"| FX
    FX -->|"submit 长任务"| TM["TaskManager（I/O/准备/读取/筛选读取）"]
    TM -->|"JobView 进度与 Job.completion 结果"| UI
    FX -->|"TaskManager.cancel(session, job)"| TM
    TM -->|"后台作业"| WORK["JobControl.report 与 cancellationRequested"]
```

- 所有 JavaFX 节点构造、属性读写、`ListView/TableView` 更新、`TextArea` 读写、`DialogPane` 显示只在 JavaFX Application Thread；禁止在 FX 同步等待或在 FX 构造会触发解码的图片。后台文件/图片解码交公共 I/O 与计算池，图片句柄与流在后台解码结束后立即关闭（异常/取消/迟到同样关闭）；控制器业务规则/纯算法（`ChapterSplitPlanner`、`ShotOrderPlanner`、`Utf8TxtReader` 解码核心）可在测试线程/后台执行，结果不可变后再回 FX。
- 所有 `CompletionStage` 回调、`Job.completion`、`EventBus` 回调先进入 `UiScheduler.run`（生产 `Platform.runLater`，测试可手动队列/同步），再复核 `标签未关闭 && location.session() == currentSession && request/generation 未变`；不满足则直接丢弃（不弹错、不改当前视图），必要时关闭已取得句柄/释放准备。
- 不阻塞 FX 线程等待 `get()/join()`；不自行创建线程池。长耗时操作（TXT 读取、串行批量 prepare/import、筛选全量详情读取、图片字节读取、保存异步）通过 `TaskManager.submit` 或 Core 返回的 `CompletionStage` 执行；`JobControl.report` 的 `Progress.stage` 只描述当前阶段，总量不明 `total=null`，不虚报百分比；`cancellationRequested` 在工作循环/文件间/等待段间检查；关键写先完成或交给 Core 决定，不能强杀。
- 每个视图/查询持有 `RequestToken`/generation：条件变化、刷新、选择变更、项目切换、标签关闭都递增；回调只对最新 token 生效；`Query.request` 每次新查询生成 UUID，翻页沿用；事件刷新不覆盖有脏编辑的输入，只标记“外部有更新”/提供查看。
- 关闭/取消：`WorkspaceTab.close()` 幂等，顺序：置 disposed→取消本地可取消作业/定时器→关闭 EventBus 订阅→释放预览句柄/缓存→清空 UI 控制器引用；不调用 `save`/`discard`/`publish`；迟到的 Core 结果因 disposed/session 不符被丢弃（正式结果仍可由 `pending/receipt` 在重开找到）。
- 切换项目：工作台先暂停原会话普通接单并收集所有标签离开选择；A 标签 `requestLeave` 处理草稿/批量/预览并停稳本地作业，成功交接后旧标签/订阅关闭；旧会话事件/回调不得应用到新项目（即使切回同一项目，新 `SessionId` 仍区分）。 B 的外发结果未知由 app 与 B 单独处理。原证据持久化、本地停稳且用户知情确认后可交接，无须远端能查询。A 不以此放行自己的未决业务写入，不代调 `quiesce/resume`。

### 4.4 会话切换、离开保护、事件与重开

**离开保护流程（`WorkspaceTab.requestLeave` / `discardConfirmed`）**

1. 标签若有关键未决（`SaveCoordinator.pendingUnknown`/保存 `SUBMITTING`/`AWAITING_VERIFY`、计划反馈在途、恢复中或 UNKNOWN、导入项 UNKNOWN、手修 UNKNOWN、草稿丢弃/读取未完成）：
   - 不得以旧答复关闭；显示待核对原因与 `[核对]`；`requestLeave` 返回 `Result<Leave>`（OK，值为 `Leave.CANCEL`）（或保留页）；用户核对至终态/确定失败后才进入普通离开；
   - 可取消 TXT 读取与预览。导入只停止未开始项，已启动项正常收尾，已完成项不撤销。已提交未决项按原 OpKey 核对，异常重开由 Core pending 找回，停止等待不能解除准备保护。
2. 无脏编辑、无可取消未完成项：`requestLeave` 返回 `OK Leave.CLEAN`。
3. 有脏编辑：在标签内容区展示三选一保存/放弃/取消：
   - 取消：返回 `OK Leave.CANCEL`，内容不变；
   - 保存：返回 `OK Leave.SAVE`（由工作台/调用方执行 `TabAction.SAVE`）；保存成功后再查 `dirty()`，若保存期间有新输入（dirty 仍 true）再次询问；保存失败/CHECK/UNKNOWN 留在当前编辑，不关闭；
   - 放弃：二次确认（`Workbench.confirm` 或等效内嵌确认）；确认时记录 `LeaveConsent(draftId, currentSequence, DISCARD)` 并返回 `OK Leave.DISCARD`；工作台随后调用 `discardConfirmed()`：若当前 `sequence != consent.sequence` 或状态已变化，拒绝（`FAILED/STATE_CONFLICT`）并保留新内容/新草稿，不关闭；若一致，调用 `DraftService.discard(session, DraftMark(draftId, consentSequence))`；仅 `OK` 后清空本地编辑状态并释放未消费准备，失败/UNKNOWN 保留输入与草稿，不关闭。
4. 无脏编辑但项目页有创建/打开 `UNKNOWN`：`ProjectsTab.requestLeave` 返回 `CANCEL` 并显示核对入口；不把未核对初始化当已完成切换。
5. 关闭单页由工作台调用 `requestLeave` 收集选择，不通过 `close()` 触发保存；项目切换由 app 的 `ProjectHandover` 通过 `ProjectService.open` 内部回调 `Workbench.prepareLeave` 收集所有标签选择并控制交接时序；A 的控制器不递归调用 `ProjectService.open`、不重复 `Workbench.open` 导航；创建后自动打开使用实际活动 `previous Session`（仅无活动项目为空），失败/取消保留旧工作区。

**事件订阅与注销**

- `EditorEventRouter.bind(session, handler)` 只订阅当前会话的相关主题；事件回调核对 `event.session().equals(session)` 与标签存活，按 `event.id()` 去重（保留短时有界 ID 集）；收到后调用相应查询（`summary/detail/order/versions`）重读，不使用事件载荷里的正文/图片；`PROJECT_OPENED/CLOSED` 由工作台处理，A 不订阅全局生命周期。
- 刷新策略：当前标签 `deactivate()` 可暂停自动刷新（记录“有外部变更”标记），激活时重读；有脏编辑/正在保存时只更新“外部版本/顺序/引用已变化”提示/差异入口，不覆盖本地输入；`ASSET_STATE_CHANGED` 刷新选择器可选性与列表状态；`ORDER_CHANGED` 作废 `ShotFilterMatch` 并重读顺序；`VERSION_CREATED/CURRENT_CHANGED/LINKS_CHANGED/ISSUES_CHANGED` 刷新详情/引用/问题显示；自身操作的事件不触发第二次写命令；`Subscription.close()` 幂等；订阅失败不阻塞打开/不自动重试写。

**重开与未决核对**

```mermaid
sequenceDiagram
    participant W as Workbench/app
    participant P as ProjectService
    participant A as A 标签/控制器
    participant C as AssetCommandService
    W->>P: 重开项目成功后发布新 Session
    W->>A: 创建/激活标签（按 Location 或项目库）
    A->>P: pending(Optional.of(session))
    P-->>A: List<PendingOperation>（不另存恢复清单）
    loop 每项相关未交付操作
        A->>C: receipt(Query(session,new UUID), original OpKey)
        C-->>A: Result<Lookup>
        alt 外层 OK 且内层 OK/CHECK/FAILED 终态
            A->>A: 应用到对应导入项/编辑草稿/计划/页面提示（一次；内层 CHECK 恢复冲突界面）
            A->>P: acknowledge(Optional.of(session), key, innerStatus)
        else 外层失败/内层 UNKNOWN
            A->>A: 保留待核对；不重提新号；不释放占用
        end
    end
```

- `PendingOperation` 无内存标签时：`IMPORT_IMAGE` 按原操作键、批号、资源定位，在 `ProjectsTab/LibraryTab` 待核对面板列批号/资源，核对成功后刷新搜索/显示资产（不依赖 `submitted.draft`）；`SAVE_*` 有未保存新稿按 `Location(EDIT, session, asset=op.asset, draft=op.submitted.draft)` 打开恢复/核对；已有资产按 `asset` 定位；`CREATE_PROJECT` 由 `ProjectsTab` 用 `creation(OpKey)` 和 `pending(Optional.empty())` 在无会话时核对，内层 OK 经 `recent/open` 找真实 ProjectInfo，再在 `Optional.empty()` 作用域 `acknowledge`。
- 正常直接返回与恢复查回的持久化 OK/CHECK/FAILED 都在真实落实后按原状态 `acknowledge(scope,key,status)`；`acknowledge` 失败不改变原回执/不触发重写，下次重开仍可查；查失败或 `UNKNOWN` 不清稿、不确认、不换号，证据不足绝不 `acknowledge`。

### 4.5 UI 生命周期、标签与工作台贡献

- 联合装配保留导航 `asset-editor.library` 和标签 `LIBRARY`、`EDIT`。旧包可保留 `asset-editor.projects` 参数，装配层忽略该导航并过滤 A 的 `PROJECTS`。旧项目工具不在概览中挂载。导航及工具键共用唯一命名空间，完整装配每个窗口注册一次。
- 点击“资产库”仅切换公共资产树 `app.resources`。单击资产只更新树选择，双击或 Enter 优先按资产编号打开实时编辑器，查看画格或回退到只读历史时携带精确版本。A 提供 `LIBRARY` 后，面板内显式打开资产管理，再由 A 提供新建与导入。A 的编辑位置通过 `WorkspaceTab.location()` 交给宿主。工具面板和其他标签的选择不能替换编辑基准或未提交输入。
- `LibraryTab` 和 `EditTab` 实现 `WorkspaceTab`。`content()` 返回根节点（仅 FX 线程构造）；`activate(Location)` 校验定位（若目标与当前标签不一致按工具面板/选择更新，不重置未保存内容；历史版定位按只读显示）；`deactivate()` 暂停刷新/关闭临时面板但保留编辑内容与自动暂存责任；`dirty()`/`enabled()` 实时从模型读取；`execute(SAVE/UNDO/REDO)` 先复核 enabled 再执行，重复点击复用进行中 future，结果回到 FX 线程更新；`requestLeave`/`discardConfirmed` 按 §4.4；`close()` 幂等释放订阅、活动预览句柄、定时器、本地作业等待与控制器引用，不触发保存。
- `asset-editor.library-tools` 可继续使用 `ToolPaneProvider`。支持导航目标 `LIBRARY` 的工具与公共树一起缓存，收起时保留，项目关闭时释放。需要随编辑页变化的大纲可以独立提供只支持 `EDIT` 的工具，由属性区按活动页装卸。相同活动只允许一个 `SidePanelProvider`，A 无需重复注册公共树。
- 可理解性：状态栏/列表/详情用文字显示“未保存/草稿已暂存 seq/保存中/冲突/失败/待核对/已保存/只读/停用/失效/无匹配/加载失败”；颜色仅辅助；错误消息含可读原因/可重试入口（不暴露内部堆栈）；不使用模态阻塞 FX 线程等待，所有确认回调在 FX 线程继续。

### 4.6 跨模块调用边界与计划步骤交接

- A→Core：所有正式查询/写通过 `core-api` 接口与 DTO；A 不读/写 Core 表或项目资源文件；不构造 `CoreParticipant`；不调用 B/GenerationPort；不通过工作台服务表查找服务，全部构造器注入。
- A→工作台：只实现 `NavigationContribution`/`ToolPaneProvider`/`TabProvider`/`WorkspaceTab` 并提供 `Location`；项目/设置等由组长外壳管理；导出/生成/核心版本视图入口不属 A；从 Core 复核视图定位到 A 编辑页时，A 按 `Location(EDIT, session, asset/exact, linkPosition?)` 定位到对应字段/引用区域（如 `linkPosition` 非空则高亮对应引用槽位；不存在的 `linkPosition` 显示原因不自动换版），不清空当前标签未保存内容。
- 计划步骤（A-D02、A-R01、A-R02）遵循 §3.2.8.2 类 7 的唯一决策表与 §3.2.6 F05-A5 的 `submitChecked`。无计划或显式 EXITED 可独立保存，有效 ACTIVE 必须带步骤 UUID，其余阻断。打开只定位，用户确认开始才反馈 STARTED。任一反馈或保存未知只查各自原键。仅保存失败且原稿有效时，经 READY_TO_ACCEPT 成功并复查 AWAITING_ACCEPTANCE 回到受限 ACTIVE。Core 在正式保存事务内推进 DONE，SAVED 只核对原成功键。A 不创建或修改计划结构，不推进其他步骤，不自动推理。计划视图由组长负责。
- 跨模块数据归属：A 只把正式结果交 Core 保存；B 读取 A 保存的原文/设定/脚本/分镜版本由 Core 查询，A 不直接调用 B；A 不设计页面/导出/候选。A 的成功事件由 Core 在事务提交后发布；A 不自行 `publish` 正式写入事件；事件订阅失败不撤销提交。

### 4.7 错误处理与日志脱敏

- 统一错误处理：`Problem.code -> 文案/定位/允许动作` 映射（见 §4.1 表）；`Problem.diagnostic` 以文字显示给维护者，可复制/记录；`matches/differences/cycle/waiting/evidence` 原样展示但不改写 DTO；不把异常 `toString/stackTrace` 直接展示；日志只记录模块、操作类型、脱敏诊断号、对象 ID/版本号、阶段、结果归类；不记录完整正文、原图/图像字节、路径敏感段、凭据（A 不接触凭据）、原始服务报文或未脱敏堆栈。
- 本地校验与 Core 权威校验：名称去首尾空白非空、章节标题非空、脚本至少一项内容、来源章节存在性、选择引用可用性等本地尽早提示；最终重名、引用归属/自环/环、版本/结构冲突、资源可读性仍以 Core 返回为准，A 不把本地判断当永久结论或绕过 Core。
- 可重试性：`Result` 未带统一 retryable 字段；A 按 §4.1 映射：明确 `FAILED` 且问题可修正才允许用户点击重试（新号除非原操作原样核对）；`CHECK` 需用户选择；`UNKNOWN` 只能核对不能重提；取消/重复操作按输入上下文禁用按钮。没有静默自动重试写命令。
- 资源预算/限额：`DecodeBudget` 属 Core/app 共享机制，A 通过 `ResourceService` 返回的 `INVALID_ARGUMENT`（单图硬超限、尺寸非法）与 `RESOURCE_BUSY`（并发预算不足/占用）区分临时不可用与原件损坏；失败保留已成功项/输入，不改 `Access`、不登记 `BROKEN`、不把限额失败计入正式回执；原文读取限额由 A 显式校验，超限明确失败且不截断。

---

## 5. 已确定语义落实、实测参数与设计变更记录

### 5.1 已确定的公共语义与落实位置（不再作为待确认接口/范围问题）

本轮按冻结契约、组长详细设计 v1.1 与 PR #10 结论，把以下语义固化在本模块设计中；不再保留相互排斥的实现或改公共签名的备选：

| 编号 | 已确定规则 | 本文落实位置 | 测试计划对应 |
| --- | --- | --- | --- |
| C-A01 | `DraftService.list(window, null)` 包含未建稿 | §2.2、§4.2、§3.2.6 恢复 | A-DD-T33、T39 |
| C-A02 | 编排草稿用 `ShotOrder`（结构依据在 `ShotOrder` 内），按结构依据与 `Binding.local` 改绑成员；区分已有分镜正文的单独 `AssetEdit` 草稿；批量导入无需编辑草稿 `DraftMark` | §3.2.3、§3.2.4、§3.2.6 F05-A4/A5、§3.1.8 类 8/11/12 | A-DD-T27～T34、T37、T39 |
| C-A03 | 原文去 BOM 后为空（`isBlank`）拒绝；其余 NUL/控制字符按纯文本展示不执行；超配置硬限额明确失败不截断 | §3.2.4、§3.2.6 F05-A1、§3.1.9 | A-DD-T18、T23 |
| C-A04 | 首导 `source` 保持完整，`Span` 连续覆盖全文；标题可与展示正文分离，序言与未归属文字须保留；Core 无须重跑自动分章 | §3.2.4、§3.2.6 F05-A2/A5、§3.2.9 | A-DD-T19～T24 |
| C-A05 | 实际落实结果的调用方按原状态确认已持久化的 OK、CHECK、FAILED（`Optional.of(session)`，创建用 `Optional.empty()`）；UNKNOWN 不确认、不清稿、不换号 | §3.1.8 类 12/13、§3.2.6 F05-A5、§4.1、§4.4 | A-DD-T02、T11、T16、T36、T39 |
| C-A06 | 暂存不消费有效准备；暂存成功后可显式释放；无准备正式保存须核对同稿 `DraftMark` 当前次序及资源保护；手修由 A 在保存前展示格式差异 | §3.1.4、§3.1.6 F04-A5、§3.1.8 类 9、§4.2 | A-DD-T13～T16、T33 |
| C-A07 | 批量导入扩展名差异经用户确认后传 `formatSeen=true`；无差异可传 `false` | §3.1.4、§3.1.6 F04-A4、§3.1.8 类 8 | A-DD-T09、T10 |
| C-A08 | 计划内手工步骤按 A-D02 落实（打开只定位、确认后 STARTED、失效阻断正式保存、显式退出才能普通保存、保存带 `Write.step`、失败有效手稿 `READY_TO_ACCEPT`、未知只核对、`SAVED` 只核实不推进） | §3.2.6 F05-A5、§3.2.8 类 7、§4.6、§3.2.10 F05-UI2 | A-DD-T42、T43、T35、T36 |
| C-A09 | 保存后可保留本会话撤销栈，撤销只产生新次序草稿；关闭或换对象不沿用 | §3.1.8 类 16、§3.2.6 F05-A6、§3.2.8 类 6 | A-DD-T32 |
| C-A10 | 项目交接由 app 统一协调；A 不重复导航、不递归打开、不预清旧页、不自行建会话 | §3.1.6 F04-A1、§3.1.8 类 4、§4.4、§4.5 | A-DD-T01～T03、T38、T40 |
| A-D02、A-R01 计划保存 | 无计划或明确退出时独立保存，有效 ACTIVE 带步骤，其余情况阻断。原稿重存须复查待采用 | §3.2.8 类 7、§4.6、F05-UI2、F05-P6 | A-DD-T42、T43 |
| A-D03、A-R03 章版基准 | 同时保留 N（整书基准）、M（组合锁定章版）、B（章编辑基准）、C（章当前版）；修改章内容且 B≠C 显式 CHECK `Change(B,C)`；纯调序只增书版，移除不动章资产/指针 | §3.2.3、§3.2.4、§3.2.6 `saveNovelDecision`、§3.2.8 类 3、F05-UI2 | A-DD-T25、T44、T45 |
| A-D04、A-R02 保存状态机 | 所有入口经过 `submitChecked`，检查未决 `SaveAttempt`，已消费或失效的确认不得再提交；外层 OK 才读内层并处理 CHECK；保存成功先改绑主稿/嵌套成员/版本身份/结构依据再冻结暂存新输入；同序异内容不覆盖；在途新分镜禁移除，章节移除转正式待确认；P1 撤销栈按正式身份改绑 | §3.1.8 类 11/12/16、§3.2.6 F05-A5/A6、§4.2 | A-DD-T33～T39、T42、T43 |
| A-D06 引用与版本 | 图片按所选 `Ref` 调用 `detail`，`VersionInfo.content()` 是 `Access` 不能强转；从 `Detail.content()` 的 `ImageContent.resource()` 取资源号；明确 `SOURCE→NOVEL/CHAPTER`、`SCRIPT→SCRIPT`、`CHARACTER/SCENE/PROP`、`REFERENCE_IMAGE→IMAGE`、`MATERIAL→IMAGE/FRAME` 的适用条件；批量导入无 DraftMark、恢复按操作键/批次/资源 | §3.1.6 F04-A3/A4、§3.2.4 表 F05-2、§3.1.8 类 8、§3.2.8 类 4/5 | A-DD-T07、T08、T09～T11、T26、T27 |
| A-D07 夹具与环境 | 按夹具真实能力分层，不能以 Fake 较窄范围限制正式业务；DecodeBudget/J23/J24 对齐；原文受控读取/内存实测/超限失败不截断 | `verification-and-plan.md` §1.2/§1.3/§2/§3；本文 §3.2.6 F05-A1、§3.1.8 类 10、§3.1.9 | A-DD-T06、T13～T16、T26、T33～T39、T42～T45；V01/V04/V06 |
| A-D08 工时/排期 | 拆分 P0/P1/测试/联调并重算 111h；测试自 D1 穿插、联调自 D3 分批接入、D10～D11 回归交付 | `verification-and-plan.md` §4 | 任务表全部行 |
| A-D09 清单收敛 | 已确定规则移出待确认；只保留实测参数与验证项 | 本节 §5.1/§5.2 | 全文 |

### 5.2 仍需实测的技术参数与验证项（属于实测参数，不是公共接口待决）

| 编号 | 参数/事项 | 当前建议初值/处理 | 验证方法/失败处置 |
| --- | --- | --- | --- |
| V-A01 | 原文受控读取上限 `maxSourceBytes`/`maxSourceChars` 与内存 | 配置注入，初值由原型/组长预算确定；显式计数，超限 `FAILED/INVALID_ARGUMENT`，不截断 | 大/超长/非法/取消/编码样本实测内存与耗时（V01）；超限保留上次状态并提示，调整 buffer/上限需实测记录 |
| V-A02 | 自动暂存防抖/最大间隔 | 800 ms / 5 s（配置注入，待实测） | 连续输入/停顿/慢写/中断/保存交错（T17/T33/T34/T37）；过频增大/合并，过慢缩短；失败保留内存与上次稿 |
| V-A03 | 列表分页/缩略图/缓存上限 | 列表 `limit=50`；缩略图 160×120；LRU 64 MiB（按解码后字节，与 DecodeBudget 分开计量） | 大项目翻页/内存/缺图不被缓存遮蔽；超限淘汰/释放；失败占位重试 |
| V-A04 | 图片解码预算与并发 | 共享 Core `DecodeBudget`（全组单边 16 384 像素、总像素 3 200 万、并发额度取 256 MiB 与最大堆 1/4 较小值，均为起测配置）；A 串行导入/准备、预览并发≤2 | 对齐 J23/J24：单图超限/尺寸非法 `INVALID_ARGUMENT`、并发不足 `RESOURCE_BUSY`、取消/异常/迟到释放句柄与额度、FX 心跳/切页/取消可达；失败不登记 `BROKEN`、不改 Access，保留成功项/可重试 |
| V-A05 | 真实 Core/夹具联调 | 按契约 §11.1 已有夹具范围（文本 save/importImage/draft/resources/events）后用真实 Core 替换 | 跑 J19/J20（N/M/B/C）、J21/J22、J23/J24、T01/T02/T06/T12/T15/T17/T18；真实进程恢复/事务/验环/影响传播不得由模拟 reopen/自建替身证明；修复缺陷并记录证据 |
| V-A06 | JavaFX 可测试性与 UI 响应 | 控制器测试用假 `UiScheduler`，UI 测试用真实 JavaFX；CI 无头条件待确认 | 本地显示/无头环境验证注册、路由、快捷键、离开保护、FX 心跳与迟到丢弃；UI 无法执行如实标注，不虚报 |
| V-A07 | 双平台中文/空格路径、TextArea 长文 | 路径仅作 `Path` 传 Core/读取；长文分块读取 | 两平台样例、长文输入/取消/进度实测；失败原因记录并反馈组长/平台；不作静默降级 |
| V-A08 | 分镜双类草稿与整书草稿改绑 | `ShotOrder`/`AssetEdit` 分开暂存与合并，N/M/B/C | 真实 Core 验证 A-DD-T27～T37、T44/T45/J19～J22；与实现不一致按组长设计修订内部实现，不改公共签名 |
| V-A09 | 计划步骤时序（A-D02） | STARTED/READY_TO_ACCEPT/Write.step/SAVED 语义 | 用真实 UpdatePlanService 或可控计划替身验证 T42/T43：失效普通保存调用 0、STARTED/保存/反馈未知仅查原键、保存失败有效手稿恢复待采用、正常保存同事务 DONE；失败/未知不得重发或伪报 |

### 5.3 设计变更记录

| 版本 | 日期 | 修订位置 | 内容/原因 | 是否涉及公共契约 |
| --- | --- | --- | --- | --- |
| 分册 v1.0 | 2026-12-24 | 全文初稿 | 按 SRS v1.1、概要设计 v1.0、公共接口契约 v1.0、任务书编写 A 份详细设计；覆盖 F04/F05 全部 A 需求；记录待确认 C-A01～C-A10。 | 否（仅使用冻结契约；后续变更需组长评审） |
| 分册 v1.1 | 2026-12-24 | A-D01；全文 | 按 PR #8 评审 A-D01～A-D09 修订：正式 SRS/README 恢复；A-D02 计划失效阻断（§3.2.6 F05-A5、§3.2.8 类 7、§4.6、F05-P6/UI2）；A-D03 N/M/B/C 章版基准（§3.2.3/3.2.4/3.2.6/3.2.8/UI2）；A-D04 保存未决拦截/回执内层 CHECK/确认/改绑次序/新成员移除/撤销改绑（§3.1.8 类 11/12/16、F05-A5/A6、§4.2）；A-D05 初始化与项目交接（F04-A1、类 4、§4.4）；A-D06 精确版本取图/引用用途/批量无草稿（F04-A3/A4/F05-2）；A-D07 夹具分层/环境/DecodeBudget/读取限额；A-D08 工时重排；A-D09 确定语义移出待确认（§5.1/5.2）。 | 否（未修改冻结公共接口与需求规格；仅使用已确定语义） |
| 正式 v1.0 | 2026-12-24 | F05-A5、F05-P6、§3.1.8 类 12、§3.2.8 类 7、§4.6 | 组长统一处理 A-R01～A-R03。退出计划后的普通保存与原稿重存不再受失效状态误阻，所有重确认经过同一检查。按 J19、J20 区分章指针和组合。 | 否 |
| 正式 v1.1 | 2026-12-25 | F04-A4/P3、F05-A3～A5/P4、§4 | A09 多选串行、四类汇总与在途保护。A07 筛选只读，T28 在全序移动，T34 保护首存与迟到输入。复用公共保存、选版和单项预览。 | 否（沿用已有调用） |

> 后续编码中发现内部实现调整，更新本文件相应小节和 `verification-and-plan.md`；涉及需求、跨模块接口、数据所有权或事务语义的调整先交组长评审，不自行修改冻结契约或 SRS。
