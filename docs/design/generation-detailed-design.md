# PanelWeft 模块 B：AI 生成与漫画输出子系统详细设计报告

> **版本与状态**：v2.0（实施用详细设计最终稿）　　**日期**：2026-12-23　　**编制**：模块 B 负责人（角色 B）  
> **需求基线**：PanelWeft SRS **v1.0 正式初版**（Git 提交 `0f3ef68`），主责 **SRS-B01～B14**，并遵守 SRS-C11～C14、C16、N01～N12。  
> **适用读者与用途**：项目主负责人、模块 B 开发者、测试者。本文给出可直接落地的模块划分、程序结构、核心数据结构、关键函数、状态机、算法与验收对照；主负责人可据此编写模块 B 代码与联调。
> **边界声明**：截至本稿编写，仓库尚未发布组长概要设计/架构基线。本文的 Java 包名、类名、方法签名、依赖库与默认布局均是**可直接采用的实施建议**；与组长最终公共接口/框架冲突时只替换对应适配层与构建配置，不改变本文的业务规则。凡标【待确认】者须由组长在联调时定稿。

## 1　设计依据、范围与总体决策

### 1.1 需求与交付范围

本稿落实 SRS v1.0 的两个主要业务功能：**F06 AI 创作与生成任务管理**（B01～B08、B12～B14）和 **F07 漫画排版与成品输出**（B09～B11）。相较早期需求草稿，本稿已吸收 v1.0 的关键变化：**B01 密钥须独立安全持久化并可重启复用；B12、B13、B14 均为 P0；B05、B06 为 P1；B09 须自动暂存并恢复页面草稿；B11 明确样稿/成品标识、不强制水印、缺图阻止整次导出与冻结输出快照。**

| 编号 | 功能 | 优先级 | 关键设计落点 |
| --- | --- | --- | --- |
| B01 | 图像服务与密钥管理 | P0 | 服务配置、独立凭据存储、能力指纹与失效、模拟/真实适配 |
| B02 | 连接检查与上下文选取 | P0 | 只读版本查询、能力探测、Prompt 组合、连接结论有效性 |
| B03 | 单分镜文生图 | P0 | 预览冻结、参数校验、幂等提交、任务快照、提交防重 |
| B04 | 生成队列与进度 | P0 | 单写协调器、后台执行、尝试/调用、可观察状态、取图与解码 |
| B05 | 取消生成任务（P1） | P1 | 排队立即移除；运行中仅按服务能力申请协作式取消 |
| B06 | 失败核对与手动重试（P1） | P1 | 原快照重放、不可用/未知拦截、仅重取图、幂等命令 |
| B07 | 候选图预览与来源核对 | P0 | 不可变原图、可读性/完整性检查、来源缺项阻止归档 |
| B08 | 确认采用与归档 | P0 | 核心独占建版、来源快照提交、冲突重确认、幂等回执 |
| B09 | 页面编排与保存 | P0 | 页面草稿、自动暂存/恢复、版式几何、原比例渲染、核心保存 |
| B10 | 页序调整与逐格换图 | P0 | 项目页序服务、核心提示展示、逐槽替换、旧版/未选保持 |
| B11 | 漫画图片与文档导出 | P0 | 全量预检、冻结快照、样稿确认、PNG/PDF、临时文件原子交付 |
| B12 | 调用与实际用量记录 | P0 | 推理尝试对应调用、真实/模拟隔离、未知费用不填 0、多币种分列 |
| B13 | 候选图保留与清理 | P0 | 原始候选持久保存、不采用不删、受保护清理、状态保留 |
| B14 | 任务历史查询与恢复 | P0 | 结构化任务聚合持久化、异常恢复、原归档核对、不自动重发 |

**明确不做**：提示词模板管理、文本生成、参考图辅助生成、批量生成、候选并排比较增强、导出参数复用、高级汇总统计/明细导出、复杂排版（均为 P2）；通用工作流编排、模型训练、专业绘图、多人同时编辑、在线发布。模拟/真实服务切换与 B05/B06 不做成额外菜单游戏，按状态按需出现。

### 1.2 可直接采用的实施基线

| 决策 | 本稿采用方案 | 说明 |
| --- | --- | --- |
| 语言/运行时 | Java 21 LTS | 用 record、sealed、switch 模式匹配等；若团队统一其它版本，不改逻辑 |
| 构建/桌面 | Maven 3.9+；JavaFX 与 JDK 匹配；FXML＋CSS | 若组长统一 Gradle/纯代码 UI，仅替换视图装配 |
| 架构 | **JavaFX MVVM ＋ 应用服务层 ＋ 领域层 ＋ 端口/适配器** | 业务核心不依赖 UI/网络/文件；便于 Mock 与联调 |
| JSON | Jackson（databind、jsr310） | 未知字段容忍、UTF-8、稳定排序 |
| 网络 | JDK `java.net.http.HttpClient` | 显式连接/请求超时；禁用自动重定向；不阻塞 FX 线程 |
| 图片 | JDK `ImageIO`/`BufferedImage`/`Graphics2D` | 解码、尺寸/哈希校验、整页白底渲染、PNG 输出 |
| PDF | Apache PDFBox 3.x | 生成多页文档、写临时文件；原型先核对选定 JDK 下可运行 |
| 本地持久化 | **元数据 JSON＋候选原图文件桶＋原子替换**；所有 B 自有数据放项目级目录 | 不另建资产/版本/依赖库；组长若给公共存储则仅换 Repository 实现 |
| 凭据 | **`CredentialStore` 端口；由组长统一安全存储实现** | B 不把密钥放 JSON/日志/快照；接口与行为本文明确，底层实现由公共安全模块提供或批准 B 的 Windows DPAPI 适配器 |
| 线程 | FX 线程只做 UI；`TaskExecutor` 专用后台线程；协调器单线程写状态；I/O 可共用固定池 | 生成并发默认 1；导出独立单任务；关闭协作收敛 |
| 日志 | SLF4J＋脱敏过滤器 | 仅任务/尝试/错误码/耗时等；禁止密钥、完整正文、鉴权头 |

> 主要说明：按 SRS v1.0，系统是本地单用户 JavaFX 应用，除外部 AI 调用外主要业务须离线完成。因此采用桌面进程内分层和进程内任务协调，不引入分布式消息队列/微服务/云数据库。需要持久化的生成过程数据是 B 自己的任务、尝试、候选原图、调用、草稿、页序；正式画格、页面版本、依赖与影响只由核心保存。

### 1.3 四条不可违背的业务不变量

1. **任务成功 ≠ 采用 ≠ 正式版本。** 取回可读候选图仅算生成成功；只有用户明确确认且核心返回成功回执，候选才可显示已归档，才进入核心可用画格集合。
2. **一个业务确认最多产生一次真实副作用。** 同一 `submissionId` 至多创建一个任务；同 `retryRequestId` 至多追加一次尝试；同 `archiveRequestId` 至多一次核心归档；同 `saveRequestId`/`replaceRequestId` 至多形成一个核心页面版本。重试同次确认必须复用标识。
3. **未知不是失败，更不是成功。** 请求已发出但无终态证据的任务为“结果待核对”，不自动重发、不直接重试；不伪造进度、费用、归档结果。服务未返回费用为 null→界面“未知”，不得 =0。
4. **模块 B 不做版本与影响决策。** 归档成什么版本、引用哪版、页面受哪些上游影响、更新范围与顺序由核心负责；B 只提交实际输入与请求、展示核心提示、执行用户逐项确认。

## 2　总体架构与程序结构

### 2.1 分层架构与依赖方向

```
┌─────────────────────────── 表现层 ui（JavaFX View + ViewModel）───────────────────────────┐
│ ServiceView  GenerationView  TaskQueueView  CandidateReviewView  PageEditorView  ExportDialog│
│ 只负责绑定、显示、确认对话框、把用户动作变成应用服务调用；不联网、不拼 JSON、不写状态                │
└───────────────────────────────────────┬──────────────────────────────────────────────────┘
                                        │ 调用应用服务，订阅不可变视图/事件（Platform.runLater）
┌───────────────────────────────────────▼──────────────────────────────────────────────────┐
│ application：配置/连接、生成草稿与预览、提交、任务协调、取消重试、候选审核、归档、页面编排、       │
│              换图、导出、用量记录、历史恢复；定义 port 接口，编排事务与幂等                         │
└──────────────┬───────────────────────────────────────────────┬───────────────────────────┘
               │ 使用纯领域规则                                 │ 调用 port
┌──────────────▼──────────────────────────┐  ┌─────────────────▼──────────────────────────┐
│ domain：不可变值对象、状态机、能力/参数策略、│  │ infrastructure 适配器：                     │
│ Prompt 组合、预览指纹、页面几何/渲染、费用展示│  │ JsonTaskRepository/FileCandidateStore 等；      │
│ 纯 Java，不 import JavaFX/HTTP/PDF          │  │ MockImageProvider/HttpImageProvider；            │
└────────────────────────────────────────┘  │ Png/PdfExporter；CoreAssetAdapter；CredentialAdapter│
                                            └─────────────────┬──────────────────────────┘
┌───────────────────────────────────────────────────────────▼──────────────────────────────┐
│ bootstrap：装配根（线程池/仓储/Provider/凭据实现注入）；启动恢复；关闭钩子                     │
└──────────────────────────────────────────────────────────────────────────────────────────┘
```

**依赖规则**：UI→application；application→domain 与 port；infrastructure 实现 port；domain 不依赖外层；bootstrap 是唯一创建具体实现处。可通过包可见性或 Maven 模块约束，并在评审/测试检查无反向 import。

### 2.2 包与文件结构（可直接创建）

基础包跟随团队约定，以下用 `cn.edu.nwpu.panelweft.b` 示例：

