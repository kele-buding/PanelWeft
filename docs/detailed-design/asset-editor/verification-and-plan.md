# PanelWeft 模块 A 测试设计与实现计划

**模块**：Maven `asset-editor`（`org.panelweft.editor`）　**负责人**：模块 A 负责人（杨允喆）

**版本**：v1.0（详细设计配套，初稿）　**日期**：2026-12-24

**基线**：SRS v1.1；概要设计 v1.0；公共接口契约 v1.0；《PanelWeft 详细设计阶段任务书》v1.0；`docs/detailed-design/asset-editor/detailed-design.md` v1.0。

> 本文所有测试均为**设计与计划**，尚未编写测试代码、未执行、未取得运行结果。文中“预期结果”是准备实现的断言，不是已通过的测试证据；真实 Core、真实 JavaFX 与双平台结果均标“待验证”。A 不测试模块 B 的生成/排版/导出，也不把 B 的测试替身当作真实服务证据。

---

## 1. 测试范围与环境

### 1.1 测试范围与分层

| 层 | 范围 | 被测对象/替身 | 目的 |
| --- | --- | --- | --- |
| 单元测试（纯 Java，无 JavaFX） | F05-A1 严格 UTF-8 读取、F05-A2 分章规则/区间、F05-A3 槽位置换、`ShotOrderPlanner`、`ChapterSplitPlanner` 边界调整、`ShotCopyRemoveController` 纯逻辑、`DraftState` 序号/状态机、`UndoStack` | 输入为 `String`/`InputStream`/临时文件/不可变状态模型；不依赖 Core 实现 | 验证算法正确性、边界、异常输入、不丢原文、不切代理对/CRLF |
| 控制器/流程测试（无 JavaFX 或可手动推进 `UiScheduler`） | 项目入口、资产查询分页、设定/参考图、批量导入、手修稿、原文/章节、脚本/分镜、草稿/保存、pending 恢复、事件刷新、离开保护、撤销重做 | 生产公共接口 + 测试替身；`InMemoryContractFixture` 或模块测试源集自有契约测试替身；`Workbench`/`UiScheduler` 可控替身 | 验证四态分支、失败注入、迟到响应、会话/请求隔离、调用次数/准备释放/回执/事件/草稿断言 |
| JavaFX UI 测试 | 贡献注册、`Location` 路由、标签激活/失活/关闭、线框关键状态、离开三选一、撤销快捷键、滚动/按需缩略图 | 真实 JavaFX 21 + 测试用服务替身 + 工作台注册；本地显示环境；CI 无显示时按环境能力单独标注 | 验证控件行为、FX 线程规则、状态文字、无自建主窗口 |
| 真实 Core/应用联调（后续） | F04/F05 全链路接真实 Core、SQLite、资源目录、工作台协调器；T01/T02/T06/T12/T15/T17/T18 相关部分 | 组长提供的真实 Core + app 夹具（不可用测试替身替代的真实语义） | 验证草稿/回执/待交付/版本/资源/项目切换真实行为；记录实测环境与结果 |
| 真实服务/跨平台（不在 A 主责） | T16 真实图像服务、真实凭据、PNG/PDF 输出 | 由 B/组长牵头；A 只确认编辑端离线可用且不泄露密钥 | A 不调用真实外发，不伪造 T16 结果 |

### 1.2 现有测试支撑事实（截至本设计基线）

仓库 `test-support` 的 `InMemoryContractFixture` 已提供公共接口替身，但并非全部 A 所需方法已实现，测试计划必须如实分层，不得把未实现的方法当作默认成功：

| 接口/方法 | 现状 | A 测试使用方式 |
| --- | --- | --- |
| `ProjectService.recent/current/pending/acknowledge` | 已实现（`pending` 需非空会话，`acknowledge` 校验会话/项目） | 可直接使用 |
| `ProjectService.create/open/creation/close` | 当前抛 `UnsupportedOperationException`（`open` 在 fixture 中以 `reopen` 模拟） | 项目创建/切换流程先用模块测试源集 `ProjectFlowDouble`（实现 `ProjectService` 全接口、故障可控，验证 A 逻辑）；真实 `ProjectService` 语义待组长扩展 fixture 或真实 Core 联测 |
| `AssetQueryService.search/summary/detail/versions` | `search/summary/detail` 已实现；`versions` 已实现（需注意后续真实 Core 分页/排序） | 可用 `search` 的 `EMPTY/READ_FAILURE/HOLD` 注入；`versions` 按 fixture 行为准备标准数据 |
| `AssetCommandService.save/importImage/receipt` | 已实现写入/回执/重放/重名/版本冲突与 `ROLLBACK/LOST_REPLY/HOLD/CRASH_BEFORE_COMMIT` 注入（`save`、`importImage` 支持）；`receipt` 支持 `NO_RECORD/READ_FAILURE` | 主流程/失败/未知测试直接使用；`Write.step` 当前 fixture 抛 unsupported，计划步骤测试用本地 `PlanFlowDouble` 或待扩展 |
| `DraftService.list/read/put/discard` | 已实现；`DraftService.put` 支持 `HOLD` 注入 | 用于 T17 暂存顺序/恢复/迟到测试；`list(null asset)` 需以真实 Core/组长确认语义验证（见 §5 C-A01） |
| `ResourceService.prepare/inspect/acquire/release` | 已实现；`acquire` 支持 `MISSING_FILE/RESTORED_FILE` 注入；`prepare` 按真实内容解码 PNG/JPEG，可用标准图片/坏图样例 | 用于批量导入/手修/预览/句柄释放/缺失图测试 |
| `StructureService.chapters/saveNovel/order/saveShots/reorderPages` | **当前不可用**（`Unavailable fake` 抛 unsupported） | A 测试源集提供 `StructureFlowDouble`（实现接口、按契约语义保存/返回 Result，支持 `NEW_ORDER`/冲突/回滚/事件记录），仅用于 A 控制器逻辑测试；真实 `StructureService` 在联调阶段替换并重跑；不将其冒充真实 Core 通过 |
| `VersionService`、`DependencyService`、`UpdatePlanService` | **当前不可用** | A 只使用 `DependencyService.usage`（A14）和可选 `UpdatePlanService.get/feedback`；用模块测试源集 `DependencyFlowDouble`/`PlanFlowDouble` 验证调用和失败分支；真实语义联调待组长 |
| `TaskManager`、`EventBus` | fixture 已实现内存版（串行事件、作业取消/状态；支持事件去重/按会话过滤） | 用于作业取消/事件订阅注销/自身操作不重复触发测试 |
| `CredentialStore`/`PlatformService`/`CandidateService`/其他 | A 不注入/不调用；不为其编写 A 测试 | — |
| `FixtureState.next` 已支持注入 | `AssetQueryService.search`: `EMPTY/READ_FAILURE/HOLD`；`AssetCommandService.receipt`: `NO_RECORD/READ_FAILURE`；`AssetCommandService.save/importImage`: `ROLLBACK/LOST_REPLY/HOLD/CRASH_BEFORE_COMMIT`（`importImage` 支持 `CRASH_BEFORE_COMMIT`）；`DraftService.put`: `HOLD`；`ResourceService.acquire`: `MISSING_FILE/RESTORED_FILE`；`ProjectService.open`: `UNTRUSTED` | 按每个测试指定一次消费；未定义组合是测试配置错误，不默认成功；需要更多注入（如 `DraftService.put` 失败/读失败、`StructureService` 冲突）时在模块测试源集自己的替身中实现 |
| 事件/计数断言 | `fixture.events(session)` 返回该会话事件；`inspect(project)` 返回 `versions/issues/adopted/holds/calls/candidates/successReceipts`；当前 `issues` 恒 0（未实现依赖问题） | 断言版本数/成功回执数/资源占用（holds）/事件数；问题/计划相关断言只在真实 Core 或标明的模块替身集成测试中做，不在 fixture 上伪造 0 为通过 |

> `test-support` 由组长维护；A **不修改公共 `test-support` 代码**。模块 A 测试源集的替身实现与生产相同的公共接口/参数校验/Result，放在 `asset-editor/src/test/java/org/panelweft/editor/support/`；真实 Core 可用后，用同一测试用例参数化到真实 Core（`ContractFixture` 扩展或 app 集成装配），迁移记录在测试报告中。

### 1.3 测试环境与工具

- 构建：仓库 Maven 多模块父工程；本机 JAVA_HOME=`D:\Develop Kit\Java\jdk-25.0.4.1`，Maven=`D:\Develop Kit\IntelliJ IDEA 2026.2.2\plugins\maven-plugin\lib\maven3\bin\mvn.cmd`（详细设计阶段未运行构建/测试，待编码阶段按组长确认的 JavaFX 依赖配置执行）。
- 测试框架：JUnit Jupiter（`org.junit.jupiter:junit-jupiter`）；JavaFX 21（UI 测试使用真实 JavaFX，控制器测试尽量不依赖显示环境）。
- 夹具数据：
  - 文本：合法 UTF-8（多段、CRLF/LF/单独 CR、BOM、首标题前序言、尾部未归属、八类标题、句内“第三章”、空行、超长行、代理对字符如 emoji、中文/空格路径）；
  - 非法文本：非法 UTF-8 字节 `0xFF`、GBK 编码中文、空文件、仅空白/BOM 文件、截断多字节序列；
  - 图片：合法 PNG、合法 JPEG、合法 PNG 改名 `.jpg`、文本改名 `.png`、截断 PNG、空文件、大尺寸图片（用于容量/按需加载）；同内容不同文件名/两次准备；同项目同类同名项；
  - 项目/资产：两个同名项目、各含同名角色不同外貌；标准项目（角色 V1/V2、画格甲/丁、页面乙/丙等）使用组长最终标准夹具数据；A 的原文/章节/脚本/分镜测试用本地夹具构造对应 `NovelContent/TextContent/Link` 数据。
- 所有测试零外部网络/零真实凭据/零真实付费调用；不把消息正文或原图写入日志断言输出。

