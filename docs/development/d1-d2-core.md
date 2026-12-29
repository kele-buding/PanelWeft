# D1～D2 组长交付与复验记录

> 本文保留当时的项目页及切换行为。当前版本从欢迎窗口创建并直接打开，每个项目独立成窗。复验请参考 [UI-01](ui-01-workspace-lifecycle.md)。

2026-12-26 · kele-buding · [任务书 §5.1](development-acceptance-plan.md#s1) · 基线 `8be9db2`。按 12 月 25 日为 D1、26 日为 D2 记录。五项共预算 13 人时，未将预算记作实际工时。本记录覆盖组长自测，阶段签收仍需消费方复演和评审。

| 任务 | 提交 | 可复验行为 | 主要证据 |
| --- | --- | --- | --- |
| CORE-S1-05 | `c4711d8`、`f820674` | 同名作业按 UUID 取消，未知总数只报阶段，切换会话丢弃迟到结果，界面按错误码提示 | [作业](../../app/src/test/java/org/panelweft/app/LocalTaskManagerTest.java)、[请求](../../ui-common/src/test/java/org/panelweft/ui/LatestRequestTest.java)、[标签](../../app/src/test/java/org/panelweft/app/ViewRegistryTest.java) |
| CORE-S1-01 | `c4711d8` | 两个 JVM 中仅一个取得写锁。读快照、拒绝提交、异常回滚、链接越界、损坏库、备份、迁移和原会话恢复 | [SQLite 集成测试](../../persistence/src/test/java/org/panelweft/persistence/SqliteProjectStorageTest.java) |
| INT-S1-02 | `f820674` | 创建不切换，两个同名项目按身份区分，目标损坏或被占用时旧会话继续保存。模拟 B 升级失败回滚，再开两次只应用一次 | [K09、J01～03](../../app/src/test/java/org/panelweft/app/ProjectRuntimeTest.java) |
| CORE-S1-03 | `e0bd53f`、`f820674` | 首存、查询、重名确认、版本指针、恢复另存、启停、回执及提交后事件 | [K02、K10、K14、J04 等](../../core/src/test/java/org/panelweft/core/AssetOperationsTest.java)、[K03、J04～06](../../app/src/test/java/org/panelweft/app/ProjectRuntimeTest.java) |
| CORE-S1-06 | `f820674` | 外层失败与查空只核对。先应用结果，再确认交付。确认失败可重试，未决写阻止切换 | [编辑与页面接入样例](../../app/src/test/java/org/panelweft/app/ReceiptDeliveryTest.java)、[离开保护](../../app/src/test/java/org/panelweft/app/LeaveChecksTest.java) |

## 本地复验

macOS 27.2.1 arm64、Microsoft OpenJDK 21.0.12.1、Maven Wrapper 3.9.11。此次使用本机已有的 Wrapper 和依赖缓存，在终端设置 `MVNW_REPOURL=https://mirrors.huaweicloud.com/repository/maven` 并加 `-o`。全新环境按[初始化说明](project-initialization.md)在线构建。

```sh
./mvnw -o -B -ntp -pl core,app,test-support -am test
./mvnw -o -B -ntp clean verify
jdeps --print-module-deps core-api/target/core-api-*.jar
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar --smoke
```

两轮各 99 项，失败、错误、跳过均为 0。core-api 12、persistence 12、test-support 25、core 15、ui-common 2、asset-editor 1、generation 3、app 29。冻结声明 158 项、模块边界、Result 配对通过，jdeps 仅 `java.base`，运行目录无测试构件。打包入口在独立目录中通过窗口、标签、面板、SQLite 创建、打开、关闭及释放自检。

[PR #12](https://github.com/kele-buding/PanelWeft/pull/12) [首次构建](https://github.com/kele-buding/PanelWeft/actions/runs/51912539939)中 Ubuntu 通过，Windows 的第二个 JVM 将路径中的中文读成问号，在抢锁前抛出 InvalidPathException。测试进程改用 ASCII 文件 URI 传参，还原原路径后仍要求第二个 JVM 得到 RESOURCE_BUSY 对应的 BUSY。保留中文、空格与井号样本，复验见 [PR 检查记录](https://github.com/kele-buding/PanelWeft/pull/12/checks)。

### 工作台与真实存储

1. 在「项目」页为两个空目录分别创建同名项目。创建后当前项目不变，最近项目按目录和编号区分。打开其中一个，再开第二个实例尝试打开同目录，应提示占用。关闭原项目后再试可打开。
2. 本机用临时窗口驱动通过真实服务创建两个「海边来信」，在列表点「打开」，经 `AssetCommandService.save` 保存第 8 次编辑的角色「小安」，暂不确认交付。点击「核对操作」显示第 1 版，确认后未交付列表为空。后台导入作业在运行时阻止退出，结束后可以关闭项目。下图来自这次运行，未使用个人项目或外部服务。
3. 图中项目 `2fa7e6ce-cb1d-410d-82ba-30b3e34a8ba4`，动作 `SAVE_ASSET`，操作号 `8a19db37-015e-4c99-b027-31eee4715d5c`。资产 `76bc40ff-ae47-4493-8900-c5da61f45156`，版本 `6adf4a12-d60a-4420-8e3e-0263176e94f2`。测试每次生成新标识，按身份关系复核。

![同名项目、角色首存回执及后台导入进度](d1-d2-workbench.png)

| 自动化场景 | 写入前 | 提交、回滚或丢失应答后 | 重开或再次核对 |
| --- | --- | --- | --- |
| 首存并发双击、原键重放 | 0 版 | 1 版，1 个成功回执，1 次建版通知 | 两次重开均 1 版。原键取回相同 Binding，确认后 pending 清空，仍能查回执 |
| 版本行、引用行、回执或绑定写入后中断 | 记录旧指针、历史和引用数 | 事务回滚，版本、关联与成功回执增量均为 0 | 旧稿仍可读，同键保持失败 |
| 受理后终态登记也失败 | 已有同名资产 1 份 | 原键 UNKNOWN。禁止改号绕过或确认交付 | 在原锁内手动复验或独占重开，证据齐全才登记未提交，资产仍为 1 份 |
| 损坏初始化依据或草稿绑定 | 1 份可用项目副本 | 删除绑定、篡改草稿号或删除项目回执明细 | 拒绝发布会话，不推断业务失败，不补写成功 |
| 指针、另存与启停 | 当前 5 / 共 5 版 | 切到 4 / 5，另存后 6 / 6 | 停用和重新启用只改变状态，不产生第 7 版 |

## 接入和待联调项

- **A** 从 app 注入 `ProjectService`、`AssetQueryService`、`AssetCommandService`、`VersionService` 和共用作业、事件服务。异步查询每页使用独立 `LatestRequest`。普通保存按 `ReceiptDeliveryTest` 固定 Write、DraftMark、原键和输入。丢应答调用 `lookup()`，收到终态在 `deliver` 内先落实 Binding 和提示。仅确认交付失败时重复 `deliver`。已显示 CHECK 且用户明确确认后才能 `reconfirm`。真实编辑页待 A-S1-04～06 复演，D3 接草稿交错。
- **B** 在 generation 提供连续的 `Migration("generation", version, statements)`，由 app 在 Core 之后传入 `ProjectRuntime`。当前只有模拟迁移，真实 B-S1-01 增量未到。仓储只能在短事务回调中使用本模块固定语句，参数绑定，禁止把连接、游标或任意 SQL 交给界面。页面消费样例使用窄替身，D4 接真实页稿。D4 再验完整依赖影响和通知。
- **组长** 在 A、B 增量可用后，优先在同一候选上复跑创建、三类设定、重放与迁移。暂未取得 B-S1-02、B-S1-03 的 R-B-01 真实直返选型和费用证据，真实端保持阻塞。若需按计划更换协议或补回公共组件工作量，先按任务书 §11 重估。未取得实际消耗和实机预约前不作工时余量保证。

| 环境 | 本机目录与授权 | 凭据与测试条件 |
| --- | --- | --- |
| macOS Apple Silicon | `~/Library/Application Support/PanelWeft/catalog.sqlite`，项目目录由用户选择 | 已运行本机自测。系统钥匙串、授权探针与 jpackage 留待后续，未访问密钥 |
| Windows 11 x86-64 | `%LOCALAPPDATA%\PanelWeft\catalog.sqlite`，缺失时回退到用户的 `AppData\Local` | 待落实实机、凭据管理器可用性及运行包移交。托管 Windows 构建只作工程验证 |
| Linux CI | `~/.local/share/PanelWeft/catalog.sqlite`，冒烟使用独立临时目录 | 通过虚拟显示运行工作台，不需要真实服务或凭据 |

项目目录应允许独占锁、SQLite 日志及受管目录读写。当前升级备份覆盖只修改数据库的迁移。图片文件、整书、完整依赖图、候选、外发、进程断电专项和安装包不计入本次签收。
