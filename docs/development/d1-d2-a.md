# D1～D2 模块 A 实现与自测记录

2026-12-28 · 杨允喆（A）· [任务书 §5.2](development-acceptance-plan.md#s1) · 基线 `f04c856`（`feature/module-a` 快进到 main）。本记录覆盖 A-S1-01～A-S1-06 的本地实现与自动化断言；改动仅在 `asset-editor` 的源码与测试源集，未提交、未改其他模块或公共夹具。

| 任务 | 本地实现 | 主要自动化断言 |
| --- | --- | --- |
| A-S1-01 注册项目与编辑标签 | `AssetEditorModule`/`EditorServices`/`EditorContributions`/`NewDraftIntentCache`、两条导航、两个工具面板、`EditorTabProvider`、`UiScheduler`/`JavaFxScheduler`/`RequestToken`/`EditorEventRouter`、三个标签页壳；页面使用公共 `Ui`/`Icon`/`Ui.badge` | `EditorContributionsTest`：键唯一、views 恰为 PROJECTS/LIBRARY/EDIT、导航可见与目的地、重复注册不部分安装、标签关闭幂等、事件按会话过滤/去重/关闭后零回调、释放后拒绝新草稿意图 |
| A-S1-02 创建与切换项目 | `ProjectEntryController` + `ProjectsTab`（表单、目录选择、创建/核对、打开/切换）；`NewDraftOpener` 先以 seq 0 暂存新建设定草稿再 `Workbench.open`，满足新 `RouteChecks` 的草稿存在性校验；`ProjectFlowDouble` 模块替身 | `ProjectEntryControllerTest`：空名零调用；双击同 `ProjectId`/`OperationId` 只创建一次；创建 UNKNOWN 只查 `creation`（外层失败/内层 UNKNOWN 保持、内层 OK 经 `recent` 找真实项目并 `Optional.empty()` 确认、内层 FAILED 按原状态确认后允许新号）；自动打开用实际活动 Session 作 previous；打开失败保留旧会话；打开 UNKNOWN 核对 `current()` 只采用匹配目标；在途再次打开返回 `STATE_CONFLICT`；同名项目按 ID 区分。`NewDraftOpenerTest`：先 put seq 0 再 open、失败不打开且忘掉意图、open 失败清理空草稿 |
| A-S1-03 按类型及名称分页 | `AssetSearchModel`、`AssetBrowserController`、`LibraryTab`；`DelayedDetailQueries` 替身 | `AssetSearchModelTest`：首批 offset 0/revision null；续页沿用同请求、过滤条件与 revision 且去重；EMPTY 与 FAILED 区分、失败保留旧页；HOLD 迟到旧页不覆盖新条件；STALE_QUERY 从头重读；关闭后零回调。`AssetBrowserControllerTest`：大小写不敏感片段搜索（两份 An）、清空恢复、按 ID 选摘要再读确切详情、历史 Ref 不冒充当前版、版本历史分页首屏、旧选择迟到详情丢弃 |
| A-S1-04 接入草稿与正式保存 | `DraftCoordinator`、`SaveCoordinator`、`SaveAttempt`/`PendingCheck`/`DraftState`、`SettingsEditorController` 的 `Target` 适配；`DelayedSaveDouble` 替身 | `DraftCoordinatorTest`：自动暂存成功仅标草稿已暂存（仍相对正式版未保存）、恢复仍标未保存、在途单 put 只排队最新编辑、迟到旧 put 不覆盖新状态/不复活已放弃稿、关闭后丢弃迟到结果。`SaveCoordinatorTest`：保存 8 时双击复用同一 future 且只写一次、等待期间输入 9 改绑新基准后仍脏并暂存、保存前在途旧 put 被退休后不重排 |
| A-S1-05 保存三类设定 | `SettingsEditorController`、`SettingsEditState`/`ReferenceSlot`、`SettingsEditorPane`（同一表单按类型切换）、`EditTab`（带 draft 的 Location 一律恢复草稿，含项目页「资产 + 草稿」菜单；带 plan/step 的 Location 在步骤交接接入前只显示阻断占位，不开放保存） | `SettingsEditorControllerTest`：空名零提交；首存建 v1 并回填 base/当前版/总数；同名 CHECK 取消/再确认/新 `Evidence` 建独立档案且原档案不变；同名确认后编辑使旧凭据失效；版本冲突展示 `Change(seen,current)`、取消保留输入、重定基准保留本地内容生成 v3 且 v2 历史不变；重载当前版本丢弃本地；草稿恢复与基准已变提示；历史 exact 只读；备注空白转 null；非脏时才随事件重读。`TabLifecycleTest`：资产+草稿 Location 恢复草稿而非正式当前版；计划步骤 Location 被阻断 |
| A-S1-06 核对未决首存与冲突 | `SaveCoordinator` 四态状态机 + `PendingRecoveryCoordinator` + `SettingsEditorPane` 冲突/核对区；`EditTab` 打开时按原键恢复；恢复出的内层 CHECK 可用原 `Evidence` 确认，终态（含 CHECK/FAILED）都会移出未决表 | `SaveCoordinatorTest`：LOST_REPLY→UNKNOWN 后所有保存入口阻断且零新操作号，`receipt` 的 NO_RECORD/READ_FAILURE 保持待核对，原键 OK 只应用一次并确认交付；ROLLBACK 确定失败保留输入、新号重试成功；重开按 `pending` + 原 `DraftKey` 找回成功且不重复建版；重开恢复同名 CHECK 后确认只增一版。`TabLifecycleTest`：关闭标签丢弃迟到保存且不确认交付；离开同意序号过期拒绝丢弃；UNKNOWN 期间拒绝离开；重开按草稿 Location 恢复未决成功并更新 Location 为正式资产 |

## 本地复验

Windows 11 x86-64、JDK 25 运行（`--release 21` 编译）、Maven Wrapper 3.9.11：

```powershell
.\mvnw.cmd -o -B -ntp -pl asset-editor -am test   # asset-editor 63 项，失败/错误/跳过 0
.\mvnw.cmd -o -B -ntp verify                       # 9 个模块全部成功（含 FrozenContractTest、ModuleBoundaryTest）
```

## main 同步后的适配（2026-12-28 下午）

- 新 `RouteChecks` 在 `Workbench.open` 前要求 `Location(EDIT, …, draft)` 的草稿已存在于 `DraftService`：新增 `NewDraftOpener`，工具面板新建设定时先 `put(DraftMark(draft, 0), AssetEdit(空设定))` 再打开 EDIT；`open` 失败时忘掉意图并 `discard` 空稿。该流程与真实 Core `DraftStore.Floor`/`DraftReferences` 允许的 seq 0 空稿一致。
- 项目页「恢复草稿」菜单用 `Location(EDIT, asset, draft)` 打开已有资产的草稿：`EditTab` 改为只要 `draft != null` 就走 `openDraft`，不再误读正式当前版；无 `draft` 时才按 asset/exact 打开。
- 带 `plan/step` 的 EDIT 定位（计划内手工步骤）在 `PlanStepHandoff`（D6～D7）接入前显示阻断占位、`enabled()` 不含 SAVE、`execute(SAVE)` 返回 `STATE_CONFLICT`，避免不带 `Write.step` 的保存绕过计划步骤。
- `LibraryTab.location()` 保持视图级初始定位（不随选中项变化），导航到「资产库」可复用同一标签；`activate(target)` 支持按目标 asset/exact 定位。
- 页面改用新公共 UI 组件：`Ui.button/Ui.icon/Ui.label/Ui.row/Ui.toolbar/Ui.spacer/Ui.badge`、`Icon.kind(kind)` 与状态徽标；`EditTab.location()` 在未保留 exact 时不再带 `position/linkPosition`，满足 `RouteChecks` 约束。
- 真实 Core 的草稿 `submit` 行为已对照：`DraftOperations.submit`/`DraftHandoff.rebase` 与本地“先改绑再暂存第 9 次”的顺序一致；`DraftStore.Floor.accepts` 要求已绑定草稿的 `base` 指向绑定资产，本地 `onSaveOk` 已用回执 `saved` 重建后续快照。

## 暂缓 / 待联调（未做，不虚报）

- **app 装配接线待组长**：`PanelWeftApplication` 仍调用 `EvidenceViews.install(runtime, host)`（`StartViews` 占 PROJECTS/SETTINGS + 占位 LIBRARY 入口），按职责边界 A 未改 `app`。main 已提供 `EvidenceViews.install(…, projects, library, tasks, pages, settings, tools, providers)` 全量装配重载，需组长把 `AssetEditorModule.contributions()` 的三类贡献（`ProjectNavigation`/`LibraryNavigation`、两个工具面板、`EditorTabProvider` 的 PROJECTS/LIBRARY/EDIT）传入并补齐其余视图；真实 `FxWorkbench` 的 JavaFX 冒烟（A-DD-T41 实窗部分）在此之后执行，当前仅用记录型 `Workbench` 做了 headless 注册/路由/关闭断言。
- **真实显示环境 UI 冒烟未执行**：本机未启动 JavaFX 显示会话；所有 JavaFX 节点延迟到 `content()` 创建，控制器/状态机测试不依赖显示。按 V-A06 记录为待补，不标通过。
- **D3+ 内容不在本批**：参考图选择器/受控预览（W03 后半，D4；届时按 `ui-design-guidelines` 由装配层传入共享 `ThumbnailService`，当前 `EditorServices` 仍是设计中的 10 项）、TXT/原文/章节/脚本/分镜编辑器（W06～W09）、图片批量导入与手修（W05）、离开三选一完整交互/计划步骤/撤销重做（W10/W11）均未实现；工具面板仅开放角色/场景/道具新建，其他编辑类型在 `EditTab` 显示「后续阶段接入」占位，计划步骤定位显示阻断占位。
- **夹具限制**：`InMemoryContractFixture` 无停用资产，`includeDisabled` 只断言 `Filter` 构造与传参，真实 Core 的停用隐藏/显式可查待联调；真实 Core 的整书/分镜草稿交错（T33/T34/T37 的后续部分）待 D3+ 接入 `StructureFlowDouble`/`StructuredDraftDouble`。
- **其他角色**：B 的 D1～D2 增量未合入 main；模块 A 的 D1～D2 不依赖 B。真实 Core 的文本保存/回执/pending/acknowledge 已按 main 接口接入；结构/计划/资源预算接口的联调随对应开发日进行。
