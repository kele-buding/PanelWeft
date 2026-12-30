# D5～D6 模块 A 实现与自测记录

2026-12-29 · 杨允喆（yyz666-cpu）· 分支 `feature/module-aa`（基于 main `0d520b8`）· 范围：角色 A 的 D5（A-S3-01～A-S3-03）与 D6（A-S3-04～A-S3-06）。未修改其他角色代码，未提交，等待审核后手动提交。

## 任务与实现对应

| 任务 | 本地实现 | 主要自动化断言 |
| --- | --- | --- |
| A-S3-01 核对章版并整书提交 | 在既有 `NovelEditorController` 上补齐 M/B/C 对照与选择：`compareChapter`、`keepCombinationVersion`（保留组合版 M）、`adoptCurrentVersion`（采用章当前版 C，B=C 复用 C）、`rebaseAndSave`（明确重定 B=C 后保留本地修改另存）；`NovelEditorPane` 冲突区新增「保留组合版 M」「采用章当前版 C」；`StructureFlowDouble` 支持独立切换书/章当前指针且不增版 | `NovelEditorControllerTest` 新增 4 项：切回旧书仅调序只增书版且章当前仍为 C、历史整书只读须先对照/切换、冲突可选保留 M 或采用 C 且不静默跟随、改章+增末章+确认移除+重定 B=C 一次提交与漏确认/中断回滚（T25/T44/T45） |
| A-S3-02 编写脚本并锁定出处 | 新增 `ScriptEditorController`、`ScriptEditorPane`、`ScriptEditState`、`SourceSelection`、`LinkSlot`：名称/剧情/动作/对白、整部原文或指定书版章节来源（按 `chapters(novelRef)` 核对章存在与 0 起章序，无效章节本地阻止并保留原来源/输入）、引用按表 F05-2 经 `detail(ref)` 校验用途与目标类型（角色/场景/道具具体版，MATERIAL 仅 IMAGE/FRAME 且需可读）、草稿/恢复、CHECK/UNKNOWN/版本冲突重定基准、环错误保留输入；`EditTab` 打开 SCRIPT 资产与新建脚本草稿，`LibraryTab`/工具面板接入入口 | `ScriptEditorControllerTest` 8 项：精确章节来源及原文升版不跟随、无效章节保留来源、空名称/三项全空本地零写、引用用途/类型与 MATERIAL 正反例、重名确认与版本冲突重定、成环展示 `cycle` 保留输入并允许无返回路径借鉴、草稿恢复零正式版、保存失败与丢应答原键核对（T26） |
| A-S3-03 首存并交接分镜 | 新增 `ShotEditorController`、`ShotEditorPane`、`ShotEditState`、`ShotRow`、`ShotOrderPlanner`、`ShotFilterMatcher`：读取项目唯一 `SHOTS` 全序，新建分镜进入全局编排，名称/描述/动作/对白可空（全空显示待补充仍可保存），脚本关联可选且按 `detail` 校验 SCRIPT 具体版，引用按 F05-2 校验；`saveShots` 回执按 `Binding.local` 绑定正式身份，保存后 `Location` 指向正式资产；`LibraryTab`/工具面板新增「新建分镜」入口 | `ShotEditorControllerTest`：三格新建（含全空正文、历史脚本版、MATERIAL 合法/非法）、移动/取消/确认与正式绑定、重开编号连续；`EditorD5D6IntegrationTest` 验证 EditTab 打开与新建入口（T27） |
| A-S3-04 保存完整分镜顺序 | `ShotOrderPlanner` 只允许相邻全序移动并构造完整 `ShotOrder(revision, 全部成员, removed, filterScript=null)`；`ShotEditorController` 区分编排草稿（`ShotOrder`）与已有分镜正文草稿（独立 `AssetEdit`），`DraftSink` 路由器把 `SaveCoordinator` 的提交/改绑/终止路由到对应通道；`ShotFilterMatcher` 读取前后核对 order 修订与成员，按所选脚本确切版命中，任一详情失败整体失败不返回部分命中；筛选态拒绝移动/编辑/新增/保存，清除筛选后在全序调整；`STRUCTURE_CONFLICT` 整单不写、保留本地顺序/选中，`reloadOrderAfterConflict` 重读新修订不自动提交 | `ShotEditorControllerTest` 10 项：内容草稿与编排草稿分离、纯调序不增内容版、筛选只显示命中且零写入、全序移动提交 `filterScript=null`、结构冲突保留与重读后新键提交、同名确认、筛选读取前后修订变化/详情失败、事件作废旧匹配、双类草稿恢复与放弃、丢应答原键核对、空名称与保存失败（T27/T28/T29/T33） |
| A-S3-05 接入计划内手改 | 新增 `PlanStepHandoff` 与 `PlanMode`：打开只 `plans.get` 定位（不发 STARTED）；用户显式开始后重读计划并反馈 STARTED，OK 后再读 RUNNING 才转 ACTIVE；保存前由 `SaveCoordinator` 统一复验计划修订/步骤状态/目标/前置/受限原稿并携带 `Write.step`；未开始、失效、STARTED 在途/未知、RESTORING、受限稿件变化均阻断正式保存；确定保存失败后转 RESTORING，先核对/反馈 FAILED，再在原稿与前置有效时反馈 READY_TO_ACCEPT 并查回 AWAITING_ACCEPTANCE 回到受限 ACTIVE；反馈未知只按原 `OpKey` 用 `receipt` 核对后按原状态 `acknowledge`；显式退出清空步骤与重存授权，普通保存 `Write.step=null`；提交成功只重读 DONE，不发送 SAVED；`EditTab` 接入计划定位、横幅阻断与退出 | `PlanStepHandoffTest` 12 项：打开仅定位/显式开始/Write.step、目标不符与缺标识阻断、STARTED 读取失败与拒绝、STARTED 未知原键核对、显式退出独立保存、计划修订变化使旧确认/重定基准失效、确定失败 FAILED→READY_TO_ACCEPT 受限重存、改稿后拒绝受限重存再退出、恢复期间原稿变化不反馈 READY_TO_ACCEPT、丢保存应答原键核对、READY_TO_ACCEPT 未知恢复、无计划独立保存（T42/T43） |
| A-S3-06 接通离开与重开保护 | 新增 `LeaveCoordinator`/`LeaveConsent`：`requestLeave` 三选一（SAVE/DISCARD/CANCEL），放弃同意绑定草稿与编辑版本，新输入后旧同意被拒绝；`EditTab` 统一接入设置/原文/脚本/分镜四类编辑器、计划上下文、离开保护、事件路由与待核对恢复；事件按会话/资产过滤，脏稿只标记不覆盖；重开按草稿定位恢复或从 `pending` 原键核对 SAVE_ASSET/SAVE_NOVEL/SAVE_SHOTS；关闭释放定时器/订阅/预览，迟到结果丢弃且不触发保存 | `EditorD5D6IntegrationTest` 8 项：EditTab 打开脚本/分镜与新建入口、离开三选一及旧放弃拒绝、分镜内容草稿丢应答重开原键恢复、脚本草稿丢应答重开原键恢复、计划步骤经 EditTab 阻断→开始→保存带 step→退出独立保存、计划反馈未决禁止离开、脏稿事件不覆盖且旧会话事件丢弃、分镜筛选事件失效、关闭释放定时器（T03/T33/T37～T41） |

