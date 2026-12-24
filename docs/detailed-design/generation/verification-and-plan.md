# PanelWeft 模块 B 测试设计与实现计划

**Maven 模块：`generation`（`org.panelweft.generation`）**  
版本：v1.0　｜　作者：模块 B 负责人（角色 B）　｜　日期：2026-12-24  
基线：SRS v1.1；概要设计 v1.0；公共接口契约 v1.0（冻结，main `5226065`）；详细设计阶段任务书 v1.0  
**状态：设计用例与计划，未执行。** 以下“预期结果”是待实现的验收条件；不得写成已经测试通过。测试结果须在对应 PR/提交中另记环境、命令、日志与真实/模拟边界。

## 1　测试范围与环境

### 1.1 范围与追踪约定

覆盖 F06（B01～B08、B12～B14）和 F07（B09～B11）的 P0 主链路、重要异常/恢复和 P1 增强分支，并反查任务书 §6.3 的 T04、T16、T09、T10、T08、T11、T19、T01、T05、T17、T12、T14。P0 用例标 **P0**；只牵涉 B05 主动取消、B06 主动手动重试的新分支标 **P1**，但取消/重试的幂等、未知不重发、迟到隔离、状态保护等保护用例为 **P0**。

测试编号采用 `B-DD-Txx`，与 `detailed-design.md` §2.3 对应。每个用例须同时核对**可观察结果**：正式记录/版本/版本号、回执（`Receipt.key/versions/changed`）、操作次数/`Counts.calls`、事件列表、资源占用释放、草稿 `DraftHead.sequence/content` 或 UI 状态，不只查提示文案。未运行的项目保留“待验证”，不得以模拟结果替代 T16。

### 1.2 测试分层与夹具

| 层级 | 使用对象 | 能证明什么 | 本层使用的替身 |
| --- | --- | --- | --- |
| **单元（U）** | 纯算法：状态迁移、Prompt 组装/版本冻结、`PageLayoutModel`、等比适配坐标、`ExportSnapshotComparator`、金额格式化 | 边界、纯函数正确性；不替代持久化契约 | 无 I/O；固定 `Clock`，图尺寸/结果表；不访问真实网络 |
| **模块契约（M）** | B `GenerationPort`、`GenerationService`、`TaskCoordinator`、`CandidateWorkflow`、`PageEditService` 等通过生产公共接口 | 四态、持久状态、幂等、参与端口、资源释放、效果可断言 | `ContractFixture = new InMemoryContractFixture()`（`f.reset()`；`f.deliver(request)` 释放 HOLD）；B 测试源集 `ControlledImageProvider` 可控受理/出图/取消/查询/取图失败，记录调用数；禁止真实凭据/网络 |
| **真实 Core/持久化（I）** | 同一组输入接真实 Core 与临时项目 SQLite；`persistence` 真事务、真 `ResourceService`、真 `DraftService`，模拟供应商 | 公共契约/事务/恢复对照，B 自有 SQL 模式迁移和真实文件释放 | `ControlledImageProvider`；临时项目目录；测试结束清理；不使用生产项目库 |
| **应用联测（A）** | app 工作台、`CandidateService` 联合用例、`TaskManager`、`PlatformService`、`EventBus`、`WorkspaceTab`、真实 Core | T04/T16/T08/T11/T17/T05/T12/T14 的跨模块主/异常链路、焦点/离开保护、资源占用与事件 | 标准项目夹具；平台临时导出目录；真实网络仍为关闭；真实服务联测单列 |
| **人工/授权验证（R）** | T16 真实供应商、Windows CredentialStore、PDF 字体与跨平台输出 | 只在授权环境、经用户同意并记录测试凭据的情况下，确认真实边界 | 不把真实密钥写入日志/仓库/报告；本阶段**未执行** |

**公共夹具和控制点**（详见契约 §11.1）：`ContractFixture` 提供 `projects()/queries()/commands()/resources()/drafts()/structures()/versions()/dependencies()/plans()/candidates()/tasks()/events()/credentials()/platform()`、`reset()`、`next(method,Injection once)`、`deliver(UUID request)`、`reopen(ProjectId)`、`inspect(ProjectId)`、`events(Session)`。故障注入只用已定义 `Injection`：`EMPTY, READ_FAILURE, HOLD, DUPLICATE, NEW_BASE, NEW_ORDER, MISSING_FILE, ROLLBACK, LOST_REPLY, NO_RECORD, FAIL_B_LINK, FAIL_CORE_COMMIT, CRASH_BEFORE_COMMIT, UNTRUSTED, RESTORED_FILE`。`next` 的 method 用确切接口名+方法名（如下文 `CandidateService.adopt`）。`Counts` 取前后差：`versions/issues/adopted/holds/calls/candidates/successReceipts`。**B 内部 provider 计数器与公共 `Counts.calls` 分开报告**：模拟只证明内部调用次数，真实调用数必须是 0（无密钥/未授权时）。

### 1.3 初始数据与固定时钟

