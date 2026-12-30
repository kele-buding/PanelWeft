package org.panelweft.app;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import static org.junit.jupiter.api.Assertions.*;

class DemoProjectTest {
    @TempDir Path temp;

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(30, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static Write submit(Session session, DraftId draft, long sequence) {
        return new Write(session, new OperationId(UUID.randomUUID()), null, new DraftMark(draft, sequence), null);
    }

    @Test void pageContentAndOrderDraftsReopenOnTheNewBasesWithoutLosingNewerText() {
        var project = temp.resolve("续写");
        try (var runtime = new ProjectRuntime(temp.resolve("索引"), List.of())) {
            var demo = DemoProject.seed(runtime, project);
            var session = demo.session();
            var query = new Query(session, UUID.randomUUID());
            var initial = value(runtime.structures().order(query, OrderKind.PAGES));
            var layout = new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, demo.frame())));
            var pageId = new DraftId(UUID.randomUUID());
            var from = new PageEdit(null, "附页", layout, initial.revision(), null, null, null, null);
            var later = new PageEdit(null, "附页改名", layout, initial.revision(), null, null, null, null);
            value(runtime.drafts().put(session, new DraftMark(pageId, 9), later));
            var created = value(runtime.commands().savePage(submit(session, pageId, 8), from));
            var saved = created.versions().getFirst().saved();

            var order = value(runtime.structures().order(query, OrderKind.PAGES));
            var orderId = new DraftId(UUID.randomUUID());
            var eight = new PageOrder(order.revision(), order.members().reversed());
            var nine = new PageOrder(order.revision(), order.members());
            value(runtime.drafts().put(session, new DraftMark(orderId, 9), nine));
            var reordered = value(runtime.structures().reorderPages(submit(session, orderId, 8), eight));
            value(runtime.close(session));
            var recovered = value(runtime.open(null, null, project)).session();
            var next = new Query(recovered, UUID.randomUUID());
            var page = (PageEdit) value(runtime.drafts().read(next, pageId)).orElseThrow().edit();
            assertEquals(saved, page.base());
            assertNull(page.orderRevision());
            assertEquals(0L, page.linkRevision());
            assertEquals(later.name(), page.name());
            assertEquals(from.name(), value(runtime.queries().detail(next, saved)).name());
            var pending = (PageOrder) value(runtime.drafts().read(next, orderId)).orElseThrow().edit();
            assertEquals(reordered.structureRevision(), pending.revision());
            assertEquals(nine.members(), pending.members());
            value(runtime.structures().reorderPages(submit(recovered, orderId, 9), pending));
            var updated = value(runtime.commands().savePage(submit(recovered, pageId, 9), page));
            assertEquals(saved.asset(), updated.versions().getFirst().saved().asset());
            assertEquals(2, updated.versions().getFirst().versionNumber());
        }
    }

    @Test void sampleCanBeReopenedAndShowsBothPathsAndTheReviewHistory() throws Exception {
        var project = temp.resolve("潮汐邮局");
        try (var runtime = new ProjectRuntime(temp.resolve("索引"), List.of())) {
            var demo = DemoProject.seed(runtime, project);
            assertEquals(demo.session(), value(runtime.current()).orElseThrow().session());
            assertTrue(value(runtime.pending(Optional.empty())).isEmpty());
            assertTrue(value(runtime.pending(Optional.of(demo.session()))).isEmpty());
            value(runtime.close(demo.session()));
            assertThrows(UncheckedIOException.class, () -> DemoProject.seed(runtime, project));
            var session = value(runtime.open(null, demo.session().project(), project)).session();
            var query = new Query(session, UUID.randomUUID());
            var window = new Window(query, 0, 50, null);
            var role = value(runtime.queries().summary(query, demo.role().asset()));
            assertEquals(2, role.versionCount());
            assertNotEquals(role.current(), demo.role());
            var paths = value(runtime.dependencies().paths(window, demo.issue())).items();
            assertEquals(2, paths.size());
            assertEquals(Set.of("TOP", "BOTTOM"), Set.copyOf(paths.stream()
                    .map(t -> t.path().getFirst().link().position()).toList()));
            var page = (PageLayout) value(runtime.queries().detail(query, demo.page())).content();
            assertEquals(demo.frame(), page.slots().getFirst().frame());
            var other = page.slots().getLast().frame();
            var causes = value(runtime.dependencies().impacts(window, other)).items().getFirst().causes();
            assertTrue(causes.stream().anyMatch(i -> i.state() == IssueState.KEPT && !i.history().isEmpty()));
            assertEquals(3, value(runtime.structures().order(query, OrderKind.SHOTS)).members().size());
            assertEquals(2, value(runtime.structures().order(query, OrderKind.PAGES)).members().size());
            assertTrue(value(runtime.drafts().list(window, null)).items().isEmpty());
            value(runtime.close(session));
            var empty = Files.createDirectory(temp.resolve("已有空目录"));
            assertThrows(UncheckedIOException.class, () -> DemoProject.seed(runtime, empty));
            try (var files = Files.list(empty)) { assertTrue(files.findAny().isEmpty()); }
        }
    }
}
