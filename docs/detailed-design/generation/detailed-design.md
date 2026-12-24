# PanelWeft 模块 B 详细设计说明书

**Maven 模块：`generation`（`org.panelweft.generation`）**
正式版 v1.0　｜　原作者　张赵翔（模块 B）　｜　组长统一定稿　｜　冻结日期：2026-12-24
基线：SRS v1.1；概要设计 v1.0（勘误）；公共接口契约 v1.0（冻结，main `5226065`；已合入公共骨架 main `06cd68f`）；《PanelWeft 详细设计阶段任务书》v1.0
历史稿：2026-12-24 v1.0 初稿；2026-12-24 v1.1 评审稿 按 PR #6 评审 B-D01～B-D07 逐项修订（计划交接、发送意图/实际调用、取图与本地恢复、首次采纳观察值、草稿身份/入口、测试可执行性/排期见配套计划）。

## 1　引言

### 1.1 编写目的

本文把已确认的 SRS v1.1、概要设计和冻结公共接口转化为 `generation` 模块内部可编码、可测试、可集成的设计。读者为组长、模块 B 开发者、测试者。**公共签名不在此重新定义**；凡与公共契约不一致，一律以 `docs/design/public-interface-contract-v1.0.md` 为准。文内设计测试是验收计划，不代表已经执行或通过。

### 1.2 背景与负责人

模块 B 负责 **F06 AI 创作与生成任务管理**（B01～B08、B12～B14）和 **F07 漫画排版与成品输出**（B09～B11）。F06 从配置、上下文、生成、尝试、候选、采纳/清理到历史恢复；F07 从组页、草稿、保存、页序、逐格换图到导出。正式资产、版本、引用、页面版本与页序、依赖问题及计划由 Core 保存；app 装配 `CandidateService` 联合用例、`TaskManager`、`EventBus`、`PlatformService` 等。B 不读取 Core 表或资源文件，不直接依赖 `core`、`asset-editor` 或 `app` 实现；只依赖 `core-api` 声明的端口、`ui-common` 注册接口与 `persistence` 授权执行环境。

### 1.3 术语与边界

- **公共服务类型**：`org.panelweft.api.*`（`Result<T>`、`Write`、`Receipt`、`CandidateService` 等）与 `ui-common` 的 `WorkspaceTab` 等；不得改写。
- **业务生成任务**：B 持久化的 `GenerationTask`；其状态是冻结的 `org.panelweft.generation.api.TaskState`。**公共后台作业**是 `TaskManager` 的本地 `JobState`，两者不是同一事实；Job 完成≠远端生成成功。
- **尝试**：同一任务下一次实际外发推理的执行单元，从 1 连续编号；P1 手动重试新增尝试，仍用原任务快照。**实际推理调用**：真实发往供应商的一次推理请求，独立记录；一次尝试可有 0..n 条实际调用（首期正常路径通常 1 条），单次返回多图。
- **候选**：`CandidateId` 唯一；必须经 `ResourceService.prepare` 准备、`CandidateService.retain` 登记后才是可审核的有效候选。候选原图由 Core 资源服务登记占用，B 不删除原件。
- **Ref/Summary/Detail**：具体用版只用 `Ref(asset,version)`；当前版号、版本总数、显示序位各自独立。B 不自行判有效性、不换用当前版。
- **草稿**：页面/换图/页序的暂存由 Core `DraftService` 管理（`PageEdit/Swap/PageOrder` + `DraftMark`）；B 只维护编辑会话、采集、重试与恢复交互，不建第二套草稿库。
- **CHECK/UNKNOWN**：结果四态为 `OK/CHECK/FAILED/UNKNOWN`。CHECK 未写入，需看 `Problem.differences/matches` 与 `Evidence` 重新确认；UNKNOWN 仅按原 `OpKey`/原任务核对，绝不新建操作重提。CHECK 复核或确定失败修正后才可重新确认。

### 1.4 参考资料

SRS v1.1（`02-小组文档资料/01 需求/PanelWeft_软件需求规格说明书.docx`）；`docs/software-architecture-design-v1.0.md`；`docs/design/public-interface-contract-v1.0.md`；`docs/design-preparation/public-interface-requirements.md`；`docs/requirements-analysis/generation-requirements-analysis.md`；课程模板 `docs/提交包模板.rar` 内 `ETC_01_详细设计说明书.doc`。旧版 `docs/design/generation-detailed-design.md`/内部 v2 草稿不是正式依据，未纳入本分册。

## 2　程序系统结构

### 2.1 模块边界及内部包结构

`generation` 主代码只依赖 `core-api`、`ui-common`、`persistence`；测试依赖 `test-support`（不反向依赖）。主代码不引用 JavaFX 之外的 UI 实现、JDBC 直连、`asset-editor`/`core` 实现类。建议内部包：

```text
org.panelweft.generation
├─ api/              [冻结] GenerationPort, TaskView, TaskState
├─ spi/              [冻结] CandidateParticipant
├─ bootstrap/        GenerationModule（装配入口）、GenerationRuntime
├─ provider/         ImageProviderAdapter、MockImageProvider、OpenAiImagesProvider、
│                    ProviderCapabilities、ProviderOutcome、RawImage、ProviderCallException
├─ task/             GenerationService（实现 GenerationPort）、SubmissionService、
│                    TaskCoordinator、TaskExecutor、PlanHandoffCoordinator、SendIntentCoordinator、
│                    DeliveryRecoveryService、ReconcileService、RetryService、
│                    CapabilityPolicy、PromptComposer、TaskViewMapper
├─ candidate/        CandidateWorkflow（prepare/retain/adopt/clean 调用）、CandidateRepository、
│                    CandidateParticipantImpl、DownloadVerifier
├─ page/             PageEditService、PageDraftCoordinator、PageLayoutModel、PageRenderProfile、
│                    PageRenderer、ReplacementService、PageOrderService
├─ export/           ExportService、ExportPreflight、ExportSnapshotComparator、PngExporter、PdfExporter
├─ history/          TaskHistoryQuery、UsageRepository、UsageView
├─ store/            GenerationSchema、TaskRepository、AttemptRepository、SendIntentRepository、
│                    CallRepository、CandidateRepository、ProjectTxSupport
└─ ui/               GenerationTabProvider、GenerationWorkspaceTab、TaskQueueTab、CandidateTab、
                     FrameTab、PageTab、ExportTab、ServiceSettingsTab、GenerationViewModel 等
```

不另建窗口、菜单、全局导航、全局服务定位器。`ui` 的包可见实现经 `TabProvider/NavigationContribution/ToolPaneProvider` 注册，由 app 传入 `Workbench`；UI 签名才使用 `javafx.scene.Node`。

### 2.2 组件职责、依赖和注入

| 组件 | 职责 | 依赖（全部构造器注入） | 禁止 |
| --- | --- | --- | --- |
| `GenerationModule` | app 装配唯一入口；创建 Repository、provider、协调器与 UI 贡献并注册 | `ProjectTransactions`、已授权项目存储目录、`PlatformService`、`CredentialStore`、`ResourceService`、`CandidateService`、`ProjectService` 等公共接口；不跨模块取实现 | 不 service locator；不在构造时假设已打开项目 |
| `GenerationRuntime`（session 作用域） | 绑定一次 `Session`/项目；启动/暂停接收、订阅、恢复任务与草稿；释放句柄/线程；`quiesce/resume` | `Session`、TaskCoordinator、ProviderRegistry、仓储、TaskManager、EventBus | 不跨项目复用，不保留旧 Session 回调写入 |
| `GenerationService` | 实现冻结 `GenerationPort.status/reconcile/quiesce/resume`；本模块 UI 的任务命令入口 | Runtime、TaskCoordinator、TaskViewMapper | 不改签名；不把本地 Job 状态作为 TaskView.state |
| `TaskCoordinator` | 单线程命令/事件队列；受理、状态迁移、尝试/调用持久化、派发、回收 worker 事件；按 session 核验 | TaskRepository、AttemptRepository、CallRepository、ProviderRegistry、TaskManager（可选本地作业展示）、EventBus | 不在 FX 线程等 HTTP；无证据不进入确定失败/成功 |
| `TaskExecutor` | I/O 线程调用 provider、取图/临时落盘、发 `WorkerEvent` | ImageProviderAdapter、`ResourceService`、限流并发控制 | 不直接改 TABLE/UI；取消仅协作；不把密钥带出借用回调 |
| `SendIntentCoordinator` | 出队后实际发送前的最后复验；写 `gen_send_intent`；区分确定未发/发送不明；只把有证据的调用写 `gen_call` | TaskRepository、SendIntentRepository、CallRepository、PlatformService、CredentialStore、ImageProviderAdapter | 不在 `CredentialStore.use` 回调内等网络；不凭 SENDING 行计实际调用；无证据不重发 |
| `PlanHandoffCoordinator` | 计划内 `get→STARTED→复验→READY_TO_ACCEPT/FAILED/CANCELLED` 及 `Write.step`/`SAVED` 协调；生成按 `Step.task/attempt` 对齐，页面按基准、草稿、步骤和回执恢复 | UpdatePlanService、ResultCodesAdapter、TaskCoordinator、候选/页面写入入口 | 不自行改 Step 状态、不跳过 STARTED 外发、不把候选就绪当完成、不以 SAVED 再推进 |
| `CandidateWorkflow` / `CandidateParticipantImpl` | B 准备原图并调用联合 `CandidateService.retain/adopt/clean`；实现 `attach/lock/link/markCleaned` 的受限事务逻辑 | `ResourceService`、`CandidateService`、B Repository、`Session`（仅命令参数） | 不自行写 Core 正式版本/资源占用；参与端口不在事务外调用/开子事务 |
| `PageEditService`/`PageDraftCoordinator` | 组页、选择正式画格、草稿 `DraftService.put/read/list/discard`、正式保存/换图/调序调用 | `PlanHandoffCoordinator`、`AssetQueryService`、`AssetCommandService`、`StructureService`、`DraftService`、`DependencyService` | 不自建页面/页序/草稿库；不绕开 `Write` |
| `ExportService` + renderers | 冻结输入、预检、逐页渲染、临时文件、发布、资源释放 | `AssetQueryService.freezeExport`、`ResourceService.acquire/releaseExport`、`PlatformService.inspectOutput/publish/abandon`、`TaskManager` | 不把输出当资产；不越过 `publish` 写目标；不混用预览/正式占用 |
| `TaskHistoryQuery` / `UsageRepository` | 当前会话任务/尝试/候选/调用只读查询，`TaskView` 映射 | B Repository（只读） | 不读项目外数据，不向 Core 表查询 |

**构造/生命周期**：app 先创建公共平台、Core、persistence，再把所需 `core-api` 接口传给 `GenerationModule` 构造器；`GenerationModule` 提供自己的 `GenerationPort` 与 `CandidateParticipant` 由 app 注入联合用例。打开项目成功后 app 调 `GenerationPort.resume(session)`；切换/关闭前调 `quiesce(session,detachConfirmed)`，成功交接后才关闭旧运行环境，新环境再 `resume`。只有当前有效 `Session` 的异步回调可改缓存/发事件；旧会话回调丢弃。`quiesce` 期间入口对普通新命令返回 `FAILED/SESSION_INVALID` 或安全拒绝；只允许核对/收尾。

**事务归属**：B 自有表只经 `persistence` 的项目读/写执行环境提交；生成外发是长事务外动作，不能包在 DB 事务里。`CandidateParticipantImpl` 的 `attach/lock/link/markCleaned` 仅由 app 在一个项目短事务内同步调用；参与方只能调用本模块 Repository、不调用事务、不等待未来。普通 `CandidateService.retain/adopt/clean` 是 app 提供的入口，由它协调 Core 与 B 的参与端口。

### 2.3 需求追踪表

| 需求 | 优先级 | 功能 | 设计小节/主要类 | 公共 PI | 对应测试 |
| --- | --- | --- | --- | --- | --- |
| B01 图像服务与密钥管理 | P0 | F06 | §3.1.8 `ServiceSettingsService`、`EndpointCapabilityCache`、`CredentialGuard` | PI-22 | B-DD-T01、T02 |
| B02 连接检查与上下文选取 | P0 | F06 | §3.1.8 `ConnectionService`、`ContextDraftService`、`PromptComposer` | PI-22、04、23 | B-DD-T02、T03 |
| B03 单分镜文生图 | P0 | F06 | §3.1.6(7)、§3.1.8 `SubmissionService`、`PlanHandoffCoordinator`、`GenerationPreview`、`TaskCoordinator` | PI-23、04、21 | B-DD-T01、T03、T04、T24 |
| B04 生成队列与进度 | P0 | F06 | §3.1.6(2)(3)(7)、§3.1.8 `GenerationService`、`TaskCoordinator`、`TaskExecutor`、`TaskViewMapper` | PI-24、25、33、21 | B-DD-T04、T05、T06、T09、T10、T23、T24、T26 |
| B05 取消生成任务（P1） | P1 | F06 | §3.1.8 `CancellationCoordinator` | PI-24（P1 分支） | B-DD-T07、T08 |
| B06 失败核对与手动重试（P1） | P1 | F06 | §3.1.8 `ReconcileService`、`RetryService` | PI-24（P1 分支） | B-DD-T06、T09、T10、T24 |
| B07 候选图预览与来源核对 | P0 | F06 | §3.1.8 `CandidateWorkflow.retain`、`CandidateViewAssembler`、`DownloadVerifier` | PI-05、25、04 | B-DD-T05、T11、T14、T25、T26 |
| B08 确认采用与归档 | P0 | F06 | §3.1.6(6)(7)、§3.1.8 `CandidateWorkflow.adopt`、`AdoptionEvidenceBuilder`、`CandidateParticipantImpl` | PI-26、06、09、21 | B-DD-T11、T12、T13、T24、T26 |
| B09 页面编排与保存 | P0 | F07 | §3.2.6(1)(2)(6)、§3.2.8 `PageEditService`、`PageDraftCoordinator`、`PageRenderer` | PI-04、13、14、28、32、21 | B-DD-T15、T16、T24、T25、T26 |
| B10 页序调整与逐格换图 | P0 | F07 | §3.2.6(3)(4)(6)、§3.2.8 `PageOrderService`、`ReplacementService`、`IssueHintAssembler` | PI-29、30、19、04、09、21 | B-DD-T17、T18、T24、T26 |
| B11 漫画图片与文档导出 | P0 | F07 | §3.2.8 `ExportService`、`ExportPreflight`、`PngExporter`、`PdfExporter` | PI-31、05、33、35 | B-DD-T19、T20、T21、T25 |
| B12 调用与实际用量记录 | P0 | F06 | §3.1.8 `CallLedger`、`UsageViewMapper`、`CostFormatter` | PI-24、25（内部记账） | B-DD-T05、T06、T10、T22 |
| B13 候选图保留与清理 | P0 | F06 | §3.1.8 `CandidateWorkflow.clean`、`CandidateParticipantImpl.markCleaned` | PI-27、05、25 | B-DD-T14、T25、T26 |
| B14 任务历史查询与恢复 | P0 | F06 | §3.1.8 `TaskHistoryQuery`、`RecoveryCoordinator`、`GenerationService.reconcile/quiesce/resume` | PI-24、02、09、34、21 | B-DD-T06、T13、T14、T22、T23、T24、T26 |

全部 14 条主责需求覆盖；B05/B06 分支为 P1，其取消未知/禁止自动重发/迟到隔离等保护仍为 P0 必需行为。无 P2 进入本次实现。

## 3　功能模块设计说明

### 3.1　F06 AI 创作与生成任务管理

#### 3.1.1 模块编号

`generation` / F06；主责 B01～B08、B12～B14；`org.panelweft.generation`，公开 `GenerationPort`。

#### 3.1.2 功能描述（范围与优先级）

用户先配置真实或离线模拟图像服务并看能力，再选一个已保存分镜及可选的角色、场景**文字**具体版本，检查服务、最终提示词、参数和费用风险后确认。确认后由 B 持久化任务并只外发批准文字和必要参数。每次执行是尝试；每次实际外推是调用；返回图经原图准备和候选登记后才能审核。用户可把候选提交给 Core 归档为正式画格，也可在安全条件下清理。**P0**：B01～B04、B07、B08、B12～B14。**P1**：B05 主动取消、B06 手动重试；其相关的不确定核对、防重复、迟到结果隔离和既有成果保护属于 P0。首期只做**单分镜**一次生成（一次可返回多张），不做批量或无依据扩图、不把参考图自动外发、不做计费代理。

#### 3.1.3 与本模块相关的代码表和表

**所有表是 B 自有数据，只在 `generation` 迁移与 Repository 中写入。** 跨模块的 Asset/Version/Resource/Receipt 身份只以值列关联，**不建跨业务表外键、不直接读 Core 表**；项目由打开项目的独占数据库界定。下表列首期模式，UUID 用标准文本，由 `GenerationSchema` 固定；时间用 UTC `Instant` 文本，金额用十进制定点数字符串，不允许浮点累计。