## 关键设计落实说明

- **计划保存统一入口**：`SaveCoordinator` 在 `submitChecked` 对应位置新增 `PlanStepHandoff.revalidate` 异步门，复验通过前不消耗 CHECK 确认、不安装重定基准、不创建新 `OperationId`；复验失败返回 `STATE_CONFLICT` 且零写入。`Write.step` 仅在有效 ACTIVE 时写入。
- **分镜双类草稿**：`SaveCoordinator` 依赖抽象为 `DraftSink`（`DraftCoordinator` 实现），`ShotEditorController` 作为路由器把顶层 `DraftMark` 分派给编排草稿或唯一内容草稿；多格正文同时修改时合并到编排草稿顶层；`onSaveOk` 先按 `Binding.local` 改绑成员/基准/结构修订并重读链接修订，再处理保存期间的新输入。
- **筛选只读**：筛选只依据已保存全序与确切脚本版；筛选不写草稿/顺序，命令层同样拒绝；事件或修订变化作废旧匹配并提示重读，用户清除筛选后在全序调整并提交完整 `ShotOrder(filterScript=null)`。
- **来源与引用精确版本**：脚本来源保存为 `Link(use=SOURCE, position="source", sourceNovel, chapterIndex)`，整书来源 `sourceNovel/chapterIndex=null`；历史版与当前版均按 `Ref` 引用，不自动跟随新版。

