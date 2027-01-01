# D7～D9 模块 A 实现、故障验证与真实 Core 联测记录

2026-12-30 · 杨允喆（yyz666-cpu）· 分支 `feature/module-aaa`（基于 `feature/module-aa` 的 `b5063c8`）· 范围：角色 A 的 D7（A-S3-07、A-S3-08）、D8（A-S4-01、A-S4-02、A-S4-09）、D9（A-S4-10、A-S4-03、A-S4-04）。未修改其他角色生产代码。交付版本已纳入 [PR #33](https://github.com/kele-buding/PanelWeft/pull/33)。

## 1. 任务与交付对应

| 日期 | 任务 | 本轮实现/修复 | 自动化断言与实测证据 |
| --- | --- | --- | --- |
| D7 | A-S3-07 核对迟到与失败续作 | 修复 `ShotEditorController` 保存回执改绑：新分镜或已有分镜在途保存期间的新输入（第 9 次输入）改绑正式身份后仍保持未保存，不再被 `bound()` 清成干净；补齐 `PlanStepHandoff` 反馈交付确认：保留失败确认的原 `OpKey`，`retryAcknowledge()` 只重发原键确认，不重发计划反馈 | `D7FaultAcceptanceTest`(3)：新分镜延迟保存+输入9、已有分镜正文延迟保存+输入9、同序异内容冲突不覆盖；`PlanStepHandoffTest` 新增 1 项（共 13）：反馈 OK 但 `acknowledge` 失败后保留原键、重试确认不重发反馈 |
| D7 | A-S3-08 复演编辑到成页交接 | A 侧在真实 SQLite 项目复演：导入/编辑章节→整书保存及章版；旧脚本来源仍锁定旧章版；正式分镜保存回执给出精确 `Ref`，下游可按该版本读取；旧画格/成页仍引用旧帧，沿 页→画格→分镜→脚本→原章 逐层反查仍命中旧章版 | `EditorCoreIntegrationTest#realCoreNovelRebaseLocksOldScriptSourceAndNewChapterStartsAtVersionOne`、`#realCorePageFrameTraceReachesOldChapterAndFormalShotHandoffStaysExact`（真实 Core/SQLite） |
| D8 | A-S4-01 复验章版和来源冲突 | `StructureFlowDouble` 故障验证：已锁定组合 M 后章当前指针 C 变化触发 `Change(B,C)`，重定期间 C 再变时不静默覆盖、保留本地章序/正文/草稿、无半份版本，用户显式再次重定才提交；提交中断保留完整调整与草稿且零半版本 | `D8ChapterFaultTest`(2)：指针再变重新提示并保留输入/草稿、中断写零半版本并保留章序/正文/草稿；真实 Core：`EditorCoreIntegrationTest#realCoreChapterConflictPointerMovesAgainAndExplicitRebaseKeepsLocalInput` |
| D8 | A-S4-02 脚本化重启与离开故障 | 重跑创建 UNKNOWN→原键核对→终态交付一次；导入丢应答→NO_RECORD/READ_FAILURE→原键成功只应用一次；旧放弃后迟到 put 不删新输入/不复活旧稿；打开项目失败停在原项目且可重试 | `D8FaultSuiteTest`(4)：`creationUnknownOnlyVerifiesOriginalKeyAndDeliversSuccessOnce`、`lostImportReplyIsVerifiedByOriginalKeyAndAppliedOnce`、`latePutAfterEarlierDiscardKeepsNewerInputAndNeverRevivesOldDraft`、`failedProjectOpenKeepsOriginalSessionAndRetryWorks` |
| D8 | A-S4-09 串行批量导入与取消 | 复用并验证 `ImageImportController` 的固定类型/固定批次 UUID 串行流程：逐项独立校验、准备、提交、回执；格式/同名确认与取消未开始项不占写锁；真实 Core 下坏图中断后好项仍成功并可在重启后读取 | 原有 `ImageImportControllerTest`/`ImageImportReviewTest` 回归；`D9BatchPreviewBudgetTest` 中放弃中间项只释放本项准备；`EditorCoreIntegrationTest#realCoreSerialBatchImportAndReopenKeepsSuccessfulAssets`（真实 Core 好坏好三项两成一败+重开可查） |
| D9 | A-S4-10 核对批次故障与参考预览 | 验证同图两次准备共享 ResourceId 但准备号独立、放弃单项不串项；验证第 2 项回执丢失仍继续第 3 项且只按原键核对一次；完善 `ReferencePickerPane` 预览等比适配容器（`StackPane`+绑定可用宽高+`preserveRatio`）及选中资产/版本列表滚动定位；补齐错版（详情返回版本与所选不符）识别与迟到搜索/详情过滤测试 | `D9BatchPreviewBudgetTest`(6)：`sameImagePreparedTwiceSharesResourceWithDistinctPreparations`、`abandoningMidRowReleasesOnlyItsOwnPreparationAndNextItemSucceeds`、`lostReceiptOnOneRowDoesNotBlockOtherRowsAndOnlyVerifiesOriginalKey`、`referencePickerRejectsMismatchedVersionAndDropsLateSearchAndDetail`；缺图占位/恢复沿用既有 `ReferencePickerControllerTest` |
| D9 | A-S4-03 压测原文与图片预算 | 2.6MB（约 111 万字符、含中文/emoji/CRLF）长文严格读取逐字符一致；字节/字符超限均明确失败且不截断、控制器超限零写入；批内预算失败项不登记损坏、不影响前/后好项；取消/预算忙/恢复间句柄占用回到基线、迟到结果零回填 | `D9BatchPreviewBudgetTest` 其余 2 项（`longTextStressIsExactOrFailsExplicitlyWithoutTruncation`、`budgetFailureKeepsOtherItemsAndPreviewHandlesReturnToBaseline`）；实测输出：长文 `bytes=2628890 chars=1108890 elapsedMs=27`；批预算 `success=2 failed=1 holdsBaseline=2 holdsAfter=2 acquireCalls=3 inspected=0` |
| D9 | A-S4-04 联测真实恢复和重绑 | 真实 SQLite/真实草稿/真实回执与真实 Core 服务：保存成功期间输入9→先按新基准改绑草稿→重启后仅恢复成功暂存且仍标脏；真实强退独立进程探针：整书草稿只恢复成功暂存、双类分镜草稿恢复、手修草稿重开可保存增版、计划含步骤保存丢应答后新进程只按原键恢复一次且计划修订/步骤/版本不重复推进 | `EditorCoreIntegrationTest`(7) 含 `realCoreSaveThenInputNineRebindsDraftAndRestartRecoversItDirty`、`realCorePlanStepLostReplyRecoversOriginalKeyWithoutAdvancingTwice`、`realCoreDualShotDraftsAndHandEditDraftSurviveRestart`；另见独立进程探针 `EditorD9RecoveryProbe`（write→halt→新 JVM verify） |

## 2. 生产代码修改（仅 `asset-editor`）

- `PlanStepHandoff`：新增 `pendingAcks` 原键表；`acknowledge` 失败保留原键并置 `ackProblem`，`retryAcknowledge()` 仅重发已应用反馈结果的交付确认（成功移除、失败保留），`pendingAcknowledgements()` 可观测；`close()` 清理。
- `ShotEditorController`：`applyBindingsAndReload` 增加冻结提交成员对比 `sameSubmittedContent`，回执改绑后若本地内容相对提交快照已变化则保留 `dirty=true`，使在途输入 9 在正式基准上继续可保存并可正确改绑编排/内容草稿。
- `ReferencePickerPane`：预览区改为可伸缩 `StackPane`，`ImageView` 等比适配可用宽高；`refresh()` 在选中资产/版本后滚动到对应行，避免长列表选中项不可见。
- 测试支撑（测试源集）：`RecordingResources.failNextPrepare(Code)` 模拟图片准备预算/超限失败；`StructuredDraftDouble.forceStore(Draft)` 模拟同序异内容外部写入。

## 3. 验证结果

环境：Windows 11 x86-64、JDK 25（`--release 21`）、Maven Wrapper 离线。

```powershell
.\mvnw.cmd -o -B -ntp clean verify
```

9 个模块全部 SUCCESS；共 **657** 项通过（core-api 12、persistence 12、test-support 25、core 77、ui-common 11、asset-editor **267**、generation 55、app **198**），失败/错误/跳过 0。最终微清理（收紧分镜内容比较、预览绑定 `Bindings.max` 防护、关闭清理计划确认表）后复跑：`asset-editor` 267 项、`core` 77 项、`app` 的 `EditorCoreIntegrationTest`(7)+`EditorRoutesTest`(7)+`FrozenContractTest`(1)+`ModuleBoundaryTest`(1) 均通过；强退探针两阶段再次通过；未改其他模块生产代码。

新增测试类/项：

- `asset-editor`：`D7FaultAcceptanceTest`(3)、`D8ChapterFaultTest`(2)、`D8FaultSuiteTest`(4)、`D9BatchPreviewBudgetTest`(6)；`PlanStepHandoffTest` 12→13。
- `app`：`EditorCoreIntegrationTest`(7，真实 ProjectRuntime/SQLite/真实 Core 服务与 A 控制器)。

### 强退独立进程探针（A-S4-04）

`app/src/test/java/org/panelweft/app/EditorD9RecoveryProbe.java` 使用真实 `ProjectRuntime`/SQLite 项目和 A 控制器；`write` 阶段写入整书草稿（含一个成功暂存快照与一个未暂存新输入）、分镜双类草稿、手修 FRAME 草稿、以及真实 Core 已提交但应答/确认未交付的计划步骤保存，随后直接 `Runtime.getRuntime().halt(0)` 模拟强退；`verify` 阶段在全新 JVM 中重开：

```powershell
# 先执行 .\mvnw.cmd -o -B -ntp -pl app -am test-compile 与 package（生成 app/target/lib）
java -cp "app\target\test-classes;app\target\classes;app\target\lib\*" `
  org.panelweft.app.EditorD9RecoveryProbe write "$env:TEMP\panelweft-d9-probe"
java -cp "app\target\test-classes;app\target\classes;app\target\lib\*" `
  org.panelweft.app.EditorD9RecoveryProbe verify "$env:TEMP\panelweft-d9-probe"
```

结果：`write` 退出码 0（PHASE1 PASS，随后 `halt`）；`verify` 退出码 0（PHASE2 PASS）：整书只恢复成功暂存正文而非未暂存输入、正式版数不变；编排与内容两类分镜草稿均恢复且正式编排/分镜版数不变；手修草稿凭草稿保护重开后保存成功并仅增一版；计划保存原键恢复一次、计划修订/步骤 DONE/资产版本数均与强退前一致、待交付清空。

## 4. 未覆盖、依赖其他角色与暂缓项

- **A-S3-08 的 B/成页侧联测暂缓**：当前 main 上 B 的真实生成/候选采纳/页序替换能力尚未接入（`generation` 仅有预览/任务基础设施，`CandidateService`/页序界面属 B 及组长联测范围）。“甲 2 仅换指定格”“生成读取指定分镜”需 B-S3/B-S4 与组长同版联调；本分支已完成 A 侧交接证据：正式分镜精确 `Ref` 可被下游按版本读取，旧成页/旧画格保持可读并能反查原章版，未跨项目改写。
- **A-S4-03 的 JavaFX 心跳与真实 DecodeBudget**：本轮以控制器/资源替身完成原文限额、批次预算、句柄归零、迟到回填与耗时实测；未在真实 JavaFX 窗口采集 FX 心跳/堆内存，J23/J24 真实 Core 共享预算与并发额度仍由组长/Core 联调，不虚报实窗测量。
- **A-S4-10 的参考预览界面细节**：缩放适配与列表定位已改 `ReferencePickerPane` 并通过编译/全量回归，但未增加依赖显示环境的 JavaFX 自动化 case；迟到搜索/详情过滤、错版、缺图占位与恢复已在控制器测试覆盖。
- **A-S4-01 真实 Core 章独立指针**：双重故障样本（`Change(B,C)` 后指针再变）用模块 `StructureFlowDouble` 覆盖；真实 Core 用例覆盖整书/章冲突、第二次改指针后拒绝静默覆盖、取消重核后再重定提交；J19/J20 全量组合锁定/切换/恢复/影响与在用由组长按同版复验。
- **A-S3-07 在途分镜移除守卫**：P0 范围没有分镜移除命令（A14 移除/复制属 P1 未纳本轮）；已验证在途新增分镜不会因回执改绑丢失/误删，缺成员绑定回执进入待核对而不丢成员，输入 9 不复活临时身份。
- **A-S4-02 脚本化故障**：创建/导入迟到/旧放弃/切换失败的可控序列使用模块替身/公共夹具注入；真实 Core 侧另以 `EditorCoreIntegrationTest` 验证导入、pending/receipt、草稿改绑与重开；真实外部服务与完整 Desktop/FXWorkbench 三方联合验收仍由组长安排。
- **未做其他角色事项**：未修改 `core`/`persistence`/`generation`/`app` 生产代码及冻结契约；`app/src/test` 仅新增 A 侧真实 Core 联测与强退探针（沿用 D5～D6 的验证方式）。

## 5. 提交状态

D7～D9 实现见 `10aa546`，`e365000` 合入 #25 的 `394caf8`，D1～D6 复查修订见 `2585a15`。这些提交均已纳入 `feature/module-aaaa`，模块 A 统一在 #33 复核。

## 6. 合并 `feature/module-aa` 与 D1～D6 代码复查

- 本地提交 `10aa546` 保存 D7～D9 改动后，已把 `feature/module-aa` 最新的 `394caf8`（计划步骤界面与反馈确认、分镜脚本链接保留等 D5～D6 复审修订）合并进 `feature/module-aaa`；`feature/module-a` 已合入 main，其 D1～D4 代码基线一并核对。
- 复查发现并修复两处问题：
  1. `PlanStepHandoff.reloadPlan()` 与 `start()` 并发：重读计划在途时点击「开始执行」，旧的 READY 快照迟到返回可能把已进入 `STARTING/ACTIVE` 的模式覆盖回 `LOCATED`。现在重读结果仅在模式未变化时应用，`PlanContextModel` 在重读在途时禁用开始，`PlanContextBar.start()` 同样拒绝；新增 `PlanStepHandoffTest.lateReloadCannotOverrideStartedModeOrReEnableStart`。
  2. `DraftCoordinator.reconcileRebind()` 对真实 Core `DraftHandoff` 自动改绑的同序草稿（基准已变、`baseLinkRevision=0`）会误判为同序异内容冲突。现在确认同为 `AssetEdit` 且除引用修订号外内容/基准完全一致时，按新序号重新暂存控制器当前修订号版本；新增 `D7FaultAcceptanceTest.coreAutoRebasedSameSequenceDraftIsRestagedWithCurrentLinkRevision`，同序异内容仍冲突不覆盖。
- 复查后复跑：`asset-editor` 273 项全过；`app` 的 `EditorCoreIntegrationTest`(7)+`EditorRoutesTest`(7)+`FrozenContractTest`(1)+`ModuleBoundaryTest`(1) 全过。
- 合并与修复后复跑既有 `PlanStepProbe` 四段真实 JavaFX 控件验证通过；强退探针 `EditorD9RecoveryProbe` `write`/`verify` 两阶段再次通过。
