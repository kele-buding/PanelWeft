# R-B-01 真实图像服务登记、协议核验与授权缺口

2026-12-26 · 张赵翔（角色 B） · 任务 B-S1-02 · 依赖基线 PR #12 `f479f70`

## 1. 当前结论

**真实服务尚未被组长指定，也未取得账号、密钥、网络、费用或数据授权。** 按任务书与 B 详设
§3.1.6，真实端和系统 T16 保持阻塞；本轮未访问真实凭据、未向任何外部服务发送请求、未产生费用、未提交项目素材。

本轮按“候选登记”提交一个可讨论的候选，不把它写成最终选型，也不把源码存在当作服务能力实测：

| 项目 | 登记内容 | 当前状态 |
| --- | --- | --- |
| 候选服务 | OpenAI Images API，经官方 `openai-python` SDK 资源定义核对 | 候选，未批准、未实测 |
| 候选端点 | `POST /images/generations`（JSON；基础 URL 由用户配置，官方默认主机待按官方文档核准） | 未调用 |
| 候选模型 | 源码注释列出的 `gpt-image-2.6-flare`、`gpt-image-2.6-sunburst` | 未选择、未调用；不硬编码为永久模型 |
| 鉴权 | HTTP Bearer token，SDK 请求选项 `security={"bearer_auth": True}` | 真实账号未提供 |
| 平台凭据 | 由组长/平台提供 `CredentialStore`；B 只经 `CredentialGuard` 短借 `char[]` 并在回调后清零 | 本地 fake 已验证，系统钥匙串待接 |
| 单图直返 | 候选为同步返回最终响应；`data[]` 项可携带 `b64_json`，GPT Image 模型源码注释默认返回 base64；无必需调用方轮询 | 按源码形态可行，未经真实响应验证 |
| 查询/取消 | 所核对的 images 资源源码中未见按供应商任务号查询或取消进行中生成的方法 | 不宣称支持；真实端记 `UNKNOWN`/不支持，候选按“同步直返、无独立查询/取消”登记 |
| 用量/费用 | `ImagesResponse.usage` 可选，字段含 input/output/total tokens；所核响应类型未见实际扣费金额/币种字段 | token 只在真实返回时记录；金额/币种未返回保持未知，不换算、不填 0 |

**请组长决定**：是否批准 OpenAI Images API 作为首个真实服务；若批准，请给出账号/组织、允许的模型（不能同时把多个模型当作已核验）、基础 URL、允许的测试次数与费用上限、可发送的非敏感样例、数据留存/地域要求和授权时间窗。若需改为国产/兼容服务，按同一清单重做核验，不沿用本候选的模型或能力。

## 2. 来源版本（读取日期：2026-12-26）

| 编号 | 官方源码 | 读取到的内容 | 版本 |
| --- | --- | --- | --- |
| S1 | <https://raw.githubusercontent.com/openai/openai-python/main/src/openai/resources/images.py> | `/images/generations`、Bearer 鉴权、请求字段、模型注释、直接返回结构 | commit `309c25535c453c73124d7e5fa7e1cd10e0ebe759`（2026-12-22 16:59:20）；[对应提交](https://github.com/openai/openai-python/commit/309c25535c453c73124d7e5fa7e1cd10e0ebe759) |
| S2 | <https://raw.githubusercontent.com/openai/openai-python/main/src/openai/types/images_response.py> | `ImagesResponse.created/data/model/size/quality/usage` 等结构；`usage` 为可选；未见金额/币种字段 | commit `d0aebdd8b3bd56901f215764c2d06f7bc251380d`（2026-12-16 02:49:13）；[对应提交](https://github.com/openai/openai-python/commit/d0aebdd8b3bd56901f215764c2d06f7bc251380d) |
| S3 | <https://raw.githubusercontent.com/openai/openai-python/main/src/openai/types/image.py> | `b64_json`、`url`、`revised_prompt` 均可选；GPT Image 默认 base64，URL 不保证可用 | commit `309c25535c453c73124d7e5fa7e1cd10e0ebe759`（2026-12-22 16:59:20） |

以上是官方仓库自动生成的 SDK 源码，不是实时服务文档，更不是账号实测声明。外部模型名、价格、地域、授权和数据条款仍须组长确认；候选模型可能下线。

### 2.1 已核实的请求/响应形态（供协议评估）