```
panelweft/b
├─ ui/
│  ├─ service/ServiceConfigView.fxml,.java  ServiceConfigViewModel.java
│  ├─ generation/GenerationView.fxml,.java  GenerationViewModel.java
│  ├─ tasks/TaskQueueView.fxml,.java  TaskDetailView.java  TaskQueueViewModel.java
│  ├─ candidates/CandidateReviewView.fxml,.java  CandidateReviewViewModel.java
│  ├─ pages/PageEditorView.fxml,.java  PageThumbnailCell.java  PageEditorViewModel.java
│  ├─ export/ExportDialogView.fxml,.java  ExportViewModel.java
│  └─ common/ErrorTexts.java  UiExecutors.java（runOnFx 等小工具）
├─ application/
│  ├─ config/       ServiceConfigService、ConnectionCheckService
│  ├─ generation/   GenerationDraftService、GenerationPreviewService
│  │                GenerationSubmissionService、PromptComposer
│  ├─ task/         TaskCoordinator、TaskExecutor、RetryService
│  │                CancellationService、RecoveryService
│  ├─ candidate/    ImageIngestionService、CandidateReviewService
│  │                CandidateCleanupService、ArchiveService
│  ├─ page/         PageDraftService、PageAutosaveService、PageGeometry
│  │                PageRenderer、PageOrderService、ReplacementService
│  ├─ export/       ExportService、ExportPreflight、ExportSnapshotFactory
│  │                ExportNaming、ExportResult
│  ├─ usage/        UsageLedgerService
│  ├─ history/      TaskHistoryService
│  └─ port/         CoreAssetPort、ImageProvider、ProviderJob、CredentialStore
│                   ServiceConfigRepository、TaskRepository、CandidateStore
│                   PageDraftStore、PageOrderRepository、UsageRepository、Clock
├─ domain/
│  ├─ model/        ProjectId、ServiceConfigId、TaskId、CandidateId、PageId 等值对象
│  │                ServiceConfig、ServiceCapabilities、PromptDraft
│  │                GenerationPreview、TaskSnapshot、GenerationTask、Attempt
│  │                CandidateResult、CallRecord、ReportedUsage、PageDraft
│  │                PageLayoutSpec、Rect、Slot、PageVersionView
│  │                ReplacementHint、ExportRequest、ExportSnapshot、ExportIssue
│  │                OperationResult、DomainError、ErrorCode
│  └─ policy/       TaskStateMachine、CapabilityPolicy、PreviewFingerprint
│                   RetryPolicy、CancellationPolicy、PageLayoutRules
│                   CostFormatter、IdempotencyKey
├─ infrastructure/
│  ├─ provider/     MockImageProvider、MockScript、MockImageCanvas
│  │                OpenAiImagesProvider、ProviderRegistry、HttpRedaction
│  ├─ persistence/  JsonServiceConfigRepository、JsonTaskRepository
│  │                FileCandidateStore、JsonUsageRepository、JsonPageDraftStore
│  │                JsonPageOrderRepository、AtomicFileWriter、RecoveryScanner
│  ├─ credential/   SharedCredentialStoreAdapter（或批准的 DpapiCredentialStore）
│  │                SecretCharArray
│  ├─ export/       PngExporter、PdfBoxExporter
│  └─ core/         CoreAssetAdapter、FakeCoreAssetPort（仅测试源集）
├─ bootstrap/       BModuleContext、BShutdownHook
└─ resources/       fxml/、css/、mock-images/
```

**每个类的职责唯一**：例如 `TaskCoordinator` 不改图片像素、`PageRenderer` 不读写文件、`ExportService` 不决定换图、`ArchiveService` 不分配版本号。可按需要拆小类，但不要把网络/状态/UI/文件全部塞进一个 ViewController。

### 2.3 线程模型与同步规则

| 执行者 | 负责 | 禁止 |
| --- | --- | --- |
| JavaFX Application Thread | 控件读写、显示对话框/进度、调用服务入口 | 不做 HTTP/轮询等待/大图解码/渲染/文件写 |
| `TaskCoordinator`（单线程控制队列） | 受理任务、状态迁移、写任务/调用状态、派发工作、接收 worker 事件 | 在控制线程做长 HTTP/PDF；避免多线程各自改 task |
| `generation-worker`（建议固定 1，可配置上限） | 按快照调用 Provider、等待结果/必要轮询、下载字节 | 不改 UI/任务状态；不直接更新仓储；不持有密钥比调用更久 |
| `export-executor`（1 线程） | 导出预检后的图像读取/渲染/PNG、PDF 写盘 | 不影响正式数据；不让并发导出同名文件竞争 |
| `io-executor`（2～4 线程/虚拟线程可选） | 图片解码/缩略图/哈希/自动暂存写盘等 | 不阻塞 FX；不共享可变草稿对象 |

**规则**：`GenerationTask` 为协调器拥有的可变聚合根，所有命令/事件通过 `TaskCoordinator`；UI 与 worker 都只传不可变副本/事件。改为新状态时先持久化成功，再发布到 UI 事件总线；通知 UI 用 `Platform.runLater`。后台事件带 `projectId`；若当前打开项目不同，只更新原项目存储，不弹出到当前项目界面。

**本地事务/一致性**：单聚合 JSON 写临时同目录文件，成功后原子替换；候选原图先写 `.part`、校验可解码/哈希后改名并登记元数据；页面草稿单文件小 JSON；页序单文件。跨 B/核心不做分布式事务，采用“本地记录意图/请求标识→核心幂等执行→本地记录回执→异常重开按原标识核对”，确保至少一次请求但至多一次业务效果。

### 2.4 本地数据布局与持久化

具体根路径由组长公共项目存储提供；若没有，B 在系统应用数据目录下使用项目唯一 ID 子目录（不得用项目名/路径代替 ID）：

```
%LOCALAPPDATA%/PanelWeft/                    （路径由公共设施定）
├─ credentials/  ← 独立凭据存储（或OS凭据库），不在项目目录
├─ service-configs.json                     全局非敏感服务配置（不含 Key）
└─ projects/{projectId}/module-b/
   ├─ tasks/{taskId}.json                    GenerationTask+Attempt+Candidate元信息
   ├─ candidates/{taskId}/{attemptNo}/{candidateId}.png
   ├─ calls.jsonl 或 calls/{callId}.json    只追加调用/用量；默认项目内
   ├─ page-drafts/{draftId}.json            页面草稿+最近成功暂存
   ├─ page-order.json                        项目有序列 [{pageId, order}] + revision
   ├─ exports/{exportJobId}/                 进行中的临时文件/最终清单（成功后保留结果记录）
   └─ recovery/                              必要时原子写日志/备份（old.bak）
```

`service-configs.json` 按服务配置列表保存（显示名、模式、baseUrl、modelId、enabled、能力探测时间/内容指纹）。**任何 config JSON 不包含 API Key 字段**。凭据存储条目用 `configId + normalizedBaseUrl + modelId` 的身份绑定；地址/模型/服务类型改变后旧凭据不自动使用并要求重新设置。模型数据可能按项目隔离；服务配置为应用级、可被多个项目使用，但启用/密钥是否全局由 Q06 组长确认。若公共凭据机制只提供一对 KV，可用 `credentialRef = "panelweft:b:"+configId+":"+fingerprint(baseUrl+"|"+modelId)` 作 key；不变式是绝不把明文 key 写入任何 JSON。

写入工具 `AtomicFileWriter.write(Path target, byte[] content)`：父目录创建→同目录唯一临时文件→写+`force(true)`（可行时）→`Files.move(tmp,target,ATOMIC_MOVE,REPLACE_EXISTING)`（不支持时回退安全替换并保留 `.bak`）→失败清理临时，旧文件不变。读时若主文件损坏尝试 `.bak` 但标记 `recoveredFromBackup`；候选文件记录 SHA-256，读预览/归档前检查完整性。

## 3　核心数据结构、状态机与接口

### 3.1 值对象与聚合（建议直接按此建模）

```java
// ID 全部为不可变值对象，构造时校验非空；禁止用 String 互转项目/任务/候选/页面 ID
record ProjectId(UUID value) {}  record ServiceConfigId(UUID value) {}
record TaskId(UUID value) {}     record CandidateId(UUID value) {}
record AttemptNo(int value) {}   record PageId(UUID value) {}
record AssetVersionRef(UUID assetId, UUID versionId) {}
record PageVersionRef(UUID pageId, UUID versionId) {}

enum ServiceMode { SIMULATED, REAL }
enum Capability { UNKNOWN, SUPPORTED, UNSUPPORTED } // 未知≠支持
record ServiceCapabilities(Set<String> supportedSizes, Integer maxImages,
        Capability cancel, Capability query, Capability progress,
        Capability reportsUsage, Capability reportsCost, Instant testedAt, String fingerprint) {}

class ServiceConfig {                 // 非敏感；无 API Key 字段
    ServiceConfigId id; String displayName; ServiceMode mode;
    String baseUrl; String modelId; String providerType; boolean enabled;
    ServiceCapabilities capabilities;              // 可能为空/未知
    String configurationFingerprint;                 // 地址/模型/类型/密钥指纹，不存明文指纹可派生
}
```

`ServiceCapabilities.supportedSizes/maxImages` 是“已知事实”；为空表示未知。`probe()` 返回的 PROBE 结果只更新这些项；模型动态行为仍以实际请求为准。