| 名称（所有者 B） | 主要字段/键/约束 | 本模块操作 | 生命周期/说明 |
| --- | --- | --- | --- |
| `gen_task` | `task_id` PK；`project_id` NOT NULL；`submit_operation_id`；`state` CHECK `QUEUED/RUNNING/CANCELLING/CANCELLED/SUCCEEDED/FAILED/UNCERTAIN`（`TaskView` 投影，不能单独作重试判据）；`plan_id,plan_step_id` 可空（计划内任务才填，均为 Core `get` 的已读身份）；`shot_asset_id,shot_version_id`；`original_frame_asset_id,original_frame_version_id` 可空；`endpoint_id,endpoint_mode,endpoint_address,endpoint_model`；`config_revision`；`prompt`；`params_count,width,height,aspect`（未发送为 NULL）；`requested_count` 可空；`available_count`；`percent` 可空；`can_query,can_cancel` (`YES/NO/UNKNOWN`)；`current_attempt_no`；`created_at,confirmed_at,updated_at`；`message`。UNIQUE(`project_id`,`submit_operation_id`)；索引(`project_id`,`updated_at`)、(`project_id`,`state`,`updated_at`)、(`plan_id`,`plan_step_id`)、(`shot_asset_id`,`shot_version_id`)、(`original_frame_asset_id`,`original_frame_version_id`) | 插入任务/更新状态/读历史 | 确认后立即插入；任务、尝试、发送意图、实际调用和候选/正式结果长期保留。`prompt/endpoint/params` 是确认时不可变快照，不从当前配置回填。独立入口 `plan_id/step` 均空；计划入口两列必须同时非空，外发前另经 `UpdatePlanService.feedback` 绑定原计划/步骤/任务/尝试 |
| `gen_task_input` | `task_id`→`gen_task` FK，`ordinal`，`asset_id,version_id,use_kind` (`SOURCE/CHARACTER/SCENE`),`position`,`note`；PK(`task_id`,`ordinal`)，UNIQUE(`task_id`,`position`) | 插入/按任务读，重放 `GenerationSource.inputs` | 确认时完整复制设计选择；首项恒为分镜 `Use.SOURCE`, `position="shot"`；角色/场景仅选中的文字版，`Use.CHARACTER`/`Use.SCENE`,`position="character:<n>"`/`"scene:<n>"`；不存未选设定、不存参考图字节 |
| `gen_attempt` | `task_id`→`gen_task` FK，`attempt_no`>0，`phase`（内部 `PREPARED/PLAN_STARTING/READY_TO_SEND/SENDING/RESPONSE_RECEIVED/DELIVERING/CLOSED`），`remote_outcome`（`NOT_SENT/ACCEPTED/SUCCEEDED/FAILED/CANCELLED/UNKNOWN`），`delivery_state`（`NOT_STARTED/RETRIEVING/PARTIAL/READY/FAILED_RETRYABLE/UNRECOVERABLE`），`operation_id`（本次尝试确认号），`confirmed_at,started_at,finished_at`，`external_job_id` 可空，`retry_of` 可空，`error_code`,`message`,`fetch_failures`，`plan_id,plan_step_id` 可空，`plan_revision_seen` 可空，`start_feedback_operation_id`,`ready_feedback_operation_id` 可空，`feedback_state`；PK(`task_id`,`attempt_no`)，UNIQUE(`task_id`,`operation_id`) | 插入/原子领取/更新各维状态/恢复 | 一次尝试代表同一原快照下的一次外发意图；`phase/remote_outcome/delivery_state` 分别记录发送边界、远端结论、取图/保留进度，互不覆盖；不删失败/取消尝试，方便计费和审计 |
| `gen_send_intent` | `intent_id` PK（本地随机 UUID），`client_lookup`（发送快照是否约定透传此号且支持反查）；`task_id,attempt_no`→`gen_attempt` FK；`call_no`>0；`mode,endpoint_id,model,config_revision,payload_digest` 确认/发送前快照；`state`（`PREPARED/SENDING/CONFIRMED_NOT_SENT/CONFIRMED_SENT/UNKNOWN`）；`send_evidence`（`NOT_STARTED/TRANSPORT_NOT_CALLED/PROVIDER_RESPONSE/PROVIDER_RECORD/UNKNOWN` 等证据枚举）；`created_at,dispatch_started_at,confirmed_at`；`error_code`,`message`；UNIQUE(`task_id`,`attempt_no`,`call_no`)，索引(`task_id`,`attempt_no`)、(`state`) | 在任何网络动作前插入意图；出队复验后原子领取 SENDING，再短借凭据；记录未发/发送证据供重开核对 | **意图不是调用**：`PREPARED`、确定未发或发送不明均不计入实际调用。`SENDING` 后崩溃、超时、丢响应一律 `UNKNOWN` 待核对，禁止重发；禁止费用/用量填零 |
| `gen_call` | `call_id` PK；`intent_id`→`gen_send_intent` UNIQUE；`task_id,attempt_no,call_no`；`mode,endpoint_id,model` 快照；`sent_evidence`；`remote_outcome`（`ACCEPTED/SUCCEEDED/FAILED/CANCELLED`，只记有证据结论）；`provider_request_id` 可空；`http_status` 可空；`error_code`；`started_at,remote_ack_at,ended_at`；`input_tokens,output_tokens,total_tokens` 可空；`reported_image_count` 可空；`cost_amount`（十进制文本）可空；`currency` 可空；`usage_source`；UNIQUE(`task_id`,`attempt_no`,`call_no`)，索引(`task_id`,`started_at`) | 仅在收到可归属的供应商响应或回查确认有本次请求后插入/更新；只读账本 | 每个**已确认实际发送的推理请求**一条，零调用不得伪造；重取同一结果图片不增 call。`0` 只有“服务报告为零”才显示；未报告 token/费用/币种为 NULL→“未知”，不填 0。失败/取消保留已有用量；模拟与真实分列。`UNKNOWN` 发送意图不插入 `gen_call`，单列待核对，待证据再落实际调用 |
| `gen_candidate` | `candidate_id` PK；`task_id,attempt_no`→`gen_attempt`；`ordinal`≥1；`state`（`EXPECTED/DOWNLOADING/TEMP_READY/PREPARING/RETAIN_PENDING/AVAILABLE/UNREADABLE/RETAIN_FAILED/ADOPTED/CLEANED/REJECTED`）；`external_item_id` 可空；`temp_ref` 可空；`downloaded_sha256`,`byte_size` 可空；`fetch_attempt_count`,`last_fetch_error`；`media,width,height,access` 可空，prepare 核实后填；`resource_id` 可空至 prepare；`preparation_id` 可空；`revision` long；`retain_operation_id` 可空；`adopt_operation_id` 可空；`adopted_asset_id,adopted_version_id` 可空；`cleanup_operation_id` 可空；`created_at,retained_at,adopted_at,cleaned_at`；`message`；UNIQUE(`task_id`,`attempt_no`,`ordinal`)；索引(`task_id`,`attempt_no`)、(`resource_id`)、(`state`) | 解析远端清单时**先插入 EXPECTED**；更新逐图下载/验证/准备/保留/采纳/清理 | `(TaskId,attempt,ordinal)` 从下载前固定并分配稳定 CandidateId，重复响应/重开只找原行。`temp_ref` 指向 B 私有临时区、非正式资源；候选只有经 prepare→retain 才可审核；清理不改写原调用成功历史。`ADOPTING` 不作持久候选状态，见 §3.1.6(6) |

不建立 `page`/`page_version`/`draft` 表：页面、页序、页面草稿均由 Core 持有（§3.2）。导出选择与临时输出不是资产，不写回上述业务表；如需可见进度用内存 `ExportJob`＋`TaskManager`。`gen_task_input/attempt/call/candidate` 的删除仅随项目数据生命周期，没有因取消/清理而删除的业务路径。

#### 3.1.4 输入信息

| 输入 | 来源与类型 | 约束/时点 |
| --- | --- | --- |
| 定位与上下文 | `Workbench.open(Location(View.GENERATE, session, exact=shotRef, plan=可空, step=可空))`；`Location.exact` 必为已保存分镜的 `Ref`；`ASSET`/session 必须同项目；计划内必须同时给 `plan` 与 `step` | B 重新用 `AssetQueryService.detail(Query, exact)` 取 `Detail`，验证 `kind==SHOT`、可读、非草稿；不接受仅 `AssetId` 或“当前分镜”偷换。`plan/step` 非空时按 §3.1.6(7) `UpdatePlanService.get` 校验并在外发前反馈 `STARTED`；只带 plan 或 step 缺一、计划状态不允许则拒绝。普通打开项目不自动生成 |
| 可选文字上下文 | 由 `AssetQueryService.search(Window, new Filter(Kind.CHARACTER/SCENE, fragment, Purpose.GENERATE, false))` 选资产，再用 `versions(Window,asset,Purpose.GENERATE)` 与 `detail(Query,Ref)` 取明确版本 | 只读选中的角色/场景 `TextContent.text`；不自动附带参考图、其它资产或当前版；不可读/停用/不是文本时不能选 |
| 提示词草稿 | B `PromptComposer` 从未改动的 `Detail.content` 组成带出处的片段；用户可调整最终文本 | 最终 `prompt` 非空，不静默截断；超已知模型限制⇒定位超限字段并阻止确认，要求减少内容；未核实限制标未知，不编造 |
| 服务/模型/参数 | `PlatformService.settings()` 的 `ServiceSetting`（`Endpoint(id,mode,address,model)`、enabled、revision）；`PlatformService.capabilities()`；B 的连接测试结论 | 仅 enabled 且能力已核实的服务可确认；`Parameters(count,width,height,aspect)` 必填，各分量为 null 表示对应参数未发送；数量/尺寸必须为正，宽高成对，画幅仅取已核实 `YES`；`count` 非空必须正整数；实际请求不能超过服务确认限制 |
| 凭据状态 | `CredentialStore.status(endpoint)`；真实调用只在 `CredentialStore.use(endpoint, Consumer<char[]>)` 内借数组 | 模拟无需密钥且不访问网络；真实缺密钥/不可读 `CREDENTIAL_UNAVAILABLE`，不提供明文替代；借用数组不保存、不拼地址、不写日志、用后清零 |
| 重绘原稿 | 已保存 `Kind.FRAME` 的 `Ref`，存为 `GenerationSource.originalFrame` | 新画格为 null；重绘原稿只记独立字段，不自动成为 `inputs` 制作引用；原稿版本在任务确认时冻结，之后不换当前版 |
| 确认身份与结果 | `Session`、`TaskId`（B 随机）、`OperationId`（首次确认 B 随机）、`Instant confirmedAt`；生成结果 `PreparedImage` 和 `CandidateId` | 每次首次确认新号，双击/重复提交用同一号；传入对象立即防御性复制；旧 Session 或 CHANGED/FAILED 不得写入新项目 |

#### 3.1.5 输出信息

- **对工作台**：`GenerationPort.status/reconcile` 返回 `Result<TaskView>`。`TaskView` 字段严格使用冻结契约：`task, shot, mode, attempt, state, requested, available, percent, canQuery, canCancel, message`；`available` 为已保留且可读、未清理候选数，`requested` 未请求为 null，`percent` 仅服务报告进度时填 0～100，否则 null；无能力证据的 `canQuery/canCancel` 为 `UNKNOWN`。`status` 只读，不用它触发新推理。
- **对审核/UI**：任务历史列表、逐尝试调用/用量视图、`CandidateView(source, image, revision)`、候选多图预览（按尝试/序号）、来源、实际尺寸、可访问性、归档结果与清理状态。正式归档成功由 `Receipt.versions` 的第一个正式画格 `Binding.versionNumber` 与 `objects` 定位，不在 B 另算版本号。
- **对 Core**：`ResourceService.prepare` 的 `PreparedImage`；`CandidateService.retain` 的 `Result<Receipt>`；`CandidateService.adopt` 的 `Result<Receipt>`；`CandidateService.clean` 的 `Result<Receipt>`。`Receipt.key`、`versions`、`objects`（RETAIN=候选等身份；ADOPT 返回正式档案关联）保持原样；B 的候选关联在同一事务写。
- **对事件**：仅在 B 自有写入成功提交后 `EventBus.publish` `TASK_CHANGED`（task 必填、candidate 空）与 `CANDIDATE_CHANGED`（task、candidate 必填、采用可附 version）；`cause` 对独立 B 操作可空，不得带正文/原图/密钥/原报文。发布失败不可回滚已提交结果。

#### 3.1.6 算法与关键机制

**（1）上下文冻结与确认指纹（内容/身份均比对）**。`GenerationPreview` 是尚未写入任务的不可变值：`Session, shotRef, selectedLinks, originalFrame?, prompt, Endpoint, Parameters, settingRevision, testedCapabilityRevision, costNotice`。构建时对每个所选 `Ref` 调 `detail` 保存其 `linkRevision`；用户改提示词/选版/服务/模型/任一参数→新预览使旧确认失效。确认时 B 从最新读结果再核 session、项目、所选 version 的 `Access/ability`、enabled、setting revision 未变，然后在一个短事务中以 `submit_operation_id` 唯一插入 `gen_task`、`gen_task_input` 和 attempt 1；事务成功后才允许调度。相同确认号、同内容原样重放返回原任务和其 `TaskView`；同号异内容 `OPERATION_MISMATCH`；查不到提交结果保持 UNKNOWN，不新建号，不用内存中的 TaskView 充当成功。`GenerationSource.endpoint` 取确认时不可变 Endpoint 快照（`Mode.MOCK` 地址可空）；`prompt` 为最终文本；`sent` 是当时实际选值，未发送的字段 null。

**（2）外发意图、实际调用与多维状态。** 评审明确要求：意图不得冒充已发调用，TaskState 也不能单独作为重试开关。B 把四个事实分开保存：**尝试阶段** `gen_attempt.phase`（`PREPARED→[PLAN_STARTING]→READY_TO_SEND→SENDING→RESPONSE_RECEIVED→DELIVERING` 及结束）、**远端结论** `remote_outcome`（`NOT_SENT/ACCEPTED/SUCCEEDED/FAILED/CANCELLED/UNKNOWN`）、**逐图取回/保留** `delivery_state`（`NOT_STARTED/RETRIEVING/PARTIAL/READY/FAILED_RETRYABLE/UNRECOVERABLE`）、**正式采纳**（每个候选独立的 `ADOPTED` 与正式 Ref，绝不混入调用数）。`TaskState` 只作对外投影：确认后 QUEUED；经 STARTED/开始外发或远端处理为 RUNNING；有至少一张经 `prepare→retain` 的可读候选→SUCCEEDED；确定未发的预检中止、远端明确失败或本地结果确定无法交付且无可用候选→FAILED（界面区分原因）；只有已确认取消且尚无成功候选→CANCELLED；发送/远端结果证据不足→UNCERTAIN。状态一旦成功不因后续清理候选而回退历史；`available_count` 可随清理变化，但调用和尝试记录永不因此改写。`JobState` 仅由 `TaskManager` 管理，`JobState.COMPLETED` 不推出 `TaskState.SUCCEEDED`。

**先落意图，再跨发送边界。** 调度出队后、真正发送前，依次完成：①重读任务/尝试/预览快照，确认 shot、`selectedLinks` 的 `detail` 可读且实体/版本未变、`originalFrame` 与最终 prompt/params 未被改写；②重读 `PlatformService.settings()`，确认目标模型存在、enabled、`Endpoint` 完全等于确认快照且 `ServiceSetting.revision == config_revision`（覆盖配置修改、启用、换钥、删钥、换端），能力探测 revision 仍有效；③真实模式用 `CredentialStore.status(endpoint)` 确认可用；任一变化→停止并作废旧预览，不发送、不新建尝试，用户重读、重新测试并确认（若已有未发意图则记 `CONFIRMED_NOT_SENT` 且零实际调用）。④通过后先提交 `gen_send_intent(PREPARED)`（含稳定 intent_id、call_no、client_lookup、配置 revision、请求摘要），另开短事务条件领取 `PREPARED→SENDING` 并同步尝试阶段，只允许领取成功的 worker 发送，**该 SENDING 才是发送边界不清的最后一个本机事实**；再从绑定 endpoint 的凭据做短借用：`CredentialStore.use(endpoint, authorized -> { 构造本次 HTTP 请求； })` 仅构造本请求的授权物并立即返回，char[] 清零；**不在 use 回调内等待网络响应**，不把任何可复用密钥/数组存到 service、快照、日志或任务对象。`use` 因换钥/删除/权限/解码失败而未形成任何可交给传输层的请求时，证据足以确认未发：意图 `CONFIRMED_NOT_SENT`，不插入 `gen_call`，调用数为 0。⑤发送在 `use` 外异步进行：本地提交到传输队列不作供应商受理证据；自 `SENDING` 已提交起，进程退出、超时、连接中断、丢响应、无法证明传输未启动，统一 `UNKNOWN`（待核对），**绝不自动再次发送**；只有明确收到供应商响应/请求号、或供应商按原请求号确认记录/结果时，才创建或更新唯一 `gen_call`（每个 intent 至多一 call）并记其结论、已报告用量/费用。模拟 adapter 保留同样意图/调用行，但 `mode=MOCK` 单独统计且不计真实费用。`UNKNOWN` 意图不计入“实际调用数”，UI 显示“发送不明/待核对”并保留 `gen_send_intent` 原号；重开只 `reconcile` 原任务/尝试。`RemoteOutcome=SUCCEEDED` 后，只有清单与逐图下载/候选保留失败仍属本地处理：只重取原清单序号、重新 `prepare/retain` 原图，**不因零张可读而判原推理失败，也不开放新尝试**。