除特别说明用契约标准项目《末班车的徽记》状态：已保存分镜（如甲、乙等）及角色/场景文字具体版本、至少两张可读 PNG/JPEG、可继续用版/旧页及其页序；无未决会话旧响应。每个用例 `reset()` 后独立取 `Session`，生成 `TaskId/CandidateId/OperationId` 用测试 seeded 的确定性 UUID，但生产代码不得依赖种子。时间用固定 `Clock`，`confirmedAt`/`createdAt` 可断言。对 HOLD 冻结的不是睡等时间，按 `Query.request`、`DraftId.value` 或 `OperationId.value` 的精确键释放，超时只作为测试失败而非业务判断。

### 1.4 通过门槛与证据

1. P0 主链路每条至少 U/M/I/A 中一层执行，跨模块的至少 I 或 A；所有故障分支能对应实际断言。
2. 任何会创建正式版本的测试必须断言前后 `Counts.versions`、`issues`、`adopted`、`candidates`、`successReceipts` 的差值；任何外发用例断言实际推理计数和调用表、不把模拟当真实。
3. 资源测试必须在成功、失败、取消、异常路径都断言 handle 关闭/lease 释放/占用差；清理必须断言未误删共用原件。
4. 测试输出只记安全摘要；不打印密钥、原始服务报文、完整正文。未执行写“待验证”；失败保存脱敏诊断，不能改断言迎合实现。

## 2　测试用例表及 SRS/PI/T 追踪

> 下表“注入/步骤”中 `U/M/I/A/R` 是层级；没有列出的正常路径需回归。测试方法的具体 Fixture 注入名来自 §1.2，B 内部故障由 `ControlledImageProvider` 的排队、返回、可取消、迟到、取图开关控制（测试源集实现，不污染公共 `ContractFixture`）。

