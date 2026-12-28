# B-S2-01 单图响应落地

2026-12-28 · 张赵翔（角色 B） · 分支 `feature/B-S2-01` · 基线 `feature/B-S1-03-04@5abedf7`

## 交付边界

- 发送前在 `gen_candidate` 预登记 `EXPECTED` 身份和受限 `temp_ref`；响应落地只接受该身份。
- `ResponseStore` 只写项目授权目录下的临时文件：校验非空/大小上限、SHA-256、同目录 `.part` 写入与落稳、原子改名；不读取或编码图片内容，不调用整图解码。
- 响应只接受单图；多图、非空响应数量异常、超限或 Core 判定不合格的字节都不计为可用候选，已收到字节保持可核验的暂存索引。
- 正常响应写 `gen_candidate` 的字节数、摘要、最终 `temp_ref`，再调用 `ResourceService.prepare`。成功只到 `RETAIN_PENDING`；`gen_task` 保持 `RUNNING`、`available=0`，不调用 `CandidateService.retain`、不写正式资产，也不把任务伪报 `SUCCEEDED`。
- `RESOURCE_BUSY` 保留原字节和原候选，标记 `FAILED_RETRYABLE`；`recover` 只重新调用本地 `prepare`，不重新生成、不新增 `gen_call`。
- 进程在“完整图已改名、索引未更新”“`.part` 残片”“`TEMP_READY` 后预算不足”等点重启时，按候选行、摘要和受限路径继续核验或拒绝；不把残片当原图，不删除待核现场，不自动释放未决准备。

## 证据

`generation/src/test/java/org/panelweft/generation/candidate/ResponseLandingTest.java` 覆盖：

1. 单图落盘、Core prepare 成功、`RETAIN_PENDING`/`DELIVERING`/`READY`，不调用 retain、不写正式版本、不新增调用；
2. 多图响应拒绝；
3. Core 拒绝的字节不成为可用候选，且不调用 `release`；
4. 解码预算不足保留原字节，同候选本地恢复；
5. 超过响应保存上限在 Core prepare 前拒绝；
6. 完整图改名后索引未更新可恢复；
7. 半截 `.part` 被保留但不成为候选；
8. `extensionMismatch` 写入候选待确认消息。

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
```

`generation` 模块 35 项通过，失败/错误/跳过为 0（B-S2-01 新增 8 项）。

## 尚未完成

- `GenerationModule`/app 尚未把项目授权暂存目录、`ResourceService` 和本服务装配到工作线程；B-S3-01 才做联合 `retain` 与候选预览。
- 与组长真实 `CORE-S2-01` 的联验需在 PR #13 基线完成；本提交的 `ResourceService.prepare` 使用测试替身，不声称真实预算/解码已联验。
- 多图异常响应的额外完整字节尚未建立单独的诊断文件索引；当前不挑图，保留政策与其恢复任务（B-S3-04/T05）继续完成。
