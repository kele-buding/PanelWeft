# PR #20 候选登记联合验收

2026-12-30 · 组长 / App / Core · [PR #20](https://github.com/kele-buding/PanelWeft/pull/20) · [B20-03 评审线程](https://github.com/kele-buding/PanelWeft/pull/20#discussion_r5072942879)

**本次验到一张可用候选。** 使用已保存的分镜，预览并显式确认，离线模拟派发一次，落地 PNG，准备 Core 原图，联合登记并核对回执。工作台可以核对已登记的候选。用户尚不能在工作台发起生成、审核采纳或排版。候选不会自动变成正式画格。

## 基线和提交

| 节点 | 提交 |
| --- | --- |
| 原作者 B-S3-01 评审修订 | `19892ffdf71e8a6d35e21d46be13913792d5d566` |
| 合入的 origin/main，含 #19、#21、#22、#23 | `f703384393812989dbbb44415e158785a1c4add6` |
| 普通合并，父提交顺序同上 | `f3919b903aafbc2504d5e805620e621ca2def4f3` |
| 正式装配和离线链路 | `555a831e0e852c6e508460ac5428758768c9568a` |
| 跨模块修复和验收测试 | `ad26cb81e7cb4cdd1748f200f88e87e88ace7fb8` |
| 本轮核对的基线 | `99c324dfac3654d1655ae8a41b24a629b0caccf7` |
| B20-05 受理前恢复 | `ce1f767a8d5b0ab5136fd55814483300f0f09978` |
| B20-06 准备与写入器恢复、原图核验 | `0691ef488aa93fbc0962552e57003bbcf6748b1b` |
| INT-B20-09～16 | `8fea68238ce2db4e39deeddf2a3e657bbbbad24b` |

独立 worktree 跟踪原分支 `feature/B-S3-01`。Git 自动合并 GenerationRepository，合并树相对 main 只有 B-S3-01 的 6 个增量文件。未引入 #24、#25。PR 已改投 main，等待复审。

## 装配和数据归属

- [PanelWeftApplication](../../app/src/main/java/org/panelweft/app/PanelWeftApplication.java) 的欢迎窗口和 [Desktop](../../app/src/main/java/org/panelweft/app/Desktop.java) 的每个项目窗口调用 `ProjectRuntime.production(home)`。[ProjectGeneration](../../app/src/main/java/org/panelweft/app/ProjectGeneration.java) 先提供 Generation 迁移及持有真实仓储的 CandidateParticipantImpl。ProjectRuntime 创建同一 SqliteProjectStorage、资源服务、WriteCoordinator 和 CandidateCoordinator，再用 `connect(Services)` 回注 CandidateService、命令查询、准备服务、原输入核验和受限的 ProjectTransactions。
- 项目独占打开、迁移、会话绑定、Core 校验和恢复完成后才 resume。[LocalGeneration](../../generation/src/main/java/org/panelweft/generation/LocalGeneration.java) 按会话持有预览、连接、派发、响应和候选工作流。唯一配置是只读离线模拟端点。真实服务配置和外发均不可用。切项目和手工恢复检查在途工作及未落地响应。取消调用方的等待不会解除保护。重开不自动派发。
- B 拥有六张 `gen_*` 表、发送及费用证据、冻结来源和项目目录下的 `.generation-responses`。Core 拥有原图、准备、占用、操作索引、回执和版本。App 负责协调和交付，生产代码不写业务表。采用锁、正式版本关联和主动清理继续拒绝。
- Core 仍为 V9。Generation V1 的 checksum 未变，追加 V2 的 `gen_candidate.preparation_session`。旧项目走现有独占迁移和备份。Core 独占恢复会释放旧会话已解锁的准备。只有 V2 能证明尚未分配登记号且所属会话已过期的候选，才可显式 `recoverPreparation`，重新验原件并领取新准备。候选号和资源保持不变。已有登记号先查原键，只有显式独占核对才能判定是否允许原请求继续。V1 缺少准备会话的历史行不会被当成本会话准备。

## 一个 RETAIN 如何提交

1. B 通过 ContextDraftService 读取精确分镜和选定文字。SubmissionService 用确认号去重，在写事务内核对执行位。TaskCoordinator 和 SendIntentCoordinator 先记发送意图、尝试和预分配候选，再在事务外调用 MockImageProvider。ResponseLandingService 核实当前成功调用、落稳响应字节，交 ResourceService.prepare，保存 `RETAIN_PENDING` 及两种身份。确认号和 RETAIN 操作号用途不同。
2. CandidateWorkflow 在调用 Core 前持久化唯一的 `retain_operation_id`。[CandidateTransactions.previous](../../core/src/main/java/org/panelweft/core/CandidateTransactions.java) 优先重放同键同输入，异参拒绝。新受理短事务锁定该准备，记录 UNKNOWN 和 PENDING 占用，事务外预检原图。
3. [WriteCoordinator.apply](../../core/src/main/java/org/panelweft/core/WriteCoordinator.java) 经项目写入器发起业务事务。[CandidateCoordinator](../../app/src/main/java/org/panelweft/app/CandidateCoordinator.java) 先同步调用真实 `attach`，核对任务、当前尝试、取消、候选、序号、准备、资源、操作号、来源和当前成功调用。B 在调用者事务内改三行。随后 Core `occupy` 建立候选占用，OperationRepository.commit 写回执、对象、准备消费及终态。persistence 的 Sql.transaction 只在整笔成功时提交，提交后才发事件。参与端不开第二个连接、不等待异步结果。
4. 新登记成功返回只读复核 B 与回执。V2 不会用独立写入补出缺失的成功。V1 历史登记仅在原键、回执对象、完整摘要和 B 证据都吻合时走兼容核对。查空、查询失败、未知和身份冲突保留原号。已受理而不能写定失败时保留锁，直到独占恢复有证据确认回滚。
5. 确认回滚后 Core 用独立短事务登记 FAILED、解锁准备。B 核原请求及原诊断，另行收尾并仅释放本会话的准备。释放不明时返回 UNKNOWN，允许按原号再核实。取消已确认时保留 CANCELLED。工作台 PendingPanel 通过 ReceiptDelivery 查原键，在 B 结果已落实后才显示可确认状态。用户点击后才 acknowledge，确认失败只重试交付。

## B20-03 的故障证据

[CandidateIntegrationTest](../../app/src/test/java/org/panelweft/app/CandidateIntegrationTest.java) 使用临时项目和正式服务。ObservedModule 只转发真实调用、读取同一事务的快照并设置并发屏障，不预设返回值。测试专用连接在此例只安装和移除故障触发器。业务提交始终由原项目写入器负责。

`int03CoreFaultAfterRealAttachRollsBackBeforeSeparateFailureCleanup` 在 `resource_hold` 的 **AFTER INSERT** 注入 `RAISE(ABORT)`。触发条件要求 NEW 是该候选和资源的 CANDIDATE 占用，且当前事务已可读 B 的登记时间、AVAILABLE、CLOSED/READY、SUCCEEDED 和可用数 1。若 B 尚未执行，触发器不会触发。测试同时断言参与端返回后的三行快照及故障码。

| 观察时刻 | 候选 | 尝试和任务 | Core 占用、准备和回执 |
| --- | --- | --- | --- |
| 登记前 | RETAIN_PENDING，有原号 | DELIVERING/READY，RUNNING，占位 | HELD，无正式占用 |
| attach 返回，事务尚未提交 | AVAILABLE，有登记时间 | CLOSED/READY，SUCCEEDED，可用 1 | 受理锁仍在，随后插入占用触发故障 |
| 业务回滚、Core 已记失败，B 尚未收尾 | 与登记前整行相同 | 尝试和任务整行还原，仍占位 | HELD 已解锁，无正式或在途占用，无成功回执，原键 FAILED |
| B 按原号完成失败收尾 | RETAIN_FAILED | CLOSED/UNRECOVERABLE，FAILED，可用 0，释放执行位 | RELEASED，原失败诊断不变，原件可读 |

所有阶段保留远端 SUCCEEDED 事实。另在 Core 记 FAILED 时再阻断一次，证实这时只能报告 UNKNOWN，准备仍由 PENDING 保护。撤掉故障后关闭运行时并重新独占打开，先由 Core 确认原事务未提交，再按原号完成 B 失败收尾。

## B20-05 和 B20-06 的恢复入口

**在原项目点工作台的“核对操作”。** 当前会话与关闭后独占重开均使用 [ProjectRuntime.reconcile](../../app/src/main/java/org/panelweft/app/ProjectRuntime.java)。若准备结果未送达且仍属本会话，关闭项目、独占重开再核对。核对完成后，检查候选结果再点“我已核对”。交付确认失败只重试确认。打开项目、刷新清单、普通 `receipt` 和 `reconcileRetained` 不会重新发起登记。

在 `99c324d` 分别阻断 Core 插入 operation、B 把 PREPARING 改为 RETAIN_PENDING。撤掉故障，原会话及重开后的核对都仍然占位，下一次独立确认均报 RESOURCE_BUSY。前者已有 B 操作号，但 Core 的查空和未决同为 UNKNOWN。后者没有准备号，原逻辑对 PREPARING 永远返回 UNKNOWN。Core 在重开时释放旧准备，无法代替 B 关闭尝试。实窗也复现了清单为空时漏掉这两条路径。[基线摘要与本轮测试记录](b20-integration/recovery-verification.txt)。

### 核对顺序和证据

1. 仅显式核对才进入协调器，Core 清单为空也检查 B。项目独占锁和切换保护一直持有。Generation 有在途调用、Core 尚有提交或输出未停稳时拒绝恢复。取消等待不会撤销真正的执行者，也不会跳过完成计数。写入器失联时保留内存响应，重连后先确认对应行已落盘。EXPECTED 或 DOWNLOADING 不能放弃原响应，未交接前仍拒绝关闭。
2. 刷新数据库连接，执行完整性校验、Core 已受理操作恢复、解锁和旧会话清理。[ProjectGeneration](../../app/src/main/java/org/panelweft/app/ProjectGeneration.java) 在同一个受保护的短写事务内联查 B 候选、原任务当前尝试、已发送成功证据和 [Core 核验结果](../../core/src/main/java/org/panelweft/core/CandidateTransactions.java)。只处理本项目当前单图 DELIVERING。任何读失败、冲突、身份无法证明都保留现场。Generation 不读取 Core 私表。
3. 解除 Core 写入暂停后才做本地文件校验、准备和正式登记。Generation 和项目切换继续暂停到整个恢复链结束。受理时 Core 再核原键与摘要，锁定确切准备。联合事务内参与端复核当前行、来源和 Core 实际原图摘要，防止预检和 Core 读取之间换图。普通回执核对路径仍须确认原请求摘要和终态，只有 B 已落实结果才允许交付。

| 持久化证据 | 核对动作和执行位 |
| --- | --- |
| 原号已有受理记录 | 只按原号核对。业务与成功回执原子提交。已受理但终态不明时保持保护，只有 Core 独占验证后才能结清明确回滚。 |
| 有号、无受理、同会话 | 复查候选、任务、尝试、准备号、资源号、原摘要、所有者、HELD 未锁，排除竞争操作和候选占用。以原 OperationId 和原 Incoming 继续。再次受理失败仍保留原号与占用。 |
| 有号、无受理、旧会话 | 另核原准备归属，必须已 RELEASED、未锁且无竞争结果。原凭据不可跨会话消费。Core 短事务在原键记录 FAILED/PERSISTENCE_ERROR 及请求定位，无成功 receipt。B 核实后另行收尾为 RETAIN_FAILED、CLOSED/UNRECOVERABLE 和 FAILED。中途再断可继续核对同一键。 |
| PREPARING、本会话 | TEMP_READY 领取时写入既有 preparation_session 并递增 revision。已送达的准确准备结果可在 B 写回失败后再次落库。未送达或 UNKNOWN 时不重复准备。成功和失败回调均按项目、会话、任务、尝试、候选号、状态及领取修订号条件更新。 |
| PREPARING、旧会话或升级前无标记 | 核实无登记号、无已绑定准备或资源、无冲突操作和候选占用、无同摘要旧准备残留锁，且原成功证据完整。仅退回这一行到 TEMP_READY。重新验候选专属文件名、受限路径、长度上限、实际大小和 SHA-256，按原文件在事务外本地准备。Core 可复用同字节的 ResourceId，每次准备有独立 PreparationId。绝不按同图猜领凭据。 |
| 未分配登记号的 TEMP_READY 或 RETAIN_PENDING | 可继续本地准备或使用已核实的本会话准备。首次登记才分配操作号。原件缺失、损坏、错路径或摘要不符时关闭本地交付并释放执行位，保留 UNREADABLE、调用及来源。暂时性准备失败仍能从 TEMP_READY 再核对。 |

整个过程没有派发、模型重试、额外扣费或按时间推断失败。未决的远端调用不在此流程内。对于缺少 V2 归属标记又无 Core 受理证据的历史已编号候选，保留 UNKNOWN，不能凭空认领旧准备。

### B20-07 迁移顺序

本轮无新增迁移，冻结公共接口未改。Core 停在 V9，Generation 使用以下两条既有迁移，测试固定并比对完整 checksum。

| 版本 | 定义 | SHA-256 |
| --- | --- | --- |
| V1 | Generation 基础表 | `d861771ba01fd6a2b11dfcdf3532b6022deb8698d96497bccf3bd2c5199c07c9` |
| V2 | gen_candidate 新增 preparation_session | `fae4146aec3d43bd34ee2cbf7cc9f3194b33360d73fdc407fd9e536435e992c5` |

正式 main@f703384 创建的项目可尚无 Generation 表，独占打开时按序安装。已有 V1 的项目先备份再升级，V2 重开不重放。核对远端 12 个分支头，除当前分支外仅 [PR #24](https://github.com/kele-buding/PanelWeft/pull/24) 的 `a7b0944` 使用冲突的 Generation V2/V3。待 #20 合入后，#24 应基于最新 main 保留上述脚本并追加 **V3 创建 gen_remote_image、V4 增加 fetch_claim**。如果届时主线还有新迁移，顺延到其后。#24 临时测试库曾执行不同的 V2，必须拒绝同号异校验值。保留旧库另建测试副本，需保留数据时另做显式转换。禁止改写已应用版本记录或跳过 checksum。本次未引入或修改 #24 实现。

## INT-B20 验收矩阵

每例从独立临时项目和真实 SQLite 起步。主链使用 CandidateIntegrationTest，独立 JVM 见 [GenerationRestartTest](../../app/src/test/java/org/panelweft/app/GenerationRestartTest.java)，迁移见 [GenerationMigrationTest](../../app/src/test/java/org/panelweft/app/GenerationMigrationTest.java)。另有 [ResponseLandingTest](../../generation/src/test/java/org/panelweft/generation/candidate/ResponseLandingTest.java) 的 5 项受控回调测试，替身仅控制该模块测试中的准备结果。

| 编号 | 项数 | 前置与断言 |
| --- | ---: | --- |
| 01 | 1 | 准备单图后登记两次。响应、B 暂存及 Core 原件逐字节相同，准备已消费，候选、调用、资源、占用、成功回执各一份，尝试关闭，执行位空闲。 |
| 02 | 7 | 先成功登记另一任务，再构造错误任务、候选、同图异准备、另一资源及准备、已关闭尝试、已取消任务、错误候选状态。逐案证明到达真实参与端，拒绝后两任务不变，没有额外占用和成功回执。错误请求的失败也不能收尾正确候选。 |
| 03 | 1 | 在真实 B 三行变更后阻断 Core 占用。按上表分阶段断言。 |
| 04 | 1 | 同键原输入返回完全相同的 Receipt，换候选返回 OPERATION_MISMATCH。三行快照和参与端调用次数不变。 |
| 05 | 1 | 在提交前放弃等待，允许提交完成，调用方收不到响应。用 pending、receipt、reconcileRetained 核实原号。阻断首次确认再重试，只应用一次。 |
| 06 | 4 | 覆盖本地准备失败、准备已完成尚未分配操作号、受理后终态未知，以及独立 JVM 升级旧项目并丢弃成功返回值。重开查询原键，未决有据才收尾，成功仍可读，切项目拒绝旧会话，没有新增推理。 |
| 07 | 3 | 确定失败、释放失败、受理前拒绝。已确认失败不循环重放，释放未确认不开放交付，故障解除可核实，下一独立任务可成功。受理前拒绝查空保留原号及准备。 |
| 08 | 3 | 在真实写入器中用 CompletableFuture 屏障控制登记与取消先后，覆盖登记期间核对、同候选并发、同号确认、迟到响应、手工刷新及关闭。验证唯一结果。取消使用 B 仓储的条件状态迁移，未模拟远端取消服务。 |
| 09 | 2 | 受理故障持续时不放行，解除后同号同参成功。跨会话失败记录和 B 收尾分别再次中断，恢复后仅一次失败终态。 |
| 10 | 2 | 在受理前和 attach 后分别设屏障，重复登记、恢复、放弃 Core 等待都不能提前释放准备或关闭执行位。 |
| 11 | 1 | 独立 JVM 写号后、受理前退出。重开核对，原号明确失败，旧准备释放，成功完成另一项独立生成。 |
| 12 | 1 | 独立 JVM 在 PREPARING 后、Core 调用前退出。重开时无准备和资源，按原响应完成一次登记。 |
| 13 | 1 | 独立 JVM 在 Core 成功后、B 收到凭据前退出。释放一份旧准备，消费一份新准备，复用同一资源。 |
| 14 | 2 | ABORT 阻断结果写回，重复核对仍只有一份准备。ROLLBACK 使 JDBC 无法确认写入，重连后核实已保存的响应再续作。 |
| 15 | 12 | App 七项覆盖重复与并发核对、取消等待、切项目、原件缺失、截短、同长篡改、错候选路径及核实后换图。Generation 五项覆盖未决结果保护、同会话新修订和新会话下迟到成功与失败。 |
| 16 | 3 | V1 升级和 V2 重开各验证两次，比较历史、备份、原件、调用、操作号、占用、外键与完整性。同版本异 checksum 拒开且不改历史。 |

## 本轮回归和运行

在 macOS arm64、JDK 21.0.12.1 和 Maven 3.9.11 下复验 `8fea682`，均为独立临时项目和本地模拟。新增 24 项，保留原有 629 项。各次失败、错误、跳过均为 0。[命令、基线现场和分组计数](b20-integration/recovery-verification.txt)。

| 命令 | 实测结果 |
| --- | --- |
| `./mvnw -B -ntp -pl generation -am test` | 136 项，Generation 76 |
| `./mvnw -B -ntp -pl app -am test` | 653 项，App 231 |
| `./mvnw -B -ntp -pl app -am test -Dtest=CandidateIntegrationTest,GenerationRestartTest,GenerationMigrationTest,ResponseLandingTest -Dsurefire.failIfNoSpecifiedTests=false` | 连续三轮，每轮 33 + 4 + 3 + 20 = 60 项 |
| `./mvnw -B -ntp clean verify` | 653 项，core-api 12、persistence 12、test-support 25、Core 77、ui-common 11、asset-editor 209、Generation 76、App 231 |

FrozenContractTest、ModuleBoundaryTest、GenerationPersistenceTest、ResourceOperationsTest、CandidateCoordinatorTest 均通过。正式 JAR smoke 通过，运行库未混入测试依赖，core-api 的 jdeps 结果为 java.base。独立 JVM 的三种退出是真实子进程在服务边界主动终止。没有在解码、文件发布、SQLite 刷盘的每个指令位置断电，也没有模拟磁盘物理损毁。

### 本轮 JavaFX 实窗

在单独的应用目录和四个临时项目中运行正式包。对“受理前中断”和“准备写回中断”分别做同会话、独占重开核对。四组均在核对前拒绝下一项生成，核对期间模拟调用始终只有一次。验证[故障持续时的提示](b20-integration/light-accept-current-retry.png)、[旧准备失效后的失败交付](b20-integration/dark-accept-reopen-recovered.png)及[重开后重新准备并登记](b20-integration/light-prepare-reopen-recovered.png)。重复点击、确认交付、关闭、重开均不改变原结果。另行确认下一项后每库两次模拟调用，开放尝试与 HELD 准备均为 0，原件摘要、外键、完整性均通过。另测 V1 升级后首次确认失败和显式重试。实窗探针不计入 Maven 数量。

## 上轮回归和运行（99c324d）

JDK 21.0.12.1，macOS arm64，使用本机 Maven Wrapper 的 3.9.11 缓存。日志摘要见[验收记录](b20-integration/verification.txt)。

| 命令 | 测试结果 |
| --- | --- |
| `./mvnw -B -ntp -pl generation -am test` | 131 项通过，Generation 71 |
| `./mvnw -B -ntp -pl app -am test` | 629 项通过，App 212 |
| `./mvnw -B -ntp -pl app -am test -Dtest=CandidateIntegrationTest,GenerationRestartTest -Dsurefire.failIfNoSpecifiedTests=false` | 另行连续 3 轮，每轮 21 项通过 |
| `./mvnw -B -ntp clean verify` | 629 项，失败、错误、跳过均为 0。core-api 12、persistence 12、test-support 25、Core 77、ui-common 11、asset-editor 209、Generation 71、App 212 |

已核 FrozenContractTest、ModuleBoundaryTest、CandidateCoordinatorTest、ResourceOperationsTest、PlanAdoptionTest、CandidateWorkflowTest 和 ResponseLandingTest。运行库无 JUnit、Surefire 或 test-support，core-api 的 jdeps 结果为 java.base。首轮沙箱内缩略图原生加载失败，改在主机环境执行。追加 V2 后，原迁移测试的单版本预期和模拟失败版本号同步改为完整 V1/V2 序列及失败 V3，保留绑定及回滚断言。

### 正式 JAR 和实窗

在隔离的应用目录、临时目录和项目副本中启动 `java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke`，退出码 0。LifecycleProbe、WorkbenchProbe、EditorWorkbenchProbe、DependencyFinishProbe 和 EditorImportProbe 全部退出 0。核实创建、打开、两窗口隔离、资产库、编辑和导入、草稿与关闭保护、依赖图直接及间接路径、变更复核从 6 到 5、一次确认建计划及重用。受可用显示高度限制，未做原生 1440×900。

10 份独立 Generation V1 副本均升级至 V2，SQLite 完整性和外键检查通过。另用临时 JavaFX 探针验证 [待交付登记](b20-integration/light-retained.png) 和 [首次确认失败后的重试](b20-integration/dark-retry.png)。在临时副本上阻断 delivered 更新，确认按钮变为“重试确认”。撤故障后重试、重开，未交付列表清空。原号 `f6c3f024-ca62-4a4a-bbdb-dcc6e535f09b` 仍为 OK，调用、候选及占用各一份，6 个资源与响应文件字节相同。[升级前后逐项记录](b20-integration/retain-check.txt)。实窗及副本检查独立于 Maven 测试计数。

## 交接边界

- 组长已接入项目级迁移、真实参与端、模拟单图业务服务、任务状态与本地登记核对。生成工作区应通过当前会话申请预览和确认，使用同一确认号，连接 GENERATE、TASK、CANDIDATE 的路由、离开保护及失效刷新。后续接入计划 STARTED/READY_TO_ACCEPT，采纳须补 lock/link、双重过期与用户确认，换图另行确认。章节归因字段仍未随 B 输入快照保存。
- 本轮只处理已确认成功响应后的本地准备和登记中断。对于模型调用未决、发送中断和费用核对，仍需 B 的完整任务恢复及离开流程。本次未接入主动取消、重试生成、排版和成品导出。
- 百炼适配器需单独复审后接入。接入前完成配置与凭据边界、能力探测、地域与接收端核对、单图响应和下载限制、超时及计费未知处理。真实调用和费用需另行授权。本轮没有真实凭据、模型请求或用户项目破坏性测试。未执行 Windows 桌面、原生 1440×900、三平台打包或完整三方成品链。
