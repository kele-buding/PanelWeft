# PanelWeft

PanelWeft 是一个面向小说漫画化的 AI 创作资产管理平台。项目计划记录角色设定、脚本、分镜和画格之间的依赖关系，以及每次创作所用的具体版本。

例如，角色的袖章从圆形改成菱形后，创作者可以查出哪些画格沿用了旧设定，再逐一决定保留、修改或重新生成。

## 工程启动

使用 JDK 21，在仓库根目录运行下列命令。Windows 将第一行换成 `.\mvnw.cmd -B -ntp clean verify`。

```sh
./mvnw -B -ntp clean verify
java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar
```

**首次体验**　在欢迎窗口点「体验示例项目」，检查默认路径或浏览其他保存位置，再点「创建并打开」。PanelWeft 会离线创建独立的《潮汐邮局》。保持项目概览打开，点左侧「依赖」，搜索「乙·岸与桥」，单击结果打开依赖图。切到「变更」后图谱仍在，点待复核资产才进入对应记录。点顶部项目名可返回概览。再次点击已展开的活动栏入口可收起左侧面板。

**自己的项目**　点「新建项目」，填写名称、父目录和可选简介，核对最终目录后点「创建并打开」。已有项目可双击最近记录，或打开包含 `panelweft.sqlite` 的目录。创建结果未确定时点「核对创建结果」，已创建但未打开时点「重新打开」。项目移走时在原记录点「重新定位…」选择新位置。从最近列表移除记录会保留项目文件。若欢迎窗口提示创建结果尚未确认，点「检查创建结果」。核实成功后可点「确认并打开」，也可单独「确认结果」。结果未明时保留记录并按原操作重试核对。

**多个项目**　从「文件」菜单打开另一个项目，每个项目在独立窗口工作。关闭最后一个项目会回到欢迎窗口。默认启动显示欢迎窗口，重新打开项目时恢复上次有效工作区。两项都可在「应用设置」中单独调整。

**创作和导入**　在「资产库」双击林遥进入设定编辑，或从「新建」选择角色、场景、道具。「导入」可预览 UTF-8 原文或逐项导入多张图片。「资产管理」提供完整列表、版本、受控预览和当前画格手修稿追加。关闭时选择「暂存草稿」，重开后从项目概览恢复。项目有未交付的候选登记时，在「待核对操作」核实候选号后点「我已核对」。

**增量更新**　在「体验示例项目」勾选「从林遥换装前开始，练习增量更新」。修改林遥的袖章，从影响清单创建重绘甲、仅替换乙上格的联合计划。核对保留的下格后，可将两页重新导出。参见[五段连续操作](./docs/development/integration-02-manual.md)与[联合验收和截图](./docs/development/integration-02-incremental-update.md)。

**离线生成与排版**　在示例项目的资产库双击分镜「回声」，点「生成画格」，选择场景、补充提示词并预览。确认后从「核对并采用」进入审核，采用后才能打开正式画格。左侧「排版」可新建漫画页面，选用画格、保存页稿、调整页序并导出 PNG。示例前两页有待处理影响，初次体验成品导出可只选自己新增且预检通过的页面。新窗口默认使用本地模拟，无需密钥。详情见[五条人工验收路径](./docs/development/integration-01-manual.md)和[正式装配与实窗记录](./docs/development/integration-01-workbench-generation.md)。

**百炼单图生成**　在欢迎窗口的「应用设置」或项目「设置」点「配置 AI 服务」，选「真实服务」。保存 HTTPS 服务根地址和模型后，单独保存凭据。回到项目生成页，从「服务与模型」测试连接并选用。只发送预览里的文字，不上传参考图。每次真实生成都要单独确认，可能产生费用。详情见[两次生成的人工验收路线](./docs/development/integration-03-manual.md)和[服务协议、安全与恢复记录](./docs/development/integration-03-real-generation.md)。

- [UI-01 正式工作台与模块 A 联合验收](./docs/development/ui-01-integration.md) · [本轮双主题截图包](./docs/development/ui-01-integration/PanelWeft-UI01-A-screenshots.zip)

