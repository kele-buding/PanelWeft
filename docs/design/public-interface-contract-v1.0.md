# PanelWeft 公共接口契约说明书 v1.1

**正式基线　2026 年 12 月 25 日**　适用于公共工程骨架、模块详细设计、并行开发和集成测试。组长维护跨模块契约，模块负责人维护所属实现和本模块测试。

| 修订 | 依据与效力 |
| --- | --- |
| v1.0 | 落实联合评审 R1～R9。按[正式 SRS v1.1](../../02-小组文档资料/01%20需求/PanelWeft_软件需求规格说明书.docx)、[概要设计 v1.0](../software-architecture-design-v1.0.md)和[公共接口需求清单确认版](../design-preparation/public-interface-requirements.md)确定签名与业务语义。A、B 报告按清单 §1 的提交快照追溯。 |
| v1.0 冻结前勘误 | 2026 年 12 月 23 日。补齐 C01～C09 的恢复、资源、版本、通知、备注、测试及编排约束。R1～R9 和服务边界不变，回归见 §11.4。 |
| v1.1 | 2026 年 12 月 25 日。依据 SRS v1.2、概要与清单 v1.1 修订 [PR #9](https://github.com/kele-buding/PanelWeft/pull/9) 执行口径。沿用 158 个公共类型与全部签名。A 串行消费 PI-07，B 限单图和 PNG，PI-02、23～24 按 §6.1 允许持久未决且已停稳的会话安全离开，PI-27 按 §6.2 拒绝新清理。app、A、B 与夹具须同步更新行为断言。 |

**如何使用**　组长先建第 1～3 节的共享类型和读取、回执、会话入口。A 从第 4 节接入原文和编辑保存，B 从第 6～7 节接入候选与页面。三方用第 10 节核对事务先后，用第 11 节构造失败分支。按 [PI 编号查方法](#12-需求追踪)可反查所有公共能力。

- [模块与约定](#1-模块与约定) · [结果与幂等](#2-结果与幂等) · [项目与读取](#3-项目与读取) · [保存与编辑](#4-保存与编辑)
- [依赖与计划](#5-依赖与计划) · [生成与联合操作](#6-生成与联合操作) · [页面与导出](#7-页面与导出)
- [运行与通知](#8-运行与通知) · [工作台](#9-工作台) · [联合时序](#10-联合时序) · [测试替身与验收](#11-测试替身与验收) · [验证与交接](#13-验证与交接)

## 1 模块与约定

### 1.1 交付边界

**15 个可注入的业务及平台入口**由 12 个基础服务、1 个联合用例、1 个平台端口和 1 个 B 侧接入端口组成。PI 描述验收能力。数据类型、UI 扩展、资源句柄、回调、装配内部端口与测试替身不另计为服务。沿用八个 Maven 模块。组长维护公共名称及兼容性，表中实现方承担行为和异常处理。

| 声明模块与包 | 入口 | 实现方 | 主要调用方 |
| --- | --- | --- | --- |
| `core-api` · `org.panelweft.api` | ProjectService | 组长，app 协调 Core 项目管理 | A、工作台 |
| 同上 | AssetQueryService、AssetCommandService、VersionService、StructureService、ResourceService、DraftService | 组长，core | A、B、核心视图按需注入，B 的正式写入限页面和联合用例 |
| 同上 | DependencyService、UpdatePlanService | 组长，core | 核心视图，A、B 查询或反馈 |
| 同上 | TaskManager、EventBus、CredentialStore | 组长，app | 各模块，凭据仅交 B 的配置与授权适配器 |
| 同上 | CandidateService、PlatformService | 组长，app 装配联合操作及平台能力 | B，平台路径能力也供工作台、A 使用 |
| `generation` · `org.panelweft.generation.api` | GenerationPort | B 维护并实现，组长审核 | app 的工作台与计划视图，B 自用 |
| `ui-common` · `org.panelweft.ui` | 第 9 节的注册和工作台契约 | 组长实现外壳，A、B 实现各自贡献 | app、asset-editor、generation |
| `core` · `org.panelweft.core.spi`，`generation` · `org.panelweft.generation.spi`，`persistence` · `org.panelweft.persistence` | 第 6 节的事务参与端口 | Core、B 各写所属记录，组长协调 | 仅装配和受限的项目写入执行环境 |
| `test-support` · `org.panelweft.testing` | 第 11 节的可控夹具 | 组长统筹，B 的模拟供应商归 B | 测试源集 |

`app` 的 `org.panelweft.app` 是装配入口。`asset-editor` 使用 `org.panelweft.editor`。依赖方向遵循概要 §3.1。`core-api` 只依赖 JDK 21，`ui-common` 另用 JavaFX 21。A、B 不依赖彼此或 Core 实现。服务按需要通过构造器注入，业务类不取全局服务表。工作台按定位信息打开 B，A 不持有 GenerationPort。Core 不访问 B 的仓库。仅组长在装配时能同时取得两侧内部端口。

**代码块约定**　首行注释给出 Maven 模块和包名。每个顶层 public 类型各存同名源文件。使用同包类型以及按需导入的 `java.util.*`、`java.time.*`、`java.util.concurrent.*`、`java.util.function.*`、`java.io.InputStream`、`java.io.IOException`、`java.nio.file.Path`。依赖公共模型的其他模块导入 `org.panelweft.api.*`。UI 另导入 `javafx.scene.Node`。各块共同组成声明集，构造检查、防御性复制和方法体留给编码阶段。第 12 节与方法旁的文字共同规定前置、结果、幂等和失败保证。

### 1.2 身份、可空性与线程

```java
// core-api | org.panelweft.api
public record ProjectId(UUID value) {}
public record SessionId(UUID value) {}
public record AssetId(UUID value) {}
public record VersionId(UUID value) {}
public record ResourceId(UUID value) {}
public record PreparationId(UUID value) {}
public record DraftId(UUID value) {}
public record OperationId(UUID value) {}
public record TaskId(UUID value) {}
public record CandidateId(UUID value) {}
public record Session(ProjectId project, SessionId id) {}
public record Ref(AssetId asset, VersionId version) {}
public record Query(Session session, UUID request) {}
public record Window(Query query, int offset, int limit, Long revision) {}
public record Batch<T>(Query query, List<T> items, Integer nextOffset, long revision) {}
public enum Unit { DONE }
```

- 标识一旦分配不可复用。UUID 由创建方随机生成，持久化和导出日志中的表示统一用带连字符的标准文本。正式资产、版本和资源身份由 Core 分配。生命周期由 Draft、CandidateView 和正式资产的 Summary / Detail 区分。正式登记后由 active 单独表达启停，历史和在用标记不受它替代。调用者在第一次暂存或确认前生成 DraftId、OperationId。B 分配 TaskId 与 CandidateId。任务表示一次用户意图，尝试在同一任务内从 1 连续编号，实际推理调用有独立身份。临时后台作业用 `UUID job`。问题、步骤、计划、事件、占用等独立 UUID 只在其字段语义内使用。
- Session 由工作台在成功打开时发布。原项目重开生成新 SessionId。所有项目内参数和嵌套引用必须属于此次项目，Ref 同时核对资产归属和版本归属。旧会话不可再写。重开时先核对资源保护、未决回执、原计划和未终结任务，再提示恢复草稿。持久身份和回执不绑定短期会话。切换时取消本地等待不等于远端取消。
- **默认必填、无隐式业务默认值。** 仅在字段表或相邻说明中指定的字段允许 null。方法参数同理。集合非空引用，允许零项时传空集合，元素不得为 null。构造时深复制为不可变快照，列表保序，集合去重。传输中不共享可变 UI 状态。临时流、作业控制、订阅和凭据为有生命周期的能力，须明确移交和释放。记录不得自动输出完整正文、密钥或供应商原报文。
- 使用 UTC `Instant`，展示时转换用户时区。次序、修订号和内部偏移从 0 开始，展示页码与尝试号从 1 开始。时间不作并发令牌。纯文本用严格 UTF-8，首个 BOM 仅作标记，保留段落和换行。名称先 `strip()`，空名拒绝，保存原大小写。名称比较用 `toLowerCase(Locale.ROOT)` 后作文字包含或完整相等，不把用户输入当正则。文件位置仅作授权入口，项目快照只保存资源身份。
- 耗时调用统一返回 `CompletionStage<Result<T>>`，不得在 FX 线程阻塞等待。I/O、解码和图遍历使用公共后台执行环境，写入走项目串行写入器。正常业务失败以 Result 完成。同步组装错误由调用边界捕获并脱敏。阶段异常结束、取消等待或连接中断不能证明命令未提交，按第 2 节核对。界面在投递和真正更新时复验会话、请求及视图有效性。
- **查询无业务写入。** 单值读取由调用方在 CompletionStage 回调中保留请求与所属会话，批量结果另回传 Query。Query.request 标识一轮查询。输入条件变更或刷新另发 UUID。第一页 offset 为 0、revision 为空，limit 为正且由验证后的配置提供。后页沿用条件、请求号和返回的 revision，使用 nextOffset，末页为 null。服务可缩小单批，需保证非末页推进。相关集合已变则返回 STALE_QUERY，调用者从头重读。同一结果集按规定主键及稳定身份排序。正常空页是 OK 加空列表，失败有错误，旧会话或过期请求直接丢弃，不清空新视图。

## 2 结果与幂等

### 2.1 四种结果

```java
// core-api | org.panelweft.api
public enum Status { OK, CHECK, FAILED, UNKNOWN }
public enum Code {
    SESSION_INVALID, FORBIDDEN, INVALID_ARGUMENT, STALE_QUERY, DUPLICATE_NAME,
    ASSET_MISSING, VERSION_MISSING, RESOURCE_UNREADABLE, RESOURCE_BUSY,
    VERSION_CONFLICT, STRUCTURE_CONFLICT, ILLEGAL_REFERENCE, REFERENCE_CYCLE,
    WAIT_CYCLE, OPERATION_MISMATCH, PENDING, CREDENTIAL_UNAVAILABLE,
    PROVIDER_UNAVAILABLE, PERSISTENCE_ERROR, CANCELLED, STATE_CONFLICT, INTERNAL
}
public record Change(Ref seen, Ref current) {}
public record Evidence(OperationId prior, UUID token) {}
public record Problem(Code code, String message, String location, UUID diagnostic,
                      List<Ref> matches, List<Change> differences,
                      List<Ref> cycle, List<UUID> waiting, Evidence evidence) {}
public record Result<T>(Status status, T value, Problem problem) {}
```

| 状态 | value / problem | 业务保证与允许动作 |
| --- | --- | --- |
| OK | 非空结果 / null | 返回已知结果。无数据的成功用 Unit.DONE。只读空列表正常。 |
| CHECK | null / 必填 | 尚未执行所请求的正式变更。展示重名、原稿与输入差异或结构冲突，保留本地输入。用户可以取消。 |
| FAILED | null / 必填 | 已确定本次请求未生效或读失败。仅在问题消除后尝试。已独立提交的其他文件或步骤不回滚。 |
| UNKNOWN | null / PENDING | 有副作用的操作缺少终态证据，含仍在处理或查询无记录。保留操作标识，只查原结果。禁止据此发起新写、创建候选或重新推理。 |

Problem.location 可空，非空时给出字段、资源、页格或步骤定位。diagnostic 是可交给维护者的脱敏关联号。matches 为同名项的当前版，differences 为用户所见与现行版本对，确实无法定位当前版本时 current 可空。cycle、waiting 分别为具体版本环和步骤等待环，含首尾重复节点。无对应证据时各列表传空。仅允许再次确认的重名或过期采纳返回 evidence，其余为 null。错误与日志均禁止明文凭据、认证头、带密钥地址、原始服务报文、完整正文和未脱敏堆栈。

| Code | 结果 | 调用方恢复规则 |
| --- | --- | --- |
| SESSION_INVALID、FORBIDDEN | FAILED | 丢弃旧会话响应，重新选择已授权项目。不可写保留输入，禁止绕过锁。 |
| INVALID_ARGUMENT、ASSET_MISSING、VERSION_MISSING | FAILED | 定位字段或具体身份，修正或重选，禁止自动换用当前版。 |
| STALE_QUERY | FAILED | 丢弃旧页，从首批重新获取。 |
| DUPLICATE_NAME | CHECK | 排除自身后发现同项目同类完整重名。展示对象和身份差异，允许确认继续。 |
| VERSION_CONFLICT、STRUCTURE_CONFLICT | CHECK | 返回现行版或指明需重读的结构。普通编辑保留本地，先查看、对照并重定基准。丢弃重载须另行确认，无自动合并。过期候选适用 §6。 |
| RESOURCE_UNREADABLE、RESOURCE_BUSY | FAILED | 定位损坏、无权或占用，修复或释放后再核对。禁止用缓存顶替。 |
| ILLEGAL_REFERENCE、REFERENCE_CYCLE、WAIT_CYCLE | FAILED | 修正归属、用途或路径，分别检查两个图，不执行非法变更。 |
| OPERATION_MISMATCH | FAILED | 不改原回执，停止复用同号异内容，先核对用户意图。 |
| PENDING | UNKNOWN | 查原操作或 B 的原任务。查不到继续保留，直到有确定证据。 |
| CREDENTIAL_UNAVAILABLE、PROVIDER_UNAVAILABLE | FAILED | 仅用于确认未发出或已明确失败。重配或按授权重试，已发出但受理不明用 PENDING。 |
| PERSISTENCE_ERROR、INTERNAL | FAILED | 确定回滚才报写失败，结果不确定用 PENDING。保留最后可靠状态与诊断号。 |
| CANCELLED、STATE_CONFLICT | FAILED | 已安全取消或当前状态不允许执行（含首版新清理意图）。读最新状态。先完成则返回实际结果，不报取消成功。 |

### 2.2 写入与回执

```java
// core-api | org.panelweft.api
public enum Action {
    CREATE_PROJECT, IMPORT_IMAGE, SAVE_ASSET, SAVE_NOVEL, SAVE_SHOTS, ORDER_PAGES,
    SAVE_PAGE, REPLACE_SLOTS, SWITCH_VERSION, RESTORE_VERSION, SET_ACTIVE,
    CORRECT, REVIEW, RECHECK, CREATE_PLAN, FEEDBACK, RETAIN, ADOPT, CLEAN
}
public record OpKey(ProjectId project, Action action, OperationId id) {}
public record DraftMark(DraftId draft, long sequence) {}
public record Write(Session session, OperationId id, Evidence confirmed,
                    DraftMark submitted, UUID step) {}
public record Binding(DraftId local, Ref saved, long versionNumber) {}
public record Receipt(OpKey key, Instant recorded, List<Binding> versions,
                      Long structureRevision, List<UUID> objects, int affected,
                      boolean changed, UUID diagnostic) {}
public record Lookup(OpKey key, Result<Receipt> outcome) {}
```

| 字段 | Java 类型 | 必填 | 含义与约束 |
| --- | --- | --- | --- |
| Write.session、id | Session、OperationId | 是 | 绑定项目和本次确认。动作由方法唯一确定，不接受调用方改写动作种类。 |
| confirmed | Evidence | 否 | 新确认携带前一次 CHECK 的 prior 与不透明 token。Core 核对同一项目、动作、目标、提交内容及已看到的全部差异。 |
| submitted | DraftMark | 否 | 从编辑器提交时必填，新资产及新页面也必须有稳定 DraftId 和冻结次序。无需先成功暂存。 |
| step | UUID | 否 | 计划内提交必须关联确切步骤并复验前置条件。其他写入不得擅自推进计划。 |
| Receipt.key、recorded | OpKey、Instant | 是 | 唯一键和项目事务生效时点。同次重放返回原值。 |
| versions | List<Binding> | 是 | 本次正式结果，主稿在首，后跟发生变化的成员。未走草稿的 local 可空。Binding.versionNumber 必填，固定对应 saved 的正式编号。仅调页序或只移动分镜不建内容版。调章序会新建原文组合版。 |
| structureRevision | Long | 否 | 结构提交返回新修订，原文结构以返回的原文版本为准。 |
| objects | List<UUID> | 是 | 按动作返回项目、问题、计划、步骤或候选等身份。ADOPT 返回候选，CREATE_PLAN 返回计划，FEEDBACK 返回步骤。 |
| affected、changed、diagnostic | int、boolean、UUID | 是 | 待复核成稿去重数、本次是否实际变更、诊断标识。相同内容无需新版本时返回既有引用和 false。 |

1. **先核对再执行。** 在同项目、同动作下以 OperationId 判重。用确定顺序记录业务参数摘要、原稿和结构依据、资源身份、内容校验值和本次 PreparationId（适用时）、引用位置、步骤及确认依据。会话代次、网络等待时间、临时流地址不属于意图。先验证当前访问权，再读原记录，最后检查新的写入前提。成功重放不因原稿已变而误报冲突。同键异内容或确认依据不同返回 OPERATION_MISMATCH。
2. **确认需有依据。** 重名、版本差异或其他用户选择改变时创建新 OperationId。重名、过期采纳用 Evidence 指回已展示的请求及版本集合，再次变化须重新 CHECK。普通版本与结构冲突不能靠确认令牌强制覆盖。一个请求同时涉及多项重名、过期目标和输入时，Evidence 绑定全部展示依据。首次请求按原目标及输入提出，重新确认只可把观察值更新到 token 指明的现行值，原始生成依据及其他内容不变。明确失败后重新确认也用新号。同次双击使用原号，正在处理返回 PENDING，已有确定结果原样返回。
3. **落盘与核对。** 正式结果与成功 Receipt 原子提交，长期保存 OpKey、请求核对依据、终态、回执或脱敏问题、时间及诊断。CHECK 和确定回滚的 FAILED 在释放该键前用短事务登记，均无正式成果。终态登记失败或提交不明保持 UNKNOWN。`receipt` 和 `creation` 只读返回 `Result<Lookup>`。外层表示查询本身，外层 OK 才能读取内层原操作 outcome。普通查询无记录为外层 OK、内层 UNKNOWN/PENDING。外层 FAILED 也不得改变原结论或触发重提。
4. **边界。** 新建项目的初始定位见 §3。B 的外发确认由 B 持久化 OperationId 与任务关联，并按任务核对，不能从本地回执推断外部恰好执行一次。自动暂存、资源使用、只读查询、UI 操作、运行期调度、平台设置与导出文件不创建项目正式回执。批量导入每个文件独立确认和核对。

### 2.3 跨重启核对

1. **先记身份。** 受理入口在任何业务写入之前，独立持久登记 OpKey、§2.2 的请求摘要、关联对象、准备占用、时间、处理阶段和待交付标志。登记失败不执行业务，登记结果不明先核对。索引不存正文、原图和凭据。写入器按键串行，只有首次取得执行权的一方可推进。索引、已受理、终态未交付均可发现，前两者对外报 UNKNOWN。索引自身不代表业务已提交。
2. **找回操作。** app 启动时对创建目录、项目独占重开时对项目内操作分别协调恢复。工作台通过 §3.1 的同一 `pending` 入口读取未交付项，以返回的键查询原结果并定位编辑器、批次项、页面或候选。A、B 不另存恢复清单。B 的任务关联指向同一键。恢复前禁止对未决意图重发，不能用新号绕过。
3. **只凭证据终结。** 成功回执或既有确定结论优先，修复滞后的索引。否则仅当旧执行环境已停止、无旧事务或在途写者、已独占且数据库恢复完整可信、业务和成功回执原子性可证、事务及业务记录交叉核实未提交，且文件发布或隔离已安全核清时，协调器才持久化 FAILED/PERSISTENCE_ERROR（未提交），解除该意图的阻塞。重新确认用新号。证据不足、只读无权核实或登记失败保持 UNKNOWN 并保留占用，下次独占恢复重查。禁止用超时或一次查空判失败。
4. **交付与外发。** 终态展示并落实到对应业务对象后再确认交付。中途再退出仍能找回未交付项。原键和终态长期可核对。只对本地 Action 作上述判定。已发出的 AI 请求仅按 B 的原任务、尝试和供应商证据核对，无法判明保持未知，绝不借本地回滚或重开自动推理。

## 3 项目与读取

### 3.1 项目会话

```java
// core-api | org.panelweft.api
public record ProjectInfo(ProjectId id, String name, String description, Path directory,
                          boolean readable, boolean writable) {}
public record CreateProject(ProjectId id, OperationId operation, Path directory,
                            String name, String description) {}
public record Context(Session session, ProjectInfo project) {}
public record PendingOperation(OpKey key, DraftMark submitted, AssetId asset, UUID batch,
                               ResourceId resource, CandidateId candidate, UUID subject,
                               Path directory, Status status, Instant recorded) {}
public interface ProjectService {
    CompletionStage<Result<List<ProjectInfo>>> recent();
    CompletionStage<Result<ProjectInfo>> create(CreateProject request);
    CompletionStage<Result<List<PendingOperation>>> pending(Optional<Session> scope);
    CompletionStage<Result<Lookup>> creation(OpKey key);
    CompletionStage<Result<Unit>> acknowledge(Optional<Session> scope, OpKey key, Status seen);
    CompletionStage<Result<Context>> open(Session previous, ProjectId target, Path directory);
    CompletionStage<Result<Optional<Context>>> current();
    CompletionStage<Result<Unit>> close(Session expected);
}
```

| 字段 | Java 类型 | 必填 | 含义与约束 |
| --- | --- | --- | --- |
| CreateProject.id、operation | ProjectId、OperationId | 是 | 创建向导在首次确认时生成，空项目尚无 Session。失败不得占用已有项目身份。 |
| directory、name、description | Path、String、String | 是、是、否 | 授权目录、规范化非空名、简介。项目可同名，目录不得覆盖其他项目。 |
| Context.session | Session | 是 | 只在交接成功后发布。session.project 必须等于 project.id。 |
| Context.project | ProjectInfo | 是 | 权限为读取时观察值，写前再验。最近项目只作定位，不能提供资产身份。 |
| PendingOperation.key、status、recorded | OpKey、Status、Instant | 是 | 键含项目、动作及原操作号。登记时间固定，status 为最近可靠状态，终态仍须按键读详情。 |
| submitted、asset | DraftMark、AssetId | 按对象 | 编辑保存含草稿与次序，新建无正式身份也凭该标记定位。已有资产、页面保存及换图带目标身份。 |
| batch、resource、candidate、subject | UUID、ResourceId、CandidateId、UUID | 按动作 | 图片逐项带批号、资源并以操作号区分同图。候选登记、采纳及清理带候选号，采纳另以 subject 定位任务。其余问题、结构、计划等用 subject 指对象或项目 UUID。无关字段为空。 |
| directory | Path | 仅 CREATE_PROJECT | 创建前持久化的授权目录，配合预分配的项目及操作号定位。 |

- `recent` 按最近打开时间倒序、项目标识升序返回摘要。`current` 未打开时返回 Optional.empty。`create` 只初始化项目，不激活。CREATE_PROJECT 回执和初始数据共同提交，成功才列入可选项目。未知用 `creation` 在原目录只读核对项目身份和原操作，成功后用 recent/open 继续。不能因查不到而重建。
- `pending` 按登记时间及操作号升序返回未交付记录，传活动 Session 仅查本项目，Optional.empty 仅查本机当前用户的初始化索引。`creation` 只接受 CREATE_PROJECT，按该键的长期定位核对，无需重填表单。`acknowledge` 适用于正常返回和恢复交付，在同一作用域复验持久结论与 seen 一致且非 UNKNOWN 后仅清待交付标记，重复同值成功，未终结或不符报 STATE_CONFLICT。交付失败下次仍可查，不改变回执。
- 初始化由 app 在目标目录外先持久记录定位和摘要，再独占初始化，初始数据及成功回执同事务。启动时先恢复该索引与已授权目标，核实项目身份。即使数据库尚未创建，也仅在独占、旧执行已停止且初始化阶段记录和现场能证明未进入提交时登记未提交。无权限、目录消失、身份不符或库状态不可信均保留 UNKNOWN，不覆盖目录。
- `open` 首次打开时 previous 可空。target 仅在首次从目录发现项目时可空，否则必须与实际项目匹配。`close` 必须匹配活动会话。工作台串行处理交接，重复打开当前项目直接激活，并发切换拒绝。预检不公开第二个会话。冻结新作业后保留离开保存、取消与核对，处理所有标签和 B 在途任务，按 §6.1 核准离开且原会话本地停稳才准备目标。目标打开失败恢复旧上下文与未放弃的修改，不抢占、不静默降级。关闭成功注销订阅并最后释放锁。见 §9、§10.10。

### 3.2 版本、内容与查询

```java
// core-api | org.panelweft.api
public enum Kind { NOVEL, CHAPTER, CHARACTER, SCENE, PROP, SCRIPT, SHOT, IMAGE, FRAME, PAGE }
public enum Origin { MANUAL, IMPORTED, GENERATED }
public enum Access { AVAILABLE, MISSING, DENIED, CORRUPT, UNCHECKED }
public enum Purpose { MANAGE, SELECT, TRACE, GENERATE, LAYOUT }
public record Ability(boolean readable, boolean writable, boolean selectable) {}
public record Filter(Kind kind, String fragment, Purpose purpose, boolean includeDisabled) {}
public record Summary(AssetId id, Kind kind, String name, boolean active, Ref current,
                      long currentVersionNumber, long versionCount, Access content,
                      Ability ability, Set<IssueKind> problems) {}
public record VersionInfo(Ref ref, long versionNumber, Ref current, long currentVersionNumber,
                          boolean inUse, Origin origin, Instant saved, String sourceNote,
                          String changeNote, Ref restoredFrom, Access content, Ability ability) {}
public enum Use { SOURCE, SCRIPT, CHARACTER, SCENE, PROP, REFERENCE_IMAGE, MATERIAL, PANEL }
public record Link(Ref input, Use use, String position, String note,
                   Ref sourceNovel, Integer chapterIndex) {}
public sealed interface Content permits TextContent, ImageContent, NovelContent, PageLayout {}
public record TextContent(String text, String action, String dialogue) implements Content {}
public record ImageContent(ResourceId resource) implements Content {}
public record ChapterEntry(Ref chapter, String title) {}
public record NovelContent(String source, List<ChapterEntry> chapters) implements Content {}
public record Correction(Instant time, String reason, List<Link> before, List<Link> after) {}
public record Detail(VersionInfo info, Kind kind, String name, Content content,
                     List<Link> original, List<Link> effective, List<Correction> corrections,
                     GenerationSource generation, long linkRevision) {}
public interface AssetQueryService {
    CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter);
    CompletionStage<Result<Summary>> summary(Query query, AssetId asset);
    CompletionStage<Result<Detail>> detail(Query query, Ref exact);
    CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose);
    CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| Window.query、offset、limit、revision | Query、int、int、Long | 前三项是 | Query 绑定项目、会话与请求。首批无 revision，后批使用对应批次修订。 |
| Filter.kind、fragment | Kind、String | 否 | 空类型表示全部，空或纯空白片段取消名称过滤。 |
| purpose、includeDisabled | Purpose、boolean | 是 | 默认入口传 MANAGE、false。管理可显式查看停用项，默认选材不列停用项，TRACE 保留历史定位。 |
| Summary.current、VersionInfo.ref | Ref | 是 | current 与 ref 相等表示当前版。inUse 单独标明在用状态。历史版也能在用。 |
| Summary.currentVersionNumber、versionCount | long、long | 是 | 同一读取快照内当前版号、该资产全部正式版本总数，均为正，独立于筛选与分页。 |
| VersionInfo.versionNumber、currentVersionNumber | long、long | 是 | 本版和当前版的正式编号，分别对应 ref 和 current。 |
| origin、sourceNote、changeNote、restoredFrom | Origin、String、String、Ref | 仅 origin 必填 | 自动来源、可选来源备注、可选本次变更说明、仅另存恢复时记录的来源版。 |
| active、content、ability、problems | boolean、Access、Ability、Set<IssueKind> | 是 | 启停、内容可达性、当前用途下的三项能力与并存问题彼此独立。资源另有 Access。问题处理进度见 §5。 |
| Link.input、use、position | Ref、Use、String | 是 | 依赖方指向实际具体输入。位置在成稿版本内稳定，用途与位置能区分重复用图。补充说明 note 可空。 |
| sourceNovel、chapterIndex | Ref、Integer | 成对可空 | 单章出处必须提供所属原文版本和当时序位，input 是章版。整书出处的 input 是原文版。组织关系不再算制作引用。 |
| Detail.original、effective、corrections | List<Link>、List<Link>、List<Correction> | 是 | 原始快照、核实后引用及更正链。linkRevision 单调递增，更正不能改写原稿。 |
| Detail.content、generation | Content、GenerationSource | 前者是 | 生成稿才有真实生成依据。两种备注均不能代替依据。 |

`search` 按规范化名称比较键升序、AssetId 升序分批，只给摘要。`summary` 可取当前版定位，随后 `detail` 只读指定版。Ability 在摘要按本次目的计算，未传目的的单项读取按管理用途。不可用原因由启停、Access 和项目权限共同说明，不能只显示“不可选”。`versions` 按 versionNumber 降序、VersionId 升序返回版次及用途可用性，允许合法历史版本。历史缺图仍可读元数据，读取图像时报 RESOURCE_UNREADABLE。无权、资产缺失、指定版本缺失分别报告。`freezeExport` 的一贯读取与释放规则见 §7。

**正式编号。** VersionId 是全局身份，Ref 仍用于查询和依赖。每项资产的首个正式版本为 1，此后在创建版本的同一写事务中按该资产历史最大编号加一，约束资产与编号组合唯一。草稿、回滚、无变化、重放、纯切换以及仅调分镜或页序不分号。调章序仅给原文组合新版分号，未改章节沿用原版。另存恢复取新号。不得按当前版加一、以时间或行号代替、因排序或切换重编号。正式保存按 Binding 展示本次结果，再用 summary 读最新当前号和总数，不把旧回执当成当前指向。

设定描述、章节正文、脚本剧情和分镜画面描述都用 TextContent.text。action、dialogue 用于脚本与分镜，其他类型传空字符串。脚本剧情、动作、对白至少一项非空。空白分镜显示待补充。图片素材和画格用 ImageContent。NovelContent.source 保留首版确认的完整导入文本，后续校对通过有序章版回读。历史原文版自带当时章序。显示名称取该版本的 name，不用当前名覆盖。PageLayout 见 §7。

### 3.3 资源访问

```java
// core-api | org.panelweft.api
public enum Media { PNG, JPEG }
public enum ReadUse { THUMBNAIL, PREVIEW, ORIGINAL, EXPORT }
public record ImageInfo(ResourceId id, Media format, int width, int height,
                        Access access) {}
public record PreparedImage(PreparationId preparation, ImageInfo image, boolean extensionMismatch) {}
public record ReadImage(ResourceId id, ReadUse use, Integer width, Integer height,
                        UUID exportLease) {}
public interface ImageHandle extends AutoCloseable {
    ImageInfo info();
    InputStream stream() throws IOException;
    void close();
}
public interface ResourceService {
    CompletionStage<Result<PreparedImage>> prepare(Session session, Path authorizedFile);
    CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id);
    CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request);
    CompletionStage<Result<Unit>> release(Session session, PreparationId preparation);
    CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| ImageInfo.id、format | ResourceId、Media | 是 | Core 分配稳定身份。格式来自实际解码。扩展名不符仍按真实格式，提示用户后才能登记。 |
| PreparedImage.preparation、image、extensionMismatch | PreparationId、ImageInfo、boolean | 是 | 本次独立准备凭据、稳定资源信息与本次文件名的差异标记。不同文件名可指向同一原图。 |
| width、height、access | int、int、Access | 是 | 原图像素为正。已登记但丢失时保留最后已知尺寸和不可访问原因。 |
| ReadImage.width、height | Integer | 仅缩略图 | 正数上界，等比缩放。按资源身份及两个目标尺寸区分缓存。 |
| ReadImage.exportLease | UUID | 仅导出 | 关联本次固定输入的占用，必须覆盖该资源，禁止跨会话使用。 |

- **准备。** `prepare` 检查授权实际路径、格式、完整解码与空间，拒绝越界、伪装和坏图。项目内以 SHA-256 查重，核实原件可读且内容一致才复用原件和 ResourceId，每次成功另发唯一 PreparationId。Core 在返回前持久绑定项目、会话、准备凭据、资源和状态。ResourceId 仅标识资源，不能单独用来转移或解除占用。准备结果未送达按残留处理。
- **确认或取消。** 收到命令先查原键，再核对本次准备的所有者、图像和可用性。`importImage`、手修 `save`、`retain` 将指定准备分别转为正式版或候选引用，与业务和回执原子提交。只有该准备被消费。手修无有效变化时随原版回执结清本次准备，不追加正式引用。原键重放不重复消费，新键冒用已消费或已释放凭据报 STATE_CONFLICT。CHECK、确定回滚保留可用准备供确认或取消。UNKNOWN 或正在提交时锁定原占用，释放报 RESOURCE_BUSY。`release` 只放弃本会话指定准备，合法重复释放及消费后释放均返回 DONE，跨会话拒绝，不触及其他引用。
- **读取。** `inspect` 只读返回元数据及可访问状态，并安排原件核对。调用方在流外解码发现异常时按资源号调用 inspect 报告，即使元数据未变也触发 §5.2 的独立复验。`acquire` 验权并独立占用后返回单次 ImageHandle。用 try-with-resources 关闭流和句柄，异常同样释放本次读取，重复关闭安全，关闭后不可读。导出另持有整组 lease，所有单图句柄关闭后调用 `releaseExport` 幂等释放该组。原件不可读时按 §5.2 报告事实，缓存不证明可用。
- **回收。** 项目写入器按物理文件复验所有准备、未决操作、正式及历史版、草稿、候选、读取与导出占用，任何一项仍需原件都不得删。重开先核对旧执行环境、操作回执与隔离记录，重建长期保护，保留未决项。只回收已证实无主的准备及已停稳的读占用，旧凭据不跨会话复用。无引用残件经复验才清理。

## 4 保存与编辑

### 4.1 正式稿与导入

```java
// core-api | org.panelweft.api
public sealed interface Edit permits AssetEdit, NovelEdit, ShotOrder, PageOrder, PageEdit, Swap {}
public record AssetEdit(Kind kind, Ref base, Long baseLinkRevision, String name, Content content,
                        List<Link> inputs, PreparationId preparation,
                        String sourceNote, String changeNote) implements Edit {}
public record ImportImage(UUID batch, Kind kind, ResourceId ready, PreparationId preparation,
                          String name, String sourceNote, String changeNote, boolean formatSeen) {}
public interface AssetCommandService {
    CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit);
    CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image);
    CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page);
    CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change);
    CompletionStage<Result<Lookup>> receipt(Query query, OpKey original);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| AssetEdit.kind、name | Kind、String | 是 | 名称按 §1 处理。角色、场景、道具各自类型固定，改类型须新建。 |
| base、baseLinkRevision | Ref、Long | 追加必填 | 同时核对编辑起始正式稿与 Detail.linkRevision。编辑期间更正了引用即便未增版也须 CHECK。为空才可新建。手修追加固定为 FRAME 且必须提供。 |
| content、inputs | Content、List<Link> | 是 | 只接受与类型匹配的内容和完整目标引用集合。无已知依据可空列表，外部手修可主动登记实际使用的 V2。 |
| AssetEdit.preparation | PreparationId | 条件 | 外部手修提交新原图必填，须对应 ImageContent.resource。已由同一草稿保护时见 §4.3，非手修为空。 |
| sourceNote、changeNote | String、String | 否 | 各自选填，空白视为空。前者说明内容来历，后者仅说明本次变更。 |
| ImportImage.batch、kind | UUID、Kind | 是 | 一批一个身份，创建类型统一为 IMAGE 或 FRAME。B 的生成候选无权走此入口。 |
| ready、preparation、name、formatSeen | ResourceId、PreparationId、String、boolean | 是 | 每张有独立名称、准备凭据及两项可选备注。实际格式与扩展名不符须先展示并传 true。 |

自动 Origin 由 Core 依据路径决定，普通手工编辑为 MANUAL，原文首导、图片导入与外部手修为 IMPORTED，候选采纳为 GENERATED。分别存储来源、来源备注与变更说明。原文首导的两项备注随本批新章，后续随本次新建的原文及章版保存。页面、换图和采纳亦各自选填。恢复另存保留来源及来源备注，记录 restoredFrom，不复制旧变更说明。仅改备注不触发建版。Link.note 仅注释该引用位置。

- `save` 对应 SAVE_ASSET。接收设定、脚本、已编排的分镜正文，或 A 的既有画格手修。手修先按 §3.3 准备并提示文件差异，再独立确认一个目标和原稿。设定只关联已登记的可用参考图版，解除不删共用图。脚本出处可不选，每个分镜可用一条 Use.SCRIPT 关联一个具体脚本版，也可不关联。Core 校验引用、当前基准与重名，普通新建、手修分别记录手动和外部来源。有效内容、名称、引用或位置未变不重复建版。拒绝用通用入口直接写原文章节、编排、生成稿和页面。
- `importImage` 对应 IMPORT_IMAGE。P0 允许一次多选。A 固定一批的目标类型，在后台按选择顺序复用单文件流程，逐项检查解码预算、prepare、确认与提交，每项独立 OperationId 和回执。Core 首项登记批次类型，拒绝同批混用。逐项显示进度与结果，成功、失败、待核对、未开始合计等于选择数。重名逐项确认，单项失败不阻断其余正常项，未知只查原键并保留占用。取消仅阻止未启动项，已启动项正常收尾，不撤销成功项，手修不混入新建批次。原图发布早于元数据提交，失败保留输入和已登记成果，未关联文件待核对后回收。
- `savePage` 与 `replaceSlots` 见 §7。`receipt` 对全部项目内 Action 只读校验原键，按 §2 区分读取与原操作的结论。重放时禁止先按新现状再验旧稿导致重复增版。生成任务的外部受理状态走 §6。

### 4.2 原文与结构

```java
// core-api | org.panelweft.api
public record Span(int start, int end) {}
public record ChapterEdit(DraftId local, Ref base, String title, String body, Span original) {}
public record NovelEdit(Ref base, String name, String source, List<ChapterEdit> chapters,
                        Set<AssetId> removed, String sourceNote, String changeNote) implements Edit {}
public enum OrderKind { SHOTS, PAGES }
public record Order(OrderKind kind, long revision, List<AssetId> members) {}
public record ShotMember(DraftId local, Ref base, Ref copiedFrom, AssetEdit edit) {}
public record Removal(AssetId asset, long usageRevision) {}
public record ShotOrder(long revision, List<ShotMember> members, List<Removal> removed,
                        Ref filterScript) implements Edit {}
public record PageOrder(long revision, List<AssetId> members) implements Edit {}
public interface StructureService {
    CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref novel);
    CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit);
    CompletionStage<Result<Order>> order(Query query, OrderKind kind);
    CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order);
    CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| NovelEdit.base、source | Ref、String | 二选一 | 首次导入 base 为空，source 是去 BOM 的非空完整 TXT。后续 base 为原文具体版，source 留空，依该版修订各章，保留导入源文。 |
| name、chapters、removed、sourceNote、changeNote | String、List<ChapterEdit>、Set<AssetId>、String、String | 仅两项备注可空 | 全部目标章序。旧成员缺项必须在已确认移除集合中。首次至少一章。 |
| ChapterEdit.local、base | DraftId、Ref | local 是 | 新章无 base，以本地稳定身份区分。已有章按章版身份校验归属，同一成员只出现一次。 |
| title、body、original | String、String、Span | 仅首导必有 Span | 标题去首尾空白非空。正文可为空串。首导区间是去 BOM 后源文的 UTF-16 下标，左闭右开，不能切断代理对或 CRLF。 |
| ShotMember.local、base、copiedFrom、edit | DraftId、Ref、Ref、AssetEdit | local 是 | 已有项带 base，不改内容可不带 edit。带 edit 时两个 base 须一致。新项无 base，必须有 SHOT 内容。P1 副本可指明原分镜版，复制的是具体内容与引用，复制来源不自动算制作引用。 |
| ShotOrder / PageOrder.revision、members | long、有序成员列表 | 是 | 使用 order 返回的对应结构修订，列表按预期最终顺序完整提交，拒绝重复、缺员和跨项目成员。 |
| ShotOrder.filterScript | Ref | 仅服务层筛选调序必填 | 按脚本的确切版本筛选，removed 必须为空，members 仍是完整项目序列。 |

**导入路径 PI-07、PI-10。** A 先读取可取消的非空 UTF-8 TXT，严格解码并给出进度。BOM 只在文件开头作为编码标记去除。P0 整篇单章名默认为“第一章”，可改名。P1 仅在 A 内按离线文本规则和正则表达式逐行识别独立标题，如“第一章”“第十二章 初遇”“第123章”“第十二回”“序章”“楔子”“尾声”“Chapter 01”。预览候选标题、正文和边界，允许调整或改回整篇，不能按句中“第三章”拆分。未识别或规则失败回到单章，解码失败则停止。确认前不调用保存。

A 用原始区间落实无损分段。原有标题行保留在 source 中，识别为标题的行可在展示正文中分离。首标题前文字连同换行进入首章正文或用户明确划分的序言，无法归属的文字保留在相邻已确认区段。区间从 0 连续覆盖到 source.length()，不重叠、无遗漏，允许调整标题而不改源文。Core 只验证覆盖、结构与归属，不执行识别。未增加分章服务、AI 请求、多级卷章或通用拆并工具。

- `chapters` 根据指定原文版返回章身份、具体版和当时标题，正文按章版调用 detail。`saveNovel` 对应 SAVE_NOVEL。首版把原文、所有章节首版、组合顺序和回执一次提交。修订时先校验整书起始版和各章依据，改章另建版，原文以完整有序章版组合形成新快照。仅调序复用章版。移除只退出新编排。整书或任一章冲突整单拒绝，保留本地完整调整，不把脚本写回原文。
- `order` 读取项目独立的分镜或页面顺序。`saveShots` 对应 SAVE_SHOTS。首建、调序、P1 复制或移除使用稳定成员身份和完整列表。复制时副本可独立编辑。移除前用 PI-18 查各版引用方并向用户确认，查询失败即停止。移除集合逐项以 Usage.revision 填入 Removal.usageRevision，写前复验实际位置与修订，变化则重新核对。原分镜历史、下游和必要资源保留。新稿经 Core 分配正式标识，Binding 关联本地稿，重排后连续显示序位，与版本编号无关。
- `order(query, OrderKind.SHOTS)` 只返回全项目唯一有序列表。A 按各分镜当前版的核实脚本引用筛选，禁止另存脚本顺序。A 首版仅全序调序，filterScript 留空，按脚本查看只读。Core 保留筛选调序校验（K12），仅在命中槽位内置换，其他位置逐项不动。Order.kind 为 SHOTS 时，Order.revision 保护完整编排及脚本筛选依据。成员、次序、当前分镜版或核实的脚本归属变化（含不增版的 correct）都在提交时推进该值。A 在读取筛选所需详情前后核对同一修订，收到 ORDER_CHANGED、CURRENT_CHANGED 或 LINKS_CHANGED 后重读。A 按原 revision 提交完整 ShotOrder，已有项均带 base，不夹带内容修改、复制、增删。筛选参数非空时，Core 按该脚本版复验成员基准、命中集合和所有未选槽位。成员、顺序或筛选归属已变返回 STRUCTURE_CONFLICT，整单不写。
- `reorderPages` 对应 ORDER_PAGES，保持成员集合，只更新顺序及修订，不更新页面或用图。结构依据不符均返回 STRUCTURE_CONFLICT，保留本地次序。原文的结构版本是整个原文快照，不能复用独立页序号。

### 4.3 草稿与保存基准

```java
// core-api | org.panelweft.api
public record DraftHead(DraftId id, long sequence, Kind kind, Ref base, Instant savedAt) {}
public record Draft(DraftHead head, Edit edit) {}
public interface DraftService {
    CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset);
    CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id);
    CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit);
    CompletionStage<Result<Unit>> discard(Session session, DraftMark through);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| DraftMark.draft、sequence | DraftId、long | 是 | 每个新编辑对象有独立稳定标识。每次编辑、撤销、重做均递增，不能用名称或时间代替。 |
| DraftHead.base、kind | Ref、Kind | kind 是 | 已有资产标明基准，首次新稿无资产和版本。仅调序时 base 可空，kind 为 SHOT 或 PAGE，依据在结构编辑内。 |
| Draft.edit | Edit | 是 | 完整的不可变编辑快照，含尚不完整的内容、次序、引用或版式。不是正式 Detail。暂存不执行正式非空与完稿检查，仍校验项目和资源权限。 |

`put` 对手修图验证本次准备或同草稿已有保护，在暂存提交时按草稿和次序建立独立资源引用。落盘的 AssetEdit 保留 ImageContent.resource，preparation 清空，暂存不消耗正式保存所需的准备。调用者可在确认暂存后释放自身准备，后续用草稿保护时清空 preparation。正式保存无准备时必须以 Write.submitted 验证同一草稿、已保护次序与图像，先建立正式保护再清已覆盖草稿。覆盖、放弃或迟到写入都不得解除较新次序及在途提交的保护。

章节与原文共用 NovelEdit 的组合暂存，章内以 ChapterEdit.local 定位。分镜正文可单独暂存，编排变更用 ShotOrder。页面正文、换图预览和调序分别用 PageEdit、Swap 和 PageOrder。`list` 不指定 asset 时含未建稿，按 savedAt 倒序、DraftId 升序。`read` 空值表示无可恢复稿，读失败须保留当前输入。恢复前比对基准，恢复后标记未保存。`put` 保留最新成功完整稿，同次同内容返回已存结果，同次异内容或低于已处理次序拒绝。`discard` 只在用户明确放弃后处理 through 及以前次序，重复成功。暂存与放弃不产生正式版本、正式影响或长期操作回执。

正式保存必须在同一提交内推进该 DraftId 的已处理次序、清除已覆盖稿并更新关联。保存 8 时已有 9 暂存，保留 9 内容，改绑新资产和新版。若 9 仍在内存，收到 8 的回执后由编辑器绑定新基准再暂存。已在途的 9 仅在可证明基于同一稿的第 8 次提交时改绑，否则报冲突并保留输入。对嵌套新章和新分镜按 Binding.local 逐项改绑，已保存的首次导入切换为编辑已有原文，更新引用和结构基准。若第 9 次已移除第 8 次新建成员，按已存成员处理移除。丢回执先查原操作，禁止凭提交动作清草稿。持久保留已处理次序下界，拒绝晚到的 8 及更早请求复活旧稿。放弃整个会话后新建另一 DraftId。

A13 的 P1 会话撤销支持文本字段、章序和分镜调序、引用选择，以及未提交章节或分镜的增删、复制。保存后撤销只产生较新编辑序号的草稿。新编辑截断重做，关闭会话不持久化操作栈。禁止经撤销回滚正式版本、停用、归档或导出。

## 5 依赖与计划

### 5.1 版本与历史保护

```java
// core-api | org.panelweft.api
public record HistoryEntry(Instant time, Action action, Ref before, Long beforeNumber,
                           Ref after, long afterNumber, String sourceNote, String changeNote) {}
public record Diff(Detail left, Detail right, List<Link> removed, List<Link> added) {}
public interface VersionService {
    CompletionStage<Result<Batch<HistoryEntry>>> history(Window window, AssetId asset);
    CompletionStage<Result<Diff>> compare(Query query, Ref left, Ref right);
    CompletionStage<Result<Receipt>> switchTo(Write write, Ref current, Ref target);
    CompletionStage<Result<Receipt>> restore(Write write, Ref current, Ref source, long linkRevision);
    CompletionStage<Result<Receipt>> setActive(Write write, Ref current, boolean expected,
                                               boolean active, long usageRevision);
}
```

- `history` 按提交次序倒序给出采用、切换、恢复、启停和更正记录。首建 before 与 beforeNumber 同为空，其余成对必填。after 和 afterNumber 指操作后当前版。两项备注均可空，建版时取该版本快照，非建版动作不冒用旧变更说明。`compare` 仅比较同资产两版，两侧 Detail.info 分别给出正式编号和备注，按左到右列出核实引用增删，同位置一删一增表示换版。图片通过 PI-05 并排显示。
- `switchTo` 对应 SWITCH_VERSION，仅移动指向并记历史。`restore` 对应 RESTORE_VERSION，复验用户核对的引用修订，按核实后的依据另存并注明来源。旧页不随之改变。必要内容不可读或当前版已变均停止。原文恢复保持组合快照与章版关系。
- `setActive` 对应 SET_ACTIVE。停用前查询所有使用者，传预期启停值、目标值与使用明细修订。变化则重新核对。启停实际变化独立通知 ASSET_STATE_CHANGED（§8.3）。启停、切换、恢复均重查受影响的在用成果。禁止物理删除被引版本及其资源，首期不公开版本删除方法。T13 由使用者查询、拒绝删除入口及存储保护共同验证。

### 5.2 引用、影响与复核

```java
// core-api | org.panelweft.api
public enum Direction { INPUTS, USERS }
public enum IssueKind { CHANGED, DISABLED, BROKEN }
public enum IssueState { OPEN, DEFERRED, TO_UPDATE, KEPT, RESOLVED }
public enum Choice { KEEP, DEFER, MANUAL, GENERATE }
public record Edge(Ref output, Link link, Long actualNumber, Ref currentInput,
                   Long currentNumber, boolean inUse, Access access) {}
public record Trace(List<Edge> path, boolean broken) {}
public record Usage(AssetId asset, long revision, List<Edge> users) {}
public record ReviewRecord(Instant time, IssueState state, Choice choice, String reason) {}
public record Issue(UUID id, long revision, IssueKind kind, IssueState state, Ref output,
                    Ref actual, Ref target, ResourceId resource, List<String> positions,
                    List<ReviewRecord> history) {}
public record Impact(Ref output, List<Issue> causes) {}
public record Decision(UUID issue, long revision, Ref output, Ref actual, Ref target,
                       Choice choice, String reason) {}
public interface DependencyService {
    CompletionStage<Result<Usage>> usage(Query query, AssetId asset);
    CompletionStage<Result<Batch<Trace>>> trace(Window window, Ref start, Direction direction);
    CompletionStage<Result<Batch<Impact>>> impacts(Window window, Ref output);
    CompletionStage<Result<Batch<Trace>>> paths(Window window, UUID issue);
    CompletionStage<Result<Receipt>> correct(Write write, Ref output, long linkRevision,
                                             List<Link> verified, String reason);
    CompletionStage<Result<Receipt>> review(Write write, Decision decision);
    CompletionStage<Result<Receipt>> recheck(Write write, UUID issue, long revision);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| Edge.output、link、currentInput | Ref、Link、Ref | 前两项是 | 成稿指向实际输入。断点可能没有可定位的当前输入，仍留原边与位置。 |
| Edge.actualNumber、currentNumber | Long、Long | 有版必填 | 分别按 link.input 与 currentInput 的确切版读取。版本记录确实缺失时相应编号可空，文件缺失仍显示可查编号。 |
| Usage.revision、users | long、List<Edge> | 是 | 按资产取所有版本的直接使用者，含历史位置。复验移除或停用时核对。 |
| Issue.id、revision、kind、state | UUID、long、IssueKind、IssueState | 是 | 项目、成稿版、问题类型、来源与触发记录共同区分原因。同一触发补证据，不能重复建项。 |
| output、actual、target | Ref | 前两项是 | 本次成稿、实际输入、变更目标。CHANGED 必有 target，停用或失效无对应目标时可空。 |
| Issue.resource | ResourceId | 资源失效必填 | 仅由原件失效引起的 BROKEN 填写。target 为空，actual 为路径中实际持有原件的版本。 |
| Issue.positions、history | List<String>、List<ReviewRecord> | 是 | 记录影响位置和按提交顺序追加的处理历史。系统复查时 choice 为空，reason 记录依据。路径按需展开。 |
| Decision.issue、revision、output、actual、target、choice、reason | UUID、long、Ref、Ref、Ref、Choice、String | 是 | 仅处理选中变更，版本和修订须与已展示的信息一致，理由非空。 |

`usage` 成功无边表示无已知引用，读失败禁止据此移除。`trace` 分批返回指定起点的上下游路径，`paths` 对一个原因取全部证据。按深度、路径上各版本与位置字典序排列。断点不中止其他路径。在用从启用资产的当前版沿核实后的制作输入展开，包含被引的旧版或停用项。`impacts` 传空 output 取在用复核清单，按成稿身份和版次排序。指定时按该版查问题与处理历史。按成稿版本合并，位置、直接与间接路径不丢。C15 的只读图复用这组查询，不改变问题范围。

保存、切换、恢复、启停、可访问性变化及引用更正均须复查受影响的在用版本。以实际用版反查直接使用者，再沿反向引用找到间接使用者，比较上游现行版，不能只扫描刚被替下的版本。按版本去重遍历，保留各位置边。计算在写事务外完成，提交前复验输入和在用范围，变化时重算或要求重新核对。正式写入同时登记受影响原因，不能依赖事件消费补写。

`correct` 对应 CORRECT，仅补录或更正误记，提交完整核实引用和非空原因，保留原值、时间及依据。正式保存和更正均对拟提交的完整版本图检查归属、存在、自引与闭环。实际用版变化走新稿。页面实图和生成快照不可通过纠错替换。结构组织、修订关系不自动成为制作边。

`review` 对应 REVIEW，仅接受 CHANGED 的决定。KEEP 只将本次变更置 KEPT，实际引用不变。DEFER 保持待查，MANUAL 与 GENERATE 进入 TO_UPDATE。新上游版本另建原因。`recheck` 对应 RECHECK，重新核实可访问性、启停或实际用版，只有消失的原因才 RESOLVED。失效和停用不得靠 KEEP 消除。必要修复通过恢复原资源、改稿解除或替换引用、重新启用完成。脱离在用范围的旧稿退出当前待办，处理历史不丢。

**首次发现与复查（PI-05、19、31，SRS-C16）。**

1. 读取原图、预览解码、`freezeExport` 预检或重开扫描发现缺失、损坏、拒读或恢复迹象时，读取层记录资源和位置并交由 Core 排队。流中途出错由资源句柄报告，预览和导出不使用缓存替代原件，读失败返回 RESOURCE_UNREADABLE 或 IOException，元数据可查。查询不写业务状态，也无需已有问题号。
2. Core 内部执行独立的资源核对命令 `VerifyResource(Session session, ResourceId resource)`，按项目、资源合并待办。复验授权、原件存在性、SHA-256 与解码结果。排除受控隔离、已取消的读取和暂时无法确认的故障。只在确认 MISSING、CORRUPT 或持续 DENIED 时登记，UNCHECKED 不新建也不消除问题。丢失的通知由重开扫描补查。无需 A、B 新服务。
3. 由资源反查实际持有版本，持续标记其 Access。只有资源本身不可读、没有在用引用时不建依赖待办。沿核实引用追到全部在用成稿，含实际使用的历史版与停用版，排除纯历史。写入器复验会话、资源状态和引用范围，发生变化重新核实。按项目、资源、本轮连续失效与成稿版唯一登记 BROKEN。多处使用合并位置及所有路径，同资源多版按 AssetId、VersionId 升序取首个实际版作 actual，完整路径保留各版。重复发现仅补差异，不重复建项或通知。确认失效状态、问题及证据同事务提交，变更后按问题发布 ISSUES_CHANGED。
4. `recheck` 对已有问题先核对修订，资源类复用上述核实流程。重开或恢复信号也可触发同一核对。原件确认 AVAILABLE 或某条引用实际消失时，只撤去已消除的路径，最后一条消失才解除对应原因。保留其他 BROKEN、CHANGED 和 DISABLED。恢复后再失效开启新一轮，保留旧记录。写入失败保留可靠状态，后续重新核实。

### 5.3 更新计划

```java
// core-api | org.panelweft.api
public enum Work { MANUAL, GENERATE, REPLACE }
public enum StepState { WAITING, READY, RUNNING, AWAITING_ACCEPTANCE, BLOCKED, DONE }
public enum Fact { STARTED, PROGRESS, READY_TO_ACCEPT, FAILED, CANCELLED, SAVED }
public record Requirement(Ref existing, UUID predecessor) {}
public record StepSpec(UUID id, Ref base, Work work, List<UUID> issues,
                       List<Requirement> inputs) {}
public record PlanDraft(List<StepSpec> selected, long revision) {}
public record Step(StepSpec spec, StepState state, Ref result, TaskId task,
                   Integer attempt, String message) {}
public record Plan(UUID id, long revision, List<Step> ordered) {}
public record Feedback(UUID plan, UUID step, long expectedRevision, Fact fact,
                       TaskId task, Integer attempt, OpKey saved, String message) {}
public interface UpdatePlanService {
    CompletionStage<Result<PlanDraft>> preview(Query query, List<StepSpec> selected);
    CompletionStage<Result<Receipt>> create(Write write, PlanDraft confirmed);
    CompletionStage<Result<Batch<Plan>>> list(Window window);
    CompletionStage<Result<Plan>> get(Query query, UUID plan);
    CompletionStage<Result<Receipt>> feedback(Write write, Feedback fact);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| Requirement.existing、predecessor | Ref、UUID | 恰好一项 | 指定已存版本或等待本计划中某步骤的正式结果。 |
| StepSpec.id、base、work、issues、inputs | UUID、Ref、Work、List<UUID>、List<Requirement> | 是 | 项目内唯一的步骤身份、目标原稿、用户选择、关联问题和有序前置。重试未完成步骤沿用身份。 |
| PlanDraft.selected、revision | List<StepSpec>、long | 是 | 排好序的用户选择与预案依据。确认前不建任务。 |
| Step.result、task、attempt、message | Ref、TaskId、Integer、String | 按状态 | DONE 必有正式结果。关联生成时 task、attempt 成对出现。受阻给原因，正常说明可空。 |
| Feedback.plan、step、expectedRevision、fact | UUID、UUID、long、Fact | 是 | 指定所属计划、步骤和所见计划修订。关联任务和说明同 Step。 |
| Feedback.saved | OpKey | 仅 SAVED | 同项目该步骤的正式回执键，不能用工作线程成功或候选号代替。 |

`preview` 仅按用户选择做拓扑排序，前置同级保持用户顺序。缺项标出相关步骤，由用户补选或改用既有版。等待环用 WAIT_CYCLE，独立于 REFERENCE_CYCLE。`create` 对应 CREATE_PLAN，复验预案、引用、目标与确认范围后落盘，回执返回计划身份。`list` 按计划创建次序倒序、身份升序，`get` 返回当前全部步骤与阻塞原因。

`feedback` 对应 FEEDBACK，按同次反馈的 OperationId 去重。Core 在有效前置满足时令 WAITING 转 READY，开始后 RUNNING，候选或手稿就绪仅到 AWAITING_ACCEPTANCE。失败、取消或外部生成未决只阻塞对应步骤及其后继。变更依据过期须重读，不能重做独立成功项。新计划拒绝复用其他步骤的身份。正式保存携带 Write.step，在事务内复验目标、步骤状态、实际输入和前置成果，生成项再核对所绑定任务与当前尝试。旧尝试的迟到回调不能完成新步骤。BLOCKED 先查原操作和尝试，未知不准重做。若仅保存失败而原候选或手稿仍有效，复验后用 READY_TO_ACCEPT 回到待采用。P1 手动重推仅在查实原生成失败或已取消且无成果后开放。确需重做则在前置满足、依据有效且用户再次确认后以 STARTED 恢复运行，其他后继重新按前置计算。SAVED 反馈只核实原回执并补齐显示依据，不重复推进。重启先查回执和原任务，用户确认后仅续做具备前置条件的工作，禁止因重开或换键重发。页面仍需单独确认。

## 6 生成与联合操作

### 6.1 跨模块最小视图

```java
// core-api | org.panelweft.api
public enum Mode { REAL, MOCK }
public enum Support { YES, NO, UNKNOWN }
public record Endpoint(UUID id, Mode mode, String address, String model) {}
public record Parameters(Integer count, Integer width, Integer height, String aspect) {}
public record GenerationSource(TaskId task, int attempt, CandidateId candidate,
                               Endpoint endpoint, Ref shot, List<Link> inputs,
                               Ref originalFrame, String prompt, Parameters sent,
                               Instant confirmedAt) {}
public record CandidateView(GenerationSource source, ResourceId image, long revision) {}
public sealed interface CandidateCommand permits Incoming, Adoption, Cleanup {}
public record Incoming(TaskId task, int attempt, int ordinal, CandidateId candidate,
                       ResourceId image, PreparationId preparation) implements CandidateCommand {}
public record Adoption(CandidateView selected, String name, Ref expectedFrame,
                       List<Ref> observedInputs, String sourceNote, String changeNote) implements CandidateCommand {}
public record Cleanup(CandidateId candidate, ResourceId image, long revision) implements CandidateCommand {}
public interface CandidateService {
    CompletionStage<Result<Receipt>> retain(Write write, Incoming image);
    CompletionStage<Result<Receipt>> adopt(Write write, Adoption adoption);
    CompletionStage<Result<Receipt>> clean(Write write, Cleanup confirmed);
}
```

```java
// generation | org.panelweft.generation.api
public enum TaskState { QUEUED, RUNNING, CANCELLING, CANCELLED, SUCCEEDED, FAILED, UNCERTAIN }
public record TaskView(TaskId task, Ref shot, Mode mode, int attempt, TaskState state,
                       Integer requested, int available, Integer percent,
                       Support canQuery, Support canCancel, String message) {}
public interface GenerationPort {
    CompletionStage<Result<TaskView>> status(Query query, TaskId task);
    CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt);
    CompletionStage<Result<Unit>> quiesce(Session session, boolean detachConfirmed);
    CompletionStage<Result<Unit>> resume(Session session);
}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| Endpoint.id、mode、address、model | UUID、Mode、String、String | 仅模拟地址可空 | 标识绑定接收端与模型。真实地址须合法且不含凭据，快照保留当时值，不从当前配置重建。 |
| GenerationSource.task、attempt、candidate | TaskId、int、CandidateId | 是 | 任务、实际尝试和该次选中的候选，三者归属须一致。 |
| shot、inputs、originalFrame | Ref、List<Link>、Ref | 新画格无原稿 | shot 为必选分镜，inputs 包含该分镜一次及明确选用的角色、场景文本版本。重绘原稿独立记录，不自动成为制作引用。 |
| prompt、sent、confirmedAt | String、Parameters、Instant | 是 | 确认外发的非空最终文本、实际参数及确认时间。首版数量若发送只能为 1，尺寸为正，宽高成对。未发送的参数用 null，画幅只取已核实支持的值。 |
| CandidateView.image、revision | ResourceId、long | 是 | 可读的原图与候选修订。B 在事务中以自己的记录验证，不信任 UI 自报来源。 |
| Incoming.image、preparation | ResourceId、PreparationId | 是 | 对应本次 PreparedImage.image.id 和 preparation，登记只消费这一份占用。 |
| Adoption.name、expectedFrame、observedInputs | String、Ref、List<Ref> | 仅新建时 expectedFrame 空 | 非空目标名、用户核对时的目标当前版与逐项上游现行版。重绘目标身份不可变。实际生成依据始终由 selected.source 给出。 |
| Adoption.sourceNote、changeNote | String、String | 否 | 按 §4.1 写入采纳生成的正式版本，不修改 GenerationSource。 |
| Cleanup.candidate、image、revision | CandidateId、ResourceId、long | 是 | P2 主动清理预留，历史重放核对原对象、原图和候选修订。多张清理按选中项分别确认范围、分别核对。 |
| TaskView.requested、available、percent、message | Integer、int、Integer、String | available 必填 | 首版新请求数未传可空，否则为 1，可用数量为 0 或 1，历史按实读取，进度未知为空，否则 0～100。无提示时 message 可空。 |

**B 自主管理的流程。** 工作台经 §9 定位分镜，B 经 PI-04 读取实际材料。P0 支持模拟服务及一个真实服务，每次确认只对一个分镜请求一张直返图。项目内仅一个本地执行槽，占用时拒绝另一提交，不排队代发。配置按 §8.1 取得，测试连接不带创作内容。参数、接收端或输入改变使预览失效。只发送用户确认的文字和必要参数，禁止自动附图、静默截断或外发未选内容。发送前先持久化 OperationId、TaskId、项目、目标、完整请求快照和尝试。相同确认不重复建任务。每个实际推理请求分别记账，已证未发的请求为零次，发送存疑不得记成零费用或确定已执行。模拟与真实分列，失败或取消保留已有用量，费用未知不填零，按币种显示。

**PI-23、24 的未决与离开规则（R10-03）。**

1. 发送前持久化意图与原任务的关联，失败不外发。用项目、计划步骤或业务目标、分镜版、输入和已确认请求快照识别同一意图，不能只比操作号、任务号或确认时间。分别留存发送证据、执行结果和费用依据。发送边界中断、受理不明或丢应答时保留未决，禁自动重发、换键重发和以新任务试探。`status` 只读，成功读到待查任务为 OK + TaskState.UNCERTAIN，原操作未定为 UNKNOWN / PENDING。查询失败不改任务。
2. `reconcile` 只按原项目、任务、尝试与原快照核对佐证。可查模拟端查原结果，直返端仅复核既有证据和已完整落地的数据，准备失败只重做本地准备。按任务、尝试、序号去重。无依据继续 UNCERTAIN，不把现配置当作原端点，不轮询或自动取回。保留调用、完整图片、候选和正式成果，缺失字节不冒充可用候选。
3. 先持久化未决和结果保护，收妥完整数据，停止本地执行和回调，办结事务、文件操作与临时占用。此后可释放本地执行槽，原意图与等待它的后继仍被保护。独立且前置满足的任务可经用户另行确认后执行，不要求先离开项目或先查到原结果。
4. `quiesce` 暂停新提交，复核上述本地条件。若仍有远端未决，明确提示可能已执行或计费，原图可能无法取回。仅在用户知情同意（detachConfirmed=true）、记录可靠且本地停稳后返回 OK，**不要求远端可查询**。未确认或仍忙返回 FAILED / STATE_CONFLICT，持久化失败或不明按 §2.1 处理。非 OK 不得切换或关闭，OK 不代表远端成功、取消或免收费。
5. 交接失败对原会话 `resume`，成功则封闭旧会话，重开从原项目记录重建未决保护后才恢复接收。拒绝旧会话回调与读写。`resume` 不重新发送、不清除待查，旧项目不保留后台写入。任务、审核、账本与调度仍归 B。

B 只在单图完整可读且登记成功时报告 SUCCEEDED。P1 排队取消不调用服务，运行取消须能力明确，未获确认处于 CANCELLING 或待核对，先完成则保留事实，确认取消后隔离迟到结果。P1 手动重试仅在确定失败或已取消且无成功结果后，提示费用、用户再次确认，以新 OperationId 在原任务原快照下增加一次尝试。原输入不可读要求重选，改变输入或模型等须新任务。P0 归档失败只重试归档，原键待查时先核对。多图、复杂调度、远端自动恢复及外链重取均为 P2。

### 6.2 候选采纳与清理

`retain` 对应 RETAIN。B 通过 PI-05 准备已取回且可读的原图，按任务、尝试与返回序号（首版单图为 1）分配稳定候选身份。拒绝已取消或不属原任务的结果。每张仅一次登记候选和占用，返回候选身份。未知查原回执，不能让重取原图重复创建候选。缺少完整来源时仍能保存审核记录，但禁止采纳。

`adopt` 对应 ADOPT。由 B 提交，组长在 app 装配。统一受理入口在一笔短事务中把 OpKey、候选与任务定位（subject 为 TaskId.value）一起记入待交付索引。B 沿用候选与任务的既有关系，重开通过 pending 反查，无需在受理前另写操作键。首次提交对比真实输入与现行输入、原稿与现行目标，两类差异都要返回。比对后用户决定继续时传新 Write 和 Evidence，保留原始 GenerationSource，复验 observedInputs 与 expectedFrame。若再次变化就重新核对。已确认取消、候选不可用、来源不全、已清理、身份不匹配、图像无法读取均阻止。成功时以既有候选占用建立正式版保护，同事务交接该候选原图引用，无需第二次 prepare。保存真实依据、相关问题、步骤结果及唯一回执，B 在同一事务写关联和已采用状态。正式页不自动换图。

`clean` 对应 CLEAN。B13 首版保护候选与历史，不展示主动清理入口，标记不采用不删除。对可写项目先按原键核对存量记录，原命令一致才返回原结论，同键异内容拒绝，未决只核对。确认新意图返回 FAILED / STATE_CONFLICT，不预留、不隔离、不写成功回执。历史已清理状态不复活，遇旧隔离记录无法核实则保留现场、拒绝写入。P2 才启用经确认的主动清理及其互斥、隔离恢复测试。

### 6.3 仅供装配的参与端口

以下接口只由组长装配。参与者在统一执行器的当前项目事务中同步运行。名称虽为 public，不能通过工作台服务表取得。此处 `persistence` 的端口只使用 JDK 类型，实现按概要设计接入 SQLite JDBC，持有受限项目作用域，按模块供应本模块仓储的执行环境。普通业务接口无 SQL、连接或通用写表入口。

```java
// persistence | org.panelweft.persistence
public interface ProjectStorage {
    CompletionStage<Void> openExclusive(UUID project, Path directory);
    CompletionStage<Void> migrate(UUID project);
    CompletionStage<Void> close(UUID project);
}
public interface ProjectTransactions {
    <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work);
    <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work,
                                 Predicate<T> commitIf);
}
```

```java
// generation | org.panelweft.generation.spi
public interface CandidateParticipant {
    Result<Unit> attach(Write write, Incoming item);
    Result<Unit> lock(Write write, CandidateCommand expected);
    Result<Unit> link(Write write, CandidateId candidate, Ref frame);
    Result<Unit> markCleaned(Write write, Cleanup item);
}
```

```java
// core | org.panelweft.core.spi
public interface CoreParticipant {
    Optional<Result<Receipt>> previous(Write write, CandidateCommand command);
    Result<Receipt> occupy(Write write, Incoming item);
    Result<Receipt> register(Write write, Adoption adoption);
    Result<Unit> reserve(Write write, Cleanup item);
    CompletionStage<Result<Unit>> isolate(Session session, OperationId operation);
    Result<Receipt> finish(Write write, Cleanup item);
    CompletionStage<Result<Unit>> recover(Session session, OperationId operation);
}
```

- app 在预检成功、原项目已停稳后调用 `openExclusive` 校验实际身份并取得项目独占锁，锁冲突拒绝。`migrate` 按已注册模块顺序检查兼容性，无变化直接完成，有变化先备份再迁移，结构过新拒开，失败恢复备份并停止业务写入。未恢复时禁止发布会话。`close` 在读写停稳后释放本项目占用，重复关闭安全。基础设施异常由装配方转成 §2 的结果，不向业务暴露底层异常。
- `read` 在当前会话的一致视图内执行只读工作，拒绝通过它改变项目数据。`write` 在运行前及提交前核对会话。工作抛错或 commitIf 为假回滚。联合用例仅在全部参与成功时提交。完成阶段在事务终结后交付。工作函数不能跨线程等另一项写入或独立提交。事务中只处理短业务校验及持久化，文件操作、影响预计算和等待确认均在外部。未知提交结果回到 §2。事务边界由组长控制，参与者无权替其他模块写数据。
- 联合命令的 `previous` 在受理短事务内优先检查已存在操作，必须核对整个命令，不能只比候选号。CLEAN 先按 §6.2 分流，禁止首版受理新清理。其余命令仅当确认为**首次受理的新命令**且无同键在途或未决记录时，登记 §2.3 的索引并返回空。装配方仅在该登记提交确定后，才以首次持有者身份进入后续业务事务。未知或重放须返回明确 Result，不再进入业务执行。`lock` 首版仅接受 Adoption，核对持久化候选身份、图、状态、占用和修订。采纳另验尝试和完整来源。联合用例在开启事务前通过 §3 和 §5 读取所需版本与引用，事务内由 Core 重新核对。`register` 登记并暂写 Core 侧结果和回执，`link` 将 B 侧候选关联到返回的唯一版，任一拒绝则两侧回滚。相同操作返回原回执，不再锁定或重复写入。不同操作重复采用已关联候选返回 STATE_CONFLICT，提示查看原成果。
- `reserve/isolate/markCleaned/finish/recover` 保留为 P2 主动清理的参与端口，原互斥与恢复设计见 v1.0。首版不启动隔离或删除。RETAIN 在同一事务由 `attach` 在 B 侧核实任务并登记候选、`occupy` 在 Core 侧将准备占用转为该候选的占用并写回执，原件不可被 B 随意删除。

## 7 页面与导出

```java
// core-api | org.panelweft.api
public enum Layout { SINGLE, STACKED }
public enum Position { FULL, TOP, BOTTOM }
public record Slot(Position position, Ref frame) {}
public record PageLayout(Layout layout, List<Slot> slots) implements Content {}
public record PageEdit(Ref base, String name, PageLayout layout, Long orderRevision,
                       Position keepFrom, Long linkRevision, String sourceNote, String changeNote) implements Edit {}
public record SlotChange(Position position, Ref original, Ref replacement) {}
public record Swap(Ref page, long linkRevision, List<SlotChange> selected,
                   List<Decision> otherDecisions, String sourceNote, String changeNote) implements Edit {}
public record PageRange(Integer first, Integer last) {}
public record ExportPage(int number, Ref page, PageLayout layout,
                         List<ResourceId> originals, List<Issue> unresolved) {}
public record ExportSnapshot(UUID lease, Session session, long orderRevision,
                             List<ExportPage> pages, boolean sampleRequired) {}
```

| 字段 | Java 类型 | 必填 | 业务含义与约束 |
| --- | --- | --- | --- |
| PageEdit.base、orderRevision | Ref、Long | 二选一 | 新页带读取时的项目页序修订。已有页带原页版和 linkRevision。 |
| PageEdit / Swap.sourceNote、changeNote | String、String | 否 | 两项独立可选，随本次正式页版保存。 |
| name、layout、keepFrom | String、PageLayout、Position | 前两项是 | 页名非空。双格改单格时 keepFrom 指定明确确认保留的原位置，否则为空。 |
| Slot.position、frame | Position、Ref | 正式页是 | SINGLE 有一个 FULL。STACKED 依次 TOP、BOTTOM。每处固定已保存画格版，草稿可暂缺图。 |
| Swap.page、linkRevision | Ref、long | 是 | 原页具体版和核实引用修订。 |
| selected、otherDecisions | List<SlotChange>、List<Decision> | 是 | 正式换图至少一处，逐项给唯一位置、所见旧版、新版。其余决定只限本次用户另行核准的原因，未选位置不能推断为已复核。 |
| PageRange.first、last | Integer | 同空或同有 | 双空取全部，否则取 1 至总页数内的连续闭区间。 |
| ExportSnapshot.lease、session、orderRevision | UUID、Session、long | 是 | 标识本次冻结并保护占用，绑定会话及页序。 |
| pages、sampleRequired | List<ExportPage>、boolean | 是 | 按启动时原页码排列。originals 与 slots 逐项对应，有未决问题时标明页格且只能确认出样稿。 |

- PI-28 使用 `detail` 与 `savePage`。SAVE_PAGE 校验页名、格位、已归档用图和资源。创建时在同一事务内写页面首版、逐格引用、页序末尾追加、新页序修订和回执。新增页序有竞争则整单 CHECK，重新读取后再确认。已有页编辑不动页序。单格改双格时保留原图并明确新增位置，双格改单格时保留选中的实际版本，其他原件和历史引用不删。B 使用页码列表与选中页预览，限单格或上下双格。按原比例完整预览，不能裁切或拉伸。已有位置实际换图不得绕开逐格确认。
- PI-30 使用 `detail`、`versions`、`impacts` 组合出实际用版、可用新版和问题。`replaceSlots` 对应 REPLACE_SLOTS，按原页和位置核验，只改所选处。上、下用同一画格也可只换上格。所有变更、其余复核选择和新页版原子提交，未解决原因保留。otherDecisions 引用原页问题，Core 按原位置、实际用版、来源与触发依据映射到新页仍存在的原因。不能唯一对应或修订变化则整单 CHECK，不修改原页处理历史，也不能仅凭同一图号消除另一位置的问题。无有效替换不增版。预览用 DraftService，不正式写入。
- PI-31 由 B 调 `freezeExport` 在同一读取视图中确定非空范围、页序、具体页面、版式、逐格用版、问题与原件，先取得必要占用再返回。不能通过“可选画格列表”替代旧版读取。缺图、空格或损坏定位到页码及位置，整次阻止，释放已取得的占用。预览占用用毕即释放。用户确认启动时重新冻结，并逐项比对预览时的页序、页版、用图、问题与范围。若已变化，释放本次占用，刷新并重新确认。导出执行期间的新页序及换图不影响本次结果。
- B 经 §8.1 取得目标检查结果。全部入选页可读才继续。有问题须单独确认样稿，拒绝则零输出。覆盖确认与样稿确认分开。预览、进度、结果标明样稿或成品。按固定输入逐页等比完整渲染，生成带页码的 PNG（P0），单份 PDF 仅在 P1 启用后提供，目标同文件系统暂存并全部回读后才发布。逐项记录已发布、失败、未发布路径与安全原因，不把部分成功标为整批完成。失败、取消及成功均在 finally 关闭各图句柄并释放 lease。成品不入库、不改待办。输出文件清单、版面参数和渲染实现留在 B。

## 8 运行与通知

### 8.1 配置、凭据和输出目标

```java
// core-api | org.panelweft.api
public enum CredentialState { ABSENT, PRESENT, UNREADABLE }
public record ServiceSetting(Endpoint endpoint, boolean enabled, long revision) {}
public record OutputTarget(Path path, boolean exists, UUID stamp, Path temporary) {}
public record PlatformInfo(String system, boolean revealAvailable, boolean credentialAvailable) {}
public interface CredentialStore {
    CompletionStage<Result<CredentialState>> status(Endpoint service);
    CompletionStage<Result<Unit>> set(Endpoint service, char[] secret);
    CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized);
    CompletionStage<Result<Unit>> remove(Endpoint service);
}
public interface PlatformService {
    CompletionStage<Result<PlatformInfo>> capabilities();
    CompletionStage<Result<List<ServiceSetting>>> settings();
    CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting);
    CompletionStage<Result<Path>> exportDirectory(Session session);
    CompletionStage<Result<OutputTarget>> inspectOutput(Session session, Path target);
    CompletionStage<Result<Unit>> publish(Session session, Path temporary,
                                          OutputTarget seen, boolean overwrite);
    CompletionStage<Result<Unit>> abandon(Session session, OutputTarget seen);
    CompletionStage<Result<Unit>> reveal(Session session, Path authorized);
}
```

`capabilities` 给出系统名、文件定位与原生凭据能力，实际使用前仍须核查。`settings` 按端点身份排序，`configure` 对指定配置按原修订保存、返回新修订。新建用 0，冲突重读。仅保存非敏感配置和凭据绑定标识，B 负责服务能力与结论。模型、接收端或凭据改变时旧测试结论、待发预览失效。模拟不访问凭据或网络，真实连接测试不发送创作内容。

`status` 只告知是否可读，不返回密钥。`set` 经用户授权新增或换钥，失败不切换。`use` 只向注入的授权适配器同步短时借用密钥，处理后清零，禁止保留所借数组、拼接入地址或将其写入日志。set 的数组所有权在调用时转交，服务在完成前清零，不得提前重用。不得将可复用明文纳入任何 DTO、项目库、快照或导出。凭据按 Endpoint.id 和规范接收端绑定，换端不沿用。换钥和删除也推进 ServiceSetting.revision，B 在确认时锁定所见修订，排队发送前复验，变化则停止并重做预览。`remove` 成功使旧绑定失效。提交结果不明先查状态。状态无法证明换钥结果时要求重新配置，禁止默认为成功。存储不可用、权限拒绝或密钥失效时禁用真实请求，离线功能与模拟服务可用。

`exportDirectory` 返回授权项目导出区。`inspectOutput` 对每个最终文件核对规范路径、权限、受保护范围和已存在对象，stamp 绑定当前会话、目标状态及服务分配的同文件系统专用暂存路径 temporary。`publish` 只接受本次授权暂存文件，复验会话、文件身份、目的地和所见 stamp，要求 temporary 与 seen.temporary 相同，禁止链接、目标自身或内部原件。已有文件还须 overwrite 明确为真。目标变化返回 STATE_CONFLICT，重查且重新确认，拒绝覆盖项目库、原图、候选、草稿及其他内部文件。重复调用不能凭旧 stamp 再次覆盖。结果未知先查实际文件。明确取消、拒绝或失败后调用 `abandon`，仅回收此授权下尚未发布的暂存，重复释放无副作用。`reveal` 仅打开已授权位置，系统能力不可用时返回安全原因，禁止执行项目内容。

### 8.2 公共后台作业

```java
// core-api | org.panelweft.api
public enum JobState { QUEUED, RUNNING, CANCELLING, COMPLETED, FAILED, CANCELLED }
public record Progress(String stage, long completed, Long total) {}
public record JobView(UUID job, Session session, String label, JobState state, Progress progress,
                      boolean cancellable, String message) {}
public interface JobControl {
    boolean cancellationRequested();
    void report(Progress progress);
}
public interface Job<T> {
    UUID id();
    CompletionStage<Result<T>> completion();
}
public interface TaskManager {
    <T> Job<T> submit(Session session, String label, boolean cancellable,
                      Function<JobControl, CompletionStage<Result<T>>> work);
    CompletionStage<Result<List<JobView>>> jobs(Query query);
    CompletionStage<Result<JobView>> cancel(Session session, UUID job);
}
```

`submit` 为本地作业立即返回句柄，异步派发 work。label 为必填的非空白、无敏感信息的作业名。jobs 和 cancel 返回的 JobView.label 始终保留提交名，工作台以此为标题。Progress.stage 只描述当前阶段。未受理的句柄以明确失败完成。`jobs` 按受理次序列出当前会话作业。`cancel` 只请求协作取消，重复请求返回现态，不可取消时返回 STATE_CONFLICT。作业核对 `cancellationRequested`，关键写入先完成或回滚。已完成优先返回实际结果。`report` 的 completed 非负，total 未知时为空，仅显示步骤，不虚构百分比。message 正常可空。`completion` 代表本地执行结果，UNKNOWN 时按原业务标识核对。TaskManager 不拥有 B 的业务任务、外部重试或正式步骤状态。

### 8.3 领域事件

```java
// core-api | org.panelweft.api
public enum Topic {
    PROJECT_OPENED, PROJECT_CLOSED, VERSION_CREATED, CURRENT_CHANGED, ASSET_STATE_CHANGED, LINKS_CHANGED,
    ISSUES_CHANGED, STEP_CHANGED, TASK_CHANGED, CANDIDATE_CHANGED, ORDER_CHANGED
}
public record Event(UUID id, Session session, Topic topic, Instant time, OpKey cause,
                    Ref version, UUID subject, TaskId task, CandidateId candidate) {}
public interface Subscription extends AutoCloseable {
    void close();
}
public interface EventBus {
    Subscription subscribe(Optional<Session> session, Set<Topic> topics, Consumer<Event> consumer);
    void publish(Event fact);
}
```

事件必带唯一 id、原会话、主题及发生时间。Action 所列的正式写入须有 cause。项目交接、B 的独立任务和非命令触发的通知可无 cause。以下按主题规定其余必填字段，未用字段均为空。id 标识单条通知，同一命令可有多个主题和主体。会话已含项目，禁止附完整正文、图片、凭据或原报文。

| Topic | 发布者及触发时点 | 载荷与订阅者行为 |
| --- | --- | --- |
| PROJECT_OPENED、PROJECT_CLOSED | app 成功发布新会话或安全关闭旧会话后 | 以 session 定位。工作台重新绑定或释放。交接失败不发送成功事件。 |
| VERSION_CREATED、CURRENT_CHANGED | Core 新增正式稿、变更当前指向提交后 | version 为新建或新的当前版。列表、编辑器和 B 重读，脏页保留本地差异。 |
| ASSET_STATE_CHANGED | Core 的 setActive 实际改变启停并提交后，即使没有新问题也独立发布 | session 含项目与会话，cause 为 SET_ACTIVE 原键，version 为当前版，version.asset 定位资产。按需重读状态、选材能力与筛选结果。不变、回滚或重放不发，订阅者不调用 setActive。 |
| LINKS_CHANGED、ISSUES_CHANGED | Core 引用、核实值或问题变化提交后 | version 为成稿。问题另带 subject 为问题号。复核视图和页面重查路径。 |
| STEP_CHANGED | Core 计划步骤提交后 | subject 为步骤号，若已完成则 version 为正式结果。计划视图重读。 |
| TASK_CHANGED、CANDIDATE_CHANGED | B 的任务、尝试、候选或联合写入提交后 | task 必填，候选事件另带 candidate。工作台定位 B 更新，采用时可附 version。 |
| ORDER_CHANGED | Core 分镜或页序提交后 | subject 为对应项目 UUID，订阅者重读结构，不能借通知覆盖本地编排。 |

订阅指定项目会话和非空主题，空 Optional 只供工作台接收生命周期事件。`publish` 仅发布已成立的事实，联合写入由装配方在总事务成功后统一派发各方事实。进程内异步分发，不保证不丢失或全局有序。按 session、id 去重，拒收旧会话。重新激活或发现乱序时按对象重查。订阅失败不回滚，消费方不得自动重做写命令。关闭标签或项目时幂等关闭订阅，之后已排队的回调也须重新检查目标。

## 9 工作台

### 9.1 固定注册与定位

```java
// ui-common | org.panelweft.ui
public enum View {
    PROJECTS, LIBRARY, EDIT, HISTORY, COMPARE, TRACE, IMPACT, PLAN,
    GENERATE, TASK, CANDIDATE, FRAME, PAGE, EXPORT, SETTINGS
}
public record Location(View view, Session session, AssetId asset, Ref exact, Ref compareWith,
                       DraftId draft, Position position, String linkPosition,
                       TaskId task, CandidateId candidate,
                       UUID plan, UUID step) {}
public interface NavigationContribution {
    String key();
    String label();
    boolean visible(Optional<Session> session);
    Location destination(Optional<Session> session);
}
public interface ToolPaneProvider {
    String key();
    boolean supports(Location target);
    PaneHandle create(Location target);
}
public interface PaneHandle extends AutoCloseable {
    Node node();
    void close();
}
public interface TabProvider {
    Set<View> views();
    WorkspaceTab create(Location target);
}
public interface Workbench {
    void register(List<NavigationContribution> entries, List<ToolPaneProvider> panes,
                  List<TabProvider> tabs);
    CompletionStage<Result<Unit>> open(Location target);
    CompletionStage<Result<Unit>> prepareLeave(Session session);
    CompletionStage<Result<Boolean>> confirm(String title, String prompt);
    void notifyUser(String message, Optional<Problem> reason);
    void showJob(JobView job);
}
```

app 为每个项目工作台组合提供者，展示前调用一次 `register`。应用提供项目入口、概览、版本、差异、追溯、影响和计划视图，A 提供库和编辑器，B 提供生成、任务、候选、画格查看、页面、导出和服务设置。入口和面板 key 用模块名加局部稳定名称。拒绝重复 key、冲突路由及重复注册，不部分安装。禁止运行时扫描插件或另建全局窗口。

UI-01B 装配说明见[工作台交互规范](ui-guidelines.md)。主入口按固定顺序选择左侧面板，打开对象才路由到中央。面板只在 `supports` 成立时创建。可选子接口 `SidePanelProvider` 和 `SidePanelHandle` 复用原参数，项目面板失活后缓存，项目结束时关闭。旧的标签专属工具随标签失活释放。上述冻结声明保持原样。

| Location 字段 | Java 类型 | 必填规则 | 用途与校验 |
| --- | --- | --- | --- |
| view、session | View、Session | view 必填，PROJECTS、SETTINGS 可无项目 | 按用途选择唯一提供者。旧会话请求拒绝，打开项目走 ProjectService。 |
| asset、exact、compareWith | AssetId、Ref、Ref | 历史给 asset，差异给两版，追溯、生成和精确定位给 exact | 指定的身份须一致，比较同一资产。生成入口必须定位分镜正式版。 |
| draft、position、linkPosition | DraftId、Position、String | 恢复给 draft，逐格定位给 position 和页版，其他引用位置给 linkPosition 和成稿版 | 新稿可只给草稿号。普通编辑给资产或新稿标识。画格查看给 exact，非页定位按 Link.position 解释。位置必须在该版存在。 |
| task、candidate | TaskId、CandidateId | 单任务给 task，候选另给 candidate | B 验证所属关系。仅浏览任务列表时均可空。 |
| plan、step | UUID、UUID | 计划详情给 plan，步骤交接两者都给 | 按计划重查原稿、输入和可执行性。未用于本次定位的字段均为空。 |

`open` 在工作台内按会话、用途与稳定对象身份复用标签，新稿按 DraftId 区分，精确历史版分开。已有脏稿遇到另一版本时展示差异或另开只读页。创建或定位失败保留此前选择并报告原因，定位本身没有写入、推理或采纳副作用。

### 9.2 上下文命令与关闭

```java
// ui-common | org.panelweft.ui
public enum TabAction { SAVE, UNDO, REDO }
public enum Leave { SAVE, DISCARD, CANCEL, CLEAN }
public interface WorkspaceTab extends AutoCloseable {
    Location location();
    Node content();
    void activate(Location target);
    void deactivate();
    boolean dirty();
    Set<TabAction> enabled();
    CompletionStage<Result<Unit>> execute(TabAction action);
    CompletionStage<Result<Leave>> requestLeave();
    CompletionStage<Result<Unit>> discardConfirmed();
    void close();
}
```

1. 所有 UI 回调、节点构造和状态读取在 JavaFX Application Thread 进行，只在此模块的 UI 签名使用 JavaFX Node。耗时操作异步，回调回到 UI 线程再验会话、请求和标签存活。激活时重查状态，失活暂停刷新，切标签不丢稿。幂等 `close` 释放订阅、局部作业等待和资源句柄，不触发保存。
2. 工作台只从活动页读取 enabled。无可用动作时禁用菜单与快捷键，执行前再验。重复点击进行中的保存复用原确认。保存用第 4、7 节，失败、CHECK 或 UNKNOWN 保留输入。撤销、重做限 §4.3 的本地历史。`confirm` 只返回用户选择，关闭按否处理，业务确认还必须携带所见依据。错误通知仅展示安全信息。`showJob` 按会话和 job 定位，以 JobView.label 展示标题并更新进度，取消走 TaskManager，生成业务任务另由 B 显示。
3. 关单页先 `requestLeave`。离开项目由 app 在 ProjectService 内部回调 `prepareLeave`，逐页收集选择并核查后台作业。CLEAN 仅限无脏稿，CANCEL 中止交接。SAVE 走 execute，成功后再验 dirty，出现新输入须再次询问。DISCARD 只在明确同意后按对应草稿次序执行 `discardConfirmed`，旧答复不得丢弃新编辑。拒绝、本地写核对未完或保存失败均不得关闭，已经成功提交的正式版保留。本地操作持续待查时，工作台可保留输入、暂停受理、停稳旧执行器并独占项目，由协调器执行 §2.3 同一恢复流程，再核对决定。无需强退，不能让 receipt 承担写入。
4. app 调用 GenerationPort.quiesce 按 §6.1 处理原项目在途请求，未决生成与本地未停稳分别判定，等待不可中断的本地提交与输出安全结束。交接窗口只开放收尾所需命令。切换失败 resume 原会话，成功才释放旧页、面板与订阅，并让 B 在新会话 resume。工作台不得在 prepareLeave 中递归调用 ProjectService.open。

## 10 联合时序

图中箭头表示业务调用和结果交付，省略异步线程切换。每个正式命令均按 §2 先核对操作身份，首次执行先持久登记，终态落实后确认交付。图中的“同一事务”由项目写入器执行。Core 负责单项资产、结构、草稿、依赖及计划的写入。组长在 app 装配候选联合用例及项目交接，B 负责生成任务和导出文件。

### 10.1 原文导入与章节首版

```mermaid
sequenceDiagram
    actor U as 作者
    participant A as A 导入预览
    participant C as Core
    U->>A: 选择 UTF-8 TXT
    A->>A: 保留段落换行，P0 整篇一章，P1 可离线识别独立标题
    A-->>U: 展示原文、序言、章名和边界
    alt 取消导入
        A-->>U: 退出预览，无正式写入
    else 调整后确认或改为整篇一章
        U->>A: 确认正文和完整章序
        A->>C: StructureService.saveNovel
        C->>C: 校验覆盖与章序，同一事务提交原文、各章首版和回执
        C-->>A: 返回原文版本及章节绑定，失败整单回滚
    end
```

**验收 PI-07、PI-10**　P0 验整篇一章与取消零写。启用 P1 后按 A02-P1-01～06 回读确认过的标题、序言和正文，识别失败能以可改名的“第一章”继续导入，取消后没有原文或章节残留。

### 10.2 普通资产正式保存

```mermaid
sequenceDiagram
    participant A as A 编辑器
    participant C as Core
    A->>C: AssetCommandService.save，操作号 X 与冻结内容
    C->>C: 核对原键，首次持久登记草稿及请求依据
    C->>C: 核对原稿、引用、手修准备及同类重名
    opt 发现重名且用户愿意继续
        C-->>A: CHECK，返回同名项和 Evidence
        A->>C: save，新操作号 Y 与关联 X 的 Evidence
        C->>C: 复验用户所见依据
    end
    alt 依据再次变化或版本冲突
        C-->>A: CHECK，保留本地输入并展示新差异
    else 校验通过
        C->>C: 同事务分配新编号，提交版本、引用、占用、影响及回执
        C-->>A: 返回 Binding 的身份和编号，提交后才通知
        A->>C: summary 重读当前编号与总数
    end
```

**验收 PI-06、PI-08、PI-09**　同次确认双击只形成一份成果，丢回执时用 `AssetCommandService.receipt` 查最后提交的操作号，T06 的原稿冲突不能用重名确认绕过。

### 10.3 保存期间继续编辑

```mermaid
sequenceDiagram
    participant A as 编辑器
    participant C as Core
    A->>C: DraftService.put，草稿 D 的第 8 次编辑
    C-->>A: 暂存成功
    A->>C: 提交正式稿，携带 D 和次序 8
    A->>A: 等待期间输入第 9 次，保持未保存
    C->>C: 同一事务提交正式版、回执和草稿基准调整
    C-->>A: 返回已提交的版本及身份绑定
    A->>C: DraftService.put，D 的第 9 次编辑以新版为基准
    C->>C: 仅接受仍有效的新次序
    A->>C: 较早发出的第 8 次暂存迟到
    C-->>A: 拒绝覆盖或复活旧稿
```

**验收 PI-13、PI-14**　T17 分别核实暂存后中断只恢复最近成功稿，以及正式保存成功后新版只含第 8 次内容且同一 DraftId 下的第 9 次修改仍可继续编辑。

### 10.4 上游变化与逐因复核

```mermaid
sequenceDiagram
    participant W as 工作台
    participant C as Core
    participant E as EventBus
    W->>C: 提交版本变化或制作引用更正
    C->>C: 在写事务外按具体版本校验闭环、计算在用路径
    C->>C: 写入前复验当前指向及引用依据
    C->>C: 同一事务提交变化、逐项问题和回执
    C->>E: 提交后通知变化及受影响对象
    E-->>W: 按会话重读清单
    W->>C: DependencyService.review，提交所选原因、用版与理由
    C->>C: 复验目标，单独提交本次复核及回执
    C-->>W: 返回回执，工作台重查剩余问题，依据变动则重新核对
```

**验收 PI-17～19**　T02 中乙 1 只列一次且保留两条路径，T14 中保留本次变更只处理这一原因，停用与失效仍需分别复查。

### 10.5 更新计划与步骤反馈

```mermaid
sequenceDiagram
    participant W as 计划视图
    participant C as Core
    participant M as A 或 B
    participant S as 保存或联合采纳入口
    W->>C: UpdatePlanService.preview，选定成果和前置要求
    C-->>W: 返回顺序、缺项或等待环
    W->>C: 用户确认可行预案后调用 create
    C-->>W: 返回计划回执，工作台据计划号读取可执行步骤
    W->>M: 定位到手改、生成或排版入口
    M->>C: UpdatePlanService.feedback，报告步骤执行事实
    alt 失败或仅有候选
        C-->>W: 重读时显示受阻或待采用，后继仍等待
        M->>C: 仅归档失败可回待采用，P1 手动重推须核实与确认
    else 用户另行确认正式结果
        M->>S: 提交结果并指定更新步骤
        S->>C: 正式结果与步骤同次提交，复验后继前置
    end
```

**验收 PI-20、PI-21**　T07 的循环等待不执行，T10 重开后仅重做失败的归档，T20 原意图待查不阻断独立任务，甲 2 正式采用后乙才可换图，乙仍须单独保存才完成。

### 10.6 候选采纳和原操作核对

```mermaid
sequenceDiagram
    participant B as B 审核
    participant J as app 联合用例
    participant G as B 事务参与方
    participant C as Core 事务参与方
    B->>J: CandidateService.adopt，候选、原目标和确认依据
    J->>J: 调用 previous 核对或登记待查项，登记提交后首次持有者进入业务事务
    J->>G: 复验候选、取消状态及实际生成来源
    J->>C: 复验目标与上游，登记正式版本、来源、占用和问题
    J->>G: 关联确定版本并记录已采用
    alt 任一参与方拒绝或写入失败
        J-->>B: 整体回滚，保留候选及原成果
    else 全部成功
        J->>J: 计划结果及采纳回执随双方变更一并提交
        J-->>B: 返回唯一正式版本
    end
```

**验收 PI-25、PI-26、PI-09**　T11 在提交后丢失应答，重开用 ProjectService.pending 找回原键查 `AssetCommandService.receipt`，版本、候选关联和步骤状态一致，不重推理也不自动换页。

### 10.7 候选清理与在途资源保护

```mermaid
sequenceDiagram
    participant B as B 审核及参与端口
    participant J as app 联合用例
    participant C as Core 资源服务
    B->>J: 直接误调 clean，正常界面无清理入口
    J->>C: 核对会话、原键与完整命令
    alt 有原记录
        C-->>J: 返回原结论、待查或同键异内容错误
        J-->>B: 不重新执行
    else 已确定为新清理意图
        J-->>B: FAILED / STATE_CONFLICT
    end
    Note over B,C: 无新增隔离、删除或成功回执，保留候选与在途占用
```

**验收 PI-05、PI-27**　T19 两个独立模拟任务各出一图，一张归档，另一张不采用，重开后两图和调用历史仍在。新清理被拒，旧键重放不再执行。历史隔离不可信时拒写。

### 10.8 逐格确认换图

```mermaid
sequenceDiagram
    actor U as 排版者
    participant B as B 页面编辑
    participant C as Core
    B->>C: 按乙 1 查询每格实际版本及替换提示
    C-->>B: 返回位置、旧图、新图和独立问题
    B-->>U: 提供逐格预览，不改正式页面
    U->>B: 勾选上格使用甲 2，确认下格沿用丁 1
    B->>C: AssetCommandService.replaceSlots，原页、位置与确认依据
    C->>C: 复验原页及用图，按位置提交乙 2、引用、问题与回执
    C-->>B: 返回新页版，冲突则保留草稿并展示差异
```

**验收 PI-28、PI-30**　T02 和 T03 要求旧页仍用原图、相同图片的未选位置不变，未解除的其他原因仍可查。

### 10.9 固定导出输入

```mermaid
sequenceDiagram
    participant B as B 导出
    participant C as Core
    participant P as PlatformService
    B->>C: freezeExport 预检全部页或连续范围
    break 原件失效
        C-->>B: RESOURCE_UNREADABLE 定位页格，终止并释放本次占用
        C->>C: 独立安排资源核对，见 10.12
    end
    C-->>B: 返回页序、页版、版式、逐格用版、问题及预览占用
    B->>C: 预览完成后关闭句柄并 releaseExport
    B->>P: 核对授权位置、禁止覆盖项及既有目标
    B->>B: 预检所有页，分别核对样稿和覆盖确认
    alt 缺图、空格或拒绝确认
        B->>B: 阻止整次输出
    else 用户确认启动
        B->>C: 重新 freezeExport 并核对本次输入
        alt 范围、页序、用版或问题变化
            B->>B: 停止并要求重新预览和确认
        else 与确认一致
            B->>B: 按固定输入生成 PNG 临时文件并回读
            B->>P: publish 复验授权目标与暂存文件后发布
            B->>B: 逐项报告并放弃未发布的暂存
        end
    end
    B->>C: 各出口关闭单图句柄后调用 ResourceService.releaseExport
```

**验收 PI-31**　T05 导出启动后再调序或换图不改本次 PNG 成品，T12 缺图连样稿也不输出，拒绝覆盖后原文件仍在。

### 10.10 切换项目与隔离旧会话

```mermaid
sequenceDiagram
    participant W as 工作台
    participant P as ProjectService
    participant M as A 与 B
    participant G as GenerationPort
    W->>P: open，预检目标项目，不发布新会话
    P->>W: 暂停原会话普通接单，进入离开检查
    W->>M: 收集保存、放弃或取消，核对在途作业
    M-->>W: 提示未决可能执行或计费且结果可能无法恢复，取得离开选择
    P->>G: quiesce，传入原会话与知情确认
    G->>G: 冻结接单，留存未决与完整图，核实线程、事务及文件停稳
    G-->>P: 返回本地停稳判定，远端未知不等同本地忙
    W->>P: 提交防丢稿及离开决定
    alt 未确认、未安全停稳、取消离开或目标载入失败
        P->>G: resume 原会话，保留原意图保护
        P-->>W: 保留或恢复原会话、选择和未放弃内容
    else 切换成功
        P->>P: 独占恢复事务、占用、回执与未决项
        P-->>W: 原会话停稳后交接，拒绝旧会话迟到读写
        P->>G: resume 新会话，重开按项目恢复未决保护
        W->>G: 用户核对原任务，仅查询已有证据，不重发
    end
```

**验收 PI-02、PI-24、PI-26**　T08 可查模拟中另一项目无变化，回到原项目核对原稿与上游两处差异，重新确认得到甲 3，仍用 V2，V3 待查，甲 2 和原页不变。 T20 无查询端丢应答后，换键不重发，原后继不解锁。本地停稳后独立工作可继续，留存失败、未停稳或拒绝风险提示不得离开。知情同意后可切换或关闭，重开仍待核对。

### 10.11 跨重启发现与终结

```mermaid
sequenceDiagram
    participant W as 工作台
    participant P as ProjectService
    participant C as Core 与恢复协调器
    W->>C: 经受理入口提交本地操作
    C->>C: 先持久登记 OpKey、关联对象、摘要与占用
    Note over W,C: 初始化在目录外登记，业务事务前后均可能中断
    P->>C: 启动或独占重开，先检查旧环境与事务
    alt 可信终态已存在
        C->>C: 按原键恢复终态，保留未交付标记
    else 具备 2.3 全部未提交证据
        C->>C: 持久登记 FAILED，安全解除原占用锁
    else 无法确定
        C->>C: 保留 UNKNOWN 与保护，不重做
    end
    W->>P: pending 按创建作用域或项目会话发现原键
    P-->>W: 返回 PendingOperation 列表
    alt CREATE_PROJECT
        W->>P: creation 按原键查初始化结果
    else 项目内操作
        W->>C: AssetCommandService.receipt 按原键查结果
    end
    alt 查询成功且原操作已终结
        W->>P: 处理原结果后 acknowledge 确认交付
    else 查询失败或原结果未知
        W->>W: 保留待查项，稍后重新核对
    end
```

**验收 PI-01、02、09、14、26**　用户无需记录操作号。查无记录不等于失败，B 已外发请求只核对原任务，绝不由恢复协调器重发。

### 10.12 首次资源失效与恢复

```mermaid
sequenceDiagram
    participant R as 读取、预览、预检或重开扫描
    participant C as Core 后台核对
    participant T as 项目写入器
    participant V as 复核视图
    R->>C: 报告资源和位置，查询本身不写业务状态
    C->>C: VerifyResource 复验原件并沿实际引用定位在用版本
    alt 首次确认失效或路径变化
        C->>T: 复验后按连续失效与成稿版合并 BROKEN 及所有位置
        T-->>V: 变化提交后发布 ISSUES_CHANGED
    else 同一证据或尚无法核实
        C->>C: 不重复建项，不误解除
    end
    V->>C: 恢复后 DependencyService.recheck 指定问题和修订
    C->>T: 复验结果，只有已消除的原因才能解除
    opt 问题已变化
        T-->>V: 提交后通知，保留其他变更及停用问题
    end
```

**验收 PI-05、19、31、34**　T12 阻止缺图输出不依赖后台任务完成。T14 复查按原因处理，不能用一次成功读取清空问题。

## 11 测试替身与验收

### 11.1 可控输入与可观测结果

测试使用与生产相同的接口、参数校验和 Result。组长提供内存项目、可控执行器、事件记录和公共服务 Fake，A、B 各自通过构造器注入。B 在本模块测试源集提供模拟远端，控制受理、出图、取消、恢复、候选和逐次调用次数。test-support 不依赖 JavaFX、generation 或数据库。工作台注册和焦点测试放在 UI 测试中。

```java
// test-support | org.panelweft.testing
public enum Injection {
    EMPTY, READ_FAILURE, HOLD, DUPLICATE, NEW_BASE, NEW_ORDER, MISSING_FILE,
    ROLLBACK, LOST_REPLY, NO_RECORD, FAIL_B_LINK, FAIL_CORE_COMMIT,
    CRASH_BEFORE_COMMIT, UNTRUSTED, RESTORED_FILE
}
public record Counts(int versions, int issues, int adopted, int holds, int calls,
                     int candidates, int successReceipts) {}
public interface ContractFixture {
    ProjectService projects();
    AssetQueryService queries();
    AssetCommandService commands();
    ResourceService resources();
    DraftService drafts();
    StructureService structures();
    VersionService versions();
    DependencyService dependencies();
    UpdatePlanService plans();
    CandidateService candidates();
    TaskManager tasks();
    EventBus events();
    CredentialStore credentials();
    PlatformService platform();
    Session reset();
    void next(String method, Injection once);
    void deliver(UUID request);
    Session reopen(ProjectId project);
    Counts inspect(ProjectId project);
    List<Event> events(Session session);
}
```

- **取得实例。** 编码阶段由 test-support 提供无参内存实现，每个测试在装配处用 `ContractFixture f = new InMemoryContractFixture()` 新建一套，调用 `f.reset()`，将 `f.queries()`、`f.commands()` 等按需传给被测对象。实现类只属于测试夹具，以上 14 个访问器直接返回生产接口，同一夹具共享执行器、项目、事件总线和故障队列。`events()` 供订阅，`events(session)` 供断言。B 另外在自身测试装配中提供 GenerationPort 替身，禁止真实网络与真实凭据。首批实现读取、保存、恢复、准备、候选、任务与通知的联测路径，未覆盖方法明确报测试配置错误，不能默认成功。
- `reset` 装入独立标准项目并清空注入队列。默认返回真实可变的项目状态所对应的不可变快照。`next` 的 method 是下节确切的 `接口名.方法名`，按调用次序一次性消费，未定义组合即测试配置错误。HOLD 冻结读取结果、暂存写入前的请求或正式提交后的通知，按 Query.request、DraftId.value 或 OperationId.value 调用 `deliver` 释放。一个键只挂起一次，不依赖实际睡眠。
- `reopen` 模拟进程重启，保留持久状态，重建会话，清空内存通知。`inspect` 在写队列停稳后只读计数。holds 包含所有受保护的资源使用，calls 由 B 测试装配通过内存实现的可选 IntSupplier 构造参数只读取得模拟发送计数，无参时为零。真实外发须独立断言为零。`events` 仅返回所指会话的发布记录。用前后差额、正式详情、操作回执和调用记录联合断言，不能仅看提示文案。
- CRASH_BEFORE_COMMIT 在已持久受理、业务提交前中断。UNTRUSTED 对 ProjectService.open 或 create 的恢复核实屏蔽确定证据一轮。初始化可在无会话下用 `projects().pending(Optional.empty())` 观察，夹具重启使用已有标准项目调用 reopen 并同时恢复初始化索引。RESTORED_FILE 让下一次 ResourceService.acquire 或 DependencyService.recheck 所指原件恢复可读。控制点不透入生产接口。

| 被测入口与触发 | 必须观察到的结果 |
| --- | --- |
| AssetQueryService.search 默认、EMPTY、READ_FAILURE、HOLD 后发新查询 | 顺序稳定可续查、OK 零项、FAILED 保留旧页、迟到不覆盖新页四者可区分。切换项目后旧响应无效。 |
| AssetCommandService.save 首存，随后原号重放、同号换内容 | 保存与成功回执各增一，重放返回相同版本且无新事件，改内容报 OPERATION_MISMATCH。 |
| save 注入 DUPLICATE 或 NEW_BASE | 同项目同类完整重名给 CHECK，原样确认可继续，所见集合变动重新提示。旧基准给当前版和差异，不以重名确认跳过冲突。 |
| StructureService.saveNovel、saveShots、reorderPages 注入 NEW_ORDER | 在校验前推进相应组合版或结构修订。拒绝整份旧编排，保留用户输入。savePage 末尾登记时注入 ROLLBACK 无孤页。 |
| ResourceService.acquire 或 AssetQueryService.freezeExport 注入 MISSING_FILE | 拒用缓存，定位缺图，阻止输出且无额外占用。另测关闭句柄、重复释放及新清理拒绝。 |
| 正式写入注入 ROLLBACK 或 LOST_REPLY，receipt 注入 NO_RECORD 或 READ_FAILURE | 确定回滚没有新成果。丢应答时实际已提交一次，首次查无记录为 OK 包含 UNKNOWN，查询失败也不重提。恢复查询后回原结果。 |
| DraftService.put 暂停旧次序，交错较新暂存、正式保存或明确放弃 | 比较正文、基准、身份、次序和未保存状态。放行旧请求不得覆盖或复活。 |
| CandidateService.adopt 默认、FAIL_B_LINK、FAIL_CORE_COMMIT | 成功一次建立双方关联。分别在 B 关联和最终提交前失败，两侧正式成果、来源、资源、问题和计划共同回滚，无成功回执或成功事件，原候选可用。 |
| CandidateService.clean 新意图、历史键重放和不可信隔离样本 | 新意图拒绝，原键返回历史结论，不可信隔离拒写。归档、共享、占用或未决的资源受保护，调用历史不丢。 |

### 11.2 标准项目回归

每条从[《末班车的徽记》独立初态](../software-architecture-design-v1.0.md#112-标准项目与验证顺序)开始。四条主线先跑替身再接真实 Core。下列均为验收条件，未宣称已经执行。

| 场景 | 操作与断言 | 追踪 |
| --- | --- | --- |
| T02 断网改稿 | 袖章 V1 改 V2，甲 1、丁 1、乙 1 共三项，乙两条路径。保留丁 1 的 V1，记录特写不见袖章。手修甲 2 用 V2。只换乙上格，另确认下格沿用。乙 2 引甲 2、丁 1，乙 1 和丙不变。调用零次。 | PI-12、19～21、30 |
| T08 双重过期 | 可回查模拟以 V2 和甲 1 发起，期间出现 V3 和甲 2。切走后远端完成，新项目无变化。回原项目核对两处差异，重新确认才得甲 3，来源仍为 V2，V3 待查，甲 2 与原页不变。 | PI-02、23～26 |
| T11 采纳丢应答 | 在联合提交完成后丢响应并重启。按原号查唯一回执与正式版，任务、尝试、调用、候选及正式版均不重复，计划与采纳关联一致。另测联合回滚。 | PI-09、21、26 |
| T17 六类恢复 | 原文、章节、设定、脚本、分镜、页面分别暂存第 8 次，输入第 9 次但未暂存时中断，仅恢复 8。另测保存 8 时输入 9，8 成正式版，9 仍脏且基准已更新。仅改页序不增版。 | PI-13、14、28、29、32 |
| T01、T03、T07、T13、T14 | 第二章改版影响四项。再改 V3 时丁仍用 V1 且再待查。区分版本环与等待环。切换保留五版，恢复为第六版。变更、停用、失效逐因处理。 | PI-10、15～20 |
| T04、T09、T10、T19 | 两次独立确认各出一图，仅采纳第二张。C11 用三次单图单独复验。未知不重发，完整字节仅重做本地准备，已确认取消后迟到不登记。失败不阻塞独立步骤，有效候选仅重试归档。另验 T19 两图均保留。主动取消和手动重推按 P1 另验。 | PI-21、23～27、33、34 |
| T05、T12 | 样稿拒绝零输出，确认后两张 PNG 标明样稿。复核后两张成品 PNG 使用启动时的顺序和用版。坏图阻止整次导出，拒绝覆盖保留原文件。 | PI-05、28～31、35 |
| T06、T15、T18 | 冲突保留本地，断写后只见完整状态。P1 分镜副本独立，移除原镜头后可追溯。同名项目隔离，多选串行逐项反馈，中项失败继续，取消剩余或中断不抹去成功项，重开只查原键。 | PI-01、06～09、11、18、32、35 |
| T16 | 在获授权的真实服务上验证重启、换钥、出图、失效、删除和脱敏，模拟记录不能代替该证据。 | PI-22～25 |
| T20 | 无查询直返端模拟丢应答。验证原意图、费用与后继保护，独立任务可继续，离开前核实本地停稳、保护与知情确认，重开不重发。详见 §10.10、Core S20 和 B-DD-T27。 | PI-02、21、23、24 |

### 11.3 自动分章的六个分支

对应 SRS-A02 的 P1、A03 的 P0 衔接及 Q02，沿用 PI-07、PI-10。所有样本离线运行，外部调用次数为零。A 验预览及取消，组长验提交、读回和故障恢复。

| 用例 | 输入与验收 |
| --- | --- |
| A02-P1-01 | UTF-8 BOM、空行和 §4.2 的八种独立标题。预览按原序给标题、正文、边界，BOM 不入正文，确认前没有正式资产。 |
| A02-P1-02 | 句内“他读到第三章才睡着”不拆。另对独立的疑似标题纠误、改名、调整边界或切回单章。只保存最终核准内容。 |
| A02-P1-03 | 首标题前有序言，后有未归属段。核对源区间与读回内容，每段保留且仅一次。 |
| A02-P1-04 | 无标题和识别失败都回到完整单章，默认“第一章”可改。非法 UTF-8 拒绝导入。 |
| A02-P1-05 | 调整后取消。原文、章节、版本、引用及待复核数均不增加。 |
| A02-P1-06 | 成功后重开逐章核对，再改一章并调序，原组合仍能还原。另在首次写章时失败，整单回滚。 |

### 11.4 冻结前回归

下表为应执行的契约用例。C01～C09 在此表指本轮审查项，SRS 编号另标。所有重复、失败和迟到场景同时比对回执、版本、事件及占用差额。

| 审查项与能力 | 输入和中断点 | 可验证结果 |
| --- | --- | --- |
| C01 · PI-02、09、14、26 | 普通保存、首存新稿、批量同图两项、页面保存及换图、采纳分别在提交后丢应答并重启 | 按原草稿、批次项、页面或候选找回各自原键，成功仅一次。交付前再退出仍可发现。提交次序 8 后的编辑 9 保留。 |
| C01 · PI-09 | 已受理、事务提交前退出，独占恢复证据齐全 | 查到明确未提交，无新版本。允许新号确认并成功，旧号不再执行。 |
| C01 · PI-09、24 | 旧事务或库未核清，另测已发出的 AI 请求 | UNKNOWN 继续保护，恢复条件满足后仅终结可证的本地操作。远端推理次数不增加。 |
| C01 · PI-09 | 先查无记录、再读失败，随后恢复查询 | 前两次不重提，最后取回原终态，交付确认可幂等重试。 |
| C01 · PI-01 | 新项目初始化不明且无会话 | 启动发现原目录与键。已提交可打开，确定未提交可重新确认，目录失联继续待查，无重复项目。 |
| C01 · PI-06、09、25 | 成功后重复提交同键同内容，另测改内容 | 返回原 Binding 或候选，已消费准备不妨碍重放，变更意图报 OPERATION_MISMATCH。 |
| C02 · PI-05、19、31、34 | 同图两格并存上游变更、停用问题。首次缺图，反复预览、导出预检与重开，再修复复查 | SRS-C16、T12、T14 每一在用成稿本轮一项 BROKEN，保留两格及间接路径。仅解除已消除的失效。再坏另记一轮。 |
| C03 · PI-03、04、15、16、18 | 资产已有 5 版，切回 4，暂存、对照再恢复另存 | 摘要先显示当前 4、总数 5，另存后为 6、6。原编号不变，历史降序，实际输入仍按原版标号。 |
| C04 · PI-05、07、12～14、25～27、31 | 同图准备两次，取消并重复释放第一份，第二份保存。分别保留草稿、候选、历史、读取或导出，另测准备后崩溃 | 准备号不同且共享原件。第二份只消费一次，任何保护仍在都不得误删。重开保留未决占用，仅清理已确认无主残留。 |
| C05 · PI-33 | 同名作业进入不同阶段再取消其中一项 | 按 job 区分，列表与取消结果均保留原 label。 |
| C06 · PI-16、34 | 未被引用的资产停用再启用，重放并注入回滚 | 每次实际改变各发一次 ASSET_STATE_CHANGED，管理与选材重读一致，重放和回滚零次。 |
| C07 · PI-04、07、12、15、26 | 导入、手修、普通保存和采纳分别填写一项、两项或均不填 | 详情与历史分别回读两项，自动来源正确，生成依据及位置注释不被改写。 |
| C08 · PI-09、24、26、33、34 | 两套独立夹具注入 HOLD、失败、重启及迟到通知 | 同一套读写和事件一致，另一套不受影响，真实外发为零。 |
| C09 · PI-11、32 | 服务层 K12，全局甲乙丙丁，仅甲丙关联指定脚本版。交换后另测并发更正归属且不增版 | 提交丙乙甲丁，乙丁位置不变，过期提交整单拒绝，重开仅有一个项目顺序。 |

## 12 需求追踪

表中 C、A、B 为 SRS 功能编号的简写，N、D、Q、T 分别指质量要求、数据项、决议及系统验收场景。方法以斜线分隔，同一组沿用点号左侧的类型名。**所属模块**列给出实现或联合装配位置。除 §1.1 列明的 B 端口、UI 和内部 SPI 外，业务及平台签名均声明在 `core-api`。组长负责 app、core、persistence、ui-common，A 负责 asset-editor，B 负责 generation。A、B 对内部端口的实现只注入联合用例。

| PI 与能力 | 公共接口或方法 | 所属模块 | 调用方 | SRS 依据 | 优先级 |
| --- | --- | --- | --- | --- | --- |
| PI-01 项目列表、新建、打开 | `ProjectService.recent/create/pending/creation/acknowledge/open/current` | app、core | A、工作台 | A01、N02、T18 | P0 |
| PI-02 切换、关闭与重开 | `ProjectService.open/close/pending`、`Workbench.prepareLeave`、`GenerationPort.quiesce/resume` | app、ui-common、generation | A、工作台 | A01、A11、B14、N02、N03、T08、T20 | P0 |
| PI-03 浏览与搜索 | `AssetQueryService.search/summary` | core | A、B、核心视图 | A10、C04、N08、N09、T18 | P0 |
| PI-04 读取详情与选择用版 | `AssetQueryService.detail/versions`、`VersionService.history` | core | A、B、核心视图 | A05、A08、B02、B03、B09、C04、C16 | P0 |
| PI-05 文件准备、受限读取与释放 | `ResourceService.prepare/inspect/acquire/release`、`ImageHandle.stream/close`、失效核对见 §5.2 | core | A、B、Core | A05、A09、B07、B11、B13、N06、N09、N10 | P0 |
| PI-06 名称核对 | `AssetCommandService.save/importImage/savePage`、`StructureService.saveNovel/saveShots`、`CandidateService.adopt` | core、app | A、B | A04、A09、A12、B08、B09、Q02 | P0 |
| PI-07 导入原文、素材或新画格 | `StructureService.saveNovel`、`ResourceService.prepare/release`、`AssetCommandService.importImage` | core、asset-editor | A | A02、A03、A09、Q02、Q08、N01、N06、T18 | P0，P1 A02 分章 |
| PI-08 正式保存 | `AssetCommandService.save/savePage`、`CoreParticipant.register` | core、app | A、B、联合用例 | C01、C05、A04、A05、A06、A07、A08、A12、B09、T06 | P0 |
| PI-09 保存及归档结果核对 | `AssetCommandService.receipt`、`ProjectService.pending/creation/acknowledge` | core、app | A、B、工作台 | A12、B08、B10、B14、C11、N11、T11 | P0 |
| PI-10 章节定位与整书提交 | `StructureService.chapters/saveNovel`、`AssetQueryService.detail` | core、asset-editor | A | A02、A03、A06、C05、T01 | P0，P1 A02 分章 |
| PI-11 分镜编排 | `StructureService.order/saveShots`、`AssetQueryService.detail`、`DependencyService.usage` | core | A | A07、A14、C07、T15 | P0，P1 A14 |
| PI-12 追加手修稿 | `ResourceService.prepare/release`、`AssetCommandService.save` | core | A | A09、C11、N04、T02 | P0 |
| PI-13 暂存 | `DraftService.put` | core | A、B | A11、B09、B10、N03、T17 | P0 |
| PI-14 恢复、更新基准与清理 | `DraftService.list/read/discard`、`ProjectService.pending`、`AssetCommandService.receipt`、提交时改绑见 §4.3 | core、app | A、B、工作台 | A11、A12、B09、N03、T17 | P0 |
| PI-15 历史与差异 | `AssetQueryService.versions`、`VersionService.history/compare`、`ResourceService.acquire` | core | 核心视图、A、B | C02、A12、T03、T13 | P0 |
| PI-16 切换、恢复、启停及保护 | `VersionService.switchTo/restore/setActive`、`DependencyService.usage`、启停通知见 PI-34 | core | 核心视图 | C03、C04、C16、T13、T14 | P0 |
| PI-17 引用校验与更正 | `DependencyService.correct`、正式写入校验见 §5.2 | core | 核心视图、A、B | C05、C06、A08、T07 | P0 |
| PI-18 双向追溯与使用位置 | `DependencyService.trace/usage/paths` | core | 核心视图、A、B | C07、C15、A14、B10、T01、T15 | P0，P1 A14、C15 |
| PI-19 影响清单、逐因复核与复查 | `DependencyService.impacts/paths/review/recheck`、首次登记见 §5.2 | core | 核心视图、A、B 读状态 | C08、C09、C16、N07、T02、T03、T14 | P0 |
| PI-20 计划预览与确认 | `UpdatePlanService.preview/create` | core | 核心视图 | C10、C13、T02、T07 | P0 |
| PI-21 步骤交接、执行反馈与续作 | `UpdatePlanService.list/get/feedback`、`Workbench.open`、写入携带 Write.step | core、app | 工作台、A、B | C10、C11、C14、B04、B14、T10、T20 | P0 |
| PI-22 配置与凭据 | `PlatformService.settings/configure/capabilities`、`CredentialStore.status/set/use/remove` | app | B | B01、B02、N05、Q06、T16 | P0 |
| PI-23 发起单分镜任务 | `Workbench.open`、`AssetQueryService.detail`、B 内部发起见 §6.1 | ui-common、core、generation | 工作台、B | B02、B03、B04、N05、T04、T20 | P0 |
| PI-24 任务状态、历史与恢复 | `GenerationPort.status/reconcile/quiesce/resume` | generation | 工作台、B | B04、B05、B06、B12、B14、N11、N12、T09、T10、T20 | P0，P1 B05、B06 |
| PI-25 候选登记与核对 | `ResourceService.prepare/release`、`CandidateService.retain`、`CandidateParticipant.attach`、`CoreParticipant.previous/occupy` | core、app、generation | B、联合用例 | B04、B07、B13、T04、T19 | P0 |
| PI-26 用户确认采用 | `CandidateService.adopt`、`CoreParticipant.previous/register`、`CandidateParticipant.lock/link` | app、core、generation | B、联合用例 | B08、C01、C11、C12、T04、T08、T11 | P0 |
| PI-27 候选保护与清理限制 | `CandidateService.clean`、`CoreParticipant.previous/reserve/isolate/finish/recover`、`CandidateParticipant.lock/markCleaned` | app、core、generation | B、联合用例 | B13、B14、N03、T19 | P0 保护，P2 主动清理 |
| PI-28 读写正式页面 | `AssetQueryService.detail`、`AssetCommandService.savePage` | core | B | B09、B10、C01、N01、T17 | P0 |
| PI-29 读取与调整页序 | `StructureService.order/reorderPages` | core | B | B10、D14、T05、T17 | P0 |
| PI-30 定位与逐格换图 | `DependencyService.impacts`、`AssetQueryService.versions`、`AssetCommandService.replaceSlots` | core | B | B10、C13、T02、T03 | P0 |
| PI-31 固定导出与发布保护 | `AssetQueryService.freezeExport`、`ResourceService.acquire/releaseExport`、`PlatformService.inspectOutput/publish/abandon` | core、app、generation | B | B11、C16、N04、N10、Q05、T05、T12 | P0 PNG，P1 PDF |
| PI-32 注册、定位与离开保护 | `Workbench.register/open/prepareLeave/confirm/notifyUser/showJob`、`WorkspaceTab.execute/requestLeave`、§9 提供者 | ui-common、app | 工作台、A、B | A11、A13、A14、B09、C07、N07、T15、T17 | P0，P1 A13、A14 |
| PI-33 耗时作业与取消 | `TaskManager.submit/jobs/cancel`、`Job.completion`、`JobControl.report/cancellationRequested` | app | 核心视图、A、B | B04、N08、N09、T09、T18 | P0 |
| PI-34 提交后通知 | `EventBus.subscribe/publish`、`Subscription.close`、启停见 §8.3 | app | Core、B、工作台、A | A01、C01、C04、C09、C14、B14、N02、N11 | P0 |
| PI-35 写入、迁移与平台服务 | `ProjectStorage.openExclusive/migrate/close`、`ProjectTransactions.read/write`、`PlatformService.capabilities/exportDirectory/reveal` | persistence、app | 装配方、各模块限授权范围 | A01、N01、N02、N03、N10 | P0 |

覆盖 35 项 PI、44 条功能需求、12 条质量要求和 T01～T20。39 条主干按 P0、5 条按 P1 统计。按表内分支确定首版范围，A02 的离线识别与单章导入共用提交方法，B11 的 PDF 分支与 PNG 共用冻结与发布入口，均不新增编号。B05、B06 的主动取消和手动重试属于 P1，处理迟到、核对未知、保护既有成果以及禁止重复计费请求属于 P0。P2 不作为本版开发任务。PI-23 的生成确认留在 B，调用方按正式分镜定位，不能通过工作台直接外发。原提议到 PI 的逐项映射见[清单](../design-preparation/public-interface-requirements.md)。

## 13 验证与交接

### 13.1 联合评审结论核对

| 决议 | 已确定的契约 | 核查位置 |
| --- | --- | --- |
| R1 | 稳定分批、独立状态、版本编号、资源与分次占用 | §§1、3、5.2、7、10.12，PI-03～05、31 |
| R2 | 重名可确认，过期原稿阻止覆盖 | §§2、4、6，PI-06、08、26 |
| R3 | 原操作判重、持久回执、四种结果、未知只核对与独占恢复 | §§2、3.1、6、10.11，PI-01、02、09、24、26 |
| R4 | 新稿身份、编辑次序、正式基准与 P1 会话撤销 | §§4.3、9，PI-13、14、32 |
| R5 | A 离线分章、Core 组合保存，图片按真实格式逐项登记，手修独立追加 | §§3.3、4、11.3，PI-07、10、12 |
| R6 | 项目全局分镜编排与并发依据，新页与末尾登记同事务 | §§4.2、7，PI-10、11、28～31 |
| R7 | 15 个入口，B 内部生成和调用记录由 B 维护 | §§1、6、9、12 |
| R8 | 组长装配，采纳共同提交，首版保护候选，清理互斥与恢复留作 P2 | §§6.2～6.3、10.6～10.7，PI-25～27、35 |
| R9 | JDK 值类型、轻量分页与事件、有限错误类别。取消保护和结果核对保持 P0 | §§1～3、8、11、12 |

**冻结前声明检查（2026 年 12 月 23 日）。** 提取 24 段 Java，共 158 个公开类型（94 个 record、31 个枚举、33 个接口）。JDK 21 按模块编译通过，core-api 限用 java.base，UI 使用真实 JavaFX 21。按概要设计图 2 临时建立八模块 Maven 工程，A、B、Core 和 app 的四组调用样例通过离线 test-compile。仅验证声明、调用类型与编译依赖。§11 的故障、业务和运行期验收仍待实现后执行。

### 13.2 仍需技术验证

以下是待实测项。结论记录环境、输入规模、可重现步骤、结果与失败处置。接口先使用 Window、进度、能力标识和资源句柄，不能假定远端支持查询或取消。

| 事项 | 负责人 | 验证目标和影响范围 |
| --- | --- | --- |
| 分批大小、缩略图缓存容量 | 组长、A，B 配合 | 长文、多版本、大图和重复滚动下量首次反馈、内存、命中与回收。验证缺图不会被缓存遮蔽。PI-03～05、31，T18。 |
| 线程池、并发与队列上限 | 组长，A、B 配合 | 在 Java 21、JavaFX 21 上验证多选串行导入叠加读取、切换和取消，观测 UI 响应、写入串行及释放。PI-02、07、24、33、35。 |
| 暂存间隔 | 组长、A、B | 连续输入、停顿、慢写及强制中断下，对照可恢复次序和负载。PI-13、14、32，T17。 |
| 本地中断与资源保护 | 组长，A、B 联测 | 在目标平台对创建、保存、候选登记和采纳分段中断，实测独占恢复及未提交证据。并发准备、同图多处引用与断流后检查无误删、无重复问题。PI-01、05、09、19、25～27、31。 |
| 真实服务与模型 | B 牵头，组长核准 | D1～D2 以文档或受控传输核实具体服务、协议、鉴权与凭据库、请求和响应结构、单图限制与返回方式、轮询依赖、超时、失败和未知、调用记录与防重计费。未指定则列阻塞，不适配单图直返即重估并提替代端点。PI-22～26，T16 另行授权，未经批准不得付费或发送项目素材。 |
| 服务核对与安全离开 | B、组长 | 区分可查模拟与无查询直返端，按 §6.1 验证持久未决、独立任务与本地停稳。真实结果未核实不报成功。PI-02、24～26，T08、T09、T11、T20。 |
| Windows、macOS 原生凭据 | 组长、B | 两端打包后实测设钥、重启、换钥、失效、拒绝、删除与日志。不可用时保留离线能力。PI-22、23，T16。 |
| PNG 画布（PDF 另列 P1）、边距、字体、输出分辨率与文件命名 | B、组长 | 用两平台查看器核对中文、图幅比例、页序、样稿标识、覆盖及中断保护。PI-28～31，T05、T12。 |

### 13.3 概要设计 v1.1 同步核对

概要设计 Markdown 与课程 Word 版按原节次同步，保留初版出处和技术实测边界。

| 对应位置 | 已同步内容 |
| --- | --- |
| 扉页、§1.2、§14.1 | SRS v1.2、七项业务功能、44 条需求及 A02、B11 条内 P1 口径。 |
| §4.2～4.3、§11.2、§14.3、§14.7 | 单章 P0 与离线分章 P1 共用整书提交，A03 组合快照，六个分章分支。 |
| §5～6、§9.4 | 版号与总数、两类备注、资源分次保护及首次失效登记、全局分镜、草稿次序、新页末尾登记、页序与固定导出。 |
| §7～9 | 正式契约与平台入口、回执和恢复、采纳联合事务、候选保护、外部未决与安全离开、工作台任务名称与启停通知。 |
| §11～12、§15 | 测试替身、两份模块分析来源、联合评审结论和待实测事项。 |


### 13.4 并行工作的起点

当前没有阻塞三人并行搭建骨架的公共接口决策。签名与状态语义可以用于详细设计，实测参数仍留在各模块配置或内部策略中。变更公共契约需说明受影响的 PI、SRS、调用方和回归样例，由组长统一确认。

1. **组长**先按概要 §3.1 建八模块编译边界，提取纯 Java 声明、UI 注册和可控替身。先验证同一项目内的查询、一次保存、一次失败与一次跨重启的 pending、receipt、acknowledge 核对。联合用例重点验证事务回滚、拒绝新清理和重启查回。
2. **A**按 PI-01～14、18、32 完成编辑端详细设计。先用替身走 TXT 单章和手工改章、正式稿冲突、交错暂存与重开。**B**按 PI-22～31、32 完成任务、候选和导出详细设计，先用模拟服务验证两次单图所得候选仅采纳一张、单格替换和固定输入。
3. 三方先联调 T02 的断网链路，再做 T08、T11、T17、T20 的会话与故障恢复，随后按 §11 补齐其余场景。真实服务和跨平台结果单独记录。D7 验两链，D10 核全部 P0，D11 验发布包和归档。
