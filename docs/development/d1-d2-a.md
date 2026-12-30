# D1～D2 模块 A 实现与自测记录

> 2026-12-29 更新 · [正式工作台接入 A-S1、A-S2 的实测结果和未验范围](ui-01-integration.md)。以下保留原阶段记录，三方整体验收仍待签收。

2026-12-28 · 杨允喆（A）· [任务书 §5.2](development-acceptance-plan.md#s1)。本阶段从 `main` 的 `f04c856` 开始，A-S1-01～06 已提交为 `2c74f5b`。下表保留 D1～D2 的实现记录，当前状态见[第二轮整改](#pr-18-第二轮评审整改)。

| 任务 | 本地实现 | 主要自动化断言 |
| --- | --- | --- |
| A-S1-01 注册项目与编辑标签 | `AssetEditorModule`/`EditorServices`/`EditorContributions`/`NewDraftIntentCache`、两条导航、两个工具面板、`EditorTabProvider`、`UiScheduler`/`JavaFxScheduler`/`RequestToken`/`EditorEventRouter`、三个标签页壳；页面使用公共 `Ui`/`Icon`/`Ui.badge` | `EditorContributionsTest`：键唯一、views 恰为 PROJECTS/LIBRARY/EDIT、导航可见与目的地、重复注册不部分安装、标签关闭幂等、事件按会话过滤/去重/关闭后零回调、释放后拒绝新草稿意图 |
| A-S1-02 创建与切换项目 | `ProjectEntryController` + `ProjectsTab`（表单、目录选择、创建/核对、打开/切换）；`NewDraftOpener` 先以 seq 0 暂存新建设定草稿再 `Workbench.open`，满足新 `RouteChecks` 的草稿存在性校验；`ProjectFlowDouble` 模块替身 | `ProjectEntryControllerTest`：空名零调用；双击同 `ProjectId`/`OperationId` 只创建一次；创建 UNKNOWN 只查 `creation`（外层失败/内层 UNKNOWN 保持、内层 OK 经 `recent` 找真实项目并 `Optional.empty()` 确认、内层 FAILED 按原状态确认后允许新号）；自动打开用实际活动 Session 作 previous；打开失败保留旧会话；打开 UNKNOWN 核对 `current()` 只采用匹配目标；在途再次打开返回 `STATE_CONFLICT`；同名项目按 ID 区分。`NewDraftOpenerTest`：先 put seq 0 再 open、失败不打开且忘掉意图、open 失败清理空草稿 |
| A-S1-03 按类型及名称分页 | `AssetSearchModel`、`AssetBrowserController`、`LibraryTab`；`DelayedDetailQueries` 替身 | `AssetSearchModelTest`：首批 offset 0/revision null；续页沿用同请求、过滤条件与 revision 且去重；EMPTY 与 FAILED 区分、失败保留旧页；HOLD 迟到旧页不覆盖新条件；STALE_QUERY 从头重读；关闭后零回调。`AssetBrowserControllerTest`：大小写不敏感片段搜索（两份 An）、清空恢复、按 ID 选摘要再读确切详情、历史 Ref 不冒充当前版、版本历史分页首屏、旧选择迟到详情丢弃 |
| A-S1-04 接入草稿与正式保存 | `DraftCoordinator`、`SaveCoordinator`、`SaveAttempt`/`PendingCheck`/`DraftState`、`SettingsEditorController` 的 `Target` 适配；`DelayedSaveDouble` 替身 | `DraftCoordinatorTest`：自动暂存成功仅标草稿已暂存（仍相对正式版未保存）、恢复仍标未保存、在途单 put 只排队最新编辑、迟到旧 put 不覆盖新状态/不复活已放弃稿、关闭后丢弃迟到结果。`SaveCoordinatorTest`：保存 8 时双击复用同一 future 且只写一次、等待期间输入 9 改绑新基准后仍脏并暂存、保存前在途旧 put 被退休后不重排 |
| A-S1-05 保存三类设定 | `SettingsEditorController`、`SettingsEditState`/`ReferenceSlot`、`SettingsEditorPane`（同一表单按类型切换）、`EditTab`（带 draft 的 Location 一律恢复草稿，含项目页「资产 + 草稿」菜单；带 plan/step 的 Location 在步骤交接接入前只显示阻断占位，不开放保存） | `SettingsEditorControllerTest`：空名零提交；首存建 v1 并回填 base/当前版/总数；同名 CHECK 取消/再确认/新 `Evidence` 建独立档案且原档案不变；同名确认后编辑使旧凭据失效；版本冲突展示 `Change(seen,current)`、取消保留输入、重定基准保留本地内容生成 v3 且 v2 历史不变；重载当前版本丢弃本地；草稿恢复与基准已变提示；历史 exact 只读；备注空白转 null；非脏时才随事件重读。`TabLifecycleTest`：资产+草稿 Location 恢复草稿而非正式当前版；计划步骤 Location 被阻断 |
| A-S1-06 核对未决首存与冲突 | `SaveCoordinator` 四态状态机 + `PendingRecoveryCoordinator` + `SettingsEditorPane` 冲突/核对区；`EditTab` 打开时按原键恢复；恢复出的内层 CHECK 可用原 `Evidence` 确认，终态（含 CHECK/FAILED）都会移出未决表 | `SaveCoordinatorTest`：LOST_REPLY→UNKNOWN 后所有保存入口阻断且零新操作号，`receipt` 的 NO_RECORD/READ_FAILURE 保持待核对，原键 OK 只应用一次并确认交付；ROLLBACK 确定失败保留输入、新号重试成功；重开按 `pending` + 原 `DraftKey` 找回成功且不重复建版；重开恢复同名 CHECK 后确认只增一版。`TabLifecycleTest`：关闭标签丢弃迟到保存且不确认交付；离开同意序号过期拒绝丢弃；UNKNOWN 期间拒绝离开；重开按草稿 Location 恢复未决成功并更新 Location 为正式资产 |

## D1～D2 初次复验（历史记录）

Windows 11 x86-64、JDK 25 运行（`--release 21` 编译）、Maven Wrapper 3.9.11：

```powershell
.\mvnw.cmd -o -B -ntp -pl asset-editor -am test   # asset-editor 63 项，失败/错误/跳过 0
.\mvnw.cmd -o -B -ntp verify                       # 9 个模块全部成功（含 FrozenContractTest、ModuleBoundaryTest）
```

## main 同步后的适配（2026-12-28 下午）

- 新 `RouteChecks` 在 `Workbench.open` 前要求 `Location(EDIT, …, draft)` 的草稿已存在于 `DraftService`：新增 `NewDraftOpener`，工具面板新建设定时先 `put(DraftMark(draft, 0), AssetEdit(空设定))` 再打开 EDIT；`open` 失败时忘掉意图并 `discard` 空稿。该流程与真实 Core `DraftStore.Floor`/`DraftReferences` 允许的 seq 0 空稿一致。
- 项目页「恢复草稿」菜单用 `Location(EDIT, asset, draft)` 打开已有资产的草稿：`EditTab` 改为只要 `draft != null` 就走 `openDraft`，不再误读正式当前版；无 `draft` 时才按 asset/exact 打开。
- 带 `plan/step` 的 EDIT 定位（计划内手工步骤）在 `PlanStepHandoff`（D6～D7）接入前显示阻断占位、`enabled()` 不含 SAVE、`execute(SAVE)` 返回 `STATE_CONFLICT`，避免不带 `Write.step` 的保存绕过计划步骤。
- `LibraryTab.location()` 保持视图级初始定位（不随选中项变化），导航到「资产库」可复用同一标签；`activate(target)` 支持按目标 asset/exact 定位。
- 页面改用新公共 UI 组件：`Ui.button/Ui.icon/Ui.label/Ui.row/Ui.toolbar/Ui.spacer/Ui.badge`、`Icon.kind(kind)` 与状态徽标；`EditTab.location()` 在未保留 exact 时不再带 `position/linkPosition`，满足 `RouteChecks` 约束。
- 真实 Core 的草稿 `submit` 行为已对照：`DraftOperations.submit`/`DraftHandoff.rebase` 与本地“先改绑再暂存第 9 次”的顺序一致；`DraftStore.Floor.accepts` 要求已绑定草稿的 `base` 指向绑定资产，本地 `onSaveOk` 已用回执 `saved` 重建后续快照。

## PR #18 组长评审整改（2026-12-29）

首轮评审基于 `2c74f5b`，共 28 条行级意见。下表记录 `c9a908f` 当时的处理方式。草稿改绑和页面交付等逻辑的后续修订见第二轮记录。

| 评审项 | 修复方法 | 回归测试 |
| --- | --- | --- |
| P1 项目页否决自身切换（#1） | `openInFlight` 不再计入 `hasUnresolvedOperation()`，`ProjectsTab.dirty/requestLeave` 只拦截创建/交付/打开核对等真正未决；切换失败或取消复位 | `ProjectReviewTest.projectSwitchHandoffIsNotVetoedByOwnLeaveCheck`、`failedSwitchKeepsOldContextAndFormProtectionStillWorks`、`creationAutoOpenCompletesWithActualPreviousSession` |
| P1 同资产不同草稿领取回执（#2） | `ownsPending` 严格匹配 `DraftMark.draft == 当前草稿`、项目、`SAVE_ASSET`、提交序号（无本地稿时才按原键恢复）和目标资产；`recover`/`verifyUnknown` 统一登记/移除；`onSaveOk` 只按 `Binding.local` 改绑 | `SettingsReviewTest.pendingReceiptNeverLeaksToAnotherDraftOfTheSameAsset` |
| P1 重载忽略放弃结果与新输入（#3） | `reloadFrom` 冻结请求代次、`DraftMark`、冲突依据与原序号；读取后、发起放弃前、应用前三次复核；`DraftCoordinator.discard` 在状态落实后完成 future；传入编辑变化即 `STATE_CONFLICT` 且不再放弃；失败/UNKNOWN 保留输入与草稿 | `SettingsReviewTest.reloadHonorsDiscardFailureAndAbortsWhenNewInputArrives` |
| P1 后台回调直接刷新控件（#4） | 新增 `UiScheduler.deliver(Supplier<CompletionStage>)`；`SettingsEditorController` 保存应用、预览、重载、放弃、交付重试全部经 `ui.deliver` 回到 UI 队列；`SaveCoordinator` 的 ACK 回调与 `ProjectEntryController` 全部经调度器；执行前复核 `alive/closed/session` | `SettingsReviewTest.backgroundCompletionOnlyUpdatesStateOnUiQueue`、`ProjectReviewTest.verificationDeliversOnUiSchedulerAndResolvesOnce`、`NewDraftOpenerHonorsLivenessAndUiQueue` |
| P1 关键绑定失败仍确认交付（#5） | `SaveCoordinator` 区分业务提交与应用：`onSaveOk` 异常/缺绑定/详情失败统一转 `EditorApplyException`，进入 `AWAITING_VERIFY` 保留原键与冻结输入、不 ACK、不换号；`SettingsEditorController` 先校验精确版本与 `versionNumber`，再一次性写入 `base + baseLinkRevision + assetId`；仅摘要失败降级 | `SettingsReviewTest.criticalApplyFailureKeepsPendingAndRetriesWithoutNewWrite`、`summaryOnlyFailureStillAppliesBinding` |
| P1 核对成功覆盖清空名称与新描述（#6） | 仅当 `drafts.sequence() <= submitted.sequence()` 时从正式版回填表单；有较新输入（含空名称）时只更新正式身份/基准/修订，字段全部保留 | `SettingsReviewTest.unknownEditsKeepClearedNameAndRebindNewerDraftUnderNewSequence` |
| P1 UNKNOWN 期间新稿同序冲突（#7） | `DraftCoordinator.rebindAfterSave`：读已落盘稿，内容完全一致复用；旧基准同内容先 `discard` 旧稿再用新序号 `putNow` 验证；更高序号或同序异内容返回 `CONFLICT` 保留输入；改绑超时返回 `READ_FAILED` 继续待核对 | 同上 |
| P1 正式写异常完成误判失败（#8） | 新增 `EditorResults.guardWrite`：写入 future 异常 -> `UNKNOWN(PENDING)`；`SaveCoordinator.dispatch`、`ProjectEntryController.create/open`、`DraftCoordinator.put/discard`、`NewDraftOpener` 使用它；UNKNOWN 只按原键核对 | `SettingsReviewTest.writeFutureExceptionBecomesUnknownAndConcurrentVerifyAppliesOnce`、`ProjectReviewTest.exceptionalCreateFutureKeepsPendingCreation` |
| P1 项目核对在后台改写页面（#9） | `ProjectEntryController` 所有读/写/核对/ACK 续接经 `UiScheduler.deliver`；`NewDraftOpener` 同样；`ProjectEntryController.verifyCreation` 按原键合并并发核对，`resolvedCreations`/`autoOpenedKey` 防止重复确认与重复打开 | `ProjectReviewTest.verificationDeliversOnUiSchedulerAndResolvesOnce` |
| P1 新建草稿后台回调直接进入工作台（#10） | `NewDraftOpener` 注入 `UiScheduler` 与存活检查，UI 线程复核后再 `Workbench.open`；失败/过期忘掉意图并安全清理占位稿；`LibraryToolPaneProvider` 传面板 `alive` 与 `ui`，关闭后不反馈旧错误 | `ProjectReviewTest.newDraftOpenerHonorsLivenessAndUiQueue`、`newDraftOpenerFailureOnBackgroundStaysFailedWithoutOpen` |
| P1 重编参考图丢失注释（#11） | `ReferenceSlot` 保留完整 `Link`（含 position/note/source 字段），`applyDetail`/`applyDraft` 统一保真，`toLink()` 输出未改动槽位原 Link；测试覆盖同一图片两个位置不同注释，保存与草稿恢复后逐项比对 | `SettingsReviewTest.referenceImageNotesAndPositionsSurviveSaveAndDraftRestore` |
| P2 版本事件把历史页换成当前版（#12） | `EditTab.onEvent` 对只读历史页调用 `refreshPinned()` 重读原精确版本；`applyDetail(..., true)` 保持只读/定位并更新当前版提示；`LibraryTab.onEvent` 仅对相关资产、固定详情保持 exact | `BrowseReviewTest.pinnedHistoryPageStaysOnItsVersionAfterEvents` |
| P2 ACK 失败无重试入口（#13） | `SaveCoordinator` 独立 `pendingAcks` 保留已应用终态与原键，`retryAcknowledge()` 只重试确认不重应用/不写新版本；面板显示「重试确认交付」 | `SettingsReviewTest.ackFailureIsRetryableWithoutReapplying` |
| P2 连续核对重复应用（#14） | `SaveAttempt.applying` + `verifications` 按 `OpKey` 复用查询；应用进行中再次核对返回原结果，不二次详情读取/apply；`completed` 阻止已核对键再次恢复 | `SettingsReviewTest.writeFutureExceptionBecomesUnknownAndConcurrentVerifyAppliesOnce` |
| P2 旧暂存失败漏掉排队输入（#15） | `DraftCoordinator.onPutResult`：旧序号失败且存在更高序号时合并调度最新稿；最新稿失败停止自动重试并提供 `retryAutosave()`/面板「重试暂存」；`started`/`UNKNOWN` 分支保持暂停与单在途 | `DraftCoordinatorTest`（原 7 项）+ 面板状态断言 |
| P2 重定基准前未展示正式稿（#16） | `SettingsEditorController.loadRebasePreview()` 读取并展示当前稿/有效引用/引用修订与本地输入对照；`rebaseAndSave` 仅当 `rebaseReady()`（同一冲突、序号、Ref）时提交；编辑/取消/换稿使预览失效；同 Ref 的引用修订冲突文案标明「引用修订变化」 | `SettingsReviewTest.previewInvalidatedByNewEditBeforeRebase`、`sameRefConflictTextMentionsReferenceRevision`、`SettingsEditorControllerTest` 更新 |
| P2 正式来源备注未回填/重载残留（#17） | `applyDetail` 回填 `sourceNote` 并清空每次变更说明；`applySaveOk` 在无更新输入时同步正式信息且仅在新建/恢复时清变更说明；草稿恢复保留草稿字段 | `SettingsReviewTest.sourceNoteRoundTripAndReloadClearsChangeNote` |
| P2 版本历史请求取消详情（#18） | `AssetBrowserController` 拆分 `detailToken`/`versionsToken`；详情、版本加载互不取消；`versionsFor` 在详情返回时保留同资产已加载历史；换资产仍丢弃旧响应 | `BrowseReviewTest.versionHistoryAndDetailLoadIndependently` |
| P2 重复打开当前版创建多个可写页（#19） | `EditTab.location()` 加载期间与可写态都保留稳定身份：草稿态用 draft id（asset 为空），普通编辑/当前 exact 打开保留 exact 并随保存后的 base 更新；`activate` 校验草稿/资产身份，拒绝把其他草稿静默套入本页 | `BrowseReviewTest.editableExactTabKeepsIdentityAndFollowsCurrentAfterSave`、`draftIdentityLocationBeforeAndAfterFirstSave`、`duplicateOpenLocationIdentityIsStableWhileLoadingAndAfterLoad` |
| P2 新建未输入关闭留空稿（#20） | `SettingsEditorController` 记录 seq 0 占位稿来源，`close()` 仅对未编辑、无未决操作的占位稿调用 `discardPlaceholder()`；有输入或已保存的草稿保留 | `BrowseReviewTest.untouchedNewDraftPlaceholderIsCleanedOnClose` |
| P2 首存恢复测试绕过真实路由（#21） | 新增带存在性校验的 `RecordingWorkbench.openCheck` 场景：有较新草稿时路由通过并按原键恢复；无稿时路由按设计 `STATE_CONFLICT`，由工作台 `PendingPanel`（组长侧）核对原键后按正式绑定定位；文档已列明入口分工 | `BrowseReviewTest.routeCheckRequiresDraftForRecovery` |
| P2 资产库缺少打开编辑（#22） | 详情区为可编辑设定/原文提供「打开编辑」/历史「查看此版本」，通过 `Workbench.open` 传当前资产或精确历史 Ref；失败保留选择并提示 | `BrowseReviewTest.libraryOpenEditorRoutesCurrentAndHistoricalTargets` |
| P2 版本历史续页请求号/加载更多（#23） | 保留首批 `Query` 与 revision，续页沿用同一请求号/过滤/修订/nextOffset；返回身份校验，`STALE_QUERY` 从头重读并去重；`LibraryTab` 提供「加载更多版本」并显示失败原因 | `BrowseReviewTest.versionHistoryPagingReusesRequestAndRecoversFromStaleRevision` |
| P2 创建成功清掉新输入（#24） | `ProjectsTab` 抽出 `ProjectFormState`，提交时冻结 `ProjectForm` 快照，仅当表单仍与提交一致才清空；UNKNOWN 待核对与后续输入保留 | `ProjectReviewTest.creationSuccessKeepsNewerFormInput` |
| P2 直接创建失败未确认交付（#25） | `ProjectEntryController` 对 FAILED 通过 `creation(key)` 核对完整持久问题后按空作用域确认；受理前拒绝/结果不一致不确认；ACK 失败保留 `pendingDeliveryKey` 可 `retryDelivery()`；`creation()` 并发核对合并为一个 | `ProjectReviewTest.failedCreationAcknowledgedOnlyWhenDurableProblemMatches`、`registrationPrecedingRejectionIsNotAcknowledged` |
| P2 保存期间锁住全部字段（#26） | `SettingsEditorController.fieldsEditable()` 仅受只读/关闭约束，`SettingsEditorPane` 保存/UNKNOWN 期间仍可编辑；快照冻结与重复提交拦截不变 | `SettingsReviewTest.unknownEditsKeepClearedNameAndRebindNewerDraftUnderNewSequence`、`SettingsEditorPane` 改用该判断 |
| P2 同名确认后果文案错误（#27） | `SettingsEditorPane.describeConflict` 按冻结快照是否带 `base` 区分「新建独立档案」与「为原资产 X 追加同名版本」；原 Evidence 校验不变 | `SettingsReviewTest.duplicatePromptExplainsActualTarget` |
| P3 核对按钮统一提示已核对（#28） | `SettingsEditorPane.verifyMessage` 区分查询异常/失败、内层 PENDING、CHECK、FAILED、应用进行中与已应用；面板按结果反馈 | `SettingsReviewTest.verifyMessagesDistinguishOutcomes` |

新增回归测试类：`SettingsReviewTest`(14)、`ProjectReviewTest`(10)、`BrowseReviewTest`(9)，新增测试替身：`QueuedUiScheduler`、`ToggleFailQueries`、`ToggleFailDrafts`、`ToggleFailProjects`、`ExceptionalSaveCommands`，并扩展 `DelayedDetailQueries`、`ProjectFlowDouble`、`RecordingWorkbench`。

### 第一轮执行结果（历史记录）

- 环境：Windows 11 x86-64，JDK 25 运行（`--release 21`），Maven Wrapper 3.9.11，离线依赖。
- `.\mvnw.cmd -o -B -ntp -pl asset-editor -am test`：asset-editor 137 项全部通过（S1 原 63 + S2 新增 41 + 首轮回归 33），失败/错误/跳过 0；本次模块构建还包含 core-api、test-support 与 ui-common。
- `.\mvnw.cmd -o -B -ntp verify`：9 个模块全部 SUCCESS（结果见提交前记录）。
- 第一轮的模块验证只覆盖控制器、状态机与模块替身。当时尚未执行真实 Core 与 JavaFX 专项。
- 提交：`c9a908f`（feature/module-a，PR #18）；GitHub Actions [PR 检查](https://github.com/kele-buding/PanelWeft/actions/runs/52339742627) 中 `verify (ubuntu-latest)`、`verify (windows-latest)` 与 `notify` 均通过。28 条评审线程已逐项回复。

## PR #18 第二轮评审整改

复审基线为 `feature/module-a` 的 `ea79597`，对应 `main` 的 `f04c856`。本节更新第一轮表中 #4、#5、#7、#8、#12～15、#19、#26 的适用范围。完整的 [A18-01～07 整改表与联验步骤](d3-d4-a.md#pr-18-第二轮评审整改) 记录了 D1～D4 的现状。

- **A18-01 FIXED**　`1827b41` 将本轮改绑的输入序号、原快照和新基准快照一起冻结。正式回执到达后，先等在途暂存和必要的回读结束。读、放弃或写入返回时重新校验编辑器与代次，始终成对取最新序号和内容。只有确知属于本稿的未绑定设定首存旧稿才先放弃，已有资产以更高序号替换，保留画格资源占用。未知来源或更高序号的持久稿不得覆盖。关键应用失败保留输入和原操作号，暂不确认交付。
- **VERIFIED**　已有 `SaveCoordinator.dispatch` 对 `save` 和 `saveNovel` 使用 `guardWrite`，同步异常或无结果保留原键。第二轮补齐图片路径，保留普通只读查询的错误语义。旧的 137 项测试仍全部通过。
- **回归证据**　`DraftRebindReviewTest` 的 13 项覆盖第 8 次提交、第 9 次触发改绑、第 10 次在读期间输入，以及放弃和写入期间编辑、未知结果核对、失败重试、关闭后回调。真实 SQLite 中正式 V2 保留第 8 次内容，重开后能读到以 V2 为基准的第 10 次未正式保存稿，续存为 V3。
- **本轮验证**　macOS、JDK 21 跑了 3 轮模块测试，每轮 200 项。根工程 `clean verify` 共 475 项，含冻结契约及模块边界检查，失败、错误、跳过均为 0。独立 JavaFX 窗口使用真实 Core 和记录型工作台验证部分交互。

## 组长联调与尚未覆盖的路径

- **BLOCKED**　`PanelWeftApplication` 仍使用双参数 `EvidenceViews.install`。联合装配需传入真实 `EditorServices`，从 `AssetEditorModule.contributions()` 取项目和资料库导航、两个工具面板，以及提供 PROJECTS、LIBRARY、EDIT 的标签页提供者，配齐其他视图后调用全量重载。真实工作台的 A-DD-T41 实窗部分和 V-A06 仍待验收。
- **NOT RUN**　停用资产的真实过滤、没有持久草稿时通过工作台未决面板核对首存、跨项目关闭整组标签及恢复尚未联验。首存恢复时，有稿才能通过 `RouteChecks` 打开草稿，无稿需先核对原键再定位正式绑定。
- **DEFERRED**　参考图、TXT、整书章节、图片导入与手修已在 A-S2 实现。D5 及以后工作另开分支，计划步骤编辑仍保持阻断。
