# PanelWeft 模块 B 测试设计与实现计划

**Maven 模块：`generation`（`org.panelweft.generation`）**
正式版 v1.1　｜　原作者　张赵翔（模块 B）　｜　组长统一定稿　｜　冻结日期：2026-12-25
基线：SRS v1.2、概要设计 v1.1、公共接口契约 v1.1、详细设计与测试及开发计划 v1.1。PR #9 正式 v1.0 保留为历史，PR #10 修订执行范围，公共声明不变。
历史稿：2026-12-24 v1.0 初稿；2026-12-24 v1.1 评审稿 按 PR #6 评审 B-D05/B-D07 修订夹具可执行性标注、四态断言、T24、工时与 11 天排期。
**状态：设计用例与计划，未执行。** 以下“预期结果”是待实现的验收条件；不得写成已经测试通过。测试结果须在对应 PR/提交中另记环境、命令、日志与真实/模拟边界。

## 1　测试范围与环境

### 1.1 范围与追踪约定

覆盖 F06（B01～B08、B12～B14）与 F07（B09～B11）。正文 B-DD-T 编号简称 T，表内关联列的系统 T 指 SRS §7。P0 验证单次单图、候选保留、基本排版及 PNG，含未知不重发、迟到隔离、关闭保护和 T20 独立续作。主动取消、手动重试、PDF 各自的正向分支属 P1，候选清理、并发多图和远端自动恢复属 P2。延期项单列，不计入 P0 完成数。

共 27 个测试编号（`B-DD-T01`～`B-DD-T27`），同号变体分开记录结果，与 `detailed-design.md` §2.3 对应。每个用例须同时核对**可观察结果**：正式记录/版本/版本号、回执（`Receipt.key/versions/changed`）、操作次数/`Counts.calls`、事件列表、资源占用释放、草稿 `Draft.head().sequence()` 与 `Draft.edit()` 或 UI 状态，不只查提示文案。未运行的项目保留“待验证”，不得以模拟结果替代 T16。

### 1.2 测试分层、夹具与当前可执行性

下表是**目标证据层**，不是“现在已有这些夹具”的承诺。当前实际能跑的部分和缺口逐项列在 §2.1，评审后不得再把待扩能力写成可运行 M 层。 M 表示公共夹具验证，须区分当前可用 C 与待扩 F。B 自建替身只验本模块分支，另记 B。I 表示真实集成层 G，应用联测 A 和授权真实外发 R 另记。

| 目标层 | 使用对象 | 能证明什么 | 本层使用的替身/限制 |
| --- | --- | --- | --- |
| **单元（U）** | 纯算法：状态投影/重试判据、发送证据分类、Prompt 组装/版本冻结、`PageLayoutModel`、等比适配坐标、`ExportSnapshotComparator`、金额格式化 | 边界、纯函数正确性；不替代持久化契约 | 无 I/O；固定 `Clock`、图尺寸；不访问真实网络 |
| **当前公共夹具（C）** | 直接使用 main `06cd68f` 的 `ContractFixture = new InMemoryContractFixture()` | 只有其已实现路径上的局部契约回归，不能证明真实提交/崩溃/文件恢复 | `f.reset()`；真实 PNG/JPEG 解码、文本保存、部分候选与故障；具体见下 |
| **B 自建替身（B）** | B 测试源集的 `ControlledImageProvider`（可控受理/单图直返/丢包/迟到/丢响应）与按 `core-api` 接口自写的窄替身（如 fake `PlatformService`、`CredentialStore`、`UpdatePlanService`、`StructureService`、`DependencyService`） | B 自己的状态机、分支、幂等、忙时拒绝、清理禁用断言；**不代表公共 Core/app 行为已实现** | 仅测试源集；不新增生产接口、不改签名、不把替身合入 main；mock 真实调用数为 0 单列 |
| **待扩公共夹具（F）** | 需组长在 `test-support` 加的可控公共行为，例如页/换图/页序、计划及 `Write.step`、拒绝清理、凭据/平台能力、导出 lease | 跨模块契约行为在公共夹具下可回归；扩展前只能列阻塞，不能当成可运行 | B 提交缺口清单与期望断言，不自行冒充公共夹具；`M` 级别在扩展完成并验证前标“待扩” |
| **真实 Core/持久化（G）** | 真实 Core、`persistence`、`ResourceService`、`DraftService`、`UpdatePlanService` 接临时项目 SQLite | 事务、回执、草稿改绑、真实文件释放、提交/重开恢复 | B `ControlledImageProvider`；临时项目目录；当前真实 Core 业务实现尚待组长接入，不能以公共内存夹具代替；实际执行待条件 |
| **应用联测（A）** | app 工作台、联合 `CandidateService`、`TaskManager`、`PlatformService`、`EventBus`、`WorkspaceTab` | T04/T16/T08/T11/T17/T05/T12/T14、T10/T19/T20 的跨模块链路、焦点/离开保护、资源与事件 | JavaFX/真实 Core/临时导出目录；真实网络仍关闭；未具备时标待联测 |
| **人工/授权验证（R）** | T16 真实供应商、Windows CredentialStore、PNG 跨平台输出 | 只在授权环境、经用户同意并记录授权范围的情况下确认真实边界 | 不把真实密钥写入日志/仓库/报告；当前全部**未执行** |

**当前公共夹具实际能力（main `06cd68f`，据 `docs/development/project-initialization.md` §5、`FixtureState.next` 与各 Fake 实现）**：

- 可测：`projects()` 的 recent/current/会话内 pending/acknowledge 与 `reopen`；`queries()` 的 search/summary/detail/versions（小型标准项目）；文本资产/图片导入等 `commands()` 部分；文本 `drafts()`；真实小型 PNG/JPEG 的 `prepare/release`、`acquire` **仅 `ORIGINAL/PREVIEW`**；`candidates()` 对**同任务 attempt=1、ordinal 1..2** 的 `retain`，以及**新画格且原分镜未变化**的 `adopt`；`events/tasks` 的同步通知与部分本地作业操作。
- 明确未实现：`structures()`、`versions()`、`dependencies()`、`plans()`、`credentials()`、`platform()` 六项服务；`commands().savePage/replaceSlots`；`queries().freezeExport`；`ResourceService.acquire` 的 `EXPORT` 及 `releaseExport`；`CandidateService.clean`；`DraftService.put` 非文本（`PageEdit/Swap/PageOrder`）路径；`Write.step`；候选重绘、过期确认或清理。
- 当前 `fixture.next` **实际接受**的注入对：`AssetQueryService.search`（EMPTY/READ_FAILURE/HOLD）、`DraftService.put`（HOLD，仅文本路径）、`AssetCommandService.receipt`（NO_RECORD/READ_FAILURE）、`AssetCommandService.save/importImage`、`CandidateService.retain`（ROLLBACK/LOST_REPLY/HOLD/CRASH_BEFORE_COMMIT）、`CandidateService.adopt`（ROLLBACK/LOST_REPLY/HOLD/FAIL_B_LINK/FAIL_CORE_COMMIT）、`ProjectService.open`（UNTRUSTED，供 `reopen` 消费）、`ResourceService.acquire`（MISSING_FILE/RESTORED_FILE）。`NEW_ORDER` 等枚举存在并不等于任何方法能注入；未列出组合调用 `next` 会抛 `UnsupportedOperationException`。
- `Counts` 取前后差：`versions/issues/adopted/holds/calls/candidates/successReceipts`；`reset()` 后标准项目只有一个小型初始子集（一个角色、一个分镜）。**B 内部 provider 实际调用计数**与公共 `Counts.calls` 分开报告；模拟只证明可控调用次数，真实外发仍要求 0（未授权时）。

### 1.3 初始数据与固定时钟

以下为目标数据。当前公共夹具 `reset()` 只预置角色林遥和分镜末班车。按用例另建数据，页面及计划须用 B 替身或真实联测环境。标准项目《末班车的徽记》目标状态为已保存分镜（如甲、乙等）及角色/场景文字具体版本、至少两张可读 PNG/JPEG、可继续用版/旧页及其页序；无未决会话旧响应。每个用例 `reset()` 后独立取 `Session`，生成 `TaskId/CandidateId/OperationId` 用测试 seeded 的确定性 UUID，但生产代码不得依赖种子。时间用固定 `Clock`，`confirmedAt`/`createdAt` 可断言。对 HOLD 冻结的不是睡等时间，按 `Query.request`、`DraftId.value` 或 `OperationId.value` 的精确键释放，超时只作为测试失败而非业务判断。

