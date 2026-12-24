# PanelWeft 模块 A 测试设计与实现计划

**模块**：Maven `asset-editor`（`org.panelweft.editor`）　**负责人**：模块 A 负责人（杨允喆）

**正式版本**　v1.0　**冻结日期**　2026-12-24　**原作者**　杨允喆　**统一定稿**　组长

**基线**：SRS v1.1；概要设计 v1.0；公共接口契约 v1.0；《PanelWeft 详细设计阶段任务书》v1.0；组长详细设计/测试计划 v1.0（`docs/detailed-design/core/`）；`docs/detailed-design/asset-editor/detailed-design.md` 正式 v1.0。

**版本历史**　前两行为模块 A 的独立稿次，正式版采用全组统一编号。

| 日期 | 版本 | 说明 | 作者 |
| --- | --- | --- | --- |
| 2026-12-24 | 分册 v1.0 | 初稿：测试分层、用例与开发任务。 | 模块 A 负责人 |
| 2026-12-24 | 分册 v1.1 | 按 PR #8 评审 A-D01～A-D09 修订：按真实夹具能力拆分可执行与待联测；补 A-D02/A-D03/A-D04 对应用例；统一 JDK 21/JavaFX 21/Maven Wrapper；对齐 DecodeBudget/J23/J24；重算工时与 D1～D11 排期；已确定语义移出待确认清单。 | 模块 A 负责人 |
| 2026-12-24 | 正式 v1.0 | A-R01～A-R03 在 T35、T42～T45、V09/V10 中补计划退出、失效、重确认和原稿重存的断言，按 J19、J20 校准章版组合。 | 组长统一定稿 |

> 本文所有测试均为**设计与计划**，尚未编写测试代码、未执行、未取得运行结果。文中“预期结果”是准备实现的断言，不是已通过的测试证据；真实 Core、真实 JavaFX、真实进程恢复、事务/验环/影响传播及双平台结果均标“待验证/待联测”。A 不测试模块 B 的生成/排版/导出，不调用真实外部服务或真实凭据。

---

## 1. 测试范围与环境

### 1.1 测试范围与分层

| 层 | 范围 | 被测对象/替身 | 目的 |
| --- | --- | --- | --- |
| 单元测试（纯 Java，无 JavaFX） | F05-A1 严格 UTF-8 受控读取/限额、F05-A2 分章规则/区间、F05-A3 槽位置换、`ShotOrderPlanner`、`ChapterSplitPlanner` 边界调整、`saveNovelDecision` N/M/B/C 判定、`DraftState` 序号/冲突/交付状态、`UndoStack` | 输入为 `String`/`InputStream`/临时文件/不可变状态模型；不依赖 Core 实现 | 验证算法正确性、边界、异常输入、不丢原文、不切代理对/CRLF、超限不截断 |
| 控制器/流程测试（无 JavaFX 或可手动推进 `UiScheduler`） | 项目入口、资产查询分页、设定/参考图、批量导入、手修稿、原文/章节、脚本/分镜、草稿/保存、pending 恢复、计划步骤交接、事件刷新、离开保护、撤销重做 | 生产公共接口 + 现有 `InMemoryContractFixture`（真实能力范围内）或模块测试源集契约替身（与生产同签名/参数校验/Result）；`Workbench`/`UiScheduler` 可控替身 | 验证四态分支、失败/延时注入、迟到响应、会话/请求隔离、调用次数/准备释放/回执/事件/草稿断言 |
| JavaFX UI 测试 | 贡献注册、`Location` 路由、标签激活/失活/关闭、线框关键状态、离开三选一、计划上下文阻断、撤销快捷键、按需缩略图与 FX 心跳 | 真实 JavaFX 21 + 测试用服务替身 + 工作台注册；本地显示环境；CI 无显示时按环境能力单独标注 | 验证控件行为、FX 线程规则、状态文字、无自建主窗口、保存/撤销菜单状态 |
| 真实 Core/app 联调（后续，分批接入） | 真实 SQLite/资源目录/独占恢复/事务/草稿下界与改绑/候选/计划；J19～J24、T01/T02/T06/T12/T15/T17/T18 的 A 部分 | 组长提供的真实 Core + app 装配/临时项目库；不可用替身替代真实进程恢复、事务、验环、影响传播、DecodeBudget 证据 | 验证契约真实语义与跨模块集成；记录环境、输入、步骤、结果、失败处置 |
| 真实服务/跨平台（不在 A 主责） | T16 真实图像服务/凭据；PNG/PDF 输出 | 由 B/组长牵头；A 只确认编辑端离线可用、无密钥、无外发 | A 不调用真实外发，不伪造 T16 结果；平台打包验证按组长安排配合 |

### 1.2 现有测试支撑事实（按真实夹具能力分层）

仓库 `test-support` 的 `InMemoryContractFixture` 只支持**文本资产子集**与部分平台能力；未实现/未支持的方法或注入组合必须显式报告测试配置错误，不得默认成功，也不得把模块自建替身或模拟 `reopen` 当作真实 Core/真实进程证据：

| 接口/方法 | 真实夹具现状（核对自当前 `test-support`） | A 测试使用方式与边界 |
| --- | --- | --- |
| `ProjectService.recent/current/pending/acknowledge` | 已实现；`pending` 需非空会话，`acknowledge` 校验会话/项目 | 可直接验证资产类 pending 的查询/确认；创建作用域 `pending(Optional.empty())` 不支持 → 项目替身/真实 Core |
| `ProjectService.create/open/creation/close` | 当前抛 `UnsupportedOperationException`（`open` 用 `reopen` 模拟；`open` 仅支持 `UNTRUSTED` 注入） | 项目创建/交接/creation 用模块测试源集 `ProjectFlowDouble`（实现完整 `ProjectService`、可控 UNKNOWN/失败）；真实交接/恢复/事务必须真实 Core/app 联测；`reopen` 只模拟换会话，不证明真实进程恢复 |
| `AssetQueryService.search/summary/detail/versions` | `search/summary/detail/versions` 已实现；`search` 支持 `EMPTY/READ_FAILURE/HOLD`；`versions` 按 fixture 行为 | 检索/分页/详情/版本读取可直接使用；真实 Core 验证完整引用/历史/问题数据 |
| `AssetCommandService.save` | **仅文本资产** `CHARACTER/SCENE/PROP/SCRIPT/SHOT`（`TEXT_KINDS`），不支持 FRAME 手修、SOURCE 引用（抛 unsupported）、NOVEL/章节、页面/换图；支持注入 `ROLLBACK/LOST_REPLY/HOLD/CRASH_BEFORE_COMMIT`；**不支持** `DUPLICATE`/`NEW_BASE` 注入（重名需已有同名数据触发，版本冲突需另一次保存推进当前版；`HOLD` 只挂通知发布，**不延迟 `save` 响应**） | 设定/脚本纯文本保存、重名 CHECK、回滚/丢回执/提交前崩溃可用 fixture；手修/整书/分镜编排/需要延迟保存响应/真实冲突改绑 → 模块 `ImageSaveFlowDouble`/`StructureFlowDouble`/`DelayedSaveDouble` 或真实 Core；不以 fixture 第窄范围限制正式业务 |
| `AssetCommandService.importImage/receipt` | `importImage` 已实现（PNG/JPEG，支持 `ROLLBACK/LOST_REPLY/HOLD/CRASH_BEFORE_COMMIT`），支持 `NO_RECORD/READ_FAILURE` 的 `receipt` 注入口 | 批量导入/回执核对/未知可用 fixture（不含 DraftMark，`Write.submitted=null`，夹具不校验 `submitted` 可另用捕获线程替身断言参数）；真实事务/恢复需真实 Core |
| `DraftService.list/read/put/discard` | `list` 支持 `asset==null` 过滤（含未建稿）；`read/discard` 已实现；`put` **仅文本 `AssetEdit`**，支持 `HOLD` 注入（HOLD 延迟 put 完成）；**不支持** `NovelEdit`/`ShotOrder`/`FRAME` 草稿（抛 unsupported） | 文本设定/脚本草稿与 T17 交错/恢复/迟到测试用 fixture；整书/分镜两类草稿/手修草稿用模块 `StructuredDraftDouble` 或真实 Core；`list(null)` 语义已由评审确认，真实 Core 仍需回归 |
| `ResourceService.prepare/inspect/acquire/release` | 已实现；`acquire` 支持 `MISSING_FILE/RESTORED_FILE` 注入；`prepare` 按真实 PNG/JPEG 解码并校验坏图/伪装/格式差异；无 `DecodeBudget`/并发额度/J23/J24 行为 | 批量导入/手修准备/预览/缺失图/释放/同图准备用 fixture + 模块资源计数替身；`DecodeBudget`/大图超限/并发 `RESOURCE_BUSY` 必须真实 Core 联调（J23/J24）并用资源替身测 A 的失败呈现/句柄释放 |
| `StructureService.chapters/saveNovel/order/saveShots/reorderPages` | **当前不可用**（`Unavailable fake` 抛 unsupported） | A 测试源集 `StructureFlowDouble` 实现完整接口/参数校验/Result、支持 N/M/B/C/冲突/回滚/新成员移除/事件记录，仅用于控制器逻辑与 A 侧断言；真实 Core 联调必须替换并重跑，不能用替身证明事务/验环/影响传播 |
| `VersionService`、`DependencyService`、`UpdatePlanService` | **当前不可用** | `DependencyFlowDouble` 验证 A14 `usage` 查询/失败/修订冲突；`PlanFlowDouble` 验证 A-D02 `get/feedback` 失效阻断/STARTED/READY_TO_ACCEPT/未知核对；真实计划状态机/版本切换/恢复联调由组长/真实 Core 验证 |
| `TaskManager`、`EventBus` | 已实现内存版（Job 状态/取消/协作取消检查；EventBus 串行回调/去重/会话过滤/异常隔离） | 作业取消/事件订阅注销/自身操作不重复触发；真实线程竞争、迟到 FX 更新、事件漏发重读用真实 app/UI 测试 |
| `CredentialStore`/`PlatformService`/`CandidateService`/其他 | A 不注入/不调用；不编写 A 测试 | — |
| `FixtureState.next` 支持注入 | `AssetQueryService.search`: `EMPTY/READ_FAILURE/HOLD`；`AssetCommandService.receipt`: `NO_RECORD/READ_FAILURE`；`AssetCommandService.save/importImage`: `ROLLBACK/LOST_REPLY/HOLD/CRASH_BEFORE_COMMIT`；`DraftService.put`: `HOLD`；`ResourceService.acquire`: `MISSING_FILE/RESTORED_FILE`；`ProjectService.open`: `UNTRUSTED` | 每个测试明示注入方法/组合；**未列出的组合（如 `save/NEW_BASE`、`save/DUPLICATE`、`save/HOLD` 延迟响应、结构/计划注入）不得写成 fixture 可执行**；未定义组合是测试配置错误；需额外注入时在模块测试源集自己的替身实现 |
| 计数/事件断言 | `fixture.events(session)`；`inspect(project)` 返回 `versions/issues/adopted/holds/calls/candidates/successReceipts`；当前 `issues` 恒 0（未实现依赖问题） | 断言版本/成功回执/资源占用/事件数；问题/计划/章版/影响相关断言只在真实 Core 或标明替身的集成测试做，不在 fixture 上把恒 0 当通过 |

> `test-support` 由组长维护；A **不修改公共 `test-support`**。模块 A 测试源集替身放在 `asset-editor/src/test/java/org/panelweft/editor/support/`，实现与生产相同的公共接口/参数校验/Result；其名字带 `Double`/`Fake` 仅用于测试。真实 Core 可用后同一用例参数化/替换到真实 Core，迁移与结果记入测试报告。**模拟 `reopen` 与自建替身不能证明真实进程恢复、事务、验环或影响传播正确。**

### 1.3 测试环境与工具

- 构建：使用仓库统一 JDK 21、JavaFX 21 与 Maven Wrapper（`.\mvnw.cmd`），按组长确认的工程配置执行；不在文档中固化个人 JDK、IDE 或本机特定 Maven 路径。当前未运行构建/测试，环境可用性待验证。
- 测试框架：JUnit Jupiter（父 POM 管理）；控制器测试尽量不依赖显示环境；JavaFX UI 测试使用真实 JavaFX 21（无头/虚拟显示条件待确认，失败按 V-A06 记录，不虚报）。
- 夹具数据：
  - 文本：合法 UTF-8（多段、CRLF/LF/单独 CR、BOM、首标题前序言、尾部未归属、八类标题、句内“第三章”、空行、超长行、代理对如 emoji、中文/空格路径）；超配置限额大文件；
  - 非法文本：非法 UTF-8 字节 `0xFF`、GBK 编码中文、空文件、仅空白/BOM 文件、截断多字节序列；
  - 图片：合法 PNG、合法 JPEG、合法 PNG 改名 `.jpg`、文本改名 `.png`、截断 PNG、空文件、大尺寸/超限图片（J23 样例：零宽、超长边、像素越界、乘加溢出、截断头、单图估算超过总额、恰好达标边界）；同内容不同文件名/两次准备；同项目同类同名项；
  - 项目/资产：两个同名项目、各含同名角色不同外貌；标准项目使用组长最终标准夹具数据；A 的原文/章节（含书 1 [上 1,下 1]、书 2 [上 1,下 2]、独立切章/恢复等 J19/J20 初态）/脚本/分镜测试用本地夹具构造对应 `NovelContent/TextContent/Link` 数据；
  - 计划：`READY/RUNNING/AWAITING_ACCEPTANCE/BLOCKED/DONE/WAITING` 步骤、不同计划修订、目标失效、前置不满足、开始/保存/反馈未知等可控状态。