---

## 2. 测试用例表及 SRS/PI/T 追踪

> **通用规则**：每个用例在新 `ContractFixture`/新会话重置后独立运行；涉及 UI 的用例注入可控 `UiScheduler`（测试可同步或队列执行）；“事件数”为 `fixture.events(session)` 按会话/主题/操作计数；正式记录断言优先看 `Receipt`/`Binding`、`detail/summary`、`inspect` 和 `DraftService.read`，不只断言提示文字。表中“状态”均为**预期设计**，不是已执行结果。

### 2.1 F04 创作资产管理用例

| 编号 | 关联需求及 T/PI | 前置数据 | 步骤或故障注入 | 预期结果及可断言状态 | 测试层级/替身 | 优先级 |
| --- | --- | --- | --- | --- | --- | --- |
| A-DD-T01 | A01；T18、N02；PI-01、02、03、04、32、34 | 两个同名项目（不同 ProjectId）、各有一个同名角色但描述不同；可控 `ProjectFlowDouble`/真实 `ProjectService` | 创建/打开项目 A，切到 B，修改 B 角色，切回 A；打开 A 期间另发一次 A 的延迟列表查询；再使 B 打开失败（模拟目标载入/迁移失败） | 每次工作区/列表只显示当前项目；同名项目以完整 ProjectId 区分；A、B 角色描述互不影响；B 打开失败时停在 A（上下文/选择/未保存内容保留）并可重试；A 的旧列表迟到回调不覆盖 B/A 新列表；旧会话事件不应用；注册/导航可见性正确 | 控制器 + 项目/查询替身；UI 冒烟可加 | P0 |
| A-DD-T02 | A01；T18、N01、N03；PI-01、09 | 可控创建流程替身：`ProjectService.create` 支持 HOLD/UNKNOWN，`creation`/`pending(Optional.empty())` 返回 OK/UNKNOWN/FAILED；新目录 | 填写合法名称/目录点“创建并打开”；双击创建按钮；注入一次未知结果；重开/重试“核对”；再测名称空白、目录无权限失败 | 空白名称本地定位名称栏无调用；双击只发一次 `create`（同 `ProjectId`/`OperationId`）；UNKNOWN 时表单与项目 ID 保留，不重新创建；`creation` 返回 OK 后只对外列出一个项目并可打开；`pending(Optional.empty())` 可见原目录/键；查询无记录/失败保持待核对；名称/目录错误保留输入无残缺项目；完成后 `acknowledge` 仅在交付后 | 控制器 + 项目替身 | P0 |
| A-DD-T03 | A01、A11；T18、T17；PI-02、32、13、14 | 项目 A 有未保存编辑（草稿 seq 已暂存/未暂存各一），项目 B 可打开；`Workbench.confirm` 可控 | 在 A 请求切到 B：依次选取消、保存失败、保存成功、放弃确认、目标 B 打开失败；观察 `prepareLeave`/`requestLeave` 与草稿 | 取消保持 A 内容与选择；保存失败留在 A 且输入/草稿仍在；保存成功后仍有新输入时再次询问；放弃需二次确认且只按同意序号 `discard`；目标失败保留 A 全部状态/未放弃内容；成功切换后旧标签/订阅/预览释放，A 数据不写入 B；旧迟到响应丢弃 | 控制器 + 项目/草稿替身 + Workbench 假 | P0 |
| A-DD-T04 | A10；PI-03、04；T18、N08、N09 | 当前项目有超过 `limit` 的资产摘要，名称排序稳定；fixture 支持 `HOLD/READ_FAILURE/EMPTY` | 首次检索/翻页；注入 `EMPTY` 得空页；注入 `READ_FAILURE`；注入 `HOLD` 挂起第 1 页后改变条件/发新请求再 `deliver` 旧请求；翻页中改变数据使 revision 过期（`STALE_QUERY`） | 首批 `offset=0, revision=null`，后页沿用同一 `Query.request`、条件、`revision` 与 `nextOffset`；末页 `nextOffset=null`；EMPTY=OK 空列表与 FAILED 不同；失败保留旧页并显失败条；迟到旧结果不覆盖新条件/新页；STALE_QUERY 丢弃旧页从头读；同名项按 AssetId 分行不合并；无重排/重复项 | 控制器 + fixture `search` | P0 |
| A-DD-T05 | A10、A08 准备；PI-03、04；T18、N02 | 当前项目同名同类型资产、不同大小写名称、停用/失效项、多版本资产 | 按类型/名称片段检索（含空白片段/清空）；切换 `includeDisabled`；查版本列表（`Purpose.MANAGE/SELECT`）；读取摘要/详情；切换项目后旧查询迟到 | 名称比较大小写不敏感（Core 返回顺序保持），空白片段取消名称过滤，非正则；默认隐藏停用，显式显示停用；摘要当前版号/版本总数独立于筛选分页；详情按确切 Ref 显示，不用当前版冒充历史；版本列表中 `inUse/Ability/Access/Origin/备注` 原样展示；空/失败/迟到按 T04；不修改正式数据 | 控制器 + fixture | P0 |
| A-DD-T06 | A04；T18、N07；PI-04、06、08、13、14 | 已有角色“小安”v1（外貌圆形）；准备同名新角色数据；fixture `save` 支持 `DUPLICATE`/`ROLLBACK`/`NEW_BASE` 注入 | 新建角色填同名点保存；注入 `DUPLICATE` 得 CHECK；取消一次再确认；修改同名角色描述保存；注入 `ROLLBACK`；名称空白/类型非法尝试 | 空名称本地定位不调用；同名返回 `CHECK/DUPLICATE_NAME` 展示 matches（ID/当前版），取消保留输入无新版本；确认用新 `OperationId`+`Evidence` 只增一版且原角色不受影响；`ROLLBACK` 确定失败保留输入/无新版本；类型创建后不可改，改类型入口不存在或须新建；保存成功 `Binding` 与 `summary` 版本号/总数一致；`detail` 描述正确 | 控制器 + fixture | P0 |
| A-DD-T07 | A05、A08；T18、T02、N06/N07；PI-04、05、08、13、14 | 当前项目有图片素材 I1 v1/v2、I2 v1；已有设定 S1/S2；同一图片被两份设定关联；`ResourceService.acquire` 可返回句柄/缺失 | 为 S1、S2 选 I1 v1 并保存；再为 S1 选 I1 v2（改选）；解除 S1 关联先取消一次再确认保存；重开 S2 预览 I1 v1；素材出新版 v2 后重开旧设定 | 参考图显示名称/资源标识/具体版本/缩略图；v1/v2 可区分且不自动换用最新；解除待保存可取消，取消后保存引用仍在；确认解除保存后仅 S1 新版本去掉该引用，S2 仍关联 I1 v1，素材/资源仍在；`detail(S1)` 的 `effective` 仅显示所选 I1 版本；同名图片按 ID/版本区分；不删除共享资源/其他设定 | 控制器 + fixture + 预览替身 | P0 |
| A-DD-T08 | A05；T12、T14、N06、N07；PI-05、19 | 设定 S 已关联图片 I v1；I v1 资源注入 `MISSING_FILE`/损坏；另有可用图片 I2 v1 | 标记 I v1 缺失后打开 S 详情，尝试查看/重试预览；尝试新增关联到缺失/不可读 I 版本；同时选择 I2 可用版本；再模拟流解码失败 | 缺失版本显示占位+原因（`RESOURCE_UNREADABLE`/`MISSING_FILE`）+重试；不显示正常图/不把缓存当原件；S 其他字段/已选其他图片保留；新增关联到不可用版本被阻止并说明；可改选/解除旧关联但不会自动清空；流解码失败调用 `inspect` 报告资源号（断言调用记录/参数），原正式引用/资源不变 | 控制器 + fixture `acquire` + 模块资源替身 | P0 |
| A-DD-T09 | A09；T18、N01、N06、N08、N09；PI-05、06、07、08、09、33、34 | 当前项目可写；准备合法 PNG×2（其中同内容/同名）、合法 JPEG、合法 PNG 改名 `.jpg`（内容真 PNG）、文本改名 `.png`、截断 PNG、空文件；名称/备注可选为空 | 选方式 IMAGE 批量添加文件，填/不填名称，开始导入；对改名 PNG 等待“格式差异确认”再确认；观察逐项结果与背景浏览；模拟一项 `ROLLBACK` 或失败 | 合法文件各自 `prepare` 成功（每次唯一 PreparationId，同内容可共享 ResourceId），下载/登记：文本伪图/截断/空文件失败并列原因；改名文件不提交直到用户确认，确认后传 `formatSeen=true` 并成功，未确认不发出 `importImage`；逐项 `ImportImage` 独立 `Write`/`OperationId`/`DraftMark`/回执，成功项 `Binding`/名称/版本正确、`changed`/来源 `IMPORTED`；一个失败不回滚其他成功项；总数=未开始+成功+失败+未知；导入中浏览/查询仍响应；名称空只阻止该项不阻断其他项；`inspect.versions/successReceipts` 对应成功数；批次`batch`一致、kind一致 | 控制器 + fixture + `TaskManager` 作业 + 本地图片样例 | P0 |
| A-DD-T10 | A09；T18、N08、N09；PI-05、33 | 批量 6 个合法图片，`prepare` 可用可控延迟替身（每项可暂停/取消）；某两项同名/需确认；fixture 可观察 holds | 开始批次，部分完成后点“取消剩余”；再测注入单项准备中失败、取消读取作业、关闭标签；检查已准备未提交项的准备释放 | 取消停止尚未开始/未提交项（标未开始/取消），不再调用其 `prepare`/`importImage`；已成功项保留不回滚；未提交成功准备调用 `release` 有效（重复释放 OK）；准备中取消不提交；关闭标签取消本地作业/释放未消费准备，不撤销成功项；界面更新仅在 FX 线程且标签存活；`holds` 不因成功项/已提交 UNKNOWN 被误释放（可断言计数变化） | 控制器 + 资源/任务成替身 + fixture | P0 |
| A-DD-T11 | A09；T18、C01、N03；PI-09、14、33 | 批量 3 个有效图片；fixture `importImage` 支持 `LOST_REPLY`/`HOLD`/`CRASH_BEFORE_COMMIT`；`receipt` 支持 `NO_RECORD/READ_FAILURE` | 对第 2 项注入 `LOST_REPLY` 得 `UNKNOWN`；随后 `pending(Optional.of(session))`/`receipt`；先 `NO_RECORD` 再 `READ_FAILURE` 再让原操作完成；另一项注入 `CRASH_BEFORE_COMMIT` 后重开 | 第 2 项进入未知保留原 `OpKey`/准备，不再新号重提，其他项继续；`pending` 含批号/资源/草稿标记；`receipt` 外层 OK+内层 OK 后只应用一次（版本/回执数只增 1），交付后 `acknowledge`；`NO_RECORD/READ_FAILURE` 一律保留待核对不重提；`CRASH_BEFORE_COMMIT` 重开查出确定未提交/允许重试，最终成功不重复建版；无成功事件重复 | 控制器 + fixture | P0 |
| A-DD-T12 | A09、A05；C04、T18、T01(资源保护)；PI-05、07、08 | 同一图片文件准备两次（两次 `PreparedImage` 得不同 PreparationId、相同 ResourceId）；另有一个已保存版本共享该资源 | 同一批/不同目的地各准备一次；取消并重复释放第一份准备；第二份成功登记（或手修保存）；观察第一次释放、第二次保存、重复释放；模拟第一份准备后崩溃/未决 | 两次准备号不同、共享 ResourceId；第一份 `release` 重复调用返回 DONE，不影响第二份/已保存版本/其他引用；第二份只消费自己的准备；任何保护（正式版/草稿/未决）存在时资源不被误删；`inspect.versions` 只增加一次对应成果；资源占用（holds）随准备/消费/释放正确变化；跨会话释放被拒（若可模拟） | 控制器 + fixture 资源/导入 | P0 |
| A-DD-T13 | A09；T02、T06、C07、N04；PI-05、08、12 | 画格甲当前版 v1（`Detail.linkRevision=L1`，有原图资源）；用户选合法手修 PNG/JPEG；准备另一设定 V2 供可选引用 | 选目标甲/v1，选文件、填名称、留空备注和引用保存；再试填一项来源备注/变更说明并主动添加实际引用 V2 保存；核对旧版/旧引用/新版本 | 成功新增甲 v2（`Binding` 版本号递增），当前版 v2；v1 内容/原图/引用/其他成稿不变；`sourceNote/changeNote` 分别保存（留空为 null），来源 `Origin.IMPORTED`（手修自动来源）；主动引用 V2 写入新版本 `inputs/effective` 且原 v1 不自动变；未选引用时 `inputs` 为空不强制依据；v1 仍可读；`preview` 等预览不增版本；准备已消费（`release` 可重复成功） | 控制器 + fixture（`save`）+ 资源 | P0 |
| A-DD-T14 | A09；C04、C07；PI-05、08、12 | 画格甲 v1 原图与其资源内容准备以“无有效变化”方式提交（同一资源进入 FRAME 手修，或替身使 Core 返回 `changed=false` 无新版本） | 选择同内容手修保存；观察回执/版本/准备；重复提交同一次确认 | Core OK 且 `changed=false`/无有效变化时不追加正式版本（`inspect.versions` 不变、当前版仍 v1、旧引用不变）；同回执结清 Preparation（release 幂等）；界面显示未新增版本并保持基准/可继续编辑；不误创建草稿/空版本；重复/重放不重复消费准备 | 控制器 + fixture 资源/保存 | P0 |
| A-DD-T15 | A09；T02、T06、T12、N01、N06；PI-05、08、12 | 画格甲 v1；甲已被另一保存路径更新为 v2（fixture `NEW_BASE` 注入/`save` 前的并发保存）；准备合法手修图和损坏/截断伪图；另有引用修订变化 | 打开甲 v1 基准选图保存，注入 `NEW_BASE` 得版本冲突；查看差异/当前稿，保留本地文件与准备；选择“重定基准后继续”（确认）或取消；再试损坏图/不可读手修图 | 冲突返回 `CHECK/VERSION_CONFLICT`，`Problem.differences` 含 seen/current；本地文件/名称/备注/引用/准备完整保留，旧正式版/原图不变；明确取消不写；确认重定基准后新 `OperationId` 基于当前版保存成功且旧历史仍在（不覆盖旧版）；损坏/不可读图在 `prepare` 阶段失败，不进入保存、不破坏原图/共享资源；界面文字显示冲突/原因，不自动合并/覆盖 | 控制器 + fixture 截图/保存/资源 | P0 |
| A-DD-T16 | A09；C01、T02、N01、N03；PI-05、09、12、14 | 画格甲 v1；手修文件准备成功；fixture `save` 支持 `LOST_REPLY`/`ROLLBACK`；`receipt` 支持 `NO_RECORD/READ_FAILURE` | 手修保存注入 `LOST_REPLY` 得 UNKNOWN；此时尝试取消/释放准备；调用 pending/receipt（先 NO_RECORD/READ_FAILURE 再原操作成功）；另一轮注入 `ROLLBACK` 得 FAILED 后用户取消释放准备 | UNKNOWN 期间不重提新号、不释放准备（`release` 若调用应保留/RESOURCE_BUSY 或测试替身记录未释放），编辑输入/草稿保留；重开经 `pending`（`submitted`/`asset` 定位）查 `receipt`，原操作已成功时只应用一次新版本 v2 并 `acknowledge`；`NO_RECORD/READ_FAILURE` 保持待核对；确定 `ROLLBACK` FAILED 无新版本、可保留/释放准备，问题消除后用新号重试成功；成功/失败事件不重复 | 控制器 + fixture | P0 |
| A-DD-T17 | A05、A10；T18、N08、N09；PI-05、32 | 当前项目有图片资产；连续切换选中多个图片/版本；`acquire` 注入 `MISSING_FILE`/`RESTORED_FILE`；可控预览 loader | 快速连续选中不同图片触发预览；旧预览请求迟到；关闭标签/切换项目；打开/解码失败后重试（资源恢复）；检查句柄关闭与缓存上限 | 只有当前选中/当前代预览可更新界面，旧预览迟到不覆盖新图；不可读时显示占位/原因+重试，不显示缓存假图；`MISSING_FILE` 后恢复 `RESTORED_FILE` 重试可显示；切换/关闭时取消/关闭所有活动句柄（用替身打开计数断言）；预览只读不改资源/引用；大图/大量项按需加载不阻塞 FX；缓存不证明可用、不无限增长 | 控制器 + PreviewLoader + 资源替身 | P0 |

