package org.panelweft.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftId;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PageOrder;
import org.panelweft.api.PageRange;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.TextContent;
import org.panelweft.api.Topic;
import org.panelweft.api.Use;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.api.Write;
import org.panelweft.editor.model.LinkSlot;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ShotFilterMatch;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.editor.service.ShotFilterMatcher;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.ProjectFlowDouble;
import org.panelweft.editor.support.ScriptSaveFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

/** A-DD-T27 / T28 / T29 / T33: shots, whole order, read-only filter, dual drafts. */
@Timeout(15)
class ShotEditorControllerTest {
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final org.panelweft.api.Session session = fixture.reset();
    private final ScriptSaveFlowDouble flows = new ScriptSaveFlowDouble(null, null);
    private final StructuredDraftDouble drafts = new StructuredDraftDouble();
    private final ProjectFlowDouble projects = new ProjectFlowDouble();
    private final ManualUiScheduler ui = new ManualUiScheduler();

    private ShotEditorController open(Ref exact) {
        var controller = ShotEditorController.open(session, exact, flows, flows, flows, drafts, projects, ui,
                () -> true, null);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    private static <T> Result<T> join(CompletionStage<Result<T>> stage) {
        return stage.toCompletableFuture().join();
    }

    private Ref seedShot(String name, String desc, String action, String dialogue, List<Link> links) {
        return flows.seed(Kind.SHOT, name, new TextContent(desc, action, dialogue), links);
    }

    private Link scriptLink(Ref script) {
        return new Link(script, Use.SCRIPT, "script", null, null, null);
    }

    @Test
    void generationUsesTheSelectedPublishedVersionAndNeverAnAutosavedDraft() {
        var original = seedShot("进站", "闸机", "", "", List.of());
        var second = seedShot("检票", "检票口", "", "", List.of());
        flows.setShotOrder(List.of(original, second));
        var controller = open(original);
        assertEquals(original, controller.generationSource().value());
        var row = controller.state().selectedLocal();
        assertEquals(Status.OK, controller.onDescriptionChanged(row, "检票口特写").status());
        ui.fireAll();
        assertNotNull(drafts.stored(row));
        assertTrue(controller.generationSource().problem().message().contains("先保存"));
        controller.selectRow(controller.state().rows().getLast().local());
        assertEquals(second, controller.generationSource().value());
        controller.selectRow(row);
        assertEquals(Status.OK, join(controller.save()).status());
        var published = flows.current(original.asset());
        assertNotEquals(original, published);
        assertEquals(published, controller.generationSource().value());
        assertEquals(Status.OK, controller.addShot().status());
        assertEquals(Status.FAILED, controller.generationSource().status());
        controller.close();
        var history = open(original);
        assertTrue(history.readOnly());
        assertEquals(original, history.generationSource().value());
        history.close();
    }

    @Test
    void newShotsEnterGlobalOrderAndSaveBindsFormalRefs() {
        Ref scriptV1 = flows.seedScript("第一话 初到", "剧情", "", "", List.of());
        Ref scriptV2 = flows.revise(scriptV1, "第一话 初到", new TextContent("剧情二", "", ""), List.of());
        Ref character = flows.seedText(Kind.CHARACTER, "小安", "圆形");
        Ref scene = flows.seedText(Kind.SCENE, "旧车站", "雨棚");
        Ref image = flows.seedImage("素材图");

        var controller = ShotEditorController.newOrderDraft(session, new DraftId(UUID.randomUUID()), flows, flows,
                flows, drafts, projects, ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        assertEquals(1, controller.state().rows().size());
        DraftId firstLocal = controller.state().rows().getFirst().local();
        assertEquals("新分镜", controller.state().rows().getFirst().name());
        ui.fireAll();
        assertInstanceOf(ShotOrder.class, drafts.stored(controller.orderDraftId()).edit());

        // Three new rows: one completely blank content, one with dialogue/refs/script historical version.
        assertEquals(Status.OK, controller.addShot().status());
        assertEquals(Status.OK, controller.addShot().status());
        assertEquals(3, controller.state().rows().size());
        DraftId blankLocal = controller.state().rows().get(1).local();
        DraftId richLocal = controller.state().rows().get(2).local();
        assertEquals(Status.OK, controller.onNameChanged(firstLocal, "进站").status());
        assertEquals(Status.OK, controller.onNameChanged(blankLocal, "候车").status());
        assertEquals(Status.OK, controller.onNameChanged(richLocal, "检票").status());
        assertEquals(Status.OK, controller.onDescriptionChanged(richLocal, "站台检票口").status());
        assertEquals(Status.OK, controller.onActionChanged(richLocal, "递票").status());
        assertEquals(Status.OK, controller.onDialogueChanged(richLocal, "小安：请出示车票。").status());
        assertTrue(controller.state().row(blankLocal).blank(), "全空正文显示待补充但仍可保存");
        assertEquals(Status.OK, join(controller.setScriptRef(richLocal, scriptV1)).status(), "脚本可引用历史版");
        assertEquals(Status.OK, join(controller.addReference(richLocal, character, Use.CHARACTER, "主角")).status());
        assertEquals(Status.OK, join(controller.addReference(richLocal, image, Use.MATERIAL)).status());
        assertEquals(Status.FAILED, join(controller.addReference(richLocal, character, Use.MATERIAL)).status(),
                "MATERIAL 不能指向角色");
        assertEquals(Status.FAILED, join(controller.setScriptRef(richLocal, character)).status(),
                "脚本关联必须指向脚本版本");

        // Move selected (third) row to first, cancel restores, then move again and save.
        controller.selectRow(richLocal);
        assertEquals(Status.OK, controller.moveUp(richLocal).status());
        assertEquals(Status.OK, controller.moveUp(richLocal).status());
        assertEquals(List.of(richLocal, firstLocal, blankLocal),
                controller.state().rows().stream().map(ShotRow::local).toList());
        assertEquals(richLocal, controller.state().selectedLocal(), "移动保持选中");
        assertEquals(Status.OK, controller.cancelReorder().status());
        assertEquals(List.of(firstLocal, blankLocal, richLocal),
                controller.state().rows().stream().map(ShotRow::local).toList());
        assertEquals("小安：请出示车票。", controller.state().row(richLocal).dialogue(), "取消调序保留正文");
        assertEquals(Status.OK, controller.moveUp(richLocal).status());
        assertEquals(Status.OK, controller.moveUp(richLocal).status());

        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        ShotOrder submitted = flows.shotOrders.getLast();
        assertNull(submitted.filterScript());
        assertTrue(submitted.removed().isEmpty());
        assertEquals(3, submitted.members().size());
        assertEquals(3, saved.value().versions().size(), "三个新分镜各获绑定");
        // Blank content row saves with empty text and non-blank name.
        ShotRow blankRow = controller.state().row(blankLocal);
        assertFalse(blankRow.isNew(), "回执绑定正式身份");
        assertNotNull(blankRow.assetId());
        assertEquals("候车", blankRow.name());
        assertTrue(((TextContent) flows.contentOf(blankRow.base())).text().isEmpty());
        // Script association keeps the exact historical version and other references exact versions.
        ShotRow richRow = controller.state().row(richLocal);
        List<Link> savedLinks = flows.linksOf(richRow.base());
        assertTrue(savedLinks.stream().anyMatch(l -> l.use() == Use.SCRIPT && l.input().equals(scriptV1)
                && "script".equals(l.position())));
        assertFalse(savedLinks.stream().anyMatch(l -> l.use() == Use.SCRIPT && l.input().equals(scriptV2)));
        assertTrue(savedLinks.stream().anyMatch(l -> l.use() == Use.CHARACTER && l.input().equals(character)));
        assertTrue(savedLinks.stream().anyMatch(l -> l.use() == Use.MATERIAL && l.input().equals(image)));
        assertTrue(savedLinks.stream().anyMatch(l -> l.use() == Use.SCENE || l.use() == Use.PROP) == false);
        // Order: rich, first, blank as submitted.
        List<AssetId> order = flows.shotOrder().members();
        assertEquals(List.of(richRow.assetId(), controller.state().row(firstLocal).assetId(),
                blankRow.assetId()), order);
        assertFalse(controller.dirty());
        assertEquals(richLocal, controller.state().selectedLocal(), "保存后选中保持");

        controller.close();
        var reopened = open(flows.current(richRow.assetId()));
        assertEquals(3, reopened.state().rows().size());
        assertEquals(List.of("检票", "进站", "候车"),
                reopened.state().rows().stream().map(ShotRow::name).toList(), "重开编号连续");
        assertEquals("小安：请出示车票。", reopened.state().rows().getFirst().dialogue());
        assertEquals("检票", reopened.state().selectedRow().name());
        assertFalse(reopened.dirty());
        reopened.close();
    }

    @Test
    void contentEditUsesSeparateDraftAndReorderOnlyAddsNoVersion() {
        Ref s1 = seedShot("进站", "闸机", "刷卡", "小安：快点。", List.of());
        Ref s2 = seedShot("检票", "检票口", "递票", "", List.of());
        Ref s3 = seedShot("上车", "站台", "上车", "", List.of());
        flows.setShotOrder(List.of(s1, s2, s3));
        long orderRevision = flows.shotOrder().revision();
        int v1Count = flows.versionCount(s1.asset());
        int v2Count = flows.versionCount(s2.asset());
        int v3Count = flows.versionCount(s3.asset());

        var controller = open(s1);
        DraftId row2 = controller.state().rows().get(1).local();
        controller.selectRow(row2);
        assertEquals(Status.OK, controller.onDialogueChanged(row2, "小安：票呢？").status());
        ui.fireAll();
        // Existing content edit stages a separate AssetEdit draft, not the order draft.
        Draft contentDraft = drafts.stored(row2);
        assertNotNull(contentDraft);
        AssetEdit edit = assertInstanceOf(AssetEdit.class, contentDraft.edit());
        assertEquals(Kind.SHOT, edit.kind());
        assertEquals(s2, edit.base());
        assertNull(drafts.stored(controller.orderDraftId()), "仅内容编辑不写编排草稿");
        assertEquals(Status.OK, join(controller.save()).status());
        ShotOrder submitted = flows.shotOrders.getLast();
        assertEquals(orderRevision, submitted.revision());
        assertEquals(3, submitted.members().size());
        assertNotNull(submitted.members().get(1).edit());
        assertNull(submitted.members().get(0).edit());
        assertNull(submitted.members().get(2).edit());
        assertEquals(1, flows.versionCount(s2.asset()) - v2Count);
        assertEquals(v1Count, flows.versionCount(s1.asset()));
        assertEquals(v3Count, flows.versionCount(s3.asset()));
        assertEquals(orderRevision, flows.shotOrder().revision(), "仅内容修改不推进编排修订");
        assertFalse(controller.dirty());

        // Reorder only: complete ShotOrder draft with filterScript=null; no content versions added.
        DraftId row1 = controller.state().rows().get(0).local();
        controller.selectRow(row1);
        assertEquals(Status.OK, controller.moveDown(row1).status());
        ui.fireAll();
        Draft orderDraft = drafts.stored(controller.orderDraftId());
        assertNotNull(orderDraft);
        ShotOrder staged = assertInstanceOf(ShotOrder.class, orderDraft.edit());
        assertNull(staged.filterScript());
        assertEquals(3, staged.members().size());
        assertEquals(List.of(row2, row1, controller.state().rows().get(2).local()),
                controller.state().rows().stream().map(ShotRow::local).toList());
        assertEquals(row1, controller.state().selectedLocal(), "调序保持选中");
        assertEquals(Status.OK, join(controller.save()).status());
        assertEquals(orderRevision + 1, flows.shotOrder().revision());
        assertEquals(2, flows.versionCount(s2.asset()), "纯调序不增内容版");
        assertEquals(v1Count, flows.versionCount(s1.asset()));
        assertEquals(v3Count, flows.versionCount(s3.asset()));
        assertEquals(List.of(s2.asset(), s1.asset(), s3.asset()), flows.shotOrder().members());
        controller.close();

        var reopened = open(flows.current(s2.asset()));
        assertEquals(List.of("检票", "进站", "上车"),
                reopened.state().rows().stream().map(ShotRow::name).toList(), "重开编号连续");
        assertEquals("小安：票呢？", reopened.state().row(reopened.state().rows().getFirst().local()).dialogue());
        assertEquals("小安：快点。", ((TextContent) flows.contentOf(s1)).dialogue(), "未选格内容不变");
        reopened.close();
    }

    @Test
    void filterShowsOnlyHitsAndBlocksAllWritesUntilCleared() {
        Ref script = flows.seedScript("第一话", "剧情", "", "", List.of());
        Ref otherScript = flows.seedScript("第二话", "剧情", "", "", List.of());
        Ref s1 = seedShot("甲", "一", "", "甲对白", List.of(scriptLink(script)));
        Ref s2 = seedShot("乙", "二", "", "乙对白", List.of(scriptLink(otherScript)));
        Ref s3 = seedShot("丙", "三", "", "丙对白", List.of(scriptLink(script)));
        Ref s4 = seedShot("丁", "四", "", "", List.of());
        flows.setShotOrder(List.of(s1, s2, s3, s4));
        long orderRevision = flows.shotOrder().revision();
        int writesBefore = flows.writes.size();

        var controller = open(s1);
        var filtered = join(controller.setFilterScript(script));
        assertEquals(Status.OK, filtered.status(), String.valueOf(filtered.problem()));
        ShotFilterMatch match = filtered.value();
        assertTrue(match.valid());
        assertEquals(orderRevision, match.orderRevision());
        assertEquals(List.of(s1.asset(), s3.asset()), match.matches(), "只显示实际引用所选脚本版的分镜");
        assertEquals(List.of("甲", "丙"),
                controller.state().visibleRows().stream().map(ShotRow::name).toList());
        assertEquals(4, controller.state().rows().size(), "全序仍保留");

        // Filtered view hides/refuses every write path.
        DraftId row1 = controller.state().rows().get(0).local();
        DraftId row2 = controller.state().rows().get(1).local();
        assertEquals(Status.FAILED, controller.moveUp(row2).status());
        assertEquals(Status.FAILED, controller.moveUnfiltered(0, 1).status());
        assertEquals(Status.FAILED, controller.addShot().status());
        assertEquals(Status.FAILED, controller.onDialogueChanged(row1, "筛选里改").status());
        assertEquals(Status.FAILED, join(controller.setScriptRef(row1, null)).status());
        assertEquals(Status.FAILED, join(controller.save()).status());
        assertEquals(writesBefore, flows.writes.size(), "筛选期间零写入");
        assertNull(drafts.stored(controller.orderDraftId()), "筛选不生成编排草稿");
        assertFalse(controller.dirty(), "筛选不使编辑变脏");
        assertEquals(controller.state().rows().get(0).local(), controller.state().selectedLocal(), "保留选中");

        // Clear filter and reorder in the full order: 丙 moves up twice -> 丙甲乙丁.
        controller.clearFilter();
        assertEquals(4, controller.state().visibleRows().size());
        DraftId row3 = controller.state().rows().get(2).local();
        controller.selectRow(row3);
        assertEquals(Status.OK, controller.moveUp(row3).status());
        assertEquals(Status.OK, controller.moveUp(row3).status());
        assertEquals(List.of(row3, row1, row2, controller.state().rows().get(3).local()),
                controller.state().rows().stream().map(ShotRow::local).toList());
        assertEquals(row3, controller.state().selectedLocal());
        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        ShotOrder submitted = flows.shotOrders.getLast();
        assertNull(submitted.filterScript(), "提交全序且 filterScript=null");
        assertEquals(4, submitted.members().size());
        assertEquals(List.of(s3.asset(), s1.asset(), s2.asset(), s4.asset()), flows.shotOrder().members());
        assertEquals("乙对白", ((TextContent) flows.contentOf(s2)).dialogue(), "未选格正文不变");
        assertEquals(1, flows.versionCount(s1.asset()));
        assertEquals(1, flows.versionCount(s2.asset()));
        controller.close();

        var reopened = open(flows.current(s3.asset()));
        assertEquals(List.of("丙", "甲", "乙", "丁"),
                reopened.state().rows().stream().map(ShotRow::name).toList());
        reopened.close();
    }

    @Test
    void structureConflictKeepsSelectionAndOrderAndReloadUsesNewRevision() {
        Ref s1 = seedShot("甲", "一", "", "甲", List.of());
        Ref s2 = seedShot("乙", "二", "", "乙", List.of());
        Ref s3 = seedShot("丙", "三", "", "丙", List.of());
        flows.setShotOrder(List.of(s1, s2, s3));
        int writesBefore = flows.writes.size();
        var controller = open(s1);
        DraftId row1 = controller.state().rows().get(0).local();
        DraftId row2 = controller.state().rows().get(1).local();
        DraftId row3 = controller.state().rows().get(2).local();
        controller.selectRow(row2);
        assertEquals(Status.OK, controller.moveUp(row2).status());
        assertEquals(List.of(row2, row1, row3),
                controller.state().rows().stream().map(ShotRow::local).toList());
        flows.bumpOrderRevision(); // another writer advanced the structure
        var conflict = join(controller.save());
        assertEquals(Status.CHECK, conflict.status());
        assertEquals(Code.STRUCTURE_CONFLICT, conflict.problem().code());
        assertEquals(writesBefore + 1, flows.writes.size(), "旧修订整单不写");
        assertEquals(List.of(s1.asset(), s2.asset(), s3.asset()), flows.shotOrder().members(),
                "权威顺序未被旧提交改写");
        assertEquals(List.of(row2, row1, row3),
                controller.state().rows().stream().map(ShotRow::local).toList(), "保留本地调整");
        assertEquals(row2, controller.state().selectedLocal(), "保留选中");
        assertNotNull(controller.pendingCheck());
        assertTrue(controller.dirty());
        assertEquals(SaveStatus.CHECK, controller.saveStatus());

        // Reload after conflict: local order/selection kept, new revision adopted, no auto-submit.
        var reloaded = join(controller.reloadOrderAfterConflict());
        assertEquals(Status.OK, reloaded.status(), String.valueOf(reloaded.problem()));
        assertEquals(flows.shotOrder().revision(), controller.state().orderRevision());
        assertEquals(List.of(row2, row1, row3),
                controller.state().rows().stream().map(ShotRow::local).toList(), "重读不丢本地调整");
        assertEquals(row2, controller.state().selectedLocal());
        assertNull(controller.pendingCheck());
        assertFalse(controller.state().stale());

        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        assertEquals(List.of(s2.asset(), s1.asset(), s3.asset()), flows.shotOrder().members());
        assertEquals(writesBefore + 2, flows.writes.size(), "新修订使用新操作号重新提交");
        controller.close();
    }

    @Test
    void duplicateShotNameCheckCanBeConfirmedAndCancelled() {
        Ref s1 = seedShot("检票", "一", "", "", List.of());
        flows.setShotOrder(List.of(s1));
        var controller = open(s1);
        var added = controller.addShot();
        assertEquals(Status.OK, added.status());
        DraftId fresh = added.value().local();
        controller.onNameChanged(fresh, "检票");
        var check = join(controller.save());
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.DUPLICATE_NAME, check.problem().code());
        assertFalse(check.problem().matches().isEmpty());
        controller.cancelCheck();
        assertEquals(Status.OK, controller.onNameChanged(fresh, "候车").status());
        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), saved.problem() == null ? "" : saved.problem().code() + " " + saved.problem().message());