```java
record PromptSource(AssetVersionRef ref, String kind, String title, String content) {}
record GenerationPreview(UUID previewId, UUID submissionId, ProjectId projectId,
        ServiceConfigId configId, ServiceMode mode, String baseUrl, String modelId,
        AssetVersionRef storyboardRef, TargetSpec target, List<PromptSource> sources,
        String effectivePrompt, Integer requestedCount, String requestedSize,
        String feeHint, String fingerprint, Instant createdAt) {}
sealed interface TargetSpec permits NewFrame, RedrawExistingFrame {}
record NewFrame() implements TargetSpec {}
record RedrawExistingFrame(UUID frameAssetId, AssetVersionRef originalVersion) implements TargetSpec {}

record TaskSnapshot(ProjectId projectId, ServiceMode mode, ServiceConfigId configId,
        String baseUrl, String modelId, AssetVersionRef storyboardRef, TargetSpec target,
        List<AssetVersionRef> actualInputRefs, String effectivePrompt,
        Integer requestedCount, String requestedSize, String feeHint,
        Instant confirmedAt) {}     // 提交后不可变；不含密钥

record Attempt(UUID attemptId, AttemptNo attemptNo, AttemptState state,
        DispatchState dispatchState, Instant startedAt, Instant endedAt,
        String errorCode, String errorDetailRedacted, String providerJobId,
        List<CandidateId> candidateIds, UUID callRecordId) {}

class GenerationTask { // 由 TaskCoordinator 单线程修改；持久化整个聚合
    TaskId id; ProjectId projectId; TaskSnapshot snapshot; TaskState state;
    int currentAttemptNo; List<Attempt> attempts; boolean dispatchBlocked;
    boolean partialSuccess; long revision; Instant createdAt, updatedAt;
}
```

`ActualInputRefs`：至少包含所选分镜版本；若有角色/场景文字版本，按用户选择顺序包含；目标原稿版本另在 `target`，不混作“内容输入”。实际文本内容从核心读取后冻结在 `snapshot` 的 `effectivePrompt` 与来源快照中（来源版本及其标题等用于展示）。**可选参数若未发送就不伪造**：`requestedCount` 可 null 表示未知/模型默认，`requestedSize` null 表示未知/不传；实际显示以服务结果为准。`feeHint` 为可展示的当前费用提示（如“通常产生真实费用，金额未知”），不存假金额。

```java
enum Availability { AVAILABLE, UNAVAILABLE, CLEANED }
enum ReviewState { PENDING_REVIEW, REJECTED, ARCHIVING, ARCHIVED, ARCHIVE_FAILED }
record ArchiveConflict(String kind, AssetVersionRef taskInputVersion,
        AssetVersionRef currentInputVersion, AssetVersionRef originalTaskTarget,
        AssetVersionRef currentTarget, String summary) {}
record CandidateResult(CandidateId id, TaskId taskId, AttemptNo attemptNo, int ordinal,
        String fileRelativePath, String sha256, int widthPx, int heightPx, String mimeType,
        Availability availability, ReviewState reviewState,
        ArchiveConflict conflict, AssetVersionRef archivedRef, Instant archivedAt,
        String rejectReason, Instant cleanedAt) {}

record ReportedUsage(Long inputTokens, Long outputTokens, Long totalTokens,
        Long imageCount, BigDecimal amount, String currency) {}   // 未报告字段为 null
record CallRecord(UUID id, ProjectId projectId, TaskId taskId, AttemptNo attemptNo,
        ServiceMode mode, String modelId, Instant startedAt, Instant endedAt,
        String result, String errorCode, DispatchState dispatchState, ReportedUsage reported) {}
```

`CandidateResult.availability=CLEANED` 时原文件已按用户确认删除，记录仍在，`ordinal` 仍占位；重开/历史显示“已清理”，不报“生成失败”。`UNAVAILABLE` 用于损坏/取回不完整，文件可保留；只有 `AVAILABLE && (PENDING_REVIEW or ARCHIVE_FAILED)` 可请求归档。`ARCHIVE_FAILED` 仅表示明确可重试核心失败；回执未知时仍为 `ARCHIVING` 或待核对状态（持久化 attempt 的 `archiveRequestId`），重开通过核心核对，不显示“未归档可随意清理”。

```java
enum TaskState { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELING, CANCELED, UNKNOWN }
enum AttemptState { RUNNING, SUCCEEDED, PARTIAL, FAILED, CANCELED, UNKNOWN }
enum DispatchState { PREPARING, SENT, NOT_SENT, UNKNOWN_SENT }
enum PageLayoutKind { SINGLE, TWO_STACKED }
record Rect(int x, int y, int width, int height) {}
record Slot(String slotId, Rect frame, AssetVersionRef imageRef) {}
record PageLayoutSpec(PageLayoutKind kind, int widthPx, int heightPx, int marginPx,
        int gapPx, List<Slot> slots) {}      // 保存具体几何，不只存 kind
record PageDraft(UUID draftId, ProjectId projectId, PageId pageId, PageVersionRef baseVersion,
        String pageName, PageLayoutSpec layout, boolean dirty, boolean formallySaved,
        Instant lastAutoSavedAt, String formalSaveError, long revision) {}
record ReplacementHint(PageVersionRef pageVersion, String slotId,
        AssetVersionRef currentImage, List<AssetVersionRef> candidateNewVersions,
        List<String> issueCodes, String explanation) {}
record ExportRequest(ProjectId projectId, Scope scope, Integer fromOrdinal, Integer toOrdinal,
        ExportFormat format, Path targetDir, String fileNameBase, boolean sampleConfirmed,
        boolean overwriteConfirmed) {}      // 初始用户意图；预检后可要求补充确认
enum ExportFormat { PNG, PDF }
record ExportSnapshot(UUID jobId, ProjectId projectId, List<ExportPage> pages,
        ExportFormat format, Path stagingDir, List<Path> targets, String label,
        boolean sample, Instant startedAt) {}
record ExportPage(int ordinal, PageVersionRef pageVersion, PageLayoutSpec layout,
        Map<String, AssetVersionRef> slotRefs) {}
```

`ExportSnapshot.pages` 顺序即本次导出顺序；`ordinal` 取导出开始时项目页序序号。`label` 只表示样稿/成品（界面/文件名约定待 Q05）；`stagingDir` 属实现内部临时，不存成跨机器路径。

### 3.2 任务与尝试状态机

```
界面草稿 ──确认提交──▶ QUEUED ──调度开始──▶ RUNNING ──≥1可读候选──▶ SUCCEEDED
                             │                  ├─明确失败──▶ FAILED
                             │                  ├─无终态证据/中断恢复──▶ UNKNOWN（结果待核对）
                             ├─排队取消──▶ CANCELED（0 调用、0 候选）
                             │                  └─申请取消（仅支持时）──▶ CANCELING
                             │                                          ├─确认取消──▶ CANCELED
                             │                                          ├─先返成功──▶ SUCCEEDED
                             │                                          └─失败──▶ FAILED
                             └─异常退出后重开：QUEUED 保持但 dispatchBlocked=true（不自动发）
FAILED / CANCELED 且无成功结果 ──新 retryRequestId 确认──▶ QUEUED（同 task，attemptNo+1）
UNKNOWN ──查询/人工核对确认结果──▶ SUCCEEDED/FAILED（不得直接重试未核对）
```

`partialSuccess=true` 时主状态可为 `SUCCEEDED`（至少一张可读候选），但界面必须同时显示“部分失败：已取回可读 x / 请求 y”，界面/历史不得说全部成功。`attempt.state`：推理结果至少一张可读为 `SUCCEEDED`，有坏图/少返回但非全坏为 `PARTIAL`，全不可读/明确失败为 `FAILED` 等；task 保留请求数量和实际可读数量，不补假图。

- **只有协调器**可调用 `TaskStateMachine.next(state,event)`，非法转移抛 `IllegalStateTransition` 并记诊断，不修改原对象。
- **重复事件**：若 worker 事件 attemptNo ≠ currentAttempt，则作为迟到事件：不更新现有任务，只记拒绝日志；已 `CANCELED` 的“成功结果”绝不能变 `SUCCEEDED` 或创建候选；`CANCELED` 仅在服务确认取消后成立。
- **运行中取消（P1）**：若 `ServiceCapabilities.cancel != SUPPORTED`，命令返回“不支持/未证实取消”，状态不变；若 SUPPORTED 则先持久化 CANCELING→发 Provider cancel→等待事件；收到终态才离开 CANCELING。取消确认回执不确定说明确提示，不能显示已取消。
- **UNKNOWN 核对**：若 Provider 支持查询（SUPPORTED），用户点“查询结果”可以触发一次状态查询；若 UNSUPPORTED/UNKNOWN，不提供自动查询，显示人工核对说明。人工标记结果仅把“核对备注”写记录，不伪造真实 provider 终态；只有服务确证才置成功/失败，确需新尝试须遵循 RetryPolicy 的警告确认。

### 3.3 候选/页面草稿/导出局部状态

| 对象 | 状态/标记 | 能做什么 | 不能/边界 |
| --- | --- | --- | --- |
| 候选 | PENDING_REVIEW + AVAILABLE | 预览、不采用、确认归档 | 预览/不采用不建版；不采用→REJECTED，仍保留原图 |
| 候选 | ARCHIVING | 等待、查看冲突/回执；不可再次确认 | 本地记录归档请求标识；崩溃恢复向核心核对原回执 |
| 候选 | ARCHIVE_FAILED | 仅重试归档/放弃/保留 | 同次确认复用 archiveRequestId；不调 Provider 生成 |
| 候选 | ARCHIVED | 作为正式画格可用、查看来源；不能清理原归档成果 | 核心回执成功后；页面仍不自动换图 |
| 候选 | REJECTED | 保留不动；明确确认后可清理未归档且未引用的原图 | 不自动删；原任务/调用记录保留 |
| 候选 | CLEANED | 显示已清理；保留原记录 | 不代表任务失败；不可再归档/预览 |
| 页面草稿 | 有修改 dirty、未暂存/已暂存/暂存失败 | 编辑、自动/手动暂存、放弃、从最近成功暂存恢复 | 暂存≠正式版本；正式保存成功只清除已保存部分 dirty；保存中新增修改仍保留 dirty |
| 页面草稿 | 正式保存中/已保存/保存失败 | 成功后更新 baseVersion；失败可重试同 saveRequestId | 页面正式保存交核心；失败原页/引用不变，不丢输入 |
| 页序 | 加载/已修改/保存失败 | 拖动、上下移动、重开保持、可撤回当前操作 | 只改 B 项目有序列表，不改页面版本、不换图、不触发影响分析 |
| 换图预览 | 局部临时预览 | 选核心提示版本、取消、勾选多个位置、一次确认 | 仅确认后交核心；未勾选保持原引用；取消不改任何正式数据 |
| 导出 | 预检中/需样稿确认/需覆盖确认/阻止/执行中/成功/失败/已取消 | 修缺图/改名/确认样稿与覆盖/开始/取消本地导出 | 空槽缺图整次阻止（样稿也阻止）；成功以全部所选页实际可读为准；不改变待复核/版本 |

