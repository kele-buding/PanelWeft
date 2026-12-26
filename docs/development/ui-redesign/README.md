# PanelWeft 工作台实窗验收

2026-12-26 · [开发指南](../ui-design-guidelines.md) · [上一版 C15](../c15.md) · [重构前同一问题](../c15/highlight.png)

从[原创样例《潮汐邮局》](../d3-structures.md#生成原创演示项目)打开“乙 · 岸与桥”，可以沿上、下格找到两个画格使用的同一版林遥。浅色示例同时展示资源树和属性。深色示例收起资源树、展开图片预览，两种主题都能独立使用任一布局。

![浅色工作台和双路径高亮](light-highlight.png)

![深色工作台和预览带](dark-strip.png)

## 15 组原始截图

图像由运行中的 JavaFX Scene 直接输出，使用真实临时 SQLite 项目和受控资源。尺寸是内容区逻辑像素，不包括系统标题栏。最后一组截取公共确认框的独立 Scene。未使用原型图片填充业务数据。预览保留原图比例，乙页按实际双格上下组合。

| 场景 | 浅色 | 深色 | 尺寸 | 复查重点 |
| --- | --- | --- | --- | --- |
| 项目首页 | [浅色](light-home.png) | [深色](dark-home.png) | 1280 × 800 | 最近项目、当前项目、恢复草稿和目录授权。 |
| 工作台与资源管理器 | [浅色](light-workspace.png) | [深色](dark-workspace.png) | 1280 × 800 | 按类型组织的真实项目树，选中甲画格。 |
| 资产依赖图全景 | [浅色](light-overview.png) | [深色](dark-overview.png) | 1440 × 900 | 两条路径使用同一角色旧版，汇入乙页。 |
| 图片节点与属性 | [浅色](light-image.png) | [深色](dark-image.png) | 1440 × 900 | 选中甲，检查右侧预览、上游来源及下游页格。 |
| 变更影响路径 | [浅色](light-highlight.png) | [深色](dark-highlight.png) | 1440 × 900 | 两条路径共四处引用，检查上格与下格的独立箭头。 |
| 停用引用 | [浅色](light-disabled.png) | [深色](dark-disabled.png) | 1920 × 1080 | 道具潮信停用，连线及节点标记为红色。 |
| 依赖追溯 | [浅色](light-trace.png) | [深色](dark-trace.png) | 1280 × 800 | 直接与间接依赖，选中行下方逐段查看位置。 |
| 影响清单与复核 | [浅色](light-impact.png) | [深色](dark-impact.png) | 1280 × 800 | 按原因核对两条路径，再选择处理方式和填写理由。 |
| 图片预览带 | [浅色](light-strip.png) | [深色](dark-strip.png) | 1440 × 900 | 收起左侧，底部只展示两个画格和一张页面。 |
| 原地切换主题 | [浅色](light-switch.png) | [深色](dark-switch.png) | 1440 × 900 | 同一画布保持林遥 V1 选中、当前 V2 和四处高亮。 |
| 只读历史 | [浅色](light-history.png) | [深色](dark-history.png) | 1440 × 900 | 未注册历史模块时可查看具体版本并重新聚焦。 |
| 拖动分隔条 | [浅色](light-wide.png) | [深色](dark-wide.png) | 1920 × 1080 | 右侧约 303 px，底部约 175 px。 |
| 窄窗口 | [浅色](light-compact.png) | [深色](dark-compact.png) | 880 × 640 | 右栏自动收起，预览带按需折叠。 |
| 长名称与标签溢出 | [浅色](light-tabs.png) | [深色](dark-tabs.png) | 1280 × 800 | 额外保存真实长名称角色。标签、树、画布省略，完整名称可悬停查看。 |
| 字体与确认框 | [浅色](light-type.png) | [深色](dark-type.png) | 弹窗 | 验证用文案覆盖简体中文、V2、英文、数字和标点。 |

## 实现与修订

- 参考提供的 PanelWeft.html 源码和两张 A、B 截图。以 A 的图标导航、资源树、标签工作区和右侧检查器为主，吸收 B 的深色画布与可收起预览带。保留系统标题栏。考虑到跨平台命令可见性及同一套快捷键，macOS 也使用窗口内 MenuBar。
- 导航和面板继续使用原注册机制。资源按类型组织，左侧显示资产的当前版本。图谱使用精确引用，选中历史节点时右侧单列引用版本和当前版本。查看历史在有对应模块时交给提供者，否则按页列出具体版本。图谱内的展开、收起、定位和筛选不写项目。
- 实机发现部分苹方字重会解析为错误字形或过细字重。最终从打包后的 ui-common JAR 加载 Source Han Sans CN 常规与粗体，控件、菜单、确认框及 Canvas 核对实际字体。两份原始 OTF 合计 16,998,532 字节，保留 [Adobe 原始许可](../../../ui-common/src/main/resources/org/panelweft/ui/fonts/LICENSE.txt)。
- 首轮预览带裁切名称，后续按底部可用高度重新计算预览尺寸。汇入同一目标的箭头分配不同入点，预览和相邻资产按图谱顺序排列。修正长名称下版本号被挤走、弹窗文字截断和菜单首次显示前颜色尚未生效的问题。
- 工具区记录在项目外的 workspace.properties。分隔条可以拖动，窄窗口会临时收起面板。“视图”可以单独显示、隐藏或恢复默认布局。可在图谱更多菜单开关点阵、回到中心，在截断时增加上限。

## 验证环境和结果

macOS Apple Silicon，JDK 21.0.12.1，JavaFX 21.0.13，窗口输出缩放 2.0。JDK 21 离线全量 `./mvnw -o -B -ntp clean verify` 用时 17.935 秒。8 个模块合计 193 项通过，失败、错误及跳过均为 0。原有 175 项继续运行，专项修复新增 6 项，UI 分支新增 7 项缩略图、2 项布局、3 项偏好测试。core-api 的 jdeps 输出为 java.base。

以下桌面探针额外执行，不计入 193 项。

| 入口 | 本机检查结果 |
| --- | --- |
| --smoke | 打包应用启动、菜单路由、项目创建及交接、标签复用和释放通过。 |
| EvidenceProbe | 双路径、逐因复核、回执清空、关闭会话后标签释放通过。 |
| InteractionProbe | 加载第二页并在同一 FX 事件周期选择第 3 条，40/49 增至 49/49，选中项保留且路径可见。资产翻页后选择 45 个版本中的 V1。 |
| GraphProbe | 旧版、双路汇合和 4 处高亮、停用、缩放命中、展开收起、复用和释放通过。复核记录与浏览前一致，无新增待交付操作。 |
| RedesignProbe | 双主题、实际字体、菜单与弹窗同步、未提交复核输入、搜索、历史、预览双向选择、拖动和折叠、长标题、溢出及重启恢复通过。 |

### 本轮测量

下表来自单次本机运行。树形样本每档连续派发 24 组缩放与平移操作，检查返回原位且选择不变。FX 数据为每组调用耗时，未计入显示器呈现等待。最后一列来自另一组多位置 SQLite 查询。两类图的边数不同，不能将耗时相加当作打开时延。

| 节点数 | 树形边数 | 查询 ms | 布局 ms | FX 平均 / 最大 ms | 多位置数 / 查询 ms |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 10 | 9 | 1.486 | 0.335 | 0.119 / 0.195 | 25 / 0.713 |
| 100 | 99 | 1.866 | 4.898 | 0.465 / 0.527 | 295 / 3.919 |
| 500 | 499 | 5.879 | 7.981 | 1.327 / 1.650 | 1,495 / 18.722 |

《潮汐邮局》三个可见预览从首次请求到画布发出绘制命令用时 30.209 ms。切到深色及切回浅色并取 Canvas 快照分别用时 50.732 / 45.538 ms，背景像素、选择、布局和三张已载入图片均符合预期。连续开关图谱 3 次用时 339.596 ms，含探针轮询。上述记录不代表帧率或正式性能门禁。

## 复现

仓库根目录执行，需有显示环境。最后一个参数指定新的截图输出目录。探针在临时目录创建项目，不需要打开个人项目。

```sh
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
cp_path='app/target/test-classes:app/target/classes:app/target/lib/*'
run_panelweft_probe() {
    probe_name="$1"
    shift
    java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -cp "$cp_path" "org.panelweft.app.$probe_name" "$@"
}
run_panelweft_probe EvidenceProbe app/target/evidence
run_panelweft_probe InteractionProbe
run_panelweft_probe GraphProbe app/target/graphs
run_panelweft_probe RedesignProbe app/target/gallery
```

Windows 使用 mvnw.cmd，类路径用分号分隔。若桌面限制最大窗口或屏幕缩放导致逻辑尺寸不符，RedesignProbe 会报告实际尺寸并停止，需在可容纳目标尺寸的环境复验。

## 待验收边界

- 需在真实 Windows 桌面复查中文、系统缩放、快捷键、文件选择器和打包后的字体。当前没有 Windows 图形界面或两平台 jpackage 安装验收结论。
- 资源树提供查询和定位。正式编辑、生成和排版仍需 A、B 注册并联调。右侧检查器和底部预览由图谱接入，现有 ToolPaneProvider 继续安装在左侧。
- 密集图缩小时按层级隐藏细节，一对节点的多个位置可能合并显示。逐处信息在相邻资产、追溯或复核证据中查看。极密图的交叉和超长文本在其他平台仍需人工检查。
- 完整多轮长时间滚动、真实大原图下的显存峰值及输入端到屏幕的时延未测量。忙、损坏和取消回收通过受控测试验证，截图集使用可读原件。