### 2.2 F05 小说改编编辑器用例

| 编号 | 关联需求及 T/PI | 前置数据 | 步骤或故障注入 | 预期结果及可断言状态 | 测试层级/替身 | 优先级 |
| --- | --- | --- | --- | --- | --- | --- |
| A-DD-T18 | A02（P0/P1 共用）、N06、N08；PI-05、07、33 | 合法 UTF-8 TXT（多段、中文、CRLF/LF、中文空格路径）、带 BOM UTF-8 TXT、非法字节 `0xFF`、GBK 编码 TXT、空文件、仅 BOM/空白 TXT；可控 `JobControl` | 选择非法/空/GBK 文件读取；选择合法文件/带 BOM 文件读取并中途取消一次；再正常读取完成并预览 | 严格解码不接受非法/GBK/截断；空/空白拒绝；失败不调用保存、无资产/版本/引用/问题残留；BOM 只去首个，不入正文，其他正文段落/换行/空白保留；进度阶段/字节数正确、总量未知不虚报百分比；取消读取不保存/不残留；后台执行不阻塞 FX，读取完成才展示预览；中文空格路径正常 | 单元 `Utf8TxtReader` + 控制器 `TxtImportController` + TaskManager/项目/结构替身 | P0 |
| A-DD-T19 | A02 P0、A03；T01、N01、N06；PI-07、10、06、09 | 合法 UTF-8 TXT 多段中文；名称/备注；可控 `StructureFlowDouble` 注入重名/回滚/`CRASH_BEFORE_COMMIT` | 整篇单章模式阅读预览，默认名“第一章”可改；取消一次；再确认导入（不填备注）；注入一次重名 CHECK/回滚；最后成功并读回 | 预览全文保留段落换行、只读、无 AI/外部调用；可改名单章；名称空白本地阻止；取消无 `saveNovel` 调用、无资产/章版/引用/待办增加；确认只调用一次 `saveNovel`，`NovelEdit(base=null, source=原文, chapters 至少1)`，首章 `original.span=[0,len)`、`ChapterEdit.local` 稳定；OK 回执含原文主绑定与章绑定，创建方式 `IMPORTED`、首版 v1；重名 CHECK 保留预览/输入，确认后新号+Evidence 成功；回滚/FAILED 整单无原文/章残留；`CRASH_BEFORE_COMMIT` 重开按 pending 查回且不重复导入；成功事件按会话一次 | 单元/控制器 + 结构替身 + 项目替身 | P0 |
| A-DD-T20 | A02 P1；A02-P1-01；PI-07、10；§11.3 | 构造 UTF-8 BOM + 空行 + 八类独立标题（第一章/第十二章 初遇/第123章/第十二回/序章/楔子/尾声/Chapter 01）及各自正文的 TXT | 调 `ChapterSplitPlanner.plan(source)`；再在 `TxtImportController` 走预览；核对每章 title/body/span 与源 | BOM 不入正文；八类标题按原序识别；标题行保留在 `source`；候选标题/正文/边界正确；span 首尾相接覆盖 `[0,source.length())` 无重叠无遗漏；空行归属相邻章正文保留；确认前无 `saveNovel`/资产/版本/引用；无外部调用 | 单元 `ChapterSplitPlanner` + 控制器 | P1 |
| A-DD-T21 | A02 P1；A02-P1-02；PI-07、10 | 含句内“他读到第三章才睡着”的段落、疑似独立标题行、需改名/调整边界的样本 | 运行分章；对疑似标题改名、取消为正文、把普通行设为标题、移动边界；再切回单章；确认保存最终结果 | 句内文字不触发拆分（保持原段落）；独立疑似标题可纠误/改名/合并/切分/调整边界；调整后仍连续覆盖、不切 CRLF/代理对、不丢原文；只保存用户最终核准内容；切回单章时 `chapters` 恰一章、`body=source`、span 全覆盖；确认前无正式写；取消无残留 | 单元 + 控制器 | P1 |
| A-DD-T22 | A02 P1；A02-P1-03；PI-07、10；§11.3 | 首标题前有非空序言（多段/空行），最后一章后还有未归属结尾段的 TXT；可选单独序言模式 | 运行分章，预览默认首章包含序言与尾部结尾；切“单独序言章”；核对源区间、读回章节正文/标题；确认导入后 `chapters/detail` 回读 | 默认首标题前文字连同换行进入首章 `body`（不丢）；单独序言时生成 `序言` 章 span `[0,首标题起点)`，首章 span 从首标题行起；尾部文字归属最后章 span/body；每段保留且仅出现一次；所有 span 连续覆盖 `[0,len)`；保存后读回标题/正文/顺序一致；无 AI/外部调用 | 单元 + 控制器 + 结构替身 | P1 |
| A-DD-T23 | A02 P1/P0；A02-P1-04；PI-07、10 | 无任何标题的 TXT；规则异常/识别失败样本（可用注入使 planner 抛内部异常）；非法 UTF-8 样本；标题但空正文样本 | 无标题运行分章；注入规则异常；非法 UTF-8 导入；标题后无正文导入 | 无标题/识别失败回退单章，默认名“第一章”可改，完整 `body=source` 无丢失；规则异常被捕获为单章回退而非崩溃/丢原文；非法 UTF-8 在读取阶段停止，不可提交、无正式残留；标题后无正文允许空 body 且 title 非空；预览可取消无写入 | 单元 + 控制器 | P1 |
| A-DD-T24 | A02 P1；A02-P1-05/06；T01、N01、N03；PI-07、09、10 | 含两章及以上 TXT；可控结构替身支持失败回滚/重开 | 调整分章后取消；再确认保存成功；重开 `chapters/detail` 逐章核对；再改一章并调序保存新版，回读旧组合；注入“首章写失败”使整单失败 | 调整后取消：`saveNovel` 未调用，原文/章节/版本/引用/待复核数不变；成功保存后重开逐章标题/正文/顺序一致；后续改一章+调序形成新原文版，旧版仍保留原章组合（可回读旧顺序/旧正文）；首章失败时整单回滚无原文/章/绑定/成功回执/事件，本地完整调整保留；无恢复后重复创建 | 控制器 + 结构替身 | P1 |
| A-DD-T25 | A03；T01、T06、T17；PI-08、10、13、14、32 | 已有原文 V1（上章/下章及正文），各章 `Ref`/`local`；结构替身支持 `NEW_ORDER`/版本冲突/未知；草稿服务 | 打开原文加载章节；改名/改正文/新增章/删除确认/取消/移动下章到首位；取消一次移动；自动暂存；保存注入版本冲突与 `NEW_ORDER`；重开恢复草稿；正常保存并重开 | 章节列表按本地顺序，移动保持选中/取消恢复；正文随章、旧版不改；空标题定位阻止；删除/移除先确认，取消不变；`NovelEdit(base=V1, chapters完整有序, removed 缺失旧成员, source=null)` 一次提交；版本冲突/NEW_ORDER 整单不写，保留本地完整调整/顺序/草稿并展示差异/当前稿，不自动合并；成功新原文版+变化章版，未变章复用原版，旧版仍可查；重开仅恢复最近成功暂存、标未保存、版本/待办不增加；保存期间新输入保留 | 控制器 + 结构替身 + DraftCoordinator | P0 |
| A-DD-T26 | A06、A08；T01、T07；PI-04、06、08、13、14、17 | 已有原文 V1（两章）与 V2；两个同名角色 R1（2 版）/R2、场景/道具；脚本草稿；可控结构/命令替身 | 新建脚本选原文 V1 第二章作来源（先读取章列表校验存在）；修改原文到 V2 后重开脚本；再选无效章节/整部来源；填写剧情/动作/对白至少一项；添加 R1 历史版、R2 不用、改选引用/移除；保存注入重名 CHECK、环/非法引用 FAILED | 来源区显示 V1+第二章（`Link.input=章Ref, use=SOURCE, sourceNovel=V1, chapterIndex=正确0起序位`），原文升 V2 不改变旧来源；无效章节本地阻止保存并要求修正、保留脚本内容；名称空/剧情动作对白全空阻止定位；至少一项非空可保存；引用仅提交用户选的具体 Ref/用途（合法历史版允许），不按名称带入 R2、不改写旧引用；重名 CHECK 确认后仅增一版；跨项目/不存在/自引/环返回 FAILED 展示 `cycle`、无版本/引用写入、本地内容保留；不修改原文 | 控制器 + 替身/fixture | P0 |
| A-DD-T27 | A07、A08；T15；PI-04、08、11、13、14 | 已有脚本具体版 S v1/v2；已有角色/场景/道具具体版；结构替身维护唯一 `SHOTS` 全序含三格 | 新建三格（不选脚本）填名称/描述/动作/对白（一格全空）；给一格加对白并选引用/脚本历史版；移动该格到首位并取消一次再确认；保存并重开 | 空白格显示“待补充”而非假内容；不关联脚本仍可保存；每分镜 `TextContent` 的 desc/action/dialogue 正确；脚本关联最多一条 `Use.SCRIPT` 指向所选具体版；其它引用具体版/位置/备注正确；移动保持选中、分镜身份/正文/引用不变，取消恢复原序；保存后显示连续编号 1..n，`ShotOrder` 完整成员+base 正确；成功后重开顺序/对白/引用一致；`Order` 全项目唯一、不另存脚本顺序表 | 控制器 + 结构替身 | P0 |
| A-DD-T28 | A07；T15、C09；PI-11、18 | 全序 [甲,乙,丙,丁]（均当前版），仅甲、丙的当前版 `effective` 含 `Use.SCRIPT → 指定脚本版 S`，乙/丁无；`order.revision=R1`；结构替身支持 `NEW_ORDER`/`STRUCTURE_CONFLICT` 与并发 `correct` 推进 revision（不增版） | 加载顺序，按 S 筛选得命中槽位；交换甲/丙（或移动甲到命中末尾）；取消一次再重做；提交 `saveShots`；另一次提交前使乙的脚本归属经 `correct`/替身变化并推进 revision，再提交旧本地序 | 筛选命中槽位 `[0,2]`，置换后完整顺序为 `[丙,乙,甲,丁]`，乙/丁位置/内容/引用逐项不变，甲/丙只换位置；`ShotOrder(revision=R1, members完整, removed=[], filterScript=S)`，成员 base 为匹配时当前 Ref，已有项不夹带内容修改/新增/复制；OK 只更新顺序/revision，不新增内容版本；并发归属变化/`NEW_ORDER` 返回 `CHECK/STRUCTURE_CONFLICT`，整单不写，旧序不覆盖，本地新序+选中保留并可取消/重读重应用；不保存第二套脚本内顺序表；不增量的 `correct` 也推进 revision 并使旧匹配失效 | 单元 `ShotOrderPlanner` + 控制器 + 结构替身 | P0 |
| A-DD-T29 | A07；T15、N02；PI-11、34 | 已筛选命中快照 `R1/S`；结构替身支持 `HOLD` 详情、读前后修订变化；事件总线可发布 `ORDER_CHANGED`/`CURRENT_CHANGED`/`LINKS_CHANGED` | 筛选读取分镜详情时注入第 2 次 `order` revision 变化；分别在详情读取期间发 `ORDER_CHANGED`/`CURRENT_CHANGED`/`LINKS_CHANGED`；使某详情读取 `FAILED`；再正常筛选 | 读取前后修订不一致/相关事件到达→丢弃旧匹配、generation 递增、提示重读，不用旧匹配提交；旧详情回调迟到不覆盖新结果；详情读取失败时筛选不可用显示原因/重试，不做部分命中置换；重读后重新计算命中槽位；事件订阅只刷新/不自动发写，注销后不再收到；旧会话事件丢弃 | 控制器 + `EditorEventRouter` + 结构/查询替身 + fixture EventBus | P0 |
| A-DD-T30 | A14（P1）、A13；T15、N01；PI-04、08、09、11 | 已有分镜 P1（带正文/动作/对白/具体引用版本），被旧画格引用；`ShotEditorController` 打开全序 | 选中 P1 复制，改副本名称加在 P1 后；修改副本对白/引用（模拟）；不改原分镜；检查保存前身份/引用；保存注入 `ROLLBACK`/成功；成功后重开核对 | 副本本地仅 `DraftId local`、`base=null`、`copiedFrom=P1当前Ref`，不冒用正式 ID；正文/对白/动作/引用具体版本完整复制、复制来源不自动成为制作引用；改副本不联动 P1；保存失败保留原稿/本地副本/待处理修改；保存成功 Core 得新 `AssetId/Ref`、`Binding.local` 绑定副本并选中新副本；原 P1 内容/引用/其他旧引用不变；重开副本独立且引用原素材具体版；撤销/重做复制互不串稿 | 控制器 + 结构替身 + `EditUndoController` | P1 |
| A-DD-T31 | A14（P1）；T15、T01、N07；PI-11、18、08、09 | 已有分镜 P1（被画格/旧版本引用）、P3（无引用）；全序含 P1/P2/P3；Dependency 替身可返回 Usage（含多位置/零引用）/FAILED/UNKNOWN；结构替身支持冲突 | 请求移除 P1：先注入 `usage` FAILED 一次，再 UNKNOWN 一次，再返回 `Usage(revision=u1, users)`；用户看引用方后取消一次，再确认；检查本地移除与保存；保存前使 usage revision 变化/注入结构冲突；再成功保存并重开 | 查询失败/UNKNOWN 停止移除，不改变编排/不删；成功展示引用方/位置，取消不改；确认后加入 `Removal(P1,u1)`，只从本地当前编排移除（顺序连续编号更新），原 P1 内容/历史/下方旧引用不变；保存 `ShotOrder` 的 removed/usageRevision 正确；保存前引用/修订变化→`CHECK/STRUCTURE_CONFLICT` 整单不写，本地保留，重新查询引用方并确认后再提交；保存成功旧画格仍可追溯 P1、只退出当前编排；无引用 P3 也可以查零引用于移除前展示；保存失败保留原稿/待处理修改 | 控制器 + 依赖/结构替身 | P1 |
| A-DD-T32 | A13（P1）；T15、N07；PI-13、14、32 | 编辑会话含分镜 P1/P2/P3、脚本/设定引用、未提交新章/新分镜；`UndoStack`；正式保存替身可成功 | 在分镜/脚本/原文中执行文本字段改动、引用改选、章序/分镜序移动、未提交增删/复制；连续撤销/重做；撤销后改写/新编辑；正式保存成功后再撤销；切换对象/关闭标签/重开；无操作时调用 undo/redo | 可撤销操作按顺序逐步恢复文本/字段/顺序/引用/未提交增删复制；撤销后新编辑清空 redo；撤销/重做不调用正式写接口、不修改正式历史/版本；每次撤销/重做递增编辑序号并标未保存/安排草稿；正式保存后栈保留，再撤销只产生较新序号草稿/未保存，不回滚正式版；无可用操作时 `enabled` 不含 UNDO/REDO、execute 返回 STATE_CONFLICT；切换对象/项目/重开清空操作栈；TextArea 快捷键被路由到应用栈（UI 测试） | 单元 `UndoStack` + 控制器 + UI 冒烟 | P1 |
| A-DD-T33 | A11、A12；T17、N03；PI-08、09、13、14、32 | 已有设定/脚本/分镜（及原文/章节）初始草稿；fixture `DraftService.put` 支持 `HOLD`；草稿读取可控失败/空 | 编辑到第 8 次并成功 `put`（seq8），再输入第 9 次但不暂存，模拟异常退出/`reopen`；打开对象恢复；另测丢弃草稿、恢复时基准已变为新版本、草稿读取失败；参数化原文/章节/设定/脚本/分镜 | `reopen` 后 `DraftService.read` 只恢复最近成功 seq8（不含未暂存 9），恢复后仍标未保存；版本数/引用/待复核数不变；确认保存才增版；丢弃草稿后正式版不变、不再提示该草稿；恢复时若当前正式版/引用基准变化先提示对照，不自动覆盖/改用当前版；草稿读取失败不阻塞打开当前正式版并可重试；手修草稿恢复无 preparation 时保存前先同草稿 `put` 保护资源（若覆盖手修）；迟到 `put` 不覆盖/复活 | 控制器 + fixture/草稿替身 | P0 |
| A-DD-T34 | A12、A11；T17、T06；PI-08、09、13、14 | 已有设定/脚本保存基准 v1；fixture `save` 支持 `HOLD`；DraftService | 第 8 次编辑时点保存，`HOLD` 保存调用等待；等待期间输入第 9 次并快速重复点保存；`deliver` 保存 8 返回 OK；再保存第 9 次；另测保存 8 前已有在途 seq9 `put` | 保存点击冻结 seq8 快照；重复点击保存复用同一 `OperationId`/同一 future，不产生第二个提交；等待期间输入 9 保留在编辑区、仍标未保存；回执 8 OK 后只增一版 v2，基准/版本更新为 v2（含新 `linkRevision`/新身份），不清空 9；随后 `DraftService.put` 9 以新基准（或按 Core 已改绑回执核对）提交，不复活旧稿；保存期间暂停新 put 的策略生效（或已有 in-flight 9 冲突保留输入并重新安排），最终 9 不丢；成功事件只一条；`receipt` 重放同号同内容返回原 Binding 不增版 | 控制器 + fixture（`HOLD`/保存/草稿） | P0 |
| A-DD-T35 | A12、A04/A06/A07；T06；PI-06、08、09 | 已有资产 v1；另路保存/更正引用使当前版变 v2 或 `linkRevision` 变化；fixture `save` 支持 `DUPLICATE`/`NEW_BASE`；`Workbench.confirm` 可控 | 旧基准提交设定/脚本/分镜保存；注入 `NEW_BASE` 得版本冲突；展示差异后取消；再试重定基准（确认）保存；注入 `DUPLICATE` 得 CHECK；用户改内容后确认；另测证据 token 再次变化；测试“重载并放弃本地修改”需确认 | 版本冲突 `CHECK` 保留本地输入/草稿，不覆盖 v2，显示 `differences`+当前稿入口；取消无写入；重定基准需用户确认，新 `OperationId`、base/baseLinkRevision 更新为当前，保留本地内容提交 v3，v2 历史仍在；重名 CHECK 展示 matches，取消保留输入，确认（内容未变）用新 `OperationId`+原 `Evidence` 只增一版；证据变化返回新的 CHECK，旧 token 不可绕过；普通版本/结构冲突不能靠重名 Evidence 跳过；重载当前稿前确认放弃本地，取消则本地保留；`CHECK` 不是 FAILED，不显示已保存 | 控制器 + fixture/fake | P0 |
| A-DD-T36 | A12、A09；T06、C01、N03；PI-09、14 | 已有资产 v1；fixture `save` 支持 `LOST_REPLY`/`ROLLBACK`/`HOLD`；`receipt` 支持 `NO_RECORD/READ_FAILURE`；`pending`/`acknowledge` 可用 | 保存注入 `LOST_REPLY` 得 UNKNOWN；不重提；查 `receipt` 先 `NO_RECORD`、再 `READ_FAILURE`、再原操作成功；保存注入 `ROLLBACK` 得 FAILED；再注入提交后丢回执并重开/`reopen` 从 `pending` 找回 | `LOST_REPLY`→UNKNOWN/PENDING 保留原 `OpKey`/输入/草稿，不新号重提；`NO_RECORD`（外层 OK 内层 UNKNOWN）与 `READ_FAILURE` 均保持待核对；恢复查询 OK 后只应用一次原回执（版本+1、绑定正确、事件一次），交付后 `acknowledge` 成功且重复同值幂等；`ROLLBACK` 确定 FAILED 无新版本，原样同号重放/改内容异号按契约；重开后 `pending` 列出原键并按原号查回，不重复保存；外层查询失败不改变原结论/不触发重提 | 控制器 + fixture | P0 |
| A-DD-T37 | A11、A12；T17；PI-13、14、32 | 已有资产/脚本/设定草稿；fixture `DraftService.put` 支持 `HOLD`；可控调度交错两个 put | 发 seq8 `put` 挂起；随后发 seq9、正式保存或明确放弃；先 `deliver` 晚的 seq8，再观察状态；关闭/切换后旧 put 回调迟到；另测已放弃草稿旧 put 迟到 | 晚到/较早序号 put 成功或失败均不覆盖较新草稿/不把 dirty 置 false、不复活已放弃草稿；界面状态只按最高成功序号更新；放弃后新编辑/新状态不被旧回答清除（旧 consent 不得丢弃新 seq）；跨会话/关闭后回调直接丢弃（可断言无 UI/无重写）；正式保存成功不被迟到 put 改回旧基准；同一草稿/序号同内容重放幂等；不出现重复版/重复成功事件 | 控制器 + `DraftCoordinator` + fixture `HOLD`/草稿 | P0 |
| A-DD-T38 | A11、A12、A01；T17、T18；PI-32、02、09、14 | 编辑对象有未保存修改（草稿已暂存/新输入）；`Workbench.confirm` 可控；保存失败/UNKNOWN 可注入 | 关闭标签/切换项目触发 `requestLeave`：依次选取消；选保存（保存失败、保存成功且有新输入、保存成功无新输入）；选放弃（先取消二次确认、确认后新输入到达）；待核对 UNKNOWN 时尝试关闭；重开恢复草稿 | 取消不改内容仍打开；保存失败/CHECK/UNKNOWN 留在编辑并保留输入；保存成功若仍有新输入再次询问不静默关闭；放弃必须二次确认，`discardConfirmed` 按记录 `LeaveConsent` 次序调用 `discard`，同意后又有新编辑时拒绝丢弃并保留新内容/草稿；UNKNOWN/核对未完不关闭，显示核对入口；草稿恢复后仍标未保存；关闭幂等不触发保存；项目切换目标失败保留原状态 | 控制器 + 草稿/项目替身 + UI/Workbench 假 | P0 |
| A-DD-T39 | A12、A11、A09；C01、T17、T03；PI-09、14、01 | 新稿/已有设定/原文/手修/分镜导入分别产生未交付 `PendingOperation`（保存后提交前崩溃/回执丢失/未 acknowledge）；`reopen` 后新 Session | 每类分别用 `pending(Optional.of(newSession))` 发现；按 `submitted.draft`/`asset`/`batch` 路由定位到对应编辑草稿/导入项；调用 `receipt` 原键；终态后 `acknowledge`；另测查询无记录/失败 | `pending` 记录动作/草稿次序/资产/批次/资源等定位信息足够路由；不另建 A 恢复清单；`receipt` 只查原键，成功/失败终态应用到对应对象一次后 `acknowledge`；查无记录/读失败保持待核对不重提；重复 `acknowledge` 同值幂等/不合法状态报 STATE_CONFLICT 且不改回执；重开不会新增版本/任务/草稿/重复事件；可打开 `Location(EDIT, session, draft=...)` 定位新稿草稿 | 控制器 + fixture/项目替身 | P0 |
| A-DD-T40 | A01、A10、A11；T18、N02；PI-02、34、32 | 同一项目/跨项目两种会话；fixture EventBus 支持发布/去重；旧标签回调可控延迟 | 订阅当前会话主题后切换项目/重开同一项目（新 SessionId）发布旧会话事件；旧查询/保存/预览回调迟到；重放相同事件 id/收到自己操作事件；关闭标签再发事件 | 旧 `Session` 事件/回调被拒绝/丢弃，不改变新项目/新标签；旧会话即使项目 id 相同但 SessionId 不同也丢弃；同一事件 id 不重复业务动作/不触发写；自身操作事件只刷新展示，不重发命令；订阅关闭后无回调更新/幂等；事件订阅失败不阻塞打开/不自动重试写；查询/保存/导入结果均复核 `Query.request`/generation/存活 | 控制器 + `EditorEventRouter` + fixture EventBus/查询 | P0 |
| A-DD-T41 | A01、A04～A10（UI 基础）；PI-32、N07、N08；任务书 §7.1 | JavaFX 21 显示环境；构造 `AssetEditorModule` + 测试 `Workbench`（真实 `FxWorkbench` 或记录型假） | 启动注册 `EditorContributions`：校验导航/工具面板/TabProvider key 唯一、views 恰为 PROJECTS/LIBRARY/EDIT；打开项目页/资料库/新建设定/原文预览等 `Location`；切换标签/工具面板；关闭标签/应用；测关键鼠标/键盘（保存、撤销快捷键、离开三选一） | 注册一次成功且重复 key 失败不部分安装；A 不创建独立 Stage/全局菜单；导航可见条件/目的地符合；标签激活/失活保留编辑内容与草稿状态，工具面板按 supports 创建/关闭；保存/撤销/重做菜单状态来自 `enabled()` 并在执行前复核；关闭幂等释放订阅/预览句柄/定时器，不触发保存；状态文字明确（未保存/暂存/失败/冲突/待核对/只读等），不依赖颜色；FX 线程无阻塞等待 | JavaFX UI 测试 + 真实工作台注册/冒烟 | P0 |

