# 模块 B 最终验证

## B-FINAL-01 · 模拟生成与采用

基于 `origin/main@21dee36710b158e10a48195b1a428f5a1b66b9e4`。#20、#21、#22、#23、#24、#31、#33、#35 均已合并。开发前核对了各 PR 终稿、评审和实际接入点。测试使用临时 SQLite 项目和可丢弃的《潮汐邮局》，不读取真实用户项目或密钥。

- `CandidateAdoptionIntegrationTest` 用实际 Mock、Core、SQLite、ResourceService 回查候选、版本和图片。覆盖新建、重绘、不采用、输入与原稿分别/同时过期、再次变化、重名、停用、损坏、双确认、并发窗口、关联回滚、交付失败、重开原号核对。原始图片由 Core 控制读取，未增加清理操作。
- [分镜发送前核对](b-final/preview.png) · [首次候选](b-final/candidate.png) · [原稿对照](b-final/redraw.png) · [过期确认](b-final/difference.png)。均来自下述实窗探针。蓝白色块是仓库自带模拟模型的 8×8 测试图。
- 修改尺寸立即禁用旧确认。拒绝后调用数为 0。采用前取消不写入。随后新建、重绘、对已有过期画格确认差异共三次生成。第三次正式 V2 仍引用生成时的角色 V1，不自动替换为角色 V2。
- macOS 桌面可用范围限制了大窗口。880×640 使用真实场景，1440×900 和 1920×1080 对同一工作台根节点按目标大小执行布局和快照。首次直接最大化的探针未达到要求，调整后通过。大屏物理窗口仍待实机验证。

### 重放 JavaFX

在仓库根目录用 JDK 21 构建。此探针位于 app 测试代码，不随正式包分发。Windows 的 classpath 分隔符用分号。末尾追加 `--interactive` 可手工操作独立样例。

```sh
./mvnw -B -ntp clean verify
java -cp "app/target/test-classes:app/target/classes:generation/target/classes:app/target/lib/*" org.panelweft.app.GenerationWorkbenchProbe /tmp/pw-studio
```

每次使用全新临时目录。触发操作通过 JavaFX 控件，等待依据是控件状态、对话框、回执与正式版本。不会调用真实模型。

## B-FINAL-02 · 任务、计划和设置

- [生成记录及筛选](b-final/tasks.png) · [原任务详情](b-final/task.png) · [服务设置](b-final/settings.png)。截图里的“百炼”“真实调用”是适配器分支。测试装配只使用内存凭据状态、固定协议响应和本地产图，没有访问模型服务。任务号和“已生成”两种筛选都操作了实际列表。配置保存、临时凭据设置、测试连接、删除、变更使预览失效均已重放。单独用受控传输验证清单探针。空用量与费用在历史中显示未知或未提供。
- [计划换图浅色](b-final/plan-LIGHT.png) · [计划换图深色](b-final/plan-DARK.png)。`GenerationPlanIntegrationTest` 9 项核对启动回执、选中版本、步骤绑定、同一候选续作、前置失效、拒绝、未选格和重开。明确拒绝启动、没有发送意图的任务，原先回查会误报记录不一致。新增原任务核对断言已复现，限定计划、步骤、最终状态和未外发证据后通过。
- `GenerationRuntimeTest` 10 项覆盖独立执行位、未知外发拒绝同请求、配置竞态、原响应未落库、下载续取、旧会话回调、主动切换和费用未返回等。开发中识别两项兼容问题。旧 V1 项目查询执行位不再依赖后续远图表。已明确登记失败的本地模拟可由用户重新确认，远端未知仍隔离。未改历史迁移。
- `ServiceConfigurationTest` 13 项覆盖修订竞争、换端、密钥状态、换钥回执不明、重读与能力失效。`BailianModelProbeTest` 3 项验证清单查询与错误路径。参照[百炼图像模型](https://help.aliyun.com/zh/model-studio/image-model)及[查询模型列表](https://help.aliyun.com/zh/model-studio/list-models)。仅放行仓库批准的三种模型及单图参数子集。线上业务空间可见性、推理权限及账单未实测。

重放时先完成上方构建。第一条从真实计划打开生成、审核及换图控件。第二条单独检查计划页面和取消确认。两者均从测试装配进入，尚未改动正式 `PlanTab` 的转交分支。

```sh
CP="app/target/test-classes:app/target/classes:generation/target/classes:app/target/lib/*"
java -cp "$CP" org.panelweft.app.GenerationWorkbenchProbe /tmp/pw-studio --plan
java -cp "$CP" org.panelweft.app.PlanPageWorkbenchProbe /tmp/pw-plan
```