**各层转移（实现约束）**：

```text
Attempt.phase : PREPARED --(直接确认或 PLAN_STARTING 后 STARTED 确认OK)--> READY_TO_SEND
                 --(提交 PREPARED 意图，再条件领取 SENDING)--> SENDING
                 --(有证据)--> RESPONSE_RECEIVED --(远端有清单)--> DELIVERING --> CLOSED
Attempt.remote_outcome : 初始 NOT_SENT；出队预检/凭据失败 = NOT_SENT(确定未发)
                 SENDING 后证据不足 = UNKNOWN；服务受理 = ACCEPTED；返图清单/成功 = SUCCEEDED
                 明确拒绝/确定推理失败 = FAILED；服务确认取消 = CANCELLED
Attempt.delivery_state : 仅 REMOTE_SUCCEEDED 后 NOT_STARTED→RETRIEVING→(PARTIAL↔RETRIEVING)→READY
                         RETRIEVING 原结果不可得或本地无法恢复 = FAILED_RETRYABLE/UNRECOVERABLE
Candidate : EXPECTED→DOWNLOADING→TEMP_READY→PREPARING→RETAIN_PENDING→AVAILABLE（详见 §3.1.6(3)）
```

**失败/重试判据（替代旧“FAILED 即重试”）。** `RetryService` 只在**最新尝试的 `remote_outcome∈{FAILED,CANCELLED}`、该原推理从未确认成功、且 `delivery_state=NOT_STARTED` 或仅无候选的本地失败**时展示 P1 手动重试；必须保留当前 `TaskId` 原快照，先告知费用/未知费用，用户用新 `OperationId` 确认后新增 `attempt+1` 及新 `gen_send_intent(call_no=1)`，旧尝试/意图/调用只读保留。`remote_outcome=SUCCEEDED` 的**任何**情况（哪怕全部下载失败、全部 `prepare/retain` 失败或 TaskState 显示 FAILED/UNCERTAIN）都不允许新推理尝试，只能恢复取图/准备/retain 这些本地操作；`remote_outcome=UNKNOWN` 只按原任务请求号核对/等待用户处理，也不是失败；`NOT_SENT` 由配置/输入失效引起时必须重新预览（配置变更换新任务），不能走重试。若原输入已不可读或改变模型/参数等，也不得重试，必须新任务重新确认。重试不清空旧调用、不修改原快照；若原输入可读性变化，只允许在重新预览界面明确重选/重新确认，不改原任务快照。

**（3）逐图取回、候选保留、正式采纳分开记账。** 远端 `remote_outcome=SUCCEEDED` 仅表示已取得可定位的结果清单；它不等于下载/校验/候选保留成功，更不等于正式采纳。B 一收到成功清单就在同一短事务为每项 `ordinal=1..n` 插入 `gen_candidate(state=EXPECTED)` 并分配稳定 `CandidateId`，保存 `external_item_id`（未给则仅用清单序号与附带的不可变属性，不得伪造编号）；`UNIQUE(task_id,attempt_no,ordinal)` 从**下载前**生效，重复响应、取图重试、重开均回同一候选/同序号，不按当前库存去重后重排。清单条目冲突/缺失无法一一对应时保持待核对，不新增同序号候选。

逐图按 `EXPECTED→DOWNLOADING→TEMP_READY→PREPARING→RETAIN_PENDING→AVAILABLE` 转移。B 的 `DownloadVerifier` 在后台向授权项目临时区同目录随机名 `.part` 流式下载，限时、限总字节，按实际读取量截断超限项，核对非空、长度、SHA-256 和服务提供的可信摘要（如有）。按有限前缀选临时后缀，仅供命名。关闭落稳、原子改名再记 `temp_ref/byte_size/downloaded_sha256`。不使用供应商文件名或 URL 路径，不信扩展名，不在 B 预先整图解码。重开只复用范围合法且长度、摘要匹配的字节，残片和不匹配文件丢弃，按原 `ordinal/external_item_id` 取回。只由 Core 的 `prepare` 按共享预算检查实际格式、尺寸及完整解码，B 采用返回的 `image` 信息。损坏转 `UNREADABLE`，可重取原结果。单图超限和并发不足按 §4 区分，保留已核字节在 `TEMP_READY`，待条件允许后重试准备。单项出错不撤销其他候选。无可用图但仍可恢复时 `delivery_state=FAILED_RETRYABLE`，原结果和本地字节均不可恢复才记 `UNRECOVERABLE` 并说明。远端 `SUCCEEDED` 保持不变，任一项可用即可显示任务成功，零张也禁止重新推理。

每次 `ResourceService.prepare(session, temp_ref的授权文件)` 得到**本次会话新的** `PreparedImage(preparation,image,extensionMismatch)`：即使同图也独立准备。若 `extensionMismatch` 为真，先提示差异再按核实格式登记；成功后在候选行记 `preparation_id, resource_id, media,width,height,access`，状态 `RETAIN_PENDING` 并在调用前持久新 `retain_operation_id`，再调 `CandidateService.retain(new Write(session,retainOpId,null,null,null), new Incoming(task,attempt,ordinal,candidate,image.id,prepared.preparation))`。`CandidateParticipant.attach` 仅在 app 同一事务中核对 task/attempt/ordinal/candidate/来源、确认该准备未重复，`CoreParticipant.occupy` 转为候选占用。`Result` 按 §4.1 落实并交付。`CHECK` 保留原依据供核对；`OK`→候选 AVAILABLE；`FAILED` 确认未提交才把本候选置 `RETAIN_FAILED`，只有自己本次会话仍有效的未消费准备可 `release`，可重试保留但不再推理；`UNKNOWN` 保留 `RETAIN_PENDING`，以原 `OpKey(project,RETAIN,retainOpId)` 查 `AssetCommandService.receipt`/`ProjectService.pending`，未得到确定未提交前不新 prepare、不新候选；跨重启旧会话 PreparationId 不可复用，查明原登记未提交且需要重新准备时才可从可验证临时文件或原结果重取并建立新的准备。不能让 `retain` 的 FAILED/UNKNOWN 回头改变 `gen_call` 的远端成功或用它触发新尝试。

`adopt` 未知只查原 `ADOPT` 操作，确定失败再复验原候选能否恢复审核（见 §3.1.6(7)）；`clean` 只把候选置 CLEANED/解除占用，不改写原调用 `remote_outcome=SUCCEEDED`、用量、TaskState 已成功事实。已确认取消、不属于原任务、旧 attempt 的迟到响应不得新登记候选；已有候选仍按原证据保留，拒绝原因可查。

**（4）取消（P1）与手动重试（P1）**。队列中尚未取得发送权（未建意图或意图仍为 PREPARED，条件更新与领取互斥）时取消：同一事务关闭未发意图为 `CONFIRMED_NOT_SENT` 并置该 attempt `remote_outcome=CANCELLED`、TaskState=CANCELLED，实际调用数为 0、不调用 adapter；若计划内则随后按 §3.1.6(7) 向原步骤反馈 `CANCELLED`。运行中先看任务快照 `canCancel`，仅 `YES` 才发协作取消并显示 `CANCELLING`（未确认前仍按原 `remote_outcome`）；服务确认 `CANCELLED` 且尚无成功候选才转 CANCELLED，取消未确认保持原/`UNKNOWN`，不承诺停止计费。若服务先成功或迟到响应证明原请求成功，保留实际结果及原调用，不能伪报取消成功、更不能把迟到结果改造成成功候选之外的“取消”。任何已确认取消后的晚到结果不得转为可用候选。

**P1 手动重试的新判据**：只对**最新尝试** `remote_outcome∈{FAILED,CANCELLED}`、已有证据证明该原推理未成功且尚无任何成功候选提供。`remote_outcome=UNKNOWN` 仅查原请求；`SUCCEEDED` 即使无候选可保留也只重取/保留；`NOT_SENT` 由配置/输入失效引起时必须重新预览，必要时新建任务。用户看到该任务已记录费用或未知费用后，新 `OperationId` 确认才在**同一 TaskId** 下插 `attempt_no=原最大+1`、`retry_of=原尝试`，仍沿用原 `task_inputs/prompt/Endpoint/Parameters/originalFrame`，其新 `gen_send_intent` 从 `call_no=1` 起；旧尝试、意图、实际调用永久保留。同一确认重放只增一次；原输入版本已经不可读时只能回到预览重新选择并重新确认，不能静默换当前版；任何输入、模型、参数或接收端变化→新任务重新确认。重试不是“重新发送旧尝试”：旧尝试不可重新外发，旧迟到回调的 `attempt_no` 与新最新不同必须丢弃。

**（5）核对（reconcile）与四态。** `GenerationPort.reconcile(session,task,attempt)` 核对活动项目、会话和原尝试。B 的 `AttemptRepository` 以任务及尝试号查 `gen_attempt`，关联同键 `gen_send_intent`，按 `intent_id` 左联 `gen_call`，逐 `call_no` 核对端点、模型、配置和请求摘要。三个标识各有来源。

- `gen_send_intent.intent_id` 是 B 发送前固定的本地身份。只有原 adapter 确认提供商支持此客户端标识透传和反查、`client_lookup` 为真且构造请求强制携带原号，才可按此号查证。它不能填入供应商编号列。
- 供应商响应或可核实的查询结果给出的请求号写 `gen_call.provider_request_id`，唯一对应此次尝试的外部作业号写 `gen_attempt.external_job_id`。均可空。短事务按原意图更新发送证据、调用及尝试，重复回调只补充同一调用，冲突标识不覆盖。查询按原服务支持的精确请求号、作业号或合格客户端号定位。多个调用不可用含混的作业号相互代认。
- `SENDING` 后无可靠关联、查无记录、证据冲突或当前不可查时，未决结果保持 `UNKNOWN`，任务显示 `UNCERTAIN`，不得猜测、补造调用或重发。已核实成功不回退，只恢复本地交付。按原号证实处理、明确失败、确定取消或成功才分别记 `ACCEPTED/FAILED/CANCELLED/SUCCEEDED`。成功清单先逐项落 `EXPECTED`，再按 §3.1.6(3) 处理。

`Result` 映射：始终有可信本地结果→OK；`SESSION_INVALID/STALE_QUERY` 为 FAILED 并丢旧响应；外部无法核对不能写为 FAILED。`status` 只读；`quiesce(session,detachConfirmed)` 先关普通新提交，等关键事务/图片/发布收尾；若仍有可跨重启核对的外发，只有 `detachConfirmed=true` 且原任务/尝试/发送意图及可靠关联依据已持久、用户知情的情况下才停本地等待并允许交接；否则返回 FAILED/STATE_CONFLICT（不成功交接）；`resume(session)` 重新绑定新 Session、重建不重发，支持恢复发现。重开按 `gen_send_intent.state` 决定：`PREPARED` 未领取，核实旧执行已停后归为确定未发，待重新确认；`SENDING` 无证据立即进入 `UNKNOWN` 待核对；`CONFIRMED_NOT_SENT` 永不补发；`CONFIRMED_SENT` 只取原结果。重开不自动创建新任务/尝试，不自动对 UNKNOWN 重发。

**（6）采纳、清理与恢复**。`CandidateWorkflow.adopt` 只针对当前 `CandidateView`（从 Repository 当前 revision 重新构造，不信 UI 自报来源）。**首次提交不得用最新摘要替换生成时看到的依据**：`observedInputs` 严格取 `source.inputs` 的输入顺序，逐项填 `Link.input` 的原 Ref；`expectedFrame` 取 `source.originalFrame`（新画格为 null）。先用 `AssetQueryService.summary/detail` 读取各现行 Ref 和目标当前版，只为在表单/对比区单独展示“生成用版｜现行版”，**不能把这些现行值预填进首次 `Adoption`**。首次构造 `Adoption(view,name,expectedFrame=source.originalFrame,observedInputs=原inputs映射,sourceNote,changeNote)`，随机生成新 `Write.id`，调 `CandidateService.adopt(write,adoption)`。正常无差：`OK`→Receipt 的正式版定位和候选关联；生成时已变化：`CHECK`→展示 `Problem.differences`（输入和目标两类差异各列原/现行 Ref）、`matches` 与 `Evidence`，保留候选和用户输入，不写正式。**只有用户明确选择继续并确认了刚展示的差异后**，才用新 `Write.id`、`confirmed=Evidence(problem.evidence.prior, problem.evidence.token)`，把 `observedInputs`/`expectedFrame` 更新为 CHECK 结果中该 token 绑定的现行观察值；仍保持原 `GenerationSource`（含原 inputs/originalFrame）不变。再次发生变化则再做一次 CHECK，不得复用旧 token；普通 `STRUCTURE_CONFLICT` 不能靠 Evidence 强压，须重读计划/基准后由用户重新决定。

`FAILED` 按 Code 分：可读性问题禁归档，候选仍保留；`UNKNOWN` 找 `ProjectService.pending` 原操作和 `AssetCommandService.receipt(Query,new OpKey(project,ADOPT,oldWrite.id))`，不重提。`CandidateParticipant.lock` 只在 app 的同一短事务内核对 candidate/revision/image/source 并设置**仅事务内可见**的锁定标记；`link` 在同一事务写本模块 `ADOPTED` 和正式 Ref。**不把 `ADOPTING` 作为锁外先提交的持久候选状态**：失败/异常让事务回滚为 `AVAILABLE`；成功时 `link` 与正式版本一起提交成 `ADOPTED`；提交成功但应答丢失，重开由原 receipt/pending 查到 `ADOPTED` 和同一 Ref，不会永久卡住。UI 的“采纳处理中”来自 `ProjectService.pending` 的未交付操作，不要求候选持久写 ADOPTING。`CandidateService.adopt` 返回 OK 时不自动换页面，页由 `replaceSlots` 单独确认。

`clean` 仅在用户逐项确认 `Cleanup(candidate,image,revision)` 后调用。app 先按原命令查重，第一短事务用 `CandidateParticipant.lock` 复验身份、图、修订和未归档状态，Core `reserve` 检查其他长期或临时占用。来源缺项不阻止清理。跨事务只有 Core 的清理保护，B 从未交付操作显示处理中，不设独立持久锁。事务外由 Core `isolate`，第二短事务再次 `lock` 只放行本清理操作自己的标记，排斥在途采纳和其他清理。B 的 `markCleaned` 仅改候选，Core `finish` 同事务解除占用并写回执。重开由 app/Core 恢复，确定未提交才复原，确定成功才完成隔离件清除，未知保留隔离和保护、核对原键。B 不删原件、任务、尝试或调用，不改写成功历史、用量或外部留存。

**（7）计划内生成与正式写入的交接（PI-21，SRS T10）。** `Location(View.GENERATE, session, exact=已保存shotRef, plan=planId, step=stepId)` 同时给出分镜、计划和步骤；只打开项目或只带 plan 不够。定位只读，不启动任务。B 首先用 `UpdatePlanService.get(Query,plan)` 读完整 `Plan`，按 `Location.step` 找唯一 `Step`，验证活动项目/Session、`Step.spec.work` 与入口相符、`Step.spec.id` 及目标/输入要求；同时用 `AssetQueryService.detail` 核实 `exact` 为要求的已存分镜，`Step.spec.base` 为待重绘画格原稿，二者分别与快照的分镜、`originalFrame` 对照。`Step.state` 为 `WAITING`/`DONE` 时不得建新任务；`RUNNING` 只能加载已绑定 `Step.task/Step.attempt` 的旧任务核对；`AWAITING_ACCEPTANCE` 只显示其已有候选，不重生成；只有 `READY`（或经用户确认重做且 Core 接受的 `BLOCKED`）才可发起。若计划状态、原稿/输入、绑定或过期依据无法确认，展示 `Step.message`/失败原因并停止，不自行改 Step、不换当前版。

