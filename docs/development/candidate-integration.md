# INT-S3-02 · 候选登记、采纳及原件保护

依据[冻结契约 §6](../design/public-interface-contract-v1.0.md#6-生成与联合操作)、[组长详细设计 §4](../detailed-design/core/detailed-design.md)和[首版任务书](development-acceptance-plan.md#int-s3-02)，覆盖 C11、C12、B07、B08、B13 与 PI-25～27。[PR #20 真实联合验收](b20-integration.md)已覆盖登记、回滚、重放、重启和交付。B 的采纳参与方法与用户审核界面仍待接入。INT-S3-05 保持待验。

## 责任与接入顺序

以下保留初次组合测试基线。当时核对了 B 的 [5abedf7](https://github.com/kele-buding/PanelWeft/tree/5abedf74d72a9dd7f86219f1e66ff804434fc1ef/generation)。该提交以 f479f70 为共同祖先。B 已有六张 gen_* 表及 GenerationRepository，能按候选号或任务、尝试、序号读取预登记行。ContextDraftService 可以预览精确分镜及选中文字，TaskCoordinator 配合 SendIntentCoordinator 先登记意图和 EXPECTED 候选，再经 ImageProviderAdapter 派发。MockImageProvider 的图片只返回到内存。查到 EXPECTED 时还没有可读的正式候选。

| 环节 | 本轮交付 | B 还需实现或核对 |
| --- | --- | --- |
| 装配 | app 的 [GenerationModule](../../app/src/main/java/org/panelweft/app/GenerationModule.java) 和 ProjectRuntime.assemble | 提供迁移、自有仓储、CandidateParticipant、GenerationPort 和页面。TaskCoordinator.status(Session, TaskId) 尚不能单独承担整个 GenerationPort |
| 登记 | PI-05 准备、CANDIDATE 占用、原键回执 | 完整响应落地，核对来源、可用性、序号、取消和任务所属。attach 在当前事务移交准备并更新 B 自有行，只有整笔成功才报告可用 |
| 采纳 | 过期/重名核对、原稿与版本写入、原件交接、影响问题及计划结果 | lock 核实持久候选属于当前项目、任务、尝试及资源，逐字段比对 CandidateView、修订和真实 GenerationSource。link 用唯一正式 Ref 登记 ADOPTED，拒绝重复关联 |
| 未决与重开 | pending 持久定位任务、候选、资源与原操作，receipt 查询原结论 | 按持久化调用依据实现 status、reconcile、quiesce、resume，确认未知结果不能自动重发。核实后再向 UI 交付并 acknowledge |
| 清理 | 首版 CLEAN 只核对历史原键，新请求 FAILED / STATE_CONFLICT，无占用变化 | “不采用”仅登记审核事实。无需接入 markCleaned，禁止主动删除、隔离、再取回 |

B 不依赖 app 或 core。组长已在 app 通过 [ProjectGeneration](../../app/src/main/java/org/panelweft/app/ProjectGeneration.java) 实现 GenerationModule。migrations() 返回 GenerationSchema.migrations()，participant() 先按仓储构造参与端，connect(services) 通过 new ProjectTxSupport(services.transactions()) 接入当前项目事务并取得候选服务。生产装配无测试替身，缺参与端时仍能查历史原键，拒绝新登记和采纳。普通页面不会收到仓储或事务执行器。

[可执行的离线接入示例](combination/BCompatibilityTest.java)演示了从 B 已有任务入口接到 Core 的路径。PR #20 正式接线及验证见 [b20-integration](b20-integration.md)。下例的采用段仍属后续交接。下列调用在上一步明确成功后才进行，每阶段使用独立的操作号。

```java
Incoming item = new Incoming(source.task(), source.attempt(), 1, source.candidate(),
        prepared.image().id(), prepared.preparation());
var retained = services.candidates().retain(retainWrite, item);
// 登记成功后，从 B 的持久化仓储重新读取 CandidateView。用户选择采用后再执行以下代码。
var original = view.source();
var selection = new Adoption(view, name, original.originalFrame(),
        original.inputs().stream().map(Link::input).toList(), sourceNote, changeNote);
var adoption = services.candidates().adopt(adoptWrite, selection);
```

对 CHECK，B 展示全部 differences 和 matches。继续前用新 Write.id 和原 Evidence，仅将 observedInputs 与 expectedFrame 改为该次展示的现行 Ref。必须原样保留 selected、名称、备注及 step。若需要改名或更换候选，重新构造首次意图并核对。归档后页面继续引用原画格，换图另走 PI-30 的 replaceSlots 并按格位确认。

## 持久化与失败边界

1. Core 8 仅追加 operation.candidate_id、candidate_attempt、索引和 generation_archive。任务号沿用 subject_id，首版每任务每次尝试仅容许一个在途或已成功登记的结果。generation_archive 仅保存已归档版本的不可变来源。恢复另存复制来源，校验与原始制作引用逐项一致。候选业务状态、任务和账单仍归 B。
2. [CandidateTransactions](../../core/src/main/java/org/panelweft/core/CandidateTransactions.java) 在后台编码来源并计算不可变摘要，完整摘要另含观察值及确认依据。受理短事务先经 previous 查历史键。异内容拒绝，UNKNOWN 保留原占用，重放不重复执行。只有新意图受理提交后才能预检原图和计算依赖投影。已有候选在预检及确认期间一直受保护。
3. [CandidateCoordinator](../../app/src/main/java/org/panelweft/app/CandidateCoordinator.java) 对 RETAIN 调用 attach → occupy，只消费当前准备。ADOPT 调用 lock → register，在同一 SQLite 写事务复验实际输入、目标及确认依据，写正式 FRAME、原始引用与来源，从候选交接资源，更新影响、计划及回执，再调用 link。B 参与方法必须同步使用当前事务，不能嵌套开启写入或进行文件、网络操作。任一拒绝令整笔回滚，已确定的失败另按原键持久化。仅提交成功后发布 CANDIDATE_CHANGED 和相应版本、计划、问题事件。
4. 重开先核实资源保护、生成快照、版本和回执的对应关系。重开校验还要求画格首版无原稿，追加时原稿归属同一资产、版号严格较早，恢复版的快照和资源必须与恢复来源相同。仅在独占验证后，候选本地事务确实未提交时，将已知格式的在途操作结为 PERSISTENCE_ERROR，恢复原保护。核实不了的旧清理记录保持原状，存在资源隔离残留时拒绝开放写入。此判断从不推导云端生成成败或费用。

## 离线验证记录

| 样例 | 实际断言 |
| --- | --- |
| [CandidateCoordinatorTest](../../app/src/test/java/org/panelweft/app/CandidateCoordinatorTest.java) | 两次、三次独立候选只采纳第二张。核对共享原件、正式数、回执、关联、五或六次相关事件及原键重放。输入、画格或二者过期，重名与二次变化，伪造 token、任务、修订，图片缺失及恢复。模拟丢应答和确认失败后在新 runtime 按原键恢复 |
| 同套 SQLite 故障注入 | attach / link 拒绝、占用转交、生成快照插入、候选关联中断，回滚后无孤版或错关联。未决占用无法换号绕过，重开不启动任务 |
| [CandidateRecoveryTest](../../core/src/test/java/org/panelweft/core/CandidateRecoveryTest.java) 和 [LegacyUpgradeTest](../../core/src/test/java/org/panelweft/core/LegacyUpgradeTest.java) | 构造历史 CLEAN 记录检验原键、异内容和未决保护。真实 V7 项目导入与手修两版，升级到 V9 后重复打开，核对旧原件字节、版号、回执、待交付及重放 |
| [GenerationModuleTest](../../app/src/test/java/org/panelweft/app/GenerationModuleTest.java) 和 [PlanAdoptionTest](../../app/src/test/java/org/panelweft/app/PlanAdoptionTest.java) | 事务端口与生命周期隔离，忙碌保留旧项目，拒绝跨会话写入。计划内采纳须核对任务、尝试、前置与目标，失败回滚，正式采用后才可换图 |

K08、K13、K18、K20、J13、J14、S04、S08、S19 已有上述独立证据。B 真实调用/候选状态的联合计数、取消及延迟响应、真实双平台故障和端到端界面仍须三方复验。单项测试通过不代表系统用例整项签收。

### B 分支单独复验

从包含本文的提交创建临时目录，只将 B 的 generation 模块放入该副本，不改变本仓库分支。使用 JDK 21 运行以下命令。

```sh
dir=$(mktemp -d)
git archive HEAD | tar -x -C "$dir"
git archive 5abedf74d72a9dd7f86219f1e66ff804434fc1ef generation | tar -x -C "$dir"
cd "$dir"
cp docs/development/combination/BCompatibilityTest.java app/src/test/java/org/panelweft/app/
./mvnw -B -ntp -pl app -am test -Dsurefire.failIfNoSpecifiedTests=false \
  -DargLine=-Djava.awt.headless=true \
  -Dtest=BCompatibilityTest,LegacyUpgradeTest,PlanAdoptionTest,CandidateRecoveryTest,CandidateCoordinatorTest,GenerationModuleTest,GenerationPersistenceTest,ProviderBoundaryTest,PreviewSubmissionTest,GenerationContractTest
```

2026-12-28 在本机 JDK 21 下，11:40 的开发中源树副本与 5abedf7 组合后，执行 ./mvnw -B -ntp clean verify，266 项通过。随后同步候选防御检查与计划测试，11:43 按上述命令定向复验，Core 3 项、B 27 项、app 18 项共 48 项通过。两轮的失败、错误和跳过均为 0。临时组合计数含额外接入探针，正式分支按独立构建计数。

代码提交 96417e9 再以相同步骤建立独立副本，最后一条改为完整的 `./mvnw -B -ntp clean verify`。281 项全部通过，含 B 的 27 项及 app 的 117 项，耗时 22.427 秒。正式分支基线 256 项中 generation 已有 3 项，故新增的组合覆盖为 24 项 B 测试和 1 项 app 探针。

#17 合并前以 `aff113c` 和同一 B 提交 `5abedf7` 重建独立副本。JDK 21、`./mvnw -o -B -ntp clean verify` 用时 27.563 秒，301 项通过，失败、错误、跳过均为 0。含独立构建 276 项、额外 24 项 B 测试及 1 项组合探针，不重复累计。

B 的 MockImageProvider 收到一次调用，双击确认复用同任务。探针把该次真实返回的 PNG 和任务、尝试、候选、输入转给测试交接端，再完成正式 Core 登记、采纳、原键重放及重开。B 自有候选仍为 EXPECTED，任务 available 仍为 0，未向 B 写假成功。该额外探针不计入常规 Maven 总数，未合并 B 分支。

## 百炼接入准备与阻塞

| 项目 | 接入要求 |
| --- | --- |
| 服务与模型 | 优先 wan2.7-image，另列 wan2.7-image-pro、qwen-image-3.0-pro。拟用百炼通用 API Key，同地域核对模型、业务空间、接收地址、授权与计费。一次只发送经确认的文字及单图参数，不自动附图。参数可用性和账号配额须按实际地域复验。[百炼图像生成与编辑](https://help.aliyun.com/zh/model-studio/image-model/) |
| 凭据 | Token Plan 凭据的使用场景受限，自定义应用不采用此凭据。[Token Plan 使用限制](https://help.aliyun.com/zh/model-studio/token-plan-faq) NativeCredentialStore 按 Endpoint.id、规范 HTTPS 主机、端口和路径绑定，拒绝含用户信息、查询串或片段的服务地址。通过 B 的 CredentialGuard 短借，回调退出清零，不在回调内等网络。禁止复制到项目、日志、异常、URL 或配置 |
| 配置缺口 | 核对时 OutputPlatform.settings / configure 返回 PROVIDER_UNAVAILABLE。NativeCredentialStore 可桥接系统凭据，单独换钥尚不能推进 ServiceSetting.revision。启用真实端前须有按端点及原修订保存的非敏感配置、启停与换钥失效联动、重新测试、费用提示和明确授权。不得以测试设置代替 |
| 下载 | 同步响应可能包含临时图片 URL。官方目前标注有效期 24 小时，域名可能变化。[图片下载与保存](https://help.aliyun.com/zh/model-studio/image-model/) B 在发送前预登记候选。收到响应先持久化调用与生成结果，在 SQLite 写事务外限时、限大小下载到受管临时位置，校验来源和重定向，下载时不转发模型鉴权。签名链接不得写入日志或作品元数据。按完整字节校验后走 prepare 与 retain |
| 失败语义 | 外发结果未知保留原任务及意图。生成成功但取图失败时保留已有调用与可能费用，记录交付失败，不计可用候选，不重新发起付费生成。字节已完整时仅恢复本地准备或归档。P0 不开启外链自动重取。若需要轮询、长期持有签名 URL 或外链恢复，先按任务书复核范围 |
| 验收门槛 | 先由组长与 B 核准地域、授权窗口、素材许可、可用模型、次数和费用上限、调用与下载域名、用量缺失时的提示，再做 T16。实际账号、网络、系统凭据、付费调用和费用均未验证。本轮未读取任何真实密钥、未向供应商发出生成请求 |
