# PanelWeft 模块 A 详细设计说明书

**模块**：Maven `asset-editor`（`org.panelweft.editor`）　**负责人**：模块 A 负责人（杨允喆）

**版本**：v1.0（详细设计初稿）　**日期**：2026-12-24

**设计基线**：SRS v1.1；概要设计 v1.0；公共接口契约 v1.0（已冻结）；《PanelWeft 详细设计阶段任务书》v1.0。

**版本历史**

| 日期 | 版本 | 说明 | 作者 |
| --- | --- | --- | --- |
| 2026-12-24 | v1.0 | 第一版详细设计，覆盖 F04、F05 全部 A 主责需求及公共契约调用、内部类、数据、算法、界面、线程和异常设计。未宣称实现或测试已通过。 | 模块 A 负责人 |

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
- 尚未确定、需技术实测或请组长确认的事项。

预期读者为组长、模块 A 实现者与测试者，以及联调时的模块 B 负责人。

### 1.2 背景及负责人

PanelWeft 是本地单用户 JavaFX 桌面应用，一个实例同时只打开一个项目，除外部 AI 调用外均可离线完成。组长负责 `core-api`、`core`、`persistence`、`ui-common`、`app`、公共 `test-support` 及 F01～F03；模块 A 负责人负责 `asset-editor`（`org.panelweft.editor`）的 F04 创作资产管理和 F05 小说改编编辑器；模块 B 负责人负责 `generation` 的 F06、F07。

A 提供工作台的“项目、资料库、编辑器”标签页、导航入口和工具面板贡献，所有标签页由组长的工作台统一装配。A 通过构造器注入公共接口，按需调用 `ProjectService`、`AssetQueryService`、`AssetCommandService`、`StructureService`、`DraftService`、`ResourceService`、`DependencyService`、`UpdatePlanService`、`TaskManager`、`EventBus` 和 `Workbench`，不依赖 `generation`、`core` 实现、`persistence` 或模块 B 的任何类。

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
| 过滤命中/槽位置换 | 按指定脚本确切版本筛出关联该脚本的当前分镜后，只在原命中位置之间重排这组分镜，未命中位置逐项不动 |
| `P0`/`P1`/`P2` | SRS 交付优先级；A 主责中 A13、A14 及 A02 的离线自动分章为 P1；P2 不提前实现 |

### 1.4 参考资料

| 资料 | 路径 | 用途 |
| --- | --- | --- |
| SRS v1.1 | `02-小组文档资料/01 需求/PanelWeft_软件需求规格说明书.docx` | 功能、质量要求、数据项、优先级、T 场景 |
| 概要设计 v1.0 | `docs/software-architecture-design-v1.0.md` | 模块边界、技术栈、数据所有权、事务、UI、运行机制 |
| 公共接口契约 v1.0 | `docs/design/public-interface-contract-v1.0.md` | 确切 Java 签名、结果语义、时序、§11.1 测试替身、§11.3 分章六例 |
| 公共接口需求清单 | `docs/design-preparation/public-interface-requirements.md` | PI-01～PI-35、R1～R9 与勘误追踪 |
| 模块 A 设计准备报告 | `docs/design-preparation/module-a/module-preparation.md`、`interface-requirements.md`、`technical-research.md` | 交互准备、候选技术方案和小探针结论（仅作参考，冲突时以正式基线为准） |
| 课程详细设计模板 | `docs/提交包模板.rar` 内 `ETC_01_详细设计说明书.doc`、`项目评审基本要求.docx` | 十项栏目和图表/算法/类/界面要求 |
| 详细设计阶段任务书 | `D:\Desktop\各版本资料\PanelWeft 详细设计阶段任务书.md` | 分工边界、交付文件、验收标准 |

---

## 2. 程序系统结构

### 2.1 模块边界及内部包结构

`asset-editor` 的编译依赖为 `core-api`、`ui-common`（主代码）；`test-support`（仅 test）。按概要设计 §3.1，A **没有专属持久化表**，因此不依赖 `persistence`；若后续确需少量界面偏好，也只能保存非业务、非项目内容，并需组长批准后再决定是否引入 `persistence` 或 Java Preferences。首版不落盘任何 A 专属业务数据。

模块边界如下：

| 范围 | A 负责 | A 不负责 |
| --- | --- | --- |
| 项目入口 | 项目列表/新建/打开/切换交互，调用 `ProjectService`，显示切换失败并保留原工作区 | 项目持久化、目录初始化、独占锁、会话交接、跨重启恢复协调器（app/Core） |
| 创作资产 | 设定字段、参考图选版与预览、图片批量导入、外部手修稿追加、项目资产浏览检索 | 分配资产/版本/资源 ID、写入资源文件、保存引用/问题/历史（Core） |
| 小说改编 | 原文 TXT 严格读取、单章 P0 与离线分章 P1 预览、章节增删改序、脚本/分镜编辑、具体版引用、分镜筛选调序、草稿/保存/撤销/复制/移除 | 正式版本和章节组合的存储、引用校验/环路检测/影响分析/问题复核（Core）、页面与导出（B） |
| 工作台 | 提供 `PROJECTS`、`LIBRARY`、`EDIT` 三个 `View` 的 `TabProvider`、导航与工具面板贡献 | 主窗口、全局菜单栏、全局服务定位器、标签路由外壳（app/`ui-common`） |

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

**装配入口与贡献**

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

`app` 顺序：构造公共服务（Core 实现由组长注入）→ 构造 `AssetEditorModule` → `Workbench.register(module.contributions()...)`（与 B、核心视图一起一次性注册，重复 key 由工作台拒绝）→ 主窗口创建。`EditorServices` 仅是用构造参数打包的服务引用，不是服务定位器；各控制器构造函数仍显式列出自己实际使用的接口。A 不接收 `GenerationPort`、`CandidateService`、`CredentialStore`、`PlatformService`、`ProjectStorage`、`ProjectTransactions`、`CoreParticipant` 或任何 Core/B 内部仓储。

**主要控制器与公共服务对应表**

| 控制器/组件 | 构造注入的公共服务 | 额外依赖 | 主要职责 |
| --- | --- | --- | --- |
| `ProjectEntryController` | `ProjectService` | `UiScheduler`、`Workbench` | 项目列表、新建、打开/切换、创建未知核对、提交前校验 |
| `AssetBrowserController` / `AssetSearchModel` | `AssetQueryService` | `UiScheduler`、`Workbench` | 分类/名称检索、分页、摘要/详情/版本、迟到丢弃 |
| `ReferencePickerController` | `AssetQueryService`、`StructureService`、`ResourceService` | `UiScheduler`、`PreviewLoader` | 选取设定引用、图片参考图、脚本原文/章节、具体版本 |
| `SettingsEditorController` | `AssetCommandService`、`AssetQueryService` | `DraftCoordinator` | 角色/场景/道具设定、参考图关联、重名确认、保存 |
| `ImageImportController` | `ResourceService`、`AssetCommandService`、`ProjectService` | `TaskManager`、`EventBus`、`UiScheduler` | 批量图片导入、逐项准备/提交/结果/取消/未决核对 |
| `HandEditController` | `ResourceService`、`AssetCommandService`、`AssetQueryService`、`DraftService` | `SaveCoordinator`、`PreviewLoader` | 外部手修稿准备、基准选择、冲突、回执核对、准备释放 |
| `TxtImportController` / `Utf8TxtReader` / `ChapterSplitPlanner` | `StructureService`、`ProjectService` | `TaskManager`、`UiScheduler` | 严格 UTF-8 读取、单章 P0、离线分章 P1 预览与调整、导入提交 |
| `NovelEditorController` | `StructureService`、`AssetQueryService` | `SaveCoordinator`、`EditUndoController` | 章节增删改序、正文校对、NovelEdit 提交、绑定改绑 |
| `ScriptEditorController` | `AssetQueryService`、`AssetCommandService` | `ReferencePickerController`、`SaveCoordinator` | 剧情/动作/对白、原文出处、引用、保存 |
| `ShotEditorController` / `ShotFilterMatcher` / `ShotOrderPlanner` | `StructureService`、`AssetQueryService`、`AssetCommandService`、`DependencyService` | `TaskManager`、`SaveCoordinator`、`EditUndoController` | 分镜正文/引用、全序读取、筛选置换、复制/移除、保存 |
| `DraftCoordinator` | `DraftService` | `UiScheduler` | `DraftId`/次序/自动暂存/恢复/清理/迟到回执 |
| `SaveCoordinator` | `AssetCommandService`（或由具体控制器传入动作执行器）、`ProjectService` | `UiScheduler` | 正式保存快照、CHECK/FAILED/UNKNOWN/回执、绑定改绑、未知核对 |
| `EditorEventRouter` | `EventBus` | `UiScheduler` | 订阅/去重/按需重读/注销；不发布业务事实 |
| `PreviewLoader` | `ResourceService` | `TaskManager`、`UiScheduler` | 缩略图/大图按需读取、句柄关闭、失败上报、缓存上限 |
| `PendingRecoveryCoordinator` | `ProjectService`、`AssetCommandService` | 具体动作定位回调、`UiScheduler` | 重开/激活时用 `pending` 发现未交付项、查询原结果、交付后 `acknowledge` |
| `PlanStepHandoff` | `UpdatePlanService` | `UiScheduler` | 计划步骤进入手工编辑时读取计划/步骤、传 `Write.step`，不实现计划视图 |

**A 使用的公共 API（按契约精确签名）**

- 项目：`ProjectService.recent()`、`create(CreateProject)`、`open(Session previous, ProjectId target, Path directory)`、`current()`、`pending(Optional<Session>)`、`creation(OpKey)`、`acknowledge(Optional<Session>, OpKey, Status)`、`close(Session)`（`close` 由 app 协调，A 不主动调用；A 只在 `ProjectService.open` 失败时保持原上下文）。
- 查询：`AssetQueryService.search(Window, Filter)`、`summary(Query, AssetId)`、`detail(Query, Ref)`、`versions(Window, AssetId, Purpose)`；`StructureService.chapters(Query, Ref novel)`、`order(Query, OrderKind)`。
- 编辑提交：`AssetCommandService.save(Write, AssetEdit)`、`importImage(Write, ImportImage)`、`receipt(Query, OpKey)`；`StructureService.saveNovel(Write, NovelEdit)`、`saveShots(Write, ShotOrder)`。
- 草稿：`DraftService.list(Window, AssetId)`（`asset` 传 `null` 表示含未建稿，见 §5 待确认 C-A01）、`read(Query, DraftId)`、`put(Session, DraftMark, Edit)`、`discard(Session, DraftMark through)`。
- 资源：`ResourceService.prepare(Session, Path)`、`inspect(Query, ResourceId)`、`acquire(Query, ReadImage)`、`release(Session, PreparationId)`、`ImageHandle.info()/stream()/close()`；A 不使用 `releaseExport/freezeExport`（属 B 导出）。
- 依赖：`DependencyService.usage(Query, AssetId)`（P1 移除分镜前查询引用方）；A 不调用 `correct/review/recheck`（Core 视图负责）。
- 计划（可选交接）：`UpdatePlanService.get(Query, UUID plan)`、`feedback(Write, Feedback)`；A 只支持从 `Location.plan/step` 进入的手工步骤上下文，不创建/管理计划。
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
| SRS-A09 导入图片与外部手修稿 | P0 | F04 | §3.1.6、§3.1.7、§3.1.8；`ImageImportController`、`HandEditController` | PI-05、07、08、09、12、13、33 | A-DD-T09～T16、T36、T39 |
| SRS-A10 浏览与查找项目资产 | P0 | F04 | §3.1.4～3.1.10；`AssetBrowserController`、`AssetSearchModel` | PI-03、04、05、32、34 | A-DD-T04、T05、T17、T40 |
| SRS-A02 导入小说原文 | P0（分章 P1） | F05 | §3.2.6～3.2.10；`TxtImportController`、`Utf8TxtReader`、`ChapterSplitPlanner`、`NovelImportPane` | PI-05、06、07、10、33 | A-DD-T18～T24 |
| SRS-A03 编辑原文与组织章节 | P0 | F05 | §3.2.6～3.2.10；`NovelEditorController`、`NovelEditState`、`ChapterDraft` | PI-08、10、13、14、32 | A-DD-T25、T33～T35、T37、T38 |
| SRS-A06 编写脚本并标明出处 | P0 | F05 | §3.2.4～3.2.10；`ScriptEditorController`、`ScriptEditState` | PI-04、06、08、13、14、17 | A-DD-T26、T33～T35 |
| SRS-A07 编辑分镜与调整顺序 | P0 | F05 | §3.2.6～3.2.10；`ShotEditorController`、`ShotOrderPlanner`、`ShotFilterMatcher` | PI-04、08、11、13、14、34 | A-DD-T27～T29、T33～T35 |
| SRS-A08 选取具体版本作为引用 | P0 | F05 | §3.2.4、§3.2.6、§3.2.8；`ReferencePickerController`、`LinkMapper` | PI-04、08、17（Core 校验） | A-DD-T26、T27、T35 |
| SRS-A11 暂存草稿与离开保护 | P0 | F05 | §3.2.6、§3.2.8、§4.2、§4.4；`DraftCoordinator`、`SaveCoordinator`、`LeaveCoordinator` | PI-08、09、13、14、32 | A-DD-T33、T34、T37、T38、T39 |
| SRS-A12 校验并提交正式保存 | P0 | F05 | §3.2.6、§3.2.7、§3.2.8；`SaveCoordinator`、`SaveAttempt`、`PendingCheck` | PI-06、08、09、13、14、32 | A-DD-T33～T36、T38、T39 |
| SRS-A13 撤销与重做编辑操作 | P1 | F05 | §3.2.6、§3.2.8；`EditUndoController`、`UndoStack`、`UndoCommand` | 内部实现；正式保存仍走 PI-08、13 | A-DD-T32 |
| SRS-A14 分镜复制与安全移除 | P1 | F05 | §3.2.6、§3.2.8；`ShotCopyRemoveController`、`ShotOrderPlanner` | PI-11、18、08、09 | A-DD-T30、T31、T32 |

> P0/P1 边界：A02 的“整篇单章导入”与 A03 章节编辑为 P0；A02 条内的“离线自动分章”为 P1；A13、A14 为 P1。本设计不把 P1 列成 P0，也不引入 P2（自动章节拆并/智能分章、标签/通用替换、模型辅助等）。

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
| N09 容量边界 | 列表分页、缩略图按需、预览单活、批量逐项提交、逐项错误隔离、资源不足保留成功项 | A-DD-T04、T09～T11、T17 |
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

---

## 3. 功能模块设计说明

### 3.1 F04 创作资产管理

#### 3.1.1 模块编号

`asset-editor · F04 创作资产管理`，主责需求 A01、A04、A05、A09、A10；Maven 模块 `asset-editor`（`org.panelweft.editor`）。

#### 3.1.2 功能描述（范围与优先级）

F04 让创作者建立并切换相互隔离的项目，集中管理角色/场景/道具设定与参考图、批量导入图片素材/新画格、追加外部手修稿，并在当前项目内按类型和名称片段浏览、查找、预览资产。全部为 P0。

| 子功能 | 范围 | 不在本模块 |
| --- | --- | --- |
| 项目入口与资产浏览 | 项目列表/新建/打开/切换交互；分类、名称片段检索、分页、加载/空/失败/迟到状态；当前版、版本总数、停用/失效/问题状态显示；同名项按 `AssetId` 区分 | 项目目录初始化/锁/迁移/会话交接（`ProjectService`/app）；Core 通用版本历史/对照视图（组长） |
| 设定档案及参考图 | 角色/场景/道具新建与修订；名称非空、同类重名 CHECK 确认；描述字段；从项目图片资产中选具体版本作参考图、等比例预览、改选、解除（先可取消）；保存后仅影响本设定 | 资源文件复制/登记/版本号分配（Core）；停用资产界面（Core 视图） |
| 批量图片导入 | 选择多个本地 PNG/JPEG；固定一批一种新建类型（`IMAGE` 或 `FRAME`）；逐文件异步 `prepare`；真实格式与扩展名不符提示确认；逐文件名称/备注；每项独立 `OperationId`/回执；重名 CHECK 按项确认；四类结果（已完成/失败/未知/未开始）；部分失败保留成功项；取消剩余；准备释放 | 外部手修稿追加（单列）；候选图登记/清理（B） |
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
| `ImportBatchState` | `UUID batchId`；`Kind kind`（仅 IMAGE/FRAME）；`List<ImportItemState> items`；`boolean cancelRequested`；`Job<?> job`；`Session session` | 一批固定一种类型；一个 batch 一个 `UUID`；每项独立 `DraftId`/序号/操作号/准备/结果 |
| `ImportItemState` | `Path sourceFile`；`DraftId itemDraftId`；`long itemSequence`；`String name/sourceNote/changeNote`；`ItemPhase`（WAITING/PREPARING/READY/WAITING_FORMAT/SUBMITTING/SUCCESS/FAILED/UNKNOWN/NEEDS_CONFIRM/CANCELLED）；`PreparedImage prepared`；`boolean formatConfirmed`；`OperationId currentOp`；`OpKey currentKey`；`Receipt receipt`；`Problem problem`；`Ref savedRef` | `currentOp/currentKey` 在 UNKNOWN 时保留；禁止换新号重提；成功/失败/未知/未开始四类可见 |
| `HandEditState` | `DraftId draftId`；`long sequence`；`Ref targetFrame`；`Ref base`；`long baseLinkRevision`；`String name`；`String sourceNote/changeNote`；`List<Link> inputs`；`PreparedImage prepared`（或恢复后为 null）；`String sourceDisplay`；`SaveStatus`；`PendingCheck pendingCheck` | `prepared` 非空时持有 `PreparationId`；保存成功/放弃时释放；恢复草稿后可能为空但由同一 `DraftId` 草稿保护资源 |

#### 3.1.4 输入信息

**项目入口与浏览**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 | 频度/介质 |
| --- | --- | --- | --- | --- |
| 新建项目名称 | `String` | 用户输入 | `strip()` 后非空；保留原大小写；允许同名项目；空白定位名称栏 | 按次，键盘 |
| 项目简介 | `String` | 用户输入 | 可空 | 按次 |
| 项目目录 | `Path` | 用户通过目录选择器授权 | 非空、可读/可写由 `ProjectService.create` 校验；A 不拼接内部目录；中文/空格路径原样传递 | 按次 |
| 打开目标 | `ProjectId`/`Path` | 最近列表或目录选择 | 最近项目带 `ProjectId`；首次发现可 `target=null` 仅给目录；同一实例已有打开请求时拒绝并发切换 | 按次 |
| 检索条件 | `Kind` 可空、`String fragment`、`Purpose`、`boolean includeDisabled` | 用户输入 | `fragment` 为纯文本，空/纯空白当取消名称过滤；不把输入当正则；`MANAGE` 默认 `includeDisabled=false`；分页 `limit` 用验证后的配置（默认 50，待测） | 每次条件变更/翻页 |
| 翻页游标 | `Window(query, offset, limit, revision)` | 本地状态 | 首批 `offset=0, revision=null`；后页沿用查询条件、同一 `Query.request` 和返回 `revision`，`offset=nextOffset`；末页 `nextOffset=null` | 按需 |
| 选中的资产/版本 | `AssetId`、`Ref` | 列表/历史引用/计划定位 | 必须属于当前 `Session.project()`；不跨项目；名称不用于定位 | 按次 |

**设定档案与参考图**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 设定类型 `kind` | `Character/Scene/Prop` 对应 `Kind.CHARACTER/SCENE/PROP` | 用户选择 | 新建固定，已有不可改；改类型须新建档案 |
| 名称 `name` | `String` | 用户输入 | `strip()` 后非空；保留原大小写；同项目同类完整同名由 Core 返回 `CHECK/DUPLICATE_NAME`，展示 matches 后可确认继续；名称空在本地阻止提交 |
| 描述 `description` | `String` | 用户输入 | 任意纯文本可空；以 `TextContent(description, "", "")` 提交，不执行其中的标记/脚本 |
| 参考图选择 | `List<ReferenceSlot>`，每项 `Ref`（`Kind.IMAGE` 的具体版本）+ 稳定 `position` | 参考图选择器 | 只选当前项目可用图片版本：`VersionInfo.ability.selectable()==true`、`content()==AVAILABLE`（无效/坏图禁止新增）；可改选/解除；解除先可取消；保存时提交完整集合，`Use.REFERENCE_IMAGE` |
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
| 逐项操作身份 | `DraftId itemDraftId`、`long itemSequence`、`OperationId` | 本地生成 | 每个文件独立 `DraftMark(itemDraftId, itemSequence)`（首次冻结可为 1）与独立 `OperationId`；同次确认重复点击复用原号；失败后重新确认用新号；未知保留原号查回执 |

