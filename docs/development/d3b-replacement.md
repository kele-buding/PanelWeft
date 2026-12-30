# B-S2-03 逐格核对与换图（后台增量）

2026-12-30 · 张赵翔（角色 B） · 分支 `feature/B-S2-03` · 基于 `feature/B-S2-02@d3987cd`

## 代码框架与工程知识点

- **依赖方向**：新增的 `generation.page` 代码只依赖 `core-api` 冻结端口和 B 自己的
  `PageDraftCoordinator`。不依赖 `core`、`asset-editor` 或 `app` 实现，不直接读取 Core 表或资源。
- **只读提示，权威在 Core**：逐格旧版取当前 `Detail.content` 的 `PageLayout`；新版只取
  `AssetQueryService.versions(Purpose.LAYOUT)`；原因只取 `DependencyService.impacts` 返回的
  `Issue.positions`。B 不用资源号、图片相同或目标版猜另一个格位。
- **不可变意图与条件校验**：选中的 `SlotChange` 只能引用该位置当前实际版，替换版必须
  不同于原版且是可用（`AVAILABLE` 且 readable/selectable）的已保存画格版本；同一位置只能
  出现一次。`otherDecisions` 只能逐字段复制原 `Issue` 的 output/actual/target/revision，
  choice 与 reason 由用户给出，不能把未选位置自动当作已复核。
- **稳定草稿与同号提交**：`freeze` 在验证成功后调用 `PageDraftCoordinator.beginEdit()` 占
  sequence，`preview` 用 `store(session, mark, swap)` 写 Core `DraftService`；`commit` 的
  `Write.submitted` 必须是同一 `DraftMark`。预览后被新编辑占走序号则拒绝提交，避免用旧确认。
- **四态交付**：`OK` 才做 `formalSaveSucceeded`；`CHECK` 把 `Problem.differences` 原样返回并
  保持脏稿/原页；`FAILED` 保留输入；`UNKNOWN` 不重复 `replaceSlots`，通过
  `AssetCommandService.receipt(Query, OpKey(project, REPLACE_SLOTS, oldId))` 查原回执，匹配
  `Receipt.key` 的 `OK` 才推进正式下界。

## 已实现

- `ReplacementHints`：页引用、`linkRevision`、`PageLayout`、Core `Issue` 列表与逐格
  `PositionHint(actual, versions, causes)`。
- `IssueHintAssembler`：将 page detail、impact batch、按资产归并的版本列表组装为逐格提示；
  仅将 `Issue.positions` 中的 `TOP/BOTTOM/FULL`（大小写无关）归到对应槽，未知字符串不猜。
- `ReplacementService`：
  - `loadHints(Session, Ref page)`：detail → impacts → 每个实际画格资产的 `versions(LAYOUT)`；
    相同资产（同图出现在两格）只查一次；任一读失败返回失败，不显示空清单；
  - `buildSwap(...)`：选中位置/原版/新版/其他决定校验，返回 `Swap`；
  - `issueDecision(...)`：从原 Issue 的字段生成 `Decision`，只允许用户显式 choice+非空理由；
  - `freeze(...)`：验证后占稳定草稿序号；
  - `preview(...)`：写 `DraftService.put(Swap)`，不调用正式写；
  - `commit(...)`：`replaceSlots(Write, Swap)`，核验 `REPLACE_SLOTS` 回执，成功才推进；
  - `reconcile(...)`：原 `OperationId` 查 `receipt`，不重提，外层失败/查空/未决保留状态；
  - 支持将 `step` 原样写入 `Write.step`；B-S2-03 本轮没有计划交接 UI 集成。
- `ReplacementDraft`：冻结后的 hints/swap/submitted 标记，要求与当前 hints 的 page/linkRevision
  相同。

## 本地测试证据

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
.\mvnw.cmd -B -ntp clean verify
```

`ReplacementServiceTest` 8 项：

- 同图两格共用旧帧时只根据 `Issue.positions` 归因，两个槽都显示实际版，版本只查一次，未知
  `SIDE` 字符串不臆测归到 TOP/BOTTOM；
- impacts 或 versions 读取失败返回失败而非空列表；
- `SlotChange` 的选择/重复位置/错误原版/同版本/未知替换版/FULL 错位均拒绝；
- `Decision` 必须复制原 Issue 的原依据、revision，空理由/未知 issue/无 target 拒绝；
- 预览在 seq1 写 Swap，同 DraftMark 提交，`Write.step` 原样传递，成功后 formalSequence=1；
- 预览后新的编辑使旧预览 commit 返回 `STATE_CONFLICT` 且零 `replaceSlots`；
- CHECK 保留草稿、返回 VERSION_CONFLICT、不推进正式下界；
- UNKNOWN 只按原 `REPLACE_SLOTS` 回执核对，成功后 formalSequence 推进且 replaceSlots 次数仍为 1，
  回执查询失败保持 UNKNOWN。

结果：`generation` 96 项、根工程 clean verify 633 项通过，失败/错误/跳过均为 0。
这些测试使用冻结接口替身，不是真实 Core 的 `DependencyService.impacts`/`replaceSlots` 联验。

## 尚未完成（B-S2-03 未验收）

- 没有换图确认页/JavaFX 位置选择 UI，也没有接入 `PageTab`；当前只交付后台服务与纯模型。
- 没有与真实 Core `DependencyService.impacts`、`AssetCommandService.replaceSlots` 的项目
  联验；未确认真实 `Issue.positions` 字符串格式与版本列表排序。
- 计划交接的 `Write.step` 参数虽已支持，但 `PlanHandoffCoordinator` 联验未做。
- 同图两格换图后真实页版/历史页/未选原因保持由 Core 验证；当前测试只验证请求构造与本部门
  状态推进，不替代 Core T18 断言。
