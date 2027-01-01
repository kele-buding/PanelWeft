# Integration-02 增量更新联合验收

在正式工作台把林遥的圆形袖章改成菱形，更新甲，替换乙的上格，保留下格丁的旧设定。新旧版本都能追溯。计划达到 2/2 时，乙 V2 下格仍有一项影响。用户复核这处沿用、重新核实资源并通过导出预检后，两页成品才能发布。可按[五段人工操作](integration-02-manual.md)重演。

开发基于 [Integration-01 的 b82165f](https://github.com/kele-buding/PanelWeft/commit/b82165f588dec01be18ece93f330647e6c66e590)。[默认示例](integration-01-manual.md)仍从换装后开始。欢迎窗口提供可选的换装前副本，初态由正式接口创建，两个画格都引用林遥 V1，第一张页面采用双格布局，第二张为独立的尾声。模型使用本地 MOCK，图片为演示色块。

## 从计划到业务工作区

1. **选择范围**　影响清单按具体问题和版本复核。预案逐位置保留旧版、选择已有版本或等待前置成果。Core 预览排序并在创建时复查。未确认预案、仅打开工作区或改写补充文字都不会调用模型。
2. **核对交接**　`PlanTab` 记录选中步骤，`FxWorkbench`、`RouteChecks` 验证项目会话、计划、步骤、修订和用途。Core 的 `handoff` 返回准确的目标或来源分镜。工作台按窗口复用 Integration-01 的 `GenerationWorkspace`、事务、事件总线及页面工具。任务与候选从不同入口打开时复用同一审核标签，明确冲突的计划不会合并。
3. **MANUAL**　A 的 `EditTab` 和 `PlanStepHandoff` 接收原版及计划上下文。手工画格也能开始步骤、沿用前置正式结果、另存新版本和返回计划。在计划模式下退出或保留草稿不会自动完成步骤。同一活动草稿不能从概览再打开一个写入者。
4. **GENERATE**　交接给生成表单的是分镜 Ref。原画格是重绘目标，不能充当分镜。`PlanWorkflow` 逐项解析所选输入、用途、位置和前置成果。直接计划生成沿用冻结契约支持的分镜、角色及场景，道具通过分镜上游剧本追溯。约束字段锁定，补充文字及允许的参数可调。修改后旧预览失效，确认时再查修订、原版、输入和绑定。
5. **REPLACE**　`View.PAGE` 携带原页精确版本、计划和步骤。由 `PlanPageTab` 显示逐格前后图、版本和保留原因。只能提交计划所选变化。确认保存前，`PlanPageWrites` 再查上下文与原操作。前置正式 Ref 不会随资产当前版本漂移。用户取消保存时页面、历史和前置成果不变。

## 执行状态和恢复

状态及成果均来自 Core。B 持久化任务、尝试与操作证据。宿主不为已绑定的生成事实另发 FEEDBACK。

| 观察到的状态 | 工作台允许的操作与限制 |
| --- | --- |
| WAITING | 显示前置，不能提前执行下游。候选不能解锁页面。 |
| READY | 原依据仍有效时可打开工作区。用户确认后按原修订持久化请求并核对 STARTED。 |
| RUNNING | 有任务就打开原任务。保留 `LocalGeneration.planGuard` 和 `PlanWorkflow.beforeSend`，派发前再验绑定。 |
| AWAITING_ACCEPTANCE | READY_TO_ACCEPT 已核实。生成步骤等待明确采用，页面步骤等待明确保存。 |
| BLOCKED | 区分依据暂时失效与已有持久失败。核对原回执、原任务或前置。失效不能借重试换成新输入。 |
| DONE | 联合事务提交正式版本后显示成果。允许查看历史、依赖图、影响清单，不能再次执行同一步骤。 |

- **原任务**　明确核对先检查分镜、任务和尝试。原尝试可证未发送时由用户选择「继续原任务」走 `resume`。已有发送意图但结果未知时保留 UNCERTAIN。已知返回地址的下载恢复只取原图。失败或取消走 `reconcileFailed`。用户核对已登记候选走 `restoreReady`，只读审核不会推进状态。重复确认由步骤预约、启动保护和事务约束共同处理。
- **反馈**　使用 B 的 `PlanFeedback`、`PlanSteps` 和 V5 原始绑定核对操作号、请求体及回执。未收到响应时先查原号。不能证明请求一致、仍在处理或已失效时保留待核对。Core 的只读 `generationReady` 阻止因临时失效产生额外 READY 操作。取消等待不能证明请求未发出。
- **候选**　审核检查当前任务、候选、步骤、原画格和输入版本，差异须重新核实。采用沿用 `CandidateAdoption`、原图登记及 Core 联合事务。甲 V2 属于同一资产，保存实际输入和生成来源。回执未交付时从原候选核对。取消确认保留候选，明确拒绝唯一候选后保留原记录，另一次重绘须从有效影响重新规划并明确确认。
- **换图**　沿用 B37-03、04 的原操作号、DraftMark、页版、计划、步骤、原失败回执和反馈检查，读回结果后才能确认交付。已成功的换图按原回执展示，不再另存。取消后重新开始和持久失败后续存由 Core `resumeReplacement` 判定，临时受阻不会误发就绪反馈。

### 复审 I02-01 · 已生成候选的显式恢复

在 `94addc3` 复现了这一中断。V5 已存下 READY_TO_ACCEPT 的操作号和当时修订，Core 还没有接收反馈，另一个独立步骤推进了计划总修订。原步骤保持 RUNNING，任务已成功，候选为 AVAILABLE。旧版核对及采用都读回旧绑定并报 STALE_QUERY。已发送的任务不能靠「继续原任务」再次派发。

`PlanWorkflow.ready` 仍不能静默使用新修订。计划核对、任务核对、确认采用才可调用 `restoreReady`。它先核对原任务与尝试、确切候选、画格及基版、分镜、实际输入和前置正式结果。生成请求、已发调用、任务、尝试和候选保持原身份，只有已证实失败的**反馈**才允许换号。

| 核对结果 | 处理 |
| --- | --- |
| 原回执成功 | 核对项目、步骤和原请求摘要，交付原回执，重读计划，不再提交同一就绪事实。 |
| 查询失败、仍在 pending 或证据不足 | 保留待核对，不发新操作。查无记录且无 pending 时，只能以原号和完全相同的请求体交给 Core 仲裁。跨修订仲裁前还须查明目标步骤未变。 |
| 原回执明确失败，仅独立步骤推进 | `PlanOperations.checkFeedback` 核对原操作摘要、失败终态和最新修订。`PlanRepository.unchangedSince` 对照该步骤的 `step_record`。通过原状态机检查后，按当前修订另建反馈，保留旧号、旧请求及失败回执。 |
| 本步骤有 PROGRESS、状态或绑定变化，候选已采用或拒绝，依据失效 | 不能恢复旧候选来推进步骤。返回原任务或计划核对，必要时重新规划。 |

B 在同一事务重读任务证据、比较最近 V5 绑定、更新尝试指针并插入新绑定。若事务明确回滚且总修订没变，候选就绪重试使用由前一操作号唯一确定的后继号。并发核对共享同一后继，中断重开继续按已绑定的号核对。正式装配在 Core 提交时通过 B 的 `PlanAttempts.confirmReady` 做最后一次只读检查，防止绑定后另一窗口已拒绝候选，旧的图片留存记录却仍存在。

生成 STARTED 只用原预览原号仲裁，已过期时释放未发预约，必须重新预览确认。明确核对 FAILED、CANCELLED、采用失败和页面 STARTED、READY 时，同样核实原始反馈与步骤历史。保留 B37 的失败交付、派发、页面草稿和换图检查。没有改动冻结接口、历史迁移或 CI。

### 复审 I02-02 · 拒绝后的原计划与新计划

`PlanReview` 通过 B 的 `PlanCandidate` 异步按页批量核实原画格、计划步骤、当前任务尝试和唯一候选。概览只补读其展示的计划。拒绝成功后刷新本项目视图，重新激活生成或候选标签也能回看同一条记录。列表、概览和详情区分待执行、等待前置、候选待同步、等待采用、拒绝后需重新规划与已完成。

拒绝不产生正式版本，不清除影响，也不把原计划标为 DONE。原步骤提供「查看拒绝记录」和「重新规划」，后者定位到原画格影响。须由用户确认范围、新计划及生成。新计划有独立任务，旧任务和候选可追溯。未提供撤销拒绝、归档或替代计划关系。

### 独立步骤多次推进时如何判断原失败

全计划修订数无法区分「其他步骤前进」与「该页已经重试」。新增 Core 内部只读查询 `PlanOperations.replacementProgress`，通过 `PlanRepository` 核对失败操作、草稿序号、页面、计划、步骤、观察修订及原确认时的 READY_TO_ACCEPT，读取已有 `step_record` 中该步骤最近持久迁移。B 通过 `EvidenceViews` 注入的回调使用结果，不读取 Core 数据表。

只推进其他步骤时可按原证据核对必要反馈。该步骤已经被后续状态取代时，由用户明确确认历史失败，不能回退现状。证据不完整、读取期间修订变化或旧记录缺少 V5 归属时仍保留待核对。缺少只读回调的独立接入保留 B37 原保守规则。无需扩展 `core-api`，没有新增或改写数据库迁移。

## 依赖、刷新与发布

- 计划、任务、候选和原稿按当前窗口订阅事件。TASK_CHANGED、CANDIDATE_CHANGED、STEP_CHANGED 刷新业务状态。VERSION_CREATED、CURRENT_CHANGED、LINKS_CHANGED、ASSET_STATE_CHANGED、ISSUES_CHANGED 使相关来源重新核实。ORDER_CHANGED 关联页序和发布检查。切页保留补充词、候选审核输入及步骤选择。读请求带有效期，刷新不会自动发起下一步。
- 采用甲 V2 后，乙 V1 仍使用甲 V1，该旧链此时仍可达。乙还新增上格画格版本差异。换图后上格实际链为林遥 V2 → 甲 V2 → 乙 V2，原林遥 V1 → 甲 V1 → 乙 V1 完整可读。丁 V1 和尾声没有升版。乙 V2 仍经下格丁引用林遥 V1，只有下格原因继续待复核。
- 对丁的保留决定不会跨资产自动批准乙 V2。用户明确保留乙下格后再次检查原件。导出对当前正式页序、实际格位与原图单独预检。测试解码两张样稿和两张成品，检查 1200 × 1700、顺序、上格内容变化、第一页从 y=840 起全部像素及整张第二页不变。
- **I01-P2-01**　影响路径和追溯提供格位链接。页版相同复用标签，定位时滚动并突出目标，不重载输入。精确历史版不跳到当前版，位置不存在会提示。
- **I01-P2-02**　`LeaveChecks` 区分已选择与已成功放弃。后续页面或最终关闭检查中断时移除确已放弃的 A、B 标签，其他内容保留。已失效页面不能再被 `ViewRegistry` 当成可编辑页面复用。

## 自动化记录

上轮基准 `94addc3` 的 13 类专项为 114 项，根构建为 1,082 项。此次保留禁止静默换修订的 `readyInterruptedBeforeNewCoreRevisionCannotSilentlyAdoptThatRevision` 及原断言，新增 25 项。覆盖独立步骤推进一次和多次、回执丢失、原键异体、确定失败、在途、查询失败、本步骤 PROGRESS 与终态、绑定不符、输入失效、拒绝和已采用、双标签并发、再次中断重开。另复现并修复了新绑定写入后、Core 提交前候选被拒绝的竞态。尝试或任务不符用只读替身模拟，传输失败和取消在内存注入，不使用真实凭据。

以下为本轮结果。macOS Apple Silicon，JDK 21，本机 Maven，离线运行。下表各行有重叠，不能相加。所有通过的 Maven 行均为零失败、零错误、零跳过。

| 检查 | 结果 |
| --- | --- |
| 13 类专项，涵盖路由、计划、原键恢复、页面交付、模块边界与冻结契约 | 139 通过 |
| `mvn -o -B -ntp -pl generation -am test` | 315 通过 |
| `mvn -o -B -ntp -pl app -am test` | 1,107 通过 |
| `mvn -o -B -ntp clean verify` | 1,107 通过，含 app 428、generation 255、asset-editor 287、Core 77 |
| `FrozenContractTest`、`ModuleBoundaryTest`、`git diff --check` | 通过 |
| 正式包 `--smoke` | 启动、概览、资产库、路由、SQLite 和释放通过 |

B37 及相关回归含 `GenerationPlanIntegrationTest` 50 项、`IncrementalBasisTest` 4 项、`PreparedPlanRecoveryTest` 10 项、`PlanPageRecoveryTest` 29 项、`PageCommandDeliveryTest` 2 项。上轮专项初跑发现两项续存测试失败，核对字节码发现增量构建未包含新续存调用。清理后重新编译并重跑通过，原断言保留。

```sh
mvn -o -B -ntp -pl app -am clean test -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=PlanRouteTest,GenerationRoutesTest,ViewRegistryTest,GenerationPlanIntegrationTest,PlanPageRecoveryTest,PreparedPlanRecoveryTest,IncrementalBasisTest,PageCommandDeliveryTest,PlanOperationsTest,PlanAdoptionTest,GenerationRestartTest,FrozenContractTest,ModuleBoundaryTest
```

`jdeps --print-module-deps core-api/target/core-api-*.jar` 仅得 `java.base`。应用依赖目录未含 test-support、JUnit 或 Surefire。实窗驱动位于测试目录，未打入正式应用。

## 实窗和联合验证

在 macOS 桌面运行正式 JAR 和 JavaFX，自动化点击真实控件。主流程从欢迎窗口创建示例，使用应用编辑、提交、复核、发布。跨重启和第二窗口通过桌面控制器开关项目，读接口校验身份和结果。专项探针另用临时项目准备前置、注入丢回调等异常。故障测试与主流程的证据分列如下。

### 本轮复审的四次实窗

- `PlanReadyWorkbenchProbe` 默认、`--task`、`--candidate` 三次分别从计划、任务和候选确认恢复。仅在准备临时项目前置时截断甲的第一次 READY 提交。丁独立生成并采用后重开，确认[计划 1/3](integration-02/revision/01-interrupted.png)、[原候选存在](integration-02/revision/02-retained.png)。只读切换和取消没有写入。核对到[等待采用](integration-02/revision/03-restored.png)后乙仍等待，正式采用才允许换图，最终[完成 3/3](integration-02/revision/04-complete.png)。
- 核查 SQLite 和正式查询结果。每次共两任务、两尝试、两次本地调用、两候选，甲只调用一次。甲有旧、新两条就绪绑定，原操作 FAILED，新操作 OK，步骤只有一次 READY 迁移。共两次采用、一次换图。乙 V2 引用甲和丁的新成果，乙 V1 仍引用原画格。另一个服务测试只换上格并保留下格，核对版本总数、新旧依赖与原始生成来源。
- `Integration02Desktop --rejected` 从欢迎页建联合计划，拒绝唯一候选后重开。[原计划详情](integration-02/revision/rejected-plan.png)、[概览及列表](integration-02/revision/rejected-overview.png)、原任务、原拒绝记录均可回查。从[定位的影响](integration-02/revision/rejected-replan.png)仅选甲另建计划并完成。两次明确生成、一次正式采用、零换图。原计划无成果，乙没有解锁，影响未因拒绝自动消失。

### 原验收矩阵

下表沿用上轮场景编号，与本轮两条复审问题编号分开。原 11 次实窗也重新执行。

| 编号 | 验证路径与观察 | 证据 |
| --- | --- | --- |
| I02-01 | 单画格计划产生甲 V2 并完成。V1 仍引用原角色，乙未升版 | Integration02Desktop --single |
| I02-02 | 甲未采用时乙无法执行。正式采用解锁页面，只换上格 | Integration02Desktop、GenerationWorkbenchProbe --plan |
| I02-03 | 同一角色两个位置仅更新一处。另一角色、场景及经剧本追溯的道具保留原版。手工前置取实际保存的 Ref | GenerationPlanIntegrationTest，主实窗另保留分镜与灯塔湾 |
| I02-04 | 拒绝唯一候选后无成果。重新选范围并明确确认第二次，两个任务，仅一个新版本 | Integration02Desktop --single、GenerationPlanIntegrationTest |
| I02-05 | 重复进入复用任务和候选，双击确认、独立预览并发、重复采用和换图均未产生重复副作用 | 主实窗、GenerationPlanIntegrationTest、PlanPageRecoveryTest |
| I02-06 | 预览后、建计划后、确认生成前、候选后、采用前及换图确认前改变依据。过期操作受阻，临时停用再恢复不丢补充词和审核内容 | IncrementalBasisTest、GenerationPlanIntegrationTest、PlanPageRecoveryTest、GenerationWorkbenchProbe --basis |
| I02-07 | 跨重开核对原任务及候选。覆盖 STARTED 前后、PREPARED、发送意图、返回落地、登记、采用和换图未 ACK、失败反馈中断、反馈后丢回复 | 主实窗、GenerationRestartTest、B37 系列、PlanPageWorkbenchProbe 五组实窗 |
| I02-08 | 手工角色 → 手修画格。进入、退出、运行中重开、取消关窗、独立草稿恢复、正式保存和定位原步骤 | Integration02EditorDesktop、PlanStepProbe。Core 创建前置计划，选图直接提供临时 PNG 路径，未操作原生文件选择器 |
| I02-09 | 新旧图谱均有准确的角色、画格和页版边。历史页、同标签上下格、缺失格位、未保存输入与中断关窗复验 | 主实窗、Integration02EditorDesktop、PlanProbe 两种模式 |
| I02-10 | 先阻止成品并导出样稿，换图后保留未决问题，明确复核后重新预检、发布并解码四张 PNG | Integration02Desktop |
| I02-11 | 两个窗口互查，第二个项目不能读首项目任务、候选、计划或画格。分别重开复验 | Integration02Desktop 两种模式 |
| I02-12 | 普通生成、重绘、非计划采用、页稿暂存恢复、页序、换图、导出和重开 | Integration01Desktop、GenerationWorkbenchProbe 普通模式 |

### 同一项目的 20 张截图

| 阶段 | 点击查看原图 |
| --- | --- |
| 修改和复核 | [角色 V2](integration-02/01-character.png) · [影响清单](integration-02/02-impact.png) · [高亮路径](integration-02/03-path.png) · [样稿限制](integration-02/before-sample.png) |
| 配置计划 | [输入选择](integration-02/04-choices.png) · [预览顺序](integration-02/05-order.png) · [正式计划](integration-02/06-created.png) |
| 生成和候选 | [生成工作区](integration-02/07-generate.png) · [发送前核对](integration-02/08-preview.png) · [任务](integration-02/09-task.png) · [候选对照](integration-02/10-candidate.png) |
| 重开后采用 | [正式画格](integration-02/11-frame.png) · [采用后计划](integration-02/12-adopted.png) · [逐格对照](integration-02/13-swap.png) · [完成计划](integration-02/14-complete.png) |
| 依赖与发布 | [新版图](integration-02/15-new-graph.png) · [复核和资源](integration-02/16-reviewed.png) · [预检](integration-02/17-preflight.png) · [两页已发布](integration-02/18-export.png) · [重开旧版图](integration-02/19-old-graph.png) |

### 重跑实窗

先完成根目录 `clean verify`，使用有图形桌面的 JDK 21 环境，在仓库根目录执行。使用新的临时路径，避免混入上一次截图。各运行独立启动 JVM。

```sh
OUT=$(mktemp -d)
CP="app/target/test-classes:app/target/panelweft.jar:app/target/lib/*:test-support/target/classes"
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
run_panelweft_window() {
  class_name=$1
  folder=$2
  shift 2
  mkdir -p "$OUT/$folder"
  java -Dpanelweft.reduceMotion=true --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
    -cp "$CP" "org.panelweft.app.$class_name" "$OUT/$folder" "$@"
}
run_panelweft_window PlanReadyWorkbenchProbe ready
run_panelweft_window PlanReadyWorkbenchProbe ready-task --task
run_panelweft_window PlanReadyWorkbenchProbe ready-candidate --candidate
run_panelweft_window Integration02Desktop rejected --rejected
run_panelweft_window Integration02Desktop joint
run_panelweft_window Integration02Desktop single --single
run_panelweft_window Integration02EditorDesktop editors
run_panelweft_window Integration01Desktop regression
run_panelweft_window GenerationWorkbenchProbe plan --plan
run_panelweft_window GenerationWorkbenchProbe basis --basis
run_panelweft_window GenerationWorkbenchProbe ordinary
run_panelweft_window PlanPageWorkbenchProbe recovery
run_panelweft_window PlanStepProbe manual
run_panelweft_window PlanProbe core
run_panelweft_window PlanProbe paths --review
```

## 剩余边界

- 验证范围内未发现阻塞离线主流程的 P0 或 P1。拒绝唯一候选后按业务规则保留未完成的原步骤，需显式另建计划。草稿头不保存计划身份，无法仅凭基线推断其步骤。概览可独立恢复，继续计划应从原步骤进入，手修画格需重新选图。
- **需人工核对**　缺少原键、V5 归属或可验证回执的历史记录继续留在待核对列表。结果不确定时不推断失败、不自动重发。此次未出现重复模型调用、版本、反馈或原图登记，无法据此承诺外部服务的恰好一次执行。
- **NOT RUN**　真实推理、真实凭据、真实远端下载、物理断电及 Windows、Linux 原生交互桌面。进程中断、临时 SQLite、模拟传输和 CI 构建各自只覆盖对应边界。
- **Integration-03**　可进入真实服务适配与受控验证。先完善设置持久化、凭据隔离与清除、模型能力及额度提示、用户确认费用，再验证超时、取消、已发送但结果不明、原地址下载恢复和日志脱敏。需单独获准后才能实际付费调用。跨平台发行包与项目移交仍需独立验收。