### 3.4 与核心资产引擎的端口（建议签名；最终以组长公共契约为准）

```java
public interface CoreAssetPort {
    List<SelectableInput> listSelectableInputs(ProjectId p) throws CoreAccessException;
    VersionContentView readVersion(ProjectId p, AssetVersionRef ref) throws CoreAccessException;
    TargetContext readTargetContext(ProjectId p, TargetSpec target) throws CoreAccessException;
    List<FrameChoice> listUsableFrameVersions(ProjectId p) throws CoreAccessException;
    PageVersionView readPageVersion(ProjectId p, PageVersionRef ref) throws CoreAccessException;
    List<ReplacementHint> findReplacementHints(ProjectId p, PageVersionRef ref) throws CoreAccessException;

    ArchiveReceipt archiveCandidate(ArchiveCandidateRequest request) throws CoreAccessException;
    Optional<ArchiveReceipt> queryArchiveResult(ProjectId p, UUID archiveRequestId) throws CoreAccessException;
    PageSaveReceipt savePage(ProjectId p, SavePageRequest request) throws CoreAccessException;
    Optional<PageSaveReceipt> queryPageSaveResult(ProjectId p, UUID saveRequestId) throws CoreAccessException;
    PageSaveReceipt replaceSelectedSlots(ProjectId p, ReplaceRequest request) throws CoreAccessException;
    Optional<PageSaveReceipt> queryReplacementResult(ProjectId p, UUID replaceRequestId) throws CoreAccessException;

    boolean isCandidateStillReferenced(ProjectId p, CandidateArchiveLookup lookup) throws CoreAccessException;
    void reportGenerationProgress(UpdateFeedback feedback) throws CoreAccessException;
}

sealed interface ArchiveReceipt permits ArchiveSaved, ArchiveConflict, ArchiveInProgress, ArchiveNotSaved {
    record ArchiveSaved(AssetVersionRef frameVersion, Instant savedAt) implements ArchiveReceipt {}
    record ArchiveConflict(List<ArchiveDifference> differences) implements ArchiveReceipt {}
    record ArchiveInProgress() implements ArchiveReceipt {}
    record ArchiveNotSaved(String reasonCode) implements ArchiveReceipt {}
}
```

`ArchiveCandidateRequest` 必须携带：`projectId、archiveRequestId、candidateId、taskId、attemptNo、candidate序、候选图像内容/可读引用与SHA-256、targetSpec（新画格名或重绘画格+原稿版本）、实际输入版本列表、生成方式、模型、提示词、已发送参数、生成时间/确认时间（若核心需要）、用户确认`。**核心收到后自己做**：归属/权限校验、原稿/输入版本是否已变、引用校验、分配画格/版本 ID、登记正式来源标记。核心返回 Saved 才可算归档；若 Conflict，B 显示差异但保留候选 PENDING_REVIEW+conflict，用户重新确认采用**新 `archiveRequestId`** 且明确 `acknowledgeDifferences=true`（实际输入与旧目标仍不变）才可再提交。若核心网络失败，B 保留原 requestId 并置 ARCHIVE_FAILED；同 requestId 重试要么返回原 ArchiveSaved（幂等）要么明确未保存；不可产生第二个版本。

**页面接口**：`SavePageRequest` 携带 `saveRequestId、projectId、basePageVersionId?、pageName、layoutSpec（各槽 frame 几何 + 对应 AssetVersionRef）、用户确认`。新页 base 空；更新旧页带 base；核心保存并返回 `PageSaveReceipt(pageId,pageVersionId,savedAt,perSlotRefs)`。`ReplaceRequest` 携带 `replaceRequestId、projectId、fromPageVersionId、Map<slotId,newImageRef>（只含选中替换）、其余槽明确保持原引用、用户确认`；核心只替换所选槽并另存新版，旧版本保留、未决问题保留。两者均必须支持同 requestId 幂等查询。若核心无法按 requestId 查询，则 B 在 `ARCHIVING/SAVING` 状态等待/重试同一请求获取原回执，不得在超时后直接宣称失败并另起请求；此能力需组长在公共接口明确（见待确认）。

**B 向核心更新管理反馈**：`UpdateFeedback(projectId, updateItemId?, taskId, attemptNo, kind=TASK_STATE|ARCHIVED|FAILED|CANCELED, state, finalVersionRef?）`，只报事实；不自行修正其它项/更新顺序。核心若不提供更新计划关联，首期 B 仍保留任务执行和归档结果；反馈适配器空实现可不阻塞 B 主线但需组长确认。

### 3.5 外部图像服务端口 `ImageProvider`

```java
public interface ImageProvider {
    ServiceMode mode();
    CapabilityReport probe(ServiceConfig cfg, Optional<ApiSecret> secret);
    ProviderJob submit(ProviderRequest request, Optional<ApiSecret> secret) throws ProviderCallException;
}
public interface ProviderJob {
    String providerJobId();                     // 同步请求可用本地UUID
    Optional<ProviderProgress> poll();           // 不支持查询/进度返回empty
    ProviderOutcome awaitOutcome() throws ProviderCallException, InterruptedException;
    CancelOutcome requestCancel();               // SUPPORTED未确认：REQUESTED / CONFIRMED / UNSUPPORTED
    Optional<ReportedUsage> reportedUsage();
}
```

`ProviderRequest` 仅含 `modelId、effectivePrompt、requestedCount?、requestedSize?` 等已确认文字/必要参数。**不得包含 `ApiSecret` 字段、参考图字节、项目路径、未选角色/场景**；`ApiSecret` 以独立参数传入，仅在构造 HTTP 请求的局部作用域使用，`AutoCloseable`/Char[] 用完清零。`ProviderOutcome` 只含返回的 `List<RawImage>`（原始字节、contentType、服务声称尺寸/b64或URL来源）与可选用量/请求ID。错误类型 `ProviderCallException` 带 `ErrorCode code、boolean maybeAccepted、String safeMessage、Integer httpStatus?`，不携带 request headers。

`configured capabilities` 的三值 `Capability`: 只有 probe/真实响应/官方文档+实测确认才 SUPPORTED；不能因为“OpenAI 兼容”假定某模型支持取消/查询/费用。未知或未支持时：不启用相关 UI（取消运行中/查询）；画幅参数保持自动/不传；数量仅 1 或参数允许范围明确才可选；用量不显示真实费用。真实服务由 `ProviderRegistry` 按 `providerType/mode` 构造；模拟实现 `MockImageProvider` 用于日常/验收。`OpenAiImagesProvider` 仅为候选真实适配器（官方 SDK 参考），注册前按组长批准的授权测试确认 API base URL、模型标识、size/n 与返回字段；它不被写死成唯一服务。

## 4　详细功能设计与关键函数

### 4.1 B01 服务、安全密钥与连接（B01、B02）

**密钥端口（必需）**：`interface CredentialStore { CredentialState status(String ref); void save(String ref, char[] secret); Optional<ApiSecret> load(String ref); void delete(String ref); }`，`CredentialState = SET | MISSING | UNREADABLE`，`ApiSecret` 不提供明文 `toString`，用完清零。`ref` 由 `configId + configFingerprint` 派生。**生产实现由组长统一凭据方案提供**；若决定 Windows 桌面，可用 OS 凭据保护（如经批准的 DPAPI/凭据管理适配器，仅保存加密 blob，不做可逆混淆、不落 JSON/日志）。对异常：MISSING→提示设置；UNREADABLE/认证失败→提示重新配置，原 key 不自动发走。`delete` 后立即阻止真实调用；修改地址/模型/服务类型必须换新 ref 并要求重新输入密钥。**绝不可把 Key 放入 `ServiceConfig`、`TaskSnapshot`、`GenerationPreview`、`ApiException`、日志或导出物。**

| 函数 | 行为、校验与返回 |
| --- | --- |
| `ServiceConfigService.saveDraft(BasicConfigInput in)` | 显示名非空；模拟模式无需地址/模型；真实模式地址必须为绝对 HTTPS（仅测试用 localhost HTTP 例外）、模型标识非空，`enabled` 保存时默认 false 直到有凭据/测试；任何地址/模型/类型修改：清空旧能力、重新生成 configFingerprint、旧测试失效、不携带旧 key |
| `ServiceConfigService.setEnabled(id, boolean)` | 真实启用要求 `CredentialStore.status(ref)==SET`；否则拒绝并定位“密钥未设置”；停用不影响既有任务/历史 |
| `ServiceConfigService.setSecret(id, char[] raw)` / `deleteSecret(id)` | 委托 `CredentialStore.save/delete`；界面仅显示 SET/MISSING；成功后 `setEnabled` 可进行；不保存任何回显；raw 用后清零 |
| `ServiceConfigService.view(id)` | 返回不含密钥的只读视图（模式/模型/地址/启用/能力/最近测试）；历史任务保留旧 config snapshot |
| `ConnectionCheckService.check(id)` | 真实配置取 `CredentialStore.load(ref)` 后调用 `provider.probe(cfg, secret)`；模拟服务直接返回 `SIM_OK`；只做不消费创作内容的探测请求。处理期间配置指纹改变→丢弃结果；返回 `ProbeResult.success(capabilities,testedAt)` 或失败码 `AUTH_FAILED\|TIMEOUT\|UNREACHABLE\|PROTOCOL_ERROR`。记录能力三值、测试时间、fingerprint。若服务不支持无害探测，只标 UNKNOWN，不发送创作内容来“测试”。 |

