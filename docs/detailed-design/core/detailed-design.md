# PanelWeft 详细设计说明书 · 核心资产引擎与公共基础设施

**组长分册　v1.1 · 2026-12-25 定稿**　核心设计与全组集成由项目组长负责。工程参照 [PR #3 的 2cd96f3](https://github.com/kele-buding/PanelWeft/commit/2cd96f3b98993cf9464b52559a2920460be48d60)。本册与[测试与实现计划](verification-and-plan.md)配套。

**表 1　修订与证据状态**

| 版本 | 基于 | 修订范围 | 证据状态 |
| --- | --- | --- | --- |
| 0.1 | SRS v1.1、概要 v1.0、契约 v1.0 | 首次细化 F01～F03、项目存储、工作台与联测边界 | 设计待评审，生产行为待实现与验证 |
| 0.2 | 同上，基线与接口未变 | 本轮审查 D01～D03，明确章版基准、引用断点与解码预算，配套计划见 J19～J24 | 设计待评审，新增场景待实现 |
| 1.0 | 2026-12-24，组长 v0.2 与 A、B 评审修订稿 | 对齐章版、步骤、回执、资源预算与联调入口，核心机制沿用 v0.2 | 设计定稿，未引入生产实现或业务测试结论 |
| 1.1 | 2026-12-25，[PR #9](https://github.com/kele-buding/PanelWeft/pull/9) 后的 PR #10 定稿 | 串行导入、单图未决及安全交接、拒绝新清理、公共复用和 PNG 输出 | 沿用 158 个公共类型，D7 验两链、D10 核全 P0、D11 交付。用例待验证 |

**阅读顺序**　[引言](#intro) · [程序系统结构](#structure) · [版本](#f01) · [依赖与复核](#f02) · [增量更新](#f03) · [持久化](#storage) · [工作台](#ui) · [公共运行机制](#runtime) · [追踪](#coverage) · [风险与变更](#risks)

<a id="intro"></a>

## 1 引言

### 1.1 编写目的

本册供组长实现核心服务及公共设施，供 A、B 在接口边界构造输入、处理冲突和核对联合结果，也供审查人与测试者从需求反查数据、算法、界面与失败条件。第 3 章给出三项功能的输入到输出，第 4 章给出同一项目内的持久事实与提交点。读完一次“甲 1 重绘、乙 1 上格换图”，应能判断哪一步可重试、哪一步只允许核对，以及旧页为什么仍能回放。

### 1.2 背景及职责

课程小组三人面向小说改编漫画的编辑、画师和排版者开发本地 JavaFX 应用。创作者在单活动项目内管理可回查的制作依据。组长负责 F01 资产版本管理、F02 资产依赖追踪与变更影响分析、F03 增量更新管理及跨模块一致性。A 主责 F04 创作资产管理、F05 小说改编编辑器，B 主责 F06 AI 创作与生成任务管理、F07 漫画排版与成品输出。公共设施不另计业务功能。本文仅规定交接数据与验收条件，编辑器内部、供应商、生成队列及渲染算法由相应负责人设计。

### 1.3 术语和表示

**表 2　核心术语**

| 术语 | 在本册中的判定方式 |
| --- | --- |
| 资产、版、位置 | `AssetId` 跨版不变，`VersionId` 标识不可变正式快照，`Ref` 必须同时匹配二者。版本号只用于该资产的版次与排序。位置属于具体成稿版。 |
| 当前、在用、可选 | 当前由资产指针决定。在用由启用的当前根沿制作边可达性决定。可选还受用途、可访问性和权限限制。三者不能相互推出。 |
| 原始与有效引用 | 原始值随正式稿固定。核实误记产生更正修订。计算使用最后核实值，查看历史可比较两者。 |
| DAG、DFS、BFS | Directed Acyclic Graph 为有向无环图。深度优先搜索 DFS 检查闭环，广度优先搜索 BFS 反查使用者。制作图用具体版本，等待图用步骤。 |
| 已受理、已提交、已交付 | 已受理仅表示本地操作身份可恢复。已提交以业务数据和成功回执共同落盘为准。已交付表示界面已落实确定结论并确认接收。 |
| 记号 | SRS-C 指功能需求，契约勘误 C 指冻结前修订，I 指工程初始化评审。P0/P1 遵循 SRS。类图箭头表示使用关系，算法块仅为内部伪代码。 |

### 1.4 参考资料与适用顺序

1. 项目组[软件需求规格说明书 v1.2](../../../02-小组文档资料/01%20需求/PanelWeft_软件需求规格说明书.docx) §§3～8 规定业务语义、数据、优先级和验收。项目组[概要设计 v1.1](../../software-architecture-design-v1.0.md) §§3～12 规定职责、依赖和部署。
2. [公共接口契约 v1.1](../../design/public-interface-contract-v1.0.md) 是公开声明与交互的唯一依据。[公共接口需求清单 v1.1](../../design-preparation/public-interface-requirements.md) §§4～7 保留提案来源及 R1～R9。方法在正文中可用接口名与方法名简写，参数和空值以冻结声明为准。
3. [工程初始化说明](../../development/project-initialization.md)和 [Maven 父工程](../../../pom.xml)给出实际可用代码。现有测试只证明快照所覆盖行为。本文新增类、数据表、图算法、业务视图、故障处置及性能参数均为**拟实现设计**。
4. [课程提交模板](../../提交包模板.rar)内的《ETC_01_详细设计说明书》和《项目评审基本要求》用于栏目与验收结构。原[设计准备任务书](../../design-preparation/design-preparation-taskbook.md)用于分工核对。快照中未见单独的详细设计任务书或 AGENTS.md，本次编制范围取组长下达的详细设计任务。
5. [模块 A 分册](../asset-editor/detailed-design.md)与[模块 B 分册](../generation/detailed-design.md)说明调用方行为。三册通过[全组定稿索引](../README.md)交叉核对。以冻结契约限定公开行为，准备材料与旧分支草案只作历史追溯。

<a id="structure"></a>

## 2 程序系统结构

### 2.1 工程边界与现状

以 `org.panelweft` 为包前缀。表中“依赖”仅列主源集可直接使用的本项目模块。JDK 21、JavaFX 21、JDBC、Jackson 与 JUnit 的版本由父 POM 管理。

**表 3　工程现状与目标责任**

| 模块与子包 | 依赖 | 快照已有 | 本轮设计的实现责任 |
| --- | --- | --- | --- |
| core-api · api | 无 | JDK 数据类型、服务和构造检查 | 固定声明，所有新算法放实现模块 |
| persistence · persistence | 无 | ProjectStorage、ProjectTransactions、驱动验证 | SQLite 独占、迁移、项目级会话与短事务执行 |
| core · core.asset、graph、plan、store、resource、spi | core-api、persistence | CoreParticipant 端口 | 项目内资产、内容、引用、问题、步骤、回执、资源与草稿的唯一写方 |
| ui-common · ui | core-api | 位置及 UI 契约 | 共享展示约定，业务标签持有自己的编辑状态 |
| app · app | 上述四个及 asset-editor、generation | 可启动外壳、显式注册、占位入口 | 手动装配、会话与平台、五个核心视图、跨模块事务协调 |
| asset-editor · editor | core-api、ui-common | A 消费端测试样例 | A 交付项目、库、编辑器与手改操作 |
| generation · generation.api、spi | core-api、ui-common、persistence | B 端口、调用样例 | B 维护任务、尝试、调用、候选记录及排版输出，仅写 B 数据 |
| test-support · testing | core-api | 可控内存夹具与故障注入 | 共用可观察断言，仅以 test 作用域接入，不装入发行包 |

**图 1　装配与业务协作。** 实线表示调用或注入，虚线表示联合操作的写入参与。图中 A、B 仅通过公共入口使用核心能力。

```mermaid
flowchart TB
  App["app · AppAssembly"] --> UI["工作台与核心视图"]
  App --> A["A · 项目与编辑"]
  App --> B["B · 生成与排版"]
  A --> API["core-api · 各自获准的服务"]
  B --> API
  UI --> API
  API --> F1["F01 正式稿与版本"]
  API --> F2["F02 依赖与复核"]
  API --> F3["F03 更新计划"]
  F1 --> G["校验、预计算与步骤复验"]
  F2 --> G
  F3 --> G
  G --> W["Core 写入协调与仓储"]
  App --> C["CandidateCoordinator"]
  C -.-> CP["CoreParticipant"]
  C -.-> BP["CandidateParticipant"]
  CP --> W
  W --> T["persistence · 同一项目事务"]
  BP --> T
```

### 2.2 调用与数据约束

- app 在启动时构造服务，项目切换时交接会话。公共接口的 `CompletionStage<Result<T>>` 在后台完成，调用者既不得在 FX 线程等待，也不得在写入器中等待下一笔写入。联合参与端口按契约 §6.3 同步执行，P2 的异步文件隔离和恢复在事务外。
- 一次编辑提交可同时触发 F01、F02、F03。Core 将拟改版、拟生效边、受影响原因差集和步骤转移放入同一份内部变更数据。Core 单方正式命令由 `WriteCoordinator` 驱动项目事务。被调用组件不自行提交、不把事件当触发数据库写入的依据。跨模块由 app 协调单一事务，B 不能取得 Core 仓储。
- 正式写入的共用入口依次核对权限与原键、持久受理、读取一致快照、事务外计算、短事务复验提交、交付回执与通知。受理、业务、失败登记是不同提交点，细节见 §4。无有效变化也返回可核对的成功回执，保持成稿、问题与计划不变，处理已覆盖草稿。 D1～D2 由组长在现有工作台和 UI 公共层提供后台作业、过期响应隔离、错误提示和原键回执示例，D3～D4 在 A 编辑与 B 页面共用暂存、保存中续写和离开检查。A、B 仍各自构造业务命令、处理字段与选择，不另设通用编辑框架。
- 查询以 `Query` 绑定会话与请求。使用 `Window` 时首批 offset 0、revision 空，后续沿用请求号和条件、使用上一批的 nextOffset 与 revision。按查询对应的单调修订读取，变化返回 `FAILED / STALE_QUERY`。禁止用时间代替修订。无结果的成功批次与读取失败分别显示。
- 确定失败报 `FAILED`。仅重名、版本及结构冲突为 `CHECK`。未能证明结果的有副作用操作为 `UNKNOWN / PENDING`。界面保留输入，按 §4 查原键。未受理、可确认未执行的普通参数错误不进入未知态。错误只给脱敏定位及诊断号。

## 3 功能模块设计说明

<a id="f01"></a>

### 3.1 F01 资产版本管理

#### 3.1.1 模块编号

F01，主责 SRS-C01～C04，均为 P0。受理 PI-03、04、06、08、09、15、16，并向原文、分镜、页面、手修及候选用例提供同一套正式登记逻辑。

#### 3.1.2 功能描述

新建时确定资产身份，修订时只追加不可变快照。读取可以精确回到历史内容、当时的章序和占用的图片。编辑冲突保留本地输入，允许比对后重定基准。停用仅改变选择资格，删除正式版本不进入首版命令集。

#### 3.1.3 与本模块相关的代码表和表

**表 4　F01 数据读写**

| 名称 | 类别 | 读写作用 |
| --- | --- | --- |
| Kind、Origin、Access、Purpose、Action | 契约枚举 | 输入和输出。分别解释内容类型、创建方式、可达性、查询用途和操作 |
| asset、asset_version、asset_history | Core 表 | 核对当前指针、版本归属及状态，追加完整版本和操作历史，更新当前指针 |
| novel_source、chapter_member、order_member | Core 表 | 读入指定版本的组合，追加原文组合或更新分镜与页序 |
| version_link、link_correction、issue | Core 表 | 读取原始值及有效值，新增版的首组边与复核变化由 F02 一同登记 |
| draft、draft_floor、operation、resource_hold | Core 表 | 读写提交次序与提交结果，交接资源保护。详见 §4 |

#### 3.1.4 输入信息

- 一次列表请求传 `Window` 和 `Filter`。名称以 `strip()` 去首尾空白，再用 `Locale.ROOT` 转小写生成比较键。搜索是文字包含，空片段不过滤，SQL 用绑定参数与 `instr`，不解释通配符。按键、资产 UUID 升序。默认 MANAGE 排除停用，显式管理与 TRACE 能查旧稿。SELECT、GENERATE、LAYOUT 结合类型和可用性判断新选资格。
- 单版查 `Ref`，历史列表查 `AssetId`，对照按从左到右给同一资产两个 Ref。任何写入先核实当前项目。编辑保存传 `Write.submitted`，次序非负。`AssetEdit` 追加传原版和 `baseLinkRevision`，新建两者皆空。整书只以 `NovelEdit.base` 和 `ChapterEdit.base` 表达版本依据，图修订由 Core 读取并复验。正文、名称、来源备注、变更说明按契约 §§3.2、4.1 保留语义。图片来自已核实的资源，不能凭任意路径构造引用。
- 切换传 `current,target`，恢复传 `current,source,linkRevision`，启停传 `current,expected,active,usageRevision`。均以曾展示给用户的值为准。来自不可信视图的名称、相同行号、页码均不能替代精确版本。

#### 3.1.5 输出信息

`search` 返回摘要批次，`summary` 同一快照读取当前版号和历史总数。`detail` 一次还原版本名、内容、原始及有效边、更正列表和生成依据。`versions` 依版号降序，版本身份升序打破并列。`history` 按提交次序倒序，包括切版、恢复、启停及更正，首建前值为空，后值是操作后的当前版。`compare` 返回 `Diff`。不向 DTO 塞入图片字节或文本标记。

写入成功的 `Receipt.versions` 以主稿在前、变动成员在后，`Binding.local` 对应本地草稿，`saved` 与 `versionNumber` 记录那次实际结果。页面和分镜仅调序时传结构修订而不造内容版。`affected` 按受影响成稿版去重。界面据本次回执确认交接，再查最新摘要，不能用历史回执回退当前指针。

#### 3.1.6 算法

**A. 快照、冲突与编号。** 类型化内容由 `SnapshotCodec` 以固定字段和模式版本编码，解码时按 Kind 选择已注册类型，不根据输入类名反射加载。指定版读取只使用该版所指对象。文本保留换行、动作与对白，图片只记 ResourceId，页面包含有序具体用图。原文完整源文本只保留一份，后续组合按章版逐项还原。关系事实与 JSON 投影的核对见 §4。

```text
F01  ·  正式稿登记内部步骤
  受理前查同键同意图，已有结果立即返回
  取得独占执行权后，读取基准、重名候选、结构修订、版本与引用
  校验输入、首存或追加条件、重名证据，生成拟写集合
  若普通保存与原版等价，在同一短事务中复验基准和相关占用
      处理已覆盖草稿，重绑较新输入，结清本次准备，不新增正式引用
      写原 Ref 和编号的 changed=false 回执并返回，不完成要求新稿的步骤
  为变化的成员预分配 UUID，构造全部拟提交关系，调用 F02 预计算
  在串行写事务内
      复验会话、权限、原版、引用修订、资源和所有计算依据
      对每个变化资产，用该资产 MAX(version_number) 或 0 加 1
      新资产先写预分配指针，写齐同批所有版本行，再写组合成员及实际边
      更新当前指针和历史，交叉校验组合与快照投影
      登记 F02 差集，必要时核实 F03 步骤并绑定正式成果
      转换占用、处理草稿、写原键回执
  确认提交后分发事实，回执不明转原键核对
```

等价判定比较规范化后的展示名（保留大小写）、具体内容、有效引用及位置、章版组合或页面版式。按稳定位置和用途比较引用的多重集，保留重复用图位置，纯提交次序不改变关系。手修以已核实的原图身份比较。可选说明不单独制造版本，也不回写旧备注。摘要可用于快速排除相等，最终以完整值核实。恢复另存是明确的新版本动作，不能被普通保存的等价短路吞掉。版本号用有符号 64 位整数并检查上溢。唯一约束冲突整笔回滚并诊断，禁止用预留号或重排历史补洞。

**B. 分类型提交。**

**表 5　正式入口与分类型校验**

| 正式入口 | 具体判定与结果 |
| --- | --- |
| `save`、`importImage` | 设定正文保存描述。脚本的剧情、动作、对白至少一项非空。既有分镜允许空白待补。手修锁定原 FRAME，使用准备凭据或该稿受保护原件。普通手工记录 MANUAL，导入与外部手修记录 IMPORTED，真实或模拟候选按来源记录 GENERATED，另由 Mode 区分。导入按批固定类型、逐文件提交。 |
| `saveNovel` | 首导非空源文、至少一章。按 UTF-16 左闭右开验证每段从上一段 end 开始、不切断 CRLF 或代理对，最后到全文长度。标题非空，正文可空。A 负责单章或 P1 识别及预览。后续只交整书基准、成员、删除集合与改稿，不重送 source。校验本地号与章身份唯一，按下述规则核对旧章归属与编辑基准，缺章须等于确认移除集合。改章增章版，调序仅增书版，任一冲突整单拒绝。 |
| `saveShots` | 对项目完整有序列表验结构修订，新项无 base 且有 SHOT 内容，既有项编辑基准一致。P1 复制分配新身份，移除逐一验 Usage 修订并保留历史。A 首版仅全序调序，按脚本查看只读。Core 服务层 K12 直接带筛选参数时从现有全序找出确切脚本版的槽位，仅允许在这些槽位内置换同一成员集合，不增删、复制或夹带编辑。分镜当前版、筛选归属或全序改变，均推进 shot_rev。 |
| `savePage`、`reorderPages` | 新页核对 orderRevision，版、页格边、末尾成员和页序修订一起写。旧页核对原页与 linkRevision。单格 FULL，双格 TOP、BOTTOM，切单格需明确 keepFrom。拒绝用改版式绕过局部换图。调页序核对完整成员置换，只推进 page_rev。 |
| `replaceSlots`、`adopt` | 前者验证勾选位置与其余逐因决定，后者在联合事务接收 B 核实过的候选。共用正式登记和影响计算，分别见 §3.3、§4。 |

**整书修订的判定顺序（审查 D01）。** `StructureOperations` 对非首导先检查 `N = NovelEdit.base` 与原文当前 Ref。二者不一致即返回 `CHECK / VERSION_CONFLICT` 和 `Problem.differences` 中的 `Change(N, 当前原文)`。从历史版继续时，可以先对照并将改动逐章移到现行组合，也可以明确执行 `switchTo` 或 `restore` 后重读原文。两项历史操作各有独立确认、操作键和事务，只改变原文当前指向，恢复另存还追加一份复用原章版的书版。以重读的书版为 N，按 AssetId 比对新增、保留和移除的章，差异由 A 展示、用户取舍。历史章若已退出当前组合，可明确将其文字作为新章录入，沿用原身份则须先切回或恢复包含该章的组合。不得按序位覆盖、静默丢稿或把历史组合直接当现行组合提交。

从 `chapter_member(N)` 建立按章 AssetId 索引的有序清单。对每个旧章，M 是清单锁定的章版，B 是 `ChapterEdit.base` 指定的编辑起点，C 是该章独立的 `asset.current_id` 所指版。M、B、C 须同属本项目同一章，B 须可核实。若旧章不属于 N，按非法引用拒绝。提交时按以下次序处理，先识别未改动的组合成员，再检查会改变用版的编辑。

1. 新章以唯一 `local` 和空 B 提交，创建独立启用资产，首版为 1，当前指向首版。旧章不得借空 B 冒充原身份。未列入的旧章身份集合须恰等于已确认的 `removed`，只从新组合移除，不停用、不删除、不移动章指针。
2. B = M 且标题、正文与 M 相同，直接复用 M。即使 C 已变化，调序也只新增书版。组合及书名均未变走普通等价分支。
3. 改章或明确更换用版时，B ≠ C 即整单返回 `CHECK / VERSION_CONFLICT`，用 `Change(B,C)` 标出冲突，保留全书输入。用户可撤去该章改动保留 M，或对照 B 与 C 后明确以 C 为新起点，手动保留、调整或舍弃自己的文字，再以同稿更高次序和新操作键提交。B = C 时，即使 B ≠ M 也允许继续。内容等于 C 则组合选用 C，不重建章版。否则在该章历史最大号后另存，章指针移到新版，组合引用新版。
4. `VersionWriter` 在同一写事务复核 N、成员归属、改章与换版所依据的 C 及图修订，冲突则整批回滚。新章、改章、原文新组合、相应指针、影响差集、草稿交接与成功回执一并提交，提交后才通知。先前单独确认的切换或恢复不随本次失败撤销。

**例。** 书 1 为 [上 1，下 1]，修订成书 2 [上 1，下 2]。切回书 1 时下章当前仍为 2。只调序得到书 3 [下 1，上 1]，下章仍为 2。此时据下 1 改字会遇到 B = 下 1、C = 下 2 的冲突。对照后改以 2 为起点并保留不同的新文字，提交得到下 3 和书 4 [下 3，上 1]。若此后独立切回下 1，书 4 仍读下 3。另将书 1 恢复另存为书 5 只复用 [上 1，下 1]，不重建章节。

**在用与影响。** F02 比较事务前后的启用资产当前根及沿制作边可达的精确版本。章与原文各自作为根，组合成员及选章出处仅用于还原和核实。新增章进入在用，移除不使仍启用的章退出。书版变化只从实际整书输入追踪，独立切章或恢复章只从该章的实际输入追踪，均不改任何既有组合。改章同时增书版时合并两路影响，保留各原因和位置。旧版若仍由在用成稿实际引用则继续在用，否则退出当前范围，历史仍可查。

**C. 查看、比较与历史操作。** `compare` 先在一个一致读视图组装两份 Detail，用有效 Link 作多重集键。遍历左侧冲抵右侧相同项，未匹配的原位置列 removed，剩余右项按原序列 added。相同位置和用途的一减一增并排标换版，多义时保留两行避免错误配对。均摊时间和额外空间为 O(L+R)，L、R 是两侧边数。文本按字段并排，按行扫描公共前后缀，中间差异块着色，耗时与文本总长度线性，不声称给出最短编辑脚本。章序按成员身份和序位比较，页面按位置比对。图片分侧取得读取句柄，独立等比显示并在切换时关闭，不可读的一侧显示断点。

**表 6　历史操作的生效范围**

| 动作 | 复验与生效点 | 不变项 |
| --- | --- | --- |
| SWITCH_VERSION | 同一资产、目标可读且 current 未变。指针变动才写历史并复算。重选当前版无变化 | 版本数、历史快照、已使用旧版的下游 |
| RESTORE_VERSION | 当前版未变，来源和核实修订仍有效，必要内容可读。按来源内容及核实边另存，`restoredFrom` 指回来源，保留实际来源依据。重复选当前版无动作 | 来源本身与中间历史。原文复用确切章版，不覆盖章内容 |
| SET_ACTIVE | `usage` 取得所有使用位置，复验使用修订与预期启停。变化时写历史并独立发 ASSET_STATE_CHANGED，停用与重启用分别重算 | 正式版本、资源保护、原位置。禁止删除被引历史 |

#### 3.1.7 处理流程

**图 2　原稿竞争、等价保存与正式增版。** 原键重放在本图基准检查之前完成。

```mermaid
sequenceDiagram
  participant A as 编辑器
  participant S as Core 保存服务
  participant W as 统一写入器
  participant V as 核心视图
  A->>S: 冻结第 n 次编辑和原版
  S->>S: 读取计算快照，整书核对组合与章版基准
  S->>W: 交付差集和预期修订
  alt 原稿或待改章的当前版冲突
    W-->>S: 回滚业务并登记冲突
    S-->>A: CHECK 保留输入
    A->>V: 查看旧稿与现行版
  else 无有效变化
    W-->>A: 原版绑定和 changed=false
  else 确认增版
    W->>W: 写成稿和问题并提交回执
    W-->>V: 通知重读
    S-->>A: 新版绑定，第 n+1 次输入继续保留
  end
```

#### 3.1.8 类设计

**图 3　查询与登记分离，共用同一组版本事实**

```mermaid
classDiagram
  AssetQueryService <|.. AssetQueries
  AssetCommandService <|.. AssetCommands
  VersionService <|.. VersionOperations
  StructureService <|.. StructureOperations
  AssetQueries --> AssetRepository
  AssetQueries --> SnapshotCodec
  VersionOperations --> AssetRepository
  VersionOperations --> VersionWriter
  AssetCommands --> VersionWriter
  StructureOperations --> StructureRepository
  StructureOperations --> VersionWriter
  VersionWriter --> WriteCoordinator
  VersionWriter --> ImpactAnalyzer
  VersionWriter --> StepTransitions
```

**表 7　版本服务与内部操作**

| 内部类与持有对象 | 关键内部操作和失败处理 |
| --- | --- |
| AssetQueries，持版本、资源与关系仓储 | `loadExact(ref,purpose)` 组装 Detail。先查项目与资产，再查版归属，分别报 SESSION_INVALID、ASSET_MISSING、VERSION_MISSING。`freezeExport` 由同一读取快照取得并保护原件，见 §4.7 和 §6.4 |
| AssetCommands、StructureOperations，持 VersionWriter 与结构仓储 | `stage(edit,base)` 生成按本地稿关联的候选变化集。`StructureOperations.resolveChapter(M,B,C,edit)` 判定复用、换用、增版或 VERSION_CONFLICT。分镜及页序修订冲突返回 STRUCTURE_CONFLICT，字段不合法返回 INVALID_ARGUMENT |
| VersionWriter，持编码器、写入协调器及 F02、F03 组件 | `prepare(snapshot,changes)` 返回拟增版本及影响差集。`append(prepared)` 只在已绑定写事务内分号、落表、组装 Binding。图依据变化时抛弃预计算 |
| VersionOperations，持资产与关系仓储 | `diff(left,right)` 返回左右详情和增删引用。`move(current,target)` 复验后只移指针。`restore` 经 VersionWriter 登记，不可读返回 RESOURCE_UNREADABLE |

#### 3.1.9 应说明的问题与限制

同项目同类且比较键全等才提示重名，排除自身。重名用新键和原证据继续，命中集变化再次核对。`VERSION_CONFLICT` 含用户所见和现行 Ref，不能用令牌跳过。更正会使 linkRevision 过期，即使版号未变也须重查。从第五版切回第四版后，摘要显示当前 4、总数 5，下次普通有效修订仍取 6。仅展示版次不具有写授权。

#### 3.1.10 界面设计与说明

从资产详情进入历史，选一版查看只读快照、选两版比较。切换与恢复为分开的确认动作。停用确认先展示引用者和历史位置，撤销确认不提交。其他标签收到新版本事实后只提示对照。控件、禁用条件与缺图行为见 §5.5～5.6。

<a id="f02"></a>

### 3.2 F02 资产依赖追踪与变更影响分析

#### 3.2.1 模块编号

F02，主责 SRS-C05～C09、C15、C16，对应 PI-17～19，首次文件核对还涉及 PI-05、31、34。C15 的局部只读图为 P1，双向路径列表、断点定位、问题和逐因复核均为 P0。

#### 3.2.2 功能描述

例中 V1 是圆形袖章，V2 改为菱形。甲 1 与丁 1 都用 V1，乙 1 上下格分别用这两幅画。采用 V2 应得到三个受影响成稿和乙的两条证据路径。保留丁的旧袖章仅处理丁的这次原因。甲 2 已采用也不能把乙上格从甲 1 偷换为甲 2，或把甲 1 的问题转给甲 2。

**图 4　制作方向与反查方向。** 实线从成稿到实际用版。V2 已是当前版，但仍从 V1 的反向索引找使用者。丙 1 无制作边。

```mermaid
flowchart LR
  Y["乙 1"] -->|TOP| A["甲 1"]
  Y -->|BOTTOM| D["丁 1"]
  A -->|角色| V["设定 V1"]
  D -->|角色| V
  V -. 同资产当前指向 .-> N["设定 V2"]
  B["丙 1 空镜"]
```

#### 3.2.3 与本模块相关的代码表和表

**表 8　F02 数据读写**

| 事实 | 类型与操作 | 在内存中的表示 |
| --- | --- | --- |
| asset、asset_version | 读当前、启停、版次、可用性。更正推进 link_rev | 按 AssetId 索引当前及各版。节点为具体 Ref |
| version_link、link_correction | 读生效组，写整组边和更正历史 | 正向 out[成稿]、反向 users[实际输入]，值为位置边列表，反向检索也不颠倒 Edge 本身 |
| project、resource | 读取图修订、资源及访问轮次 | `graph_rev` 标识完整关系快照。资源到持有版本为反查入口 |
| issue、issue_position、issue_record | 读写问题、位置证据与追加历史 | 按原因键匹配，按成稿 Ref 聚合 Impact。Use、IssueKind、IssueState 与 Choice 为代码值 |

制作关系唯一来源是 `version_link.revision = asset_version.link_rev` 的行。零修订为首建组，更正可形成空组。位置边的存储身份为成稿版本、关系修订、序号。内存快照按项目和修订隔离，可丢弃重建。问题证据指回关系行，不建立另一套可写的图。

#### 3.2.4 输入信息

- `correct` 接受明确成稿、所见 linkRevision、完整核实列表与非空原因。先校验每个 Ref 的项目、资产与版本归属，再按下表核实输出类型、用途与输入类型。位置必须能在该版定位。保留真实位置差异，拒绝同一槽位相互矛盾的用图。
- `usage` 给资产号，覆盖其全部历史位置。`trace` 给准确起版及 INPUTS 或 USERS。`impacts` 不指定成稿时取当前待办，指定时取该版的问题及处理历史。`paths` 用问题 UUID 选证据。
- `review` 的 Decision 必须和所见问题号、修订、成稿、实际版、目标版一致，且理由非空。`recheck` 要求问题号与修订。首次资源异常没有问题号，由 Core 内部核实。

**表 9　制作引用的用途与类型校验**

| 成稿及上下文 | 允许的用途与具体输入 | 限制 |
| --- | --- | --- |
| 角色、场景、道具 | REFERENCE_IMAGE → IMAGE | 新选须可用。解除不删除原图，不能把另一角色当参考图 |
| 脚本 | SOURCE → NOVEL 或 CHAPTER | 选章必须带成对的 sourceNovel、chapterIndex，核对该书版对应序位恰为此章版。整书和其他用途不得夹带这对值 |
| 脚本、分镜 | CHARACTER → CHARACTER、SCENE → SCENE、PROP → PROP、MATERIAL → IMAGE；已明确借鉴的画格按 MATERIAL → FRAME 登记 | 以用户实际登记为准。合法历史版本可选，不按展示名推断来源。分镜另可有零或一条 SCRIPT → SCRIPT |
| 手绘、导入、手修画格 | 已知分镜用 SOURCE → SHOT，设定和素材按上行对应类型登记 | 无已知输入可空。登记借鉴其他画格仍验环，不把目标原稿或版本沿袭自动连边 |
| 生成画格 | 采用候选的实际 inputs，其中 SOURCE → SHOT 一次，其余为确认使用的角色、场景文本版 | 与 GenerationSource 逐项一致。重绘目标单独保留，不附加制作边 |
| 页面 | PANEL → FRAME | 对应 FULL 或 TOP、BOTTOM。逐处等同正式布局，不允许通过更正改变画面 |

原文章节组合、分镜或页面编排、复制与恢复来源不作为制作边。新提交引用的非法用途、缺版、跨项目、资产自引返回 `FAILED / ILLEGAL_REFERENCE`，新增选材若原件不可读返回 RESOURCE_UNREADABLE。现有不可读引用仍允许查询、定位和纠正，不能静默删除。映射依 SRS-A08 与 C06/T07 覆盖借鉴历史画格的正例，初始化 Fake 的较窄支持范围不能充当正式拒绝规则。

#### 3.2.5 输出信息

`Usage.revision` 使用保护全部使用位置的 graph_rev。`Batch<Trace>` 每项是一条有序位置路径，断点设 broken，保留可查的实际版号、当前指向、在用标志及 Access。`Batch<Impact>` 按资产身份与版次排序，每个成稿版只出现一次，各 Issue 独立保留 actual、target、位置与记录。更正、处理、复查返回回执。引用闭环时 `Problem.cycle` 返回含重复首尾的具体 Ref 列表，`location` 带首个冲突位置，视图沿相邻版本对从拟提交边和已有边还原各位置，不增设错误字段。

#### 3.2.6 算法

**A. 整批校验。** 固定项目快照，先给同批所有新版本分配临时计算所用的正式 UUID，再整体覆盖各成稿的拟生效出边。对每个顶点执行三色 DFS。用显式帧栈保存下一个边下标、入栈位置边及节点所在栈下标，避免长链耗尽调用栈。

```text
F02  ·  validateGraph(G, replacements)
  H ← 同时替换 G 中各指定输出的完整出边，保留未参与的边
  全图校验拓扑与身份，对拟变更边再验类型、位置、新选资格和自引
  对 H 中每个白色根压栈，入栈即灰
    当栈非空
      若栈顶出边已尽，标黑并弹出
      否则取下一边 e=(u,v,position) 并推进下标
        若 v 灰，返回 REFERENCE_CYCLE、栈中 v 至 u 的版本及 v、闭环位置
        若 v 白，以 e 为来边压入 v
        若 v 黑，继续下一边
  返回校验过的 H
```

甲 1 → 分镜 1 已存在。加入分镜 1 → 甲 1 经灰节点返回闭环。分镜 2 → 甲 1 若没有返回路径，则合法。一次提交同时拟增两条互指边也会被发现。拒绝不增修订、不改原始或有效关系。既有图像暂不可读不等于图结构非法，不得据此阻止不相关稿件保存。

**B. 全量在用范围与局部反查。** 令 V、E 分别为版本数和位置边数。先比较提交前后的在用集，再把此次可能增加或失去的路径纳入核对。只比较前后在用集合不足以发现“同一成稿仍在用，换了其中一条边”。

```text
F02  ·  analyze(before, after, changes)
  live(graph) ← 在全部启用资产的当前版同时入队，沿 out 遍历的可达闭包
  L0, L1 ← live(before), live(after)
  seeds ← 当前指向或启停发生变化之资产的所有实际用版
  seeds 并入 原件状态变化的全部持有版、内容访问状态变化的实际版、出边变化的成稿、L0 与 L1 的对称差
  affected ← 两图分别从 seeds 沿 users 做多源 BFS 后取并集，含种子
  对 affected 中离开 L1 的版本，撤出当前清单并保留历史
  在 after 中从 affected ∩ L1 沿 out 找出仍可贡献原因的完整上游
  对各实际用版比较其当前指向、启停与访问轮次，提取独立原因
  按每个原因从实际输入反查 L1 中的使用者，匹配 affected 中需要复验的输出
  与这些输出原有问题逐键比对，写出新增、证据变化、退出或解除差集
```

反查遍历对同一原因的版本只扩展一次，**每条位置边先记证据再检查终点是否已访问**。输出必须有至少一条制作路径，来源不会仅因自身升级给自己新建问题。按来源反查形成共享证据子图，再从特定成稿筛出能到达来源的位置边。只保存参与的边和修订，不保存路径笛卡尔积。多来源之间不能共用一个“已访问”集合。链条解除也须读取旧证据，避免最后一条路径删除后遗漏清理。

邻接表建立、三色检查、一次多源可达与反向圈定各耗 O(V+E) 时间和空间。若有 K 个不同原因，逐因反查最坏 O(K(V+E)+Z)，Z 为需要比较的新旧原因与位置证据总量。若每个成稿都记录一条长链上的全部证据，单一原因的 Z 也可能达到版本数的平方。逐因复用工作区，另计差集存储。列表预排序单独计 O(E log E) 上界。写入前核对两图涉及的 graph_rev、输入与问题修订，变化时在事务外重算。用户所见原版或关系已变返回 CHECK，后台重查可重新排队，不提交陈旧差集。

**C. 原因键与状态。** 下列键均在本项目、具体成稿版本及问题种类内比较。相同触发而证据未变不增记录、不发通知。原因修订按证据或状态的有效变化递增。

**表 10　原因触发和处置**

| 原因 | 区分触发的事实 | 处理与解除 |
| --- | --- | --- |
| CHANGED | 实际输入版、现行目标版与该上游 current_epoch | 仅实际版不同于现行目标时成立。OPEN 经 KEEP 转 KEPT，DEFER 转 DEFERRED，MANUAL 或 GENERATE 转 TO_UPDATE。只有本次决定生效，其他输出不继承。目标换为 V3 时结束旧目标的当前待办并另建新原因 |
| DISABLED | 被使用的停用版本与该资产 active_epoch | 重新启用或在用引用确已解除才解决。保留引用和历史，不接受 KEEP |
| BROKEN | 原件失效按 ResourceId 与连续 failure_round 合并，实际持有版按资产、版本 UUID 升序取首。版本内容不可读按实际 Ref 与 content_round 合并 | 位置取所有仍有效的证据。相应故障复验消除或路径消失时逐条撤证，最后一个受影响位置解除才 RESOLVED。复发用新轮次，保留历史 |

`review` 只处理 CHANGED，先复验目标和原因修订。过期时返回版本差异或状态冲突，禁止沿用按钮点击时的旧决定。暂缓仍在待查。转待更新仅供选择，不自动入计划。`recheck` 只将已消失的原因标为 RESOLVED，系统记录 choice 为空并写明依据。纯历史退出当前清单与原因消失分别处理，重新在用须复查，不能将 KEPT 的旧触发复用给新变化。

**D. 按需返回路径。** `trace` 逐深度返回从起点出发的非空路径，`paths` 只返回通向选定原因实际输入的完整路径，资源归并时允许多个持有版。优先从位置证据子图剪枝。邻接按遍历到的资产 UUID、版本 UUID、位置、用途及稳定序号排序。按深度递增做限深迭代 DFS，保留当前栈而不缓存整层路径，命中目标深度才产出。原件缺失或内容不可读但版和边仍可查时标记 broken 并沿已知边继续，保留其他原因。只读诊断中版本记录确实缺失时仅在该断点的目标深度输出一次并停止该支。不同路径可再次访问汇合点，禁止全局路径去重。

按结果顺序跳过 offset，最多读 limit+1 条以判定 nextOffset。分页依据用覆盖关系、有效性及问题证据变更的 data_rev，后页不符返回 STALE_QUERY。可在同一请求、同修订下保留一个可丢弃的遍历栈，失效后从头定位。完整图最大深度不超过 V−1。只读诊断另允许最后一条指向缺失记录的断边，额外空间 O(深度 × (limit+1))，时间按实际扫描的前缀数与复制的边数计，深页重扫可能昂贵，完整输出最坏指数级。检查取消和会话，首屏只取局部列表。折叠图不写数据库。

**E. 断点分类与读写边界（审查 D02）。** 先判断库及归属是否可信，再判断版本内容、原件是否可用。沿 `version_link` 的有效组读取，不从内容 JSON 反推缺失输入。先以 `(input_asset_id,input_id)` 还原 `Link.input`，以可空的 `(source_novel_asset_id,source_novel)` 还原章出处，保留用途、位置、备注和章序。对实际版、输入资产及其当前版分别按身份做 `LEFT JOIN`。实际号只取实际版，当前 Ref 只取可核实指针，当前号只取该指针对应行。反查同样保留原边方向及每一位置，不能以目标表内联筛掉断点。

1. **图片原件缺失。** 版行、资源行及引用完整，仍返回真实版号。`VerifyResource` 排除受控隔离后复核对应文件，确认缺失记 `MISSING`。按 §3.2.7 合并同一原件的实际持有版。修复须在原资源身份下核实摘要、格式与可解码性，缩略图不能作为恢复证据。
2. **版本内容不可读。** 库检查、归属、引用位置与版号均可信，但已支持格式的个别内容无法还原，例如合法 JSON 中缺必需的正文。详情无法组装时返回 `FAILED / PERSISTENCE_ERROR` 和定位信息，不构造空正文。路径照常显示版号与位置。读操作仅报告线索，`VerifyContent` 在独立快照复读原 Ref，事务外用对应格式解码。重复证实为局部内容故障后，标记 `CORRUPT`，按实际版核对在用下游。版本内容和原件两类故障分别核实，不让其中一项的恢复遮住另一项。
3. **版本记录缺失。** 已登记的引用找不到对应行、出处或身份冲突，按 §4.4 拒绝正常打开或停写。仅在可信的只读诊断快照中，保留成稿、原始 Ref、位置及最后可核实路径。目标缺行时 `actualNumber=null`，标记 `MISSING` 和 `broken`，仍单独显示可查当前指向及编号。若缺的是出处，保留章版号并标明缺失的书版。仅截断无法延伸的分支，继续其余位置。不得插入 `issue`、补造资产或版本、改外键或以当前版替代。普通用户查询不存在的版本仍为 `VERSION_MISSING`，不凭一次查询失败推断库损坏。

`Summary.content`、`VersionInfo.content` 与 `Edge.access` 按各自对应版合成。已确认的内容 CORRUPT 优先，其次显示原件故障。新建时由写入器对已完成编码和回读校验的内容登记 AVAILABLE。所需各项均已核实可用才返回 AVAILABLE，证据不足沿用上次可靠状态或 UNCHECKED。两个独立原因均保留，修好一项后仍显示另一故障。

前两类在可信、可写的项目中共用 `ImpactAnalyzer`。首次发现、重开扫描和 `recheck` 都复验原身份。按有效边反查在用成稿及位置，写入器复验会话、内容依据、故障轮次和图修订，变化则重算。首次确认从可用或未核实转入故障才增轮次，持续故障只补差异。无在用使用者只记访问状态，后续进入在用时按同轮补登。复验原版内容可完整还原且与已知投影一致，才恢复其访问状态，不由核对器改写快照。仅撤销已消除的证据，保留其他 BROKEN、CHANGED 和 DISABLED。暂时 I/O 失败、预算不足、取消均不推进轮次或解除问题。未知模式、归属或关系投影冲突走 §4.4 的拒绝路径。

#### 3.2.7 处理流程

**图 5　首次失效、去重和恢复。** 读取层仅报告异常事实。普通变更也复用相同的影响差集计算。

```mermaid
sequenceDiagram
  participant R as 读取或导出预检
  participant V as Core 原件或内容核对
  participant G as ImpactAnalyzer
  participant W as 项目写入器
  R-->>V: 按项目及资源或实际版报告线索
  V->>V: 核验库、归属，再核对原件或版本内容
  alt 已登记的版本缺行或库不可信
    V-->>R: 停写，拒绝打开或仅离线只读诊断
  else 受控隔离、预算不足或证据不足
    V-->>R: 保留上次可靠事实，等待复验
  else 确认失效或恢复
    V->>G: 实际版集合、连续轮次与访问事实
    G-->>W: 在用使用者、位置差集和计算依据
    W->>W: 复验并原子写访问状态、问题及位置
    opt 确有变化
      W-->>R: 提交后逐项发布 ISSUES_CHANGED
    end
  end
```

重开扫描、读取中 IOException、预览和导出预检均可排队 `VerifyResource`。缺失、损坏或持续拒读经核实才登记，UNCHECKED 不能新建或消除故障。若没有在用使用者，仅更新可访问性。T14 的三个原因依次处理后数量应为 3、2、1、0。一次确认不应清空全行。

#### 3.2.8 类设计

**图 6　有效关系与原因计算使用同一图快照**

```mermaid
classDiagram
  DependencyService <|.. DependencyOperations
  DependencyOperations --> LinkRepository
  DependencyOperations --> IssueRepository
  DependencyOperations --> TraceCursor
  DependencyOperations --> GraphValidator
  DependencyOperations --> ImpactAnalyzer
  GraphValidator --> GraphSnapshot
  TraceCursor --> GraphSnapshot
  ImpactAnalyzer --> GraphSnapshot
  VerifyResource --> ImpactAnalyzer
  VerifyContent --> ImpactAnalyzer
```

**表 11　图与问题处理组件**

| 内部组件与状态 | 关键方法和失败语义 |
| --- | --- |
| GraphSnapshot、GraphValidator | 前者持修订、双向位置边及当前指针。`validate(snapshot,overlay)` 返回验证后的候选图或具体环与位置。禁止修改已发布快照 |
| ImpactAnalyzer | `analyze(before,after,changes)` 产生影响差集与计算依据，工作队列和已访问集限定本次计算。取消则丢弃差集 |
| TraceCursor | 持方向、栈、深度、偏移和修订。`page(window)` 以 Link 的身份对还原路径批次，仅截断不可定位的分支，过期丢弃栈 |
| DependencyOperations | 读 LinkRepository 和 IssueRepository。`correct` 组装完整候选图。`review` 核实决定。`recheck` 复验问题修订，对 BROKEN 按 `Issue.resource` 有无分别调用 VerifyResource 或 VerifyContent，其他原因复用影响计算。结果经统一写入器提交 |
| VerifyResource | 合并同一资源正在核对的事实。`verify(session,resource)` 返回确认状态和证据或暂不能确定。写入失败保留旧状态并待下次核实 |
| VerifyContent | `verify(session,ref)` 经版仓储与 SnapshotCodec 区分局部解码故障、证据不足及库级错误。仅在第一类或确认恢复时向写入器提交可核实的状态差集 |

#### 3.2.9 应说明的问题与限制

版本图必须在同一快照上校验，不能把当前最新稿自动代入。更正保留原文、原图、原始关系、前后值和原因，不得拿来换页格或改生成输入。存储损坏导致归属不可证明时停止危险写入，仍可显示已知断点，不能凭空创建版本填洞。批量写入不得为缩短锁时间而拆开正式稿和问题的原子边界，规模上限由 Q09 实测。

#### 3.2.10 界面设计与说明

追踪页可从实际用版反向定位准确成稿位置。影响页先按成稿合并，再逐因选择操作。上下游切换、展开和折叠皆只读，断点与空列表分别提示。线框、交互与 P1 图见 §5.7～5.8。

<a id="f03"></a>

### 3.3 F03 增量更新管理

#### 3.3.1 模块编号

F03，主责 SRS-C10～C14，P0。PI-20、21 负责计划本身，PI-08、09、12、23～26、28、30、32、34 负责实际交接、提交和反馈。B 的主动取消和失败后另一次生成尝试仍按 P1 实施，未知保护及恢复核对是 P0。

#### 3.3.2 功能描述

用户勾选要处理的成稿、处理方式及必要输入。Core 只排列这些步骤。例中甲需重绘，丁已确认保留，乙上格等甲的新图。计划仅有甲、乙两步。甲的生成任务完成时乙仍等待，甲正式采用才使乙可操作，乙逐格确认提交后才算完成。

#### 3.3.3 与本模块相关的代码表和表

**表 12　F03 数据读写**

| 数据 | 访问及用途 |
| --- | --- |
| Work、StepState、Fact | 固定处理方式、六状态与反馈事实。B 的 TaskState 和公共 JobState 均不替代 StepState |
| update_plan、plan_step、step_input、step_issue | 一次写入已确认范围、顺序、目标原稿、输入、前置、问题和核对依据。只更新步骤运行字段与修订 |
| step_record、operation | 追加每次有效事实及系统转移，保存结果关联到正式回执，用于重放、迟到判别与恢复 |
| asset_version、version_link、issue、issue_record | 读取原稿、实际版、来源和决定。正式成稿提交时联动 F01、F02。B 任务只按 task 和 attempt 关联 |

#### 3.3.4 输入信息

`preview` 的有序选择列表含项目内唯一的 `StepSpec.id`、目标原稿 base、Work、可定位的问题号及有序 inputs。`Requirement` 在已保存的 existing 与等待的 predecessor 中必须恰填一个。允许指定用户明确选择且合法保留的历史稿，不得把当前指向视为默认输入。只关联本次目标及用户所选的原因，不把整张复核清单交给调度器。

- MANUAL 定位 A 的编辑或手修目标。GENERATE 必须能定位确切正式分镜，目标重绘画格与原稿一致。REPLACE 以正式页面为 base，计划指出所需画格，逐格方案到页面编辑时由用户再次核准。
- `create` 接受用户核对的 PlanDraft 与新 Write。`feedback` 给定计划、步骤、期望修订与事实。关联任务时 task 和正 attempt 成对。仅 SAVED 携带 saved 原键。前端按本次确认固定操作号。
- 实际写回通过原有正式入口附 `Write.step`。手改、页面编辑和换图传对应冻结草稿标记。候选登记不要求编辑器草稿，RETAIN 不能完成步骤。

#### 3.3.5 输出信息

预览成功只返回有序 PlanDraft 和业务快照修订。缺前置返回 INVALID_ARGUMENT，`Problem.location` 标出对应目标及缺少的步骤或输入，提示补选或改用现成稿。不存在独立的缺项 DTO。循环等待返回 WAIT_CYCLE 和 `Problem.waiting` 的 UUID 闭环。两者均不落计划。创建回执 objects 含计划号，反馈回执含步骤号。`list` 按计划创建提交倒序、身份升序，`get` 返回计划修订和全体有序步骤。受阻步骤展示原因，DONE 必有 Ref，显示进度只统计已完成数与固定步骤总数。

#### 3.3.6 算法

**A. 预览与冻结。** 构造独立等待图，边从前置步骤指向等待者。只有用户选择等待正式新结果才建立等待边。系统用实际位置、问题和选定目标检查必要输入是否明确。若原图可继续用但用户未作取舍，保持在选择界面，不猜测等待关系。每个等待要求确认前置产物种类及目标归属，同一前置用于两处只计一次入度，原有位置要求保留在业务输入中。

```text
F03  ·  order(selected)
  用步骤 UUID 建索引，记录原选择序号，拒绝重复步骤和空选择
  对每个步骤的每个要求
    已有版则核对项目、归属、用途和可用性
    等待项若未选择前置，报告缺项，不补建
    首次出现的前置到本步的边进入后继表并累加入度
  把所有入度为零者按原选择序号放入最小堆
  每次取出序号最小者写入结果，其后继入度减一，新归零者入堆
  若仍有未取出者，在剩余子图中用灰栈边提取实际等待闭环
  否则返回排序后的选择和读取时的 data_rev
```

n 步、m 条不同等待边、r 项输入，索引后用时 O(r+m+n log n)，空间 O(n+m+r)。残图中可能有仅被环阻塞的尾部，不能直接把残图列表当闭环。按乙、丙、甲选择且乙等甲，结果为丙、甲、乙。以等待图计算不会给制作图新增任何边。

确认时校验所见 data_rev、成员、顺序、问题修订、有效引用和输入。预览期间由计划页保留所见的不可变 PlanDraft，任何编辑清除可确认状态。Core 复算所提交集合并检查每个步骤号未被历史计划占用。依据过期拒绝并重读，禁止用原确认套新预案。成功后固定 ordered、step_issue 和 step_input，仅对运行事实滚动更新 Plan.revision。单项反馈先判原键，再验期望修订。无关步骤先行完成引起修订过期时，重新取计划和原事实核对，不能再次派发已有工作。

**B. 步骤迁移。** 下表是允许的转移集合。一个项目写事务可更新同一计划的多条记录，统一推进该计划修订和列表修订。状态未变化且无新增事实则不推进。只有前置、任务和提交均能核实时才继续。其他状态组合为 STATE_CONFLICT，目标或结构确实变化时按对应 CHECK 处理。

**表 13　计划步骤迁移条件**

| 原状态 → 新状态 | 触发与前置 | 本次持久化、拒绝条件与后继 |
| --- | --- | --- |
| 尚无 → READY 或 WAITING | CREATE_PLAN 复验通过。现成稿充分且无等待则 READY | 固定范围、依据和有向边。缺项、等待环或身份复用拒绝整份计划 |
| WAITING → READY | 最后一个所需前置 DONE，逐个结果及已有输入可用 | 关联仍指原步骤，执行时取其 result。不得使用候选号或其他资产的当前版 |
| READY → RUNNING | 用户发起处理，反馈 STARTED。原稿、输入、计划修订皆有效 | 记开始，生成步骤绑定对应任务与尝试。仅打开标签或浏览不转移 |
| RUNNING → RUNNING | 同一次执行的 PROGRESS | 记必要进展，拒绝旧任务、旧尝试或迟到覆盖。后继仍等待 |
| RUNNING → AWAITING_ACCEPTANCE | READY_TO_ACCEPT，有待用户确认的手稿、候选或页面预览 | 只记待采用及关联。生成成功或候选登记不会填正式结果 |
| RUNNING 或 AWAITING_ACCEPTANCE → DONE | 用户确认的手改、逐格换图或候选采纳在同事务生效。生成须先有待采用依据；直接确认的手改可在处理中提交 | 写确切 Ref、成功键、原因变化和步骤记录，重新核对直接后继。无变化未产生所需新稿、错目标、旧尝试或缺有效前置均不能作为完成证据 |
| RUNNING 或 AWAITING_ACCEPTANCE → BLOCKED | FAILED、CANCELLED、保存已确定失败，或本次结果缺乏终态证据 | 已回滚的业务不能留下成功状态。确定失败后通过独立反馈记录原因。结果不明时按下述核对规则保护，不造 FAILED。沿等待边限制后继，独立项不动 |
| WAITING 或 READY → BLOCKED | 自身原稿、输入失效或前置已受阻 | 写明失效输入或阻塞步骤号。未完成的正常前置只导致 WAITING |
| BLOCKED → WAITING 或 READY | 仅前置受阻且阻塞已解除，复验原定输入可用 | 未全完成回 WAITING，全部满足回 READY。若还有本步原因不得自动解除 |
| BLOCKED → AWAITING_ACCEPTANCE | 仅归档失败而稿件仍有效，或原未知尝试经 reconcile 查实已有可读候选，以 READY_TO_ACCEPT 恢复 | 复验任务、尝试、未采纳与资源保护，仅开放保存操作。禁止另发推理 |
| BLOCKED → RUNNING | 原任务经核对仍在执行而恢复跟踪，或已查实原执行未成、依据有效且用户再次确认 STARTED | 保留步骤号。原任务经核实仍在运行时仅恢复对该尝试的跟踪，不新建或重发。P1 手动生成重试须 B 确认允许及尝试号匹配。未知、旧尝试和已经有可直接采用的结果均拒绝重做 |
| DONE → DONE | SAVED 指向同项目、本步骤、同目标的成功业务回执，或原键重放 | 只核对并返回已有结果，不重复推进、不再解锁。其他改变完成结果的反馈拒绝 |

保存或采纳得不到可靠应答时，先按原键查结果。若已提交，事务内状态就是 DONE。尚不能确定时，app 根据未决操作或 B 的 UNCERTAIN 事实将对应步骤及后继显示为受阻，禁止再提交。仅在原写者已停止、存储可信可写且本步仍未完成时，由 Core 内部恢复核对登记 BLOCKED 和原始关联，不能为此伪造 Fact。数据库不可信时只在界面限制操作。查明已采用则读取原结果，查明未提交才可恢复，步骤本身有效且仅归档失败时优先原稿重存。若任务已成功而就绪反馈丢失，先由 B 从原任务恢复结果，再交付就绪事实。 B 在发送前持久化意图、快照和任务关联，发送证据、执行结果及费用分别判定。未知以原尝试为据，Core 不把本地停稳转换成 FAILED 或 CANCELLED。仅锁定原意图及依赖后继，不锁整份计划。

**C. 提交依据和局部传播。** 前置结果直接取已确认步骤的正式 Ref，已有输入也按精确版比对。核对提交的目标、Work、输入实际位置与来源、问题及预期变更。页面上甲的新版本正是所等前置时，允许对这项预期变化重新核对并提交，不能把所有上游变更一律当作旧计划有效或一律拒绝。其他变化要求重查，若改变已确认范围、输入或目标，重新预览建计划，旧计划保留原记录和受阻原因。独立的过期候选经明确核准可按 C12 另存，但不能据此替已失效步骤报成功。

排序和传播在写事务外完成。在计划快照上从变化步骤沿后继表按拓扑序重算受影响项。提交前复验计划修订、输入、绑定尝试及原操作后再批量写入。每步同时检查所有输入和自身阻塞依据，已 DONE 项保持结果。仅前置变化引起的阻塞可自动解除，主动失败须核对本步。局部传播耗时为受影响步骤和其关联输入总量的线性量级。`SAVED` 的反馈回执是反馈动作的记录，不能拿来替代原正式成稿回执。

#### 3.3.7 处理流程

**图 7　计划预览、手工交接和页面独立确认**

```mermaid
sequenceDiagram
  participant W as app 计划页
  participant C as Core
  participant A as A 编辑器
  participant B as B 排版
  W->>C: preview 只选甲及等待甲的乙
  C-->>W: 排好序的计划草案和依据
  W->>C: 用户确认后 create
  C-->>W: 计划号，甲可开始而乙等待
  W->>A: 定位原稿、计划和步骤
  A->>C: STARTED，手修并准备原件
  A->>C: 用户保存并携带 step
  C->>C: 提交甲 2、回执和 DONE，乙变 READY
  W->>B: 定位乙 1 和准备替换的位置
  B->>C: STARTED，按原版及格位核对
  B->>C: 确认 replaceSlots 和其余选择
  C-->>W: 乙 2 已提交后乙步骤 DONE
```

换图前核对旧页 Ref、linkRevision 及每个位置的 original 与 replacement，所选位置唯一，未选位置原样保留。重算新页问题后，以旧页决定的实际输入、触发依据、来源和仍存在的位置唯一映射 otherDecisions，仅写新页决定。对应不唯一或修订变化整单 CHECK，旧页历史不动。两格同图只换上格时，下格仍有旧图及未解决问题。未发生有效替换不增版、不解锁。

**图 8　生成交接、失败隔离及重开核对**

```mermaid
sequenceDiagram
  participant W as app 计划页
  participant B as B 任务与候选
  participant C as Core 计划与版本
  participant J as app 联合采纳
  W->>B: 以正式分镜、计划和步骤打开
  B->>B: 用户确认后登记单图任务、尝试和待发快照，调用数仍为零
  B->>C: STARTED 绑定任务和尝试
  C-->>B: 确认绑定，未知先查原键，拒绝则不发送
  B->>B: 绑定并复验未决保护后，发一次单图请求并据实记账
  alt 任务确定失败
    B->>C: FAILED 并说明原因
    C-->>W: 甲及等待甲的乙受阻，独立步骤继续
  else 外部结果不明
    B->>B: 留存未决与完整数据，结束本地执行，不重发
    B-->>W: 原意图及其后继待查，独立任务可另行确认
    W->>B: 仅按原任务核对，离开检查见图 23
  else 得到候选
    B->>J: retain 登记候选
    B->>C: READY_TO_ACCEPT
    B->>J: 用户确认 adopt 并指定 step
    J->>C: 联合事务核对来源、目标、步骤与输入
    alt 任一方拒绝
      J-->>B: 整体回滚，保留候选供核对
    else 提交后应答丢失
      W->>C: 重开后查 pending、receipt、get
      W->>B: 按原任务和尝试核对
      C-->>W: 原正式结果和步骤状态，不再采纳
    end
  end
```

C11 以 V2 分别确认三个单图任务，用户仅采纳第二个，只有该候选生成一版。T08 可查模拟中切换项目时由 app 调 B 停稳本地工作。旧项目关闭后不轮询写入，重开先核对原任务和回执。输入 V2 已变 V3、目标甲 1 已变甲 2 时同时列两处差异。新确认携带原 Evidence 和新键，观察值再变则再次 CHECK。采纳得甲 3 仍记录 V2，保留 V3 问题、甲 2 与乙旧版。不得把本地执行结束推断为远端取消。

#### 3.3.8 类设计

**图 9　计划与正式写入共用步骤迁移组件，生成端口仅由 app 接入**

```mermaid
classDiagram
  UpdatePlanService <|.. PlanOperations
  PlanOperations --> PlanBuilder
  PlanOperations --> PlanRepository
  PlanOperations --> StepTransitions
  StepTransitions --> PlanRepository
  StepTransitions --> OperationRepository
  VersionWriter --> StepTransitions
  PlanTab --> UpdatePlanService
  PlanTab --> Workbench
  PlanTab --> GenerationPort
```

**表 14　计划与执行组件**

| 内部类 | 状态及关键方法 | 失败语义 |
| --- | --- | --- |
| PlanBuilder | 仅本次的序号索引、入度、后继及依据。`order(selected,snapshot)` 返回 PlanDraft | 缺项给位置，等待环返回实际步骤闭环，零正式写入 |
| PlanOperations | 持计划仓储、构建器、写入器。`confirm(draft)` 复验并建立固定计划，`apply(feedback)` 依据所见修订处理事实 | 计划或尝试不符拒绝，重读后核对原任务 |
| StepTransitions | 持计划和回执仓储。`check(step,proposed)` 核对拟提交结果，`complete(step,ref,key)` 在当前业务事务写结果并更新后继 | 参与方失败回滚全部，禁止独立提交完成记录 |
| PlanTab | 持当前会话、所选计划及修订。以 Location 交接，用 GenerationPort 核对任务和尝试，不缓存候选业务状态 | 路由失败保留原选择，旧反馈不覆盖新步骤 |

#### 3.3.9 应说明的问题与限制

计划无隐式扩项、自动重发、无人确认的换图或通用节点脚本。B 仅核实原尝试及已留存证据。已落完整字节只恢复本地准备，已得候选只重做必要归档。自动远端恢复与外链重取属 P2。对费用未知、取消未确认和供应商无法查回的情况，保留原任务及阻塞依据，不声称已停止计费。接收模块从 plan、step 重新读取输入，不把整份任务快照塞入路由。

#### 3.3.10 界面设计与说明

计划页区分“等待前置”“可执行”“执行中”“待采用”“受阻”“已完成”，分别显示原稿、前置及采用结果。点击受阻项进入原任务或原操作核对。只有原稿有效且恢复条件满足时才提供对应动作。完成页仍能定位产生结果的正式版。线框和导航见 §5.9。

<a id="storage"></a>

## 4 持久化、资源管理及安全恢复详细设计

PR #3 中的 `ProjectStorage`、`ProjectTransactions` 及两侧参与端口已有声明，`SqliteDriverTest` 验证了驱动加载和内存临时表回滚。以下类、迁移、文件协议和恢复条件均为拟实现设计，不能由该测试或内存夹具推断为已实现。

### 4.1 目录、归属与事务作用域

应用用户目录中的 `catalog.sqlite` 仅含本机定位资料和初始化索引。每个作品根目录独立持有 `panelweft.sqlite`、`.panelweft.lock`、`resources/` 不可变原件、`tmp/` 写入暂存、`quarantine/` 历史隔离区（主动清理为 P2）、`cache/` 可重建预览和 `exports/` 默认输出。只按项目标识及核实过的根目录绑定数据库。受管文件名使用小写 UUID，库内只保留受控相对路径。路径解析和实际读写前都验证真实父目录、授权、无链接替换和文件身份。权限或身份不确定即停止，不执行项目内容。

**图 10　项目事务中各组件只调用自己的仓储**

```mermaid
flowchart TB
    A["A 编辑器"] --> C["Core 业务服务"]
    B["B 审核与排版"] --> J["app · CandidateCoordinator"]
    B -->|页面| C
    J --> CP["CoreParticipant"]
    J --> BP["CandidateParticipant"]
    C --> W["Core · WriteCoordinator"]
    CP --> W
    W --> CR["Core 仓储"]
    BP --> BR["B 自有仓储"]
    J --> TX["persistence · SqliteProjectTransactions"]
    W --> TX
    TX --> S["同线程、单次事务上下文"]
    CR -->|Core 限定语句| S
    BR -->|B 限定语句| S
    S --> D[("项目 SQLite")]
```

**表 15　项目执行环境与仓储**

| 内部组件与状态 | 输入、处理和输出 | 拒绝条件与释放 |
| --- | --- | --- |
| persistence · `SqliteProjectStorage` | 持有规范根目录、项目号、文件锁、迁移清单与连接。按契约 §6.3 依次执行 `openExclusive`、`migrate`，成功后允许绑定会话 | 拒绝锁冲突、身份不一致及不兼容结构。停稳后 `close`，最后释放锁 |
| persistence · `SqliteProjectTransactions` | 持有项目与会话代次、接单状态、一个写线程与读连接池。实现 `read`、`write`。事务内安装线程局部上下文，向各仓储注入限定模块的语句执行能力 | 工作函数同步返回，禁止自启事务、嵌套排队等待、转交连接或拒绝提交后仍发事件。finally 清上下文、关闭语句和游标，坏连接隔离 |
| core · `WriteCoordinator` | 持有 `OperationRepository`、事务执行器和在途键。内部 `accept` 将已验权的请求变为首次执行权或原结果，`commit` 复验计算依据并返回结果与待发事件 | 无执行权不执行业务。事务内参与方法使用已绑定的作用域，不再调用 `write`。未确认提交不发送成功事件 |
| core · `AssetRepository`、`StructureRepository`、`LinkRepository` | 按 Ref 读取版次和内容，按资产追加，按原文版或结构号核对完整成员，按输出版本与修订读写整组引用 | 复合归属、版次、位置或修订不符时停止整单。禁止物理删除历史 |
| core · `IssueRepository`、`PlanRepository` | 按触发依据合并问题和证据，按问题修订追加决定，按计划修订写步骤、正式结果和后继变化 | 条件更新必须恰好命中预期行。竞争后查新依据，不以最后写入覆盖旧决定 |
| core · `DraftRepository`、`ResourceRepository`、`ResourceFiles` | 前两者维护编辑次序、资源登记和各项保护。后者在事务外核实、发布原件。隔离与还原随 P2，交回文件身份及校验结果 | 超出授权、文件变动、残留未明时不转移或回收占用 |
| app · `CandidateCoordinator`，core · `RecoveryCoordinator` | 前者装配同一事务下两侧 SPI。后者输入已独占的项目、操作键与恢复证据，输出可交付终态或保留待查 | 不跨模块读表。未能安全核实的对象继续受保护 |

模块限定语句在装配时按仓储分组注册，运行时只接受组内语句标识及绑定参数，结果在回调内映射成值对象。迁移及静态语句随模块审核，逐条核对操作表和权限，不接受调用方拼接的 SQL、路径或表名。此边界由工程依赖、注册测试与代码审查共同保证。A 无自有表。B 在同一库管理 D11～D13，仅向联合用例交出契约 §6.3 的同步参与能力，Core 只保存占用、正式生成依据与任务定位，不写 B 的业务状态。

**Repository 与服务实例。** 每个已打开项目创建一组仓储，持有该项目受限的语句执行能力，不保留跨请求的 Connection 或 ResultSet。下列方法均为 Core 内部设计，输入中的版本、步骤和操作均已绑定当前项目。

- `AssetRepository.load(ref)` 和 `StructureRepository.members(orderKind)` 返回确切行与有序成员，缺版与合法空列表分开处理。`AssetRepository.append` 只写已分配身份的不可变版本，变更当前指针时用旧指针作条件，未命中整单退出。
- `LinkRepository.effective(output)` 据成稿当前 link_rev 取边，再按 §3.2.6 E 左联实际版和当前版，反查时先按 input_id 取边，再排除旧修订，切勿按输出资产的 current_id 排除仍在用的旧成稿。`IssueRepository.apply` 接收预计算的原因差集，按旧修订条件更新并追加记录。违反唯一约束时先核对原键，不能吞掉其他人的决定。
- `PlanRepository.load(planId)` 返回同一修订的步骤、问题与输入。`PlanRepository.apply` 按预期计划修订批量更新，正式完成时校验 result_op 的主绑定等于 result_id，缺项回滚。`OperationRepository.lookup` 同时读取状态、回执与有序子项，成功行缺回执视为存储证据不可信。
- `DraftOperations` 实现 DraftService，持有 DraftRepository 和 ResourceRepository。按草稿号读取最新稿与下界，判定 §4.6 的转移。`ResourceOperations` 实现 ResourceService，持有 ResourceFiles、ResourceRepository、写入协调器及共享的 DecodeBudget。读取使用 ImageHandle，在 `close()` 时幂等交还本次保护与解码额度，关闭后再开流须失败。首次解码异常由 Core 的读取层报告，调用方在流外遇到真实解码异常时须按资源号调用 `inspect` 复验，即使元数据未变。限额或取消单独处理，不添加写服务。

### 4.2 物理表与查询设计

以下各表给出首轮迁移的字段与约束。除注明的本机表和 `schema_version` 外，均为 **Core 所有的项目表**。项目内单库单项目，未重复标项目号的主键和唯一键均以该库为范围。

- `U` 为标准 UUID 文本，`T` 为 TEXT，`H` 为 64 位小写十六进制摘要，`J` 为带格式版本的 UTF-8 JSON 文本，`Z` 为固定九位小数 UTC 时间文本。上述均落为 SQLite TEXT。`I` 为非负 INTEGER，`B` 为 INTEGER 且限定 0 或 1。枚举用其契约名，按冻结枚举建 CHECK。
- `?` 表示可空、默认 NULL，`=值` 表示默认值，其余列必填、无默认。行序号 `seq` 为 SQLite 自动分配的 INTEGER PRIMARY KEY，用于只追加的流水表。PK、UK、IX 分别表示主键、唯一键、普通索引。外键默认禁止级联删除。
- `A`、`V`、`R`、`P`、`S`、`Q` 分别为 U 外键，指向 `asset`、`asset_version`、`resource`、`update_plan`、`plan_step`、`issue` 的 id。`O` 为 I 外键，指向 `operation.seq`，只在库内缩写完整 OpKey。所有 Ref 入库前须查询 `(asset_id,id)` 成对命中，单列 V 读取时按版本反查所属资产。version_link 的输入与章出处从本行读取成对身份再核实，不依赖目标行拼出 Ref。尚未核实的请求身份只作定位，不充当实体外键。

**图 11　按事实来源分组的主要关系，箭头从持有外键的一方指向被引用对象**

```mermaid
flowchart LR
    subgraph Formal["正式数据"]
        V["asset_version"] --> A["asset"]
        A -->|current_id| V
        M["chapter_member"] -->|原文版与章版| V
        K["order_member"] --> A
        L["version_link"] -->|成稿版、实际版与可选出处版| V
        L -->|输入与出处的资产身份| A
        H["link_correction"] --> V
    end
    subgraph Review["复核及计划"]
        E["issue_position"] --> L
        E --> Q["issue"]
        T["step_issue"] --> Q
        T --> S["plan_step"]
        I["step_input"] -->|本步与前置| S
        S --> P["update_plan"]
        Q --> V
        S -->|目标与结果| V
    end
    subgraph Protection["操作与保护"]
        D["draft"] --> F["draft_floor"]
        Y["op_binding"] --> O["operation"]
        Y --> V
        C["resource_guard"] --> O
        C --> R["resource"]
        B["resource_hold"] --> R
        X["preparation"] --> R
        V --> R
    end
```

#### 4.2.1 本机索引和项目控制

**表 16　本机与项目控制表**

| 表与责任 | 列 | 约束、含义及索引 |
| --- | --- | --- |
| `creation_index` · app | project_id U, operation_id U, directory T, digest H, stage T, recorded Z, status T=UNKNOWN, problem J?, delivered B=0 | PK(project_id,operation_id)，动作固定 CREATE_PROJECT。stage 取 INDEXED、ENTERING、FINAL。IX(delivered,recorded,operation_id)。成功回执在项目内，问题仅记必要的脱敏失败依据 |
| `recent_project` · app | project_id U, directory T, opened Z | PK(project_id)，IX(opened DESC,project_id)。只定位最近已核实的项目，名称、简介、权限从现场读取 |
| `schema_version` · persistence | module T, version I, checksum H, applied Z | PK(module,version)，version 从 1 递增，校验迁移文本与版本连续性 |
| `project` · Core | singleton I=1, id U, name T, description T?, data_rev I=0, graph_rev I=0, shot_rev I=0, page_rev I=0, plan_rev I=0, draft_rev I=0 | PK(singleton)，CHECK singleton=1，UK(id)。名字按契约去首尾空白且非空。所有修订单调递增 |

`data_rev` 保护资产摘要、版本查询、复核与计划预案的业务依据。`graph_rev` 在版本、当前指向、启停、有效引用或可达性变化时推进，同时供 Usage 和图快照复验。路径分页统一使用包含问题证据变化的 data_rev。问题决定另推进问题自身修订及 data_rev。`shot_rev` 覆盖全局分镜成员、次序、当前分镜版与核实脚本归属，`page_rev` 覆盖页序及新增页。`plan_rev` 保护计划列表，`draft_rev` 保护草稿列表。一次事务同一计数最多加一，单纯受理、交付或读取占用不扰动业务分页。跨多种数据的查询使用覆盖全部所读变化的修订，后批不符返回 STALE_QUERY。

#### 4.2.2 资产、结构和核实引用

**表 17　版本与结构表**

| 表 | 列 | 约束、含义及索引 |
| --- | --- | --- |
| `asset` | id U, kind T, active B=1, current_id V, current_epoch I, active_epoch I | PK(id)，当前版复合外键见 §4.3。IX(kind,active,id)。两个 epoch 分别取最近改变当前指向、启停时的新 graph_rev，初建同值 |
| `asset_version` | id U, asset_id A, version_number I, name T, name_key T, origin T, saved Z, source_note T?, change_note T?, restored_from V?, copied_from V?, content J, generation J?, resource_id R?, link_rev I=0, content_access T=UNCHECKED, content_round I=0 | PK(id)，UK(asset_id,version_number)，UK(asset_id,id)。版号正，恢复来源必须属于自身。按 name_key、asset_id 搜索，按 resource_id 反查全部图版，按资产与版号倒序读取 |
| `asset_history` | seq, asset_id A, op O, before_id V?, after_id V, subject_id V, active B, graph_rev I, at Z | IX(asset_id,seq DESC)，IX(op)。before_id 只在首建为空，after_id 始终是操作后当前版，subject_id 是实际操作版，允许更正历史版。动作取 op，非建版历史不复制旧备注 |
| `novel_source` | novel_id A, source T | PK(novel_id)，保留非空首导源文。后续版本不再存整书正文 |
| `chapter_member` | novel_version V, ordinal I, chapter_asset A, chapter_version V, span_start I?, span_end I? | PK(novel_version,ordinal)，UK(novel_version,chapter_asset)，章资产与版复合外键。首导区间成对、左闭右开。IX(chapter_version)。组合只追加，章身份和用版均固定。标题读当时章版名，独立当前指针见 asset |
| `order_member` | kind T, ordinal I, asset_id A | PK(kind,ordinal)，UK(kind,asset_id)。kind 限 SHOTS、PAGES。只保留当前完整顺序，按种类从 0 连排 |
| `import_batch` | id U, kind T | PK(id)，kind 限 IMAGE、FRAME。首次受理合法类型后固定，同批逐文件分别处理 |
| `version_link` | output_id V, revision I, ordinal I, input_asset_id A, input_id V, use_kind T, position T, note T?, source_novel_asset_id A?, source_novel V?, chapter_index I? | PK(output_id,revision,ordinal)。正向按主键，反向 IX(input_id,output_id,revision)。输入与出处各保留资产和版本，出处与章序同空同有。复合外键见 §4.3。PANEL 按同版同修订同位置唯一 |
| `link_correction` | output_id V, revision I, graph_rev I, op O, at Z, reason T | PK(output_id,revision)，revision 从 1 连续递增，IX(output_id,graph_rev)。理由非空。前值取上一组，后值取本组，无边的修订仍记一行 |

`SnapshotCodec` 使用 Jackson 显式按 `kind` 与格式版本选择白名单类型，禁止从项目数据加载 Java 类。文本类存完整 TextContent，图片存 ImageContent 的资源号，页面存完整 PageLayout 及各 Slot 的具体 Ref。原文存有序章版组合，读 NovelContent 时从 novel_source 注入原始 source。首版确认的原文和后续校订的章节分别保存。生成画格另存完整 GenerationSource，含真实版本、脱敏端点、确认文本、发送参数与任务定位。重绘原稿、复制源、恢复源都不产生制作边。

内容快照是原始图文和版式依据。Core 要求 IMAGE、FRAME 的 resource_id 必填，其他类型必须为空。关系表以同一不可变输入生成，`chapter_member` 是章序和出处查询依据，`resource_id` 是图片定位及历史保护依据。原始引用取 revision=0，核实引用仅取 `revision=asset_version.link_rev`。更正追加整组并更换指针，不覆盖原组。页面位置、生成输入必须与原始引用一致，不能用更正改动这些事实。提交前比对投影，回读发现不符停写并保留诊断，禁止静默择一覆盖。组织及历史表不加入邻接表。

#### 4.2.3 依赖问题和计划

**表 18　问题、计划及关联表**

| 表 | 列 | 约束、含义及索引 |
| --- | --- | --- |
| `issue` | id U, output_id V, kind T, actual_id V, target_id V?, resource_id R?, trigger_epoch I, state T=OPEN, revision I=0 | PK(id)，IX(output_id,state)，IX(actual_id,kind)。actual_id 必须指向可核实版行，内容故障不填资源号。仅 CHANGED 要求目标版。资源号仅用于原件 BROKEN。两种部分唯一索引见下 |
| `issue_position` | issue_id Q, issue_rev I, output_id V, link_rev I, ordinal I | PK(全部列)，末三列外键指向 version_link 对应位置，前两列外键指向 issue_record。按证据修订保留涉及的不同位置边，无须枚举路径串 |
| `issue_record` | issue_id Q, revision I, graph_rev I, actual_id V, state T, choice T?, reason T, at Z, op O? | PK(issue_id,revision)，IX(op)。系统发现或复查 choice 为空，后台核实允许无 op。人工决定有选择、理由及原操作，追加保留每次证据 |
| `update_plan` | id U, created_seq O, commit_no I, confirmed_rev I, revision I=0 | PK(id)，UK(created_seq)，UK(commit_no)。confirmed_rev 是预案依据。commit_no 在创建事务中递增，列表按实际提交倒序 |
| `plan_step` | id U, plan_id P, ordinal I, base_id V, base_link_rev I, work T, state T, result_id V?, result_op O?, block_kind T?, task_id U?, attempt I?, message T? | PK(id)，UK(plan_id,id)，UK(plan_id,ordinal)，IX(plan_id,state)。ordinal 是确认顺序。DONE 当且仅当结果及原回执均在。result_op 另以延迟外键引用 receipt.op。任务与正尝试号成对，BLOCKED 须有原因 |
| `step_issue` | step_id S, ordinal I, issue_id Q, issue_rev I | PK(step_id,ordinal)，UK(step_id,issue_id)，复合外键指向 issue_record。保留确认时问题版本 |
| `step_input` | plan_id P, step_id S, ordinal I, existing_id V?, predecessor_id S? | PK(step_id,ordinal)，两种前置恰有一种。当前步骤、前置分别以 (plan_id,步骤号) 复合外键限定同一计划，不可自等。IX(plan_id,predecessor_id,step_id) |
| `step_record` | seq, step_id S, plan_rev I, state T, block_kind T?, fact T?, op O?, task_id U?, attempt I?, message T?, at Z | IX(step_id,seq)，IX(op)。事实、正式结果及系统传播按提交次序追加。系统传播可无 fact，任务与尝试成对，重启据此查原尝试 |

plan_step 和 step_record 仅在 BLOCKED 时要求 block_kind 非空，其他状态为空。取值 SELF 为自身失败、UPSTREAM 为仅前置未满足且受阻、UNCERTAIN 为结果待核对。按未知、自身失败、前置受阻的优先次序判断，恢复时重查原操作与全部前置，不能仅解析 message 自动解锁。

普通原因用条件唯一键 `(output_id,kind,actual_id,trigger_epoch) WHERE resource_id IS NULL`。CHANGED 取来源 current_epoch，DISABLED 取 active_epoch，版本内容不可读取该版 content_round。content_access 与轮次是访问元数据，和 link_rev 一样不改内容、版号或指针。issue 与 issue_record 的 actual_id 外键始终生效。原件失效另用 `(output_id,resource_id,trigger_epoch) WHERE resource_id IS NOT NULL`，trigger_epoch 取 failure_round。多版共用同一原件时 actual_id 取可达持有版中按资产、版本标识升序的首版。位置和持有版变化更新证据，不另开一轮。重复发现不重复记流水。

按问题修订保留通往源头的边集合，汇合共边只存一次。查看路径时从成稿沿同一修订的边按需展开，当前在用集合与历史决定分别查询。每个有效修订追加 issue_record 并写齐这一修订的参与边。证据与状态均未变则不追加。RESOLVED 当前不再有生效边，可查前一非空证据。仅退出在用范围不删除历史。若同轮同一原因已解除后又因路径恢复而重现，复用原问题号并追加 OPEN，需重新核对。不同触发不得复制旧 KEEP。

#### 4.2.4 草稿、操作及回执

**表 19　草稿、未决操作与结果表**

| 表 | 列 | 约束、含义及索引 |
| --- | --- | --- |
| `draft_floor` | id U, through_seq I?, bound_id V?, last_op O? | PK(id)，NULL 下界表示从未处理。允许首次保存无预存。bound_id 和 last_op 支持识别首存前在途的旧基准 |
| `draft` | id U, edit_seq I, kind T, base_id V?, body J, digest H, saved_at Z | PK(id) 同时引用 draft_floor.id。IX(saved_at DESC,id)，IX(base_id)。仅最新成功的完整 Edit，含嵌套 local、结构依据和不完整格位 |
| `operation` | seq, project_id U, action T, operation_id U, digest H, basis J, recorded Z, phase T, status T=UNKNOWN, delivered B=0, draft_id U?, edit_seq I?, asset_id U?, batch_id U?, resource_id U?, prep_id U?, candidate_id U?, subject U?, step_id U?, problem J?, ended Z? | UK(project_id,action,operation_id)，project_id 引用 project.id。IX(delivered,recorded,operation_id)，IX(draft_id,edit_seq)，IX(candidate_id,status)，IX(step_id,status)，IX(action,digest,status)。定位字段按 PendingOperation 填，另存准备、步骤号。草稿与次序成对 |
| `receipt` | op O, recorded Z, structure_rev I?, affected I=0, changed B, diagnostic U | PK(op)，仅 OK 存在。affected 按待复核成稿版本去重。无变化也有原回执 |
| `op_binding` | op O, ordinal I, local_id U?, version_id V | PK(op,ordinal)，op 同时引用 receipt.op。主稿在先，成员依次。版本号由不可变版号读取，local_id 供草稿重绑 |
| `op_object` | op O, ordinal I, object_id U | PK(op,ordinal)，op 同时引用 receipt.op。依动作保留项目、问题、计划、步骤或候选标识 |

phase 限 ACCEPTED、RESERVED、ISOLATED、FINAL。前三者 status 必为 UNKNOWN、未交付、无终止时间，FINAL 必有 ended，status 限 OK、CHECK、FAILED。后两种必须保存脱敏 Problem，含可再次确认时的 Evidence。通过条件更新限定原相位与执行权。成功回执及子项和 FINAL/OK 同事务出现，重开时交叉检查。项目创建的目录仅在应用索引。执行失败的请求可能指向不存在的对象，故 operation 的请求定位列为原值，不能据此证明资产存在。

#### 4.2.5 原件与保护

**表 20　资源保护表**

| 表 | 列 | 约束、含义及索引 |
| --- | --- | --- |
| `resource` | id U, sha256 H, rel_path T, media T, width I, height I, access T, failure_round I=0, revision I=0, retired B=0 | PK(id)，UK(rel_path)，IX(sha256,retired)，宽高为正。retired 表示已安全回收，不能重新分配该身份 |
| `preparation` | id U, resource_id R, session_id U, mismatch B, state T=HELD, locked_op O?, created Z | PK(id)，IX(resource_id,state)，IX(locked_op)。HELD、CONSUMED、RELEASED 三态，只有 HELD 可锁。已结清的凭据保留判重 |
| `resource_hold` | resource_id R, purpose T, holder U, generation I=0, session_id U?, op O? | PK(resource_id,purpose,holder,generation)，IX(purpose,holder,generation)，IX(op)。用途、持有者及约束见下 |
| `resource_guard` | resource_id R, op O, candidate_id U, quarantine_path T, state T, expected_hash H | PK(resource_id)，UK(op)，UK(quarantine_path)。RESERVED、ISOLATED、COMMITTED。兼容历史隔离记录，P0 不创建新隔离 |

正式及历史版的长期保护直接取 `asset_version.resource_id`，每份准备取 preparation，回收无主文件前连同以下 hold 做存在性查询，无独立引用计数器。

- DRAFT 的 holder 为 DraftId、generation 为编辑次序。CANDIDATE 以 CandidateId 为 holder。PENDING 以本次命令内部占用 UUID 为 holder，op 必填。适用时另锁本次准备，已受理的提交不依附于草稿是否被覆盖。
- READ 与 EXPORT 分别绑定句柄及 lease 的 UUID，session_id 仅这两类必填。除 DRAFT 外 generation 为 0。仅 PENDING 允许 op。持有者按用途校验，候选归属通过 B 参与端口核实。针对同一候选增加 `UNIQUE(holder) WHERE purpose='CANDIDATE'`。关闭句柄或释放导出只清本次对应行。
- 无主资源回收必须再次核对所有表及未终结操作。残留、目录不可信或跨模块证据不足时宁可保留。缓存不构成原件保护或完整性证明。

### 4.3 关键表 SQL 示例

以下为 Core 首版迁移的关系片段。新资产与首版先分配两个 UUID，同一事务先插资产再插版本，提交时复核当前指向。没有空当前版的中间提交。额外的内容结构、类型组合、完整位置数、无环性及访问权由 Core 校验。

```sql
PRAGMA foreign_keys = ON;

CREATE TABLE resource (
  id TEXT PRIMARY KEY NOT NULL, sha256 TEXT NOT NULL CHECK(length(sha256)=64),
  rel_path TEXT NOT NULL UNIQUE, media TEXT NOT NULL CHECK(media IN ('PNG','JPEG')),
  width INTEGER NOT NULL CHECK(width>0), height INTEGER NOT NULL CHECK(height>0),
  access TEXT NOT NULL CHECK(access IN ('AVAILABLE','MISSING','DENIED','CORRUPT','UNCHECKED')),
  failure_round INTEGER NOT NULL DEFAULT 0 CHECK(failure_round>=0),
  revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
  retired INTEGER NOT NULL DEFAULT 0 CHECK(retired IN (0,1))
) STRICT;
CREATE INDEX resource_digest ON resource(sha256,retired);

CREATE TABLE asset (
  id TEXT PRIMARY KEY NOT NULL,
  kind TEXT NOT NULL CHECK(kind IN ('NOVEL','CHAPTER','CHARACTER','SCENE','PROP',
                                     'SCRIPT','SHOT','IMAGE','FRAME','PAGE')),
  active INTEGER NOT NULL DEFAULT 1 CHECK(active IN (0,1)),
  current_id TEXT NOT NULL,
  current_epoch INTEGER NOT NULL CHECK(current_epoch>=0),
  active_epoch INTEGER NOT NULL CHECK(active_epoch>=0),
  FOREIGN KEY(id,current_id) REFERENCES asset_version(asset_id,id)
    DEFERRABLE INITIALLY DEFERRED
) STRICT;
CREATE INDEX asset_kind ON asset(kind,active,id);

CREATE TABLE asset_version (
  id TEXT PRIMARY KEY NOT NULL, asset_id TEXT NOT NULL REFERENCES asset(id),
  version_number INTEGER NOT NULL CHECK(version_number>=1),
  name TEXT NOT NULL CHECK(length(trim(name))>0), name_key TEXT NOT NULL,
  origin TEXT NOT NULL CHECK(origin IN ('MANUAL','IMPORTED','GENERATED')),
  saved TEXT NOT NULL, source_note TEXT, change_note TEXT,
  restored_from TEXT, copied_from TEXT REFERENCES asset_version(id),
  content TEXT NOT NULL CHECK(json_valid(content)),
  generation TEXT CHECK(generation IS NULL OR json_valid(generation)),
  resource_id TEXT REFERENCES resource(id),
  link_rev INTEGER NOT NULL DEFAULT 0 CHECK(link_rev>=0),
  content_access TEXT NOT NULL DEFAULT 'UNCHECKED'
    CHECK(content_access IN ('UNCHECKED','AVAILABLE','CORRUPT')),
  content_round INTEGER NOT NULL DEFAULT 0 CHECK(content_round>=0),
  CHECK(content_access<>'CORRUPT' OR content_round>0),
  UNIQUE(asset_id,version_number), UNIQUE(asset_id,id),
  FOREIGN KEY(asset_id,restored_from) REFERENCES asset_version(asset_id,id),
  CHECK((origin='GENERATED')=(generation IS NOT NULL))
) STRICT;
CREATE INDEX version_name ON asset_version(name_key,asset_id);
CREATE INDEX version_image ON asset_version(resource_id) WHERE resource_id IS NOT NULL;

CREATE TABLE chapter_member (
  novel_version TEXT NOT NULL REFERENCES asset_version(id),
  ordinal INTEGER NOT NULL CHECK(ordinal>=0), chapter_asset TEXT NOT NULL,
  chapter_version TEXT NOT NULL, span_start INTEGER, span_end INTEGER,
  PRIMARY KEY(novel_version,ordinal), UNIQUE(novel_version,chapter_asset),
  UNIQUE(novel_version,ordinal,chapter_version),
  FOREIGN KEY(chapter_asset,chapter_version) REFERENCES asset_version(asset_id,id),
  CHECK((span_start IS NULL)=(span_end IS NULL)),
  CHECK(span_start IS NULL OR (span_start>=0 AND span_end>=span_start))
) STRICT;
CREATE INDEX chapter_use ON chapter_member(chapter_version);

CREATE TABLE version_link (
  output_id TEXT NOT NULL REFERENCES asset_version(id),
  revision INTEGER NOT NULL CHECK(revision>=0), ordinal INTEGER NOT NULL CHECK(ordinal>=0),
  input_asset_id TEXT NOT NULL REFERENCES asset(id),
  input_id TEXT NOT NULL REFERENCES asset_version(id),
  use_kind TEXT NOT NULL CHECK(use_kind IN ('SOURCE','SCRIPT','CHARACTER','SCENE',
                                            'PROP','REFERENCE_IMAGE','MATERIAL','PANEL')),
  position TEXT NOT NULL, note TEXT, source_novel_asset_id TEXT REFERENCES asset(id),
  source_novel TEXT, chapter_index INTEGER,
  PRIMARY KEY(output_id,revision,ordinal), CHECK(output_id<>input_id),
  CHECK((source_novel_asset_id IS NULL)=(source_novel IS NULL)),
  CHECK((source_novel IS NULL)=(chapter_index IS NULL)),
  CHECK(chapter_index IS NULL OR (use_kind='SOURCE' AND chapter_index>=0)),
  FOREIGN KEY(input_asset_id,input_id) REFERENCES asset_version(asset_id,id),
  FOREIGN KEY(source_novel_asset_id,source_novel) REFERENCES asset_version(asset_id,id),
  FOREIGN KEY(source_novel,chapter_index,input_id)
    REFERENCES chapter_member(novel_version,ordinal,chapter_version)
) STRICT;
CREATE INDEX link_reverse ON version_link(input_id,output_id,revision);
CREATE UNIQUE INDEX panel_slot ON version_link(output_id,revision,position)
  WHERE use_kind='PANEL';
```

`name_key` 用 Java 的 `strip().toLowerCase(Locale.ROOT)` 计算。全名核对用等值比较并限定当前版、同类和排除自身，不能建名称唯一约束。片段用 `instr(name_key,?)` 按字面匹配，按 name_key 和资产号排序，普通 B 树不能保证加速任意子串，需用 T18 实测。历史最大号在串行写事务内按资产取 `COALESCE(MAX(version_number),0)+1`。追加后以原当前版作条件更新 current_id，影响行数不为 1 则整单回滚。有效边反查必须把版本表与 version_link 按 `v.id=l.output_id AND v.link_rev=l.revision` 连接，只对目标输入筛选，不能把更正前边重新算入。

### 4.4 独占、迁移和事务执行

1. **独占。** 预检授权根目录与项目号，停稳原项目，使用进程内规范路径注册和 `FileChannel.tryLock` 独占固定锁文件。文件存在本身不代表占用，不能删除锁文件抢占。发现目录时先读项目号，锁后重新核验。只有明确创建流程允许建库，打开路径无库时拒绝。目标准备失败关闭目标连接和锁、恢复旧会话，不能提前清空工作区。
2. **数据库准备。** 使用 Xerial SQLite JDBC，在独占下先完成必要的 SQLite 日志恢复，校验通过前禁止应用写入。检查项目单例、模块历史、快照格式、`integrity_check` 和 `foreign_key_check`，核对受保护文件和历史隔离记录。历史隔离证据不可信或需要移动、复原时，保留现场并拒写，见 §4.8。每连接启用并读取确认 foreign_keys。初始方案采用本地 WAL、写连接 synchronous=FULL、单写和最多两个只读连接，读连接设置 query_only。只读查询不借写连接修改业务。锁不可用、结构过新或完整性、外键、关系归属校验失败时拒绝打开，不发布会话，不迁移、不补回执、不清理文件。已运行时发现同类问题立即停止接单，回滚未提交写入并隔离会话，未确定结果按 §4.5 保留。仅当能取得包含必要日志的一致副本、且相关表和有效修订可核实时，才在副本上以只读连接和 query_only 按 §3.2.6 E 离线诊断。无法信任读结果则终止诊断。由可信备份恢复后须重新通过全部校验再做正常复查。
3. **迁移。** 在正常接单前，按项目独占完成检查点并关闭连接，连同必要资源及恢复资料做一致备份。验证备份库、项目号和文件清单后再执行。persistence 引导 schema_version，装配清单按 Core、B 顺序选择缺失的连续脚本。首版只迁数据库，脚本与版本行在同一迁移事务提交，已应用文本摘要变化拒绝继续。JSON 版本单独升级，先用旧解码器读取、内存转换并校验，必要回写保持原版本号和引用，不触发正式建版。失败先回滚、复验，必要时从已核实备份恢复原集合，恢复不明不发布会话。中断后据版本行和备份清单核对，不重复跑已提交脚本。
4. **执行。** `read(project,session,work)` 在短一致快照内提取不可变行，关闭游标和读事务后再进行图遍历、图像解码和 UI 交付。`write(project,session,work,commitIf)` 在进入和提交前核对会话，拒绝旧任务。回调或谓词抛错、谓词为假或条件复验失败时回滚。只有事务完成后才完成返回阶段。排队的逐文件导入每项让出写线程。关闭时停止接单、等待读写和句柄停稳、完成 WAL 检查点、关闭连接、最后解锁，检查点不确定不能移交目录。
5. **失败映射。** 过期会话报 SESSION_INVALID，未授权报 FORBIDDEN，目标或结构竞争按 VERSION_CONFLICT、STRUCTURE_CONFLICT 返回 CHECK。先区分数据冲突与 SQL 故障，确定回滚才将数据库错误映射为 FAILED/PERSISTENCE_ERROR。提交阶段失联、终态写入未证实均返回 UNKNOWN/PENDING。日志仅记操作、阶段及诊断号，不带参数值、正文、凭据或原始异常栈。

### 4.5 正式操作、回执和重启恢复

**图 12　正式保存的两个提交点及失败登记**

```mermaid
sequenceDiagram
    participant UI as 调用方
    participant W as 写入协调方
    participant DB as 项目写入器
    participant E as EventBus
    UI->>W: Write 和冻结意图
    W->>DB: 验权，按完整 OpKey 判重
    alt 原键存在
        DB-->>UI: 原结果、PENDING 或 OPERATION_MISMATCH
    else 首次受理
        W->>DB: 事务一登记摘要与定位，取得所需占用
        DB-->>W: 受理提交已确定
        W->>W: 取一致输入，在写事务外做文件核实及变更计算
        W->>DB: 事务二复验，写业务、问题、步骤与成功回执
        alt 提交确定
            DB-->>W: 事务终结
            W->>E: 只发布已发生的事实
            W-->>UI: 原始回执，应答可丢失
        else 明确拒绝或确定回滚
            W->>DB: 独立短事务记录 CHECK 或 FAILED
            DB-->>UI: 终态落盘后返回，否则仍 UNKNOWN
        else 提交结论不明
            W-->>UI: UNKNOWN，禁止重做
        end
    end
```

1. **核对意图。** `OperationRepository` 用全键查唯一行，`digest` 对规范化命令计算 SHA-256。字段有固定次序和类型标记，区分空值与空串。列表保序、集合按身份排序。纳入原稿、结构与引用修订、内容及位置、准备号、草稿次序、步骤、两类备注与确认依据。排除会话和等待时间。basis 仅存格式版本、定位、关键版本与差异、分项校验值，不存完整请求、原图或密钥。同键同摘要先返回原结果，即使准备已消费或原稿已变化。同键异意图返回 OPERATION_MISMATCH，不碰原记录。
2. **受理。** 先查同草稿、步骤、候选、准备或同一次批次项等未决占用，拒绝换键绕过。两个独立导入项即使图片相同也分别判定。首次持有者将操作及资源锁定依据一起落盘，受理写入不明仅核对。受理成功、业务未提交时，对外只见 UNKNOWN/PENDING。重名和过期采纳的 Evidence 指向原 CHECK。新键先核实 prior、token、未变内容摘要和全部已展示差异，再复验数据库现场。只允许更新确认对应的观察值，不能换掉真实来源。
3. **计算与提交。** 写入前重新检查当前会话、执行权、原稿、结构与有效边、图和问题修订、所需文件证据与占用、步骤前置及尝试。纯计算依据过期丢弃本次计算，在事务外重取重算，不能重复受理。用户所见依据失效返回相应冲突。成功同时写主稿、成员、历史、引用、资源保护、问题、步骤、草稿基准、receipt 及明细和 FINAL/OK。对有效内容无变化的请求回传原版与 changed=false，不发建版事件。确定拒绝或回滚的独立终态事务只结清该操作的在途保护，保留可用准备、原候选和原草稿。
4. **交付。** `pending(Optional.of(session))` 按登记时间和操作号列本项目未交付操作，初始化走 `pending(Optional.empty())`。用 `receipt` 或 `creation` 读原键。外层 FAILED 是读失败，外层 OK 且内层 UNKNOWN 仍要等证据。显示终态且完成对象重绑后才调用 `acknowledge`。只将同作用域、同终态且非 UNKNOWN 的 delivered 改为 1，重复同值成功，其他报 STATE_CONFLICT。创建的交付标记在本机，项目内 pending 排除 CREATE_PROJECT。未交付项下次仍可发现，已交付的原回执仍可查询。

**图 13　丢失应答、事务前崩溃及证据不足的分流**

```mermaid
sequenceDiagram
    participant W as 工作台
    participant R as RecoveryCoordinator
    participant D as 独占项目和创建索引
    participant B as B 任务恢复
    W->>R: 启动核对创建或停稳后独占重开
    R->>D: 验身份、事务恢复、文件和操作证据
    alt 可信终态存在
        R->>D: 依回执核实业务，修复滞后索引或清尾
    else 证据齐全且确认未提交
        R->>D: 排除不可信隔离后登记本地失败，解除本次锁定
    else 不能判定
        R->>D: 维持 UNKNOWN 及保护
    end
    R-->>W: 可安全打开后按作用域列 pending
    W->>D: 查原键，处理后确认交付
    W->>B: 核对原计划关联、任务和尝试，不重新推理
    W->>W: 最后提示恢复已成功暂存的草稿
```

**初始化窗口。** app 先在目录外记录创建键、摘要、授权目标、INDEXED 与待交付标志。取得目标独占，确认没有既有项目，先持久推进 ENTERING 再进入建库。目标库初始化把 project、初始结构记录、CREATE_PROJECT 操作与成功回执同事务提交。成功后才可更新本机索引及最近项目，不激活作品。若在两个库之间退出，以原目录、原项目和原键回读为准。未建库时只有在仍可独占同一授权目录、旧创建者已停且阶段与现场共同证明从未进入提交时才登记未提交。目录丢失、不可访问或身份不符继续待查。未完成的创建不列为可打开作品，不覆盖目录。

**恢复判据。** 进程恢复或本机暂停接单后，先确认旧执行器停稳、没有旧事务或其他写者、项目确实独占，数据库已恢复且身份、结构和原子提交约束可信。校验 operation、receipt、绑定、资产历史、候选关联及步骤事实，核清原件发布和隔离。仅在这些证据共同证明业务未提交时，才以原键写 FINAL/FAILED 和 PERSISTENCE_ERROR，允许新号重新确认。若有可信成功或已知失败则优先交付原结论。矛盾或权限不足时保留 UNKNOWN 和原保护，阻止危险写入，待下次获得独占后复核。单次查空、超时、仅有受理记录、异常关闭标记均不能单独证明失败。B 已发出的请求只按原 TaskId、attempt 和供应商证据核对，无法判明保持 UNCERTAIN。禁止从本地事务结论推断远端是否执行。

### 4.6 草稿次序与正式保存交错

A、B 在 FX 线程冻结 Edit 后交后台暂存，初值按停顿 800 ms 或连续编辑最长 5 s 触发，实测慢写及中断后再定。所有同稿更新由项目写入器串行判定。

**表 21　草稿交错写入规则**

| 输入 | 事务内前提及变更 | 异常分支 |
| --- | --- | --- |
| `put(session,mark,edit)` | 首次创建下界行，次序可为 0。先核实项目、类型、基准和资源权限。保留完整输入，先取得新 DRAFT 占用、换入新稿、再释放被覆盖的那次保护 | 小于等于已处理下界或早于当前草稿即拒绝。同次同内容幂等，同次异内容报 STATE_CONFLICT。失败保留前次暂存和内存修改 |
| 手修暂存 | 验准备或同稿已有保护。保存资源号，落盘 Edit 的 preparation 置空。同次比较按该持久形态核对 | 暂存不消费原准备，暂存确定后可显式释放。无准备正式提交须核准同稿、受保护次序和图像，受理时转持独立在途保护 |
| 编辑器正式提交第 8 次 | 必须有 DraftMark，无需先暂存。成功先建立正式保护，推进 through_seq 至 8，按 Binding 记录正式基准，删除次序不大于 8 的草稿和对应保护 | 失败或未知不凭响应清稿。早已处理的 8 不能换号复活，原键重放先查回执 |
| 第 9 次早于结果暂存 | 保留 9 的正文和引用，仅在同次成功事务内重绑基准、结构修订及嵌套身份。已有新章、新分镜依 Binding.local 对应，首导转为修订。若 9 已移除本次建成成员，保留待确认移除意图 | 不再是同一编辑依据则停止覆盖并提示核对。仍在内存的 9 由编辑器取得 8 的回执后改绑再暂存，已在途的 9 只有能证明源于该次保存才可改绑 |
| `discard(session,through)` | 仅经用户明确同意，取下界较大值，仅移除对应范围及其保护。重复放弃安全，结束编辑后新稿换 DraftId | 仍有未决提交先核对，禁止误释在途保护。迟到的旧暂存不得重建草稿 |

重开时先核对正式回执，按 saved_at 降序、id 升序列出最新成功稿。恢复后仍标为未保存，起始稿变化时先对照。自动暂存与明确放弃均不生成正式回执、不增版、不触发复核。 整书暂存保留 N、各章 local 与 B、完整目标顺序和移除集合。重开按 N 还原 M，另查 C，按 §3.1.6 逐章核对。仅本稿成功回执可自动重绑相应成员，独立切版不会重写草稿基准。

### 4.7 资源发布、使用和异常恢复

**解码前检查与并发额度（审查 D03）。** app 装配时给 Core 的 `ResourceFiles`、`ResourceOperations` 和 `VerifyResource` 注入同一个进程内 `DecodeBudget`。准备、复核、预览、导出预检与实际读取共用总额 B。内部只保存上限、已预留字节数及各次预留的大小和释放标记，不落库，不改变 `ResourceId`、`PreparationId` 或长期引用。表中宽高只记录已核实原件的真实值，不能用上次尺寸替代本次文件检查。

1. 在后台以有限字节读取同一受保护输入的文件头，按 PNG、JPEG 实际格式取得宽高、位深与通道。禁用无关元数据展开。读取不完整、格式矛盾或布局无法安全估计时停止，不尝试整图分配。先验宽高为正且各不超过单边限额，再用带溢出检查的 64 位运算求 `P = 宽 × 高`，检查总像素上限和解码器允许的行长、数组长度。
2. 在申请像素缓冲前估计 `E = 源行跨度 × 源高 + 目标行跨度 × 目标高 + 转换及编解码工作区`。行跨度按实际位深、展开通道数、行对齐和解码器输出布局向上取整，覆盖同时存活的中间副本、色彩转换和流缓冲。逐次检查乘法、加法与取整溢出，任何无法界定的布局均拒绝。仅 `THUMBNAIL` 在确认解码器能受控下采样时可缩小目标并重算，源图仍须通过硬限制，无法证明节省时按完整源图计。不得用缩略图替代准备、原图核验或导出。
3. `DecodeBudget.tryReserve(E)` 在同一临界区检查 `0 < E ≤ B − 已预留` 并扣留额度，成功才在计算池解码，退出临界区后执行耗时工作。单项超过 B 不排队。额度不足时不启动完整解码。导入超限、尺寸非法或算术溢出返回 `FAILED / INVALID_ARGUMENT` 并标出文件和限制。已有原件超过本次预算，或任一任务（含导入）单项未超限但并发余量不足时返回 `FAILED / RESOURCE_BUSY`，提示调整条件或稍后重试。不占写线程等待，不持一份额度等待下一份。
4. 内部试解码、核对和预检按件在 `finally` 关闭读取器并归还额度。`acquire` 先建 READ 保护，预留失败撤销本次保护，成功把额度交给现有 `ImageHandle`。A、B 与核心视图在句柄有效期内后台解码一次，流与句柄在完成、异常、取消或迟到时均关闭。预留后若计算池拒收、排队时取消、会话失效或句柄未交付，由当前持有方回收未使用的额度、流和本次 READ。执行中的解码须待真正退出后才释放，重复关闭不重复归还。比对与多格输出逐件完成后再开下一件。只保留当前显示所需结果，缩略图入缓存按解码后实际占用另计，见 §6.2。
5. 预算、队列或取消导致的中止不证明原件损坏或已修复，不改 Access、失效轮次或问题。确有文件异常才按 §3.2.6 E 核实。失败只清理本项未发布的临时文件和本次占用，不进入正式导入，已提交项及其回执不变，批内其余项继续。导出预检任一项超限则指出页格、释放整组并停止本次输出。 取消批次则仅停止未开始项。

**准备和发布。** `ResourceFiles` 以独占新建方式将授权文件流式写入同卷 tmp，按上述步骤验头、预留并完整试解码 PNG 或 JPEG，计算 SHA-256，刷写关闭后复核。后缀不符保留 mismatch，提示后 importImage 要求 formatSeen=true，坏图拒绝。相同摘要的准备按项目内摘要串行协调，在事务外持短期读取保护，核实原件可读且逐字节相同才复用。无可复用文件时分配新 UUID，移动到未占用的最终相对路径并核对，不替换原件。随后短事务复验资源状态、独占及隔离条件，登记资源并为本次申请单独写 HELD。只在提交成功后返回 PreparedImage。此处不产生正式版本或操作回执。

**A09、Q08 多选串行。** A 用一次文件选择形成一个批号和统一新建类型，按选择顺序在后台复用单项流程，不同时启动批内两个文件。每项独立校验、prepare、确认、importImage 和记录结果，使用独立准备凭据与操作号。单项失败继续下一项。未知只按原键核对，保留占用，不重投。每项完成更新进度，成功、失败、待核对、未开始合计等于选择数。取消后让在途项安全收尾，不撤销成功项。A 不建第二套资源账本，Core 仍以批号与逐项回执支持恢复。与预览或导出重叠仍共享解码上限。并行与高级批次界面留待 P2。

**使用和回收。** 导入、手修、候选登记先按原键核对，再验 HELD、准备与资源、所属项目和会话。受理后凭 locked_op 阻止释放。正式提交时先建立版或候选保护，结清该准备并撤销本次在途保护。手修无变化只结清准备。另一份共享准备不受影响。合法释放 HELD 置 RELEASED，已消费或已释放返回 DONE，跨会话拒绝，未决锁定返回 RESOURCE_BUSY。重开时只清旧执行环境已结束且确定无主的残留准备和读占用，旧准备号不跨会话复用。

`acquire` 在读原件前独立建立 READ 保护，绑定本会话和句柄，关闭仅解除该次保护。导出先以同一快照取页序、范围、页版、具体格位、问题与原件，按资源去重。短事务复验修订并一次建立整组 EXPORT 保护，随后在事务外逐件预检。任何缺格、缺图或损坏按原页码与格位报告，拒绝整次输出并释放全部占用。成功后即使改页序也不改变本次输入。B 每次按导出用途传 exportLease，Core 在 acquire 时校验会话和覆盖范围。预览结束释放，启动前重新冻结并比对范围、页序、页版、用图与问题。不同则释放并请用户重确。B 在 finally 先关流与句柄，再幂等 `releaseExport`。读取、预览和预检发现原件异常只报告事实，由 Core 独立执行 VerifyResource。核对前排除隔离与取消，确认连续失效时才推进轮次并登记原因，详见 §3.2。

**表 22　文件中断核对**

| 中断位置 | 重开后动作 | 不可越过的边界 |
| --- | --- | --- |
| 临时文件未写完或已发布但未提交元数据 | 依据项目受管文件名核对准备、回执和全部保护。仅清理确证属于本应用且无主的文件 | 不按文件年龄或名称猜测原件已废弃 |
| 准备已提交但结果未送达 | 核对旧会话和在途操作，无使用者时解除这一份准备 | 不清同 ResourceId 的其他准备 |
| 正式提交或候选占用转换时中断 | 先查原键，再对照正式版本、候选保护与准备。事务前后只能呈现一种完整状态 | 证据冲突立即保护，不能补建第二份结果 |
| 发现历史隔离记录 | 只读核对 rel_path、guard 路径、摘要、状态与原键。首版不触发清理恢复或删除 | 无法核实或仍需处理的现场拒写，保持保护，不误记 BROKEN |

### 4.8 联合登记、采纳与清理

`CandidateCoordinator` 由 app 实现 CandidateService，使用 ProjectTransactions 及双方受限参与端口。RETAIN、ADOPT 先在受理短事务内调用 `CoreParticipant.previous(write,command)`。非空即返回所含原结果或拒绝，只有空值并确认受理已提交才有执行权。受理的 `commitIf` 仅在 previous 为空时通过，保存候选、资源、任务或准备定位。采纳先用契约 §3、§5 读取必要版与引用，Core 按 OpKey 暂存预计算，register 只消费对应结果。缺失或内部修订过期则退出业务事务，在事务外重算后复验，不再次受理。正式写入的 `commitIf` 仅在所有参与结果 OK 时放行。内部返回的临时 Receipt 在总提交前不得交给 UI。

装配时由 Core 将同一份 VersionWriter 和本次受理后的预计算逻辑绑定给参与实现，app 仅负责在两笔事务之间驱动准备工作。预计算以项目、OpKey、意图摘要及所读修订为键，仅持有不可变差集。内部准备逻辑在 app 组装联合用例时绑定，不加入 CoreParticipant，不向 A、B 暴露。尝试终结或会话停止即释放。若进程在两笔事务之间退出，仅按 §4.5 恢复，不能从缺失的内存差集推断已提交。

**表 23　联合命令的提交边界**

| 联合动作 | 事务内次序和复验 | 提交或拒绝 |
| --- | --- | --- |
| RETAIN | B `attach(write,item)` 验任务、尝试、返回序号（单图为 1）、候选和取消状态。Core `occupy(write,item)` 核准备、转候选占用、写回执 | 任一拒绝均回滚，原件不可由 B 直接删除。按原键查未知，取图不重复登记 |
| ADOPT | B `lock(write,adoption)` 验候选、修订、尝试及完整来源。Core `register(write,adoption)` 复验目标、上游、步骤和核准依据，在同一事务建立正式版及生成快照、转交候选资源保护、落问题、步骤和回执。B `link(write,candidate,frame)` 关联唯一正式版 | 原稿和输入变化一起返回 CHECK。重确认保留真实输入和仍未解的原因。关联失败共同回滚，保留候选。其他键重复采用已归档项报 STATE_CONFLICT。成功不自动换页 |
| CLEAN | 首版无清理入口。对误调在有效会话内先经 `previous` 核对历史键与命令，同键异内容拒绝，未决保留待查。确定为新意图则直接拒绝，不进入受理与执行业务的提交点 | 新意图返回 FAILED / STATE_CONFLICT，无成功回执、资源变动或清理事件。原已清理状态不复活 |

**图 14　候选保护与历史键核对**

```mermaid
sequenceDiagram
    participant B as B 候选页或测试
    participant J as app 联合用例
    participant C as Core
    B->>J: 误调 clean，提交原键与命令
    J->>C: previous 先核对原键及完整请求
    alt 已有记录
        C-->>J: 原结果、未决或命令不符
    else 新清理意图
        C-->>J: FAILED / STATE_CONFLICT，不受理
    end
    J-->>B: 原样返回，不隔离或删除
```

不采用只改变审核事实。保留完整图片、候选、任务、尝试、调用、正式稿与仍在途的准备、读取和导出占用。`previous` 对 CLEAN 必须返回非空结果，不得因查询异常把旧键当成新命令。历史隔离记录涉及未核实状态或仍需执行文件变动时只读诊断或拒绝打开。原 v1.0 的 `reserve/isolate/markCleaned/finish/recover` 协作及跨事务互斥、隔离中断矩阵在 P2 重新启用前复验，首版不走这条路径。

以上均须以真实 SQLite 临时项目、独立进程中断和 Windows、macOS 文件系统实测。尤其要验证 WAL 检查点、文件刷写和移动、不可信隔离拒写、项目切换、故障后的恢复证据与锁释放。

<a id="ui"></a>

## 5 工作台 UI 与应用装配详细设计

### 5.1 工作台布局与主题

PR #3 的 `2cd96f3` 记录了最早的只读外壳和注册校验。UI-01 将欢迎窗口和各项目窗口分离。UI-01B 在同一 JavaFX 工作台中独立管理活动栏、工具面板和编辑标签。跨模块约定见[工作台设计规范](../../design/ui-guidelines.md)。

**图 15　依赖面板以图谱中心为当前资产，属性区显示另一个选中节点。**

```text
PanelWeft    文件    编辑    视图    工具    帮助      [主页 · 潮汐邮局]   搜索   显隐
──────────────────────────────────────────────────────────────────────────────────────
活动栏    │ 依赖关系          │ 项目概览 ×   [乙 · 岸与桥 V1 · 图谱 ×]  │ 属性
资产库    │ 搜索资产名称      │ 双向关系  深度 2  自动布局  定位所选 …  │
[依赖]    │ 当前资产          │                                         │ 所选节点
变更      │ 乙 · 岸与桥 V1    │ 林遥 V1 → 甲 · 远眺 V1 → 乙 · 岸与桥 V1 │ 林遥
计划      │ 查看依赖图        │                                         │ 引用 V1
AI 生成   │ 依赖追溯          │                          缩放  适应窗口 │ 当前 V2
排版      │ 最近查看          ├─────────────────────────────────────────┤
──────────│ 潮汐邮局          │ 后台任务    通知    图片预览            │
后台任务  │                   │                                         │
设置      │                   │                                         │
──────────────────────────────────────────────────────────────────────────────────────
状态栏    潮汐邮局                           只读图谱                核对操作
```

`FxWorkbench` 用 `BorderPane` 放置菜单栏、活动栏、工作区和状态栏。`WorkspacePanes` 用横向和纵向 `SplitPane` 容纳侧栏、唯一的 `TabPane`、右侧属性与 `BottomPanel`。项目窗口初始外框 1280×800，通常最小 720×480，受屏幕可用区约束。活动栏标准宽 76，紧凑宽 48。左侧工具面板初宽 264，可调范围 180～440。中央保留至少 340 的宽度，窄窗口按空间调整侧栏。右侧属性初宽 268，底部初高 164，两者默认收起。单位均为 JavaFX 逻辑像素。

活动栏仅高亮当前展开的工具面板。单击其他入口替换工具面板，重复单击收起或恢复。顶部显隐按钮或 `Shortcut+B` 恢复最后的面板。切换面板保留中央标签及其内容，切换标签保留左侧面板和局部选择。顶部主页、项目名称、“视图 → 项目概览”和 `Shortcut+Shift+H` 复用同一概览。全部标签关闭后，`EmptyEditor` 提供返回概览、搜索资产等可用命令。

深浅主题由 `Theme`、`ThemeManager` 和共用 CSS 控制，图标使用 `Icon`。焦点、按下、活动和禁用有独立反馈。版本、未保存、待核对和不可用状态配合文字提示。长名称保留完整悬停提示，树内选中状态与活动面板分开呈现。底部展示本窗口后台任务、通知及图谱图片预览。状态栏只补充操作反馈。

### 5.2 构造、注册与六个一级入口

`Desktop` 管理欢迎窗口和各独立项目窗口。项目独占打开后，每个窗口获得各自的 `ProjectRuntime` 和 `FxWorkbench`。每个运行时只服务一个活动项目。JavaFX 节点及界面变更在 FX 线程完成，存储、文件、查询和图谱布局在后台执行。

**图 16　app 的显式装配。虚线表示待联调的模块贡献。**

```mermaid
flowchart TD
    A["PanelWeftApplication"] --> B["Desktop · 欢迎窗口与项目窗口"]
    B --> R["ProjectRuntime · 项目服务与会话"]
    R --> C["SqliteProjectStorage / WriteCoordinator / SessionEventBus"]
    R --> K["Core 服务 / CandidateCoordinator / OutputPlatform"]
    B --> W["FxWorkbench · 每窗口一个"]
    R --> W
    W --> M["LocalTaskManager"]
    B --> E["EvidenceViews.install"]
    E --> V["StartViews / EvidenceViews / 四个公共面板"]
    F["A · 资产管理和编辑贡献"] -.-> E
    G["B · 生成与排版贡献"] -.-> E
    E --> Z["Workbench.register · 一次性注册"]
    V --> Z
    Z --> J["ViewRegistry"]
    W --> J
    J --> P["PanelCatalog / SidePanels"]
    J --> T["TabProvider / WorkspaceTab"]
```

1. `ProjectRuntime` 向 Core 注入存储、读写协调和通知能力。联合装配时 B 通过受限执行环境访问所属仓储，提供候选参与端口，取得协调后的 `CandidateService`。标签页不接收事务端口，A 不持有 B 的生成端口。
2. `Desktop.present` 构造工作台，把 `prepareLeave` 和 `refreshSession` 交给运行时。app 按模块注入必要服务，统一调用一次 `register(entries, panes, tabs)`。`ViewRegistry` 在安装前检查导航和工具键非空且唯一、每种活动最多一个主面板、每个视图最多一个标签提供者。完整联合装配另查路由是否齐全。
3. `PanelCatalog` 根据当前会话的可见导航、目标视图和可用提供者生成活动栏。只解析入口，不触发业务路由。未接入的 AI 生成和排版显示禁用原因。项目入口归 app，带会话的 `PROJECTS` 为概览，无会话的 `PROJECTS` 返回欢迎窗口。后台任务和设置单列在下方。
4. `SidePanels` 首次展开时创建并缓存面板，先交付 `context(location)` 再调用 `activate()`。隐藏只调用 `deactivate()`，保留搜索词、树展开状态、选择和滚动位置。再次显示时传入最新上下文。原有 `ToolPaneProvider` 支持导航目标时可随面板挂载，其余按活动标签匹配的工具进入属性区。项目释放时关闭缓存句柄、监听和在途请求。

**表 24　活动栏与工具面板。右列为用户在面板中选择对象或命令后的路由。**

| 入口与面板 | 导航键 | 主面板键或接入点 | 中央工作内容 |
| --- | --- | --- | --- |
| 资产库 | `asset-editor.library` | `app.resources` · LIBRARY | 单击只选中，双击或 Enter 优先开编辑器，缺席时打开相应只读详情。右键操作携带该行精确版本 |
| 依赖 → 依赖关系 | `app.graph` | `app.dependencies` · TRACE | 选择当前资产、最近版本、分类项或搜索结果打开图谱，次级操作打开依赖追溯 |
| 变更 → 变更管理 | `app.impact` | `app.changes` · IMPACT | 进入全部影响清单、按原因筛选或按受影响成稿版定位复核记录 |
| 计划 → 更新计划 | `app.plan` | `app.plans` · PLAN | 选择原因、继续未确认预案、打开正式或已完成计划 |
| AI 生成 | `generation.tasks` | B · TASK | 任务、候选、历史。GENERATE 仍须指定已保存分镜 |
| 排版 → 漫画排版 | `generation.pages` | B · PAGE | 页面列表、具体页面及画格选择。导出走 EXPORT |

### 5.3 定位、标签复用与失败恢复

`ViewRegistry.identity` 和 `sameTab` 按会话、视图及对象身份匹配，忽略位置字段。编辑草稿与计划步骤按表 25 处理。图谱和上下游追溯均用 `TRACE` 和精确 `Ref`，工作台另按 `GraphTab` 区分展示方式。标签键不使用标题、版号或页码。空会话仅用于 PROJECTS、SETTINGS。

`FxWorkbench.contextChanged` 只接受当前活动页的变化。历史页取所选正式版，复核页取具体成稿，图谱取中心版本，属性区独立跟随所选节点。对照页、概览和空白工作区无单一资产上下文。只有中央位置给出资产且未指定版本时，依赖面板才异步解析当前版本。资产树的单击不改写这一位置。

**表 25　Location 字段到标签及焦点的映射。未用字段一律为空。**

| 目标 | 稳定身份与校验 | 复用动作 |
| --- | --- | --- |
| EDIT、PAGE 的编辑 | 已有稿用 asset，新稿或恢复给 draft。已绑定的草稿按关联资产查编辑页。PAGE 无对象时为页序入口 | 首存后由所属页根据 `Binding.local` 及 `saved.asset` 更新自身 `location()`。外壳在成功回调及每次查找前重读，按新键复用。碰到另一脏稿先提示核对，不合并或覆盖 |
| HISTORY、COMPARE | 历史列表用 asset，精确只读查看附 exact 并按版分开。对照用有方向的 exact、compareWith，二者同资产 | 左右互换按反向版本对重新打开。不得把另一版当作当前编辑基准 |
| TRACE、FRAME、具体页面或其他精确查看 | exact 指定实际版本，若另给 asset 须同属。页面逐格定位用页版及 position，其他引用用成稿版及 linkPosition | 同版换位置只移动焦点。定位当前编辑目标时优先复用同基准编辑页，历史版或与脏稿基准不同则单独只读查看 |
| IMPACT、PLAN | 分别用全清单或 exact、计划列表或 plan。步骤必须同时给 plan 和 step | 复核在同一成稿下选择具体原因，问题编号保留在页内。计划页按 step 聚焦，重查归属及状态 |
| GENERATE、TASK、CANDIDATE | 生图用正式分镜 exact。任务按列表或 task，候选用 task、candidate，由 B 核实 | 生图需区分计划内步骤。进入已存在编辑页时 plan、step 只作经核实的交接上下文，不自动改绑已有草稿或在途请求 |
| PROJECTS、LIBRARY、SETTINGS、EXPORT、PAGE 列表 | 各入口在适用会话内各一页 | 复用时保留用户筛选和未提交输入，输出目标仍须重新授权 |

**图 17　从乙页问题定位上格。返回旧请求时保持当前所选标签。**

```mermaid
sequenceDiagram
    actor U as 用户
    participant W as FxWorkbench
    participant Q as AssetQueryService
    participant T as 目标标签页
    participant L as 当前左侧面板
    U->>W: open，PAGE 加乙1及 TOP
    W->>W: 校验会话、字段组合和提供者，记录定位序号
    W->>Q: detail(query, exact)
    Q-->>W: 返回该版 PageLayout 或错误
    W->>W: 切回 FX，复验会话、序号、TOP 及所见版
    alt 定位失效或缺项
        W-->>U: 保留原标签和焦点，指出位置或丢弃迟到响应
    else 通过
        W->>T: 复用或 create，保持左侧活动选择
        T-->>W: 提供目标内容
        W->>T: activate(target)，定位上格
        W->>L: context，传入有效的中央定位
        W-->>U: 选中目标页，更新属性与菜单
    end
```

`open` 返回 `CompletionStage<Result<Unit>>`。先检查 `Location` 构造器未覆盖的必填项、项目归属、类型和位置，再查匹配页。草稿查 `DraftService.read`，计划查 `UpdatePlanService.get`，任务查 `GenerationPort.status`。候选关系由 B 在其所持任务上下文中核实，不能仅凭 task 存在放行。位置只按该版的 slots 或有效引用定位。缺失版、非法位置、旧会话分别报 VERSION_MISSING、ILLEGAL_REFERENCE、SESSION_INVALID，禁止替换为当前版。

选中另一标签时，旧页 `deactivate()` 保留输入，目标页 `activate(target)` 定位，工作台更新属性、面板上下文和菜单。失活只暂停相关刷新，仍保护草稿。会话已失效或请求已被后续操作取代时，丢弃返回值，释放已关闭目标的图片句柄。

`WorkspaceHistory` 在安全关闭成功后按项目保存本机 `workspaces/<项目标识>.properties`。记录最后面板及显隐、侧栏宽度与底部高度、可恢复标签及活动位置、主动留白状态和最近 8 个去重依赖版本。重开时以新会话逐项只读校验，跳过损坏位置、缺失版本和无提供者的视图。没有可恢复内容且未指定留白时打开概览。首次使用默认展开资产库。恢复不会代替用户复核、确认预案或提交生成任务。主题、导航外观和窗口位置沿用应用级偏好。

### 5.4 活动命令、保存与离开保护

菜单显示、切页、操作完成和快捷键触发时重新读取活动页的 `enabled()`。仅对仍有效的动作调用 `execute(TabAction)`。沿用 Shortcut+S、Shortcut+Z、Shortcut+Shift+Z、Shortcut+W。撤销与重做按 A13 的 P1 范围开放。未接入或无历史记录时禁用。页内保存按钮和菜单共享所属页的同次确认。焦点变化不把在途命令转给新页。

**表 26　单页关闭与项目离开共用的处理规则。**

| `requestLeave()` 的成功值 | 工作台动作 | 拒绝离开的条件 |
| --- | --- | --- |
| CLEAN | 复验 `dirty()` 为假且无未决提交 | 状态变化或仍在保存 |
| SAVE | `execute(SAVE)`，已有同次提交则等待原结果。成功后再验 dirty | CHECK、FAILED、UNKNOWN、异常或保存后继续输入。新输入须再次询问 |
| DISCARD | 明示放弃范围，所属页保存答复对应的 DraftMark。明确同意后才调 `discardConfirmed()` | 次序已变、已取消、仍在核对原提交、丢弃失败或仍脏 |
| CANCEL | 立即保留原选择和内容 | 终止本次收尾 |

关页先消费 JavaFX 默认关闭事件，禁止重复关页。离开项目时先按标签顺序收集选择，再逐一处理保存，最后处理已确认的放弃。任一答复无效立即停止，已经提交的正式成果保留。保存期间允许继续输入，交接前最后一次核对所有页的修改和在途状态，核对通过时在同一 FX 回调内暂时锁定编辑。交接失败解除锁定。对话框关闭视为否。`confirm` 只返回选择，不能代替正式命令的版本、修订或 Evidence。每次异步返回均核查会话、页实例与存活代次。不能关闭的页置前并说明下一步。单页通过后移除标签并幂等调用 `close()`。活动页改变时释放其专属上下文工具，保留项目级左侧工具面板。释放订阅、计时器、本地等待、流和句柄，保留项目共享任务。项目级检查通过时先保留页面，待 §6.1 交接成功再统一释放。

提交第 8 次编辑后，回执到达前继续输入到次序 9 时，页面仅在原回执成功时把 8 标为已存，用回执更新基准并让 9 保持脏状态。暂存失败保留内存及上次成功稿。UNKNOWN 时标为“结果待核对”，仅按原键查回执。需要停稳恢复时走第 4 章协调器，核实前不重做、不清稿。成功交付由所属页落实绑定，再确认交付。查得确定失败可保留本地输入重新确认。恢复操作不依赖事件到达。

### 5.5 版本历史与版本操作

**图 18　HistoryTab。切回第 4 版后仍可看到全部五版。**

```text
画格甲    当前第 4 版    共 5 版    已启用                  [停用]
[正式版本]  [操作记录]                 [选择两版对照] [查看引用]
版次       保存时间       创建方式      来源备注     变更说明
5          12-24 14:02    外部导入      手修稿       袖章改形
4 · 当前   12-24 09:00    外部导入      —            —       在用
…                                                             [更多]
所选第 5 版   [原快照]  [原始引用]  [核实引用与更正记录]
                                    [切为当前] [从此版另存恢复]
```

保存 asset、选中 Ref、比较队列和两套分页修订。并行读 `summary` 与 `versions(window, asset, MANAGE)`，按正式编号倒序。操作记录另读 `VersionService.history`，用 beforeNumber、afterNumber 展示指向变化。选行用 `detail` 显示当时名称、来源、两项备注、恢复来源、实际取材与更正说明。分别呈现停用、当前、在用和内容可达状态。任一返回显示的当前版不一致时重读并暂停确认。

切换前确认当前版与目标版，调用 `switchTo`。恢复先列原稿及核实引用，带所见 `linkRevision` 调 `restore`。原文操作展示目标组合及独立章当前版，按 §3.1.6 提醒保留未提交输入。启停先读 `usage`，列使用者和具体位置，以当前版、预期状态、目标值及 `usageRevision` 调 `setActive`。读取失败、目标必要内容不可读或所见依据已变时禁止相应提交。成功后重读摘要及操作记录，提示受影响成稿数，不改变已开编辑器或页面用图。无删除版本入口。

### 5.6 版本对照

**图 19　CompareTab。对照页内左右分栏，下面列出核实引用的变化。**

```text
页面乙          左 第 1 版  →  右 第 2 版           [交换左右]
  第 1 版 · 历史                 │  第 2 版 · 当前
  上格  甲 1    下格  丁 1       │  上格  甲 2    下格  丁 1
  [查看当时依据]                │  [查看当时依据]
核实引用变化    上格  甲 1 → 甲 2（换版）    下格  无变化
```

以有方向的 Ref 对请求 `compare(query, left, right)`，依据 `Diff.left/right` 渲染快照与两项备注，`removed/added` 按用途和位置配对，单侧保留增删。文本标明字段及段落，页面按格位核对，图片逐侧申请原版预览、后台解码并等比显示，释放本侧句柄再开另一侧，资源忙时保留可见一侧并可重试。缺图侧显示位置、版号和“内容不可读”，另一侧及文字证据仍可查。切换方向后旧请求失效，不修改当前指向。

### 5.7 上下游依赖追踪

**图 20　TraceTab。路径列表为 P0，“依赖图”打开独立的只读图谱标签（C15，P1）。**

```text
从乙 1 查看   [上游来源] [下游使用]                    [依赖图]
  位置     路径（成稿 → 实际输入）                  当前输入    状态
  上格     乙 1 → 甲 1 → 林遥 V1                     林遥 V2    在用
  下格     乙 1 → 丁 1 → 林遥 V1                     林遥 V2    在用
[展开下一层]  [更多路径]  [定位原处]  [查看详情]
```

保存起点、Direction、查询修订、展开路径与焦点。调用 `trace` 分页，以路径上每段的成稿、实际输入、用途和位置区分行。反查从选定 Ref 换向发新请求，箭头保持制作引用方向。断点保留实际 Ref、可查编号和末个已知位置，标明原件缺失或内容不可读，无登记显示“无已知引用”，查询失败提供重试。`GraphTab` 通过 `GraphQuery` 读取指定中心、方向和深度的关系，合并同版节点时保留平行边，折叠只撤去该分支对图的显示贡献。按需查 `impacts` 标明问题类型。图只读，不提供连线。切换工具面板保留缩放、平移、所选节点和已有布局。窄窗口在“更多图谱操作”中保留布局、定位和刷新命令。误记更正从详情单独进入，列出原值和完整拟核实值，提交理由及引用修订给 `correct`。遇环展示 `Problem.cycle`，保留输入供调整。

### 5.8 影响清单与逐因复核

`ChangesPanel` 通过 `OverviewQuery.changes` 读取已登记原因，按成稿精确版本组织行，分别统计资产数和原因数。复核后按事件刷新。面板只负责定位，`ImpactTab` 继续执行复核保护和修订检查。

**图 21　ImpactTab。示例为设定更新后，乙页经两个位置受到同一改动影响。**

```text
在用待办  3 份成稿                  [重新读取]  [选择更新范围]
甲 1   直接       丁 1   直接       ▸ 乙 1   间接 · 两条路径
乙 1    版本变更  林遥 V1 → V2    待复核      [对照] [路径]
        上格经甲 1     下格经丁 1              [定位选中处]
本次原因   [保留] [暂缓] [手改]       理由 [              ]
                                  [取消] [确认本项] [处理历史]
```

`impacts(window, null)` 以成稿版为行，展开按问题号和修订保留选择，`paths` 按需取位置与路径。只在取完相应页后显示确数。指定成稿版用 `impacts(window, output)` 查历史。CHANGED 显示适用的 KEEP、DEFER、MANUAL、GENERATE，不能生成的目标不显示生图操作。填非空理由并锁定 output、actual、target 和问题修订后提交 `review`。DISABLED、BROKEN 分行提供定位、修复提示和 `recheck`。缺图立即提示，后台核实后重读，未核实不能先行销项。所见修订变化则保留已输入的理由，重列差异再确认。决定只作用于选中的原因，其他待办与实际用版不变。

### 5.9 增量更新计划

`PlansPanel` 按步骤是否全部 DONE 区分已完成与其他正式计划。新建入口先引导用户到影响清单勾选原因。未确认预案由本会话的计划列表标签持有，存在预案时禁用新建并显示继续入口。跨重启恢复正式计划定位，不序列化未确认输入。

**图 22　PlanTab。生成成功尚待采用，页面仍在等待正式结果。**

```text
[计划列表]   本次更新   已完成 0 / 2            [查看确认依据]
顺序   成稿     工作       输入或前置          当前状态
 1     甲 1     重绘       分镜 3、林遥 V2     待采用  [审核候选]
 2     乙 1     上格换图   等待步骤 1          等待    [查看原因]
步骤 1   模拟任务   第 1 次尝试     已取得候选     [查看任务]
```

列表用 `list`，详情用 `get`。从 ImpactTab 发起时，app 先打开 PLAN 的列表页，定位成功后由该页接收本次勾选的只读 Issue 列表，按会话与修订复验。多项选择留在页内，不塞入 Location，不覆盖已有未确认预案。预览按用户选择构造 StepSpec，`preview` 后逐项列既有版、所等成果及顺序，缺项让用户补选或改用已有版。等待环按 `Problem.waiting` 展示。退出不建计划，确认才 `create`，据回执的计划身份打开详情。执行页只按返回的 StepState 统计 DONE，列出 WAITING 的前置、READY 的可用动作、RUNNING 的任务、AWAITING_ACCEPTANCE 的确认入口、BLOCKED 的原因和允许恢复方式。

跳转前重读步骤。手改到 A 的 EDIT，生成到 B 的 GENERATE，页格更新到 B 的 PAGE。交接均携 plan、step，生图的 exact 是**正式分镜**，目标画格原稿从 `StepSpec.base` 取得，不能用目标画格填分镜字段。缺少正式分镜则先补核，不自动选取。关联任务用 `status` 查实际尝试，由 B 打开任务或候选。仅归档失败时只显示重试保存，结果未知只能查原操作。依赖满足后显示“可换图”，仍须另行逐处确认。跳转本身不发 STARTED，不提交业务，不触发推理。反馈及正式提交见 §3.3。

<a id="runtime"></a>

## 6 公共运行机制与测试基础设施设计

### 6.1 会话交接、恢复与退出

`ProjectHandover` 在 app 实现 `ProjectService`，内部持有当前可空 Context、交接序号、接单门及目标存储句柄。内部阶段为闲置、活动、收尾、准备目标、释放。它们不增加公共状态。交接以单次原子占用保护，并发切换报 STATE_CONFLICT，previous 不符报 SESSION_INVALID。重复打开已核实为当前的项目仅激活。无项目时 previous 为空，仅首次从目录发现时允许 target 为空。创建只初始化，成功后再打开。

**图 23　切换交接。保留旧锁和可恢复的旧页面直到目标准备成功。**

```mermaid
sequenceDiagram
    participant A as A 项目入口
    participant P as ProjectHandover
    participant W as FxWorkbench
    participant B as GenerationPort
    participant S as 存储与恢复协调器
    A->>P: open(previous, target, directory)
    P->>P: 预检身份与权限，冻结普通接单
    P->>W: prepareLeave(previous)
    W-->>P: 各页与本地作业的检查结果
    alt 拒绝离开或本地保存未决
        P-->>A: 保留旧会话及输入，开放核对
    else 允许继续
        W-->>P: 告知未决可能计费且结果可能无法恢复，传递用户选择
        P->>B: quiesce(previous, detachConfirmed)
        B->>B: 持久化未决及完整结果，核实本地线程、事务和文件停稳
        B-->>P: 允许离开或无法安全交接
        opt B 已允许离开
            P->>S: 排空旧读写，独占目标，迁移及核实恢复状态
            S-->>P: 可交接或失败
        end
        alt 未获准离开或目标准备失败
            P->>S: 释放本次取得的目标占用
            P->>B: resume(previous)
            P-->>W: 恢复旧选择、未放弃的内容及可用命令
        else 准备成功
            P->>W: 失效旧会话，关闭旧标签、订阅与面板
            P->>S: 关闭旧连接并最后释放旧锁
            P->>P: 发布新会话与交接事实
            P->>B: resume(新会话)
            P-->>A: 返回新 Context，提示未交付结果与草稿
        end
    end
```

- **启动与打开。** app 先核对本机 `catalog.sqlite` 的创建记录，经 `pending(Optional.empty())` 和 `creation` 找回初始化结果。目标预检不接管项目。首次打开跳过旧会话收尾。旧会话存在时，`prepareLeave` 不递归打开项目，交接窗口只受理必要保存、核对、取消、占用释放及安全收尾。尚未确认的本地提交按第 4 章停稳后核对，未解决则留在原项目。等待关键事务、文件发布和读取关闭，未到安全点不得中断。
- **外部未决与本地收尾。** 工作台分别显示发送证据、执行结果和费用。可能已发但无可靠结果时，B 持久化项目、原意图、快照、任务、尝试及调用依据，保护完整图片、候选和正式稿。`status` 读取成功可返回 UNCERTAIN。依据不足不判失败、取消或零费用。B 按目标、输入与原请求识别未决意图，换任务或操作号不能重发。原意图与依赖项仍待查，待执行线程和回调结束、临时占用释放、事务及文件安全收尾，独立且满足前置的任务可另经确认使用执行槽。
- **离开与重开。** `quiesce` 先暂停接单，本地未停稳、记录不可靠或用户拒绝均不交接。有未决任务时告知可能执行、计费且原结果可能无法取回，用户同意后传 detachConfirmed=true。满足本地条件即可切换或关闭，无需远端可查询。停稳确认不代表远端终态。交接失败对原会话 `resume`，成功则拒绝旧会话迟到读写。重开从原项目重建保护再接单。`reconcile(session, task, attempt)` 仅按原尝试核对。T08 使用可查模拟，展示双重差异并保留旧来源。T20 无查询端只核已有证据，缺证据继续未决。二者均不轮询或自动重发。
- **交接点。** 调用 `openExclusive`、`migrate`，由 `RecoveryCoordinator` 先核实目标事务和资源保护，再核对原操作、计划、尝试及候选。准备期间不暴露第二会话。可恢复的准备失败保留原锁和页面，重新开放原会话。准备完成后进入不可逆的释放阶段，阻止旧回调，停订阅、卸视图、释放资源、关连接，最后交还旧锁。释放状态不可信则停止新写并保留诊断与恢复依据，不能同时开放两边。关闭成功后才发 PROJECT_CLOSED，新 Context 建立后才发 PROJECT_OPENED。若 B 恢复接单失败，明确禁用相关操作并提示核对，不能把已完成的交接倒放。
- **恢复提示。** 仅对新会话查 `pending(Optional.of(session))`，逐项用 `receipt(query, key)` 查内层结果。按草稿、批次、资产、任务或候选定位。读失败、无记录或仍为 UNKNOWN 保留待查，可靠终态展示并落实到对象后才 `acknowledge(scope, key, seen)`。随后按 `DraftService.list` 提示草稿。旧回执可核实，不用旧版覆盖现有工作区。
- **关项目与退出。** `close(expected)` 复用收尾并略过目标准备。窗口关闭事件先消费，等待异步检查，不阻塞 FX。用户取消则保持窗口。安全关闭后释放无项目页、应用级订阅、平台资源和执行环境，再退出 JavaFX。`stop()` 仅作幂等清理，异常终止由下次启动核对。

### 6.2 后台作业、异步返回与事件

`LocalTaskManager` 在 app 实现 `TaskManager`。按会话保存依受理次序插入的作业，记录 UUID、脱敏 label、状态、最新 Progress、取消标志及唯一完成阶段。`submit` 先验会话和接单门，再立即返回 Job，未受理则以明确失败完成句柄。后台调用 work 并接续返回阶段，禁止占用同池线程同步等待。I/O 池负责长读与文件操作，计算池负责解码和图计算。项目库初值为两个只读连接和一个串行写入器，I/O 与计算池各两名工作者，均待测。队列有界，满时暂停批量生产，未受理的交互作业报忙并保留输入，不能让 FX 线程代执行。

**表 27　作业与反馈。JobState 只描述本地作业。**

| 当前阶段 | 触发与持久性 | 下一步 |
| --- | --- | --- |
| QUEUED | 取到执行许可或撤回尚未启动的可取消作业 | RUNNING 或 CANCELLED，撤回时 work 不执行 |
| RUNNING | `cancel(session, job)` 首次请求协作取消，工作在分批、解码、发布前检查 `cancellationRequested()` | CANCELLING。不可取消报 STATE_CONFLICT，重复申请返回现态 |
| RUNNING、CANCELLING | 本地目标完成、确认已取消或作业未达目标 | COMPLETED、CANCELLED、FAILED。先完成的事实优先，保留原始 `completion()` 结果 |
| 终态 | 迟到进度、重复取消 | 不改终态，按实际结果显示。CHECK 提示核对，UNKNOWN 标为“操作结果待核对”，不可由本地 FAILED 推断业务回滚 |

`report` 仅合并同一 job 的最近进度，结束立即交付。`jobs(query)` 可补读列表，`showJob` 用 label 作标题、stage 作说明，total 为空只显示阶段。B 的生成任务与尝试、Core 的步骤和本地作业分列。取消作业不隐式取消推理。

**图 24　app 异步视图更新。两次核验之间可能切页、换项目或变更检索条件。**

```text
FX 捕获 session、request、页实例及存活代次，登记这次请求
后台完成 → 比对已发布的不可变代次和请求标记
  已失效 → 释放本次结果附带的句柄，不接触控件
  仍有效 → Platform.runLater
    FX 复验当前会话、页存活、请求号和所需焦点
      过期 → 释放句柄，保留当前页面
      通过 → 应用只读结果，有脏稿时只显示版本差异
```

A、B 所属编辑页以停顿 800 ms 或连续编辑满 5 s 触发暂存作为试验初值，先到者触发，不以计时器触发代替持久化完成。查询初值每批 50 行，续页带原 revision，STALE_QUERY 重取首批。优先加载可见缩略图，按项目、ResourceId、目标宽高缓存，按解码后字节数淘汰，LRU 缓存试验初值 64 MiB。缓存上限与 §4.7 并发解码总额分别计量，均不能代表进程内存上限。文件头读取交 I/O 池，像素解码与缩放交计算池，FX 只更新进度与已就绪结果，禁止同步等待或在 FX 构造触发解码的图片。失效或换项目清理缓存，不能用缓存证明原件有效。图片句柄与流在后台解码结束后立即关闭，异常路径同样关闭。正式写回执即使视图已失活也保留待交付依据，不把丢弃迟到 UI 响应当作业务取消。

`SessionEventBus` 实现 `EventBus`，维护主题订阅、会话及事件 ID 去重集合。空会话订阅仅允许项目生命周期主题。正式命令提交后按原 OpKey 关联不同事件 ID，联合事务由装配方汇总并一次派发。拒绝、回滚、重放均不发成功事件。异步逐订阅交付，隔离运行时异常，只记录订阅和事件标识。订阅关闭幂等，队列中的回调也要复验。释放会话时清除其订阅与去重数据，关闭通知只交给仍有效的生命周期订阅者。

- VERSION_CREATED、CURRENT_CHANGED 触发摘要与历史重读。ASSET_STATE_CHANGED 即使没有新问题也刷新启停及选材资格。ORDER_CHANGED 刷新结构依据。
- LINKS_CHANGED、ISSUES_CHANGED 按成稿和问题定位证据，STEP_CHANGED 按步骤重读计划。TASK_CHANGED、CANDIDATE_CHANGED 交 B 重读所属任务。通知丢失或乱序时在激活时重查。不得据事件重做正式命令。

### 6.3 配置与凭据

`DesktopPlatformService` 提供 `PlatformService`，`NativeCredentialStore` 提供 `CredentialStore`。前者的 `capabilities()` 给出平台、文件定位和凭据能力，调用时复验。建议 Windows 用户目录 `%LOCALAPPDATA%/PanelWeft/`，macOS 为 `~/Library/Application Support/PanelWeft/`。工程目录复制不包含用户配置。应用设置独立于创建索引，拟用用户目录 `settings.sqlite` 的单表 `service_setting`。字段为 endpoint_id TEXT 主键、mode TEXT（REAL 或 MOCK）、address TEXT（仅 MOCK 可空）、model TEXT、enabled INTEGER（0 或 1）、revision INTEGER（非负）、binding_id TEXT（未绑定可空）。未注明者必填且无隐式默认。binding_id 是随机原生条目标识。库中无密钥、原生返回值或认证头。

1. `settings()` 按端点身份排序。`configure` 校验端点、模型和 revision，新建传 0，写时以旧修订为条件，命中后递增并返回新值。拒绝含凭据的地址，按接收端的协议、主机、有效端口和服务路径核对绑定。换端、改服务模式不得继承原钥。首版仅模拟及一个真实直返端。B 的测试结论、待发请求及预览按配置修订重新核对。
2. Windows 11 x86-64 拟接 Credential Manager，macOS Apple Silicon 拟接 Keychain Services。按端点串行改钥和借用。先在新原生条目设置并核实，再以原修订切换绑定且递增 revision，最后清理失效旧条目。已知切换失败保留原绑定并清理未绑定的新项。删除要撤销绑定、推进修订并核实原生删除，未完成不得提示成功。跨存储中断按绑定、修订和原生状态核对，不足以证明时停止借用，要求重新配置。原生操作不占用项目事务。
3. `status` 仅返回 ABSENT、PRESENT、UNREADABLE。`set` 接管 char[] 后在所有完成路径清零。`use` 仅将可清零的短时数组同步交给授权适配器，finally 覆写，禁止数组逃逸。配置变更与借用互斥，B 在发送边界复验已确认修订、接收端和请求内容，不在锁内等待远端返回。禁止跨接收端转发。模拟路径无凭据借用和网络请求。
4. 原生能力不可用、权限拒绝、密钥失效或认证失败时禁用对应真实请求，提示配置入口，保留离线与模拟。禁止明文降级。SLF4J / Logback 只允许操作、任务、尝试、版本、错误码和诊断标识等安全字段，排除原报文、完整正文、密钥与未脱敏堆栈。两平台打包后的授权、换钥、删除和重启复用由 T16 实测，真实外发须另获授权。

### 6.4 输出授权及发布

`exportDirectory(session)` 返回项目内授权导出区。外部目标须经主窗口所属的文件选择或明确授权确认，平台实现据此记录会话与实际路径。B 按页码列表选页并预览单格或上下双格，P0 导出 PNG，PDF 按 P1 另行启用。B 负责范围、样稿与覆盖的分别确认以及输出内容。平台实现持有按 stamp 索引的短期记录，含会话、规范父目录及身份、目标及所见文件身份与状态、同文件系统内独占暂存文件及其身份、发布阶段。

**表 28　逐文件发布的检查点与清理责任。**

| 步骤 | 交接与成功条件 | 失败处置 |
| --- | --- | --- |
| 预检与冻结 | B 在预览后释放预览占用，确认启动时重新 `freezeExport`，比对页序、范围、页版、用图与问题。全范围可读，未决问题另确认样稿 | 条件变化重新预览，缺图或空格整次阻止。按页及格位提示，不能用样稿绕过 |
| `inspectOutput(session, target)` | 校验规范实际路径、父目录与写权限，排除链接、受保护文件及其别名。生成单次 OutputTarget，绑定 exists、stamp、temporary | 禁止覆盖项目库、原图、候选、草稿等内部数据。用户拒绝覆盖即放弃此次授权 |
| 暂存与 `publish` | B 只写本次 temporary，全部回读后逐文件发布。平台按目录及目标串行，再验 session、stamp、文件身份和路径，要求 temporary 与 seen.temporary 相同，已有目标须明确 overwrite。无目标时仅允许不覆盖创建 | 路径或所见状态变化报 STATE_CONFLICT。无法保证安全发布则拒写。已消费 stamp 不得再次覆盖，结果未知先核对实际文件 |
| `abandon` 与 `reveal` | 明确放弃或失败时只收回本次未发布暂存，重复无副作用。定位只打开已授权位置，禁止执行项目内容 | 保留已发布文件，未核清的暂存隔离待查。定位能力不可用给出安全原因 |

发布前后分别保留目标事实和本次暂存的校验依据，避免中断后凭文件名认定成功。B 逐项区分已发布、失败和未发布，不能把部分输出报告为全批成功。所有路径关闭单图流及 ImageHandle，最后 `releaseExport(session, lease)`。执行中出现的新版不改变本次冻结结果。不同文件系统的安全替换、权限变化、目标竞态和清理须实测。

### 6.5 公共测试设施及替换路径

按契约 §11 为每个用例新建 `InMemoryContractFixture` 并 `reset()`，将同一夹具的 14 个访问器按需注入。初态只有角色林遥和一条分镜。用 `next` 逐次注入，`deliver` 以查询、草稿或操作 UUID 放行，`reopen` 只模拟换会话与恢复。断言比较 `inspect` 前后计数、具体版、原回执和 `events(session)`。B 在自己的测试装配提供 GenerationPort 与模拟供应商，真实外发另断言为零。

**表 29　PR #3 已有支撑和后续验证。**

| 已有支撑 | 可直接验证 | 必须另测的行为 |
| --- | --- | --- |
| FixtureAssets、FixtureState | 文本首存草稿身份、次序、所支持的基本引用、历史版、重放、挂起、丢回执 | 脚本选择设定或素材、分镜取材于画格等超出当前引用子集。A08、C06 和 T07 须对真实服务验证，不能从 Fake 的拒绝推导生产规则 |
| ImageServices | 小型 PNG/JPEG、独立准备、读取、缺失模拟、样例任务登记与采纳 | 真实保护、跨事务崩溃点、首次 BROKEN、新清理拒绝、过期采纳、输出发布 |
| FixtureRuntime | 同步事件、去重、订阅异常隔离、任务名及协作取消 | 真实线程竞争、FX 迟到更新、生产事件漏发后的重读，测试断言失败必须可见 |
| ViewRegistryTest、LocationTest、工作台自检 | 初始化路由、注册冲突、部分身份规则、只读页切换与释放 | 六入口、焦点、失败回退、脏页关闭、保存中继续输入与跨会话交接，须在真实 JavaFX 环境复验 |

现有 `structures`、`versions`、`dependencies`、`plans`、`credentials`、`platform` 只提供访问器。未实现的方法或故障组合必须显式报告测试配置错误。测试替身按实际联测需求补齐，在其支持范围内复用生产契约断言。test-support 仅供测试源集，不引入 JavaFX、B 或数据库依赖。后续按测试计划用真实服务与临时项目替换相同端口，重启、独占、文件系统和原生凭据分别留证。

<a id="coverage"></a>

## 7 需求追踪及设计覆盖分析

### 7.1 组长主责需求到测试

每行可由 SRS 和 PI 追至第 3 章的处理流程、§4 物理表、§5 使用界面以及[测试计划](verification-and-plan.md)中的可观察结果。用例编号表示计划覆盖，不能作为运行记录。

**表 30　主责需求反查**

| 需求 | 入口与内部实现 | 落盘或读取的关键事实 | 验证入口 |
| --- | --- | --- | --- |
| C01 | PI-06、08、09，VersionWriter | 版号、Binding、原键回执、草稿下界 | U01、K10、J04、J05、S06、J19～J20 |
| C02 | PI-04、15，AssetQueries、VersionOperations | 精确版与两组引用差异 | U02、K13、S13、J21 |
| C03 | PI-16，VersionOperations | 当前指针、来源版和提交历史 | U01、K14、S13、J19～J20 |
| C04 | PI-16、18、34，VersionOperations | 使用修订、启停与 ASSET_STATE_CHANGED | K14、S14 |
| C05 | PI-17，DependencyOperations | 原始组、有效修订与更正原因 | U03、K15、S01、J22 |
| C06 | PI-17，GraphValidator | 整批位置边的闭环证据，拒绝时原组不变 | U04、S07 |
| C07 | PI-18，TraceCursor | 前后向路径、版号与使用位置 | U05、S01、S15、J19、J21～J22 |
| C08 | PI-19，ImpactAnalyzer | 进入或退出在用、按成稿合并的原因 | U05～U07、S02、S03、J19～J21 |
| C09 | PI-19，DependencyOperations | 单一原因的修订、决定及理由 | U07、K15、S02、S03 |
| C10 | PI-20，PlanBuilder | 等待边、选定范围和前置依据 | U09、U10、K16、S07 |
| C11 | PI-12、21、25、26，VersionWriter 与 CandidateCoordinator | 手改或确认的生成依据、候选关联及回执 | J13、S02、S04、S11 |
| C12 | PI-02、21、24、26，CandidateCoordinator | 原始输入、目标差异、尝试与再确认 | U12、S08、S09、S20 |
| C13 | PI-28、30，AssetCommands | 旧页格位、局部替换和余项映射 | K19、J16、S02 |
| C14 | PI-21、34，StepTransitions | 结果版、原操作、后继与任务绑定 | U11、U12、J15、S10、S20 |
| C15（P1） | PI-18，TraceTab | 复用路径，只读展开 | U05、S01、S14 |
| C16 | PI-05、19、31，VerifyResource、VerifyContent | 失效轮次、受影响位置和复验记录 | U08、J12、S12、S14、J21～J22、J23～J24 |

### 7.2 跨模块交接与冻结项

**表 31　公共能力交接**

| 公共能力 | 主责与依赖 | 设计位置 | 联测 |
| --- | --- | --- | --- |
| PI-01、02、35 | app 协调项目，persistence 控制独占与迁移，B 停稳 | §§4.1、4.4～4.5、6.1 | K09、J01～J03、S08、S20、J22 |
| PI-03～09 | A 浏览、导入与提交，Core 核对名称、资源、用版和原操作 | §§3.1～3.2、4.5～4.7、6.2 | K02、K06、K10、J05、S06、S18、J12、J21～J24、Q08 |
| PI-10～14 | A 的整书、分镜和手修，A、B 的提交次序与恢复 | §§3.1、4.6 | K07、K11～K13、J08～J11、S15、S17、J19～J20 |
| PI-15～21 | 核心视图调用版本、依赖、计划，A、B 交接具体步骤 | §§3.1～3.3、5.5～5.9 | U01～U12、K14～K16、S01～S03、S07、S10、S13～S14、S20、J19～J22 |
| PI-22～27 | app 平台服务、B 任务核对与联合事务 | §§3.3、4.8、6.1、6.3 | K08、K17～K18、K20、J13～J15、S04、S08～S11、S16、S19、S20 |
| PI-28～31 | B 组织页面和输出，Core 固定用版，app 核准目标 | §§3.1、3.3、4.7、6.4 | K19、J16～J17、S05、S12、J12、J24 |
| PI-32～34 | 三方注册到单工作台，app 管理任务和订阅 | §§5～6 | U16、K03～K05、J18、X01、J24 |

SRS 数据 D01～D03、D06～D10、D14 的正式事实见 §4。D04 由 B 使用平台设置与凭据，D05、D15 是 B 的版式及本次输出输入，D11～D13 留在 B，联合写入只访问明确参与端口。N01～N12 逐项对应测试 Q01～Q12，T01～T20 逐项对应 S01～S20。

R1～R3 分别由分页和用途、重名与原稿冲突、持久键和交付保证。R4～R6 由草稿下界、按项导入、整批结构校验保证。R7～R9 由限定服务、联合原子性和轻量运行设施保证。契约勘误 C01～C04 对应 §4.5、§3.2、§3.1、§4.7，C05～C08 对应 §6.2、§3.1.6、§3.1.4、§6.5，C09 对应 §3.1.6 的服务层筛选调序校验。工程 I01～I04 的行为用 K01～K03 复核。

<a id="risks"></a>

## 8 技术风险、待验证参数及设计变更记录

**表 32　设计风险与验证证据**

| 风险或差异 | 本轮处理 | 取得结论的证据 |
| --- | --- | --- |
| Fake 对合法输入支持偏窄 | 现有 FixtureAssets 中脚本未接入设定、分镜素材仅接受 IMAGE。以 SRS-A08、C06/T07 为准，投产不能沿用误拒规则。后续补齐支持或对未实现情形明确报配置不支持 | U03、U04 与 S07 分别在图校验及真实服务上验证，夹具扩展后重跑 |
| 同步事务与异步文件发布 | 预先核实文件，短事务只复验和转换占用。结果不明不覆盖、不清理 | J03～J06、J09、J13～J17 记录进程前后两份清单、原键与所有者 |
| 引用汇合及热更新 | 单次保存不枚举路径，按图修订复验，列表按需加载 | Q08、Q09 记录热点输出数、证据量、重算、延迟与峰值内存 |
| 跨项目迟到、凭据及授权 | D1～D2 由 B 核实直返单图、鉴权、凭据库、请求响应与轮询要求、超时和防重计费。未指定或不符立即报告风险并评估替代，不擅自外发。原生凭据库不可用时保留离线操作，不允许明文降级 | S08、S09、S16、S20、X02 分别取模拟、授权真实及打包证据 |
| 线程数、解码限额、缓存、分页、暂存周期 | 初值及试验分档见测试计划 §7.2，单边、像素、工作区余量及总额均待实测 | 固定机器与数据逐项对比，保留配置、结果和失败样本 |

本版保持七项功能及 44 个编号，其中 39 条主干 P0、5 条 P1。A02 自动分章与 B11 的 PDF 输出为条内 P1。未调整八模块依赖和 158 个冻结声明。没有新增公共操作或要求撤回既有评审决议。今后若需要变更需求、所有权、交付平台或公共契约，记录原条目、失败样例、影响方与替代方案，提交组长确认后再修订。真实服务外发、费用额度与素材授权另行确认。
