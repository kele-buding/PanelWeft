# PanelWeft 工程初始化与并行开发

工程从 PR #2 的 `5226065` 建立。当前按[首版开发计划](development-acceptance-plan.md)与[公共接口契约 v1.1](../design/public-interface-contract-v1.0.md)执行。启动和窗口行为见 [UI-01 工作台与项目生命周期](ui-01-workspace-lifecycle.md)，早期 SQLite 接入见 [D1～D2 接入与验证](d1-d2-core.md)。第 3～6 节保留初始化阶段的夹具用法和验证记录。

## 1. 首次运行

将 IDE 的项目 SDK、Maven 运行 JDK 和终端 `JAVA_HOME` 指向 JDK 21。直接导入根 `pom.xml`。Wrapper 固定 Maven 3.9.11，首次构建需联网下载依赖。无需另装 JavaFX SDK、配置 API Key 或启动数据库。

**macOS / Linux**　在仓库根目录执行。macOS 有多套 JDK 时，先用 `export JAVA_HOME="$(/usr/libexec/java_home -v 21)"` 和 `export PATH="$JAVA_HOME/bin:$PATH"` 选择 21。

```sh
./mvnw --version
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar
```

**Windows PowerShell**　确认 `java -version` 与 Wrapper 输出均为 21。

```powershell
.\mvnw.cmd --version
.\mvnw.cmd -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app\target\panelweft.jar --smoke
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app\target\panelweft.jar
```

`verify` 可在无桌面环境运行。两条启动命令需要图形环境。第一条启动命令完成 JavaFX 工作台自检后退出。最后一条保持窗口打开。构建后请保留 `app/target/lib/` 与入口 JAR 的相对位置，原生库须在目标平台重新解析。应用保持非 JPMS，推荐命令将 JavaFX 作为命名模块加载，避免直接使用 classpath 启动时的警告。应用入口为 `org.panelweft.app.Main`。[UI-01](ui-01-workspace-lifecycle.md) 已在 macOS arm64 以 jpackage 临时 app-image 验证启动，正式安装包仍待交付。

启动参数须同时加载 `javafx.controls` 和 `org.slf4j`。SQLite JDBC 由 Java 服务发现机制加载为命名模块，缺少日志模块时可能显示窗口却无法建库。`--smoke` 使用独立临时目录，检查欢迎窗口、建库和打开、概览与影响清单的标签复用、设置切换、关闭释放和返回欢迎窗口，不读取个人项目索引。

### 手动体验 UI-01

- 默认进入独立欢迎窗口。点「体验示例项目」，确认默认位置或另选父目录后点「创建并打开」，每次在新子目录创建一份可编辑的《潮汐邮局》。正式入口与测试共享 [SampleProject](../../app/src/main/java/org/panelweft/app/SampleProject.java) 的原创数据生成逻辑。样例不依赖测试类、网络或模型凭据。
- 点「新建项目」后输入名称、选择父目录，按需修改最终目录和简介。点「创建并打开」后由应用先调用创建服务，确认结果再打开。结果未知时按原键核对。已有目录必须为空。也可从最近列表或「打开项目」选择已有项目。
- 用「文件」菜单再打开不同项目，检查标题、标签、任务与资源树各自独立。重复打开同一目录和身份应激活已有窗口。项目被其他进程占用时先在原实例关闭。关闭最后一个项目回到欢迎窗口，退出可用「文件 → 退出 PanelWeft」。
- 「应用设置」可切换主题、紧凑导航和减少动效，分别控制启动时打开最近项目与重开时恢复工作区。窗口和偏好保存在本机，项目目录可独立移交。验收时请区分默认首次打开和启用恢复后的重开。

[Desktop](../../app/src/main/java/org/panelweft/app/Desktop.java) 为每个项目建立独立运行时。每个工作台显式注册导航、工具面板和标签提供者，同一 `View` 只注册一次。异步结果送回 FX 线程时核对会话、请求和标签是否仍然有效。A、B 的后续接入见[三方接入和联合验收条件](module-integration-status.md)。

