# PanelWeft

PanelWeft 是一个面向小说漫画化的 AI 创作资产管理平台。项目计划记录角色设定、脚本、分镜和画格之间的依赖关系，以及每次创作所用的具体版本。

例如，角色的袖章从圆形改成菱形后，创作者可以查出哪些画格沿用了旧设定，再逐一决定保留、修改或重新生成。

## 工程启动

使用 JDK 21，在根目录运行 `./mvnw clean verify`，再运行 `java --module-path app/target/lib --add-modules javafx.controls -jar app/target/panelweft.jar`。Windows 使用 `.\mvnw.cmd clean verify`。

当前可启动 JavaFX 工作台外壳。编辑、生成和输出服务仍待接入。模块边界、测试替身和 A/B 独立测试命令见[工程初始化说明](./docs/development/project-initialization.md)。

## 首版开发计划（待组长审核）

本轮保留七项主要功能，按三人共 264 人时重排。下列文档为评审稿。审核前仍以[正式设计与测试分册](./docs/detailed-design/README.md)及冻结契约为准。

- [范围对照与工时依据](./docs/development/release-scope-review.md)含[扩展任务池](./docs/development/release-scope-review.md#pool)和[组长待审清单](./docs/development/release-scope-review.md#review)。
- [分阶段开发与验收任务书](./docs/development/development-acceptance-plan.md)可按[每日分工](./docs/development/development-acceptance-plan.md#daily)或[需求与用例](./docs/development/development-acceptance-plan.md#trace)查任务。
- [设计与测试修订稿](./docs/development/design-test-revisions.md)列出契约行为提案、验收差异及原用例的延期部分。

## 软件设计

当前需求以 [SRS v1.1](./02-小组文档资料/01%20需求/PanelWeft_软件需求规格说明书.docx) 为准。三人协作沿用[概要设计 v1.0](./docs/software-architecture-design-v1.0.md)，公共接口联合评审已完成。

- [概要设计 Word 版](./02-小组文档资料/02%20详细设计/PanelWeft_软件概要设计说明书.docx) 按课程模板排版。
- [公共接口契约说明书 v1.0](./docs/design/public-interface-contract-v1.0.md) 给出 Java 签名、数据约束、联合时序和验收场景，可[按 PI 编号查方法](./docs/design/public-interface-contract-v1.0.md#12-需求追踪)。
- [公共接口需求清单确认版](./docs/design-preparation/public-interface-requirements.md) 记录 35 项能力、原报告来源、R1～R9 决议和待验证事项。
- [设计准备任务书](./docs/design-preparation/design-preparation-taskbook.md) 说明两位模块负责人的交付要求。

## 需求分析与项目资料

- [项目简介](./docs/PanelWeft_项目简介.md) 介绍功能范围、使用场景和待验证的设想。
- [前期调研与立项依据](./docs/PanelWeft_前期调研与立项依据.md) 提供调研结论，也可下载 [Word 版](./docs/PanelWeft_前期调研与立项依据.docx)。
- [需求分析任务清单](./docs/PanelWeft_需求分析任务清单.md) 列出三人的分工、进度安排和交付要求。
- [提交包模板](./docs/提交包模板.rar) 包含需求规格说明书模板、项目评审要求及后续阶段的交付模板。