- 所有测试零外部网络/零真实凭据/零真实付费调用；不把完整正文、原图、凭据或未脱敏堆栈写入断言/日志。

---

## 2. 测试用例表及 SRS/PI/T 追踪

> **通用规则**：每个用例在新 `ContractFixture`/新会话重置后独立运行；涉及 UI 的用例注入可控 `UiScheduler`；“事件数”按 `fixture.events(session)` 或模块事件记录按会话/主题/操作计数；正式记录断言优先看 `Receipt/Binding`、`detail/summary`、`inspect`、`DraftService.read`、资源打开/释放计数，不只断言提示文字。表中“预期结果”均为**设计断言**，未执行；层级列为“可直接用公共夹具 / A 控制器替身 / 真实 Core 集成 / 系统或平台验收”的具体边界。

### 2.1 F04 创作资产管理用例

| 编号 | 关联需求及 T/PI | 前置数据 | 步骤或故障注入 | 预期结果及可断言状态 | 测试层级/替身与执行边界 | 优先级 |
| --- | --- | --- | --- | --- | --- | --- |
| A-DD-T01 | A01；T18、N02；PI-01、02、03、04、32、34 | 两个同名项目（不同 ProjectId）、各有一个同名角色但描述不同；`ProjectFlowDouble`/真实 Core | 创建/打开 A，切到 B，修改 B 角色，切回 A；A 期间发延迟列表查询；B 打开失败（目标预检/载入失败） | 工作区/列表只显示当前项目；同名项目按完整 ProjectId 区分；A/B 描述互不影响；B 失败停在 A（上下文/选择/未保存内容保留）可重试；A 迟到列表不覆盖新页；旧会话事件不应用；A 不重复 `Workbench.open`、不递归打开 | 控制器+`ProjectFlowDouble`；真实 Core/app 联调交接/迁移失败（J01～J03/J22）；UI 冒烟 | P0 |
| A-DD-T02 | A01；T18、N01、N03；PI-01、09 | 已有活动项目 A（可有未保存草稿）；新目录 B；`ProjectFlowDouble` 支持 `create` OK/UNKNOWN/FAILED、`creation` 返回 `Result<Lookup>`、`current`/`recent`；`Workbench.confirm` 可控 | 在 A 编辑时创建 B 并自动打开；双击创建按钮；注入一次 `create` UNKNOWN；重试核对（外层 OK 内层 OK/FAILED/UNKNOWN）；对 B `creation` 成功但目录/项目身份异常；名称空白/目录无权；取消交接/目标 B 失败 | 空白名称本地定位无调用；双击同 `ProjectId`/`OperationId` 只一次；UNKNOWN 保留表单/ID，不重新创建；`creation` 外层 OK 内层 Receipt 经 `recent/open` 取真实 ProjectInfo，再在**创建作用域 `Optional.empty()`** 交付确认；内层 FAILED/CHECK 按原状态确认并允许新号；内层 UNKNOWN/查无记录保持待核对；自动打开时 `previous` 用实际 A 活动 Session（仅无活动项目为空），app 协调离开/取消/失败保留 A 工作区；B 成功后列入可选且不重复 | 控制器+`ProjectFlowDouble`；真实 Core/app 创建索引/creation/交接失败（J01～J03/J19/J22）；UI 冒烟 | P0 |
| A-DD-T03 | A01、A11；T18、T17；PI-02、32、13、14 | A 有未保存编辑（草稿已暂存/未暂存各一），B 可打开；`Workbench.confirm` 可控；`ProjectFlowDouble` 可控取消/失败/UNKNOWN | 在 A 切到 B：依次取消、保存失败、保存成功仍有新输入、放弃二次确认、B 打开失败、B 打开结果 UNKNOWN（检查 current/app 交接状态）；观察 `prepareLeave`/`requestLeave`/`discard` | 取消保持 A 内容/选择；保存失败/CHECK/UNKNOWN 留在 A 且输入/草稿仍在；保存成功仍有新输入再次询问；放弃只按同意序号 `discard`；B 失败/UNKNOWN 时 `current()` 未发布目标则保留 A、不自行建会话/不查 open 的 `pending/creation`；成功切换后旧标签/订阅/预览释放，A 数据不入 B | 控制器+`ProjectFlowDouble`+草稿/Workbench 假；真实 Core/app 交接/失败回滚（J18/J22）；UI 冒烟 | P0 |
| A-DD-T04 | A10；PI-03、04；T18、N08、N09 | 当前项目有超过 `limit` 的资产摘要，名称排序稳定；fixture `search` 支持 `EMPTY/READ_FAILURE/HOLD` | 首次检索/翻页；`EMPTY`；`READ_FAILURE`；`HOLD` 挂起首/后页后改变条件/新请求再 `deliver`；翻页 revision 过期（`STALE_QUERY`） | 首批 `offset=0, revision=null`；后页沿用同 `Query.request`/条件/`revision`/`nextOffset`；末页 null；EMPTY=OK 空列表与 FAILED 不同；失败保留旧页+失败条；迟到旧结果不覆盖新条件/新页；STALE_QUERY 从头读；同名按 AssetId 分行；无重排/重复项 | 控制器+fixture `search`（真实支持）；真实 Core 验证大数据/排序/分页 | P0 |
| A-DD-T05 | A10、A08 准备；PI-03、04；T18、N02 | 同名同类型/大小写不同/停用/失效/多版本资产；fixture 资产数据可准备 | 按类型/名称片段（含空白/清空）；切换 `includeDisabled`；查 `versions`（MANAGE/SELECT）；读摘要/详情；切换项目后旧查询迟到 | 名称比较大小写不敏感且非正则；空白片段取消过滤；默认隐藏停用、显式可查；摘要当前版号/版本总数独立于分页筛选；详情按确切 Ref，不用当前版冒充历史；版本 `inUse/Ability/Access/Origin/Note` 原样展示；空/失败/迟到同 T04 | 控制器+fixture（文本资产范围）；真实 Core 验证完整资产/问题/版本历史 | P0 |
| A-DD-T06 | A04；T18、N07；PI-04、06、08、13、14 | 已有角色“小安”v1（外貌圆形）；再登记一个同项目同名角色数据；fixture 文本 save 可用并自动在同名时返回 CHECK；版本冲突用另一次成功保存推进基准；`ROLLBACK` 注入可用 | 新建同名角色保存（不用注入，靠同名数据触发 CHECK）；取消一次再确认；修改目标角色描述保存；另一次保存/替身推进基准后提交旧基准；名称空白/类型非法 | 空名称本地定位无调用；同名返回 CHECK 展示 matches，取消保留输入无新版本；确认用新 `OperationId`+`Evidence` 只增一版且原角色不变；`ROLLBACK` 确定失败保留输入/无新版本；类型创建后不可改；保存成功 `Binding`/`summary` 版本号/总数一致；`detail` 描述正确 | 夹具文本 save（同名/ROLLBACK/重放可直接）；`NEW_BASE` 版本冲突场景用**第二次保存**或模块 `SaveFlowDouble`（不声称 fixture 支持 `NEW_BASE` 注入）；真实 Core 验证 Evidence/版本冲突/绑定（J04/J05） | P0 |
| A-DD-T07 | A05、A08；T18、T02、N06/N07；PI-04、05、08、13、14 | 当前项目图片素材 I1 v1/v2、I2 v1；设定 S1/S2；同一图片关联两份设定；fixture 资源/文本 save 可用 | 为 S1/S2 选 I1 v1 保存；S1 改选 I1 v2；解除 S1 先取消再确认；重开 S2 预览 I1 v1；素材出新 v2 后重开旧设定；验证通过所选 Ref `detail` 取 `ImageContent.resource()` | 显示名称/资源 ID/具体版本/缩略图；v1/v2 可区分不自动换最新；解除可取消，取消保存后引用仍在；确认解除后仅 S1 新版本去掉引用，S2/素材仍在；`effective` 仅显示所选版；资源号来自 `Detail.content()` 而非 `VersionInfo.content()`；不删共享资源 | 控制器+fixture（图片准备/详情/文本设定 save 范围内）；真实 Core 验证资源保护/引用影响 | P0 |
| A-DD-T08 | A05；T12、T14、N06、N07；PI-05、19 | 设定 S 关联图片 I v1；I v1 注入 `MISSING_FILE`/损坏；另可用 I2 v1；`inspect` 记录可观测；资源预算失败用资源替身 | 打开 S 详情/重试预览；尝试新增关联缺失/不可读 I；选择 I2 可用版；模拟流解码失败调用 `inspect`；模拟 `prepare/acquire` 返回 `INVALID_ARGUMENT`/`RESOURCE_BUSY`（预算） | 缺失/损坏显示占位+原因+重试，不显示缓存假图；其他字段/图片保留；新增无效关联被阻止；旧关联可解除/改选不自动清空；流解码失败调用 `inspect(resourceId)`；预算/占用临时失败可重试，不改 Access、不登记问题/不视为损坏 | 控制器+fixture `acquire` 缺失/恢复注入+模块资源替身；真实 Core 验证资源失效问题/DecodeBudget（J12/J23/J24） | P0 |
| A-DD-T09 | A09；T18、N01、N06、N08、N09；PI-05、06、07、08、09、33、34 | 合法 PNG×2（含同内容/同名）、合法 JPEG、合法 PNG 改名 `.jpg`、文本改名 `.png`、截断 PNG、空文件；fixture `prepare/importImage` 可用；资源替身可捕获请求 | 批量 IMAGE 多文件导入；改名 PNG 等待格式确认后再确认；空名称/备注留空；观察逐项结果与背景浏览；模拟文本伪图/截断/空失败 | 合法文件各自准备（唯一 PreparationId，同内容可共享 ResourceId）；伪图/截断/空失败并列原因；改名未确认不提交，确认后 `formatSeen=true` 成功、无差异可 false；逐项 `ImportImage` 独立 `Write(session, opId, confirmed, null, null)`/`OperationId`/回执（断言 `Write.submitted==null`，无 DraftMark）；一个失败不回滚其他；成功项 Binding/名称/版本/`IMPORTED` 正确；界面可浏览；分批独立判定 | 控制器+fixture `prepare/importImage`+任务替身；参数捕获用模块替身；真实 Core 验证事务/回执/事件 | P0 |
| A-DD-T10 | A09；T18、N08、N09；PI-05、33 | 批量 6 合法图片；`prepare` 用可控延迟/暂停模块替身；某两项同名/需确认；资源/任务提供可观测 holds | 部分完成后取消剩余；单项准备失败/取消读取作业/关闭标签；检查未提交准备释放；再测预算 `RESOURCE_BUSY`/`INVALID_ARGUMENT` 项 | 取消停止未开始/未提交项，不再调用其 prepare/importImage；成功项保留不回滚；未提交成功准备 `release` 生效（重复 OK）；准备中取消不提交；关闭标签取消本地作业/释放未消费准备；预算失败不改资源状态/已成功项；界面仅 FX 更新 | 控制器+资源/任务替身+fixture holds；真实 Core 验证 J23/J24 并发预算/取消/句柄释放 | P0 |
| A-DD-T11 | A09；T18、C01、N03；PI-09、14、33 | 批量 3 有效图片；fixture `importImage` 支持 `LOST_REPLY/CRASH_BEFORE_COMMIT`，`receipt` 支持 `NO_RECORD/READ_FAILURE`；真实进程恢复另列 | 第 2 项 `LOST_REPLY`→UNKNOWN；`pending(session)`/`receipt` 先 `NO_RECORD` 再 `READ_FAILURE` 再原操作成功；另一项 `CRASH_BEFORE_COMMIT` 后 `reopen` | 第 2 项保留原 `OpKey`/准备，不换号重提，其他项继续；`pending` 含批号/资源（不依赖 submitted.draft）；`receipt` 外层 OK+内层 OK 只应用一次（版本/回执数+1），交付后 `acknowledge`；`NO_RECORD/READ_FAILURE` 保留待核对；CRASH 重开查确定未提交可重试，不重复建版；真实进程/事务另用真实 Core 集成证据 | 控制器+fixture `importImage`/`receipt`/`pending`（模拟 reopen 仅换会话）；真实 Core 进程恢复/事务需单独联测，不以模拟 reopen 代替 | P0 |
| A-DD-T12 | A09、A05；C04、T18；PI-05、07、08 | 同一图片准备两次（不同 PreparationId、同 ResourceId）；另有一已保存版本共享资源 | 两次准备；取消并重复释放第一份；第二份成功登记/保存；重复释放；模拟第一份准备后崩溃/未决 | 两次准备号不同、共享 ResourceId；第一份 release 重复 DONE，不影响第二份/已保存版本/其他引用；第二份只消费自己准备；任何保护存在不误删；`inspect.versions` 只增预期成果；holds 随准备/消费/释放变化；跨会话拒绝（可模拟） | 控制器+fixture 资源/导入；真实 Core 验证资源保护/回收/跨事务崩溃（J08～J12） | P0 |
| A-DD-T13 | A09；T02、T06、C07、N04；PI-05、08、12 | 画格甲当前版 v1（`Detail.linkRevision=L1`，有原图资源）；合法手修 PNG/JPEG；另一设定 V2 供可选引用；FRAME save 用模块 `ImageSaveFlowDouble`/真实 Core（fixture 不支持 FRAME save） | 选目标甲/v1、文件、名称、空备注/引用保存；再填来源/变更说明并主动加引用 V2 保存；检查旧版/旧引用/新版本 | 成功甲 v2（Binding 递增），当前版 v2；v1 内容/原图/引用/其他成稿不变；两项备注分别保存（空为 null）；`Origin.IMPORTED`；主动引用 V2 入新版本 effective，v1 不变；不强制依据；准备消费（release 可重复成功）；格式差异保存前已确认 | 模块 `ImageSaveFlowDouble`（捕获 Write/AssetEdit，模拟 OK/无变化/冲突/未知）+fixture 资源；真实 Core 验证 FRAME 保存/IMPORTED/无变化回执/引用（J12/J19/J22）；系统 UI 验证提示 | P0 |
| A-DD-T14 | A09；C04、C07；PI-05、08、12 | 画格甲 v1；同内容手修提交；模块替身可使 Core 返回 `changed=false`/无版本 | 同内容手修保存；观察回执/版本/准备；重复提交同一次确认 | 无有效变化不追加版本（版本数不变、当前 v1、旧引用不变）；同回执结清准备/release 幂等；界面显示未新增版本并保持基准；不误建草稿/空版本；重复/重放不重复消费 | 模块 `ImageSaveFlowDouble`/真实 Core（fixture 不支持 FRAME save）；真实 Core 验证 changed=false 等价分支 | P0 |
| A-DD-T15 | A09；T02、T06、T12、N01、N06；PI-05、08、12 | 画格甲 v1；由另一次保存/模块替身推进为 v2（不使用 fixture `NEW_BASE` 注入）；合法手修图与损坏/截断伪图；引用修订变化场景 | 旧基准 v1 手修保存遇版本冲突；查看差异/当前稿/保留本地文件与准备；取消或明确重定基准；损坏图 prepare | 冲突 CHECK/VERSION_CONFLICT 附 seen/current；本地文件/名称/备注/引用/准备保留，旧版/原图不变；取消不写；确认重定基准后新 OpId 基于当前版保存且旧历史在；损坏/不可读图在 prepare 失败，不破坏原图/共享资源；界面显示差异不自动合并 | 模块 `ImageSaveFlowDouble`（冲突/重定基准）+fixture 资源坏图；真实 Core 验证 FRAME 版本冲突/重定基准/资源保护（T02/T06/T12 联测） | P0 |
| A-DD-T16 | A09；C01、T02、N01、N03；PI-05、09、12、14 | 画格甲 v1；手修文件准备成功；模块 `ImageSaveFlowDouble` 支持 `LOST_REPLY`/`ROLLBACK` 等价响应（fixture `save` 仅文本，不能直接用于 FRAME） | 手修保存响应未知→待核对，尝试取消/释放准备；调用 pending/receipt（先 NO_RECORD/READ_FAILURE 再成功）；另一轮确定回滚 FAILED 后取消释放；重开恢复 | UNKNOWN 期间不换号重提、不释放仍受保护准备、输入/草稿保留；pending/receipt 按原键查回成功只应用一次 v2 并 acknowledge；NO_RECORD/READ_FAILURE 保持待核对；确定 FAILED 无新版本、可保留/释放准备、问题消除新号重试；真实进程恢复另用真实 Core 集成 | 模块 `ImageSaveFlowDouble`+fixture `receipt` 注入可测状态机；真实 Core 验证进程中断/事务恢复/准备锁定（J08～J12）；不能以替身证明真实恢复 | P0 |
| A-DD-T17 | A05、A10；T18、N08、N09；PI-05、32 | 图片资产；连续切换选中多图/版本；fixture `acquire` 支持 `MISSING_FILE/RESTORED_FILE`；PreviewLoader 用资源/任务替身可延迟/计数 | 快速切图触发预览；旧请求迟到；关闭标签/切项目；解码失败重试（恢复）；预算 `RESOURCE_BUSY`/`INVALID_ARGUMENT` 与句柄释放 | 只当前选择/代可更新界面；旧预览不覆盖新图；不可读占位+重试，不显示缓存假图；恢复 `RESTORED_FILE` 可显示；切换/关闭取消/关闭所有活动句柄（计数）；后台解码，FX 无同步等待/解码；缓存按字节有界不遮蔽缺图；预算失败可重试不判定损坏 | 控制器+PreviewLoader+资源/任务替身；fixture 缺失/恢复注入；真实 Core 验证 DecodeBudget/并发/句柄额度归还（J23/J24） | P0 |

