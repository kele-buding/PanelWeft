# UI-01A 与 UI-01B · 欢迎窗口和依赖关系复测

> 2026-12-29 更新 · [正式工作台接入 A-S1、A-S2 的实测结果和未验范围](ui-01-integration.md)。以下保留原阶段记录，三方整体验收仍待签收。

2026-12-29 · 在 `5c9eb44` 的独立窗口和 IDE 工作台上修订，代码与测试到 `c4a8bce`。本页 W01～W08 对应本轮任务。[UI-01](ui-01-workspace-lifecycle.md) 和 [UI-01B](ui-01b-workbench.md) 保留各自的历史记录与截图。另见[全局交互规范](../design/ui-guidelines.md)及[本轮探针输出](ui-01-finish/probes.txt)。

## 从示例进入依赖分析

点「体验示例项目」，检查保存位置和最终目录，再点「创建并打开」。进入《潮汐邮局》后，点「依赖」，展开项目名，搜索「潮信」，按 Enter 打开 V1 的依赖图。清空搜索可再看项目分类。点「依赖追溯」，先看上游，再切到下游。切换到资产库或变更管理后，依赖图和追溯仍在原来的标签页。

![示例确认窗口](ui-01-finish/light-sample.png)

![窄窗口中的依赖关系与停用资产](ui-01-finish/dark-dependency-865.png)

## 本轮改动

| 范围 | 原交互 | 当前交互 |
| --- | --- | --- |
| A01 | 示例入口直接要求选目录 | 先说明副本用途，预览默认路径，允许改位置。提交时独占创建预览的子目录，取消预览不写入。遇到同名目录使用 `潮汐邮局 (2)` 等。出现并发占名时重新预览并等用户确认 |
| A02 | 同名项目附八位编号 | 先用目录名，再用最短可区分的父目录后缀，路径仍相同才补短编号。完整路径悬停可读，打开时间只取成功打开记录 |
| A03 | 常用操作与修复混列 | 右键和「更多」共用同一菜单，按打开、定位与复制、移除分组。按平台显示文件管理器名称，移除只改本机最近记录 |
| A04 | 正常项目也有重新定位 | 目录失效时保留原名及路径，原行显示异常和恢复入口。只有验证身份、独占打开并完成项目检查后才登记新位置 |
| A05 | 重复打开可能只看到占用提示 | 当前进程复用窗口，最小化时恢复。外部占用提供明确原因和「重试」。首次打开已识别身份后，重试拒绝同一路径的替代项目 |
| A06 | 欢迎窗口常驻核对按钮 | 无未决事项时隐藏。单项尽量显示项目名，多项可展开时间、路径、检查结果和逐条确认按钮。读失败提供重试 |
| A07 | 列表操作依赖底部反馈 | 正在打开、占用和目录失效贴近项目行。复制和移除成功短暂提示。表单错误保留位置和可执行的下一步 |
| A08 | 示例边界和操作层级不清 | 主次按钮统一宽度与左对齐。两栏布局、主题、图标、创建表单和窗口尺寸沿用原方案 |
| B01 | 分类标题固定为「按类型浏览」 | 两处树根共用当前项目名称绑定和文件夹图标。仅更新标签，保留展开、分页与选择。长名提供全文提示 |
| B02 | 版本、停用等状态挤在同一行 | 名称和版本分层，停用、历史版本用独立徽标 |
| B03 | 上下游查询共用空文案 | 区分未选择、读取中、查询失败、对象不可用、上游空、下游空及筛选空。直接与间接关系只筛选已加载路径，未加载完时提示继续加载。无结果收起详情，失败可重试 |
| B04 | 入口、菜单与标签混用多个名称 | 「依赖」打开「依赖关系」面板，操作为「查看依赖图」与「依赖追溯」。标签含名称、具体版本和「依赖图」或「追溯」 |
| B05 | 左侧工具与中央标签已分离 | 保持活动栏、面板和标签各自的状态。保留精确版本路由、历史、概览与多项目隔离。未调整依赖算法、公共接口、A/B 模块或更新计划业务 |

### 窗口和写入保护

