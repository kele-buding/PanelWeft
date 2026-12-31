# B-S4-07 百炼单图适配与远程图片下载边界

2026-12-28 · 张赵翔（角色 B） · 分支 `feature/B-S4-07-bailian` · 交接基线 `feature/B-S2-01@3d70bca`

## 本轮交付

1. **`BailianImageProvider` 真实适配器**
   - 使用 DashScope 原生同步单图接口，`Endpoint.model` 只接受 `wan2.7-image`（默认）、`wan2.7-image-pro`、`qwen-image-3.0-pro`。
   - 由 `BailianModels` 的模型能力配置决定请求字段：`n=1`、可选 `size`（`宽*高`）、千问 `prompt_extend=false`/`response_format=url`、万相 `thinking_mode=false`。
   - 不发送未核实的画幅字段；不启用参考图、编辑、组图、异步任务和 OpenAI 兼容协议。
   - 通过 `CredentialGuard.use` 短借通用 API Key；只在回调内启动异步传输，不把 Key 写入任务、结果或异常。`JdkBailianTransport` 使用 JDK `HttpClient`，不自动重试、不跟随重定向。
   - HTTP 4xx 记录为失败的调用证据，5xx/异常归一为未知；2xx 但图片数量不是 1 或主动返回错误码时不自动交付。所有结果都不把远端成功当作本地候选成功。

2. **远端图片引用持久化**
   - `generation` schema 版本 2 新增 B 自有 `gen_remote_image` 表，与生成调用证据在同一事务保存 `source_url`、媒体类型、下载次数、最后错误和 `fetched_at`。
   - 发送前预登记候选，生成成功时写入受限引用；不在日志、任务消息或普通文本中暴露签名 URL。
   - `DispatchOutcome` 可同时携带原始字节或远端引用；模拟路径维持原字节路径，真实提供方返回 URL。

3. **下载与防重复生成**
   - `RemoteImageDownloadService` 只对已保存引用执行 GET；`JdkRemoteImageFetcher` 默认仅允许阿里云 HTTPS 主机、不跟随重定向，并受大小上限约束。
   - 下载失败只登记引用错误、候选保持 `EXPECTED`、attempt 进入 `FAILED_RETRYABLE`，不调用 provider、不新建任务、不改变远端成功调用。
   - 下载成功后复用 `ResponseLandingService` 的 `.part`/SHA-256/原子改名与 Core `prepare`；预算不足时可重试准备而不再次下载。
   - 本服务未接入生成确认页或工作线程；接入时只能由 B 的任务处理路径调用，不能由 UI 直接跳过调用证据发网络请求。

## 验证

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
```

`generation` 模块 48 项通过；根工程 `clean verify` 149 项通过（失败/错误/跳过为 0）。新增测试覆盖：

- `BailianImageProviderTest`：千问/万相请求结构、能力差异、2xx 正常/异常、4xx、5xx、传输异常、凭据缺失、未知模型/画幅/尺寸/主机；
- `JdkBailianTransportTest`：注入回环 HTTP 服务器，验证 POST、Bearer、Content-Type、JSON body 和响应读取；
- `JdkRemoteImageFetcherTest`：非阿里云主机拒绝、回环下载字节、404、大小上限；
- `ResponseLandingTest`：下载失败后同候选重试、预算不足复用下载字节、不重新生成；
- `PreviewSubmissionTest`：远端成功后持久化引用、候选仍 `EXPECTED`/可用数为 0、重复派发不再调用 provider；
- 既有 B-S1-01～B-S4-07 相关 generation 测试全部通过。

## 明确未完成

- 未使用真实 API Key，未向百炼发任何 HTTP 请求，未产生费用；系统中不存在真实调用证据。此前会话中粘贴的密钥按已暴露处理，应由组长轮换并只写入安全凭据存储。
- 没有真实、无内容的百炼探针；`ConnectionService` 仍要求当前 revision 的能力核验，因此适配器尚未注册到真实运行入口。不能把本文件的本地传输测试写成系统 T16 通过。
- 没有 `GenerationModule`/app 装配、B-S4-06 端点与凭据界面、B-S3-01 联合 `retain`、任务查询/候选预览和生成确认页面。
- 首版不含参考图外发；角色/场景参考图和多图参考的协议、顺序、数据授权、能力上限见 [R-B-01](generation-r-b-01.md) §7。
- 未与组长真实 `CORE-S2-01` 及 PR #13 基线联验。

## 2026-12-30 复审整改：B24-06、main 同步与 #20 集成顺序

### B24-06 重启后的失效领取接管

- `RemoteImageDownloadService` 以一个实例作为当前 runtime 的活跃下载边界，实例内维护
  `activeClaims`；同一实例仍有在途请求时，第二次 `download` 返回 `RESOURCE_BUSY` 且不发 GET。
- 新打开的 runtime 创建新服务实例后，持久化在 `gen_remote_image.fetch_claim` 的旧领取不再
  属于活跃集合。此时不是无条件清空，而是调用
  `GenerationRepository.takeOverRemoteFetch(project, candidate, oldClaim, newClaim)`：
  `WHERE fetch_claim=旧领取`、候选仍 `EXPECTED`、任务项目与当前尝试仍匹配，只允许一个并发
  入口成功换取新领取并递增 `fetch_attempt_count`；失败者返回资源忙，不调用 fetcher。
- `beginRemoteFetch` 同样增加 `task.current_attempt_no = candidate.attempt_no` 条件；
  start/takeover 事务还要求任务仍 `RUNNING`、尝试未关闭，避免旧领取重开已结束任务。
- `ResponseLandingService.land(..., expectedClaim)` 在**首次候选写入的同一事务内**、
  `beginCandidateDownload` 之前，用 `isCurrentRemoteFetchClaim` 校验当前领取。旧成功回调
  即使在新领取已建立、原引用仍在 `EXPECTED` 时到达，也只能得到 `STATE_CONFLICT`，无法把
  候选写成 `DOWNLOADING`；旧失败回调的 `markRemoteFetchFailed` 也因 `fetch_claim=旧值` 失败，
  不清新领取、不回退交付状态。
- `ResponseLandingService` 原有的无 claim `land(...)` 入口不变；下载服务走新增的 claim-aware
  重载，直接响应落地与现有 B23 测试不受影响。

新增 `ResponseLandingTest` 3 项：

- `restartTakesOverStaleClaimAndOnlyOneConcurrentRecoveryGetsTheReference`：
  旧实例提交领取并卡在 GET；新建实例后两个并发恢复只有一个成功换取新领取、只发一次新 GET，
  另一个得到 `RESOURCE_BUSY`；原引用下载成功，`gen_call` 仍为 1。
- `oldSuccessAfterTakeoverCannotWriteCandidateBeforeTheNewClaimLands`：
  接管后新 GET 尚未返回时，注入旧成功回调；候选仍 `EXPECTED`、无摘要、没有调用 Core prepare，
  新领取与 `RETRIEVING` 状态保持，随后新下载成功。
- `oldFailureAfterTakeoverCannotClearNewClaimOrDelivery`：
  接管后注入旧失败回调；新领取、下载次数、`last_fetch_error`、attempt/task 状态不变，
  随后仍可用原引用下载成功。

`ResponseLandingTest` 共 22 项；`generation` 模块 75 项通过。

### main 同步与冲突解决

- 以 `#23` 合入后的 `main@f7033843` 树、真实 merge-base `e0e5325` 做同步合并（合并提交
  `56f5b74`，同步快照提交 `6368dee`）。仅 `ResponseLandingTest.java` 冲突。