### 2.2 F05 小说改编编辑器用例

| 编号 | 关联需求及 T/PI | 前置数据 | 步骤或故障注入 | 预期结果及可断言状态 | 测试层级/替身与执行边界 | 优先级 |
| --- | --- | --- | --- | --- | --- | --- |
| A-DD-T18 | A02（P0/P1 共用）、N06、N08；PI-05、07、33 | 合法 UTF-8（多段/中文/CRLF/LF/中文空格路径）、BOM、非法字节、GBK、空、仅 BOM/空白、超配置限额大文件；可控 `JobControl` | 非法/空/GBK 读取；合法/BOM 读并中途取消一次；正常读完；超限额文件读取 | 严格解码拒绝非法/GBK/截断；空/空白拒绝；失败不调用保存无残留；BOM 只去首个不入正文，其余段落/换行/空白保留；受控读取显式限额，超限 `FAILED/INVALID_ARGUMENT` 明确失败不截断；进度/取消正确；后台读取不阻塞 FX；中文空格路径正常 | 单元 `Utf8TxtReader` + 控制器 + TaskManager/项目/结构替身；真实 Core 验证导入（T01/J19）；大文件内存实测 V01 | P0 |
| A-DD-T19 | A02 P0、A03；T01、N01、N06；PI-07、10、06、09 | 合法 UTF-8 多段中文；名称/备注；`StructureFlowDouble` 支持 saveNovel/新建绑定/重名/回滚/pending；`ProjectFlowDouble`（fixture 结构不可用） | 整篇单章预览，默认“第一章”可改；取消一次；确认导入（不填备注）；重名 CHECK；回滚；成功读回 | 预览保留段落换行只读、无 AI/外部调用；可改名；名称空本地阻止；取消无 saveNovel/无资产/章版/引用/待办；确认一次 `saveNovel`：`NovelEdit(base=null, source, chapters≥1)`，首章 `original.span=[0,len)`、local 稳定；OK Binding 原文+章绑定、`IMPORTED`、v1；CHECK 保留输入确认后新号+Evidence 成功；回滚无残留；`acknowledge` 终态落实后调用 | 单元/控制器+`StructureFlowDouble`/`ProjectFlowDouble`；真实 Core 验证整书原子事务/绑定/重名/回滚/pending（J19/J20/S06/T01） | P0 |
| A-DD-T20 | A02 P1；A02-P1-01；PI-07、10 | UTF-8 BOM+空行+八类独立标题（第一章/第十二章 初遇/第123章/第十二回/序章/楔子/尾声/Chapter 01）及正文 | `ChapterSplitPlanner.plan`；控制器预览；核对 title/body/span | BOM 不入正文；八类标题按原序识别；标题行留 source；候选标题/正文/边界正确；span 首尾相接覆盖 `[0,len)` 无重叠遗漏；空行归属相邻章保留；确认前无 saveNovel/资产/引用；无外部调用 | 单元+控制器；真实 Core 读回验证 ChapterEdit.original（A02-P1 联测） | P1 |
| A-DD-T21 | A02 P1；A02-P1-02；PI-07、10 | 句内“他读到第三章才睡着”、疑似独立标题、需改名/调整边界样本 | 运行分章；改名/取消为正文/普通行设为标题/移动边界；切回单章；确认 | 句内不拆；疑似标题可纠误/改名/合并/切分/调边界；调整后连续覆盖、不切 CRLF/代理对、不丢原文；只保存最终核准；切回单章恰一章/body=source/span 全覆盖；确认前无写；取消无残留 | 单元+控制器；真实 Core 读回最终章节 | P1 |
| A-DD-T22 | A02 P1；A02-P1-03；PI-07、10 | 首标题前非空序言（多段/空行）、尾部未归属段、可选单独序言模式 | 预览默认首章含序言/尾部；切独立序言；核对 range/读回；确认后 chapters/detail 回读 | 默认序言入首章 body 含换行；独立序言章 span `[0,首标题起点)`、首章 span 从首标题行起；尾部归末章；每段仅一次；所有 span 连续覆盖；回读标题/正文/顺序一致；无 AI/外部 | 单元+控制器+`StructureFlowDouble`；真实 Core 回读 | P1 |
| A-DD-T23 | A02 P1/P0；A02-P1-04；PI-07、10 | 无标题 TXT；规则异常样本；非法 UTF-8；标题后空正文 | 无标题分章；注入规则异常；非法 UTF-8 导入；空正文标题导入 | 无标题/失败回退单章默认“第一章”可改、`body=source` 无丢失；异常捕获回退不崩溃；非法 UTF-8 读取停止不可提交无残留；标题后空 body 允许 title 非空；预览可取消无写入 | 单元+控制器；真实 Core 验证单章导入 | P1 |
| A-DD-T24 | A02 P1；A02-P1-05/06；T01、N01、N03；PI-07、09、10 | 两章以上 TXT；`StructureFlowDouble` 支持失败回滚/重开/绑定；真实 Core 后续复跑 | 调整后取消；确认成功；重开逐章核对；改一章+调序保存新版回读旧组合；首章写失败整单回滚 | 调整后取消无 saveNovel，原文/章节/版本/引用/待办不增；成功重开逐章一致；新原文版保留旧组合（旧顺序/正文可回读）；首章失败整单回滚无原文/章/绑定/成功回执/事件，本地完整调整保留；无恢复后重复创建 | 控制器+`StructureFlowDouble`；真实 Core 验证整书组合/回滚/进程恢复（J19/J20/T01） | P1 |
| A-DD-T25 | A03；T01、T06、T17；PI-08、10、13、14、32 | 已有原文 V1（上/下章及正文），各章 Ref/local、M/B/C 初态；`StructureFlowDouble` 支持 N/M/B/C/冲突/未知；结构/草稿替身（fixture 草稿只支持文本 AssetEdit） | 打开加载；改名/改文/新增/删除确认/取消/移动；自动暂存；保存注入版本冲突/`NEW_ORDER`；恢复草稿；正常保存重开 | 列表按本地顺序、移动保持选中/取消恢复；正文随章、旧版不改；空标题定位；删除先确认；`NovelEdit(base=N, chapters=有序 local/B, removed=缺失旧成员, source=null)` 一次提交；冲突整单不写保留完整调整/草稿并展示 `Change(N,current)`/`Change(B,C)`；成功原文版+变化章版，未变章复用；重开仅恢复最近成功暂存、标未保存、版本/待办不增；保存后新输入保留 | 控制器+`StructureFlowDouble`+模块结构化草稿替身（不用 fixture 的文本草稿冒充整书草稿）；真实 Core 验证整书草稿/事务/版本（J19/J20/T01/T17） | P0 |
| A-DD-T26 | A06、A08；T01、T07；PI-04、06、08、13、14、17 | 原文 V1（两章）/V2、两个同名角色 R1(2版)/R2、场景/道具、素材/画格；脚本用模块 `ScriptSaveFlowDouble`/真实 Core（fixture save 不支持 SCRIPT 的 SOURCE/角色引用与真实验环） | 选 V1 第二章来源（核对书版/章序）；原文升 V2 后重开；无效章节/整部来源；填剧情/动作/对白至少一项；添加 R1 历史版、R2 不用、改选/移除；按表 F05-2 添加 `MATERIAL→IMAGE/FRAME` 正反例；保存重名 CHECK、环/非法引用；另测 **T07 正反例**：甲 1 已引用分镜 1，分镜 1 回引甲 1 拒绝并展示闭环；分镜 2 无返回路径时允许借鉴甲 1 | 来源显示 V1+第二章且 `Link.input=章Ref,use=SOURCE,sourceNovel=V1,chapterIndex` 正确，原文升 V2 不改旧来源；无效章节本地阻止保留内容；名称空/三项全空阻止；引用仅用户选的 Ref/用途，合法历史允许，不自动带入 R2/不自动改旧引用；`MATERIAL` 仅 IMAGE/FRAME 且按 detail 校验，其他所有者/类型拒绝；重名确认后只增一版；跨项目/不存在/自引/环返回 FAILED 展示 `cycle`、无写入、内容保留；分镜 1 回引被拒、分镜 2 合法借鉴成功；不改原文 | 控制器+`ScriptSaveFlowDouble`/`StructureFlowDouble`+真实 Core 集成（T01/T07 联测）；不得以 fixture 较窄支持代替正式验环业务 | P0 |
| A-DD-T27 | A07、A08；T15；PI-04、08、11、13、14 | 脚本 S 具体版、角色/场景/道具/图片/画格具体版；`StructureFlowDouble` 维护唯一 SHOTS 全序三格；分镜内容草稿/编排草稿替身 | 新建三格（不选脚本）填名称/描述/动作/对白（一格全空）；一格加对白/引用/脚本历史版；另一格尝试 `MATERIAL→IMAGE`（合法）与 `MATERIAL→CHARACTER`（拒绝）；移动选中格到首取消再确认；保存重开 | 空白格显示待补充非假内容；不选脚本仍可保存；TextContent desc/action/dialogue 正确；SCRIPT 最多一条指向具体版；其它引用按用途/类型/具体版/位置/备注正确；MATERIAL 仅 IMAGE/FRAME；移动保持选中/身份/正文/引用，取消恢复；保存后连续编号；`ShotOrder` 完整成员/base 正确；重开一致；不另存脚本顺序表 | 控制器+`StructureFlowDouble`+分镜草稿替身；真实 Core 验证分镜编排/引用/来源（T01/T15/J21/J22） | P0 |
| A-DD-T28 | A07；T15、C09；PI-11、18 | 全序 [甲,乙,丙,丁]，仅甲/丙当前版 effective 有 `Use.SCRIPT→S`；`order.revision=R1`；结构替身支持 `NEW_ORDER`/`STRUCTURE_CONFLICT`/不增版 `correct` 推进 revision | 按 S 筛选；交换甲/丙或移动甲到命中末尾；取消再重做；提交 saveShots；另一次提交前经 correct/替身改乙脚本归属推进 revision 再提交旧序 | 命中槽位 `[0,2]`；置换后 `[丙,乙,甲,丁]`；乙/丁逐项不变；`ShotOrder(revision=R1, members完整, removed=[], filterScript=S)`，成员 base=匹配时当前 Ref，不夹带内容修改/新增/复制；OK 只更新顺序/revision，不增内容版；并发归属/NEW_ORDER 返回 CHECK/STRUCTURE_CONFLICT 整单不写、旧序不覆盖、保留本地新序/选中可取消/重读重应用；不增版 correct 也推进 revision 并失效旧匹配 | 单元 `ShotOrderPlanner`+控制器+`StructureFlowDouble`；真实 Core 验证筛选调序/结构冲突/验环/影响（T15/C09/J21/J22） | P0 |
| A-DD-T29 | A07；T15、N02；PI-11、34 | 已筛选命中快照 R1/S；结构替身支持延迟详情/前后修订变化；EventBus 可发布相关事件 | 读取详情时第 2 次 order revision 变化；分别发 `ORDER_CHANGED/CURRENT_CHANGED/LINKS_CHANGED`；某详情读 FAILED；正常筛选 | 修订不一致/相关事件到达→丢弃旧匹配、generation++、提示重读、不用旧匹配提交；旧详情迟到不覆盖；读取失败筛选不可用原因+重试，不做部分置换；重读重算槽位；事件只刷新/不自动写，注销后无回调，旧会话事件丢弃 | 控制器+`EditorEventRouter`+结构/查询替身+fixture EventBus（事件订阅/去重可用） | P0 |
| A-DD-T30 | A14（P1）、A13；T15、N01；PI-04、08、09、11 | 已有分镜 P1（正文/动作/对白/具体引用版）被旧画格引用；结构替身维护全序；保存替身可回滚/成功 | 选中 P1 复制，改副本名加在 P1 后；改副本对白/引用；不改原分镜；检查保存前身份/引用；保存回滚/成功；重开 | 副本仅有本地 `DraftId local`、base=null、copiedFrom=P1 当前 Ref，不冒用正式 ID；完整复制内容/引用版本，copiedFrom 不算制作引用；改副本不联动 P1；失败保留原稿/本地副本/修改；成功得新 AssetId/Ref、Binding.local 绑定并选中副本；原 P1/旧引用不变；重开独立沿用素材版；撤销重做复制不串稿 | 控制器+`StructureFlowDouble`+`EditUndoController`；真实 Core 验证复制身份/引用/版本（T15） | P1 |
| A-DD-T31 | A14（P1）；T15、T01、N07；PI-11、18、08、09 | 已有分镜 P1（被引用）、P3（无引用）；全序 P1/P2/P3；`DependencyFlowDouble` 返回 Usage/FAILED/UNKNOWN；结构替身冲突 | 移除 P1：usage FAILED→UNKNOWN→Usage(u1,users)；用户取消再确认；检查本地移除/保存；保存前 usage 修订变化/结构冲突；成功保存重开 | 查询失败/UNKNOWN 停止移除不改编排不删；成功展示引用方/位置，取消不改；确认后 `Removal(P1,u1)` 只从本地当前编排移除；`ShotOrder` removed/usageRevision 正确；保存前修订变化→CHECK/STRUCTURE_CONFLICT 整单不写、本地保留、重查引用方再确认；成功旧画格仍可追溯 P1，只退出当前编排；无引用 P3 也能查零引用；失败保留原稿/待处理 | 控制器+`DependencyFlowDouble`+`StructureFlowDouble`；真实 Core 验证 usage/移除/影响/版本保护（T01/T15/PI-18 联测） | P1 |
| A-DD-T32 | A13（P1）；T15、N07；PI-13、14、32 | 编辑会话含分镜/脚本/设定引用/未提交新章/新分镜；UndoStack；正式保存替身可成功并返回 Binding | 文本字段/引用/章序/分镜序/未提交增删复制；连续撤销重做；撤销后新编辑；正式保存后撤销；切换对象/关闭/重开；无操作调用；保存 8 新成员在 9 移除后撤销 | 撤销重做逐步恢复文本/字段/顺序/引用/未提交增删复制；撤销后新编辑清空 redo；不调用正式写、不改正式历史；每次撤销重做递增序号标未保存/安排草稿；正式保存后保留栈，撤销只产生较新序号草稿/未保存，不回滚正式版；保存后命令临时身份按 Binding.local 改绑正式身份，不能复活临时成员/绕过移除确认，无法映射命令裁剪提示；无可用时 enabled 不含 UNDO/REDO、execute STATE_CONFLICT；切换/关闭/重开清空栈；TextArea 快捷键由过滤器路由（UI 测试） | 单元 `UndoStack`+控制器+UI 冒烟；真实 Core 验证保存后正式身份改绑协作（J19/J21/T15） | P1 |
| A-DD-T33 | A11、A12；T17、N03；PI-08、09、13、14、32 | 设定/脚本文本草稿可用 fixture；原文/章节/整书、分镜正文/编排、手修草稿用模块 `StructuredDraftDouble`（fixture `DraftService.put` 仅支持文本 AssetEdit）；`DraftService.put` HOLD 可用（文本）；草稿读取失败/空可控 | 编辑到第 8 次成功 put，再输入第 9 次不暂存，模拟异常退出/`reopen`；打开恢复；另测丢弃草稿/恢复时基准已变/读取失败；参数化设定/脚本/原文/章节/分镜/手修 | `reopen`（仅模拟换会话）后 `DraftService.read` 只恢复 seq8（不含未暂存 9），恢复标未保存；版本/引用/待办不增；确认保存才增版；丢弃后不变不再提示；基准变化先提示对照不自动覆盖；读取失败不阻塞正式版可重试；整书恢复按 N 还原 M、另查 C、不重写 B；分镜按编排/正文两类草稿分开恢复；手修无 prep 时先同稿 put 保护再保存 | fixture 文本草稿+`StructuredDraftDouble`；真实 Core 验证真实草稿下界/改绑/进程重开/事务（J08～J11/J19/J20/T17）；模拟 reopen 不证明真实进程恢复 | P0 |
| A-DD-T34 | A12、A11；T17、T06；PI-08、09、13、14 | 文本设定/脚本保存基准 v1；**模块 `DelayedSaveDouble`/真实 Core 慢写** 延迟 `save` 响应（不用 fixture `save/HOLD` 误当延迟，夹具 HOLD 只挂通知）；fixture `DraftService.put HOLD` 用于在途/迟到暂存；整书/分镜用替身 | 第 8 次编辑点保存，延迟响应；等待期间输入第 9 次并快速重复点保存；放行响应 OK；再保存第 9 次；另测保存 8 前已有在途 seq9 put；保存 8 新成员在 9 中移除 | 冻结 seq8，重复点击复用同 OpId/future 无第二提交；9 保留标未保存；回执 8 OK 后只增一版 v2，**先改绑主稿/嵌套成员/版本/结构依据**再改绑 9 并暂存；不清空 9；已有在途 9 只在同稿 8 可证明时由 Core 改绑，否则冲突保留输入；同序异内容不覆盖；新成员被移除转正式待确认移除（分镜 usage 确认）；事件一次；重放原 Binding 不增版 | 模块 `DelayedSaveDouble`/`StructureFlowDouble`（文本也可用替身）；fixture 仅用于可支持的回执/暂存（不声称支持 `save/HOLD` 响应延迟）；真实 Core 验证保存/草稿交错/改绑/进程失败（J08～J11/J19/J20/T17） | P0 |
| A-DD-T35 | A12、A04/A06/A07；T06；PI-06、08、09 | 已有资产 v1；由**第二次保存/真实 Core/模块替身**推进到 v2 或 linkRevision 变化（不用 fixture `NEW_BASE` 注入）；同名数据获 DUPLICATE；整书 N/M/B/C 冲突另用 T44/T45；`Workbench.confirm` 可控 | 旧基准提交设定/脚本/分镜保存；由第二次保存/替身返回版本冲突；展示差异后取消；确认重定基准；同名保存 CHECK、确认；内容变后确认；再测证据 token 再变；重载确认。双击同名确认和重定基准，终态后回放旧确认，再分别改变会话、目标和稿件次序 | 版本冲突 CHECK 保留本地输入/草稿不覆盖 v2，显示 differences/当前稿；取消无写入；重定基准需用户确认、新 OpId、base/baseLinkRevision 更新为当前，保留本地内容提交 v3，v2 历史在；重名 CHECK 展示 matches，取消保留，确认（内容未变）新号+Evidence 只增一版；证据再变新 CHECK，旧 token 不绕过；普通冲突不能靠重名 Evidence 跳过；重载前确认放弃本地，取消保留；CHECK 不当 FAILED/不显示已保存。同次在途只返回同一 future、分配一个新号且提交一次。已消费、过期或目标不符时追加提交数为零，不沿用旧 Evidence，用户重核前不写入 | 文本设定/脚本同名 CHECK+`ROLLBACK` 用 fixture；版本冲突由第二次保存或模块 `SaveFlowDouble`；整书/分镜冲突用 `StructureFlowDouble`/真实 Core；真实 Core 验证 Evidence/版本冲突/绑定（S06/J04～J05/J20） | P0 |
| A-DD-T36 | A12、A09；T06、C01、N03；PI-09、14 | 已有文本资产 v1；fixture `save` 支持 `LOST_REPLY/ROLLBACK/CRASH_BEFORE_COMMIT`（不支持延迟响应）；`receipt` 支持 `NO_RECORD/READ_FAILURE`；模块 `DelayedSaveDouble` 用于非文本/内层 CHECK 等 | 保存 `LOST_REPLY`→UNKNOWN；重复经快捷键/直接调用/计划交接尝试保存；`receipt` 先 NO_RECORD 再 READ_FAILURE 再成功；`ROLLBACK`→FAILED；提交后丢回执重开/`reopen` 从 pending 找回；模块替身测内层 CHECK | `LOST_REPLY`→UNKNOWN 保留原 `OpKey`/未决 SaveAttempt/冻结快照/输入/草稿，所有保存入口阻断新号、不调用 Core；`NO_RECORD/READ_FAILURE` 保持待核对；恢复外层 OK 后内层 OK/CHECK/FAILED 分别落实并 `acknowledge`；内层 CHECK 恢复冲突/重确认界面；`ROLLBACK` 确定 FAILED 无新版本，同号重放/改内容异号按契约；重开 pending 按原号查回不重复；真实进程恢复另用真实 Core 集成 | fixture（文本 save `LOST_REPLY/ROLLBACK/CRASH_BEFORE_COMMIT`、receipt 注入、pending/ack）；模块 `DelayedSaveDouble` 测内层 CHECK/入口拦截；真实 Core 验证进程恢复/事务/回执持久化（J03～J11/J20/T06/T17） | P0 |
| A-DD-T37 | A11、A12；T17；PI-13、14、32 | 文本设定/脚本草稿；fixture `DraftService.put HOLD`；可控调度器交错 put；整书/分镜/手修草稿用模块 `StructuredDraftDouble` | 发 seq8 put 挂起；随后发 seq9/正式保存/明确放弃；先 deliver 晚的 seq8；关闭/切换后旧 put 迟到；放弃后旧 put 迟到；core 已改绑同序稿/同序异内容测试 | 晚到/较早序 put 不覆盖较新/不把 dirty 置 false/不复活已放弃稿；界面状态按最高成功序号/实际内容判断；放弃后新编辑不被旧 consent 清除；跨会话/关闭后回调丢弃；正式保存不被迟到 put 改回旧基准；Core 已改绑同序稿仅在内容/基准/编辑关系一致时复用，同序异内容不覆盖；同稿同序同内容幂等；无重复版/成功事件 | fixture `DraftService.put HOLD`（文本 AssetEdit 支持）；模块 `StructuredDraftDouble` 测 Novel/Shot/FRAME 草稿；真实 Core 验证草稿下界/改绑/迟到（J08～J11/J19/J20/T17） | P0 |
| A-DD-T38 | A11、A12、A01；T17、T18；PI-32、02、09、14 | 编辑对象未保存修改；`Workbench.confirm` 可控；保存失败/UNKNOWN 可注入（文本 LOST_REPLY/替身）；项目切换用ProjectFlowDouble | 关闭/切换触发 requestLeave：取消；保存（失败、成功有新输入、成功无新输入）；放弃（取消二次确认、确认后新输入到）；UNKNOWN/计划反馈未决时关闭；重开恢复草稿 | 取消不改内容仍打开；失败/CHECK/UNKNOWN 留编辑保留输入；保存成功仍有新输入再次询问不静默关闭；放弃必须二次确认，`discardConfirmed` 按 LeaveConsent 次序 `discard`，同意后新编辑拒绝丢弃保留新内容/草稿；UNKNOWN/核对未完不关闭，显示核对；恢复仍标未保存；关闭幂等不触发保存；项目失败保留原状态；A 不重复导航 | 控制器+草稿/项目替身+Workbench 假+fixture 文本回执注入；真实 Core/app 验证交接/离开/未知拦截（J18/T17/T18） | P0 |
| A-DD-T39 | A12、A11、A09；C01、T17、T03；PI-09、14、01 | 文本新稿/已有资产保存、批量导入可用 fixture；整书/分镜/手修用模块替身/真实 Core；创建用 ProjectFlowDouble；`reopen` 仅模拟换会话 | 各类未交付 PendingOperation（提交前崩溃/回执丢失/未 acknowledge）；reopen 新 Session；按 `submitted.draft`（编辑）/`asset`/`batch`/`resource`（导入）定位；receipt 原键；acknowledge；查无记录/失败；创建核对 `Optional.empty()` | pending 定位信息足够路由，不另建恢复清单；IMPORT_IMAGE 按操作键/批次/资源，不依赖 submitted.draft；编辑按 draft/asset；CREATE_PROJECT 只 creation + Optional.empty，经 recent/open 取真实项目；receipt 只原键，终态落实一次后按状态 acknowledge；无记录/失败保持待核对不重提；重复 acknowledge 同值幂等/不符 STATE_CONFLICT 不改回执；不新增版本/任务/草稿/重复事件；真实进程恢复/事务另用真实 Core 集成 | fixture（文本保存/导入 pending/ack，模拟 reopen）；模块替身（整书/分镜/手修/创建）；真实 Core 进程重开/事务/创建索引/恢复（J01～J11/S06/J19/J20） | P0 |
| A-DD-T40 | A01、A10、A11；T18、N02；PI-02、34、32 | 同项目/跨项目会话；fixture EventBus 支持发布/去重/会话过滤；可控延迟回调 | 订阅当前会话主题后切换/重开同项目（新 SessionId）发布旧事件；旧查询/保存/预览迟到；重放同事件 id/收到自己操作事件；关闭标签再发事件 | 旧 Session 事件/回调拒绝丢弃不改变新项目/标签；同项目 id 不同 SessionId 也丢弃；同事件 id 不重复业务动作/不触发写；自身事件只刷新展示不重发命令；订阅关闭后无更新/幂等；订阅失败不阻塞打开/不重试写；查询回调核对 `Query.request`，保存/导入按原操作键核对，均检查会话、标签代次与存活状态 | 控制器+`EditorEventRouter`+fixture EventBus/查询；真实 app UI 验证迟到切换/漏发重读（J18/J24） | P0 |
| A-DD-T41 | A01、A04～A10（UI 基础）；PI-32、N07、N08；任务书 §7.1 | JavaFX 21 显示环境；`AssetEditorModule`+测试 Workbench（真实 FxWorkbench 或记录型假） | 启动注册贡献：key 唯一、views 恰 PROJECTS/LIBRARY/EDIT；打开项目/资料库/新建设定/原文预览 Location；切换标签/工具面板；关闭；保存/撤销快捷键/离开三选一/计划阻断横幅 | 注册一次成功重复 key 失败不部分安装；无自建 Stage/全局菜单；导航可见/目的地符合；标签激活/失活保留编辑/草稿，工具面板按 supports 创建/关闭；保存/撤销菜单来自 enabled 且执行前复核；首存后 EditTab 更新 Location 从 Binding.local/saved.asset；关闭幂等释放订阅/预览句柄/定时器不触发保存；状态文字明确不靠颜色；计划失效保存禁用/阻断且可显式退出；FX 无阻塞/解码 | JavaFX UI 测试+真实工作台注册/冒烟；无显示环境按 V-A06 记录，不虚报 | P0 |
| A-DD-T42 | A12、A11、A03；PI-21、08、09、32；A-D02、A-R01、A-R02 | `PlanFlowDouble` 支持目标、前置、修订变化及延迟反馈，记录操作号和 Core 保存调用。保留独立编辑与计划编辑两组 | 打开仅定位。分别模拟标识不全、读取失败、目标失效、开始前、STARTED 在途、失败及未知。成功后保存并制造 CHECK，再令修订过期、目标变化或退出，触发原确认和重定基准。覆盖按钮、快捷键、execute、离开保存、直接调用及计划交接。对照无计划、显式退出后对象仍在和有效 ACTIVE | 打开不发 STARTED。反馈的 Write.step 与 Feedback.step 相同。阻断分支新保存号和 Core 保存调用均为 0。反馈未知只核对原反馈键，不能借退出保存。仅 STARTED 成功且复验 RUNNING 和准确目标后进入普通 ACTIVE，保存带步骤 UUID。上下文改变后旧 step 和 Evidence 作废。显式确认退出后以新意图独立保存，与无计划一样 step 为空，原计划不被推进 | 控制器、`PlanFlowDouble`、`DelayedSaveDouble`。真实 UpdatePlanService 与 app 计划视图联调 J15/J18/J06 | P0 |
| A-DD-T43 | A12、A11；PI-21、08、09、14；A-D02、A-R01、A-R02 | 有效 ACTIVE，原手稿草稿受保护。可控制保存、FAILED 和 READY_TO_ACCEPT 反馈及计划重读，记录每个键 | 分别模拟仅保存确定失败、保存响应丢失后查回 OK、CHECK、FAILED 或仍未知，反馈失败、丢响应、复验不符及稿件失效。保存或反馈未决期间重复 CHECK 确认和重定基准，尝试退出。成功恢复后先尝试不同稿件，再由用户重存原稿。重放成功回执 | 未决时零新增保存号及写调用，只查各自原键，不重发，不伪报失败。查回 CHECK 只按现有问题核对。直接或查回的确定失败均先阻断并核实本次 BLOCKED，必要时独立反馈 FAILED 一次。仅保存失败且复验原稿、前置及保护有效才另键反馈 READY_TO_ACCEPT。反馈失败、未知、复读失败均不能重存。成功并查回 AWAITING_ACCEPTANCE 后才回受限 ACTIVE，仅原稿可用新号带原步骤 UUID 保存。成功由 Core 同事务 DONE，SAVED 只核实原成功键，绑定、推进和交付落实各一次，不重发推理 | 控制器、`PlanFlowDouble`、保存替身。真实 UpdatePlanService 与 Core 事务验证 J15/J18/U09～U12/T10 | P0 |
| A-DD-T44 | A03、A06；A-R03、T01、J19、N01/N03；PI-08、10、13、14、16、18、19 | 书 1 `[上1,下1]`、书 2 `[上1,下2]`，下章当前 2；两个脚本分别引用整书 V2 与单章下 2（J19 初态）；`StructureFlowDouble` 支持版本/绑定/组合/影响记录；真实 Core 后续 | 切回书 1，仅调序保存得书 3，再独立切换下章。另取两份书 2 初态，分别仅切下章到 1 再恢复下 2、直接恢复书 1（由核心视图/替身，A 不直接改）。另从历史书 1 继续未先对照直接提交 | 切换当前书或章均只移指针，不增版本。书 1 为当前时仅调序得到书 3 `[下1,上1]`，下章当前仍 2，只增书版。独立切章后书 3 仍为 `[下1,上1]`。在书 2 副本切章后书 2 仍为 `[上1,下2]`，恢复下 2 仅新增章版。另一副本恢复书 1 只新增书版 `[上1,下1]`，下章当前仍 2，不重建章节；旧版仍被实际引用时在用；从历史整书继续未对照/未切回重读则 `CHECK Change(N,current)` 整单不写、本地保留；整书脚本与单章脚本影响分别可查 | 控制器+`StructureFlowDouble`+模块草稿替身；真实 Core 验证 J19 整书/章版/切换/恢复/影响/在用；A 不实现 Core 版本切换/恢复/影响算法 | P0 |
| A-DD-T45 | A03、A09；A-R03、T01、J20、N01/N03；PI-08、10、13、16、19 | 书 3 `[下1,上1]`、下章当前 2，保留整书草稿；用户改下 1、增末章、确认移除上章；结构替身支持冲突/回滚/绑定/草稿；真实 Core 后续 | 改下 1 后提交保存；核对 `Change(B,C)` 冲突；选择保留 M/对照后采用 C/明确重定 B=C 再改文字提交；新增末章/移除上章核对；分支：仅选下 2 / 漏确认移除集合 / 预计算后另切下章 / 写组合前中断；重开草稿按 N 还原 M/另查 C | 未改且 B=M 复用 M；改下 1（B=下1,C=下2）整单 CHECK `Change(B,C)` 附下1/下2与完整章序/正文/草稿保留；对照后明确重定 B=C=下2，保留新文字、增末章并确认移除上章，新键提交得下3、末1和书4 `[下3,末1]`。上章仅退出新组合，资产仍启用且在用，当前指针、历史版本、旧组合、已有引用及必要资源均保留；仅选下2不增章版；漏确认/预计算后另切/中断整单回滚，无本次新增资产/指针变化/成功回执/成功事件，已独立切章保留；新章为独立启用资产 v1，旧章不得空 B 冒充；草稿恢复不重写 B、不静默跟随 C | 控制器+`StructureFlowDouble`+模块结构化草稿替身；真实 Core 验证 J20 整书检查/冲突/章版/回滚/草稿恢复/中断；不能用替身证明真实事务/恢复 | P0 |