**能力展示规则**：画幅列表为空/未知显示“未知（由服务默认决定）”；`maxImages` 未知不提供多张选择（默认1）；`cancel` 非 SUPPORTED 时运行中隐藏/禁用取消并说明；`query/progress/reportsCost` 同理。测试连接和真实提交严格分开，任何测试不会创建任务或调用生成端点。

### 4.2 B02 上下文/Prompt 草稿与 B03 预览提交

`GenerationDraftService` 维护**界面草稿**：`newDraft(projectId, configId, storyboardRef)`→`selectText(kind, AssetVersionRef)` 或 `deselect`→`editUserPrompt(text)`→`PromptComposer.compose(draft)`。`PromptComposer` 是纯函数，固定顺序：分镜内容 → 选中角色描述（按选择顺序） → 选中场景描述 → 用户补充。每段展示来源标题和版本；未选中角色的文本/参考图绝不拼入。字符超长只提示用户删减，不截断。每次草稿修改/上下文或配置变化使旧 `previewId` 失效（由 `PreviewRegistry.compareFingerprint` 校验），必须重新预览。

| 函数 | 行为、异常与输出 |
| --- | --- |
| `GenerationPreviewService.prepare(draft)` | 校验：当前项目；配置已启用且模式要求密钥存在；分镜/所选文字版本可读且属于项目；`target` 合法（重绘需原稿版本、新画格无需目标）；`effectivePrompt` 非空；`CapabilityPolicy.validate`（未知 size 不传、不支持/未知 count 只接受1或自动；参数范围）；生成 `GenerationPreview` + `submissionId` + `previewFingerprint` + 接收方（mode/baseUrl/model）+费用提示（未知即写“金额未知/以服务计费为准”，不编数字）。失败返回字段错误，不入队、不发请求。 |
| `PreviewRegistry.getValid(previewId)` | 比较指纹（规范化后的 effectivePrompt、sources版本/内容、configFingerprint、model、params、target、project、请求数量）与当前状态；无效抛 `PREVIEW_STALE`，用户须重新核对。 |
| `GenerationSubmissionService.submit(UUID previewId, UUID submissionId)` | 同一 `submissionId` 用 `ConcurrentHashMap.putIfAbsent(submissionId, CompletableFuture)` 合并并发点击；首个调用校验预览仍有效→构造不可变 `TaskSnapshot`→`taskRepository.saveNew(task)`→`coordinator.acceptNew(taskId)`→同一 Future 完成。**先持久化后入队**；持久化失败不能入队；异常移除映射仅当未成功受理。返回已有 `TaskId`。 |
| `GenerationSubmissionService.buildSnapshot(preview)` | 只放确认过的文字/参数/目标/实际版本、模式、模型、接收方地址、`effectivePrompt`、费用提示；**不放密钥、不放参考图/未选角色、不放 UI 控件引用**；重试永远复用该快照。 |

`PreviewFingerprint` 建议 SHA-256(UTF-8 JSON canonical fields)，只用于过期检测，不是安全签名；不需要含真实文本（为排障可不存原文指纹，比较时重新计算）。

### 4.3 B04～B06、B14 任务协调、取消、重试与恢复

| 函数/类 | 行为、异常与输出 |
| --- | --- |
| `TaskCoordinator.start()` | 加载当前项目未终态任务；`RecoveryService.recover()` 处理（见下）；启动调度 loop/worker/事件队列；恢复期间不自动发送请求。 |
| `acceptNew(TaskId)` | 非终态且快照持久化存在才入 FIFO；同 taskId 不重复入队。 |
| `dispatchNext()` | 协调器线程取最早 `QUEUED` 且 !dispatchBlocked 且未取消任务；创建 `AttemptNo=current+1`、`ATTEMPT RUNNING`、`CallRecord(PREPARING)` **先持久化**；构建 provider request（从 task snapshot）后交 worker；失败转事件。默认同时只运行一个；队列原子领取防止双派。 |
| `TaskExecutor.run(PreparedAttempt)` | 后台按快照配置从 `ProviderRegistry` 取 provider、从 `CredentialStore` load key（仅此刻）；调 `provider.submit(request, secret)` 并获取结果；对返回的每个原始图写临时文件并解析；发 `WorkerEvent.Delivered/Failed/Unknown/Canceled/Progress` 到协调器；不直接改仓储/UI。中断或关闭分别处理：任务不自动重启。 |
| `TaskCoordinator.onEvent(event)` | 校验 taskId/attemptNo/状态守卫；调用 `ImageIngestionService` 校验并正式化候选文件/元信息；更新尝试/任务、用量记录、终态；**先写 tasks/{id}.json + call 记录，成功后才发布 UI 事件/向核心更新管理反馈**。失败保留旧一致状态并记录诊断。 |
| `CancellationService.cancel(taskId, commandId)` | 先做 commandId 幂等，再按状态：QUEUED→移队列+状态 CANCELED（无调用/候选）；RUNNING且capability SUPPORTED→保存 CANCELING 后发 `ProviderJob.requestCancel`；UNKNOWN/UNSUPPORTED→返回提示不改变；CANCELING/终态→返回当前事实。**取消确认后迟到成功结果不得通过**。若服务先成功→SUCCEEDED并说明取消未生效。 |
| `RetryService.retry(taskId, retryRequestId)` | 仅 `FAILED` 或 `CANCELED` 且本次任务无可用成功候选；同 retryRequestId 幂等。检查原快照所需资源仍可读取（若凭据因删除/过期需重设/重选；不能自动用当前新版输入）并弹再次计费确认。确认后在协调器追加新 AttemptNo/新 CallRecord，同 task 旧 attempt/候选不删；重置 QUEUED，`dispatchBlocked=false`。`UNKNOWN` 不允许；已成功任务需新生成任务。 |
| `RetryService.retryFetchOnly(taskId, attemptNo)` | 仅服务已成功返回图片引用/结果但其字节下载失败且 provider 支持重新取回时：重试取图同一 attempt，不新增推理尝试/调用；成功可正常生成候选；仍失败保持错误，不自动重生成。 |
| `RecoveryService.recover()` | `tasks/*.json` 加载；`RUNNING`/`CANCELING` 无终态证据→任务 UNKNOWN、当前尝试 UNKNOWN（附“上次应用中断，请核对”）；`QUEUED` 置 `dispatchBlocked=true` 不自动发；`ARCHIVING` 候选保留并查原归档（见 Archive）；清理 `.part` 孤立临时；重建页序/草稿索引。记录恢复摘要供 UI 展示。**不新增任何任务/调用/候选/资产/版本或重发 HTTP**。 |

**ErrorCode 建议**（前端映射为原因+下一步）：`UNAUTHENTICATED/UNAUTHORIZED, RATE_LIMITED, QUOTA_EXCEEDED, INVALID_REQUEST, CONTENT_REJECTED, NETWORK_UNREACHABLE, CONNECT_TIMEOUT, RESPONSE_TIMEOUT_UNKNOWN, CANCELLED_CONFIRMED, CANCEL_UNSUPPORTED, OUTPUT_INVALID, FETCH_FAILED, CANCELLED_LATE_IGNORED, STORAGE_WRITE_FAILED, CORE_UNAVAILABLE, CORE_CONFLICT, PREVIEW_STALE, INVALID_STATE`。HTTP/JSON 异常在 provider 适配器边界统一转为带 `maybeAccepted` 的异常。`maybeAccepted=true` → UNKNOWN；只有明确拿到失败响应/确定未发送才 FAILED；不能笼统“catch Exception→failed+重试”。

**模拟服务实现（必需）**：`MockImageProvider` 读取每次尝试的 `MockScript`（测试/本地配置指定，比如模式序列 `SUCCEED(2)`、`TIMEOUT_AFTER_RECEIVE`、`AUTH_FAILED`、`PARTIAL_CORRUPT`、`CANCEL_THEN_LATE`、`UNSUPPORTED_CANCEL` 等），按已有 `MockImageCanvas` 生成带任务/候选编号的可读 PNG（可人为坏图）；用可控延迟/测试时钟，不在生产真实路径暴露“故障注入”开关给真实 provider；每次调用本地计数供验收核对请求次数。模拟记录 mode=SIMULATED，不写真实费用。

### 4.4 B07 候选审核、B13 保留清理、B08 归档

`ImageIngestionService.ingest(event)` 对每个返回字节：写 `candidates/.../.part`→`ImageIO.read` 非空、宽高>0→计算 SHA-256→成功后原子移动至正式路径；创建 `CandidateResult(AVAILABLE, ordinal)`；解码失败建 `UNAVAILABLE` 占位记录（不进入确认）；至少一可用才算 attempt SUCCEEDED/PARTIAL；全部失败 attempt FAILED（若已推理且服务报告用量仍保留）。候选按收到顺序编号，重试新 attempt 从1重新编号，不覆盖旧候选文件。`CandidateReviewService` 仅查询/校验，不修改原图；`getProvenance(candidateId)` 关联 task snapshot+attempt；来源缺项或哈希/解码失败→`ConfirmEligibility.blocked(reason)`。UI 不可用项也保留序号占位。

