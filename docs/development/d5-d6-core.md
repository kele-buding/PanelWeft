# D5～D6 核心实现与独立验证

2026-12-28 · [任务书](development-acceptance-plan.md#core-s3-01) · [模块交接与缺口](module-integration-status.md) · [候选协调](candidate-integration.md) · [更新计划](update-plan.md) · [版本对照](version-comparison.md)

## 基线和实际范围

集成前的远端 main 为 `d527ce7`。#12 的树与 `f479f70` 相同，含持久化和操作回执修复。#13、#14、#15 实际分别合到 CORE-S1、CORE-S2、C15，与 main 共同祖先均为 `f479f70`。合并点 `05990d6`、`2ad779e`、`fca0f96` 的树分别与 `3c62227`、`dc1c511`、`451d3ef` 相同。

[集成 PR #16](https://github.com/kele-buding/PanelWeft/pull/16) 的 `97ed16e` 从远端 main 合入完整 C15 分支，保留两个父提交。对完整候选无文件差异，对当时的 main 为 145 文件，增加 16,021 行、删除 464 行。核对了持久化、操作回执、资源、结构与草稿、依赖与影响、页版冻结与输出、图谱、双主题、字体及许可、组件、文档和测试。未携入第三阶段开发或组员待审代码。基线验证 193 项全过，[Ubuntu 与 Windows CI](https://github.com/kele-buding/PanelWeft/actions/runs/52216989433) 通过。

#16 已保留历史合入 main 的 `25a8e7d`。与 [#17](https://github.com/kele-buding/PanelWeft/pull/17) 的共同祖先是 `97ed16e`，两者的文件树同为 `7fd763c`。修订前 `e29b972` 对 main 的两点和三点差异均为 109 个文件，增加 7,624 行、删除 161 行，无需补合并。下表记录首次交付，最新结果见[合并前复验](#pr-17-合并前复验)。

| 提交和任务 | 独立结果 | 仍需验证 |
| --- | --- | --- |
| 4a236b0 · CORE-S3-01 | 两次核实、内容断点、整批冻结、占用交还和输出授权取消 | 双端真机与 B 逐文件发布 |
| 0a154d2 · INT-S3-02、CORE-S3-03 | 项目重开扫描，候选协调、V8/V9、计划及写入钩子，迁移和负例 | B 的实际事务参与、任务状态和未决恢复 |
| ec29fd0 · CORE-S4-06、UI-03 | 历史及比较组件、虚拟化长文、受控图片和缓存 | A/B 详情入口及 INT-S3-05 |
| 96417e9 · CORE-S3-03、INT-S3-04、UI-01～04 | 五个核心视图、逐因预案、计划与图谱往返、换图、路由和探针 | 三方工作台、实机及跨进程复验 |

## PR #17 合并前复验

2026-12-28，代码 `aff113c`，macOS 27.2.1 arm64，Microsoft OpenJDK 21.0.12.1，Maven Wrapper 3.9.11。15 个相关测试类共 124 项通过。完整 `./mvnw -B -ntp clean verify` 用时 24.239 秒，原 256 项和新增 20 项全部通过，失败、错误、跳过均为 0。app 为 136 项，其他七个模块的测试数未变。专项包含在全量内。

| 修订 | 证据 |
| --- | --- |
| P2-01 计划交接 | [PlanRouteTest](../../app/src/test/java/org/panelweft/app/PlanRouteTest.java) 10 项。真实 SQLite 复核非首位 SOURCE、明确选择旧版或新版、同资产错版、另一分镜、错属与过期步骤、前置未完成和正式完成重开、草稿基准、任务尝试及独立入口。任务查询由测试替身回答。实窗探针额外验证错误分镜到达生成提供方前即被拦截，原标签仍可操作。 |
| P2-02 导出预检 | [ExportPreflightTest](../../app/src/test/java/org/panelweft/app/ExportPreflightTest.java) 10 项。受控异步队列覆盖迟到、切换、释放重试和二次读取失败。临时库实测改页、换格、页序、依赖更正、复核、缺图和资源占用。页序反转后能定位第 2 页上格，核实后 EXPORT 占用为 0。 |
| P3-01 逐因路径 | [PlanProbe](../../app/src/test/java/org/panelweft/app/PlanProbe.java) 的 `--review` 模式在临时项目中建立一条单因步骤和一条三因步骤。对四个入口分别核对目标、Issue 身份与修订对应的完整边集、实际可见边和预案返回状态。图谱期间重新启用场景会使原预览失效，仍保留输入，不创建计划。 |

预检提示只对应本会话的一次全页冻结。核实前后比较数据修订和页序修订，同一修订的清单刷新保留提示。版本、当前指针、启停、引用、影响及顺序变更会使结果失效，切出标签也清空。外部文件变化以 Core 核实事件为准。旧请求即使迟到也交还租约，关闭或切换时等待回收。临时写入异常按原租约重试一次，仍失败则不给成功提示。正式导出须重新冻结和核实，不能沿用预检结果。

本机实窗缩放 2.0。以下 12 张为此次修订新证据。请求 1440×900 时，专项初测与完整复跑的 JavaFX 场景分别为 1440×819 和 1440×821。请求 1920×1080 时分别为 1470×819 和 1470×821。两档均未按目标尺寸验收，仍需大屏和 Windows 真实 DPI 复测。

| 场景 | 浅色 | 深色 |
| --- | --- | --- |
| 三因合一步，1280×800 | [浅色](d5-d6/review/light-issues.png) | [深色](d5-d6/review/dark-issues.png) |
| 长名换行与逐因图标，880×640 | [浅色](d5-d6/review/light-compact.png) | [深色](d5-d6/review/dark-compact.png) |
| 停用场景经分镜到画格，1280×800 | [浅色](d5-d6/review/light-path.png) | [深色](d5-d6/review/dark-path.png) |
| 两页预检后内部刷新，1280×800 | [浅色](d5-d6/review/light-verified.png) | [深色](d5-d6/review/dark-verified.png) |
| 格位对调后失效，1280×800 | [浅色](d5-d6/review/light-expired.png) | [深色](d5-d6/review/dark-expired.png) |
| 预检失效，880×640 | [浅色](d5-d6/review/light-expired-compact.png) | [深色](d5-d6/review/dark-expired-compact.png) |

复验使用真实工作台、项目库及原件。任务服务、候选交接和错误路由的提供方是测试夹具。[B 分支隔离组合](candidate-integration.md#b-分支单独复验)另有 301 项通过，含上述测试。没有真实模型调用。A 编辑器、B 生成、事务参与端、排版及最终发布仍按[三方接入条件](module-integration-status.md)联测。

## 核实和发布保护

对应 C04、C09、C16、B11 与 PI-05、PI-16、PI-19、PI-31、PI-35。在 [D3 原件账本](d3-images.md)、[D4 依赖服务](d4-dependency.md)和[页版冻结](d3-d4-core.md)上补齐以下边界。

1. 打开项目时先验证锁、版本格式与关系投影。可定位的已知格式正文损坏保留原记录并安排核实。未知格式、关键结构错配仍拒绝打开。独立后台扫描复核疑点、已有失效内容及所有未退役原件，按会话和资源合并重叠查询。切换项目后旧回调无权写入新会话。
2. 读取前后比对文件身份、长度、修改时间，检查原件格式、大小及内容摘要。第一次 I/O 失败后独立重读，重复缺失或拒绝访问才登记相应状态。稳定文件与登记摘要不同才确认损坏。解码预算不足、暂忙、取消、陈旧读和证据不足不记永久损坏。无法解码但字节一致时保留原状态。扫描逐件处理，不在 FX 线程或写事务中读大文件。繁忙项允许稍后重查，后台扫描不承诺持续监控。
3. 复核正文时读取确切版本快照，提交前重验原值及依赖修订。按资源或具体版本及核实轮次产生 BROKEN，在反向图上传播并保留原位置。复核后只结清已恢复的原因，复发产生新轮次。CHANGED、DISABLED 和其余断点各自保留。用户操作仍由原键回执控制。
4. 「影响清单」工具栏中的「核实导出资源」冻结全部页并立即释放，失败时显示页码和格位，成功时区分样稿。真正输出须再冻结。读取页版、格位和画格时直接验证快照，避免重开到扫描完成之间的空档。逐件预检失败释放整组，调用方取消接收也交还已产生的租约。释放走会话约束的数据库写入，不争用解码队列。
5. 发布使用授权目录、同目录暂存、目标原状态、跨进程标记和恢复记录。排队中取消仍结清作业计数，授权结果无人接收即按原凭证放弃。复验摘要后再核目录、标记、暂存和现有目标身份。新建用原子建链，覆盖要求明确许可和原子替换。无法确认的残留留给核对，已消费的授权不能重放。详见[文件限制](d3-images.md#输出和凭据)。

文件顺序核查为 O(原件总字节数 + 解码像素数)，另计发生状态变化时的图分析。预检阻止已知坏图出现在批次中。已成功发布的独立文件无法随另一文件失败整体回滚。普通文件系统无法将任意外部进程的原地修改与最终替换合成一次条件操作。同卷硬链接或原子替换不可用时拒绝降级覆盖。B 仍需对部分成功逐项记录，遇 PENDING 先核对原文件。

## 工作台修复

| 处理 | 行为与复验 |
| --- | --- |
| UI-01 | 复核表单由问题号和修订约束。行间切换及图谱返回保留方式和理由。修订变化需重选，交付仅清本次提交，未提交输入由离开流程保护。 |
| UI-02 | 资源树随项目会话创建，切页复用搜索、展开、分页、滚动和选择。显式定位及数据变化可重读。专属工具随标签释放，切项目结束旧树订阅。 |
| UI-03 | GraphTab 激活不清空共享缩略图。精确版、会话、变更通知、显式刷新、容量和 15 秒时限共同控制缓存。外部换图在下一次超时请求时重读，静置不轮询。预览不可作为发布证据。 |
| UI-04 | 方向键、单击、Enter、双击、图谱和程序定位共享选中身份，内部同步不反向导航。探针验证过滤后的同一棵树、同一精确版、复用标签及计划步骤往返。 |

## 首次交付用例证据

JDK 21.0.12.1，macOS 27.2.1 arm64，临时 SQLite 与 PNG。代码树 `96417e9ee754b4fd22860fe0da5efe27c5a090b8` 执行 `./mvnw -B -ntp clean verify` 用时 22.396 秒。共 256 项，较集成基线增加 63 项，失败、错误、跳过均为 0。core-api、persistence、test-support、core、ui-common、asset-editor、generation、app 分别为 12、12、25、76、11、1、3、116 项。jdeps 仅报告 java.base，运行库含思源黑体 CN 两种字重和 LICENSE，不含测试依赖。未改历史迁移和冻结接口。

| 样例 | 证据及边界 |
| --- | --- |
| U08、K20、J12、J16、J17、J21、S05、S12、S14 | VerificationRoundTest、ResourceOperationsTest、PageOutputTest、OutputPlatformTest 验损坏、旧版正文和原件同时失效、三原因独立恢复、复发、预算、旧会话、冻结前损坏、取消、占用、拒绝覆盖、跨进程竞争、恢复保全。平台级断电仍待实测。 |
| K08、K13、K18、K20、J13、J14、S04、S08、S19 | [事务及故障记录](candidate-integration.md)。20 项 CandidateCoordinatorTest 含来源损坏、双重过期与重开。LegacyUpgradeTest 校验 V7→V9 旧资源、回执及重放。B 参与端为测试专用。 |
| U09～U12、K16、J15、S07、S10 | [计划测试及测量](update-plan.md)。500 组对照、6 万步链与环、千步 SQLite，正式采纳和局部换图分别提交。 |
| U16、K03、K05、J18、S01、S02、S08、S09、S11、Q07、S20 | ViewRegistryTest、LeaveChecksTest、GenerationModuleTest、ProjectRuntimeTest、LocalTaskManagerTest 与实窗探针验证独立路由、停稳、拒绝离开、迟到结果及会话隔离。待 A/B 实际业务页联调。 |
| U01、U02、K14、J19、S13 | [版本证据和双主题图集](version-comparison.md)。实窗切换 5/5 → 4/5，恢复另存 6/6，启停不增版，45 版中定位 V1，文字、图片、页面与引用对照。 |

## 实窗复现

在仓库根目录执行。新样例在独立目录生成，已有同名目录会拒绝。可在工作台打开 sample，勾选乙页和甲图，令乙上格等待甲、下格沿用丁，甲选择重新生成和林遥 V2，预览后确认。正式工作台缺 B 时停在交接提示。PlanProbe 另建临时项目，通过受控参与端完成后半段。

```sh
./mvnw -B -ntp clean verify
out=$(mktemp -d)
probe_panelweft() {
  java -Dpanelweft.compactScreen=true --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
    -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' "org.panelweft.app.$1" "$out/$1"
}
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
for probe in EvidenceProbe InteractionProbe GraphProbe RedesignProbe PlanProbe VersionProbe
do
  probe_panelweft "$probe" || break
done
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' org.panelweft.app.PlanProbe "$out/review" --review
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
  -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' org.panelweft.app.DemoProject "$out/sample" --update
```

实际 JavaFX 窗口，输出缩放 2.0。启动自检和六个探针通过。核查 1280×800、1360×768、1366×768、880×640，另验分栏、折叠、主题、字体、分页和关闭重开。基线的 RedesignProbe 在 1440×900 请求下实际可用高度为 819，未通过该尺寸断言。本轮显式启用 compactScreen，采用 1360×780 与 1440×800 两档，默认 1440×900 和 1920×1080 原断言保留，需大屏补测。Windows 真实 DPI 待补。

| 《潮汐邮局》 | 浅色 | 深色 |
| --- | --- | --- |
| 选择范围和输入 | [浅色](d5-d6/light-preview.png) | [深色](d5-d6/dark-preview.png) |
| 先画格、后换图 | [浅色](d5-d6/light-order.png) | [深色](d5-d6/dark-order.png) |
| 计划列表 | [浅色](d5-d6/light-list.png) | [深色](d5-d6/dark-list.png) |
| 等待正式结果 | [浅色](d5-d6/light-steps.png) | [深色](d5-d6/dark-steps.png) |
| 等待环及修改建议 | [浅色](d5-d6/light-cycle.png) | [深色](d5-d6/dark-cycle.png) |
| 缺图阻塞后继 | [浅色](d5-d6/light-blocked.png) | [深色](d5-d6/dark-blocked.png) |
| 引用断点与第 1 页上格导出失败 | [浅色](d5-d6/light-broken.png) | [深色](d5-d6/dark-broken.png) |
| 候选就绪但尚未采纳 | [浅色](d5-d6/light-pending.png) | [深色](d5-d6/dark-pending.png) |
| 正式采纳后另行换上格 | [浅色](d5-d6/light-completed.png) | [深色](d5-d6/dark-completed.png) |
| 窄窗口完成态 | [浅色](d5-d6/light-compact.png) | [深色](d5-d6/dark-compact.png) |

等待环是探针向同一预览入口提交矛盾的受控前置关系，由实际 Core 返回闭环，未写入计划。候选图、任务事实与参与端来自测试夹具。待采纳截图展示的是计划状态，B 审核页及过期确认弹窗仍未交付。另见[历史、文字、图片、页格和旧图异常的 12 张截图](version-comparison.md)。
