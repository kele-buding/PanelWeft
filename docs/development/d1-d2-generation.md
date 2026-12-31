# D1～D2 角色 B 生成与模拟外发记录

2026-12-27 · 张赵翔（B） · [任务书 §5.3](development-acceptance-plan.md#s1) · 基线 PR #12 `f479f70`

本记录只覆盖 B 自有代码；Core、persistence、A、app 与冻结契约未改。2026-12-28 更新：组长已初步选定阿里云百炼，[R-B-01](generation-r-b-01.md) 已更新；账号、业务空间、API Key、费用和数据授权尚待联调环境配置，真实调用仍未执行。

## 已提交

| 任务 | 分支/提交 | 可复验内容 | 证据 |
| --- | --- | --- | --- |
| B-S1-01 | `feature/B-S1-01-02` / `020bda6` | 六张 `gen_*` 表迁移、类型化读写、唯一键与回滚、失败迁移拒绝绑定 | [GenerationPersistenceTest](../../generation/src/test/java/org/panelweft/generation/GenerationPersistenceTest.java) |
| B-S1-02 | `feature/B-S1-01-02` / `68194f3` | 临时凭据借用与清零、凭据/配置修订缓存失效、未知能力阻断、安全探针边界、R-B-01 候选和授权缺口 | [ProviderBoundaryTest](../../generation/src/test/java/org/panelweft/generation/provider/ProviderBoundaryTest.java)、[R-B-01](generation-r-b-01.md) |
| B-S1-03 服务层 | `feature/B-S1-03-04` / `beb785b` | 已保存分镜与精确文字版本的不可变预览；来源追踪；超限不截断；同确认号幂等；同号异内容拒绝；忙时拒绝；换 revision / 新预览使旧确认失效 | [PreviewSubmissionTest](../../generation/src/test/java/org/panelweft/generation/task/PreviewSubmissionTest.java) |
| B-S1-04 外发后台 | `feature/B-S1-03-04` / B-S1-04 提交 | 出队复验配置、凭据与当前输入；发送意图前预登记 EXPECTED 候选行与受限 temp_ref；先意图后外发；mock 单图与延迟；换配置零调用；未知不重发；执行位忙拒绝；重启后 SENDING 无证据不重发 | [MockImageProvider](../../generation/src/main/java/org/panelweft/generation/provider/MockImageProvider.java)、[SendIntentCoordinator](../../generation/src/main/java/org/panelweft/generation/task/SendIntentCoordinator.java)、[PreviewSubmissionTest](../../generation/src/test/java/org/panelweft/generation/task/PreviewSubmissionTest.java) |

## 当前行为边界

1. 预览只读 Core 的精确分镜和角色/场景文本版本；不改原稿、不新建正式版本、不发送参考图或未选文字。
2. 首次确认在一个短事务落 `gen_task`、`gen_task_input`、`gen_attempt`。同 `OperationId` 同内容重放返回原 `TaskView`；同号异内容返回 `OPERATION_MISMATCH`；已有未关闭尝试时新确认返回 `RESOURCE_BUSY`。
3. 外发前重新读取当前服务配置和精确输入，先在短事务写 `gen_send_intent`，再领取为 `SENDING`；只有记录到 `PROVIDER_RESPONSE`/`PROVIDER_RECORD` 证据才写 `gen_call`。
4. 确定未发记录 `CONFIRMED_NOT_SENT` 且零调用；发送后结果不明记录 `UNKNOWN` 且不插调用、不自动重发；进程重启后再派发遇到无证据的 `SENDING` 只转为待核对，不再次调用 provider。
5. mock 的响应仍只在内存中交给下一项“响应落地”任务；当前不写候选、不把任务改为 `SUCCEEDED`、不创建正式版本。`available=0` 保持为真实值，符合“未登记可读图不能报成功”。
6. `MockImageProvider` 不访问网络、不读凭据，`gen_call.mode=MOCK`、`usage_source=MOCK`；真实凭据路径仍待供应商批准与 B-S4-07/D8 接入。系统 T16 仍阻塞。

## 尚未完成（不在本增量伪称通过）

- JavaFX 确认页、设置页与队列/候选页面尚未实现；当前提交的是可供页面调用的 B 后台服务。
- 单图响应持久化、Core `prepare`/`retain`、候选审核属于 B-S2-01 及之后，D3 继续。
- 真实服务具体配置、授权、费用、查询/取消和真实适配器按 [R-B-01](generation-r-b-01.md)，只有组长完成配置并明确授权后才能执行；本提交不更改真实端状态。

## 本地验证

Windows 11 x86-64、JDK 21、Maven Wrapper、`./mvnw.cmd`（本机缓存离线可复现）：

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
.\mvnw.cmd -B -ntp clean verify
```

`generation` 模块 27 项通过；根工程 `clean verify` 128 项通过，失败/错误/跳过均为 0；冻结契约、模块边界、运行包检查通过。该验证是 JVM/本地 SQLite 层证据，不代表真实供应商或 JavaFX 实窗演示已通过。