### 2.3 必验场景与需求覆盖核对

| 任务书/SRS 必验项 | 覆盖用例 | 说明 |
| --- | --- | --- |
| T18 关联：切换项目失败保留原项目；资产检索与批量导入部分成功/大量不阻塞；过期查询不覆盖新结果 | A-DD-T01～T05、T09～T11、T17、T40 | 含目标加载失败、同名项目、迟到查询、批量部分失败/取消/大量数据 |
| T01 关联：单章导入、整书编辑、脚本与分镜精确引用；分章六类（A02-P1-01～06） | A-DD-T18～T29 | 单章 P0 与 P1 分章共用 `saveNovel`；脚本/分镜具体 Ref/章节出处 |
| T06、T17 关联：正式保存成功/冲突/回执未知、暂存恢复、保存后又编辑；离开取消保持内容；迟到旧稿不覆盖/复活 | A-DD-T03、T25、T26、T33～T38 | CHECK/UNKNOWN/晚到 put/离开保护覆盖 |
| T02、T12 关联：同图不同准备分别取消/保存；外部手修原稿冲突、损坏图/不可读图，不破坏原稿和共享资源 | A-DD-T07、T08、T12～T16 | 含准备号独立/共享资源保护/手修冲突/坏图/UNKNOWN |
| T15 关联：全局甲乙丙丁仅甲丙命中→调换后丙乙甲丁；结构冲突；P1 复制、移除及撤销重做 | A-DD-T28、T29、T30、T31、T32 | 含不增版 `correct` 并发归属、引用查询失败停止移除 |
| A01～A10、A11～A14 全覆盖 | 见 §2.1/§2.2 | A13/A14 只在 P1 用例 A-DD-T30～T32 |
| N01～N12 中适用项 | 见 §2.4 | 未实测均标“待验证” |