### 1.4 通过门槛与证据

1. P0 主链路每条至少 U/M/I/A 中一层执行，跨模块的至少 I 或 A；所有故障分支能对应实际断言。
2. 任何会创建正式版本的测试必须断言前后 `Counts.versions`、`issues`、`adopted`、`candidates`、`successReceipts` 的差值，无 `Counts` 的真实层对照持久化及查询结果取得同口径差值；任何外发用例断言实际推理计数和调用表、不把模拟当真实。
3. 资源测试必须在成功、失败、取消、异常路径都断言 handle 关闭/lease 释放/占用差；拒绝清理后断言未误删共用原件。
4. 测试输出只记安全摘要；不打印密钥、原始服务报文、完整正文。未执行写“待验证”；失败保存脱敏诊断，不能改断言迎合实现。

## 2　测试用例表及 SRS/PI/T 追踪

> 下表“注入/步骤”中 `U/M/I/A/R` 是**目标验证层**；当前实际可执行性与缺口仅以 **§2.1** 为准。测试方法的具体 Fixture 注入名来自 §1.2；B 内部故障由 `ControlledImageProvider` 的受理、直接响应、迟到、流中断开关控制（测试源集实现，不污染公共 `ContractFixture`）。

| 编号 | 关联需求及 T/PI | 前置数据 | 步骤或故障注入 | 预期结果及可断言状态 | 需求优先级 |
| --- | --- | --- | --- | --- | --- |
| **B-DD-T01** 服务设置、密钥与排队换钥失效 | B01、B03；PI-22、05；N05；T16 | 两个 `Endpoint`（真实/模拟）、凭据初始已设、能力测试结论；一个任务已确认 QUEUED 尚未出队；另设无钥/`use` 失败分支 | 配模型/地址/启用，核对 revision 与模拟/真实隔离；真实 `set` 后 `use` 只借临时 `char[]`；排队后分别 `set` 换钥、`remove` 删钥、改端点/禁用；再让调度出队；另在 `use` 中令授权失败 | settings 只含非敏感字段；`status` 不返回密钥；换钥/删除推进 revision 并使旧能力结论/预览失效；出队复验发现 revision 或 enabled 变化→`gen_send_intent=CONFIRMED_NOT_SENT`、零 `gen_call`、零实际调用、无重发，用户重测/重预览；`use` 失败（未形成传输请求）同样零调用；旧钥不可用，无常驻 char[]、无明文入日志/库/候选；失败不切换存储状态（目标层：B 替身、F 平台/Credential 夹具、R 授权）**P0** | P0 |
| **B-DD-T02** 连接测试与能力未知 | B01、B02；PI-22；N05；T16 | 模拟正常；受控传输替身分别模拟单图直返、仅异步、外链、多图和无安全探针；无效地址、无密钥、测后配置改 | 调 `ConnectionService.probe`（用安全不发送创作内容的请求）；模拟未提供进度/费用时；改 `ServiceSetting.revision` 或凭据 | 测试只显示已核实能力+时间；未证实画幅/记录/进度/取消为 `UNKNOWN/NO` 不可选；配置/换钥后旧结论失效必须重测；无密钥/拒绝/限流分别给安全错误且无创作文字外发；`ProviderCapabilities` 不虚构，失败不改旧设置；需轮询、外链或不能限制单图即列阻塞并重估，真实 HTTP 未授权不执行（R 待授权）**P0** | P0 |
| **B-DD-T03** 上下文与预览冻结 | B02、B03；PI-04、23；T04/T16 | 已保存分镜；角色/场景多版本（含停用/不可读之一）；未保存草稿 | 从 `Location(View.GENERATE,exact=shotRef)` 进入；选版本读 detail；改角色版/提示词/参数/模型；观察 draft 不写正式 | 只能选 `Purpose.GENERATE` 可读具体版；草稿不改源稿/无新正式版本；最终 `prompt` 非空、出处逐项可追，超限不截断；任一上下文/参数/服务变化旧 Preview/确认失效；`GenerationSource` 只会使用确认版（不是当前版）；未选参考图字节绝不进请求（U、M、I；ControlledImageProvider 不收到字节）；另造无 `exact` 的 GENERATE、只带 plan 或只带 step、分镜非已保存正式版/草稿，均应拒绝且不建任务、不调用 provider**P0** | P0 |
| **B-DD-T04** 首次确认幂等、先落盘再外发 | B03、B04；PI-23、24；T04 | 已确认 Preview，模拟能阻塞受理；固定 OperationId/TaskId | 两次同一确认号提交；用 B 测试闩锁阻塞首事务/外发前；同号不同 prompt/参数的再次请求；另用不同确认提交独立项和数量 2；检查 `gen_task/gen_attempt/gen_send_intent/gen_call` 时点 | 首次仅 1 task/1 attempt，重复同号同内容返回原 TaskView，无新任务/调用；同号异内容 `OPERATION_MISMATCH`；调度读取前任务/attempt 已持久；调度领取前 `TaskView.state` 为 QUEUED；Provider 受理前崩溃不出现确定成功；忙时拒绝第二项，不排队；非法数量预检拒绝，两者均无额外调用（U/M/I：`ControlledImageProvider`，B 测试闩锁）**P0** | P0 |
| **B-DD-T05** 离线模拟单图与候选审核 | B04、B07、B12；PI-24、25、05；系统 T04/T16 | 已存分镜，无网络或密钥。分组直返正常单图、坏图和错误多图 | 独立确认一次，收齐原图后 `prepare→retain`，核来源、尺寸与放大预览。选择不采用后重开 | 正常一条模拟调用，唯一 `CandidateId`、序号 1、available=1、SUCCEEDED。`GenerationSource` 与原任务、尝试、服务、分镜、输入、原画格、参数、提示词及时间一致。候选及原图保留，无正式版本，零网络与凭据调用。异常响应不计可用、不采纳、不重发，已收齐字节受保护 | P0 |
| **B-DD-T06** 发送与远端结论分别核对 | B06、B04、B12、B14；PI-24；系统 T09/T16/T20 | Task/尝试 1 已落盘，服务无查询能力 | 分别在 PREPARED 未领取、SENDING 无发送证据、确认已发但未得执行结果时崩溃。另注入明确拒绝、已知计费和查询读失败。重开并两次 `reconcile(session,task,1)` | 旧执行已停且确定未发才记 CONFIRMED_NOT_SENT，零调用。发送不明留 UNKNOWN、不插调用。证实已发至多一条关联调用，远端未明保持 UNCERTAIN。拒绝须有确定证据，读失败不改原结论。实报费用保留，缺失显示未知。无推理重发、无主动轮询，无以本地回执推断远端失败 | P0 |
| **B-DD-T07** 排队取消 P1：零调用 | B05；PI-24；T09 | 一个任务在 QUEUED 尚未被 worker 领取；Provider 计数 0 | 在 dispatch 前确认新 OperationId 取消；重复同一确认；再让 scheduler 尝试领取 | Task/attempt=CANCELLED，`Counts.calls`/provider 调用 0，无候选/无正式版本；重复取消不新增记录；迟到 scheduler 不再外发；操作/回执/状态一致（M/I）**P1** | P1 |
| **B-DD-T08** 运行中取消、不支持能力、迟到响应 | B05；PI-24；T09/T16 | Provider 分别声明 `canCancel=YES/NO/UNKNOWN`；可控延迟返回，已有部分失败/成功分支 | 运行中取消 YES：CANCELLING，等确认；NO/UNKNOWN：不得宣称取消；确认后 provider 迟到成功；取消先于成功/成功先于取消 | YES 确认且无成功候选→CANCELLED，取消后迟到不入候选；成功先到→保留实际结果；NO/UNKNOWN 保持原/不确定不虚假停止/不承诺停计费；本地 `TaskManager.cancel` 不等同远端取消；不生成新推理；实际调用记录与已报告用量保留（M/I/R：真实取消待授权）**P1 分支；迟到隔离/调用计数真实性为 P0 保护** | P1（P0 保护另验） |
| **B-DD-T09** 确定失败后的手动重试 | B06、B04；PI-24；T09/T10 | 最新 attempt 的 `remote_outcome=FAILED` 或 `CANCELLED` 且从未确认成功/无成功候选、原输入可读；另造 `remote_outcome=SUCCEEDED,delivery_state=FAILED_RETRYABLE`、`UNKNOWN`、`NOT_SENT`、RUNNING、SUCCEEDED 禁止分支 | 费用提示后新 OperationId retry，同号重放；在 UNKNOWN/RUNNING/SUCCEEDED/配置 NOT_SENT 调 retry；改 prompt/params 再 retry；构造“服务成功但本地交付/retain 失败”后再点重试 | 仅允许最新 remote_outcome∈{FAILED,CANCELLED} 且无成功候选时建同 Task 的 attempt+1：原 TaskId、task_inputs/prompt/Endpoint/Parameters/originalFrame 不变，`retry_of` 正确、`operation_id` 唯一、新意图 `call_no=1`；同号只增一；其它状态均 `STATE_CONFLICT` 且无新 attempt/intent/call；`SUCCEEDED` 的落地/保留失败只能核原本地结果、**原推理调用数保持 1、重发次数 0**；改输入必须新 Task；原失败/旧调用保留（目标层：B 替身、G 真 SQLite）**P1** | P1（未知禁重发另验 P0） |
| **B-DD-T10** 单图落地中断与本地恢复 | B04、B06、B12；PI-24、25；系统 T09/T10 | 1 次已确认成功推理，1 条调用，固定候选身份与暂存位置 | 分组模拟半截 `.part`、完整图改名后未更新索引、TEMP_READY 后预算不足、retain 丢回执及正式保留后重启。逐组两次重开，检查原字节摘要、任务与回执 | 成功事实不因本地失败被覆盖。残片不作候选，完整字节按原身份核实保护，只续本地准备。原键未明不重复 retain，核实已成只一份占用。没有可信原图则说明不可恢复，禁止以新请求补图。调用恒 1、重发和远端取回均 0 | P0 |
| **B-DD-T11** 采纳正式归档与联合回滚 | B08、B07；PI-26、09、21、06；T04/T08/T11 | 可读候选（新画格或重绘）、已确认无冲突；正常/`FAIL_B_LINK`/`FAIL_CORE_COMMIT`/`ROLLBACK` | 调 `CandidateService.adopt(write,Adoption(...))`；分别在 B 关联、Core 提交、最终提交注入失败；成功后检查页旧图 | 成功：**仅一**正式画格版本（由回执版本号定位），同事务候选=ADOPTED 并关联该 Ref、资源保护/问题/必要时计划结果/Receipt 同时成立，版本数+1 且 receipt 一次；失败两路径候选仍可用、无半注册/无成功事件；官方 `adopted`/successReceipt 前后差符合回滚；正式页不自动换图；未采用时无新版本（A/M/I：`ContractFixture` INSERT）**P0** | P0 |
| **B-DD-T12** 首次采纳原观察值与双重变化/结构冲突 | B08；PI-26、04、09；T08/T11 | 候选的 `GenerationSource` 固定为角色 V1、分镜 S1、`originalFrame=F1`；等待期间现行输入变 V2、目标变 F2，另造后续再变及同名画格/普通结构冲突 | 首次**不用** summary 的现行值替换输入：`observedInputs` 逐项取 `source.inputs.input` 原顺序（含分镜），`expectedFrame=source.originalFrame`；第一次 adopt 由 Core 返回 CHECK；分别测试取消、用户确认后新 Write+Evidence 更新为 V2/F2、再次变化、`STRUCTURE_CONFLICT` | 首请求必为原 inputs/F1（新画格 expectedFrame=null）；CHECK 不写版，`Problem.differences` 同时列输入/目标两类；`matches` 覆盖重名；确认继续用新 OperationId+Evidence(prior,token)，仅把观察值更新为 token 绑定现行值，`GenerationSource` 原 inputs/originalFrame 始终不变；再次变更再 CHECK，旧 token 不复用；结构冲突不靠 Evidence，须重读基准/计划另确认；成功前不自动换页/清问题（目标层：B 替身；F/G/A 真 Core/联合用例）**P0** | P0 |
| **B-DD-T13** 采纳丢回执/未知与候选锁定边界 | B08、B14；PI-26、02、09、24；T11 | 已提交 adopt 但响应丢失；原操作 pending；另有确定 FAILED、`NO_RECORD`、`READ_FAILURE` 分支；检查事务回滚/提交后的候选状态 | 注入 `LOST_REPLY`，`reopen`；`ProjectService.pending` 找原键，`AssetCommandService.receipt(Query,OpKey(原ADOPT))`；另注 `NO_RECORD`、`READ_FAILURE`；另测确定 `FAILED`（候选不可读/已清理/来源不全）与 `CHECK` 冲突对照；事务前/提交后崩溃窗口；不再次 adopt | 真正 `NO_RECORD`＝**外层 OK、内层问题/PENDING（UNKNOWN）**；`READ_FAILURE`＝**外层 FAILED/PERSISTENCE_ERROR**；两种都保留原操作、未交付项和候选，不重提/不清 pending；丢答成功分支读到原回执并落实后才 acknowledge，CHECK 和确定 FAILED 也在落实后按原状态确认；成功提交但丢应答→重开同 Receipt、唯一版本且候选 ADOPTED；回滚→候选仍 AVAILABLE；不存在提前持久 `ADOPTING` 卡死；确定 `FAILED` 无成功版本/事件，已清理项不复活，不可读项只展示原因，来源缺项可查看但禁采纳，`CHECK` 冲突按证据重确认，二者不混；成功后 event 一次、不重推理、不新建 OpKey、不换页（目标层：C 当前公共夹具可测模拟 LOST_REPLY/ROLLBACK/FAIL_B_LINK/FAIL_CORE_COMMIT/回执读失败；过期/重绘/真实联合事务待 F/G/A）**P0** | P0 |
| **B-DD-T14** 拒绝主动清理，保留历史和原件 | B13、B14、B07；PI-27、05、25；系统 T19 | 未采用、已归档、共享或在读的候选，另备旧清理键及不可信隔离样本 | 不采用后重开，检查 UI 和候选历史。绕过 UI 提交新清理，复查旧键与未决项，检查原件和占用 | 无清理入口。旧键优先按原请求核对，未决保持保护。新清理 FAILED/STATE_CONFLICT，不隔离、不改候选、不发成功事件。全部原件、引用、历史和调用完整。旧隔离无法核实时拒写，禁止猜测复原或误报 BROKEN。成功清理及中断复原另列 P2 | P0 |
| **B-DD-T15** 单/双格、页面草稿身份与保存 | B09；PI-28、13、14、04；T17/T01 | 保存两张以上画格版本（旧/新可区分）、非空页名；新页和已有页各一；已有草稿 sequence=2 | 组 `SINGLE(FULL)` 与 `STACKED(TOP,BOTTOM)`；新稿 seq1 暂存→刷新/重开→恢复 seq2→继续编辑 seq3；正式保存带同一 DraftId 的 `Write.submitted`；新页 orderRevision、已有页 base+linkRevision 两路；双→单 keepFrom/单→双保原图；恢复后比对 base | 草稿不建正式页/不影响版本；新稿 DraftId 只在真正新建时生成；刷新/恢复/普通保存延续同一 DraftId/sequence，**恢复不从 1 重置**，下次至少已存+1；新页仅末尾增一次、首版/逐格引用/页序/revision/receipt 同事务；已有页不改页序；缺槽/缺图/空格阻止正式；keepFrom 由用户明确保留实际版；冲突保留输入；`ROLLBACK` 无孤页；binding/sequence 正确（目标层：U 几何/模型、B fake；F 页草稿/页命令、G/A）**P0** | P0 |
| **B-DD-T16** 页面保存四态、保存后继续编辑、离开保护 | B09；PI-28、09、13、14；T17 | 页面草稿 seq8/9；保存期间新输入；可构造旧序、重名/结构冲突、丢回执、读失败；dirty tab | 用 submitted seq8 保存期间编辑 seq9；收到回执再暂存；构造 CHECK（重名/版本/结构冲突）、FAILED、UNKNOWN、读失败；关闭调用 requestLeave 后取消/放弃/保存 | 保存 8 成功不丢失/不覆盖 9；9 仍 dirty 同 DraftId 绑定新基准，下条 seq 延续；旧 seq8 迟到不覆盖/不复活；CHECK 保留输入、重读后用户确认；FAILED 保留草稿；UNKNOWN 查原 receipt 不重提；读失败保留本地草稿；取消离开保留 dirty，明确 DISCARD 仅 through 指定 seq，保存成功后再检查新输入；不把 `STRUCTURE_CONFLICT` 当普通 FAILED（目标层：B fake；F 页面/故障注入、G/A）**P0** | P0 |
| **B-DD-T17** 页序整序、页序冲突 | B10；PI-29、19、34；T05/T17 | 项目至少 3 页 `Order(PAGES)` 当前 revision；同一项目另一操作先改顺序；PageOrder 稿已有 DraftMark | 用编号列表和移动按钮调序，核选中页预览；暂存 PageOrder 后提交 `Write.submitted`；注入/模拟 `NEW_ORDER`；重复提交同号；`ORDER_CHANGED` 后重读；检查页面版本 | 成功只改 order.revision/member 顺序，`Counts.versions`+0、页面版本不动；`Write.submitted` 的稳定 DraftId/sequence 与草稿一致，恢复同 ID；新页末尾只在 savePage 登记；旧 revision→STRUCTURE_CONFLICT（CHECK）无写、保留本地列表、重读后用户再确认；不存第二份顺序表；事件不触发自动重排；同号重放原结果（目标层：U、B fake；**F/G/A**；当前公共夹具无 StructureService/`NEW_ORDER` 不支持）**P0** | P0 |
| **B-DD-T18** 逐格换图与同图多位置 | B10；PI-30、19、09、04；T02/T03/T05 | 页面双格上=甲1、下=甲1（同帧同版），另有新版甲2；另一个未决 CHANGED 原因；已暂存 Swap | 只选上格 SlotChange(original=甲1,replacement=甲2)，下格仍用原图。另测对其他原问题显式提交决定；用同一 DraftId 的 `Write.submitted` 调 replaceSlots；构造新旧/结构冲突；不选择任何无替换 | 只上格换甲2、下格仍甲1，新页版+1；未选/未确认位置不推断复核，另一 Issue 保留；`otherDecisions` 只来自原 Issue 的 revision/choice/reason；无效替换不增版；CHECK 展示 differences 并保原页/历史问题；成功后旧页仍甲1，B 不重写/删引用；草稿同 DraftId/sequence（目标层：U、B fake；**F/G/A**；当前公共夹具无 replaceSlots/Swap draft/impacts 或专用页面版本样本）**P0** | P0 |
| **B-DD-T19** 固定导出预检、样稿与缺图 | B11；PI-31、05；T05/T12 | 2～3 页可读；分别有空槽/缺原件/未决问题；`freezeExport` 可得 lease | 从 `PageRange` 全部/连续子范围调 `freezeExport`；预览逐页 acquire；对 `MISSING_FILE`/坏图/空槽；`sampleRequired=true` 用户拒绝/同意；无问题 | 冻结页序/页版/版式/逐格用版一致；空槽/缺图/不可读定位且整批阻止（样稿也阻止），无发布；读取不用缓存；预览后关闭 handle+releaseExport；有未决需单独样稿确认，拒绝零输出，同意才标样稿；正式/样稿文件名/UI 区分，不强制水印；范围外/越界返回错误（M/I/A）**P0** | P0 |
| **B-DD-T20** 确认后并发变更、覆盖与部分发布 | B11；PI-31、05、35；T05/T12/T14 | 已预览对应 snapshot；确认启动前/中另开操作换图、调序、新增页；目标文件已存在；发布第 2 个文件失败 | 在 preview→confirm 间换图/改 order；重新 freeze 比较；确认覆盖/不确认；让多 PNG 中某个 publish 失败；检查临时/最终目录 | 任何 order/pages/refs/problems 变化→释放本次 lease、刷新再次确认，不能沿用旧确认；导出期间并发换图/调序不改当前 PNG 结果；已有文件无明确覆盖不写、旧文件仍在；未发布临时 `abandon`；部分 PNG 只报已发布项，不把整批标成功；所有出口释放 lease/句柄（M/I/A）**P0** | P0 |
| **B-DD-T21** 导出句柄、取消与异常释放 | B11；PI-31、33；N09/N10/T12 | 多页大图；可阻塞 acquire/渲染；注入异常/取消/重复释放 | 等待单图句柄时取消；某页解码异常；成功结束；两次 releaseExport/重复 close；`TaskManager.cancel` 运行中 | 所有路径终于关闭 `ImageHandle` 并释放 lease；重复释放幂等；取消后不 publish 未完成临时文件，已发布实际结果不撤销但如实报告；缺图/错误不调用发布；不因 `TaskManager` 完成断言导出成功；内存不累积全部页面位图（U/M/I）**P0** | P0 |
| **B-DD-T22** 用量、发送意图/实际调用、历史与混合币种 | B12、B14；PI-24、25、34；T09/T10 | 五组独立任务，①排队换钥后未发 ②发送不明 ③正常模拟 1 张候选 ④真实模拟返回缺用量/两币种 ⑤失败已有用量；标记不采用后再查 | 按任务编号或状态查 `gen_send_intent`、`gen_call`、`TaskHistoryQuery`、`UsageViewMapper`；对 ①/②断言确认调用/待核对分开；模拟 vs 真实；缺字段；重启后重查 | ①未发意图不插 `gen_call`、确认实际调用=0、重发次数=0；②SENDING 无证据意图 UNKNOWN 单列、不记已确认调用，证据出现后至多一条 `gen_call`；③每确认实际调用恰一条，candidates 与调用关联；④缺失→未知不写 0、币种分列、模拟不计真实；⑤失败保留已报告用量，不采用不改写原成功调用；`JobState`≠`TaskState`；历史稳定、读失败保旧列表（目标层：U/B 替身；C 能核部分 candidates/Counts；G/A/R）**P0** | P0 |
| **B-DD-T23** 项目切换、quiesce/resume 与旧回调 | B14、B04；PI-02、24、34；T08 | 当前项目有 QUEUED/RUNNING/UNCERTAIN 任务及未保存页面草稿；另开项目 | 调 `quiesce(session,false/true)`；HOLD 旧 query 后切换；切换失败恢复原 session；回原项目 resume/reconcile；释放 HOLD；关闭标签后事件投递 | 未停稳或未确认离开时 FAILED/STATE_CONFLICT。事务、文件和作业收尾且原证据已保存，告知并确认后即使不可远查也可成功。切换失败 resume 原会话，成功后旧响应不得写入，返回原项目只核本地证据，未重发。无跨会话通知或旧 UI 覆盖，订阅幂等释放。外部未知详见 T27 | P0 |
| **B-DD-T24** 计划内生成、页面保存与换图恢复 | B03、B04、B06、B08、B09、B10、B14；PI-21、23、24、26、28、30；SRS T10，Core J15、S10 | 甲生成、依赖甲的乙双格页、独立已完成的丙。乙两格均用甲 1。分别保留原候选、有效页稿和失效输入 | **P0** 只读定位，确认后分别启动甲、乙。注入 STARTED 拒绝或丢回复、甲推理成功仅采纳回滚、乙已有页保存或换图回滚、原操作 UNKNOWN。重开查原键。另测旧尝试迟到、重复 SAVED。**P1** 另组原推理明确失败后用户确认费用，原任务尝试 2 成功 | P0 定位零写。STARTED 失败或未明零外发，成功重读 RUNNING、目标及前置，甲绑定原任务尝试，乙无任务。候选就绪仅待采用。确定仅正式写失败后复验，原有效成果从 BLOCKED 经 READY_TO_ACCEPT 返回 AWAITING_ACCEPTANCE，过期停下。重确认只写一次，无新推理。未知只查原操作，查回成功不重提。甲 2 正式采用才解除乙等待。乙另行确认后按原页稿分别测 savePage、replaceSlots，均携带 step 和 DraftMark，同事务只增一版且 DONE，换上格保留下格甲 1。SAVED 仅核实原成功键，迟到不推进，丙的版本、回执和调用不变。P1 原任务两次模拟尝试可查，无真实调用，未实现 P1 不豁免 P0 | P0，主动重新推理另验 P1 |
| **B-DD-T25** 候选和导出共享解码预算 | B07、B09、B11、B13；PI-05、25、31；N09、N10、T12，Core J23、J24 | 独立请求各返单图，分组覆盖超大头、截断图、后缀不符图、正常图。配置可控小预算，另有既存页 | 记录 B 收图和 Core 解码次数。持有一件读取，竞争准备、预览和导出，释放后以原字节重试。注入排队取消、计算池拒收、迟到、解码异常和重复关闭。观察 FX 心跳、进度、READ、预算和 lease | B 在 prepare 前整图解码数为零，超限新图 INVALID_ARGUMENT，坏图无可用候选，后缀不符先提示再按核实格式登记，后续独立任务可继续。已有原件超当前预算或并发余量不足报 RESOURCE_BUSY，无新增 BROKEN、无 Access 或失效轮次变化，无新推理。恢复后同候选可准备。每次读取至多解码一次，本次 READ 和额度各归还一次，其他持有者不受影响。导出失败定位页格、不发布，单图全关后释放 lease。FX 无取流解码阻塞，记录延迟和峰值待定阈值 | P0 |
| **B-DD-T26** 公共写入交付矩阵 | B04、B07、B08、B09、B10、B13、B14；PI-02、09、21、25～30 | 逐项覆盖 retain、adopt、savePage、replaceSlots、reorderPages、feedback，以原 OpKey 定位；保留更高次序草稿 | 直接返回和丢回复后恢复两路。分别给出持久化 OK/CHECK/FAILED、UNKNOWN、NO_RECORD、READ_FAILURE，再注入首次 acknowledge 失败、响应丢失、重复确认和错误 seen。重开查 pending 并核原 receipt | 正常与恢复均在落实版本、候选、页序、步骤或差异、失败原因后才按原状态确认。确认失败原回执不变，未交付可找回。同值重放成功，不符拒绝。未知、外层查询失败或查空时不确认、不重提、不释放未决准备，恢复后不重发推理。逐项对比版本、占用、事件、步骤和实际调用数，终态不重复生效，更新草稿保留 | P0 |
| **B-DD-T27** 未决生成与独立续作 | B03、B04、B06、B12、B14；PI-02、21、23、24、33；系统 T20 / S20 | 服务不能查询。甲已发送或发送不明，乙依赖甲，丙独立，另存完整图片、候选和正式版 | 丢响应，分别阻塞写入、文件、线程及证据持久化。解除后换号重提甲、试乙，确认丙。未确认及知情确认后各试切换和关闭，重开核原号并注入旧回调 | 本地未停或证据未存不得交接。提示可能已执行、计费且结果可能无法恢复。停稳释放执行位，甲保持 UNCERTAIN，换号仍拒，乙等待，丙经确认仅执行一次。未确认不得离开，确认后可离开，重开原意图仍受保护。原调用无增量、未知费用不计零、旧回调不推进，完整图、候选、正式版和历史不丢 | P0 |