## 2. 模块和边界

| Maven 模块 | 主责 | 当前可用内容 | 主代码直接依赖的本项目模块 |
| --- | --- | --- | --- |
| core-api | 组长 | org.panelweft.api，领域类型、业务接口、平台端口 | 无，仅 JDK |
| persistence | 组长 | org.panelweft.persistence，SQLite 项目独占、迁移和事务 | 无 |
| core | 组长 | org.panelweft.core，文本资产、版本、操作回执及联合事务参与端口 | core-api、persistence |
| ui-common | 组长 | org.panelweft.ui，定位、异步结果、回执交付、生命周期契约、主题、缩略图与动效 | core-api |
| asset-editor | A | org.panelweft.editor 主源集与编辑端测试示例 | core-api、ui-common |
| generation | B | org.panelweft.generation.api 和 .spi，生成及候选参与端口 | core-api、ui-common、persistence |
| app | 组长 | org.panelweft.app，欢迎窗口、项目生命周期、概览、工作区恢复、作业、事件及手动装配 | 上述六个模块 |
| test-support | 组长 | org.panelweft.testing，共享内存夹具及故障控制 | core-api |

A、B、Core、app 用 test 作用域取得 test-support，生产入口不加载测试夹具。A 无独立持久化需求。B 仅可经 persistence 操作本模块自有数据。业务实现按需注入公共接口，不把夹具或完整服务列表作为业务依赖。

[契约同步测试](../../app/src/test/java/org/panelweft/verification/FrozenContractTest.java)逐项比对 24 个 Java 块、包名、文件名、record 组件、接口签名与枚举。总计 158 个冻结公开类型，其中 94 个 record、31 个枚举和 33 个接口。源码中的构造检查、日志脱敏和测试实现不增加冻结声明。接口改变须由组长确认，同时更新契约、调用方和回归样例。

## 3. A、B 独立开发

从已评审的初始化基线创建自己的功能分支。若已有详细设计分支，先保留并提交本人工作，再按团队流程合入基线。两人分别在本模块的 `src/main/java` 编写实现，`src/test/java` 放测试。首次运行各自的下列命令，`-am` 一并构建上游模块，Windows 将 `./mvnw` 替换为 `.\mvnw.cmd`。

```sh
./mvnw -pl asset-editor -am test
./mvnw -pl generation -am test
./mvnw -pl test-support -am test
```

**A 从编辑器测试开始。** [EditorContractTest](../../asset-editor/src/test/java/org/panelweft/editor/EditorContractTest.java) 演示以 DraftMark 暂存新角色、正式保存，并按 Binding 查回精确版本。测试装配只把所需服务传给编辑器。

```java
ContractFixture fixture = new InMemoryContractFixture();
Session session = fixture.reset();
var editor = new Editor(fixture.drafts(), fixture.commands(), fixture.queries());
```

这里的 `Editor` 是该测试内的示例消费者。首存前保留 DraftId 与编辑次序，真正重新确认时才更换 OperationId。丢失响应后按 [CoreContractTest](../../core/src/test/java/org/panelweft/core/CoreContractTest.java) 用新会话发现 pending，查原 receipt，处理终态后 acknowledge。

**B 从正式分镜和本地候选开始。** [GenerationContractTest](../../generation/src/test/java/org/panelweft/generation/GenerationContractTest.java) 演示取得具体分镜版，准备临时 PNG，将资源身份与本次准备凭据一起交给 retain。以下片段在已 reset 的同一夹具中使用。

```java
var query = new Query(session, UUID.randomUUID());
var shots = fixture.queries().search(new Window(query, 0, 10, null),
        new Filter(Kind.SHOT, null, Purpose.MANAGE, false));
ResourceService resources = fixture.resources();
CandidateService candidates = fixture.candidates();
```

