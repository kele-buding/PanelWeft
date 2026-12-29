# PanelWeft

PanelWeft 是一个面向小说漫画化的 AI 创作资产管理平台。项目计划记录角色设定、脚本、分镜和画格之间的依赖关系，以及每次创作所用的具体版本。

例如，角色的袖章从圆形改成菱形后，创作者可以查出哪些画格沿用了旧设定，再逐一决定保留、修改或重新生成。

## 工程启动

使用 JDK 21，在根目录运行 `./mvnw clean verify`，再运行 `java --module-path app/target/lib --add-modules javafx.controls,org.slf4j -jar app/target/panelweft.jar`。Windows 使用 `.\mvnw.cmd clean verify`。

在「项目」页输入名称、选择空目录完成创建，再从最近项目中打开。也可以直接打开包含 `panelweft.sqlite` 的目录。右下角「核对操作」按原操作号查询未交付结果。

打开项目后，在「影响清单」勾选成稿的变更原因，点「更新预案」选择引用版本和等待关系。右击项目资源可查看历史、切版和对照。编辑器、候选审核和成品导出仍待 A、B 接入。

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
