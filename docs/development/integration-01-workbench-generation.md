# Integration-01 · B 模块正式工作台装配与离线创作

> 此文保留当时的验收结果。Integration-03 已在正式桌面接入百炼与系统凭据。新窗口仍默认离线，现行入口见[AI 服务验收指南](integration-03-manual.md)，无需启动探针。

基线为 `main` 的 `1b3a100`（合并 #37）。本轮在 macOS Apple Silicon 上通过正式应用入口完成从分镜、模拟生成、采用、重绘到双格排版和 PNG 发布的流程。使用既有 `LocalGeneration.MOCK` 与 `MockImageProvider`。模拟原图为蓝色棋盘图案，经过真实的任务、尝试、候选登记和审核流程。应用使用本地项目目录，不需要网络或密钥。

快速体验见[五条人工验收路径](integration-01-manual.md)。原有 [B 模块交接](b-final-integration-handoff.md) 和 [B 独立验收](b-final-verification.md) 描述接入前的状态。本轮保留模块边界，未修改 `core-api`、已发布迁移、CI 和生产依赖。

## 宿主如何装配

1. `PanelWeftApplication` 启动欢迎窗口。创建或打开项目后，`Desktop` 为该项目取得独占运行时和锁。`ProjectRuntime.assemble` 注册 `GenerationSchema` 的 V1 到 V5 及同一个 `CandidateParticipantImpl`，再将服务和事务网关交给 `ProjectGeneration.connect`。
2. 会话生效后，`ProjectGeneration.resume` 建立一个 `LocalGeneration`。包内 `ProjectRuntime.workspace(host)` 只在会话匹配且服务就绪时取得一次 `GenerationWorkspace`。任务、候选采用、恢复、计划守卫共用同一个 `GenerationRepository` 和 `ProjectTxSupport`。正式版本、资源、依赖和联合写入继续走 Core。
3. `Desktop.present → EvidenceViews.install` 合并 StartViews、Core、A、B 的贡献，去掉重复的项目入口，替换同键占位导航。由 `ViewRegistry` 校验标识并一次调用 `host.register`。在 `refreshSession` 后才恢复工作区历史。保留 A 的释放回调和已有历史安全白名单，重开后按需从任务、资产和概览恢复业务对象。
4. `PageTabProvider` 使用 `PageEditService`、`PageTools`、`studio.plans()` 和同一宿主。工具包含 `ReplacementService`、`PageOrderService`、`ExportPreflightService`、`ExportService`，复用命令、草稿、项目及资源服务。预检冻结页序、版本和影响，发布经过 `OutputPlatform` 的目录授权与文件发布流程。

| 一级活动 | 导航与工具面板 | 已注册标签或入口 |
| --- | --- | --- |
| 资产库 | A 的 LibraryNavigation、宿主 app.resources 及原有 A 工具 | LIBRARY、EDIT，保留导入、草稿、分镜编辑 |
| 依赖 | app.graph、app.dependencies | TRACE、依赖图、HISTORY、COMPARE |
| 变更 | app.impact、app.changes | IMPACT、复核记录 |
| 计划 | app.plan、app.plans | PLAN、查看已绑定任务与恢复 |
| AI 生成 | studio.navigation() 替换 generation.tasks，studio.panel() 提供 generation.browser | GENERATE、FRAME、TASK、CANDIDATE，分镜选择、全部任务、刷新和模拟服务设置 |
| 排版 | generation.pages、generation.layout | PAGE，按正式页序浏览、新建、换图、页序和导出 |
| 常驻入口 | 顶部项目名与下方后台任务、设置、主题切换 | StartViews 的 PROJECTS、SETTINGS。导出在页面内处理，无独立 EXPORT 标签 |

## 跳转和使用规则