- [欢迎窗口与依赖关系实窗复测](./docs/development/ui-01-finish.md) · [UI-01B 工具面板与实窗验收](./docs/development/ui-01b-workbench.md) · [工作台交互规范](./docs/design/ui-guidelines.md) · [UI 开发指南](./docs/development/ui-design-guidelines.md) · [UI-01 项目生命周期](./docs/development/ui-01-workspace-lifecycle.md)
- [D5～D6 运行记录与《潮汐邮局》实窗演示](./docs/development/d5-d6-core.md) · [增量更新](./docs/development/update-plan.md) · [历史与版本比较](./docs/development/version-comparison.md)
- [模块交接、联调条件与排期](./docs/development/module-integration-status.md) · [候选事务与百炼准备](./docs/development/candidate-integration.md)
- [D1～D2 公共能力](./docs/development/d1-d2-core.md) · [D3～D4 业务服务](./docs/development/d3-d4-core.md) · [工程初始化](./docs/development/project-initialization.md)

### 三级验证

1. **本地自测**　开发者先测所改模块，推送评审前在根目录运行 `clean verify`。
2. **自动双平台**　每个 PR 和每次推送到 `main` 时，[PanelWeft build](./.github/workflows/build.yml) 在 Ubuntu、Windows 上验证完整工程。
3. **手动三平台**　D4、D7、D10 由组长在 Actions 手动运行同一工作流，增加 macOS ARM64。遇托管容量不足时按[同提交补验流程](./docs/development/project-initialization.md#ci)记录云端取消和本地结果。

D11 仍须在 Windows 11 x86-64 和 macOS Apple Silicon 实机打包、运行并双向移交项目，详见[验收任务书](./docs/development/development-acceptance-plan.md#pr)。

## 首版开发基线 v1.1

[PR #10](https://github.com/kele-buding/PanelWeft/pull/10) 合并后执行[正式设计、测试分册及 Word 交付件](./docs/detailed-design/README.md)。三人按 3、2、2 分担七项独立业务功能。共 82 张卡，221 人时，另留 43 人时。D7 验断网手修和模拟生成，D10 验全部 P0，D11 交付。

- [范围对照与工时依据](./docs/development/release-scope-review.md)含[扩展任务池](./docs/development/release-scope-review.md#pool)和[外部条件](./docs/development/release-scope-review.md#review)。
- [分阶段开发与验收任务书](./docs/development/development-acceptance-plan.md)可按[每日分工](./docs/development/development-acceptance-plan.md#daily)或[需求与用例](./docs/development/development-acceptance-plan.md#trace)查任务。
- [设计与测试变更记录](./docs/development/design-test-revisions.md)列出契约行为修订、验收差异及原用例的延期部分。

## 软件设计

当前需求以 [SRS v1.2](./02-小组文档资料/01%20需求/PanelWeft_软件需求规格说明书.docx) 为准。三人协作沿用[概要设计 v1.1](./docs/software-architecture-design-v1.0.md)，公共接口联合评审已完成。概要与契约 Markdown 沿用 v1.0 文件名，保留已有链接与声明校验路径。

- [概要设计 Word 版](./02-小组文档资料/02%20详细设计/PanelWeft_软件概要设计说明书.docx) 按课程模板排版。
- [公共接口契约说明书 v1.1](./docs/design/public-interface-contract-v1.0.md) 给出 Java 签名、数据约束、联合时序和验收场景，可[按 PI 编号查方法](./docs/design/public-interface-contract-v1.0.md#12-需求追踪)。
- [公共接口需求清单确认版](./docs/design-preparation/public-interface-requirements.md) 记录 35 项能力、原报告来源、R1～R9 决议和待验证事项。
- [设计准备任务书](./docs/design-preparation/design-preparation-taskbook.md) 说明两位模块负责人的交付要求。

## 需求分析与项目资料

- [项目简介](./docs/PanelWeft_项目简介.md) 介绍功能范围、使用场景和待验证的设想。
- [前期调研与立项依据](./docs/PanelWeft_前期调研与立项依据.md) 提供调研结论，也可下载 [Word 版](./docs/PanelWeft_前期调研与立项依据.docx)。
- [需求分析任务清单](./docs/PanelWeft_需求分析任务清单.md) 列出三人的分工、进度安排和交付要求。
- [提交包模板](./docs/提交包模板.rar) 包含需求规格说明书模板、项目评审要求及后续阶段的交付模板。