- 保留 main 新增的 5 条回归（取消任务、关闭尝试、调用模型错配、迟到异常图片数、
  另一服务不中断活跃写入）及 `WriteGate`；同时补回本分支 4 条下载回归
  （失败重试原引用、预算不足复用、并发只发一次 GET、旧失败不回退成功/关闭）与所需的
  `Rig.addRemoteReference/remote()`、`FakeFetcher/GateFetcher` 替身。
- 同步后执行根工程 `clean verify`：**612 项通过**，0 失败/错误/跳过；`generation` 75 项。

### 与 #20 的后续集成顺序

本轮未把 #20 并入 #24。建议先合入 #24，再由 #20 同步 main 并解决
`GenerationRepository.java` 冲突；解决时保留 #20 的候选登记、保留/拒绝操作，同时保留 #24
的 `gen_remote_image` 读取、领取、接管、失败/成功回写及 `fetch_claim` 条件，不删除任一侧
方法或放宽 `current_attempt_no`/`EXPECTED`/旧 claim 条件。

## 2026-12-30 二次复审整改：B24-07/B24-08/B24-09

### B24-07 落地期间重复请求不能清掉原领取

- `RemoteImageDownloadService` 的活跃标记不再按单实例保存，而是以
  `Session + candidateId` 为键共享；`download()` 读完上下文后先查活跃表，再按候选状态
  分支。落地、准备期间同 session 的重复 `download()` 直接返回 `RESOURCE_BUSY`，
  根本不进入 `recoverStored()`。
- `recoverStored()` 也先登记恢复内的活跃标记；只有 `landing.recover()` 返回 `OK` 才继续
  收尾。返回 `RESOURCE_BUSY`/`UNKNOWN`/冲突时原样返回，不清领取、不写 `fetched_at`。
- 收尾不再使用 `clearRemoteFetchClaim(session,candidateId)` 和
  `markRemoteFetched(session,candidateId,time)` 这两个无身份重载。新增按
  `fetch_claim=旧领取 AND candidate.state=预期状态` 的
  `markRemoteFetched(..., expectedState)` / `releaseRemoteFetchClaim(..., expectedState)`；
  `finishAfterLanding` 与恢复成功后的收尾都走这个条件写回。

### B24-08 收尾 Result 非 OK 必须传回

- 删除原先忽略 `saved.status()` 的 `markFetchedIfStored`。`finishRecovered` 的
  `transactions.write` 成功但 Result 为失败值时，返回该失败结果，而不是原来的落地成功；
  条件更新未命中返回 `STATE_CONFLICT`，数据库异常由 `download` 外层转为
  `PERSISTENCE_ERROR`。
