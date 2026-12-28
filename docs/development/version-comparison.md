# CORE-S4-06　历史查询与版本对照

2026-12-28 · C02、C03、C04 · PI-03、PI-04、PI-15、PI-16。按[核心详细设计第 5.5、5.6 节](../detailed-design/core/detailed-design.md)提前交付独立工作台。沿用已有正式版本、操作历史、核实修订、原件保护与回执。此项没有新增表或修改冻结接口。[正式验收](development-acceptance-plan.md#core-s4-06)仍需要 INT-S3-05 的三方记录。

## 从一个版本开始

在资源树右击资产，选「版本历史与对照」。也可在图谱属性区点「查看历史」，或在依赖追溯点「版本历史」。选中历史行后，下半区显示原快照、两项备注、恢复来源、实际生成依据、原始引用、核实引用及更正记录。点「查看引用」追溯选中版本。上方两个下拉框分别决定对照左版和右版，默认从上一版看向当前版。若当前版是首版，可选相邻的较新版。换方向会打开或激活反向对照标签。

| 操作 | 确认依据 | 成功结果 |
| --- | --- | --- |
| 切为当前 | 当前版本、可读的目标版本 | 只移动当前指向。V5 切至 V4 显示当前 4/5。 |
| 恢复另存 | 当前版本、来源版本、所见核实引用修订 | 从 V3 另存得到 V6，显示当前 6/6。V3 及中间版本保留，旧页面不换图。 |
| 停用、重新启用 | 核对全部使用者、位置、在用状态及历史记录，传回 usage 的修订和预期状态 | 重新计算影响，版本总数不变。首版无物理删除入口。 |
| 操作记录 | 独立分页，按提交次序倒序 | 展示动作和操作前后实际版号。冻结 HistoryEntry 未给出每次启停方向，记录中统一标为「调整启停状态」，当前状态单独展示。 |

[HistoryTab](../../app/src/main/java/org/panelweft/app/HistoryTab.java) 从摘要读取当前版号和版本总数。正式列表按服务返回的版号倒序和修订游标读取，每批 40 行。跨页定位按 Ref 持续查询到目标和当前版，保留双选的具体身份。摘要、行、快照不一致或游标过期时暂停写入并重读一次。原文章序来自所选书版，另列独立章当前版。切换或恢复书版均不改章指针。

确认时通过原有 EvidenceDelivery 绑定操作号。成功先展示受影响成稿数，确认交付后再读摘要。UNKNOWN 保持原键核对，确认交付失败只重试确认。未完成核对时保留离开保护。切页撤销可见读请求，关闭时解除会话事件和图片订阅。

A、B 从资产详情、编辑或页格界面交接时可直接使用冻结的 Workbench。以下 left 和 right 必须属于同一资产，编辑器继续持有自己的未提交输入。

```java
workbench.open(new Location(View.HISTORY, session, left.asset(), left, null,
        null, null, null, null, null, null, null));
workbench.open(new Location(View.COMPARE, session, left.asset(), left, right,
        null, null, null, null, null, null, null));
```

## 如何核对差异

[CompareTab](../../app/src/main/java/org/panelweft/app/CompareTab.java) 在一次 compare 读视图中获取左右 Detail 和有效引用差集，按方向并排显示。两个历史按钮可回到对应原始记录。全部差异行共享滚动位置，可点上下箭头逐处跳转。上下文行、红色删除、绿色新增和修改均辅以文字或下划线。

- [文字](../../app/src/main/java/org/panelweft/app/VersionDiff.java)按正文、动作、对白和整书原文分别处理。先找相同前后行，再以两侧都唯一且顺序不倒置的行作为锚点。中间块按序对齐，使用相邻行的公共首尾判断邻近插入或删除，按 Unicode 码点高亮修改区间。单行超过 256 个码点时分段显示并保留原行号。任一侧中间块达到 10 万行时跳过锚点表。重复行或大段调序可能产生较宽的差异块，结果不保证最短。两侧总字符数为 N，散列表均摊时间和额外空间均为 O(N)，不建行数乘积矩阵。
- 页版从不可变布局逐格核对。按位置区分新增、删除、换版与更换资产。同一图的上下格各算一个位置。章序按位置和精确章版呈现。核实引用的差集另按用途和位置分组，只有一减一增才配对，多义位置保留各项及重复次数。位置移动呈现为旧处移除、新处新增。两侧共 L 条引用时，分组的均摊时间与空间为 O(L)。旧版更正经过可在该版「原始引用」「核实引用」及「更正记录」核查。
- [图片](../../app/src/main/java/org/panelweft/app/VersionImages.java) 使用工作台 ThumbnailService，按具体 Ref 在后台逐张申请受控缩略图，关闭流和句柄后再处理下一张。授权句柄给出的原件宽高、比例和格式随对应缓存项失效。单图预览上限 512 × 320，缩放相对于适应窗口的预览，放大不增加原件细节。拖动任一侧可同步平移，按每侧实际比例限制边界。缺失或繁忙时保留另一侧，恢复原件后点刷新。缓存不作为原件健康或导出依据。未实现可选的滑块叠图。

## 实测与复现

在 macOS Apple Silicon、JDK 21、窗口输出缩放 2.0 上执行。下表均为真实 JavaFX Scene 快照。尺寸按内容区逻辑像素计。探针给全新临时项目增加角色版本，使用演示绘图制作菱形袖章的手修稿，以正式服务保存画格并仅更换上格。未调用生成服务。

| 场景 | 浅色 | 深色 | 核对点 |
| --- | --- | --- | --- |
| 版本列表 · 1280 × 800 | [浅色](version-comparison/light-history.png) | [深色](version-comparison/dark-history.png) | 当前 V4，选择 V3，实际共五版 |
| 文字 · 1280 × 800 | [浅色](version-comparison/light-text.png) | [深色](version-comparison/dark-text.png) | 删除冬装，圆形改为菱形，新增铜铃 |
| 窄窗口 · 880 × 640 | [浅色](version-comparison/light-narrow.png) | [深色](version-comparison/dark-narrow.png) | 历史 V1 与当前 V6，收窄次要列 |
| 画格 · 1366 × 768 | [浅色](version-comparison/light-images.png) | [深色](version-comparison/dark-images.png) | 两版原件各 960 × 540，袖章形状不同 |
| 页版 · 1366 × 768 | [浅色](version-comparison/light-page.png) | [深色](version-comparison/dark-page.png) | 上格甲 V1 换 V2，下格丁 V1 未动 |
| 旧图缺失 · 1366 × 768 | [浅色](version-comparison/light-missing.png) | [深色](version-comparison/dark-missing.png) | 仅在临时项目移出 V1 原件，V2 可见，恢复后两侧重读成功 |

[VersionProbe](../../app/src/test/java/org/panelweft/app/VersionProbe.java) 通过。实际点击完成 5/5 → 4/5 → 6/6，核实 restoredFrom、启停不增版、9 条操作记录、默认方向和交换、上下差异、缩放平移及适应、隐藏后释放图片、恢复旧图、45 版中定位 V1、关闭会话和待交付数为零。

新增 8 项 Maven 回归。VersionDiffTest 6 项覆盖行对齐、补充平面字符、500 组随机文本双向还原、长文、版式和引用多重集。一次本机 100,003 行差异与逐字还原耗时 16.39 ms，含字符串回拼断言，不含 JavaFX 绘制和数据库查询。VersionSnapshotTest 1 项使用临时 SQLite 项目验证旧图的原始与核实引用、页格、重开及旧会话拒绝。ThumbnailServiceTest 新增 1 项验证尺寸元数据随会话和缓存清除、无额外核实或解码。U01、U02、K14、S13 的版本号与保护同时沿用 AssetOperationsTest，J19 的章版操作沿用 StructureOperationsTest。真实 A/B 消费端和 Windows 桌面仍待联调。

```sh
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' \
  org.panelweft.app.VersionProbe app/target/version-gallery
```

Windows 使用 mvnw.cmd 和分号分隔类路径。探针需要显示环境及足以容纳上述逻辑尺寸的桌面。
