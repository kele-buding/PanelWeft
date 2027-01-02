# Integration-03 · AI 服务、真实生成与图片落地

开发基线为合并 [#38](https://github.com/kele-buding/PanelWeft/pull/38) 和 [#39](https://github.com/kele-buding/PanelWeft/pull/39) 后的 `2a9bb6e`。使用方式见[组长验收 R01–R11](integration-03-manual.md)。欢迎窗口和正式项目窗口均可配置服务。每个窗口默认本地模拟，真实服务只在当前窗口主动选用，不随项目重新打开而自动启用。

**验证边界**　已核实协议并通过受控网络、内存凭据和本地图片验证。开发期间未读取开发者的模型凭据，未发起真实推理、账单查询或真实结果下载。以下图片展示的是正式应用中的受控流程。真实地域、账号授权、成图质量、计费和系统凭据交互仍需实机验收。

## 运行结构

| 层 | 实际入口及职责 |
| --- | --- |
| 桌面 | `Main → PanelWeftApplication → Desktop`。欢迎页经 `StartViews` 使用不具备推理能力的设置会话。项目经 `ProjectRuntime.projectWindow → ProjectGeneration.resume` 取得自己的 Session、仓储、事务、资源、候选与计划。旧交接中的探针入口和仅开放 MOCK 的描述已过期。 |
| 服务 | `ImageServices.production()` 延迟创建无应用状态的 JDK 客户端。每个项目的 `LocalGeneration` 同时装入 MOCK、`BailianImageProvider(JdkBailianTransport)`、`BailianModelProbe` 和 `JdkRemoteImageFetcher`。凭据从本窗口平台取得。测试只在测试源码里注入替身。 |
| 配置 | `OutputPlatform → ServiceProfiles` 管理应用级配置和单独的系统凭据。通过 `ServicePreferences` 扩展非敏感默认参数，通过 `RevisionedCredentialStore` 在借用时核对修订。UI 不拼请求，不读取已存密钥。 |
| 生成 | 普通生成和计划生成共用预览、任务、发送意图、调用证据、落地与审核。计划额外核实 STARTED、READY 和步骤依据。真实模型参数与失败语义由 Provider 处理，业务层不判断套餐。 |
| Core | 沿用原件准备、候选登记、采用事务、不可变版本、依赖影响和导出预检。A 模块继续提供资产编辑。未更改 `core-api`、冻结契约、CI 或模块方向。 |

### 输入与迁移

`PromptComposer` 只拼接分镜正文、动作、对白、明确选取的角色、场景、道具文字及用户补充。最终预览给出实际输入及版本、接收域名、模型名和 ID、尺寸、数量及费用提示。与文字资产关联的图片不上传，原画格仅用于本地对照和追加版本。完整小说、脚本上游和未选项不会自动拼入提示词。

现有契约已有 `Use.PROP` 与 `Kind.PROP`。本次兼容扩展文字输入的允许范围，更新 Core 校验、归档、计划依据和 B 端重放。新增 generation V6 仅重建叶表 `gen_task_input` 以扩展 CHECK，复制原行并重建索引。V1–V5 已发布脚本与校验值保持不变。测试核实 V1、V4、V5、V6 项目打开、升级备份、重复打开、原件字节、历史回执及错校验值拒绝。升级后的项目请用本版或更新版本打开，向旧版回退应使用升级前的完整备份。

## 服务根地址和凭据

- 预设为 `https://dashscope.aliyuncs.com`、`https://dashscope-intl.aliyuncs.com`。另接受 `https://<业务空间ID>.cn-beijing.maas.aliyuncs.com` 或 `https://<业务空间ID>.ap-southeast-1.maas.aliyuncs.com`。请用账号所属空间和地域，参见[地域与接入地址](https://help.aliyun.com/zh/model-studio/regions)。白名单只表示客户端允许的范围，不能保证每个模型在所有地域可用。
- 去首尾空白、尾斜杠、默认端口及单次已知 API 后缀。重复路径、其他路径、非 HTTPS、任意主机、用户信息、非标准端口、查询参数、片段和重定向一律拒绝。改变实际接收地址须重新绑定，切回旧地址也不会复用旧密钥。
- 应用目录为 macOS 的 `~/Library/Application Support/PanelWeft`、Windows 的 `%LOCALAPPDATA%\PanelWeft`，其他系统使用 `~/.local/share/PanelWeft`。固定 MOCK，另最多一项 REAL。`ai-service.properties` 只写服务类型、规范根地址、端点 UUID、模型、尺寸、张数、启用状态、修订和随机槽标识。首写以 0 比较，提交为 1。进程内同目录串行，跨进程用 `ai-service.lock` 尝试加锁，锁忙可稍后再试。临时文件落盘后同目录原子替换。校验失败退回 MOCK，不能使用损坏配置借用密钥。
- 通过已有 JNA 5.17.0 接 macOS Keychain 和 Windows Credential Manager。账号由服务类型、随机槽、端点和接收方计算。密钥保存、替换、删除均推进修订。输入使用密码框，不回显，操作后清空可控字符数组。系统不可用或拒绝授权时真实操作受限，Linux 暂无原生后端。无明文后备，不从环境变量搜索密钥。JavaFX 和 HTTP 库内部不可变字符串不提供内存擦除保证。
- 换密钥时先写 `ai-service.cleanup`，只含原端点 ID、地址、目标修订及前后随机槽号。写入新系统项并读回核实，再发布配置。发布失败仍以原配置为准。旧项清理失败则隔离，恢复权限后重新保存以重试。清理记录损坏时不按它删除凭据，保存时移至 `ai-service.cleanup.invalid-*`，需人工在系统中核查遗留项。配置文件严重损坏也可能留下失联的系统项。
- 同应用的其他窗口收到修订通知后立即清除能力和预览，再由原会话刷新界面。离线窗口不会自动选用真实服务。跨进程通过重读和提交时校验防覆盖，无主动跨进程推送。过期探测、已关闭会话和旧修订不能授权新请求。

## 已核对的模型协议

以阿里云[万相图像生成与编辑 API](https://help.aliyun.com/zh/model-studio/wan-image-generation-and-editing-api-reference)和[千问图像生成与编辑 API](https://help.aliyun.com/zh/model-studio/qwen-image-generation-and-editing-api-reference)的 DashScope 原生协议为准。本版固定同步、文生图、单张、PNG URL。两系列在服务端还提供编辑和异步任务接口。本版没有实现参考图传输、异步任务轮询和远端撤销。

| 模型 | 纯文生图总像素区间 | 本版实际差异 | 官方参考图能力，当前不上传 |
| --- | --- | --- | --- |
| 万相 2.7 · `wan2.7-image`，默认 | 768² 至 2048² | `thinking_mode=false`，超过 5000 字符拦截 | 可不传，最多 9 张 |
| 万相 2.7 Pro · `wan2.7-image-pro` | 768² 至 4096² | 同万相，仅纯文单图提供 4096 × 4096 预设 | 可不传，最多 9 张 |
| 千问图像 3.0 Pro · `qwen-image-3.0-pro` | 512² 至 2048² | `prompt_extend=false`、`response_format=url`，提供 512 × 512。官方建议不超过 4500 Token，客户端不按字数猜算 | 编辑时 1 至 3 张 |

- 本版检查宽高比在 1∶8 至 8∶1 内，默认 1024 × 1024。按模型筛选可用预设，切换导致尺寸不可用时提示并恢复可用值。POST 只发到根地址下的 `/api/v1/services/aigc/multimodal-generation/generation`。使用 Bearer 鉴权。JSON 包含模型 ID、单条 user 消息的 `input.messages[0].content[0].text`、`parameters.n=1`、`size` 的宽星号高格式及表中的模型专属字段。
- [查询模型列表](https://help.aliyun.com/zh/model-studio/list-models)只对支持的业务空间根地址做空正文 GET，路径 `/api/v1/models`，按模型 ID、`capabilities=IG` 和 `page_size=1` 过滤，核验匹配项的文字输入和图片输出。共享根地址不会发起无依据的查询。共享地址或清单接口明确返回不支持路由的指定 404/405 错误时，仅标记「暂不支持模型查询」。须先检查凭据并在预览及确认时告知授权未核实。普通 404、401、403、证书或网络异常、缺少模型及异常响应均阻止放行。
- 模型查询、真实推理成功、原图可审核分别取证。成功响应只接受单一图片结果，读取 `output.choices[0].message.content[0].image`，保存安全的请求标识、调用证据和已报告的用量。服务端未返回的费用、余额、用量不作推算。按[错误码](https://help.aliyun.com/zh/model-studio/error-code)区分鉴权、授权、额度、限流与请求参数问题。不会直接展示任意响应正文。
- 客户端连接限时 10 秒，清单 15 秒，推理 600 秒，图片下载 120 秒，包括读取响应体。清单及推理响应上限 1 MiB。官方返回链接通常仅在 24 小时内有效，实际以原签名期限及服务端响应为准。同步直返未取得可查询的异步任务 ID，无法用请求号重新取回丢失的响应。

## 确认、原件与恢复

「本次操作将调用外部 AI 服务，可能消耗服务额度或产生费用。」普通和计划真实请求在提交前均显示接收地址及费用。取消确认不会创建新任务。对可以继续的未发送计划任务，再次匹配所选服务、修订、已测试能力和原请求，单独确认。启动、打开项目、选模型、预览、处理回执和恢复下载均不发起推理。

| 观察到的事实 | 本地处理和下一步 |
| --- | --- |
| 草稿、模型、地址、修订、凭据、尺寸或资产依据变化 | 撤销旧预览。提交前重读依据和能力，借用凭据时再核对当前修订及探测凭证。保留用户补充文字，重新预览并确认。 |
| 已确认，尚未发送 | 固定任务、尝试、端点、实际输入、提示词和参数。发前写入意图，取得唯一发送权才调用 Provider。重复点击、旧操作键和恢复不会生成第二次调用。HTTP 正文只能取用一次，无自动重试、改模型或切地址。 |
| 已发送，尚无可靠结论 | 等待期间可查看任务。任务入库后可「转入后台」并关闭标签页，后台仍处理响应。超时、响应截断、图片数量异常、5xx 等保留 UNCERTAIN 和原证据，不断言未执行。无可查询任务号时请人工核对服务端。明确拒绝按 FAILED 展示。 |
| 远端已成功，原件未登记 | 先在同一事务记录调用、尝试和原始图片引用，再独立下载。失败从原任务显式「恢复下载」，只做 GET。即使已删除凭据或改过模型、地址，也不借用新配置推理。过期或被拒只提示原因。 |
| 原图已下载 | 校验下载领取令牌与尝试身份。暂存、校验、本地准备、RETAIN 登记分阶段推进。核实原件摘要、准备身份与成功证据后，候选可用和任务成功随 Core 登记事务提交。同事务去除该远程引用的查询参数，回滚则保留恢复能力。 |
| 候选已就绪 | 人工对照原稿、版本、任务和提示词。采用才生成首版或追加新版本，按实际输入写依赖。拒绝不出正式版本，也不解除下游前置。计划中断时用原任务、原候选、成功回执与当前修订仲裁 READY。证据不足保留待核对。页面换图和导出各自确认。 |
| 关闭或重开项目 | 正在发送、下载、本地写入或持有未保存响应时阻止关闭。仅证据充分且剩下远端结果未知时允许确认离开。重开后原记录可查，不自动重发。旧会话不能更新另一项目。 |

下载器只接受已核实的 `dashscope-*.oss-<region>.aliyuncs.com` 形式 HTTPS 图片地址，二次核对原地址，不携带推理鉴权、Cookie 或自动重定向。限制内容类型、长度和 PNG 文件头尾。Core 校验 CRC、可解码性、尺寸和实际像素。每文件上限 128 MiB，最长边 16384 像素、总像素 3200 万，解码预算最多 256 MiB 且不超过堆的四分之一。已登记的原件由 Core 托管，断网查看、采用、版本历史、追踪、换图及导出不依赖链接续期。

暂存目录 `.generation-responses` 拒绝叶目录重定向。独占创建后失败的本次残片仅在身份可核实时清理，历史半写文件、未知操作与已完成的恢复证据不批量删除。完整下载引用仅供本地恢复，不在状态、异常、任务详情或截图展示。待交付数据库、备份和 SQLite 日志可能含尚有效的签名参数，不应公开分享。主动开启 JDK HTTP 调试时网络路径拒绝运行。

## 合并前复审修订

在 [审查基线 2d3bb85](https://github.com/kele-buding/PanelWeft/commit/2d3bb85990460a7bd577b9cfb3f4c02bc861d354) 的正式窗口，以相同的受控响应复现三处问题。恢复下载后，数据库已经是 SUCCEEDED，后台仍是 FAILED。停止等待后，正文和操作栏仍锁定。普通候选拒绝后，生成页没有切换到拒绝记录。

### I03-01　原任务与后台记录

工作台每个项目会话持有一个 `GenerationJobs`。确认、继续原任务、核对、恢复下载、登记及计划反馈共用原任务号。事件只要求重新读取，不能直接决定结果。读取时在同一事务核对当前任务、尝试和候选。对待采用的计划候选还要核对 Core 中的计划、步骤、任务和尝试。每项读取带递增序号，较旧的回调会被丢弃。重复请求若关联到已有任务，只提供该任务的入口，不把其他计划或普通重绘的候选绑定到本步骤。

| 已核实的事实 | 后台与详情 | 用户操作 |
| --- | --- | --- |
| 正在等待模型或下载 | 仅在本会话仍有执行者时显示运行中 | 可转入后台、打开原任务 |
| 已发送但结果未知 | 请求结果未知，可能已计费 | 核对原任务及服务端记录，不能自动重发 |
| 推理成功，原图下载失败 | 同一任务等待恢复，保留远端成功的证据 | 恢复下载只访问原地址，过期或拒绝访问会提示具体原因 |
| 原件已保存，登记中断 | 暂无审核入口，登记待核对 | 核对原任务，必要时从工作台「核对操作」恢复原登记，不再下载 |
| 候选已登记，计划尚未就绪 | 原候选可查看，计划反馈待核对 | 核对步骤就绪或在采用时核对，不重复生成 |
| 已采用或拒绝 | 更新原后台行和生成页 | 进入审核记录，采用后可打开准确版本 |

原接口没有「等待人工核对」枚举。后台使用 `QUEUED` 配合明确的进度文案表示暂挂，不安排自动重试。数据库保留任务及尝试的业务状态，例如可恢复下载仍为 `RUNNING / SUCCEEDED / FAILED_RETRYABLE`。只有实际候选登记成功才进入审核。明确未发送、服务明确失败及取消分别展示。

### I03-02　转入后台

任务受理后，点击「转入后台」解除当前页的等待锁并撤销旧预览。任务、推理和原件交付继续由原项目处理。关闭标签页仅取消该页订阅。后台行可进入详情，结束后通知带任务短号及处理结果。继续已确认的原任务和恢复下载也可以关闭详情页。不能用转入后台撤销远端请求、保证免计费或退出应用后继续运行。本地事务、计划反馈或下载尚未结束时，原项目仍受关闭保护。

### I03-03　审核后返回

普通与计划生成页都订阅最近一次任务。激活、审核事件及恢复会刷新原候选。已采用时读取正式名称和版本，可分别打开画格及采用记录。普通拒绝后可以重新预览，不要求原画格。计划拒绝仍需重新规划。无法核实候选时移除审核按钮。提交后新输入保留，后续确认重新生成独立任务号。

## 验证记录

2027-01-02，macOS ARM64，JDK 21.0.12.1。Wrapper 尝试下载 Maven 发行包失败，使用本机 Wrapper 缓存的 Apache Maven 3.9.11 离线执行 `mvn -o -B -ntp clean verify`。下表只计最后一次完整构建，专项和实窗不重复相加。

| 检查 | 结果 |
| --- | --- |
| Maven 全模块 | 1,169 项通过，失败、错误、跳过均为 0。core-api 12、persistence 12、test-support 25、core 77、ui-common 11、asset-editor 287、generation 291、app 454。 |
| 本轮新增 14 项 | GenerationJobsTest 6 项检验乱序、重复通知、取消等待、原任务重定向、会话隔离、读取失败等。GenerationStatusTest 4 项检查远端与本地状态、待核对语义和 READY 归属。RealGenerationIntegrationTest 新增 4 项覆盖两次下载失败后恢复、准备中断、登记中断和推理及下载期间关闭保护。事件和受控 Future 用于同步。 |
| 配置和凭据 | ServiceProfilesTest 15、ServiceConfigurationTest 15。覆盖首次配置、重开、冲突、跨窗口变更、异步乱序、换密钥、删除、地址重绑、系统服务拒绝、发布中断、损坏与清理日志。另用独立进程持锁核实忙时可返回。 |
| 协议、下载 | BailianProtocolTest 12、BailianDownloadTest 8，另有原有 Provider 和落地用例。覆盖三模型 JSON 差异和拒绝路径、清单缺失、异常码、响应上限、超时、重定向、过期、PNG、临时文件身份和回环传输。 |
| 正式业务 | RealGenerationIntegrationTest 10。按正式装配注入内存凭据、目录、POST 和 GET 替身。普通生成采用 V1，修改道具后计划生成采用 V2，替换第 3 页，重启后删除凭据，离线导出。另测共享地址首次调用、原地址恢复下载、超时重启、多项目并发和跨窗口旧探测。 |
| 回归 | GenerationMigrationTest 5、GenerationRuntimeTest 11、GenerationPlanIntegrationTest 50、CandidateAdoptionIntegrationTest 13 等。保留原有未知结果、并发采用与拒绝、过期反馈、独立步骤推进、任务复用和未决写入保护。 |
| 架构与打包 | FrozenContractTest、ModuleBoundaryTest、Git 差异空白检查通过。`jdeps --print-module-deps core-api/target/core-api-*.jar` 仅 java.base。正式 lib 含 JNA，不含 test-support、JUnit 或 Surefire。正式 JAR 与 JDK 21 `jpackage --type app-image` 生成的 macOS 应用均通过 `--smoke`。 |

[审查基线的 Windows 构建](https://github.com/kele-buding/PanelWeft/actions/runs/53264347846) 在逐文件检查测试凭据时遇到文件区域锁。现先断言项目正常关闭，再释放测试运行时，随后遍历整个临时目录，逐文件检查测试密钥。没有跳过锁文件、数据库或任何其他普通文件，也没有忽略读取异常。

自审中修复了旧探测乱序、跨窗口失效、外部配置锁无限等待、损坏清理记录、原图目录符号链接和已登记图片签名参数保留。首次清理逻辑在 V1 旧库误查远程表，改为仅在真实任务成功登记后执行，保留原迁移断言。换图弹窗改为直接监听画格选择，防止首帧前选择丢失。实窗测试修正了未处理的草稿关闭确认，1280 × 800 场景按标题栏高度设置最小外框，仍严格检查实际尺寸。

## 实窗记录

**表中的图像均取自正式 JavaFX 窗口，网络与凭据为受控替身。** 界面中的「真实服务」标识展示程序所选的 REAL 路径，成图由测试夹具返回。域名为占位业务空间。没有向该域名发包。示例图尺寸不用于推断真实模型输出尺寸。

| 环节 | 正式窗口截图 |
| --- | --- |
| 配置与选用 | [本地模拟](integration-03/mock.png) · [百炼配置与连接结果](integration-03/service.png) · [深色设置](integration-03/service-dark.png) |
| 实际输入、参数与确认 | [计划中的文字输入和本地参考](integration-03/07-generate.png) · [尺寸、版本、域名和最终提示词](integration-03/08-preview.png) · [窄屏深色预览](integration-03/dark-preview.png) · [费用确认](integration-03/confirm.png) |
| 异步进度 | [原任务正在派发](integration-03/inference.png) · [原图下载](integration-03/download.png) |
| 候选、正式版本与下游 | [与原稿对照](integration-03/10-candidate.png) · [正式画格 V2](integration-03/11-frame.png) · [只替换上格](integration-03/13-swap.png) · [两页成品](integration-03/18-export.png) |
| 后台与任务详情 | [转入后台](integration-03/background.png) · [原页关闭后下载](integration-03/background-detail.png) · [结果未知](integration-03/unknown.png) |
| 原件交付 | [下载失败](integration-03/recovery.png) · [恢复后核对同一行](integration-03/synchronized.png) · [恢复原候选](integration-03/recovered.png) · [登记待核对](integration-03/registration.png) |
| 普通审核 | [已采用与保留新草稿](integration-03/adopted.png) · [已拒绝](integration-03/rejected.png) |
| 计划恢复 | [反馈待核对](integration-03/plan-pending.png) · [恢复就绪](integration-03/plan-ready.png) · [原候选已采用](integration-03/plan-adopted.png) |

macOS Retina 输出倍率 2，浅色及深色。880 × 640、1024 × 768、1200 × 740、1280 × 800、1360 × 780 为实窗场景。受屏幕可用高度限制，1440 × 900、1920 × 1080 以同一实窗的根节点布局快照检查，未声称在对应外接屏实测。截图复查发现万相确认框曾把费用文字截断，已将费用提示置于首行、模型与尺寸分行，并断言最终渲染出的文本。普通预览按实际输入或目标的变更即时撤销，避免无关画格的延迟刷新清空新预览。

共 20 条实窗路径，单独统计，不计入 Maven 测试数。

- `Integration03Desktop` 走欢迎设置、非法地址、回声分镜、万相切千问、旧预览失效、实际确认、下载失败和恢复、删除凭据与切回模拟。断言一次 POST、两次 GET。
- `Integration03Desktop --background` 关闭原标签，推理和下载两个阶段分别尝试关闭项目，重入任务详情，核对通知与后台唯一行。再修改草稿、逆序审核两次提交、采用后继续生成、普通拒绝及超时后重复核对。5 次明确提交对应 5 次受控 POST，包含一次下载恢复和一次没有返回图片的超时，共 5 次 GET。
- `Integration03Desktop --registration` 在隔离示例中拦截一次 RETAIN 受理。通过窗口「核对操作」恢复原任务，核对生成页、详情、可审核候选和唯一后台记录。1 次 POST、1 次 GET。
- `Integration02Desktop --controlled-recovery` 在计划原图下载期间转入后台。恢复原图后步骤仍在运行，显式核对就绪才转入待确认。检查隐藏的原生成页和后台行一同更新，采用原候选得到 V2。1 次 POST、2 次 GET。
- `Integration02Desktop --controlled` 从实际示例编辑林遥出发，核对计划和前置，预览取消后修改再提交，双击只产生一次 POST、一次 GET。重开复用原候选，采用甲 V2，乙只换上格。核对下格残留影响，导出两页样稿和两页成品，解码比较未改下格及第二页。
- [Integration-02 原有 15 条路径与运行脚本](integration-02-incremental-update.md#重跑实窗)涵盖 Integration-01 离线生成、拒绝、采用、重绘、页序、导出与关窗，Integration-02 联合、单步、拒绝重规划、手工编辑、过期 READY 仲裁、换图和影响核实。三条入口分别从计划、任务和候选恢复。真实窗口测试中的预置状态和故障注入均仅用于测试。

开发者复现时在上述脚本定义 `run_panelweft_window` 后追加以下命令即可。普通使用按[人工验收指南](integration-03-manual.md)直接启动正式 JAR。

```sh
run_panelweft_window Integration03Desktop service
run_panelweft_window Integration03Desktop background --background
run_panelweft_window Integration03Desktop registration --registration
run_panelweft_window Integration02Desktop plan-recovery --controlled-recovery
run_panelweft_window Integration02Desktop real-plan --controlled
```

## 尚需人工核实

组长可先按 R01–R03 在授权地域完成一次真实生成，再沿同一候选走 R04–R07，第二次推理仅用于增量更新。R08 用于安全清理。请分别记录真实接口授权、图像质量和服务端调用数。暂未实测原生钥匙串或 Windows 凭据的读写与系统授权对话框、真实模型响应域名与下载、Windows 显示缩放和分发包、跨机移交、物理断电、签名和公证。若官方返回新域名或新格式，客户端会停止自动交付，需要核实协议再扩展。