| 函数 | 行为、异常与输出 |
| --- | --- |
| `CandidateReviewService.reject(candidateId, commandId)` | 仅 `PENDING_REVIEW && AVAILABLE`→`REJECTED`；同 commandId 幂等；不删文件；`ARCHIVING/ARCHIVED/ARCHIVE_FAILED` 的确认流程不由此改状态。 |
| `CandidateCleanupService.plan(candidateId)` | 只有 `!ARCHIVING && !ARCHIVED && availability != CLEANED` 才可进入候选清单；调用核心 `isCandidateStillReferenced`；若为归档中/已归档/仍被引用/清理中→不可清并显示原因；若 `ARCHIVE_FAILED` 但核心可能已保存/不确定→必须先核对原归档结果，确认未保存且无引用后可清；列出候选原图、不可恢复提示和目标。 |
| `CandidateCleanupService.clean(candidateId, cleanRequestId)` | 确认后：保护检查通过→删除本地候选原图（或移入不可恢复清理区，最终不可用）→保存 `availability=CLEANED, cleanedAt`；不删任务/尝试/调用/归档回执；清理失败保留 AVAILABLE/原文件并标错可重试。幂等：重复清理返回已清理；不物理删除已归档正式资产。 |
| `ArchiveService.prepare(candidateId, ArchiveTargetInput, acknowledgedConflict=false)` | 校验候选属于当前项目/当前模式、AVAILABLE、状态 PENDING_REVIEW/ARCHIVE_FAILED、目标名非空/原稿有效；生成/复用 archiveRequestId；冲突重新确认需 acknowledgedFlag；构造 `ArchiveCandidateRequest` 含 task snapshot 与来源。 |
| `ArchiveService.confirm(candidateId, targetInput)` | 首次确认：**先把候选置 ARCHIVING 并保存 archiveRequest 记录（含 requestId、目标、attempt来源、时间）**→调 `core.archiveCandidate(req)`。`ArchiveSaved`→保存 ARCHIVED+archivedRef+回执；`ArchiveConflict`→候选回 PENDING_REVIEW 并持久化 conflict（不丢弃），界面列出 task用版 vs 当前版，等待用户放弃或比对后重新确认；网络/核心不可用→ARCHIVE_FAILED（保留原 requestId/候选/原图）；重复确认同 requestId 只重试原结果/查询。 |
| `ArchiveService.reconcileOnStartup()` | 对上次 `ARCHIVING` 或无回执记录：用原 archiveRequestId 调 `core.queryArchiveResult(projectId, requestId)`（或同请求重放取原回执）。Saved→标 ARCHIVED；NotSaved→可标 ARCHIVE_FAILED/等待重试；InProgress→保持；Conflict→差异待确认。不产生新 requestId、不调用 Provider。 |
| `ArchiveService.reconfirmAfterConflict(candidateId, acknowledged=true)` | 用户已比对差异后明确仍采用：生成新 archiveRequestId，保留原实际输入/旧目标，向核心提交并声明已确认差异；成功只增一版（核心按实际旧输入登记），V3等未决复核原因由核心保留；页面不自动换图。 |

**归档与清理顺序**：核心保存成功后 B 记录回执；若本地回执写入失败，核心仍已成功，恢复时靠 archiveRequestId 查询，不允许把候选重新当 PENDING_REVIEW 发起新归档。候选清理必须不碰已归档正式资产、不删本地任务/调用；`isCandidateStillReferenced` 可能需核心对归档文件引用/页面引用/导出快照的联合判断，接口不明时可保守只允许清理确认未归档、从未归档且无本地活跃引用者（不预置危险默认）。

### 4.5 B09 页面编排、自动暂存与保存

**页面草稿模型**：`PageEditorViewModel` 只持有当前页面草稿预览；每次修改生成新不可变 `PageDraft`（revision+1、dirty=true）。`PageAutosaveService` 看守草稿变化，在组长统一周期/节流触发时调用 `PageDraftService.saveDraft`：将 `draftId/projectId/pageId?/baseVersion?/pageName/layout` 写 `page-drafts/{draftId}.json`（原子替换），成功更新 `lastAutoSavedAt`，不调用核心 Version 保存/不触发影响分析。默认建议防抖 800～1500ms+最长间隔 5s，但最终周期由全组自动保存规范定。自动暂存失败保留上次成功文件并显示错误；不将半写文件当最近成功。

| 函数 | 行为、异常与输出 |
| --- | --- |
| `PageDraftService.listWorkspace(projectId)` | 读取核心正式画格版本列表摘要、项目页面版本清单与 B `page-order.json`；对账：新页面无页序项则按核心返回创建顺序追加末尾；页序中不存在的核心页标 stale 保留原位置；核心存在但页序缺失的页补末尾并记录修复；不静默删任何页/改正式版本。返回 `PageWorkspaceView`（有序页面摘要、可选正式画格、待恢复草稿）。 |
| `PageDraftService.newDraft(projectId, pageName, kind)` | 校验页名 trim 后非空（允许重名按 SRS Q02）；为草稿生成 draftId、baseVersion=null；`PageLayoutSpec` 取 `PageLayoutPresets.defaultFor(kind)`（单格/上下双格；像素尺寸/边距/间隙默认由 Q05 配置）；槽全空。 |
| `PageDraftService.placeImage(draft, slotId, AssetVersionRef)` | 只接受核心 `listUsableFrameVersions` 里有效的正式画格版本；槽存在；同图可放多槽；更新后 dirty。若版本不可读/停用/失效，拒绝或明确提示（停用/失效由核心问题状态）；候选待审核永不可选。 |
| `PageDraftService.changeLayout(draft, newKind)` | 单→双：保留原图为上槽，下槽空；双→单：若两槽都有图返回 `NEEDS_KEEP_CHOICE(slotIds)`，用户显式选择保留哪张后才应用；另一张仅移出草稿，不删核心图；取消保持旧草稿。 |
| `PageDraftService.restoreIfRequested(projectId)` | 启动/打开页若发现 `page-drafts/*.json` 中 dirty/未正式保存草稿，列出项目、页名、最后暂存时间；用户确认恢复→以暂存内容重建草稿并标 dirty，不自动创建正式版本；不接受过期/其他项目草稿；未确认恢复不覆盖已有正式内容。恢复后仍须用户正式确认保存。 |
| `PageLayoutRules.validate(draft)` | 页名非空；槽数与版式一致；每槽必须有可用图（SRS B09 空槽位置提示并阻止正式保存）；引用必须来自核心可读正式版本；位置在画布内、矩形不重叠/不越界。返回 `List<PageIssue>(slotId,code)` 全部列出并定位。 |
| `PageGeometry.fitContain(Rect frame, int imgW, int imgH)` | 纯函数：`scale=min(frame.w/imgW, frame.h/imgH)`；`dstW=round(imgW*scale)`、`dstH=round(imgH*scale)`；`x=frame.x+(frame.w-dstW)/2`、`y=frame.y+(frame.h-dstH)/2`；返回整数像素目标矩形。保证不拉伸/不裁切；结果限制在 frame 内。舍入使用统一 `Math.round` 并在边缘处 clamp。 |
| `PageRenderer.render(PageLayoutSpec page, ImageResolver resolver, int scale)` | 根据明确几何画白色/统一底色整页；每槽读实际图像版本→等比 fit-contain 居中绘制；坏图抛 `ImageRenderException(assetVersionRef,slotId)`（带定位）；预览与导出共用本函数，预览可缩小显示但不可用不同布局算法。返回 `BufferedImage`。 |
| `PageDraftService.save(draft, saveRequestId)` | 校验 validate 通过、dirty；若已保存且无变更同请求返回原版本不建新版；构 `SavePageRequest`（明确版式几何、槽图版本、非空页名）；本地记录 SAVING 状态（保留草稿）→调 `core.savePage`。成功：更新 baseVersion/已保存基线/dirty 仅清除已保存部分；同 saveRequestId 重试同结果；失败/回执未知：保留草稿+错误，按原请求核对，不重发新请求、原页不改。 |
| `PageAutosaveService.onChange(draft)` | 更新内存草稿 revision；调度防抖暂存；如果保存/输入仍在进行不把新修改标成已保存；撤销/放弃只丢草稿不动核心。正式保存成功后若该修改已包含则清 dirty，否则保留新修改待下次保存。 |

**几何默认【待 Q05】**：可集中在 `PageLayoutPresets`（如 `A4_150` 约1240×1754像素、margin 64、gap 32 等仅作建议初值，需由原型/组长确认后写常量配置）。渲染与 PDF 页面物理尺寸映射统一由 preset 定义；旧页保存具体 `PageLayoutSpec`，以后修改默认 preset 不改旧页几何。颜色管理/PNG透明底色/PDF分辨率以组长确认输出质量为准，原型必须测长宽比、空槽、页数、可读性。

### 4.6 B10 页序与逐格换图

| 函数 | 行为、异常与输出 |
| --- | --- |
| `PageOrderService.load(projectId)` | 读 B project `page-order.json` 列表 `[pageId...]`；与核心页面清单对账（新增追加、缺失标异常保留、未来恢复）；返回每页 1-based ordinal；空项目允许空列表。 |
| `PageOrderService.move(projectId, pageId, targetIndex)` | 校验目标页；`remove`后 `Math.max(0,Math.min(targetIndex,size-1))` 插入；新序为独立不可变列表；原子保存 `page-order.json`（revision+1）；成功发布 UI 重编号；**不调用核心 savePage、不改任何页面版本、不换图**。保存失败界面恢复旧序并提示重试（或内存保留新序标未保存）。 |
| `PageOrderService.appendCreatedPage(pageId)` | core.savePage 成功返回新页后，如不在序中则追加末尾并保存；同一 pageId 幂等。 |
| `ReplacementService.loadHints(projectId, pageVersion)` | 调 `core.findReplacementHints`；按 slotId 展示 currentImage/candidates/reasons；无提示不推版本差；不自行比版本号/依赖。 |
| `ReplacementService.preview(draft, slotId, newVersion)` | 仅局部草稿显示替换效果；校验新版本来自核心提示可用列表且已归档可读；只改该槽，其他槽维持原图；可取消恢复，不持久化为正式状态。 |
| `ReplacementService.confirm(draft, Set<String> selectedSlots, replaceRequestId)` | 至少选一处；每个选中槽必须明确新版本；未选保持原引用；构 `ReplaceRequest`含原页面版本/逐槽变更/用户确认/关联更新项若适用→调 core `replaceSelectedSlots`。成功：更新页面基线/刷新提示/保留未选与未决原因；失败/冲突：保留草稿与原引用，指出 page/position/目标不可用，不自动选择其它版本；同 requestId 重试同结果，不重复建版。 |