**覆盖对照** B01→T01/T02；B02→T02/T03；B03→T01/T03/T04/T24/T27；B04→T04/T05/T06/T09/T10/T23/T24/T26/T27；B05→T07/T08；B06→T06/T09/T10/T24/T27；B07→T05/T11/T14/T25/T26；B08→T11/T12/T13/T24/T26；B09→T15/T16/T24/T25/T26；B10→T17/T18/T24/T26；B11→T19/T20/T21/T25；B12→T05/T06/T10/T22/T27；B13→T14/T25/T26；B14→T06/T13/T14/T22/T23/T24/T26/T27。系统 T04 串联 T05、T11，两次分别确认的模拟任务各得一图，仅采纳第二次。系统 T19 以 T14、T22 核对两图及历史均保留。C11 改用三次模拟单图，选第二张。系统 T20 对应 T06、T23、T27。系统 T16 仅在授权后实测。**B-DD-T24 专测 SRS T10 的计划交接**：STARTED 绑定、失败后只续原项、候选就绪仍待采用、正式采用后才解除乙等待但乙仍须单独确认换图。


### 2.1 当前公共夹具能力与各用例执行阶段（以 main `06cd68f` 为准）

记号：**C**＝当前公共夹具可直接执行；**B**＝B 测试源集自建替身可先验证；**F**＝待组长扩公共夹具；**G**＝待真实 Core/persistence 联测；**A**＝待 app/工作台联测；**R**＝待授权真实服务/平台验证。`—` 表示当前无对应能力；“部分”仅限括号列出的已实现路径。**不得把 F/G/A/R 未具条件当成已通过。**

