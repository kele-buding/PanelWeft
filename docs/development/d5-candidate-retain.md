# B-S3-01 候选登记与来源预览

2026-12-28 · 张赵翔（角色 B） · 分支 `feature/B-S3-01` · 基线 `feature/B-S2-01@3d70bca`

## 本轮实现

- `CandidateViewAssembler`：只读 B 的任务、尝试和 `gen_task_input` 快照，生成冻结的
  `CandidateView(GenerationSource, ResourceId, revision)`；不读取当前资产版本，不写正式稿。
  输入顺序、来源、分镜、原画格、服务快照、提示词、参数和确认时间全部取自
  `gen_task`/`gen_task_input`/`gen_candidate`。当前 B 输入表没有保存 `Link.sourceNovel` 和
  `chapterIndex`，这两项在预览中为 null。
- `CandidateParticipantImpl.attach`：在 app 的项目事务内同步核对候选身份、任务、尝试、序号、
  可读状态、准备占用、资源号、远端成功证据、来源完整性，以及该 `PreparationId` 未被其他候选
  占用。当前实现只校验、不另开事务、不等待未来、不直接写 Core；异常统一转成失败结果。
- `CandidateWorkflow`：
  - `retain` 先把随机 `OperationId` 持久化为 `retain_operation_id`，再调用
    `CandidateService.retain(new Write(...), Incoming)`；同候选用同一操作号重试。
  - Core 返回 `OK` 后才把候选置 `AVAILABLE`、设置 `retained_at`，把尝试收尾到 `CLOSED/READY`，
    把任务改为 `SUCCEEDED`、`available=1`、`percent=100`。此前不把候选或任务报告为成功。
  - `UNKNOWN` 保留原操作号和 `RETAIN_PENDING`；Core 回执与原操作不匹配时不强行成功。
    `OK` 后本地状态写入失败返回本地待核对，不丢原操作号。
  - `view` 可只读获取来源预览；`reject` 只把 `AVAILABLE` 候选标记为 `REJECTED`，保留原图、
    来源、历史与任务成功记录，不调用 Core，不改正式稿。
  - `lock`、`link` 和 `markCleaned` 在 B-S3-02/B-S3-03 接入前明确失败，避免误采用或误清理。

## 本地测试证据

`generation/src/test/java/org/panelweft/generation/candidate/CandidateWorkflowTest.java` 新增 6 项：

1. 首次登记持久化操作号，Core `OK` 后候选 `AVAILABLE`、任务 `SUCCEEDED`、尝试关闭、空白执行位
   释放；再次登记不重复调用 Core；
2. 首次 Core `UNKNOWN` 保持 `RETAIN_PENDING`，重试复用同一 `Write.id`；
3. Core `FAILED` 不把候选或任务报告为成功；
4. 来源预览与保留的任务快照一致，错误 revision 拒绝、正确 revision 的“不采用”保留候选和历史；
5. 参与者核对身份、操作号、资源、准备占用、远端成功证据及重复 `PreparationId`；
6. 删除来源输入后预览、参与端核对和 Core 调用前检查均阻断，且不消耗候选。

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
.\mvnw.cmd -B -ntp clean verify
```

`generation` 模块 41 项、根工程 clean verify 142 项通过（失败/错误/跳过均为 0）。测试使用真实
SQLite B 表、真实 B 仓储和一个记录型 `CandidateService` 替身；没有向真实供应商发起请求。

## 尚未完成

- 本分支基于 B-S2-01，组长的真实 Core `CandidateService`/`CandidateTransactions` 已在最新
  main 中；尚未把 B 分支 rebase 到该 main 并用真实 Core 事务复验资源占用、回执重放和
  `CandidateCoordinator` 联合路径。本文件的测试不声称 T05/T10 的真实 Core 部分已通过。
- B-S3-02 的 `lock`（采纳前双重过期与锁定）和 B-S3-03 的 `link`（正式采用关联）尚未接入，
  当前会对采用明确拒绝。
- 没有候选浏览/放大预览页面、没有 app `GenerationModule` 装配，也未实现 `GenerationPort`。
- 没有主动清理入口；`markCleaned` 返回失败，候选和原件不删除。
- B 的任务输入表未保留 `sourceNovel/chapterIndex`；如需在候选来源中保存小说章节归因，
  需要后续 B 迁移和与 Core 的确认。
