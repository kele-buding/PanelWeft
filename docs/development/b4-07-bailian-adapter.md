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
