# 模块 B 最终验证

## B37-04 · 计划换图失败后的交付恢复

基线为 [`c624a95`](https://github.com/kele-buding/PanelWeft/commit/c624a9503409da15d34eeb5bacb6ccbc0af8744c)。在临时 SQLite 项目中拒绝一次页面建版，Core 留下持久化的 `REPLACE_SLOTS / FAILED`。丢弃返回值或在反馈成功后拒绝交付确认，再推进计划、关闭并重新打开项目。原代码将反馈固定在提交时的计划修订，其他步骤推进后便无法补报。原步骤恢复到待接受时又不符合只接受 `BLOCKED` 的交付条件。普通页拒绝接管已绑定的失败操作，原计划页无法开始下一次换图。两条中断路径在旧版实窗均无历史确认入口。

每次核对均组合当前会话、Core 待交付操作、原操作键和完整 `DraftMark`、V5 原始页版及计划步骤、失败回执、当前计划快照与原键关联的反馈记录。反馈号按原始请求体复算，检查成功回执的步骤对象与实际变更。Core 失败、计划反馈、结果展示与用户确认分别判定。

| 已核实的事实 | 预期及实测 |
|---|---|
| 提交时与当前均待接受，修订未变或仅增加一次 | `StepTransitions` 离开待接受再返回至少需要两次持久变更。仅其他步骤推进一次时可按当前修订有条件地报告原失败。旧绑定先按冻结的完整请求核对，确认拒绝后才能另建新修订的反馈，保留旧键及结果。核实受阻后才展示并确认交付。 |
| 绑定反馈已成功 | 读取原反馈回执和当前状态，不再次提交。仍受阻走原交付流程，已恢复的步骤走显式历史确认。 |
| 目标已完成、已重新开始，或其余步骤均为不可逆的已完成前置 | 前两者有目标步骤迁移证据。后一种情况下，`PlanRepository.apply` 的非空变更只能来自目标，受阻需至少一次变更，回到待接受需至少两次。仅在有充分证据时显示“确认失败结果”。确认时再次复核，走 `ProjectService.acknowledge`，不执行换图或推进计划。 |
| 有独立分支且多次升版、无原反馈成功证据、目标仍待接受 | 两个独立步骤各推进一次与目标失败再恢复均可能令总修订增加两次。公开接口没有步骤变更历史，保留待核对，禁止以版本差猜测。最小补充建议见[交接](b-final-integration-handoff.md)。 |
| 仅有受阻投影、回执未知或读取异常、身份不符、缺少可靠归属 | 保留原操作。没有 V5 归属的记录不能从计划页按页面或草稿认领。 |

### B37-04 回归

保留并扩展 `wrongIdentityOrChangedPlanCannotReportAGenericFailure`。旧入口仍然拒绝过期反馈，核对后仍有一条待交付换图。只有明确确认后它才离开待交付列表，旧失败回执仍可查。重开后新确认的操作以不同键保存唯一的 V2。并发测试覆盖同时核对和较慢页签读取到已提交的反馈，只有一次有效反馈。

`PlanPageWorkbenchProbe` 在实际 JavaFX 工作台测试装配上验证四条路径。步骤仍受阻、提交失败但反馈前中断、反馈成功但交付前步骤恢复，以及另一正式命令已令步骤完成。核对、关闭重开、取消、SQLite 拒绝 ACK、重试期间，计划快照、原正式页、换图和反馈操作数量均保持预期。在反馈前和反馈后中断的两种历史恢复场景中重新确认保存，只有选中格位发生变化。已完成场景实测计划入口关闭，普通页可确认旧失败且保留已有 V2。中断通过丢回调、故障注入和重建会话模拟，未进行物理断电测试。

2027-01-01 在 macOS arm64、JDK 21、仓库 Wrapper 缓存的 Maven 3.9.11 上复测。各次计数有重叠。仅使用临时项目和本地模拟。

- 专项共 48 项。`PlanPageRecoveryTest` 从 6 项增至 20 项，含旧反馈冻结后未进入 Core、明确拒绝、查回执失败、ACK 已写入但响应丢失及两个工作区重复确认。`GenerationPlanIntegrationTest` 18 项，`PreparedPlanRecoveryTest` 8 项，`PageCommandDeliveryTest` 2 项。
- `generation` 255 项，含依赖 315 项。`app` 374 项，含依赖 1052 项。根目录 `clean verify` 共 1052 项，含冻结契约和模块边界，比 `c624a95` 新增 14 项。以上各次失败、错误、跳过均为 0。`git diff --check` 通过。
- 实窗三组均通过。计划换图 4 个场景，普通页 13 组检查及生成到计划换图全链路。截图随探针输出，文件名为 `plan-history-BEFORE_FEEDBACK.png`、`plan-history-AFTER_FEEDBACK.png` 和 `plan-history-DONE.png`。

```sh
mvn -o -B -ntp -pl app -am test -Dtest=PlanPageRecoveryTest,GenerationPlanIntegrationTest,PreparedPlanRecoveryTest,PageCommandDeliveryTest -Dsurefire.failIfNoSpecifiedTests=false
mvn -o -B -ntp -pl generation -am test
mvn -o -B -ntp -pl app -am test
mvn -o -B -ntp clean verify
CP="app/target/test-classes:app/target/classes:generation/target/classes:app/target/lib/*"
java -cp "$CP" org.panelweft.app.PlanPageWorkbenchProbe /tmp/pw-plan
java -cp "$CP" org.panelweft.app.PageWorkbenchProbe /tmp/pw-page
java -cp "$CP" org.panelweft.app.GenerationWorkbenchProbe /tmp/pw-studio --plan
git diff --check
```

## PR #37 前一轮合并前复审

修订基线为 `4aa635b`，已含 #36 的 `5a8bfd9`。#37 直接面向 `main@21dee36`。本文下半部分保留原交付的实窗截图、各阶段计数及验收分工。本节按本次修订后的实测结果记录，重复运行不累加。

| 编号 | 修订前复现 | 本轮验证 |
|---|---|---|
| B36-01 · P1 | 普通重绘同版两位置仅出现一条，默认文字读失败后预览仍可用 | `RedrawInputSnapshotTest` 和 `GenerationSourceProbe` 逐条比对分镜、角色、场景的版本、用途、位置和备注。模拟生成后核对任务、候选及重新打开的正式 V2 原始和有效依赖。原图、道具和脚本不外发。 |
| B36-02 · P2 | 失败行没有重试入口，按版本再次添加被拦 | 每条引用先占自己的位置，按行检查读取状态。实窗控制多处失败、停用、连续重试、移除重加、关闭及选择其他设定。提示词、尺寸、其他勾选保留，计划锁定不允许移除。 |
| B36-03 · P2 | 已选 B，先返回的 A 仍会初始化重绘 | 用可控 future 交错 A/B 成功、失败与关闭、换项目。按会话、标签、序号、画格、分镜及编辑状态校验。旧成功和失败均不得更新界面。 |
| B37-01 · P1 | 原版本新增 4 个联测全部失败，START 或 READY 落盘后切断 Core 调用会永久得到 PENDING | `GenerationPlanIntegrationTest` 在 Core 入口前切断、提交后丢回调、外层查询失败、已受理未决、同号异内容、计划修订变化、采用失败反馈中断及页面启动和就绪回执丢失处注入故障。核对原请求体、新会话、操作与回执数、步骤绑定、任务、尝试、发送意图、调用、候选和 RETAIN。 |
| B37-02 · P1 | `PreparedPlanRecoveryTest` 原版本 8 项中 4 项失败。两条失效路径占位不退，另一工作区会错误释放正在复验的请求，回退写入被拒也能返回成功 | 子 JVM 在 STARTED 后无意图或已经 SENDING 时停止。有效计划明确继续，失效计划释放后独立生成。并发派发、取消等待、配置变化和条件更新被拒均复验。检查原意图和调用证据，不以超时判定未发送。 |
| B37-03 · P2 | SQLite 注入页面建版失败再拒绝交付确认。出现“重试确认”时步骤仍为 AWAITING_ACCEPTANCE | `PlanPageRecoveryTest` 与 `PlanPageWorkbenchProbe` 检查失败先反馈、重开重查、原反馈只生效一次、同页同草稿的非计划换图、归属错误、计划改变、同名 CHECK 和成功回执。失败不增版，成功只改上格，下格及旧页不变。 |

### 跨事务恢复依据

[公共契约 §§2、10](../design/public-interface-contract-v1.0.md) 与 Core 的 `WriteCoordinator.accept`、`OperationRepository`、`StepTransitions` 共同限定恢复。回执外层错误与内层 UNKNOWN 分开处理。项目内相同动作、操作号、请求摘要由 Core 先判重，修改内容返回 OPERATION_MISMATCH。新 Session 不改变摘要。一次查空不能证明未执行。

| 中断点 | 恢复动作和禁止项 |
|---|---|
| 本地确认后、Core 受理前 | 生成 START 从 `gen_attempt` 还原原号、计划、步骤、修订、任务和尝试。READY 指针与 V5 的请求依据同事务提交。失败反馈另带原 ADOPT 或 REPLACE_SLOTS 归属，只有 SAVED 将依据放入 `Feedback.saved`。回执外层 OK、内层未知且 pending 查成功无该键，才可在用户明确续作并复验通过后按原号原内容交给 Core 判重。旧请求不能改用最新修订。换图归属行本身不证明已提交，不凭它补写页面。 |
| Core 已受理、回调未到 | pending 中有原键则只核对。外层查询失败、身份不明、未决或步骤不符均不换号。失败回执缺少成果对象，恢复时让 Core 用原内容匹配已落盘的终态。 |
| 收到回执、本地未刷新 | 重查原 Receipt 的键和步骤对象，重读计划、绑定及实际输入。仅核实 RUNNING 和原尝试后才能进入 Provider。页面已到 RUNNING 或 AWAITING 时补核对已提交反馈，不重复推进。 |
| 本地更新、未确认交付 | Core pending 保留原操作，候选从任务和候选号恢复，换图用原号及草稿序号关联页版、计划与步骤。未知归属不反馈。交付失败只重试确认。 |
| 交付与计划反馈之间 | 换图和采用失败先取得匹配的正式失败，再核验对应 FAILED。禁止先确认交付再靠内存补报。若反馈已成功但确认失败，重开查原回执。BLOCKED 投影本身不能证明反馈已成功。 |
| 已准备、尚未开始发送 | 项目执行锁覆盖计划预留、复验、外发与回退。原 Session 内用写事务重查当前任务、尝试、反馈号、NOT_SENT、调用、意图、候选和待处理响应。只有证据完整且没有派发者才把计划 PREPARED 退回 PLAN_STARTING，保留 STARTED。无意图的普通任务或尚未开始的发送意图由现有流程确认未发送并结束。 |
| 收到响应、图片未落地 | 进程内保留未交付响应，失败时阻止切换。跨进程检查意图、调用、临时文件及已登记的原图地址。能恢复时只续取原图或核实模拟回执。真实响应只在内存时若进程被强杀，无法承诺找回字节，保留原任务及费用证据，禁止补发推理。 |
| 图片已落地、候选未登记 | 核对候选临时文件、摘要、资源、准备令牌及 RETAIN 原号。由 `GenerationRestartTest` 覆盖准备前后、登记未受理和回执未交付时的重开。 |
| 候选已登记、尚未就绪 | 核实原 AVAILABLE、访问能力、任务尝试和步骤后用 `ready` 恢复，沿用原 READY 依据。已有失败采用未交付时，另一标签不能提前解除受阻。 |
| 正式采用后、计划未刷新 | Core 在联合事务内写正式版本、候选关联、回执并推进步骤。重读 ADOPT、版本和 DONE，SAVED 仅核实。下游换图另行预览确认。 |

### 异步与任务复查

`GenerationSourceProbe` 通过真实控件控制回调次序，不用固定延时模拟竞争。另覆盖快速修改模型设置和参数、两个候选标签、刷新期间改变任务选择、重试中关闭及失效会话。预览绑定编辑修订，行读取与分镜请求各有独立序号。任务刷新按任务号恢复当前选择。候选各自核对原来源和操作。

READY 接受首次确认，RUNNING 只处理绑定任务，AWAITING_ACCEPTANCE 仍需用户确认正式采用，BLOCKED 先核验失败依据。失败保存后仍有可用原候选或页稿，才允许明确恢复到待采用。SENDING、远端未决、未写入响应以及取消等待均不能按未发送处理。`hasOpenAttempt` 的约束未放宽。

### 复审后实测

2027-01-01，macOS arm64，JDK 21，使用仓库 Wrapper 缓存的 Maven 3.9.11 离线构建。对照 `4aa635b` 的 1012 项，新增 26 项。以下各次均为失败 0、错误 0、跳过 0。

| 命令或入口 | 结果 |
|---|---|
| `mvn -o -B -ntp -pl generation -am test` | generation 255，连同依赖 315 |
| `mvn -o -B -ntp -pl app -am test` | app 360，连同依赖 1038 |
| `mvn -o -B -ntp clean verify` | 1038，含公共契约和模块边界。依赖与上一轮相同，app 增加 26 |
| 下方独立专项 | 12 类共 98 项。768 MiB 堆，导出 30 页 45 格，读取和关闭各 135 次，并发峰值 1，READ / EXPORT 最终占用均为 0。预检至发布 2712 ms，取句柄时堆采样最高 117 MiB |
| 真实 JavaFX | `GenerationSourceProbe` 13 组、`GenerationWorkbenchProbe` 默认与 `--plan`、`PlanPageWorkbenchProbe`、`PageWorkbenchProbe` 均通过。classpath 运行有 unnamed module 警告。使用独立临时项目 |
| 发布包 | module path 的 `--smoke` 通过，运行目录无测试库，core-api 的 jdeps 仅有 java.base |

新增项来自 `RedrawInputSnapshotTest` 2 项、`GenerationPlanIntegrationTest` 9 项、`PreparedPlanRecoveryTest` 8 项、`PlanPageRecoveryTest` 6 项和 `GenerationMigrationTest` 新增的 V4 升级场景。迁移核对包含 V1、V4 和现行版，逐次校验历史行、原件、回执、备份与再打开。重复运行不计入增量。

先完成 clean verify，再执行下列命令。其余四个实窗入口与打包检查见后文。线上模型、真实凭据和用户数据均未使用。

```sh
mvn -o -B -ntp -pl app -am test -Dtest=CandidateAdoptionIntegrationTest,GenerationPlanIntegrationTest,GenerationRuntimeTest,EndToEndPageChainTest,PageExportStressTest,PageIntegrationTest,PagePendingIntegrationTest,RedrawInputSnapshotTest,PreparedPlanRecoveryTest,PlanPageRecoveryTest,GenerationMigrationTest,GenerationRestartTest -Dsurefire.failIfNoSpecifiedTests=false -DargLine="-Xmx768m -Djava.awt.headless=true"
java -cp "app/target/test-classes:app/target/classes:generation/target/classes:app/target/lib/*" org.panelweft.app.GenerationSourceProbe
```

[本次提交的双平台运行以 PR #37 的 Checks 为准](https://github.com/kele-buding/PanelWeft/pull/37/checks)。组长装配事项及旧项目恢复限制见[集成交接](b-final-integration-handoff.md)。

## 原交付阶段记录

以下保留截至 `4aa635b` 的测试计数、截图和历史故障，当前修订结果以上文为准。

## B-FINAL-01 · 模拟生成与采用

基于 `origin/main@21dee36710b158e10a48195b1a428f5a1b66b9e4`。#20、#21、#22、#23、#24、#31、#33、#35 均已合并。开发前核对了各 PR 终稿、评审和实际接入点。测试使用临时 SQLite 项目和可丢弃的《潮汐邮局》，不读取真实用户项目或密钥。

- `CandidateAdoptionIntegrationTest` 用实际 Mock、Core、SQLite、ResourceService 回查候选、版本和图片。覆盖新建、重绘、不采用、输入与原稿分别/同时过期、再次变化、重名、停用、损坏、双确认、并发窗口、关联回滚、交付失败、重开原号核对。原始图片由 Core 控制读取，未增加清理操作。
- [分镜发送前核对](b-final/preview.png) · [首次候选](b-final/candidate.png) · [原稿对照](b-final/redraw.png) · [过期确认](b-final/difference.png)。均来自下述实窗探针。蓝白色块是仓库自带模拟模型的 8×8 测试图。
- 修改尺寸立即禁用旧确认。拒绝后调用数为 0。采用前取消不写入。随后新建、重绘、对已有过期画格确认差异共三次生成。第三次正式 V2 仍引用生成时的角色 V1，不自动替换为角色 V2。
- macOS 桌面可用范围限制了大窗口。880×640 使用真实场景，1440×900 和 1920×1080 对同一工作台根节点按目标大小执行布局和快照。首次直接最大化的探针未达到要求，调整后通过。大屏物理窗口仍待实机验证。

### 重放 JavaFX

在仓库根目录用 JDK 21 构建。此探针位于 app 测试代码，不随正式包分发。Windows 的 classpath 分隔符用分号。末尾追加 `--interactive` 可手工操作独立样例。

```sh
./mvnw -B -ntp clean verify
java -cp "app/target/test-classes:app/target/classes:generation/target/classes:app/target/lib/*" org.panelweft.app.GenerationWorkbenchProbe /tmp/pw-studio
```

每次使用全新临时目录。触发操作通过 JavaFX 控件，等待依据是控件状态、对话框、回执与正式版本。不会调用真实模型。

## B-FINAL-02 · 任务、计划和设置

- [生成记录及筛选](b-final/tasks.png) · [原任务详情](b-final/task.png) · [服务设置](b-final/settings.png)。截图里的“百炼”“真实调用”是适配器分支。测试装配只使用内存凭据状态、固定协议响应和本地产图，没有访问模型服务。任务号和“已生成”两种筛选都操作了实际列表。配置保存、临时凭据设置、测试连接、删除、变更使预览失效均已重放。单独用受控传输验证清单探针。空用量与费用在历史中显示未知或未提供。
- [计划换图浅色](b-final/plan-LIGHT.png) · [计划换图深色](b-final/plan-DARK.png)。`GenerationPlanIntegrationTest` 9 项核对启动回执、选中版本、步骤绑定、同一候选续作、前置失效、拒绝、未选格和重开。明确拒绝启动、没有发送意图的任务，原先回查会误报记录不一致。新增原任务核对断言已复现，限定计划、步骤、最终状态和未外发证据后通过。
- `GenerationRuntimeTest` 10 项覆盖独立执行位、未知外发拒绝同请求、配置竞态、原响应未落库、下载续取、旧会话回调、主动切换和费用未返回等。开发中识别两项兼容问题。旧 V1 项目查询执行位不再依赖后续远图表。已明确登记失败的本地模拟可由用户重新确认，远端未知仍隔离。未改历史迁移。
- `ServiceConfigurationTest` 13 项覆盖修订竞争、换端、密钥状态、换钥回执不明、重读与能力失效。`BailianModelProbeTest` 3 项验证清单查询与错误路径。参照[百炼图像模型](https://help.aliyun.com/zh/model-studio/image-model)及[查询模型列表](https://help.aliyun.com/zh/model-studio/list-models)。仅放行仓库批准的三种模型及单图参数子集。线上业务空间可见性、推理权限及账单未实测。

重放时先完成上方构建。第一条从真实计划打开生成、审核及换图控件。第二条单独检查计划页面和取消确认。两者均从测试装配进入，尚未改动正式 `PlanTab` 的转交分支。

```sh
CP="app/target/test-classes:app/target/classes:generation/target/classes:app/target/lib/*"
java -cp "$CP" org.panelweft.app.GenerationWorkbenchProbe /tmp/pw-studio --plan
java -cp "$CP" org.panelweft.app.PlanPageWorkbenchProbe /tmp/pw-plan
```

## B-FINAL-03 · 成页与发布验证

### 业务路径与失败边界

| 路径 | 检查点和结论 |
|---|---|
| 分镜 → 候选 | `GenerationWorkbenchProbe` 通过新建、取消、重绘、设置失效和[候选图库](b-final/gallery.png)。实际发出内容只含分镜和显式选择的角色、场景文字与用户补充。脚本、道具和图片只作本地上下文。缩略图通过 Core 顺序取得读句柄。 |
| 采用 → 正式画格 | `CandidateAdoptionIntegrationTest` 检查候选修订、归属、拒绝、并发、关联失败联合回滚、回执与原图。未选候选仍在历史，清理入口保持关闭。 |
| 重绘 → 新版 | 原稿引用及输入快照随候选保留。确认前不追加正式版本。重开后按原提交和正式版本追溯。 |
| 双重过期 | 输入、目标、两者同时变化及确认后再变均走重新核对。用户确认后携原检查依据换号，未知结果只查原号。 |
| 更新计划 | 真实 `PlanTab` 的“前往生成”按钮进入 B。用可控回调暂停发送，检查步骤已经 RUNNING、模拟调用仍为 0、关闭被保护。放行后关闭标签，旧生成路由被拒。点击计划中的“查看候选”回到同一任务。待采用时下游尚未解锁。 |
| 换图 | 正式采用解锁 `REPLACE`，独立 `PlanPageTab` 读取指定前置版本，预览、取消、再确认。上格更换，下格引用及原页不变，步骤 DONE。直接从计划进入页面还需组长修改 `PlanTab.handoff`。 |
| 排版 | `PageWorkbenchProbe` 验历史只读、草稿、暂停后暂存、保存中输入、框选历史画格、重排冲突、原号重开、延迟回调。单格与双格扩缩和明确保留位置另有 `PageIntegrationTest`。 |
| PNG | `EndToEndPageChainTest` 两组分别模拟 2、3 次，只采用第 2 张。正式换上格后再手修同一画格，分别发布并回读。两次均先验证旧分镜影响阻止正式导出，明确保留原构图后再预检。重开核实旧页及未选候选，检查模拟棋盘像素、手修色及下格像素不变。 |
| 任务恢复 | 本地未发、已失败、外发未知、响应已到、原图待登记、登记回执丢失各查对应证据。超时不能按零费用处理。无历史查询能力时不重发。同意图待核对时回原任务，独立合法任务可继续。 |
| 未决操作 | `GenerationRestartTest`、`PagePendingIntegrationTest` 和采用联验覆盖新会话、原号回执、重复核对、确认失败、过期响应和关闭保护。未通过实机断电验证。 |

### 导出压力和故障修订

使用 768 MiB 堆上限，在本工作树单跑 `PageExportStressTest`，4 项通过。15 单格、15 双格，共 45 格和 30 份不同原图，其中两张为 3840×2160。顺序导出 30 张 1200×1700、150 dpi PNG，合计 645458 字节。从预检到发布 3120 ms，读取 135 次，关闭 135 次，同时持有峰值 1，结束时 READ / EXPORT 均为 0。取句柄时的最大堆采样为 129 MiB，不代表全程进程峰值。另有[独立副本的 107 项导出专项及采样说明](b-final/page-export-verification.txt)，重叠用例不重复计数。

- 修复同一冻结批中错取另一张图仍通过校验的缺陷。预检和渲染均检查资源号，实际解码并释放。中途改序不改变已冻结结果。覆盖拒绝、不可写、取消和不明发布保留证据由导出专项核对。
- `BailianResponseLimitTest` 用本机回环模拟收到响应头和首字节后停传、分块超限。响应正文纳入总截止时间，读取至多 1 MiB 加一个判超字节。失败关闭流，只允许一次 POST。未对真实服务制造异常。
- [页稿](b-final/dark-editor-720.png) · [历史](b-final/light-history-865.png) · [改序冲突](b-final/light-review-order-conflict-720.png) · [未决换图](b-final/dark-swap-pending-380.png) · [覆盖确认](b-final/export-dark-overwrite.png) · [发布结果](b-final/export-light-results.png)。均为 macOS 上 JavaFX 实际控件。

### 阻塞及复验责任

`NOT_RUN` 包括线上清单鉴权、付费单图和账单、双平台原生设钥跨重启、物理断电、8K 压力、Windows 原生桌面、大屏实际显示器、跨平台字体像素一致性、正式包与 A 联演。现有账号与正式装配由组长负责。真实 Provider 无可用凭据或能力时保持阻断。不使用正式项目、真实密钥或组长额度。接入步骤和 F06、F07 复演入口见[交接文档](b-final-integration-handoff.md)。

### 本机测试汇总

2027-01-01，macOS 27.2.1 arm64，Microsoft OpenJDK 21.0.12.1 LTS。仓库 Wrapper 引导阶段尝试重新下载发行包失败，本机使用已缓存的同版 Maven 3.9.11 可执行文件，命令中的 `mvn` 均指该版本。临时项目无需设置任何真实凭据。

| 构建 | 项数 | 失败 | 错误 | 跳过 |
|---|---:|---:|---:|---:|
| 基线 main 根 verify | 957 | 0 | 0 | 0 |
| B-FINAL-01 根 clean verify | 969 | 0 | 0 | 0 |
| B-FINAL-02 根 clean verify | 1004 | 0 | 0 | 0 |
| 最终 generation 及依赖 test | 315 | 0 | 0 | 0 |
| 最终 app 及依赖 test | 1012 | 0 | 0 | 0 |
| 最终根 clean verify | 1012 | 0 | 0 | 0 |
| 768 MiB 导出专项 | 4 | 0 | 0 | 0 |

各次运行有重叠。最终根工程分别为 core-api 12、persistence 12、test-support 25、core 77、ui-common 11、asset-editor 286、generation 255、app 334。包括冻结契约、模块边界、旧迁移升级、跨 JVM 重启。JavaFX 独立探针和包启动另计。探针从 classpath 运行有 unnamed module 警告。按正式 module path 执行的 `--smoke` 通过，覆盖启动、概览、资产库、路由、SQLite 和释放。运行库不含 test-support、JUnit 或 Surefire，`jdeps` 输出只有 `java.base`。

```sh
mvn -o -B -ntp -pl generation -am test
mvn -o -B -ntp -pl app -am test
mvn -o -B -ntp -pl app -am test -Dtest=PageExportStressTest -Dsurefire.failIfNoSpecifiedTests=false -DargLine="-Xmx768m -Djava.awt.headless=true"
mvn -o -B -ntp clean verify
jdeps --print-module-deps core-api/target/core-api-*.jar
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
java -cp "app/target/test-classes:app/target/classes:generation/target/classes:app/target/lib/*" org.panelweft.app.PageWorkbenchProbe /tmp/pw-page
```

[第一层 PR #36](https://github.com/kele-buding/PanelWeft/pull/36) 的 [Windows 首次运行](https://github.com/kele-buding/PanelWeft/actions/runs/53120711775/job/164495097357) 在公共 ui-common 模块的 `ThumbnailServiceTest` 有 3 项等待回调失败，清理时仍有句柄，未执行到 generation。本机专项 9 项通过。[相同提交第二次运行](https://github.com/kele-buding/PanelWeft/actions/runs/53120711775/attempts/2) 为 Ubuntu、Windows 成功。尚不能断定超时根因已消除。未修改公共测试、工作流或超时门槛。

[第二层早期提交 b2f50bc 的 Windows 运行](https://github.com/kele-buding/PanelWeft/actions/runs/53123436320/job/164503651202) 共 1012 项，失败 0、错误 1、跳过 0。30 页输出和释放断言通过。另一个不可写目录测试在非 POSIX 分支把项目必需的 `exports` 目录换成了文件，`ProjectDirectory.checkedDatabase` 在随后查占用时按约拒绝访问。现改为在真实授权的项目外目录注入替换，并对默认导出位置分别验证只读权限或文件名被目录占用。两次均检查 FORBIDDEN、数据保留及读写占用释放，不破坏项目结构。另为运行时联测的异步查询补上单次等待上限。

[PR #37](https://github.com/kele-buding/PanelWeft/pull/37) 原基于 #36，复审时已切换到 main，最新提交及双平台验证链接见[该 PR 的检查记录](https://github.com/kele-buding/PanelWeft/pull/37/checks)。以提交号匹配运行，后续主分支变化还需复验。

## 原任务逐项验收

依据[分阶段开发与验收任务书](development-acceptance-plan.md)第 5.3、6.3、7.3、8.3 节，共 27 项。第三阶段原编号从 07 跳到 09。表中 `DONE` 限于该项约定的验证范围，`READY_FOR_INTEGRATION` 表示已独立联验、待接正式工作台，`PARTIAL` 表示仍有交付环节未完成，`BLOCKED` 表示受外部条件限制。`NOT_RUN` 标明尚未执行的具体验证。JavaFX 探针使用测试工作台。真实 Core 和 SQLite 联验不涉及真实模型计费。

| 任务编号 | 完成状态 | 核心实现 | 验证方式 | 剩余事项 |
|---|---|---|---|---|
| B-S1-01 | DONE | B 自有迁移、短事务、任务与候选唯一约束 | `GenerationPersistenceTest`、`GenerationMigrationTest` 验重复、回滚及升级重开 | 无 |
| B-S1-02 | DONE | 百炼模型及端点白名单、凭据短借、能力按修订失效 | [协议核对](generation-r-b-01.md)和 `ProviderBoundaryTest` 验无钥、换钥、未知能力及清零 | 账号实测见 B-S4-03 |
| B-S1-03 | READY_FOR_INTEGRATION | 指定分镜及设定版本、最终文本和费用预览、确认号去重 | `PreviewSubmissionTest` 和 `GenerationWorkbenchProbe` 验超限、改参、拒绝和双击 | 注册生成入口 |
| B-S1-04 | DONE | 出队复验、先写意图、区分模拟调用与发送未知 | `PreviewSubmissionTest` 验延迟、换配置、发送中断和不重发 | 无 |
| B-S2-01 | DONE | 响应限量落地、Core 准备原图、复用原字节及原下载记录 | `ResponseLandingTest`、`CandidateIntegrationTest` 验坏图、额度及恢复 | 无 |
| B-S2-02 | READY_FOR_INTEGRATION | 单双格、历史画格、页稿保存与恢复 | `PageIntegrationTest` 验扩缩格、重开、保存中继续编辑及丢回执 | 注册页面编辑页和草稿保护 |
| B-S2-03 | READY_FOR_INTEGRATION | 按格定位旧图、新版及影响，确认后只换选中格 | `PageIntegrationTest`、`PagePendingIntegrationTest` 验同图两格、冲突及原号恢复 | 接入页面换图入口 |
| B-S2-04 | READY_FOR_INTEGRATION | 范围预检、二次冻结比较、样稿及覆盖独立确认 | `ExportPreflightTest`、`PageIntegrationTest` 验缺图、变更、拒绝及释放 | 接入导出对话框和项目事件 |
| B-S2-05 | READY_FOR_INTEGRATION | 按冻结内容逐页渲染、回读临时 PNG、逐件授权发布 | `ExportServiceTest`、`PageOutputTest` 验取消、目标变化、部分发布及旧文件保护 | 接入平台授权和关闭保护 |
| B-S3-01 | READY_FOR_INTEGRATION | 原号登记候选，展示原图、尺寸和来源，不采用仅记审核状态 | `CandidateIntegrationTest`、`CandidateAdoptionIntegrationTest` 验重复登记、回滚及重开 | 注册候选页 |
| B-S3-02 | DONE | 输入与目标分别比对，同一事务锁定候选并关联正式版 | `CandidateCoordinatorTest`、`CandidateAdoptionIntegrationTest` 验双重过期、关联故障和联合回滚 | 无 |
| B-S3-03 | READY_FOR_INTEGRATION | 新建或重绘需确认，过期携原依据换号，未知只核原号 | `CandidateAdoptionIntegrationTest`、`GenerationWorkbenchProbe` 验并发、再次变化、重放和原版本引用 | 接入正式画格路由及回执交付 |
| B-S3-04 | DONE | 保留未知意图，隔离迟到响应，独立任务可重新确认 | `GenerationRuntimeTest` 验超时重开、同意图被拒、独立任务可运行 | 无 |
| B-S3-05 | READY_FOR_INTEGRATION | 计划定位只读，绑定任务与尝试，核实启动后才发送，候选等待采用 | `GenerationPlanIntegrationTest` 验启动拒绝、丢回执及候选就绪 | 接通计划到生成页的定位 |
| B-S3-06 | READY_FOR_INTEGRATION | 采用和下游换图分别带步骤，前置成果核实后单独确认 | `GenerationPlanIntegrationTest` 和计划实窗探针验重开、归档续作、指定格更新 | 向页面提供同一 `PlanWorkflow` |
| B-S3-07 | READY_FOR_INTEGRATION | 任务筛选、尝试、发送证据、候选与逐次用量，缺失费用标未知 | `GenerationRuntimeTest`、`GenerationWorkbenchProbe` 验调用计数、详情和未知费用 | 注册任务导航、侧栏及事件刷新 |
| B-S3-09 | READY_FOR_INTEGRATION | 停止新工作，未交付响应阻止离开，纯远端未知提示风险 | `GenerationRuntimeTest`、`GenerationModuleTest` 验持有响应、旧会话和切换失败 | 在正式切换及退出流程接入停稳、确认与恢复 |
| B-S3-10 | READY_FOR_INTEGRATION | 同项目模拟采用和离线手修分别导出 | `EndToEndPageChainTest` 2 组验证只采用第二张、归档唯一、重开和 PNG 像素 | 在正式候选包内与 A、组长复演两条完整路径 |
| B-S4-01 | DONE | 保留采用与不采用的候选，拒绝主动清理，缩格需确认保留位 | `CandidateAdoptionIntegrationTest`、`CandidateCoordinatorTest`、`PageIntegrationTest` 验重开、拒删和缩格 | 按首版范围继续关闭清理 |
| B-S4-02 | DONE | 重启核对原意图、原响应和原操作，迟到结果不得跨会话写入 | `GenerationRestartTest` 跨 JVM，`GenerationRuntimeTest` 和采用测试验丢回执、迟到及不重发 | 物理断电未测试 |
| B-S4-03 | BLOCKED | 已验证临时凭据、受控传输、删除阻断及脱敏 | `ServiceConfigurationTest`、`GenerationWorkbenchProbe` 仅离线联验 | NOT_RUN · Windows、macOS 原生凭据跨重启和授权付费单图、账单核对，需组长安排 |
| B-S4-04 | PARTIAL | 大图预算控制、30 页逐页导出、发布异常及未决写入恢复 | `PageExportStressTest` 在 macOS 验 45 格、135 次读取全部关闭、句柄峰值 1，另有发布及回执故障测试 | NOT_RUN · 双平台成品样页及正式桌面资源复核 |
| B-S4-05 | PARTIAL | 汇总测试工作台、操作路径、回执和截图证据 | 独立运行生成、计划及页面回归，见[验证记录](b-final-verification.md) | 同一正式候选包复跑 F06、F07 并联合验收 |
| B-S4-06 | READY_FOR_INTEGRATION | 设置页隔离模拟与真实服务，端点、模型或凭据变化撤销旧预览和探测 | `ServiceConfigurationTest` 及实窗探针验保存、换钥、探测、脱敏和删除 | 注入可修订配置、系统凭据库及安全探针 |
| B-S4-07 | READY_FOR_INTEGRATION | 注入百炼适配器，区分直接图像与远程地址，下载恢复不重发推理 | `BailianImageProviderTest`、`GenerationRuntimeTest` 以受控传输验异常、原地址续取及调用次数 | 组长核准端点并装配真实传输，付费验证见 B-S4-03 |
| B-S4-08 | READY_FOR_INTEGRATION | 完整页序按修订提交，冲突保留本地顺序 | `PageIntegrationTest`、`PagePendingIntegrationTest` 验外部改序、重开及原号回查 | 接入页序入口 |
| B-S4-09 | READY_FOR_INTEGRATION | 分项显示待发内容、输入过期及原稿变化，再变更须重核 | `GenerationWorkbenchProbe` 与采用联验验证旧确认失效和原快照保留 | 正式工作台复核两种主题及目标分辨率 |