### 2.4 非功能要求（N01～N12）测试/验证分配

| 编号 | A 是否适用 | 对应测试/验证 | 当前状态 |
| --- | --- | --- | --- |
| N01 完整保存 | 适用 | A-DD-T09、T13～T16、T24、T25、T33～T36、T39；注入回滚/丢回执/中断 | 待实现、待验证（未运行） |
| N02 项目隔离 | 适用 | A-DD-T01～T03、T40；双同名项目/旧会话迟到/不可写目录 | 待实现、待验证（部分项目服务需替身/真实 Core） |
| N03 恢复编辑 | 适用 | A-DD-T33、T34、T37、T39；`reopen` + 草稿/pending | 待实现、待验证 |
| N04 离线操作 | 适用 | 全部 A 用例零外部调用断言；断网/无服务配置下完成后端循环（不含 B） | 待实现、待验证（真实 Core 联调待做） |
| N05 外发保护 | A 仅间接（不接触凭据/不外发） | 代码审查 + 确认 A 不注入 CredentialStore、不写日志正文/密钥；错误脱敏用例 T02/T40 | 待验证（A 无真实凭据测试） |
| N06 文件处理 | 适用 | A-DD-T08、T09、T15、T18、T23；非法 UTF-8/伪图/截断/脚本字样作纯文本 | 待实现、待验证 |
| N07 可理解性 | 适用 | A-DD-T03、T06、T07、T31、T38、T41；文字状态/可取消/隐藏颜色 | 待验证（UI 执行） |
| N08 界面响应 | 适用 | A-DD-T09、T10、T18、T41；后台任务/取消/进度/不阻塞 FX；实测首次反馈/完成时间 | 待验证（需原型测量参数） |
| N09 容量边界 | 适用 | A-DD-T04、T09～T11、T17；扩大样本/空间不足/中断/缓存上限 | 待验证（需确定代表性规模） |
| N10 兼容性 | 适用 | A-DD-T09、T18、T25；中文/空格路径、换行保留 | 待验证（双平台联测待做） |
| N11 记录核对 | 适用 | A-DD-T15、T16、T36、T39；原操作回执/版本/交付核对，不虚填 | 待验证 |
| N12 失败诊断 | A 适用部分（Core 错误/无真实服务） | A-DD-T02、T15、T35、T36；错误码/诊断号/安全原因/失败分类，不误报已保存 | 待验证；T16 真实服务由 B/组长 |

