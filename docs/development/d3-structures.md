# D3 草稿、整书和编排接入示例

CORE-S2-02 对应 [PI-10、PI-11、PI-13、PI-14](../design/public-interface-contract-v1.0.md) 和[组长详细设计 §3.1、§4.6](../detailed-design/core/detailed-design.md)。下面的示例都经过真实 SQLite 项目及公共服务，测试里的等待只用于非 FX 线程。

## 运行示例

在仓库根目录使用 JDK 21 和 Maven Wrapper。Windows 使用 `.\mvnw.cmd`。

```sh
./mvnw -pl app -am test -Dtest=DraftOperationsTest,StructureOperationsTest,DemoProjectTest,ResourceOperationsTest -Dsurefire.failIfNoSpecifiedTests=false
```

| 要验证的流程 | 可直接运行的源码 | 预期结果 |
| --- | --- | --- |
| 临时对象首存、同名独立稿、重开恢复 | [DraftOperationsTest](../../core/src/test/java/org/panelweft/core/DraftOperationsTest.java) 的 `successAdvancesOnlySubmittedSequenceAndNeverOverwritesTheNextEdit` | 第 8 次正式保存后，第 9 次稿仍然存在。用恢复的基准继续保存，原资产得到第 2 版 |
| 暂存迟到、明确放弃、嵌套成员交接 | 同文件的 `DelayedFirstWrite`、`firstBookSaveRebindsNewChaptersAndCarriesOmittedOnesAsRemovals` 和 `shotHandoffBindsByLocalAndRequiresFreshUsageBeforeRemovingANewShot` | 控制两次提交的执行顺序，检查过期稿拒绝、新稿保留、成员身份以及待核对移除项 |
| 整书导入、单章修改、切版及恢复 | [StructureOperationsTest](../../core/src/test/java/org/panelweft/core/StructureOperationsTest.java) 前两例 | 源文逐字保留。只改一章时新增一个章版和一个书版。历史组合仍能回读，单独切书不移动章指针 |
| 全局镜序、按脚本版筛选、批量回滚 | 同文件的 `filteredOrderProtectsExactScriptVersionAndUnselectedPositions` 和 `anInterruptionAfterSeveralMembersLeavesNeitherABookNorAnOrder` | 仅交换命中槽位。更正脚本后旧修订被拒。完成第二项时注入故障，重开后无孤章、孤镜或错误顺序 |
| 手修原图暂存及释放 | [ResourceOperationsTest](../../core/src/test/java/org/panelweft/core/ResourceOperationsTest.java) 的 `protectedDraftSurvivesReleaseAndCannotBeUsedByAnotherEditor` | 释放准备后原稿仍受保护，其他编辑器不能借用 |
| 页面首存、页序交错 | [DemoProjectTest](../../app/src/test/java/org/panelweft/app/DemoProjectTest.java) 的 `pageContentAndOrderDraftsReopenOnTheNewBasesWithoutLosingNewerText` | 新页与页序各自改绑。重开后可按原身份继续提交，调序不增页版 |

## A、B 共用的交接流程

1. 为每个编辑对象分配稳定的 `DraftId`。首次编辑、撤销和重做均使用递增序号。A 的整书内各章、镜序内各镜另持稳定的 `local`。B 的页面正文、换图和页序各用独立的稿号。
2. 自动保存时冻结完整的 `Edit` 并调用异步 `DraftService.put(session, mark, edit)`。允许未填标题、空白文本、空格位。界面按当前会话、稿号与序号核对回调，避免迟到结果覆盖新输入。手修图暂存成功后，持久稿只保留资源号，按同稿保护继续提交时清空准备号。
3. 第 8 次正式保存把相同的 `DraftMark` 放入 `Write.submitted`，无需等待暂存。第 9 次仍可继续输入。若第 9 次已暂存，成功事务只清到 8 并更新第 9 次的基准。若第 9 次仍在队列，Core 核对同一会话、稿号、编辑依据与已提交操作。依据不明时保留内存输入并核对。纯内存中的第 9 次由编辑器先按回执的 `Binding.local` 和 `structureRevision` 更新基准，再暂存。
4. 正式结果未知时以原操作键查 `AssetCommandService.receipt`。成功后按身份应用结果，再确认交付。恢复时先核对未交付操作，再用 `DraftService.list`、`read` 读取并比较基准。已恢复稿仍标为未保存。只在用户明确放弃后调用 `discard`，下次新建编辑会话分配新稿号。

A 在确认 UTF-8 导入后传去开头 BOM 的源文。首导区间按 Java UTF-16 下标连续覆盖全文，不能切断代理对或 CRLF。修改一章时仍用 `saveNovel` 提交完整章序，带当前书版、各章编辑依据和确认移除集合，省略源文与原始区间。只调序可复用书中锁定的历史章版。改字或主动更换用版时需核对独立章的当前版，冲突后由用户对照差异再提交。

分镜全序取自 `order(query, SHOTS)`。A 首版在全序视图调序，脚本筛选只读。新分镜经 `saveShots` 登记，已编排分镜可用普通正文保存。新镜交接后若下一稿已将其移除，先按正式身份查使用位置并重新确认，再以新序号提交。B 的新页首存取页序修订，既有页改用页面与引用修订。页序变更独立提交完整成员列表。

## 生成原创演示项目

[DemoProject](../../app/src/test/java/org/panelweft/app/DemoProject.java) 仅放在测试源码中。显式运行后会在本机最近项目中登记新项目。目标必须是尚不存在的目录，父目录应已存在。每次使用不同目标，业务内容和关系可复现，正式身份及时间由运行时生成。

```sh
./mvnw -pl app -am package
java -Djava.awt.headless=true -cp 'app/target/test-classes:app/target/classes:app/target/lib/*' org.panelweft.app.DemoProject '潮汐邮局-演示'
```

Windows 的类路径分隔符使用分号。样例含《潮汐邮局》三章、两个角色、两处场景、两件道具、一份脚本、三个分镜、一张参考图、三格画稿与两页漫画。图像由离线程序绘制，不调用模型。打开项目后，从乙页追溯上格甲与下格丁，两条路径都到林遥第 1 版的圆形袖章。当前第 2 版改用菱形。丁已记录保留旧版的理由，乙仍可查看两条路径。丙使用的道具「潮信」已停用，历史引用仍可追溯。样例不含生成任务、付费调用或外部凭据。
