# D3 图片准备、读取与发布复验

对应 [CORE-S2-01](development-acceptance-plan.md#core-s2-01) 的 A05、A09、C11、N09 与 PI-05、PI-07、PI-12、PI-33。另记录 CORE-S2-04 的输出平台接入。依据[核心详细设计 §4.7、§6.2、§6.4](../detailed-design/core/detailed-design.md)及[原始用例](../detailed-design/core/verification-and-plan.md)。本文仅记录本轮可独立复验的范围，保留联合验收状态。

## 资源从准备到正式版本

1. A 用文件选择器取得授权文件，按同一批号、同一种新建类型串行处理。每项单独调用 `ResourceService.prepare`。它把输入流式写入项目 `tmp`，检查真实格式、完整性和尺寸，在后台试解码 PNG 或 JPEG。扩展名不匹配时，由 A 提示并在 `ImportImage.formatSeen` 携带确认。
2. `ResourceOperations` 按项目串行复核同 SHA-256 的原件。复用前先取得短期 READ 保护，再在数据库事务外逐字节比较。新图用独立 UUID 发布到 `resources/<uuid>`，复核摘要后才登记准备。每次成功各有一个 `PreparationId`，同图可以共享 `ResourceId`。
3. 每项使用独立操作号调用 `importImage`。受理时登记在途占用并锁住当前准备，提交时在同一 SQLite 事务内绑定版本、登记回执、消费准备并解除占用。正式业务回滚则保留原件并恢复准备。明确取消时调用 `release`，重复调用无副作用。未决操作返回 `RESOURCE_BUSY`，按原操作键查询，禁止换键重投。
4. 手修画格带原版本、引用修订、图片和准备号保存。草稿以草稿 ID、编辑序号和资源绑定持久保护，重开无需旧准备号。新版本保留旧原件。同图且内容无变化只结清本次准备。
5. A、B 用 `acquire` 取单次流，依次关闭流和 `ImageHandle`。导出先由 B 调用 `freezeExport`，每张图携带同一快照的租约，最后在 `finally` 内调用 `releaseExport`。读失败经独立核实维护可用性和失效轮次。预算不足不标为损坏。

Core 第 4 版迁移由 `ResourceLedger` 增加 `resource`、`preparation`、`import_batch`、`resource_hold` 和隔离记录 `resource_guard`，在版本中绑定资源，并在操作中增加批号、资源号、准备号。SQLite 仅保留元数据和占用。重开先校验一致性，恢复可证明已回滚的本地受理，再解除旧会话的读取、导出和未锁定准备。遇到未核清的隔离记录拒写。发布后、元数据提交前崩溃可能遗留无主文件，本阶段保留现场，不按文件名或年龄删除。

## 解码与资源上限

`ResourceFiles` 在像素分配前检查文件头、位深、布局和尺寸。单边最多 16,384 像素，总计最多 3,200 万像素。当前实现另限编码文件 128 MiB，JPEG 文件头扫描至多 1 MiB，支持 8 位 SOF0、SOF1、SOF2。PNG 核对分块 CRC 与结尾，JPEG 核对 EOI，解码器告警按异常处理。

`DecodeBudget` 在进程内共享，默认取 256 MiB 与 JVM 最大堆四分之一中的较小值。按对齐后的两份源行、每像素额外 8 字节、两份编码字节和 8 MiB 工作区估算，超额立即返回。准备单图超限为 `INVALID_ARGUMENT`，已有原件超预算或并发余量不足为 `RESOURCE_BUSY`。每个工作台有 2 个图片工作线程和 64 项队列。预览与缩略图当前按需生成，每次核实原件。跨请求缓存会增加占用和失效风险，待 A、B 实测重复读取成本后再决定。预留值是并发控制估算，不能据此推算 JVM 的实测驻留内存。

## 输出和凭据

- `OutputPlatform` 只接受项目导出区或主窗口显式授权的外部目录，拒绝项目内部、其他项目、链接别名和非 PNG 目标。B 写入本次空暂存文件，负责 PNG 回读和覆盖确认。平台复核授权目录、目标与暂存文件的身份和摘要，已有文件采用同卷原子替换，新文件采用硬链接的排他创建。文件系统能力不足时拒写或保留待核对结果。
- `OutputFiles` 同样用于应用中的受管原件。macOS 对路径拼写统一 NFC。Windows 使用 [GetFileInformationByHandle](https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-getfileinformationbyhandle) 返回的[卷序列号、文件索引、属性和链接数](https://learn.microsoft.com/en-us/windows/win32/api/fileapi/ns-fileapi-by_handle_file_information)，拒绝重解析点。目标为本地 NTFS，网络卷和不提供稳定文件标识的卷尚未验证。
- 每项输出在本机索引目录的 `output-recovery` 下留有授权记录和独占标记。重开并再次授权目录后，`OutputLock` 跳过其他实例仍持有的记录，清理经核实的中断暂存。证据损坏、身份变化或目标不明时保留现场，恢复过程不会自动发布。外部进程刻意在最后一次检查和系统替换调用之间更换目标的竞态仍需平台专项验证。
- 发布时按目录身份和规范化名称在目标旁排他创建标记，取得后重验覆盖条件。多个工作台即使索引不同也互斥。恢复时只移除日志中的身份和随机标识均匹配的标记。创建后、日志落盘前强杀可能遗留无法证明归属的标记，此时停止发布并保留现场。Unix 在授权期保留只读文件句柄以避免 inode 重用。重开后未封存的暂存需要匹配文件身份及扩展属性，卷不支持时保留待核对。
- app 通过 JNA 5.17.0 直接调用 [Windows Credential Manager](https://learn.microsoft.com/en-us/windows/win32/api/wincred/nf-wincred-credwritew) 与 [macOS Keychain](https://developer.apple.com/documentation/security/keychain-services)。沿用 Java 21，避免命令行传密钥。按 [JNA 许可](https://github.com/java-native-access/jna/blob/5.17.0/LICENSE) 选择 Apache-2.0，打包时保留许可声明。凭据按服务 ID 和 HTTPS 接收端隔离，接管或借用的字符数组在结束时清零。不可用时禁止明文回退。此次只试装端口，服务配置与真实外发未启用。

## 可重复验证

使用 JDK 21，从仓库根目录执行下列命令。无显示环境可为进程设置 `JAVA_TOOL_OPTIONS=-Djava.awt.headless=true`。

```sh
./mvnw -pl core,app -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=ResourceOperationsTest,NativeCredentialStoreTest,OutputPlatformTest,PageOutputTest test
```

2026-12-26 在 macOS 27.2.1 arm64、Microsoft JDK 21.0.12 上执行，以下 29 项均通过，0 跳过。计数包含与页版任务共享的测试。

| 测试类 | 项数 | 核实内容 |
| --- | ---: | --- |
| ResourceOperationsTest | 8 | 并发同图、独立准备、原键重放、事务回滚、受理中断、草稿手修、历史读、损坏与超限、额度归还、批量导入 |
| NativeCredentialStoreTest | 3 | 本机动态符号解析、隔离、借用清零、失效和不可用处理。读写只用测试范围内的内存后端 |
| OutputPlatformTest | 11 | 他项目与硬链接、同名换件、跨实例占用、损坏记录、中断发布后的双链接、双 JVM 互斥、陌生标记、时间变化及身份重用 |
| PageOutputTest | 7 | 正式工作台运行时、页号与格位快照、问题复核、缺图、输出授权、重开恢复、关闭失败后的旧会话可用性 |

`fiftyImageBatchCreatesIndependentVersionsAndDeduplicatesOnlyTheFiles` 预先生成 50 张 40×20 PNG，首像素以序号模 10 赋色。计时包括串行准备和正式提交，排除样本生成。一轮实测 366.85 ms，逻辑预留峰值 8,401,578 字节，10 个资源、50 个版本、50 份已消费准备、0 个残留临时占用。小图样本用于复现去重和记账行为，不代表大图或整机性能验收。

U14、J09、J10、J23、J24、Q06 仍须与 A、B 补测候选保护、真实进程断点、工作台切页及取消期间的 FX 心跳、脚本和网络观测、真实导出回读。Windows NTFS、打包后的两端系统凭据授权、换钥、删除、重启复用仍须另行留证。本轮未读取系统内真实密钥，也未向外部模型接口发送请求。