单元测试可等待完成阶段，FX 线程不可阻塞等待。B 自行提供 GenerationPort 和模拟供应商。准备、候选登记和采纳分别处理，不以资源身份代替准备凭据，采纳不替换页面。样例不外发任何内容。

## 4. 版本选择

补丁版本固定在父 POM。Wrapper 使用 Apache 官方 only-script 3.3.4，保存分发包 SHA-256 校验值。下表的许可证标识来自依赖 POM 或随包许可文件，正式打包时还要一并核对传递依赖及许可文件。

| 组件 | 版本 | 选择和验证依据 |
| --- | --- | --- |
| JDK / JavaFX | Java 21 / 21.0.13 | 编译 release 21，Java HttpClient 由 JDK 提供。JavaFX Controls 使用同一主版本的原生构件，GPLv2 + Classpath Exception |
| Xerial SQLite JDBC | 3.54.1.0 | Apache-2.0。JDBC 内存连接和临时表回滚用例验证驱动及原生库加载 |
| Jackson Databind | 2.21.10 | Apache-2.0。使用 Jackson 2 的包名，回读包含强类型 ID 的 TaskView |
| Apache PDFBox | 3.0.8 | Apache-2.0。用 3.x Loader 在内存回读一页空白文档，漫画导出另行验收 |
| SLF4J / Logback | 2.0.18 / 1.5.34 | SLF4J 为 MIT，Logback 为 EPL-2.0 或 LGPL-2.1。app 运行时提供实现，仅控制台输出，禁止写入正文、密钥、请求和原报文 |
| JUnit Jupiter | 5.11.4 | EPL-2.0。测试作用域，Surefire 3.5.3 运行，无需外部 AI 服务 |

## 5. 测试替身的可用范围

每个测试新建 `InMemoryContractFixture` 后调用 `reset()`。初态取《末班车的徽记》的一个子集，包含角色林遥和一条分镜，各有首版。14 个访问器返回同组稳定的生产接口实例。夹具由单个测试线程驱动，事件同步交付，挂起通过明确的控制点完成。不同夹具之间没有共享项目。

| 入口 | 可测路径 | 限制 |
| --- | --- | --- |
| projects | recent、current、会话内 pending 和 acknowledge | 用 reopen 模拟重启。无真实开关项目、创建及无会话索引 |
| queries | search、summary、detail、versions，含分页过期和历史编号 | 初态资产均启用，无完整用途权限、历史在用图或导出冻结 |
| commands、drafts | 角色、场景、道具、脚本、已有分镜文本保存，草稿身份与次序、基本引用、重名、版本冲突、回执重放，文本 AssetEdit 的暂存、恢复及放弃 | 不支持原文章节组合与出处核实、结构变更、手修、排版及换图 |
| resources、commands.importImage | 真实 PNG/JPEG 解码，SHA-256 复用，独立准备与释放，图片逐项登记，原图和预览读取，模拟缺失与恢复 | 使用小型临时文件，不测试目录越界、缩略图、导出占用、物理回收或首次登记 BROKEN |
| candidates | 同一模拟任务第 1 次尝试的第 1、2 张候选，登记、采纳为新画格与原键核对 | 仅支持原分镜未变化的样例。无真实供应商、重绘、过期确认或清理 |
| events、tasks | 订阅、关闭、按事件 ID 去重、按会话隔离、订阅者异常隔离、作业名与进度、协作取消 | 无真实线程池、网络时序和远程取消保证 |

编辑器调用 `commands().save` 须传 `Write.submitted`，首次次序可为 0，无需先暂存。原键同请求重放原回执。图片导入、候选登记与采纳不要求草稿标记。设定可引用可读图片，已有分镜可引用至多一个脚本版，以及角色、场景、道具和图片素材。按准确的资产和版本核对用途，保留合法历史版。夹具不执行完整图检查、环路检测或影响分析。

订阅者抛出 `RuntimeException` 时，夹具仅记录订阅与事件的 UUID，继续投递。测试断言失败会在该事件投递结束后重新抛出。