---

## 3. 技术验证计划与风险

| 编号 | 事项 | 样例/规模 | 验证方法 | 通过条件 | 失败处置 |
| --- | --- | --- | --- | --- | --- |
| A-DD-V01 | 严格 UTF-8 流式读取/大文件内存与取消 | 合法/非法/GBK/空/BOM；小样（KB）及大样（多 MB，含 CRLF/长行/中文/emoji）；路径含中文空格 | 单元测 `Utf8TxtReader` 全分支；大文件在 `TaskManager` 后台运行记录内存/耗时/取消响应；核对 BOM/换行/字符数 | 非法/空拒绝；合法原文逐字符一致（除首个 BOM）；取消/进度生效；内存有界 | 调大缓冲/分块、修正取消检查点；仍失败降低支持规模并报告组长/需求 |
| A-DD-V02 | 离线分章规则/区间/边界/性能 | 八类标题、句内干扰、序言/尾部、空行、超长行、代理对、无标题/规则异常注入、长文本 | `ChapterSplitPlanner` 单测六类分支 + 属性测试（区间连续覆盖、不切 CRLF/代理对、不丢字符，随机文本）；大文本记录耗时 | 所有样本符合 §3.2.6；区间覆盖证明通过；无 AI/外部调用；长文本可接受 | 修正规则/边界算法；规则异常始终回退单章不丢文；性能不足改分块/优化正则 |
| A-DD-V03 | 图片批量导入/准备释放/句柄与内存 | 合法 PNG/JPEG、伪图/截断/空、改名格式、同图两次准备、大图、多文件批（逐步扩大） | 资源替身计数 `prepare/acquire/release/holds`；导入接口测试；内存/响应测量；取消/失败注入 | 成功项独立保留、失败项不影响；准备/句柄无泄漏；取消停止未提交项；不阻塞 FX | 降低并发/分页/缩略图上限；资源服务异常反馈组长；不虚报成功/百分比 |
| A-DD-V04 | 预览加载/缓存/迟到丢弃 | 同项目多图、不同尺寸/损坏图、快速切换、关闭标签 | 资源替身打开/关闭计数、可控延迟；UI 手工/自动测试 | 只显示当前选择；关闭/切换后所有句柄释放；失败占位可重试；缓存不遮蔽缺图/不超上限 | 调小缓存/取消并发；回退为按需不缓存 |
| A-DD-V05 | 自动暂存间隔/保存交错时序（T17） | 连续输入、停顿、慢 put、保存期间输入、旧 put 迟到、放弃后迟到 | 可控 `UiScheduler` 时钟 + fixture `HOLD`；记录耗时/序号/状态；真实 Core 后再跑 | 最近成功完整稿可恢复；不增版；保存后新输入保留/改绑正确；旧稿不覆盖/不复活；阈值满足目标 | 调整防抖/最大间隔与暂停策略；保存期间暂停新 put；与 Core 核对绑定/冲突语义；不牺牲不丢输入 |
| A-DD-V06 | Core 真实语义联调（草稿/结构/pending/资源） | §11.1 标准夹具 + 真实 Core 项目库；含 `ShotOrder` 草稿、章节组合绑定、未知恢复、同图准备 | 用 A-DD-Txx 参数化到真实 Core；对照 Fake 与真实结果；记录环境/数据 | 契约行为与设计一致；pending/receipt/ack、草稿改绑、结构冲突、资源保护全部可断言 | 若 Core 语义/契约待确认（C-A01～C-A07），记录复现步骤交组长评审，调整 A 内部实现，不私改契约 |
| A-DD-V07 | JavaFX 无头/显示环境 UI 可测性 | 注册/路由/关键控件/快捷键/离开确认 | 本地显示环境跑 UI 冒烟；CI 评估 headless JavaFX/虚拟显示；控制器测试不依赖 UI | UI 用例可通过或有明确记录的环境限制；无 FX 阻塞 | 若 CI 无法运行 UI，将控制器测试作为主门禁并保留手工/本地 UI 证据，不虚报通过 |
| A-DD-V08 | 中文/空格路径与平台兼容性 | 中文及空格路径导入 TXT/图片、重开、预览 | 本地/目标平台手工+自动测试；路径仅作 `Path` | 路径可读写、原文/图像按内容可用 | 路径相关失败交 Core/平台层处理；A 不自行拼路径/绕过授权 |
| A-DD-V09 | 计划步骤可选交接（如组长要求） | `Location.plan/step`、`UpdatePlanService.get/feedback` 替身/真实 | 验证普通编辑不受影响；步骤上下文有效/失效/计划版本变化/`Write.step` 传递/不重复反馈 | 步骤上下文不误用、不推进其他步骤；结果与 Core 一致 | 若组长确定由工作台统一反馈，A 仅保留 `Write.step` 并删减反馈调用 |