| 编号 | 关联需求及 T/PI | 前置数据 | 步骤或故障注入 | 预期结果及可断言状态 | 层级/替身/优先级 |
| --- | --- | --- | --- | --- | --- |
| **B-DD-T01** 服务设置、密钥与失效 | B01；PI-22、05；N05 | 新项目；真实/模拟两个 `Endpoint`；CredentialStore 初删该服务 | 配模型/地址/启用；核对 `PlatformService.settings` revision、模拟/真实隔离；真实 `set` 后 `use` 只拿到临时 `char[]`，再 `set` 换钥、`remove` 旧钥 | settings 只含非敏感字段/绑定；`status` 不返回密钥；旧钥不可读，换/删后 revision 变旧测试结论失效；失败 `CredentialStore` 结果不切换；无密钥真实调用不发出；日志/任务/候选/数据库无密钥明文（U、M、R：真实凭据待授权）**P0** | P0 |
| **B-DD-T02** 连接测试与能力未知 | B01、B02；PI-22；N05；T16 | 模拟正常；真实适配器分别声明支持/不支持查询/取消/画宽；无效地址、无密钥、测后配置改 | 调 `ConnectionService.probe`（用安全不发送创作内容的请求）；模拟未提供进度/费用时；改 `ServiceSetting.revision` 或凭据 | 测试只显示已核实能力+时间；未证实画幅/记录/进度/取消为 `UNKNOWN/NO` 不可选；配置/换钥后旧结论失效必须重测；无密钥/拒绝/限流分别给安全错误且无创作文字外发；`ProviderCapabilities` 不虚构，失败不改旧设置；真实 HTTP 不执行（R 待授权）**P0** | P0 |
| **B-DD-T03** 上下文与预览冻结 | B02、B03；PI-04、23；T04/T16 | 已保存分镜；角色/场景多版本（含停用/不可读之一）；未保存草稿 | 从 `Location(View.GENERATE,exact=shotRef)` 进入；选版本读 detail；改角色版/提示词/参数/模型；观察 draft 不写正式 | 只能选 `Purpose.GENERATE` 可读具体版；草稿不改源稿/无新正式版本；最终 `prompt` 非空、出处逐项可追，超限不截断；任一上下文/参数/服务变化旧 Preview/确认失效；`GenerationSource` 只会使用确认版（不是当前版）；未选参考图字节绝不进请求（U、M、I；ControlledImageProvider 不收到字节）**P0** | P0 |
| **B-DD-T04** 首次确认幂等、先落盘再外发 | B03、B04；PI-23、24；T04 | 已确认 Preview，模拟能阻塞受理；固定 OperationId/TaskId | 两次同一确认号提交；用 `HOLD` 卡首事务/外发前；同号不同 prompt/参数的再次请求；检查 `gen_task/attempt_call` 时点 | 首次仅 1 task/1 attempt，重复同号同内容返回原 TaskView，无新任务/调用；同号异内容 `OPERATION_MISMATCH`；调度读取前任务/attempt 已持久；`TaskView.state` 仅 QUEUED；Provider 受理前崩溃不出现确定成功；无调用=0（U/M/I：`ControlledImageProvider`，`HOLD`/`deliver`）**P0** | P0 |
| **B-DD-T05** 离线模拟多图与候选审核 | B04、B07、B12；PI-24、25、05；T04/T16 | 模拟服务返回 2 张可读图（第 2 张可留作审核）；无网络/密钥；一个坏图分支 | 先成功生成再取回 2 张；`prepare`→`CandidateService.retain` 逐张；打开逐尝试审核、实际尺寸/来源；退出不采用 | 至少一可读保留→任务 SUCCEEDED、available=2；候选各有稳定 CandidateId/ordinal、`GenerationSource`（task/attempt/candidate/endpoint/shot/inputs/originalFrame/prompt/sent/confirmedAt）一致；候选占用 Core 资源；未采用不建正式版/不影响正式选材；坏图不可读不计数、不启用采用；实际网络/凭据调用为 0、模拟调用记录与候选关系可查（M/I/A）**P0** | P0 |
| **B-DD-T06** 受理未知与核对原任务 | B06、B04、B12、B14；PI-24；T09/T16 | 已持久 Task/attempt 1，provider `DISPATCHING` 后不返；分别有查询能力 YES/NO | 模拟丢回执/超时/重启；调 `GenerationPort.reconcile(session,task,1)`；当前项目重开查原任务；另跑“真实不可查询”分支 | 状态 UNCERTAIN，不自行变 FAILED/SUCCEEDED；reconcile 只查原 `TaskId/attempt` 不新 Task/attempt、不增加推理调用；查到成功→取回候选，查到明确失败→FAILED；无记录/无能力仍 UNCERTAIN；重开不自动推理；`Query.request` 旧回调丢弃；`status` 只读不触发（M/I/A：`ControlledImageProvider` 可编程）**P0（B06 的主动重试另见 T09）** | P0 |
| **B-DD-T07** 排队取消 P1：零调用 | B05；PI-24；T09 | 一个任务在 QUEUED 尚未被 worker 领取；Provider 计数 0 | 在 dispatch 前确认新 OperationId 取消；重复同一确认；再让 scheduler 尝试领取 | Task/attempt=CANCELLED，`Counts.calls`/provider 调用 0，无候选/无正式版本；重复取消不新增记录；迟到 scheduler 不再外发；操作/回执/状态一致（M/I）**P1** | P1 |
| **B-DD-T08** 运行中取消、不支持能力、迟到响应 | B05；PI-24；T09/T16 | Provider 分别声明 `canCancel=YES/NO/UNKNOWN`；可控延迟返回，已有部分失败/成功分支 | 运行中取消 YES：CANCELLING，等确认；NO/UNKNOWN：不得宣称取消；确认后 provider 迟到成功；取消先于成功/成功先于取消 | YES 确认且无成功候选→CANCELLED，取消后迟到不入候选；成功先到→保留实际结果；NO/UNKNOWN 保持原/不确定不虚假停止/不承诺停计费；本地 `TaskManager.cancel` 不等同远端取消；不生成新推理；实际调用记录与已报告用量保留（M/I/R：真实取消待授权）**P1 分支；迟到隔离/调用计数真实性为 P0 保护** | P1（P0 保护另验） |
| **B-DD-T09** 确定失败后的手动重试 | B06、B04；PI-24；T09/T10 | 任务当前 attempt 明确 FAILED（或 CANCELLED）且无任何成功候选；原输入仍可读 | 费用提示确认后新 OperationId retry；同号重放；在 UNCERTAIN/RUNNING/SUCCEEDED 调用 retry；修改 prompt/params 尝试 retry | 仅允许状态可建同 Task 的 attempt+1，原 TaskId/原 `gen_task_input/prompt/Endpoint/Parameters/originalFrame` 不变，`retry_of` 正确，新 `operation_id` 唯一；同号只增一；不允许状态 `STATE_CONFLICT` 且无新 attempt/call；改输入必须新 Task 并重确认；原失败 attempt/call 保留（M/I）**P1** | P1 |
| **B-DD-T10** 取图失败只重取原结果 | B04、B06、B12；PI-24、05；T09/T10 | 模拟 attempt 已成功受理、外部结果标识存在；首取图下载返回失败/损坏；成功候选零/其他图一张 | 首次 `fetch` 失败→reconcile 同 attempt；代 `ControlledImageProvider.fetch` 第二次可用；检查调用表/候选 | 不发第二次推理调用，实际推理调用仍 1，只 fetch 次数+1；可用原结果最终正常保留候选，源仍原尝试；若全部仍不可读则失败且无假候选；不使用缓存替原图；成功重取不重复 CandidateId/ordinal（M/I）**P0** | P0 |
| **B-DD-T11** 采纳正式归档与联合回滚 | B08、B07；PI-26、09、21、06；T04/T08/T11 | 可读候选（新画格或重绘）、已确认无冲突；正常/`FAIL_B_LINK`/`FAIL_CORE_COMMIT`/`ROLLBACK` | 调 `CandidateService.adopt(write,Adoption(...))`；分别在 B 关联、Core 提交、最终提交注入失败；成功后检查页旧图 | 成功：**仅一**正式画格版本（由回执版本号定位），同事务候选=ADOPTED 并关联该 Ref、资源保护/问题/必要时计划结果/Receipt 同时成立，版本数+1 且 receipt 一次；失败两路径候选仍可用、无半注册/无成功事件；官方 `adopted`/successReceipt 前后差符合回滚；正式页不自动换图；未采用时无新版本（A/M/I：`ContractFixture` INSERT）**P0** | P0 |
| **B-DD-T12** 采纳前原稿/输入变化与重确认 | B08；PI-26、04、09；T08/T11 | 候选生成源 snapshot，原稿或角色/场景当前版在等待后改变；同名画格并存可选 | 调 adopt 先制造输入或 target current 变化；检查 `Problem.differences`；用户更新观察值+Evidence 重新确认；再次变化；同步测试新画格 `expectedFrame=null` 与重绘非空 | CHECK 无新版本，差异并重列出原稿与上游两类旧/新 Ref；`matches` 重名有证据；重确认是新 OperationId+`Evidence(prior,token)`，仍保存原 `GenerationSource` 及原输入/ref；再次变更再 CHECK；最终采用写入引用/来源为原用版，不是当前版；不自动换页、不强制清问题（M/I）**P0** | P0 |
| **B-DD-T13** 采纳丢回执/未知只查原操作 | B08、B14；PI-26、02、09、24；T11 | 已提交 adopt 但响应丢失；原操作 pending；同时有失败/查无记录分支 | 注入 `LOST_REPLY`，重启 `reopen`；`ProjectService.pending` 找原键，`AssetCommandService.receipt(Query,OpKey(original))`；`NO_RECORD`/`READ_FAILURE`；不再次 adopt | 若实际提交：重开找回同一 Receipt/version，不重复版本，不重推理；`NO_RECORD`/读失败仍外 OK+UNKNOWN/PENDING；已交付后 acknowledge/pending 减；不新建 OpKey/不清候选/不换页；event 只一次成功事实；跨 Session 旧响应无效（M/I）**P0** | P0 |
| **B-DD-T14** 候选清理、互斥与隔离恢复 | B13、B14、B07；PI-27、05、25；T19 | 候选 A 未用可清；候选 B 已归档/共享/被草稿/准备/读取或导出占用；候选 C 在 adopt 被中断 | 对 A clean 正常确认；对 B 检查拒绝码且资源仍可读；候选 A clean 与 adopt 交替竞态；隔离后 `CRASH_BEFORE_COMMIT` 重开；`RESTORED_FILE`/恢复 | 只有满足未归档/未在途/无其他占用且用户确认的 A→CLEANED；任务/尝试/调用/来源/历史不删；B 拒绝 RESOURCE_BUSY/STATE_CONFLICT 原件未动；A 与 adopt 最多一方生效；隔离后中断重开复原或按已提交完成，未判明保留保护不误报 BROKEN；不可恢复删除无回滚路径；重复 clean 幂等；外部留存说明在 UI（A/M/I）**P0** | P0 |
| **B-DD-T15** 单/双格、页面草稿与保存 | B09；PI-28、13、14、04；T17/T01 | 保存两张以上画格版本（旧/新可区分）、非空页名；新页和已有页各一 | 组 `SINGLE(FULL)` 与 `STACKED(TOP,BOTTOM)`；暂存 seq 1/2 后读取；正式保存（new orderRevision、existing base+linkRevision）；双→单无 keepFrom/有 keepFrom；单→双保留原图；重启/恢复后比对 base | 草稿不建正式页/不影响版本；恢复重建未保存状态；新页仅末尾增加一次、首版/逐格引用/页序/revision/receipt 同事务；已有页改不改页序；缺槽/缺图/空格阻止正式；keepFrom 必须用户明确保留实际版；冲突保留输入，不替换原页/旧版；`ROLLBACK` 无孤页；binding/sequence 正确（U/M/I/A）**P0** | P0 |
| **B-DD-T16** 页面保存四态、保存后继续编辑、离开保护 | B09；PI-28、09、13、14；T17 | 页面草稿 seq8/9；保存期间新输入；可注入 NEW_ORDER/STRUCTURE_CONFLICT/LOST_REPLY/NO_RECORD；dirty tab | 用 submitted seq8 保存期间编辑 seq9；收到回执再暂存；注入冲突、丢回执、读失败；关闭调用 requestLeave 后取消/放弃/保存 | 保存 8 成功不丢失/不覆盖 9；9 仍 dirty 绑定新基准后暂存；旧 seq8 迟到不覆盖/不复活；CHECK/FAILED 保留全部输入且不重复写；UNKNOWN 查原 receipt 不重提；读失败保留本地草稿；取消离开保留 dirty，明确 DISCARD 仅 through 指定 seq，保存成功后再检查新输入；收据/草稿次序证据一致（M/I/A）**P0** | P0 |
| **B-DD-T17** 页序整序、页序冲突 | B10；PI-29、19、34；T05/T17 | 项目至少 3 页 `Order(PAGES)` 当前 revision；另一客户端改顺序 | 读取 order 整序反转/移动；提交 full `PageOrder`；注入 `NEW_ORDER`；重复提交同号；`ORDER_CHANGED` 后重读 | 成功只改 order.revision/member 顺序，`Counts.versions`+0、页面版本不动；新页末尾只在 savePage 登记；`NEW_ORDER`→STRUCTURE_CONFLICT 无写入、保留本地列表、重读后用户再确认；不存第二份顺序表；事件不触发自动重排；同号重放返回原结果（U/M/I/A）**P0** | P0 |
| **B-DD-T18** 逐格换图与同图多位置 | B10；PI-30、19、09、04；T02/T03/T05 | 页面双格上=甲1、下=甲1（同帧同版），另有新版甲2；另有另一个未决 CHANGED 原因 | 只选上格 SlotChange(original=甲1,replacement=甲2)，下格用户确认沿用/其 otherDecision 明确；注入 NEW_ORDER/NEW_BASE/conflict；不选择任何无替换 | 只上格换甲2、下格仍甲1，新页版+1；未选/未确认位置不被推断复核，另一 Issue 保留；`otherDecisions` 仅来自原 Issue 的 revision/choice/reason；无效替换不增版；CHECK 展示 differences 并保原页/历史问题；成功后旧页仍甲1，B 不重写/删引用（M/I/A）**P0** | P0 |
| **B-DD-T19** 固定导出预检、样稿与缺图 | B11；PI-31、05；T05/T12 | 2～3 页可读；分别有空槽/缺原件/未决问题；`freezeExport` 可得 lease | 从 `PageRange` 全部/连续子范围调 `freezeExport`；预览逐页 acquire；对 `MISSING_FILE`/坏图/空槽；`sampleRequired=true` 用户拒绝/同意；无问题 | 冻结页序/页版/版式/逐格用版一致；空槽/缺图/不可读定位且整批阻止（样稿也阻止），无发布；读取不用缓存；预览后关闭 handle+releaseExport；有未决需单独样稿确认，拒绝零输出，同意才标样稿；正式/样稿文件名/UI 区分，不强制水印；范围外/越界返回错误（M/I/A）**P0** | P0 |
| **B-DD-T20** 确认后并发变更、覆盖与部分发布 | B11；PI-31、05、35；T05/T12/T14 | 已预览对应 snapshot；确认启动前/中另开操作换图、调序、新增页；目标文件已存在；发布第 2 个文件失败 | 在 preview→confirm 间换图/改 order；重新 freeze 比较；确认覆盖/不确认；让多 PNG 中某个 publish 失败，PDF 单文件失败；检查临时/最终目录 | 任何 order/pages/refs/problems 变化→释放本次 lease、刷新再次确认，不能沿用旧确认；导出期间并发换图/调序不改当前 PNG/PDF 结果；已有文件无明确覆盖不写、旧文件仍在；未发布临时 `abandon`；部分 PNG 只报已发布项，不把整批标成功；所有出口释放 lease/句柄（M/I/A）**P0** | P0 |
| **B-DD-T21** 导出句柄、取消与异常释放 | B11；PI-31、33；N09/N10/T12 | 多页大图；可阻塞 acquire/渲染；注入异常/取消/重复释放 | 下载中取消；某页解码异常；成功结束；两次 releaseExport/重复 close；`TaskManager.cancel` 运行中 | 所有路径终于关闭 `ImageHandle` 并释放 lease；重复释放幂等；取消后不 publish 未完成临时文件，已发布实际结果不撤销但如实报告；缺图/错误不调用发布；不因 `TaskManager` 完成断言导出成功；内存不累积全部页面位图（U/M/I）**P0** | P0 |
| **B-DD-T22** 用量、调用账本、历史与混合币种 | B12、B14；PI-24、25、34；T09/T10 | 一次 attempt 2 张图，模拟无费用；真实模拟返回 token/费用缺一项、两种币种；失败/取消已有用量 | 查 `TaskHistoryQuery`/`UsageViewMapper`；模拟 vs 真实；缺失字段；取消后保留用量；删候选/清理后重查；筛选任务/状态 | 每实际推理 call 独立记录且比 UI 展示一致；模拟与真实分列、模拟不计真实费用；缺失 `null→未知`不写 0；币种分列不混加；保留失败/取消/被清理候选的调用历史；TaskState/attempt 与 JobState 区分；历史按 task/createdAt、ID 稳定；读失败保旧列表；没有重复记账（M/I/A）**P0** | P0 |
| **B-DD-T23** 项目切换、quiesce/resume 与旧回调 | B14、B04；PI-02、24、34；T08 | 当前项目有 QUEUED/RUNNING/UNCERTAIN 任务及未保存页面草稿；全页打开另一个项目 | 调 `quiesce(session,false)`/`true`；HOLD 旧 query/callback 后切换；切换失败恢复原 session；回原项目 `resume`/`reconcile`；释放 HOLD 迟到结果；关闭标签后事件投递 | false 不能安全交接时返回 FAILED/STATE_CONFLICT，不停止仍不可恢复的外发；true 且用户知情时持久原任务/尝试后停本地等待，原项目不再有后台写/轮询；切换成功旧回调因 session 不匹配丢弃，新项目不继承任务/选择；切换失败恢复原工作区任务和草稿；resume 不重发原推理；回原项目能查原 Task/attempt，旧 HOLD/事件不覆盖新 UI；订阅关闭幂等（M/I/A）**P0** | P0 |