- [Desktop](../../app/src/main/java/org/panelweft/app/Desktop.java) 在后台解析真实路径、读取项目身份，按项目标识与目录比对已打开窗口，必要时使用 `Files.isSameFile`。同一实例中串行保护打开动作。激活时解除最小化，再调用 `toFront` 和 `requestFocus`，前台焦点仍受系统窗口管理器控制。关闭成功后释放会话、窗口记录和项目锁。没有跨进程激活通道，其他 JVM 占用时等待释放后重试。
- [SampleDialog](../../app/src/main/java/org/panelweft/app/SampleDialog.java) 复用已有创建请求和交付确认逻辑。未确定时按原键查，确认失败只重试确认，创建成功后只重试打开。示例填充前在独占会话检查是否已有资产。若填充中断可能已有部分写入，提示检查已有副本，避免自动再次填充。
- [LauncherRecovery](../../app/src/main/java/org/panelweft/app/LauncherRecovery.java) 对应无项目会话的 `pending(Optional.empty())`，当前只含创建操作。使用 `creation(原键)` 读取结果。未定、读取失败时保留检查，已知成功或确定失败时展示结果，用户点「我已了解」后才按该键和所见终态 `acknowledge`。失败可重试确认。项目内写入仍由各窗口的 `PendingPanel` 处理。
- 对已核实成功但尚未交付的创建，若用户移动了文件夹，先在独占打开的新目录核验原项目、操作和摘要。匹配后才在同一本机事务更新最近位置与回执定位，仍需确认交付。未知创建保留原授权目录。目录失联或身份不符不会被当作失败或自动重建。

## 验收结果

macOS Apple Silicon，JDK 21，JavaFX 21.0.13。`./mvnw -B -ntp clean verify` 成功，**321 项通过，失败、错误、跳过均为 0**。其中 core-api 12，persistence 12，test-support 25，core 77，ui-common 11，asset-editor 1，generation 3，app 180。相对首轮增加 14 项。测试包括两个独立数据库与资源、原键核对、同名与同路径、重定位、同项目标识但不同创建回执、树根动态更新及精确版本路由。

正式 JAR 的 `--smoke` 通过。以下 GUI 验证独立于 Maven 计数，探针运行于真实 JavaFX 窗口，通过控件事件、选择模型、真实服务和临时 SQLite 项目操作。目录选择在原生选择器返回后传入实际目录。截图直接来自运行中的场景、菜单弹窗或标明的根节点。

| 路径 | 结果与证据范围 |
| --- | --- |
| W01 | PASS · 默认位置、错误输入、取消、连续点击只创建一次、进入工作台、关闭及重开 |
| W02 | PASS · 创建两个同名副本，检查身份、目录提示及首份用户文件 |
| W03 | PASS · 未选中行的右键与更多菜单、分组、弹出边界、Esc、Finder 调用、剪贴板文本、移除后文件仍在和本地重开。Finder 最终选中效果待人工确认 |
| W04 | PASS · 实际移动目录，错误项目被拒，正确位置恢复，重复记录为零。原生选择器内的浏览和取消待人工复测 |
| W05 | PASS · 独立 JVM 持锁后释放、重试、最小化恢复、并发请求、符号链接、两个窗口独立状态，以及首次发现后路径被替换 |
| W06 | PASS · 无记录、单项、多项、读取失败、结果未定、确认失败后重新定位、按原键逐项确认直至提示消失 |
| W07 | PASS · 项目根节点、搜索、潮信 V1 停用、图与追溯分别复用、方向切换、筛选和空详情 |
| W08 | 部分通过 · 深浅色默认窗口、865 × 592、1024 × 768 通过，欢迎窗口另测 720 × 480。原生 1440 × 900 为 **NOT RUN**，同尺寸实际根节点布局与断言通过 |

原 [WorkbenchProbe](../../app/src/test/java/org/panelweft/app/WorkbenchProbe.java) 的 W01～W15 回归已通过，其中超出屏幕的尺寸只检查根布局。LifecycleProbe、RedesignProbe、PlanProbe（常规及 `--review`）、EvidenceProbe、GraphProbe、InteractionProbe、VersionProbe 也均退出 0。旧候选流程沿用测试参与方，未调用外部模型。

本轮新增探针运行时显示器可用区域为 1470 × 849 逻辑像素。本轮请求 1440 × 900 时两处实际场景均为 1440 × 823。保持正式根节点挂载到窗口，按目标尺寸布局并单独截取，文件名含 `root`。这项检查不能验证大屏上的原生窗口边界和焦点行为。

## 运行截图

共 24 对。浅色与深色使用同一套测试步骤。菜单图取自 JavaFX 自己的弹出层，窗口主体与菜单分开记录。

