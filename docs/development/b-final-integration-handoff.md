# PanelWeft 模块 B 正式集成交接

> 此文保留当时的验收结果。Integration-03 已在正式桌面接入百炼与系统凭据。新窗口仍默认离线，现行入口见[AI 服务验收指南](integration-03-manual.md)，无需启动探针。

## 合并前修订与装配注意事项

[PR #37](https://github.com/kele-buding/PanelWeft/pull/37) 面向 `main`，含 [#36](https://github.com/kele-buding/PanelWeft/pull/36) 的全部提交。按一个分支集成，保留 #36 供核对。与评审基线 `4aa635b` 相比，工作区、页面、设置及 `PlanWorkflow` 构造方式均可沿用。无需新增注入服务，`GenerationPort` 不变。这一轮没有修改正式应用的装配。

- **数据升级**。继续让 `ProjectGeneration.migrations()` 提供完整序列。仅在 generation 追加 V5。表 `gen_plan_feedback` 绑定原 FEEDBACK 及修订、任务尝试和操作依据，表 `gen_plan_replacement` 绑定原换图号、页版、DraftMark、计划、步骤和修订。两者都不保存 Core 的交付状态或替代其收件箱。V1–V4 校验值保持不变。旧版 READY 只有原号时，先查回执，仅在当前参数能复算同一原号时才允许补交。旧换图没有归属记录时，计划页保留待核对，不根据页面或草稿猜测步骤。
- **重绘**。工作区从原画格的生成来源恢复文字输入，角色、场景按稳定次序排列。用途和位置区分业务引用，备注随快照传递。Core 可区分不同用途的同名位置，首版生成表还要求任务内位置唯一，冲突时预览明确报错。道具、脚本及图片仍只作本地参考。普通重绘可显式取消选用或确认移除失败项，计划输入不可删除。
- **原任务**。从任务详情使用“核对原任务”回收可证未发的计划占位。“继续原任务”才允许进入派发。确认未发的普通任务由 `local.reconcile` 收尾。已外发结果未知按原任务保留并核对。勿因用户取消等待或页面关闭清空占位。工作台不应直接调用 `dispatchPlan`。
- **原反馈**。计划任务核对统一走 `PlanWorkflow.resume`、`ready`、`reconcileFailed`。宿主接入时将 `PlanTab.reconciled` 中对 B 已绑定任务的就绪、失败、取消分支转到上述入口，避免再创建一套 FEEDBACK 操作号。传入已核实的原任务和当前会话。原调用不明、未核实或依据过期时，提示保留原记录或重新规划。
- **待交付**。正式工作台的 `PendingPanel` 应把 ADOPT 交给候选页，把 REPLACE_SLOTS 交给原页面流程核对。沿用带 `studio.plans()` 的 `PageTabProvider` 构造器。计划页只认匹配的换图操作，普通页不接管已绑定的失败或未知结果。计划已 DONE 时，可从普通页按原成功回执展示新版。失败时先核对计划反馈，再展示并确认交付。不要在入口统一提前 ACK。已存在的装配工作仍按下文执行。

### B37-04 · 计划换图失败的交付

本次以 `c624a95` 为基线，复用 V5 和 Core 现有接口。宿主保留带同一会话 `PlanWorkflow` 的 `PageTabProvider`，无需另建服务。接入时请保留以下两条路径。

1. 从计划转交 `View.PAGE`，带原页版、计划和步骤。点击“核对原换图”时，`PlanPageWrites.reviewFailure` 按原键查验正式失败和全部关联反馈。仍需且可安全提交的失败反馈由 B 处理。已反馈时查原回执，步骤仍受阻才走通常的展示与交付。步骤已推进且有确证时，页面保留失败说明，等用户点击“确认失败结果”。返回计划、关页和重开都不代表同意。
2. `RouteChecks` 通过 Core 的 `handoff` 拒绝打开已完成步骤。此时从原页面点击“逐格换图”，由 `reviewHistory` 核实历史结果并弹出确认。普通页不补报计划反馈，不借用当前编辑稿。两个入口的 `confirmHistory` 都重新查验身份、失败终态、计划与反馈，只有用户确认后才向 Core 确认原失败。确认写入失败可重试。回调丢失时复查已交付状态。后续换图需另行确认。

**必须保留的限制**。全计划修订增加两次或更多、存在独立可变步骤、目标又处于待接受状态且缺少成功反馈回执时，公开快照无法区分其他步骤推进与本步骤失败后恢复。普通页和计划页都保留原记录。仅有临时受阻投影或缺少 V5 归属也不能补报或确认计划失败。请勿用通用收件箱绕过判断。若要覆盖这类旧记录，建议由 Core 按会话提供指定步骤最近一次持久迁移的计划修订及事实类型，必要时按换图原键查询原计划与步骤归属。该查询无需开放表访问或新增写入口。

## 可运行入口

**当前可运行入口**为 [GenerationWorkbenchProbe](../../app/src/test/java/org/panelweft/app/GenerationWorkbenchProbe.java)。它在测试进程创建临时《潮汐邮局》，使用真实 JavaFX 工作台、Core、SQLite 和资源服务。正式应用已装配生成迁移、候选参与端和部分离线恢复，尚未注册本轮生成工作区及完整页面工具。模型接口、凭据和下载在此探针中使用可控替身。不要把测试的 `StudioSandbox` 放入正式包。

[验收任务书](development-acceptance-plan.md)各编号的状态、通过项目、未执行项及证据见[最终验证记录](b-final-verification.md)。按接入对象检索如下。

| 任务 | 已提供的功能和主要入口 |
|---|---|
| B-S1-01～04、B-S2-01 | 单分镜及角色、场景具体版本，提示词与模型参数预览，显式确认，任务、尝试、发送意图、调用、原图落地。入口为 `LocalGeneration` |
| B-S3-01～03、B-S4-09 | 候选来源、原稿对照、拒绝、双重过期检查、确认采用、查收与打开新画格或重绘版本。入口为 `GenerationWorkspace`、`CandidateAdoption` |
| B-S3-04～07、09～10、B-S4-02 | 任务历史、未决意图隔离、跨重启核对、计划生成和逐格续作。入口为 `TasksTab`、`PlanWorkflow`、`PlanPageTab` 和项目生命周期 |
| B-S2-02～05、B-S4-01、04、08 | 单双格、草稿、逐格换图、页序、导出预检、逐页 PNG 和覆盖保护。入口为 `PageTabProvider` |
| B-S4-03、06、07 | 模型设置、凭据操作、无项目内容的连接探测、同步单图和原地址下载。双平台原生凭据与真实账号验证仍需组长协调 |
| B-S4-05 | 测试装配、验收记录及本交接。正式发布包由组长制作。两条路径联验见 [EndToEndPageChainTest](../../app/src/test/java/org/panelweft/app/EndToEndPageChainTest.java) |

## 接入顺序与编译示例

下文应用文件均在 [app 主包](../../app/src/main/java/org/panelweft/app)，B 的类在 [generation 主包](../../generation/src/main/java/org/panelweft/generation)。

1. **保留现有联合事务。** `ProjectRuntime.assemble` 先取 `ProjectGeneration.migrations()`、`participant()`，再通过 `GenerationModule.connect(Services)` 提供公共服务。沿用 `GenerationSchema.migrations()`、同一个 `GenerationRepository`、`new ProjectTxSupport(services.transactions())` 和 `new CandidateParticipantImpl(repository, Clock.systemUTC(), CandidateTransactions::matchesImage)`。正式资产、版本、依赖和计划仅由 Core 写入。保留 `services.retainCheck()` 及 `ProjectGeneration.planRecovery/applyRetain`。
2. **在 `ProjectGeneration.resume` 创建每会话唯一的 `LocalGeneration`。** 取已核实的 `services.context().get()` 下的项目目录，响应子目录沿用 `.generation-responses`。短构造器已注入离线 `MockImageProvider`。若要启用真实服务，改用下方长构造器。向 app 包内增加工作区工厂或只读绑定入口，在会话匹配、活动实例已就绪时提供这个实例及原仓库、事务网关。现有 `active/repository/transactions` 均为私有字段，不能将 `runtime.generation()` 强转成 `LocalGeneration`。
3. **在 `Desktop.present` 已调用的 `EvidenceViews.install(ProjectRuntime, FxWorkbench)` 内合并贡献。** `runtime.localGeneration()` 仅在恢复成功后可用。FX 线程按下面示例创建工作区，保留 A 的 `bundle.tabs()`、工具、导航和释放钩子，保留 `StartViews`、`EvidenceViews`。工作台只调用一次 `host.register`，再恢复标签。未就绪时保留离线工作台并提示不可用。一个窗口切换会话时要重建对应绑定或让注册层按会话委派，禁止复用旧实例。
4. **补齐计划、未决操作与交接。** 依下文修改 `PlanTab.handoff`、`PendingPanel`、`ProjectGeneration`、`ProjectRuntime.quiesce` 和事件转发。接真实服务还要完成 `OutputPlatform.settings/configure`。

可编译的完整装配示例为 [StudioSandbox.connect / resume](../../app/src/test/java/org/panelweft/app/StudioSandbox.java) 和 [GenerationWorkbenchProbe 构造器及 main](../../app/src/test/java/org/panelweft/app/GenerationWorkbenchProbe.java)。以下为同一构造顺序，变量沿用探针。正式代码把 `module.repository` 和 `module.transactions` 换成上述工厂内的共享对象。

```java
var studio = new GenerationWorkspace(local, module.repository, module.transactions, runtime.queries(),
        runtime.commands(), runtime.resources(), runtime.candidates(), runtime.projects(), runtime.plans(), host);
var editor = new PageEditService(runtime.queries(), runtime.structures(), runtime.commands(), runtime.drafts());
var tools = new PageTools(new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands()),
        new PageOrderService(runtime.structures(), runtime.drafts()),
        new ExportPreflightService(runtime.queries(), runtime.resources()),
        new ExportService(runtime.platform(), runtime.resources()), runtime.commands(), runtime.drafts(), runtime.projects());
var pages = new PageTabProvider(editor, runtime.queries(), runtime.resources(), host,
        tools, 800, 5000, studio.plans());
```

在已有 `EvidenceViews.install` 中，构造 `pages` 后，替换原 `host.register` 一行即可保留 A 的贡献和释放逻辑。下面的 `navigation(library)` 是该类私有方法。

```java
var navigation = new ArrayList<>(evidence.navigation(library));
navigation.replaceAll(n -> n.key().equals("generation.tasks") ? studio.navigation() : n);
panels.add(studio.panel());
tabs.add(studio);
tabs.add(pages);
host.register(navigation, panels, tabs);
```

最后两个时间参数分别为输入暂停及连续输入时的暂存毫秒数，正式窗口可传宿主统一策略。传 `studio.plans()` 的重载要求 `PageTools.projects()` 非空。`GenerationWorkspace` 内已建立 `CandidateAdoption` 和 `PlanWorkflow`，并安装 `local.planGuard(plans::beforeSend)`。无 UI 联测自行构造时也要安装该守卫，见 [GenerationPlanIntegrationTest.wire](../../app/src/test/java/org/panelweft/app/GenerationPlanIntegrationTest.java)。

### 注册清单

| 注册集合 | 操作 |
|---|---|
| `List<TabProvider>` | 追加 `studio` 接管 `GENERATE / FRAME / TASK / CANDIDATE`，追加 `pages` 接管 `PAGE`。使用双参数 `install` 现有装配路径。旧多参数重载要求所有 View 都有 Provider |
| `List<NavigationContribution>` | 把 `evidence.navigation(library)` 复制到可变列表，用 `studio.navigation()` 替换同键 `generation.tasks`，目标为 `TASK`。保留现有 `generation.pages` 指向 `PAGE`。重复 key 会被 `ViewRegistry` 拒绝 |
| `List<ToolPaneProvider>` | 加入 `studio.panel()` 一次。这个 `SidePanelProvider` 的 key 为 `generation.browser`，activity 为 `TASK`，显示分镜选择、任务、刷新和设置。由工作台激活并关闭句柄。页面工具随 `PageTab` 构造，无额外侧栏 |
| 设置及导出 | 保留 `StartViews` 的 `SETTINGS`。生成设置由面板、任务页或 `studio.settings(owner)` 打开。导出使用页面内的 `ExportDialog`。B 未提供独立 `SETTINGS` 或 `EXPORT` 标签，菜单应调用现有入口 |

## 工作台路由

经 `Workbench.open` 交给宿主校验。构造顺序为 `Location(view, session, asset, exact, compareWith, draft, position, linkPosition, task, candidate, plan, step)`。下表均传当前会话，未列字段填 `null`。有 `exact` 时若传 `asset` 则取 `exact.asset()`。

| View | 参数与行为 |
|---|---|
| `GENERATE` | `exact=shotRef` 为已保存分镜。计划入口再填 `plan, step`，分镜取自 Core 交接，禁止以画格基准代入 |
| `FRAME` | `exact=frameRef` 查看原图、来源和重绘入口。重绘保留该目标版本，按依赖读取原分镜 |
| `TASK` | 无附加参数打开列表，`task` 打开详情。已绑定计划从计划页跳转时带 `task, plan, step` |
| `CANDIDATE` | `task, candidate` 必填。若从计划直接定位，另带配对的 `plan, step`。服务会从原任务复核步骤 |
| `PAGE` | 无附加参数新建。传 `asset=pageId` 编辑当前页，`draft=draftId` 恢复指定草稿，普通 `exact=pageRef` 固定版本只读，可带 `position` 定位格位。计划换图传 `exact=step.spec().base(), plan, step`，使用独立标签 |
| `PLAN / HISTORY / TRACE` | 由宿主 `EvidenceViews` 提供。计划传 `plan` 和可选 `step`，历史或依赖传正式成果 `exact=frameRef` |

## 百炼、凭据与下载

在 `ProjectGeneration.resume` 创建本地实例处可按下面方式启用。后三项须同时提供。使用短构造器即可保持仅模拟。对应包为 `generation.provider` 和 `generation.candidate`。

```java
var local = new LocalGeneration(session, context.project().directory().resolve(".generation-responses"),
        repository, transactions, services.assets(), services.commands(), services.resources(),
        services.candidates(), services.platform(), services.credentials(), services.retainCheck(),
        new BailianImageProvider(new JdkBailianTransport()),
        new BailianModelProbe(services.credentials()), new JdkRemoteImageFetcher());
```

- **配置与密钥。** 现有 `OutputPlatform.settings()` 仅返回 `LocalGeneration.MOCK`，`configure` 返回 `PROVIDER_UNAVAILABLE`。组长需持久化至多一个 REAL 设置，保留 MOCK，按原修订比较后写入，首次提交修订为 0，成功返回递增修订且可回读。沿用 `OutputPlatform.credentials()` 提供的 `CredentialStore`，通过 `CredentialGuard` 查询、设置、删除及回调借用。凭据变更需推进设置修订，分离存储时 `ServiceConfiguration` 会调用 `configure(saved)` 补推进，宿主应支持相同设置升版。密钥不写到项目、设置、日志或错误提示。外部改动须调用 `local.invalidate(endpoint)` 并在 FX 线程更新 `studio.settingsChanged(setting)`，重新探测及预览。
- **地址与能力。** 内置 `BailianModelProbe` 仅支持 `https://<业务空间>.cn-beijing.maas.aliyuncs.com` 或 `https://<业务空间>.ap-southeast-1.maas.aliyuncs.com`。尽管推理适配器也接受 `dashscope.aliyuncs.com`、`dashscope-intl.aliyuncs.com`，共享域名无法通过该探测。使用真实业务空间域名，按 `BailianModels` 选择 `wan2.7-image`、`wan2.7-image-pro` 或 `qwen-image-3.0-pro`。测试连接通过鉴权 GET [查询模型清单](https://help.aliyun.com/zh/model-studio/list-models)及文生图模态，未发送分镜或提示词，不能证明 Token Plan、额度和真实推理权限。实际推理由用户核对最终文字、尺寸、模型及计费提示后另行确认。
- **下载。** `LocalGeneration` 内建 `RemoteImageDownloadService`。同步单图请求对响应头和正文共享 180 秒预算，JSON 限 1 MiB。中途停传、超限时关流、保留不确定性，不自动重发。同步响应中的远程图片地址先绑定到原尝试，再由 `land` 触发 HTTPS 下载。默认下载器限制可信地址、大小和超时，禁跳转，不带推理凭据。经 `ResponseLandingService`、Core 原图准备和 `retain` 才能审核。失败时在原任务执行“恢复下载”，只重新取原地址并登记。地址失效、证据不足或结果未知时停在核对，禁止自动再推理。

## 计划、采用及换图的交接

1. `PlanTab.handoff` 保留已绑定任务的 `TASK` 路径及 `Work.GENERATE` 的 `runtime.plans().handoff`。将 `Work.REPLACE` 分支中的 `replace(step)` 改为 `route(View.PAGE, step, step.spec().base())`，沿用 `route` 的版本检查。计划一旦绑定，宿主 `RouteChecks` 会拒绝再次按旧 `GENERATE` 定位。应从“查看候选”或“打开原任务”进入，传入计划中已绑定的任务号。生成与页面入口只读，等待前置、输入不符、任务已绑定时不能另行开始生成。
2. `PlanWorkflow.read` 按步骤要求的顺序解析具体引用及前置正式成果。`preview` 后用户明确确认，`generate` 重读，持久化任务、尝试、步骤及启动操作号。核实 `STARTED` 原回执，重读 `RUNNING` 和绑定，发送前复核后才能外发。启动回执丢失时由“继续原任务”走 `resume`，仅限原尝试有依据确未发送。候选登记后调用 `ready` 报 `READY_TO_ACCEPT`，重读 `AWAITING_ACCEPTANCE`，页面仍等待。
3. `CandidateAdoption.review` 展示原稿、候选、生成输入和目标差异。仅 `Delivery.canReconfirm()` 允许用户确认后走 `reconfirm`，使用新操作号与原检查依据。正式 `adopt` 带 `Write.step`，Core 同一事务建版、关联候选、推进步骤。成功后用回执的正式版本打开成果，`PlanWorkflow.saved` 只用于补充核实。选择“不采用”保留原图及成功调用记录，唯一候选被拒后本步骤无可采用成果，需回到变更清单重新规划。
4. 正式采用结果未知时先 `reconcile` 原操作，禁止换号。确认计划采用失败后，**先调用 `plans.failed(task, delivery.key())`，核实后再 `adoption.acknowledge(delivery)`**。已受阻时核对原回执即可。随后重读原候选，通过 `ready` 复验后再确认采用，全程不新增推理。`PendingPanel` 现有通用确认分支需要将 `ADOPT` 引导到原任务候选，让业务核验完成后再确认，保留 `RETAIN` 的专门处理。
5. `PlanPageTab` 在“开始”时走 `startPage`，按位置构造换图预览并走 `pageReady`。明确确认后 `ReplacementService.commit` 传步骤号，由 Core 正式换图保存，未选格位保留。普通页面通过 `PageTab` 的逐格换图、页序和导出按钮操作。页稿保留原 `DraftId` 和递增序号，冲突先核对。导出冻结页序、具体版本及影响，按预检结果确认正式或样稿，覆盖单独确认。文件发布走 `PlatformService` 授权目录及临时文件，不直接覆盖目标。

## 关闭、事件和异常恢复

- 保留 `runtime.onLeave(host::prepareLeave, host::refreshSession)`。标签按 `requestLeave` 处理忙碌、未保存输入和草稿，取消离开时保留内容。切换项目、关闭窗口及手动恢复都要阻止新任务并等待本地处理停稳。
- **现有外层适配必须同步升级。** `ProjectGeneration.quiesce` 当前仅检查外层计数、暂停状态和待处理响应。工作区直接使用 `LocalGeneration`，需同时委托 `active.quiesce(session, detachConfirmed)`，成功才释放绑定。手动恢复的 `pauseIfIdle` 也要覆盖工作区直接启动的请求。`ProjectRuntime.quiesce` 目前跳过 `ProjectGeneration` 的确认分支，需接通 `FxWorkbench` 已注册的 `confirmDetach`。仅远端不明且用户知情时再传 `true`，本地处理未完或证据不全仍须拒绝。离开失败要在同一实例调用 `resume(session)` 解冻，不能沿用原先直接返回成功的分支。新会话另建实例。
- `PlanTab.reconcile/reconciled` 根据原尝试的 `FAILED / CANCELLED / SUCCEEDED` 转交上面的 B 反馈入口或更新跟踪状态。任务详情在不明时引导用户回到关联计划核对。`ProjectGeneration.reconcile` 目前只核对登记，需将原任务和尝试委托 `local.reconcile(session, task, attempt)`，保留现有 Core 恢复事务。该调用不发推理和下载，返回 `OK` 仍可能是 `UNCERTAIN`。禁止将意图当成已确认调用，禁止以新任务号绕过未决记录。重新打开时按 `ProjectService.pending` 与 `AssetCommandService.receipt` 查原键，业务应用并展示后确认交付。页面用 `PageCommandDelivery` 核对原提交。
- 在 `FxWorkbench.refreshSession` 的项目订阅处或工作区装配层，按会话订阅 `TASK_CHANGED / CANDIDATE_CHANGED`，在 FX 线程调用 `studio.refresh()`。B 已有本地刷新回调，宿主仍需桥接跨模块事件。以 `STEP_CHANGED` 触发计划重读，以 `VERSION_CREATED / CURRENT_CHANGED / ASSET_STATE_CHANGED / LINKS_CHANGED / ISSUES_CHANGED / ORDER_CHANGED` 使相关上下文、影响或页序失效。保留用户编辑，确认前以服务重读为准。按 `PROJECT_OPENED / PROJECT_CLOSED` 和窗口生命周期重绑、释放订阅，丢弃旧会话回调。事件不能触发自动生成、采用或正式保存。

## 复测与交付边界

从[最终验证记录](b-final-verification.md)取得实际命令、环境、数量、截图和未测项。用 JDK 21 构建后运行 `GenerationWorkbenchProbe`，输出目录后加 `--interactive` 进入可操作样例，另一次加 `--plan` 重放计划链。手工检查以下路径。

1. 选择分镜，编辑并重新预览，先取消再确认模拟生成。检查候选来源、采用确认、正式画格版本与依赖，在画格里重绘，核对过期差异与历史引用。
2. 从计划打开明确分镜，确认前检查无外发，采用后再打开页面步骤。比较上下格，取消一次再正式确认，检查只变更选中位置。
3. 新建双格页面并保存，调整页序，检查正式与样稿预检、PNG、覆盖取消。重开项目核对未决任务和原提交，确认没有重复版本或调用。

组长仍需完成上述正式注册、路由、配置持久化、原生凭据、关闭及事件桥接，使用获授权的账号和业务空间验证真实链路，并在正式打包环境完成跨模块、跨平台验收。不要将测试探针的模拟响应作为真实服务或发布验收结果。