**外部手修稿登记**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 目标画格 | `AssetId`（`Kind.FRAME`） | 画格/资产选择器 | 当前项目内；历史版本可显示但若基准不是有效原稿由 Core 校验；目标从 `AssetQueryService.detail` 读取 |
| 原稿基准 | `Ref base`、`long baseLinkRevision` | `detail(base)` | `base` 必须是 FRAME 的具体版；`baseLinkRevision=detail.linkRevision`；编辑中引用更正后旧值会得到 `CHECK` |
| 手修文件 | `Path` | 文件选择器（单个） | 一张 PNG/JPEG；真实格式由 `ResourceService.prepare` 检验；扩展名差异提示后由用户确认 |
| 名称 | `String` | 默认原画格名，可改 | `strip()` 非空；保留大小写；同名由 Core 返回 CHECK |
| 备注 | `String sourceNote/changeNote` | 用户输入 | 各可选；空白转 `null`；不强制 |
| 实际引用集合 | `List<Link> inputs` | 用户主动选择（默认可为空） | 完整目标集合；**不自动继承原版引用**；外部稿没有已知依据可空列表，也可主动登记实际使用的具体版（如设定 V2）；每项 `Ref` 须当前项目存在且可作对应用途，由 Core 校验归属/自引/环路；位置稳定 |
| 从草稿恢复时 | `PreparationId` 为空（草稿已保护资源） | `DraftService.read` | 正式保存前必须确保同一 `DraftId` 当前次序的 `put` 已成功（以获得草稿资源保护），不得凭空构造准备号 |

#### 3.1.5 输出信息

| 输出 | 类型/展示 | 产生时机 | 说明 |
| --- | --- | --- | --- |
| 项目列表/当前项目 | 列表项含名称、`ProjectId` 文本、简介、目录、可读写观察值；当前项目栏显示名称与 ID | `recent/current/open` 成功 | 同名项目按 `ProjectId` 区分；创建成功但未打开时不伪造会话；切换失败时保留原工作区 |
| 资产摘要列表 | 行：名称、`AssetId` 文本、`Kind`、当前版号/版本总数、启停、内容 `Access`、`Ability` 可用性、`problems` 文字标签 | 搜索/翻页成功 | 空页显示“无匹配结果”，失败显示原因+重试，均不当作“项目为空”；同名分行 |
| 资产详情/预览 | 类型化内容文本/图片占位或等比例预览；版本信息、引用、来源/变更备注、问题；停用/失效/只读以文字说明 | 选中/定位/保存后重读 | 当前版和历史版按 `Ref` 独立显示；图片不可读只影响该预览区，显示原因+重试 |
| 设定保存结果 | `SaveStatus`：已保存/未保存/暂存中/草稿已暂存/保存中/需要核对/冲突/失败/待核对；成功显示新版本号、当前版号与总数 | 保存/暂存/Core 结果 | 成功后只清已覆盖内容；保存期间新输入仍标未保存 |
| 批量导入结果 | 逐项状态：未开始/准备中/待格式确认/提交中/已完成（资产 ID、版本号、名称、缩略图）/失败（安全原因）/未知（待核对）；批次汇总成功/失败/未开始数 | 逐项结果返回 | 成功项可立即浏览/预览/编辑；取消仅停止未提交项，不撤销成功项；部分完成不报整批成功 |
| 手修稿结果 | 新版本号或“与原稿一致，未新增版本”；旧版/旧引用不变；冲突差异（`Problem.differences`）与当前稿入口 | `save` 结果 | 成功/无变化才释放准备；CHECK/确定失败保留可用准备与输入；UNKNOWN 保留原操作号与准备 |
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
      refreshRecent(); markDeliveredIfPending(OpKey(project, CREATE_PROJECT, op))
      if form.autoOpen: openProject(projectId, directory, previous=null)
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
        else: inner = r.value.outcome
          if inner.status == OK: apply ProjectInfo; deliver; then toggle ack
          if inner.status == FAILED: apply definite failure; deliver; allow new confirmation with new op
          else: keep pending
      # 无会话时 pending(Optional.empty()) 返回目录/键，重新定位同一项目目录
```

```text
openProject(targetId?, directory?, previousSession?):
  if handoffInFlight: show "正在切换，请稍候"; return
  handoffInFlight = true
  # 不预先清空旧工作区；旧页的离开由 ProjectService.open 内部回调 Workbench.prepareLeave 收集
  result = await projects.open(previousSession, targetId, directory)
  handoffInFlight = false
  case result:
    OK context: # 工作台已发布新会话；A 不把旧标签数据带入新会话
      clear old query tokens/previews (旧标签由工作台关闭)
      # 进入目标项目资料库：由工作台 open，失败只提示不重建会话
      workbench.open(Location(View.LIBRARY, context.session(), ...null))
    FAILED/CHECK: # 目标预检/载入失败，app 已恢复原上下文
      keep old tab state, selection, dirty edits; show "目标项目加载失败：原因 [重试]"
    UNKNOWN:
      show pending; query projects.pending(Optional.of(previousSession)) / creation if applicable
      never mutate old session or create new session locally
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
addReference(kindMustBeImage, ref):
  # ref 来自 versions(..., Purpose.SELECT) 或所选版本；不可用历史版/新版本用当前版代替
  info = versions/detail 已验证的 VersionInfo? 调用方持有 versionInfo
  if versionInfo.ability.selectable == false or versionInfo.content != AVAILABLE:
      show reason (ASSET/VERSION/RESOURCE ...); reject
  if acquire preview 首次解码失败:
      resourceId = ((ImageContent) versionInfo.content()).resource()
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

**算法 F04-A4　批量图片导入逐项流水线**

```text
startBatch(modeKind, files, names, notes, batchId = new UUID):
  if modeKind not in {IMAGE, FRAME}: reject
  job = tasks.submit(session, "导入图片（N 项）", cancellable=true, work = control -> {
    for (i, file) in files:
      if control.cancellationRequested(): markRemainingNotStarted(CANCELLED); break
      item = items[i]; if item.cancelled or item.success: continue
      item.phase = PREPARING
      prepResult = await resources.prepare(session, file)
      if control.cancellationRequested() and prepResult.status == OK:
          release(prepResult.preparation); mark remaining; break
      switch prepResult.status:
        FAILED:
          item.phase = FAILED; item.problem = safeProblem; continue   # 其他项继续
        UNKNOWN: item.phase = UNKNOWN; item.problem = PENDING; continue (按残留/待核对处理，不提交，不释放)
        OK prepared:
          item.prepared = prepared; item.name default if blank -> fileName without extension
          if name blank: item.phase = FAILED(local INVALID_ARGUMENT); release(prep); continue
          if prepared.extensionMismatch and not item.formatConfirmed:
             item.phase = WAITING_FORMAT; continue  # 等待用户确认，本作业暂时挂起该项？
          # 用户确认后 submitItem(item) 继续
    ...
  })
```

为支持用户逐项确认格式差异且不阻塞其余项，批量作业拆成两阶段：`ImageImportController` 为每个文件独立提交一个 `TaskManager` 作业/或一个批次作业按顺序处理“不需确认项”，遇到 `extensionMismatch` 时把该项置 `WAITING_FORMAT` 并继续下一项；用户确认后在该项上启动一个 `importOne` 小作业（或通过同一串行调度器排队）提交。并发策略默认串行（同时最多 1 个准备/提交），可由配置上限但不得超过公共限制；每项独立提交以让出写队列。

```text
submitItem(item, batch, confirmedEvidence=null):
  if item.currentOp != null and item.phase in {SUBMITTING, UNKNOWN}: return  # 禁止新号绕过
  name = item.name.strip(); if name empty: fail local; return
  if item.prepared == null: return
  if item.prepared.extensionMismatch and not item.formatConfirmed: show format confirm; return
  if confirmedEvidence == null:
    item.currentOp = new OperationId(UUID)
  else:
    item.currentOp = new OperationId(UUID); item.pendingConfirm = confirmedEvidence
  item.currentKey = OpKey(project, IMPORT_IMAGE, item.currentOp)
  item.phase = SUBMITTING
  write = Write(session, item.currentOp, item.pendingConfirm, DraftMark(item.itemDraftId, item.itemSequence), null)
  img = ImportImage(batch.batchId, batch.kind, item.prepared.image.id(),
                    item.prepared.preparation, name,
                    blankToNull(item.sourceNote), blankToNull(item.changeNote),
                    item.prepared.extensionMismatch && item.formatConfirmed)
  result = await commands.importImage(write, img)
  switch result.status:
    OK:
      item.phase=SUCCESS; item.receipt=result.value; item.savedRef=firstBinding.saved
      item.pendingConfirm=null; item.currentOp=null? # 保留 key 供审计显示；不再待核对
      refresh library/search (事件驱动，不自动重复写)
      acknowledge_if_pending(item.currentKey, Status.OK)
    CHECK: # 仅 DUPLICATE_NAME
      item.phase=NEEDS_CONFIRM; item.problem=result.problem
      # 保留 prepared、输入、currentOp；用户看到 matches 后：
      #   cancel -> release(prepared) only if user abandons item; mark CANCELLED
      #   confirm unchanged -> new OperationId + Evidence(result.problem.evidence)
      #   change name/notes -> itemSequence++, clear confirm, new op later without old evidence
    FAILED:
      item.phase=FAILED; item.problem=result.problem; keep prepared if code not resource invalid (供编辑/重试/取消)
      if code == SESSION_INVALID: stop batch; 旧会话结果丢弃
      # 确定失败后重试新 OperationId；取消释放准备
    UNKNOWN:
      item.phase=UNKNOWN # 保留 currentOp/currentKey/prepared；可核对
      recordPendingEntry(item)
      # 不自动重试，不释放准备，不换号

cancelRemaining():
  batch.cancelRequested=true; job.cancel(batch.job.id) if cancellable
  for item not yet submitted:
     mark CANCELLED/未开始; release prepared if any (release 返回 DONE 重复安全)
  # 已在 SUBMITTING/UNKNOWN 的项保留原号与结果，等其终结/核对；不触碰 SUCCESS/FAILED 已提交项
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

保存快照：`AssetEdit(Kind.FRAME, base, baseLinkRevision, name.strip(), ImageContent(resourceId), inputs, preparationIfLive, notes)` + `Write(session, opId, evidence, DraftMark(draftId, seqFrozen), step)`。若 `preparationIfLive == null`（重启恢复草稿后），提交前先 `DraftService.put` 同一 `DraftMark(draftId, currentSeq)` 与去掉 `preparation` 的 `AssetEdit`，等待返回 OK（该 `put` 验证同草稿已有保护并保住资源），再用同一 `DraftMark` 提交；若 `put` 失败/未知则不得提交正式保存，保留输入与核对。若 `preparation` 在内存中仍有效，可直接保存（无需先暂存），同时可自动暂存用于崩溃保护；自动暂存会把草稿中的 `preparation` 清空但保持资源保护。

保存结果：

- `OK`：若 `receipt.changed()==false` 或无有效变化，显示“与原稿一致，未新增版本”，不增版；按回执 `versions` 的 `Binding(local=draftId,saved,versionNumber)` 更新基准（无变化时仍为原版）并保留旧版/旧引用；`preparation` 视为已消费/结清；清理本地状态并释放准备（调用 `release` 返回 DONE 幂等，可忽略结果）。
- `OK` 且 `changed()==true`：新版本为 `binding.saved`，旧版仍可查，其他页面/引用不变；重新 `queries.summary/detail(binding.saved)` 读取新 `linkRevision` 和当前版号/总数；若保存期间有新输入（`sequence > seqFrozen`），只把已提交绑定应用到新基准，保留新输入标未保存并按改绑流程安排暂存。
- `CHECK/DUPLICATE_NAME`：展示 `matches`（同名当前版）；用户可取消（保留本地文件/prep/输入）或确认（新 `OperationId`+`Evidence`；若名称/字段已改，不使用旧 token，重新从新快照校验）。目标未执行。
- `CHECK/VERSION_CONFLICT`：`Problem.differences` 给出 `seen`（本地 base）和 `current`（现行版）；保留手修文件、准备、名称/备注/引用；提供“查看当前稿”（只读 `detail(current)`，可并排展示）、“重定基准后继续”（用户确认后新 `OperationId`，`base=current`、`baseLinkRevision=currentDetail.linkRevision`，保留本地 image/inputs，重新提交；旧版本历史不变）、“取消保存”；不自动合并，不把当前版图片当手修文件。
- `CHECK/STRUCTURE_CONFLICT`（若引用修订冲突）：按差异展示，重定 `baseLinkRevision` 需用户确认；同样保留本地。
- `FAILED`：保留输入、准备、草稿；显示安全原因；问题消除后用户重试使用新 `OperationId`；若 `SESSION_INVALID` 丢弃旧会话结果并由工作台关闭。
- `UNKNOWN/PENDING`：进入 `SaveStatus.AWAITING_VERIFY`，保存 `OpKey(project, SAVE_ASSET, opId)`，不释放 `preparation`，不提交新号；用户点“核对”或重开经 `pending` 定位，调用 `AssetCommandService.receipt(Query(session,new UUID), key)`；外层 `OK` 且内层 `OK` 应用上述成功一次并 `acknowledge`；内层 `FAILED` 应用失败并 `acknowledge(Status.FAILED)`；外层失败或内层 `UNKNOWN/PENDING` 继续保持待核对。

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
        PT->>PS: open(previous, target, directory)
        PS->>WB: prepareLeave(旧会话)（app 内部协调）
        alt 可交接且目标载入成功
            PS-->>PT: OK Context(新 Session)
            PT->>WB: open(Location(LIBRARY, 新会话))
            WB->>LT: create/activate
            LT->>Q: search(first Window, Filter)
            Q-->>LT: OK Batch 或 FAILED/空
        else 取消/目标失败
            PS-->>PT: FAILED/取消；保留旧上下文
            PT-->>U: 原因 + 重试；旧内容与未保存修改仍在
        end
    else UNKNOWN
        PT->>PS: creation(OpKey) / pending(empty)
        PS-->>PT: Lookup / PendingOperation
        PT-->>U: 待核对；不重复创建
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
    DC->>C: save 时冻结完整编辑快照
    SC->>C: save(Write(opId, mark, step), AssetEdit)
    alt OK
        C-->>SC: Receipt(Binding, affected)
        SC->>ST: 更新 base/版本/状态；保留保存后新输入
    else CHECK 重名/版本冲突
        C-->>SC: CHECK Problem(matches/differences/evidence)
        SC-->>U: 展示差异/同名项；确认重名或重定基准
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
    S["选择模式 IMAGE/FRAME 与多文件"] --> B["生成 batch UUID；逐项建 DraftId/序号/名称/备注"]
    B --> J["TaskManager.submit 可取消作业"]
    J --> P["逐项 ResourceService.prepare(session,path)"]
    P -->|"OK PreparedImage"| M{"extensionMismatch?"}
    P -->|"FAILED/UNKNOWN"| F["该项失败/待核对；其他项继续"]
    M -->|"是"| W["等待用户格式确认；未确认不提交；可取消释放准备"]
    M -->|"否"| I["AssetCommandService.importImage(独立 OperationId+回执)"]
    W -->|"确认"| I
    I --> R{"结果四态"}
    R -->|"OK"| OK["该项完成：资产/版本/绑定；保留成功项"]
    R -->|"CHECK 重名"| C["展示 matches；取消释放准备 或 新号+Evidence 再提交"]
    R -->|"FAILED"| F
    R -->|"UNKNOWN"| U["待核对：保留原 OpKey 与准备；不改号重提"]
    F --> N["触发取消剩余：未开始项标未开始/取消，释放未提交准备"]
    U --> Q["pending/receipt 反查；交付后 acknowledge"]
    OK --> N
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
| 确定失败 FAILED | 显示安全原因；定位字段/资源 | 保留输入；手修/导入准备可用则保留供重试或取消释放 | 问题消除后新 `OperationId` 重试 |
| 未知 UNKNOWN/PENDING | 记录 `OpKey`；禁新号重提；`pending`/`receipt` 核对 | 保留输入、准备、占用保护 | 有终态证据才交付并 `acknowledge` |
| 批量部分失败/中断 | 逐项结果独立；成功项保留；取消仅停止剩余 | 成功项不回滚；未提交准备释放；UNKNOWN 保留 | 失败项重选/重试；重开用 `pending` 找回 |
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
| 主要字段 | `Session current`（可为空）；`List<ProjectInfo> recent`；`CreateProjectDraft form`；`ProjectId pendingProjectId`、`OperationId pendingCreationOp`；`boolean openInFlight`；单实例生命周期 |
| 关键方法 | `CompletionStage<Result<List<ProjectInfo>>> refreshRecent()`；`CompletionStage<Result<ProjectInfo>> create(CreateProject form)`（空白本地失败；固定 id/op；UNKNOWN 保持）；`CompletionStage<Result<Context>> open(ProjectId target, Path dir)`（不预清旧上下文）；`CompletionStage<Result<Lookup>> verifyCreation(OpKey key)`；`void resetForSession(Context context)`（仅刷新显示） |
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
| 职责 | 统一资产/版本选择：参考图（`Kind.IMAGE` + `Purpose.SELECT`）、设定/脚本/分镜引用（按允许 `Kind` 集合 + `Purpose.SELECT`）、脚本原文来源（`Kind.NOVEL` + 版本 + `chapters`） |
| 主要字段 | `Session session`；`Set<Kind> allowedKinds`；`AssetSearchModel search`；`AssetId selectedAsset`；`List<VersionInfo> versions`；`Integer versionsNextOffset`；`Ref selectedRef`；`List<ChapterEntry> chapters`；`ChapterEntry selectedChapter`；`Ref sourceNovelRef` |
| 关键方法 | `start(Set<Kind> allowed)`；`search(fragment)`；`loadVersions(assetId)`（`versions(Window(query,0,limit,null), assetId, Purpose.SELECT)`，后页沿用 revision）；`loadChapters(Ref novelRef)`（`StructureService.chapters(query, novel)`）；`boolean selectable(VersionInfo)`（`ability.selectable() && content()==AVAILABLE`，仅图片/参考图新增要求；具体用途由控制器再校验）；`Ref confirm()` 返回确切 `Ref`，绝不返回“最新”；`void cancel()` |
| 异常 | `ASSET_MISSING`/`VERSION_MISSING` 标出重选；`RESOURCE_UNREADABLE` 显示原因并禁用该版本确认（不阻止其他版本）；`SESSION_INVALID` 关闭选择器；`STALE_QUERY` 重读首批 |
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
| 职责 | 批量图片导入的批次模型、逐项后台准备/提交、格式确认、取消、四态展示、未知核对、准备释放 |
| 主要字段 | `Session session`；`ImportBatchState batch`；`AssetCommandService commands`；`ResourceService resources`；`TaskManager tasks`；`ProjectService projects`；`UiScheduler ui`；`Job<?> batchJob`；`int generation` |
| 关键方法 | `void startBatch(Kind kind, List<ImportItemInput> inputs)`（kind 仅 IMAGE/FRAME；生成 batch UUID；每项 DraftId、seq=1）；`void confirmFormat(ImportItemState item)`（确认差异后设 formatSeen 条件）；`void submitOne(item)`（构造 `Write`/`ImportImage` 并调用 `importImage`）；`CompletionStage<Result<Receipt>> confirmDuplicate(item)`（新 OperationId+Evidence）；`void cancelRemaining()`；`CompletionStage<Result<Lookup>> verifyItem(item)`（`receipt`；OK→应用并 ack；UNKNOWN→保留；FAILED→应用）；`void close()`（取消作业、释放未消费准备、移除订阅；不撤销成功项） |
| 约束 | 一个 `batchId` 一个 kind；每项独立 `OperationId`/`DraftMark`/回执；失败项不阻断其他项；同图不同准备不共享 `PreparationId`；UNKNOWN 不换号、不释放保护；`formatSeen` 仅差异确认后 true |
| 依赖 | `ResourceService`、`AssetCommandService`、`ProjectService`、`TaskManager`、`EventBus`、`UiScheduler` |

**9. `HandEditController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 外部手修稿目标/基准选择、准备文件、格式提示、可选引用、草稿、保存与冲突/未知 |
| 主要字段 | `HandEditState state`；`ResourceService resources`；`AssetCommandService commands`；`AssetQueryService queries`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`UiScheduler ui`；`boolean baseLoaded` |
| 关键方法 | `CompletionStage<Result<Detail>> selectTarget(AssetId frameId, Ref baseRef)`（读 linkRevision）；`CompletionStage<Result<PreparedImage>> chooseFile(Path file)`（`prepare`；失败不留状态；UNKNOWN/残留提示）；`Result<AssetEdit> buildEdit(boolean includePreparation)`；`CompletionStage<Result<Receipt>> save()`（必要时先 put 草稿保护，再 save）；`CompletionStage<Result<Lookup>> verifyUnknown()`；`void rebase(Ref current)`（用户确认后更新 base/linkRevision，保留本地内容/准备，新 op）；`void cancelAndRelease()`（未提交时 release 准备；保存消费后释放为幂等）；`void close()` |
| 异常 | 基线加载失败不能提交；`extensionMismatch` 未确认不能提交；`VERSION_CONFLICT` 保留本地/准备，显示差异；`RESOURCE_BUSY` 不强行释放；`SESSION_INVALID` 丢弃 |
| 依赖 | `ResourceService`、`AssetCommandService`、`AssetQueryService`、`DraftCoordinator`、`SaveCoordinator` |

