# B-S2-02 版式与页稿保存（后台增量）

2026-12-29～30 · 张赵翔（角色 B） · 分支 `feature/B-S2-02` · 2026-12-30 已同步 `main@f7033843`

## 代码框架与工程知识点

- **依赖方向**：新增的 `generation.page` 只依赖 `core-api` 与 `ui-common` 的冻结类型；
  不依赖 `core`、`asset-editor` 或 `app` 实现，不访问 Core 表。
- **唯一权威**：页面、页序和草稿仍由 Core 持有。B 只维护内存编辑表单、生成
  `PageEdit`/`Write`，通过 `AssetQueryService`、`StructureService`、
  `AssetCommandService.savePage`、`DraftService` 四个冻结端口交互，不建立第二套草稿库。
- **不可变值与纯函数**：`PageLayoutModel` 不修改输入 `PageLayout`；切换槽位、布局转换
  都返回新值。`PageLayout` 槽位数量、顺序和位置只接受冻结的 `SINGLE(FULL)`、
  `STACKED(TOP,BOTTOM)`。
- **单调序列与迟到应答**：`PageDraftCoordinator` 一次递增一个 `sequence`；每次暂存成功
  只推进已保存下界，较低序号的迟到应答不能覆盖更新的草稿头；正式保存成功只推进
  `formalSequence`，保存期间发生的更高序号输入仍保持 `dirty`。
- **先校验再写正式数据**：页名非空、槽位完整、每个槽位的画格版本可读且为
  `Kind.FRAME`，检查通过后才调用 `savePage`；回执 `OK` 还必须核对
  `SAVE_PAGE`、项目、操作号和草稿下界，避免把不匹配的应答当成成功。

## 已实现

- `generation/page/PageLayoutModel`：`single`、`stacked`、`selectFrame`、草稿结构校验、
  正式完整性校验和布局切换。按 B-S2-02 任务卡，**暂禁有图缩格**：`STACKED` 任一侧
  仍有画格时拒绝改 `SINGLE`；保留位置必须显式给出 `TOP` 或 `BOTTOM`。
- `generation/page/PageDraftCoordinator`：稳定 `DraftId`、单调 `sequence`、本地/草稿/正式
  三层下界、暂存应答乱序过滤、恢复已存草稿后继续递增、正式保存期间新输入保持脏；
  `beginEdit()` 在内存编辑发生时立即占用序号，`store(session, mark, edit)` 不重复占号，
  支持同一快照稍后暂存或跳过暂存直接正式保存。
- `generation/page/PageEditService`：
  - 新页读取 `StructureService.order(PAGES)` 得到页序修订，建立空单格草稿；
  - 已有页读取 `AssetQueryService.detail`，核对 `Kind.PAGE`、可读性、`PageLayout` 和
    `linkRevision`；也支持只提供资产号时用 `summary.current` 定位当前版；
  - 提供草稿号时调用 `DraftService.read`，恢复同一 `DraftId`、原编辑和 `sequence`；
  - 没有显式草稿号时用 `DraftService.list` 按 `savedAt` 倒序、`DraftId` 升序选择该页最新
    页面草稿；最新稿读失败或不是版式稿时不会静默新建另一份草稿；
  - 正式保存构造 `PageEdit`（新页带 `orderRevision`，已有页带 `base/linkRevision`），
    使用 `Write.submitted = coordinator.submitMark()` 调用 `savePage`；
  - 仅在回执键为本项目 `SAVE_PAGE` 本次操作时调用 `formalSaveSucceeded`；`CHECK`、
    `FAILED`、调用异常或未知结果不清稿，不推进正式下界。
  - `reconcileSaved` 按原 `OperationId` 查询 `AssetCommandService.receipt`：外层查询失败、
    查空或内层 `UNKNOWN` 保留正式下界和脏状态；只有匹配原键的 `OK` 回执才推进。
  - `rebaseAfterSave` 以成功回执第一项 `Binding.saved` 作为新基准并重读页面；保存期间产生的
    更高序号编辑保留本地名称/布局并继续 dirty，未更新时采用保存后的名称/布局，后续保存
    不再提交旧 `orderRevision`。
- `PageEditing`、`PageSaveOutcome`、`PageResults`：编辑表单、保存结果和统一结果工厂。
- `PageRenderProfile`、`PagePreviewGeometry`：单格/双格内容框、页码带、等比缩放居中计算；
  采用 `s=(boxW/w, boxH/h)` 最小值，缺图槽保留框位但没有绘制矩形，不裁剪、不拉伸。
- `PagePreviewLoader`：通过 `AssetQueryService.detail` 找到 `FRAME` 的 `ImageContent`，再用
  `ResourceService.acquire(ReadUse.PREVIEW)` 读取图像字节与 `ImageInfo`；每张图立即关闭
  `ImageHandle`，空槽跳过，不可读原图返回失败，不直接访问项目文件。