### 2.3 必验场景、评审项与需求覆盖核对

| 来源 | 覆盖用例 | 说明 |
| --- | --- | --- |
| T18 关联：切换失败保留原项目；检索与批量部分成功/大量不阻塞；过期查询不覆盖 | A-DD-T01～T05、T09～T11、T17、T40 | 目标失败/同名项目/迟到查询/批量部分失败/取消/预算/句柄 |
| T01 关联：单章导入、整书编辑、脚本/分镜精确引用；A02-P1 六类 | A-DD-T18～T29、T44、T45 | 单章/分章共用 `saveNovel`；N/M/B/C；具体 Ref/章节出处 |
| T06、T17 关联：正式保存成功/冲突/未知；暂存恢复/保存后又编辑；离开取消；迟到旧稿 | A-DD-T03、T25、T26、T33～T39、T42、T43 | 未决入口拦截、内层 CHECK、改绑次序、同序异内容、计划失效 |
| T02、T12 关联：同图不同准备取消/保存；手修冲突/坏图/不可读不破坏原稿共享资源 | A-DD-T07、T08、T12～T16 | 准备/草稿保护、release、冲突/预算/未知 |
| T15 关联：甲乙丙丁仅甲丙命中→丙乙甲丁；结构冲突；P1 复制/移除/撤销重做 | A-DD-T28、T29、T30、T31、T32 | 不增版 correct、usage 失败停止、正式身份改绑 |
| A-DD-T07/A08 引用正反例（T07） | A-DD-T26、T27 | 甲1引用分镜1→分镜1回引甲1拒并闭环；分镜2无环允许借鉴；`MATERIAL→IMAGE/FRAME` 条件 |
| J19/J20（组长 v1.0 章版基准） | A-DD-T44、T45、T25、T33 | 书/章组合、独立切章、冲突重定基准、移除/回滚/草稿恢复 |
| A-D02 计划失效/保存/反馈（A-DD-T42/T43） | A-DD-T42、T43、T35、T36 | 目标失效/STARTED 丢失/保存失败/未知/正常完成；失效普通保存调用 0 |
| SRS-A01～A14 覆盖索引 | §2.1/§2.2 | A13/A14 仅 P1 用例 T30～T32；A02 分章 P1 T20～T24 |
| N01～N12 适用项 | §2.4 | 未运行均标“待验证/待联测” |