## 验证结果

Windows 11 x86-64、JDK 25 运行（`--release 21`）、Maven Wrapper：

```powershell
.\mvnw.cmd -o -B -ntp -pl asset-editor -am test   # asset-editor 242 项，失败/错误/跳过 0（原 200 + 新增 42）
.\mvnw.cmd -o -B -ntp verify                       # 9 个模块全部成功；asset-editor 242、app 136、core 76 等共 517 项通过
```

新增测试类：`PlanStepHandoffTest`(12)、`ScriptEditorControllerTest`(8)、`ShotEditorControllerTest`(10)、`EditorD5D6IntegrationTest`(8)；`NovelEditorControllerTest` 由 7 增至 11；新增模块替身：`PlanFlowDouble`、`PlanSaveDouble`、`ScriptSaveFlowDouble`（含 SHOT 顺序保存/查询），并扩展 `StructureFlowDouble`（独立书/章当前指针、当前版查询）。

## 未覆盖、依赖其他角色与后续范围

- **需组长装配**：正式工作台入口仍由组长负责（`PanelWeftApplication`/`EvidenceViews.install` 当前仍使用 `StartViews`，未注册 A 的 `AssetEditorModule`/`EditTab`）。本分支通过 `EditorTabProvider`/`EditTab` 直接构造验证了 A 侧行为；D6 的 `INT-S3-04` 正式工作台交接与真实项目库联调需组长接入后复验（与 D1～D2 已记录阻塞一致，非本分支改动范围）。
- **未做真实 JavaFX 实窗冒烟与真实 Core 联调**：本环境未启动图形窗口；`asset-editor` 测试按模块边界使用模块替身（`StructureFlowDouble`/`ScriptSaveFlowDouble`/`PlanFlowDouble` 等），真实 Core 的 `saveNovel`/`saveShots`/`UpdatePlanService` 事务与 `J15/J19～J22` 联调留待 D7/组长同版复验。
- **P1 未纳入 D5～D6 范围**：分镜复制与安全移除（A14）、会话撤销/重做（A13）、离线自动分章（A02-P1）未实现；`ShotOrderPlanner` 预留 `removed` 参数但本阶段恒为空，控制器不含复制/移除命令。
- **已知小限制**：计划反馈 `acknowledge` 失败时不保留本地重试键（依赖项目 `pending`/重开核对）；分镜筛选命中依据来自 Core 当前版详情，未保存的本地引用修改不参与筛选（符合设计）。脚本/分镜列表在只读历史版本下不提供保存。

## 2026-12-30 PR #25 复审：合入 main 与正式工作台联合验证

按组长 PR #25 评审（`CHANGES_REQUESTED`）处理：将最新 `origin/main`（`f703384`，PR #23 合并点）以普通 merge 合入 `feature/module-aa`，逐处解决冲突；未整体接受 ours/theirs，未改动冻结公共接口，未重构工作台架构。上文「需组长装配/未做实窗口」随 main 已接入模块 A 而解除。

### 冲突解决（与评审表 4 个文件一致）

