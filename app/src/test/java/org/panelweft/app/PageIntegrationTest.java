package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.page.*;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.generation.page.PageLayoutModel.*;

/** Module B through the application's production assembly, including its migrations and output grants. */
class PageIntegrationTest {
    @TempDir Path root;
    private Path project;
    private ProjectRuntime runtime;
    private Session session;
    private PageEditService editor;
    private PageOrderService orders;
    private ReplacementService replacements;
    private ExportPreflightService preflight;
    private ExportService exporter;

    @BeforeEach void create() {
        project = root.resolve("分镜项目");
        open(true);
    }

    private void open(boolean create) {
        runtime = ProjectRuntime.production(root.resolve("索引"));
        if (create) {
            value(runtime.create(new CreateProject(new ProjectId(randomUUID()), operation(), project, "分镜", null)));
        }
        session = value(runtime.open(null, null, project)).session();
        await(runtime.scan());
        assertTrue(runtime.generation().isPresent());
        editor = editor(runtime.queries());
        orders = new PageOrderService(runtime.structures(), runtime.drafts());
        replacements = new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands());
        preflight = new ExportPreflightService(runtime.queries(), runtime.resources());
        exporter = new ExportService(runtime.platform(), runtime.resources());
    }

    private PageEditService editor(AssetQueryService queries) {
        return new PageEditService(queries, runtime.structures(), runtime.commands(), runtime.drafts());
    }

    private void restart() {
        Session old = session;
        value(runtime.close(session));
        runtime.close();
        open(false);
        assertEquals(old.project(), session.project());
        assertNotEquals(old, session);
    }

    @AfterEach void stop() { runtime.close(); }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        Result<T> result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private Query query() { return new Query(session, randomUUID()); }
    private OperationId operation() { return new OperationId(randomUUID()); }
    private DraftId draftId() { return new DraftId(randomUUID()); }
    private Location location(AssetId asset, Ref exact, DraftId draft) {
        return new Location(View.PAGE, session, asset, exact, null, draft, null, null, null, null, null, null);
    }

    private Detail detail(Ref page) { return value(runtime.queries().detail(query(), page)); }
    private Order order() { return value(runtime.structures().order(query(), OrderKind.PAGES)); }
    private Draft read(DraftId id) { return value(runtime.drafts().read(query(), id)).orElseThrow(); }

    private PreparedImage prepare(int rgb) throws Exception {
        BufferedImage image = new BufferedImage(32, 18, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, rgb);
        }
        Path path = root.resolve(randomUUID() + ".png");
        assertTrue(ImageIO.write(image, "png", path.toFile()));
        return value(runtime.resources().prepare(session, path));
    }

    private Ref frame(String name, int rgb) throws Exception {
        var ready = prepare(rgb);
        var request = new ImportImage(randomUUID(), Kind.FRAME, ready.image().id(), ready.preparation(),
                name, null, null, true);
        return value(runtime.commands().importImage(new Write(session, operation(), null, null, null),
                request)).versions().getFirst().saved();
    }

    private Ref revise(Ref frame, int rgb) throws Exception {
        var ready = prepare(rgb);
        var prior = detail(frame);
        var edit = new AssetEdit(Kind.FRAME, frame, prior.linkRevision(), prior.name(),
                new ImageContent(ready.image().id()), List.of(), ready.preparation(), null, null);
        var write = new Write(session, operation(), null, new DraftMark(draftId(), 1), null);
        return value(runtime.commands().save(write, edit)).versions().getFirst().saved();
    }

    private PageEditing form(String name, PageLayout layout) {
        var empty = value(editor.open(location(null, null, null)));
        empty.drafts().beginEdit();
        return empty.withName(name).withLayout(layout, null);
    }

    private PageEditing current(Ref page) {
        return value(editor.open(location(page.asset(), null, null)));
    }

    private PageEditing save(PageEditing editing) {
        var result = value(editor.save(editing, operation(), null));
        var rebound = value(editor.rebaseAfterSave(editing, result));
        assertFalse(rebound.drafts().dirty());
        assertNull(rebound.keepFrom());
        assertNull(rebound.orderRevision());
        assertEquals(detail(rebound.base()).linkRevision(), rebound.linkRevision());
        return rebound;
    }

    private Ref createPage(String name, PageLayout layout) { return save(form(name, layout)).base(); }

    @Test void newPageOrderReviewStagesTheSameDraftAndOnlyAnExplicitSaveAppendsIt() throws Exception {
        var top = frame("远景", 0x224466);
        var bottom = frame("近景", 0x778899);
        var first = form("甲", stacked(top, bottom));
        var mark = first.drafts().submitMark();
        var draft = new PageEdit(null, first.name(), first.layout(), first.orderRevision(),
                null, null, "分镜手稿", "补充近景");
        value(first.drafts().store(session, mark, draft));
        var second = createPage("乙", single(bottom));
        var external = order();
        var restored = value(editor.open(location(null, null, mark.draft())));
        assertEquals(draft, editor.pageEdit(restored));
        assertEquals(Code.STRUCTURE_CONFLICT, await(editor.save(restored, operation(), null)).problem().code());
        var review = value(editor.reviewOrder(restored));
        assertEquals(external, review.order());
        assertEquals(mark, restored.drafts().submitMark());
        assertEquals(draft, read(mark.draft()).edit());
        var updated = value(editor.confirmOrder(restored, review));
        var staged = read(mark.draft());
        assertEquals(new DraftMark(mark.draft(), mark.sequence() + 1), updated.drafts().submitMark());
        assertEquals(updated.drafts().latestHead(), staged.head());
        assertEquals(new PageEdit(null, "甲", stacked(top, bottom), external.revision(),
                null, null, "分镜手稿", "补充近景"), staged.edit());
        assertEquals(external, order());

        restart();
        var saved = save(value(editor.open(location(null, null, mark.draft())))).base();
        restart();
        assertEquals(new Order(OrderKind.PAGES, external.revision() + 1,
                List.of(second.asset(), saved.asset())), order());
        assertEquals("甲", current(saved).name());
        assertEquals(stacked(top, bottom), current(saved).layout());
        assertEquals(single(bottom), current(second).layout());
        assertTrue(value(runtime.drafts().read(query(), mark.draft())).isEmpty());
    }

    @Test void reorderedPagesAndASecondConflictPreserveExternalOrderAndAppendOnce() throws Exception {
        var art = frame("原图", 0x778899);
        var first = createPage("甲", single(art));
        var second = createPage("乙", single(art));
        var third = createPage("丙", single(art));
        var draft = form("新页", single(art));
        var head = value(draft.drafts().store(session, draft.drafts().submitMark(), editor.pageEdit(draft)));
        value(orders.submit(value(orders.move(value(orders.open(session)), 0, 1)), operation()));
        var restored = value(editor.open(location(null, null, head.id())));
        assertEquals(Code.STRUCTURE_CONFLICT, await(editor.save(restored, operation(), null)).problem().code());
        var review = value(editor.reviewOrder(restored));
        assertEquals(List.of(second.asset(), first.asset(), third.asset()), review.order().members());
        var updated = value(editor.confirmOrder(restored, review));
        assertEquals(review.order(), order());
        value(orders.submit(value(orders.move(value(orders.open(session)), 2, 0)), operation()));
        assertEquals(Code.STRUCTURE_CONFLICT, await(editor.save(updated, operation(), null)).problem().code());
        assertEquals(Code.STATE_CONFLICT, await(editor.confirmOrder(updated, review)).problem().code());
        var again = value(editor.confirmOrder(updated, value(editor.reviewOrder(updated))));
        assertEquals(head.sequence() + 2, read(head.id()).head().sequence());
        var saved = save(again).base();
        assertEquals(List.of(third.asset(), second.asset(), first.asset(), saved.asset()), order().members());
    }

    @Test void orderReviewDoesNotTransferAcrossProjectSessionsEvenForTheSameDraft() throws Exception {
        var art = frame("原图", 0x224466);
        var draft = form("甲", single(art));
        var head = value(draft.drafts().store(session, draft.drafts().submitMark(), editor.pageEdit(draft)));
        var second = createPage("乙", single(art));
        assertEquals(Code.STRUCTURE_CONFLICT, await(editor.save(draft, operation(), null)).problem().code());
        var old = value(editor.reviewOrder(draft));
        restart();
        var restored = value(editor.open(location(null, null, head.id())));
        assertEquals(Code.STRUCTURE_CONFLICT, await(editor.save(restored, operation(), null)).problem().code());
        assertEquals(Code.STATE_CONFLICT, await(editor.confirmOrder(restored, old)).problem().code());
        assertEquals(head, read(head.id()).head());
        assertEquals(editor.pageEdit(draft), read(head.id()).edit());
        assertEquals(List.of(second.asset()), order().members());
    }

    @Test void intBPage01LayoutSwitchUndoRedoAndDraftSurviveRestartWithExactFrames() throws Exception {
        var top = frame("远景", 0x224466);
        var bottom = frame("近景", 0x778899);
        var first = form("开场", single(top));
        var history = new PageEditHistory();
        history.remember(first);
        var changed = first.withLayout(switchLayout(first.layout(), Layout.STACKED, Position.TOP, bottom),
                Position.TOP);
        changed.drafts().beginEdit();
        var undone = history.undo(changed).orElseThrow();
        undone.drafts().beginEdit();
        assertEquals(single(top), undone.layout());
        var redone = history.redo(undone).orElseThrow();
        var mark = redone.drafts().beginEdit();
        assertNull(editor.pageEdit(redone).keepFrom());
        value(redone.drafts().store(session, mark, editor.pageEdit(redone)));

        restart();
        var restored = value(editor.open(location(null, null, mark.draft())));
        assertEquals(mark, restored.drafts().submitMark());
        var ref = save(restored).base();
        restart();
        assertEquals(stacked(top, bottom), current(ref).layout());
        assertEquals(new Order(OrderKind.PAGES, 1, List.of(ref.asset())), order());
        assertTrue(value(runtime.drafts().read(query(), mark.draft())).isEmpty());
    }

    @Test void intBPage02ExpandAtEitherPositionWithoutChangingOriginalLinksOrOrder() throws Exception {
        var original = frame("原格", 0x335577);
        var extra = frame("补格", 0x882233);
        for (var position : List.of(Position.TOP, Position.BOTTOM)) {
            var old = createPage(position.name(), single(original));
            var before = order();
            var edit = current(old);
            var next = switchLayout(edit.layout(), Layout.STACKED, position, extra);
            edit.drafts().beginEdit();
            var saved = save(edit.withLayout(next, position));
            var expected = position == Position.TOP ? List.of(original, extra) : List.of(extra, original);
            assertEquals(old.asset(), saved.base().asset());
            assertEquals(2, detail(saved.base()).info().versionNumber());
            assertEquals(expected, detail(saved.base()).effective().stream().map(Link::input).toList());
            assertEquals(single(original), detail(old).content());
            assertEquals(List.of(original), detail(old).effective().stream().map(Link::input).toList());
            assertEquals(before, order());
        }
    }

    @Test void incompleteSlotsAndOrdinaryReplacementsCannotWrite() throws Exception {
        var a = frame("远景", 0x224466);
        var b = frame("近景", 0x778899);
        for (var layout : List.of(single(null), stacked(a, null), stacked(null, b))) {
            assertNotEquals(Status.OK, await(editor.save(form("待填", layout), operation(), null)).status());
        }
        assertTrue(order().members().isEmpty());
        var old = createPage("双格", stacked(a, b));
        var edit = current(old);
        edit.drafts().beginEdit();
        assertNotEquals(Status.OK, await(editor.save(edit.withLayout(stacked(b, b), null), operation(), null)).status());
        assertEquals(1, detail(old).info().currentVersionNumber());
        assertEquals(stacked(a, b), detail(old).content());
    }

    @Test void sequenceNineStoredWhileValidatingEightReopensOnTheNewBinding() throws Exception {
        var a = frame("第一格", 0x335577);
        var b = frame("第二格", 0x882233);
        var submitted = form("初稿", single(a));
        while (submitted.drafts().localSequence() < 8) submitted.drafts().beginEdit();
        var original = submitted.drafts().submitMark();
        var gate = new PageQueryGate(runtime.queries(), a::equals);
        var paused = editor(gate);
        var operation = operation();
        var saving = paused.save(submitted, operation, null);
        assertEquals(a, await(gate.received));
        assertFalse(saving.toCompletableFuture().isDone());
        var latest = submitted.withName("新输入").withLayout(stacked(a, b), null);
        var newer = latest.drafts().beginEdit();
        assertEquals(9, newer.sequence());
        value(latest.drafts().store(session, newer, editor.pageEdit(latest)));
        gate.release();

        var outcome = value(saving);
        assertEquals(original, outcome.submitted());
        var rebound = value(paused.rebaseAfterSave(latest, outcome));
        assertEquals(8, rebound.drafts().formalSequence());
        assertTrue(rebound.drafts().dirty());
        assertEquals("初稿", detail(rebound.base()).name());
        assertEquals(single(a), detail(rebound.base()).content());
        assertEquals("新输入", rebound.name());
        assertEquals(stacked(a, b), rebound.layout());
        assertNotEquals(Status.OK, await(paused.reconcileSaved(latest, operation, newer)).status());
        assertEquals(outcome.receipt(), value(paused.reconcileSaved(submitted, operation, original)).receipt());
        assertEquals(8, rebound.drafts().formalSequence());
        assertTrue(rebound.drafts().dirty());
        restart();
        var restored = current(rebound.base());
        assertEquals(rebound.base(), restored.base());
        assertEquals(detail(rebound.base()).linkRevision(), restored.linkRevision());
        assertEquals(newer, restored.drafts().submitMark());
        assertEquals("新输入", restored.name());
        assertEquals(stacked(a, b), restored.layout());
        var second = save(restored);
        assertEquals(2, detail(second.base()).info().versionNumber());
        assertEquals(stacked(a, b), detail(second.base()).content());
        assertEquals(List.of(rebound.base().asset()), order().members());
    }

    @Test void lostPageReplyAndFailedRebindRecoverTheOriginalCommitExactlyOnce() throws Exception {
        var a = frame("第一格", 0x335577);
        var submitted = form("原稿", single(a));
        var mark = submitted.drafts().submitMark();
        var op = operation();
        var delivered = new CompletableFuture<Result<Lookup>>();
        var lookup = new CompletableFuture<Result<Lookup>>();
        var commands = new AssetCommandService() {
            public CompletionStage<Result<Receipt>> savePage(Write w, PageEdit p) {
                return runtime.commands().savePage(w, p).thenApply(result -> {
                    if (result.status() != Status.OK) return result;
                    throw new IllegalStateException("Simulated loss after Core commit");
                });
            }
            public CompletionStage<Result<Lookup>> receipt(Query q, OpKey key) {
                if (lookup.isDone()) return runtime.commands().receipt(q, key);
                runtime.commands().receipt(q, key).thenAccept(lookup::complete);
                return delivered;
            }
            public CompletionStage<Result<Receipt>> save(Write w, AssetEdit e) { return runtime.commands().save(w, e); }
            public CompletionStage<Result<Receipt>> importImage(Write w, ImportImage e) {
                return runtime.commands().importImage(w, e);
            }
            public CompletionStage<Result<Receipt>> replaceSlots(Write w, Swap e) {
                return runtime.commands().replaceSlots(w, e);
            }
        };
        var gate = new PageQueryGate(runtime.queries(), ref -> !ref.equals(a));
        var interrupted = new PageEditService(gate, runtime.structures(), commands, runtime.drafts());
        assertEquals(Status.UNKNOWN, await(interrupted.save(submitted, op, null)).status());
        var checking = interrupted.reconcileSaved(submitted, op, mark);
        var receipt = await(lookup);
        assertFalse(checking.toCompletableFuture().isDone());
        var latest = submitted.withName("在途输入");
        latest.drafts().beginEdit();
        delivered.complete(receipt);
        var saved = value(checking);
        assertEquals(mark, saved.submitted());
        var binding = interrupted.rebaseAfterSave(latest, saved);
        assertEquals(saved.receipt().versions().getFirst().saved(), await(gate.received));
        gate.interruptDelivery();
        assertNotEquals(Status.OK, await(binding).status());
        assertEquals(Code.STATE_CONFLICT, await(interrupted.save(latest, operation(), null)).problem().code());
        var original = value(interrupted.reconcileSaved(submitted, op, mark));
        var rebound = value(interrupted.rebaseAfterSave(latest, original));
        assertEquals("在途输入", rebound.name());
        assertTrue(rebound.drafts().dirty());
        assertEquals(mark.sequence(), rebound.drafts().formalSequence());
        assertEquals(List.of(rebound.base().asset()), order().members());
        assertEquals(1, detail(rebound.base()).info().versionNumber());
        assertEquals("原稿", detail(rebound.base()).name());
        assertEquals(2, detail(save(rebound).base()).info().versionNumber());
    }

    @Test void exactVersionBypassesV3DraftAcrossRestartAndPointerChangeWithoutWrites() throws Exception {
        var a = frame("第一格", 0x335577);
        var v1 = createPage("初版", single(a));
        var edit = current(v1);
        edit.drafts().beginEdit();
        var v2 = save(edit.withName("二版"));
        v2.drafts().beginEdit();
        var v3 = save(v2.withName("三版"));
        var head = value(v3.drafts().store(session, editor.pageEdit(v3.withName("未完成"))));
        restart();
        var before = businessState();
        var history = value(editor.open(location(v1.asset(), v1, null)));
        assertTrue(history.readOnly());
        assertEquals(v1, history.base());
        assertEquals(v3.base(), history.original().info().current());
        assertThrows(IllegalStateException.class, () -> history.withName("非法覆盖"));
        assertThrows(IllegalStateException.class, () -> history.withLayout(single(null), null));
        assertThrows(IllegalStateException.class, history.drafts()::beginEdit);
        assertNotEquals(Status.OK, await(history.drafts().store(session, read(head.id()).edit())).status());
        assertEquals(single(a), history.layout());
        assertEquals("初版", history.name());
        assertNotEquals(Status.OK, await(editor.save(history, operation(), null)).status());
        assertEquals(before, businessState());
        assertEquals(head.id(), current(v1).drafts().draftId());
        assertEquals("未完成", current(v1).name());
        value(runtime.versions().switchTo(new Write(session, operation(), null, null, null), v3.base(), v2.base()));
        restart();
        assertEquals(v1, value(editor.open(location(v1.asset(), v1, null))).base());
        assertEquals(v3.base(), read(head.id()).head().base());
    }

    private List<Long> businessState() {
        return SqliteProjectStorage.inspect(project, () -> SqliteProjectStorage.sql().query("""
                SELECT draft_rev, (SELECT count(*) FROM operation), (SELECT count(*) FROM asset_version),
                       (SELECT count(*) FROM draft_floor) FROM project
                """, row -> List.of(row.getLong(1), row.getLong(2), row.getLong(3), row.getLong(4))).getFirst());
    }

    @Test void shrinkUsesTheConfirmedOriginalPositionAndClearsTheTransitionAfterSaving() throws Exception {
        var a = frame("上部", 0x224466);
        var b = frame("下部", 0x778899);
        for (var keep : List.of(Position.TOP, Position.BOTTOM)) {
            var old = createPage(keep.name(), stacked(a, b));
            var edit = current(old);
            var smaller = edit.withLayout(switchLayout(edit.layout(), Layout.SINGLE, keep, null), keep);
            assertEquals(keep, editor.pageEdit(smaller).keepFrom());
            var head = value(edit.drafts().store(session, editor.pageEdit(smaller)));
            var restored = value(editor.open(location(old.asset(), null, head.id())));
            assertEquals(keep, restored.keepFrom());
            var saved = save(restored);
            assertEquals(single(keep == Position.TOP ? a : b), saved.layout());
            assertEquals(stacked(a, b), detail(old).content());
        }
    }

    @Test void intBPage03NewerSwapDoesNotMaskLayoutOrOrderAndOlderDraftSurvives() throws Exception {
        var original = frame("第一格", 0x335577);
        var page = createPage("首页", single(original));
        createPage("次页", single(original));
        var order = value(orders.move(value(orders.open(session)), 0, 1));
        var edit = current(page);
        var layout = value(edit.drafts().store(session, editor.pageEdit(edit.withName("页名暂存"))));
        var newer = revise(original, 0x882233);
        var coordinator = new PageDraftCoordinator(runtime.drafts(), draftId());
        var preview = value(replacements.preview(session, coordinator,
                value(replacements.loadHints(session, page)), List.of(new SlotChange(Position.FULL, original, newer)),
                List.of(), null, null));

        restart();
        var restored = current(page);
        assertEquals("页名暂存", restored.name());
        assertEquals(layout.id(), restored.drafts().draftId());
        assertEquals(layout.sequence(), restored.drafts().localSequence());
        assertEquals(page, restored.base());
        assertEquals(0L, restored.linkRevision());
        assertNotEquals(Status.OK, await(editor.open(location(page.asset(), null,
                preview.submitted().draft()))).status());
        assertNotEquals(Status.OK, await(orders.restore(session, layout.id())).status());
        var orderHead = value(orders.latestPageOrderDraft(session)).orElseThrow();
        assertEquals(order.draftId(), orderHead.id());
        var recovered = value(orders.restore(session, orderHead.id()));
        assertEquals(order.local(), recovered.local());
        assertEquals(order.revision(), recovered.revision());
        assertEquals(order.localSequence(), recovered.localSequence());
        assertEquals(preview.swap(), read(preview.submitted().draft()).edit());
        var updated = value(restored.drafts().store(session, editor.pageEdit(restored.withName("再暂存"))));
        var swapHead = value(replacements.latestSwapDraft(session, runtime.drafts(), page)).orElseThrow();
        assertEquals(preview.submitted().draft(), swapHead.id());
        assertEquals(preview.submitted().sequence(), swapHead.sequence());
        assertNotEquals(Status.OK, await(replacements.restore(session, runtime.drafts(), page, layout.id())).status());
        var swap = value(replacements.restore(session, runtime.drafts(), page, swapHead.id()));
        assertEquals(preview.swap(), swap.preview().swap());
        assertEquals(preview.submitted(), swap.drafts().submitMark());
        value(orders.submit(recovered, operation()));
        assertTrue(value(runtime.drafts().read(query(), orderHead.id())).isEmpty());
        assertEquals(updated, read(layout.id()).head());
        value(restored.drafts().discard(session));
        assertTrue(value(runtime.drafts().read(query(), layout.id())).isEmpty());
        assertEquals(preview.swap(), read(preview.submitted().draft()).edit());
    }

    @Test void findLatestOrderBehindMoreThanOneHundredNewerPageDraftsAfterRestart() throws Exception {
        var frame = frame("页眉", 0x225577);
        createPage("首页", single(frame));
        createPage("次页", single(frame));
        var older = value(orders.move(value(orders.open(session)), 1, 0));
        var latest = value(orders.move(value(orders.open(session)), 0, 1));
        var other = new PageEdit(null, "待编排", single(null), order().revision(), null, null, null, null);
        for (int n = 0; n < 105; n++) {
            value(runtime.drafts().put(session, new DraftMark(draftId(), 1), other));
        }
        restart();
        var head = value(orders.latestPageOrderDraft(session)).orElseThrow();
        assertEquals(latest.draftId(), head.id());
        assertEquals(latest.localSequence(), head.sequence());
        var restored = value(orders.restore(session, head.id()));
        assertEquals(latest.revision(), restored.revision());
        assertEquals(latest.local(), restored.local());
        value(restored.drafts().discard(session));
        assertEquals(older.draftId(), value(orders.latestPageOrderDraft(session)).orElseThrow().id());
    }

    @Test void intBPage04ReplaceOnlyTopAndReviewBottomWithOriginalIssueAndOperation() throws Exception {
        var original = frame("第一格", 0x335577);
        var page = createPage("双格", stacked(original, original));
        var newer = revise(original, 0x882233);
        var hints = value(replacements.loadHints(session, page));
        var top = hints.at(Position.TOP).orElseThrow();
        assertEquals(original, top.actual());
        assertTrue(top.versions().stream().anyMatch(v -> v.ref().equals(newer) && v.ability().selectable()));
        var issue = hints.at(Position.BOTTOM).orElseThrow().causes().getFirst();
        assertEquals(List.of(issue), top.causes());
        var decision = replacements.issueDecision(hints, issue.id(), issue.revision(), Choice.KEEP, "下格保留");
        assertEquals(Status.OK, decision.status());
        var coordinator = new PageDraftCoordinator(runtime.drafts(), draftId());
        var preview = value(replacements.preview(session, coordinator, hints,
                List.of(new SlotChange(Position.TOP, original, newer)), List.of(decision.value()), null, null));
        assertEquals(preview.swap(), read(coordinator.draftId()).edit());
        assertEquals(page, detail(page).info().current());
        restart();
        var recovery = value(replacements.restore(session, runtime.drafts(), page, coordinator.draftId()));
        assertEquals(preview.submitted(), recovery.preview().submitted());
        assertEquals(preview.swap(), recovery.preview().swap());
        coordinator = recovery.drafts();
        preview = recovery.preview();
        var op = operation();
        var receipt = value(replacements.commit(session, coordinator, preview, op));
        assertEquals(receipt, value(replacements.reconcile(session, coordinator, preview, op)));
        assertTrue(value(runtime.drafts().read(query(), coordinator.draftId())).isEmpty());
        var saved = receipt.versions().getFirst().saved();
        assertEquals(saved, current(page).base());
        assertEquals(2, detail(saved).info().versionNumber());
        assertEquals(stacked(newer, original), detail(saved).content());
        assertEquals(stacked(original, original), detail(page).content());
        var after = value(replacements.loadHints(session, saved));
        assertTrue(after.at(Position.TOP).orElseThrow().causes().isEmpty());
        var kept = after.at(Position.BOTTOM).orElseThrow().causes().getFirst();
        assertEquals(IssueState.KEPT, kept.state());
        assertEquals(List.of("BOTTOM"), kept.positions());
    }

    @Test void swapRecoveryRejectsAnIssueReviewedSincePreviewAndPreservesItsDraft() throws Exception {
        var original = frame("第一格", 0x335577);
        var page = createPage("双格", stacked(original, original));
        var newer = revise(original, 0x882233);
        var hints = value(replacements.loadHints(session, page));
        var issue = hints.issues().getFirst();
        var decision = replacements.issueDecision(hints, issue.id(), issue.revision(), Choice.KEEP, "下格保留");
        var coordinator = new PageDraftCoordinator(runtime.drafts(), draftId());
        var preview = value(replacements.preview(session, coordinator, hints,
                List.of(new SlotChange(Position.TOP, original, newer)), List.of(decision.value()), null, null));
        value(runtime.dependencies().review(new Write(session, operation(), null, null, null), decision.value()));
        restart();
        var recovery = await(replacements.restore(session, runtime.drafts(), page, coordinator.draftId()));
        assertEquals(Code.STATE_CONFLICT, recovery.problem().code());
        assertEquals(preview.swap(), read(coordinator.draftId()).edit());
        assertEquals(page, detail(page).info().current());
    }

    @Test void intBPage05StaleOrderAndNewMembershipKeepLocalInputUntilReconfirmed() throws Exception {
        var frame = frame("画格", 0x225577);
        var a = createPage("甲", single(frame)).asset();
        var b = createPage("乙", single(frame)).asset();
        var c = createPage("丙", single(frame)).asset();
        var moved = value(orders.move(value(orders.open(session)), 2, 0));
        assertEquals(List.of(c, a, b), moved.local());
        var draft = read(moved.draftId());
        assertEquals(new PageOrder(moved.revision(), moved.local()), draft.edit());
        var saved = value(orders.submit(moved, operation()));
        assertEquals(moved.local(), order().members());
        assertEquals(saved.editing().revision(), order().revision());
        assertTrue(value(runtime.drafts().read(query(), moved.draftId())).isEmpty());

        var local = value(orders.move(saved.editing(), 0, 1));
        var external = value(orders.reorder(value(orders.open(session)), List.of(b, a, c)));
        value(orders.submit(external, operation()));
        assertEquals(Code.STRUCTURE_CONFLICT, await(orders.submit(local, operation())).problem().code());
        assertEquals(List.of(b, a, c), order().members());
        assertEquals(new PageOrder(local.revision(), List.of(a, c, b)), read(local.draftId()).edit());
        var d = createPage("丁", single(frame)).asset();
        var conflict = value(orders.reload(local));
        assertEquals(local.local(), conflict.local());
        assertEquals(List.of(b, a, c, d), conflict.members());
        assertFalse(conflict.staged());
        assertNotEquals(Status.OK, await(orders.submit(conflict, operation())).status());
        var accepted = orders.acceptCurrentOrder(conflict).value();
        var confirmed = value(orders.reorder(accepted, List.of(a, c, b, d)));
        value(orders.submit(confirmed, operation()));
        assertEquals(confirmed.local(), order().members());
    }

    private static final PageRange ALL = new PageRange(null, null);
    private static final PageRenderProfile PROFILE = new PageRenderProfile(144, 224, 8, 6, 18, "#FFFFFF", 12, 300);

    private ExportConfirmation confirm(PageRange range) {
        var preview = value(preflight.preview(session, range));
        assertFalse(preview.sampleRequired());
        assertHolds(null);
        var confirmation = value(preflight.confirm(session, range, preview, false));
        assertHolds(confirmation.snapshot());
        return confirmation;
    }

    private void assertHolds(ExportSnapshot active) {
        record Hold(String purpose, String resource, String holder, String sessionId) {}
        var expected = active == null ? List.<Hold>of() : active.pages().stream()
                .flatMap(page -> page.originals().stream()).distinct()
                .map(id -> new Hold("EXPORT", id.value().toString(), active.lease().toString(),
                        session.id().value().toString()))
                .sorted(java.util.Comparator.comparing(Hold::resource)).toList();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            var holds = SqliteProjectStorage.inspect(project, () -> SqliteProjectStorage.sql().query("""
                    SELECT purpose, resource_id, holder, session_id FROM resource_hold
                    WHERE purpose IN ('READ','EXPORT') ORDER BY resource_id
                    """, row -> new Hold(row.getString(1), row.getString(2), row.getString(3), row.getString(4))));
            assertEquals(expected, holds.stream().filter(h -> h.purpose().equals("EXPORT")).toList());
            // Handle.close() invalidates the stream immediately but queues READ deletion on the writer.
            if (holds.size() == expected.size()) return;
            if (System.nanoTime() >= deadline) fail("READ holds remained after image handles closed: " + holds);
            try {
                Thread.sleep(10);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for READ cleanup", interrupted);
            }
        }
    }

    private void assertClean(ExportPlan plan) throws Exception {
        assertHolds(null);
        for (var target : plan.targets()) {
            assertFalse(Files.exists(target.seen().temporary()));
            var grant = root.resolve("索引/output-recovery").resolve(target.seen().stamp() + ".grant");
            assertFalse(Files.exists(grant));
        }
        var snapshot = plan.confirmation().snapshot();
        var original = snapshot.pages().getFirst().originals().getFirst();
        var expired = new ReadImage(original, ReadUse.EXPORT, null, null, snapshot.lease());
        assertEquals(Code.FORBIDDEN, await(runtime.resources().acquire(query(), expired)).problem().code());
        // Confirm the real platform can re-authorize the same path, not only that the file disappeared.
        var grant = value(runtime.platform().inspectOutput(session, plan.targets().getFirst().path()));
        value(runtime.platform().abandon(session, grant));
    }

    private BufferedImage published(Path path) throws Exception {
        var image = ImageIO.read(path.toFile());
        assertNotNull(image);
        assertEquals((int) PROFILE.width(), image.getWidth());
        assertEquals((int) PROFILE.height(), image.getHeight());
        return image;
    }

    @Test void intBPage06RangeFreezesExactFramesAndPublishesVerifiedPng() throws Exception {
        var a = frame("上景", 0x115599);
        var b = frame("下景", 0xbb5566);
        createPage("封面", single(a));
        var page = createPage("内页", stacked(a, b));
        var confirmation = confirm(new PageRange(2, 2));
        assertEquals(page, confirmation.snapshot().pages().getFirst().page());
        var plan = value(exporter.inspectDefault(session, confirmation, PROFILE));
        var target = plan.targets().getFirst();
        assertTrue(Files.isRegularFile(target.seen().temporary()));
        assertFalse(Files.exists(target.path()));
        var batch = await(exporter.publish(session, plan, Set.of()));
        assertTrue(batch.allPublished(), batch::toString);
        assertEquals(1, batch.files().size());
        assertEquals(2, batch.published().getFirst().pageNumber());
        var image = published(target.path());
        assertEquals(0x115599, image.getRGB(72, 54) & 0xffffff);
        assertEquals(0xbb5566, image.getRGB(72, 157) & 0xffffff);
        assertClean(plan);
    }

    @Test void intBPage07ChangedFingerprintThenUnresolvedImpactRequiresSeparateSampleConsent() throws Exception {
        var frame = frame("首页画格", 0x224466);
        var page = createPage("首页", single(frame));
        var first = value(preflight.preview(session, ALL));
        assertFalse(first.sampleRequired());
        revise(frame, 0x882233);
        assertEquals(Code.VERSION_CONFLICT, await(preflight.confirm(session, ALL, first, true)).problem().code());
        assertHolds(null);

        var preview = value(preflight.preview(session, ALL));
        assertTrue(preview.sampleRequired());
        assertEquals(page, preview.pages().getFirst().page());
        assertFalse(preview.pages().getFirst().unresolved().isEmpty());
        assertEquals(Code.STATE_CONFLICT, await(preflight.confirm(session, ALL, preview, false)).problem().code());
        assertHolds(null);
        var confirmed = value(preflight.confirm(session, ALL, preview, true));
        var plan = value(exporter.inspectDefault(session, confirmed, PROFILE));
        var batch = await(exporter.publish(session, plan, Set.of()));
        assertTrue(batch.allPublished(), batch::toString);
        Path sample = batch.published().getFirst().path();
        assertTrue(sample.getFileName().toString().contains("样稿"));
        assertEquals(0x224466, published(sample).getRGB(72, 103) & 0xffffff);
        assertClean(plan);
    }

    private ExportPlan twoPages() throws Exception {
        var frame = frame("原稿", 0x443322);
        createPage("首页", single(frame));
        createPage("尾页", single(frame));
        return value(exporter.inspectDefault(session, confirm(ALL), PROFILE));
    }

    @Test void intBPage08ConcurrentSecondTargetStopsPublicationPreservingBothFiles() throws Exception {
        var plan = twoPages();
        var first = plan.targets().getFirst().path();
        var second = plan.targets().getLast().path();
        Files.writeString(second, "外部新建");
        var batch = await(exporter.publish(session, plan, Set.of()));
        assertFalse(batch.allPublished());
        assertTrue(batch.leaseReleased());
        assertEquals(Code.STATE_CONFLICT, batch.failure().code());
        assertEquals(List.of(ExportBatch.FileState.PUBLISHED, ExportBatch.FileState.FAILED),
                batch.files().stream().map(ExportBatch.FileOutcome::state).toList());
        published(first);
        assertEquals("外部新建", Files.readString(second));
        assertClean(plan);

        var retry = value(exporter.inspectDefault(session, confirm(ALL), PROFILE));
        var refused = await(exporter.publish(session, retry, Set.of()));
        assertEquals(Code.FORBIDDEN, refused.failure().code());
        assertTrue(refused.published().isEmpty());
        published(first);
        assertEquals("外部新建", Files.readString(second));
        assertClean(retry);
    }

    @Test void intBPage08CancelAtPageBoundaryOnlyRemovesUnpublishedTemporary() throws Exception {
        var plan = twoPages();
        var first = plan.targets().getFirst().path();
        var second = plan.targets().getLast().path();
        var batch = await(exporter.publish(session, plan, Set.of(), () -> Files.exists(first)));
        assertTrue(batch.leaseReleased());
        assertEquals(Code.CANCELLED, batch.failure().code());
        assertEquals(List.of(ExportBatch.FileState.PUBLISHED, ExportBatch.FileState.NOT_PUBLISHED),
                batch.files().stream().map(ExportBatch.FileOutcome::state).toList());
        published(first);
        assertFalse(Files.exists(second));
        assertClean(plan);
    }

    @Test void intBPage08CloseDuringExportWaitsForCancellationAndRelease() throws Exception {
        var plan = twoPages();
        var started = new CompletableFuture<Void>();
        var cancel = new CompletableFuture<Boolean>();
        var publishing = CompletableFuture.supplyAsync(() -> await(exporter.publish(session, plan, Set.of(), () -> {
            started.complete(null);
            return await(cancel);
        })));
        await(started);
        try {
            assertEquals(Code.RESOURCE_BUSY, await(runtime.close(session)).problem().code());
            assertEquals(session, runtime.session().orElseThrow());
        } finally {
            cancel.complete(true);
        }
        var batch = await(publishing);
        assertTrue(batch.leaseReleased());
        assertEquals(Code.CANCELLED, batch.failure().code());
        assertTrue(batch.published().isEmpty());
        assertTrue(plan.targets().stream().noneMatch(target -> Files.exists(target.path())));
        assertClean(plan);
        restart();
    }

    @Test void invalidTargetListAndPartialInspectionReleaseTheActualLeaseAndGrants() throws Exception {
        var frame = frame("画格", 0x224466);
        createPage("首页", single(frame));
        createPage("尾页", single(frame));
        var dir = value(runtime.platform().exportDirectory(session));
        var path = dir.resolve("输出.png");
        for (var requested : List.of(List.of(path), List.of(path, path), List.of(path, root.resolve("越界.png")))) {
            var result = await(exporter.inspect(session, confirm(ALL), PROFILE, requested));
            assertNotEquals(Status.OK, result.status());
            assertHolds(null);
            try (var files = Files.list(dir)) {
                assertTrue(files.findAny().isEmpty());
            }
            var grant = value(runtime.platform().inspectOutput(session, path));
            value(runtime.platform().abandon(session, grant));
        }
    }

    @Test void historicalFrameOnSecondVersionBatchRemainsSelectableByItsExactRef() throws Exception {
        var first = frame("多次修订", 0x335577);
        Ref latest = first;
        for (int n = 0; n < 100; n++) latest = revise(latest, 0x442200 + n);
        var page = createPage("上下格", stacked(latest, latest));
        var hints = value(replacements.loadHints(session, page));
        var versions = hints.at(Position.TOP).orElseThrow().versions();
        assertEquals(101, versions.size());
        assertEquals(versions, hints.at(Position.BOTTOM).orElseThrow().versions());
        assertEquals(first, versions.getLast().ref());
        var coordinator = new PageDraftCoordinator(runtime.drafts(), draftId());
        var preview = value(replacements.preview(session, coordinator, hints,
                List.of(new SlotChange(Position.BOTTOM, latest, first)), List.of(), null, null));
        var saved = value(replacements.commit(session, coordinator, preview, operation())).versions().getFirst().saved();
        assertEquals(stacked(latest, first), detail(saved).content());
    }

    @Test void legacyDraftWithExpansionMarkerCanBeSavedWithoutRetyping() throws Exception {
        var a = frame("原图", 0x224466);
        var b = frame("新图", 0x778899);
        var old = createPage("单格", single(a));
        var edit = new PageEdit(old, "扩格", stacked(b, a), null, Position.BOTTOM,
                detail(old).linkRevision(), null, null);
        var head = value(runtime.drafts().put(session, new DraftMark(draftId(), 8), edit));
        restart();
        var restored = current(old);
        assertEquals(head.id(), restored.drafts().draftId());
        assertEquals(head.sequence(), restored.drafts().savedSequence());
        assertEquals(old, restored.base());
        assertEquals(stacked(b, a), save(restored).layout());
        assertTrue(value(runtime.drafts().read(query(), head.id())).isEmpty());
    }
}
