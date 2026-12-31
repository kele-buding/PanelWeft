# B-S2-03 逐格核对与换图

2026-12-30 · 张赵翔（角色 B） · 分支 `feature/B-S2-03` · 基于 `feature/B-S2-02@d3987cd`

> 保留原分支基线和当时的测试记录。#31 集中修订后的联验、限制与装配步骤见[模块 B 页面集成记录](b-page-integration-revision.md)。

## 代码框架与工程知识点

- **依赖方向**　换图通过 `core-api` 端口调用项目服务，弹窗复用 `ui-common` 组件与主题。
  本模块不依赖 `core`、`asset-editor` 或 `app` 实现，不直接读取资源或项目表。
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

- `ReplacementHints` 将实际页版、引用修订、版式、原因和逐格候选绑定到查询会话。
- `IssueHintAssembler`：将 page detail、impact batch、按资产归并的版本列表组装为逐格提示；
  仅将 `Issue.positions` 中的 `TOP/BOTTOM/FULL`（大小写无关）归到对应槽，未知字符串不猜。
- `ReplacementService`：
  - `loadHints` 核对当前页版、实际格位和影响。版本查询按资产复用，沿用请求号和修订继续分页。
    失效时丢弃旧批次，从首批重读一次。重复失效或读取失败时向调用者报告。
  - `latestSwapDraft` 只查该页版的换图稿。`restore` 保留原草稿号与序号，重查页面、原画格、
    替换候选和其他决定对应的原因。版本、引用或决定依据已变化时保留原稿并阻止沿用旧预览。
  - `buildSwap(...)`：选中位置/原版/新版/其他决定校验，返回 `Swap`；
  - `issueDecision(...)`：从原 Issue 的字段生成 `Decision`，只允许用户显式 choice+非空理由；
  - `freeze(...)`：验证后占稳定草稿序号；
  - `preview(...)`：写 `DraftService.put(Swap)`，不调用正式写；
  - `commit` 核对会话和序号后调用 `replaceSlots`，仅匹配原操作键、草稿绑定和页面资产的回执能推进正式下界。
  - `reconcile` 只查原键，待核对期间阻止再次提交。计划内提交保留 `Write.step`。
- `ReplacementDraft`：冻结后的 hints/swap/submitted 标记，要求与当前 hints 的 page/linkRevision
  相同。

## 原分支测试记录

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

## #31 联验与交接

`ReplacementDialog` 支持逐格选择正式版本、查看影响、填写其他决定、暂存预览与确认提交。
`PageIntegrationTest` 通过真实 Core 验证同图双格只改上格、明确保留下格、旧版可读和过期原因拒绝恢复。
`PageWorkbenchProbe` 在测试装配中走通换图和页版刷新。正式入口随 `PageTools` 装配，
跨模块计划交接和重启后待处理操作的交付确认由组长接入。