### 2.4 非功能要求（N01～N12）测试/验证分配

| 编号 | A 是否适用 | 对应测试/验证 | 当前状态 |
| --- | --- | --- | --- |
| N01 完整保存 | 适用 | A-DD-T09、T13～T16、T24、T25、T33～T36、T39、T42～T45；注入回滚/丢回执/中断 | 待实现、待验证（真实 Core 事务/恢复另测） |
| N02 项目隔离 | 适用 | A-DD-T01～T03、T40；双同名项目/旧会话迟到/不可写目录/交接失败 | 待实现、待验证 |
| N03 恢复编辑 | 适用 | A-DD-T33、T34、T37、T39、T44、T45；草稿/pending/真实 Core 重开 | 待实现、待验证（模拟 reopen 不证明真实进程恢复） |
| N04 离线操作 | 适用 | 全部 A 用例零外部调用断言；断网/无服务配置 A 侧链路 | 待实现、待验证（真实 Core 联调待做） |
| N05 外发保护 | A 间接（不接触凭据/不外发） | 代码审查 + A 不注入 CredentialStore/不写日志正文密钥；错误脱敏 T02/T40 | 待验证（A 无真实凭据测试） |
| N06 文件处理 | 适用 | A-DD-T08、T09、T15、T18、T23；非法 UTF-8/伪图/截断/脚本字样纯文本/超限不截断 | 待实现、待验证 |
| N07 可理解性 | 适用 | A-DD-T03、T06、T07、T31、T38、T41、T42；文字状态/可取消/隐藏颜色 | 待验证（UI 执行） |
| N08 界面响应 | 适用 | A-DD-T09、T10、T18、T41；后台任务/取消/进度/不阻塞 FX/心跳；实测 | 待验证（需 DecodeBudget/容量实测） |
| N09 容量边界 | 适用 | A-DD-T04、T09～T11、T17、J23/J24 关联；扩大样本/空间不足/中断/缓存上限 | 待验证（代表性规模待实测） |
| N10 兼容性 | 适用 | A-DD-T09、T18、T25；中文/空格路径、换行保留 | 待验证（双平台联测待做） |
| N11 记录核对 | 适用 | A-DD-T15、T16、T36、T39、T42、T43；原操作回执/版本/交付/步骤核对 | 待验证 |
| N12 失败诊断 | A 适用部分（Core 错误/无真实服务） | A-DD-T02、T15、T35、T36、T42、T43；错误码/诊断号/安全原因/不虚报；T16 真实服务由 B/组长 | 待验证 |