        controller.close();
        var editor = open(flows.current(s1.asset()));
        var again = editor.addShot();
        DraftId local = again.value().local();
        editor.onNameChanged(local, "候车");
        var dup = join(editor.save());
        assertEquals(Status.CHECK, dup.status());
        assertEquals(Code.DUPLICATE_NAME, dup.problem().code());
        var confirmed = join(editor.confirmDuplicate());
        assertEquals(Status.OK, confirmed.status(), String.valueOf(confirmed.problem()));
        assertEquals(1, flows.versionCount(editor.state().row(local).assetId()));
        editor.close();
    }

    @Test
    void filterMatcherRejectsRevisionChangeAndMemberFailureWithoutPartialMatch() {
        Ref script = flows.seedScript("脚本", "剧情", "", "", List.of());
        Ref a = seedShot("甲", "一", "", "", List.of(scriptLink(script)));
        Ref b = seedShot("乙", "二", "", "", List.of(scriptLink(script)));
        Ref s0 = seedShot("零", "零", "", "", List.of());
        flows.setShotOrder(List.of(s0, a, b));
        Order snapshot = flows.shotOrder();

        // Order revision changes between the before and after reads -> STALE, no partial match.
        AtomicInteger orderReads = new AtomicInteger();
        StructureService changingOrder = new StructureService() {
            @Override public CompletionStage<Result<List<org.panelweft.api.ChapterEntry>>> chapters(Query q, Ref r) {
                return flows.chapters(q, r);
            }
            @Override public CompletionStage<Result<Receipt>> saveNovel(Write w, org.panelweft.api.NovelEdit e) {
                return flows.saveNovel(w, e);
            }
            @Override public CompletionStage<Result<Order>> order(Query q, OrderKind k) {
                Order current = flows.shotOrder();
                if (orderReads.incrementAndGet() == 1) return CompletableFuture.completedFuture(EditorResults.ok(current));
                return CompletableFuture.completedFuture(EditorResults.ok(
                        new Order(OrderKind.SHOTS, current.revision() + 1, current.members())));
            }
            @Override public CompletionStage<Result<Receipt>> saveShots(Write w, ShotOrder o) {
                return flows.saveShots(w, o);
            }
            @Override public CompletionStage<Result<Receipt>> reorderPages(Write w, PageOrder o) {
                return flows.reorderPages(w, o);
            }
        };
        var matcher = new ShotFilterMatcher(flows, changingOrder);
        var stale = join(matcher.match(snapshot, script, new Query(session, UUID.randomUUID()), null));
        assertEquals(Status.FAILED, stale.status());
        assertEquals(Code.STALE_QUERY, stale.problem().code());

        // A member detail read failure makes the whole filter unavailable (never partial).
        AssetQueryService failing = new AssetQueryService() {
            @Override public CompletionStage<Result<Batch<Summary>>> search(Window w, Filter f) {
                return flows.search(w, f);
            }
            @Override public CompletionStage<Result<Summary>> summary(Query q, AssetId asset) {
                return flows.summary(q, asset);
            }
            @Override public CompletionStage<Result<Detail>> detail(Query q, Ref exact) {
                if (exact.asset().equals(a.asset())) {
                    return CompletableFuture.completedFuture(EditorResults.failed(Code.PERSISTENCE_ERROR, "读取失败"));
                }
                return flows.detail(q, exact);
            }
            @Override public CompletionStage<Result<Batch<VersionInfo>>> versions(Window w, AssetId asset, Purpose p) {
                return flows.versions(w, asset, p);
            }
            @Override public CompletionStage<Result<ExportSnapshot>> freezeExport(Query q, PageRange r) {
                return flows.freezeExport(q, r);
            }
        };
        var failingMatcher = new ShotFilterMatcher(failing, flows);
        var failed = join(failingMatcher.match(snapshot, script, new Query(session, UUID.randomUUID()), null));
        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());

        // The normal matcher returns ordered hits bound to the exact script version.
        var normalMatcher = new ShotFilterMatcher(flows, flows);
        var ok = join(normalMatcher.match(snapshot, script, new Query(session, UUID.randomUUID()), null));
        assertEquals(Status.OK, ok.status(), ok.problem() == null ? "" : ok.problem().code() + " " + ok.problem().message());
        assertEquals(List.of(a.asset(), b.asset()), ok.value().matches());
        assertTrue(ShotFilterMatcher.hit(flows.detail(new Query(session, UUID.randomUUID()), a)
                .toCompletableFuture().join().value(), script));
    }

    @Test
    void eventsInvalidateFilterAndStaleOrderWithoutWriting() {
        Ref script = flows.seedScript("脚本", "剧情", "", "", List.of());
        Ref s1 = seedShot("甲", "一", "", "", List.of(scriptLink(script)));
        Ref s2 = seedShot("乙", "二", "", "", List.of());
        flows.setShotOrder(List.of(s1, s2));
        int writes = flows.writes.size();
        var controller = open(s1);
        assertEquals(Status.OK, join(controller.setFilterScript(script)).status());
        assertEquals(1, controller.state().visibleRows().size());

        controller.onExternalEvent(Topic.CURRENT_CHANGED, s1);
        assertNull(controller.state().filterMatch(), "相关事件作废旧匹配");
        assertEquals(Code.STALE_QUERY, controller.state().filterProblem().code());
        assertTrue(controller.state().stale());
        assertEquals(2, controller.state().rows().size(), "全序保留");
        assertEquals(writes, flows.writes.size(), "事件不触发写入");
        // Filtered state refuses writes until cleared.
        assertEquals(Status.FAILED, join(controller.save()).status());
        controller.clearFilter();
        controller.close();
    }

    @Test
    void retryFilterAndReturnToFullOrderRereadRevisionWithZeroWrites() {
        Ref script = flows.seedScript("第一话", "剧情", "", "", List.of());
        Ref other = flows.seedScript("第二话", "剧情", "", "", List.of());
        Ref s1 = seedShot("甲", "一", "", "甲", List.of(scriptLink(script)));
        Ref s2 = seedShot("乙", "二", "", "乙", List.of(scriptLink(other)));
        Ref s3 = seedShot("丙", "三", "", "丙", List.of(scriptLink(script)));
        Ref s4 = seedShot("丁", "四", "", "丁", List.of());
        Ref s5 = seedShot("戊", "五", "", "戊", List.of(scriptLink(script)));
        Ref s6 = seedShot("己", "六", "", "己", List.of());
        flows.setShotOrder(List.of(s1, s2, s3, s4));
        var controller = open(s1);
        assertEquals(Status.OK, join(controller.setFilterScript(script)).status());
        assertEquals(List.of("甲", "丙"),
                controller.state().visibleRows().stream().map(ShotRow::name).toList());
        int writesBefore = flows.writes.size();

        // Another writer appends a matching shot and advances the order revision.
        flows.setShotOrder(List.of(s1, s2, s3, s4, s5, s6));
        long newRevision = flows.shotOrder().revision();
        controller.onExternalEvent(Topic.ORDER_CHANGED, null);
        assertNull(controller.state().filterMatch());
        assertEquals(Code.STALE_QUERY, controller.state().filterProblem().code());
        int writesBeforeRetry = flows.writes.size();
        var retried = join(controller.retryFilter());
        assertEquals(Status.OK, retried.status(), String.valueOf(retried.problem()));
        assertEquals(newRevision, retried.value().orderRevision(), "重试筛选重读修订");
        assertEquals(List.of(s1.asset(), s3.asset(), s5.asset()), retried.value().matches());
        assertEquals(List.of("甲", "丙", "戊"),
                controller.state().visibleRows().stream().map(ShotRow::name).toList());
        assertNull(controller.state().filterProblem());
        assertFalse(controller.state().stale());
        assertEquals(writesBefore, flows.writes.size(), "筛选重试零写入");
        assertEquals(writesBeforeRetry, flows.writes.size());
        assertNull(drafts.stored(controller.orderDraftId()), "筛选重试不生成草稿");

        // Leave the filtered view: re-read the latest revision and keep every other shot.
        flows.setShotOrder(List.of(s1, s2, s3, s4, s5, s6, seedShot("庚", "七", "", "庚", List.of())));
        long latestRevision = flows.shotOrder().revision();
        controller.onExternalEvent(Topic.ORDER_CHANGED, null);
        var full = join(controller.returnToFullOrder());
        assertEquals(Status.OK, full.status(), String.valueOf(full.problem()));
        assertFalse(controller.state().filterActive());
        assertEquals(latestRevision, controller.state().orderRevision(), "回全序重读最新修订");
        assertEquals(List.of("甲", "乙", "丙", "丁", "戊", "己", "庚"),
                controller.state().rows().stream().map(ShotRow::name).toList(), "全序保留其他分镜");
        assertEquals(7, controller.state().visibleRows().size());
        assertEquals(controller.state().rows().getFirst().local(), controller.state().selectedLocal(),
                "回全序保持选中");
        assertEquals(writesBefore, flows.writes.size(), "回全序与重读零写入");
        assertNull(drafts.stored(controller.orderDraftId()));

        // Only an explicit move and save submit the complete order with filterScript=null.
        DraftId row3 = controller.state().rows().get(2).local();
        controller.selectRow(row3);
        assertEquals(Status.OK, controller.moveUp(row3).status());
        assertEquals(Status.OK, controller.moveUp(row3).status());
        var saved = join(controller.save());
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        ShotOrder submitted = flows.shotOrders.getLast();
        assertEquals(latestRevision, submitted.revision(), "保存使用重读后的新修订");
        assertNull(submitted.filterScript());
        assertEquals(7, submitted.members().size());
        assertEquals(List.of(s3.asset(), s1.asset(), s2.asset(), s4.asset(), s5.asset(),
                s6.asset(), submitted.members().get(6).base().asset()), flows.shotOrder().members());
        controller.close();
    }

    @Test
    void refreshRestoresExactDetailsAndPinsHistory() {
        Ref script = flows.seedScript("脚本", "正文", "", "", List.of());
        Ref a = seedShot("甲", "远景", "抬头", "对白", List.of(scriptLink(script)));
        Ref b = seedShot("乙", "近景", "", "", List.of());
        flows.setShotOrder(List.of(a, b));
        try (var c = open(a)) {
            DraftId selection = c.state().selectedLocal();
            flows.setShotOrder(List.of(b, a));
            assertEquals(Status.OK, join(c.refreshOrder()).status());
            ShotRow row = c.state().selectedRow();
            assertTrue(row.detailLoaded());
            assertEquals(selection, row.local());
            assertEquals(new TextContent("远景", "抬头", "对白"), row.content());
            assertEquals(List.of(scriptLink(script)), row.links());
            assertEquals(Status.OK, c.onDialogueChanged(row.local(), "新对白").status());
            assertTrue(c.dirty());
        }
        flows.revise(a, "新版", new TextContent("二", "", ""), List.of());
        try (var c = open(a)) {
            assertTrue(c.readOnly());
            assertEquals(Status.OK, join(c.refreshOrder()).status());
            assertEquals(a, c.state().selectedRow().base());
            assertEquals("远景", c.state().selectedRow().description());
            assertEquals(Status.FAILED, c.onDialogueChanged(c.state().selectedLocal(), "禁写").status());
        }
    }

    @Test
    void delayedOrderCannotReplaceInputSelectionOrNewFilter() {
        Ref script = flows.seedScript("脚本", "正文", "", "", List.of());
        Ref other = flows.seedScript("另一本", "", "", "", List.of());
        Ref a = seedShot("甲", "一", "", "", List.of(scriptLink(script)));
        Ref b = seedShot("乙", "二", "", "", List.of(scriptLink(other)));
        flows.setShotOrder(List.of(a, b));
        try (var c = open(a)) {
            DraftId first = c.state().selectedLocal();
            var held = flows.holdOrder();
            var read = c.refreshOrder();
            c.onDialogueChanged(first, "等待中输入");
            held.complete(EditorResults.ok(flows.shotOrder()));
            assertNotEquals(Status.OK, join(read).status());
            assertEquals("等待中输入", c.state().selectedRow().dialogue());
            assertTrue(c.dirty());
        }
        try (var c = open(a)) {
            var held = flows.holdOrder();
            var read = c.refreshOrder();
            c.selectRow(c.state().rows().getLast().local());
            held.complete(EditorResults.ok(flows.shotOrder()));
            assertNotEquals(Status.OK, join(read).status());
            assertEquals(b, c.state().selectedRow().base());
            assertEquals(Status.OK, join(c.setFilterScript(script)).status());
            var prior = flows.holdOrder();
            var retry = c.retryFilter();
            assertEquals(Status.OK, join(c.setFilterScript(other)).status());
            prior.complete(EditorResults.ok(flows.shotOrder()));
            assertNotEquals(Status.OK, join(retry).status());
            assertEquals(other, c.state().filterMatch().filterScript());
            assertEquals(List.of(b.asset()), c.state().filterMatch().matches());
            assertFalse(c.state().filterLoading());
        }
    }

    @Test
    void detailFailureBlocksInputAndRetryRestoresOnlyCurrentSelection() {
        Ref a = seedShot("甲", "一", "", "", List.of());
        Ref b = seedShot("乙", "二", "", "", List.of());
        flows.setShotOrder(List.of(a, b));
        try (var c = open(a)) {
            DraftId first = c.state().selectedLocal(), second = c.state().rows().getLast().local();
            var delayed = flows.holdDetail();
            c.selectRow(second);
            c.selectRow(first);
            delayed.complete(join(flows.detail(new Query(session, UUID.randomUUID()), b)));
            assertEquals(first, c.state().selectedLocal());
            assertFalse(c.state().row(second).detailLoaded());
            var failed = flows.holdDetail();
            c.selectRow(second);
            failed.complete(EditorResults.failed(Code.PERSISTENCE_ERROR, "读取失败"));
            assertFalse(c.state().row(second).detailLoaded());
            assertEquals(Status.FAILED, c.onDialogueChanged(second, "不可写").status());
            assertFalse(c.dirty());
            assertEquals(Status.OK, join(c.loadShotDetail(second)).status());
            assertEquals("二", c.state().selectedRow().description());
            assertEquals(Status.OK, c.onDialogueChanged(second, "重试成功").status());
        }
    }

    @Test
    void retryFilterAndReturnToFullOrderPreserveExternalPositionsAndDirtyBody() {
        Ref script = flows.seedScript("脚本", "正文", "", "", List.of());
        Ref a = seedShot("甲", "一", "", "", List.of(scriptLink(script)));
        Ref b = seedShot("乙", "二", "", "", List.of());
        Ref c = seedShot("丙", "三", "", "", List.of());
        Ref d = seedShot("丁", "四", "", "", List.of());
        flows.setShotOrder(List.of(a, b, c));
        try (var editor = open(a)) {
            DraftId local = editor.state().selectedLocal();
            editor.onDialogueChanged(local, "保留");
            assertEquals(Status.OK, join(editor.setFilterScript(script)).status());
            flows.setShotOrder(List.of(c, a, d, b));
            assertEquals(Status.OK, join(editor.retryFilter()).status());
            assertEquals(flows.shotOrder().members(), editor.state().rows().stream().map(ShotRow::assetId).toList());
            flows.setShotOrder(List.of(c, a, d));
            Order current = flows.shotOrder();
            assertEquals(Status.OK, join(editor.returnToFullOrder()).status());
            assertEquals(local, editor.state().selectedLocal());
            assertEquals("保留", editor.state().selectedRow().dialogue());
            assertTrue(flows.writes.isEmpty());
            assertEquals(Status.OK, join(editor.save()).status());
            ShotOrder submitted = flows.shotOrders.getLast();
            assertNull(submitted.filterScript());
            assertEquals(current.revision(), submitted.revision());
            assertEquals(current.members(), submitted.members().stream().map(m -> m.base().asset()).toList());
            flows.setShotOrder(List.of(d, c));
            assertEquals(Status.OK, join(editor.refreshOrder()).status());
            assertEquals(d, editor.state().selectedRow().base());
            assertTrue(editor.state().selectedRow().detailLoaded());
        }
    }

    @Test
    void referenceValidationKeepsConcurrentTypingButCannotFollowSelection() {
        Ref character = flows.seedText(Kind.CHARACTER, "角色", "描述");
        Ref scene = flows.seedText(Kind.SCENE, "场景", "描述");
        Ref a = seedShot("甲", "一", "", "", List.of());
        Ref b = seedShot("乙", "二", "", "", List.of());
        flows.setShotOrder(List.of(a, b));
        try (var editor = open(a)) {
            DraftId first = editor.state().selectedLocal();
            var pending = flows.holdDetail();
            var add = editor.addReference(first, character, Use.CHARACTER);
            editor.onDialogueChanged(first, "正在输入");
            pending.complete(join(flows.detail(new Query(session, UUID.randomUUID()), character)));
            assertEquals(Status.OK, join(add).status());
            assertEquals("正在输入", editor.state().selectedRow().dialogue());
            assertEquals(character, editor.state().selectedRow().references().getFirst().ref());
            var late = flows.holdDetail();
            var stale = editor.addReference(first, scene, Use.SCENE);
            editor.selectRow(editor.state().rows().getLast().local());
            late.complete(join(flows.detail(new Query(session, UUID.randomUUID()), scene)));
            assertNotEquals(Status.OK, join(stale).status());
            assertEquals(1, editor.state().row(first).references().size());
            assertTrue(editor.state().selectedRow().references().isEmpty());
        }
    }

    @Test
    void unknownBodySaveStillUsesOriginalKeyAfterOrderPromotion() {
        Ref a = seedShot("甲", "一", "", "", List.of());
        Ref b = seedShot("乙", "二", "", "", List.of());
        flows.setShotOrder(List.of(a, b));
        try (var c = open(a)) {
            var first = c.state().selectedLocal();
            c.onDialogueChanged(first, "已提交");
            flows.loseNextSaveReply();
            assertEquals(Status.UNKNOWN, join(c.save()).status());
            assertEquals(Status.OK, c.moveDown(first).status());
            assertEquals(Status.UNKNOWN, join(c.save()).status());
            assertEquals(1, flows.writes.size());
            assertEquals(Status.OK, join(c.verifyUnknown()).status());
            assertFalse(c.hasPendingUnknown());
            assertEquals(flows.current(a.asset()), c.state().row(first).base());
            assertEquals(List.of(a.asset(), b.asset()), c.baseOrder().members());
            assertEquals(List.of(b.asset(), a.asset()), c.state().rows().stream().map(ShotRow::assetId).toList());
            assertTrue(c.dirty());
            assertEquals(Status.OK, join(c.save()).status());
            assertEquals(2, flows.writes.size());
            assertEquals(List.of(b.asset(), a.asset()), flows.shotOrder().members());
        }
    }

    @Test
    void lateOrderCannotReplaceSavedVersionOrCrossSession() {
        Ref a = seedShot("甲", "一", "", "", List.of());
        flows.setShotOrder(List.of(a));
        try (var c = open(a)) {
            var held = flows.holdOrder();
            var read = c.refreshOrder();
            c.onDialogueChanged(c.state().selectedLocal(), "已保存");
            assertEquals(Status.OK, join(c.save()).status());
            held.complete(EditorResults.ok(flows.shotOrder()));
            assertNotEquals(Status.OK, join(read).status());
            assertEquals(flows.current(a.asset()), c.state().selectedRow().base());
            assertEquals("已保存", c.state().selectedRow().dialogue());
        }
        var closed = open(flows.current(a.asset()));
        var held = flows.holdOrder();
        var read = closed.refreshOrder();
        var before = closed.state().selectedRow();
        closed.close();
        held.complete(EditorResults.ok(flows.shotOrder()));
        assertNotEquals(Status.OK, join(read).status());
        assertSame(before, closed.state().selectedRow());
    }

    @Test
    void competingMovesRequireExplicitCancellationBeforeReread() {
        Ref a = seedShot("甲", "一", "", "", List.of());
        Ref b = seedShot("乙", "二", "", "", List.of());
        Ref c = seedShot("丙", "三", "", "", List.of());
        flows.setShotOrder(List.of(a, b, c));
        try (var editor = open(a)) {
            long old = editor.state().orderRevision();
            editor.moveDown(editor.state().selectedLocal());
            flows.setShotOrder(List.of(c, a, b));
            assertEquals(Code.STRUCTURE_CONFLICT, join(editor.reloadOrderAfterConflict()).problem().code());
            assertEquals(old, editor.state().orderRevision());
            assertFalse(editor.canSave());
            assertNotEquals(Status.OK, join(editor.save()).status());
            assertTrue(flows.writes.isEmpty());
            assertEquals(Status.OK, editor.cancelReorder().status());
            assertEquals(Status.OK, join(editor.reloadOrderAfterConflict()).status());
            assertEquals(flows.shotOrder(), editor.baseOrder());
            assertEquals(flows.shotOrder().members(), editor.state().rows().stream().map(ShotRow::assetId).toList());
        }
    }

    @Test
    void stagedOrderAdvancesOnFirstExistingEditAndMixedNoOpCloses() {
        Ref a = seedShot("甲", "一", "", "原文", List.of());
        Ref b = seedShot("乙", "二", "", "", List.of());
        flows.setShotOrder(List.of(a, b));
        try (var c = open(a)) {
            DraftId first = c.state().selectedLocal(), second = c.state().rows().getLast().local();
            c.moveDown(first);
            ui.fireAll();
            Draft old = drafts.stored(c.orderDraftId());
            c.onDialogueChanged(first, "新");
            ui.fireAll();
            Draft next = drafts.stored(c.orderDraftId());
            assertTrue(next.head().sequence() > old.head().sequence());
            assertNull(((ShotOrder) old.edit()).members().getLast().edit());
            assertEquals(drafts.stored(first).edit(), ((ShotOrder) next.edit()).members().getLast().edit());
            c.onDialogueChanged(first, "原文");
            c.selectRow(second);
            c.onDialogueChanged(second, "真实修改");
            ui.fireAll();
            var saved = join(c.save());
            assertEquals(Status.OK, saved.status());
            assertEquals(drafts.stored(c.orderDraftId()).edit(), flows.shotOrders.getLast());
            assertEquals(1, saved.value().versions().size());
            assertEquals(a, c.state().row(first).base());
            assertFalse(c.dirty());
        }
    }

    @Test
    void orderAndContentDraftsRestoreAndDiscardWithoutFormalVersions() {
        Ref s1 = seedShot("进站", "闸机", "", "一", List.of());
        Ref s2 = seedShot("检票", "检票口", "", "二", List.of());
        Ref s3 = seedShot("上车", "站台", "", "三", List.of());
        flows.setShotOrder(List.of(s1, s2, s3));
        int v1 = flows.versionCount(s1.asset());
        int v2 = flows.versionCount(s2.asset());
        int v3 = flows.versionCount(s3.asset());
        int writes = flows.writes.size();

        var controller = open(s1);
        DraftId row2 = controller.state().rows().get(1).local();
        controller.selectRow(row2);
        assertEquals(Status.OK, controller.onDescriptionChanged(row2, "改过的检票口").status());
        DraftId row1 = controller.state().rows().get(0).local();
        controller.selectRow(row1);
        assertEquals(Status.OK, controller.moveDown(row1).status());
        ui.fireAll();
        DraftId orderDraftId = controller.orderDraftId();
        assertNotNull(drafts.stored(orderDraftId));
        assertNotNull(drafts.stored(row2));
        assertEquals(writes, flows.writes.size(), "暂存不写正式版");
        controller.close();

        // Reopen the order draft: order + per-shot content drafts are restored, still dirty.
        var restored = ShotEditorController.openDraft(session, orderDraftId, flows, flows, flows, drafts,
                projects, ui, () -> true, null);
        restored.loading().toCompletableFuture().join();
        assertTrue(restored.loaded());
        assertTrue(restored.dirty());
        assertEquals(List.of("检票", "进站", "上车"),
                restored.state().rows().stream().map(ShotRow::name).toList());
        DraftId restoredRow2 = restored.state().rows().get(0).local();
        assertEquals("改过的检票口", restored.state().row(restoredRow2).description());
        assertEquals("二", restored.state().row(restoredRow2).dialogue());
        assertEquals(writes, flows.writes.size(), "恢复草稿不写正式版");
        assertEquals(v1, flows.versionCount(s1.asset()));
        assertEquals(v2, flows.versionCount(s2.asset()));
        assertEquals(v3, flows.versionCount(s3.asset()));

        var discarded = join(restored.discardConfirmed());
        assertEquals(Status.OK, discarded.status(), String.valueOf(discarded.problem()));
        assertFalse(restored.dirty());
        assertFalse(drafts.hasDraft(orderDraftId));
        assertEquals(List.of("进站", "检票", "上车"),
                restored.state().rows().stream().map(ShotRow::name).toList(), "放弃后回到正式顺序");
        assertEquals(writes, flows.writes.size());
        restored.close();

        // Reopen a content draft alone: the matching row is restored dirty with its exact base.
        var editor = open(s1);
        DraftId row2b = editor.state().rows().get(1).local();
        editor.selectRow(row2b);
        assertEquals(Status.OK, editor.onDialogueChanged(row2b, "内容草稿").status());
        ui.fireAll();
        DraftId contentDraftId = row2b;
        editor.close();
        var contentRestored = ShotEditorController.openDraft(session, contentDraftId, flows, flows, flows, drafts,
                projects, ui, () -> true, null);
        contentRestored.loading().toCompletableFuture().join();
        assertTrue(contentRestored.loaded());
        assertTrue(contentRestored.dirty());
        assertEquals(3, contentRestored.state().rows().size());
        ShotRow restoredRow = contentRestored.state().rows().stream()
                .filter(r -> contentDraftId.equals(r.contentDraftId())).findFirst().orElseThrow();
        assertEquals("内容草稿", restoredRow.dialogue());
        assertEquals(s2, restoredRow.base());
        contentRestored.close();
    }

    @Test
    void lostSaveReplyIsVerifiedByOriginalKeyAndAppliedOnce() {
        Ref s1 = seedShot("进站", "闸机", "", "一", List.of());
        flows.setShotOrder(List.of(s1));
        var controller = open(s1);
        DraftId row1 = controller.state().rows().getFirst().local();
        controller.selectRow(row1);
        assertEquals(Status.OK, controller.onDialogueChanged(row1, "新对白").status());
        flows.loseNextSaveReply();
        var lost = join(controller.save());
        assertEquals(Status.UNKNOWN, lost.status());
        assertTrue(controller.hasPendingUnknown());
        assertEquals(SaveStatus.AWAITING_VERIFY, controller.saveStatus());
        int writes = flows.writes.size();
        assertEquals(Status.UNKNOWN, join(controller.save()).status());
        assertEquals(writes, flows.writes.size(), "未决期间不重复提交");
        var verified = join(controller.verifyUnknown());
        assertEquals(Status.OK, verified.status(), String.valueOf(verified.problem()));
        assertFalse(controller.hasPendingUnknown());
        assertEquals(2, flows.versionCount(s1.asset()));
        assertEquals("新对白", ((TextContent) flows.contentOf(flows.current(s1.asset()))).dialogue());
        assertFalse(controller.dirty());
        controller.close();
    }

    @Test
    void blankNameBlocksLocallyAndSaveFailureKeepsInput() {
        Ref s1 = seedShot("进站", "闸机", "", "一", List.of());
        flows.setShotOrder(List.of(s1));
        var controller = open(s1);
        DraftId row1 = controller.state().rows().getFirst().local();
        controller.selectRow(row1);
        assertEquals(Status.OK, controller.onNameChanged(row1, "   ").status());
        int writes = flows.writes.size();
        var blocked = join(controller.save());
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.INVALID_ARGUMENT, blocked.problem().code());
        assertEquals("name", blocked.problem().location());
        assertEquals(writes, flows.writes.size(), "空名称零提交");

        assertEquals(Status.OK, controller.onNameChanged(row1, "进站改").status());
        flows.nextSave(EditorResults.failed(Code.PERSISTENCE_ERROR, "写失败"));
        var failed = join(controller.save());
        assertEquals(Status.FAILED, failed.status());
        assertEquals("进站改", controller.state().row(row1).name(), "失败保留输入");
        assertEquals(1, flows.versionCount(s1.asset()), "失败不增版");
        assertEquals(Status.OK, join(controller.save()).status());
        controller.close();
    }
}