**10. `PreviewLoader` / `org.panelweft.editor.runtime`**

| 项 | 内容 |
| --- | --- |
| 职责 | 通过 `ResourceService.acquire` 读取受限流并转为 JavaFX 图像；管理单次句柄、按需加载、取消/丢弃、失败上报、容量有界缓存 |
| 主要字段 | `Session session`；`AssetQueryService? / ResourceService resources`；`TaskManager tasks`；`UiScheduler ui`；`Map<CacheKey, Image> lruCache`（上限配置，默认待测）；`Map<RequestId, ActiveLoad>`；`int generation`；`int maxConcurrent`（默认 2，待测） |
| 关键方法 | `void requestThumbnail(ResourceId id, int w, int h, Consumer<PreviewState> onState)`；`void requestPreview(ResourceId id, Consumer<PreviewState> onState)`；`void cancel(RequestId)`；`void close()`（关闭所有活动请求、取消作业、清空缓存、释放所有未关闭句柄） |
| 实现要点 | 后台工作通过 `TaskManager.submit(session,"读取图片",true, ...)`（或注入的短时执行环境，若组长提供）执行：`acquire(Query(session,new UUID), ReadImage(id, THUMBNAIL, w, h, null))` → `try (handle; stream)` 读字节 → `close()`；解码用 JavaFX `Image(InputStream, w, h, preserveRatio, smooth, backgroundLoading=true)` 或后台解码；回调只在 `session`、`generation`、request 都有效时应用到目标单元格/详情；流中途异常或解码错误调用 `resources.inspect(Query(session,new UUID), id)` 报告，UI 显示占位/原因/重试；关闭/切换选择/关闭标签时取消旧请求并关闭句柄。缓存仅作可重建显示缓存，不能证明原件可用，失败不命中缓存。 |
| 依赖 | `ResourceService`、`TaskManager`、`UiScheduler` |

**11. `DraftCoordinator` / `org.panelweft.editor.service`** 与 **`DraftState` / `SaveAttempt` / `PendingCheck` / `org.panelweft.editor.model`**

- `DraftState` 字段：`DraftId id`；`long nextSequence`（下一个编辑号或当前号，初始 0；首次编辑后为 1）；`long lastAckedSequence`；`DraftHead lastHead`；`long lastAckedAtMillis`；`PutInFlight inFlight`（`DraftMark mark`、`Edit snapshot`、`PutPurpose`）；`boolean dirty`；`SaveStatus saveStatus`；`Problem lastProblem`；`PendingCheck check`；`boolean disposed`。
- `PutInFlight`：`DraftMark mark`、`Edit snapshot`、`CompletionStage<Result<DraftHead>> pending`；同一时刻至多一个 `put` 在途，之后的新编辑排队（`queuedLatest=true`），保存期间暂停新 `put` 启动（除已发起的）。
- `PendingCheck`：`Problem problem`（含 `matches/differences/evidence`）、`long snapshotSeq`、`OperationId priorOp`、`UUID token`、`Edit snapshot`；用户确认时若 `snapshotSeq == currentSeq` 且内容未变才用 `Evidence(priorOp, token)` 新 `OperationId` 提交；否则丢弃旧确认重新校验。
- `SaveAttempt`：`OperationId opId`；`Action action`；`DraftMark submitted`；`Write write`；`Edit snapshot`；`long snapshotSeq`；`SavePhase`（SUBMITTING/OK/CHECK/FAILED/UNKNOWN）；`Receipt receipt`；`Problem problem`；`CompletionStage<Result<Receipt>> future`（同一确认重复点击复用）。
- `DraftCoordinator` 关键方法：
  - `DraftMark markNewEdit()`：递增 `nextSequence`，标记 dirty，调度暂存；返回新 `DraftMark`。
  - `void onEdit(Edit latestSnapshot)`：保存当前快照引用，调度防抖/最大周期暂存（§3.2.6 算法），保存期间只标记 `queued`，不启动新 `put`。
  - `CompletionStage<Result<DraftHead>> putNow(DraftMark mark, Edit snapshot)`：DraftService.put；回调处理按 §3.2.6 规则。
  - `CompletionStage<Result<Optional<Draft>>> read(DraftId id)`、`list(AssetId assetOrNull)`、`discard(DraftMark through)`。
  - `void onSaveStarted(SaveAttempt attempt)` / `void onSaveTerminal(SaveAttempt attempt, Result<Receipt> result)` / `void onSaveUnknown(SaveAttempt attempt)`：联动改绑（同 DraftId 新基准）、清除覆盖稿、排队暂存新输入；`onSaveTerminal` 只对 `receivedSeq` 生效，丢弃旧标签/旧会话回调。
  - `void close()`：`disposed=true`，停止定时器；不发任何写命令。
- `DraftCoordinator` 不解释业务内容，只保存/恢复 `Edit` 快照；由具体控制器通过 `EditCodec` 编解码当前 `EditState`。
- 依赖：`DraftService`、`UiScheduler`、当前会话/标签存活探测回调。

**12. `SaveCoordinator` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 统一正式保存：冻结快照、生成/复用操作号、调用具体提交动作、处理四态、CHECK 确认/差异、UNKNOWN 核对、绑定改绑、pending 交付后确认 |
| 主要字段 | `Session session`；`AssetCommandService commands`；`DraftCoordinator drafts`；`PendingRecoveryCoordinator pending`；`UiScheduler ui`；`SaveAttempt inFlight`；`boolean disposed` |
| 关键方法 | `CompletionStage<Result<Receipt>> save(SaveRequest request)`：若 `inFlight != null` 且未终结，返回同一 `future`（同次确认重复点击复用）；否则调用 `request.submit(write)`（`save`/`saveNovel`/`saveShots` 之一）；`void onResult(Result<Receipt>)`；`CompletionStage<Result<Receipt>> confirmCheck(PendingCheck, Write)`；`CompletionStage<Result<Lookup>> verifyUnknown()`；`void afterApplied(OpKey, Status)`（尝试 `acknowledge` 交付，失败不改变回执）；`void close()`（不调用保存） |
| 四态规则 | 见 §3.2.6 与 §4.1；`CHECK` 永不自动当失败；`UNKNOWN` 永不自动重提新号；`OK` 后才更新正式版本状态；`FAILED` 只在有确定结论时显示 |
| 依赖 | `AssetCommandService`、`ProjectService`、`DraftCoordinator`、`UiScheduler` |

**13. `PendingRecoveryCoordinator` / `org.panelweft.editor.runtime`**

| 项 | 内容 |
| --- | --- |
| 职责 | 标签页激活/重开时经 `ProjectService.pending(Optional.of(session))` 获取本项目未交付项；按动作和定位字段路由到 `ImportItemState`/手修/编辑草稿/批次显示；调用 `receipt(Query,key)` 核对原结果；终态展示并落实到对象后才 `acknowledge(scope,key,status)`；不存恢复清单、不重做写 |
| 关键方法 | `CompletionStage<Result<List<PendingOperation>>> scan()`；`CompletionStage<Result<Lookup>> verify(PendingOperation p)`；`CompletionStage<Result<Unit>> acknowledge(OpKey key, Status seen)`；`boolean matches(String action, PendingOperation p, ...)` |
| 路由 | `IMPORT_IMAGE`：按 `batch`/`submitted.draft`/`resource` 匹配导入项；已无内存批次时显示“历史导入未决项”；`SAVE_ASSET`/`SAVE_NOVEL`/`SAVE_SHOTS`：按 `submitted.draft` 或 `asset` 定位编辑标签（`Location.draft`），无打开标签时项目/资料库显示待核对条目并可打开定位；`CREATE_PROJECT` 只由项目入口用 `creation` 核对（无会话 scope 用 `Optional.empty`） |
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

| 类 | 职责 | 关键行为/字段 |
| --- | --- | --- |
| `ProjectNavigation` | `NavigationContribution` | `key="asset-editor.projects"`, `label="项目"`, `visible(session)=true`, `destination(session)=Location(PROJECTS, null, ...)`；不新建窗口 |
| `LibraryNavigation` | `NavigationContribution` | `key="asset-editor.library"`, `label="资料库"`, `visible(session)=session.isPresent()`, `destination=Location(LIBRARY, session.orElse(null), ...)` |
| `ProjectToolPaneProvider` | `ToolPaneProvider` | `key="asset-editor.project-tools"`, `supports(target)=target.view()==PROJECTS`；面板：最近项目、新建项目、待核对项入口（不复制恢复清单） |
| `LibraryToolPaneProvider` | `ToolPaneProvider` | `key="asset-editor.library-tools"`, `supports(target)= (view==LIBRARY 或 view==EDIT)`；面板：类型切换、检索框、新建设定/脚本/分镜/原文、导入图片、待核对/草稿提示、编辑器章节/分镜大纲（按当前标签内容提供） |
| `ProjectsTab` implements `WorkspaceTab` | 项目选择/新建/切换 | 持有 `ProjectEntryController`；`content()` 为 `ProjectListPane`+`CreateProjectPane`+`PendingRecoveryPane`（新建/待核对内嵌）；`dirty()` 仅在新建表单有未提交输入时提示；按契约离开项目时不当作正式草稿，可 `CLEAN` 但放弃输入需提示。本设计：项目页新建表单不是项目正式修改，可在填写时提示放弃；`requestLeave` 对本页返回 `CLEAN` 不阻止切换，仅若创建/打开操作在途/UNKNOWN 时 `CANCEL` 并要求核对；`execute` 返回 `STATE_CONFLICT`（无保存/撤销） |
| `LibraryTab` implements `WorkspaceTab` | 项目资料库、详情/预览、批量导入/手修子页 | 持有 `AssetBrowserController`、`ImageImportController`、`HandEditController`、`PreviewLoader`、`EditorEventRouter`；主布局左侧类型/搜索/列表，右侧详情/操作；子页在标签内容区内切换（不另开主窗口）；`dirty()` 为存在未提交批量项/手修/预览输入？批量导入成功项已正式提交不脏；存在准备中/待确认/未提交手修/未完成导入项返回 true（离开需处理）；否则 false；`requestLeave` 见 §4.4；`close` 幂等释放订阅/预览/未消费准备，不撤销成功项 |
| `EditTab` implements `WorkspaceTab` | 按 `Location`/详情 kind/draft 打开对应编辑面板 | 面板含设定、原文/章节、脚本、分镜、外部手修；持有对应 `EditorController`、`DraftCoordinator`、`SaveCoordinator`、`EditUndoController`、`EditorEventRouter`；`dirty()` 委托状态；`enabled()` 含 `SAVE`（dirty 且可写且没有阻断冲突/UNKNOWN 时）以及 P1 `UNDO/REDO`（可撤销/重做时；只在本次会话）；`execute(SAVE/UNDO/REDO)` 走对应控制器；`requestLeave`/`discardConfirmed` 见 §4.4；`close` 幂等释放定时器/订阅/草稿回调/预览/准备（不主动释放已由 Core 保护的草稿） |
| `EditorDialogs` | 内嵌确认/提示构造 | 调用 `Workbench.confirm(title,prompt)` 做是/否确认；`notifyUser(message, Optional<Problem>)`；复杂选择用标签内容区 `DialogPane`/侧面板覆盖层，不创建新 `Stage` |

**关键方法签名（控制器级，供编码直接落地）**

| 类 | 方法 | 输入 | 返回/异常 |
| --- | --- | --- | --- |
| `SaveCoordinator` | `save(SaveRequest req)` | `req` 含 `Action`、`Edit`、`DraftMark`、`Long? step`、提交函数 `Function<Write, CompletionStage<Result<Receipt>>>` | `CompletionStage<Result<Receipt>>`；校验/本地失败返回 completed `FAILED`；同次重复点击返回同一 future |
| `SaveCoordinator` | `confirm(PendingCheck check, Edit unchanged, Long? step)` | 用户确认同名/差异后 | 新 `OperationId`；同一 `DraftMark`（内容未变）；`Write.confirmed = check.problem.evidence()`；返回新 future |
| `DraftCoordinator` | `putNow(DraftMark, Edit)` | 同一 `DraftId` 递增序列的完整快照 | `CompletionStage<Result<DraftHead>>`；从不抛网络异常，业务失败以 Result 完成 |
| `DraftCoordinator` | `restore(DraftId)` | 当前会话中的草稿号 | `CompletionStage<Result<Optional<Draft>>>`；`Optional.empty` 表示无可恢复稿，读失败为 `FAILED` |
| `ImageImportController` | `submitOne(ImportItemState)` | 已 `prepare` 项 | `CompletionStage<Result<Receipt>>`；调用方更新 `ImportItemState`（FX 线程） |
| `HandEditController` | `save()` | 已加载目标/基准/准备 | `CompletionStage<Result<Receipt>>`；成功后应用绑定并释放准备 |
| `AssetSearchModel` | `reload(Filter)` | 新条件 | 无返回；完成时经回调通知 UI；旧请求结果丢弃 |
| `ShotEditorController` | `save()` | 完整 `ShotOrder` | `CompletionStage<Result<Receipt>>`；`OK` 更新 order revision 与绑定；`CHECK/STRUCTURE_CONFLICT` 保留本地 |
| `NovelEditorController` | `save()` | 完整 `NovelEdit` | `CompletionStage<Result<Receipt>>` |
| `EditUndoController` | `undo()/redo()` | — | `CompletionStage<Result<Unit>>`；同步状态更新后安排暂存 |

#### 3.1.9 应说明的问题与限制

1. **A 没有专属表/迁移**：不建空表、不写项目库、不使用 persistence；所有正式数据以 Core 服务返回为准。重开恢复只经 `ProjectService.pending`、`AssetCommandService.receipt`、`ProjectService.creation` 和 `DraftService`，不另存恢复清单或本地草稿文件。
2. **正式 ID 不可由 A 生成**：A 只为新项目在首次创建确认时生成 `ProjectId`（契约明确创建向导生成），为编辑对象/批次项生成 `DraftId`、`OperationId`、`UUID batch`，为界面查询生成 `Query.request`；正式 `AssetId/VersionId/ResourceId/PreparationId` 全部来自 Core。
3. **同名与换版**：项目允许同名，按 `ProjectId` 区分；资产同项目同类重名由 Core 权威检查返回 `CHECK/DUPLICATE_NAME`，A 不本地预判阻断，也不自动覆盖；不同名/不同类的资产由 `AssetId` 分行。参考图关联固定具体 `Ref`，上游素材出新版不改变已保存引用。
4. **格式差异**：`ResourceService.prepare` 按实际解码返回 `extensionMismatch`；A 必须展示实际格式与文件名差异后才能传 `formatSeen=true` 提交导入。对 `AssetEdit`（手修）没有 `formatSeen` 字段，A 同样在提交前提示并由用户确认；不因扩展名放行伪装图或拒绝真实格式。未拿到 `PreparedImage`（失败/未知）不提交。
5. **准备与草稿资源保护**：每个成功 `prepare` 有独立 `PreparationId`；同图复用 `ResourceId` 不复用准备号。A 不直接删除原件或共享资源；`release` 只释放本会话指定准备，消费后重复释放返回 DONE；`UNKNOWN`/提交中可能 `RESOURCE_BUSY`，A 保留并在原操作核对/终结后重试或交由 Core 回收。手修草稿可能已由 `DraftService` 保护资源而没有准备号，恢复保存前必须先成功 `put` 同一草稿当前次序。
6. **只读/无权限/停用**：核心返回 `readable/writable`、`Ability`、`Access`、`active`；A 用文字显示原因，只读时禁用保存入口但保留浏览/预览，最终仍由 Core 拒绝；参考图新增要求 `selectable && AVAILABLE`，已有失效引用保留显示并允许解除/改选，不自行清空或删除。
7. **大量图片/长任务**：批量导入逐项准备/提交、串行或有界并发、JavaFX 线程不阻塞；进度仅在能确定总量时显示数字/百分比，否则显示当前阶段和已完成项数。预览按可见区域加载、单活、缓存有上限；解码失败不当作可读。
8. **不能解决的技术风险**：若 Core 资源服务对超大图片的 `prepare`/解码耗时或内存没有限制，A 只能通过有界并发/取消/占位降级，需组长在原型阶段确定资源上限；真实 Core 的 `ShotOrder` 草稿支持、pending/ack 语义、列表 `asset=null` 约定需联调确认（§5）。
9. **模板“视图和触发器/存储过程”不适用**：A 无数据库视图/触发器/存储过程；错误处理以 `Result/Problem` 为准，错误码表见 §4.7，不在前端仅弹窗了事。

#### 3.1.10 界面设计与说明

界面仅画模块 A 标签页内部布局，全部放入工作台主区域；不新增主窗口/全局菜单栏。颜色只作辅助，所有状态有文字。

**F04-UI1 项目列表与新建（`ProjectsTab`）**

```text
项目列表                                              [新建项目]
┌──────────────────────────────────────────────────────────────┐
│ 星港 · 项目标识 550e8400-…     简介……  可读写    [打开]       │
│ 星港 · 项目标识 9f1c2a10-…     简介……  只读      [打开]       │
└──────────────────────────────────────────────────────────────┘
当前项目：星港（550e8400-…）   [切换/打开其他项目]
待核对（来自 ProjectService.pending）：初始化 2026-12-24… [核对] [重试读取]
新建项目：名称* [去空白后非空] 简介 [可选] 目录 [选择目录] [创建并打开] [取消]
错误：名称不能为空（定位名称栏）/ 创建结果待核对：保留原表单，不重复创建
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
│ 校服参考图  I-05…         素材   v1 / 2    可用              │ 描述/正文；参考图缩略图（名称+标识+具体版本）│
│ …按需加载更多                                             │ [打开编辑] [关联参考图]（按类型） [新建分镜…] │
└──────────────────────────────────────────┴────────────────────────────────────────┘
页脚：加载中… / 无匹配结果，请调整类型或名称 / 加载失败：原因 [重试] / 尚有更多 [加载更多]
浮层/子页：导入图片面板、手修稿面板、待核对项面板、草稿恢复面板（均在当前标签内容区内）
```

状态与控件：类型/搜索变更发出新 `Query.request`，旧结果迟到不覆盖；翻页沿用同一查询与 revision；查询失败保留旧页并显示失败条；无数据成功显示空状态。选中资产读取详情/版本，详情区按 kind 显示：
- 角色/场景/道具：描述、参考图列表（缩略图+名称+资产标识+版本号），每项可预览大图/改选/解除（待保存可撤销），`[保存]` 启用状态由 dirty 决定；
- 原文/章节：显示章节目录与正文入口（打开 `EditTab`）；脚本/分镜：显示摘要/正文与引用入口（`打开编辑`/`生成`入口为 B，不在 A 画）；图片素材/画格：缩略图/预览占位，停用/失效文字标签；手修追加按钮选择目标画格；
- 版本选择：显示 Core 返回的当前版/历史版；不可用版本/资源失效显示原因，不能把当前版当历史版。

**F04-UI3 设定编辑与参考图选择（`EditTab` 内 `SettingsEditorPane` + `ReferencePickerPane`）**

```text
角色设定：小安（7f3a…）  当前版本 v2 / 共 3 版   状态：未保存（草稿已暂存 seq 4）
类型：角色（创建后不可改；需要其他类型请新建档案）
基本字段：名称* [小安          ]  描述 [外貌/环境/用途……                    ]
参考图 [添加/选择参考图…]
┌──────────────┐ ┌──────────────┐
│ 缩略图/占位   │ │ 缩略图/占位   │   名称、资产标识、具体版本 v1
│ 校服参考图 v1 │ │ 校服参考图 v2 │   [查看大图] [更换] [解除*]
└──────────────┘ └──────────────┘
待保存变更：参考图待解除（可取消）      [保存] [放弃修改…]
```