**覆盖对照**：B01→T01/T02；B02→T02/T03；B03→T03/T04；B04→T05/T06/T10/T23；B05→T06/T07/T08/T23；B06→T09/T10；B07→T05/T11；B08→T11/T12/T13；B09→T15/T16；B10→T17/T18；B11→T19/T20/T21；B12→T05/T06/T22；B13→T14；B14→T06/T13/T22/T23。任务书 §6.3 的 T04、T16、T09、T10、T08、T11、T19、T01、T05、T17、T12、T14 均已映射；真实服务 T16 只做授权后的 R 层，不把模拟当通过。

## 3　技术验证计划与风险

| 编号 | 事项/样例 | 验证方法、环境与通过标准 | 失败处置/降级 |
| --- | --- | --- | --- |
| R-B-01 | **真实图像供应商 T16**：认证、模型参数、限流/超时、出图数量/撤回、查询/取图/取消能力、用量/费用字段；连接测试不带创作内容 | 选授权真实端点，先只做安全探针并记录时间/能力；经用户同意后用非敏感测试文本做最小一图；保存脱敏日志/调用账本，核对实际返回/用量；将各能力 `YES/NO/UNKNOWN` 标明。**当前未执行**，不得编造供应商结果/价格 | 不支持安全探针/能力未知则只用模拟，该端点禁用真实；接口无取消能力时按钮标不可用，保留原任务；凭据不可用时禁真实，不落明文 |
| R-B-02 | **“恰好一次”与崩溃窗口**：`DISPATCHING` 前/后、收响应后入库前、retain/adopt/link/clean 提交前后注入中断 | 在 M/I 用 `ControlledImageProvider` + persistence 故障注入逐窗口重启；断言不自动推理、不重生成、原 OpKey 可查；`UNKNOWN` 超过超时不自动降级；记录每个窗口的可见状态 | 不能证明未发送的任务保留 UNCERTAIN，UI 保留原任务与说明；不支持的 provider 不提供自动重试；给用户导出原始任务历史以便人工核对；实现不猜结果 |
| R-B-03 | **Windows 凭据存储与重启**：CredentialStore set/use/remove、重启取用、未授权/失效/系统不可用；不写盘 | 授权 Windows 测试账户；确认 `char[]` 仅在 `use` 回调短借，用后清零，不在项目库/日志出现密钥。用 `CredentialStore.status` 验状态，`CredentialState.PRESENT/ABSENT/UNREADABLE` | 原生凭据不可用/拒绝读取：禁真实请求并显示重配入口，模拟/手修编辑仍可用；不添加明文文件回退 |
| R-B-04 | **导出字体、DPI、PDFBox 打包与跨平台**：中文页码、无字库/字体授权、图片颜色/DPI、PDF 各页尺寸 | 用长页、不同宽高比、大图、30 页批次在 Windows/另一目标平台测试；检查页数/页序/比例/页码/无拉伸/回读；记录字体文件许可证和大小；用同一 `PageRenderer` 比较 PNG/PDF | 字体未获授权则不打包，仅用系统可用字体或 PDF 导出显示受限并提示；临时文件与发布明确报告；不以“PDF 可打开”当作质量通过 |
| R-B-05 | **大图/大页内存与响应**：多张 4K/8K、30 页导出、长队列、批量多次操作 | JFR/堆和句柄计数；每页只保留当前页解码/缓冲，逐页关闭；确认无泄漏；FX 线程不阻塞（操作期间可响应/进度） | 超内存风险先缩预览/限制同时解码/限制选中页面并建议分段导出；不允许 OOM 导致半成品误报成功；阈值由原型测量写配置，不冻结在契约 |
| R-B-06 | **并发、页面切换、事件丢失/重放**：同一确认双击、旧 query 迟到、`HOLD`、跨项目并发、事件重复/缺失 | `ContractFixture` 的 `HOLD/deliver`；重开、乱序投递、旧 Session 回调；用操作 ID/receipt/计数判断无重复。事件缺失时用户主动刷新仍可重查 | 事件不可靠，绝不按通知补写正式事实；旧请求丢弃后用户可重新读取；数据库唯一约束和 CAS 兜底，冲突显示差异/刷新 |
| R-B-07 | **公开骨架与契约编译一致性**：main 基线中的接口类型、构建/测试依赖、JDK21、SQLite 驱动、PDFBox/JavaFX 版本 | 组长合并公共工程后先 `mvn test` 编译声明与测试替身；逐项对照 `PI-22～34` 签名；若 main 代码/契约有冲突立即以冻结契约为准并提交组长裁定，不在模块另造签名 | 骨架未并入或版本冲突时 B 先用测试源集的纯 JDK 类型模拟边界，不把自造接口合入 main；阻塞清单交组长，状态不标通过 |
| R-B-08 | **UI 与资源生命周期**：Tab dirty、草稿恢复冲突、关闭/取消、焦点、键盘、无未授权外发 | JavaFX 测试/手工走查：单格/双格、长列表、空/失败/忙/UNKNOWN/取消；打开 `ImageHandle` 计数、订阅关闭；截图仅辅助，断言 UI state/Command 禁启用、数据不变 | 任何阻塞 FX/触发错误写或自动外发立即停止提测；保留输入、禁用危险动作并显示安全原因；不把 UI 测试当数据事务测试替代 |

