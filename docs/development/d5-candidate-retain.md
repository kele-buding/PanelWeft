# B-S3-01 候选登记与来源预览

2026-12-28 · 张赵翔（角色 B） · 分支 `feature/B-S3-01` · 基线 `feature/B-S2-01@3d70bca`

## PR #20 最终修订 · 2026-12-30

基线 `99c324d` 实测两条路径都会让下一项合法生成收到 RESOURCE_BUSY。受理前中断只有 B 操作号，Core 没有可供清单发现的记录。PREPARING 中断则缺少准备结果归属，原核对永远返回 UNKNOWN。修订保留普通查询的保护语义。**原项目点工作台“核对操作”**，本会话可先核对一次，结果未送达时独占重开后再点。即使清单为空也会检查本地交付。已登记或确认失败的结果仍需人工确认交付。

- **B20-05**（`ce1f767`）在项目独占、Generation 停稳、Core 写入暂停和数据库恢复完成后，在项目写事务里对照 B 成功调用、当前候选、原键、原准备所有者和 Core 受理与占用。已有受理走原回执。未受理且本会话准备有效时，原号、原参数走正式写入器重新核验并续作。旧会话凭据已释放且无竞争结果时，Core 先按原号记确定失败，再由 B 关闭尝试，保留原图、来源和调用。核实不足不放行。
- **B20-06**（`0691ef4`）TEMP_READY 领取时记录会话与修订。同会话只重放确切的准备回调。无结果时保留现场。旧执行者已停、旧准备已清理且无登记冲突，才可让对应 PREPARING 回到 TEMP_READY。重新检查候选专属路径、长度、摘要并本地准备，联合登记前再核 Core 实际摘要。原件损坏按本地不可恢复收尾。交付和执行位与远端成功事实分开，恢复期间不会推理或扣费。
- **B20-07** 保留 Generation V1、V2 和原 checksum，未改冻结契约。正式旧项目按序升级，异构开发库同号异 checksum 拒开。#20 先合入后，#24 基于最新 main 追加 V3（gen_remote_image）、V4（fetch_claim）。未修改其他成员分支。
- **联验**（`8fea682`）INT-B20-01～16 通过。Generation 及上游 136 项、App 及上游和 clean verify 各 653 项通过，60 项专项连续三轮通过。包含子 JVM 强制中断、数据库回滚与失联、迟到回调、项目隔离及历史库完整性。[详细条件、迁移校验值、逐项断言和实窗结果](b20-integration.md)。

## PR #20 上轮组长集成复验 · 2026-12-30

[真实联合验收](b20-integration.md)已补齐 B20-03。服务装配见 `555a831`，联测及修复见 `ad26cb8`。正式应用通过 GenerationModule 注入真实参与端、受限项目事务、原回执查询、请求摘要核验及准备服务。下文保留 B 作者的原始基线和单模块证据。

- B20-01 在联合事务复验 DELIVERING/READY 和当前成功调用证据，attach 写三行，Core 随后写占用和回执。新登记成功后只读验证。V2 缺失联合写入时禁止补写成功。
- B20-02 工作台展示原号结果前核对候选、任务、资源和登记号。未决及查空继续保护。核实错误准备的失败回执也不能收尾当前候选。交付确认失败可单独重试。
- B20-04 核实原键、请求和诊断后才收尾。已登记失败可再核对准备释放，保留远端成功和原件。V2 追加准备所属会话，旧准备不复用。

## B 作者原始实现

- `CandidateViewAssembler`：只读 B 的任务、尝试和 `gen_task_input` 快照，生成冻结的
  `CandidateView(GenerationSource, ResourceId, revision)`；不读取当前资产版本，不写正式稿。
  输入顺序、来源、分镜、原画格、服务快照、提示词、参数和确认时间全部取自
  `gen_task`/`gen_task_input`/`gen_candidate`。当前 B 输入表没有保存 `Link.sourceNovel` 和
  `chapterIndex`，这两项在预览中为 null。
- `CandidateParticipantImpl.attach`：在 app 的项目事务内同步核对候选身份、任务、尝试、序号、
  可读状态、准备占用、资源号、远端成功证据、来源完整性、当前任务尝试、任务未取消以及
  `PreparationId` 未被其他候选占用。通过后在**同一事务**写入候选 `AVAILABLE`、尝试
  `CLOSED`/`READY`、任务 `SUCCEEDED` 和 `available=1`，随后由 Core 同事务执行占用并提交回执；
  任一步失败随外层事务回滚。它不另开事务、不等待未来、不直接写 Core；异常统一转成失败结果。