- 资产树、资产管理、分镜编辑器和 AI 生成工具区都能使用已保存的分镜。编辑器有未保存改动时提示先保存。传递具体的 `Ref`，保留所选版本，新的当前版出现时重新检查。
- `RouteChecks` 在改变焦点前校验会话、类型、版本、草稿、任务和候选归属。`ViewRegistry` 按业务身份复用标签。任务列表与详情分开，审核需要原任务和候选号。路由失效时显示失败，不改指其他对象。
- 打开正式画格可查看原图、来源、历史、追溯和依赖图。「重新生成」从正式依赖恢复分镜、输入及重绘原稿。采用时追加同一资产的新版本。旧候选仍能打开当时采用的版本。
- PAGE 用空入口新建，用资产号编辑当前页，用草稿号恢复，用确切页版只读查看并可定位格位。计划换图按原页版、计划号和步骤号单独打开。页稿基准过期时保留用户输入，等待核对。页面支持保存、暂存、放弃或取消关闭，暂存需要确认对应修改序号已落盘。

## 会话、关闭和恢复

每个项目窗口持有自己的工作区、面板和订阅。重复打开项目沿用锁和原窗口激活逻辑。关闭时，工作台先拦截处理中的业务操作，运行时预检后调用 `ProjectGeneration.quiesce` 和 `LocalGeneration.quiesce`，再处理离开决定和存储关闭。手动核对通过 `pauseIfIdle` 独占恢复阶段，覆盖工作区直接发起的工作、文件处理和事务间隙。异步检查在完成后回到 FX 线程更新窗口。

- 本地处理未完成、响应尚未保存、证据无法核实时阻止关闭。只有已核实为真实服务且远端结果不明的状态才能请求用户确认脱离。即使同意也要再次核对本地状态。
- 取消、锁冲突或关闭失败时，仍属于本项目的实例调用 `resume`，原预览和计划守卫保持有效。存储实际关闭后才解除绑定。手动恢复与取消关闭的回归覆盖了持有原预览继续生成。
- `ProjectGeneration.reconcile` 委托 `LocalGeneration.reconcile` 查原任务和尝试。核对保留 Core 原键恢复事务，不发起推理或下载。`OK` 只说明核对完成，任务状态可能仍为 `UNCERTAIN`。V1 旧模拟预览标识仅在已完成、无计划、可证明旧准备来源且原登记回执相符时允许只读核验，发送路径仍校验现行摘要。
- `ADOPT`、`REPLACE_SLOTS` 和 `ORDER_PAGES` 在通用待核对面板仅提供业务跳转。采用回到原任务的候选，换图由 `PlanPageWrites.recoveryPage` 核验原页和 V5 绑定。Core 只在待核对查询中补出换图原步骤号，未新增写入。缺证据、仍受阻、已推进和已完成的情况沿用 B37-01 至 B37-04 的归属和反馈条件。缺少必要的原步骤证据时保留记录。历史失败按要求单独确认。
- `RETAIN` 继续使用原登记恢复和候选核实流程。保存页稿时在途请求由编辑页持有，应用并展示原结果后才确认，保留提交之后的新编辑。成功确认后宿主通知收件箱按会话和操作号移除对应条目。不能确认的结果留待重查。

## 事件与刷新

| 事件 | 工作台响应 |
| --- | --- |
| PROJECT_OPENED、PROJECT_CLOSED | 会话事件总线切换作用域。Desktop 在打开后安装工作台并绑定当前会话，关闭后释放订阅、面板、标签、工作区及延时回调 |
| TASK_CHANGED、CANDIDATE_CHANGED、STEP_CHANGED | LocalGeneration 发布任务变化，结合候选、步骤事件刷新列表和已打开的详情。候选按当前归属和状态复查，计划页沿用独立订阅 |
| VERSION_CREATED、CURRENT_CHANGED、ASSET_STATE_CHANGED | 更新来源选择、资产树、概览及版本信息，页面重新核对当前指针 |
| LINKS_CHANGED、ISSUES_CHANGED、ORDER_CHANGED | 更新依赖、复核、页面列表及导出依据，失效相关缩略图缓存 |