`structures`、`versions`、`dependencies`、`plans`、`credentials`、`platform` 六个访问器可注入，但尚未实现相应服务方法。未支持的入口、参数场景或故障组合显式抛出 `UnsupportedOperationException`。版本列表使用 `queries().versions(...)`。测试中可从具体夹具的 `candidateView(id)` 获取已接收的样例候选，再将 CandidateView 传给采纳用例，生产代码不依赖此辅助方法。

**故障控制。** 用 `fixture.next("AssetCommandService.save", Injection.LOST_REPLY)` 预置一次故障。用 `inspect(project)` 对照版本、候选、回执和占用计数，用 `events(session)` 检查通知。构造器可接入 B 侧模拟供应商的只读计数函数，无参时模拟调用数为零。

| 方法名 | 支持的 Injection |
| --- | --- |
| AssetQueryService.search | EMPTY、READ_FAILURE、HOLD |
| DraftService.put | HOLD |
| AssetCommandService.receipt | NO_RECORD、READ_FAILURE |
| AssetCommandService.save、AssetCommandService.importImage、CandidateService.retain | ROLLBACK、LOST_REPLY、HOLD、CRASH_BEFORE_COMMIT |
| CandidateService.adopt | ROLLBACK、LOST_REPLY、HOLD、FAIL_B_LINK、FAIL_CORE_COMMIT |
| ProjectService.open | UNTRUSTED，下一次由夹具 reopen 消费 |
| ResourceService.acquire | MISSING_FILE、RESTORED_FILE |

`HOLD` 可分别挂起查询结果、草稿写入和正式提交后的通知。通过 `deliver` 传入 Query.request、DraftId.value 或 OperationId.value 释放。重名和旧版冲突直接准备同名稿或先提交另一个版本。查不到回执只得到 UNKNOWN。模拟故障只能验证调用方分支，不能证明数据库提交、进程重启或文件恢复的正确性。

## 6. 初始化阶段验证和评审范围（历史）

本地使用 macOS arm64、Microsoft OpenJDK 21.0.12.1 和 Wrapper Maven 3.9.11。首次下载时 Central 直连握手失败，改用临时 Maven 镜像设置及 `MVNW_REPOURL` 获取依赖，校验 Maven 分发包后运行。仓库保留 Central 标准地址，未写入本机镜像配置。