- `PageDraftCoordinator.discard`：仅在明确放弃后调用 `DraftService.discard`，成功后会话
  进入终止态；之后 `beginEdit`/`store` 被拒绝，不能把旧稿重新写回。
- `PageTab` / `PageTabProvider`：`View.PAGE` 的 JavaFX 页签工厂；包含页名、版式下拉
  （单格→双格显式选择保留位置、有图缩格拒绝）、画格选择（FRAME + LAYOUT 当前版）、
  等比预览、暂存草稿、正式保存、按原操作号核对、离开前保存/放弃/取消确认、确认后
  `discardConfirmed`。所有异步查询/图像读取在 FX 线程外完成，结果按 load/preview
  generation 丢弃迟到回包；图像解码在 `CompletableFuture` 工作线程完成后才回 FX 绑定。
- `PageEditHistory`：页签的撤销/重做快照栈（上限 100，新编辑清空 redo）；恢复只取旧内容的
  名称、布局、`keepFrom`，正式基准和共享 Draft 协调器始终取当前表单，保存后撤销不能复活
  旧 `base`。`PageTab` 的撤销/重做按钮与 `TabAction.UNDO/REDO` 都会调用 `beginEdit()` 占
  新序号，旧快照失去 redo 后不可恢复。

## 本地测试证据

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
.\mvnw.cmd -B -ntp clean verify
```

`PageLayoutModelTest` 4 项：单/双格结构、草稿空槽、正式完整性、槽位选择、显式
`keepFrom`、单→双、暂禁有图缩格、空双格缩单。

`PageDraftCoordinatorTest` 6 项：新稿从 0 开始、仅成功推进已保存下界、迟到低序号
不覆盖高序号、失败/UNKNOWN 不推进、恢复 seq7 后续写 seq8/9、正式保存成功时保留
保存期间的新输入、`beginEdit` 先占号再做暂存、放弃草稿后拒绝继续写。

`PageEditServiceTest` 13 项：新页读页序修订、已有页绑定 base/linkRevision、恢复草稿
身份与序列、新页保存使用 `Write.submitted` 与 `orderRevision` 且成功后才清 dirty、
已有页保存使用 base/linkRevision、CHECK 不清稿、页名为空/缺槽/画格不可读时不调用
`savePage`、按草稿列表恢复最新版式稿、列表读失败不新建稿、原键回执查回后推进正式下界、
查询失败或未决回执保持脏状态。
另含保存绑定回写、保存期间新输入保留两项。

`PagePreviewGeometryTest` 4 项：单格内容框与等比居中、双格上下框与间距、缺图草稿槽、
错误渲染参数拒绝。

`PagePreviewLoaderTest` 3 项：双格经预览端口读取并关闭句柄、空槽不查询也不读取、
后续画格不可读时失败且前一张句柄已关闭。

`PageEditHistoryTest` 3 项：撤销/重做恢复内容、保存后用当前新基准撤销、新编辑清空 redo、
空历史返回 empty。

同步 `main@f7033843`（#23 合入、UI-01 与 A-S1/S2 的已合提交）后，`generation` 88 项、
根工程 clean verify 625 项通过，失败/错误/跳过均为 0。
`PageTab` 已编入 generation 并通过全量编译验证，但没有独立 UI 自动化测试；测试使用
冻结接口的替身，不代表真实 Core 页面实现已联验。

### 真实窗口冒烟（假端口替身，不等于验收）

用临时 JavaFX 启动器把 `PageTabProvider` 生成的页签放入真实 Stage，使用一个只实现
`StructureService.order(PAGES)` 的替身服务。结果是：真实窗口显示空白单格页、未选择画格
占位和“单格等比预览”，状态“页稿已打开”；通过 UIA 把页名改为“测试页”后，状态变为
“有未保存的正式修改”，暂存草稿/保存页稿按钮从 disabled 变为 enabled。

![B-S2-02 PageTab real-window smoke with fake ports](assets/b2-02-page-tab-smoke.png)

该冒烟只证明真实 JavaFX 窗口的初始加载与页名编辑事件驱动，不验证实际画格选图、预览
解码、暂存、正式保存、离开确认或真实 Core。临时启动器未提交，窗口已关闭。

## 尚未完成（B-S2-02 仍未验收）

- `PageTabProvider` 尚未在冻结的 app 中注册；只有假端口窗口冒烟截图，尚无 app 内真实
  页稿窗口操作录屏。画格选择当前只提供每张画格的当前正式版，缓存/共享解码预算尚未接入。
- 没有接入真实 Core `DraftService`/`savePage` 的临时项目联验（需要 CORE-S2-01/S1-06
  或组长提供的页面写替身）。
- 自动暂存周期尚未实现，需按详设与 A/工作台共用 800ms/5s 基准后确认。
- `PageTab` 尚无自动暂存定时器，也尚未在真实 Core 项目上走完
  打开→改版式→暂存→保存→关闭/恢复/放弃的手工联验流程。
