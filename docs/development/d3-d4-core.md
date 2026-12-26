# D3～D4 组长核心开发记录

2026-12-26 · [任务书 §6](development-acceptance-plan.md#s2) · [公共接口](../design/public-interface-contract-v1.0.md) · [核心设计](../detailed-design/core/detailed-design.md) · [验证计划](../detailed-design/core/verification-and-plan.md)

本轮提交组长独立实现和自测证据。A、B 真实消费、D4 三方交接、正式发布及 D11 实机签收仍分开记录。保留所有任务书复选框和冻结声明。PR #12 上的前置修复 `f479f70` 已将未登记拒绝与持久终态分开处理。直接返回的失败必须匹配原键查询的完整 Problem，诊断号也必须一致。核对读取失败只重试交付。未知结果只查原键，不能擅换新号。

## 范围和入口

| 任务及需求 | 接口 | 实现和验证入口 |
| --- | --- | --- |
| CORE-S2-01 · A05、A09、C11、N09 | PI-05、07、12、33 | ResourceOperations、ResourceFiles、ResourceLedger、DecodeBudget、NativeCredentialStore。见[资源与平台](d3-images.md) |
| CORE-S2-02 · A02、A03、A07、A11、C01 | PI-10、11、13、14 | DraftOperations、DraftStore、DraftHandoff、StructureOperations、NovelWriter、ShotWriter。见[可运行接入示例](d3-structures.md) |
| CORE-S2-03 · C05～C09、C16 | PI-17～19 | DependencyOperations、GraphProjection、ImpactAnalyzer、TraceCursor、IssueRepository、TraceTab、ImpactTab、CorrectionPane。见[算法、断点和规模测试](d4-dependency.md) |
| CORE-S2-04 · C13、B09～B11 | PI-28～31、35 | PageOperations、VersionWriter、OutputPlatform、OutputFiles、OutputLock、ProjectRuntime。见 [PageOutputTest](../../app/src/test/java/org/panelweft/app/PageOutputTest.java) |

四项共用 WriteCoordinator 的先登记、再准备、最后短事务提交。按不可变原输入的摘要重放，未决、失败和确认均可核对。提交前比较图与数据修订，提交后广播。ProjectRuntime 在交接时检测正式写、暂存、输出及工作台状态。会话失效后拒绝旧命令。手工恢复仅对本地数据库中有充分回滚证据的动作下结论。

## 增量数据与恢复

- 保留 Core 1～3 及其迁移内容。4 登记原件、准备、批次及占用。原图在受管文件系统，SQLite 仅绑定身份。磁盘发布在业务提交之前，登记中断可能遗留孤立文件，禁止自动清除。无跨请求图片缓存。
- 5 增加暂存、原文、组合成员和项目顺序。草稿写入、放弃和正式交接共享次序下界。整书和分镜组只在整批成功时提交。源文不随校订覆盖，旧书版读取原来的章版。保存第 8 次时，第 9 次的正文、嵌套身份与资源保护按基准和回执交接。
- 6 补充引用出处、更正历史、可读状态和逐因记录，按实际版本和位置双向追踪。拟生效图先整体检查循环，按在用差集反向传播。每个原因保存全部相关位置边，按需分批展开路径，区分停用、变更、断点和已保留决定。旧项目已有关系在独占恢复时建立问题。7 补待交付定位和绑定反查索引。
- LegacyUpgradeTest 从第 3 版真实临时库升级并再开，比较旧版正文、回执、待交付键和版本数。ProjectRuntimeTest 另测模拟 B 迁移错误与重试。升级前应保留静止副本，旧程序不能写回新版库。未对用户项目执行迁移。

## 页面与受控输出

新页按读取的页序修订追加，与首版、各格 PANEL 及回执同事务。普通保存禁止替换原格内容。双格变单格须明确保留原位置。换图按所见原版、唯一位置和原始格图核对，只改选定位置。映射其他复核决定时复查原原因修订和剩余位置，无法唯一对应即整单回滚。纯调序不产生页面版本。

freezeExport 在一致视图中按原页码取连续非空范围、页序修订、页面版本、版式、每格实际画格版、原件及未决问题。按原件去重，复验修订后整组占用，再逐件预检。失败报告页码和位置并释放，成功返回不可变快照。B 比对预览与启动两次冻结，另行确认样稿与覆盖，逐图关闭句柄，最后 releaseExport。发布端只消费本次授权的暂存文件并复核目标状态。工作台在暂存未交还时拒绝离开。部分成功由 B 逐文件记录。PNG 渲染、成品回读、最终导出界面和任务取消由 B 提供。

并发与关闭复查发现两处边界，已用实际工作台运行时复验。两个实例同时覆盖各自检查过的同一文件时，发布期间用同目录排他标记串行化，后到者必须重查目标。旧项目 SQLite 检查点被外部读者阻塞时，原会话仍须可用，因此仅在关闭成功后撤销图像流及占用，重开时核销旧会话记录。详见[文件保护和恢复限制](d3-images.md#输出和凭据)。

## 工作台与复验

打开项目后选择「影响」，从左侧按名称追溯或双击清单行。切换上游与下游，选择一条路径定位端点。按版本查看影响、历史原因和位置。按类型筛选停用项后重新核实。普通变更选择一条原因和决定，填写理由，点「确认本项」。更正只用于误记，页格实际换图走独立命令。原编辑标签仍保留。项目页支持按未交付项、草稿的先后次序恢复。A、B 编辑器未注册时提示不可用。

![实际输入、历史用版与当前版](d3-d4/trace.png)

![汇合路径与逐项处理](d3-d4/impact.png)

使用 JDK 21，在仓库根目录执行。Windows 使用 Maven Wrapper 的 cmd 入口，类路径分隔符换为分号。无图形服务的 Linux 给两条 JavaFX 命令加 xvfb-run -a。

```sh
./mvnw -B -ntp clean verify
jdeps --print-module-deps core-api/target/core-api-*.jar
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' org.panelweft.app.EvidenceProbe /tmp/panelweft-evidence
```

本机 macOS 27.2.1 arm64、Microsoft JDK 21.0.12、Maven Wrapper 3.9.11。2026-12-26 P0 首轮干净构建 154 项通过，追加并发发布和关闭失败回归后从独立源码副本复跑 161 项通过，失败、错误、跳过均 0。沙箱内 AWT 初始化曾中止，Maven 复验进程使用 JAVA_TOOL_OPTIONS=-Djava.awt.headless=true，依赖缓存齐全后离线运行。桌面验证在正常显示会话单独执行。core-api 仅依赖 java.base，运行时未带测试 JAR。真实窗口通过创建、打开、标签复用、双路径、单项复核、确认交付和关闭回收。首次 UI 探针抓取了下拉框的内部列表，改为按路径控件标识断言两条路径后复验通过。

同轮确定性样本单次观察，非正式性能门禁。1,000 资产、5,000 位置，批量保存 182.830 ms，角色变更影响 999 个成稿 94.946 ms，使用查询 22.771 ms，首批追溯 21.456 ms，首批影响 5.098 ms，路径 17.035 ms。50 张小图 348.27 ms，峰值逻辑预留 8,401,578 B。随机对照、长链和故障注入的详细口径见专项记录。

## 交互缺陷复验

在 1e03cf2 的真实窗口，发出第 2 页请求后立即选择其他原因，49 项仅显示 40 项且无法再加载。清单、路径、成稿详情与各自的名称查询现分开核对，过期页重查，失败可重试。更正提交从受理到交付共用一处状态，核对原键和重试确认不会再次提交。重开草稿菜单也会隔离旧结果。

JDK 21 重新执行上述全量构建，共 167 项通过，新增 EvidencePagesTest 和 CorrectionFlowTest 各 3 项。按上述 EvidenceProbe 的类路径运行 `org.panelweft.app.InteractionProbe`，窗口实测完整加载 49 项、保留所选问题和路径，从 45 版中选回原始 V1。另用真实临时库验证清单和 42 条路径并发分页、失败交付重试以及使用历史版本提交更正。

## 待联调与下一阶段

- A 接入草稿、整书、导入与手修，复演编辑交错、迟到及重开。B 交付真实迁移和候选占用后联测冻结、覆盖、取消、样稿、逐页 PNG 和两端独立查看。原创[潮汐邮局夹具](d3-structures.md#生成原创演示项目)只在测试入口显式创建。
- 当前更正面板可移除误记、按名筛选后补录常用引用，选材与版本按每批 40 项加载，可继续检索较早版本。含章出处的复杂补录仍须由接入端提供整套书版及章位置。断点、超大图、系统凭据真实授权、长时间 FX 响应、断电与两个平台的文件竞争仍需专项验收。没有读取真实密钥或发起 AI 请求。
- D5～D6 可继续做增量计划、候选联合提交和真实编辑器接线。优先验证三方闭环与资源交接，再评估大项目中图投影、原因证据量和冲突重算开销。C15 单独评审，未改变 P0 验收门槛。