`FxWorkbench` 按会话收集主题，用 100 ms 的 FX 延时合并变化，复用历史、影响分析、计划和资产树的现有订阅。异步回读校验会话、请求序号、可见性或标签存活状态。依赖视图仅在未编辑且无交付在途时重读。刷新不会自动发起生成、采用或正式保存。

## 本地验证

2027-01-01 在 macOS ARM64、Microsoft JDK 21.0.12.1 下验证。本机 Wrapper 下载 Maven 发行包失败，使用已安装的 Maven 3.10.0 和离线缓存。下表中的依赖模块重复执行，测试数只按最后一轮根构建计算。

| 执行项 | 结果 |
| --- | --- |
| `mvn -o -B -ntp -pl generation -am test` | 315 通过，含 generation 255 |
| `mvn -o -B -ntp -pl app -am test` | 1,061 通过，含 app 382。初跑查出 V1 模拟候选核对失败，补充旧证据核验后重跑通过 |
| `mvn -o -B -ntp clean verify` | 1,061 通过，失败、错误、跳过均为 0 |
| 模块明细 | core-api 12、persistence 12、test-support 25、core 77、ui-common 11、asset-editor 287、generation 255、app 382 |
| 契约与边界 | FrozenContractTest 和 ModuleBoundaryTest 通过。jdeps 检查 core-api 仅依赖 java.base，app/target/lib 无 test-support、JUnit、Surefire |
| 打包应用与差异 | 正式 JAR 的 `--smoke` 通过，覆盖欢迎、SQLite、A 与 B 注册、导航、路由和释放。Git 差异空白检查通过 |

新增或强化 `GenerationRoutesTest`、`GenerationRuntimeTest`、`CandidateIntegrationTest`、`CandidateAdoptionIntegrationTest`、`PagePendingIntegrationTest`、`PlanPageRecoveryTest`、`ShotEditorControllerTest` 等。下列 JavaFX 桌面运行单独计，不计入 JUnit 数量。

## 实窗操作和截图

`Integration01Desktop` 复用正式 Desktop 启动与临时目录工具，从欢迎窗口点击创建《潮汐邮局》，经正式工作台完成业务写入。断言通过正式查询读取版本、任务、依赖及页序，并解码发布文件。未向项目注入图片、修改数据库或替换运行时。

| 场景 | 实测结果 | 截图 |
| --- | --- | --- |
| I01 注册 | A、B、Core 标签及六个一级入口、底部入口检查通过 | [项目概览](integration-01/01-overview-layout.png) · [资产库与回声分镜](integration-01/02-shot.png) |
| I02 模拟生成 | 回声 V1 与场景灯塔湾，切换主题后保留输入，取消后无新增任务。真实配置、密钥和连接测试不可操作 | [深色生成面板和配置](integration-01/03-generation.png) · [浅色预览](integration-01/04-preview.png) |
| I03 采用 | 首次不采用，再次生成并采用。打开的资产树搜索自动显示正式画格，核对来源与依赖 | [任务列表](integration-01/05-tasks.png) · [详情](integration-01/06-task.png) · [审核](integration-01/07-candidate.png) |
| I04 重绘 | 同一资产从 V1 到 V2，重绘原稿精确指向 V1。可打开历史、依赖追溯和图谱 | [正式画格](integration-01/08-frame.png) |
| I05 排版 | 双格页保存后只换上格，下格未动，核对两条依赖。V1 只读，资产库重开复用当前页 | [窄窗口](integration-01/09-page-compact.png) · [大布局](integration-01/09-page-layout.png) |
| I06 页序和发布 | 将单格页移到双格页之前。示例项目全部 4 页需确认样稿，新增第 3 至 4 页可导出成品。解码 6 张 1200×1700 PNG，抽查成品格位及留白像素 | [样稿限制](integration-01/10-sample.png) · [成品预检](integration-01/11-preflight.png) · [发布结果](integration-01/12-export.png) |
| I07 工作台 | 收起、切换工具区和标签、深浅主题、任务与候选复用均通过 | 见生成配置与排版截图 |
| I08 双项目 | 两个示例项目同时打开，另一窗口查不到本项目任务及画格，拒绝外部候选路由。分别关闭再打开后归属正确 | 通过 |
| I09 关闭与恢复 | 提交生成后请求关闭被拦截，完成后可继续审核。页稿取消关闭后继续操作，再暂存重开。恢复 4 个任务、原候选、页稿、页序及版本，无遗留待核对项 | 通过 |
| I10 回归 | 欢迎和最近项目、项目锁、资产编辑与暂存、版本对照、依赖、变更复核、计划及 B37 恢复均有回归覆盖 | 见下文 |

