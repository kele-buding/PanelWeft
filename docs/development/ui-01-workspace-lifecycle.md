# UI-01 工作台与项目生命周期

> 本文保留 UI-01 的窗口设计、原验收结果、截图和录屏。体验步骤、导航及恢复说明已同步到 UI-01B。当前工作台遵循[全局 UI 规范](../design/ui-guidelines.md)，新一轮 W01～W15 及截图见 [UI-01B 工作台验收](ui-01b-workbench.md)。最新的[欢迎窗口与依赖关系复测](ui-01-finish.md)沿用独立编号。

2026-12-28 · 基线 `origin/main@f04c856`，已含 #16、#17。本文记录获准的项目入口、工作台与导航变更。原阶段的验收记录保留当时行为。复核涉及 SRS v1.2、概要设计、公共接口契约、Core 详细设计和测试计划、[UI 指南](ui-design-guidelines.md)、[开发验收计划](development-acceptance-plan.md)、[联调状态](module-integration-status.md)及 [D5～D6 记录](d5-d6-core.md)。基线未找到 AGENTS.md。

[UI-01 原录屏](ui-01/walkthrough.mp4) · [UI-01 原截图](ui-01/) · [启动命令](../../README.md#工程启动) · [实窗探针](../../app/src/test/java/org/panelweft/app/LifecycleProbe.java)

## 先体验一遍

1. 启动后点「体验示例项目」，确认副本保存路径后点「创建并打开」。默认创建 `潮汐邮局` 子目录，遇到重名依次使用 `潮汐邮局 (2)` 等。样例通过项目服务正式保存，后续操作会改变这个副本。无需联网、外部凭据或模型。
2. 首次进入时左侧是资产库，中央是项目概览，右侧属性和底部面板收起。点「依赖」，在左侧输入「乙·岸与桥」，单击匹配的「乙 · 岸与桥」打开依赖图。
3. 平移或缩放图谱，再点「变更」和「计划」。中央图谱保持原样。点「变更 → 全部影响清单」打开清单，切回图谱标签，左侧仍为变更管理。再次点「变更」可收起面板，顶部显隐按钮可恢复。
4. 点顶部项目名回到概览。点「创作内容 → 画格」在资产库按类型筛选，右击「甲 · 远眺」可直接看依赖图、依赖追溯、版本历史或相关变更。关闭全部标签后保留空白工作区，可返回概览或搜索资产。
5. 用「文件 → 新建项目」填写名称和简介，核对最终目录并创建。两个项目各有窗口。重复打开同一目录会定位原窗口。任意关闭一个窗口，另一个仍可使用。
6. 保持「重新打开项目时恢复上次工作区」开启，拖动左侧分隔条，打开一个旧版历史、对照或图谱，关闭项目并从最近项目重开，核对面板、活动标签和版本。可单独设置启动时重开最近项目。关闭最后一个项目回到欢迎窗口，明确退出使用文件菜单或欢迎窗口的「退出」。

[查看 UI-01 原版概览截图](ui-01/light-overview.png)

## 设计变更

**基线观察**　修改前用原有 `DemoProject --update` 生成《潮汐邮局》，运行原工作台和 RedesignProbe。[原界面](ui-01/before.png)里工作台已经持有项目会话，中央仍是项目列表。左侧项目入口、工具区域和列表重复承担项目管理，创建后还要再开一次。没有独立的首次进入路径，资源树显隐、图谱和活动标签的关系也不清楚。

**窗口归属**　[Desktop](../../app/src/main/java/org/panelweft/app/Desktop.java) 管理独立欢迎 Stage、归属欢迎窗口的创建向导、每项目一个 Stage 和一个 ProjectRuntime。欢迎窗口不装载标签栏、活动栏、工具树、属性或工作台状态栏。它的运行时只负责本机目录索引和创建回执。工作台保留菜单、可调整面板、标签、图谱属性与预览、状态栏。项目列表从工作台移出，草稿入口移至概览，输出目录授权在文件菜单。

**为何使用一个 JVM**　先核对了独立 JVM 的启动、锁与激活需求。独立进程能隔离进程崩溃，但需要额外的进程间通信来确认窗口身份、激活和退出，还要处理 Maven 与 jpackage 的不同启动器。现有运行时已经封装单个活动会话。将其按窗口构造能保留原锁、连接和关闭流程，在 FX 线程直接定位 Stage，无需启动或重启子进程。代价是 JVM 崩溃会影响全部窗口。另行启动的进程无法跨进程拉起原窗口，遇到项目锁会明确拒绝。

- 窗口按 ProjectId 索引，后台解析真实路径，核对目录中的项目身份。相同路径和身份优先激活，身份与目录冲突时拒绝。真正的写保护仍由 ProjectDirectory 的进程内占用检查和 `.panelweft.lock` 系统文件锁承担。新窗口在独占打开、迁移、恢复和路由检查后才显示，失败时释放新运行时，保留原窗口。
- 每个窗口有独立的存储上下文、事件总线、任务队列、草稿及输出服务、资源树和缩略图缓存。窗口间共享主题、导航偏好和本机索引。工作台只显示本项目的操作回执，欢迎窗口负责创建回执。项目间的异步结果按会话、请求代次和存活状态隔离。
- 创建时就地校验名称、父目录与可编辑的最终目录。已选同名目录只用一次，允许创建缺失的父目录。提交时锁定表单。CreateProject 保留描述，使用一组固定的项目身份及操作号。未知结果只按原键查询，交付确认失败只重试确认。已创建但未打开时只重试打开。样例与测试共用 [SampleProject](../../app/src/main/java/org/panelweft/app/SampleProject.java)，目标已存在时拒绝覆盖。
- 关闭走 `prepareExit → ProjectService.close → prepareLeave`。先查未决状态和运行作业，逐页取得离开决定，先保存，再收齐放弃确认，最后按各页修订执行放弃。取消第二页确认也保留第一页未放弃的输入。保存后复查 UNKNOWN 和任务停稳，继续原有生成端停稳、写入与输出空闲检查。关闭成功后才记住布局与路由，释放视图、订阅和运行时。退出逐窗进行，后续窗口取消不会重新打开已正常关闭的窗口。
- 正常关闭前截取可恢复位置。异常退出后采用上次正常保存的界面记录，草稿、原键回执和资源恢复依赖原业务机制。未保存到草稿服务的内存输入不承诺恢复。

## 导航、概览与动效

[活动栏](../../app/src/main/java/org/panelweft/app/ActivityBar.java) 标准宽 76，紧凑宽 48。UI-01B 统一了六个业务入口的行为。点入口展开或切换左侧工具面板，重复点击收起。高亮只标出当前展开的面板。切换中央标签不会改选左侧入口。底部单列后台任务与设置，主题可从「视图」菜单或应用设置切换。

| 入口 | 对应工作区和操作 |
| --- | --- |
| 顶部主页图标或项目名 | 复用当前项目唯一的可关闭概览标签，也可通过「视图 → 项目概览」或 `Shortcut+Shift+H` 打开。无会话的 `PROJECTS` 唤起欢迎窗口 |
| 资产库 | 单击选中，双击或 Enter 打开资产。对应编辑器尚未接入时打开该版历史。A 注册 `LIBRARY` 后在面板内提供资产管理入口 |
| 依赖 | 独立的依赖关系面板提供搜索、以项目名为根的分类树、最近查看和中央标签的当前资产。图谱与上下游追溯按精确版本分别复用标签 |
| 变更 | 选择全部影响清单、受影响资产、原因类别或已处理记录后才打开或定位到相应内容 |
| 计划 | 可继续本次会话内的未确认预案、查看正式与已完成计划。新建时先到清单勾选原因，确认创建前不会写入正式计划 |
| AI 生成、排版 | 模块未注册时禁用并说明原因，接入后由各自工具面板选择任务或页面 |
| 后台任务、设置 | 分别打开底部任务面板和设置标签。底部还可查看通知，图谱激活时可查看图片预览 |

[项目概览](../../app/src/main/java/org/panelweft/app/OverviewTab.java)在内容宽度至少 710 时按 61% 和 39% 排列，窄窗改为单栏滚动。空项目显示名称、简介、示例入口和暂未接入的创作能力。项目属性可查看身份、简介及目录。已有项目的读数来自下列服务。

| 区域 | 查询及边界 |
| --- | --- |
| 创作内容 | [OverviewQuery](../../core/src/main/java/org/panelweft/core/OverviewQuery.java) 在一次受控读取中按全部资产分组，包含已停用资产。点击十个类别进入对应筛选 |
| 继续工作 | 每项资产取最新正式保存的版本，再按时间取前 5 项。浏览、草稿或切换当前版本不会产生新保存。未完成计划按非 DONE 步骤汇总，展示最近两份计划的首个未完成步骤 |
| 待处理 | 与影响清单共用有效引用范围。按版本变化、停用引用、引用断点分别统计未处理原因和去重的成稿资产。清单分页时若当前页没有匹配，提示继续加载 |
| 草稿与回执 | 按当前会话查询未交付操作，先核对再恢复。DraftService 每次读取 4 条，携带查询和修订翻页。没有可用编辑器时保留草稿，只读提示 |
| 作品 | 画格和页面分别最多取 3 个启用资产的当前版本。使用 ThumbnailService 后台读取受控资源并解码。切换、隐藏、关闭释放旧图或请求 |

概览按版本、当前指针、启停、问题、引用、顺序和计划步骤事件标为过期，活动页合并 180 ms 内的刷新。切页时仅重新检查草稿和回执等易变信息，查询失败允许重试。[Motion](../../ui-common/src/main/java/org/panelweft/ui/Motion.java)使用 JavaFX 淡入淡出与 EASE_OUT。悬停 90 ms，标签及图片 125 ms，面板 165 ms。每个节点仅保留当前过渡，反复切换会中止旧回调。设置可减少动效。

## 本机状态、兼容性和交接

不改 core-api、冻结签名、业务表、项目格式或迁移版本。Core 新增只读汇总查询。平台目录沿用 ProjectRuntime.userDirectory，macOS 使用 `~/Library/Application Support/PanelWeft`，Windows 使用 `%LOCALAPPDATA%\PanelWeft`。

| 本机存储 | 规则 |
| --- | --- |
| catalog.sqlite | 新增 recent_display 表，按项目身份关联 recent_project。仅成功独占打开后同一事务更新显示名称、路径和时间。旧记录无可靠时间时留空，重开后补齐。移除按身份和目录匹配，只清最近记录和关联显示信息，保留项目及创建回执。多连接启用 busy_timeout |
| workspace.properties | 全局主题。早期文件可能保留布局字段，UI-01B 的项目窗口从默认布局或本项目的工作区记录开始 |
| desktop.properties | 启动策略、恢复开关、紧凑导航、减少动效、上次正常矩形和最大化。取最后正常关闭窗口的几何状态，按当前屏幕工作区约束，离屏时回主屏。窗口显示后再恢复最大化 |
| workspaces/项目编号.properties | 每个项目独立保存可恢复位置、活动标签或主动关闭全部标签的空白状态、最后使用的工具面板、左右和底部面板的显隐与尺寸、图谱网格及最近查看的 8 个依赖版本。最多恢复 200 个标签 |

偏好在应用内串行写入，独立进程用稳定的同目录文件锁合并变更。全局偏好按项更新，同一项以最后写入为准。各项目正常关闭后分别写入本项目的工作区快照。先写临时文件再替换，文件系统不支持原子移动时回退到替换。外部进程的偏好修改不会实时广播。

[WorkspaceHistory](../../app/src/main/java/org/panelweft/app/WorkspaceHistory.java) 在「重新打开项目时恢复上次工作区」开启时读取本项目记录。按新会话依次校验允许恢复的视图、精确版本、对照方向、图谱或追溯模式、正式计划及步骤。未安装模块、错误版本和无效路由逐个跳过并提示，旧版缺失时不会自动代换。最近查看按精确版本去重并过滤失效项。已收起的左侧面板仍保留上次选择，可用 `Shortcut+B` 展开。手动关闭全部标签后重开仍为空白。无可恢复标签且没有明确空白记录时打开概览。

面板搜索、选择和滚动只在本次会话内保留。重开不会恢复已确认放弃的预案输入，不提交复核、不创建计划、不发起生成、采纳、导出或核对重试。草稿和未决操作仍由原业务服务与回执机制保护。会话对象、控件、数据库连接、凭据、作业和资源句柄均不写入工作区。

### UI-01 阶段的模块交接记录

当前左侧主面板、旧工具兼容与模块接入方式见[开发指南第 9 节](ui-design-guidelines.md#9-导航和工具面板接入)。以下 PR 状态和交接安排反映 UI-01 复核时点。

[PR #18](https://github.com/kele-buding/PanelWeft/pull/18) 在复核时仍为 open，`feature/module-a@2c74f5b7b33bc4d214bc53e8c32174b791a199b9`。本轮只读核对，未合并或改写成员分支。[EvidenceViews.install](../../app/src/main/java/org/panelweft/app/EvidenceViews.java)保留已有联合装配签名，过滤旧 ProjectNavigation 和模块声明的 PROJECTS，完整装配仍检查全部视图及归属唯一性。

- A 合入时将 ProjectEntryController 可复用的建项与核对逻辑统一到应用入口，避免再挂 ProjectsTab。EditorContributions 保留 LibraryNavigation（`asset-editor.library`）、LIBRARY、EDIT 和工具面板。按具体资产种类接通空项目操作和草稿恢复，避免只注册了部分编辑器就开放全部草稿。
- B 按项目装配任务、生成、候选、页面、导出和设置。设置中需保留启动及布局选项。只有真实服务可查时才增加生成失败和未决任务。联合验收另测在途任务、停稳、恢复、候选事务及正式采纳。

## 验证环境与复现

> 下列命令、统计、W01～W16、录屏和截图均对应 UI-01 提交 `c91849a`。其中「图谱选择器」和活动栏双重标记为当时实现，UI-01B 已改为独立面板和单一高亮。当前检验步骤见 [UI-01B](ui-01b-workbench.md)。

本机 macOS 27.2.1 arm64，Microsoft OpenJDK 21.0.12.1，JavaFX 21.0.13，Maven Wrapper 3.9.11。欢迎窗口外框 960×620，内容区 960×592。实窗用独立临时项目和本机索引。双窗口截图使用 JavaFX Robot 一次抓取并排的两块应用内容区，其他 PNG 来自真实 Stage 的 Scene 快照。录屏由探针驱动真实控件，以 15 帧每秒采集活动 Scene，再由 FFmpeg 编码 H.264，1280×800、173 帧、约 11.5 秒，无音频或系统桌面。系统选目录由探针传入临时路径，手工体验时通过原生目录选择器选择。

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
./mvnw -B -ntp package -Dtest=OverviewQueryTest,CreateDialogTest,ViewRegistryTest,UiPreferencesTest,ProjectRuntimeTest,LeaveChecksTest,ModuleBoundaryTest,FrozenContractTest,WorkspaceHistoryTest,DesktopStateTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke

out=$(mktemp -d)
java -Duser.home="$out/home" -Djava.io.tmpdir="$out" \
  --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp 'app/target/test-classes:app/target/panelweft.jar:app/target/lib/*' \
  org.panelweft.app.LifecycleProbe "$out/screens"
```

本机使用已有 Maven Wrapper 镜像缓存，设置了 `MVNW_REPOURL=https://mirrors.huaweicloud.com/repository/maven`，仓库的默认地址保持原样。探针需要图形桌面。可在 java 命令中加 `-Dpanelweft.capturePair=true` 拍双窗，要求可用宽度至少 1440 且可捕获屏幕。加 `-Dpanelweft.record=true` 录屏需要 FFmpeg 的 libx264 编码器和可容纳 1280×800 内容区的屏幕。使用新的输出目录。普通应用不依赖录屏工具。

- 专项 10 类 53 项通过。完整 clean verify 用时 25.667 秒，8 个测试模块共 **298 项通过**，失败、错误、跳过均为 0。较基线新增 22 项，专项已包含在全量内。含 ModuleBoundaryTest、FrozenContractTest。jdeps 确认 core-api 只依赖 java.base。运行库无 JUnit、Surefire 或 test-support，入口 JAR 无 DemoProject、探针和测试夹具。
- 更新 ViewRegistryTest、RedesignProbe 和启动自检中绑定旧项目列表的断言。新断言检查无会话欢迎页、带会话概览、无常驻列表、视图复用和关闭释放。保留原工作台业务回归。EvidenceProbe、InteractionProbe、GraphProbe、RedesignProbe、PlanProbe（含独立 --review）、VersionProbe 均运行于实窗。PlanProbe 的候选参与方使用测试夹具，不能作为 B 真实接入结论。
- 以正式 JAR 和运行库为输入，使用 JDK 21 jpackage 的 app-image 模式生成 macOS arm64 临时应用，入口 `org.panelweft.app.Main`，运行时从 `$APPDIR/lib` 加载 javafx.controls 和 org.slf4j。直接启动包内可执行文件和 Maven 产物的 --smoke 均通过。临时包位于本机构建目录，clean 会清理，不提交二进制应用包。

## W01～W16 验收

| 场景 | 实测与范围 |
| --- | --- |
| W01 | 默认启动显示独立欢迎窗口，断言不含工作台导航、树、标签、属性或状态栏 |
| W02 | 新建《雾岛来信》，首尾空白清理、父目录自动创建、简介保存，直接进入空概览 |
| W03 | 必填校验、取消无记录、非空目录保留文件和表单，改正后成功。CreateDialogTest 另测服务端二次拒绝、丢失创建响应后只核对原键 |
| W04 | 最近项目名称过滤、Enter、双击均直接进入项目。无列表标签 |
| W05 | 示例共 20 项资产、10 种类型，3 张画格、2 个页面真实预览。版本变化 4 个问题，停用引用 2 个问题，引用断点 0 个 |
| W06 | 同时打开两个 Stage。向一方正式保存角色，另一方查不到资产、收不到事件、看不到该作业。作业中拒绝关闭。独立运行时测试补充草稿隔离 |
| W07 | 规范路径重复打开复用同一 Stage，错误身份拒绝。独立 JVM 持锁时第二个写会话被拒绝 |
| W08 | 实际影响复核输入取消关闭后仍在，确认放弃后关闭。EvidenceProbe 实测复核与回执。LeaveChecksTest 测受控标签保存、取消、批量放弃和 UNKNOWN 判定。A 的编辑器保存、B 的真实未决任务仍待联调 |
| W09 | 关闭一方保留另一方，关闭最后项目回欢迎页。退出路径另由 --smoke 验证 |
| W10 | 资产库、搜索选择、依赖图、变更、计划、概览反复切换，断言当前模块与资源面板展开标识独立 |
| W11 | 资源树右键、历史旧版及工作台路由打开图谱，核对高亮及确切版本。PlanProbe 另测逐因返回 |
| W12 | 关闭概览再连点两次入口，只有一个概览标签 |
| W13 | 销毁并重建 Desktop 与运行时，恢复深色、紧凑、面板宽高、普通窗口与最大化，单独验证恢复概览的资源面板。RedesignProbe 另测拖拽 |
| W14 | 恢复 11 个有效标签，新会话中保留 V1 历史、追溯、图谱、V1 与 V2 对照、计划步骤及活动页。未触发提交，步骤仍为 READY |
| W15 | 注入未装 LIBRARY、不存在的版本及未知视图，跳过 3 个并提示。自动打开遇目录迁移回欢迎页，可移除记录后按身份重开。子 JVM 未走正常关闭即结束，重开后草稿和原键回执可查，无重复建版 |
| W16 | 连续 24 轮标签、面板和主题切换，检查焦点、最终透明度、窗口关闭清理和 FX 未捕获异常 |

## 窗口实测及截图

均为 JavaFX 逻辑像素，场景不含系统标题栏。主屏输出比例 2，最终实测可用工作区 1470×849。探针在每次捕获前读取真实 Scene 尺寸。随着窗口变窄，概览提供纵向滚动，主导航可滚动，面板可手动唤出，标签过多使用 JavaFX 下拉列表。

| 目标内容区 | 实际内容区 | 验证结果 |
| --- | --- | --- |
| 720×480 | 720×480 | 单栏，双主题，顶部操作及活动栏可达 |
| 865×592 | 865×592 | 双主题，创作分类及最近保存可滚动 |
| 880×640 | 880×640 | [概览](ui-01/overview-880.png)，另测图谱和版本详情 |
| 1022×664 | 1022×664 | [概览](ui-01/overview-1022.png)及空项目 |
| 1280×800 | 1280×800 | 全流程、正常尺寸恢复和录屏 |
| 1440×900 | 最终 1470×821，早期另测 1440×821 | 系统限制，目标高度未验收。原探针另测 1440×800 |
| 1920×1080 | 1470×821 | 系统限制，目标未验收。见[实际最大化](ui-01/maximized.png) |

| 画面 | 浅色 | 深色 |
| --- | --- | --- |
| 空欢迎窗口 | [浅色](ui-01/light-welcome-empty.png) | [深色](ui-01/dark-welcome-empty.png) |
| 多条最近记录 | [浅色](ui-01/light-recent.png) | [深色](ui-01/dark-recent.png) |
| 新建项目 | [浅色](ui-01/light-create.png) | [深色](ui-01/dark-create.png) |
| 非空目录和原输入 | [浅色](ui-01/light-validation.png) | [深色](ui-01/dark-validation.png) |
| 空概览 | [浅色](ui-01/light-blank.png) | [深色](ui-01/dark-blank.png) |
| 《潮汐邮局》概览 | [浅色](ui-01/light-overview.png) | [深色](ui-01/dark-overview.png) |
| 图谱选择器 | [浅色](ui-01/light-picker.png) | [深色](ui-01/dark-picker.png) |
| 工作台与资源树 | [浅色](ui-01/light-resources.png) | [深色](ui-01/dark-resources.png) |
| 依赖图高亮 | [浅色](ui-01/light-graph.png) | [深色](ui-01/dark-graph.png) |
| 多标签与版本对照 | [浅色](ui-01/light-tabs.png) | [深色](ui-01/dark-tabs.png) |
| 紧凑导航和恢复跳过提示 | [浅色](ui-01/light-restored.png) | [深色](ui-01/dark-restored.png) |
| 720×480 | [浅色](ui-01/light-narrow-720.png) | [深色](ui-01/dark-narrow-720.png) |
| 865×592 | [浅色](ui-01/light-narrow-865.png) | [深色](ui-01/dark-narrow-865.png) |

[名称必填](ui-01/required.png) · [页面预览](ui-01/pages.png) · [设置](ui-01/settings.png) · [紧凑图谱](ui-01/compact.png) · [放弃确认](ui-01/close-confirm.png) · [目录失效](ui-01/missing-directory.png) · [操作录屏](ui-01/walkthrough.mp4) · [生命周期探针输出](ui-01/lifecycle.txt)

![并排的两个独立项目窗口](ui-01/two-windows.png)

## 复查与未验收范围

- 截图复查后修复缩小时缩略图与继续工作重叠、选择图谱目标后残留选择提示、重复打开后旧错误提示和 macOS 恢复最大化失效。探针检查缩略图底边、标签身份、提示和几何状态。早期某次 macOS 显示链路报告 CVDisplayLink -6661，屏幕抓取全黑。已增加空帧检查，交付采用最终正常捕获的原图。
- 尚未在 Windows 真机验证 DPI、原生目录选择、文件管理器和剪贴板，未物理拔插外屏。离屏和缩放坐标有单元测试。macOS 完成临时应用包启动，未进行面向分发的签名、公证、安装或 Windows 打包。
- 子 JVM 测试覆盖未走应用关闭流程后重新取得锁及业务恢复，未模拟硬件断电、系统强杀或长时间压力。跨进程定位仅提示占用。远端生成、正式候选端、编辑器、页面排版和导出仍依赖成员交付。