| 场景 | 浅色 | 深色 |
| --- | --- | --- |
| 欢迎窗口 | [浅色](ui-01-finish/light-welcome.png) | [深色](ui-01-finish/dark-welcome.png) |
| 体验示例项目 | [浅色](ui-01-finish/light-sample.png) | [深色](ui-01-finish/dark-sample.png) |
| 同名副本 | [浅色](ui-01-finish/light-duplicates.png) | [深色](ui-01-finish/dark-duplicates.png) |
| 同名副本窄窗 | [浅色](ui-01-finish/light-recent-865.png) | [深色](ui-01-finish/dark-recent-865.png) |
| 最近项目菜单（独立弹出层） | [浅色](ui-01-finish/light-menu.png) | [深色](ui-01-finish/dark-menu.png) |
| 目录失效 | [浅色](ui-01-finish/light-missing.png) | [深色](ui-01-finish/dark-missing.png) |
| 选到了另一个项目 | [浅色](ui-01-finish/light-wrong-folder.png) | [深色](ui-01-finish/dark-wrong-folder.png) |
| 另一进程占用 | [浅色](ui-01-finish/light-occupied.png) | [深色](ui-01-finish/dark-occupied.png) |
| 切换至窗口 | [浅色](ui-01-finish/light-switch.png) | [深色](ui-01-finish/dark-switch.png) |
| 一项创建未确认 | [浅色](ui-01-finish/light-recovery.png) | [深色](ui-01-finish/dark-recovery.png) |
| 两项创建详情 | [浅色](ui-01-finish/light-recovery-details.png) | [深色](ui-01-finish/dark-recovery-details.png) |
| 分别确认结果 | [浅色](ui-01-finish/light-recovery-results.png) | [深色](ui-01-finish/dark-recovery-results.png) |
| 项目根节点及停用状态 | [浅色](ui-01-finish/light-dependency-1280.png) | [深色](ui-01-finish/dark-dependency-1280.png) |
| 潮信没有上游 | [浅色](ui-01-finish/light-empty-inputs.png) | [深色](ui-01-finish/dark-empty-inputs.png) |
| 潮信的下游使用 | [浅色](ui-01-finish/light-letter-users.png) | [深色](ui-01-finish/dark-letter-users.png) |
| 丙 · 回声的筛选空状态 | [浅色](ui-01-finish/light-empty-filter.png) | [深色](ui-01-finish/dark-empty-filter.png) |
| 尾声 · 暮色没有下游 | [浅色](ui-01-finish/light-empty-users.png) | [深色](ui-01-finish/dark-empty-users.png) |
| 欢迎窗口 720 × 480 | [浅色](ui-01-finish/light-welcome-720.png) | [深色](ui-01-finish/dark-welcome-720.png) |
| 欢迎窗口 865 × 592 | [浅色](ui-01-finish/light-welcome-865.png) | [深色](ui-01-finish/dark-welcome-865.png) |
| 欢迎窗口 1024 × 768 | [浅色](ui-01-finish/light-welcome-1024.png) | [深色](ui-01-finish/dark-welcome-1024.png) |
| 依赖关系 865 × 592 | [浅色](ui-01-finish/light-dependency-865.png) | [深色](ui-01-finish/dark-dependency-865.png) |
| 依赖关系 1024 × 768 | [浅色](ui-01-finish/light-dependency-1024.png) | [深色](ui-01-finish/dark-dependency-1024.png) |
| 欢迎窗口 1440 × 900（仅根布局） | [浅色](ui-01-finish/light-welcome-root-1440.png) | [深色](ui-01-finish/dark-welcome-root-1440.png) |
| 依赖关系 1440 × 900（仅根布局） | [浅色](ui-01-finish/light-dependency-root-1440.png) | [深色](ui-01-finish/dark-dependency-root-1440.png) |

## 复现和人工补验

仓库根目录使用 JDK 21。下列命令用于具备桌面环境的 macOS。`LauncherFinishProbe` 会临时复制测试路径，随后尝试恢复先前的剪贴板内容。请使用独立测试环境。`-Dpanelweft.fileManager=true` 会请求文件管理器定位临时项目，省略该选项可跳过此项。

```sh
./mvnw -B -ntp clean verify
out=$(mktemp -d)
for probe in LauncherFinishProbe LauncherRecoveryProbe DependencyFinishProbe WorkbenchProbe
do
  dir="$out/$probe"
  mkdir -p "$dir/screens" "$dir/home"
  java -Duser.home="$dir/home" -Djava.io.tmpdir="$dir" -Dpanelweft.fileManager=true \
    --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
    -cp 'app/target/test-classes:app/target/panelweft.jar:app/target/lib/*' \
    "org.panelweft.app.$probe" "$dir/screens" || exit 1
done
```

- **NOT RUN** · 原生目录选择器内手工改位置和取消、Finder 最终高亮、点击菜单外部关闭与完整键盘焦点顺序。建议在屏幕下边缘再次检查弹出方向，核对重复打开时前台焦点。
- **NOT RUN** · 原生 1440 × 900 大屏、Windows 和 Linux 桌面文件管理器、Windows 实机 DPI、正式安装包及 A/B 业务联合装配。CI 构建通过也不能替代这些体验检查。
- **NOT RUN** · 依赖服务读错和资产不可用的人工故障注入。当前覆盖状态文案与分页回归。项目名称变更使用可观察属性测试，现有应用尚无正式的项目改名操作。