参考图选择器子页：

```text
选择参考图（当前项目：星港）  类型：[图片素材]  名称 [________] [查找] [清空]
┌──────────────────────────────────────────────────────────────┐
│ 名称      资产标识  类型  具体版本  状态/不可选原因  缩略图/占位 [预览] │
└──────────────────────────────────────────────────────────────┘
[查看所选版本大图] [选定] [取消]
加载中… / 无匹配 / 读取失败：原因 [重试] / 版本列表：v2 当前、v1 历史（不可选时显示原因）
```

行为：名称空白本地阻止并定位；重名由保存结果 `CHECK` 触发可取消确认（显示 matches 的名称/ID/当前版，确认后新号+Evidence，取消保留编辑）；参考图添加只允许可选且可读版本，预览失败只影响该位置（占位/原因/重试），不丢其他字段/已选图；解除先标“将解除（待保存）”可取消，保存成功后才提交；上游素材出新版默认不替换当前引用，必须显式“更换”选具体版；取消/关闭前走离开保护。

**F04-UI4 批量图片导入（`ImageImportPane` 内嵌子页）**

```text
导入图片（PNG / JPEG）
方式：(•) 作为素材 IMAGE  ( ) 作为新画格 FRAME        （追加手修稿请走独立入口）
文件列表：                                                  [添加文件…] [清空]
┌─────────────────────────────────────────────────────────────────────────────┐
│ ☑ ref_01.png   名称[ref_01     ] 来源备注[可选] 变更说明[可选] 状态：等待/准备中/已完成 v1 │
│ ☑ page_02.jpg  名称[page_02    ] …                             状态：已完成 资产ID… v1  │
│ ☑ fake.png     名称[fake       ] …                             状态：失败：不是有效 PNG/JPEG │
│ ☑ renamed.png  名称[renamed    ] 真实格式 JPEG（扩展名 .png）   [差异确认] 状态：待确认格式 │
└─────────────────────────────────────────────────────────────────────────────┘
批次进度：已完成 2 / 4，失败 1，待确认 1，未开始 0    [取消剩余] [开始导入] [关闭]
结果提示：成功项已保留可浏览；失败项原因：…；待核对项：[核对]（停止等待不会撤销已成功项）
```

行为：一批一种类型，开始后 `batchId` 固定；每行独立状态/名称/备注/准备/操作；格式差异行必须点 `[差异确认]` 才提交；失败行可改名/重选或取消释放；取消剩余只标未开始并停止，已成功项保留；导入期间左侧/背景可继续浏览、查找、预览；`待核对` 项显示阶段与原操作（不显示新保存按钮）；关闭前若有未提交/待核对项走离开保护。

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

行为：目标/基准从正式数据读取，修改目标或基准使旧准备/基准失效并重新确认；文件准备失败不进入保存，`extensionMismatch` 需确认；实际引用可选、默认空、不自动继承原版；保存结果按四态显示；冲突保留本地文件与输入，查看当前稿只读，重定基准须用户确认且旧版保留；等待核对时禁止新号提交，`取消并释放准备` 仅在确定未提交/失败时释放成功，UNKNOWN 时提示占用仍保留。手修稿面板可独立于批量导入；`EditTab` 中通过 `Location.draft` 恢复草稿时显示“已恢复，基准为 v?，当前已变”提示。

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
| 分镜编辑与编排 | A07（P0）、A14（P1） | 分镜名称、画面描述/动作/对白（可空显示待补充）、可选脚本具体版与其它制作引用；读取全项目唯一 `SHOTS` 顺序；调序（含筛选命中槽位置换）；P1 复制（独立本地身份/新 AssetId）与安全移除（先 `usage` 查引用方并确认，只从当前编排移除）；完整 `ShotOrder` 提交、结构冲突 | 脚本顺序表（禁止）、页面（B）、自动拆分/跨项目编排 |
| 编辑会话与草稿 | A11、A12（P0），A13（P1） | 每编辑对象稳定 `DraftId`+递增编辑次序；防抖+周期自动暂存；恢复最近成功稿并标未保存/基准比对；正式保存按点击快照、四态、重名 CHECK、版本/结构冲突、未知回执核对、保存后继续编辑改绑；离开保护；P1 会话撤销/重做（文本字段、章序、分镜序、引用、未提交增删复制），不回滚正式历史 | 本地第二套草稿库、跨会话撤销历史、Core 正式历史/版本管理（组长） |

#### 3.2.3 与本模块相关的代码表和表

同 F04，A 无自有数据库表；F05 相关数据均为 Core 所有。重点差异如下（字段/所有权见表 F04-1，不重复）：

| 名称 | 所有者/存储 | 主要字段/约束 | 本模块操作 |
| --- | --- | --- | --- |
| 原文/章节（D02/D07） | Core | `Kind.NOVEL` 资产/版本；`NovelContent(source, chapters=List<ChapterEntry(chapter Ref,title)>)`；`Kind.CHAPTER` 章版本，正文 `TextContent` | `chapters(query,novelRef)` 读取指定版章身份/标题；`detail` 读正文；`saveNovel` 提交整书 |
| 脚本（D07/D08） | Core | `TextContent(text=剧情, action=动作, dialogue=对白)`；`Link` 引用具体版本；`Use.SOURCE` 可带 `sourceNovel=novelRef, chapterIndex`；`Use.SCRIPT` 只在分镜 | `detail/versions` 读；`AssetCommandService.save(AssetEdit)` 提交 |
| 分镜（D07/D08） | Core | `Kind.SHOT`；`TextContent(画面描述, action, dialogue)`；`Inputs` 完整引用集合（`Use.SCRIPT` 最多一条；角色/场景/道具引用可带 note）；项目唯一 `Order(SHOTS, revision, List<AssetId>)` | `order(query, SHOTS)` 读全序；`saveShots` 提交 `ShotOrder`；`usage(asset)` 在移除前查使用方 |
| 草稿（D06） | Core | `Draft` 的 `Edit` 可为 `NovelEdit`、`AssetEdit`、`ShotOrder`；`DraftMark(draft, sequence)` 递增；`DraftHead.kind/base/savedAt` | `DraftService.put/list/read/discard`；A 内存维护 `EditState` 与序号 |
| 回执/未决（PI-09/14） | Core/app | `OpKey(project, SAVE_NOVEL/SAVE_SHOTS/SAVE_ASSET/FEEDBACK, OperationId)`；`Receipt.versions` 的 `Binding(local,saved,versionNumber)` 用于主稿与嵌套章/分镜改绑；`structureRevision` 返回结构修订 | `receipt/pending/acknowledge`；不另存清单 |

**事务归属**：同 F04 §3.1.3。`NovelEdit` 整书（原文、变化章版、组合顺序、影响与回执）以及 `ShotOrder`（完整顺序、成员内容/新副本、移除、影响与回执）均由 `StructureService.saveNovel/saveShots` 在 Core 项目写入器的一个事务内原子提交；A 不拆分事务、不先写一部分章节/分镜，也不在 A 侧拼接跨服务事务。草稿 `put/discard` 不产生正式版本或长期操作回执，仍按项目/草稿事务持久化。

**表 F05-1　F05 本地关键状态字段**

| 状态类 | 主要字段 | 约束/生命周期 |
| --- | --- | --- |
| `NovelEditState` | `DraftId draftId`；`long sequence`；`boolean firstImport`；`String name`；`String source`（仅首导导入文本，后续为 null）；`Ref base`；`List<ChapterDraft> chapters`；`Set<AssetId> removed`；`String sourceNote/changeNote`；`int selectedChapter`；`SaveStatus` | `firstImport=base==null`；`source` 去 BOM 后完整原文，只读保留；`chapters` 顺序即目标顺序；`ChapterDraft` 有稳定 `DraftId local`、`Ref base`（新章 null）、`Span original`（首导必填，后续 null）、`title/body`（不含已分离标题行） |
| `ChapterDraft` | `DraftId local`；`Ref base`；`String title`（`strip()` 后非空）；`String body`；`Span original`（首导 UTF-16 左闭右开）；`boolean removedPending` 或从列表移出并记录在 `removed` | 首次导入区间连续覆盖 `[0, source.length())` 不重叠；调序只改列表顺序；移除仅退出新编排并进入 `removed` |
| `SplitProposal` / `TitleMatch` | `String source`；`List<SplitChapter>`（`Span span`、`String title`、`String body`、`TitleMatch matchedLine`）；`boolean singleChapterFallback`；`Span preambleSpan`；`boolean separatePreface` | 只在导入预览阶段存在；用户调整/确认后转为 `NovelEdit` 的 chapters+source；不得修改 `source` 字符 |
| `TitleMatch` | `int lineStart`、`int contentStart`、`int contentEnd`、`int lineEnd`（UTF-16 区间，`lineEnd` 含原换行符）；`String rawLine`；`String title`；`RuleId rule` | `lineStart..lineEnd` 在 UTF-16 索引上合法且整取 CRLF/代理对；`title` 来自 `rawLine.strip()`，只匹配独立行 |
| `ScriptEditState` | `DraftId draftId`；`long sequence`；`Ref base`；`Long baseLinkRevision`；`String name/plot/action/dialogue`；`SourceSelection source`（NONE/WHOLE_NOVEL/CHAPTER）；`List<ReferenceSlot> references`；`List<UndoCommand> undo/redo`（P1）；`String sourceNote/changeNote`；`SaveStatus` | `source=CHAPTER` 保存 `sourceNovel Ref`、`chapter Ref`、`chapterIndex`（0 起）与展示标题；引用位置稳定 |
| `ShotEditState` / `ShotOrderSnapshot` | `DraftId sessionDraftId`；`long sequence`；`long orderRevision`；`List<ShotRow> rows`；`Ref filterScript`；`FilterMatch filterMatch`；`Ref selected`；`List<Removal> pendingRemovals`；`String name/description/action/dialogue`（选中行字段）；`List<ReferenceSlot> references`；`Ref scriptRef`；`SaveStatus` | `rows` 顺序即本地目标序，保持选中身份；`ShotRow` 含 `DraftId local`、`AssetId assetId`（新稿 null）、`Ref base`（新稿 null）、`Ref copiedFrom`（副本可选）、`boolean dirty`、`boolean newOrCopied`、`boolean removedPending`；`filterMatch` 绑定 `orderRevision` 与 `filterScript` |
| `ShotFilterMatch` | `long orderRevision`；`Ref filterScript`；`List<AssetId> fullOrder`；`List<Integer> hitSlots`；`Map<AssetId, Ref> matchedCurrentRefs`；`boolean valid` | 仅当当前 `order.revision`、成员/当前版/核实脚本归属未变时有效；事件/重读后作废 |
| `UndoStack`/`UndoCommand` | `Deque<UndoCommand> undo/redo`；`int maxDepth`；每条命令的记录序号与不可变前后快照/差异 | 只属于当前编辑会话；切对象/项目/重开清空；新编辑清空 redo；不持久化 |
| `LeaveConsent` | `DraftId draftId`；`long consentSequence`；`Leave choice`；`long createdAt` | 用于 `discardConfirmed` 拒绝旧答复丢弃新编辑 |

#### 3.2.4 输入信息

**原文导入与章节编辑**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| TXT 文件 | `Path`（授权路径） | 文件选择器 | 非空可读；按严格 UTF-8 流式解码（`CodingErrorAction.REPORT`）；首个 BOM 仅作编码标记去除；保留段落与所有换行字符；去 BOM 后非空（含至少一个非空白字符，见 §5 C-A03）；非法字节/GBK 解码失败停止，不产生资产 |
| 原文名称 | `String` | 用户输入 | `strip()` 后非空；保留大小写；默认取文件名去扩展名？界面可预填，用户确认；首导保存名 |
| 导入模式 | `SINGLE_CHAPTER`（P0）/`AUTO_SPLIT`（P1）/`EDIT_PREVIEW` | 用户选择 | 无标题或识别失败回退单章；取消预览不调用保存 |
| 来源/变更备注 | `String sourceNote/changeNote` | 用户输入 | 各可选；空白转 null；首导的备注随批新章？契约：原文首导两项备注随本批新章；后续随本次新建的原文及章版保存；A 在 `NovelEdit` 顶层填写，由 Core 处理 |
| 分章规则参数 | 内置规则集（固定） | 本地 `ChapterSplitPlanner` | 仅识别独立标题行；示例规则见 §3.2.6；不读取/不调用 AI，不自定义脚本；规则失败回退单章 |
| 预览调整 | 标题改名、指定/取消标题行、切分/合并边界、切回整篇、是否独立序言 | 用户操作 | 所有调整在 `source` 的 UTF-16 区间上操作，保持连续覆盖、不修改 `source`；空标题/非法边界阻止对应调整 |
| 章节标题 | `String` | 用户输入 | `strip()` 后非空；空标题定位该章 |
| 章节正文 | `String` | 用户输入 `TextArea` | 纯文本可空串；保留换行；不执行标记/脚本 |
| 章节顺序 | `List<ChapterDraft>` | 用户上移/下移 | 完整有序列表；正文随章节；新章本地 `DraftId`；已有章带具体 `base` |
| 移除章节 | `Set<AssetId>` | 用户删除并确认 | 仅移出新编排，旧版/旧引用保留；待保存前可撤销；`removed` 必须包含所有旧成员中不在新列表的章节 |
| 编辑基准 | `Ref base`（已有原文具体版）+ 各章 `Ref base` | 打开/恢复 | 整书一次提交；任一章依据过期/冲突整单 CHECK 并保留本地完整调整；`original Span` 只在首次导入提供 |
| 草稿标记 | `DraftMark(DraftId, long sequence)` | 本地 `DraftCoordinator` | 同一 Novel 编辑会话 `DraftId` 稳定；每次文本/标题/顺序/增删/撤销/重做递增 |

**脚本编辑**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 名称 | `String` | 用户输入 | `strip()` 非空；同类重名 CHECK 可确认 |
| 剧情/动作/对白 | 3 个 `String` | `TextArea` | 至少一项 `strip()` 非空；映射 `TextContent(text=剧情, action=动作, dialogue=对白)` |
| 原文来源 | `SourceSelection` 可选 | 参考/来源选择器 | 不选=无；整部：具体原文版 `Ref`（`Kind.NOVEL` 具体版），`Link(input=novelRef, use=SOURCE, position="source", sourceNovel=null, chapterIndex=null)`；单章：先选原文具体版，再 `chapters(query, novelRef)` 列章，选 `ChapterEntry`，`Link(input=chapterRef, use=SOURCE, position="source", sourceNovel=novelRef, chapterIndex=该版中0起序位)`；章节不存在于指定版时本地阻止并提示；不自动改用最新 |
| 引用列表 | `List<ReferenceSlot>` | 引用选择器 | 角色/场景/道具；每项具体 `Ref`、用途 `Use.CHARACTER/SCENE/PROP`、稳定 `position`（`ref-N`）、可选 `note`；允许合法历史版；跨项目/不存在由 Core 报错，自引/成环展示闭环；A 不按名称推断 |
| 备注/基准 | `sourceNote/changeNote`；`base/baseLinkRevision` | 用户/打开 | 同 F04；保存按点击快照 |

**分镜编辑与编排**

| 输入 | 类型/格式 | 来源 | 有效范围/约束 |
| --- | --- | --- | --- |
| 分镜名称 | `String` | 用户输入 | `strip()` 非空；新建/副本名称默认/可改；重名 CHECK 可确认 |
| 画面描述/动作/对白 | 3 个 `String` | 用户输入 | 均可空串；全空显示“待补充”，仍可保存（名称非空）；映射 `TextContent(desc, action, dialogue)` |
| 脚本关联 | 可选 `Ref`（`Kind.SCRIPT` 具体版） | 脚本版本选择器 | 每分镜最多一条 `Use.SCRIPT`，`position="script"`；可不选；指定历史版可用；不自动随当前版变化 |
| 其它引用 | `List<ReferenceSlot>` | 引用选择器 | 角色/场景/道具等具体版；同脚本约束 |
| 编排阅读 | `Order(SHOTS, revision, members)` | `StructureService.order(query, SHOTS)` | 全项目唯一有序列表；A 不另存脚本顺序表；`order.revision` 为提交依据 |
| 完整目标顺序 | `ShotOrder.revision, members, removed, filterScript` | 本地编辑 | `members` 必须覆盖项目完整顺序（除 `removed` 集合）；成员不重复、不跨项目；每项已有成员带 `base`（不改内容可 `edit=null`），新/副本 `edit` 必填；`edit.base` 与成员 `base` 一致；`removed` 只在非筛选调序允许，筛选调序 `removed` 必空且 `filterScript` 必填 |
| 筛选脚本 | `Ref filterScript`（`Kind.SCRIPT` 具体版） | 用户选择/清除 | 筛选仅影响命中槽位置换；命中集合按各成员当前版 `effective` 引用中是否存在 `Use.SCRIPT` 且 `input==filterScript` 判定；筛选依据变化由 Core 复验 |
| 复制操作（P1） | 原分镜、副本名称、插入位置 | 用户 | 副本 `ShotMember.local=new DraftId`、`base=null`、`copiedFrom=原分镜当前 Ref`、`edit=AssetEdit(SHOT, null,null,副本名,复制原内容,复制原引用,原来源备注?... )`；复制来源不自动算制作引用；位置默认原项之后可改 |
| 移除操作（P1） | 目标 `AssetId`、`Usage.revision`、确认依据 | 用户 + `DependencyService.usage` | 查询失败/UNKNOWN 停止；展示 `users`；确认后 `Removal(asset, usage.revision)`；保存前可撤销；写前 Core 复验修订/实际位置 |
| 草稿/保存 | `DraftMark`、`OperationId`、可选 `Write.step` | 本地/计划入口 | 同 F04；`ShotOrder` 作为整次结构+成员修改快照保存 |

#### 3.2.5 输出信息

| 输出 | 类型/展示 | 产生时机 | 说明 |
| --- | --- | --- | --- |
| TXT 预览/分章提案 | 原文全文只读预览、读取阶段/进度/取消反馈；P1 时各候选标题、正文、边界区间（可选显示字符索引）、序言/未归属段、规则是否命中；无标题/失败回退单章提示 | 读取/识别完成 | 确认前不调用保存、不产生正式资产；纯文本展示，不执行内容 |
| 分章调整结果 | 调整后的标题/正文/边界/章序；区间连续覆盖显示；不能调整的边界给出原因 | 用户操作 | 只改预览状态，不改 `source`；取消不产生写入 |
| 原文/章节编辑状态 | 名称、当前版、编辑状态（已保存/未保存/草稿已暂存 seq/保存中/冲突/失败/待核对）；章节列表顺序、选中章标题/正文；新建/移除待保存标记 | 打开/编辑/保存 | 保存后刷新绑定与版本；旧版由 Core 保留 |
| `NovelEdit` 提交结果 | `Receipt` 的 `Binding` 列表（主稿在首、变化章成员）→ 新原文版/章版改绑；`structureRevision`（如有）；旧版仍可读；冲突差异 | `saveNovel` 返回 | 首次导入后切换为编辑已有原文；整单失败保留完整本地调整 |
| 脚本编辑状态/保存结果 | 字段校验错误定位（名称/至少一项内容/来源章节）；引用列表（名称/ID/用途/具体版本）；保存成功新版本/当前版；引用/环错误展示 `cycle`；冲突差异 | 保存/刷新 | 来源保持所选具体版；不改写原文 |
| 分镜顺序与筛选结果 | 连续显示序号（1 起）、名称、标识、状态/待补充、草稿/保存状态；筛选命中槽位标记与可移动范围；新/副本/移除待保存标记；引用方列表（`Usage.users`） | 读取/筛选/编辑/移除查询 | 调序不改变分镜标识/正文/引用；筛选调序只动命中槽位；移除只移出当前编排，历史/下游保留 |
| 结构化保存结果 | 新 order revision/回执绑定（新/变更成员）；新/副本身份；结构冲突差异；移除引用方变更提示 | `saveShots` | `CHECK/STRUCTURE_CONFLICT` 保留本地完整顺序与修改；不自动重发 |
| 草稿/撤销状态 | `UNDO/REDO` 可用性（`WorkspaceTab.enabled`）；草稿恢复提示（草稿 seq/基准、当前是否已变）；离开确认结果 | 编辑/恢复/激活 | 撤销/重做后刷新未保存标记并安排暂存；不回滚正式历史 |

