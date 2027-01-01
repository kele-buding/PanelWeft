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
