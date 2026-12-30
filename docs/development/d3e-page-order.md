# B-S4-08 页序移动与冲突（后台增量）

2026-12-30 · 张赵翔（角色 B） · 分支 `feature/B-S4-08` · 基于 `feature/B-S2-05@3761392`

## 代码框架与工程知识点

- **冻结权威**：页序读 `StructureService.order(Query, OrderKind.PAGES)` 的
  `Order(revision,members)`；提交只调 `StructureService.reorderPages(Write, PageOrder)`。
  B 不建页序表、不改页面 Ref、不调用 `savePage`，纯调序只允许推进结构修订。
- **完整置换**：`PageOrder` 每次提交完整的成员数组（含未移动项）；`reorder`/`submit`
  验证与当前 `members` 集合相同、无漏员无重复、数量一致，绝不提交差异或自动补位。
- **稳定草稿与序号**：复用 `PageDraftCoordinator`（同一 `DraftId`、单调 sequence）。
  每次有效移动/重排调用 `DraftService.put(session, DraftMark(draftId,seq),
  PageOrder(expectedRevision, localOrder))`；正式 `Write.submitted` 必须等于该次暂存的
  `DraftMark`。重开 `restore` 用 `DraftService.read(Query,DraftId)` 的 `DraftHead.sequence`
  继续递增，不重置为 1。
- **不自动合并**：`submit` 收到 `CHECK/STRUCTURE_CONFLICT` 时只返回差异，不改本地次序。
  `reload` 重读最新 Order，更新 revision/members 但保留 `local`；并清掉已确认标记，用户
  确认后必须重新暂存新的 `PageOrder`（新 sequence）再提交。成员集合已变时，旧本地次序
  不满足完整置换而被 CHECK 阻止。`UNKNOWN`/回执 key 不匹配不推进 revision 或正式下界。

## 已实现

- `PageOrderEditing`：`session`、当前修订/基准成员 `members`、本地完整 `local`、
  `PageDraftCoordinator`、`stagedRevision`/`stagedSequence`；`staged()` 绑定到当前
  coordinator 的 localSequence。
- `PageOrderService`：
  - `open(session)`：读 PAGES `Order`，新建稳定 DraftId 的 coordinator，local=members；
  - `restore(session, draftId)`：`DraftService.read` 读回整序草稿，用原 DraftId 和
    DraftHead.sequence 重建 coordinator，local=草稿成员并视为 staged；
  - `latestPageOrderDraft(session)`：通过 `DraftService.list(Window,null)` 后逐条
    `read`，只读查找最近可读的 `PageOrder` 草稿（按 savedAt 倒序），返回其 DraftHead
    供重开 UI 找到同一 DraftId；空列表返回 `OK(Optional.empty())`，不写任何状态；
  - `move(editing, from, to)`、`reorder(editing, local)`：完整置换校验后 `beginEdit` +
    暂存 PageOrder，成功时返回 staged=`stagedRevision=revision, stagedSequence=mark.sequence`；
  - `submit(editing, operationId)`：未 staged/序号不匹配/已放弃不调用 Core；
    `Write(session, opId, null, submitMark, null)` 与同一 PageOrder 提交；`OK` 验证
    `Receipt.key == OpKey(project, ORDER_PAGES, opId)` 且 `structureRevision` 非空，更新
    revision/members 并 `formalSaveSucceeded(mark)`，返回 `PageOrderSubmission`；
    `CHECK` 原样返回，`UNKNOWN`/key 错/无结构修订均不推进；
  - `reload(editing)`：只重读 `Order`，替换 revision/members，不改本地次序；
    保留旧 `local` 并清空 staged 标记，避免用冲突前的 mark 穿过确认。
  - `acceptCurrentOrder(editing)`：仅由用户显式调用，接受重载后的当前完整成员集合并把
    `local` 设为该集合（保留同 DraftId/coordinator，清 staged）；`reload` 本身绝不自动调用它。
- `PageOrderSubmission`：成功后的下一编辑态（新 revision）与本次 Receipt。

## 本地测试证据

`PageOrderServiceTest` 11 项（fake StructureService/DraftService）：

- open 读 revision=5 的 [A,B,C]；`move(0,2)` 暂存完整 `PageOrder(5,[B,C,A])`
  seq1；submit 的 `Write.submitted` 恰好该 DraftId/seq1，Receipt.structureRevision=6，
  下一 editing revision=6、staged 失效、formalSequence=1，且未产生页面版本/未再 put；
- 注入 `STRUCTURE_CONFLICT`：本地 [B,A,C] 保留，原 revision 不推进；reload 后 revision=6、
  members 为新顺序，staged=false；未重新暂存就提交返回 STATE_CONFLICT 且零 reorderPages；
  `reorder` 后 seq2 再提交成功（PageOrder.revision=6，成功 revision=7）；
- 已暂存后 `restore(session, draftId)` 恢复同一 DraftId、local、sequence1、revision5；
  再次 move 得到 seq2（不重置）；
- reload 遇到成员集合多出新页：保留本地旧序列不变、不自动合并，`reorder(local)` 返回
  CHECK/STRUCTURE_CONFLICT 且不 put、不调 reorderPages；显式 `acceptCurrentOrder` 后
  seq1 的 coordinator 继续用于新 move，seq2 暂存并按 revision8 提交成功（下一 revision9）；
- 漏员、重复成员、无效 move 返回 CHECK/FAILED；未暂存 submit 返回 STATE_CONFLICT；
  上述都零 reorderPages；
- submit 返回 UNKNOWN 或回执 key 不匹配：revision 仍 5、formalSequence 仍 0、原 staged
  mark 可保留/核对，不把成功回执错认给本操作。
- order 读取失败/返回 SHOTS 类型：open 返回 FAILED/PERSISTENCE_ERROR；
- restore 未知 DraftId：FAILED/INVALID_ARGUMENT，且不读 StructureService；
- reorderPages 抛异常：submit 返回 UNKNOWN，revision/formalSequence 不变；同 OperationId
  再次提交可完成并收到 structureRevision=6，证实原 staged mark 未丢；
- 成功提交后的 editing staged=false；不重新暂存立即再交返回 STATE_CONFLICT，零新 write；
  move 后得到 seq2 的新暂存稿，再提交成功 revision=7。
- `latestPageOrderDraft` 空列表返回 Optional.empty；已暂存 PageOrder 后返回同
  DraftId/sequence1 的 DraftHead（供重开找回，之后用 restore 继续）。

结果：`generation` **131 项**、根工程 clean verify **668 项**通过，失败/错误/跳过均为 0。
本测试只用 fake 端口，不是与真实 Core `StructureService.reorderPages` 的联验；也未跑
UI 编号列表/翻页预览的实窗测试。

## 尚未完成（B-S4-08 未验收）

- 没有编号列表与上移/下移按钮的 JavaFX 绑定、选中页预览、冲突差异面板；本增量只有
  `PageOrderService` 状态层。
- 已有显式 `acceptCurrentOrder` 作为成员变化后的“接受当前页序”服务入口，但没有 JavaFX
  差异面板/放弃入口，也没有与 `reload` 提示的绑定。
- 未接 `PlanHandoffCoordinator`/TaskManager；没有真实 `StructureService.reorderPages` 的
  并发、重开和同号幂等联验，也未运行 B-DD-T17 的真 Core 部分。
- 未改页面样式、页版、画格引用；这些应由 Core 的原子事务验证。