#### 3.2.6 算法

**算法 F05-A1　严格 UTF-8 读取与原文预处理（A02 P0/P1 共用）**

输入：授权 `Path`、`Session`、`JobControl`；输出：完整 `String source`（UTF-16）或失败。

```text
readTxt(path, control):
  if !Files.isRegularFile(path) or !Files.isReadable(path): fail(INVALID_ARGUMENT/READABLE)
  if Files.size(path) == 0: fail(EMPTY)
  decoder = UTF_8.newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
  open InputStream in = Files.newInputStream(path)
  reader = new InputStreamReader(in, decoder)  # 或显式 CharBuffer 分块，检查取消
  StringBuilder out = new StringBuilder(cap = min(size, 16MB))
  loop:
    if control.cancellationRequested(): close; return FAILED(CANCELLED)
    read chars into buffer (8K chars); if -1 break
    append; report Progress("读取原文", bytesRead, totalBytes if known else null)
  catch MalformedInputException/CharacterCodingException:
    close; return FAILED(INVALID_ARGUMENT, "非 UTF-8 编码，请转换后重选")
  finally close stream
  if out starts with '\uFEFF': delete only first char  # BOM 仅编码标记，不入正文
  source = out.toString()
  if source.isBlank(): fail(INVALID_ARGUMENT, "原文为空")
  return OK(source)  # 原始段落/CRLF/LF/空白原样保留
```

- 读取在后台 `TaskManager.submit(session, "读取原文", cancellable=true, ...)` 执行；FX 线程只显示阶段/确定或不确定进度和取消按钮；取消只停止未提交的读取/预览，不产生任何项目写入。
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

**算法 F05-A3　分镜筛选槽位置换**

输入：当前完整 `ShotOrderSnapshot snapshot(orderRevision R, members=[m0..mn-1])`、筛选脚本确切版 `filterScript`、每个成员当前版 `Detail`（或摘要+详情）；输出：`ShotFilterMatch`（命中槽位与置换后的完整顺序）或失败/失效要求重读。

```text
match(snapshot, filterScript, detailReader):
  # 读取前后同一修订核对；detailReader 对每个成员读取 summary.current -> detail(current)
  before = structure.order(query, SHOTS)
  if before.FAILED/UNKNOWN: return FAILED before
  if before.value.revision != snapshot.orderRevision: return STALE
  hits = []; matchedRefs = {}
  for idx, assetId in before.value.members:
     sum = await queries.summary(query, assetId)   # 读当前版
     if sum.FAILED/UNKNOWN: return FAILED
     det = await queries.detail(query, sum.value.current)
     if det.FAILED/UNKNOWN: return FAILED
     matched = det.value.effective.exists(link ->
                 link.use == Use.SCRIPT && link.input == filterScript)
     matchedRefs[assetId] = det.value.info.ref    # 提交时该成员 base
     if matched: hits.add(idx)
  after = structure.order(query, SHOTS)             # 读后复核同一修订
  if after.FAILED/UNKNOWN or after.value.revision != before.value.revision: return STALE
  return ShotFilterMatch(R=before.value.revision, filterScript, fullOrder=before.value.members,
                         hitSlots=hits, matchedCurrentRefs=matchedRefs, valid=true)
```

- 若读取过程中收到 `ORDER_CHANGED`、`CURRENT_CHANGED`、`LINKS_CHANGED`（无论事件来源是自己/他人/引用更正未增版），`EditorEventRouter` 标记当前匹配失效/版本 generation++；回调检查有效会话、generation、快照 revision 与 `filterMatch.valid`，失效即重读，绝不用旧匹配提交；重读期间显示“筛选依据已变化，正在重读”，可取消回到未筛选。
- 任一成员详情读取失败：筛选不可用，显示原因和重试；不回退为“部分命中”避免错误置换。`filterScript` 为空/清除时退出筛选，显示全序。
- 查看筛选结果：仅 `hitSlots` 位置以特殊文字标记“命中脚本 vN”，其余槽位固定；未命中项的位置不允许被筛选排序移动。

置换算法（保持非命中位置逐项不变；选中项保持）：

```text
permuteHitSlots(currentFullOrder, hitSlots, selectedAsset, targetHitOrdinal):
  # hitSlots 升序；从 hitSlots 取出当前命中项序列 hitItems（长度 h）
  # 用户在当前命中序列中把 selectedAsset 从位置 fromOrdinal 移到 targetHitOrdinal
  hitItems = [currentFullOrder[slot] for slot in hitSlots]
  from = hitItems.indexOf(selectedAsset); if from<0 or target not in 0..h-1: no-op
  moved = hitItems.removeAt(from); hitItems.insert(clamp(target), moved)
  newFull = copy(currentFullOrder)
  for k in 0..h-1: newFull[hitSlots[k]] = hitItems[k]
  # 非 hitSlots 下标上的值完全不变
  return newFull
```

示例验证（C09/T15）：全序 `[甲, 乙, 丙, 丁]`，仅甲、丙命中（`hitSlots=[0,2]`）；把甲移到命中序列末尾（或交换甲/丙）→ 命中序列 `[丙, 甲]` 填回槽位 0、2 → `[丙, 乙, 甲, 丁]`；乙、丁位置/内容/引用未变。取消移动恢复原 `currentFullOrder`；保存失败保留本地新序。

`buildShotOrder(filtered=true)`：

```text
revision = match.orderRevision
members = for each asset in newFullOrder:
   ShotMember(local = snapshot.localByAsset[id] (稳定 DraftId),
              base = match.matchedCurrentRefs[id],  # 匹配时读取的当前版
              copiedFrom = null, edit = null)       # 筛选调序不带内容修改/增删/复制
removed = []
filterScript = match.filterScript
return ShotOrder(revision, members, removed, filterScript)
```

- 提交 `StructureService.saveShots(Write(session,newOp,evidence,DraftMark(shotDraftId,seq),step), shotOrder)`；`Members` 是所有项目成员完整序列（不夹带新/删/改正文）。
- Core 按 `filterScript` 复验命中集合、所有未选槽位、成员基准与当前顺序；若成员/顺序/当前分镜版/核实脚本归属变化（含不增版 `correct`）返回 `CHECK/STRUCTURE_CONFLICT`。A 收到后整单不写、保留本地提议顺序与选中，展示最新差异（需重新读取/筛选）；不得用旧 revision 重试或把本地顺序覆盖到新结构。`ORDER_CHANGED`/`STRUCTURE_CONFLICT` 后重新读取 `order` 与详情，用户可取消本地调序或重新应用置换后再次保存（新 `OperationId`）。
- 性能：每次筛选读取 n 个分镜的当前摘要+详情，n 为项目分镜数；使用串行/有界并发异步读取，不阻塞 FX 线程，可取消；大项目（n 大）显示“正在核对 N 个分镜的脚本引用”，关闭时取消读取并丢弃回调；O(n) 内存，置换 O(h)。

**算法 F05-A4　完整编排、复制与安全移除（A07、A14 P1）**

输入：`ShotEditorController` 当前全序/选中/正文编辑、用户复制或移除操作；输出：`ShotOrder` 或受阻原因。

*普通调序与内容编辑*

- 非筛选调序：直接在当前全序列表移动成员，`filterScript=null`；同样保持选中身份；撤销可通过 `UndoStack` 恢复原序。
- 正文/引用编辑：选中分镜的字段编辑进入 `ShotEditState`，每次编辑递增会话序号并作为 `ShotOrder` 中该成员的 `edit=AssetEdit(kind=SHOT, base=member.base, baseLinkRevision=member.baseLinkRevision, name, content, inputs, preparation=null, notes)`；未修改成员可 `edit=null`；`members` 完整；`removed` 为本地待移除集合。`ShotOrder` 整单保存时新/变更成员由 Core 分配 Versions；仅调序不新增内容版本（Core 按契约判断）；A 不自行决定只建哪些版本。
- `saveShots` 成功：`Receipt.versions` 按 `Binding.local`（成员 `local`）映射到新 `Ref`/版本号，更新行 `base/current`、清除已覆盖修改/移除待保存标记；`Receipt.structureRevision`（若返回）作为新 `order.revision`；重读 `order`/详情确认权威结果；选中保持（新副本绑定其 local 后选中新副本）；保存后新输入（`sequence > submittedSeq`）按改绑流程保留并安排草稿。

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
  local = new DraftId(UUID.randomUUID()); localSeq = 1
  edit = new AssetEdit(Kind.SHOT, null, null, newName.strip(), text, copiedLinks, null,
                       sourceNote?, changeNote?)
  member = new ShotMember(local, null, det.info.ref, edit)
  rows.insert(insertAfterIndex+1, new ShotRow(assetId=null, local=local, base=null,
             copiedFrom=det.info.ref, name=newName.strip(), edit=edit, isNewOrCopied=true))
  selected = local; markLocalChange(); scheduleAutosave()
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

**算法 F05-A5　草稿、自动暂存、正式保存与改绑（A11、A12 核心）**

这是模块 A 共用机制，详细字段/状态见 F04 第 11、12 类及 §4.2；此处给出可执行伪代码。

*编辑序号与自动暂存*

```text
onUserEdit(change):
  state.apply(change)                 # 在 FX 线程
  mark = drafts.markNewEdit()         # nextSequence++, dirty=true, saveStatus=DIRTY
  latestSnapshot = codec.encode(state, mark.sequence)
  drafts.scheduleAutosave(latestSnapshot)  # 防抖 + 最大周期；若正式保存在途，仅标记 queued

autosaveTick():
  if disposed or !dirty or drafts.putInFlight != null or drafts.formalSaveInFlight:
      return
  mark = DraftMark(draftId, state.sequence)
  snapshot = codec.encode(state, mark.sequence)
  inFlight = PutInFlight(mark, snapshot)
  result = await drafts.put(session, mark, snapshot)
  onPutResult(inFlight, result):
    if disposed or session changed or draftId changed: return  # 迟到丢弃
    if inFlight.mark.sequence < lastAckedSequence: return       # 旧结果不倒退
    case result:
      OK head:
        lastAckedSequence = max(lastAckedSequence, head.sequence)
        lastHead = head; draftSavedAt = head.savedAt
        saveStatus = (state.sequence <= lastAckedSequence) ? DRAFT_SAVED : DIRTY
        if state.sequence > lastAckedSequence: scheduleAutosave()
      FAILED problem:
        draftStatus = FAILED; show "草稿暂存失败：原因 [重试]"
        # 内存修改与上次成功稿保留；不把 dirty 置 false
      UNKNOWN/PENDING:
        draftStatus = UNKNOWN
        # 读草稿核对：read(Query(session,new UUID), draftId)
        # Optional head.sequence >= mark.sequence -> 视为已存；否则保留输入、
        # 保持原快照稍后重试同 mark 同内容（put 幂等）；期间不发送更新序号覆盖未核对结果
```

- 初始：新对象 `draftId=new DraftId(UUID)`，编辑序号从 0 开始，首次有效编辑/字段/顺序/引用变化为 1；已有对象打开时序号 0（干净），第一次修改为 1；从草稿恢复时 `sequence=head.sequence`，`lastAckedSequence=head.sequence`，但相对正式稿仍 `dirty=true`。
- 触发策略建议（配置项，待实测）：停顿防抖 800 ms，持续输入最长 5 s 触发一次；输入框 `textProperty` 变化/字段提交即标脏；保存/离开/切换前立即冲刷最近未暂存修改（若正式保存尚未带该序列，则先暂存或随保存快照提交）。同一 DraftId 至多一个在途 `put`；新编辑排队成最新快照，不并发发多个乱序 `put`；正式保存在途时暂停发起新 `put`（已发出的请求继续处理，按回执改绑/冲突处理），防止多写争抢。
- 旧暂存迟到：回调先验标签存活、会话、DraftId、序号；`sequence < lastAckedSequence` 或更晚清空/放弃的回调直接忽略，不更新界面，不复活草稿（Core 也会拒绝低于已处理次序/已放弃）。
- 暂存失败：保留内存与上次成功稿；显示失败和重试入口，不自动无限重试；下次编辑/定时/手动重试仍使用递增序号；不把旧成功稿内容展示为当前修改。

*恢复*

```text
openEditor(target):
  detail = await queries.detail(query, target.asset currentRef if existing)  # 读正式当前版
  # 查草稿：已有资产 DraftService.list(Window(query,0,50,null), assetId)
  # 新对象：项目激活时 DraftService.list(Window(query,0,50,null), null) 里筛未建稿
  if list/read failed:
      open official current normally; show "草稿读取失败 [重试]"，不清空编辑/不阻塞
      return
  for head in candidates sorted by savedAt desc:
      draft = await drafts.read(Query(session,new UUID), head.id)
      if FAILED: show retry; keep official current; continue
      if Optional.empty or head.sequence < already processed: skip
      show "发现草稿 seq N（起始基准 vX）  当前正式版 vY"
      choices: [恢复并继续编辑] [丢弃草稿] [取消]
      if restore:
          state = codec.decode(draft.edit)   # 完整快照，含引用/顺序/正文
          draftId = head.id; sequence = head.sequence; lastAckedSequence = head.sequence
          base = head.base (或 draft.edit 内 base); baseLinkRevision from draft
          if currentRef != null and base != currentRef: show "起始版本已变，保存需对照重定基准"
          draftStatus = RESTORED; saveStatus = DIRTY_UNSAVED   # 恢复后仍标未保存
          # 不自动保存；等用户编辑/保存
      if discard: await drafts.discard(session, DraftMark(head.id, head.sequence));
          only on OK remove local prompt; else show reason keep official
```

- 草稿读取失败或历史已变不阻塞打开正式版本；用户可在后续选择恢复或丢弃；恢复后的基准保持草稿原始 `base`，不以当前版静默替换；若直接保存会由 Core 返回 `CHECK/VERSION_CONFLICT`，展示差异供用户重定基准/重载。
- 手修稿恢复：`Draft.edit` 为 `AssetEdit` 且 `preparation==null`，草稿本身已有资源保护；正式保存前按 §3.2.6 保存流程先确保同一 `DraftMark` 当前序号的 `put` 成功（若用户改了备注/名称使序号增加，先 `put` 新快照，DraftService 验证同草稿已有保护），再 `save`；手修准备在恢复时不存在，不释放不存在的准备号。

*正式保存状态机（每次点击冻结）*

```text
save():
  if disposed or session invalid: return FAILED(SESSION_INVALID)
  if inFlight != null: return inFlight.future     # 重复点击复用原确认/原 OperationId
  validation = codec.validateLocal(state)
  if validation.failed: show field error; return FAILED(INVALID_ARGUMENT)
  seq = state.sequence; snapshot = codec.encode(state, seq)   # 冻结点击时快照
  mark = DraftMark(draftId, seq)
  opId = new OperationId(UUID.randomUUID())        # 首次确认新号
  step = planStepHandoff.currentStepId()           # 可空
  write = Write(session, opId, null, mark, step)
  attempt = SaveAttempt(opId, action, mark, snapshot, seq, write, future)
  inFlight = attempt; saveStatus = SAVING
  if action == SAVE_NOVEL && firstImport ... 使用 StructureService.saveNovel
  if action == SAVE_SHOTS ... 使用 StructureService.saveShots
  else 使用 AssetCommandService.save
  result = await submit(attempt)   # async，不阻塞 FX
  onResult(attempt, result):
    if disposed/session changed: return  # 迟到/旧会话结果丢弃（但原操作仍由 Core 保留回执）
    inFlight = null; attempt.result = result
    case result.status:
      OK receipt:
        codec.applyBindings(state, receipt, attempt)  # 主稿+按 Binding.local 改绑成员/新身份
        # 保存事务已推进已处理次序并清除已覆盖稿；A 不另调用 discard
        if state.sequence > attempt.snapshotSeq:
            # 保存期间新输入保留
            state.dirty = true; saveStatus = DIRTY
            # 新基准：binding.saved / 新 linkRevision(重读 detail) / 新 AssetId/order revision
            # 同一 DraftId 继续；seq 不变（或若需要绑定新基准后的内部状态更新不递增用户编辑号）
            drafts.onSaveTerminal(attempt, result) # 安排最新快照 put（新 base）
            codec.applyRebind(state, receipt)      # 改绑为正式资产/版本
            # 若 Core 已在保存事务中改绑已存草稿 9：read(draftId) 核对 head/edit 一致性，
            # 只在确认一致时采用其已存状态；否则按冲突保留本地输入并重新暂存改绑快照
        else:
            state.dirty = false; saveStatus = SAVED   # 干净
            # 若 DraftService 中仍有更新于 submitted 的草稿，按契约保留并改绑（不清理新输入）
        acknowledgeIfPending(attempt.key, Status.OK)
      CHECK problem:
        saveStatus = CHECK; check = PendingCheck(problem, snapshot, opId, seq)
        if code == DUPLICATE_NAME: show matches + 差异; allow confirm with Evidence
        if code == VERSION_CONFLICT/STRUCTURE_CONFLICT: show differences/current
        # 本地输入完整保留；不进 dirty=false；重新确认需新 OperationId
      FAILED problem:
        saveStatus = FAILED; show problem; keep dirty/input
        # 确定失败后问题消除才可重试（新 OperationId）；SESSION_INVALID 由工作台关闭
      UNKNOWN/PENDING:
        saveStatus = AWAITING_VERIFY; attempt.key = OpKey(project, action, opId)
        # 保留 attempt/mark/input；不新号重提；不把 PENDING 当失败
        # 可调用 receipt 核对，或由 PendingRecoveryCoordinator 在重开/激活时找回
```

*CHECK 确认*

```text
confirmCheck(editOrNull):
  check = current.check
  if editOrNull != null and changedSince(check.snapshot):
      # 内容已变：旧 Evidence 不再适用；按新快照发起新的首次保存（新 opId 无 Evidence）
      startFreshSave()
  else:
      newOp = new OperationId(UUID.randomUUID())
      write = Write(session, newOp, Evidence(check.priorOp, check.token),
                    DraftMark(draftId, check.snapshotSeq), check.step)
      submit(snapshot same, write)  # 新号、同份内容/依据
      # 若证据再次变化 Core 返回新的 CHECK，重新展示；普通版本/结构冲突不能靠 Evidence 绕过
```

*结果未知核对*

```text
verifyUnknown(attempt):
  key = OpKey(project, action, attempt.opId)
  lookup = await commands.receipt(Query(session, new UUID), key)
  if lookup.status != OK: keep AWAITING_VERIFY; show "查询失败，稍后核对"; return
  inner = lookup.value.outcome
  switch inner.status:
    OK: apply receipt as success once (same as OK branch above); acknowledge(key, Status.OK)
    FAILED: apply failure (no formal version); acknowledge(key, Status.FAILED); allow new op later
    UNKNOWN/PENDING: keep AWAITING_VERIFY; no new op; no input clear
```

- `receipt` 外层/内层语义按契约：外层 OK 才读内层 `outcome`；外层 FAILED 不得改变原结论或触发重提；查无记录（外层 OK、内层 UNKNOWN/PENDING）继续保留原号。
- `acknowledge` 仅在终态已展示并落实到编辑状态/导入项/批次后调用，`scope=Optional.of(session)`；重复同值可重试；未终结/不符不调用；交付失败下次仍能经 `pending` 找回，不改变回执。
- 保存期间继续编辑（T17）：保存快照冻结 `seq=8`；用户输入到 `seq=9` 保留内存并标未保存；若草稿暂存策略在保存期间暂停新 put，则回执 OK 后把同一 DraftId 的当前基准改绑为新版（`binding.saved`/新 `linkRevision`/新成员身份），再以 `seq=9` 新快照 `put`；若保存前已有 in-flight `seq=9` put，Core 仅在同一稿第 8 次提交可证明时改绑，否则返回冲突保留输入，A 按回执核对并重新安排暂存，绝不以收到 8 回执清空 9。
- 嵌套绑定：`NovelEdit` 首次导入后按 `Receipt.versions` 中主稿 `Binding.local=draftId` 设置原文 `base=saved`、`source=null`、`name` 保留；按每章 `Binding.local=ChapterDraft.local` 设置各章 `base=Binding.saved`、`original=null`（后续不再提交原区间），下一版即可编辑已有原文；后续保存新建章/变化章同样用 `Binding.local` 更新本地 identity，未变化章节沿用原 `Ref`。`ShotOrder` 保存按 `Binding.local=ShotMember.local` 更新新/副本/变化成员 `AssetId/Ref/versionNumber`，清除对应 `edit`/`copiedFrom`/`newOrCopied`；`Receipt.structureRevision` 若为空则重新 `order` 读取权威 revision。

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

