# D3～D4 模块 A 实现与自测记录

> 2026-12-29 更新 · [正式工作台接入 A-S1、A-S2 的实测结果和未验范围](ui-01-integration.md)。以下保留原阶段记录，三方整体验收仍待签收。

2026-12-28 · 杨允喆（A）· D3～D4 从 `feature/module-a` 的 `2c74f5b` 开始，随第一轮整改提交为 `c9a908f`，`ea79597` 补记验证结果。以下保留阶段记录，当前结果见[第二轮整改](#pr-18-第二轮评审整改)。

## 任务与实现对应

| 任务 | 本地实现 | 主要自动化断言 |
| --- | --- | --- |
| A-S2-01 导入整篇 TXT | `TextReadLimits`、`Utf8TxtReader`、`TxtImportController`、`NovelImportPane`；`SaveCoordinator` 扩展 `SAVE_NOVEL`/`StructureService.saveNovel`；LibraryTab「导入原文…」子页 | `Utf8TxtReaderTest`：严格 UTF-8（非法字节/GBK/空/仅空白拒绝）、只去首个 BOM、CRLF/LF/CR 原样保留、字节与字符限额失败不截断、取消与进度。`TxtImportControllerTest`：单章 `NovelEdit(base=null, source, 1 章, Span[0,len))`、默认名/第一章可改、空名称与空标题本地定位零写、非法/超限无预览无保存、取消丢弃已暂存草稿且零正式资产、重名 CHECK→编辑失效→重新核对→新 OpId+Evidence 确认、确定失败保留预览后新号重试、绑定与 `imported` 状态 |
| A-S2-02 接通逐文件导入单元 | `ImportPhase`、`ImportItemInput`、`ImportItemState`、`ImportBatchState`、`ImageImportController`、`ImageImportPane`；LibraryTab「导入图片…」子页 | `ImageImportControllerTest`：一批一类型与冻结 UUID、逐项 `prepare`→格式差异等待确认→`importImage`（独立 OpId、`Write.submitted=null`、`formatSeen` 仅差异确认后为 true）、坏图仅本项失败、确认格式暂停不启动下一项、放弃本项只释放本项准备并计失败、取消剩余仅停未开始项且已启动项收尾、`UNKNOWN` 保留原键/准备且禁新号、按原键核对先 `NO_RECORD`/`READ_FAILURE` 保持待核对后成功只应用一次并确认交付、重名 CHECK 确认使用新号+Evidence、空名称零 prepare、运行中拒绝第二批次 |
| A-S2-03 追加甲的手修稿 | `HandEditState`、`HandEditController`、`HandEditPane`；LibraryTab「追加手修稿…」子页；`DraftCoordinator.putNow` 在同稿同快照在途暂存时复用同一 future | `HandEditControllerTest`：读基准 linkRevision、准备与格式差异确认前禁存、按基准追加新版（v2、`Origin.IMPORTED`、旧版/原图/引用不变、备注空转 null）、主动引用写入新版本 effective、无变化 `changed=false` 不增版且结清准备、版本冲突保留文件/准备/输入并可取消或重定基准生成 v3、`UNKNOWN` 期间拒绝取消释放/换号，核对原键成功只应用一次并确认交付、确定回滚失败保留准备→取消释放→新号重试、恢复草稿无准备时先 `putNow` 同稿同 `DraftMark` 保护再保存、格式差异确认前零提交 |
| A-S2-04 关联和预览确切用版 | `PreviewState`、`PreviewLoader`、`ReferencePickerController`、`ReferencePickerPane`；`SettingsEditorController.addReference/toggleReferenceRemoval`；`SettingsEditorPane` 参考图区与选择器子区 | `PreviewLoaderTest`：后台 acquire→读流→解码→`ui.run` 交付、流/句柄全部关闭（含取消/关闭/迟到/失败路径）、`PREVIEW` 读取无尺寸、有界 LRU 缓存与失效、解码/流异常调用 `inspect(resourceId)`、预算忙/超限为可重试临时失败且不报损坏、缺失→恢复、取消/关闭后迟到结果零回调。`ReferencePickerControllerTest`：`Purpose.SELECT` 版本列表、选旧版 v1 而非当前 v2 并确认返回确切 Ref、不可选版本禁确认、预算忙/缺图阻止确认且 `retryPreview` 恢复、乱序迟到旧预览不覆盖新选择且迟到句柄关闭、错误资产类型拒绝、未选版本 confirm 失败。`SettingsReferenceTest`：两设定同引旧图→解除先可取消→确认解除仅 S1 增版去引用、S2 与图片仍在、旧版引用不变、重开预览旧图仍可读且句柄释放 |
| A-S2-05 编辑章序及整书草稿 | `ChapterDraft`、`NovelEditState`、`NovelEditorController`、`NovelEditorPane`；`EditTab` 支持 NOVEL 资产与整书草稿恢复、NOVEL 保存/离开/关闭委托；`EditTab` 按 `DraftService.read` 分发整书草稿 | `NovelEditorControllerTest`：加载 `N/M/B/C`、改名/校对正文、新增/调序保持选中与正文、`cancelReorder` 还原原序且不丢新章与正文、空标题保存定位 `chapterTitle` 零写、整书自动暂存（`NovelEdit(base=N, chapters 有序 local/B, removed)`）且零正式版、重开草稿按 N 还原 M 与各章 B、另查 C、保留顺序/新增章/正文/备注并标未保存、纯调序仅增书版且章版/正文复用、章 C 冲突整单不写→保留输入与草稿→`Change(B,C)` 重定基准另存新版并保留旧版、整书 N 冲突 `Change(N,current)` 对照现行组合同章集重定后另存、移除仅进 `removed` 且章资产/旧组合保留、`EditTab` 打开 NOVEL 资产、保存更新与整书草稿恢复分发 |

## D3～D4 与第一轮复验（历史记录）

Windows 11 x86-64、JDK 25 运行（`--release 21`）、Maven Wrapper 3.9.11：

```powershell
.\mvnw.cmd -o -B -ntp -pl asset-editor -am test   # asset-editor 137 项（原 63 + D3/D4 新增 41 + PR #18 评审回归 33），失败/错误/跳过 0
.\mvnw.cmd -o -B -ntp verify                       # 9 个模块全部成功（含 FrozenContractTest、ModuleBoundaryTest）
```

新增测试类：`Utf8TxtReaderTest`(4)、`TxtImportControllerTest`(6)、`ImageImportControllerTest`(7)、`HandEditControllerTest`(7)、`PreviewLoaderTest`(5)、`ReferencePickerControllerTest`(4)、`SettingsReferenceTest`(1)、`NovelEditorControllerTest`(7)，共 41 项。新增模块测试替身均在 `asset-editor/src/test/.../support/`：`StructureFlowDouble`（同时提供原文/章节摘要与详情）、`StructuredDraftDouble`、`ImageSaveFlowDouble`、`ImageCatalogDouble`、`CapturingCommands`、`RecordingResources`。

第一轮评审新增 `SettingsReviewTest` 14 项、`ProjectReviewTest` 10 项、`BrowseReviewTest` 9 项，共 33 项。详见 [28 条评审对应记录](d1-d2-a.md#pr-18-组长评审整改2026-12-29)。

## PR #18 第二轮评审整改

2026-12-29 复审以 `ea79597777aae3760842545730b00ab7a6d6bc4d` 为起点。本轮提交依次为草稿与交付 `1827b41`、图片导入 `0108187`、整书与定位 `d5d26b9`、资料库与异步交付 `9752441`。每个提交包含对应测试。范围止于 A-S1-01～06、A-S2-01～05。

| 编号 | 问题 | 根因 | 修复方案 | 回归测试 | 验证结果 |
|---|---|---|---|---|---|
| A18-01 | 草稿重新绑定竞争 | 异步回调将旧快照与当前序号拼在一起 | 冻结改绑代次，等待在途暂存，读、放弃、写返回时校验所属请求并按最新序号和快照继续。失败保留输入及原键 | `readForNineCannotWriteItsContentUnderTen`、`inputDuringStaleDiscardKeepsItsOwnMarkAndSnapshot`、`reboundPutSerializesLaterInputBeforeDelivery`、`failedRestageRetainsInputAndRetriesOnlyTheOriginalReceipt` | FIXED，真实 SQLite 验证第 10 次稿绑定新基准且仍未正式保存 |
| A18-02 | 图片导入异常处理 | 正式派发后用普通查询保护，异常被判回滚 | 派发后同步异常、异常完成、取消和空应答均保留原键、行与准备。核对校验操作和唯一图片绑定，交付确认可单独重试 | `synchronousThrowAfterDispatchRetainsOperation`、`nullResultDoesNotAcknowledgeReleaseOrAllowResubmission`、`definiteRollbackReleasesOnlyItsPreparationAndRetryWaitsForDelivery` | FIXED，异常后仅查询原回执，确定失败路径仍可恢复 |
| A18-03 | UNKNOWN 批次覆盖 | 停止执行与所有行已处理混为一谈 | 控制器及面板共同拦截换批，提示并定位待处理项。格式、同名、核对、确认交付及清理均需完成 | `exceptionalReplyKeepsFiveRowBatchUntilOriginalReceiptIsAppliedOnce`、`recoveredCheckBlocksBatchReplacementUntilExplicitConfirmation` | FIXED，4 成功加 1 待核对，恢复后 5 个资产各 1 版 |
| A18-04 | 子页面离开保护 | 返回直接销毁子控制器，关闭与脏标检查不一致 | 返回、标签关闭、项目离开共用判断。放弃前核验确认时的输入，等待清理成功，普通切页保留现场 | `backCancelAndDeactivatePreserveHandEditAndExplicitDiscardReleasesOnce`、`savingBlocksBackAndCloseUntilTerminalApplicationAndAck`、`failedCleanupKeepsPageAndPreparationUntilRetry` | FIXED，模块及独立窗口验证，整组标签关闭待联验 |
| A18-05 | JavaFX 线程交付 | 原始任务先于界面状态完成，后台回调直接改状态 | TXT、图片、整书、手修与选择器经 UI 队列核验存活与请求身份，状态应用后再通知。读文件与解码仍在后台 | `backgroundTxtReadDeliversPreviewBeforeCompletingSharedStage`、`backgroundLookupCompletesOnUiAfterStateAndAckRetryDoesNotApplyTwice`、`handDetailAndSummaryInEitherOrderWaitForUiAndRebindNewInput`、`newerInputCancelsBackgroundRebaseBeforeAnyMutationOrWrite` | FIXED，可控队列验证乱序、关闭、取消和迟到，独立窗口无未捕获异常 |
| A18-06 | 保存绑定校验 | 缺少指定绑定时取首项或直接完成应用 | 按原键、草稿、资产、章节及精确详情校验。整书无变化仍须返回现有根绑定，手修无变化可沿用原基准。关键应用失败不确认交付，仅可核对原键 | `chapterFirstReceiptStillBindsBookAndChapterByDraftId`、`foreignChapterBindingDoesNotRetireInput`、`wrongHandAssetCannotAckAndOriginalReceiptRecoversOnce`、`handNoChangeWithNoNewBindingKeepsSubmittedBase` | FIXED，错误回执、详情失败、合法无变化及恢复均通过 |
| A18-07 | 小说精确版本身份 | 标签定位丢失精确版本，历史与当前共用刷新路径 | 历史固定原 Ref 且只读，草稿保存后转为整书身份。资料库与资源树使用一致的当前精确入口 | `historyRoutesRemainDistinctReadOnlyAndStableWhenCurrentChanges`、`editableExactRouteFollowsSavedBookAndAckFailureOnlyRetriesDelivery`、`importDraftBecomesExactBookWhileLaterChapterInputAndRemovalStayDirty` | FIXED，模块定位与历史隔离通过。BLOCKED，工作台混合入口复用见下文 |

### 复验与证据范围

在 macOS arm64、Microsoft OpenJDK 21.0.12.1、Maven Wrapper 3.9.11 上执行以下命令。

```sh
./mvnw -B -ntp -pl asset-editor -am test
./mvnw -B -ntp clean verify
```

- 修订前 137 项通过。修订后连续三轮各 200 项通过。新增 `DraftRebindReviewTest` 13 项、`ImageImportReviewTest` 15 项、`NovelReviewTest` 15 项与 `ui.LibraryReviewTest` 20 项，共 63 项。使用可控 Future 和调度队列安排顺序。原测试断言未改，`StructuredDraftDouble` 按契约去掉持久画格草稿中的会话准备令牌。
- 根工程 9 个构建单元全部成功，共 475 项通过，含 `FrozenContractTest`、`ModuleBoundaryTest`。模块与根工程的失败、错误、跳过均为 0。GitHub 最新状态以 [PR #18 检查页](https://github.com/kele-buding/PanelWeft/pull/18/checks) 为准。
- **VERIFIED**　既有 `save`、`saveNovel` 派发使用写入保护。复查读写包装、异步续接、原键应用、确认交付、资源释放、草稿放弃及页面关闭。只读查询保留读失败语义。图片只在确认原键且恰有一个无本地草稿号的绑定后读取该项。
- **真实 Core 专项**　使用最终 JAR、临时项目及 SQLite，在真实提交后模拟应答丢失或延迟，不改变生产服务。设定、整书均验证第 8 次提交、第 9 次暂存、第 10 次继续编辑、原键核对及重开续存。带 BOM 和 CRLF 的 TXT 走真实任务管理器。整书重开经 `RouteChecks` 与 `EditTab` 保存 V3，再次无变化保存不增版。图片共 5 次写入，第 2 项丢失应答，换批被拒。合并核对请求后只查 1 次，未决数从 1 变为 0，下一批正常创建第 6 个资产。
- **独立 JavaFX 实窗专项**　临时启动器加载真实 `LibraryTab`、控件、JavaFX 调度器及真实 Core，程序驱动文件输入与按钮。完成画格导入、取消返回、暂存保护、手修提交期间继续输入、V2 后续存 V3、返回、TXT 导入与确认交付。导航与确认由 `RecordingWorkbench` 记录和响应。上述临时专项单独执行，不计入 Maven 用例数，也未提交启动器。

### 组长接线与最小联合验收

**BLOCKED**　`PanelWeftApplication` 当前调用双参数 `EvidenceViews.install(runtime, workbench)`，无法在正式工作台进入 A 的页面。需按 [D1～D2 装配说明](d1-d2-a.md#组长联调与尚未覆盖的路径) 接线，完成 V-A06 和真实工作台交互验收。

**BLOCKED**　同一会话、同一小说、同一当前版，从仅含资产号的 EDIT 入口与携带当前精确 Ref 的入口分别打开，真实 `ViewRegistry.sameTab` 返回 false。其 `identity` 保留精确版本，`editing` 只接受无 exact 的定位。请组长在工作台复用前统一已确认的当前可写目标，保留独立草稿和历史只读目标。相同历史 Ref 重复打开及 V1、V2 分开判断已通过。

1. 从项目页创建并打开项目，进入资料库，新建设定并保存。提交期间继续输入，切页再回来，核对新草稿内容、基准和未保存标志。
2. 导入整篇 TXT，改章序、保存、恢复草稿。分别从资料库和资源树打开当前版，重复打开历史 V1，再开 V2 并改变当前指针。核对单一可写页和两份独立只读页。
3. 导入 5 张图，让一项提交后丢失应答。检查换批、返回、关闭与切项目保护，核对原键后查资产数、版本数及未决列表。
4. 选画格追加手修，取消返回后确认现场完整。保存期间继续编辑，完成后续存，验证退出、切项目及重开时的草稿、资源占用和标签恢复。

### 未覆盖及后续范围

- **NOT RUN**　真实 Windows DPI 与原生文件选择、进程崩溃恢复、完整 N/M/B/C 冲突组合、解码预算并发压力和全部 J19～J24 联验。
- **DEFERRED**　跨重启历史导入批次入口（A-S4-09）、自动分章、剧本与分镜、计划交接、完整离开协调、撤销重做及工作台重构。计划步骤仍阻断。手修从资料库已选画格进入，实际引用增删按钮待通用选择器接线。预览当前由后台阶段管理，未接统一任务栏。
