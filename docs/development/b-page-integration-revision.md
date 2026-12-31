# 模块 B 页面集成修订与验收

2026-12-31 · [PR #31](https://github.com/kele-buding/PanelWeft/pull/31) · `feature/B-S4-08` → `main`

## 基线和结论

从 `50e37c0` 出发，已核实 #26 `d3987cd`、#27 `079388b`、#29 `80a37c0`、#30 `78e28fb` 均为祖先。普通合并 `origin/main@44286c7` 得到 `d0e6041`，保留 #20 候选登记、Generation 装配和迁移历史。修订只涉及 `generation` 的页面实现与测试、`app/src/test` 联验和 B 专属文档。前四个 PR 仍按原顺序组成堆栈 #34。

四条业务链都有生产实现、模块测试、临时 SQLite 项目联验和 JavaFX 页面。**正式应用仍需组长注册页签及接通跨模块入口。** 本轮真实窗口用测试装配运行，未修改正式工作台、Core、接口、数据库或模块 A。未调用外部模型。

## 八项修订与回归定位

生产文件位于 [generation/page](../../generation/src/main/java/org/panelweft/generation/page)，同名测试位于 [generation 测试](../../generation/src/test/java/org/panelweft/generation/page)。联验编号对应 [PageIntegrationTest](../../app/src/test/java/org/panelweft/app/PageIntegrationTest.java)。

| 编号 | 问题与根因 | 修订及主要文件 | 回归用例 |
|---|---|---|---|
| B26-01 · P0 | 扩格位置被写进缩格专用的 `keepFrom`，新建或扩格遭 Core 拒绝 | `PageTab`、`PageLayoutModel`、`PageEditing`、`PageEditService` 将放置位置保存在槽位。只让正式双格缩为单格且确认保留原画格时提交 `TOP/BOTTOM`。普通保存拒绝替换原图，回绑清理过期选择 | `PageLayoutModelTest`、`PageEditServiceTest.expansionAndNewPageUsePlacementOnlyAndDoNotSendKeepFrom`、01/02、缩格和旧草稿联验 |
| B26-02 · P1 | 校验后再次取共享序号，旧正文可能带走新输入 | `PageSubmission` 固定表单、`Write` 和 `PageEdit`。`PageDraftCoordinator`、`PageSaveOutcome`、`PageEditService` 和 `PageTab` 按同一快照核对及回绑，`PageEditHistory` 在成功回绑后清空旧历史 | `PageEditServiceTest.validationWriteReceiptAndBindingMayEachFinishAfterNewInput`、`sequenceNineStoredWhileValidatingEightReopensOnTheNewBinding`、`lostPageReplyAndFailedRebindRecoverTheOriginalCommitExactlyOnce` |
| B26-03 · P1 | 指定版本被资产最新草稿抢占，编辑命令仍可写 | `PageEditService` 按确切 Ref 核验资产与版本。`PageEditing`、`PageDraftCoordinator`、`PageTab` 从表单、暂存、正式写入到工具栏及 `TabAction` 均限制只读。显示查看版与当前版 | `exactVersionBypassesV3DraftAcrossRestartAndPointerChangeWithoutWrites`、`PageWorkbenchProbe.inspectHistory` |
| B27-01 · P1 | 三类草稿共用 `Kind.PAGE`，只按大类命中导致串稿 | `PageDraftLookup` 检查头、正文、基准和标记。自动查找跳过其他子类，指定 ID 错型明确报错。`ReplacementService`、`PageOrderService` 和版式服务分开恢复。写入绑定原会话及编辑类型 | `PageDraftLookupTest.explicitRecoveryChecksSubtypeDraftIdentityAssetAndBase`、`openedPageDraftCannotBeStagedAsOrderOrUnderAnotherSession`、03/04 |
| B30-01 · P1 | 目标检查早退泄漏占用，清理失败被忽略 | `ExportConfirmation`、`ExportPlan` 单次接管，`ExportService` 统一终止路径，`ExportCleanup` 继续处理剩余授权，`ExportBatch` 列出主错误、逐项结果和清理错误。`PngPageRenderer` 配合整批回读 | `ExportServiceTest` 中目录、路径、授权、写入、回读、发布和清理故障，`PngPageRendererTest`，06/08 |
| B27-02 · P2 | 画格和版本固定只查首批 | `PageBatches`、`FrameQueries`、`FramePicker`、`ReplacementService` 按修订续查，按资产复用版本结果，搜索并保留用户指定 Ref，仅为实际预览读图 | `PageDraftLookupTest.searchRestartsAtFirstBatchAndDropsPreviousRevisionBeforeReturningFrame101`、`historicalFrameOnSecondVersionBatchRemainsSelectableByItsExactRef` |
| B29-01 · P2 | 外部取消等待可能阻断冻结后的清理 | `ExportPreflightService` 独立完成核实、句柄关闭和释放。确认仅在成功送达时转移占用。迟到结果按原会话收尾 | `ExportPreflightServiceTest.cancelledPreviewAndConfirmationReturnLateFreezeToItsOriginalSession`、`closingWindowDuringImageCheckClosesLateHandleThenReleasesLease`、07 |
| B31-01 · P2 | 页序草稿排在第 100 条之后时被误报为空 | `PageDraftLookup`、`PageBatches`、`PageOrderService` 先过滤绑定资产的头，按时间及 ID 顺序检查可能匹配的正文，首次命中即停，读取错误上报 | `findLatestOrderBehindMoreThanOneHundredNewerPageDraftsAfterRestart`、`PageDraftLookupTest.laterPageErrorIsNotAnEmptyDraftList` |

两个分页入口均使用每批 100 条、同一 `Query` 和上一批的 `nextOffset/revision`。修订失效丢弃整轮并从头重试一次，再失效返回错误。空批继续翻页、偏移不前进和会话不符直接拒绝。

## 正常路径与异常恢复

### 页面与草稿

- 新页读取正式页序修订。当前页先定位当前版，再找相同基准的版式稿。指定 `DraftId` 保留原基准、序号和说明，旧扩格稿若需修正正文则分配新序号。指定版本且无草稿或计划时固定只读，即使该版恰为当前版也不写草稿。
- 新建单格要求 `FULL`，双格要求 `TOP` 与 `BOTTOM`。单格扩展保留原图，可选上或下。保持版式时只允许保存未改动的原槽位。逐格替换走 `replaceSlots`。撤销与重做产生新序号。手动暂存和停输 800 ms、连续输入 5 s 的自动暂存均走 `DraftService`，暂存后仍需正式保存。
- 点击保存即固定会话、操作号、草稿号及序号、正文、正式基准、链接或页序修订和可选步骤。延迟画格校验、写入、回执或详情期间允许输入。提交 8 只推进到 8，第 9 次输入保留本地，绑定新页版及引用修订后再暂存。正式保存需核验回执键和返回绑定。
- `CHECK` 展示差异，`FAILED` 保留输入。写入未明或已成功但重读详情失败时保留原尝试，通过原键核对及重读恢复，禁止换号再写。未核清或有在途命令时拦截离开，正常脏稿由工作台确认保存、放弃或取消离开。只读查看不产生存储写入。
- 换图按实际位置读取原版、候选和 `Issue`。只替换选中格，其他影响决定沿用原条件和用户理由。恢复 `Swap` 后再次核对基准、原画格、候选与影响，必须重新预览再提交。核对不通过保留原稿。成功后重读正式页面。
- 页序上移、下移均暂存完整置换。旧修订冲突时 `reload` 保留本地次序并撤销旧确认。成员变化后需显式接受当前成员、重新编排和暂存，才可提交。换图和页序遇到不明结果均核对原操作。

### 导出所有权

| 阶段 | 资源持有方与退出行为 |
|---|---|
| 全部或指定范围预检 | `ExportPreflightService` 取得快照，以 `ResourceService.acquire` 逐个核实原件，逐个关闭 `ImageHandle`。缺失则报告页与格位。预览结束即释放 lease |
| 二次冻结 | 有未处理影响需另行确认样稿。范围、页序、版本、原件或影响摘要变化要求重预览。拒绝、异常或未能交付时内部释放。成功交付后由调用方选择 `releaseConfirmation` 或交给一次 `inspectDefault/inspect` |
| 输出检查 | 原会话接管后，目录、路径数量、空值、重复和第 N 个授权失败均清理已有授权并释放。异会话不能接管。成功返回的 `ExportPlan` 只能使用一次，交给 `cancel` 或 `publish` |
| 渲染及发布 | 对每个已存在的目标单独确认 `stamp`。只写授权临时文件，全部 PNG 回读和尺寸检查通过后才逐页 `PlatformService.publish`。取消在页边界生效，等待已开始的发布返回。目标变化或失败即停 |
| 终止 | 区分 `PUBLISHED`、`FAILED`、`NOT_PUBLISHED`、`UNKNOWN`。保留已发布文件和不明项原授权及恢复证据，禁止重发不明项。对其余未用目标逐项 `abandon`，最后尝试 `releaseExport`。返回主错误及清理错误，任何清理失败都会阻止整单报成功。等待方已取消时记录未送达的错误 |

## 验收证据

### 真实业务链

使用 `ProjectRuntime.production`、Generation 迁移、临时 SQLite 项目与测试图片，经正式服务创建画格和页面。只在测试中读取数据库占用计数。`PageQueryGate` 用于控制应答时点。以合并基线 `d0e6041` 运行首批 18 项联验，8 项断言失败、2 项异常、0 跳过。修订后扩充为 20 项，全部通过。

| INT-B-PAGE | 已核验的业务结果 |
|---|---|
| 01 | 新建、布局切换、撤销重做、草稿和保存后重开均保留版式、确切画格和页序。缺槽与普通替换不写入 |
| 02 | 单格扩展时上下两种保留位置都能保存。新旧依赖可追溯，原页序不变。另验缩格后清除保留位置 |
| 03 | 三类草稿并存重启，独立恢复及清理。100 条更新页稿之后仍能发现原页序稿 |
| 04 | 只替换上格，按原影响条件核对下格，旧页版可读。预览后影响变化时拒绝过期恢复 |
| 05 | 旧页序修订遇外部变更失败，保留本地顺序，成员变化需重载和确认 |
| 06 | 指定范围冻结确切版本，真实临时文件回读、发布和最终 PNG 解码。联验使用 144 × 224 测试参数，窗口用 1200 × 1700 |
| 07 | 快照变化要求重新预览，未处理影响拒绝普通输出，单独确认后样稿成功 |
| 08 | 第二目标被外部修改时保留第一份成品和外部文件。按页取消只清未发布项。占用期间关闭返回 `RESOURCE_BUSY`，取消释放后再关闭 |

资源断言同时检查临时文件、`.grant` 授权记录、`READ/EXPORT` 占用归零、过期 lease 读取被拒绝以及相同路径可重新授权。另用可控 future 和文件故障覆盖目录失败、非法目标、第 N 项授权或解码失败、写入或回读异常、拒绝覆盖、发布前及部分成功后取消、未明发布、清理返回失败或抛错、延迟冻结与句柄。故障注入结果不代表物理断电测试。

[首轮 Windows 检查](https://github.com/kele-buding/PanelWeft/actions/runs/52927229361/job/163861148996) 中有 5 项在确认后读到多一条占用。原断言把两类占用相加，且早于异步清理完成就读取快照。`ResourceOperations.Handle.close()` 同步关闭图像，随后将 `READ` 删除排入项目写队列。修订后的断言立即逐项比对全部 `EXPORT` 的资源号、租约和会话，仅对 `READ` 归零最多等待 5 秒，超时报告残留明细。未改变生产释放逻辑。

### 可复现命令

macOS、Microsoft JDK 21.0.12.1、Maven 3.9.11。Wrapper 获取发行包失败，以下 `mvn` 指本机缓存的相同版本，离线运行。受限环境中上游图形测试曾失败，全量及实窗均在宿主图形环境重跑。各行有重叠，以下数字不可相加。

| 范围 | 执行 | 失败 | 异常 | 跳过 |
|---|---:|---:|---:|---:|
| 页面与导出定向 | 113 | 0 | 0 | 0 |
| generation 及上游 | 249（其中 generation 189） | 0 | 0 | 0 |
| 页面联验、候选、迁移、重启、冻结与边界 | 62（20 + 33 + 3 + 4 + 1 + 1） | 0 | 0 | 0 |
| 根工程 `clean verify` | 786 | 0 | 0 | 0 |

~~~sh
mvn -Djava.awt.headless=true -o -B -ntp -pl generation -am \
  '-Dtest=Page*Test,Export*Test,ReplacementServiceTest,PngPageRendererTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test
mvn -o -B -ntp -pl generation -am test
mvn -Djava.awt.headless=true -o -B -ntp -pl app -am \
  -Dtest=PageIntegrationTest,FrozenContractTest,ModuleBoundaryTest,GenerationMigrationTest,GenerationRestartTest,CandidateIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
mvn -o -B -ntp clean verify
test -f app/target/panelweft.jar
! ls app/target/lib | grep -E 'test-support|junit|surefire'
jdeps --print-module-deps core-api/target/core-api-*.jar
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' \
  org.panelweft.app.PageWorkbenchProbe "$(mktemp -d)"
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -jar app/target/panelweft.jar --smoke
git diff --check origin/main...HEAD
~~~

`core-api` 只依赖 `java.base`，应用运行库无测试依赖。打包应用 `--smoke` 和 [PageWorkbenchProbe](../../app/src/test/java/org/panelweft/app/PageWorkbenchProbe.java) 均退出 0。前者验证现有工作台启动、路由、SQLite 与释放。后者通过测试装配在真实窗口验证浅深色、1280 × 720、865 × 592、720 × 560 和 380 像素宽导出对话框，含历史命令禁用、在途输入与暂存、状态回调、上格换图、调序、历史画格选用和样稿发布。请保持探针窗口在前台，运行时切换到其他页签会干扰断言。

[历史只读](b-page-integration/light-history-865.png) · [窄窗页稿](b-page-integration/dark-editor-720.png) · [第 101 张画格](b-page-integration/frame-picker.png) · [换图预览](b-page-integration/swap-submit.png) · [完整页序](b-page-integration/order-submit.png) · [逐项确认覆盖](b-page-integration/export-dark-overwrite.png)

## 组长装配清单

下表中的类都在 `org.panelweft.generation.page`。入口共用同一套 `ProjectRuntime`，只注册一个 `View.PAGE`。三个对话框由页签打开，随所属工作台使用现有主题，不另建导航。

| 功能 | 入口类 | 构造参数 | 注册方式 | 依赖服务 | 当前状态 |
|---|---|---|---|---|---|
| 页面编辑 | `PageTabProvider` → `PageTab` | `editor, queries, resources, host, tools, 800, 5000` | 加入现有 `tabs`，声明 `View.PAGE` | 查询、结构、写命令、草稿、资源、工作台 | 生产实现、单测、联验和实窗通过，待正式注册 |
| 逐格换图 | `ReplacementService` → `ReplacementDialog` | `queries, dependencies, commands` | 放入 `PageTools.replacements`，页内逐格换图或指定 Swap 草稿 | 查询、依赖、命令、共享草稿和预览服务 | 页内实现及测试通过，待跨模块路由 |
| 页序调整 | `PageOrderService` → `PageOrderDialog` | `structures, drafts` | 放入 `PageTools.orders`，页内页序或指定 PageOrder 草稿 | 结构、草稿、查询、命令回执 | 页内实现及测试通过，待正式挂载 |
| PNG 导出 | `ExportPreflightService`、`ExportService` → `ExportDialog` | `queries, resources` 和 `platform, resources` | 放入 `PageTools.preflight/exports`，页内导出 PNG | 冻结查询、资源、平台授权 | 页内实现及测试通过，待宿主任务与关闭协调 |

在 `EvidenceViews.install(ProjectRuntime, FxWorkbench)` 中保留现有 A、起始页和证据页，向 `host.register` 第三个参数传入的列表追加以下内容。四参数 `PageTabProvider` 仅启用版式页，完整装配需传 `PageTools`。现有 `GenerationModule.Services` 缺少结构、草稿和依赖端口，在应用组装层从同一运行时取得即可，无需修改迁移或公共接口。

~~~java
var editor = new PageEditService(runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts());
var tools = new PageTools(
        new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands()),
        new PageOrderService(runtime.structures(), runtime.drafts()),
        new ExportPreflightService(runtime.queries(), runtime.resources()),
        new ExportService(runtime.platform(), runtime.resources()),
        runtime.commands(), runtime.drafts());
tabs.add(new PageTabProvider(editor, runtime.queries(), runtime.resources(), host, tools, 800, 5000));
~~~

1. 保留 `generation.pages` 入口。新建只传会话，编辑当前页传 `asset`，依赖图、版本历史和影响清单查看传 `exact` 及可选 `position`，概览恢复传 `draft`。区分当前写入页与历史页，按会话、资产、版本、草稿和步骤处理复用，避免同稿多写者。
2. 参照 `FxWorkbench.editorUpdated`，创建后首次刷新，并绑定 `PageTab.onChanged`。仅对存活页更新 `displayTitle()`、`dirty()` 与待核对提示。选中时刷新 `enabled()`、工具栏、菜单快捷键与上下文。保留 `requestLeave` 和放弃确认流程。
3. 计划路由经 `RouteChecks` 校验 `Work.REPLACE`，由宿主处理启动、交接、退出和刷新，传入计划号、步骤及目标页。页内将步骤带入 `Write.step`。宿主接管重启后的待核对操作，按原键查证并在用户确认后再处理确认记录。
4. 关联 `TaskManager` 和工作台关闭流程。发布中请求协作取消并等待已开始的发布及清理。保留项目 `exports` 默认目录和逐件确认。当前没有独立全局导出入口或外部目录选择器。

## 剩余风险与人工复测

正式组合尚未验证跨模块启动与退出、动态全局快捷键、并发窗口写入和重启后的全局待核对入口。页签回调已单独验证。尚未做 Windows/Linux 原生桌面人工操作、真实断电、巨量素材内存压力或预览与输出字体逐像素比对。输出不明时须保留现场，由平台按原授权核实，不能盲目清理或重新发布。

1. 新建单、双格，分别把原图放到上、下格，缩格时取消一次再确认。保存同时改名，重开项目检查后续稿及旧版。并排打开历史和当前页，核对快捷键、标题和离开提示。
2. 留下三类草稿再重启。只换上格，核对另一格的影响，检查旧版不变。外部增加页面后提交旧页序，确认冲突保留本地输入，手动重排再保存。
3. 选范围导出，先拒绝样稿，再单独确认。对已有文件拒绝一次覆盖，检查原文件内容。发布中取消或关闭项目，逐项核对成品、未发布文件和残余授权。
4. 从依赖图、概览及计划各进入一次，核对 Ref、草稿号与步骤。模拟应答丢失后仅查原键，重启确认没有重复页版、重复换图或重复发布。