- 生成端点：`POST /images/generations`，JSON body。
- 鉴权头：Bearer（SDK 请求选项 `security={"bearer_auth": True}`）；密钥不进入请求 body、任务快照、日志或导出物。
- 请求：`model`、`prompt` 为生成所需字段；`n` 可选（源码注释 1～10），`size` 可选（`auto`、`1024x1024`、`1536x1024`、`1024x1536` 等），另有 quality/background/output_format 等可选扩展。首版 B 只发用户确认过的**单张**、明确文字和必要参数；不能因 SDK 支持就把所有参数呈现为可用。
- 返回：`ImagesResponse.created`、可选 `data`（`Image` 列表，GPT Image 通常 base64）、可选 `usage` token 用量；`model` 可能返回日期快照而非请求别名，界面应记录服务实际返回值。
- 调用方轮询：所核对 SDK 的 images 生成方法直接返回最终响应，未发现必需轮询流程。真实端如出现轮询/外链才可取图，须按任务书 §10/§11 立即上报并重估，不能自行改首版形态。
- 超时/限流/鉴权失败/内容拒绝/返回多图等真实错误语义：**未授权实测，保持待核验**。

**脱敏样例（按 schema 编写，不是从真实服务捕获的响应）**

```http
POST /images/generations
Authorization: Bearer <REDACTED>
Content-Type: application/json

{"model":"<approved-model>","prompt":"<approved non-sensitive sample>","n":1,"size":"1024x1024"}
```

```json
{
  "created": 0,
  "data": [{"b64_json": "<REDACTED_IMAGE_BYTES>"}],
  "model": "<model snapshot>",
  "size": "1024x1024",
  "usage": {"input_tokens": "<reported or absent>", "output_tokens": "<reported or absent>", "total_tokens": "<reported or absent>"}
}
```

## 3. 凭据边界与本地验证

实现位置：`generation/src/main/java/org/panelweft/generation/provider/`。

- `CredentialGuard`：`status` 只转调 `CredentialStore.status`；`set` 只传临时副本并在完成后清零；`remove`/成功的 `set` 使该 endpoint 的旧能力结论失效；`use` 在回调结束（包括异常）后清零借出的 `char[]`。**密钥不进入 B 的任务快照、能力缓存、日志或异常消息。**
- `EndpointCapabilityCache`：按 endpoint + `ServiceSetting` 精确匹配（含 revision、enabled，以及 address/model）；任何字段/修订变化均不命中；换钥/删钥成功也会显式失效。
- `ConnectionService.probe`：模拟端不访问真实传输或凭据；真实端先检查当前配置启用及凭据可用，再调用安全的 `ProviderProbe`；失败不写能力成功结论。`readyForDispatch` 进一步要求当前 revision 已有能力结论，且 `textToImage == YES`、`singleImageDirect == YES`；未知不等于支持，因此未知能力不发。
- 真实 `ProviderProbe` 实现尚未注册；目前只有测试用 `CountingProbe`，不产生网络调用。

本地测试证据（命令、实际断言）：`generation/src/test/java/org/panelweft/generation/provider/ProviderBoundaryTest.java`。

1. 模拟服务不借凭据、不调用真实 probe；进度/费用等未报告能力保持 `UNKNOWN`。
2. 真实配置在缺少凭据/凭据不可读时，在调用 probe 前返回 `CREDENTIAL_UNAVAILABLE`，probe 调用数为 0。
3. 成功探测绑定 revision；revision 改变或成功换钥后缓存失效，必须重测；删除后再次探测返回 `CREDENTIAL_UNAVAILABLE`。
4. 探测虽成功但 `singleImageDirect=UNKNOWN` 时，`readyForDispatch` 返回 `PROVIDER_UNAVAILABLE`，不会按支持处理。
5. 探测失败不写缓存、不改变 `ServiceSetting`。
6. `use` 借出的临时数组在回调后全部为 `\\0`；`status` 不需要明文。

## 4. 未授权/未执行项

- 未使用真实密钥，未读取 Windows 凭据管理器/系统钥匙串，未向 OpenAI 或任何外部端点发起 HTTP 请求。
- 未确认实际账号能访问候选模型，未确认地域/网络/支付/合规、内容政策、速率限制、超时、重试与收费；未做 T16。
- 未验证真实取消/查询能力（候选源码中未见独立方法）；P1 取消和手动重试不因本候选自动启用。
- 未确认响应是否回报费用金额/币种；B 将缺失保持未知。
- 未验证真实图片字节、单图限制、返回数量、图片 URL/base64 形式及错误分类；这些成为 D8/D9 授权后适配的工作。

## 5. B 对下一步联调的接口约束

- 组长的 `PlatformService` 提供 `settings()` 与当前 revision；B 出队前必须重读并核对确认快照，确认 `enabled`、endpoint（id/mode/address/model）、revision 及能力结论仍有效。
- 组长的 `CredentialStore` 提供系统凭据状态/短借；B 不在回调中等待网络，不持久化密钥。密钥变化后需使旧测试/预览失效；若平台当前只通过 `ServiceSetting.revision` 表达配置变化，换钥动作必须同步推进该 revision 或调用 B 可感知的失效入口。
- 真实适配器接入前需要组长明确的 `/images/generations` 基础 URL 与模型；未指定前不自行选择、不发送项目内容或付费请求。
