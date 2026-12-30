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

`PngPageRendererTest` 4 项：

- 双格从 snapshot 的 originals 以 `ReadUse.EXPORT` + lease acquire（非 PREVIEW），解码
  PNG 回读 300×400，中心像素分别来自上/下格；两个句柄都关闭，渲染器不调用 releaseExport；
- `ImageInfo` 宽 31、实际解码 30：`RESOURCE_UNREADABLE` 且消息含“尺寸”，句柄关闭；
- 上格成功、下格 missing：返回错误含“下格”，上格句柄已关闭、只创建 1 个句柄；传出不在
  snapshot 的页面时返回 `INVALID_ARGUMENT` 且不 acquire；
- 按 page.number 查 9 成功，查 1 失败；确认页码不取列表下标。

结果：`generation` **109 项**、根工程 clean verify **646 项**通过，失败/错误/跳过均为 0。
测试使用 `ResourceService`/`ImageHandle` 替身和小型合成 PNG，不是真实 Core 导出联验。

合成样张（由 `PageRenderer` 直接渲染，图像为测试合成色块，不是 D4 正式项目输出）：

![B-S2-05 合成样张](assets/b2-05-page-render-sample.png)

## 尚未完成（B-S2-05 未验收）

- 没有写 `PlatformService.inspectOutput` 的临时文件路径、PNG 回读校验、
  `publish`/`abandon`、覆盖确认、逐文件发布清单与部分失败报告；这些是 B-S2-05 的下一增量。
- 没有把 `PageRenderer` 接入 PageTab 预览：现有预览仍用 JavaFX ImageView + 同一
  PagePreviewGeometry；字号/字体/背景/页码函数尚未真正同一实现。
- 没有写 PNG `pHYs`/DPI 元数据，`PageRenderProfile.dpi` 本轮未消费。
- 没有异常/取消时整批释放 snapshot lease 的编排（应由上层导出流程 finally 完成）。
- 未与真实 Core `freezeExport`、真实 `ResourceService.acquire(EXPORT)` 资源联验，也未
  完成 D4 断网正式页输出、D5 真件保护或跨平台独立查看器验证。