## 4　开发任务及优先顺序

工时是一名 B 开发者的初估（含代码、单元/契约测试，不含真实服务审批和组长评审等待）；依赖/接口由组长公共工程交付日期决定。先做**两条 P0 最小端到端主链路**（模拟生成→候选→采纳/清理；页面→保存→换图→固定导出），再补完整异常恢复、再 P1 增强，不以 UI 壳或文档数量充当完成。每项产物需过对应测试、更新设计/追踪，不把 TODO 留成静默。

| 任务编号 | 实现内容 | 所属功能/需求 | 主要类或产物 | 依赖 | 预计工时 | 可验收结果 |
| --- | --- | --- | --- | --- | --- | --- |
| B-P0-01 | `generation` 自有数据模型、迁移与最小 Repository、ProjectTx 适配 | F06；B04、B07、B12、B14 | `GenerationSchema`、`TaskRepository/AttemptRepository/CallRepository/CandidateRepository`、临时项目 SQLite 测试 | 组长 persistence/`ProjectTransactions`、main 契约类型 | 6 h | 建表/迁移/唯一约束/索引/短事务测试通过；没有页面/草稿表或 Core 表访问；迁移失败停止不开放写 |
| B-P0-02 | 设置/凭据/能力缓存与连接测试、服务设置 UI | F06；B01、B02 | `ConnectionService`、`EndpointCapabilityCache`、`CredentialGuard`、`ServiceSettingsTab` | B-P0-01、PlatformService、CredentialStore | 6 h | 模拟可配置测试；真实测试无内容；旧 revision 结论失效；无明文钥匙；T01/T02 通过 |
| B-P0-03 | 上下文读取、提示词、生成预览与首次确认受理 | F06；B02、B03 | `ContextDraftService`、`PromptComposer`、`GenerationPreview`、`SubmissionService`、`TaskCoordinator` | B-P0-01/02、AssetQueryService、TaskId/OperationId | 8 h | 只读精确版/无源稿修改；确认一次建 1 task/1 attempt；同号幂等；参数/超限阻断；T03/T04 通过 |
| B-P0-04 | 模拟/真实适配器接口、执行 worker、调用账本和任务摘要/四态 | F06；B03、B04、B12 | `ImageProviderAdapter`、`MockImageProvider`、`TaskExecutor`、`CallLedger`、`TaskViewMapper` | B-P0-01/03、TaskManager、CredentialStore | 12 h | 模拟多图结果及调用/用量记录一致；外发前持久；不确定不重试；T05/T06/T10 变体通过；真实默认关闭 |
| B-P0-05 | 候选准备/登记、来源与图片验证、逐尝试审核视图 | F06；B04、B07 | `CandidateWorkflow.retain`、`ImageVerifier`、`CandidateViewAssembler`、`CandidateTab/FrameTab` | B-P0-04、ResourceService、CandidateService | 8 h | `prepare`→`retain` 每候选一次占用；坏图拒绝；来源/尺寸/逐尝试只读；T05/T11（前置）通过 |
| B-P0-06 | 联合采纳调用、差异/重确认、CandidateParticipant lock/link | F06；B08 | `CandidateWorkflow.adopt`、`AdoptionEvidenceBuilder`、`CandidateParticipantImpl` | B-P0-05、app 的 CandidateService、Core | 8 h | 成功唯一版本/关联同事务；两类差异 CHECK；UNKNOWN 查原键不重提；T11/T12/T13 通过 |
| B-P0-07 | 候选清理、隔离结果、恢复/互斥 | F06；B13、B14 | `CandidateWorkflow.clean`、`CandidateParticipantImpl.markCleaned`、恢复查询 | B-P0-05/06、app 清理联合用例 | 6 h | 仅确认未占用候选可清；采纳/清理互斥；中断复原；历史和正式成果保留；T14 通过 |
| B-P0-08 | 任务历史/用量账本查询与 UI、模拟/真实/未知口径 | F06；B12、B14 | `TaskHistoryQuery`、`UsageViewMapper`、`CostFormatter`、任务/审核 UI | B-P0-04/05、EventBus | 5 h | 任务/尝试/调用/候选/归档可追；未知/0/币种/模拟正确；TaskState≠JobState；T22 通过 |
| B-P0-09 | 页面排版编辑、草稿暂存/恢复、保存与离开保护 | F07；B09 | `PageEditService`、`PageDraftCoordinator`、`PageLayoutModel`、`PageTab` | B-P0-01（映射通用 UI）、DraftService、AssetCommandService、StructureService | 8 h | 单/双格、keepFrom、新页/已有页保存；草稿 seq 回执正确；离开保护；T15/T16 通过 |
| B-P0-10 | 页序整序、问题/新版提示、逐格换图 | F07；B10 | `PageOrderService`、`ReplacementService`、`IssueHintAssembler` | B-P0-09、DependencyService、StructureService、AssetCommandService | 8 h | 页序冲突保留输入；同图两格只替换选中格；未选问题保留；T17/T18 通过 |
| B-P0-11 | 等比页渲染、PNG/PDF、冻结导出、预检/样稿/覆盖/发布/释放 | F07；B11 | `ExportService`、`ExportPreflight`、`ExportSnapshotComparator`、`PageRenderer`、`PngExporter/PdfExporter`、`ExportTab` | B-P0-09、AssetQueryService.freezeExport、ResourceService、PlatformService、TaskManager | 12 h | 预览与导出共用布局；缺图整批阻止；未决需样稿确认；冻结后并发不改；逐文件发布/释放；T19/T20/T21 通过 |
| B-P0-12 | B UI 贡献、导航/定位、job/通知、可见错误与恢复状态 | F06、F07；PI-32、33、34 | `GenerationTabProvider`、`GenerationWorkspaceTab`、`GenerationViewModel` 等全部 UI；`Workbench.register` 装配 | B-P0-03～11、ui-common | 8 h | 工作台正常打开/定位/复用 tab；空/忙/失败/未知/取消可见；无新建主窗口；键盘/焦点/离开保护；T23 UI 部分通过 |
| B-P0-13 | 契约/真实 Core 联测、迁移/恢复/事件/并发回归与修复 | 全部 B；N02～N12 适用项 | 测试套件、脱敏测试报告、追踪表、缺陷修复 | B-P0-01～12、组长真实 Core/test-support | 8 h | I/A 层关键 P0 用例通过或如实记录阻塞；构建/集成证据；不得只凭 M 层通过声称系统通过 |
| B-P1-14 | 主动取消：排队零调用、能力判定、CANCELLING、迟到隔离 UI | F06；B05；T09 | `CancellationCoordinator`、provider cancel 能力适配 | B-P0-04、B-P0-08、B-P0-12；真实能力 R-B-01 | 4 h | T07/T08 通过；无能力明确禁用/保持原状；不承诺停止计费；P0 保护不得因 P1 未做退步 |
| B-P1-15 | 确定失败/取消后的手动重试与费用提示确认 | F06；B06；T09/T10 | `RetryService`、UI 重试确认 | B-P0-04/08/12、费用账本 | 3 h | T09 通过；同任务原快照 attempt+1、同号幂等；UNKNOWN/运行中/成功均拒绝；改输入需新任务 |