onFormalSaveOk():
  # 同一会话内保留 undo/redo 栈；不将其视作回滚正式版
  # 后续撤销产生更晚 sequence 的草稿与未保存状态，保存会形成新正式版本
clearOnObjectOrProjectChange()  # 切换对象/项目/关闭会话清空；重开不恢复操作栈
```

- 支持命令：文本/字段修改（记录前后值或不可变快照）、章序/分镜序（前后有序本地身份列表）、引用添加/改选/移除（完整槽位/Ref 前后值）、未提交章节或分镜的增/删/复制（本地新 item 增删及原状态）。不纳入 UI 选择/滚动/弹窗/焦点的变化；不把自动暂存/保存请求记入栈。
- TextArea 自带 `Ctrl+Z/Ctrl+Y` 必须由编辑器控件事件过滤器消费并路由到 `EditUndoController`（或禁用原生撤销），避免只撤文本、不撤字段/引用导致不同步；`WorkspaceTab.enabled()` 只在可撤销/重做且非保存中/无冲突时提供 `UNDO/REDO`；`execute` 前再检查 live 状态；无可用操作时禁用菜单与快捷键。
- 撤销后另作修改 `recordLocalChange` 清空 redo；撤销/重做失败保持操作前状态和原因；撤销后的草稿以调整后的最新快照为准（序号递增）；关闭对象/项目或重开不沿用旧操作栈。

#### 3.2.7 处理流程（含接口与失败、恢复分支）

**主流程 F05-P1：TXT 导入与离线分章预览**

```mermaid
sequenceDiagram
    actor U as 作者
    participant TP as TxtImportController
    participant TM as TaskManager
    participant PS as ProjectService/StructureService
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
            TP->>PS: saveNovel(Write(opId, mark, step), NovelEdit)
            alt OK
                PS-->>TP: Receipt(Binding 原文+章版, versions)
                TP->>PS: chapters/detail 读回核对（可选事件驱动）
                TP-->>U: 成功显示名称/创建方式/首版；进入章节编辑
            else CHECK
                PS-->>TP: Problem(matches/differences/evidence)
                TP-->>U: 展示重名/冲突；保留预览/输入；确认或取消
            else UNKNOWN
                PS-->>TP: PENDING
                TP-->>U: 待核对，保留 OpKey/草稿，不重提
            else FAILED
                PS-->>TP: Problem
                TP-->>U: 保留预览与输入，显示原因
            end
        end
    end
```

**主流程 F05-P2：整书章节编辑与提交**

```mermaid
flowchart TD
    O["打开原文当前版：detail + chapters 逐章"] --> E["加载到 NovelEditState（完整快照）"]
    E --> D{"有草稿？"}
    D -->|"有"| R["展示草稿 seq/基准；恢复标未保存 或 丢弃/取消"]
    D -->|"无"| W["等待编辑"]
    R --> W
    W --> C["改名/新增/删除确认/移动/正文校对/引用选择"]
    C --> A["每次编辑 seq++；自动暂存 NovelEdit 草稿"]
    C --> S["点击保存：冻结完整 NovelEdit + Write"]
    S --> CR{"saveNovel 结果"}
    CR -->|"OK"| B["按 Binding.local 改绑原文与章节；刷新版本/顺序；保留保存后新输入"]
    CR -->|"CHECK 版本冲突/重名"| CF["保留本地完整调整与草稿；展示当前版/差异；查看/重定基准或取消重载"]
    CR -->|"UNKNOWN"| U["原 OpKey 待核对；pending/receipt 查回；不清空输入"]
    CR -->|"FAILED"| F["保留顺序/正文/草稿；显示原因；问题消除后新号重试"]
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
    SE->>SC: 保存冻结 AssetEdit + DraftMark + OperationId
    SC->>C: save(Write, AssetEdit(kind=SCRIPT,...))
    C-->>SC: OK Receipt / CHECK / FAILED / UNKNOWN
    SC-->>SE: 应用结果；来源仍为所选具体版，不随原文新版变化
    Note over SE: 跨项目/不存在/自引/成环由 Core 返回 FAILED；展示 cycle，保留脚本内容
```

**主流程 F05-P4：分镜筛选调序（T15/C09）**

```mermaid
sequenceDiagram
    actor U as 作者
    participant SH as ShotEditorController
    participant St as StructureService
    participant Q as AssetQueryService
    participant SC as SaveCoordinator
    participant C as AssetCommandService
    U->>SH: 选择脚本确切版作为筛选
    SH->>St: order(SHOTS)
    SH->>Q: 逐成员 summary(current)+detail(current)
    SH->>St: 再读 order 复核 revision
    alt 读取失败或修订变化
        SH-->>U: 提示重读/取消；不使用旧匹配
    else 同一 revision
        SH->>SH: 算命中槽位；只置换命中项
        U->>SH: 交换甲/丙，保持选中
        SH->>SH: 全序 [甲,乙,丙,丁] → [丙,乙,甲,丁]；非命中位不动
        SH->>SC: saveShots(revision, full members, removed=[], filterScript)
        SC->>St: saveShots(Write(mark))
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

**主流程 F05-P5：复制/安全移除（A14）与未知保存分支**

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
    I --> J["保存 ShotOrder：保留成员完整 + removed"]
    J --> K{"结果"}
    K -->|"OK"| L["新/副本得新身份；被移除仅退出编排，旧版/下游可追溯"]
    K -->|"CHECK STRUCTURE_CONFLICT"| M["保留本地/待移除；重读引用方/结构后重新确认"]
    K -->|"UNKNOWN"| N["原 OpKey 待核对；不重复移除/不误删；待交付后 acknowledge"]
    K -->|"FAILED"| O["保留原稿与待处理修改；原因展示；可重试"]
```

**异常与恢复分支汇总（F05）**

| 场景 | A 的动作 | 保留/禁止 | 下一步 |
| --- | --- | --- | --- |
| 非法 UTF-8/空文件/读取失败 | 停止预览，不调用保存 | 无正式资产；显示转换编码/非空原因 | 重选文件；重试读取 |
| 分章无标题/识别失败 | 回退单章“第一章”可改名 | 原文无丢失，不改源 | 用户确认单章或纠误 |
| 保存 CHECK 重名 | 展示 matches/身份差异；用户确认 | 保留预览/草稿/准备/输入；不自动覆盖 | 新 `OperationId`+`Evidence`；证据变化再 CHECK |
| 版本/结构冲突 | 展示 `differences`/当前稿/差异；不自动合并 | 保留本地完整调整与顺序/草稿；旧版不变 | 查看后重定基准（新号）或取消/重载（先确认）；结构冲突重读后由用户重应用 |
| 确定失败 FAILED | 定位字段/引用/原因 | 保留正文/顺序/引用/草稿 | 修正后新号重试；引用环展示 `cycle` |
| 未知 UNKNOWN/PENDING | 保留原 `OpKey`，禁新号重提 | 保留输入/草稿；不把 PENDING 当失败 | `pending`/`receipt` 核对；终态应用并 acknowledge |
| 保存期间继续输入 | 冻结 seq8；输入 seq9 留内存/草稿队列 | 不用回执清空新输入；改绑新基准后暂存 | 成功后 seq9 仍脏，用户再次保存 |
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
| 关键方法 | `void chooseFile(Path p)`；`CompletionStage<Result<String>> readSource()`（`TaskManager.submit` + `Utf8TxtReader`）；`void applySingleChapterMode()`；`void runAutoSplit()`（`ChapterSplitPlanner.plan`，P1；无标题自动回退单章）；`void adjust(...)`（改名/合并/拆分/移动边界/回退，校验覆盖）；`CompletionStage<Result<Receipt>> confirmImport()`（校验名称非空、proposal 有效；构 `NovelEdit(base=null, source, chapters,...)`；`SaveCoordinator.saveNovel`）；`void cancel()`（取消读取/预览，无保存，无残留） |
| 异常 | 非法 UTF-8/空文件：读取失败显示原因，无 `source` 进入保存；确认名称为空定位；`CHECK` 展示重名/差异；`UNKNOWN` 保留 `DraftMark`/`OpKey` 待核对；取消/关闭不产生资产 |
| 依赖 | `Utf8TxtReader`、`ChapterSplitPlanner`、`StructureService`、`SaveCoordinator`、`TaskManager`、`UiScheduler` |

**2. `Utf8TxtReader` / `ChapterSplitPlanner` / `org.panelweft.editor.service`**

- `Utf8TxtReader`：纯函数式/可测试读取器；方法 `CompletionStage<Result<String>> read(Path path, JobControl control)` 或静态 `ReadResult read(InputStream, JobControl)`；字段/本地 `CharsetDecoder`（REPORT/BOM/blank 检查）、buffer 大小；不依赖 JavaFX，可在单元测试用内存流/临时文件验证；异常转为安全 `Problem`（不暴露原始路径内容）。`read` 可在后台线程调用，通过 `control.report(Progress("读取原文",bytes,total))` 报告进度、检查取消。
- `ChapterSplitPlanner`：无状态/可注入规则集；主要方法 `SplitProposal plan(String source)`、`SplitProposal apply(SplitProposal current, SplitEdit edit)`、`Result<List<ChapterEdit>> toChapterEdits(SplitProposal)`、`boolean validateSpans(SplitProposal)`；内含 `TitleRule`（R1～R3 预编译 `Pattern`）与 `Line`/`TitleMatch` 值对象；不访问服务、不写状态；输入规模/边界/性能见 §3.2.6；纯 Java 可单测。

**3. `NovelEditorController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 已有原文的章节加载、编辑、增删改序、校对、草稿恢复、NovelEdit 提交、绑定改绑与冲突 |
| 主要字段 | `NovelEditState state`；`AssetQueryService queries`；`StructureService structures`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`EditUndoController undo`；`UiScheduler ui`；`boolean disposed`；`Ref displayedBase` |
| 关键方法 | `CompletionStage<Result<Detail>> load(Ref currentNovel)`：`queries.detail(current)` 得 `NovelContent` 与 `name`/`linkRevision`（若 `NovelContent.chapters` 为空或需标题时调用 `structures.chapters(query,current)`，再逐章 `detail(chapter.chapter)` 读取正文，全部完成后进入可编辑；任一章节读取失败显示原因+重试，不用空正文冒充）；`openDraft(DraftId)`；`void addChapter()`（`new DraftId`、base=null、title="新章节"/可改、body=""）；`void renameChapter(int,String)`/`moveChapter(int,to)`/`editBody(int,String)`/`requestRemoveChapter(int)`（确认；原成员记录 removed）；`Result<NovelEdit> buildNovelEdit(long seq)`（按顺序 chapters；已有章带 base 与 local；新章 base=null；`removed` 为所有缺失旧成员；首导带 `original Span` 与 `source`，后续 `base=novelRef, source=null`；备注 blankToNull）；`CompletionStage<Result<Receipt>> save()`（`structures.saveNovel` 经 `SaveCoordinator`）；`void applyBindings(Receipt)`（按 Binding.local 改绑 main/chapter，首导后 `firstImport=false`、`source=null`、`original=null`；重新读 `detail/chapters` 刷新）；`void close()` |
| 异常/约束 | 空标题本地定位；章名重复/重名由 Core CHECK；`VERSION_CONFLICT`/`STRUCTURE_CONFLICT` 保留完整本地调整与草稿，展示当前/差异；不自动合并；`UNKNOWN` 不重提；读取失败保留旧输入；`chapter.body` 纯文本 |
| 依赖 | `AssetQueryService`、`StructureService`、`DraftCoordinator`、`SaveCoordinator`、`EditUndoController` |

**4. `ScriptEditorController` / `org.panelweft.editor.service`**

| 项 | 内容 |
| --- | --- |
| 职责 | 脚本新建/加载/字段与来源和引用编辑/校验/保存/草稿恢复/撤销（P1） |
| 主要字段 | `ScriptEditState state`；`AssetQueryService queries`；`AssetCommandService commands`；`ReferencePickerController picker`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`EditUndoController undo`；`UiScheduler ui`；`boolean disposed` |
| 关键方法 | `CompletionStage<Result<Detail>> load(Ref current)`（`detail` 得 `TextContent`、`effective` 分 `Use.SOURCE` 与其它引用）；`void onFieldChanged(...)`（seq++，暂存）；`void chooseSourceMode()`（picker 选 `Kind.NOVEL` -> `Purpose.SELECT` 版本 -> `chapters(query, novelRef)` -> 整本或章）；`void addReference(Ref, Use, note)`/`changeReference`/`removeReference`；`Result<AssetEdit> validateAndBuild(long seq)`（名称非空；`plot/action/dialogue` 至少一项非空白；来源章节存在；链接完整构造 `Link`，来源 `position="source"`，引用 `position` 稳定；`TextContent(plot,action,dialogue)`）；`CompletionStage<Result<Receipt>> save()`（`commands.save`）；`void applyBindings`；`void close()` |
| 异常 | 空名称/全空正文/无效章本地失败定位；名重 CHECK；版本/结构冲突保留输入；跨项目/不存在/自引/环由 Core 返回 `FAILED` 并展示 `cycle`；来源不随原文新版变化；不自动推断引用 |
| 依赖 | `AssetQueryService`、`AssetCommandService`、`ReferencePickerController`、`DraftCoordinator`、`SaveCoordinator`、`EditUndoController` |

**5. `ShotEditorController` / `ShotFilterMatcher` / `ShotOrderPlanner` / `ShotCopyRemoveController` / `org.panelweft.editor.service`**

| 类 | 职责 | 主要字段与关键方法 |
| --- | --- | --- |
| `ShotEditorController` | 分镜编辑主控制器：加载全序与分镜内容、选择、正文/引用/脚本关联编辑、调序/筛选/复制/移除操作入口、保存与草稿 | 字段：`ShotEditState state`；`StructureService structures`；`AssetQueryService queries`；`AssetCommandService commands`；`DependencyService dependencies`；`DraftCoordinator drafts`；`SaveCoordinator saves`；`EditUndoController undo`；`ShotFilterMatcher matcher`；`ShotOrderPlanner planner`；`ShotCopyRemoveController copyRemove`；`UiScheduler ui`。方法：`CompletionStage<Result<Order>> loadOrder()`；`CompletionStage<Result<Detail>> loadShot(AssetId/Ref)`（按行按需读取选中详情/摘要；列表只摘要，不一次全载全部正文）；`void onFieldChanged(row, field)`（局部更新/edit、seq++、暂存）；`void moveUnfiltered(from,to)`；`void setFilterScript(Ref or null)`（启动 `ShotFilterMatcher.match` 后台作业，回调校验 generation、session、失效标记）；`void permuteFiltered(selected, targetOrdinal)`（调用 planner 置换）；`void requestCopy(row)`；`CompletionStage<Result<Usage>> requestRemove(row)`；`ShotOrder buildSaveOrder(long seq)`（完整 members，含 edits/new/copy/removals；filtered 时仅槽位置换无 edit/移除）；`CompletionStage<Result<Receipt>> save()`（`structures.saveShots`）；`void applyBindings(Receipt)`；`void close()` |
| `ShotFilterMatcher` | 读取每个成员当前版详情并判断是否引用筛选脚本；读取前后复核 order.revision；丢失/变化返回 STALE；不持 UI 状态 | 方法：`CompletionStage<Result<ShotFilterMatch>> match(ShotOrderSnapshot snapshot, Ref filterScript, Query query, JobControl control)`；`boolean hit(Detail d, Ref script)`（`effective` 中存在 `use==SCRIPT && input.equals(script)`）；`void invalidate()`；字段：`AssetQueryService queries`、`StructureService structures`、`UiScheduler ui`（或由控制器回调） |
| `ShotOrderPlanner` | 纯算法：全序移动、筛选槽位置换、构建 `ShotOrder` 成员列表（稳定 local/base，新/副本 edit，移除列表，filterScript） | 方法：`List<ShotRow> moveUnfiltered(List<ShotRow>, int from, int to)`；`List<ShotRow> permuteHitSlots(List<ShotRow>, List<Integer> hitSlots, DraftId selected, int targetHitOrdinal)`；`ShotOrder build(List<ShotRow> rows, long revision, List<Removal> removed, Ref filterScript)`；`validateMembers`（无重复/无缺失/不夹带筛选调序内容修改）；无状态、可单测 |
| `ShotCopyRemoveController` | 复制内容/引用副本与安全移除：`detail` 读取源、`usage` 查询与确认、本地待移除记录、失败保留 | 方法：`CompletionStage<Result<ShotRow>> prepareCopy(AssetId source, Ref sourceCurrent, String name, int insertAfter)`（完整复制 `TextContent`/引用、新 local、`copiedFrom`；不复制源身份）；`CompletionStage<Result<Usage>> queryUsage(AssetId)`；`void confirmRemove(ShotRow, Usage, Runnable onChanged)`；`void rebaseRemovalAfterConflict(...)`（用户重新确认）；字段：`AssetQueryService`、`DependencyService`、`UiScheduler` |

**6. `EditUndoController` / `UndoStack` / `UndoCommand` / `org.panelweft.editor.service`**（P1，参见 F04 类 16）

- 为各类 `EditState` 提供命令实现：`SetFieldCommand`（文本/字段前后值）、`ReorderChaptersCommand`/`ReorderShotsCommand`（前后有序 local/asset 标识）、`ChangeLinkCommand`（槽位前后 Ref/Link）、`InsertItemCommand`/`RemoveItemCommand`/`CopyItemCommand`（未提交章节/分镜增删复制）。`apply/revert(EditState)` 只改内存状态，不改任何正式对象；`undo/redo` 成功后通过 `DraftCoordinator.markNewEdit()` 递增序号并安排暂存。
- 编辑器 `TextArea` 通过事件过滤器消费快捷键并调用 `EditUndoController`；没有可撤销/重做时 `WorkspaceTab.enabled()` 不含相应 `TabAction`；切换对象/项目/重开 `clear()`；正式保存保留栈（保存后撤销产生草稿）。

**7. `PlanStepHandoff` / `org.panelweft.editor.service`**

- 可选集成，不实现计划视图。字段：`UpdatePlanService plans`；`Session session`；`UUID planId`；`UUID stepId`；`Step step`；`Long expectedRevision`；`boolean startedReported`。
- `CompletionStage<Result<Optional<StepContext>>> load(Location target)`：仅当 `target.plan()!=null && target.step()!=null` 时调用 `plans.get(new Query(session,new UUID), planId)`，查找 `stepId`，读取 `state/base/issues/inputs`；计划读取失败/步骤不存在时保留普通编辑（不阻断查看）但 `step` 不用于保存。`Long stepForWrite()`：仅当步骤为可执行（`READY/RUNNING`等由视图/步骤校验）且目标编辑基准与 `StepSpec.base` 一致时返回 `stepId`，否则 `null` 并提示计划上下文失效；保存时传给 `Write.step`。
- 手工开始/失败反馈可选：在用户确认进入执行且步骤为 `READY` 时，可用独立 `OperationId` 调用 `plans.feedback(Write(session, feedbackOp, null, null, null), Feedback(planId, stepId, expectedRevision, Fact.STARTED, null, null, null, null))`；得到 `OK` 后记录 `RUNNING`；失败/冲突只显示，不改变普通编辑。`Fact.FAILED`/`CANCELLED` 仅在用户明确放弃或确定无法继续且满足契约条件时调用；`Fact.SAVED` 不由 A 重复推进（正式保存已带 `Write.step` 在事务内处理，保存成功后最多按契约核对/补齐显示依据）。若组长确定计划视图统一负责步骤事实反馈，A 只传 `Write.step`，可不调用 `feedback`（见 §5 C-A08）。

**8. `EditorTabProvider` / `EditTab` 的 `Location` 解析与视图分发**

| Location 字段 | 解析规则 |
| --- | --- |
| `view=PROJECTS` | 创建 `ProjectsTab`；`session` 可空或当前会话；允许无项目 |
| `view=LIBRARY, session!=null` | 创建 `LibraryTab`；`asset/exact` 可作为初始选中/置顶详情；无 asset 显示当前项目列表；不接受无会话 |
| `view=EDIT, session!=null` | 必须 `asset`、`draft`、`exact` 至少一项非空；`asset` 非空时读 `summary`+`detail(current)`（`exact` 若非当前则只读详情提示，不自动换当前）；`draft` 非空时优先经 `DraftService.read` 恢复或新稿意图；`plan/step` 交给 `PlanStepHandoff`；初始加载期间显示加载/失败重试，不创建空实体的假保存 |
| 不支持的字段组合 | 抛参数错误给工作台转为失败；不静默忽略、不自动跨项目定位 |

