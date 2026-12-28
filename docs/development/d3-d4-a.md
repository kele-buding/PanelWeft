# D3～D4 模块 A 实现与自测记录

2026-12-28 · 杨允喆（A）· 基线 `feature/module-a` @ `2c74f5b`。本批只改 `asset-editor` 的源码与测试源集，未改 `app`、`core`、`core-api`、`generation`、`ui-common` 或 `test-support` 生产代码；代码未提交，待审核后手动提交。

## 任务与实现对应

| 任务 | 本地实现 | 主要自动化断言 |
| --- | --- | --- |
| A-S2-01 导入整篇 TXT | `TextReadLimits`、`Utf8TxtReader`、`TxtImportController`、`NovelImportPane`；`SaveCoordinator` 扩展 `SAVE_NOVEL`/`StructureService.saveNovel`；LibraryTab「导入原文…」子页 | `Utf8TxtReaderTest`：严格 UTF-8（非法字节/GBK/空/仅空白拒绝）、只去首个 BOM、CRLF/LF/CR 原样保留、字节与字符限额失败不截断、取消与进度。`TxtImportControllerTest`：单章 `NovelEdit(base=null, source, 1 章, Span[0,len))`、默认名/第一章可改、空名称与空标题本地定位零写、非法/超限无预览无保存、取消丢弃已暂存草稿且零正式资产、重名 CHECK→编辑失效→重新核对→新 OpId+Evidence 确认、确定失败保留预览后新号重试、绑定与 `imported` 状态 |
| A-S2-02 接通逐文件导入单元 | `ImportPhase`、`ImportItemInput`、`ImportItemState`、`ImportBatchState`、`ImageImportController`、`ImageImportPane`；LibraryTab「导入图片…」子页 | `ImageImportControllerTest`：一批一类型与冻结 UUID、逐项 `prepare`→格式差异等待确认→`importImage`（独立 OpId、`Write.submitted=null`、`formatSeen` 仅差异确认后为 true）、坏图仅本项失败、确认格式暂停不启动下一项、放弃本项只释放本项准备并计失败、取消剩余仅停未开始项且已启动项收尾、`UNKNOWN` 保留原键/准备且禁新号、按原键核对先 `NO_RECORD`/`READ_FAILURE` 保持待核对后成功只应用一次并确认交付、重名 CHECK 确认使用新号+Evidence、空名称零 prepare、运行中拒绝第二批次 |
| A-S2-03 追加甲的手修稿 | `HandEditState`、`HandEditController`、`HandEditPane`；LibraryTab「追加手修稿…」子页；`DraftCoordinator.putNow` 在同稿同快照在途暂存时复用同一 future | `HandEditControllerTest`：读基准 linkRevision、准备与格式差异确认前禁存、按基准追加新版（v2、`Origin.IMPORTED`、旧版/原图/引用不变、备注空转 null）、主动引用写入新版本 effective、无变化 `changed=false` 不增版且结清准备、版本冲突保留文件/准备/输入并可取消或重定基准生成 v3、`UNKNOWN` 期间拒绝取消释放/换号，核对原键成功只应用一次并确认交付、确定回滚失败保留准备→取消释放→新号重试、恢复草稿无准备时先 `putNow` 同稿同 `DraftMark` 保护再保存、格式差异确认前零提交 |
| A-S2-04 关联和预览确切用版 | `PreviewState`、`PreviewLoader`、`ReferencePickerController`、`ReferencePickerPane`；`SettingsEditorController.addReference/toggleReferenceRemoval`；`SettingsEditorPane` 参考图区与选择器子区 | `PreviewLoaderTest`：后台 acquire→读流→解码→`ui.run` 交付、流/句柄全部关闭（含取消/关闭/迟到/失败路径）、`PREVIEW` 读取无尺寸、有界 LRU 缓存与失效、解码/流异常调用 `inspect(resourceId)`、预算忙/超限为可重试临时失败且不报损坏、缺失→恢复、取消/关闭后迟到结果零回调。`ReferencePickerControllerTest`：`Purpose.SELECT` 版本列表、选旧版 v1 而非当前 v2 并确认返回确切 Ref、不可选版本禁确认、预算忙/缺图阻止确认且 `retryPreview` 恢复、乱序迟到旧预览不覆盖新选择且迟到句柄关闭、错误资产类型拒绝、未选版本 confirm 失败。`SettingsReferenceTest`：两设定同引旧图→解除先可取消→确认解除仅 S1 增版去引用、S2 与图片仍在、旧版引用不变、重开预览旧图仍可读且句柄释放 |
| A-S2-05 编辑章序及整书草稿 | `ChapterDraft`、`NovelEditState`、`NovelEditorController`、`NovelEditorPane`；`EditTab` 支持 NOVEL 资产与整书草稿恢复、NOVEL 保存/离开/关闭委托；`EditTab` 按 `DraftService.read` 分发整书草稿 | `NovelEditorControllerTest`：加载 `N/M/B/C`、改名/校对正文、新增/调序保持选中与正文、`cancelReorder` 还原原序且不丢新章与正文、空标题保存定位 `chapterTitle` 零写、整书自动暂存（`NovelEdit(base=N, chapters 有序 local/B, removed)`）且零正式版、重开草稿按 N 还原 M 与各章 B、另查 C、保留顺序/新增章/正文/备注并标未保存、纯调序仅增书版且章版/正文复用、章 C 冲突整单不写→保留输入与草稿→`Change(B,C)` 重定基准另存新版并保留旧版、整书 N 冲突 `Change(N,current)` 对照现行组合同章集重定后另存、移除仅进 `removed` 且章资产/旧组合保留、`EditTab` 打开 NOVEL 资产、保存更新与整书草稿恢复分发 |

