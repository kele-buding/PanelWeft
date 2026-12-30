# B-S2-05 逐页 PNG 渲染（后台增量）

2026-12-30 · 张赵翔（角色 B） · 分支 `feature/B-S2-05` · 基于 `feature/B-S2-04@65e9aec`

## 代码框架与工程知识点

- **固定输入**：`PngPageRenderer` 只接受 `ExportSnapshot` 中的 `ExportPage`，只用其
  `layout`、`originals`、`number` 和 `snapshot.lease`。它不调用 detail/summary，也不按
  当前页读取新版本；导出期间换图/调序不影响这批页面。
- **复用同一版式**：`PageRenderer` 调用 `PagePreviewGeometry.calculate`（与页面预览共用）
  计算内容区、上下格、gap、页码带和等比适配框；只放大缩小，不裁剪不拉伸，图与框比例
  不同时居中留白。背景色和页码带由同一个 `PageRenderProfile` 驱动。
- **导出租约读图**：每格 `ResourceService.acquire(new ReadImage(resource, ReadUse.EXPORT,
  null, null, snapshot.lease()))`，每个 `ImageHandle` 和 `InputStream` 都是
  try-with-resources；逐格读、解码、关闭，不跨格持有句柄。渲染器本身不调
  `releaseExport`，由上层确认/导出流程在 finally 释放。
- **像素核对**：`ImageHandle.info()` 的 `Access.AVAILABLE`、宽、高必须与 `ImageIO` 实际解码
  尺寸一致；不一致、空流、不能解码、非本快照页、布局不完整均返回失败，不输出部分 PNG。
- **页码**：页码来自 `ExportPage.number`，不是循环下标；在底部页码带按字体度量水平/垂直
  居中，文字颜色按背景亮度取深/浅色。

## 已实现

- `PageRenderer`（纯 AWT，不读写文件）
  - `render(profile, layout, pageNumber, Map<Position, BufferedImage>) → BufferedImage`；
  - 单格/上下双格 `PagePreviewGeometry` 等比居中；全部槽位必须有实际图像，草稿空槽会
    直接抛 `IllegalArgumentException`，不会补错误比例的占位图；
  - 背景 `#RRGGBB` / `#AARRGGBB`；字体 `SansSerif`；高质量双三次缩放；
  - 输出 `TYPE_INT_ARGB` 画布，按 `PageRenderProfile.width/height` 四舍五入为像素。

- `PngPageRenderer`
  - 只从传入的 snapshot 找页；`render(session, snapshot, page, profile)` 与按 page.number
    查页的 `render(session, snapshot, pageNumber, profile)`；
  - `RenderedPng(number, width, height, geometry, pngBytes)`，bytes 防御性复制；
  - 逐槽 acquire EXPORT lease，解码尺寸与 `ImageInfo` 一致才合成；`ImageIO.write("png")`；
  - 失败消息带“第N页上格/下格/整页”定位；先读的后一格失败时，已取句柄已 try-with 关闭。
  - 仅返回内存字节，**不写临时/最终文件，不 publish，不释放 snapshot lease**。

## 本地测试证据

`PageRendererTest` 3 项：

- 单格 100×50 在 400×300 画布按 360×180 居中，四角为背景色、页码带确实有字；
- 上下双格使用各自 fit box（上 280×70、下 41×165），中心颜色来自各自图像；相同输入
  可重复输出，换页码→输出不同；
- 草稿缺下格或 pageNumber=0 拒绝，不补缺槽。

`PngPageRendererTest` 5 项：

- 双格从 snapshot 的 originals 以 `ReadUse.EXPORT` + lease acquire（非 PREVIEW），解码
  PNG 回读 300×400，中心像素分别来自上/下格；两个句柄都关闭，渲染器不调用 releaseExport；
- `ImageInfo` 宽 31、实际解码 30：`RESOURCE_UNREADABLE` 且消息含“尺寸”，句柄关闭；
- 上格成功、下格 missing：返回错误含“下格”，上格句柄已关闭、只创建 1 个句柄；传出不在
  snapshot 的页面时返回 `INVALID_ARGUMENT` 且不 acquire；
- 按 page.number 查 9 成功，查 1 失败；确认页码不取列表下标。
- PNG `pHYs` 元数据：150 DPI 写为每米 5906 像素、unitSpecifier=meter，回读可验证。

渲染增量验证时：`generation` **109 项**、根工程 clean verify **646 项**通过，失败/错误/跳过
均为 0。测试使用 `ResourceService`/`ImageHandle` 替身和小型合成 PNG，不是真实 Core 导出联验。

合成样张（由 `PageRenderer` 直接渲染，图像为测试合成色块，不是 D4 正式项目输出）：

![B-S2-05 合成样张](assets/b2-05-page-render-sample.png)

## 发布编排增量（同一 B-S2-05）

### 代码框架