**主要方法表（F05 关键类）**

| 类.方法 | 输入 | 返回/异常 | 协作对象 |
| --- | --- | --- | --- |
| `TxtImportController.confirmImport()` | 已读取 `source`、合法 proposal/name | `CompletionStage<Result<Receipt>>`；本地失败 immediate FAILED | `SaveCoordinator`→`StructureService.saveNovel` |
| `ChapterSplitPlanner.plan(String)` | 去 BOM UTF-16 `source` | `SplitProposal`；内部规则异常回退单章；不抛业务异常 | 无 |
| `NovelEditorController.buildNovelEdit(long)` | 当前 `NovelEditState` + 冻结序号 | `Result<NovelEdit>` 或本地 `Problem` | `AssetQueryService`（章节验证已在加载/修改时） |
| `NovelEditorController.applyBindings(Receipt)` | 保存 OK 回执 | 更新 state/bases/local 绑定；不抛 | `DraftCoordinator` |
| `ScriptEditorController.validateAndBuild(long)` | 当前脚本字段/来源/引用 | `Result<AssetEdit>`；名称/正文/章节/引用无效返回本地 Problem | `ReferencePicker`、`StructureService` |
| `ShotFilterMatcher.match(ShotOrderSnapshot, Ref, Query, JobControl)` | 快照、筛选版、查询上下文 | `CompletionStage<Result<ShotFilterMatch>>`；STALE 表示重读 | `StructureService.order`、`AssetQueryService.summary/detail` |
| `ShotOrderPlanner.permuteHitSlots(...)` | 行列表、命中槽位、选中、目标命中序位 | 新行列表（非命中位不变）；无副作用 | `UndoCommand` 记录前后 |
| `ShotEditorController.save()` | 当前本地完整序/编辑/移除 | `CompletionStage<Result<Receipt>>` | `StructureService.saveShots`、`SaveCoordinator` |
| `ShotCopyRemoveController.prepareCopy(...)` | 源当前 Ref、新名、插入位 | `CompletionStage<Result<ShotRow>>`；读取失败保留原编排 | `AssetQueryService.detail` |
| `ShotCopyRemoveController.queryUsage(AssetId)` | 待移除资产 | `CompletionStage<Result<Usage>>`；FAILED/UNKNOWN 停止移除 | `DependencyService.usage` |
| `EditUndoController.undo()/redo()` | 无 | `CompletionStage<Result<Unit>>`；无栈/应用失败显示原因 | `DraftCoordinator` |
| `DraftCoordinator.putNow(DraftMark, Edit)` | 冻结快照 | `CompletionStage<Result<DraftHead>>`；迟到结果由回调丢弃 | `DraftService.put` |
| `PendingRecoveryCoordinator.scan()` | 标签激活/重开 | `CompletionStage<Result<List<PendingOperation>>>`；查无记录不判失败 | `ProjectService.pending` |

#### 3.2.9 应说明的问题与限制

1. **原文无损与区间**：`NovelEdit.source` 保留首次确认的完整去 BOM UTF-8 文本（严格解码后的 Java String，保留所有换行/空白）；所有 `ChapterEdit.original` 区间以 UTF-16 下标表示，左闭右开，首尾相接覆盖 `[0, source.length())`，不切 CRLF/代理对。标题行保留在 `source` 中，`body` 默认分离标题行，`Span` 记录原范围；Core 只验证覆盖、结构与归属，不执行识别。若组长要求 `body` 必须与 `span` 原文逐字一致，需要按契约确认（§5 C-A04）；当前设计满足“原文不丢、可回读、覆盖连续”。
2. **单章 P0 优先**：整篇单章不依赖规则；默认名“第一章”可改；离线自动分章仅在 P1 且完全本地规则，无 AI、无外部请求、无新工作流；识别失败/无标题回单章，不弹错阻断导入；`A02` 不新增资产类型或服务。
3. **“分镜正文可单独暂存”与统一草稿**：本设计对一次分镜编辑会话使用单一稳定 `DraftId`，每次暂存保存完整 `ShotOrder`（`DraftHead.base` 为空，编排依据在 `ShotOrder.revision/members.base/filterScript` 中；成员 `edit` 携带正文/引用），正式保存同为 `ShotOrder`；A 不另外建“脚本内分镜顺序表”或第二套分镜草稿。该选择与契约 §4.3 的 `DraftService.put(Edit)`、`ShotOrder` 可暂存及“对嵌套新分镜按 `Binding.local` 改绑”一致；但 Core 对 `ShotOrder` 草稿 `base=null` 与成员草稿绑定的具体实现需在首次联调确认（§5 C-A02）。
4. **筛选调序完整提交**：`ShotOrder.members` 始终是项目完整序列，非命中项逐项不动；`filterScript` 为确切脚本版；`removed` 在筛选调序必空，不夹带内容修改/复制/新增。`Order.revision` 同时保护完整编排与脚本筛选依据；成员、顺序、当前分镜版或核实脚本归属变化（含不增版的 `correct`）必须重读，不能只查当前版号。Core 返回 `CHECK/STRUCTURE_CONFLICT` 时整单不写，A 保留本地提议顺序与选中，展示差异并让用户决定重读后重应用或取消。
5. **复制与移除**：副本仅复制具体内容与引用版本（`Detail.effective` 中的具体 Ref），不把 `copiedFrom` 当制作引用；副本正式身份由 Core 分配；移除只退出当前编排，不删资产/历史/下游；必须先 `usage` 查询，查询失败或 UNKNOWN 停止，确认后记录 `Removal.usageRevision`；写前 Core 复验。撤销重做可回退未提交的复制/移除，正式保存后撤销只改草稿/新编辑，不回滚正式版。
6. **撤销范围**：P1 限定当前编辑会话，文本字段/章序/分镜序/引用与未提交增删复制；不提供跨对象/跨项目/重开恢复；不纳入正式保存、停用、归档、导出、引用复核决定。保存后保留栈，后续撤销产生较新序号草稿；切换对象/关闭清空。P1 如需裁剪必须组长审批留痕，保留全部 P0。
7. **章节/来源版本**：脚本来源必须指定具体原文版或章节版并保留 `sourceNovel` 与 0 起 `chapterIndex`；原文升级不改旧脚本来源；章节不存在于指定版时本地阻止。A 不设计 Core 的版本环检测/更正/历史视图；引用自引/成环/非法由 Core 返回 `Problem.cycle`，A 展示不改写。
8. **限制与不能解决的风险**：长篇 `TextArea` 性能、自动暂存间隔、保存/暂存并发时序、Core `ShotOrder` 草稿语义、`DraftService.list(null asset)` 约定、章节 `body`/`span` 关系、pending/ack 交付责任分工需联调/实测确认（§5、`verification-and-plan.md`）。A 不能替代 Core 做资源回收、版本恢复或事务恢复协调；遇到 Core UNKNOWN 只核对原操作，不自行判定失败或重发。

#### 3.2.10 界面设计与说明

所有界面均在工作台 `EDIT` 标签页内，按 `Location`/kind 显示对应面板；不新建主窗口，不复制全局菜单；保存/撤销/重做通过工作台 `WorkspaceTab.enabled/execute` 暴露。所有状态文字化。

**F05-UI1 原文导入预览（`NovelImportPane`，P0/P1 共用）**

```text
导入小说原文
文件：[选择 TXT…] 文件名/大小/读取进度：已读 2.3 MB / 5.0 MB [取消读取]
原文名称* [长夜将明           ] 来源备注 [可选] 变更说明 [可选]
方式：(•) 整篇作为一章（P0）  ( ) 识别独立标题分章（P1，本地规则）
状态：读取中… / 读取失败：非 UTF-8，请转换编码后重选 / 原文为空 / 读取完成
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
[继续编辑 / 有更早草稿 seq 7：恢复并继续编辑 / 丢弃草稿]（有草稿时提示）
┌─ 章节列表（顺序即保存顺序） ────────┬─ 选中章：第二章 旧站 编辑 ─────────────────────┐
│ 1 第一章 初雪        [↑][↓][改名][移除]│ 标题* [第二章 旧站          ]                │
│ 2 第二章 旧站 *未保存 [↑][↓][改名][移除]│ 版本：v2 / 原文组合 v2                       │
│ 3 第三章 归途        …                │ 正文（纯文本，保留换行）                     │
│ [新增章节]                           │ ┌───────────────────────────────────────┐   │
│                                      │ │ ……可编辑正文 TextArea……                 │   │
│                                      │ └───────────────────────────────────────┘   │
└──────────────────────────────────────┴──────────────────────────────────────────────┘
底部：来源/创建方式：外部导入 v1      [保存] [撤销] [重做]（P1）
状态条：保存中… / 保存失败：原因 [重试] / 冲突：当前已更新 [查看当前稿] [重定基准…] [取消保存]
冲突差异浮层：本地基准 v1 vs 现行 v2（列出 changed 版本/章）；重载并放弃本地修改需二次确认
```

行为：章节列表按本地保存顺序排列，移动保持选中并预览新顺序，取消移动恢复原序；标题空定位字段，删除/移除先确认（取消不改）；正文 `TextArea` 纯文本，不把标题当正文；XML/脚本字样纯文本显示；保存期间可继续编辑但快照冻结，新输入仍标未保存；草稿恢复显示 seq/基准，恢复后标未保存，基准不同提示对照；读取失败显示重试不清空已有编辑；冲突保留完整本地调整/顺序，重定基准或重载需确认；首导成功后 `source` 保留但后续编辑只提交章节修订，不把脚本写回原文。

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
分镜：当前原文/脚本项目  顺序修订 r12  状态：未保存（草稿已暂存 seq 9）
筛选脚本：[《第一话 初到》v2 ▼] [应用筛选] [清除筛选]  命中 2 / 共 4 格  依据复核中…/已失效请重读
┌─ 分镜顺序（选中保持） ────────────────┬─ 选中：2 检票（P-12…） 正文/引用 ────────────────┐
│ ☐ 1 进站（P-11…） 已保存              │ 名称* [检票                  ]                   │
│ ☑ 2 检票（P-12…） *未保存  待补充     │ 画面描述 [....................................]    │
│ ☐ 3 上车（P-13…） 已保存              │ 动作     [....................................]    │
│ (*) 4 候车（P-14…） 新副本*未保存     │ 对白     [....................................]    │
│  [上移] [下移] [复制] [移除…] [添加到末尾]│ 关联脚本版本：[《第一话》v2] [清除] [选版本…]     │
│                                      │ 引用：角色 小安 v1（历史版，可选合法） [改选][移除*] │
│                                      │      [添加引用…]                                │
└──────────────────────────────────────┴────────────────────────────────────────────────┘
筛选中：命中槽位以文字标“命中”，[上移/下移] 只在命中槽位间置换；未命中不得移动
底部：[保存] [撤销] [重做]（P1） / 保存中… / 结构冲突：顺序或脚本归属已变 [重读并查看] [取消本地调序]
移除确认浮层：分镜“进站”仍被以下成稿使用：画格 甲 v1（位置…）/ 页面 乙 v1（上格）  [取消] [确认仅移出当前编排]
```

行为：行号按当前本地顺序连续显示（1 起，仅显示，不替代身份）；选中保持；空白正文显示“待补充”而非虚构内容；筛选读取详情期间显示“正在核对 N 个分镜…”、可取消；筛选只置换命中槽位，非命中项不动；筛选依据变化/`ORDER_CHANGED`/`CURRENT_CHANGED`/`LINKS_CHANGED` 重读并作废旧匹配，不自动提交；调序、正文、引用、复制、移除都进入本地状态并自动暂存，保存失败保留全部；复制弹窗确认副本名称/插入位置，保存前只显示“新副本*”；移除先显示查询中，查询失败停止不删，确认后列引用方并只移出当前编排，旧版/页面不变；结构冲突保留本地完整顺序/选中并展示差异，用户选择重读后重应用或取消；保存成功后选中保持（副本绑定后选中副本）、连续编号，新输入仍标未保存。

**F05-UI5 草稿恢复、冲突与离开确认（共用子页/覆盖层）**

```text
[草稿恢复]  发现“检票”草稿（seq 8，起始版本 v1；当前正式版已为 v2）
             内容预览/摘要（只读）     [恢复并继续编辑（仍标未保存）] [丢弃草稿] [取消]
             草稿读取失败：原因 [重试]（不影响查看当前正式版）

[版本冲突]  保存未完成：当前稿已更新，本次未覆盖。本地基准 v1 / 现行 v2
             差异：…（版本、引用、章节列表）   [查看当前稿（只读）] [重定基准后继续…] [取消保存]
             重新加载当前稿将丢弃本地修改，确认？ [取消] [确认重新加载]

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
| `OK` | 读取 `value`，复核 `Session`/tag/请求号；落实到界面/对象；必要时 `acknowledge` | 继续正常流程/按需重读 | 把旧快照当当前；忽略回执变更 |
| `CHECK` | `value==null`，读取 `problem`；按 code 展示 `matches/differences/cycle/evidence`；保留本地输入/草稿/准备 | `DUPLICATE_NAME` 新 `OperationId`+原 `Evidence` 确认；版本/结构冲突查看差异后重定基准（新号）或取消/重载；证据变化重新 CHECK | 自动当失败丢弃输入；用 Evidence 绕过版本/结构冲突；用旧依据覆盖 |
| `FAILED` | 显示安全原因/定位；按 code 保留/清理资源；明确未生效才允许新尝试 | 问题消除后新号重试；`SESSION_INVALID` 重选项目；字段错误修正 | 把失败当未发生而静默重试；泄露堆栈/正文/路径 |
| `UNKNOWN` | `problem.code==PENDING`；保留原 `OpKey`、结果待核对状态、输入与必要准备；不丢弃未决保护 | `pending`/`receipt` 核对原结果；终态落实后 `acknowledge`；证据不足保持待查 | 新 `OperationId` 重提；当失败清除/重建；释放占用导致误删；反复自动推理 |

**强制核对项落实位置**

| 契约 §4.1 项 | A 的落实位置/行为 |
| --- | --- |
| 1. 区分四态；CHECK 展示差异并重新确认；确定失败才新操作；UNKNOWN 原 OpKey 核对 | §4.1、F04/F05 四态表、`SaveCoordinator`、`ImageImportController.verifyItem`、`PendingRecoveryCoordinator` |
| 2. 项目切换/重开核对 Session、`Query.request`、待交付操作、编辑状态；旧会话结果丢弃 | `RequestToken`/generation + `PendingRecoveryCoordinator` + `UiScheduler` 复核 `session`；`ProjectEntryController.open` 不预清旧状态；离开保护 §4.4 |
| 3. 用 Ref 定位具体版；当前版/历史版/版本总数/显示序位独立；停用/失效/变化按 Core 结果不自行判定清空 | `AssetBrowserController`、`ReferencePickerController`、`VersionInfo`/`Detail` 展示、§3.1.9 第 5/6 条；`ASSET_STATE_CHANGED`/`VERSIONS` 事件重读 |
| 4. 同图不同准备用 `PreparationId`；持有预览/草稿等保护按契约释放，不删原件 | `ImageImportController`（每项独立准备/释放）、`HandEditController`（草稿保护与准备）、`PreviewLoader`（handle try-with-resources，close/异常释放） |
| 5. 编辑/暂存/保存按 DraftId 与编辑次序核对；保存后新输入保留，不以收到回执清空更新内容 | `DraftCoordinator`/`DraftState`、`SaveCoordinator`、§3.2.6 算法；收到 OK 仅应用冻结 `submittedSeq` 的绑定 |
| 6. 提交后事件驱动按需重读；正确订阅/注销；重放/失败不重复业务动作 | `EditorEventRouter`（订阅指定 session topics、去重、`deactivate`/`close` 注销）；事件仅刷新不写；自身成功靠回执，不靠事件触发二次提交 |

**异常代码到 A 的处理表（§4.7）**

| Code | A 的处理（按场景） |
| --- | --- |
| `SESSION_INVALID` | 丢弃旧会话回调；停止该标签新请求；通知工作台关闭/重选项目；保留内存输入直到离开流程处理（不写入新项目） |
| `FORBIDDEN` | 显示无权/只读原因；禁用相应写入口但保留浏览；不绕过 Core 锁 |
| `INVALID_ARGUMENT` | 定位本地字段/参数/资源；保留当前输入；修正后重试 |
| `STALE_QUERY` | 丢弃旧页/旧列表，保留条件，用新请求号从头读（并保留失败提示） |
| `DUPLICATE_NAME`（CHECK） | 展示 `matches` 的同名对象/ID/当前版；可取消；确认用新 `OperationId`+`Evidence`；内容变化重新校验 |
| `ASSET_MISSING`/`VERSION_MISSING` | 指出资产/版本已缺失，重新选择/刷新；不自动用当前版替换 |
| `RESOURCE_UNREADABLE` | 预览占位+原因+重试；`inspect` 报告事实；阻止无效新关联/导出（B）；保留已有字段/引用 |
| `RESOURCE_BUSY` | 准备/占用仍被在途/未决保护；显示原因，暂不释放/不清理，待原操作终结/核对；不误删 |
| `VERSION_CONFLICT`（CHECK） | 展示 `differences`（seen/current）；保留本地内容/草稿/准备；查看当前稿；确认重定基准（新号）或取消/确认放弃后重载；不自动合并 |
| `STRUCTURE_CONFLICT`（CHECK） | 分镜/原文/页序结构冲突：整单未写；保留本地完整顺序/选择；展示现行结构；重读后重应用或取消；不自动提交旧 revision |
| `ILLEGAL_REFERENCE`/`REFERENCE_CYCLE` | 定位引用/字段；展示 `cycle` 路径（如返回）并保留本地内容；用户改选/移除后新号重试；不执行非法变更 |
| `WAIT_CYCLE` | A 仅在可选计划步骤上下文显示等待环（计划视图主责）；不建计划/不执行 |
| `OPERATION_MISMATCH` | 不改原回执；停止复用同号异内容；提示核对用户意图，生成新操作号前先确认 |
| `PENDING`（UNKNOWN） | 保留原 OpKey/输入/准备；显示“待核对”；只查 `pending`/`receipt`；不重提 |
| `CANCELLED` | 读取任务/读取已安全取消；保留已完成成功项；不把取消成功当已提交；不撤销其他成果 |
| `STATE_CONFLICT` | 读最新状态/阻止不合法当前操作；例如重复确认状态/条件不允许；保留输入 |
| `PERSISTENCE_ERROR`/`INTERNAL` | 确定失败才报失败；保留最后可靠状态/诊断号；结果不明按 UNKNOWN 核对；不展示堆栈/敏感信息 |

### 4.2 草稿、自动暂存与资源生命周期

- 每个编辑对象新会话生成稳定 `DraftId`，`sequence` 从 0 起，文本/字段/引用/顺序/增删/撤销/重做每次有效变化递增；自动暂存与正式保存都以 `DraftMark(draftId, sequence)` 冻结完整 `Edit` 快照。新建对象首次暂存或保存前即生成 `DraftId`，不依赖名称。
- 自动暂存默认策略：停顿 800 ms 防抖、连续输入最长 5 s 必须触发一次（可配置，待实测）；同一 `DraftId` 同时最多一个在途 `put`，新编辑排队最新快照；正式保存期间暂停新 `put`（已有在途请求按其回执处理），保存终态后按新基准改绑并立即暂存最新输入。
- 恢复：打开对象/项目激活经 `DraftService.list/read` 找最近成功草稿；恢复后 `dirty=true`、保存状态“未保存（已恢复草稿）”，不自动正式保存；基准变化提示对照，不以当前版静默替换；草稿读取失败不阻塞正式版打开；丢弃草稿只在用户明确确认后按 `through` 执行，迟到 `put` 不复活。
- 清理边界：正式保存由 Core 在同事务推进已处理次序、清除已覆盖稿；A 不自行调用 `discard` 清理新输入；用户放弃经 `discardConfirmed` 只丢弃所确认的 `DraftMark`，有新编辑则拒绝旧放弃。关闭标签/切换项目不触发保存；`close()` 释放定时器/订阅/预览句柄，草稿与未消费准备按 Core 保护和离开流程处置。
- 资源/图片句柄：每个 `PreparedImage` 独立 `PreparationId`；A 保留准备直到成功消费或用户明确取消/放弃后调用 `release`；`release` 合法重复/消费后返回 DONE，跨会话拒绝，提交中/UNKNOWN 返回 `RESOURCE_BUSY` 时不强行释放。图片读取通过 `acquire` 获得单次 `ImageHandle`，`try-with-resources` 关闭流和句柄，关闭/异常均释放；不保留流给其他线程或跨请求；预览失败调 `inspect` 报告资源号，不把缓存当作原件可用。`PreviewLoader.close()` 关闭所有活动句柄并取消加载，延迟响应核对 session/generation 后丢弃。

