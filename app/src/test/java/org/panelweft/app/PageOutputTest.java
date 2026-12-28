package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class PageOutputTest {
    @TempDir Path root;
    private ProjectRuntime runtime;
    private Session session;
    private Path project;

    @BeforeEach void open() {
        project = root.resolve("漫画 中转站 #一");
        runtime = new ProjectRuntime(root.resolve("索引"), List.of());
        value(runtime.create(new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                project, "月台", null)));
        session = value(runtime.open(null, null, project)).session();
    }

    @AfterEach void stop() { runtime.close(); }

    private <T> Result<T> await(CompletionStage<Result<T>> stage) {
        return stage.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private <T> T value(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private Query query() { return new Query(session, randomUUID()); }
    private Write command() {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 8), null);
    }
    private Ref frame(String name, int color) throws Exception {
        var image = new BufferedImage(32, 18, BufferedImage.TYPE_INT_RGB);
        image.setRGB(1, 1, color);
        Path source = root.resolve(name + " 原稿.png");
        assertTrue(ImageIO.write(image, "png", source.toFile()));
        var item = value(runtime.resources().prepare(session, source));
        var write = new Write(session, new OperationId(randomUUID()), null, null, null);
        return value(runtime.commands().importImage(write, new ImportImage(randomUUID(), Kind.FRAME,
                item.image().id(), item.preparation(), name, null, null, true))).versions().getFirst().saved();
    }
    private PageLayout both(Ref top, Ref bottom) {
        return new PageLayout(Layout.STACKED, List.of(new Slot(Position.TOP, top), new Slot(Position.BOTTOM, bottom)));
    }
    private PageEdit page(String name, long revision, PageLayout layout) {
        return new PageEdit(null, name, layout, revision, null, null, null, null);
    }
    private Detail detail(Ref ref) { return value(runtime.queries().detail(query(), ref)); }
    private Ref save(PageEdit page) {
        return value(runtime.commands().savePage(command(), page)).versions().getFirst().saved();
    }

    @Test void cancelledDeliveryDoesNotResurrectAnExportHold() throws Exception {
        var a = frame("释放", 0x224466);
        save(page("首页", 0, new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, a)))));
        var snapshot = value(runtime.queries().freezeExport(query(), new PageRange(null, null)));
        var image = (ImageContent) detail(a).content();
        var read = new ReadImage(image.resource(), ReadUse.EXPORT, null, null, snapshot.lease());
        runtime.resources().releaseExport(session, snapshot.lease()).toCompletableFuture().cancel(false);
        assertEquals(Code.FORBIDDEN, await(runtime.resources().acquire(query(), read)).problem().code());
        value(runtime.resources().releaseExport(session, snapshot.lease()));
    }

    @Test void busyCheckpointPreservesPreparedImageOpenStreamAndExportLeaseUntilSwitchSucceeds() throws Exception {
        var other = new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                root.resolve("第二个项目"), "远方", null);
        value(runtime.create(other));
        var a = frame("甲", 0x224466);
        save(page("首页", 0, new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, a)))));
        var ready = value(runtime.resources().prepare(session, root.resolve("甲 原稿.png")));
        var snapshot = value(runtime.queries().freezeExport(query(), new PageRange(null, null)));
        var request = new ReadImage(ready.image().id(), ReadUse.EXPORT, null, null, snapshot.lease());
        try (var handle = value(runtime.resources().acquire(query(), request)); var stream = handle.stream()) {
            // Hold an older read snapshot across a real WAL write. TRUNCATE cannot drain this session yet.
            var database = project.resolve("panelweft.sqlite").toUri().toASCIIString();
            try (var reader = java.sql.DriverManager.getConnection("jdbc:sqlite:" + database)) {
                reader.setAutoCommit(false);
                try (var query = reader.createStatement(); var rows = query.executeQuery("SELECT id FROM project")) {
                    assertTrue(rows.next());
                    value(runtime.resources().prepare(session, root.resolve("甲 原稿.png")));
                    var failed = await(runtime.open(session, other.id(), other.directory()));
                    assertEquals(Code.RESOURCE_BUSY, failed.problem().code());
                    assertEquals(session, value(runtime.current()).orElseThrow().session());
                }
            }
            assertEquals(0x89, stream.read());
            try (var second = value(runtime.resources().acquire(query(), request))) {
                assertEquals(ready.image().id(), second.info().id());
            }
            var repair = new AssetEdit(Kind.FRAME, a, 0L, "重命名画格", new ImageContent(ready.image().id()),
                    List.of(), ready.preparation(), null, null);
            value(runtime.commands().save(command(), repair));
            var next = value(runtime.open(session, other.id(), other.directory())).session();
            assertThrows(java.io.IOException.class, stream::read);
            session = value(runtime.open(next, null, project)).session();
            // The new session temporarily owns READ pins during independent verification.
            runtime.scan().toCompletableFuture().join();
            assertEquals(Code.FORBIDDEN, await(runtime.resources().acquire(query(), request)).problem().code());
            assertEquals(0, org.panelweft.persistence.SqliteProjectStorage.inspect(project, () ->
                    org.panelweft.persistence.SqliteProjectStorage.sql().query("""
                            SELECT (SELECT count(*) FROM resource_hold WHERE purpose IN ('READ','EXPORT')) +
                                   (SELECT count(*) FROM preparation WHERE state='HELD')
                            """, row -> row.getInt(1)).getFirst()).intValue());
        }
    }

    @Test void k19J16FreezePinsPageNumbersAndArtworkAcrossSingleAndMultiSlotSwapsAndReorder() throws Exception {
        var a = frame("甲", 0x345689);
        var b = frame("乙", 0x999999);
        var old = save(page("首章", 0, both(a, a)));
        var second = save(page("续章", 1, both(b, a)));
        assertEquals(Code.STRUCTURE_CONFLICT,
                await(runtime.commands().savePage(command(), page("过期", 0, both(a, b)))).problem().code());
        var frozen = value(runtime.queries().freezeExport(query(), new PageRange(1, 1)));
        assertFalse(frozen.sampleRequired());
        var swap = new Swap(old, 0, List.of(new SlotChange(Position.TOP, a, b)), List.of(), "原图", "修订一格");
        var w = command();
        var receipt = value(runtime.commands().replaceSlots(w, swap));
        assertEquals(receipt, value(runtime.commands().replaceSlots(w, swap)));
        var edited = receipt.versions().getFirst().saved();
        assertEquals(both(b, a), detail(edited).content());
        assertEquals(both(a, a), detail(old).content());
        assertEquals(List.of(b, a), detail(edited).effective().stream().map(Link::input).toList());
        var both = new Swap(edited, 0, List.of(new SlotChange(Position.TOP, b, a),
                new SlotChange(Position.BOTTOM, a, b)), List.of(), null, null);
        var last = value(runtime.commands().replaceSlots(command(), both)).versions().getFirst().saved();
        assertEquals(both(a, b), detail(last).content());
        assertEquals(3, detail(last).info().versionNumber());
        var order = new PageOrder(2, List.of(second.asset(), last.asset()));
        assertEquals(3L, value(runtime.structures().reorderPages(command(), order)).structureRevision());
        assertEquals(3, value(runtime.queries().summary(query(), last.asset())).versionCount());
        assertEquals(2, frozen.orderRevision());
        assertEquals(1, frozen.pages().size());
        var first = frozen.pages().getFirst();
        assertEquals(old, first.page());
        assertEquals(1, first.number());
        assertEquals(both(a, a), first.layout());
        assertEquals(first.originals().getFirst(), first.originals().getLast());
        var request = new ReadImage(first.originals().getFirst(), ReadUse.EXPORT, null, null, frozen.lease());
        try (var handle = value(runtime.resources().acquire(query(), request))) {
            assertEquals(0x345689, ImageIO.read(handle.stream()).getRGB(1, 1) & 0xffffff);
        }
        value(runtime.resources().releaseExport(session, frozen.lease()));
        value(runtime.resources().releaseExport(session, frozen.lease()));
        assertEquals(Status.FAILED, await(runtime.resources().acquire(query(), request)).status());
        var after = value(runtime.queries().freezeExport(query(), new PageRange(2, 2)));
        assertEquals(2, after.pages().getFirst().number());
        assertEquals(last, after.pages().getFirst().page());
        value(runtime.resources().releaseExport(session, after.lease()));
        value(runtime.close(session));
        session = value(runtime.open(null, null, project)).session();
        assertEquals(receipt, value(runtime.commands().receipt(query(), receipt.key())).outcome().value());
        assertTrue(value(runtime.pending(runtime.session())).stream().anyMatch(item -> item.key().equals(receipt.key())));
        assertEquals(both(a, a), detail(old).content());
        assertEquals(order.members(), value(runtime.structures().order(query(), OrderKind.PAGES)).members());
    }

    @Test void staleReviewRollsBackTheNewPageAndValidDecisionMapsOnlyTheRetainedPosition() throws Exception {
        var before = frame("甲", 3);
        var page = save(page("双格", 0, both(before, before)));
        var input = new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB);
        var file = root.resolve("第二版.png");
        ImageIO.write(input, "png", file.toFile());
        var ready = value(runtime.resources().prepare(session, file));
        var revision = new AssetEdit(Kind.FRAME, before, 0L, "甲", new ImageContent(ready.image().id()),
                List.of(), ready.preparation(), null, null);
        var after = value(runtime.commands().save(command(), revision)).versions().getFirst().saved();
        var causes = value(runtime.dependencies().impacts(new Window(query(), 0, 40, null), page))
                .items().getFirst().causes();
        assertEquals(1, causes.size());
        var issue = causes.getFirst();
        assertEquals(Set.of("TOP", "BOTTOM"), Set.copyOf(issue.positions()));
        var frozen = value(runtime.queries().freezeExport(query(), new PageRange(null, null)));
        assertTrue(frozen.sampleRequired());
        value(runtime.resources().releaseExport(session, frozen.lease()));
        var change = new SlotChange(Position.TOP, before, after);
        var stale = new Decision(issue.id(), issue.revision() + 1, page, before, after, Choice.KEEP, "核实下格");
        assertEquals(Status.CHECK, await(runtime.commands().replaceSlots(command(),
                new Swap(page, 0, List.of(change), List.of(stale), null, null))).status());
        assertEquals(page, detail(page).info().current());
        var approve = new Decision(issue.id(), issue.revision(), page, before, after, Choice.KEEP, "下格仍用第一版");
        var saved = value(runtime.commands().replaceSlots(command(),
                new Swap(page, 0, List.of(change), List.of(approve), null, null))).versions().getFirst().saved();
        assertEquals(both(after, before), detail(saved).content());
        var kept = value(runtime.dependencies().impacts(new Window(query(), 0, 40, null), saved))
                .items().getFirst().causes().getFirst();
        assertEquals(IssueState.KEPT, kept.state());
        assertEquals(List.of("BOTTOM"), kept.positions());
        assertEquals("下格仍用第一版", kept.history().getLast().reason());
        var current = value(runtime.queries().freezeExport(query(), new PageRange(null, null)));
        assertFalse(current.sampleRequired());
        value(runtime.resources().releaseExport(session, current.lease()));
    }

    @Test void missingOriginalBlocksWholeRangeAndNamesThePageAndSlot() throws Exception {
        var a = frame("甲", 0x998877);
        save(page("首章", 0, both(a, a)));
        try (var files = Files.walk(project.resolve("resources"))) {
            var original = files.filter(Files::isRegularFile).findFirst().orElseThrow();
            Files.move(original, root.resolve("模拟原件丢失"));
        }
        var result = await(runtime.queries().freezeExport(query(), new PageRange(null, null)));
        assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
        assertEquals("page[1].TOP", result.problem().location());
        assertEquals(0, org.panelweft.persistence.SqliteProjectStorage.inspect(project, () ->
                org.panelweft.persistence.SqliteProjectStorage.sql().query(
                        "SELECT count(*) FROM resource_hold WHERE purpose='EXPORT'", r -> r.getInt(1)).getFirst()).intValue());
    }

    @Test void layoutChangesCannotBypassPositionConfirmationOrPublishEmptySlots() throws Exception {
        var a = frame("旧画格", 1);
        var b = frame("新画格", 2);
        var old = save(page("首章", 0, both(a, b)));
        var single = new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, b)));
        for (var bad : List.of(new PageEdit(old, "甲", single, null, null, 0L, null, null),
                new PageEdit(old, "甲", single, null, Position.TOP, 0L, null, null),
                new PageEdit(old, "甲", both(a, a), null, null, 0L, null, null),
                page("空", 1, both(null, b)))) {
            assertEquals(Status.FAILED, await(runtime.commands().savePage(command(), bad)).status());
        }
        var selected = new SlotChange(Position.TOP, a, b);
        assertEquals(Status.FAILED, await(runtime.commands().replaceSlots(command(),
                new Swap(old, 0, List.of(selected, selected), List.of(), null, null))).status());
        assertEquals(1, detail(old).info().currentVersionNumber());
        assertEquals(single, detail(save(new PageEdit(old, "甲", single, null, Position.BOTTOM, 0L, null, null))).content());
        assertEquals(Code.INVALID_ARGUMENT,
                await(runtime.queries().freezeExport(query(), new PageRange(1, 2))).problem().code());
    }

    @Test void outputRequiresExactGrantAndBlocksLeaveUntilPublishedOrAbandoned() throws Exception {
        var port = runtime.platform();
        var directory = value(port.exportDirectory(session));
        var target = directory.resolve("第 01 页.png");
        var grant = value(port.inspectOutput(session, target));
        assertEquals(Code.RESOURCE_BUSY, await(runtime.close(session)).problem().code());
        Files.writeString(grant.temporary(), "draft");
        assertEquals(Status.FAILED, await(port.publish(session, target, grant, false)).status());
        Files.writeString(target, "concurrent");
        assertEquals(Code.STATE_CONFLICT, await(port.publish(session, grant.temporary(), grant, true)).problem().code());
        value(port.abandon(session, grant));
        value(port.abandon(session, grant));
        assertFalse(Files.exists(grant.temporary()));
        assertEquals("concurrent", Files.readString(target));
        var again = value(port.inspectOutput(session, target));
        Files.writeString(again.temporary(), "final");
        assertEquals(Code.FORBIDDEN, await(port.publish(session, again.temporary(), again, false)).problem().code());
        value(port.publish(session, again.temporary(), again, true));
        assertEquals("final", Files.readString(target));
        assertEquals(Status.FAILED, await(port.publish(session, again.temporary(), again, true)).status());
        assertEquals(Code.FORBIDDEN, await(port.inspectOutput(session, project.resolve("panelweft.sqlite"))).problem().code());
        assertEquals(Code.FORBIDDEN, await(port.inspectOutput(session, directory.resolve("../fake.png"))).problem().code());
        value(runtime.close(session));
        assertEquals(Code.SESSION_INVALID, await(port.exportDirectory(session)).problem().code());
    }

    @Test void interruptedRenderIsRecoveredWithoutTouchingUnrelatedFiles() throws Exception {
        var port = runtime.platform();
        var directory = value(port.exportDirectory(session));
        Path untouched = Files.writeString(directory.resolve(".panelweft-other.part"), "keep");
        var target = directory.resolve("第 1 页.png");
        var grant = value(port.inspectOutput(session, target));
        Files.writeString(grant.temporary(), "incomplete");
        runtime.close();
        runtime = new ProjectRuntime(root.resolve("索引"), List.of());
        session = value(runtime.open(null, null, project)).session();
        value(runtime.platform().exportDirectory(session));
        assertFalse(Files.exists(grant.temporary()));
        assertFalse(Files.exists(target));
        assertEquals("keep", Files.readString(untouched));
        var fresh = value(runtime.platform().inspectOutput(session, target));
        Files.writeString(fresh.temporary(), "complete");
        value(runtime.platform().publish(session, fresh.temporary(), fresh, false));
        assertEquals("complete", Files.readString(target));
    }
}