| 用例 | C：当前公共夹具实际可做 | B：自建替身可先做 | F/G/A/R：待具备条件 |
| --- | --- | --- | --- |
| T01 | —（CredentialStore、PlatformService 未实现） | fake Platform/Credential + `SendIntentCoordinator`：排队换钥/删钥→确定未发、0 调用；无网络 | F 平台/凭据能力；G 真 Core/持久化；R Windows CredentialStore 与真实客户 |
| T02 | —（同上；模拟探针可用 B 替身） | fake Platform/Credential + `ControlledImageProvider` 能力声明、失效与无密钥不发 | F 平台能力测试；G/A 装配；R 真探针 |
| T03 | **部分**：`queries.search/detail/versions`、文本资产保存可构造多版本；无 Platform/Credential | `PromptComposer`、Preview 冻结、Mock 配置 fake | G/A 完整联合预览；R 真实服务限制 |
| T04 | —（完整确认依赖 Platform/Credential；公共夹具无 `PlatformService`） | B 自建配置 fake + `ControlledImageProvider` HOLD/重放/同号异内容；任务/attempt 持久断言 | G B 自有 SQLite 真事务；A 工作台任务 |
| T05 | **部分**：`ResourceService.prepare/acquire(ORIGINAL/PREVIEW)`、单次 `CandidateService.retain`、新画格不改原分镜 adopt、 `Counts` | 模拟 provider 单图/坏图、任务状态、候选来源与去重；C 可直接验证单图登记 | F 候选拒绝清理/重绘等；G 真资源占用/事务；A UI |
| T06 | —（无 provider 发送/查询夹具） | `ControlledImageProvider` 丢回执/超时/重启；`SendIntentCoordinator`、reconcile、状态投影 | G 真 Core/读回执；A 切换；A 重开后本地核对 |
| T07 | —（无 provider；TaskManager 本地 cancel 不等同远端） | 可控队列、排队取消零调用、重复确认、迟到 scheduler | G/A 后台持久化；R 真取消（若支持） |
| T08 | —（同上） | provider 支持/不支持取消、CANCELLING、迟到/成功先到分支 | G/A 联合恢复；R 真实 cancel |
| T09 | —（需要可控 provider 结果与重试判据） | 最新 remote_outcome 判据、新 attempt 原快照、禁止重试矩阵 | G 真 SQLite 重开；A UI 费用确认 |
| T10 | **部分**：`ResourceService.acquire ORIGINAL/PREVIEW`、MISSING_FILE/RESTORED_FILE、prepare/release | 单响应中断、改名后崩溃、摘要、按原键查保留结果 | G/A 真文件及索引恢复，确认无远端重取 |
| T11 | **部分**：只支持**新建画格且原分镜不变**的 `CandidateService.adopt`，支持 ROLLBACK/LOST_REPLY/HOLD/FAIL_B_LINK/FAIL_CORE_COMMIT | 过期/重绘/初次观察值、联合方参与、候选状态；不可用公共夹具的路径用 B fake 验证分支 | F 重绘/过期 adopt 夹具；G 真联合事务；A 页面不自动换 |
| T12 | —（公共 adopt 明确拒绝原分镜变化/预期外状态，不能产生过期 CHECK） | 构造 GenerationSource 原值、Difference/Evidence 状态机、两次变化、结构冲突；仅验证 B 侧处理（不证明 Core 给 CHECK） | **F** 过期/双重变化 adopt 公共夹具；G 真 Core CHECK/Evidence；A 表单 |
| T13 | **部分**：公共 adopt 的 LOST_REPLY、ROLLBACK、FAIL_B_LINK、FAIL_CORE_COMMIT；receipt 的 NO_RECORD、READ_FAILURE；`pending` | 新/回滚/已提交丢应答、ADOPTED/AVAILABLE 无持久 ADOPTING 状态；NO_RECORD/READ_FAILURE 四态断言 | G 真重启与真事务；A 工作台 acknowledge；过期/重绘 F |
| T14 | —（`CandidateService.clean` 未实现，无隔离恢复） | 核对拒绝清理后候选历史、引用与原件未变 | F 受控拒绝，G 旧隔离安全检查，A 无清理入口 |
| T15 | **部分**：U/`PageLayoutModel` 可立测；无页 `DraftService.put`、无 savePage | B fake DraftService/PageEditService、草稿同 DraftId/sequence、keepFrom/提交标记；纯布局 | **F** 页草稿/保存夹具；G 真 Core 页面；A 渲染编辑器 |
| T16 | —（同上，无页面保存冲突/草稿序列） | fake DraftService/AssetCommandService 分支、旧序迟到、离开保护 | **F** 页面草稿/提交故障；G 真 Core；A 工作台离开保护 |
| T17 | —（`StructureService` 未实现，`NEW_ORDER` 无方法可注入） | fake StructureService/PageOrderService：整序、冲突、重读；B 本地草稿 | **F** Order(PAGES)/reorderPages 夹具；G 真 Core；A UI |
| T18 | —（无 `replaceSlots`、`DependencyService`、PageLayout 夹具） | fake DependencyService/replaceSlots 的换图请求构造与冲突处理 | **F** 换图/Issue 夹具；G 真 Core；A 逐格 UI |
| T19 | —（无 `freezeExport`；`acquire(EXPORT)`/`releaseExport` 未实现） | U 页面几何/PageRenderer 纯计算；fake freeze/资源/平台验证导出状态机 | **F** 冻结导出/lease 夹具；G 真 Core/文件；A UI；R 字体/真实平台 |
| T20 | —（同上，无 Platform/真实 lease） | 用 fake Core/Platform 造并发变化、覆盖、部分发布、abandon | **F** 冻结/发布夹具；G/A 真实事务与导出目录；R 真实平台 |
| T21 | —（无 EXPORT handle/lease；TaskManager 仅有限本地作业） | U 资源计数模型；fake handle/lease/TaskManager 取消/异常 | **F** 导出操作夹具；G/A 真文件与 UI；R 跨平台输出 |
| T22 | **部分**：`candidates`、`Counts`、`events/tasks` 可核对单图候选与计数；无 Platform/Credential、真实费用 | B 账本/映射/币种/未知、意图 vs 实际调用统计、不采用不改写调用；fake provider | G/A 真持久化/查询；R 真 usage/费用；C 不提供完整账本 |
| T23 | **部分**：`reopen`、旧会话拒绝基础路径可测；无完整项目切换、页面草稿、真实后台 | B runtime quiesce/resume、旧回调丢弃、迟到事件；fake 项目/草稿 | **F** 项目切换/草稿夹具；G 真 Core/SQLite；A 工作台切换 |
| T24 | —（无 `UpdatePlanService`，`Write.step` 在夹具中显式不支持，无计划/页面夹具） | B fake UpdatePlanService + fake Candidate/Page 写入口：验证 STARTED/READY_TO_ACCEPT/SAVED、`Write.step` 构造、旧 attempt 隔离、有效成果恢复和计划内页面交接 | **F** 计划步骤及 `Write.step` 夹具；**G** 真 Core 计划/联合事务；**A** T10 全链路/页面确认；P1 主动重试另记 |
| T25 | 部分，可验证小图准备、普通读取和关闭。无总预算控制和导出组 | 以伪句柄、闩锁和收图计数验证退出顺序及无重复解码 | G 对照 Core J23、J24 验证真实额度与 READ；A 验证 FX 心跳与导出 |
| T26 | 部分，会话内 pending/acknowledge、已支持的 retain/adopt 与原键查询 | 六类写入口按四态驱动，模拟查询和交付失联，记录原键、seen 与先后次序 | F 补未覆盖分支，G 验证持久化及重开，A 验证状态落实和不重复执行 |
| T27 | —（无远端及停稳夹具） | 受控迟到、闩锁、意图换号、无查询能力、独立任务计数 | G 真事务与重开，A 切换/关闭及依赖隔离，联测 S20 |