| 验证项 | 本地结果 |
| --- | --- |
| 根目录 `./mvnw clean verify` | 八模块全部通过，原有 35 项及 I01～I04 新增 15 项共 50 项测试，失败、错误和跳过均为 0 |
| 分模块测试数 | core-api 12、persistence 1、core 1、ui-common 1、asset-editor 1、generation 3、app 6、test-support 25 |
| 编译边界与生产依赖 | 158 项声明逐一比对通过。Maven 运行依赖树无环，A/B 互不依赖且不依赖 core，jdeps 核实 core-api 只依赖 java.base。app 运行目录无测试构件 |
| JavaFX 实机自检 | 窗口显示、导航与面板注册、标签切换与复用、退出释放通过。直接用 classpath 启动有 JavaFX 配置警告，第 1 节推荐命令实测无警告 |
| 远程和发布验收 | 本机未验证 Windows、Linux、GitLab 实际同步或 jpackage 分发。云端结果以对应提交的 Actions 记录为准，分级验证与补验见[第 7 节](#ci) |
| 真实业务验收 | 未执行完整业务回归、性能、并发、真实项目事务、文件保护、跨进程恢复、凭据或外部推理测试。没有发送 AI 请求 |

PR 评审重点为模块边界、生产包隔离、冻结签名、Fake 的失败行为，以及工作台的显式注册。保留原 GitLab 通知与同步工作流。每次提交前先跑本模块测试，推送前在根目录执行完整验证，单模块运行不能替代 app 中的跨模块检查。

**后续交接。** 组长先建立独占项目会话、迁移与串行写入器，完成一次正式保存、原键回执和可信的重启核对。随后接入真实资源保护、依赖与更新计划，以及联合事务。A、B 可先用上述接口独立开展编辑和候选处理。未覆盖的 Fake 优先按实际联测需要补齐，按[契约 §11](../design/public-interface-contract-v1.0.md#11-测试替身与验收)另行验收完整 T02、T08、T11、T17 等场景。

<a id="ci"></a>

## 7. 三级验证和 macOS 补验

| 级别 | 操作 | 验证范围 |
| --- | --- | --- |
| 一级 · 本地 | 开发者提交前按第 3 节自测所改模块，推送评审前按第 1 节执行根构建 | 用 `-pl` 选择模块、`-am` 带上上游模块，再用根构建覆盖跨模块检查 |
| 二级 · 自动 | 创建或更新 PR、推送至 `main` | Ubuntu、Windows 双平台完整工程验证 |
| 三级 · 手动 | D4、D7、D10 由组长在 Actions → [PanelWeft build](https://github.com/kele-buding/PanelWeft/actions/workflows/build.yml) → Run workflow 选择候选分支并运行 | `workflow_dispatch` 在 Ubuntu、Windows、macOS ARM64（`macos-latest`）验证同一提交。核对运行页的完整 SHA，保存运行链接及各平台结果 |

自动与手动运行共用[构建步骤](../../.github/workflows/build.yml)。各平台使用 Temurin 21、Maven 缓存和 Wrapper 执行 `clean verify`，包括 `FrozenContractTest`、`ModuleBoundaryTest`。随后检查应用 JAR、运行依赖隔离及 core-api 仅依赖 `java.base`。Ubuntu 还通过 Xvfb 执行 JavaFX `--smoke`。各平台独立报告结果。

### 托管 macOS 容量不足时

只有当任务注释指明容量不足、Runner 未接单且没有执行步骤时，组长才可用本地 Apple Silicon 补验。保留原运行链接、取消状态和注释。已开始执行的构建或测试失败必须排查，不能用本机结果冲抵。

在干净的检出目录中按第 1 节选择 ARM64 JDK 21。从手动运行页复制候选提交的完整 SHA，在同一终端设置 `EXPECTED_SHA=候选提交的完整SHA`（替换等号右侧）。从根目录执行下列检查，提交号、工作区或架构不符时停止。

```sh
(
  set -eu
  actual_sha=$(git rev-parse HEAD)
  echo "$actual_sha"
  test "$actual_sha" = "${EXPECTED_SHA:?请设置手动运行的完整 SHA}"
  test -z "$(git status --porcelain)"
  sw_vers
  uname -m
  test "$(uname -m)" = arm64
  versions=$(./mvnw --version)
  echo "$versions"
  echo "$versions" | grep -Eq '^Java version: 21[.,]'
  echo "$versions" | grep -Eq 'arch: "(aarch64|arm64)"'
  ./mvnw -B -ntp clean verify
  test -f app/target/panelweft.jar
  test -d app/target/lib
  if ls app/target/lib | grep -E 'test-support|junit|surefire'; then exit 1; fi
  test "$(jdeps --print-module-deps core-api/target/core-api-*.jar)" = java.base
)
```

> 补验记录　节点与日期 ____　组长 ____　完整 SHA ____　Actions 链接与容量注释 ____　云端 Ubuntu / Windows ____　云端 macOS 取消　设备、架构、系统、JDK、Maven ____　实际命令与退出码 ____　测试数、失败、错误、跳过及依赖检查 ____　本地 macOS 结论与日志 ____

Ubuntu、Windows 云端验证和本地补验通过时，按[任务书 §12](development-acceptance-plan.md#pr)分别登记。云端 macOS 仍记为取消。D11 还须在 Windows 11 x86-64、macOS Apple Silicon 实机上分别打包、启动并完成项目双向移交。
