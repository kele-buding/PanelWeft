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
