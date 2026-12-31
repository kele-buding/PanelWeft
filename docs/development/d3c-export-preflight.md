# B-S2-04 导出冻结预检与样稿确认

2026-12-30 · 张赵翔（角色 B） · 分支 `feature/B-S2-04` · 基于 `feature/B-S2-03@079388b`

> 保留原分支基线和当时的测试记录。#31 集中修订后的联验、限制与装配步骤见[模块 B 页面集成记录](b-page-integration-revision.md)。

## 代码框架与工程知识点

- **唯一冻结入口**：只通过 `AssetQueryService.freezeExport(Query, PageRange)` 获得
  `ExportSnapshot` 和 `lease`，不直接用页面 detail 拼导出页集。导出页集合、顺序与原件
  都取 Core 返回的值。
- **两次冻结 + 摘要指纹**：把范围、`orderRevision`、`sampleRequired`、逐页
  `number/page/layout/originals` 及 `unresolved` 的 issue id/revision/state 映射为不可变
  `ExportFingerprint`。用户确认时重新 freeze，任何字段变化都要求重新预览。
- **租约交接**　预览逐张核实原件，关闭流和句柄后尝试释放租约。二次冻结通过且确认结果送达时，
  租约交给 `ExportConfirmation`。调用方可将其交给 `inspect` 或 `inspectDefault`，
  也可直接调用 `releaseConfirmation` 放弃，三者只能选择一次。错误会话无权接管。
- **异步取消**　外部取消等待不打断内部清理。取消前已取得或随后才返回的本会话租约，
  在没有成功交付时由预检流程释放。释放失败与业务错误一并报告，接收方已关闭时记录诊断。
- **先确认后输出**：`sampleRequired` 的冻结快照必须由用户另行确认“这是样稿”，未确认
  立即拒绝；变化返回 `CHECK/VERSION_CONFLICT`，不返回可用确认，更不输出文件。

## 已实现

- `ExportFingerprint`：`PageRange`、`orderRevision`、`sampleRequired`、逐页 `number`、
  page Ref、layout、originals ResourceId，以及 unresolved 的 `(issue, revision, state)`。
  任一上述字段不同则 fingerprint 不相等。
- `ExportConfirmation`：确认成功时的 `ExportSnapshot`（持有 lease）、fingerprint、
  `sampleConfirmed`；构造时复核 fingerprint 与 snapshot 一致且样稿已确认。
- `ExportPreflightService`：
  - `preview(session, range)`：freeze → 校验会话/页码连续/范围/完整槽位/原件数量 →
    强制校验实际版式结构 → 逐张 acquire 并读流、关闭句柄 → 尝试释放租约，成功后返回指纹。
  - 缺槽/空槽定位到“第N页+上格/下格/整页”；acquire 返回 `RESOURCE_BUSY`/
    `RESOURCE_UNREADABLE` 时保留错误码和格位。此前取得的句柄均已关闭，流程继续尝试释放租约。
  - `confirm(session, range, previous, sampleConfirmed)`：重新 freeze → 校验结构与
    指纹 → 若变化返回 `CHECK/VERSION_CONFLICT` 并释放新 lease → 样稿未确认返回
    `FAILED/STATE_CONFLICT` 并释放 → 重新 acquire 全部原件 → 返回确认；只有全 OK 才把
    新 lease 留给渲染阶段；
  - `releaseConfirmation` 仅释放尚未交给目标检查的确认租约，失败返回实际错误。

## 原分支测试记录

```text
.\mvnw.cmd -o -B -ntp -pl generation -am test
.\mvnw.cmd -B -ntp clean verify
```

`ExportPreflightServiceTest` 6 项：

- preview 用 `ReadUse.EXPORT` 和当前 lease 读取两格原件，读后两个句柄关闭，lease 释放；
- 下格空槽：返回 RESOURCE_UNREADABLE，消息定位“第1页 下格”，未 acquire，lease 释放；
- 下格 RESOURCE_BUSY：保留 Code 与“下格”定位，上格已取句柄关闭，lease 释放；
- 样稿未单独确认：拒绝 STATE_CONFLICT，新 lease 与预览 lease 都已释放；
- 再次 freeze 的 orderRevision 变化：返回 CHECK/VERSION_CONFLICT、不再 acquire、
  新 lease 已释放；
- 指纹一致：确认成功持有新 lease；预览 lease 已释放；调用 `releaseConfirmation` 后才释放
  该新 lease，所有句柄均已关闭。

结果：`generation` 102 项、根工程 clean verify 639 项通过，失败/错误/跳过均为 0。
测试使用 `AssetQueryService`/`ResourceService` 替身，不是实际 Core 真快照联验。

## #31 联验与交接

`ExportDialog` 支持全项目或指定页码范围、预检摘要、待处理影响提示、单独样稿确认和逐文件覆盖确认。
预检核实原件可读性，实际解码与像素尺寸检查由 `PngPageRenderer` 完成。
`PageIntegrationTest` 使用真实冻结和资源服务验证二次冻结变化、拒绝普通导出及确认后导出样稿。
正式工作台需装配 `PageTools`，发布及清理见[逐页 PNG 渲染](d3d-png-render.md)。

## CI 重跑记录（2026-12-30）

- PR #29 的 run 52700308286：Ubuntu verify success；Windows verify 在
  “Verify modules on Windows” step 以 exit code 1 结束（annotation 只有该退出码）。
  GitHub 匿名 API 的 job/step logs 返回 403（要求管理员），公开 job 页逐步日志也
  要求登录，未能取得具体失败测试名。
- 同一 `65e9aec` 已经包含在后续 stack 分支中：PR #30 的 8eb2385 / 3761392 与 PR #31
  的 f58cf24 / 3c77c46 / cdc0148 的 Windows verify 均 success，说明当前树在 Windows
  可以干净通过，PR29 该次失败更像 runner/偶发。该 docs-only 提交仅用于重跑 CI；
  重跑后以 PR #29 的实际 checks 为准，不把上述推断写成已定位根因。