**外发前的 Core 交接顺序。** 先生成新的 `TaskId`、随机 `OperationId`，在本地短事务保存 `gen_task.plan_id/plan_step_id` 和 `gen_attempt.plan_id/plan_step_id/plan_revision_seen/start_feedback_operation_id`（`phase=PLAN_STARTING`, `remote_outcome=NOT_SENT`，还没有 `gen_send_intent/SENDING`）；随后以新反馈 OperationId 构造 `Write(session, feedbackId, null, null, step)`，调用 `UpdatePlanService.feedback(write,new Feedback(plan,step,seenPlanRevision,Fact.STARTED,task,attempt, null, message))`。这个操作就是计划启动确认，**不得跳过或先发 HTTP**。`OK` 后重读 `UpdatePlanService.get`，确认该 `Step.state=RUNNING` 且 `Step.task=task`、`Step.attempt=attempt`（Core 已复验前置/目标/输入）；再执行 §3.1.6(2) 的出队复验、端点 revision/凭据检查后才允许 `READY_TO_SEND→SENDING`。若 `feedback` 返回 `CHECK/FAILED`：**先以原 `feedbackId` 查 `AssetCommandService.receipt(Query,new OpKey(project,FEEDBACK,feedbackId))` 并重读 `get` 核对原结论**，不发送、不换号重报；`phase=PLAN_STARTING` 的本地任务可保留为未外发记录但 `remote_outcome=NOT_SENT`，待用户修正后按新的有效状态重新确认。若 `feedback` 为 `UNKNOWN`：**仍不发送**；用同一原 `OpKey` 与 `UpdatePlanService.get` 按原操作/原步骤核对——只有原键查回 OK、绑定为 `RUNNING` 且用户确认继续，才允许尚未外发的原任务开始，读不到确定证据就保留待核对，不换号重报也不发请求。重复确认同一反馈号按 `UpdatePlanService.feedback` 的 OpKey 去重；任何重读发现输入或 target 已变、任务快照不一致，停止外发并显示需要重新确认。

**候选就绪与采纳/页面写入。** 只要第一次得到 `AVAILABLE` 候选，就先读最新 `Plan.revision`，以新的 `ready_feedback_operation_id` 和 `Write(session,id,null,null,step)` 报 `Feedback(...,Fact.READY_TO_ACCEPT,task,attempt,null,message)`；成功只让 Core 把该步骤置 `AWAITING_ACCEPTANCE`、后继仍等待，**不自动采用、不自动换页**。若 `READY_TO_ACCEPT` 未知，原候选仍保留并可由原反馈 OpKey 核对；不得因反馈失败而新建尝试或重复推理。若最新尝试确定 `FAILED`/`CANCELLED`，只在有证据后反馈 `Fact.FAILED`/`Fact.CANCELLED`，使对应步骤及后继受阻，独立步骤仍可继续；发送/结果 `UNKNOWN` 时不伪报 FAILED，保持 RUNNING/待核对；`remote_outcome=SUCCEEDED` 但取图/保留失败的本地恢复见 §3.1.6(3)，若明确不可恢复才反馈本地失败并说明原推理已成功、不得重发。

计划内 `CandidateService.adopt`、`AssetCommandService.savePage` 和 `replaceSlots` 的 `Write` **必须把 `step=stepId` 传给 Core**（`submitted` 等其它字段仍按各自规则填写），由 Core 在正式写入的同一事务内复验目标、步骤状态、实际输入、前置成果及生成任务当前尝试，并完成该步骤。采纳仍遵守 §3.1.6(6) 的首次观察值、CHECK 重确认与同事务 `link`；页面保存/换图仍分别服从 §3.2 的 DraftMark、orderRevision/linkRevision 与逐格确认。正式写入 `OK` 的 `Receipt.key` 是唯一成功凭据；B 重读计划可见步骤已完成，**不把候选就绪、`savePage` 只生成页版本或 `replaceSlots` 单独完成当作自动完成另一环节**。如需要以 `Fact.SAVED` 补齐显示，只能在取得该正式 `Receipt` 后以 `Feedback.saved=receipt.key`、生成原 task/attempt（页面均空） 和最新 `Plan.revision` 调 `feedback`；它只核实原回执、不再次推进，不因反馈 OK/未知/失败而再次保存或重提原写。`Write.step` 仅关联本步骤反馈和正式保存，不能借它替别的步骤或自动推进后继；旧尝试的迟到回调（`attempt` 与 `Step.attempt` 不同）只能原样查证，不能反馈 `READY_TO_ACCEPT`/采纳或影响新尝试。

**重开与失败恢复（B-R01，对照 Core J15、S10）。** 先按 §4.1 核对未交付操作和原任务，再读 `Plan`。`WAITING` 不启动，`RUNNING` 仅恢复原上下文，`AWAITING_ACCEPTANCE` 重读待采用成果，`DONE` 只读正式结果。区分三条路径。

1. **P0，结果未明。** `UNKNOWN` 只查原键，外发结果仅核原尝试。计划状态、事件或旧草稿都不能替代成功回执。禁止换号、重报反馈、继续发送或自动推进。查回成功按原结果落实，查回 `CHECK` 展示差异，保留原稿等待核对。
2. **P0，仅采纳或正式保存确定失败。** 重读原操作结论和计划。若仍在执行或待采用，以独立 `FAILED` 反馈记录本地失败并核实 `BLOCKED`。已受阻不重复报告。只阻塞本项及其后继。核实基准、实际输入和前置成果未失效，生成项另查原 `task/attempt`、候选未采纳、修订及保护可读，页面项核对原草稿、次序和位置。仍有效则用最新计划修订反馈 `READY_TO_ACCEPT`，重读 `AWAITING_ACCEPTANCE`，只开放用户再次确认采用或保存（新写入号）。原尝试查实已有可读候选也走此恢复路径。任一反馈未知先核原键，复验不通过则停在核对界面。全程不新增推理。
3. **P1，主动重试。** 仅在 §3.1.6(2) 判据成立、用户重新确认费用与原输入、前置满足时，才可为同任务新增尝试并重新 `STARTED`。T10 中甲的两次模拟尝试分列，不计真实调用。两条路径均不重做独立成功项丙。甲 2 正式采用只解除乙等待，乙页另行确认换上格后才增版，下格不动。

#### 3.1.7 处理流程（正常与失败、恢复分支）

**直接入口主流程（模拟服务，T04/T16）**：工作台定位 `View.GENERATE` 且 `Location.exact=shotRef`→B `detail` 读分镜并验证可读、取可选角色/场景的明确版本→`PromptComposer` 呈现有出处的草稿→用户核对选择、最终文本、模型、参数与风险→B 生成 `GenerationPreview`（未写正式）→确认号 `OperationId` 唯一插入任务/输入/尝试 1（QUEUED，PREPARED）→调度出队后重验快照/设置 revision/凭据→落 `gen_send_intent` 为 SENDING→模拟 adapter（无网络无凭据）返回 2 张→证据形成时写 `gen_call`（remote_outcome=SUCCEEDED）并按清单插入两个 `gen_candidate EXPECTED`→逐图下载临时文件、核验字节、原子落 `temp_ref`、Core `prepare` 受限解码→`retain`→`CandidateView` 可用、available=2、任务 SUCCEEDED→`TASK_CHANGED/CANDIDATE_CHANGED` 通知→UI 可逐张放大与核对来源。正式画格只有用户确认 `adopt` 且有 `Receipt` 后才出现；页面不变。若取图/retain 局部失败，见 §3.1.6(3) 只恢复原图原候选，不新增推理。

**计划内主流程局部时序（PI-21/T10，B-D01）**

```mermaid
sequenceDiagram
    actor U as 用户
    participant B as B 计划内生成
    participant P as UpdatePlanService
    participant C as Core 正式写入
    U->>B: Location(GENERATE, exact=shot, plan, step)
    B->>P: get(Query,plan)，读 Step/state/base/inputs/revision
    U->>B: 核对输入与费用，确认开始生成
    B->>B: 保存任务+attempt 关联 plan/step/revision（无发送）
    B->>P: feedback(Write(step), Feedback(plan,step,rev,STARTED,task,attempt))
    alt OK 且重读 Step=RUNNING, task/attempt 一致
        B->>B: 出队复验 configRevision/凭据 → gen_send_intent SENDING → 外发
        B-->>B: 模拟尝试成功，逐图取回、prepare、retain
        B->>P: feedback(...,READY_TO_ACCEPT,task,attempt)（仅有可读候选）
        P-->>B: Step=AWAITING_ACCEPTANCE，后继仍等待
        U->>B: 确认采用候选（新的 OperationId）
        B->>C: CandidateService.adopt(Write.step=step, Adoption)
        alt 采纳成功
            C-->>B: OK Receipt(key)，步骤完成，乙仍用旧图
        else 确定仅采纳失败
            B->>P: 报 FAILED，核实 BLOCKED，复验同一候选
            B->>P: READY_TO_ACCEPT，回待采用，等用户确认
        else 结果未明
            B->>C: 只查原 ADOPT 键，不反馈失败或重提
        end
        opt 已核实甲正式成功且乙就绪
            U->>B: 定位乙页，读取后确认开始
            B->>P: STARTED，重读 RUNNING 与前置正式成果
            U->>B: 核实旧图及位置，确认仅换上格
            B->>C: replaceSlots(Write 含乙 step 和 DraftMark, Swap)
            C-->>B: 成功同事务登记乙新页及 DONE，按原键落实交付
        end
    else CHECK/FAILED 或 feedback UNKNOWN
        B-->>U: 不发送；显示原因，UNKNOWN 以原 OpKey/计划 get 核对
    end
```

**异常/恢复表**：

| 情况 | 处理与可观察结果 | 禁止 |
| --- | --- | --- |
| 空/超长/受限文本、参数非法、地址含凭据 | 在预览/确认前 `FAILED/INVALID_ARGUMENT` 或语义校验，定位字段并保留其它输入；超已知限制要求调整，未知不承诺支持 | 自动截断、自动加参考图、把空文本发送 |
| 配置/凭据改变、服务禁停 | `ServiceSetting.revision`、能力结论/Probe revision、`CredentialStore.status` 复验失败；旧预览作废，不发请求，重新配置、测试与确认 | 沿用旧结论、回显或保存密钥、跨 endpoint 复用凭据 |
| 网络前预检/凭据失败（配置变化、换钥/删钥、请求未进入传输） | 已有未发意图记 `CONFIRMED_NOT_SENT`，`gen_attempt.remote_outcome=NOT_SENT`，零 `gen_call`；旧预览失效，重新测试/预览/确认（改变服务则新任务），无成功候选 | 记一条实际调用、沿用旧确认、继续用旧端点/旧 revision、在 use 内等响应 |
| 已落 SENDING 后超时/回执丢失/重启 | `gen_send_intent=SENDING/UNKNOWN` 单列待核对，不插 `gen_call`；只能 `reconcile` 原任务/尝试/原请求；服务有证据才补调用/结果 | 自动重发、自动新建意图/尝试、以查无记录判 FAILED、把本地错误当远端未执行 |
| 远端成功但取图/解码失败 | `remote_outcome=SUCCEEDED` 与 `delivery_state=FAILED_RETRYABLE` 保持；只按原清单 ordinal/external_item_id 重取；有可读并保留则 SUCCEEDED，其余失败单列；永久无原结果标 UNRECOVERABLE，禁止新推理 | 用缓存/缩略图顶替原件、坏图进入可采纳、零候选即判原推理失败或重发 |
| `CandidateService.retain` 为 CHECK/FAILED/UNKNOWN | CHECK 显示差异；FAILED 只判本候选本地保留失败，`remote_outcome` 不变；UNKNOWN 以 `RETAIN` 原 OpKey/原 Write 查回执；原准备未明绝不重复消费 | 重 prepare 新候选、创建另一个 CandidateId、释放可能受保护的准备、据候选失败开新尝试 |
| P1 排队/运行中取消、迟到响应 | 见 §3.1.6(4)：零调用取消；明确能力才 CANCELLING，确认后才 CANCELLED；迟到结果隔离，不入候选 | 用本地 TaskManager.cancel 宣称远端取消；确认取消后接受迟到成功 |
| 采纳期间上游或原稿变 | 首次按 GenerationSource 原输入/原 originalFrame 提交；CHECK 带两类 `differences` 与 Evidence；用户明确重确认才用新 Write.id+Evidence 更新观察值，来源快照不变 | 以当前版重建 GenerationSource 或预填 observedInputs/expectedFrame、强制覆盖 Core 冲突、自动把结果换进页面 |
| 采纳/清理中断、回执丢失 | 只按原 OpKey 查询 pending/receipt；联合事务要么全部生效要么全滚回；清理隔离由 app 重开核对恢复；原候选/资源保护继续 | B 直接改 Core 表、重试另开新号、清理已归档或在途资源 |
| 切换项目/关闭 | `quiesce` 保存原任务并阻断新提交；`detachConfirmed=true` 且可恢复才停本地等待；成功切换后旧 Session 回调整体丢弃，回原项目由 `resume/reconcile` 核对，不重发 | 用旧 TaskId/Query.request 写新项目、新项目自动继续旧任务、持旧项目轮询 |
| 计划内生成/正式保存 | 先 `get(plan)` 读 Step 与 revision；任何外发前 `feedback(STARTED)` 确认绑定并复验；`CHECK/FAILED/UNKNOWN` 都不外发；保存确定失败且原成果有效时复验恢复待采用，候选就绪仅 `READY_TO_ACCEPT`；采纳/页面保存/换图带 `Write.step`；`SAVED` 只核原回执 | 跳过 STARTED 直接发、旧尝试回调完成新步骤、候选就绪即自动换页、用 SAVED 再推进或改写原写 |

#### 3.1.8 类设计

**3.1.8.1 类图**

```mermaid
classDiagram
    class GenerationPort {
        <<interface>>
        +status(Query,TaskId)
        +reconcile(Session,TaskId,int)
        +quiesce(Session,boolean)
        +resume(Session)
    }
    class GenerationService {
        -GenerationRuntime runtime
        -TaskCoordinator coordinator
        +status(...)
        +reconcile(...)
        +quiesce(...)
        +resume(...)
    }
    class GenerationRuntime {
        -Session session
        -TaskCoordinator coordinator
        -ProviderRegistry providers
        +begin()
        +quiesce(boolean)
        +close()
    }
    class TaskCoordinator {
        -TaskRepository tasks
        -AttemptRepository attempts
        -CallRepository calls
        -TaskExecutor executor
        +submit(GenerationPreview,OperationId)
        +dispatch(TaskId)
        +onWorker(WorkerEvent)
        +cancel(TaskId,OperationId)
        +retry(TaskId,OperationId)
    }
    class SendIntentCoordinator {
        -SendIntentRepository intents
        -CallRepository calls
        -PlatformService platform
        -CredentialStore credentials
        +dispatch(AttemptLease)
        +recordEvidence(WorkerEvent)
    }
    class PlanHandoffCoordinator {
        -UpdatePlanService plans
        -TaskCoordinator tasks
        -CandidateRepository candidates
        +startPage(Location)
        +restoreAcceptance(Step)
        +admit(Location,GenerationPreview)
        +started(TaskId,int)
        +readyToAccept(TaskId,int)
        +closed(TaskId,int)
        +saved(Receipt)
    }
    class DeliveryRecoveryService {
        -CandidateRepository candidates
        -ResourceService resources
        +recover(TaskId,int)
    }
    class TaskExecutor {
        -ImageProviderAdapter providers
        +run(AttemptLease)
        +fetchOriginal(AttemptLease)
    }
    class SubmissionService {
        -PromptComposer prompt
        -ContextDraftService context
        -TaskCoordinator coordinator
        +preview(Location)
        +confirm(preview,OperationId)
    }
    class CancellationCoordinator {
        +cancel(OperationId,TaskId)
    }
    class ReconcileService {
        +reconcile(Session,TaskId,int)
    }
    class RetryService {
        +retry(TaskId,OperationId)
    }
    class CandidateWorkflow {
        -ResourceService resources
        -CandidateService candidates
        -CandidateRepository repo
        +retain(task,attempt,ordinal,candidate,prepared,Write)
        +adopt(view,AdoptionForm,Write)
        +clean(Cleanup,Write)
        +observe(view)
    }
    class CandidateParticipantImpl {
        +attach(Write,Incoming)
        +lock(Write,CandidateCommand)
        +link(Write,CandidateId,Ref)
        +markCleaned(Write,Cleanup)
    }
    class ProviderRegistry {
        -List~ImageProviderAdapter~ adapters
        +select(Mode,Endpoint)
    }
    class ImageProviderAdapter {
        <<interface>>
        +probe(Endpoint)
        +submit(AttemptLease, BilledCall)
        +query(AttemptLease)
        +cancel(AttemptLease)
        +fetch(AttemptLease)
    }
    class TaskRepository {
        +insertTask(...)
        +find(TaskId)
        +list(Session,Filter)
        +updateState(...)
    }
    class AttemptRepository {
        +insert(...)
        +claim(...)
        +update(...)
        +current(task)
        +findEvidence(TaskId,int)
    }
    class SendIntentRepository {
        +insertPrepared(...)
        +claimSending(...)
        +find(...)
        +recordEvidence(...)
        +listByAttempt(...)
    }
    class CallRepository {
        +insert(...)
        +finish(...)
        +listByTask(...)
    }
    class CandidateRepository {
        +insertOrGet(...)
        +lockForAdoption(...)
        +markAvailable(...)
        +link(...)
        +markCleaned(...)
        +list(...)
    }
    GenerationService --> GenerationRuntime
    GenerationRuntime --> TaskCoordinator
    TaskCoordinator --> TaskRepository
    TaskCoordinator --> AttemptRepository
    TaskCoordinator --> CallRepository
    TaskCoordinator --> TaskExecutor
    TaskCoordinator --> SendIntentCoordinator
    TaskCoordinator --> DeliveryRecoveryService
    SendIntentCoordinator --> SendIntentRepository
    SendIntentCoordinator --> CallRepository
    SendIntentCoordinator --> ProviderRegistry
    PlanHandoffCoordinator --> TaskCoordinator
    DeliveryRecoveryService --> CandidateRepository
    DeliveryRecoveryService --> ResourceService
    TaskExecutor --> ImageProviderAdapter
    SubmissionService --> TaskCoordinator
    ReconcileService --> TaskCoordinator
    CandidateWorkflow --> CandidateService
    CandidateWorkflow --> ResourceService
    CandidateWorkflow --> CandidateRepository
    CandidateParticipant <|.. CandidateParticipantImpl
    CandidateParticipantImpl --> CandidateRepository
    ProviderRegistry --> ImageProviderAdapter
```