- `EditTab.java`：保留 main 的 `onChanged`/`otherWriter`/`isReadOnly`/`ready`/`displayTitle`/`baseRef`/`draftId`/`sequence`/`leaveBlocked`/`cleanupPlaceholder`/`ownsPending`/`keepDraft`、草稿恢复与 `scanPending` 交付保护、关闭保护、事件刷新（`refreshPointer`/`refreshFromCurrent(ownedElsewhere)`/`refreshPinned`）、`execute(SAVE)` 等待 `awaitDelivery`；同时接入 #25 的 SCRIPT/SHOT 编辑器、`PlanStepHandoff`、`LeaveCoordinator` 与计划内定位。位置/标签身份沿用 main 规则（资产当前版/精确历史版/草稿定位），离开保护走 main 的保存/暂存/放弃/取消四选一，不重复确认。
- `LibraryToolPaneProvider.java`：保留 main 的「新建」「导入」菜单与「资产管理」导入入口，仅在「新建」菜单追加「新建脚本」「新建分镜」。
- `NovelEditorPane.java`：保留 main 的 `EditorLayout` 布局与导入/章节定位；保留 #25 的「保留组合版 M」「采用章当前版 C」按钮并纳入 `saveActions` 可见性绑定。
- `SaveCoordinator.java`：`close()` 同时完成 #25 的 `revalidating` 与 main 的 `deliveryWaiters`（等待者以 `SESSION_INVALID` 结束），继续清空 `verifications`；`DraftSink`/`PlanStepHandoff` 门控与 `awaitDelivery`/`pendingAcknowledgements` 共存。
- 路由：`EditorRoutes.editable` 增加 `Kind.SCRIPT`/`Kind.SHOT`，资产库/资源树可从正式工作台进入剧本与分镜编辑器；同步更新 `EditorRoutesTest`。

### 正式工作台联合验证

探针：`app/src/test/java/org/panelweft/app/EditorD5D6Probe.java`。使用真实 `Desktop`/`FxWorkbench`/`EditTab`/`LibraryTab`/编辑器与真实 SQLite 项目，仅原生文件选择框以返回路径注入（同 `EditorImportProbe`）。分两个独立 JVM 进程运行 `phase1` 与 `phase2` 验证重启。

1. 从资产库分别打开角色、场景、道具编辑器，再次打开同一资产定位到已有标签（EditTab 数不增）。
2. 通过工作台「导入原文…」导入 UTF-8 小说，定位并编辑章节标题/正文，保存后核对写回。
3. 新建剧本、填写名称/剧情/动作、保存，切走后再从资产库重新打开核对内容（复用同一标签）。
4. 新建多个分镜、填写内容、上移调序、保存，关闭后重开核对全序。
5. 为分镜选择角色（林遥）、场景（灯塔湾）与脚本（退潮前后）确切版本，保存后重开核对关联与顺序。
6. 在多个标签间切换，切回后未保存内容仍在。
7. 未保存时关闭编辑器触发离开保护：取消后内容保留；「放弃修改」丢弃；「暂存草稿」关闭并保留草稿。
8. 同时打开同一资产的当前可写版与历史只读版，不误用同一标签，历史版本只读且无保存。
9. 关闭项目并退出后，在新 JVM 进程启动正式应用，从最近项目打开同一项目，剧本/分镜内容、顺序与关联可重新打开且一致。

结果：phase1 第 1～8 项 PASS，phase2 第 9 项 PASS。截图见 `docs/development/d5-d6-a/`：`script.png`、`shot-edit.png`、`shot-refs.png`、`current-history.png`、`restart.png`。

### 构建与未覆盖

- 修订提交：本记录所在提交（merge 提交 `bfc14c0` 之后）。
- 同步的 main SHA：`f703384`（Merge pull request #23 from kele-buding/feature/B-S2-01）。
- `./mvnw -o -B -ntp clean verify`：9 个模块全部 SUCCESS；共 634 项通过（core-api 12、persistence 12、test-support 25、core 77、ui-common 11、asset-editor 251、generation 55、app 191），失败/错误/跳过 0；`app/target/panelweft.jar --smoke` 通过。
- 未覆盖/受限：原生文件选择框未做真实点击（以选择边界注入，同既有探针）；真实 Windows DPI/多屏缩放下布局未逐档截图；与 B/组长的同版三方联合联测仍由组长安排；P1 复制/安全移除、撤销重做、自动分章仍未纳入。
