# B-S2-04 导出冻结预检与样稿确认（后台增量）

2026-12-30 · 张赵翔（角色 B） · 分支 `feature/B-S2-04` · 基于 `feature/B-S2-03@079388b`

## 代码框架与工程知识点

- **唯一冻结入口**：只通过 `AssetQueryService.freezeExport(Query, PageRange)` 获得
  `ExportSnapshot` 和 `lease`，不直接用页面 detail 拼导出页集。导出页集合、顺序与原件
  都取 Core 返回的值。
- **两次冻结 + 摘要指纹**：把范围、`orderRevision`、`sampleRequired`、逐页
  `number/page/layout/originals` 及 `unresolved` 的 issue id/revision/state 映射为不可变
  `ExportFingerprint`。用户确认时重新 freeze，任何字段变化都要求重新预览。
- **lease 生命周期**：预览逐张用 `ResourceService.acquire(ReadImage(...ReadUse.EXPORT,
  lease))` 校验并立即关闭每个 `ImageHandle`，无论成功失败最终都 `releaseExport`。
  确认拒绝/变化分支也会释放新 lease；确认成功保留新 lease 交给后续渲染，并在
  `releaseConfirmation(...)` 中由调用方释放。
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
    强制校验实际版式结构 → 逐张 acquire 并读流、关闭句柄 → finally release → 返回指纹；
  - 缺槽/空槽定位到“第N页+上格/下格/整页”；acquire 返回 `RESOURCE_BUSY`/
    `RESOURCE_UNREADABLE` 时保留该 Code 并带位置；此前已读的句柄已关闭，lease 已释放；
  - `confirm(session, range, previous, sampleConfirmed)`：重新 freeze → 校验结构与
    指纹 → 若变化返回 `CHECK/VERSION_CONFLICT` 并释放新 lease → 样稿未确认返回
    `FAILED/STATE_CONFLICT` 并释放 → 重新 acquire 全部原件 → 返回确认；只有全 OK 才把
    新 lease 留给渲染阶段；
  - `releaseConfirmation(...)` 释放成功确认的 lease。release 失败不会被忽略。

## 本地测试证据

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

## 尚未完成（B-S2-04 未验收）

- 尚无 PNG 逐页渲染、临时文件回读、`PlatformService.inspectOutput` 覆盖确认、
  `publish/abandon` 和输出清单；这些属于 B-S2-05。
- 预检读入了 ImageHandle.stream 全部字节并校验非空，但没有做像素解码后的实际宽高
  复核；最终渲染阶段仍需用真实解码器核对实际尺寸。
- 没有 JavaFX 预览/确认页面、样稿标记与操作提示；也没有和真实 Core
  `freezeExport`、真实 `ResourceService.acquire(EXPORT)/releaseExport` 联验。
- `sampleRequired` 与 range 的显示、覆盖目标确认和重新预览的用户交互未实现。

## CI 重跑记录（2026-12-30）

- PR #29 的 run 52700308286：Ubuntu verify success；Windows verify 在
  “Verify modules on Windows” step 以 exit code 1 结束（annotation 只有该退出码）。
  GitHub 匿名 API 的 job/step logs 返回 403（要求管理员），公开 job 页逐步日志也
  要求登录，未能取得具体失败测试名。
- 同一 `65e9aec` 已经包含在后续 stack 分支中：PR #30 的 8eb2385 / 3761392 与 PR #31
  的 f58cf24 / 3c77c46 / cdc0148 的 Windows verify 均 success，说明当前树在 Windows
  可以干净通过，PR29 该次失败更像 runner/偶发。该 docs-only 提交仅用于重跑 CI；
  重跑后以 PR #29 的实际 checks 为准，不把上述推断写成已定位根因。