- `CandidateWorkflow`：
  - `retain` 先把随机 `OperationId` 持久化为 `retain_operation_id`，再调用
    `CandidateService.retain(new Write(...), Incoming)`；正式装配对已分配操作号的候选优先核对原键。显式恢复的例外条件见本文开头。
  - 正常新登记时，联合事务内的 `attach` 已写入候选和任务成功结果，后续 `verifyCommitted` 只做幂等核对
    与视图装配，不再以独立事务补救成功状态。
  - `UNKNOWN` 保留原操作号和 `RETAIN_PENDING`；Core 回执与原操作不匹配时不强行成功。
    `OK` 后本地读取失败返回待核对，保留原操作号。
  - `reconcileRetained` 提供给 app 的对账入口：通过冻结的 `AssetCommandService.receipt`
    按原 `OpKey` 查询，查到成功回执则幂等落实到 B，仍为 `PENDING/UNKNOWN` 时保留原操作号；
    确定失败则走失败收尾。查询失败或查空不会换号重提。
  - 确定失败时把候选置 `RETAIN_FAILED`、关闭尝试并释放执行位，保留远端成功证据和原件；
    若注入了 `ResourceService`，释放准备占用，释放结果不明时返回待核对而不宣称收尾完成。
  - `view` 可只读获取来源预览；`reject` 只把 `AVAILABLE` 候选标记为 `REJECTED`，保留原图、
    来源、历史与任务成功记录，不调用 Core，不改正式稿。
  - `lock`、`link` 和 `markCleaned` 在 B-S3-02/B-S3-03 接入前明确失败，避免误采用或误清理。

## B 原分支测试证据（19892ff）

`generation/src/test/java/org/panelweft/generation/candidate/CandidateWorkflowTest.java` 新增 8 项：

1. 首次登记持久化操作号，联合事务内 `attach` 写入候选 `AVAILABLE`、任务 `SUCCEEDED`、尝试
   关闭、执行位释放；再次登记不重复调用 Core；
2. 首次 Core `UNKNOWN` 保持 `RETAIN_PENDING`，重试复用同一 `Write.id`；
3. Core `FAILED` 落 `RETAIN_FAILED`、关闭尝试、释放执行位，保留远端成功证据并释放准备占用；
4. 来源预览与保留的任务快照一致，错误 revision 拒绝、正确 revision 的“不采用”保留候选和历史；
5. 参与者核对身份、操作号、资源、准备占用、远端成功证据及重复 `PreparationId`；
6. 删除来源输入后预览、参与端核对和 Core 调用前检查均阻断，且不消耗候选；
7. 原操作对账查到成功回执时幂等落实为 `AVAILABLE`/`SUCCEEDED`，重复核对不再查询；
8. 原操作对账未决或查询失败时保留 `RETAIN_PENDING` 与原操作号。

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
.\mvnw.cmd -B -ntp clean verify
```

`generation` 模块 49 项、根工程 clean verify 150 项通过（失败/错误/跳过均为 0）。测试使用真实
SQLite B 表、真实 B 仓储和记录型 `CandidateService`/`AssetCommandService` 替身；没有向真实
供应商发起请求。替身按“Core 返回非 OK 则回滚 `attach` 写入”的方式模拟联合事务，不代表真实
app/Core 联合测试已经通过。

## 原分支交接时的缺口及当前状态

- B20-03 已完成。从保存的分镜到可用候选均使用真实服务，仅模型边界使用 MockImageProvider。工作台可交付登记回执。完整生成工作区和真实服务仍由 B 后续接入。
- B-S3-02 的 `lock`（采纳前双重过期与锁定）和 B-S3-03 的 `link`（正式采用关联）尚未接入，
  当前会对采用明确拒绝。
- 没有候选浏览或放大预览页。已接入 GenerationPort 的本地状态、登记核对及会话交接，远端未决恢复仍待接入。
- 没有主动清理入口；`markCleaned` 返回失败，候选和原件不删除。
- B 的任务输入表未保留 `sourceNovel/chapterIndex`；如需在候选来源中保存小说章节归因，
  需要后续 B 迁移和与 Core 的确认。