**只读提示与确认分离**：`loadHints`/`preview`/调序/导出均不改变正式页面用图；只有 `ReplacementService.confirm` 把用户明确选中的槽位与具体新版本提交核心，由核心保存页面新版。换图成功后旧页面版本和未选槽位、未解除的其他复核原因保留。

### 4.7 B11 图片与 PDF 导出

| 函数/类 | 行为、异常与输出 |
| --- | --- |
| `ExportService.prepare(request)` | 校验项目/范围：ALL 或连续 [from,to] 均 1..N；格式 PNG/PDF；targetDir 存在/可写、文件名 base 合法；取 export-start 页序快照；逐个 `core.readPageVersion` + `core.listUsableFrameVersions`/可读性校验所选页每槽可用图像。生成 `PreflightReport`：`BLOCKING`（任何空槽/缺图/坏图/超范围/非法路径——整次阻止，样稿也阻止）列 page ordinal/slotId/asset ref；`NEEDS_SAMPLE_CONFIRM`：有核心待复核/停用/失效等未决问题但图可读，列出原因；`NEEDS_OVERWRITE_CONFIRM`：目标已经存在且用户未确认；全无则 READY。 |
| `ExportSnapshotFactory.capture(request, userConfirmations)` | **重新预检**（防止预检后变图/变页序）；冻结 `List<ExportPage>`（ordinal/页面版本/版式/每槽具体画格版本）、格式、目标临时区/最终 target paths、样稿标志（是否因未决问题确认样稿）、起始时间；此后用户调序/换图不影响本次。用户拒绝样稿/覆盖确认时直接零输出结束。 |
| `ExportService.start(ExportSnapshot)` | 同项目同时间仅一个导出；新建 job 临时目录（目标同盘临时目录优先便于安全发布）；状态 RUNNING；提交 `export-executor`；返回进度句柄；不阻塞 FX。 |
| `PngExporter.exportPage(ExportPage, snapshot, stagingDir)` | 读取固定版本各槽图像→`PageRenderer.render(..., scale)` 整页 raster→写入 staging `name_pNNN.png`（页码取 snapshot 的 ordinal，前导补零按 `ExportNaming`）→重新读/解码验证尺寸；每页一文件；失败抛对应 ExportError。 |
| `PdfBoxExporter.exportDocument(List<ExportPage>, snapshot, stagingDir)` | 按 snapshot 顺序为每页生成统一物理尺寸的 `PDPage`，将统一整页 raster 嵌入一页（不另走一套布局）；用 try-with-resources 关闭文档；写 staging `name.pdf`；重新打开验证页数/可读；按 `PDDocument.save` 不要输入输出同文件（不存在输入）并确认资源关闭。多页逐页释放大对象避免同时持全部原图。 |
| `ExportService.publish(staging, snapshot)` | 全部页生成并回读成功后才发布到最终路径；每个文件若目标已存在且无 overwriteConfirmed 则 `OVERWRITE_NOT_ALLOWED`（预检已防但仍二次检）；确认覆盖可替换；全部成功→返回 `ExportResult.SUCCESS(files, count, sampleFlag)`；任一失败→清理 staging/临时/未成功 final，返回 FAILED(error) 且不标成功；取消→停止后续页并返回 CANCELED；失败/取消不得保留被误认成功的半成品。 |
| `ExportNaming.targets(request, snapshotPages)` | 建议正式/样稿文件命名可区分：成品 `base_pNNN.png` / `base.pdf`；样稿尾缀由组长确认（如 `_样稿`）。`sample` 状态还必须在界面/导出结果文案明确。不强制添加页面内水印；若组长决定要水印/页眉，只作为叠图/标记步骤集中实现并验证字体/画面遮挡。 |

导出只读取核心固定版本，不修改页面/复核状态/不入库；导出 success/failed/canceled 与任务/归档状态无关。输出路径文件存在确认只对该次有效，不记住永久覆盖；避免路径遍历（`targetDir.resolve(fileName)` 规范化后必须仍在 targetDir 下）。

### 4.8 B12 用量记录、B14 历史查询与恢复

`UsageLedgerService` 与任务持久化同事务/事件处理：

- `beginCall(taskId, attemptNo, mode, modelId)` 在任务调度实际发请求前调用，写 `CallRecord`（PREPARING；null 用量）。排队的取消不调 begin，故不计调用。`markDispatched(callId)` 视适配器确认请求已发出改为 SENT；确定连接失败/未发送→NOT_SENT；无法判断→UNKNOWN_SENT。
- `completeCall(callId, result, suppliedUsage)` 写 endedAt、结果/错误码；只复制服务明确提供的 `inputTokens/outputTokens/totalTokens/imageCount/amount/currency`，其他 null。报告金额若缺失或币种缺失→ `CostFormatter` 显示“未知”，不得显示 0 或自行以 token 填金额；不同币种分列，不混加。模拟 mode= SIMULATED 单独标识不计真实调用。
- 每次推理 `Attempt` 与活跃调用一一对应；重试新尝试新调用；取图失败重取/核心归档重试/页面保存不新增推理调用。任务回执/候选清理/保留都不删除调用记录（SRS B13）。一次服务调用返回N张属于同一调用/用量，候选数不等于调用数。

`TaskHistoryService`：

| 函数 | 行为 |
| --- | --- |
| `search(projectId, filter)` | 当前项目按任务短编号精确/前缀或状态筛选；返回按创建时间倒序任务摘要（id, 目标分镜摘要, mode, state, attempts, readable/requested counts, updatedAt）；只读本 B 项目目录，其他项目不可见 |
| `detail(taskId)` | 返回 task snapshot、全部 attempts（时间/结果/错误/attemptNo/callRecord/candidateIds）、调用明细、候选审核/清理/归档回执、冲突/恢复备注；**不返回密钥**；缺字段显示“未记录/未知” |
| `viewArchivedOrigin(candidateId/archivedRef)` | 若已归档，返回正式版本引用与 task/attempt/候选序号/实际输入版本的追溯链接内容；核心是正式版本/引用权威 |
| `onStartupRecovery()` | RecoveryService 结果产生 `RecoveryNotice(projectId, List<unknownTaskIds>, blockedQueuedIds, recoveredDrafts, archivingChecks)`；UI 在打开项目时展示可核对条目；不自动恢复网络请求。 |

**重启恢复原则**：任务的已成功完成状态、调用及归档回执以**落盘成功**为事实；`RUNNING/CANCELING` 无终态证据→UNKNOWN；回执丢失的归档由 ArchiveService 用原 requestId 向核心查询原结果；本地保存失败保留旧一致态/备份，启动扫描不完整 `.part` 移入隔离，不成为候选；已清理候选仍保有记录并显示 CLEANED 不误报生成失败。

## 5　关键算法伪代码

### 5.1 幂等提交

```java
public TaskId submit(UUID previewId, UUID submissionId) {
    var mine = new CompletableFuture<TaskId>();
    var existing = submissions.putIfAbsent(submissionId, mine);
    if (existing != null) return existing.join();
    try {
        var p = previews.requireStillValid(previewId);       // 过期 -> PREVIEW_STALE
        var task = taskFactory.fromPreview(p, submissionId); // 快照不可变，无密钥
        taskRepository.saveNew(task);                         // 失败：未受理
        coordinator.acceptNew(task.id());
        mine.complete(task.id()); return task.id();
    } catch (RuntimeException e) {
        submissions.remove(submissionId, mine); mine.completeExceptionally(e); throw e;
    }
}
```

先登记同 ID Future 再校验/保存，双击/并发只有一个创建者且只入队一次；任务持久化成功才入队/返回编号；未受理才移除 ID 映射；受理后重放返回同任务号，不启动第二次调用。

### 5.2 归档状态与回执

```java
ArchiveResult confirm(candidateId, target, UUID requestId, boolean ackDiff) {
    var c = require(candidateId);
    require(c.availability()==AVAILABLE && (c.state()==PENDING_REVIEW || c.state()==ARCHIVE_FAILED));
    if (c.state()==ARCHIVE_FAILED && !c.archiveRequestId().equals(requestId)) throw ...;
    saveAndMarkArchiving(c, target, requestId);               // 先持久化
    try {
        var r = core.archiveCandidate(requestFactory(c, target, requestId, ackDiff));
        switch (r) {
          case ArchiveSaved s -> { markArchived(c.id(), s.frameVersion()); return SUCCESS(s); }
          case ArchiveConflict k -> { markConflictPending(c.id(), k.differences()); return CONFLICT(k); }
          default -> throw new CoreProtocolError();
        }
    } catch (RecoverableCoreException e) {
        markArchiveFailed(c.id(), requestId, e.code());       // 同 requestId 重试，不重新生成
        return RETRYABLE(e);
    }
}
// 启动：对 state==ARCHIVING 的候选，用 archiveRequestId 查核，不得生成新 id
```

### 5.3 自动暂存与恢复

```java
void onDraftChanged(PageDraft draft) {
    var revision = draft.revision();          // 递增不可变版本
    autosave.schedule(draft);                 // 防抖/最长间隔；FX 不等待磁盘
}
void saveDraftSnapshot(PageDraft snapshot, long rev) {
    try { draftStore.writeAtomically(snapshot);        // 上次成功文件只在新文件完整后替换
          markAutoSaved(snapshot.draftId(), rev, now()); }
    catch (IOException e) { reportDraftSaveFailed(e); } // 保留上次成功，dirty 保留
}
// 正式保存成功：只有 revision <= savedRevision 的内容才清 dirty；期间新输入仍 dirty
```

