# R-B-01 真实图像服务选型与协议核验（百炼更新）

2026-12-28 · 张赵翔（角色 B） · B-S1-02 / B-S4-07

## 1. 决定与状态

组长已初步选定**阿里云百炼（Model Studio）**作为真实图像生成服务，首版采用同步单图方案。当前决定：

| 项目 | 决定 |
| --- | --- |
| 默认模型 | `wan2.7-image` |
| 首批模型 | `wan2.7-image`、`wan2.7-image-pro`、`qwen-image-3.0-pro` |
| 适配器 | 共用一个 `BailianImageProvider`；由 `Endpoint.model` 与模型能力配置区分，不复制三个供应商实现 |
| 接口 | 百炼 DashScope 原生**同步**接口；不使用异步任务轮询、组图或 OpenAI 兼容接口 |
| 首版输入 | 仅文本提示词；角色参考图、场景参考图和多图参考暂不启用 |
| 首版输出 | 每次任务请求 1 张图（`n=1`）；`search`、组图、透明通道等能力不在首版 |
| 鉴权 | 百炼通用 API Key；沿用 `CredentialStore` / `CredentialGuard`，密钥不入仓库、日志、任务快照或异常 |
| 费用 | **未授权真实调用、未确认价格和额度**；生成成功也不能据此推算费用，缺失保持未知 |

本文件取代 2026-12-26 的 OpenAI Images API 候选登记。**当前没有真实调用证据**：账号、业务空间 ID、API Key、地域、费用上限、网络可达性和数据授权仍须组长在实际联调环境配置并确认。本仓库不含真实密钥；在会话、日志或构建输出中暴露过的密钥应作废/轮换。

## 2. 官方资料

读取日期：2026-12-28。