**3.1.8.2 类说明与关键方法**

| 类/包 | 职责和主要字段 | 关键方法、输入/返回、异常与协作 |
| --- | --- | --- |
| `GenerationService`（task） | 实现 `GenerationPort`；持有 Runtime，无 UI 可调用的推测式 getter | `status(Query,TaskId) : CompletionStage<Result<TaskView>>`：session 核验后只读仓库；`reconcile(Session,TaskId,int)` 查原尝试；`quiesce(Session,boolean)` 只有在安全停稳时 `OK(Unit.DONE)`，否则 `FAILED(STATE_CONFLICT/SESSION_INVALID)`；`resume(Session)` 建新 runtime，幂等/不接受旧 session。所有异步完成回到调用时不能假设 FX；只暴露不在旧会话上的结果 |
| `SubmissionService`/`GenerationPreview`（task） | `preview` 冻结正式 ref、输入链接、prompt、Endpoint、Parameters、setting revision、能力版本和费用风险；`confirm` 在一个事务插入 task+inputs+attempt | `confirm(Preview,OperationId) : CompletionStage<Result<TaskView>>`：同号同内容幂等；session/project/版本/配置再检；成功提交后才入队（QUEUED）。没有外发直接返回成功；CHECK 只用于需用户重看的状态，参数错误为 FAILED/INVALID_ARGUMENT。调用 `AssetQueryService.detail/summary`、`PlatformService.settings`、`CredentialStore.status`，写 B 表，事务成功后才可 publish TASK_CHANGED |
| `TaskCoordinator`（task） | 单一命令串行器，管理内存队列与 worker；持久状态是唯一事实。字段：repository、`Map<TaskId, AttemptLease>`、关闭标志、Clock | `submit(preview,opId)` 调 SubmissionService；`dispatch(taskId)` 领取 QUEUED attempt（持久 CAS）并提交 executor；`onWorker(WorkerEvent)` 先验 task/attempt/session 代次和 `runToken`，旧迟到事件丢弃，再事务更新 attempt/call/candidate 状态及任务摘要，成功提交后发事件；仅控制线程改内存 map。`cancel/retry` 经 Cancellation/Retry；`quiesce` 阻新受理并等关键写入、返回安全状态。异常转 `FAILED/INTERNAL`，只有造成副作用的未知转 `UNKNOWN` |
| `SendIntentCoordinator`（task） | 出队 + 实际发送前复验、发送边界证据。字段：SendIntentRepository、CallRepository、CredentialStore、PlatformService、Clock；不缓存密钥 | `dispatch(AttemptLease)` 重读 setting/revision、endpoint enabled、preview refs/current inputs、credential status；写 `gen_send_intent PREPARED→SENDING` 后才交传输；`use` 仅构造授权请求后立即返回；确定未发记 CONFIRMED_NOT_SENT 零调用，SENDING 无证据记 UNKNOWN；收到响应/回查证据时 `recordCall(gen_call)`。复用 `gen_send_intent` 原号，不生成第二意图/调用 |
| `PlanHandoffCoordinator`（task） | 计划带入场；与 TaskCoordinator 串行命令协作。字段：UpdatePlanService、Task/Candidate repo、当前 Session；步骤 revision 只作反馈的 expectedRevision，不缓存为永久事实 | `admit(Location,Preview)` 读 Plan/Step，仅 READY 或经确认可重做才建带 plan_id/step_id 的任务；`started(attempt)` 先持久反馈 op id 再 feedback STARTED，OK 后重读绑定 RUNNING；`readyToAccept/closed` 用 Fact.READY_TO_ACCEPT/FAILED/CANCELLED；`saved(receipt)` 只对原 `Receipt.key` 做 SAVED 核对；`startPage` 不绑生成任务，`restoreAcceptance` 复验 BLOCKED 的原有效候选或页面稿，反馈未知只查原键。 |
| `TaskExecutor`/`ProviderRegistry`（provider） | adapter 按 `Endpoints` id+Mode+address+model 查表，不按地址字符串猜；`ImageProviderAdapter` 只在授权凭据回调中使用 char[] | `submit(AttemptLease,BilledCall)` 产生 `RawResponse`（图像字节流/临时路径、外部 request/job id、能力声明、报告用量、明确拒绝）；`fetchOriginal` 只按已存结果号取图；`query` 无能力返回 `Support.UNKNOWN` 而非伪造；`cancel` 同。超时、鉴权、限流、拒绝、取回失败区分 `ProviderErrorKind`，不能把所有错误吞成“失败”。Mock 零网络零凭据；真实 HTTP 由 JDK `HttpClient` 经注入 `Clock`/sleeper 以便测试 |
| `ReconcileService`/`RetryService` | 只核对原 `TaskId/attempt` 的意图与 provider 证据；Retry 仅对最新尝试 `remote_outcome∈{FAILED,CANCELLED}`、原推理未确认成功且无成功候选者创建同任务 attempt+1 | `reconcile` 返回 Result<TaskView>；`SENDING/UNKNOWN` 无证据保持 UNCERTAIN，`SUCCEEDED` 只恢复原结果；处理返回同重放；`retry(taskId,newOpId)` 重验 remote_outcome、原输入可读、费用提示确认，写 `operation_id` UNIQUE 的 attempt 和新 `gen_send_intent(call_no=1)`。`NOT_SENT`/UNKNOWN/SUCCEEDED 均 `STATE_CONFLICT` 不允许新推理 |
| `CandidateWorkflow`/`DeliveryRecoveryService`（candidate） | 方法参数全部使用契约 DTO：`CandidateView(GenerationSource,ResourceId,long)`、`Incoming`、`Adoption`、`Cleanup`；缓存只是视图，不用它批准 | `retain/adopt/clean` 只转调 `CandidateService`；`DeliveryRecoveryService` 按 `(task,attempt,ordinal)` 原子取回/校验/重取原结果、临时文件和 prepare→retain 本地恢复；`retain` UNKNOWN 以原 Write/receipt 核对；adopt CHECK 按原始快照构造初值、后续仅用 Evidence 绑定值更新。`DownloadVerifier` 只核下载字节，已保留候选预览经 `acquire` 后用 `ImageHandle` try-with-resources；任何阶段不跨线程等待事务 |
| `CandidateParticipantImpl`（candidate） | 仅通过组装注入，不暴露到工作台服务表；实现冻结 `CandidateParticipant`。字段：`CandidateRepository`，不持 `Session` 全局 | `attach(Write,Incoming): Result<Unit>` 验 task/attempt/ordinal/candidate/image/preparation 与本模块现有记录，不新建独立写事务；`lock(Write,CandidateCommand): Result<Unit>` 仅接受 Adoption/Cleanup，比对身份、revision、image、状态和占用，仅 Adoption 加验尝试和完整来源，Cleanup 二次核验仅放行本操作的保护；`link(Write,CandidateId,Ref): Result<Unit>` 写采纳关联；`markCleaned(Write,Cleanup): Result<Unit>` 只更新已隔离的候选。任一失败返回 Result，由 app 回滚应回滚的一切；方法内不得抛泄漏底层异常 |
| `TaskRepository`/`AttemptRepository`/`SendIntentRepository`/`CallRepository`/`CandidateRepository`/`GenerationSchema`（store） | 以 `persistence` 在项目事务中提供的 B 表限定语句和参数绑定访问 B 表，不取 JDBC 连接；映射不可变 domain 快照（不放 FX/HTTP 对象），查询按 project/session 范围 | `insert/claim/find/list/updateState` 均带 expected state/revision 条件；`claim` 用事务/CAS 防双 worker；`findEvidence(task,attempt)` 按 §3.1.6(5) 左联意图及调用，核实可用的关联号；`gen_call` 只能由有发送证据的意图升级插入一次；Schema 迁移按 `generation` 模块版本、备份先于迁移，新版本不识别时拒绝；不在 Repository 做网络/解码 |
| `ResultCodesAdapter`（共享） | 持有 ProjectService、AssetCommandService 和当前作用域，在任务、页面和反馈入口复用 | `deliver(key,outcome)` 按 §4.1 幂等落实终态再确认交付；`recover(key)` 只查原操作。外层失败不覆盖原结论 |
| `ConnectionService`、`EndpointCapabilityCache`（task/provider） | `ServiceSetting.revision` + endpoint 身份 -> 最近测试时间/已核实能力/Support；变更设置/凭据即作废旧项；失活/切换清会话缓存 | `probe(setting): CompletionStage<Result<ProbeView>>` 只用不带创作内容的安全请求；成功显示测试时间与能力，未核实为 UNKNOWN；结果缺失或失效不自动默认支持；不可用给出 `PROVIDER_UNAVAILABLE`/`CREDENTIAL_UNAVAILABLE` 及重配入口；模拟永远可用但显示模拟 |
| `TaskHistoryQuery`/`UsageViewMapper`/`CostFormatter`（history） | 按 task 取尝试序列 1..n、发送意图、实际调用用量/费用/候选/归档（只读本模块）；分页稳定按 task.createdAt/ID | 返回不可变 `TaskHistoryView`/`UsageLine`：已确认实际调用数（仅 `gen_call`）、待核对意图数单列、实际输入数、可用数、逐调用状态/错误、用量 missing→unknown；金额按币种分列保留原始精度，不汇总异币种、不把 MOCK 计真实。发送不明/未发不计已确认调用；清理不改原始成功记录。历史缺失/读失败明确 `Result.FAILED` 保留旧列表，不拿事件当数据源 |

#### 3.1.9 应说明的问题与限制

1. **不能承诺外部“恰好一次”**：网络发送后结果不明只能保存任务/尝试/调用并核对，无法证明供应商是否执行；首期对不支持查询也不保存可重取凭据的真实供应商，保持 UNCERTAIN 不自动重试，无法自动结束的任务须向用户说明并允许保留原任务导出。准确恢复能力列入 T16 真实验证。
2. 真实图像服务的端点路径、模型名、能力、费用返回以及取消/查询支持须按授权实测；本设计只规定适配器边界，**不虚构供应商状态、价格和进度**。未核实能力按 UNKNOWN，不能因测试未报错就声称支持。
3. 工具生成的候选只允许文本到图（prompt+参数），不携带角色参考图或任何项目路径；如果真实服务必须多模态输入，本版不支持，另立需求，不能偷偷发送。
4. 异常重试仅 P1，判据是原推理 `remote_outcome∈{FAILED,CANCELLED}` 且从未确认成功、无成功候选，不是单独看 TaskState；`UNKNOWN` 与 `remote_outcome=SUCCEEDED` 的本地取图/保留失败都不准新推理。若服务不支持取消，只能提示原任务继续，不能本地伪取消。清理只影响本地资源，不保证供应商侧留存删除。
5. 没有账户、多人并发或通用工作流；不执行 P2 批量生成/自动分镜稿。任务列表展示不影响复用同一原快照重试；历史任务只读且不能恢复为新的生成意图。

#### 3.1.10 界面设计与说明

以下为逻辑线框，实际由 `ui-common` 的 `WorkspaceTab` 装配在统一工作台内；不建主窗口、菜单或全局状态：

```text
[生成] 主标签：标题 分镜「甲」 V2        [服务: 模拟(离线) v] [服务设置]
左：保存的已选对象                         右：生成预览（未外发）
分镜 03  甲 2 [已定位]                   最终提示词（可编辑，可展开出处）
☑ 角色 林夏 V3（文字）   [改选版本]       模型: mock-v1  参数: 2张 1024×1024
☑ 场景 旧站台 V1（文字）                 目标: [新画格 ☐ 重绘→画格乙(当前版查看)]
☐ 参考图（不发送，仅列出）               ☑ 已核对内容/目标/参数    [确认生成]
                                             费用：未知（服务未报）    [取消]
底部：状态 / 已排队 / 正在生成（不显示假%） / “结果待核对” / [历史任务]
```

- **服务设置**（`TabProvider` 提供 `View.SETTINGS` 的路由；由统一菜单/设置入口打开，不新增活动栏导航）：模型/地址表单与“测试连接”按钮；显示真实/模拟、已核实能力（文本/数量/宽高/画幅/查询/取消）、最后测试时间与 revision；凭据仅显示“已设置/未设置/不可读”，提供设置、换钥、删除；保存调用 `PlatformService.configure` 和 `CredentialStore.set/remove`，失败保留旧状态，成功刷新使旧测试/草稿失效；绝不回显密钥。服务停用后选材处显示原因，不可误用。
- **生成预览/任务页**（`GENERATE/TASK`）：`View.GENERATE` **不是一级导航**，只能从 A 的分镜上下文或核心计划/步骤通过 `Workbench.open(Location)` 携带 `exact`（必填已保存分镜 Ref），计划入口还必须同时带 `plan` 与 `step`。`create/activate` 只读上下文、显示预览，**单纯打开/激活标签绝不建任务、不调用 provider、不改变计划**；无 `exact`、会话不符、分镜不是已保存正式版、plan/step 缺一、步骤不是 `READY` 或与任务不一致时拒绝并给出定位原因。同一 `(session.project,View.GENERATE,exact,plan,step)` 复用唯一编辑标签，激活只更新焦点并保留本地未确认输入；不同分镜或不同计划步骤不互相覆盖，已有未保存输入时按工作台“保留/另开/取消”处理。上下文筛选按 `Purpose.GENERATE`、可读、非停用；显示每项具体版和来源字段；输入变化后预览标“已失效”，旧确认按钮禁用；确认期间显示忙碌和重复点击只一任务。`TASK` 列表不提供无上下文“直接生成”；需要新生成时引导选择具体分镜再开新标签。任务列表按当前 Session/项目，显示 TaskState 中英文、attempt、requested/available、`remote_outcome`、`delivery_state`、发送意图待核对（单列不并入实际调用数）、百分比仅真值、可采取动作；空/读失败/未知分列，读失败保留旧列表与重读。`QUIESCING` 或切换中禁新增；历史按任务展开尝试、发送意图、实际调用、用量、候选、归档回执与计划步骤状态。
- **候选审核**（`CANDIDATE/FRAME`）：按尝试分组缩略图、放大（等比例、实际尺寸）；每张显示序号、模型/模拟、提示词、实际输入版本、原稿/目标、时间、revision、取回/保留/采纳状态及坏图原因；仅可读且有完整来源才启用“采用”。逐张“采用为新画格/重绘已有画格”表单：`name`，`expectedFrame` **首次预填 `GenerationSource.originalFrame`（新画格为空）**，`observedInputs` **按 `GenerationSource.inputs` 原顺序预填**，右边另列“现行输入/现行目标”对比但不改首次字段；只有该次 `CHECK` 后用户明确重确认，才用全新 `Write.id`+`Evidence` 更新为 token 绑定的现行观察值。CHECK 弹差异表“任务用版｜现行版”并可取消/重新确认；UNKNOWN 显示“结果待核对”且给查询入口，不给“再次提交”。清理逐张勾选并明示不可恢复、只清本地副本不影响外部留存；禁止项说明原因。
- **键盘/可访问性**：全部关键控件文字标签、焦点顺序、Esc 取消仅撤未提交草稿（确认后不取消远程）；失败不隐藏原因，颜色不是唯一信息。离开时 `WorkspaceTab.requestLeave` 对未确认的生成输入只提供放弃或取消，不提交任务或写 Core 草稿。页面脏稿提供正式保存、放弃或取消，放弃待工作台调用 `discardConfirmed` 才按 DraftMark 执行，未知或失败不能删除草稿。关闭仅释放订阅和图片句柄，不完成归档。

### 3.2　F07 漫画排版与成品输出

#### 3.2.1 模块编号

`generation` / F07；主责 B09～B11；`org.panelweft.generation` 的 `page/`、`export/` 包；对外经 `WorkspaceTab/TabProvider` 和冻结 Core 接口协作，**不另设公开服务**。

#### 3.2.2 功能描述（范围与优先级）