**读表约束**：无 C 的用例只表示当前公共夹具不能直接运行，B 可先做自建替身验证自己的分支，但**不能标为 M 层通过**；F 必须向组长列出缺少的方法/注入点后才扩夹具；G/A 必须待真实 Core/工作台合入后执行；R 未授权不执行。`NEW_ORDER`、页序/换图、候选清理、计划步骤、凭据/平台能力不是现有夹具能力，不能写入“已可执行 M 用例”。T01、T12～T20、T24～T26 按本表区分验证条件；正文中如残留旧层名（ M/I/A ）只作目标提示，以本表为准。

## 3　技术验证计划与风险

| 编号 | 事项/样例 | 验证方法、环境与通过标准 | 失败处置/降级 |
| --- | --- | --- | --- |
| R-B-01 | **D1～D2 真实服务选型与系统 T16** | D1 请组长指定服务、模型及授权边界，据服务文档与受控传输样本核对协议、鉴权与安全存储、请求字段、单图限制、响应结构、图片交付、轮询需求、超时/拒绝/未知、凭据探针、调用和计费去重。D2 提交脱敏样例、来源版本、逐项结论和估时。D9 授权后用非敏感样例实测 | 未指定列待确认。无授权不外发、不付费、不发项目素材，T16 受阻。需轮询、另取原图或缺安全探针，当日报组长，比较同类直返替代与重估方案，禁止默换。当前未执行 |
| R-B-02 | **外发意图/实际调用的故障窗口**：排队后换钥/删钥、出队复验失败、`SENDING` 前后崩溃、回执丢失、原图未落地、`retain/adopt/link` 提交前后 | 用 `ControlledImageProvider`+可控 Clock/持久化仿真逐窗口重开。逐项记录 `gen_send_intent` 状态、已确认 `gen_call` 数、`TaskState/remote_outcome/delivery_state`、候选身份/序号、原推理请求数和重发次数。`CONFIRMED_NOT_SENT` 必须 0 调用/0 重发；`SENDING` 未证实时 UNKNOWN 不插 call、不重发；有证据至多 1 个 call；`remote_outcome=SUCCEEDED` 后无候选只核本地原结果、原推理仍 1；收到成功回执或丢应答只查回执；`UNKNOWN` 超过超时也不自动降级 | 无法证明的保留 `UNKNOWN` 并告知用户、不自动重试；按 T27 验证停稳后独立续作与安全交接；不得以内存 fake 通过当真实崩溃/提交已验证，必须补 G/I、F 或授权 R；检查时间线与状态表，缺少证据就不能写已发送/已失败 |
| R-B-03 | **Windows 凭据存储与重启**：CredentialStore set/use/remove、重启取用、未授权/失效/系统不可用；不写盘 | 授权 Windows 测试账户；确认 `char[]` 仅在 `use` 回调短借，用后清零，不在项目库/日志出现密钥。用 `CredentialStore.status` 验状态，`CredentialState.PRESENT/ABSENT/UNREADABLE` | 原生凭据不可用/拒绝读取：禁真实请求并显示重配入口，模拟/手修编辑仍可用；不添加明文文件回退 |
| R-B-04 | **PNG 回读、DPI 与跨平台** | 用不同宽高比、长页和 30 页样本在目标平台逐页回读 PNG，核对顺序、尺寸、比例、页码、颜色和共享布局 | 无法回读则阻断发布。PDFBox 打包、嵌入字体许可与 PDF 双平台回读单列 P1 |
| R-B-05 | **大图/大页内存与响应**：多张 4K/8K、30 页导出、长队列、批量多次操作 | JFR/堆和句柄计数；按 T25 逐格关闭并核对 Core 额度与读取保护归还；确认无泄漏；FX 线程不阻塞（操作期间可响应/进度） | 预算不足暂停原项并提示重试；导出停止整批，不登记损坏；不允许 OOM 导致半成品误报成功；阈值由原型测量写配置，不冻结在契约 |
| R-B-06 | **并发、页面切换、事件丢失/重放**：同一确认双击、旧 query 迟到、`HOLD`、跨项目并发、事件重复/缺失 | `ContractFixture` 的 `HOLD/deliver`；重开、乱序投递、旧 Session 回调；用操作 ID/receipt/计数判断无重复。事件缺失时用户主动刷新仍可重查 | 事件不可靠，绝不按通知补写正式事实；旧请求丢弃后用户可重新读取；数据库唯一约束和 CAS 兜底，冲突显示差异/刷新 |
| R-B-07 | **公开骨架与契约编译一致性**：main 基线中的接口类型、构建/测试依赖、JDK21、SQLite 驱动、JavaFX 版本 | 组长合并公共工程后先 `mvn test` 编译声明与测试替身；逐项对照 `PI-22～34` 签名；若 main 代码/契约有冲突立即以冻结契约为准并提交组长裁定，不在模块另造签名 | 骨架未并入或版本冲突时 B 先用测试源集的纯 JDK 类型模拟边界，不把自造接口合入 main；阻塞清单交组长，状态不标通过 |
| R-B-08 | **UI 与资源生命周期**：Tab dirty、草稿恢复冲突、关闭/取消、焦点、键盘、无未授权外发 | JavaFX 测试/手工走查：单格/双格、长列表、空/失败/忙/UNKNOWN/取消；打开 `ImageHandle` 计数、订阅关闭；截图仅辅助，断言 UI state/Command 禁启用、数据不变 | 任何阻塞 FX/触发错误写或自动外发立即停止提测；保留输入、禁用危险动作并显示安全原因；不把 UI 测试当数据事务测试替代 |
| R-B-09 | **计划步骤/交接（PI-21、T10）**：`feedback(STARTED/READY_TO_ACCEPT/FAILED/CANCELLED/SAVED)` 的修订匹配、拒绝/未知不发送、`Write.step`、旧尝试迟到、重开续作 | B fake `UpdatePlanService` 先验证调用顺序/字段，再在公共 F/G/A 计划夹具接真实 Core：步骤 READY→STARTED→RUNNING 绑 task/attempt，候选→AWAITING_ACCEPTANCE 不自动采纳，adopt 带 `Write.step`→DONE，乙另获 STARTED 后复验再确认提交。仅正式保存失败复验原成果经 READY_TO_ACCEPT 恢复；独立成功步骤在重开后版本/调用数不增；SAVED 只用原 Receipt.key 验证不重复增版 | 当前 UpdatePlanService/`Write.step` 无公共夹具、无真实 Core 计划实现，标 F/G/A 待联测；若 feedback 拒绝或 UNKNOWN 只原键查/重读，不外发不换号；无法证明依赖就阻塞该步骤，不擅改 Step 状态或降级 P0 |

