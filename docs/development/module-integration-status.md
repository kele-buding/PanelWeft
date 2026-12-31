# 三方接入和联合验收条件

2026-12-30 更新。[UI-01 与 A-S1、A-S2 联合验收](ui-01-integration.md)已在 PR #19 的正式工作台执行。INT-S3-04 完成组长侧独立开发，INT-S3-05、INT-S3-06 仍待三人同版复验。以[任务书](development-acceptance-plan.md#int-s3-04)、[冻结契约](../design/public-interface-contract-v1.0.md)和[已批首版范围](release-scope-review.md)为准。

## 同步顺序

1. [集成 PR #16](https://github.com/kele-buding/PanelWeft/pull/16) 已保留历史合入 main 的 `25a8e7d`，与 `97ed16e` 文件树一致。[开发 PR #17](https://github.com/kele-buding/PanelWeft/pull/17) 已合入 `f04c856`。[UI-01 工作台与项目生命周期](ui-01-workspace-lifecycle.md) 在该基线上调整项目入口和窗口管理。
2. 两个模块都需要 PR #16 的工作台、ui-common、资源、版本、依赖、草稿、结构与回执实现，以及 PR #17 的 V8/V9、计划和候选装配与 `aff113c` 的交接修订。正式协作以审过的 main 为准。保留每位成员原提交。升级用关闭后的测试副本，禁止低版本程序回写。
3. 每人交可检出的确切提交、模块测试、入口构造方式、已知失败和复现步骤。联合记录列出三方 SHA、组装 SHA、操作号、任务与尝试、候选、步骤、版本和页格前后值。样本、日志及截图不得出现凭据或签名地址。

## 工作台

[Desktop](../../app/src/main/java/org/panelweft/app/Desktop.java) 在同一 JVM 中管理独立欢迎窗口和一项目一工作台。每个工作台单独持有运行时、会话、作业、事件和缩略图服务。A、B 应按窗口构造控制器与订阅，将当前会话和对应窗口的 `Workbench` 传给业务页。不得把某个项目的服务或 JavaFX 节点放进跨窗口单例。

[EvidenceViews.install](../../app/src/main/java/org/panelweft/app/EvidenceViews.java) 的完整装配重载保留旧签名。装配时跳过旧项目导航，并从模块提供者声明中剔除 `PROJECTS`，保留其余视图。完整接入仍要求 15 个 `View` 齐备，键和视图归属唯一，每个工作台调用一次 `Workbench.register`。当前独立启动使用公共资源树、应用设置、A 的 `LIBRARY`、`EDIT` 和 Core 的 `IMPACT`、`PLAN`、`HISTORY`、`COMPARE`、`TRACE`。C15 依赖图是 `TRACE` 的只读展示。AI 生成与排版入口在提供者缺席时禁用。

- 无会话的 `PROJECTS` 请求唤起欢迎窗口。带当前会话且没有其他定位参数的 `PROJECTS` 打开本项目概览，复用已有标签。项目创建、打开和关闭由应用协调。模块内需要用户选项目时可请求欢迎窗口。
- 启用恢复时，应用为新会话逐页重验支持的定位信息。编辑、生成、采纳和导出不随布局自动执行。交接草稿或任务仍须先核对原操作、再由用户继续。
- [Location 校验](../../app/src/main/java/org/panelweft/app/RouteChecks.java)按会话、版本、位置、草稿、计划与步骤定位。后发请求优先，失效目标不抢焦点。进入 TASK 时调用 GenerationPort.status，候选归属及可用状态仍由 B 校验。带计划的生成入口仅允许未绑定任务、输入有效的 READY 步骤，分镜必须与 SOURCE 实际版本相同。检查已绑定任务会核对尝试、分镜及返回时的计划修订。进入编辑器仍需 A 核对脏稿与编辑基准。
- [PR #17 合并前复验](d5-d6-core.md#pr-17-合并前复验)覆盖错误路由保留焦点、逐因图谱返回和预检晚到。影响清单只显示当前会话的数据及页序修订所对应的检查结果。B 必须在正式输出时重新冻结、核验并释放，不能消费界面成功提示或复用旧租约。
- [UI-01B 面板接入](../design/ui-guidelines.md)保留原注册签名。项目级面板通过 `SidePanelProvider` 传入原工具列表，按项目缓存至关闭。旧工具若支持导航目的地则随面板挂载，仅适用业务标签的工具在右侧属性区随标签切换释放。A 已沿用资产工具及编辑页，避免重复注册 `LIBRARY` 主面板。B 对接 `TASK`、`PAGE` 导航与真实面板，点击活动栏不触发业务命令。
- 后台工作走 TaskManager，通知走项目 EventBus。标签页负责 requestLeave、保存和 discardConfirmed，保留较新输入。工作台核对未交付的 UNKNOWN 并停稳作业。关闭项目或交接会话前请求 GenerationPort.quiesce，若 B 报状态冲突，用户同意保留未决后才可再次请求停稳，实际停稳仍由 B 判断。未通过则保留原项目。resume 失败不开放生成操作，离线服务可用。
- 正式接入前需实测编辑中前往生成、原编辑未保存、放弃确认被取消、目标打开失败、候选已就绪未采纳、旧回调晚到、ACK 失败重试、原任务核对。控制器测试和缺模块提示都不能替代这一项。

## A · 资产编辑

[PR #18](https://github.com/kele-buding/PanelWeft/pull/18) 已合入 main 的 `0d520b8`。[PR #19](https://github.com/kele-buding/PanelWeft/pull/19) 以 `0e1ad06` 合并该基线，项目窗口各自通过 `EditorServices`、`AssetEditorModule.contributions()` 接入 A。PR #19 已合入 main。

- 欢迎窗口管理项目，工作台顶部项目名进入概览。旧项目导航、项目工具和常驻页不重复注册。A 的工具随资源树显示，新建设定与导入直达实际流程。每个窗口保留一个资产管理页。
- 设定、草稿、正式版、历史只读、TXT、章节编辑和调序、整书保存、图片和画格导入、参考图、手修稿追加、原键核对已接通。纯资产编号与精确版复用前重新核对当前指针和编辑基准。详见[实窗路径 A～G](ui-01-integration.md)。
- A 继续负责 A-S3 的分章、剧本、分镜、手改计划步骤交接等。B 提供真实生成、候选与页面流程后，组长再验三方同版、平台和发布包。下表保留完整联合验收目标。

| 交接点 | 组长已提供 | A 的验收样例 |
| --- | --- | --- |
| 身份、暂存与正式保存 | ProjectService、AssetQueryService、DraftService、AssetCommandService、StructureService。按 DraftMark、Binding、原键 receipt 与 acknowledge 交付 | 编辑第 8 次提交后继续输入第 9 次，重开保留较新稿。坏图夹在两个好文件中时按独立键处理。 |
| 实际用版与计划 | DependencyService、VersionService、UpdatePlanService，精确版本树、历史、比较、图谱、公共反馈 | 旧引用点开仍为林遥 V1。进入手改步骤重读 get，明确开始后发 STARTED。正式保存携带 Write.step 与原草稿次序。失败核对原键，不能重复建版。 |
| 工作台 | 应用持有 PROJECTS，A 贡献 LIBRARY、EDIT。使用公共主题、图标、Typography、缩略图与离开保护 | 编辑中从正式分镜进入 GENERATE，脏稿不覆盖原提交。历史详情用 HISTORY，左右对照传同资产两个确切版本。 |

## B · 生成、候选与输出

[PR #20 的 App/Core 联验](b20-integration.md) 基于已合入 #19、#21～23 的 main。正式窗口按会话装配 Generation V2、真实仓储、模拟单图服务、CandidateParticipantImpl 和候选回执核对。GenerationPort 提供本地状态、原号登记核对、停稳及重开。完整外部未决恢复、真实服务配置、业务页面和采用仍待交付。详见[接入示例、事务约束和百炼风险](candidate-integration.md)。B 接入 `SETTINGS` 时需要保留应用主题、布局和启动恢复选项，并统一设置页的提供者。

| 交接点 | B 须交付 | 验收样例 |
| --- | --- | --- |
| B-S3-01～03 | prepare、attach、retain 已联验。后续补 lock、link 和用户确认 adopt，按任务、尝试、候选、资源和修订复核 | 两次确认只采纳第二张。输入与原稿同时过期要一次展示，确认后再变则重新核对。link 拒绝回滚，两边计数一致。 |
| B-S3-03～07、09 | GENERATE、TASK、CANDIDATE、FRAME、SETTINGS，GenerationPort.status/reconcile/quiesce/resume 与逐调用记录 | 候选已出但未采纳时后继继续等。未知不重发。已确认归档失败时只恢复本地保存。生成成功但下载失败记录交付失败，禁止自动再次付费。 |
| B-S2-02～05、B-S3-10 | PAGE、EXPORT、PNG 逐页渲染、预览与启动时两次 freezeExport、原件读取、确切授权和逐文件发布、finally 释放 | 乙页上格换甲 V2，下格仍为丁 V1。移走原件后整批零发布，拒绝覆盖时目标字节不变。部分成功不得重发已完成文件。 |

## 两条链实际进度

**离线手工链**　欢迎窗口和测试入口 DemoProject 共享 [SampleProject](../../app/src/main/java/org/panelweft/app/SampleProject.java)。样例在独立项目中保存小说、三章、人物场景、脚本、三分镜、手工 PNG 和两页。核实依赖后修改角色，保留丁图。VerificationRoundTest、PageOutputTest 和 PlanProbe 使用正式冻结、读取与释放，输出授权及中断恢复另做文件专项。A 的人机编辑链和 B 的 PNG 成品渲染、回读未接通。

**模拟生成链**　[联合测试](../../app/src/test/java/org/panelweft/app/CandidateIntegrationTest.java)已经用真实分镜、预览、模拟派发、图片落地、准备、联合登记及回执完成到 AVAILABLE 的闭环。[跨 JVM 测试](../../app/src/test/java/org/panelweft/app/GenerationRestartTest.java)验证丢回调、重开和项目隔离。原[组合探针](combination/BCompatibilityTest.java)、PlanAdoptionTest 和 PlanProbe 的采用段仍用受控参与端。正式采用、计划交接和指定格位换图尚待三方同版复演。

## D7～D11

| 日期 | 复验安排与放行条件 |
| --- | --- |
| D7 | 当前可分段复验，完整双链风险高。先做 INT-S3-06。A 和 B 在联合时段前交齐上述实现、停稳与失败续作，三人用同一提交复演两链、负例和手动三平台 CI，才可提验 INT-S3-05。否则留差异单，D8 优先补。 |
| D8 | 组长修阻断、试装包、独立进程中断与重启，补历史正式验收。A 复验章节、草稿、多选。B 复验响应与任务恢复，缺授权只测离线。 |
| D9 | 双端凭据及授权、性能和内存预算、页序交错、目录授权与发布故障。百炼的账号、地域、模型、素材许可、次数和费用上限另行确认。 |
| D10 | 锁定同版候选，补入口、回归两链和全部 P0，手动三平台 CI，缺失证据逐项登记。 |
| D11 | Windows 11 x86-64 与 Apple Silicon 实机打包、启动、项目双向移交、来源许可与贡献核对、演示签收。 |

### 后续扩展评估

按[首版范围与扩展池](release-scope-review.md#pool)执行。本轮均未扩建。

- 项目健康检查可先复用只读资源、影响和计划计数。扫描须可中止，费用统计区分币种与缺报。
- 全局搜索需确定正文、历史、停用和版本范围，评测索引体积、中文命中和编辑后的更新成本。目前资源树仅按名称查找。
- 项目备份优先验证停稳后一致副本、恢复到新目录及完整性，明确排除凭据、会话和外部授权。不能直接热拷贝正在写入的库。
- 参考图生成涉及素材授权、外发确认、图片预算、模型能力和新来源证据。维持已批单图文字生成边界。
- 自动分章建议由 A 按 P1 评估，验证不丢字、不改序、可纠错和回退。PDF 由 B 按 P1 评估，复用冻结与版面，补字体许可、打包、跨平台阅读和故障用例。先保 PNG。