**风险与降级**：

| 风险 | 影响 | 预防/验证 | 降级/处置 |
| --- | --- | --- | --- |
| 公共 `test-support` 结构/项目/依赖替身尚未实现 | A 无法仅靠 fixture 覆盖 F05 主流程 | 在 `asset-editor` 测试源集维护符合契约的模块测试替身，接口不降级；请求组长扩展公共 fixture | 先用模块替身推进 A 单测/控制器测试；真实 Core 就绪后必须重跑真实集成，不用替身结果冒充验收 |
| Core 对 `ShotOrder` 草稿/绑定、`list(null)`、ack 责任未明确 | 影响保存/恢复实现 | 列入 `detailed-design.md` §5 C-A01/A02/A05，联调前确认 | 按 Core 实际契约语义在内部协调层适配；若需改公共签名由组长评审，不改冻结契约 |
| JavaFX 长篇 `TextArea`/大量列表性能 | 长文编辑卡顿/内存高 | V01/V04/V07 实测；虚拟化列表、按需加载、单活预览、后台读取 | 限制缓存/缩略图并发/预览尺寸；长文分块展示（仍需编辑能力时用 TextArea 并记录性能）；风险回报组长 |
| 自动暂存/保存交错竞态 | 新输入丢失或旧稿覆盖 | V05/T33/T34/T37 注入交错；DraftCoordinator 序号与暂停策略 | 不把保存回执当清空依据；保存期间暂停新 put；冲突保留输入，交 Core 回执核对 |
| preview 句柄/准备泄漏误删 | 资源占用/共享资源破坏 | T10/T12/T17 计数断言；资源替身打开/释放跟踪 | 严格 try-with-resources/幂等 close/不释放 UNKNOWN 准备；异常时报告 Core 不强行清理 |
| 真实双平台/GUI 测试环境不可用 | UI/兼容性结果不能实测 | 先控制器测试 + 本地 UI 冒烟；记录环境 | 未实测项明确标注“待验证”，不虚报，列入集成待办 |

---

## 4. 开发任务及优先顺序

### 4.1 实现顺序（先 P0 主链路，再异常/P1，再集成）

```mermaid
flowchart LR
    W01["A-DD-W01 工程骨架/装配/UI 贡献"] --> W02["A-DD-W02 项目入口与资产查询"]
    W02 --> W03["A-DD-W03 设定与参考图"]
    W02 --> W05["A-DD-W05 批量导入/手修/预览"]
    W03 --> W05
    W01 --> W06["A-DD-W06 TXT 读取 + 单章/分章算法"]
    W06 --> W07["A-DD-W07 原文/章节编辑"]
    W07 --> W08["A-DD-W08 脚本编辑"]
    W07 --> W09["A-DD-W09 分镜编辑/筛选调序"]
    W08 --> W09
    W02 --> W04["A-DD-W04 DraftCoordinator/SaveCoordinator"]
    W04 --> W03
    W04 --> W05
    W04 --> W07
    W04 --> W09
    W05 --> W10["A-DD-W10 离开保护/pending/事件/线程"]
    W07 --> W10
    W09 --> W10
    W10 --> W11["A-DD-W11 P1 撤销/重做/复制/移除"]
    W10 --> W12["A-DD-W12 模块测试替身/单元/控制器/UI 测试"]
    W12 --> W13["A-DD-W13 真实 Core/app 联调与缺陷修复"]
```

> 依赖不是“全部串行”：W01 后 W02/W06 可并行；W04（草稿/保存基础）应尽早与 W02/W03 并行验证，因为 F04/F05 都依赖它；P1 任务 W11 必须在 F05 P0 主链路与 W10 离开/草稿保护稳定后开始，不得挤占 P0；W13 联调与文档同步在实现后执行。

### 4.2 开发任务表

| 任务编号 | 实现内容 | 所属功能/需求 | 主要类或产物 | 依赖 | 预计用时 | 可验收结果 |
| --- | --- | --- | --- | --- | --- | --- |
| A-DD-W01 | 建立 `asset-editor` 包骨架、`EditorServices`/`AssetEditorModule`/`EditorContributions`；贡献导航/工具面板/`EditorTabProvider`；`UiScheduler`/`RequestToken`；不添加第二窗口/全局状态 | 基础；PI-32；A01、A10 | `editor.app`、`editor.ui.contribution`、`editor.runtime.UiScheduler/JavaFxScheduler/RequestToken` | 父工程/`core-api`/`ui-common` 可用 | 4 h | `AssetEditorModule` 可装配注册 A 的 PROJECTS/LIBRARY/EDIT 视图与两项导航/工具面板；重复 key 失败；无未授权依赖；编译/注册冒烟通过（待实现执行） |
| A-DD-W02 | `ProjectEntryController`/`ProjectListPane`/`CreateProjectPane`：项目 recent/create/open/UNKNOWN 核对；`AssetSearchModel`/`AssetBrowserController`/`AssetDetailPane`：条件、分页、空/失败/迟到/generation；详情/版本/预览入口 | F04 A01、A10；PI-01～04、09、32、34 | `ProjectEntryController`、`AssetSearchModel`、`AssetBrowserController`、`AssetListState/DetailState`、`ProjectListPane`、`AssetBrowserPane`、`AssetDetailPane` | W01；公共接口替身/项目服务接入 | 8 h | 通过 A-DD-T01～T05、T40 的控制器逻辑（用替身）；资料库可分类检索/翻页/详情/版本，迟到丢弃、失败保留旧页（待测） |
| A-DD-W03 | `SettingsEditorController`/`ReferencePickerController`/`PreviewLoader`：设定字段、名称校验、参考图选具体版/等比例预览/解除可取消/重名 CHECK/保存 | F04 A04、A05、A08 准备；PI-04～06、08、13、14 | `SettingsEditorController`、`SettingsEditState`、`ReferenceSlot`、`ReferencePickerController`、`PreviewLoader`、`SettingsEditorPane`、`ReferencePickerPane` | W02、W04（保存/草稿基础） | 8 h | A-DD-T06～T08、T17 通过；设定可新建/修订同名确认、参考图关联/改选/解除与预览失败占位，保存失败保留输入（待测） |
| A-DD-W04 | `DraftCoordinator`/`DraftState`/`SaveCoordinator`/`SaveAttempt`/`PendingCheck`：DraftId/编辑序号/自动暂存防抖/恢复/保存四态/CHECK 确认/UNKNOWN 核对/绑定改绑/确认交付；`EditCodec` 抽象 | 共享；F04/F05 A11、A12；PI-08、09、13、14、32 | `DraftCoordinator`、`DraftState`、`SaveCoordinator`、`SaveAttempt`、`PendingCheck`、`EditCodec`、`PendingRecoveryCoordinator` | W01；Core 草稿/保存接口可用 | 12 h | 通过 A-DD-T33～T39、T37/T38 核心状态机；T17 暂存/恢复/新输入保留、回执未知原号核对、旧 put 不覆盖/复活（待测） |
| A-DD-W05 | `ImageImportController`/`ImageImportPane`/`HandEditController`/`HandEditPane`：批量模式/逐项 prepare/格式确认/独立操作/结果四态/取消剩余/准备释放/pending 恢复；手修目标基准/可选引用/无变化/冲突/UNKNOWN/准备保护 | F04 A09；PI-05、07～09、12、13、33 | `ImageImportController`、`ImportBatchState/ImportItemState`、`HandEditController`、`HandEditState`、`ImageImportPane`、`HandEditPane`、`EditorJobTracker` | W03、W04 | 12 h | A-DD-T09～T16 通过（替身/fixture）；部分成功/取消/格式差异/手修冲突/未知/孤儿准备保护符合契约；界面逐项可见（待测） |
| A-DD-W06 | `Utf8TxtReader`/`ChapterSplitPlanner`/`TxtImportController`：严格 UTF-8 流式读取、BOM、进度/取消、单章 P0 导入预览；P1 独立标题行规则/span/序言/未归属/纠误调整/回退单章/取消无残留 | F05 A02（P0/P1）；PI-05、07、10、33 | `Utf8TxtReader`、`ChapterSplitPlanner`、`SplitProposal/TitleMatch`、`TxtImportController`、`NovelImportPane` | W01；W04（保存） | 8 h | 单元 + A-DD-T18～T24 通过；六类分章分支、非法 UTF-8/空文件、取消无写入、规范区间全覆盖（待测） |
| A-DD-W07 | `NovelEditorController`/`NovelEditorPane`：加载原文/章节、章节增删改名调序校对与确认移除、`NovelEdit` 构建/保存/冲突/绑定改绑（首导切换后续编辑） | F05 A03；PI-08、10、13、14、32 | `NovelEditorController`、`NovelEditState`、`ChapterDraft`、`NovelEditorPane` | W04、W06 | 8 h | A-DD-T25、T33～T35（Novel 部分）通过；整书一次提交、章序/正文正确、冲突保留完整调整、旧版可查（待测） |
| A-DD-W08 | `ScriptEditorController`/`ScriptEditorPane`：脚本字段、原文具体版/章节选择、引用选择/备注/改选移除、校验、保存与草稿 | F05 A06、A08；PI-04、06、08、13、14、17 | `ScriptEditorController`、`ScriptEditState`、`ScriptEditorPane`、`SourceSelection` | W03、W04 | 5 h | A-DD-T26、T33～T35（Script 部分）通过；来源旧版保持、引用具体版、非法章节/空内容阻止、环/跨项目错误展示（待测） |
| A-DD-W09 | `ShotEditorController`/`ShotFilterMatcher`/`ShotOrderPlanner`/`ShotEditorPane`：全序读取/选中/正文与引用/可选脚本；筛选读取/命中槽位置换/提交/冲突/迟到；`ShotOrder` 草稿与保存；基础复制/移除 P1 拆到 W11 但 P0 编排先完成 | F05 A07、A08；PI-04、08、11、13、14、34 | `ShotEditorController`、`ShotEditState/ShotOrderSnapshot/ShotFilterMatch`、`ShotFilterMatcher`、`ShotOrderPlanner`、`ShotEditorPane` | W04、W08；结构/查询替身 | 10 h | A-DD-T27～T29、T33～T35（Shot 部分）通过；示例 [丙,乙,甲,丁] 正确、非命中位不动、结构冲突保留本地/不写（待测） |
| A-DD-W10 | `PendingRecoveryCoordinator`/`EditorEventRouter`/`LeaveCoordinator`/离开三选一/会话切换清理/事件按需重读与注销/线程与迟到丢弃整合；`PlanStepHandoff` 可选基础 | 共享；A01、A10、A11、A12；PI-02、09、14、32、34 | `PendingRecoveryCoordinator`、`EditorEventRouter`、`LeaveConsent`、`EditorDialogs`、各 Tab `requestLeave/discardConfirmed/close/activate/deactivate`、`PlanStepHandoff` | W02～W09 主链路 | 8 h | A-DD-T38～T41、T03/T37 通过；离开/恢复/事件/旧会话隔离/计划步骤上下文符合设计；无自建主窗口/全局菜单（待测） |
| A-DD-W11 | P1 A13 撤销/重做 + A14 复制与安全移除：`EditUndoController`/`UndoStack`/`UndoCommand`、`ShotCopyRemoveController`、`DependencyService.usage` 确认流、引用方展示、移除冲突重查；撤销命令覆盖文本字段/顺序/引用/未提交增删复制，设定字段与参考图选择复用同一命令栈 | F05 A13、A14；F04 设定字段/参考图；PI-18、11、08、09、13 | `EditUndoController`、`UndoStack/UndoCommand`、`ShotCopyRemoveController`、对应 UI 动作/确认面板 | W07、W09、W10；P1 排期确认 | 8 h | A-DD-T30～T32 通过；复制独立身份/引用副本不串稿，移除前 usage 查询失败停止/确认只移出编排、历史保留；撤销重做仅本地草稿（待测） |
| A-DD-W12 | 测试替身与测试实现：`asset-editor/src/test` 的 `UiScheduler` 假、`ProjectFlowDouble`/`StructureFlowDouble`/`DependencyFlowDouble`/`PlanFlowDouble`、夹具数据（TXT/图片）、单元与控制器/UI 冒烟测试；记录实测/未测/环境 | 全部需求及 N01～N12；A-DD-T01～T41 | 测试源集与 JUnit 测试套件、测试数据目录、测试报告（如实记录） | W01～W10；部分 W11 | 10 h | 所有 P0 单元/控制器用例可运行并按预期断言；真实 Core 未接入项明确标待验证；不修改公共 `test-support`；不虚报通过 |
| A-DD-W13 | 真实 Core/app 联调、T 场景验证、缺陷修复与文档同步（对 `detailed-design.md`/`verification-and-plan.md` 更新实现变化/实测结果） | 全部 A 需求；T01/T02/T06/T12/T15/T17/T18 的 A 部分；§5 C-A 关闭 | 集成测试记录、缺陷修订、设计文档更新、PR 说明 | W12；Core/app 可用；组长评审 | 10 h | 真实 Core 下 P0 主链路与关键异常/恢复用例通过或有明确未实测记录；待确认项关闭/留痕；设计/测试文档同步；不修改冻结公共契约 |