## 4　开发任务及优先顺序

按[分阶段任务书](../../development/development-acceptance-plan.md)执行。工时含实现、必要测试、联调与交付，不把审批等待计作产出。跨日工作包的依赖按所需最小能力交接，后续界面完善及专项复测不阻塞前序流程。下表为验收条件，全部待执行。

| 任务编号 | 实现内容 | 所属功能/需求 | 主要类或产物 | 依赖 | 预计工时 | 可验收结果 |
| --- | --- | --- | --- | --- | --- | --- |
| B-P0-01 | `generation` 自有数据模型、迁移与最小 Repository、ProjectTransactions 适配 | F06；B04、B07、B12、B14 | `GenerationSchema`、`GenerationRepository`、临时项目 SQLite 测试 | 组长 persistence/`ProjectTransactions`、main 契约类型 | 4 h | 建表/迁移/唯一约束/索引/短事务测试通过；没有页面/草稿表或 Core 表访问；迁移失败停止不开放写 |
| B-P0-02 | D1～D2 单图协议核对 2 h，单配置表单、凭据和安全探针 4 h | F06；B01、B02 | `ConnectionService`、`EndpointCapabilityCache`、`CredentialGuard`、`ServiceSettingsTab` | R-B-01 文档与受控样例，正式接入用 PlatformService、CredentialStore | 6 h | D2 交可行性证据或报告阻塞并重估。模拟可配置测试；真实测试无内容；旧 revision 结论失效；无明文钥匙；T01/T02 通过 |
| B-P0-03 | 上下文读取、提示词、生成预览与首次确认受理 | F06；B02、B03 | `ContextDraftService`、`PromptComposer`、`GenerationPreview`、`SubmissionService`、`TaskCoordinator` | B-P0-01 与 02 最小设置、AssetQueryService、TaskId/OperationId | 4 h | 只读精确版/无源稿修改；限定单图，确认一次建 1 task/1 attempt；同号幂等；参数/超限阻断；T03/T04 通过 |
| B-P0-04 | 模拟/真实适配器接口、执行 worker、调用账本和任务摘要/四态 | F06；B03、B04、B12 | `ImageProviderAdapter`、`MockImageProvider`、`TaskExecutor`、`CallLedger`、`TaskViewMapper` | B-P0-01/03、TaskManager、CredentialStore | 9 h | 模拟和一个授权真实适配器的单图结果及调用/用量记录一致；外发前持久；不确定不重试；T05/T06/T10/T27 变体通过；真实默认关闭 |
| B-P0-05 | 候选准备/登记、来源与图片验证、单图预览 | F06；B04、B07 | `CandidateWorkflow.retain`、`DownloadVerifier`、`CandidateViewAssembler`、`CandidateTab/FrameTab` | B-P0-04 模拟路径、ResourceService、CandidateService | 5 h | `prepare`→`retain` 每候选一次占用；Core 受限解码、坏图拒绝、预算不足只重试本地准备；来源/尺寸/逐尝试只读；T05/T25、T11（前置）通过 |
| B-P0-06 | 联合采纳调用、差异/重确认、CandidateParticipant lock/link | F06；B08 | `CandidateWorkflow.adopt`、`AdoptionEvidenceBuilder`、`CandidateParticipantImpl` | B-P0-05、app 的 CandidateService、Core | 6 h | 成功唯一版本/关联同事务；两类差异 CHECK；UNKNOWN 查原键不重提；T11/T12/T13 通过 |
| B-P0-07 | 候选保留及清理禁用复验 | F06；B13、B14 | 候选历史、PI-27 拒绝测试 | B-P0-05/06、app 保护 | 2 h | T14、T22、T26，无误删，既有未决项受保护 |
| B-P0-08 | 按号或状态查历史及逐次用量、模拟/真实/未知口径 | F06；B12、B14 | `TaskHistoryQuery`、`UsageViewMapper`、`CostFormatter`、任务/审核 UI | B-P0-04 模拟路径及 05、EventBus | 2 h | 任务/尝试/调用/候选/归档可追；未知/0/币种/模拟正确；TaskState≠JobState；T22 通过 |
| B-P0-09 | 页面排版编辑、草稿暂存/恢复、保存与离开保护 | F07；B09 | `PageEditService`、`PageDraftCoordinator`、`PageLayoutModel`、`PageTab` | B-P0-01（映射通用 UI）、DraftService、AssetCommandService、StructureService | 4 h | 单/双格、keepFrom、新页/已有页保存；草稿 seq 回执正确；离开保护；T15/T16 通过 |
| B-P0-10 | 编号列表与移动按钮、问题/新版提示、逐格换图 | F07；B10 | `PageOrderService`、`ReplacementService`、`IssueHintAssembler` | B-P0-09 基本布局、DependencyService、StructureService、AssetCommandService | 4 h | 页序冲突保留输入；同图两格只替换选中格；未选问题保留；T17/T18 通过 |
| B-P0-11 | 等比页渲染、PNG、冻结导出、预检/样稿/覆盖/发布/释放 | F07；B11 | `ExportService`、`ExportPreflight`、`ExportSnapshotComparator`、`PageRenderer`、`PngExporter`、`ExportTab` | B-P0-09 基本布局、AssetQueryService.freezeExport、ResourceService、PlatformService、TaskManager | 7 h | 预览与导出共用布局；缺图整批阻止；未决需样稿确认；冻结后并发不改；逐文件发布/释放；T19/T20/T21/T25 通过 |
| B-P0-12 | 工作台生命周期、未知时安全交接及独立续作 | F06、F07；B04、B14、PI-02、24、32～34 | GenerationRuntime、WorkspaceTab、错误提示和停稳测试 | B-P0-04 模拟、05/06、公共 UI、app | 4 h | T23、T26、T27，前 2 h 核准本地收尾、意图保护及错误反馈，后 2 h 复验确认离开、独立工作和重开 |
| B-P0-13 | 契约/真实 Core 联测、迁移/恢复/事件/并发回归与修复 | 全部 B；N02～N12 适用项 | 测试套件、脱敏测试报告、追踪表、缺陷修复 | 按已交付的功能分批接入，终验需 B-P0-01～12、16、组长真实 Core/test-support | 12 h | T24～T27 在内的 I/A 层关键 P0 用例通过或如实记录阻塞；构建/集成证据；不得只凭 M 层通过声称系统通过 |
| B-P0-16 | 计划内生成和页面交接 | F06、F07；PI-21 | PlanHandoffCoordinator | 04 模拟、05、06 首次采纳、09/10 页面与换图、UpdatePlanService | 5 h | T24、T27，STARTED 重读、READY_TO_ACCEPT、Write.step 联合写和 SAVED 原键核实，未决不解除后继 |
**范围与估算沿革**　PR #9 原 P0 103 h（含原 04/05/06/13），另增 24 h 后为 127 h。PR #10 依靠单图直返、单执行位、共享服务、简化列表与延期能力减至 70 h。R10-02 和 R10-03 各增 2 h，合计 **74 h，14 个工作包**。逐包依据见[范围对照](../../development/release-scope-review.md)。88 h 容量剩 14 h，优先用于评审、修复、环境和集成返工。若恢复原 04/05 的复杂调度和远程取回，仅这两包按原差额估算再增 14 h 即耗尽余量，须在 D2 前后据协议另估、报组长决定。