实窗尺寸按 JavaFX Scene 内容区计。880×640 与 1200×740 实窗通过，880×640 检查了生成、预览及页面关键操作的可达性。屏幕可用区域为 1470×833，最大实窗内容区 1470×805。1440×900 和 1920×1080 的原生等尺寸窗口验收为 **BLOCKED**。概览及大排版图由同一个活跃 JavaFX 根节点按目标尺寸重新布局后截图。macOS 报告过 CVDisplayLink -6661，未阻断启动、断言和截图。

- `LifecycleProbe` 和 `WorkbenchProbe` 复测多窗口、项目锁、工作区恢复、主题、依赖、复核与计划等场景。A 专项运行 EditorWorkbenchProbe、EditorImportProbe、DependencyFinishProbe、EditorD5D6Probe 两阶段及 ShotRevisionProbe。
- `PageWorkbenchProbe` 的 13 组专项检查包括编辑页接收结果前后的确认保护。`PlanPageWorkbenchProbe` 用故障夹具准备数据，再以正式运行时和 EvidenceViews 重开，验证 ADOPTION、STILL_BLOCKED、BEFORE_FEEDBACK、AFTER_FEEDBACK、DONE 共 5 组。两者用于补充异常覆盖。

## 启动与复现

在仓库根目录使用 JDK 21。首次构建需能取得 Maven 和依赖，已缓存环境可改用上文的离线命令。Windows 使用 `.\mvnw.cmd`。体验时运行下列两行即可。

```sh
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar
```

[五条人工验收路径](integration-01-manual.md)从欢迎窗口开始。以下为验证人员使用的独立命令，需要桌面环境。第二条为 macOS/Linux 下的自动化操作，输出目录用于保存验收截图。

```sh
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
java -Dpanelweft.reduceMotion=true --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp "app/target/test-classes:app/target/panelweft.jar:app/target/lib/*:test-support/target/classes" \
  org.panelweft.app.Integration01Desktop "$(mktemp -d)"
git diff --check origin/main...HEAD
jdeps --print-module-deps core-api/target/core-api-*.jar
```

## 已知限制和 Integration-02

- **计划**　保留原任务核对、原尝试确未发送后的显式续作、计划守卫和已有换图交接。PlanTab 将换图转给持有 V5 依据的页面，避免绕开原操作归属。普通生成入口拒绝计划上下文，新计划生成仍禁用。下一步联调计划分镜与具体前置成果、启动和反馈原键、采用后就绪、逐格续作、跨重启多步骤异常及历史缺证据处理。
- **真实服务**　仅开放 MOCK。百炼配置持久化、原生凭据存取、连接与模型能力、外发和计费确认、受控下载与不确定结果恢复需单独验收。本轮未使用真实密钥、远端推理或付费请求。
- **桌面与耐久性**　原生 Windows GUI、两档大尺寸实窗、物理断电及大规模压力未验。保留现有工具区与标签设计，窄窗内长内容需要滚动。下一阶段应在合适显示器和目标系统复测。