- 失败后候选仍 `RETAIN_PENDING`，原领取和已取得的准备结果保留。再次 `download` 只重做
  `landing.recover()` 的本地收尾；不重新 GET、不重新 prepare、不重新推理。

### B24-09 同一 Session 的多个服务实例共享活跃领取

- 活跃领取从实例字段改为静态共享表 `Session -> candidateId -> token`。相同 Session 下
  实例 A 在途 GET/落地/准备/最终提交期间，实例 B（甚至同一服务的第二次调用）在
  `download()` 的入口即返回 `RESOURCE_BUSY`，领取不变，合计仍只有一次 GET。
- 旧 Session 失效、项目重开并绑定新 Session 后，新 Session 不在旧活跃键里；这才允许按
  `takeOverRemoteFetch` 的旧 claim 条件做并发接管，仍只有一个入口成功。
- 旧 Session 的迟到成功/失败回调仍因旧 claim 与候选状态条件失败，不可污染新领取。

新增 `ResponseLandingTest` 4 项：

- `anotherServiceInTheSameSessionCannotTakeOverAnActiveFetch`：同 Session 的第二个服务
  在 A 卡于 GET 时返回 `RESOURCE_BUSY`，GET 次数 0，原 claim/次数/时间戳不变，放行 A 后
  A `OK`、RETAIN_PENDING、prepare 1 次、`gen_call` 仍 1；
- `duplicateDownloadWhileLandingIsPausedIsBusyAndLeavesClaimUntouched`：`WriteGate`
  在落地首个事务提交后暂停，候选 DOWNLOADING 时同服务重复请求返回忙，claim 与
  `fetched_at` 不变；放行后原请求 `OK`，只发生一次 GET、一次 prepare、`gen_call` 1；
- `finishResultFailureIsPropagatedAndRetryOnlyFinishesThePreparedCandidate`：对已准备候选
  注入收尾 Result `PERSISTENCE_ERROR`，调用方收到失败且 claim/`fetched_at` 保留；解除后
  重试只补收尾成功，GET=0、prepare 仍 1、`gen_call` 仍 1；
- `finishExceptionIsPropagatedAndRetryOnlyFinishesThePreparedCandidate`：同一收尾注入数据库
  异常后失败并可重试成功，未重复下载/准备/推理。

同时把既有 3 条“重启接管”回归改为重开后的新 Session（测试支持层将新 Session 路由到同一
打开库的已绑定事务入口），以区分同 Session 活跃拒绝与新 Session 旧领取接管；旧成功/旧失败
隔离断言保留。`ResponseLandingTest` 26 项；`generation` 79 项；根 `clean verify` **616 项**
通过，0 失败/错误/跳过。上述均为本地替身/受控事务回环，未调用真实百炼、未用真实密钥。

## 2026-12-31 同步 main@44286c7（PR #20 B-S3-01）

- PR #20 合入 main 后，#24 在旧 `f7033843` 基础上变 dirty（预期的 `GenerationRepository`
  冲突）。合并提交 `6708e87` 的两个父提交为 `a7b0944` 与 `44286c7`。
- 按组长 `docs/development/b20-integration.md` 的 B20-07 迁移顺序：
  - 保留 main V2 `ALTER TABLE gen_candidate ADD COLUMN preparation_session TEXT`；
  - #24 的 `CREATE TABLE gen_remote_image(...)` 从 V2 顺延为 **V3**；
  - #24 的 `ALTER TABLE gen_remote_image ADD COLUMN fetch_claim TEXT` 从 V3 顺延为
    **V4**；
  - 没有改写任何已应用迁移语句；V1/V2 checksum 保持 main 的值。
- 冲突处理：
  - `GenerationRepository` 以 main 为底，只插入 #24 的 217 行 remote/fetch_claim 新增
    （保留 main 的候选准备/恢复/保留新方法，不恢复旧签名）；
  - `ResponseLandingTest` 用 union 合并两套纯新增测试：保留 main 的 int15 候选恢复回归，
    同时保留 #24 的下载/接管回归；`ResponseLandingTest` 共 **31 项**；
  - `GenerationSchema` 为 main V2 + #24 V3/V4；`GenerationPersistenceTest` 升级链断言
    为 `[1,2,3,4]`，坏迁移编号移到 5；
  - `GenerationMigrationTest` 更新 production 初始 4 条链与 v1 旧库升级到 4 条链的断言；
    V1/V2 checksum 不变，V3 固定
    `1367b03cba736382d2fb79bfe0e5098000e8dbf557e9959c0221318c6f659103`，
    V4 固定 `d97a56250bd0eb621062fa198590f21b720351c530fab685acc2f91f94e319e9`；
  - app 的 3 个合并冲突文件取 main（#24 相对 f703 未改 app 逻辑），只有迁移测试更新；
  - core/WriteCoordinator、CandidateTransactions 及 #20 的 app 装配保持 main 版本。
- 本地 `clean verify` 通过：**677 项**，失败/错误/跳过 0；generation 100 项、app 231 项。
  未调用真实百炼、真实密钥或付费 API。
