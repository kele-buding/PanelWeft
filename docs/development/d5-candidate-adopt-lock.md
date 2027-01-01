# B-S3-02 双重过期与联合锁定（参与端增量）

2027-01-01 · 张赵翔（角色 B） · 分支 `feature/B-S3-02` · 基于 `main@88bc02b`

## 代码框架与工程知识点

- `CandidateParticipantImpl.lock(Write, CandidateCommand)` 由 app 在 Core 的同一次短事务内、
  `CandidateCore.register` 之前同步调用；它不打开事务、不等待 future。它只接受 `Adoption`，
  对 `Incoming`/`Cleanup` 等非采用命令拒写（清理首版仍保持拒绝）。
- `lock` 先读本模块当前候选，核对 `AVAILABLE` 状态、`revision` 等于 UI 提交的
  `CandidateView.revision()`、原图 `resourceId` 等于 `view.image()` 且
  `Access.AVAILABLE`，再用 `CandidateViewAssembler` 从 Repository 的 task/attempt/inputs/
  originalFrame 重建当前 `CandidateView`，必须与 Adoption 的 `selected` 完全相等；不信任
  UI 自报来源。若 `matchesImage` 校验器在，也核对准备原图与 `downloadedSha256`。
- `GenerationRepository.lockCandidateAdoption` 的条件更新只在候选仍 `AVAILABLE`、
  指定 revision 精确匹配、尚未有其他 adopt_operation_id 时设置本次 `adopt_operation_id`
  并递增 revision。它只是**事务内可见的锁定标记**；Core `register` 返回 CHECK/异常、
  或 link 失败都会让整笔 app 事务回滚，候选回到 AVAILABLE，不留下持久的 ADOPTING 状态。
- `CandidateParticipantImpl.link(Write, CandidateId, Ref)` 由 Core 在 provisional
  receipt 写入之后、最终提交之前调用；`linkCandidateAdoption` 要求候选仍 `AVAILABLE`
  且 `adopt_operation_id` 等于本次 write 的操作号，才在同一事务写 `ADOPTED`、
  `adopted_asset_id/adopted_version_id`、`adopted_at` 并递增 revision。若此更新失败或抛错，
  Core 的正式资产版本、operation、receipt 一起回滚；只有全部成功事务才提交并通知。
- “双重过期差异”（生成时 inputs/原稿 vs 当前值）由 Core `AdoptionWriter.register`
  的 `Problem.differences` 返回（输入和目标可同时列出）；B 的 `lock` 只验证 selected
  的冻结来源与候选身份，不把当前资产值预填回 Adoption，也不会因为还未核出的差异拒绝
  lock。确认后的重新 Adopt 须由 B-S3-03/UI 的新操作号与 Evidence 完成（见“尚未完成”）。

## 已改

- `GenerationRepository`：
  - `lockCandidateAdoption(session, candidateId, expectedRevision, operationId)`：按状态、
    revision、无旧 marker、可读原件与项目归属做条件 `UPDATE ... adopt_operation_id,
    revision+1`；
  - `linkCandidateAdoption(session, candidateId, operationId, frame, adoptedAt, message)`：
    按操作 marker 条件写 `ADOPTED` 与正式 Ref/时间，并核对尚未 adopted 过。
- `CandidateParticipantImpl`：
  - 替换 `lock` 的“候选采用锁定尚未接入”占位为上述校验 + Repository 锁定；
  - 替换 `link` 的“候选采用关联尚未接入”占位为 `ADOPTED` 关联；
  - `markCleaned` 仍明确失败，首版无候选清理。

## 本地测试证据

`CandidateWorkflowTest` 新增 3 项（原有 16 → 19）：

- `adoptionLockMarksAndLinkCommitsTheAdoptedCandidate`：真实 SQLite 的 AVAILABLE 候选经
  `lock` 后仍 AVAILABLE，`adoptOperationId=本次 write`、revision+1；同一事务序列
  `link` 后 ADOPTED、正式 Asset/Version、`adoptedAt`、revision+2、message 均为预期；
- `adoptionLockRejectsStaleRevisionImageSourceAndNonAdoptionCommands`：revision+1、不同
  resourceId、来源提示词变化、`Incoming` 非采用命令均 STATE_CONFLICT，候选不变；REJECTED
  状态也被拒；
- `failedAdoptionTransactionRollsBackTheLockAndLinkDecision`：同事务模拟 Core
  CHECK（VERSION_CONFLICT）后回滚，候选仍 AVAILABLE、无 marker、revision 不变；模拟
  Core 已提交后 `link` 失败也回滚；未 lock 直接 link 被拒。

`CandidateIntegrationTest` 新增 2 项（真实 app/Core/Generation SQLite 联验，36 → 38）：

- `int17AdoptionLockAndLinkCommitOneGeneratedFrame`：经真实 `CandidateService.adopt`，
  B 的 lock/link 与 Core 的正式 version/receipt 一起提交；candidate ADOPTED、adopt
  operation 与 receipt 一致、asset_version 恰好 +1；同 `Write` 重放返回同一 receipt；
- `int17FailedLinkRollsBackCoreVersionAndLeavesCandidateAvailable`：SQLite trigger 让 B
  写 ADOPTED 时失败，整单回滚；asset_version 不变、无 ADOPT receipt、候选/原图/任务
  与操作前一致；Core 留下失败 operation 行（非成功）；去 trigger 后用新操作号重试 adopt
  成功。相同旧 Write 重放会返回此前的确定失败，不能冒充重试成功。

结果：`generation` **237 项**、`app` **262 项**、根工程 `clean verify` **845 项**通过，
失败/错误/跳过 0。无真实模型、真实密钥或付费调用。

## 尚未完成（B-S3-02 / B-S3-03 未签收）

- 未实现 `CandidateWorkflow.adopt` 的 B 侧用户入口/重确认 builder：首次
  `observedInputs`/`expectedFrame`、CHECK 的两类差异展示、Evidence 确认后换新
  `Write.id` 重试等 UI/流程属于后续 B-S3-03 范围；本轮只完成 `lock/link` 参与端。
- 未在 app 真实联验中实际让“输入”和“原稿”**同时**过期并断言两条 `Problem.differences`；
  本轮只验证了真实 Core 成功 adopt 与 link 失败回滚，已有 Core/CandidateFixture 测试
  覆盖差异模型本身。
- 没有采用页/确认采用 UI、`ProjectService.pending` 未决原键核对流程、`ProjectService`
  级确认交付或选择新建/重绘的结果展示。
- 未做真实并发窗口、审计级脱敏实测、真实断电或多端验收。