### 2.5 关键用例子场景与分层矩阵（A-D07）

> 下表把评审点名的用例按子场景拆到可执行层。每层均须按表中前置/断言执行；只有真实 Core 集成层能证明真实恢复/事务/验环/影响，不能由模拟 `reopen` 或自建替身替代。UI/平台验收须在真实 JavaFX/目标平台完成，未执行如实标注。

| 用例 | 公共夹具可直接覆盖（前置/断言） | A 控制器替身（前置/断言） | 真实 Core 集成（前置/断言） | 系统/UI/平台验收 |
| --- | --- | --- | --- | --- |
| T06 / T13～T16 | T06 设定文本同名（已有同名数据触发 CHECK）、`ROLLBACK`、重放、旧基准冲突（先另一次保存推进当前再提交）；T13～T16 夹具 **不支持 FRAME save**，仅资源 `prepare/acquire/release` 与坏图可测 | `SaveFlowDouble`/`ImageSaveFlowDouble` 捕获 Write/AssetEdit，模拟 CHECK/version/linkRevision/changed=false/UNKNOWN/ROLLBACK/延迟响应；断言输入/准备/草稿/重定基准/无新号/acknowledge | 真实 Core 验证 FRAME 手修来源/无变化/changed=false、版本冲突重定基准、未知回执持久化/恢复/准备锁定/资源保护（J08～J12/T02/T06/T12） | UI 提示/冲突面板/准备释放/离开保护；Windows/macOS 中文路径与资源可读 |
| T26 | 仅可测文本脚本保存/回滚/丢回执；**不支持 SOURCE/角色引用/真实验环** | `ScriptSaveFlowDouble` 按表 F05-2 校验 `SOURCE/SCRIPT/CHARACTER/SCENE/PROP/MATERIAL→IMAGE/FRAME` 参数、正反例与闭环展示 | 真实 Core 验证 SOURCE 书版/章序、合法历史版、MATERIAL 类型/可读、T07 甲1↔分镜1 闭环拒绝/分镜2 允许、跨项目/非法引用（C05～C07/T01/T07） | 来源/引用选择器、错误/差异/闭环展示、计划步骤上下文 |
| T33～T34 | 文本设定/脚本草稿 `put`（含 HOLD 延迟）、文本 `save` `LOST_REPLY/ROLLBACK/CRASH_BEFORE_COMMIT`、`DraftService.list/read/discard`；**不支持 NovelEdit/ShotOrder/FRAME 草稿与 save/HOLD 响应延迟** | `StructuredDraftDouble`/`DelayedSaveDouble` 模拟整书/分镜/手修草稿、延迟保存、保存 8/输入 9、同序冲突、新成员移除、撤销身份改绑 | 真实 Core 验证真实进程中断、草稿下界/改绑、同序异内容拒绝、事务提交与通知、保存 8/9 交错（J08～J11/J19/J20/T17） | UI 暂存/恢复/冲突/离开保护/计划阻断；平台重开 |
| T35 | 文本同名 CHECK（同名数据）、`ROLLBACK`、重放；**无 DUPLICATE/NEW_BASE 注入** | `SaveFlowDouble` 模拟 VERSION_CONFLICT/STRUCTURE_CONFLICT/CHECK Evidence 变化、重定基准/重载确认；断言语义分支 | 真实 Core 验证 Evidence 绑定/版本差异/普通冲突不可用重名令牌绕过/版本历史保留（S06/J04/J05/J20） | 冲突浮层/对照/取消/重载确认；可理解性 |
| T36 | 文本 `LOST_REPLY/ROLLBACK/CRASH_BEFORE_COMMIT`、`receipt NO_RECORD/READ_FAILURE`、`pending/acknowledge`、模拟 `reopen`；**无内层 CHECK/延迟响应注入** | `DelayedSaveDouble` 模拟内层 CHECK/UNKNOWN、所有入口阻断、ack 失败不改回执 | 真实 Core 验证受理/提交/回执持久化、跨进程恢复、UNKNOWN 不重提、内层 CHECK 恢复、acknowledge 作用域（J03～J11/C01/T06/T17） | UI 待核对/核对入口/禁止新提交；平台重开 |
| T37 | 文本 `DraftService.put HOLD`、迟到/放弃后旧 put、同稿同序幂等 | `StructuredDraftDouble` 模拟整书/分镜/手修草稿、同序异内容、Core 已改绑同序稿复用核对 | 真实 Core 验证草稿下界、改绑比较内容/基准/编辑关系、迟到/放弃不复活（J08～J11/J19/J20/T17） | UI 暂存状态/不倒退/不覆盖新输入 |
| T38～T39 | 文本草稿/回执/导入 pending/ack、模拟 reopen；**create/open 不支持** | `ProjectFlowDouble` 创建/交接/UNKNOWN；`StructuredDraftDouble` 整书/分镜/手修未交付；断言无恢复清单、按原键/状态确认、创建 `Optional.empty()` | 真实 Core/app 验证进程恢复、创建索引/creation、真实 pending 路由、交接失败回滚、交付确认、事务（J01～J11/J18/J22/T17/T18） | 工作台离开/切换/恢复/关闭/键盘与焦点，Windows/macOS 重开 |
| T42～T43 | 无计划/结构夹具（`UpdatePlanService` 不可用） | `PlanFlowDouble` 覆盖失效/READY/STARTED 未知/失败/READY_TO_ACCEPT/保存 step/显式退出；断言失效普通保存调用 0 | 真实 UpdatePlanService/Core 验证步骤迁移、STARTED/READY_TO_ACCEPT/Write.step 同事务 DONE、反馈未知/保存未知核对、计划修订冲突（J15/J18/U09～U12/T10） | 计划页定位/计划横幅/阻断/退出确认；UI 不自动重发 |
| T44～T45（J19/J20） | 无结构夹具，无法直接验证整书组合/章版 | `StructureFlowDouble`+`StructuredDraftDouble` 覆盖 N/M/B/C/独立切章/冲突/移除/回滚/草稿恢复 | 真实 Core 验证 J19/J20：组合锁定 M vs 章当前 C、纯调序/切章/恢复/改章/新增/移除、冲突整单、回滚与草稿基准（J19/J20/T01/T13） | A 侧 M/B/C 文字展示与冲突面板；真实页面/引用影响由全组系统验收 |

---

## 3. 技术验证计划与风险

| 编号 | 事项 | 样例/规模 | 验证方法 | 通过条件 | 失败处置 |
| --- | --- | --- | --- | --- | --- |
| A-DD-V01 | 严格 UTF-8 受控读取/原文限额/内存与取消 | 合法/非法/GBK/空/BOM；小样（KB）及大样（多 MB/超配置限额，含 CRLF/长行/中文/emoji、中文空格路径） | 单元测 `Utf8TxtReader`/limits；大文件及超限在 `TaskManager` 后台运行记录堆/耗时/取消响应；核对 BOM/换行/字符数 | 非法/空拒绝；合法逐字符一致（除首 BOM）；超 `maxSourceBytes/maxSourceChars` 明确 `FAILED/INVALID_ARGUMENT`、不截断；取消/进度生效；内存受控有实测数据 | 调 buffer/上限/取消检查点；仍失败记录支持规模并报告组长/需求；不得用截断或静默降级，不虚报实测 |
| A-DD-V02 | 离线分章规则/区间/边界/性能 | 八类标题、句内干扰、序言/尾部、空行、超长行、代理对、无标题/规则异常注入、长文本 | `ChapterSplitPlanner` 六类分支+属性测试（区间连续覆盖、不切 CRLF/代理对、不丢字符，随机文本）；大文本耗时 | 所有样本符合 §3.2.6/评审 C-A04；区间覆盖证明通过；无 AI/外部；长文本可接受 | 修正规则/边界；异常始终回退单章不丢文；性能不足分块/优化正则 |
| A-DD-V03 | 图片批量导入/准备释放/句柄/预算错误呈现 | 合法/伪图/截断/空/改名/同图两次/多文件批；预算失败用资源替身与真实 Core J23/J24 样例 | 资源替身计 prepare/acquire/release/holds；导入接口测试；取消/失败注入；真实 Core 联测 `INVALID_ARGUMENT`/`RESOURCE_BUSY` 项 | 成功项独立保留、失败项不影响；准备/句柄无泄漏；取消停止未提交；预算失败不登记损坏/不改 Access、保留输入可重试；不阻塞 FX | 降低并发/分页/缩略图上限；预算语义交 Core/组长；不虚报成功/百分比 |
| A-DD-V04 | 预览加载/缓存/句柄/DecodeBudget/J23/J24 对齐 | 同项目多图、不同尺寸/损坏图、大图超限（零宽/超长边/像素越界/乘加溢出/截断头/单图估算超总额/恰好达标）、并发两项合计超额、快速切换/关闭/取消/异常 | 资源/任务替身打开/关闭/额度计数；可控延迟；真实 Core J23/J24：低预算 B + 可控解码闩锁、导入/预览/复核并发、取消/异常/重复关句柄、释放后重试、FX 心跳 | 只当前选择更新；句柄/流在完成/异常/取消/迟到后台关闭并归还额度，峰值预留不超 B；超限 `INVALID_ARGUMENT`（解码 0 次、无准备/版本/回执），并发不足 `RESOURCE_BUSY` 可重试且不登记 BROKEN；FX 不阻塞、迟到回填 0 次；失效/换项目清缓存；缓存不遮蔽缺图/不超 64 MiB 初限 | 调小并发/缓存/预览请求；预算问题由 Core/app 校准；A 侧显示临时忙/超限原因并保留成功项/输入；不能降级成缓存或忽略限额 |
| A-DD-V05 | 自动暂存间隔/保存交错时序（T17） | 连续输入、停顿、慢 put、保存期间输入、旧 put 迟到、放弃后迟到、计划上下文 | 可控 `UiScheduler` 时钟 + `DraftService.put HOLD`（文本）/`StructuredDraftDouble`/`DelayedSaveDouble`；真实 Core 再跑 J08～J11/J19/J20 | 最近成功完整稿可恢复；不增版；保存后新输入先改绑再暂存；同序异内容不覆盖；新成员移除按正式身份确认；旧稿不覆盖/不复活；阈值满足实测目标 | 调整防抖/最大间隔/暂停策略；保存期间暂停新 put；真实 Core 核对绑定/冲突；不牺牲不丢输入 |
| A-DD-V06 | Core 真实语义联调（草稿/结构/pending/资源/章版/计划） | 组长标准夹具 + 真实 Core/临时项目库；J19～J24、T01/T02/T06/T12/T15/T17/T18 的 A 部分；整书 N/M/B/C、双类分镜草稿、未知恢复、同图准备、DecodeBudget、计划步骤 | 用 A-DD-Txx 参数化/替换替身到真实 Core；对照替身与真实结果；记录环境/输入/步骤/证据 | 真实语义与设计一致：N/M/B/C/独立切章、草稿改绑、pending/receipt/ack、结构/引用冲突、资源保护、计划反馈/Write.step、预算限额与恢复全部可断言 | 记录复现步骤交组长评审；按已定规则调整 A 内部实现，不私改冻结契约；真实进程恢复/事务/验环/影响不得用替身结论替代 |
| A-DD-V07 | JavaFX 无头/显示环境 UI 可测性 | 注册/路由/关键控件/快捷键/离开三选一/计划阻断/保存菜单状态/FX 心跳 | 本地显示环境跑 UI 冒烟；CI 评估 headless JavaFX/虚拟显示；控制器测试不依赖 UI；记录环境 | UI 用例可通过或有明确记录的环境限制；无 FX 阻塞/无后台解码；迟到回填 0；不虚报通过 | CI 无法跑 UI 时控制器测试为主门禁并保留本地/手工证据；记录待补 |
| A-DD-V08 | 中文/空格路径与平台兼容性 | 中文及空格路径导入 TXT/图片、重开、预览；长文 TextArea | 目标平台手工+自动测试；路径仅作 `Path`；长文实测 | 路径可读写、原文/图像按内容可用；长文输入响应可接受 | 路径失败交 Core/平台层处理；A 不自行拼路径/绕过授权；长文性能问题记录并降级/报告组长 |
| A-DD-V09 | 计划步骤交接（A-D02，必做） | `Location.plan/step`、`UpdatePlanService.get/feedback`、`READY/RUNNING/AWAITING_ACCEPTANCE/BLOCKED/DONE`、目标/修订失效、STARTED/READY_TO_ACCEPT 响应丢失 | `PlanFlowDouble` + 真实 UpdatePlanService；A-DD-T42/T43；覆盖目标失效、STARTED 丢失、保存失败/未知、正常完成、反馈未知、显式退出 | 失效普通保存调用 0；打开不发 STARTED；STARTED 前/在途/未知阻断；成功保存带 `Write.step` 由 Core 同事务 DONE；`SAVED` 只核实；保存失败且手稿有效复验后 READY_TO_ACCEPT；任何未知只查原键不重发；明确 EXITED 后即便保留对象也可独立保存。旧确认、未决重确认零新增写入。受限 ACTIVE 仅允许确认重存原手稿 | 先按组长/契约修 A 交互与状态机；反馈/计划语义交组长真实 Core 确认；不用静默转普通编辑或伪报失败降级 |
| A-DD-V10 | 整书 N/M/B/C 与 J19/J20 | 书 1/书 2/书 3、独立切章/恢复、改章/新增/移除/冲突/回滚/草稿恢复 | `StructureFlowDouble` + 真实 Core；A-DD-T44/T45/T25/T33 | 组合锁定 M 与章当前 C 分离；纯调序只增书版；改章 B≠C CHECK Change(B,C)；书 3 `[下1,上1]`，书 4 `[下3,末1]`。移除不动章资产/指针/历史/引用和资源；冲突整单不写保持完整调整；草稿不静默跟随 C | 内部实现按组长 v1.0 §3.1.6 调整；真实 Core 联调缺陷记录/修复；不改冻结契约 |