排版者从**已保存画格的具体版本**组建单格（`SINGLE`，仅 `FULL`）或上下双格（`STACKED`，`TOP`、`BOTTOM`）页面，按非空页名保存。页序是项目唯一有序列表，调序只改顺序，不增页面版本。逐格换图由 Core 的影响/问题结果定位，用户确认哪些位置换、哪些未换原因由本次另行核准；不能因同一张图重复出现就替另一个槽做决定。导出先冻结页面范围、顺序、页版、版式和逐格用版，全部预检再生成带页码 PNG 或合成 PDF，临时文件安全发布。**B09、B10、B11 均为 P0**；无新 P1 功能，不做自动排版、AI 扩图、复杂网格或长期成品库。

#### 3.2.3 与本模块相关的代码表和表

**F07 的正式数据都属于 Core。B 不建立页面、页面版本、页序或草稿表**；只在内存/UI 编辑状态保存未提交视图，成功后按 Core 回执刷新。与 B 相关的现有契约数据结构：

| 名称 | 所有者及用途 | 主要字段/键/约束 | B 的操作 |
| --- | --- | --- | --- |
| 正式页面 `Asset(Kind.PAGE)` / `AssetVersion` / `Detail.content: PageLayout` | Core。页面身份、版本、当前版、版本号与总数；每版 `PageLayout(layout,slots)`，`Slot(position,frame:Ref)`；`Detail.linkRevision` | 正式 `SINGLE` 一个 `FULL`、`STACKED` 依序 `TOP,BOTTOM`；版本由 Core 分配/唯一；旧版和原稿不删 | 经 `AssetQueryService.detail(Query,Ref)` 读；经 `AssetCommandService.savePage(Write,PageEdit)` 写；不自己写 PageLayout 表、不算版本号 |
| 页面独立顺序 `Order(OrderKind.PAGES)` | Core `StructureService.order/reorderPages`；项目页序修订。`Order(kind,revision,List<AssetId>)`、`PageOrder(revision,members)` | 成员集合唯一、无缺员/跨项目；新页末尾登记与 `savePage` 同事务；纯调序不建页版；修订保护整份顺序 | `order(Query,OrderKind.PAGES)` 读；`reorderPages(Write,PageOrder)` 提交完整列表；冲突不自行合并 |
| 页面草稿 `Draft`/`DraftHead` | Core `DraftService`。`DraftMark(DraftId,sequence)`、`PageEdit`、`Swap`、`PageOrder`（均实现冻结 `Edit`） | DraftId 稳定，sequence 单调增加；按 base/起始版和 kind 保存；`put/read/list/discard`；保存号与草稿改绑由 Core 原子推进，迟到的旧序列不能复活 | B 只维护编辑态 `DraftId`/sequence 并调 `put/read/list/discard`；正式保存发 `Write.submitted`；不建 `gen_*` 草稿副本 |
| 替换证据 `Impact/Issue/Decision` 与可用版本 `VersionInfo` | Core `DependencyService.impacts`、`AssetQueryService.versions/detail`；实际用版、问题的 `positions/history/revision` 和可选版本 | `Issue` 有 `id,revision,kind,state,output,actual,target,resource,positions,history`；只有 Core 给的影响可显示；`Decision` 必须带完整原依据和用户理由 | 只读组装换图提示；在 `Swap.selected/otherDecisions` 中提交经用户确认的结果；不判影响、不抹掉历史问题 |
| `ExportSnapshot`/`ExportPage` 与 `OutputTarget` | Core `AssetQueryService.freezeExport` 返回的本次进入内存的只读冻结投影（`UUID lease,session,orderRevision,pages,sampleRequired`）；`PlatformService.inspectOutput` 的 `path,exists,stamp,temporary` | `ExportPage(number,page,layout,originals,unresolved)`，`originals` 与 slots 逐项对应；snapshot 不升格为资产/可复用版本集；lease 是整组保护而非资源 ID | 读预检、逐页 `acquire(ReadImage(...,EXPORT,lease))`，结束 `releaseExport(session,lease)`；不改正式表；不保存 snapshot 为金标准 |
| 导出运行 `ExportRun`（B 内存瞬态） | B `ExportService` 的本地 UI 状态：`runId, generatedAt, phase, progress, published list, failed list, message`；可交 `TaskManager` 显示 | 不写业务表；每次开始重新读取/冻结，不因重开自动重新导出；发布结果只陈述本次实际文件 | 用 `TaskManager.submit(Session,label,true,work)` 管理本地作业；中断后无自动继续；不把文件入正式资产库 |

#### 3.2.4 输入信息

- **定位**：`Location(View.PAGE, session, exact=pageRef, position=可选)`（编辑已有页面）或 `Location(View.PAGE, session, draft=draftId)`（恢复新稿）；`Location(View.EXPORT, session, ...)` 进入导出；`FRAME` 查看必须有 `exact`，可选 `asset` 须指向同一资产。B 验证 `Location` 的 session 和对象归属，旧会话拒绝，不自动换当前版。
- **页面编辑**：已有页先 `AssetQueryService.detail(query,pageRef)` 读 `Detail.content`（`PageLayout`）与 `linkRevision`；用户可改页名、`Layout`、每槽 `Ref frame`。新页需要一个稳定 `DraftId`、`PageEdit.base=null` 及读取时 `StructureService.order(Query,OrderKind.PAGES).revision`（`PageEdit.orderRevision`）；已有页用 `PageEdit.base=pageRef` 和 `linkRevision`，`orderRevision=null`。页名去首尾空白后非空；页面顺序的 `Order.members` 为完整当前列表。
- **可选画格**：通过 `AssetQueryService.search(Window, Filter(Kind.FRAME, fragment, Purpose.LAYOUT,false))` 与 `versions(Window,asset,Purpose.LAYOUT)` 返回的可选版配对；点选具体版本，不默认以 `Summary.current` 覆盖历史版。选择不存在的版本/无权内容在保存前定位说明。
- **版式切换确认**：`PageEdit.keepFrom: Position` 用于**双格改单格**，必须由用户明确选 TOP 或 BOTTOM（保留实际版本）；单格改双格时必须明确原图保留到 TOP 或 BOTTOM、另一个槽选新画格；不得默认删掉。若用户取消，不调用写。
- **换图**：读取 `DependencyService.impacts(Window, pageRef)` 的每项 `Impact(output,causes)`、每项 `Issue` 的 `positions` 与实际/目标，配合 `AssetQueryService.versions(...)=可用版本`；`Swap(page:pageRef,linkRevision:detail.linkRevision, selected:List<SlotChange(position,original,replacement)>, otherDecisions:List<Decision>,sourceNote,changeNote)`。`selected` 至少一处，位置唯一；`original` 为该位置实际版。`otherDecisions` 只能填用户另行明确确认的原因（从原 `Issue` 复制 `issue, revision, output, actual, target`，`choice` 与 `reason` 由用户提供且理由非空）；未选位置不自动当作复核，不能凭图号相同消去另一位置的原因。
- **页序**：读 `StructureService.order(Query,OrderKind.PAGES)` 得 `revision,members`；用户拖动后生成完整 `PageOrder(revision,members)`。只读顺序不写；新页由 `savePage` 自动末尾登记，不另外 `reorderPages`。
- **导出**：`PageRange(first,last)` 两者同空=全部，否则 1..总页数内连续闭区间；`PageRange` 无效由 Core 返回定位。当前项目用户授权导出目录用 `PlatformService.exportDirectory(session)`；每次具体目标先 `inspectOutput(session, Path)` 得 `OutputTarget`。用户还要分别给出允许的格式 PNG/多页 PDF、是否仅样稿确认（若 `snapshot.sampleRequired`）、遇到已存在文件的覆盖确认（只有已确认才可把 `overwrite` 设 true）。模板以 `PageRange` 和已冻结 snapshot 作为唯一位置来源，不从 UI 当前选择另行拷图。

#### 3.2.5 输出信息

| 动作 | 对外结果（冻结类型） | 关键语义 |
| --- | --- | --- |
| 暂存/恢复页面草稿 | `DraftService.put(Session,DraftMark,Edit): Result<DraftHead>`；`read(Query,DraftId): Result<Optional<Draft>>`；`list(Window,AssetId): Result<Batch<DraftHead>>` | DraftHead 的 sequence/kind/base 由 Core 保存；B 在成功返回后再更新 UI 的已存 sequence；读空值 ≠ 读失败；读失败保留当前编辑区；恢复后标未保存 |
| 保存新页/编辑已有页 | `AssetCommandService.savePage(Write,PageEdit): Result<Receipt>` | 成功新页有正式 `Ref`/绑定；新页与页序同事务，已有页不增页序；`Binding.versionNumber` 由 Core 给；CHECK/FAILED/UNKNOWN 不擅自改基准 |
| 逐格换图 | `AssetCommandService.replaceSlots(Write,Swap): Result<Receipt>` | 仅所选位置换；有效替换才增页版；其他决定/问题原子提交；旧页/同图未选位置继续用旧 Ref |
| 调整页序 | `StructureService.reorderPages(Write,PageOrder): Result<Receipt>` | 成功 `structureRevision` 为新修订，`changed=false` 时不增版；`STRUCTURE_CONFLICT` 保留本地列表 |
| 冻结/导出 | `AssetQueryService.freezeExport(Query,PageRange): Result<ExportSnapshot>`；发布结果逐项报告：已发布路径、失败/未发布路径及安全原因；`TaskManager` 的 `JobView`/`Progress` 显示阶段 | 输出带页码 PNG（一页一文件）或一份多页 PDF；样稿/正式成品在文件名/界面明确标识，**不强制水印**；不把产物加入库里或更改复核状态 |

#### 3.2.6 算法与关键机制

**（1）页面模型和等比适配（`PageRenderer` 共用）**。`PageLayoutModel.normalize` 校验：`SINGLE` 恰一个 `FULL`；`STACKED` 按顺序两个槽 `TOP`、`BOTTOM`；正式保存不允许缺槽/空 Ref；草稿允许空的草稿槽用 B 侧编辑态占位，但 `PageLayout` 送到正式保存前必须完整。`PageRenderProfile` 是 B 内部输出/预览参数（画布宽 `W`、高 `H`、边距 `m`、上下间距 `g`、页码带高 `hF`、背景色、字号与 DPI；初始值由原型实测后固定在模块配置中，**不属于 Core `PageLayout`，不新建页面版本字段**）。以左上角原点，内容区 `contentX=m, contentY=m, contentW=W-2m, contentH=H-2m-hF`：

```text
SINGLE : box(FULL)   = (contentX, contentY, contentW, contentH)
STACKED: box(TOP)    = (contentX, contentY, contentW, (contentH-g)/2)
         box(BOTTOM) = (contentX, contentY+(contentH-g)/2+g, contentW, (contentH-g)/2)
对每张实际画格 i，读 ImageInfo(w_i,h_i)；s = min(boxW/w_i, boxH/h_i)
drawW = max(1, round(w_i*s)); drawH = max(1, round(h_i*s))
drawX = box.x + (boxW-drawW)/2; drawY = box.y + (boxH-drawH)/2
```

先按比图像素缩放（降采样用高质量插值；放大避免拉伸失真），完整绘制到 `drawX,drawY,drawW,drawH`；**不裁剪、不拉伸、不补齐为错误比例**。页码画在底部页码带居中，来自 `ExportPage.number`（1 起）而不是循环下标。预览、PNG、PDF 调用同一个布局计算/字号/背景/页码函数；预览可更小渲染尺寸，但 `W:H`、位置比例、文字基准一致；PDF 用同一页尺寸比例和图片嵌入框，输出单页高度一致。若图与页比例不同则留白，不允许裁掉内容。

**（2）页面编辑、草稿与正式保存（B09，PI-28/13/14）**。状态：`Editing(draftId,sequence,base?,currentPage?) → Saving(seq,opId) → Saved(newBinding) | Conflict | Unknown`。

1. **DraftId/sequence 的来源与延续规则**：新页或已有页首次无稿时新建 `DraftId`，首次编辑从 `sequence=1` 计。刷新、失活再激活、重开恢复旧稿、关闭后重新进入该页：必须沿用 `DraftService.read/list` 返回的**同一 `DraftId`** 和 `DraftHead.sequence`，下一条 `put` 取 `sequence=已存sequence+1`，**绝不可以重置为 1**。普通正式保存沿用同一 DraftId，成功后 `sequence` 至少为提交过的 `Write.submitted.sequence+1`（Core 持有的已处理次序下界），后续编辑继续递增；只有用户明确“放弃整个会话/放弃草稿后作为新编辑”才为新 DraftId。每次用户可恢复的修改/撤销/重做递增 `sequence`，用完整编辑快照调用 `DraftService.put(session,new DraftMark(draftId,seq),edit)`。同次同内容重复返回已存结果；晚到旧 sequence 响应不得覆盖 UI，下一次 put 只接受最新保存结果。正式保存 `Write.submitted=new DraftMark(draftId,submitSeq)`，生成新 `OperationId`；保存第 8 次时若已有第 9 次输入，`Receipt.versions` 中的 `Binding.local` 指回同一草稿，B 以返回的 saved/新基准绑定编辑器，保留更高 sequence 的未保存内容，核实 Core 改绑的最新稿后，内容或基准改变则递增次序再暂存；不因为成功就清空本地新输入。旧 put 即使迟到也只能被 Core 拒绝，不能复活旧稿。
2. `PageEdit` 新页：`PageEdit(null,name,new PageLayout(layout,slots),读到的页序修订,null,null,sourceNote,changeNote)`；已有页：`base=pageRef,orderRevision=null,linkRevision=Detail.linkRevision,...`。保存前 B 本地只做可读性/完整性提示，权威验证交 `savePage`。成功 `Receipt.versions` 首项是正式结果，不能仅据回执旧号冒充当前指向；需当前版号/总版数时另 `summary` 读取；新页绑定映射由 `Binding.local` 定位。
3. 四态：`OK` 保留回执并按 Binding 更新；`CHECK` 显示 `Problem.differences/matches`（如页序/原稿/重名）并保留完整输入，**`STRUCTURE_CONFLICT`、`VERSION_CONFLICT`、`DUPLICATE_NAME` 均属 CHECK**，不是 FAILED：用户查看差异后重读基准，需要再次确认时用新 `OperationId` 重新提交，普通版本/结构冲突不能凭 Evidence 强压；`FAILED` 只按契约 Code（参数、资源不可读、无权、确定回滚等）保留草稿/可修复的下一步，不把 CHECK 当失败；`UNKNOWN` 用 `AssetCommandService.receipt(Query,new OpKey(project,SAVE_PAGE,oldId))`/`ProjectService.pending` 找原结果，不保存第二份。对 `savePage` 注入 `ROLLBACK` 时无孤立页，重读 `order(PAGES)` 确认。
4. 关闭/离开：`WorkspaceTab.requestLeave`→若 dirty，提供正式保存、明确放弃或取消。`DISCARD` 仅在用户明确同意、工作台调用 `discardConfirmed` 后，按所确认放弃的编辑次序调用 `DraftService.discard(session,DraftMark(draftId,through))`，已保存旧回复/更新时间不能误删新稿；`SAVE` 成功后再看 `dirty`，若回执期间又有新输入，再问一次。失活保持草稿责任；恢复时若基准已变，显示“本地依据 vs 最新版”并提供保留为草稿/继续核对，不默默丢弃。

**（3）整序提交（B10，PI-29）**。`PageOrderService` 为页序编辑维护稳定 DraftId 与单调 sequence，每次重排以 `DraftService.put(session,new DraftMark(draftId,seq),new PageOrder(expectedRevision,orderedMembers))` 暂存完整 `PageOrder`；恢复时读 `DraftService.read` 的同一稿和 `DraftHead.sequence` 继续递增，不重置。正式确认时仍提交完整 `new PageOrder(expectedRevision,orderedMembers)` 及 `Write(session,opId,null,new DraftMark(draftId,submitSeq),null)`，把 **`Write.submitted` 设为该整序稿本次冻结次序**；不得只交差异、漏员、重复或借新序号穿过冲突。`Result.OK` 以 `Receipt.structureRevision`（或收到 `ORDER_CHANGED` 后 `order` 重读）刷新修订；`STRUCTURE_CONFLICT` 为 CHECK，显示顺序/成员已变化，保存用户本地目标次序，重读后由用户确认再一次提交，不自动合并，不把草稿或调序误当新页面版本。新页先 `savePage` 在末尾登记；若期间页序修订变化而返回冲突，旧页仍未写/无孤立项（以 Core 原子事务为准），刷新重试由用户确认。仅页序变更不调用 `savePage`、不改页面 Ref。

**（4）逐格换图（B10，PI-30）**。进入页面即 `detail(currentPageRef)` 取实际 `PageLayout` 及 `linkRevision`，再用 `DependencyService.impacts(... )` 获取问题/建议；每个 `Issue.positions` 只映射到 Core 声明的位置，不用资源号/图号猜位置。UI 每次只勾选 `SlotChange` 的 position；预览用稳定 DraftId/sequence 写 `DraftService.put(session,DraftMark(draftId,seq),new Swap(...))`（内存草稿同源），不写正式。确认后调用 `replaceSlots(write,new Swap(...))` 时，`Write.submitted=new DraftMark(draftId,submitSeq)` 必须指向该预览稿的同一 `draftId/seq`（未先暂存也须有稳定 DraftId 与冻结次序，不得伪造占位值或另换身份）；`selected` 的 `original` 必是当前实际版，`replacement` 必须是 `AssetQueryService.versions(...,Purpose.LAYOUT)`/`detail` 验证的已保存具体版本；`otherDecisions` 只在用户逐个对原 `Issue` 做明确选择并填写理由后提交，否则留原问题未解。`CHECK` 时显示 `differences`（原页/位置/版本）且不修改原页历史；用户确认新版本后以新 `OperationId`、新修订重试，不能仅凭相同图号清另一位置的 `Issue`；无效替换/未选新图不增页版。成功后旧页仍按 `Ref` 保留旧图；其他未选原因继续显示，B 不删除任何旧引用。