- `ExportPlan`：由 `PlatformService.inspectOutput` 返回的本次 `OutputTarget`（含 path、
  exists、stamp、temporary）与冻结 `ExportPage` 一一对应，并绑定 session、confirmation、
  profile。`inspectDefault` 只用 `PlatformService.exportDirectory` 的授权目录，建议文件名
  `PanelWeft-样稿-0001.png` / `PanelWeft-成品-0001.png`（页码来自 ExportPage.number）。
- `ExportBatch`：逐文件 `FileOutcome(pageNumber, path, state, problem)`，状态
  `PUBLISHED/FAILED/NOT_PUBLISHED/UNKNOWN`，另有整体 `failure` 与 `leaseReleased`；
  `allPublished()` 只在全部 PUBLISHED 且 lease 已释放时为 true。
- `ExportService`：
  - `inspect` / `inspectDefault`：逐页调用 inspectOutput 取得临时文件与 stamp；任一检查失败
    时对已取得的 seen 顺序 `abandon` 并释放 snapshot lease，返回失败、不泄漏 grant；
  - `publish(session, plan, overwriteConfirmedStamps)`：每个 `seen.exists()` 的 stamp 都
    必须由调用方明确列入确认集，否则整批返回 FORBIDDEN、零 target 写入，并 abandon 全部
    临时；随后逐页渲染到 `seen.temporary()`，回读字节与 PNG 解码尺寸，全部通过后才按页序
    逐件 `platform.publish(session, temporary, seen, seen.exists())`；
  - 第二页 publish 失败时停止：此前 PUBLISHED、当前 FAILED/UNKNOWN、后面 NOT_PUBLISHED
    逐文件列出；明确 FAILED 的当前页和后面页调用 abandon，已发布文件不撤销，lease 在
    所有出口 finally 释放；UNKNOWN/PENDING 不废弃原 seen 临时，留待原份核对；
  - 协作取消：带 `BooleanSupplier` 的 publish 重载只在整页渲染前/每次 publish 前检查，
    不打断进行中的 publish；取消后前面已发布文件保留、当前及之后 NOT_PUBLISHED 并 abandon，
    返回 CANCELLED 并释放 lease；
  - `cancel`：授权尚未返回时对所有 target 调用 abandon 并释放 lease。
  - 导出目录/文件名仅是 B 内部建议规则；最终授权仍由 `PlatformService.inspectOutput` 判断。

### 本轮测试

`ExportServiceTest` 10 项：

- inspectDefault + publish：两张 300×400 PNG 发布到建议路径，逐文件 PUBLISHED，
  leaseReleased=true，逐页临时文件已被平台发布移走，release 恰好一次；
- 目标已存在但无 stamp 确认：整批 NOT_PUBLISHED/FORBIDDEN，旧字节完全不变，publish 调用 0，
  所有临时 abandon；
- 提交 seen.stamp 的确认：覆盖成功，旧字节被新 PNG 替换，publish 的 overwrite=true；
- 第 2 页原件缺失：整批中止，第 1 页 NOT_PUBLISHED、第 2 页 FAILED，零 publish 调用，
  两个临时文件均删除，lease 释放；
- 3 页时第 2 页 publish 返回 STATE_CONFLICT：结果 PUBLISHED/FAILED/NOT_PUBLISHED，
  已发布文件保留，后两页临时已 abandon，lease 释放；
- 第 2 页 publish UNKNOWN：第 1 页 PUBLISHED、第 2 页 UNKNOWN、临时保留待核对，
  lease 释放；
- cancel：所有临时删除并释放 lease；
- inspect 第 2 页被拒：第 1 页已得 grant 被 abandon、无残留 grant、lease 释放；
- 起始前已取消：全部 NOT_PUBLISHED、零 publish 调用、所有临时 abandon、lease 释放；
- 第 1 页 publish 成功后取消：第 1 页 PUBLISHED 保留，第 2/3 页 NOT_PUBLISHED，
  后续未 publish、临时清理、lease 释放。

上述增量全部合入后：`generation` **120 项**，根工程 clean verify **657 项**通过，
失败/错误/跳过均为 0。测试使用 `PlatformService`/`ResourceService` 替身与临时目录，不替代
app 的 `OutputPlatform` 真件验证。

## 尚未完成（B-S2-05 未验收）

- 没有把 `PageRenderer` 接入 PageTab 预览：现有预览仍用 JavaFX ImageView + 同一
  PagePreviewGeometry；字号/字体/背景/页码函数尚未真正同一实现。
- 没有 TaskManager/导出标签页与逐步进度；`ExportService` 已提供布尔取消检查与整单 cancel，
  但还没有与 UI 按钮/TaskManager 的取消令牌对接。
- 没有针对 UNKNOWN publish 的“按原 OutputTarget 重新核对/重试”编排；当前保留临时与 grant，
  需上层按平台凭据处理，不能换新号绕过。
- 未与真实 Core `freezeExport`、真实 `ResourceService.acquire(EXPORT)` 及 app
  `OutputPlatform.inspectOutput/publish/abandon` 联验；未完成 D4 断网正式页输出、
  D5 真件保护或跨平台独立查看器验证。