**风险与降级**：

| 风险 | 影响 | 预防/验证 | 降级/处置 |
| --- | --- | --- | --- |
| 公共 `test-support` 结构/项目/依赖/计划/整书草稿替身尚未实现、文本夹具有限 | A 无法仅靠 fixture 覆盖 F05 主流程/真实恢复 | 模块测试源集维护契约一致替身，接口不降级；真实 Core 就绪后必须重跑；请求组长扩展公共夹具 | 先用模块替身推进 A 控制器测试；真实 Core 结果单独记录，不用替身/模拟 reopen 冒充验收 |
| 真实 Core `ShotOrder`/整书草稿/计划/预算语义实现差异 | 影响保存/恢复/交接 | 按组长 v1.0 与 §5.1 已确定语义实现；D3 起分批真实联调（J19～J24、J15/J18） | 记录复现/证据交组长评审，调整 A 内部实现，不改冻结签名；不把未联调写为通过 |
| JavaFX 长篇 `TextArea`/大量列表/图片内存 | 卡顿/内存高/超限失败 | V01/V04/V07/V08 实测；虚拟化、按需、后台解码、限额 | 限制缓存/并发/预览尺寸/原文限额；超限明确失败不截断；长文性能问题记录并回报组长 |
| 自动暂存/保存交错竞态 | 新输入丢失/旧稿覆盖/正式身份错位 | V05/T33～T39 注入；先改绑再暂存；同序异内容拒绝；未决全入口拦截 | 不把回执当清空依据；保存期间暂停新 put；冲突保留输入交 Core 核对；撤销不复活临时成员 |
| 计划步骤失效/反馈丢失/错误转普通保存 | 正式保存绕过步骤导致后继不推进 | V09/T42/T43；`canSave` 统一入口；未知只核对原键 | 失效阻断 Core 调用为零；只有显式退出才普通保存；反馈/保存未知保留原键，不重发/不伪报 |
| preview/准备句柄泄漏、误删共享资源/误报损坏 | 资源破坏/占用 | T10/T12/T17/T08 计数断言；后台解码后关闭并还额度；预算失败不登记 BROKEN | 幂等 close/try-with-resources；不释放 UNKNOWN 保护；异常报告 Core 不强行清理；恢复后重试 |
| 真实双平台/GUI/DecodeBudget 环境不可用 | 交付物未实测项 | 先控制器测试+本地 UI 冒烟；D1 起安排测试/联调；记录环境 | 未实测项明确标“待验证/待联调”，不虚报；列为集成/交付缺口由组长协调 |

---

## 4. 开发任务及优先顺序

### 4.1 实现顺序与分批联调（每天可验收）

```mermaid
flowchart LR
    W01["D1: W01 骨架/装配/贡献"] --> W02["D1-D2: W02 项目入口与资产查询"]
    W02 --> W03["D2-D3: W03 设定/参考图/预览"]
    W01 --> W04["D2-D3: W04 Draft/Save 状态机"]
    W04 --> W03
    W01 --> W06A["D3: W06A TXT 读取/单章 P0"]
    W04 --> W06A
    W04 --> W05["D3-D4: W05 批量导入/手修/资源保护"]
    W03 --> W05
    W06A --> W07["D4-D5: W07 整书章节 N/M/B/C"]
    W04 --> W07
    W03 --> W08["D5: W08 脚本编辑/精确引用"]
    W04 --> W08
    W08 --> W09["D5-D6: W09 分镜编辑/筛选调序/双类草稿"]
    W04 --> W09
    W09 --> W10["D6: W10 计划交接/离开保护/pending/事件"]
    W10 --> W11["D10 条件: W11 P1 撤销/复制/移除"]
    W06A --> W06B["D10 条件: W06B P1 自动分章"]
    W12A["D1-D9 穿插: W12A P0 测试"] -.-> W02
    W12A -.-> W05
    W12A -.-> W09
    W12A -.-> W13A["D3/D5/D6/D8-D9: W13A 真实 Core/app 分批联调"]
    W05 -.-> W13A
    W09 -.-> W13A
    W10 -.-> W13A
    W13A --> W13B["D10-D11: W13B 回归/平台/交付"]
    W12A --> W13B
    W11 -.-> W12B["D10 条件: W12B P1 测试"]
    W06B -.-> W12B
    W12B -.-> W13B
```

> 依赖与并行：虚线表示穿插、分批接入或条件任务。W01 后 W02/W04 可并行，W04 先给出最小保存路径供 W03/W06A 使用；W06A 单章 P0 在 D3 必须可提供正式原文/章节资产供 Core 联调；W05 手修/资源保护在 D3～D4 提供正式画格；W07～W09 在 D4～D6；W10 在 D6 完成计划交接/离开/事件；**P1（W06B/W11/W12B）只在 D7 P0 功能目标验收有充分保障后安排（D10 视余量启动，排不下的报告组长并留痕），不得挤占 P0**。每天预留返工/集成余量，不能压低 P0 估算或删减 P0 验收。

### 4.2 开发任务表（按评审 A-D08 重算）

| 任务编号 | 实现内容 | 所属功能/需求 | 主要类或产物 | 依赖 | 预计用时 | 类别 | 计划日与可验收成果 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A-DD-W01 | `asset-editor` 包骨架、`EditorServices`/`AssetEditorModule`/`EditorContributions`、导航/工具面板/`EditorTabProvider`、`UiScheduler`/`RequestToken`；不添加第二窗口/全局状态 | 基础；PI-32；A01、A10 | `editor.app`、`editor.ui.contribution`、`editor.runtime` | 父工程/`core-api`/`ui-common` | 4 h | P0 实现 | D1：模块可编译/注册 A 的 PROJECTS/LIBRARY/EDIT 与导航/面板；重复 key 失败；无越权依赖 |
| A-DD-W02 | `ProjectEntryController`/项目列表/新建/打开/UNKNOWN核对；`AssetSearchModel`/`AssetBrowserController` 查询、分页、详情/版本/迟到；项目交接按 app 协调 | F04 A01、A10；PI-01～04、09、32、34 | `ProjectEntryController`、`AssetSearchModel`、`AssetBrowserController`、相关 Pane/State | W01 | 8 h | P0 实现 | D1～D2：A-DD-T01～T05、T40 控制器用例通过（替身；真实 Core 联调见 W13A）；资料库检索/分页/详情可用，失败保留旧页、迟到丢弃 |
| A-DD-W03 | `SettingsEditorController`/`ReferencePickerController`/`PreviewLoader`：设定字段、同名/保存、精确 Ref `detail` 取图、参考图关联/解除/预览、句柄/缓存/DecodeBudget 错误呈现 | F04 A04、A05、A08 准备；PI-04～06、08、13、14、05 | `SettingsEditorController`、`ReferencePickerController`、`PreviewLoader`、`SettingsEditorPane`、`ReferencePickerPane` | W02、W04 | 8 h | P0 实现 | D2～D3：**D2 设定首存最小链路可用**；A-DD-T06～T08、T17 控制器用例通过；准备/释放/句柄可观测 |
| A-DD-W04 | `DraftCoordinator`/`DraftState`/`SaveCoordinator`/`SaveAttempt`/`PendingCheck`/`EditCodec`：DraftId/序号/自动暂存/恢复/四态/统一提交检查、未决全入口拦截、旧确认作废与同次去重/外层内层 Lookup/CHECK/确认交付/先改绑再暂存/同序异内容/新成员待移除/撤销身份改绑接口 | 共享；F04/F05 A11、A12；PI-08、09、13、14、32 | `DraftCoordinator`、`SaveCoordinator`、`PendingRecoveryCoordinator`、`EditCodec` | W01 | 12 h | P0 实现 | D2～D3：**T17 文本/替身核心状态机通过**（T33～T39 逐步）；未决后新入口返回原 PENDING/Core 调用 0；同序异内容不覆盖 |
| A-DD-W05 | `ImageImportController`/`HandEditController`/`EditorJobTracker`：批量模式逐项准备/格式确认/独立 Write(无 DraftMark)/取消/准备释放/预算失败；手修目标基准/可选引用/格式差异/暂存释放/无准备保存/冲突/未知 | F04 A09；PI-05、07～09、12、13、33 | `ImageImportController`、`HandEditController`、`ImportBatchState`、`HandEditState`、`ImageImportPane`、`HandEditPane` | W03、W04 | 12 h | P0 实现 | D3～D4：批量导入与手修最小正式链路可用（A 侧正式资产）；A-DD-T09～T16 控制器用例通过（资源/保存替身）；准备/占用释放无泄漏 |
| A-DD-W06A | `Utf8TxtReader` 受控读取/限额/取消、单章 P0 预览与提交（`saveNovel` 首导）、`TxtImportController`/`NovelImportPane` P0 部分 | F05 A02 P0；PI-05、07、10、33 | `Utf8TxtReader`、`TextReadLimits`、`TxtImportController`、`NovelImportPane` | W01、W04 | 5 h | P0 实现 | D3：单章导入/取消/非法 UTF-8/超限不截断（A-DD-T18、T19、T23 相关）控制器用例通过；提供正式原文/章节资产给 W13A |
| A-DD-W06B | 离线识别独立标题、`ChapterSplitPlanner`/span/序言/未归属/纠误调整/回退单章 P1 预览整合 | F05 A02 条内 P1；PI-07、10 | `ChapterSplitPlanner`、`SplitProposal/TitleMatch`、`NovelImportPane` P1 | W06A | 3 h | P1 实现 | D10 条件：A-DD-T20～T24 P1 单测/控制器通过；六类分支/区间覆盖；P0 未稳则顺延并报风险 |
| A-DD-W07 | `NovelEditorController`/`NovelEditorPane`：加载 N/M/B/C、章节增删改名调序校对、移除仅退出组合、构建 `NovelEdit`、保存/冲突 `Change(N,current)`/`Change(B,C)`/重定基准/首导绑定改绑/整书草稿恢复 | F05 A03；PI-08、10、13、14、32 | `NovelEditorController`、`NovelEditState`、`ChapterDraft`、`NovelEditorPane` | W04、W06A | 8 h | P0 实现 | D4～D5：A-DD-T25、T44、T45 控制器用例通过（结构/草稿替身）；整书一次提交、纯调序只增书版、冲突保留完整调整、旧版可查 |
| A-DD-W08 | `ScriptEditorController`/`ScriptEditorPane`：脚本字段、来源书版/章序、引用用途表（含 MATERIAL→IMAGE/FRAME）、校验、保存/草稿/撤销接口 | F05 A06、A08；PI-04、06、08、13、14、17 | `ScriptEditorController`、`ScriptEditState`、`ScriptEditorPane` | W03、W04 | 5 h | P0 实现 | D5：A-DD-T26（脚本部分）控制器用例通过；来源旧版保持、引用具体版/用途正确、非法章节/空内容/类型不符阻止 |
| A-DD-W09 | `ShotEditorController`/`ShotFilterMatcher`/`ShotOrderPlanner`/`ShotEditorPane`：全序/选中/正文与引用、双类草稿（已有正文 `AssetEdit` 草稿、编排 `ShotOrder` 草稿）、筛选命中槽位/结构冲突/迟到、`ShotOrder` 提交 | F05 A07、A08；PI-04、08、11、13、14、34 | `ShotEditorController`、`ShotFilterMatcher`、`ShotOrderPlanner`、`ShotEditState/ShotOrderSnapshot`、`ShotEditorPane` | W04、W08 | 10 h | P0 实现 | D5～D6：A-DD-T27～T29 控制器用例通过；[丙,乙,甲,丁] 正确、非命中位不动、结构冲突保留本地/不写、双类草稿分开恢复/合并保存 |
| A-DD-W10 | `PlanStepHandoff`（A-D02 完整：定位/STARTED/失效阻断/退出独立保存/READY_TO_ACCEPT 恢复受限 ACTIVE/未知核对/Write.step）、`LeaveCoordinator` 离开三选一、`EditorEventRouter`、`PendingRecoveryCoordinator`、会话切换/迟到丢弃整合；各 Tab 生命周期 | 共享；A01、A10、A11、A12；PI-02、09、14、21、32、34 | `PlanStepHandoff`、`LeaveConsent`、`EditorEventRouter`、`PendingRecoveryCoordinator`、各 Tab lifecycle | W02～W09 中的 P0 项 | 8 h | P0 实现 | D6：A-DD-T38～T43、T03/T37 控制器用例通过；计划失效普通保存调用 0；离开/恢复/事件/旧会话/计划上下文符合设计；无自建主窗口/全局菜单 |
| A-DD-W11 | P1 A13 撤销/重做 + A14 复制/安全移除：`EditUndoController`/`UndoStack`/`UndoCommand`、`ShotCopyRemoveController`、`DependencyService.usage` 确认流/引用方展示/移除冲突重查、保存后正式身份改绑/不复活临时成员 | F05 A13、A14；F04 设定字段/参考图；PI-18、11、08、09、13 | `EditUndoController`、`UndoStack/UndoCommand`、`ShotCopyRemoveController`、UI 动作/确认面板 | W07、W09、W10；P0 充分保障后 D10 | 8 h | P1 实现 | D10 条件：A-DD-T30～T32 通过；复制独立身份/引用副本不串稿；移除查询失败停止/确认只移出编排/历史保留；撤销只改本地草稿 |
| A-DD-W12A | P0 测试与替身：模块 `ProjectFlowDouble`/`StructureFlowDouble`/`DependencyFlowDouble`/`PlanFlowDouble`/`ImageSaveFlowDouble`/`DelayedSaveDouble`/`StructuredDraftDouble`/`UiScheduler` 假；单元/控制器/组件测试随功能从 D1 穿插编写与回归；记录实测/未测/环境 | 全部 P0 需求；A-DD-T01～T19、T25～T29、T33～T45（37 条） | `asset-editor/src/test` 测试替身/数据/套件/测试报告 | 随 W01 起，D1～D9 持续 | 8 h | P0 测试 | D1 起逐项随功能提交；D7 P0 目标验收前所有 P0 单元/控制器用例有预期断言结果；不修改公共 `test-support`；真实 Core 未接入项明确标待联调 |
| A-DD-W12B | P1 测试：分章六例/属性测试、撤销重做/复制/移除 P1 用例、模块替身补齐 | F05 A02 P1、A13/A14；A-DD-T20～T24、T30～T32（8 条） | JUnit P1 套件/测试数据 | W06B、W11；P0 稳定 | 2 h | P1 测试 | D10 条件：P1 用例可运行并按设计断言；P0 未稳则顺延并留痕，不挤占 P0 |
| A-DD-W13A | 真实 Core/app 分批联调：D3 单章/手修/设置链路；D5 整书/脚本/分镜；D6 计划/离开/切换；D8～D9 J19～J24、异常恢复与缺陷修复；记录证据/缺口 | 全部 A P0；J19～J24、T01/T02/T06/T12/T15/T17/T18 的 A 部分 | 真实 Core/app 集成记录、缺陷单、修复提交 | W12A 对应批次；Core/app 接口可用；组长安排 | 6 h | 联调 | D3/D5/D6/D8～D9 分批接入，不等到最后：每批按对应用例真实断言；未具备条件/未授权项列阻塞/待验证；缺陷修复 |
| A-DD-W13B | D10～D11 完整回归、真实平台/窗口验证、性能/内存/资源限额初测（配合 J23/J24、Q08 等）、缺陷回归、文档同步与交付清单 | 全部 A；N01～N12 适用项；平台/容量 | 回归报告、平台证据、缺陷关闭记录、设计/测试文档同步 | W13A、W12A，若开展 P1 另含 W12B | 4 h | 回归/交付 | D10～D11：P0 回归与双平台/容量实测结果有记录；未实测项如实列明；P1 仅在 P0 达标后验证；交付物/操作边界可追溯 |