**（5）固定输入导出（B11，PI-31/05）**。所有导出入口只调用 `freezeExport` 获得 `ExportSnapshot`，用 `snapshot.lease` 保护整组原件；其 `pages` 已按启动时原页码排列，包含每页 `number,page,layout,originals,unresolved`，`originals` 与 layout slots 等长对应。流程：

1. `preview`：取 snapshot 后逐页 `ResourceService.acquire(Query,new ReadImage(resource,ReadUse.EXPORT,null,null,lease))`，必须用返回的 `ImageHandle.info()`、流解码实际尺寸；只作只读预览，**finally** 关闭全部单图句柄并 `releaseExport(session,snapshot.lease)`；保留摘要指纹（范围、orderRevision、每页 Ref/版本/layout/逐格 resource、`unresolved` 的 issue/revision/state）仅供比较。原件不可读报 `RESOURCE_UNREADABLE`，预算不足报 `RESOURCE_BUSY`，不替代缓存；预检缺图/空格位定位页码/位置并阻止整次（即使样稿也阻止）。
2. 用户确认启动：重新 `freezeExport(new Query,同一范围)`，逐项比对**第 1 次预览摘要**（页序、页版、每格实际用版、问题集合、sampleRequired、范围）；任何变化→释放本次 lease、重新展示变化和要求重新预览确认，不能沿用旧确认。若 `sampleRequired`，必须单独确认“这是样稿”；经 `inspectOutput` 确认目标文件已存在时，须按该份 `OutputTarget` 单独确认覆盖。未确认则 `releaseExport`，零输出。
3. 预检所有入选页可读：按 snapshot pages 逐页处理，每张原件 `acquire` 用 `ReadUse.EXPORT` 和当前 lease；每个流/句柄 try-with-resources 关闭；每格处理完即释放，不持有等待下一格。若任一页 `RESOURCE_BUSY`/`RESOURCE_UNREADABLE`/空格/损坏，关闭全部已取句柄+`releaseExport` 并阻止**整个**批次，不发布任何已写临时 PNG。导出期间其他操作换图/调序不改本次 snapshot；新页面只会在下次新快照可见。
4. 渲染与发布：按 `ExportPage.number` 顺序逐页完整渲染，用同 `PageRenderer`/profile。先对每个最终路径 `inspectOutput(session,target)` 得本次 `OutputTarget(path,exists,stamp,temporary)`；禁止直接写用户路径/项目原件。渲染写 `temporary`（同文件系统专用暂存）并回读/校验全部页；PNG 为每页独立最终文件、PDF 为单个多页文件；全部成功后才 `publish(session,temp,seen,overwrite)`。`seen.stamp`/temporary 不匹配、目标变化/其他错误→该文件 `STATE_CONFLICT/FAILED`，重新检查并确认，不可绕过。逐文件记录成功/失败/未发布和原因；**部分 PNG 发布失败不能报“全部成功”**，PDF 失败不把半页文件当成品。取消/明确失败对未发布临时调用 `abandon(session,seen)`，已发布文件按实际保留；重试不得用旧 `seen` 覆盖。finally：关闭已开单图句柄，再 `releaseExport(session,lease)`（重复释放幂等），异常路径也执行。`TaskManager` 仅报告本地阶段和可协作取消；取消请求在发布前检查，关键 `publish` 完成或失败再停，不强行中断。
5. 成品文件名、PNG/PDF 参数、画布像素 `PageRenderProfile`、保存的导出偏好仅留 B；不写回项目页面/问题/待办，不把 `ExportSnapshot` 写入资产。样稿/正式成品在 UI 与文件名明确区别（不加硬性水印）。

**（6）计划内页面保存和逐格换图（PI-21，B-R01）。** 由 `PlanHandoffCoordinator` 按 §3.1.6(7) 处理。新页和独立整序不借用已有页面步骤。页面反馈的 `task/attempt` 均空。

| 入口或结果 | 允许的操作与证据 |
| --- | --- |
| 定位 | `View.PAGE` 的 `exact/plan/step` 只触发读取。用 `get` 定位对应页面步骤，核对 `Step.spec.base=exact`、工作类型和输入。`Requirement.existing` 取确切已存版，`predecessor` 取同计划已完成前置的 `Step.result`，不以当前版代替。 |
| 用户确认开始 | 仅就绪或确需重做、经用户确认且符合恢复条件时，以 `Write(session,id,null,null,step)` 反馈 `Feedback(plan,step,revision,STARTED,null,null,null,message)`。成功后重读验证 `RUNNING`、目标页、引用修订、前置成果和实际用版。原已开始步骤只恢复，不重报。依据过期停止并重新核对。 |
| 正式提交 | 预览待确认可报 `READY_TO_ACCEPT`，只到 `AWAITING_ACCEPTANCE`。用户另行确认布局保存或具体替换位置，按 §3.2.6(1)～(4) 调 `savePage` 或 `replaceSlots`，两者均用 `Write(session,id,confirmed,DraftMark,step)`。Core 在业务事务内复验步骤状态、原页和输入、前置成果、引用修订、逐格原版，生成所需新页版并将本步骤置 `DONE`。无变化不能冒充完成。 |
| 返回或重开 | 按 §4.1 分发。成功核实 `Receipt.key` 和 `Step.result`，`SAVED` 只验证原成功键。`CHECK` 保留整稿和差异。确定失败且原稿有效按 §3.1.6(7) 从受阻复验回待采用。`UNKNOWN` 仅查原键，用户确认换图前乙页仍用原图。 |

#### 3.2.7 处理流程与异常分支

**主流程：新建页面（B09）**

```mermaid
sequenceDiagram
    actor U as 排版者
    participant B as B PageEditService
    participant D as DraftService
    participant C as Core AssetCommandService
    U->>B: 选单格/双格、每格具体 FRAME Ref、页名
    B->>B: 读 detail/versions，验证每槽已选，生成 PageEdit
    B->>D: put(DraftMark(draftId,seq), PageEdit)
    D-->>B: DraftHead(seq)
    U->>B: 确认正式保存（同确认号）
    B->>C: savePage(Write(submitted=DraftMark,...), PageEdit)
    alt OK
        C-->>B: Receipt(Binding,versionNumber)
        B->>B: 绑定正式 Ref；保留较新草稿/再次暂存，落实后 acknowledge
        B-->>U: 页面已保存；页序末尾出现
    else CHECK/FAILED/UNKNOWN
        C-->>B: Problem/待核对
        B->>B: 保留完整输入；按四态展示/查原回执，未知不确认交付
    end
```

**主流程：逐格换图和固定导出（B10/B11）**

```mermaid
sequenceDiagram
    actor U as 排版者
    participant B as B Page/Export
    participant C as Core
    participant P as PlatformService
    B->>C: detail(页版) + impacts(页版)
    C-->>B: PageLayout、linkRevision、逐位置问题/目标版
    U->>B: 只勾选上格换甲2（下格明确沿用丁1）
    B->>C: replaceSlots(Write 含 DraftMark, Swap(selected=[TOP], otherDecisions=...))
    C-->>B: 新页版/冲突
    U->>B: 导出范围与格式
    B->>C: freezeExport(Query,PageRange)
    C-->>B: ExportSnapshot(lease,pages,sampleRequired)
    B->>B: 逐格 acquire/解码/关闭，预览后 releaseExport
    U->>B: 确认正式导出或单独确认样稿
    B->>C: 重新 freezeExport 并比对预览指纹
    alt 缺图/预算不足/变化/未确认
        B->>C: releaseExport；阻止整次输出
    else 一致
        B->>P: exportDirectory + inspectOutput(每个目标)
        opt 目标已存在
            U->>B: 按检查到的具体目标单独确认覆盖，拒绝则停止并释放
        end
        B->>B: 全部授权后逐格受限读取并关闭，渲染到 temporary 并全部回读
        B->>P: 全部回读成功才 publish(session, temp, seen, overwriteConfirmed)
        B->>C: finally 关闭句柄 + releaseExport
    end
```

**异常/边界**：任意 Core 读取为 `FAILED`（无权/会话失效/读失败）时显示位置和安全原因，保留当前编辑内容且不发起写；`STALE_QUERY` 丢弃旧响应并从首批重读；`CHECK` 必须展示差异/冲突对象并可取消；`UNKNOWN` 只返原 `OpKey` 查回执；`DependencyService.impacts` 读取失败不能当“没有未决问题”，因此不得自动允许正式导出（缺证据时阻止未决样稿绕过）。`AssetQueryService.freezeExport` 返回 `RESOURCE_UNREADABLE` 要定位页/槽并释放已有占用；`PageEdit` 的 keepFrom 缺失时在保存前阻止并请求确认；页面草稿读失败保留 UI 内容不覆盖；同页多格用同一画格时只按 `SlotChange` 指定位置处理。导出恢复：重开不自动重新发布；上次未结束的 `ExportRun` 仅报告未知/未完成，需要用户重新冻结确认。

#### 3.2.8 类设计

**3.2.8.1 类图**

```mermaid
classDiagram
    class PageEditService {
        -PlanHandoffCoordinator handoff
        -AssetQueryService queries
        -AssetCommandService commands
        -StructureService structures
        -DraftService drafts
        +load(Location)
        +edit(PageDraft)
        +save(PageDraft,OperationId)
        +restore(DraftId)
    }
    class PageDraftCoordinator {
        -DraftId draftId
        -long sequence
        -AtomicLong editSeq
        +schedulePut(Edit)
        +readLatest()
        +discard(through)
    }
    class PageLayoutModel {
        +validateDraft(Layout,List~Slot~)
        +toFormal(Layout,List~Slot~,keepFrom)
        +availableFrames(Query,Kind.FRAME)
    }
    class PageOrderService {
        -StructureService orders
        +reorder(Order,List~AssetId~)
        +submit(OperationId,Order,List)
    }
    class ReplacementService {
        -PlanHandoffCoordinator handoff
        -AssetQueryService queries
        -DependencyService deps
        -AssetCommandService commands
        -DraftService drafts
        +loadHints(Ref)
        +preview(Swap)
        +commit(Swap,OperationId)
    }
    class IssueHintAssembler {
        +assemble(Detail,List~Impact~,List~VersionInfo~)
        +decisionFrom(Form,Issue)
    }
    class ExportService {
        -AssetQueryService queries
        -ResourceService resources
        -PlatformService platform
        -TaskManager tasks
        +preview(Query,PageRange)
        +start(FrozenPlan)
        +publishFiles(...)
    }
    class ExportPreflight {
        +readSnapshot(Query,PageRange)
        +verifyPages(ExportSnapshot)
    }
    class ExportSnapshotComparator {
        +fingerprint(ExportSnapshot)
        +samePreview(ExportSnapshot,ExportSnapshot)
    }
    class PageRenderer {
        -PageRenderProfile profile
        +plan(PageLayout)
        +renderToPng(ExportPage,PageTarget)
        +renderPdfPage(ExportPage,PdfContext)
    }
    class PngExporter {
        +export(ExportSnapshot,List~Path~)
    }
    class PdfExporter {
        +export(ExportSnapshot,Path)
    }
    class TaskManager {
        <<interface>>
        +submit(...)
        +cancel(...)
    }
    PageEditService --> PlanHandoffCoordinator
    ReplacementService --> PlanHandoffCoordinator
    PageEditService --> PageDraftCoordinator
    PageEditService --> PageLayoutModel
    PageEditService --> ReplacementService
    PageOrderService --> StructureService
    ReplacementService --> IssueHintAssembler
    ReplacementService --> AssetCommandService
    ExportService --> ExportPreflight
    ExportService --> ExportSnapshotComparator
    ExportService --> PageRenderer
    ExportService --> PngExporter
    ExportService --> PdfExporter
    ExportService --> TaskManager
```

**3.2.8.2 类说明与关键方法**

| 类/包 | 职责、主要字段 | 关键方法、输入/返回、异常与协作 |
| --- | --- | --- |
| `PageEditService`（page） | 页面编辑入口，持有 `PlanHandoffCoordinator`、`PageDraftCoordinator`、`PageLayoutModel`、`ReplacementService`；无页面正式库 | `load(Location): CompletionStage<Result<PageForm>>` 只读 detail/summary/版本；`save(PageDraft,OperationId): CompletionStage<Result<Receipt>>` 调 `AssetCommandService.savePage`；成功/冲突/未知按 §3.2.6 处理，session 失效/旧回调丢弃；`LoadFailed` 保留旧选择，不换当前版 |
| `PageDraftCoordinator`（page） | 仅编辑态：`DraftId,long sequence`、最近已成功 DraftHead、在途序号、`dirty`；每次改动完整生成 `PageEdit/Swap/PageOrder` | `schedulePut(Edit)` 以新 `DraftMark` 调 `DraftService.put`，同次同内容合并/重放，旧响应被 sequence 比较丢弃；`readLatest(Query)` 调 list/read，返回无稿/读失败/可恢复；`discard(through)` 只用于用户明确放弃且回执匹配。正式保存不自行清理新稿 |
| `PageLayoutModel`（page） | 纯计算/校验：`SINGLE/STACKED`、槽位顺序、空槽、keepFrom、源尺寸等比框 | `toFormal` 返回完整 PageLayout 或带字段定位的 `FORM_INVALID`；`boxFor(PageRenderProfile,PageLayout,size)` 供渲染；不读数据库、不写 Core；对未知/不可读继续求助于 `AssetQueryService.detail` |
| `ReplacementService`/`IssueHintAssembler`（page） | 按页面实际 `Detail` + `impacts` + `versions` 呈现逐格旧/新/原因，不推影响；用户确认构造 `SlotChange/Decision/Swap` | `loadHints(Ref)` 返回 Result；读失败不得显示空清单；`preview` 只写 DraftService 或内存；`commit` 在计划内经 `PlanHandoffCoordinator` 复验后调 `replaceSlots(Write,Swap)`，`CHECK` 保差异，`UNKNOWN` 查 receipt；旧页仍引用旧 Ref。`otherDecisions` 仅用户明确对原 Issue 选择/理由；文字输入验证非空 |
| `PageOrderService`（page） | 持有最新 Order revision 与本地列表；只做整序提交 | `reorder(Order,List<AssetId>)` 返回编辑态；`submit(new Write,PageOrder)` 调 `StructureService.reorderPages`；`OK` 后读新 revision；`STRUCTURE_CONFLICT` 保留本地并标记待重读；不创建页版 |
| `ExportPreflight`/`ExportSnapshotComparator`（export） | 获取 `freezeExport` 的 snapshot，验证 `pages/originals` 与槽位对应、问题存在即 `sampleRequired`；抽取不可变指纹 | `readSnapshot(Query,PageRange): CompletionStage<Result<ExportSnapshot>>`；`fingerprint` 包含 `orderRevision`、每页 `number,page,layout,originals,unresolved`；`samePreview(previous,fresh)` 为纯方法，有差异列出项；不重读其它接口当快照 |
| `ExportService`（export） | 编排预览/确认/提交/发布；不直接画图；持有 `TaskManager`、`PlatformService` | `preview(Query,range)` 冻结→逐页 acquire 验证→finally 关句柄/`releaseExport`；`start(FrozenPlan)` submitted 确认后重新 freeze+compare；返回 `Result<ExportRun>`；仅 `PlatformService.publish` 可写目标；确认覆盖只对已检查目标；失败/取消释放 `abandon` 与 lease |
| `PageRenderer`/`PngExporter`/`PdfExporter`（page、export） | 纯渲染：按 `ExportPage/snapshot.layout` 和 `PageRenderProfile` 算框，资源流只读本次 snapshot 给出的资源；PNG 每页一张带页码，PDF 按页序多页；共用同一个几何函数 | `plan(layout)`、`renderPage(Handle)`；`ImageHandle.info()` 与 decoded 实际尺寸不符/错误→`RESOURCE_UNREADABLE` 或安全 internal 错误；每个 handle try-with-resources，关闭后不可复用；不缓存原件替代读取；输出只写传入的 `temporary`，不发布 |
| `ExportRun`（export，瞬态） | `runId, session, fingerprint, phase(PREFLIGHT/RENDERING/PUBLISHING), Progress, publishedPaths, failedPaths, cancelled`；不持有密钥/原图 | 任何更新先查 session/generation 和 run token；终态逐项结果；`TaskManager` 只看到 JobView.label/progress；关页/关闭时取消本地等待不宣称文件已删/已发布；下次重新冻结 |

