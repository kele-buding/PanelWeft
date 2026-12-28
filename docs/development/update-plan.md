# 增量更新计划与步骤恢复

[CORE-S3-03](development-acceptance-plan.md#core-s3-03) · C10～C14 · PI-20、PI-21、PI-24 · [详细设计 §3.3](../detailed-design/core/detailed-design.md) · [测试分册](../detailed-design/core/verification-and-plan.md)

## 从影响到单格换图

在「影响清单」逐项勾选要处理的原因，点击「更新预案」。同一份成稿的多个原因合为一个步骤。选择手动修改、生成或页面换图，并为每个实际位置明确沿用原版本、改用当前版本或等待同一计划中所选步骤的新稿。修改范围、处理方式或输入后须重新预览。未勾选的成稿和已保留的决定不随计划变化。

例如《潮汐邮局》先选乙页，后选甲图。乙的上格等待甲的新稿，下格继续使用丁 V1。甲根据正式分镜和林遥 V2 生成。预览会把甲排在乙前面。「确认创建」只建立计划。候选登记、甲的正式采纳、乙页上格换图分三次提交。新甲图可用后，乙页仍指向原甲图，换图再次确认后才产生乙 V2。

预览成功后再次读取表单依据，问题修订、有效引用或所见当前版发生变化时须返回清单。页面换图至少有一格改版或等待。开始换图只登记 STARTED，核对换图另列出每个所选格位的旧图与新图，确认后才写入。遇同名页展示匹配身份并用原稿标记、新操作键和 Evidence 复验。中断后核对原记录，由可恢复的本地结果决定继续确认或重新开始。

计划详情读取正式 Step 状态、任务与尝试、前置关系、阻塞说明和正式结果。可从步骤打开具体资产版本，进入依赖图或历史对照。从步骤进入图谱时，属性区按当前所选精确版查询计划状态并可返回原步骤。图谱保持只读，计划页可独立操作。编辑、生成和候选工作区由 A、B 注册。缺少参与端时不发任务、不填成功结果。

### 逐因定位与返回

步骤按成稿的精确版本合并。每条原因左侧的图谱图标携带该 Issue 的成稿、问题号和修订，图谱按数据修订核对路径。首次定位会展开所需的中间节点，仍受节点上限约束。复用同一图谱时重新选择成稿并更新高亮。返回预案后，更新范围、处理方式、前置、输入版本和所选行保留。清单数据修订仍与预览一致才重新开放确认。已变化或无法核实时需重新预览，创建时 Core 仍会校验。

### 步骤交接

[RouteChecks](../../app/src/main/java/org/panelweft/app/RouteChecks.java) 在工作台激活标签前请求 [PlanOperations.handoff](../../core/src/main/java/org/panelweft/core/PlanOperations.java) 复核当前会话、计划、步骤、工作类型和可执行状态。从计划页跳转还须匹配所见计划修订及当前焦点。路由只读，不发送任务或提交成果。

- GENERATE 仅接受未绑定任务、输入有效的 READY 画格步骤。按冻结的引用修订和位置找到唯一 SOURCE 分镜，以选定的完整 Ref 比较。交接与正式写入共用 `Snapshot.resolve`，前置必须有同一计划内 DONE 的正式成果。不会代换为当前版，也不会退回原图使用的旧分镜。独立生成仍可定位无计划的确切分镜版。
- 计划详情可查看等待、受阻和已完成步骤。已有任务从 TASK 查看，先校验归属，再核对 B 只读状态中的任务号、尝试和分镜。异步返回时再检查计划修订。查看原任务不能启动新生成或再次采纳。
- EDIT 和 PAGE 分别核对手改与换图、目标基准、已有草稿的确切版和可继续状态。等待前置、依据失效和已完成的步骤不能重新执行。错误目标保留原工作区，刷新计划并核对输入后再操作。

## 预案和等待图

[PlanBuilder](../../core/src/main/java/org/panelweft/core/PlanBuilder.java) 使用步骤 UUID 索引和稳定 Kahn 排序。边由前置指向等待者。每步按不同前置累计入度，位置输入仍逐项保留。所有零入度步骤按原选择序号入最小堆，新就绪步骤也参与同一排序。例如依次选择乙、丙、甲且乙等甲，顺序为丙、甲、乙。

- 空选择、重复步骤、同一目标的竞争步骤、错属问题、错误工作类型和缺失前置会拒绝整份预案。缺项通过 `INVALID_ARGUMENT` 的 `Problem.location` 给出步骤号及缺少的前置或引用位置，可由用户补选或明确改用现成稿。
- 若存在等待环，迭代 DFS 沿残图的灰栈回边截出首尾重复的真实闭环，填入 `WAIT_CYCLE / Problem.waiting`。被环阻塞的尾部不入环。制作图仍由依赖服务校验，`REFERENCE_CYCLE / Problem.cycle` 只包含资产版本。
- n 步、m 条去重后的等待边、r 个输入位置。纯排序期望时间 O(r + m + n log n)，额外空间 O(n + m)，不递归。预览另读取项目图、原因头和已有步骤号，按项目元数据规模增加读时和内存，不读取长正文或解码图片。
- 执行前按计划读出快照，按确认顺序扫描并仅写变化步骤和确受影响的后继。当前实现对单计划的读入与传播按整份计划计算为 O(n + r + q)，q 为计划关联原因数，另计 SQLite 索引访问。写入条数取决于变化范围。无关成功项不会重做。

[PlanBasis](../../core/src/main/java/org/panelweft/core/PlanBasis.java) 复验目标仍为当前活动原稿。每个 Requirement 与 `Detail.effective()` 同序对应位置，选择同一资产的已有精确版或同一资产前置步骤的正式结果。生成限有单一正式分镜及可选角色、场景文本的画格。独立章版随整书保存，原始参考图不作为单独的手改目标。预览只返回 `PlanDraft`，在该服务实例中最多保留最近 128 份带会话的内容摘要。更改预案、切换会话或旧摘要已淘汰时需重新预览。已有操作则始终先查原键。

## 迁移与提交

Core 第 9 号迁移追加以下表和索引。第 8 号迁移记录候选操作的任务、尝试、资源及来源，详见[候选交接](candidate-integration.md)。早期迁移保留原校验值。

| 表 | 冻结和恢复依据 |
| --- | --- |
| update_plan | 创建操作、实际提交次序、预览时 data_rev 和计划修订。列表按提交倒序、身份升序。创建时间读原回执。 |
| plan_step | 有序步骤、确切原稿与引用修订、处理方式、状态、任务与尝试、正式结果与原操作、阻塞种类和说明。步骤身份项目内唯一。 |
| step_issue | 关联问题及预览时的问题修订，指向 issue_record。 |
| step_input | 每处位置有且只有 existing 或 predecessor。复合外键限制同计划前置。保存所选旧版的引用修订和当时现行版。 |
| step_record | 按步骤及计划修订追加变化事实。系统传播不伪造外部反馈。 |

`WriteCoordinator` 先按项目、动作、操作号和意图摘要检查重放，再独立登记操作与步骤占用。相同键和内容返回原结论，异内容返回 `OPERATION_MISMATCH`，未决只查原键。预处理读取一致快照，核对确认时的数据修订、原稿、引用位置、问题、实际输入和计划修订。排序、依赖投影和常规步骤传播在写事务外完成。开始与候选就绪反馈在写事务外核实实际使用的受管原件。生成就绪额外检查同一任务和尝试的 RETAIN 成功记录、资源可用性和候选保护。

[PlanChange](../../core/src/main/java/org/panelweft/core/PlanChange.java) 在业务事务内复验读时修订。内部快照被抢先更新时按原受理号重新计算，用户所见依据过期需明确重查。正式写入须携带原步骤身份，按 Work 匹配编辑、采纳或页面动作，核对任务和尝试、实际保存的位置和用版、主绑定、正式结果。计划、成稿、操作回执和 B 的候选关联一起提交，任一失败全部回滚。只在提交后发送 `STEP_CHANGED`，完成时携带准确结果 Ref。同键重放和已确认 SAVED 不重复通知。

## 状态、未知与重试

| 已有状态 | 允许的操作和证据 |
| --- | --- |
| WAITING | 等待每个前置的 DONE 和正式结果，已有输入可用时转 READY。任一前置受阻则沿等待边阻塞。 |
| READY | 仅显式 STARTED 转 RUNNING。生成须绑定任务与正尝试号，手改和页面须为空。打开页面只读。 |
| RUNNING | PROGRESS 只记当前尝试进度。READY_TO_ACCEPT 转 AWAITING_ACCEPTANCE。直接确认的手改和换图可提交。 |
| AWAITING_ACCEPTANCE | 仅有候选或稿件，后继继续等待。生成必须经此状态再正式采纳。 |
| BLOCKED | SELF 记录本步失败，UPSTREAM 表示仅前置受阻，UNCERTAIN 表示原尝试未决。前置恢复后重算后继。自身原因需复核，不能因另一步成功消失。 |
| DONE | 正式写入和准确 Ref 同次生效。SAVED 只核对原成功键和该步骤的结果，不能用反馈回执或候选号替代。内容无变化不计完成。 |

激活和重开时重新核实计划。原稿、问题、位置输入变动或原操作未决时，读视图将本步及后继显示为受阻，不在查询中改表。明确等待的前置恰好替代旧变更原因时，须由该前置结果的原操作证明这次预期变化。其他变化应重读并重新确认。独占重开时核对计划、正式结果、绑定和回执，若已证明本地保存中断则记录本步受阻，原键核实后才能按已确认稿件续存。无法核准的未知操作保留。

- A 在开始前重读计划，按同一步骤回报 STARTED，编辑提交保留 DraftMark。退出上下文须由用户明确确认，独立保存不带步骤。未确认输入、未决保存由编辑器继续保护。
- B 在发送前持久化意图，按计划与步骤、任务与尝试反馈。先查 STARTED 原键并重读 RUNNING 再考虑发送。生成成功且登记受管候选后才回报就绪。保存确定失败后独立回报 FAILED，复核仍有效的稿件或候选后再报 READY_TO_ACCEPT，仅重存原成果。
- B 的 reconcile 证实未决时，app 可调用 `PlanOperations.uncertain` 保护原尝试。证实原尝试仍运行才用 `resumeTracking` 恢复跟踪。两者均核对计划修订、步骤、任务和原尝试，不触发外发。
- 首版生产装配拒绝新的生成尝试。P1 的 `RetryCheck` 是 Core 内部可选装配点，默认关闭。仅复验同任务、相邻新尝试、原步确已受阻且无保留或未决成果后，才可由 B 在本地事务内只读核实原尝试已失败或取消、原输入、费用和本次确认键。测试用受控核准验证边界，真实 B 未联调，未授权任何付费调用。

## 复验

在仓库根目录使用 JDK 21。第一条执行计划专项，第二条构建完整应用，第三条在有桌面的环境运行实际 JavaFX 工作台探针。请为截图指定独立目录。Windows 改用 mvnw.cmd 及分号类路径。

```sh
./mvnw -B -ntp -pl app -am -Dtest=PlanBuilderTest,PlanOperationsTest,PlanAdoptionTest,PlanRouteTest,ExportPreflightTest -Dsurefire.failIfNoSpecifiedTests=false test
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' org.panelweft.app.PlanProbe /tmp/panelweft-d6
```

本轮增加 PlanRouteTest 与 ExportPreflightTest 各 10 项。实窗专项在 PlanProbe 的输出目录后追加 `--review`，见[本轮结果和双主题截图](d5-d6-core.md#pr-17-合并前复验)。

首次交付于 2026-12-28，macOS 27.2.1 arm64、Microsoft OpenJDK 21.0.12.1，代码提交 96417e9。22 项专项测试通过。以下为单次测量，包含本机调度与 JVM 状态影响，不作性能门禁。

| 可复现入口 | 规模与观察 |
| --- | --- |
| [PlanBuilderTest](../../core/src/test/java/org/panelweft/core/PlanBuilderTest.java) · U09、U10、S07 | 5 项，含固定种子 500 组随机 DAG 与逐轮删除首个可执行项的独立对照。60,000 步链排序 17.582 ms，60,000 节点环见证 15.662 ms，均未递归。 |
| [PlanOperationsTest](../../core/src/test/java/org/panelweft/core/PlanOperationsTest.java) · U11、U12、K16、J15 | 13 项，临时 SQLite。1,000 个分镜步骤各带一个固定输入，预览 12.638 ms，创建 42.440 ms，整份读取 8.121 ms。另验历史输入、位置错配、预案过期、幂等、重开、受阻传播、独立项及旧尝试。 |
| [PlanAdoptionTest](../../app/src/test/java/org/panelweft/app/PlanAdoptionTest.java) · U12、J15、S10 | 4 项，真实受管 PNG、SQLite、联合事务、正式版本与换图。故意让 B 关联失败，画格仍 1 版。重开后复用原候选，只新增 1 版，另行确认后乙从 1 版增至 2 版，下格未变。另验迟到、未知、候选原件失效、全格沿用的空换图被拒及原步骤失败后继续。 |

[UpdateStory](../../app/src/test/java/org/panelweft/app/UpdateStory.java) 复用 [DemoProject.seedForUpdate](../../app/src/test/java/org/panelweft/app/DemoProject.java) 的原创数据，两个分镜直接使用林遥 V1，并保留旧例的角色、原图、已停用道具和独立决定。探针暂停在预览、排序、阻塞、待采用和换图结果等位置。候选参与端、任务事实与生成图由测试夹具提供，未在应用生产装配中注册。完整 A/B 联调及 INT-S3-05 仍待验收。

工作台实窗可查看预案[浅色](d5-d6/light-preview.png)和[深色](d5-d6/dark-preview.png)、等待环[浅色](d5-d6/light-cycle.png)和[深色](d5-d6/dark-cycle.png)、完成后的两步结果[浅色](d5-d6/light-completed.png)和[深色](d5-d6/dark-completed.png)。等待环由测试探针向正式预览方法提交相互矛盾的前置关系，不写入正式计划。