**工时汇总（按任务明细相加）**

| 类别 | 任务 | 合计 |
| --- | --- | --- |
| P0 实现 | W01 4h + W02 8h + W03 8h + W04 12h + W05 12h + W06A 5h + W07 8h + W08 5h + W09 10h + W10 8h | **80 h** |
| P1 实现 | W06B 3h + W11 8h | **11 h** |
| 测试（P0 + P1） | W12A 8h（P0）+ W12B 2h（P1） | **10 h**（P0 8h + P1 2h） |
| 联调与回归/交付 | W13A 6h（分批联调）+ W13B 4h（回归/平台/交付） | **10 h** |
| **总计** | 80 + 11 + 10 + 10 | **111 h** |

> 说明：P0 实现 80 h、P1 实现 11 h、测试 10 h（含 P1 测试 2h）、联调/回归 10h，逐项相加与总计一致；W06 已拆为 P0 单章读取/导入 5h 与 P1 离线分章 3h，原 8h 未少算。估算为计划投入，不构成交付承诺；D2/D4/D7 按实际耗时与失败数重估；跨平台/DecodeBudget/真实恢复不确定性高，优先保障 P0 主链与安全，若节点不足按组长规则列风险而不是压低估算或删减 P0。
>
> 若按 11 天每天 8 h 测算，容量为 88 h，仅 P0 与必要测试、联调及回归已需 98 h，差 10 h。含 P1 共 111 h，差 23 h。上述差额须在节点复核并报组长协调，不能默认靠加班消化。

### 4.3 11 天里程碑（按组长计划 §9.1 对齐）

| 天（建议） | 里程碑/目标 | A 侧每日可验收成果 | 依赖/风险/返工余量 |
| --- | --- | --- | --- |
| D1 | 骨架、项目与资产查询最小可用 | W01 注册/编译通过；W02 项目列表/查询骨架；W04 Draft/Save 基础开始；W12A 测试替身/用例框架开始 | 依赖父工程/公共接口构建；预留半天环境/返工 |
| D2 | 资产浏览 + 设定首存 | W02 项目/浏览/详情查询；W03 设定/参考图首存；W04 草稿/保存基础；D2 晚按实际重估 | 依赖 Core 首存/查询接口；若 Core 滞后，A 用替身完成控制器断言并记录 |
| D3 | 单章导入、手修、资源保护提供可联测正式资产 | W04 状态机完善；W05 批量/手修准备/保存/释放；W06A 单章导入；设定首存可用；**第一批真实联调（设定/单章/手修）** | D3 起真实 Core L05/L06 若可用即接；未可用则替身并记录缺口，不标系统通过 |
| D4 | 章节编辑与整书 N/M/B/C | W07 整书加载/编辑/冲突/草稿；W05 手修完善；章节正式资产可读；单元/控制器 T25/T44/T45 以通过为目标，记录实际结果 | 依赖 W04；预留 D4 晚返工；真实 Core 章版 J19/J20 若就绪则联调 |
| D5 | 脚本与分镜编排 | W08 脚本精确来源/引用；W09 分镜全序/筛选/双类草稿；**第二批真实联调（整书/脚本/分镜）** | 依赖 W03/W04/W08；J19/J20/J21/J22 真实接口逐步接入 |
| D6 | 保存恢复、计划交接、离开保护 | W10 计划 A-D02/离开/事件/pending；**第三批真实联调（计划/离开/切换）** | 依赖 W04/W07/W09；计划/交接接口未就绪用 PlanFlowDouble 并记录 |
| D7 | P0 功能目标验收与差距单 | W01～W10（不含 W06B）、W12A P0 单元/控制器测试运行并逐条记录；列 P0 缺口/失败；P1 仅在 P0 充分保障后才排 | 组长主持 P0 功能目标验收；冻结/返工优先 P0；不把功能清单当完成 |
| D8 | 密集联调、异常恢复与修复（上） | W13A：草稿/保存未知/重启查回/计划失效/交接失败/J19～J24 相关故障路径；修复阻断/P0 | 依据 D7 差距单；真实接口可用即接；预留返工余量 |
| D9 | 密集联调、异常恢复与修复（下）+ 性能/预算初测 | W13A：DecodeBudget/J23/J24、平台路径、长文/批量压力；修复与复验 | 真实 Core 预算/资源/D9 性能接口若未就绪，阻塞项单列，不用替身证明 |
| D10 | 完整回归 + P1 条件实施/测试 | W13B 回归开始；若 P0 达标且余量足：W06B/W11/W12B P1 与测试；否则全部资源转 P0 修复并记录裁剪/计划风险 | P1 仅 P0 充分保障后；未达进入条件不实施 P1，按组长审批留痕 |
| D11 | 平台/最终回归与交付 | W13B 完整回归、Windows/macOS 可用性/窗口验证、文档与交付清单、未实测项如实列明 | 最终证据可追溯；不虚报未运行的平台/真实服务项 |

> 按团队 11 天计划执行，D7 为 P0 目标验收节点；未实测项持续标“待验证/待联调”，不将设计用例标为已通过；P2 不提前实现。

---

## 5. 已落实评审事项与仍需实测项

### 5.1 已按评审落实，不再作为待组长确认事项

| 事项 | 落实位置/结论 |
| --- | --- |
| A-D01 SRS/README 基线 | 以正式 SRS v1.1、README 及组长分册为准，保留 PR #8 对原始文档的恢复记录 |
| A-D02、A-R01 计划保存 | 详细设计 §3.2.6 F05-A5、§3.2.8 类 7、§4.6、F05-P6/UI2；测试 A-DD-T42/T43、A-DD-V09 |
| A-D03、A-R03 章版基准 | 详细设计 §3.2.3/3.2.4/3.2.6 `saveNovelDecision`/3.2.8 类 3/UI2；测试 A-DD-T44/T45、A-DD-V10 |
| A-D04、A-R02 保存状态机 | 详细设计 §3.1.8 类 11/12/16、F05-A5/A6、§4.2；测试 A-DD-T33～T39、T42、T43 |
| A-D05 初始化/交接 | 详细设计 F04-A1、ProjectEntryController、§4.4；测试 A-DD-T01～T03 |
| A-D06 引用/版本 | 详细设计 F04-A3/A4、§3.2.4 表 F05-2、类 8/11/12；测试 T07/T08/T09～T11/T26/T27 |
| A-D07 夹具/环境 | 本文 §1.2/§1.3/§2.5/§3；详细设计 F05-A1 受控读取/限额、PreviewLoader DecodeBudget 对齐；V01/V04/V06 |
| A-D08 工时/排期 | 本文 §4：P0 实现 80h + P1 实现 11h + 测试 10h + 联调/回归 10h = 111h；D1～D11 安排测试/联调前置 |
| A-D09 语义收敛 | 详细设计 §5：C-A01～C-A10 已确定规则全部固化，不再列待确认接口/范围问题；只保留 §5.2 实测参数 |

### 5.2 仍需实测/联调的技术参数与待报告风险（不是接口待决）

| 编号 | 参数/事项 | 当前初值/处理 | 验证与失败处置 |
| --- | --- | --- | --- |
| V-A01 | 原文读取硬限额/内存 | `maxSourceBytes`/`maxSourceChars` 配置注入，初值待实测；超限明确失败不截断 | V01；调整 buffer/限额并记录 |
| V-A02 | 自动暂存间隔 | 800 ms / 5 s 初值（配置） | V05/T17/T33/T34/T37 实测调整；失败保留输入/上次稿 |
| V-A03 | 列表/缩略图/缓存 | limit=50；缩略图 160×120；LRU 64 MiB 起测；按解码字节淘汰 | V03/V04/V07 实测；超限降级/重试 |
| V-A04 | DecodeBudget/并发/J23/J24 | 共享 Core 预算：单边 16 384 像素、总像素 3 200 万、并发额度取 256 MiB 与最大堆 1/4 较小值为起测配置；A 默认串行导入/准备、预览并发≤2 | V04、J23/J24 实测；失败不登记 BROKEN、保留成功项/输入，额度/句柄释放归基线；与 Core 结果联调记录 |
| V-A05 | 真实 Core/app 联调与恢复 | 用真实 Core/临时项目库替换替身；J19～J24、T01/T02/T06/T12/T15/T17/T18 | 分批联调（D3/D5/D6/D8～D9）；真实进程恢复/事务/验环/影响不可由替身证明；缺陷记录/修复 |
| V-A06 | JavaFX 可测/响应 | 控制器假 UiScheduler；真实 JavaFX UI 测试/无头条件待确认 | 实测 FX 心跳/取消/迟到回填；环境不可用如实标注 |
| V-A07 | 双平台中文/空格路径、长文 TextArea | 路径仅作 Path；长文受控读取/后台 | 双平台/长文实测；失败原因记录/报告组长 |
| V-A08 | 计划/整书/分镜草稿真实语义 | A-D02/A-D03/A-D04 已固化规则 | V09/V10、A-DD-T42～T45/T33～T39 真实 Core 联调；与实现不符按组长设计修正内部实现，不改冻结契约 |

> 后续实测/联调发现的问题与证据同步更新本文与 `detailed-design.md` 版本历史；确认结果与未实测项分开记录，不将待验证写成通过，不修改冻结公共接口契约/SRS。
