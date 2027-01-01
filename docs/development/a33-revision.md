# 模块 A · PR #33 修订与复核

[PR #33](https://github.com/kele-buding/PanelWeft/pull/33) 统一交付 #25 的脚本、分镜、计划内手动编辑和离开保护，#32 的草稿恢复、原键核对和 D7～D9 联验，以及 D10～D11 的筛选、出处定位和验收记录。#25 的 `394caf8` 和 #32 的 `2585a15` 都是原头提交 `ee0ac796f3387a9cfbfe4ca7a408c29246b4aa3b` 的祖先。普通合并 `3eebd7fefc2c815247c9e433305bab2d94830d43` 纳入 main `88bc02b4f4102d17cb495fdff2ed938f39f4b802`，无文件冲突。

本轮生产改动仅在 `asset-editor`。相对同步后的 main，Core、公共 API、持久化、数据库迁移、B 模块和 CI 没有差异。原开发分支已有的 `EditorRoutes.java` 和 `controls.css` 仍在，本轮未改。A33-04 已更正 [D7～D9](d7-d9-a.md) 和 [D10～D11](d10-d11-a.md) 的提交状态，保留原环境、数量与限制。

## 分镜状态与修订

- 只有完整 `Order(SHOTS)` 决定正式成员和修订。控制器保存上次正式顺序，按资产身份比较本地结构变化。筛选命中列表只供展示。选中行按本地标识保持，对已移出的干净选中项回落到新全序首行，空表清除选择。
- 资产当前版由摘要定位。名称、正文、脚本、其他有效引用、引用修订来自同一确切版本的 `Detail`。读取中和失败时禁止编辑。历史标签只读且保留确切版本。异步显示读取、引用核对、筛选和回执应用分别复核当前上下文，保存回读不依赖选中行。
- 已有分镜的正文单独暂存为 `AssetEdit`。调序、新增或多条正文用完整 `ShotOrder` 作顶层草稿。每次有效编辑更新对应序号。重读只更新内存，在下一次明确保存或暂存前才为已变化的整单基准分配新序号。
- 正式写入发出时冻结提交快照、成员及序号。成功后按 `Binding.local` 读取确切正式版，后续输入改绑后仍脏。无绑定的已有成员必须匹配冻结行、基准、完整内容和序号才可清脏。新增或复制缺少绑定会锁定原操作核对。未知结果即使转为整单草稿也只查原键。
- 版本或引用冲突保留本地输入与旧基准，允许暂存后核对。双方调序时不接受新修订，用户可以取消本地调序后重读。独立稿和整单稿不同则提示分别核对，恢复整单不会把已撤回的旧对白重新写入。独立正文草稿由 Core 单独管理，整单提交后仍可能在概览可见。

## 行评与回归证据

分镜修订为 `5f7d4a0`，计划探针为 `89d3c40`。测试名可在 [控制器测试](../../asset-editor/src/test/java/org/panelweft/editor/ShotEditorControllerTest.java)、[延迟与故障测试](../../asset-editor/src/test/java/org/panelweft/editor/D7FaultAcceptanceTest.java)、[SQLite 联合测试](../../app/src/test/java/org/panelweft/app/EditorShotRevisionTest.java) 和下述实窗探针中定位。

| 行评 | 原因与修订 | 直接验证 |
|---|---|---|
| [A33-01](https://github.com/kele-buding/PanelWeft/pull/33#discussion_r5107160995) P1 | 重建摘要后只选行，未加载详情，回调未检查本地修改。检查会话、请求、选择、编辑版本、筛选与保存阶段，所选详情失败可重试，控件拒绝时还原模型值。 | `refreshRestoresExactDetailsAndPinsHistory`、`delayedOrderCannotReplaceInputSelectionOrNewFilter`、`detailFailureBlocksInputAndRetryRestoresOnlyCurrentSelection`、`lateOrderCannotReplaceSavedVersionOrCrossSession`，实窗核对控件及真实引用。 |
| [A33-02](https://github.com/kele-buding/PanelWeft/pull/33#discussion_r5107161006) P1 | 只换 Ref 沿用旧正文。取消旧的换基准方法，确切详情整行装载，脏行核对版本和引用修订。 | `onlyDialogueChangesInV3AfterRereadingV2` 覆盖返回全序、重试筛选、冲突重读。回查 V3 只改对白。另有 `sameVersionCorrectionUpdatesInputsAndLinkRevisionTogether`、`externalChangeKeepsDirtyRowOnItsOriginalBase`。 |
| [A33-03](https://github.com/kele-buding/PanelWeft/pull/33#discussion_r5107161012) P1 | 旧列表拼接新增成员时接受新修订。改为按权威顺序重建，保留本地正文，双方结构变化时阻止提交。 | 保留原有尾插零写测试，新增 `retryFilterAndReturnToFullOrderPreserveExternalPositionsAndDirtyBody`、`bodySaveKeepsExternalMembershipAndPositions`、`competingReordersKeepOriginalRevisionAndBlockSubmission`。检查中插、移除、选择、完整成员、空筛选、修订和最终顺序。 |
| [A33-05](https://github.com/kele-buding/PanelWeft/pull/33#discussion_r5107161017) P1 | 只在两行变脏时推进整单，导致同序不同内容。由实际顶层草稿决定同步更新，发出写入时冻结，绑定后保护新稿。 | `stagedMoveAndOneBodyEditSurviveRestartInEitherOrder`、`editingDuringAutosaveAdvancesBothSnapshotsAndSavesMultipleRows`、`stagedBodiesFollowExternalOrderWithoutReusingTheOldSnapshot`。以真实草稿可读和交付完成为条件，重启项目核对。 |
| [A33-06](https://github.com/kele-buding/PanelWeft/pull/33#discussion_r5107161026) P2 | 原逻辑跳过所有无绑定行。逐行核对提交快照和后续编辑，新增或复制仍须有绑定。 | `revertedMemberNeedsNoBindingEvenInMixedSave`、`laterInputSurvivesReceiptWithOrWithoutBinding`、`retypingTheSameTextAfterSubmissionKeepsNewerSequenceDirty`、`newShotWithoutBindingKeepsOriginalOperationAndLeaveProtection`。真实关闭对话框保存后标签关闭，版本数不变。 |
| [A33-07](https://github.com/kele-buding/PanelWeft/pull/33#discussion_r5107161029) P2 | 仅等步骤 ID 会读到旧表格。先取 Core 投影并等待表格整列步骤和选中步骤一致。 | [PlanStepProbe](../../app/src/test/java/org/panelweft/app/PlanStepProbe.java) 的 2a 检查 READY、RUNNING 时下游 WAITING，2b 独立保存角色后两步 BLOCKED。两种状态均验证按钮、路由与计划未推进。 |

### 相邻检查

- 复现了独立正文恢复后与编排共用标识、序号 1 误读为 0 的问题。恢复时为编排分配独立标识，验证恢复后继续调序提交。原键待核对期间即使后续编辑改变顶层，也不新建写入。
- 实测恢复整单曾带回已改回原文的旧独立稿，保存期间再次移动再取消曾退回提交前顺序。现以完整整单恢复，保留不同内容的独立稿，并以刚提交的顺序作为取消基准。见 `restoringOrderNeverRevivesRevertedIndependentDialogue` 和 `cancelMoveDuringReceiptRestoresTheJustCommittedOrder`。
- 复跑原 D5～D6 流程发现，连续添加角色、场景时，迟到的回调会关闭下一个引用选择器。现按选择器实例、行身份和版本基准核对，等待本次验证结束再关闭。另测切行、输入期间回调、保存回读期间切行编辑、失效会话和原键核对。

## 本地验收

macOS arm64，Microsoft JDK 21.0.12.1，JavaFX 21.0.13，Maven Wrapper 3.9.11。使用本地已缓存的同版 Wrapper 和离线依赖。所有项目均为临时 SQLite 项目，未调用真实付费模型。

| 模块 | 测试 | 失败 | 错误 | 跳过 |
|---|---:|---:|---:|---:|
| core-api | 12 | 0 | 0 | 0 |
| persistence | 12 | 0 | 0 | 0 |
| test-support | 25 | 0 | 0 | 0 |
| core | 77 | 0 | 0 | 0 |
| ui-common | 11 | 0 | 0 | 0 |
| asset-editor | 286 | 0 | 0 | 0 |
| generation | 234 | 0 | 0 | 0 |
| app | 295 | 0 | 0 | 0 |
| 合计 | 952 | 0 | 0 | 0 |

`./mvnw -o -B -ntp -pl asset-editor -am test`、`./mvnw -o -B -ntp clean verify` 均通过。父工程和八个模块均 SUCCESS。分镜控制器 20 项，D7 故障 6 项，计划交接 18 项，新增 SQLite 联合测试 24 项，均计入上表。`FrozenContractTest` 和 `ModuleBoundaryTest` 各 1 项通过。运行目录无测试依赖，`jdeps` 确认 core-api 仅依赖 java.base，桌面包 `--smoke` 通过。

以下独立探针不计入 Maven 用例数。

| 探针 | 环境和实测结果 |
|---|---|
| [ShotRevisionProbe](../../app/src/test/java/org/panelweft/app/ShotRevisionProbe.java) | 正式 Desktop、FxWorkbench、EditTab，1280×800。先验证未加载禁编、切换关闭旧选择器、无筛选自动刷新。再按脚本筛选，外部调序、重试筛选、外部改为 V2，返回全序只改对白，回查 V3。待调序草稿可读，再改一条对白保存 V4。历史保持 V1。改回原文后在关闭对话框选择保存，标签关闭且无新版本。另用独立 JavaFX 面板在真实查询后中断一次详情交付，验证错误提示、迟到输入回滚和重试。全部通过。 |
| PlanStepProbe | 连续五次，五个新 JVM、独立目录、不同项目 ID，全部通过。每个 SQLite 项目最近三次相关保存均为带 step 的 SAVE_SHOTS、不带 step 的 SAVE_ASSET、带 step 的 SAVE_SHOTS，均 OK 且交付完成。保留计划改版、显式重读、切页、退出和历史只读检查。 |
| EditorD5D6Probe | phase1、phase2 两个独立 JVM 共 9 项通过，含资产定位、导入、脚本和分镜保存重开、角色场景脚本引用、切页、离开保护和历史。原生文件选择在边界注入路径。 |
| EditorD9RecoveryProbe | write、verify 两进程均通过。前一进程在成功暂存后强退，后一进程核对整书、两类分镜草稿、手修与计划保存原键恢复，计划未重复推进。 |

### 复核命令

macOS 下在仓库根目录执行，使用 JDK 21 及上面构建生成的运行目录。每次执行探针均创建新的临时目录，分阶段重启时复用对应目录。

```sh
set -e
root=$(mktemp -d)
run_probe() {
  dir="$root/$1"
  shift
  mkdir -p "$dir/home"
  java -Dpanelweft.compactScreen=true -Duser.home="$dir/home" -Djava.io.tmpdir="$dir" \
    --module-path app/target/lib --add-modules javafx.controls,org.slf4j \
    -cp 'app/target/test-classes:app/target/panelweft.jar:app/target/lib/*' "$@"
}
run_probe shot org.panelweft.app.ShotRevisionProbe "$root/shot/out"
for i in 1 2 3 4 5
do
  run_probe "plan$i" org.panelweft.app.PlanStepProbe "$root/plan$i/out"
done
run_probe ordinary org.panelweft.app.EditorD5D6Probe "$root/ordinary/out" phase1
run_probe ordinary org.panelweft.app.EditorD5D6Probe "$root/ordinary/out" phase2
run_probe crash org.panelweft.app.EditorD9RecoveryProbe write "$root/crash/out"
run_probe crash org.panelweft.app.EditorD9RecoveryProbe verify "$root/crash/out"
```

## 联验边界

组长仍需组织 Windows 11 x86-64 与 macOS Apple Silicon 同版发布包实机运行及项目双向移交、A/B/Core 完整业务链、不同屏幕与资源压力验收。此处覆盖 macOS 上的定向 JavaFX 筛选和保存，未覆盖原生 Windows 桌面、物理断电或真实供应商调用。GitHub Actions 对应最终头提交的链接与结论记录在 PR 描述。