### 5.4 导出事务顺序

```java
ExportResult run(ExportRequest intent) {
    var pre = preflight(intent); if (!pre.ok()) return blocked(pre.issues()); // 含空槽缺图
    if (pre.needsSampleConfirm() && !intent.sampleConfirmed()) return blocked(...);
    var snap = snapshotFactory.capture(intent);          // 重新预检并冻结 ordinal/pageVersion/slots
    try (var stage = staging.create(snap.jobId())) {
       for (var pg : snap.pages()) { if (cancel.requested()) return canceled(); renderAndStage(pg, stage, snap); }
       verifyAllStaged(stage, snap);                      // PNG可读/尺寸；PDF页数
       publishVerified(stage, snap);                      // 同名须确认；全成了才成功
       return success(snap);                             // 不改核心页面/复核状态
    } catch (Exception e) { cleanupStaging(stage); return failed(classify(e)); }
}
```

## 6　界面与实现约束、测试及实施顺序

### 6.1 三个工作区的最小界面（对接组长的壳）

- **生成工作区**：服务摘要/配置抽屉（模式、模型、密钥“已设置/未设置”、测试时间/能力）；分镜选择、已选角色/场景版本标签；Prompt 编辑（保留草稿，预览需核对）；预览摘要（目标/服务/参数/费用提示）与确认；提交后显示任务号，**按钮在有确认/并发保护时不会双建任务**。实时状态文字（运行中/取消中/无法确认取消/结果待核对）绝不虚报。
- **任务与候选工作区**：任务列表（任务号/目标/模式/状态/尝试/已取回/请求数/等待或失败提示）；选中详情按尝试列时间、结果、错误与候选。候选按尝试分组编号、大图缩放、实际尺寸/模型/Prompt/参数/来源版本/审核状态；按钮“标记不采用/确认采用…/重试归档/清理原图…”按状态启用；冲突并列任务用版 vs 当前版；任务历史/调用明细同页抽屉。归档回执未到不能显示已归档。
- **页面与导出工作区**：缩略图页序带（拖动/上下移并重编号；草稿/正式状态文字）；中间整页预览；右侧页名、版式、逐槽具体用版/换图提示/暂存时间/保存按钮；新建/双→单去留确认。导出对话框：范围/格式/目标/文件名、完整预检问题（定位页码/槽）、样稿/覆盖二次确认、真实进度（已完成页/总页数）、最终结果样稿/成品与文件清单。**待办/问题用文字+图标，不只颜色（N07）**。

UI 线程只读可观察状态；所有后台完成经 `Platform.runLater`/Task 属性回 FX 线程。工作区命名/布局接入按组长壳调整，不另建全局主导航。

### 6.2 异常处理速查

| 触发 | 状态/动作 | 用户看到/下一步 |
| --- | --- | --- |
| API Key 缺失/不可读/认证失败 | 阻止真实请求；不把旧 key 发给其它地址 | 配置页重设/测试；模拟可用 |
| 参数超模型能力、Prompt空、材料源缺失/超长、确认前配置或版本变 | 不入队/重新预览 | 定位字段；删减/重选/重新确认，不能静默截断或换版本 |
| 明确失败（限流/配额/拒绝/服务端/坏响应） | attempt FAILED，保留任务/尝试/可能用量 | 原因分类；P1 手动重试需确认；内容拒绝不自动重试 |
| 请求已发后响应超时/断连/受理不明 | UNKNOWN 结果待核对；不自动重发 | 保留任务号、调用可能发生；先核对再操作 |
| 排队取消/运行中取消 | 见状态机；无确认不报已取消 | 提示取消进展、可能计费；迟到丢弃不入候选 |
| 取回部分坏图/全坏 | PARTIAL/FAILED；不补假图 | 坏图标不可用禁止确认；仅取图失败可重取 |
| 归档冲突/核心失败/回执丢失 | 保留候选；只重试归档/查原回执；不重新生成 | 并列版本差异；明确确认后只增一版 |
| 暂存失败/正式保存失败/调序失败 | 保留上次成功/编辑内容，标 dirty/错误 | 重试；不把暂存当正式、不清空用户输入 |
| 页面缺图/停用失效引用/换图保存失败 | 保存阻止/位置提示；失败保留原引用 | 补图/按核心提示处理；不自动换其它版本 |
| 导出空槽缺图/待确认未确认/重名/盘满/中断 | 整次阻止/不写最终文件/保留旧文件；错误或取消不报成功 | 定位页/槽，修复/确认/换名重试 |
| 本地写盘失败/损坏/磁盘满 | 保留旧一致数据/备份，记录诊断 | 清理空间重试；不能丢失已成功数据/不能假装保存成功 |

### 6.3 测试与验收实现映射

| 面向实现的关键测试（建议用 JUnit5＋FakeCore＋脚本Mock） | 要断言的关键事实 | 对应验收 |
| --- | --- | --- |
| 预览→提交并发双击；确认前改模型/上下文/接收方；勾选角色参考图 | 只发确认文字/必要参数；无参考图/未选内容；只一任务一HTTP；无效预览不发；无 key | T04、B-AC-01、N05 |
| 脚本返回2张其中1坏；返回数量不足；全坏 | 可读图可预览，坏图禁止确认；成功/部分失败单列；不补假图 | T04、T09/B-AC-08 |
| 服务收到后超时→重启；明确失败→换输入后重试；双击重试；取图失败 | 待核对不重发、服务只收一次；重试新尝试一次同旧快照；取图失败不新增推理调用 | T09、T10、B-AC-02 |
| 取消排队/服务确认后迟到/服务先成功/不支持取消 | 0调用已取消；迟到不入候选；成功优先；不支持不谎报 | T09、B-AC-08 |
| 同归档请求重复、核心成功回执丢失后重开、冲突后不改来源重新确认、跨项目 | 只增一版；回执核对不重复；冲突先提示；实际输入保持旧版；未解复核原因保留；不改当前项目 | T08、T11、B-AC-03/04 |
| 两图归档一张、另一不采用、重启、明确清理第二张、尝试清理已归档图 | 清理前均在；清理后只第二图CLEANED；正式图/任务/尝试/调用可查；保护阻止；未知费用不填0；模拟不计真实 | T19、T09/B-AC-08 |
| 自动暂存后强制退出重开；未到下次暂存退出；保存失败；双→单确认去留；页序调序保存失败 | 恢复最近成功暂存；无版本新增；不删原图；失败保留编辑/原序；调序不改版本 | T05、T17、B-AC-05/06 |
| 多槽共用同图；只选一格换；换图提示停用/失效；缺失图；页序重开 | 只选中位置变新；未选与旧版保留；问题定位；页序重开一致 | T02/T05/T12、B-AC-06/07 |
| 导出预检：待复核未确认/确认样稿/缺图/恢复图/同名/开始后调序换图/取消/写入失败 | 拒绝无文件；样稿标记且待办不变；缺图整次阻止；同名不覆盖；快照不受后续改变；失败/取消不成功、不残留假成品；PDF页序/PNG数量可独立打开 | T05/T12、B-AC-07、N10 |
| 重启/异常: QUEUED/RUNNING/ARCHIVING/CANCELING/写回执失败；进程切换项目 | 不自动发 HTTP；不重复创建任务/候选/版本；项目隔离；恢复显示可核对 | T08/T11/T17、N03 |

Mock 服务必须可脚本控制且计数；核心 `FakeCoreAssetPort` 在 testFixture 实现版本记录/幂等/冲突注入供 B 独立验收。真实验收仅在组长授权下做 T16 最小测试，不能用真实付费穷举。性能/容量阈值（页数、像素、并发、耗时）须原型测量后写入测试基线，不在本稿拍数字。

### 6.4 建议编码顺序与交付检查（直接用于项目管理）

1. **骨架/端口/持久化**：Maven 工程、值对象/状态、port 接口、`AtomicFileWriter`、JSON 仓储、MockImageProvider/FakeCoreAssetPort；先写状态机/幂等/原子写单元测试，再写 UI。
2. **F06 P0 主链**：B01/B02→B03/B04→B07/B08→B12/B13/B14；先通过“配置→上下文→预览→提交→模拟返回2张→候选审核→核心回执→历史/清理/重启”整链。
3. **F07 P0 主链**：B09 草稿/暂存/保存→B10 页序/换图→B11 预检/PNG/PDF/快照；走通 T05/T12/T17，优先确保缺图/覆盖/快照/样稿规则。
4. **P1 增强**：B05 取消、B06 重试；与服务能力/前端确认一致后可裁剪但须组长记录并保留状态/记录结构。
5. **真实服务/核心联调**：先确认组长公共接口与凭据存储；适配器替换后跑同一测试；仅授权账号最小 T16；再做容量/性能测量。
6. **代码质量门槛**：无任何硬编码密钥/真实密钥入库；`mvn test` 全绿；状态机非法转移、幂等双击、核心回执丢失、缺图阻止、未知费用不填0、暂存恢复必须有自动化/可复验证据；UI 不阻塞，日志脱敏，公开方法/错误码注释清晰。

**最终联调前待组长确认的最小清单**：①核心接口/异常/幂等标识与回执查询；②凭据存储实现与平台；③项目级本地数据目录/草稿暂存机制；④页序归属（B 或核心）；⑤画布/边距/PDF尺寸/命名/样稿标识；⑥真实服务与授权测试；⑦全局线程/日志/UI 接入规范。未确认项已有默认建议且集中隔离在 `core/credential/preset` 适配处，不影响先按本文实现 F06/F07 逻辑与模拟验收。