**工时汇总**：P0 主链路 W01～W10、W12 约 85 h；P1 W11 约 8 h；联调 W13 约 10 h；合计约 103 h（可按实际并行/复用组件调整，不将工时当验收标准）。先交付 P0 最小完整主链路：项目入口→资产浏览→设定/参考图→批量导入/手修→TXT 单章/整书→脚本→分镜→草稿/正式保存/恢复/离开保护；P1 在 P0 可用后追加。

### 4.3 里程碑（建议，实际节点由组长通知）

| 建议日期 | 里程碑 | 产物/完成标准 |
| --- | --- | --- |
| 12 月 24 日 | 详细设计初稿提交/首轮评审 | 本目录两份 Markdown；待确认项交组长；未运行项如实标注 |
| 12 月 25 日 | 进入正式编码；P0 骨架与共享草稿/保存基础 | W01、W04 及 W02/W06 并行推进；能编译/注册 |
| 12 月 26～30 日 | P0 资产管理 + 原文/章节 + 脚本 | W02～W07 主体；F04 与 A02/A03 控制器用例通过（替身/fixture） |
| 12 月 31 日～1 月 3 日 | P0 分镜/筛选、手修/批量完善、离开/重读 | W05、W09、W10；T01/T02/T12/T17/T18 相关控制器场景设计执行 |
| 1 月 4～5 日 | P1 撤销重做/复制/移除与模块测试补齐 | W11、W12；P1 不挤占 P0；测试报告如实记录 |
| 1 月 6～7 日 | 真实 Core/app 联调、缺陷修复、文档同步 | W13；P0 主链路/异常链路联测；待确认/风险关闭或留痕；PR 更新实测状态 |

> 里程碑为设计建议，不表示已经完成或测试通过；实际节点与范围裁剪以组长通知和评审记录为准。P2 不列入本计划，不提前实现。

---

## 5. 待组长确认事项

以下与 `detailed-design.md` §5 对应，涉及公共实现口径而非 A 自行可决；编码前/联调前请组长确认，A 默认设计假设已写入正文，若确认不同则只改内部实现/测试断言，不改冻结契约（需改公共接口时另行评审）：

| 编号 | 事项 | 需确认内容 | 当前设计默认/影响 |
| --- | --- | --- | --- |
| C-A01 | `DraftService.list` 不指定 asset | 是否以 `asset==null` 表示含未建稿；公共 Fake/真实 Core 何时支持 | 默认 `null`；若否则需新增查询约定（涉及公共契约，需组长评审） |
| C-A02 | 分镜综合草稿 | 完整 `ShotOrder` 作为 `Edit` 暂存时 `DraftHead.base=null` 是否支持；成员 `Binding.local` 改绑/清除草稿规则；是否要求已有分镜正文单独使用 `AssetEdit` 草稿 | 默认单 `DraftId` 存 `ShotOrder`；若 Core 要求拆分，A 调整 `DraftCoordinator`（不影响公共签名）并重跑 T33/T34/T17 |
| C-A03 | 原文“非空”与控制字符 | 仅空白/BOM 是否拒绝；NUL 等控制字符是否允许 | 默认去 BOM 后 `isBlank()` 拒绝；其他字符保留纯文本显示；若需更强过滤补本地校验 |
| C-A04 | 首导 `ChapterEdit.body` 与 `original Span` 关系 | body 是否必须等于 span 源文（含标题行）；序言并入首章/独立序言章时 body 与 span 的校验口径 | 默认 `source` 全文保留、span 连续覆盖全源、`body` 分离标题行（首章含序言）；若 Core 要求 body==span 文本，需调整分章预览/测试断言（不改契约） |
| C-A05 | `acknowledge` 交付责任 | 正常返回终态/`CHECK` 是否由 A 调用 acknowledge；是否由工作台/app 统一确认；`CHECK` 作为 `seen` 是否合法 | 默认 A 在各终态已落实后调用、失败不改结果；若 app 统一代行需避免重复/STATE_CONFLICT |
| C-A06 | 手修 `AssetEdit.preparation` 与草稿保护 | 草稿已建立保护后仍传 live `preparation` 的合法性；恢复无 prep 保存是否必须先同草稿 `put`；扩展名差异确认是否无需 Core 标志 | 默认 live 可传；恢复先 `put` 同草稿当前次序再 `save`；扩展名差异 A 提示确认。若 Core 校验不同需调整 HandEditController |
| C-A07 | `ImportImage.formatSeen` 无差异值 | 无扩展名差异时应传 `false` 还是 `true` | 默认无差异 `false`，差异确认后 `true`；仅改 A 构造/测试断言 |
| C-A08 | 计划步骤事实反馈 | A 手工步骤入口是否只传 `Write.step` 还是也发 `feedback(STARTED/FAILED/CANCELLED)`；`SAVED` 不重复推进 | 默认可选 `PlanStepHandoff` 支持 `get`/`Write.step`/必要 STARTED，计划视图统一时 A 仅传 `Write.step`；联调前确认 |
| C-A09 | 保存后撤销栈 | 正式保存成功后是否保留本会话撤销栈（默认保留，后续撤销产生新序号草稿）还是清空 | 默认保留；若清空则调整 A13 验收断言/实现 |
| C-A10 | 项目切换/导航调用次序 | `ProjectService.open` 内部 `prepareLeave`/标签关闭/新会话发布顺序；A 成功后是否主动 `Workbench.open(LIBRARY)` 或由 app 路由 | 默认 A 在 `open` OK 后请求打开资料库，失败保留旧状态；联调确认避免递归/双导航 |

> 上述事项均不阻塞按当前设计进行模块内部编码（除了需要 Core 公共语义的联调测试）；确认结果、实测记录与设计变更需同步到本文和 `detailed-design.md` 版本历史，不将未测项误标为通过，不将 P2 纳入交付。