#### 3.2.9 应说明的问题与限制

- `PageLayout` 冻结结构只含布局类型与位置到画格版本的引用；**画布像素、边距、字体字号、DPI 不写入 Core 页面版**，归 B `PageRenderProfile`。首期没有自定义网格/拖拽自由坐标；若将来支持，需组长评审是否扩展契约，不在本稿暗加字段。
- 排版仅允许选择已保存的正式画格版本；未确认候选、坏图、空格、草稿画格不能成为正式页面用版。草稿可暂缺槽，`savePage` 时 B 先阻止，Core 为权威复验。
- 受控源图可能很大：逐页 acquire/解码/渲染并及时关流；不同时把全项目原图加载到内存。`ExportSnapshot` 只是本次保护，不用它替代持久化依赖查询。不能承诺 `PDFBox` 字体/中文字形在授权与打包后的可用性，T12 真实验证。
- 平台文件系统、符号链接/权限/同名覆盖、跨磁盘临时文件等由 `PlatformService` 核对；B 不自行 `Files.move` 覆盖目标。用户授权位置变化、未知发布结果不得自动重试覆盖；部分 PNG 已成功时只报告该部分，不作为整批成功。
- 清除/恢复资源、依赖传播、解除问题仍是 Core 能力；B 只调用、展示它们的结果。样稿/正式成品规则未证实前不得改成自动水印；新建页跨项目、重复名等冲突不在 UI 硬绕过。

#### 3.2.10 界面设计与说明

**页面排版/换图标签（`View.PAGE`）**

```text
[页面] 乙「车站夜色」 V2   [另存/草稿保存中…] [恢复草稿] [关闭]
页名 [车站夜色           ]  版式 ( )单格 (•)上下双格
┌──────────── 等比例整页预览 ───────────┐  每格信息 / 实际用版
│ ┌ 上格：甲 2  [换图] [放大] ┐          │  上格：甲 2（当前版，来源✓）
│ │ 保持原图 1024×1536      │          │  候选新版：甲3 [看差异/替换]
│ └ 下格：丁 1  [换图]       ┘          │  下格：丁 1（原版保留）
│           — 第 2 页 —                  │  未决原因：[hint from Core]
└────────────────────────────────────────┘  ☑ 本次仅换上格   [预览换图]
[保存页面] [只调页序…]                    [确认换图…]
```

- 布局切换：双→单弹出“保留上格/下格/取消”，必须选实际位置才填 `PageEdit.keepFrom`；单→双显示原图放在上/下的选择和新槽选择；没有完整槽位时 `保存` 禁用并显示逐槽原因。缺图/不可读用文字警告而非隐藏。换图界面只把 Core 返回的 Impacts/VersionInfo 列入，不自行生成“推荐”；未勾选的位置仍显示其原问题，用户可在原件上逐因选择并填说明。
- **草稿和离开**：顶部持续显示草稿状态（保存中/已暂存/保存失败可重试/已恢复未保存），版本基准变化时出现“本地编辑基于乙 V1，当前为乙 V2，查看差异”；不要自动重载覆盖。关闭脏稿的保存/放弃/取消依次走 `requestLeave/discardConfirmed`，未成功前保留标签。读失败保留编辑区。
- **页序**：侧边/独立页序区按 `Order.members` 显示页名、当前版号、缩略图；拖动只改预览，明确确认后整表提交；冲突时保留新顺序并提示重读，不简单弹“失败了”后丢弃。
- **导出标签（`View.EXPORT`）**：范围“全部 / 起始页—结束页”，格式 PNG/PDF；预览区展示按范围冻结的页码、页名、每格用版/问题及“样稿需确认”提示；确认区分正式导出、样稿、覆盖已有文件三个独立勾选/确认；结果区逐文件 `已发布/失败/未发布`，明确“部分成功不撤销已发布”。只通过 `PlatformService.exportDirectory/reveal` 打开已授权位置；没有发布时不得显示“导出成功”。作业放底部 `TaskManager`，取消只停本地未发布工作。

## 4　共享机制与跨模块交互

### 4.1 结果四态、幂等和回执核对

**公共写入的结果交付（B-R03）。** `ResultCodesAdapter` 对正常返回和恢复查回的持久化结论使用同一路径。`retain/adopt/clean` 对应 `RETAIN/ADOPT/CLEAN`，`savePage/replaceSlots/reorderPages` 对应 `SAVE_PAGE/REPLACE_SLOTS/ORDER_PAGES`，所有计划反馈对应 `FEEDBACK`。每次独立确认分配新 `OperationId`，双击和迟到回调按原键去重。Core 的持久化待交付记录是恢复入口，B 的任务确认、尝试、远端核对及 `DraftService.put` 不走此协议。

1. 重开按 `ProjectService.pending(Optional.of(session))` 找到本项目的原键和关联对象，再查 `AssetCommandService.receipt(query,key)`。外层查询失败、会话失效或键不符都保留原待核对状态。外层 `OK` 须再看 `Lookup.outcome`，查空或 `UNKNOWN/PENDING` 不判失败，不确认交付、不重提、不释放未决准备、不重发推理。
2. 按原 `OpKey` 幂等落实。`OK` 用原 `Receipt` 绑定候选或正式版本、保留较新稿，按动作刷新清理结果、页序或步骤。`CHECK` 保留输入并落实差异及可用 `Evidence`，需重确认时才用新写入号关联原依据，普通冲突不能凭令牌绕过。`FAILED` 落实确定失败原因，保留可恢复输入。终态应用不能重复增版、消费准备、反馈、发布事件或推进计划。
3. 只有上述持久化终态已实际落实，才调用 `ProjectService.acknowledge(Optional.of(session),key,seen)`，`seen` 原样取 `OK/CHECK/FAILED`。仅清待交付标记，重复同值成功，值不符或未终结报 `STATE_CONFLICT`。确认失败不改变业务回执，下次由 `pending` 找回。若确认响应丢失，核原键后可补同值确认。旧视图丢弃响应不能代替交付。

### 4.2 Session、项目切换与旧响应

B 的 `GenerationRuntime` 与 UI `WorkspaceTab` 都绑定 `Session(project,id)`；每个 `Query` 的 `request` 是本次调用随机 UUID，用于取消旧 UI 结果而非业务幂等。所有异步回调在应用结果前比较 session 与 request；会话切换/关闭后旧结果丢弃，回到相同项目但新 session 仍不认旧回调。`quiesce(session,detachConfirmed)`：先关闭普通新提交，等 B 的关键事务和图片句柄结束；对可跨重启核对的真实请求只在用户知情、原任务/尝试/外部号已持久时允许停本地等待并进入 UNCERTAIN（不宣称远端取消）。停稳前拒绝 `OK`。`resume(session)` 清空旧内存 runtime，重建当前会话的订阅与恢复扫描；**不重发**。切换失败由 app resume 原会话，B 释放新目标 runtime；成功才释放旧页/资源。旧项目后台轮询必须停止。

### 4.3 资源与草稿保护

1. **候选原图**：`ResourceService.prepare`→`CandidateService.retain` 消耗本次准备并建立候选占用，B 不直接搬/删原件；`ResourceService.release(session,preparation)` 只放弃自己未被消费的本次准备。`ImageHandle` 永远 try-with-resources，关闭后不可读；错误也关闭。 按 Core 详设 §4.7，准备、复验、候选放大、页面预览、导出共用 Core 的 `DecodeBudget`。新图单边、像素、估算溢出或单件超额报 `FAILED/INVALID_ARGUMENT`，明确拒绝并标出限制。已有原件超出当前预算、并发余量不足报 `FAILED/RESOURCE_BUSY`，暂停或待额度释放再试。以上均不修改 Access、失效轮次或登记 BROKEN，也不触发新推理。实际缺失或损坏单列，已登记原件在流外发现解码异常时按资源号调用 `inspect`，由 Core 独立核实。
2. **导出**：`freezeExport` 的 lease 覆盖整组；单图句柄全部关闭后 finally `releaseExport(session,lease)`；`PlatformService.publish/abandon` 只用 `inspectOutput` 给的同文件系统 `temporary/seen`，不绕过覆盖确认。先预检全页，任何缺图阻止整批，不拿缓存顶替。 所有读取通过 `acquire` 由 Core 建立单次 READ 保护并预留额度，失败由 Core 撤销本次占用。交付后逐件在句柄有效期内后台解码一次，流和句柄嵌套关闭。队列拒收、排队取消、会话失效、迟到响应由当前持有方回收，执行中取消则待解码退出后在 finally 回收，重复关闭不重复退还。预算不足的导出定位页格，停止整批且不发布。
3. **页面草稿**：每次暂停、周期、撤销/重做后按 DraftMark 暂存，保存成功不改写更高编辑序号；离开/Tab 关闭先 `requestLeave`，显式放弃才 `discard`；关闭只释放订阅和句柄，不触发保存；草稿服务是 Core，B 失活后重新进入可读取。
4. **事件**：只订阅 `TASK_CHANGED/CANDIDATE_CHANGED` 本模块以及 `VERSION_CREATED/CURRENT_CHANGED/ASSET_STATE_CHANGED/LINKS_CHANGED/ISSUES_CHANGED/ORDER_CHANGED`（只读刷新选择/页面提示）；项目打开/关闭由 app 生命周期控制。事件只是失效提示，不因事件重复保存/生成/采纳；按 `id` 去重，旧 session 拒绝，缺事件时重新激活/手动查询。B 自有写入提交后发布相应事件，联合事务由 app 统一安排提交后通知，B 不重复发布，事件发布失败不回滚事务。订阅只在 runtime/标签存活时有效，关闭时幂等 `Subscription.close`。

### 4.4 并发、线程与内存

JavaFX 线程只负责视图绑定和轻量计算；所有查询、图像取流/解码、网络、PDF/PNG 编码走 I/O/计算池，DB 写只经 persistence 的项目写入执行器。TaskCoordinator 是每 runtime 一个命令串行器，worker 完成事件回到同一串行路径再校验 task/attempt/run token；不能让 UI 线程阻塞 `CompletionStage`。按运行时限制同时外发数和导出页缓存（单页处理，最多保留当前页原图/位图；立即 close 句柄）。缩略图 LRU 与共享解码预算分别计量，FX 只展示就绪结果。晚到响应必须复核会话、request、草稿sequence、task attempt/revision；已取消/已清理候选的旧结果不可复活。关闭 runtime 时先 quiesce 再中断本地等待并释放线程池；不关闭共享平台凭据/TaskManager。

### 4.5 自动暂存/恢复与 UI 生命周期

`PageDraftCoordinator` 只负责调度 `DraftService.put`，不建独立表；`DraftId` 新建后稳定，刷新/恢复/普通保存均不换号，sequence 按 §3.2.6(2) 延续。自动暂存与 A 共用停顿 800 ms 或连续编辑 5 s 先到触发的试验初值，最终参数由 ui-common/app 与 A、B 联测确定，B 不另设周期；若 B 页面写成本需要不同值，先记录基准测试、差异原因、与 A 共享同一 `Clock` 的联测方法和回退方案，经组长确认后才使用，不能单方面写死或扩大公共契约。页面载入失败保留旧标签；有未保存更改 `dirty` 时关页必须取消/保存/放弃；保存后新输入仍 dirty。生成输入未确认的预览不必存任务，若关闭仅提示必要字段，正式任务不因关页丢失。`GenerationRuntime` 在项目切换成功前不释放旧项目数据直到 quiesce 完成，成功后释放资源、订阅和引用；新会话必须 `resume` 才能恢复 UI。

### 4.6 UI 扩展点汇总

| 注册项 | B 提供 | 约束 |
| --- | --- | --- |
| `TabProvider.views()` | `GENERATE, TASK, CANDIDATE, FRAME, PAGE, EXPORT, SETTINGS`；`create(Location)` 返回对应 `WorkspaceTab` | 构造/激活只读定位，不执行任务；按 session+View+稳定对象身份（如 exact/task/candidate）复用，`activate` 重验 Location 并保留未确认输入；`View.GENERATE` 缺 `exact` 或计划 `plan/step` 缺一即拒绝；不在后台线程建 Node；不建主窗口/菜单 |
| `NavigationContribution` | **仅** `generation.tasks`（`TASK`）、`generation.pages`（`PAGE`）两个一级入口；**不注册 `generation.generate`**。生成定位必带已存分镜 `Location.exact`，仅从核心计划交接时加 `plan/step`，调 `Workbench.open`；设置由统一设置菜单/约定入口定位 `View.SETTINGS` | `visible(Optional<Session>)` 只读；`destination` 只导航不触发生成/写；单纯打开项目无法直接建生成任务；同 key 不重复 |
| `ToolPaneProvider` | `generation.context`（生成上下文/来源核对）、`generation.page-hints`（页问题/版本） | `supports(Location)` 只匹配本模块； `PaneHandle.close` 释放图片节点/监听；缓存不得跨 session |
| `WorkspaceTab` | `PageTab` 的 `dirty/enabled/execute` 接 `PageDraftCoordinator`；`GENERATE` 只接受带分镜/计划定位的 `Location`，激活时不入队；其余基本只读或 `enabled=∅` | `activate`/`execute` 重验 session、exact、plan/step 与草稿身份，异步但不阻塞 FX；所有全局通知经 `Workbench.notifyUser`，确认用 `confirm` 后仍带所见依据；Job 用 `showJob`；关闭不做保存 |

## 5　待确认事项与设计变更记录

### 5.1 待组长确认（不阻塞按照本稿开始公共骨架/模块内部编码）

1. **Q-B-01 渲染/导出默认像素与字体**：`PageRenderProfile` 的 W/H、边距/字号、PNG DPI、PDF 页尺寸、PDFBox 字体授权与打包，需组长确认后再固定默认值；当前不写进 Core `PageLayout`，用原型/不同 DPI 验证。
2. **Q-B-02 真实供应商选型**：至少一个真实图像服务/模型的接口、鉴权、是否支持查询/取消、费用/用量返回字段、超限参数；未授权前不执行真实外发，只设计适配器和记录未知。若服务不提供查询，本稿保留 UNCERTAIN 不自动重试。
3. **Q-B-03 取消语义文案**：P1 运行取消仅在服务明确申报支持时启用；“停止本地等待”不等于取消远端，需统一文案。`retry` 的费用确认措辞和未知费用入口由产品统一。
4. **Q-B-04 界面参数**：自动暂存防抖/周期、缩略图尺寸/内存上限、并发数，统一由公共 ui-common/app 与压测确定；本稿只是建议初始策略，不是冻结契约字段。
5. **Q-B-05 页面草稿序列接口语义**：页面编辑以 `PageEdit(SINGLE/STACKED)` 的 keepFrom 和 `Swap.otherDecisions` 的用户确认交互如何统一呈现，请组长在公共 UI review 时确认；不影响冻结 DTO。
6. **Q-B-06 外部用量字段格式**：真实 provider 返回图像数量/token/费用为“未报告”时的表示；本稿按字段 NULL→未知、币种分列。若供应商返回估算值应按来源标注，不能当实际已计费。

### 5.2 设计变更记录

| 日期 | 版本 | 变更/依据 |
| --- | --- | --- |
| 2026-12-24 | v1.0 初稿 | 按任务书与 main `5226065` 重新编写 F06/F07 详设：全部公共调用改用 `core-api` 冻结类型（`Result/Write/Receipt/CandidateService/ResourceService/DraftService` 等）；删除旧草稿的自造跨模块端口/QR/P等非正式设计；新增本模块任务/尝试/调用/候选表、候选参与端口、草稿用 Core `DraftService`、固定导出流程。旧 docs 设计草案不进入本次提交。 |
| 2026-12-24 | v1.1 评审稿 | 评审 B-D01：新增 §3.1.6(7)、§3.2.6(6) 及 `PlanHandoffCoordinator`、计划字段和 T10/T24。B-D02：拆 `gen_send_intent`/`gen_call`，`phase/remote_outcome/delivery_state` 分层，出队后复验与凭据短借。B-D03：按 `ordinal` 预登记、逐图临时文件/哈希/恢复、`FAILED_RETRYABLE/UNRECOVERABLE`，禁止据候选数开新推理。B-D04：首次 `observedInputs`/`expectedFrame` 取原 `GenerationSource`，`ADOPTING` 仅事务内。B-D06：去 `generation.generate` 一级导航，恢复草稿延续 DraftId/sequence，补整序/换图 `Write.submitted`，撤回自拟暂存周期。测试/计划按 B-D05/B-D07 另册修订。 |
| 2026-12-24 | 正式 v1.0 | 组长统一定稿。B-R01 补齐计划页面与失败恢复，B-R02 统一原图解码预算，B-R03 落实公共回执交付，B-R04 区分本地意图、供应商请求号与作业号。交叉复核取消 B 跨事务清理锁，以免阻止本操作二次核实或提前恢复未决隔离件。统一精确定位、草稿放弃与 B 表访问边界，防止误开当前版、提前删稿或越权取连接。 |

本分册记录设计基线。测试、真实服务和跨平台验证均待执行。