### 4.3 线程、异步回调与过期响应

```mermaid
flowchart LR
    FX["JavaFX Application Thread<br/>输入/状态机 UI/节点更新"] -->|"调用返回 CompletionStage"| SVC["Core / TaskManager 异步执行"]
    SVC -->|"回调任意线程"| UI["UiScheduler.run（Platform.runLater）"]
    UI -->|"核对 session/request/generation/标签存活"| FX
    FX -->|"submit 长任务"| TM["TaskManager（I/O/准备/读取/筛选读取）"]
    TM -->|"JobControl.report/cancel"| FX
```

- 所有 JavaFX 节点构造、属性读写、`ListView/TableView` 更新、`TextArea` 读写、`DialogPane` 显示只在 JavaFX Application Thread；控制器业务规则/纯算法（`ChapterSplitPlanner`、`ShotOrderPlanner`、`Utf8TxtReader` 解码核心）可在测试线程/后台执行，结果不可变后再回 FX。
- 所有 `CompletionStage` 回调、`TaskManager.Job.completion`、`EventBus` 回调先进入 `UiScheduler.run`（生产 `Platform.runLater`，测试可手动队列/同步），再复核 `标签未关闭 && location.session() == currentSession && request/generation 未变`；不满足则直接丢弃（不弹错、不改当前视图），必要时关闭已取得句柄/释放准备。
- 不阻塞 FX 线程等待 `get()/join()`；不自行创建线程池。长耗时操作（TXT 读取、批量 prepare/import、筛选全量详情读取、图片字节读取、保存异步）通过 `TaskManager.submit` 或 Core 返回的 `CompletionStage` 执行；`JobControl.report` 的 `Progress.stage` 只描述当前阶段，总量不明 `total=null`，不虚报百分比；`cancellationRequested` 在工作循环/文件间/等待段间检查；关键写先完成或交给 Core 决定，不能强杀。
- 每个视图/查询持有 `RequestToken`/generation：条件变化、刷新、选择变更、项目切换、标签关闭都递增；回调只对最新 token 生效；`Query.request` 每次新查询生成 UUID，翻页沿用；事件刷新不覆盖有脏编辑的输入，只标记“外部有更新”/提供查看。
- 关闭/取消：`WorkspaceTab.close()` 幂等，顺序：置 disposed→取消本地可取消作业/定时器→关闭 EventBus 订阅→释放预览句柄/缓存→清空 UI 控制器引用；不调用 `save`/`discard`/`publish`；迟到的 Core 结果因 disposed/session 不符被丢弃（正式结果仍可由 `pending/receipt` 在重开找到）。
- 切换项目：工作台先暂停原会话普通接单并收集所有标签离开选择；A 标签 `requestLeave` 处理草稿/批量/预览并停稳本地作业，成功交接后旧标签/订阅关闭；旧会话事件/回调不得应用到新项目（即使切回同一项目，新 `SessionId` 仍区分）。

### 4.4 会话切换、离开保护、事件与重开

**离开保护流程（`WorkspaceTab.requestLeave` / `discardConfirmed`）**

1. 标签若有关键未决（保存 `SUBMITTING`/`AWAITING_VERIFY`、导入项 UNKNOWN、手修 UNKNOWN、草稿丢弃/读取未完成）：
   - 不得以旧答复关闭；显示待核对原因与 `[核对]`；`requestLeave` 返回 `Result<Leave.CANCEL>`（或保留页）；用户核对至终态/确定失败后才进入普通离开；
   - 本地可取消作业（TXT 读取/预览/无提交的批量准备）可取消并标未开始；已提交的批量操作保留其成功项与 UNKNOWN 原号，停止等待需用户知情并确认（原操作由 Core pending 保留，重开核对）。
2. 无脏编辑、无可取消未完成项：`requestLeave` 返回 `OK Leave.CLEAN`。
3. 有脏编辑：在标签内容区展示三选一保存/放弃/取消：
   - 取消：返回 `OK Leave.CANCEL`，内容不变；
   - 保存：返回 `OK Leave.SAVE`（由工作台/调用方执行 `TabAction.SAVE`）；保存成功后再查 `dirty()`，若保存期间有新输入（dirty 仍 true）再次询问；保存失败/CHECK/UNKNOWN 留在当前编辑，不关闭；
   - 放弃：二次确认（`Workbench.confirm` 或等效内嵌确认）；确认时记录 `LeaveConsent(draftId, currentSequence, DISCARD)` 并返回 `OK Leave.DISCARD`；工作台随后调用 `discardConfirmed()`：若当前 `sequence != consent.sequence` 或状态已变化，拒绝（`FAILED/STATE_CONFLICT`）并保留新内容/新草稿，不关闭；若一致，调用 `DraftService.discard(session, DraftMark(draftId, consentSequence))`；仅 `OK` 后清空本地编辑状态并释放未消费准备，失败/UNKNOWN 保留输入与草稿，不关闭。
4. 无脏编辑但项目页有创建/打开 `UNKNOWN`：`ProjectsTab.requestLeave` 返回 `CANCEL` 并显示核对入口；不把未核对初始化当已完成切换。
5. 关闭单页由工作台调用 `requestLeave` 收集选择，不通过 `close()` 触发保存；项目切换由 app 通过 `ProjectService.open` 内部回调 `Workbench.prepareLeave` 收集所有标签选择并控制交接时序；A 的控制器不递归调用 `ProjectService.open`。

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
        alt 外层 OK 且内层 OK/FAILED 终态
            A->>A: 应用到对应导入项/编辑草稿/页面提示（一次）
            A->>P: acknowledge(Optional.of(session), key, seen)
        else 外层失败/内层 UNKNOWN
            A->>A: 保留待核对；不重提新号；不释放占用
        end
    end
```

- `PendingOperation` 无内存标签时：`IMPORT_IMAGE` 在 `ProjectsTab/LibraryTab` 待核对面板列批号、资源、提交标记，核对成功后刷新搜索/显示资产；有未保存新稿（`submitted.draft`）时可按 `Location(EDIT, session, asset=op.asset, draft=op.submitted.draft)` 打开恢复/核对；已有资产可按 `asset` 定位；`CREATE_PROJECT` 由 `ProjectsTab` 用 `creation(OpKey)` 和 `pending(Optional.empty())` 在无会话时核对。
- 交付后再 `acknowledge`；`acknowledge` 失败不改变原回执/不触发重写，下次重开仍可查；`UNKNOWN`/证据不足绝不 `acknowledge`。

### 4.5 UI 生命周期、标签与工作台贡献

- 注册键固定：导航 `asset-editor.projects`、`asset-editor.library`；工具面板 `asset-editor.project-tools`、`asset-editor.library-tools`；`TabProvider` `views()={PROJECTS,LIBRARY,EDIT}`。所有键非空唯一；实际注册由 app 在创建主窗口前一次性完成；重复/失败不部分安装。
- `ProjectsTab`/`LibraryTab`/`EditTab` 都实现 `WorkspaceTab`：`content()` 返回根节点（仅 FX 线程构造）；`activate(Location)` 校验定位（若目标与当前标签不一致按工具面板/选择更新，不重置未保存内容；历史版定位按只读显示）；`deactivate()` 暂停刷新/关闭临时面板但保留编辑内容与自动暂存责任；`dirty()`/`enabled()` 实时从模型读取；`execute(SAVE/UNDO/REDO)` 先复核 enabled 再执行，重复点击复用进行中 future，结果回到 FX 线程更新；`requestLeave`/`discardConfirmed` 按 §4.4；`close()` 幂等释放订阅、活动预览句柄、定时器、本地作业等待与控制器引用，不触发保存。
- 工具面板 `supports(Location)` 只对自身视图 true；内容只展示操作入口/大纲/筛选，不持有跨标签全局状态；面板失活由工作台 `PaneHandle.close()` 释放。
- 可理解性：状态栏/列表/详情用文字显示“未保存/草稿已暂存 seq/保存中/冲突/失败/待核对/已保存/只读/停用/失效/无匹配/加载失败”；颜色仅辅助；错误消息含可读原因/可重试入口（不暴露内部堆栈）；不使用模态阻塞 FX 线程等待，所有确认回调在 FX 线程继续。

### 4.6 跨模块调用边界与计划步骤交接

- A→Core：所有正式查询/写通过 `core-api` 接口与 DTO；A 不读/写 Core 表或项目资源文件；不构造 `CoreParticipant`；不调用 B/GenerationPort；不通过工作台服务表查找服务，全部构造器注入。
- A→工作台：只实现 `NavigationContribution`/`ToolPaneProvider`/`TabProvider`/`WorkspaceTab` 并提供 `Location`；项目/设置等由组长外壳管理；导出/生成/核心版本视图入口不属 A；从 Core 复核视图定位到 A 编辑页时，A 按 `Location(EDIT, session, asset/exact, linkPosition?)` 定位到对应字段/引用区域（如 `linkPosition` 非空则高亮对应引用槽位；不存在的 `linkPosition` 显示原因不自动换版），不清空当前标签未保存内容。
- 计划步骤：只有 `Location.plan/step` 存在时 `PlanStepHandoff` 读取计划/步骤；普通编辑不受影响。保存时若步骤上下文有效，`Write.step=stepId`；A 不创建/修改计划、不擅自推进其他步骤、不把 `feedback(SAVED)` 重复调用；`Write.step` 失效/计划版本变化时 Core 返回结果，A 保留输入并提示重读计划/定位；详细权限仍由组长计划视图控制（§5 C-A08）。
- 跨模块数据归属：A 只把正式结果交 Core 保存；B 读取 A 保存的原文/设定/脚本/分镜版本由 Core 查询，A 不直接调用 B；A 不设计页面/导出/候选。A 的成功事件由 Core 在事务提交后发布；A 不自行 `publish` 正式写入事件；事件订阅失败不撤销提交。

### 4.7 错误处理与日志脱敏

- 统一错误处理：`Problem.code -> 文案/定位/允许动作` 映射（见 §4.1 表）；`Problem.diagnostic` 以文字显示给维护者，可复制/记录；`matches/differences/cycle/waiting/evidence` 原样展示但不改写 DTO；不把异常 `toString/stackTrace` 直接展示；日志只记录模块、操作类型、脱敏诊断号、对象 ID/版本号、阶段、结果归类；不记录完整正文、原图/图像字节、路径敏感段、凭据（A 不接触凭据）、原始服务报文或未脱敏堆栈。
- 本地校验与 Core 权威校验：名称去首尾空白非空、章节标题非空、脚本至少一项内容、来源章节存在性、选择引用可用性等本地尽早提示；最终重名、引用归属/自环/环、版本/结构冲突、资源可读性仍以 Core 返回为准，A 不把本地判断当永久结论或绕过 Core。
- 可重试性：`Result` 未带统一 retryable 字段；A 按 §4.1 映射：明确 `FAILED` 且问题可修正才允许用户点击重试（新号除非原操作原样核对）；`CHECK` 需用户选择；`UNKNOWN` 只能核对不能重提；取消/重复操作按输入上下文禁用按钮。没有静默自动重试写命令。

---

## 5. 待确认事项与设计变更记录

### 5.1 待组长确认事项（不阻塞公契约设计，编码联调前需确认）

| 编号 | 关联契约/SRS | 具体问题 | 当前设计假设/影响 | 建议处理 |
| --- | --- | --- | --- | --- |
| C-A01 | 契约 §4.3；PI-13/14；DraftService.list(Window, AssetId) | “不指定 asset 时含未建稿”在签名中如何传参？是 `asset == null` 还是另有约定？ | 假设传 `null` 表示不指定 asset（含未建稿）。若 Core 拒绝 null，A 无法列出未建新稿草稿，需要新增/约定查询方式（涉及公共签名需组长评审） | 组长在 Core DraftService 实现/接口说明中明确 `null` 语义，并补入 test-support |
| C-A02 | 契约 §4.3；PI-13/14/11；DraftHead | 分镜编辑器统一以完整 `ShotOrder` 作为 `Edit` 暂存时，`DraftHead.base` 是否允许为空、Core 是否按 `ShotMember.local`/`Binding.local` 处理成员草稿与改绑？ | 设计采用单 `DraftId` + `ShotOrder` 草稿（`base=null`，依据在 `ShotOrder.revision/members.base/filterScript`）。若 Core 要求已有成员内容修改必须单独用 `AssetEdit` 草稿（`DraftHead.base=shotRef`）并分别 `put`，A 需调整 `DraftCoordinator` 为每个成员草稿协调（工作量和时序变化） | 组长确认 `ShotOrder` 草稿支持与成员 `Binding.local` 语义，建议纳入契约 §4.3 示例/Core 验收 |
| C-A03 | 契约 §4.2；SRS-A02/A03；N06 | “非空原文”是否拒绝仅由空白/BOM 组成的 TXT？去 BOM 后含 NUL 等控制字符是否允许？ | 假设去 BOM 后 `source.isBlank()` 拒绝；保留其他字符（纯文本显示），不执行内容；只做严格 UTF-8 解码和 NUL/控制字符是否拒收需确认 | 组长/测试确认“非空”口径；若需拒绝控制字符，补充到输入校验（不影响接口） |
| C-A04 | 契约 §4.2；PI-07/10 | 首导 `ChapterEdit.original Span` 覆盖的原文区间与 `ChapterEdit.body` 的期望关系：`body` 是否必须等于 span 对应源文（含标题行）、还是可分离标题行？序言并入首章时 span 从 0 起，body 是否包含序言及换行？ | 设计：`source` 原样保留标题行与所有文字；span 连续覆盖全部源文；默认 `body` 分离标题行，首章 `body` 包含首标题前序言文字及换行；提供可选独立序言章使序言成为单独 `ChapterEdit`（span=[0,首标题起点)）。需确认 Core 是否校验 body 与 span 文本一致性；若要求 body 等于 span 原文，需调整预览分离逻辑（不改契约）并更新六个分章验收断言 | 组长在 Core saveNovel 校验口径中明确，并补充 A02-P1 回读样例 |
| C-A05 | 契约 §8.3；PI-09/14/01 | 正常直接返回的终态结果（非重开从 `pending` 发现）由谁调用 `ProjectService.acknowledge`？A 是否需对每个正式操作在应用到界面后调用？`CHECK` 是否可作为 `seen` 确认交付？ | 设计：`SaveCoordinator`/`ImageImportController` 在所有终态 Applied 后调用 `acknowledge(scope,key,status)`（含 OK/CHECK/FAILED；UNKNOWN 不调用），失败不改变结果。需确保没有额外持久化/重复交付问题，尤其是 CHECK 后用户继续确认的新操作 | 组长确认工作台/app 是否统一代行；若统一代行，A 移除重复调用避免竞态 |
| C-A06 | 契约 §4.1；PI-05/12 | `AssetEdit.preparation` 在已暂存草稿后的保存：A 若仍持有 live `preparation` 并再次传入是否合法（即使草稿已建立保护）？`AssetEdit` 无 `formatSeen`，手修扩展名不符的确认是否只需 UI 展示、无需 Core 标志？ | 设计：live 准备可继续传入（未消费原键重放/首次消费合法）；恢复草稿无准备时先 `put` 同草稿当前次序再 `save`（`preparation=null`）；扩展名差异由 A 展示确认后提交，Core 按真实解码。需确认 Core 对同时存在草稿保护与 preparation 的接受规则及 `File` 扩展名处理 | 组长确认 `save` 对准备的校验顺序与草稿保护关系 |
| C-A07 | 契约 §2.2/§4.1；PI-09 | 导入 `ImportImage.formatSeen` 在无扩展名差异时应传 `false` 还是 `true`？ | 设计：无差异传 `false`，差异且用户确认传 `true`。若 Core 语义为“已看到真实格式”则无差异也应 true，需统一 | 确认字段语义（不改 DTO，仅改 A 构造值/测试断言） |
| C-A08 | 契约 §5.3/§10.5；PI-21 | A 作为手工更新步骤入口时，谁发 `UpdatePlanService.feedback` 的 `STARTED/FAILED/CANCELLED/READY_TO_ACCEPT`？是否只需保存时带 `Write.step`？ | 设计提供可选 `PlanStepHandoff`：`get` 读上下文并传 `Write.step`，按需在用户确认起步时发 `STARTED`，明确失败/放弃时按情况反馈；`SAVED` 不重复推进。若工作台/计划视图统一反馈，A 仅传 `Write.step` | 组长明确计划步骤事实反馈职责；涉及跨模块不改 A 主责，但影响集成测试 |
| C-A09 | 契约 §4.3；SRS-A11/A12/A13 | 正式保存成功后撤销栈是否保留到本会话结束（设计保留）？保存成功后立即撤销产生较新序号的未保存草稿，再次保存会形成新正式版本（内容可能回退），是否符合业务预期？ | 设计按契约“保存后撤销只产生较新编辑序号的草稿”保留栈；若组长要求保存后清空栈（仅编辑期间可撤销）需调整并更新 A13 测试 | 组长确认验收口径 |
| C-A10 | 契约 §3.3/§3.1；PI-01/02 | 项目切换时 `ProjectService.open` 与 `Workbench.prepareLeave`/标签关闭/`PROJECT_OPENED/CLOSED` 的实际调用顺序；A 是否需要在打开返回后主动 `Workbench.open(LIBRARY)`，还是由 app 路由？ | 设计假设 `ProjectService.open` 内部完成离开收集与新会话发布，A 在 OK 后调用 `Workbench.open(Location(LIBRARY,newSession))` 进入资料库；失败保持旧标签。需 app 实现联调时确认由谁负责导航与旧标签关闭 | 联调前与组长确认 app 协调器顺序；A 标签不递归 `open` |

### 5.2 技术参数与验证项（不在设计文档固化数值，见 verification-and-plan.md）

| 编号 | 参数/事项 | 当前建议初值/处理 | 验证方法/失败处置 |
| --- | --- | --- | --- |
| V-A01 | 自动暂存防抖/最大间隔 | 800 ms / 5 s（配置注入，首版不硬编码公共值） | 连续输入/停顿/慢写/中断实测；过频负载高则增大间隔/合并；过慢丢稿风险则缩短并保留手动保存；失败保留内存与上次稿 |
| V-A02 | 列表分页大小/缩略图尺寸/缓存上限 | 列表 `limit=50`；缩略图 160×120；缓存条目/像素上限待测 | 大项目翻页/内存测量；超限淘汰旧项、单活预览、关闭释放；失败降级占位重试 |
| V-A03 | 并发预览/图片解码/导入并发 | 默认串行导入/准备；缩略图并发≤2 | 压力/取消/句柄计数测试；越界降低并发/取消排队；不阻塞 FX |
| V-A04 | 长文阅读/正则性能 | O(n) 行扫描、正则预编译、有限量词 | 大 TXT（多 MB/长行/空行）计时/内存；卡顿改分块/Worker，取消检查点；失败回退单章不丢文 |
| V-A05 | Core 草稿/切换/回执真实联调 | 按契约 §11.1 用 Fake 后接真实 Core | 按 A-DD-Txx 联测 pending/receipt/ack、Draft 交错、绑定；与假设不符记入 §5.1 并调整内部实现 |
| V-A06 | JavaFX 可测试与 FX 线程 | 控制器测试用假 `UiScheduler`，UI 做注册/冒烟 | CI 无头/本地显示测试；测试无法启动时保留控制器测试并在应用冒烟验证；不虚报 UI 通过 |
| V-A07 | Windows/macOS 中文空格路径 | 路径仅作 `Path` 传 Core/读取 | 两平台样例测试；路径问题反馈 Core/平台；A 不自行拼接/规范化坏路径 |

### 5.3 设计变更记录

| 版本 | 日期 | 修订位置 | 内容/原因 | 是否涉及公共契约 |
| --- | --- | --- | --- | --- |
| v1.0 | 2026-12-24 | 全文初稿 | 按 SRS v1.1、概要设计 v1.0、公共接口契约 v1.0、任务书编写 A 份详细设计；覆盖 F04/F05 全部 A 需求；记录待确认 C-A01～C-A10。 | 否（仅使用冻结契约；后续变更需组长评审） |

> 后续编码中发现内部实现调整，更新本文件相应小节和 `verification-and-plan.md`；涉及需求、跨模块接口、数据所有权或事务语义的调整先交组长评审，不自行修改冻结契约或 SRS。