**初估总计约 108 小时（含 P1 7 小时）**，不含真实供应商接入的授权等待与组长公共工程延期。实施顺序先 P0-01→04→05→06（生成→候选→采纳）和 P0-09→11（页面→导出），串到 P0-08/12 后做 P0-13 与 P1-14/15；若节点紧张，P1 可经组长审批裁剪并留痕，但 P0 主链路、UNKNOWN 核对、资源释放、互斥和固定导出不能裁剪。每日/阶段完成标准是上表“可验收结果”有实测证据，而不是“已写 UI/已写文档”。

## 5　待组长确认事项

1. **公共工程合并顺序与真实 Core 可用时间**：main `5226065` 为契约/文档基线，实际 Maven 骨架若尚未合并到 main，B 需确认公共类型/编译/测试替身何时可用，避免 B 自建重复类型或绕过冻结签名。本稿不假设不存在的 API。
2. **`PageRenderProfile` 默认值/字体授权**：导出画布像素、DPI、边距、页码字号、PDF 字体文件许可证和是否随包分发；确认前只用原型值并标注待验证，不写成契约字段。
3. **真实图像服务与费用授权**：选哪个供应商/模型，是否支持安全连接测试、外部任务查询/取消/取图、用量/费用字段；未经授权不执行 T16，不把模拟成功当真实服务通过。若无可查询能力，UNCERTAIN 的长期保留/人工结案流程请组长确认。
4. **P1 取消/重试 UX 与计费提示**：取消只能“请求”，服务确认前不承诺已停止计费；重试在失败/取消后才显示，费用未知文案与确认入口统一；P1 若需裁剪请按任务书留痕。
5. **自动暂存与资源阈值**：防抖/周期、并发解码数、缓存上限、导出每批页数与内存阈值由组长/公共 UI 依据压测定；本稿的初始建议不是冻结值。
6. **任务书/契约可能的表述核对**：本稿按正式 SRS v1.1、概要设计 v1.0、契约 v1.0 与任务书 v1.0 对齐；若组长发现两份正式文件在 B 边界上有冲突，请以版本/编号/原文列给 B，B 按组长裁定修改，不自行选一种实现。

---

**交付状态**：本文件为详细设计阶段的测试与实现计划（Markdown），**没有 Word/PDF 副本；没有运行实测结果**。实现后必须从 P0 主链路补充真实执行结果，修订本文并把“待验证”改成带环境/命令/证据的结论；不得把计划当测试通过。