**扩展池**　B-P1-14 主动取消 4 h（T07、T08），B-P1-15 确定失败后重试 3 h（T09、T24），B11 PDF（T19～T21 另跑 PDF 变体、R-B-04 字体与回读）。均不计入 74 h，须完成 P0 验证、必要修复及交付准备，确认剩余工时覆盖开发与回归后才可启动。主动清理及隔离复原、多图与并发、多供应商、自动取回和高级费用统计属 P2，不提供可用入口。

| 开发日 | 包号与小时（B-P0 省略） | 出口条件与协作 | 当日 / 累计 / 累计余量（h） |
| --- | --- | --- | --- |
| D1 | 01×4、02×3 | B 表约束与事务测试，登记真实服务及授权缺口，准备设置与受控样例 | 7 / 7 / 1 |
| D2 | 02×1、03×3、04×3 | R-B-01 证据或风险单，精确版预览、模拟发送前落盘。未指定不自行选型 | 7 / 14 / 2 |
| D3 | 05×2、09×3、10×2 | 单图落地交接样本，页面草稿、保存与逐格换图最小路径 | 7 / 21 / 3 |
| D4 | 11×7 | 以已存画格和页面样本验证 PNG 冻结、预检、渲染、发布与释放，区分替身和实接 | 7 / 28 / 4 |
| D5 | 05×3、06×4 | 接 Core/app 的准备、保留与采纳事务，双重差异核对，失败不增版 | 7 / 35 / 5 |
| D6 | 12×2、16×5 | 落实未知保护和安全停稳，接计划启动、采纳及页面步骤，验证乙单独确认 | 7 / 42 / 6 |
| D7 | 04×1、08×2、12×2、13×2 | 历史、发送证据及 T27 联测，验收两条核心闭环。模拟结果与真实服务分列 | 7 / 49 / 7 |
| D8 | 02×2、04×4、06×1 | 设置和真实直返适配，04、06 各 1 h 复验发送及归档故障 | 7 / 56 / 8 |
| D9 | 04×1、13×3、10×2、06×1、03×1 | 授权实测与联调，编号页序移动、采纳和预览交互完善 | 8 / 64 / 8 |
| D10 | 13×4、07×2、09×1 | 缩格确认、保留防误删、输出回读、系统 P0 全量回归，逐项核实未通过与阻塞 | 7 / 71 / 9 |
| D11 | 13×3 | 运行包复核、演示、脱敏证据、实际贡献与验收归档，无计划内业务开发 | 3 / 74 / 14 |