## 本地复验

Windows 11 x86-64、JDK 25 运行（`--release 21`）、Maven Wrapper 3.9.11：

```powershell
.\mvnw.cmd -o -B -ntp -pl asset-editor -am test   # asset-editor 137 项（原 63 + D3/D4 新增 41 + PR #18 评审回归 33），失败/错误/跳过 0
.\mvnw.cmd -o -B -ntp verify                       # 9 个模块全部成功（含 FrozenContractTest、ModuleBoundaryTest）
```

新增测试类：`Utf8TxtReaderTest`(4)、`TxtImportControllerTest`(6)、`ImageImportControllerTest`(7)、`HandEditControllerTest`(7)、`PreviewLoaderTest`(5)、`ReferencePickerControllerTest`(4)、`SettingsReferenceTest`(1)、`NovelEditorControllerTest`(7)，共 41 项。新增模块测试替身均在 `asset-editor/src/test/.../support/`：`StructureFlowDouble`（同时提供原文/章节摘要与详情）、`StructuredDraftDouble`、`ImageSaveFlowDouble`、`ImageCatalogDouble`、`CapturingCommands`、`RecordingResources`。

2026-12-29 补记：按 PR #18 组长评审整改后另增 `SettingsReviewTest`(14)、`ProjectReviewTest`(10)、`BrowseReviewTest`(8) 共 32 项评审回归（上表 137 项含全部原有用例）；整改细节与逐项映射见 [d1-d2-a.md](d1-d2-a.md#pr-18-组长评审整改2026-12-29)。D3/D4 控制器同样受益于共享 `UiScheduler.deliver`（`SaveCoordinator` 保存应用/核对/ACK 回调、`DraftCoordinator` 改绑与占位稿清理）。

## 暂缓 / 待联调 / 未覆盖（不虚报）

- **app 装配待组长**：`PanelWeftApplication`/`EvidenceViews` 仍未注入 `AssetEditorModule` 与 `EditorServices`；模块内已把导入原文、导入图片、追加手修稿、参考图选择器接入 `LibraryTab`/`EditTab`/`SettingsEditorPane`，但需组长完成 app 装配后才能在真实窗口打开。未改 `app` 代码。
- **真实 JavaFX 实窗冒烟未执行**：本机无显示会话，新 Pane 仅通过编译；`V-A06` 仍待验证，未虚报通过。
- **真实 Core 联调未做**：本批控制器的自动化断言使用模块测试源集替身，符合设计 `verification-and-plan.md` §1.2 的 D3/D4 分层；真实 Core 的 `saveNovel` 事务/章版 N-M-B-C、`NovelEdit` 草稿下界与改绑、FRAME 手修资源消费/保护、IMPORT_IMAGE 批次恢复、DecodeBudget 并发/限额（J19～J24、T01/T02/T06/T12/T17/T18）仍按计划在 D7～D10 分批联调，不能用替身证明真实恢复/事务。
- **跨重启导入未决项历史入口未做**：`ImageImportController` 已实现件内 `verifyItem`（原键/准备保护/不换号重提）与 `pending` 交付确认，但「重开后无内存批次时按 batch/resource 展示历史导入待核对项并重新绑定」属于 `PendingRecoveryCoordinator` 历史导入路由/D8 多选串行批次恢复范围（A-S4-09），本批未做。
- **P1 与后续日任务未提前做**：TXT 离线自动分章/纠误调整（W06B，P1）、脚本/分镜编辑器（W08/W09，D5～D7）、计划步骤 `PlanStepHandoff`（W10，D6～D7）、离开三选一完整交互 `LeaveCoordinator`（W10，D6～D7）、撤销/重做与分镜复制/安全移除（W11，P1）均未实现；`EditTab` 对计划步骤仍保持阻断占位。
- **UI 局部入口缺口**：`HandEditPane` 已展示实际引用与保存/冲突/核对/取消释放，但“添加/移除实际引用”的按钮未接到选择器（`HandEditController.addReference/removeReference` 及类型/可读性校验已实现并由测试覆盖）；待 D5 的通用引用用途选择器完成后统一接线。`ImageImportPane` 已提供逐项格式确认/同名确认/放弃/核对/重试与取消剩余；`HandEditPane` 目标画格选择需先在资料库选中画格资产后打开（未做独立目标下拉选择器）。
- **PreviewLoader 任务作业**：按设计行为实现后台 `CompletionStage` 读取与解码、句柄关闭和并发回调过期丢弃，但未包进 `TaskManager.submit` 作业对象；若后续需要统一任务栏进度展示，可在不改控制器契约的前提下接入（当前 `PreviewLoaderTest` 已覆盖句柄/预算/迟到/缓存核心约束）。