| 编号 | 官方页面 | 核验要点 |
| --- | --- | --- |
| S1 | [图像生成](https://help.aliyun.com/zh/model-studio/image-generation) | 千问、万相等图像模型的总入口 |
| S2 | [万相 2.7 图像生成与编辑 API](https://help.aliyun.com/zh/model-studio/wan-image-generation-and-editing-api-reference) | 页面标注最后修改 2026-11-18；同步/异步端点、`wan2.7-image`/`wan2.7-image-pro`、尺寸、参考图、24 小时图片 URL |
| S3 | [千问图像生成与编辑 API](https://help.aliyun.com/zh/model-studio/qwen-image-generation-and-editing-api-reference) | 页面标注最后修改 2026-12-27；`qwen-image-3.0-pro`、DashScope 原生与 OpenAI 兼容协议、同步 URL、Base64、参考图和 `response_format` |

以上是官方文档事实，不是服务账号实测。模型价格、速率限制、内容审核规则、地域可用性与账号准入以组长联调时的官方控制台/授权为准。

## 3. 已核实的同步协议

### 3.1 端点和鉴权

- 推荐业务空间专属域名（以北京为例）：

  ```http
  POST https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation
  Content-Type: application/json
  Authorization: Bearer <REDACTED>
  ```

- 新加坡等其他地域使用各自的业务空间域名；**模型、Endpoint URL、API Key 必须属于同一地域**，跨地域调用会失败。现有 `dashscope.aliyuncs.com` 域名仍可用，但官方建议迁移到业务空间专属域名。`{WorkspaceId}` 由组长配置，不写入本仓库。
- 鉴权使用百炼通用 API Key；真实联调使用 `CredentialGuard` 的短借回调，密钥不进入 B 的数据表、能力缓存、任务快照、日志、异常消息或导出物。
- 首版只使用 `POST` 同步生成；官方文档虽提供异步任务接口，但首版不启用，也不承诺取消或查询。

### 3.2 请求形态

三个首批模型共用 `input.messages[0].content` 的文本输入结构，`inputs`/`parameters` 具体字段由模型配置决定：

```json
{
  "model": "wan2.7-image",
  "input": {
    "messages": [{
      "role": "user",
      "content": [{"text": "<已确认的最终提示词>"}]
    }]
  },
  "parameters": {
    "n": 1,
    "size": "<模型允许的尺寸>"
  }
}
```

- `qwen-image-3.0-pro` 的 DashScope 原生尺寸格式是 `宽*高`（如 `1024*1024`），不是 OpenAI 兼容协议的 `宽x高`；官方给出的 T2I/I2I 总像素范围为 512×512 至 2048×2048，宽高比 1:8 至 8:1。
- `wan2.7-image` 支持 1K/2K，不支持 4K；`wan2.7-image-pro` 仅在“无图片输入且非组图”的纯文生图场景支持 4K，其他场景最高 2K。具体 `size` 使用文字档位还是宽高像素值，由模型配置统一生成并经过能力配置校验，不能把两个模型的尺寸写法混用。
- 千问 `response_format` 可选 `url`（默认）或 `b64_json`；`b64_json` 仅用于同步调用。万相文档的同步响应给出图片 URL。**首版统一请求 `url`**，由 B 自己的下载边界下载并保存原字节；`b64_json` 作为千问后续可选能力保留，不在首版自行切换。
- 首版只发送确认快照中的最终文本、模型和已经确认的尺寸/张数。不把 `n>1`、`enable_sequential`、编辑框、自动改写、透明通道等官方能力直接暴露为可用功能。
- 为保持已确认正文和费用可解释，首版显式发送千问 `prompt_extend=false`、万相 `thinking_mode=false`，不启用输入图片、组图或编辑；不发送独立画幅字段，要求模型尺寸时只使用明确的宽高像素值。

### 3.3 响应形态

- 两个系列的同步成功响应都从 `output.choices[].message.content[].image` 取图片引用；千问 `b64_json` 形式中是 Data URL，其余 URL 形式是临时签名 URL。
- URL 图片必须尽快下载；官方说明链接有效期为 **24 小时**。URL 不是图片原件，不能当作候选可用，也不能只存在内存。
- 响应包含 `request_id`；万相 `usage` 中有 `image_count`/`size`/token 类字段；千问不同模型系列的 `usage` 字段不同，包含图片数与输入/输出图片计量档位等。B 只记录服务实际返回的字段；没有返回的费用金额/币种保持为空，不换算、不填 0。
- 官方错误响应包含 `code`、`message` 和 `request_id`；具体 HTTP 状态、限流、内容拒绝、超时与重试分类仍需真实授权后实测，不能把未验证错误码当作稳定契约。

## 4. 三模型能力配置

`BailianImageProvider` 不按类名复制实现。它读取 `Endpoint.model` 并与 B 自有的模型能力配置匹配；未知模型、未确认能力或端点地址不合法时在出队前拒绝，绝不“先发一次看看”。

| 模型 | 首版定位 | 输出规格（官方） | 参考图（官方） | 首版启用 |
| --- | --- | --- | --- | --- |
| `wan2.7-image`（默认） | 速度优先的万相 2.7 | 1K/2K，无 4K | 内容消息支持多图；官方示例给出图像编辑/组图用法，具体最大数量仍需联调核对 | T2I，`n=1` |
| `wan2.7-image-pro` | 质量优先的万相 2.7 | 纯文生图支持 1K/2K/4K；有图或组图最高 2K | 同上；框选编辑使用 `bbox_list`，首版不启用 | T2I，`n=1` |
| `qwen-image-3.0-pro` | 千问 3.0 Pro | T2I/I2I；尺寸 512×512 至 2048×2048（文档所述总像素范围） | 3.0 系列输入消息支持 1–3 张参考图（2.1 系列为 1–10 张，但不在首批） | T2I，`n=1` |

- 万相默认 `thinking_mode` 官方默认为 true，且只在无图、非组图的单图场景生效；千问 `prompt_extend`、`prompt_extend_mode`、`enable_thinking`、`watermark` 等扩展字段的行为按官方文档支持，但首版是否发送必须由能力配置和用户确认决定，不能默认全部打开。
- 千问官方给出文生图/图生图三个接入方式（OpenAI 兼容、DashScope 同步、DashScope 异步）；首版选用 DashScope 同步原生接口，因为万相也提供该结构，便于共用一个适配器。**不混用两种协议的请求体**。
- 不把 `qwen-image-3.0`、`qwen-image-2.1-pro` 等官方存在但不在首批选择的模型加入首批 `Endpoint.model` 白名单；后续如需增加，先更新能力配置和联调证据。

## 5. 图片下载、失败边界与“不重复生成”

这是首版真实适配的关键约束：

1. 生成接口的同步响应成功只说明**远端生成了图片并返回了引用**；B 必须在 `gen_call` 记录真实响应证据和 `request_id`。下载图片是独立的本地步骤，不能反向把已成功的远端调用改成“未发送”或“失败”。
2. 真实 `BailianImageProvider` 只完成生成协议，不在适配器内把下载失败伪装成生成失败。生成成功后，B 先把受限的远程图片引用/候选身份持久化，再由下载器用 GET 取字节、核验长度和摘要、写 B 私有暂存区，再交给现有 `ResponseStore` 和 `Core ResourceService.prepare`。
3. 下载失败（超时、连接失败、URL 过期、字节不完整）只允许重试**同一已保存引用的下载**，禁止重新 POST 生成接口、禁止以新 `OperationId` 重新确认来补图。URL 过期且没有完整原件时，任务/候选明确标记为可能无法恢复，不能悄悄发新请求。
4. 若在生成成功后进程崩溃，原调用证据和受限下载引用必须已落库；重开只能核对本地证据并继续下载/准备，生成调用数保持 1。`b64_json` 是千问的后续可选协议，不改变上述边界；无论 URL 还是 b64，最终候选都必须经过 Core `prepare`。
5. **已实现的落点**：`generation` 迁移 2 新增 `gen_remote_image`（`candidate_id`、`source_url`、`media`、`fetch_attempt_count`、`last_fetch_error`、`created_at`、`fetched_at`）。生成成功时在调用证据和候选身份的同一事务写入受限引用；`RemoteImageDownloadService` 只对已保存引用执行 GET，失败只更新引用错误与 `FAILED_RETRYABLE`，不重新 POST；`JdkRemoteImageFetcher` 默认只接受阿里云 HTTPS 主机且不跟随重定向，字节下载后再交给 B-S2-01 的 `ResponseStore`/Core `prepare`。URL 不进入任务消息或日志。

## 6. 凭据、端点与本地验证

实现位置：`generation/src/main/java/org/panelweft/generation/provider/`。

- `CredentialGuard`：`status` 只转调 `CredentialStore.status`；`set` 只传临时副本，完成后清零；`remove` 成功和成功 `set` 会使该 endpoint 的旧能力结论失效；`use` 的回调结束（包括异常）后清零借出的 `char[]`。**密钥不进入 B 的任务快照、能力缓存、日志或异常消息。**
- `EndpointCapabilityCache`：按 endpoint + `ServiceSetting` 精确匹配（含 revision、enabled、address/model）；字段或修订变化均不命中；换钥/删钥成功也会失效。
- `ConnectionService.probe`：模拟端不访问真实传输/凭据；真实端先检查配置启用和凭据可用，再调用 `ProviderProbe`；失败不写能力成功结论。
- 真实百炼探针尚未实现或授权。官方图像生成接口本身会触发生成请求/费用，**不得把它当作无内容探针**；无内容检查方式待核对官方鉴权/模型清单接口并由组长批准。在探针能力未经证实前，真实端 `readyForDispatch` 仍应拒绝自动发送，不以“未知=支持”放行；`BailianImageProvider` 已实现但尚未注册到运行入口，不以本地适配器测试代替 T16。
- 本地测试：`ProviderBoundaryTest` 7 项继续验证凭据边界；新增 `BailianImageProviderTest` 7 项、`JdkBailianTransportTest` 1 项、`JdkRemoteImageFetcherTest` 2 项、`ResponseLandingTest` 10 项、`PreviewSubmissionTest` 13 项，均在本地假传输/注入的回环 HTTP 服务器上运行，未发起真实百炼调用。

## 7. 参考图与多图参考的扩展方案

首版不向任何真实端点上传项目参考图；以下为保留扩展空间的接入设计，不声称已实现。

### 7.1 建议的资料与顺序模型

- 新增 B 自有 `ProviderReference` / `ReferenceImage` 值对象：包含稳定来源（Core `Ref`）、角色（角色/场景/画格）、序号、已确认的 MIME 和内容摘要。`ProviderRequest` 可扩展为“文本 + 有序参考图列表”，但只有能力配置允许且用户在预览确认时才非空。
- 顺序固定为“角色参考图（按选择顺序）→ 场景参考图（按选择顺序）→ 原画格（若已确认）”，最终文本中写出稳定的“图1/图2…”对应关系；同一确认号重放必须用同一顺序和同一版本，不重排、不替换为当前版。
- 参考图来自项目资产，不是公网 URL。适配器应使用 Core 提供的受控读取/必要缩略图字节，经 `data:{mime};base64,{data}` 传给百炼（官方支持 Base64）；不能在 B 内自行整图解码、从任意路径读取或上传本地文件路径。
- 发送前需把每张参考图的精确版本、摘要、顺序写入任务快照/输入。新增参考或修改顺序即创建新预览和新任务，旧确认失效；未确认前不发网络请求。

### 7.2 分阶段启用

1. **P0（当前计划）**：只有文本提示词，`n=1`，`url` 下载，统一 `BailianImageProvider`；三模型由能力配置区分。
2. **参考图**：先开放单角色/单场景各一张的确认预览，再扩展多角色/多场景；千问 3.0 Pro 官方支持 3.0 系列 1–3 张参考图，可先按其能力上限配置。万相的多图数量上限需在官方文档或真实联调确认后再开，默认不启用。
3. **多图输出/组图**：与“多图参考输入”分开建模。官方万相支持 `n` 最大 4（关闭组图）或 1–12（组图），千问支持 `n=1–6`；这些会改变费用、候选序号、任务成功和 UI，不能只把 `n` 调大。P0 仍为单图。
4. **编辑/框选**：万相 `bbox_list`、图像编辑属于后续 P1/扩展，不进入首版同步单图适配；不把 `enhance`、局部重绘等未选能力混入。

### 7.3 上限与数据风险

- 参考图属于项目素材外发，必须由组长明确数据授权/留存/地域要求；首版只做文本，避免未授权上传角色和场景图。
- 千问官方给出参考图输入格式 JPG/JPEG/PNG/BMP/TIFF/WEBP/GIF、宽高 1–8000、单张不超过 10 MB、宽高比不超过 10:1（OpenAI 兼容段落）；DashScope 原生段落的图像约束另按官方文档核对。万相是否需要更小图片、最大参考数量尚需实测。
- 参考图增加后的费用、请求体大小和超时变化必须纳入确认提示；不自行压缩/转码或改用另一模型绕过确认。

## 8. 未授权、未执行与待组长确认

- 未使用真实 API Key，未向百炼发任何 HTTP 请求，未产生费用，未做系统 T16。真实适配器代码、JDK 传输和下载路径已通过本地可控传输验证，这不等于真实账号/模型已联调。
- 未验证账号/业务空间是否开通上述模型、实际价格、配额、速率、超时、内容审核、文件大小、错误码与网络可达性。
- 未选择具体地域（北京/新加坡等）和业务空间 ID；未确认数据留存、日志和跨境要求。
- 未实现真实无内容探针；`BailianImageProvider`、调用记录后的远程引用持久化和下载服务已实现，但尚未注册到 `ConnectionService`/app 工作线程，也未完成 B-S4-06 端点/凭据界面、B-S3-01 联合 retain 与生成确认页。
- 真实调用前由组长提供：地域和业务空间、可用模型（含默认 `wan2.7-image`）、经轮换的通用 API Key（仅进入本机安全凭据存储）、允许的测试次数和费用上限、内容/数据授权及联调时间窗。B 不在仓库或会话中接收密钥。

## 9. B 对接口与后续任务的约束

- 组长的 `PlatformService` 提供 `settings()` 与当前 revision；B 出队前必须重读并核对确认快照、enabled、endpoint（id/mode/address/model）、revision 与能力结论。
- `Endpoint.address` 存业务空间专属 URL（含 `{WorkspaceId}`、地域）；适配器接受业务空间根地址或完整同步端点路径，但要求 HTTPS 且主机属于 `aliyuncs.com`。`Endpoint.model` 只能取能力白名单中的三个首批模型。二者任一变化都使旧预览/能力结论失效。
- `CredentialStore` 提供系统凭据状态/短借；B 不在回调中等待网络，不持久化密钥。换钥后需使旧能力/预览失效。
- 真实适配器优先在本地受控 HTTP 传输上测试请求结构、鉴权头脱敏、错误分类和“成功响应 + 下载失败不重新生成”；真实网络调用只在明确授权窗口进行。
- `R-B-01` 后续更新应附真实联调记录、调用计数、下载摘要/字节验证、费用字段是否返回以及失败分类；在此之前继续使用 Mock 测试证据，不写成真实适配已通过。