**风险处理**　D2 持久化、设置或协议缺口报 BLOCK-B01，D4 资源、草稿、页或候选样本缺口报 BLOCK-B02。D5 真实采纳与 D6 计划接口未贯通立即报错并给出替身记录、缺失接口与受阻用例。D2、D4、D7、D10 重估，关口证据缺失或单项实耗超估算 20% 即报 RISK-B-SCHED。真实服务未授权则系统 T16 阻塞，D10 不能记全量通过。优先保障 P0，不将返工默移至 D11。

## 5　待组长确认事项

1. **公共工程、真实 Core 与夹具扩充优先级**：main `06cd68f` 已含 Maven 骨架和可控夹具；本稿已按 `docs/development/project-initialization.md` §5 和 `FixtureState` 的实际支持清单标注。按 §4 目标节点核实真实服务交付，需组长协调的 F 夹具缺口有：①`CredentialStore`/`PlatformService`（B01、T01/T02）；②页面 `DraftService.put`、`AssetCommandService.savePage/replaceSlots`、`StructureService`（B09/B10、T15～T18）；③`UpdatePlanService` 与 `Write.step`（B03/B08/B09/B10、T24）；④导出冻结与释放、PI-27 拒绝清理和 T27 真正停稳重开。
2. **`PageRenderProfile` 默认值/字体授权**：导出画布像素、DPI、边距、页码字号、PDF 字体授权及分包仅在 P1 启动时核实；确认前只用原型值并标注待验证，不写成契约字段。
3. **真实服务与授权**　依 R-B-01 核准文档、端点、模型、测试机、安全凭据存储以及授权额度与时间窗。对未决结果按 T27 保护原意图并支持安全离开。
4. **P1 取消/重试 UX 与计费提示**：取消只能“请求”，服务确认前不承诺已停止计费；重试在失败/取消后才显示，费用未知文案与确认入口统一；P1 若需裁剪请按任务书留痕。
5. **自动暂存与资源阈值**：防抖/周期、并发解码数、缓存上限、导出每批页数与内存阈值由组长/公共 UI 依据压测定；与 A 同用停顿 800 ms 或连续编辑 5 s 先到触发的试验初值；若需与 A 的试验值不同，须提成本证据和联测办法，不能单方写死。

---

**交付状态**　本文件为正式测试设计与实现计划，所有用例待执行。实现后按 §1.4 补交实测证据。

### 历史评审稿 v1.1 修订索引

- **B-D05 四态与夹具**：NO_RECORD＝外层 OK、内层 UNKNOWN/PENDING；READ_FAILURE＝外层 FAILED/PERSISTENCE_ERROR；两者都不重提/不清待交付。`STRUCTURE_CONFLICT`／`VERSION_CONFLICT`／`DUPLICATE_NAME` 属 CHECK，不是 FAILED。§1.2、§2.1 按 main `06cd68f` 的 `FixtureState`/`project-initialization.md` 实际能力重标；T01、T12～T20、T24 不得冒充可执行 M；公共夹具可测/自建替身/待扩/真 Core/app/授权分列。
- **B-D07 工时排期**：原逐项 P0 103 h＋P1 7 h＝110 h（原写 108 为错误）保留原数；评审增补 +24 h、返工备量约 19 h 另列；11 天×8 h=88 h 不足 58 h，按 D1～D2、D3～D4、D5～D6、D7、D8～D9、D10～D11 重排可验收关口并列明升级/超期处理，未压工时或删 P0。
- **B-D02/B-D03 测试同步**：T01 排队换钥/删钥与零调用；T06 发送不明、发送前崩溃与 reconcile；T09 只许 `remote_outcome∈{FAILED,CANCELLED}`；T10 全部下载失败/部分落盘重启/不可恢复时原推理调用数恒 1；T22 分开 `gen_send_intent` 与 `gen_call` 账本；R-B-02 深故障窗口。
- **B-D01/B-D04/B-D06 测试同步**：新增 T24 覆盖 SRS T10 全链路（计划绑定、STARTED、重开不重做独立项、READY_TO_ACCEPT 不自动换页、Write.step、乙仍需单独换图）；T12 首次原观察值/双重变化/结构冲突；T15 同 DraftId/sequence 延续；T16/T17/T18/T24 覆盖 `Write.submitted`/`Write.step`。

### 正式 v1.0 修订记录

2026-12-24 组长统一定稿。B-R01 细分 T24 的 P0 恢复与 P1 重试，B-R02 新增 T25 共享解码预算，B-R03 新增 T26 持久化写入交付，B-R04 扩充 T06 远端关联恢复。同步校正工时差额、联测前置及追踪表。按实际夹具种子区分目标数据，细分 T13 不可采纳原因，并在 T14 核对隔离保护与重复锁定。

### 正式 v1.1 修订记录

2026-12-25 依 PR #10 更新首版范围、夹具、14 个工作包与工时。T05/T06/T10 改为单图本地核对，T14 验证保留与拒绝清理，T23/T27 补充安全交接与独立续作，T19～T21 仅 PNG 属 P0。全部用例待执行。
